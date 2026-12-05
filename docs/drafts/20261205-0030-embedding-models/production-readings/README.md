# Readings of the team's Chronicle database, 2026-12-05 00:33 to 00:35 UTC

Read-only, by the owner's answer to inbox question Q425. Each file of `sql/` is one statement; `out/` holds what it
answered as tab-separated text. `indexing.claimOrder` was read from the server's configuration: `waiting`.

How they were run: one `psql` session per statement inside the database's container, as a read-only session
(`default_transaction_read_only=on`) with a statement timeout of at most 20 seconds and a lock timeout of 2 seconds,
ended inside the container after 45 seconds at the latest; the output is accepted only with its end marker. The
containers' restart counts were read before and after (`out/00-restarts-*.txt`: all zero), and no process of these
sessions was left in the container.

Sizes are bytes. `estimated_rows` is the planner's estimate; the rows of `04` and `07` are counted.
`octet_length` and `pg_column_size` read a value's size without reading the value.
