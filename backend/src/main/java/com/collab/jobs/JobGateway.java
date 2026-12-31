package com.collab.jobs;

import java.time.Instant;

/** Where jobs are executed: QueueForge, or this application itself during development. */
public interface JobGateway {
    /** Safe to repeat for the same job. Returns the ID under which the executor knows it. */
    String submit(JobRef job);

    /** The state of a submitted job as its executor sees it. */
    State state(JobRef job);

    record State(String status, int attempt, Instant nextRetryAt, String errorCode, String errorMessage) {
        public boolean finished() {
            return switch (status) {
                case "SUCCEEDED", "FAILED", "DEAD_LETTERED", "CANCELLED" -> true;
                default -> false;
            };
        }
    }

    /** How many jobs may be asked for at the same time. */
    default int parallelism() { return 16; }
}
