package com.collab.worker;

import com.collab.common.Secrets;
import com.collab.jobs.JobRef;
import com.collab.jobs.JobService;
import com.collab.jobs.JobType;
import com.collab.notification.NotificationService;
import com.collab.storage.ObjectStorage;
import com.collab.versioning.VersionService;
import com.collab.versioning.VersionService.Content;
import org.apache.tika.Tika;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Map;
import java.util.Optional;

/** The two checks between an upload and its publication: integrity first, then malware. */
final class SecurityCheckHandlers {
    private SecurityCheckHandlers() { }

    @Component
    static class IntegrityCheck implements TaskHandler {
        private final VersionService versions;
        private final ObjectStorage storage;
        private final JobService jobs;
        private final NotificationService notifications;
        private final JdbcClient jdbc;
        private final Tika tika = new Tika();

        IntegrityCheck(VersionService versions, ObjectStorage storage, JobService jobs, NotificationService notifications, JdbcClient jdbc) {
            this.versions = versions;
            this.storage = storage;
            this.jobs = jobs;
            this.notifications = notifications;
            this.jdbc = jdbc;
        }

        @Override
        public JobType type() { return JobType.FILE_INTEGRITY_CHECK; }

        /** Reads the stored object back and compares it with the checksums of the received parts. */
        @Override
        public Runnable run(JobRef job) throws IOException {
            Optional<Content> found = versions.content(job.versionId());
            if (found.isEmpty() || !"QUARANTINED".equals(found.get().status())) {
                return NOTHING;
            }
            Content content = found.get();
            int partSize = jdbc.sql("SELECT part_size FROM upload_sessions WHERE result_version_id = ?").param(job.versionId()).query(Integer.class).single();
            MessageDigest whole = Secrets.sha256();
            StringBuilder partSums = new StringBuilder();
            byte[] head = new byte[0];
            long total = 0;
            try (InputStream in = storage.open(content.objectKey(), 0, content.sizeBytes())) {
                byte[] buffer = new byte[64 * 1024];
                MessageDigest part = Secrets.sha256();
                int inPart = 0;
                for (int n = in.read(buffer, 0, Math.min(buffer.length, partSize)); n > 0; n = in.read(buffer, 0, Math.min(buffer.length, partSize - inPart))) {
                    if (total == 0) {
                        head = Arrays.copyOf(buffer, n);
                    }
                    whole.update(buffer, 0, n);
                    part.update(buffer, 0, n);
                    total += n;
                    inPart += n;
                    if (inPart == partSize) {
                        partSums.append(Secrets.hex(part.digest()));
                        inPart = 0;
                    }
                }
                if (inPart > 0 || total == 0) {
                    partSums.append(Secrets.hex(part.digest()));
                }
            }
            if (total != content.sizeBytes() || !Secrets.sha256Hex(partSums.toString()).equals(content.partsChecksum())) {
                throw TaskFailure.permanent("INTEGRITY_MISMATCH", "The stored file differs from what was uploaded. Upload it again.");
            }
            String checksum = Secrets.hex(whole.digest());
            // The type is decided by the content, not by what the uploader claims.
            String contentType = tika.detect(head, content.fileName());
            return () -> {
                jdbc.sql("UPDATE storage_objects SET checksum = ?, content_type = ? WHERE id = ?").params(checksum, contentType, content.objectId()).update();
                jobs.enqueue(JobType.FILE_VIRUS_SCAN, "file_virus_scan:" + content.versionId(), content.fileId(), content.versionId(), content.workspaceId(), Map.of());
            };
        }

        @Override
        public void failed(JobRef job, String code, String message) {
            versions.content(job.versionId()).ifPresent(content -> {
                if ("INTEGRITY_MISMATCH".equals(code)) {
                    versions.reject(content);
                }
                notifications.notify(content.createdBy(), "FILE_CHECK_FAILED", Map.of("file", content.fileName(), "reason", message == null ? "" : message), "check:" + content.versionId() + ":" + code);
            });
        }
    }

    @Component
    static class VirusScan implements TaskHandler {
        private final VersionService versions;
        private final ObjectStorage storage;
        private final MalwareScanner scanner;
        private final NotificationService notifications;
        private final JdbcClient jdbc;

        VirusScan(VersionService versions, ObjectStorage storage, MalwareScanner scanner, NotificationService notifications, JdbcClient jdbc) {
            this.versions = versions;
            this.storage = storage;
            this.scanner = scanner;
            this.notifications = notifications;
            this.jdbc = jdbc;
        }

        @Override
        public JobType type() { return JobType.FILE_VIRUS_SCAN; }

        @Override
        public Runnable run(JobRef job) {
            Optional<Content> found = versions.content(job.versionId());
            if (found.isEmpty() || !"QUARANTINED".equals(found.get().status())) {
                return NOTHING;
            }
            Content content = found.get();
            Optional<String> malware;
            try (InputStream in = storage.open(content.objectKey(), 0, content.sizeBytes())) {
                malware = scanner.scan(in);
            } catch (IOException e) {
                throw TaskFailure.temporary("SCANNER_UNAVAILABLE", "The malware scanner did not answer. The file stays locked until it was checked.", e);
            }
            if (malware.isPresent()) {
                return () -> {
                    versions.reject(content);
                    notifications.notify(content.createdBy(), "FILE_BLOCKED", Map.of("file", content.fileName(), "reason", malware.get()), "blocked:" + content.versionId());
                };
            }
            return () -> {
                jdbc.sql("UPDATE storage_objects SET status = 'AVAILABLE' WHERE id = ? AND status = 'QUARANTINED'").param(content.objectId()).update();
                versions.promote(content.versionId());
            };
        }

        /** Without a verdict the file stays quarantined. */
        @Override
        public void failed(JobRef job, String code, String message) {
            versions.content(job.versionId()).ifPresent(content -> notifications.notify(content.createdBy(), "FILE_CHECK_FAILED",
                    Map.of("file", content.fileName(), "reason", message == null ? "" : message), "check:" + content.versionId() + ":" + code));
        }
    }
}
