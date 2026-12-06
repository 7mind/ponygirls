-- U7c reading 47b (sizes only, from the statistics the catalogue keeps; no value of a column is read or returned):
-- the average stored width and the share of NULLs of two columns of ch_revisions, taken before reading 47 to judge
-- what its test `envelope ? 'digest'` over the revisions of an epoch reads. Of pg_stats only these three members.
SELECT attname AS column_name, avg_width AS average_width_bytes, null_frac AS share_of_nulls
FROM pg_stats WHERE schemaname = 'public' AND tablename = 'ch_revisions' AND attname IN ('envelope', 'snapshot', 'binding_id') ORDER BY attname;
