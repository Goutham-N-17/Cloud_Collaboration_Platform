package com.collab.support;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.lifecycle.Startables;

import java.time.Duration;
import java.util.UUID;
import java.util.function.BooleanSupplier;

/**
 * Starts the whole application against real PostgreSQL, Redis and S3-compatible storage. The
 * containers and the application are shared by all test classes; each test creates its own users.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "management.server.port=0", "collab.jobs.mode=local", "collab.jobs.poll-interval-ms=100", "collab.role=all",
        "collab.public-url=http://collab.test", "collab.security.signing-secret=test-signing-secret-test-signing-secret",
        "collab.security.internal-token=test-internal-token-test-internal-token", "collab.security.trusted-proxy=true", "collab.security.secure-cookies=false",
        "collab.upload.part-size=5242880", "collab.upload.max-file-size=209715200", "collab.quota.personal-bytes=157286400", "collab.retention.max-versions=3",
        "collab.calls.ringing-timeout=3s", "collab.calls.connecting-timeout=3s", "collab.calls.reconnect-timeout=2s", "collab.calls.sweep-interval-ms=200",
        "collab.calls.turn-secret=turn-secret", "collab.calls.turn-urls=turn:relay.test:3478", "collab.calls.stun-urls=stun:relay.test:3478",
        "spring.mail.port=1", "spring.datasource.hikari.maximum-pool-size=30"})
public abstract class IntegrationTest {
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17.12").withDatabaseName("collab");
    static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7.4.5-alpine").withExposedPorts(6379);
    static final GenericContainer<?> STORAGE = new GenericContainer<>("versity/versitygw:v1.12.0").withExposedPorts(7070)
            .withEnv("ROOT_ACCESS_KEY", "test-access").withEnv("ROOT_SECRET_KEY", "test-secret-key")
            .withCommand("--port", ":7070", "posix", "/tmp").waitingFor(Wait.forListeningPort());

    static {
        Startables.deepStart(POSTGRES, REDIS, STORAGE).join();
    }

    @DynamicPropertySource
    static void connections(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.data.redis.host", REDIS::getHost);
        registry.add("spring.data.redis.port", () -> REDIS.getMappedPort(6379));
        registry.add("collab.storage.endpoint", () -> "http://" + STORAGE.getHost() + ":" + STORAGE.getMappedPort(7070));
        registry.add("collab.storage.access-key", () -> "test-access");
        registry.add("collab.storage.secret-key", () -> "test-secret-key");
    }

    @LocalServerPort
    protected int port;
    @Autowired
    protected ObjectMapper json;
    @Autowired
    protected JdbcClient jdbc;

    protected TestUser anonymous() {
        return new TestUser(port, json);
    }

    protected TestUser register(String name) {
        return anonymous().register(name + UUID.randomUUID().toString().substring(0, 8));
    }

    protected static void eventually(String what, BooleanSupplier condition) {
        long end = System.nanoTime() + Duration.ofSeconds(20).toNanos();
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > end) {
                throw new AssertionError("Not reached in time: " + what);
            }
            try {
                Thread.sleep(50);
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
        }
    }
}
