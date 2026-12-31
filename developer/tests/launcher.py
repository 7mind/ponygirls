"""Exercise the installed launcher, without a database, provider, web bundle or pre-existing identity."""

import http.client
import json
import os
import signal
import socket
import subprocess
import sys
import tempfile
import time
import uuid
from contextlib import ExitStack, contextmanager
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[2] / 'scripts'))
from ueba_fixture import MEDIA_TYPE, UebaFixture

HOST = "127.0.0.1"
SERVICES = ("haystack", "manure", "chronicle", "blabber")


def require(condition, reason):
    if not condition:
        raise AssertionError(reason)


def request(wire, service, port, path, status, reply_type, *, body=None, token=None, browser=None):
    headers = {"Accept": MEDIA_TYPE}
    if token:
        headers["Authorization"] = "Bearer " + token
    if browser is not None:
        headers["Origin"] = f"http://{HOST}:{port}"
        if browser:
            headers["Cookie"] = browser
    if body is not None:
        headers["Content-Type"] = MEDIA_TYPE
    connection = http.client.HTTPConnection(HOST, port, timeout=10)
    try:
        connection.request("GET" if body is None else "POST", path, body, headers)
        response = connection.getresponse()
        require(response.status == status, f"{path}: expected HTTP {status}, received {response.status}")
        data = response.read()
        require(response.getheader('Content-Type') == MEDIA_TYPE, f'{path}: wrong reply type')
        return wire.decode(service, reply_type, data), response.getheader("Set-Cookie")
    finally:
        connection.close()


def exercise(ports, secrets):
    wire = UebaFixture()

    def call(service, path, status, reply_type, **kwargs):
        return request(wire, service, ports[service], path, status, reply_type, **kwargs)

    # Cross-service credentials have the right shape and must still fail authentication.
    for name in ("haystack", "blabber"):
        identity, _ = call(name, "/api/v1/whoami", 200, "Identity", token=secrets[name])
        require(identity["userId"] == "developer", f"{name} authenticated the wrong principal")
        call(name, "/api/v1/whoami", 401, "Failure", token=secrets["manure"])
    capabilities, _ = call("blabber", "/api/v1/capabilities", 200, "SearchCapabilities", token=secrets["blabber"])
    require("Semantic" in capabilities["modes"], "Blabber has no embedding provider")

    envelope = {"requestId": str(uuid.uuid4()), "apiVersion": "1.0.0", "command": {"Whoami": {}}}
    command = wire.encode('manure', 'ClientEnvelope', envelope)
    reply, _ = call("manure", "/api/current", 200, "ServerEnvelope", token=secrets["manure"], body=command)
    require(reply["result"]["Identity"]["principal"]["userId"] == "developer", "wrong Manure principal")
    call("manure", "/api/current", 401, "ServerEnvelope", token=secrets["blabber"], body=command)

    login = {"login": "developer", "password": secrets["chronicle"]}
    _, session = call("chronicle", "/api/login", 200, "LoginResponse", body=wire.encode('chronicle', 'LoginRequest', login), browser="")
    require(session is not None, "no Chronicle browser session")
    request(wire, 'account', ports["chronicle"], "/api/account/v1", 200, 'GET /api/account/v1 200', browser=session.split(";", 1)[0])
    call("chronicle", "/api/login", 401, "Failure", body=wire.encode('chronicle', 'LoginRequest', {**login, "password": secrets["haystack"]}), browser="")

    document = {"title": "harbour", "description": "local", "fields": {}, "type": "fact", "status": "actual",
                "importance": "low", "human-attention": "cleared", "links": []}
    put = {"key": "dev:harbour", "document": {"json": json.dumps(document)}, "expectedRevision": 0,
           "requestId": "0193e8d5-6f5c-7a1b-8c2d-000000000001"}
    call("haystack", "/api/v1/put", 200, "PutResult", body=wire.encode('haystack', 'PutRequest', put), token=secrets["haystack"])
    query = {"query": "harbour", "mode": "Semantic", "project": None, "includeArchived": False, "offset": 0, "limit": 10}
    deadline = time.monotonic() + 30
    while True:
        result, _ = call("haystack", "/api/v1/retrieve", 200, "RetrieveResult", body=wire.encode('haystack', 'RetrieveRequest', query), token=secrets["haystack"])
        if int(result["pending"]) == 0:
            break
        require(time.monotonic() < deadline, "Haystack index did not publish")
        time.sleep(0.1)
    require([entry["key"] for entry in result["sources"]] == [put["key"]], "wrong published Haystack item")
    wire.close()


def ready(log, ports, directory):
    files = {}
    for line in log.read_text().splitlines():
        if not line.startswith("{"):
            continue
        try:
            event = json.loads(line).get("event", {})
        except json.JSONDecodeError:  # last line may still be in flight
            continue
        if not isinstance(event, dict) or "credential" not in event:
            continue
        name = event["name"]
        require(name not in files and event["origin"] == f"http://{HOST}:{ports[name]}", "unexpected bound address")
        path = Path(event["credential"])
        require(path.resolve().is_relative_to(directory.resolve()), "credential outside private test root")
        files[name] = path
    return files


@contextmanager
def launch(program, block_last):
    with tempfile.TemporaryDirectory() as work, ExitStack() as stack:
        root = Path(work)
        sockets = [stack.enter_context(socket.socket()) for _ in SERVICES]
        for listener in sockets:
            listener.bind((HOST, 0))
        ports = {name: listener.getsockname()[1] for name, listener in zip(SERVICES, sockets)}
        config = root / "ports.conf"
        config.write_text(json.dumps({"developer": ports}))
        for listener in sockets[:-1]:
            listener.close()
        if block_last:
            sockets[-1].listen()
        else:
            sockets[-1].close()
        log = root / "output"
        env = {**os.environ, "JAVA_TOOL_OPTIONS": f"-Djava.io.tmpdir={root}"}
        with log.open("wb") as output:
            process = subprocess.Popen([program, "-lf", "json", "-c", str(config)], cwd=root, env=env,
                                       stdout=output, stderr=subprocess.STDOUT, stdin=subprocess.DEVNULL)
            try:
                yield process, ports, root, log
            finally:
                if process.poll() is None:
                    process.terminate()
                    try:
                        process.wait(timeout=30)
                    except subprocess.TimeoutExpired:
                        process.kill()
                        process.wait()
                        raise
        require(not list(root.glob("ponygirls-*")), "service directories left after exit")
        for port in list(ports.values())[:3 if block_last else 4]:
            with socket.socket() as check:
                check.settimeout(1)
                require(check.connect_ex((HOST, port)) != 0, "listener still reachable after process exit")


def main(program):
    with launch(program, False) as (process, ports, root, log):
        deadline = time.monotonic() + 60
        while len(files := ready(log, ports, root)) < len(ports):
            require(process.poll() is None, f"startup failed; ready: {sorted(files)}")
            require(time.monotonic() < deadline, f"startup stalled; ready: {sorted(files)}")
            time.sleep(0.1)
        require(all(set(path.parent.iterdir()) == {path} for path in files.values()),
                "a service wrote more than the credential handoff")
        secrets = {name: path.read_text().strip() for name, path in files.items()}
        require(len(set(secrets.values())) == len(ports), "a credential was shared")
        exercise(ports, secrets)
        process.terminate()
        require(process.wait(timeout=30) in (0, 128 + signal.SIGTERM), "unexpected shutdown status")
        require(not any(value in log.read_text() for value in secrets.values()), "credential in output")
    print("One JVM: four authenticated APIs, isolated credentials, semantic publication, clean shutdown")
    with launch(program, True) as (process, ports, root, log):
        require(process.wait(timeout=60) == 1, "occupied final port did not fail the launch")
        require(set(ready(log, ports, root)) == set(SERVICES[:-1]), "did not exercise partial startup")
    print("Occupied fourth port: process failed and released the first three roles")


if __name__ == "__main__":
    main(str(Path(sys.argv[1]).resolve()))
