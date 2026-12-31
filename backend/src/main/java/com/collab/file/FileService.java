package com.collab.file;

import com.collab.common.ApiException;
import com.collab.common.AuditService;
import com.collab.common.CollabProperties;
import com.collab.sharing.AccessService;
import com.collab.sharing.AccessService.Access;
import com.collab.sharing.PermissionLevel;
import com.collab.versioning.VersionService;
import com.collab.workspace.QuotaService;
import com.collab.workspace.WorkspaceService;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Changes to the folder tree. Structural changes of one workspace run one at a time (see lock). */
@Service
public class FileService {
    private static final int MAX_TREE = 5_000;
    private static final int MAX_DEPTH = 50;

    private final JdbcClient jdbc;
    private final AccessService access;
    private final WorkspaceService workspaces;
    private final VersionService versions;
    private final QuotaService quota;
    private final ActivityService activity;
    private final AuditService audit;
    private final FileQueries queries;
    private final Duration retention;

    public FileService(JdbcClient jdbc, AccessService access, WorkspaceService workspaces, VersionService versions, QuotaService quota,
                       ActivityService activity, AuditService audit, FileQueries queries, CollabProperties properties) {
        this.jdbc = jdbc;
        this.access = access;
        this.workspaces = workspaces;
        this.versions = versions;
        this.quota = quota;
        this.activity = activity;
        this.audit = audit;
        this.queries = queries;
        this.retention = properties.retention().trash();
    }

    // ---- creating

    @Transactional
    public FileQueries.EntryView createFolder(UUID user, UUID workspace, UUID parentId, String rawName) {
        String name = FileNames.clean(rawName);
        workspaces.lock(workspace);
        UUID parent = parentId == null ? rootFor(user, workspace) : parentId;
        FileEntry target = requireFolder(user, parent, PermissionLevel.EDITOR);
        if (!target.workspaceId().equals(workspace)) {
            throw ApiException.notFound("Folder");
        }
        if (depth(parent) >= MAX_DEPTH) {
            throw ApiException.conflict("TOO_DEEP", "Folders cannot be nested deeper than " + MAX_DEPTH + " levels");
        }
        UUID id = insert(workspace, parent, name, "FOLDER", user, null);
        activity.record(workspace, id, name, user, "CREATED");
        return queries.view(user, id);
    }

    private UUID rootFor(UUID user, UUID workspace) {
        workspaces.requireMember(user, workspace);
        return root(workspace);
    }

    public UUID root(UUID workspace) {
        return jdbc.sql("SELECT id FROM file_entries WHERE workspace_id = ? AND parent_id IS NULL").param(workspace).query(UUID.class).single();
    }

    public FileEntry requireFolder(UUID user, UUID folder, PermissionLevel level) {
        FileEntry entry = access.require(user, folder, level).entry();
        if (!entry.isFolder()) {
            throw ApiException.badRequest("NOT_A_FOLDER", "The target is not a folder");
        }
        return entry;
    }

    private UUID insert(UUID workspace, UUID parent, String name, String type, UUID owner, String contentType) {
        UUID id = UUID.randomUUID();
        jdbc.sql("INSERT INTO file_entries (id, workspace_id, parent_id, name, type, owner_id, content_type, created_at, modified_at) VALUES (?, ?, ?, ?, ?, ?, ?, now(), now())")
                .params(id, workspace, parent, name, type, owner, contentType).update();
        return id;
    }

    /** Adds an uploaded file; a name that was taken meanwhile gets a number. The workspace is locked. */
    @Transactional(propagation = Propagation.MANDATORY)
    public UUID createFile(UUID workspace, UUID parent, String name, UUID owner, String contentType) {
        return insert(workspace, parent, freeName(parent, name), "FILE", owner, contentType);
    }

    public boolean nameTaken(UUID parent, String name) {
        return jdbc.sql("SELECT EXISTS (SELECT 1 FROM file_entries WHERE parent_id = ? AND lower(name) = lower(?) AND deleted_at IS NULL)")
                .params(parent, name).query(Boolean.class).single();
    }

    private String freeName(UUID parent, String name) {
        String candidate = name;
        for (int i = 1; nameTaken(parent, candidate); i++) {
            candidate = FileNames.numbered(name, i);
        }
        return candidate;
    }

    // ---- changing

    /** expectedVersion is the rowVersion the user saw; a newer one means somebody else changed the item. */
    @Transactional
    public FileQueries.EntryView rename(UUID user, UUID id, String rawName, long expectedVersion) {
        String name = FileNames.clean(rawName);
        FileEntry entry = access.require(user, id, PermissionLevel.EDITOR).entry();
        requireNotRoot(entry);
        requireUpdated(jdbc.sql("UPDATE file_entries SET name = ?, modified_at = now(), row_version = row_version + 1 WHERE id = ? AND row_version = ? AND deleted_at IS NULL")
                .params(name, id, expectedVersion).update());
        activity.record(entry.workspaceId(), id, name, user, "RENAMED");
        return queries.view(user, id);
    }

    @Transactional
    public FileQueries.EntryView move(UUID user, UUID id, UUID targetFolder, long expectedVersion) {
        FileEntry entry = access.require(user, id, PermissionLevel.EDITOR).entry();
        requireNotRoot(entry);
        workspaces.lock(entry.workspaceId());
        // Moving takes the item away from one folder and puts it into another, so both must be editable.
        requireFolder(user, entry.parentId(), PermissionLevel.EDITOR);
        FileEntry target = requireFolder(user, targetFolder, PermissionLevel.EDITOR);
        requireSameWorkspace(entry, target);
        if (isInside(targetFolder, id)) {
            throw ApiException.conflict("FOLDER_CYCLE", "A folder cannot be moved into itself");
        }
        if (entry.isFolder() && depth(targetFolder) + height(id) > MAX_DEPTH) {
            throw ApiException.conflict("TOO_DEEP", "Folders cannot be nested deeper than " + MAX_DEPTH + " levels");
        }
        requireUpdated(jdbc.sql("UPDATE file_entries SET parent_id = ?, modified_at = now(), row_version = row_version + 1 WHERE id = ? AND row_version = ? AND deleted_at IS NULL")
                .params(targetFolder, id, expectedVersion).update());
        activity.record(entry, user, "MOVED");
        return queries.view(user, id);
    }

    /** Copies the current versions. The bytes are shared, but the copies count against the quota. */
    @Transactional
    public FileQueries.EntryView copy(UUID user, UUID id, UUID targetFolder) {
        FileEntry source = access.require(user, id, PermissionLevel.VIEWER).entry();
        requireNotRoot(source);
        workspaces.lock(source.workspaceId());
        FileEntry target = requireFolder(user, targetFolder, PermissionLevel.EDITOR);
        requireSameWorkspace(source, target);
        if (isInside(targetFolder, id)) {
            throw ApiException.conflict("FOLDER_CYCLE", "A folder cannot be copied into itself");
        }
        if (source.isFolder() && depth(targetFolder) + height(id) > MAX_DEPTH) {
            throw ApiException.conflict("TOO_DEEP", "Folders cannot be nested deeper than " + MAX_DEPTH + " levels");
        }
        if (!source.isFolder()) {
            versions.currentContent(source);
        }
        List<FileEntry> tree = liveTree(id);
        // Files that are still being checked, or were blocked, are left out of a folder copy.
        long bytes = tree.stream().filter(e -> e.currentVersionId() != null).mapToLong(FileEntry::sizeBytes).sum();
        quota.charge(source.workspaceId(), bytes);
        Map<UUID, UUID> copies = new HashMap<>();
        for (FileEntry entry : tree) {
            boolean top = entry.id().equals(id);
            UUID parent = top ? targetFolder : copies.get(entry.parentId());
            String name = top ? freeName(targetFolder, entry.name()) : entry.name();
            if (entry.isFolder()) {
                copies.put(entry.id(), insert(entry.workspaceId(), parent, name, "FOLDER", user, null));
            } else if (entry.currentVersionId() != null) {
                VersionService.Content content = versions.content(entry.currentVersionId()).orElseThrow();
                versions.lockLiveObject(content.objectId());
                UUID copy = insert(entry.workspaceId(), parent, name, "FILE", user, entry.contentType());
                copies.put(entry.id(), copy);
                versions.promote(versions.add(copy, content.objectId(), content.sizeBytes(), user, null));
            }
        }
        FileQueries.EntryView created = queries.view(user, copies.get(id));
        activity.record(created.workspaceId(), created.id(), created.name(), user, "COPIED");
        return created;
    }

    /** Parents come before their children. */
    private List<FileEntry> liveTree(UUID id) {
        List<FileEntry> tree = jdbc.sql("""
                WITH RECURSIVE down AS (
                    SELECT f.*, 0 AS depth FROM file_entries f WHERE f.id = :id
                    UNION ALL SELECT c.*, down.depth + 1 FROM file_entries c JOIN down ON c.parent_id = down.id WHERE c.deleted_at IS NULL)
                SELECT id, workspace_id, parent_id, name, type, owner_id, content_type, size_bytes, current_version_id, created_at, modified_at,
                       deleted_at, trash_root_id, row_version FROM down ORDER BY depth LIMIT :max""")
                .param("id", id).param("max", MAX_TREE + 1).query(FileEntry.class).list();
        if (tree.size() > MAX_TREE) {
            throw ApiException.conflict("TOO_MANY_ITEMS", "Copy at most " + MAX_TREE + " items at a time");
        }
        return tree;
    }

    // ---- favourites

    @Transactional
    public void favourite(UUID user, UUID id, boolean on) {
        access.require(user, id, PermissionLevel.VIEWER);
        jdbc.sql(on ? "INSERT INTO file_favourites (user_id, file_id, created_at) VALUES (?, ?, now()) ON CONFLICT DO NOTHING"
                : "DELETE FROM file_favourites WHERE user_id = ? AND file_id = ?").params(user, id).update();
    }

    // ---- trash

    @Transactional
    public void trash(UUID user, UUID id) {
        FileEntry entry = access.require(user, id, PermissionLevel.EDITOR).entry();
        requireNotRoot(entry);
        workspaces.lock(entry.workspaceId());
        requireFolder(user, entry.parentId(), PermissionLevel.EDITOR);
        // Items inside that were deleted earlier keep their own place in the trash.
        requireUpdated(jdbc.sql("""
                WITH RECURSIVE down AS (
                    SELECT id FROM file_entries WHERE id = :id AND deleted_at IS NULL
                    UNION ALL SELECT c.id FROM file_entries c JOIN down ON c.parent_id = down.id WHERE c.deleted_at IS NULL)
                UPDATE file_entries SET deleted_at = now(), trash_root_id = :id, row_version = row_version + 1 WHERE id IN (SELECT id FROM down)""")
                .param("id", id).update());
        activity.record(entry, user, "TRASHED");
    }

    public List<FileQueries.EntryView> listTrash(UUID user, UUID workspace) {
        if (!workspaces.requireMember(user, workspace).files().allows(PermissionLevel.EDITOR)) {
            throw ApiException.forbidden("You need editor access to see the recycle bin");
        }
        return queries.trash(user, workspace);
    }

    /** Goes back to its old folder, or to the top folder if that one is gone. */
    @Transactional
    public FileQueries.EntryView restore(UUID user, UUID id) {
        FileEntry entry = access.requireTrashed(user, id, PermissionLevel.EDITOR).entry();
        workspaces.lock(entry.workspaceId());
        boolean parentAlive = jdbc.sql("SELECT EXISTS (SELECT 1 FROM file_entries WHERE id = ? AND deleted_at IS NULL)").param(entry.parentId()).query(Boolean.class).single();
        UUID parent = parentAlive ? entry.parentId() : root(entry.workspaceId());
        requireFolder(user, parent, PermissionLevel.EDITOR);
        String name = freeName(parent, entry.name());
        jdbc.sql("UPDATE file_entries SET parent_id = ?, name = ? WHERE id = ?").params(parent, name, id).update();
        requireUpdated(jdbc.sql("UPDATE file_entries SET deleted_at = NULL, trash_root_id = NULL, row_version = row_version + 1 WHERE trash_root_id = ?").param(id).update());
        activity.record(entry, user, "RESTORED");
        return queries.view(user, id);
    }

    @Transactional
    public void purge(UUID user, UUID id) {
        Access found = access.requireTrashed(user, id, PermissionLevel.EDITOR);
        if (!found.mayPurge()) {
            throw ApiException.forbidden("Only the workspace owner, an admin or the file's creator may delete it permanently");
        }
        purge(found.entry(), user);
    }

    private void purge(FileEntry entry, UUID actor) {
        workspaces.lock(entry.workspaceId());
        List<UUID> ids = jdbc.sql("SELECT id FROM file_entries WHERE trash_root_id = ? FOR UPDATE").param(entry.id()).query(UUID.class).list();
        if (ids.isEmpty()) {
            return;
        }
        // Items deleted separately from this folder stay in the trash and move to the top folder.
        jdbc.sql("UPDATE file_entries SET parent_id = :root WHERE parent_id IN (:ids) AND trash_root_id <> :id")
                .param("root", root(entry.workspaceId())).param("ids", ids).param("id", entry.id()).update();
        jdbc.sql("UPDATE file_entries SET current_version_id = NULL WHERE id IN (:ids)").param("ids", ids).update();
        versions.delete(entry.workspaceId(), jdbc.sql("SELECT id FROM file_versions WHERE file_id IN (:ids)").param("ids", ids).query(UUID.class).list());
        jdbc.sql("DELETE FROM file_entries WHERE id IN (:ids)").param("ids", ids).update();
        activity.record(entry, actor, "DELETED");
        audit.record(actor, "FILE_PURGED", "FILE", entry.id(), ids.size() + " items");
    }

    /** One bounded batch of the retention job. */
    @Transactional
    public int purgeExpired() {
        List<FileEntry> expired = jdbc.sql("SELECT * FROM file_entries WHERE trash_root_id = id AND deleted_at < now() - make_interval(secs => ?) ORDER BY deleted_at LIMIT 20")
                .param(retention.toSeconds()).query(FileEntry.class).list();
        expired.forEach(entry -> purge(entry, null));
        return expired.size();
    }

    // ---- helpers

    private boolean isInside(UUID folder, UUID possibleAncestor) {
        return jdbc.sql("""
                WITH RECURSIVE up AS (SELECT id, parent_id FROM file_entries WHERE id = ?
                    UNION ALL SELECT p.id, p.parent_id FROM file_entries p JOIN up ON p.id = up.parent_id)
                SELECT EXISTS (SELECT 1 FROM up WHERE id = ?)""").params(folder, possibleAncestor).query(Boolean.class).single();
    }

    private int depth(UUID folder) {
        return jdbc.sql("""
                WITH RECURSIVE up AS (SELECT id, parent_id FROM file_entries WHERE id = ?
                    UNION ALL SELECT p.id, p.parent_id FROM file_entries p JOIN up ON p.id = up.parent_id)
                SELECT count(*) - 1 FROM up""").param(folder).query(Integer.class).single();
    }

    /** Levels of folders, counting the folder itself. */
    private int height(UUID folder) {
        return jdbc.sql("""
                WITH RECURSIVE down AS (SELECT id, 1 AS level FROM file_entries WHERE id = ?
                    UNION ALL SELECT c.id, down.level + 1 FROM file_entries c JOIN down ON c.parent_id = down.id WHERE c.type = 'FOLDER')
                SELECT max(level) FROM down""").param(folder).query(Integer.class).single();
    }

    private static void requireNotRoot(FileEntry entry) {
        if (entry.isRoot()) {
            throw ApiException.conflict("ROOT_FOLDER", "The top folder of a workspace cannot be changed");
        }
    }

    private static void requireSameWorkspace(FileEntry entry, FileEntry target) {
        if (!entry.workspaceId().equals(target.workspaceId())) {
            throw ApiException.conflict("DIFFERENT_WORKSPACE", "Items cannot be moved or copied to another workspace");
        }
    }

    private static void requireUpdated(int rows) {
        if (rows == 0) {
            throw ApiException.conflict("CONCURRENT_MODIFICATION", "The item was changed by someone else. Reload and try again.");
        }
    }
}
