-- The ledger of adopted embedding manifests (docs/drafts/20261205-0030-embedding-models.md, section 4.3): the manifests
-- this archive's index was opened under, a row for each adoption in the order of the adoptions (`ordinal`, from 1), with
-- the manifest's id, its document, how the server came by it (`reported` or `declared`) and when. The table is the shared
-- ledger's (ponygirls.retrieval.postgres.PostgresManifestLedger.definition; a test holds this statement equal to it but
-- for IF NOT EXISTS) under Chronicle's name; the server reads and writes it through that ledger alone
-- (chronicle.EmbeddingLedger), and rows are added and never changed or deleted.
-- Runs at every start; idempotent; DDL only. An earlier release ignores the table.
CREATE TABLE IF NOT EXISTS ch_embedding_manifests(namespace text NOT NULL,ordinal bigint NOT NULL,id text NOT NULL,document text NOT NULL,source text NOT NULL,adopted_at timestamptz NOT NULL,PRIMARY KEY(namespace,ordinal));
INSERT INTO ch_schema_migrations VALUES(37) ON CONFLICT DO NOTHING;
