package com.collab.sharing;

import com.collab.common.ApiException;
import com.collab.file.FileEntry;
import com.collab.workspace.WorkspaceRole;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import java.util.UUID;

/**
 * The only place that decides who may do what with a file.
 *
 * <p>Effective access is the highest of: the workspace role, grants on the item itself and grants
 * on any folder above it. There are no "deny" entries. A member who may edit also has owner rights
 * on the items he or she created. Everything else is denied.
 */
@Service
public class AccessService {
    private final JdbcClient jdbc;

    public AccessService(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public record Access(FileEntry entry, PermissionLevel level, WorkspaceRole role) {
        /** Deleting for good: workspace owner and admins, or the creator of a single file. */
        public boolean mayPurge() {
            return level == PermissionLevel.OWNER && (role != null && role.managesMembers() || !entry.isFolder());
        }
    }

    private record Raw(String role, Integer granted) { }

    /** Access to an entry, including one in the trash. An unknown entry looks like a forbidden one. */
    public Access resolve(UUID user, UUID fileId) {
        FileEntry entry = jdbc.sql("SELECT * FROM file_entries WHERE id = ?").param(fileId).query(FileEntry.class).optional()
                .orElseThrow(() -> ApiException.notFound("Item"));
        Raw raw = jdbc.sql("""
                WITH RECURSIVE up AS (
                    SELECT id, parent_id FROM file_entries WHERE id = :file
                    UNION ALL SELECT p.id, p.parent_id FROM file_entries p JOIN up ON p.id = up.parent_id)
                SELECT (SELECT role FROM workspace_members WHERE workspace_id = :workspace AND user_id = :user) AS role,
                       (SELECT max(CASE g.permission_level WHEN 'EDITOR' THEN 3 WHEN 'COMMENTER' THEN 2 ELSE 1 END)
                        FROM file_permissions g JOIN up ON up.id = g.file_id WHERE g.user_id = :user) AS granted""")
                .param("file", fileId).param("workspace", entry.workspaceId()).param("user", user).query(Raw.class).single();
        WorkspaceRole role = raw.role() == null ? null : WorkspaceRole.valueOf(raw.role());
        return new Access(entry, effective(role, raw.granted() == null ? PermissionLevel.NONE : PermissionLevel.values()[raw.granted()],
                user.equals(entry.ownerId())), role);
    }

    static PermissionLevel effective(WorkspaceRole role, PermissionLevel granted, boolean creator) {
        PermissionLevel level = role == null ? granted : granted.max(role.files());
        return creator && role != null && level.allows(PermissionLevel.EDITOR) ? PermissionLevel.OWNER : level;
    }

    /** Live entries only. Without view access the answer is 404, so IDs reveal nothing. */
    public Access require(UUID user, UUID fileId, PermissionLevel needed) {
        Access access = resolve(user, fileId);
        if (access.entry().deletedAt() != null) {
            throw ApiException.notFound("Item");
        }
        return check(access, needed);
    }

    public Access requireTrashed(UUID user, UUID fileId, PermissionLevel needed) {
        Access access = resolve(user, fileId);
        // Only the item the user deleted can be restored or purged, not the parts of a deleted folder.
        if (!access.entry().id().equals(access.entry().trashRootId())) {
            throw ApiException.notFound("Item");
        }
        return check(access, needed);
    }

    private static Access check(Access access, PermissionLevel needed) {
        if (!access.level().allows(PermissionLevel.VIEWER)) {
            throw ApiException.notFound("Item");
        }
        if (!access.level().allows(needed)) {
            throw ApiException.forbidden("You need " + needed.name().toLowerCase() + " access to do this");
        }
        return access;
    }
}
