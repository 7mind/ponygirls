-- Reading 57 (unit V3, the Models view of Chronicle): the published generations of the live sessions: how many have a
-- recorded count of pieces (a row of ch_generation_lineage), the recorded pieces together, and how unevenly the
-- pieces are spread over the sessions. Counts only; no content.
WITH p AS (
  SELECT g.id, l.pieces
  FROM ch_sources s JOIN ch_generations g ON g.id = s.published
  LEFT JOIN ch_generation_lineage l ON l.generation = g.id
  WHERE NOT s.tombstone),
r AS (SELECT pieces, row_number() OVER (ORDER BY pieces DESC NULLS LAST) AS n, count(*) OVER () AS total FROM p)
SELECT now() AT TIME ZONE 'utc' AS read_at_utc,
       count(*) AS published_sessions,
       count(pieces) AS with_a_recorded_count,
       coalesce(sum(pieces), 0) AS recorded_pieces,
       percentile_disc(0.5) WITHIN GROUP (ORDER BY pieces) AS p50,
       percentile_disc(0.9) WITHIN GROUP (ORDER BY pieces) AS p90,
       percentile_disc(0.99) WITHIN GROUP (ORDER BY pieces) AS p99,
       max(pieces) AS largest,
       coalesce(sum(pieces) FILTER (WHERE n <= ceil(total * 0.01)), 0) AS pieces_of_the_largest_1_percent,
       coalesce(sum(pieces) FILTER (WHERE n <= ceil(total * 0.10)), 0) AS pieces_of_the_largest_10_percent
FROM r;
