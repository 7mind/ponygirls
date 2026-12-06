-- Reading 42 (unit SV0): in a block sample of the search rows, how many rows hold exactly the vector of another
-- sampled row, across how many sessions, and the largest such group. Counts only: no vector, no text and no id is
-- returned. Two rows of one session can come from one request to the embedding service; rows of two sessions cannot.
SELECT sum(n) AS sampled_rows, count(*) AS distinct_vectors,
       count(*) FILTER (WHERE n > 1) AS vectors_of_several_rows, coalesce(sum(n) FILTER (WHERE n > 1), 0) AS rows_sharing_a_vector,
       count(*) FILTER (WHERE sessions > 1) AS vectors_of_several_sessions, coalesce(sum(n) FILTER (WHERE sessions > 1), 0) AS rows_of_such_vectors,
       count(*) FILTER (WHERE sessions >= 3) AS vectors_of_three_or_more_sessions,
       coalesce(max(n), 0) AS largest_group_rows, coalesce(max(sessions), 0) AS most_sessions_of_one_vector,
       count(*) FILTER (WHERE n > 16) AS groups_larger_than_a_request, clock_timestamp() AS read_at
FROM (SELECT count(*) AS n, count(DISTINCT session_id) AS sessions FROM ch_search_chunks TABLESAMPLE SYSTEM (0.2) GROUP BY md5(embedding::text)) g;
