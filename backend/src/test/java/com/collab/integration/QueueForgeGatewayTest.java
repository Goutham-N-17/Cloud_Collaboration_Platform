package com.collab.integration.queueforge;

import com.collab.common.CollabProperties;
import com.collab.jobs.JobGateway;
import com.collab.jobs.JobRef;
import com.collab.jobs.JobType;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Checks our side of the contract in QueueForge's docs/api.md against a stub that answers like it. */
class QueueForgeGatewayTest {
    private HttpServer server;
    private volatile int status = 200;
    private volatile String answer = "{}";
    private volatile String request;
    private QueueForgeGateway gateway;
    private final JobRef job = new JobRef(UUID.randomUUID(), "file_virus_scan:1", "qf-1", JobType.FILE_VIRUS_SCAN, null, null, null, "{}", "SUBMITTED", 0, 3,
            null, null, null, null, "corr-1", Instant.now(), null);

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            var h = exchange.getRequestHeaders();
            request = exchange.getRequestMethod() + " " + exchange.getRequestURI() + " " + h.getFirst("X-API-Key") + " " + h.getFirst("Idempotency-Key") + " "
                    + h.getFirst("X-Correlation-Id") + " " + new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            byte[] body = answer.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        var settings = new CollabProperties.QueueForge(URI.create("http://127.0.0.1:" + server.getAddress().getPort()), "qf_key", "default");
        gateway = new QueueForgeGateway(new CollabProperties(null, null, null, null, null, null, null, new CollabProperties.Jobs(null, 3, 1, 1, settings), null, null), RestClient.builder());
    }

    @AfterEach
    void stop() { server.stop(0); }

    @Test
    void submitsReferencesOnly() {
        status = 202;
        answer = "{\"jobId\":\"abc\",\"status\":\"SUBMITTED\",\"newField\":1}";
        assertThat(gateway.submit(job)).isEqualTo("abc");
        assertThat(request).startsWith("POST /api/v1/jobs qf_key file_virus_scan:1 corr-1 ").contains("\"type\":\"COLLAB_TASK\"", "\"taskId\":\"" + job.id() + "\"",
                "\"taskType\":\"FILE_VIRUS_SCAN\"", "\"priority\":\"HIGH\"", "\"maxAttempts\":3");
    }

    @Test
    void anOutageIsAnErrorSoTheOutboxTriesAgain() {
        status = 503;
        assertThatThrownBy(() -> gateway.submit(job)).isInstanceOf(RestClientException.class);
        server.stop(0);
        assertThatThrownBy(() -> gateway.submit(job)).isInstanceOf(RestClientException.class);
    }

    @Test
    void translatesFailures() {
        answer = "{\"status\":\"DEAD_LETTERED\",\"attemptCount\":3,\"failure\":{\"errorCode\":\"PERMANENT_HANDLER_ERROR\",\"message\":\"INVALID_PDF: The structure is invalid\"}}";
        assertThat(gateway.state(job)).isEqualTo(new JobGateway.State("DEAD_LETTERED", 3, null, "INVALID_PDF", "The structure is invalid"));
        assertThat(request).startsWith("GET /api/v1/jobs/qf-1 ");
        answer = "{\"status\":\"RETRY_WAIT\",\"attemptCount\":1,\"nextAttemptAt\":\"2026-12-29T10:00:00Z\",\"failure\":{\"errorCode\":\"WORKER_LOST\",\"message\":\"The worker stopped responding.\"}}";
        assertThat(gateway.state(job)).isEqualTo(new JobGateway.State("RETRY_WAIT", 1, Instant.parse("2026-12-29T10:00:00Z"), "WORKER_LOST", "The worker stopped responding."));
        answer = "{\"status\":\"QUEUED\",\"attemptCount\":0}";
        assertThat(gateway.state(job).finished()).isFalse();
    }

    @Test
    void aSuccessfulJobHasNoError() {
        answer = "{\"status\":\"SUCCEEDED\",\"attemptCount\":2,\"failure\":{\"errorCode\":\"WORKER_LOST\",\"message\":\"x\"}}";
        assertThat(gateway.state(job)).isEqualTo(new JobGateway.State("SUCCEEDED", 2, null, null, null));
    }
}
