-- The table locks of this session on the tables of these experiments.
SELECT '  holds '||c.relname||' '||string_agg(replace(l.mode,'Lock',''),', ' ORDER BY l.mode)
FROM pg_locks l JOIN pg_class c ON c.oid=l.relation
WHERE l.locktype='relation' AND l.pid=pg_backend_pid() AND c.relname IN(:tables) GROUP BY c.relname ORDER BY c.relname;
