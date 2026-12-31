package com.collab.upload;

import com.collab.common.ApiException;
import com.collab.common.CollabProperties;
import com.collab.common.Secrets;
import com.collab.common.StorageUnavailableException;
import com.collab.file.ActivityService;
import com.collab.file.FileEntry;
import com.collab.file.FileNames;
import com.collab.file.FileService;
import com.collab.jobs.JobService;
import com.collab.jobs.JobType;
import com.collab.sharing.AccessService;
import com.collab.sharing.PermissionLevel;
import com.collab.storage.ObjectStorage;
import com.collab.versioning.VersionService;
import com.collab.workspace.QuotaService;
import com.collab.workspace.WorkspaceService;
import org.apache.tika.Tika;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Resumable uploads.
 *
 * <p>INITIATED -> UPLOADING -> FINALIZING -> COMPLETED, or CANCELLED, EXPIRED, FAILED. Every
 * change of state happens under a row lock on the session. Leaving the open states releases the
 * reserved bytes, and since a terminal state is never left, that happens exactly once.
 *
 * <p>Object storage and PostgreSQL cannot commit together. FINALIZING marks the time in between:
 * if the process dies there, complete() can simply run again (see {@link #recoverStuck}).
 */
@Service
public class UploadService {
    private static final Logger log = LoggerFactory.getLogger(UploadService.class);

    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private final AccessService access;
    private final WorkspaceService workspaces;
    private final FileService files;
    private final VersionService versions;
    private final QuotaService quota;
    private final ObjectStorage storage;
    private final JobService jobs;
    private final ActivityService activity;
    private final CollabProperties.Upload settings;
    private final Tika tika = new Tika();

    public UploadService(JdbcClient jdbc, TransactionTemplate tx, AccessService access, WorkspaceService workspaces, FileService files, VersionService versions,
                         QuotaService quota, ObjectStorage storage, JobService jobs, ActivityService activity, CollabProperties properties) {
        this.jdbc = jdbc;
        this.tx = tx;
        this.access = access;
        this.workspaces = workspaces;
        this.files = files;
        this.versions = versions;
        this.quota = quota;
        this.storage = storage;
        this.jobs = jobs;
        this.activity = activity;
        this.settings = properties.upload();
    }

    public record PartView(int number, long sizeBytes, String checksum) { }

    public record SessionView(UUID id, UploadStatus status, String fileName, long sizeBytes, int partSize, int partCount, List<PartView> receivedParts,
                              Instant expiresAt, UUID fileId, UUID versionId, String failureCode) { }

    /** Exactly one of parentId (new file) and fileId (new version) is set. */
    public record Start(UUID parentId, UUID fileId, String fileName, long sizeBytes) { }

    // ---- start

    public SessionView start(UUID user, String idempotencyKey, Start request) {
        if ((request.parentId() == null) == (request.fileId() == null)) {
            throw ApiException.badRequest("INVALID_TARGET", "Give either a folder or a file as the target");
        }
        if (request.sizeBytes() > settings.maxFileSize()) {
            throw new ApiException(HttpStatus.PAYLOAD_TOO_LARGE, "FILE_TOO_LARGE", "Files may have at most " + settings.maxFileSize() / 1048576 + " MB");
        }
        String name = FileNames.clean(request.fileName());
        String fingerprint = Secrets.sha256Hex(request.parentId() + "\n" + request.fileId() + "\n" + name + "\n" + request.sizeBytes());
        UUID id = tx.execute(status -> {
            // Requests of one user with the same key take turns, so only the first creates a session.
            jdbc.sql("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))").param("upload:" + user + ":" + idempotencyKey).query((rs, i) -> 0).single();
            Optional<UploadSession> earlier = jdbc.sql("SELECT * FROM upload_sessions WHERE user_id = ? AND idempotency_key = ?")
                    .params(user, idempotencyKey).query(UploadSession.class).optional();
            if (earlier.isPresent()) {
                if (!earlier.get().fingerprint().equals(fingerprint)) {
                    throw ApiException.conflict("IDEMPOTENCY_KEY_REUSED", "This Idempotency-Key was used for a different upload");
                }
                return earlier.get().id();
            }
            return insert(user, idempotencyKey, request, name, fingerprint);
        });
        return get(user, id);
    }

    private UUID insert(UUID user, String key, Start request, String name, String fingerprint) {
        FileEntry target;
        if (request.fileId() != null) {
            target = access.require(user, request.fileId(), PermissionLevel.EDITOR).entry();
            if (target.isFolder()) {
                throw ApiException.badRequest("NOT_A_FILE", "The target is a folder");
            }
        } else {
            target = files.requireFolder(user, request.parentId(), PermissionLevel.EDITOR);
            if (files.nameTaken(target.id(), name)) {
                throw ApiException.conflict("NAME_CONFLICT", "An item with this name already exists here");
            }
        }
        Integer open = jdbc.sql("SELECT count(*) FROM upload_sessions WHERE user_id = ? AND status IN ('INITIATED', 'UPLOADING', 'FINALIZING')").param(user).query(Integer.class).single();
        if (open >= settings.maxActiveSessions()) {
            throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "TOO_MANY_UPLOADS", "Finish or cancel other uploads first");
        }
        quota.reserve(target.workspaceId(), request.sizeBytes());
        UUID id = UUID.randomUUID();
        int parts = (int) Math.max(1, Math.ceilDiv(request.sizeBytes(), (long) settings.partSize()));
        jdbc.sql("""
                INSERT INTO upload_sessions (id, workspace_id, user_id, target_file_id, target_parent_id, file_name, content_type, expected_size, part_size, part_count,
                                             status, object_key, idempotency_key, fingerprint, created_at, updated_at, expires_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'INITIATED', ?, ?, ?, now(), now(), ?)""")
                .params(id, target.workspaceId(), user, request.fileId(), request.parentId(), name, tika.detect(name), request.sizeBytes(), settings.partSize(), parts,
                        "objects/" + UUID.randomUUID(), key, fingerprint, Timestamp.from(Instant.now().plus(settings.sessionTtl()))).update();
        return id;
    }

    // ---- status

    private UploadSession find(UUID user, UUID id) {
        return jdbc.sql("SELECT * FROM upload_sessions WHERE id = ? AND user_id = ?").params(id, user).query(UploadSession.class).optional()
                .orElseThrow(() -> ApiException.notFound("Upload"));
    }

    private UploadSession lock(UUID id) {
        return jdbc.sql("SELECT * FROM upload_sessions WHERE id = ? FOR UPDATE").param(id).query(UploadSession.class).single();
    }

    public SessionView get(UUID user, UUID id) {
        return view(find(user, id));
    }

    private SessionView view(UploadSession s) {
        return new SessionView(s.id(), s.status(), s.fileName(), s.expectedSize(), s.partSize(), s.partCount(), parts(s.id()), s.expiresAt(),
                s.resultFileId(), s.resultVersionId(), s.failureCode());
    }

    private List<PartView> parts(UUID id) {
        return jdbc.sql("SELECT part_number AS number, size_bytes, checksum FROM upload_parts WHERE session_id = ? ORDER BY part_number").param(id).query(PartView.class).list();
    }

    public List<SessionView> open(UUID user) {
        return jdbc.sql("SELECT * FROM upload_sessions WHERE user_id = ? AND status IN ('INITIATED', 'UPLOADING', 'FINALIZING') ORDER BY created_at DESC LIMIT 100")
                .param(user).query(UploadSession.class).list().stream().map(this::view).toList();
    }

    // ---- parts

    /**
     * Receives one part. It is written to a temporary file first, so memory use does not depend on
     * the part size and only bytes with the right checksum ever reach object storage.
     */
    public PartView putPart(UUID user, UUID id, int number, String checksum, long declaredLength, InputStream body) throws IOException {
        UploadSession session = requireAccepting(find(user, id));
        if (number < 1 || number > session.partCount()) {
            throw ApiException.badRequest("INVALID_PART", "Parts are numbered from 1 to " + session.partCount());
        }
        long expected = session.sizeOfPart(number);
        if (declaredLength != expected) {
            throw ApiException.badRequest("INVALID_PART_SIZE", "Part " + number + " must have " + expected + " bytes");
        }
        Path file = Files.createTempFile("collab-part-", ".tmp");
        try {
            MessageDigest digest = Secrets.sha256();
            long received;
            try (OutputStream out = new DigestOutputStream(Files.newOutputStream(file), digest)) {
                received = body.transferTo(out);
            }
            String actual = Secrets.hex(digest.digest());
            if (received != expected || !actual.equalsIgnoreCase(checksum)) {
                throw ApiException.badRequest("CHECKSUM_MISMATCH", "Part " + number + " was damaged on the way. Send it again.");
            }
            Optional<PartView> known = parts(id).stream().filter(p -> p.number() == number).findFirst();
            if (known.isPresent()) {
                return requireSame(known.get(), actual);
            }
            String uploadId = session.providerUploadId() != null ? session.providerUploadId() : openMultipart(id);
            String partId = storage.putPart(session.objectKey(), uploadId, number, file);
            return tx.execute(status -> {
                requireAccepting(lock(id));
                jdbc.sql("INSERT INTO upload_parts (session_id, part_number, size_bytes, checksum, storage_part_id, created_at) VALUES (?, ?, ?, ?, ?, now()) ON CONFLICT DO NOTHING")
                        .params(id, number, expected, actual, partId).update();
                jdbc.sql("UPDATE upload_sessions SET status = 'UPLOADING', updated_at = now() WHERE id = ?").param(id).update();
                PartView stored = parts(id).stream().filter(p -> p.number() == number).findFirst().orElseThrow();
                return requireSame(stored, actual);
            });
        } finally {
            Files.deleteIfExists(file);
        }
    }

    private static PartView requireSame(PartView stored, String checksum) {
        if (!stored.checksum().equals(checksum)) {
            throw ApiException.conflict("PART_CONFLICT", "Part " + stored.number() + " was already received with different content");
        }
        return stored;
    }

    private static UploadSession requireAccepting(UploadSession session) {
        if (!session.status().acceptsParts() || session.expiresAt().isBefore(Instant.now())) {
            throw ApiException.conflict("UPLOAD_CLOSED", "This upload no longer accepts data (" + session.status() + ")");
        }
        return session;
    }

    /** The row lock lets exactly one of several parallel first parts start the provider upload. */
    private String openMultipart(UUID id) {
        return tx.execute(status -> {
            UploadSession session = requireAccepting(lock(id));
            if (session.providerUploadId() != null) {
                return session.providerUploadId();
            }
            String uploadId = storage.startMultipart(session.objectKey(), session.contentType());
            jdbc.sql("UPDATE upload_sessions SET provider_upload_id = ?, status = 'UPLOADING', updated_at = now() WHERE id = ?").params(uploadId, id).update();
            return uploadId;
        });
    }

    // ---- complete

    public SessionView complete(UUID user, UUID id) {
        find(user, id);
        finish(id);
        return get(user, id);
    }

    private void finish(UUID id) {
        UploadSession claimed = tx.execute(status -> claimFinalizing(id));
        if (claimed == null) {
            return;
        }
        List<ObjectStorage.Part> parts = jdbc.sql("SELECT part_number AS number, storage_part_id AS id FROM upload_parts WHERE session_id = ? ORDER BY part_number")
                .param(id).query(ObjectStorage.Part.class).list();
        storage.completeMultipart(claimed.objectKey(), claimed.providerUploadId(), parts, claimed.expectedSize());
        long stored = storage.size(claimed.objectKey()).orElse(-1);
        if (stored != claimed.expectedSize()) {
            tx.executeWithoutResult(status -> close(lock(id), UploadStatus.FAILED, "SIZE_MISMATCH"));
            throw ApiException.conflict("UPLOAD_FAILED", "The stored file is incomplete. Upload it again.");
        }
        tx.executeWithoutResult(status -> publish(id));
    }

    /** Returns null when the upload is already complete. */
    private UploadSession claimFinalizing(UUID id) {
        UploadSession session = lock(id);
        if (session.status() == UploadStatus.COMPLETED) {
            return null;
        }
        if (session.status().isTerminal()) {
            throw ApiException.conflict("UPLOAD_CLOSED", "This upload cannot be completed (" + session.status() + ")");
        }
        if (session.status() == UploadStatus.FINALIZING && session.finalizeLeaseUntil().isAfter(Instant.now())) {
            throw ApiException.conflict("UPLOAD_FINALIZING", "This upload is being completed right now");
        }
        List<PartView> parts = parts(id);
        if (parts.size() != session.partCount() || parts.stream().mapToLong(PartView::sizeBytes).sum() != session.expectedSize()) {
            throw ApiException.conflict("UPLOAD_INCOMPLETE", (session.partCount() - parts.size()) + " part(s) are missing");
        }
        jdbc.sql("UPDATE upload_sessions SET status = 'FINALIZING', finalize_lease_until = ?, updated_at = now() WHERE id = ?")
                .params(Timestamp.from(Instant.now().plus(settings.finalizeLease())), id).update();
        return session;
    }

    /** File, version, quota, session and the first background job become visible together or not at all. */
    private void publish(UUID id) {
        UUID workspace = jdbc.sql("SELECT workspace_id FROM upload_sessions WHERE id = ?").param(id).query(UUID.class).single();
        workspaces.lock(workspace);
        UploadSession session = lock(id);
        if (session.status() != UploadStatus.FINALIZING) {
            return;
        }
        UUID target = session.targetFileId() != null ? session.targetFileId() : session.targetParentId();
        FileEntry entry;
        try {
            // Rights may have been withdrawn, or the target deleted, since the upload started.
            entry = access.require(session.userId(), target, PermissionLevel.EDITOR).entry();
        } catch (ApiException e) {
            close(session, UploadStatus.FAILED, "TARGET_UNAVAILABLE");
            return;
        }
        UUID object = UUID.randomUUID();
        String checksum = Secrets.sha256Hex(String.join("", parts(id).stream().map(PartView::checksum).toList()));
        jdbc.sql("INSERT INTO storage_objects (id, object_key, size_bytes, content_type, parts_checksum, status, created_at) VALUES (?, ?, ?, ?, ?, 'QUARANTINED', now())")
                .params(object, session.objectKey(), session.expectedSize(), session.contentType(), checksum).update();
        boolean newFile = session.targetFileId() == null;
        UUID file = newFile ? files.createFile(entry.workspaceId(), entry.id(), session.fileName(), session.userId(), session.contentType()) : entry.id();
        UUID version = versions.add(file, object, session.expectedSize(), session.userId(), null);
        quota.commit(session.workspaceId(), session.expectedSize());
        jdbc.sql("UPDATE upload_sessions SET status = 'COMPLETED', result_file_id = ?, result_version_id = ?, updated_at = now() WHERE id = ?").params(file, version, id).update();
        jobs.enqueue(JobType.FILE_INTEGRITY_CHECK, "file_integrity_check:" + version, file, version, session.workspaceId(), Map.of());
        versions.scheduleCleanup(file, session.workspaceId(), version);
        activity.record(session.workspaceId(), file, newFile ? session.fileName() : entry.name(), session.userId(), newFile ? "UPLOADED" : "NEW_VERSION");
    }

    // ---- ending without a file

    public void cancel(UUID user, UUID id) {
        find(user, id);
        tx.executeWithoutResult(status -> {
            UploadSession session = lock(id);
            if (session.status() == UploadStatus.CANCELLED) {
                return;
            }
            // Once finalizing has begun, completing wins; the user can delete the file afterwards.
            if (!session.status().acceptsParts()) {
                throw ApiException.conflict("UPLOAD_CLOSED", "This upload can no longer be cancelled (" + session.status() + ")");
            }
            close(session, UploadStatus.CANCELLED, null);
        });
        removeRemains(id);
    }

    /** The session is locked and not terminal. */
    private void close(UploadSession session, UploadStatus end, String failure) {
        if (session.status().isTerminal()) {
            return;
        }
        quota.release(session.workspaceId(), session.expectedSize());
        jdbc.sql("UPDATE upload_sessions SET status = ?, failure_code = ?, updated_at = now() WHERE id = ?").params(end.name(), failure, session.id()).update();
    }

    /** Best effort; what remains is found again by {@link #cleanUp}, which looks for the provider ID. */
    private void removeRemains(UUID id) {
        UploadSession session = jdbc.sql("SELECT * FROM upload_sessions WHERE id = ?").param(id).query(UploadSession.class).single();
        if (session.providerUploadId() == null) {
            return;
        }
        try {
            storage.abortMultipart(session.objectKey(), session.providerUploadId());
            storage.delete(session.objectKey());
            jdbc.sql("UPDATE upload_sessions SET provider_upload_id = NULL WHERE id = ?").param(id).update();
        } catch (StorageUnavailableException e) {
            log.warn("Upload {} is closed, its parts will be removed later", id);
        }
    }

    // ---- maintenance

    public int cleanUp() {
        recoverStuck();
        List<UUID> expired = jdbc.sql("SELECT id FROM upload_sessions WHERE status IN ('INITIATED', 'UPLOADING') AND expires_at < now() ORDER BY expires_at LIMIT 100").query(UUID.class).list();
        for (UUID id : expired) {
            tx.executeWithoutResult(status -> {
                UploadSession session = lock(id);
                if (session.status().acceptsParts()) {
                    close(session, UploadStatus.EXPIRED, null);
                }
            });
        }
        // A part that was in flight while the session closed may arrive late, so wait a little.
        jdbc.sql("SELECT id FROM upload_sessions WHERE status IN ('CANCELLED', 'EXPIRED', 'FAILED') AND provider_upload_id IS NOT NULL AND (updated_at < now() - interval '5 minutes' OR status = 'EXPIRED') LIMIT 100")
                .query(UUID.class).list().forEach(this::removeRemains);
        return expired.size();
    }

    /** Finishes uploads whose process died between object storage and the database. */
    public void recoverStuck() {
        List<UUID> stuck = jdbc.sql("SELECT id FROM upload_sessions WHERE status = 'FINALIZING' AND finalize_lease_until < now() LIMIT 20").query(UUID.class).list();
        for (UUID id : stuck) {
            try {
                finish(id);
                log.info("Recovered upload {}", id);
            } catch (ApiException e) {
                log.info("Upload {} was not recovered: {}", id, e.code());
            }
        }
    }
}
