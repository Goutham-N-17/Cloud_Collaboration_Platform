package com.collab;

import com.collab.common.StorageUnavailableException;
import com.collab.jobs.MaintenanceScheduler;
import com.collab.storage.ObjectStorage;
import com.collab.support.IntegrationTest;
import com.collab.support.TestUser;
import com.collab.worker.TaskExecutor;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Map;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doCallRealMethod;
import static org.mockito.Mockito.doThrow;

/** Security checks, previews, text search and what happens when a background job fails. */
class ProcessingIT extends IntegrationTest {
    // Assembled from two halves so that virus scanners do not react to this source file.
    private static final String EICAR = "X5O!P%@AP[4\\PZX54(P^)7CC)7}$EICAR-STANDARD-" + "ANTIVIRUS-TEST-FILE!$H+H*";

    @MockitoSpyBean
    ObjectStorage storage;
    @Autowired
    MaintenanceScheduler scheduler;
    @Autowired
    TaskExecutor tasks;

    private String preview(TestUser user, UUID file) { return user.get("/files/" + file + "/preview").body().path("status").asText(); }

    private TestUser.Answer previewDone(TestUser user, UUID file) {
        eventually("preview is done", () -> !preview(user, file).isEmpty() && !preview(user, file).equals("PENDING"));
        return user.get("/files/" + file + "/preview").expect(200);
    }

    private static byte[] png(int width, int height) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB), "png", out);
        return out.toByteArray();
    }

    private static byte[] pdf(String text) throws IOException {
        try (PDDocument document = new PDDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            PDPage page = new PDPage();
            document.addPage(page);
            try (PDPageContentStream content = new PDPageContentStream(document, page)) {
                content.beginText();
                content.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 12);
                content.newLineAtOffset(50, 700);
                content.showText(text);
                content.endText();
            }
            document.save(out);
            return out.toByteArray();
        }
    }

    @Test
    void imagesGetThumbnailsAndPreviews() throws IOException {
        TestUser user = register("image");
        UUID file = user.upload(user.driveRoot(), "photo.png", png(2000, 1000));
        eventually("ready", () -> user.state(file).equals("READY"));
        assertThat(previewDone(user, file).text("status")).isEqualTo("READY");
        eventually("thumbnail", () -> user.item(file).get("hasThumbnail").asBoolean());
        BufferedImage thumbnail = ImageIO.read(new ByteArrayInputStream(user.get("/files/" + file + "/thumbnail").expect(200).bytes()));
        assertThat(thumbnail.getWidth()).isEqualTo(256);
        assertThat(thumbnail.getHeight()).isEqualTo(128);
        assertThat(ImageIO.read(new ByteArrayInputStream(user.get("/files/" + file + "/preview/content").expect(200).bytes())).getWidth()).isEqualTo(1600);
    }

    @Test
    void pdfAndDocxTextIsSearchable() throws IOException {
        TestUser user = register("search");
        UUID pdf = user.upload(user.driveRoot(), "report.pdf", pdf("Quarterly zebra figures"));
        ByteArrayOutputStream docx = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(docx)) {
            zip.putNextEntry(new ZipEntry("[Content_Types].xml"));
            zip.write("<Types/>".getBytes());
            zip.putNextEntry(new ZipEntry("word/document.xml"));
            zip.write("<w:document xmlns:w=\"w\"><w:body><w:p><w:r><w:t>Giraffe budget</w:t></w:r></w:p></w:body></w:document>".getBytes());
        }
        UUID word = user.upload(user.driveRoot(), "plan.docx", docx.toByteArray());
        eventually("pdf text", () -> user.get("/files/search?q=zebra").body().get("items").findValuesAsText("id").contains(pdf.toString()));
        eventually("docx text", () -> user.get("/files/search?q=giraffe").body().get("items").findValuesAsText("id").contains(word.toString()));
        assertThat(user.get("/files/search?q=REPO").body().get("items")).hasSize(1);
        assertThat(user.get("/files/search?type=pdf").body().get("items")).hasSize(1);
        assertThat(user.get("/files/search?type=document").body().get("items")).hasSize(2);
        assertThat(user.get("/files/search?q=zebra&modifiedBefore=2000-01-01T00:00:00Z").body().get("items")).isEmpty();
        assertThat(user.get("/files/search?q=report&owner=" + user.name + "&folderId=" + user.driveRoot() + "&workspaceId=" + user.driveId()).body().get("items")).hasSize(1);
        assertThat(register("other").get("/files/search?q=zebra").body().get("items")).isEmpty();
        assertThat(previewDone(user, pdf).text("contentType")).isEqualTo("image/png");
        // A new version replaces the text of the old one.
        user.uploadTo(Map.of("fileId", pdf), "report.pdf", pdf("Annual walrus figures"));
        eventually("new text", () -> user.get("/files/search?q=walrus").body().get("items").size() == 1);
        assertThat(user.get("/files/search?q=zebra").body().get("items")).isEmpty();
    }

    @Test
    void aBrokenPdfFailsWithAReasonButStaysDownloadable() {
        TestUser user = register("broken");
        UUID file = user.uploadReady(user.driveRoot(), "broken.pdf", "%PDF-1.7 this is not really a PDF");
        TestUser.Answer preview = previewDone(user, file);
        assertThat(preview.text("status")).isEqualTo("FAILED");
        assertThat(preview.text("errorCode")).isEqualTo("INVALID_PDF");
        assertThat(user.download(file)).startsWith("%PDF");
        var jobs = user.get("/analytics/jobs").body().get("recent");
        assertThat(jobs.findValuesAsText("errorCode")).contains("INVALID_PDF");
        assertThat(jobs.toString()).doesNotContain("Exception");
        String id = jobs.get(0).get("id").asText();
        user.get("/jobs/" + id).expect(200);
        register("other").get("/jobs/" + id).expect(404);
    }

    @Test
    void unsupportedTypesSaySo() {
        TestUser user = register("zip");
        UUID file = user.uploadReady(user.driveRoot(), "data.bin", "\u0001\u0002\u0003");
        assertThat(previewDone(user, file).text("status")).isEqualTo("UNSUPPORTED");
    }

    @Test
    void malwareIsBlockedAndRefunded() {
        TestUser user = register("virus");
        UUID file = user.upload(user.driveRoot(), "invoice.txt", EICAR.getBytes());
        eventually("blocked", () -> user.state(file).equals("BLOCKED"));
        user.get("/files/" + file + "/download").expect(409, "FILE_BLOCKED");
        user.post("/files/" + file + "/download-url", null).expect(409, "FILE_BLOCKED");
        assertThat(user.drive().get("usedBytes").asLong()).isZero();
        assertThat(user.get("/notifications").body().toString()).contains("FILE_BLOCKED");
    }

    @Test
    void anInfectedNewVersionNeverReplacesTheCleanOne() {
        TestUser user = register("update");
        UUID file = user.uploadReady(user.driveRoot(), "doc.txt", "clean");
        user.uploadTo(Map.of("fileId", file), "doc.txt", EICAR.getBytes());
        eventually("rejected", () -> user.get("/files/" + file + "/versions").body().get(0).get("status").asText().equals("REJECTED"));
        assertThat(user.download(file)).isEqualTo("clean");
        String bad = user.get("/files/" + file + "/versions").body().get(0).get("id").asText();
        user.get("/files/" + file + "/versions/" + bad + "/download").expect(409, "FILE_BLOCKED");
        user.post("/files/" + file + "/versions/" + bad + "/restore", null).expect(409, "FILE_BLOCKED");
    }

    @Test
    void uncheckedFilesCannotBeOpened() throws Exception {
        TestUser user = register("wait");
        doThrow(new StorageUnavailableException("down", null)).when(storage).open(org.mockito.ArgumentMatchers.startsWith("objects/"), anyLong(), eq(777L));
        UUID file = user.upload(user.driveRoot(), "slow.bin", new byte[777]);
        user.get("/files/" + file + "/download").expect(409, "FILE_PROCESSING");
        assertThat(user.state(file)).isEqualTo("PROCESSING");
        eventually("the job gives up", () -> user.get("/analytics/jobs").body().get("recent").findValuesAsText("status").contains("DEAD_LETTERED"));
        user.get("/files/" + file + "/download").expect(409, "FILE_PROCESSING");
        assertThat(user.get("/analytics/jobs").body().get("recent").get(0).get("attempt").asInt()).isEqualTo(3);
        assertThat(user.get("/notifications").body().toString()).contains("FILE_CHECK_FAILED");

        // The storage is back: nothing happens at once, and later the check is requested again, but once.
        doCallRealMethod().when(storage).open(org.mockito.ArgumentMatchers.anyString(), anyLong(), anyLong());
        String checks = "SELECT count(*) FROM background_job_refs WHERE resource_id = ? AND job_type = 'FILE_INTEGRITY_CHECK'";
        scheduler.run();
        assertThat(jdbc.sql(checks).param(file).query(Integer.class).single()).isEqualTo(1);
        jdbc.sql("UPDATE background_job_refs SET completed_at = completed_at - interval '3 minutes' WHERE resource_id = ?").param(file).update();
        scheduler.run();
        scheduler.run();
        eventually("the file is available", () -> user.state(file).equals("READY"));
        assertThat(jdbc.sql(checks).param(file).query(Integer.class).single()).isEqualTo(2);
    }

    @Test
    void bytesDamagedInStorageAreDetected() {
        TestUser user = register("rot");
        doAnswer(call -> new ByteArrayInputStream(new byte[888])).when(storage).open(org.mockito.ArgumentMatchers.startsWith("objects/"), anyLong(), eq(888L));
        byte[] content = new byte[888];
        content[5] = 1;
        UUID file = user.upload(user.driveRoot(), "rot.bin", content);
        eventually("blocked", () -> user.state(file).equals("BLOCKED"));
        doCallRealMethod().when(storage).open(org.mockito.ArgumentMatchers.anyString(), anyLong(), anyLong());
        user.get("/files/" + file + "/download").expect(409, "FILE_BLOCKED");
        assertThat(user.drive().get("usedBytes").asLong()).isZero();
    }

    @Test
    void aRepeatedDeliveryChangesNothing() {
        TestUser user = register("again");
        UUID file = user.uploadReady(user.driveRoot(), "a.txt", "a");
        previewDone(user, file);
        long version = user.rowVersion(file);
        jdbc.sql("SELECT id FROM background_job_refs WHERE resource_id = ?").param(file).query(UUID.class).list().forEach(tasks::execute);
        assertThat(user.rowVersion(file)).isEqualTo(version);
        assertThat(user.get("/files/" + file + "/versions").body()).hasSize(1);
    }

    @Test
    void theTaskEndpointNeedsTheInternalToken() {
        TestUser user = register("internal");
        UUID file = user.uploadReady(user.driveRoot(), "a.txt", "a");
        UUID job = jdbc.sql("SELECT id FROM background_job_refs WHERE resource_id = ? LIMIT 1").param(file).query(UUID.class).single();
        String path = "/internal/v1/tasks/";
        user.send("POST", path + job, null, Map.of()).expect(404);
        user.send("POST", path + job, null, Map.of("X-Internal-Token", "wrong")).expect(404);
        Map<String, String> token = Map.of("X-Internal-Token", "test-internal-token-test-internal-token");
        user.send("POST", path + job, null, token).expect(200);
        user.send("POST", path + UUID.randomUUID(), null, token).expect(422, "UNKNOWN_TASK");
    }

    @Test
    void theDashboardAddsUp() {
        TestUser user = register("stats");
        UUID file = user.uploadReady(user.driveRoot(), "a.txt", "12345");
        user.download(file);
        user.post("/files/" + file + "/share-links", Map.of("expiresInDays", 1)).expect(201);
        var storageStats = user.get("/analytics/storage").expect(200).body();
        assertThat(storageStats.get("workspaces").get(0).get("usedBytes").asLong()).isEqualTo(5);
        assertThat(storageStats.get("types").get(0).get("category").asText()).isEqualTo("Documents");
        assertThat(storageStats.get("sharedFiles").asInt()).isEqualTo(1);
        var days = user.get("/analytics/activity").expect(200).body();
        assertThat(days).hasSize(14);
        assertThat(days.get(13).get("uploads").asInt()).isEqualTo(1);
        assertThat(days.get(13).get("downloads").asInt()).isEqualTo(1);
        user.get("/analytics/calls").expect(200);
    }

    @Test
    void reconciliationRepairsTheCounters() {
        TestUser user = register("repair");
        user.uploadReady(user.driveRoot(), "a.txt", "12345");
        jdbc.sql("UPDATE storage_quotas SET used_bytes = 999, reserved_bytes = 7 WHERE workspace_id = ?").param(user.driveId()).update();
        UUID job = UUID.randomUUID();
        jdbc.sql("INSERT INTO background_job_refs (id, idempotency_key, job_type, status, max_attempts, correlation_id, created_at) VALUES (?, ?, 'STORAGE_USAGE_RECONCILIATION', 'PENDING', 1, 'test', now())")
                .params(job, "test:" + job).update();
        tasks.execute(job);
        assertThat(user.drive().get("usedBytes").asLong()).isEqualTo(5);
        assertThat(user.drive().get("reservedBytes").asLong()).isZero();
    }
}
