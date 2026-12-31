CREATE TABLE calls (
    id               UUID PRIMARY KEY,
    caller_id        UUID NOT NULL REFERENCES users,
    receiver_id      UUID NOT NULL REFERENCES users,
    status           VARCHAR(16) NOT NULL CHECK (status IN ('INITIATED', 'RINGING', 'CONNECTING', 'CONNECTED', 'RECONNECTING', 'REJECTED', 'MISSED', 'CANCELLED', 'ENDED', 'FAILED')),
    started_at       TIMESTAMPTZ NOT NULL,
    answered_at      TIMESTAMPTZ,
    connected_at     TIMESTAMPTZ,
    ended_at         TIMESTAMPTZ,
    end_reason       VARCHAR(32),
    state_changed_at TIMESTAMPTZ NOT NULL,
    CHECK (caller_id <> receiver_id)
);
CREATE INDEX calls_caller ON calls (caller_id, started_at DESC);
CREATE INDEX calls_receiver ON calls (receiver_id, started_at DESC);
CREATE INDEX calls_active ON calls (state_changed_at) WHERE status IN ('INITIATED', 'RINGING', 'CONNECTING', 'CONNECTED', 'RECONNECTING');

CREATE TABLE call_events (
    id         BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    call_id    UUID NOT NULL REFERENCES calls,
    event_type VARCHAR(16) NOT NULL,
    actor_id   UUID,
    created_at TIMESTAMPTZ NOT NULL
);
CREATE INDEX call_events_call ON call_events (call_id, id);

-- Busy state: the primary key allows each user at most one live call, across all instances.
CREATE TABLE active_call_participants (
    user_id UUID PRIMARY KEY REFERENCES users,
    call_id UUID NOT NULL REFERENCES calls
);
CREATE INDEX active_call_participants_call ON active_call_participants (call_id);
