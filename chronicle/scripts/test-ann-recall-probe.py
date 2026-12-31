#!/usr/bin/env python3
"""The recall probe (ann-recall-probe.py) on an embedding space of the stored form `text`, against an owned PostgreSQL
cluster and the native server built from this tree. See chronicle/scripts/test-ann-recall-probe.sh, which runs both steps:

  test-ann-recall-probe.py build    the cluster, what the service sends for a search by meaning, the planted archive
  test-ann-recall-probe.py check    the probe against it; may be run again over a built directory

What is held, and by what. The probe's leg is the text of the service's statement: `check` reads, from the log of
its cluster, the statement that the native server sent for an MCP search by meaning (`build` asked one under each
value of the deployment's `indexing.defaultEnabled`) and the statements that the probe sent, and holds the probe's to
begin with the service's, to the character, through the service's relation `ranked`, and to name no table after it.
What the probe finds exactly, and whom it may find, is held against a ranking of this script's own over its own table
of the pieces that it planted to be found (`rp_shown`), by pgvector's operator and the order of equal distances that
the contract gives (session, the piece's place, the piece's id). Neither holds a copy of a statement of the probe."""
import hashlib, json, os, re, secrets, signal, socket, stat, struct, subprocess, sys, threading, time, urllib.error, urllib.request, uuid
from contextlib import closing
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[2] / 'scripts'))
from ueba_fixture import MEDIA_TYPE, UebaFixture

assert len(sys.argv) == 2 and sys.argv[1] in ('build', 'check'), 'usage: test-ann-recall-probe.py build|check'
STEP = sys.argv[1]
PG = Path(os.environ['POSTGRES_HOME']) / 'bin'
DATA = Path(os.environ['RECALL_PROBE_DATA_DIR'])
SOCKETS = Path(os.environ.get('TMPDIR', '/tmp'))
PROBE = Path(__file__).with_name('ann-recall-probe.py')
DIMENSIONS = 256
WORK_MEM = '64MB'            # the service role's, as the team deployment's
# The accounts. READER reads its own sessions and those of the members of its group; of them MEMBER's are found,
# DISABLED is no enabled user and UNINDEXED has turned its indexing off. STRANGER and ALONE share no group with it.
# ALONE has one session of 60 pieces: every leg of it is short (a leg in strict order gives no more than exist, and
# may give fewer: an entry that the walk finds after a farther one is left out). EMPTY has no session.
READER, MEMBER, STRANGER, DISABLED, UNINDEXED, ALONE, EMPTY = 'rp-alice', 'rp-bob', 'rp-carol', 'rp-dave', 'rp-erin', 'rp-zoe', 'rp-yan'
ACCOUNTS = (READER, MEMBER, STRANGER, DISABLED, UNINDEXED, ALONE, EMPTY)
# The role of the service, and the read-only role that the probe connects as; the cluster logs every statement of both.
SERVICE_ROLE, PROBE_ROLE = 'chronicle', 'rp_probe'
LOG_LINE_PREFIX = 'rp-check %p %l [%u] '
LOG_LINE = re.compile(r'rp-check (\d+) (\d+) \[(.*?)\] ([A-Z]+):  (.*)', re.S)
# A statement as log_statement writes it: of the simple protocol, or an execution of the extended one (the service's
# driver, and the probe's bound statements). A later fetch from the same portal is no further execution.
EXECUTION = re.compile(r'(?:statement|execute (?!fetch from )[^:]+): (.*)', re.S)
# What tells the service's leg through the index among the statements of a search (PieceRetrieval.admittedPiece of a
# row `ch`, as chronicle/scripts/ann-budget.py tells it), the relation that the service's statement gives the leg
# (PieceRetrieval.candidates), and the relation through which the probe takes the service's text (the fusion's
# `ranked`, which has each candidate's distance).
RETRIEVAL_INDEX, LEG_RELATION, LAST_RELATION = 'ch.session_id IN (SELECT a.id FROM admitted a)', 'ann', 'ranked'
# A setting of the index scan, as the service's driver and the probe's psql send one; and a setting of the limit of
# the statement that follows it, in milliseconds.
SCAN_SETTING = re.compile(r'SET LOCAL hnsw\.(\w+) = (\w+);?')
STATEMENT_LIMIT = re.compile(r"SET LOCAL statement_timeout = '(\d+)';?")
# What a statement that reads a block range of a table has, and what one that computes a distance has.
BLOCK_RANGE, DISTANCE = '.ctid', '<=>'
# A word of every planted text, which nothing that the probe prints may hold.
TEXT_MARK = 'rpsecrettext'
EMBEDDING = dict(model='stub-embedding', revision='recall-probe', dimensions=DIMENSIONS, sendDimensions=False, queryPrefix='query: ', documentPrefix='passage: ')
SPACE_DESCRIPTOR = json.dumps(['embedding-space-v2', EMBEDDING['model'], EMBEDDING['revision'], EMBEDDING['dimensions'], EMBEDDING['sendDimensions'],
                               EMBEDDING['queryPrefix'], EMBEDDING['documentPrefix'], 'cosine'], separators=(',', ':'))
SPACE = hashlib.sha256(SPACE_DESCRIPTOR.encode()).hexdigest()
# Of the space (StoredVector.Text): its vector table and its reference table, its vector index and what that is built
# on and of, and the key of a text.
VECTORS, REFERENCES = f'ch_text_vectors_{SPACE[:32]}', f'ch_text_pieces_{SPACE[:32]}'
INDEX, INDEX_DEFINITION = f'{VECTORS}_hnsw', f'ON {VECTORS} USING hnsw (embedding halfvec_cosine_ops)'
# A second registered space and a profile of it, whose pieces the leg of SPACE may not give.
OTHER_SPACE, OTHER_PROFILE = hashlib.sha256(b'rp-other-space').hexdigest(), hashlib.sha256(b'rp-other-profile').hexdigest()
TOPICS, HEAVY_TOPICS = 400, 20
# The planted sessions: (first n, last n, owner, kind, the pieces of each heavy text). A session's id is made of its
# number n, so the sessions are ordered as their numbers are. A `regular` session has 100 pieces, each a text of its
# own, piece j on the topic (n + j) mod TOPICS: every session has a piece near every hundredth query. The others:
#   heavy            for each of the HEAVY_TOPICS first topics one text that many pieces of the session hold, its vector
#                    the topic's centroid: the nearest text of every query of the topic, held by more than 100 visible
#                    pieces of several sessions and of two owners, so that the 100th nearest piece of such a query is
#                    inside a run of equal distances;
#   heavy-tombstone  the same texts in a purged session of the reader, the first in the order of equal distances;
#   heavy-unordered  the same texts in a session half of whose search rows have no ordinal (a release before it);
#   tombstone        a purged session;
#   staged           a session with a second generation that is not the published one (100 pieces of each);
#   other-profile    a session published under a profile of OTHER_SPACE whose pieces have references in SPACE;
#   lineage          a session whose published generation is version 1 of a lineage: it holds the root's pieces 0 to 59
#                    (rows of another generation, by a segment), not the root's 60 to 99, and its own 60 to 109;
#   alone            ALONE's one session of 60 pieces.
SESSIONS = ((1, 1, READER, 'heavy-tombstone', 30), (2, 2, STRANGER, 'heavy', 20), (3, 3, READER, 'heavy-unordered', 10), (4, 4, READER, 'heavy', 50),
            (5, 5, MEMBER, 'heavy', 20), (6, 7, READER, 'heavy', 50), (100, 1099, READER, 'regular', 0), (1100, 1199, MEMBER, 'regular', 0),
            (1200, 1249, STRANGER, 'regular', 0), (1250, 1269, DISABLED, 'regular', 0), (1270, 1289, UNINDEXED, 'regular', 0), (1290, 1309, READER, 'tombstone', 0),
            (1310, 1329, READER, 'staged', 0), (1330, 1349, READER, 'other-profile', 0), (1350, 1369, READER, 'lineage', 0), (1400, 1400, ALONE, 'alone', 0))
# Who is to be found, by what was planted: the reader of a run and the deployment's default of an owner's indexing
# give the owners (READER has chosen indexing, UNINDEXED has refused it, MEMBER has chosen nothing), and of their
# sessions the pieces that the published generation of a session that is no tombstone holds, under a profile of SPACE.
SHOWN_OWNERS = {(READER, 'on'): (READER, MEMBER), (READER, 'off'): (READER,), (ALONE, 'on'): (ALONE,)}

checks = []


def check(label, ok, detail=''):
    checks.append((label, bool(ok)))
    print(('ok - ' if ok else 'not ok - ') + label + (f' ({detail})' if detail else ''), flush=True)


# ---------------------------------------------------------------- the stub model (loopback)

def embed(text):
    out, i = [], 0
    while len(out) < DIMENSIONS:
        out.extend(v / 2**31 - 1.0 for v in struct.unpack('>8I', hashlib.sha256(f'{i}:{text}'.encode()).digest())); i += 1
    return out[:DIMENSIONS]


class Stub(BaseHTTPRequestHandler):
    def log_message(self, *a): pass

    def reply(self, value):
        body = json.dumps(value).encode(); self.send_response(200); self.send_header('Content-Type', 'application/json')
        self.send_header('Content-Length', str(len(body))); self.end_headers(); self.wfile.write(body)

    def do_POST(self):
        request = json.loads(self.rfile.read(int(self.headers['Content-Length'])))
        if self.path == '/v1/chat/completions':
            source = json.loads(request['messages'][1]['content']); n = len(source['fragments'])
            parts = [{'kind': 'Problem', 'start': {'fragmentIndex': 0, 'scalarOffset': 0}, 'end': {'fragmentIndex': n, 'scalarOffset': 0},
                      'continuePrevious': source.get('previous') is not None, 'summary': 'Synthetic annotation', 'tags': ['synthetic']}]
            return self.reply({'choices': [{'message': {'role': 'assistant', 'content': json.dumps({'parts': parts})}, 'finish_reason': 'stop'}]})
        return self.reply({'data': [{'index': i, 'embedding': embed(t)} for i, t in enumerate(request['input'])]})


# ---------------------------------------------------------------- the owned cluster

def free_port():
    with socket.socket() as s:
        s.bind(('127.0.0.1', 0)); return s.getsockname()[1]


PORT = free_port()


def psql(sql, user='postgres', timeout=7200):
    out = subprocess.run([str(PG / 'psql'), '-X', '-h', str(SOCKETS), '-p', str(PORT), '-U', user, '-d', 'chronicle', '-v', 'ON_ERROR_STOP=1', '-qAt', '-F', '|'],
                         input=sql, text=True, capture_output=True, timeout=timeout)
    if out.returncode:
        raise RuntimeError(out.stderr[-3000:])
    return [line.split('|') for line in out.stdout.splitlines() if line]


def start_cluster(label):
    """The cluster, on a port and a socket directory of this run, with a server log of its own for the step."""
    log = DATA / f'postgres-{label}.log'
    log.unlink(missing_ok=True)
    subprocess.run([str(PG / 'pg_ctl'), '-D', str(DATA / 'pgdata'), '-l', str(log), '-o', f'-p {PORT} -k {SOCKETS}', '-w', 'start'], check=True, capture_output=True)
    return log


def stop_cluster():
    subprocess.run([str(PG / 'pg_ctl'), '-D', str(DATA / 'pgdata'), '-m', 'fast', '-w', 'stop'], capture_output=True)


def cluster():
    data = DATA / 'pgdata'
    subprocess.run([str(PG / 'initdb'), '-D', str(data), '-U', 'postgres', '--auth-local=trust', '--auth-host=scram-sha-256', '--no-locale', '-E', 'UTF8'],
                   check=True, capture_output=True)
    with (data / 'postgresql.conf').open('a') as conf:
        conf.write("listen_addresses='127.0.0.1'\nshared_buffers='2GB'\nmaintenance_work_mem='2GB'\nmax_parallel_maintenance_workers=4\nmax_wal_size='4GB'\n"
                   f"autovacuum=off\nfsync=off\nsynchronous_commit=off\nfull_page_writes=off\nlog_line_prefix='{LOG_LINE_PREFIX}'\nlog_parameter_max_length=0\n")
    log = start_cluster('build')
    password = secrets.token_urlsafe(24)
    (DATA / 'database-password').write_text(password + '\n'); (DATA / 'database-password').chmod(0o600)
    subprocess.run([str(PG / 'psql'), '-X', '-h', str(SOCKETS), '-p', str(PORT), '-U', 'postgres', '-d', 'postgres', '-v', 'ON_ERROR_STOP=1', '-q', '-v', f'pw={password}'],
                   input=f"CREATE ROLE {SERVICE_ROLE} LOGIN PASSWORD :'pw';\nCREATE ROLE {PROBE_ROLE} LOGIN;\nCREATE DATABASE chronicle OWNER {SERVICE_ROLE};\n",
                   text=True, check=True, capture_output=True)
    # The service's role as a deployment's (its timeouts, its work_mem); and of this check alone: the cluster logs
    # every statement of the service's role and of the probe's (ServerLog).
    psql("CREATE EXTENSION vector; CREATE EXTENSION pg_trgm;"
         f"ALTER ROLE {SERVICE_ROLE} IN DATABASE chronicle SET statement_timeout='30s'; ALTER ROLE {SERVICE_ROLE} IN DATABASE chronicle SET lock_timeout='35s';"
         f"ALTER ROLE {SERVICE_ROLE} IN DATABASE chronicle SET idle_in_transaction_session_timeout='60s'; ALTER ROLE {SERVICE_ROLE} IN DATABASE chronicle SET work_mem='{WORK_MEM}';"
         f"ALTER ROLE {SERVICE_ROLE} IN DATABASE chronicle SET log_statement='all'; ALTER ROLE {PROBE_ROLE} IN DATABASE chronicle SET log_statement='all';"
         # The read-only role has two defaults that a deployment's role may have and that the probe may not rest on: a
         # float8 is given in 15 significant digits, which do not read back as the same number; and a statement that
         # fails is logged with the values of its parameters.
         f"ALTER ROLE {PROBE_ROLE} IN DATABASE chronicle SET extra_float_digits=0;"
         f"ALTER ROLE {PROBE_ROLE} IN DATABASE chronicle SET log_parameter_max_length_on_error=-1;")
    assert psql("SELECT current_setting('extra_float_digits'), (0.1::float8+0.2::float8)::text", user=PROBE_ROLE) == [['0', '0.3']], 'the read-only role\'s float8 output'
    return log


class Holder:
    """A second connection of this script's, as the cluster's owner, in a transaction that has run `statement` and
    holds its locks until `release`, which rolls it back."""
    def __init__(self, statement):
        self.process = subprocess.Popen([str(PG / 'psql'), '-X', '-h', str(SOCKETS), '-p', str(PORT), '-U', 'postgres', '-d', 'chronicle', '-v', 'ON_ERROR_STOP=1', '-qAt'],
                                        stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True)
        self.process.stdin.write(f"BEGIN;\n{statement};\nSELECT 'held';\n"); self.process.stdin.flush()
        if self.process.stdout.readline().strip() != 'held':
            self.process.stdin.close(); self.process.wait(60)
            raise AssertionError(f'the lock was not taken: {self.process.stderr.read()[-500:]}')

    def release(self):
        try:
            self.process.stdin.write('ROLLBACK;\n'); self.process.stdin.close()
        except OSError: pass
        self.process.wait(60)


# ---------------------------------------------------------------- the server

class Server:
    """The native server on the cluster, with the deployment's default of an owner's indexing that `indexing` names."""
    def __init__(self, stub_origin, label, indexing):
        port = free_port(); self.origin = f'http://127.0.0.1:{port}'
        root = DATA / 'server'; root.mkdir(exist_ok=True); (root / 'home').mkdir(exist_ok=True)
        binary = os.environ['CHRONICLE_SERVER']
        if not (root / 'password-hash').exists():
            (root / 'password').write_text('synthetic-recall-probe\n'); (root / 'empty').write_text('')
            (root / 'password-hash').write_text(subprocess.run([binary, 'password-hash'], input='synthetic-recall-probe\n', text=True, capture_output=True, check=True).stdout)
            for name in ('ingest', 'read'):
                (root / f'token-{name}').write_text(secrets.token_urlsafe(32) + '\n'); (root / f'token-{name}').chmod(0o600)
        self.root = root
        config = json.loads(Path('chronicle/config.example.json').read_text())
        config.update(listenPort=port, allowedOrigin=self.origin, jdbcUrl=f'jdbc:postgresql://127.0.0.1:{PORT}/chronicle', databaseUser=SERVICE_ROLE,
                      databasePasswordFile=str(DATA / 'database-password'),
                      databaseLimits={'maxConnections': 12, 'maxQueued': 24, 'queueTimeoutMs': 5000, 'connectTimeoutMs': 5000, 'statementTimeoutMs': 30000,
                                      'lockTimeoutMs': 35000, 'idleTransactionTimeoutMs': 60000, 'socketTimeoutMs': 35000},
                      users=[dict(id=account, login=account, passwordHashFile=str(root / 'password-hash'), enabled=account != DISABLED) for account in ACCOUNTS],
                      staticTokens=[dict(id=str(uuid.UUID(int=1)), userId=READER, name='ingest', scopes=['Ingest'], tokenFile=str(root / 'token-ingest')),
                                    dict(id=str(uuid.UUID(int=2)), userId=READER, name='read', scopes=['Read'], tokenFile=str(root / 'token-read'))])
        config['indexing'] = dict(config['indexing'], defaultEnabled=indexing == 'on')
        for kind, path in (('annotation', '/v1/chat/completions'), ('embedding', '/v1/embeddings')):
            config[kind].update(endpoint=stub_origin + path, credentialFile=str(root / 'empty'), model=f'stub-{kind}', revision='recall-probe', timeoutSeconds=60)
        config['annotation'].update(maxResponseBytes=1048576)
        config['embedding'].update(EMBEDDING, maxResponseBytes=16 * 1024 * 1024)
        (root / f'{label}.json').write_text(json.dumps(config))
        log = (root / f'{label}.log').open('w')
        self.process = subprocess.Popen([binary, '-XX:MaxHeapSize=2g', 'serve', str(root / f'{label}.json')], stdout=log, stderr=subprocess.STDOUT,
                                        stdin=subprocess.DEVNULL, start_new_session=True, env=dict(os.environ, HOME=str(root / 'home')))
        try:
            self.ready(label)
        except BaseException:
            self.stop()
            raise

    def ready(self, label):
        probe = urllib.request.Request(self.origin + '/api/versions', headers={'Accept': MEDIA_TYPE})
        deadline = time.monotonic() + 600
        while True:
            assert self.process.poll() is None, (self.root / f'{label}.log').read_text()[-3000:]
            try:
                with urllib.request.urlopen(probe, timeout=1) as response:
                    assert response.status == 200 and response.headers.get_all('Content-Type') == [MEDIA_TYPE]
                    break
            except OSError: pass
            assert time.monotonic() < deadline, 'server readiness'
            time.sleep(0.3)

    def stop(self):
        if self.process.poll() is None:
            os.killpg(self.process.pid, signal.SIGTERM)
            try: self.process.wait(60)
            except subprocess.TimeoutExpired: os.killpg(self.process.pid, signal.SIGKILL); self.process.wait(10)

    def ingest(self, body):
        with closing(UebaFixture()) as wire:
            request = urllib.request.Request(self.origin + '/api/ingest', method='POST', data=wire.encode('chronicle', 'IngestRequest', body), headers={
                'Authorization': 'Bearer ' + (self.root / 'token-ingest').read_text().strip(), 'Content-Type': MEDIA_TYPE, 'Accept': MEDIA_TYPE})
            with urllib.request.urlopen(request, timeout=120) as response:
                assert response.status == 200 and response.headers.get_all('Content-Type') == [MEDIA_TYPE]
                receipt = wire.decode('chronicle', 'IngestReceipt', response.read(8192))
                assert receipt['requestId'] == body['requestId']
                return receipt

    def mcp(self, body):
        request = urllib.request.Request(self.origin + '/mcp', method='POST', data=json.dumps(body).encode(), headers={
            'Authorization': 'Bearer ' + (self.root / 'token-read').read_text().strip(), 'Content-Type': 'application/json', 'Accept': 'application/json, text/event-stream'})
        try:
            with urllib.request.urlopen(request, timeout=120) as r: return json.loads(r.read())
        except urllib.error.HTTPError as e: return json.loads(e.read() or b'null')

    def search(self):
        """MCP search_sessions of READER by meaning, without a filter: the result, or the failure."""
        data = self.mcp(dict(jsonrpc='2.0', id=str(uuid.uuid4()), method='tools/call',
                             params=dict(name='search_sessions', arguments=dict(query='kettle lantern harbor', mode='semantic', limit=20))))
        result = data['result']; text = json.loads(result['content'][0]['text'])
        return {'failure': text} if result['isError'] else text['Search']['result']


# ---------------------------------------------------------------- what was sent

class ServerLog:
    """The server log of the step's cluster, read forward: the statements of the two logged roles. A backend writes the
    line of a statement itself, before it runs the statement. A read ends the run where the log cannot be what was
    written: a line is neither a line of the prefix nor the continuation of one, or a backend's lines are not numbered
    one after another (lines were lost). A line that has no end yet is left for the next read. `lines`: every line
    that was read, of whatever kind: [backend, role, level, text]."""
    def __init__(self, path):
        self.path, self.offset, self.numbers, self.last, self.lines = path, 0, {}, None, []

    def read(self, where):
        """The statements sent since the last read, in the log's order: (backend, role, text)."""
        with self.path.open('rb') as log:
            log.seek(self.offset); data = log.read()
        data = data[:data.rfind(b'\n') + 1]; lines = data.decode().split('\n')[:-1]
        self.offset += len(data); records = []
        for line in lines:
            if line.startswith('\t'):
                assert self.last is not None, f'{where}: {self.path} begins with the continuation of a line'
                self.last[3] += '\n' + line[1:]; continue
            found = LOG_LINE.fullmatch(line)
            assert found, f'{where}: {self.path}: neither a line of the prefix nor a continuation: {line[:300]!r}'
            backend, number = int(found[1]), int(found[2])
            assert number in (1, self.numbers.get(backend, 0) + 1), f'{where}: {self.path}: line {number} of the backend {backend} follows its line {self.numbers.get(backend)}: lines were lost'
            self.numbers[backend] = number
            self.last = [backend, found[3], found[4], found[5]]; records.append(self.last)
        self.lines += records
        return [(backend, role, EXECUTION.fullmatch(text)[1]) for backend, role, level, text in records if level == 'LOG' and EXECUTION.fullmatch(text)]


def relations(statement):
    """The relations of a statement's WITH list, in their order: (name, the offset after the relation's closing
    parenthesis). None for a statement without such a list."""
    found, at = [], 5
    if not statement.startswith('WITH '):
        return found
    while True:
        opened = re.compile(r'([a-z_0-9]+) AS(?: MATERIALIZED)?\(').match(statement, at)
        if not opened:
            return found
        depth, at, quoted = 1, opened.end(), False
        while depth:
            character = statement[at]; at += 1
            if character == "'": quoted = not quoted
            elif not quoted: depth += (character == '(') - (character == ')')
        found.append((opened[1], at))
        if statement[at:at + 1] != ',':
            return found
        at += 1


def scan_settings(statements):
    """The settings of the index scan that the statements leave in force: the last value given to each."""
    return {found[1]: found[2] for text in statements for found in [SCAN_SETTING.fullmatch(text)] if found}


def limited(statements, most):
    """Whether each statement of one run of the probe that reads a relation was sent in a transaction that began read-only,
    directly after a setting of its statement limit to at most `most` milliseconds; and the number of such statements."""
    read_only, limit, reads, held = False, None, 0, True
    for text in statements:
        if text.startswith('BEGIN'):
            read_only = 'READ ONLY' in text
        found = STATEMENT_LIMIT.fullmatch(text)
        if not found and ' FROM ' in text:
            reads += 1; held = held and read_only and limit is not None and limit <= most
        limit = int(found[1]) if found else None
    return reads > 0 and held, reads


def legs_of(statements):
    """Of statements, those with the service's relation of the leg."""
    return [text for text in statements if any(name == LEG_RELATION for name, _ in relations(text))]


# ---------------------------------------------------------------- build

def registered():
    rows = psql(f"SELECT id,vector_form,to_regclass('{INDEX}') IS NOT NULL,to_regclass('{REFERENCES}') IS NOT NULL FROM ch_embedding_spaces")
    assert rows == [[SPACE, 'text', 't', 't']], f'the first start did not register the configured space in the form text with its two tables and its index: {rows}'


def accounts():
    """The reader's group (the reader, MEMBER, DISABLED, UNINDEXED), and the two owners who have chosen: the reader
    for its indexing, UNINDEXED against it. MEMBER has chosen nothing: the deployment's default decides for it."""
    group = uuid.UUID(int=7)
    key = lambda account: hashlib.sha256(account.encode()).hexdigest()
    psql(f"INSERT INTO ch_groups(id,owner,name) VALUES('{group}','{READER}','rp');"
         + ''.join(f"INSERT INTO ch_members(group_id,user_id) VALUES('{group}','{account}');" for account in (READER, MEMBER, DISABLED, UNINDEXED))
         + f"INSERT INTO ponygirls_indexing_preferences(service,owner_key,user_choice,admin_override,epoch) VALUES('chronicle','{key(READER)}',true,NULL,0),('chronicle','{key(UNINDEXED)}',false,NULL,1);")
    assert psql("SELECT id FROM ch_users WHERE NOT enabled") == [[DISABLED]], 'the configuration made one user that is not enabled'


def ingest_template(server):
    """One session of the reader that the server indexes and publishes itself: pieces as the release writes them."""
    texts = [(f'm{i} ' + 'background chunk words kettle lantern harbor meadow copper ' * 40)[:2000] for i in range(3)]
    raw = ''.join(json.dumps({'id': f'r{i}'}) + '\n' for i in range(len(texts))); digest = hashlib.sha256(raw.encode()).hexdigest()
    body = dict(requestId=str(uuid.uuid4()), source=dict(collectorNamespace='recall-probe', discoveryRootId='root', format='Pi', producerSessionId='template', subagentId=None),
                expectedRevision=0, digest=digest, completion='Quiescent', redacted=False,
                metadata=dict(title='template', project='main', workdir=None, gitRemote=None, gitBranch=None, gitCommit=None, producer='pi', model=None,
                              startedAt='2026-11-01T00:00:00Z', endedAt=None, tags=[]),
                messages=[dict(id=f'm{i}', parentId=None, role='user', text=t, timestamp='2026-11-01T00:00:00Z', recordIndex=i) for i, t in enumerate(texts)],
                files=[dict(path='session.jsonl', sha256=digest, content=raw)])
    receipt = server.ingest(body)
    deadline = time.monotonic() + 600
    while psql(f"SELECT count(*) FROM ch_sources s JOIN ch_search_chunks ch ON ch.session_id=s.id AND ch.generation=s.published JOIN {REFERENCES} r ON r.chunk=ch.id WHERE s.id='{receipt['sessionId']}'")[0][0] == '0':
        assert time.monotonic() < deadline, 'template publication'
        time.sleep(1)
    return receipt['sessionId']


def sent(log, server, where):
    """What the service sent for one search of the reader by meaning: the statement of its leg through the index, and
    the settings of the index scan in force for it."""
    log.read(where); answer = server.search(); deadline = time.monotonic() + 10; statements = []
    while True:
        statements += log.read(where)
        service = [(backend, text) for backend, role, text in statements if role == SERVICE_ROLE]
        legs = [(backend, text) for backend, text in service if RETRIEVAL_INDEX in text and DISTANCE in text]
        if legs and any(backend == legs[-1][0] and text in ('COMMIT', 'ROLLBACK') for backend, text in service[service.index(legs[-1]):]) or time.monotonic() > deadline:
            break
        time.sleep(0.05)
    assert 'failure' not in answer, f'{where}: the search failed: {answer}'
    assert len(legs) == 1, f'{where}: the service sent {len(legs)} statements of a leg through the index for one search'
    backend, leg = legs[0]
    before = [text for other, text in service[:service.index(legs[0])] if other == backend]
    last = max((i for i, text in enumerate(before) if text.startswith('BEGIN') or text in ('COMMIT', 'ROLLBACK')), default=-1)
    return dict(leg=leg, settings=scan_settings(before[last + 1:]))


def plant(template):
    """The archive (SESSIONS) beside the template session, in SQL: of each session its source, its generations and
    their chunks and search rows, and in the space's own two tables a vector for each text of an owner and a reference
    for each piece: the rows that a leg and the probe read. No revision, passage or job of them: the service is asked
    nothing after they are planted. A piece's vector is its topic's centroid and a uniform noise of 0.03 a component,
    a heavy text's the centroid itself, stored as the store writes one (its unit vector in 2-byte floats).
    `rp_piece` is every planted piece with what was planted of it; `rp_shown` the pieces to be found (SHOWN_OWNERS'
    owners; the template's are the reader's) with their stored vectors: the table of this script's own ranking."""
    session = "('00000000-0000-4000-8000-'||lpad(k.n::text,12,'0'))::uuid"
    generation = lambda tag: f"('00000000-0000-4000-{tag}000-'||lpad(k.n::text,12,'0'))::uuid"
    kinds = ','.join(f"({first},{last},'{owner}','{kind}',{copies})" for first, last, owner, kind, copies in SESSIONS)
    psql(f"""SET statement_timeout=0;
SELECT profile AS served FROM ch_index_profiles WHERE embedding_space='{SPACE}' \\gset
CREATE TABLE rp_topic AS SELECT t, l2_normalize((SELECT array_agg(random()*2-1) FROM generate_series(1,{DIMENSIONS}) WHERE t>=0)::vector) AS c FROM generate_series(0,{TOPICS - 1}) t;
CREATE TABLE rp_session AS SELECT k.n, {session} AS id, k.owner, k.kind, k.copies FROM (SELECT generate_series(x.first,x.last) AS n, x.owner, x.kind, x.copies
  FROM (VALUES {kinds}) x(first,last,owner,kind,copies)) k;
-- A session's generations: the published one (`main`), and of a staged and of a lineage session a second one; with
-- the ordinals of its pieces [lo, hi) and those of them that the published generation holds [seen_lo, seen_hi).
CREATE TABLE rp_generation AS
  SELECT k.n, {generation('9')} AS id, 'main' AS tag, CASE WHEN k.kind='lineage' THEN 60 ELSE 0 END AS lo, CASE k.kind WHEN 'lineage' THEN 110 WHEN 'alone' THEN 60 ELSE 100 END AS hi,
    CASE WHEN k.kind='lineage' THEN 60 ELSE 0 END AS seen_lo, CASE k.kind WHEN 'lineage' THEN 110 WHEN 'alone' THEN 60 ELSE 100 END AS seen_hi,
    CASE WHEN k.kind='lineage' THEN {generation('a')} END AS lineage, CASE WHEN k.kind='lineage' THEN 1 END AS lineage_version FROM rp_session k
  UNION ALL SELECT k.n, {generation('a')}, 'second', 0, 100, 0, CASE WHEN k.kind='lineage' THEN 60 ELSE 0 END,
    CASE WHEN k.kind='lineage' THEN {generation('a')} END, CASE WHEN k.kind='lineage' THEN 0 END FROM rp_session k WHERE k.kind IN ('staged','lineage');
CREATE TABLE rp_piece AS
  SELECT md5('rp:'||s.n||':'||g.tag||':'||j)::uuid AS chunk, s.n, s.id AS session, g.id AS generation, j AS ordinal, j AS search_ordinal, s.owner, (s.n+j)%{TOPICS} AS topic, false AS heavy,
    j>=g.seen_lo AND j<g.seen_hi AND s.kind NOT IN ('tombstone','other-profile') AS held
  FROM rp_session s JOIN rp_generation g ON g.n=s.n CROSS JOIN LATERAL generate_series(g.lo,g.hi-1) j WHERE s.kind NOT LIKE 'heavy%'
  UNION ALL SELECT md5('rp:'||s.n||':heavy:'||t||':'||c)::uuid, s.n, s.id, g.id, t+{HEAVY_TOPICS}*c, CASE WHEN s.kind='heavy-unordered' AND c>=5 THEN NULL ELSE t+{HEAVY_TOPICS}*c END, s.owner, t, true,
    s.kind<>'heavy-tombstone'
  FROM rp_session s JOIN rp_generation g ON g.n=s.n CROSS JOIN generate_series(0,{HEAVY_TOPICS - 1}) t CROSS JOIN LATERAL generate_series(0,s.copies-1) c WHERE s.kind LIKE 'heavy%';
ALTER TABLE rp_piece ADD COLUMN text text;
UPDATE rp_piece SET text = CASE WHEN heavy THEN '{TEXT_MARK} heavy '||topic ELSE '{TEXT_MARK} '||chunk END;
CREATE TABLE rp_text AS SELECT DISTINCT ON (p.owner, p.text) p.owner, sha256(convert_to(p.text,'UTF8')) AS text_key,
    CASE WHEN p.heavy THEN l2_normalize(t.c) ELSE l2_normalize(t.c + noise.r*array_fill(0.03::real,ARRAY[{DIMENSIONS}])::vector) END::halfvec({DIMENSIONS}) AS embedding
  FROM rp_piece p JOIN rp_topic t ON t.t=p.topic CROSS JOIN LATERAL (SELECT array_agg(random()*2-1)::vector AS r FROM generate_series(1,{DIMENSIONS}) WHERE p.topic>=0) noise
  ORDER BY p.owner, p.text;
BEGIN;
INSERT INTO ch_embedding_spaces(id,descriptor,vector_form) VALUES('{OTHER_SPACE}','["embedding-space-v2","rp-other","1",{DIMENSIONS},false,"","","cosine"]'::jsonb,'piece');
INSERT INTO ch_index_profiles(profile,embedding_space,policy,descriptor) VALUES('{OTHER_PROFILE}','{OTHER_SPACE}','ContextAwareProblemsV1','["rp-other"]'::jsonb);
INSERT INTO ch_sources(id,owner,source_key,revision,published,tombstone)
  SELECT s.id,s.owner,'rp-'||s.n,1,g.id,s.kind IN ('tombstone','heavy-tombstone') FROM rp_session s JOIN rp_generation g ON g.n=s.n AND g.tag='main';
INSERT INTO ch_generations(id,session_id,revision,profile,passage_format,passage_count,run_id,lineage,lineage_version)
  SELECT g.id,s.id,1,CASE WHEN s.kind='other-profile' THEN '{OTHER_PROFILE}' ELSE :'served' END,CASE WHEN g.lineage_version>=1 THEN 'ContextAwareProblemsLineage' ELSE 'ContextAwareProblems' END,
    0,gen_random_uuid(),g.lineage,g.lineage_version FROM rp_generation g JOIN rp_session s ON s.n=g.n ORDER BY g.tag DESC;
-- A lineage session's segments of pieces: the root's 0 to 59 since its version 0 and still, its 60 to 99 until
-- version 1, and from version 1 on the pieces 60 to 109 of the generation of that version.
INSERT INTO ch_lineage_segments(lineage,origin,kind,since,until,lo_major,lo,hi_major,hi)
  SELECT g.lineage,x.origin,'piece',x.since,x.until,0,x.lo,0,x.hi FROM rp_generation g JOIN rp_generation root ON root.n=g.n AND root.tag='second'
    CROSS JOIN LATERAL (VALUES (root.id,0,NULL::int,0,60),(root.id,0,1,60,100),(g.id,1,NULL,60,110)) x(origin,since,until,lo,hi) WHERE g.tag='main' AND g.lineage IS NOT NULL;
INSERT INTO ch_chunks(id,generation,value,document,embedding,ordinal)
  SELECT p.chunk,p.generation,jsonb_build_object('id',p.chunk,'sessionId',p.session,'text',p.text,'summary','','tags','[]'::jsonb,'spans','[]'::jsonb,'score',0),NULL,NULL,p.ordinal FROM rp_piece p;
DROP INDEX {INDEX};
INSERT INTO {VECTORS}(owner,text_key,embedding) SELECT owner,text_key,embedding FROM rp_text;
INSERT INTO {REFERENCES}(chunk,owner,text_key) SELECT p.chunk,p.owner,sha256(convert_to(p.text,'UTF8')) FROM rp_piece p;
INSERT INTO ch_search_chunks(id,generation,session_id,revision,profile,document,embedding,ordinal)
  SELECT p.chunk,p.generation,p.session,1,g.profile,NULL,NULL,p.search_ordinal FROM rp_piece p JOIN ch_generations g ON g.id=p.generation;
COMMIT;
CREATE INDEX {INDEX} {INDEX_DEFINITION};
CREATE TABLE rp_shown AS
  SELECT p.chunk, p.session, p.search_ordinal AS ordinal, p.owner, t.text_key, t.embedding FROM rp_piece p JOIN rp_text t ON t.owner=p.owner AND t.text_key=sha256(convert_to(p.text,'UTF8')) WHERE p.held
  UNION ALL SELECT ch.id, ch.session_id, ch.ordinal, r.owner, r.text_key, v.embedding FROM ch_search_chunks ch JOIN {REFERENCES} r ON r.chunk=ch.id
    JOIN {VECTORS} v ON v.owner=r.owner AND v.text_key=r.text_key JOIN ch_sources s ON s.id=ch.session_id AND s.published=ch.generation WHERE s.id='{template}';
GRANT USAGE ON SCHEMA public TO {PROBE_ROLE};
GRANT SELECT ON ALL TABLES IN SCHEMA public TO {PROBE_ROLE};
VACUUM ANALYZE;
""")
    assert psql(f"SELECT count(*)>0 FROM rp_shown WHERE session='{template}'") == [['t']], 'the template session has no piece with a vector of the space'


def build():
    assert not DATA.exists() or not any(DATA.iterdir()), f'{DATA} must be new or empty'
    DATA.mkdir(parents=True, exist_ok=True)
    stub = ThreadingHTTPServer(('127.0.0.1', 0), Stub); threading.Thread(target=stub.serve_forever, daemon=True).start()
    stub_origin = f'http://127.0.0.1:{stub.server_address[1]}'
    log = ServerLog(cluster()); server, product = None, {}
    try:
        # The service under each default of an owner's indexing, the configuration's one literal of the statement:
        # one search of the reader, who has a member of its group with its indexing off, and what it sent.
        for indexing in ('on', 'off'):
            server = Server(stub_origin, f'indexing-{indexing}', indexing)
            if indexing == 'on':
                registered(); accounts(); template = ingest_template(server)
            product[indexing] = sent(log, server, f'the search under indexing.defaultEnabled {indexing}')
            server.stop(); server = None
        plant(template)
        (DATA / 'product.json').write_text(json.dumps(product))
    finally:
        if server: server.stop()
        stop_cluster(); stub.shutdown()
    print(json.dumps(dict(built=str(DATA), pieces=dict(planted='rp_piece', shown='rp_shown'))), flush=True)


# ---------------------------------------------------------------- check

printed = []    # of each run of the probe: (its command, its reader, what it printed)


def probe(log, *arguments, reader=READER):
    """One run of the probe as the read-only role: its process, and the statements that the role sent for it."""
    log.read('before a run of the probe')
    environment = dict(os.environ, PGHOST=str(SOCKETS), PGPORT=str(PORT), PGDATABASE='chronicle', PGUSER=PROBE_ROLE, PATH=f'{PG}:{os.environ["PATH"]}')
    run = subprocess.run([sys.executable, str(PROBE), *arguments], env=environment, capture_output=True, text=True, timeout=3600)
    printed.append((arguments[0], reader, run.stdout + run.stderr))
    return run, [text for _, role, text in log.read('after a run of the probe') if role == PROBE_ROLE]


def measure(log, name, reader, indexing, *more):
    out = DATA / f'{name}.json'
    out.unlink(missing_ok=True)
    arguments = ['measure', '--reader', reader, '--work-mem', WORK_MEM, '--out', str(out)] + (['--indexing-default', indexing] if indexing else []) + list(more)
    run, statements = probe(log, *arguments, reader=reader)
    (DATA / f'{name}.screen').write_text(run.stdout + run.stderr)
    return run, statements, json.loads(out.read_text()) if out.exists() else None


def ranking(reader, indexing, vectors):
    """This script's own exact ranking: for each query vector the 100 nearest pieces of those planted to be found by
    `reader` under `indexing`, by pgvector's distance of the stored vectors and then the session, the piece's place
    in it (none: last) and the piece's id. Per query [(piece, distance)]; and the number of such pieces."""
    owners = ','.join(f"'{owner}'" for owner in SHOWN_OWNERS[reader, indexing])
    values = ','.join(f"({i},'{vector}'::halfvec({DIMENSIONS}))" for i, vector in enumerate(vectors))
    rows = psql(f"SET statement_timeout=0; SELECT q.i, row_number() OVER (PARTITION BY q.i ORDER BY x.d, x.session, x.ordinal, x.chunk), x.chunk, x.d "
                f"FROM (VALUES {values}) q(i, v) CROSS JOIN LATERAL (SELECT s.chunk, s.session, s.ordinal, s.embedding <=> q.v AS d FROM rp_shown s "
                f"WHERE s.owner IN ({owners}) ORDER BY d, s.session, s.ordinal, s.chunk LIMIT 100) x") if vectors else []
    lists = [[] for _ in vectors]
    for i, place, chunk, distance in sorted(rows, key=lambda row: (int(row[0]), int(row[1]))):
        lists[int(i)].append((chunk, float(distance)))
    return lists, int(psql(f"SELECT count(*) FROM rp_shown WHERE owner IN ({owners})")[0][0])


def held_to_service(label, statements, result, product):
    """The probe's legs against the service's statement: each begins with the service's text through the relation
    LAST_RELATION and names no table after it; one for each query; under the service's settings of the index scan."""
    service = product['leg']
    ends = dict(relations(service))
    if LEG_RELATION not in ends or LAST_RELATION not in ends:
        return check(f'{label}: the service\'s statement of the leg has the relations {LEG_RELATION} and {LAST_RELATION}, through which the probe takes it', False, f'it has {sorted(ends)}')
    head, legs = service[:ends[LAST_RELATION]], legs_of(statements)
    wrong = [text for text in legs if not text.startswith(head) or '(' in text[len(head):] or 'ch_' in text[len(head):]]
    detail = ''
    if wrong:
        common = os.path.commonprefix([head, wrong[0]])
        detail = f'the first difference at character {len(common)} of {len(head)}: the service has {head[len(common) - 40:len(common) + 60]!r}, the probe {wrong[0][len(common) - 40:len(common) + 60]!r}'
    check(f'{label}: every leg that the probe sent is the service\'s statement to the character through its relation {LAST_RELATION}, and names no table after it',
          legs and not wrong, detail or f'{len(legs)} legs')
    check(f'{label}: the probe sent one leg for each query', result is not None and len(legs) == result['queries'], f'{len(legs)} legs')
    check(f'{label}: the probe\'s legs ran under the service\'s settings of the index scan', scan_settings(statements) == product['settings'],
          f'the service {product["settings"]}, the probe {scan_settings(statements)}')


def held_to_ranking(label, result, reader, indexing):
    """What the probe saved of a baseline against this script's ranking: the pieces counted, the queries, and each
    query's exact nearest 100 in their order, with their distances."""
    if result is None:
        return check(f'{label}: the probe wrote a result', False)
    queries = result.get('queryVectors') or []
    own, shown = ranking(reader, indexing, [q['vector'] for q in queries])
    check(f'{label}: the probe counts the visible pieces that were planted to be found', result['visibleRows'] == shown, f'{result["visibleRows"]} counted, {shown} planted')
    sources = [tuple(q['sourceText']) for q in queries]
    stored = {(owner, key): vector for owner, key, vector in psql(
        "SELECT DISTINCT s.owner, encode(s.text_key,'hex'), s.embedding::text FROM rp_shown s WHERE s.owner IN (" + ','.join(f"'{owner}'" for owner in SHOWN_OWNERS[reader, indexing])
        + ") AND encode(s.text_key,'hex') IN (" + ','.join(f"'{key}'" for _, key in sources if re.fullmatch('[0-9a-f]{64}', key)) + ")")} if sources else {}
    check(f'{label}: every query is the stored vector of a text that a piece to be found holds, each text once',
          len(set(sources)) == len(sources) == result['queries'] and all(stored.get(source) == q['vector'] for source, q in zip(sources, queries)),
          f'{len(sources)} queries, {len(set(sources))} texts, {sum(source in stored for source in sources)} of them of pieces to be found')
    saved = [[(row, distance) for row, _, distance in neighbours] for neighbours in result.get('exactNeighbours') or []]
    differing = [i for i, (mine, theirs) in enumerate(zip(own, saved)) if mine != theirs]
    inside = sum(1 for neighbours in own if len(neighbours) == 100 and sum(distance == neighbours[-1][1] for _, distance in neighbours) > 1)
    check(f'{label}: each query\'s exact nearest pieces are those of this script\'s ranking, in its order, with its distances', len(saved) == len(own) and not differing,
          f'{len(saved)} lists, {len(differing)} differ' + (f', the first for query {differing[0]} at place {next((p for p, pair in enumerate(zip(own[differing[0]], saved[differing[0]])) if pair[0] != pair[1]), "its end")}' if differing else '')
          + f'; for {inside} queries the 100th is inside a run of equal distances')
    return inside


def refused(label, run, out, *words, status=2):
    check(label, run.returncode == status and all(word in run.stderr + run.stdout for word in words) and not out.exists(),
          f'status {run.returncode}, file {"written" if out.exists() else "not written"}: {(run.stderr + run.stdout).strip()[-300:]!r}')


def checked():
    product = json.loads((DATA / 'product.json').read_text())
    log = ServerLog(start_cluster('check'))
    try:
        check('the service sent the same statement of the leg under both defaults but for one literal',
              product['on']['leg'] != product['off']['leg'] and len(product['on']['leg']) - len(product['off']['leg']) == len('true') - len('false'))

        # ---- the reader, a baseline of 200 queries
        label = f'{READER}, indexing default on'
        run, statements, baseline = measure(log, 'baseline', READER, 'on', '--verify-exact', '8')
        check(f'{label}: a baseline of 200 queries is measured', run.returncode == 0 and baseline is not None, f'status {run.returncode}: {run.stderr.strip()[-400:]!r}')
        held_to_service(label, statements, baseline, product['on'])
        inside = held_to_ranking(label, baseline, READER, 'on')
        check(f'{label}: the planted archive puts a 100th nearest piece inside a run of equal distances', inside and inside > 0, f'{inside} queries')
        if baseline is not None:
            mode = stat.S_IMODE((DATA / 'baseline.json').stat().st_mode)
            check(f'{label}: the result file is private', mode == 0o600, oct(mode))
            check(f'{label}: the result names its form, its schema and the commit of the service that the leg\'s text is of, which the screen shows too',
                  baseline.get('form') == 'text' and baseline['schema'] == 'text' and re.fullmatch(r'[0-9a-f]{40}', baseline.get('legOf', '')) and baseline['legOf'] in run.stdout,
                  f'{baseline.get("form")}, {baseline["schema"]}, {baseline.get("legOf")}')
            check(f'{label}: every leg is full and went through the vector index', baseline['legRows'] == [1000, 1000] and baseline['shortLegs'] == 0 and baseline['hnswScansPerLeg'][0] >= 1,
                  f'rows {baseline["legRows"]}, scans {baseline["hnswScansPerLeg"]}')
            check(f'{label}: a run that is given no --lock-seconds waits for a lock for no more than the default of 5 s', baseline['limits']['lock_timeout'] == '5s', baseline['limits'])
            check(f'{label}: the sessions of the other embedding space are counted and named on the screen',
                  baseline['admittedSessions']['otherSpaces'] == 20 and 'published under another embedding space' in run.stdout + run.stderr, baseline['admittedSessions'])
        held, reads = limited(statements, 300 * 1000)
        check(f'{label}: each of the run\'s statements that read a relation was sent in a read-only transaction, directly after its limit was set to no more than '
              'the statement limit of 300 s', held, f'{reads} statements')
        ranges = [text for text in statements if BLOCK_RANGE in text]
        told = re.search(r'exact pass: range 1 of (\d+) .* took ([0-9.]+) s; about ([0-9.]+) s for the other (\d+); ([0-9.]+) s of the budget left', run.stderr)
        check(f'{label}: the vector table is read in 16 block ranges, and after the first the screen has its seconds and those projected for the others',
              len(ranges) == 16 and told and (told[1], told[4]) == ('16', '15'), f'{len(ranges)} statements; {told[0] if told else run.stderr.strip()[-300:]!r}')

        # ---- the same queries again, and the comparison
        run, statements, after = measure(log, 'after', READER, 'on', '--queries-from', str(DATA / 'baseline.json'))
        same = after is not None and baseline is not None and all(after['recall'][k]['perQuery'] == baseline['recall'][k]['perQuery'] for k in ('10', '100'))
        turned = after['diagnostics']['turnover'] if after else {}
        check(f'{label}: an after run on the unchanged archive reuses the queries and gives the baseline\'s values, with no neighbour turned over',
              run.returncode == 0 and same and after['queriesFrom'] == baseline['queryDigest'] and all(turned[k]['entrants'] == 0 and turned[k]['exits'] == 0 for k in ('10', '100')),
              f'status {run.returncode}: {run.stderr.strip()[-300:]!r}')
        compared, _ = probe(log, 'compare', str(DATA / 'baseline.json'), str(DATA / 'after.json'))
        check(f'{label}: the comparison of the two finds no defect', compared.returncode == 0 and 'no defect by the rule' in compared.stdout, f'status {compared.returncode}: {compared.stdout.strip()[-300:]!r}')

        # ---- what the comparison and a reuse refuse
        if baseline is not None and after is not None:
            def altered(name, source, **changes):
                (DATA / f'{name}.json').write_text(json.dumps({key: value for key, value in dict(source, **changes).items() if value is not None}))
                return str(DATA / f'{name}.json')
            other = hashlib.sha256(b'rp-another-space').hexdigest()
            # A result as a run on a space of the form piece wrote it before the forms: no form named, schema l5.
            piece = altered('as-piece', after, form=None, schema='l5', legOf=None, indexingDefault=None)
            compared, _ = probe(log, 'compare', str(DATA / 'baseline.json'), piece)
            check('the comparison refuses a baseline of the form text with an after run of the form piece, and names both forms',
                  compared.returncode == 3 and 'form text' in compared.stdout and 'form piece' in compared.stdout, f'status {compared.returncode}: {compared.stdout.strip()[-300:]!r}')
            compared, _ = probe(log, 'compare', str(DATA / 'baseline.json'), altered('as-off', after, indexingDefault='off'))
            check('the comparison refuses two runs under different defaults of an owner\'s indexing', compared.returncode == 3 and 'indexingDefault' in compared.stdout,
                  f'status {compared.returncode}: {compared.stdout.strip()[-300:]!r}')
            # A comparison is given no reader: its refusal names no account at all.
            compared, _ = probe(log, 'compare', str(DATA / 'baseline.json'), altered('as-another-reader', after, reader=ALONE), reader='')
            check('the comparison refuses two runs of different readers, and its refusal names neither',
                  compared.returncode == 3 and 'reader' in compared.stdout and not any(account in compared.stdout + compared.stderr for account in ACCOUNTS),
                  f'status {compared.returncode}: {compared.stdout.strip()[-300:]!r}')
            for name, source, words in (('of-the-form-piece', altered('piece-baseline', baseline, form=None, schema='l5', legOf=None, indexingDefault=None), ('form piece', 'form text')),
                                        ('of-another-space', altered('other-baseline', baseline, space=other), (other,))):
                run, statements, result = measure(log, name, READER, 'on', '--queries-from', source)
                check(f'a run does not reuse a baseline {name.replace("-", " ")}: it is refused, with both named, before any scan',
                      run.returncode not in (0, 2) and all(word in run.stderr for word in words) and result is None and not any(DISTANCE in text for text in statements),
                      f'status {run.returncode}: {run.stderr.strip()[-300:]!r}')
        run, statements, result = measure(log, 'no-default', READER, None)
        check('a run on a space of the form text without --indexing-default is refused before any scan', run.returncode not in (0, 2) and '--indexing-default' in run.stderr
              and result is None and not any(DISTANCE in text for text in statements), f'status {run.returncode}: {run.stderr.strip()[-300:]!r}')
        run, statements, result = measure(log, 'schema-l5', READER, 'on', '--schema', 'l5')
        check('a schema that contradicts the space\'s form is refused before any scan', run.returncode not in (0, 2) and 'form text' in run.stderr
              and result is None and not any(DISTANCE in text for text in statements), f'status {run.returncode}: {run.stderr.strip()[-300:]!r}')

        # ---- the deployment's other default: MEMBER, who has chosen nothing, is not to be found
        label = f'{READER}, indexing default off'
        run, statements, off = measure(log, 'off', READER, 'off', '--trial', '--queries', '40', '--max-seconds', '120')
        check(f'{label}: a trial of 40 queries is measured', run.returncode == 0 and off is not None, f'status {run.returncode}: {run.stderr.strip()[-400:]!r}')
        held, reads = limited(statements, 120 * 1000)
        check(f'{label}: under a budget of 120 s, below the statement limit, each statement that read a relation had no more than the budget for its limit', held, f'{reads} statements')
        held_to_service(label, statements, off, product['off'])
        held_to_ranking(label, off, READER, 'off')

        # ---- a reader whose every leg is short: each exact list by the ranking of the sessions' pieces
        label = f'{ALONE}, whose 60 pieces are every leg'
        run, statements, alone = measure(log, 'alone', ALONE, 'on', '--trial', '--queries', '20', '--max-short', '20')
        check(f'{label}: a trial of 20 queries is measured', run.returncode == 0 and alone is not None, f'status {run.returncode}: {run.stderr.strip()[-400:]!r}')
        held_to_ranking(label, alone, ALONE, 'on')
        check(f'{label}: every leg has at most the 60 pieces and is counted short, and no block range is read for them',
              alone is not None and 1 <= alone['legRows'][0] <= alone['legRows'][1] <= 60 and alone['shortLegs'] == 20 and not any(BLOCK_RANGE in text for text in statements),
              alone and f'rows {alone["legRows"]}, short {alone["shortLegs"]}')
        run, statements, result = measure(log, 'alone-default', ALONE, 'on', '--trial', '--queries', '20')
        refused(f'{label}: more short legs than --max-short ends the run with nothing measured', run, DATA / 'alone-default.json', 'ABORTED', '--max-short')
        if alone is not None:
            run, statements, result = measure(log, 'of-another-reader', READER, 'on', '--queries-from', str(DATA / 'alone.json'))
            check(f'a run of {READER} does not reuse the baseline of {ALONE}: it is refused before anything is sent, and the refusal names no account but the run\'s reader',
                  run.returncode == 1 and 'reader' in run.stderr and ALONE not in run.stderr + run.stdout and result is None and not statements,
                  f'status {run.returncode}, {len(statements)} statements: {run.stderr.strip()[-300:]!r}')

        # ---- the bounds
        run, statements, result = measure(log, 'empty', EMPTY, 'on')
        refused(f'{EMPTY}, who has no session: the run is refused, the owners having no vector in the space yet', run, DATA / 'empty.json', 'ABORTED', 'no vector in the embedding space yet')
        check(f'{EMPTY}: refused before any scan', not any(DISTANCE in text or BLOCK_RANGE in text for text in statements), f'{len(statements)} statements')
        run, statements, result = measure(log, 'pass-bound', READER, 'on', '--queries-from', str(DATA / 'baseline.json'), '--exact-seconds', '0.001')
        refused('an --exact-seconds below the projection that follows the first block range ends the run there, with the projection', run, DATA / 'pass-bound.json',
                'ABORTED', 'exact pass', 'range 1 of 16')
        check('after the first block range nothing more of the vector table is read', len([text for text in statements if BLOCK_RANGE in text]) == 1,
              f'{len([text for text in statements if BLOCK_RANGE in text])} statements of a block range')
        run, statements, result = measure(log, 'statement-bound', READER, 'on', '--queries-from', str(DATA / 'baseline.json'), '--statement-seconds', '0.001')
        refused('a statement limit of a millisecond ends the run with nothing measured', run, DATA / 'statement-bound.json', 'ABORTED', 'timeout')
        run, statements, result = measure(log, 'budget', READER, 'on', '--queries-from', str(DATA / 'baseline.json'), '--max-seconds', '0.6')
        refused('a budget of 0.6 s ends the run with nothing measured', run, DATA / 'budget.json', 'ABORTED')
        # A limit below a millisecond would be sent as 0, which PostgreSQL reads as no limit.
        for option in ('--max-seconds', '--statement-seconds', '--lock-seconds', '--idle-seconds'):
            run, statements, result = measure(log, 'no-limit', READER, 'on', '--trial', '--queries', '20', option, '0.0005')
            check(f'{option} 0.0005, which would be sent as 0 and read as no limit, is refused in one sentence before anything is sent',
                  run.returncode == 1 and option in run.stderr and len(run.stderr.strip().splitlines()) == 1 and result is None and not statements,
                  f'status {run.returncode}, {len(statements)} statements: {run.stderr.strip()[-200:]!r}')
        # A lock that a statement waits for: the vector index's, held as a rebuild of the index holds it (here by the
        # index's move to the tablespace that it is in, which moves nothing and is rolled back). The first statement
        # that is planned over the vector table waits for it.
        holder = Holder(f'ALTER INDEX {INDEX} SET TABLESPACE pg_default')
        try:
            clock = time.monotonic()
            run, statements, result = measure(log, 'lock', READER, 'on', '--trial', '--queries', '20', '--lock-seconds', '1')
            waited = time.monotonic() - clock
        finally:
            holder.release()
        refused('a statement that waits for a lock for longer than --lock-seconds ends the run as the other limits do, with nothing measured', run, DATA / 'lock.json',
                'ABORTED', 'lock timeout')
        check('the run that waited for the lock under --lock-seconds 1 did not end before a second had passed', waited >= 1, f'{waited:.2f} s')

        # ---- what a run prints
        identifier = re.compile(r'[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}')
        vector = re.compile(r'\[-?[0-9][0-9.e+-]*(?:,\s*-?[0-9][0-9.e+-]*){3,}')
        hashes = sorted({found for _, _, text in printed for found in re.findall(r'[0-9a-f]{64}', text)})
        keys = {row[0] for row in psql("SELECT encode(text_key,'hex') FROM rp_shown WHERE encode(text_key,'hex') IN (" + ','.join(f"'{found}'" for found in hashes) + ") UNION "
                                       "SELECT encode(text_key,'hex') FROM rp_text WHERE encode(text_key,'hex') IN (" + ','.join(f"'{found}'" for found in hashes) + ")")} if hashes else set()
        telling = [(command, what) for command, reader, text in printed
                   for what, found in (('a UUID', identifier.search(text)), ('a vector', vector.search(text)), ('a word of a text', TEXT_MARK in text),
                                       ('another account', any(account in text for account in ACCOUNTS if account != reader)),
                                       ('a text\'s key', any(key in text for key in keys))) if found]
        check(f'nothing that {len(printed)} runs of the probe printed holds a UUID, a vector, a word or a key of a text, or an account other than its reader', printed and not telling, telling[:5])

        # ---- what the cluster's log holds of the runs: every statement of the probe's role as it was sent, without
        # the values of its parameters, and of a statement that failed its text again; the role's default would add
        # that statement's parameters.
        log.read('after the runs')
        mine = [(level, text) for _, role, level, text in log.lines if role == PROBE_ROLE]
        distance = re.compile(r'(?<![0-9.])[0-9]\.[0-9]{6,}')    # a number as PostgreSQL writes a distance: six decimal places or more
        telling = sorted({what for _, text in mine for what, found in (('a UUID', identifier.search(text)), ('a vector', vector.search(text)), ('a distance', distance.search(text))) if found})
        check(f'no line of the {len(mine)} that the cluster\'s log has of the probe\'s runs holds a vector, a distance or a UUID: no statement has one in its text', mine and not telling, telling)
        failed = [text for level, text in mine if level == 'STATEMENT' and '$1' in text]
        valued = [text[:100] for level, text in mine if level in ('CONTEXT', 'DETAIL') and re.search(r'\$\d+ = ', text)]
        check('a statement of the probe that failed with parameters bound to it is in the log without their values, under a role whose default is to log them',
              failed and not valued, f'{len(failed)} such statements; {valued[:2]}')
    finally:
        stop_cluster()
    failed = [label for label, ok in checks if not ok]
    print(json.dumps(dict(checks=len(checks), failed=len(failed))), flush=True)
    sys.exit(1 if failed else 0)


build() if STEP == 'build' else checked()
