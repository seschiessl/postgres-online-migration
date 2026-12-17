-- A copy of src/main/resources/migration-schema.sql of service-migration-consumer (that file is the source of truth). The
-- script of iteration 3 runs it on the target as the administrators and drops the schema after the checks.
-- The helper objects of the consumer on the TARGET, schema "migration" (docs/i3-design.md of tool-migration, section 6). The
-- administrators create them in every run, as the owners of the tables, and drop the schema after the checks. The consumer only
-- reads and writes them. Idempotent, so the tests can run it again.

CREATE SCHEMA IF NOT EXISTS migration;

-- The position of the consumer (section 3): the offset of the last END of the transaction topic that it has applied and the next
-- offset of every partition of the table topics, written in the same transaction as the changes.
CREATE TABLE IF NOT EXISTS migration.apply_state (
    run                text        PRIMARY KEY,
    transaction_offset bigint      NOT NULL,
    next_offsets       jsonb       NOT NULL,
    updated_at         timestamptz NOT NULL DEFAULT now()
);

-- The transactions of the source that are applied: Debezium sends a transaction again after a crash, and it is skipped here.
CREATE TABLE IF NOT EXISTS migration.applied_tx (
    run        text        NOT NULL,
    tx_id      bigint      NOT NULL,
    applied_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (run, tx_id)
);

-- The snapshot (section 2): rows applied per table, and the number that Debezium reports for it.
CREATE TABLE IF NOT EXISTS migration.snapshot_state (
    run           text    NOT NULL,
    table_name    text    NOT NULL,
    rows_applied  bigint  NOT NULL DEFAULT 0,
    rows_expected bigint,
    complete      boolean NOT NULL DEFAULT false,
    PRIMARY KEY (run, table_name)
);

-- The rows of migration.marker of the source (start, end, the heartbeat of Debezium and the probe of the script, one per second) as they
-- arrive: written in the transaction that applies the transaction of the source that contains them, arrived_at is the time of the
-- target when that happens. arrived_at - created_at is the replication lag from end to end (two clocks, both kept by Azure). The same
-- table on the target receives the rows of the native logical replication (iteration 1) and of the JDBC sink (iteration 2), so the lag
-- is measured the same way in every iteration (tool-migration, docs/audit-against-thesis.md).
CREATE TABLE IF NOT EXISTS migration.marker (
    id         bigint      PRIMARY KEY,
    name       text        NOT NULL,
    created_at timestamptz NOT NULL,
    arrived_at timestamptz NOT NULL DEFAULT clock_timestamp()
);

-- The rows that the application has written on the target (design, section 4.2: the cutover without a write freeze). A trigger on every
-- table writes (table, key) here for every row that the application writes, the consumer skips the events of these rows: the target
-- wins. The administrators create the triggers in the run of iteration 3b, as the owners of the tables; they do nothing for the
-- session user that is named as the first argument (the consumer itself). SECURITY DEFINER, so the role of the application needs no
-- rights on this schema. The key is a jsonb object {column: value}.
CREATE TABLE IF NOT EXISTS migration.target_writes (
    table_name text  NOT NULL,
    pk         jsonb NOT NULL,
    PRIMARY KEY (table_name, pk)
);

-- CREATE TRIGGER ... AFTER INSERT OR UPDATE OR DELETE ON <table> FOR EACH ROW
--   EXECUTE FUNCTION migration.record_target_write('<session user of the consumer>', '<key column>', ...)
CREATE OR REPLACE FUNCTION migration.record_target_write() RETURNS trigger
    LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog, pg_temp AS $$
DECLARE
    changed jsonb;
    key     jsonb;
BEGIN
    IF session_user = TG_ARGV[0] THEN
        RETURN NULL;
    END IF;
    changed := to_jsonb(CASE WHEN TG_OP = 'DELETE' THEN OLD ELSE NEW END);
    SELECT jsonb_object_agg(k, changed -> k) INTO key FROM unnest(TG_ARGV[1:]) AS k;
    INSERT INTO migration.target_writes (table_name, pk) VALUES (TG_TABLE_SCHEMA || '.' || TG_TABLE_NAME, key) ON CONFLICT DO NOTHING;
    RETURN NULL;
END
$$;
