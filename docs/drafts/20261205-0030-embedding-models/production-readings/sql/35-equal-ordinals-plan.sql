-- Reading 35 (unit E2, round 2): the plan only (nothing is executed) of the count of (generation, ordinal) pairs that
-- more than one chunk holds.
EXPLAIN
SELECT count(*) AS pairs, coalesce(sum(n), 0) AS chunks, coalesce(max(n), 0) AS most
FROM (SELECT count(*) AS n FROM ch_chunks WHERE generation IS NOT NULL GROUP BY generation, ordinal HAVING count(*) > 1) d;
