-- One unit of a superseded range's retirement (E2.R7, final form): psql variables o (origin), lo, n (bound).
BEGIN;
SELECT piece_hi AS hi, least(piece_hi,:lo+:n) AS until, least(piece_hi,:lo+:n)<piece_hi AS more
  FROM ch_search_retirements WHERE origin=:'o' AND piece_lo=:lo FOR UPDATE \gset
\if :ROW_COUNT
WITH todo AS MATERIALIZED (SELECT ch.id FROM ch_chunks ch WHERE ch.generation=:'o' AND ch.ordinal>=:lo AND ch.ordinal<:until
    AND (ch.embedding IS NOT NULL OR EXISTS(SELECT 1 FROM ch_search_chunks s WHERE s.id=ch.id))),
  held AS MATERIALIZED (SELECT ch.id FROM ch_chunks ch JOIN todo t ON t.id=ch.id FOR NO KEY UPDATE OF ch SKIP LOCKED),
  taken AS MATERIALIZED (SELECT s.id FROM ch_search_chunks s JOIN held h ON h.id=s.id FOR UPDATE OF s SKIP LOCKED),
  free AS MATERIALIZED (SELECT h.id FROM held h WHERE EXISTS(SELECT 1 FROM taken t WHERE t.id=h.id)
    OR NOT EXISTS(SELECT 1 FROM ch_search_chunks s WHERE s.id=h.id)),
  deleted AS (DELETE FROM ch_search_chunks s USING taken t WHERE s.id=t.id RETURNING 1),
  cleared AS (UPDATE ch_chunks ch SET embedding=NULL FROM free f WHERE ch.id=f.id AND ch.embedding IS NOT NULL RETURNING 1)
SELECT (SELECT count(*) FROM todo) AS todo, (SELECT count(*) FROM free) AS processed,
  (SELECT count(*) FROM todo)-(SELECT count(*) FROM free) AS passed_over,
  (SELECT count(*) FROM todo)>(SELECT count(*) FROM free) AS stopped \gset
\echo range unit: sqlstate :SQLSTATE ordinals :lo to :until todo :todo processed :processed passed_over :passed_over
\if :stopped
\echo range unit: a chunk was passed over, the range row stays as it was: STOP
\elif :more
UPDATE ch_search_retirements SET piece_lo=:until WHERE origin=:'o' AND piece_lo=:lo;
\echo range unit: NEXT :until
\else
DELETE FROM ch_search_retirements WHERE origin=:'o' AND piece_lo=:lo;
\echo range unit: the range is empty, its row is deleted: END
\endif
\else
\echo range unit: no range row: END
\endif
COMMIT;
