// The way back from the release that ends the accounts nobody can sign in to (shared/service-auth/README.md, "The
// accounts that nobody can sign in to", "Upgrading and going back"), without a browser, with two builds of a service
// on one database:
//
//   node sso-rollback.mjs <service> <absolute path of this build's executable> <absolute path of the earlier build's executable>
//
// A deployment that goes back changes the executable and nothing else: the earlier release is started on a store that
// this one has reconciled. So the run starts the e2e issuer (sso-issuer.mjs) once and the service four times, on the
// database that the owned PostgreSQL fixture provisioned for it, at one origin, with one key file and the issuer as its
// `oidc` provider, and makes the requests a browser makes (sso-wire.mjs):
//
//   1. This build; configuration assigns no identity. Three persons sign in, each with the login of a declared user, so
//      each gets an account beside that user. The first, whom a rule sends to review, stays an application. The second,
//      sent to review too, is approved by the declared administrator and does not sign in again. The third, whom a rule
//      admits, has a session and issues a token with it. A fourth person, admitted too, whose login is nobody else's,
//      does as the third: the control. The two tokens authenticate on the service's own API.
//   2. This build; each of the first three identities is assigned to its declared user: the `declaration` that the
//      users list gave for it is in `identities` of that user. Before any request of an administrator the service's
//      output has one line of the event `account.sso.superseded` for each of the three accounts, with the account as
//      `target` and the user as `declared`, and no other line of that event; the session and the token of the third
//      account are refused, and those of the fourth authenticate, so it is not a start that ends them. The lines say
//      `deleted` of the application and `disabled` of the third account; of the second, the approved account that
//      holds nothing, what the service does with such an account (`unusedAccount` of its launch data): a service that
//      gives a name again deletes it, one that never does disables it. Then the users list has not the first
//      account, has the second accordingly (gone, or disabled and superseded), has the third disabled and superseded
//      by its declared user and the fourth active, and lists no declared user as waiting for approval. Two of the declared users then sign in
//      through the issuer and have a session as themselves: the first, whose identity has no row since its application
//      went, and the third, whose identity's row names the account that was kept. The list is as before; the third
//      account is still superseded by its declared user.
//   3. The earlier build, on the same database with the same configuration. It starts. The session and the token of
//      the third account are refused there too, and those of the fourth authenticate. Its users list answers: without
//      the accounts that were deleted, with those that were kept disabled and the fourth active, with no declared user waiting. So it
//      reads the rows of 2: of an identity that has none, of one whose row this build wrote without an account, and
//      of one whose row names a disabled account. Each of the three declared users signs in through the issuer with
//      its identity and has a session as itself. The users list answers again, with the same.
//   4. This build again: it starts, and the sessions, the tokens and its users list are as in 3.
//
// The lines of 2 and every list are printed. The lines are what a first start on a store leaves in a service's output
// as the record of what it ended.
//
// Every outcome is read from the wire, from a list or from the fields of an event. A pass says nothing of the other
// stores a service has, of a process of the earlier build that serves beside one of this build, or of an account that
// an administrator enables again under the earlier build.
//
// Reins is not among the services: its launch for these runs is its demo in memory, which has no store to go back on.
//
// From the repository's root, with PREVIOUS_REV the full id of the commit that the earlier release was built from
// (new files must be tracked for the builds of this tree, `git add -N`):
//
//   "$(nix build --no-link --print-out-paths .#service-test-fixture-tools)/bin/with-service-postgres" \
//     node shared/account-web/tests/e2e/sso-rollback.mjs haystack \
//     "$(nix build --no-link --print-out-paths .#haystack.nativeArtifact)/libexec/haystack-server" \
//     "$(nix build --no-link --print-out-paths "git+file://$PWD?rev=$PREVIOUS_REV#haystack.nativeArtifact")/libexec/haystack-server"
//
// What a service gives the run is in sso-smoke-<service>.mjs: `ready`, `launchDeclared({ directory, port, origin, block,
// users, keyFile })`, `tokenRequest(secret)` (a request of the service's own API as a client that holds a token makes
// it), `accountEvent(line)` (the fields of the account event that a line of the service's output is) and
// `unusedAccount` (`deleted` or `disabled`: what the service does with an account that was active and holds nothing
// when its identity is assigned).
import assert from 'node:assert/strict';
import { randomBytes } from 'node:crypto';
import { readFile, realpath, writeFile } from 'node:fs/promises';
import path from 'node:path';
import { startIssuer } from './sso-issuer.mjs';
import { accountsKeyFile, declaredUser, randomPassword } from './sso-smoke-accounts.mjs';
import { ACCOUNT_ROOT, Jar, PAGE_FETCH, PAGE_HEADERS, PROVIDER, exchange, freePort, inRunDirectory, provider, read, signIn, withService } from './sso-wire.mjs';

const SERVICES = ['haystack', 'blabber', 'manure', 'chronicle'];
const CLIENT_ID = 'rollback';
const SUPERSEDED = 'account.sso.superseded';
const ADMINISTRATOR = 'operator';
const AUTHENTICATED = { session: 200, token: 200 };
const REFUSED = { session: 401, token: 401 };
// The rules judge the claim `team`.
const STAFF = 'staff';
const GUESTS = 'guests';
// A person of the issuer, who reports `login`.
const person = (login, name, team) => ({ login, subject: `subject-of-${login}`, claims: { preferred_username: login, name, email: `${login}@example.org`, team } });
// Each of these has the login of a declared user: the service gives it an account beside that user, and from the
// second start on configuration assigns its identity to that user.
const APPLICANT = person('alice', 'Alice Example', GUESTS);
const APPROVED = person('bob', 'Bob Example', GUESTS);
const IN_USE = person('carol', 'Carol Example', STAFF);
const ASSIGNED = [APPLICANT, APPROVED, IN_USE];
// The control: a person whose identity configuration assigns to nobody.
const BYSTANDER = person('dave', 'Dave Example', STAFF);

const say = text => console.log(`rollback: ${text}`);

// A `POST` as the page sends it; `actor` is the account that the page read before a mutation, null where it reads none.
const post = (origin, jar, pathname, body, actor) => exchange(`${origin}${ACCOUNT_ROOT}${pathname}`, { method: 'POST', anchors: null, body: JSON.stringify(body),
  headers: { ...PAGE_HEADERS, ...PAGE_FETCH, Origin: origin, 'Content-Type': 'application/json', ...jar.header(false), ...(actor === null ? {} : { 'X-Account-Actor': actor }) } });

// The browser of the declared administrator, signed in with the password.
async function administrator(origin, password) {
  const jar = new Jar();
  const answer = await post(origin, jar, '/login', { login: ADMINISTRATOR, password }, null);
  assert.equal(answer.status, 200, `the administrator's sign-in answered ${answer.status} ${answer.body}`);
  jar.store(answer.cookies);
  return jar;
}

async function listed(origin, admin) {
  const { users } = await read(origin, admin, '/admin/users');
  assert.ok(Array.isArray(users), 'the users list answers its users');
  return users;
}

// The approval as the page sends it: with the confirmation, where the list names a declared user of the same name.
async function approve(origin, admin, user) {
  const profile = await read(origin, admin, '/profile');
  const answer = await post(origin, admin, `/admin/users/${encodeURIComponent(user.id)}/approve`, user.namesake === undefined ? {} : { distinctFrom: user.namesake }, profile.user.actor);
  assert.equal(answer.status, 200, `the approval of ${user.id} answered ${answer.status} ${answer.body}`);
}

// A token of the account whose session `jar` holds: its secret.
async function issueToken(origin, jar) {
  const account = await read(origin, jar, '');
  const answer = await post(origin, jar, '/tokens', { name: 'rollback', scopes: account.scopes }, account.user.actor);
  assert.equal(answer.status, 200, `the token's issue answered ${answer.status} ${answer.body}`);
  return JSON.parse(answer.body).secret;
}

// How an account's session and token are answered: the page's account read with the session's cookies, and the
// service's own API for a client that holds the token.
async function answered(service, origin, { session, token }) {
  const account = await exchange(`${origin}${ACCOUNT_ROOT}`, { method: 'GET', headers: { ...PAGE_HEADERS, ...PAGE_FETCH, ...session.header(false) }, body: null, anchors: null });
  const { method, path: pathname, headers, body } = service.tokenRequest(token);
  const api = await exchange(origin + pathname, { method, headers, body, anchors: null });
  return { session: account.status, token: api.status };
}

// The lines of the event `account.sso.superseded` in a service's output.
const supersededLines = async (service, logFile) => (await readFile(logFile, 'utf8')).split('\n').filter(line => service.accountEvent(line)?.event === SUPERSEDED);

const byId = (users, id) => users.find(user => user.id === id);

function show(title, users) {
  say(`${title}:`);
  for (const user of users) {
    const marks = [user.source, user.status];
    if (user.admin) marks.push('administrator');
    if (user.superseded !== undefined) marks.push(`superseded by ${user.superseded.by}`);
    if (user.standing !== undefined && user.standing !== null) marks.push(`standing ${user.standing}`);
    for (const identity of user.identities ?? []) marks.push(`identity ${identity.subject} ${identity.checkedAt === null ? 'not checked' : `checked, ${identity.outcome}`}`);
    console.log(`  ${user.id}: ${marks.join('; ')}`);
  }
}

// What every start after the reconciliation has to show, whichever build it is. The session and the token of the
// account that was in use are refused, and those of the account whose identity is nobody's authenticate. Then, to
// the administrator, the list is as `repaired` says.
async function afterRepair({ service, origin, password, left, step, title }) {
  const ended = await answered(service, origin, left.used);
  const kept = await answered(service, origin, left.bystander);
  say(`${step}: the session of ${left.used.id} is answered ${ended.session} and its token ${ended.token}; those of ${left.bystander.id}, ${kept.session} and ${kept.token}`);
  assert.deepEqual(ended, REFUSED, `${step}: the session and the token of the account that was in use`);
  assert.deepEqual(kept, AUTHENTICATED, `${step}: the session and the token of the account whose identity is assigned to nobody`);

  const admin = await administrator(origin, password);
  const users = await listed(origin, admin);
  show(`${step}: ${title}`, users);
  repaired(service, users, left, step);
  return { admin, users };
}
// The accounts that were deleted are not listed, those that were kept are disabled, the one whose identity is
// nobody's is active, and no declared user is listed as waiting for approval.
function repaired(service, users, left, step) {
  const [application, approved] = left.accounts;
  assert.equal(byId(users, application.id), undefined, `${step}: the application ${application.id} is listed`);
  assert.equal(byId(users, approved.id)?.status, service.unusedAccount === 'deleted' ? undefined : 'disabled',
    `${step}: the approved account ${approved.id}, which nobody signed in to and which this service leaves ${service.unusedAccount}`);
  assert.equal(byId(users, left.used.id)?.status, 'disabled', `${step}: the status of ${left.used.id}, the account that was in use`);
  assert.equal(byId(users, left.bystander.id)?.status, 'active', `${step}: the status of ${left.bystander.id}, the account whose identity is assigned to nobody`);
  for (const { login } of ASSIGNED) {
    const user = byId(users, login);
    assert.ok(user !== undefined, `${step}: the declared user ${login} is not listed`);
    assert.notEqual(user.standing, 'waiting', `${step}: the declared user ${login} is listed as waiting for approval`);
  }
}

async function goingBack({ service, current, earlier, directory, children }) {
  const secretFile = path.join(directory, 'client-secret');
  const secret = randomBytes(24).toString('base64url');
  await writeFile(secretFile, secret, { mode: 0o600 });
  const keyFile = await accountsKeyFile(directory);
  const password = randomPassword();
  const operator = await declaredUser(directory, { id: ADMINISTRATOR, displayName: 'Operator', admin: true, password });
  // Nobody signs in with the password of one of these.
  const declared = await Promise.all(ASSIGNED.map(({ login, claims }) => declaredUser(directory, { id: login, displayName: claims.name, admin: false, password: randomPassword() })));

  // One origin for every start: the issuer registers its redirect address, and a deployment that goes back keeps it.
  const port = await freePort();
  const redirect = `http://127.0.0.1:${port}${ACCOUNT_ROOT}/sso/${PROVIDER}/callback`;
  const issuer = await startIssuer({ directory, host: 'localhost', address: '127.0.0.1', clients: [{ id: CLIENT_ID, secret, authentication: 'basic', redirect }], authorization: 'redirect' });
  try {
    for (const { subject, claims } of [...ASSIGNED, BYSTANDER]) issuer.person(subject, claims);
    say(`the issuer answers at ${issuer.origin}`);
    const anchors = await readFile(issuer.anchors);
    const block = { otherwise: 'deny',
      providers: [provider({ issuer: issuer.origin, clientId: CLIENT_ID, clientSecretFile: secretFile, caFile: issuer.anchors, asserted: { team: 'team' } })],
      rules: [{ name: 'staff', provider: PROVIDER, asserted: { team: [STAFF] }, outcome: 'admit' }, { name: 'guests', provider: PROVIDER, asserted: { team: [GUESTS] }, outcome: 'review' }] };
    const started = (executable, name, users, work) => withService({ executable, directory, name, port, block, children, say,
      service: { ready: service.ready, launch: scene => service.launchDeclared({ ...scene, users, keyFile }) } }, work);
    const signedIn = (origin, { subject }) => {
      issuer.select(subject);
      return signIn({ origin, issuer, anchors });
    };
    // A declared user signs in through the issuer with the identity that configuration assigns it.
    const signsInAsDeclared = async (origin, { login, subject }, step) => {
      const signed = await signedIn(origin, { subject });
      assert.equal(signed.word, 'ok', `${step}: the outcome of the sign-in of the declared user ${login} with its identity`);
      const account = await read(origin, signed.jar, '');
      say(`${step}: the identity ${subject} signs in: outcome ${signed.word}, the session is that of ${account.user.id}`);
      assert.equal(account.user.id, login, `${step}: the session of an assigned identity is its declared user's`);
    };

    const left = await started(current, '1-this-build', [operator, ...declared], async ({ origin }) => {
      const admin = await administrator(origin, password);
      const application = await signedIn(origin, APPLICANT);
      assert.equal(application.word, 'pending', 'the outcome of the first sign-in of a person whom a rule sends to review');
      const applied = await signedIn(origin, APPROVED);
      assert.equal(applied.word, 'pending', 'the outcome of the first sign-in of a second person whom a rule sends to review');
      const applicant = byId(await listed(origin, admin), applied.user);
      assert.ok(applicant !== undefined, `the application ${applied.user} is not listed`);
      await approve(origin, admin, applicant);
      // An account in use: a session, and a token issued with it.
      const inUse = async admitted => {
        const signed = await signedIn(origin, admitted);
        assert.equal(signed.word, 'ok', `the outcome of the sign-in of ${admitted.login}, whom a rule admits`);
        const account = { id: signed.user, session: signed.jar, token: await issueToken(origin, signed.jar) };
        assert.deepEqual(await answered(service, origin, account), AUTHENTICATED, `the session and the token of ${account.id}`);
        return account;
      };
      const used = await inUse(IN_USE);
      const bystander = await inUse(BYSTANDER);

      const users = await listed(origin, admin);
      show('1: the users, no identity assigned', users);
      const accounts = [application.user, applied.user, used.id].map(id => byId(users, id));
      assert.deepEqual(accounts.map(account => account?.status), ['pending', 'active', 'active'], 'an application, an approved account and an account in use are listed');
      assert.ok(accounts.every(account => account.identities?.length === 1 && account.identities[0].declaration !== undefined), 'the list gives the declaration of the one identity of each account');
      return { accounts: accounts.map(account => ({ id: account.id, declaration: account.identities[0].declaration })), used, bystander };
    });
    const assigned = [operator, ...declared.map((user, index) => ({ ...user, identities: [left.accounts[index].declaration] }))];

    await started(current, '2-this-build-assigned', assigned, async ({ origin, logFile }) => {
      // Before any request of an administrator.
      const lines = await supersededLines(service, logFile);
      say(`2: the lines of ${SUPERSEDED} in the service's output after its start:`);
      for (const line of lines) console.log(line);
      assert.deepEqual(lines.map(line => service.accountEvent(line)).map(({ target, declared: by }) => `${target} by ${by}`).sort(),
        ASSIGNED.map(({ login }, index) => `${left.accounts[index].id} by ${login}`).sort(), 'one line for each account that the start ended, with its target and its declared user');
      const outcomes = new Map(lines.map(line => service.accountEvent(line)).map(({ target, outcome }) => [target, outcome]));
      assert.deepEqual(left.accounts.map(account => outcomes.get(account.id)), ['deleted', service.unusedAccount, 'disabled'],
        'the application is deleted, the approved account that holds nothing is left as the service leaves such an account, the account in use is disabled');
      const { admin, users } = await afterRepair({ service, origin, password, left, step: '2', title: 'the users, the identities assigned' });
      assert.deepEqual(byId(users, left.used.id).superseded, { by: IN_USE.login }, 'the account that was in use is listed as superseded by its declared user');
      if (service.unusedAccount === 'disabled') assert.deepEqual(byId(users, left.accounts[1].id).superseded, { by: APPROVED.login }, 'the approved account that was kept is listed as superseded by its declared user');

      // The rows that a declared user's sign-in writes under this build, for the earlier build to find: the identity
      // of the first has no row since its application went, and the row of the third's names the account that was
      // kept. The second does not sign in here: its identity stays without a row.
      for (const who of [APPLICANT, IN_USE]) await signsInAsDeclared(origin, who, '2');
      const after = await listed(origin, admin);
      show('2: the users after two declared users signed in', after);
      repaired(service, after, left, '2, after two declared users signed in');
      assert.deepEqual(byId(after, left.used.id).superseded, { by: IN_USE.login }, 'the account that was kept is still superseded by its declared user after that user signed in');
    });

    await started(earlier, '3-earlier-build', assigned, async ({ origin }) => {
      const { admin } = await afterRepair({ service, origin, password, left, step: '3', title: 'the users of the earlier build on the reconciled database' });
      for (const who of ASSIGNED) await signsInAsDeclared(origin, who, '3');
      const after = await listed(origin, admin);
      show('3: the users of the earlier build after the declared users signed in', after);
      repaired(service, after, left, '3, after the declared users signed in');
    });

    await started(current, '4-this-build-again', assigned, async ({ origin, logFile }) => {
      const lines = await supersededLines(service, logFile);
      say(`4: this build wrote ${lines.length} lines of ${SUPERSEDED} at its start`);
      for (const line of lines) console.log(line);
      await afterRepair({ service, origin, password, left, step: '4', title: 'the users of this build again' });
    });
  } finally {
    await issuer.stop();
  }
}

async function main() {
  const [serviceName, ...executables] = process.argv.slice(2);
  assert.ok(SERVICES.includes(serviceName) && executables.length === 2 && executables.every(executable => path.isAbsolute(executable)),
    `Usage: sso-rollback.mjs <${SERVICES.join('|')}> <absolute executable of this build> <absolute executable of the earlier build>`);
  const service = await import(`./sso-smoke-${serviceName}.mjs`);
  assert.ok(['deleted', 'disabled'].includes(service.unusedAccount), `sso-smoke-${serviceName}.mjs says what the service does with an unused account`);
  const [current, earlier] = await Promise.all(executables.map(executable => realpath(executable)));
  say(`${serviceName}: this build is ${current}`);
  say(`${serviceName}: the earlier build is ${earlier}`);
  await inRunDirectory('sso-rollback-', say, async ({ directory, children }) => {
    await goingBack({ service, current, earlier, directory, children });
    say('passed');
  });
}

await main();
