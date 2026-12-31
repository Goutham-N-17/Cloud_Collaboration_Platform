package com.collab.versioning;

import com.collab.common.ApiException;
import com.collab.common.CollabProperties;
import com.collab.file.ActivityService;
import com.collab.file.FileEntry;
import com.collab.jobs.JobService;
import com.collab.jobs.JobType;
import com.collab.sharing.AccessService;
import com.collab.sharing.PermissionLevel;
import com.collab.workspace.QuotaService;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Immutable versions. A version becomes the current one only after its bytes passed all checks. */
@Service
public class VersionService {
    private final JdbcClient jdbc;
    private final AccessService access;
    private final QuotaService quota;
    private final JobService jobs;
    private final ActivityService activity;
    private final int maxVersions;

    public VersionService(JdbcClient jdbc, AccessService access, QuotaService quota, JobService jobs, ActivityService activity, CollabProperties properties) {
        this.jdbc = jdbc;
        this.access = access;
        this.quota = quota;
        this.jobs = jobs;
        this.activity = activity;
        this.maxVersions = properties.retention().maxVersions();
    }

    public record VersionView(UUID id, int versionNumber, long sizeBytes, String status, String checksum, Integer restoredFrom,
                              UUID createdBy, String createdByName, Instant createdAt, boolean current) { }

    /** Everything needed to work with the bytes of one version. */
    public record Content(UUID versionId, UUID fileId, UUID workspaceId, String fileName, int versionNumber, UUID createdBy, UUID objectId,
                          String objectKey, long sizeBytes, String contentType, String status, String partsChecksum, String checksum) {
        public Content requireAvailable() {
            switch (status) {
                case "AVAILABLE" -> { return this; }
                case "QUARANTINED" -> throw ApiException.conflict("FILE_PROCESSING", "This file is still being checked. Try again in a moment.");
                default -> throw ApiException.conflict("FILE_BLOCKED", "This file did not pass the security checks and cannot be opened");
            }
        }
    }

    private static final String CONTENT = """
            SELECT v.id AS version_id, v.file_id, f.workspace_id, f.name AS file_name, v.version_number, v.created_by, o.id AS object_id, o.object_key,
                   o.size_bytes, o.content_type, o.status, o.parts_checksum, o.checksum
            FROM file_versions v JOIN storage_objects o ON o.id = v.object_id JOIN file_entries f ON f.id = v.file_id
            """;

    /** Empty when the version was deleted in the meantime. */
    public java.util.Optional<Content> content(UUID versionId) {
        return jdbc.sql(CONTENT + "WHERE v.id = ?").param(versionId).query(Content.class).optional();
    }

    public Content currentContent(FileEntry file) {
        if (file.isFolder()) {
            throw ApiException.badRequest("NOT_A_FILE", "Folders have no content");
        }
        if (file.currentVersionId() != null) {
            return content(file.currentVersionId()).orElseThrow(() -> ApiException.notFound("Version")).requireAvailable();
        }
        return jdbc.sql(CONTENT + "WHERE v.file_id = ? ORDER BY v.version_number DESC LIMIT 1").param(file.id()).query(Content.class).optional()
                .orElseThrow(() -> ApiException.notFound("Version")).requireAvailable();
    }

    public Content versionContent(UUID fileId, UUID versionId) {
        return content(versionId).filter(c -> c.fileId().equals(fileId)).orElseThrow(() -> ApiException.notFound("Version")).requireAvailable();
    }

    public List<VersionView> list(UUID user, UUID fileId) {
        access.require(user, fileId, PermissionLevel.VIEWER);
        return jdbc.sql("""
                SELECT v.id, v.version_number, v.size_bytes, o.status, o.checksum, v.restored_from, v.created_by, p.display_name AS created_by_name, v.created_at,
                       v.id IS NOT DISTINCT FROM f.current_version_id AS current
                FROM file_versions v JOIN storage_objects o ON o.id = v.object_id JOIN file_entries f ON f.id = v.file_id
                JOIN user_profiles p ON p.user_id = v.created_by WHERE v.file_id = ? ORDER BY v.version_number DESC""")
                .param(fileId).query(VersionView.class).list();
    }

    /** Adds the next version. The file row lock keeps version numbers gapless under concurrency. */
    @Transactional(propagation = Propagation.MANDATORY)
    public UUID add(UUID fileId, UUID objectId, long size, UUID author, Integer restoredFrom) {
        jdbc.sql("SELECT id FROM file_entries WHERE id = ? FOR UPDATE").param(fileId).query(UUID.class).single();
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                INSERT INTO file_versions (id, file_id, version_number, object_id, size_bytes, charged_bytes, restored_from, created_by, created_at)
                VALUES (:id, :file, (SELECT coalesce(max(version_number), 0) + 1 FROM file_versions WHERE file_id = :file), :object, :size, :size, :from, :author, now())""")
                .param("id", id).param("file", fileId).param("object", objectId).param("size", size).param("from", restoredFrom).param("author", author).update();
        return id;
    }

    /** Makes a checked version current, unless a newer checked one already is. */
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean promote(UUID versionId) {
        int updated = jdbc.sql("""
                UPDATE file_entries f SET current_version_id = v.id, size_bytes = v.size_bytes, content_type = o.content_type,
                       modified_at = now(), row_version = f.row_version + 1
                FROM file_versions v JOIN storage_objects o ON o.id = v.object_id
                WHERE v.id = ? AND f.id = v.file_id AND o.status = 'AVAILABLE'
                  AND v.version_number > coalesce((SELECT c.version_number FROM file_versions c WHERE c.id = f.current_version_id), 0)""")
                .param(versionId).update();
        if (updated == 1) {
            scheduleDerivatives(versionId);
        }
        return updated == 1;
    }

    /** Thumbnail, preview and searchable text are made in the background; none of them blocks the file. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void scheduleDerivatives(UUID versionId) {
        Content content = content(versionId).orElseThrow();
        for (String type : List.of("THUMBNAIL", "PREVIEW")) {
            jdbc.sql("INSERT INTO file_previews (id, version_id, preview_type, status, updated_at) VALUES (?, ?, ?, 'PENDING', now()) ON CONFLICT (version_id, preview_type) DO NOTHING")
                    .params(UUID.randomUUID(), versionId, type).update();
        }
        for (JobType type : List.of(JobType.FILE_THUMBNAIL_GENERATION, JobType.FILE_PREVIEW_GENERATION, JobType.FILE_TEXT_EXTRACTION)) {
            jobs.enqueue(type, type.name().toLowerCase() + ":" + versionId, content.fileId(), versionId, content.workspaceId(), Map.of());
        }
    }

    /** Restoring copies the reference to the old bytes into a new version; history stays as it was. */
    @Transactional
    public UUID restore(UUID user, UUID fileId, UUID versionId) {
        FileEntry file = access.require(user, fileId, PermissionLevel.EDITOR).entry();
        Content old = versionContent(fileId, versionId);
        lockLiveObject(old.objectId());
        if (versionId.equals(file.currentVersionId())) {
            throw ApiException.conflict("ALREADY_CURRENT", "This is already the current version");
        }
        quota.charge(file.workspaceId(), old.sizeBytes());
        UUID created = add(fileId, old.objectId(), old.sizeBytes(), user, old.versionNumber());
        promote(created);
        scheduleCleanup(fileId, file.workspaceId(), created);
        activity.record(file, user, "VERSION_RESTORED");
        return created;
    }

    /** Stops a cleanup from deleting bytes that are about to get a new reference. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void lockLiveObject(UUID objectId) {
        jdbc.sql("SELECT id FROM storage_objects WHERE id = ? AND status = 'AVAILABLE' FOR SHARE").param(objectId).query(UUID.class).optional()
                .orElseThrow(() -> ApiException.notFound("Version"));
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void scheduleCleanup(UUID fileId, UUID workspaceId, UUID versionId) {
        Integer count = jdbc.sql("SELECT count(*) FROM file_versions WHERE file_id = ?").param(fileId).query(Integer.class).single();
        if (count > maxVersions) {
            jobs.enqueue(JobType.VERSION_CLEANUP, "version_cleanup:" + versionId, fileId, null, workspaceId, Map.of());
        }
    }

    /** Refuses the bytes for good, refunds them and removes the object. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void reject(Content content) {
        int changed = jdbc.sql("UPDATE storage_objects SET status = 'REJECTED' WHERE id = ? AND status = 'QUARANTINED'").param(content.objectId()).update();
        if (changed == 1) {
            refund(content.workspaceId(), List.of(content.versionId()));
            jobs.enqueue(JobType.FILE_CLEANUP, "file_cleanup:" + content.objectId(), content.objectId(), null, content.workspaceId(), Map.of());
        }
    }

    private void refund(UUID workspace, List<UUID> versions) {
        Long bytes = jdbc.sql("WITH old AS (SELECT id, charged_bytes FROM file_versions WHERE id IN (:ids) FOR UPDATE), done AS (UPDATE file_versions v SET charged_bytes = 0 FROM old WHERE v.id = old.id) SELECT coalesce(sum(charged_bytes), 0) FROM old")
                .param("ids", versions).query(Long.class).single();
        quota.refund(workspace, bytes);
    }

    /** Deletes version rows, refunds their bytes and schedules removal of objects nobody refers to any more. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void delete(UUID workspace, List<UUID> versions) {
        if (versions.isEmpty()) {
            return;
        }
        refund(workspace, versions);
        List<UUID> objects = jdbc.sql("DELETE FROM file_versions WHERE id IN (:ids) RETURNING object_id").param("ids", versions).query(UUID.class).list();
        List<UUID> orphans = jdbc.sql("""
                UPDATE storage_objects o SET status = 'DELETING' WHERE o.id IN (:ids) AND o.status <> 'DELETING'
                AND NOT EXISTS (SELECT 1 FROM file_versions v WHERE v.object_id = o.id) RETURNING o.id""")
                .param("ids", objects).query(UUID.class).list();
        for (UUID object : orphans) {
            jobs.enqueue(JobType.FILE_CLEANUP, "file_cleanup:" + object, object, null, workspace, Map.of());
        }
    }

    /** Keeps the newest versions and always the current one. */
    @Transactional
    public int deleteOld(UUID fileId) {
        UUID workspace = jdbc.sql("SELECT workspace_id FROM file_entries WHERE id = ? FOR UPDATE").param(fileId).query(UUID.class).optional().orElse(null);
        if (workspace == null) {
            return 0;
        }
        List<UUID> old = jdbc.sql("""
                SELECT v.id FROM file_versions v JOIN file_entries f ON f.id = v.file_id
                WHERE v.file_id = ? AND v.id IS DISTINCT FROM f.current_version_id ORDER BY v.version_number DESC OFFSET ?""")
                .params(fileId, maxVersions - 1).query(UUID.class).list();
        delete(workspace, old);
        return old.size();
    }
}
