SELECT current_setting('server_version') AS server_version, current_database() AS database, pg_database_size(current_database()) AS database_bytes, now() AT TIME ZONE 'UTC' AS read_at_utc;
