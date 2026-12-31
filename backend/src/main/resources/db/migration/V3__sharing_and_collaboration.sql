CREATE TABLE file_permissions (
    id               UUID PRIMARY KEY,
    file_id          UUID NOT NULL REFERENCES file_entries ON DELETE CASCADE,
    user_id          UUID NOT NULL REFERENCES users,
    permission_level VARCHAR(16) NOT NULL CHECK (permission_level IN ('VIEWER', 'COMMENTER', 'EDITOR')),
    granted_by       UUID NOT NULL REFERENCES users,
    created_at       TIMESTAMPTZ NOT NULL,
    UNIQUE (file_id, user_id)
);
CREATE INDEX file_permissions_user ON file_permissions (user_id);

CREATE TABLE share_links (
    id               UUID PRIMARY KEY,
    file_id          UUID NOT NULL REFERENCES file_entries ON DELETE CASCADE,
    token_hash       VARCHAR(64) NOT NULL UNIQUE,
    permission_level VARCHAR(16) NOT NULL CHECK (permission_level = 'VIEWER'),
    password_hash    VARCHAR(100),
    created_by       UUID NOT NULL REFERENCES users,
    created_at       TIMESTAMPTZ NOT NULL,
    expires_at       TIMESTAMPTZ NOT NULL,
    revoked_at       TIMESTAMPTZ
);
CREATE INDEX share_links_file ON share_links (file_id);

CREATE TABLE file_comments (
    id                UUID PRIMARY KEY,
    file_id           UUID NOT NULL REFERENCES file_entries ON DELETE CASCADE,
    user_id           UUID NOT NULL REFERENCES users,
    parent_comment_id UUID,
    content           VARCHAR(4000) NOT NULL,
    created_at        TIMESTAMPTZ NOT NULL,
    edited_at         TIMESTAMPTZ,
    deleted_at        TIMESTAMPTZ,
    UNIQUE (id, file_id),
    FOREIGN KEY (parent_comment_id, file_id) REFERENCES file_comments (id, file_id) ON DELETE CASCADE
);
CREATE INDEX file_comments_file ON file_comments (file_id, created_at);

CREATE TABLE file_activity (
    id           BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    workspace_id UUID NOT NULL,
    file_id      UUID NOT NULL,
    file_name    VARCHAR(255) NOT NULL,
    actor_id     UUID,
    action       VARCHAR(32) NOT NULL,
    created_at   TIMESTAMPTZ NOT NULL
);
CREATE INDEX file_activity_workspace ON file_activity (workspace_id, id DESC);
CREATE INDEX file_activity_file ON file_activity (file_id, id DESC);
CREATE INDEX file_activity_actor ON file_activity (actor_id, id DESC);

CREATE TABLE notifications (
    id         UUID PRIMARY KEY,
    user_id    UUID NOT NULL REFERENCES users ON DELETE CASCADE,
    type       VARCHAR(32) NOT NULL,
    payload    JSONB NOT NULL,
    dedup_key  VARCHAR(200),
    created_at TIMESTAMPTZ NOT NULL,
    read_at    TIMESTAMPTZ,
    UNIQUE (user_id, dedup_key)
);
CREATE INDEX notifications_user ON notifications (user_id, created_at DESC);
