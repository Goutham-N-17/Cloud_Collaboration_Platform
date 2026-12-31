package com.collab;

import com.collab.support.IntegrationTest;
import com.collab.support.TestUser;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;

import static org.assertj.core.api.Assertions.assertThat;

class FileIT extends IntegrationTest {

    @Test
    void uploadDownloadAndMetadata() {
        TestUser user = register("files");
        UUID file = user.uploadReady(user.driveRoot(), "notes.txt", "hello world");
        assertThat(user.download(file)).isEqualTo("hello world");
        JsonNode item = user.item(file);
        assertThat(item.get("contentType").asText()).isEqualTo("text/plain");
        assertThat(item.get("sizeBytes").asLong()).isEqualTo(11);
        assertThat(user.get("/files/recent").body().get(0).get("id").asText()).isEqualTo(file.toString());
        TestUser.Answer range = user.call("GET", "/files/" + file + "/download", null, "Range", "bytes=6-").expect(206);
        assertThat(new String(range.bytes())).isEqualTo("world");
        user.call("GET", "/files/" + file + "/download", null, "Range", "bytes=50-60").expect(416);
        assertThat(range.raw().headers().firstValue("Content-Disposition").orElseThrow()).startsWith("attachment");
        assertThat(user.get("/files/" + file + "/activity").body().toString()).contains("UPLOADED", "DOWNLOADED");
    }

    @Test
    void downloadUrlsWorkWithoutAHeaderAndOnlyForDownloads() {
        TestUser user = register("ticket");
        UUID file = user.uploadReady(user.driveRoot(), "a.txt", "content");
        String url = user.post("/files/" + file + "/download-url", null).expect(200).text("url");
        assertThat(new String(anonymous().send("GET", url, null, Map.of()).expect(200).bytes())).isEqualTo("content");
        anonymous().send("GET", url + "x", null, Map.of()).expect(401);
        TestUser thief = anonymous();
        thief.token = url.substring(url.lastIndexOf('/') + 1);
        thief.get("/users/me").expect(401);
    }

    @Test
    void activeContentIsNeverShownInline() {
        TestUser user = register("html");
        UUID file = user.uploadReady(user.driveRoot(), "page.html", "<html><script>alert(1)</script></html>");
        String url = user.post("/files/" + file + "/download-url?inline=true", null).text("url");
        var headers = anonymous().send("GET", url, null, Map.of()).expect(200).raw().headers();
        assertThat(headers.firstValue("Content-Disposition").orElseThrow()).startsWith("attachment");
        assertThat(headers.firstValue("Content-Type").orElseThrow()).isEqualTo("application/octet-stream");
        assertThat(headers.firstValue("Content-Security-Policy").orElseThrow()).contains("sandbox");
    }

    @Test
    void renameDetectsLostUpdatesAndConflicts() {
        TestUser user = register("rename");
        UUID one = user.folder(user.driveId(), user.driveRoot(), "One");
        user.folder(user.driveId(), user.driveRoot(), "Two");
        user.patch("/files/" + one, Map.of("name", "two", "expectedVersion", 0)).expect(409, "NAME_CONFLICT");
        user.patch("/files/" + one, Map.of("name", "First", "expectedVersion", 0)).expect(200);
        user.patch("/files/" + one, Map.of("name", "Other", "expectedVersion", 0)).expect(409, "CONCURRENT_MODIFICATION");
        for (String bad : List.of("", "a/b", "..", "a\u0000b", "x".repeat(256))) {
            user.patch("/files/" + one, Map.of("name", bad, "expectedVersion", 1)).expect(400, "INVALID_NAME");
        }
        user.patch("/files/" + user.driveRoot(), Map.of("name", "Root", "expectedVersion", 0)).expect(409, "ROOT_FOLDER");
    }

    @Test
    void moveRefusesCyclesAndOtherWorkspaces() {
        TestUser user = register("move");
        UUID drive = user.driveId();
        UUID a = user.folder(drive, user.driveRoot(), "a");
        UUID b = user.folder(drive, a, "b");
        UUID c = user.folder(drive, b, "c");
        user.post("/files/" + a + "/move", Map.of("targetFolderId", c, "expectedVersion", 0)).expect(409, "FOLDER_CYCLE");
        user.post("/files/" + a + "/move", Map.of("targetFolderId", a, "expectedVersion", 0)).expect(409, "FOLDER_CYCLE");
        user.post("/files/" + c + "/move", Map.of("targetFolderId", a, "expectedVersion", 0)).expect(200);
        JsonNode team = user.team("Other").body();
        user.post("/files/" + b + "/move", Map.of("targetFolderId", team.get("rootFolderId").asText(), "expectedVersion", 0)).expect(409, "DIFFERENT_WORKSPACE");
        assertThat(user.get("/files/" + c).body().get("path").findValuesAsText("name")).containsExactly("/", "a", "c");
    }

    /** a into b and b into a at the same time: only one may win, or both would vanish in a loop. */
    @Test
    void competingMovesCannotCreateACycle() throws Exception {
        TestUser user = register("race");
        for (int round = 0; round < 5; round++) {
            UUID a = user.folder(user.driveId(), user.driveRoot(), "a" + round);
            UUID b = user.folder(user.driveId(), user.driveRoot(), "b" + round);
            Callable<Integer> first = () -> user.post("/files/" + a + "/move", Map.of("targetFolderId", b, "expectedVersion", 0)).status();
            Callable<Integer> second = () -> user.post("/files/" + b + "/move", Map.of("targetFolderId", a, "expectedVersion", 0)).status();
            List<Integer> results = new ArrayList<>();
            try (var pool = Executors.newFixedThreadPool(2)) {
                for (var result : pool.invokeAll(List.of(first, second))) {
                    results.add(result.get());
                }
            }
            assertThat(results).containsExactlyInAnyOrder(200, 409);
        }
    }

    @Test
    void copyDuplicatesATreeAndCountsAgainstTheQuota() {
        TestUser user = register("copy");
        UUID folder = user.folder(user.driveId(), user.driveRoot(), "docs");
        UUID inner = user.folder(user.driveId(), folder, "inner");
        user.uploadReady(inner, "a.txt", "12345");
        UUID copy = user.post("/files/" + folder + "/copy", Map.of("targetFolderId", user.driveRoot())).expect(201).uuid("id");
        assertThat(user.item(copy).get("name").asText()).isEqualTo("docs (1)");
        assertThat(user.drive().get("usedBytes").asLong()).isEqualTo(10);
        UUID copiedInner = UUID.fromString(user.get("/workspaces/" + user.driveId() + "/files?parentId=" + copy).body().get("items").get(0).get("id").asText());
        UUID copiedFile = UUID.fromString(user.get("/workspaces/" + user.driveId() + "/files?parentId=" + copiedInner).body().get("items").get(0).get("id").asText());
        // Deleting the original for good must not take the shared bytes away from the copy.
        user.delete("/files/" + folder).expect(204);
        user.delete("/trash/" + folder).expect(204);
        eventually("cleanup ran", () -> jdbc.sql("SELECT count(*) FROM background_job_refs WHERE workspace_id = ? AND status NOT IN ('SUCCEEDED')").param(user.driveId()).query(Long.class).single() == 0);
        assertThat(user.download(copiedFile)).isEqualTo("12345");
        assertThat(user.drive().get("usedBytes").asLong()).isEqualTo(5);
    }

    @Test
    void pagesAreCompleteAndSorted() {
        TestUser user = register("pages");
        for (int i = 0; i < 7; i++) {
            user.folder(user.driveId(), user.driveRoot(), "folder " + i);
        }
        user.uploadReady(user.driveRoot(), "a file.txt", "x");
        for (String order : List.of("sort=NAME", "sort=NAME&descending=true", "sort=MODIFIED", "sort=MODIFIED&descending=true", "sort=SIZE")) {
            List<String> names = new ArrayList<>();
            String cursor = "";
            do {
                JsonNode page = user.get("/workspaces/" + user.driveId() + "/files?limit=3&" + order + cursor).expect(200).body();
                page.get("items").forEach(i -> names.add(i.get("name").asText()));
                cursor = page.get("nextCursor").isNull() ? null : "&cursor=" + page.get("nextCursor").asText();
            } while (cursor != null);
            assertThat(names).as(order).hasSize(8).doesNotHaveDuplicates().endsWith("a file.txt");
        }
        assertThat(user.get("/workspaces/" + user.driveId() + "/files?type=text").body().get("items")).hasSize(1);
        user.get("/workspaces/" + user.driveId() + "/files?cursor=broken").expect(400, "INVALID_CURSOR");
    }

    @Test
    void favourites() {
        TestUser user = register("fav");
        UUID folder = user.folder(user.driveId(), user.driveRoot(), "Star");
        user.put("/files/" + folder + "/favourite").expect(204);
        user.put("/files/" + folder + "/favourite").expect(204);
        assertThat(user.get("/files/favourites").body()).hasSize(1);
        user.delete("/files/" + folder + "/favourite").expect(204);
        assertThat(user.get("/files/favourites").body()).isEmpty();
    }

    @Test
    void versionsAreKeptAndRestoredAsNewOnes() {
        TestUser user = register("versions");
        UUID file = user.uploadReady(user.driveRoot(), "v.txt", "one");
        user.uploadTo(Map.of("fileId", file), "v.txt", "second".getBytes());
        eventually("second version", () -> user.download(file).equals("second"));
        JsonNode versions = user.get("/files/" + file + "/versions").body();
        String first = versions.get(1).get("id").asText();
        assertThat(versions.get(1).get("checksum").asText()).hasSize(64);
        assertThat(new String(user.get("/files/" + file + "/versions/" + first + "/download").expect(200).bytes())).isEqualTo("one");
        user.post("/files/" + file + "/versions/" + first + "/restore", null).expect(200);
        assertThat(user.download(file)).isEqualTo("one");
        versions = user.get("/files/" + file + "/versions").body();
        assertThat(versions.findValuesAsText("versionNumber")).containsExactly("3", "2", "1");
        assertThat(versions.get(0).get("restoredFrom").asInt()).isEqualTo(1);
        assertThat(user.drive().get("usedBytes").asLong()).isEqualTo(3 + 6 + 3);
    }

    @Test
    void oldVersionsAreRemovedAndRefunded() {
        TestUser user = register("retention");
        UUID file = user.uploadReady(user.driveRoot(), "v.txt", "0");
        for (int i = 1; i <= 4; i++) {
            String content = "" + i;
            user.uploadTo(Map.of("fileId", file), "v.txt", content.getBytes());
            eventually("version " + i, () -> user.download(file).equals(content));
        }
        eventually("only three versions are left", () -> user.get("/files/" + file + "/versions").body().size() == 3);
        assertThat(user.get("/files/" + file + "/versions").body().findValuesAsText("versionNumber")).containsExactly("5", "4", "3");
        assertThat(user.drive().get("usedBytes").asLong()).isEqualTo(3);
    }

    @Test
    void trashRestoreAndPurge() {
        TestUser user = register("trash");
        UUID drive = user.driveId();
        UUID folder = user.folder(drive, user.driveRoot(), "folder");
        UUID early = user.uploadReady(folder, "early.txt", "early");
        UUID late = user.uploadReady(folder, "late.txt", "late");
        user.delete("/files/" + early).expect(204);
        user.delete("/files/" + folder).expect(204);
        user.get("/files/" + late).expect(404);
        user.get("/files/" + late + "/download").expect(404);
        assertThat(user.get("/files/search?q=late").body().get("items")).isEmpty();
        assertThat(user.get("/workspaces/" + drive + "/trash").body()).hasSize(2);
        user.post("/trash/" + late + "/restore", null).expect(404);
        // A new folder took the name, so the restored one gets a number.
        user.folder(drive, user.driveRoot(), "Folder");
        assertThat(user.post("/trash/" + folder + "/restore", null).expect(200).text("name")).isEqualTo("folder (1)");
        assertThat(user.download(late)).isEqualTo("late");
        user.get("/files/" + early).expect(404);
        user.delete("/files/" + folder).expect(204);
        user.delete("/trash/" + folder).expect(204);
        // The separately deleted file survives and returns to the top folder.
        user.post("/trash/" + early + "/restore", null).expect(200);
        assertThat(user.item(early).get("parentId").asText()).isEqualTo(user.driveRoot().toString());
        assertThat(user.download(early)).isEqualTo("early");
        assertThat(user.drive().get("usedBytes").asLong()).isEqualTo(5);
    }
}
