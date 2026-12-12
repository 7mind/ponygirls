-- Only explicitly external revisions and attempts carry a binding. Native layout constraints, rows, and writers
-- are unchanged. External legacy snapshots keep the transcript, not the files; external SHA state keeps no tail.
ALTER TABLE ch_revisions ADD COLUMN IF NOT EXISTS files_binding bytea,
  ADD COLUMN IF NOT EXISTS files_count integer;
ALTER TABLE ch_uploads ADD COLUMN IF NOT EXISTS files_binding bytea;
DO $$ BEGIN
  IF NOT EXISTS(SELECT 1 FROM pg_constraint WHERE conrelid='ch_revisions'::regclass AND conname='ch_revisions_files') THEN
    ALTER TABLE ch_revisions ADD CONSTRAINT ch_revisions_files CHECK(
      CASE WHEN files_binding IS NULL THEN files_count IS NULL
      ELSE octet_length(files_binding)=52 AND files_count IS NOT NULL AND files_count>0 AND
        ((epoch IS NULL AND NOT (snapshot ? 'files')) OR
         (epoch IS NOT NULL AND files_count=1 AND octet_length(raw_state)=40)) END) NOT VALID;
  END IF;
  IF NOT EXISTS(SELECT 1 FROM pg_constraint WHERE conrelid='ch_uploads'::regclass AND conname='ch_uploads_files') THEN
    ALTER TABLE ch_uploads ADD CONSTRAINT ch_uploads_files CHECK(
      CASE WHEN files_binding IS NULL THEN true
      ELSE octet_length(files_binding)=52 AND octet_length(raw_state)=40 END) NOT VALID;
  END IF;
END $$;
ALTER TABLE ch_revisions VALIDATE CONSTRAINT ch_revisions_files;
ALTER TABLE ch_uploads VALIDATE CONSTRAINT ch_uploads_files;
-- Keep the existing immutable revision trigger. A separate trigger protects the added columns; an attempt's
-- placement is immutable too, while the existing attempt columns remain writable by their current writers.
CREATE OR REPLACE FUNCTION ch_immutable_files() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF NEW.files_binding IS DISTINCT FROM OLD.files_binding THEN
    RAISE EXCEPTION 'immutable byte placement' USING ERRCODE='23514';
  END IF;
  IF TG_TABLE_NAME='ch_revisions' THEN
    IF NEW.files_count IS DISTINCT FROM OLD.files_count THEN
      RAISE EXCEPTION 'immutable file count' USING ERRCODE='23514';
    END IF;
  END IF;
  RETURN NEW;
END;
$$;
CREATE OR REPLACE TRIGGER ch_immutable_files BEFORE UPDATE OF files_binding,files_count ON ch_revisions
  FOR EACH ROW EXECUTE FUNCTION ch_immutable_files();
CREATE OR REPLACE TRIGGER ch_immutable_files BEFORE UPDATE OF files_binding ON ch_uploads
  FOR EACH ROW EXECUTE FUNCTION ch_immutable_files();

-- Inventory is deliberately independent of archive sources (an open attempt can reserve a new source), epochs,
-- attempts and revisions. The source row is the placement's writer lock and carries the bound root and purge fence.
CREATE TABLE IF NOT EXISTS ch_file_sources(
  source uuid PRIMARY KEY,
  binding bytea NOT NULL CHECK(octet_length(binding)=52),
  retired boolean NOT NULL DEFAULT false);
CREATE TABLE IF NOT EXISTS ch_file_epochs(
  source uuid NOT NULL REFERENCES ch_file_sources(source),
  epoch uuid NOT NULL,
  file_index integer NOT NULL CHECK(file_index>=0),
  frontier bigint NOT NULL DEFAULT 0 CHECK(frontier>=0),
  published boolean NOT NULL DEFAULT false,
  PRIMARY KEY(source,epoch,file_index),
  CHECK(published OR frontier=0));
CREATE TABLE IF NOT EXISTS ch_file_generations(
  source uuid NOT NULL REFERENCES ch_file_sources(source),
  scope text NOT NULL CHECK(scope IN ('Writer','Attempt','Epoch')),
  owner_id uuid NOT NULL,
  file_index integer NOT NULL CHECK(file_index>=0),
  generation uuid NOT NULL,
  shard integer NOT NULL CHECK(shard BETWEEN 0 AND 255),
  PRIMARY KEY(source,scope,owner_id,file_index,generation));
CREATE TABLE IF NOT EXISTS ch_file_tails(
  tail uuid PRIMARY KEY,
  source uuid NOT NULL,
  epoch uuid NOT NULL,
  file_index integer NOT NULL,
  scope text NOT NULL,
  owner_id uuid NOT NULL,
  generation uuid NOT NULL,
  base bigint NOT NULL CHECK(base>=0),
  frontier bigint NOT NULL CHECK(frontier>=base),
  clean bigint NOT NULL CHECK(clean>=base AND clean<=frontier),
  state text NOT NULL CHECK(state IN ('private','published','retired')),
  FOREIGN KEY(source,epoch,file_index) REFERENCES ch_file_epochs(source,epoch,file_index),
  FOREIGN KEY(source,scope,owner_id,file_index,generation) REFERENCES ch_file_generations(source,scope,owner_id,file_index,generation));
CREATE UNIQUE INDEX IF NOT EXISTS ch_file_tails_slot ON ch_file_tails(source,scope,owner_id,file_index) WHERE state='private';
CREATE INDEX IF NOT EXISTS ch_file_tails_source ON ch_file_tails(source,tail);
CREATE INDEX IF NOT EXISTS ch_file_tails_ended ON ch_file_tails(source,scope,owner_id,file_index,tail)
  WHERE state='retired' AND clean<frontier;
-- Publishing a nonempty tail adds one segment pointer and advances the epoch frontier, independent of part count.
CREATE TABLE IF NOT EXISTS ch_file_segments(
  source uuid NOT NULL,
  epoch uuid NOT NULL,
  file_index integer NOT NULL,
  start_offset bigint NOT NULL CHECK(start_offset>=0),
  end_offset bigint NOT NULL CHECK(end_offset>start_offset),
  tail uuid NOT NULL UNIQUE REFERENCES ch_file_tails(tail),
  PRIMARY KEY(source,epoch,file_index,start_offset),
  FOREIGN KEY(source,epoch,file_index) REFERENCES ch_file_epochs(source,epoch,file_index));
-- Immutable object IDs are globally unique in the archive. Named -> claimed -> erased; erased rows retain the
-- permanent naming fence and the ticket identity. The sole seek/inventory order within a tail is start_offset.
CREATE TABLE IF NOT EXISTS ch_file_objects(
  object_id bytea PRIMARY KEY CHECK(octet_length(object_id)=16),
  tail uuid NOT NULL REFERENCES ch_file_tails(tail),
  generation uuid NOT NULL,
  start_offset bigint NOT NULL CHECK(start_offset>=0),
  length bigint NOT NULL CHECK(length BETWEEN 1 AND 536870912 AND length<=9223372036854775807-start_offset),
  sha256 bytea NOT NULL CHECK(octet_length(sha256)=32),
  proof bytea NOT NULL,
  seal bytea NOT NULL CHECK(octet_length(seal)=32),
  ticket uuid,
  erased boolean NOT NULL DEFAULT false,
  UNIQUE(tail,start_offset),
  CHECK(NOT erased OR ticket IS NOT NULL),
  CHECK(octet_length(proof)=CASE WHEN erased THEN 0 ELSE ((length-1)/1048576+1)*32 END));
-- A manifest is a revision's immutable ordered list, including empty files. Purge cascades only this list,
-- not any of the placement inventory above it. Path and whole-file digest are display/validation metadata.
CREATE TABLE IF NOT EXISTS ch_file_manifest(
  revision_binding uuid NOT NULL REFERENCES ch_revisions(binding_id) ON DELETE CASCADE,
  source uuid NOT NULL,
  epoch uuid NOT NULL,
  file_index integer NOT NULL,
  committed_end bigint NOT NULL CHECK(committed_end>=0),
  path text NOT NULL,
  sha256 bytea NOT NULL CHECK(octet_length(sha256)=32),
  PRIMARY KEY(revision_binding,file_index),
  FOREIGN KEY(source,epoch,file_index) REFERENCES ch_file_epochs(source,epoch,file_index));

-- The earlier offline downgrade scripts cannot reconstruct external content. The inventory's foreign keys
-- of named extents lead back to ch_file_sources. An independently committed object reservation can have no
-- source, so count any object row too. Also refuse a tagged archive row before any tail was reserved. The
-- upload relation and revision columns may already be absent after a native down.
CREATE OR REPLACE FUNCTION ch_has_external_file_placement() RETURNS boolean LANGUAGE plpgsql AS $$
DECLARE
  external_placement boolean;
BEGIN
  external_placement := EXISTS(SELECT 1 FROM ch_file_sources) OR EXISTS(SELECT 1 FROM ch_file_objects);
  IF NOT external_placement AND EXISTS(SELECT 1 FROM pg_attribute
    WHERE attrelid=to_regclass('ch_revisions') AND attname='files_binding' AND NOT attisdropped) THEN
    SELECT EXISTS(SELECT 1 FROM ch_revisions WHERE files_binding IS NOT NULL) INTO external_placement;
  END IF;
  IF NOT external_placement AND EXISTS(SELECT 1 FROM pg_attribute
    WHERE attrelid=to_regclass('ch_uploads') AND attname='files_binding' AND NOT attisdropped) THEN
    SELECT EXISTS(SELECT 1 FROM ch_uploads WHERE files_binding IS NOT NULL) INTO external_placement;
  END IF;
  RETURN external_placement;
END;
$$;
