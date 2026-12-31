package com.collab.worker;

import com.collab.common.ApiException;
import com.collab.common.StorageUnavailableException;
import com.collab.jobs.JobRef;
import com.collab.jobs.JobService;
import com.collab.jobs.JobType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Runs one attempt of a task, whoever asked for it: QueueForge or the local gateway. */
@Component
public class TaskExecutor {
    private static final Logger log = LoggerFactory.getLogger(TaskExecutor.class);

    private final JobService jobs;
    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private final Map<JobType, TaskHandler> handlers = new EnumMap<>(JobType.class);

    public TaskExecutor(JobService jobs, JdbcClient jdbc, TransactionTemplate tx, List<TaskHandler> all) {
        this.jobs = jobs;
        this.jdbc = jdbc;
        this.tx = tx;
        all.forEach(h -> handlers.put(h.type(), h));
        if (handlers.size() != JobType.values().length) {
            throw new IllegalStateException("Every job type needs exactly one handler");
        }
    }

    public void execute(UUID jobId) {
        JobRef job = jobs.find(jobId).orElseThrow(() -> TaskFailure.permanent("UNKNOWN_TASK", "The task no longer exists"));
        if (job.appliedAt() != null) {
            return;
        }
        try {
            Runnable changes = handlers.get(job.jobType()).run(job);
            tx.executeWithoutResult(status -> {
                // A second delivery waits here for the first one and then finds nothing left to do.
                int first = jdbc.sql("UPDATE background_job_refs SET applied_at = now() WHERE id = ? AND applied_at IS NULL").param(jobId).update();
                if (first == 1) {
                    changes.run();
                }
            });
        } catch (TaskFailure e) {
            log.info("Task {} {} failed: {} ({})", job.jobType(), jobId, e.code(), e.permanent() ? "permanent" : "will retry");
            throw e;
        } catch (StorageUnavailableException e) {
            throw TaskFailure.temporary("STORAGE_UNAVAILABLE", "File storage was not available", e);
        } catch (ApiException e) {
            throw TaskFailure.permanent(e.code(), e.getMessage());
        } catch (Exception e) {
            log.error("Task {} {} failed unexpectedly", job.jobType(), jobId, e);
            throw TaskFailure.temporary("INTERNAL_ERROR", "The task failed unexpectedly", e);
        }
    }

    public void failed(JobRef job, String code, String message) {
        log.warn("Job {} {} finally failed: {}", job.jobType(), job.id(), code);
        handlers.get(job.jobType()).failed(job, code, message);
    }
}
