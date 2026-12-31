package com.collab.call;

import com.collab.call.CallService.CallView;
import com.collab.common.RateLimiter;
import com.collab.notification.RealtimeHub;
import com.collab.security.CurrentUser;
import com.collab.user.UserService;
import com.collab.workspace.WorkspaceService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/calls")
public class CallController {
    private final CallService calls;
    private final SignalingTickets tickets;
    private final RateLimiter limiter;
    private final WorkspaceService workspaces;
    private final RealtimeHub realtime;
    private final UserService users;

    public CallController(CallService calls, SignalingTickets tickets, RateLimiter limiter, WorkspaceService workspaces, RealtimeHub realtime, UserService users) {
        this.calls = calls;
        this.tickets = tickets;
        this.limiter = limiter;
        this.workspaces = workspaces;
        this.realtime = realtime;
        this.users = users;
    }

    public record Start(@NotNull UUID receiverId) { }

    public record Presence(UserService.PublicUser user, boolean online, boolean callable) { }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public CallView start(@CurrentUser UUID user, @Valid @RequestBody Start body) {
        limiter.check("call", user.toString(), 20, Duration.ofMinutes(1));
        return calls.start(user, body.receiverId());
    }

    @PostMapping("/{id}/accept")
    public CallView accept(@CurrentUser UUID user, @PathVariable UUID id) { return calls.accept(user, id); }

    @PostMapping("/{id}/reject")
    public CallView reject(@CurrentUser UUID user, @PathVariable UUID id) { return calls.reject(user, id); }

    @PostMapping("/{id}/cancel")
    public CallView cancel(@CurrentUser UUID user, @PathVariable UUID id) { return calls.cancel(user, id); }

    @PostMapping("/{id}/end")
    public CallView end(@CurrentUser UUID user, @PathVariable UUID id) { return calls.end(user, id); }

    @GetMapping("/history")
    public List<CallView> history(@CurrentUser UUID user) { return calls.history(user); }

    @GetMapping("/active")
    public ResponseEntity<CallView> active(@CurrentUser UUID user) {
        CallView view = calls.active(user);
        return view == null ? ResponseEntity.noContent().build() : ResponseEntity.ok(view);
    }

    @GetMapping("/{id}")
    public CallView get(@CurrentUser UUID user, @PathVariable UUID id) { return calls.get(user, id); }

    /** Presence is visible only to people who may call each other. */
    @GetMapping("/presence/{userId}")
    public Presence presence(@CurrentUser UUID user, @PathVariable UUID userId) {
        boolean callable = workspaces.shareTeam(user, userId);
        return new Presence(users.publicUser(userId), callable && realtime.online(userId), callable);
    }

    @GetMapping("/ice-servers")
    public List<CallService.IceServer> iceServers(@CurrentUser UUID user) { return calls.iceServers(user); }

    /** Browsers cannot send an Authorization header with a WebSocket, so the socket opens with this one-time ticket. */
    @PostMapping("/socket-ticket")
    public Map<String, String> ticket(@CurrentUser UUID user) { return Map.of("ticket", tickets.issue(user)); }
}
