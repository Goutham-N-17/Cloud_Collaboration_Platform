package com.collab.support;

import com.collab.common.Secrets;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

/** A client of the HTTP API that behaves like one browser. */
public class TestUser {
    public static final String PASSWORD = "correct horse battery";
    private static final HttpClient HTTP = HttpClient.newHttpClient();

    private final int port;
    private final ObjectMapper json;
    /** Every user has an own address, so the rate limits of one test do not affect another. */
    private final String address = "10." + ThreadLocalRandom.current().nextInt(256) + "." + ThreadLocalRandom.current().nextInt(256) + "." + ThreadLocalRandom.current().nextInt(256);
    public String name;
    public String token;
    public String cookie;
    public UUID id;

    TestUser(int port, ObjectMapper json) {
        this.port = port;
        this.json = json;
    }

    public record Answer(int status, JsonNode body, byte[] bytes, HttpResponse<byte[]> raw) {
        public Answer expect(int expected) {
            if (status != expected) {
                throw new AssertionError("Expected " + expected + " but got " + status + ": " + body);
            }
            return this;
        }

        public void expect(int expected, String code) {
            expect(expected);
            if (!code.equals(body.path("code").asText())) {
                throw new AssertionError("Expected " + code + " but got " + body);
            }
        }

        public String text(String field) { return body.path(field).asText(null); }

        public UUID uuid(String field) { return UUID.fromString(text(field)); }
    }

    public Answer send(String method, String path, byte[] body, Map<String, String> headers) {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).header("X-Real-IP", address)
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofByteArray(body));
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        headers.forEach(request::header);
        try {
            HttpResponse<byte[]> response = HTTP.send(request.build(), HttpResponse.BodyHandlers.ofByteArray());
            response.headers().firstValue("Set-Cookie").ifPresent(c -> cookie = c.substring(0, c.indexOf(';')));
            boolean isJson = response.headers().firstValue("Content-Type").orElse("").startsWith("application/json");
            return new Answer(response.statusCode(), isJson ? json.readTree(response.body()) : json.nullNode(), response.body(), response);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    public Answer call(String method, String path, Object body, String... headers) {
        Map<String, String> all = new HashMap<>();
        for (int i = 0; i < headers.length; i += 2) {
            all.put(headers[i], headers[i + 1]);
        }
        try {
            if (body != null) {
                all.put("Content-Type", "application/json");
            }
            return send(method, "/api/v1" + path, body == null ? null : json.writeValueAsBytes(body), all);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    public Answer get(String path) { return call("GET", path, null); }

    public Answer post(String path, Object body) { return call("POST", path, body); }

    public Answer patch(String path, Object body) { return call("PATCH", path, body); }

    public Answer put(String path) { return call("PUT", path, null); }

    public Answer delete(String path) { return call("DELETE", path, null); }

    // ---- shortcuts used by many tests

    TestUser register(String username) {
        name = username;
        Answer answer = post("/auth/register", Map.of("email", email(), "username", username, "password", PASSWORD, "displayName", "User " + username)).expect(201);
        token = answer.text("accessToken");
        id = get("/users/me").expect(200).uuid("id");
        return this;
    }

    public String email() { return name + "@example.com"; }

    public JsonNode drive() { return get("/workspaces").expect(200).body().get(0); }

    public UUID driveRoot() { return UUID.fromString(drive().get("rootFolderId").asText()); }

    public UUID driveId() { return UUID.fromString(drive().get("id").asText()); }

    public Answer team(String teamName) { return post("/workspaces", Map.of("name", teamName)).expect(201); }

    public void join(TestUser owner, UUID workspace, String role) {
        UUID invitation = owner.post("/workspaces/" + workspace + "/invitations", Map.of("email", email(), "role", role)).expect(201).uuid("id");
        post("/invitations/" + invitation + "/accept", null).expect(204);
    }

    public UUID folder(UUID workspace, UUID parent, String folderName) {
        return post("/workspaces/" + workspace + "/folders", Map.of("name", folderName, "parentId", parent)).expect(201).uuid("id");
    }

    public Answer startUpload(Map<String, Object> request) {
        return call("POST", "/uploads", request, "Idempotency-Key", UUID.randomUUID().toString());
    }

    public Answer putPart(UUID upload, int number, byte[] part) {
        return send("PUT", "/api/v1/uploads/" + upload + "/parts/" + number, part, Map.of("X-Checksum-Sha256", Secrets.hex(Secrets.sha256().digest(part))));
    }

    public Answer uploadTo(Map<String, Object> target, String fileName, byte[] content) {
        Map<String, Object> request = new HashMap<>(target);
        request.put("fileName", fileName);
        request.put("sizeBytes", content.length);
        Answer session = startUpload(request).expect(201);
        int size = session.body().get("partSize").asInt();
        for (int part = 1; part <= session.body().get("partCount").asInt(); part++) {
            putPart(session.uuid("id"), part, Arrays.copyOfRange(content, (part - 1) * size, Math.min(content.length, part * size))).expect(200);
        }
        return post("/uploads/" + session.uuid("id") + "/complete", null).expect(200);
    }

    public UUID upload(UUID folder, String fileName, byte[] content) { return uploadTo(Map.of("parentId", folder), fileName, content).uuid("fileId"); }

    /** Uploads and waits until the security checks made the file available. */
    public UUID uploadReady(UUID folder, String fileName, String content) {
        UUID file = upload(folder, fileName, content.getBytes(StandardCharsets.UTF_8));
        IntegrationTest.eventually(fileName + " is ready", () -> "READY".equals(state(file)));
        return file;
    }

    public String state(UUID file) { return item(file).path("state").asText(); }

    public JsonNode item(UUID file) { return get("/files/" + file).expect(200).body().get("item"); }

    public long rowVersion(UUID file) { return item(file).get("rowVersion").asLong(); }

    public String download(UUID file) { return new String(get("/files/" + file + "/download").expect(200).bytes(), StandardCharsets.UTF_8); }
}
