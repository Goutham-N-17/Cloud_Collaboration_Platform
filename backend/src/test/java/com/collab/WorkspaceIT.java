package com.collab;

import com.collab.common.ApiException;
import com.collab.support.IntegrationTest;
import com.collab.support.TestUser;
import com.collab.workspace.QuotaService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;

import static org.assertj.core.api.Assertions.assertThat;

class WorkspaceIT extends IntegrationTest {
    @Autowired
    QuotaService quota;
    @Autowired
    TransactionTemplate tx;

    @Test
    void invitationsAreForOnePersonAndAnsweredOnce() {
        TestUser owner = register("owner");
        TestUser guest = register("guest");
        TestUser stranger = register("stranger");
        UUID team = owner.team("Team").uuid("id");
        UUID invitation = owner.post("/workspaces/" + team + "/invitations", Map.of("email", guest.email().toUpperCase(), "role", "EDITOR")).expect(201).uuid("id");
        assertThat(guest.get("/invitations").body()).hasSize(1);
        assertThat(guest.get("/notifications").body().toString()).contains("WORKSPACE_INVITATION");
        stranger.post("/invitations/" + invitation + "/accept", null).expect(404);
        guest.post("/invitations/" + invitation + "/accept", null).expect(204);
        guest.post("/invitations/" + invitation + "/accept", null).expect(404);
        assertThat(guest.get("/workspaces/" + team).expect(200).text("role")).isEqualTo("EDITOR");
        assertThat(owner.get("/notifications").body().toString()).contains("MEMBER_JOINED");
        owner.post("/workspaces/" + team + "/invitations", Map.of("email", guest.email(), "role", "EDITOR")).expect(409, "ALREADY_MEMBER");
    }

    @Test
    void rejectedAndRevokedInvitationsGiveNoAccess() {
        TestUser owner = register("owner");
        TestUser guest = register("guest");
        UUID team = owner.team("Team").uuid("id");
        UUID first = owner.post("/workspaces/" + team + "/invitations", Map.of("email", guest.email(), "role", "VIEWER")).expect(201).uuid("id");
        guest.post("/invitations/" + first + "/reject", null).expect(204);
        UUID second = owner.post("/workspaces/" + team + "/invitations", Map.of("email", guest.email(), "role", "VIEWER")).expect(201).uuid("id");
        owner.delete("/workspaces/" + team + "/invitations/" + second).expect(204);
        guest.post("/invitations/" + second + "/accept", null).expect(404);
        guest.get("/workspaces/" + team).expect(404);
    }

    @Test
    void strangersCannotSeeOrChangeAWorkspace() {
        TestUser owner = register("owner");
        TestUser stranger = register("stranger");
        UUID team = owner.team("Secret").uuid("id");
        UUID root = owner.get("/workspaces/" + team).uuid("rootFolderId");
        stranger.get("/workspaces/" + team).expect(404);
        stranger.get("/workspaces/" + team + "/members").expect(404);
        stranger.get("/workspaces/" + team + "/files").expect(404);
        stranger.get("/workspaces/" + team + "/trash").expect(404);
        stranger.get("/workspaces/" + team + "/activity").expect(404);
        stranger.patch("/workspaces/" + team, Map.of("name", "Mine")).expect(404);
        stranger.post("/workspaces/" + team + "/folders", Map.of("name", "x")).expect(404);
        stranger.post("/workspaces/" + team + "/folders", Map.of("name", "x", "parentId", root)).expect(404);
        // A folder of one workspace is not reachable through another one.
        stranger.get("/workspaces/" + stranger.driveId() + "/files?parentId=" + root).expect(404);
        owner.get("/workspaces/" + owner.driveId() + "/files?parentId=" + root).expect(404);
    }

    @Test
    void rolesDecideWhoManagesMembers() {
        TestUser owner = register("owner");
        TestUser admin = register("admin");
        TestUser editor = register("editor");
        TestUser viewer = register("viewer");
        UUID team = owner.team("Team").uuid("id");
        admin.join(owner, team, "ADMIN");
        editor.join(admin, team, "EDITOR");
        viewer.join(admin, team, "VIEWER");
        String members = "/workspaces/" + team + "/members/";
        editor.patch(members + viewer.id, Map.of("role", "EDITOR")).expect(403);
        admin.patch(members + viewer.id, Map.of("role", "ADMIN")).expect(403);
        admin.patch(members + viewer.id, Map.of("role", "COMMENTER")).expect(204);
        admin.patch(members + admin.id, Map.of("role", "OWNER")).expect(403);
        admin.delete(members + owner.id).expect(409, "OWNER_REQUIRED");
        owner.delete(members + owner.id).expect(409, "OWNER_REQUIRED");
        owner.patch(members + admin.id, Map.of("role", "OWNER")).expect(204);
        assertThat(owner.get("/workspaces/" + team).text("role")).isEqualTo("ADMIN");
        editor.delete(members + editor.id).expect(204);
        editor.get("/workspaces/" + team).expect(404);
    }

    @Test
    void aPersonalDriveCannotBeShared() {
        TestUser user = register("solo");
        user.post("/workspaces/" + user.driveId() + "/invitations", Map.of("email", "x@example.com", "role", "VIEWER")).expect(409, "PERSONAL_WORKSPACE");
    }

    @Test
    void parallelReservationsNeverPassTheLimit() throws Exception {
        TestUser user = register("quota");
        UUID drive = user.driveId();
        jdbc.sql("UPDATE storage_quotas SET limit_bytes = 1000 WHERE workspace_id = ?").param(drive).update();
        Callable<Boolean> reserve = () -> {
            try {
                tx.executeWithoutResult(status -> quota.reserve(drive, 300));
                return true;
            } catch (ApiException e) {
                return false;
            }
        };
        int accepted = 0;
        try (var pool = Executors.newFixedThreadPool(12)) {
            for (var result : pool.invokeAll(List.of(reserve, reserve, reserve, reserve, reserve, reserve, reserve, reserve, reserve, reserve, reserve, reserve))) {
                accepted += result.get() ? 1 : 0;
            }
        }
        assertThat(accepted).isEqualTo(3);
        assertThat(user.drive().get("reservedBytes").asLong()).isEqualTo(900);
    }
}
