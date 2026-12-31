package com.collab.integration.queueforge;

import com.collab.common.CollabProperties;
import com.collab.jobs.JobGateway;
import com.collab.jobs.JobRef;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.net.http.HttpClient;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;

/**
 * Client of the QueueForge v1 API. Jobs carry only the ID of our job record; the worker sends it
 * back to our internal task endpoint, so neither file bytes nor credentials enter the queue.
 */
@Component
@ConditionalOnProperty(name = "collab.jobs.mode", havingValue = "queueforge")
public class QueueForgeGateway implements JobGateway {
    /** The job type added to QueueForge by deployment/queueforge/collab-task.patch. */
    static final String JOB_TYPE = "COLLAB_TASK";

    private final RestClient http;
    private final String queue;

    public QueueForgeGateway(CollabProperties properties, RestClient.Builder builder) {
        CollabProperties.QueueForge settings = properties.jobs().queueforge();
        if (settings.apiKey() == null || settings.apiKey().isBlank()) {
            throw new IllegalArgumentException("COLLAB_QUEUEFORGE_API_KEY must be set when COLLAB_JOBS_MODE is queueforge");
        }
        JdkClientHttpRequestFactory requests = new JdkClientHttpRequestFactory(HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).connectTimeout(Duration.ofSeconds(3)).build());
        requests.setReadTimeout(Duration.ofSeconds(10));
        this.http = builder.baseUrl(settings.url().toString()).requestFactory(requests).defaultHeader("X-API-Key", settings.apiKey()).build();
        this.queue = settings.queue();
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record Submitted(String jobId) { }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record Failure(String errorCode, String message) { }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record Job(String status, int attemptCount, Instant nextAttemptAt, Failure failure) { }

    @Override
    public String submit(JobRef job) {
        Submitted answer = http.post().uri("/api/v1/jobs")
                .header("Idempotency-Key", job.idempotencyKey()).header("X-Correlation-Id", job.correlationId())
                .body(Map.of("type", JOB_TYPE, "queue", queue, "priority", job.jobType().priority(), "maxAttempts", job.maxAttempts(),
                        "timeoutSeconds", job.jobType().timeoutSeconds(), "payload", Map.of("taskId", job.id().toString(), "taskType", job.jobType().name())))
                .retrieve().body(Submitted.class);
        return answer.jobId();
    }

    @Override
    public State state(JobRef job) {
        Job found = http.get().uri("/api/v1/jobs/{id}", job.queueforgeJobId()).header("X-Correlation-Id", job.correlationId()).retrieve().body(Job.class);
        String code = null;
        String message = null;
        if (found.failure() != null && !"SUCCEEDED".equals(found.status())) {
            // Our worker reports "CODE: message"; failures of QueueForge itself have their own code.
            String text = found.failure().message() == null ? "" : found.failure().message();
            int colon = text.indexOf(": ");
            boolean ours = colon > 0 && text.substring(0, colon).matches("[A-Z][A-Z0-9_]{2,47}");
            code = ours ? text.substring(0, colon) : found.failure().errorCode();
            message = shorten(ours ? text.substring(colon + 2) : text);
        }
        String status = switch (found.status()) {
            case "SUBMITTED", "SCHEDULED", "QUEUED" -> "SUBMITTED";
            // Our tasks are idempotent, so QueueForge does not use this; an operator decides if it ever happens.
            case "RECONCILIATION_REQUIRED" -> "RUNNING";
            default -> found.status();
        };
        return new State(status, found.attemptCount(), found.nextAttemptAt(), code, message);
    }

    private static String shorten(String text) {
        return text.length() <= 300 ? text : text.substring(0, 297) + "...";
    }
}
