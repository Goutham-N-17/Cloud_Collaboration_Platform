package com.collab.notification;

import com.collab.common.CollabProperties;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Delivers messages to the open browser tabs of a user, whichever backend instance they are
 * connected to: every instance listens to one Redis channel and passes on what concerns its own
 * tabs. Delivery is best effort; clients read the durable state again after they reconnect.
 */
@Component
public class RealtimeHub {
    private static final Logger log = LoggerFactory.getLogger(RealtimeHub.class);
    private static final String CHANNEL = "collab:realtime";

    private final StringRedisTemplate redis;
    private final ObjectMapper json;
    private final Duration presenceTtl;
    private final Map<UUID, Set<WebSocketSession>> local = new ConcurrentHashMap<>();

    public RealtimeHub(StringRedisTemplate redis, ObjectMapper json, CollabProperties properties) {
        this.redis = redis;
        this.json = json;
        this.presenceTtl = properties.calls().presenceTtl();
    }

    @Component
    static class Subscription {
        @Bean
        RedisMessageListenerContainer realtimeListener(RedisConnectionFactory connections, RealtimeHub hub) {
            RedisMessageListenerContainer container = new RedisMessageListenerContainer();
            container.setConnectionFactory(connections);
            container.addMessageListener((message, pattern) -> hub.deliver(new String(message.getBody(), StandardCharsets.UTF_8)), new ChannelTopic(CHANNEL));
            return container;
        }
    }

    /** Sends after the current transaction commits, so nobody hears about a change that was rolled back. */
    public void send(UUID user, String type, Object payload) {
        Runnable publish = () -> {
            try {
                redis.convertAndSend(CHANNEL, json.writeValueAsString(Map.of("user", user, "message", Map.of("v", 1, "type", type, "payload", payload))));
            } catch (JsonProcessingException | RuntimeException e) {
                log.warn("A {} message was not delivered: {}", type, e.getMessage());
            }
        };
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() { publish.run(); }
            });
        } else {
            publish.run();
        }
    }

    private void deliver(String body) {
        try {
            JsonNode envelope = json.readTree(body);
            TextMessage message = new TextMessage(json.writeValueAsString(envelope.get("message")));
            for (WebSocketSession session : local.getOrDefault(UUID.fromString(envelope.get("user").asText()), Set.of())) {
                try {
                    session.sendMessage(message);
                } catch (IOException | RuntimeException e) {
                    log.debug("Tab {} is gone", session.getId());
                }
            }
        } catch (IOException e) {
            log.warn("Unreadable realtime message");
        }
    }

    // ---- presence: one sorted-set entry per tab, scored with the time at which it counts as gone

    public void connected(UUID user, WebSocketSession session) {
        local.computeIfAbsent(user, u -> ConcurrentHashMap.newKeySet()).add(session);
        alive(user, session.getId());
    }

    public void alive(UUID user, String sessionId) {
        redis.opsForZSet().add(key(user), sessionId, System.currentTimeMillis() + presenceTtl.toMillis());
        redis.expire(key(user), presenceTtl.multipliedBy(2));
    }

    public void disconnected(UUID user, WebSocketSession session) {
        local.computeIfPresent(user, (u, sessions) -> {
            sessions.remove(session);
            return sessions.isEmpty() ? null : sessions;
        });
        redis.opsForZSet().remove(key(user), session.getId());
    }

    public boolean online(UUID user) {
        Long tabs = redis.opsForZSet().count(key(user), System.currentTimeMillis(), Double.POSITIVE_INFINITY);
        return tabs != null && tabs > 0;
    }

    private static String key(UUID user) {
        return "presence:" + user;
    }
}
