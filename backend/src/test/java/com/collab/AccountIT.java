package com.collab;

import com.collab.auth.AuthService;
import com.collab.support.IntegrationTest;
import com.collab.support.TestUser;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class AccountIT extends IntegrationTest {
    @Autowired
    AuthService auth;

    private TestUser.Answer refresh(TestUser user, String cookie) {
        return anonymous().call("POST", "/auth/refresh", null, "Cookie", cookie, "X-Requested-With", "collab");
    }

    @Test
    void registrationCreatesAPersonalDrive() {
        TestUser user = register("anna");
        assertThat(user.get("/workspaces").body()).hasSize(1);
        assertThat(user.drive().get("type").asText()).isEqualTo("PERSONAL");
        assertThat(user.drive().get("role").asText()).isEqualTo("OWNER");
        assertThat(jdbc.sql("SELECT password_hash FROM users WHERE id = ?").param(user.id).query(String.class).single()).startsWith("$2").doesNotContain(TestUser.PASSWORD);
    }

    @Test
    void emailAndUsernameAreUniqueIgnoringCase() {
        TestUser user = register("bert");
        anonymous().post("/auth/register", Map.of("email", user.email().toUpperCase(), "username", "x" + user.name, "password", TestUser.PASSWORD, "displayName", "B")).expect(409, "ACCOUNT_EXISTS");
        anonymous().post("/auth/register", Map.of("email", "x" + user.email(), "username", user.name.toUpperCase(), "password", TestUser.PASSWORD, "displayName", "B")).expect(409, "ACCOUNT_EXISTS");
    }

    @Test
    void invalidRegistrationNamesTheFields() {
        TestUser.Answer answer = anonymous().post("/auth/register", Map.of("email", "nope", "username", "a b", "password", "short", "displayName", "")).expect(400);
        assertThat(answer.body().get("fieldErrors").fieldNames()).toIterable().contains("email", "username", "password", "displayName");
        assertThat(answer.text("correlationId")).isNotBlank();
    }

    @Test
    void everythingNeedsALogin() {
        for (String path : new String[]{"/users/me", "/workspaces", "/files/recent", "/uploads", "/calls/history", "/analytics/storage", "/notifications"}) {
            anonymous().get(path).expect(401, "UNAUTHENTICATED");
        }
        TestUser forged = anonymous();
        forged.token = "eyJhbGciOiJub25lIn0.eyJzdWIiOiIxIn0.";
        forged.get("/users/me").expect(401);
    }

    @Test
    void refreshRotatesAndAReplayEndsTheSession() {
        TestUser user = register("cleo");
        String first = user.cookie;
        TestUser.Answer second = refresh(user, first).expect(200);
        String secondCookie = second.raw().headers().firstValue("Set-Cookie").orElseThrow().split(";")[0];
        assertThat(secondCookie).isNotEqualTo(first);
        refresh(user, first).expect(401, "SESSION_EXPIRED");
        refresh(user, secondCookie).expect(401, "SESSION_EXPIRED");
        assertThat(jdbc.sql("SELECT count(*) FROM audit_logs WHERE actor_id = ? AND action = 'REFRESH_TOKEN_REPLAYED'").param(user.id).query(Long.class).single()).isEqualTo(1);
    }

    @Test
    void refreshNeedsTheHeaderOfOurOwnPage() {
        TestUser user = register("dora");
        anonymous().call("POST", "/auth/refresh", null, "Cookie", user.cookie).expect(403);
        assertThat(user.post("/auth/login", Map.of("login", user.name, "password", TestUser.PASSWORD)).expect(200).raw().headers().firstValue("Set-Cookie").orElseThrow())
                .contains("HttpOnly", "SameSite=Strict", "Path=/api/v1/auth");
    }

    @Test
    void logoutAndSessionRevocationEndRefreshing() {
        TestUser user = register("emil");
        String first = user.cookie;
        user.post("/auth/login", Map.of("login", user.email(), "password", TestUser.PASSWORD)).expect(200);
        String second = user.cookie;
        assertThat(user.get("/auth/sessions").body()).hasSize(2);
        UUID other = null;
        for (var session : user.get("/auth/sessions").body()) {
            if (!session.get("current").asBoolean()) {
                other = UUID.fromString(session.get("id").asText());
            }
        }
        user.delete("/auth/sessions/" + other).expect(204);
        refresh(user, second).expect(401);
        register("spy").delete("/auth/sessions/" + other).expect(404);
        anonymous().call("POST", "/auth/logout", null, "Cookie", first, "X-Requested-With", "collab").expect(204);
        refresh(user, first).expect(401);
    }

    @Test
    void loginIsThrottled() {
        TestUser user = register("fred");
        for (int i = 0; i < 10; i++) {
            user.post("/auth/login", Map.of("login", user.name, "password", "wrong password")).expect(401, "INVALID_CREDENTIALS");
        }
        user.post("/auth/login", Map.of("login", user.name, "password", TestUser.PASSWORD)).expect(429, "RATE_LIMITED");
    }

    @Test
    void passwordResetWorksOnceAndEndsAllSessions() {
        TestUser user = register("gina");
        user.post("/auth/password/forgot", Map.of("email", user.email())).expect(202);
        user.post("/auth/password/forgot", Map.of("email", "unknown-" + user.email())).expect(202);
        UUID id = jdbc.sql("SELECT id FROM password_reset_tokens WHERE user_id = ?").param(user.id).query(UUID.class).single();
        String token = auth.resetToken(id);
        assertThat(jdbc.sql("SELECT parameters::text FROM background_job_refs WHERE resource_id = ?").param(id).query(String.class).single()).doesNotContain(token);
        user.post("/auth/password/reset", Map.of("token", token, "password", "a brand new password")).expect(204);
        user.post("/auth/password/reset", Map.of("token", token, "password", "another new password")).expect(400, "INVALID_RESET_TOKEN");
        refresh(user, user.cookie).expect(401);
        user.post("/auth/login", Map.of("login", user.name, "password", TestUser.PASSWORD)).expect(401);
        user.post("/auth/login", Map.of("login", user.name, "password", "a brand new password")).expect(200);
    }

    @Test
    void anExpiredResetTokenIsRefused() {
        TestUser user = register("hugo");
        user.post("/auth/password/forgot", Map.of("email", user.email())).expect(202);
        UUID id = jdbc.sql("UPDATE password_reset_tokens SET expires_at = now() - interval '1 second' WHERE user_id = ? RETURNING id").param(user.id).query(UUID.class).single();
        user.post("/auth/password/reset", Map.of("token", auth.resetToken(id), "password", "a brand new password")).expect(400, "INVALID_RESET_TOKEN");
    }

    @Test
    void discoveryShowsNoEmailAndNeedsThreeCharacters() {
        TestUser user = register("ines");
        TestUser other = register("jonas");
        assertThat(user.get("/users/search?q=" + other.name).expect(200).body().toString()).contains(other.name).doesNotContain("@");
        user.get("/users/search?q=jo").expect(400, "QUERY_TOO_SHORT");
        assertThat(user.get("/users/search?q=%25%25%25").expect(200).body()).isEmpty();
        assertThat(user.patch("/users/me", Map.of("displayName", "Ines B")).expect(200).text("displayName")).isEqualTo("Ines B");
    }

    @Test
    void aProfilePictureIsKeptAsPlainPixelsAndCanBeRemoved() throws Exception {
        TestUser user = register("klara");
        TestUser other = register("lukas");
        other.get("/users/" + user.id + "/avatar").expect(404);
        String first = picture(user, 300, 200).expect(200).text("avatar");
        String second = picture(user, 40, 90).expect(200).text("avatar");
        assertThat(second).isNotNull().isNotEqualTo(first);

        assertThat(other.get("/users/search?q=" + user.name).expect(200).body().get(0).path("avatar").asText()).isEqualTo(second);
        BufferedImage shown = ImageIO.read(new ByteArrayInputStream(other.get("/users/" + user.id + "/avatar").expect(200).bytes()));
        assertThat(shown.getWidth()).isEqualTo(256);
        assertThat(shown.getHeight()).isEqualTo(256);

        user.send("PUT", "/api/v1/users/me/avatar", "<svg onload='alert(1)'/>".getBytes(StandardCharsets.UTF_8), Map.of("Content-Type", "image/svg+xml")).expect(400, "INVALID_IMAGE");
        user.send("PUT", "/api/v1/users/me/avatar", new byte[600 * 1024], Map.of("Content-Type", "image/png")).expect(400, "IMAGE_TOO_LARGE");
        picture(user, 1100, 10).expect(400, "IMAGE_TOO_LARGE");
        assertThat(user.get("/users/me").expect(200).text("avatar")).isEqualTo(second);

        assertThat(user.delete("/users/me/avatar").expect(200).text("avatar")).isNull();
        other.get("/users/" + user.id + "/avatar").expect(404);
    }

    private static TestUser.Answer picture(TestUser user, int width, int height) throws IOException {
        ByteArrayOutputStream png = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB), "png", png);
        return user.send("PUT", "/api/v1/users/me/avatar", png.toByteArray(), Map.of("Content-Type", "image/png"));
    }
}
