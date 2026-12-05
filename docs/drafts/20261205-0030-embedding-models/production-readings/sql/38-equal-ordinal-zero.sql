-- Reading 38 (unit E2, round 2): generations with more than one chunk at ordinal 0, the chunks they are, the most at
-- one generation; beside it the generations that have a chunk at ordinal 0 at all. Counts only (reading 37's plan).
SELECT count(*) FILTER (WHERE n > 1) AS generations_with_several, coalesce(sum(n) FILTER (WHERE n > 1), 0) AS their_chunks,
       coalesce(max(n), 0) AS most_at_one_generation, count(*) AS generations_with_a_chunk_at_zero, clock_timestamp() AS read_at
FROM (SELECT count(*) AS n FROM ch_chunks WHERE generation IS NOT NULL AND ordinal = 0 GROUP BY generation) d;
