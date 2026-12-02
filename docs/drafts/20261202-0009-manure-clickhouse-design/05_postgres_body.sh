#!/usr/bin/env bash
# Experiment 05 of docs/drafts/20261202-0009-manure-clickhouse-design.md (not production code).
#
# How long the body of a unit of work holds Manure's root monitor on PostgreSQL today (section 1.3): the statements
# between the callback's entry and its return, which are those between BEGIN and COMMIT. Two units, as experiment 04 has
# them for the engine: a file request's (the metadata lock, the fingerprints, the artifact, a grant) and a chunk's (the
# lock, the fingerprints, the artifact, the file's receipts, a receipt, the artifact's row written again, the receipts).
# The texts are those of Metadata.scala and AccountSql.scala where a statement is a read; the chunk's writes stand in for
# `put`: one UPDATE that writes the whole row again, manifest included, without the catalogue's projections and without
# the index's statement. The tables are created from the service's own migrations 1, 3 and 5.
#
# The server is a PostgreSQL this script creates in a private directory and removes: no other is contacted. It listens
# on a socket in that directory only. Run from the repository root inside `nix develop .#chronicle`:
#   bash docs/drafts/20261202-0009-manure-clickhouse-design/05_postgres_body.sh
set -euo pipefail
resources=manure/backend/src/main/resources
root=$(mktemp -d "${TMPDIR:-/tmp}/ponygirls-owned-pg-md05-XXXXXX")
stop() { pg_ctl -D "$root/data" -m immediate stop >/dev/null 2>&1 || true; rm -rf "$root"; }
trap stop EXIT
initdb -D "$root/data" -A trust -U owner >/dev/null
pg_ctl -D "$root/data" -o "-c listen_addresses='' -k $root -c max_connections=24" -l "$root/log" -w start >/dev/null
export PGHOST=$root PGUSER=owner PGDATABASE=postgres
echo "server $(psql -Atc 'SHOW server_version'), fsync $(psql -Atc 'SHOW fsync'), data on $(df --output=fstype "$root" | tail -1); load $(cut -d' ' -f1-3 /proc/loadavg)"
psql -q -v ON_ERROR_STOP=1 -f $resources/001_metadata.sql -f $resources/003_catalogue.sql -f $resources/005_artifact_metadata.sql
psql -q -v ON_ERROR_STOP=1 <<'SQL'
CREATE TABLE ponygirls_account_users(id text PRIMARY KEY, identity text NOT NULL CHECK(identity ~ '^[0-9a-f]{64}$'), enabled boolean NOT NULL);
INSERT INTO ponygirls_account_users SELECT md5(i::text)||md5(i::text), md5(i::text)||md5('x'||i), true FROM generate_series(1,5) i;
INSERT INTO manure.artifacts(id,name,kind,visibility,created_by_user,created_by_token,created_at,created_at_s,state,total_bytes,file_count,
  reserved_bytes,last_activity_at,manifest_json,created_at_s_value,last_activity_at_value,name_match)
 SELECT convert_to(md5(i::text),'UTF8'),'name','dir','internal','user','token','2026-12-02T00:00:00Z',decode('41da4b8c00000000','hex'),
  convert_to(CASE WHEN i<=64 THEN 'uploading' ELSE 'ready' END,'UTF8'),1048576,1,1048576,decode('41da4b8c00000000','hex'),convert_to(repeat('m',2048),'UTF8'),
  1764633600,1764633600,'name' FROM generate_series(1,10000) i;
INSERT INTO manure.receipts SELECT convert_to(md5(i::text),'UTF8'),'file'::bytea,o*1048576,1048576,convert_to(repeat('0',64),'UTF8')
 FROM generate_series(1,64) i, generate_series(0,11) o;
INSERT INTO manure.content_grants SELECT convert_to(md5('g'||i),'UTF8'),convert_to(md5(i::text),'UTF8'),decode('41da4b8c00000000','hex'),
  decode('41da4b8c00000000','hex'),'user'::bytea,'token'::bytea,'digest'::bytea,NULL,1764720000,1764633600 FROM generate_series(1,10000) i;
ANALYZE;
SQL
echo "10000 artifacts (a manifest of 2 KiB and one grant each), 64 uploads of 12 receipts"
cat > "$root/file.sql" <<'SQL'
\set n random(1, 10000)
BEGIN;
SELECT pg_advisory_xact_lock(714159263);
SELECT * FROM ponygirls_account_users;
SELECT * FROM manure.artifacts WHERE id=convert_to(md5(CAST(:n AS text)),'UTF8') FOR UPDATE;
SELECT * FROM manure.content_grants WHERE grant_hash=convert_to(md5('g'||CAST(:n AS text)),'UTF8') FOR UPDATE;
COMMIT;
SQL
cat > "$root/chunk.sql" <<'SQL'
\set n random(1, 64)
\set o random(13, 2000000000)
BEGIN;
SELECT pg_advisory_xact_lock(714159263);
SELECT * FROM ponygirls_account_users;
SELECT * FROM manure.artifacts WHERE id=convert_to(md5(CAST(:n AS text)),'UTF8') FOR UPDATE;
SELECT * FROM manure.receipts WHERE artifact_id=convert_to(md5(CAST(:n AS text)),'UTF8') AND path='file' ORDER BY "offset";
INSERT INTO manure.receipts(artifact_id,path,"offset",length,sha256) VALUES(convert_to(md5(CAST(:n AS text)),'UTF8'),'file',:o,1048576,convert_to(repeat('0',64),'UTF8')) ON CONFLICT DO NOTHING;
UPDATE manure.artifacts SET last_activity_at_value=last_activity_at_value+1,manifest_json=manifest_json||'' WHERE id=convert_to(md5(CAST(:n AS text)),'UTF8');
SELECT * FROM manure.receipts WHERE artifact_id=convert_to(md5(CAST(:n AS text)),'UTF8') AND path='file' ORDER BY "offset";
COMMIT;
SQL
run() { # label, script, clients, transactions a client
  echo; echo "$1"
  pgbench -n -r -M extended -c "$3" -j "$3" -t "$4" -f "$root/$2" 2>&1 | grep -vE '^(pgbench|transaction type|scaling factor|query mode|number of threads|maximum number of tries|initial connection time|number of failed)'
}
run "A. a file request's unit, one client" file.sql 1 3000
run "B. a chunk's unit, one client" chunk.sql 1 1500
run "C. a file request's unit, 8 clients (the metadata lock admits one transaction at a time)" file.sql 8 1000
echo; echo "load at the end $(cut -d' ' -f1-3 /proc/loadavg)"
