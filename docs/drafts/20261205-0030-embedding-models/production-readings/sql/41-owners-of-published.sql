-- Reading 41 (unit SV0, a review's question): how many owners have a published session, and how the published
-- sessions divide among them. Counts only: no owner is named and no row of content is read.
SELECT count(*) AS owners_with_a_published_session, coalesce(sum(n), 0) AS published_sessions, coalesce(min(n), 0) AS fewest_of_one_owner,
       percentile_disc(0.5) WITHIN GROUP (ORDER BY n) AS median_of_one_owner, coalesce(max(n), 0) AS most_of_one_owner,
       count(*) FILTER (WHERE n >= 100) AS owners_with_100_or_more, clock_timestamp() AS read_at
FROM (SELECT count(*) AS n FROM ch_sources WHERE published IS NOT NULL AND NOT tombstone GROUP BY owner) d;
