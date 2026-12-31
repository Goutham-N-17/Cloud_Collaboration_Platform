package com.collab.common;

import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.List;

/** Fixed-window counters in Redis, shared by all backend instances. */
@Component
public class RateLimiter {
    // INCR and PEXPIRE in one step: a crash cannot leave a counter that never expires.
    private static final DefaultRedisScript<Long> COUNT = new DefaultRedisScript<>(
            "local n = redis.call('INCR', KEYS[1]) if n == 1 then redis.call('PEXPIRE', KEYS[1], ARGV[1]) end return n", Long.class);

    private final StringRedisTemplate redis;

    public RateLimiter(StringRedisTemplate redis) {
        this.redis = redis;
    }

    /** Throws 429 once {@code key} was used more than {@code limit} times within the window. */
    public void check(String action, String key, int limit, Duration window) {
        // The key is hashed so that e-mail addresses are not stored in Redis.
        Long used = redis.execute(COUNT, List.of("rl:" + action + ":" + Secrets.sha256Hex(key)), String.valueOf(window.toMillis()));
        if (used != null && used > limit) {
            throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "RATE_LIMITED", "Too many attempts. Wait a little and try again.");
        }
    }
}
