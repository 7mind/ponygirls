-- The table locks of the sessions named start, unit, script and holder on the tables of these experiments: of each
-- table on which the unit or the script has a lock or a request, or for which a session waits.
WITH l AS (SELECT a.application_name AS s,c.relname AS t,l.mode,l.granted FROM pg_locks l JOIN pg_class c ON c.oid=l.relation
    JOIN pg_stat_activity a ON a.pid=l.pid
  WHERE l.locktype='relation' AND a.application_name IN('start','unit','script','holder') AND c.relname IN(:tables))
SELECT '  '||s||CASE WHEN granted THEN ' holds ' ELSE ' WAITS FOR ' END||t||' '||string_agg(replace(mode,'Lock',''),', ' ORDER BY mode)
FROM l WHERE t IN(SELECT t FROM l WHERE s IN('unit','script') OR NOT granted) GROUP BY s,t,granted ORDER BY s,granted DESC,t;
