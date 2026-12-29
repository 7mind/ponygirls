-- Per-generation annotator provenance: records the actual serving annotator
-- model, revision, and policy that produced each generation, decoupled from
-- the corpus index profile compatibility key in ch_index_profiles.
ALTER TABLE ch_generations
  ADD COLUMN IF NOT EXISTS annotator_model text,
  ADD COLUMN IF NOT EXISTS annotator_revision text,
  ADD COLUMN IF NOT EXISTS annotator_policy text;
