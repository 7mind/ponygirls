-- One statement of the script (E2.R11) for generation G, after the chunk (:lo, :lid); then what is left. Clause 4 of
-- E2.R10 is here without the segments of a lineage, which the fixture does not have.
WITH batch AS MATERIALIZED (SELECT ch.ctid,ch.ordinal,ch.id FROM ch_chunks ch WHERE ch.generation='dddddddd-0000-0000-0000-000000000001' AND (ch.ordinal,ch.id)>(:lo,:'lid') AND ch.embedding IS NOT NULL
    AND NOT EXISTS(SELECT 1 FROM ch_search_chunks sc WHERE sc.id=ch.id)
    AND NOT EXISTS(SELECT 1 FROM ch_staged_generations st WHERE st.generation=ch.generation)
    AND NOT EXISTS(SELECT 1 FROM ch_generations g JOIN ch_sources s ON s.id=g.session_id WHERE g.id=ch.generation AND s.published=ch.generation)
    ORDER BY ch.ordinal,ch.id LIMIT 2500 FOR NO KEY UPDATE OF ch SKIP LOCKED),
  cleared AS (UPDATE ch_chunks ch SET embedding=NULL FROM batch b WHERE ch.ctid=b.ctid RETURNING 1)
SELECT 'cleared '||(SELECT count(*) FROM cleared)||', last of the batch: ordinal '||coalesce((SELECT max(ordinal)::text FROM batch),'none');
\echo sqlstate :SQLSTATE
SELECT 'clearable chunks left in G (passed_over): '||count(*) FROM ch_chunks ch WHERE ch.generation='dddddddd-0000-0000-0000-000000000001' AND ch.embedding IS NOT NULL
  AND NOT EXISTS(SELECT 1 FROM ch_search_chunks sc WHERE sc.id=ch.id);
