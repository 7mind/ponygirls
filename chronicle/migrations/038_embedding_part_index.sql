-- An index over the embedding parts of ch_index_checkpoints (docs/drafts/20261205-0100-chronicle-vector-retention-spec.md,
-- E1.R9). An embedding part is kept only while its run can present a claim (IndexCheckpoints, "What is kept"); the
-- removal of the parts of ended runs (IndexCheckpoints.removeEnded) selects them in this index's order. The index is
-- there for that selection: where the planner uses it for the selection's scan, the scan visits entries of embedding
-- parts only. Which rows of the table's main heap a removal reads is the planner's choice for each of its scans (the
-- selection, the joins of the references, the deletion's own scan of the table), and the heap's size bounds each:
-- nothing is promised of the other scans, which can meet decisions while the selection uses the index, nor of a table
-- on which the planner prefers the heap. A removal that removes nothing reads no accepted value, whatever its plan.
-- The build reads the table's main heap, not the accepted values (those are out of line), under the table's SHARE
-- lock. A start reaches this only when the index exists or the heap is small immediately before it
-- (Database.startupEmbeddingPartIndexBytes); a larger archive gets the index from the operator's concurrent build
-- first (docs/operations.md, "Embedding parts of ended runs").
-- Runs at every start; idempotent; DDL only. No rollback script: the previous release runs with the index.
CREATE INDEX IF NOT EXISTS ch_index_checkpoints_embedding ON ch_index_checkpoints(job_id,run_id,window_ordinal,part) WHERE stage='Embedding';
INSERT INTO ch_schema_migrations VALUES(38) ON CONFLICT DO NOTHING;
