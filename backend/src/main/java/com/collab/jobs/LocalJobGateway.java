package com.collab.jobs;

import com.collab.common.CollabProperties;
import com.collab.worker.TaskExecutor;
import com.collab.worker.TaskFailure;
import org.slf4j.MDC;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;

/**
 * Runs jobs inside the application, for development and tests without QueueForge. The state of a
 * job is asked for repeatedly by JobTracker; here, asking is what runs the next attempt.
 */
@Component
@ConditionalOnProperty(name = "collab.jobs.mode", havingValue = "local")
public class LocalJobGateway implements JobGateway {
    private final TaskExecutor tasks;
    private final Duration retryDelay;

    public LocalJobGateway(TaskExecutor tasks, CollabProperties properties) {
        this.tasks = tasks;
        this.retryDelay = Duration.ofMillis(properties.jobs().pollIntervalMs() * 2);
    }

    /** Asking runs the job, so a slow document must not hold up the uploads of everybody else. */
    @Override
    public int parallelism() { return 4; }

    @Override
    public String submit(JobRef job) {
        return "local-" + job.id();
    }

    @Override
    public State state(JobRef job) {
        if (job.nextRetryAt() != null && job.nextRetryAt().isAfter(Instant.now())) {
            return new State(job.status(), job.attempt(), job.nextRetryAt(), job.errorCode(), job.errorMessage());
        }
        int attempt = job.attempt() + 1;
        MDC.put("correlationId", job.correlationId());
        try {
            tasks.execute(job.id());
            return new State("SUCCEEDED", attempt, null, null, null);
        } catch (TaskFailure e) {
            if (!e.permanent() && attempt < job.maxAttempts()) {
                return new State("RETRY_WAIT", attempt, Instant.now().plus(retryDelay.multipliedBy(attempt)), e.code(), e.getMessage());
            }
            return new State(e.permanent() ? "FAILED" : "DEAD_LETTERED", attempt, null, e.code(), e.getMessage());
        } finally {
            MDC.remove("correlationId");
        }
    }
}
