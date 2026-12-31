package com.collab.auth;

import com.collab.common.ApiException;
import com.collab.common.CollabProperties;
import com.collab.common.RateLimiter;
import com.collab.security.ClientAddress;
import com.collab.security.CurrentUser;
import com.collab.user.UserService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/auth")
public class AuthController {
    private static final String COOKIE = "collab_refresh";

    private final AuthService auth;
    private final SessionService sessions;
    private final RateLimiter limiter;
    private final ClientAddress address;
    private final CollabProperties.Security settings;

    public AuthController(AuthService auth, SessionService sessions, RateLimiter limiter, ClientAddress address, CollabProperties properties) {
        this.auth = auth;
        this.sessions = sessions;
        this.limiter = limiter;
        this.address = address;
        this.settings = properties.security();
    }

    public record Register(@NotBlank @Email @Size(max = 254) String email,
                           @NotBlank @Pattern(regexp = "[A-Za-z0-9][A-Za-z0-9._-]{2,31}", message = "3 to 32 letters, digits, dots, hyphens or underscores") String username,
                           @NotBlank @Size(min = 10, message = "must have at least 10 characters") String password,
                           @NotBlank @Size(max = 80) String displayName) {
        @AssertTrue(message = "password must not be longer than 72 bytes")
        public boolean isPasswordShortEnough() { return fitsBcrypt(password); }
    }

    public record Login(@NotBlank @Size(max = 254) String login, @NotBlank @Size(max = 200) String password) { }

    public record Forgot(@NotBlank @Email @Size(max = 254) String email) { }

    public record Reset(@NotBlank @Size(max = 200) String token, @NotBlank @Size(min = 10, message = "must have at least 10 characters") String password) {
        @AssertTrue(message = "password must not be longer than 72 bytes")
        public boolean isPasswordShortEnough() { return fitsBcrypt(password); }
    }

    public record Session(String accessToken, long expiresIn) { }

    /** bcrypt ignores everything after 72 bytes, so longer passwords are refused. */
    private static boolean fitsBcrypt(String password) {
        return password == null || password.getBytes(StandardCharsets.UTF_8).length <= 72;
    }

    @PostMapping("/register")
    public ResponseEntity<Session> register(@Valid @RequestBody Register body, HttpServletRequest request) {
        limiter.check("register", address.of(request), settings.registrationsPerHour(), Duration.ofHours(1));
        return respond(HttpStatus.CREATED, auth.register(body.email(), body.username(), body.password(), body.displayName(), request.getHeader("User-Agent")));
    }

    @PostMapping("/login")
    public ResponseEntity<Session> login(@Valid @RequestBody Login body, HttpServletRequest request) {
        limiter.check("login-ip", address.of(request), 100, Duration.ofMinutes(15));
        limiter.check("login", address.of(request) + "|" + UserService.normalize(body.login()), 10, Duration.ofMinutes(15));
        return respond(HttpStatus.OK, auth.login(body.login(), body.password(), request.getHeader("User-Agent")));
    }

    @PostMapping("/refresh")
    public ResponseEntity<Session> refresh(@CookieValue(name = COOKIE, required = false) String cookie,
                                           @RequestHeader(name = "X-Requested-With", required = false) String marker, HttpServletRequest request) {
        requireOwnPage(marker);
        if (cookie == null) {
            throw ApiException.unauthenticated("SESSION_EXPIRED", "Sign in to continue");
        }
        return respond(HttpStatus.OK, sessions.refresh(cookie, request.getHeader("User-Agent")));
    }

    @PostMapping("/logout")
    public ResponseEntity<Void> logout(@CookieValue(name = COOKIE, required = false) String cookie,
                                       @RequestHeader(name = "X-Requested-With", required = false) String marker) {
        requireOwnPage(marker);
        if (cookie != null) {
            sessions.logout(cookie);
        }
        return ResponseEntity.noContent().header(HttpHeaders.SET_COOKIE, cookie("", Duration.ZERO)).build();
    }

    @PostMapping("/password/forgot")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public void forgot(@Valid @RequestBody Forgot body, HttpServletRequest request) {
        limiter.check("forgot-ip", address.of(request), 20, Duration.ofHours(1));
        limiter.check("forgot", UserService.normalize(body.email()), 3, Duration.ofHours(1));
        auth.forgotPassword(body.email());
    }

    @PostMapping("/password/reset")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void reset(@Valid @RequestBody Reset body, HttpServletRequest request) {
        limiter.check("reset", address.of(request), 20, Duration.ofHours(1));
        auth.resetPassword(body.token(), body.password());
    }

    @GetMapping("/sessions")
    public List<SessionService.SessionView> sessions(@CurrentUser UUID user, @AuthenticationPrincipal Jwt jwt) {
        return sessions.list(user, jwt.getClaimAsString("sid"));
    }

    @DeleteMapping("/sessions/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void revoke(@CurrentUser UUID user, @PathVariable UUID id) {
        sessions.revokeSession(user, id);
    }

    /** A cross-site form cannot set a custom header, so this stops requests forged with the cookie. */
    private static void requireOwnPage(String marker) {
        if (!"collab".equals(marker)) {
            throw ApiException.forbidden("The request did not come from the application");
        }
    }

    private ResponseEntity<Session> respond(HttpStatus status, SessionService.Issued issued) {
        return ResponseEntity.status(status).header(HttpHeaders.SET_COOKIE, cookie(issued.refreshToken(), settings.refreshTokenTtl()))
                .header(HttpHeaders.CACHE_CONTROL, "no-store").body(new Session(issued.accessToken(), issued.expiresInSeconds()));
    }

    private String cookie(String value, Duration maxAge) {
        return ResponseCookie.from(COOKIE, value).httpOnly(true).secure(settings.secureCookies()).sameSite("Strict")
                .path("/api/v1/auth").maxAge(maxAge).build().toString();
    }
}
