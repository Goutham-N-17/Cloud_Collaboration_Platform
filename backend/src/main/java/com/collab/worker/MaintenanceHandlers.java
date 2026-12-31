package com.collab.worker;

import com.collab.file.FileService;
import com.collab.jobs.JobRef;
import com.collab.jobs.JobType;
import com.collab.storage.ObjectStorage;
import com.collab.upload.UploadService;
import com.collab.versioning.VersionService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

final class MaintenanceHandlers {
    private static final Logger log = LoggerFactory.getLogger(MaintenanceHandlers.class);

    private MaintenanceHandlers() { }

    /** Removes the bytes of an object that no version refers to, or that was rejected. */
    @Component
    static class FileCleanup implements TaskHandler {
        private final JdbcClient jdbc;
        private final ObjectStorage storage;

        FileCleanup(JdbcClient jdbc, ObjectStorage storage) {
            this.jdbc = jdbc;
            this.storage = storage;
        }

        @Override
        public JobType type() { return JobType.FILE_CLEANUP; }

        @Override
        public Runnable run(JobRef job) {
            UUID object = job.resourceId();
            // DELETING is set together with the last reference going away, and no new one can be added after that.
            Optional<String> key = jdbc.sql("""
                    SELECT object_key FROM storage_objects o WHERE id = ? AND (status = 'REJECTED'
                        OR status = 'DELETING' AND NOT EXISTS (SELECT 1 FROM file_versions v WHERE v.object_id = o.id))""")
                    .param(object).query(String.class).optional();
            if (key.isEmpty()) {
                return NOTHING;
            }
            storage.delete(key.get());
            for (String name : List.of("thumbnail.png", "preview.png", "preview.txt", "text.txt")) {
                storage.delete(DerivativeHandlers.key(object, name));
            }
            // The row of a rejected object stays, because its version still shows what happened.
            return () -> jdbc.sql("DELETE FROM storage_objects WHERE id = ? AND status = 'DELETING'").param(object).update();
        }
    }

    @Component
    static class ExpiredUploads implements TaskHandler {
        private final UploadService uploads;

        ExpiredUploads(UploadService uploads) {
            this.uploads = uploads;
        }

        @Override
        public JobType type() { return JobType.EXPIRED_UPLOAD_CLEANUP; }

        @Override
        public Runnable run(JobRef job) {
            uploads.cleanUp();
            return NOTHING;
        }
    }

    @Component
    static class RecycleBin implements TaskHandler {
        private final FileService files;

        RecycleBin(FileService files) {
            this.files = files;
        }

        @Override
        public JobType type() { return JobType.RECYCLE_BIN_CLEANUP; }

        @Override
        public Runnable run(JobRef job) {
            for (int batch = 0; batch < 50 && files.purgeExpired() > 0; batch++) {
                log.info("Purged a batch of expired trash");
            }
            return NOTHING;
        }
    }

    @Component
    static class OldVersions implements TaskHandler {
        private final VersionService versions;

        OldVersions(VersionService versions) {
            this.versions = versions;
        }

        @Override
        public JobType type() { return JobType.VERSION_CLEANUP; }

        @Override
        public Runnable run(JobRef job) {
            return () -> versions.deleteOld(job.resourceId());
        }
    }

    /** Recomputes the quota counters from the versions and open uploads they summarize. */
    @Component
    static class UsageReconciliation implements TaskHandler {
        private final JdbcClient jdbc;
        private final TransactionTemplate tx;

        UsageReconciliation(JdbcClient jdbc, TransactionTemplate tx) {
            this.jdbc = jdbc;
            this.tx = tx;
        }

        private record Usage(long used, long reserved) { }

        @Override
        public JobType type() { return JobType.STORAGE_USAGE_RECONCILIATION; }

        @Override
        public Runnable run(JobRef job) {
            jdbc.sql("SELECT workspace_id FROM storage_quotas").query(UUID.class).list().forEach(id -> tx.executeWithoutResult(status -> reconcile(id)));
            return NOTHING;
        }

        private void reconcile(UUID workspace) {
            // Every change of usage holds this row lock until it commits, so both sides are consistent here.
            Usage stored = jdbc.sql("SELECT used_bytes AS used, reserved_bytes AS reserved FROM storage_quotas WHERE workspace_id = ? FOR UPDATE").param(workspace).query(Usage.class).single();
            Usage actual = jdbc.sql("""
                    SELECT (SELECT coalesce(sum(v.charged_bytes), 0) FROM file_versions v JOIN file_entries f ON f.id = v.file_id WHERE f.workspace_id = :w)::bigint AS used,
                           (SELECT coalesce(sum(expected_size), 0) FROM upload_sessions WHERE workspace_id = :w AND status IN ('INITIATED', 'UPLOADING', 'FINALIZING'))::bigint AS reserved""")
                    .param("w", workspace).query(Usage.class).single();
            if (!stored.equals(actual)) {
                log.warn("Correcting usage of workspace {}: {} -> {}", workspace, stored, actual);
                jdbc.sql("UPDATE storage_quotas SET used_bytes = ?, reserved_bytes = ?, limit_bytes = greatest(limit_bytes, ?) WHERE workspace_id = ?")
                        .params(actual.used(), actual.reserved(), actual.used() + actual.reserved(), workspace).update();
            }
        }
    }
}
