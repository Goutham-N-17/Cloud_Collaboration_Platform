package com.collab.jobs;

import com.collab.common.CollabProperties;
import com.collab.worker.TaskExecutor;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

/** Follows submitted jobs until they end, and applies a final failure exactly once. */
@Component
public class JobTracker {
    private static final Logger log = LoggerFactory.getLogger(JobTracker.class);

    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private final JobGateway gateway;
    private final TaskExecutor tasks;
    private final MeterRegistry metrics;
    private final boolean enabled;
    private final Semaphore slots;
    private final ExecutorService pool;
    private final Set<UUID> running = ConcurrentHashMap.newKeySet();

    public JobTracker(JdbcClient jdbc, TransactionTemplate tx, JobGateway gateway, TaskExecutor tasks, MeterRegistry metrics, CollabProperties properties) {
        this.jdbc = jdbc;
        this.tx = tx;
        this.gateway = gateway;
        this.tasks = tasks;
        this.metrics = metrics;
        this.enabled = properties.runsWorker();
        this.slots = new Semaphore(gateway.parallelism());
        this.pool = Executors.newFixedThreadPool(gateway.parallelism(), Thread.ofPlatform().name("job-", 0).factory());
    }

    @Scheduled(fixedDelayString = "${collab.jobs.poll-interval-ms}")
    public void poll() throws InterruptedException {
        if (!enabled) {
            return;
        }
        List<JobRef> due;
        do {
            slots.acquire();
            int free = 1 + slots.drainPermits();
            try {
                due = claim(free);
            } catch (RuntimeException e) {
                slots.release(free);
                throw e;
            }
            slots.release(free - due.size());
            due.forEach(this::check);
        } while (!due.isEmpty());
    }

    /** Young jobs are asked for often, old ones rarely: a tenth of their age, between 1 and 30 seconds. */
    private List<JobRef> claim(int limit) {
        List<UUID> skip = new ArrayList<>(running);
        skip.add(new UUID(0, 0));
        return jdbc.sql("""
                UPDATE background_job_refs SET poll_after = now() + least(interval '30 seconds', greatest(interval '1 second', (now() - created_at) / 10)) WHERE id IN (
                    SELECT id FROM background_job_refs WHERE status IN ('SUBMITTED', 'RUNNING', 'RETRY_WAIT') AND poll_after <= now() AND id NOT IN (:skip)
                    ORDER BY poll_after LIMIT :limit FOR UPDATE SKIP LOCKED)
                RETURNING\s""" + JobRef.COLUMNS).param("skip", skip).param("limit", limit).query(JobRef.class).list();
    }

    private void check(JobRef job) {
        running.add(job.id());
        pool.execute(() -> {
            try {
                update(job, gateway.state(job));
            } catch (RuntimeException e) {
                log.warn("Cannot read the state of job {}: {}", job.id(), e.getMessage());
            } finally {
                running.remove(job.id());
                slots.release();
            }
        });
    }

    /** Lets running tasks end. One that does not is simply run again after the restart. */
    @PreDestroy
    void stop() throws InterruptedException {
        pool.shutdown();
        if (!pool.awaitTermination(20, TimeUnit.SECONDS)) {
            pool.shutdownNow();
        }
    }

    void update(JobRef job, JobGateway.State state) {
        tx.executeWithoutResult(status -> {
            jdbc.sql("""
                    UPDATE background_job_refs SET status = ?, attempt = ?, next_retry_at = ?, error_code = ?, error_message = ?,
                           completed_at = CASE WHEN ? THEN now() END WHERE id = ? AND completed_at IS NULL""")
                    .params(state.status(), state.attempt(), state.nextRetryAt() == null ? null : Timestamp.from(state.nextRetryAt()),
                            state.errorCode(), state.errorMessage(), state.finished(), job.id()).update();
            if (!state.finished()) {
                return;
            }
            int first = jdbc.sql("INSERT INTO processed_events (consumer, event_id, processed_at) VALUES ('job-result', ?, now()) ON CONFLICT DO NOTHING")
                    .param(job.id() + ":" + state.status()).update();
            if (first == 1) {
                metrics.counter("collab.jobs.finished", "type", job.jobType().name(), "status", state.status()).increment();
                if (!"SUCCEEDED".equals(state.status())) {
                    tasks.failed(job, state.errorCode(), state.errorMessage());
                }
            }
        });
    }
}
