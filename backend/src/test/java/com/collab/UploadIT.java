package com.collab;

import com.collab.common.StorageUnavailableException;
import com.collab.storage.ObjectStorage;
import com.collab.support.IntegrationTest;
import com.collab.support.TestUser;
import com.collab.upload.UploadService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doCallRealMethod;

class UploadIT extends IntegrationTest {
    private static final int PART = 5 * 1024 * 1024;

    @MockitoSpyBean
    ObjectStorage storage;
    @Autowired
    UploadService uploads;

    private static byte[] random(int size) {
        byte[] bytes = new byte[size];
        new Random(42).nextBytes(bytes);
        return bytes;
    }

    private static byte[] part(byte[] content, int number) {
        return Arrays.copyOfRange(content, (number - 1) * PART, Math.min(content.length, number * PART));
    }

    private long reserved(TestUser user) { return user.drive().get("reservedBytes").asLong(); }

    private long used(TestUser user) { return user.drive().get("usedBytes").asLong(); }

    private TestUser.Answer start(TestUser user, String name, long size) {
        return user.startUpload(Map.of("parentId", user.driveRoot(), "fileName", name, "sizeBytes", size));
    }

    private static List<Integer> together(Callable<Integer>... calls) throws Exception {
        List<Integer> results = new ArrayList<>();
        try (var pool = Executors.newFixedThreadPool(calls.length)) {
            for (var result : pool.invokeAll(List.of(calls))) {
                results.add(result.get());
            }
        }
        return results;
    }

    /** The scenario from the plan: 100 MB, interrupted, resumed with only the missing parts. */
    @Test
    void anInterrupted100MbUploadResumesWithTheMissingParts() {
        TestUser user = register("resume");
        byte[] content = random(100 * 1024 * 1024);
        UUID id = start(user, "big.bin", content.length).expect(201).uuid("id");
        assertThat(reserved(user)).isEqualTo(content.length);
        for (int n = 1; n <= 20; n++) {
            if (n != 7 && n != 15) {
                user.putPart(id, n, part(content, n)).expect(200);
            }
        }
        user.post("/uploads/" + id + "/complete", null).expect(409, "UPLOAD_INCOMPLETE");
        assertThat(user.get("/workspaces/" + user.driveId() + "/files").body().get("items")).isEmpty();
        List<Integer> missing = new ArrayList<>();
        List<Integer> received = new ArrayList<>();
        user.get("/uploads/" + id).body().get("receivedParts").forEach(p -> received.add(p.get("number").asInt()));
        for (int n = 1; n <= 20; n++) {
            if (!received.contains(n)) {
                missing.add(n);
            }
        }
        assertThat(missing).containsExactly(7, 15);
        missing.forEach(n -> user.putPart(id, n, part(content, n)).expect(200));
        UUID file = user.post("/uploads/" + id + "/complete", null).expect(200).uuid("fileId");
        eventually("checks passed", () -> user.state(file).equals("READY"));
        assertThat(Arrays.equals(user.get("/files/" + file + "/download").expect(200).bytes(), content)).isTrue();
        assertThat(reserved(user)).isZero();
        assertThat(used(user)).isEqualTo(content.length);
    }

    @Test
    void damagedAndConflictingPartsAreRefused() {
        TestUser user = register("parts");
        UUID id = start(user, "a.bin", PART + 10).expect(201).uuid("id");
        byte[] ten = random(10);
        user.send("PUT", "/api/v1/uploads/" + id + "/parts/2", ten, Map.of("X-Checksum-Sha256", "0".repeat(64))).expect(400, "CHECKSUM_MISMATCH");
        user.putPart(id, 2, random(11)).expect(400, "INVALID_PART_SIZE");
        user.putPart(id, 3, ten).expect(400, "INVALID_PART");
        user.putPart(id, 2, ten).expect(200);
        user.putPart(id, 2, ten).expect(200);
        user.putPart(id, 2, "0123456789".getBytes()).expect(409, "PART_CONFLICT");
        assertThat(user.get("/uploads/" + id).body().get("receivedParts")).hasSize(1);
        TestUser stranger = register("stranger");
        stranger.get("/uploads/" + id).expect(404);
        stranger.putPart(id, 1, ten).expect(404);
        stranger.delete("/uploads/" + id).expect(404);
    }

    @Test
    void repeatedRequestsHaveOneEffect() {
        TestUser user = register("idem");
        Map<String, Object> request = Map.of("parentId", user.driveRoot(), "fileName", "x.txt", "sizeBytes", 3);
        UUID first = user.call("POST", "/uploads", request, "Idempotency-Key", "same-key-1").expect(201).uuid("id");
        assertThat(user.call("POST", "/uploads", request, "Idempotency-Key", "same-key-1").expect(201).uuid("id")).isEqualTo(first);
        user.call("POST", "/uploads", Map.of("parentId", user.driveRoot(), "fileName", "y.txt", "sizeBytes", 3), "Idempotency-Key", "same-key-1").expect(409, "IDEMPOTENCY_KEY_REUSED");
        assertThat(reserved(user)).isEqualTo(3);
        user.putPart(first, 1, "abc".getBytes()).expect(200);
        String one = user.post("/uploads/" + first + "/complete", null).expect(200).text("versionId");
        assertThat(user.post("/uploads/" + first + "/complete", null).expect(200).text("versionId")).isEqualTo(one);
        assertThat(used(user)).isEqualTo(3);
        user.delete("/uploads/" + first).expect(409, "UPLOAD_CLOSED");
    }

    @Test
    void cancellingReleasesTheReservationOnce() {
        TestUser user = register("cancel");
        UUID id = start(user, "x.bin", 1000).expect(201).uuid("id");
        user.putPart(id, 1, random(1000)).expect(200);
        user.delete("/uploads/" + id).expect(204);
        user.delete("/uploads/" + id).expect(204);
        assertThat(reserved(user)).isZero();
        user.putPart(id, 1, random(1000)).expect(409, "UPLOAD_CLOSED");
        user.post("/uploads/" + id + "/complete", null).expect(409, "UPLOAD_CLOSED");
    }

    @Test
    void cancelAndCompleteRaceHasOneWinner() throws Exception {
        TestUser user = register("race");
        for (int round = 0; round < 6; round++) {
            long before = used(user);
            UUID id = start(user, "r" + round, 100).expect(201).uuid("id");
            user.putPart(id, 1, random(100)).expect(200);
            List<Integer> results = together(() -> user.post("/uploads/" + id + "/complete", null).status(), () -> user.delete("/uploads/" + id).status());
            boolean completed = user.get("/uploads/" + id).text("status").equals("COMPLETED");
            assertThat(results).isEqualTo(completed ? List.of(200, 409) : List.of(409, 204));
            assertThat(used(user) - before).isEqualTo(completed ? 100 : 0);
            assertThat(reserved(user)).isZero();
        }
    }

    @Test
    void parallelCompletesPublishOneFile() throws Exception {
        TestUser user = register("double");
        UUID id = start(user, "once.txt", 100).expect(201).uuid("id");
        user.putPart(id, 1, random(100)).expect(200);
        Callable<Integer> complete = () -> user.post("/uploads/" + id + "/complete", null).status();
        assertThat(together(complete, complete, complete, complete)).contains(200).allMatch(s -> s == 200 || s == 409);
        assertThat(user.get("/workspaces/" + user.driveId() + "/files").body().get("items")).hasSize(1);
        assertThat(used(user)).isEqualTo(100);
    }

    /** Starting and finishing lock the same rows; in the wrong way they would block each other. */
    @Test
    @SuppressWarnings("unchecked")
    void manyUploadsOfOnePersonDoNotDisturbEachOther() throws Exception {
        TestUser user = register("busy");
        Callable<Integer>[] uploads = new Callable[6];
        Arrays.setAll(uploads, n -> () -> {
            for (int i = 0; i < 25; i++) {
                user.upload(user.driveRoot(), "note-" + n + "-" + i + ".txt", random(10));
            }
            return 25;
        });
        assertThat(together(uploads)).containsOnly(25);
        assertThat(reserved(user)).isZero();
        assertThat(used(user)).isEqualTo(6 * 25 * 10);
    }

    @Test
    void theQuotaCountsRunningUploads() {
        TestUser user = register("full");
        UUID first = start(user, "a", 100L * 1024 * 1024).expect(201).uuid("id");
        start(user, "b", 100L * 1024 * 1024).expect(409, "QUOTA_EXCEEDED");
        user.delete("/uploads/" + first).expect(204);
        start(user, "b", 100L * 1024 * 1024).expect(201);
        start(user, "c", 300L * 1024 * 1024).expect(413, "FILE_TOO_LARGE");
    }

    @Test
    void emptyFilesWork() {
        TestUser user = register("empty");
        UUID file = user.uploadReady(user.driveRoot(), "empty.txt", "");
        assertThat(user.download(file)).isEmpty();
    }

    @Test
    void namesTakenMeanwhileGetANumber() {
        TestUser user = register("names");
        UUID a = start(user, "same.txt", 1).expect(201).uuid("id");
        UUID b = start(user, "same.txt", 1).expect(201).uuid("id");
        user.putPart(a, 1, new byte[]{1}).expect(200);
        user.putPart(b, 1, new byte[]{2}).expect(200);
        user.post("/uploads/" + a + "/complete", null).expect(200);
        UUID second = user.post("/uploads/" + b + "/complete", null).expect(200).uuid("fileId");
        assertThat(user.item(second).get("name").asText()).isEqualTo("same (1).txt");
        start(user, "SAME.txt", 1).expect(409, "NAME_CONFLICT");
    }

    /** The object is complete, but the process "dies" before the database hears about it. */
    @Test
    void anUploadLostBetweenStorageAndDatabaseIsRecovered() {
        TestUser user = register("crash");
        UUID id = start(user, "crash.txt", 5).expect(201).uuid("id");
        user.putPart(id, 1, "hello".getBytes()).expect(200);
        doAnswer(call -> {
            call.callRealMethod();
            throw new StorageUnavailableException("answer lost", null);
        }).when(storage).completeMultipart(anyString(), anyString(), any(), anyLong());
        user.post("/uploads/" + id + "/complete", null).expect(503, "SERVICE_UNAVAILABLE");
        doCallRealMethod().when(storage).completeMultipart(anyString(), anyString(), any(), anyLong());
        assertThat(user.get("/uploads/" + id).text("status")).isEqualTo("FINALIZING");
        assertThat(user.get("/workspaces/" + user.driveId() + "/files").body().get("items")).isEmpty();
        user.delete("/uploads/" + id).expect(409, "UPLOAD_CLOSED");
        jdbc.sql("UPDATE upload_sessions SET finalize_lease_until = now() - interval '1 second' WHERE id = ?").param(id).update();
        uploads.cleanUp();
        TestUser.Answer done = user.get("/uploads/" + id);
        assertThat(done.text("status")).isEqualTo("COMPLETED");
        eventually("ready", () -> user.state(done.uuid("fileId")).equals("READY"));
        assertThat(user.download(done.uuid("fileId"))).isEqualTo("hello");
        assertThat(used(user)).isEqualTo(5);
        assertThat(reserved(user)).isZero();
    }

    @Test
    void expiredUploadsReleaseTheirBytes() {
        TestUser user = register("expire");
        UUID id = start(user, "old", 50).expect(201).uuid("id");
        jdbc.sql("UPDATE upload_sessions SET expires_at = now() - interval '1 minute' WHERE id = ?").param(id).update();
        user.putPart(id, 1, random(50)).expect(409, "UPLOAD_CLOSED");
        uploads.cleanUp();
        assertThat(user.get("/uploads/" + id).text("status")).isEqualTo("EXPIRED");
        assertThat(reserved(user)).isZero();
    }

    @Test
    void losingAccessDuringAnUploadFailsIt() {
        TestUser owner = register("owner");
        TestUser editor = register("editor");
        var team = owner.team("Team");
        editor.join(owner, team.uuid("id"), "EDITOR");
        UUID id = editor.startUpload(Map.of("parentId", team.uuid("rootFolderId"), "fileName", "x", "sizeBytes", 1)).expect(201).uuid("id");
        editor.putPart(id, 1, new byte[]{1}).expect(200);
        owner.delete("/workspaces/" + team.uuid("id") + "/members/" + editor.id).expect(204);
        assertThat(editor.post("/uploads/" + id + "/complete", null).expect(200).text("status")).isEqualTo("FAILED");
        assertThat(owner.get("/workspaces/" + team.uuid("id")).body().get("reservedBytes").asLong()).isZero();
        assertThat(owner.get("/workspaces/" + team.uuid("id") + "/files").body().get("items")).isEmpty();
    }
}
