-- The stored readings of the models (docs/drafts/20261205-0030-embedding-models/v1-models-measurements-design.md,
-- section 3; the dashboard's Models view): what each serving process read each minute of its calls of the embedding and
-- the annotation model and of the index (ch_model_minutes, a row for each minute, writer and series), what the minutes
-- of a settled hour come to (ch_model_hours), and the last reading of the index under each adoption of a manifest
-- (ch_model_adoptions, a row for each adoption of ch_embedding_manifests that a process wrote a reading under). The three
-- tables are the shared store's (ponygirls.retrieval.postgres.PostgresModelReadings.definition; a test holds these
-- statements equal to it but for IF NOT EXISTS) under Chronicle's names; the server reads and writes them through that
-- store alone (chronicle.ModelMeasurements), under the ledger's namespace. No row holds an owner, a session, a text, an
-- address or a credential. The store deletes minutes after 2 days and hours after 30; a row of ch_model_adoptions is kept.
-- Run by every start; idempotent; DDL only. No table has a foreign key and no relation of the archive is read or
-- locked: a first application waits for nothing beyond the start lock, and a later start finds the tables and asks
-- for no lock.
-- No rollback script: an earlier release neither reads nor writes the three tables and runs beside them, and no start
-- refuses a migration number that it does not know.
CREATE TABLE IF NOT EXISTS ch_model_minutes(namespace text NOT NULL,minute bigint NOT NULL,writer text NOT NULL,series text NOT NULL,value bigint NOT NULL,total bigint NOT NULL,buckets bigint[] NOT NULL,PRIMARY KEY(namespace,minute,writer,series));
CREATE TABLE IF NOT EXISTS ch_model_hours(namespace text NOT NULL,hour bigint NOT NULL,series text NOT NULL,value bigint NOT NULL,greatest bigint NOT NULL,minutes integer NOT NULL,total bigint NOT NULL,buckets bigint[] NOT NULL,PRIMARY KEY(namespace,hour,series));
CREATE TABLE IF NOT EXISTS ch_model_adoptions(namespace text NOT NULL,id text NOT NULL,adopted_at timestamptz NOT NULL,minute bigint NOT NULL,sources bigint NOT NULL,embedded bigint NOT NULL,pending bigint NOT NULL,failed bigint NOT NULL,PRIMARY KEY(namespace,id,adopted_at));
INSERT INTO ch_schema_migrations VALUES(41) ON CONFLICT DO NOTHING;
