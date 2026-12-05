SELECT now() AT TIME ZONE 'utc' AS read_at_utc, left(application_name, 28) AS application, state, coalesce(wait_event_type, '') AS wait_type,
       count(*) AS sessions, coalesce(max(extract(epoch FROM now() - xact_start))::int, 0) AS oldest_transaction_seconds
FROM pg_stat_activity WHERE datname = 'chronicle' AND pid <> pg_backend_pid() GROUP BY 2, 3, 4 ORDER BY 2, 3, 4;
