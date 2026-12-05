-- An index over the embedding parts of ch_index_checkpoints (docs/drafts/20261205-0100-chronicle-vector-retention-spec.md,
-- E1.R9). An embedding part is kept only while its run can present a claim (IndexCheckpoints, "What is kept"); the
-- removal of the parts of ended runs (IndexCheckpoints.removeEnded) selects them in this index's order. Where the
-- planner reads them by it (embedding parts are few among the checkpoints), a removal that finds nothing reads the
-- entries of the embedding parts and never the decisions beside them; it may read the heap in sequence instead, on a
-- small table and where embedding parts are most of the rows. No plan reads an accepted value. The build reads the
-- table's main heap, not the accepted values (those are out of line), under the table's SHARE lock. A start reaches
-- this only when the index exists or the heap was small when the start began (Database.startupEmbeddingPartIndexBytes);
-- a larger archive gets the index from the operator's concurrent build first (docs/operations.md, "Embedding parts of
-- ended runs").
-- Runs at every start; idempotent; DDL only. No rollback script: the previous release runs with the index.
CREATE INDEX IF NOT EXISTS ch_index_checkpoints_embedding ON ch_index_checkpoints(job_id,run_id,window_ordinal,part) WHERE stage='Embedding';
INSERT INTO ch_schema_migrations VALUES(38) ON CONFLICT DO NOTHING;
