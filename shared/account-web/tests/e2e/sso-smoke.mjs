// One provider sign-in without a browser against a service's executable, with its controls:
//
//   node sso-smoke.mjs <service> <absolute path of the executable>
//   node sso-smoke.mjs <service> <absolute path of the executable> --system-anchors <issuer>     (see the end)
//
// It starts the e2e issuer (sso-issuer.mjs) and the service, configured with the issuer as an `oidc` provider whose
// trust anchors come from the issuer's file, and makes the requests a browser makes: `start` from the page, the
// navigation to the issuer, the issuer's redirect to the callback, the page's account reads. The cookies are kept as
// a browser keeps them (a `SameSite=Strict` cookie is not sent with a navigation that another site started).
//
// What a pass says, and what fails otherwise:
//   1. A person the issuer signs in gets the outcome `ok` and a session, and the account reads with that session
//      answer the account of the fragment, with the login that only the ID token carried.
//   2. The service fetched discovery, the key set and the token from the issuer: the issuer answered each with 200,
//      and refused no request. The issuer speaks TLS only, with a certificate that no system store holds.
//   3. The same sign-in with a token signed by a key that is not in the key set (same key id) ends in `failed`
//      without a session, after the issuer answered the exchange with 200, and a sign-in after it is `ok` again: a
//      token that differs only in its signing key is rejected. The wire has one word for every rejection, so the
//      run does not show which check rejected it.
//   4. The service started without the anchors file answers `start` with 503 and no request reaches the issuer:
//      what let 1 to 3 through TLS was the file.
//
// With `--system-anchors <issuer>` nothing of the above runs. The service is configured with that public issuer and
// no anchors file, and only `start` is made. It passes when `start` answers a `location` at the authorization
// endpoint that the issuer's discovery document names (this script reads the document itself to know it): the service
// has the endpoint from nowhere else, so it fetched the document over TLS with the anchors the executable has without
// a file. That the service refuses a certificate outside those anchors is control 4 above, not this mode.
//
// How a service is started is in sso-smoke-<service>.mjs: `ready` (a path that answers the page 200 once it serves) and
// `launch({ directory, port, origin, block })`, which writes the configuration with `block` as `accounts.sso` and
// returns `{ args, env }`.
import assert from 'node:assert/strict';
import { randomBytes } from 'node:crypto';
import { readFile, realpath, writeFile } from 'node:fs/promises';
import path from 'node:path';
import { setTimeout as pause } from 'node:timers/promises';
import { startIssuer } from './sso-issuer.mjs';
import { ACCOUNT_ROOT, POLL_MS, PROVIDER, exchange, freePort, inRunDirectory, provider, read, signIn, start, withService } from './sso-wire.mjs';

const SERVICES = ['reins', 'haystack', 'blabber', 'manure', 'chronicle'];
const CLIENT_ID = 'smoke';
const SUBJECT = 'person-1';
const LOGIN = 'rider';
const TEAM = 'riders';
const HANDSHAKE_TIMEOUT_MS = 10_000;
const DISCOVERY_PATH = '/.well-known/openid-configuration';

const say = text => console.log(`smoke: ${text}`);

const served = (seen, method, pathname) => seen.filter(request => request.method === method && request.path === pathname && request.status === 200).length;
const refusals = seen => seen.filter(request => request.refusal !== null).map(request => `${request.method} ${request.path}: ${request.refusal}`);
const show = seen => seen.map(request => `${request.method} ${request.path} ${request.status}`).join(', ') || 'none';

async function signInWithControls({ service, executable, directory, children, secretFile, secret }) {
  let issuer = null;
  try {
    const run = async (anchored, name, port, work) => {
      const settings = { issuer: issuer.origin, clientId: CLIENT_ID, clientSecretFile: secretFile, asserted: { team: 'team' } };
      if (anchored) settings.caFile = issuer.anchors;
      const block = { otherwise: 'deny', providers: [provider(settings)], rules: [{ name: 'team', provider: PROVIDER, asserted: { team: [TEAM] }, outcome: 'admit' }] };
      return withService({ service, executable, directory, name, port, block, children, say }, work);
    };

    // The service's port is fixed first: the issuer registers the redirect address, as a provider does.
    const port = await freePort();
    const redirect = `http://127.0.0.1:${port}${ACCOUNT_ROOT}/sso/${PROVIDER}/callback`;
    issuer = await startIssuer({ directory, host: 'localhost', address: '127.0.0.1', clients: [{ id: CLIENT_ID, secret, authentication: 'basic', redirect }], authorization: 'redirect' });
    issuer.person(SUBJECT, { preferred_username: LOGIN, name: 'Rider One', email: 'rider@example.org', team: TEAM });
    say(`the issuer answers at ${issuer.origin}; its anchors are in a file made for this run`);
    const anchors = await readFile(issuer.anchors);

    await run(true, 'with-anchors', port, async ({ origin }) => {
      issuer.select(SUBJECT);
      const admitted = await signIn({ origin, issuer, anchors });
      say(`sign-in: outcome ${admitted.word}; the issuer saw: ${show(admitted.seen)}`);
      assert.deepEqual(refusals(admitted.seen), [], 'the issuer refused a request of the service');
      assert.equal(admitted.word, 'ok', 'the outcome of a sign-in that the issuer and the rule allow');
      for (const [method, pathname] of [['GET', '/.well-known/openid-configuration'], ['GET', '/keys'], ['POST', '/token']]) {
        assert.equal(served(admitted.seen, method, pathname), 1, `the issuer served ${method} ${pathname} once`);
      }
      const account = await read(origin, admitted.jar, '');
      const profile = await read(origin, admitted.jar, '/profile');
      const identities = (profile.identities ?? []).map(identity => `${identity.provider}:${identity.login}`);
      say(`account read: user ${account.user.id}; identities ${identities.join(', ') || 'none'}`);
      assert.equal(account.user.id, admitted.user, 'the account read answers the account of the fragment');
      assert.deepEqual(identities, [`${PROVIDER}:${LOGIN}`], 'the account has the identity that the ID token stated');

      issuer.signWith('unpublished');
      const forged = await signIn({ origin, issuer, anchors });
      issuer.signWith('published');
      say(`control, a token signed by a key outside the key set: outcome ${forged.word}; the issuer saw: ${show(forged.seen)}`);
      assert.deepEqual(refusals(forged.seen), [], 'the issuer refused a request of the service');
      assert.equal(served(forged.seen, 'POST', '/token'), 1, 'the issuer served the exchange of the control');
      assert.equal(forged.word, 'failed', 'the outcome of a sign-in whose token no published key signed');
      assert.deepEqual(forged.jar.names(), [], 'the control left no cookie');

      // The service still signs a person in: the control did not end in `failed` because the service broke.
      const again = await signIn({ origin, issuer, anchors });
      say(`sign-in after the control: outcome ${again.word}; the issuer saw: ${show(again.seen)}`);
      assert.equal(again.word, 'ok', 'the outcome of a sign-in after the control');
      assert.equal(again.user, admitted.user, 'the same person is the same account');
      assert.deepEqual(issuer.handshakeFailures, [], 'a client broke off a TLS handshake with the issuer');
    });

    await run(false, 'without-anchors', await freePort(), async ({ origin }) => {
      const from = issuer.requests.length;
      const started = await start(origin);
      assert.equal(started.status, 503, 'start of a service that cannot trust the issuer');
      // The issuer learns of the broken handshake on its own socket, in no order with the service's answer.
      const deadline = Date.now() + HANDSHAKE_TIMEOUT_MS;
      while (issuer.handshakeFailures.length === 0) {
        assert.ok(Date.now() < deadline, `the issuer saw no handshake broken off within ${HANDSHAKE_TIMEOUT_MS} ms: the service did not reach it`);
        await pause(POLL_MS);
      }
      const seen = issuer.requests.slice(from);
      say(`control, the service without the anchors file: start answered ${started.status}; the issuer saw: ${show(seen)}; handshakes broken off: ${issuer.handshakeFailures.length}`);
      assert.deepEqual(seen, [], 'no request reaches an issuer that the service does not trust');
    });
  } finally {
    if (issuer !== null) await issuer.stop();
  }
}

async function startWithSystemAnchors({ service, executable, directory, children, secretFile }, issuer) {
  const document = await exchange(issuer + DISCOVERY_PATH, { method: 'GET', headers: { Accept: 'application/json' }, body: null, anchors: null });
  assert.equal(document.status, 200, `this script's own read of ${issuer}${DISCOVERY_PATH} answered ${document.status}`);
  const endpoint = JSON.parse(document.body).authorization_endpoint;
  assert.ok(typeof endpoint === 'string' && endpoint.startsWith('https://'), 'the discovery document names an authorization endpoint');
  say(`the discovery document of ${issuer} names the authorization endpoint ${endpoint}`);
  const block = { otherwise: 'deny', providers: [provider({ issuer, clientId: CLIENT_ID, clientSecretFile: secretFile })], rules: [] };
  await withService({ service, executable, directory, name: 'system-anchors', port: await freePort(), block, children, say }, async ({ origin }) => {
    const started = await start(origin);
    say(`the service without an anchors file: start answered ${started.status}`);
    assert.equal(started.status, 200, `start answered ${started.status} ${started.body}`);
    const { location } = JSON.parse(started.body);
    say(`start sends the browser to ${new URL(location).origin}${new URL(location).pathname}`);
    assert.ok(location.startsWith(`${endpoint}?`), `start sends the browser to ${location}, not to the authorization endpoint`);
  });
}

async function main() {
  const [serviceName, executablePath, ...mode] = process.argv.slice(2);
  assert.ok(SERVICES.includes(serviceName) && executablePath !== undefined && path.isAbsolute(executablePath) &&
    (mode.length === 0 || (mode.length === 2 && mode[0] === '--system-anchors')), `Usage: sso-smoke.mjs <${SERVICES.join('|')}> <absolute executable> [--system-anchors <issuer>]`);
  const service = await import(`./sso-smoke-${serviceName}.mjs`);
  const executable = await realpath(executablePath);
  say(`${serviceName}: ${executable}`);

  await inRunDirectory('sso-smoke-', say, async ({ directory, children }) => {
    const secretFile = path.join(directory, 'client-secret');
    const secret = randomBytes(24).toString('base64url');
    await writeFile(secretFile, secret, { mode: 0o600 });
    const scene = { service, executable, directory, children, secretFile, secret };
    if (mode.length === 0) await signInWithControls(scene);
    else await startWithSystemAnchors(scene, mode[1]);
    say('passed');
  });
}

await main();
