#!/usr/bin/env python3
"""Acceptance runs A, B, D, E and G of the ingest limits (docs/drafts/20261121-0055-ingest-limits-spec.md §9; U8's runs of
the append-only ingest extended); started by test-upload-bounds.sh, whose header has the invocation. Synthetic Pi
sessions only, generated here; the owned database of the with-service-postgres wrapper only; every process it starts is
stopped on exit."""
import base64, collections, contextlib, datetime, hashlib, http.client, json, math, mmap, os, random, re, resource, secrets, shlex, shutil, signal, socket, struct, subprocess, sys, tempfile
import threading, time, urllib.error, urllib.parse, urllib.request, uuid
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
sys.path.insert(0, str(Path(__file__).resolve().parents[2] / 'scripts'))
from ueba_fixture import MEDIA_TYPE, UebaFixture

KiB, MiB, GiB = 1 << 10, 1 << 20, 1 << 30
SERVER = Path(os.environ['CHRONICLE_SERVER']).resolve(strict=True)
CLI = Path(os.environ['CHRONICLE_CLI']).resolve(strict=True)


def packaged(collector):
    """The node executable and entry point of a packaged chronicle-collector (its makeWrapper script)."""
    wrapper = Path(collector).resolve(strict=True)
    if wrapper.is_dir():
        wrapper = wrapper / 'bin/chronicle-collector'
    found = re.search(r'exec "(/nix/store/[^"]+/bin/node)"\s+(/nix/store/\S+/cli\.js)', wrapper.read_text())
    assert found is not None, f'not a packaged collector: {wrapper}'
    return found[1], found[2]


NODE, COLLECTOR = packaged(os.environ['CHRONICLE_COLLECTOR'])
OWNED = Path(os.environ['PONYGIRLS_OWNED_FIXTURE_ROOT']).resolve(strict=True)
assert (OWNED / '.owned-test-only').read_text() == 'ponygirls-owned-test-v1\n'
DATABASE = json.loads(os.environ['PONYGIRLS_TEST_DATABASE_CHRONICLE'])
assert Path(DATABASE['passwordFile']).resolve(strict=True).is_relative_to(OWNED)
LOCATION = re.fullmatch(r'jdbc:postgresql://127\.0\.0\.1:(\d+)/(\w+)', DATABASE['jdbcUrl'])
assert LOCATION is not None, 'owned loopback database required'
# Development only, not acceptance: shrinks the fixtures, the raw read bound, and keeps an indexing budget the small
# session fits.
SCALE = float(os.environ.get('UPLOAD_BOUNDS_SCALE', '1'))
EVIDENCE = Path(os.environ['UPLOAD_BOUNDS_EVIDENCE']) if os.environ.get('UPLOAD_BOUNDS_EVIDENCE') else None
# Diagnostic only: the collector reaches the server through the logging proxy (U8's path) instead of directly.
PROXY = os.environ.get('UPLOAD_BOUNDS_PROXY') == '1'
# The landing stage the run accepts: `prefix` (L4, L1, L3, L6, L2) or `l5` (streamed indexing as well). Legs of a later
# stage are listed as outside the stage; a leg of the stage that cannot run is `not run` and the run is incomplete.
STAGES = ('prefix', 'l5')
STAGE = os.environ.get('UPLOAD_BOUNDS_STAGE', 'prefix')
assert STAGE in STAGES, f'UPLOAD_BOUNDS_STAGE must be one of {STAGES}'
# The stored form of the vectors of a run's embedding space (chronicle/server/src/main/scala/chronicle/StoredVector.scala;
# ch_embedding_spaces.vector_form; docs/drafts/20261205-2200-chronicle-distinct-vectors-spec.md). `piece`: a 4-byte vector
# in each chunk's row and in each search row, and the vector index over the search rows: the form of a space that a
# release before the forms registered, which every deployed archive has until its first model change; a leg plants it
# before its first start (plant_piece). `text`: one 2-byte vector for each distinct text of an owner in the space's own
# vector table, which the space's own index is over, a reference for each piece in its reference table, and the queue of
# the keys whose references went: the form of every space that a start registers, for which nothing is planted. A leg
# that is of one form takes it and refuses the other. Leg H is of both and is told which by UPLOAD_BOUNDS_FORM, without
# a default. A leg that is not listed (D, G) plants nothing, reads no vector by SQL of its own and states no form: its
# database's space is the one that its first start registers, and it refuses a stated one (run_form).
FORMS = ('piece', 'text')
LEG_FORMS = {'A': ('piece',), 'B': ('piece',), 'E': ('piece',), 'H': FORMS}
FORM = os.environ.get('UPLOAD_BOUNDS_FORM')
# B only: the JSON summary (last line of the output) of an A run of the same tree, for the Archive search comparison.
COMPARE_A = Path(os.environ['UPLOAD_BOUNDS_COMPARE_A']) if os.environ.get('UPLOAD_BOUNDS_COMPARE_A') else None
# Where the run's large data goes (fixtures, collector state, downloads; the wrapper's --data-root holds the cluster's data
# directory): its own private directory under DATA_ROOT, removed at the end. Unset: TMPDIR.
DATA_ROOT = Path(os.environ['UPLOAD_BOUNDS_DATA_ROOT']).resolve(strict=True) if os.environ.get('UPLOAD_BOUNDS_DATA_ROOT') else None
WEB_ROOT = Path(os.environ['CHRONICLE_WEB_ROOT']).resolve(strict=True) if os.environ.get('CHRONICLE_WEB_ROOT') else None
CHROMIUM = Path(os.environ['CHRONICLE_CHROMIUM']).resolve(strict=True) if os.environ.get('CHRONICLE_CHROMIUM') else None

# Production values (spec §9): the server at the 8 GiB container's native default heap (80 %) with the default indexing
# budget (2^31 - 1, no configuration key); PostgreSQL with production's current settings (reports/deploy4/PREP.md; the
# role's work_mem is the team deployment's 64 MB, by its chart since 2026-11-26 and the operations text, "Memory": it
# was 4 MB here until 2026-12-07, which is the default of the repository's PostgreSQL module).
PRODUCTION_HEAP = 6871947673
PRODUCTION_BUDGET = 2147483647
PRODUCTION_ROLE_SETTINGS = dict(statement_timeout='30s', lock_timeout='35s', idle_in_transaction_session_timeout='1min', work_mem='64MB')
PRODUCTION_MAX_WAL_SIZE = '1GB'
BODY_BYTES = 268435456
DEPLOYMENT_FILE_BYTES = 8 * GiB
DEPLOYMENT_MESSAGES = 2_000_000
RECORD_BYTES = 32 * MiB
PART_BYTES = 8 * MiB
DIMENSIONS = 768
COLLECTOR_HEAP_MB = 256
PROBE_PERIOD_MS, PROBE_TIMEOUT_S = 100, 1.0
PAGE = 100
MAX_PAGE_BYTES = 64 * MiB
JOB_WAIT_S = 1800
# L5 legs (stage l5): the longest wait for a session's indexing (B′ ≈ 10-14 h; the run's budget is asserted separately),
# the database sampling period, the period of the semantic probe while it publishes, the steady-state searches, the
# probe's query and the longest query (the server's bound is 2,048 characters).
INDEX_WAIT_S, INDEX_SAMPLE_S, ANN_PROBE_S, STEADY_SEARCHES = 20 * 3600, 15, 60, 3
ANN_PROBE_QUERY, SEARCH_QUERY_CHARS = 'synthetic annotation of the session', 2000
# The sampled publication (first sample after W → first sample showing the switch) against the server's logged seconds
# (truncated): each end up to one sampling period late, one second of truncation.
PUBLICATION_TOLERANCE_S = 2 * INDEX_SAMPLE_S + 1
# What the rate of the search rows that P3 inserts is, by the stored form of the space (phase_split).
P3_RATE = {'piece': 'HNSW rows/s', 'text': 'search rows/s'}
DISK_SAMPLE_S = 10
SMOKE_BUDGET = 96 * MiB
# Targets of spec §9: L3 Archive search of a rare literal, the 1 GiB and 4.4 GB runs' difference; L1 CLI download RSS;
# the dashboard download's renderer JS heap; L2 collector CPU of the A run's +5 % append.
ARCHIVE_RARE_SECONDS = 1.0
ARCHIVE_SPREAD_SECONDS = 0.2
ARCHIVE_SAMPLES = 3  # CLI calls per Archive search; the median is judged (one call is noisy on a loaded host)
CLI_DOWNLOAD_RSS = 128 * 10**6
RENDERER_HEAP = 64 * 10**6
APPEND_CPU_SECONDS = 10.0
DOWNLOAD_MIN_RATE = 5 * 10**6  # bytes per second: the download deadlines, generous for this host
NOT_RUN_EXIT = 3
# H (ACC3b): appends of +0.5 % after the root, the stub's mean passage length in windows (E1X's bounded shape), the
# longest wait for one append's publication.
H_APPENDS, H_GROWTH, H_PASSAGE_WINDOWS, H_JOB_WAIT_S = 10, 0.005, 10, 3600
# H in the stored form `text`: the pieces whose stored vectors the harness's conversion of a vector is checked against.
H_CONVERSION_PROBES = 8
# The server's `indexing` capacities when the key is absent (Core.scala IndexingCapacity.defaults): an explicit `indexing`
# object must name them; the same embedding batch size keeps the checkpoints' grouping.
INDEXING_DEFAULTS = dict(annotationSessions=4, embeddingRequests=8, embeddingBatchSize=16)
# H's extra semantic queries: four words of these generator paragraphs (random queries, unlike the needles).
H_POOL_QUERIES = (11, 222, 333, 444, 555, 666, 777, 888)
# H's write accounting: the generation tables an append's publication may write (pg_stat_user_tables tuples inserted,
# updated and deleted between the upload and the end of the switch's retirement, so rows removed again count too), how
# long PostgreSQL may hold a backend's counters before an idle flush (10 s), the segment rows one switch may write
# (constant: no growth with the versions), the tag and passage rows per piece, and the factor by which the later
# appends' WAL, lag and writes may exceed the earlier ones' (medians of the last and first third).
GENERATION_TABLES = ('ch_chunks', 'ch_search_chunks', 'ch_problem_pieces', 'ch_lineage_segments', 'ch_lineage_tags', 'ch_lineage_tag_deltas',
                     'ch_generation_tags', 'ch_problem_passages', 'ch_problem_spans', 'ch_context_spans')
PGSTAT_FLUSH_S, SEGMENT_WRITES_PER_SWITCH, TAG_WRITES_PER_PIECE, SMALL_ROWS = 11, 32, 4, 16
GROWTH_FACTOR = 2.0
D_BOUNDARY_WINDOWS = 2  # D′: re-annotated windows per later complete job beyond the head's (its parent's last window; one of slack)
# B″'s append leg (stage l5) bounds its publication's writes with the same tables and limits (GENERATION_TABLES,
# PGSTAT_FLUSH_S, SEGMENT_WRITES_PER_SWITCH, TAG_WRITES_PER_PIECE, SMALL_ROWS above: ACC e1e6a73a's H bounds); the
# append's marker (letters the vocabulary never uses).
MARKER_B6 = 'wyvern jukebox'
# B only, stage l5, with UPLOAD_BOUNDS_DATA_ROOT: KEEP keeps the indexed state after B5 (the cluster stopped cleanly and
# copied, the run's directory, the fixture's state) in DATA_ROOT/snapshot and the final cluster in DATA_ROOT/final-<time>;
# RESUME restores the snapshot into a new owned cluster and runs B6-B8 against it. The run's directory is DATA_ROOT/run in
# both (the collector knows the session file by its path) and stays.
KEEP, RESUME = os.environ.get('UPLOAD_BOUNDS_KEEP') == '1', os.environ.get('UPLOAD_BOUNDS_RESUME') == '1'
GNU_TIME = '/usr/bin/time'  # the CLI's own peak RSS (spec §9: the CLI under /usr/bin/time -v)
# G (spec §9 as amended by the lead, round 2): the initial 1 GiB replacement ≤ 30 min, the growth and the edit ≤ 30 min,
# the whole run ≤ 60 min (RUNS).
GROWTH_APPENDS, GROWTH_PERCENT, G_UPLOAD_BUDGET_S, GROWTH_BUDGET_S = 20, 0.5, 30 * 60, 30 * 60
# Needles: letters the generated vocabulary never uses (j, k, q, w, x, y, z), so none occurs by chance.
COMMON = 'kobalt needle'
RARE = 'xyzzy quokka'
RARE_APPENDED = 'jinx wizzy'
NO_HIT = 'zyzzyva kumquat'
COMMON_EVERY, COMMON_AT = 101, 7

checks, phases, servers, collectors, deferred = [], [], [], [], []
not_run, outside_stage, clis = [], [], []
running = []  # the server process of the current phase, for its CPU time


def check(label, condition, detail='', defer=False):
    """`defer`: a failure is reported now and fails the run at its end, after the remaining phases ran."""
    if not condition:
        if not defer:
            raise AssertionError(f'{label}: {str(detail)[:4000]}')
        deferred.append(f'{label}: {str(detail)[:4000]}')
        print('not ok -', label, str(detail)[:4000], flush=True)
        return
    checks.append(label)
    print('ok -', label, flush=True)


def note(message):
    print('#', message, flush=True)


def skip(label, reason):
    """A leg of this stage that cannot run with these binaries: reported, and the run ends incomplete (never passed)."""
    not_run.append(f'{label}: {reason}')
    print('not run -', label, '-', reason, flush=True)


def run_form(run):
    """The stored form that the leg `run` states for its embedding space (FORMS): UPLOAD_BOUNDS_FORM for a leg of more
    than one form, which has no default; the one form of a leg of one; None for a leg that states none. A form that is
    not the leg's is refused, as a missing one is where the leg has two: a usage error (exit 2) before anything is
    started."""
    forms = LEG_FORMS.get(run, ())
    if FORM is None and len(forms) == 1:
        return forms[0]
    if FORM is None and not forms:
        return None
    if FORM in forms:
        return FORM
    stated = 'UPLOAD_BOUNDS_FORM is not set' if FORM is None else f'UPLOAD_BOUNDS_FORM={FORM}'
    if len(forms) > 1:
        reason = f'the leg runs in the stored form {" or ".join(forms)} of its embedding space and has no default: set UPLOAD_BOUNDS_FORM to one of them'
    elif forms:
        reason = f'the leg is of the stored form {forms[0]} of its embedding space alone'
    else:
        reason = 'the leg states no stored form of its embedding space (its first start registers the space): unset UPLOAD_BOUNDS_FORM'
    print(f'leg {run}: {stated}: {reason}', file=sys.stderr)
    sys.exit(2)


def smoke_budget():
    """Development scale only: an indexing budget the shrunk large session still exceeds and the small ones fit."""
    return max(int(PRODUCTION_BUDGET * SCALE), SMOKE_BUDGET)


def estimate(messages, message_bytes, fragments, dimensions=DIMENSIONS):
    """IndexingBudget.estimate (CONTRACT "Oversize guards")."""
    k = max(1, 262144 // dimensions)
    arena = -(-fragments // k) * (8 * dimensions * k + 16)
    return 2 * message_bytes + 256 * messages + 13312 * fragments + arena


# ---------------------------------------------------------------- database

def sql(query, *args, timeout=600):
    """Rows of a query as the service role; arguments are bound as psql variables :'arg0', :'arg1', ..."""
    variables = [option for i, value in enumerate(args) for option in ('-v', f'arg{i}={value}')]
    result = subprocess.run(['psql', '-X', '-q', '-At', '-F', '|', '-v', 'ON_ERROR_STOP=1', *variables, '-h', '127.0.0.1', '-p', LOCATION[1],
                             '-U', DATABASE['user'], '-d', LOCATION[2], '-f', '-'], input=query + ';\n', capture_output=True, text=True, timeout=timeout,
                            env=dict(os.environ, PGPASSWORD=Path(DATABASE['passwordFile']).read_text().strip(), PGOPTIONS='-c statement_timeout=0'))
    assert result.returncode == 0, result.stderr
    return [line.split('|') for line in result.stdout.splitlines()]


def one(query, *args):
    rows = sql(query, *args)
    assert len(rows) == 1, rows
    return rows[0] if len(rows[0]) > 1 else rows[0][0]


def production_postgres():
    """Applies production's current settings to the owned cluster (the service role's defaults in its database and
    max_wal_size, as the cluster's peer-authenticated administrator over its socket) and checks that a new service-role
    session sees exactly them."""
    role, database = DATABASE['user'], LOCATION[2]
    assert re.fullmatch(r'\w+', role), role
    statements = [f"ALTER ROLE \"{role}\" IN DATABASE \"{database}\" SET {name} = '{value}'" for name, value in PRODUCTION_ROLE_SETTINGS.items()]
    statements += [f"ALTER SYSTEM SET max_wal_size = '{PRODUCTION_MAX_WAL_SIZE}'", 'SELECT pg_reload_conf()']
    subprocess.run(['psql', '-X', '-q', '-v', 'ON_ERROR_STOP=1', '-h', str(OWNED / 'cluster/socket'), '-p', LOCATION[1], '-d', 'postgres', '-f', '-'],
                   input=';\n'.join(statements) + ';\n', capture_output=True, text=True, timeout=60, check=True)
    names = [*PRODUCTION_ROLE_SETTINGS, 'max_wal_size']
    result = subprocess.run(['psql', '-X', '-At', '-F', '|', '-h', '127.0.0.1', '-p', LOCATION[1], '-U', role, '-d', database, '-c',
                             'SELECT ' + ', '.join(f"current_setting('{name}')" for name in names)], capture_output=True, text=True, timeout=60, check=True,
                            env={**{k: v for k, v in os.environ.items() if k != 'PGOPTIONS'}, 'PGPASSWORD': Path(DATABASE['passwordFile']).read_text().strip()})
    seen = dict(zip(names, result.stdout.strip().split('|')))
    expected = {**PRODUCTION_ROLE_SETTINGS, 'max_wal_size': PRODUCTION_MAX_WAL_SIZE}
    check(f'PostgreSQL: a new service-role session has production\'s settings {json.dumps(expected)}', seen == expected, seen)
    return seen


def wal_lsn():
    return one('SELECT pg_current_wal_insert_lsn()')


def wal_since(lsn):
    return int(one("SELECT pg_wal_lsn_diff(pg_current_wal_insert_lsn(), :'arg0')", lsn))


def du(path):
    """Bytes under `path`. WAL segments recycled during the walk make du complain and exit 1 with a meaningful total; no
    total at all is an error."""
    result = subprocess.run(['du', '-sb', str(path)], capture_output=True, text=True)
    fields = result.stdout.split()
    if not fields or not fields[0].isdigit():
        raise RuntimeError(f'du {path} gave no size (exit {result.returncode}): {result.stderr.strip()[-300:]}')
    return int(fields[0])


WORK = []  # the run's private directory: fixtures, collector state, logs


def cluster_bytes():
    """The owned cluster's directory and, when the wrapper moved it to its --data-root, the data directory there."""
    data = OWNED / 'cluster/data'
    return du(OWNED / 'cluster') + (du(data.resolve(strict=True)) if data.is_symlink() else 0)


def disk():
    return dict(database=int(one('SELECT pg_database_size(current_database())')), cluster=cluster_bytes(), workDir=du(WORK[0]) if WORK else 0)


class DiskPeak:
    """The largest cluster directory + work directory (fixtures included) seen every DISK_SAMPLE_S while a run lasts.
    `stop` fails when a sample failed or the sampler was not running until then, and adds a final measurement."""
    def __init__(self, measure):
        self.measure, self.peak, self.samples, self.error, self.done = measure, 0, 0, None, threading.Event()
        self.thread = threading.Thread(target=self.sample, daemon=True)
        self.thread.start()

    def sample(self):
        try:
            while True:
                self.peak, self.samples = max(self.peak, self.measure()), self.samples + 1
                if self.done.wait(DISK_SAMPLE_S):
                    return
        except BaseException as error:
            self.error = error

    def stop(self):
        alive = self.thread.is_alive()
        self.done.set()
        self.thread.join()
        if self.error is not None:
            raise RuntimeError(f'disk sampling failed after {self.samples} samples') from self.error
        if not alive:
            raise RuntimeError(f'disk sampling ended before the run did ({self.samples} samples)')
        return max(self.peak, self.measure())

    def abandon(self):
        self.done.set()
        self.thread.join()


def consumed_disk():
    return cluster_bytes() + du(WORK[0])


def server_cpu():
    """User and system CPU seconds of the running server process."""
    if not running or running[-1].poll() is not None:
        return 0.0
    fields = Path(f'/proc/{running[-1].pid}/stat').read_text().rsplit(')', 1)[1].split()
    return (int(fields[11]) + int(fields[12])) / os.sysconf('SC_CLK_TCK')


class Phase:
    """Wall time, WAL and disk of one step."""
    def __init__(self, name):
        self.name = name

    def __enter__(self):
        note(f'phase {self.name}')
        self.started, self.lsn, self.cpu = time.monotonic(), wal_lsn(), server_cpu()
        return self

    def __exit__(self, kind, value, trace):
        if kind is None:
            record = dict(name=self.name, wallSeconds=round(time.monotonic() - self.started, 1), walBytes=wal_since(self.lsn),
                          serverCpuSeconds=round(server_cpu() - self.cpu, 1), **disk())
            phases.append(record)
            note(json.dumps(record))


# ---------------------------------------------------------------- synthetic Pi transcripts

class Fixture:
    """One synthetic Pi session whose every message is a pure function of its index (overrides for the fillers that
    make a file exactly its target size and for large records), so reads can be compared exactly."""
    CONSONANTS, VOWELS = 'bcdfghlmnprstv', 'aeiou'
    POOL = None

    def __init__(self, path, session_id, large=None):
        self.path, self.session_id, self.large = path, session_id, dict(large or {})
        self.overrides, self.messages, self.bytes, self.digest = {}, 0, 0, hashlib.sha256()
        self.needles = {COMMON: [], RARE: [], RARE_APPENDED: [], MARKER_B6: []}
        if Fixture.POOL is None:
            rng = random.Random(20261120)
            words = set()
            while len(words) < 3000:
                words.add(''.join(rng.choice(self.CONSONANTS) + rng.choice(self.VOWELS) + (rng.choice(self.CONSONANTS) if rng.random() < 0.3 else '')
                                  for _ in range(rng.choice((1, 2, 2, 3, 3, 4)))))
            words = sorted(words)
            Fixture.POOL = []
            for _ in range(2048):
                sentences = [' '.join(rng.choice(words) for _ in range(rng.randint(5, 18))) for _ in range(rng.randint(3, 12))]
                Fixture.POOL.append(' '.join(s[0].upper() + s[1:] + '.' for s in sentences))

    @staticmethod
    def filled(start, size):
        """Text of exactly `size` ASCII bytes from the paragraph pool."""
        pieces, length, j = [], -1, start  # the joined length: one separator fewer than pieces
        while length < size:
            piece = Fixture.POOL[j % len(Fixture.POOL)]
            pieces.append(piece)
            length += len(piece) + 1
            j += 7
        return ' '.join(pieces)[:size]

    def text(self, i):
        if i in self.overrides:
            return self.overrides[i]
        if i in self.large:
            return self.filled(i, self.large[i])
        count = 60 if i % 1000 == 999 else 3 + (i * 7) % 11
        parts = [f'Message {i}.'] + ([COMMON + '.'] if i % COMMON_EVERY == COMMON_AT else [])
        return ' '.join(parts + [self.POOL[(i * 131 + j * 977) % len(self.POOL)] for j in range(count)])

    def timestamp(self, i):
        return (datetime.datetime(2026, 1, 1, tzinfo=datetime.UTC) + datetime.timedelta(seconds=i)).strftime('%Y-%m-%dT%H:%M:%S.000Z')

    def message(self, i):
        """The message the collector derives from record i + 1 (record 0 is the session header)."""
        return dict(id=f'm{i:07d}', parentId=self.session_id if i == 0 else f'm{i - 1:07d}', role='user' if i % 2 == 0 else 'assistant',
                    text=self.text(i), timestamp=self.timestamp(i), recordIndex=i + 1)

    def line(self, i):
        m = self.message(i)
        record = dict(type='message', id=m['id'], parentId=m['parentId'], timestamp=m['timestamp'],
                      message=dict(role=m['role'], content=[dict(type='text', text=m['text'])]))
        return json.dumps(record, separators=(',', ':')) + '\n'

    def write(self, size, needle=None):
        """Appends records until the file grows by exactly `size` bytes; the last one is a filler carrying `needle`."""
        target = self.bytes + size
        with open(self.path, 'a', encoding='ascii', buffering=16 * MiB) as out:
            def emit(text):
                out.write(text)
                self.digest.update(text.encode('ascii'))
                self.bytes += len(text)
            if self.bytes == 0:
                emit(json.dumps(dict(type='session', version=3, id=self.session_id, timestamp=self.timestamp(0)), separators=(',', ':')) + '\n')
            reserve = 64 * KiB
            while True:
                i = self.messages
                line = self.line(i)
                if self.bytes + len(line) + reserve > target and i not in self.large:
                    break
                emit(line)
                self.messages += 1
                if i % COMMON_EVERY == COMMON_AT and i not in self.large:
                    self.needles[COMMON].append(i)
            i = self.messages
            self.overrides[i] = f'Message {i}.' + (f' {needle}.' if needle else '')
            room = target - self.bytes - len(self.line(i)) - 1
            assert room >= 0, (target, self.bytes)
            self.overrides[i] += ' ' + self.filled(i, room)
            emit(self.line(i))
            self.messages += 1
            if needle:
                self.needles[needle].append(i)
        assert self.bytes == target == self.path.stat().st_size, (self.bytes, target)
        return self

    def edit(self, i):
        """Changes message i's line in place without changing its length (same inode, new content in the file's prefix),
        then re-hashes the file. Returns the line's byte offset."""
        old = self.line(i).encode('ascii')
        text = self.text(i)
        at = text.index(' ', len(f'Message {i}.')) + 1
        self.overrides[i] = text[:at] + 'EDITED' + text[at + len('EDITED'):]
        new = self.line(i).encode('ascii')
        assert len(new) == len(old) and new != old, (i, len(new), len(old))
        with open(self.path, 'r+b') as file, mmap.mmap(file.fileno(), 0, access=mmap.ACCESS_READ) as content:
            offset = content.find(old)
            assert offset >= 0 and content.find(old, offset + 1) < 0, f'message {i} line not found once'
            assert os.pwrite(file.fileno(), new, offset) == len(new)
        self.digest = hashlib.sha256()
        with open(self.path, 'rb') as file:
            for chunk in iter(lambda: file.read(16 * MiB), b''):
                self.digest.update(chunk)
        return offset

    def sha256(self):
        return self.digest.hexdigest()

    def state(self):
        """What `restore` needs besides the file (KEEP)."""
        return dict(path=str(self.path), sessionId=self.session_id, large=sorted(self.large.items()), overrides=sorted(self.overrides.items()),
                    messages=self.messages, bytes=self.bytes, needles=self.needles)

    @staticmethod
    def restore(state):
        """The fixture `state` describes, its digest from the file (RESUME)."""
        fixture = Fixture(Path(state['path']), state['sessionId'], dict(state['large']))
        fixture.overrides, fixture.messages, fixture.bytes, fixture.needles = dict(state['overrides']), state['messages'], state['bytes'], state['needles']
        with open(fixture.path, 'rb') as file:
            for chunk in iter(lambda: file.read(16 * MiB), b''):
                fixture.digest.update(chunk)
        assert fixture.path.stat().st_size == fixture.bytes, (fixture.path, fixture.bytes)
        return fixture

    def summary(self):
        return dict(bytes=self.bytes, messages=self.messages, records=self.messages + 1, large=sorted(self.large.values()))


# ---------------------------------------------------------------- processes

# One line per sample: epoch ms, monotonic start and end (s), status; `stop` once the stop file appeared. A writer
# thread owns the file, so a write held up by the disk (other processes' fsyncs) never delays the next sample.
PROBE = 'media = ' + repr(MEDIA_TYPE) + r'''
import os, queue, sys, threading, time, urllib.request
url, out, period, timeout, stop = sys.argv[1], sys.argv[2], int(sys.argv[3]) / 1000, float(sys.argv[4]), sys.argv[5]
lines = queue.SimpleQueue()
def write():
    with open(out, "a", buffering=1) as f:
        for line in iter(lines.get, None): f.write(line)
writer = threading.Thread(target=write); writer.start()
while not os.path.exists(stop):
    wall, t0 = time.time(), time.monotonic()
    try:
        with urllib.request.urlopen(urllib.request.Request(url, headers={'Accept': media}), timeout=timeout) as r:
            status = r.status if r.headers.get('Content-Type') == media and len(r.read(65537)) <= 65536 else 'invalid-reply'
    except Exception as e: status = type(e).__name__
    t1 = time.monotonic()
    lines.put(f"{int(wall * 1000)} {t0:.4f} {t1:.4f} {status}\n")
    time.sleep(max(0, period - (t1 - t0)))
lines.put("stop\n"); lines.put(None); writer.join()
'''

STUB = r'''
import hashlib, json, math, struct, sys, threading, time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
dimensions, delay_file, port_file, shape_file = int(sys.argv[1]), sys.argv[2], sys.argv[3], sys.argv[4]
# A caller that chooses the port number itself gives it as a fifth argument (scripts/restart-acceptance.py); none: the kernel's choice.
port = int(sys.argv[5]) if len(sys.argv) > 5 else 0
counts = {"annotation": 0, "embedding": 0, "inputs": 0, "errors": 0}; lock = threading.Lock()
def delay():
    try: return float(open(delay_file).read().strip() or "0")
    except OSError: return 0.0
def annotation(source):
    """`default`: one session-long passage, one summary. `bounded N`: a passage ends before a window whose first message
    position hashes to 0 mod N, and the summary names the window's first message position (an open passage's metadata
    changes in every window it continues): the passages E1X measured."""
    shape = open(shape_file).read().split()
    first = source["fragments"][0]["messagePosition"]
    if shape[0] == "bounded":
        keep = int(hashlib.sha256(str(first).encode()).hexdigest()[:8], 16) % int(shape[1]) != 0
        return source.get("previous") is not None and keep, "Synthetic annotation %d" % first
    return source.get("previous") is not None, "Synthetic annotation"
def vector(text):
    # The server sends queryPrefix + query and documentPrefix + chunk text (config.example.json): without them a query
    # equal to a chunk's text gets that chunk's vector.
    for prefix in ("query: ", "passage: "):
        if text.startswith(prefix): text = text[len(prefix):]; break
    out, i = [], 0
    while len(out) < dimensions:
        out.extend(v / 2**31 - 1.0 for v in struct.unpack(">8I", hashlib.sha256(f"{i}:{text}".encode()).digest())); i += 1
    out = out[:dimensions]; n = math.sqrt(sum(v * v for v in out)); return [v / n for v in out]
class Handler(BaseHTTPRequestHandler):
    def log_message(self, *a): pass
    def reply(self, code, value):
        body = json.dumps(value).encode(); self.send_response(code); self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(body))); self.end_headers(); self.wfile.write(body)
    def do_GET(self):
        if self.path == "/counts":
            with lock: return self.reply(200, counts)
        self.reply(404, {})
    def do_POST(self):
        try:
            request = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
            if self.path == "/v1/chat/completions":
                time.sleep(delay())
                source = json.loads(request["messages"][1]["content"]); n = len(source["fragments"]); assert n > 0
                continues, summary = annotation(source)
                content = json.dumps({"parts": [{"kind": "Problem", "start": {"fragmentIndex": 0, "scalarOffset": 0}, "end": {"fragmentIndex": n, "scalarOffset": 0},
                    "continuePrevious": continues, "summary": summary, "tags": ["synthetic"]}]})
                with lock: counts["annotation"] += 1
                return self.reply(200, {"choices": [{"message": {"role": "assistant", "content": content}, "finish_reason": "stop"}]})
            if self.path == "/v1/embeddings":
                data = [{"index": i, "embedding": vector(t)} for i, t in enumerate(request["input"])]
                with lock: counts["embedding"] += 1; counts["inputs"] += len(data)
                return self.reply(200, {"data": data})
            self.reply(404, {})
        except Exception:
            with lock: counts["errors"] += 1
            self.reply(500, {"error": "stub"})
server = ThreadingHTTPServer(("127.0.0.1", port), Handler)
open(port_file, "w").write(str(server.server_address[1]))
server.serve_forever()
'''


def stop_group(process, grace=30):
    if process.poll() is None:
        os.killpg(process.pid, signal.SIGTERM)
        try:
            process.wait(timeout=grace)
        except subprocess.TimeoutExpired:
            os.killpg(process.pid, signal.SIGKILL)
            process.wait(timeout=10)


def measured(args, env, timeout, sink=None):
    """Runs a command to its end under GNU time: (exit status, stdout bytes, stderr text, peak RSS bytes, CPU s, wall s).
    `sink` consumes stdout as it arrives instead (nothing is kept). The peak RSS is the command's own, from GNU time's
    wait4: a child this process starts directly would report this process's high-water mark instead (the RSS high-water
    mark of the address space a vfork child execs from is carried into its ru_maxrss)."""
    started = time.monotonic()
    with tempfile.TemporaryFile() as err, tempfile.NamedTemporaryFile('r') as usage:
        process = subprocess.Popen([GNU_TIME, '-f', '%M %U %S', '-o', usage.name, *args], env=env, stdin=subprocess.DEVNULL, stdout=subprocess.PIPE,
                                   stderr=err, start_new_session=True)
        expired = threading.Event()

        def expire():
            expired.set()
            os.killpg(process.pid, signal.SIGKILL)
        killer = threading.Timer(timeout, expire)
        killer.start()
        out = bytearray()
        try:
            for chunk in iter(lambda: process.stdout.read(MiB), b''):
                if sink is None:
                    out += chunk
                else:
                    sink(chunk)
            process.wait()
        finally:
            killer.cancel()
            process.stdout.close()
        err.seek(0)
        stderr = err.read().decode(errors='replace')
        if expired.is_set():
            raise AssertionError(f'{" ".join(map(str, args[:3]))}: no end within {timeout} s (stopped)')
        lines = usage.read().splitlines()  # a 'Command terminated by signal' line precedes the format after a kill
    fields = lines[-1].split() if lines else []
    assert len(fields) == 3, f'{GNU_TIME} gave no usage for {args[:2]} (exit {process.returncode}): {stderr[-500:]}'
    rss, user, system = int(fields[0]) * KiB, float(fields[1]), float(fields[2])
    return process.returncode, bytes(out), stderr, rss, user + system, time.monotonic() - started


def free_port():
    with socket.socket() as candidate:
        candidate.bind(('127.0.0.1', 0))
        return candidate.getsockname()[1]


def percentile(values, q):
    return values[min(len(values) - 1, int(q * len(values)))] if values else 0


def probe_samples(path):
    """(monotonic start, monotonic end, status, epoch ms) of every sample, and whether the probe stopped on request."""
    lines = path.read_text().splitlines() if path.exists() else []
    return [(float(start), float(end), status, int(wall)) for wall, start, end, status in (line.split() for line in lines if line != 'stop')], 'stop' in lines


def probe_coverage(samples, start, end, shutdown=False):
    """The interval [start, end] (monotonic s) is monitored when every sample that starts inside it is a 200 within the
    1 s deadline (monotonic elapsed time, not the socket timeout) and no stretch longer than two probe periods passes
    without a sample in flight or one completed within it. `shutdown`: the server was asked to stop at `end`, so a sample
    in flight then is not judged by its answer if it had run less than the deadline at `end` (its start still counts as
    coverage); one already overdue at `end` is a failure."""
    deadline = PROBE_TIMEOUT_S
    crossing = [s for s in samples if shutdown and s[0] <= end < s[1] and end - s[0] < deadline]
    measured = [s for s in samples if start <= s[0] <= end and s not in crossing]
    failures = [(round(a - start, 3), round((b - a) * 1000, 1), status) for a, b, status, _ in measured if status != '200' or b - a >= deadline]
    covered, gap = start, 0.0
    for sample in sorted(samples):
        a, b, status = sample[:3]
        if b < start or a > end:
            continue
        if sample in crossing:
            gap, covered = max(gap, a - covered), end
        elif status == '200' and b - a < deadline:
            gap, covered = max(gap, a - covered), max(covered, b)
    gap = max(gap, end - covered)
    latencies = sorted((b - a) * 1000 for a, b, status, _ in measured if status == '200')
    return dict(probes=len(measured), failures=len(failures), firstFailures=failures[:5], intervalSeconds=round(end - start, 1),
                maxGapMs=round(gap * 1000, 1), maxMs=round(latencies[-1], 1) if latencies else None, p99Ms=round(percentile(latencies, 0.99), 1),
                p999Ms=round(percentile(latencies, 0.999), 1), over500Ms=sum(1 for ms in latencies if ms > 500), allowedGapMs=2 * PROBE_PERIOD_MS)


def probe_ok(probe):
    return probe['probes'] > 0 and probe['failures'] == 0 and probe['maxGapMs'] <= probe['allowedGapMs'] and probe['aliveAtStop'] and probe['stoppedOnRequest']


class Probe:
    """GET /api/versions every 100 ms with a 1 s deadline, from before the server starts until it is asked to stop."""
    def __init__(self, root, label, origin):
        self.file, self.stop_file = root / f'probe-{label}.txt', root / f'probe-{label}.stop'
        self.process = subprocess.Popen([sys.executable, '-c', PROBE, origin + '/api/versions', str(self.file), str(PROBE_PERIOD_MS), str(PROBE_TIMEOUT_S),
                                         str(self.stop_file)], stdin=subprocess.DEVNULL, start_new_session=True)

    def stop(self, ready):
        """Coverage of [ready, now]: the server's measured interval, from its readiness to this stop request."""
        alive, requested = self.process.poll() is None, time.monotonic()
        self.stop_file.write_text('')
        try:
            self.process.wait(timeout=PROBE_TIMEOUT_S + 5)
        except subprocess.TimeoutExpired:
            stop_group(self.process, 5)
        samples, stopped = probe_samples(self.file)
        return dict(probe_coverage(samples, ready, requested), aliveAtStop=alive, stoppedOnRequest=stopped)


class Stub:
    def __init__(self, root):
        self.delay_file, self.shape_file, port_file = root / 'stub-delay', root / 'stub-shape', root / 'stub-port'
        port_file.unlink(missing_ok=True)  # a resumed run's directory holds the earlier stub's
        self.delay(0)
        self.shape('default')
        self.process = subprocess.Popen([sys.executable, '-c', STUB, str(DIMENSIONS), str(self.delay_file), str(port_file), str(self.shape_file)],
                                        stdin=subprocess.DEVNULL, start_new_session=True)
        deadline = time.monotonic() + 30
        while not port_file.exists() or not port_file.read_text():
            assert self.process.poll() is None and time.monotonic() < deadline, 'stub model server start'
            time.sleep(0.1)
        self.origin = f'http://127.0.0.1:{port_file.read_text()}'

    def delay(self, seconds):
        self.delay_file.write_text(str(seconds))

    def shape(self, value):
        """The passages the stub's annotations make (STUB `annotation`): `default` or `bounded N`."""
        self.shape_file.write_text(value)

    def counts(self):
        with urllib.request.urlopen(self.origin + '/counts', timeout=5) as response:
            return json.loads(response.read())

    def stop(self):
        stop_group(self.process, 5)


GC = re.compile(r'^\[([\d.]+)s\] GC\(\d+\) Pause (\w+) GC \(.*?\) ([\d.]+)M->([\d.]+)M ([\d.]+)ms$', re.M)


class Server:
    """The native server in `serve` (normal indexing workers) or `serve-standby` (no workers) with a bounded heap and
    -XX:+PrintGC, probed every 100 ms."""
    def __init__(self, root, label, binary, config, heap, mode='serve'):
        self.root, self.label, self.binary, self.heap, self.mode = root, label, binary, heap, mode
        self.config = json.loads(Path(config).read_text())
        self.origin = self.config['allowedOrigin']
        self.log_path = root / f'server-{label}.log'
        log = self.log_path.open('x')
        self.probe = Probe(root, label, self.origin)
        self.started = time.monotonic()
        self.process = subprocess.Popen([str(binary), f'-XX:MaxHeapSize={heap}', '-XX:+PrintGC', mode, str(config)], stdin=subprocess.DEVNULL,
                                        stdout=log, stderr=subprocess.STDOUT, start_new_session=True, env=dict(os.environ, HOME=str(root / 'home')))
        log.close()
        deadline = time.monotonic() + 300
        while True:
            if self.process.poll() is not None:
                self.probe.stop(time.monotonic())
                raise AssertionError(f'the {label} server exited during start: {self.log_path.read_text()[-3000:]}')
            try:
                probe = urllib.request.Request(self.origin + '/api/versions', headers={'Accept': MEDIA_TYPE})
                with urllib.request.urlopen(probe, timeout=1) as response:
                    if response.status == 200 and response.headers.get('Content-Type') == MEDIA_TYPE:
                        break
            except OSError:
                pass
            assert time.monotonic() < deadline, 'server readiness'
            time.sleep(0.2)
        self.ready = time.monotonic()
        note(f'{label} server ready after {self.ready - self.started:.1f} s')
        running.append(self.process)

    def alive(self):
        return self.process.poll() is None

    def gc_peaks(self, start, end):
        """Peak heap after a full collection and before any collection (MB) among the collections between the monotonic
        times start and end (GC lines carry seconds since the process started)."""
        log = self.log_path.read_text(errors='replace')
        within = [(kind, float(before), float(after)) for at, kind, before, after, _ in GC.findall(log) if start <= self.started + float(at) <= end]
        return dict(collections=len(within), fullCollections=sum(1 for kind, _, _ in within if kind == 'Full'),
                    peakLiveHeapMB=max((after for kind, _, after in within if kind == 'Full'), default=None),
                    peakHeapBeforeCollectionMB=max((before for _, before, _ in within), default=None))

    def stop(self):
        probe = self.probe.stop(self.ready)
        alive = self.alive()
        stop_group(self.process)
        log = self.log_path.read_text(errors='replace')
        gcs = [(kind, float(before), float(after), float(pause)) for _, kind, before, after, pause in GC.findall(log)]
        full = sorted(pause for kind, _, _, pause in gcs if kind == 'Full')
        summary = dict(label=self.label, mode=self.mode, binary=str(self.binary), heap=self.heap, wallSeconds=round(time.monotonic() - self.started, 1), aliveAtStop=alive,
                       outOfMemory=len(re.findall(r'OutOfMemoryError|Java heap space', log)),
                       peakLiveHeapMB=max((after for kind, _, after, _ in gcs if kind == 'Full'), default=None),
                       peakHeapAfterAnyCollectionMB=max((after for _, _, after, _ in gcs), default=None),
                       peakHeapBeforeCollectionMB=max((before for _, before, _, _ in gcs), default=None),
                       fullCollections=len(full), fullPauseMaxMs=full[-1] if full else None, fullPauseP99Ms=percentile(full, 0.99), probe=probe)
        servers.append(summary)
        note(json.dumps(summary))
        return summary


NODE_GC = re.compile(r'ms: (Scavenge|Mark-Compact|Mark-Sweep|Minor Mark-Sweep)[^\d]*?([\d.]+) \(([\d.]+)\) -> ([\d.]+) \(([\d.]+)\) MB')


class Proxy:
    """The collector's endpoint: forwards every request to the server and logs method, path (ids elided), status,
    milliseconds and body bytes, and the answer of every request that is not a part (progress reports, opens, commits)."""
    def __init__(self, root, target, codec):
        target = urllib.parse.urlsplit(target)
        self.log = open(root / 'proxy.log', 'a', buffering=1)
        log = self.log

        class Handler(BaseHTTPRequestHandler):
            protocol_version = 'HTTP/1.1'

            def log_message(self, *args):
                pass

            def forward(self):
                started = time.time()
                length = int(self.headers.get('Content-Length') or 0)
                body = self.rfile.read(length) if length else None
                upstream = http.client.HTTPConnection(target.hostname, target.port, timeout=900)
                try:
                    upstream.request(self.command, self.path, body=body, headers={k: v for k, v in self.headers.items() if k.lower() not in ('host', 'connection', 'keep-alive')})
                    response = upstream.getresponse()
                    data = response.read(64 * KiB + 1)
                    assert len(data) <= 64 * KiB, 'oversized collector response'
                finally:
                    upstream.close()
                path = re.sub(r'[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}', ':id', self.path)
                answer = ''
                if response.getheader('Content-Type') != MEDIA_TYPE:
                    answer = 'no-ueba-reply'
                elif response.status >= 300:
                    failure = codec.decode('chronicle', 'Failure', data)
                    answer = json.dumps(dict(code=failure['code']))[:300]
                elif not path.endswith('/parts'):
                    if path == '/api/collector/progress':
                        kind = 'CollectorProgressAck'
                    elif path.endswith('/commit') or path == '/api/ingest':
                        kind = 'IngestReceipt'
                    elif self.command == 'GET' and path == '/api/ingest/uploads':
                        kind = 'UploadLimits'
                    else:
                        kind = 'UploadState'
                    answer = json.dumps(codec.decode('chronicle', kind, data), separators=(',', ':'))[:300]
                log.write(f'{int(started * 1000)} {(time.time() - started) * 1000:.1f} {self.command} {path} {response.status} {length} {len(data)} {answer}\n')
                try:
                    self.send_response(response.status)
                    for name, value in response.getheaders():
                        if name.lower() not in ('transfer-encoding', 'connection', 'content-length'):
                            self.send_header(name, value)
                    self.send_header('Content-Length', str(len(data)))
                    self.end_headers()
                    self.wfile.write(data)
                except OSError as error:
                    log.write(f'{int(time.time() * 1000)} client-gone {self.command} {path} {type(error).__name__}\n')
            do_GET = do_POST = forward

        self.server = ThreadingHTTPServer(('127.0.0.1', 0), Handler)
        self.origin = f'http://127.0.0.1:{self.server.server_address[1]}'
        threading.Thread(target=self.server.serve_forever, daemon=True).start()

    def lines(self):
        return Path(self.log.name).read_text().splitlines()

    def summary(self, since=0):
        lines = self.lines()[since:]
        rows = [line.split(' ', 7) for line in lines if ' client-gone ' not in line]
        parts = sorted(float(r[1]) for r in rows if r[3].endswith('/parts'))
        unanswered = sum(1 for line in lines if ' client-gone ' in line)
        failed = [dict(ms=float(r[1]), request=f'{r[2]} {r[3]}', status=int(r[4]), answer=r[7] if len(r) > 7 else '') for r in rows if int(r[4]) >= 300]
        reports = [r for r in rows if r[3] == '/api/collector/progress']
        return dict(requests=len(rows), parts=len(parts), partMsP50=percentile(parts, 0.5), partMsP99=percentile(parts, 0.99), partMsMax=parts[-1] if parts else None,
                    over15s=sum(1 for r in rows if float(r[1]) > 15000), clientGone=unanswered, failed=failed[:20], progressReports=len(reports),
                    progressNotAccepted=[r[7] for r in reports if len(r) > 7 and '"accepted":true' not in r[7]][:10])

    def stop(self):
        self.server.shutdown()
        self.server.server_close()


class Collector:
    """The tree's collector, `--once`, under --max-old-space-size=256 with --trace-gc, straight to the server (through the
    logging proxy only with UPLOAD_BOUNDS_PROXY=1). After every run its `--status --json` is read: no `report-failed`
    diagnostic may remain (U8 finding 1), and the per-source `lastPass` of the incremental append (spec §2.2 item 6) is
    looked up there."""
    def __init__(self, root, origin, token_file, max_file_bytes, max_messages, codec):
        self.root, self.home = root, root / 'home'
        self.config = root / 'collector.json'
        self.proxy = Proxy(root, origin, codec) if PROXY else None
        self.config.write_text(json.dumps(dict(enabled=True, endpoint=self.proxy.origin if PROXY else origin, tokenFile=str(token_file),
                                               stateDir=str(root / 'collector-state'), homeDir=str(self.home), discoverYolo=False, quietMs=0,
                                               uploadProtocol='parts', maxFileBytes=max_file_bytes, maxScanBytes=max_file_bytes, maxMessages=max_messages,
                                               maxRecordBytes=RECORD_BYTES)))
        self.env = {k: v for k, v in os.environ.items() if not k.startswith('CHRONICLE_') and k not in ('NODE_OPTIONS', 'NODE_PATH')}
        self.env.update(HOME=str(self.home))
        self.runs, self.last_status = len(list(root.glob('collector-*.out'))), None

    def sessions(self, project):
        directory = self.home / '.pi/agent/sessions' / project
        directory.mkdir(parents=True, exist_ok=True)
        return directory

    def once(self, label):
        self.runs += 1
        out, err = self.root / f'collector-{self.runs}.out', self.root / f'collector-{self.runs}.err'
        started, before, mark = time.monotonic(), resource.getrusage(resource.RUSAGE_CHILDREN), len(self.proxy.lines()) if PROXY else 0
        with out.open('x') as stdout, err.open('x') as stderr:
            code = subprocess.run([NODE, f'--max-old-space-size={COLLECTOR_HEAP_MB}', '--trace-gc', str(COLLECTOR), '--config', str(self.config), '--once'],
                                  env=self.env, stdin=subprocess.DEVNULL, stdout=stdout, stderr=stderr, timeout=7200).returncode
        wall, after = time.monotonic() - started, resource.getrusage(resource.RUSAGE_CHILDREN)
        cpu = after.ru_utime + after.ru_stime - before.ru_utime - before.ru_stime
        text = out.read_text()
        results = [line[line.index('{"'):] for line in text.splitlines() if '{"' in line]
        gcs = [(kind, float(before), float(after)) for kind, before, _, after, _ in NODE_GC.findall(text)]
        status = self.status()
        reports = [d for d in status.get('diagnostics', []) if d.get('code') == 'report-failed']
        summary = dict(label=label, exit=code, wallSeconds=round(wall, 1), cpuSeconds=round(cpu, 1), heapLimitMB=COLLECTOR_HEAP_MB,
                       peakLiveHeapMB=max((after for kind, _, after in gcs if kind == 'Mark-Compact'), default=None),
                       peakHeapBeforeCollectionMB=max((before for _, before, _ in gcs), default=None),
                       fullCollections=sum(1 for kind, _, _ in gcs if kind == 'Mark-Compact'),
                       outOfMemory='heap out of memory' in text + err.read_text(), path='logging proxy' if PROXY else 'direct',
                       requests=self.proxy.summary(mark) if PROXY else None, reportFailed=reports, reporting=status.get('reporting'))
        collectors.append(summary)
        note(json.dumps(summary))
        (self.root / f'collector-{self.runs}.result').write_text('\n'.join(line for line in text.splitlines() if not NODE_GC.search(line)) + '\n')
        if code != 0:
            note(f'{label}: collector result {results[-1] if results else None}')
            note(f'{label}: collector queue ' + json.dumps(status.get('queue'))[:4000])
            note(f'{label}: collector diagnostics ' + json.dumps(status.get('diagnostics'))[:4000])
        check(f'{label}: the collector prints its result, no out-of-memory, within {COLLECTOR_HEAP_MB} MB of heap',
              not summary['outOfMemory'] and results, (code, err.read_text()[-2000:], text[-2000:]))
        check(f'{label}: --once exits 0 (no upload failure, nothing left, no failed progress report; collector {summary["path"]})', code == 0,
              dict(exit=code, requests=summary['requests']), defer=True)
        check(f'{label}: no report-failed diagnostic after the run (collector {summary["path"]})', not reports, reports, defer=True)
        return json.loads(results[-1])

    def status(self):
        result = subprocess.run([NODE, f'--max-old-space-size={COLLECTOR_HEAP_MB}', str(COLLECTOR), '--config', str(self.config), '--status', '--json'],
                                env=self.env, stdin=subprocess.DEVNULL, capture_output=True, text=True, timeout=120, check=True)
        self.last_status = json.loads(result.stdout)
        return self.last_status

    def last_pass(self, fixture):
        """The `lastPass` of the fixture's file in `--status --json` `sources` after the latest run (C1: the entry whose
        pathId is the SHA-256 of the file's path), or None when the collector reports no `sources` (no incremental
        append)."""
        if 'sources' not in self.last_status:
            return None
        entries = [entry for entry in self.last_status['sources'] if entry['pathId'] in path_ids(fixture.path)]
        assert len(entries) == 1, f'lastPass of {fixture.path}: {json.dumps(self.last_status["sources"])[:2000]}'
        return entries[0]['lastPass']

    def diagnostics(self, code, fixture):
        return [d for d in self.last_status.get('diagnostics', []) if d.get('code') == code and d.get('pathId') in path_ids(fixture.path)]


def path_ids(path):
    """The collector's pathId of a file (SHA-256 of its path), as given and resolved."""
    return {hashlib.sha256(str(candidate).encode()).hexdigest() for candidate in (path, os.path.realpath(path))}


class Cli:
    """The tree's CLI; every call's peak RSS and wall time are recorded (`clis`)."""
    def __init__(self, root, origin, password_file):
        self.origin, self.env = origin, dict({k: v for k, v in os.environ.items() if not k.startswith('CHRONICLE_')}, HOME=str(root / 'home'),
                                             CHRONICLE_STATE_DIR=str(root / 'cli-state'))
        self.call('login', '--login', 'alice', '--password-file', str(password_file), expect=0)

    def run(self, args, sink=None, timeout=180, json_output=True):
        code, out, err, rss, cpu, wall = measured([str(CLI), '--url', self.origin, '--allow-insecure-http', *(['--json'] if json_output else []),
                                                   '--timeout-ms', '120000', *args], self.env, timeout, sink)
        clis.append(dict(command=args[0], exit=code, peakRssBytes=rss, cpuSeconds=round(cpu, 1), wallSeconds=round(wall, 2)))
        return code, out, err, rss, wall

    def call(self, *args, expect=0):
        code, out, err, _, elapsed = self.run(args)
        assert (code == 0) == (expect == 0), f'chronicle {args[0]}: exit {code}: {err[-2000:]} {out[-2000:].decode(errors="replace")}'
        return (json.loads(out) if expect == 0 else err), elapsed

    def result(self, *args):
        value, elapsed = self.call(*args, '--auth', 'session')
        return next(iter(value.values()))['result'], elapsed

    def downloads(self):
        """Whether this CLI has `raw --output` (spec §1.5)."""
        help_text, _ = self.call('help', 'raw')
        return '--output' in json.dumps(help_text)


def reply(codec, response, name):
    assert response.headers.get('Content-Type') == MEDIA_TYPE, (response.status, name)
    data = response.read(64 * KiB + 1)
    assert len(data) <= 64 * KiB, f'oversized {name}'
    return codec.decode('chronicle', name, data)


def login_cookie(origin, password, codec):
    """`chronicle_session=…` of a browser login as alice."""
    request = urllib.request.Request(origin + '/api/login', method='POST', data=codec.encode('chronicle', 'LoginRequest', dict(login='alice', password=password)),
                                     headers={'Accept': MEDIA_TYPE, 'Content-Type': MEDIA_TYPE, 'Origin': origin})
    with urllib.request.urlopen(request, timeout=30) as response:
        reply(codec, response, 'LoginResponse')
        return next(value.split(';')[0] for name, value in response.headers.items() if name.lower() == 'set-cookie' and value.startswith('chronicle_session='))


class WebSocket:
    """WebSocket framing for Chronicle (binary) and Chromium DevTools (text); pings may interleave fragments."""
    def __init__(self, host, port, path, headers=(), timeout=600):
        self.socket = socket.create_connection((host, int(port)), timeout=timeout)
        key = base64.b64encode(os.urandom(16)).decode()
        extra = ''.join(f'{name}: {value}\r\n' for name, value in headers)
        self.socket.sendall((f'GET {path} HTTP/1.1\r\nHost: {host}:{port}\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Key: {key}\r\n'
                             f'Sec-WebSocket-Version: 13\r\n{extra}\r\n').encode())
        head = b''
        while b'\r\n\r\n' not in head:
            chunk = self.socket.recv(1)
            assert chunk, f'websocket handshake: {head!r}'
            head += chunk
        assert head.startswith(b'HTTP/1.1 101'), head

    def exact(self, n):
        data = bytearray()
        while len(data) < n:
            chunk = self.socket.recv(min(n - len(data), MiB))
            assert chunk, 'socket closed'
            data += chunk
        return bytes(data)

    def frame(self, opcode, payload):
        mask = os.urandom(4)
        length = len(payload)
        header = bytes([0x80 | opcode]) + (bytes([0x80 | length]) if length < 126 else bytes([0x80 | 126]) + length.to_bytes(2, 'big') if length < 65536
                                            else bytes([0x80 | 127]) + length.to_bytes(8, 'big'))
        self.socket.sendall(header + mask + bytes(b ^ mask[i % 4] for i, b in enumerate(payload)))

    def receive(self, expected, limit):
        message = bytearray()
        while True:
            first, second = self.exact(2)
            assert not (first & 0x70 or second & 0x80), 'unexpected extension or mask'
            length = second & 0x7f
            length = int.from_bytes(self.exact(2 if length == 126 else 8), 'big') if length >= 126 else length
            opcode = first & 0x0f
            if opcode in (9, 10):
                assert first & 0x80 and length <= 125, 'invalid control frame'
                payload = self.exact(length)
                if opcode == 9:
                    self.frame(10, payload)
                continue
            assert opcode == expected, f'websocket opcode {opcode}, expected {expected}'
            assert length <= limit - len(message), 'oversized WebSocket reply'
            message += self.exact(length)
            if first & 0x80:
                return bytes(message)
            expected = 0  # continuation only

    def close(self):
        self.socket.close()


class Rpc:
    """The browser protocol over the minimal WebSocket client (cookie login, Hello, the server's Ping answered): failure
    messages, which the CLI replaces by its own text, and pages read both ways."""
    def __init__(self, origin, password, codec):
        host, port = origin.removeprefix('http://').split(':')
        self.codec = codec
        self.socket = WebSocket(host, port, '/api/ws', [('Origin', origin), ('Cookie', login_cookie(origin, password, codec))])
        hello = self.call({'Hello': {'versions': ['1.9.0']}})
        assert 'Hello' in hello, hello

    def send(self, request, operation):
        payload = self.codec.encode('chronicle', 'ClientEnvelope', dict(requestId=request, operation=operation))
        assert len(payload) <= 64 * KiB
        self.socket.frame(2, payload)

    def call(self, operation):
        request = str(uuid.uuid4())
        self.send(request, operation)
        while True:
            # This fixture requests messages (one page or one large record) and GetRaw errors only.
            envelope = self.codec.decode('chronicle', 'ServerEnvelope', self.socket.receive(2, MAX_PAGE_BYTES + MiB))
            if 'Ping' in envelope['result']:
                self.send(envelope['requestId'], {'Pong': envelope['result']['Ping']})
            elif envelope['requestId'] == request:
                return envelope['result']

    def close(self):
        self.socket.close()


class Chromium:
    """Headless Chromium driven over the DevTools protocol (no dependency): opens the dashboard's session view with Info
    shown, clicks the raw download link with the mouse, and samples the page's JS heap until the browser has saved the
    file. A context manager owning its short private directory (profile, temporary files: Chromium's singleton socket),
    its process group and its DevTools socket from creation to shutdown: whatever fails, start included, each is released
    (browser closed, socket closed, group stopped, directory removed)."""
    def __init__(self, root, binary=None):
        self.root, self.binary, self.saved, self.log = root, binary or CHROMIUM, root / 'chromium-downloads', root / 'chromium.log'

    def __enter__(self):
        with contextlib.ExitStack() as stack:
            self.short = Path(stack.enter_context(tempfile.TemporaryDirectory(prefix='acc-chromium-')))
            self.profile = self.short / 'profile'
            for directory in (self.profile, self.short / 'tmp'):
                directory.mkdir()
            self.saved.mkdir(exist_ok=True)
            with self.log.open('x') as log:
                self.process = subprocess.Popen([str(self.binary), '--headless=new', '--no-sandbox', '--disable-gpu', '--no-first-run', '--no-default-browser-check',
                                                 '--disable-extensions', '--disable-background-networking', '--disable-sync', '--window-size=1600,1000',
                                                 '--remote-debugging-port=0', f'--user-data-dir={self.profile}', 'about:blank'],
                                                stdin=subprocess.DEVNULL, stdout=log, stderr=subprocess.STDOUT, start_new_session=True,
                                                env=dict(os.environ, HOME=str(self.root / 'home'), TMPDIR=str(self.short / 'tmp')))
            stack.callback(stop_group, self.process, 10)
            active, deadline = self.profile / 'DevToolsActivePort', time.monotonic() + 60
            while not (active.exists() and len(active.read_text().splitlines()) == 2):
                assert self.process.poll() is None and time.monotonic() < deadline, f'chromium start: {self.log.read_text()[-2000:]}'
                time.sleep(0.1)
            port, path = active.read_text().splitlines()
            self.socket = WebSocket('127.0.0.1', port, path)
            stack.callback(self.socket.close)
            stack.callback(self.close_browser)
            self.sequence, self.events = 0, []
            self.release = stack.pop_all()
        return self

    def __exit__(self, kind, value, trace):
        self.release.close()

    def close_browser(self):
        try:
            self.call('Browser.close')
        except (AssertionError, OSError):
            pass

    def call(self, method, params=None, session=None):
        self.sequence += 1
        command = dict(id=self.sequence, method=method, params=params or {}, **({'sessionId': session} if session else {}))
        self.socket.frame(1, json.dumps(command).encode())
        while True:
            message = json.loads(self.socket.receive(1, MAX_PAGE_BYTES))
            if message.get('id') == self.sequence:
                assert 'error' not in message, f'{method}: {message["error"]}'
                return message['result']
            if 'method' in message:
                self.events.append(message)

    def download(self, origin, cookie, session_id, revision, timeout):
        """(saved file, suggested name, peak JS heap of the page in bytes, heap samples, seconds from the click to the end)."""
        target = self.call('Target.createTarget', dict(url='about:blank'))['targetId']
        page = self.call('Target.attachToTarget', dict(targetId=target, flatten=True))['sessionId']
        name, value = cookie.split('=', 1)
        assert self.call('Network.setCookie', dict(name=name, value=value, url=origin + '/', httpOnly=True, sameSite='Strict'), page)['success']
        self.call('Browser.setDownloadBehavior', dict(behavior='allow', downloadPath=str(self.saved), eventsEnabled=True))
        self.call('Page.navigate', dict(url=f'{origin}/#/session/{session_id}?rev={revision}&pane=info'), page)
        href = f'/api/raw/{session_id}/{revision}/0'
        locate = ('(() => { const a = document.querySelector(\'a[download][href="' + href + '"]\'); if (!a) return null; a.scrollIntoView({block: "center"}); '
                  'const r = a.getBoundingClientRect(); return {x: r.x + r.width / 2, y: r.y + r.height / 2, text: a.textContent}; })()')
        deadline = time.monotonic() + 120
        while (link := self.call('Runtime.evaluate', dict(expression=locate, returnByValue=True), page)['result'].get('value')) is None:
            assert time.monotonic() < deadline, 'the dashboard shows no raw download link: ' + str(self.call('Runtime.evaluate', dict(
                expression='document.body.innerText.slice(0, 2000)', returnByValue=True), page)['result'].get('value'))
            time.sleep(0.2)
        clicked = time.monotonic()
        for kind in ('mouseMoved', 'mousePressed', 'mouseReleased'):
            self.call('Input.dispatchMouseEvent', dict(type=kind, x=link['x'], y=link['y'], button='left', clickCount=1), page)
        peak, samples, begun, state, deadline = 0, 0, None, None, time.monotonic() + timeout
        while state not in ('completed', 'canceled'):
            assert time.monotonic() < deadline, f'the browser download did not end within {timeout:.0f} s (state {state})'
            peak, samples = max(peak, int(self.call('Runtime.getHeapUsage', {}, page)['usedSize'])), samples + 1
            for event in self.events:
                if event['method'] == 'Browser.downloadWillBegin':
                    begun = event['params']
                elif event['method'] == 'Browser.downloadProgress' and begun is not None and event['params']['guid'] == begun['guid']:
                    state = event['params']['state']
            self.events.clear()
            if state not in ('completed', 'canceled'):
                time.sleep(0.5)
        elapsed = time.monotonic() - clicked
        peak = max(peak, int(self.call('Runtime.getHeapUsage', {}, page)['usedSize']))
        assert state == 'completed', f'the browser download ended {state}'
        return self.saved / begun['suggestedFilename'], begun['suggestedFilename'], peak, samples + 1, elapsed, link['text']


# ---------------------------------------------------------------- the server side of a run

class IndexWatch:
    """Samples one job from the database every INDEX_SAMPLE_S in a thread, from before any worker can claim it (started
    while no server with workers runs) until it completes or fails: state, attempts, windows, the staged phase and step,
    search and chunk row inserts, WAL since the start; and, while it publishes, one semantic search every ANN_PROBE_S
    (outcome, `unavailable` included, and latency)."""
    def __init__(self, harness, session, revision):
        self.harness, self.session, self.revision = harness, session, revision
        self.job = one("SELECT id FROM ch_jobs WHERE session_id=:'arg0' AND revision=:'arg1'", session, revision)
        self.lsn, self.started, self.samples, self.probes, self.error = wal_lsn(), time.monotonic(), [], [], None
        self.stop = threading.Event()
        self.thread = threading.Thread(target=self.sample, daemon=True)
        self.thread.start()

    def sample(self):
        try:
            next_probe = 0.0
            while True:
                row = one("SELECT j.state, coalesce(j.error,''), j.attempts, j.completed_windows, coalesce(j.total_windows,-1), coalesce(g.phase,''), "
                          "coalesce(g.resume->>'step',''), (SELECT n_tup_ins FROM pg_stat_user_tables WHERE relname='ch_search_chunks'), "
                          "(SELECT n_tup_ins FROM pg_stat_user_tables WHERE relname='ch_chunks'), pg_wal_lsn_diff(pg_current_wal_insert_lsn(), :'arg1') "
                          "FROM ch_jobs j LEFT JOIN ch_staged_generations g ON g.job_id=j.id AND g.run_id=j.run_id WHERE j.id=:'arg0'", self.job, self.lsn)
                now = time.monotonic()
                sample = dict(t=round(now - self.started, 1), wall=round(time.time(), 1), state=row[0], error=row[1], attempts=int(row[2]), completed=int(row[3]),
                              total=int(row[4]), phase=row[5], step=row[6], searchRows=int(row[7]), chunkRows=int(row[8]), wal=int(float(row[9])))
                self.samples.append(sample)
                if sample['state'] in ('Complete', 'Failed'):
                    return
                if sample['phase'] and now >= next_probe:
                    self.probes.append(dict(t=sample['t'], phase=sample['phase'], **self.harness.search_outcome('semantic', ANN_PROBE_QUERY)))
                    next_probe = now + ANN_PROBE_S
                if now - self.started >= INDEX_WAIT_S:
                    raise AssertionError(f'the job did not end within {INDEX_WAIT_S} s: {sample}')
                if self.stop.wait(INDEX_SAMPLE_S):
                    return
        except BaseException as error:
            self.error = error

    def finish(self, label):
        """Waits for the job's end while the server stays alive; the monotonic end. A sampling failure fails the run."""
        while self.thread.is_alive():
            self.thread.join(INDEX_SAMPLE_S)
            server = self.harness.server
            if server is not None and not server.alive():
                self.stop.set()
                raise AssertionError(f'{label}: the server exited during indexing: {server.log_path.read_text(errors="replace")[-3000:]}')
        if self.error is not None:
            raise RuntimeError(f'{label}: the indexing watch failed') from self.error
        return time.monotonic()


def embedding_space(embedding):
    """The embedding space of a server whose configuration has the block `embedding`, as the server derives it
    (ponygirls.retrieval.EmbeddingSpace): its id, the SHA-256 of its descriptor, and the descriptor."""
    descriptor = json.dumps(['embedding-space-v2', embedding['model'], embedding['revision'], embedding['dimensions'], embedding['sendDimensions'],
                             embedding['queryPrefix'], embedding['documentPrefix'], 'cosine'], separators=(',', ':'))
    return hashlib.sha256(descriptor.encode()).hexdigest(), descriptor


def plant_piece(embedding):
    """The row of the embedding space of `embedding`, written before a run's first start on its new database as the
    release before the stored forms registered a space (Harness.prepare has the reasons)."""
    space, descriptor = embedding_space(embedding)
    sql("CREATE TABLE ch_embedding_spaces(id text PRIMARY KEY, descriptor jsonb NOT NULL); "
        "INSERT INTO ch_embedding_spaces(id,descriptor) VALUES(:'arg0',:'arg1'::jsonb) ON CONFLICT DO NOTHING", space, descriptor)


def text_relations(space):
    """Of the embedding space whose id is `space`, in the form `text` (StoredVector.Text): its vector table and that
    table's index, which is the space's one vector index; its reference table, that table's index, and its trigger,
    which queues the key of each reference that goes; all named by the first 32 hexadecimal digits of the id."""
    vectors, references = f'ch_text_vectors_{space[:32]}', f'ch_text_pieces_{space[:32]}'
    return dict(vectors=vectors, index=f'{vectors}_hnsw', references=references, referencesIndex=f'{references}_text', trigger=f'{references}_removed')


def registered(label, embedding, form):
    """After a start: the embedding space of `embedding` is the one registered, of the form `form`, and the database
    has that form's objects and none of the other's (StoredVector.scala). `piece`: the vector index over the search
    rows of the space's dimensions, and no table of the space's own. `text`: the space's two tables, each with its
    index (valid, and on that table), and the reference table's trigger; and no vector index over the search rows,
    which a start neither asks for nor builds for such a space (PostgresLifecycle)."""
    space = embedding_space(embedding)[0]
    names = text_relations(space)

    def index(name, table):
        return f"EXISTS(SELECT 1 FROM pg_index i WHERE i.indexrelid=to_regclass('{name}') AND i.indrelid=to_regclass('{table}') AND i.indisvalid)"
    rows = sql(f"SELECT id, vector_form, to_regclass('ch_search_hnsw_d{embedding['dimensions']}') IS NOT NULL, to_regclass('{names['vectors']}') IS NOT NULL, "
               f"{index(names['index'], names['vectors'])}, to_regclass('{names['references']}') IS NOT NULL, {index(names['referencesIndex'], names['references'])}, "
               f"EXISTS(SELECT 1 FROM pg_trigger t WHERE t.tgrelid=to_regclass('{names['references']}') AND t.tgname='{names['trigger']}' AND NOT t.tgisinternal) "
               "FROM ch_embedding_spaces")
    objects = {'piece': ('with the vector index over the search rows and none of the objects of a space of the form text', ['t', 'f', 'f', 'f', 'f', 'f']),
               'text': ('with its two tables, their indexes and its trigger, and no vector index over the search rows', ['f', 't', 't', 't', 't', 't'])}[form]
    check(f'{label}: the run\'s embedding space is the one registered and of the form {form}, {objects[0]}', rows == [[space, form] + objects[1]], rows)


class Harness:
    """One run's server side at the default bounds (spec §9): the default heap and indexing budget, the deployment limits."""
    def __init__(self, root, run):
        self.root, self.run, self.heap = root, run, PRODUCTION_HEAP
        self.budget = PRODUCTION_BUDGET if SCALE == 1 else smoke_budget()
        self.max_file_bytes = max_file_bytes = DEPLOYMENT_FILE_BYTES
        self.config = root / 'server.json'
        # RESUME: the kept run's tokens, token ids and port (the collector's state names its endpoint), a new database.
        kept = json.loads(self.config.read_text()) if RESUME else None
        (root / 'home').mkdir(exist_ok=RESUME)
        self.password = root / 'password'
        self.password.write_text('synthetic-upload-bounds\n')
        (root / 'password-hash').write_text(subprocess.run([str(SERVER), 'password-hash'], input='synthetic-upload-bounds\n', text=True,
                                                           capture_output=True, check=True, timeout=60).stdout)
        (root / 'empty-credential').write_text('')
        self.token_file = root / 'collector-token'
        self.read_token_file = root / 'mcp-token'
        if not RESUME:
            self.token_file.write_text(secrets.token_urlsafe(32) + '\n')
            self.read_token_file.write_text(secrets.token_urlsafe(32) + '\n')
        self.stub = Stub(root)
        port = kept['listenPort'] if kept else free_port()
        self.origin = f'http://127.0.0.1:{port}'
        config = json.loads(Path('chronicle/config.example.json').read_text())
        config.update(listenPort=port, allowedOrigin=self.origin, secureCookies=False, allowInsecureHttp=False,
                      jdbcUrl=DATABASE['jdbcUrl'], databaseUser=DATABASE['user'], databasePasswordFile=DATABASE['passwordFile'], databaseLimits=DATABASE['limits'],
                      users=[dict(id='alice', login='alice', passwordHashFile=str(root / 'password-hash'), enabled=True)],
                      staticTokens=kept['staticTokens'] if kept else [
                          dict(id=str(uuid.uuid4()), userId='alice', name='upload-bounds-collector', scopes=['Ingest'], tokenFile=str(self.token_file)),
                          dict(id=str(uuid.uuid4()), userId='alice', name='upload-bounds-mcp', scopes=['Read'], tokenFile=str(self.read_token_file))],
                      maxBodyBytes=BODY_BYTES, maxFiles=16, maxFileBytes=max_file_bytes, maxMessages=DEPLOYMENT_MESSAGES, maxRecordBytes=RECORD_BYTES)
        for key in ('maxIndexingBudgetBytes', 'maxSmallJobBudgetBytes', 'maxRawReadBytes'):
            config.pop(key, None)
        if SCALE != 1:
            config.update(maxRawReadBytes=int(BODY_BYTES * SCALE), maxIndexingBudgetBytes=self.budget)
        config['annotation'].update(endpoint=self.stub.origin + '/v1/chat/completions', credentialFile=str(root / 'empty-credential'), model='stub-annotation',
                                    revision='upload-bounds', requestPolicy=dict(identity='strict-json-schema:responseTokens2048', responseTokens=2048, body={}), timeoutSeconds=900, maxResponseBytes=1048576)
        config['embedding'].update(endpoint=self.stub.origin + '/v1/embeddings', credentialFile=str(root / 'empty-credential'), model='stub-embedding',
                                   revision='upload-bounds', dimensions=DIMENSIONS, sendDimensions=False, timeoutSeconds=60, maxResponseBytes=4 * MiB)
        self.config.write_text(json.dumps(config))
        self.server = None
        self.form = None  # the stored form of the run's embedding space, once the leg has stated it (prepare)
        self.codec = UebaFixture()
        self.collector = Collector(root, self.origin, self.token_file, max_file_bytes, DEPLOYMENT_MESSAGES, self.codec)
        note(f'run {run} (stage {STAGE}): server heap {self.heap} B, indexing budget {self.budget}{" (default)" if SCALE == 1 else " (development scale)"}, '
             f'maxFileBytes {max_file_bytes} (server and collector), maxMessages {DEPLOYMENT_MESSAGES}, maxRecordBytes {RECORD_BYTES}, '
             f'maxBodyBytes {BODY_BYTES}, collector heap {COLLECTOR_HEAP_MB} MB, collector {"through the logging proxy" if PROXY else "direct"}')

    def start(self, label, binary=SERVER, mode='serve', config=None):
        self.server = Server(self.root, label, binary, config or self.config, self.heap, mode)
        self.cli = None
        return self.server

    def stop(self):
        summary = self.server.stop()
        self.server = None
        label = summary['label']
        check(f'{label} server: no out-of-memory and still running when stopped', summary['outOfMemory'] == 0 and summary['aliveAtStop'], summary)
        probe = summary['probe']
        check(f'{label} server: from readiness to stop ({probe["intervalSeconds"]} s) every /api/versions probe answered 200 in under {PROBE_TIMEOUT_S:.0f} s '
              f'({probe["probes"]} probes, max {probe["maxMs"]} ms) and none was missing for more than {probe["allowedGapMs"]} ms (longest {probe["maxGapMs"]} ms)',
              probe_ok(probe), probe)
        return summary

    def reader(self):
        if self.cli is None:
            self.cli = Cli(self.root, self.origin, self.password)
        return self.cli

    def api(self, method, path, body=None):
        token = self.token_file.read_text().strip()
        headers = {'Authorization': f'Bearer {token}', 'Accept': MEDIA_TYPE}
        if body is not None:
            headers['Content-Type'] = MEDIA_TYPE
        request = urllib.request.Request(self.origin + path, method=method, headers=headers,
                                         data=None if body is None else self.codec.encode('chronicle', 'UploadOpen', body))
        try:
            with urllib.request.urlopen(request, timeout=60) as response:
                return response.status, reply(self.codec, response, 'UploadState')
        except urllib.error.HTTPError as error:
            with error:
                return error.code, reply(self.codec, error, 'Failure')

    # --- the stored form of the embedding space's vectors

    def embedding(self):
        """The block `embedding` of the configuration of the run's server."""
        return json.loads(self.config.read_text())['embedding']

    def space(self):
        """The embedding space of the run's server as the server derives it from its `embedding` block
        (ponygirls.retrieval.EmbeddingSpace): its id, the SHA-256 of its descriptor, and the descriptor."""
        return embedding_space(self.embedding())

    def prepare(self, form):
        """States the stored form of the run's embedding space (FORMS; StoredVector.scala), before the run's first start
        on its new database.
        `piece` (a vector in the rows of each chunk and of each search row, the vector index over the search rows) is
        planted. The space's row is written as the release before the stored forms registered a space: into that
        release's registry (migration 007's table, which has no column of forms), by its statement, which names no form
        (IndexProfiles.register at 1936d9ca7). The start then finds the space registered, and migration 044 gives the
        row the form `piece`: the form of every deployed archive until its first model change. For the legs whose own
        SQL reads and counts the vectors of rows, B and, in this form, H; and for legs A and E (plant_piece), whose
        assertions were validated in this form: they started the server of a release before the stored forms until
        those halves were retired, start none now, and keep the form.
        `text` (no vector in a row and no index over the search rows: the space's own tables, its own index and the
        queue) needs nothing: without a row the run's first start registers the space in that form and makes its
        objects (IndexProfiles.register, StoredVector.Text.establish). For leg H in this form."""
        assert form in FORMS, form
        self.form = form
        if form == 'piece':
            plant_piece(self.embedding())

    def registered(self, label, form):
        """After a start: the run's embedding space is the one registered, of the form `form`, with that form's objects
        and none of the other's (registered)."""
        registered(label, self.embedding(), form)

    # --- state

    def source(self, fixture):
        rows = sql("SELECT s.id, s.revision FROM ch_sources s JOIN ch_revision_info i ON i.session_id=s.id AND i.revision=s.revision "
                   "WHERE s.owner='alice' AND i.source->>'producerSessionId'=:'arg0'", fixture.session_id)
        assert len(rows) == 1, rows
        return rows[0][0], int(rows[0][1])

    def head(self, session):
        row = one("SELECT r.revision, r.epoch, r.message_count, r.raw_bytes, r.record_count, r.message_bytes, r.fragment_count, r.envelope->>'digest' "
                  "FROM ch_sources s JOIN ch_revisions r ON r.session_id=s.id AND r.revision=s.revision WHERE s.id=:'arg0'", session)
        return dict(revision=int(row[0]), epoch=row[1], messages=int(row[2]), rawBytes=int(row[3]), records=int(row[4]), messageBytes=int(row[5]),
                    fragments=int(row[6]), digest=row[7])

    def upload(self, session, revision):
        row = one("SELECT u.id, u.append, u.parts, u.base_count, u.base_raw_bytes, u.raw_bytes, u.messages, "
                  "(SELECT count(*) FROM ch_upload_parts p WHERE p.upload=u.id AND p.raw_end - coalesce((SELECT q.raw_end FROM ch_upload_parts q WHERE q.upload=u.id AND q.ordinal=p.ordinal-1), 0) > :'arg2') "
                  "FROM ch_uploads u WHERE u.phase='Committed' AND (u.receipt->>'sessionId')::uuid=:'arg0' AND (u.receipt->>'revision')::int=:'arg1'",
                  session, revision, PART_BYTES)
        return dict(id=row[0], append=row[1] == 't', parts=int(row[2]), baseCount=int(row[3]), baseRawBytes=int(row[4]), rawBytes=int(row[5]),
                    messages=int(row[6]), largeParts=int(row[7]))

    def jobs(self, session):
        return [dict(revision=int(r[0]), state=r[1], error=r[2] or None, attempts=int(r[3]), completedWindows=int(r[4]), totalWindows=None if r[5] == '' else int(r[5]))
                for r in sql("SELECT revision, state, coalesce(error,''), attempts, completed_windows, coalesce(total_windows::text,'') FROM ch_jobs "
                             "WHERE session_id=:'arg0' ORDER BY revision", session)]

    def published(self, session):
        row = sql("SELECT g.revision FROM ch_sources s JOIN ch_generations g ON g.id=s.published WHERE s.id=:'arg0'", session)
        return int(row[0][0]) if row else None

    def wait(self, label, condition, timeout=JOB_WAIT_S, period=1.0):
        deadline = time.monotonic() + timeout
        while True:
            value = condition()
            if value:
                return value
            assert self.server is None or self.server.alive(), f'{label}: the server exited: {self.server.log_path.read_text(errors="replace")[-3000:]}'
            assert time.monotonic() < deadline, f'{label}: not reached within {timeout} s'
            time.sleep(period)

    # --- assertions shared by the runs

    def stored(self, label, fixture, revision, append, previous=None):
        session, head_revision = self.source(fixture)
        head = self.head(session)
        upload = self.upload(session, head['revision'])
        check(f'{label}: the upload committed revision {revision} whole: {fixture.messages:,} messages, {fixture.bytes:,} raw bytes exactly, the file\'s digest',
              head_revision == revision and head['messages'] == fixture.messages and head['rawBytes'] == fixture.bytes and head['records'] == fixture.messages + 1
              and head['digest'] == fixture.sha256(), (head, fixture.summary()))
        epoch_rows = int(one("SELECT count(*) FROM ch_epoch_messages WHERE epoch=:'arg0'", head['epoch']))
        if append:
            check(f'{label}: an append of {fixture.messages - previous["messages"]:,} messages after the head, in the head\'s epoch, '
                  f'{upload["parts"]} parts, {epoch_rows:,} epoch message rows',
                  upload['append'] and upload['baseCount'] == previous['messages'] and upload['baseRawBytes'] == previous['rawBytes']
                  and head['epoch'] == previous['epoch'] and upload['rawBytes'] == fixture.bytes - previous['rawBytes'] and epoch_rows == fixture.messages, (upload, head, previous))
        else:
            check(f'{label}: a replacement (no base) into a new epoch, {upload["parts"]} parts, {epoch_rows:,} epoch message rows',
                  not upload['append'] and upload['baseCount'] == 0 and upload['rawBytes'] == fixture.bytes and epoch_rows == fixture.messages
                  and (previous is None or head['epoch'] != previous['epoch']), (upload, head))
        head['estimate'] = estimate(head['messages'], head['messageBytes'], head['fragments'])
        head['upload'] = upload
        note(f'{label}: head {json.dumps(head)}')
        return session, head

    def uploaded(self, label, counters, uploaded, replacements):
        check(f'{label}: --once uploads {uploaded} revision(s) ({replacements} replacement(s)), no failure, nothing left queued',
              counters['uploaded'] == uploaded and counters['replacements'] == replacements
              and all(counters[k] == 0 for k in ('uploadFailures', 'quarantined', 'pending', 'stopped', 'conflicts', 'deferred')), counters)

    def incremental(self, label, fixture, delta):
        """L2 (spec §2.2 item 6): the collector parsed the append incrementally, exactly the appended bytes. None (and a
        `not run`) when the collector reports no lastPass at all."""
        last = self.collector.last_pass(fixture)
        if last is None:
            skip(f'{label}: lastPass.kind = incremental with parsedBytes = the {delta:,} appended bytes', 'the collector reports no lastPass (unit C1 not in this binary)')
            return None
        check(f'{label}: the collector\'s lastPass is incremental and parsed exactly the {delta:,} appended bytes ({json.dumps(last)})',
              last.get('kind') == 'incremental' and int(last.get('parsedBytes', -1)) == delta, last)
        return last

    def indexing(self, label, fixture, session, revision, watch=None):
        """The head job at the default bounds: on the prefix it ends `index-budget-exceeded` (the whole session was held);
        with streamed indexing (stage l5) it completes and publishes at the head (`streamed`, with the watch started
        before the server with workers)."""
        if STAGE == 'prefix':
            outside_stage.append(f'{label}: the head job completes at the default bounds and publishes; semantic and hybrid search find the session (stage l5)')
            return self.budget_verdict(label, session, revision)
        return self.streamed(label, fixture, session, revision, watch)

    def streamed(self, label, fixture, session, revision, watch):
        """L5 (spec §5, §9): the head job, at the default heap and budget, completes and publishes at the head. Its samples
        (IndexWatch, from before any claim) are split into the wait for a claim, the count pass, W, P1, P2, P3 and the
        switch; the split must resolve every boundary (else `not measured`) and agree with the server's logged publication
        time within two sampling periods. Then semantic and hybrid search, CLI and MCP, find the session by a query equal to
        one of its chunks' text, and STEADY_SEARCHES more of each answer."""
        ended = watch.finish(label)
        assert self.form in FORMS, 'the leg states the stored form of its embedding space before it indexes (prepare)'
        job, samples, probes, started, sample = watch.job, watch.samples, watch.probes, watch.started, watch.samples[-1]
        (self.root / f'index-{label.split()[0]}.jsonl').write_text(''.join(json.dumps(x) + '\n' for x in samples))
        split = phase_split(samples)
        heap = self.server.gc_peaks(started, ended)
        unavailable = [p for p in probes if p['outcome'] == 'unavailable']
        log = re.sub(r'\x1b\[[0-9;]*m', '', self.server.log_path.read_text(errors='replace'))
        # logstage lines: `I <time> (…) … publication switched jobId=claim=<id> fence=claim.1=<n> totalWindows=total=<n> seconds=seconds=<n>`
        logged = {event: re.findall(r'^I (\S+) .*publication ' + event + r' jobId=(?:\w+=)?' + job + r' .*?totalWindows=(?:\w+=)?(\d+)(?: seconds=(?:\w+=)?(\d+))?', log, re.M)
                  for event in ('started', 'switched')}
        switched = [(windows, seconds) for _, windows, seconds in logged['switched']]
        deferred = re.findall(r'^I (\S+) .*large job deferred jobId=(?:\w+=)?' + job + r' ', log, re.M)
        split.update(publicationLoggedAt={event: [at for at, _, _ in lines] for event, lines in logged.items()}, largeJobDeferralsLoggedAt=deferred)
        note(f'{label}: indexing {json.dumps(dict(split=split, heap=heap, switched=switched, probes=len(probes), unavailable=len(unavailable)))}')
        check(f'{label}: the head job of revision {revision} completes at the default heap and budget ({split["windows"]:,} windows, {sample["attempts"]} attempt(s), '
              f'{len(deferred)} large-job deferral(s))', sample['state'] == 'Complete', sample)
        job_row = self.indexed(label, session, revision)
        check(f'{label}: the server logged the switch of that job ({switched})', len(switched) == 1, switched)
        if split['unresolved']:
            skip(f'{label}: the phase split (claim, count, W, P1, P2, P3, switch) and {P3_RATE[self.form]}',
                 f'not measured: no sample shows the boundaries {split["unresolved"]} at {INDEX_SAMPLE_S} s sampling')
        else:
            logged_seconds = int(switched[0][1])
            check(f'{label}: phase split from the claim: {split["totalSeconds"] / 3600:.2f} h (count {split["countSeconds"]} s, W {split["wSeconds"]} s, '
                  f'P1 {split["p1Seconds"]} s, P2 {split["p2Seconds"]} s, P3 {split["p3Seconds"]} s, {split["searchRows"]:,} search rows at {split["hnswRowsPerSecond"]} rows/s); '
                  f'its publication {split["publicationSeconds"]} s agrees with the logged {logged_seconds} s within {PUBLICATION_TOLERANCE_S} s',
                  abs(split['publicationSeconds'] - logged_seconds) <= PUBLICATION_TOLERANCE_S and split['hnswRowsPerSecond'] > 0, split)
        check(f'{label}: no out-of-memory; the peak live heap during indexing was {heap["peakLiveHeapMB"]} MB after a full collection, '
              f'{heap["peakHeapBeforeCollectionMB"]} MB before one ({heap["collections"]} collections)', 'OutOfMemoryError' not in log and 'Java heap space' not in log, heap)
        check(f'{label}: semantic searches while it published: {len(probes)}, {len(unavailable)} unavailable'
              + (f' (from {unavailable[0]["t"]} s to {unavailable[-1]["t"]} s, phase {sorted({p["phase"] for p in unavailable})})' if unavailable else ''),
              not unavailable, unavailable[:5], defer=True)
        searches = self.searches(label, session)
        return dict(job=job_row, split=split, heap=heap, switchedSeconds=int(switched[0][1]) if switched else None, probes=probes, searches=searches)

    def publications(self, session):
        """Per revision of the session, the kinds of the server's `publication started … publication=root|incremental …`
        lines of its job (one per attempt that reached phase P)."""
        log = re.sub(r'\x1b\[[0-9;]*m', '', self.server.log_path.read_text(errors='replace'))
        return {int(revision): re.findall(r'publication started jobId=(?:\w+=)?' + job + r' .*?publication=(?:\w+=)?(root|incremental)', log)
                for job, revision in sql("SELECT id, revision FROM ch_jobs WHERE session_id=:'arg0'", session)}

    def generation_rows(self, session, parent):
        """The rows the session's published generation wrote, against its parent (the generation published before;
        None for a root) — E1X's per-revision measures: lineage version, pieces and windows, chunks / search rows / links
        it wrote (chunks before the parent's cut = the open passage's rewritten pieces), segment rows its switch closed and
        inserted, the parent's cut (first ordinal of window K, the open passage and its pieces before the cut)."""
        generation = one("SELECT published FROM ch_sources WHERE id=:'arg0'", session)
        row = sql("SELECT g.lineage=g.id, coalesce(g.lineage_version,-1), l.pieces, coalesce(l.last_window,-1), "
                  "(SELECT count(*) FROM ch_chunks WHERE generation=g.id), (SELECT count(*) FROM ch_problem_pieces WHERE generation=g.id), "
                  "(SELECT count(*) FROM ch_search_chunks WHERE generation=g.id), "
                  "(SELECT count(*) FROM ch_lineage_segments WHERE lineage=g.lineage AND until=g.lineage_version), "
                  "(SELECT count(*) FROM ch_lineage_segments WHERE lineage=g.lineage AND since=g.lineage_version), g.passage_count "
                  "FROM ch_generations g JOIN ch_generation_lineage l ON l.generation=g.id WHERE g.id=:'arg0'", generation)[0]
        lineage_root, version, pieces, last_window, chunks, links, search_rows, closed, inserted, passages = row
        cut = dict(firstOrdinal=0, lastWindow=-1, pieces=0, openPassage=-1, openPassagePieces=0)
        if parent:
            values = sql("SELECT coalesce((l.cut->'state'->>'nextPieceOrdinal')::bigint,0), coalesce(l.last_window,-1), l.pieces, "
                         "coalesce((l.cut->'state'->'open'->'passage'->>'ordinal')::int,-1), coalesce((l.cut->'state'->'open'->'passage'->>'pieceCount')::bigint,0) "
                         "FROM ch_generation_lineage l WHERE l.generation=:'arg0'", parent)[0]
            cut = dict(zip(['firstOrdinal', 'lastWindow', 'pieces', 'openPassage', 'openPassagePieces'], (int(v) for v in values)))
        rewritten = int(one("SELECT count(*) FROM ch_chunks WHERE generation=:'arg0' AND ordinal<:'arg1'", generation, cut['firstOrdinal'])) if parent else 0
        return dict(generation=generation, root=lineage_root == 't', version=int(version), pieces=int(pieces), windows=int(last_window) + 1, passages=int(passages),
                    addedPieces=int(pieces) - cut['pieces'], addedWindows=int(last_window) - cut['lastWindow'], parentCut=cut,
                    written=dict(chunks=int(chunks), searchRows=int(search_rows), links=int(links), rewrittenBeforeCut=rewritten,
                                 tail=int(pieces) - cut['firstOrdinal'] if parent else int(pieces)),
                    segments=dict(closed=int(closed), inserted=int(inserted)))

    def search_rows(self, session):
        return int(one("SELECT count(*) FROM ch_search_chunks WHERE session_id=:'arg0'", session))

    def retired(self, session):
        """No superseded search rows or replaced generations of the session left to retire."""
        return int(one("SELECT (SELECT count(*) FROM ch_search_retirements WHERE session_id=:'arg0') + (SELECT count(*) FROM ch_generation_retirements r "
                       "JOIN ch_generations g ON g.id=r.generation WHERE g.session_id=:'arg0')", session)) == 0

    def reader_answers(self, session, queries):
        """What readers see of the session's published head, as they get it, ids and all: lexical, semantic and hybrid
        search for each query, chunk pages at the start, middle and end, the session's metadata, passage pages at the start
        and end of the published view. A comparison of heads numbers the ids of the answers that it compares, over those
        answers alone (normalized; H7 (4))."""
        answers = {}
        for query in queries:
            for mode in ('lexical', 'semantic', 'hybrid'):
                answers[f'search {mode} {query[:40]!r}'] = self.reader().result('search', query, '--mode', mode, '--limit', '20')[0]
        info = self.reader().result('session', session)[0]
        answers['session'] = info
        total = int(one("SELECT l.pieces FROM ch_sources s JOIN ch_generations g ON g.id=s.published JOIN ch_generation_lineage l ON l.generation=g.id WHERE s.id=:'arg0'", session))
        for offset in sorted({0, total // 2, max(0, total - PAGE)}):
            answers[f'chunks @{offset}'] = self.reader().result('chunks', session, '--offset', str(offset), '--limit', str(PAGE))[0]
        generation, revision = one("SELECT g.id, g.revision FROM ch_sources s JOIN ch_generations g ON g.id=s.published WHERE s.id=:'arg0'", session)
        passages = int(one("SELECT passage_count FROM ch_generations WHERE id=:'arg0'", generation))
        for offset in sorted({0, max(0, passages - PAGE)}):
            answers[f'passages @{offset}'] = self.reader().result('passages', session, '--revision', str(revision), '--generation', generation, '--offset', str(offset),
                                                                  '--limit', str(PAGE))[0]
        return answers

    def search_outcome(self, mode, query):
        """One CLI search: ok (with the result), unavailable, or another failure; its latency."""
        code, out, err, _, elapsed = self.reader().run(['search', query, '--mode', mode, '--limit', '10', '--auth', 'session'])
        outcome = 'ok' if code == 0 else 'unavailable' if 'unavailable' in err or 'candidates incomplete' in err else 'failed'
        return dict(outcome=outcome, seconds=round(elapsed, 2), **({'result': json.loads(out)} if code == 0 else {'error': err.strip()[-300:]}))

    def mcp_search(self, mode, query):
        request = urllib.request.Request(self.origin + '/mcp', method='POST', data=json.dumps(dict(
            jsonrpc='2.0', id=1, method='tools/call', params=dict(name='search_sessions', arguments=dict(query=query, mode=mode, limit=10)))).encode(),
            headers={'Authorization': f'Bearer {self.read_token_file.read_text().strip()}', 'Content-Type': 'application/json',
                     'Accept': 'application/json, text/event-stream'})
        started = time.monotonic()
        with urllib.request.urlopen(request, timeout=120) as response:
            answer = json.loads(response.read())
        elapsed = time.monotonic() - started
        result = answer.get('result') or {}
        text = ''.join(block.get('text', '') for block in result.get('content', []))
        outcome = 'ok' if result and not result.get('isError') else 'unavailable' if 'unavailable' in text or 'candidates incomplete' in text else 'failed'
        return dict(outcome=outcome, seconds=round(elapsed, 2), text=text)

    def searches(self, label, session, generation=None):
        """Semantic and hybrid search through the CLI and MCP with a query equal to the text of a chunk in the middle of the
        chunks the session's published generation (or `generation`) wrote (an incremental version: its own, the tail; the
        stub gives the query that chunk's vector): the session is the first result; then STEADY_SEARCHES more of each, none
        `unavailable`."""
        generation = generation or one("SELECT published FROM ch_sources WHERE id=:'arg0'", session)
        middle = int(one("SELECT (min(ordinal) + max(ordinal)) / 2 FROM ch_chunks WHERE generation=:'arg0'", generation))
        query = one("SELECT value->>'text' FROM ch_chunks WHERE generation=:'arg0' AND ordinal >= :'arg1' AND char_length(value->>'text') BETWEEN 64 AND :'arg2' "
                    "AND value->>'text' = btrim(value->>'text') AND position(chr(10) IN value->>'text') = 0 ORDER BY ordinal LIMIT 1", generation, middle, SEARCH_QUERY_CHARS)
        results, outcomes = {}, []
        sessions = [row[0] for row in sql("SELECT id FROM ch_sources")]
        for client, run in (('CLI', lambda mode: self.search_outcome(mode, query)), ('MCP', lambda mode: self.mcp_search(mode, query))):
            for mode in ('semantic', 'hybrid'):
                found = run(mode)
                text = json.dumps(found.get('result')) if client == 'CLI' else found.get('text', '')
                order = sorted({s for s in sessions if s in text}, key=text.index)
                check(f'{label}: {client} {mode} search by the text of chunk ≥ {middle:,} answers ({found["seconds"]} s) with the session first ({len(order)} sessions)',
                      found['outcome'] == 'ok' and order[:1] == [session], dict(outcome=found['outcome'], order=order, detail=(found.get('error') or text)[:500]))
                results[f'{client} {mode}'] = dict(seconds=found['seconds'], sessions=len(order))
                for _ in range(STEADY_SEARCHES):
                    again = run(mode)
                    outcomes.append(dict(client=client, mode=mode, outcome=again['outcome'], seconds=again['seconds']))
        check(f'{label}: steady state: {len(outcomes)} more semantic and hybrid searches (CLI, MCP) all answer, none unavailable '
              f'(max {max(o["seconds"] for o in outcomes)} s)', all(o['outcome'] == 'ok' for o in outcomes), [o for o in outcomes if o['outcome'] != 'ok'])
        return dict(queryChars=len(query), first=results, steady=outcomes)

    def budget_verdict(self, label, session, revision):
        job = self.wait(f'{label} job verdict', lambda: next((j for j in self.jobs(session) if j['revision'] == revision and j['state'] in ('Failed', 'Complete')), None))
        check(f'{label}: the job of revision {revision} ends Failed index-budget-exceeded before decoding, no attempt consumed',
              job['state'] == 'Failed' and job['error'] == 'index-budget-exceeded' and job['attempts'] == 0, job)
        return job

    def indexed(self, label, session, revision):
        self.wait(f'{label} publication', lambda: self.published(session) == revision)
        job = next(j for j in self.jobs(session) if j['revision'] == revision)
        check(f'{label}: the job of revision {revision} completes and its generation is published at the head ({job["completedWindows"]} windows)',
              job['state'] == 'Complete' and self.published(session) == revision == self.source_revision(session), job)
        return job

    def source_revision(self, session):
        return int(one("SELECT revision FROM ch_sources WHERE id=:'arg0'", session))

    def rpc(self, operation):
        """One operation on its own socket: an idle socket misses the server's 20 s heartbeat and is closed (1013)."""
        socket = Rpc(self.origin, self.password.read_text().strip(), self.codec)
        try:
            return socket.call(operation)
        finally:
            socket.close()

    def page(self, label, fixture, revision, page, elapsed, offset, client):
        n = fixture.messages
        got = page['messages']
        expected = [fixture.message(i) for i in range(offset, min(n, offset + PAGE))]
        # The server still pages by the stored PostgreSQL values, not the WebSocket representation.
        sizes = [len(json.dumps(m, separators=(',', ':')).encode()) for m in expected]
        within = len(expected) if sum(sizes) <= MAX_PAGE_BYTES else next(i for i in range(len(sizes)) if sum(sizes[:i + 1]) > MAX_PAGE_BYTES)
        check(f'{label}: messages page at offset {offset:,} through {client} ({len(got)} messages, {sum(sizes[:len(got)]):,} B, {elapsed:.2f} s) equals the synthetic messages',
              got and got == expected[:len(got)] and len(got) >= min(within, len(expected)) and page['total'] == n and page['offset'] == offset
              and page['view']['revision'] == revision, dict(total=page['total'], offset=page['offset'], count=len(got), first=got[0]['id'] if got else None))

    def reads(self, label, fixture, session, revision, large_pages=(), targets=True):
        """Pages, locate, context, Find and Archive search answer from stored rows; GetRaw refuses with the exact size.
        Pages holding a large record are read through the CLI (L4: its bounds follow the server's page bound) and over
        the browser protocol, both exactly. `targets`: the L3 search time is asserted (not for the rollback binary)."""
        cli = self.reader()
        n = fixture.messages
        timings, observations = {}, {}
        regular = [offset for offset in (0, n // 2, n - PAGE) if not any(offset <= i < offset + PAGE for i in fixture.large)]
        for offset in regular:
            page, elapsed = cli.result('messages', session, '--revision', str(revision), '--offset', str(offset), '--limit', str(PAGE))
            self.page(label, fixture, revision, page, elapsed, offset, 'the CLI')
            timings[f'messages@{offset}'] = round(elapsed, 2)
        for offset in sorted({*large_pages, *(offset for offset in (0, n // 2, n - PAGE) if offset not in regular)}):
            started = time.monotonic()
            result = self.rpc({'GetMessages': dict(sessionId=session, offset=offset, limit=PAGE, view=dict(revision=revision, generationId=None))})
            elapsed = time.monotonic() - started
            check(f'{label}: the page at offset {offset:,} answers', 'Messages' in result, str(result)[:2000])
            self.page(label, fixture, revision, result['Messages']['result'], elapsed, offset, 'the browser protocol')
            timings[f'messages@{offset} (browser protocol)'] = round(elapsed, 2)
            page, elapsed = cli.result('messages', session, '--revision', str(revision), '--offset', str(offset), '--limit', str(PAGE))
            self.page(label, fixture, revision, page, elapsed, offset, 'the CLI (large record)')
            timings[f'messages@{offset} (CLI)'] = round(elapsed, 2)
            observations[f'CLI messages@{offset} peak RSS'] = clis[-1]['peakRssBytes']
        last = fixture.message(n - 1)
        located, elapsed = cli.result('locate', session, last['id'], '--revision', str(revision))
        check(f'{label}: LocateMessage of the last message answers position {n - 1:,} of {n:,} ({elapsed:.2f} s)',
              located['position'] == n - 1 and located['total'] == n, located)
        timings['locate'] = round(elapsed, 2)
        middle = fixture.message(n // 2)
        context, elapsed = cli.result('context', session, '--revision', str(revision), '--message', middle['id'], '--start', '0', '--end', '12')
        check(f'{label}: MessageContext around a middle message answers its text ({elapsed:.2f} s)',
              context['anchor'] == dict(messageId=middle['id'], messagePosition=n // 2, start=0, end=12)
              and any(middle['text'][:12] in excerpt['text'] for excerpt in context['excerpts']), context)
        timings['context'] = round(elapsed, 2)
        for name, literal, expected in (('common', COMMON, fixture.needles[COMMON]), ('rare', RARE, fixture.needles[RARE]),
                                        ('rare in the appended part', RARE_APPENDED, fixture.needles[RARE_APPENDED]), ('no-hit', NO_HIT, [])):
            found, elapsed = cli.result('find', session, literal, '--revision', str(revision))
            hits = [hit['position'] for hit in found['hits']]
            ids = [hit['messageId'] for hit in found['hits']]
            check(f'{label}: Find {name} {literal!r} answers {len(hits)} hit(s) in {elapsed:.2f} s, the first in position order',
                  hits == expected[:len(hits)] and ids == [fixture.message(i)['id'] for i in hits] and (len(hits) > 0) == (len(expected) > 0)
                  and (found['nextCursor'] is not None or len(hits) == len(expected)), dict(hits=hits[:10], expected=expected[:10], cursor=found['nextCursor']))
            timings[f'find {name}'] = round(elapsed, 2)
        for name, literal in (('rare', RARE), ('rare in the appended part', RARE_APPENDED)):
            if fixture.needles[literal]:
                samples, answers = [], []
                for _ in range(ARCHIVE_SAMPLES):
                    result, elapsed = cli.result('archive', f'"{literal}" mode:lexical', '--limit', '10')
                    answers.append([row['head']['id'] for row in result['page']['rows']])
                    samples.append(round(elapsed, 2))
                elapsed = sorted(samples)[len(samples) // 2]
                check(f'{label}: Archive lexical search for the {name} literal returns the session each time (CLI {samples} s, median {elapsed:.2f} s)',
                      all(session in sessions for sessions in answers), answers)
                if targets:
                    check(f'{label}: that search took {elapsed:.2f} s (median), within the L3 target of {ARCHIVE_RARE_SECONDS} s', elapsed <= ARCHIVE_RARE_SECONDS,
                          dict(seconds=samples), defer=True)
                timings[f'archive {name}'] = elapsed
                observations[f'archive {name} samples'] = samples
        failure, elapsed = self.reader().call('raw', session, '--revision', str(revision), '--auth', 'session', expect=1)
        check(f'{label}: the CLI\'s raw answers too-large ({elapsed:.2f} s)', 'too-large' in failure, failure)
        started = time.monotonic()
        result = self.rpc({'GetRaw': dict(sessionId=session, revision=revision)})
        elapsed = time.monotonic() - started
        check(f'{label}: GetRaw answers too-large naming the exact size {fixture.bytes:,} ({elapsed:.2f} s)',
              json.dumps(result).count('too-large') == 1 and f'raw revision of {fixture.bytes} bytes' in json.dumps(result), result)
        note(f'{label}: read timings {json.dumps(timings)}')
        return dict(timings=timings, observations=observations)

    def downloads(self, label, fixture, session, revision):
        """L1 (spec §1): the revision's raw file downloaded byte-exact (SHA-256 and size of the fixture) over /api/raw by a
        streaming cookie client (with a ranged read of its last bytes), by the CLI to a file and to stdout (`raw --output`;
        peak RSS), and by Chromium through the dashboard's download link (renderer JS heap). Each saved copy is removed
        once checked."""
        timeout = max(600, fixture.bytes / DOWNLOAD_MIN_RATE)
        cookie = login_cookie(self.origin, self.password.read_text().strip(), self.codec)
        outcome = {}

        def get(path, headers=()):
            request = urllib.request.Request(self.origin + path, headers={'Cookie': cookie, **dict(headers)})
            return urllib.request.urlopen(request, timeout=120)
        with get(f'/api/raw/{session}/{revision}', [('Accept', MEDIA_TYPE)]) as response:
            manifest = reply(self.codec, response, 'RawManifest')
        files = manifest['files']
        check(f'{label}: the raw manifest names one file of {fixture.bytes:,} bytes with the fixture\'s SHA-256',
              manifest['revision'] == revision and len(files) == 1 and int(files[0]['bytes']) == fixture.bytes and files[0]['sha256'] == fixture.sha256(), manifest)
        digest, received, started = hashlib.sha256(), 0, time.monotonic()
        with get(f'/api/raw/{session}/{revision}/0') as response:
            headers = dict(response.headers.items())
            for chunk in iter(lambda: response.read(4 * MiB), b''):
                digest.update(chunk)
                received += len(chunk)
        elapsed = time.monotonic() - started
        check(f'{label}: GET /api/raw/…/0 with the cookie streams {received:,} bytes with the fixture\'s SHA-256 ({elapsed:.1f} s, '
              f'{received / max(elapsed, 1e-9) / 10**6:.0f} MB/s), Content-Length and ETag as specified',
              received == fixture.bytes and digest.hexdigest() == fixture.sha256() and int(headers['Content-Length']) == fixture.bytes
              and headers['ETag'] == f'"sha256:{fixture.sha256()}"', dict(received=received, headers=headers))
        outcome['http'] = dict(seconds=round(elapsed, 1), bytes=received)
        tail = min(fixture.bytes, MiB)
        with get(f'/api/raw/{session}/{revision}/0', [('Range', f'bytes={fixture.bytes - tail}-')]) as response:
            status, ranged, content_range = response.status, response.read(), response.headers['Content-Range']
        with open(fixture.path, 'rb') as file:
            file.seek(fixture.bytes - tail)
            expected = file.read(tail)
        check(f'{label}: a ranged read of the last {tail:,} bytes (from offset {fixture.bytes - tail:,}) answers 206 with exactly those bytes',
              status == 206 and ranged == expected and content_range == f'bytes {fixture.bytes - tail}-{fixture.bytes - 1}/{fixture.bytes}', (status, content_range))
        cli = self.reader()
        if not cli.downloads():
            skip(f'{label}: CLI raw --output FILE and --output - (SHA-256, peak RSS ≤ {CLI_DOWNLOAD_RSS / 10**6:.0f} MB)',
                 'this CLI has no raw --output (unit R2 not in this binary)')
        else:
            target = self.root / f'raw-{label.split()[0]}.jsonl'
            code, out, err, rss, wall = cli.run(['raw', session, '--revision', str(revision), '--output', str(target), '--auth', 'session'], timeout=timeout)
            saved = hashlib.sha256()
            with open(target, 'rb') if code == 0 else open(os.devnull, 'rb') as file:
                for chunk in iter(lambda: file.read(16 * MiB), b''):
                    saved.update(chunk)
            size = target.stat().st_size if code == 0 else None
            check(f'{label}: chronicle raw --output FILE exits 0 and saves {size} bytes with the fixture\'s SHA-256, its result naming them ({wall:.1f} s, '
                  f'peak RSS {rss / 10**6:.0f} MB)', code == 0 and size == fixture.bytes and saved.hexdigest() == fixture.sha256()
                  and fixture.sha256() in out.decode() and str(fixture.bytes) in out.decode(), (code, err[-2000:], out[-2000:]))
            check(f'{label}: raw --output FILE peak RSS {rss / 10**6:.0f} MB ≤ {CLI_DOWNLOAD_RSS / 10**6:.0f} MB', rss <= CLI_DOWNLOAD_RSS, rss, defer=True)
            target.unlink(missing_ok=True)
            outcome['cliFile'] = dict(seconds=round(wall, 1), peakRssBytes=rss)
            streamed, counted = hashlib.sha256(), [0]

            def consume(chunk):
                streamed.update(chunk)
                counted[0] += len(chunk)
            code, _, err, rss, wall = cli.run(['raw', session, '--revision', str(revision), '--output', '-', '--auth', 'session'], sink=consume, timeout=timeout,
                                              json_output=False)
            check(f'{label}: chronicle raw --output - exits 0 and writes {counted[0]:,} bytes with the fixture\'s SHA-256 ({wall:.1f} s, peak RSS {rss / 10**6:.0f} MB)',
                  code == 0 and counted[0] == fixture.bytes and streamed.hexdigest() == fixture.sha256(), (code, err[-2000:]))
            check(f'{label}: raw --output - peak RSS {rss / 10**6:.0f} MB ≤ {CLI_DOWNLOAD_RSS / 10**6:.0f} MB', rss <= CLI_DOWNLOAD_RSS, rss, defer=True)
            outcome['cliStdout'] = dict(seconds=round(wall, 1), peakRssBytes=rss)
        if CHROMIUM is None or WEB_ROOT is None:
            skip(f'{label}: dashboard download link in Chromium (SHA-256, renderer JS heap ≤ {RENDERER_HEAP / 10**6:.0f} MB)',
                 'CHRONICLE_CHROMIUM and CHRONICLE_WEB_ROOT are required for it')
        else:
            with Chromium(self.root) as browser:
                path, name, heap, samples, elapsed, text = browser.download(self.origin, cookie, session, revision, timeout)
            saved = hashlib.sha256()
            with open(path, 'rb') as file:
                for chunk in iter(lambda: file.read(16 * MiB), b''):
                    saved.update(chunk)
            size = path.stat().st_size
            path.unlink()
            check(f'{label}: the dashboard\'s Info link ({text!r}) downloads {name} in Chromium, {size:,} bytes with the fixture\'s SHA-256 ({elapsed:.1f} s)',
                  size == fixture.bytes and saved.hexdigest() == fixture.sha256() and name == f'chronicle-{session}-r{revision}-f0.jsonl', (name, size))
            check(f'{label}: the page\'s JS heap stayed at most {heap / 10**6:.1f} MB ≤ {RENDERER_HEAP / 10**6:.0f} MB during the download ({samples} samples)',
                  heap <= RENDERER_HEAP, heap, defer=True)
            outcome['chromium'] = dict(seconds=round(elapsed, 1), peakJsHeapBytes=heap, heapSamples=samples)
        note(f'{label}: downloads {json.dumps(outcome)}')
        return outcome


# ---------------------------------------------------------------- runs

def phase_split(samples):
    """The job's phases from the database samples, each boundary at the first sample showing it (so up to INDEX_SAMPLE_S
    late): the wait for a claim, the count pass (claimed, windows not yet counted), W (windows), P1 (staged phase
    Passages), P2 (phase Pieces until search rows are inserted), P3 (search rows, until the switch); HNSW rows per second
    over P3 and per sample (the search rows that P3 inserts: in a space of the form `piece` each is an insertion into the
    index over the search rows; in one of the form `text` a search row holds no vector and the index's insertions are
    P2's, with the vector rows: P3_RATE). A boundary no sample shows (a claim before the first sample, a phase shorter
    than the sampling period — W included: it needs a sample with the windows counted and not all done —, a job that did
    not complete) is listed in `unresolved` and every duration that depends on it is None: nothing falls back to a
    zero-length phase."""
    def first(predicate, after=0):
        return next((i for i in range(after, len(samples)) if predicate(samples[i])), None)
    end = len(samples) - 1 if samples and samples[-1]['state'] == 'Complete' else None
    claimed = first(lambda x: x['state'] == 'Running')
    claimed = claimed if claimed is not None and claimed > 0 else None  # running at the first sample: claimed before it
    # W needs a sample inside it (windows counted, not all done); without one, counting and the windows ended between the
    # same two samples and neither boundary is known.
    counted = first(lambda x: 0 <= x['total'] and x['completed'] < x['total'])
    windows_done = None if counted is None else first(lambda x: x['completed'] >= x['total'], counted)
    p1 = first(lambda x: x['phase'] == 'Passages')
    p2 = first(lambda x: x['phase'] == 'Pieces')
    # P3 starts after the last sample of P2 without new search rows; it needs one sample inside it besides the end.
    p3 = None if p2 is None else next((i for i in range(p2, len(samples) - 1) if samples[i + 1]['searchRows'] > samples[i]['searchRows']), None)
    p3 = p3 if p3 is not None and end is not None and p3 < end - 1 else None
    boundaries = dict(claim=claimed, counted=counted, windows=windows_done, p1=p1, p2=p2, p3=p3, switch=end)
    unresolved = [name for name, index in boundaries.items() if index is None]

    def seconds(a, b):
        return None if a is None or b is None else round(samples[b]['t'] - samples[a]['t'], 1)
    rates = sorted(round((samples[i + 1]['searchRows'] - samples[i]['searchRows']) / max(samples[i + 1]['t'] - samples[i]['t'], 1e-9))
                   for i in range(p3, end)) if p3 is not None and end is not None else []
    rows = samples[end]['searchRows'] - samples[p3]['searchRows'] if p3 is not None and end is not None else None
    w, p3_seconds = seconds(counted, windows_done), seconds(p3, end)
    last = samples[-1]
    return dict(unresolved=unresolved, windows=last['total'], searchRows=rows, chunkRows=last['chunkRows'] - samples[0]['chunkRows'], samples=len(samples),
                sampleSeconds=INDEX_SAMPLE_S, waitedForClaimSeconds=seconds(0, claimed), countSeconds=seconds(claimed, counted), wSeconds=w,
                switchToP1Seconds=seconds(windows_done, p1), p1Seconds=seconds(p1, p2), p2Seconds=seconds(p2, p3), p3Seconds=p3_seconds,
                publicationSeconds=seconds(windows_done, end), totalSeconds=seconds(claimed, end),
                wWindowsPerSecond=round(last['total'] / w, 2) if w else None, hnswRowsPerSecond=round(rows / p3_seconds) if p3_seconds else None,
                hnswRowsPerSecondSamples=dict(min=rates[0], median=rates[len(rates) // 2], max=rates[-1]) if rates else None, walBytes=last['wal'])


def wal_per_raw_byte(phase_name, raw_bytes):
    """WAL bytes per raw byte of a phase (the replacement's), reported against L6 (spec §6.4: ≤ 7.5 B/B on the repo shape;
    this synthetic words shape: 20.0-20.4 B/B at the base), at max_wal_size 1 GB."""
    phase = next(p for p in phases if p['name'] == phase_name)
    value = round(phase['walBytes'] / raw_bytes, 2)
    note(f'{phase_name}: {value} B of WAL per raw byte ({phase["walBytes"]:,} B for {raw_bytes:,} B, max_wal_size {PRODUCTION_MAX_WAL_SIZE})')
    return value


def run_a(root):
    """A′ (1 GiB): replacement of 1,000,000,000 raw bytes, +5 % append (incremental with L2), the maxFileBytes boundary,
    a 16 MiB session that indexes, the head's indexing verdict, reads with the L3 search target, the L1 downloads; then the
    scripts of the S2 -> S1 way back of 2026-11 (down-025; at stage l5 the five before it), applied after the streamed
    publication (A7).
    The leg ended with the S1 binary on that database (A8). That is retired: the binary refuses the configuration that
    this harness writes (annotation.requestPolicy is an object since 2a964acc7), and no release before migration 035 is
    one to go back to. A7 stays for what it still shows: the scripts apply, in the order of docs/operations.md, after a
    native server's streamed publication, each leaving the published generation. It starts no earlier release, and it
    is no complete way back from this tree, which would begin with down-035 and down-034.
    On an embedding space of the form `piece`, planted before the first start (Harness.prepare): the form in which the
    leg's assertions were validated."""
    h = Harness(root, 'A')
    big = Fixture(h.collector.sessions('--u8-a--') / 'big.jsonl', 'u8-a-big')
    small = Fixture(h.collector.sessions('--u8-a-small--') / 'small.jsonl', 'u8-a-small')
    started = time.monotonic()
    big.write(int(1_000_000_000 * SCALE), RARE)
    note(f'fixture big {json.dumps(big.summary())} in {time.monotonic() - started:.1f} s')
    # Stage l5: the uploads go to a server without workers, so revision 1's job is superseded by the append before any
    # lane claims it (a running job would index revision 1 whole, then revision 2 again).
    h.prepare('piece')
    h.start('A-S2-uploads' if STAGE == 'l5' else 'A-S2', mode='serve-standby' if STAGE == 'l5' else 'serve')
    h.registered('A', 'piece')
    with Phase('A1 replacement upload of the 1 GB session'):
        h.uploaded('A1', h.collector.once('A1 replacement'), 1, 1)
        session, first = h.stored('A1', big, 1, False)
    wal = wal_per_raw_byte('A1 replacement upload of the 1 GB session', big.bytes)
    with Phase('A2 +5 % append'):
        delta = int(50_000_000 * SCALE)
        big.write(delta, RARE_APPENDED)
        h.uploaded('A2', h.collector.once('A2 append'), 1, 0)
        _, head = h.stored('A2', big, 2, True, first)
        if h.incremental('A2', big, delta) is not None:
            cpu = collectors[-1]['cpuSeconds']
            check(f'A2: the append cost the collector {cpu} s of CPU, within {APPEND_CPU_SECONDS} s', cpu <= APPEND_CPU_SECONDS, collectors[-1], defer=True)
    with Phase('A3 open at the maxFileBytes boundary'):
        identity = json.loads(one("SELECT source FROM ch_revision_info WHERE session_id=:'arg0' AND revision=2", session))
        identity['producerSessionId'] = 'u8-a-boundary'
        metadata = dict(title='upload bounds boundary', project=None, workdir=None, gitRemote=None, gitBranch=None, gitCommit=None, producer='upload-bounds',
                        model=None, startedAt=None, endedAt=None, tags=[])

        def declare(raw_bytes):
            return h.api('POST', '/api/ingest/uploads', dict(requestId=str(uuid.uuid4()), source=identity, expectedRevision=0, rawPath='boundary.jsonl', base=None,
                                                             digest=hashlib.sha256(b'').hexdigest(), rawBytes=str(raw_bytes), messageCount=0,
                                                             messageChain=hashlib.sha256(b'chronicle.message-chain.v1').hexdigest(), completion='Quiescent',
                                                             redacted=False, metadata=metadata))
        status, opened = declare(h.max_file_bytes)
        check(f'A3: an open declaring {h.max_file_bytes:,} raw bytes (= maxFileBytes) is accepted', status == 200 and opened['phase'] == 'Open', (status, opened))
        status, aborted = h.api('POST', f"/api/ingest/uploads/{opened['uploadId']}/abort")
        check('A3: that attempt aborts', status == 200 and aborted['phase'] == 'Aborted', (status, aborted))
        status, refused = declare(h.max_file_bytes + 1)
        check(f'A3: an open declaring {h.max_file_bytes + 1:,} raw bytes is refused 413 too-large', status == 413 and refused['code'] == 'too-large', (status, refused))
    uploads, watch = None, None
    if STAGE == 'l5':
        uploads = h.stop()
        # Sampled from before the workers start: a lane claims the head job at once, while A4 runs.
        watch = IndexWatch(h, session, 2)
        h.start('A-S2')
    with Phase('A4 a 16 MiB session indexes and publishes on the same server'):
        small.write(int(16 * MiB * SCALE))
        h.uploaded('A4', h.collector.once('A4 16 MiB session'), 1, 1)
        small_session, small_head = h.stored('A4', small, 1, False)
        check(f'A4: the 16 MiB session\'s estimate {small_head["estimate"]:,} is within the budget {h.budget:,}', small_head['estimate'] <= h.budget, small_head)
        small_job = h.indexed('A4', small_session, 1)
    with Phase('A5 indexing of the 1 GB session'):
        if STAGE == 'prefix':
            check(f'A5: the 1 GB head\'s estimate {head["estimate"]:,} exceeds the budget {h.budget:,}', head['estimate'] > h.budget, head)
        a5 = h.indexing('A5', big, session, 2, watch)
    with Phase('A6 reads of the 1 GB session (S2)'):
        a6 = h.reads('A6', big, session, 2)
    with Phase('A6 raw downloads of the 1 GB session (S2)'):
        a6_downloads = h.downloads('A6', big, session, 2)
    s2 = h.stop()
    published = one("SELECT published FROM ch_sources WHERE id=:'arg0'", session)
    # Stage l5: down-036 (down-028 refuses while the word lists exist), down-031, down-028, down-027, down-026, then down-025, as
    # docs/operations.md orders them; 029's columns, which the earlier release ignores, stay (down-029 drops them, between
    # down-031 and down-028). No server is started after them (the docstring): the phase shows that the scripts apply
    # in this order on the database of a streamed publication. The tokens' and the sessions' moves are not taken back.
    downs = [('036', 'chronicle/scripts/down-036-search-words.sql', "to_regclass('public.ch_search_words') IS NULL"),
             ('031', 'chronicle/scripts/down-031-annotation-partials.sql', "to_regclass('public.ch_annotation_partials') IS NULL"),
             ('028', 'chronicle/scripts/down-028-generation-lineage.sql', "to_regclass('public.ch_lineage_segments') IS NULL"),
             ('027', 'chronicle/scripts/down-027-window-reuse.sql', "to_regclass('public.ch_index_checkpoint_refs') IS NULL"),
             ('026', 'chronicle/scripts/down-026-staged-generations.sql', "to_regclass('public.ch_staged_generations') IS NULL"),
             ('025', 'chronicle/scripts/down-025-uploads.sql', "to_regclass('public.ch_uploads') IS NULL")][0 if STAGE == 'l5' else 5:]
    with Phase(f'A7 down-{"/down-".join(n for n, _, _ in downs)} (the scripts of the S2 -> S1 way back; no earlier release is started)'):
        env = dict(os.environ, PGPASSWORD=Path(DATABASE['passwordFile']).read_text().strip())
        for number, script, gone in downs:
            base = ['psql', '-X', '-q', '-v', 'ON_ERROR_STOP=1', '-h', '127.0.0.1', '-p', LOCATION[1], '-U', DATABASE['user'], '-d', LOCATION[2], '-f', script]
            preflight = subprocess.run(base, capture_output=True, text=True, env=env, timeout=600, check=True).stdout
            lines = dict(line.split('|', 1) for line in preflight.splitlines() if line.startswith(f'DOWN{number}.'))
            note(f'down-{number} preflight: ' + json.dumps(lines))
            applied = subprocess.run(base[:5] + ['-v', 'mode=apply', '-v', 'apply_irreversible=yes', '-v', f'confirm_database={LOCATION[2]}', '-v',
                                                 f"expect_plan={lines[f'DOWN{number}.plan']}"] + base[5:], capture_output=True, text=True, env=env, timeout=1800, check=True).stdout
            check(f'A7: down-{number} applies ({script.rsplit("/", 1)[1]}: its tables dropped, committed revisions and published generations kept)',
                  applied.strip().splitlines()[-1] == f'DOWN{number}.result|applied' and lines[f'DOWN{number}.result'] == 'preflight-complete'
                  and sql(f"SELECT {gone}") == [['t']] and one("SELECT published FROM ch_sources WHERE id=:'arg0'", session) == published, applied)
    h.stub.stop()
    return dict(fixture=big.summary(), small=small.summary(), heads=dict(first=first, appended=head, small=small_head), smallJob=small_job, indexing=a5,
                jobs=h.jobs(session), budget=h.budget, walPerRawByte=wal, reads=dict(S2=a6), downloads=a6_downloads,
                servers=[x for x in (uploads, s2) if x])


def run_b(root):
    """B′ (≥ 4 GiB): 4,400,000,000 raw bytes with records of 9-20 MiB (large parts), appended to, the collector direct
    (U8 finding 1); pages holding the large records through the CLI; downloads ≥ 4 GiB byte-exact; the L3 search target
    and its spread against an A run (UPLOAD_BOUNDS_COMPARE_A); the head's indexing verdict while other sessions index;
    stage l5: then a ≈ 1 % append to the indexed head and its incremental publication (incremental_append).
    On an embedding space of the form `piece`, planted before the first start (Harness.prepare): the append's accounting
    is of that form."""
    h = Harness(root, 'B')
    if RESUME:
        return resume_b(h)
    sizes, total = [int(9.5 * MiB), 12 * MiB, int(16.5 * MiB), 20 * MiB], int(4_400_000_000 * SCALE)
    if total > 2 * sum(sizes):
        expected = (total - sum(sizes)) // 5200
        large = {int(expected * at): size for at, size in zip((0.04, 0.36, 0.66, 0.94), sizes)}
    else:
        large = {(total - sizes[0]) // 5200 // 2: sizes[0]}
    big = Fixture(h.collector.sessions('--u8-b--') / 'big.jsonl', 'u8-b-big', large)
    smalls = [Fixture(h.collector.sessions(f'--u8-b-small-{k}--') / 'small.jsonl', f'u8-b-small-{k}') for k in range(4)]
    started = time.monotonic()
    big.write(total, RARE)
    for fixture in smalls:
        fixture.write(int(3 * MiB * max(SCALE, 0.1)))
    note(f'fixture big {json.dumps(big.summary())} in {time.monotonic() - started:.1f} s')
    # Stage l5: the uploads go to a server without workers (as in A), then a server with workers indexes the head.
    h.prepare('piece')
    h.start('B-S2-uploads' if STAGE == 'l5' else 'B-S2', mode='serve-standby' if STAGE == 'l5' else 'serve')
    h.registered('B', 'piece')
    with Phase('B1 replacement upload of the 4.4 GB session and four small sessions'):
        h.uploaded('B1', h.collector.once('B1 replacement'), 5, 5)
        session, first = h.stored('B1', big, 1, False)
        if SCALE == 1:
            check(f'B1: raw_bytes {first["rawBytes"]:,} > 2^32 stored exactly', first['rawBytes'] == 4_400_000_000 > 2 ** 32, first)
        check(f'B1: {first["upload"]["largeParts"]} parts carried one large record each (≥ {len(large)})',
              first['upload']['largeParts'] >= len(large), first['upload'])
        status, state = h.api('GET', f"/api/ingest/uploads/{first['upload']['id']}")
        check('B1: the committed attempt reports receivedRawBytes exactly (i64)', status == 200 and state['phase'] == 'Committed'
              and int(state['receivedRawBytes']) == big.bytes and state['receivedMessages'] == big.messages, state)
    wal = wal_per_raw_byte('B1 replacement upload of the 4.4 GB session and four small sessions', big.bytes + sum(f.bytes for f in smalls))

    with Phase('B2 append (+44,000,000 bytes with one 10 MiB record)'):
        head = b_append(h, big, 'B2', first, RARE_APPENDED)
    uploads, watch = None, None
    if STAGE == 'l5':
        uploads = h.stop()
        watch = IndexWatch(h, session, 2)  # sampled from before the workers start
        h.start('B-S2')
    with Phase('B3 indexing: the 4.4 GB session\'s verdict, the other sessions index'):
        if STAGE == 'prefix':
            check(f'B3: the head\'s estimate {head["estimate"]:,} exceeds the budget {h.budget:,}', head['estimate'] > h.budget, head)
        b3 = h.indexing('B3', big, session, 2, watch)
        small_jobs = [h.indexed(f'B3 small session {k}', h.source(fixture)[0], 1) for k, fixture in enumerate(smalls)]
    with Phase('B4 reads of the 4.4 GB session'):
        b4 = h.reads('B4', big, session, 2, large_pages=[min(big.large) - PAGE // 2, max(i for i in big.large if i < first['messages']) - 10, max(big.large) - 1])
        if COMPARE_A is None:
            skip(f'B4: the rare-literal Archive search within {ARCHIVE_SPREAD_SECONDS} s of the A run\'s', 'UPLOAD_BOUNDS_COMPARE_A names no A summary')
        else:
            last = COMPARE_A.read_text().strip().splitlines()[-1] if COMPARE_A.exists() else ''
            if not last.startswith('{"run": "A"'):
                check(f'B4: UPLOAD_BOUNDS_COMPARE_A={COMPARE_A} ends with the summary of an A run', False, last[:200], defer=True)
            else:
                a = json.loads(last)
                a_seconds, b_seconds = a['outcome']['reads']['S2']['timings']['archive rare'], b4['timings']['archive rare']
                check(f'B4: the rare-literal Archive search took {b_seconds} s here and {a_seconds} s in the A run (scale {a["scale"]}; medians of '
                      f'{ARCHIVE_SAMPLES}), within {ARCHIVE_SPREAD_SECONDS} s of each other', abs(b_seconds - a_seconds) <= ARCHIVE_SPREAD_SECONDS and a['scale'] == SCALE,
                      dict(a=a_seconds, b=b_seconds, aScale=a['scale']), defer=True)
    with Phase('B5 raw downloads of the 4.4 GB session'):
        b5 = h.downloads('B5', big, session, 2)
    if STAGE == 'prefix':
        outside_stage.append('B6-B8: a ≈ 1 % append to the indexed head publishes incrementally; semantic and hybrid search still find the session (stage l5)')
        b6, kept, indexed = None, None, None
    else:
        kept = None
        if KEEP:
            indexed = h.stop()
            with Phase('B5k keep the indexed state (DATA_ROOT/snapshot)'):
                kept = keep_b(h, big, session)
            h.start('B-S2-append')
        b6 = incremental_append(h, big, session, head)
    s2 = h.stop()
    h.stub.stop()
    return dict(fixture=big.summary(), heads=dict(first=first, appended=head), jobs=h.jobs(session), smallJobs=small_jobs, budget=h.budget, walPerRawByte=wal,
                indexing=b3, reads=b4, downloads=b5, kept=kept, append=b6, servers=[x for x in (uploads, indexed if KEEP else None, s2) if x])


def b_append(h, big, label, previous, needle):
    """+44,000,000 bytes (at least 24 MiB) with one 10 MiB record through the collector's incremental path; `needle` in its
    last message."""
    big.large[big.messages + 100] = 10 * MiB
    before = big.bytes
    big.write(max(int(44_000_000 * SCALE), 24 * MiB), needle)
    h.uploaded(label, h.collector.once(f'{label} append'), 1, 0)
    _, appended = h.stored(label, big, previous['revision'] + 1, True, previous)
    check(f'{label}: the append carried its large record in a large part', appended['upload']['largeParts'] >= 1, appended['upload'])
    status, state = h.api('GET', f"/api/ingest/uploads/{appended['upload']['id']}")
    check(f'{label}: the append attempt reports its received bytes exactly', status == 200 and int(state['receivedRawBytes']) == big.bytes - previous['rawBytes'], state)
    h.incremental(label, big, big.bytes - before)
    return appended


def postgres(action):
    """Stops or starts the owned cluster as the wrapper does (its data directory, log and configuration file)."""
    pg_ctl = [str(Path(os.environ['PG_BIN']) / 'pg_ctl'), '-D', str(OWNED / 'cluster/data'), '-w', '-t', '600']
    arguments = ['-m', 'fast', 'stop'] if action == 'stop' else ['-l', str(OWNED / 'postgres.log'), '-o', f'-c config_file={OWNED}/postgresql.conf', 'start']
    subprocess.run(pg_ctl + arguments, check=True, stdout=subprocess.DEVNULL, timeout=900)


def keep_b(h, big, session):
    """KEEP: the indexed state after B5 copied to DATA_ROOT/snapshot while the server is stopped: the cluster's data
    directory (PostgreSQL stopped cleanly, then started again), the run's directory with its session files hard-linked
    (the collector knows a file by its path and inode: a copy is a replaced file) and their sizes, the fixture's state."""
    snapshot = DATA_ROOT / 'snapshot'
    snapshot.mkdir()
    postgres('stop')
    try:
        subprocess.run(['cp', '-a', str((OWNED / 'cluster/data').resolve(strict=True)), str(snapshot / 'data')], check=True)
        subprocess.run(['cp', '-a', str(h.root), str(snapshot / 'run')], check=True)
    finally:
        postgres('start')
    files = {}
    for path in sorted((h.root / 'home').rglob('*.jsonl')):
        relative = path.relative_to(h.root)
        (snapshot / 'run' / relative).unlink()
        os.link(path, snapshot / 'run' / relative)
        files[str(relative)] = path.stat().st_size
    (snapshot / 'state.json').write_text(json.dumps(dict(root=str(h.root), session=session, big=big.state(), files=files)))
    kept = dict(path=str(snapshot), bytes=du(snapshot))
    note(f'B5k: kept {json.dumps(kept)}')
    return kept


def restore_b():
    """RESUME (before the run touches the database): the snapshot's data directory replaces this wrapper's fresh one and its
    run directory DATA_ROOT/run, the session files linked to the kept inodes and truncated to their kept sizes (the appends
    of the keeping run and of earlier resumes grew them); the service role gets this wrapper's password."""
    snapshot = DATA_ROOT / 'snapshot'
    state = json.loads((snapshot / 'state.json').read_text())
    assert state['root'] == str(DATA_ROOT / 'run'), f'the snapshot belongs to {state["root"]}'
    data = (OWNED / 'cluster/data').resolve(strict=True)
    postgres('stop')
    shutil.rmtree(data)
    subprocess.run(['cp', '-a', str(snapshot / 'data'), str(data)], check=True)
    shutil.rmtree(DATA_ROOT / 'run', ignore_errors=True)
    subprocess.run(['cp', '-a', str(snapshot / 'run'), str(DATA_ROOT / 'run')], check=True)
    for relative, size in state['files'].items():
        (DATA_ROOT / 'run' / relative).unlink()
        os.link(snapshot / 'run' / relative, DATA_ROOT / 'run' / relative)
        os.truncate(DATA_ROOT / 'run' / relative, size)
    postgres('start')
    password = Path(DATABASE['passwordFile']).read_text().strip().replace("'", "''")
    subprocess.run(['psql', '-X', '-q', '-v', 'ON_ERROR_STOP=1', '-h', str(OWNED / 'cluster/socket'), '-p', LOCATION[1], '-d', 'postgres', '-f', '-'],
                   input=f'ALTER ROLE "{DATABASE["user"]}" PASSWORD \'{password}\';\n', capture_output=True, text=True, timeout=60, check=True)
    return state


def final_b():
    """KEEP or RESUME, at the end: the cluster stopped and its data directory moved to DATA_ROOT/final-<UTC time>."""
    final = DATA_ROOT / time.strftime('final-%Y%m%dT%H%M%SZ', time.gmtime())
    final.mkdir()
    postgres('stop')
    os.rename((OWNED / 'cluster/data').resolve(strict=True), final / 'data')
    note(f'the final cluster is kept in {final} (stopped)')


def resume_b(h):
    """RESUME: B6-B8 against the restored indexed state (head revision 2 published, the session file at that head)."""
    state = json.loads((DATA_ROOT / 'snapshot/state.json').read_text())
    big, session = Fixture.restore(state['big']), state['session']
    head = h.head(session)
    check(f'resume: the restored head is revision 2 published with the file\'s {big.bytes:,} bytes and digest',
          head['revision'] == 2 and head['rawBytes'] == big.bytes and head['digest'] == big.sha256() and h.published(session) == 2, head)
    h.start('B-S2-append')
    h.registered('resume', 'piece')
    b6 = incremental_append(h, big, session, head)
    s2 = h.stop()
    h.stub.stop()
    return dict(resumed=True, fixture=big.summary(), append=b6, servers=[s2])


def table_writes(tables):
    """Cumulative tuples inserted, updated and deleted per table of `tables` (pg_stat_user_tables; the generation tables,
    and for a space of the form `text` its own two tables and the queue as well: Space.tables), once two reads 2 s
    apart agree and at least PGSTAT_FLUSH_S passed: the server's idle backends have flushed their counters."""
    def read():
        rows = sql("SELECT relname, n_tup_ins, n_tup_upd, n_tup_del FROM pg_stat_user_tables WHERE relname IN (" + ','.join(f"'{t}'" for t in tables) + ")")
        assert sorted(row[0] for row in rows) == sorted(tables), (rows, tables)
        return {name: dict(ins=int(ins), upd=int(upd), dele=int(dele)) for name, ins, upd, dele in rows}
    started, last = time.monotonic(), read()
    while True:
        time.sleep(2)
        current = read()
        if current == last and time.monotonic() - started >= PGSTAT_FLUSH_S:
            return current
        assert time.monotonic() - started < 120, 'pg_stat_user_tables did not settle'
        last = current


def writes_between(before, after):
    return {name: {kind: after[name][kind] - before[name][kind] for kind in ('ins', 'upd', 'dele')} for name in after}


def prefix_view(h, session, first_ordinal):
    """What readers see of the session below window K (ordinals < first_ordinal): chunk pages at its start, middle and end,
    and the lexical search for the first write's rare literal (its hits without the session's view)."""
    view = {}
    for offset in sorted({0, first_ordinal // 2, max(0, first_ordinal - PAGE)}):
        view[f'chunks @{offset}'] = h.reader().result('chunks', session, '--offset', str(offset), '--limit', str(min(PAGE, first_ordinal - offset)))[0]['chunks']
    hits = h.reader().result('search', RARE, '--mode', 'lexical', '--limit', '10')[0]['hits']
    view['lexical rare'] = [dict(session=hit['session']['id'], chunks=hit['chunks'], score=hit['score']) for hit in hits]
    return view


def incremental_append(h, big, session, previous):
    """B″ (stage l5): after the first index, a ≈ 1 % append (B2's shape, with MARKER_B6 in its last message) through the
    collector's incremental path while the server with workers runs, and its publication. From before the upload to the end
    of the switch's retirement: the tuples every generation table took (settled pg_stat counters, so rows removed again
    count too), the model calls, the WAL. The work bound W is the tail (window K and the added pieces) plus the pieces of the
    passage open at the cut that the append rewrote: the stub's one passage spans the session and never changes its summary
    or tags, so none may be rewritten (H's bound, tail + the whole open passage, would be the session here). Every write and
    model call within W; the chunk rows updated are those whose vectors the retirement cleared, the parent's pieces that the
    version superseded (its window K and what the append rewrote; within W, since the append adds pieces); the publication
    incremental (every attempt's logged kind; the next version of the lineage). Readers:
    the marker absent before and found after by lexical search with its chunk from the new tail at revision 3; the chunk page
    at the new end equals the new generation's last pieces; the prefix (chunk pages below window K, a rare literal's hits)
    unchanged; semantic and hybrid search, CLI and MCP, find the session first by a chunk the append wrote and by one of the
    first index. Recorded: segment rows, retired search rows, the HNSW index's growth, the lag from the commit to the logged
    switch, the peak heap, semantic probes while it published (none unavailable).
    Of the form `piece` (Harness.prepare): the chunk updates that it bounds are of vectors in rows, which the retirement of
    a `text` space does not make (it deletes a reference), and the index it measures is the one over the search rows."""
    parent = one("SELECT published FROM ch_sources WHERE id=:'arg0'", session)
    names = ['lineage', 'version', 'parent', 'pieces', 'lastWindow', 'cutFirstOrdinal', 'cutOpenPassagePieces', 'cutWindows', 'cutBytes']

    def lineage(generation):
        return dict(zip(names, sql(
            "SELECT coalesce(g.lineage::text,''), coalesce(g.lineage_version,-1), coalesce(l.parent::text,''), l.pieces, coalesce(l.last_window,-1), "
            "coalesce((l.cut->'state'->>'nextPieceOrdinal')::bigint,-1), coalesce((l.cut->'state'->'open'->'passage'->>'pieceCount')::bigint,-1), "
            "coalesce(jsonb_array_length(l.cut->'firstPieces'),0), coalesce(pg_column_size(l.cut),0) "
            "FROM ch_generations g JOIN ch_generation_lineage l ON l.generation=g.id WHERE g.id=:'arg0'", generation)[0]))
    old = lineage(parent)
    first_ordinal = int(old['cutFirstOrdinal'])
    search_rows = lambda: int(one("SELECT count(*) FROM ch_search_chunks WHERE session_id=:'arg0'", session))
    hnsw = lambda: int(one(f"SELECT pg_relation_size('ch_search_hnsw_d{DIMENSIONS}')"))
    with Phase('B6 readers before the append'):
        prefix_before = prefix_view(h, session, first_ordinal)
        absent = h.reader().result('search', MARKER_B6, '--mode', 'lexical', '--limit', '10')[0]['hits']
        check(f'B6: before the append a lexical search for its marker {MARKER_B6!r} finds nothing', not absent, absent[:1])
    writes_before = table_writes(GENERATION_TABLES)
    search_before, hnsw_before, calls_before, lsn, began = search_rows(), hnsw(), h.stub.counts(), wal_lsn(), time.monotonic()
    with Phase('B6 append (+44,000,000 bytes with one 10 MiB record) to the indexed head'):
        head = b_append(h, big, 'B6', previous, MARKER_B6)
    revision = head['revision']
    committed = float(one("SELECT extract(epoch FROM terminal_at) FROM ch_uploads WHERE id=:'arg0'", head['upload']['id']))
    watch = IndexWatch(h, session, revision)  # after the commit: samples and probes only, the work is counted from before the upload
    with Phase('B7 the append\'s incremental publication'):
        ended = watch.finish('B7')
        job, samples, probes, sample = watch.job, watch.samples, watch.probes, watch.samples[-1]
        (h.root / 'index-B7.jsonl').write_text(''.join(json.dumps(x) + '\n' for x in samples))
        check(f'B7: the job of revision {revision} completes ({sample["attempts"]} attempt(s))', sample['state'] == 'Complete', sample)
        job_row = h.indexed('B7', session, revision)
        h.wait('B7 search row retirement', lambda: one("SELECT count(*) FROM ch_search_retirements WHERE session_id=:'arg0'", session) == '0')
        writes = writes_between(writes_before, table_writes(GENERATION_TABLES))
        wal, calls = wal_since(lsn), {k: v - calls_before[k] for k, v in h.stub.counts().items()}
        generation = one("SELECT published FROM ch_sources WHERE id=:'arg0'", session)
        new = lineage(generation)
        chunks, searches, rewritten = (int(x) for x in one(
            "SELECT count(*), count(s.id), count(*) FILTER (WHERE c.ordinal < :'arg1') FROM ch_chunks c LEFT JOIN ch_search_chunks s ON s.id=c.id AND s.generation=c.generation "
            "WHERE c.generation=:'arg0'", generation, first_ordinal))
        closed, inserted = (int(x) for x in one("SELECT count(*) FILTER (WHERE until=:'arg1'::int), count(*) FILTER (WHERE since=:'arg1'::int) FROM ch_lineage_segments "
                                                "WHERE lineage=:'arg0'", new['lineage'], new['version']))
        log = re.sub(r'\x1b\[[0-9;]*m', '', h.server.log_path.read_text(errors='replace'))
        kinds = re.findall(r'^I \S+ .*publication started jobId=(?:\w+=)?' + job + r' .*?publication=(?:\w+=)?(\w+)', log, re.M)
        started_at = re.findall(r'^I (\S+) .*publication started jobId=(?:\w+=)?' + job + r' ', log, re.M)
        switched = re.findall(r'^I (\S+) .*publication switched jobId=(?:\w+=)?' + job + r' .*?seconds=(?:\w+=)?(\d+)', log, re.M)
        accepted = re.findall(r'windows accepted jobId=(?:\w+=)?' + job + r' .*?totalWindows=(?:\w+=)?(\d+) reusedDecisions=(?:\w+=)?(\d+)', log)
        epoch = lambda at: datetime.datetime.fromisoformat(at).timestamp()  # the server logs local time, as this process reads it
        heap = h.server.gc_peaks(began, ended)
        tail, added_windows = int(new['pieces']) - first_ordinal, int(new['lastWindow']) - int(old['lastWindow'])
        work = tail + rewritten
        # The retirement clears the vectors of the parent's pieces that the version superseded (migration 039), one chunk
        # update each: the parent's pieces of window K and those of the open passage that the version wrote again.
        superseded = int(old['pieces']) - first_ordinal + rewritten

        def total(*tables, kinds=('ins', 'upd', 'dele')):
            return sum(writes[table][kind] for table in tables for kind in kinds)
        bounds = [('annotation calls (added windows + window K)', calls['annotation'], added_windows + 1),
                  ('embedding inputs (the pieces embedded + one per semantic probe)', calls['inputs'], work + len(probes)),
                  ('chunk inserts', total('ch_chunks', kinds=('ins',)), work),
                  ('chunk updates and deletes (the vectors of the parent\'s superseded pieces, cleared by the retirement)', total('ch_chunks', kinds=('upd', 'dele')), superseded),
                  ('search row inserts (HNSW insertions)', total('ch_search_chunks', kinds=('ins',)), work),
                  ('search row updates and deletes (retirement)', total('ch_search_chunks', kinds=('upd', 'dele')), work),
                  ('piece link inserts', total('ch_problem_pieces', kinds=('ins',)), work),
                  ('piece link updates and deletes', total('ch_problem_pieces', kinds=('upd', 'dele')), work),
                  ('segment row writes', total('ch_lineage_segments'), SEGMENT_WRITES_PER_SWITCH),
                  ('tag row writes', total('ch_lineage_tags', 'ch_lineage_tag_deltas', 'ch_generation_tags'), TAG_WRITES_PER_PIECE * work + SMALL_ROWS),
                  ('passage, span and Context span writes', total('ch_problem_passages', 'ch_problem_spans', 'ch_context_spans'), work + SMALL_ROWS)]
        result = dict(revision=revision, rawBytes=head['rawBytes'], addedRawBytes=head['rawBytes'] - previous['rawBytes'], job=job_row, kinds=kinds, parent=old, published=new,
                      addedPieces=int(new['pieces']) - int(old['pieces']), addedWindows=added_windows,
                      written=dict(chunks=chunks, searchRows=searches, rewrittenBeforeCut=rewritten, tail=tail), work=work, writes=writes, bounds=bounds,
                      segments=dict(closed=closed, inserted=inserted), searchRowsRetired=search_before + searches - search_rows(), hnswBytesDelta=hnsw() - hnsw_before,
                      walBytes=wal, uploadWalBytes=phases[-1]['walBytes'],
                      lagSeconds=round(epoch(switched[-1][0]) - committed, 1) if switched else None,
                      commitToPublicationStartSeconds=round(epoch(started_at[-1]) - committed, 1) if started_at else None,
                      publicationLoggedSeconds=int(switched[-1][1]) if switched else None, windowsAccepted=accepted,
                      calls=calls, heap=heap, split=phase_split(samples),
                      probes=dict(total=len(probes), outcomes={o: sum(1 for p in probes if p['outcome'] == o) for o in {p['outcome'] for p in probes}},
                                  maxSeconds=max((p['seconds'] for p in probes), default=None)))
        note(f'B7: {json.dumps(result, default=str)}')
        check(f'B7: the publication is incremental (logged {kinds}; version {new["version"]} of the first index\'s lineage, its parent the first index, '
              f'cut window {old["lastWindow"]})', kinds and set(kinds) == {'incremental'} and new['lineage'] == old['lineage'] and new['parent'] == parent
              and int(new['version']) == int(old['version']) + 1, result)
        check(f'B7: its own rows are {chunks:,} chunks = {searches:,} search rows = the tail ({tail:,}: window K and the {result["addedPieces"]:,} added pieces), '
              f'{rewritten} before the cut (the open passage\'s {old["cutOpenPassagePieces"]} pieces keep their unchanged summary and tags)',
              chunks == searches == tail and rewritten == 0, result)
        over = [(what, measured, limit) for what, measured, limit in bounds if measured > limit]
        check(f'B7: from before the upload to the end of the retirement every generation-table write and model call is within the tail ({work:,}; prefix '
              f'{first_ordinal:,} pieces): {bounds}; WAL {wal:,} B', not over, over)
        check(f'B7: no out-of-memory; lag from the commit to the switch {result["lagSeconds"]} s (publication {result["publicationLoggedSeconds"]} s), peak live heap '
              f'{heap["peakLiveHeapMB"]} MB after a full collection, {heap["peakHeapBeforeCollectionMB"]} MB before one ({heap["collections"]} collections)',
              'OutOfMemoryError' not in log and 'Java heap space' not in log and switched, heap)
        unavailable = [p for p in probes if p['outcome'] == 'unavailable']
        check(f'B7: semantic searches while it published: {len(probes)}, {len(unavailable)} unavailable', not unavailable, unavailable[:5], defer=True)
    with Phase('B8 readers after the append'):
        marked = f'm{big.needles[MARKER_B6][-1]:07d}'
        hits = h.reader().result('search', MARKER_B6, '--mode', 'lexical', '--limit', '10')[0]['hits']
        evidence = [(hit['session'], chunk, sql("SELECT generation, ordinal FROM ch_chunks WHERE id=:'arg0'", chunk['id'])) for hit in hits for chunk in hit['chunks']]
        found = [(info, chunk, rows) for info, chunk, rows in evidence if info['id'] == session and MARKER_B6 in chunk['text']]
        check(f'B8: a lexical search for the marker finds the session by a chunk of the new tail at revision {revision} (message {marked}, ordinal ≥ {first_ordinal:,}, '
              f'{len(hits)} hit(s))', len(hits) == 1 and found and all(
                  rows == [[generation, rows[0][1]]] and int(rows[0][1]) >= first_ordinal and info['view']['revision'] == revision
                  and info['view'].get('generationId') == generation and marked in {span['messageId'] for span in chunk['spans']} for info, chunk, rows in found),
              [dict(session=info['id'], view=info['view'], chunk=chunk['id'], spans=chunk['spans'][:3], rows=rows) for info, chunk, rows in evidence][:5])
        pieces = int(new['pieces'])
        page = h.reader().result('chunks', session, '--offset', str(pieces - PAGE), '--limit', str(PAGE))[0]
        last = [row[0] for row in sql("SELECT id FROM ch_chunks WHERE generation=:'arg0' AND ordinal >= :'arg1' ORDER BY ordinal", generation, pieces - PAGE)]
        check(f'B8: the chunk page at the new end (offset {pieces - PAGE:,} of {pieces:,}) is the new generation\'s last {PAGE} pieces at revision {revision}, '
              f'the last one in the appended last message {big.messages - 1}',
              page['total'] == pieces and page['view']['revision'] == revision and page['view'].get('generationId') == generation
              and [c['id'] for c in page['chunks']] == last and f'm{big.messages - 1:07d}' in {span['messageId'] for span in page['chunks'][-1]['spans']},
              dict(total=page['total'], view=page['view'], ids=len(page['chunks']), last=page['chunks'][-1]['spans'][-1:] if page['chunks'] else None))
        prefix_after = prefix_view(h, session, first_ordinal)
        differing = sorted(key for key in prefix_before.keys() | prefix_after.keys() if prefix_before.get(key) != prefix_after.get(key))
        check(f'B8: the prefix readers see is unchanged: {sorted(prefix_before)} (chunk pages below window K, the rare literal\'s hits) equal before and after'
              f'{"; differing: " + str(differing) if differing else ""}', not differing,
              {key: dict(before=str(prefix_before.get(key))[:500], after=str(prefix_after.get(key))[:500]) for key in differing[:2]})
        result['readers'] = dict(markerHits=len(hits), prefixKeys=sorted(prefix_before), prefixChunks=sum(len(v) for k, v in prefix_before.items() if k.startswith('chunks')))
        result['searches'] = dict(appended=h.searches('B8 (a chunk the append wrote)', session), inherited=h.searches('B8 (a chunk of the first index)', session, parent))
    return result


def run_d(root):
    """Growth while indexing: a 2 MB session grows by appends over 6 more revisions while its jobs run; it ends indexed at
    its head. Appends come in groups, each while a job of the then head revision runs (S0-I1: the running job continues,
    the head job waits; a queued job is superseded by the next append)."""
    h = Harness(root, 'D')
    grow = Fixture(h.collector.sessions('--u8-d--') / 'grow.jsonl', 'u8-d-grow')
    delay = float(os.environ.get('UPLOAD_BOUNDS_D_DELAY', '1.0'))
    h.stub.delay(delay)
    note(f'stub annotation delay {delay} s per window')
    h.start('D-S2')
    groups, growth = [2, 1, 2, 1], iter([0.25, 0.35, 0.2, 0.4, 0.3, 0.3])
    revisions = []
    with Phase('D1 first revision (2 MB)'):
        grow.write(int(2_000_000 * max(SCALE, 0.5)))
        h.uploaded('D1', h.collector.once('D r1'), 1, 1)
        session, head = h.stored('D r1', grow, 1, False)
        revisions.append(head)
    for group, count in enumerate(groups, start=1):
        with Phase(f'D2.{group} {count} append(s) while the job of revision {head["revision"]} runs'):
            def running_head():
                jobs = h.jobs(session)
                failed = [j for j in jobs if j['state'] == 'Failed' and j['error'] != 'superseded-revision']
                assert not failed, f'D: a job failed: {failed}'
                return next((j for j in jobs if j['revision'] == head['revision'] and j['state'] == 'Running' and j['completedWindows'] >= 1), None)
            running = h.wait(f'D group {group}', running_head, period=0.2)
            note(f'running job {json.dumps(running)}')
            for _ in range(count):
                previous = head
                grow.write(int(grow.bytes * next(growth)))
                h.uploaded(f'D r{previous["revision"] + 1}', h.collector.once(f'D r{previous["revision"] + 1}'), 1, 0)
                _, head = h.stored(f'D r{previous["revision"] + 1}', grow, previous['revision'] + 1, True, previous)
                revisions.append(head)
            still = next(j for j in h.jobs(session) if j['revision'] == running['revision'])
            check(f'D2.{group}: the job of revision {running["revision"]} is still running after revision {head["revision"]} committed',
                  still['state'] == 'Running', still)
    with Phase('D3 the head is indexed'):
        h.indexed('D3', session, head['revision'])
    jobs = h.jobs(session)
    created, completed = len(jobs), sum(1 for j in jobs if j['state'] == 'Complete')
    superseded = sum(1 for j in jobs if j['error'] == 'superseded-revision')
    check(f'D: {len(revisions)} revisions, {created} jobs: {completed} complete, {superseded} superseded while queued, none failed otherwise',
          len(revisions) >= 7 and created == len(revisions) and completed + superseded == created
          and all(j['state'] == 'Complete' or (j['error'] == 'superseded-revision' and j['completedWindows'] == 0) for j in jobs), jobs)
    spent = sum(j['completedWindows'] for j in jobs)
    head_windows = jobs[-1]['totalWindows']
    note(f'D: windows completed {spent} in total, head revision {head["revision"]} has {head_windows}')
    reuse = None
    if STAGE == 'prefix':
        outside_stage.append('D′: windows annotated ≈ the head\'s windows plus the boundary windows (I2 reuse); publications incremental after the first (stage l5)')
    else:
        # D′ (spec §9, stage l5): a later job re-annotates only the windows from its parent's last window on, so the
        # annotation calls are the head's windows plus about one boundary window per later completed job.
        calls, published = h.stub.counts(), h.publications(session)
        complete = [j for j in jobs if j['state'] == 'Complete']
        kinds = [published.get(j['revision'], []) for j in complete]
        bound = head_windows + D_BOUNDARY_WINDOWS * (len(complete) - 1)
        reuse = dict(annotationCalls=calls['annotation'], embeddingCalls=calls['embedding'], embeddingInputs=calls['inputs'], windowsCompleted=spent,
                     headWindows=head_windows, completeJobs=len(complete), bound=bound, publications={j['revision']: k for j, k in zip(complete, kinds)})
        note(f'D′: {json.dumps(reuse)}')
        check(f'D′: {calls["annotation"]} annotation calls for a head of {head_windows} windows and {len(complete)} complete jobs ({spent} windows completed; '
              f'U8 base 236): at most the head plus {D_BOUNDARY_WINDOWS} per later complete job ({bound}), fewer than the windows completed',
              calls['annotation'] <= bound and calls['annotation'] < spent, reuse)
        check(f'D′: publications of the complete jobs {kinds}: the first a root, every later one incremental',
              kinds and kinds[0] == ['root'] and all(k and set(k) == {'incremental'} for k in kinds[1:]), kinds)
    s2 = h.stop()
    h.stub.stop()
    return dict(revisions=[dict(revision=r['revision'], rawBytes=r['rawBytes'], messages=r['messages'], estimate=r['estimate'], parts=r['upload']['parts']) for r in revisions],
                jobs=jobs, windowsSpent=spent, headWindows=head_windows, reuse=reuse, delaySeconds=delay, budget=h.budget, servers=[s2])


def run_e(root):
    """Gate O (test-main-collector.sh) against this tree's server: the server at the default heap, -XX:+PrintGC and
    probed every 100 ms while it runs; both collectors' heaps bounded with --trace-gc.
    On an embedding space of the form `piece`, planted before gate O's start of the server, the leg's first
    (plant_piece): the form in which the leg's assertions were validated. test-raw-compat.sh, which follows, starts
    this tree's server alone since its half with the base server was retired: the leg starts no server of another
    release."""
    node, entry = packaged(os.environ['MAIN_COLLECTOR'])
    assert shutil.which('git') is not None, 'git on PATH (the collector reads repositories)'
    server_log, probe, probe_stop, collector_log = root / 'server-E.log', root / 'probe-E.txt', root / 'probe-E.stop', root / 'collector-E.log'
    term = root / 'server-E.term'
    server_wrapper, old_wrapper, collector_wrapper = root / 'chronicle-server', root / 'old-collector', root / 'chronicle-collector'
    python = shlex.quote(sys.executable)
    server_wrapper.write_text(f"""#!/usr/bin/env bash
if [[ ${{1-}} == serve || ${{1-}} == serve-standby ]]; then
  port=$({python} -c 'import json, sys; print(json.load(open(sys.argv[1]))["listenPort"])' "$2")
  setsid {python} -c {shlex.quote(PROBE)} "http://127.0.0.1:$port/api/versions" {shlex.quote(str(probe))} {PROBE_PERIOD_MS} {PROBE_TIMEOUT_S} {shlex.quote(str(probe_stop))} &
  {shlex.quote(str(SERVER))} -XX:MaxHeapSize={PRODUCTION_HEAP} -XX:+PrintGC "$@" > >(tee -a {shlex.quote(str(server_log))}) 2>&1 &
  server=$!
  # Gate O stops the server with SIGTERM to the group: the stop request's time ends the server's measured interval.
  trap 'LC_ALL=C; printf "%s\\n" "$EPOCHREALTIME" > {shlex.quote(str(term))}; kill -TERM "$server" 2>/dev/null' TERM
  wait "$server"; status=$?
  if [[ -e {shlex.quote(str(term))} ]]; then wait "$server"; status=$?; fi
  exit "$status"
fi
exec {shlex.quote(str(SERVER))} "$@"
""")
    for wrapper, runtime, cli in ((old_wrapper, node, entry), (collector_wrapper, NODE, COLLECTOR)):
        wrapper.write_text(f"""#!/usr/bin/env bash
{shlex.quote(runtime)} --max-old-space-size={COLLECTOR_HEAP_MB} --trace-gc {shlex.quote(cli)} "$@" | tee -a {shlex.quote(str(collector_log))} | grep -v -E '^\\[[0-9]+:0x[0-9a-f]+\\]'
exit "${{PIPESTATUS[0]}}"
""")
    for wrapper in (server_wrapper, old_wrapper, collector_wrapper):
        wrapper.chmod(0o700)
    # The space of the servers that the two scripts start: each writes the example configuration's `embedding` block
    # with 3 dimensions (test-main-collector.sh, test-raw-compat.sh).
    embedding = dict(json.loads(Path('chronicle/config.example.json').read_text())['embedding'], dimensions=3)
    plant_piece(embedding)
    started = time.monotonic()
    result = subprocess.run(['bash', 'chronicle/scripts/test-main-collector.sh'], env=dict(os.environ, CHRONICLE_SERVER=str(server_wrapper), MAIN_COLLECTOR=str(old_wrapper),
                            CHRONICLE_COLLECTOR=str(collector_wrapper), CHRONICLE_CLI=str(CLI)), stdin=subprocess.DEVNULL, capture_output=True, text=True, timeout=1800)
    print(result.stdout, result.stderr[-4000:], sep='\n', flush=True)
    passed = [json.loads(line) for line in result.stdout.splitlines() if line.startswith('{')]
    check('E: gate O passes against the S2 server', result.returncode == 0 and passed and passed[-1]['status'] == 'passed', result.returncode)
    registered('E', embedding, 'piece')
    # The probe runs in its own session, so gate O's stop of the server does not end it. The server's measured interval
    # runs from the probe's first 200 to gate O's stop request (SIGTERM, recorded by the wrapper in wall-clock time and
    # placed on the probe's monotonic clock through the last sample before it); the probe must outlive it.
    time.sleep(5 * PROBE_PERIOD_MS / 1000)
    probe_stop.write_text('')
    deadline = time.monotonic() + PROBE_TIMEOUT_S + 5
    while not probe_samples(probe)[1] and time.monotonic() < deadline:
        time.sleep(0.1)
    samples, stopped = probe_samples(probe)
    answered = [s for s in samples if s[2] == '200']
    stop_wall = float(term.read_text().split()[0]) if term.exists() else None
    before = [s for s in samples if stop_wall is not None and s[3] / 1000 <= stop_wall]
    if answered and before:
        stop = before[-1][0] + stop_wall - before[-1][3] / 1000
        probe_summary = probe_coverage(samples, answered[0][0], stop, shutdown=True)
        probe_summary.update(beforeReadiness=samples.index(answered[0]), afterStop=sum(1 for s in samples if s[0] > stop),
                             aliveAtStop=any(s[0] > stop for s in samples), stoppedOnRequest=stopped)
    else:
        probe_summary = dict(probes=len(answered), failures=0, maxGapMs=None, allowedGapMs=2 * PROBE_PERIOD_MS, aliveAtStop=False,
                             stoppedOnRequest=stopped, stopRequestRecorded=stop_wall is not None)
    log = server_log.read_text(errors='replace')
    gcs = [(kind, float(before), float(after), float(pause)) for _, kind, before, after, pause in GC.findall(log)]
    server = dict(label='E', binary=str(SERVER), heap=PRODUCTION_HEAP, mode='serve-standby (gate O)', outOfMemory=len(re.findall(r'OutOfMemoryError|Java heap space', log)),
                  peakLiveHeapMB=max((after for kind, _, after, _ in gcs if kind == 'Full'), default=None),
                  peakHeapAfterAnyCollectionMB=max((after for _, _, after, _ in gcs), default=None),
                  peakHeapBeforeCollectionMB=max((before for _, before, _, _ in gcs), default=None), probe=probe_summary)
    servers.append(server)
    text = collector_log.read_text(errors='replace') if collector_log.exists() else ''
    node_gcs = [(kind, float(before), float(after)) for kind, before, _, after, _ in NODE_GC.findall(text)]
    collector = dict(label='E legacy and current collectors (all invocations)', heapLimitMB=COLLECTOR_HEAP_MB, outOfMemory='heap out of memory' in text,
                     peakLiveHeapMB=max((after for kind, _, after in node_gcs if kind == 'Mark-Compact'), default=None),
                     peakHeapBeforeCollectionMB=max((before for _, before, _ in node_gcs), default=None))
    collectors.append(collector)
    check(f'E: while the server ran every /api/versions probe answered 200 in under {PROBE_TIMEOUT_S:.0f} s ({probe_summary["probes"]} probes, max '
          f'{probe_summary.get("maxMs")} ms), none was missing for more than {probe_summary["allowedGapMs"]} ms (longest {probe_summary["maxGapMs"]} ms), '
          f'and the probe outlived the server', probe_summary['maxGapMs'] is not None and probe_ok(probe_summary), probe_summary)
    check('E: no out-of-memory on either side', server['outOfMemory'] == 0 and not collector['outOfMemory'], (server, collector))
    # On the same owned database after gate O: legacy CLI refusal and byte-exact current raw reads
    # (its own server, serve-standby).
    compat_started = time.monotonic()
    compat = subprocess.run(['bash', 'chronicle/scripts/test-raw-compat.sh'], env=dict(os.environ, CHRONICLE_CLI=str(CLI)), stdin=subprocess.DEVNULL,
                            capture_output=True, text=True, timeout=1800)
    print(compat.stdout, compat.stderr[-4000:], sep='\n', flush=True)
    compat_checks = sum(1 for line in compat.stdout.splitlines() if line.startswith('ok -'))
    check(f'E: test-raw-compat.sh passes ({compat_checks} checks, {time.monotonic() - compat_started:.1f} s)', compat.returncode == 0 and compat_checks > 0,
          compat.returncode)
    return dict(gateO=passed[-1], rawCompatChecks=compat_checks, wallSeconds=round(time.monotonic() - started, 1))


def run_g(root):
    """G (spec §9): the 1 GiB session grows by 20 appends of +0.5 % through the collector's append path (with L2 each pass 1
    incremental over the delta; collector CPU per append); then a same-length in-place edit of a line in the middle of the
    file plus an append: the next upload is a replacement (L2 design (A): diagnostic `source-prefix-changed`) and the
    archive equals the file, the edited message included."""
    h = Harness(root, 'G')
    grow = Fixture(h.collector.sessions('--acc-g--') / 'grow.jsonl', 'acc-g-grow')
    started = time.monotonic()
    grow.write(int(1_000_000_000 * SCALE), RARE)
    note(f'fixture grow {json.dumps(grow.summary())} in {time.monotonic() - started:.1f} s')
    h.start('G-S2')
    upload_started = time.monotonic()
    with Phase('G1 replacement upload of the 1 GB session'):
        h.uploaded('G1', h.collector.once('G1 replacement'), 1, 1)
        session, head = h.stored('G1', grow, 1, False)
    upload = time.monotonic() - upload_started
    check(f'G1: the initial replacement upload took {upload / 60:.1f} min, within {G_UPLOAD_BUDGET_S / 60:.0f} min', upload <= G_UPLOAD_BUDGET_S,
          dict(seconds=round(upload, 1)), defer=True)
    growth_started, appends, incremental = time.monotonic(), [], True
    with Phase(f'G2 {GROWTH_APPENDS} appends of +{GROWTH_PERCENT} %'):
        step = int(1_000_000_000 * SCALE * GROWTH_PERCENT / 100)
        for k in range(1, GROWTH_APPENDS + 1):
            previous = head
            grow.write(step)
            h.uploaded(f'G2.{k}', h.collector.once(f'G2.{k} append'), 1, 0)
            _, head = h.stored(f'G2.{k}', grow, previous['revision'] + 1, True, previous)
            run = collectors[-1]
            last = h.incremental(f'G2.{k}', grow, step) if incremental else None
            incremental = incremental and last is not None
            appends.append(dict(revision=head['revision'], rawBytes=head['rawBytes'], parts=head['upload']['parts'], collectorCpuSeconds=run['cpuSeconds'],
                                collectorWallSeconds=run['wallSeconds'], lastPass=last))
    cpus = sorted(a['collectorCpuSeconds'] for a in appends)
    note(f'G2: collector CPU per append of {step:,} bytes: min {cpus[0]} s, median {cpus[len(cpus) // 2]} s, max {cpus[-1]} s')
    with Phase('G3 same-length edit of a line in the middle of the file, then an append'):
        edited = grow.messages // 2
        offset = grow.edit(edited)
        note(f'G3: message {edited} edited in place at byte {offset:,} of {grow.bytes:,}')
        grow.write(step)
        h.uploaded('G3', h.collector.once('G3 edit and append'), 1, 1)
        _, head = h.stored('G3', grow, head['revision'] + 1, False, head)
        page, elapsed = h.reader().result('messages', session, '--revision', str(head['revision']), '--offset', str(edited), '--limit', '1')
        check(f'G3: the archive\'s message {edited:,} is the edited text ({elapsed:.2f} s)', page['messages'] == [grow.message(edited)],
              dict(got=page['messages'][0]['text'][:200] if page['messages'] else None))
        if not incremental:
            skip('G3: the replacement reports source-prefix-changed once', 'the collector reports no lastPass (unit C1 not in this binary)')
        else:
            prefix = h.collector.diagnostics('source-prefix-changed', grow)
            check(f'G3: the collector reports source-prefix-changed once for the file ({len(prefix)})', len(prefix) == 1, prefix)
            last = h.collector.last_pass(grow)
            check(f'G3: the file\'s lastPass is a full pass for source-prefix-changed ({json.dumps(last)})',
                  last['kind'] == 'full' and last['reason'] == 'source-prefix-changed', last)
    growth = time.monotonic() - growth_started
    check(f'G: the growth and the edit took {growth / 60:.1f} min, within {GROWTH_BUDGET_S / 60:.0f} min', growth <= GROWTH_BUDGET_S,
          dict(seconds=round(growth, 1)), defer=True)
    s2 = h.stop()
    h.stub.stop()
    return dict(fixture=grow.summary(), appends=appends, editedMessage=edited, editOffset=offset, head=head, uploadSeconds=round(upload, 1), growthSeconds=round(growth, 1),
                servers=[s2])


class Space:
    """The run's embedding space as leg H's own statements take it: its `id`, the stored `form` of its vectors (FORMS;
    StoredVector.scala), and what the statements take from that form. `index`: the vector index that a leg of the form
    scans (of `piece` the index over the search rows of the space's dimensions, of `text` the space's own). `cast`:
    the type to which a statement casts the query's vector (`vector`, or the stored type of a `text` space). `tables`:
    whose writes an append's accounting reads (the generation tables, and for `text` the space's vector table, its
    reference table and the queue of the keys to erase). `vectors`, `references`, `queue`: those three relations of a
    `text` space (text_relations; None for `piece`, which has none). `names` fills the statements' templates."""
    def __init__(self, form, identifier):
        assert form in FORMS, form
        relations = text_relations(identifier)
        self.form, self.id = form, identifier
        self.vectors, self.references, self.queue = (relations['vectors'], relations['references'], 'ch_text_erasures') if form == 'text' else (None, None, None)
        self.index = {'piece': f'ch_search_hnsw_d{DIMENSIONS}', 'text': relations['index']}[form]
        self.cast = {'piece': 'vector', 'text': f'halfvec({DIMENSIONS})'}[form]
        self.tables = GENERATION_TABLES + {'piece': (), 'text': (self.vectors, self.references, self.queue)}[form]
        self.names = dict(vectors=self.vectors, references=self.references, index=self.index, cast=self.cast, dimensions=DIMENSIONS)

    def queued(self):
        """The rows of the queue of the keys to erase that are of the space (a space of the form `text`)."""
        return int(one(f"SELECT count(*) FROM {self.queue} WHERE space=:'arg0'", self.id))


# The words of leg H's checks that are of the stored form: what an exact leg is over, and the writes that an append's
# accounting sums.
EXACT_LEG_WORDS = {'piece': 'original-vector leg over every visible row', 'text': 'stored-vector leg over every visible piece'}
ACCOUNTED_WRITES = {'piece': 'generation table writes', 'text': 'table writes (the generation tables, the space\'s two tables and the queue)'}


# H (1): the session's visible indexed rows per kind, from the published generation's segment rows valid at its version
# (GenerationRows.members); each row's text without the identifiers that legitimately differ between publications of
# the same content, excluded by name (STORED_EXCLUDED, listed in the report); per kind the count and the MD5 over the
# rows' MD5s in key order.
STORED_EXCLUDED = ('ch_chunks.id', 'ch_chunks.generation', "ch_chunks.value->'id'", 'ch_problem_pieces.generation', 'ch_problem_pieces.chunk_id',
                   'ch_search_chunks.id', 'ch_search_chunks.generation', 'ch_search_chunks.revision (the revision of the publication that wrote the row: '
                   'a row kept from an earlier version keeps its own; readers take the published revision)', 'ch_problem_passages.generation',
                   'ch_problem_passages.id', "ch_problem_passages.value->'id'", 'ch_problem_spans.generation', 'ch_problem_spans.passage_id',
                   'ch_context_spans.generation', 'ch_lineage_tags.lineage', 'ch_lineage_segments (which origin holds a row)')
STORED_HELD = """WITH g AS (SELECT gg.id, gg.lineage, gg.lineage_version AS v FROM ch_sources s JOIN ch_generations gg ON gg.id=s.published WHERE s.id=:'arg0'),
  held AS (SELECT m.kind, m.origin, m.lo_major, m.lo, m.hi_major, m.hi FROM g JOIN ch_lineage_segments m ON m.lineage=g.lineage AND m.since<=g.v AND (m.until IS NULL OR m.until>g.v))"""
# A piece's fields: compared ones, and the excluded search-row revision, digested separately to show which differ. Not
# among them: the old `document` columns of the chunk and of the search row, which no publication writes any more
# (NULL; word-search specification R24). By the stored form of the space (Space). `piece`: the vector is in the
# chunk's row and in the search row, and both are compared. `text`: neither row holds one (asserted of every row:
# references), and a piece's vector is its owner's text's, reached through the piece's reference
# (StoredVector.Text.referred): the reference's owner and key and the stored 2-byte vector are compared, by content.
PIECE_FIELDS = {
    'piece': {'chunk.value': "(c.value - 'id')::text", 'chunk.embedding': 'c.embedding::text',
              'link.passage_ordinal': 'p.passage_ordinal::text', 'link.piece_ordinal': 'p.piece_ordinal::text', 'search.session_id': 'sc.session_id::text',
              'search.profile': 'sc.profile', 'search.ordinal': 'sc.ordinal::text', 'search.embedding': 'sc.embedding::text'},
    'text': {'chunk.value': "(c.value - 'id')::text",
             'link.passage_ordinal': 'p.passage_ordinal::text', 'link.piece_ordinal': 'p.piece_ordinal::text', 'search.session_id': 'sc.session_id::text',
             'search.profile': 'sc.profile', 'search.ordinal': 'sc.ordinal::text',
             'reference.owner': 'r.owner', 'reference.text_key': "encode(r.text_key, 'hex')", 'vector.embedding': 'x.embedding::text'}}
PIECE_EXCLUDED_FIELDS = {'search.revision (excluded)': 'sc.revision::text'}
PIECE_SOURCE = {
    'piece': """held m JOIN ch_chunks c ON m.kind='piece' AND c.generation=m.origin AND c.ordinal>=m.lo AND c.ordinal<m.hi
                 LEFT JOIN ch_problem_pieces p ON p.generation=c.generation AND p.chunk_id=c.id LEFT JOIN ch_search_chunks sc ON sc.id=c.id""",
    'text': """held m JOIN ch_chunks c ON m.kind='piece' AND c.generation=m.origin AND c.ordinal>=m.lo AND c.ordinal<m.hi
                 LEFT JOIN ch_problem_pieces p ON p.generation=c.generation AND p.chunk_id=c.id LEFT JOIN ch_search_chunks sc ON sc.id=c.id
                 LEFT JOIN %(references)s r ON r.chunk=c.id LEFT JOIN %(vectors)s x ON x.owner=r.owner AND x.text_key=r.text_key"""}
# What the stored content's pieces are made of, in the words of the comparison's check.
PIECE_PARTS = {'piece': 'chunk, link and search row', 'text': 'chunk, link, search row, reference and stored vector'}
STORED_ROWS = {
    'passage': ("pp.ordinal", "concat_ws('|', pp.ordinal, pp.initial_summary, (pp.value - 'id')::text, pp.span_count)",
                "held m JOIN ch_problem_passages pp ON m.kind='passage' AND pp.generation=m.origin AND pp.ordinal>=m.lo AND pp.ordinal<m.hi"),
    'span': ("pp.ordinal, ps.ordinal", "concat_ws('|', pp.ordinal, ps.ordinal, ps.message_id, ps.message_position, ps.start_byte, ps.end_byte)",
             """held m JOIN ch_problem_spans ps ON m.kind='span' AND ps.generation=m.origin JOIN ch_problem_passages pp ON pp.generation=ps.generation AND pp.id=ps.passage_id
                AND (pp.ordinal, ps.ordinal)>=(m.lo_major, m.lo) AND (pp.ordinal, ps.ordinal)<(m.hi_major, m.hi)"""),
    'context': ("cs.ordinal", "concat_ws('|', cs.ordinal, cs.message_id, cs.message_position, cs.start_byte, cs.end_byte)",
                "held m JOIN ch_context_spans cs ON m.kind='context' AND cs.generation=m.origin AND cs.ordinal>=m.lo AND cs.ordinal<m.hi"),
}


def stored_content(session, space):
    """Count and digest per kind of the session's visible indexed rows — pieces (the compared fields of their chunk, link
    and search row, and in a space of the form `text` of their reference and its vector: PIECE_FIELDS; one row MD5 each;
    every field also digested on its own, the excluded search-row revision included, to name what differs), passages,
    spans, Context spans — and of the lineage's tag counts; and each piece's row MD5 by ordinal (to name the first
    differing pieces). `compared` holds the digests the comparison uses."""
    assert one("SELECT gg.lineage_version IS NOT NULL FROM ch_sources s JOIN ch_generations gg ON gg.id=s.published WHERE s.id=:'arg0'", session) == 't'
    fields = {**PIECE_FIELDS[space.form], **PIECE_EXCLUDED_FIELDS}
    piece_source = PIECE_SOURCE[space.form] % space.names
    piece_text = "concat_ws('|', c.ordinal, " + ', '.join(f"coalesce({expression}, '-')" for expression in PIECE_FIELDS[space.form].values()) + ")"
    row = one(f"{STORED_HELD} SELECT count(*), md5(coalesce(string_agg(md5({piece_text}), '' ORDER BY c.ordinal), '')), "
              + ', '.join(f"md5(coalesce(string_agg(md5(coalesce({expression}, '-')), '' ORDER BY c.ordinal), ''))" for expression in fields.values())
              + f" FROM {piece_source}", session)
    compared = {'piece': dict(rows=int(row[0]), md5=row[1])}
    piece_fields = dict(zip(fields, row[2:]))
    for kind, (order, text, source) in STORED_ROWS.items():
        count, digest = one(f"{STORED_HELD} SELECT count(*), md5(coalesce(string_agg(md5({text}), '' ORDER BY {order}), '')) FROM {source}", session)
        compared[kind] = dict(rows=int(count), md5=digest)
    count, digest = one("SELECT count(*), md5(coalesce(string_agg(md5(concat_ws('|', t.tag, t.pieces)), '' ORDER BY t.tag), '')) FROM ch_sources s "
                        "JOIN ch_generations g ON g.id=s.published JOIN ch_lineage_tags t ON t.lineage=g.lineage WHERE s.id=:'arg0'", session)
    compared['tags'] = dict(rows=int(count), md5=digest)
    pieces = {int(ordinal): md5 for ordinal, md5 in sql(f"{STORED_HELD} SELECT c.ordinal, md5({piece_text}) FROM {piece_source} ORDER BY c.ordinal", session)}
    return dict(compared=compared, pieceFields=piece_fields), pieces


# Of a space of the form `text`, the rows of its own index, which are the rows of its vector table (an entry of the
# index is an owner's text): all of them; the distinct ones that a visible piece of the session refers to; those that
# no reference names (a maintenance pass erases them: TextVectorErasure); the table's dead tuples; and beside them
# the rows of the reference table and of the queue for the space (:'arg1').
INDEX_ROWS_TEXT = STORED_HELD + """ SELECT (SELECT count(*) FROM %(vectors)s),
  (SELECT count(DISTINCT (r.owner, r.text_key)) FROM held m JOIN ch_chunks c ON m.kind='piece' AND c.generation=m.origin AND c.ordinal>=m.lo AND c.ordinal<m.hi
     JOIN %(references)s r ON r.chunk=c.id),
  (SELECT count(*) FROM %(vectors)s x WHERE NOT EXISTS(SELECT 1 FROM %(references)s r WHERE r.owner=x.owner AND r.text_key=x.text_key)),
  (SELECT n_dead_tup FROM pg_stat_user_tables WHERE relname='%(vectors)s'), (SELECT count(*) FROM %(references)s),
  (SELECT count(*) FROM ch_text_erasures WHERE space=:'arg1')"""


def index_rows(session, space):
    """The rows of the vector index that no reader of the session sees. Of the form `piece`, of the index over the search
    rows: live search rows that are not pieces of the published generation, and dead tuples of the table (deleted, not
    yet vacuumed; the HNSW still holds their entries). Of the form `text`, of the space's own index, whose rows are its
    vector table's (INDEX_ROWS_TEXT): `live` vector rows, those that a `visible` piece refers to, their difference,
    those `withoutReference`, the table's dead tuples; and the `references` and the `queued` keys of the space."""
    if space.form == 'text':
        live, visible, unreferenced, dead, referring, queued = (int(value) for value in one(INDEX_ROWS_TEXT % space.names, session, space.id))
        return dict(live=live, visible=visible, invisibleLive=live - visible, withoutReference=unreferenced, deadTuples=dead, references=referring, queued=queued)
    live = int(one("SELECT count(*) FROM ch_search_chunks WHERE session_id=:'arg0'", session))
    visible = int(one("SELECT l.pieces FROM ch_sources s JOIN ch_generation_lineage l ON l.generation=s.published WHERE s.id=:'arg0'", session))
    dead = int(one("SELECT n_dead_tup FROM pg_stat_user_tables WHERE relname='ch_search_chunks'"))
    return dict(live=live, visible=visible, invisibleLive=live - visible, deadTuples=dead)


def stub_vector(text):
    """The stub's embedding of a text (STUB `vector`, which drops the space's prefix): its components, 8-byte floats, by
    the stub's own arithmetic. The server reads these numbers from the stub's JSON as they are."""
    out, i = [], 0
    while len(out) < DIMENSIONS:
        out.extend(v / 2**31 - 1.0 for v in struct.unpack('>8I', hashlib.sha256(f'{i}:{text}'.encode()).digest()))
        i += 1
    out = out[:DIMENSIONS]
    norm = math.sqrt(sum(v * v for v in out))
    return [v / norm for v in out]


def half(value):
    """`value` as a space of the form `text` stores a component (StoredVector.half): rounded to the nearest 4-byte float,
    and that to the nearest 2-byte float, ties to the even one at each step."""
    return struct.unpack('<e', struct.pack('<e', struct.unpack('<f', struct.pack('<f', value))[0]))[0]


def unit(values):
    """The one conversion of a space of the form `text`, of a vector that it stores and of a query's vector
    (StoredVector.Text.unit; the specification's SV.R15 and its amendment A14): scaled to unit length in 8-byte floats,
    then each component rounded as the stored type rounds (half). Step for step the server's arithmetic: the squares
    are added one after another in the vector's order (Python's `sum` adds floats with a correction that the server's
    sum does not make), the square root of that sum divides each component."""
    total = 0.0
    for value in values:
        total += value * value
    norm = math.sqrt(total)
    return [half(value / norm) for value in values]


def vector_text(values):
    """A vector as a statement is given it: `[v1,...]`, each number by its shortest text that reads back as itself."""
    return '[' + ','.join(repr(value) for value in values) + ']'


def query_vector(text, space):
    """A query's vector as the server sends it to the database for a space of the stored form: of `piece` the stub's
    floats as they are (the statements cast them to `vector`); of `text` their conversion (unit), which the statements
    cast to the space's stored type (PostgresSearch.queryVector)."""
    values = stub_vector(text)
    return vector_text(unit(values) if space.form == 'text' else values)


def conversion_probes(session, space, probes):
    """For `probes` pieces of the session's published generation, at ordinals spread from its first to its last: whether
    the vector that the space stores for the piece's text (the row of the vector table that the piece's reference
    names) equals this harness's conversion of the stub's vector of that text (vector_text of unit of stub_vector),
    compared by PostgreSQL as two values of the stored type. (ordinal, equal) for each: the check of the conversion
    that query_vector makes of a query's vector, by the same function, before the exact statements rely on it."""
    rows = sql("WITH g AS (SELECT s.published AS id, l.pieces FROM ch_sources s JOIN ch_generation_lineage l ON l.generation=s.published WHERE s.id=:'arg0') "
               "SELECT c.ordinal, c.id, encode(convert_to(c.value->>'text', 'UTF8'), 'hex') FROM g JOIN ch_chunks c ON c.generation=g.id "
               "WHERE c.ordinal IN (SELECT (g.pieces - 1) * k / (:'arg1'::int - 1) FROM generate_series(0, :'arg1'::int - 1) k) ORDER BY c.ordinal", session, probes)
    return [(int(ordinal), one(f"SELECT x.embedding = :'arg1'::{space.cast} FROM {space.references} r JOIN {space.vectors} x ON x.owner=r.owner AND x.text_key=r.text_key "
                               "WHERE r.chunk=:'arg0'", chunk, vector_text(unit(stub_vector(bytes.fromhex(text).decode())))) == 't') for ordinal, chunk, text in rows]


# The exact answer of the session's published head (H (2)): the production reranking (CandidateSql.rerankCtes with
# SearchPolicy.tieBreak: session_id, ordinal, id) over an exact vector leg — every visible row (the published
# generation's own rows and the retained origins' rows inside its piece segments, as GenerationRows.publishedInfo; one
# owner, no filters, one profile) ordered by the ORIGINAL-vector distance with the tie-break, LIMIT candidatesPerLeg — and,
# for hybrid, the production lexical leg (the piece's word list @@ websearch_to_tsquery, ts_rank_cd DESC, tie-break,
# LIMIT) in a UNION. A row's `document` is its word list (ch_search_words, by id), and :'arg2' is the query as the product
# rewrites it (websearch_rewrite). That join leaves out a search row that has no word list, in both forms and for the
# semantic answers too: the leg holds at each head, before these statements, that the head has none (provenance's
# `withWordList`; run_h, measure), so that "every visible row" is every visible piece.
# The visible rows with their vectors, and the distance, are of the stored form of the space (EXACT_VISIBLE, Space.cast).
# `piece`: the rows that hold a vector of the space's dimensions, by the vector in the row, against the query's vector
# as it was given. `text`: a row holds none; each row is joined to its piece's reference and, by the reference's owner
# and key, to the stored 2-byte vector of the piece's text (StoredVector.Text.referred; a row without a reference is
# not in the set), and every distance is between that stored vector and the query's vector as the server converts it
# (query_vector; StoredVector.Text.distance and .exact, CandidateSql.rerankCtes with the space's stored type).
# Run with index scans off in its own transaction, so neither leg can use the HNSW index of the form (Space.index).
EXACT_VISIBLE = {
    'piece': """SELECT sc.id, sc.session_id, sc.ordinal, w.words AS document, sc.embedding FROM ch_search_chunks sc JOIN ch_search_words w ON w.id=sc.id JOIN held m ON sc.generation=m.origin
              AND sc.ordinal>=m.lo AND sc.ordinal<m.hi WHERE sc.session_id=:'arg0' AND vector_dims(sc.embedding)=%(dimensions)d""",
    'text': """SELECT sc.id, sc.session_id, sc.ordinal, w.words AS document, x.embedding FROM ch_search_chunks sc JOIN ch_search_words w ON w.id=sc.id JOIN held m ON sc.generation=m.origin
              AND sc.ordinal>=m.lo AND sc.ordinal<m.hi JOIN %(references)s r ON r.chunk=sc.id JOIN %(vectors)s x ON x.owner=r.owner AND x.text_key=r.text_key
              WHERE sc.session_id=:'arg0'"""}
EXACT_SQL = """WITH g AS (SELECT gg.id, gg.lineage, gg.lineage_version AS v FROM ch_sources s JOIN ch_generations gg ON gg.id=s.published WHERE s.id=:'arg0'),
  held AS (SELECT m.origin, m.lo, m.hi FROM g JOIN ch_lineage_segments m ON m.kind='piece' AND m.lineage=g.lineage AND m.since<=g.v AND (m.until IS NULL OR m.until>g.v)),
  visible AS (%(visible)s),
  ann AS MATERIALIZED (SELECT * FROM visible ORDER BY embedding <=> :'arg1'::%(cast)s, session_id, ordinal, id LIMIT %(limit)d),
  %(legs)s
  ranked AS (SELECT *, CASE WHEN document @@ websearch_to_tsquery('english', :'arg2') THEN ts_rank_cd(document, websearch_to_tsquery('english', :'arg2')) ELSE 0 END AS lex,
             embedding <=> :'arg1'::%(cast)s AS distance FROM candidates),
  ranked2 AS (SELECT *, row_number() OVER (ORDER BY lex DESC, session_id, ordinal, id) AS lr, row_number() OVER (ORDER BY distance, session_id, ordinal, id) AS vr FROM ranked),
  scored AS (SELECT *, %(score)s AS score FROM ranked2)
%(select)s"""
# The exact answer's best rows; the exact scores of given pieces (an ANN answer's) in the same candidate universe, with the
# same rank tie-breaks (none when a piece is outside it).
EXACT_SELECT_TOP = "SELECT ordinal, score, distance, lex FROM scored ORDER BY score DESC, session_id, ordinal, id LIMIT %(top)d"
EXACT_SELECT_PIECES = "SELECT ordinal, score, distance, lex FROM scored WHERE ordinal = ANY(string_to_array(:'arg3', ',')::int[])"
EXACT_LEGS = {'semantic': "candidates AS (SELECT * FROM ann),",
              'hybrid': """lexical AS MATERIALIZED (SELECT * FROM visible WHERE document @@ websearch_to_tsquery('english', :'arg2')
                           ORDER BY ts_rank_cd(document, websearch_to_tsquery('english', :'arg2')) DESC, session_id, ordinal, id LIMIT %(limit)d),
                           candidates AS (SELECT * FROM ann UNION SELECT * FROM lexical),"""}
EXACT_SCORES = {'semantic': '1.0-distance', 'hybrid': '(CASE WHEN lex>0 THEN 1.0/(%(k)d+lr) ELSE 0 END)+1.0/(%(k)d+vr)'}
EXACT_TOP, CANDIDATES_PER_LEG, RECIPROCAL_RANK_CONSTANT = 5, 1000, 60  # CandidatePolicy.candidatesPerLeg / reciprocalRankConstant


def websearch_rewrite(text):
    """A query text as the product rewrites it before PostgreSQL reads it (WordRule.websearch), in the harness's own
    lines: the items are quoted phrases and runs of characters that are neither a quote nor one of the six characters
    that separate items; a run that is `or` in any case is the operator; of any other run the leading dashes stay and the
    rest becomes its words between quotes; a phrase becomes its words between quotes. A word is a run of letters and
    digits of the lower-cased text, by Python's classes: the product's on the ASCII texts this harness generates."""
    separators, out, i = '\t\n\x0b\x0c\r ', [], 0

    def words(part):
        return '"' + ' '.join(''.join(ch if ch.isalpha() or ch.isdecimal() else ' ' for ch in part.lower()).split()) + '"'
    while i < len(text):
        if text[i] in separators:
            i += 1
        elif text[i] == '"':
            j = text.find('"', i + 1)
            j = len(text) if j < 0 else j
            out.append(words(text[i + 1:j]))
            i = j + 1
        else:
            j = i
            while j < len(text) and text[j] not in separators and text[j] != '"':
                j += 1
            run, i = text[i:j], j
            rest = run.lstrip('-')
            out.append('or' if run in ('or', 'Or', 'oR', 'OR') else run[:len(run) - len(rest)] + (words(rest) if rest else ''))
    return ' '.join(out)


def exact_answer(session, mode, query, vector, space, pieces=None):
    """The EXACT_TOP best rows (ordinal, score, distance, lex) of the exact answer (EXACT_SQL), index scans off; with
    `pieces` (ordinals) instead the rows of those pieces in the exact candidate universe (absent when outside it)."""
    select = EXACT_SELECT_TOP % dict(top=EXACT_TOP) if pieces is None else EXACT_SELECT_PIECES
    statement = EXACT_SQL % dict(visible=EXACT_VISIBLE[space.form] % space.names, cast=space.cast, limit=CANDIDATES_PER_LEG,
                                 legs=EXACT_LEGS[mode] % dict(limit=CANDIDATES_PER_LEG), score=EXACT_SCORES[mode] % dict(k=RECIPROCAL_RANK_CONSTANT), select=select)
    counter = HNSW_XACT_SCANS % space.names
    rows, scans = scanned(sql(f"BEGIN; SET LOCAL enable_indexscan = off; SET LOCAL enable_indexonlyscan = off; {counter}; {statement}; {counter}; COMMIT",
                              session, vector, websearch_rewrite(query), ','.join(str(ordinal) for ordinal in pieces or [-1])))
    assert scans == 0, f'the exact answer scanned the HNSW index ({scans})'
    return [dict(ordinal=int(o), score=float(sc), distance=float(d), lex=float(lx)) for o, sc, d, lx in rows]


# The stored vector of the search row `sc`, and the joins that reach it, by the stored form of the space: the row's own
# vector, or the vector of its text through its piece's reference (StoredVector.Text.referred).
ANSWER_VECTOR = {'piece': ('sc.embedding', ''),
                 'text': ('x.embedding', ' JOIN %(references)s r ON r.chunk=sc.id JOIN %(vectors)s x ON x.owner=r.owner AND x.text_key=r.text_key')}


def answer_chunk(session, answer, vector, query, space):
    """The best chunk of the session in a product search answer (its first hit's first chunk), with its content identity
    (the piece ordinal) and its exact distance and lexical rank to the query."""
    hit = next((h for h in answer.get('hits', []) if h['chunks'] and h['chunks'][0]['sessionId'] == session), None)
    if hit is None:
        return None
    embedding, joins = ANSWER_VECTOR[space.form]
    row = one(f"SELECT sc.ordinal, {embedding} <=> :'arg1'::{space.cast}, CASE WHEN w.words @@ websearch_to_tsquery('english', :'arg2') "
              "THEN ts_rank_cd(w.words, websearch_to_tsquery('english', :'arg2')) ELSE 0 END FROM ch_search_chunks sc JOIN ch_search_words w ON w.id=sc.id"
              f"{joins % space.names} WHERE sc.id=:'arg0'", hit['chunks'][0]['id'], vector, websearch_rewrite(query))
    return dict(ordinal=int(row[0]), distance=float(row[1]), lex=float(row[2]), score=hit['chunks'][0]['score'])


# H (3), the ANN leg itself: the product's vector-leg statement (Search.scala LegPass.Index) mirrored — the rows that are
# pieces of the reader's visible published sessions (GenerationRows.publishedInfo, Database.visible for reader alice, no
# filters; the profile predicate as the visible rows' one profile: ANN_LEG_VISIBLE), LIMIT candidatesPerLeg — under
# SearchPolicy.configure and SemanticLeg's first-pass budget, which do not depend on the stored form, the HNSW index
# enabled; and the exact leg (EXACT_SQL's `ann`: original-vector distance over every visible row, production tie-break).
# The hybrid's semantic leg is the same statement with the same query vector, so each query's leg is measured once.
# The leg is of the stored form of the space (ANN_LEG_SQL). `piece`: the search rows that hold a vector of the space's
# dimensions, ordered by CandidateSql.annDistance (normalized halfvec), through the index over the search rows; beside
# each row its original-vector distance. `text` (StoredVector.Text.nearest): the entries of the space's vector table
# nearest first to the query's converted vector (query_vector), through the space's own index, an entry being one
# owner's text; each gives the search rows of the pieces that refer to it, by owner and key, and pass the same
# predicate, in the tie-break's order; the limit counts pieces; beside each row the distance that such a leg gives out
# (StoredVector.Text.output: the stored vector's distance to the query's, `+ 0`).
ANN_LEG_SETTINGS = ("SET LOCAL hnsw.iterative_scan = strict_order", "SET LOCAL hnsw.ef_search = 1000", "SET LOCAL hnsw.max_scan_tuples = 200000",
                    "SET LOCAL hnsw.scan_mem_multiplier = 4")  # CandidateSql.configureStatements; SemanticLegBudget.production first pass 200,000
ANN_LEG_VISIBLE = """(SELECT true FROM ch_sources s CROSS JOIN LATERAL(
      SELECT own.metadata FROM ch_revision_info own WHERE s.published=ch.generation AND own.session_id=s.id AND own.revision=ch.revision
      UNION ALL SELECT held.metadata FROM ch_generations p JOIN ch_revision_info held ON held.session_id=s.id AND held.revision=p.revision
        WHERE p.id=s.published AND s.published<>ch.generation AND (s.published=ch.generation OR (SELECT true FROM ch_lineage_segments held_m
          WHERE held_m.lineage=p.lineage AND held_m.origin=ch.generation AND held_m.since<=p.lineage_version AND (held_m.until IS NULL OR held_m.until>p.lineage_version)
          AND held_m.kind='piece' AND ch.ordinal>=held_m.lo AND ch.ordinal<held_m.hi LIMIT 1))) r
    WHERE s.id=ch.session_id AND EXISTS(SELECT 1 FROM ch_users ou WHERE ou.id=s.owner AND ou.enabled) AND EXISTS(SELECT 1 FROM ch_users ru WHERE ru.id='alice' AND ru.enabled)
      AND (s.owner='alice' OR EXISTS(SELECT 1 FROM ch_members a JOIN ch_members b ON a.group_id=b.group_id WHERE a.user_id='alice' AND b.user_id=s.owner)) AND NOT s.tombstone OFFSET 0)"""
ANN_LEG_SQL = {
    'piece': """SELECT ch.ordinal, ch.embedding <=> :'arg1'::vector FROM ch_search_chunks ch
  WHERE vector_dims(ch.embedding)=%(dimensions)d AND ch.profile=:'arg2' AND %(visible)s
  ORDER BY l2_normalize(ch.embedding)::halfvec(%(dimensions)d) <=> l2_normalize(:'arg1'::vector)::halfvec(%(dimensions)d) LIMIT %(limit)d""",
    'text': """SELECT ch.ordinal, (v.embedding <=> :'arg1'::%(cast)s) + 0 FROM %(vectors)s v CROSS JOIN LATERAL(
    SELECT ch.* FROM %(references)s r JOIN ch_search_chunks ch ON ch.id=r.chunk
    WHERE r.owner=v.owner AND r.text_key=v.text_key AND ch.profile=:'arg2' AND %(visible)s
    ORDER BY ch.session_id, ch.ordinal, ch.id OFFSET 0) ch
  ORDER BY v.embedding <=> :'arg1'::%(cast)s LIMIT %(limit)d"""}
RECALL_KS = (10, 100, 1000)


# The scans of the HNSW index of the stored form (Space.index) in the asking transaction.
HNSW_XACT_SCANS = "SELECT 'hnsw-scans', pg_stat_get_xact_numscans('%(index)s'::regclass)"


def scanned(rows):
    """Split a statement's rows from the HNSW index's scan counts of its own transaction read before and after it
    (pg_stat_get_xact_numscans: the transaction's own counter, no flush delay): (rows, scans during the statement)."""
    counts = [int(row[1]) for row in rows if row[0] == 'hnsw-scans']
    assert len(counts) == 2, rows[:3]
    return [row for row in rows if row[0] != 'hnsw-scans'], counts[1] - counts[0]


def ann_leg(session, vector, space):
    """The product's ANN leg (ANN_LEG_SQL under ANN_LEG_SETTINGS): ((ordinal, original-vector distance) in its order, the
    HNSW index scans of that statement); of the form `text` the distance is the stored vector's."""
    profile = one("SELECT min(profile) FROM ch_search_chunks WHERE session_id=:'arg0' HAVING count(DISTINCT profile)=1", session)
    statement, counter = ANN_LEG_SQL[space.form] % dict(space.names, limit=CANDIDATES_PER_LEG, visible=ANN_LEG_VISIBLE), HNSW_XACT_SCANS % space.names
    rows, scans = scanned(sql('BEGIN; ' + '; '.join(ANN_LEG_SETTINGS) + f'; {counter}; {statement}; {counter}; COMMIT', session, vector, profile))
    return [(int(o), float(d)) for o, d in rows], scans


def exact_leg(session, vector, space):
    """The exact leg (EXACT_SQL's `ann`, index scans off): (ordinal, original-vector distance) in exact order; of the form
    `text` the distance is the stored vector's."""
    statement = EXACT_SQL % dict(visible=EXACT_VISIBLE[space.form] % space.names, cast=space.cast, limit=CANDIDATES_PER_LEG, legs='', score='', select='')
    statement = (statement[:statement.index('  ranked AS')].rstrip().rstrip(',')
                 + f" SELECT ordinal, embedding <=> :'arg1'::{space.cast} FROM ann ORDER BY embedding <=> :'arg1'::{space.cast}, session_id, ordinal, id")
    counter = HNSW_XACT_SCANS % space.names
    rows, scans = scanned(sql(f"BEGIN; SET LOCAL enable_indexscan = off; SET LOCAL enable_indexonlyscan = off; {counter}; {statement}; {counter}; COMMIT", session, vector))
    assert scans == 0, f'the exact leg scanned the HNSW index ({scans})'
    return [(int(o), float(d)) for o, d in rows]


def at_least(a, b):
    """Whether the ratio a = (credits, of) is at least b, by cross-multiplication (no rounding)."""
    return a[0] * b[1] >= b[0] * a[1]


def leg_recall(ann, exact, k):
    """(credits, denominator) of recall@k of an ANN leg against the exact leg: each distinct piece of the ANN leg's first k
    counts once when it is in the exact first k or its exact distance equals the exact k-th's (the cutoff); the denominator
    is k, or the exact list's size when smaller."""
    top = exact[:k]
    if not top:
        return 0, 0
    members, cutoff, seen, credits = {o for o, _ in top}, top[-1][1], set(), 0
    for ordinal, distance in ann[:k]:
        if ordinal in seen:
            continue
        seen.add(ordinal)
        credits += ordinal in members or distance == cutoff
    return credits, len(top)


# The labels of an ANN answer's piece that count for the recall@k (k = EXACT_TOP).
CREDITED = ('exact', 'top-k', 'cutoff tie')


def judged(chunk, exact, picked):
    """An ANN answer's best piece against the exact answer's top k (k = EXACT_TOP, `exact` holding its rows): `exact` (the
    exact best piece), `top-k` (another piece of the exact top k), `cutoff tie` (a piece outside the top k whose score in
    the exact candidate universe — production ranks with their tie-breaks: 1 - distance for semantic, the RRF score for
    hybrid — equals the k-th row's, the cutoff), `approximation` (a lower score there, or a piece outside the universe),
    `missing` (no answer). `picked`: the piece's row in the exact universe (exact_answer with pieces), or None. The first
    three count for the recall (CREDITED)."""
    if chunk is None:
        return 'missing'
    top = exact[:EXACT_TOP]
    if chunk['ordinal'] == top[0]['ordinal']:
        return 'exact'
    if chunk['ordinal'] in {row['ordinal'] for row in top}:
        return 'top-k'
    return 'cutoff tie' if picked is not None and picked['score'] == top[-1]['score'] else 'approximation'


def provenance(session):
    """From EVERY visible piece (each chunk inside a piece segment of the published head valid at its version): its search
    row must exist and carry the chunk's origin generation, ordinal and session, and the writer's revision (the published
    revision for own rows, the origin generation's for retained rows). `checked` counts the pieces passing all of it; it
    must equal the visible pieces and the published piece count, and be nonzero. `withWordList` counts the visible pieces
    whose search row has its word list (ch_search_words; migration 036 writes a list with every search row): the exact
    statements take a piece's document from that table by an inner join (EXACT_VISIBLE), so the leg holds at each head,
    before it uses them, that no visible piece is without one (run_h, measure)."""
    row = one("""WITH g AS (SELECT gg.id, gg.revision, gg.lineage, gg.lineage_version AS v, (SELECT l.pieces FROM ch_generation_lineage l WHERE l.generation=gg.id) AS pieces
                  FROM ch_sources s JOIN ch_generations gg ON gg.id=s.published WHERE s.id=:'arg0'),
        held AS (SELECT m.origin, m.lo, m.hi FROM g JOIN ch_lineage_segments m ON m.kind='piece' AND m.lineage=g.lineage AND m.since<=g.v AND (m.until IS NULL OR m.until>g.v)),
        visible AS (SELECT c.id, c.generation, c.ordinal FROM held m JOIN ch_chunks c ON c.generation=m.origin AND c.ordinal>=m.lo AND c.ordinal<m.hi)
      SELECT count(*), count(sc.id), count(*) FILTER (WHERE sc.id IS NOT NULL AND sc.generation<>v.generation),
             count(*) FILTER (WHERE sc.id IS NOT NULL AND sc.ordinal IS DISTINCT FROM v.ordinal), count(*) FILTER (WHERE sc.id IS NOT NULL AND sc.session_id<>:'arg0'),
             count(*) FILTER (WHERE v.generation=g.id), count(*) FILTER (WHERE v.generation=g.id AND sc.revision IS DISTINCT FROM g.revision),
             count(*) FILTER (WHERE v.generation<>g.id), count(*) FILTER (WHERE v.generation<>g.id AND sc.revision IS DISTINCT FROM o.revision),
             count(*) FILTER (WHERE sc.generation=v.generation AND sc.ordinal=v.ordinal AND sc.session_id=:'arg0'
                              AND sc.revision=CASE WHEN v.generation=g.id THEN g.revision ELSE o.revision END),
             max(g.pieces), count(w.id)
      FROM g CROSS JOIN visible v JOIN ch_generations o ON o.id=v.generation LEFT JOIN ch_search_chunks sc ON sc.id=v.id
        LEFT JOIN ch_search_words w ON w.id=sc.id""", session)
    keys = ['visiblePieces', 'withSearchRow', 'wrongOrigin', 'wrongOrdinal', 'wrongSession', 'own', 'ownWrongRevision', 'retained', 'retainedWrongRevision',
            'checked', 'publishedPieces', 'withWordList']
    return dict(zip(keys, (int(v) for v in row)))


def provenance_ok(value):
    return 0 < value['checked'] == value['visiblePieces'] == value['publishedPieces'] == value['withSearchRow']


# Of a space of the form `text` (the specification's SV.R3, SV.R5 and SV.R28; the unit's own suites read the same
# invariant, I1T, in TextVectorInvariant): every visible piece of the session's published head has its reference, under
# the key of its text (the SHA-256 of the text's bytes as UTF-8) and its session's owner, and the vector row that the
# reference names; and no chunk and no search row of the database, visible or not, has a vector in its row. The key
# and the owner are compared so that an absent one is a wrong one (IS DISTINCT FROM): a chunk without a text gives no
# key, and a source's owner is a column that may be NULL; a piece without a reference counts in both, beside
# `withReference`.
REFERENCES_SQL = """WITH g AS (SELECT gg.id, gg.lineage, gg.lineage_version AS v, s.owner, (SELECT l.pieces FROM ch_generation_lineage l WHERE l.generation=gg.id) AS pieces
                  FROM ch_sources s JOIN ch_generations gg ON gg.id=s.published WHERE s.id=:'arg0'),
        held AS (SELECT m.origin, m.lo, m.hi FROM g JOIN ch_lineage_segments m ON m.kind='piece' AND m.lineage=g.lineage AND m.since<=g.v AND (m.until IS NULL OR m.until>g.v)),
        visible AS (SELECT c.id, sha256(convert_to(c.value->>'text', 'UTF8')) AS key FROM held m JOIN ch_chunks c ON c.generation=m.origin AND c.ordinal>=m.lo AND c.ordinal<m.hi)
      SELECT count(*), count(r.chunk), count(*) FILTER (WHERE r.text_key IS DISTINCT FROM v.key), count(*) FILTER (WHERE r.owner IS DISTINCT FROM g.owner), count(x.text_key), max(g.pieces),
             (SELECT count(*) FROM ch_chunks WHERE embedding IS NOT NULL), (SELECT count(*) FROM ch_search_chunks WHERE embedding IS NOT NULL)
      FROM g CROSS JOIN visible v LEFT JOIN %(references)s r ON r.chunk=v.id LEFT JOIN %(vectors)s x ON x.owner=r.owner AND x.text_key=r.text_key"""


def references(session, space):
    """REFERENCES_SQL's counts for the session's published head, in a space of the form `text`."""
    keys = ['visiblePieces', 'withReference', 'wrongKey', 'wrongOwner', 'withVector', 'publishedPieces', 'chunksWithVector', 'searchRowsWithVector']
    return dict(zip(keys, (int(v) for v in one(REFERENCES_SQL % space.names, session))))


def references_ok(value):
    return (0 < value['visiblePieces'] == value['publishedPieces'] == value['withReference'] == value['withVector']
            and value['wrongKey'] == value['wrongOwner'] == value['chunksWithVector'] == value['searchRowsWithVector'] == 0)


# The server's line of a call of its erasure that erased or kept a vector or passed an owner over (PostgresMaintenance,
# eraseVectors), as logstage prints it: `text vectors erased space=space=<id> owners=counts=1 erased=counts.1=0 …`.
ERASURE_LINE = r'text vectors erased space=(?:\w+=)?%s owners=(?:[\w.]+=)?(\d+) erased=(?:[\w.]+=)?(\d+) referred=(?:[\w.]+=)?(\d+) passedOver=(?:[\w.]+=)?(\d+)'


def erasure_lines(log, space):
    """What the server's own lines in `log` (a part of its log) say of the erasure in the space: their number, and the
    sums of the vectors erased, of the keys kept because a reference names their vector, and of the owners passed
    over. For the record of an append: nothing is asserted of a line."""
    found = re.findall(ERASURE_LINE % space.id, re.sub(r'\x1b\[[0-9;]*m', '', log))
    return dict(lines=len(found), erased=sum(int(line[1]) for line in found), referred=sum(int(line[2]) for line in found), passedOver=sum(int(line[3]) for line in found))


# The session's retirements that are still to be made, read by one statement and so in one snapshot: its superseded
# lineages (ch_lineage_retirements), its replaced generations and the superseded ranges of its search rows. A root's
# switch queues, with the job's completion, the generation that it replaces and that generation's lineage
# (Database.publishProblems, PassageStorage.switchRoot); the lineage's other generations are queued only by the
# lineage's retirement (PassageStorage.retireLineageStep, which then deletes the lineage's row), in the job's own
# retirement or in a later maintenance pass. Read one table after another, or the two without the first
# (Harness.retired), the generations' can be none while a lineage still has its generations to queue.
RETIREMENTS_SQL = """SELECT (SELECT count(*) FROM ch_lineage_retirements r JOIN ch_generations g ON g.id=r.lineage WHERE g.session_id=:'arg0'),
  (SELECT count(*) FROM ch_generation_retirements r JOIN ch_generations g ON g.id=r.generation WHERE g.session_id=:'arg0'),
  (SELECT count(*) FROM ch_search_retirements WHERE session_id=:'arg0')"""


def retirements(session):
    """RETIREMENTS_SQL's counts for the session: its lineages, its generations and its ranges of search rows to retire."""
    return dict(zip(('lineages', 'generations', 'searchRanges'), (int(value) for value in one(RETIREMENTS_SQL, session))))


def preserve(label):
    """A logical dump of the chronicle database as it is now (directory format, the cluster's administrator), kept outside
    the run's directory (under the data root) for offline comparisons: never removed by the run."""
    target = (DATA_ROOT or Path(tempfile.gettempdir())) / f'preserved-{WORK[0].name}-{label}'
    started = time.monotonic()
    subprocess.run(['pg_dump', '-h', str(OWNED / 'cluster/socket'), '-p', LOCATION[1], '-d', LOCATION[2], '-Fd', '-j', '4', '-Z', '1', '-f', str(target)],
                   capture_output=True, text=True, timeout=7200, check=True)
    note(f'preserved {label}: {target} ({du(target) / 10**9:.2f} GB, {time.monotonic() - started:.0f} s)')
    return str(target)


def normalized(answers, session):
    """Answers up to ids: every UUID but the session's replaced by its rank of first appearance in the sorted dump. An
    id's number so depends on every answer given: the answers that a comparison compares are given alone."""
    ids = {}
    return json.loads(re.sub(r'[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}',
                             lambda m: m[0] if m[0] == session else ids.setdefault(m[0], f'<id{len(ids)}>'), json.dumps(answers, sort_keys=True)))


def append_bounds(revision, space):
    """The work one append's publication may do, from its addition and the parent's cut: the tail T (window K and the added
    pieces) plus the open passage B's pieces before the cut, never the prefix. Each entry (what, measured, limit); write
    deltas only when the revision has them (`writes`).
    By the stored form of the space. `piece`: the retirement clears the vector of each superseded piece, a chunk update.
    `text` (PassageStorage.writePieces, writeReferences and unserve; migration 044's trigger; TextVectorErasure): no
    chunk is updated or deleted; each piece written gets a reference, and the retirement deletes the reference of each
    superseded piece with its search row; a vector is inserted only for a text of the pieces embedded (the tail) that
    the owner had none of, and none is updated or deleted (a vector row is never updated; in this leg each superseded
    piece's text is the text of the piece that supersedes it, so no vector is left without a reference); each
    reference that goes puts its key into the queue, and the maintenance takes each off it (the leg waits for that
    before it reads the counters: run_h)."""
    tail, open_passage, cut = revision['written']['tail'], revision['parentCut']['openPassagePieces'], revision['parentCut']
    work = tail + open_passage
    bounds = [('annotation calls (added windows + window K)', revision['calls']['annotation'], revision['addedWindows'] + 1),
              ('embedding inputs (the tail\'s pieces; rewritten pieces keep their vectors)', revision['calls']['inputs'], tail),
              ('segment rows of the version (closed + inserted)', revision['segments']['closed'] + revision['segments']['inserted'], SEGMENT_WRITES_PER_SWITCH)]
    writes = revision.get('writes')
    if writes:
        def total(*names, kinds=('ins', 'upd', 'dele')):
            return sum(writes[name][kind] for name in names for kind in kinds)
        if space.form == 'piece':
            bounds += [('chunk inserts', total('ch_chunks', kinds=('ins',)), work), ('chunk updates and deletes', total('ch_chunks', kinds=('upd', 'dele')), work),
                       ('search row inserts (HNSW insertions)', total('ch_search_chunks', kinds=('ins',)), work),
                       ('search row updates and deletes (retirement)', total('ch_search_chunks', kinds=('upd', 'dele')), work)]
        else:
            bounds += [('chunk inserts', total('ch_chunks', kinds=('ins',)), work),
                       ('chunk updates and deletes (none: the retirement deletes a reference)', total('ch_chunks', kinds=('upd', 'dele')), 0),
                       ('search row inserts', total('ch_search_chunks', kinds=('ins',)), work),
                       ('search row updates and deletes (retirement)', total('ch_search_chunks', kinds=('upd', 'dele')), work),
                       ('reference inserts', total(space.references, kinds=('ins',)), work),
                       ('reference updates and deletes (retirement)', total(space.references, kinds=('upd', 'dele')), work),
                       ('vector inserts (HNSW insertions: texts of the tail\'s pieces that the owner had no vector of)', total(space.vectors, kinds=('ins',)), tail),
                       ('vector updates and deletes (none)', total(space.vectors, kinds=('upd', 'dele')), 0),
                       ('queue inserts (a key for each reference deleted)', total(space.queue, kinds=('ins',)), work),
                       ('queue updates and deletes (the keys that the maintenance took off)', total(space.queue, kinds=('upd', 'dele')), work)]
        bounds += [('piece link inserts', total('ch_problem_pieces', kinds=('ins',)), work), ('piece link updates and deletes', total('ch_problem_pieces', kinds=('upd', 'dele')), work),
                   ('segment row writes', total('ch_lineage_segments'), SEGMENT_WRITES_PER_SWITCH),
                   ('tag row writes', total('ch_lineage_tags', 'ch_lineage_tag_deltas', 'ch_generation_tags'), TAG_WRITES_PER_PIECE * work + SMALL_ROWS),
                   ('passage, span and Context span writes', total('ch_problem_passages', 'ch_problem_spans', 'ch_context_spans'), work + SMALL_ROWS)]
    return [(what, measured, limit) for what, measured, limit in bounds] + [('(prefix pieces, not a limit)', cut['firstOrdinal'], None)]


def no_growth(appends, key):
    """The medians of `key` over the first and the last third of the appends, and whether the last stays within
    GROWTH_FACTOR of the first (no growth across versions)."""
    third = max(1, len(appends) // 3)
    first, last = sorted(key(a) for a in appends[:third]), sorted(key(a) for a in appends[-third:])
    early, late = first[len(first) // 2], last[len(last) // 2]
    return dict(early=early, late=late, ok=late <= GROWTH_FACTOR * max(early, 1))


def run_h(root):
    """H (ACC3b, stage l5; the orchestrator's pass criteria): a ≥ 1 GiB session indexed (a root), then H_APPENDS appends of
    +0.5 % through the collector's incremental path, each waiting for its publication. Per revision: the rows written,
    segment rows, search rows retired, HNSW size delta, WAL of the upload and of the indexing, the lag from the upload's
    commit (the collector's return) to the switch, the publication kind, model calls and the generation tables' write
    deltas. Each append is an incremental version writing exactly the tail plus none or all of the passage open at the cut,
    every write and model call is bounded by that (append_bounds), and WAL, lag and writes do not grow over the versions.
    Then the head is republished twice as a root (RetryJob of its Complete job on another server instance with
    indexing.incrementalPublication=false: a republication from the job's accepted windows, with no annotation call;
    every piece is embedded again); the second root is the ANN baseline.
    The incremental head and both roots must have (1) equal stored content (stored_content, identifiers excluded by name),
    (2) equal exact nearest-neighbour semantic and hybrid answers (exact_answer), (4) equal lexical answers, chunk
    and passage pages and session; (3) every ANN difference is a tie or an approximation (scores shown) and the incremental
    head's ANN recall is not below the two roots'. The stub's annotations make E1X's bounded passages (a passage ends before
    about every H_PASSAGE_WINDOWS-th window; an open passage's summary changes in every window).
    In the stored form of its embedding space that the run states (UPLOAD_BOUNDS_FORM, no default; FORMS; Space), which
    the leg prepares before its first start and asserts after it (Harness.prepare, registered); the assertions are the
    same in both forms, each over that form's rows
    (docs/drafts/20261205-2200-chronicle-distinct-vectors-spec.md; its section 17, A4, owed this leg in the form `text`).
    `piece`: the space's row is planted; the write accounting (append_bounds: a chunk update for each superseded piece),
    the stored content, the exact answers and the ANN leg (stored_content, EXACT_SQL, ANN_LEG_SQL) are of vectors in
    rows and of the index over the search rows.
    `text`: nothing is planted, and the first start registers the space. A chunk and a search row hold no vector, and
    every visible piece has its reference (references); the stored content compares each piece's reference and the
    stored 2-byte vector of its text; the exact answers and the ANN leg take a piece's vector through its reference and
    the query's vector as the server converts it (query_vector, checked against stored vectors first:
    conversion_probes), the leg scanning the space's own index. The accounting has the space's two tables and the queue
    of the keys to erase beside the generation tables. The erasure is the maintenance pass's, which the server runs a
    minute after its last one ended: after each append's retirement, and before each head is measured, the leg waits
    until the queue has no key of the space, so that an append's counters hold what that append caused; no vector is
    erased, because each superseded piece's text is the text of the piece that supersedes it. The roots are published
    into the vector rows that the incremental head has (a text's vector is stored once for its owner), so the three
    heads are measured through one index; each root's window, from before its retry to the empty queue after its
    retirement, is held to no insert, no update and no delete of a vector row, as an append's is to none of the last
    two."""
    h = Harness(root, 'H')
    space = Space(FORM, h.space()[0])
    h.stub.shape(f'bounded {H_PASSAGE_WINDOWS}')
    fixture = Fixture(h.collector.sessions('--acc-h--') / 'session.jsonl', 'acc-h')
    started = time.monotonic()
    fixture.write(int(GiB * SCALE), RARE)
    note(f'fixture {json.dumps(fixture.summary())} in {time.monotonic() - started:.1f} s; stub shape {h.stub.shape_file.read_text()}; '
         f'the embedding space {space.id} in the stored form {space.form}')
    h.prepare(space.form)
    h.start('H-S2-upload', mode='serve-standby')
    h.registered('H', space.form)
    with Phase('H1 root upload'):
        h.uploaded('H1', h.collector.once('H1 root upload'), 1, 1)
        session, head = h.stored('H1', fixture, 1, False)
    uploads = h.stop()
    watch = IndexWatch(h, session, 1)  # sampled from before the workers start
    h.start('H-S2')
    with Phase('H2 root indexing'):
        root_indexing = h.indexing('H2', fixture, session, 1, watch)
        h.wait('H2 retirement', lambda: h.retired(session), period=1)
        rows = h.generation_rows(session, None)
        published = h.publications(session)
        check(f'H2: revision 1 published as a root ({rows["pieces"]:,} pieces, {rows["windows"]:,} windows, {rows["passages"]:,} passages; log {published.get(1)})',
              rows['root'] and rows['version'] == 0 and published.get(1) == ['root'], (rows, published.get(1)))
        if space.form == 'text':
            # Before any statement of the leg relies on its conversion of a query's vector.
            probes = conversion_probes(session, space, H_CONVERSION_PROBES)
            check(f'H2: the harness converts a vector as the text space stores one (scaled to unit length in 8-byte floats, each component rounded to a 2-byte '
                  f'float): for {len(probes)} pieces, at the ordinals {[ordinal for ordinal, _ in probes]}, the stored vector of the piece\'s text equals the '
                  f'conversion of the stub\'s vector of that text', len(probes) == H_CONVERSION_PROBES and all(equal for _, equal in probes), probes)
    revisions = [dict(revision=1, kind='root', **rows)]
    step = int(GiB * SCALE * H_GROWTH)
    growth_started = time.monotonic()
    for k in range(1, H_APPENDS + 1):
        number = head['revision'] + 1
        with Phase(f'H3.{k} append {k} of +{H_GROWTH:.1%} and its publication'):
            parent = one("SELECT published FROM ch_sources WHERE id=:'arg0'", session)
            writes_before = table_writes(space.tables)
            if space.form == 'text':
                queued_before, log_before = space.queued(), h.server.log_path.stat().st_size
            search_before, hnsw_before, calls_before, lsn = h.search_rows(session), hnsw_bytes(space), h.stub.counts(), wal_lsn()
            fixture.write(step, RARE_APPENDED)
            h.uploaded(f'H3.{k}', h.collector.once(f'H3.{k} append'), 1, 0)
            committed = time.monotonic()
            previous = head
            _, head = h.stored(f'H3.{k}', fixture, number, True, previous)
            h.incremental(f'H3.{k}', fixture, step)
            upload_wal, lsn = wal_since(lsn), wal_lsn()
            job = h.wait(f'H3.{k} publication', lambda: next((j for j in h.jobs(session) if j['revision'] == number and j['state'] in ('Complete', 'Failed')), None),
                         timeout=H_JOB_WAIT_S, period=1)
            lag = time.monotonic() - committed
            check(f'H3.{k}: the job of revision {number} completes and publishes at the head ({lag:.0f} s from the upload)',
                  job['state'] == 'Complete' and h.published(session) == number, job)
            h.wait(f'H3.{k} retirement', lambda: h.retired(session), period=1)
            if space.form == 'text':
                # The retirement queued the key of each reference that it deleted; a maintenance pass takes the keys off
                # the queue at its own time (a pass begins a minute after the last one ended). The counters are read
                # once the queue has no key of the space, so that this append's hold what it caused and the next
                # append's nothing of it. The wait is the harness's; the specification promises no time (SV.R20).
                h.wait(f'H3.{k} erasure', lambda: space.queued() == 0, period=1)
            writes = writes_between(writes_before, table_writes(space.tables))
            calls = {key: value - calls_before[key] for key, value in h.stub.counts().items()}
            rows = h.generation_rows(session, parent)
            kinds = h.publications(session).get(number)
            revision = dict(revision=number, kind=kinds, lagSeconds=round(lag, 1), uploadWalBytes=upload_wal, indexingWalBytes=wal_since(lsn),
                            searchRowsRetired=search_before + rows['written']['searchRows'] - h.search_rows(session), hnswBytesDelta=hnsw_bytes(space) - hnsw_before,
                            calls=calls, collectorCpuSeconds=collectors[-1]['cpuSeconds'], writes=writes, **rows)
            if space.form == 'text':
                revision.update(queued=dict(before=queued_before, after=space.queued()),
                                erasure=erasure_lines(h.server.log_path.read_bytes()[log_before:].decode(errors='replace'), space))
            revision['bounds'] = append_bounds(revision, space)
            revisions.append(revision)
            note(f'H3.{k}: {json.dumps(revision)}')
            written, cut = rows['written'], rows['parentCut']
            check(f'H3.{k}: an incremental version ({rows["version"]}, log {kinds}) writing {written["chunks"]:,} chunks = search rows = the tail '
                  f'({written["tail"]:,}: window K and the {rows["addedPieces"]:,} added pieces) + {written["rewrittenBeforeCut"]:,} rewritten before the cut '
                  f'(0 or the open passage\'s {cut["openPassagePieces"]:,}), {rows["segments"]} segment rows',
                  not rows['root'] and rows['version'] == revisions[-2]['version'] + 1 and kinds == ['incremental']
                  and written['chunks'] == written['tail'] + written['rewrittenBeforeCut'] == written['searchRows']
                  and written['rewrittenBeforeCut'] in (0, cut['openPassagePieces']), revision)
            over = [(what, measured, limit) for what, measured, limit in revision['bounds'] if limit is not None and measured > limit]
            check(f'H3.{k}: every write and model call within the addition and the open passage at the cut (tail {written["tail"]:,} + open passage '
                  f'{cut["openPassagePieces"]:,}; prefix {cut["firstOrdinal"]:,} pieces): {[(what, measured, limit) for what, measured, limit in revision["bounds"] if limit is not None]}',
                  not over, over)
            if space.form == 'text':
                # Where the server's statements give a number and not a bound (append_bounds has the statements).
                references_written, vectors_written, queue = writes[space.references], writes[space.vectors], writes[space.queue]
                check(f'H3.{k}: in the text space each of the {written["chunks"]:,} pieces written has its reference ({references_written["ins"]:,} inserted, none '
                      f'updated) and {vectors_written["ins"]:,} texts their vector; the retirement deleted the references of the superseded pieces with their search '
                      f'rows ({references_written["dele"]:,} references, {writes["ch_search_chunks"]["dele"]:,} search rows) and queued a key for each '
                      f'({queue["ins"]:,}); the maintenance took each key off the queue ({queue["dele"]:,}; rows of the space before the upload '
                      f'{revision["queued"]["before"]}, after the wait {revision["queued"]["after"]}) and erased no vector; no vector row and no chunk was '
                      f'updated or deleted (the server\'s lines of its erasure: {revision["erasure"]})',
                      references_written['ins'] == written['chunks'] and references_written['upd'] == 0
                      and references_written['dele'] == writes['ch_search_chunks']['dele'] == revision['searchRowsRetired']
                      and queue['ins'] == references_written['dele'] == queue['dele'] and queue['upd'] == 0 and revision['queued'] == dict(before=0, after=0)
                      and vectors_written['upd'] == vectors_written['dele'] == 0 and writes['ch_chunks']['upd'] == writes['ch_chunks']['dele'] == 0, revision)
    growth_seconds = time.monotonic() - growth_started
    appends = revisions[1:]
    for what, key in (('indexing WAL', lambda a: a['indexingWalBytes']), ('lag from the upload to the switch', lambda a: a['lagSeconds']),
                      (ACCOUNTED_WRITES[space.form], lambda a: sum(sum(kinds.values()) for kinds in a['writes'].values()))):
        trend = no_growth(appends, key)
        check(f'H: {what} does not grow across the versions: median {trend["late"]:,} over the last third of the appends against {trend["early"]:,} over the first '
              f'(within {GROWTH_FACTOR}×)', trend['ok'], trend)
    lags = [r['lagSeconds'] for r in appends]
    note(f'H: lag from upload to switch per append {lags} s; chunks written {[r["written"]["chunks"] for r in appends]}')
    chunk_text = one("SELECT value->>'text' FROM ch_chunks c JOIN ch_sources s ON c.generation=s.published WHERE s.id=:'arg0' "
                     "AND char_length(value->>'text') BETWEEN 64 AND :'arg1' AND value->>'text' = btrim(value->>'text') "
                     "AND position(chr(10) IN value->>'text') = 0 ORDER BY c.ordinal LIMIT 1", session, SEARCH_QUERY_CHARS)
    # The needles, a chunk's text and phrases of the generator's vocabulary (a random query's nearest chunk is where an
    # approximate search differs).
    queries = [RARE, RARE_APPENDED, COMMON, chunk_text] + [' '.join(Fixture.POOL[j].split()[:4]) for j in H_POOL_QUERIES]
    vectors = {query: query_vector(query, space) for query in queries}
    vector_keys = [(mode, query) for mode in ('semantic', 'hybrid') for query in queries]
    measured = {}

    def measure(name, label):
        """One head: its stored content and revision provenance, the index rows no reader sees, the readers' answers
        (as they got them), each product semantic/hybrid answer's best chunk judged against the exact answer (index scans
        off; the HNSW index must record no scan), and a preserved dump of the database."""
        if space.form == 'text':
            # A root's retirement deleted the references of every piece of the lineage that it replaced and queued their
            # keys: the head is measured once the maintenance has taken them off the queue (as after each append).
            h.wait(f'{label} erasure', lambda: space.queued() == 0, period=1)
        result = dict(stored=None, provenance=provenance(session), indexRows=index_rows(session, space))
        # Before the exact statements are used on this head: their universe is the visible search rows that have a word
        # list (EXACT_VISIBLE's join), which is every visible piece only where none is without one. Not deferred: the
        # statements are not used where it does not hold.
        check(f'{label}: no visible piece of the head is outside the exact statements for want of its word list: {result["provenance"]["withWordList"]:,} of the '
              f'{result["provenance"]["visiblePieces"]:,} visible pieces have their search row\'s word list (ch_search_words, which those statements join)',
              0 < result['provenance']['visiblePieces'] == result['provenance']['withWordList'], result['provenance'])
        if space.form == 'text':
            result['references'] = references(session, space)
        result['stored'], result['pieces'] = stored_content(session, space)
        result['answers'] = h.reader_answers(session, queries)
        products = {key: h.reader().result('search', key[1], '--mode', key[0], '--limit', '20')[0] for key in vector_keys}
        # Each exact statement asserts no HNSW scan in its own transaction (pg_stat_get_xact_numscans).
        exact = {key: exact_answer(session, key[0], key[1], vectors[key[1]], space) for key in vector_keys}
        exact_legs = {query: exact_leg(session, vectors[query], space) for query in queries}
        check(f'{label}: {len(exact)} exact semantic and hybrid answers and {len(exact_legs)} exact legs ({EXACT_LEG_WORDS[space.form]}), each '
              f'without an HNSW scan in its transaction', all(exact.values()) and all(exact_legs.values()))
        ann_runs = {query: ann_leg(session, vectors[query], space) for query in queries}
        ann_legs, scans = {q: run[0] for q, run in ann_runs.items()}, {q[:40]: run[1] for q, run in ann_runs.items()}
        check(f'{label}: each of the {len(ann_legs)} product ANN legs scanned the HNSW index in its own transaction ({scans})', all(n > 0 for n in scans.values()), scans)
        totals = {k: [sum(leg_recall(ann_legs[q], exact_legs[q], k)[i] for q in queries) for i in (0, 1)] for k in RECALL_KS}
        result['legRecall'] = {k: dict(credits=c, of=n, recall=round(c / n, 4) if n else None) for k, (c, n) in totals.items()}  # recall: display only
        result['legRecallPerQuery'] = {query[:40]: {k: leg_recall(ann_legs[query], exact_legs[query], k) for k in RECALL_KS} for query in queries}
        result['answerShape'] = dict(hits=max(len(products[key].get('hits', [])) for key in vector_keys),
                                     piecesPerHit=max((len(hit.get('chunks', [])) for key in vector_keys for hit in products[key].get('hits', [])), default=0))
        chunks = {key: answer_chunk(session, products[key], vectors[key[1]], key[1], space) for key in vector_keys}
        picked = {key: next(iter(exact_answer(session, key[0], key[1], vectors[key[1]], space, [chunks[key]['ordinal']])), None) if chunks[key] else None
                  for key in vector_keys}
        result.update(exact=exact, chunks=chunks, picked=picked, judged={key: judged(chunks[key], exact[key], picked[key]) for key in vector_keys})
        result['preserved'] = preserve(name)
        measured[name] = result
        note(f'{label}: {name}: stored {json.dumps(result["stored"])}; provenance {result["provenance"]}; index rows {result["indexRows"]}; '
             f'judged {dict(collections.Counter(result["judged"].values()))}' + (f'; references {result["references"]}' if space.form == 'text' else ''))

    with Phase('H4 the incremental head: stored content, answers (product and exact), preserved'):
        measure('incremental', 'H4')
    servers_seen = [h.stop()]
    config = json.loads(h.config.read_text())
    config['indexing'] = {**config.get('indexing', INDEXING_DEFAULTS), 'incrementalPublication': False}
    full_config = root / 'server-full.json'
    full_config.write_text(json.dumps(config))
    republications = []
    for name, label in (('root', 'H5'), ('root2', 'H6')):
        h.start(f'H-S2-{name}', config=full_config)
        with Phase(f'{label} the head republished as a root ({name}: RetryJob, incrementalPublication=false): stored content, answers, preserved'):
            job_id, fence = one("SELECT id, fence FROM ch_jobs WHERE session_id=:'arg0' AND revision=:'arg1'", session, head['revision'])
            if space.form == 'text':
                # The root's window for the space's tables: from before the retry to the empty queue after its retirement.
                writes_before = table_writes(space.tables)
            calls_before, lsn, began = h.stub.counts(), wal_lsn(), time.monotonic()
            h.reader().call('jobs', 'retry', job_id, '--yes', '--auth', 'session')
            h.wait(f'{label} republication', lambda: one("SELECT state='Complete' AND fence>:'arg1'::bigint FROM ch_jobs WHERE id=:'arg0'", job_id, fence) == 't',
                   timeout=INDEX_WAIT_S, period=5)
            full_seconds, full_wal = time.monotonic() - began, wal_since(lsn)
            h.wait(f'{label} retirement', lambda: h.retired(session), period=1)
            calls = {key: value - calls_before[key] for key, value in h.stub.counts().items()}
            rows = h.generation_rows(session, None)
            kinds = h.publications(session).get(head['revision'])
            full = dict(head=name, seconds=round(full_seconds, 1), walBytes=full_wal, calls=calls, kinds=kinds, **rows)
            if space.form == 'text':
                # The window's end, in this order. The job is Complete, and its switch queued in that transaction the
                # generation that the root replaced and its lineage. Nothing of the session is left to retire, the
                # lineage, the generations and the search rows read in one snapshot (retirements; the states that the
                # wait saw are kept): the retirement of the lineage's last generation has then deleted the last
                # reference and queued its key. Then the queue has no key of the space, as after an append. Then the
                # counters.
                seen = []

                def retired_whole():
                    now = retirements(session)
                    if not seen or seen[-1] != now:
                        seen.append(now)
                    return not any(now.values())
                h.wait(f'{label} retirement of the replaced lineage', retired_whole, period=1)
                h.wait(f'{label} erasure', lambda: space.queued() == 0, period=1)
                writes = writes_between(writes_before, table_writes(space.tables))
                full['writes'] = {table: writes[table] for table in (space.vectors, space.references, space.queue)}
                full['retirements'] = seen
            republications.append(full)
            note(f'{label}: {json.dumps(full)}')
            check(f'{label}: the retry republished revision {head["revision"]} as a root ({rows["pieces"]:,} pieces, {full_seconds:.0f} s, log {kinds}) reusing every '
                  f'window ({calls["annotation"]} annotation calls)', rows['root'] and rows['pieces'] == revisions[-1]['pieces'] and kinds and kinds[-1] == 'root'
                  and calls['annotation'] == 0, full)
            if space.form == 'text':
                # A root's pieces are embedded again and each text has its vector: the store inserts none (ON CONFLICT DO
                # NOTHING), a vector row is never updated, and every key that the retirement queues is referred to by
                # the root's own piece, so the erasure deletes none (PassageStorage.writeReferences, TextVectorErasure).
                vectors_written, references_written, queue = (full['writes'][table] for table in (space.vectors, space.references, space.queue))
                check(f'{label}: in the text space the root\'s republication, through its retirement and the empty queue after it, inserted, updated and deleted no '
                      f'vector row ({vectors_written["ins"]:,} inserted, {vectors_written["upd"]:,} updated, {vectors_written["dele"]:,} deleted; its '
                      f'{rows["pieces"]:,} pieces were embedded again, {calls["inputs"]:,} inputs; references inserted {references_written["ins"]:,} and deleted '
                      f'{references_written["dele"]:,}; keys queued {queue["ins"]:,} and taken off {queue["dele"]:,}; the window ended once the session had no '
                      f'lineage, no generation and no search rows left to retire, in one read of the three, and the queue no key: that wait saw {seen})',
                      vectors_written == dict(ins=0, upd=0, dele=0), full)
            measure(name, label)
        servers_seen.append(h.stop())
    heads = list(measured)
    # Kept with the run's evidence: each head's answers as the readers got them, ids as they are (so that a reader of
    # the file can redo comparison (4): `normalized` over a head's answers but its semantic and hybrid ones, then
    # equality of the three, an answer that a head lacks being a difference; and can look an id up in the head's
    # preserved dump), its exact answers and judged chunks.
    (root / 'index-H-answers.jsonl').write_text(json.dumps({name: dict(answers=m['answers'], exact={f'{k[0]} {k[1]}': v for k, v in m['exact'].items()},
                                                                        chunks={f'{k[0]} {k[1]}': v for k, v in m['chunks'].items()}) for name, m in measured.items()}) + '\n')
    # (1) stored content, after the provenance that allows excluding the search rows' revision
    stored = {name: m['stored'] for name, m in measured.items()}
    provenances = {name: m['provenance'] for name, m in measured.items()}
    check(f'H7: every visible piece has its search row with the chunk\'s origin, ordinal and session and its writer\'s revision (own rows the published '
          f'revision, retained rows their origin\'s), checked = visible = published pieces > 0: {provenances}',
          all(provenance_ok(v) for v in provenances.values()), provenances, defer=True)
    index_rows_seen = {name: m['indexRows'] for name, m in measured.items()}
    if space.form == 'text':
        referencing = {name: m['references'] for name, m in measured.items()}
        check(f'H7: in the text space every visible piece has its reference, under the key of its text and its session\'s owner, and the vector that the '
              f'reference names, and no chunk and no search row of the database has a vector in its row: {referencing}',
              all(references_ok(v) for v in referencing.values()), referencing, defer=True)
        check(f'H7: in the text space a root stored no vector that the owner had and nothing erased one (H5, H6: no vector row inserted, updated or deleted in '
              f'a root\'s window, {[r["writes"][space.vectors] for r in republications]}): the vector rows number the same on the three heads '
              f'({[v["live"] for v in index_rows_seen.values()]}); each is referred to by a visible piece and none is without a reference; the references '
              f'number the visible pieces; the queue of the keys to erase is empty: {json.dumps(index_rows_seen)}',
              all(r['writes'][space.vectors] == dict(ins=0, upd=0, dele=0) for r in republications) and len({v['live'] for v in index_rows_seen.values()}) == 1
              and all(v['invisibleLive'] == 0 and v['withoutReference'] == 0 and v['queued'] == 0 and v['references'] == provenances[name]['visiblePieces']
                      for name, v in index_rows_seen.items()), index_rows_seen, defer=True)
    first = sorted(o for o in measured['incremental']['pieces'].keys() | measured['root']['pieces'].keys()
                   if measured['incremental']['pieces'].get(o) != measured['root']['pieces'].get(o))[:5]
    differing_fields = [f for f in stored['incremental']['pieceFields'] if stored['incremental']['pieceFields'][f] != stored['root']['pieceFields'][f]]
    note(f'H7: stored content {json.dumps(stored)}; identifiers excluded by name {list(STORED_EXCLUDED)}')
    check(f'H7: the stored content (visible indexed rows per kind: pieces with {PIECE_PARTS[space.form]}, passages, spans, Context spans, tags) of the '
          f'incremental head equals both roots\' ({", ".join(f"{k} {v['rows']:,}" for k, v in stored["incremental"]["compared"].items())}; piece fields differing '
          f'between the incremental head and the root: {differing_fields})' + (f'; first differing pieces {first}' if first else ''),
          stored['incremental']['compared'] == stored['root']['compared'] == stored['root2']['compared'], dict(stored=stored, firstDifferingPieces=first), defer=True)
    # (2) exact answers
    unequal = sorted(f'{mode} {query[:40]!r}' for mode, query in vector_keys
                     if not [(r['ordinal'], r['score']) for r in measured['incremental']['exact'][(mode, query)]]
                     == [(r['ordinal'], r['score']) for r in measured['root']['exact'][(mode, query)]]
                     == [(r['ordinal'], r['score']) for r in measured['root2']['exact'][(mode, query)]])
    check(f'H7: {len(vector_keys)} exact semantic and hybrid answers ({len(queries)} queries; best {EXACT_TOP} rows by content identity and score) are '
          f'identical on the incremental head and both roots' + (f'; DIFFERING (a product defect): {unequal}' if unequal else ''), not unequal,
          {key: {name: measured[name]['exact'] for name in heads} for key in unequal[:2]}, defer=True)
    # (3) ANN: recall of the product's answers against the exact ones (content identity or a distance tie), per head
    hits = {name: (sum(1 for v in m['judged'].values() if v in CREDITED), len(vector_keys)) for name, m in measured.items()}
    recalls = {name: round(c / n, 4) for name, (c, n) in hits.items()}  # display only
    shapes = {name: m['answerShape'] for name, m in measured.items()}
    leg_recalls = {name: m['legRecall'] for name, m in measured.items()}
    note(f'H7: product answer shape (hits per answer, pieces per hit) {json.dumps(shapes)}; ANN-leg recall@k (k = {list(RECALL_KS)}, {len(queries)} queries; the '
         f'hybrid\'s semantic leg is the same statement) {json.dumps(leg_recalls)}; per query {json.dumps({name: m["legRecallPerQuery"] for name, m in measured.items()})}')
    for k in RECALL_KS:
        ratios = {name: (leg_recalls[name][k]['credits'], leg_recalls[name][k]['of']) for name in measured}
        check(f'H7: ANN-leg recall@{k}: the incremental head {ratios["incremental"][0]}/{ratios["incremental"][1]} is not below the two roots\' range '
              f'({ratios["root"][0]}/{ratios["root"][1]}, {ratios["root2"][0]}/{ratios["root2"][1]}; compared unrounded); index rows no reader sees: '
              f'{json.dumps({name: m["indexRows"] for name, m in measured.items()})}',
              at_least(ratios['incremental'], ratios['root']) or at_least(ratios['incremental'], ratios['root2']),
              dict(recall=ratios, indexRows={name: m['indexRows'] for name, m in measured.items()}), defer=True)
    nearer = {name: [f'{mode} {query[:40]!r}' for (mode, query), chunk in m['chunks'].items() if mode == 'semantic' and chunk
                     and chunk['distance'] < m['exact'][(mode, query)][0]['distance']] for name, m in measured.items()}
    check(f'H7: no product semantic answer is nearer than its exact answer (the exact leg sees every visible row): {nearer}', not any(nearer.values()), nearer, defer=True)
    differences = {}
    for a, b in (('incremental', 'root'), ('root', 'root2')):
        found = {}
        for key in vector_keys:
            x, y = measured[a]['chunks'][key], measured[b]['chunks'][key]
            if x and y and x['ordinal'] != y['ordinal']:
                px, py = measured[a]['picked'][key], measured[b]['picked'][key]
                found[f'{key[0]} {key[1][:40]!r}'] = dict(kind='tie' if px and py and px['score'] == py['score'] else 'approximation',
                                                          **{a: x, b: y}, exactScores={a: px, b: py}, exact=measured[a]['exact'][key][0])
        differences[f'{a} vs {b}'] = found
    note(f'H7: answer hit@{EXACT_TOP} (the product answer\'s best piece is in the exact top {EXACT_TOP} or ties its cutoff score in the exact universe) over {len(vector_keys)} semantic and hybrid answers {recalls}; '
         f'per head {[(name, dict(collections.Counter(m["judged"].values()))) for name, m in measured.items()]}; differences between heads (ordinal, exact distance, '
         f'lexical rank) {json.dumps(differences)}; index rows no reader sees {json.dumps({name: m["indexRows"] for name, m in measured.items()})}')
    check(f'H7: the incremental head\'s answer hit@{EXACT_TOP} {recalls["incremental"]} is not below the two roots\' range ({recalls["root"]}, {recalls["root2"]}); index rows no '
          f'reader sees: {json.dumps({name: m["indexRows"] for name, m in measured.items()})}', at_least(hits['incremental'], hits['root']) or at_least(hits['incremental'], hits['root2']),
          dict(recalls=recalls, differences=differences), defer=True)
    # (4) lexical answers, pages, session: equal up to ids, the ids numbered over these answers alone. A semantic or
    # hybrid answer of one head may show another piece first, which (3) judges; numbered with them, an id of a compared
    # answer would take its number from an answer that is not compared. The answers compared are those that any of the
    # heads has (a page's key names an offset that its head computed from its own counts: reader_answers): an answer
    # that a head lacks is a difference, named with the others.
    others = sorted({key for m in measured.values() for key in m['answers'] if not key.startswith(('search semantic', 'search hybrid'))})
    lacking = {name: [key for key in others if key not in m['answers']] for name, m in measured.items()}
    compared = {name: normalized({key: m['answers'][key] for key in others if key in m['answers']}, session) for name, m in measured.items()}
    plain = sorted(key for key in others if any(key in keys for keys in lacking.values())
                   or not compared['incremental'][key] == compared['root'][key] == compared['root2'][key])
    check(f'H7: {len(others)} lexical answers, chunk and passage pages and the session are identical up to ids on the incremental head and both roots'
          + (f'; differing: {plain}' if plain else '') + (f'; answers that a head lacks: {lacking}' if any(lacking.values()) else ''), not plain,
          dict(differing=plain, lacking=lacking), defer=True)
    note(f'H: the {H_APPENDS} appends and their publications took {growth_seconds / 60:.1f} min')
    h.stub.stop()
    return dict(fixture=fixture.summary(), shape=h.stub.shape_file.read_text(), rootIndexing=root_indexing, revisions=revisions, growthSeconds=round(growth_seconds, 1),
                republications=republications, queries=len(queries), stored=stored, provenance=provenances,
                **({'references': referencing} if space.form == 'text' else {}),
                indexRows=index_rows_seen, hitAt5=recalls, legRecall=leg_recalls, answerShape=shapes, annDifferences=differences,
                judged={name: {f'{k[0]} {k[1][:40]!r}': v for k, v in m['judged'].items()} for name, m in measured.items()},
                exactDiffering=unequal, plainDiffering=plain, preserved={name: m['preserved'] for name, m in measured.items()},
                servers=[uploads] + servers_seen)


def hnsw_bytes(space):
    """The size of the vector index of the stored form: of `piece` the HNSW indexes over the search rows, of `text` the
    space's own index."""
    if space.form == 'text':
        return int(one(f"SELECT pg_relation_size('{space.index}')"))
    return int(one("SELECT coalesce(sum(pg_relation_size(i.indexrelid)),0) FROM pg_index i JOIN pg_class c ON c.oid=i.indexrelid "
                   "WHERE i.indrelid='ch_search_chunks'::regclass AND c.relname LIKE 'ch_search_hnsw%'"))


# run: (function, free space it needs, wall-time budget s, consumed-disk budget B) — the budgets of spec §9 (G: the whole
# run; its initial upload and its growth with the edit are budgeted separately, G_UPLOAD_BUDGET_S and GROWTH_BUDGET_S).
RUNS = {'A': (run_a, 50 * GiB, 4 * 3600, 50 * 10**9), 'B': (run_b, 130 * GiB, 16 * 3600, 130 * 10**9), 'D': (run_d, 2 * GiB, 30 * 60, None),
        'E': (run_e, 1 * GiB, 15 * 60, None), 'G': (run_g, 25 * GiB, 60 * 60, 25 * 10**9), 'H': (run_h, 60 * GiB, 9 * 3600, 60 * 10**9)}


def main():
    os.umask(0o077)
    # The wrapper stops a run with SIGTERM: unwind (servers stopped, the run's directory under the data root removed).
    signal.signal(signal.SIGTERM, lambda signum, frame: sys.exit(128 + signum))
    run = sys.argv[1]
    function, space, wall_budget, disk_budget = RUNS[run]
    form = run_form(run)
    data_root = DATA_ROOT or Path(tempfile.gettempdir())
    free = shutil.disk_usage(data_root).free
    check(f'{run}: {free / GiB:.0f} GiB free in {data_root} (needs {space * SCALE / GiB:.0f} GiB)', free >= space * SCALE)
    if DATA_ROOT is not None:
        data = (OWNED / 'cluster/data').resolve(strict=True)
        check(f'{run}: the cluster\'s data directory {data} is under the data root (the wrapper\'s --data-root)', data.is_relative_to(DATA_ROOT), data)
    kept = KEEP or RESUME
    if kept:
        assert run == 'B' and STAGE == 'l5' and DATA_ROOT is not None and not (KEEP and RESUME), 'UPLOAD_BOUNDS_KEEP or _RESUME: run B at stage l5 with a data root'
        if KEEP:
            assert not (DATA_ROOT / 'snapshot').exists() and not (DATA_ROOT / 'run').exists(), f'{DATA_ROOT} already keeps a state'
            (DATA_ROOT / 'run').mkdir()
        else:
            restore_b()
    settings = production_postgres()
    started, lsn = time.monotonic(), wal_lsn()
    with contextlib.nullcontext(DATA_ROOT / 'run') if kept else tempfile.TemporaryDirectory(prefix=f'upload-bounds-{run}-', dir=DATA_ROOT) as temporary:
        root = Path(temporary)
        WORK.append(root)
        sampler = DiskPeak(consumed_disk)
        try:
            outcome = function(root)
        except BaseException:
            sampler.abandon()
            for log in sorted(root.glob('server-*.log')):
                print(f'--- {log.name} (tail)', log.read_text(errors='replace')[-3000:], sep='\n', flush=True)
            raise
        finally:
            if EVIDENCE is not None:
                EVIDENCE.mkdir(parents=True, exist_ok=True)
                for name in [*root.glob('server-*.log'), *root.glob('probe-*.txt'), *root.glob('collector-*.err'), *root.glob('collector-*.result'), *root.glob('proxy.log'),
                             *root.glob('chromium.log'), *root.glob('index-*.jsonl')]:
                    shutil.copy(name, EVIDENCE / f'{run}-{name.name}')
            fixtures = du(root)
        wall = time.monotonic() - started
        consumed = sampler.stop()
        if wall_budget is not None:
            check(f'{run}: wall time {wall / 60:.1f} min within the budget of {wall_budget / 60:.0f} min', wall <= wall_budget, dict(wallSeconds=round(wall, 1)), defer=True)
        if disk_budget is not None:
            check(f'{run}: disk consumed at most {consumed / 10**9:.1f} GB (cluster and work directory with the fixtures, sampled every {DISK_SAMPLE_S} s) '
                  f'within the budget of {disk_budget / 10**9:.0f} GB, {sampler.samples} samples and a final measurement', consumed <= disk_budget,
                  dict(peakBytes=consumed, samples=sampler.samples), defer=True)
        for line in deferred:
            print('not ok -', line, flush=True)
        for line in not_run:
            print('not run -', line, flush=True)
        status = 'failed' if deferred else 'incomplete' if not_run else 'passed'
        cli_peak = max(clis, key=lambda c: c['peakRssBytes'], default=None)
        summary = dict(run=run, stage=STAGE, form=form, status=status, failed=deferred, notRun=not_run, outsideStage=outside_stage, scale=SCALE, wallSeconds=round(wall, 1),
                       walBytes=wal_since(lsn), disk=disk(), workDirBytesAtEnd=fixtures, peakDiskBytes=consumed, budgets=dict(wallSeconds=wall_budget, diskBytes=disk_budget),
                       checks=len(checks), postgres=settings, phases=phases, servers=servers, collectors=collectors, cliPeak=cli_peak, cliCalls=len(clis), outcome=outcome,
                       server=str(SERVER), serverSha256=hashlib.sha256(SERVER.read_bytes()).hexdigest(), collector=str(COLLECTOR), cli=str(CLI),
                       webRoot=str(WEB_ROOT) if WEB_ROOT else None, chromium=str(CHROMIUM) if CHROMIUM else None)
    if kept:
        final_b()
    print(json.dumps(summary, default=str), flush=True)
    sys.exit(1 if deferred else NOT_RUN_EXIT if not_run else 0)


if __name__ == '__main__':
    main()
