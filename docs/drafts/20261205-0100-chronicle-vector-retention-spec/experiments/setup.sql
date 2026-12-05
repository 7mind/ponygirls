-- Synthetic tables with the keys of the real ones (migrations/001.sql:8,11-13; 002.sql:3-11; 010:6-16; 027:12-29).
CREATE EXTENSION IF NOT EXISTS vector;
CREATE TABLE ch_sources(id uuid PRIMARY KEY, revision integer NOT NULL DEFAULT 0, published uuid, tombstone boolean NOT NULL DEFAULT false);
CREATE TABLE ch_jobs(id uuid PRIMARY KEY, session_id uuid REFERENCES ch_sources(id), revision integer NOT NULL, profile text NOT NULL,
  state text NOT NULL DEFAULT 'Queued', run_id uuid NOT NULL DEFAULT gen_random_uuid(), UNIQUE(session_id,revision,profile));
CREATE TABLE ch_generations(id uuid PRIMARY KEY, session_id uuid REFERENCES ch_sources(id), revision integer NOT NULL, profile text NOT NULL);
CREATE TABLE ch_chunks(id uuid PRIMARY KEY, generation uuid REFERENCES ch_generations(id) ON DELETE CASCADE, value jsonb NOT NULL,
  document tsvector NOT NULL, embedding vector, ordinal integer NOT NULL);
CREATE INDEX ch_chunks_order ON ch_chunks(generation,ordinal);
CREATE UNIQUE INDEX ch_chunks_generation_identity ON ch_chunks(generation,id);
CREATE TABLE ch_search_chunks(id uuid PRIMARY KEY REFERENCES ch_chunks(id) ON DELETE CASCADE,
  generation uuid NOT NULL REFERENCES ch_generations(id) ON DELETE CASCADE, session_id uuid NOT NULL REFERENCES ch_sources(id),
  revision integer NOT NULL, profile text NOT NULL, document tsvector NOT NULL, embedding vector NOT NULL, ordinal integer);
CREATE TABLE ch_index_checkpoints(job_id uuid NOT NULL REFERENCES ch_jobs(id) ON DELETE CASCADE, run_id uuid NOT NULL,
  stage text NOT NULL CHECK(stage IN ('Annotation','Embedding')), window_ordinal integer NOT NULL, part integer NOT NULL,
  input_hash text NOT NULL, output_hash text NOT NULL, value text NOT NULL, content_hash text,
  PRIMARY KEY(job_id,run_id,stage,window_ordinal,part));
CREATE TABLE ch_index_checkpoint_refs(job_id uuid NOT NULL REFERENCES ch_jobs(id) ON DELETE CASCADE, run_id uuid NOT NULL,
  stage text NOT NULL, window_ordinal integer NOT NULL, part integer NOT NULL, input_hash text NOT NULL,
  source_job uuid NOT NULL, source_run uuid NOT NULL, source_stage text NOT NULL CHECK(source_stage=stage),
  source_window integer NOT NULL, source_part integer NOT NULL, output_hash text NOT NULL,
  PRIMARY KEY(job_id,run_id,stage,window_ordinal,part),
  FOREIGN KEY(source_job,source_run,source_stage,source_window,source_part) REFERENCES ch_index_checkpoints(job_id,run_id,stage,window_ordinal,part));
CREATE INDEX ch_index_checkpoint_refs_source ON ch_index_checkpoint_refs(source_job,source_run,source_stage,source_window,source_part);
CREATE INDEX ch_index_checkpoints_embedding ON ch_index_checkpoints(job_id,run_id,window_ordinal,part) WHERE stage='Embedding';
-- The word lists of migration 036: one row a search row, removed with it.
CREATE TABLE ch_search_words(id uuid PRIMARY KEY REFERENCES ch_search_chunks(id) ON DELETE CASCADE, words tsvector NOT NULL);
-- The queues of retirements (migrations/026_staged_generations.sql:11-20; 028_generation_lineage.sql:64-70) and a
-- table that stands for ch_revisions (only a row that the purge's last statement deletes is needed).
CREATE TABLE ch_staged_generations(generation uuid PRIMARY KEY REFERENCES ch_generations(id) ON DELETE CASCADE);
CREATE TABLE ch_generation_retirements(generation uuid PRIMARY KEY REFERENCES ch_generations(id) ON DELETE CASCADE, payload boolean NOT NULL);
CREATE TABLE ch_search_retirements(session_id uuid NOT NULL, origin uuid NOT NULL REFERENCES ch_generations(id) ON DELETE CASCADE,
  piece_lo integer NOT NULL, piece_hi integer NOT NULL, CHECK(piece_lo<piece_hi), PRIMARY KEY(origin,piece_lo));
CREATE TABLE ch_revisions(session_id uuid NOT NULL, revision integer NOT NULL, PRIMARY KEY(session_id,revision));
