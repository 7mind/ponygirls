#!/usr/bin/env bash
# Rollback rehearsal against the release deployed before this one, on demand: "the previous release, this release, and
# back". Can the release that is deployed today be started again after this tree's has run? On one owned database the
# servers run serve-standby one after the other, on one port. This rehearses the JSON → compact UEBA cutover:
# each server uses its own client. Cross-protocol calls must fail; a carried sign-in is checked with the matching
# client over the other release's unchanged state directory.
#   1  the previous server on the new database: a synthetic session A is sent (POST /api/ingest with the configured
#      token) and read back exactly through the previous CLI; token 1 is issued;
#   2  this tree's server on the same database (the upgrade): both sessions read A exactly and token 1 is accepted; session B
#      is sent and token 2 issued (rpc MintToken with a request id) through this release. The way back must still be
#      open: where migration 044 is of the difference no embedding space of the form `text` is registered, and where 040
#      is no start retargeted. A row there ends the run `closed`: the texts close the way back. A previous release that
#      has the gate of the stored form is then started once more, for the refusal that the texts give of it; one that
#      has none is not started, as the texts say. Whether it has the gate is read from its source at PREVIOUS_REV (the
#      sentence of that refusal, under chronicle/server/src/main) and from no migration number;
#   3  the previous server on the upgraded database with no way back applied: refused with the texts' line, leaving
#      nothing, where a migration of the difference says so; otherwise it starts;
#   4  the ways back that the difference requires, the newest first, each as docs/operations.md gives it (the preflight,
#      then the apply with the confirmation that it names);
#   5  the previous server again: A and B (which this release wrote) read exactly through the previous CLI. Tokens 1 and
#      2 are accepted as bearer credentials: asserted for every pair, from the contract. They are listed as the text
#      of migration 035 says they come back (the creation times; token 2's id, name and scopes, not revoked): asserted
#      where 035 is of the difference, recorded elsewhere. Token 2 is revoked through the previous CLI. The sign-in
#      of this tree's CLI is tried too (recorded);
#   6  this tree's server again: A and B read exactly. Token 2 is listed revoked and token 1 is accepted: asserted for
#      every pair, from the contract. That the revoked token 2 is refused as a bearer credential, and token 1's
#      creation time, are of the text of migration 035 alone: asserted where 035 is of the difference, recorded
#      elsewhere.
# The difference is the migrations that this tree has and PREVIOUS_REV lacks. The script reads that commit's
# chronicle/migrations/ and its chronicle/config.example.json from git and writes the previous server's configuration
# from that example: each release gets its configuration in its own shape. The table WAYS_BACK below says, a line a
# migration, which way back the difference requires, with the section of docs/operations.md it is from. A migration of
# the difference without a line and without a down- script is taken as needing none, and is printed; one with a down-
# script and no line is not covered (its section was not read for this script).
# Every expectation is from the operator texts (docs/operations.md, CONTRACT.md). A line that they speak of for this
# difference is asserted (`ok - …`); where they are silent the script prints what happened (`recorded - …`) and asserts
# nothing. A step that does not go as the texts say is a failure to be read: no line is changed to fit it.
# Exit status: 0, the way back was open and every step went as the texts say; 3, `closed`: the texts close the way back,
# and the previous release's refusal, where they give one, was as they say; anything else is a failure.
#   2  the script itself refuses the run or does not cover it, and says so in one line before any server is started.
#      From the program, `refused - …` or `not covered - …`: PONYGIRLS_OWNED_FIXTURE_ROOT is no directory or has not
#      the wrapper's marker; the database's password file is not there or is not under that root; the database's URL
#      is no loopback one; PREVIOUS_REV is no full id of a commit of this repository, git cannot read its migrations,
#      its example or its source, or it has a migration which this tree lacks; a migration of the difference has a
#      down- script and no line in the table below; model-change where this tree's example declares no
#      `embedding.revision`; EARLIER_SPACE against the rule below; same-model with two declared identities. From the
#      shell, its line for a value of REHEARSED_UPGRADE that is neither of the two, and for no psql or no git;
#   1  an assertion failed (the line that it would have printed, as an AssertionError), or the program ended in an
#      error of its own.
# Three wrong inputs do not end with 2. A required variable that is not set, or is empty, ends the shell before the
# program, with the variable's line and the shell's own status (1 from the bash that this was run with). An
# executable's path that does not exist ends the program with Python's error, status 1. So does the wrapper's
# PONYGIRLS_TEST_DATABASE_CHRONICLE where it is not set or is not the wrapper's JSON. A signal (TERM, HUP, INT) ends
# the run with 128 plus its number.
#
# REHEARSED_UPGRADE says which upgrade step 2 is. It has no default:
#   same-model    this release keeps the embedding identity of the previous one. The way back is expected open, and the
#                 run goes on to step 6. Where the two configurations declare different embedding identities the run
#                 is refused before step 1 (exit 2): that is a change of the model. Asserted after every start from
#                 step 2 on: the database records as many retargetings as before that start;
#   model-change  this release's first start changes the embedding model. This server's configuration declares another
#                 embedding identity than the previous server's at step 1: the script gives the `revision` of the
#                 example's `embedding` block a suffix and changes nothing else. Of the seven values that an embedding
#                 space is (the model, its revision, the dimensions, whether they are sent, the two prefixes, the
#                 normalization: ponygirls.retrieval.EmbeddingSpace) the revision is the one that names other vectors
#                 of the same shape, so the two servers differ in no width, no index of other dimensions and no request.
#                 Such a start registers the new space in the form `text` and retargets the owners. What the texts say
#                 of the way back then depends on the previous release. Where it is a release before migration 044
#                 (or, for the retargeting, before 040) they close the way back, and the expected end is `closed`,
#                 exit 3: the texts' answer, and no failure. Where it has those migrations too they close nothing:
#                 the previous server's first start under its own identity, at step 3, is a return to the earlier
#                 model and retargets the owners back, its start at step 5 finds them there, the run goes on to step
#                 6, where this release's start changes the model once more, and the expected end is `passed`.
#                 Asserted after every start from step 2 on: the owner's target is the embedding space of the server
#                 that started, in that space's stored form (`text` for the changed space; for the earlier one the
#                 form it was registered in, which EARLIER_SPACE states), and the database records one retargeting
#                 more than before the start where the owner's target was the other space, and as many where it was
#                 this one.
# The rehearsal of a rollout takes `same-model` for a release that keeps the model, and `model-change` for the release
# whose first start changes it.
#
# EARLIER_SPACE says in which stored form the database's first embedding space is: a property of the database that is
# rehearsed. It is required where PREVIOUS_REV has migration 044 and has no default. Where PREVIOUS_REV lacks that
# migration it must not be set, and a run that sets it is refused (exit 2): such a release registers its space
# itself, and that space is `piece` whatever is said.
#   as-registered  the previous server registers its space itself at step 1, on the script's new database in the form
#                  `text`: a deployment after its first change of the model;
#   piece          the space was registered before migration 044, as every deployment's is until its first change of
#                  the model. Before step 1 the script plants the space's row as the release before the stored forms
#                  wrote it, and asserts after step 1 that the registry holds that one space, in the form `piece`.
# The rehearsal of a rollout takes `piece` for a deployment whose archive was registered before migration 044 and has
# had no change of the model (the team's, today), and `as-registered` after its first change of the model.
#
# PREVIOUS_REV is the full id of the commit that the previous (JSON) release was built from: the release that the
# team's deployment runs, which its deployment repository and its Helm release name. From the repository root:
#
#   PREVIOUS_REV=<that commit>
#   REHEARSED_UPGRADE=same-model \
#   CHRONICLE_SERVER="$(nix build --no-link --print-out-paths .#chronicle.nativeArtifact)/libexec/chronicle-server" \
#   CHRONICLE_CLI="$(nix build --no-link --print-out-paths .#chronicle-cli)/bin/chronicle" \
#   PREVIOUS_REV="$PREVIOUS_REV" \
#   PREVIOUS_SERVER="$(nix build --no-link --print-out-paths "git+file://$PWD?rev=$PREVIOUS_REV#chronicle.nativeArtifact")/libexec/chronicle-server" \
#   PREVIOUS_CLI="$(nix build --no-link --print-out-paths "git+file://$PWD?rev=$PREVIOUS_REV#chronicle-cli")/bin/chronicle" \
#   "$(nix build --no-link --print-out-paths .#service-test-fixture-tools)/bin/with-service-postgres" \
#     bash chronicle/scripts/test-rollback-rehearsal.sh
#
# with EARLIER_SPACE=piece or EARLIER_SPACE=as-registered beside them where PREVIOUS_REV has migration 044.
# Synthetic home, sessions and credentials in a private temporary directory; each server is stopped on exit.
set -euo pipefail
: "${CHRONICLE_SERVER:?set CHRONICLE_SERVER to the server executable built from this tree}"
: "${CHRONICLE_CLI:?set CHRONICLE_CLI to the chronicle CLI built from this tree}"
: "${PREVIOUS_REV:?set PREVIOUS_REV to the full id of the commit of the release deployed before this one}"
: "${PREVIOUS_SERVER:?set PREVIOUS_SERVER to the server executable built from PREVIOUS_REV}"
: "${PREVIOUS_CLI:?set PREVIOUS_CLI to the chronicle CLI built from PREVIOUS_REV}"
: "${REHEARSED_UPGRADE:?set REHEARSED_UPGRADE to same-model (this release keeps the embedding model) or model-change (its first start changes it)}"
[[ $REHEARSED_UPGRADE == same-model || $REHEARSED_UPGRADE == model-change ]] || { echo "REHEARSED_UPGRADE must be same-model or model-change, not '$REHEARSED_UPGRADE'" >&2; exit 2; }
: "${PONYGIRLS_OWNED_FIXTURE_ROOT:?run via the owned with-service-postgres wrapper}"
command -v psql >/dev/null || { echo 'psql (the with-service-postgres wrapper) is required' >&2; exit 2; }
command -v git >/dev/null || { echo 'git is required: the script reads PREVIOUS_REV from the repository' >&2; exit 2; }
cd "$(dirname "$0")/../.."
exec python3 -c "$(cat <<'PY'
import glob, hashlib, json, os, re, secrets, signal, socket, subprocess, tempfile, time, urllib.error, urllib.request, uuid
from contextlib import closing
from pathlib import Path
from scripts.ueba_fixture import MEDIA_TYPE, UebaFixture

THIS_SERVER, THIS_CLI = Path(os.environ['CHRONICLE_SERVER']).resolve(strict=True), Path(os.environ['CHRONICLE_CLI']).resolve(strict=True)
PREVIOUS_SERVER, PREVIOUS_CLI = Path(os.environ['PREVIOUS_SERVER']).resolve(strict=True), Path(os.environ['PREVIOUS_CLI']).resolve(strict=True)
PREVIOUS_REV = os.environ['PREVIOUS_REV']
REHEARSED_UPGRADE = os.environ['REHEARSED_UPGRADE']
assert REHEARSED_UPGRADE in ('same-model', 'model-change'), REHEARSED_UPGRADE
# model-change: what this server's `embedding.revision` gets beside the example's text, and the keys of a declared
# embedding identity (IndexProfiles.scala, EmbeddingSpaceDescriptor.from), by which the two configurations are compared.
MODEL_CHANGE, CHANGED_REVISION = REHEARSED_UPGRADE == 'model-change', '-rehearsed-model-change'
DECLARED_IDENTITY = ('model', 'revision', 'dimensions', 'sendDimensions', 'queryPrefix', 'documentPrefix')
# The stored form of the database's first embedding space, stated by the caller where the previous release has
# migration 044 (main() refuses it elsewhere): there is no default.
EARLIER_SPACE = os.environ.get('EARLIER_SPACE')
# EARLIER_SPACE=piece, before step 1 on the new database: the space's row as the release before the stored forms
# registered a space, in that release's registry (migration 007's table, which has no column of forms), by its
# statement, which names no form (IndexProfiles.register at 1936d9ca7). The previous server's start then finds its
# space registered, and migration 044 gives the row the form `piece`: the form of every deployed archive until its
# first change of the model. Without the row a start of a release that has migration 044 registers the space in the
# form `text`. The precedent: plant_piece of scripts/upload-bounds.py, and scripts/ann-budget.py.
PLANT = """CREATE TABLE ch_embedding_spaces(id text PRIMARY KEY, descriptor jsonb NOT NULL);
INSERT INTO ch_embedding_spaces(id,descriptor) VALUES(:'space',:'descriptor'::jsonb) ON CONFLICT DO NOTHING;
"""
EXIT_AUTH, EXIT_PROTOCOL = 3, 6
EXIT_NOT_COVERED, EXIT_CLOSED = 2, 3


def owned_only(holds, what):
    """A guard of the owned database: a refusal that python3 -O does not strip, as it strips an `assert`."""
    if not holds:
        print('refused - this is not the wrapper\'s owned test fixture:', what, flush=True)
        raise SystemExit(EXIT_NOT_COVERED)


owned_only(Path(os.environ['PONYGIRLS_OWNED_FIXTURE_ROOT']).is_dir(), 'PONYGIRLS_OWNED_FIXTURE_ROOT is no directory')
OWNED = Path(os.environ['PONYGIRLS_OWNED_FIXTURE_ROOT']).resolve(strict=True)
owned_only((OWNED / '.owned-test-only').is_file() and (OWNED / '.owned-test-only').read_text() == 'ponygirls-owned-test-v1\n',
           'PONYGIRLS_OWNED_FIXTURE_ROOT has no marker .owned-test-only of the wrapper')
DATABASE = json.loads(os.environ['PONYGIRLS_TEST_DATABASE_CHRONICLE'])
owned_only(Path(DATABASE['passwordFile']).is_file(), 'the database\'s password file is not there')
owned_only(Path(DATABASE['passwordFile']).resolve(strict=True).is_relative_to(OWNED), 'the database\'s password file is not under PONYGIRLS_OWNED_FIXTURE_ROOT')
JDBC = re.fullmatch(r'jdbc:postgresql://(127\.0\.0\.1):(\d+)/([A-Za-z0-9_]+)', DATABASE['jdbcUrl'])
owned_only(JDBC is not None, 'the database\'s URL is not jdbc:postgresql://127.0.0.1:<port>/<name>, a loopback one')
READY_SECONDS, REFUSAL_SECONDS = 60, 60
# The script's own HTTP goes to the server that it started, on the loopback: through an opener without proxies, so that a
# proxy of the caller's environment gets neither the readiness probe nor the ingest with its bearer token.
DIRECT = urllib.request.build_opener(urllib.request.ProxyHandler({}))
# A server logs one line once it listens, `chronicle listening address=… workersEnabled=…` (Main.scala). As a start log of
# this script's own runs has it, the logger's colour escapes taken out:
#   I 2026-12-07T14:17:47.027 (Main.scala:208)  chronicle.Main$.serve [227:io-compute-117] chronicle listening address=server=/127.0.0.1:34291 workersEnabled=workersEnabled=false
# Server.outcome looks for it, with the port of its own start, in its own process's log.
ANSI = re.compile(r'\x1b\[[0-9;]*m')
CLIENTS = {'previous': PREVIOUS_CLI, 'this': THIS_CLI}
# A migration of the difference: its way back, whether the previous release cannot start without it, and the section of
# docs/operations.md that says so. One line a migration; the releases before migration 034 have none (not covered).
WAYS_BACK = {
    34: ('down-034-shared-sessions.sql', True, 'Browser sessions on the shared account tables (migration 034): "The previous release cannot start on a moved database", "Rollback"'),
    35: ('down-035-shared-tokens.sql', True, 'Tokens on the shared account tables (migration 035): "The previous release cannot start on a moved database", "Rollback"'),
    36: ('down-036-search-words.sql', False, 'Word lists (migration 036): "Rollback" (the previous release starts and serves without any script)'),
    37: (None, False, 'The embedding identity (migration 037): "Upgrading and switching" (an earlier release ignores the table)'),
    38: (None, False, 'Embedding parts of ended runs (migration 038): "Rollback" (no script)'),
    39: (None, False, 'Vectors of pieces that search no longer serves (migration 039): "Rollback" (none of this needs a script)'),
    40: (None, False, 'A change of the embedding model (migration 040): "The one-way step" (no script while no start retargeted)'),
    41: (None, False, 'The Models view (migration 041): "Where it is kept, and for how long" (no rollback script)'),
    42: (None, False, 'The place index of the word lists (migration 042): "The way back" (the earlier release needs nothing)'),
    43: (None, False, 'The old search columns and their index (migration 043): "Rollback" (no down-script; the release before builds the index ch_search_fts inside its start, and before such a start on a large archive an operator builds it)'),
    44: (None, False, 'Vectors of a `text` space (migration 044): "The one-way step" (no script while no space of the form `text` is registered)'),
    45: (None, False, 'The marks of superseded revisions (migration 045): "The release before, and the way back" (no script: the release before names neither the flag nor the index)'),
}
# The one line of the previous release where it cannot start on a moved database (the sections of 034 and of 035).
REFUSAL = 'chronicle failure stage=migrate code=jdbc-42809 error=JdbcFailure message="database-unavailable"'
# The one line of a previous release that has the gate of the stored form, on a database with a space of the form `text`
# ("The one-way step" of migration 044), and the sentence of it that a release's source holds. Whether PREVIOUS_REV has
# the gate is read from its source: main() looks for that sentence under chronicle/server/src/main of the commit. No
# migration number says it: 0180e0218 has migration 041 and no gate.
GATE_SENTENCE = 'this database holds an embedding space whose vectors are stored in a form that this release does not know'
GATE = f'chronicle failure stage=migrate code=migration-required error=DomainError message="{GATE_SENTENCE} (text); start the release that registered it, or a later one"'
# Whether the way back is still open: the statement of "The one-way step" of migration 044, and the statement and the
# record of the one of migration 040. Each binds where its migration is of the difference.
TEXT_SPACE = "SELECT id FROM ch_embedding_spaces WHERE vector_form='text'"
SECOND_SPACE = "SELECT policy,descriptor,count(DISTINCT embedding_space) FROM ch_index_profiles GROUP BY 1,2 HAVING count(DISTINCT embedding_space)>1"
RETARGETINGS = 'SELECT count(*) FROM ch_embedding_space_changes'
# The owners' targets, each by the embedding space of its profile and that space's stored form. What a start does to
# them is the texts': "Who is retargeted" and "A return to the earlier model" (migration 040), "Which form a space has"
# and "A return, and a change into a `text` space" (migration 044).
TARGETS = ('SELECT t.owner,p.embedding_space,e.vector_form FROM ch_owner_targets t JOIN ch_index_profiles p ON p.profile=t.profile '
           'JOIN ch_embedding_spaces e ON e.id=p.embedding_space ORDER BY 1')
# What a start that "leaves nothing" leaves as it was, all of it of the schema public: the relations with their kinds;
# the columns with their types and whether they are not null; the columns' defaults (pg_get_expr); the constraints
# (pg_get_constraintdef); and the definitions of the views and materialized views (pg_get_viewdef), of the indexes
# (pg_get_indexdef), of the triggers (pg_get_triggerdef) and of the functions (the MD5 of pg_get_functiondef; of an
# aggregate, which has no such definition, the MD5 of its row of pg_aggregate). Beside them shape() takes the row count
# of every table. A definition is compared whole: its backslashes and line breaks are written as two characters each,
# so that a row is one line. Not compared: a sequence's value, an object's owner and privileges, and what is outside
# the schema public.
SHAPE = """SELECT kind, name, replace(replace(what, chr(92), chr(92)||chr(92)), chr(10), chr(92)||'n') FROM (
SELECT 'relation' AS kind, c.relname::text AS name, c.relkind::text AS what FROM pg_class c WHERE c.relnamespace='public'::regnamespace
UNION ALL SELECT 'column', c.relname||'.'||a.attname, format_type(a.atttypid,a.atttypmod)||CASE WHEN a.attnotnull THEN ' not null' ELSE '' END
  FROM pg_attribute a JOIN pg_class c ON c.oid=a.attrelid WHERE c.relnamespace='public'::regnamespace AND a.attnum>0 AND NOT a.attisdropped
UNION ALL SELECT 'default', c.relname||'.'||a.attname, pg_get_expr(d.adbin,d.adrelid)
  FROM pg_attrdef d JOIN pg_class c ON c.oid=d.adrelid JOIN pg_attribute a ON a.attrelid=d.adrelid AND a.attnum=d.adnum WHERE c.relnamespace='public'::regnamespace
UNION ALL SELECT 'view', c.relname::text, pg_get_viewdef(c.oid) FROM pg_class c WHERE c.relnamespace='public'::regnamespace AND c.relkind IN ('v','m')
UNION ALL SELECT 'index', c.relname::text, pg_get_indexdef(c.oid) FROM pg_class c WHERE c.relnamespace='public'::regnamespace AND c.relkind IN ('i','I')
UNION ALL SELECT 'trigger', c.relname||'.'||t.tgname, pg_get_triggerdef(t.oid) FROM pg_trigger t JOIN pg_class c ON c.oid=t.tgrelid WHERE c.relnamespace='public'::regnamespace AND NOT t.tgisinternal
UNION ALL SELECT 'function', p.oid::regprocedure::text, md5(CASE WHEN p.prokind='a' THEN (SELECT 'aggregate '||row_to_json(a)::text FROM pg_aggregate a WHERE a.aggfnoid=p.oid) ELSE pg_get_functiondef(p.oid) END)
  FROM pg_proc p WHERE p.pronamespace='public'::regnamespace
UNION ALL SELECT 'constraint', c.relname||'.'||k.conname, pg_get_constraintdef(k.oid) FROM pg_constraint k JOIN pg_class c ON c.oid=k.conrelid WHERE k.connamespace='public'::regnamespace
) shape ORDER BY 1,2,3"""
checks, records = [], []


class Closed(Exception):
    """The texts close the way back on this database: neither a pass nor a failed assertion."""


def check(label, condition, detail=''):
    if not condition:
        raise AssertionError(f'{label}: {detail}')
    checks.append(label)
    print('ok -', label, flush=True)


def record(label, observed):
    """What happened where the texts are silent: printed, never asserted."""
    records.append(label)
    print('recorded -', f'{label}: {observed}', flush=True)


def told(by_the_texts, label, condition, detail=''):
    """A line that is asserted where the texts speak of it for this difference, and recorded where they are silent."""
    if by_the_texts:
        check(label, condition, detail)
    else:
        record(label, 'yes' if condition else f'NO ({str(detail)[:400]})')


def not_covered(reason):
    print('not covered -', reason, flush=True)
    raise SystemExit(EXIT_NOT_COVERED)


def refused(reason):
    print('refused -', reason, flush=True)
    raise SystemExit(EXIT_NOT_COVERED)


def git(*arguments):
    result = subprocess.run(['git', *arguments], capture_output=True, text=True, timeout=60)
    if result.returncode != 0:
        not_covered(f'git {" ".join(arguments)}: {result.stderr.strip()[:300]}')
    return result.stdout


def numbered(names):
    """The migration files by their numbers (`034_shared_sessions.sql` is 34, `001.sql` is 1)."""
    return {int(found.group(1)): name for name in names if (found := re.fullmatch(r'(\d+)\w*\.sql', name)) is not None}


def psql(*arguments, script=None):
    """psql as the service's role in the owned database. `script`: its standard input, for `-f -`: psql puts its
    variables into the statements of a file, and not into those of `-c`."""
    env = dict(os.environ, PGPASSWORD=Path(DATABASE['passwordFile']).read_text().strip())
    return subprocess.run(['psql', '-X', '-q', '-v', 'ON_ERROR_STOP=1', '-h', JDBC.group(1), '-p', JDBC.group(2), '-U', DATABASE['user'], '-d', JDBC.group(3), *arguments],
                          env=env, capture_output=True, text=True, timeout=60, **({} if script is None else dict(input=script)))


def sql(statement):
    """The rows of a statement. One that fails is an error, also under python3 -O: no `assert` reads its status."""
    result = psql('-At', '-F', '|', '-c', statement)
    if result.returncode != 0:
        raise AssertionError(f'{statement[:120]}: {result.stderr}')
    return result.stdout.splitlines()


def shape():
    tables = sql("SELECT c.relname FROM pg_class c WHERE c.relnamespace='public'::regnamespace AND c.relkind IN ('r','p') ORDER BY 1")
    counts = sql(' UNION ALL '.join(f"SELECT '{table}='||count(*)::text FROM public.\"{table}\"" for table in tables)) if tables else []
    return sql(SHAPE) + ['rows|' + line for line in sorted(counts)]


def recorded_shape():
    """The same for a record: a failure to read it is recorded and not raised."""
    try:
        return shape()
    except AssertionError as failure:
        return str(failure)[:400]


def changed(before, after):
    return dict(gone=sorted(set(before) - set(after))[:40], new=sorted(set(after) - set(before))[:40])


def down(number):
    """A way back as the operator runs it with the server stopped (docs/operations.md, the migration's "Rollback"): the
    preflight, then the apply with the confirmation that the script's head names and the plan that the preflight printed."""
    script, key = ['-f', 'chronicle/scripts/' + WAYS_BACK[number][0]], f'DOWN{number:03d}'
    preflight = psql(*script)
    printed = dict(line.split('|', 1) for line in preflight.stdout.splitlines() if '|' in line)
    check(f'step 4: down-{number:03d}: the preflight completes on the moved database', preflight.returncode == 0 and printed.get(f'{key}.result') == 'preflight-complete', preflight.stdout + preflight.stderr)
    applied = psql('-v', 'mode=apply', '-v', 'apply_irreversible=yes', '-v', f'confirm_database={JDBC.group(3)}', '-v', f"expect_plan={printed[f'{key}.plan']}", *script)
    check(f'step 4: down-{number:03d}: applied', applied.returncode == 0 and applied.stdout.splitlines()[-1:] == [f'{key}.result|applied'], applied.stdout + applied.stderr)
    print(f'   down-{number:03d}:', {name: value for name, value in printed.items() if name.startswith(key + '.') and not name.endswith(('.plan', '.result'))}, flush=True)


def session(name, texts):
    """An IngestRequest of a new one-file Pi session `name`, and the files that a raw read of its revision 1 must give."""
    records_ = [{'type': 'session', 'version': 3, 'id': name, 'timestamp': '2026-12-07T00:00:00.000Z'}]
    records_ += [{'type': 'message', 'id': f'{name}-{i}', 'parentId': name, 'timestamp': '2026-12-07T00:00:01.000Z',
                  'message': {'role': 'user', 'content': [{'type': 'text', 'text': text}]}} for i, text in enumerate(texts)]
    content = ''.join(json.dumps(r, ensure_ascii=False, separators=(',', ':')) + '\n' for r in records_)
    sha, path = hashlib.sha256(content.encode()).hexdigest(), f'--rehearsal--/{name}.jsonl'
    messages = [dict(id=r['id'], parentId=None, role='user', text=r['message']['content'][0]['text'], timestamp=r['timestamp'], recordIndex=index)
                for index, r in enumerate(records_) if r['type'] == 'message']
    body = dict(requestId=str(uuid.uuid4()), source=dict(collectorNamespace='rollback-rehearsal', discoveryRootId='rollback-rehearsal', format='Pi', producerSessionId=name, subagentId=None),
                expectedRevision=0, digest=sha, completion='Quiescent', redacted=False,
                metadata=dict(title=name, project=None, workdir=None, gitRemote=None, gitBranch=None, gitCommit=None, producer='rollback-rehearsal', model=None,
                              startedAt=None, endedAt=None, tags=[]),
                messages=messages, files=[dict(path=path, sha256=sha, content=content)])
    return body, [dict(path=path, sha256=sha, content=content)]


def declared_space(configuration):
    """The embedding space that a server's configuration declares, as the server derives it
    (ponygirls.retrieval.EmbeddingSpace): its id, the SHA-256 of its descriptor, and the descriptor."""
    embedding = json.loads(configuration.read_text())['embedding']
    descriptor = json.dumps(['embedding-space-v2', *(embedding[key] for key in DECLARED_IDENTITY), 'cosine'], separators=(',', ':'))
    return hashlib.sha256(descriptor.encode()).hexdigest(), descriptor


def to_microsecond(instant):
    """An instant as the server prints it (no decimals of a second, three, six or nine), kept to the microsecond: the
    text that the server prints of the cut time."""
    found = re.fullmatch(r'(\d{4}-\d\d-\d\dT\d\d:\d\d:\d\d)(?:\.(\d{1,9}))?Z', instant)
    assert found is not None, instant
    micros = (found.group(2) or '').ljust(9, '0')[:6]
    return found.group(1) + ('' if micros == '000000' else '.' + (micros[:3] if micros[3:] == '000' else micros)) + 'Z'


# Every server this run started, registered right after its start: each is stopped on every exit path (main's finally, also
# after SIGTERM/SIGHUP/SIGINT), by its own process group only (start_new_session: the group id is the server's PID).
STARTED = []


class Server:
    def __init__(self, root, label, release, config, env):
        self.release = release
        binary, self.media = {'previous': (PREVIOUS_SERVER, 'application/json'), 'this': (THIS_SERVER, MEDIA_TYPE)}[release]
        self.label, self.path = label, root / f'{label}.log'
        self.log = self.path.open('x')
        configured = json.loads(config.read_text())
        self.origin = configured['allowedOrigin']
        self.listens = re.compile(rf'chronicle listening address=\S*/127\.0\.0\.1:{configured["listenPort"]}\s')
        self.process = subprocess.Popen([str(binary), 'serve-standby', str(config)], env=env, stdin=subprocess.DEVNULL, stdout=self.log,
                                        stderr=subprocess.STDOUT, start_new_session=True)
        STARTED.append(self)

    def outcome(self, seconds):
        """`ready` once both hold: GET /api/versions on the configured port answers 200, and this process's own log has
        the server's line that it listens on that port. The second makes the answer this server's: another listener
        on the port that answers 200 while this process is still starting leaves no such line in this log. `exited`
        once the process has ended; `neither` after `seconds`."""
        probe = urllib.request.Request(self.origin + '/api/versions', headers={'Accept': self.media})
        deadline = time.monotonic() + seconds
        while True:
            if self.process.poll() is not None:
                return 'exited'
            try:
                with DIRECT.open(probe, timeout=1) as response:
                    if response.status == 200 and self.listens.search(ANSI.sub('', self.output())) is not None:
                        assert response.headers.get_all('Content-Type') == [self.media], 'unexpected versions media type'
                        return 'ready'
            except OSError:
                pass
            if time.monotonic() >= deadline:
                return 'neither'
            time.sleep(0.1)

    def output(self):
        return self.path.read_text(errors='replace')

    def stop(self):
        """Idempotent: the server's process group gets SIGTERM, then SIGKILL for anything left in it after the server exits."""
        def group(signal_number):
            try:
                os.killpg(self.process.pid, signal_number)
            except ProcessLookupError:
                pass
        if self.process.returncode is None:
            group(signal.SIGTERM)
            try:
                self.process.wait(timeout=20)
            except subprocess.TimeoutExpired:
                pass
            group(signal.SIGKILL)
            self.process.wait(timeout=5)
        if not self.log.closed:
            self.log.close()


def ingest(wire, server, token, body):
    """Use each release's wire explicitly. A refused JSON write must not consume the new source's revision."""
    url = server.origin + '/api/ingest'
    headers = {'Authorization': f'Bearer {token}', 'Content-Type': server.media, 'Accept': server.media}
    if server.release == 'previous':
        data = json.dumps(body).encode()
    else:
        old = json.dumps(dict(body, requestId=str(uuid.uuid4()))).encode()
        for accept, expected in (('application/json', 406), (MEDIA_TYPE, 415)):
            legacy = urllib.request.Request(url, data=old, headers={**headers, 'Content-Type': 'application/json', 'Accept': accept})
            try:
                with DIRECT.open(legacy, timeout=30):
                    raise AssertionError('the upgraded server accepted JSON ingest')
            except urllib.error.HTTPError as failure:
                with failure:
                    check(f'step 2: JSON ingest with Accept {accept} is refused before writing',
                          failure.code == expected and not failure.read(1) and failure.headers.get('Cache-Control') == 'no-store', failure.code)
        data = wire.encode('chronicle', 'IngestRequest', body)
    with DIRECT.open(urllib.request.Request(url, data=data, headers=headers), timeout=30) as response:
        assert response.status == 200 and response.headers.get_all('Content-Type') == [server.media]
        data = response.read(8192)
        return json.loads(data) if server.release == 'previous' else wire.decode('chronicle', 'IngestReceipt', data)


def interrupted(signal_number, _frame):
    raise SystemExit(128 + signal_number)


def main():
    os.umask(0o077)
    for signal_number in (signal.SIGTERM, signal.SIGHUP, signal.SIGINT):
        signal.signal(signal_number, interrupted)

    # The difference between the two releases and what it requires, before anything is started.
    if re.fullmatch(r'[0-9a-f]{40}', PREVIOUS_REV) is None:
        not_covered(f'PREVIOUS_REV must be the full id of a commit: {PREVIOUS_REV!r}')
    git('cat-file', '-e', PREVIOUS_REV + '^{commit}')
    tree, previous = numbered(os.listdir('chronicle/migrations')), numbered(git('ls-tree', '--name-only', PREVIOUS_REV + ':chronicle/migrations').splitlines())
    if set(previous) - set(tree):
        not_covered(f'PREVIOUS_REV has migrations that this tree lacks, so it is no release before this one: {sorted(set(previous) - set(tree))}')
    difference, needing_none = sorted(set(tree) - set(previous)), []
    print('difference - the migrations that this tree has and PREVIOUS_REV lacks:', difference, flush=True)
    for number in difference:
        if number in WAYS_BACK:
            way, required_, section = WAYS_BACK[number]
            print(f'difference - {number:03d}: {"the previous release cannot start without " + way if required_ else "no way back is required"} (docs/operations.md, {section})', flush=True)
        elif glob.glob(f'chronicle/scripts/down-{number:03d}-*.sql'):
            not_covered(f'migration {number:03d} of the difference has a down- script and no line in this script\'s table of ways back')
        else:
            needing_none.append(number)
    print('difference - without a line in the table and without a down- script, taken as needing none:', needing_none, flush=True)
    required = sorted((number for number in difference if number in WAYS_BACK and WAYS_BACK[number][1]), reverse=True)
    sessions_move, tokens_move = 34 in difference, 35 in difference
    # Whether the previous release has the gate of the stored form: its source has the refusal's sentence, or has not.
    gate = subprocess.run(['git', 'grep', '-q', '-F', GATE_SENTENCE, PREVIOUS_REV, '--', 'chronicle/server/src/main'], capture_output=True, text=True, timeout=60)
    if gate.returncode not in (0, 1):
        not_covered(f'git grep of the gate\'s refusal in the source of PREVIOUS_REV: {gate.stderr.strip()[:300]}')
    gated = gate.returncode == 0
    if 44 in previous and EARLIER_SPACE not in ('as-registered', 'piece'):
        refused('the previous release has migration 044: set EARLIER_SPACE to piece (the database\'s first embedding space was registered before migration 044, as a deployment\'s '
                'is until its first change of the model: its row is planted before step 1) or to as-registered (the previous server registers it itself, in the form text)'
                + ('; it is not set' if EARLIER_SPACE is None else f'; it is {EARLIER_SPACE!r}'))
    if 44 not in previous and EARLIER_SPACE is not None:
        refused('EARLIER_SPACE must not be set: the previous release lacks migration 044, so its server registers its space itself and that space has the form piece whatever is said')
    this_example, previous_example = Path('chronicle/config.example.json').read_text(), git('show', PREVIOUS_REV + ':chronicle/config.example.json')
    if MODEL_CHANGE and not isinstance(json.loads(this_example)['embedding'].get('revision'), str):
        not_covered('REHEARSED_UPGRADE=model-change changes the revision of a declared embedding block, and the `embedding` block of this tree\'s example declares none')
    print('upgrade -', 'this release\'s first start changes the embedding model: its `embedding.revision` is the example\'s with the suffix ' + CHANGED_REVISION if MODEL_CHANGE
          else 'this release keeps the embedding identity of its example', flush=True)
    if EARLIER_SPACE is not None:
        print('earlier space -', 'planted before step 1 as a release before migration 044 registered it: the form piece' if EARLIER_SPACE == 'piece'
              else 'registered by the previous server itself at step 1', flush=True)

    with tempfile.TemporaryDirectory(prefix='chronicle-rollback-rehearsal-') as temporary, closing(UebaFixture()) as wire:
        root = Path(temporary)
        env = {k: v for k, v in os.environ.items() if not k.startswith('CHRONICLE_') and k not in ('NODE_OPTIONS', 'NODE_PATH', 'NODE_V8_COVERAGE')}
        env.update(HOME=str(root / 'home'))
        (root / 'home').mkdir()
        password = 'synthetic-rollback-rehearsal'
        (root / 'password').write_text(password + '\n')
        # The hash of the release that is deployed: the one that a rollout meets.
        (root / 'password-hash').write_text(subprocess.run([str(PREVIOUS_SERVER), 'password-hash'], input=password + '\n', text=True,
                                                            capture_output=True, check=True, timeout=30).stdout)
        (root / 'empty-credential').write_text('')
        ingest_secret, ingest_id = secrets.token_urlsafe(32), str(uuid.uuid4())
        (root / 'ingest-token').write_text(ingest_secret + '\n')
        with socket.socket() as candidate:
            candidate.bind(('127.0.0.1', 0))
            port = candidate.getsockname()[1]
        origin = f'http://127.0.0.1:{port}'

        def config(label, example, revision):
            """A server's configuration from its own release's example: the same keys set in both. `revision`: a suffix
            to the text of `embedding.revision`, which makes the declared identity another embedding space."""
            value = json.loads(example)
            if revision:
                value['embedding']['revision'] += revision
            value.update(listenPort=port, allowedOrigin=origin, secureCookies=False, allowInsecureHttp=False,
                         jdbcUrl=DATABASE['jdbcUrl'], databaseUser=DATABASE['user'], databasePasswordFile=DATABASE['passwordFile'], databaseLimits=DATABASE['limits'],
                         users=[dict(id='alice', login='alice', passwordHashFile=str(root / 'password-hash'), enabled=True)],
                         staticTokens=[dict(id=ingest_id, userId='alice', name='rehearsal-ingest', scopes=['Ingest'], tokenFile=str(root / 'ingest-token'))])
            value['annotation'].update(endpoint='http://127.0.0.1:1/chat', credentialFile=str(root / 'empty-credential'))
            value['embedding'].update(endpoint='http://127.0.0.1:1/embed', credentialFile=str(root / 'empty-credential'), dimensions=3)
            path = root / f'{label}.json'
            path.write_text(json.dumps(value))
            return path

        def cli(who, *args, token=None, stdin=None, state=None):
            selected = dict(env, CHRONICLE_STATE_DIR=str(root / f'{state or who}-cli'))
            if token is not None:
                selected['CHRONICLE_TOKEN_FILE'] = str(token)
            source = dict(stdin=subprocess.DEVNULL) if stdin is None else dict(input=stdin)
            return subprocess.run([str(CLIENTS[who]), '--url', origin, '--allow-insecure-http', *args], capture_output=True, timeout=120, env=selected, **source)

        def said(result):
            return f'exit {result.returncode}: {result.stderr.decode(errors="replace").strip()[-400:]}'

        def ok(who, *args, token=None):
            result = cli(who, *args, '--json', token=token)
            assert result.returncode == 0, f'the {who} CLI, {" ".join(args[:2])}: {said(result)}'
            return json.loads(result.stdout)

        signed = {}

        def sign_in(step, client, state=None):
            state = state or client
            result = cli(client, 'login', '--login', 'alice', '--password-file', str(root / 'password'), state=state)
            check(f'step {step}: the {client} CLI signs in ({state} state)', result.returncode == 0, said(result))
            signed[state] = step

        def carried(step, client, state, by_the_texts):
            """Check the sign-in, not wire compatibility: the server's own CLI uses the unchanged state directory.
            Asserted where the texts say sign-ins are carried; elsewhere recorded and a refused sign-in made again."""
            result = cli(client, 'settings', '--json', state=state)
            told(by_the_texts, f'step {step}: the sign-in of step {signed[state]} ({state} state) is still accepted, with no new sign-in', result.returncode == 0, said(result))
            if result.returncode != 0:
                sign_in(step, client, state)

        sessions = {}

        def refused_client(step, who):
            # The wrong client already has a sign-in for this origin. Neither HTTP nor WS may work by downgrading.
            result = cli(who, 'settings', '--json')
            check(f'step {step}: the {who} CLI cannot read settings across the cutover',
                  result.returncode == EXIT_PROTOCOL and b'protocol-error' in result.stderr and not result.stdout, said(result))
            for name, (identifier, _) in sessions.items():
                result = cli(who, 'raw', identifier, '--revision', '1', '--json')
                # An old CLI may report a binary-only close (1003) as unavailable rather than protocol-error.
                check(f'step {step}: the {who} CLI cannot read {name} across the cutover',
                      result.returncode == EXIT_PROTOCOL and not result.stdout and
                      (b'protocol-error' in result.stderr or who == 'previous' and b'unavailable' in result.stderr), said(result))

        def send(step, name, server, texts):
            body, files = session(name, texts)
            answer = ingest(wire, server, ingest_secret, body)
            check(f'step {step}: session {name} is sent (POST /api/ingest with the configured token)',
                  answer['requestId'] == body['requestId'] and answer['revision'] == 1, answer)
            sessions[name] = (answer['sessionId'], files)

        def reads(step, client, name, by_the_texts=True, *, state=None):
            identifier, files = sessions[name]
            state = state or client
            result = cli(client, 'raw', identifier, '--revision', '1', '--json', state=state)
            exact = result.returncode == 0 and json.loads(result.stdout)['Raw']['result']['files'] == files
            told(by_the_texts, f'step {step}: the {client} CLI reads session {name} exactly ({state} state)', exact, said(result) if result.returncode != 0 else 'the files are not those that were sent')

        def listed(who):
            return {t['id']: t for t in ok(who, 'tokens', 'list')['tokens']}

        def accepted(who, token):
            """Whether the server accepts the token as a bearer credential of alice with the scope Read, and what it said."""
            result = cli(who, 'whoami', '--auth', 'bearer', '--json', token=token)
            if result.returncode != 0:
                return False, said(result)
            user = json.loads(result.stdout)['Whoami']['user']
            return user['id'] == 'alice' and user['scopes'] == ['Read'], user

        def named(token):
            return token['name'], token['scopes'], token['createdAt']

        def times(tokens, identifiers):
            return {identifier: tokens.get(identifier, {}).get('createdAt') for identifier in identifiers}

        def start(step, label, release, what):
            server = Server(root, label, release, configurations[release], env)
            outcome = server.outcome(READY_SECONDS)
            check(f'step {step}: {what} (its own log has the line that it listens on the port, and GET /api/versions there answers 200)', outcome == 'ready',
                  f'{outcome}: {server.output()[-2000:]}')
            return server

        def stop():
            STARTED[-1].stop()

        def ledger(label):
            result = psql('-At', '-c', 'SELECT version FROM ch_schema_migrations ORDER BY 1')
            record(label, ' '.join(result.stdout.split()) if result.returncode == 0 else result.stderr.strip()[:300])

        mint = {}

        def spaces(step):
            read = psql('-At', '-F', '|', '-c', 'SELECT id, vector_form FROM ch_embedding_spaces ORDER BY 1')
            record(f'step {step}: the registered embedding spaces (id|form)', read.stdout.split() if read.returncode == 0 else read.stderr.strip()[:300])

        def change_records(step):
            """Under model-change, after a start: what the database holds of the stored forms' relations, of retargetings,
            of the owners' targets and of the jobs."""
            for label, statement in (
                    ('the tables of `text` spaces and the vector indexes over the search rows',
                     "SELECT relname FROM pg_class WHERE relnamespace='public'::regnamespace AND (relname ~ '^ch_text_(vectors|pieces)_[0-9a-f]+$' OR relname ~ '^ch_search_hnsw_d[0-9]+$') ORDER BY 1"),
                    ('the retargetings that the database records (earlier profiles|owners|jobs ended|jobs queued|failures carried|runs continued|chains dropped)',
                     'SELECT earlier_profiles,owners,jobs_ended,jobs_queued,failures_carried,runs_continued,chains_dropped FROM ch_embedding_space_changes ORDER BY id'),
                    ('the owners\' targets (owner|the embedding space of the target profile|its form|the target\'s epoch)',
                     'SELECT t.owner,p.embedding_space,e.vector_form,t.epoch FROM ch_owner_targets t JOIN ch_index_profiles p ON p.profile=t.profile '
                     'JOIN ch_embedding_spaces e ON e.id=p.embedding_space ORDER BY 1'),
                    ('the jobs (state|error|how many)', "SELECT state,coalesce(error,''),count(*) FROM ch_jobs GROUP BY 1,2 ORDER BY 1,2")):
                read = psql('-At', '-F', '|', '-c', statement)
                record(f'step {step}: {label}', read.stdout.split('\n')[:-1] if read.returncode == 0 else read.stderr.strip()[:300])

        def receipt(step, who):
            """The receipt of token 2's mint as a CLI reads it: recorded at every step. The texts' sentence on receipts
            across the tokens' move ("a receipt keeps naming the token that executed it") is of a mutation that a token
            executed; a mint is executed by the human session, and the way back's paragraph speaks of no receipt."""
            result = cli(who, 'receipt', mint['request'], '--json')
            read = json.loads(result.stdout).get('Token', {}).get('result') if result.returncode == 0 else None
            record(f'step {step}: the receipt of token 2\'s mint, read through the {who} CLI',
                   said(result) if read is None else f'it names token 2: {read.get("token", {}).get("id") == mint["token"]}; it holds no secret: {read.get("secret") is None}; '
                                                     f'it is the mint\'s reply: {read == mint["reply"]}')

        previous_config, this_config = config('previous', previous_example, ''), config('this', this_example, CHANGED_REVISION if MODEL_CHANGE else '')
        configurations = {'previous': previous_config, 'this': this_config}
        declared = [json.loads(path.read_text())['embedding'] for path in (previous_config, this_config)]
        differing = [key for key in DECLARED_IDENTITY if declared[0].get(key) != declared[1].get(key)]
        if differing and not MODEL_CHANGE:
            refused(f'REHEARSED_UPGRADE is same-model, and the two configurations declare different embedding identities (they differ in {", ".join(differing)}): '
                    'this release\'s first start would change the embedding model; set REHEARSED_UPGRADE to model-change')

        retargeted = {}

        def recorded_retargetings():
            """How many retargetings the database records: 0 where the table of migration 040 does not exist yet. A read
            that fails is a failure."""
            return int(sql(RETARGETINGS)[0]) if sql("SELECT to_regclass('public.ch_embedding_space_changes') IS NOT NULL") == ['t'] else 0

        def model(step, who):
            """After a start of `who`'s server, asserted from the texts. A start under another embedding space than the
            owner's target retargets her to its own and records it, one row; a start under her target's space writes
            nothing of a retargeting. Under same-model the two servers declare one space, so no start retargets. Under
            model-change the owner's target is then the space of the server that started, in the form of that space's
            row: `text` for the changed space, which this release registers, and for the earlier one the form it was
            registered in."""
            moves, before, counted = MODEL_CHANGE and who != retargeted['target'], retargeted['count'], recorded_retargetings()
            if MODEL_CHANGE:
                form = 'text' if who == 'this' or EARLIER_SPACE == 'as-registered' else 'piece'
                check(f'step {step}: the owner\'s target is the {"changed" if who == "this" else "earlier"} embedding space, in the form {form}',
                      sql(TARGETS) == [f'alice|{declared_space(configurations[who])[0]}|{form}'], sql(TARGETS))
            check(f'step {step}: {"one retargeting more is" if moves else "as many retargetings are"} recorded {"than" if moves else "as"} before this start', counted == before + (1 if moves else 0),
                  f'{before} before the start, {counted} after it')
            retargeted.update(count=counted, target=who)

        def refusal(step, where, line):
            """The previous server, started where the texts say that it refuses: its process ends with a status that is
            not 0, its output has the texts' line, whole, and it leaves nothing."""
            before = shape()
            refused = Server(root, f'previous-refused-{len(STARTED)}', 'previous', previous_config, env)
            outcome = refused.outcome(REFUSAL_SECONDS)
            refused.stop()
            check(f'{step}: the previous server does not start {where}: its process ends with a status that is not 0',
                  outcome == 'exited' and refused.process.returncode != 0, f'{outcome}, status {refused.process.returncode}: {refused.output()[-2000:]}')
            check(f'{step}: its output has the line of the texts, whole: {line}', line in refused.output().splitlines(), refused.output()[-2000:])
            after = shape()
            check(f'{step}: it leaves nothing: of the schema public the relations, columns, defaults and constraints and the definitions of the views, indexes, triggers and functions, '
                  'and the row count of every table, are as they were', after == before, changed(before, after))

        try:
            # 1. The previous server on the new database.
            if EARLIER_SPACE == 'piece':
                earlier, descriptor = declared_space(previous_config)
                planted = psql('-v', f'space={earlier}', '-v', f'descriptor={descriptor}', '-f', '-', script=PLANT)
                check('step 1: the row of the previous configuration\'s embedding space is planted as a release before migration 044 registered it', planted.returncode == 0, planted.stderr)
            previous_server = start(1, 'previous-1', 'previous', 'the previous server starts on the new database')
            if EARLIER_SPACE == 'piece':
                check('step 1: the registry holds that one space, in the form piece', sql('SELECT id, vector_form FROM ch_embedding_spaces') == [f'{earlier}|piece'],
                      sql('SELECT id, vector_form FROM ch_embedding_spaces'))
            retargeted.update(count=recorded_retargetings(), target='previous')
            sign_in(1, 'previous')
            send(1, 'A', previous_server, ['first é question', 'second 🙂 answer'])
            reads(1, 'previous', 'A')
            minted = ok('previous', 'tokens', 'mint', '--name', 'rehearsal-first', '--scopes', 'Read', '--secret-out', str(root / 'first-token'), '--yes')
            first = minted['token']['id']
            check('step 1: token 1 (Read) is issued through the previous CLI', minted['token']['scopes'] == ['Read'], minted['token'])
            check('step 1: token 1 is accepted as a bearer credential', *accepted('previous', root / 'first-token'))
            at_1 = listed('previous')
            check('step 1: the previous server lists token 1 and the configured token', first in at_1 and ingest_id in at_1, sorted(at_1))
            record('step 1: the creation times as the previous release lists them (token 1, the configured token)', [at_1[first]['createdAt'], at_1[ingest_id]['createdAt']])
            stop()

            # 2. This server on the same database: the upgrade.
            this_server = start(2, 'this-1', 'this', 'this server starts on the previous release\'s database')
            model(2, 'this')
            refused_client(2, 'previous')
            carried(2, 'this', 'previous', sessions_move)
            reads(2, 'this', 'A', state='previous')
            sign_in(2, 'this')
            reads(2, 'this', 'A')
            # Bearer whoami still uses MCP, but a CLI first checks /api/versions on its own wire.
            old = cli('previous', 'whoami', '--auth', 'bearer', '--json', token=root / 'first-token')
            check('step 2: the previous CLI cannot pass the version probe',
                  old.returncode == EXIT_PROTOCOL and b'protocol-error' in old.stderr and not old.stdout, said(old))
            check('step 2: token 1 is accepted as a bearer credential through this CLI', *accepted('this', root / 'first-token'))
            send(2, 'B', this_server, ['third question, of this release', 'fourth ✓ answer'])
            for state in ('this', 'previous'):
                reads(2, 'this', 'B', state=state)
            mint['request'] = str(uuid.uuid4())
            minted = cli('this', 'rpc', '--file', '-', '--yes', '--secret-out', str(root / 'second-token'), '--request-id', mint['request'], '--json',
                         stdin=json.dumps({'MintToken': {'name': 'rehearsal-second', 'scopes': ['Read']}}).encode())
            check('step 2: token 2 (Read) is issued through this CLI (rpc MintToken with a request id)', minted.returncode == 0 and (root / 'second-token').exists(), said(minted))
            mint['reply'] = json.loads(minted.stdout)['Token']['result']  # the CLI prints it without the secret, which is in the file alone
            second = mint['token'] = mint['reply']['token']['id']
            check('step 2: token 1, token 2 and the configured token have three distinct ids', len({first, second, ingest_id}) == 3, (first, second, ingest_id))
            check('step 2: token 2 is accepted as a bearer credential', *accepted('this', root / 'second-token'))
            at_2 = listed('this')
            check('step 2: this server lists token 1, token 2 and the configured token', all(identifier in at_2 for identifier in (first, second, ingest_id)), sorted(at_2))
            told(tokens_move, 'step 2: token 1 and the configured token are listed with their creation times of step 1, kept to the microsecond',
                 all(at_2[identifier]['createdAt'] == to_microsecond(at_1[identifier]['createdAt']) for identifier in (first, ingest_id)), times(at_2, (first, ingest_id)))
            receipt(2, 'this')
            spaces(2)
            ledger('step 2: the ledger of migrations after this release\'s start')
            if MODEL_CHANGE:
                record('step 2: the keys in which this server\'s declared embedding identity is another than the previous server\'s', differing)
                change_records(2)
            else:
                # same-model: no start retargets. The check below reads the record only where 040 is of the difference.
                retargetings = psql('-At', '-c', RETARGETINGS)
                record('step 2: how many retargetings the database records (the rows of ch_embedding_space_changes)',
                       retargetings.stdout.strip() if retargetings.returncode == 0 else retargetings.stderr.strip()[:300])
            text_spaces = sql(TEXT_SPACE) if 44 in difference else []
            closed = [f'an embedding space of the form text is registered: {row}' for row in text_spaces]
            if 40 in difference:
                closed += [f'a second embedding space of an annotation identity is registered: {row}' for row in sql(SECOND_SPACE)]
                closed += [f'the database holds the record of a retargeting: {row} of them' for row in sql(RETARGETINGS) if row != '0']
            stop()
            if closed:
                for reason in closed:
                    print('closed -', reason, flush=True)
                if text_spaces and gated:
                    refusal('step 2, closed', 'on a database with a space of the form text (its source at PREVIOUS_REV has the refusal of the gate of the stored form)', GATE)
                else:
                    print('closed - the previous server is not started: ' + ('it has no gate of the stored form (its source at PREVIOUS_REV has no such refusal), and the texts alone keep it from this database'
                                                                         if text_spaces else 'after a start that retargets no process of an earlier release is started'), flush=True)
                raise Closed(closed)
            if 44 in difference:
                check('step 2: the way back is open: no embedding space of the form text is registered', True)
            if 40 in difference:
                check('step 2: the way back is open: no second embedding space of an annotation identity is registered, and no start retargeted', True)
            if 44 not in difference and 40 not in difference:
                record('step 2: the way back', 'no check of the texts binds: neither migration 040 nor 044 is of the difference')

            # 3. The previous server on the upgraded database, no way back applied.
            if required:
                refusal('step 3', 'on the upgraded database, with no way back applied', REFUSAL)
            else:
                before = recorded_shape()
                start(3, 'previous-2', 'previous', 'the previous server starts on the upgraded database, with no way back applied')
                model(3, 'previous')
                stop()
                after = recorded_shape()
                record('step 3: what the previous release\'s start changed of the schema public (relations, columns, defaults, constraints; the definitions of views, indexes, triggers '
                       'and functions) and of the tables\' row counts',
                       changed(before, after) if isinstance(before, list) and isinstance(after, list) else f'not read: {before if isinstance(before, str) else after}')
                ledger('step 3: the ledger of migrations after the previous release\'s start')
                if MODEL_CHANGE:
                    spaces(3)
                    change_records(3)

            # 4. The ways back that the difference requires, the newest first.
            for number in required:
                down(number)
            if not required:
                record('step 4: the ways back', 'none is required by the difference')

            # 5. The previous server again.
            start(5, 'previous-3', 'previous', 'the previous server starts' + (' after the ways back' if required else ' again'))
            model(5, 'previous')
            if MODEL_CHANGE:
                spaces(5)
                change_records(5)
            carried(5, 'previous', 'previous', sessions_move)
            for name in ('A', 'B'):
                reads(5, 'previous', name)
            # Tokens, here and at step 6. Asserted for every pair, from CONTRACT.md: an issued token with the scope Read is
            # a bearer credential of its owner on POST /mcp, the route of `whoami --auth bearer` ("HTTP/auth": "`POST
            # /mcp`: bearer ONLY, Read scope"; "Account HTTP v1", `POST /tokens`: "The token is scoped to the
            # authenticated owner"; "Job operations for tokens": MCP `whoami` carries "the token's typed scopes"), and a
            # revoked issued token stays in its owner's list, as revoked ("Account HTTP v1", `GET` root: `revoked:boolean`,
            # "Of an owner's revoked issued tokens the 100 newest are kept"; `POST /tokens/{id}/revoke`). Of the text of
            # migration 035 alone, so asserted where 035 is of the difference and recorded elsewhere (told): the creation
            # times, and that a revoked token is refused as a bearer credential on that route: CONTRACT.md says a revoked
            # credential is 401 `unauthorized` of POST /api/jobs/v1 only.
            at_5 = listed('previous')
            told(tokens_move, 'step 5: token 1 and the configured token are listed with the creation times that this release listed at step 2',
                 all(identifier in at_5 and at_5[identifier]['createdAt'] == at_2[identifier]['createdAt'] for identifier in (first, ingest_id)), times(at_5, (first, ingest_id)))
            told(tokens_move, 'step 5: token 2 is listed with its id, its name, its scopes and its creation time of step 2, not revoked',
                 second in at_5 and named(at_5[second]) == named(at_2[second]) and not at_5[second]['revoked'], at_5.get(second))
            for number, name in ((1, 'first-token'), (2, 'second-token')):
                check(f'step 5: token {number} is accepted as a bearer credential by the previous server', *accepted('previous', root / name))
            receipt(5, 'previous')
            refused_client(5, 'this')
            carried(5, 'previous', 'this', False)
            for name in ('A', 'B'):
                reads(5, 'previous', name, False, state='this')
            ok('previous', 'tokens', 'revoke', second, '--yes')
            check('step 5: the previous CLI revokes token 2, and the previous server lists it revoked', listed('previous')[second]['revoked'])
            stop()

            # 6. This server again.
            start(6, 'this-2', 'this', 'this server starts again')
            model(6, 'this')
            refused_client(6, 'previous')
            if MODEL_CHANGE:
                spaces(6)
                change_records(6)
            for state in ('this', 'previous'):
                carried(6, 'this', state, sessions_move)
            for state in ('this', 'previous'):
                for name in ('A', 'B'):
                    reads(6, 'this', name, state=state)
            at_6 = listed('this')
            check('step 6: token 2, which the previous release revoked, is listed revoked', second in at_6 and at_6[second]['revoked'], at_6.get(second))
            answer = cli('this', 'whoami', '--auth', 'bearer', '--json', token=root / 'second-token')
            told(tokens_move, 'step 6: the revoked token 2 is refused as a bearer credential (exit 3)', answer.returncode == EXIT_AUTH, said(answer))
            told(tokens_move, 'step 6: token 1 is listed, not revoked, with its creation time of step 5',
                 first in at_6 and not at_6[first]['revoked'] and at_6[first]['createdAt'] == at_5[first]['createdAt'], at_6.get(first))
            check('step 6: token 1 is accepted as a bearer credential', *accepted('this', root / 'first-token'))
            receipt(6, 'this')
            stop()
            status, closed_by = 'passed', []
        except Closed as reasons:
            status, closed_by = 'closed', list(reasons.args[0])
        except BaseException:
            for log in sorted(root.glob('*.log')):
                print(f'--- {log.name} (tail)', log.read_text(errors='replace')[-3000:], sep='\n', flush=True)
            raise
        finally:
            for server in STARTED:
                server.stop()
    print(json.dumps(dict(status=status, rehearsedUpgrade=REHEARSED_UPGRADE, earlierSpace=EARLIER_SPACE, checks=len(checks), recorded=len(records), closedBy=closed_by, previousRev=PREVIOUS_REV, difference=difference,
                          waysBack=[WAYS_BACK[number][0] for number in required], takenAsNeedingNone=needing_none, thisServer=str(THIS_SERVER), thisCli=str(THIS_CLI),
                          previousServer=str(PREVIOUS_SERVER), previousCli=str(PREVIOUS_CLI))), flush=True)
    if status == 'closed':
        raise SystemExit(EXIT_CLOSED)


main()
PY
)"
