package com.collab.workspace;

import com.collab.common.ApiException;
import com.collab.common.AuditService;
import com.collab.common.CollabProperties;
import com.collab.jobs.JobService;
import com.collab.jobs.JobType;
import com.collab.notification.NotificationService;
import com.collab.user.UserService;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

@Service
public class WorkspaceService {
    private static final String VIEW = """
            SELECT w.id, w.name, w.type, m.role, r.id AS root_folder_id, q.limit_bytes, q.used_bytes, q.reserved_bytes, w.created_at,
                   (SELECT count(*) FROM workspace_members c WHERE c.workspace_id = w.id) AS member_count
            FROM workspaces w JOIN workspace_members m ON m.workspace_id = w.id AND m.user_id = :user
            JOIN storage_quotas q ON q.workspace_id = w.id
            JOIN file_entries r ON r.workspace_id = w.id AND r.parent_id IS NULL
            """;

    private final JdbcClient jdbc;
    private final AuditService audit;
    private final JobService jobs;
    private final NotificationService notifications;
    private final CollabProperties.Quota quota;

    public WorkspaceService(JdbcClient jdbc, AuditService audit, JobService jobs, NotificationService notifications, CollabProperties properties) {
        this.jdbc = jdbc;
        this.audit = audit;
        this.jobs = jobs;
        this.notifications = notifications;
        this.quota = properties.quota();
    }

    public record WorkspaceView(UUID id, String name, String type, WorkspaceRole role, UUID rootFolderId, long limitBytes,
                                long usedBytes, long reservedBytes, Instant createdAt, long memberCount) { }

    public record MemberView(UUID userId, String username, String displayName, UUID avatar, WorkspaceRole role, Instant joinedAt) { }

    public record InvitationView(UUID id, UUID workspaceId, String workspaceName, String invitedEmail, WorkspaceRole role,
                                 String invitedBy, String status, Instant expiresAt) { }

    // ---- workspaces

    @Transactional
    public UUID createPersonal(UUID owner) {
        return create(owner, "My Drive", "PERSONAL", quota.personalBytes());
    }

    @Transactional
    public WorkspaceView createTeam(UUID owner, String name) {
        Long owned = jdbc.sql("SELECT count(*) FROM workspaces WHERE owner_id = ? AND type = 'TEAM'").param(owner).query(Long.class).single();
        if (owned >= 20) {
            throw ApiException.conflict("WORKSPACE_LIMIT", "You already own 20 team workspaces");
        }
        UUID id = create(owner, name.strip(), "TEAM", quota.teamBytes());
        audit.record(owner, "WORKSPACE_CREATED", "WORKSPACE", id, null);
        return get(owner, id);
    }

    private UUID create(UUID owner, String name, String type, long limit) {
        UUID id = UUID.randomUUID();
        jdbc.sql("INSERT INTO workspaces (id, owner_id, name, type, created_at) VALUES (?, ?, ?, ?, now())").params(id, owner, name, type).update();
        jdbc.sql("INSERT INTO workspace_members (workspace_id, user_id, role, joined_at) VALUES (?, ?, 'OWNER', now())").params(id, owner).update();
        jdbc.sql("INSERT INTO storage_quotas (workspace_id, limit_bytes) VALUES (?, ?)").params(id, limit).update();
        jdbc.sql("INSERT INTO file_entries (id, workspace_id, name, type, owner_id, created_at, modified_at) VALUES (?, ?, '/', 'FOLDER', ?, now(), now())")
                .params(UUID.randomUUID(), id, owner).update();
        return id;
    }

    public List<WorkspaceView> list(UUID user) {
        return jdbc.sql(VIEW + "ORDER BY w.type, lower(w.name)").param("user", user).query(WorkspaceView.class).list();
    }

    public WorkspaceView get(UUID user, UUID workspace) {
        return jdbc.sql(VIEW + "WHERE w.id = :id").param("user", user).param("id", workspace).query(WorkspaceView.class).optional()
                .orElseThrow(() -> ApiException.notFound("Workspace"));
    }

    @Transactional
    public WorkspaceView rename(UUID user, UUID workspace, String name) {
        requireManager(user, workspace);
        requireTeam(workspace);
        jdbc.sql("UPDATE workspaces SET name = ? WHERE id = ?").params(name.strip(), workspace).update();
        audit.record(user, "WORKSPACE_RENAMED", "WORKSPACE", workspace, null);
        return get(user, workspace);
    }

    // ---- membership

    public Optional<WorkspaceRole> role(UUID user, UUID workspace) {
        return jdbc.sql("SELECT role FROM workspace_members WHERE workspace_id = ? AND user_id = ?").params(workspace, user)
                .query(String.class).optional().map(WorkspaceRole::valueOf);
    }

    /** Non-members get 404, so workspace IDs cannot be probed. */
    public WorkspaceRole requireMember(UUID user, UUID workspace) {
        return role(user, workspace).orElseThrow(() -> ApiException.notFound("Workspace"));
    }

    public WorkspaceRole requireManager(UUID user, UUID workspace) {
        WorkspaceRole role = requireMember(user, workspace);
        if (!role.managesMembers()) {
            throw ApiException.forbidden("Only the owner or an admin of the workspace may do this");
        }
        return role;
    }

    public List<MemberView> members(UUID user, UUID workspace) {
        requireMember(user, workspace);
        return jdbc.sql("""
                SELECT m.user_id, u.username, p.display_name, p.avatar_key AS avatar, m.role, m.joined_at FROM workspace_members m
                JOIN users u ON u.id = m.user_id JOIN user_profiles p ON p.user_id = u.id
                WHERE m.workspace_id = ? ORDER BY m.joined_at""").param(workspace).query(MemberView.class).list();
    }

    @Transactional
    public void changeRole(UUID actor, UUID workspace, UUID member, WorkspaceRole role) {
        lock(workspace);
        WorkspaceRole actorRole = requireManager(actor, workspace);
        WorkspaceRole current = requireMember(member, workspace);
        if (role == WorkspaceRole.OWNER) {
            transferOwnership(actor, actorRole, workspace, member);
            return;
        }
        if (current == WorkspaceRole.OWNER) {
            throw ApiException.conflict("OWNER_REQUIRED", "Transfer the ownership to another member first");
        }
        requireOwnerForAdmins(actorRole, current, role);
        setRole(workspace, member, role);
        audit.record(actor, "MEMBER_ROLE_CHANGED", "WORKSPACE", workspace, member + ": " + current + " -> " + role);
    }

    private void transferOwnership(UUID actor, WorkspaceRole actorRole, UUID workspace, UUID member) {
        if (actorRole != WorkspaceRole.OWNER) {
            throw ApiException.forbidden("Only the owner may transfer the ownership");
        }
        if (actor.equals(member)) {
            return;
        }
        requireTeam(workspace);
        setRole(workspace, actor, WorkspaceRole.ADMIN);
        setRole(workspace, member, WorkspaceRole.OWNER);
        jdbc.sql("UPDATE workspaces SET owner_id = ? WHERE id = ?").params(member, workspace).update();
        audit.record(actor, "OWNERSHIP_TRANSFERRED", "WORKSPACE", workspace, "to " + member);
    }

    @Transactional
    public void removeMember(UUID actor, UUID workspace, UUID member) {
        lock(workspace);
        WorkspaceRole current;
        if (actor.equals(member)) {
            current = requireMember(actor, workspace);
        } else {
            WorkspaceRole actorRole = requireManager(actor, workspace);
            current = requireMember(member, workspace);
            requireOwnerForAdmins(actorRole, current, current);
        }
        if (current == WorkspaceRole.OWNER) {
            throw ApiException.conflict("OWNER_REQUIRED", "The owner cannot leave. Transfer the ownership first.");
        }
        jdbc.sql("DELETE FROM workspace_members WHERE workspace_id = ? AND user_id = ?").params(workspace, member).update();
        // Leaving a team also ends direct grants on its files.
        jdbc.sql("DELETE FROM file_permissions p USING file_entries f WHERE f.id = p.file_id AND f.workspace_id = ? AND p.user_id = ?")
                .params(workspace, member).update();
        audit.record(actor, "MEMBER_REMOVED", "WORKSPACE", workspace, member.toString());
    }

    private static void requireOwnerForAdmins(WorkspaceRole actor, WorkspaceRole current, WorkspaceRole next) {
        if ((current == WorkspaceRole.ADMIN || next == WorkspaceRole.ADMIN) && actor != WorkspaceRole.OWNER) {
            throw ApiException.forbidden("Only the owner may manage admins");
        }
    }

    private void setRole(UUID workspace, UUID member, WorkspaceRole role) {
        jdbc.sql("UPDATE workspace_members SET role = ? WHERE workspace_id = ? AND user_id = ?").params(role.name(), workspace, member).update();
    }

    /** Serializes membership and folder-structure changes of one workspace. New rows that only refer to it need not wait. */
    @Transactional
    public void lock(UUID workspace) {
        jdbc.sql("SELECT id FROM workspaces WHERE id = ? FOR NO KEY UPDATE").param(workspace).query(UUID.class).optional()
                .orElseThrow(() -> ApiException.notFound("Workspace"));
    }

    private void requireTeam(UUID workspace) {
        if (!"TEAM".equals(jdbc.sql("SELECT type FROM workspaces WHERE id = ?").param(workspace).query(String.class).single())) {
            throw ApiException.conflict("PERSONAL_WORKSPACE", "This is not possible for a personal drive");
        }
    }

    // ---- invitations

    private static final String INVITATION = """
            SELECT i.id, i.workspace_id, w.name AS workspace_name, i.invited_email, i.role, p.display_name AS invited_by, i.status, i.expires_at
            FROM workspace_invitations i JOIN workspaces w ON w.id = i.workspace_id JOIN user_profiles p ON p.user_id = i.invited_by
            """;

    @Transactional
    public InvitationView invite(UUID actor, UUID workspace, String email, WorkspaceRole role) {
        lock(workspace);
        WorkspaceRole actorRole = requireManager(actor, workspace);
        requireTeam(workspace);
        if (role == WorkspaceRole.OWNER) {
            throw ApiException.badRequest("INVALID_ROLE", "An invitation cannot grant ownership");
        }
        requireOwnerForAdmins(actorRole, role, role);
        String address = UserService.normalize(email);
        boolean member = jdbc.sql("SELECT EXISTS (SELECT 1 FROM workspace_members m JOIN users u ON u.id = m.user_id WHERE m.workspace_id = ? AND u.email = ?)")
                .params(workspace, address).query(Boolean.class).single();
        if (member) {
            throw ApiException.conflict("ALREADY_MEMBER", "This person is already a member");
        }
        jdbc.sql("UPDATE workspace_invitations SET status = 'REVOKED' WHERE workspace_id = ? AND invited_email = ? AND status = 'PENDING'").params(workspace, address).update();
        UUID id = UUID.randomUUID();
        jdbc.sql("INSERT INTO workspace_invitations (id, workspace_id, invited_email, role, invited_by, status, created_at, expires_at) VALUES (?, ?, ?, ?, ?, 'PENDING', now(), now() + interval '7 days')")
                .params(id, workspace, address, role.name(), actor).update();
        InvitationView view = invitation(id);
        jdbc.sql("SELECT id FROM users WHERE email = ?").param(address).query(UUID.class).optional().ifPresent(user ->
                notifications.notify(user, "WORKSPACE_INVITATION", Map.of("workspace", view.workspaceName(), "invitedBy", view.invitedBy()), "invitation:" + id));
        jobs.enqueue(JobType.EMAIL_NOTIFICATION, "invitation:" + id, id, null, workspace, Map.of("template", "INVITATION"));
        audit.record(actor, "MEMBER_INVITED", "WORKSPACE", workspace, role.name());
        return view;
    }

    public InvitationView invitation(UUID id) {
        return jdbc.sql(INVITATION + "WHERE i.id = ?").param(id).query(InvitationView.class).optional().orElseThrow(() -> ApiException.notFound("Invitation"));
    }

    public List<InvitationView> workspaceInvitations(UUID user, UUID workspace) {
        requireManager(user, workspace);
        return jdbc.sql(INVITATION + "WHERE i.workspace_id = ? AND i.status = 'PENDING' AND i.expires_at > now() ORDER BY i.created_at DESC")
                .param(workspace).query(InvitationView.class).list();
    }

    public List<InvitationView> myInvitations(UUID user) {
        return jdbc.sql(INVITATION + "WHERE i.invited_email = (SELECT email FROM users WHERE id = ?) AND i.status = 'PENDING' AND i.expires_at > now() ORDER BY i.created_at DESC")
                .param(user).query(InvitationView.class).list();
    }

    @Transactional
    public void answer(UUID user, UUID invitation, boolean accept) {
        // The conditional update makes a second answer, or an answer after revocation, fail.
        int updated = jdbc.sql("UPDATE workspace_invitations SET status = ? WHERE id = ? AND status = 'PENDING' AND expires_at > now() AND invited_email = (SELECT email FROM users WHERE id = ?)")
                .params(accept ? "ACCEPTED" : "REJECTED", invitation, user).update();
        if (updated == 0) {
            throw ApiException.notFound("Invitation");
        }
        InvitationView view = invitation(invitation);
        if (accept) {
            jdbc.sql("INSERT INTO workspace_members (workspace_id, user_id, role, joined_at) VALUES (?, ?, ?, now()) ON CONFLICT DO NOTHING")
                    .params(view.workspaceId(), user, view.role().name()).update();
            UUID inviter = jdbc.sql("SELECT invited_by FROM workspace_invitations WHERE id = ?").param(invitation).query(UUID.class).single();
            String name = jdbc.sql("SELECT display_name FROM user_profiles WHERE user_id = ?").param(user).query(String.class).single();
            notifications.notify(inviter, "MEMBER_JOINED", Map.of("workspace", view.workspaceName(), "member", name), "joined:" + invitation);
        }
        audit.record(user, accept ? "INVITATION_ACCEPTED" : "INVITATION_REJECTED", "WORKSPACE", view.workspaceId(), null);
    }

    @Transactional
    public void revokeInvitation(UUID actor, UUID workspace, UUID invitation) {
        requireManager(actor, workspace);
        if (jdbc.sql("UPDATE workspace_invitations SET status = 'REVOKED' WHERE id = ? AND workspace_id = ? AND status = 'PENDING'").params(invitation, workspace).update() == 0) {
            throw ApiException.notFound("Invitation");
        }
        audit.record(actor, "INVITATION_REVOKED", "WORKSPACE", workspace, null);
    }

    /** People may call each other when they work together in a team. */
    public boolean shareTeam(UUID one, UUID other) {
        return jdbc.sql("""
                SELECT EXISTS (SELECT 1 FROM workspace_members a JOIN workspace_members b ON b.workspace_id = a.workspace_id
                               JOIN workspaces w ON w.id = a.workspace_id AND w.type = 'TEAM' WHERE a.user_id = ? AND b.user_id = ?)""")
                .params(one, other).query(Boolean.class).single();
    }
}
