#!/usr/bin/env python3
"""Semantic legs crowded by invisible index entries at production scale, on an embedding space of one stored form of
vectors, under one `work_mem` of the service's role: the script's two arguments. See
chronicle/scripts/test-ann-budget.sh, which runs it for each form under each of two regimes of that memory.

The script sends no statement of a vector leg. That the fixture crowds the product's leg it reads from the server
log of its own cluster, which has every statement of the service's role: for each request of each phase, the
statements of a vector leg that the service sent, in their order, must be the ones that SemanticLeg gives for the
phase (the fragments below LEG_MARKS; ServerLog, legs, asked, due). The script is its server's only client and sends
one request at a time: on that the statements of a leg between a request's two reads are taken for the request's."""
import base64, hashlib, json, os, re, secrets, signal, socket, struct, subprocess, sys, threading, time, urllib.error, urllib.request, uuid
from contextlib import closing
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[2] / 'scripts'))
from ueba_fixture import MEDIA_TYPE, UebaFixture

# The stored form of the vectors of the server's embedding space (StoredVector.scala; ch_embedding_spaces.vector_form).
# `piece`: a vector in each piece's rows, the index over the search rows; the form of a space that a release before the
# forms registered, which every deployed archive has until its first model change. `text`: one vector for each
# distinct text of an owner in a table of the space's own, which that space's index is over, and a reference for each
# piece; the form of every space that a start registers.
FORMS = ('piece', 'text')
assert len(sys.argv) == 3 and sys.argv[1] in FORMS and re.fullmatch(r'[1-9][0-9]*(kB|MB|GB)', sys.argv[2]), \
    f'usage: ann-budget.py {"|".join(FORMS)} <work_mem of the service\'s role: 64MB, 4MB>'
FORM = sys.argv[1]
# The `work_mem` that the service's role has in its database, which the run gives it. No default: it decides which of
# its two bounds ends a leg's first pass. The scan's memory is hnsw.scan_mem_multiplier (4,
# CandidatePolicy.scanMemoryMultiplier) times it: 16 MB under 4MB, which ends the walk of the vector index before
# hnsw.max_scan_tuples (200,000) can; 256 MB under 64MB, where the 200,000 entries end it.
WORK_MEM = sys.argv[2]
SERVER = Path(os.environ['CHRONICLE_SERVER'])
PG = Path(os.environ['POSTGRES_HOME']) / 'bin'
DATA = Path(os.environ['ANN_DATA_DIR']) / f'{FORM}-{WORK_MEM}'
SOCKETS = Path(os.environ.get('TMPDIR', '/tmp'))
INVISIBLE = int(os.environ.get('ANN_INVISIBLE_ROWS', '220000'))
HOLDERS = 8                  # open transactions holding the invisible rows (concurrent HNSW insertion)
DIMENSIONS = 768
BACKGROUND = 3000            # cloned sessions of 100 chunks
TOPIC_SESSIONS = 50          # of them on the query's topic
TOPICS = 400
LEG = 1000                   # SearchPolicy.candidatesPerLeg
QUERY = 'topicalpha'
# What tells the service's statements of a vector leg apart in the server log, which has each in the text that the
# server was sent: a parameter is `$n` there, so no fragment has one. LEG_MARKS are what a leg reads and sets: the
# distance operator of pgvector, which every statement that ranks pieces by a vector has; the table of the search
# rows, and the vector table and the reference table of a space of the form text (StoredVector.Text.vectors and
# pieces, of any space), which every leg and every count of a leg's visible set reads; a setting of the index scan.
# A statement that has one of them is one of OTHER_STATEMENTS or has exactly one of the fragments after them, each
# the shortest that tells its statement from the others, and the same in both stored forms unless it names them;
# and a statement that has one of the fragments is a statement of a leg whether it has a mark or not.
LEG_MARKS = ('<=>', 'ch_search_chunks', 'ch_text_vectors_', 'ch_text_pieces_', 'hnsw.')
# The statements of the script's seven requests that have a mark and are of no leg, each whole: the lock statement of
# a search of pieces through MCP (PostgresSearch.pieceLocks, Search.scala) and of a search by clauses by meaning
# (PostgresArchiveIndex.semanticLocks, ArchiveIndex.scala). The script's two requests of the Archive's list are by
# meaning and send none. A list request under a required field whose first term has a word query, which is of the
# default mode, sends PostgresArchiveIndex.hybridLocks before its count (PostgresArchiveIndex.execute): the script
# sends no such request, and that statement is not among these.
OTHER_STATEMENTS = ('LOCK TABLE ch_search_chunks,ch_revision_info,ch_lineage_segments IN ACCESS SHARE MODE',
                    'LOCK TABLE ch_revision_info,ch_search_chunks,ch_lineage_segments IN ACCESS SHARE MODE')
# The retrieval of pieces (PieceRetrieval.scala), which answers MCP search_sessions and the web's Search by clauses.
# Through the index: PieceRetrieval.admittedPiece of a row `ch` where the admission gives no select for one session,
# the admission inside the walk, which the way Index of PieceRetrieval.nearest alone has (the word leg has it of a
# row `w`). Where the admission gives the select (MCP search_sessions under a filter without a scope; the web's clause
# with a field and no field tag:) the walk tests the row by that select and its statement has no such fragment; the
# script's one Search by clauses has no field.
RETRIEVAL_INDEX = 'ch.session_id IN (SELECT a.id FROM admitted a)'
# Exactly, the way Sessions of PieceRetrieval.nearest. Of the form piece: what it selects of PieceRetrieval.pieces, the
# row's vector. Of the form text: the relation of the set's references, which the ranking of a set as a set makes
# (StoredVector.Text.ranked) and no other statement does: the scope's ranking and the Archive's operand rank piece
# by piece (StoredVector.Text.exact) and have no such relation.
RETRIEVAL_EXACT = {'piece': 'ch.embedding FROM admitted c', 'text': 'set_refs AS MATERIALIZED('}[FORM]
# The count of the admitted pieces: PieceRetrieval.count.
RETRIEVAL_COUNT = 'SELECT 1 FROM admitted c'
# An operand of the Archive (ArchiveIndex.scala, PostgresArchiveIndex.compile), which answers the Archive's list and a
# Search that is not answered by clauses. Through the index: PostgresArchiveIndex.indexPassTests.
OPERAND_INDEX = 'ch.session_id IN (SELECT c.id FROM corpus c'
# Exactly: the pass LegPass.Exact of compile, in both forms the distance selected of the operand's visible set, which
# is asked for from the sessions' side: of each admitted session of the corpus its search rows, in a lateral subquery
# (PostgresArchiveIndex.visibleRows).
OPERAND_EXACT = 'AS distance FROM corpus c CROSS JOIN LATERAL'
# The count of the operands' visible set, the same rows: PostgresArchiveIndex.visibleCount, which follows a pass
# through the index that came back short, and PostgresArchiveIndex.gatedCount, which a request under a required field
# sends before its legs (the same rows behind the gate of the retrieval's count); both have this fragment.
OPERAND_COUNT = 'SELECT 1 FROM corpus c CROSS JOIN LATERAL'
# A setting of the index scan, `SET LOCAL hnsw.<name> = <value>`: CandidateSql.configureStatements, SemanticLeg.configure
# and SemanticLeg.secondPass.
SCAN_SETTING = 'SET LOCAL hnsw.'
LEG_STATEMENTS = {'retrieval index': RETRIEVAL_INDEX, 'retrieval exact': RETRIEVAL_EXACT, 'retrieval count': RETRIEVAL_COUNT,
                  'operand index': OPERAND_INDEX, 'operand exact': OPERAND_EXACT, 'operand count': OPERAND_COUNT, 'setting': SCAN_SETTING}
# The two scan settings by which a pass through the index is told: in a first pass the service sets them from
# PostgresCandidatePolicy (maxScanTuples, scanMemoryMultiplier), in a second from its budget (SemanticLegBudget:
# secondScanTuples, secondScanMemoryMultiplier). The script has no copy of their values: it reads from the log what
# each pass ran under, and holds a request's later pass to settings that are each larger than its first pass's
# (`passes`, `later_passes_larger`). The second pass's deadline (secondPassMillis) is not among them: its statement
# is the one that tightens any transaction's statement timeout, and its value is a parameter, which the log does not
# have.
BUDGET = ('max_scan_tuples', 'scan_mem_multiplier')
# A pass through the index as `legs` names it where each of its two settings has a whole number: its kind, and the two.
INDEX_PASS = re.compile(r'(\w+ index) (\d+)/(\d+)')
# The statements that end a transaction, as the service's driver sends them, and the seconds for which `asked` waits
# for the one of a request's transaction after the request's answer.
TRANSACTION_ENDS = ('COMMIT', 'ROLLBACK')
WINDOW_SECONDS = 10
# The role of the service in the script's cluster, the only role whose statements the server logs, and what begins
# each line of that log: the marker, the backend's process id, the number of the line among the backend's, the role.
SERVICE_ROLE = 'chronicle'
LOG_LINE_PREFIX = 'ann-budget %p %l [%u] '
LOG_LINE = re.compile(r'ann-budget (\d+) (\d+) \[(.*?)\] ([A-Z]+):  (.*)', re.S)
# A statement as log_statement writes it: of the simple protocol, or an execution of the extended one, which the
# service's driver uses (`execute <unnamed>: …`, `execute S_1: …`). A later fetch from the same portal
# (`execute fetch from …`) is no further execution.
EXECUTION = re.compile(r'(?:statement|execute (?!fetch from )[^:]+): (.*)', re.S)
# The server's `embedding` block as far as it decides the embedding space, and that space as the server derives it
# (ponygirls.retrieval.EmbeddingSpace): its descriptor, and its id, the SHA-256 of the descriptor.
EMBEDDING = dict(model='stub-embedding', revision='ann-budget', dimensions=DIMENSIONS, sendDimensions=False, queryPrefix='query: ', documentPrefix='passage: ')
SPACE_DESCRIPTOR = json.dumps(['embedding-space-v2', EMBEDDING['model'], EMBEDDING['revision'], EMBEDDING['dimensions'], EMBEDDING['sendDimensions'],
                               EMBEDDING['queryPrefix'], EMBEDDING['documentPrefix'], 'cosine'], separators=(',', ':'))
SPACE = hashlib.sha256(SPACE_DESCRIPTOR.encode()).hexdigest()
# Of a space of the form text (StoredVector.Text): its vector table and its reference table, named by the first 32
# digits of its id, and the key of the text of the chunk `ch` (StoredVector.key).
VECTORS, REFERENCES = f'ch_text_vectors_{SPACE[:32]}', f'ch_text_pieces_{SPACE[:32]}'
TEXT_KEY = "sha256(convert_to(ch.value->>'text','UTF8'))"
# The vector index that a leg of the form scans, and what it is built on and of (StoredVector.Piece.index and
# indexDefinition; StoredVector.Text.index and its definition).
INDEX, INDEX_DEFINITION = {
    'piece': (f'ch_search_hnsw_d{DIMENSIONS}', f'ON ch_search_chunks USING hnsw ((l2_normalize(embedding)::halfvec({DIMENSIONS})) halfvec_cosine_ops) WHERE vector_dims(embedding)={DIMENSIONS}'),
    'text': (f'{VECTORS}_hnsw', f'ON {VECTORS} USING hnsw (embedding halfvec_cosine_ops)')}[FORM]
checks, summary = [], {'form': FORM, 'workMem': WORK_MEM, 'invisibleRows': INVISIBLE, 'phases': {}}


def check(label, ok, detail=''):
    checks.append((label, ok))
    print(('ok - ' if ok else 'not ok - ') + f'{FORM}, work_mem {WORK_MEM}, ' + label + (f' ({detail})' if detail else ''), flush=True)


# ---------------------------------------------------------------- synthetic embeddings (loopback stub model)

def stream(seed, n):
    out, i = [], 0
    while len(out) < n:
        out.extend(v / 2**31 - 1.0 for v in struct.unpack('>8I', hashlib.sha256(f'{i}:{seed}'.encode()).digest())); i += 1
    return out[:n]


def centroid(name):
    values = stream(f'centroid:{name}', DIMENSIONS); norm = sum(v * v for v in values) ** 0.5
    return [v / norm for v in values]


def embed(text):
    """`topic<name>` near that topic's centroid (a query closer than documents), anything else uniform."""
    found = re.search(r'topic([a-z0-9]+)', text); noise = stream(text, DIMENSIONS)
    if found is None:
        return noise
    scale = 0.01 if text.startswith('query: ') else 0.03
    return [c + scale * u for c, u in zip(centroid(found[1]), noise)]


def literal(values):
    return '[' + ','.join(f'{v:.7g}' for v in values) + ']'


def unit(q):
    """The SQL of the query's vector `q` scaled to unit length, in 2-byte floats: what the vector index of either form
    is searched by (CandidateSql.annDistance; StoredVector.Text.query), and every distance of the form text."""
    return f"l2_normalize('{q}'::vector)::halfvec({DIMENSIONS})"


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


# ---------------------------------------------------------------- owned cluster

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


def cluster():
    data = DATA / 'pgdata'
    subprocess.run([str(PG / 'initdb'), '-D', str(data), '-U', 'postgres', '--auth-local=trust', '--auth-host=scram-sha-256', '--no-locale', '-E', 'UTF8'],
                   check=True, capture_output=True)
    with (data / 'postgresql.conf').open('a') as conf:
        conf.write(f"listen_addresses='127.0.0.1'\nport={PORT}\nunix_socket_directories='{SOCKETS}'\nshared_buffers='4GB'\nmaintenance_work_mem='4GB'\n"
                   "max_parallel_maintenance_workers=8\nmax_wal_size='8GB'\nautovacuum=off\nfsync=off\nsynchronous_commit=off\nfull_page_writes=off\n"
                   f"log_line_prefix='{LOG_LINE_PREFIX}'\nlog_parameter_max_length=0\n")
    subprocess.run([str(PG / 'pg_ctl'), '-D', str(data), '-l', str(DATA / 'postgres.log'), '-w', 'start'], check=True, capture_output=True)
    password = secrets.token_urlsafe(24)
    (DATA / 'database-password').write_text(password + '\n'); (DATA / 'database-password').chmod(0o600)
    subprocess.run([str(PG / 'psql'), '-X', '-h', str(SOCKETS), '-p', str(PORT), '-U', 'postgres', '-d', 'postgres', '-v', 'ON_ERROR_STOP=1', '-q', '-v', f'pw={password}'],
                   input="CREATE ROLE chronicle LOGIN PASSWORD :'pw';\nCREATE DATABASE chronicle OWNER chronicle;\n", text=True, check=True, capture_output=True)
    # The role settings of a deployment: production's timeouts (deploy4 evidence 15; the second pass's 5 s deadline
    # sits under them), and the run's work_mem. And one of this check alone: the server logs every statement of the
    # role (ServerLog), each backend writing a statement's line before it runs it.
    psql("CREATE EXTENSION vector; CREATE EXTENSION pg_trgm;"
         "ALTER ROLE chronicle IN DATABASE chronicle SET statement_timeout='30s'; ALTER ROLE chronicle IN DATABASE chronicle SET lock_timeout='35s';"
         f"ALTER ROLE chronicle IN DATABASE chronicle SET idle_in_transaction_session_timeout='60s'; ALTER ROLE chronicle IN DATABASE chronicle SET work_mem='{WORK_MEM}';"
         "ALTER ROLE chronicle IN DATABASE chronicle SET log_statement='all';")
    if FORM == 'piece':
        # Before the server's first start, the space's row as the release before the forms registered a space: in that
        # release's registry (migration 007's table, which has no column of forms), by its statement, which names no
        # form (IndexProfiles.register at 1936d9ca7). The start finds the space registered, migration 044 gives the
        # row the form piece, and the start builds the index over the search rows. Without the row a start registers
        # the space in the form text.
        psql("CREATE TABLE ch_embedding_spaces(id text PRIMARY KEY, descriptor jsonb NOT NULL);"
             f"INSERT INTO ch_embedding_spaces(id,descriptor) VALUES('{SPACE}','{SPACE_DESCRIPTOR}'::jsonb) ON CONFLICT DO NOTHING;", user='chronicle')


def role_memory():
    """Before the first phase and the server's first start: a new session of the service's role in its database has
    the run's work_mem. The run ends here where it has another."""
    seen, same = psql(f"SELECT current_setting('work_mem'),pg_size_bytes(current_setting('work_mem'))=pg_size_bytes('{WORK_MEM}')", user='chronicle')[0]
    summary['workMemRead'] = seen
    check('a new session of the service\'s role has that work_mem', same == 't', seen)
    assert same == 't', f'a new session of the role chronicle has work_mem {seen}, not {WORK_MEM}'


def registered():
    """After the server's first start: the registry holds the one embedding space of the configuration, in the form of
    this run, and the database has the vector index of that form and not the other's."""
    rows = psql(f"SELECT id,vector_form,to_regclass('ch_search_hnsw_d{DIMENSIONS}') IS NOT NULL,to_regclass('{VECTORS}_hnsw') IS NOT NULL,"
                f"to_regclass('{REFERENCES}') IS NOT NULL FROM ch_embedding_spaces")
    check(f'the configuration\'s embedding space is the one registered, of the form {FORM}, with the vector index of that form alone',
          rows == [[SPACE, FORM] + {'piece': ['t', 'f', 'f'], 'text': ['f', 't', 't']}[FORM]], rows)


def stop_cluster():
    subprocess.run([str(PG / 'pg_ctl'), '-D', str(DATA / 'pgdata'), '-m', 'fast', '-w', 'stop'], capture_output=True)


# ---------------------------------------------------------------- the server

class Server:
    def __init__(self, stub_origin, label, wire):
        self.wire = wire
        port = free_port(); self.origin = f'http://127.0.0.1:{port}'
        root = DATA / 'server'; root.mkdir(exist_ok=True); (root / 'home').mkdir(exist_ok=True)
        if not (root / 'password-hash').exists():
            (root / 'password').write_text('synthetic-ann-budget\n'); (root / 'empty').write_text('')
            (root / 'password-hash').write_text(subprocess.run([str(SERVER), 'password-hash'], input='synthetic-ann-budget\n', text=True, capture_output=True, check=True).stdout)
            for name in ('ingest', 'read'):
                (root / f'token-{name}').write_text(secrets.token_urlsafe(32) + '\n'); (root / f'token-{name}').chmod(0o600)
        self.root = root
        config = json.loads(Path('chronicle/config.example.json').read_text())
        config.update(listenPort=port, allowedOrigin=self.origin, jdbcUrl=f'jdbc:postgresql://127.0.0.1:{PORT}/chronicle', databaseUser='chronicle',
                      databasePasswordFile=str(DATA / 'database-password'),
                      databaseLimits={'maxConnections': 12, 'maxQueued': 24, 'queueTimeoutMs': 5000, 'connectTimeoutMs': 5000, 'statementTimeoutMs': 30000,
                                      'lockTimeoutMs': 35000, 'idleTransactionTimeoutMs': 60000, 'socketTimeoutMs': 35000},
                      users=[dict(id='alice', login='alice', passwordHashFile=str(root / 'password-hash'), enabled=True)],
                      staticTokens=[dict(id=str(uuid.UUID(int=1)), userId='alice', name='ingest', scopes=['Ingest'], tokenFile=str(root / 'token-ingest')),
                                    dict(id=str(uuid.UUID(int=2)), userId='alice', name='read', scopes=['Read'], tokenFile=str(root / 'token-read'))],
                      maxBodyBytes=268435456, maxFileBytes=268435456, maxMessages=100000)
        for kind, path in (('annotation', '/v1/chat/completions'), ('embedding', '/v1/embeddings')):
            config[kind].update(endpoint=stub_origin + path, credentialFile=str(root / 'empty'), model=f'stub-{kind}', revision='ann-budget', timeoutSeconds=60)
        config['annotation'].update(maxResponseBytes=1048576)
        config['embedding'].update(EMBEDDING, maxResponseBytes=16 * 1024 * 1024)
        (root / f'{label}.json').write_text(json.dumps(config))
        log = (root / f'{label}.log').open('w')
        self.process = subprocess.Popen([str(SERVER), '-XX:MaxHeapSize=2g', 'serve', str(root / f'{label}.json')], stdout=log, stderr=subprocess.STDOUT,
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
        request = urllib.request.Request(self.origin + '/api/ingest', method='POST', data=self.wire.encode('chronicle', 'IngestRequest', body), headers={
            'Authorization': 'Bearer ' + (self.root / 'token-ingest').read_text().strip(), 'Content-Type': MEDIA_TYPE, 'Accept': MEDIA_TYPE})
        with urllib.request.urlopen(request, timeout=120) as response:
            assert response.status == 200 and response.headers.get_all('Content-Type') == [MEDIA_TYPE]
            receipt = self.wire.decode('chronicle', 'IngestReceipt', response.read(8192))
            assert receipt['requestId'] == body['requestId']
            return receipt

    def mcp(self, body):
        request = urllib.request.Request(self.origin + '/mcp', method='POST', data=json.dumps(body).encode(), headers={
            'Authorization': 'Bearer ' + (self.root / 'token-read').read_text().strip(), 'Content-Type': 'application/json', 'Accept': 'application/json, text/event-stream'})
        try:
            with urllib.request.urlopen(request, timeout=120) as r: return json.loads(r.read())
        except urllib.error.HTTPError as e: return json.loads(e.read() or b'null')

    def search(self, mode, **filters):
        """MCP search_sessions (JSON): (seconds, result or failure)."""
        t0 = time.monotonic()
        data = self.mcp(dict(jsonrpc='2.0', id=str(uuid.uuid4()), method='tools/call', params=dict(name='search_sessions', arguments=dict(query=QUERY, mode=mode, limit=20, **filters))))
        seconds = round(time.monotonic() - t0, 3); result = data['result']; text = json.loads(result['content'][0]['text'])
        return seconds, ({'failure': text} if result['isError'] else text['Search']['result'])


class Browser:
    """The browser protocol over a minimal WebSocket client (cookie login, Hello; answers server pings)."""
    def __init__(self, origin, wire):
        self.wire = wire
        host, port = origin.removeprefix('http://').split(':')
        login = wire.encode('chronicle', 'LoginRequest', dict(login='alice', password='synthetic-ann-budget'))
        request = urllib.request.Request(origin + '/api/login', method='POST', data=login,
                                         headers={'Content-Type': MEDIA_TYPE, 'Accept': MEDIA_TYPE, 'Origin': origin})
        with urllib.request.urlopen(request, timeout=30) as r:
            assert r.status == 200 and r.headers.get_all('Content-Type') == [MEDIA_TYPE]
            signed_in = wire.decode('chronicle', 'LoginResponse', r.read(8192))
            assert signed_in['user']['id'] == 'alice'
            cookie = next(v.split(';')[0] for n, v in r.headers.items() if n.lower() == 'set-cookie' and v.startswith('chronicle_session='))
        self.socket = socket.create_connection((host, int(port)), timeout=120)
        key = base64.b64encode(os.urandom(16)).decode()
        self.socket.sendall((f'GET /api/ws HTTP/1.1\r\nHost: {host}:{port}\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Key: {key}\r\n'
                             f'Sec-WebSocket-Version: 13\r\nOrigin: {origin}\r\nCookie: {cookie}\r\n\r\n').encode())
        head = b''
        while b'\r\n\r\n' not in head:
            assert len(head) < 16384, 'oversize upgrade response'
            head += self.exact(1)
        assert head.startswith(b'HTTP/1.1 101'), 'WebSocket upgrade refused'
        hello = self.call({'Hello': {'versions': ['1.9.0']}})
        assert 'Hello' in hello

    def exact(self, n):
        data = bytearray()
        while len(data) < n:
            chunk = self.socket.recv(n - len(data)); assert chunk, 'socket closed'; data += chunk
        return bytes(data)

    def frame(self, opcode, payload):
        mask = os.urandom(4); n = len(payload)
        header = bytes([0x80 | opcode]) + (bytes([0x80 | n]) if n < 126 else bytes([0x80 | 126]) + n.to_bytes(2, 'big') if n < 65536 else bytes([0x80 | 127]) + n.to_bytes(8, 'big'))
        self.socket.sendall(header + mask + bytes(b ^ mask[i % 4] for i, b in enumerate(payload)))

    def send(self, value):
        if 'Hello' in value['operation']:
            self.frame(2, self.wire.encode('chronicle', 'ArchiveHelpOffer', dict(value, wantArchiveReader=False)))
        else:
            self.frame(2, self.wire.encode('chronicle', 'ClientEnvelope', value))

    def receive(self):
        data, opcode = bytearray(), 2
        while True:
            first, second = self.exact(2); n = second & 0x7f
            assert not (first & 0x70 or second & 0x80), 'unexpected WebSocket flags'
            n = int.from_bytes(self.exact(2 if n == 126 else 8), 'big') if n >= 126 else n
            kind, final = first & 0x0f, first & 0x80
            assert kind != 8, 'socket closed by the server'
            if kind in (9, 10):
                assert final and n <= 125, 'invalid control frame'
                payload = self.exact(n)
                if kind == 9: self.frame(10, payload)
                continue
            assert kind == opcode and len(data) + n <= 8 * 1024 * 1024, 'expected a bounded binary message'
            data.extend(self.exact(n))
            if final: return self.wire.decode('chronicle', 'ServerEnvelope', bytes(data))
            opcode = 0

    def call(self, operation):
        request = str(uuid.uuid4()); self.send({'requestId': request, 'operation': operation})
        while True:
            envelope = self.receive(); result = envelope['result']
            if 'Ping' in result:
                self.send({'requestId': envelope['requestId'], 'operation': {'Pong': {'nonce': result['Ping']['nonce']}}}); continue
            assert envelope['requestId'] == request, 'uncorrelated WebSocket reply'
            return result

    def archive(self, operation, expression):
        """An expression with the query's word by meaning, as the web sends it: `ArchiveSearch`, its Search, which is
        answered by clauses through the retrieval of pieces (ArchiveClauses.route: the request prefers relevance); or
        `Archive`, the Archive's list, which the Archive's own operand statements answer. (seconds, result)."""
        t0 = time.monotonic()
        result = self.call({operation: {'query': {'expression': expression, 'sort': 'LastTimestamp', 'direction': 'Desc', 'cursor': None, 'limit': 10, 'preferRelevance': True}}})
        return round(time.monotonic() - t0, 3), result


# ---------------------------------------------------------------- what the service sent

class ServerLog:
    """The server log of the script's cluster, read forward. A backend writes the line of a statement itself, before it
    runs the statement. A read ends the run where the log cannot be what was written: it is missing or cannot be
    read or decoded, it is shorter than what was read of it, a line is neither a line of the prefix nor the
    continuation of one, or a backend's lines are not numbered one after another (lines were lost). A line that has
    no end yet is left for the next read."""
    def __init__(self):
        self.path, self.offset, self.numbers, self.last = DATA / 'postgres.log', 0, {}, None

    def read(self, where):
        """The statements that the service's role sent since the last read, in the log's order: (backend, text).
        `where`: what the read is for, which begins the message of a log that cannot be read."""
        try:
            assert self.path.stat().st_size >= self.offset, f'{where}: {self.path} is shorter than the {self.offset} bytes read of it'
            with self.path.open('rb') as log:
                log.seek(self.offset); data = log.read()
            data = data[:data.rfind(b'\n') + 1]; lines = data.decode().split('\n')[:-1]
        except (OSError, UnicodeDecodeError) as error:
            raise RuntimeError(f'{where}: {self.path} cannot be read: {error}') from error
        self.offset += len(data); records = []
        for line in lines:
            if line.startswith('\t'):
                assert self.last is not None, f'{where}: {self.path} begins with the continuation of a line'
                self.last[2] += '\n' + line[1:]; continue
            found = LOG_LINE.fullmatch(line)
            assert found, f'{where}: {self.path}: neither a line of the prefix nor a continuation: {line[:300]!r}'
            backend, number = int(found[1]), int(found[2])
            assert number in (1, self.numbers.get(backend, 0) + 1), \
                f'{where}: {self.path}: line {number} of the backend {backend} follows its line {self.numbers.get(backend)}: lines were lost'
            self.numbers[backend] = number
            self.last = [backend, found[3] == SERVICE_ROLE and found[4] == 'LOG', found[5]]; records.append(self.last)
        return [(backend, EXECUTION.fullmatch(text)[1]) for backend, logged, text in records if logged and EXECUTION.fullmatch(text)]


def fragments(text):
    """The names of the fragments of LEG_STATEMENTS that a statement has, or None for a statement that is none of a
    leg: one of OTHER_STATEMENTS, or one without a fragment and without a mark."""
    names = [name for name, fragment in LEG_STATEMENTS.items() if fragment in text]
    return names if names or text not in OTHER_STATEMENTS and any(mark in text for mark in LEG_MARKS) else None


def legs(statements):
    """Of the statements of one request (ServerLog.read), those of a vector leg (`fragments`), in the order sent,
    each by the name of the one fragment it has; a pass through the index with the two scan settings of BUDGET it
    ran under: the last values that `SET LOCAL` statements of its transaction had given them. Not read: a value
    given otherwise (the restore after a second pass, by set_config), and the deadline of the second pass. A
    setting is not named: it is in what the passes after it ran under. What cannot be named is in the result as
    what it is, and so equals nothing that `due` gives: a statement of a leg with none of the fragments or with
    several; a setting that is not of SCAN_SETTING's form; a pass through the index after its transaction rolled
    back to a savepoint, which makes the settings in force unknown (after a second pass that its deadline ended
    the product sends the count and the leg exactly, which no scan setting bears on, and no pass through the
    index); statements of a leg from more than one backend. A pass through the index of which a setting was never
    set in its transaction is named with `unset` in that setting's place, and equals nothing that `due` gives
    either (`passes`)."""
    sent, settings, unknown, backends = [], {}, set(), set()
    for backend, text in statements:
        if text in TRANSACTION_ENDS: settings.pop(backend, None); unknown.discard(backend)
        if text.startswith('ROLLBACK TO '): unknown.add(backend)
        names = fragments(text)
        if names is None: continue
        backends.add(backend)
        setting = re.fullmatch(re.escape(SCAN_SETTING) + r'(\w+) = (\w+)', text)
        if len(names) != 1 or (names == ['setting']) != (setting is not None): sent.append(f'a statement of a leg with {len(names)} of the fragments {names}: {text[:300]}')
        elif setting: settings.setdefault(backend, {})[setting[1]] = setting[2]
        else:
            index = names[0].endswith(' index')
            budget = ' ' + '/'.join(settings.get(backend, {}).get(name, 'unset') for name in BUDGET) if index else ''
            sent.append(names[0] + budget + (' after a rollback to a savepoint' if index and backend in unknown else ''))
    return sent + ([f'statements of a leg from {len(backends)} backends'] if len(backends) > 1 else [])


def ended(statements):
    """Whether the statements are a request's whole: a backend sent statements of a leg, and every backend that sent
    one has ended its transaction after its last."""
    last = {backend: place for place, (backend, text) in enumerate(statements) if fragments(text) is not None}
    return bool(last) and all(any(other == backend and text in TRANSACTION_ENDS for other, text in statements[place:]) for backend, place in last.items())


def asked(log, where, request):
    """`request()`, and what the service sent for it (legs): the statements from before the request to the end of
    the transaction that sent its statements of a leg, which the log has when the request is answered or within
    WINDOW_SECONDS after. Where it has not, the result says so and equals nothing that `due` gives: the log may
    lack what the request sent. `where`: the phase and the request, for a log that cannot be read."""
    log.read(where); answer = request(); statements = log.read(where); deadline = time.monotonic() + WINDOW_SECONDS
    while not ended(statements) and time.monotonic() < deadline:
        time.sleep(0.05); statements += log.read(where)
    return *answer, legs(statements) + ([] if ended(statements) else [f'no end, within {WINDOW_SECONDS} s of the answer, of a transaction with statements of a leg'])


def passes(sent):
    """What `legs` gave, with the scan settings apart: its entries in their order, a pass through the index by its
    kind alone, and of each such pass the two settings of BUDGET that it ran under, as whole numbers. An entry of a
    pass that has no whole number for a setting, or that follows a rollback to a savepoint, stays as it is: it is
    no kind that `due` names."""
    found = [INDEX_PASS.fullmatch(entry) for entry in sent]
    return [match[1] if match else entry for match, entry in zip(found, sent)], [(int(match[2]), int(match[3])) for match in found if match]


def later_passes_larger(budgets):
    """Whether each pass through the index after a request's first (`passes`) ran under scan settings that are each
    larger than the first pass's: the second pass is sent to reach what the first did not, under more entries and
    more memory. A request of one pass, or of none, has nothing to compare."""
    return all(later > first for budget in budgets[1:] for first, later in zip(budgets[0], budget))


def due(door, crowded, filtered):
    """What `passes` is to give of a request's statements, by SemanticLeg under SemanticLegBudget.production: each
    sequence of statements that the rule allows, by their kinds, and the sentence of them. Under which scan
    settings a pass through the index ran is not here: `later_passes_larger` holds the later pass of a request to
    its first. `door`: whose statements answer it, 'retrieval' or 'operand'.
    A request under a filter whose sessions' recorded pieces sum to at most gatePieces (the copies of
    this fixture record none, and a session without a number adds none) and which leaves at most
    exactScanChunks pieces, through the retrieval, which counts before it ranks (SemanticLeg.counted): the count,
    then the leg exactly, and no pass through the index. That is so of the project of 10 sessions and of the one of
    300 sessions and 30,000 pieces: the second is above gatedScanChunks, the 20,000 pieces up to which alone a
    counted set was ranked exactly before 2026-12-09, when the count of such a filter was followed by the leg
    through the index. The filter of 10 sessions on an operand of the Archive is a required field of the list's
    expression, under which the list counts before it ranks too (PostgresArchiveIndex.execute, by the same
    SemanticLeg.counted and behind the same gate): the count, then the leg exactly, and no pass through the index,
    in every phase, whatever a walk would have returned. A request without a filter
    (SemanticLeg.complete): the leg through the index and nothing more where it came back full; where the
    invisible entries crowd it (`crowded`), then the count of its visible set, which is above exactScanChunks, and
    the leg through the index again, the second pass. Where
    that pass fills the leg, nothing more is sent. Where it leaves the leg short, or its deadline ends it, the
    visible set is counted once more, which finds it within completedScanChunks (it is the archive's pieces), and
    the leg is run exactly, whether the request is then answered or fails."""
    index = f'{door} index'
    if filtered: return [[f'{door} count', f'{door} exact']], 'the count of its visible set and then its leg exactly, with no pass through the index'
    if crowded: return [[index, f'{door} count', index], [index, f'{door} count', index, f'{door} count', f'{door} exact']], \
        'its leg through the index, the count of its visible set and the leg through the index again under two scan settings that are each larger than the first pass\'s, and where that pass did not fill the leg the count once more and the leg exactly'
    return [[index]], 'its leg once, through the index, with no count and no second execution'


# ---------------------------------------------------------------- data

def ingest_template(server):
    """One session of 100 chunks indexed and published by the server: the shape every background session copies."""
    texts = [(f'm{i} ' + 'background chunk words kettle lantern harbor meadow copper ' * 400)[:20450] for i in range(10)]
    raw = ''.join(json.dumps({'id': f'r{i}'}) + '\n' for i in range(len(texts))); digest = hashlib.sha256(raw.encode()).hexdigest()
    body = dict(requestId=str(uuid.uuid4()), source=dict(collectorNamespace='ann-budget', discoveryRootId='root', format='Pi', producerSessionId='template', subagentId=None),
                expectedRevision=0, digest=digest, completion='Quiescent', redacted=False,
                metadata=dict(title='template', project='main', workdir=None, gitRemote=None, gitBranch=None, gitCommit=None, producer='pi', model=None,
                              startedAt='2026-11-01T00:00:00Z', endedAt=None, tags=[]),
                messages=[dict(id=f'm{i}', parentId=None, role='user', text=t, timestamp='2026-11-01T00:00:00Z', recordIndex=i) for i, t in enumerate(texts)],
                files=[dict(path='session.jsonl', sha256=digest, content=raw)])
    receipt = server.ingest(body)
    deadline = time.monotonic() + 600
    while psql(f"SELECT count(*) FROM ch_search_chunks WHERE session_id='{receipt['sessionId']}'")[0][0] != '100':
        assert time.monotonic() < deadline, 'template publication'
        time.sleep(1)
    return receipt['sessionId']


def background(template):
    """BACKGROUND copies of the template (own source, revision, generation, passage, pieces, spans, chunks, search
    rows), vectors synthetic: topic centroid + 0.03 U[-1,1] (TOPIC_SESSIONS on the query's topic, 20 % topic-less);
    project 'rare' = 10 sessions on other topics; project 'medium' = 300 sessions, 30,000 pieces, five of the
    sessions on the query's topic. Then the HNSW index is built once.
    Of the form piece a copy's vector is in its chunk and in its search row. Of the form text neither row holds one
    (SV.R5): the vector is in the space's vector table under the owner of the copy's session and the key of its text,
    and the chunk has its reference. An entry of that form's index is an owner's text, so each copy's text ends with
    its own chunk's id: the archive has an index entry for each piece in both forms. The vector is stored as the
    store writes one (docs/drafts/20261205-2200-chronicle-distinct-vectors-spec.md, section 17, A14: scaled to unit
    length, then rounded to 2-byte floats), here by PostgreSQL's arithmetic of the server's conversion and not by the
    server: l2_normalize of the planted 4-byte value, then the cast. That is bit for bit the value that the index
    over the search rows is given of it in the form piece (l2_normalize(embedding)::halfvec), so both forms' indexes
    are of the same values; and it is the server's own value of the same 4-byte numbers (measured 2026-12-07: of
    768,000 components of 1,000 such vectors none differs).
    The stub's vectors are not of unit length, and A14 came of this check: cast as they are, which is how a space of
    the form text stored a vector before it, the index scales their 2-byte values itself, and the graph of the
    invisible rows' cluster (hold_invisible) is then one that a scan leaves early: of its 220,000 dead entries an
    ordered scan reached 94,000 and went on to visible ones, so that the first pass alone was not short; scaled
    first it reaches 209,000 or more, as in the form piece (measured 2026-12-06)."""
    with (DATA / 'centroids.tsv').open('w') as f:
        for name in ['alpha'] + [f'x{i}' for i in range(TOPICS)]: f.write(f'{name}\t{literal(centroid(name))}\n')
    chunks = {'piece': f"""INSERT INTO ch_chunks(id,generation,value,document,embedding,ordinal)
  SELECT md5(m.n||':'||c.id)::uuid,m.generation,jsonb_set(jsonb_set(jsonb_set(c.value,'{{id}}',to_jsonb(md5(m.n||':'||c.id)::uuid::text)),'{{sessionId}}',to_jsonb(m.session::text)),
      '{{text}}',to_jsonb((c.value->>'text')||' '||coalesce('topic'||m.topic,'notopic'))),
    c.document||to_tsvector('english',coalesce('topic'||m.topic,'notopic')),
    CASE WHEN m.topic IS NULL THEN v.r ELSE t.c + v.r*array_fill(0.03::real,ARRAY[{DIMENSIONS}])::vector END,c.ordinal
  FROM ann_map m CROSS JOIN ch_chunks c LEFT JOIN ann_topics t ON t.name=m.topic
  CROSS JOIN LATERAL (SELECT array_agg(random()*2-1)::vector AS r FROM generate_series(1,{DIMENSIONS}) WHERE c.ordinal>=0 AND m.n>0) v WHERE c.generation=:'tgen';""",
              'text': f"""INSERT INTO ch_chunks(id,generation,value,document,embedding,ordinal)
  SELECT md5(m.n||':'||c.id)::uuid,m.generation,jsonb_set(jsonb_set(jsonb_set(c.value,'{{id}}',to_jsonb(md5(m.n||':'||c.id)::uuid::text)),'{{sessionId}}',to_jsonb(m.session::text)),
      '{{text}}',to_jsonb((c.value->>'text')||' '||coalesce('topic'||m.topic,'notopic')||' '||md5(m.n||':'||c.id)::uuid)),
    c.document||to_tsvector('english',coalesce('topic'||m.topic,'notopic')),NULL,c.ordinal
  FROM ann_map m CROSS JOIN ch_chunks c WHERE c.generation=:'tgen';
INSERT INTO {VECTORS}(owner,text_key,embedding)
  SELECT s.owner,{TEXT_KEY},l2_normalize(CASE WHEN m.topic IS NULL THEN v.r ELSE t.c + v.r*array_fill(0.03::real,ARRAY[{DIMENSIONS}])::vector END)::halfvec({DIMENSIONS})
  FROM ann_map m JOIN ch_sources s ON s.id=m.session JOIN ch_chunks ch ON ch.generation=m.generation LEFT JOIN ann_topics t ON t.name=m.topic
  CROSS JOIN LATERAL (SELECT array_agg(random()*2-1)::vector AS r FROM generate_series(1,{DIMENSIONS}) WHERE ch.ordinal>=0 AND m.n>0) v;
INSERT INTO {REFERENCES}(chunk,owner,text_key) SELECT ch.id,s.owner,{TEXT_KEY} FROM ann_map m JOIN ch_sources s ON s.id=m.session JOIN ch_chunks ch ON ch.generation=m.generation;"""}[FORM]
    psql(f"""SET statement_timeout=0;
CREATE TABLE ann_topics(name text PRIMARY KEY, c vector);
\\copy ann_topics FROM '{DATA / 'centroids.tsv'}'
SELECT s.published AS tgen, s.source_key AS tkey FROM ch_sources s WHERE s.id='{template}' \\gset
CREATE TABLE ann_map AS SELECT n, md5('s'||n)::uuid AS session, md5('g'||n)::uuid AS generation, md5('j'||n)::uuid AS job,
  CASE WHEN n<={TOPIC_SESSIONS} THEN 'alpha' WHEN n%5=0 THEN NULL ELSE 'x'||(n%{TOPICS}) END AS topic,
  CASE WHEN n%300=137 THEN 'rare' WHEN n%10=3 THEN 'medium' ELSE 'main' END AS project FROM generate_series(1,{BACKGROUND}) n;
DROP INDEX {INDEX};
BEGIN;
INSERT INTO ch_sources(id,owner,source_key,revision,published,tombstone) SELECT m.session,'alice',:'tkey'||':'||m.n,1,m.generation,false FROM ann_map m;
INSERT INTO ch_revisions(session_id,revision,snapshot,binding_id,epoch,envelope,message_count,record_count,raw_bytes,message_bytes,fragment_count,raw_state,message_chain,message_time)
  SELECT m.session,r.revision,r.snapshot,gen_random_uuid(),r.epoch,r.envelope,r.message_count,r.record_count,r.raw_bytes,r.message_bytes,r.fragment_count,r.raw_state,r.message_chain,r.message_time
  FROM ann_map m, ch_revisions r WHERE r.session_id='{template}';
INSERT INTO ch_revision_info(session_id,revision,metadata,source,completion,redacted,last_timestamp,last_timestamp_order,message_count,lexical_version)
  SELECT m.session,i.revision,jsonb_set(i.metadata,'{{project}}',to_jsonb(m.project)),jsonb_set(i.source,'{{producerSessionId}}',to_jsonb('bg'||m.n)),i.completion,i.redacted,
    i.last_timestamp,i.last_timestamp_order,i.message_count,i.lexical_version FROM ann_map m, ch_revision_info i WHERE i.session_id='{template}';
INSERT INTO ch_generations(id,session_id,revision,profile,passage_format,passage_count,retired,run_id)
  SELECT m.generation,m.session,g.revision,g.profile,g.passage_format,g.passage_count,g.retired,gen_random_uuid() FROM ann_map m, ch_generations g WHERE g.id=:'tgen';
INSERT INTO ch_jobs(id,session_id,revision,profile,state,attempts,fence,lease_until,error,completed_windows,total_windows,run_id,failure_stage,annotation_retry_epoch)
  SELECT m.job,m.session,j.revision,j.profile,j.state,j.attempts,j.fence,j.lease_until,j.error,j.completed_windows,j.total_windows,gen_random_uuid(),j.failure_stage,j.annotation_retry_epoch
  FROM ann_map m, ch_jobs j WHERE j.session_id='{template}';
INSERT INTO ch_problem_passages(generation,id,ordinal,initial_summary,value,span_count)
  SELECT m.generation,md5(m.n||':'||p.id)::uuid,p.ordinal,p.initial_summary,replace(replace(p.value::text,p.id::text,md5(m.n||':'||p.id)::uuid::text),'{template}',m.session::text)::jsonb,p.span_count
  FROM ann_map m, ch_problem_passages p WHERE p.generation=:'tgen';
INSERT INTO ch_generation_tags(generation,tag) SELECT m.generation,t.tag FROM ann_map m, ch_generation_tags t WHERE t.generation=:'tgen';
{chunks}
INSERT INTO ch_problem_pieces(generation,chunk_id,passage_ordinal,piece_ordinal)
  SELECT m.generation,md5(m.n||':'||p.chunk_id)::uuid,p.passage_ordinal,p.piece_ordinal FROM ann_map m, ch_problem_pieces p WHERE p.generation=:'tgen';
INSERT INTO ch_problem_spans(generation,passage_id,ordinal,message_id,message_position,start_byte,end_byte)
  SELECT m.generation,md5(m.n||':'||s.passage_id)::uuid,s.ordinal,s.message_id,s.message_position,s.start_byte,s.end_byte FROM ann_map m, ch_problem_spans s WHERE s.generation=:'tgen';
INSERT INTO ch_search_chunks(id,generation,session_id,revision,profile,document,embedding)
  SELECT ch.id,ch.generation,g.session_id,g.revision,g.profile,ch.document,ch.embedding FROM ann_map m JOIN ch_generations g ON g.id=m.generation JOIN ch_chunks ch ON ch.generation=g.id;
COMMIT;
CREATE INDEX {INDEX} {INDEX_DEFINITION};
VACUUM ANALYZE;
INSERT INTO ch_sources(id,owner,source_key,revision,published,tombstone) VALUES(md5('invisible')::uuid,'alice','ann-budget-invisible',0,NULL,false);
""")


def hold_invisible():
    """HOLDERS open transactions inserting INVISIBLE search rows (generations of a source without a publication), all
    nearer the query than every visible row; each then waits. Returns the psql processes once every row is in.
    Of the form text each row is a piece with a text of its own, whose vector the transaction inserts into the space's
    vector table, with the piece's reference, as a publication in flight does: INVISIBLE entries of the space's index.
    The vectors are stored as background's are: as the store writes one (A14)."""
    per = INVISIBLE // HOLDERS; holders = []
    for k in range(HOLDERS):
        chunks = {'piece': f"""INSERT INTO ch_chunks(id,generation,value,document,embedding,ordinal) SELECT md5('invisible-{k}-'||i)::uuid,md5('invisible-{k}')::uuid,
    jsonb_build_object('id',md5('invisible-{k}-'||i)::uuid,'sessionId',md5('invisible')::uuid,'text','topicalpha','summary','','tags','[]'::jsonb,'spans','[]'::jsonb,'score',0),to_tsvector('english','topicalpha'),
  t.c + (SELECT array_agg(random()*2-1)::vector FROM generate_series(1,{DIMENSIONS}) WHERE i>0)*array_fill(0.003::real,ARRAY[{DIMENSIONS}])::vector,i
  FROM generate_series(1,{per}) i, ann_topics t WHERE t.name='alpha';""",
                  'text': f"""INSERT INTO ch_chunks(id,generation,value,document,embedding,ordinal) SELECT md5('invisible-{k}-'||i)::uuid,md5('invisible-{k}')::uuid,
    jsonb_build_object('id',md5('invisible-{k}-'||i)::uuid,'sessionId',md5('invisible')::uuid,'text','topicalpha '||md5('invisible-{k}-'||i)::uuid,'summary','','tags','[]'::jsonb,'spans','[]'::jsonb,'score',0),to_tsvector('english','topicalpha'),
  NULL,i FROM generate_series(1,{per}) i;
INSERT INTO {VECTORS}(owner,text_key,embedding) SELECT s.owner,{TEXT_KEY},
  l2_normalize(t.c + (SELECT array_agg(random()*2-1)::vector FROM generate_series(1,{DIMENSIONS}) WHERE ch.ordinal>0)*array_fill(0.003::real,ARRAY[{DIMENSIONS}])::vector)::halfvec({DIMENSIONS})
  FROM ch_chunks ch JOIN ch_generations g ON g.id=ch.generation JOIN ch_sources s ON s.id=g.session_id, ann_topics t WHERE g.id=md5('invisible-{k}')::uuid AND t.name='alpha';
INSERT INTO {REFERENCES}(chunk,owner,text_key) SELECT ch.id,s.owner,{TEXT_KEY}
  FROM ch_chunks ch JOIN ch_generations g ON g.id=ch.generation JOIN ch_sources s ON s.id=g.session_id WHERE g.id=md5('invisible-{k}')::uuid;"""}[FORM]
        script = f"""SET statement_timeout=0;
BEGIN;
INSERT INTO ch_generations(id,session_id,revision,profile,passage_format,passage_count,run_id)
  SELECT md5('invisible-{k}')::uuid,md5('invisible')::uuid,1,profile,'ContextAwareProblems',0,gen_random_uuid() FROM ch_index_profiles LIMIT 1;
{chunks}
INSERT INTO ch_search_chunks(id,generation,session_id,revision,profile,document,embedding)
  SELECT ch.id,ch.generation,g.session_id,g.revision,g.profile,ch.document,ch.embedding FROM ch_chunks ch JOIN ch_generations g ON g.id=ch.generation WHERE g.id=md5('invisible-{k}')::uuid;
SELECT 'inserted';
SELECT pg_sleep(7200);
ROLLBACK;
"""
        process = subprocess.Popen([str(PG / 'psql'), '-X', '-h', str(SOCKETS), '-p', str(PORT), '-U', 'postgres', '-d', 'chronicle', '-qAt'], stdin=subprocess.PIPE,
                                   stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, start_new_session=True)
        process.stdin.write(script); process.stdin.close(); holders.append(process)
    for process in holders:
        for line in process.stdout:
            assert not line.startswith(('ERROR', 'psql:')), line
            if line.strip() == 'inserted': break
    return holders


def release(holders):
    """Cancel the waits: each transaction rolls back, its rows dead until VACUUM."""
    psql("SELECT pg_cancel_backend(pid) FROM pg_stat_activity WHERE query LIKE 'SELECT pg_sleep(7200)%' AND pid<>pg_backend_pid();")
    for process in holders: process.wait(120)


def exact(project=None):
    """The exact nearest LEG visible chunks' sessions by their best distance (original vectors, no index). Of the form
    text the stored vector is the one a piece's reference names, 2-byte floats, and the distance is to the query's
    vector in that type at unit length (SV.R15); it is computed for every visible piece behind OFFSET 0 and sorted
    outside, so that the space's index, which is of that type, gives no order."""
    q = literal(embed('query: ' + QUERY)); fs = f" AND r.metadata->>'project'='{project}'" if project else ''
    nearest = {'piece': f"SELECT ch.session_id,ch.embedding <=> '{q}'::vector AS d FROM v JOIN ch_search_chunks ch ON ch.session_id=v.id AND ch.generation=v.published ORDER BY d LIMIT {LEG}",
               'text': f"SELECT e.session_id,e.d FROM (SELECT ch.session_id,x.embedding <=> {unit(q)} AS d FROM v JOIN ch_search_chunks ch ON ch.session_id=v.id AND ch.generation=v.published"
                       f" JOIN {REFERENCES} p ON p.chunk=ch.id JOIN {VECTORS} x ON x.owner=p.owner AND x.text_key=p.text_key OFFSET 0) e ORDER BY e.d LIMIT {LEG}"}[FORM]
    return [row[0] for row in psql(f"""SET statement_timeout=0; WITH v AS (SELECT s.id,s.published FROM ch_sources s JOIN ch_generations g ON g.id=s.published
      JOIN ch_revision_info r ON r.session_id=s.id AND r.revision=g.revision WHERE s.owner='alice' AND NOT s.tombstone{fs}),
      c AS ({nearest})
      SELECT session_id FROM c GROUP BY session_id ORDER BY min(d),session_id;""")]


# The requests of a phase, by the key of its record: its name in a check of what the service sent, whose statements
# answer it (due), and whether it is under a filter.
REQUESTS = {'semantic': ('semantic', 'retrieval', False), 'hybrid': ('hybrid', 'retrieval', False), 'rare': ('the project filter', 'retrieval', True),
            'medium': ('the filter of the medium project', 'retrieval', True),
            'archive': ('Archive search', 'retrieval', False), 'list': ("the Archive's list", 'operand', False),
            'rareList': ("the Archive's list under the project filter", 'operand', True)}


def measure(label, server, log, crowded):
    """One phase: each request's answer against the exact window, and what the service sent for it against what
    is due (`crowded`: the phase has the invisible entries)."""
    window, rare, medium = exact(), exact('rare'), exact('medium')
    record = dict(exactWindowSessions=len(window), exactRareSessions=len(rare), exactMediumSessions=len(medium))

    def named(key):
        name, door, _ = REQUESTS[key]
        return {of: fragment for of, fragment in LEG_STATEMENTS.items() if of.startswith(door) or of == 'setting'}, f'{label}: {name}'

    def sends(key, request):
        named_fragments, where = named(key)
        return asked(log, f'{where} (its statements, of the fragments {named_fragments}, could not be read)', request)
    seconds, semantic, sent = sends('semantic', lambda: server.search('semantic'))
    record['semantic'] = dict(seconds=seconds, sent=sent, **({'failure': semantic['failure']} if 'failure' in semantic else dict(total=semantic['total'],
                             top20Shared=len(set(window[:20]) & {h['session']['id'] for h in semantic['hits']}))))
    seconds, hybrid, sent = sends('hybrid', lambda: server.search('hybrid'))
    record['hybrid'] = dict(seconds=seconds, sent=sent, **({'failure': hybrid['failure']} if 'failure' in hybrid else dict(total=hybrid['total'])))
    seconds, filtered, sent = sends('rare', lambda: server.search('semantic', project='rare'))
    record['rare'] = dict(seconds=seconds, sent=sent, **({'failure': filtered['failure']} if 'failure' in filtered else dict(total=filtered['total'],
                          sessions=sorted(h['session']['id'] for h in filtered['hits']) == sorted(rare))))
    # The medium project's window holds more sessions than a page of 20 hits: the hits are the first 20 sessions of
    # the exact window or not.
    seconds, wider, sent = sends('medium', lambda: server.search('semantic', project='medium'))
    record['medium'] = dict(seconds=seconds, sent=sent, **({'failure': wider['failure']} if 'failure' in wider else dict(total=wider['total'],
                            sessions=sorted(h['session']['id'] for h in wider['hits']) == sorted(medium[:20]))))
    browser = Browser(server.origin, server.wire)   # a fresh socket per phase: an idle one is closed by the server's heartbeat
    seconds, archive, sent = sends('archive', lambda: browser.archive('ArchiveSearch', f'mode:semantic {QUERY}'))
    page = archive.get('ArchiveSearch', {}).get('result', {}).get('page')
    record['archive'] = dict(seconds=seconds, sent=sent, **(dict(total=int(page['total'])) if page else {'failure': archive.get('Error', {}).get('failure', archive)}))
    seconds, listed, sent = sends('list', lambda: browser.archive('Archive', f'mode:semantic {QUERY}'))
    page = listed.get('Archive', {}).get('result')
    record['list'] = dict(seconds=seconds, sent=sent, **(dict(total=int(page['total'])) if page else {'failure': listed.get('Error', {}).get('failure', listed)}))
    # The list's page holds ten rows, as many as the project has sessions: its rows are the project's sessions or not.
    seconds, rare_listed, sent = sends('rareList', lambda: browser.archive('Archive', f'mode:semantic project:rare {QUERY}')); browser.socket.close()
    page = rare_listed.get('Archive', {}).get('result')
    record['rareList'] = dict(seconds=seconds, sent=sent, **(dict(total=int(page['total']), sessions=sorted(row['head']['id'] for row in page['rows']) == sorted(rare))
                                                              if page else {'failure': rare_listed.get('Error', {}).get('failure', rare_listed)}))
    summary['phases'][label] = record
    print(json.dumps({'form': FORM, 'workMem': WORK_MEM, label: record}), flush=True)

    def answered(value, complete):
        return 'failure' in value and value['failure'].get('code') == 'unavailable' or 'failure' not in value and complete(value)
    check(f'{label}: semantic is the complete window or unavailable', answered(record['semantic'], lambda v: v['total'] >= 0.9 * len(window) and v['top20Shared'] >= 18), record['semantic'])
    check(f'{label}: hybrid answers or is unavailable as a whole', 'failure' not in record['hybrid'] or record['hybrid']['failure'].get('code') == 'unavailable', record['hybrid'])
    check(f'{label}: a project filter of {len(rare)} sessions is exact', 'failure' not in record['rare'] and record['rare']['sessions'], record['rare'])
    check(f'{label}: the filter of the medium project, whose exact window has {len(medium)} sessions, is exact: its hits are the first 20 of them',
          'failure' not in record['medium'] and record['medium']['sessions'], record['medium'])
    check(f'{label}: Archive search, which the retrieval of pieces answers by clauses, is the complete window or unavailable', answered(record['archive'], lambda v: v['total'] >= 0.9 * len(window)), record['archive'])
    check(f'{label}: the Archive\'s list, which the Archive\'s own operand statements answer, is the complete window or unavailable', answered(record['list'], lambda v: v['total'] >= 0.9 * len(window)), record['list'])
    check(f'{label}: the Archive\'s list under a project filter of {len(rare)} sessions is exact', 'failure' not in record['rareList'] and record['rareList']['sessions'] and record['rareList']['total'] == len(rare), record['rareList'])
    for key, (name, door, narrowed) in REQUESTS.items():
        statements, sentence = due(door, crowded, narrowed); sent = record[key]['sent']; kinds, budgets = passes(sent)
        held = kinds in statements and later_passes_larger(budgets)
        check(f'{label}: for {name} the service sent {sentence}', held, sent if held else
              f'it sent {sent}, not one of {statements} with each later pass through the index under scan settings larger than its first\'s; the fragments: {named(key)[0]}')


def main(wire):
    assert not DATA.exists() or not any(DATA.iterdir()), f'{DATA} must be new or empty'
    DATA.mkdir(parents=True, exist_ok=True)
    started = time.monotonic()
    stub = ThreadingHTTPServer(('127.0.0.1', 0), Stub); threading.Thread(target=stub.serve_forever, daemon=True).start()
    stub_origin = f'http://127.0.0.1:{stub.server_address[1]}'
    cluster(); server = None; holders = []; log = ServerLog()
    try:
        role_memory()
        server = Server(stub_origin, 'template', wire); registered(); template = ingest_template(server); server.stop()
        assert log.read('before the phases'), f'{log.path} has no statement of the service\'s role: what a request makes it send could not be read'
        t0 = time.monotonic(); background(template); summary['backgroundSeconds'] = round(time.monotonic() - t0, 1)
        summary['searchRows'] = int(psql('SELECT count(*) FROM ch_search_chunks')[0][0])
        server = Server(stub_origin, 'search', wire)
        measure('baseline', server, log, crowded=False)
        t0 = time.monotonic(); holders = hold_invisible(); summary['insertSeconds'] = round(time.monotonic() - t0, 1)
        measure('uncommitted', server, log, crowded=True)
        release(holders); holders = []
        measure('dead', server, log, crowded=True)
    finally:
        for process in holders:
            if process.poll() is None: os.killpg(process.pid, signal.SIGTERM)
        if server: server.stop()
        stop_cluster(); stub.shutdown()
    summary.update(seconds=round(time.monotonic() - started, 1), checks=len(checks), failed=sum(not ok for _, ok in checks))
    print(json.dumps(summary), flush=True)
    sys.exit(1 if summary['failed'] else 0)


with closing(UebaFixture()) as fixture:
    main(fixture)
