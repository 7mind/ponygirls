-- One unit of a generation's retirement without payload as E2.R6 has it: the first statement of today's unit
-- (PassageStorage.scala:385), then the statement of E2.R6 with a bound of 2500. psql variable g (generation). Then its
-- table locks before its commit.
BEGIN;
SELECT 'retirement row: payload '||r.payload||', retired '||(NOT EXISTS(SELECT 1 FROM ch_sources s WHERE s.published=r.generation)
    AND NOT EXISTS(SELECT 1 FROM ch_staged_generations st WHERE st.generation=r.generation))
  FROM ch_generation_retirements r WHERE r.generation=:'g' FOR UPDATE;
\echo first statement: sqlstate :SQLSTATE
WITH batch AS MATERIALIZED (SELECT id FROM ch_chunks WHERE generation=:'g' AND id>'00000000-0000-0000-0000-000000000000' ORDER BY id LIMIT 2500),
  todo AS MATERIALIZED (SELECT ch.id FROM ch_chunks ch JOIN batch b ON b.id=ch.id
    WHERE ch.embedding IS NOT NULL OR EXISTS(SELECT 1 FROM ch_search_chunks s WHERE s.id=ch.id)),
  held AS MATERIALIZED (SELECT ch.id FROM ch_chunks ch JOIN todo t ON t.id=ch.id FOR NO KEY UPDATE OF ch SKIP LOCKED),
  taken AS MATERIALIZED (SELECT s.id FROM ch_search_chunks s JOIN held h ON h.id=s.id FOR UPDATE OF s SKIP LOCKED),
  free AS MATERIALIZED (SELECT h.id FROM held h WHERE EXISTS(SELECT 1 FROM taken t WHERE t.id=h.id)
    OR NOT EXISTS(SELECT 1 FROM ch_search_chunks s WHERE s.id=h.id)),
  deleted AS (DELETE FROM ch_search_chunks s USING taken t WHERE s.id=t.id),
  cleared AS (UPDATE ch_chunks ch SET embedding=NULL FROM free f WHERE ch.id=f.id AND ch.embedding IS NOT NULL)
SELECT 'chunks processed '||(SELECT count(*) FROM free)||', passed over '||((SELECT count(*) FROM todo)-(SELECT count(*) FROM free));
\echo second statement: sqlstate :SQLSTATE
\i own-locks.sql
END;
