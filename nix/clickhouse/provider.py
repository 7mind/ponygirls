#!/usr/bin/env python3
"""The managed single-node ClickHouse: its state root, its server process and one database with one restricted user per
key. No adoption of an unmarked or foreign state root, no rotation of a password. Credentials never appear in argv,
output, the Nix store or a statement; a statement carries a salted hash at most.

  provider.py init MANIFEST                                   marks a new state root, refuses an unmarked or foreign one
  provider.py serve MANIFEST                                  init, then becomes the server on its written configuration
  provider.py provision MANIFEST KEY [--loaded-systemd-credential]

Every failure prints one line that names a fixed reason and exits 1.
"""
import errno
import hashlib
import http.client
import json
import os
from pathlib import Path
import pwd
import re
import secrets
import stat
import struct
import sys
import time
import urllib.error
import urllib.parse
import urllib.request

# The version line the engine's checks ran on (shared/clickhouse-runtime/README.md, "What a profile or a session of the
# server can change"). A state root is run by the line that marked it and by no other.
VERSION_LINE = '26.10'
MARKER = 'ponygirls-provider-v1'
MARKER_TEXT = 'clickhouse-' + VERSION_LINE + '\n'
ADMIN_SECRET = 'admin-password'
READY_SECONDS = 60
REQUEST_SECONDS = 30
IDENTIFIER = re.compile(r'[a-z_][a-z0-9_]{0,62}')
RESERVED_DATABASES = ('default', 'system', 'information_schema')
RESERVED_USERS = ('default',)
# What a key's user may do, and all of it: in its own database, create a table, write rows and read them; and the two
# table engines the storage engine's tables have. nix/clickhouse/README.md says which statement fails without each.
PRIVILEGES = ('SELECT', 'INSERT', 'CREATE TABLE')
TABLE_ENGINES = ('Join', 'MergeTree')
UNIT_PREFIX = 'ponygirls-clickhouse-database-'
CREDENTIAL = 'database-password'


class ProviderError(Exception):
    """Its text is a fixed reason: it never holds a value, a path or a statement."""


def decode_secret(raw):
    """A password travels in an HTTP header (X-ClickHouse-Key), which carries visible ASCII and nothing else reliably:
    a client sends other characters in an encoding of its own choice, or refuses them."""
    value = raw.removesuffix(b'\n')
    if not value or len(raw) > 4096 or any(byte < 0x21 or byte > 0x7e for byte in value):
        raise ProviderError('credential must be nonempty bounded single-line visible ASCII')
    return value.decode('ascii')


def place_whole(path, content):
    """`content` under the name `path`, whole or not at all, replacing nothing: written and synced beside its place
    under another name, then given its name, then the directory synced. A process that dies on the way leaves no
    file of that name, or the whole one; at most a file `.<name>.<random>` stays behind, which nothing reads. A file
    (or a dangling reference) that got the name meanwhile is kept."""
    temporary = path.with_name('.' + path.name + '.' + secrets.token_hex(8))
    fd = os.open(temporary, os.O_WRONLY | os.O_CREAT | os.O_EXCL | os.O_NOFOLLOW, 0o600)
    try:
        with os.fdopen(fd, 'wb') as out:
            out.write(content)
            out.flush()
            os.fsync(out.fileno())
        try:
            os.link(temporary, path)
        except FileExistsError:
            pass
    finally:
        os.unlink(temporary)
    directory = os.open(path.parent, os.O_DIRECTORY)
    try:
        os.fsync(directory)
    finally:
        os.close(directory)


def private_secret(path, create=False):
    path = Path(path)
    if create and not path.exists():
        path.parent.mkdir(parents=True, exist_ok=True, mode=0o700)
        place_whole(path, secrets.token_urlsafe(48).encode() + b'\n')
    # Explicit operator credential paths may be agenix-managed symlinks.
    # Validate the opened target, not the symlink inode.
    resolved = path.resolve(strict=True)
    if not stat.S_ISREG(resolved.stat().st_mode):
        raise ProviderError('credential must be a regular file')
    fd = os.open(resolved, os.O_RDONLY | os.O_NONBLOCK | os.O_NOFOLLOW)
    with os.fdopen(fd, 'rb') as inp:
        mode = os.fstat(inp.fileno())
        if not stat.S_ISREG(mode.st_mode) or mode.st_mode & 0o077:
            raise ProviderError('credential must be a private regular file')
        raw = inp.read(4097)
    return decode_secret(raw)


class CredentialFilesystem:
    """Narrow descriptor/metadata port; the production adapter never stages bytes."""
    open = staticmethod(os.open)
    close = staticmethod(os.close)
    fstat = staticmethod(os.fstat)
    stat = staticmethod(os.stat)
    getxattr = staticmethod(os.getxattr)
    read = staticmethod(os.read)
    euid = staticmethod(os.geteuid)
    egid = staticmethod(os.getegid)
    service_identity = staticmethod(pwd.getpwnam)


def exact_uid_acl(raw, uid, permissions):
    # Linux POSIX ACL xattr version2; exactly owner, one named user, empty base
    # group, matching mask, empty other. Never treat the mask as a group grant.
    expected = [(1, permissions, 0xffffffff), (2, permissions, uid),
                (4, 0, 0xffffffff), (16, permissions, 0xffffffff), (32, 0, 0xffffffff)]
    return (len(raw) == 44 and struct.unpack('<I', raw[:4])[0] == 2
            and list(struct.iter_unpack('<HHI', raw[4:])) == expected)


def absent_acl(fs, fd, name):
    try:
        fs.getxattr(fd, name)
    except OSError as error:
        return error.errno == errno.ENODATA
    return False


def loaded_systemd_secret(cfg, key, fs, environment):
    """ONLY the explicit NixOS provisioning context; ordinary files stay strict.

    The known systemd runtime root, the expected unit and name, root-protected directory descriptors and exact UID ACLs
    establish trust, not the caller's environment alone. The same reader as nix/postgres/provider.py has, for this
    provider's unit names and its own system user (the manifest's `owner`).
    """
    owner = cfg.get('owner')
    if not owner or not re.fullmatch(r'[A-Za-z0-9_-]+', key):
        raise ProviderError('unsupported systemd credential context')
    identity = fs.service_identity(owner)
    uid = fs.euid()
    if uid == 0 or uid != identity.pw_uid or fs.egid() != identity.pw_gid:
        raise ProviderError('unexpected systemd credential service identity')
    unit = UNIT_PREFIX + key + '.service'
    directory = '/run/credentials/' + unit
    if (environment.get('CREDENTIALS_DIRECTORY') != directory or
            environment.get('PONYGIRLS_PASSWORD_FILE') != directory + '/' + CREDENTIAL):
        raise ProviderError('unexpected systemd credential reference')
    descriptors = []

    def directory_fd(name, parent, unit_directory):
        flags = os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW | os.O_CLOEXEC
        before = fs.stat(name, dir_fd=parent, follow_symlinks=False)
        if not stat.S_ISDIR(before.st_mode):
            raise ProviderError('invalid protected credential ancestor')
        fd = fs.open(name, flags, dir_fd=parent)
        descriptors.append(fd)
        info = fs.fstat(fd)
        if ((before.st_dev, before.st_ino) != (info.st_dev, info.st_ino) or
                not stat.S_ISDIR(info.st_mode) or info.st_uid != 0 or info.st_gid != 0 or
                stat.S_IMODE(info.st_mode) & 0o022 or not absent_acl(fs, fd, 'system.posix_acl_default')):
            raise ProviderError('invalid protected credential ancestor')
        if unit_directory:
            if stat.S_IMODE(info.st_mode) != 0o550 or not exact_uid_acl(fs.getxattr(fd, 'system.posix_acl_access'), uid, 5):
                raise ProviderError('invalid systemd credential directory ACL')
        elif not absent_acl(fs, fd, 'system.posix_acl_access'):
            raise ProviderError('unexpected protected ancestor ACL')
        return fd
    try:
        root = directory_fd('/', None, False)
        run = directory_fd('run', root, False)
        credential_root = directory_fd('credentials', run, False)
        bound = directory_fd(unit, credential_root, True)
        before = fs.stat(CREDENTIAL, dir_fd=bound, follow_symlinks=False)
        if not stat.S_ISREG(before.st_mode):
            raise ProviderError('credential must be a regular file')
        fd = fs.open(CREDENTIAL, os.O_RDONLY | os.O_NONBLOCK | os.O_NOFOLLOW | os.O_CLOEXEC, dir_fd=bound)
        descriptors.append(fd)
        info = fs.fstat(fd)
        if ((before.st_dev, before.st_ino) != (info.st_dev, info.st_ino) or
                not stat.S_ISREG(info.st_mode) or info.st_uid != 0 or info.st_gid != 0 or
                stat.S_IMODE(info.st_mode) != 0o440 or
                not absent_acl(fs, fd, 'system.posix_acl_default') or
                not exact_uid_acl(fs.getxattr(fd, 'system.posix_acl_access'), uid, 4)):
            raise ProviderError('invalid systemd credential file ACL')
        raw = bytearray()
        while len(raw) < 4097:
            chunk = fs.read(fd, 4097 - len(raw))
            if not chunk:
                break
            raw.extend(chunk)
        return decode_secret(bytes(raw))
    finally:
        for fd in reversed(descriptors):
            fs.close(fd)


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, *arguments, **named):
        return None


class Server:
    """The server's HTTP interface on loopback, asked directly: no proxy of the environment, no redirect. A password
    travels in a header of the request, never in its address."""
    def __init__(self, cfg):
        self.base = 'http://127.0.0.1:' + str(int(cfg['port']))
        self.opener = urllib.request.build_opener(urllib.request.ProxyHandler({}), NoRedirect())

    def answers(self):
        """True when the server answers its unauthenticated ping: no credential is sent while it is awaited."""
        try:
            with self.opener.open(self.base + '/ping', timeout=2) as answer:
                return answer.status == 200 and answer.read(16).strip() == b'Ok.'
        except (urllib.error.URLError, OSError, http.client.HTTPException):
            return False

    def ask(self, user, password, statement, database=None):
        """(True, the answer's text) for a statement that ran; (False, the server's exception code, or None when there
        was no answer of the server's) otherwise. What the server said beyond its code is dropped: it can hold the
        statement."""
        query = urllib.parse.urlencode({'database': database} if database else {})
        request = urllib.request.Request(self.base + '/?' + query, data=statement.encode(), method='POST',
            headers={'X-ClickHouse-User': user, 'X-ClickHouse-Key': password})
        try:
            with self.opener.open(request, timeout=REQUEST_SECONDS) as answer:
                body = answer.read(1 << 20).decode('utf-8', errors='replace')
                code = answer.headers.get('X-ClickHouse-Exception-Code')
                return (False, code) if answer.status != 200 or code else (True, body)
        except urllib.error.HTTPError as refusal:
            return False, refusal.headers.get('X-ClickHouse-Exception-Code')
        except (urllib.error.URLError, OSError, http.client.HTTPException):
            return False, None


class Administrator:
    """The provider's own account: defined by the written configuration, reachable on loopback, with the secret of the
    state root."""
    def __init__(self, cfg, server, secret):
        self.user, self.server, self.secret = cfg['adminUser'], server, secret

    def run(self, statement):
        done, answer = self.server.ask(self.user, self.secret, statement)
        if not done:
            # The server's error can contain the statement. Never print.
            raise ProviderError('database provisioning command failed (details suppressed)')
        return answer.strip()


def marker_text(cfg):
    if cfg['versionLine'] != VERSION_LINE:
        raise ProviderError('server version line is not the one this provider was checked with')
    return MARKER_TEXT


def initialize(cfg):
    expected = marker_text(cfg)
    root = Path(cfg['stateDirectory'])
    root.mkdir(parents=True, exist_ok=True, mode=0o700)
    if root.is_symlink() or root.stat().st_mode & 0o077:
        raise ProviderError('state root must be private and not a symlink')
    data = root / 'data'
    marker = root / MARKER
    if data.exists() and not marker.exists():
        raise ProviderError('refusing adoption of an unmarked state root')
    if not marker.exists():
        # The marker precedes everything the server writes, and it exists whole or not at all: a start that died
        # anywhere on the way leaves a root that the next start marks or completes, never unmarked data and never a
        # marker it would itself refuse.
        place_whole(marker, expected.encode())
    if marker.read_text() != expected:
        raise ProviderError('unknown state root ownership marker')
    data.mkdir(mode=0o700, exist_ok=True)
    # The administrator exists only in the written configuration, by this secret's hash: nothing in the data refers to
    # it, so a missing file is a new secret and not a rotation of anything stored.
    private_secret(root / ADMIN_SECRET, create=True)


def serve(cfg):
    initialize(cfg)
    secret = private_secret(Path(cfg['stateDirectory']) / ADMIN_SECRET)
    environment = dict(os.environ)
    # The hash, not the secret: the configuration reads it from the server's environment.
    environment[cfg['adminHashVariable']] = hashlib.sha256(secret.encode()).hexdigest()
    # The server is the unit's main process: no watchdog process before it (systemd's notification comes from it).
    environment['CLICKHOUSE_WATCHDOG_ENABLE'] = '0'
    os.chdir(cfg['stateDirectory'])
    os.execve(cfg['server'], [cfg['server'], 'server', '--config-file=' + cfg['configuration']], environment)


def identifier(value, reserved):
    if not isinstance(value, str) or not IDENTIFIER.fullmatch(value) or value in reserved:
        raise ProviderError('database and user names must be plain unreserved identifiers')
    return value


def grants(name, user):
    """The statement that makes these the user's privileges and removes every other one, at once."""
    privileges = ', '.join(PRIVILEGES) + ' ON `' + name + '`.*'
    engines = ', '.join('TABLE ENGINE ON ' + engine for engine in TABLE_ENGINES)
    return 'GRANT ' + privileges + ', ' + engines + ' TO `' + user + '` WITH REPLACE OPTION'


def shown_grants(name, user):
    """What `SHOW GRANTS` answers for exactly those privileges (26.10)."""
    return sorted(['GRANT ' + ', '.join(PRIVILEGES) + ' ON ' + name + '.* TO ' + user] +
        ['GRANT TABLE ENGINE ON ' + engine + ' TO ' + user for engine in TABLE_ENGINES])


def conforms(name, user):
    """One row, 1 when the key is as this provider leaves it and nothing of what the storage engine must not find is
    there: the database is a plain one; the user is this provider's kind (a salted SHA-256 of its password, from this
    host only, stored in the state root), holds no role, and no settings profile, setting or constraint is bound to it,
    from its own side (`ALTER USER … SETTINGS`) or from a profile's (`CREATE SETTINGS PROFILE … TO` it or `TO ALL`);
    no quota applies to it; no row policy names a table of its database; the default profile is empty."""
    return f'''SELECT
 (SELECT count() FROM system.databases WHERE name = '{name}' AND engine = 'Atomic') = 1
 AND (SELECT count() FROM system.users WHERE name = '{user}' AND storage = 'local_directory'
   AND auth_type = ['sha256_password'] AND host_names = ['localhost'] AND empty(host_ip)
   AND empty(host_names_regexp) AND empty(host_names_like)) = 1
 AND (SELECT count() FROM system.role_grants WHERE user_name = '{user}') = 0
 AND (SELECT count() FROM system.settings_profile_elements WHERE user_name = '{user}' OR profile_name = 'default') = 0
 AND (SELECT count() FROM system.settings_profiles WHERE (apply_to_all AND NOT has(apply_to_except, '{user}')) OR has(apply_to_list, '{user}')) = 0
 AND (SELECT count() FROM system.quotas WHERE (apply_to_all AND NOT has(apply_to_except, '{user}')) OR has(apply_to_list, '{user}')) = 0
 AND (SELECT count() FROM system.row_policies WHERE database = '{name}') = 0'''


# Asked as the key's user itself, without a setting of the request's own: 0 settings changed, 0 constrained.
PLAIN_SETTINGS = 'SELECT countIf(changed), countIf(readonly OR min IS NOT NULL OR max IS NOT NULL) FROM system.settings FORMAT TSV'


def plain_settings(server, user, password):
    """True when the user's statements run under the server's defaults and nothing else: the user's own view of
    its settings shows none changed and none constrained, by whatever way one could have reached it (the user, a
    profile bound to it or to all, a role, the default profile). `conforms` names the ways this provider knows; this
    is what they, and any it does not know, would have done."""
    done, answer = server.ask(user, password, PLAIN_SETTINGS)
    return done and answer.strip() == '0\t0'


def provision(cfg, key, loaded_credential):
    marker_text(cfg)
    d = cfg['databases'][key]
    name, user = identifier(d['name'], RESERVED_DATABASES), identifier(d['user'], RESERVED_USERS + (cfg['adminUser'],))
    if loaded_credential and d['createPassword']:
        raise ProviderError('loaded credentials cannot create password files')
    password = loaded_systemd_secret(cfg, key, CredentialFilesystem(), os.environ) if loaded_credential else private_secret(os.environ.get('PONYGIRLS_PASSWORD_FILE', d['passwordFile']), d['createPassword'])
    secret = private_secret(Path(cfg['stateDirectory']) / ADMIN_SECRET)
    server = Server(cfg)
    deadline = time.monotonic() + READY_SECONDS
    while not server.answers():
        if time.monotonic() >= deadline:
            raise ProviderError('database readiness deadline exceeded')
        time.sleep(1)
    administrator = Administrator(cfg, server, secret)
    if not administrator.run('SELECT version()').startswith(VERSION_LINE + '.'):
        raise ProviderError('server version line is not the one this provider was checked with')
    administrator.run(f'CREATE DATABASE IF NOT EXISTS `{name}` ENGINE = Atomic')
    if administrator.run(f"SELECT count() FROM system.users WHERE name = '{user}'") == '0':
        # Only a missing user gets a password. An existing one keeps the hash it has: no statement here changes it.
        salt = secrets.token_hex(32)
        digest = hashlib.sha256((password + salt).encode()).hexdigest()
        administrator.run(f"CREATE USER IF NOT EXISTS `{user}` IDENTIFIED WITH sha256_hash BY '{digest}' SALT '{salt}' HOST LOCAL")
    # What is this provider's to decide is set again each time, each by one statement: from where the user may come,
    # and its privileges. What somebody else added (a role, a setting, a quota, a row policy) is not removed here: it
    # is refused below, and whoever added it removes it.
    administrator.run(f'ALTER USER `{user}` HOST LOCAL')
    administrator.run(grants(name, user))
    if (administrator.run(conforms(name, user)) != '1'
            or sorted(administrator.run(f'SHOW GRANTS FOR `{user}`').splitlines()) != shown_grants(name, user)):
        raise ProviderError('provisioned database or user is not as this provider leaves them')
    # Authenticate with the supplied file, detecting an accidental replacement
    # without rotating the existing user. No password in argv or diagnostics.
    done, answer = server.ask(user, password, 'SELECT currentUser()', name)
    if not done or answer.strip() != user:
        raise ProviderError('runtime authentication failed; existing user password was NOT rotated')
    if not plain_settings(server, user, password):
        raise ProviderError('provisioned database or user is not as this provider leaves them')


def main():
    os.umask(0o077)
    command, manifest, *args = sys.argv[1:]
    cfg = json.loads(Path(manifest).read_text())
    if command == 'init' and not args:
        initialize(cfg)
    elif command == 'serve' and not args:
        serve(cfg)
    elif command == 'provision':
        if len(args) not in (1, 2) or (len(args) == 2 and args[1] != '--loaded-systemd-credential'):
            raise ProviderError('unknown provisioning credential policy')
        provision(cfg, args[0], len(args) == 2)
    else:
        raise ProviderError('unknown provider command')


if __name__ == '__main__':
    try:
        main()
    except ProviderError as failure:
        print(f'shared ClickHouse provider failed: {failure}; no credentials or SQL logged', file=sys.stderr)
        sys.exit(1)
    except (OSError, ValueError, RuntimeError, KeyError):
        print('shared ClickHouse provider failed; no credentials or SQL logged', file=sys.stderr)
        sys.exit(1)
