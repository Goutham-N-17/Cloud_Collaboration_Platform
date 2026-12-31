package com.collab.jobs;

import java.time.Instant;
import java.util.UUID;

/** A row of background_job_refs: the application's view of a job that QueueForge owns. */
public record JobRef(UUID id, String idempotencyKey, String queueforgeJobId, JobType jobType, UUID resourceId, UUID versionId, UUID workspaceId,
                     String parameters, String status, int attempt, int maxAttempts, Instant nextRetryAt, String errorCode, String errorMessage,
                     Instant appliedAt, String correlationId, Instant createdAt, Instant completedAt) {
    static final String COLUMNS = "id, idempotency_key, queueforge_job_id, job_type, resource_id, version_id, workspace_id, parameters::text AS parameters, status, "
            + "attempt, max_attempts, next_retry_at, error_code, error_message, applied_at, correlation_id, created_at, completed_at";
}
