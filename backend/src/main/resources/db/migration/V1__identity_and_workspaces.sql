CREATE TABLE users (
    id            UUID PRIMARY KEY,
    email         VARCHAR(254) NOT NULL,
    username      VARCHAR(32)  NOT NULL,
    password_hash VARCHAR(100) NOT NULL,
    status        VARCHAR(16)  NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE', 'DISABLED')),
    created_at    TIMESTAMPTZ  NOT NULL,
    -- Values are normalized to lower case by the application; the database refuses anything else.
    CONSTRAINT users_email_normalized CHECK (email = lower(email)),
    CONSTRAINT users_username_normalized CHECK (username = lower(username)),
    CONSTRAINT users_email_key UNIQUE (email),
    CONSTRAINT users_username_key UNIQUE (username)
);
CREATE INDEX users_username_prefix ON users (username varchar_pattern_ops);

CREATE TABLE user_profiles (
    user_id      UUID PRIMARY KEY REFERENCES users ON DELETE CASCADE,
    display_name VARCHAR(80) NOT NULL,
    email_notifications BOOLEAN NOT NULL DEFAULT TRUE
);

-- One row per issued refresh token. Tokens of one login share a session_id.
CREATE TABLE refresh_tokens (
    id          UUID PRIMARY KEY,
    user_id     UUID NOT NULL REFERENCES users ON DELETE CASCADE,
    session_id  UUID NOT NULL,
    token_hash  VARCHAR(64) NOT NULL UNIQUE,
    user_agent  VARCHAR(200),
    created_at  TIMESTAMPTZ NOT NULL,
    expires_at  TIMESTAMPTZ NOT NULL,
    replaced_at TIMESTAMPTZ,
    revoked_at  TIMESTAMPTZ
);
CREATE INDEX refresh_tokens_user ON refresh_tokens (user_id, session_id);

CREATE TABLE password_reset_tokens (
    id         UUID PRIMARY KEY,
    user_id    UUID NOT NULL REFERENCES users ON DELETE CASCADE,
    token_hash VARCHAR(64) NOT NULL UNIQUE,
    expires_at TIMESTAMPTZ NOT NULL,
    used_at    TIMESTAMPTZ
);

CREATE TABLE workspaces (
    id         UUID PRIMARY KEY,
    owner_id   UUID NOT NULL REFERENCES users,
    name       VARCHAR(80) NOT NULL,
    type       VARCHAR(16) NOT NULL CHECK (type IN ('PERSONAL', 'TEAM')),
    created_at TIMESTAMPTZ NOT NULL
);
CREATE UNIQUE INDEX workspaces_one_personal ON workspaces (owner_id) WHERE type = 'PERSONAL';

CREATE TABLE workspace_members (
    workspace_id UUID NOT NULL REFERENCES workspaces ON DELETE CASCADE,
    user_id      UUID NOT NULL REFERENCES users,
    role         VARCHAR(16) NOT NULL CHECK (role IN ('OWNER', 'ADMIN', 'EDITOR', 'COMMENTER', 'VIEWER')),
    joined_at    TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (workspace_id, user_id)
);
CREATE INDEX workspace_members_user ON workspace_members (user_id);
CREATE UNIQUE INDEX workspace_members_one_owner ON workspace_members (workspace_id) WHERE role = 'OWNER';

CREATE TABLE workspace_invitations (
    id            UUID PRIMARY KEY,
    workspace_id  UUID NOT NULL REFERENCES workspaces ON DELETE CASCADE,
    invited_email VARCHAR(254) NOT NULL,
    role          VARCHAR(16) NOT NULL CHECK (role IN ('ADMIN', 'EDITOR', 'COMMENTER', 'VIEWER')),
    invited_by    UUID NOT NULL REFERENCES users,
    status        VARCHAR(16) NOT NULL CHECK (status IN ('PENDING', 'ACCEPTED', 'REJECTED', 'REVOKED')),
    created_at    TIMESTAMPTZ NOT NULL,
    expires_at    TIMESTAMPTZ NOT NULL
);
CREATE UNIQUE INDEX workspace_invitations_pending ON workspace_invitations (workspace_id, invited_email) WHERE status = 'PENDING';
CREATE INDEX workspace_invitations_email ON workspace_invitations (invited_email, status);

CREATE TABLE storage_quotas (
    workspace_id   UUID PRIMARY KEY REFERENCES workspaces ON DELETE CASCADE,
    limit_bytes    BIGINT NOT NULL CHECK (limit_bytes >= 0),
    used_bytes     BIGINT NOT NULL DEFAULT 0 CHECK (used_bytes >= 0),
    reserved_bytes BIGINT NOT NULL DEFAULT 0 CHECK (reserved_bytes >= 0),
    CONSTRAINT storage_quotas_within_limit CHECK (used_bytes + reserved_bytes <= limit_bytes)
);

-- Audit rows keep plain identifiers without foreign keys, so deletes never erase history.
CREATE TABLE audit_logs (
    id            BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    actor_id      UUID,
    action        VARCHAR(48) NOT NULL,
    resource_type VARCHAR(32),
    resource_id   VARCHAR(64),
    detail        VARCHAR(300),
    created_at    TIMESTAMPTZ NOT NULL
);
CREATE INDEX audit_logs_actor ON audit_logs (actor_id, id DESC);
CREATE INDEX audit_logs_resource ON audit_logs (resource_id, id DESC);
