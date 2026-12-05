-- The vectors of the pieces that search no longer serves, cleared on an existing archive beside the serving release
-- (docs/drafts/20261205-0100-chronicle-vector-retention-spec.md, section 4.5; docs/operations.md, "Vectors of pieces
-- that search no longer serves (migration 039)"). From the release with migration 039 on, the transaction that deletes
-- a piece's search row sets the piece's ch_chunks.embedding to NULL. This script does that once for the pieces whose
-- search rows earlier releases deleted: their text stays, and every view that read it reads it as before; their
-- vectors go, and only the embedding model can make them again.
--
-- A chunk is clearable when all four hold on the snapshot of the statement that clears it: it has a vector; no row of
-- ch_search_chunks has its id; its generation has no row in ch_staged_generations (the row of an abandoned staged
-- generation counts: it is there until that generation's chunks are deleted); it is no piece of the published
-- generation of its source (neither a chunk of that generation, nor inside a piece segment of that generation's
-- lineage that is valid at its version: the rule of GenerationRows.piece). In every state the server produces the
-- last follows from the second; it is stated so that a database in which a published piece has lost its search row
-- loses nothing more. A clearable chunk stays clearable: nothing gives such a chunk a search row again. The four
-- clauses are written once, below (`clearable`), for the counts and for the statement that clears.
--
-- Run it with psql in autocommit (no -1, no surrounding BEGIN) as the service's database role, after the release with
-- migration 039 has started on the database and serves; it creates no object:
--   psql -X -q -v ON_ERROR_STOP=1 -f chronicle/scripts/clear-unserved-vectors.sql        (preflight: reads only)
--   psql -X -q -v ON_ERROR_STOP=1 -v mode=apply -v apply_irreversible=yes -v confirm_database=<name>
--        [-v max_batches=<n>] [-v pause_seconds=<s>] [-v batch_rows=<n>] [-v from_generation=<uuid>] -f …
-- Variables: mode (preflight, the default, or apply); apply_irreversible=yes and confirm_database=<the database's
-- name>, both required by apply; batch_rows, the most chunks a statement clears (default 2500, at most 10000);
-- pause_seconds, how long it waits each time it has cleared batch_rows chunks (default 5; 0 for no wait); max_batches,
-- the most statements of a run (default: no limit); from_generation, the generation a run begins at (default: the
-- first).
--
-- Preflight. One statement that reads every row of ch_chunks once (minutes on a large archive) and counts: `chunks`;
-- `chunks.with_search_row`; `chunks.staged` (chunks of staged generations); `chunks.cleared` (no vector);
-- `chunks.to_clear` (clearable); `chunks.published_without_search_row`, the pieces of published generations that have
-- no search row. That last number is expected to be 0: such a piece is never cleared, and another number is a broken
-- state to be looked at before an apply. Outcome `preflight-complete`.
--
-- Apply. The generations in the order of their ids from from_generation; of each, its clearable chunks in the order of
-- (ordinal, id), which is the order in which their publication wrote them, batch_rows a statement, each statement a
-- transaction of its own. A statement locks the chunks it clears (FOR NO KEY UPDATE) and passes over a chunk that
-- another transaction holds locked (SKIP LOCKED: a retirement of the serving release, a purge); it sets their
-- `embedding` to NULL and writes nothing else. It never waits for a row lock while it holds one, so it is in no cycle
-- of row locks with a statement of the serving release; lock_timeout is 5 s, so that it does not wait long behind a
-- statement that locks a whole table. A statement continues after the last chunk of the statement before it, and a
-- generation is finished by a statement that finds fewer chunks than batch_rows; every generation takes at least that
-- one statement. After each generation the clearable chunks left in it are counted: the chunks that were passed over.
-- Each time the script has cleared batch_rows chunks since its last wait, counted across generations, it waits
-- pause_seconds, after a commit and holding no lock. For each statement it raises a notice, which psql shows as it
-- comes: `UNSERVED.batch|<n>|generation=<id>|rows=<chunks cleared>|wal_bytes=<w>|ms=<t>`, the write-ahead log written
-- by the whole cluster and the time taken from before the statement to after its commit.
--
-- It ends with the totals `UNSERVED.cleared`, `UNSERVED.batches` (statements), `UNSERVED.passed_over`,
-- `UNSERVED.wal_bytes` and `UNSERVED.seconds` (of its statements; its waits are not counted), and one outcome:
--   cleared         it reached the last generation and passed over nothing;
--   incomplete      it reached the last generation and passed over chunks: run it again;
--   slice-complete  it stopped after max_batches statements, before the generation that `UNSERVED.next_generation`
--                   names: run it again with -v from_generation=<that id>.
-- An outcome speaks of the generations that its run went through: of a run that began at from_generation, of those
-- from there on. `cleared` at the end of such a run says nothing of the generations before it, in which an earlier run
-- may have passed chunks over (`UNSERVED.passed_over` of that run). What certifies the whole table is the preflight:
-- its `chunks.to_clear` is 0.
--
-- It can be interrupted at any point and run again: what is cleared is passed over. A refusal
-- (`refused-unknown-mode`, `refused-missing-tables`, `refused-not-nullable`: start the release with migration 039
-- first; `refused-invalid-variable`; for apply `refused-unconfirmed`) happens before any change, prints
-- `UNSERVED.result|refused-…` and exits 3. A statement that does not get a table's lock within 5 s fails (`canceling
-- statement due to lock timeout`): psql exits 3 at the error, no `UNSERVED.result` line is printed, every earlier
-- statement stays committed, and the script is run again.
--
-- Prints `UNSERVED.<key>|<value>` lines, which carry names, counts and ids and never stored text. The last line of a
-- run that reaches its end or a refusal is `UNSERVED.result|<outcome>`.
-- Tested by chronicle/server/src/test/scala/chronicle/ClearUnservedVectorsTest.scala.
\set ON_ERROR_STOP on
\pset pager off
\pset format unaligned
\pset tuples_only on
\pset fieldsep '|'
-- The most chunks of a statement: the bound of the other maintenance statements of the service
-- (PostgresMaintenance.rowsPerStatement). The default of batch_rows, 2500, is of chunks that lie together: a statement
-- takes a generation's chunks in the order in which their publication wrote them. (A retirement's unit takes them in
-- the order of their ids and has a lower bound, PassageStorage.vectorRowsPerStatement.)
\set batch_rows_limit 10000
\if :{?mode}
\else
\set mode preflight
\endif
\if :{?apply_irreversible}
\else
\set apply_irreversible no
\endif
\if :{?confirm_database}
\else
\set confirm_database ''
\endif
\if :{?batch_rows}
\else
\set batch_rows 2500
\endif
\if :{?pause_seconds}
\else
\set pause_seconds 5
\endif
\if :{?max_batches}
\else
\set max_batches ''
\endif
\if :{?from_generation}
\else
\set from_generation 00000000-0000-0000-0000-000000000000
\endif
-- The clauses of "clearable", over a row `ch` of ch_chunks.
\set served 'EXISTS(SELECT 1 FROM ch_search_chunks sc WHERE sc.id = ch.id)'
\set staged 'EXISTS(SELECT 1 FROM ch_staged_generations st WHERE st.generation = ch.generation)'
\set published 'EXISTS(SELECT 1 FROM ch_generations g JOIN ch_sources s ON s.id = g.session_id JOIN ch_generations p ON p.id = s.published WHERE g.id = ch.generation AND (p.id = ch.generation OR (p.lineage_version IS NOT NULL AND EXISTS(SELECT 1 FROM ch_lineage_segments m WHERE m.lineage = p.lineage AND m.origin = ch.generation AND m.kind = ''piece'' AND m.since <= p.lineage_version AND (m.until IS NULL OR m.until > p.lineage_version) AND ch.ordinal >= m.lo AND ch.ordinal < m.hi))))'
\set clearable 'ch.embedding IS NOT NULL AND NOT ' :served ' AND NOT ' :staged ' AND NOT ' :published
-- The loop of an apply is one statement of the session, and the preflight's count reads the whole table.
SET statement_timeout = 0;
SET lock_timeout = '5s';
-- Nothing is changed before the refusals are passed.
SET default_transaction_read_only = on;

SELECT :'mode' IN ('preflight', 'apply') AS u_known, :'mode' = 'apply' AS u_apply, current_database() AS u_database, current_user AS u_role \gset
\echo UNSERVED.database|:u_database
\echo UNSERVED.role|:u_role
\if :u_known
\else
\echo UNSERVED.result|refused-unknown-mode
DO $$ BEGIN RAISE EXCEPTION 'clear-unserved-vectors refused before any change: mode is preflight or apply'; END $$;
\endif
SELECT coalesce(string_agg(t, ',' ORDER BY t), '') AS u_missing, count(*) > 0 AS u_has_missing
FROM unnest(string_to_array('ch_chunks ch_generations ch_lineage_segments ch_search_chunks ch_sources ch_staged_generations', ' ')) t
WHERE to_regclass(t) IS NULL \gset
\if :u_has_missing
\echo UNSERVED.missing|:u_missing
\echo UNSERVED.result|refused-missing-tables
DO $$ BEGIN RAISE EXCEPTION 'clear-unserved-vectors refused before any change: the service''s tables do not resolve in this session (the line UNSERVED.missing): wrong database, schema or role'; END $$;
\endif
SELECT EXISTS(SELECT 1 FROM pg_attribute WHERE attrelid = to_regclass('ch_chunks') AND attname = 'embedding' AND NOT attisdropped AND NOT attnotnull) AS u_nullable \gset
\if :u_nullable
\else
\echo UNSERVED.result|refused-not-nullable
DO $$ BEGIN RAISE EXCEPTION 'clear-unserved-vectors refused before any change: ch_chunks.embedding is still NOT NULL; start the release that has migration 039 on this database first'; END $$;
\endif
-- The casts are of a text and not of a literal, which the parser would read before the form is checked.
SELECT CASE WHEN :'batch_rows' ~ '^[0-9]{1,5}$' THEN :'batch_rows'::text::integer BETWEEN 1 AND :batch_rows_limit ELSE false END
  AND :'pause_seconds' ~ '^[0-9]{1,6}(\.[0-9]{1,3})?$'
  AND (:'max_batches' = '' OR CASE WHEN :'max_batches' ~ '^[0-9]{1,9}$' THEN :'max_batches'::text::integer >= 1 ELSE false END)
  AND pg_input_is_valid(:'from_generation', 'uuid') AS u_valid \gset
\if :u_valid
\else
\echo UNSERVED.result|refused-invalid-variable
DO $$ BEGIN RAISE EXCEPTION 'clear-unserved-vectors refused before any change: batch_rows is an integer from 1 to 10000, pause_seconds a number of seconds from 0 on (at most three decimals), max_batches an integer from 1 on, from_generation the id of a generation (uuid)'; END $$;
\endif
\if :u_apply
SELECT :'apply_irreversible' = 'yes' AND :'confirm_database' = current_database() AS u_confirmed \gset
\if :u_confirmed
\else
\echo UNSERVED.result|refused-unconfirmed
DO $$ BEGIN RAISE EXCEPTION 'clear-unserved-vectors refused before any change: an apply destroys vectors that only the embedding model can make again; it needs -v apply_irreversible=yes and -v confirm_database=<the name of this database>'; END $$;
\endif
\endif

\if :u_apply
\else
-- The preflight: one statement, one snapshot, every row of ch_chunks read once.
SELECT count(*) AS chunks,
  count(*) FILTER (WHERE :served) AS with_search_row,
  count(*) FILTER (WHERE :staged) AS staged,
  count(*) FILTER (WHERE ch.embedding IS NULL) AS cleared,
  count(*) FILTER (WHERE :clearable) AS to_clear,
  count(*) FILTER (WHERE :published AND NOT :served) AS published_without_search_row
FROM ch_chunks ch \gset u_
\echo UNSERVED.chunks|:u_chunks
\echo UNSERVED.chunks.with_search_row|:u_with_search_row
\echo UNSERVED.chunks.staged|:u_staged
\echo UNSERVED.chunks.cleared|:u_cleared
\echo UNSERVED.chunks.to_clear|:u_to_clear
\echo UNSERVED.chunks.published_without_search_row|:u_published_without_search_row
\echo UNSERVED.result|preflight-complete
\quit
\endif

-- The apply.
SELECT coalesce(nullif(:'max_batches', ''), 'none') AS u_max_batches \gset
\echo UNSERVED.batch_rows|:batch_rows
\echo UNSERVED.pause_seconds|:pause_seconds
\echo UNSERVED.max_batches|:u_max_batches
\echo UNSERVED.from_generation|:from_generation
SET default_transaction_read_only = off;
SELECT set_config('unserved.clearable', :'clearable', false) IS NOT NULL AND set_config('unserved.batch_rows', :'batch_rows', false) IS NOT NULL
  AND set_config('unserved.pause_seconds', :'pause_seconds', false) IS NOT NULL AND set_config('unserved.max_batches', :'max_batches', false) IS NOT NULL
  AND set_config('unserved.from_generation', :'from_generation', false) IS NOT NULL AS u_configured \gset
DO $$
DECLARE
  clearable constant text := current_setting('unserved.clearable');
  batch_rows constant integer := current_setting('unserved.batch_rows')::integer;
  pause_seconds constant double precision := current_setting('unserved.pause_seconds')::double precision;
  -- NULL: no limit.
  max_batches constant integer := nullif(current_setting('unserved.max_batches'), '')::integer;
  -- One statement of a generation ($1), after the chunk ($2, $3) of the statement before it (NULL: from the
  -- generation's first chunk), of at most $4 chunks: the chunks it found, the chunks it cleared, and the last chunk
  -- it found; no row when it found none.
  clear constant text := 'WITH batch AS MATERIALIZED (SELECT ch.ctid, ch.ordinal, ch.id FROM ch_chunks ch'
    || ' WHERE ch.generation = $1 AND ($2::integer IS NULL OR (ch.ordinal, ch.id) > ($2, $3)) AND ' || clearable
    || ' ORDER BY ch.ordinal, ch.id LIMIT $4 FOR NO KEY UPDATE OF ch SKIP LOCKED),'
    || ' cleared AS (UPDATE ch_chunks ch SET embedding = NULL FROM batch b WHERE ch.ctid = b.ctid RETURNING 1)'
    || ' SELECT (SELECT count(*) FROM batch), (SELECT count(*) FROM cleared), b.ordinal, b.id FROM batch b ORDER BY b.ordinal DESC, b.id DESC LIMIT 1';
  -- The clearable chunks that a generation ($1) still has.
  remaining constant text := 'SELECT count(*) FROM ch_chunks ch WHERE ch.generation = $1 AND ' || clearable;
  at_generation uuid;
  last_ordinal integer;
  last_id uuid;
  found bigint;
  done bigint;
  rest bigint;
  before pg_lsn;
  started timestamptz;
  wal numeric;
  ms numeric;
  batches bigint := 0;
  cleared bigint := 0;
  passed_over bigint := 0;
  wal_bytes numeric := 0;
  spent_ms numeric := 0;
  since_wait bigint := 0;
  waits bigint := 0;
  stopped boolean := false;
BEGIN
  -- No row: no generation is left, and the variable is NULL.
  SELECT g.id INTO at_generation FROM ch_generations g WHERE g.id >= current_setting('unserved.from_generation')::uuid ORDER BY g.id LIMIT 1;
  COMMIT;
  <<generations>>
  WHILE at_generation IS NOT NULL LOOP
    last_ordinal := NULL;
    last_id := NULL;
    LOOP
      IF batches >= max_batches THEN
        stopped := true;
        EXIT generations;
      END IF;
      before := pg_current_wal_lsn();
      started := clock_timestamp();
      EXECUTE clear INTO found, done, last_ordinal, last_id USING at_generation, last_ordinal, last_id, batch_rows;
      COMMIT;
      found := coalesce(found, 0);
      done := coalesce(done, 0);
      wal := pg_wal_lsn_diff(pg_current_wal_lsn(), before);
      ms := round(1000 * extract(epoch FROM clock_timestamp() - started));
      batches := batches + 1;
      cleared := cleared + done;
      wal_bytes := wal_bytes + wal;
      spent_ms := spent_ms + ms;
      RAISE NOTICE 'UNSERVED.batch|%|generation=%|rows=%|wal_bytes=%|ms=%', batches, at_generation, done, wal, ms;
      since_wait := since_wait + done;
      IF since_wait >= batch_rows THEN
        -- After the commit: no row and no table is held while it waits.
        PERFORM pg_sleep(pause_seconds);
        since_wait := since_wait - batch_rows;
        waits := waits + 1;
      END IF;
      EXIT WHEN found < batch_rows;
    END LOOP;
    EXECUTE remaining INTO rest USING at_generation;
    COMMIT;
    passed_over := passed_over + rest;
    SELECT g.id INTO at_generation FROM ch_generations g WHERE g.id > at_generation ORDER BY g.id LIMIT 1;
    COMMIT;
  END LOOP;
  PERFORM set_config('unserved.cleared', cleared::text, false), set_config('unserved.batches', batches::text, false),
    set_config('unserved.passed_over', passed_over::text, false), set_config('unserved.wal_bytes', wal_bytes::text, false),
    set_config('unserved.seconds', round(spent_ms / 1000, 3)::text, false), set_config('unserved.waits', waits::text, false),
    set_config('unserved.stopped', stopped::text, false), set_config('unserved.next_generation', coalesce(at_generation::text, ''), false);
END;
$$;
SELECT current_setting('unserved.cleared') AS u_cleared, current_setting('unserved.batches') AS u_batches,
  current_setting('unserved.passed_over') AS u_passed_over, current_setting('unserved.wal_bytes') AS u_wal_bytes,
  current_setting('unserved.seconds') AS u_seconds, current_setting('unserved.waits') AS u_waits,
  current_setting('unserved.stopped')::boolean AS u_stopped, current_setting('unserved.next_generation') AS u_next_generation,
  current_setting('unserved.passed_over')::bigint > 0 AS u_incomplete \gset
\echo UNSERVED.cleared|:u_cleared
\echo UNSERVED.batches|:u_batches
\echo UNSERVED.waits|:u_waits
\echo UNSERVED.passed_over|:u_passed_over
\echo UNSERVED.wal_bytes|:u_wal_bytes
\echo UNSERVED.seconds|:u_seconds
\if :u_stopped
\echo UNSERVED.next_generation|:u_next_generation
\echo UNSERVED.result|slice-complete
\elif :u_incomplete
\echo UNSERVED.result|incomplete
\else
\echo UNSERVED.result|cleared
\endif
