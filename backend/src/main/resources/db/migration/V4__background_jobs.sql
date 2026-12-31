CREATE TABLE background_job_refs (
    id                UUID PRIMARY KEY,
    idempotency_key   VARCHAR(150) NOT NULL UNIQUE,
    queueforge_job_id VARCHAR(64),
    job_type          VARCHAR(48) NOT NULL,
    resource_id       UUID,
    version_id        UUID,
    workspace_id      UUID,
    parameters        JSONB NOT NULL DEFAULT '{}',
    status            VARCHAR(24) NOT NULL CHECK (status IN ('PENDING', 'SUBMITTED', 'RUNNING', 'RETRY_WAIT', 'SUCCEEDED', 'FAILED', 'DEAD_LETTERED', 'CANCELLED')),
    attempt           INT NOT NULL DEFAULT 0,
    max_attempts      INT NOT NULL,
    next_retry_at     TIMESTAMPTZ,
    error_code        VARCHAR(48),
    error_message     VARCHAR(300),
    -- Set in the same transaction as the task's effects, so a repeated delivery changes nothing.
    applied_at        TIMESTAMPTZ,
    correlation_id    VARCHAR(64) NOT NULL,
    poll_after        TIMESTAMPTZ,
    created_at        TIMESTAMPTZ NOT NULL,
    completed_at      TIMESTAMPTZ
);
CREATE INDEX background_job_refs_open ON background_job_refs (poll_after) WHERE status IN ('SUBMITTED', 'RUNNING', 'RETRY_WAIT');
CREATE INDEX background_job_refs_resource ON background_job_refs (resource_id, created_at DESC);
CREATE INDEX background_job_refs_workspace ON background_job_refs (workspace_id, created_at DESC);

CREATE TABLE outbox_events (
    id           UUID PRIMARY KEY,
    event_type   VARCHAR(48) NOT NULL,
    aggregate_id UUID NOT NULL,
    payload      JSONB NOT NULL,
    status       VARCHAR(16) NOT NULL CHECK (status IN ('PENDING', 'PUBLISHED', 'FAILED')),
    attempts     INT NOT NULL DEFAULT 0,
    available_at TIMESTAMPTZ NOT NULL,
    last_error   VARCHAR(300),
    created_at   TIMESTAMPTZ NOT NULL,
    published_at TIMESTAMPTZ
);
CREATE INDEX outbox_events_pending ON outbox_events (available_at) WHERE status = 'PENDING';

CREATE TABLE processed_events (
    consumer     VARCHAR(48) NOT NULL,
    event_id     VARCHAR(150) NOT NULL,
    processed_at TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (consumer, event_id)
);
