package com.collab.upload;

import java.time.Instant;
import java.util.UUID;

/** A row of upload_sessions. */
public record UploadSession(UUID id, UUID workspaceId, UUID userId, UUID targetFileId, UUID targetParentId, String fileName, String contentType,
                            long expectedSize, int partSize, int partCount, UploadStatus status, String objectKey, String providerUploadId,
                            String fingerprint, Instant finalizeLeaseUntil, UUID resultFileId, UUID resultVersionId, String failureCode,
                            Instant createdAt, Instant expiresAt) {

    /** Every part is full except the last one. */
    public long sizeOfPart(int number) {
        return number < partCount ? partSize : expectedSize - (long) partSize * (partCount - 1);
    }
}
