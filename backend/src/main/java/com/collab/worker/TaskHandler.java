package com.collab.worker;

import com.collab.jobs.JobRef;
import com.collab.jobs.JobType;

/**
 * Does the work of one job type. A task may run more than once, so {@link #run} only does things
 * that are safe to repeat and returns the database changes, which are applied exactly once.
 */
public interface TaskHandler {
    Runnable NOTHING = () -> { };

    JobType type();

    Runnable run(JobRef job) throws Exception;

    /** Called once, in a transaction, when the job has finally failed. */
    default void failed(JobRef job, String code, String message) { }
}
