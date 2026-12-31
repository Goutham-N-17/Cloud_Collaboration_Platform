package com.collab.jobs;

import com.collab.common.CollabProperties;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/** Requests the periodic cleanups. The time slot is part of the key, so several instances create one job. */
@Component
public class MaintenanceScheduler {
    private static final Map<JobType, Duration> SCHEDULE = Map.of(
            JobType.EXPIRED_UPLOAD_CLEANUP, Duration.ofMinutes(5),
            JobType.RECYCLE_BIN_CLEANUP, Duration.ofHours(1),
            JobType.STORAGE_USAGE_RECONCILIATION, Duration.ofHours(6));

    private final JobService jobs;
    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private final boolean enabled;

    public MaintenanceScheduler(JobService jobs, JdbcClient jdbc, TransactionTemplate tx, CollabProperties properties) {
        this.jobs = jobs;
        this.jdbc = jdbc;
        this.tx = tx;
        this.enabled = properties.runsWorker();
    }

    @Scheduled(fixedDelayString = "${collab.jobs.maintenance-interval-ms}", initialDelayString = "${collab.jobs.maintenance-interval-ms}")
    public void run() {
        if (!enabled) {
            return;
        }
        tx.executeWithoutResult(status -> SCHEDULE.forEach((type, period) ->
                jobs.enqueue(type, type.name().toLowerCase() + ":" + Instant.now().getEpochSecond() / period.toSeconds(), null, null, null, Map.of())));
        tx.executeWithoutResult(status -> repeatFailedChecks());
        tx.executeWithoutResult(status -> {
            jdbc.sql("DELETE FROM outbox_events WHERE status = 'PUBLISHED' AND published_at < now() - interval '7 days'").update();
            jdbc.sql("DELETE FROM processed_events WHERE processed_at < now() - interval '30 days'").update();
            jdbc.sql("DELETE FROM background_job_refs WHERE completed_at < now() - interval '30 days'").update();
            jdbc.sql("DELETE FROM refresh_tokens WHERE expires_at < now() - interval '7 days'").update();
            jdbc.sql("DELETE FROM password_reset_tokens WHERE expires_at < now() - interval '7 days'").update();
        });
    }

    /**
     * A file whose check gave up, because the scanner or the storage was away for too long, must not
     * stay locked for ever. The check is requested again after two minutes, then ever less often.
     */
    private void repeatFailedChecks() {
        jdbc.sql("""
                SELECT j.id, j.job_type, v.file_id, v.id AS version_id, j.workspace_id
                FROM storage_objects o JOIN file_versions v ON v.object_id = o.id
                CROSS JOIN LATERAL (
                    SELECT id, job_type, workspace_id, status, completed_at FROM background_job_refs
                    WHERE resource_id = v.file_id AND version_id = v.id AND job_type IN ('FILE_INTEGRITY_CHECK', 'FILE_VIRUS_SCAN')
                    ORDER BY created_at DESC LIMIT 1) j
                WHERE o.status = 'QUARANTINED' AND j.status = 'DEAD_LETTERED'
                  AND j.completed_at < now() - greatest(interval '2 minutes', (now() - v.created_at) / 10)""")
                .query(FailedCheck.class).list()
                .forEach(check -> jobs.enqueue(check.jobType(), check.jobType().name().toLowerCase() + ":" + check.versionId() + ":after:" + check.id(),
                        check.fileId(), check.versionId(), check.workspaceId(), Map.of()));
    }

    private record FailedCheck(UUID id, JobType jobType, UUID fileId, UUID versionId, UUID workspaceId) { }
}
