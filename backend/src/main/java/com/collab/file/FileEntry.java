package com.collab.file;

import java.time.Instant;
import java.util.UUID;

/** A row of file_entries: a folder or a file. */
public record FileEntry(UUID id, UUID workspaceId, UUID parentId, String name, String type, UUID ownerId, String contentType,
                        long sizeBytes, UUID currentVersionId, Instant createdAt, Instant modifiedAt, Instant deletedAt,
                        UUID trashRootId, long rowVersion) {
    public boolean isFolder() {
        return "FOLDER".equals(type);
    }

    public boolean isRoot() {
        return parentId == null;
    }
}
