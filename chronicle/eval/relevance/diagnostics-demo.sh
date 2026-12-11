#!/usr/bin/env bash
# On demand (not part of verify, and not a test suite): the two documented steps of the retrieval diagnostics
# (SEARCH-DIAGNOSTICS.md), end to end on a local test database, and the refusals of their checks.
#
# It makes an owned PostgreSQL cluster under /tmp (as chronicle/scripts/test-postgres.sh makes one), compiles the tool
# and DiagnosticsDemoCorpus.scala with the server (one sbt run of the root build, project chronicleServer), starts the
# schema under a declared embedding identity of 768 dimensions, publishes seven small sessions with given texts and
# given vectors through the archive's own publication (no model, no network), writes CONFIG, FIXTURE and REQUEST,
# runs SearchDiagnostics, runs search_diagnostics_report.py on each capture, and stops and removes the cluster. Copies
# of the database with one thing changed by SQL show what the tool's checks refuse; captures with one value changed
# show what the report's checks refuse. The last step takes the block of SEARCH-DIAGNOSTICS.md, "Build and run", out
# of that file and runs it as it stands. The corpus program is for an empty database: given the one it has just
# filled, it must refuse before it starts or writes anything, which is shown too.
#
# Every line `ok - ...` is an observation that is what this tree's document says; `DIFFERS - ...` is one that is not,
# and the script then exits 1 after its last step. `by hand:` lines are the same comparison made by SQL or on the
# capture, since the tool names a refusal by its code alone. About a minute once the tree is compiled (2026-12).
# From the repository root:
#
#   nix develop .#chronicle --command bash chronicle/eval/relevance/diagnostics-demo.sh [NEW_OUTPUT_DIRECTORY]
#
# NEW_OUTPUT_DIRECTORY (optional, must not exist) receives the inputs, captures, reports and logs. The cluster lives in
# a new directory under DIAGNOSTICS_DEMO_ROOT (default /tmp), which must be /tmp or below it: any other place is
# refused before anything is made. Nothing here is relevance evidence: the corpus is seven synthetic sessions.
set -euo pipefail
: "${POSTGRES_HOME:?run inside nix develop .#chronicle (PostgreSQL 18 with pgvector)}"
: "${SBT_LAUNCH_JAR:?run inside nix develop .#chronicle (the pinned sbt launcher)}"
here=$(cd "$(dirname "$0")" && pwd)
repo=$(cd "$here/../../.." && pwd)
kept=${1:-}
if [[ -n "$kept" && -e "$kept" ]]; then echo "refused: the output directory $kept exists" >&2; exit 2; fi
root=$(realpath -e "${DIAGNOSTICS_DEMO_ROOT:-/tmp}")
case "$root/" in
  /tmp/*) ;;
  *) echo "refused: the cluster directory must be under /tmp, not $root" >&2; exit 2 ;;
esac
work=$(mktemp -d "$root/chronicle-diagnostics-demo.XXXXXX")
run="$work/run"
mkdir "$run"
finish() {
  status=$?
  if [[ -f "$work/pg/postmaster.pid" ]]; then "$POSTGRES_HOME/bin/pg_ctl" -D "$work/pg" -m immediate -w stop >/dev/null 2>&1 || true; fi
  if [[ -n "$kept" ]]; then
    rm -rf "$run/database-password" "$run/user-password-hash" "$run/model-credential" "$run/classpath" "$run/classpath.d"
    cp -r "$run" "$kept" && echo "outputs: $kept"
  fi
  rm -rf "$work"
  exit "$status"
}
trap finish EXIT
trap 'exit 130' INT TERM

# ---- the owned cluster ----
port=$(python3 -c 'import socket
s=socket.socket(); s.bind(("127.0.0.1",0)); print(s.getsockname()[1])')
password=chronicle-test-password
printf '%s\n' "$password" > "$run/database-password"
chmod 600 "$run/database-password"
"$POSTGRES_HOME/bin/initdb" -D "$work/pg" -U postgres -A scram-sha-256 --pwfile="$run/database-password" --no-locale --encoding=UTF8 >"$run/initdb.log"
# No autovacuum: this script is the cluster's only writer, so that an unchanged next transaction id means that nothing wrote.
"$POSTGRES_HOME/bin/pg_ctl" -D "$work/pg" -l "$run/postgres.log" -o "-h 127.0.0.1 -p $port -k $work -c fsync=off -c synchronous_commit=off -c full_page_writes=off -c autovacuum=off" -w start >/dev/null
sql() { PGPASSWORD=$password "$POSTGRES_HOME/bin/psql" -X -q -A -t -v ON_ERROR_STOP=1 -h "$work" -p "$port" -U postgres -d "$1" -c "$2"; }
template=diagnostics_demo
sql postgres "CREATE DATABASE $template"
sql "$template" 'CREATE EXTENSION vector; CREATE EXTENSION pg_trgm'

# ---- helpers on the files: the configurations, and the same comparisons by hand on a capture ----
cat > "$work/helper.py" <<'PY'
import copy, json, sys
from pathlib import Path

def config(run, port, *databases):
    run = Path(run)
    (run / 'model-credential').write_text('')
    # No password verifies against this hash: nobody signs in to the demonstration's database.
    (run / 'user-password-hash').write_text('pbkdf2-sha256$600000$AAAAAAAAAAAAAAAAAAAAAA==$AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=')
    model = {'endpoint': 'http://127.0.0.1:1/unused', 'revision': 'diagnostics-demo-1', 'credentialFile': str(run / 'model-credential'),
             'timeoutSeconds': 1, 'maxResponseBytes': 65536}
    for database in databases:
        value = {
            'listenHost': '127.0.0.1', 'listenPort': 8448, 'allowedOrigin': 'http://127.0.0.1:8448', 'secureCookies': False, 'allowInsecureHttp': False,
            'jdbcUrl': f'jdbc:postgresql://127.0.0.1:{port}/{database}', 'databaseUser': 'postgres', 'databasePasswordFile': str(run / 'database-password'),
            'databaseLimits': {'maxConnections': 8, 'maxQueued': 32, 'queueTimeoutMs': 5000, 'connectTimeoutMs': 5000, 'statementTimeoutMs': 30000,
                               'lockTimeoutMs': 35000, 'idleTransactionTimeoutMs': 60000, 'socketTimeoutMs': 35000},
            'users': [{'id': 'a', 'login': 'a', 'passwordHashFile': str(run / 'user-password-hash'), 'enabled': True, 'admin': True}],
            'staticTokens': [], 'maxBodyBytes': 8388608, 'maxFiles': 16, 'maxFileBytes': 4194304, 'maxMessages': 10000, 'sessionTtlSeconds': 2592000,
            'indexing': {'annotationSessions': 4, 'embeddingRequests': 8, 'embeddingBatchSize': 16, 'annotationContinuations': False},
            'annotation': dict(model, model='diagnostics-demo-annotation',
                               requestPolicy={'identity': 'strict-json-schema:responseTokens2048', 'responseTokens': 2048, 'body': {}}),
            # A declared identity of 768 dimensions (the tool takes no other): no model is behind it.
            'embedding': dict(model, model='diagnostics-demo-embedding', dimensions=768, sendDimensions=False, queryPrefix='query: ', documentPrefix='passage: ')}
        (run / f'config-{database}.json').write_text(json.dumps(value, indent=1) + '\n')

def loaded(run, capture, case):
    corpus = json.loads((Path(run) / 'corpus.json').read_text())
    pieces = {piece['id']: dict(piece, sessionId=document['sessionId']) for document in corpus['documents'] for piece in document['pieces']}
    found = [value for value in json.loads(Path(capture).read_text())['cases'] if value['caseId'] == case]
    return pieces, found[0]

def lex(run, capture, case, text):
    """The two observations of one piece's lexical credit."""
    pieces, value = loaded(run, capture, case)
    chunk = [key for key, piece in pieces.items() if piece['text'] == text][0]
    side = {name: [row['lex'] for row in value[name] if row['id'] == chunk] for name in ('exhaustive', 'production')}
    print(f"exhaustive lex {side['exhaustive'][0]}, production lex {side['production'][0] if side['production'] else 'no row'}")

def credits(run, capture, case):
    """How many rows of each array have a lexical credit."""
    _, value = loaded(run, capture, case)
    print(', '.join(f"{name}: {sum(row['lex'] > 0 for row in value[name])} of {len(value[name])} rows with lex above 0" for name in ('exhaustive', 'production')))

def ties(run, capture, case):
    """The order of the rows of lex 0 by their captured lexical rank: the product's order of equal values, or the chunk ids'."""
    pieces, value = loaded(run, capture, case)
    answers = []
    for name in ('exhaustive', 'production'):
        rows = sorted((row for row in value[name] if row['lex'] == 0), key=lambda row: row['lr'])
        captured = [row['id'] for row in rows]
        product = sorted(captured, key=lambda chunk: (pieces[chunk]['sessionId'], pieces[chunk]['ordinal'], chunk))
        order = {(True, False): 'session_id,ordinal,id', (False, True): 'id', (True, True): 'both orders', (False, False): 'neither order'}[(captured == product, captured == sorted(captured))]
        ordinal = 'present' if rows and all('ordinal' in row for row in rows) else 'absent'
        answers.append(f"{name}: {len(rows)} rows of lex 0 ranked by {order}, key ordinal {ordinal}")
    print('; '.join(answers))

def filtered(run, case, project):
    """A copy of a case's request with one value changed: its search under a filter, the project `project`."""
    request = json.loads((Path(run) / f'request-{case}.json').read_text())
    request['cases'][0]['searchQuery']['filter']['project'] = project
    (Path(run) / f'request-{case}-filtered.json').write_text(json.dumps(request, separators=(',', ':')) + '\n')

def change(run, capture, case, kind, output):
    """A copy of a capture with one value changed."""
    pieces, _ = loaded(run, capture, case)
    whole = json.loads(Path(capture).read_text())
    value = [item for item in whole['cases'] if item['caseId'] == case][0]
    production = value['production']
    if kind == 'ranks':  # the lexical ranks of the first two rows of lex 0 exchanged
        first, second = sorted((row for row in production if row['lex'] == 0), key=lambda row: row['lr'])[:2]
        first['lr'], second['lr'] = second['lr'], first['lr']
    elif kind == 'ordinals':  # the ordinals of the two pieces of the session that has two pieces of one vector exchanged, in both arrays
        pair = [key for key, piece in pieces.items() if piece['text'].startswith('meeting agenda')]
        for name in ('exhaustive', 'production'):
            first, second = [row for row in value[name] if row['id'] in pair]
            first['ordinal'], second['ordinal'] = second['ordinal'], first['ordinal']
    elif kind == 'credit-removed':  # the credit of the candidate of the first lexical rank taken away
        min(production, key=lambda row: row['lr'])['lex'] = 0
    elif kind == 'credit-added':  # the candidate of the last lexical rank given a credit
        max(production, key=lambda row: row['lr'])['lex'] = 0.1
    else:
        raise ValueError(kind)
    Path(output).write_text(json.dumps(whole) + '\n')

def verdicts(report):
    for case in json.loads(Path(report).read_text())['cases']:
        recall = {name: case['metrics'][name]['recallAt1'] for name in ('exhaustiveFullCosine', 'productionActualUnionFormula')}
        print(f"  {case['caseId']} {case['mode']}: corpusChunks {case['corpusChunks']}, annChunks {case['annChunks']}, lexicalChunks {case['lexicalChunks']}, "
              f"unionChunks {case['unionChunks']}, formulaVerified {case['formulaVerified']}, recallAt1 exhaustive {recall['exhaustiveFullCosine']} "
              f"production {recall['productionActualUnionFormula']}, first by the production formula {case['layers']['productionActualUnionFormula'][0]['documentId']}")

if __name__ == '__main__':
    globals()[sys.argv[1]](*sys.argv[2:])
PY
helper() { python3 "$work/helper.py" "$@"; }

# ---- the corpus and the inputs: one compile of the server with the tool and the corpus program ----
copies=(old_document words_emptied words_missing search_vector before_045)
helper config "$run" "$port" "$template" "${copies[@]/#/${template}_}"
echo "== compiling the server with SearchDiagnostics.scala and DiagnosticsDemoCorpus.scala, publishing the corpus (log: sbt-corpus.log)"
"$repo/chronicle/scripts/sbt.sh" \
  'set Compile / unmanagedSources ++= Seq(baseDirectory.value / "eval/relevance/SearchDiagnostics.scala", baseDirectory.value / "eval/relevance/DiagnosticsDemoCorpus.scala")' \
  'Compile / compile' \
  "runMain chronicle.DiagnosticsDemoCorpus \"$run/config-$template.json\" \"$run\"" </dev/null >"$run/sbt-corpus.log" 2>&1 \
  || { echo "the compile or the corpus failed; the end of its log:" >&2; tail -n 40 "$run/sbt-corpus.log" >&2; exit 1; }
classpath=$(<"$run/classpath")
echo "corpus: $(sql "$template" "SELECT count(DISTINCT s.id)||' published sessions, '||count(*)||' pieces, '||count(list.id)||' word lists, '||count(*) FILTER(WHERE live.document IS NOT NULL)||' search rows with a value in the old document column' FROM ch_sources s JOIN ch_chunks ch ON ch.generation=s.published JOIN ch_search_chunks live ON live.id=ch.id LEFT JOIN ch_search_words list ON list.id=ch.id")"

# ---- copies of the database with one thing changed ----
piece() { printf "(SELECT id FROM ch_chunks WHERE value->>'text'='%s')" "$1"; }
unmatched='a narrow tunnel under the hill'  # no case's text matches this piece
for copy in "${copies[@]}"; do sql postgres "CREATE DATABASE ${template}_$copy TEMPLATE $template"; done
# What a release before migration 043 wrote into the old columns (PassageStorage.writePieces and writeSearchRows of 2b08e6d3b^).
sql "${template}_old_document" "UPDATE ch_chunks SET document=to_tsvector('english',(value->>'text')||' '||(value->>'summary')||' '||array_to_string(ARRAY(SELECT jsonb_array_elements_text(value->'tags')),' '));
  UPDATE ch_search_chunks live SET document=ch.document FROM ch_chunks ch WHERE ch.id=live.id"
sql "${template}_words_emptied" "UPDATE ch_search_words SET words=''::tsvector WHERE id=$(piece "$unmatched")"
sql "${template}_words_missing" "DELETE FROM ch_search_words WHERE id=$(piece "$unmatched")"
# What migration 045 adds, taken away: the database of a release that has migration 044 and not 045 (the index of the
# rows that are not marked, the column of the marks, the ledger's row).
sql "${template}_before_045" "DROP INDEX ch_revision_info_project; ALTER TABLE ch_revision_info DROP COLUMN superseded; DELETE FROM ch_schema_migrations WHERE version=45"
sql "${template}_search_vector" "UPDATE ch_search_chunks SET embedding=(SELECT array_agg(CASE WHEN axis=3 THEN 1 ELSE 0 END ORDER BY axis)::vector FROM generate_series(1,768) axis) WHERE id=$(piece "$unmatched")"

# ---- the two steps and their outcomes ----
checks=0
differing=0
verdict() {  # LABEL EXPECTED OBSERVED
  checks=$((checks + 1))
  if [[ "$2" == "$3" ]]; then echo "ok - $1: $3"; else echo "DIFFERS - $1: expected '$2', observed '$3'"; differing=$((differing + 1)); fi
}
byhand() { echo "    by hand: $*"; }
tool() {  # NAME DATABASE REQUEST: the tool on a copy of the database; sets `outcome`
  local status=0
  java -cp "$classpath" chronicle.SearchDiagnostics "$run/config-$2.json" "$run/request-$3.json" "$run/capture-$1.json" "$run/fixture.json" >"$run/tool-$1.log" 2>&1 || status=$?
  if (( status == 0 )) && [[ -s "$run/capture-$1.json" ]]; then outcome='capture'
  else outcome="refused $(sed -n 's/^search-diagnostics failed: //p' "$run/tool-$1.log" | tail -n 1) (exit $status)"; fi
}
report() {  # NAME [CAPTURE]: the report step on a capture; sets `outcome`
  local status=0
  python3 "$here/search_diagnostics_report.py" --capture "${2:-$run/capture-$1.json}" --fixture "$run/fixture.json" --output "$run/report-$1.json" >"$run/report-$1.log" 2>&1 || status=$?
  if (( status == 0 )) && [[ -s "$run/report-$1.json" ]]; then outcome='report'
  else outcome="refused $(sed -n 's/^ValueError: //p' "$run/report-$1.log" | tail -n 1) (exit $status)"; fi
}
lists_differing() { sql "$1" "SELECT count(*) FROM ch_chunks ch LEFT JOIN ch_search_words list ON list.id=ch.id WHERE list.id IS NULL OR list.words<>ch_passage_words(ch.value)"; }
bound() { python3 -c 'import json,sys
print([case["bound"] for case in json.load(open(sys.argv[1]))["cases"] if case["caseId"]==sys.argv[2]][0])' "$run/corpus.json" "$1"; }

# ---- the corpus program is for an empty database: given the one it has just filled, it refuses before it starts anything ----
echo "== the corpus program on a database that is not empty"
# The migrations' ledger, every relation outside PostgreSQL's own schemas with its file and its columns, and the next
# transaction id of the cluster, which moves with any write.
state() { sql "$template" "SELECT (SELECT count(*)::text||' ledger rows '||md5(string_agg(version::text,',' ORDER BY version)) FROM ch_schema_migrations)
  ||'; '||(SELECT count(*)::text||' relations '||md5(string_agg(concat_ws(':',c.oid,n.nspname,c.relname,c.relkind,c.relfilenode),',' ORDER BY c.oid))
    FROM pg_class c JOIN pg_namespace n ON n.oid=c.relnamespace WHERE n.nspname NOT IN ('pg_catalog','information_schema') AND n.nspname !~ '^pg_(toast|temp)')
  ||'; '||(SELECT count(*)::text||' columns '||md5(string_agg(concat_ws(':',a.attrelid,a.attnum,a.attname,a.atttypid,a.attnotnull,a.attisdropped),',' ORDER BY a.attrelid,a.attnum))
    FROM pg_attribute a JOIN pg_class c ON c.oid=a.attrelid JOIN pg_namespace n ON n.oid=c.relnamespace WHERE n.nspname NOT IN ('pg_catalog','information_schema') AND n.nspname !~ '^pg_(toast|temp)')
  ||'; next transaction id '||pg_snapshot_xmax(pg_current_snapshot())::text"; }
before=$(state)
again=0
java -cp "$classpath" chronicle.DiagnosticsDemoCorpus "$run/config-$template.json" "$run/corpus-again" >"$run/corpus-again.log" 2>&1 || again=$?
after=$(state)
refusal=$(sed -n 's/^diagnostics-demo corpus failed: \([^:]*\):.*/\1/p' "$run/corpus-again.log" | tail -n 1)
if (( again != 0 )) && [[ ! -e "$run/corpus-again" ]]; then outcome="refused $refusal (exit $again)"; else outcome="ran (exit $again)"; fi
verdict "the corpus program given the database that the run above started and filled" 'refused demo-input (exit 1)' "$outcome"
verdict "that database's ledger, relations, columns and next transaction id after the call" "$before" "$after"

echo "== W1, the projection check: what a search reads"
tool plain "$template" q-plain
verdict "hybrid 'copper' on rows as this tree writes them" 'capture' "$outcome"
byhand "$(lists_differing "$template") pieces whose word list is missing or is not ch_passage_words(value)"
tool old-document "${template}_old_document" q-plain
verdict "hybrid 'copper' where the old document columns hold what an earlier release wrote (no search reads them)" 'capture' "$outcome"
byhand "$(sql "${template}_old_document" "SELECT count(*) FROM ch_search_chunks live JOIN ch_chunks ch ON ch.id=live.id WHERE live.document<>ch_passage_words(ch.value)") search rows whose old document column differs from ch_passage_words(value); $(lists_differing "${template}_old_document") pieces whose word list is missing or differs"
tool words-emptied "${template}_words_emptied" q-plain
verdict "hybrid 'copper' where one piece's word list is emptied" 'refused diagnostic-corpus (exit 1)' "$outcome"
byhand "$(lists_differing "${template}_words_emptied") pieces whose word list is missing or differs"
tool words-missing "${template}_words_missing" q-plain
verdict "hybrid 'copper' where one piece's word list is missing" 'refused diagnostic-corpus (exit 1)' "$outcome"
byhand "$(lists_differing "${template}_words_missing") pieces whose word list is missing or differs"
tool words-missing-semantic "${template}_words_missing" q-semantic
verdict "semantic 'harbor' where one piece's word list is missing (the semantic statement reads no list)" 'capture' "$outcome"
tool search-vector "${template}_search_vector" q-plain
verdict "hybrid 'copper' where one search row's vector is not its chunk's" 'refused diagnostic-corpus (exit 1)' "$outcome"
byhand "$(sql "${template}_search_vector" "SELECT count(*) FROM ch_search_chunks live JOIN ch_chunks ch ON ch.id=live.id WHERE live.embedding<>ch.embedding") search rows whose vector differs from their chunk's"

echo "== the database's release: the tool refuses at its start a database on which no server of this release has started"
# Under a filter the Hybrid statement of this release names the column of the marks, whatever rows the filter admits
# (here none: no session of the corpus has a project). The refusal is of the database and precedes every request.
helper filtered "$run" q-plain no-session-has-this-project
tool before-045 "${template}_before_045" q-plain-filtered
if [[ -e "$run/capture-before-045.json" ]]; then created='an output file was created'; else created='no output file was created'; fi
verdict "hybrid 'copper' under a filter where the database has migration 044 and not 045" 'refused diagnostic-database-before-045 (exit 1), no output file was created' "$outcome, $created"
byhand "$(sql "${template}_before_045" "SELECT (SELECT count(*) FROM pg_attribute WHERE attrelid='ch_revision_info'::regclass AND attname='superseded' AND NOT attisdropped)||' columns superseded of ch_revision_info, '||(SELECT count(*) FROM pg_attribute WHERE attrelid='ch_embedding_spaces'::regclass AND attname='vector_form' AND NOT attisdropped)||' columns vector_form of ch_embedding_spaces; the last row of the ledger is '||(SELECT max(version) FROM ch_schema_migrations)")"

echo "== W2, the typed text: the oracle's credit binds what the product binds"
dotted='update flake.lock and commit the change'
tool dotted "$template" q-dotted
verdict "hybrid 'flake.lock' (inner punctuation)" 'capture' "$outcome"
byhand "the piece's list against the typed text 'flake.lock': $(sql "$template" "SELECT CASE WHEN words @@ websearch_to_tsquery('english','flake.lock') THEN 'matches' ELSE 'no match' END FROM ch_search_words WHERE id=$(piece "$dotted")"); against the text the product binds, '$(bound q-dotted)': $(sql "$template" "SELECT CASE WHEN words @@ websearch_to_tsquery('english','$(bound q-dotted)') THEN 'matches, ts_rank_cd '||ts_rank_cd(words,websearch_to_tsquery('english','$(bound q-dotted)')) ELSE 'no match' END FROM ch_search_words WHERE id=$(piece "$dotted")")"
if [[ -s "$run/capture-dotted.json" ]]; then byhand "in the capture, that piece: $(helper lex "$run" "$run/capture-dotted.json" q-dotted "$dotted")"; fi

echo "== W3, semantic mode: the oracle's lexical observation is the product's, none"
tool semantic "$template" q-semantic
verdict "semantic 'harbor' (one word of a piece)" 'capture' "$outcome"
byhand "pieces whose list matches 'harbor': $(sql "$template" "SELECT count(*) FROM ch_search_words WHERE words @@ websearch_to_tsquery('english','harbor')")"
if [[ -s "$run/capture-semantic.json" ]]; then byhand "in the capture: $(helper credits "$run" "$run/capture-semantic.json" q-semantic)"; fi

echo "== P1, ties: equal values in the product's order (session_id, ordinal, id)"
# A changed capture is shown to the report step only where the report step takes the capture as the tool wrote it.
changed() {  # NAME CAPTURE CASE KIND LABEL
  helper change "$run" "$2" "$3" "$4" "$run/changed-$1.json"
  report "changed-$1" "$run/changed-$1.json"
  verdict "$5" 'refused captured union rank differs (exit 1)' "$outcome"
}
if [[ -s "$run/capture-plain.json" ]]; then
  byhand "in the capture of hybrid 'copper': $(helper ties "$run" "$run/capture-plain.json" q-plain)"
  report plain
  verdict "the report step on the capture of hybrid 'copper'" 'report' "$outcome"
  if [[ "$outcome" == report ]]; then
    changed ranks "$run/capture-plain.json" q-plain ranks "the report step where the lexical ranks of two rows of lex 0 are exchanged"
    changed credit-removed "$run/capture-plain.json" q-plain credit-removed "the report step where the first lexical rank's credit is taken away from its production row"
  fi
fi
if [[ -s "$run/capture-semantic.json" ]]; then
  report semantic
  verdict "the report step on the capture of semantic 'harbor' (a session's two pieces of one vector: the winner by ordinal)" 'report' "$outcome"
  if [[ "$outcome" == report ]]; then
    changed ordinals "$run/capture-semantic.json" q-semantic ordinals "the report step where the ordinals of a session's two pieces of one vector are exchanged"
    changed credit-added "$run/capture-semantic.json" q-semantic credit-added "the report step where a semantic production row is given a lexical credit"
  fi
fi

echo "== the documented block (SEARCH-DIAGNOSTICS.md, Build and run), taken from the document as it stands: every case in one request (logs: documented-block.log, sbt-documented.log)"
awk '/^<!-- diagnostics-demo.sh extracts the next block/ { armed = 1; next }
  armed && /^```bash$/ { inside = 1; next }
  inside && /^```$/ { exit }
  inside' "$here/SEARCH-DIAGNOSTICS.md" > "$run/documented-block.sh"
[[ -s "$run/documented-block.sh" ]] || { echo "the block was not found in SEARCH-DIAGNOSTICS.md" >&2; exit 1; }
documented=0
(
  cd "$repo"
  CONFIG="$run/config-$template.json" REQUEST="$run/request-all.json" FIXTURE="$run/fixture.json" \
    NEW_CAPTURE="$run/capture-all.json" NEW_REPORT="$run/report-all.json" LOG="$run/sbt-documented.log" \
    bash "$run/documented-block.sh"
) >"$run/documented-block.log" 2>&1 || documented=$?
if (( documented == 0 )) && [[ -s "$run/capture-all.json" && -s "$run/report-all.json" ]]; then
  verdict "both steps on the three cases, and the report step's unit tests" 'capture and report' 'capture and report'
  echo "  capture-all.json $(stat -c %s "$run/capture-all.json") bytes, report-all.json $(stat -c %s "$run/report-all.json") bytes; $(grep -E '^Ran [0-9]+ tests' "$run/documented-block.log" | tail -n 1), $(tail -n 1 "$run/documented-block.log")"
  helper verdicts "$run/report-all.json"
else
  verdict "both steps on the three cases, and the report step's unit tests" 'capture and report' "failed (exit $documented): $(sed 's/\x1b\[[0-9;]*m//g' "$run/sbt-documented.log" "$run/documented-block.log" 2>/dev/null | grep -E '^search-diagnostics failed: |^ValueError: |^FAILED' | tail -n 1)"
fi

echo "diagnostics-demo: $differing of $checks observations differ from what the document says"
(( differing == 0 ))
