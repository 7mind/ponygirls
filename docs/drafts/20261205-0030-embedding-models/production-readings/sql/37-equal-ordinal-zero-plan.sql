-- Reading 37 (unit E2, round 2): the plan only of the narrower count: generations with more than one chunk at
-- ordinal 0. (The one statement of the repository that can give equal ordinals is 001.sql's ADD COLUMN … DEFAULT 0,
-- on a table older than the repository; it would leave every older chunk of a generation at ordinal 0.)
EXPLAIN
SELECT count(*) AS generations, coalesce(sum(n), 0) AS chunks, coalesce(max(n), 0) AS most
FROM (SELECT count(*) AS n FROM ch_chunks WHERE generation IS NOT NULL AND ordinal = 0 GROUP BY generation HAVING count(*) > 1) d;
