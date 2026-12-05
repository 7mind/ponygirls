-- The vectors of the pieces that search no longer serves, cleared on an existing archive beside the serving release
-- (docs/drafts/20261205-0100-chronicle-vector-retention-spec.md, section 4.5; docs/operations.md, "Vectors of pieces
-- that search no longer serves (migration 039)"). From the release with migration 039 on, the transaction that deletes
-- a piece's search row sets the piece's ch_chunks.embedding to NULL. This script does that once for the pieces whose
-- search rows earlier releases deleted: their text stays, and every view that read it reads it as before; their
-- vectors go, and only the embedding model can make them again.
--
-- A chunk is clearable when all of this holds on the snapshot of the statement that clears it: it has a generation
-- and a vector; no row of ch_search_chunks has its id; its generation has no row in ch_staged_generations (the row of
-- an abandoned staged generation counts: it is there until that generation's chunks are deleted); and no source's
-- published generation holds it, neither as that generation's own chunk nor through a piece segment of that
-- generation's lineage that is valid at its version (the rule of every erasure, vector-retention spec E2.R18). The
-- last is evaluated as a reader reaches a piece: from the `published` pointers of the sources to their generations,
-- then to each one's own chunks and to its lineage's segments (`holding`, below). Nothing is assumed of the source
-- that a generation, the origin of a segment or a published generation belongs to. In every state the server
-- produces the last follows from the absence of a search row; it is stated so that a database in which a published
-- piece has lost its search row, or a segment or a pointer names what no writer of the server makes it name, loses
-- nothing. A clearable chunk stays clearable: nothing gives such a chunk a search row again. The clauses are written
-- once, below (`clearable`), for the preflight's counts and for the statements of an apply.
--
-- A chunk without a generation (the column admits NULL; no writer of the server leaves one) is never cleared: the
-- loop of an apply goes by generations. The preflight counts those of them that have a vector and no search row in a
-- line of their own, `chunks.without_generation`, expected to be 0; another number is reported to the owner of the
-- archive, and the script leaves the chunks as they are.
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
-- Preflight. One statement of one snapshot, which reads ch_chunks three times (minutes on a large archive) and
-- counts: `chunks`; `chunks.with_search_row`; `chunks.staged` (chunks of staged generations); `chunks.cleared` (no
-- vector); `chunks.to_clear` (clearable); `chunks.published_without_search_row`, the chunks that a published
-- generation holds and that have no search row; `chunks.without_generation` (above). The last two are expected to be
-- 0: such chunks are never cleared, and another number is a broken state to be looked at before an apply. Outcome
-- `preflight-complete`.
--
-- Apply. The generations in the order of their ids from from_generation; of each, its clearable chunks in the order of
-- (ordinal, id), which is the order in which their publication wrote them, batch_rows a statement, each statement in
-- a transaction of its own. A statement locks the chunks it clears (FOR NO KEY UPDATE) and passes over a chunk that
-- another transaction holds locked (SKIP LOCKED: a retirement of the serving release, a purge); it sets their
-- `embedding` to NULL and writes nothing else. It never waits for a row lock while it holds one, so it is in no cycle
-- of row locks with a statement of the serving release; lock_timeout is 5 s, so that it does not wait long behind a
-- statement that locks a whole table. Each of its transactions asks for ch_chunks before any other table, as the start
-- of a server process does, so that beside a start it waits holding no table: the transaction of a statement begins
-- with LOCK TABLE ch_chunks in the mode of its update (ROW EXCLUSIVE), the transaction of a count in ACCESS SHARE, and
-- the preflight's statement names ch_chunks first. A statement continues after the last chunk of the statement before
-- it, and a generation is finished by a statement that finds fewer chunks than batch_rows; every generation takes at
-- least that one statement. After each generation the clearable chunks left in it are counted: the chunks that were
-- passed over.
-- Each time the script has cleared batch_rows chunks since its last wait, counted across generations, it waits
-- pause_seconds, after a commit and holding no lock. For each statement it raises a notice, which psql shows as it
-- comes: `UNSERVED.batch|<n>|generation=<id>|rows=<chunks cleared>|wal_bytes=<w>|ms=<t>`, the write-ahead log written
-- by the whole cluster and the time taken from before the transaction's request for ch_chunks to after its commit.
--
-- A transaction of the loop that locks ch_chunks, a statement's or a count's, may take 60 s and no more
-- (transaction_timeout, set for that transaction alone). The 60 s are counted from the statement that sets them,
-- which stands right before the transaction's request for ch_chunks: so its wait for the table is inside them
-- (lock_timeout ends that wait earlier). They end with the transaction's commit, and a wait between statements comes
-- before the next transaction sets its own, so the waits are not counted. While such a transaction runs no process of
-- the service can start, because a start asks for ch_chunks exclusively, and the loop has no statement timeout.
-- The times measured for a statement (0.2 to 1.7 s in generations of up to 100,000 chunks, docs/operations.md) are of
-- the sizes measured: a margin, not a guarantee. PostgreSQL may read and sort all that a generation has left, and
-- what bounds a transaction is this timeout. PostgreSQL ends one that takes longer by ending the script's session:
-- `FATAL: terminating connection due to transaction timeout`, and psql exits 2. That transaction is rolled back and
-- none of its chunks is changed; every earlier statement stays committed; no total and no `UNSERVED.result` line is
-- printed. The script is then run again, with from_generation the generation of the last `UNSERVED.batch` line. A run
-- that ends so twice at one generation is reported to the owner of the archive with those lines.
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
\set unheld 'ch.generation IS NOT NULL AND ch.embedding IS NOT NULL AND NOT ' :served ' AND NOT ' :staged
-- `holding`: the ordinals of each generation's chunks that the sources' published generations hold, (origin, lo, hi)
-- for the ordinals [lo, hi) of the chunks of `origin`. Its two parts: the piece segments, valid at its version, of the
-- lineage of each generation that a source's `published` names; and every ordinal that an integer can be of each such
-- generation itself. `holds`: a row `h` of it holds the chunk `ch`.
\set holding_segments 'SELECT m.origin, m.lo, m.hi FROM ch_sources s JOIN ch_generations p ON p.id = s.published JOIN ch_lineage_segments m ON m.lineage = p.lineage AND m.kind = ''piece'' AND m.since <= p.lineage_version AND (m.until IS NULL OR m.until > p.lineage_version)'
\set holding_own 'SELECT s.published, -2147483648, 2147483648 FROM ch_sources s'
\set holds 'h.origin = ch.generation AND ch.ordinal >= h.lo AND ch.ordinal < h.hi'
-- `holding` is a CTE of every statement that uses `clearable`, read once a statement. The preflight's has every
-- generation, and PostgreSQL joins it to the chunks by their generation. A statement of an apply, of one generation
-- ($1), appends that generation to each part (` WHERE m.origin = $1`, ` WHERE s.published = $1`), so that it reads the
-- segments of its own origin alone, through ch_lineage_segments (origin, ...), and ch_sources, a row a source. There
-- the CTE stands at the head of the statement and not inside the clause: inside it PostgreSQL estimates the CTE's
-- cost once for every chunk of the generation, and for a generation of some tens of thousands of chunks it then
-- chose to read ch_search_chunks from its first row for each chunk (vector-retention spec E2.R11).
\set held 'EXISTS(SELECT 1 FROM holding h WHERE ' :holds ')'
\set clearable :unheld ' AND NOT ' :held
-- The loop of an apply is one statement of the session, and the preflight's count reads the whole table.
SET statement_timeout = 0;
SET lock_timeout = '5s';
-- No bound of a transaction comes from the session or its role: the preflight is one long statement, and the loop of
-- an apply sets its own for each transaction that locks ch_chunks.
SET transaction_timeout = 0;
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
-- The preflight: one statement, one snapshot. The counts that the rule decides are each a read of ch_chunks with the
-- rule in its WHERE clause, where PostgreSQL joins `holding` to the chunks once, by their generation. `counted`
-- stands first: the statement asks for ch_chunks before any other table.
WITH counted AS (SELECT count(*) AS chunks,
      count(*) FILTER (WHERE :served) AS with_search_row,
      count(*) FILTER (WHERE :staged) AS staged,
      count(*) FILTER (WHERE ch.embedding IS NULL) AS cleared,
      count(*) FILTER (WHERE ch.generation IS NULL AND ch.embedding IS NOT NULL AND NOT :served) AS without_generation
    FROM ch_chunks ch),
  holding AS MATERIALIZED (:holding_segments UNION ALL :holding_own),
  clearable AS (SELECT count(*) AS to_clear FROM ch_chunks ch WHERE :clearable),
  unserved AS (SELECT count(*) AS published_without_search_row FROM ch_chunks ch WHERE :held AND NOT :served)
SELECT * FROM counted, clearable, unserved \gset u_
\echo UNSERVED.chunks|:u_chunks
\echo UNSERVED.chunks.with_search_row|:u_with_search_row
\echo UNSERVED.chunks.staged|:u_staged
\echo UNSERVED.chunks.cleared|:u_cleared
\echo UNSERVED.chunks.to_clear|:u_to_clear
\echo UNSERVED.chunks.published_without_search_row|:u_published_without_search_row
\echo UNSERVED.chunks.without_generation|:u_without_generation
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
SELECT set_config('unserved.clearable', :'clearable', false) IS NOT NULL AND set_config('unserved.holding_segments', :'holding_segments', false) IS NOT NULL
  AND set_config('unserved.holding_own', :'holding_own', false) IS NOT NULL AND set_config('unserved.batch_rows', :'batch_rows', false) IS NOT NULL
  AND set_config('unserved.pause_seconds', :'pause_seconds', false) IS NOT NULL AND set_config('unserved.max_batches', :'max_batches', false) IS NOT NULL
  AND set_config('unserved.from_generation', :'from_generation', false) IS NOT NULL AS u_configured \gset
DO $$
DECLARE
  clearable constant text := current_setting('unserved.clearable');
  -- `holding` for the chunks of one generation ($1).
  holding constant text := 'WITH holding AS MATERIALIZED (' || current_setting('unserved.holding_segments') || ' WHERE m.origin = $1 UNION ALL '
    || current_setting('unserved.holding_own') || ' WHERE s.published = $1)';
  -- The most that a transaction of the loop which locks ch_chunks may take: transaction_timeout, which the loop sets
  -- for that transaction alone (set_config(..., true), as SET LOCAL does), when the transaction asks for the table.
  bound constant text := '60s';
  batch_rows constant integer := current_setting('unserved.batch_rows')::integer;
  pause_seconds constant double precision := current_setting('unserved.pause_seconds')::double precision;
  -- NULL: no limit.
  max_batches constant integer := nullif(current_setting('unserved.max_batches'), '')::integer;
  -- One statement of a generation ($1), after the chunk ($2, $3) of the statement before it (NULL: from the
  -- generation's first chunk), of at most $4 chunks: the chunks it found, the chunks it cleared, and the last chunk
  -- it found; no row when it found none.
  clear constant text := holding || ', batch AS MATERIALIZED (SELECT ch.ctid, ch.ordinal, ch.id FROM ch_chunks ch'
    || ' WHERE ch.generation = $1 AND ($2::integer IS NULL OR (ch.ordinal, ch.id) > ($2, $3)) AND ' || clearable
    || ' ORDER BY ch.ordinal, ch.id LIMIT $4 FOR NO KEY UPDATE OF ch SKIP LOCKED),'
    || ' cleared AS (UPDATE ch_chunks ch SET embedding = NULL FROM batch b WHERE ch.ctid = b.ctid RETURNING 1)'
    || ' SELECT (SELECT count(*) FROM batch), (SELECT count(*) FROM cleared), b.ordinal, b.id FROM batch b ORDER BY b.ordinal DESC, b.id DESC LIMIT 1';
  -- The clearable chunks that a generation ($1) still has.
  remaining constant text := holding || ' SELECT count(*) FROM ch_chunks ch WHERE ch.generation = $1 AND ' || clearable;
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
      PERFORM set_config('transaction_timeout', bound, true);
      -- ch_chunks before the tables that `holding` reads: beside a start the transaction waits here, holding no table.
      LOCK TABLE ch_chunks IN ROW EXCLUSIVE MODE;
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
    PERFORM set_config('transaction_timeout', bound, true);
    LOCK TABLE ch_chunks IN ACCESS SHARE MODE;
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
