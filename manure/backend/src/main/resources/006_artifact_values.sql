-- The values of an artifact and the history of their edits: beside the artifact, never in its row, manifest or
-- search projection. Keys, values and stored changes are exact UTF-8 in bytea; times are BE binary64 in bytea.
CREATE TABLE IF NOT EXISTS manure.artifact_editing (
 artifact_id bytea PRIMARY KEY REFERENCES manure.artifacts(id) ON DELETE CASCADE,
 editable boolean NOT NULL, revision bigint NOT NULL, history_bytes bigint NOT NULL,
 updated_at bytea CHECK (octet_length(updated_at)=8)
);
CREATE TABLE IF NOT EXISTS manure.artifact_values (
 artifact_id bytea NOT NULL REFERENCES manure.artifacts(id) ON DELETE CASCADE,
 key bytea NOT NULL, value bytea NOT NULL, PRIMARY KEY(artifact_id,key)
);
CREATE TABLE IF NOT EXISTS manure.artifact_edits (
 artifact_id bytea NOT NULL REFERENCES manure.artifacts(id) ON DELETE CASCADE,
 revision bigint NOT NULL, created_at bytea NOT NULL CHECK (octet_length(created_at)=8),
 author bytea, change bytea NOT NULL, PRIMARY KEY(artifact_id,revision)
);
