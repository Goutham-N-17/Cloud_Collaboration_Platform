package com.collab.call;

import com.collab.common.Secrets;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.Optional;
import java.util.UUID;

/** One-time tickets for opening the WebSocket, valid for 30 seconds on every backend instance. */
@Component
public class SignalingTickets {
    private final StringRedisTemplate redis;

    public SignalingTickets(StringRedisTemplate redis) {
        this.redis = redis;
    }

    public String issue(UUID user) {
        String ticket = Secrets.randomToken();
        redis.opsForValue().set("ws-ticket:" + Secrets.sha256Hex(ticket), user.toString(), Duration.ofSeconds(30));
        return ticket;
    }

    public Optional<UUID> redeem(String ticket) {
        return Optional.ofNullable(redis.opsForValue().getAndDelete("ws-ticket:" + Secrets.sha256Hex(ticket))).map(UUID::fromString);
    }
}
