-- A stand-in for the table that the shared library's IndexingPreferenceSql.initialize makes before migration 032
-- (PostgresLifecycle.scala:138): 032 puts a trigger on it. Only the columns that 032 names.
CREATE TABLE IF NOT EXISTS ponygirls_indexing_preferences(owner text NOT NULL, service text NOT NULL, epoch bigint NOT NULL DEFAULT 0, PRIMARY KEY(owner,service));
