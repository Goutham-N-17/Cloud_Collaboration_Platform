package com.collab.sharing;

import com.collab.common.ApiException;
import com.collab.common.AuditService;
import com.collab.common.CollabProperties;
import com.collab.common.Secrets;
import com.collab.file.ActivityService;
import com.collab.file.FileEntry;
import com.collab.jobs.JobService;
import com.collab.jobs.JobType;
import com.collab.notification.NotificationService;
import com.collab.security.TokenService;
import com.collab.user.User;
import com.collab.user.UserService;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Grants for single users and public view-only links. Only an item's owner manages them. */
@Service
public class SharingService {
    private static final Duration LINK_SESSION = Duration.ofMinutes(30);

    private final JdbcClient jdbc;
    private final AccessService access;
    private final UserService users;
    private final NotificationService notifications;
    private final JobService jobs;
    private final ActivityService activity;
    private final AuditService audit;
    private final PasswordEncoder passwords;
    private final TokenService tokens;
    private final String site;

    public SharingService(JdbcClient jdbc, AccessService access, UserService users, NotificationService notifications, JobService jobs, ActivityService activity,
                          AuditService audit, PasswordEncoder passwords, TokenService tokens, CollabProperties properties) {
        this.jdbc = jdbc;
        this.access = access;
        this.users = users;
        this.notifications = notifications;
        this.jobs = jobs;
        this.activity = activity;
        this.audit = audit;
        this.passwords = passwords;
        this.tokens = tokens;
        this.site = properties.publicUrl().toString();
    }

    public record GrantView(UUID id, UUID userId, String username, String displayName, PermissionLevel level, Instant createdAt) { }

    public record LinkView(UUID id, Instant createdAt, Instant expiresAt, boolean passwordProtected) { }

    /** The URL is shown once; afterwards only its hash exists. */
    public record CreatedLink(UUID id, String url, Instant expiresAt) { }

    public record LinkAccess(String accessToken, UUID fileId, String name, String type, long sizeBytes, String contentType) { }

    public record SharedItem(UUID id, String name, String type, long sizeBytes, String contentType, Instant modifiedAt) { }

    // ---- grants

    private static final String GRANT = "SELECT g.id, g.user_id, u.username, p.display_name, g.permission_level AS level, g.created_at FROM file_permissions g JOIN users u ON u.id = g.user_id JOIN user_profiles p ON p.user_id = u.id ";

    public List<GrantView> grants(UUID user, UUID file) {
        access.require(user, file, PermissionLevel.OWNER);
        return jdbc.sql(GRANT + "WHERE g.file_id = ? ORDER BY g.created_at").param(file).query(GrantView.class).list();
    }

    @Transactional
    public GrantView grant(UUID user, UUID file, String recipient, PermissionLevel level) {
        FileEntry entry = access.require(user, file, PermissionLevel.OWNER).entry();
        requireShareable(entry);
        requireGrantable(level);
        User target = users.find(recipient);
        if (target.getId().equals(user)) {
            throw ApiException.badRequest("INVALID_RECIPIENT", "You already have access");
        }
        jdbc.sql("""
                INSERT INTO file_permissions (id, file_id, user_id, permission_level, granted_by, created_at) VALUES (?, ?, ?, ?, ?, now())
                ON CONFLICT (file_id, user_id) DO UPDATE SET permission_level = excluded.permission_level, granted_by = excluded.granted_by""")
                .params(UUID.randomUUID(), file, target.getId(), level.name(), user).update();
        GrantView view = jdbc.sql(GRANT + "WHERE g.file_id = ? AND g.user_id = ?").params(file, target.getId()).query(GrantView.class).single();
        notifications.notify(target.getId(), "SHARED_WITH_YOU", Map.of("file", entry.name(), "sharedBy", users.publicUser(user).displayName()), "grant:" + view.id());
        jobs.enqueue(JobType.EMAIL_NOTIFICATION, "shared:" + view.id(), file, null, entry.workspaceId(), Map.of("template", "SHARED", "userId", target.getId().toString()));
        activity.record(entry, user, "SHARED");
        audit.record(user, "ACCESS_GRANTED", "FILE", file, level + " to " + target.getId());
        return view;
    }

    @Transactional
    public void changeGrant(UUID user, UUID file, UUID grant, PermissionLevel level) {
        access.require(user, file, PermissionLevel.OWNER);
        requireGrantable(level);
        requireFound(jdbc.sql("UPDATE file_permissions SET permission_level = ? WHERE id = ? AND file_id = ?").params(level.name(), grant, file).update(), "Permission");
        audit.record(user, "ACCESS_CHANGED", "FILE", file, grant + ": " + level);
    }

    @Transactional
    public void revokeGrant(UUID user, UUID file, UUID grant) {
        FileEntry entry = access.require(user, file, PermissionLevel.OWNER).entry();
        requireFound(jdbc.sql("DELETE FROM file_permissions WHERE id = ? AND file_id = ?").params(grant, file).update(), "Permission");
        activity.record(entry, user, "UNSHARED");
        audit.record(user, "ACCESS_REVOKED", "FILE", file, grant.toString());
    }

    private static void requireGrantable(PermissionLevel level) {
        if (level == PermissionLevel.NONE || level == PermissionLevel.OWNER) {
            throw ApiException.badRequest("INVALID_LEVEL", "Choose viewer, commenter or editor");
        }
    }

    /** Sharing the top folder would share a whole workspace by accident; memberships are for that. */
    private static void requireShareable(FileEntry entry) {
        if (entry.isRoot()) {
            throw ApiException.conflict("ROOT_FOLDER", "Invite members instead of sharing the whole workspace");
        }
    }

    private static void requireFound(int rows, String what) {
        if (rows == 0) {
            throw ApiException.notFound(what);
        }
    }

    // ---- links

    public List<LinkView> links(UUID user, UUID file) {
        access.require(user, file, PermissionLevel.OWNER);
        return jdbc.sql("SELECT id, created_at, expires_at, password_hash IS NOT NULL AS password_protected FROM share_links WHERE file_id = ? AND revoked_at IS NULL AND expires_at > now() ORDER BY created_at DESC")
                .param(file).query(LinkView.class).list();
    }

    @Transactional
    public CreatedLink createLink(UUID user, UUID file, int days, String password) {
        FileEntry entry = access.require(user, file, PermissionLevel.OWNER).entry();
        requireShareable(entry);
        UUID id = UUID.randomUUID();
        String token = Secrets.randomToken();
        Instant expires = Instant.now().plus(Duration.ofDays(days));
        jdbc.sql("INSERT INTO share_links (id, file_id, token_hash, permission_level, password_hash, created_by, created_at, expires_at) VALUES (?, ?, ?, 'VIEWER', ?, ?, now(), ?)")
                .params(id, file, Secrets.sha256Hex(token), password == null || password.isEmpty() ? null : passwords.encode(password), user, Timestamp.from(expires)).update();
        activity.record(entry, user, "LINK_CREATED");
        audit.record(user, "LINK_CREATED", "FILE", file, id.toString());
        // The part after # is never sent to a server, so the token does not appear in access logs.
        return new CreatedLink(id, site + "/s#" + token, expires);
    }

    @Transactional
    public void revokeLink(UUID user, UUID link) {
        UUID file = jdbc.sql("SELECT file_id FROM share_links WHERE id = ?").param(link).query(UUID.class).optional().orElseThrow(() -> ApiException.notFound("Link"));
        access.require(user, file, PermissionLevel.OWNER);
        jdbc.sql("UPDATE share_links SET revoked_at = coalesce(revoked_at, now()) WHERE id = ?").param(link).update();
        audit.record(user, "LINK_REVOKED", "FILE", file, link.toString());
    }

    private record Link(UUID id, UUID fileId, String passwordHash) { }

    private static final String LIVE_LINK = "SELECT l.id, l.file_id, l.password_hash FROM share_links l JOIN file_entries f ON f.id = l.file_id WHERE l.revoked_at IS NULL AND l.expires_at > now() AND f.deleted_at IS NULL AND ";

    /** Exchanges the link's token, and its password if it has one, for a short-lived access token. */
    public LinkAccess open(String token, String password) {
        Link link = jdbc.sql(LIVE_LINK + "l.token_hash = ?").param(Secrets.sha256Hex(token)).query(Link.class).optional().orElseThrow(SharingService::gone);
        if (link.passwordHash() != null) {
            if (password == null || password.isEmpty()) {
                throw ApiException.unauthenticated("PASSWORD_REQUIRED", "This link is protected by a password");
            }
            if (!passwords.matches(password, link.passwordHash())) {
                throw ApiException.unauthenticated("WRONG_PASSWORD", "The password is wrong");
            }
        }
        SharedItem item = item(link.fileId());
        return new LinkAccess(tokens.issue(TokenService.LINK, link.id().toString(), LINK_SESSION, Map.of()), item.id(), item.name(), item.type(), item.sizeBytes(), item.contentType());
    }

    /** Checks the link itself on every request, so revoking it takes effect at once. */
    public FileEntry requireShared(String linkAccessToken, UUID file) {
        UUID link = UUID.fromString(tokens.verify(TokenService.LINK, linkAccessToken).getSubject());
        return requireShared(link, file);
    }

    public FileEntry requireShared(UUID linkId, UUID file) {
        Link link = jdbc.sql(LIVE_LINK + "l.id = ?").param(linkId).query(Link.class).optional().orElseThrow(SharingService::gone);
        return jdbc.sql("""
                WITH RECURSIVE up AS (SELECT id, parent_id FROM file_entries WHERE id = :file
                    UNION ALL SELECT p.id, p.parent_id FROM file_entries p JOIN up ON p.id = up.parent_id)
                SELECT * FROM file_entries WHERE id = :file AND deleted_at IS NULL AND EXISTS (SELECT 1 FROM up WHERE id = :shared)""")
                .param("file", file).param("shared", link.fileId()).query(FileEntry.class).optional().orElseThrow(() -> ApiException.notFound("Item"));
    }

    public List<SharedItem> children(String linkAccessToken, UUID folder) {
        requireShared(linkAccessToken, folder);
        return jdbc.sql("SELECT id, name, type, size_bytes, content_type, modified_at FROM file_entries WHERE parent_id = ? AND deleted_at IS NULL AND (type = 'FOLDER' OR current_version_id IS NOT NULL) ORDER BY (type = 'FILE')::int, lower(name) LIMIT 1000")
                .param(folder).query(SharedItem.class).list();
    }

    private SharedItem item(UUID file) {
        return jdbc.sql("SELECT id, name, type, size_bytes, content_type, modified_at FROM file_entries WHERE id = ?").param(file).query(SharedItem.class).single();
    }

    private static ApiException gone() {
        return ApiException.notFound("This link");
    }
}
