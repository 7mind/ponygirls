#!/usr/bin/env bash
# Unit SV0, measurement M5, the part that needs several sessions: what PostgreSQL does where the specification's
# requirements SV.R1, SV.R5, SV.R6, SV.R18 and SV.R19 rest on its behaviour under concurrency. Scratch tables of
# synthetic rows in DATABASE; about a minute. Each check prints what was observed in one line. A vector row is keyed
# by the owner and the text's key; "the owner's lock" is the advisory lock of the specification's SV.R6, which a
# publication's batch holds shared for its transaction and an erasing unit takes exclusively.
# Inside `nix develop .#chronicle`, SV0_DIR set:   m5-concurrency.sh DATABASE
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd); db=$1
q() { "$here/cluster.sh" psql -d "$db" -At -v ON_ERROR_STOP=1 "$@"; }
key() { printf "sha256('%s')" "$1"; }
vec() { printf "(SELECT array_agg(%s + g * 0.001)::halfvec(8) FROM generate_series(1, 8) g)" "$1"; }
shared="SELECT pg_advisory_xact_lock_shared(hashtextextended('text-vectors:scratch:o', 0))"
exclusive="SELECT pg_advisory_xact_lock(hashtextextended('text-vectors:scratch:o', 0))"
erase="DELETE FROM c_vectors v WHERE v.owner = 'o' AND NOT EXISTS (SELECT 1 FROM c_pieces r WHERE r.owner = v.owner AND r.text_key = v.text_key)"
# What the statement $1 answers, which may name the session's start as :'t0' (a psql variable set just before it).
timed() { q <<SQL
SELECT clock_timestamp() AS t0 \\gset
$1
SQL
}
failure() { grep -o 'deadlock detected\|violates foreign key constraint\|could not serialize access[a-z ]*\|canceling statement due to lock timeout' "$1" | head -1; }
scratch=$(mktemp -d)
echo "# $(date -u +%Y-%m-%dT%H:%M:%SZ) m5-concurrency.sh on $db; load $(cut -d' ' -f1-3 /proc/loadavg)"
q >/dev/null 2>&1 <<SQL
DROP TABLE IF EXISTS c_log, c_pieces, c_chunks, c_vectors, c_default CASCADE;
CREATE TABLE c_vectors(owner text NOT NULL, text_key bytea NOT NULL, embedding halfvec(8) NOT NULL, PRIMARY KEY(owner, text_key));
CREATE INDEX c_vectors_hnsw ON c_vectors USING hnsw (embedding halfvec_cosine_ops);
CREATE TABLE c_chunks(id integer PRIMARY KEY);
CREATE TABLE c_pieces(chunk integer PRIMARY KEY REFERENCES c_chunks(id) ON DELETE CASCADE, owner text NOT NULL, text_key bytea NOT NULL, FOREIGN KEY(owner, text_key) REFERENCES c_vectors(owner, text_key));
CREATE TABLE c_log(kind text, text_key bytea);
CREATE OR REPLACE FUNCTION c_row() RETURNS trigger LANGUAGE plpgsql AS \$\$ BEGIN INSERT INTO c_log VALUES('row', OLD.text_key); RETURN NULL; END; \$\$;
CREATE OR REPLACE FUNCTION c_statement() RETURNS trigger LANGUAGE plpgsql AS \$\$ BEGIN INSERT INTO c_log SELECT 'statement', text_key FROM removed; RETURN NULL; END; \$\$;
CREATE TRIGGER c_pieces_row AFTER DELETE ON c_pieces FOR EACH ROW EXECUTE FUNCTION c_row();
CREATE TRIGGER c_pieces_statement AFTER DELETE ON c_pieces REFERENCING OLD TABLE AS removed FOR EACH STATEMENT EXECUTE FUNCTION c_statement();
INSERT INTO c_chunks SELECT g FROM generate_series(1, 40) g;
SQL
insert() { printf "INSERT INTO c_vectors VALUES('%s', %s, %s) ON CONFLICT (owner, text_key) DO NOTHING" "${3:-o}" "$(key "$1")" "$(vec "$2")"; }

# C1 (SV.R6): the insertion that does nothing on a conflict, beside an uncommitted insertion of its key by a batch of
# the same owner; and beside one of another owner, of the same text.
q -c "BEGIN" -c "$(insert a 1)" -c "SELECT pg_sleep(2)" -c "COMMIT" >/dev/null &
sleep 0.5
out=$(timed "WITH i AS ($(insert a 2) RETURNING 1) SELECT (SELECT count(*) FROM i), round(extract(epoch FROM clock_timestamp() - :'t0'::timestamptz)::numeric, 1);")
other=$(timed "WITH i AS ($(insert a 2 p) RETURNING 1) SELECT (SELECT count(*) FROM i), round(extract(epoch FROM clock_timestamp() - :'t0'::timestamptz)::numeric, 1);")
wait
echo "C1 a second insertion of a key that a batch of the same owner inserted and has not committed: rows inserted|seconds waited = $out; the row kept is the first's: $(q -c "SELECT embedding = $(vec 1) FROM c_vectors WHERE owner = 'o' AND text_key = $(key a)"). The same text of another owner, meanwhile: rows inserted|seconds waited = $other"

# C2 (SV.R6): two batches of one owner that insert two new keys, in opposite orders and in one order.
two() { q -c "BEGIN" -c "$shared" -c "$(insert "$1" 3)" -c "SELECT pg_sleep(1.5)" -c "$(insert "$2" 4)" -c "COMMIT" >/dev/null 2>"$3" && echo committed || echo "failed: $(failure "$3")"; }
two b c "$scratch/1" >"$scratch/r1" & sleep 0.5; two c b "$scratch/2" >"$scratch/r2" & wait
echo "C2 keys in opposite orders: first $(cat "$scratch/r1"); second $(cat "$scratch/r2")"
two d e "$scratch/3" >"$scratch/r3" & sleep 0.5; two d e "$scratch/4" >"$scratch/r4" & wait
echo "C2 keys in one order: first $(cat "$scratch/r3"); second $(cat "$scratch/r4")"

# C3 (the review's first finding): two batches and an erasure, keys A < B, A stored and not referred to.
# (a) The protocol as specified at bee3f6dbf: batch 1 inserts A and B (A is there: nothing; B new), then locks its keys
#     FOR KEY SHARE and inserts again what it does not find; the erasure locks A's row, SKIP LOCKED, and deletes it;
#     batch 2 inserts A and B in the same order.
q -c "$(insert A 1)" >/dev/null
{ q -c "BEGIN" -c "$(insert A 2)" -c "$(insert B 2)" -c "SELECT pg_sleep(3)" \
    -c "SELECT count(*) FROM (SELECT 1 FROM c_vectors WHERE owner = 'o' AND text_key IN ($(key A), $(key B)) ORDER BY text_key FOR KEY SHARE) l" \
    -c "$(insert A 2)" -c "INSERT INTO c_pieces VALUES(11, 'o', $(key A)), (12, 'o', $(key B))" -c "COMMIT" >/dev/null 2>"$scratch/b1" && echo committed || echo "failed: $(failure "$scratch/b1")"; } >"$scratch/rb1" &
sleep 1
q -c "BEGIN" -c "SELECT 1 FROM c_vectors WHERE owner = 'o' AND text_key = $(key A) FOR UPDATE SKIP LOCKED" -c "$erase AND v.text_key = $(key A)" -c "COMMIT" >/dev/null
sleep 1
{ q -c "BEGIN" -c "$(insert A 3)" -c "$(insert B 3)" \
    -c "SELECT count(*) FROM (SELECT 1 FROM c_vectors WHERE owner = 'o' AND text_key IN ($(key A), $(key B)) ORDER BY text_key FOR KEY SHARE) l" \
    -c "INSERT INTO c_pieces VALUES(13, 'o', $(key A)), (14, 'o', $(key B))" -c "COMMIT" >/dev/null 2>"$scratch/b2" && echo committed || echo "failed: $(failure "$scratch/b2")"; } >"$scratch/rb2" &
wait
echo "C3 the three transactions on the protocol of bee3f6dbf: batch 1 $(cat "$scratch/rb1"); batch 2 $(cat "$scratch/rb2")"
# (b) The same three on the protocol of SV.R6 and SV.R19 as amended: each batch holds the owner's lock shared from its
#     first statement, the erasing unit takes it exclusively. The unit asks while batch 1 is in flight, batch 2 asks
#     while the unit waits.
q -c "DELETE FROM c_pieces" -c "DELETE FROM c_vectors" -c "$(insert A 1)" >/dev/null
stamp() { printf "SELECT 'granted ' || round(extract(epoch FROM clock_timestamp() - '%s'::timestamptz)::numeric, 3)" "$t0"; }
t0=$(q -c "SELECT clock_timestamp()")
batch() { # $1: seconds held before the references; $2, $3: the chunks of the references; $4: where the result goes
  { q -c "BEGIN" -c "$shared" -c "$(stamp)" -c "$(insert A 2)" -c "$(insert B 2)" -c "SELECT pg_sleep($1)" \
      -c "INSERT INTO c_pieces VALUES($2, 'o', $(key A)), ($3, 'o', $(key B))" -c "COMMIT" 2>"$scratch/e$4" | grep granted || echo "failed: $(failure "$scratch/e$4")"; } >"$scratch/g$4"; }
batch 3 21 22 1 &
sleep 1
{ q -c "BEGIN" -c "SET LOCAL lock_timeout = '10s'" -c "$exclusive" -c "$(stamp)" -c "WITH e AS ($erase RETURNING 1) SELECT 'erased ' || count(*) FROM e" -c "COMMIT" 2>"$scratch/eu" | grep 'granted\|erased' | tr '\n' ' ' || echo "failed: $(failure "$scratch/eu")"; } >"$scratch/gu" &
sleep 1
batch 0 23 24 2 &
wait
echo "C3 the same three on the amended protocol, seconds from the start: batch 1 $(cat "$scratch/g1") (it holds 3 s); the unit, which asked at 1 s: $(cat "$scratch/gu"); batch 2, which asked at 2 s: $(cat "$scratch/g2"); vector rows|references at the end: $(q -c "SELECT (SELECT count(*) FROM c_vectors), (SELECT count(*) FROM c_pieces)")"

# C4 (SV.R19): the unit's own wait. A batch holds the owner's lock for 3 s; a unit that waits at most 1 s gives up;
# a batch that asked behind the waiting unit goes on when the unit has gone.
t0=$(q -c "SELECT clock_timestamp()")
q -c "BEGIN" -c "$shared" -c "SELECT pg_sleep(3)" -c "COMMIT" >/dev/null &
sleep 0.5
{ q -v VERBOSITY=verbose -c "BEGIN" -c "SET LOCAL lock_timeout = '1s'" -c "$exclusive" -c "COMMIT" >/dev/null 2>"$scratch/u4" && echo granted || echo "gave up: $(failure "$scratch/u4"), SQLSTATE $(grep -o 'ERROR:  [0-9A-Z]*' "$scratch/u4" | head -1 | cut -c9-)"; } >"$scratch/gu4" &
sleep 0.5
{ q -c "BEGIN" -c "$shared" -c "$(stamp)" -c "COMMIT" | grep granted; } >"$scratch/g4" &
wait
echo "C4 a unit that asks at 0.5 s and waits at most 1 s behind a batch that holds 3 s: $(cat "$scratch/gu4"); the batch that asked at 1 s, behind the unit: $(cat "$scratch/g4") s from the start"

# C5 (SV.R19, the last guard): a reference written without the owner's lock while a unit erases. The unit holds the
# lock and has deleted the row, not yet committed; the writer's reference waits for the row and is refused.
q -c "$(insert f 5)" >/dev/null
q -c "BEGIN" -c "$exclusive" -c "$erase AND v.text_key = $(key f)" -c "SELECT pg_sleep(2)" -c "COMMIT" >/dev/null &
sleep 0.5
out=$({ q -c "INSERT INTO c_pieces VALUES(31, 'o', $(key f))" 2>&1 >/dev/null || true; } | grep -o 'violates foreign key constraint' | head -1)
wait
echo "C5 a reference written without the owner's lock while a unit that has deleted the row has not committed: the writer: ${out:-inserted}; the vector row exists: $(q -c "SELECT count(*) FROM c_vectors WHERE text_key = $(key f)")"

# C6 (SV.R19, the isolation level): a reference committed, under the owner's lock, after a unit's transaction began
# and before the unit was granted the lock. At READ COMMITTED the unit's deleting statement has a snapshot of its own;
# at REPEATABLE READ it has the transaction's first.
unit() { # $1: the isolation level; $2: the key; $3: the chunk of the reference that commits meanwhile
  q -c "$(insert "$2" 5)" >/dev/null
  { q -c "BEGIN ISOLATION LEVEL $1" -c "SELECT count(*) FROM c_pieces" -c "SELECT pg_sleep(2)" -c "$exclusive" \
      -c "$erase AND v.text_key = $(key "$2")" -c "COMMIT" >/dev/null 2>"$scratch/unit" \
      && echo "the unit committed" || echo "the unit failed: $(failure "$scratch/unit")"; } >"$scratch/unit-result" &
  sleep 0.5; q -c "BEGIN" -c "$shared" -c "INSERT INTO c_pieces VALUES($3, 'o', $(key "$2"))" -c "COMMIT" >/dev/null; wait
  echo "C6 at $1, a reference committed after the unit's transaction began and before its lock: $(cat "$scratch/unit-result"); the vector row exists: $(q -c "SELECT count(*) FROM c_vectors WHERE text_key = $(key "$2")"); its references: $(q -c "SELECT count(*) FROM c_pieces WHERE text_key = $(key "$2")")"
}
unit "READ COMMITTED" g 32
unit "REPEATABLE READ" h 33

# C7 (SV.R6, the isolation level): a key committed by another batch after a batch's transaction began.
writer() { # $1: the isolation level; $2: the key
  { q -c "BEGIN ISOLATION LEVEL $1" -c "SELECT count(*) FROM c_pieces" -c "SELECT pg_sleep(2)" -c "$(insert "$2" 7)" \
      -c "INSERT INTO c_pieces VALUES($3, 'o', $(key "$2"))" -c "SELECT 'committed with its reference'" -c "COMMIT" 2>"$scratch/writer" | grep committed \
      || echo "failed: $(failure "$scratch/writer")"; } >"$scratch/writer-result" &
  sleep 0.5; q -c "$(insert "$2" 6)" >/dev/null; wait
  echo "C7 at $1, a key committed by another batch after the transaction began: the insertion that does nothing on a conflict, then the reference: $(cat "$scratch/writer-result")"
}
writer "READ COMMITTED" i 34
writer "REPEATABLE READ" j 35

# C8 (SV.R18, choice C4): references deleted by a foreign key's cascade, three chunks in one statement.
q -c "$(insert k 8)" -c "$(insert l 8)" -c "INSERT INTO c_pieces VALUES(3, 'o', $(key k)), (4, 'o', $(key k)), (5, 'o', $(key l))" -c "DELETE FROM c_log" -c "DELETE FROM c_chunks WHERE id IN (3, 4, 5)" >/dev/null
echo "C8 three references deleted by a cascade: keys logged by the row trigger|by the statement trigger with a transition table = $(q -c "SELECT count(*) FILTER (WHERE kind = 'row'), count(*) FILTER (WHERE kind = 'statement') FROM c_log")"

# C9 (SV.R5, item 4): the insertion of a reference locks the vector row (the foreign key) and writes no row version.
q -c "$(insert m 9)" >/dev/null
before=$(q -c "SELECT ctid, xmin FROM c_vectors WHERE text_key = $(key m)")
q -c "BEGIN" -c "$shared" -c "INSERT INTO c_pieces VALUES(36, 'o', $(key m))" -c "COMMIT" >/dev/null
after=$(q -c "SELECT ctid, xmin FROM c_vectors WHERE text_key = $(key m)")
echo "C9 a vector row's ctid|xmin before and after the insertion of a reference to it: $before and $after; rows updated in the table by everything above: $(q -c "SELECT pg_stat_force_next_flush()" -c "SELECT n_tup_upd + n_tup_hot_upd FROM pg_stat_user_tables WHERE relname = 'c_vectors'" | tail -1)"

# C10 (SV.R1): a column added with a constant default and a check writes no row.
q -c "CREATE TABLE c_default(id integer PRIMARY KEY)" -c "INSERT INTO c_default SELECT g FROM generate_series(1, 1000) g" >/dev/null
before=$(q -c "SELECT pg_relation_filenode('c_default'), count(DISTINCT xmin::text), pg_relation_size('c_default') FROM c_default")
q -c "ALTER TABLE c_default ADD COLUMN vector_form text NOT NULL DEFAULT 'piece' CHECK (vector_form IN ('piece', 'text'))" >/dev/null
after=$(q -c "SELECT pg_relation_filenode('c_default'), count(DISTINCT xmin::text), pg_relation_size('c_default') FROM c_default")
echo "C10 file|distinct xmin|bytes of a table before and after ADD COLUMN ... NOT NULL DEFAULT: $before and $after; every row reads $(q -c "SELECT string_agg(DISTINCT vector_form, ',') FROM c_default")"

# C11 (SV.R21, the review's third finding): the guarded DROP NOT NULL beside an open read of the table, a first
# application and a repeated one, under a lock timeout of 250 ms.
q -c "CREATE TABLE c_search(id integer PRIMARY KEY, embedding vector NOT NULL)" >/dev/null
guarded="DO \$\$ BEGIN IF EXISTS (SELECT 1 FROM pg_attribute WHERE attrelid = 'c_search'::regclass AND attname = 'embedding' AND attnotnull) THEN ALTER TABLE c_search ALTER COLUMN embedding DROP NOT NULL; END IF; END \$\$"
q -c "BEGIN" -c "SELECT count(*) FROM c_search" -c "SELECT pg_sleep(1.5)" -c "COMMIT" >/dev/null &
sleep 0.5
first=$({ q -c "SET lock_timeout = '250ms'" -c "$guarded" 2>&1 >/dev/null || true; } | grep -o 'canceling statement due to lock timeout' || echo "done without a wait")
wait
q -c "$guarded" >/dev/null
q -c "BEGIN" -c "SELECT count(*) FROM c_search" -c "SELECT pg_sleep(1.5)" -c "COMMIT" >/dev/null &
sleep 0.5
again=$({ q -c "SET lock_timeout = '250ms'" -c "$guarded" 2>&1 >/dev/null || true; } | grep -o 'canceling statement due to lock timeout' || echo "done without a wait")
wait
echo "C11 the guarded DROP NOT NULL beside an open read, lock timeout 250 ms: a first application: $first; a repeated application: $again"

# C12 (SV.R15, the review's sixth finding): what the 2-byte type takes.
c12() { { q -c "SELECT '[$1,1]'::vector::halfvec(2)" 2>&1 || true; } | grep -o 'out of range for type halfvec' || echo accepted; }
echo "C12 a component cast to the 2-byte type: 65504: $(c12 65504); 65519: $(c12 65519) (stored as $(q -c "SELECT ('[65519,1]'::vector::halfvec(2))::text")); 65520: $(c12 65520); 1e-8 becomes $(q -c "SELECT ('[1e-8,1]'::vector::halfvec(2))::text")"
rm -rf "$scratch"
q -c "DROP TABLE c_log, c_pieces, c_chunks, c_vectors, c_default, c_search CASCADE" -c "DROP FUNCTION c_row(), c_statement()" >/dev/null
echo "# $(date -u +%Y-%m-%dT%H:%M:%SZ) done; load $(cut -d' ' -f1-3 /proc/loadavg)"
