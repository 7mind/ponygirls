-- Unit SV0: every relation of the measurement read into shared buffers before a timed set, as the benchmark did.
SELECT count(*) AS relations, sum(pg_prewarm(c.oid::regclass)) AS blocks FROM pg_class c
WHERE c.relkind IN ('r','i','t') AND (c.relnamespace = 'public'::regnamespace
  OR c.oid IN (SELECT reltoastrelid FROM pg_class WHERE relnamespace = 'public'::regnamespace)
  OR c.oid IN (SELECT indexrelid FROM pg_index WHERE indrelid IN (SELECT reltoastrelid FROM pg_class WHERE relnamespace = 'public'::regnamespace)));
