"""Shared helpers of the ClickHouse design experiments (not production code).

Every experiment owns one container named ponygirls-ch-design-<name>, started from the official image with memory and
CPU limits, ports published on 127.0.0.1 only, no host mount (the image's anonymous volume holds the data and is
removed with the container). Queries go through the HTTP interface, as the recommended client would.
"""
import json, os, subprocess, sys, time, urllib.error, urllib.parse, urllib.request, uuid

IMAGE = os.environ.get("CH_DESIGN_IMAGE", "clickhouse/clickhouse-server:26.10")
PREFIX = "ponygirls-ch-design-"
PASSWORD = "design"  # a throwaway password of a throwaway container, required by the image to open the HTTP port


def sh(*args, check=True, capture=True, timeout=600):
    r = subprocess.run(list(args), check=False, capture_output=capture, text=True, timeout=timeout)
    if check and r.returncode != 0:
        raise RuntimeError(f"{' '.join(args)} -> {r.returncode}: {r.stderr.strip()[:2000]}")
    return (r.stdout or "").strip()


KEEPER = """<clickhouse>
  <allow_experimental_transactions>1</allow_experimental_transactions>
  <keeper_server><tcp_port>{KEEPER_PORT}</tcp_port><server_id>1</server_id>
    <log_storage_path>/var/lib/clickhouse/coordination/log</log_storage_path>
    <snapshot_storage_path>/var/lib/clickhouse/coordination/snapshots</snapshot_storage_path>
    <raft_configuration><server><id>1</id><hostname>localhost</hostname><port>{RAFT_PORT}</port></server></raft_configuration>
  </keeper_server>
  <zookeeper><node><host>localhost</host><port>{KEEPER_PORT}</port></node></zookeeper>
</clickhouse>"""


class HttpError(Exception):
    def __init__(self, status, body, headers=None):
        super().__init__(f"HTTP {status}: {body[:400]}")
        self.status, self.body, self.headers = status, body, headers or {}


class Server:
    def __init__(self, name, config=None, users=None, memory="6g", cpus="4"):
        self.name = PREFIX + name
        self.config, self.users, self.memory, self.cpus = config, users, memory, cpus
        self.port = None

    # -- lifecycle ---------------------------------------------------------------------------------------------
    def start(self):
        sh("docker", "rm", "-f", "-v", self.name, check=False)
        sh("docker", "create", "--name", self.name, "--memory", self.memory, "--cpus", self.cpus,
           "--ulimit", "nofile=262144:262144", "-p", "127.0.0.1::8123",
           "-e", "CLICKHOUSE_PASSWORD=" + PASSWORD, "-e", "CLICKHOUSE_DEFAULT_ACCESS_MANAGEMENT=1",
           "-e", "CLICKHOUSE_SKIP_USER_SETUP=0", IMAGE)
        for path, text in ((("/etc/clickhouse-server/config.d/design.xml", self.config),
                            ("/etc/clickhouse-server/users.d/design.xml", self.users))):
            if text:
                tmp = f"/tmp/{self.name}-{uuid.uuid4().hex}.xml"
                with open(tmp, "w") as f:
                    f.write(text.replace("{KEEPER_PORT}", "9181").replace("{RAFT_PORT}", "9234"))
                try:
                    sh("docker", "cp", tmp, f"{self.name}:{path}")
                finally:
                    os.remove(tmp)
        sh("docker", "start", self.name)
        self._port()
        self.wait()
        return self

    def _port(self):
        out = sh("docker", "port", self.name, "8123/tcp")
        self.port = int(out.splitlines()[0].rsplit(":", 1)[1])

    def wait(self, seconds=90):
        deadline = time.time() + seconds
        last = None
        while time.time() < deadline:
            try:
                if self.q("SELECT 1") == "1":
                    return
            except Exception as e:  # noqa: BLE001 - the server is starting
                last = e
            time.sleep(0.2)
        raise RuntimeError(f"{self.name} did not answer in {seconds}s: {last}\n" + sh("docker", "logs", "--tail", "40", self.name, check=False))

    def kill9(self):
        """SIGKILL of the server process (PID 1 of the container): what `kill -9` leaves on disk."""
        sh("docker", "kill", "--signal", "KILL", self.name)

    def restart_after_kill(self):
        sh("docker", "start", self.name)
        self._port()
        self.wait()

    def remove(self):
        sh("docker", "rm", "-f", "-v", self.name, check=False)

    def __enter__(self):
        return self.start()

    def __exit__(self, *exc):
        self.remove()

    def headers(self):
        return {"X-ClickHouse-User": "default", "X-ClickHouse-Key": PASSWORD}

    def exec(self, command):
        """A shell command where the server's data directory is /var/lib/clickhouse (inside the container)."""
        return sh("docker", "exec", self.name, "bash", "-c", command, check=False)

    # -- HTTP --------------------------------------------------------------------------------------------------
    def request(self, sql, data=None, timeout=120, **settings):
        """POST of one statement. `data`: the rows of an INSERT, sent as the body after the statement in the URL."""
        params = {k: (str(v) if not isinstance(v, bool) else str(int(v))) for k, v in settings.items()}
        if data is None:
            body = sql.encode()
        else:
            params["query"] = sql
            body = data if isinstance(data, bytes) else data.encode()
        url = f"http://127.0.0.1:{self.port}/?" + urllib.parse.urlencode(params)
        req = urllib.request.Request(url, data=body, method="POST", headers=self.headers())
        try:
            with urllib.request.urlopen(req, timeout=timeout) as r:
                return r.status, dict(r.headers), r.read().decode("utf-8", "replace")
        except urllib.error.HTTPError as e:
            raise HttpError(e.code, e.read().decode("utf-8", "replace"), dict(e.headers)) from None

    def q(self, sql, data=None, timeout=120, **settings):
        return self.request(sql, data, timeout, **settings)[2].rstrip("\n")

    def rows(self, sql, **settings):
        out = self.q(sql + " FORMAT JSONCompact", **settings)
        return json.loads(out)["data"]

    def one(self, sql, **settings):
        r = self.rows(sql, **settings)
        return r[0][0] if r else None

    def multi(self, statements, **settings):
        for s in [x.strip() for x in statements.split(";") if x.strip()]:
            self.q(s, **settings)

    def version(self):
        return self.q("SELECT version()")


class NativeServer(Server):
    """The same interface over a ClickHouse binary run as a process this script owns: no Docker. This is how a Nix
    check would own its server (the flake's nixpkgs has clickhouse 26.10.4.207). Data, logs and configuration live in
    one temporary directory, removed with the server; every port is a free loopback port."""
    def __init__(self, name, binary, config=None, users=None, **_):
        super().__init__(name, config, users)
        self.binary, self.dir, self.process, self.ports = binary, None, None, None

    def headers(self):
        return {"X-ClickHouse-User": "default"}     # the embedded configuration: user default, no password, loopback only

    def exec(self, command):
        return sh("bash", "-c", command.replace("/var/lib/clickhouse", self.dir), check=False)

    def _free_ports(self, n):
        import socket
        socks = [socket.socket() for _ in range(n)]
        try:
            for s in socks: s.bind(("127.0.0.1", 0))
            return [s.getsockname()[1] for s in socks]
        finally:
            for s in socks: s.close()

    def _spawn(self):
        http, tcp, inter, mysql, pg, keeper, raft = self.ports
        args = [self.binary, "server"]
        if self.config:
            path = os.path.join(self.dir, "config.d"); os.makedirs(path, exist_ok=True)
            with open(os.path.join(path, "design.xml"), "w") as f:
                f.write(self.config.replace("/var/lib/clickhouse", self.dir).replace("{KEEPER_PORT}", str(keeper)).replace("{RAFT_PORT}", str(raft)))
        args += ["--", f"--path={self.dir}/", f"--http_port={http}", f"--tcp_port={tcp}", f"--interserver_http_port={inter}",
                 f"--mysql_port={mysql}", f"--postgresql_port={pg}", "--listen_host=127.0.0.1", "--logger.level=warning",
                 f"--logger.log={self.dir}/server.log", f"--logger.errorlog={self.dir}/server.err.log", "--logger.console=0"]
        self.process = subprocess.Popen(args, cwd=self.dir, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        self.port = http

    def start(self):
        import tempfile
        self.dir = tempfile.mkdtemp(prefix=self.name + "-")
        self.ports = self._free_ports(7)
        self._spawn(); self.wait()
        return self

    def kill9(self):
        self.process.kill(); self.process.wait()

    def restart_after_kill(self):
        self._spawn(); self.wait()

    def remove(self):
        import shutil
        if self.process and self.process.poll() is None:
            self.process.kill(); self.process.wait()
        if self.dir:
            shutil.rmtree(self.dir, ignore_errors=True)


def server(name, **kw):
    """A Docker container, or, when CH_DESIGN_NATIVE names a `clickhouse` binary, a process of that binary."""
    binary = os.environ.get("CH_DESIGN_NATIVE")
    return NativeServer(name, binary, **kw) if binary else Server(name, **kw)


class Report:
    """Prints what a step expects and what it observed, and fails the script at the end if any differed."""
    def __init__(self, title):
        self.failed = 0
        print(f"== {title}")

    def check(self, what, expected, observed):
        ok = expected == observed
        self.failed += 0 if ok else 1
        print(f"[{'ok' if ok else 'DIFFERENT'}] {what}\n      expected: {expected}\n      observed: {observed}")
        return ok

    def note(self, what, observed):
        print(f"[observed] {what}: {observed}")

    def done(self):
        print("== " + ("all as expected" if not self.failed else f"{self.failed} step(s) differ from the expectation"))
        sys.exit(1 if self.failed else 0)
