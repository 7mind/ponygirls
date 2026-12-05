-- One unit of a superseded range's retirement as E2.R7 has it: the first statement of today's unit
-- (PassageStorage.scala:366), then the statement of E2.R7, for the range [1,4) of generation g. Then its table locks
-- before its commit.
BEGIN;
SELECT 'range row: piece_hi '||piece_hi FROM ch_search_retirements WHERE origin=:'g' AND piece_lo=1 FOR UPDATE;
\echo first statement: sqlstate :SQLSTATE
WITH todo AS MATERIALIZED (SELECT ch.id FROM ch_chunks ch WHERE ch.generation=:'g' AND ch.ordinal>=1 AND ch.ordinal<4
    AND (ch.embedding IS NOT NULL OR EXISTS(SELECT 1 FROM ch_search_chunks s WHERE s.id=ch.id))),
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
