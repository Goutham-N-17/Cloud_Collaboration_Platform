package com.collab.file;

import com.collab.common.ApiException;
import com.collab.common.Page;
import com.collab.user.UserService;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Read-only lists of files. Callers have checked access; user-wide lists filter by access themselves. */
@Repository
public class FileQueries {
    /**
     * state: READY can be opened, PROCESSING waits for its security checks, BLOCKED failed them.
     * Columns are named like the fields of EntryView: for any other name Spring first throws and
     * catches an exception, for every column of every row, which took half of the processor time.
     */
    private static final String SELECT = """
            SELECT f.id, f.workspace_id AS workspaceId, f.parent_id AS parentId, f.name, f.type, f.content_type AS contentType, f.size_bytes AS sizeBytes,
                   f.owner_id AS ownerId, p.display_name AS ownerName, p.avatar_key AS ownerAvatar, f.created_at AS createdAt, f.modified_at AS modifiedAt,
                   f.deleted_at AS deletedAt, f.current_version_id AS currentVersionId, f.row_version AS rowVersion,
                   CASE WHEN f.type = 'FOLDER' OR f.current_version_id IS NOT NULL THEN 'READY'
                        WHEN EXISTS (SELECT 1 FROM file_versions v JOIN storage_objects o ON o.id = v.object_id WHERE v.file_id = f.id AND o.status = 'QUARANTINED') THEN 'PROCESSING'
                        ELSE 'BLOCKED' END AS state,
                   EXISTS (SELECT 1 FROM file_favourites x WHERE x.file_id = f.id AND x.user_id = :user) AS favourite,
                   EXISTS (SELECT 1 FROM file_previews t WHERE t.version_id = f.current_version_id AND t.preview_type = 'THUMBNAIL' AND t.status = 'READY') AS hasThumbnail
            FROM file_entries f JOIN user_profiles p ON p.user_id = f.owner_id
            """;

    /** Items of the user's workspaces, plus everything inside items shared with the user directly. */
    private static final String VISIBLE = """
            WITH RECURSIVE shared AS (
                SELECT e.id FROM file_entries e JOIN file_permissions g ON g.file_id = e.id WHERE g.user_id = :user AND e.deleted_at IS NULL
                UNION SELECT c.id FROM file_entries c JOIN shared s ON c.parent_id = s.id WHERE c.deleted_at IS NULL)
            """;
    private static final String IS_VISIBLE = """
             f.deleted_at IS NULL AND f.parent_id IS NOT NULL
             AND (f.workspace_id IN (SELECT workspace_id FROM workspace_members WHERE user_id = :user) OR f.id IN (SELECT id FROM shared))
            """;

    private final JdbcClient jdbc;

    public FileQueries(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public record EntryView(UUID id, UUID workspaceId, UUID parentId, String name, String type, String contentType, long sizeBytes,
                            UUID ownerId, String ownerName, UUID ownerAvatar, Instant createdAt, Instant modifiedAt, Instant deletedAt,
                            UUID currentVersionId, long rowVersion, String state, boolean favourite, boolean hasThumbnail) { }

    public record Crumb(UUID id, String name) { }

    public enum Sort {
        NAME("lower(f.name)", "text"), MODIFIED("f.modified_at", "timestamptz"), SIZE("f.size_bytes", "bigint");

        private final String column;
        private final String sqlType;

        Sort(String column, String sqlType) {
            this.column = column;
            this.sqlType = sqlType;
        }

        private String position(EntryView e) {
            return switch (this) {
                case NAME -> e.name().toLowerCase(java.util.Locale.ROOT);
                case MODIFIED -> e.modifiedAt().toString();
                case SIZE -> Long.toString(e.sizeBytes());
            };
        }
    }

    public EntryView view(UUID user, UUID id) {
        return jdbc.sql(SELECT + "WHERE f.id = :id").param("user", user).param("id", id).query(EntryView.class).optional()
                .orElseThrow(() -> ApiException.notFound("Item"));
    }

    /** Folders first, then files, in the chosen order. The cursor makes the order stable while others add files. */
    public Page<EntryView> children(UUID user, UUID folder, Sort sort, boolean descending, String kind, String cursor, int limit) {
        String[] after = Page.decode(cursor, 3);
        String compare = descending ? "<" : ">";
        String sql = SELECT + "WHERE f.parent_id = :folder AND f.deleted_at IS NULL" + kindFilter(kind);
        if (after.length > 0) {
            sql += (" AND ((f.type = 'FILE')::int > :t OR (f.type = 'FILE')::int = :t AND (%1$s %2$s CAST(:k AS %3$s) OR %1$s = CAST(:k AS %3$s) AND f.id > CAST(:i AS uuid)))")
                    .formatted(sort.column, compare, sort.sqlType);
        }
        sql += " ORDER BY (f.type = 'FILE')::int, " + sort.column + (descending ? " DESC" : "") + ", f.id LIMIT :limit";
        var statement = jdbc.sql(sql).param("user", user).param("folder", folder).param("limit", limit + 1);
        if (after.length > 0) {
            int type = "1".equals(after[0]) ? 1 : 0;
            statement = statement.param("t", type).param("k", after[1]).param("i", after[2]);
        }
        List<EntryView> rows = statement.query(EntryView.class).list();
        return Page.of(rows, limit, e -> ("FILE".equals(e.type()) ? "1" : "0") + "\n" + sort.position(e) + "\n" + e.id());
    }

    private static String kindFilter(String kind) {
        return switch (kind == null ? "" : kind) {
            case "" -> "";
            case "folder" -> " AND f.type = 'FOLDER'";
            case "image", "video", "audio" -> " AND f.content_type LIKE '" + kind + "/%'";
            case "document" -> " AND (f.content_type LIKE 'text/%' OR f.content_type = 'application/pdf' OR f.content_type LIKE '%document%' OR f.content_type LIKE '%word%')";
            case "pdf" -> " AND f.content_type = 'application/pdf'";
            case "text" -> " AND f.content_type LIKE 'text/%'";
            default -> throw ApiException.badRequest("INVALID_FILTER", "Unknown type filter");
        };
    }

    public List<EntryView> recent(UUID user) {
        return jdbc.sql(VISIBLE + SELECT + "WHERE" + IS_VISIBLE + "AND f.type = 'FILE' ORDER BY f.modified_at DESC, f.id LIMIT 50")
                .param("user", user).query(EntryView.class).list();
    }

    public List<EntryView> favourites(UUID user) {
        return jdbc.sql(VISIBLE + SELECT + "WHERE" + IS_VISIBLE + "AND f.id IN (SELECT file_id FROM file_favourites WHERE user_id = :user) ORDER BY lower(f.name), f.id LIMIT 200")
                .param("user", user).query(EntryView.class).list();
    }

    /** Items other people shared directly; items of the user's own workspaces are not repeated. */
    public List<EntryView> sharedWithMe(UUID user) {
        return jdbc.sql(SELECT + """
                JOIN file_permissions g ON g.file_id = f.id AND g.user_id = :user
                WHERE f.deleted_at IS NULL AND f.workspace_id NOT IN (SELECT workspace_id FROM workspace_members WHERE user_id = :user)
                ORDER BY g.created_at DESC, f.id LIMIT 200""").param("user", user).query(EntryView.class).list();
    }

    public List<EntryView> trash(UUID user, UUID workspace) {
        return jdbc.sql(SELECT + "WHERE f.workspace_id = :workspace AND f.trash_root_id = f.id ORDER BY f.deleted_at DESC, f.id LIMIT 200")
                .param("user", user).param("workspace", workspace).query(EntryView.class).list();
    }

    public record SearchFilter(String text, UUID workspace, UUID folder, String kind, String owner, Instant modifiedAfter, Instant modifiedBefore) { }

    /** Matches names and extracted text. The access filter is part of the query itself. */
    public Page<EntryView> search(UUID user, SearchFilter filter, String cursor, int limit) {
        String[] after = Page.decode(cursor, 2);
        StringBuilder sql = new StringBuilder(VISIBLE).append(SELECT).append("LEFT JOIN file_search_index s ON s.file_id = f.id AND s.version_id = f.current_version_id WHERE")
                .append(IS_VISIBLE).append(kindFilter(filter.kind()));
        if (filter.text() != null) {
            sql.append(" AND (f.name ILIKE :name OR s.search_vector @@ websearch_to_tsquery('simple', :text))");
        }
        if (filter.workspace() != null) {
            sql.append(" AND f.workspace_id = :workspace");
        }
        if (filter.folder() != null) {
            sql.append(" AND f.parent_id = :folder");
        }
        if (filter.owner() != null) {
            sql.append(" AND f.owner_id = (SELECT id FROM users WHERE username = :owner)");
        }
        if (filter.modifiedAfter() != null) {
            sql.append(" AND f.modified_at >= CAST(:from AS timestamptz)");
        }
        if (filter.modifiedBefore() != null) {
            sql.append(" AND f.modified_at < CAST(:to AS timestamptz)");
        }
        if (after.length > 0) {
            sql.append(" AND (f.modified_at, f.id) < (CAST(:at AS timestamptz), CAST(:id AS uuid))");
        }
        sql.append(" ORDER BY f.modified_at DESC, f.id DESC LIMIT :limit");
        var statement = jdbc.sql(sql.toString()).param("user", user).param("limit", limit + 1);
        if (filter.text() != null) {
            statement = statement.param("name", "%" + UserService.escapeLike(filter.text()) + "%").param("text", filter.text());
        }
        if (filter.workspace() != null) {
            statement = statement.param("workspace", filter.workspace());
        }
        if (filter.folder() != null) {
            statement = statement.param("folder", filter.folder());
        }
        if (filter.owner() != null) {
            statement = statement.param("owner", UserService.normalize(filter.owner()));
        }
        if (filter.modifiedAfter() != null) {
            statement = statement.param("from", filter.modifiedAfter().toString());
        }
        if (filter.modifiedBefore() != null) {
            statement = statement.param("to", filter.modifiedBefore().toString());
        }
        if (after.length > 0) {
            statement = statement.param("at", after[0]).param("id", after[1]);
        }
        return Page.of(statement.query(EntryView.class).list(), limit, e -> e.modifiedAt() + "\n" + e.id());
    }

    /** The path from the topmost folder this user may see down to the entry. */
    public List<Crumb> path(UUID user, UUID id) {
        return jdbc.sql("""
                WITH RECURSIVE up AS (
                    SELECT id, parent_id, workspace_id, name, 0 AS depth FROM file_entries WHERE id = :id
                    UNION ALL SELECT p.id, p.parent_id, p.workspace_id, p.name, up.depth + 1 FROM file_entries p JOIN up ON p.id = up.parent_id)
                SELECT id, name FROM up
                WHERE EXISTS (SELECT 1 FROM workspace_members m WHERE m.workspace_id = up.workspace_id AND m.user_id = :user)
                   OR depth <= (SELECT max(g.depth) FROM up g JOIN file_permissions fp ON fp.file_id = g.id AND fp.user_id = :user)
                ORDER BY depth DESC""").param("id", id).param("user", user).query(Crumb.class).list();
    }
}
