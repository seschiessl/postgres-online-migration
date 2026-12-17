-- The database of the mailbox service: users, their mailbox, folders, labels and messages.
--
-- It is the data that the thesis migrates between two PostgreSQL servers, so it is built to contain what a
-- real application has and what makes a migration hard (the "Schema-Kompatibilitaet" of the research diary):
--
--   * identity columns on every table (sequences: logical replication does not carry them, K5)
--   * a foreign key graph with cascades, including a table that references itself (folder, message): K4
--   * the extensions citext and pg_trgm (they have to be allowed on the managed server: azure.extensions)
--   * an enum type, jsonb, bytea (TOAST) and large text
--   * a table with a composite primary key (message_label)
--   * counters that are updated on every write (mailbox): a lot of UPDATEs, hot rows of busy users
--
-- Not included on purpose: large objects, generated columns, partitioning, triggers, tables without a primary
-- key. Each of them is a known restriction of logical replication; they can be added when the thesis wants one.

CREATE EXTENSION IF NOT EXISTS citext;
CREATE EXTENSION IF NOT EXISTS pg_trgm;

CREATE TYPE recipient_kind AS ENUM ('to', 'cc', 'bcc');

CREATE TABLE app_user (
    id           bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    username     citext      NOT NULL UNIQUE,
    display_name text        NOT NULL,
    created_at   timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE mailbox (
    user_id       bigint PRIMARY KEY REFERENCES app_user (id) ON DELETE CASCADE,
    address       citext NOT NULL UNIQUE,
    quota_bytes   bigint NOT NULL DEFAULT 1073741824,
    used_bytes    bigint NOT NULL DEFAULT 0,
    message_count bigint NOT NULL DEFAULT 0,
    unread_count  bigint NOT NULL DEFAULT 0
);

CREATE TABLE folder (
    id        bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    user_id   bigint  NOT NULL REFERENCES mailbox (user_id) ON DELETE CASCADE,
    parent_id bigint  REFERENCES folder (id) ON DELETE CASCADE,
    name      text    NOT NULL,
    system    boolean NOT NULL DEFAULT false,
    CONSTRAINT folder_name_unique UNIQUE NULLS NOT DISTINCT (user_id, parent_id, name)
);

CREATE TABLE label (
    id      bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    user_id bigint NOT NULL REFERENCES mailbox (user_id) ON DELETE CASCADE,
    name    text   NOT NULL,
    color   text,
    CONSTRAINT label_name_unique UNIQUE (user_id, name)
);

CREATE TABLE message (
    id              bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    user_id         bigint      NOT NULL REFERENCES mailbox (user_id) ON DELETE CASCADE,
    folder_id       bigint      NOT NULL REFERENCES folder (id) ON DELETE CASCADE,
    in_reply_to     bigint      REFERENCES message (id) ON DELETE SET NULL,
    sender          citext      NOT NULL,
    subject         text        NOT NULL,
    snippet         text,
    body            text,
    headers         jsonb       NOT NULL DEFAULT '{}'::jsonb,
    received_at     timestamptz NOT NULL DEFAULT now(),
    is_read         boolean     NOT NULL DEFAULT false,
    is_starred      boolean     NOT NULL DEFAULT false,
    has_attachments boolean     NOT NULL DEFAULT false,
    size_bytes      bigint      NOT NULL DEFAULT 0,
    client_ref      text,
    CONSTRAINT message_client_ref_unique UNIQUE (user_id, client_ref)
);

CREATE INDEX message_user_received_idx ON message (user_id, received_at DESC, id DESC);
CREATE INDEX message_folder_received_idx ON message (folder_id, received_at DESC, id DESC);
CREATE INDEX message_reply_idx ON message (in_reply_to) WHERE in_reply_to IS NOT NULL;
CREATE INDEX message_subject_trgm_idx ON message USING gin (subject gin_trgm_ops);

CREATE TABLE message_recipient (
    id           bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    message_id   bigint         NOT NULL REFERENCES message (id) ON DELETE CASCADE,
    address      citext         NOT NULL,
    display_name text,
    kind         recipient_kind NOT NULL
);

CREATE INDEX message_recipient_message_idx ON message_recipient (message_id);

CREATE TABLE message_label (
    message_id bigint NOT NULL REFERENCES message (id) ON DELETE CASCADE,
    label_id   bigint NOT NULL REFERENCES label (id) ON DELETE CASCADE,
    PRIMARY KEY (message_id, label_id)
);

CREATE INDEX message_label_label_idx ON message_label (label_id);

CREATE TABLE attachment (
    id           bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    message_id   bigint NOT NULL REFERENCES message (id) ON DELETE CASCADE,
    filename     text   NOT NULL,
    content_type text   NOT NULL,
    size_bytes   bigint NOT NULL,
    content      bytea  NOT NULL
);

CREATE INDEX attachment_message_idx ON attachment (message_id);
