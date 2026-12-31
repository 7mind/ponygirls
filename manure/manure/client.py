"""Manure current-contract client with durable upload/fetch algorithms.

Stdlib only, Python >=3.12. Explicit constructor dependencies,
no module-level mutable state.
"""
from __future__ import annotations

import contextlib
import functools
import hashlib
import http.client
import json
import math
import os
import posixpath
import re
import selectors
import socket
import stat
import struct
import time
import urllib.parse
from collections.abc import Callable, Iterator
from dataclasses import dataclass
from pathlib import Path
from typing import Any, Concatenate, Protocol
from uuid import uuid4

from manure import current_protocol as cp
from manure.metadata import validate_metadata

TOKEN_RE = re.compile(r"^[A-Za-z0-9_-]{43}$")
ARTIFACT_ID_RE = re.compile(r"^[0-9a-f]{32}$")
SHA256_RE = re.compile(r"^[0-9a-f]{64}$")

MAX_TTL_S = 31536000
MIN_TTL_S = 60
MAX_FILE_BYTES = 536870912
MAX_ARTIFACT_BYTES = 2147483648
MAX_FILES = 10000
MAX_REDIRECTS = 3
FETCH_RANGE_BYTES = 1048576
MIN_CHUNK_BYTES = 262144
MAX_CHUNK_BYTES = 4194304
# Budget for full metadata pages and manifests. Bound every read, including
# replies without Content-Length, before decoding UEBA or writing file data.
MAX_TRANSPORT_BYTES = 32 * 1024 * 1024
# Keep-alive (StdlibTransport.keep_alive). A kept connection that was idle for longer is closed instead of
# reused: the Manure server closes idle connections after its request timeout (30 s by default), and a NAT or
# firewall may drop an idle flow without a FIN, which the check before reuse cannot see.
MAX_IDLE_SECONDS = 15.0
# Kept connections of one transport, one per origin; subdomain mode has a content origin per artifact.
MAX_KEPT_CONNECTIONS = 4
# Reference-file representation ceilings, not a new URL grammar/normalization.
# Token: canonical 43 ASCII bytes and one optional LF. URL: the existing 64 KiB
# HTTP request-line ceiling (CONTRACT §7.7 / stdlib HTTP server), deliberately
# looser than the current service's 16 KiB total request-header admission.
MAX_TOKEN_FILE_BYTES = 44
MAX_URL_FILE_BYTES = 65536

RESERVED_TOP = ("__manure", "api")

# Sentinel distinguishing omitted TTL from explicit null (clear) in PATCH.
PATCH_OMIT: Any = object()

NOT_CONFIGURED_REASON = "semantic retrieval is not configured"
# The server's fixed `search-unavailable` reasons (a closed set) and their client
# texts. Any other server/proxy message is untrusted and never shown.
SEARCH_UNAVAILABLE_REASONS = {
    "semantic retrieval is not configured; lexical-only capability": NOT_CONFIGURED_REASON,
    "query embedding failed": "query embedding failed",
}
FALLBACK_SEARCH_MODE = "lexical"
FALLBACK_NOTICE = "Hybrid search is not available on this server: {reason}; showing lexical results"


# ---------------------------------------------------------------- errors

class ManureError(Exception):
    def __init__(self, code: str, message: str, http_status: int | None = None,
                 retry_after: str | None = None):
        super().__init__(f"{code}: {message}")
        self.code = code
        self.message = message
        self.http_status = http_status
        self.retry_after = retry_after


def _checked_metadata(tags: list[str] | None, hostname: str | None, project_path: str | None) -> list[str]:
    values = [] if tags is None else tags
    try:
        validate_metadata(values, hostname, project_path)
    except ValueError as error:
        raise ManureError("bad-envelope", str(error)) from None
    return list(values)


class AmbiguousCredentials(ManureError):
    def __init__(self, message: str = "both direct and file credentials set"):
        super().__init__("ambiguous-credentials", message)


class MissingCredentials(ManureError):
    def __init__(self, message: str = "missing credentials"):
        super().__init__("missing-credentials", message)


class SourceChanged(ManureError):
    def __init__(self, message: str = "source changed"):
        super().__init__("source-changed", message)


class InvalidManifest(ManureError):
    def __init__(self, message: str = "invalid manifest"):
        super().__init__("invalid-manifest", message)


class InvalidPath(ManureError):
    def __init__(self, message: str = "invalid path"):
        super().__init__("invalid-path", message)


class InvalidTTL(ManureError):
    def __init__(self, message: str = "invalid ttl"):
        super().__init__("invalid-ttl", message)


class InvalidUrl(ManureError):
    def __init__(self, message: str = "invalid url"):
        super().__init__("invalid-url", message)


# ------------------------------------------------------- secret handling

def strip_secret_value(value: str | None) -> str | None:
    """Contract §9: strip one trailing LF then surrounding whitespace; empty=unset."""
    if value is None:
        return None
    if not isinstance(value, str):
        value = str(value)
    if value.endswith("\n"):
        value = value[:-1]
    value = value.strip()
    return value if value != "" else None


def _validate_name(value: str) -> None:
    if not isinstance(value, str) or not (1 <= len(value) <= 256):
        raise ManureError("bad-envelope", "bad name")


def _is_canonical_token(value: str) -> bool:
    """True iff value is the canonical 43-char unpadded base64url of 32 bytes.

    Authoritative contract meaning (governor disposition A1): exact ASCII 43
    chars over the URL alphabet that decode to 32 bytes and re-encode to the
    identical string (low padding bits zero). Stricter than regex-only
    acceptance; canonically generated tokens are fully compatible.
    """
    if not isinstance(value, str) or len(value) != 43:
        return False
    try:
        value.encode("ascii")
    except (UnicodeEncodeError, AttributeError):
        return False
    if not TOKEN_RE.match(value):
        return False
    try:
        import base64 as _b64
        raw = _b64.urlsafe_b64decode(value + "=")
    except Exception:
        return False
    if len(raw) != 32:
        return False
    return _b64.urlsafe_b64encode(raw).rstrip(b"=").decode("ascii") == value


def _validate_token_format(value: str) -> None:
    """Validate a direct bearer/password value against the canonical codec.

    Raises bad-envelope without echoing the value (secret-canary safe).
    Direct values are exact: no whitespace stripping (governor A1).
    """
    if not _is_canonical_token(value):
        raise ManureError("bad-envelope", "malformed credential")


def _read_regular_reference(path: str | os.PathLike, limit: int, *, kind: str) -> bytes:
    """Read a trusted configured reference, never a pipe/device or unbounded file.

    Resolve managed (e.g. agenix) symlinks deliberately, then no-follow the
    resolved leaf. Nonblocking open + descriptor type/identity checks close the
    stat/open FIFO race. Unbuffered reads consume at most limit+1 actual bytes,
    including if a regular file grows after fstat. No source values/paths leak.
    """
    def oversized() -> ManureError:
        return InvalidUrl("oversized url file") if kind == "url" else ManureError("unauthorized", "oversized credential file")

    try:
        resolved = Path(path).resolve(strict=True)
        before = os.stat(resolved, follow_symlinks=False)
        if not stat.S_ISREG(before.st_mode):
            raise OSError("nonregular reference")
        fd = os.open(resolved, os.O_RDONLY | os.O_NONBLOCK | os.O_NOFOLLOW | getattr(os, "O_CLOEXEC", 0))
        try:
            opened = os.fstat(fd)
            if not stat.S_ISREG(opened.st_mode) or (opened.st_dev, opened.st_ino) != (before.st_dev, before.st_ino):
                raise OSError("reference changed")
            if opened.st_size > limit:
                raise oversized()
            remaining = limit + 1
            parts = []
            while remaining:
                block = os.read(fd, remaining)
                if not block:
                    break
                parts.append(block)
                remaining -= len(block)
            raw = b"".join(parts)
            if len(raw) > limit:
                raise oversized()
            return raw
        finally:
            os.close(fd)
    except OSError:
        raise MissingCredentials("unreadable " + kind + " file") from None


def read_token_file(path: str | os.PathLike) -> str:
    """Haystack exact-byte rule: 43 chars + at most one final LF.

    Rejects: empty, NUL, CR, non-ASCII printable, multiline, noncanonical.
    IO failures are normalized to missing-credentials (sanitized).
    """
    raw = _read_regular_reference(path, MAX_TOKEN_FILE_BYTES, kind="credential")
    if len(raw) == 0:
        raise ManureError("unauthorized", "empty credential file")
    if b"\x00" in raw:
        raise ManureError("unauthorized", "NUL in credential file")
    if b"\r" in raw:
        raise ManureError("unauthorized", "CR in credential file")
    for b in raw:
        if b == 10:
            continue
        if b < 32 or b > 126:
            raise ManureError("unauthorized", "non-ASCII in credential file")
    try:
        text = raw.decode("ascii")
    except Exception:
        raise ManureError("unauthorized", "non-ASCII in credential file")
    if text.endswith("\n"):
        text = text[:-1]
    if "\n" in text:
        raise ManureError("unauthorized", "multiline credential file")
    if not _is_canonical_token(text):
        raise ManureError("unauthorized", "malformed credential file")
    return text


def read_url_file(path: str | os.PathLike) -> str | None:
    raw = _read_regular_reference(path, MAX_URL_FILE_BYTES, kind="url")
    try:
        text = raw.decode("utf-8")
    except Exception:
        raise InvalidUrl("url file is not utf-8")
    if "\x00" in text:
        raise InvalidUrl("NUL in url file")
    return strip_secret_value(text)


def _exact_credential(direct: str | None) -> str | None:
    """Exact direct credential: None/"" is unset; anything else must be the
    canonical 43-char value verbatim — no whitespace stripping (governor A1).
    """
    if direct is None or direct == "":
        return None
    if not isinstance(direct, str):
        raise ManureError("bad-envelope", "malformed credential")
    _validate_token_format(direct)
    return direct


def check_secret_pair_ambiguity(direct: str | None, file_path: str | None, *, kind: str = "token") -> None:
    """Pure source-presence preflight: no validation, file I/O or network.

    A configured nonempty reference is a source even if missing, unreadable,
    empty, or a FIFO. Ambiguity therefore wins over malformed direct values
    and file contents. Secret direct values are exact; URL emptiness retains
    its existing strip rule. Reference whitespace is used only for presence.
    """
    direct_present = (direct is not None and direct != "") if kind in ("token", "password") else strip_secret_value(direct) is not None
    reference_present = file_path is not None and str(file_path).strip() != ""
    if direct_present and reference_present:
        raise AmbiguousCredentials(f"both {kind} direct and file credentials set")


def resolve_secret_pair(direct: str | None, file_path: str | None, *, kind: str = "token") -> str | None:
    """Resolve one pair, rejecting source ambiguity before validation or I/O.

    Token/password codecs and URL whitespace rules are unchanged. Callers with
    multiple pairs preflight every pair before resolving any credential file.
    """
    check_secret_pair_ambiguity(direct, file_path, kind=kind)
    value = _exact_credential(direct) if kind in ("token", "password") else strip_secret_value(direct)
    if file_path is not None and str(file_path).strip() != "":
        return read_token_file(str(file_path)) if kind in ("token", "password") else read_url_file(str(file_path))
    return value


def is_loopback_host(host: str) -> bool:
    h = host.lower().rstrip(".")
    if h in ("127.0.0.1", "::1", "localhost"):
        return True
    if h.endswith(".localhost"):
        return True
    return False


def _parsed_port(parsed: urllib.parse.ParseResult) -> int | None:
    """Return validated port or None; raises InvalidUrl on bad port (no secret)."""
    try:
        port = parsed.port
    except ValueError:
        raise InvalidUrl("invalid port")
    if port is not None and not (1 <= port <= 65535):
        raise InvalidUrl("invalid port")
    return port


def _bracket_host(host: str) -> str:
    if ":" in host and not host.startswith("["):
        return f"[{host}]"
    return host


def insecure_http_from_env(value: str | None) -> bool:
    if value in (None, "", "0"):
        return False
    if value == "1":
        return True
    raise ManureError("bad-envelope", "MANURE_ALLOW_INSECURE_HTTP must be 0 or 1")


def validate_url_before_network(url: str, allow_insecure_http: bool = False) -> urllib.parse.ParseResult:
    if type(allow_insecure_http) is not bool:
        raise ManureError("bad-envelope", "allow_insecure_http: boolean required")
    if not isinstance(url, str) or not url:
        raise InvalidUrl("malformed url")
    try:
        parsed = urllib.parse.urlparse(url)
    except Exception:
        raise InvalidUrl("malformed url")
    if parsed.scheme not in ("http", "https"):
        raise InvalidUrl("unsupported scheme")
    host = parsed.hostname
    if not host:
        raise InvalidUrl("missing host")
    _parsed_port(parsed)
    if parsed.scheme == "http" and not is_loopback_host(host) and not allow_insecure_http:
        raise InvalidUrl("http only allowed for loopback hosts")
    return parsed


def origin_of(url: str) -> str:
    p = urllib.parse.urlparse(url)
    host = p.hostname or ""
    try:
        port = p.port
    except ValueError:
        raise InvalidUrl("invalid port")
    port_s = f":{port}" if port else ""
    return f"{p.scheme}://{_bracket_host(host)}{port_s}"


def _origin_from_parsed(parsed: urllib.parse.ParseResult) -> str:
    host = parsed.hostname or ""
    port = _parsed_port(parsed)
    port_s = f":{port}" if port else ""
    return f"{parsed.scheme}://{_bracket_host(host)}{port_s}"


def _content_scope(parsed: urllib.parse.ParseResult) -> tuple[str, str]:
    host = (parsed.hostname or "").lower()
    first_label = host.split(".")[0]
    if ARTIFACT_ID_RE.fullmatch(first_label):
        return host, first_label
    origin = _origin_from_parsed(parsed)
    if parsed.path.startswith("/view/"):
        match = re.match(r"^/view/([0-9a-f]{32})(?:/|$)", parsed.path)
        if match is None:
            raise InvalidUrl("invalid path-mode artifact URL")
        aid = match.group(1)
        return origin + "/view/" + aid, aid
    return host, first_label


def _validate_chunk_bytes(n: Any) -> int:
    if isinstance(n, bool) or not isinstance(n, int):
        raise ManureError("bad-envelope", "bad chunk_bytes")
    if not (MIN_CHUNK_BYTES <= n <= MAX_CHUNK_BYTES):
        raise ManureError("bad-envelope", "bad chunk_bytes")
    return n


def parse_expires_in(value: str | int | None) -> int | None:
    if value is None:
        return None
    if isinstance(value, bool):
        raise InvalidTTL("invalid ttl")
    if isinstance(value, int):
        n = value
    elif isinstance(value, str):
        s = value.strip()
        if s == "":
            raise InvalidTTL("invalid ttl")
        if re.fullmatch(r"\d+", s):
            n = int(s)
        else:
            m = re.fullmatch(r"(\d+)([smhd])", s)
            if not m:
                raise InvalidTTL(f"invalid ttl: {value}")
            num = int(m.group(1))
            mult = {"s": 1, "m": 60, "h": 3600, "d": 86400}[m.group(2)]
            n = num * mult
    else:
        raise InvalidTTL("invalid ttl")
    if not (MIN_TTL_S <= n <= MAX_TTL_S):
        raise InvalidTTL(f"ttl out of range 60..{MAX_TTL_S}: {n}")
    return n


# ------------------------------------------------------- manifest rules

def validate_manifest_path(p: str) -> None:
    if not isinstance(p, str) or p == "":
        raise InvalidPath("empty path")
    if len(p) > 1024:
        raise InvalidPath("path too long")
    if "\x00" in p:
        raise InvalidPath("NUL in path")
    if "\\" in p:
        raise InvalidPath("backslash in path")
    if p.startswith("/"):
        raise InvalidPath("absolute path")
    if p in (".", ".."):
        raise InvalidPath("dot path")
    if len(p) >= 2 and p[1] == ":":
        raise InvalidPath("drive path")
    if posixpath.normpath(p) != p:
        raise InvalidPath(f"non-normalized path: {p}")
    segs = p.split("/")
    if "" in segs:
        raise InvalidPath(f"empty segment in path: {p}")
    if "." in segs or ".." in segs:
        raise InvalidPath(f"dot segment in path: {p}")
    if len(segs) > 64:
        raise InvalidPath("path too deep")
    if segs[0] in RESERVED_TOP:
        raise InvalidPath(f"reserved prefix: {p}")


def validate_manifest(entries: list[dict[str, Any]], kind: str) -> None:
    if kind not in ("file", "dir"):
        raise InvalidManifest(f"bad kind: {kind}")
    seen: set[str] = set()
    for e in entries:
        if not isinstance(e, dict) or "path" not in e or "kind" not in e:
            raise InvalidManifest("bad entry shape")
        p = e["path"]
        k = e["kind"]
        try:
            validate_manifest_path(p)
        except InvalidPath as ex:
            raise InvalidManifest(str(ex))
        if k not in ("file", "dir"):
            raise InvalidManifest(f"bad entry kind: {k}")
        if p in seen:
            raise InvalidManifest(f"duplicate path: {p}")
        seen.add(p)
        if k == "file":
            if "size" not in e or "sha256" not in e:
                raise InvalidManifest(f"file entry missing size/sha: {p}")
            sz = e["size"]
            if isinstance(sz, bool) or not isinstance(sz, int) or sz < 0:
                raise InvalidManifest(f"bad size for {p}")
            if sz > MAX_FILE_BYTES:
                raise InvalidManifest(f"file too large: {p}")
            sha = e["sha256"]
            if not isinstance(sha, str) or not SHA256_RE.match(sha):
                raise InvalidManifest(f"bad sha for {p}")
            if set(e.keys()) - {"path", "kind", "size", "sha256"}:
                raise InvalidManifest(f"extra keys in file entry: {p}")
        else:
            if "size" in e or "sha256" in e:
                raise InvalidManifest(f"dir entry must carry only path+kind: {p}")
            if set(e.keys()) - {"path", "kind"}:
                raise InvalidManifest(f"extra keys in dir entry: {p}")
    files = [e for e in entries if e["kind"] == "file"]
    dirs = [e for e in entries if e["kind"] == "dir"]
    if kind == "file":
        if len(files) != 1 or len(dirs) != 0:
            raise InvalidManifest("file artifact must hold exactly 1 file, 0 dirs")
    if len(entries) > MAX_FILES:
        raise InvalidManifest("too many entries")
    for f in files:
        prefix = f["path"] + "/"
        for o in entries:
            if o is f:
                continue
            if o["path"].startswith(prefix):
                raise InvalidManifest(f"file/descendant conflict: {f['path']} vs {o['path']}")
    total = sum(int(f["size"]) for f in files)
    if total > MAX_ARTIFACT_BYTES:
        raise InvalidManifest("artifact too large")


def validate_fetch_manifest(files: list[dict[str, Any]]) -> None:
    """Hostile-manifest guard for fetch: same path/topology rules, no kind constraint."""
    seen: set[str] = set()
    for e in files:
        if not isinstance(e, dict) or "path" not in e or "kind" not in e:
            raise InvalidManifest("bad entry shape")
        p = e["path"]
        k = e["kind"]
        try:
            validate_manifest_path(p)
        except InvalidPath as ex:
            raise InvalidManifest(str(ex))
        if k not in ("file", "dir"):
            raise InvalidManifest("bad kind")
        if p in seen:
            raise InvalidManifest(f"duplicate: {p}")
        seen.add(p)
        if k == "file":
            if "size" not in e or "sha256" not in e:
                raise InvalidManifest("file missing size/sha")
            sz = e["size"]
            if isinstance(sz, bool) or not isinstance(sz, int) or sz < 0:
                raise InvalidManifest("bad size")
            if sz > MAX_FILE_BYTES:
                raise InvalidManifest("file too large")
            if not isinstance(e["sha256"], str) or not SHA256_RE.match(e["sha256"]):
                raise InvalidManifest("bad sha")
        if len(seen) > MAX_FILES:
            raise InvalidManifest("too many entries")
    file_paths = [e["path"] for e in files if e["kind"] == "file"]
    for fp in file_paths:
        prefix = fp + "/"
        for o in files:
            if o["path"] != fp and o["path"].startswith(prefix):
                raise InvalidManifest(f"file/descendant conflict: {fp}")
    total = sum(int(e["size"]) for e in files if e.get("kind") == "file")
    if total > MAX_ARTIFACT_BYTES:
        raise InvalidManifest("artifact too large")


def _hash_file(path: Path) -> tuple[int, str]:
    # B4: no-follow, verified-regular hashing (leaf + fstat, no symlink follow).
    return _hash_file_nofollow(path)


def build_manifest(local_path: str | os.PathLike) -> tuple[str, list[dict[str, Any]]]:
    p = Path(local_path)
    # B4: every classification below goes through retained traversal
    # descriptors: the parent dir is pinned with O_NOFOLLOW from `/`, the leaf
    # is typed with dir-fd lstat, and file bytes are hashed through a leaf fd
    # opened relative to the pinned parent. Raced symlink ancestors cannot
    # redirect classification or reads.
    try:
        _pdir = _traverse_open(str(p.parent), directory=True)
    except InvalidPath:
        raise InvalidPath(f"symlink not allowed: {local_path}")
    try:
        try:
            _lst = os.stat(p.name, dir_fd=_pdir, follow_symlinks=False)
        except OSError:
            raise InvalidPath(f"not found: {local_path}")
        if stat.S_ISLNK(_lst.st_mode):
            raise InvalidPath(f"symlink not allowed: {local_path}")
        _is_dir = stat.S_ISDIR(_lst.st_mode)
        _is_reg = stat.S_ISREG(_lst.st_mode)
    finally:
        try:
            os.close(_pdir)
        except OSError:
            pass
    if _is_reg:
        # Re-pin and hash through the retained parent fd (B4).
        try:
            _pdir2 = _traverse_open(str(p.parent), directory=True)
        except InvalidPath:
            raise InvalidPath(f"symlink not allowed: {local_path}")
        try:
            try:
                _sfd = os.open(p.name, os.O_RDONLY | os.O_NOFOLLOW, dir_fd=_pdir2)
            except OSError:
                raise InvalidPath(f"symlink not allowed: {local_path}")
            try:
                _sst = os.fstat(_sfd)
                if not stat.S_ISREG(_sst.st_mode):
                    raise InvalidPath(f"not a regular file: {local_path}")
                _h = hashlib.sha256()
                _size = 0
                while True:
                    _blk = os.read(_sfd, 1048576)
                    if not _blk:
                        break
                    _h.update(_blk)
                    _size += len(_blk)
                size, sha = _size, _h.hexdigest()
            finally:
                try:
                    os.close(_sfd)
                except OSError:
                    pass
        finally:
            try:
                os.close(_pdir2)
            except OSError:
                pass
        name = p.name
        validate_manifest_path(name)
        entries = [{"path": name, "kind": "file", "size": size, "sha256": sha}]
        validate_manifest(entries, "file")
        return ("file", entries)
    if not _is_dir:
        raise InvalidPath(f"not a file or directory: {local_path}")
    if p.is_dir():
        files: list[dict[str, Any]] = []
        empty_dirs: list[dict[str, Any]] = []
        # B4: descriptor-rooted walk; symlinked entries rejected, never followed.
        # First pass: topology + empty dirs (lstat via dir_fd inside walker).
        seen_dirs: set[str] = set()
        all_filenames: list[str] = []
        for rel_dir, dirnames, filenames in _walk_nofollow(p):
            # Reject any symlink leaf: walker reports symlinks as filenames;
            # verify each with lstat no-follow (dir_fd chain would be ideal,
            # but names were listed no-follow so islink check is exact here).
            for nm in list(dirnames) + list(filenames):
                full = (p / rel_dir / nm) if rel_dir else (p / nm)
                # lstat without following (B4 leaf protection).
                try:
                    lst = os.lstat(str(full))
                except FileNotFoundError:
                    raise InvalidPath(f"vanished: {full}")
                if stat.S_ISLNK(lst.st_mode):
                    raise InvalidPath(f"symlink not allowed: {full}")
            seen_dirs.add(rel_dir)
            all_filenames.extend([f"{rel_dir}/{fn}" if rel_dir else fn for fn in filenames])
            if not dirnames and not filenames:
                if rel_dir != "":
                    validate_manifest_path(rel_dir)
                    empty_dirs.append({"path": rel_dir, "kind": "dir"})
        # Second pass: hash files via descriptor-rooted no-follow opens.
        for dir_rel, _dns, fns in _walk_nofollow(p):
            for fn in fns:
                rel = f"{dir_rel}/{fn}" if dir_rel else fn
                # Skip entries already recorded as empty dirs (disjoint sets).
                validate_manifest_path(rel)
                fd = _open_source_nofollow(p, rel)
                try:
                    h = hashlib.sha256()
                    size = 0
                    while True:
                        chunk = os.read(fd, 1048576)
                        if not chunk:
                            break
                        h.update(chunk)
                        size += len(chunk)
                finally:
                    try:
                        os.close(fd)
                    except OSError:
                        pass
                files.append({"path": rel, "kind": "file", "size": size, "sha256": h.hexdigest()})
        entries = sorted(files + empty_dirs, key=lambda e: e["path"])
        validate_manifest(entries, "dir")
        return ("dir", entries)
    raise InvalidPath(f"not a file or directory: {local_path}")


def _manifest_sha256(entries: list[dict[str, Any]]) -> str:
    canonical = json.dumps(entries, sort_keys=True, separators=(",", ":"), ensure_ascii=False)
    return hashlib.sha256(canonical.encode("utf-8")).hexdigest()


def manifest_sha256_for_path(local_path: str | os.PathLike) -> str:
    _, entries = build_manifest(local_path)
    return _manifest_sha256(entries)


def _validate_ancestors_no_symlink(path: Path) -> None:
    """Reject symlink ancestors before any creation (B4, incl. empty fetches).

    Walks every existing component; missing tails are checked after mkdir by
    re-lstat. Raises InvalidPath without touching the filesystem.
    """
    cur: Path = path if path.exists() or path.is_symlink() else path.parent
    # Walk the path itself (if it exists/symlink) plus all parents to root.
    chain: list[Path] = []
    node: Path = path
    while True:
        chain.append(node)
        parent = node.parent
        if parent == node:
            break
        node = parent
    for comp in chain:
        try:
            if comp.is_symlink():
                raise InvalidPath(f"symlink in path: {comp}")
        except OSError:
            raise InvalidPath(f"unreadable path: {comp}")


def _open_regular_nofollow(path: Path) -> int:
    """Open a regular file with O_NOFOLLOW and verify via fstat (B4)."""
    try:
        fd = os.open(str(path), os.O_RDONLY | os.O_NOFOLLOW)
    except FileNotFoundError:
        raise
    except OSError:
        raise InvalidPath(f"symlink or unreadable file: {path}")
    try:
        st = os.fstat(fd)
    except OSError:
        try:
            os.close(fd)
        except OSError:
            pass
        raise InvalidPath(f"unreadable file: {path}")
    if not stat.S_ISREG(st.st_mode):
        try:
            os.close(fd)
        except OSError:
            pass
        raise InvalidPath(f"not a regular file: {path}")
    return fd


def _hash_file_nofollow(path: Path) -> tuple[int, str]:
    h = hashlib.sha256()
    size = 0
    fd = _open_regular_nofollow(path)
    try:
        while True:
            chunk = os.read(fd, 1048576)
            if not chunk:
                break
            h.update(chunk)
            size += len(chunk)
    finally:
        try:
            os.close(fd)
        except OSError:
            pass
    return (size, h.hexdigest())


def _verify_parent_pinned(parent_fd: int, parent_path: Path) -> None:
    """Fail closed when parent_fd no longer matches parent_path (B4)."""
    try:
        fresh_fd = _traverse_open(str(parent_path), directory=True)
    except InvalidPath:
        raise InvalidPath(f"staging changed: {parent_path}")
    try:
        try:
            orig_st = os.fstat(parent_fd)
            fresh_st = os.fstat(fresh_fd)
        except OSError:
            raise InvalidPath(f"staging changed: {parent_path}")
        if (orig_st.st_dev, orig_st.st_ino) != (fresh_st.st_dev, fresh_st.st_ino):
            raise InvalidPath(f"staging changed: {parent_path}")
    finally:
        try:
            os.close(fresh_fd)
        except OSError:
            pass


def _existing_final_matches(final: Path, size: int, sha: str) -> bool:
    """Descriptor-rooted existing-destination check (B4).

    Classifies the leaf and hashes bytes through a parent fd acquired by
    no-follow traversal and retained for the whole check: ancestors are
    never followed after pinning, so a swapped ancestor cannot redirect
    classification or reads (ZERO outside reads). Any symlink leaf,
    directory, non-regular, or identity mismatch fails closed with
    InvalidPath; a missing leaf returns False. A matching regular file
    returns True only after re-verifying the retained parent still matches
    its path (swap AFTER acquisition also fails closed)."""
    try:
        parent_fd = _traverse_open(str(final.parent), directory=True)
    except InvalidPath:
        # Missing parent ⇒ no existing file (proceed to download). A
        # symlink ancestor that resolves must still fail closed: distinguish
        # by a following existence probe (metadata only, never content).
        try:
            os.stat(str(final.parent))
        except FileNotFoundError:
            return False
        except OSError:
            raise InvalidPath(f"symlink in dest path: {final.parent}")
        raise InvalidPath(f"symlink in dest path: {final.parent}")
    try:
        leaf = final.name
        if "/" in leaf or leaf in ("", ".", ".."):
            raise InvalidPath(f"bad path: {final}")
        try:
            lst = os.stat(leaf, dir_fd=parent_fd, follow_symlinks=False)
        except FileNotFoundError:
            return False
        except OSError:
            raise InvalidPath(f"unreadable path: {final}")
        if stat.S_ISLNK(lst.st_mode):
            raise InvalidPath(f"refusing to overwrite symlink: {final}")
        if stat.S_ISDIR(lst.st_mode):
            raise InvalidPath(f"path is a directory: {final}")
        if not stat.S_ISREG(lst.st_mode):
            raise InvalidPath(f"not a regular file: {final}")
        if lst.st_size != size:
            _verify_parent_pinned(parent_fd, final.parent)
            return False
        try:
            fd = os.open(leaf, os.O_RDONLY | os.O_NOFOLLOW, dir_fd=parent_fd)
        except OSError:
            raise InvalidPath(f"symlink or unreadable file: {final}")
        try:
            try:
                fst = os.fstat(fd)
            except OSError:
                raise InvalidPath(f"unreadable file: {final}")
            if not stat.S_ISREG(fst.st_mode):
                raise InvalidPath(f"not a regular file: {final}")
            if (fst.st_dev, fst.st_ino) != (lst.st_dev, lst.st_ino):
                raise InvalidPath(f"destination changed: {final}")
            h = hashlib.sha256()
            sz = 0
            while True:
                try:
                    blk = os.read(fd, 1048576)
                except OSError:
                    raise InvalidPath(f"unreadable file: {final}")
                if not blk:
                    break
                h.update(blk)
                sz += len(blk)
            if sz != size or h.hexdigest() != sha:
                _verify_parent_pinned(parent_fd, final.parent)
                return False
            _verify_parent_pinned(parent_fd, final.parent)
            return True
        finally:
            try:
                os.close(fd)
            except OSError:
                pass
    finally:
        try:
            os.close(parent_fd)
        except OSError:
            pass


def _open_at(parent_fd: int, comp: str, *, directory: bool = False) -> int:
    flags = os.O_RDONLY | os.O_NOFOLLOW
    if directory:
        flags |= os.O_DIRECTORY
    try:
        return os.open(comp, flags, dir_fd=parent_fd)
    except OSError:
        raise InvalidPath(f"symlink in path: {comp}")


def _open_source_at(root_fd: int, rel: str) -> int:
    """Open root_fd/rel without following any component (B4, fully fd-rooted)."""
    parent_fd = root_fd
    owned: list[int] = []
    try:
        parts = rel.split("/") if rel else []
        for comp in parts[:-1]:
            nxt = _open_at(parent_fd, comp, directory=True)
            if parent_fd is not root_fd:
                owned.append(parent_fd)
            parent_fd = nxt
        leaf = parts[-1] if parts else ""
        try:
            fd = os.open(leaf if leaf else ".", os.O_RDONLY | os.O_NOFOLLOW, dir_fd=parent_fd)
        except OSError:
            raise SourceChanged(f"source became symlink: {rel}")
        try:
            st = os.fstat(fd)
        except OSError:
            try:
                os.close(fd)
            except OSError:
                pass
            raise SourceChanged(f"source unreadable: {rel}")
        if not stat.S_ISREG(st.st_mode):
            try:
                os.close(fd)
            except OSError:
                pass
            raise SourceChanged(f"source not regular: {rel}")
        return fd
    finally:
        for owned_fd in owned:
            try:
                os.close(owned_fd)
            except OSError:
                pass
        if parent_fd is not root_fd:
            try:
                os.close(parent_fd)
            except OSError:
                pass


def _stat_at(parent_fd: int, comp: str) -> os.stat_result:
    try:
        return os.stat(comp, dir_fd=parent_fd, follow_symlinks=False)
    except OSError:
        raise InvalidPath(f"unreadable path: {comp}")


def _hash_fd(fd: int) -> tuple[int, str]:
    try:
        os.lseek(fd, 0, os.SEEK_SET)
    except OSError:
        raise InvalidPath("unreadable file")
    h = hashlib.sha256()
    size = 0
    while True:
        try:
            chunk = os.read(fd, 1048576)
        except OSError:
            raise InvalidPath("unreadable file")
        if not chunk:
            break
        h.update(chunk)
        size += len(chunk)
    return (size, h.hexdigest())


def _traverse_open(path: str | os.PathLike, *, directory: bool) -> int:
    """Open an absolute path through no-follow descriptor traversal (B4).

    Walks every component from `/` with `O_NOFOLLOW` (directories also get
    `O_DIRECTORY`); each step is relative to the previously verified parent
    fd, which is retained until the child is opened. Symlinks, mount-swap
    races on followed ancestors, and non-directory prefixes all fail closed
    with InvalidPath. Returns a retained fd the caller must close.
    """
    ap = os.path.abspath(str(path))
    parts = Path(ap).parts
    try:
        cur = os.open(parts[0], os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW)
    except OSError:
        raise InvalidPath("unreadable path")
    try:
        for i, comp in enumerate(parts[1:]):
            last = i == len(parts) - 2
            flags = os.O_RDONLY | os.O_NOFOLLOW
            if not last or directory:
                flags |= os.O_DIRECTORY
            try:
                nxt = os.open(comp, flags, dir_fd=cur)
            except OSError:
                raise InvalidPath(f"symlink or unreadable component: {comp}")
            try:
                os.close(cur)
            except OSError:
                pass
            cur = nxt
        return cur
    except Exception:
        try:
            os.close(cur)
        except OSError:
            pass
        raise


def _open_dir_nofollow(path: Path) -> int:
    try:
        return _traverse_open(str(path), directory=True)
    except InvalidPath:
        raise InvalidPath(f"symlink or unreadable directory: {path}")


def _mkdir_p_nofollow(target: Path) -> None:
    """Descriptor-rooted mkdir -p that never follows symlinked ancestors (B4).

    Validates every existing component with lstat (no follow); creates missing
    components via mkdirat on verified parent fds.
    """
    import errno as _errno
    abs_target = Path(os.path.abspath(str(target)))
    parts = abs_target.parts
    # Walk from root, tracking the deepest verified dir fd.
    cur = Path(parts[0])
    try:
        st0 = os.lstat(str(cur))
    except OSError:
        raise InvalidPath(f"unreadable path: {cur}")
    # Root must be a dir, never a symlink (lstat).
    if not stat.S_ISDIR(st0.st_mode):
        raise InvalidPath(f"not a directory: {cur}")
    # Open root fd.
    try:
        root_fd = os.open(str(cur), os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW)
    except OSError:
        raise InvalidPath(f"symlink in path: {cur}")
    try:
        parent_fd = root_fd
        built_path = Path(parts[0])
        for comp in parts[1:]:
            built_path = built_path / comp
            try:
                st = os.stat(comp, dir_fd=parent_fd, follow_symlinks=False)
                if stat.S_ISLNK(st.st_mode):
                    raise InvalidPath(f"symlink in path: {built_path}")
                if not stat.S_ISDIR(st.st_mode):
                    # Existing non-dir where a dir is needed.
                    raise InvalidPath(f"file blocks directory: {built_path}")
                nxt = os.open(comp, os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW, dir_fd=parent_fd)
            except FileNotFoundError:
                try:
                    os.mkdir(comp, 0o755, dir_fd=parent_fd)
                except OSError:
                    raise InvalidPath(f"cannot create directory: {built_path}")
                try:
                    nxt = os.open(comp, os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW, dir_fd=parent_fd)
                except OSError:
                    raise InvalidPath(f"symlink in path: {built_path}")
            except OSError as e:
                if isinstance(e, InvalidPath):
                    raise
                raise InvalidPath(f"unreadable path: {built_path}")
            if parent_fd != root_fd:
                try:
                    os.close(parent_fd)
                except OSError:
                    pass
            parent_fd = nxt
        if parent_fd != root_fd:
            try:
                os.close(parent_fd)
            except OSError:
                pass
    finally:
        try:
            os.close(root_fd)
        except OSError:
            pass


def _walk_nofollow(root: Path):
    """Yield (rel_dir, dirnames, filenames) without following symlinks (B4).

    All directory opens use dir_fd + O_NOFOLLOW; symlinked dirs/files are
    reported so callers can reject (never descended/followed).
    """
    # Root itself is acquired through no-follow traversal (B4): only the
    # filesystem root is trusted; every component below it is verified.
    try:
        root_fd = _traverse_open(str(root), directory=True)
    except InvalidPath:
        raise InvalidPath(f"symlink or unreadable source root: {root}")
    stack: list[tuple[str, int]] = [("", root_fd)]
    try:
        while stack:
            rel, dfd = stack.pop()
            try:
                names = os.listdir(dfd)
            except OSError:
                raise InvalidPath(f"unreadable directory: {rel or '.'}")
            dirnames: list[str] = []
            filenames: list[str] = []
            for nm in names:
                try:
                    st = os.stat(nm, dir_fd=dfd, follow_symlinks=False)
                except OSError:
                    raise InvalidPath(f"vanished: {nm}")
                if stat.S_ISDIR(st.st_mode):
                    # Symlinks never have S_ISDIR with follow_symlinks=False
                    # (they are S_ISLNK), so this is a real dir.
                    dirnames.append(nm)
                elif stat.S_ISLNK(st.st_mode):
                    # Report symlink leaves under filenames so callers reject;
                    # symlink dirs are NOT descended.
                    # Distinguish by attempting dir open? Keep in dirnames as
                    # symlink marker? Simplest: put in dirnames with flag?
                    # We'll put symlink dirs in dirnames and let caller lstat.
                    # To keep os.walk-like shape, check: if symlink points to
                    # dir, os.walk would list in dirnames. Emulate: list symlinks
                    # that were dirs? We cannot know without following (forbidden).
                    # Report all symlinks as filenames for rejection.
                    filenames.append(nm)
                else:
                    filenames.append(nm)
            # Caller needs to know which dirnames are symlinks: re-lstat each.
            # Actually with follow_symlinks=False, S_ISDIR excludes symlinks,
            # so dirnames here are real dirs only. Symlink-to-dir appears in
            # filenames and will be rejected as symlink. Good.
            yield (rel, sorted(dirnames), sorted(filenames))
            # Push children (LIFO for DFS); open child fds now.
            for dn in reversed(sorted(dirnames)):
                try:
                    cfd = os.open(dn, os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW, dir_fd=dfd)
                except OSError:
                    raise InvalidPath(f"symlink in source path: {dn}")
                child_rel = f"{rel}/{dn}" if rel else dn
                stack.append((child_rel, cfd))
            # Do not close dfd here if it is still needed by caller for opens?
            # Caller copies needed names synchronously; we close non-root fds
            # after children are pushed? Children hold their own fds, so close.
            if rel != "":
                try:
                    os.close(dfd)
                except OSError:
                    pass
    finally:
        # Close any remaining fds (root always).
        for _, fd in stack:
            try:
                os.close(fd)
            except OSError:
                pass
        try:
            os.close(root_fd)
        except OSError:
            pass


def _open_source_nofollow(root: Path, rel: str) -> int:
    """Open root/rel with the root acquired by no-follow traversal (B4)."""
    try:
        root_fd = _traverse_open(str(root), directory=True)
    except InvalidPath:
        raise InvalidPath(f"symlink or unreadable source root: {root}")
    try:
        return _open_source_at(root_fd, rel)
    finally:
        try:
            os.close(root_fd)
        except OSError:
            pass


# ------------------------------------------------------------- transport

class HttpTransport(Protocol):
    def request(self, method: str, url: str, headers: dict[str, str],
                body: bytes | None) -> tuple[int, dict[str, str], bytes]:
        ...


class ReusedConnectionClosed(ManureError):
    """A kept connection ended before any byte of the response was read.

    The peer may have closed it before the request arrived or while handling it,
    so the request may or may not have taken effect. The transport has closed the
    connection; only a caller that knows the request is harmless to repeat sends
    it again.

    Over TLS this is a peer that ends the connection, with or without its closure
    alert, or resets it. A TLS failure of another kind (a record that does not
    decrypt, a certificate that does not verify) is an ordinary failure.
    """

    def __init__(self):
        super().__init__("unavailable", "network error")


class _Response(http.client.HTTPResponse):
    """Response that records whether any of its bytes arrived, which http.client does not tell."""

    nothing_arrived = False

    def begin(self) -> None:
        if self.headers is None:
            self.nothing_arrived = True
            # peek() reads the socket at most once and consumes nothing; an empty result is the end of the stream.
            if not self.fp.peek(1):
                raise http.client.RemoteDisconnected("Remote end closed connection without response")
            self.nothing_arrived = False
        super().begin()


class _Connection:
    """One HTTP/1.1 connection of the transport."""

    def __init__(self, connection: http.client.HTTPConnection):
        self.http = connection
        self.http.response_class = self._response
        self.idle_since = 0.0
        self._sent = False
        self._answer: _Response | None = None

    def _response(self, *args, **kwargs) -> _Response:
        self._answer = _Response(*args, **kwargs)
        return self._answer

    def exchange(self, method: str, path: str, body: bytes | None,
                 headers: dict[str, str]) -> http.client.HTTPResponse:
        """Send one request and read the head of its response."""
        self._sent = False
        self._answer = None
        self.http.request(method, path, body=body, headers=headers)
        self._sent = True
        return self.http.getresponse()

    @property
    def unanswered(self) -> bool:
        """After a ConnectionError from `exchange`: no byte of a response was read."""
        if not self._sent:
            return True
        return self._answer is not None and self._answer.nothing_arrived

    def close(self) -> None:
        try:
            self.http.close()
        except Exception:
            pass


def _has_input(sock: socket.socket) -> bool:
    """A socket that should be silent is readable: the peer closed it or sent bytes nobody asked for."""
    with selectors.DefaultSelector() as selector:
        selector.register(sock, selectors.EVENT_READ)
        return bool(selector.select(0))


def _reusable(response: http.client.HTTPResponse) -> bool:
    """HTTP/1.1 without `Connection: close`, and the body was read to its end."""
    return (response.version == 11 and not response.will_close and response.isclosed()
            and (response.chunked or response.length == 0))


class StdlibTransport:
    """Standard-library HTTP/1.1 transport (no redirect/auth logic; client handles it).

    A request opens a connection and closes it after the response. Inside
    `keep_alive()` the connection is kept instead, and the next request to the
    same origin (scheme, host, port) reuses it; a connection never serves
    another origin. Leaving the outermost `keep_alive()` closes every kept
    connection.

    Nothing is kept outside `keep_alive()` because of the server: its graceful
    shutdown waits for idle keep-alive connections instead of closing them, an
    idle connection occupies one of its connection slots, and it closes an idle
    connection only after its request timeout (30 s by default).

    One thread at a time: the CLI, the MCP server and the client's operations
    are sequential, and the kept connections are not locked.
    """

    def __init__(self, timeout: float = 30.0, allow_insecure_http: bool = False, *,
                 clock: Callable[[], float] = time.monotonic):
        if type(allow_insecure_http) is not bool:
            raise ManureError("bad-envelope", "allow_insecure_http: boolean required")
        self.allow_insecure_http = allow_insecure_http
        self.timeout = timeout
        self._clock = clock
        self._scopes = 0
        # Least recently used first.
        self._kept: dict[tuple[str, str, int], _Connection] = {}

    @contextlib.contextmanager
    def keep_alive(self) -> Iterator[None]:
        """Keep connections between the requests sent inside; nested uses share them."""
        self._scopes += 1
        try:
            yield
        finally:
            self._scopes -= 1
            if self._scopes == 0:
                self.close()

    def close(self) -> None:
        """Close every kept connection."""
        while self._kept:
            self._kept.popitem()[1].close()

    def _take(self, origin: tuple[str, str, int]) -> _Connection | None:
        """The kept connection to this origin if it can carry another request; otherwise it is closed."""
        conn = self._kept.pop(origin, None)
        if conn is None:
            return None
        if self._clock() - conn.idle_since <= MAX_IDLE_SECONDS and not _has_input(conn.http.sock):
            return conn
        conn.close()
        return None

    def _keep(self, origin: tuple[str, str, int], conn: _Connection) -> None:
        conn.idle_since = self._clock()
        self._kept[origin] = conn
        while len(self._kept) > MAX_KEPT_CONNECTIONS:
            self._kept.pop(next(iter(self._kept))).close()

    def request(self, method: str, url: str, headers: dict[str, str],
                body: bytes | None) -> tuple[int, dict[str, str], bytes]:
        # Validate URL shape/loopback/port before any socket use (sanitized).
        validate_url_before_network(url, self.allow_insecure_http)
        parsed = urllib.parse.urlparse(url)
        host = parsed.hostname or ""
        try:
            port = parsed.port or (443 if parsed.scheme == "https" else 80)
        except ValueError:
            raise InvalidUrl("invalid port")
        path = parsed.path or "/"
        if parsed.query:
            path += "?" + parsed.query
        origin = (parsed.scheme, host, port)
        conn = self._take(origin)
        reused = conn is not None
        if conn is None:
            conn_cls = http.client.HTTPSConnection if parsed.scheme == "https" else http.client.HTTPConnection
            try:
                conn = _Connection(conn_cls(host, port, timeout=self.timeout))
            except Exception:
                raise ManureError("unavailable", "connection failed")
        keep = False
        try:
            send_headers = dict(headers or {})
            data = body if body is not None else None
            try:
                resp = conn.exchange(method.upper(), path, data, send_headers)
            except ConnectionError:
                # Over TLS as well. A peer's closure alert, the end of its TCP stream and a reset arrive here as
                # end of stream (RemoteDisconnected), ConnectionResetError or BrokenPipeError: observed with
                # CPython 3.12 to 3.14 on OpenSSL 3.5, TLS 1.2 and 1.3. ssl.SSLEOFError did not occur: it takes a
                # write after the TLS layer has read the end of the stream, and such a connection is not reused.
                # Any other ssl.SSLError is a failed session, not a closed connection.
                if reused and conn.unanswered:
                    raise ReusedConnectionClosed()
                raise ManureError("unavailable", "network error")
            except Exception:
                raise ManureError("unavailable", "network error")
            status = resp.status
            hdrs: dict[str, str] = {}
            raw = resp.getheaders()
            set_cookies: list[str] = []
            for k, v in raw:
                if k.lower() == "content-type":
                    # getheader joins duplicate fields; a combined value is not a single media type.
                    hdrs["Content-Type"] = resp.getheader("Content-Type")
                    continue
                if k.lower() == "set-cookie":
                    set_cookies.append(v)
                if k not in hdrs:
                    hdrs[k] = v
            if set_cookies:
                hdrs["Set-Cookie"] = "; ".join(set_cookies) if len(set_cookies) == 1 else "\n".join(set_cookies)
            # Bounded read: enforce Content-Length pre-check then chunked cap
            # before any caller writes to disk.
            try:
                clen = resp.getheader("Content-Length")
            except Exception:
                clen = None
            if clen is not None:
                try:
                    if int(clen) > MAX_TRANSPORT_BYTES:
                        raise ManureError("too-large", "response too large")
                except ValueError:
                    pass
            chunks: list[bytes] = []
            remaining = MAX_TRANSPORT_BYTES + 1
            try:
                while True:
                    part = resp.read(min(65536, remaining))
                    if not part:
                        break
                    chunks.append(part)
                    remaining -= len(part)
                    if remaining <= 0:
                        raise ManureError("too-large", "response too large")
            except ManureError:
                raise
            except Exception:
                raise ManureError("unavailable", "response read failed")
            payload = b"".join(chunks)
            keep = self._scopes > 0 and _reusable(resp)
            return (status, hdrs, payload)
        finally:
            if keep:
                self._keep(origin, conn)
            else:
                conn.close()


def _lower_headers(hdrs: dict[str, str]) -> dict[str, str]:
    return {k.lower(): v for k, v in (hdrs or {}).items()}


def _current_failure(failure: cp.Failure, status: int,
                     headers: dict[str, str]) -> ManureError:
    code = re.sub(r"(?<!^)(?=[A-Z])", "-", failure.code.value).lower()
    retry = _lower_headers(headers).get("retry-after")
    if retry is None and failure.retryAfterSeconds is not None:
        retry = str(failure.retryAfterSeconds)
    # Only the enumerated code and the closed set of fixed search reasons are
    # safe to expose. An untrusted server/proxy message can reflect credentials,
    # bodies, headers or payload fragments.
    message = SEARCH_UNAVAILABLE_REASONS.get(failure.message, code) if code == "search-unavailable" else code
    return ManureError(code, message, http_status=status, retry_after=retry)


def _ueba_body(headers: dict[str, str], payload: bytes) -> bytes:
    types = [v.strip(' \t').lower() for k, v in headers.items() if k.lower() == 'content-type']
    if types != [cp.UEBA_MEDIA_TYPE] or len(payload) > MAX_TRANSPORT_BYTES:
        raise cp.ProtocolError()
    return payload


def _error_from_body(status: int, hdrs: dict[str, str], body: bytes, request_id=None) -> ManureError:
    try:
        envelope = cp.decode_ueba(cp.ServerEnvelope, _ueba_body(hdrs, body))
        # Raw paths and failures before the server could read a request use the nil ID.
        if (envelope.requestId.int == 0 or envelope.requestId == request_id) and isinstance(envelope.result, cp.Result_Error):
            return _current_failure(envelope.result.failure, status, hdrs)
    except cp.ProtocolError:
        pass
    return ManureError("unavailable", "request failed", http_status=status,
                       retry_after=_lower_headers(hdrs).get("retry-after"))


def _current_result(status, headers, payload, request_id, expected):
    if not 200 <= status < 300:
        raise _error_from_body(status, headers, payload, request_id)
    try:
        result = cp.response(_ueba_body(headers, payload), request_id, expected)
    except cp.ProtocolError:
        raise ManureError("bad-envelope", "invalid current response", http_status=status) from None
    if isinstance(result, cp.Result_Error):
        raise _current_failure(result.failure, status, headers)
    return result


def pending_note(pending: int) -> str | None:
    if pending <= 0:
        return None
    items = "1 item is" if pending == 1 else f"{pending} items are"
    return f"{items} not yet indexed for semantic search; results may be incomplete"


@dataclass(frozen=True)
class ExpressionSearch:
    """An expression search result: the page and how its mode was chosen."""
    mode: str
    mode_explicit: bool
    notice: str | None
    page: dict[str, Any]

    @property
    def pending_note(self) -> str | None:
        return pending_note(self.page.get("pending", 0))


@dataclass(frozen=True)
class JsonText:
    """One JSON value as its text: what Manure stores for a key, character for character.

    Values are handed over as texts because Python cannot hold every JSON number (an integer of more than 4,300
    digits, a number beyond a double). `value()` decodes one when that is wanted; `dumps_json` writes a result that
    holds texts as JSON. `set_values` sends a `JsonText` as it is and any other value as Python's JSON encoder writes
    it.
    """
    text: str

    def value(self) -> Any:
        """The value as Python holds it: a number without fraction or exponent as an `int`, any other as the nearest
        `float`. A number Python cannot hold (an integer beyond its conversion limit, a number beyond a double)
        raises `ValueError`."""
        return json.loads(self.text, parse_float=_finite, parse_constant=_no_constant)


def _no_constant(_: str) -> Any:
    raise ValueError("not JSON")


def _finite(text: str) -> float:
    number = float(text)
    if math.isinf(number):
        raise ValueError("a number beyond a double")
    return number


def _unique_names(pairs: list[tuple[str, Any]]) -> None:
    names = [name for name, _ in pairs]
    if len(set(names)) != len(names):
        raise ValueError("a name twice")


def is_json_text(text: Any) -> bool:
    """Whether `text` is one JSON value in which no object has a name twice. No number is converted, so the answer
    does not depend on what Python can hold."""
    if not isinstance(text, str):
        return False
    try:
        json.loads(text, object_pairs_hook=_unique_names, parse_int=_no_number, parse_float=_no_number,
                   parse_constant=_no_constant)
    except (ValueError, RecursionError):
        return False
    return True


def _no_number(_: str) -> None:
    return None


def _ascii_json(text: str) -> str:
    """JSON text with every character outside ASCII written as its escape. JSON has such characters in strings
    only, so the value is the same."""
    return re.sub(r"[^\x00-\x7f]", lambda found: "".join(
        f"\\u{unit:04x}" for (unit,) in struct.iter_unpack(">H", found.group().encode("utf-16-be", "surrogatepass"))), text)


def dumps_json(value: Any, *, ensure_ascii: bool = True, **options: Any) -> str:
    """`json.dumps` of `value`, in which every `JsonText` stands as JSON of its own: the text as it is, so a number
    keeps every digit, except that with `ensure_ascii` (the default, as in `json.dumps`) its characters outside ASCII
    are written as `\\u` escapes, which is the same value. What is not JSON is refused: a `JsonText` that holds none
    (`TypeError`) and a float that is not finite (`ValueError`). `options` are those of `json.dumps` for layout
    (`sort_keys`, `indent`, `separators`); `default` and `allow_nan` are this function's own."""
    # The marker is made after `value` exists, so no string of `value` holds it.
    marker = uuid4().hex
    texts: list[str] = []

    def text_of(item: Any) -> str:
        if not isinstance(item, JsonText) or not is_json_text(item.text):
            raise TypeError("not JSON")
        texts.append(item.text if not ensure_ascii else _ascii_json(item.text))
        return f"{marker}:{len(texts) - 1}"
    dumped = json.dumps(value, default=text_of, ensure_ascii=ensure_ascii, allow_nan=False, **options)
    return re.sub(f'"{marker}:([0-9]+)"', lambda found: texts[int(found.group(1))], dumped)


def _value_text(value: Any) -> str:
    """A value as the JSON text the server stores for it."""
    try:
        return dumps_json(value, ensure_ascii=False, separators=(",", ":"))
    except (TypeError, ValueError, RecursionError):
        raise ManureError("bad-envelope", "a value is not JSON as Python writes it; pass JsonText for other JSON") from None


def _stored_text(text: str) -> JsonText:
    """A value of a response. The server stores JSON only; anything else is no answer of it."""
    if not is_json_text(text):
        raise ManureError("bad-envelope", "invalid current response")
    return JsonText(text)


def _value_change(values: dict[str, Any] | None, remove: list[str] | None) -> cp.ValueChange:
    """One edit: the keys to set, with their values, and the keys to remove."""
    values = {} if values is None else values
    remove = [] if remove is None else remove
    if not isinstance(values, dict) or not isinstance(remove, list) or \
            any(not isinstance(key, str) for key in [*values, *remove]):
        raise ManureError("bad-envelope", "values must be an object and remove a list of keys")
    if not values and not remove:
        raise ManureError("bad-envelope", "nothing to set or remove")
    return cp.ValueChange([cp.ValueEntry(key, _value_text(value)) for key, value in values.items()], list(remove))


# ----------------------------------------------------------------- client

# Management commands that may be sent a second time. All but the last only read (docs/current-api.md
# "Command/result mapping"; CONTRACT §6.4: reads and status never advance activity); FinishUpload is idempotent
# by CONTRACT §6.3. The request ID is correlation, not deduplication, so no other command is ever repeated:
# PutValues and SetEditable in particular, whose second copy would undo what another writer did in between.
_REPLAYABLE_COMMANDS = (
    cp.Command_Version, cp.Command_GetCapabilities, cp.Command_Whoami, cp.Command_ListArtifacts,
    cp.Command_GetArtifact, cp.Command_GetManifest, cp.Command_GetUploadStatus, cp.Command_Search,
    cp.Command_GetValues, cp.Command_ListEdits, cp.Command_FinishUpload)


def _keeps_connections[**P, T](
        operation: Callable[Concatenate[ManureClient, P], T]) -> Callable[Concatenate[ManureClient, P], T]:
    """A client operation that sends several requests: its connections are kept until it returns."""
    @functools.wraps(operation)
    def kept(self: ManureClient, *args: P.args, **kwargs: P.kwargs) -> T:
        with self._keep_alive():
            return operation(self, *args, **kwargs)
    return kept


class ManureClient:
    def __init__(self, api_base: str, token: str | None = None,
                 token_file: str | None = None,
                 cache_dir: str | os.PathLike | None = None,
                 transport: HttpTransport | None = None,
                 allow_insecure_http: bool = False):
        check_secret_pair_ambiguity(token, token_file, kind="token")
        if type(allow_insecure_http) is not bool:
            raise ManureError("bad-envelope", "allow_insecure_http: boolean required")
        self.allow_insecure_http = allow_insecure_http
        if not isinstance(api_base, str) or strip_secret_value(api_base) is None:
            raise MissingCredentials("missing api base url")
        base = strip_secret_value(api_base) or ""
        base = base.rstrip("/")
        # Defer loopback/https enforcement to request time so construction
        # never performs network and tests can assert zero-request failures.
        # Only validate URL shape here (scheme/host present).
        try:
            shaped = urllib.parse.urlparse(base)
        except Exception:
            raise InvalidUrl(f"malformed url: {base}")
        if shaped.scheme not in ("http", "https") or not shaped.hostname:
            raise InvalidUrl(f"bad api base: {base}")
        self.api_base: str = base
        self.api_origin: str = origin_of(base)
        resolved = resolve_secret_pair(token, token_file, kind="token")
        self._token: str | None = resolved
        if cache_dir is None:
            self.cache_dir = Path.home() / ".cache" / "manure"
        else:
            self.cache_dir = Path(cache_dir)
        self._transport: HttpTransport = transport if transport is not None else StdlibTransport(allow_insecure_http=allow_insecure_http)
        self._grants: dict[str, str] = {}

    # ------------------------------------------------- grants jar
    def _store_grant(self, host: str, cookie_header: str) -> None:
        h = host.lower()
        # cookie_header may be "name=value" or full "name=value; Path=/..."
        # Take first pair before ';' (unless header contains multiple cookies joined by \n)
        first_line = cookie_header.split("\n")[0]
        pair = first_line.split(";")[0].strip()
        if pair:
            self._grants[h] = pair

    def _grant_for(self, host: str) -> str | None:
        return self._grants.get(host.lower())

    # ------------------------------------------------- core request
    def _keep_alive(self) -> contextlib.AbstractContextManager[None]:
        """Connection scope of the stdlib transport; a transport of another kind keeps its own counsel."""
        if isinstance(self._transport, StdlibTransport):
            return self._transport.keep_alive()
        return contextlib.nullcontext()

    def _send(self, method: str, url: str, headers: dict[str, str], body: bytes | None,
              replayable: bool) -> tuple[int, dict[str, str], bytes]:
        try:
            return self._transport.request(method, url, headers, body)
        except ReusedConnectionClosed:
            # The peer may have handled the request before it closed the connection. GET is safe (RFC 9110
            # §9.2.1); anything else is repeated only when its caller knows that a second copy is harmless.
            if method != "GET" and not replayable:
                raise
        # The transport closed that connection: this attempt opens a new one and cannot fail the same way.
        return self._transport.request(method, url, headers, body)

    def _request(self, method: str, url: str,
                 headers: dict[str, str] | None = None,
                 body: bytes | None = None,
                 *, send_auth: bool = True, send_grant: bool = True,
                 origin: str | None = None, replayable: bool = False) -> tuple[int, dict[str, str], bytes]:
        current_url = url
        current_method = method.upper()
        current_body = body
        current_headers = dict(headers or {})
        # origin for first request only; redirects re-derive? Keep explicit origin only for first.
        current_origin = origin
        for _ in range(MAX_REDIRECTS + 1):
            validate_url_before_network(current_url, self.allow_insecure_http)
            parsed = urllib.parse.urlparse(current_url)
            req_headers = dict(current_headers)
            # auth: bearer ONLY to configured API origin
            if send_auth and self._token is not None:
                if origin_of(current_url) == self.api_origin:
                    req_headers["Authorization"] = f"Bearer {self._token}"
                # else: never send bearer cross-origin (drop)
            else:
                req_headers.pop("Authorization", None)
                # also drop case variants
                for k in list(req_headers):
                    if k.lower() == "authorization":
                        req_headers.pop(k, None)
            # grant: exact host, or origin + artifact prefix in path mode
            if send_grant:
                scope, _aid = _content_scope(parsed)
                g = self._grant_for(scope)
                if g is not None:
                    req_headers["Cookie"] = g
                else:
                    req_headers.pop("Cookie", None)
                    for k in list(req_headers):
                        if k.lower() == "cookie":
                            req_headers.pop(k, None)
            else:
                for k in list(req_headers):
                    if k.lower() == "cookie":
                        req_headers.pop(k, None)
            if current_origin is not None:
                req_headers["Origin"] = current_origin
            else:
                for k in list(req_headers):
                    if k.lower() == "origin":
                        req_headers.pop(k, None)
            try:
                status, resp_hdrs, resp_body = self._send(
                    current_method, current_url, req_headers, current_body, replayable)
            except ManureError:
                raise
            except Exception:
                # Never leak header/body material in transport faults.
                raise ManureError("unavailable", "network error")
            if status in (301, 302, 303, 307, 308):
                loc = _lower_headers(resp_hdrs).get("location")
                if not loc:
                    return (status, resp_hdrs, resp_body)
                nxt = urllib.parse.urljoin(current_url, loc)
                validate_url_before_network(nxt, self.allow_insecure_http)
                # cross-origin? compare scheme+host+port (port access sanitized)
                old_p = urllib.parse.urlparse(current_url)
                new_p = urllib.parse.urlparse(nxt)
                try:
                    old_triple = (old_p.scheme, (old_p.hostname or "").lower(), old_p.port)
                    new_triple = (new_p.scheme, (new_p.hostname or "").lower(), new_p.port)
                except ValueError:
                    raise InvalidUrl("invalid port")
                cross = old_triple != new_triple
                if cross and current_body:
                    # B1: never replay credential-bearing bodies (unlock
                    # password, chunk bytes) to a cross-origin destination,
                    # even when headers would be dropped (307/308 preserve).
                    raise ManureError("forbidden", "refusing cross-origin redirect with body")
                if cross:
                    # ALWAYS drop credentials on cross-origin redirect
                    send_auth = False
                    send_grant = False
                    # remove auth/grant headers for next hop (handled at loop top via flags)
                # method rewrite
                if status == 303 or (status in (301, 302) and current_method == "POST"):
                    current_method = "GET"
                    current_body = None
                    # drop content headers
                    for k in list(current_headers):
                        if k.lower() in ("content-type", "content-length", "x-chunk-sha256"):
                            current_headers.pop(k, None)
                current_url = nxt
                current_origin = None  # never forward Origin across redirect
                # drop per-request Origin unless caller re-adds? Contract: credentials dropped;
                # Origin is a credentialed hint for POSTs; do not forward.
                continue
            return (status, resp_hdrs, resp_body)
        return (status, resp_hdrs, resp_body)

    def _current(self, command: cp.Command, expected):
        request_id = uuid4()
        try:
            body = cp.encode_ueba(cp.ClientEnvelope(request_id, cp.API_VERSION, command))
        except cp.ProtocolError:
            raise ManureError("bad-envelope", "invalid current command") from None
        status, headers, payload = self._request(
            "POST", self.api_base + "/api/current",
            {"Accept": cp.UEBA_MEDIA_TYPE, "Content-Type": cp.UEBA_MEDIA_TYPE},
            body, send_auth=True, send_grant=False, replayable=isinstance(command, _REPLAYABLE_COMMANDS))
        return _current_result(status, headers, payload, request_id, expected)

    def _content_current(self, content_base: str, command: cp.ContentCommand,
                         expected, *, send_grant: bool = True):
        request_id = uuid4()
        try:
            body = cp.encode_ueba(cp.ContentEnvelope(request_id, cp.API_VERSION, command))
        except cp.ProtocolError:
            raise ManureError("bad-envelope", "invalid current command") from None
        origin = self.api_origin if isinstance(command, cp.ContentCommand_RedeemGrant) else origin_of(content_base)
        status, headers, payload = self._request(
            "POST", content_base + "/__manure/current",
            {"Accept": cp.UEBA_MEDIA_TYPE, "Content-Type": cp.UEBA_MEDIA_TYPE},
            body, send_auth=False, send_grant=send_grant, origin=origin,
            # Reading the manifest changes nothing; Unlock, RedeemGrant and Logout are sent at most once.
            replayable=isinstance(command, cp.ContentCommand_GetManifest))
        return _current_result(status, headers, payload, request_id, expected), headers

    # ------------------------------------------------- low-level API
    def _require_token(self) -> str:
        if self._token is None:
            raise MissingCredentials("missing api token")
        return self._token

    def version(self) -> dict[str, Any]:
        return cp.local(self._current(cp.Command_Version(), cp.Result_Version).versions)

    def capabilities(self) -> dict[str, Any]:
        return cp.local(self._current(cp.Command_GetCapabilities(), cp.Result_CapabilityInfo).capabilities)

    def whoami(self) -> dict[str, Any]:
        self._require_token()
        return cp.local(self._current(cp.Command_Whoami(), cp.Result_Identity).principal)

    @staticmethod
    def _enum(kind, value, code="bad-envelope"):
        try:
            name = {"file": "File", "dir": "Directory"}.get(value, value[:1].upper() + value[1:])
            return kind(name)
        except (ValueError, TypeError, AttributeError):
            raise ManureError(code, "invalid option") from None

    def list_artifacts(self, limit: int | None = None, cursor: str | None = None,
                       include_expired: bool = False, visibility: str | None = None,
                       state: str | None = None, *, query: str = "",
                       sort_by: str = "created_at", direction: str = "desc",
                       tags: list[str] | None = None, hostname: str | None = None,
                       project_path: str | None = None) -> dict[str, Any]:
        tags = _checked_metadata(tags, hostname, project_path)
        self._require_token()
        try:
            sort = cp.CatalogueSort("".join(p[:1].upper() + p[1:] for p in sort_by.split("_")))
        except (ValueError, AttributeError):
            raise ManureError("bad-envelope", "invalid sort") from None
        q = cp.CatalogueQuery(query, include_expired,
            self._enum(cp.Visibility, visibility) if visibility is not None else None,
            self._enum(cp.ArtifactState, state) if state is not None else None,
            sort, self._enum(cp.SortDirection, direction), 50 if limit is None else limit, cursor or None, tags, hostname, project_path)
        return cp.local(self._current(cp.Command_ListArtifacts(q), cp.Result_Catalogue).page)

    @_keeps_connections
    def search_expression(self, query: str, *, limit: int | None = None,
                          cursor: str | None = None,
                          notify: Callable[[str], None] | None = None) -> ExpressionSearch:
        """Search using the shared dashboard/MCP expression dialect.

        Without `mode:`, search text uses hybrid when GetCapabilities offers it,
        else lexical; a defaulted hybrid answered `search-unavailable` is re-run
        once lexically. Each substitution is passed to `notify` before the lexical
        request and kept in the result's `notice`. An explicit mode is never
        substituted.
        """
        from manure.query import QueryError, parse_expression
        try:
            plan = parse_expression(query, continuation=cursor is not None)
        except QueryError as error:
            raise ManureError('bad-query', f'{error.message} (UTF-16 range {error.start}:{error.end})') from None
        if plan.mode == 'catalogue':
            page = self.list_artifacts(limit=limit, cursor=cursor, query=plan.q,
                include_expired=plan.include_expired, visibility=plan.visibility,
                state=plan.item_state, sort_by=plan.sort, direction=plan.direction,
                tags=plan.tags, hostname=plan.hostname, project_path=plan.project_path)
            return ExpressionSearch(plan.mode, plan.mode_explicit, None, page)
        if cursor is not None:
            raise ManureError('bad-query', 'Retrieval mode does not support cursors; remove cursor.')

        def ranked(mode: str) -> dict[str, Any]:
            return self.search(plan.q, mode, limit=50 if limit is None else limit,
                visibility=plan.visibility, kind=plan.kind, created_by_user=plan.created_by_user,
                tags=plan.tags, hostname=plan.hostname, project_path=plan.project_path)
        if plan.mode_explicit:
            return ExpressionSearch(plan.mode, True, None, ranked(plan.mode))
        if plan.mode in self.capabilities()["search_modes"]:
            try:
                return ExpressionSearch(plan.mode, False, None, ranked(plan.mode))
            except ManureError as error:
                if error.code != "search-unavailable":
                    raise
                reason = error.message
        else:
            reason = NOT_CONFIGURED_REASON
        notice = FALLBACK_NOTICE.format(reason=reason)
        if notify is not None:
            notify(notice)
        return ExpressionSearch(FALLBACK_SEARCH_MODE, False, notice, ranked(FALLBACK_SEARCH_MODE))

    def get_artifact(self, artifact_id: str) -> dict[str, Any]:
        self._require_token(); self._check_id(artifact_id)
        return cp.local(self._current(cp.Command_GetArtifact(artifact_id), cp.Result_ArtifactInfo).artifact)

    def get_manifest(self, artifact_id: str) -> dict[str, Any]:
        self._check_id(artifact_id)
        return cp.local(self._current(cp.Command_GetManifest(artifact_id), cp.Result_ArtifactManifest).manifest)

    def get_upload_status(self, artifact_id: str) -> dict[str, Any]:
        self._require_token(); self._check_id(artifact_id)
        return cp.local(self._current(cp.Command_GetUploadStatus(artifact_id), cp.Result_UploadProgress).status)

    def init_upload(self, name: str, kind: str, visibility: str,
                    entries: list[dict[str, Any]], expires_in_s: int | None = None, *,
                    tags: list[str] | None = None, hostname: str | None = None,
                    project_path: str | None = None) -> dict[str, Any]:
        tags = _checked_metadata(tags, hostname, project_path)
        self._require_token()
        _validate_name(name); validate_manifest(entries, kind)
        exp = parse_expires_in(expires_in_s)
        files = [cp.ManifestEntry_Directory(e["path"]) if e["kind"] == "dir" else
                 cp.ManifestEntry_File(e["path"], e["size"], e["sha256"]) for e in entries]
        command = cp.Command_InitUpload(name, self._enum(cp.ArtifactKind, kind),
            self._enum(cp.Visibility, visibility, "invalid-visibility"), exp, files, tags, hostname, project_path)
        return cp.local(self._current(command, cp.Result_UploadInitialized))

    def put_chunk(self, artifact_id: str, path: str, offset: int, data: bytes) -> dict[str, Any]:
        self._require_token(); self._check_id(artifact_id); validate_manifest_path(path)
        if not isinstance(data, (bytes, bytearray)) or len(data) == 0 or len(data) > MAX_CHUNK_BYTES:
            raise ManureError("bad-envelope", "bad chunk length")
        if type(offset) is not int or not 0 <= offset < 2**63:
            raise ManureError("invalid-range", "bad offset")
        sha = hashlib.sha256(bytes(data)).hexdigest()
        q = {"path": path, "offset": str(offset)}
        url = self.api_base + f"/api/current/artifacts/{artifact_id}/chunks?" + urllib.parse.urlencode(q)
        # CONTRACT §8: an identical chunk re-PUT is a no-op, and an unacknowledged chunk is always safe to resend.
        status, headers, payload = self._request("PUT", url,
            {"Content-Type": "application/octet-stream", "Accept": cp.UEBA_MEDIA_TYPE, "X-Chunk-Sha256": sha},
            data, send_auth=True, send_grant=False, replayable=True)
        if not 200 <= status < 300: raise _error_from_body(status, headers, payload)
        try:
            receipt = cp.decode_ueba(cp.ChunkReceipt, _ueba_body(headers, payload))
            if receipt.path != path or receipt.offset != offset or receipt.length != len(data):
                raise cp.ProtocolError()
            return cp.local(receipt)
        except cp.ProtocolError:
            raise ManureError("bad-envelope", "invalid chunk receipt", http_status=status) from None

    def publish(self, artifact_id: str) -> dict[str, Any]:
        self._require_token(); self._check_id(artifact_id)
        return cp.local(self._current(cp.Command_FinishUpload(artifact_id), cp.Result_UploadFinished))

    def delete(self, artifact_id: str) -> dict[str, Any]:
        self._require_token(); self._check_id(artifact_id)
        self._current(cp.Command_DeleteArtifact(artifact_id), cp.Result_Ok)
        return {"ok": True}

    def rotate_password(self, artifact_id: str) -> dict[str, Any]:
        self._require_token(); self._check_id(artifact_id)
        return cp.local(self._current(cp.Command_RotateExternalPassword(artifact_id), cp.Result_PasswordRotated))

    def patch_artifact(self, artifact_id: str, name: str | None = None,
                       visibility: str | None = None, expires_in_s: Any = PATCH_OMIT) -> dict[str, Any]:
        self._require_token(); self._check_id(artifact_id)
        if name is not None: _validate_name(name)
        expiry = cp.ExpiryChange_Keep() if expires_in_s is PATCH_OMIT else (
            cp.ExpiryChange_Clear() if expires_in_s is None else cp.ExpiryChange_Set(parse_expires_in(expires_in_s)))
        patch = cp.ArtifactPatch(name,
            self._enum(cp.Visibility, visibility, "invalid-visibility") if visibility is not None else None,
            expiry)
        result = self._current(cp.Command_PatchArtifact(artifact_id, patch), cp.Result_ArtifactPatched)
        artifact = cp.local(result.artifact)
        if result.externalPassword is not None: artifact["external_password"] = result.externalPassword
        return artifact

    def create_grant(self, artifact_id: str) -> dict[str, Any]:
        self._require_token(); self._check_id(artifact_id)
        return cp.local(self._current(cp.Command_CreateGrant(artifact_id), cp.Result_GrantCreated))

    # ------------------------------------------------- values and edits
    @staticmethod
    def _values_result(values: cp.ArtifactValues) -> dict[str, Any]:
        return {"artifact_id": values.artifactId, "editable": values.editable, "revision": values.revision,
                "updated_at": values.updatedAt,
                "values": {entry.key: _stored_text(entry.json) for entry in values.entries}}

    def get_values(self, artifact_id: str) -> dict[str, Any]:
        """What readers entered: every key with its value as `JsonText`, the revision and whether the artifact is
        editable."""
        self._require_token(); self._check_id(artifact_id)
        return self._values_result(self._current(cp.Command_GetValues(artifact_id), cp.Result_ValuesInfo).values)

    def set_values(self, artifact_id: str, values: dict[str, Any] | None = None,
                   remove: list[str] | None = None) -> dict[str, Any]:
        """One edit of an editable artifact: `values` are set, `remove` are removed, together. Sent at most once.
        A value is a `JsonText`, sent as it is, or anything `json.dumps` writes (a float is a double)."""
        self._require_token(); self._check_id(artifact_id)
        change = _value_change(values, remove)
        return self._values_result(self._current(cp.Command_PutValues(artifact_id, change), cp.Result_ValuesInfo).values)

    def set_editable(self, artifact_id: str, editable: bool) -> dict[str, Any]:
        """Open the artifact for editing by its readers, or close it; closing keeps the values."""
        self._require_token(); self._check_id(artifact_id)
        if type(editable) is not bool:
            raise ManureError("bad-envelope", "editable must be a boolean")
        return self._values_result(self._current(cp.Command_SetEditable(artifact_id, editable), cp.Result_ValuesInfo).values)

    def list_edits(self, artifact_id: str, limit: int = 50, before: int | None = None) -> dict[str, Any]:
        """The history of the values, newest first; continue with `before=next_before` while it is not None."""
        self._require_token(); self._check_id(artifact_id)
        page = self._current(cp.Command_ListEdits(artifact_id, before, limit), cp.Result_EditHistory).page
        return {"edits": [{"revision": edit.revision, "created_at": edit.createdAt, "author": edit.author,
                           "set": {entry.key: _stored_text(entry.json) for entry in edit.change.set},
                           "remove": list(edit.change.remove)} for edit in page.edits],
                "next_before": page.nextBefore}

    def search(self, query: str, mode: str = "lexical", *, limit: int = 50,
               cursor: str | None = None, visibility: str | None = None,
               kind: str | None = None, created_by_user: str | None = None,
               tags: list[str] | None = None, hostname: str | None = None,
               project_path: str | None = None) -> dict[str, Any]:
        tags = _checked_metadata(tags, hostname, project_path)
        self._require_token()
        filters = cp.SearchFilter(self._enum(cp.Visibility, visibility) if visibility else None,
            self._enum(cp.ArtifactKind, kind) if kind else None, created_by_user, tags, hostname, project_path)
        q = cp.SearchQuery(query, self._enum(cp.SearchMode, mode), filters, limit, cursor)
        return cp.local(self._current(cp.Command_Search(q), cp.Result_SearchResults).page)

    @staticmethod
    def _check_id(artifact_id: str) -> None:
        if not isinstance(artifact_id, str) or not ARTIFACT_ID_RE.fullmatch(artifact_id):
            raise ManureError("bad-envelope", "bad artifact id")

    # ------------------------------------------------- cache
    def _uploads_dir(self) -> Path:
        d = self.cache_dir / "uploads"
        d.mkdir(parents=True, exist_ok=True)
        return d

    def _cache_path(self, artifact_id: str) -> Path:
        return self._uploads_dir() / f"{artifact_id}.json"

    def _write_cache(self, artifact_id: str, local_path: str, manifest_sha: str, access: str,
                     tags: list[str], hostname: str | None, project_path: str | None) -> None:
        rec = {"artifact_id": artifact_id, "api_base": self.api_base,
               "local_path": local_path, "manifest_sha256": manifest_sha, "access": access,
               "tags": tags, "hostname": hostname, "project_path": project_path}
        tmp = self._cache_path(artifact_id).with_suffix(".tmp")
        tmp.write_text(json.dumps(rec, sort_keys=True, indent=2))
        os.replace(tmp, self._cache_path(artifact_id))

    def _read_cache(self, artifact_id: str) -> dict[str, Any] | None:
        p = self.cache_dir / "uploads" / f"{artifact_id}.json"
        if not p.exists():
            return None
        try:
            return json.loads(p.read_text())
        except Exception:
            return None

    def _find_matching_cache(self, local_path: str, manifest_sha: str, tags: list[str],
                             hostname: str | None, project_path: str | None) -> list[dict[str, Any]]:
        out: list[dict[str, Any]] = []
        d = self.cache_dir / "uploads"
        if not d.is_dir():
            return out
        for f in sorted(d.glob("*.json")):
            try:
                rec = json.loads(f.read_text())
            except Exception:
                continue
            if (rec.get("api_base") == self.api_base and rec.get("local_path") == local_path
                    and rec.get("manifest_sha256") == manifest_sha
                    and self._metadata_matches(rec, tags, hostname, project_path)):
                out.append(rec)
        return out

    @staticmethod
    def _metadata_matches(record: dict[str, Any], tags: list[str], hostname: str | None,
                          project_path: str | None) -> bool:
        # Pre-metadata records describe only empty metadata, never a wildcard.
        return (record.get("tags", []) == tags and record.get("hostname") == hostname
                and record.get("project_path") == project_path)

    def _validate_resume_metadata(self, info: dict[str, Any], tags: list[str],
                                  hostname: str | None, project_path: str | None) -> None:
        if not self._metadata_matches(info, tags, hostname, project_path):
            raise ManureError("bad-envelope", "resume metadata mismatch; use --fresh for a new artifact")

    def _delete_cache(self, artifact_id: str) -> None:
        try:
            (self.cache_dir / "uploads" / f"{artifact_id}.json").unlink(missing_ok=True)
        except Exception:
            pass

    # ------------------------------------------------- upload (high-level)
    def _server_manifest_entries(self, artifact_id: str) -> list[dict[str, Any]]:
        man = self.get_manifest(artifact_id)
        files = man.get("files", [])
        # Normalize to sorted entries for comparison (dir: path+kind only).
        norm: list[dict[str, Any]] = []
        for e in files:
            if not isinstance(e, dict):
                raise ManureError("bad-envelope", "bad manifest")
            if e.get("kind") == "dir":
                norm.append({"path": str(e.get("path")), "kind": "dir"})
            else:
                norm.append({"path": str(e.get("path")), "kind": "file",
                             "size": int(e.get("size", -1)), "sha256": str(e.get("sha256", ""))})
        return sorted(norm, key=lambda x: x["path"])

    def _resolve_resume_state(self, artifact_id: str) -> tuple[dict[str, Any], dict[str, Any]]:
        """Fetch status+info for a resume candidate (validates chunk_bytes)."""
        status = self.get_upload_status(artifact_id)
        chunk = status.get("chunk_bytes")
        try:
            chunk_bytes = _validate_chunk_bytes(int(chunk))  # type: ignore[arg-type]
        except Exception:
            raise ManureError("bad-envelope", "bad chunk_bytes")
        status["chunk_bytes"] = chunk_bytes
        try:
            info = self.get_artifact(artifact_id)
        except ManureError as e:
            raise e
        return (status, info)

    def _validate_resume_manifest(self, artifact_id: str, local_entries: list[dict[str, Any]],
                                  cached_sha: str | None) -> None:
        """Compare server manifest to cached/current before mutation/success (B5)."""
        server_entries = self._server_manifest_entries(artifact_id)
        server_sha = _manifest_sha256(server_entries)
        local_sha = _manifest_sha256(sorted(local_entries, key=lambda x: x["path"]))
        if cached_sha is not None and server_sha != cached_sha:
            raise SourceChanged("server manifest differs from cached session")
        if server_sha != local_sha:
            raise SourceChanged("server manifest differs from current source")

    @_keeps_connections
    def upload_path(self, local_path: str | os.PathLike, access: str,
                    name: str | None = None, expires_in_s: str | int | None = None,
                    resume_id: str | None = None, fresh: bool = False, *,
                    tags: list[str] | None = None, hostname: str | None = None,
                    project_path: str | None = None, editable: bool = False) -> dict[str, Any]:
        """Upload and publish. With `editable` the artifact is also opened for editing by its readers
        (`set_editable`), and the result says so; without it the flag is left as it is."""
        if type(editable) is not bool:
            raise ManureError("bad-envelope", "editable must be a boolean")
        result = self._upload_session(local_path, access, name, expires_in_s, resume_id, fresh, tags=tags,
                                      hostname=hostname, project_path=project_path, editable=editable)
        if editable:
            result["editable"] = True
        return result

    def _upload_session(self, local_path: str | os.PathLike, access: str,
                        name: str | None, expires_in_s: str | int | None,
                        resume_id: str | None, fresh: bool, *,
                        tags: list[str] | None, hostname: str | None,
                        project_path: str | None, editable: bool) -> dict[str, Any]:
        tags = _checked_metadata(tags, hostname, project_path)

        def opened(session_id: str) -> None:
            # Opened as soon as the session is known and before any chunk: a refusal leaves a resumable session
            # and no published artifact that is closed. Without `editable` the flag is left as it is.
            if editable:
                self.set_editable(session_id, True)
        if access not in ("internal", "external", "public"):
            raise ManureError("invalid-visibility", "--access must be internal|external|public")
        exp: int | None = None
        if expires_in_s is not None:
            exp = parse_expires_in(expires_in_s)
        src = Path(local_path)
        if src.is_symlink():
            raise InvalidPath(f"symlink not allowed: {local_path}")
        if not src.exists():
            raise InvalidPath(f"not found: {local_path}")
        _validate_ancestors_no_symlink(src)
        kind, entries = build_manifest(src)
        msha = _manifest_sha256(entries)
        norm_local = str(src.resolve())
        if name is None:
            name = src.name or "artifact"
        # B4: pin the source root (or file parent) with O_NOFOLLOW BEFORE any
        # network; every subsequent read/hash goes through this fd, so ancestor
        # swaps after this point cannot redirect bytes.
        # Root acquired through no-follow traversal from `/` (B4) and retained.
        try:
            pin_fd = _traverse_open(str(src.parent if kind == "file" else src),
                                    directory=True)
        except InvalidPath:
            raise SourceChanged(f"source became symlink: {src}")
        try:
            # Pinned pre-mutation verification closes the build-vs-pin window.
            self._verify_pinned_against_manifest(kind, src, entries, pin_fd)
            artifact_id: str
            chunk_bytes: int
            generated_pw: str | None = None
            is_resume = False
            status: dict[str, Any] | None = None
            server_info: dict[str, Any] | None = None
            if fresh:
                init = self.init_upload(name, kind, access, entries, exp,
                                        tags=tags, hostname=hostname, project_path=project_path)
                artifact_id = str(init["artifact_id"])
                self._check_id(artifact_id)
                chunk_bytes = _validate_chunk_bytes(int(init["chunk_bytes"]))
                generated_pw = init.get("external_password")
                self._write_cache(artifact_id, norm_local, msha, access, tags, hostname, project_path)
                status = None
                opened(artifact_id)
            elif resume_id is not None:
                rec = self._read_cache(resume_id)
                if rec is None:
                    raise ManureError("not-found", f"no cache record for {resume_id}")
                if rec.get("api_base") != self.api_base or rec.get("local_path") != norm_local:
                    raise SourceChanged("cached session does not match api_base/local_path")
                if rec.get("manifest_sha256") != msha:
                    raise SourceChanged("source manifest changed since init")
                # B5: cached access must match the requested access before mutation.
                if rec.get("access") != access:
                    raise ManureError("invalid-visibility", "resume access mismatch")
                self._validate_resume_metadata(rec, tags, hostname, project_path)
                artifact_id = resume_id
                self._check_id(artifact_id)
                is_resume = True
                status, server_info = self._resolve_resume_state(artifact_id)
                self._validate_resume_metadata(server_info, tags, hostname, project_path)
                # B5: requested access must match actual server visibility.
                actual_vis = str(server_info.get("visibility", ""))
                if actual_vis and actual_vis != access:
                    raise ManureError("invalid-visibility", "resume visibility mismatch")
                # B5: validate server manifest before any mutation/success.
                self._validate_resume_manifest(artifact_id, entries, str(rec.get("manifest_sha256")))
                opened(artifact_id)
                # B5: handle terminal states without invalid chunk PUTs.
                state = str(status.get("state", ""))
                if state == "ready":
                    result = self._checked_result(server_info, generated_pw, is_resume)
                    self._delete_cache(artifact_id)
                    return result
                if state == "publishing":
                    outcome = self._wait_for_publish(artifact_id)
                    if outcome is None:
                        # Recovered to uploading: refresh resumable status (never
                        # report success/retire for this contract recovery state).
                        status = self.get_upload_status(artifact_id)
                        if str(status.get("state")) != "uploading":
                            raise ManureError("state-conflict", "publish in progress")
                        chunk_bytes = _validate_chunk_bytes(int(status["chunk_bytes"]))
                    else:
                        result = self._checked_result(outcome, generated_pw, is_resume)
                        self._delete_cache(artifact_id)
                        return result
                else:
                    chunk_bytes = _validate_chunk_bytes(int(status["chunk_bytes"]))
            else:
                matches = self._find_matching_cache(norm_local, msha, tags, hostname, project_path)
                status = None
                server_info = None
                if len(matches) == 1:
                    # B5: cached access must match requested before any mutation.
                    if str(matches[0].get("access", "")) != access:
                        raise ManureError("invalid-visibility", "resume access mismatch")
                    cand = str(matches[0]["artifact_id"])
                    self._check_id(cand)
                    st, info = self._resolve_resume_state(cand)
                    self._validate_resume_metadata(info, tags, hostname, project_path)
                    actual_vis = str(info.get("visibility", ""))
                    if actual_vis and actual_vis != access:
                        raise ManureError("invalid-visibility", "resume visibility mismatch")
                    self._validate_resume_manifest(cand, entries, str(matches[0].get("manifest_sha256")))
                    opened(cand)
                    state = str(st.get("state", ""))
                    if state == "ready":
                        result = self._checked_result(info, None, True)
                        self._delete_cache(cand)
                        return result
                    if state == "publishing":
                        outcome = self._wait_for_publish(cand)
                        if outcome is not None:
                            result = self._checked_result(outcome, None, True)
                            self._delete_cache(cand)
                            return result
                        # Recovered to uploading: refresh and resume (no success/retire).
                        st = self.get_upload_status(cand)
                        if str(st.get("state")) != "uploading":
                            raise ManureError("state-conflict", "publish in progress")
                        artifact_id = cand
                        status = st
                        server_info = info
                        chunk_bytes = _validate_chunk_bytes(int(st["chunk_bytes"]))
                        is_resume = True
                    elif state == "uploading":
                        artifact_id = cand
                        status = st
                        server_info = info
                        chunk_bytes = _validate_chunk_bytes(int(st["chunk_bytes"]))
                        is_resume = True
                    else:
                        raise ManureError("state-conflict", "unexpected upload state")
                if status is None and not is_resume:
                    init = self.init_upload(name, kind, access, entries, exp,
                                        tags=tags, hostname=hostname, project_path=project_path)
                    artifact_id = str(init["artifact_id"])
                    self._check_id(artifact_id)
                    chunk_bytes = _validate_chunk_bytes(int(init["chunk_bytes"]))
                    generated_pw = init.get("external_password")
                    self._write_cache(artifact_id, norm_local, msha, access, tags, hostname, project_path)
                    status = None
                    server_info = None
                    opened(artifact_id)
            # build received map
            received: dict[str, list[list[int]]] = {}
            if status is not None:
                for f in status.get("files", []):
                    received[str(f["path"])] = [list(r) for r in f.get("received_ranges", [])]
            # send missing chunks
            for entry in entries:
                if entry["kind"] != "file":
                    continue
                rel = str(entry["path"])
                size = int(entry["size"])
                ranges = received.get(rel, [])
                for offset, length in self._missing_chunks(size, chunk_bytes, ranges):
                    data = self._read_chunk(src, kind, rel, offset, length, entry,
                                            root_fd=pin_fd)
                    self.put_chunk(artifact_id, rel, offset, data)
            # B4: pinned pre-publish verification through the retained root fd.
            self._verify_pinned_against_manifest(kind, src, entries, pin_fd)
            last_err: ManureError | None = None
            for _ in range(5):
                try:
                    self.publish(artifact_id)
                    last_err = None
                    break
                except ManureError as e:
                    if e.code == "state-conflict":
                        time.sleep(0.2)
                        last_err = e
                        try:
                            st = self.get_upload_status(artifact_id)
                            if str(st.get("state")) == "ready":
                                last_err = None
                                break
                        except Exception:
                            pass
                        continue
                    raise
            if last_err is not None:
                raise last_err
            info = self.get_artifact(artifact_id)
            result = self._checked_result(info, generated_pw, is_resume)
            # B5: retire completed records so stale successes never obstruct auto-resume.
            self._delete_cache(artifact_id)
            return result
        finally:
            try:
                os.close(pin_fd)
            except OSError:
                pass


    def _wait_for_publish(self, artifact_id: str) -> dict[str, Any] | None:
        """Wait for a publishing session; ready->info, uploading->None (recover).

        Returns authoritative ready info only for ready. Returns None when the
        session recovered to uploading (caller must continue uploading, never
        report success/retire). Raises while still publishing.
        """
        for _ in range(10):
            try:
                st = self.get_upload_status(artifact_id)
            except ManureError:
                time.sleep(0.2)
                continue
            state = str(st.get("state", ""))
            if state == "ready":
                return self.get_artifact(artifact_id)
            if state == "uploading":
                return None
            time.sleep(0.2)
        st = self.get_upload_status(artifact_id)
        if str(st.get("state")) == "ready":
            return self.get_artifact(artifact_id)
        if str(st.get("state")) == "uploading":
            return None
        raise ManureError("state-conflict", "publish in progress")

    def _checked_result(self, info: dict[str, Any],
                          generated_pw: str | None, is_resume: bool) -> dict[str, Any]:
        # Central terminal ready guard (A3/B5): no success path reports for a
        # contradictory non-ready summary, and the cache is retired by callers
        # only alongside this checked result.
        if not isinstance(info, dict) or str(info.get("state", "")) != "ready":
            raise ManureError("state-conflict", "publish did not complete")
        return self._upload_result(info, generated_pw, is_resume)

    def _upload_result(self, info: dict[str, Any],
                       generated_pw: str | None, is_resume: bool) -> dict[str, Any]:
        # B5: report actual server visibility, never the requested access.
        actual = str(info.get("visibility", ""))
        out: dict[str, Any] = {
            "artifact_id": info.get("artifact_id"),
            "content_url": info.get("content_url"),
            "access": actual,
            "expires_at": info.get("expires_at"),
            "tags": info["tags"],
            "hostname": info["hostname"],
            "project_path": info["project_path"],
        }
        if actual == "external":
            if generated_pw is not None:
                out["external_password"] = generated_pw
            else:
                out["external_password"] = None
                out["password_note"] = "rotate-password to re-issue"
        return out

    @staticmethod
    def _missing_chunks(size: int, chunk_bytes: int,
                        received_ranges: list[list[int]]) -> list[tuple[int, int]]:
        _validate_chunk_bytes(chunk_bytes)
        if isinstance(size, bool) or not isinstance(size, int) or size < 0:
            raise InvalidManifest("bad size")
        if size == 0:
            return []
        # normalize ranges
        cov: list[tuple[int, int]] = []
        for r in received_ranges or []:
            try:
                cov.append((int(r[0]), int(r[1])))
            except Exception:
                continue

        def covered(s: int, e: int) -> bool:
            for a, b in cov:
                if a <= s and e <= b:
                    return True
            return False

        out: list[tuple[int, int]] = []
        off = 0
        while off < size:
            ln = min(chunk_bytes, size - off)
            if not covered(off, off + ln):
                out.append((off, ln))
            off += ln
        return out

    @staticmethod
    def _fingerprint_sources(src: Path, kind: str, entries: list[dict[str, Any]]) -> dict[str, tuple[int, float]]:
        fp: dict[str, tuple[int, float]] = {}
        if kind == "file":
            st = src.stat()
            fp[entries[0]["path"]] = (st.st_size, st.st_mtime_ns)
        else:
            for e in entries:
                if e["kind"] != "file":
                    continue
                full = src / e["path"]
                if full.is_symlink():
                    raise InvalidPath(f"symlink not allowed: {e['path']}")
                try:
                    st = os.lstat(str(full))
                except FileNotFoundError:
                    raise SourceChanged(f"source vanished: {e['path']}")
                if not stat.S_ISREG(st.st_mode):
                    raise InvalidPath(f"not a regular file: {e['path']}")
                fp[e["path"]] = (st.st_size, st.st_mtime_ns)
        return fp

    def _verify_sources_unchanged(self, src: Path, kind: str, entries: list[dict[str, Any]],
                                  fp: dict[str, tuple[int, float]]) -> None:
        for e in entries:
            if e["kind"] != "file":
                continue
            rel = e["path"]
            full = src if kind == "file" else src / rel
            if full.is_symlink():
                raise SourceChanged(f"source became symlink: {rel}")
            try:
                st = os.lstat(str(full))
            except FileNotFoundError:
                raise SourceChanged(f"source vanished: {rel}")
            if not stat.S_ISREG(st.st_mode):
                raise SourceChanged(f"source not regular: {rel}")
            old = fp.get(rel)
            if old is None or (st.st_size, st.st_mtime_ns) != old:
                # mtime/size changed; re-hash to confirm (mtime granularity safety)
                _, new_sha = _hash_file(full)
                if new_sha != e["sha256"] or st.st_size != int(e["size"]):
                    raise SourceChanged(f"source changed during upload: {rel}")
            else:
                # even if stat matches, re-hash when size small? For safety re-hash all
                # but avoid double IO for large trees when mtime matches? Contract demands
                # integrity on source changes during hash/send: stat match is sufficient
                # unless filesystem granularity hides it; do a full re-hash check.
                _, new_sha = _hash_file(full)
                if new_sha != e["sha256"]:
                    raise SourceChanged(f"source changed during upload: {rel}")

    def _pinned_hash(self, kind: str, src: Path, rel: str, root_fd: int) -> tuple[int, str]:
        if kind == "file":
            try:
                fd = os.open(src.name, os.O_RDONLY | os.O_NOFOLLOW, dir_fd=root_fd)
            except OSError:
                raise SourceChanged(f"source became symlink: {rel}")
        else:
            fd = _open_source_at(root_fd, rel)
        try:
            st = os.fstat(fd)
            if not stat.S_ISREG(st.st_mode):
                raise SourceChanged(f"source not regular: {rel}")
            return _hash_fd(fd)
        finally:
            try:
                os.close(fd)
            except OSError:
                pass

    def _verify_pinned_against_manifest(self, kind: str, src: Path,
                                        entries: list[dict[str, Any]], root_fd: int) -> None:
        """Hash pinned sources via retained root fd; abort on any mismatch (B4)."""
        for e in entries:
            if e["kind"] != "file":
                continue
            rel = str(e["path"])
            size, sha = self._pinned_hash(kind, src, rel, root_fd)
            if size != int(e["size"]) or sha != str(e["sha256"]):
                raise SourceChanged(f"source changed during upload: {rel}")

    def _read_chunk(self, src: Path, kind: str, rel: str, offset: int, length: int,
                    entry: dict[str, Any], root_fd: int | None = None) -> bytes:
        # B4: pinned-fd reads when available (no ancestor followed after pin).
        if root_fd is not None:
            if kind == "file":
                try:
                    fd = os.open(src.name, os.O_RDONLY | os.O_NOFOLLOW, dir_fd=root_fd)
                except OSError:
                    raise SourceChanged(f"source became symlink: {rel}")
            else:
                fd = _open_source_at(root_fd, rel)
            try:
                st = os.fstat(fd)
                if not stat.S_ISREG(st.st_mode):
                    raise SourceChanged(f"source not regular: {rel}")
                if st.st_size != int(entry["size"]):
                    raise SourceChanged(f"source changed during send: {rel}")
                os.lseek(fd, offset, os.SEEK_SET)
                chunks: list[bytes] = []
                remaining = length
                while remaining > 0:
                    part = os.read(fd, min(65536, remaining))
                    if not part:
                        break
                    chunks.append(part)
                    remaining -= len(part)
                data = b"".join(chunks)
            finally:
                try:
                    os.close(fd)
                except OSError:
                    pass
            if len(data) != length:
                raise SourceChanged(f"source changed during send: {rel}")
            return data
        # B4: open without following symlinked parents/leaf; verify regular.
        if kind == "file":
            if src.is_symlink():
                raise SourceChanged(f"source became symlink: {rel}")
            # Descriptor-rooted parent traversal (B4 single-file parent swap).
            try:
                parent_fd = _traverse_open(str(src.parent), directory=True)
            except InvalidPath:
                raise SourceChanged(f"source became symlink: {rel}")
            try:
                try:
                    fd = os.open(src.name, os.O_RDONLY | os.O_NOFOLLOW, dir_fd=parent_fd)
                except OSError:
                    raise SourceChanged(f"source became symlink: {rel}")
                try:
                    st0 = os.fstat(fd)
                except OSError:
                    try:
                        os.close(fd)
                    except OSError:
                        pass
                    raise SourceChanged(f"source unreadable: {rel}")
                if not stat.S_ISREG(st0.st_mode):
                    try:
                        os.close(fd)
                    except OSError:
                        pass
                    raise SourceChanged(f"source not regular: {rel}")
            finally:
                try:
                    os.close(parent_fd)
                except OSError:
                    pass
            try:
                st = os.fstat(fd)
                if st.st_size != int(entry["size"]):
                    raise SourceChanged(f"source changed during send: {rel}")
                os.lseek(fd, offset, os.SEEK_SET)
                chunks: list[bytes] = []
                remaining = length
                while remaining > 0:
                    part = os.read(fd, min(65536, remaining))
                    if not part:
                        break
                    chunks.append(part)
                    remaining -= len(part)
                data = b"".join(chunks)
            finally:
                try:
                    os.close(fd)
                except OSError:
                    pass
        else:
            fd = _open_source_nofollow(src, rel)
            try:
                st = os.fstat(fd)
                if st.st_size != int(entry["size"]):
                    raise SourceChanged(f"source changed during send: {rel}")
                os.lseek(fd, offset, os.SEEK_SET)
                chunks = []
                remaining = length
                while remaining > 0:
                    part = os.read(fd, min(65536, remaining))
                    if not part:
                        break
                    chunks.append(part)
                    remaining -= len(part)
                data = b"".join(chunks)
            finally:
                try:
                    os.close(fd)
                except OSError:
                    pass
        if len(data) != length:
            raise SourceChanged(f"source changed during send: {rel}")
        # Verify opened file still matches manifest hash prefix? Full re-hash is
        # done pre-publish; here verify chunk hash will be checked server-side.
        return data

    # ------------------------------------------------- fetch (high-level)
    @_keeps_connections
    def fetch_to_dest(self, artifact_id_or_url: str, dest: str | os.PathLike,
                      password: str | None = None) -> dict[str, Any]:
        s = str(artifact_id_or_url)
        if "://" in s:
            return self._fetch_via_content(s, Path(dest), password)
        return self._fetch_via_api(s, Path(dest))

    # ----- api fetch
    def _fetch_via_api(self, artifact_id: str, dest: Path) -> dict[str, Any]:
        self._check_id(artifact_id)
        manifest = self.get_manifest(artifact_id)
        files = manifest.get("files", [])
        validate_fetch_manifest(files)
        self._check_fetch_bounds(files)
        # B4: validate ancestors BEFORE any creation, including empty-root.
        _validate_ancestors_no_symlink(dest)
        _mkdir_p_nofollow(dest)
        _validate_ancestors_no_symlink(dest)
        try:
            if dest.is_symlink():
                raise InvalidPath("dest is a symlink")
        except OSError:
            raise InvalidPath("dest unreadable")
        if dest.is_file():
            raise InvalidPath("dest is a file")
        staging_dir = self._choose_staging_dir(dest, artifact_id, files)
        for e in files:
            if e["kind"] == "dir":
                _mkdir_p_nofollow(dest / str(e["path"]))
        total = 0
        count = 0
        try:
            for e in files:
                if e["kind"] != "file":
                    continue
                rel = str(e["path"])
                final = dest / rel
                self._download_api_file(artifact_id, rel, final, int(e["size"]), str(e["sha256"]),
                                        staging_dir)
                total += int(e["size"])
                count += 1
        except Exception:
            # Preserve owned partial staging for resume; do not cleanup here.
            raise
        self._cleanup_staging_dir(staging_dir, artifact_id, files)
        return {"artifact_id": artifact_id, "dest": str(dest), "file_count": count, "total_bytes": total}

    def _download_api_file(self, artifact_id: str, rel: str, final: Path,
                           size: int, sha: str, staging_dir: Path | None = None) -> None:
        if isinstance(size, bool) or not isinstance(size, int) or size < 0:
            raise InvalidManifest("bad size")
        if not isinstance(sha, str) or not SHA256_RE.match(sha):
            raise InvalidManifest("bad sha")
        # B4: descriptor-rooted classification+hash (no ancestor followed
        # after pin; swap fails closed, ZERO outside reads).
        if _existing_final_matches(final, size, sha):
            return
        enc = "/".join(urllib.parse.quote(seg, safe="") for seg in rel.split("/"))
        url = self.api_base + f"/api/current/artifacts/{artifact_id}/files/{enc}/content"
        self._ranged_download(url, final, size, sha, grant_host=None, is_content=False,
                              artifact_id=artifact_id, rel=rel, staging_dir=staging_dir)

    # ----- content fetch
    def _fetch_via_content(self, content_url: str, dest: Path, password: str | None) -> dict[str, Any]:
        parsed = validate_url_before_network(content_url, self.allow_insecure_http)
        host = (parsed.hostname or "").lower()
        content_origin = _origin_from_parsed(parsed)
        scope, first_label = _content_scope(parsed)
        content_base = content_origin if scope == host else scope
        if password is not None:
            if password == "":
                raise MissingCredentials("empty external password")
            _validate_token_format(password)
            pw = password
            _, hdrs = self._content_current(content_base, cp.ContentCommand_Unlock(pw),
                                             cp.Result_Ok, send_grant=False)
            sc = _lower_headers(hdrs).get("set-cookie")
            if sc:
                for line in sc.split("\n"):
                    if "mgrant" in line.lower():
                        self._store_grant(scope, line)
                        break
                else:
                    self._store_grant(scope, sc)
        result, _ = self._content_current(content_base, cp.ContentCommand_GetManifest(),
                                          cp.Result_ArtifactManifest)
        manifest = cp.local(result.manifest)
        artifact_id = str(manifest.get("artifact_id") or first_label)
        if not ARTIFACT_ID_RE.match(artifact_id):
            raise ManureError("bad-envelope", "bad artifact id in manifest")
        if artifact_id != first_label:
            raise ManureError("bad-envelope", "artifact id does not match content URL")
        files = manifest.get("files", [])
        validate_fetch_manifest(files)
        self._check_fetch_bounds(files)
        _validate_ancestors_no_symlink(dest)
        _mkdir_p_nofollow(dest)
        _validate_ancestors_no_symlink(dest)
        try:
            if dest.is_symlink():
                raise InvalidPath("dest is a symlink")
        except OSError:
            raise InvalidPath("dest unreadable")
        staging_dir = self._choose_staging_dir(dest, artifact_id, files)
        for e in files:
            if e["kind"] == "dir":
                _mkdir_p_nofollow(dest / str(e["path"]))
        total = 0
        count = 0
        try:
            for e in files:
                if e["kind"] != "file":
                    continue
                rel = str(e["path"])
                final = dest / rel
                enc = "/".join(urllib.parse.quote(seg, safe="") for seg in rel.split("/"))
                url = content_base + f"/__manure/files/{enc}/content"
                self._ranged_download(url, final, int(e["size"]), str(e["sha256"]),
                                      grant_host=host, is_content=True,
                                      artifact_id=artifact_id, rel=rel, staging_dir=staging_dir)
                total += int(e["size"])
                count += 1
        except Exception:
            raise
        self._cleanup_staging_dir(staging_dir, artifact_id, files)
        return {"artifact_id": artifact_id, "dest": str(dest), "file_count": count, "total_bytes": total}

    @staticmethod
    def _check_fetch_bounds(files: list[dict[str, Any]]) -> None:
        total = 0
        for e in files:
            if e.get("kind") != "file":
                continue
            sz = e.get("size")
            if isinstance(sz, bool) or not isinstance(sz, int) or sz < 0:
                raise InvalidManifest("bad size")
            if sz > MAX_FILE_BYTES:
                raise ManureError("too-large", f"file too large: {e.get('path')}")
            total += sz
            if total > MAX_ARTIFACT_BYTES:
                raise ManureError("too-large", "artifact exceeds max_artifact_bytes")

    @staticmethod
    def _ensure_parent_no_symlink(final: Path) -> None:
        _validate_ancestors_no_symlink(final.parent)
        _mkdir_p_nofollow(final.parent)
        _validate_ancestors_no_symlink(final.parent)
        if final.parent.is_symlink():
            raise InvalidPath("symlink in dest path")

    @staticmethod
    def _refuse_symlink_final(final: Path) -> None:
        try:
            if final.is_symlink():
                raise InvalidPath(f"refusing to overwrite symlink: {final}")
        except OSError:
            raise InvalidPath(f"unreadable path: {final}")

    @staticmethod
    def _safe_mkdir(d: Path) -> None:
        _validate_ancestors_no_symlink(d.parent if str(d) != str(d.parent) else d)
        _mkdir_p_nofollow(d)
        try:
            if d.is_symlink():
                raise InvalidPath(f"symlink in path: {d}")
            if d.is_file():
                raise InvalidPath(f"file blocks directory: {d}")
        except OSError:
            raise InvalidPath(f"unreadable path: {d}")

    def _cleanup_staging_dir(self, staging_dir: Path | None,
                               artifact_id: str | None = None,
                               files: list[dict[str, Any]] | None = None) -> None:
        # B3: top level only (never descend into subdirectories), and only
        # binding-verified entries: a `*.part` goes away solely with a sibling
        # sidecar bound to this artifact; sidecars go away solely on matching
        # binding; `*.tmp` goes away solely with this process's PID suffix
        # (our own claim tmps). Anything else — including corrupt sidecars,
        # foreign bindings, and whole subdirectories — is preserved, as is a
        # non-empty namespace dir itself.
        # B4: parent fd retained for the whole cleanup; namespace opened
        # relative to it; final removal is descriptor-relative with identity
        # checks (never pathname rmdir). Swap AFTER acquisition BEFORE rmdir
        # fails closed with InvalidPath, preserving OUTSIDE (ZERO outside
        # reads: listing/unlinks go through retained fds only).
        if staging_dir is None:
            return
        if "/" in staging_dir.name or staging_dir.name in ("", ".", ".."):
            raise InvalidPath("staging changed")
        # Fail closed: the namespace existed when chosen; absence now means
        # tampering (e.g. an ancestor swap redirecting the open).
        try:
            parent_fd = _traverse_open(str(staging_dir.parent), directory=True)
        except InvalidPath:
            raise InvalidPath("staging changed")
        try:
            try:
                ns_fd = os.open(staging_dir.name,
                                os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW,
                                dir_fd=parent_fd)
            except OSError:
                raise InvalidPath("staging changed")
            try:
                try:
                    ns_st0 = os.fstat(ns_fd)
                except OSError:
                    raise InvalidPath("staging changed")
                if not stat.S_ISDIR(ns_st0.st_mode):
                    raise InvalidPath("staging changed")
                try:
                    names = os.listdir(ns_fd)
                except OSError:
                    return
                pid_tmp_suffix = f".{os.getpid()}.tmp"
                for nm in names:
                    if nm == ".manure-owner.json":
                        continue
                    try:
                        fst = os.stat(nm, dir_fd=ns_fd, follow_symlinks=False)
                    except OSError:
                        continue
                    if stat.S_ISDIR(fst.st_mode):
                        continue  # never descend unowned subdirectories
                    if not stat.S_ISREG(fst.st_mode):
                        continue
                    if nm.endswith(".tmp"):
                        # PID suffix alone is NOT ownership (B3): unlink solely a
                        # tmp whose persisted content binds it to this transfer.
                        if artifact_id is not None and nm.endswith(pid_tmp_suffix) \
                                and self._sidecar_bound(ns_fd, nm, artifact_id, files):
                            try:
                                os.unlink(nm, dir_fd=ns_fd)
                            except OSError:
                                pass
                        continue
                    if nm.endswith(".part.json"):
                        if self._sidecar_bound(ns_fd, nm, artifact_id, files):
                            try:
                                os.unlink(nm, dir_fd=ns_fd)
                            except OSError:
                                pass
                        continue
                    if nm.endswith(".part"):
                        if self._sidecar_bound(ns_fd, nm + ".json", artifact_id, files):
                            try:
                                os.unlink(nm, dir_fd=ns_fd)
                            except OSError:
                                pass
                        continue
                if artifact_id is not None:
                    try:
                        ofd = os.open(".manure-owner.json", os.O_RDONLY | os.O_NOFOLLOW,
                                      dir_fd=ns_fd)
                    except OSError:
                        ofd = None
                    if ofd is not None:
                        try:
                            raw = b""
                            while True:
                                blk = os.read(ofd, 65536)
                                if not blk:
                                    break
                                raw += blk
                            if json.loads(raw.decode("utf-8")).get("artifact_id") != artifact_id:
                                return
                        except (OSError, ValueError):
                            return
                        finally:
                            try:
                                os.close(ofd)
                            except OSError:
                                pass
                        try:
                            os.unlink(".manure-owner.json", dir_fd=ns_fd)
                        except OSError:
                            pass
                # Identity checks BEFORE descriptor-relative removal.
                try:
                    ns_st = os.fstat(ns_fd)
                    cur_st = os.stat(staging_dir.name, dir_fd=parent_fd,
                                      follow_symlinks=False)
                except OSError:
                    raise InvalidPath("staging changed")
                if (stat.S_ISLNK(cur_st.st_mode)
                        or not stat.S_ISDIR(cur_st.st_mode)
                        or (ns_st.st_dev, ns_st.st_ino) != (cur_st.st_dev, cur_st.st_ino)):
                    raise InvalidPath("staging changed")
                _verify_parent_pinned(parent_fd, staging_dir.parent)
                try:
                    os.rmdir(staging_dir.name, dir_fd=parent_fd)
                except OSError:
                    pass
            finally:
                try:
                    os.close(ns_fd)
                except OSError:
                    pass
        finally:
            try:
                os.close(parent_fd)
            except OSError:
                pass

    @staticmethod
    def _sidecar_bound(ns_fd: int, sidecar_rel: str, artifact_id: str | None,
                       files: list[dict[str, Any]] | None = None) -> bool:
        # Full per-file binding (B3): artifact match AND, when the manifest is
        # supplied, an entry with identical path/size/sha256. Artifact-only or
        # partial metadata never establishes ownership.
        if not artifact_id:
            return False
        try:
            cfd = os.open(sidecar_rel, os.O_RDONLY | os.O_NOFOLLOW, dir_fd=ns_fd)
        except OSError:
            return False
        try:
            raw = b""
            while True:
                blk = os.read(cfd, 65536)
                if not blk:
                    break
                raw += blk
                if len(raw) > 4096:
                    break
            bound = json.loads(raw.decode("utf-8"))
        except (OSError, ValueError):
            return False
        finally:
            try:
                os.close(cfd)
            except OSError:
                pass
        if not isinstance(bound, dict) or bound.get("artifact_id") != artifact_id:
            return False
        if files is None:
            # No manifest context: only the artifact binding is checkable.
            return True
        for e in files:
            if e.get("kind") != "file":
                continue
            if (str(e.get("path")) == str(bound.get("path"))
                    and e.get("size") == bound.get("size")
                    and str(e.get("sha256")) == str(bound.get("sha256"))):
                return True
        return False

    @staticmethod
    def _namespace_blocked(name: str, rels: set[str], dir_comps: set[str]) -> bool:
        if name in rels or name in dir_comps:
            return True
        for r in rels:
            if r == name or r.startswith(name + "/"):
                return True
        return False

    def _choose_staging_dir(self, dest: Path, artifact_id: str,
                              files: list[dict[str, Any]]) -> Path | None:
        """Exclusively-owned staging namespace (B3/B4).

        Returns None when no file payloads exist (empty manifests never create
        or delete anything). Otherwise allocates dest/.manure-stage-<aid12>[.N]
        with every candidate validated against all manifest rels, directory
        components, and prefix collisions. `dest` itself is held open through
        no-follow traversal for the whole allocation, and every candidate
        mkdir/stat/owner open is descriptor-relative to it: ancestor swaps
        after validation cannot redirect the namespace. A pre-existing
        directory is reused only when its `.manure-owner.json` binds it to
        this artifact; anything else is disambiguated, never adopted,
        replaced, or deleted.
        """
        if not any(e.get("kind") == "file" for e in files):
            return None
        rels = {str(e.get("path", "")) for e in files}
        dir_comps: set[str] = set()
        for r in rels:
            parts = r.split("/") if r else []
            for i in range(1, len(parts)):
                dir_comps.add("/".join(parts[:i]))
        base = f".manure-stage-{artifact_id[:12]}"
        try:
            dest_fd = _traverse_open(str(dest), directory=True)
        except InvalidPath:
            raise InvalidPath("symlink in dest path")
        try:
            counter = 0
            cand_name = base
            while True:
                if counter > 100:
                    raise InvalidPath("staging collision")
                if self._namespace_blocked(cand_name, rels, dir_comps):
                    counter += 1
                    cand_name = f"{base}.{counter}"
                    continue
                try:
                    os.mkdir(cand_name, 0o700, dir_fd=dest_fd)
                except FileExistsError:
                    pass
                except OSError:
                    raise InvalidPath("cannot claim staging namespace")
                else:
                    # Fresh directory: claim with an exclusive owner file.
                    claimed = False
                    try:
                        nfd = os.open(cand_name,
                                      os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW,
                                      dir_fd=dest_fd)
                    except OSError:
                        pass
                    else:
                        try:
                            owner_fd = os.open(".manure-owner.json",
                                               os.O_WRONLY | os.O_CREAT | os.O_EXCL | os.O_NOFOLLOW,
                                               0o600, dir_fd=nfd)
                            try:
                                payload = json.dumps({"artifact_id": artifact_id},
                                                     sort_keys=True).encode()
                                off = 0
                                while off < len(payload):
                                    off += os.write(owner_fd, payload[off:])
                                os.fsync(owner_fd)
                            finally:
                                try:
                                    os.close(owner_fd)
                                except OSError:
                                    pass
                            claimed = True
                        except OSError:
                            claimed = False
                        finally:
                            try:
                                os.close(nfd)
                            except OSError:
                                pass
                    # Re-verify the binding we just wrote.
                    if claimed and self._namespace_owned(dest_fd, cand_name, artifact_id):
                        return dest / cand_name
                    # Fresh dir we cannot bind: remove if still empty, move on.
                    try:
                        self._rmdir_at(dest_fd, cand_name)
                    except OSError:
                        pass
                    counter += 1
                    cand_name = f"{base}.{counter}"
                    continue
                # Pre-existing entry: stat without following, relative to dest.
                try:
                    st = os.stat(cand_name, dir_fd=dest_fd, follow_symlinks=False)
                except OSError:
                    raise InvalidPath("cannot claim staging namespace")
                if not stat.S_ISDIR(st.st_mode):
                    counter += 1
                    cand_name = f"{base}.{counter}"
                    continue
                if self._namespace_owned(dest_fd, cand_name, artifact_id):
                    return dest / cand_name
                counter += 1
                cand_name = f"{base}.{counter}"
        finally:
            try:
                os.close(dest_fd)
            except OSError:
                pass

    @staticmethod
    def _namespace_owned(dest_fd: int, cand_name: str, artifact_id: str) -> bool:
        try:
            nfd = os.open(cand_name, os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW,
                          dir_fd=dest_fd)
        except OSError:
            return False
        try:
            try:
                ofd = os.open(".manure-owner.json", os.O_RDONLY | os.O_NOFOLLOW,
                              dir_fd=nfd)
            except OSError:
                return False
            try:
                raw = b""
                while True:
                    blk = os.read(ofd, 65536)
                    if not blk:
                        break
                    raw += blk
                    if len(raw) > 4096:
                        break
                return json.loads(raw.decode("utf-8")).get("artifact_id") == artifact_id
            except (OSError, ValueError):
                return False
            finally:
                try:
                    os.close(ofd)
                except OSError:
                    pass
        finally:
            try:
                os.close(nfd)
            except OSError:
                pass

    @staticmethod
    def _rmdir_at(base_fd: int, name: str) -> None:
        os.rmdir(name, dir_fd=base_fd)

    def _staging_paths(self, staging_dir: Path, rel: str, sha: str) -> tuple[Path, Path]:
        """Bounded per-file staging/sidecar flat in the namespace (B3/B11).

        The filename is derived from the full rel + binding hash
        (`st-<pathhash16>-<sha8>.part`, well under NAME_MAX); the original
        rel is retained in the sidecar for the binding check. The namespace
        dir itself is disjoint from the manifest, so no staging path can
        equal a payload path, and lossy flattening collisions are impossible.
        Flat layout keeps every metadata open a single dir-fd-relative step.
        """
        digest = hashlib.sha256(f"{rel}\0{sha}".encode("utf-8")).hexdigest()[:16]
        base = f"st-{digest}-{sha[:8]}.part"
        staging = staging_dir / base
        sidecar = staging_dir / (base + ".json")
        return (staging, sidecar)

    @staticmethod
    def _parse_content_range(value: str | None, want_start: int, want_size: int) -> tuple[int, int, int]:
        if not value or not isinstance(value, str):
            raise ManureError("bad-envelope", "missing Content-Range")
        m = re.fullmatch(r"bytes (\d+)-(\d+)/(\d+)", value.strip())
        if not m:
            raise ManureError("bad-envelope", "bad Content-Range")
        s, e_incl, tot = int(m.group(1)), int(m.group(2)), int(m.group(3))
        if tot != want_size or s != want_start or not (0 <= s <= e_incl < tot):
            raise ManureError("bad-envelope", "Content-Range mismatch")
        return (s, e_incl + 1, tot)

    def _ranged_download(self, url: str, final: Path, size: int, sha: str,
                         grant_host: str | None, is_content: bool,
                         artifact_id: str = "", rel: str = "",
                         staging_dir: Path | None = None) -> None:
        if isinstance(size, bool) or not isinstance(size, int) or size < 0:
            raise InvalidManifest("bad size")
        if size > MAX_FILE_BYTES:
            raise ManureError("too-large", "file too large")
        if not isinstance(sha, str) or not SHA256_RE.match(sha):
            raise InvalidManifest("bad sha")
        if not artifact_id:
            artifact_id = "00000000"
        if not rel:
            rel = final.name
        if staging_dir is None:
            # Direct callers (unit tests): build an ephemeral namespace beside
            # the destination parent (still disjoint by construction below).
            staging_dir = final.parent / f".manure-stage-{artifact_id[:12]}"
            try:
                _mkdir_p_nofollow(staging_dir)
            except InvalidPath:
                raise
        # B4: descriptor-rooted classification+hash (no ancestor followed
        # after pin; swap fails closed, ZERO outside reads).
        if _existing_final_matches(final, size, sha):
            return
        staging, sidecar = self._staging_paths(staging_dir, rel, sha)
        # Namespace fd retained for every metadata/staging access below (B4).
        try:
            _ns_probe = _traverse_open(str(staging_dir), directory=True)
        except InvalidPath:
            _ns_probe = None
        if _ns_probe is None:
            raise InvalidPath("staging lost")
        ns_fd = _ns_probe
        ns_names = (staging.name, sidecar.name, sidecar.name + ".tmp")
        # Resume only demonstrably-owned staging (sidecar binding verified
        # through the namespace fd; B3/B4).
        start = 0
        owned = False
        try:
            staging_lstat = os.stat(staging.name, dir_fd=ns_fd, follow_symlinks=False)
            staging_exists = True
            staging_islink = stat.S_ISLNK(staging_lstat.st_mode)
        except OSError:
            staging_exists = False
            staging_islink = False
        if staging_exists and not staging_islink:
            try:
                try:
                    mfd = os.open(sidecar.name, os.O_RDONLY | os.O_NOFOLLOW, dir_fd=ns_fd)
                except OSError:
                    raise ValueError("no sidecar")
                try:
                    raw = b""
                    while True:
                        blk = os.read(mfd, 65536)
                        if not blk:
                            break
                        raw += blk
                    meta = json.loads(raw.decode("utf-8"))
                finally:
                    try:
                        os.close(mfd)
                    except OSError:
                        pass
                if (isinstance(meta, dict) and meta.get("artifact_id") == artifact_id
                        and meta.get("path") == rel and meta.get("size") == size
                        and meta.get("sha256") == sha):
                    owned = True
                    cur = staging_lstat.st_size
                    if cur > size:
                        os.unlink(staging.name, dir_fd=ns_fd)
                        try:
                            os.unlink(sidecar.name, dir_fd=ns_fd)
                        except OSError:
                            pass
                        owned = False
                    elif cur == size:
                        try:
                            self._install_staging(staging, sidecar, final, size, sha,
                                                  artifact_id, rel)
                            try:
                                os.close(ns_fd)
                            except OSError:
                                pass
                            return
                        except ManureError as e:
                            if e.code != "hash-mismatch":
                                raise
                            try:
                                os.unlink(staging.name, dir_fd=ns_fd)
                            except OSError:
                                pass
                            try:
                                os.unlink(sidecar.name, dir_fd=ns_fd)
                            except OSError:
                                pass
                            owned = False
                    else:
                        start = cur
            except (OSError, ValueError, InvalidPath, ManureError):
                owned = False
                start = 0
        elif staging_islink:
            raise InvalidPath("staging obstructed")
        self._ensure_parent_no_symlink(final)
        # Reuse the retained namespace fd (opened via traversal above): every
        # metadata open below is a single dir-fd-relative step (B4). Staging
        # names are flat (no slashes) by construction.
        if "/" in staging.name or "/" in sidecar.name:
            raise InvalidPath("staging lost")
        try:
            ns_st = os.fstat(ns_fd)
            if not stat.S_ISDIR(ns_st.st_mode):
                raise InvalidPath("staging lost")
        except OSError:
            raise InvalidPath("staging lost")
        staging_rel = staging.name
        sidecar_rel = sidecar.name
        # PID-unique tmp: stale tmps from crashed claims can never collide.
        tmp_rel = sidecar_rel + f".{os.getpid()}.tmp"
        if not owned:
            # Exclusively claim sidecar via tmp+rename inside namespace (B3).
            sidecar_payload = json.dumps({"artifact_id": artifact_id, "path": rel,
                                          "size": size, "sha256": sha}, sort_keys=True).encode()
            try:
                fd_tmp = os.open(tmp_rel,
                                 os.O_WRONLY | os.O_CREAT | os.O_EXCL | os.O_NOFOLLOW,
                                 0o600, dir_fd=ns_fd)
            except OSError:
                raise InvalidPath("cannot claim staging")
            try:
                view = memoryview(sidecar_payload)
                off0 = 0
                while off0 < len(view):
                    off0 += os.write(fd_tmp, view[off0:])
                os.fsync(fd_tmp)
            finally:
                try:
                    os.close(fd_tmp)
                except OSError:
                    pass
            # Atomic no-replace claim: link(2) fails EEXIST when the
            # destination exists (B3); rename would silently replace a
            # concurrently created entry, so it must not be used here.
            try:
                os.link(tmp_rel, sidecar_rel, src_dir_fd=ns_fd, dst_dir_fd=ns_fd)
            except FileExistsError:
                pass
            except OSError:
                raise InvalidPath("cannot claim staging")
            try:
                os.unlink(tmp_rel, dir_fd=ns_fd)
            except OSError:
                pass
            # Adopt the existing entry only after validating its binding.
            claimed = False
            try:
                ex = os.stat(sidecar_rel, dir_fd=ns_fd, follow_symlinks=False)
                if stat.S_ISLNK(ex.st_mode):
                    raise InvalidPath("staging obstructed")
                try:
                    efd = os.open(sidecar_rel, os.O_RDONLY | os.O_NOFOLLOW, dir_fd=ns_fd)
                except OSError:
                    raise InvalidPath("staging obstructed")
                try:
                    raw = b""
                    while True:
                        blk = os.read(efd, 65536)
                        if not blk:
                            break
                        raw += blk
                    meta = json.loads(raw.decode("utf-8"))
                except (OSError, ValueError):
                    meta = None
                finally:
                    try:
                        os.close(efd)
                    except OSError:
                        pass
                if isinstance(meta, dict) and meta.get("artifact_id") == artifact_id \
                        and meta.get("path") == rel and meta.get("size") == size \
                        and meta.get("sha256") == sha:
                    claimed = True
                else:
                    raise InvalidPath("cannot claim staging")
            except FileNotFoundError:
                raise InvalidPath("cannot claim staging")
            try:
                fd_claim = os.open(staging_rel,
                                   os.O_WRONLY | os.O_CREAT | os.O_EXCL | os.O_NOFOLLOW,
                                   0o600, dir_fd=ns_fd)
                os.close(fd_claim)
            except FileExistsError:
                raise InvalidPath("cannot claim staging")
            except OSError:
                raise InvalidPath("cannot claim staging")
            start = 0
        # Open staging via namespace fd; retain identity through download.
        try:
            wfd = os.open(staging_rel, os.O_WRONLY | os.O_NOFOLLOW, dir_fd=ns_fd)
        except OSError:
            try:
                os.close(ns_fd)
            except OSError:
                pass
            raise InvalidPath("staging lost")
        ns_owned = True  # ns_fd retained until download finally below
        try:
            try:
                wst = os.fstat(wfd)
            except OSError:
                raise InvalidPath("staging lost")
            if not stat.S_ISREG(wst.st_mode):
                raise InvalidPath("staging not regular")
            try:
                pst = os.stat(staging_rel, dir_fd=ns_fd, follow_symlinks=False)
            except OSError:
                raise InvalidPath("staging lost")
            if stat.S_ISLNK(pst.st_mode):
                raise InvalidPath("staging changed")
            if (wst.st_dev, wst.st_ino) != (pst.st_dev, pst.st_ino):
                raise InvalidPath("staging changed")
            try:
                cur_sz = os.lseek(wfd, 0, os.SEEK_END)
            except OSError:
                raise InvalidPath("staging lost")
            if cur_sz != start:
                raise InvalidPath("staging changed")
            off = start
            while off < size:
                end = min(off + FETCH_RANGE_BYTES - 1, size - 1)
                headers: dict[str, str] = {"Accept": "*/*"}
                use_range = not (off == 0 and size <= FETCH_RANGE_BYTES)
                if use_range:
                    headers["Range"] = f"bytes={off}-{end}"
                try:
                    status, hdrs, resp_body = self._request(
                        "GET", url, headers, None,
                        send_auth=(not is_content), send_grant=True, origin=None)
                except ManureError:
                    raise
                except Exception:
                    raise ManureError("unavailable", "network error")
                lh = _lower_headers(hdrs)
                if status == 206:
                    if not use_range:
                        raise ManureError("bad-envelope", "unexpected 206")
                    s, e_excl, tot = self._parse_content_range(lh.get("content-range"), off, size)
                    if len(resp_body) != (e_excl - s):
                        raise ManureError("bad-envelope", "range length mismatch")
                    if off + len(resp_body) > size:
                        raise ManureError("bad-envelope", "range overrun")
                    view = memoryview(resp_body)
                    written = 0
                    while written < len(view):
                        try:
                            n = os.write(wfd, view[written:])
                        except OSError:
                            raise InvalidPath("staging write failed")
                        written += n
                    off += len(resp_body)
                    if len(resp_body) == 0:
                        raise ManureError("bad-envelope", "empty range part")
                    continue
                if status == 200:
                    if use_range:
                        raise ManureError("bad-envelope", "server ignored Range")
                    if len(resp_body) != size:
                        raise ManureError("hash-mismatch", "size mismatch after fetch")
                    try:
                        os.ftruncate(wfd, 0)
                        os.lseek(wfd, 0, os.SEEK_SET)
                    except OSError:
                        raise InvalidPath("staging lost")
                    view = memoryview(resp_body)
                    written = 0
                    while written < len(view):
                        try:
                            n = os.write(wfd, view[written:])
                        except OSError:
                            raise InvalidPath("staging write failed")
                        written += n
                    off = size
                    break
                if status == 416:
                    raise ManureError("invalid-range", "range unsatisfiable",
                                      http_status=status)
                raise _error_from_body(status, hdrs, resp_body)
            try:
                os.fsync(wfd)
            except OSError:
                pass
            # Re-verify identity before install (fd vs path).
            try:
                wst2 = os.fstat(wfd)
                pst2 = os.stat(str(staging), follow_symlinks=False)
            except OSError:
                raise InvalidPath("staging lost")
            if (wst2.st_dev, wst2.st_ino) != (pst2.st_dev, pst2.st_ino):
                raise InvalidPath("staging changed")
            if pst2.st_size != size:
                raise ManureError("hash-mismatch", "size mismatch after fetch")
        finally:
            try:
                os.close(wfd)
            except OSError:
                pass
            try:
                os.close(ns_fd)
            except OSError:
                pass
        # B4: install through retained descriptors (hash+rename atomic w.r.t.
        # swaps); _install_staging re-verifies identity, size, and hash itself.
        self._install_staging(staging, sidecar, final, size, sha)

    def _install_staging(self, staging: Path, sidecar: Path, final: Path,
                           size: int, sha: str, artifact_id: str = "",
                           rel: str = "") -> None:
        """Install verified staging bytes with a preserved destination (B4).

        Destination parents and the staging namespace are acquired through
        no-follow traversal and retained. A pre-existing regular destination
        is first preserved via a hard link inside the owned staging namespace;
        the install renames descriptor-relatively, then proves the installed
        name is the verified regular inode (dev/ino equality with the still
        open staging descriptor). On any mismatch the swapped-in entry is
        removed and the preserved original is restored — a refused/failed
        install never loses the previous destination nor installs a symlink
        or unverified bytes.
        """
        self._ensure_parent_no_symlink(final)
        self._refuse_symlink_final(final)
        if final.is_dir():
            raise InvalidPath(f"path is a directory: {final}")
        try:
            staging_dir_fd = _traverse_open(str(staging.parent), directory=True)
        except InvalidPath:
            raise InvalidPath("staging lost")
        try:
            parent_fd = _traverse_open(str(final.parent), directory=True)
        except InvalidPath:
            try:
                os.close(staging_dir_fd)
            except OSError:
                pass
            raise InvalidPath("symlink in dest path")
        backup_rel: str | None = None
        backup_rec: tuple[int, int] | None = None
        backup_fd: int | None = None
        try:
            try:
                sfd = os.open(staging.name, os.O_RDONLY | os.O_NOFOLLOW,
                              dir_fd=staging_dir_fd)
            except OSError:
                raise InvalidPath("staging lost")
            try:
                sst = os.fstat(sfd)
                if not stat.S_ISREG(sst.st_mode):
                    raise InvalidPath("staging not regular")
                if sst.st_size != size:
                    raise ManureError("hash-mismatch", "size mismatch after fetch")
                try:
                    pst = os.stat(staging.name, dir_fd=staging_dir_fd,
                                  follow_symlinks=False)
                except OSError:
                    raise InvalidPath("staging lost")
                if (sst.st_dev, sst.st_ino) != (pst.st_dev, pst.st_ino):
                    raise InvalidPath("staging changed")
                if stat.S_ISLNK(pst.st_mode):
                    raise InvalidPath("staging changed")
                size2, sha2 = _hash_fd(sfd)
                if size2 != size or sha2 != sha:
                    raise ManureError("hash-mismatch", "sha mismatch after fetch")
                try:
                    pst2 = os.stat(staging.name, dir_fd=staging_dir_fd,
                                   follow_symlinks=False)
                except OSError:
                    raise InvalidPath("staging lost")
                if (sst.st_dev, sst.st_ino) != (pst2.st_dev, pst2.st_ino):
                    raise InvalidPath("staging changed")
                try:
                    # Establish identity from a retained descriptor before
                    # linking or renaming. Pinning only after link would leave
                    # an inode-reuse window during backup acquisition.
                    # Linux O_PATH pins identity without requiring read
                    # access. Platforms without O_PATH need read permission;
                    # NONBLOCK prevents a swapped FIFO from hanging fallback.
                    pin_flags = (os.O_PATH if hasattr(os, "O_PATH")
                                 else os.O_RDONLY | os.O_NONBLOCK)
                    try:
                        backup_fd = os.open(
                            final.name, pin_flags | os.O_NOFOLLOW,
                            dir_fd=parent_fd)
                    except FileNotFoundError:
                        raise
                    except OSError:
                        raise InvalidPath("cannot preserve destination")
                    dst = os.fstat(backup_fd)
                    if stat.S_ISLNK(dst.st_mode):
                        raise InvalidPath(f"refusing to overwrite symlink: {final}")
                    if stat.S_ISDIR(dst.st_mode):
                        raise InvalidPath(f"path is a directory: {final}")
                    if not stat.S_ISREG(dst.st_mode):
                        raise InvalidPath(f"destination not regular: {final}")
                    # Preserve the previous destination inside the owned
                    # namespace before the destructive rename. Allocation is
                    # atomic-no-replace over disambiguated names (B3): link(2)
                    # fails EEXIST on collision, so unrelated entries — even a
                    # same-PID backup name — are never unlinked or replaced.
                    # Only the allocated name is tracked and later unlinked.
                    backup_rel = None
                    _base_b = f".manure-backup-{os.getpid()}"
                    for _i in range(101):
                        _cand = _base_b if _i == 0 else f"{_base_b}.{_i}"
                        try:
                            os.link(final.name, _cand,
                                    src_dir_fd=parent_fd, dst_dir_fd=staging_dir_fd)
                        except FileExistsError:
                            continue
                        except OSError:
                            raise InvalidPath("cannot preserve destination")
                        backup_rel = _cand
                        break
                    if backup_rel is None:
                        raise InvalidPath("cannot preserve destination")
                    try:
                        bst = os.stat(backup_rel, dir_fd=staging_dir_fd,
                                      follow_symlinks=False)
                    except OSError:
                        raise InvalidPath("cannot preserve destination")
                    if (bst.st_dev, bst.st_ino) != (dst.st_dev, dst.st_ino):
                        # B3: never unlink an identity-mismatched backup — the
                        # entry at backup_rel is foreign (swapped post-link).
                        # Preserve its exact bytes/inode and fail closed.
                        raise InvalidPath("destination changed")
                    backup_rec = (dst.st_dev, dst.st_ino)
                except FileNotFoundError:
                    backup_rel = None
                try:
                    os.rename(staging.name, final.name,
                              src_dir_fd=staging_dir_fd, dst_dir_fd=parent_fd)
                except OSError:
                    raise InvalidPath("atomic install failed")

                def _restore() -> None:
                    if backup_rel is None or backup_rec is None:
                        try:
                            os.unlink(final.name, dir_fd=parent_fd)
                        except OSError:
                            pass
                        return
                    try:
                        os.unlink(final.name, dir_fd=parent_fd)
                    except OSError:
                        pass
                    try:
                        bst2 = os.stat(backup_rel, dir_fd=staging_dir_fd,
                                       follow_symlinks=False)
                    except OSError:
                        return
                    if (bst2.st_dev, bst2.st_ino) != backup_rec:
                        return
                    try:
                        os.link(backup_rel, final.name,
                                src_dir_fd=staging_dir_fd, dst_dir_fd=parent_fd)
                    except OSError:
                        pass

                try:
                    dst2 = os.stat(final.name, dir_fd=parent_fd, follow_symlinks=False)
                except OSError:
                    _restore()
                    raise InvalidPath("atomic install failed")
                if (stat.S_ISLNK(dst2.st_mode) or not stat.S_ISREG(dst2.st_mode)
                        or (dst2.st_dev, dst2.st_ino) != (sst.st_dev, sst.st_ino)):
                    _restore()
                    raise InvalidPath("staging changed")
            finally:
                try:
                    os.close(sfd)
                except OSError:
                    pass
            if backup_rel is not None and backup_rec is not None:
                # B3: inode-owned cleanup — unlink solely the backup we
                # allocated (dev/ino must still match the pinned preserved
                # destination). The retained fd prevents inode-number ABA;
                # this identity check is not an atomic stat/unlink operation.
                try:
                    bst_cleanup = os.stat(backup_rel, dir_fd=staging_dir_fd,
                                          follow_symlinks=False)
                except OSError:
                    pass
                else:
                    if ((bst_cleanup.st_dev, bst_cleanup.st_ino) == backup_rec
                            and stat.S_ISREG(bst_cleanup.st_mode)):
                        try:
                            os.unlink(backup_rel, dir_fd=staging_dir_fd)
                        except OSError:
                            pass
            try:
                cfd = os.open(sidecar.name, os.O_RDONLY | os.O_NOFOLLOW,
                              dir_fd=staging_dir_fd)
            except OSError:
                cfd = None
            if cfd is not None:
                try:
                    raw = b""
                    while True:
                        blk = os.read(cfd, 65536)
                        if not blk:
                            break
                        raw += blk
                    bound = json.loads(raw.decode("utf-8"))
                    matches = (isinstance(bound, dict)
                               and bound.get("artifact_id") == artifact_id
                               and bound.get("path") == rel
                               and bound.get("size") == size
                               and bound.get("sha256") == sha)
                except (OSError, ValueError):
                    matches = False
                finally:
                    try:
                        os.close(cfd)
                    except OSError:
                        pass
                if matches:
                    try:
                        os.unlink(sidecar.name, dir_fd=staging_dir_fd)
                    except OSError:
                        pass
            try:
                os.fsync(parent_fd)
            except OSError:
                pass
        finally:
            if backup_fd is not None:
                try:
                    os.close(backup_fd)
                except OSError:
                    pass
            try:
                os.close(parent_fd)
            except OSError:
                pass
            try:
                os.close(staging_dir_fd)
            except OSError:
                pass

    @staticmethod
    def _fsync_dir(d: Path) -> None:
        fd = os.open(str(d), os.O_RDONLY)
        try:
            os.fsync(fd)
        finally:
            os.close(fd)
