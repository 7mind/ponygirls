-- One unit of a generation's retirement without payload as the release before E2 has it (PassageStorage.scala:385,
-- :388-391): psql variable g (generation). Its two statements, then its table locks before its commit.
BEGIN;
SELECT 'retirement row: payload '||r.payload||', retired '||(NOT EXISTS(SELECT 1 FROM ch_sources s WHERE s.published=r.generation)
    AND NOT EXISTS(SELECT 1 FROM ch_staged_generations st WHERE st.generation=r.generation))
  FROM ch_generation_retirements r WHERE r.generation=:'g' FOR UPDATE;
\echo first statement: sqlstate :SQLSTATE
WITH batch AS MATERIALIZED(SELECT id FROM ch_chunks WHERE generation=:'g' AND id>'00000000-0000-0000-0000-000000000000' ORDER BY id LIMIT 10000),
  deleted AS(DELETE FROM ch_search_chunks t USING batch b WHERE t.id=b.id) SELECT 'last chunk of the batch: '||id FROM batch ORDER BY id DESC LIMIT 1;
\echo second statement: sqlstate :SQLSTATE
\i own-locks.sql
END;
