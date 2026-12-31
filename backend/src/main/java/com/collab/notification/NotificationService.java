package com.collab.notification;

import com.collab.common.ApiException;
import com.fasterxml.jackson.annotation.JsonRawValue;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Service
public class NotificationService {
    private final JdbcClient jdbc;
    private final ObjectMapper json;
    private final RealtimeHub realtime;

    public NotificationService(JdbcClient jdbc, ObjectMapper json, RealtimeHub realtime) {
        this.jdbc = jdbc;
        this.json = json;
        this.realtime = realtime;
    }

    public record NotificationView(UUID id, String type, @JsonRawValue String payload, Instant createdAt, Instant readAt) { }

    /** The key keeps a repeated event from producing a second notification. */
    @Transactional
    public void notify(UUID user, String type, Map<String, String> payload, String dedupKey) {
        String body;
        try {
            body = json.writeValueAsString(payload);
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException(e);
        }
        int inserted = jdbc.sql("INSERT INTO notifications (id, user_id, type, payload, dedup_key, created_at) VALUES (?, ?, ?, ?::jsonb, ?, now()) ON CONFLICT (user_id, dedup_key) DO NOTHING")
                .params(UUID.randomUUID(), user, type, body, dedupKey).update();
        if (inserted == 1) {
            realtime.send(user, "NOTIFICATION", Map.of("type", type, "details", payload));
        }
    }

    public List<NotificationView> list(UUID user) {
        return jdbc.sql("SELECT id, type, payload::text AS payload, created_at, read_at FROM notifications WHERE user_id = ? ORDER BY created_at DESC, id LIMIT 100")
                .param(user).query(NotificationView.class).list();
    }

    @Transactional
    public void markRead(UUID user, UUID id) {
        if (jdbc.sql("UPDATE notifications SET read_at = coalesce(read_at, now()) WHERE id = ? AND user_id = ?").params(id, user).update() == 0) {
            throw ApiException.notFound("Notification");
        }
    }

    @Transactional
    public void markAllRead(UUID user) {
        jdbc.sql("UPDATE notifications SET read_at = now() WHERE user_id = ? AND read_at IS NULL").param(user).update();
    }
}
