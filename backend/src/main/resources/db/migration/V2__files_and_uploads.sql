CREATE TABLE storage_objects (
    id             UUID PRIMARY KEY,
    object_key     VARCHAR(200) NOT NULL UNIQUE,
    size_bytes     BIGINT NOT NULL CHECK (size_bytes >= 0),
    content_type   VARCHAR(127) NOT NULL,
    -- SHA-256 over the ordered part checksums, fixed when the upload completes.
    parts_checksum VARCHAR(64) NOT NULL,
    -- SHA-256 of all bytes, computed from the stored object by the integrity check.
    checksum       VARCHAR(64),
    status         VARCHAR(16) NOT NULL CHECK (status IN ('QUARANTINED', 'AVAILABLE', 'REJECTED', 'DELETING')),
    created_at     TIMESTAMPTZ NOT NULL
);
CREATE INDEX storage_objects_deleting ON storage_objects (created_at) WHERE status = 'DELETING';

CREATE TABLE file_entries (
    id                 UUID PRIMARY KEY,
    workspace_id       UUID NOT NULL REFERENCES workspaces,
    parent_id          UUID,
    name               VARCHAR(255) NOT NULL,
    type               VARCHAR(8) NOT NULL CHECK (type IN ('FOLDER', 'FILE')),
    owner_id           UUID NOT NULL REFERENCES users,
    content_type       VARCHAR(127),
    size_bytes         BIGINT NOT NULL DEFAULT 0 CHECK (size_bytes >= 0),
    current_version_id UUID,
    created_at         TIMESTAMPTZ NOT NULL,
    modified_at        TIMESTAMPTZ NOT NULL,
    deleted_at         TIMESTAMPTZ,
    -- The entry the user deleted; the whole subtree carries the same value.
    trash_root_id      UUID,
    row_version        BIGINT NOT NULL DEFAULT 0,
    UNIQUE (id, workspace_id),
    -- The composite key makes a parent in another workspace impossible.
    FOREIGN KEY (parent_id, workspace_id) REFERENCES file_entries (id, workspace_id),
    CHECK (parent_id IS DISTINCT FROM id),
    CHECK (parent_id IS NOT NULL OR type = 'FOLDER'),
    CHECK ((deleted_at IS NULL) = (trash_root_id IS NULL))
);
CREATE UNIQUE INDEX file_entries_one_root ON file_entries (workspace_id) WHERE parent_id IS NULL;
CREATE UNIQUE INDEX file_entries_unique_name ON file_entries (parent_id, lower(name)) WHERE deleted_at IS NULL AND parent_id IS NOT NULL;
CREATE INDEX file_entries_parent ON file_entries (parent_id);
CREATE INDEX file_entries_modified ON file_entries (workspace_id, modified_at DESC) WHERE deleted_at IS NULL;
CREATE INDEX file_entries_trash ON file_entries (workspace_id, deleted_at) WHERE deleted_at IS NOT NULL;

CREATE TABLE file_versions (
    id             UUID PRIMARY KEY,
    file_id        UUID NOT NULL REFERENCES file_entries,
    version_number INT  NOT NULL CHECK (version_number > 0),
    object_id      UUID NOT NULL REFERENCES storage_objects,
    size_bytes     BIGINT NOT NULL CHECK (size_bytes >= 0),
    -- Bytes counted against the workspace quota; zero once a version is rejected.
    charged_bytes  BIGINT NOT NULL CHECK (charged_bytes >= 0),
    restored_from  INT,
    created_by     UUID NOT NULL REFERENCES users,
    created_at     TIMESTAMPTZ NOT NULL,
    UNIQUE (file_id, version_number),
    UNIQUE (id, file_id)
);
CREATE INDEX file_versions_object ON file_versions (object_id);
-- The current version must belong to the same file.
ALTER TABLE file_entries ADD CONSTRAINT file_entries_current_version
    FOREIGN KEY (current_version_id, id) REFERENCES file_versions (id, file_id) DEFERRABLE INITIALLY DEFERRED;

CREATE TABLE upload_sessions (
    id               UUID PRIMARY KEY,
    workspace_id     UUID NOT NULL REFERENCES workspaces,
    user_id          UUID NOT NULL REFERENCES users,
    target_file_id   UUID,
    target_parent_id UUID,
    file_name        VARCHAR(255) NOT NULL,
    content_type     VARCHAR(127) NOT NULL,
    expected_size    BIGINT NOT NULL CHECK (expected_size >= 0),
    part_size        INT NOT NULL,
    part_count       INT NOT NULL,
    status           VARCHAR(16) NOT NULL CHECK (status IN ('INITIATED', 'UPLOADING', 'FINALIZING', 'COMPLETED', 'CANCELLED', 'EXPIRED', 'FAILED')),
    object_key       VARCHAR(200) NOT NULL UNIQUE,
    provider_upload_id VARCHAR(500),
    idempotency_key  VARCHAR(100) NOT NULL,
    fingerprint      VARCHAR(64) NOT NULL,
    finalize_lease_until TIMESTAMPTZ,
    result_file_id   UUID,
    result_version_id UUID,
    failure_code     VARCHAR(40),
    created_at       TIMESTAMPTZ NOT NULL,
    updated_at       TIMESTAMPTZ NOT NULL,
    expires_at       TIMESTAMPTZ NOT NULL,
    UNIQUE (user_id, idempotency_key),
    CHECK (target_file_id IS NOT NULL OR target_parent_id IS NOT NULL)
);
CREATE INDEX upload_sessions_open ON upload_sessions (expires_at) WHERE status IN ('INITIATED', 'UPLOADING', 'FINALIZING');
CREATE INDEX upload_sessions_user ON upload_sessions (user_id, created_at DESC);

CREATE TABLE upload_parts (
    session_id      UUID NOT NULL REFERENCES upload_sessions ON DELETE CASCADE,
    part_number     INT NOT NULL CHECK (part_number > 0),
    size_bytes      BIGINT NOT NULL CHECK (size_bytes >= 0),
    checksum        VARCHAR(64) NOT NULL,
    storage_part_id VARCHAR(200) NOT NULL,
    created_at      TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (session_id, part_number)
);

CREATE TABLE file_favourites (
    user_id    UUID NOT NULL REFERENCES users ON DELETE CASCADE,
    file_id    UUID NOT NULL REFERENCES file_entries ON DELETE CASCADE,
    created_at TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (user_id, file_id)
);

CREATE TABLE file_previews (
    id            UUID PRIMARY KEY,
    version_id    UUID NOT NULL REFERENCES file_versions ON DELETE CASCADE,
    preview_type  VARCHAR(16) NOT NULL CHECK (preview_type IN ('THUMBNAIL', 'PREVIEW')),
    status        VARCHAR(16) NOT NULL CHECK (status IN ('PENDING', 'READY', 'UNSUPPORTED', 'FAILED')),
    object_key    VARCHAR(200),
    content_type  VARCHAR(127),
    error_code    VARCHAR(48),
    error_message VARCHAR(300),
    updated_at    TIMESTAMPTZ NOT NULL,
    UNIQUE (version_id, preview_type)
);

-- Text of the current version. "simple" keeps words of every language searchable.
CREATE TABLE file_search_index (
    file_id    UUID PRIMARY KEY REFERENCES file_entries ON DELETE CASCADE,
    version_id UUID NOT NULL,
    content    TEXT NOT NULL,
    search_vector TSVECTOR GENERATED ALWAYS AS (to_tsvector('simple', content)) STORED
);
CREATE INDEX file_search_index_vector ON file_search_index USING GIN (search_vector);
