package com.collab.call;

import com.collab.common.ApiException;
import com.collab.common.CollabProperties;
import com.collab.common.Secrets;
import com.collab.notification.NotificationService;
import com.collab.notification.RealtimeHub;
import com.collab.user.UserService;
import com.collab.workspace.WorkspaceService;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;

/** One-to-one calls. PostgreSQL holds the truth; realtime messages only announce it. */
@Service
public class CallService {
    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private final RealtimeHub realtime;
    private final NotificationService notifications;
    private final WorkspaceService workspaces;
    private final UserService users;
    private final MeterRegistry metrics;
    private final CollabProperties.Calls settings;
    private final boolean sweeps;

    public CallService(JdbcClient jdbc, TransactionTemplate tx, RealtimeHub realtime, NotificationService notifications, WorkspaceService workspaces,
                       UserService users, MeterRegistry metrics, CollabProperties properties) {
        this.jdbc = jdbc;
        this.tx = tx;
        this.realtime = realtime;
        this.notifications = notifications;
        this.workspaces = workspaces;
        this.users = users;
        this.metrics = metrics;
        this.settings = properties.calls();
        this.sweeps = properties.runsApi();
    }

    /** Duration counts from the connection, not from the first ring. */
    public record CallView(UUID id, CallStatus status, UserService.PublicUser caller, UserService.PublicUser receiver, Instant startedAt,
                           Instant answeredAt, Instant connectedAt, Instant endedAt, String endReason, Long durationSeconds) { }

    public record IceServer(List<String> urls, String username, String credential) { }

    // ---- lifecycle

    public CallView start(UUID caller, UUID receiver) {
        if (caller.equals(receiver)) {
            throw ApiException.badRequest("INVALID_RECEIVER", "You cannot call yourself");
        }
        users.publicUser(receiver);
        if (!workspaces.shareTeam(caller, receiver)) {
            throw ApiException.forbidden("You can only call people who share a team workspace with you");
        }
        boolean online = realtime.online(receiver);
        try {
            return tx.execute(status -> {
                UUID id = UUID.randomUUID();
                jdbc.sql("INSERT INTO calls (id, caller_id, receiver_id, status, started_at, state_changed_at) VALUES (?, ?, ?, 'INITIATED', now(), now())").params(id, caller, receiver).update();
                event(id, CallStatus.INITIATED, caller);
                // Both inserts in a fixed order: two people calling each other cannot deadlock, one of them is told "busy".
                Stream.of(caller, receiver).sorted().forEach(user ->
                        jdbc.sql("INSERT INTO active_call_participants (user_id, call_id) VALUES (?, ?)").params(user, id).update());
                Call call = move(lock(id), online ? CallStatus.RINGING : CallStatus.MISSED, caller, online ? null : "OFFLINE");
                CallView view = view(call);
                if (online) {
                    realtime.send(receiver, "CALL_INCOMING", view);
                }
                return view;
            });
        } catch (DuplicateKeyException e) {
            throw ApiException.conflict("USER_BUSY", "One of you is already in a call");
        }
    }

    @Transactional
    public CallView accept(UUID user, UUID id) {
        return view(move(requireReceiver(user, id), CallStatus.CONNECTING, user, null));
    }

    @Transactional
    public CallView reject(UUID user, UUID id) {
        return view(move(requireReceiver(user, id), CallStatus.REJECTED, user, "REJECTED"));
    }

    @Transactional
    public CallView cancel(UUID user, UUID id) {
        Call call = requireParticipant(user, id);
        if (!call.callerId().equals(user)) {
            throw ApiException.forbidden("Only the caller can cancel a call");
        }
        return view(move(call, CallStatus.CANCELLED, user, "CANCELLED"));
    }

    /** Hanging up twice, or both at once, is fine. */
    @Transactional
    public CallView end(UUID user, UUID id) {
        Call call = requireParticipant(user, id);
        return view(call.status().isTerminal() ? call : move(call, CallStatus.ENDED, user, "HANG_UP"));
    }

    /** A browser reports whether media flows. Reports that arrive late or twice change nothing. */
    @Transactional
    public void connectionChanged(UUID user, UUID id, boolean connected) {
        Call call = requireParticipant(user, id);
        CallStatus next = connected ? CallStatus.CONNECTED : CallStatus.RECONNECTING;
        if (call.status() != next && call.status().next().contains(next)) {
            move(call, next, user, null);
        }
    }

    private Call requireReceiver(UUID user, UUID id) {
        Call call = requireParticipant(user, id);
        if (!call.receiverId().equals(user)) {
            throw ApiException.forbidden("Only the person who is called can answer");
        }
        return call;
    }

    private Call requireParticipant(UUID user, UUID id) {
        Call call = lock(id);
        if (!call.involves(user)) {
            throw ApiException.notFound("Call");
        }
        return call;
    }

    private Call lock(UUID id) {
        return jdbc.sql("SELECT * FROM calls WHERE id = ? FOR UPDATE").param(id).query(Call.class).optional().orElseThrow(() -> ApiException.notFound("Call"));
    }

    /** The only place that changes a call. The row is locked by the caller. */
    private Call move(Call call, CallStatus next, UUID actor, String reason) {
        if (!call.status().next().contains(next)) {
            throw ApiException.conflict("INVALID_CALL_STATE", "The call is already " + call.status().name().toLowerCase());
        }
        Call changed = jdbc.sql("""
                UPDATE calls SET status = :s, state_changed_at = now(), end_reason = :reason,
                       answered_at = CASE WHEN :s = 'CONNECTING' THEN now() ELSE answered_at END,
                       connected_at = CASE WHEN :s = 'CONNECTED' THEN coalesce(connected_at, now()) ELSE connected_at END,
                       ended_at = CASE WHEN :end THEN now() END
                WHERE id = :id RETURNING *""").param("s", next.name()).param("reason", reason).param("end", next.isTerminal()).param("id", call.id())
                .query(Call.class).single();
        event(call.id(), next, actor);
        if (next.isTerminal()) {
            jdbc.sql("DELETE FROM active_call_participants WHERE call_id = ?").param(call.id()).update();
            metrics.counter("collab.calls.finished", "status", next.name()).increment();
        }
        if (next == CallStatus.MISSED) {
            notifications.notify(call.receiverId(), "MISSED_CALL", Map.of("caller", users.publicUser(call.callerId()).displayName()), "missed:" + call.id());
        }
        CallView view = view(changed);
        realtime.send(call.callerId(), "CALL_STATE", view);
        realtime.send(call.receiverId(), "CALL_STATE", view);
        return changed;
    }

    private void event(UUID call, CallStatus type, UUID actor) {
        jdbc.sql("INSERT INTO call_events (call_id, event_type, actor_id, created_at) VALUES (?, ?, ?, now())").params(call, type.name(), actor).update();
    }

    // ---- signaling

    /** Passes connection data to the other participant. The sender comes from the socket, never from the message. */
    public void relay(UUID sender, UUID callId, String type, Map<String, Object> message) {
        Call call = find(callId);
        if (!call.involves(sender)) {
            throw ApiException.notFound("Call");
        }
        if (!call.status().allowsSignaling()) {
            throw ApiException.conflict("INVALID_CALL_STATE", "The call is not active");
        }
        realtime.send(call.peerOf(sender), type, message);
    }

    /** Credentials for the relay that expire on their own (the TURN REST scheme coturn understands). */
    public List<IceServer> iceServers(UUID user) {
        List<IceServer> servers = new ArrayList<>();
        if (!settings.stunUrls().isEmpty()) {
            servers.add(new IceServer(settings.stunUrls(), null, null));
        }
        if (!settings.turnUrls().isEmpty() && settings.turnSecret() != null && !settings.turnSecret().isBlank()) {
            String username = Instant.now().plus(Duration.ofHours(2)).getEpochSecond() + ":" + user;
            servers.add(new IceServer(settings.turnUrls(), username, Base64.getEncoder().encodeToString(Secrets.hmac("HmacSHA1", settings.turnSecret(), username))));
        }
        return servers;
    }

    // ---- timeouts

    private record Overdue(UUID id, CallStatus status) { }

    /** Ends calls nobody answers and calls whose browsers disappeared. Safe on several instances. */
    @Scheduled(fixedDelayString = "${collab.calls.sweep-interval-ms}")
    public void sweep() {
        if (!sweeps) {
            return;
        }
        jdbc.sql("""
                SELECT id, status FROM calls WHERE status = 'RINGING' AND state_changed_at < now() - make_interval(secs => :ringing)
                    OR status IN ('INITIATED', 'CONNECTING') AND state_changed_at < now() - make_interval(secs => :connecting)
                    OR status = 'RECONNECTING' AND state_changed_at < now() - make_interval(secs => :reconnecting) LIMIT 100""")
                .param("ringing", settings.ringingTimeout().toSeconds()).param("connecting", settings.connectingTimeout().toSeconds())
                .param("reconnecting", settings.reconnectTimeout().toSeconds()).query(Overdue.class).list()
                .forEach(o -> moveIf(o.id(), o.status(), o.status() == CallStatus.RINGING ? CallStatus.MISSED : CallStatus.FAILED,
                        o.status() == CallStatus.RINGING ? "NO_ANSWER" : "CONNECTION_TIMEOUT"));
        jdbc.sql("SELECT * FROM calls WHERE status = 'CONNECTED' AND state_changed_at < now() - interval '5 seconds' LIMIT 500").query(Call.class).list().stream()
                .filter(call -> !realtime.online(call.callerId()) || !realtime.online(call.receiverId()))
                .forEach(call -> moveIf(call.id(), CallStatus.CONNECTED, CallStatus.RECONNECTING, null));
    }

    private void moveIf(UUID id, CallStatus expected, CallStatus next, String reason) {
        tx.executeWithoutResult(status -> {
            Call call = lock(id);
            if (call.status() == expected) {
                move(call, next, null, reason);
            }
        });
    }

    // ---- reading

    private Call find(UUID id) {
        return jdbc.sql("SELECT * FROM calls WHERE id = ?").param(id).query(Call.class).optional().orElseThrow(() -> ApiException.notFound("Call"));
    }

    public CallView get(UUID user, UUID id) {
        Call call = find(id);
        if (!call.involves(user)) {
            throw ApiException.notFound("Call");
        }
        return view(call);
    }

    /** The live call of a user, so a reloaded or reconnected page can pick it up again. */
    public CallView active(UUID user) {
        return jdbc.sql("SELECT c.* FROM calls c JOIN active_call_participants a ON a.call_id = c.id WHERE a.user_id = ?").param(user).query(Call.class).optional().map(this::view).orElse(null);
    }

    public List<CallView> history(UUID user) {
        return jdbc.sql("SELECT * FROM calls WHERE caller_id = :u OR receiver_id = :u ORDER BY started_at DESC LIMIT 50").param("u", user).query(Call.class).list().stream().map(this::view).toList();
    }

    private CallView view(Call c) {
        Long seconds = c.connectedAt() == null || c.endedAt() == null ? null : Duration.between(c.connectedAt(), c.endedAt()).toSeconds();
        return new CallView(c.id(), c.status(), users.publicUser(c.callerId()), users.publicUser(c.receiverId()), c.startedAt(), c.answeredAt(), c.connectedAt(), c.endedAt(), c.endReason(), seconds);
    }
}
