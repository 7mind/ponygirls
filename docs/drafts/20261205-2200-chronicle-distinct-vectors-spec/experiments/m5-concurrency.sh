#!/usr/bin/env bash
# Unit SV0, measurement M5, the part that needs two sessions: what PostgreSQL does where the specification's
# requirements SV.R1, SV.R5, SV.R6, SV.R18 and SV.R19 are marked "inferred". Scratch tables of synthetic rows in
# DATABASE; seconds. Each check prints what was observed in one line. Inside `nix develop .#chronicle`, SV0_DIR set:
#   m5-concurrency.sh DATABASE
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd); db=$1
q() { "$here/cluster.sh" psql -d "$db" -At -v ON_ERROR_STOP=1 "$@"; }
key() { printf "sha256('%s')" "$1"; }
vec() { printf "(SELECT array_agg(%s + g * 0.001)::halfvec(8) FROM generate_series(1, 8) g)" "$1"; }
# What the statement $1 answers, which may name the session's start as :'t0' (a psql variable set just before it).
timed() { q <<SQL
SELECT clock_timestamp() AS t0 \gset
$1
SQL
}
echo "# $(date -u +%Y-%m-%dT%H:%M:%SZ) m5-concurrency.sh on $db; load $(cut -d' ' -f1-3 /proc/loadavg)"
q >/dev/null 2>&1 <<SQL
DROP TABLE IF EXISTS c_log, c_pieces, c_chunks, c_vectors, c_default CASCADE;
CREATE TABLE c_vectors(text_key bytea PRIMARY KEY, embedding halfvec(8) NOT NULL);
CREATE INDEX c_vectors_hnsw ON c_vectors USING hnsw (embedding halfvec_cosine_ops);
CREATE TABLE c_chunks(id integer PRIMARY KEY);
CREATE TABLE c_pieces(chunk integer PRIMARY KEY REFERENCES c_chunks(id) ON DELETE CASCADE, text_key bytea NOT NULL REFERENCES c_vectors(text_key));
CREATE TABLE c_log(kind text, text_key bytea);
CREATE OR REPLACE FUNCTION c_row() RETURNS trigger LANGUAGE plpgsql AS \$\$ BEGIN INSERT INTO c_log VALUES('row', OLD.text_key); RETURN NULL; END; \$\$;
CREATE OR REPLACE FUNCTION c_statement() RETURNS trigger LANGUAGE plpgsql AS \$\$ BEGIN INSERT INTO c_log SELECT 'statement', text_key FROM removed; RETURN NULL; END; \$\$;
CREATE TRIGGER c_pieces_row AFTER DELETE ON c_pieces FOR EACH ROW EXECUTE FUNCTION c_row();
CREATE TRIGGER c_pieces_statement AFTER DELETE ON c_pieces REFERENCING OLD TABLE AS removed FOR EACH STATEMENT EXECUTE FUNCTION c_statement();
INSERT INTO c_chunks SELECT g FROM generate_series(1, 20) g;
SQL

# C1 (SV.R6): INSERT ... ON CONFLICT DO NOTHING beside an uncommitted insertion of its key.
q -c "BEGIN" -c "INSERT INTO c_vectors VALUES($(key a), $(vec 1))" -c "SELECT pg_sleep(2)" -c "COMMIT" >/dev/null &
sleep 0.5
out=$(timed "WITH i AS (INSERT INTO c_vectors VALUES($(key a), $(vec 2)) ON CONFLICT (text_key) DO NOTHING RETURNING 1) SELECT (SELECT count(*) FROM i), round(extract(epoch FROM clock_timestamp() - :'t0'::timestamptz)::numeric, 1);")
wait
echo "C1 a second insertion of an uncommitted key, ON CONFLICT DO NOTHING: rows inserted|seconds waited = $out; the row kept is the first's: $(q -c "SELECT embedding = $(vec 1) FROM c_vectors WHERE text_key = $(key a)")"

# C2 (SV.R6): two transactions that insert two new keys, in opposite orders and in one order.
two() { q -c "BEGIN" -c "INSERT INTO c_vectors VALUES($(key "$1"), $(vec 3)) ON CONFLICT DO NOTHING" -c "SELECT pg_sleep(1.5)" -c "INSERT INTO c_vectors VALUES($(key "$2"), $(vec 4)) ON CONFLICT DO NOTHING" -c "COMMIT" >/dev/null 2>"$3" && echo committed || echo "failed: $(grep -o 'deadlock detected' "$3" | head -1)"; }
scratch=$(mktemp -d)
two b c "$scratch/1" >"$scratch/r1" & sleep 0.5; two c b "$scratch/2" >"$scratch/r2" & wait
echo "C2 keys in opposite orders: first $(cat "$scratch/r1"); second $(cat "$scratch/r2")"
two d e "$scratch/3" >"$scratch/r3" & sleep 0.5; two d e "$scratch/4" >"$scratch/r4" & wait
echo "C2 keys in one order: first $(cat "$scratch/r3"); second $(cat "$scratch/r4")"

# C3 (SV.R19, condition 2): an erasing unit's lock beside a writer that has inserted a reference and not committed.
q -c "BEGIN" -c "INSERT INTO c_pieces VALUES(1, $(key a))" -c "SELECT pg_sleep(2)" -c "COMMIT" >/dev/null &
sleep 0.5
out=$(timed "SELECT count(*), round(extract(epoch FROM clock_timestamp() - :'t0'::timestamptz)::numeric, 1) FROM (SELECT 1 FROM c_vectors WHERE text_key = $(key a) FOR UPDATE SKIP LOCKED) l;")
wait
echo "C3 FOR UPDATE SKIP LOCKED of a vector row to which an uncommitted reference exists: rows locked|seconds = $out"

# C4 (SV.R19, condition 3; SV.R6, statement 3): a unit holds a vector row's lock and erases it; a writer of the same
# text arrives meanwhile, once with its reference and once with SV.R6's lock.
erase() { q -c "BEGIN" -c "SELECT 1 FROM c_vectors WHERE text_key = $(key "$1") FOR UPDATE SKIP LOCKED" -c "SELECT pg_sleep(2)" -c "DELETE FROM c_vectors v WHERE text_key = $(key "$1") AND NOT EXISTS (SELECT 1 FROM c_pieces r WHERE r.text_key = v.text_key)" -c "COMMIT" >/dev/null; }
erase b & sleep 0.5
out=$(q -c "INSERT INTO c_pieces VALUES(2, $(key b))" 2>&1 >/dev/null | grep -o 'violates foreign key constraint' | head -1 || true)
wait
echo "C4 a reference inserted while a unit holds the row and then erases it: ${out:-inserted}; the vector row exists: $(q -c "SELECT count(*) FROM c_vectors WHERE text_key = $(key b)")"
erase c & sleep 0.5
out=$(timed "SELECT count(*), round(extract(epoch FROM clock_timestamp() - :'t0'::timestamptz)::numeric, 1) FROM (SELECT 1 FROM c_vectors WHERE text_key = $(key c) FOR KEY SHARE) l;")
wait
echo "C4 SV.R6's lock while a unit holds the row and then erases it: rows locked|seconds waited = $out (a writer then stores the vector again)"

# C5 (SV.R18, choice C4): references deleted by a foreign key's cascade, three chunks in one statement.
q -c "INSERT INTO c_pieces VALUES(3, $(key d)), (4, $(key d)), (5, $(key e))" -c "DELETE FROM c_log" -c "DELETE FROM c_chunks WHERE id IN (3, 4, 5)" >/dev/null
echo "C5 three references deleted by a cascade: keys logged by the row trigger|by the statement trigger with a transition table = $(q -c "SELECT count(*) FILTER (WHERE kind = 'row'), count(*) FILTER (WHERE kind = 'statement') FROM c_log")"

# C6 (SV.R5, item 4): a row lock on a vector row writes no row version, so no second index entry.
before=$(q -c "SELECT ctid, xmin FROM c_vectors WHERE text_key = $(key d)")
q -c "BEGIN" -c "SELECT 1 FROM c_vectors WHERE text_key = $(key d) FOR KEY SHARE" -c "INSERT INTO c_chunks VALUES(30)" -c "INSERT INTO c_pieces VALUES(30, $(key d))" -c "COMMIT" >/dev/null
after=$(q -c "SELECT ctid, xmin FROM c_vectors WHERE text_key = $(key d)")
echo "C6 a vector row's ctid|xmin before and after a key-share lock and a reference's insertion: $before and $after; rows updated in the table: $(q -c "SELECT pg_stat_force_next_flush()" -c "SELECT n_tup_upd + n_tup_hot_upd FROM pg_stat_user_tables WHERE relname = 'c_vectors'" | tail -1)"

# C7 (SV.R1): a column added with a constant default writes no row.
q -c "CREATE TABLE c_default(id integer PRIMARY KEY)" -c "INSERT INTO c_default SELECT g FROM generate_series(1, 1000) g" >/dev/null
before=$(q -c "SELECT pg_relation_filenode('c_default'), count(DISTINCT xmin::text), pg_relation_size('c_default') FROM c_default")
q -c "ALTER TABLE c_default ADD COLUMN vector_form text NOT NULL DEFAULT 'piece' CHECK (vector_form IN ('piece', 'text'))" >/dev/null
after=$(q -c "SELECT pg_relation_filenode('c_default'), count(DISTINCT xmin::text), pg_relation_size('c_default') FROM c_default")
echo "C7 file|distinct xmin|bytes of a table before and after ADD COLUMN ... NOT NULL DEFAULT: $before and $after; every row reads $(q -c "SELECT string_agg(DISTINCT vector_form, ',') FROM c_default")"

# C8 (SV.R19, condition 3): a reference committed after an erasing unit's transaction began and before the unit
# locked the vector row. At READ COMMITTED the unit's second statement has a snapshot of its own; at REPEATABLE READ
# it has the transaction's.
unit() { # $1: the isolation level; $2: the key; $3: the chunk of the reference that commits meanwhile
  q -c "INSERT INTO c_vectors VALUES($(key "$2"), $(vec 5)) ON CONFLICT DO NOTHING" >/dev/null
  { q -c "BEGIN ISOLATION LEVEL $1" -c "SELECT count(*) FROM c_pieces" -c "SELECT pg_sleep(2)" \
      -c "SELECT 1 FROM c_vectors WHERE text_key = $(key "$2") FOR UPDATE SKIP LOCKED" \
      -c "DELETE FROM c_vectors v WHERE text_key = $(key "$2") AND NOT EXISTS (SELECT 1 FROM c_pieces r WHERE r.text_key = v.text_key)" -c "COMMIT" >/dev/null 2>"$scratch/unit" \
      && echo "the unit committed" || echo "the unit failed: $(grep -o 'violates foreign key constraint\|could not serialize access[a-z ]*' "$scratch/unit" | head -1)"; } >"$scratch/unit-result" &
  sleep 0.5; q -c "INSERT INTO c_pieces VALUES($3, $(key "$2"))" >/dev/null; wait
  echo "C8 at $1, a reference committed between the unit's first statement and its lock: $(cat "$scratch/unit-result"); the vector row exists: $(q -c "SELECT count(*) FROM c_vectors WHERE text_key = $(key "$2")"); its references: $(q -c "SELECT count(*) FROM c_pieces WHERE text_key = $(key "$2")")"
}
unit "READ COMMITTED" f 6
unit "REPEATABLE READ" g 7

# C9 (SV.R6, statements 2 and 3): a key committed by another writer after a writer's transaction began.
writer() { # $1: the isolation level; $2: the key
  { q -c "BEGIN ISOLATION LEVEL $1" -c "SELECT count(*) FROM c_pieces" -c "SELECT pg_sleep(2)" \
      -c "INSERT INTO c_vectors VALUES($(key "$2"), $(vec 7)) ON CONFLICT (text_key) DO NOTHING" \
      -c "SELECT 'locked ' || count(*) FROM (SELECT 1 FROM c_vectors WHERE text_key = $(key "$2") FOR KEY SHARE) l" -c "COMMIT" 2>"$scratch/writer" | grep locked \
      || echo "failed: $(grep -o 'could not serialize access[a-z ]*' "$scratch/writer" | head -1)"; } >"$scratch/writer-result" &
  sleep 0.5; q -c "INSERT INTO c_vectors VALUES($(key "$2"), $(vec 6))" >/dev/null; wait
  echo "C9 at $1, a key committed by another writer after the transaction began: the insertion that does nothing on a conflict, then SV.R6's lock: $(cat "$scratch/writer-result")"
}
writer "READ COMMITTED" h
writer "REPEATABLE READ" i
rm -rf "$scratch"
q -c "DROP TABLE c_log, c_pieces, c_chunks, c_vectors, c_default CASCADE" -c "DROP FUNCTION c_row(), c_statement()" >/dev/null
echo "# $(date -u +%Y-%m-%dT%H:%M:%SZ) done; load $(cut -d' ' -f1-3 /proc/loadavg)"
