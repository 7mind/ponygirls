-- Reading 36 (unit E2, round 2): how many (generation, ordinal) pairs more than one chunk holds, how many chunks
-- they are, and the most chunks at one pair. Counts only; an index-only pass over ch_chunks_order (reading 35's plan).
SELECT count(*) AS pairs, coalesce(sum(n), 0) AS chunks, coalesce(max(n), 0) AS most, clock_timestamp() AS read_at
FROM (SELECT count(*) AS n FROM ch_chunks WHERE generation IS NOT NULL GROUP BY generation, ordinal HAVING count(*) > 1) d;
