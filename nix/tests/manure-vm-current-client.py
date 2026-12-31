#!/usr/bin/env python3
"""Guest-only current-wire probes; NOT a server or compatibility adapter.

Behavioral-Active / Blackbox-GoodCommunication (installed native service).
The portable client and generated current_protocol own requests/codecs. TLS
connections go only to the private guest loopback; CERT_NONE proves transport
and Host routing, NOT SAN trust (the VM retains separate curl --cacert controls).
No credential/body values are printed.
"""
from __future__ import annotations

import argparse
from collections import Counter
from contextlib import closing
import hashlib
import http.client
from http.cookies import SimpleCookie
from html.parser import HTMLParser
import json
import os
from pathlib import Path
import re
import ssl
import subprocess
import sys
import time
from urllib.parse import urljoin, urlsplit
from uuid import UUID, uuid4

from manure import current_protocol as cp
from manure.client import ManureClient, read_token_file
from ueba_fixture import UebaFixture

API = "https://api.example.test"
TOKEN_FILE = "/srv/manure-test/token.raw"
HUMAN_TOKEN_FILE = "/srv/manure-test/human-token.raw"
HUMAN_PASSWORD_FILE = "/srv/manure-test/human-password.raw"
HUMAN_LOGIN = "human-login"
ACCOUNT_LOGIN_URL = API + "/api/account/v1/login"
# Content origin: the unlock page's own files are served from the root, the shared content shell under its reserved
# prefix; both come from the installed unlock_shell_dir (manure/web/unlock).
CONTENT_SHELL_PREFIX = "/__manure/shell/"
UNLOCK_RESOURCES = {CONTENT_SHELL_PREFIX + "ui/theme-init.js", CONTENT_SHELL_PREFIX + "ui/tokens.css",
                    CONTENT_SHELL_PREFIX + "ui/components.css", CONTENT_SHELL_PREFIX + "chrome.js",
                    "/styles.css", "/unlock.js"}
ZERO = UUID(int=0)
MAX_REPLY = 8 * 1024 * 1024


def structured(headers=None):
    return {**(headers or {}), "Accept": cp.UEBA_MEDIA_TYPE, "Content-Type": cp.UEBA_MEDIA_TYPE}


class GuestTransport:
    """Real guest TLS/HTTP, preserving authority; never a live host endpoint."""
    def request(self, method, url, headers, data, *, untyped_status=None):
        u = urlsplit(url)
        assert u.hostname in {"api.example.test", "strict.example.test", "127.0.0.1"} or re.fullmatch(r"[0-9a-f]{32}\.c\.example\.test", u.hostname or ""), "unexpected guest endpoint"
        assert u.scheme in {"http", "https"} and not u.username and not u.password, "invalid guest URL"
        if u.scheme == "https":
            context = ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT)
            context.check_hostname = False
            context.verify_mode = ssl.CERT_NONE
            connection = http.client.HTTPSConnection("127.0.0.1", u.port or 443, context=context, timeout=30)
        else:
            connection = http.client.HTTPConnection("127.0.0.1", u.port or 80, timeout=30)
        selected = {"Host": u.netloc, **headers}
        try:
            connection.request(method, (u.path or "/") + ("?" + u.query if u.query else ""), body=data, headers=selected)
            response = connection.getresponse()
            body = response.read(MAX_REPLY + 1)
            assert len(body) <= MAX_REPLY, "oversized fixture response"
            # The proxy may reject an oversized body itself; media refusals have no body.
            if headers.get("Accept") == cp.UEBA_MEDIA_TYPE and response.status != untyped_status:
                assert response.headers.get_all("Content-Type") == [cp.UEBA_MEDIA_TYPE], f"non-UEBA response (HTTP {response.status})"
            return response.status, dict(response.getheaders()), body
        finally:
            connection.close()


def checked_reply(status, payload, request_id, expected, expected_status=200, error=None, pre_envelope=False):
    if status != expected_status:
        variant, code = "invalid-envelope", "none"
        try:
            reply = cp.decode_ueba(cp.ServerEnvelope, payload).result
            variant = type(reply).__name__
            if isinstance(reply, cp.Result_Error):
                code = reply.failure.code.value
        except cp.ProtocolError:
            pass
        raise AssertionError(f"unexpected current HTTP status: expected={expected_status} actual={status} result={variant} error={code}")
    result = cp.decode_ueba(cp.ServerEnvelope, payload)
    assert result.requestId == request_id or (pre_envelope and result.requestId == ZERO and isinstance(result.result, cp.Result_Error)), "uncorrelated current response"
    if error is not None:
        assert isinstance(result.result, cp.Result_Error) and result.result.failure.code is cp.ErrorCode(error), "wrong current error"
    else:
        assert isinstance(result.result, expected), "wrong current result variant"
    return result.result


class Wire:
    def __init__(self, base=API):
        self.base = base
        self.transport = GuestTransport()

    def command(self, command, expected, *, bearer=False, headers=None, status=200, error=None, pre_envelope=False):
        request_id = uuid4()
        body = cp.encode_ueba(cp.ClientEnvelope(request_id, cp.API_VERSION, command))
        h = structured(headers)
        if bearer:
            h["Authorization"] = "Bearer " + read_token_file(TOKEN_FILE)
        code, response_headers, payload = self.transport.request("POST", self.base + "/api/current", h, body)
        return checked_reply(code, payload, request_id, expected, status, error, pre_envelope), response_headers


def version(args):
    headers = {}
    for value, name in ((args.host, "Host"), (args.xfp, "X-Forwarded-Proto"), (args.xfh, "X-Forwarded-Host")):
        if value is not None:
            headers[name] = value
    result, _ = Wire(args.base).command(cp.Command_Version(), cp.Result_Version, headers=headers,
        status=args.expect_status, error=args.expect_error, pre_envelope=args.expect_error is not None)
    if args.expect_error is None:
        assert result.versions.current == cp.API_VERSION and result.versions.supported == [cp.API_VERSION], "wrong current version set"
    print("CURRENT_VERSION_PROBE_OK")


def refused_legacy():
    # The version operation succeeds above. The old client gets no protocol reply, even for this harmless command.
    legacy = cp.dumps(cp.ClientEnvelope(uuid4(), cp.API_VERSION, cp.Command_Version()))
    for accept, expected in (("application/json", 406), (cp.UEBA_MEDIA_TYPE, 415)):
        status, headers, body = GuestTransport().request("POST", API + "/api/current",
            {"Content-Type": "application/json", "Accept": accept}, legacy, untyped_status=expected)
        received = {k.lower(): v for k, v in headers.items()}
        assert status == expected and not body and received.get("cache-control") == "no-store", "legacy wire admitted"
        assert "set-cookie" not in received, "media refusal sets cookie"
    print("CURRENT_LEGACY_MEDIA_REFUSED_OK")


def cookie(headers, name, same_site):
    parsed = SimpleCookie({k.lower(): v for k, v in headers.items()}["set-cookie"])
    assert list(parsed) == [name], "wrong cookie names"
    value = parsed[name]
    assert value["secure"] and value["httponly"] and value["path"] == "/" and not value["domain"] and value["samesite"].lower() == same_site.lower(), "cookie isolation attributes"
    return name + "=" + value.value


def account_login(account, login, password, headers, status, error=None):
    """Browser password login uses the shared account contract, not the management envelope."""
    route = "POST " + urlsplit(ACCOUNT_LOGIN_URL).path
    body = account.encode("account", route, {"login": login, "password": password})
    code, response_headers, payload = GuestTransport().request("POST", ACCOUNT_LOGIN_URL, structured(headers), body)
    assert code == status, f"unexpected account login status: expected={status} actual={code}"
    result = account.decode("account", f"{route} {code}", payload)
    if error is not None:
        assert set(result) == {"error"} and result["error"]["code"] == error, "wrong account login error"
        assert "set-cookie" not in {k.lower() for k in response_headers}, "rejected login sets cookie"
    return result, response_headers


def auth_probe():
    wire = Wire()
    agent_token = read_token_file(TOKEN_FILE)
    human_token = read_token_file(HUMAN_TOKEN_FILE)
    password = Path(HUMAN_PASSWORD_FILE).read_text()
    result, _ = wire.command(cp.Command_Whoami(), cp.Result_Identity, bearer=True)
    assert (result.principal.userId, result.principal.tokenId, result.principal.principalType) == ("w-agent", "default", cp.PrincipalType.Agent)
    # Token login is retired (manure/docs/current-api.md): rejected without a cookie, the Origin guard still comes first.
    for command, h, status, error in ((cp.Command_Login(human_token), {"Origin": API}, 400, "BadEnvelope"),
                                    (cp.Command_Login(agent_token), {"Origin": API}, 400, "BadEnvelope"),
                                    (cp.Command_Login(human_token), {}, 403, "Forbidden")):
        _, rejected = wire.command(command, cp.Result_Identity, headers=h, status=status, error=error)
        assert "set-cookie" not in {k.lower(): v for k, v in rejected.items()}, "rejected login sets cookie"
    with closing(UebaFixture()) as account:
        result, headers = account_login(account, HUMAN_LOGIN, password, {"Origin": API}, 200)
        assert result["user"]["id"] == "w-human" and result["user"]["login"] == HUMAN_LOGIN, "wrong account login user"
        session = cookie(headers, "__Host-manure", "Strict")
        result, _ = wire.command(cp.Command_Whoami(), cp.Result_Identity, headers={"Cookie": session})
        assert (result.principal.userId, result.principal.principalType) == ("w-human", cp.PrincipalType.Human), "session is not the human"
        assert result.principal.tokenId != "default", "browser session carries the configured token identity"
        account_login(account, HUMAN_LOGIN, human_token, {"Origin": API}, 401, "unauthorized")
        account_login(account, HUMAN_LOGIN, password, {}, 403, "forbidden")
    print("CURRENT_LOGIN_COOKIE_ORIGIN_OK")


def ready():
    config = json.loads(Path("/run/manure/manure-config.json").read_text())
    pid = int(subprocess.check_output(["systemctl", "show", "-p", "MainPID", "--value", "manure.service"], timeout=30))
    assert pid > 0
    package = Path(Path("/etc/manure-test/installed-package").read_text().strip())
    assert Path(f"/proc/{pid}/exe").resolve(strict=True) == (package / "bin/manure-server").resolve(strict=True)
    journal = subprocess.check_output(["journalctl", "-u", "manure.service", "-o", "cat", "--no-pager"], text=True, timeout=30)
    records = [json.loads(line.removeprefix("MANURE_READY ")) for line in journal.splitlines() if line.startswith("MANURE_READY ")]
    assert any(record == {"apiOrigin": config["api_origin"], "port": config["port"], "pid": pid} for record in records), "selected native child not ready"
    print("CURRENT_OWN_NATIVE_READY_OK")


def client():
    return ManureClient(API, token_file=TOKEN_FILE, transport=GuestTransport())


def handoff():
    c = client()
    data = b"hello manure"
    created = c.init_upload("vm", "dir", "internal", [{"path": "index.html", "kind": "file", "size": len(data), "sha256": hashlib.sha256(data).hexdigest()}])
    aid = created["artifact_id"]
    receipt = c.put_chunk(aid, "index.html", 0, data)
    assert receipt["received_bytes"] == len(data)
    published = c.publish(aid)
    grant = c.create_grant(aid)
    request_id = uuid4()
    control = cp.encode_ueba(cp.ContentEnvelope(request_id, cp.API_VERSION, cp.ContentCommand_RedeemGrant(grant["grant"])))
    status, headers, body = GuestTransport().request("POST", published["content_url"] + "/__manure/current", structured({"Origin": API}), control)
    checked_reply(status, body, request_id, cp.Result_Ok)
    content_cookie = cookie(headers, "__Host-mgrant", "Lax")
    status, _, payload = GuestTransport().request("GET", published["content_url"] + "/index.html", {"Cookie": content_cookie}, None)
    assert status == 200 and payload == data, "internal current handoff bytes"
    print("CURRENT_INTERNAL_HANDOFF_OK")


def body_bounds():
    for count, expected in ((2000, 200), (6000, 413)):
        request_id = uuid4()
        files = [cp.ManifestEntry_File("f%06d" % i + "x" * 790, 1, hashlib.sha256(b"").hexdigest()) for i in range(count)]
        command = cp.Command_InitUpload("body-bound", cp.ArtifactKind.Directory, cp.Visibility.Internal, None, files, [], None, None)
        payload = cp.encode_ueba(cp.ClientEnvelope(request_id, cp.API_VERSION, command))
        assert (1048576 < len(payload) < 4194304) if count == 2000 else len(payload) > 4194304, "body-bound fixture ineffective"
        code, _, raw = GuestTransport().request("POST", API + "/api/current",
            structured({"Authorization": "Bearer " + read_token_file(TOKEN_FILE)}), payload, untyped_status=413)
        assert code == expected, "proxy current command body bound"
        if expected == 200:
            checked_reply(code, raw, request_id, cp.Result_UploadInitialized)
    print("CURRENT_PROXY_BODY_BOUNDS_OK")


class Resources(HTMLParser):
    def __init__(self):
        super().__init__()
        self.urls = []
    def handle_starttag(self, tag, attrs):
        values = dict(attrs)
        if tag == "script" and "src" in values:
            self.urls.append(values["src"])
        if tag == "link" and values.get("rel") == "stylesheet":
            self.urls.append(values["href"])


def installed_shells():
    package = Path("/etc/manure-test/installed-package").read_text().strip()
    assert package.startswith("/nix/store/")
    pid = int(subprocess.check_output(["systemctl", "show", "-p", "MainPID", "--value", "manure.service"], timeout=30))
    executable = Path(f"/proc/{pid}/exe").resolve(strict=True)
    assert executable == (Path(package) / "bin/manure-server").resolve(strict=True), "not installed service executable"
    with executable.open("rb") as handle:
        assert handle.read(4) == b"\x7fELF", "not native Scala executable"
    config = json.loads(Path("/run/manure/manure-config.json").read_text())
    web = Path(package) / "share/manure/web"
    assert config["dashboard_dir"] == str(web / "dashboard") and config["unlock_shell_dir"] == str(web / "unlock"), "asset override hides installed defaults"
    for file in sorted((web / "dashboard").rglob("*")):
        if not file.is_file() or file.suffix not in {".html", ".js", ".css"}:
            continue
        relative = file.relative_to(web / "dashboard").as_posix()
        route = "/" if relative == "index.html" else "/" + relative
        status, headers, body = GuestTransport().request("GET", API + route, {}, None)
        assert status == 200 and body == file.read_bytes(), "installed dashboard byte mismatch"
        assert {k.lower(): v for k, v in headers.items()}["referrer-policy"] == ("strict-origin" if route == "/" else "no-referrer")
    c = client()
    created = c.init_upload("installed-unlock-shell", "dir", "external", [{"path": "index.html", "kind": "file", "size": 0, "sha256": hashlib.sha256(b"").hexdigest()}])
    content = c.publish(created["artifact_id"])["content_url"]
    status, headers, html = GuestTransport().request("GET", content, {}, None)
    assert status == 200 and {k.lower(): v for k, v in headers.items()}["referrer-policy"] == "strict-origin"
    assert html == (web / "unlock/index.html").read_bytes(), "installed unlock HTML mismatch"
    resources = Resources()
    resources.feed(html.decode("utf-8"))
    served = {urlsplit(urljoin(content, relative)).path: urljoin(content, relative) for relative in resources.urls}
    assert len(served) == len(resources.urls) and set(served) == UNLOCK_RESOURCES, "unlock resource inventory"
    for path, resource in served.items():
        assert urlsplit(resource).netloc == urlsplit(content).netloc
        status, _, body = GuestTransport().request("GET", resource, {}, None)
        installed = web / "unlock" / path.removeprefix(CONTENT_SHELL_PREFIX).removeprefix("/")
        assert status == 200 and body == installed.read_bytes(), "installed unlock resource mismatch"
    print("CURRENT_INSTALLED_NATIVE_AND_SHELL_BYTES_OK")


def status_for(aid):
    result, _ = Wire().command(cp.Command_GetUploadStatus(aid), cp.Result_UploadProgress, bearer=True)
    assert result.status.artifactId == aid, "wrong upload status artifact"
    return result.status


def interrupt_upload(source, output):
    output = Path(output)
    assert os.environ["MANURE_URL"] == API and os.environ["MANURE_TOKEN_FILE"] == TOKEN_FILE, "not the evaluated HM credential selection"
    cache = Path(os.environ["MANURE_CACHE_DIR"]) / "uploads"
    # Actual installed/HM CLI child, never a replacement uploader.
    with (output / "up1.json").open("wb") as stdout, (output / "up1.err").open("wb") as stderr:
        process = subprocess.Popen(["manure", "upload", source, "--access", "internal", "--json"], stdout=stdout, stderr=stderr)
        try:
            records = []
            for _ in range(300):
                records = sorted(cache.glob("*.json"))
                if records:
                    break
                assert process.poll() is None, "CLI exited before cache admission"
                time.sleep(0.02)
            assert len(records) == 1 and re.fullmatch(r"[0-9a-f]{32}", records[0].stem), "upload cache ID missing/ambiguous"
            aid = records[0].stem
            (output / "aid1").write_text(aid + "\n")
            for _ in range(300):
                status = status_for(aid)
                if status.files[0].receivedBytes > 0 and status.files[0].receivedRanges:
                    break
                assert process.poll() is None, "CLI exited before durable partial receipt"
                time.sleep(0.02)
            assert status.files[0].receivedBytes > 0 and status.files[0].receivedRanges, "no durable pre-kill receipts"
            process.kill()
            assert process.wait(timeout=30) == -9, "actual CLI was not SIGKILLed"
            (output / "kill-code").write_text("killed-exit:137\n")
        finally:
            if process.poll() is None:
                process.kill()
                process.wait(timeout=30)
    print("CURRENT_REAL_CLI_SIGKILL_OK")


def partial_status(status):
    assert re.fullmatch(r"[0-9a-f]{32}", status.artifactId), "invalid upload ID"
    assert status.state is cp.ArtifactState.Uploading and len(status.files) == 1
    file = status.files[0]
    assert file.path == "hm-big.bin" and 0 < file.receivedBytes < file.size and file.receivedRanges, "not a nonempty incomplete upload"
    ranges = [(r.start, r.endExclusive) for r in file.receivedRanges]
    assert all(0 <= start < end <= file.size for start, end in ranges)
    assert all(ranges[i][1] <= ranges[i + 1][0] for i in range(len(ranges) - 1))
    assert sum(end - start for start, end in ranges) == file.receivedBytes
    assert status.chunkBytes > 0
    assert all(start % status.chunkBytes == 0 and (end % status.chunkBytes == 0 or end == file.size) for start, end in ranges), "unaligned receipt ranges"
    return {offset for offset in range(0, file.size, status.chunkBytes)
            if not any(start <= offset and min(file.size, offset + status.chunkBytes) <= end for start, end in ranges)}


def snapshot_status(output):
    output = Path(output)
    aid = (output / "aid1").read_text().strip()
    status = status_for(aid)
    missing = partial_status(status)
    assert 0 < len(missing) < (status.files[0].size + status.chunkBytes - 1) // status.chunkBytes
    (output / "up-status.json").write_bytes(cp.dumps(status))
    (output / "rb").write_text(str(status.files[0].receivedBytes))
    (output / "tot").write_text(str(status.files[0].size))
    (output / "nr").write_text(str(len(status.files[0].receivedRanges)))
    print("CURRENT_DURABLE_PARTIAL_BASELINE_OK")


def check_resume(status_path, log_path, start_byte):
    status = cp.decode(cp.UploadStatus, cp.loads(Path(status_path).read_bytes()))
    missing = partial_status(status)
    raw = Path(log_path).read_bytes()
    assert 0 <= start_byte <= len(raw), "observer offset outside log"
    assert start_byte == 0 or raw[start_byte - 1:start_byte] == b"\n", "observer cursor splits a record"
    records = [cp.loads(line.encode("utf-8")) for line in raw[start_byte:].decode("utf-8").splitlines() if line]
    route = "/api/current/artifacts/" + status.artifactId + "/chunks"
    actual = []
    for record in records:
        assert set(record) == {"uri", "offset", "status"}, "unexpected observer fields"
        assert record["uri"] == route, "observer contains another artifact"
        assert record["status"] == "200", "failed/incomplete chunk in resume window"
        assert re.fullmatch(r"0|[1-9][0-9]{0,7}", record["offset"]), "invalid observer offset"
        actual.append(int(record["offset"]))
    assert Counter(actual) == Counter(missing), "missing/duplicate/already-acknowledged chunk PUT"
    print("CURRENT_EXACT_MISSING_OFFSETS_ONLY_OK")


def check_cache(directory):
    # The token and digest are never passed to the privacy checker in argv. Redact even a failing canary.
    from manure_guardlib import GuardFailed, check_canaries_absent
    token = read_token_file(TOKEN_FILE)
    records = list(Path(directory).glob("*.json"))
    assert len(records) == 1, "upload cache record missing/ambiguous"
    try:
        check_canaries_absent(records[0].read_text(), [token, hashlib.sha256(token.encode()).hexdigest()])
    except GuardFailed:
        raise AssertionError("credential in upload cache") from None
    print("CURRENT_CACHE_PRIVACY_OK")


def frame(path):
    with open(path, "rb") as handle:
        data = handle.read(MAX_REPLY + 1)
    assert len(data) <= MAX_REPLY, "oversized fixture frame"
    return data


def main():
    parser = argparse.ArgumentParser()
    sub = parser.add_subparsers(dest="action", required=True)
    probe = sub.add_parser("version")
    probe.add_argument("--base", default=API)
    probe.add_argument("--host")
    probe.add_argument("--xfp")
    probe.add_argument("--xfh")
    probe.add_argument("--expect-status", type=int, default=200)
    probe.add_argument("--expect-error", choices=[e.value for e in cp.ErrorCode])
    for name in ("ready", "auth", "handoff", "body-bounds", "installed", "version-payload", "refused-legacy"):
        sub.add_parser(name)
    for name in ("check-version", "check-notfound"):
        item = sub.add_parser(name)
        item.add_argument("--file", required=True)
        item.add_argument("--request" if name == "check-version" else "--status-file", required=True)
    item = sub.add_parser("interrupt-upload")
    item.add_argument("--source", required=True)
    item.add_argument("--output", required=True)
    item = sub.add_parser("snapshot-status")
    item.add_argument("--output", required=True)
    item = sub.add_parser("check-cache")
    item.add_argument("--directory", required=True)
    item = sub.add_parser("check-resume")
    item.add_argument("--status", required=True)
    item.add_argument("--log", required=True)
    item.add_argument("--start-byte", type=int, required=True)
    args = parser.parse_args()
    if args.action == "version": version(args)
    elif args.action == "ready": ready()
    elif args.action == "auth": auth_probe()
    elif args.action == "handoff": handoff()
    elif args.action == "body-bounds": body_bounds()
    elif args.action == "installed": installed_shells()
    elif args.action == "refused-legacy": refused_legacy()
    elif args.action == "version-payload": sys.stdout.buffer.write(cp.encode_ueba(cp.ClientEnvelope(uuid4(), cp.API_VERSION, cp.Command_Version())))
    elif args.action == "check-version":
        request = cp.decode_ueba(cp.ClientEnvelope, frame(args.request))
        reply = checked_reply(200, frame(args.file), request.requestId, cp.Result_Version)
        assert reply.versions.current == cp.API_VERSION and reply.versions.supported == [cp.API_VERSION]
    elif args.action == "check-notfound":
        checked_reply(int(Path(args.status_file).read_text()), frame(args.file), ZERO, cp.Result_Error, 404, "NotFound")
    elif args.action == "check-cache": check_cache(args.directory)
    elif args.action == "interrupt-upload": interrupt_upload(args.source, args.output)
    elif args.action == "snapshot-status": snapshot_status(args.output)
    elif args.action == "check-resume": check_resume(args.status, args.log, args.start_byte)


if __name__ == "__main__":
    main()
