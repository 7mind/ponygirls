#!/usr/bin/env python3
"""Restart acceptance of Chronicle, Haystack and Manure (docs/drafts/20261123-0055-restart-robustness-spec.md §9); started
by restart-acceptance.sh, whose header has the invocation, the pass rules and the verdict mechanics. Synthetic data only;
one PostgreSQL cluster this run creates under its own short temporary root; loopback ports it allocated; every process it
starts is stopped by PID on exit and the root is removed."""
import ast, base64, contextlib, datetime, hashlib, http.client, http.server, json, os, pwd, random, re, secrets, select, shutil, signal, socket, subprocess, sys
import io, tempfile, threading, time, traceback, uuid
from pathlib import Path
from ueba_fixture import MEDIA_TYPE, UebaFixture

REPO = Path(__file__).resolve().parents[1]
SERVICES = ('chronicle', 'haystack', 'manure')
SETS = ('SMALL', 'POOL')
# The pre-registered rule set this script applies (the ACC bundle's PASS-RULES.md); named in every run's output.
RULE_SET = 'r7'
# Its revision there (r7 rev 5.1), named with it in every run's first line and report.json.
RULE_REVISION = 5.1
ORDER = ('1', '2b', '2', '5', '6', '4', '3a', '3b', '3')  # the 3s last: they restart the cluster; 6 before them: its workers idle
# Rule set r4 (scope change, ORCH-REPLY-0430Z item 3): SMALL ships R-a reduced; its case-3 guarantee is 3a and 3b. Rule set
# r7 rev 4 (scope change, ORCH-REPLY-1507Z item 3): R-a2 is reduced to M1, so POOL is the final set of this batch; the full
# design's case 3 is retired (in no set). A case not in the set's list runs only when named, and does not count.
CASES_OF = dict(SMALL=('1', '2b', '2', '5', '6', '4', '3a', '3b'), POOL=('1', '2b', '2', '5', '6', '4', '3a', '3b'))
# The sets whose tree contains POOL: case 4's fenced response contract and case 6's pool rule are judged there.
POOL_JUDGED = ('POOL',)
# Supplementary only (orchestrator 06:59Z), never part of a counted run: case 3b keeps PostgreSQL stopped this many seconds
# between the immediate shutdown and the start. Default 0 = the counted rule set's restart, unchanged. Read by main after the
# arguments are validated (r7 rev 5.1); a value that is not a number is a usage error.
SUPPLEMENT_3B_DOWN_VARIABLE = 'RESTART_ACC_SUPPLEMENT_3B_DOWN_SECONDS'
# Test-tooling hook, no rule change: Chronicle's `indexing.claimOrder` in EVERY case's configuration, the replaced `indexing` of
# the restart cases included. Unset = the configuration as before (the key absent: the server's default). Any value but these
# is refused at start (usage error); the mode is named in the run's first line, report.json and `reparse`.
CLAIM_ORDER_VARIABLE = 'RESTART_ACC_CHRONICLE_CLAIM_ORDER'
CLAIM_ORDERS = ('source-id', 'waiting')
CLAIM_ORDER_UNSET = 'unset (server default)'  # the recorded marker of a run without the variable (metadata only: the configuration is untouched)


def claim_order_of(environment):
    """(mode or None when unset, error text or None): the value of CLAIM_ORDER_VARIABLE, validated."""
    if CLAIM_ORDER_VARIABLE not in environment:
        return None, None
    value = environment[CLAIM_ORDER_VARIABLE]
    if value in CLAIM_ORDERS:
        return value, None
    return None, f'{CLAIM_ORDER_VARIABLE} must be one of {" | ".join(CLAIM_ORDERS)} (or unset), not {value!r}'

# The cluster: PostgreSQL 18 + pgvector, the spec's connection budget and roles (§5, §9).
SHORT_TMP, ROOT_PREFIX, MARKER = '/tmp', 'restart-acc.', '.restart-acceptance-owned'
MAX_CONNECTIONS, SUPERUSER_RESERVED, WORK_MEM = 64, 8, '4MB'
ROLE_LIMITS = dict(chronicle=12, haystack=8, manure=8)
ROLE_TIMEOUTS = dict(chronicle=dict(statementTimeoutMs=30000, lockTimeoutMs=35000, idleTransactionTimeoutMs=60000),
                     haystack=dict(statementTimeoutMs=30000, lockTimeoutMs=5000, idleTransactionTimeoutMs=30000),
                     manure=dict(statementTimeoutMs=30000, lockTimeoutMs=5000, idleTransactionTimeoutMs=30000))
# Fixture databaseLimits (the example configurations' values; maxConnections = the role limit, spec §5). Not a claim of
# parity with the chart: case 4 derives its answer bound from the configuration each process actually ran with.
SOCKET_TIMEOUT_MS = dict(chronicle=35000, haystack=40000, manure=40000)
LIMITS = {name: dict(maxConnections=ROLE_LIMITS[name], maxQueued=32, queueTimeoutMs=5000, connectTimeoutMs=5000,
                     socketTimeoutMs=SOCKET_TIMEOUT_MS[name], **ROLE_TIMEOUTS[name]) for name in SERVICES}
POOL_SIZE = dict(chronicle=10, haystack=6, manure=6)  # P of spec §5, case 6's POOL rule
START_PROBES = 1  # R-b's start-up login before the pool exists (spec §3), allowed on top of P in case 6's cold count
HAYSTACK_AUTH_RELOAD_MS = 2000
GENEROUS_RATE = 100000  # requests per minute: case 6 sends 1,000 per service
DIMENSIONS = 768

# Case parameters (spec §9).
PG_DELAY_S, READY_AFTER_PG_S = 10, 30                                   # 1
PROMOTE_AFTER_S, READY_AFTER_PROMOTE_S = 15, 30                         # 2
SHORT_WAIT_MS, EXIT_WINDOW_S = 10000, (10.0, 11.0)                      # 2b
SESSIONS, REQUEST_STATEMENT_MS, PUBLICATION_STATEMENT_MS = 20, 2000, 10000  # 3
TRIGGER_S, WINDOW_TRIGGER_S, WINDOW_S = 3, 12, 120
# Each restart fires at the first moment in its slot (seconds into the window) when a cohort publication sleeps in the
# trigger, at the slot's end otherwise.
RESTARTS = ((20, 45, 'fast'), (50, 80, 'immediate'), (85, 110, 'fast'))
RESTART_SLOT_S = 30  # case 3b: from the first cohort publication
# Case 3b (r7 rev 5, M1's guarantee, ORCH-REPLY-1536Z): a PostgreSQL restart that ends at least this long before an in-flight
# job's lease ends charges no attempt.
LEASE_MARGIN_S = 45
COMPLETE_WITHIN_S = 20 * 60
FENCE_S, RECOVER_WITHIN_S, ANSWER_MARGIN_S = 30, 15, 1                  # 4: answers within queue + connect + 1 s
BIND_EXIT_S = 60                                                        # 5
REQUESTS, PGSTAT_FLUSH_S, IDLE_S, BACKEND_SAMPLE_S = 1000, 11, 30, 1    # 6
SAMPLE_SPAN_S = 2.0  # 6 (r7): the longest span from one backend sample's query start to the next one's completion
# The calibration rule set r7 registered for POOL (FIRST's counted SMALL run, rule set r6): a counted run loads
# exactly this file, checked by resolved path and SHA-256, and reports both.
REGISTERED_CALIBRATION = dict(path='/home/pavel/work/flakes/ponygirls/.local/overhaul-20261117/reports/robust/FIRST/acceptance/run-20261123T074816Z/report.json',
                              sha256='5400b8ccf74d32c5b3a7ee3b4ad4f663c951bcc35aee212ac79e6f6032e84e80')
# Case 6's workload; a POOL run accepts only a SMALL calibration of the same workload.
WORKLOAD = dict(version=2, requestsPerService=REQUESTS, chronicle='MCP tools/call ingest_status', haystack='POST /api/v1/get (item GET)',
                manure='ListArtifacts', concurrency='the three services concurrently, each sequentially, a new connection per request',
                idleSeconds=IDLE_S, flushSeconds=PGSTAT_FLUSH_S)
# Mechanics bounds: exceeding one makes the case INVALID (the path was not exercised), never a reason to retry.
START_READY_S = 120          # a start with the database up (cases 3, 4, 6)
CASE_2B_OBSERVE_S = 60
FIRST_PUBLICATION_S = 300
REQUEST_RUN_S = 600
ZERO_SESSIONS_S = 30
LATCH_S = 15                 # case 4: the latch's locks granted, a role's backend waiting on them
TERMINATE_WAIT_MS, VANISH_S, INFLIGHT_S = 5000, 10, 60
CORRELATE_S = 30             # case 3: a hold line at most this long after its job's 57014
PG_CTL_S, STOP_GRACE_S, KILL_WAIT_S, SQL_S = 60, 30, 10, 60
PROBE_PERIOD_S, POLL_S, SAMPLE_S, RESTART_POLL_S = 1.0, 0.5, 1.0, 0.2
JOB_POLL_S = 5

# Lines. Chronicle's logger prefixes a line (`W 2026-… (Models.scala:416)  chronicle.Worker.process [thread] `), padding its
# columns by a varying number of spaces (spaces only: a tab or another separator is not the logger's) (`07:03:47.864          (Models.scala:454)`), and renders an interpolated value as
# `label=name=value` (`code=code=worker-fault`): LOGGER and N= are those optional parts. OLD_LOGGER is e66d4736's (one space
# per column gap), kept only for `reparse`.
LOGGER = r'(?:[A-Z] +\S+ +\(\S+\) +\S+ +\[[^\]]*\] +)?'
OLD_LOGGER = r'(?:[A-Z] \S+ \(\S+\)\s+\S+ \[[^\]]*\] )?'
N = r'(?:[A-Za-z_][\w.]*=)?'
SQLSTATE, CODE = r'[0-9A-Z]{5}', r'(?:jdbc-[0-9A-Z]{5}|[a-z][a-z0-9-]{0,63})'
UUID_TEXT = r'[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}'


def line_patterns(logger):
    """The patterns of the services' lines behind an optional logger prefix `logger` (FAILURE is printed raw)."""
    return dict(
        READY=dict(chronicle=re.compile(rf'^{logger}chronicle listening address='), haystack=re.compile(r'^haystack: ready$'),
                   manure=re.compile(r'^MANURE_READY \{.*\}$')),
        WAIT=re.compile(rf'^{logger}(chronicle|haystack|manure) database-wait code={N}({CODE})$'),
        WAIT_READY=re.compile(rf'^{logger}(chronicle|haystack|manure) database-wait ready seconds={N}(\d+)$'),
        HELD=re.compile(rf'^{logger}job held jobId={N}({UUID_TEXT}) code={N}database-transient sqlState={N}({SQLSTATE}|none) class={N}([A-Za-z_$][\w$.]*) '
                        rf'stage={N}([A-Za-z][\w-]*) consecutive={N}([1-9]\d*) nextAttemptAt={N}(\S+)$'),
        TERMINAL=re.compile(rf'^{logger}job failed jobId={N}({UUID_TEXT}) code={N}database-transient sqlState={N}({SQLSTATE}|none) class={N}([A-Za-z_$][\w$.]*) '
                            rf'stage={N}([A-Za-z][\w-]*) consecutive={N}([1-9]\d*) nextAttemptAt={N}none$'))


PATTERNS, OLD_PATTERNS = line_patterns(LOGGER), line_patterns(OLD_LOGGER)
READY, WAIT, WAIT_READY, HELD, TERMINAL = (PATTERNS[k] for k in ('READY', 'WAIT', 'WAIT_READY', 'HELD', 'TERMINAL'))
FAILURE = re.compile(rf'^(chronicle|haystack|manure) failure stage=([a-z][a-z0-9-]*) code=({CODE}) error=([A-Za-z_$][\w$]*) message="([^"]*)"(?: port=(\d+))?$')
ANSI = re.compile(r'\x1b\[[0-9;]*[A-Za-z]')
# The trigger functions' server-log events (case 3), log_line_prefix '%m [%p] %q%u@%d ' with log_timezone UTC.
EVENT = re.compile(r'^(\d{4}-\d\d-\d\d \d\d:\d\d:\d\d\.\d{3}) UTC \[(\d+)\] chronicle@chronicle LOG:  restart-acc (start|cancelled|done|request) '
                   r'sessions=(\S*) seconds=(\S+) statement_timeout=(\S+)$')
# Every server-log line (prefix, then `LOG:  …`, `FATAL:  …` with an optional user@database), and the postmaster's
# shutdown request and readiness (the markers of a restart).
LOG_LINE = re.compile(r'^(\d{4}-\d\d-\d\d \d\d:\d\d:\d\d\.\d{3}) UTC \[(\d+)\] (?:\S+@\S+ )?(.*)$')
SHUTDOWN_REQUEST = dict(fast='LOG:  received fast shutdown request', immediate='LOG:  received immediate shutdown request')
READY_TO_ACCEPT = 'LOG:  database system is ready to accept connections'
SHUTDOWN_FATAL = 'FATAL:  terminating connection due to administrator command'
SHUTDOWN_SIGNALS = dict(fast=signal.SIGINT, immediate=signal.SIGQUIT)
RESTART_SQLSTATE = re.compile(r'^(?:08[0-9A-Z]{3}|57P0[123])$')  # what a restart gives the statement it interrupts
# r7 rev 5: the pool's `connection-unavailable` without a SQLSTATE (decision B) prints `sqlState=none` with this class.
UNAVAILABLE_CLASS = 'JdbcFailure'
# psql's connection failure texts (lc_messages C) and their SQLSTATEs: how the cluster answered a new login.
LOGIN_STATES = (('the database system is starting up', '57P03'), ('the database system is not accepting connections', '57P03'),
                ('the database system is not yet accepting connections', '57P03'), ('the database system is shutting down', '57P03'),
                ('is not permitted to log in', '28000'), ('too many connections', '53300'), ('sorry, too many clients', '53300'),
                ('Connection refused', '08001'))
TOO_MANY = re.compile(r'too many connections for role|sorry, too many clients already')
HAYSTACK_KEY = 'restart:probe'
HAYSTACK_DOCUMENT = json.dumps(dict(title='restart probe', description='synthetic', fields={}, type='fact', status='actual', importance='low',
                                    **{'human-attention': 'cleared'}, links=[], tags=[]))
NIL = str(uuid.UUID(int=0))
UPLOAD_LIMITS = {'maxPartBytes', 'maxLargePartBytes', 'maxRecordBytes', 'maxRawBytes', 'maxMessages'}
PROBE_REPLY_BYTES = 1024 * 1024  # Small synthetic items, receipts and status/list pages, never file contents.


def note(message):
    print('#', message, flush=True)


def now():
    return time.monotonic()


def sleep_until(instant):
    time.sleep(max(0.0, instant - now()))


class Refused(Exception):
    """Something this run does not own: never adopted, signalled, administered or sent credentials."""


class NoFreePort(Exception):
    """The port choice found no number to hand out: the harness's own failure, which says nothing about a case. It is not
    among the errors main turns into a case's INVALID: it ends the run without a verdict (after the cleanup; harness_end)."""


# ---------------------------------------------------------------- ownership

class Root:
    """The run's private temporary root, created here; its marker holds this run's nonce. Every path the run writes,
    administers or removes must lie inside it."""
    def __init__(self):
        self.path = Path(tempfile.mkdtemp(prefix=ROOT_PREFIX, dir=SHORT_TMP)).resolve(strict=True)
        self.nonce = secrets.token_hex(16)
        (self.path / MARKER).write_text(self.nonce + '\n')

    def owned(self, path):
        candidate, marker = Path(path).resolve(), self.path / MARKER
        if not candidate.is_relative_to(self.path) or not marker.is_file() or marker.read_text() != self.nonce + '\n':
            raise Refused(f'not inside this run\'s root: {candidate}')
        return candidate

    def remove(self):
        shutil.rmtree(self.owned(self.path))


def clean_env(**extra):
    """PostgreSQL tools and the provider never see an inherited libpq (PG*: PGHOSTADDR, PGSERVICE, PGPASSFILE, …) or
    provider (PONYGIRLS_*: PONYGIRLS_PASSWORD_FILE) override: they reach this run's cluster only."""
    return {k: v for k, v in os.environ.items() if not k.startswith(('PG', 'PONYGIRLS_'))} | dict(LC_ALL='C') | extra


# The port choice asks the kernel for at most this many numbers. The kernel's own choice is passed over only when a process
# listens on that number on another address than 127.0.0.1 or when this run was handed the number before; both are rare per
# choice: the kernel draws from thousands.
PORT_CANDIDATES = 16
# The numbers the port choice has handed out in this process, that is in this run: each at most once. A number looks free to
# the kernel and to the scan until its listener is up and whenever that listener is down: for the services of a trio before
# they bind, for PostgreSQL while a case keeps the cluster stopped.
HANDED_OUT = set()


def free_port(candidates=None):
    """A loopback port number for a listener of this run (PostgreSQL, the stub model server, a service, case 5's own): the
    kernel finds it free on 127.0.0.1, by the interlock's own scan (`listeners`) no process listens on it on any address, and
    this run was not handed it before (HANDED_OUT). The kernel's choice alone is not enough: it also gives out a number on
    which another process listens on [::1] or another address, and the interlock (`holds_listener`) then refuses every
    request to the service that got it; and it gives a number out again while nothing listens on it (to the next service of
    a trio; PostgreSQL's while the cluster is stopped). `candidates`: the numbers to ask the kernel for in turn, 0 = its own
    choice; default: its own choice PORT_CANDIDATES times (the self-check names them). None of them can be handed out:
    NoFreePort."""
    rejected = []
    for requested in (0,) * PORT_CANDIDATES if candidates is None else candidates:
        with socket.socket() as probe:
            try:
                probe.bind(('127.0.0.1', requested))
            except OSError as error:
                rejected.append(f'bind {requested}: {error.strerror}')
                continue
            port = probe.getsockname()[1]
            if port in HANDED_OUT:
                rejected.append(f'{port} was handed out before')
            elif listeners(port):
                rejected.append(f'{port} has a listener')
            else:
                HANDED_OUT.add(port)
                return port
    raise NoFreePort(f'harness error, not a verdict: none of {len(rejected)} candidate port numbers is free on 127.0.0.1, without a listener on any address and '
                     f'not handed out before in this run ({"; ".join(rejected)})')


def closed(port):
    """Nothing listens on the loopback port: a connection is refused."""
    with socket.socket() as probe:
        probe.settimeout(2)
        try:
            probe.connect(('127.0.0.1', port))
        except ConnectionRefusedError:
            return True
        return False


def tcp_sockets():
    """(state, local port, remote port, inode) of every TCP socket, IPv4 and IPv6 (/proc/net/tcp, tcp6)."""
    for table in ('/proc/net/tcp', '/proc/net/tcp6'):
        with open(table) as file:
            next(file)
            for line in file:
                fields = line.split()
                yield fields[3], int(fields[1].rsplit(':', 1)[1], 16), int(fields[2].rsplit(':', 1)[1], 16), int(fields[9])


def socket_inodes(pid):
    found = set()
    for fd in os.listdir(f'/proc/{pid}/fd'):
        try:
            target = os.readlink(f'/proc/{pid}/fd/{fd}')
        except OSError:
            continue
        if target.startswith('socket:['):
            found.add(int(target[8:-1]))
    return found


def listeners(port):
    """The inodes of the TCP sockets listening on the port number, on any address, IPv4 or IPv6: the one scan of the interlock
    (`holds_listener`) and of the port choice (`free_port`)."""
    return {inode for state, local, _, inode in tcp_sockets() if state == '0A' and local == port}


def holds_listener(port, pid):
    """Every TCP listener on the port (any address, IPv4 or IPv6) is a socket the process holds, and there is one."""
    listening = listeners(port)
    try:
        return bool(listening) and listening <= socket_inodes(pid)
    except OSError:
        return False


def owned_listener(port, pid):
    """Credentials and probes go only to a port that the process this run started holds alone, checked right before."""
    if not holds_listener(port, pid):
        raise Refused(f'port {port} is not held by process {pid} alone')


def time_wait(port):
    """TCP sockets in TIME_WAIT with the port as source or destination."""
    return sum(1 for state, local, remote, _ in tcp_sockets() if state == '06' and port in (local, remote))


def spawn(args, **options):
    """A process of this run in its own session, with a pidfd taken at once: its identity for every later signal."""
    process = subprocess.Popen(args, start_new_session=True, **options)
    process.pidfd = os.pidfd_open(process.pid)
    return process


def send(pidfd, signum):
    """Signals exactly the process the pidfd was opened for; False once it has exited (a reused PID is never hit)."""
    try:
        signal.pidfd_send_signal(pidfd, signum)
        return True
    except ProcessLookupError:
        return False


def gone(pidfd, seconds):
    """Whether the process exited within `seconds` (a pidfd polls readable on exit, also for a non-child)."""
    poller = select.poll()
    poller.register(pidfd, select.POLLIN)
    return bool(poller.poll(seconds * 1000))


def stop_group(process, grace):
    """TERM to the process (identified by its pidfd), KILL after `grace` seconds; both waits bounded. The processes this run
    starts are single processes (the packaged wrappers exec the executable)."""
    if send(process.pidfd, signal.SIGTERM):
        try:
            process.wait(timeout=grace)
        except subprocess.TimeoutExpired:
            send(process.pidfd, signal.SIGKILL)
            process.wait(timeout=KILL_WAIT_S)


# ---------------------------------------------------------------- cluster

class Cluster:
    """The run's own PostgreSQL 18 cluster (nix/postgres/provider.py's init and provisioning: the roles' CONNECTION LIMIT
    and role settings). Every operation first checks that the data directory is this run's and that a running
    postmaster is this run's (postmaster.pid names this data directory and port)."""
    def __init__(self, root, out):
        self.root, self.bin = root, Path(os.environ['PG_BIN'])
        self.state = root.path / 'pg'
        self.data, self.socket = self.state / 'data', self.state / 'socket'
        self.config, self.hba, self.manifest = root.path / 'postgresql.conf', root.path / 'pg_hba.conf', root.path / 'provider.json'
        self.secrets = {name: root.path / 'secrets' / name for name in SERVICES}
        self.log = out / 'postgres.log'
        self.admin = pwd.getpwuid(os.getuid()).pw_name
        self.port = free_port()
        self.standby, self.pidfd, self.postmaster = False, None, None

    def owned_data(self):
        self.root.owned(self.data)
        provider = self.state / 'ponygirls-provider-v1'
        if not provider.is_file() or provider.read_text() != 'postgresql-18\n':
            raise Refused(f'{self.state} is not a cluster this run initialized')
        pid_file = self.data / 'postmaster.pid'
        if pid_file.exists():
            lines = pid_file.read_text().splitlines()
            if len(lines) < 4 or Path(lines[1]) != self.data or lines[3].strip() != str(self.port):
                raise Refused(f'{pid_file} names another data directory or port')

    def init(self):
        if not closed(self.port):
            raise Refused(f'PostgreSQL port {self.port} is taken')
        databases = {name: dict(name=name, user=name, schemas=['public', 'manure'] if name == 'manure' else ['public'], passwordFile=str(self.secrets[name]),
                                createPassword=True, maxConnections=ROLE_LIMITS[name], workMem=WORK_MEM, **ROLE_TIMEOUTS[name]) for name in SERVICES}
        self.manifest.write_text(json.dumps(dict(stateDirectory=str(self.state), port=self.port, adminRole=self.admin, postgresBin=str(self.provider_bin()),
                                                 adminReserve=SUPERUSER_RESERVED, databases=databases)))
        self.hba.write_text(f'local all "{self.admin}" peer\n' + ''.join(f'local {name} {name} scram-sha-256\n' for name in SERVICES) + 'local all all reject\n'
                            + ''.join(f'host {name} {name} 127.0.0.1/32 scram-sha-256\n' for name in SERVICES)
                            + 'host all all 0.0.0.0/0 reject\nhost all all ::/0 reject\n')
        settings = dict(listen_addresses="'127.0.0.1'", port=self.port, unix_socket_directories=f"'{self.socket}'", unix_socket_permissions='0700',
                        hba_file=f"'{self.hba}'", password_encryption="'scram-sha-256'", max_connections=MAX_CONNECTIONS,
                        superuser_reserved_connections=SUPERUSER_RESERVED, shared_buffers="'128MB'", work_mem=f"'{WORK_MEM}'", wal_level="'replica'",
                        lc_messages="'C'", log_timezone="'UTC'", log_line_prefix="'%m [%p] %q%u@%d '", logging_collector='off')
        self.config.write_text(''.join(f'{key} = {value}\n' for key, value in settings.items()))
        self.provider('init')
        self.start()
        for name in SERVICES:
            self.provider('provision', name)

    def provider_bin(self):
        """The provider's PostgreSQL tools: PG_BIN's, except a psql that sends the provider's TCP password probe
        (`-h 127.0.0.1`) to this run's private Unix socket instead (scram-sha-256 for the role there), so the role's
        password never reaches a TCP listener."""
        tools = self.root.owned(self.root.path / 'provider-bin')
        tools.mkdir(mode=0o700)
        for entry in self.bin.iterdir():
            if entry.name != 'psql':
                (tools / entry.name).symlink_to(entry)
        psql = tools / 'psql'
        psql.write_text(f'''#!{shutil.which('bash')}
args=()
while (($#)); do
  if [[ $1 == -h && ${{2-}} == 127.0.0.1 ]]; then args+=(-h '{self.socket}'); shift 2; else args+=("$1"); shift; fi
done
exec '{self.bin / 'psql'}' "${{args[@]}}"
''')
        psql.chmod(0o700)
        return tools

    def provider(self, *args):
        result = subprocess.run([sys.executable, str(REPO / 'nix/postgres/provider.py'), args[0], str(self.manifest), *args[1:]], capture_output=True, text=True,
                                timeout=180, env=clean_env())
        assert result.returncode == 0, f'provider {args[0]}: {result.stderr[-500:]}'

    def ctl(self, *args):
        self.owned_data()
        result = subprocess.run([str(self.bin / 'pg_ctl'), '-D', str(self.data), *args], stdin=subprocess.DEVNULL, stdout=subprocess.PIPE,
                                stderr=subprocess.STDOUT, text=True, timeout=PG_CTL_S + 30, env=clean_env())
        assert result.returncode == 0, f'pg_ctl {args[0]}: {result.stdout[-800:]}'
        return result.stdout

    def options(self, standby):
        return f'-c config_file={self.config}' + (' -c hot_standby=off' if standby else '')

    def running(self):
        """This run's postmaster runs: the identity captured when it started is alive (pg_ctl status would probe the
        number in postmaster.pid)."""
        self.owned_data()
        return self.pidfd is not None and not gone(self.pidfd, 0)

    def start(self, standby=False):
        """pg_ctl start (it signals nothing), then the new postmaster's identity is captured."""
        self.owned_data()
        if not closed(self.port):
            raise Refused(f'PostgreSQL port {self.port} is taken')
        if standby:
            (self.data / 'standby.signal').write_text('')
        self.ctl('start', '-l', str(self.log), '-o', self.options(standby), '-w', '-t', str(PG_CTL_S))
        self.standby = standby
        self.capture()

    def capture(self):
        """A pidfd of the postmaster pg_ctl just started: postmaster.pid's PID whose command line names this run's
        configuration file, checked again after opening. Every later signal to the postmaster goes through it."""
        pid = self.pid()
        mine = lambda: Path(f'/proc/{pid}/cmdline').read_bytes().split(b'\0').count(f'config_file={self.config}'.encode()) == 1
        assert pid is not None and mine(), 'the started postmaster is not identifiable as this run\'s'
        pidfd = os.pidfd_open(pid)
        if not mine():
            os.close(pidfd)
            raise AssertionError('the postmaster changed while its identity was taken')
        self.pidfd, self.postmaster = pidfd, pid

    def identified(self):
        """The captured postmaster identity; without one nothing is signalled (Refused)."""
        self.owned_data()
        if self.pidfd is None:
            raise Refused('no postmaster identity captured by this run: not signalled')
        return self.pidfd

    def stop(self, mode='fast'):
        """pg_ctl stop's shutdown request (fast SIGINT, immediate SIGQUIT) through the captured identity, then its exit
        awaited; a postmaster.pid without a captured identity is refused."""
        self.owned_data()
        if self.pidfd is None and not (self.data / 'postmaster.pid').exists():
            return
        if send(self.identified(), SHUTDOWN_SIGNALS[mode]):
            assert gone(self.pidfd, PG_CTL_S), f'the postmaster did not stop within {PG_CTL_S} s'
        os.close(self.pidfd)
        self.pidfd = self.postmaster = None

    def restart(self, mode, down=0.0):
        """pg_ctl restart's two steps: the shutdown through the captured identity, then a start with the same options;
        `down` > 0 (supplementary runs only) keeps the cluster stopped that many seconds between the two."""
        self.stop(mode)
        if down > 0:
            time.sleep(down)
        self.start(self.standby)

    def promote(self):
        """pg_ctl promote's protocol through the captured identity: the promote file, SIGUSR1; then the end of recovery."""
        (self.data / 'promote').write_text('')
        assert send(self.identified(), signal.SIGUSR1), 'the postmaster is gone'
        deadline = now() + PG_CTL_S
        while True:
            try:
                if self.sql('postgres', 'SELECT pg_is_in_recovery()')[0][0] == 'f':
                    break
            except AssertionError:
                pass
            assert now() < deadline, f'recovery did not end within {PG_CTL_S} s of the promotion'
            time.sleep(POLL_S)
        self.standby = False

    def primary(self):
        """Running as a primary (pg_ctl restart is always given the normal options)."""
        if self.running() and not self.standby:
            return
        self.stop()
        (self.data / 'standby.signal').unlink(missing_ok=True)
        self.start()

    def as_standby(self):
        if self.running() and self.standby:
            return
        self.stop()
        self.start(standby=True)

    def pid(self):
        self.owned_data()
        pid_file = self.data / 'postmaster.pid'
        return int(pid_file.read_text().split('\n', 1)[0]) if pid_file.exists() else None

    def psql(self, database):
        return [str(self.bin / 'psql'), '-X', '-q', '-At', '-F', '|', '-v', 'ON_ERROR_STOP=1', '-h', str(self.socket), '-p', str(self.port), '-U', self.admin,
                '-d', database]

    def sql(self, database, query, timeout=SQL_S):
        """Rows of an administrator query over this cluster's own socket (peer authentication)."""
        self.owned_data()
        result = subprocess.run([*self.psql(database), '-f', '-'], input=query + ';\n', capture_output=True, text=True, timeout=timeout,
                                env=clean_env(PGCONNECT_TIMEOUT='5', PGOPTIONS='-c statement_timeout=0'))
        assert result.returncode == 0, f'administrator query: {result.stderr[-500:]}'
        return [line.split('|') for line in result.stdout.splitlines()]

    def owned_port(self):
        """A role password goes over TCP only to a port that the identified postmaster holds alone."""
        if not send(self.identified(), 0) or not holds_listener(self.port, self.postmaster):
            raise Refused(f'port {self.port} is not held by this run\'s postmaster')

    def login_state(self, role):
        """How the cluster answers a new login as the role over TCP: 'ok' or the SQLSTATE of psql's failure text. The role's
        password goes only to a port that the identified postmaster holds alone."""
        self.owned_port()
        result = subprocess.run([str(self.bin / 'psql'), '-X', '-qAt', '-w', '-h', '127.0.0.1', '-p', str(self.port), '-U', role, '-d', role, '-c', 'SELECT 1'],
                                capture_output=True, text=True, timeout=30, env=clean_env(PGCONNECT_TIMEOUT='5', PGPASSWORD=self.secrets[role].read_text().strip()))
        if result.returncode == 0:
            return 'ok'
        return next((state for text, state in LOGIN_STATES if text in result.stderr), 'other: ' + result.stderr.strip()[-200:])

    def log_offset(self):
        return self.log.stat().st_size if self.log.exists() else 0

    def log_since(self, offset):
        with self.log.open('rb') as file:
            file.seek(offset)
            return file.read().decode(errors='replace')

    def events(self, offset):
        """The trigger functions' events since the offset: wall time, backend pid, kind, sessions, seconds, statement_timeout."""
        found = []
        for line in self.log_since(offset).splitlines():
            match = EVENT.match(line)
            if match:
                at = datetime.datetime.strptime(match[1], '%Y-%m-%d %H:%M:%S.%f').replace(tzinfo=datetime.UTC).timestamp()
                found.append(dict(wall=at, pid=int(match[2]), kind=match[3], sessions=set(filter(None, match[4].split(','))), seconds=float(match[5]),
                                  timeout=match[6]))
        return found

    def shutdown(self):
        """Stops this run's postmaster through its captured identity: fast, else immediate, else KILL. True once none of
        this run runs; False (nothing signalled, the root kept) for a postmaster.pid without a captured identity."""
        if not self.data.exists():
            return True
        self.owned_data()
        if self.pidfd is None:
            if (self.data / 'postmaster.pid').exists():
                note('cleanup: a postmaster.pid without a postmaster identity captured by this run: nothing signalled')
                return False
            return True
        for mode in ('fast', 'immediate'):
            try:
                self.stop(mode)
                return True
            except AssertionError as error:
                note(f'stop -m {mode}: {error}')
        return self.forced_stop()

    def forced_stop(self):
        """KILL through the pidfd taken at the postmaster's start; True once it is gone. Without that identity nothing is
        signalled and the caller keeps the root."""
        if self.pidfd is None:
            note('cleanup: no identity of a postmaster of this run was taken: nothing signalled')
            return False
        return not send(self.pidfd, signal.SIGKILL) or gone(self.pidfd, PG_CTL_S)

    def log_lines(self, offset):
        """(wall time, process pid, text after the prefix) of every server-log line since the offset."""
        found = []
        for line in self.log_since(offset).splitlines():
            match = LOG_LINE.match(line)
            if match:
                found.append((datetime.datetime.strptime(match[1], '%Y-%m-%d %H:%M:%S.%f').replace(tzinfo=datetime.UTC).timestamp(), int(match[2]), match[3]))
        return found

    def marker(self, offset, pid, text, after):
        """Wall time of the first line `text` (exact) the process `pid` logged at or after `after`, else None."""
        return next((at for at, line_pid, line in self.log_lines(offset) if line_pid == pid and line == text and at >= after), None)


# ---------------------------------------------------------------- service processes

class Service:
    """One service process this run started: `serve CONFIG`, its own process group, output lines with their monotonic and
    wall arrival times (ANSI stripped), a log file in the run's output directory."""
    def __init__(self, run, name, label, config, port):
        self.run, self.name, self.label, self.port = run, name, label, port
        self.config = config
        self.config_path = run.root.owned(run.root.path / 'svc' / f'{label}-{name}.json')
        self.config_path.parent.mkdir(mode=0o700, exist_ok=True)
        self.config_path.write_text(json.dumps(config))
        self.config_path.chmod(0o600)
        self.lines, self.lock, self.exited, self.code = [], threading.Lock(), None, None
        self.log = (run.out / f'case{label}-{name}.log').open('a', buffering=1)
        self.started = now()
        self.process = spawn([str(run.packages[name] / 'bin' / f'{name}-server'), 'serve', str(self.config_path)], stdin=subprocess.DEVNULL,
                             stdout=subprocess.PIPE, stderr=subprocess.PIPE, cwd=str(run.home), env=run.service_env)
        self.pid = self.process.pid
        run.processes.append(self)
        self.readers = [threading.Thread(target=self.read, args=(stream, label), daemon=True) for stream, label in ((self.process.stdout, 'out'), (self.process.stderr, 'err'))]
        for reader in self.readers:
            reader.start()
        threading.Thread(target=self.wait, daemon=True).start()

    def read(self, stream, label):
        for raw in iter(stream.readline, b''):
            text = ANSI.sub('', raw.decode(errors='replace').rstrip('\n'))
            at, wall = now(), time.time()
            with self.lock:
                self.lines.append((at, wall, label, text))
            self.log.write(f'{at - self.run.t0:9.3f} {label} {text}\n')

    def wait(self):
        self.code = self.process.wait()
        self.exited = now()

    def alive(self):
        return self.process.poll() is None

    def find(self, pattern):
        with self.lock:
            return [(at, wall, label, text, match) for at, wall, label, text in self.lines for match in [pattern.search(text)] if match]

    def ready_at(self):
        found = self.find(READY[self.name])
        return found[0][0] if found else None

    def ready_wall(self):
        found = self.find(READY[self.name])
        return found[0][1] if found else None

    def limits(self):
        return self.config['databaseLimits'] if self.name == 'chronicle' else self.config['database']['limits']

    def summary(self):
        return dict(pid=self.pid, port=self.port, aliveAtCheck=self.alive(), exitCode=self.code,
                    exitedAfterSeconds=None if self.exited is None else round(self.exited - self.started, 3))

    def stop(self):
        try:
            stop_group(self.process, STOP_GRACE_S)
        finally:
            for reader in self.readers:
                reader.join(timeout=10)
            self.log.close()


class Trio(dict):
    """The three services of one case, started at once."""
    def __init__(self, run, label, ports=None, chronicle_limits=None, chronicle_indexing=None, limits=None):
        super().__init__()
        ports = ports or {name: free_port() for name in SERVICES}
        limits = limits or {}
        configs = dict(chronicle=run.chronicle_config(ports['chronicle'], {**limits, **(chronicle_limits or {})}, chronicle_indexing or {}),
                       haystack=run.haystack_config(ports['haystack'], limits), manure=run.manure_config(ports['manure'], limits))
        for name in SERVICES:
            self[name] = Service(run, name, label, configs[name], ports[name])
        self.started = min(service.started for service in self.values())

    def wait_ready(self, deadline):
        while now() < deadline and not all(s.ready_at() is not None for s in self.values()) and any(s.alive() for s in self.values() if s.ready_at() is None):
            time.sleep(POLL_S)
        return {name: s.ready_at() for name, s in self.items()}

    def wait_exit(self, deadline):
        while now() < deadline and any(s.alive() for s in self.values()):
            time.sleep(POLL_S)

    def stop(self):
        for service in self.values():
            service.stop()


# ---------------------------------------------------------------- clients

def ueba_body(response):
    """Even a 503 must be a service answer, not a proxy or a legacy client/server exchange."""
    if response.getheader('Content-Type', '').strip().lower() != MEDIA_TYPE:
        return None
    body = response.read(PROBE_REPLY_BYTES + 1)
    return None if len(body) > PROBE_REPLY_BYTES or response.length else body


def call(port, method, path, body=None, headers=(), timeout=30):
    """(status or exception class name, body bytes or None, headers) on a new connection. Only MCP speaks JSON."""
    mcp = path == '/mcp'
    fields = {'Connection': 'close', 'Accept': 'application/json, text/event-stream' if mcp else MEDIA_TYPE, **dict(headers)}
    if body is not None:
        fields['Content-Type'] = 'application/json' if mcp else MEDIA_TYPE
    connection = http.client.HTTPConnection('127.0.0.1', port, timeout=timeout)
    try:
        connection.request(method, path, body=body, headers=fields)
        with connection.getresponse() as response:
            return response.status, response.read() if mcp else ueba_body(response), response.getheaders()
    except (OSError, http.client.HTTPException) as error:
        return type(error).__name__, None, []
    finally:
        connection.close()


def decoded(body, decoder, *args):
    """A refused payload is a malformed answer; losing the codec process is a harness failure."""
    if body is None:
        return None
    try:
        return decoder(*args, body)
    except (ValueError, TypeError):
        return None


def dig(value, *keys):
    """value[key][key]… through JSON objects only; None when a level has another shape (a malformed reply is an outcome)."""
    for key in keys:
        if not isinstance(value, dict):
            return None
        value = value.get(key)
    return value


def failure_code(value):
    """The code of a Chronicle/Haystack `Failure` body ({code, message, …}), else None."""
    return value['code'] if isinstance(value, dict) and isinstance(value.get('code'), str) and isinstance(value.get('message'), str) else None


def refused_outcome(status, code, expected='unavailable'):
    """HTTP 503 whose structured failure code is the expected one: 'unavailable'; anything else names status and code."""
    return 'unavailable' if status == 503 and code == expected else f'other:{status}:{code}'


def status_result(value):
    """A `Status` result of IngestStatus ({"Status": {"result": {"jobs": [...], "total": n}}})."""
    inner = value.get('Status', {}).get('result') if isinstance(value, dict) and isinstance(value.get('Status'), dict) else None
    return isinstance(inner, dict) and isinstance(inner.get('jobs'), list) and isinstance(inner.get('total'), int)


def manure_protocol():
    """The tree's generated Manure client protocol (stdlib only)."""
    if str(REPO / 'manure') not in sys.path:
        sys.path.insert(0, str(REPO / 'manure'))
    from manure import current_protocol
    return current_protocol


def uuid7():
    stamp, rest = int(time.time() * 1000).to_bytes(6, 'big'), os.urandom(10)
    return str(uuid.UUID(bytes=stamp + bytes([0x70 | rest[0] & 0x0f, rest[1], 0x80 | rest[2] & 0x3f]) + rest[3:10]))


class WebSocket:
    """Masked UEBA messages out, binary messages (possibly fragmented) and control frames in. A refused upgrade
    keeps its status and structured body."""
    def __init__(self, wire, port, path, headers, timeout):
        self.wire = wire
        self.socket = socket.create_connection(('127.0.0.1', port), timeout=timeout)
        self.response = http.client.HTTPResponse(self.socket)
        key = base64.b64encode(os.urandom(16)).decode()
        extra = ''.join(f'{name}: {value}\r\n' for name, value in headers)
        try:
            self.socket.sendall((f'GET {path} HTTP/1.1\r\nHost: 127.0.0.1:{port}\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Key: {key}\r\n'
                                 f'Sec-WebSocket-Version: 13\r\nAccept: {MEDIA_TYPE}\r\n{extra}\r\n').encode())
            self.response.begin()
            self.status = self.response.status
            self.body = None if self.status == 101 else ueba_body(self.response)
        except BaseException:
            self.close()
            raise

    def exact(self, n):
        # Stay on the same reader: parsing the upgrade may already have buffered part of the first frame.
        data = self.response.fp.read(n)
        if len(data) != n:
            raise ConnectionError('closed')
        return data

    def frame(self, opcode, payload):
        mask, length = os.urandom(4), len(payload)
        if length > 65535:
            raise ValueError('oversized probe frame')
        header = bytes([0x80 | opcode]) + (bytes([0x80 | length]) if length < 126 else bytes([0x80 | 126]) + length.to_bytes(2, 'big'))
        self.socket.sendall(header + mask + bytes(b ^ mask[i % 4] for i, b in enumerate(payload)))

    def receive(self):
        """('message', value), ('malformed', None) or ('close', code)."""
        message, continuation = bytearray(), False
        while True:
            first, second = self.exact(2)
            opcode, length = first & 0x0f, second & 0x7f
            if first & 0x70 or second & 0x80:
                return 'malformed', None
            if opcode == 1:
                self.frame(8, (1003).to_bytes(2, 'big'))
                return 'malformed', None
            if opcode in (8, 9, 10):
                if not first & 0x80 or length > 125:
                    return 'malformed', None
            elif opcode != (0 if continuation else 2):
                return 'malformed', None
            else:
                length = int.from_bytes(self.exact(2 if length == 126 else 8), 'big') if length >= 126 else length
                if length > PROBE_REPLY_BYTES - len(message):
                    return 'malformed', None
            payload = self.exact(length)
            if opcode == 8:
                return 'close', int.from_bytes(payload[:2], 'big') if len(payload) >= 2 else None
            if opcode == 9:
                self.frame(10, payload)
                continue
            if opcode == 10:
                continue
            message += payload
            if first & 0x80:
                return 'message', decoded(bytes(message), self.wire.decode, 'chronicle', 'ServerEnvelope')
            continuation = True

    def send(self, request, operation):
        envelope = dict(requestId=request, operation=operation)
        if 'Hello' in operation:
            self.frame(2, self.wire.encode('chronicle', 'ArchiveHelpOffer', dict(envelope, wantArchiveReader=False)))
        else:
            self.frame(2, self.wire.encode('chronicle', 'ClientEnvelope', envelope))

    def call(self, operation):
        """('result', the result of this request's envelope), ('close', code) or ('malformed', None) for a message that is
        not an envelope with a result object; server Pings are answered."""
        request = str(uuid.uuid4())
        self.send(request, operation)
        while True:
            kind, value = self.receive()
            if kind == 'close':
                return 'close', value
            if not (isinstance(value, dict) and isinstance(value.get('result'), dict)):
                return 'malformed', None
            if 'Ping' in value['result']:
                self.send(value['requestId'], {'Pong': value['result']['Ping']})
            elif value['requestId'] == request:
                return 'result', value['result']

    def close(self):
        self.response.close()
        self.socket.close()


class Clients:
    """The requests that need the database, per service, against one started trio: Chronicle REST (GET /api/ingest/uploads,
    bearer), MCP (ingest_status), WS (Hello + IngestStatus); Haystack item GET; Manure ListArtifacts. Each answers an
    outcome: 'ok' only for the decoded success branch (correlated request id where the protocol has one), 'unavailable…'
    only for the decoded structured unavailability, 'other:…' for anything else (a reply of another shape included). The
    seconds run from the request (after the port check) through the decoded outcome (r7), unrounded. Before each request
    the service's port is checked to be held by the process this run started."""
    def __init__(self, run, trio):
        self.run, self.trio = run, trio
        if run.wire is None:
            run.wire = UebaFixture()
        self.wire = run.wire
        # Case 6: only the Haystack worker uses the bridge; its request is constant across both 1,000-request runs.
        self.item_request = self.wire.encode('haystack', 'GetRequest', dict(key=HAYSTACK_KEY, revision=None))
        status, body, _ = call(self.port('chronicle'), 'GET', '/api/versions')
        versions = self.reply('chronicle', 'VersionInfo', status, body)
        assert status == 200 and isinstance(versions, dict) and isinstance(versions.get('supported'), list), f'chronicle /api/versions: {status}'
        self.versions = versions['supported']
        self.origin = f'http://127.0.0.1:{trio["chronicle"].port}'
        self.cookie = None
        self.protocol = manure_protocol()

    def port(self, name):
        service = self.trio[name]
        if not service.alive():
            raise Refused(f'{name} exited; its port is no longer this run\'s')
        owned_listener(service.port, service.pid)
        return service.port

    def reply(self, service, success, status, body):
        return decoded(body, self.wire.decode, service, success if status == 200 else 'Failure')

    def chronicle_rest(self, timeout=30):
        port = self.port('chronicle')
        started = now()
        status, body, _ = call(port, 'GET', '/api/ingest/uploads', headers={'Authorization': f'Bearer {self.run.chronicle_ingest}'}, timeout=timeout)
        value = self.reply('chronicle', 'UploadLimits', status, body)
        # Baboon's local projection encodes i64 as a decimal string, i32 as a number.
        if status == 200 and isinstance(value, dict) and set(value) == UPLOAD_LIMITS and all(re.fullmatch(r'\d+', str(value[k])) for k in UPLOAD_LIMITS):
            return 'ok', status, now() - started
        return refused_outcome(status, failure_code(value)), status, now() - started

    def chronicle_mcp(self, timeout=30):
        rid, port = random.randrange(1, 2 ** 31), self.port('chronicle')
        started = now()
        request = dict(jsonrpc='2.0', id=rid, method='tools/call', params=dict(name='ingest_status', arguments=dict(offset=0, limit=5)))
        status, body, _ = call(port, 'POST', '/mcp', json.dumps(request).encode(), headers={'Authorization': f'Bearer {self.run.chronicle_read}'}, timeout=timeout)
        value = decoded(body, json.loads)
        if status != 200:
            return refused_outcome(status, failure_code(value)), status, now() - started
        if not (isinstance(value, dict) and value.get('jsonrpc') == '2.0' and value.get('id') == rid and isinstance(value.get('result'), dict)):
            return 'other:200:not-a-result-for-this-id', status, now() - started
        result = value['result']
        blocks = result.get('content')
        # Exactly one text block (Chronicle's McpPresentation): any other element or a second block is another shape.
        if not (isinstance(blocks, list) and len(blocks) == 1 and isinstance(blocks[0], dict) and blocks[0].get('type') == 'text'
                and isinstance(blocks[0].get('text'), str)):
            return 'other:200:malformed-tool-result', status, now() - started
        content = decoded(blocks[0]['text'], json.loads)
        if result.get('isError') is not True and status_result(content):
            return 'ok', status, now() - started
        if result.get('isError') is True and failure_code(content) == 'unavailable':
            return 'unavailable:tool-error', status, now() - started
        return f'other:200:tool-{failure_code(content)}', status, now() - started

    def chronicle_cookie(self):
        if self.cookie is None:
            request = self.wire.encode('chronicle', 'LoginRequest', dict(login='alice', password=self.run.chronicle_password))
            status, body, headers = call(self.port('chronicle'), 'POST', '/api/login', request, headers={'Origin': self.origin})
            login = self.reply('chronicle', 'LoginResponse', status, body)
            assert status == 200 and isinstance(login, dict), f'chronicle login: {status}'
            self.cookie = next(value.split(';')[0] for name, value in headers if name.lower() == 'set-cookie' and value.startswith('chronicle_session='))
        return self.cookie

    def chronicle_ws(self, timeout=30):
        """A new socket: Hello, then IngestStatus. Unavailable: an Error envelope with code unavailable, the retryable close
        1013 (CONTRACT.md: authentication-store failures close retryably with 1013) or HTTP 503 at the upgrade with a
        Failure body coded unavailable."""
        cookie, port = self.chronicle_cookie(), self.port('chronicle')
        started = now()
        try:
            ws = WebSocket(self.wire, port, '/api/ws', [('Origin', self.origin), ('Cookie', cookie)], timeout)
        except (OSError, http.client.HTTPException) as error:
            return f'other:{type(error).__name__}', None, now() - started
        try:
            if ws.status != 101:
                code = failure_code(decoded(ws.body, self.wire.decode, 'chronicle', 'Failure'))
                return ('unavailable:http-503' if ws.status == 503 and code == 'unavailable' else f'other:http-{ws.status}:{code}'), ws.status, now() - started
            kind, value = ws.call({'Hello': {'versions': self.versions}})
            if kind == 'result' and isinstance(value.get('Hello'), dict):
                kind, value = ws.call({'IngestStatus': {'offset': 0, 'limit': 5}})
                if kind == 'result' and status_result(value):
                    return 'ok', 101, now() - started
            if kind == 'close':
                return ('unavailable:close-1013' if value == 1013 else f'other:close-{value}'), 101, now() - started
            if kind == 'malformed':
                return 'other:malformed-envelope', 101, now() - started
            if failure_code(dig(value, 'Error', 'failure')) == 'unavailable':
                return 'unavailable:error', 101, now() - started
            return 'other:' + next(iter(value), '?'), 101, now() - started
        except (OSError, ValueError, KeyError) as error:
            return f'other:{type(error).__name__}', 101, now() - started
        finally:
            ws.close()

    def haystack_headers(self):
        return {'Authorization': f'Bearer {self.run.haystack_token}', 'X-Haystack-Version': '1.0.0'}

    def haystack_item(self, timeout=30):
        port = self.port('haystack')
        started = now()
        status, body, _ = call(port, 'POST', '/api/v1/get', self.item_request, headers=self.haystack_headers(), timeout=timeout)
        value = self.reply('haystack', 'Item', status, body)
        if status == 200 and isinstance(value, dict) and value.get('key') == HAYSTACK_KEY and isinstance(value.get('revision'), int) and value['revision'] >= 1:
            return 'ok', status, now() - started
        return refused_outcome(status, failure_code(value)), status, now() - started

    def ensure_item(self):
        status, body, _ = call(self.port('haystack'), 'POST', '/api/v1/get', self.item_request, headers=self.haystack_headers())
        item = self.reply('haystack', 'Item', status, body)
        if status == 404:
            assert failure_code(item) == 'not-found', f'haystack get: {status} {failure_code(item)}'
            request = self.wire.encode('haystack', 'PutRequest', dict(key=HAYSTACK_KEY, document=dict(json=HAYSTACK_DOCUMENT), expectedRevision=0, requestId=uuid7()))
            status, body, _ = call(self.port('haystack'), 'POST', '/api/v1/put', request, headers=self.haystack_headers())
            result = self.reply('haystack', 'PutResult', status, body)
            assert status == 200 and dig(result, 'key') == HAYSTACK_KEY, f'haystack put: {status} {str(result)[:300]}'
        else:
            assert status == 200 and dig(item, 'key') == HAYSTACK_KEY and self.haystack_item()[0] == 'ok', f'haystack get: {status}'

    def manure_list(self, timeout=30):
        p, rid = self.protocol, uuid.uuid4()
        query = p.CatalogueQuery('', False, None, None, p.CatalogueSort.CreatedAt, p.SortDirection.Desc, 10, None, [], None, None)
        body = p.encode_ueba(p.ClientEnvelope(rid, p.API_VERSION, p.Command_ListArtifacts(query)))
        port = self.port('manure')
        started = now()
        status, answer, _ = call(port, 'POST', '/api/current', body, headers={'Authorization': f'Bearer {self.run.manure_token}'}, timeout=timeout)
        envelope = decoded(answer, p.decode_ueba, p.ServerEnvelope)
        if status == 200 and envelope is not None and envelope.requestId == rid and isinstance(envelope.result, p.Result_Catalogue):
            return 'ok', status, now() - started
        # A failure before the envelope is read (authentication, admission) carries the nil request id.
        code = None
        if envelope is not None and str(envelope.requestId) in (str(rid), NIL) and isinstance(envelope.result, p.Result_Error):
            code = envelope.result.failure.code.value
        return refused_outcome(status, code, 'Unavailable'), status, now() - started

    def ingest(self, payload):
        """The receipt of an ingest whose requestId matches, else None."""
        request = self.wire.encode('chronicle', 'IngestRequest', payload)
        status, body, _ = call(self.port('chronicle'), 'POST', '/api/ingest', request, headers={'Authorization': f'Bearer {self.run.chronicle_ingest}'})
        receipt = self.reply('chronicle', 'IngestReceipt', status, body)
        if (status == 200 and isinstance(receipt, dict) and receipt.get('requestId') == payload['requestId']
                and all(re.fullmatch(UUID_TEXT, str(receipt.get(key))) for key in ('sessionId', 'jobId'))):
            return receipt
        return None

    def probes(self, name):
        return dict(chronicle=dict(rest=self.chronicle_rest, mcp=self.chronicle_mcp, ws=self.chronicle_ws), haystack=dict(item=self.haystack_item),
                    manure=dict(list=self.manure_list))[name]

    def all_ok(self):
        return {f'{name}.{kind}': probe()[0] for name in SERVICES for kind, probe in self.probes(name).items()}

    def recovered(self, names, since):
        """Polls every probe of the services until each answered ok once; {probe: seconds after `since`} within the bound."""
        recovered, deadline = {}, since + RECOVER_WITHIN_S
        wanted = [(name, kind, probe) for name in names for kind, probe in self.probes(name).items()]
        while now() < deadline and len(recovered) < len(wanted):
            for name, kind, probe in wanted:
                if f'{name}.{kind}' not in recovered and probe(timeout=max(0.5, deadline - now()))[0] == 'ok' and now() <= deadline:
                    recovered[f'{name}.{kind}'] = round(now() - since, 2)
            time.sleep(POLL_S)
        return recovered, [f'{name}.{kind}' for name, kind, _ in wanted]


# ---------------------------------------------------------------- one case's verdict

class Case:
    """Mechanics conditions (the case exercised its path) and pass conditions; the verdict is INVALID if any mechanics
    condition failed, else FAIL if any pass condition failed, else PASS (case 3: INVALID without its late mechanics:
    a correlated `job held` event and committed slow publications; case 6 on SMALL: BASELINE, a measurement)."""
    def __init__(self, run, ident, rule):
        self.run, self.ident, self.rule = run, ident, rule
        self.validity, self.checks, self.notes, self.measurements, self.after = [], [], [], {}, []
        self.started = now()
        print(f'\n## case {ident}: {rule}', flush=True)

    @staticmethod
    def show(prefix, label, detail):
        print(prefix + label + (f' :: {detail}' if detail != '' else ''), flush=True)

    def valid(self, label, condition, detail=''):
        self.validity.append(dict(label=label, ok=bool(condition), detail=detail))
        self.show('mechanics ok - ' if condition else 'mechanics NOT ok - ', label, detail)
        return condition

    def check(self, label, condition, detail=''):
        self.checks.append(dict(label=label, ok=bool(condition), detail=detail))
        self.show('ok - ' if condition else 'not ok - ', label, detail)
        return condition

    def late_valid(self, label, condition, detail=''):
        """A mechanics condition judged only when every pass condition held (spec §9 case 3: `else INVALID`)."""
        self.after.append(dict(label=label, ok=bool(condition), detail=detail))
        self.show('mechanics ok - ' if condition else 'mechanics NOT ok - ', label, detail)

    def record(self, label, detail):
        """Reported, not judged."""
        self.show('recorded - ', label, detail)
        self.measurements.setdefault('recorded', []).append(dict(label=label, detail=detail))

    def note(self, message):
        self.notes.append(message)
        note(message)

    def verdict(self, baseline=False):
        if not all(v['ok'] for v in self.validity):
            return 'INVALID'
        if baseline:
            return 'BASELINE'
        if not all(c['ok'] for c in self.checks):
            return 'FAIL'
        return 'PASS' if all(v['ok'] for v in self.after) else 'INVALID'

    def result(self, baseline=False):
        verdict = self.verdict(baseline)
        print(f'case {self.ident}: {verdict} ({now() - self.started:.0f} s)', flush=True)
        return dict(case=self.ident, rule=self.rule, verdict=verdict, seconds=round(now() - self.started, 1), validity=self.validity + self.after,
                    checks=self.checks, notes=self.notes, measurements=self.measurements)


def lines_of(service, pattern):
    return [(round(at - service.started, 3), label, text) for at, _, label, text, _ in service.find(pattern)]


def failure_lines(service):
    return lines_of(service, FAILURE)


# ---------------------------------------------------------------- the run

class Run:
    def __init__(self, set_name, out, packages, calibration):
        self.set_name, self.out, self.packages, self.calibration = set_name, out, packages, calibration
        self.t0 = now()
        self.claim_order = None  # CLAIM_ORDER_VARIABLE, set by main
        self.root = Root()
        try:
            self.home = self.root.path / 'home'
            self.home.mkdir(mode=0o700)
            (self.root.path / 'tmp').mkdir(mode=0o700)
            self.service_env = dict(PATH=os.environ['PATH'], HOME=str(self.home), TMPDIR=str(self.root.path / 'tmp'), LANG='C.UTF-8')
            self.cluster = Cluster(self.root, out)
            self.processes, self.stub, self.wire = [], None, None
            self.manure_data = self.root.path / 'manure-data'
        except BaseException:
            self.root.remove()
            raise

    # -- setup

    def secret(self, name, text):
        path = self.root.owned(self.root.path / 'secrets' / name)
        path.parent.mkdir(mode=0o700, exist_ok=True)
        path.write_text(text)
        path.chmod(0o600)
        return path

    def setup(self):
        self.cluster.init()
        note(f'cluster: PostgreSQL {self.cluster.sql("postgres", "SHOW server_version")[0][0]} on port {self.cluster.port}, data {self.cluster.data}')
        roles = self.cluster.sql('postgres', "SELECT r.rolname, r.rolconnlimit, coalesce(array_to_string(s.setconfig, ','), '') FROM pg_roles r "
                                 "LEFT JOIN pg_db_role_setting s ON s.setrole=r.oid AND s.setdatabase=(SELECT oid FROM pg_database WHERE datname=r.rolname) "
                                 "WHERE r.rolname IN ('chronicle','haystack','manure') ORDER BY 1")
        note('roles: ' + json.dumps(roles))
        self.chronicle_password = secrets.token_urlsafe(24)
        self.chronicle_ingest, self.chronicle_read = secrets.token_urlsafe(32), secrets.token_urlsafe(32)
        hashed = subprocess.run([str(self.packages['chronicle'] / 'bin/chronicle-server'), 'password-hash'], input=self.chronicle_password + '\n', text=True,
                                capture_output=True, timeout=120, env=self.service_env, cwd=str(self.home))
        assert hashed.returncode == 0 and hashed.stdout.strip(), f'chronicle password-hash: {hashed.returncode}'
        self.files = dict(password_hash=self.secret('chronicle-alice', hashed.stdout.strip() + '\n'), ingest=self.secret('chronicle-ingest', self.chronicle_ingest + '\n'),
                          read=self.secret('chronicle-read', self.chronicle_read + '\n'), empty=self.secret('model-credential', ''))
        # One identity per token for the whole run: Chronicle refuses the same token value under another id.
        self.static_tokens = [dict(id=str(uuid.uuid4()), userId='alice', name='restart-ingest', scopes=['Ingest'], tokenFile=str(self.files['ingest'])),
                              dict(id=str(uuid.uuid4()), userId='alice', name='restart-read', scopes=['Read'], tokenFile=str(self.files['read']))]
        self.haystack_token, self.manure_token = (base64.urlsafe_b64encode(os.urandom(32)).rstrip(b'=').decode() for _ in range(2))
        self.files.update(haystack_hash=self.secret('haystack-bot.sha256', hashlib.sha256(self.haystack_token.encode('ascii')).hexdigest() + '\n'),
                          manure_hash=self.secret('manure-operator.sha256', hashlib.sha256(self.manure_token.encode('utf-8')).hexdigest() + '\n'))
        self.manure_data.mkdir(mode=0o700)
        self.start_stub()

    def start_stub(self):
        """Chronicle's stub models: the STUB server of chronicle/scripts/upload-bounds.py (read from the tree, not executed), on a
        number of the port choice like every service of the run (the STUB's fifth argument; without it the STUB asks the kernel)."""
        tree = ast.parse((REPO / 'chronicle/scripts/upload-bounds.py').read_text())
        code = next(ast.literal_eval(node.value) for node in tree.body if isinstance(node, ast.Assign) and any(getattr(t, 'id', None) == 'STUB' for t in node.targets))
        stub = self.root.path / 'stub'
        stub.mkdir(mode=0o700)
        (stub / 'delay').write_text('0')
        (stub / 'shape').write_text('default')
        port = free_port()
        self.stub = spawn([sys.executable, '-c', code, str(DIMENSIONS), str(stub / 'delay'), str(stub / 'port'), str(stub / 'shape'), str(port)],
                          stdin=subprocess.DEVNULL)
        deadline = now() + 30
        while not (stub / 'port').exists() or not (stub / 'port').read_text():
            assert self.stub.poll() is None and now() < deadline, f'stub model server start on port {port}: ' + (
                'no port file within 30 s' if self.stub.poll() is None else f'it exited with status {self.stub.returncode} (its own error is on stderr)')
            time.sleep(0.1)
        self.stub_port = int((stub / 'port').read_text())
        assert self.stub_port == port, f'the stub model server listens on {self.stub_port}, not on the number it was given ({port})'
        owned_listener(self.stub_port, self.stub.pid)
        note(f'stub models on port {self.stub_port}')

    # -- configurations

    def jdbc(self, name):
        return f'jdbc:postgresql://127.0.0.1:{self.cluster.port}/{name}'

    def chronicle_config(self, port, limits, indexing):
        config = json.loads((REPO / 'chronicle/config.example.json').read_text())
        config.update(listenHost='127.0.0.1', listenPort=port, allowedOrigin=f'http://127.0.0.1:{port}', secureCookies=False, allowInsecureHttp=False,
                      jdbcUrl=self.jdbc('chronicle'), databaseUser='chronicle', databasePasswordFile=str(self.cluster.secrets['chronicle']),
                      databaseLimits={**LIMITS['chronicle'], **limits},
                      users=[dict(id='alice', login='alice', passwordHashFile=str(self.files['password_hash']), enabled=True)], staticTokens=self.static_tokens)
        if indexing:
            config['indexing'] = dict(annotationSessions=4, embeddingRequests=8, embeddingBatchSize=16, **indexing)  # Core.scala IndexingCapacity.defaults
        if self.claim_order:
            config.setdefault('indexing', {})['claimOrder'] = self.claim_order
        stub = f'http://127.0.0.1:{self.stub_port}'
        # The request policy stays the example file's: since the policy is an object of the configuration (identity,
        # responseTokens, body), a start refuses the bare name this harness gave before (`stage=config`).
        config['annotation'].update(endpoint=stub + '/v1/chat/completions', credentialFile=str(self.files['empty']), model='stub-annotation', revision='restart-acceptance',
                                    timeoutSeconds=60, maxResponseBytes=1048576)
        config['embedding'].update(endpoint=stub + '/v1/embeddings', credentialFile=str(self.files['empty']), model='stub-embedding', revision='restart-acceptance',
                                   dimensions=DIMENSIONS, sendDimensions=False, timeoutSeconds=60, maxResponseBytes=4 * 1024 * 1024)
        return config

    def haystack_config(self, port, limits):
        config = json.loads((REPO / 'haystack/docs/scala-config.example.json').read_text())
        config.update(listenHost='127.0.0.1', listenPort=port, webRoot=None, authReloadMs=HAYSTACK_AUTH_RELOAD_MS)
        config['auth'].update(cookieSecure=False, allowedHosts=['127.0.0.1'], allowedOrigins=[f'http://127.0.0.1:{port}'], insecureHttpOrigins=[],
                              rateLimit=dict(windowMs=60000, max=GENEROUS_RATE),
                              users=[dict(id='bot', type='agent', displayName='Bot', enabled=True, tokens=[dict(id='default', hashFile=str(self.files['haystack_hash']))])])
        config['database'] = dict(jdbcUrl=self.jdbc('haystack'), user='haystack', passwordFile=str(self.cluster.secrets['haystack']), limits={**LIMITS['haystack'], **limits})
        return config

    def manure_config(self, port, limits):
        return dict(data_dir=str(self.manure_data), api_origin=f'http://127.0.0.1:{port}', listen_address='127.0.0.1', port=port, content_mode='path', content_suffix='',
                    loopback_dev=True, dashboard_dir=None, unlock_shell_dir=None, viewer_dir=None, rate_limit_per_min=GENEROUS_RATE,
                    users=[dict(id='operator', type='human', tokens=[dict(id='primary', hashFile=str(self.files['manure_hash']))])],
                    database=dict(jdbcUrl=self.jdbc('manure'), user='manure', passwordFile=str(self.cluster.secrets['manure']), limits={**LIMITS['manure'], **limits}))

    # -- teardown

    def cleanup(self):
        """Every step runs whatever an earlier one raised; the root is removed only once no postmaster of it runs."""
        steps = [(f'{getattr(p, "name", "process")} {p.pid}', p.stop) for p in reversed(self.processes)]
        if self.stub is not None:
            steps.append((f'stub {self.stub.pid}', lambda: stop_group(self.stub, KILL_WAIT_S)))
        if self.wire is not None:
            steps.append(('Baboon fixture', self.wire.close))
        for label, step in steps:
            try:
                step()
            except Exception as error:
                note(f'cleanup: stopping {label}: {type(error).__name__}: {error}')
        try:
            stopped = self.cluster.shutdown()
        except Exception as error:
            stopped = False
            note(f'cleanup: cluster: {type(error).__name__}: {error}')
        if stopped:
            self.root.remove()
        else:
            note(f'cleanup: a postmaster of {self.cluster.data} may still run; root kept')


def started_trio(run, case, label, **options):
    """A trio started with the database up, ready within the mechanics bound, its clients; None (case INVALID) otherwise."""
    trio = Trio(run, label, **options)
    ready = trio.wait_ready(trio.started + START_READY_S)
    if not case.valid(f'the three services start and print their ready lines within {START_READY_S} s', all(ready.values()),
                      {name: None if at is None else round(at - trio[name].started, 1) for name, at in ready.items()}):
        for name, service in trio.items():
            case.note(f'{name} failure lines: {failure_lines(service)}')
        return trio, None
    return trio, Clients(run, trio)


# ---------------------------------------------------------------- cases 1, 2b, 2, 5

def case_1(run):
    case = Case(run, '1', 'Before PostgreSQL: cluster stopped, start the three, start PostgreSQL after 10 s -> one `database-wait code=jdbc-08001` '
                          'line each, ready within 30 s of the PostgreSQL start.')
    run.cluster.stop()
    case.valid('the cluster is stopped and its port refuses connections when the services start', not run.cluster.running() and closed(run.cluster.port))
    trio = Trio(run, '1')
    try:
        sleep_until(trio.started + PG_DELAY_S)
        case.note(f'services alive at +{PG_DELAY_S} s: { {name: s.alive() for name, s in trio.items()} }')
        pg_started, offset, requested = now(), run.cluster.log_offset(), time.time()
        run.cluster.primary()
        accepting = run.cluster.marker(offset, run.cluster.postmaster, READY_TO_ACCEPT, requested - 1)
        case.valid(f'PostgreSQL started {PG_DELAY_S} s after the services, logged `ready to accept connections` and accepts logins',
                   accepting is not None and run.cluster.login_state('chronicle') == 'ok', f'the start returned after {now() - pg_started:.1f} s')
        ready = trio.wait_ready(pg_started + READY_AFTER_PG_S)
        for name, service in trio.items():
            waits = lines_of(service, WAIT)
            case.check(f'{name}: exactly one `database-wait code=jdbc-08001` line', len(waits) == 1 and WAIT.search(waits[0][2])[2] == 'jdbc-08001', waits)
            at = ready[name]
            wall = service.ready_wall()
            case.check(f'{name}: ready after PostgreSQL logged `ready to accept connections` and within {READY_AFTER_PG_S} s of the start',
                       at is not None and accepting is not None and wall > accepting and at - pg_started <= READY_AFTER_PG_S,
                       dict(readyAfterPgStartSeconds=None if at is None else round(at - pg_started, 2),
                            readyAfterAcceptingSeconds=None if wall is None or accepting is None else round(wall - accepting, 3), process=service.summary(),
                            failureLines=failure_lines(service), readyLines=lines_of(service, WAIT_READY)))
    finally:
        trio.stop()
    return case.result()


def case_2b(run):
    case = Case(run, '2b', 'During 57P03, never promoted: `startWaitMs` 10000 -> exit 1 within 10-11 s, one `stage=database-wait` line.')
    run.cluster.as_standby()
    case.valid('the standby (hot_standby=off) answers a new login with 57P03 before the services start', run.cluster.login_state('chronicle') == '57P03')
    trio = Trio(run, '2b', limits=dict(startWaitMs=SHORT_WAIT_MS))
    try:
        trio.wait_exit(trio.started + CASE_2B_OBSERVE_S)
        case.valid('the standby still answers 57P03 after the services ended', run.cluster.login_state('chronicle') == '57P03')
        for name, service in trio.items():
            elapsed = None if service.exited is None else service.exited - service.started
            case.check(f'{name}: exit 1 within {EXIT_WINDOW_S[0]:.0f}-{EXIT_WINDOW_S[1]:.0f} s of its start',
                       service.code == 1 and elapsed is not None and EXIT_WINDOW_S[0] <= elapsed <= EXIT_WINDOW_S[1], service.summary())
            waits = [line for line in failure_lines(service) if FAILURE.search(line[2])[2] == 'database-wait']
            case.check(f'{name}: exactly one `stage=database-wait` line', len(waits) == 1, dict(stageLines=waits, failureLines=failure_lines(service)))
    finally:
        trio.stop()
    return case.result()


def case_2(run):
    case = Case(run, '2', 'During 57P03: standby with `hot_standby=off`, promote after 15 s -> one `code=jdbc-57P03` line each, ready within 30 s '
                          'after promote.')
    run.cluster.as_standby()
    case.valid('the standby (hot_standby=off) answers a new login with 57P03 before the services start', run.cluster.login_state('chronicle') == '57P03')
    trio = Trio(run, '2')
    try:
        sleep_until(trio.started + PROMOTE_AFTER_S)
        case.valid(f'the standby still answers 57P03 at +{PROMOTE_AFTER_S} s', run.cluster.login_state('chronicle') == '57P03')
        case.note(f'services alive at +{PROMOTE_AFTER_S} s: { {name: s.alive() for name, s in trio.items()} }')
        promoted, offset, requested = now(), run.cluster.log_offset(), time.time()
        run.cluster.promote()
        accepting = run.cluster.marker(offset, run.cluster.postmaster, READY_TO_ACCEPT, requested - 1)
        case.valid('promoted: the postmaster logged `ready to accept connections` (recovery ended), recovery is off and logins work',
                   accepting is not None and run.cluster.sql('postgres', 'SELECT pg_is_in_recovery()')[0][0] == 'f' and run.cluster.login_state('chronicle') == 'ok',
                   f'the promotion ended after {now() - promoted:.1f} s')
        ready = trio.wait_ready(promoted + READY_AFTER_PROMOTE_S)
        for name, service in trio.items():
            waits = lines_of(service, WAIT)
            case.check(f'{name}: exactly one `database-wait code=jdbc-57P03` line', len(waits) == 1 and WAIT.search(waits[0][2])[2] == 'jdbc-57P03', waits)
            at = ready[name]
            wall = service.ready_wall()
            case.check(f'{name}: ready after recovery ended (`ready to accept connections`) and within {READY_AFTER_PROMOTE_S} s of the promotion',
                       at is not None and accepting is not None and wall > accepting and at - promoted <= READY_AFTER_PROMOTE_S,
                       dict(readyAfterPromoteSeconds=None if at is None else round(at - promoted, 2),
                            readyAfterRecoveryEndSeconds=None if wall is None or accepting is None else round(wall - accepting, 3), process=service.summary(),
                            failureLines=failure_lines(service), readyLines=lines_of(service, WAIT_READY)))
    finally:
        trio.stop()
        run.cluster.primary()
    return case.result()


def case_5(run):
    case = Case(run, '5', 'Occupied port: a listener on each port -> exit 1 within 60 s, one `stage=bind code=address-in-use ... port=<p>` line.')
    run.cluster.primary()
    held = {}
    for name in SERVICES:
        listener = socket.socket()
        listener.bind(('127.0.0.1', free_port()))
        listener.listen(1)
        held[name] = listener
    ports = {name: listener.getsockname()[1] for name, listener in held.items()}
    trio = None
    try:
        trio = Trio(run, '5', ports=ports)
        trio.wait_exit(trio.started + BIND_EXIT_S)
        for name, service in trio.items():
            case.valid(f'{name}: this run\'s listener held port {ports[name]} throughout', holds_listener(ports[name], os.getpid()))
            elapsed = None if service.exited is None else service.exited - service.started
            case.check(f'{name}: exit 1 within {BIND_EXIT_S} s', service.code == 1 and elapsed is not None and elapsed <= BIND_EXIT_S, service.summary())
            failures = failure_lines(service)
            bind = re.compile(rf'^{name} failure stage=bind code=address-in-use .* port={ports[name]}$')
            case.check(f'{name}: exactly one failure line, `stage=bind code=address-in-use ... port={ports[name]}`',
                       len(failures) == 1 and bind.search(failures[0][2]) is not None, failures)
    finally:
        if trio is not None:
            trio.stop()
        for listener in held.values():
            listener.close()
    return case.result()


# ---------------------------------------------------------------- case 6

def database_stats(run):
    rows = run.cluster.sql('postgres', "SELECT datname, sessions, xact_commit + xact_rollback FROM pg_stat_database WHERE datname IN ('chronicle','haystack','manure')")
    return {row[0]: dict(sessions=int(row[1]), transactions=int(row[2])) for row in rows}


def backends(run):
    rows = run.cluster.sql('postgres', "SELECT usename, count(*) FROM pg_stat_activity WHERE usename IN ('chronicle','haystack','manure') GROUP BY 1")
    return {name: 0 for name in SERVICES} | {row[0]: int(row[1]) for row in rows}


class Sampler:
    """Calls `sample` every `period` seconds on a thread until stopped: (query start, completion, value) per sample; a
    failed sample is recorded as its error."""
    def __init__(self, sample, period):
        self.samples, self.stopping = [], threading.Event()
        self.thread = threading.Thread(target=self.loop, args=(sample, period), daemon=True)
        self.thread.start()

    def loop(self, sample, period):
        while not self.stopping.is_set():
            started = now()
            try:
                value = sample()
            except Exception as error:
                value = dict(error=type(error).__name__)
            self.samples.append((started, now(), value))
            self.stopping.wait(max(0.0, period - (now() - started)))

    def stop(self):
        self.stopping.set()
        self.thread.join(timeout=SQL_S + 10)
        return self.samples


def sampling_gaps(samples, start, end, span=SAMPLE_SPAN_S):
    """Where successful samples [(query start, completion, value)] fail to cover [start, end] (r7): no sample completed at
    or before `start`, none started at or after `end`, or between those two a sample's query start and the next one's
    completion more than `span` apart (each snapshot lies inside its query). Empty = covered."""
    ordered = sorted((s for s in samples if 'error' not in s[2]), key=lambda s: s[0])
    first = max((i for i, s in enumerate(ordered) if s[1] <= start), default=None)
    last = min((i for i, s in enumerate(ordered) if s[0] >= end), default=None)
    gaps = ([] if first is not None else ['no sample completed before the start']) + ([] if last is not None else ['no sample started after the end'])
    if gaps:
        return gaps
    return [dict(fromSeconds=round(a - start, 3), spanSeconds=round(b - a, 3)) for (a, _, _), (_, b, _) in zip(ordered[first:last], ordered[first + 1:last + 1])
            if b - a > span]


def requests_run(clients):
    """1,000 database requests per service (WORKLOAD), the three services concurrently, each sequentially on its own
    thread: outcome counts and wall time per service."""
    work = dict(chronicle=clients.chronicle_mcp, haystack=clients.haystack_item, manure=clients.manure_list)
    results = {}

    def one(name):
        started, outcomes = now(), {}
        for _ in range(REQUESTS):
            if now() > started + REQUEST_RUN_S:
                break
            try:
                outcome = work[name]()[0]
            except Refused as refused:
                outcome = f'refused:{refused}'
            outcomes[outcome] = outcomes.get(outcome, 0) + 1
        results[name] = dict(outcomes=outcomes, seconds=round(now() - started, 1))
    threads = [threading.Thread(target=one, args=(name,), daemon=True) for name in SERVICES]
    for thread in threads:
        thread.start()
    for thread in threads:
        thread.join(timeout=REQUEST_RUN_S + 60)
    return results


def snapshot(run, label):
    """Raw counters at one instant: pg_stat_database per service database and TIME_WAIT to/from the cluster port."""
    return dict(label=label, t=now(), wall=time.time(), databases=database_stats(run), timeWait=time_wait(run.cluster.port))


def delta(later, earlier, name, key='sessions'):
    return later['databases'][name][key] - earlier['databases'][name][key]


def load_calibration(path):
    """T of a SMALL run's case 6 (background-corrected request sessions per run kind and service) — only a BASELINE of the
    same WORKLOAD with positive values."""
    return calibration_of(json.loads(Path(path).read_bytes()))


def calibration_of(report):
    """load_calibration's T of a parsed SMALL report."""
    assert report.get('set') == 'SMALL', 'not a SMALL run'
    six = next(case for case in report['cases'] if case['case'] == '6')
    assert six['verdict'] == 'BASELINE', f'its case 6 is {six["verdict"]}'
    measured = six['measurements']
    assert measured['workload'] == WORKLOAD, 'another workload'
    calibration = {phase: {name: measured['derived'][phase][name]['requestSessions'] for name in SERVICES} for phase in ('cold', 'warm')}
    assert all(value > 0 for phases in calibration.values() for value in phases.values()), f'non-positive T: {calibration}'
    return calibration


def registered_calibration(path):
    """(T, source) of the calibration rule set r7 registered: any other file, or the registered one changed, is refused.
    One read: the digest is checked on the bytes T is parsed from."""
    assert path, 'RESTART_ACC_CALIBRATION is not set'
    given = Path(path).resolve(strict=True)
    assert given == Path(REGISTERED_CALIBRATION['path']).resolve(), f'{given} is not the calibration of rule set {RULE_SET}: {REGISTERED_CALIBRATION["path"]}'
    data = given.read_bytes()
    digest = hashlib.sha256(data).hexdigest()
    assert digest == REGISTERED_CALIBRATION['sha256'], f'{given} changed since rule set {RULE_SET} registered it: sha256 {digest}'
    return calibration_of(json.loads(data)), dict(path=str(given), sha256=digest, registered=True)


def case_6(run):
    case = Case(run, '6', 'Connections per 1,000 transactions (SMALL baseline, POOL): workers idle; 1,000 requests per service (Chronicle MCP '
                          '`ingest_status`, Haystack item GET, Manure list); cold and warm runs; sessions x 1000 / T and TIME_WAIT to the PostgreSQL '
                          'port. POOL pass: warm delta 0, cold <= P (10/6/6), backends per role <= P at every 1 s sample, no 53300.')
    run.cluster.primary()
    offset = run.cluster.log_offset()
    sampler = Sampler(lambda: backends(run), BACKEND_SAMPLE_S)
    snapshots, trio = [], None
    # This run's own sessions to each service database inside the cold count (pg_stat_database counts every session; r7).
    harness = {name: 0 for name in SERVICES}
    try:
        time.sleep(PGSTAT_FLUSH_S)
        snapshots.append(snapshot(run, 'beforeStart'))
        trio, clients = started_trio(run, case, '6')
        if clients is None:
            return case.result()
        clients.ensure_item()
        busy = run.cluster.sql('chronicle', "SELECT count(*) FROM ch_jobs WHERE state IN ('Queued','Running')")[0][0]
        harness['chronicle'] += 1
        case.valid('workers idle: no Chronicle job Queued or Running', busy == '0', busy)
        time.sleep(PGSTAT_FLUSH_S)
        snapshots.append(snapshot(run, 'ready'))
        time.sleep(IDLE_S)
        snapshots.append(snapshot(run, 'idle'))
        runs = {}
        for phase in ('cold', 'warm'):
            answered = requests_run(clients)
            requests_end = now()
            peak = time_wait(run.cluster.port)
            time.sleep(PGSTAT_FLUSH_S)
            snapshots.append(snapshot(run, phase) | dict(timeWaitRightAfterRequests=peak))
            runs[phase] = answered
    finally:
        samples = sampler.stop()
        if trio is not None:
            trio.stop()
    start, ready, idle, cold, warm = snapshots
    rate = {name: delta(idle, ready, name) / (idle['t'] - ready['t']) for name in SERVICES}
    derived = dict(startup={name: dict(sessions=delta(ready, start, name), transactions=delta(ready, start, name, 'transactions')) for name in SERVICES},
                   backgroundSessionsPerSecond={name: round(rate[name], 3) for name in SERVICES},
                   coldFromStart={name: delta(cold, start, name) for name in SERVICES})
    derived['harnessSessions'] = harness
    derived['coldFromStartServices'] = {name: derived['coldFromStart'][name] - harness[name] for name in SERVICES}
    calibration = run.calibration or {}
    for phase, before, after in (('cold', idle, cold), ('warm', cold, warm)):
        derived[phase] = {}
        for name in SERVICES:
            sessions = delta(after, before, name)
            background = rate[name] * (after['t'] - before['t'])
            row = dict(sessions=sessions, transactions=delta(after, before, name, 'transactions'), backgroundSessions=round(background, 1),
                       requestSessions=round(sessions - background, 1), **runs[phase].get(name, dict(outcomes={}, seconds=None)))
            denominator = calibration.get(phase, {}).get(name) if run.set_name in POOL_JUDGED else row['requestSessions']
            row['calibratedTransactions'] = denominator
            row['sessionsPer1000Transactions'] = round(row['requestSessions'] * 1000 / denominator, 1) if denominator and denominator > 0 else None
            derived[phase][name] = row
            case.valid(f'{phase}: {name} answered all {REQUESTS} requests with its decoded success', row['outcomes'] == {'ok': REQUESTS}, row['outcomes'])
    server_log = run.cluster.log_since(offset)
    peaks = {name: max((value.get(name, 0) for _, _, value in samples if 'error' not in value), default=None) for name in SERVICES}
    gaps = sampling_gaps(samples, trio.started, requests_end)
    rejected = TOO_MANY.findall(server_log) + [text for service in (trio or {}).values() for _, _, _, text, _ in service.find(re.compile('53300'))]
    raw = [dict(label=s['label'], secondsAfterCaseStart=round(s['t'] - start['t'], 1), wall=round(s['wall'], 3), databases=s['databases'], timeWait=s['timeWait'],
                **({'timeWaitRightAfterRequests': s['timeWaitRightAfterRequests']} if 'timeWaitRightAfterRequests' in s else {})) for s in snapshots]
    case.measurements = dict(workload=WORKLOAD, snapshots=raw, derived=derived, backendsPeak=peaks, backendSamples=len(samples),
                             sampleErrors=sum(1 for _, _, v in samples if 'error' in v), rejections53300=rejected[:20],
                             sampleCoverage=dict(fromSeconds=round(trio.started - start['t'], 3), toSeconds=round(requests_end - start['t'], 3),
                                                 spanLimitSeconds=SAMPLE_SPAN_S, gaps=gaps[:20]),
                             backendSampleSeconds=[[round(a - start['t'], 3), round(b - start['t'], 3)] for a, b, _ in samples],
                             calibrationSource=run.calibration_source if run.set_name in POOL_JUDGED else 'this run (T = its own background-corrected sessions)')
    case.valid(f'backends sampled every {BACKEND_SAMPLE_S} s from before the start, without error', samples and not any('error' in v for _, _, v in samples), len(samples))
    case.valid(f'backend samples cover the start through the end of the warm run: no span over {SAMPLE_SPAN_S} s from a sample\'s query start to '
               'the next one\'s completion', not gaps, gaps[:5])
    case.valid('background measured over the idle window', idle['t'] - ready['t'] >= IDLE_S, round(idle['t'] - ready['t'], 1))
    note('case 6 measurements: ' + json.dumps(dict(derived=derived, timeWait=[(s['label'], s['timeWait']) for s in raw], backendsPeak=peaks)))
    if run.set_name in POOL_JUDGED:
        for name in SERVICES:
            warm_delta = delta(warm, cold, name)
            case.check(f'{name}: warm sessions delta 0', warm_delta == 0, warm_delta)
            case.check(f'{name}: cold sessions (from before the start through the cold run, minus this run\'s own) <= P + {START_PROBES} (R-b start probe) = '
                       f'{POOL_SIZE[name] + START_PROBES}', derived['coldFromStartServices'][name] <= POOL_SIZE[name] + START_PROBES,
                       dict(coldFromStartServices=derived['coldFromStartServices'][name], coldFromStart=derived['coldFromStart'][name], harness=harness[name],
                            startup=derived['startup'][name]['sessions'], coldRun=derived['cold'][name]['sessions']))
            case.check(f'{name}: backends of its role <= P = {POOL_SIZE[name]} at every sample', peaks[name] is not None and peaks[name] <= POOL_SIZE[name], peaks[name])
        case.check('no 53300 (server log, service output)', not rejected, rejected[:5])
    return case.result(baseline=run.set_name not in POOL_JUDGED)


# ---------------------------------------------------------------- case 4

LATCHED_PROBE = dict(chronicle='rest', haystack='item', manure='list')


class Latch:
    """A superuser transaction of this run holding ACCESS EXCLUSIVE on every table of one service database, so that the
    service's next transaction waits on a lock: a live backend of its role to terminate (case 4)."""
    def __init__(self, run, database):
        self.run, self.name = run, f'restart-acc-latch-{database}'
        tables = [row[0] for row in run.cluster.sql(database, "SELECT format('%I.%I', schemaname, tablename) FROM pg_tables "
                                                              "WHERE schemaname NOT IN ('pg_catalog', 'information_schema')")]
        assert tables, f'{database} has no tables to latch'
        run.cluster.owned_data()
        self.process = spawn([*run.cluster.psql(database)], stdin=subprocess.PIPE, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, text=True,
                             env=clean_env(PGCONNECT_TIMEOUT='5', PGAPPNAME=self.name))
        self.pid = self.process.pid
        run.processes.append(self)
        self.process.stdin.write(f"SET lock_timeout = '{LATCH_S}s';\nBEGIN;\nLOCK TABLE {', '.join(tables)} IN ACCESS EXCLUSIVE MODE;\n")
        self.process.stdin.flush()
        deadline = now() + LATCH_S + 5
        while self.granted() < len(tables):
            assert self.process.poll() is None and now() < deadline, f'latch on {database} not granted'
            time.sleep(POLL_S)

    def granted(self):
        return int(self.run.cluster.sql('postgres', "SELECT count(*) FROM pg_locks l JOIN pg_stat_activity a USING (pid) WHERE l.granted "
                                                    f"AND l.mode = 'AccessExclusiveLock' AND l.locktype = 'relation' AND a.application_name = '{self.name}'")[0][0])

    def stop(self):
        """ROLLBACK and quit; if psql does not end, its backend is terminated and its group stopped."""
        if self.process.poll() is None:
            try:
                self.process.stdin.write('ROLLBACK;\n\\q\n')
                self.process.stdin.close()
                self.process.wait(timeout=KILL_WAIT_S)
            except (OSError, subprocess.TimeoutExpired):
                self.run.cluster.sql('postgres', f"SELECT pg_terminate_backend(pid) FROM pg_stat_activity WHERE application_name = '{self.name}'")
                stop_group(self.process, KILL_WAIT_S)


class Inflight:
    """One probe on its own thread (it waits on the latch's lock); its outcome once it returned."""
    def __init__(self, probe):
        self.result = None
        self.thread = threading.Thread(target=self.run, args=(probe,), daemon=True)
        self.thread.start()

    def run(self, probe):
        try:
            self.result = probe(timeout=INFLIGHT_S)
        except Refused as refused:
            self.result = (f'refused:{refused}', None, None)

    def join(self):
        self.thread.join(timeout=INFLIGHT_S + 5)
        return None if self.result is None else dict(outcome=self.result[0], status=self.result[1], seconds=None if self.result[2] is None else round(self.result[2], 3))


def backends_of(run, roles):
    names = ','.join(f"'{role}'" for role in roles)
    return {int(pid): dict(role=role, wait=wait) for pid, role, wait in
            run.cluster.sql('postgres', f"SELECT pid, usename, coalesce(wait_event_type, '') FROM pg_stat_activity WHERE usename IN ({names})")}


def terminate(run, pids):
    """{pid: whether pg_terminate_backend ended it within TERMINATE_WAIT_MS} (it returns false for a backend already gone)."""
    if not pids:
        return {}
    listed = ','.join(str(pid) for pid in pids)
    return {int(pid): ok == 't' for pid, ok in
            run.cluster.sql('postgres', f'SELECT pid, pg_terminate_backend(pid, {TERMINATE_WAIT_MS}) FROM unnest(ARRAY[{listed}]::int[]) AS pid')}


def vanished(run, pids):
    deadline, listed = now() + VANISH_S, ','.join(str(pid) for pid in pids) or '0'
    while now() < deadline:
        if run.cluster.sql('postgres', f'SELECT count(*) FROM pg_stat_activity WHERE pid IN ({listed})')[0][0] == '0':
            return True
        time.sleep(POLL_S)
    return False


def terminate_latched(run, case, clients, roles, label, fence=None):
    """Latches every role's database, fires one of its service's probes (it waits on the lock: a live backend of the role),
    optionally fences (`fence()`: NOLOGIN), terminates the roles' backends (with a fence: repeatedly until none remains,
    spec §10), verifies the targets vanished, releases the latches. Mechanics: a latched backend per role, terminated by
    pg_terminate_backend; all targets gone; with a fence zero remain. Returns the instant termination was verified."""
    latches, inflight = [], {}
    try:
        for role in roles:
            latches.append(Latch(run, role))
        inflight = {role: Inflight(clients.probes(role)[LATCHED_PROBE[role]]) for role in roles}
        waiting, deadline = {}, now() + LATCH_S
        while now() < deadline:
            waiting = {role: {pid for pid, b in backends_of(run, (role,)).items() if b['wait'] == 'Lock'} for role in roles}
            if all(waiting.values()):
                break
            time.sleep(POLL_S)
        case.valid(f'{label}: a backend of each role waits on the latch (a live session to terminate)', all(waiting.get(role) for role in roles),
                   {role: sorted(pids) for role, pids in waiting.items()})
        if fence is not None:
            fence()
        targets, results, rounds, deadline = {}, {}, 0, now() + ZERO_SESSIONS_S
        while True:
            current = backends_of(run, roles)
            if rounds and (fence is None or not current or now() > deadline):
                break
            targets.update(current)
            results.update(terminate(run, list(current)))
            rounds += 1
            if fence is not None:
                time.sleep(POLL_S)
        remaining = len(backends_of(run, roles))
        latched_ok = all(results.get(pid) for pids in waiting.values() for pid in pids)
        case.valid(f'{label}: every latched backend ended by pg_terminate_backend', latched_ok and any(waiting.values()),
                   dict(targets={pid: dict(role=b['role'], wait=b['wait'], terminated=results.get(pid)) for pid, b in targets.items()}, rounds=rounds))
        case.valid(f'{label}: every terminated backend is gone from pg_stat_activity', vanished(run, list(targets)), sorted(targets))
        if fence is not None:
            case.valid(f'{label}: no session of the role remains (verified after {rounds} round(s))', remaining == 0, remaining)
        return now()
    finally:
        for latch in latches:
            latch.stop()
        answers = {role: flight.join() for role, flight in inflight.items()}
        if answers:
            case.record(f'{label}: answers of the probes that waited on the latch', answers)


def fenced_judgment(answers, bound):
    """(passed, summary) of one probe type's fenced answers (r7): at least one, every one unavailable and its unrounded
    elapsed time (request through decoded outcome) within the bound; values are rounded only in the summary."""
    late = [a for a in answers if a['elapsed'] > bound]
    wrong = [a for a in answers if not a['outcome'].startswith('unavailable') or a['elapsed'] > bound]
    summary = dict(answers=len(answers), outcomes=sorted({a['outcome'] for a in answers}), slowest=max((round(a['elapsed'], 3) for a in answers), default=None),
                   late=len(late), boundSeconds=bound, firstOther=[a | dict(elapsed=round(a['elapsed'], 3)) for a in wrong[:3]])
    return bool(answers) and not wrong, summary


def case_4(run):
    pool = run.set_name in POOL_JUDGED
    case = Case(run, '4', 'Terminate, fence, unfence: terminate all three roles\' sessions; then per role the §10 fence procedure for 30 s, then '
                          '`LOGIN` -> while fenced: REST/HTTP 503 (Chronicle REST, Haystack, Manure), Chronicle WS `unavailable`, MCP tool error '
                          '`unavailable` (or bearer phase 503), each within queueTimeout + connectTimeout + 1 s; 200 within 15 s after `LOGIN`; PIDs '
                          'unchanged. [review r1: termination, fencing and recovery without a restart on every set; the fenced response '
                          f'contract on POOL only (r7); this run: {run.set_name}]')
    run.cluster.primary()
    trio, clients = started_trio(run, case, '4')
    try:
        if clients is None:
            return case.result()
        clients.ensure_item()
        pids = {name: s.pid for name, s in trio.items()}
        healthy = clients.all_ok()
        case.valid('every probe answers ok before the terminations', all(v == 'ok' for v in healthy.values()), healthy)
        terminated = terminate_latched(run, case, clients, SERVICES, 'all three roles')
        recovered, wanted = clients.recovered(SERVICES, terminated)
        case.check(f'after the terminations every probe answers ok within {RECOVER_WITHIN_S} s (no restart)', len(recovered) == len(wanted), recovered)
        for role in SERVICES:
            limits = trio[role].limits()
            bound = (limits['queueTimeoutMs'] + limits['connectTimeoutMs']) / 1000 + ANSWER_MARGIN_S
            fenced = {}

            def nologin():
                run.cluster.sql('postgres', f'ALTER ROLE "{role}" NOLOGIN')
                assert run.cluster.sql('postgres', f"SELECT rolcanlogin FROM pg_roles WHERE rolname = '{role}'")[0][0] == 'f', 'NOLOGIN not committed'
                fenced['at'] = now()  # the 30 s run from the confirmed commit
            terminate_latched(run, case, clients, (role,), f'{role} fence', fence=nologin)
            case.valid(f'{role}: a new login is refused with 28000', run.cluster.login_state(role) == '28000')
            answers = []
            while now() < fenced['at'] + FENCE_S:
                for kind, probe in clients.probes(role).items():
                    outcome, status, seconds = probe(timeout=bound + 30)
                    answers.append(dict(probe=kind, atSeconds=round(now() - fenced['at'], 2), outcome=outcome, status=status, elapsed=seconds))
                time.sleep(PROBE_PERIOD_S)
            sleep_until(fenced['at'] + FENCE_S)
            unfenced = now()
            run.cluster.sql('postgres', f'ALTER ROLE "{role}" LOGIN')
            case.valid(f'{role}: answers were collected while fenced', len(answers) >= len(clients.probes(role)), len(answers))
            for kind in clients.probes(role):
                passed, summary = fenced_judgment([a for a in answers if a['probe'] == kind], bound)
                if pool:
                    case.check(f'{role} fenced: every {kind} answer is unavailable within {bound:.0f} s', passed, summary)
                else:
                    case.record(f'{role} fenced: {kind} answers (SMALL: recorded, the contract is judged on POOL)', summary)
            recovered, wanted = clients.recovered((role,), unfenced)
            case.check(f'{role}: every probe of the service answers ok within {RECOVER_WITHIN_S} s after LOGIN (no restart)', len(recovered) == len(wanted), recovered)
        case.check('PIDs unchanged: the three processes started for the case are still running',
                   all(s.alive() and s.pid == pids[name] for name, s in trio.items()), {name: s.summary() for name, s in trio.items()})
        return case.result()
    finally:
        try:
            for role in SERVICES:
                run.cluster.sql('postgres', f'ALTER ROLE "{role}" LOGIN')
        finally:
            trio.stop()


# ---------------------------------------------------------------- case 3

def seconds_text(milliseconds):
    """PostgreSQL's display of a statement_timeout set in milliseconds."""
    return f'{milliseconds // 1000}s' if milliseconds % 1000 == 0 else f'{milliseconds}ms'


SLOW_SEARCH_ROWS = f'''
CREATE TABLE IF NOT EXISTS restart_acc_control(seconds double precision NOT NULL);
INSERT INTO restart_acc_control SELECT {TRIGGER_S} WHERE NOT EXISTS (SELECT FROM restart_acc_control);
CREATE OR REPLACE FUNCTION restart_acc_slow_search_rows() RETURNS trigger LANGUAGE plpgsql SECURITY DEFINER
  SET search_path = public SET log_min_messages = 'log' AS $$
DECLARE sessions text; pause double precision; timeout text;
BEGIN
  SELECT coalesce(string_agg(DISTINCT session_id::text, ','), '') INTO sessions FROM inserted;
  IF sessions = '' THEN
    RETURN NULL;  -- a statement inserting no row (Chronicle's start-up backfill in 002.sql) is not a publication
  END IF;
  SELECT seconds INTO pause FROM restart_acc_control;
  timeout := current_setting('statement_timeout');
  RAISE LOG 'restart-acc start sessions=% seconds=% statement_timeout=%', sessions, pause, timeout;
  BEGIN
    PERFORM pg_sleep(pause);
  EXCEPTION WHEN query_canceled THEN
    RAISE LOG 'restart-acc cancelled sessions=% seconds=% statement_timeout=%', sessions, pause, timeout;
    RAISE;
  END;
  RAISE LOG 'restart-acc done sessions=% seconds=% statement_timeout=%', sessions, pause, timeout;
  RETURN NULL;
END $$;
DROP TRIGGER IF EXISTS restart_acc_slow_search_rows ON ch_search_chunks;
CREATE TRIGGER restart_acc_slow_search_rows AFTER INSERT ON ch_search_chunks REFERENCING NEW TABLE AS inserted
  FOR EACH STATEMENT EXECUTE FUNCTION restart_acc_slow_search_rows();
CREATE OR REPLACE FUNCTION restart_acc_request_timeout() RETURNS trigger LANGUAGE plpgsql SECURITY DEFINER
  SET search_path = public SET log_min_messages = 'log' AS $$
BEGIN
  RAISE LOG 'restart-acc request sessions=% seconds=0 statement_timeout=%',
    (SELECT coalesce(string_agg(DISTINCT session_id::text, ','), '') FROM inserted), current_setting('statement_timeout');
  RETURN NULL;
END $$;
DROP TRIGGER IF EXISTS restart_acc_request_timeout ON ch_revisions;
CREATE TRIGGER restart_acc_request_timeout AFTER INSERT ON ch_revisions REFERENCING NEW TABLE AS inserted
  FOR EACH STATEMENT EXECUTE FUNCTION restart_acc_request_timeout()'''


def session_payload(index, tag, rng):
    """A synthetic Pi session (chronicle/eval/relevance/bridge.py's ingest shape): words from a fixed vocabulary."""
    words = ['alpha', 'basalt', 'cobalt', 'delta', 'ember', 'fjord', 'granite', 'harbor', 'iris', 'juniper', 'kelp', 'lumen', 'meadow', 'nimbus', 'onyx', 'prairie']
    messages = [dict(id=f'm{i:04d}', text=f'Synthetic restart session {index} message {i}. ' + ' '.join(rng.choice(words) for _ in range(60)), parentId=None,
                     role='user', timestamp=None, recordIndex=i) for i in range(12)]
    raw = ''.join(json.dumps(m) + '\n' for m in messages)
    digest = hashlib.sha256(raw.encode()).hexdigest()
    return dict(requestId=str(uuid.uuid4()), source=dict(collectorNamespace='restart-acceptance', discoveryRootId='synthetic', format='Pi',
                                                        producerSessionId=f'{tag}-{index:02d}', subagentId=None),
                expectedRevision=0, digest=digest, completion='Closed', redacted=False,
                metadata=dict(title=f'restart session {index}', project='restart-acceptance', workdir=None, gitRemote=None, gitBranch=None, gitCommit=None,
                              producer='synthetic', model=None, startedAt='2026-01-01T00:00:00Z', endedAt=None, tags=['synthetic']),
                messages=messages, files=[dict(path='synthetic.jsonl', sha256=digest, content=raw)])


def state_count(states, state):
    """Jobs in `state` whatever their error text (job_states keys are `State` or `State:error`)."""
    return sum(count for key, count in states.items() if key.split(':', 1)[0] == state)


def job_states(run, jobs):
    ids = ','.join(f"'{job}'" for job in jobs)
    rows = run.cluster.sql('chronicle', f"SELECT state, coalesce(error, ''), count(*) FROM ch_jobs WHERE id IN ({ids}) GROUP BY 1, 2")
    return {f'{state}:{error}' if error else state: int(count) for state, error, count in rows}


def case3_sample(run, jobs):
    row = run.cluster.sql('chronicle', "SELECT (SELECT seconds FROM restart_acc_control), "
                                       "(SELECT count(*) FROM pg_stat_activity WHERE usename='chronicle' AND wait_event='PgSleep')")[0]
    return dict(postmaster=run.cluster.pid(), triggerSeconds=float(row[0]), sleeping=int(row[1]), jobs=job_states(run, jobs))


def cohort_in_progress(run, offset, cohort, seconds):
    """Cohort publications sleeping in the trigger now: a chronicle backend in PgSleep whose latest trigger event is the
    start of a statement for a cohort session at the current sleep (`seconds`)."""
    sleeping = {int(row[0]) for row in run.cluster.sql('chronicle', "SELECT pid FROM pg_stat_activity WHERE usename='chronicle' AND wait_event='PgSleep'")}
    latest = {}
    for event in run.cluster.events(offset):
        if event['kind'] != 'request':
            latest[event['pid']] = event
    return [dict(pid=pid, sessions=sorted(latest[pid]['sessions'] & cohort), sinceWall=latest[pid]['wall']) for pid in sorted(sleeping)
            if pid in latest and latest[pid]['kind'] == 'start' and latest[pid]['sessions'] & cohort and latest[pid]['seconds'] == seconds]


def interrupted_by(run, offset, sampled, postmaster, mode, after, until):
    """The sampled publications this restart interrupted, judged on the server log against the old postmaster's own
    shutdown marker (`received <mode> shutdown request`): from its `start` event to the marker the backend logged no
    cancellation, completion, ERROR or FATAL and the postmaster reported no exit of it (an unexplained exit, e.g. an OOM
    kill, disqualifies it); after the marker a fast shutdown's FATAL from it explains its end (an immediate shutdown logs
    none); a cancellation or completion of the statement at any time up to the end of the restart (`until`) disqualifies it
    (it ended before the signal reached it). (marker wall time or None, interrupted publications)."""
    marker = run.cluster.marker(offset, postmaster, SHUTDOWN_REQUEST[mode], after)
    if marker is None:
        return None, []
    events, lines = run.cluster.events(offset), run.cluster.log_lines(offset)
    found = []
    for publication in sampled:
        pid, since = publication['pid'], publication['sinceWall']
        ended = [e['kind'] for e in events if e['pid'] == pid and e['kind'] in ('cancelled', 'done') and since <= e['wall'] <= until]
        exits = [text for at, line_pid, text in lines if since <= at <= marker and ((line_pid == pid and text.startswith(('FATAL:', 'ERROR:')))
                                                                                     or (line_pid == postmaster and f'(PID {pid})' in text))]
        explained = mode == 'immediate' or any(line_pid == pid and text == SHUTDOWN_FATAL and at >= marker for at, line_pid, text in lines)
        if not ended and not exits and explained:
            found.append(dict(pid=pid, sessions=publication['sessions'], sinceWall=round(since, 3)))
    return marker, found


def restart_hold(hold):
    """Case 3b (r7 rev 5): a hold of a publication a restart cut — stage Publication and a transient connection class: the
    statement's connection lost or the server shutting down or starting up (08xxx, 57P01-57P03), or the pool's
    `connection-unavailable`, whose line prints its last SQLSTATE (one of those here) or `sqlState=none class=JdbcFailure`."""
    return hold['stage'] == 'Publication' and (bool(RESTART_SQLSTATE.match(hold['sqlState']))
                                               or (hold['sqlState'] == 'none' and hold['errorClass'] == UNAVAILABLE_CLASS))


def rev4_hold(hold):
    """Case 3b's hold class up to rule set r7 rev 4 (r5 N6): stage Publication and a RESTART_SQLSTATE."""
    return hold['stage'] == 'Publication' and bool(RESTART_SQLSTATE.match(hold['sqlState']))


def hold_rule(revision):
    """reparse (r7 rev 5.1): the 3b hold class of a stored report's rule revision (`ruleRevision`, recorded from rev 5 on;
    absent = rev 4 or earlier)."""
    return restart_hold if revision is not None and revision >= 5 else rev4_hold


def lease_judgment(interrupted, sampled, ready):
    """Case 3b (r7 rev 5): per interrupted cohort job, its last sample before the shutdown request (`lease_until` and
    `attempts` read together; none if it was not Running then), margin = the sampled `lease_until` − the new postmaster's
    logged readiness (unrounded: judged; `marginSeconds` rounded for display only), first attempt = sampled attempts 1,
    eligible = first attempt with margin >= LEASE_MARGIN_S."""
    jobs = {}
    for job in interrupted:
        sample = sampled.get(job)
        margin = None if sample is None or ready is None else sample['leaseUntil'] - ready
        first = sample is not None and sample['attempts'] == 1
        jobs[job] = dict(sampledAttempts=None if sample is None else sample['attempts'], sampledLeaseUntil=None if sample is None else sample['leaseUntil'],
                         readiness=ready, margin=margin, marginSeconds=None if margin is None else round(margin, 1), firstAttempt=first,
                         eligible=first and margin is not None and margin >= LEASE_MARGIN_S)
    return jobs


def interrupted_verdicts(jobs, held, completed, attempts):
    """Case 3b (r7 rev 5.1): each interrupted job's outcome and verdict — held for its publication (`held`: restart_hold,
    inside the window), Complete within COMPLETE_WITHIN_S of the restart's logged readiness (`completed`: the wall time a
    poll first saw it Complete), its final attempts; an eligible job PASSes with all three (attempts 1), FAILs otherwise;
    any other job is exempt, with the reason."""
    for job, record in jobs.items():
        after = None if completed.get(job) is None or record['readiness'] is None else completed[job] - record['readiness']
        record.update(held=job in held, completeWithin=after is not None and after <= COMPLETE_WITHIN_S,
                      completeAfterReadinessSeconds=None if after is None else round(after, 1), finalAttempts=attempts.get(job))
        if record['eligible']:
            record['verdict'] = 'PASS' if record['held'] and record['completeWithin'] and record['finalAttempts'] == 1 else 'FAIL'
        else:
            record['verdict'] = ('exempt: not Running at the last sample' if record['sampledAttempts'] is None else
                                 f'exempt: not a first attempt (sampled attempts {record["sampledAttempts"]})' if not record['firstAttempt'] else
                                 'exempt: no readiness logged' if record['margin'] is None else f'exempt: margin below {LEASE_MARGIN_S} s')
    return jobs


def strict_holds(service, job_sessions):
    """`job held` lines parsed in full (every field, nextAttemptAt an ISO-8601 instant) for a cohort job: (wall, fields)."""
    return strict_holds_of([(wall, text) for _, wall, _, text, _ in service.find(HELD)], job_sessions)


def strict_holds_of(entries, job_sessions):
    """strict_holds over (arrival wall time, text) pairs: the one parser of the live run and of `reparse`."""
    found = []
    for wall, text in entries:
        match = HELD.search(text)
        if not match:
            continue
        try:
            datetime.datetime.fromisoformat(match[6])
        except ValueError:
            continue
        if match[1] in job_sessions:
            found.append(dict(wall=wall, jobId=match[1], session=job_sessions[match[1]], sqlState=match[2], errorClass=match[3], stage=match[4],
                              consecutive=int(match[5]), nextAttemptAt=match[6], line=text))
    return found


class Cohort:
    """Case 3's workload: the three services (Chronicle with request statement timeout 2 s and publication timeout 10 s), the
    triggers at 3 s, 20 synthetic sessions ingested; the cohort = their jobs (this run's receipts). Mechanics: the
    services start, 20 receipts, every cohort ingest ran with the request timeout."""
    def __init__(self, run, case, label):
        self.run, self.case, self.label = run, case, label
        self.sampler, self.timeline, self.request_timeout = None, None, seconds_text(REQUEST_STATEMENT_MS)
        self.publication_timeout = seconds_text(PUBLICATION_STATEMENT_MS)
        run.cluster.primary()
        self.trio, self.clients = started_trio(run, case, label, chronicle_limits=dict(statementTimeoutMs=REQUEST_STATEMENT_MS),
                                               chronicle_indexing=dict(publicationStatementTimeoutMs=PUBLICATION_STATEMENT_MS))
        self.ready = False
        if self.clients is None:
            return
        self.clients.ensure_item()
        self.pids = {name: s.pid for name, s in self.trio.items()}
        self.offset = run.cluster.log_offset()
        run.cluster.sql('chronicle', SLOW_SEARCH_ROWS + f';\nUPDATE restart_acc_control SET seconds = {TRIGGER_S}')
        self.rng, self.tag = random.Random(20261123), f'restart-{label}-{run.root.nonce[:8]}'
        receipts = [self.clients.ingest(session_payload(index, self.tag, self.rng)) for index in range(SESSIONS)]
        self.job_sessions = {r['jobId']: r['sessionId'] for r in receipts if r is not None}
        self.cohort, self.jobs = set(self.job_sessions.values()), list(self.job_sessions)
        if not case.valid(f'{SESSIONS} synthetic sessions ingested (receipts for these requests), one job each', len(self.cohort) == SESSIONS, len(self.cohort)):
            return
        requests = [e for e in run.cluster.events(self.offset) if e['kind'] == 'request' and e['sessions'] & self.cohort]
        case.valid(f'the request path ran with statement_timeout {self.request_timeout}: every cohort ingest\'s revision insert',
                   len({s for e in requests for s in e['sessions'] & self.cohort}) == SESSIONS and all(e['timeout'] == self.request_timeout for e in requests),
                   sorted({e['timeout'] for e in requests}))
        self.timeline = (run.out / f'case{label}-timeline.jsonl').open('a', buffering=1)
        self.sampler = Sampler(lambda: case3_sample(run, self.jobs), SAMPLE_S)
        self.ready = True

    def first_publication(self, after=0.0):
        """Mechanics: a cohort publication reaches the trigger (started at or after the wall time `after`) within the bound."""
        first, deadline = None, now() + FIRST_PUBLICATION_S
        while now() < deadline and first is None:
            first = next((e for e in self.run.cluster.events(self.offset) if e['kind'] == 'start' and e['sessions'] & self.cohort and e['wall'] >= after), None)
            time.sleep(POLL_S)
        return self.case.valid(f'a cohort publication reached the trigger within {FIRST_PUBLICATION_S} s' + (' after the restart' if after else ''), first is not None,
                               None if first is None else dict(sessions=sorted(first['sessions']), seconds=first['seconds'], statementTimeout=first['timeout']))

    def restart(self, mode, earliest, latest, origin, down=0.0):
        """One restart in its slot [origin + earliest, origin + latest]: at the first instant a cohort publication sleeps in the
        trigger, at the slot's end otherwise; the stop and the start through the captured postmaster identity. Returns the
        restart's record: sampled and interrupted publications (`interrupted_by`), markers, the sampled leases."""
        run = self.run
        sleep_until(origin + earliest)
        seconds_set = float(run.cluster.sql('chronicle', 'SELECT seconds FROM restart_acc_control')[0][0])
        while True:
            progress = cohort_in_progress(run, self.offset, self.cohort, seconds_set)
            if progress or now() >= origin + latest:
                break
            time.sleep(RESTART_POLL_S)
        failed_before = state_count(job_states(run, self.jobs), 'Failed')
        leases = {job: float(until) for job, until in run.cluster.sql('chronicle', 'SELECT id, extract(epoch FROM lease_until) FROM ch_jobs WHERE id IN ('
                                                                     + ','.join(f"'{j}'" for j in self.jobs) + ") AND state = 'Running' AND lease_until IS NOT NULL")}
        postmaster, started, started_wall = run.cluster.postmaster, now(), time.time()
        run.cluster.restart(mode, down)
        marker, interrupted = interrupted_by(run, self.offset, progress, postmaster, mode, started_wall - 1, time.time())
        ready = run.cluster.marker(self.offset, run.cluster.postmaster, READY_TO_ACCEPT, started_wall - 1)
        record = dict(mode=mode, atSeconds=round(started - origin, 1), endSeconds=round(now() - origin, 1), triggerSeconds=seconds_set,
                      postmasterBefore=postmaster, postmasterAfter=run.cluster.postmaster, shutdownMarker=marker, readyMarker=ready,
                      outageSeconds=None if marker is None or ready is None else round(ready - marker, 3), cohortInProgress=progress,
                      interrupted=interrupted, cohortFailedBefore=failed_before, leases=leases)
        self.case.note(f'restart -m {mode}: {json.dumps({k: v for k, v in record.items() if k != "leases"})}')
        return record

    def replaced(self, record, window_end=None):
        """Mechanics of one restart: its shutdown request and the new postmaster's readiness logged, the postmaster replaced
        (and, with a window, inside it at the window's sleep)."""
        inside = window_end is None or (record['triggerSeconds'] == WINDOW_TRIGGER_S and 0 <= record['atSeconds'] and record['endSeconds'] <= window_end)
        self.case.valid(f'restart -m {record["mode"]}: the old postmaster logged the shutdown request, a new one readiness'
                        + (f' (inside the fault window, trigger {WINDOW_TRIGGER_S} s)' if window_end is not None else ''),
                        inside and record['shutdownMarker'] is not None and record['readyMarker'] is not None
                        and record['postmasterAfter'] not in (None, record['postmasterBefore']),
                        {k: record[k] for k in ('atSeconds', 'endSeconds', 'triggerSeconds', 'postmasterBefore', 'postmasterAfter', 'outageSeconds')})

    def interrupted(self, record):
        """Mechanics: the restart interrupted a sampled cohort publication, unless a proven cohort failure already makes
        PASS impossible (accepted in review r2)."""
        self.case.valid(f'restart -m {record["mode"]} interrupted a sampled cohort publication (alive in the trigger until the old postmaster\'s shutdown '
                        'request, no other end logged; or a cohort job had already Failed)', record['interrupted'] or record['cohortFailedBefore'] > 0,
                        dict(interrupted=record['interrupted'], sampled=[dict(pid=p['pid'], sessions=p['sessions']) for p in record['cohortInProgress']],
                             cohortFailedBefore=record['cohortFailedBefore']))

    def settle(self, since, charged, exempt=frozenset()):
        """Pass conditions after the faults: no cohort job Failed; all Complete within the bound after `since`; (`charged`)
        every cohort job's attempts = 1 (its one completing claim: nothing charged for the transient class); every cohort
        publication statement ran with the publication timeout; PIDs unchanged; the three answer ok; a new ingest still
        runs with the request timeout. Late mechanics: every Complete job published through the 3 s trigger. Returns
        (final states, events)."""
        run, case, clients = self.run, self.case, self.clients
        final, deadline = None, since + COMPLETE_WITHIN_S
        while True:
            final = job_states(run, self.jobs)
            if state_count(final, 'Complete') + state_count(final, 'Failed') == SESSIONS or now() >= deadline or not self.trio['chronicle'].alive():
                break
            time.sleep(JOB_POLL_S)
        settled = now()
        case.check(f'0 Failed of the {SESSIONS}', state_count(final, 'Failed') == 0, final)
        case.check(f'all {SESSIONS} Complete within {COMPLETE_WITHIN_S // 60} min after the last restart',
                   state_count(final, 'Complete') == SESSIONS and settled <= deadline, dict(states=final, secondsAfterLastRestart=round(settled - since, 1)))
        attempts = {job: int(count) for job, count in run.cluster.sql('chronicle', 'SELECT id, attempts FROM ch_jobs WHERE id IN ('
                                                                        + ','.join(f"'{j}'" for j in self.jobs) + ')')}
        if charged:
            judged = {job: count for job, count in attempts.items() if job not in exempt}
            case.check('0 attempts charged: every cohort job\'s attempts = 1 (its completing claim)'
                       + (f'; {len(exempt)} job(s) out of the guarantee\'s scope exempt' if exempt else ''),
                       len(attempts) == SESSIONS and set(judged.values()) == {1},
                       dict(judged=sorted(collections_count(judged.values()).items()), exempt={job: attempts.get(job) for job in sorted(exempt)}))
        events = run.cluster.events(self.offset)
        timeouts = sorted({e['timeout'] for e in events if e['kind'] == 'start' and e['sessions'] & self.cohort})
        case.check(f'every cohort publication statement ran with statement_timeout {self.publication_timeout} (the effective publication timeout)',
                   timeouts == [self.publication_timeout], timeouts)
        case.check('PIDs unchanged: the three processes started for the case are still running',
                   all(s.alive() and s.pid == self.pids[name] for name, s in self.trio.items()), {name: s.summary() for name, s in self.trio.items()})
        alive = all(s.alive() for s in self.trio.values())
        afterwards = {'chronicle.rest': clients.chronicle_rest()[0], 'haystack.item': clients.haystack_item()[0], 'manure.list': clients.manure_list()[0]} if alive else {}
        case.check('all three answer 200 afterwards (Chronicle REST, Haystack item GET, Manure list; decoded success)',
                   afterwards and all(v == 'ok' for v in afterwards.values()), afterwards)
        probe = clients.ingest(session_payload(SESSIONS, self.tag + '-after', self.rng)) if alive else None
        after = [e for e in run.cluster.events(self.offset) if e['kind'] == 'request' and probe is not None and probe['sessionId'] in e['sessions']]
        case.check(f'the request path still runs with statement_timeout {self.request_timeout} afterwards (a new ingest\'s revision insert)',
                   bool(after) and all(e['timeout'] == self.request_timeout for e in after), [e['timeout'] for e in after])
        complete = {self.job_sessions[job] for job in self.jobs if run.cluster.sql('chronicle', f"SELECT state FROM ch_jobs WHERE id = '{job}'")[0][0] == 'Complete'}
        rows = dict(run.cluster.sql('chronicle', 'SELECT session_id, count(*) FROM ch_search_chunks WHERE session_id IN ('
                                    + ','.join(f"'{s}'" for s in self.cohort) + ') GROUP BY 1'))
        slow = {s for e in events if e['kind'] == 'done' and e['seconds'] == TRIGGER_S and e['timeout'] == self.publication_timeout
                for s in e['sessions'] & complete if int(rows.get(s, 0)) > 0}
        case.late_valid(f'every Complete job published through the {TRIGGER_S} s trigger under the {self.publication_timeout} publication timeout: a completed '
                        f'{TRIGGER_S} s sleep of its session and its search rows', complete and slow == complete, dict(complete=len(complete), throughSlowTrigger=len(slow)))
        case.measurements.update(jobs=final, attempts=sorted(collections_count(attempts.values()).items()), publicationStatementTimeouts=timeouts,
                                 triggerEvents={kind: sum(1 for e in events if e['kind'] == kind) for kind in ('start', 'cancelled', 'done', 'request')})
        return final, events

    def close(self):
        if self.sampler is not None:
            for at, _, value in self.sampler.stop():
                self.timeline.write(json.dumps(dict(t=round(at - self.run.t0, 2), **value)) + '\n')
        if self.timeline is not None:
            self.timeline.close()
        self.trio.stop()


class M1Cohort(Cohort):
    """Case 3b's workload (r7 rev 5.1; cases 3a and 3 keep Cohort exactly as in rev 4): Cohort's restart, except that it
    reads every cohort job's state, `lease_until` and `attempts` in ONE query right before the shutdown request (M1's
    sample; the jobs already Failed recorded by id), and from the restart's end polls every SAMPLE_S which cohort jobs are
    Complete (`completion`)."""
    completions = None

    def ids(self):
        return ','.join(f"'{j}'" for j in self.jobs)

    def restart(self, mode, earliest, latest, origin, down=0.0):
        run = self.run
        sleep_until(origin + earliest)
        seconds_set = float(run.cluster.sql('chronicle', 'SELECT seconds FROM restart_acc_control')[0][0])
        while True:
            progress = cohort_in_progress(run, self.offset, self.cohort, seconds_set)
            if progress or now() >= origin + latest:
                break
            time.sleep(RESTART_POLL_S)
        sample = {job: (state, until, int(attempts)) for job, state, until, attempts
                  in run.cluster.sql('chronicle', f'SELECT id, state, extract(epoch FROM lease_until), attempts FROM ch_jobs WHERE id IN ({self.ids()})')}
        failed_before = sorted(job for job, (state, _, _) in sample.items() if state == 'Failed')
        leases = {job: dict(leaseUntil=float(until), attempts=attempts) for job, (state, until, attempts) in sample.items() if state == 'Running' and until}
        postmaster, started, started_wall = run.cluster.postmaster, now(), time.time()
        run.cluster.restart(mode, down)
        self.completions = Sampler(self.complete_now, SAMPLE_S)
        marker, interrupted = interrupted_by(run, self.offset, progress, postmaster, mode, started_wall - 1, time.time())
        ready = run.cluster.marker(self.offset, run.cluster.postmaster, READY_TO_ACCEPT, started_wall - 1)
        record = dict(mode=mode, atSeconds=round(started - origin, 1), endSeconds=round(now() - origin, 1), triggerSeconds=seconds_set,
                      postmasterBefore=postmaster, postmasterAfter=run.cluster.postmaster, shutdownMarker=marker, readyMarker=ready,
                      outageSeconds=None if marker is None or ready is None else round(ready - marker, 3), cohortInProgress=progress,
                      interrupted=interrupted, cohortFailedBefore=len(failed_before), failedBeforeJobs=failed_before, leases=leases)
        self.case.note(f'restart -m {mode}: {json.dumps({k: v for k, v in record.items() if k != "leases"})}')
        return record

    def complete_now(self):
        """The cohort jobs Complete now, and the wall time after the query (no earlier than the state it read)."""
        complete = [row[0] for row in self.run.cluster.sql('chronicle', f"SELECT id FROM ch_jobs WHERE id IN ({self.ids()}) AND state = 'Complete'")]
        return dict(complete=complete, wall=time.time())

    def completion(self):
        """Stops the polls: {job: the wall time a poll first saw it Complete}."""
        first = {}
        for _, _, value in (self.completions.stop() if self.completions is not None else ()):
            for job in value.get('complete', ()):
                first.setdefault(job, value['wall'])
        return first

    def final_attempts(self):
        return {job: int(count) for job, count in self.run.cluster.sql('chronicle', f'SELECT id, attempts FROM ch_jobs WHERE id IN ({self.ids()})')}

    def close(self):
        if self.completions is not None:
            self.completions.stop()
        super().close()


def collections_count(values):
    counts = {}
    for value in values:
        counts[value] = counts.get(value, 0) + 1
    return counts


def case_3a(run):
    case = Case(run, '3a', f'SMALL scope (R-a reduced, rule set {RULE_SET}): publication slower than the request timeout after a PostgreSQL restart with the database '
                           'up -> 0 jobs terminally Failed and 0 attempts charged for the transient class. [workload of case 3: 20 sessions, '
                           '`statementTimeoutMs` 2000, `publicationStatementTimeoutMs` 10000; one `restart -m fast` right after the ingest, the database '
                           'up afterwards; r5: the trigger sleeps 12 s until the first cohort publication after the restart is cancelled (57014, a '
                           'transient failure with the database up), then 3 s]')
    work = Cohort(run, case, '3a')
    try:
        if not work.ready:
            return case.result()
        run.cluster.sql('chronicle', f'UPDATE restart_acc_control SET seconds = {WINDOW_TRIGGER_S}')
        record = work.restart('fast', 0, 0, now())
        work.replaced(record)
        ready, cancels, deadline = record['readyMarker'] or time.time(), [], now() + FIRST_PUBLICATION_S + WINDOW_TRIGGER_S
        while now() < deadline and not cancels:
            cancels = [e for e in run.cluster.events(work.offset) if e['kind'] == 'cancelled' and e['sessions'] & work.cohort
                       and e['seconds'] == WINDOW_TRIGGER_S and e['wall'] >= ready]
            time.sleep(POLL_S)
        run.cluster.sql('chronicle', f'UPDATE restart_acc_control SET seconds = {TRIGGER_S}')
        if not case.valid(f'a transient publication failure with the database up: a cohort publication after the restart\'s readiness cancelled (57014) '
                          f'while sleeping {WINDOW_TRIGGER_S} s', bool(cancels),
                          None if not cancels else dict(sessions=sorted(cancels[0]['sessions']), statementTimeout=cancels[0]['timeout'])):
            return case.result()
        work.settle(now(), charged=True)
        events = run.cluster.events(work.offset)
        cancels = [e for e in events if e['kind'] == 'cancelled' and e['sessions'] & work.cohort and e['seconds'] == WINDOW_TRIGGER_S and e['wall'] >= ready]
        session_jobs = {session: job for job, session in work.job_sessions.items()}
        failed = {session_jobs[s]: min(e['wall'] for e in cancels if s in e['sessions']) for e in cancels for s in e['sessions'] & work.cohort}
        holds = strict_holds(work.trio['chronicle'], work.job_sessions)
        held = {h['jobId'] for h in holds if h['jobId'] in failed and h['stage'] == 'Publication' and h['sqlState'] == '57014'
                and failed[h['jobId']] - 2 <= h['wall'] <= failed[h['jobId']] + CORRELATE_S}
        case.check('every cohort job whose publication was cancelled held for it: a strictly parsed `job held` line of that job, stage Publication, '
                   f'sqlState 57014, at most {CORRELATE_S} s after the cancellation', set(failed) <= held,
                   dict(cancelledJobs=sorted(failed), held=sorted(held)))
        slower = {job for job, at in failed.items() if any(e['kind'] == 'done' and work.job_sessions[job] in e['sessions'] and e['seconds'] == TRIGGER_S
                                                            and e['timeout'] == work.publication_timeout and e['wall'] > at for e in events)}
        case.check(f'every cancelled job later published at {TRIGGER_S} s under the {work.publication_timeout} publication timeout (slower than the request '
                   'timeout)', set(failed) == slower, dict(cancelledJobs=sorted(failed), publishedSlowAfterwards=sorted(slower)))
        case.measurements.update(restart={k: v for k, v in record.items() if k != 'leases'}, cancelledJobs=len(failed), holds=[h['line'] for h in holds[:5]])
        return case.result()
    finally:
        work.close()


def case_3b(run):
    case = Case(run, '3b', f'M1 scope (rule set {RULE_SET} rev {RULE_REVISION}): a PostgreSQL restart that ends at least {LEASE_MARGIN_S} s before the in-flight '
                           'job\'s lease ends charges no attempt, provided no other transaction holds that job\'s rows (held by the fixture); longer outages '
                           'charge one attempt through reclaim and can lose one paid model answer (out of the case); crashed jobs resume as today. [workload '
                           'of case 3, trigger 3 s; one `restart -m immediate` while cohort publications sleep in the trigger; restart duration and each '
                           'interrupted job\'s lease margin measured]')
    work = M1Cohort(run, case, '3b')
    try:
        if not work.ready or not work.first_publication():
            return case.result()
        record = work.restart('immediate', 0, RESTART_SLOT_S, now(), run.supplement_3b_down)
        work.replaced(record)
        work.interrupted(record)
        session_jobs = {session: job for job, session in work.job_sessions.items()}
        interrupted_jobs = sorted({session_jobs[s] for p in record['interrupted'] for s in p['sessions']})
        ready = record['readyMarker']
        # Margin = lease_until (sampled right before the restart) − the restart's end (the new postmaster's `ready to accept
        # connections`), unrounded; M1's guarantee covers a job only with a margin of at least LEASE_MARGIN_S.
        margins = {job: None if ready is None else sample['leaseUntil'] - ready for job, sample in record['leases'].items()}
        exempt = frozenset(job for job, margin in margins.items() if margin is None or margin < LEASE_MARGIN_S)
        jobs = lease_judgment(interrupted_jobs, record['leases'], ready)
        eligible = sorted(job for job, judged in jobs.items() if judged['eligible'])
        # Lead decision (r7 rev 5.1): a cohort job already Failed before the restart keeps the case FAIL (an observed failure
        # is never INVALID, review r2 C2) and is recorded; otherwise no eligible interrupted job makes the case INVALID.
        case.valid(f'an eligible interrupted job: a cohort publication interrupted (D1) and correlated to its Running cohort job, first attempt (sampled '
                   f'attempts 1) with the restart (measured {record["outageSeconds"]} s, shutdown request to readiness) ending at least {LEASE_MARGIN_S} s '
                   'before its sampled lease end, unrounded (or a cohort job already Failed before the restart: FAIL, never INVALID)',
                   bool(eligible) or record['cohortFailedBefore'] > 0,
                   dict(restartSeconds=record['outageSeconds'], leaseMarginSeconds={job: judged['marginSeconds'] for job, judged in jobs.items()},
                        sampledAttempts={job: judged['sampledAttempts'] for job, judged in jobs.items()}, eligible=eligible,
                        failedBeforeRestart=record['failedBeforeJobs']))
        work.settle(now(), charged=True, exempt=exempt)
        completed, attempts = work.completion(), work.final_attempts()
        holds = strict_holds(work.trio['chronicle'], work.job_sessions)
        held = {h['jobId'] for h in holds if record['shutdownMarker'] is not None and ready is not None and restart_hold(h)
                and record['shutdownMarker'] <= h['wall'] <= ready + CORRELATE_S}
        case.check(f'every eligible interrupted job held for its interrupted publication: a strictly parsed `job held` line of that job, stage Publication, '
                   f'a connection class (sqlState 08xxx or 57P01-57P03, or none with class {UNAVAILABLE_CLASS}: connection-unavailable), between the shutdown '
                   f'request and {CORRELATE_S} s after readiness',
                   eligible and set(eligible) <= held,
                   dict(inScope=eligible, held=sorted(held), holdsOfInterruptedJobs=[(h['jobId'], h['stage'], h['sqlState'], h['errorClass'], round(h['wall'], 3))
                                                                             for h in holds if h['jobId'] in interrupted_jobs]))
        interrupted_verdicts(jobs, held, completed, attempts)
        case.check(f'every eligible interrupted job then Complete within {COMPLETE_WITHIN_S // 60} min of the restart\'s logged readiness with attempts = 1',
                   eligible and all(jobs[job]['completeWithin'] and jobs[job]['finalAttempts'] == 1 for job in eligible),
                   {job: {k: jobs[job][k] for k in ('completeAfterReadinessSeconds', 'finalAttempts')} for job in eligible})
        case.measurements.update(restart={k: v for k, v in record.items() if k != 'leases'}, holds=[h['line'] for h in holds[:5]],
                                 leaseMarginThresholdSeconds=LEASE_MARGIN_S, interruptedJobs=jobs, failedBeforeRestart=record['failedBeforeJobs'])
        return case.result()
    finally:
        work.close()


def case_3(run):
    case = Case(run, '3', 'Restart under indexing load, publication slower than requests: 20 synthetic sessions; `statementTimeoutMs` 2000, '
                          '`publicationStatementTimeoutMs` 10000; trigger on `ch_search_chunks` 3 s per statement, 12 s for 2 min (57014); in that '
                          'window `pg_ctl restart -m fast` twice, `-m immediate` once -> 0 Failed of the 20, all Complete within 20 min after the last '
                          f'restart, >= 1 `job held` line (else INVALID), PIDs unchanged, all three 200 afterwards. [full design: retired for this batch (r7 rev 4), in no set; runs only when named and never counts, rule set {RULE_SET}]')
    work = Cohort(run, case, '3')
    try:
        if not work.ready or not work.first_publication():
            return case.result()
        window, window_wall = now(), time.time()
        run.cluster.sql('chronicle', f'UPDATE restart_acc_control SET seconds = {WINDOW_TRIGGER_S}')
        case.note(f'window opens (trigger {WINDOW_TRIGGER_S} s): {json.dumps(case3_sample(run, work.jobs))}')
        restarts = [work.restart(mode, earliest, latest, window) for earliest, latest, mode in RESTARTS]
        last_restart = now()
        sleep_until(window + WINDOW_S)
        run.cluster.sql('chronicle', f'UPDATE restart_acc_control SET seconds = {TRIGGER_S}')
        window_end, window_end_wall = now(), time.time()
        case.note(f'window closes (trigger {TRIGGER_S} s) after {window_end - window:.0f} s: {json.dumps(case3_sample(run, work.jobs))}')
        for record in restarts:
            work.replaced(record, window_end - window)
            work.interrupted(record)
        cancels = [e for e in run.cluster.events(work.offset) if e['kind'] == 'cancelled' and e['sessions'] & work.cohort and e['seconds'] == WINDOW_TRIGGER_S
                   and window_wall <= e['wall'] <= window_end_wall]
        case.valid('57014 inside the window: a cohort publication cancelled by its statement timeout while sleeping 12 s', bool(cancels),
                   dict(cancellations=len(cancels), statementTimeouts=sorted({e['timeout'] for e in cancels})))
        final, events = work.settle(last_restart, charged=False)
        holds = strict_holds(work.trio['chronicle'], work.job_sessions)
        correlated = [h for h in holds if h['stage'] == 'Publication' and h['sqlState'] == '57014'
                      and any(e['kind'] == 'cancelled' and h['session'] in e['sessions'] and e['seconds'] == WINDOW_TRIGGER_S
                              and e['timeout'] == work.publication_timeout and h['wall'] - CORRELATE_S <= e['wall'] <= h['wall'] + 2 for e in events)]
        case.measurements.update(restarts=[{k: v for k, v in r.items() if k != 'leases'} for r in restarts], holds=len(holds), correlatedHolds=len(correlated),
                                 firstHolds=[h['line'] for h in holds[:5]], holdStages=sorted({h['stage'] for h in holds}),
                                 holdSqlStates=sorted({h['sqlState'] for h in holds}), terminalTransientLines=len(lines_of(work.trio['chronicle'], TERMINAL)))
        case.late_valid('a correlated hold: a strictly parsed `job held` line of a cohort job, stage Publication, sqlState 57014, at most '
                        f'{CORRELATE_S} s after its session\'s 57014 in the trigger under the {work.publication_timeout} publication timeout',
                        bool(correlated), [h['line'] for h in correlated[:3]])
        return case.result()
    finally:
        work.close()


CASES = {'1': case_1, '2b': case_2b, '2': case_2, '5': case_5, '6': case_6, '4': case_4, '3a': case_3a, '3b': case_3b, '3': case_3}


# ---------------------------------------------------------------- self-check

SAMPLE_LINES = (  # the formats of spec §1 (R-c), §3 (R-b), §4 (R-a): raw, and as Chronicle's logger prints them
    'haystack database-wait code=jdbc-57P03',
    'manure database-wait code=jdbc-08001',
    'chronicle database-wait ready seconds=12',
    'I 2026-11-23T02:00:00.000 (DatabaseWait.scala:1)  ponygirls.runtime.DatabaseWait [1:io-compute-1] chronicle database-wait code=code=jdbc-57P03',
    'haystack failure stage=database-wait code=jdbc-57P03 error=JdbcFailure message="database-wait-timeout"',
    'chronicle failure stage=bind code=address-in-use error=BindException message="address in use" port=37267',
    'job held jobId=0193e8d5-6f5c-7a1b-8c2d-000000000001 code=database-transient sqlState=57014 class=JdbcFailure stage=Publication consecutive=1 '
    'nextAttemptAt=2026-11-23T02:01:00Z',
    'W 2026-11-23T02:00:00.000 (Models.scala:1)  chronicle.Worker.process [1:io-compute-1       ] job held jobId=claim=0193e8d5-6f5c-7a1b-8c2d-000000000001 '
    'code=code=database-transient sqlState=sql_state=08006 class=error_class=JdbcFailure stage=stage=Publication consecutive=k=2 '
    'nextAttemptAt=next=2026-11-23T02:02:00Z',
    'W 2026-11-23T02:00:00.000 (Models.scala:1)  chronicle.Worker.process [1:io-compute-1] job failed jobId=claim=0193e8d5-6f5c-7a1b-8c2d-000000000001 '
    'code=code=database-transient sqlState=sql_state=none class=error_class=LeaseLost stage=stage=Publication consecutive=k=10 nextAttemptAt=next=none',
    'haystack: ready',
    'MANURE_READY {"apiOrigin":"http://127.0.0.1:1","port":1,"pid":2}',
    '\x1b[32mI 2026-11-23T02:00:00.000 (Main.scala:83)  chronicle.Main$.serve [135:io-compute-26] chronicle listening address=server=/127.0.0.1:1 '
    'workersEnabled=workers_enabled=true\x1b[0m',
    # Chronicle's logger pads its timestamp column (07:03:47.864 followed by spaces) and other columns by a varying amount
    # (the supplementary 3b run, 07:03Z): a padded line must be found.
    'W 2026-11-23T07:03:47.864          (Models.scala:454)  \u2026onicle.Worker.holdTransient [145:io-comput\u2026blocker-36] job held '
    'jobId=claim=316c672d-85c6-4c33-95b3-d55528d8cbf7 code=code=database-transient sqlState=sql_state=08006 class=error_class=JdbcFailure '
    'stage=failure_stage=Publication consecutive=k=1 nextAttemptAt=next=2026-11-23T07:04:47.864Z',
    'W 2026-11-23T07:03:47.86   (Models.scala:416)    chronicle.Worker.process   [1:io-compute-1] job failed jobId=claim=0193e8d5-6f5c-7a1b-8c2d-000000000001 '
    'code=code=database-transient sqlState=sql_state=none class=error_class=LeaseLost stage=stage=Publication consecutive=k=10 nextAttemptAt=next=none',
    'I 2026-11-23T07:03:47.8     (Main.scala:83)  chronicle.Main$.serve [135:io-compute-26] chronicle listening address=server=/127.0.0.1:1 '
    'workersEnabled=workers_enabled=true',
    'I 2026-11-23T07:03:47.8       (DatabaseWait.scala:1)  ponygirls.runtime.DatabaseWait [1:io-compute-1] chronicle database-wait code=code=jdbc-57P03',
)
NEAR_MISSES = (  # lines no pattern may take: today's charged failure (the base's case 3 output), a failure printed as a wait, incomplete events
    'W 2026-11-23T02:54:00.503 (Models.scala:416)  chronicle.Worker.process [112:io-compute-87] job failed jobId=claim=aa295be5-2f17-48bb-b1d3-acf38e77b03f '
    'code=code=worker-fault exceptionClass=exception_class=ponygirls.runtime.JdbcFailure sqlState=sql_state=57014',
    'haystack database-wait code=jdbc-57P03 error=JdbcFailure',
    'job held jobId=0193e8d5-6f5c-7a1b-8c2d-000000000001 code=database-transient sqlState=57014 class=JdbcFailure stage=Publication consecutive=1',
    'note: chronicle job held jobId=0193e8d5-6f5c-7a1b-8c2d-000000000001 code=database-transient sqlState=57014 class=JdbcFailure stage=Publication '
    'consecutive=1 nextAttemptAt=2026-11-23T02:01:00Z',
    'job held jobId=not-a-uuid code=database-transient sqlState=57014 class=JdbcFailure stage=Publication consecutive=1 nextAttemptAt=2026-11-23T02:01:00Z',
    # padded forms of real near misses stay untaken: today's charged worker-fault failure, a hold without nextAttemptAt
    'W 2026-11-23T07:03:47.864          (Models.scala:416)  chronicle.Worker.process [112:io-compute-87] job failed jobId=claim=aa295be5-2f17-48bb-b1d3-acf38e77b03f '
    'code=code=worker-fault exceptionClass=exception_class=ponygirls.runtime.JdbcFailure sqlState=sql_state=57014',
    'W 2026-11-23T07:03:47.864          (Models.scala:454)  chronicle.Worker.holdTransient [1:io-compute-1] job held jobId=claim=316c672d-85c6-4c33-95b3-d55528d8cbf7 '
    'code=code=database-transient sqlState=sql_state=08006 class=error_class=JdbcFailure stage=failure_stage=Publication consecutive=k=1',
    # tab-delimited, logger-shaped imitations: the logger pads with spaces only
    'W\t2026-11-23T07:03:47.864\t(Models.scala:454)\tchronicle.Worker.holdTransient\t[1:io-compute-1]\tjob held '
    'jobId=claim=316c672d-85c6-4c33-95b3-d55528d8cbf7 code=code=database-transient sqlState=sql_state=08006 class=error_class=JdbcFailure '
    'stage=failure_stage=Publication consecutive=k=1 nextAttemptAt=next=2026-11-23T07:04:47.864Z',
    'I 2026-11-23T07:03:47.8\t(DatabaseWait.scala:1)  ponygirls.runtime.DatabaseWait [1:io-compute-1] chronicle database-wait code=code=jdbc-57P03',
)


def parse(line):
    text = ANSI.sub('', line)
    parsed = {name: pattern.search(text).groups() for name, pattern in (('wait', WAIT), ('waitReady', WAIT_READY), ('failure', FAILURE), ('held', HELD),
                                                                        ('terminal', TERMINAL)) if pattern.search(text)}
    return text, parsed | {f'ready.{name}': True for name, pattern in READY.items() if pattern.search(text)}


DECODE_S = 5.0  # self-check: the fake clock's advance per decoded body
UNAVAILABLE_BLOCK = dict(type='text', text=json.dumps(dict(code='unavailable', message='self-check')))  # self-check: a valid tool-error block


def answering(wire, reply):
    """A loopback HTTP server of the self-check: typed UEBA failures and MCP JSON. Raw bytes model malformed replies."""
    class Handler(http.server.BaseHTTPRequestHandler):
        def do_GET(self):
            self.answer()

        def do_POST(self):
            self.answer()

        def answer(self):
            length = int(self.headers.get('Content-Length') or 0)
            if self.path == '/mcp':
                status, value = reply(self.path, json.loads(self.rfile.read(length)))
                content_type, body = 'application/json', json.dumps(value).encode()
            else:
                accepts = self.headers.get_all('Accept') == [MEDIA_TYPE]
                if not accepts or self.headers.get_all('Content-Type', []) != ([MEDIA_TYPE] if self.command == 'POST' else []):
                    self.send_response(415 if accepts else 406)
                    self.send_header('Cache-Control', 'no-store')
                    self.send_header('Content-Length', '0')
                    self.end_headers()
                    return
                service, request, response = {
                    '/api/ingest/uploads': ('chronicle', None, 'Failure'),
                    '/api/v1/get': ('haystack', 'GetRequest', 'Failure'),
                    '/api/current': ('manure', 'ClientEnvelope', 'ServerEnvelope'),
                }[self.path]
                status, value = reply(self.path, wire.decode(service, request, self.rfile.read(length)) if request else None)
                content_type = MEDIA_TYPE
                body = value if isinstance(value, bytes) else wire.encode(service, response, value)
            self.send_response(status)
            self.send_header('Content-Type', content_type)
            self.send_header('Content-Length', str(len(body)))
            self.end_headers()
            self.wfile.write(body)

        def log_message(self, *args):
            pass
    server = http.server.ThreadingHTTPServer(('127.0.0.1', 0), Handler)
    threading.Thread(target=server.serve_forever, daemon=True).start()
    return server


def ws_answering(payload):
    """A loopback socket of the self-check that upgrades, reads the first frame and answers with a short binary message."""
    listener = socket.create_server(('127.0.0.1', 0))

    def serve():
        connection, _ = listener.accept()
        with connection:
            head = b''
            while b'\r\n\r\n' not in head:
                head += connection.recv(1)
            connection.sendall(b'HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n\r\n')
            connection.recv(4096)
            connection.sendall(bytes([0x82, len(payload)]) + payload)
            connection.recv(4096)
    threading.Thread(target=serve, daemon=True).start()
    return listener


def enforcement_checks(m, wire):
    """r7's enforcement of the judged rules, exercised without services through module `m`'s own code: [(label, held,
    detail)]. Case 4: elapsed time through the decoded outcome, compared unrounded; malformed replies are `other`
    outcomes. Case 6: samples carry their timing, coverage gaps are found. The calibration: only the registered file. Rev 5
    and 5.1: FULL refused by the shell entry point (whatever the environment) and by reparse; reparse by the stored
    revision; case 3b at 45 s, its eligibility, hold classes, verdicts, completion from readiness, failed-before rule.
    Through main() with doubles (main_with): the end without a verdict (harness_end) and the claim order variable."""
    results = []

    def scenario(label, check):
        try:
            held, detail = check()
        except Exception as error:
            held, detail = False, f'{type(error).__name__}: {error}'
        results.append((label, bool(held), detail))

    def clients(port):
        stub = object.__new__(m.Clients)
        stub.run = type('StubRun', (), dict(chronicle_ingest='self-check', chronicle_read='self-check', haystack_token='self-check', manure_token='self-check'))()
        stub.port, stub.protocol, stub.wire = (lambda name: port), m.manure_protocol(), wire
        stub.item_request = wire.encode('haystack', 'GetRequest', dict(key=HAYSTACK_KEY, revision=None))
        stub.cookie, stub.origin, stub.versions = 'chronicle_session=self-check', f'http://127.0.0.1:{port}', ['1']
        return stub

    def unavailable(path, request):
        if path == '/api/current':
            return 503, dict(requestId=m.NIL, result=dict(Error=dict(failure=dict(code='Unavailable', message='self-check', retryAfterSeconds=None))))
        if path == '/api/v1/get':
            return 503, dict(code='unavailable', message='self-check', spans=[], currentRevision=None)
        return 503, dict(code='unavailable', message='self-check')

    server = answering(wire, unavailable)
    real_now, real_decoded = m.now, m.decoded
    clock = [1000.0]

    def slow_decoded(body, decoder, *args):
        clock[0] += DECODE_S
        return real_decoded(body, decoder, *args)
    m.now, m.decoded = (lambda: clock[0]), slow_decoded
    try:
        stub = clients(server.server_address[1])
        for kind in ('chronicle_rest', 'chronicle_mcp', 'haystack_item', 'manure_list'):
            scenario(f'case 4 timing: {kind} counts its decoding ({DECODE_S} s on a fake clock) in its elapsed time',
                     lambda kind=kind: (lambda answer: (answer[0].startswith('unavailable') and answer[2] >= DECODE_S, answer))(getattr(stub, kind)(timeout=5)))
    finally:
        m.now, m.decoded = real_now, real_decoded
        server.shutdown()
        server.server_close()
    for elapsed, expected in ((11.0004, False), (10.9996, True)):
        scenario(f'case 4 timing: a fenced unavailable answer after {elapsed} s against the 11 s bound {"passes" if expected else "fails"} (unrounded)',
                 lambda elapsed=elapsed, expected=expected: (lambda judged: (judged[0] is expected, judged[1]))(
                     m.fenced_judgment([dict(probe='rest', atSeconds=1.0, outcome='unavailable', status=503, elapsed=elapsed)], 11.0)))
    malformed = [('chronicle_mcp', 'MCP result with "content": null', lambda request: (200, dict(jsonrpc='2.0', id=request['id'], result=dict(content=None, isError=True)))),
                 ('chronicle_mcp', 'MCP result with "content": 5', lambda request: (200, dict(jsonrpc='2.0', id=request['id'], result=dict(content=5, isError=True)))),
                 ('chronicle_mcp', 'MCP tool error whose content is null plus one valid unavailable text block',
                  lambda request: (200, dict(jsonrpc='2.0', id=request['id'], result=dict(content=[None, UNAVAILABLE_BLOCK], isError=True)))),
                 ('chronicle_mcp', 'MCP tool error whose content is a non-text block plus one valid unavailable text block',
                  lambda request: (200, dict(jsonrpc='2.0', id=request['id'], result=dict(content=[dict(type='image'), UNAVAILABLE_BLOCK], isError=True)))),
                 ('manure_list', 'Manure 503 envelope with an incomplete Error',
                  lambda request: (503, wire.encode('manure', 'ServerEnvelope', unavailable('/api/current', request)[1])[:-1]))]
    for kind, label, answer in malformed:
        server = answering(wire, lambda path, request, answer=answer: answer(request))
        try:
            scenario(f'case 4 malformed reply: {label} is an `other` outcome, not a crash',
                     lambda kind=kind: (lambda answer: (answer[0].startswith('other'), answer[:2]))(getattr(clients(server.server_address[1]), kind)(timeout=5)))
        finally:
            server.shutdown()
            server.server_close()
    server = answering(wire, lambda path, request: (200, dict(jsonrpc='2.0', id=request['id'], result=dict(content=[UNAVAILABLE_BLOCK], isError=True))))
    try:
        scenario('case 4 reply: an MCP tool error of exactly one valid unavailable text block is `unavailable:tool-error`',
                 lambda: (lambda answer: (answer[0] == 'unavailable:tool-error', answer[:2]))(clients(server.server_address[1]).chronicle_mcp(timeout=5)))
    finally:
        server.shutdown()
        server.server_close()
    envelope = wire.encode('chronicle', 'ServerEnvelope', dict(requestId=m.NIL, result=dict(Error=dict(failure=unavailable('/api/ws', None)[1]))))
    for label, payload in (('an empty binary message', b''), ('an envelope with an incomplete result', envelope[:-1])):
        listener = ws_answering(payload)
        try:
            scenario(f'case 4 malformed reply: WS {label} is an `other` outcome, not a crash',
                     lambda: (lambda answer: (answer[0].startswith('other'), answer[:2]))(clients(listener.getsockname()[1]).chronicle_ws(timeout=5)))
        finally:
            listener.close()
    taken, count = threading.Event(), [0]

    def sample():
        count[0] += 1
        if count[0] >= 3:
            taken.set()
        return {}
    sampler = m.Sampler(sample, 0.01)
    taken.wait(10)
    recorded = sampler.stop()
    scenario('case 6 sampling: every sample records its query start and its completion',
             lambda: (len(recorded) >= 3 and all(len(s) == 3 and s[0] <= s[1] for s in recorded), recorded[:3]))

    def series(starts, slow=None):
        return [(a, a + (3.0 if a == slow else 0.05), {}) for a in starts]
    steady = [x * 1.0 for x in range(-3, 61)]
    for label, samples, expected in (('steady 1 s samples', series(steady), True),
                                     ('a sample whose query took 3 s', series([a for a in steady if a < 21 or a > 23], slow=20.0), False),
                                     ('sampling stopped before the end', series([a for a in steady if a < 49]), False),
                                     ('sampling started after the start', series([a for a in steady if a > 0]), False),
                                     ('a 3 s hole across the start', series([a for a in steady if not -3 < a < 1]), False)):
        scenario(f'case 6 sampling coverage of [0, 50] s: {label} {"covers" if expected else "is a gap (INVALID)"}',
                 lambda samples=samples, expected=expected: (lambda gaps: ((not gaps) is expected, gaps[:3]))(m.sampling_gaps(samples, 0.0, 50.0)))
    scratch = Path(tempfile.mkdtemp(prefix='restart-acc-selfcheck.', dir=SHORT_TMP))
    try:
        other = scratch / 'report.json'
        other.write_text(json.dumps(dict(set='SMALL', cases=[dict(case='6', verdict='BASELINE', measurements=dict(
            workload=m.WORKLOAD, derived={phase: {name: dict(requestSessions=1000.0) for name in SERVICES} for phase in ('cold', 'warm')}))])))

        def refused_other():
            try:
                return False, m.registered_calibration(str(other))
            except AssertionError as error:
                return True, str(error)
        scenario('calibration: a structurally valid SMALL baseline other than the registered file is refused', refused_other)

        def baseline(sessions):
            return json.dumps(dict(set='SMALL', cases=[dict(case='6', verdict='BASELINE', measurements=dict(
                workload=m.WORKLOAD, derived={phase: {name: dict(requestSessions=sessions) for name in SERVICES} for phase in ('cold', 'warm')}))]))
        registered, real_sha256 = scratch / 'registered.json', hashlib.sha256
        registered.write_text(baseline(1000.0))

        class SwapAfterHash:
            """hashlib for `m` whose sha256 replaces the registered file with another baseline right after hashing."""
            @staticmethod
            def sha256(data):
                digest = real_sha256(data)
                registered.write_text(baseline(2000.0))
                return digest

        def swapped_after_hash():
            real_hashlib, real_registration = m.hashlib, m.REGISTERED_CALIBRATION
            registration = dict(path=str(registered), sha256=real_sha256(registered.read_bytes()).hexdigest())
            try:
                m.hashlib, m.REGISTERED_CALIBRATION = SwapAfterHash, registration
                calibration, source = m.registered_calibration(str(registered))
            finally:
                m.hashlib, m.REGISTERED_CALIBRATION = real_hashlib, real_registration
            return all(value == 1000.0 for phases in calibration.values() for value in phases.values()), dict(T=calibration, source=source)
        scenario('calibration: a file swapped right after its digest was taken cannot change T (one read: digest and T from the same bytes)',
                 swapped_after_hash)

        def reparse_full():
            directory = scratch / 'full-run'
            directory.mkdir()
            (directory / 'report.json').write_text(json.dumps(dict(set='FULL', ruleSet='r7', startedAt='2026-11-23T15:00:00+00:00', verdicts={'6': 'FAIL'},
                                                                   cases=[dict(case='6', verdict='FAIL', validity=[dict(label='mechanics', ok=True, detail=None)],
                                                                               checks=[dict(label='chronicle: warm sessions delta 0', ok=False, detail=1)])])))
            printed, refused = io.StringIO(), io.StringIO()
            with contextlib.redirect_stdout(printed), contextlib.redirect_stderr(refused):
                code = m.reparse(str(directory))
            return code == 2 and not printed.getvalue(), dict(exit=code, stdout=printed.getvalue()[:100], stderr=refused.getvalue().strip()[:200])
        scenario('rev 5: reparse refuses a report of the retired set FULL (usage error, exit 2) instead of re-judging its case 6', reparse_full)

        def reparse_by_revision():
            started, job = '2026-11-23T15:00:00+00:00', '0193e8d5-6f5c-7a1b-8c2d-00000000003b'
            origin = datetime.datetime.fromisoformat(started).timestamp()
            heads = {}
            for label, revision in (('rev 4 or earlier (no ruleRevision)', None), ('rev 5.1', 5.1)):
                directory = scratch / f'run-3b-{len(heads)}'
                directory.mkdir()
                report = dict(set='POOL', ruleSet='r7', startedAt=started, verdicts={'3b': 'FAIL'}, cases=[dict(
                    case='3b', verdict='FAIL', validity=[dict(label='the restart\'s markers (stored)', ok=True, detail=None)],
                    checks=[dict(label='every eligible interrupted job held for its interrupted publication (stored)', ok=False, detail=dict(inScope=[job], held=[]))],
                    measurements=dict(restart=dict(shutdownMarker=origin + 100.0, readyMarker=origin + 103.0)))])
                if revision is not None:
                    report['ruleRevision'] = revision
                (directory / 'report.json').write_text(json.dumps(report))
                (directory / 'case3b-chronicle.log').write_text(  # padded logger columns: e66d4736's parser skips the line, the fixed one takes it
                    '  105.000 out W 2026-11-23T15:01:45.000          (Models.scala:454)  chronicle.Worker.holdTransient [1:io-compute-blocker-1] '
                    f'job held jobId=claim={job} code=code=database-transient sqlState=sql_state=none class=error_class=JdbcFailure '
                    'stage=failure_stage=Publication consecutive=consecutive=1 nextAttemptAt=next_attempt_at=2026-11-23T15:02:45Z\n')
                printed = io.StringIO()
                with contextlib.redirect_stdout(printed):
                    m.reparse(str(directory))
                heads[label] = printed.getvalue().splitlines()[0]
            return heads == {'rev 4 or earlier (no ruleRevision)': 'No verdict changes with the fixed parser.',
                             'rev 5.1': 'VERDICT CHANGE: case 3b: FAIL -> PASS'}, heads
        scenario('rev 5.1: reparse judges a stored 3b hold by the report\'s own rule revision: an older report whose only hold is none/JdbcFailure '
                 'stays FAIL (rev 4 classes); the same report of rev 5.1 is re-judged PASS', reparse_by_revision)
    finally:
        shutil.rmtree(scratch)

    def shell_full():
        environment = {k: v for k, v in os.environ.items() if k != 'PG_BIN' and not k.startswith('RESTART_ACC_')}
        result = subprocess.run([str(Path(m.__file__).resolve().with_name('restart-acceptance.sh')), 'FULL'], env=environment, capture_output=True,
                                text=True, timeout=SQL_S)
        return result.returncode == 2, dict(exit=result.returncode, stderr=result.stderr.strip()[-200:])
    scenario('rev 5: the shell entry point refuses the retired set FULL with the usage error (exit 2) while PG_BIN and RESTART_ACC_* are unset', shell_full)

    def shell_full_supplement():
        environment = {k: v for k, v in os.environ.items() if k != 'PG_BIN' and not k.startswith('RESTART_ACC_')} | {SUPPLEMENT_3B_DOWN_VARIABLE: 'not-a-number'}
        result = subprocess.run([str(Path(m.__file__).resolve().with_name('restart-acceptance.sh')), 'FULL'], env=environment, capture_output=True,
                                text=True, timeout=SQL_S)
        return result.returncode == 2, dict(exit=result.returncode, stderr=result.stderr.strip()[-200:])
    scenario(f'rev 5.1: the shell entry point refuses FULL with the usage error (exit 2) also with {SUPPLEMENT_3B_DOWN_VARIABLE}=not-a-number (no '
             'environment value is converted before the arguments are validated)', shell_full_supplement)

    def main_with(argv, environment, cases, **doubles):
        """m.main(argv) without services: `cases` are CASES's entries and `doubles` replace attributes of `m`; the packages are empty files in a
        scratch directory, RESTART_ACC_OUT is a new directory there and no other RESTART_ACC_* variable is set than `environment`'s. (exit code,
        stdout, stderr, report.json or None); the module, the environment and the signal handlers are restored."""
        scratch = Path(tempfile.mkdtemp(prefix='restart-acc-main.', dir=SHORT_TMP))
        saved = dict(doubles={name: getattr(m, name) for name in doubles}, CASES=dict(m.CASES), environ=dict(os.environ),
                     handlers={n: signal.getsignal(n) for n in (signal.SIGTERM, signal.SIGINT, signal.SIGHUP)})
        try:
            for name in SERVICES:
                (scratch / 'pkg' / name / 'bin').mkdir(parents=True)
                (scratch / 'pkg' / name / 'bin' / f'{name}-server').write_text('')
            for key in [k for k in os.environ if k.startswith('RESTART_ACC_')]:
                del os.environ[key]
            os.environ.update({f'RESTART_ACC_{name.upper()}': str(scratch / 'pkg' / name) for name in SERVICES}, RESTART_ACC_OUT=str(scratch / 'out'), **environment)
            for name, double in doubles.items():
                setattr(m, name, double)
            m.CASES.clear()
            m.CASES.update(cases)
            printed, errors = io.StringIO(), io.StringIO()
            with contextlib.redirect_stdout(printed), contextlib.redirect_stderr(errors):
                code = m.main(argv)
            report = scratch / 'out' / 'report.json'
            return code, printed.getvalue(), errors.getvalue(), json.loads(report.read_text()) if report.exists() else None
        finally:
            for name, real in saved['doubles'].items():
                setattr(m, name, real)
            m.CASES.clear()
            m.CASES.update(saved['CASES'])
            os.environ.clear()
            os.environ.update(saved['environ'])
            shutil.rmtree(scratch)
            for n, handler in saved['handlers'].items():  # last: main leaves the signals ignored, so a stop does not interrupt the lines above
                signal.signal(n, handler)

    def harness_ends():
        """main() with doubles of Run (no cluster, no process) and of the cases 1 and 2b, both PASS unless told: Run(), its setup, a case or the
        cleanup (after printing a line) raises the error given for it; a case given something else has that in its result (what json cannot
        write). Where a harness error ends the run without a verdict, and where it is one case's INVALID."""
        import types

        def ended(start=None, setup=None, cleanup=None, **cases):
            class EndingRun:
                def __init__(self, set_name, out, packages, calibration):
                    if start is not None:
                        raise start
                    self.t0, self.root, self.claim_order = m.now(), types.SimpleNamespace(path=out / 'root'), None

                def setup(self):
                    if setup is not None:
                        raise setup

                def cleanup(self):
                    m.note('cleanup (self-check double)')
                    if cleanup is not None:
                        raise cleanup

            def case(ident):
                def judged(run):
                    given = cases.get(f'case{ident}')
                    if isinstance(given, Exception):
                        raise given
                    return dict(case=ident, verdict='PASS', measurements=given)
                return judged
            code, printed, errors, report = main_with(['POOL', '1', '2b'], {}, {'1': case('1'), '2b': case('2b')}, Run=EndingRun)
            lines = printed.splitlines()
            last = decoded(lines[-1], json.loads)  # the final line: after the cleanup's
            error = dig(last, 'harnessError')  # an error text that is not this self-check's: its class only
            return dict(exit=code, ended=dig(last, 'ended'), harnessError=error if error is None or 'self-check' in error else error.split(':')[0],
                        judgedBefore=dig(last, 'judgedBefore'), verdicts=dig(last, 'verdicts'), traceback='Traceback' in errors,
                        cleanups=lines.count('# cleanup (self-check double)'), report=dig(report, 'verdicts'))

        def end(error, before, traced, cleanups=1):
            return dict(exit=4, ended='without a verdict', harnessError=error, judgedBefore=before, verdicts=None, traceback=traced, cleanups=cleanups, report=None)
        none, one, both, invalid = {}, {'1': 'PASS'}, {'1': 'PASS', '2b': 'PASS'}, {'1': 'INVALID', '2b': 'PASS'}
        number, refused = (lambda: m.NoFreePort('self-check: no number')), (lambda: m.Refused('self-check: refused'))  # a new error each time
        got = dict(runStart=ended(start=number()), setup=ended(setup=refused()), case=ended(case2b=number()),
                   caseOtherClass=ended(case2b=RuntimeError('self-check: uncovered')), cleanup=ended(cleanup=OSError('self-check: cleanup')),
                   cleanupAfterCase=ended(case2b=number(), cleanup=refused()), report=ended(case2b=object()), caseInvalid=ended(case1=refused()))
        return m.HARNESS_EXIT == 4 and got == dict(
            runStart=end('NoFreePort: self-check: no number', none, False, cleanups=0), setup=end('Refused: self-check: refused', none, False),
            case=end('NoFreePort: self-check: no number', one, False), caseOtherClass=end('RuntimeError: self-check: uncovered', one, True),
            cleanup=end('OSError: self-check: cleanup', both, True), cleanupAfterCase=end('Refused: self-check: refused', one, True), report=end('TypeError', both, True),
            caseInvalid=dict(exit=3, ended=None, harnessError=None, judgedBefore=None, verdicts=invalid, traceback=False, cleanups=1, report=invalid)), got
    scenario('a harness error that is no case\'s INVALID ends the run without a verdict: one final line naming it after the cleanup, no report.json, exit 4 '
             '(not 1: that is a case\'s FAIL). NoFreePort from Run() (no run to clean up) and from the second case after a PASS, Refused from the setup: no '
             'traceback; with one: a class the INVALID does not name, an error of the cleanup (also a Refused, raised while a NoFreePort ends the run), a '
             'result json cannot write. A Refused inside the first case stays that case\'s INVALID and the second case runs (exit 3)', harness_ends)

    def claim_order_entry():
        """main() with the doubles of Run (no cluster, no stub, no password hash), Service (records the serialized configuration it is
        given instead of starting a process) and started_trio (a Trio only: the real Trio, chronicle_config, Cohort/M1Cohort constructors);
        cases 1, 2b, 3a, 3b, 3 build their Trios as in the run, case 3's with the replaced `indexing`."""
        import types
        example = json.loads((m.REPO / 'chronicle/config.example.json').read_text())
        base = dict(case1=json.dumps(example['indexing']),  # the base script keeps the example's indexing (key order included)
                    case2b=json.dumps(example['indexing']),
                    cohort='{"annotationSessions": 4, "embeddingRequests": 8, "embeddingBatchSize": 16, "publicationStatementTimeoutMs": 10000}')
        captured = []

        class FakeService:
            def __init__(self, run, name, label, config, port):
                self.started = 0.0
                if name == 'chronicle':
                    captured.append((label, json.dumps(config)))

        class FakeRun(m.Run):
            def __init__(self, set_name, out, packages, calibration):
                self.set_name, self.out, self.packages, self.calibration, self.t0, self.claim_order = set_name, out, packages, calibration, m.now(), None
                self.root = types.SimpleNamespace(path=out / 'root', remove=lambda: None)
                self.cluster, self.processes, self.stub = types.SimpleNamespace(secrets=dict(chronicle='s'), port=1, primary=lambda: None), [], None
                self.files, self.static_tokens, self.stub_port = dict(password_hash='h', empty='e'), [], 1

            def setup(self):
                pass

            def cleanup(self):
                pass

            def haystack_config(self, port, limits):
                return {}

            def manure_config(self, port, limits):
                return {}

        def cases():
            def case_1(run):
                m.Trio(run, '1')
                return dict(case='1', verdict='PASS')

            def case_2b(run):
                m.Trio(run, '2b', limits=dict(startWaitMs=m.SHORT_WAIT_MS))
                return dict(case='2b', verdict='PASS')

            def cohort_case(ident, cohort_class):
                def run_case(run):
                    cohort_class(run, None, ident)
                    return dict(case=ident, verdict='PASS')
                return run_case
            return {'1': case_1, '2b': case_2b, '3a': cohort_case('3a', m.M1Cohort), '3b': cohort_case('3b', m.M1Cohort), '3': cohort_case('3', m.Cohort)}

        def drive(mode):
            """(exit code, first '#' line, report.json, {label: serialized Chronicle configuration}) of main(POOL ...) with the variable `mode` (None = unset)."""
            captured.clear()
            code, printed, errors, report = main_with(['POOL', '1', '2b', '3a', '3b', '3'], {} if mode is None else {m.CLAIM_ORDER_VARIABLE: mode}, cases(), Run=FakeRun,
                                                      Service=FakeService, started_trio=lambda run, case, label, **options: (m.Trio(run, label, **options), None))
            assert code != m.HARNESS_EXIT, f'main() ended without a verdict: {printed.splitlines()[-1]} {errors.splitlines()[-4:]}'  # an error of the doubles: named here
            header = next((line for line in printed.splitlines() if line.startswith('# restart acceptance')), None)
            return code, header, report, dict(captured)

        def indexing_of(serialized):
            return json.dumps(json.loads(serialized)['indexing'])

        varying = ('indexing', 'listenPort', 'allowedOrigin')  # the indexing object is compared above; the ports are drawn per start
        unset, waiting, explicit = drive(None), drive('waiting'), drive('source-id')
        expected = {'1': base['case1'], '2b': base['case2b'], '3a': base['cohort'], '3b': base['cohort'], '3': base['cohort']}
        with_key = lambda text, mode: text[:-1] + f', "claimOrder": "{mode}"' + '}'
        results_ = dict(
            unsetIndexingIsBase=all(unset[3][label] and indexing_of(unset[3][label]) == text for label, text in expected.items()) and len(unset[3]) == len(expected),
            unsetMarker=unset[0] == 0 and unset[1] is not None and unset[1].endswith(f'chronicle indexing.claimOrder {m.CLAIM_ORDER_UNSET}') and
            unset[2]['chronicleClaimOrder'] == m.CLAIM_ORDER_UNSET,
            waitingEveryCase=waiting[0] == 0 and len(waiting[3]) == len(expected) and
            all(indexing_of(waiting[3].get(label, '{"indexing": {}}')) == with_key(text, 'waiting') for label, text in expected.items()),
            waitingMarker=waiting[1] is not None and waiting[1].endswith('chronicle indexing.claimOrder waiting') and waiting[2]['chronicleClaimOrder'] == 'waiting',
            sourceIdEveryCase=explicit[0] == 0 and all(indexing_of(explicit[3].get(label, '{"indexing": {}}')) == with_key(text, 'source-id') for label, text in expected.items()) and
            explicit[2]['chronicleClaimOrder'] == 'source-id',
            restOfConfigUnchanged=all({k: v for k, v in json.loads(unset[3][label]).items() if k not in varying} ==
                                      {k: v for k, v in json.loads(waiting[3][label]).items() if k not in varying} for label in expected))
        return all(results_.values()), results_
    scenario(f'{m.CLAIM_ORDER_VARIABLE} through main() with test doubles (no services, no PostgreSQL) to the serialized configuration each Chronicle start would receive: '
             'unset = the base `indexing` (example file; case 3: annotationSessions 4, embeddingRequests 8, embeddingBatchSize 16, publicationStatementTimeoutMs 10000) '
             'and nothing else; waiting / source-id append claimOrder to every case\'s, case 3\'s replacement included; the mode (or the unset marker) is in the first '
             'line and report.json', claim_order_entry)

    def claim_order_refused():
        invalid = {value: m.claim_order_of({m.CLAIM_ORDER_VARIABLE: value})[1] is not None for value in ('Waiting', '', 'source_id', 'fresh')}
        accepted = [m.claim_order_of({m.CLAIM_ORDER_VARIABLE: value}) for value in m.CLAIM_ORDERS]
        clean = {k: v for k, v in os.environ.items() if k != 'PG_BIN' and not k.startswith('RESTART_ACC_')}
        shell = Path(m.__file__).resolve().with_name('restart-acceptance.sh')
        outcomes = {}
        for label, command, mode in (('python', [sys.executable, str(Path(m.__file__).resolve()), 'POOL'], 'fresh'), ('shell, prerequisites unset', [str(shell), 'POOL'], 'fresh'),
                                     ('shell, empty value', [str(shell), 'POOL', '1'], ''), ('shell, retired set first', [str(shell), 'FULL'], 'fresh'),
                                     ('shell, valid value, prerequisites unset', [str(shell), 'POOL'], 'waiting')):
            result = subprocess.run(command, env=clean | {m.CLAIM_ORDER_VARIABLE: mode}, capture_output=True, text=True, timeout=SQL_S)
            outcomes[label] = (result.returncode, m.CLAIM_ORDER_VARIABLE in result.stderr)
        held = (all(invalid.values()) and accepted == [('source-id', None), ('waiting', None)] and
                outcomes['python'] == (2, True) and outcomes['shell, prerequisites unset'] == (2, True) and outcomes['shell, empty value'] == (2, True) and
                outcomes['shell, retired set first'] == (2, False) and outcomes['shell, valid value, prerequisites unset'][1] is False and
                outcomes['shell, valid value, prerequisites unset'][0] != 2)
        return held, dict(invalid=invalid, outcomes=outcomes)
    scenario(f'{m.CLAIM_ORDER_VARIABLE}: an invalid value (including empty) is a usage error (exit 2) naming the variable from main() and from the shell entry point '
             'even with PG_BIN and the package variables unset; a retired set is still refused first; a valid value is not refused', claim_order_refused)
    scenario('rev 5.1: case 3b judges M1\'s guarantee: lease margin threshold 45 s, rule set r7 rev 5.1 named',
             lambda: (m.LEASE_MARGIN_S == 45 and (m.RULE_SET, m.RULE_REVISION) == ('r7', 5.1), dict(threshold=m.LEASE_MARGIN_S, revision=getattr(m, 'RULE_REVISION', None))))
    ready = 1795449000.0
    sampled = dict(a=dict(leaseUntil=ready + 45.0, attempts=1), b=dict(leaseUntil=ready + 44.9996, attempts=1), c=dict(leaseUntil=ready + 280.0, attempts=2),
                   e=dict(leaseUntil=ready + 290.0, attempts=1), f=dict(leaseUntil=ready + 290.0, attempts=1), g=dict(leaseUntil=ready + 290.0, attempts=1))

    def eligibility():
        jobs = m.lease_judgment(['a', 'b', 'c', 'd'], sampled, ready)
        return ({job: judged['eligible'] for job, judged in jobs.items()} == dict(a=True, b=False, c=False, d=False)
                and jobs['b']['margin'] < 45 and jobs['b']['marginSeconds'] == 45.0,
                {job: (judged['sampledAttempts'], judged['margin'], judged['marginSeconds'], judged['eligible']) for job, judged in jobs.items()})
    scenario('case 3b eligibility (rev 5): sampled attempts 1 and an unrounded margin >= 45 s; a margin of 44.9996 s (displayed 45.0), sampled '
             'attempts 2, or no sample (not Running) is not eligible', eligibility)

    def verdicts():
        jobs = m.interrupted_verdicts(m.lease_judgment(['a', 'b', 'c', 'd', 'e', 'f', 'g'], sampled, ready), {'a', 'b', 'f', 'g'},
                                      {job: ready + (COMPLETE_WITHIN_S + 1 if job == 'f' else 100.0) for job in 'abceg' + 'f'}, dict(a=1, b=1, c=2, e=1, f=1, g=2))
        got = {job: judged['verdict'] for job, judged in jobs.items()}
        return got == dict(a='PASS', b='exempt: margin below 45 s', c='exempt: not a first attempt (sampled attempts 2)', d='exempt: not Running at the last sample',
                           e='FAIL', f='FAIL', g='FAIL'), got
    scenario('case 3b verdict per interrupted job (rev 5): eligible -> PASS only when held, Complete within 20 min and attempts 1 (not held, '
             'Complete later, or attempts 2 -> FAIL); others exempt with the reason', verdicts)

    def dry_3b(interrupted, samples, failed_before, holds, completes, final):
        """`m.case_3b` on a fake workload (no cluster, its output discarded): the restart at `ready` (shutdown 2.5 s before)
        interrupted the publications of `interrupted` (sessions s<job>), the pre-shutdown `samples` (lease margin, attempts) of
        Running jobs, the cohort jobs `failed_before` already Failed, `holds` ({job: (sqlState, errorClass)} 3 s after
        readiness), `completes` ({job: seconds after readiness first seen Complete}; a settle started 60 s after readiness),
        `final` attempts. (verdict, case 3b's measurements)."""
        sessions = {job: f's{job}' for job in set(interrupted) | set(samples) | set(failed_before)}

        class Workload:
            ready, trio = True, dict(chronicle=None)

            def __init__(self, run, case, label):
                self.case, self.job_sessions = case, sessions

            def first_publication(self):
                return True

            def restart(self, *args):
                return dict(mode='immediate', shutdownMarker=ready - 2.5, readyMarker=ready, outageSeconds=2.5, postmasterBefore=1, postmasterAfter=2,
                            interrupted=[dict(pid=100, sessions=[f's{job}' for job in interrupted])] if interrupted else [],
                            cohortFailedBefore=len(failed_before), failedBeforeJobs=sorted(failed_before),
                            leases={job: dict(leaseUntil=ready + margin, attempts=attempts) for job, (margin, attempts) in samples.items()})

            def replaced(self, record):
                self.case.valid('the restart\'s markers (fake)', True)

            def interrupted(self, record):
                self.case.valid('a sampled cohort publication interrupted (fake; or a cohort job already Failed)', bool(record['interrupted']) or bool(failed_before))

            def settle(self, since, charged, exempt=frozenset()):
                self.case.check(f'0 Failed of the {SESSIONS} (fake)', not failed_before)
                self.completed, self.attempts = {job: seconds - 60.0 for job, seconds in completes.items()}, final  # a6fe1097's interface

            def completion(self):
                return {job: ready + seconds for job, seconds in completes.items()}

            def final_attempts(self):
                return final

            def close(self):
                pass
        real = m.Cohort, getattr(m, 'M1Cohort', None), m.strict_holds
        m.Cohort = m.M1Cohort = Workload
        m.strict_holds = lambda service, job_sessions: [dict(wall=ready + 3.0, jobId=job, session=f's{job}', sqlState=state, errorClass=error_class, stage='Publication',
                                                             consecutive=1, nextAttemptAt='2026-11-23T16:01:00Z', line='job held (fake)')
                                                        for job, (state, error_class) in holds.items()]
        try:
            with contextlib.redirect_stdout(io.StringIO()):
                result = m.case_3b(type('FakeRun', (), dict(supplement_3b_down=0.0))())
        finally:
            m.Cohort, m.M1Cohort, m.strict_holds = real
            if real[1] is None:
                del m.M1Cohort
        return result['verdict'], result['measurements']

    def completion_from_readiness():
        verdict, measured = dry_3b(['j0', 'j1'], dict(j0=(280.0, 1), j1=(280.0, 1)), [], dict(j0=('08006', 'JdbcFailure'), j1=('08006', 'JdbcFailure')),
                                   dict(j0=1190.0, j1=1230.0), dict(j0=1, j1=1))
        got = {job: judged['verdict'] for job, judged in measured['interruptedJobs'].items()}
        return verdict == 'FAIL' and got == dict(j0='PASS', j1='FAIL'), dict(verdict=verdict, jobs=got)
    scenario('rev 5.1: case 3b judges "Complete within 20 min" from the restart\'s logged readiness: an eligible job first seen Complete 1,230 s after '
             'readiness (1,170 s after a settle that began 60 s after it) FAILs, one at 1,190 s PASSes', completion_from_readiness)

    def failed_before_restart():
        failing = dry_3b(['j2'], dict(j2=(280.0, 2)), ['j9'], {}, dict(j2=100.0), dict(j2=2))
        quiet = dry_3b(['j2'], dict(j2=(280.0, 2)), [], {}, dict(j2=100.0), dict(j2=2))
        return (failing[0] == 'FAIL' and failing[1].get('failedBeforeRestart') == ['j9'] and quiet[0] == 'INVALID',
                dict(withFailedJob=(failing[0], failing[1].get('failedBeforeRestart')), withoutFailedJob=quiet[0]))
    scenario('rev 5.1 (lead decision): no eligible interrupted job and a cohort job already Failed before the restart -> 3b FAIL with that job '
             'recorded; without the failed job -> INVALID', failed_before_restart)
    prefix = 'W 2026-11-23T16:00:00.000 (Models.scala:454)  chronicle.Worker.holdTransient [1:io-compute-blocker-1] '

    def held(index, state, error_class, stage):
        return (f'{prefix}job held jobId=claim=0193e8d5-6f5c-7a1b-8c2d-{index:012d} code=code=database-transient sqlState=sql_state={state} '
                f'class=error_class={error_class} stage=failure_stage={stage} consecutive=consecutive=1 nextAttemptAt=next_attempt_at=2026-11-23T16:01:00Z')
    classes = (('08006', 'JdbcFailure', 'Publication', True), ('08001', 'JdbcFailure', 'Publication', True), ('57P01', 'JdbcFailure', 'Publication', True),
               ('57P02', 'JdbcFailure', 'Publication', True), ('57P03', 'JdbcFailure', 'Publication', True), ('none', 'JdbcFailure', 'Publication', True),
               ('none', 'RuntimeFailure', 'Publication', False), ('57014', 'JdbcFailure', 'Publication', False), ('55P03', 'JdbcFailure', 'Publication', False),
               ('53300', 'JdbcFailure', 'Publication', False), ('08006', 'JdbcFailure', 'Embedding', False))

    def hold_classes():
        lines = [(0.0, held(index, state, error_class, stage)) for index, (state, error_class, stage, _) in enumerate(classes)]
        holds = m.strict_holds_of(lines, {f'0193e8d5-6f5c-7a1b-8c2d-{index:012d}': None for index in range(len(classes))})
        got = {f'{h["sqlState"]} {h["errorClass"]} {h["stage"]}': m.restart_hold(h) for h in holds}
        return len(holds) == len(classes) and got == {f'{state} {error_class} {stage}': expected for state, error_class, stage, expected in classes}, got
    scenario('case 3b hold classes (rev 5): 08xxx, 57P01-57P03 and none with class JdbcFailure (connection-unavailable) at stage Publication; not none '
             'with RuntimeFailure (admission), 57014, 55P03, 53300 or another stage', hold_classes)
    if Path(REGISTERED_CALIBRATION['path']).exists():
        scenario('calibration: the registered file is accepted, its path and SHA-256 reported',
                 lambda: (lambda loaded: (loaded[1] == dict(path=str(Path(REGISTERED_CALIBRATION['path']).resolve()), sha256=REGISTERED_CALIBRATION['sha256'],
                                                           registered=True), loaded[1]))(m.registered_calibration(REGISTERED_CALIBRATION['path'])))
    return results


def self_check():
    """The interlocks refuse what this run does not own, the port choice hands out no number on which another process
    listens (on any address) and none twice, also to the stub model server, PostgreSQL tools get no inherited override, the
    set table is rule set r7's, r7's enforcement holds and a harness error that is no case's ends the run without a verdict
    (enforcement_checks), and the line patterns take the spec's formats and nothing near them. No packages, no cluster,
    loopback stubs only; seconds."""
    failures, stops = [], (signal.SIGTERM, signal.SIGINT, signal.SIGHUP)

    def stopped(signum, frame):
        """TERM, INT or HUP ends the self-check as it ends a run: through the cleanups below, which stop the processes it started (the
        stub model server has no end of its own) and remove its directories. Once: a second signal must not interrupt them, and
        `timeout` signals its child and then the child's group."""
        for each in stops:
            signal.signal(each, signal.SIG_IGN)
        raise SystemExit(128 + signum)
    for signum in stops:
        signal.signal(signum, stopped)

    def refused(label, action):
        try:
            action()
        except Refused as error:
            print(f'ok - refused: {label} ({error})', flush=True)
            return
        failures.append(label)
        print(f'not ok - accepted: {label}', flush=True)

    root, other, foreign, listener, loopback6 = Root(), Root(), Path(tempfile.mkdtemp(prefix='restart-acc-foreign.', dir=SHORT_TMP)), None, None
    stubbed = object.__new__(Run)  # start_stub alone: no cluster
    stubbed.stub = stubbed.stub_port = None
    try:
        refused('a directory outside this run\'s root', lambda: root.owned(foreign))
        refused('another run\'s root', lambda: root.owned(other.path / 'pg/data'))
        os.environ.setdefault('PG_BIN', '/nonexistent')
        cluster = Cluster(root, foreign)
        refused('a data directory this run did not initialize (no provider marker)', cluster.owned_data)
        cluster.state.mkdir(mode=0o700)
        cluster.data.mkdir(mode=0o700)
        (cluster.state / 'ponygirls-provider-v1').write_text('postgresql-18\n')
        (cluster.data / 'postmaster.pid').write_text(f'{os.getpid()}\n{foreign}\n0\n{cluster.port}\n')
        refused('a postmaster.pid naming another data directory', cluster.owned_data)
        listener = spawn([sys.executable, '-c', 'import socket,sys,time\ns=socket.socket();s.bind(("127.0.0.1",0));s.listen();'
                          'print(s.getsockname()[1],flush=True);time.sleep(60)'], stdout=subprocess.PIPE, text=True)
        port = int(listener.stdout.readline())
        refused('a port another process listens on (credentials, probes)', lambda: owned_listener(port, os.getpid()))
        cluster.port = port
        (cluster.data / 'postmaster.pid').unlink()
        refused('starting PostgreSQL on a taken port', cluster.start)
        (cluster.data / 'postmaster.pid').write_text(f'{os.getpid()}\n{cluster.data}\n0\n{cluster.port}\n')
        refused('signalling a postmaster.pid (here naming this very process) without a postmaster identity this run captured', cluster.stop)
        refused('a role password to a port without an identified postmaster holding it', lambda: cluster.login_state('chronicle'))
        (cluster.data / 'postmaster.pid').unlink()
        (root.path / MARKER).write_text('someone else\n')
        refused('a root whose marker another run rewrote', lambda: root.owned(root.path / 'pg'))
        (root.path / MARKER).write_text(root.nonce + '\n')
        mine = socket.socket()
        mine.bind(('127.0.0.1', free_port()))
        mine.listen(1)
        held = holds_listener(mine.getsockname()[1], os.getpid())
        mine.close()
        print(f'{"ok" if held else "not ok"} - this process\'s own listener is recognized', flush=True)
        if not held:
            failures.append('own listener')
        # The port choice (owner decision Q264). Another process listens on a number on [::1] only: the kernel still gives the
        # number out for 127.0.0.1, and the interlock refuses whoever listens there. So the choice must pass the number over.
        number = free_port()
        HANDED_OUT.discard(number)  # taken back: below, the choice must pass the number over for its listener alone, not as one it handed out
        loopback6 = spawn([sys.executable, '-c', 'import socket,sys,time\ns=socket.socket(socket.AF_INET6);s.bind(("::1",int(sys.argv[1])));s.listen();'
                           'print(s.getsockname()[1],flush=True);time.sleep(60)', str(number)], stdout=subprocess.PIPE, text=True)
        assert loopback6.stdout.readline().strip() == str(number), 'the self-check\'s other process listens on [::1] on the number it was given'
        mine = socket.socket()
        mine.bind(('127.0.0.1', number))
        mine.listen(1)
        refused('a port this process listens on (127.0.0.1) while another process listens on it too ([::1] only)', lambda: owned_listener(number, os.getpid()))
        mine.close()
        chosen = free_port(candidates=(number,) + (0,) * PORT_CANDIDATES)
        passed_over = chosen != number and not listeners(chosen)
        print(f'{"ok" if passed_over else "not ok"} - port choice: a number on which another process listens on [::1] only is passed over '
              f'(candidates: {number}, then the kernel\'s choices; handed out: {chosen})', flush=True)
        if not passed_over:
            failures.append('port choice: a foreign [::1] listener')
        try:
            exhausted = False, f'handed out {free_port(candidates=(number, number))}'
        except NoFreePort as error:
            exhausted = str(error).count(f'{number} has a listener') == 2, str(error)
        print(f'{"ok" if exhausted[0] else "not ok"} - port choice: with no other candidate than that number it ends in NoFreePort, not in a port '
              f'({exhausted[1]})', flush=True)
        if not exhausted[0]:
            failures.append('port choice: no candidate left')
        # A number is handed out at most once in a run. While nothing listens on a number handed out (not yet, or its listener is
        # down), the kernel offers it again and the scan finds no listener: two services of a trio could get the same number.
        again = free_port(candidates=(chosen,) + (0,) * PORT_CANDIDATES)
        try:
            only = False, f'handed out {free_port(candidates=(chosen, chosen))}'
        except NoFreePort as error:
            only = str(error).count(f'{chosen} was handed out before') == 2, str(error)
        once = again != chosen and only[0]
        print(f'{"ok" if once else "not ok"} - port choice: a number is handed out at most once in a run (candidates: {chosen}, handed out before and '
              f'without a listener, then the kernel\'s choices; handed out: {again}; with no other candidate than {chosen}: {only[1]})', flush=True)
        if not once:
            failures.append('port choice: a number handed out twice')
        # The stub model server is a service this run starts: its number comes from the port choice too. Left to the stub, the kernel's
        # choice can be a number on which another process listens on another address, and the run ends in its setup (Refused).
        handed, real_choice, module = [], free_port, sys.modules[__name__]

        def choosing():
            handed.append(real_choice(candidates=(number,) + (0,) * PORT_CANDIDATES))
            return handed[-1]
        stubbed.root, module.free_port = root, choosing
        try:
            with contextlib.redirect_stdout(io.StringIO()):
                stubbed.start_stub()
            fault = ''
        except (AssertionError, Refused) as error:
            fault = f'; {type(error).__name__}: {error}'
        finally:
            module.free_port = real_choice
        own = not fault and handed == [stubbed.stub_port] and stubbed.stub_port != number and holds_listener(stubbed.stub_port, stubbed.stub.pid)
        print(f'{"ok" if own else "not ok"} - port choice: the stub model server listens on the number the port choice handed out for it, not on one of '
              f'its own choice (candidates: {number}, then the kernel\'s choices; handed out: {handed}; the stub listens on: {stubbed.stub_port}{fault})', flush=True)
        if not own:
            failures.append('port choice: the stub model server')
        for process in (stubbed.stub, loopback6):
            if process is not None:
                stop_group(process, KILL_WAIT_S)
        os.environ.update(PGHOSTADDR='192.0.2.1', PGSERVICE='elsewhere', PONYGIRLS_PASSWORD_FILE='/elsewhere')
        leaked = sorted(k for k in clean_env() if k.startswith(('PG', 'PONYGIRLS_')))
        print(f'{"not ok" if leaked else "ok"} - PostgreSQL tools and the provider get no PG*/PONYGIRLS_* override: {leaked}', flush=True)
        if leaked:
            failures.append('environment overrides')
        stop_group(listener, KILL_WAIT_S)
        exited = not send(listener.pidfd, 0)
        print(f'{"ok" if exited else "not ok"} - a stopped and reaped process is not signalled again through its pidfd', flush=True)
        if not exited:
            failures.append('pidfd after exit')
        cluster.pidfd = None
        unsignalled = cluster.forced_stop() is False
        print(f'{"ok" if unsignalled else "not ok"} - a forced stop without a captured postmaster identity signals nothing (root kept)', flush=True)
        if not unsignalled:
            failures.append('forced stop without identity')
    finally:
        signal.pthread_sigmask(signal.SIG_BLOCK, stops)  # a stop that comes during this cleanup waits for its end
        for process in (listener, loopback6, stubbed.stub):
            if process is not None:
                stop_group(process, KILL_WAIT_S)
        shutil.rmtree(foreign)
        other.remove()
        (root.path / MARKER).write_text(root.nonce + '\n')  # a stop may have come while the marker was another's (the row above)
        root.remove()
        signal.pthread_sigmask(signal.SIG_UNBLOCK, stops)
    small = ('1', '2b', '2', '5', '6', '4', '3a', '3b')
    for label, held in ((f'rule set {RULE_SET} = r7', RULE_SET == 'r7'),
                        (f'sets {SETS} = the set table\'s {tuple(CASES_OF)} (no FULL: rev 4)', SETS == tuple(CASES_OF) == ('SMALL', 'POOL')),
                        (f'SMALL = POOL = {" ".join(small)} (case 3 retired, in no set)', CASES_OF['SMALL'] == CASES_OF['POOL'] == small),
                        (f'case 4\'s fenced contract and case 6\'s pool rule judged on {POOL_JUDGED} only', POOL_JUDGED == ('POOL',)),
                        ('a run naming FULL is a usage error (exit 2)', main(['FULL']) == 2)):
        print(f'{"ok" if held else "not ok"} - set table: {label}', flush=True)
        if not held:
            failures.append(f'set table: {label}')
    with contextlib.closing(UebaFixture()) as wire:
        for label, held, detail in enforcement_checks(sys.modules[__name__], wire):
            print(f'{"ok" if held else "not ok"} - {label}: {detail}', flush=True)
            if not held:
                failures.append(label)
    for line in SAMPLE_LINES:
        text, parsed = parse(line)
        if len(parsed) != 1:
            failures.append(text)
        print(f'{"ok" if len(parsed) == 1 else "not ok"} - parsed {text!r}: {parsed}', flush=True)
    for line in NEAR_MISSES:
        text, parsed = parse(line)
        if parsed:
            failures.append(text)
        print(f'{"not ok" if parsed else "ok"} - not taken {text!r}: {parsed}', flush=True)
    print(json.dumps(dict(selfCheck='passed' if not failures else 'failed', failures=failures)), flush=True)
    return 0 if not failures else 1


# ---------------------------------------------------------------- reparse (offline, stored logs only)

STORED_LINE = re.compile(r'^\s*(-?\d+\.\d+) (out|err) (.*)$')
LATE_LABELS = ('every Complete job published through', 'a correlated hold')
# The stored per-line seconds count from the run's clock origin t0 (Run.__init__), whose wall time is not stored: report.json's
# startedAt is the wall second (truncated) taken just before; T0_SLACK_S bounds the gap (generous: it only widens the
# uncertainty, so more outcomes become UNDETERMINED, none easier).
T0_SLACK_S = 1.0
# The patterns each log-derived check reads: (processes, pattern keys). FAILURE, the 53300 substring and the server-log
# patterns are the same in both parsers and are not listed.
UNDETERMINED = 'UNDETERMINED'


def stored_lines(path):
    """(seconds since the run's clock origin, stream, text) of a stored per-process log (Service.read's format)."""
    found = []
    for raw in path.read_text(errors='replace').splitlines():
        match = STORED_LINE.match(raw)
        if match:
            found.append((float(match[1]), match[2], ANSI.sub('', match[3])))
    return found


def check_dependency(label):
    """(service or None for all three, pattern key, rule) of a check the logger-prefixed patterns feed, else None."""
    name = label.split(':', 1)[0] if label.split(':', 1)[0] in SERVICES else None
    if 'database-wait code=' in label and 'exactly one' in label:
        return name, 'WAIT', 'wait'
    if name and label.startswith(f'{name}: ready after'):
        return name, 'READY', 'ready-after'
    if 'print their ready lines within' in label:
        return None, 'READY', 'ready-startup'
    if 'held for' in label or label.startswith('a correlated hold'):
        return 'chronicle', 'HELD', 'hold'
    return None


def pattern_of(patterns, key, name):
    return patterns[key][name] if key == 'READY' else patterns[key]


def reparse(run_dir):
    """Re-evaluates a stored run's checks that the logger-prefixed patterns feed, with e66d4736's patterns (OLD_PATTERNS) and
    the current ones: the lines the two disagree on, and per check: unchanged when both take exactly the same lines of
    every log the check reads (the live run evaluated that same input), else re-evaluated by the live rule from stored data,
    else UNDETERMINED (a needed log or correlation datum not stored). Nothing is re-queried."""
    run_dir = Path(run_dir)
    report = json.loads((run_dir / 'report.json').read_text())
    if report['set'] not in SETS:
        print(f'usage: reparse judges reports of the sets {" ".join(SETS)}; {run_dir} is a run of the set {report["set"]} (FULL: retired in rule '
              f'set {RULE_SET} rev 4)', file=sys.stderr)
        return 2
    started = datetime.datetime.fromisoformat(report['startedAt']).timestamp()
    held_class = hold_rule(report.get('ruleRevision'))
    out = [f'# reparse of {run_dir}', '', f'set {report["set"]}, rule set {report.get("ruleSet", "not recorded (before r6 naming)")}, '
           f'supplementary {report.get("supplementary")}, chronicle claim order {report.get("chronicleClaimOrder", "not recorded (a report of a script before the hook)")}, verdicts in report.json {report["verdicts"]}', '']
    changed = []
    for case in report['cases']:
        ident = case['case']
        logs = {name: stored_lines(run_dir / f'case{ident}-{name}.log') if (run_dir / f'case{ident}-{name}.log').exists() else None for name in SERVICES}
        out.append(f'## case {ident}: verdict before {case["verdict"]}')
        out.append(f'- process logs missing: {[n for n, lines in logs.items() if lines is None] or "none"}')
        disagree = {}
        for name, lines in logs.items():
            for key in ('READY', 'WAIT', 'WAIT_READY', 'HELD', 'TERMINAL'):
                for t, stream, text in lines or ():
                    old, new = bool(pattern_of(OLD_PATTERNS, key, name).search(text)), bool(pattern_of(PATTERNS, key, name).search(text))
                    if old != new:
                        disagree.setdefault((name, key), []).append((t, stream, text, 'old skipped, fixed takes' if new else 'old takes, fixed skips'))
        out.append(f'- lines the two parsers disagree on: {sum(len(v) for v in disagree.values())}')
        out += [f'  - {name} {key} t={t:.3f} {stream} ({how}): `{text}`' for (name, key), items in disagree.items() for t, stream, text, how in items]
        evaluated = []
        for check in [dict(c, kind='check') for c in case.get('checks', [])] + [dict(v, kind='late' if v['label'].startswith(LATE_LABELS) else 'mechanics')
                                                                                 for v in case.get('validity', [])]:
            dependency = check_dependency(check['label'])
            if dependency is None:
                evaluated.append((check, check['ok'], 'not fed by a logger-prefixed pattern (SQL, probes, processes, the cluster, raw R-c lines, '
                                                      'the 53300 substring or the server log): as recorded'))
                continue
            name, key, rule = dependency
            names = [name] if name else list(SERVICES)
            if any(logs[n] is None for n in names):
                evaluated.append((check, UNDETERMINED, f'needed process log(s) missing: {[n for n in names if logs[n] is None]}'))
            elif not any((n, key) in disagree for n in names):
                evaluated.append((check, check['ok'], f'{key} takes exactly the same lines of {names} under both parsers: the live input, unchanged'))
            else:
                after, how = reevaluate(rule, check, case, logs, names, key, started, held_class)
                evaluated.append((check, after, how))
        for check, after, how in evaluated:
            if after != check['ok']:
                out.append(f'- **outcome changes** ({check["kind"]}): {check["label"]}: {check["ok"]} -> {after} ({how})')
        out += [f'- fed by a logger-prefixed pattern ({check["kind"]}): {check["label"]}: before {check["ok"]}, after {after} — {how}'
                for check, after, how in evaluated if not how.startswith('not fed')]
        verdict = reverdict(case, evaluated, report['set'])
        out += [f'- verdict before {case["verdict"]}, after {verdict}', '']
        if verdict != case['verdict']:
            changed.append((ident, case['verdict'], verdict))
    head = (f'VERDICT CHANGE: {", ".join(f"case {i}: {b} -> {a}" for i, b, a in changed)}' if changed else 'No verdict changes with the fixed parser.')
    print('\n'.join([head, ''] + out), flush=True)
    return 0


def first_t(lines, pattern):
    return next((t for t, _, text in lines if pattern.search(text)), None)


def reevaluate(rule, check, case, logs, names, key, started, held_class):
    """A check whose input the parsers disagree on, by the live rule from stored data, or UNDETERMINED."""
    detail = check['detail'] if isinstance(check['detail'], dict) else {}
    if rule == 'wait':
        name = names[0]
        code = check['label'].split('code=')[1].split('`')[0]
        waits = [text for _, _, text in logs[name] if WAIT.search(text)]
        return len(waits) == 1 and WAIT.search(waits[0])[2] == code, f'WAIT over {name}\'s output takes {len(waits)} line(s)'
    if rule == 'ready-after':
        name = names[0]
        old, new = first_t(logs[name], OLD_PATTERNS['READY'][name]), first_t(logs[name], READY[name])
        recorded = [detail.get(k) for k in ('readyAfterPgStartSeconds', 'readyAfterPromoteSeconds') if detail.get(k) is not None]
        accepting = [detail.get(k) for k in ('readyAfterAcceptingSeconds', 'readyAfterRecoveryEndSeconds') if detail.get(k) is not None]
        if old is None or new is None or not recorded or not accepting:
            return UNDETERMINED, f'first READY t old {old}, fixed {new}; the bounds need the recorded offsets of the old first line: not all stored'
        shift, bound = new - old, READY_AFTER_PG_S if 'readyAfterPgStartSeconds' in detail else READY_AFTER_PROMOTE_S
        # Both offsets were taken from the old first line on the same clock; the fixed first line moves them by `shift`
        # (the stored seconds are rounded to 1 ms, the recorded offsets to 10 ms or 1 ms: a margin below that is UNDETERMINED).
        after_start, after_accepting = recorded[0] + shift, accepting[0] + shift
        if abs(after_accepting) < 0.011 or abs(after_start - bound) < 0.011:
            return UNDETERMINED, f'shifted by {shift:.3f} s the readiness is within rounding of a bound'
        return after_accepting > 0 and after_start <= bound, f'first READY line moves by {shift:.3f} s'
    if rule == 'ready-startup':
        seconds = detail if all(isinstance(detail.get(n), (int, float)) for n in names) else None
        if seconds is None:
            return UNDETERMINED, 'the recorded start-to-ready seconds are not stored for every process'
        moved = {}
        for name in names:
            old, new = first_t(logs[name], OLD_PATTERNS['READY'][name]), first_t(logs[name], READY[name])
            if old is None or new is None:
                return UNDETERMINED, f'{name}: first READY t old {old}, fixed {new}'
            moved[name] = seconds[name] + new - old
        return all(value <= START_READY_S for value in moved.values()), f'start-to-ready seconds with the fixed first lines: {moved}'
    if rule == 'hold':
        return held_again(check, case, logs['chronicle'], started, held_class)
    return UNDETERMINED, f'no offline rule for {rule}'


def held_again(check, case, lines, started, held_class):
    """Case 3b's hold check by the live rule: strict_holds() over the stored Chronicle lines (the same parser, nextAttemptAt
    validated), the required jobs as report.json recorded them (inScope), the hold class of the report's own rule revision
    (`held_class`: hold_rule), arrival
    inside [shutdown request, readiness + CORRELATE_S]. A line's arrival wall time is known only within [startedAt + t,
    startedAt + 1 + T0_SLACK_S + t] (t0's wall time is not stored): a line straddling a bound is UNDETERMINED. The 3a and
    case-3 holds need the cancellation times per job (sessions to jobs), which were not stored: UNDETERMINED."""
    detail = check['detail'] if isinstance(check['detail'], dict) else {}
    if 'inScope' not in detail:
        return UNDETERMINED, 'the cancellation times per job (the sessions-to-jobs map) were not stored'
    restart = case.get('measurements', {}).get('restart', {})
    start, ready = restart.get('shutdownMarker'), restart.get('readyMarker')
    if start is None or ready is None:
        return UNDETERMINED, 'restart markers not recorded'
    required = set(detail['inScope'])
    holds = strict_holds_of([((started + t, started + 1 + T0_SLACK_S + t), text) for t, _, text in lines], {job: None for job in required})
    inside, unsure = set(), []
    for hold in holds:
        if not held_class(hold):
            continue
        low, high = hold['wall']
        if start <= low and high <= ready + CORRELATE_S:
            inside.add(hold['jobId'])
        elif high >= start and low <= ready + CORRELATE_S:
            unsure.append(hold['jobId'])
    if required <= inside:
        return bool(required), f'strict_holds over the stored lines ({held_class.__name__}): in-scope jobs held inside the window {sorted(inside)} of {sorted(required)}'
    if unsure:
        return UNDETERMINED, f'holds of {sorted(unsure)} straddle a window bound within the stored clock uncertainty'
    return False, f'in-scope jobs held inside the window ({held_class.__name__}): {sorted(inside)} of {sorted(required)}'


def reverdict(case, evaluated, set_name):
    if any(after == UNDETERMINED for _, after, _ in evaluated):
        return UNDETERMINED
    mechanics = [after for check, after, _ in evaluated if check['kind'] == 'mechanics']
    checks = [after for check, after, _ in evaluated if check['kind'] == 'check']
    late = [after for check, after, _ in evaluated if check['kind'] == 'late']
    if 'harnessError' in case or not all(mechanics):
        return 'INVALID'
    if case['case'] == '6' and set_name not in POOL_JUDGED:
        return 'BASELINE'
    if not all(checks):
        return 'FAIL'
    return 'PASS' if all(late) else 'INVALID'


# ---------------------------------------------------------------- main

def terminated(signum, frame):
    raise SystemExit(128 + signum)


# The exit status of a run that ended without a verdict, by the harness's own failure. Not 1: that is a case's FAIL.
HARNESS_EXIT = 4


def harness_end(set_name, results, error, seconds):
    """A harness error that is no case's INVALID ended the run: its own start (the root, the cluster, the stub model server), a
    port choice without a number, an error class a case's INVALID does not name, the cleanup or the writing of the report.
    The run has no verdict; the cases judged before the end are named, not reported. One final line and HARNESS_EXIT (main
    comes here after the cleanup). NoFreePort and Refused say everything in their message; any other error, and one raised
    while another was being handled (the cleanup after a failure), first prints its traceback."""
    if not isinstance(error, (NoFreePort, Refused)) or error.__context__ is not None:
        traceback.print_exception(error)
    print(json.dumps(dict(set=set_name, wallSeconds=round(seconds, 1), ended='without a verdict', harnessError=f'{type(error).__name__}: {str(error)[:2000]}',
                          judgedBefore={r['case']: r['verdict'] for r in results})), flush=True)
    return HARNESS_EXIT


def refused_arguments(argv):
    """A run's arguments that name no live set (e.g. the retired FULL) or an unknown case: the usage printed, True."""
    if argv and argv[0] in SETS and all(case in CASES for case in argv[1:]):
        return False
    print('usage: restart-acceptance.py SMALL|POOL [CASE...] | self-check | reparse RUN-DIR   (cases: ' + ' '.join(ORDER) + ')', file=sys.stderr)
    return True


def main(argv):
    if argv == ['self-check']:
        return self_check()
    if len(argv) == 2 and argv[0] == 'reparse':
        return reparse(argv[1])
    if argv[:1] == ['arguments']:  # restart-acceptance.sh: a run's arguments, then the claim order variable, checked before its other run-only variables
        if refused_arguments(argv[1:]):
            return 2
        claim_order_error = claim_order_of(os.environ)[1]
        if claim_order_error:
            print(claim_order_error, file=sys.stderr)
            return 2
        return 0
    if refused_arguments(argv):
        return 2
    try:
        supplement_3b_down = float(os.environ.get(SUPPLEMENT_3B_DOWN_VARIABLE, '0'))
    except ValueError:
        print(f'{SUPPLEMENT_3B_DOWN_VARIABLE} must be a number of seconds', file=sys.stderr)
        return 2
    claim_order, claim_order_error = claim_order_of(os.environ)
    if claim_order_error:
        print(claim_order_error, file=sys.stderr)
        return 2
    set_name, selected = argv[0], [case for case in ORDER if case in (argv[1:] or CASES_OF[argv[0]])]
    calibration, calibration_source = None, None
    if set_name in POOL_JUDGED and '6' in selected:
        try:
            calibration, calibration_source = registered_calibration(os.environ.get('RESTART_ACC_CALIBRATION'))
        except (OSError, ValueError, KeyError, AssertionError, StopIteration) as error:
            print(f'{set_name} case 6 needs RESTART_ACC_CALIBRATION={REGISTERED_CALIBRATION["path"]} (rule set {RULE_SET}): {error}', file=sys.stderr)
            return 2
    out = Path(os.environ['RESTART_ACC_OUT'])
    if not out.is_absolute() or (out.exists() and any(out.iterdir())):
        print('RESTART_ACC_OUT must be an absolute path to a new or empty directory', file=sys.stderr)
        return 2
    packages = {name: Path(os.environ[f'RESTART_ACC_{name.upper()}']).resolve(strict=True) for name in SERVICES}
    for name, package in packages.items():
        if not (package / 'bin' / f'{name}-server').is_file():
            print(f'{package} has no bin/{name}-server', file=sys.stderr)
            return 2
    out.mkdir(mode=0o700, parents=True, exist_ok=True)
    for signum in (signal.SIGTERM, signal.SIGINT, signal.SIGHUP):
        signal.signal(signum, terminated)
    started_at, results, run, began = datetime.datetime.now(datetime.UTC).isoformat(timespec='seconds'), [], None, now()
    try:
        try:
            run = Run(set_name, out, packages, calibration)
            run.calibration_source, run.supplement_3b_down = calibration_source, supplement_3b_down
            run.claim_order = claim_order
            note(f'restart acceptance, rule set {RULE_SET} rev {RULE_REVISION}, set {set_name}, cases {" ".join(selected)}, packages {json.dumps({k: str(v) for k, v in packages.items()})}, root {run.root.path}'
                 + (f', calibration {json.dumps(calibration_source)}' if calibration_source else '')
                 + f', chronicle indexing.claimOrder {claim_order or CLAIM_ORDER_UNSET}')
            if supplement_3b_down:
                note(f'SUPPLEMENTARY run (not counted): case 3b keeps PostgreSQL down {supplement_3b_down} s')
            run.setup()
            for ident in selected:
                try:
                    results.append(CASES[ident](run))
                except (AssertionError, Refused, OSError, subprocess.SubprocessError, ValueError, KeyError, TypeError, AttributeError) as error:  # not NoFreePort: it ends the run
                    print(f'case {ident}: INVALID (harness: {type(error).__name__}: {str(error)[:1000]})', flush=True)
                    results.append(dict(case=ident, verdict='INVALID', harnessError=f'{type(error).__name__}: {str(error)[:2000]}'))
        finally:
            for signum in (signal.SIGTERM, signal.SIGINT, signal.SIGHUP):
                signal.signal(signum, signal.SIG_IGN)
            if run is not None:
                run.cleanup()
        verdicts = {r['case']: r['verdict'] for r in results}
        summary = dict(set=set_name, ruleSet=RULE_SET, ruleRevision=RULE_REVISION, calibration=calibration_source, startedAt=started_at, wallSeconds=round(now() - run.t0, 1), verdicts=verdicts, cases=results)
        if supplement_3b_down:
            summary['supplementary'] = dict(case3bDownSeconds=supplement_3b_down, counted=False)
        summary['chronicleClaimOrder'] = claim_order or CLAIM_ORDER_UNSET
        unfinished = out / 'report.json.unfinished'  # report.json is there whole or not at all
        try:
            unfinished.write_text(json.dumps(summary, indent=1))
            unfinished.replace(out / 'report.json')
        finally:
            unfinished.unlink(missing_ok=True)
    except Exception as error:  # no case's INVALID (the run's own start, NoFreePort, another error class, the cleanup, the report): no verdict
        return harness_end(set_name, results, error, now() - began)
    print(json.dumps(dict(set=set_name, wallSeconds=summary['wallSeconds'], verdicts=verdicts)), flush=True)
    values = set(verdicts.values())
    return 1 if 'FAIL' in values else 3 if 'INVALID' in values else 0


if __name__ == '__main__':
    sys.exit(main(sys.argv[1:]))
