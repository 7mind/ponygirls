-- One unit of a generation's retirement without payload (E2.R6, final form): psql variables g (generation), after
-- (cursor), n (bound), hold (seconds the transaction is kept open before its commit).
BEGIN;
SELECT r.payload AS payload, (NOT EXISTS(SELECT 1 FROM ch_sources s WHERE s.published=r.generation)
    AND NOT EXISTS(SELECT 1 FROM ch_staged_generations st WHERE st.generation=r.generation)) AS retired
  FROM ch_generation_retirements r WHERE r.generation=:'g' FOR UPDATE \gset
\if :ROW_COUNT
WITH batch AS MATERIALIZED (SELECT id FROM ch_chunks WHERE generation=:'g' AND id>:'after' ORDER BY id LIMIT :n),
  todo AS MATERIALIZED (SELECT ch.id FROM ch_chunks ch JOIN batch b ON b.id=ch.id
    WHERE ch.embedding IS NOT NULL OR EXISTS(SELECT 1 FROM ch_search_chunks s WHERE s.id=ch.id)),
  held AS MATERIALIZED (SELECT ch.id FROM ch_chunks ch JOIN todo t ON t.id=ch.id FOR NO KEY UPDATE OF ch SKIP LOCKED),
  taken AS MATERIALIZED (SELECT s.id FROM ch_search_chunks s JOIN held h ON h.id=s.id FOR UPDATE OF s SKIP LOCKED),
  free AS MATERIALIZED (SELECT h.id FROM held h WHERE EXISTS(SELECT 1 FROM taken t WHERE t.id=h.id)
    OR NOT EXISTS(SELECT 1 FROM ch_search_chunks s WHERE s.id=h.id)),
  deleted AS (DELETE FROM ch_search_chunks s USING taken t WHERE s.id=t.id RETURNING 1),
  cleared AS (UPDATE ch_chunks ch SET embedding=NULL FROM free f WHERE ch.id=f.id AND ch.embedding IS NOT NULL RETURNING 1)
SELECT coalesce((SELECT id::text FROM batch ORDER BY id DESC LIMIT 1),'none') AS last, (SELECT count(*) FROM batch)=0 AS done,
  (SELECT count(*) FROM todo) AS todo, (SELECT count(*) FROM free) AS processed,
  (SELECT count(*) FROM todo)-(SELECT count(*) FROM free) AS passed_over,
  (SELECT count(*) FROM todo)>(SELECT count(*) FROM free) AS stopped \gset
\echo unit: sqlstate :SQLSTATE last :last todo :todo processed :processed passed_over :passed_over
\if :done
DELETE FROM ch_generation_retirements WHERE generation=:'g';
\echo unit: no chunk after the cursor, the retirement row is deleted: END
\elif :stopped
\echo unit: a chunk was passed over, the retirement row stays: STOP
\else
\echo unit: NEXT :last
\endif
\else
\echo unit: no retirement row: END
\endif
SELECT pg_sleep(:hold);
COMMIT;
