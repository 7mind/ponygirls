#!/usr/bin/env python3
"""Blabber's credential provisioning and checks, the prerequisite of its migrate and serve units (design 4.10).

The operator is a person without a token: its password is generated once (64 hexadecimal characters, never the form
of a token) with its PBKDF2 hash, unless an explicit hash file is named. The agent token, when named, is copied with
its digest; a changed source is refused, never rotated. Every credential file is judged by the file actually opened,
as nix/lib/runtime-token.sh judges a token file: a regular file whose resolved location is outside the Nix store
(/nix/store, and NIX_STORE_DIR when set), opened without blocking and read to a bound. Nothing is written before every
input is valid. The shared helper (nix/hm/agentic-services-credentials.py) provides the file primitives.
"""
import argparse
import hashlib
import importlib.util
import os
from pathlib import Path
import re
import secrets
import stat
import sys

TOKEN_BYTES = 43
# A 32-byte base64url token has two zero padding bits in its last sextet (nix/lib/runtime-token.sh).
TOKEN_PATTERN = r"[A-Za-z0-9_-]{42}[AEIMQUYcgkosw048]"
DIGEST_PATTERN = r"[0-9a-f]{64}"
PASSWORD_BYTES = 32
PASSWORD_PATTERN = r"[0-9a-f]{64}"
DEFAULT_STORE = "/nix/store"


class Refused(RuntimeError):
    pass


def load_shared(path: Path):
    spec = importlib.util.spec_from_file_location("agentic_services_credentials", path)
    if spec is None or spec.loader is None:
        raise Refused("shared credential helper cannot be loaded")
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


def stores() -> list[str]:
    roots = []
    for root in (DEFAULT_STORE, os.environ.get("NIX_STORE_DIR", "")):
        if root:
            roots.append(os.path.realpath(root))
    return roots


def in_store(location: str) -> bool:
    return any(location == root or location.startswith(root + "/") for root in stores())


def open_runtime_file(name: str, path: Path) -> int:
    """A descriptor of the regular file `path` leads to, outside the store; the caller closes it."""
    try:
        fd = os.open(path, os.O_RDONLY | os.O_NONBLOCK | os.O_CLOEXEC | os.O_NOCTTY)
    except OSError:
        raise Refused(f"{name}: credential file not readable") from None
    try:
        if not stat.S_ISREG(os.fstat(fd).st_mode):
            raise Refused(f"{name}: credential file is not a regular file")
        location = os.readlink(f"/proc/self/fd/{fd}")
        if in_store(location):
            raise Refused(f"{name}: credential file resolves into the Nix store")
        return fd
    except BaseException:
        os.close(fd)
        raise


def read_bounded(name: str, path: Path, bound: int) -> bytes:
    fd = open_runtime_file(name, path)
    try:
        return os.read(fd, bound + 1)
    finally:
        os.close(fd)


def read_agent_token(path: Path) -> str:
    raw = read_bounded("agentTokenFile", path, TOKEN_BYTES + 1)
    if len(raw) == TOKEN_BYTES + 1 and raw.endswith(b"\n"):
        raw = raw[:-1]
    try:
        token = raw.decode("ascii")
    except UnicodeDecodeError:
        raise Refused("agentTokenFile: invalid token file bytes") from None
    if re.fullmatch(TOKEN_PATTERN, token) is None:
        raise Refused("agentTokenFile: token file must hold one canonical 43-character token and at most one final LF")
    return token


def check_operator_hash(shared, path: Path) -> None:
    raw = read_bounded("operator.passwordHashFile", path, shared.MAX_CREDENTIAL_FILE_BYTES)
    try:
        shared.password_hash_parts(raw.removesuffix(b"\n").decode("ascii"))
    except (UnicodeDecodeError, ValueError):
        raise Refused("operator.passwordHashFile: invalid operator password hash") from None


def provision(shared, directory: Path, agent_file: Path | None, operator_hash_file: Path | None,
              accounts_key: bool, checks: list[tuple[str, Path]]) -> None:
    # Every input first: a refusal leaves the credentials directory as it was.
    for name, path in checks:
        os.close(open_runtime_file(name, path))
    agent_token = read_agent_token(agent_file) if agent_file is not None else None
    if operator_hash_file is not None:
        check_operator_hash(shared, operator_hash_file)
    directory.mkdir(mode=0o700, parents=True, exist_ok=True)
    metadata = directory.lstat()
    if not stat.S_ISDIR(metadata.st_mode) or metadata.st_uid != os.getuid():
        raise Refused("credential directory must be a directory owned by this user")
    directory.chmod(0o700)
    if agent_token is not None:
        stored = shared.ensure(directory, "blabber-agent.token", TOKEN_PATTERN, lambda: agent_token)
        if stored != agent_token:
            raise Refused("agent token source mismatch: blabber; refusing rotation")
        digest = hashlib.sha256(agent_token.encode()).hexdigest()
        if shared.ensure(directory, "blabber-agent.sha256", DIGEST_PATTERN, lambda: digest) != digest:
            raise Refused("credential digest mismatch: blabber-agent")
    if operator_hash_file is None:
        password = shared.ensure(directory, "blabber-operator.password", PASSWORD_PATTERN,
                                 lambda: secrets.token_hex(PASSWORD_BYTES))
        encoded = shared.ensure(directory, "blabber-operator.pbkdf2", shared.PBKDF2_PATTERN,
                                lambda: shared.password_hash(password))
        try:
            rounds, salt, key = shared.password_hash_parts(encoded)
        except ValueError:
            raise Refused("invalid credential encoding: blabber-operator.pbkdf2") from None
        derived = hashlib.pbkdf2_hmac("sha256", password.encode(), salt, rounds, dklen=shared.PBKDF2_KEY_BYTES)
        if not secrets.compare_digest(derived, key):
            raise Refused("operator password hash mismatch: blabber; refusing rotation")
    if accounts_key:
        shared.provision_accounts_key(directory, "blabber")


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("shared_helper", type=Path)
    parser.add_argument("directory", type=Path)
    parser.add_argument("--agent-file", type=Path)
    parser.add_argument("--operator-password-hash-file", type=Path)
    parser.add_argument("--accounts-key", action="store_true")
    parser.add_argument("--check", nargs=2, action="append", default=[], metavar=("NAME", "PATH"),
                        help="a credential file the server reads: a regular file outside the Nix store")
    args = parser.parse_args()
    shared = load_shared(args.shared_helper)
    try:
        provision(shared, args.directory, args.agent_file, args.operator_password_hash_file, args.accounts_key,
                  [(name, Path(path)) for name, path in args.check])
    except Refused as refusal:
        print(f"blabber credentials: {refusal}", file=sys.stderr)
        return 1
    except RuntimeError as failure:
        # The shared primitives' refusals (an invalid or foreign credential file) name the file, never its content.
        print(f"blabber credentials: {failure}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
