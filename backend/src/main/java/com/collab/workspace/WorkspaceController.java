package com.collab.workspace;

import com.collab.common.RateLimiter;
import com.collab.security.CurrentUser;
import com.collab.workspace.WorkspaceService.InvitationView;
import com.collab.workspace.WorkspaceService.MemberView;
import com.collab.workspace.WorkspaceService.WorkspaceView;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.time.Duration;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1")
public class WorkspaceController {
    private final WorkspaceService workspaces;
    private final RateLimiter limiter;

    public WorkspaceController(WorkspaceService workspaces, RateLimiter limiter) {
        this.workspaces = workspaces;
        this.limiter = limiter;
    }

    public record Name(@NotBlank @Size(max = 80) String name) { }

    public record Invite(@NotBlank @Email @Size(max = 254) String email, @NotNull WorkspaceRole role) { }

    public record Role(@NotNull WorkspaceRole role) { }

    @GetMapping("/workspaces")
    public List<WorkspaceView> list(@CurrentUser UUID user) {
        return workspaces.list(user);
    }

    @PostMapping("/workspaces")
    @ResponseStatus(HttpStatus.CREATED)
    public WorkspaceView create(@CurrentUser UUID user, @Valid @RequestBody Name body) {
        return workspaces.createTeam(user, body.name());
    }

    @GetMapping("/workspaces/{id}")
    public WorkspaceView get(@CurrentUser UUID user, @PathVariable UUID id) {
        return workspaces.get(user, id);
    }

    @PatchMapping("/workspaces/{id}")
    public WorkspaceView rename(@CurrentUser UUID user, @PathVariable UUID id, @Valid @RequestBody Name body) {
        return workspaces.rename(user, id, body.name());
    }

    @GetMapping("/workspaces/{id}/members")
    public List<MemberView> members(@CurrentUser UUID user, @PathVariable UUID id) {
        return workspaces.members(user, id);
    }

    @PatchMapping("/workspaces/{id}/members/{userId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void changeRole(@CurrentUser UUID user, @PathVariable UUID id, @PathVariable UUID userId, @Valid @RequestBody Role body) {
        workspaces.changeRole(user, id, userId, body.role());
    }

    @DeleteMapping("/workspaces/{id}/members/{userId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void remove(@CurrentUser UUID user, @PathVariable UUID id, @PathVariable UUID userId) {
        workspaces.removeMember(user, id, userId);
    }

    @GetMapping("/workspaces/{id}/invitations")
    public List<InvitationView> pending(@CurrentUser UUID user, @PathVariable UUID id) {
        return workspaces.workspaceInvitations(user, id);
    }

    @PostMapping("/workspaces/{id}/invitations")
    @ResponseStatus(HttpStatus.CREATED)
    public InvitationView invite(@CurrentUser UUID user, @PathVariable UUID id, @Valid @RequestBody Invite body) {
        limiter.check("invite", user.toString(), 60, Duration.ofHours(1));
        return workspaces.invite(user, id, body.email(), body.role());
    }

    @DeleteMapping("/workspaces/{id}/invitations/{invitationId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void revoke(@CurrentUser UUID user, @PathVariable UUID id, @PathVariable UUID invitationId) {
        workspaces.revokeInvitation(user, id, invitationId);
    }

    @GetMapping("/invitations")
    public List<InvitationView> mine(@CurrentUser UUID user) {
        return workspaces.myInvitations(user);
    }

    @PostMapping("/invitations/{id}/accept")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void accept(@CurrentUser UUID user, @PathVariable UUID id) {
        workspaces.answer(user, id, true);
    }

    @PostMapping("/invitations/{id}/reject")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void reject(@CurrentUser UUID user, @PathVariable UUID id) {
        workspaces.answer(user, id, false);
    }
}
