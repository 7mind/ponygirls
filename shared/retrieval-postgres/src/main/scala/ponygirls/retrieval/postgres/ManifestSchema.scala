package ponygirls.retrieval.postgres

private[postgres] object ManifestSchema {
  val ddl = """
CREATE TABLE pony_retrieval_mf_lives (
  namespace text NOT NULL, source_id text NOT NULL, epoch bigint NOT NULL, live boolean NOT NULL,
  PRIMARY KEY(namespace,source_id), FOREIGN KEY(namespace) REFERENCES pony_retrieval_lex_rules(namespace)
);
CREATE TABLE pony_retrieval_mf_versions (
  namespace text NOT NULL, source_id text NOT NULL, epoch bigint NOT NULL, version_key text NOT NULL,
  binding bytea NOT NULL, latest text NOT NULL, installed boolean NOT NULL DEFAULT false,
  PRIMARY KEY(namespace,source_id,epoch,version_key)
);
CREATE TABLE pony_retrieval_mf_stages (
  namespace text NOT NULL, token text NOT NULL, source_id text NOT NULL, epoch bigint NOT NULL,
  spec bytea NOT NULL, policy_epoch bigint NOT NULL, description text NOT NULL,
  next int NOT NULL DEFAULT 0, digest text NOT NULL,
  checked int NOT NULL DEFAULT 0, checked_digest text NOT NULL, previous int NOT NULL DEFAULT -1,
  sealed boolean NOT NULL DEFAULT false, retired boolean NOT NULL DEFAULT false,
  PRIMARY KEY(namespace,token)
);
CREATE INDEX pony_retrieval_mf_open_stages ON pony_retrieval_mf_stages(namespace,source_id,epoch,token) WHERE NOT retired;
CREATE TABLE pony_retrieval_mf_parts (
  namespace text NOT NULL, part text NOT NULL, count int NOT NULL CHECK(count>0), digest text NOT NULL,
  PRIMARY KEY(namespace,part)
);
CREATE TABLE pony_retrieval_mf_ranges (
  namespace text NOT NULL, token text NOT NULL, first int NOT NULL, count int NOT NULL CHECK(count>0),
  part text NOT NULL, part_first int NOT NULL, end_digest text NOT NULL,
  PRIMARY KEY(namespace,token,first),
  FOREIGN KEY(namespace,part) REFERENCES pony_retrieval_mf_parts(namespace,part)
);
CREATE INDEX pony_retrieval_mf_origin_pins ON pony_retrieval_mf_ranges(namespace,part);
CREATE TABLE pony_retrieval_mf_pieces (
  namespace text NOT NULL, part text NOT NULL, slot int NOT NULL, chunk_id text NOT NULL,
  body bytea NOT NULL, provenance bytea NOT NULL, embedding vector, offered bytea NOT NULL,
  segments bytea NOT NULL, terms bytea[] NOT NULL, frequencies bigint[] NOT NULL, lex_keys bytea[] NOT NULL,
  plain_starts int[] NOT NULL, plain_places bigint[] NOT NULL, parts_starts int[] NOT NULL, parts_places bigint[] NOT NULL,
  PRIMARY KEY(namespace,part,slot),
  FOREIGN KEY(namespace,part) REFERENCES pony_retrieval_mf_parts(namespace,part) ON DELETE CASCADE
);
CREATE TABLE pony_retrieval_mf_verified (
  namespace text NOT NULL, token text NOT NULL, ordinal int NOT NULL, chunk_id text NOT NULL,
  PRIMARY KEY(namespace,token,ordinal), UNIQUE(namespace,token,chunk_id)
);
CREATE TABLE pony_retrieval_mf_descriptions (
  namespace text NOT NULL, root text NOT NULL, source_id text NOT NULL, epoch bigint NOT NULL, request_key text,
  spec bytea, policy_epoch bigint NOT NULL, pair_count int NOT NULL, next int NOT NULL DEFAULT 0,
  audience text[] NOT NULL, eligible boolean NOT NULL, archived boolean NOT NULL, expires_at numeric,
  assigned text, retired boolean NOT NULL DEFAULT false, drained boolean NOT NULL DEFAULT false,
  PRIMARY KEY(namespace,root), UNIQUE(namespace,source_id,epoch,request_key)
);
CREATE INDEX pony_retrieval_mf_description_subject ON pony_retrieval_mf_descriptions(namespace,source_id,epoch,root);
CREATE TABLE pony_retrieval_mf_pair_pages (
  namespace text NOT NULL, root text NOT NULL, first int NOT NULL, count int NOT NULL CHECK(count>0),
  PRIMARY KEY(namespace,root,first)
);
CREATE TABLE pony_retrieval_mf_pairs (
  namespace text NOT NULL, root text NOT NULL, ordinal int NOT NULL, key text NOT NULL, value bytea NOT NULL,
  PRIMARY KEY(namespace,root,ordinal)
);
CREATE INDEX pony_retrieval_mf_pairs_key ON pony_retrieval_mf_pairs(namespace,root,key);
CREATE TABLE pony_retrieval_mf_heads (
  namespace text NOT NULL, source_id text NOT NULL, raw_source bytea NOT NULL, epoch bigint NOT NULL, token text NOT NULL,
  version text NOT NULL, root text NOT NULL, owner_keys text[] NOT NULL, admission_owner bytea,
  profile text NOT NULL, space text NOT NULL, chunk_count int NOT NULL, digest text NOT NULL,
  PRIMARY KEY(namespace,source_id)
);
CREATE INDEX pony_retrieval_mf_head_seek ON pony_retrieval_mf_heads(namespace,raw_source);
CREATE INDEX pony_retrieval_mf_admission ON pony_retrieval_mf_heads(namespace,sha256(admission_owner));
CREATE TABLE pony_retrieval_mf_queue (
  namespace text NOT NULL, number bigint GENERATED ALWAYS AS IDENTITY, kind text NOT NULL,
  source_id text NOT NULL, epoch bigint NOT NULL, item text NOT NULL,
  PRIMARY KEY(namespace,number)
);
CREATE TABLE pony_retrieval_mf_checkpoint (
  namespace text PRIMARY KEY, next bigint NOT NULL, reclaimed int NOT NULL
);
CREATE VIEW pony_retrieval_mf_read_sources AS
  SELECT h.namespace,h.source_id AS id,h.version,h.token AS head_generation,h.token AS published,
    h.owner_keys,h.root,h.chunk_count,h.profile,h.space,false AS head_parked,d.eligible,d.archived,d.expires_at,d.audience
  FROM pony_retrieval_mf_heads h JOIN pony_retrieval_mf_descriptions d ON d.namespace=h.namespace AND d.root=h.root;
CREATE VIEW pony_retrieval_mf_read_source_admission AS
  SELECT namespace,source_id,admission_owner AS account FROM pony_retrieval_mf_heads WHERE admission_owner IS NOT NULL;
CREATE VIEW pony_retrieval_mf_read_generations AS
  SELECT namespace,source_id,token AS id,version,profile,space,owner_keys FROM pony_retrieval_mf_heads;
CREATE VIEW pony_retrieval_mf_read_chunks AS
  SELECT h.namespace,h.source_id,h.token AS generation,h.profile,h.space,
    r.first+(p.slot-r.part_first) AS ordinal,h.token||':'||(r.first+(p.slot-r.part_first))::text AS id,
    p.chunk_id,p.body,p.provenance,p.embedding,p.segments,p.terms,p.frequencies,p.lex_keys,
    p.plain_starts,p.plain_places,p.parts_starts,p.parts_places
  FROM pony_retrieval_mf_heads h JOIN pony_retrieval_mf_ranges r ON r.namespace=h.namespace AND r.token=h.token
    JOIN pony_retrieval_mf_pieces p ON p.namespace=r.namespace AND p.part=r.part
    AND p.slot>=r.part_first AND p.slot<r.part_first+r.count;
"""

  val carriedDdl = """
ALTER TABLE pony_retrieval_mf_stages ADD COLUMN parent_pin text,
  ADD FOREIGN KEY(namespace,parent_pin) REFERENCES pony_retrieval_mf_stages(namespace,token) NOT VALID;
CREATE INDEX pony_retrieval_mf_parent_pins ON pony_retrieval_mf_stages(namespace,parent_pin) WHERE parent_pin IS NOT NULL;
ALTER TABLE pony_retrieval_mf_ranges ADD COLUMN carry_digest text;
CREATE TABLE pony_retrieval_mf_carried_appends (
  namespace text NOT NULL, token text NOT NULL, first int NOT NULL,
  count int NOT NULL CHECK(count>0), parent_first int NOT NULL, end_digest text NOT NULL,
  PRIMARY KEY(namespace,token,first),
  FOREIGN KEY(namespace,token,first) REFERENCES pony_retrieval_mf_ranges(namespace,token,first) ON DELETE CASCADE
);
"""

  val heldDdl = """
ALTER TABLE pony_retrieval_mf_stages ADD COLUMN restore_binding bytea;
ALTER TABLE pony_retrieval_mf_pieces ADD COLUMN legacy_tie boolean NOT NULL DEFAULT false,
  ADD COLUMN tie_ordinal int, ADD CHECK(tie_ordinal IS NULL OR (legacy_tie AND tie_ordinal>=0));
CREATE OR REPLACE VIEW pony_retrieval_mf_read_chunks AS
  SELECT h.namespace,h.source_id,h.token AS generation,h.profile,h.space,
    r.first+(p.slot-r.part_first) AS ordinal,h.token||':'||(r.first+(p.slot-r.part_first))::text AS id,
    p.chunk_id,p.body,p.provenance,p.embedding,p.segments,p.terms,p.frequencies,p.lex_keys,
    p.plain_starts,p.plain_places,p.parts_starts,p.parts_places,p.legacy_tie,p.tie_ordinal
  FROM pony_retrieval_mf_heads h JOIN pony_retrieval_mf_ranges r ON r.namespace=h.namespace AND r.token=h.token
    JOIN pony_retrieval_mf_pieces p ON p.namespace=r.namespace AND p.part=r.part
    AND p.slot>=r.part_first AND p.slot<r.part_first+r.count;
"""

  val backlogDdl = """
ALTER TABLE pony_retrieval_mf_queue ADD COLUMN origin_at timestamptz NOT NULL DEFAULT statement_timestamp(),
  ADD COLUMN from_purge boolean NOT NULL DEFAULT false;
UPDATE pony_retrieval_mf_queue SET from_purge=true WHERE kind IN ('detach','detach-descriptions','detach-versions');
ALTER TABLE pony_retrieval_mf_queue ALTER COLUMN origin_at DROP DEFAULT, ALTER COLUMN from_purge DROP DEFAULT;
"""

  // Constraint validation scans with a fresh snapshot even if the caller's repeatable-read snapshot predates
  // the last writer. Keep writes locked out through validation and the rest of the migration.
  private val NoExistingVectors = "pony_retrieval_mf_ann_no_existing_vectors"
  val annDdl = s"""
LOCK TABLE pony_retrieval_mf_pieces IN ACCESS EXCLUSIVE MODE;
ALTER TABLE pony_retrieval_mf_pieces ADD CONSTRAINT $NoExistingVectors CHECK (embedding IS NULL) NOT VALID;
DO $$$$
BEGIN
  ALTER TABLE pony_retrieval_mf_pieces VALIDATE CONSTRAINT $NoExistingVectors;
EXCEPTION WHEN check_violation THEN
  RAISE EXCEPTION 'Manifest ANN migration requires no existing Manifest piece with a vector; no conversion performed.';
END $$$$;
ALTER TABLE pony_retrieval_mf_pieces DROP CONSTRAINT $NoExistingVectors;
CREATE TABLE ${ManifestAnn.Entries} (
  namespace text NOT NULL, id bigint GENERATED ALWAYS AS IDENTITY, profile text NOT NULL, space text NOT NULL,
  digest bytea NOT NULL, embedding vector NOT NULL,
  CONSTRAINT ${ManifestAnn.EntryPrimaryKey} PRIMARY KEY(namespace,id),
  CONSTRAINT ${ManifestAnn.EntryKey} UNIQUE(namespace,profile,space,digest)
);
ALTER TABLE pony_retrieval_mf_pieces ADD COLUMN ${ManifestAnn.EntryId} bigint,
  ADD FOREIGN KEY(namespace,${ManifestAnn.EntryId}) REFERENCES ${ManifestAnn.Entries}(namespace,id) ON DELETE RESTRICT;
CREATE INDEX ${ManifestAnn.Refs} ON pony_retrieval_mf_pieces(namespace,${ManifestAnn.EntryId},part,slot)
  WHERE ${ManifestAnn.EntryId} IS NOT NULL;
"""

}
