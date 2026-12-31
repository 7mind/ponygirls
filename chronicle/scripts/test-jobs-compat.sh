#!/usr/bin/env bash
# Job operations for tokens (R-f), an older CLI against this tree's server, on demand. Base = main dca197e2 (before
# R-f), its CLI alone. On one owned database the tree server runs serve-standby, the owner opted in:
#   tokens with OperateJobs (configured and issued), a WS-minted typed token with its receipt, a token RetryJob receipt;
#   base CLI × tree server: JSON login refused. Without X-Account-Scopes the UEBA settings still show typed scopes only;
#   tree CLI × tree server: tokens list/mint/revoke (the scoped and an unrelated token), whoami --auth bearer with
#     a scoped token (typed scopes only);
#   the tree server started again, this release alone: with a configuration that lacks OperateJobs for the configured
#     token it refuses that token's PreviewRetryFailed over /api/jobs/v1 (403 with the pinned body), and a scoped token
#     that this tree's CLI revoked before the restart is listed revoked and refused (jobs --auth bearer exits 3); with
#     OperateJobs configured again it answers that preview 200.
# The script went on to a rollback rehearsal with that release's server: its refusals, down-035 and down-034, the base
# server on the same database, and the tree server after it. That half is retired: it could not run since 2026-12-04
# (that server refuses a configuration written from this tree's example), and no release before migration 035 is one to
# go back to. What its last block asserted of the tree server alone is the block above (the revocation was the base
# server's there). scripts/test-rollback-rehearsal.sh, which began as that half, is the rehearsal against the release
# deployed before this one; cli/test/cli.test.ts holds the tree CLI's old-server text.
# From the repository root:
#
#   CHRONICLE_SERVER="$(nix build --no-link --print-out-paths .#chronicle.nativeArtifact)/libexec/chronicle-server" \
#   CHRONICLE_CLI="$(nix build --no-link --print-out-paths .#chronicle-cli)/bin/chronicle" \
#   BASE_CLI="$(nix build --no-link --print-out-paths "git+file://$PWD?rev=dca197e25268990242b036c1f39941798717eba0#chronicle-cli")/bin/chronicle" \
#   "$(nix build --no-link --print-out-paths .#service-test-fixture-tools)/bin/with-service-postgres" \
#     bash chronicle/scripts/test-jobs-compat.sh
#
# Synthetic home, session and credentials in a private temporary directory; each server is stopped on exit.
set -euo pipefail
: "${CHRONICLE_SERVER:?set CHRONICLE_SERVER to the server executable built from this tree}"
: "${CHRONICLE_CLI:?set CHRONICLE_CLI to the chronicle CLI built from this tree}"
: "${BASE_CLI:?set BASE_CLI to the chronicle CLI built from dca197e2}"
: "${PONYGIRLS_OWNED_FIXTURE_ROOT:?run via the owned with-service-postgres wrapper}"
cd "$(dirname "$0")/../.."
exec python3 -c "$(cat <<'PY'
import hashlib, json, os, secrets, signal, socket, subprocess, tempfile, time, urllib.error, urllib.request, uuid
from contextlib import closing
from pathlib import Path
from scripts.ueba_fixture import MEDIA_TYPE, UebaFixture

TREE_SERVER, TREE_CLI = Path(os.environ['CHRONICLE_SERVER']).resolve(strict=True), Path(os.environ['CHRONICLE_CLI']).resolve(strict=True)
BASE_CLI = Path(os.environ['BASE_CLI']).resolve(strict=True)
OWNED = Path(os.environ['PONYGIRLS_OWNED_FIXTURE_ROOT']).resolve(strict=True)
assert (OWNED / '.owned-test-only').read_text() == 'ponygirls-owned-test-v1\n'
DATABASE = json.loads(os.environ['PONYGIRLS_TEST_DATABASE_CHRONICLE'])
assert Path(DATABASE['passwordFile']).resolve(strict=True).is_relative_to(OWNED)
EXIT_AUTH, EXIT_PROTOCOL = 3, 6
PINNED = {'code': 'forbidden', 'message': 'browser session required'}
READY_SECONDS = 60
checks = []


def check(label, condition, detail=''):
    if not condition:
        raise AssertionError(f'{label}: {detail}')
    checks.append(label)
    print('ok -', label, flush=True)


def ingest_request():
    records = [{'type': 'session', 'version': 3, 'id': 'jobs-compat', 'timestamp': '2026-11-23T00:00:00.000Z'},
               {'type': 'message', 'id': 'jobs-compat-1', 'parentId': 'jobs-compat', 'timestamp': '2026-11-23T00:00:01.000Z',
                'message': {'role': 'user', 'content': [{'type': 'text', 'text': 'synthetic job operations'}]}}]
    content = ''.join(json.dumps(r, separators=(',', ':')) + '\n' for r in records)
    sha = hashlib.sha256(content.encode()).hexdigest()
    return dict(requestId=str(uuid.uuid4()), source=dict(collectorNamespace='jobs-compat', discoveryRootId='jobs-compat', format='Pi', producerSessionId='jobs-compat', subagentId=None),
                expectedRevision=0, digest=sha, completion='Quiescent', redacted=False,
                metadata=dict(title='jobs-compat', project=None, workdir=None, gitRemote=None, gitBranch=None, gitCommit=None, producer='jobs-compat', model=None, startedAt=None, endedAt=None, tags=[]),
                messages=[dict(id='jobs-compat-1', parentId=None, role='user', text='synthetic job operations', timestamp='2026-11-23T00:00:01.000Z', recordIndex=1)],
                files=[dict(path='jobs-compat.jsonl', sha256=sha, content=content)])


class Server:
    def __init__(self, root, label, binary, config, env):
        self.label = label
        self.log = (root / f'{label}.log').open('x')
        self.process = subprocess.Popen([str(binary), 'serve-standby', str(config)], env=env, stdin=subprocess.DEVNULL, stdout=self.log,
                                        stderr=subprocess.STDOUT, start_new_session=True)
        try:
            self.ready(json.loads(config.read_text())['allowedOrigin'])
        except BaseException:
            self.stop()
            raise

    def ready(self, origin):
        probe = urllib.request.Request(origin + '/api/versions', headers={'Accept': MEDIA_TYPE})
        deadline = time.monotonic() + READY_SECONDS
        while True:
            assert self.process.poll() is None, f'the {self.label} server exited during start'
            try:
                with urllib.request.urlopen(probe, timeout=1) as response:
                    if response.status == 200:
                        assert response.headers.get_all('Content-Type') == [MEDIA_TYPE]
                        return
            except OSError:
                pass
            assert time.monotonic() < deadline, f'{self.label} server readiness'
            time.sleep(0.1)

    def stop(self):
        if self.process.poll() is None:
            os.killpg(self.process.pid, signal.SIGTERM)
            try:
                self.process.wait(timeout=20)
            except subprocess.TimeoutExpired:
                os.killpg(self.process.pid, signal.SIGKILL)
                self.process.wait(timeout=5)
        self.log.close()


def post(wire, origin, path, token, body):
    name = {'/api/ingest': 'IngestRequest', '/api/jobs/v1': 'ClientEnvelope'}[path]
    request = urllib.request.Request(origin + path, method='POST', data=wire.encode('chronicle', name, body),
                                     headers={'Authorization': f'Bearer {token}', 'Content-Type': MEDIA_TYPE, 'Accept': MEDIA_TYPE})
    try:
        response = urllib.request.urlopen(request, timeout=30)
    except urllib.error.HTTPError as failure:
        response = failure
    with response:
        assert response.headers.get_all('Content-Type') == [MEDIA_TYPE]
        return response.status, response.read(8192)


def typed_settings(wire, origin, password):
    """The current CLI always opts into all scopes. Exercise the no-header account view independently."""
    browser = urllib.request.build_opener(urllib.request.ProxyHandler({}), urllib.request.HTTPCookieProcessor())
    headers = {'Origin': origin, 'Accept': MEDIA_TYPE}
    body = wire.encode('account', 'POST /api/account/v1/login', dict(login='alice', password=password))
    login = urllib.request.Request(origin + '/api/account/v1/login', data=body, headers={**headers, 'Content-Type': MEDIA_TYPE})
    with browser.open(login, timeout=30) as response:
        assert response.status == 200 and response.headers.get_all('Content-Type') == [MEDIA_TYPE]
        user = wire.decode('account', 'POST /api/account/v1/login 200', response.read(8192))['user']
    with browser.open(urllib.request.Request(origin + '/api/account/v1', headers=headers), timeout=30) as response:
        assert response.status == 200 and response.headers.get_all('Content-Type') == [MEDIA_TYPE]
        settings = wire.decode('account', 'GET /api/account/v1 200', response.read(16 * 1024 * 1024 + 1))
        assert settings['user'] == user and user['id'] == 'alice'
        return settings


def main():
    os.umask(0o077)
    with tempfile.TemporaryDirectory(prefix='chronicle-jobs-compat-') as temporary, closing(UebaFixture()) as wire:
        root = Path(temporary)
        env = {k: v for k, v in os.environ.items() if not k.startswith('CHRONICLE_') and k not in ('NODE_OPTIONS', 'NODE_PATH')}
        env.update(HOME=str(root / 'home'))
        (root / 'home').mkdir()
        password = 'synthetic-jobs-compat'
        (root / 'password').write_text(password + '\n')
        (root / 'password-hash').write_text(subprocess.run([str(TREE_SERVER), 'password-hash'], input=password + '\n', text=True,
                                                            capture_output=True, check=True, timeout=30).stdout)
        (root / 'empty-credential').write_text('')
        secret = {}
        for name in ('ingest', 'operator'):
            secret[name] = secrets.token_urlsafe(32)
            (root / f'{name}-token').write_text(secret[name] + '\n')
        ingest_id, operator_id = str(uuid.uuid4()), str(uuid.uuid4())

        def config(label, operator_scopes):
            with socket.socket() as candidate:
                candidate.bind(('127.0.0.1', 0))
                port = candidate.getsockname()[1]
            value = json.loads(Path('chronicle/config.example.json').read_text())
            value.update(listenPort=port, allowedOrigin=f'http://127.0.0.1:{port}', secureCookies=False, allowInsecureHttp=False,
                         jdbcUrl=DATABASE['jdbcUrl'], databaseUser=DATABASE['user'], databasePasswordFile=DATABASE['passwordFile'], databaseLimits=DATABASE['limits'],
                         users=[dict(id='alice', login='alice', passwordHashFile=str(root / 'password-hash'), enabled=True)],
                         staticTokens=[dict(id=ingest_id, userId='alice', name='jobs-compat-ingest', scopes=['Ingest'], tokenFile=str(root / 'ingest-token')),
                                       dict(id=operator_id, userId='alice', name='jobs-compat-operator', scopes=operator_scopes, tokenFile=str(root / 'operator-token'))])
            value['annotation'].update(endpoint='http://127.0.0.1:1/chat', credentialFile=str(root / 'empty-credential'))
            value['embedding'].update(endpoint='http://127.0.0.1:1/embed', credentialFile=str(root / 'empty-credential'), dimensions=3)
            path = root / f'{label}.json'
            path.write_text(json.dumps(value))
            return path, value['allowedOrigin']

        def cli(binary, origin, state, *args, token=None):
            selected = dict(env, CHRONICLE_STATE_DIR=str(root / state))
            if token is not None:
                selected['CHRONICLE_TOKEN_FILE'] = str(token)
            return subprocess.run([str(binary), '--url', origin, '--allow-insecure-http', *args], stdin=subprocess.DEVNULL, capture_output=True, timeout=120, env=selected)

        def ok(binary, origin, state, *args, token=None):
            result = cli(binary, origin, state, *args, '--json', token=token)
            assert result.returncode == 0, f'{args}: exit {result.returncode} {result.stderr}'
            return json.loads(result.stdout)

        def login(binary, origin, state):
            ok(binary, origin, state, 'login', '--login', 'alice', '--password-file', str(root / 'password'))

        def listed(binary, origin, state):
            return {t['id']: t for t in ok(binary, origin, state, 'tokens', 'list')['tokens']}

        operator = root / 'operator-token'
        servers = []
        try:
            # Tree server; the owner opts in.
            ops_config, tree = config('tree', ['Read', 'OperateJobs'])
            servers.append(Server(root, 'tree-1', TREE_SERVER, ops_config, env))
            ingest = ingest_request()
            status, body = post(wire, tree, '/api/ingest', secret['ingest'], ingest)
            check('a synthetic session is ingested', status == 200, status)
            receipt = wire.decode('chronicle', 'IngestReceipt', body)
            assert receipt['requestId'] == ingest['requestId']
            job = receipt['jobId']
            login(TREE_CLI, tree, 'tree-cli')
            issued = {}
            for name in ('scoped-a', 'scoped-b'):
                minted = ok(TREE_CLI, tree, 'tree-cli', 'tokens', 'mint', '--name', name, '--scopes', 'Read,OperateJobs', '--secret-out', str(root / name), '--yes')
                issued[name] = minted['token']['id']
                check(f'tree CLI × tree server: an issued token {name} has Read and OperateJobs', minted['token']['scopes'] == ['Read', 'OperateJobs'], minted)
            unrelated = ok(TREE_CLI, tree, 'tree-cli', 'tokens', 'mint', '--name', 'unrelated', '--scopes', 'Read', '--secret-out', str(root / 'unrelated'), '--yes')['token']['id']
            ws_request, retry_request = str(uuid.uuid4()), str(uuid.uuid4())
            minted = subprocess.run([str(TREE_CLI), '--url', tree, '--allow-insecure-http', 'rpc', '--file', '-', '--yes', '--secret-out', str(root / 'ws-typed'), '--request-id', ws_request, '--json'],
                                    input=json.dumps({'MintToken': {'name': 'ws-typed', 'scopes': ['Read']}}).encode(), capture_output=True, timeout=120, env=dict(env, CHRONICLE_STATE_DIR=str(root / 'tree-cli')))
            check('tree CLI × tree server: a WS-minted typed token and its receipt', minted.returncode == 0, minted.stderr)
            ok(TREE_CLI, tree, 'tree-cli', 'jobs', 'retry', job, '--auth', 'bearer', '--request-id', retry_request, '--yes', token=operator)
            check('tree CLI × tree server: the configured token retries the job (a token RetryJob receipt)', True)
            jobs = ok(TREE_CLI, tree, 'tree-cli', 'jobs', '--auth', 'bearer', token=root / 'scoped-b')['ActivityJobs']['result']['jobs']
            check('tree CLI × tree server: the issued scoped token lists the owner\'s job', [j['job']['id'] for j in jobs] == [job], jobs)

            result = cli(BASE_CLI, tree, 'base-cli', 'login', '--login', 'alice', '--password-file', str(root / 'password'))
            check('base CLI × tree server: JSON login is refused', result.returncode == EXIT_PROTOCOL and b'protocol-error' in result.stderr and not result.stdout, result.stderr)
            settings = typed_settings(wire, tree, password)
            scoped = {t['id']: t['scopes'] for t in settings['tokens']}
            check('without X-Account-Scopes: settings offer the typed scopes and show scoped tokens with Read',
                  settings['scopes'] == ['Ingest', 'Read', 'Raw'] and all(scoped.get(i) == ['Read'] for i in [*issued.values(), operator_id]), scoped)
            check('tree CLI × tree server: tokens list', issued['scoped-a'] in listed(TREE_CLI, tree, 'tree-cli'))
            minted = ok(TREE_CLI, tree, 'tree-cli', 'tokens', 'mint', '--name', 'base-minted', '--scopes', 'Read', '--secret-out', str(root / 'base-minted'), '--yes')
            check('tree CLI × tree server: tokens mint', minted['token']['scopes'] == ['Read'] and (root / 'base-minted').exists())
            for name, identifier in (('scoped', issued['scoped-a']), ('unrelated', unrelated)):
                ok(TREE_CLI, tree, 'tree-cli', 'tokens', 'revoke', identifier, '--yes')
                check(f'tree CLI × tree server: tokens revoke of the {name} token', listed(TREE_CLI, tree, 'tree-cli')[identifier]['revoked'])
            whoami = ok(TREE_CLI, tree, 'tree-cli', 'whoami', '--auth', 'bearer', token=root / 'scoped-b')['Whoami']['user']
            check('tree CLI × tree server: whoami --auth bearer of a scoped token shows its typed scopes', whoami['scopes'] == ['Read'], whoami)

            # The tree server again, this release alone: the configured token follows configuration, and a revoked token
            # stays revoked. The revocation is made through this tree's CLI on this server.
            ok(TREE_CLI, tree, 'tree-cli', 'tokens', 'revoke', issued['scoped-b'], '--yes')
            check('tree CLI × tree server: tokens revoke of the scoped token scoped-b', True)
            servers.pop().stop()
            read_config, read = config('tree-read', ['Read'])
            servers.append(Server(root, 'tree-2', TREE_SERVER, read_config, env))
            status, body = post(wire, read, '/api/jobs/v1', secret['operator'], {'requestId': str(uuid.uuid4()), 'operation': {'PreviewRetryFailed': {}}})
            check('tree server, OperateJobs removed from configuration: the configured token is refused with today\'s bearer refusal',
                  status == 403 and body == wire.encode('chronicle', 'Failure', PINNED), status)
            login(TREE_CLI, read, 'tree-cli')
            check('tree server: the token that the tree CLI revoked stays revoked after the restart', listed(TREE_CLI, read, 'tree-cli')[issued['scoped-b']]['revoked'])
            result = cli(TREE_CLI, read, 'tree-cli', 'jobs', '--auth', 'bearer', token=root / 'scoped-b')
            check('tree server: the revoked token is refused (exit 3)', result.returncode == EXIT_AUTH, result.stderr)
            servers.pop().stop()
            servers.append(Server(root, 'tree-3', TREE_SERVER, ops_config, env))
            preview = {'requestId': str(uuid.uuid4()), 'operation': {'PreviewRetryFailed': {}}}
            status, body = post(wire, tree, '/api/jobs/v1', secret['operator'], preview)
            reply = wire.decode('chronicle', 'ServerEnvelope', body) if status == 200 else None
            check('tree server, OperateJobs configured again: the configured token previews Retry failed',
                  status == 200 and reply['requestId'] == preview['requestId'] and 'RetryFailedPreview' in reply['result'], status)
            servers.pop().stop()
        except BaseException:
            for log in sorted(root.glob('*.log')):
                print(f'--- {log.name} (tail)', log.read_text()[-3000:], sep='\n', flush=True)
            raise
        finally:
            for server in servers:
                server.stop()
    print(json.dumps(dict(status='passed', checks=len(checks), treeServer=str(TREE_SERVER), treeCli=str(TREE_CLI), baseCli=str(BASE_CLI))), flush=True)


main()
PY
)"
