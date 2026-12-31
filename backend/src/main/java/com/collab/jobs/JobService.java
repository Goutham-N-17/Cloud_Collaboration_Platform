package com.collab.jobs;

import com.collab.common.ApiException;
import com.collab.common.CollabProperties;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.MDC;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

@Service
public class JobService {
    private final JdbcClient jdbc;
    private final ObjectMapper json;
    private final int maxAttempts;

    public JobService(JdbcClient jdbc, ObjectMapper json, CollabProperties properties) {
        this.jdbc = jdbc;
        this.json = json;
        this.maxAttempts = properties.jobs().maxAttempts();
    }

    /**
     * Records a job and its outbox event in the caller's transaction: if the change it belongs to
     * rolls back, so does the job. The key makes a repeated request a no-op.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void enqueue(JobType type, String key, UUID resource, UUID version, UUID workspace, Map<String, String> parameters) {
        UUID id = UUID.randomUUID();
        String correlation = Optional.ofNullable(MDC.get("correlationId")).orElse(id.toString());
        int inserted = jdbc.sql("""
                INSERT INTO background_job_refs (id, idempotency_key, job_type, resource_id, version_id, workspace_id, parameters, status, max_attempts, correlation_id, created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?::jsonb, 'PENDING', ?, ?, now()) ON CONFLICT (idempotency_key) DO NOTHING""")
                .params(id, key, type.name(), resource, version, workspace, toJson(parameters), maxAttempts, correlation).update();
        if (inserted == 1) {
            jdbc.sql("INSERT INTO outbox_events (id, event_type, aggregate_id, payload, status, available_at, created_at) VALUES (?, 'JOB_REQUESTED', ?, ?::jsonb, 'PENDING', now(), now())")
                    .params(UUID.randomUUID(), id, toJson(Map.of("jobType", type.name()))).update();
        }
    }

    private String toJson(Object value) {
        try {
            return json.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException(e);
        }
    }

    public Optional<JobRef> find(UUID id) {
        return jdbc.sql("SELECT " + JobRef.COLUMNS + " FROM background_job_refs WHERE id = ?").param(id).query(JobRef.class).optional();
    }

    /** What users see. Error messages are written for them; stack traces stay in the logs. */
    public record JobView(UUID id, String jobType, UUID resourceId, String resourceName, String status, int attempt, int maxAttempts, Instant nextRetryAt,
                          String errorCode, String errorMessage, Instant createdAt, Instant completedAt, String correlationId) { }

    private static final String VIEW = """
            SELECT j.id, j.job_type, j.resource_id, f.name AS resource_name, j.status, j.attempt, j.max_attempts, j.next_retry_at,
                   j.error_code, j.error_message, j.created_at, j.completed_at, j.correlation_id
            FROM background_job_refs j LEFT JOIN file_entries f ON f.id = j.resource_id
            """;

    public List<JobView> visibleTo(UUID user) {
        return jdbc.sql(VIEW + "WHERE j.workspace_id IN (SELECT workspace_id FROM workspace_members WHERE user_id = ?) ORDER BY j.created_at DESC LIMIT 100")
                .param(user).query(JobView.class).list();
    }

    public JobView view(UUID user, UUID id) {
        return jdbc.sql(VIEW + "WHERE j.id = ? AND j.workspace_id IN (SELECT workspace_id FROM workspace_members WHERE user_id = ?)")
                .params(id, user).query(JobView.class).optional().orElseThrow(() -> ApiException.notFound("Job"));
    }
}
