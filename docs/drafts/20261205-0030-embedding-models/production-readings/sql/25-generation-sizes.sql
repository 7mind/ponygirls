SELECT now() AT TIME ZONE 'utc' AS read_at_utc, count(*) AS generations_with_lineage_row, max(pieces) AS largest_pieces,
       percentile_disc(0.5) WITHIN GROUP (ORDER BY pieces) AS p50, percentile_disc(0.9) WITHIN GROUP (ORDER BY pieces) AS p90,
       percentile_disc(0.99) WITHIN GROUP (ORDER BY pieces) AS p99, percentile_disc(0.999) WITHIN GROUP (ORDER BY pieces) AS p999,
       count(*) FILTER (WHERE pieces > 35000) AS above_35000, count(*) FILTER (WHERE pieces > 100000) AS above_100000,
       sum(pieces) AS pieces_total
FROM ch_generation_lineage;
