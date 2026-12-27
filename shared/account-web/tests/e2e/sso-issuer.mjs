// An OpenID Connect issuer for end-to-end runs of provider sign-in (shared/service-auth/README.md, "Provider sign-in"):
// the authorization-code flow with PKCE over HTTPS and an RS256 ID token. The authorization endpoint signs in the
// person its caller selected, with no question. It answers with the redirect to the client at once
// (`authorization: 'redirect'`), or with a page whose one link goes there (`authorization: 'page'`): a browser that
// follows the link makes the return a navigation that the issuer's site started, as a provider with a sign-in page
// does. It runs in the caller's process and is steered through the returned object.
//
// It refuses what an issuer refuses, so that a service that does a step wrongly fails the run: a client it does not
// know or that authenticates wrongly, a redirect address other than the registered one, a request without `openid`,
// `state`, `nonce` or an S256 challenge, a code used twice or by another client, a verifier that does not match the
// challenge. Every request and every refusal is kept (`requests`), and every TLS handshake a client broke off
// (`handshakeFailures`).
//
// It does not: expire a code, issue a usable access token, serve `userinfo`, rotate keys, or keep a session of its own.
//
// The certificate, its key and the signing keys are made at each start, in the caller's directory; the caller removes it.
import assert from 'node:assert/strict';
import { execFile } from 'node:child_process';
import { createHash, createSign, generateKeyPairSync, randomBytes, timingSafeEqual } from 'node:crypto';
import { once } from 'node:events';
import { readFile } from 'node:fs/promises';
import https from 'node:https';
import path from 'node:path';
import { promisify } from 'node:util';

const DISCOVERY_PATH = '/.well-known/openid-configuration';
const AUTHORIZATION_PATH = '/authorize';
const TOKEN_PATH = '/token';
const KEYS_PATH = '/keys';
const KEY_ID = 'e2e-1';
const RSA_BITS = 2048;
const CERTIFICATE_DAYS = '2';
const TOKEN_SECONDS = 300;
const BODY_LIMIT = 64 * 1024;
const CLIENT_METHODS = ['basic', 'post'];
const AUTHORIZATION_ANSWERS = ['redirect', 'page'];
// The link of the authorization page.
export const ISSUER_CONTINUE = 'a[data-issuer-continue]';
const attribute = text => text.replaceAll('&', '&amp;').replaceAll('"', '&quot;').replaceAll('<', '&lt;');

const base64url = value => Buffer.from(value).toString('base64url');
const sameText = (left, right) => {
  const a = Buffer.from(left), b = Buffer.from(right);
  return a.length === b.length && timingSafeEqual(a, b);
};

class Refusal extends Error {
  constructor(status, code, why) { super(why); this.status = status; this.code = code; }
}
const refuse = (status, code, why) => { throw new Refusal(status, code, why); };
const one = (parameters, name) => {
  const values = parameters.getAll(name);
  if (values.length !== 1 || values[0] === '') refuse(400, 'invalid_request', `${name} is absent or repeated`);
  return values[0];
};

async function certificate(directory, host, address) {
  const key = path.join(directory, 'issuer-tls-key.pem');
  const anchors = path.join(directory, 'issuer-anchors.pem');
  await promisify(execFile)('openssl', ['req', '-x509', '-newkey', `rsa:${RSA_BITS}`, '-nodes', '-sha256', '-days', CERTIFICATE_DAYS,
    '-subj', '/CN=e2e issuer', '-addext', `subjectAltName=DNS:${host},IP:${address}`, '-keyout', key, '-out', anchors]);
  return { key: await readFile(key), certificate: await readFile(anchors), anchors };
}

// `clients`: [{ id, secret, authentication: 'basic' | 'post', redirect }], the registrations. `host` is the name in
// the issuer's URL and in the certificate; `address` is where it listens; `authorization` is how the authorization
// endpoint answers: 'redirect' or 'page'.
export async function startIssuer({ directory, host, address, clients, authorization }) {
  assert.ok(path.isAbsolute(directory), 'directory is absolute');
  assert.ok(AUTHORIZATION_ANSWERS.includes(authorization), `unknown authorization answer ${authorization}`);
  for (const client of clients) assert.ok(CLIENT_METHODS.includes(client.authentication), `unknown client authentication ${client.authentication}`);
  const tls = await certificate(directory, host, address);
  const signing = { published: generateKeyPairSync('rsa', { modulusLength: RSA_BITS }), unpublished: generateKeyPairSync('rsa', { modulusLength: RSA_BITS }) };
  const people = new Map();
  const codes = new Map();
  const requests = [];
  const handshakeFailures = [];
  let selected = null;
  let signer = 'published';
  let origin = null;

  const authenticated = (request, form) => {
    const header = request.headers.authorization;
    let id, secret, method;
    if (header !== undefined) {
      const match = /^Basic ([A-Za-z0-9+/]+=*)$/.exec(header);
      if (match === null) refuse(401, 'invalid_client', 'the Authorization header is not Basic');
      const parts = Buffer.from(match[1], 'base64').toString('utf8').split(':');
      if (parts.length !== 2) refuse(401, 'invalid_client', 'the Basic credentials are not id:secret');
      // RFC 6749, 2.3.1: each part is form-encoded before it is joined.
      [id, secret] = parts.map(part => new URLSearchParams(`v=${part}`).get('v'));
      method = 'basic';
      if (form.has('client_secret')) refuse(400, 'invalid_request', 'two client authentications');
    } else { id = one(form, 'client_id'); secret = one(form, 'client_secret'); method = 'post'; }
    const client = clients.find(candidate => candidate.id === id);
    if (client === undefined) refuse(401, 'invalid_client', 'unknown client');
    if (client.authentication !== method) refuse(401, 'invalid_client', `the client is registered for ${client.authentication}, not ${method}`);
    if (!sameText(client.secret, secret)) refuse(401, 'invalid_client', 'wrong client secret');
    return client;
  };

  const authorize = parameters => {
    const client = clients.find(candidate => candidate.id === one(parameters, 'client_id'));
    if (client === undefined) refuse(400, 'invalid_request', 'unknown client');
    const redirect = one(parameters, 'redirect_uri');
    if (redirect !== client.redirect) refuse(400, 'invalid_request', `the redirect address ${redirect} is not the registered one`);
    if (one(parameters, 'response_type') !== 'code') refuse(400, 'unsupported_response_type', 'response_type is not code');
    if (!one(parameters, 'scope').split(' ').includes('openid')) refuse(400, 'invalid_scope', 'the scope lacks openid');
    const state = one(parameters, 'state');
    const nonce = one(parameters, 'nonce');
    const challenge = one(parameters, 'code_challenge');
    if (one(parameters, 'code_challenge_method') !== 'S256' || !/^[A-Za-z0-9_-]{43}$/.test(challenge)) refuse(400, 'invalid_request', 'no S256 challenge');
    const back = new URL(redirect);
    back.searchParams.set('state', state);
    back.searchParams.set('iss', origin);
    if (selected === null) back.searchParams.set('error', 'access_denied');
    else {
      const code = randomBytes(32).toString('base64url');
      codes.set(code, { client: client.id, redirect, challenge, nonce, person: selected, signer, used: false });
      back.searchParams.set('code', code);
    }
    if (authorization === 'redirect') return { status: 302, headers: { Location: back.href }, body: '' };
    return { status: 200, headers: { 'Content-Type': 'text/html; charset=utf-8', 'Cache-Control': 'no-store' },
      body: `<!doctype html><title>e2e issuer</title><a data-issuer-continue href="${attribute(back.href)}">Continue</a>` };
  };

  const token = (request, form) => {
    const client = authenticated(request, form);
    if (one(form, 'grant_type') !== 'authorization_code') refuse(400, 'unsupported_grant_type', 'grant_type is not authorization_code');
    const grant = codes.get(one(form, 'code'));
    if (grant === undefined) refuse(400, 'invalid_grant', 'unknown code');
    if (grant.used) refuse(400, 'invalid_grant', 'the code was used before');
    grant.used = true;
    if (grant.client !== client.id) refuse(400, 'invalid_grant', 'the code is another client\'s');
    if (one(form, 'redirect_uri') !== grant.redirect) refuse(400, 'invalid_grant', 'the redirect address differs from the authorization request\'s');
    const verifier = one(form, 'code_verifier');
    if (!/^[A-Za-z0-9._~-]{43,128}$/.test(verifier) || !sameText(createHash('sha256').update(verifier).digest('base64url'), grant.challenge)) {
      refuse(400, 'invalid_grant', 'the verifier does not match the challenge');
    }
    const now = Math.floor(Date.now() / 1000);
    // The person as the issuer knows them at the exchange: an attribute withdrawn meanwhile is not asserted.
    const claims = { ...people.get(grant.person), iss: origin, sub: grant.person, aud: client.id, iat: now, exp: now + TOKEN_SECONDS, nonce: grant.nonce };
    const signed = `${base64url(JSON.stringify({ alg: 'RS256', typ: 'JWT', kid: KEY_ID }))}.${base64url(JSON.stringify(claims))}`;
    const signature = createSign('RSA-SHA256').update(signed).sign(signing[grant.signer].privateKey).toString('base64url');
    const body = { access_token: randomBytes(16).toString('base64url'), token_type: 'Bearer', expires_in: TOKEN_SECONDS, id_token: `${signed}.${signature}` };
    return { status: 200, headers: { 'Content-Type': 'application/json', 'Cache-Control': 'no-store' }, body: JSON.stringify(body) };
  };

  const json = value => ({ status: 200, headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(value) });
  const answer = async request => {
    const url = new URL(request.url, origin);
    if (request.headers.host !== new URL(origin).host) refuse(400, 'invalid_request', `asked as ${request.headers.host}`);
    if (request.method === 'GET' && url.pathname === DISCOVERY_PATH) {
      return json({ issuer: origin, authorization_endpoint: origin + AUTHORIZATION_PATH, token_endpoint: origin + TOKEN_PATH, jwks_uri: origin + KEYS_PATH,
        response_types_supported: ['code'], subject_types_supported: ['public'], id_token_signing_alg_values_supported: ['RS256'],
        token_endpoint_auth_methods_supported: ['client_secret_basic', 'client_secret_post'], code_challenge_methods_supported: ['S256'] });
    }
    if (request.method === 'GET' && url.pathname === KEYS_PATH) {
      return json({ keys: [{ ...signing.published.publicKey.export({ format: 'jwk' }), use: 'sig', alg: 'RS256', kid: KEY_ID }] });
    }
    if (request.method === 'GET' && url.pathname === AUTHORIZATION_PATH) return authorize(url.searchParams);
    if (request.method === 'POST' && url.pathname === TOKEN_PATH) {
      if (url.search !== '' || !/^application\/x-www-form-urlencoded\b/.test(request.headers['content-type'] ?? '')) refuse(400, 'invalid_request', 'not a form');
      const chunks = [];
      let size = 0;
      for await (const chunk of request) {
        size += chunk.length;
        if (size > BODY_LIMIT) refuse(413, 'invalid_request', 'the form is too large');
        chunks.push(chunk);
      }
      return token(request, new URLSearchParams(Buffer.concat(chunks).toString('utf8')));
    }
    return refuse(404, 'not_found', 'no such endpoint');
  };

  const server = https.createServer({ key: tls.key, cert: tls.certificate }, (request, response) => {
    const seen = { method: request.method, path: new URL(request.url, 'https://issuer.invalid').pathname, status: null, refusal: null };
    requests.push(seen);
    answer(request).catch(error => {
      if (!(error instanceof Refusal)) throw error;
      seen.refusal = error.message;
      return { status: error.status, headers: { 'Content-Type': 'application/json', 'Cache-Control': 'no-store' }, body: JSON.stringify({ error: error.code }) };
    }).then(reply => {
      seen.status = reply.status;
      response.writeHead(reply.status, reply.headers).end(reply.body);
    }).catch(error => { seen.status = 500; seen.refusal = `the issuer failed: ${error.stack}`; response.writeHead(500).end(); });
  });
  server.on('tlsClientError', error => handshakeFailures.push(error.code ?? error.message));
  server.listen(0, address);
  await once(server, 'listening');
  origin = `https://${host}:${server.address().port}`;

  return {
    origin,
    // The PEM file a client trusts the issuer by.
    anchors: tls.anchors,
    // What the issuer knows of a person, by subject: the claims of the ID token beside the protocol's own. Replaces
    // what it knew; takes effect at the next token.
    person(subject, claims) { people.set(subject, { ...claims }); },
    // Whom the authorization endpoint signs in from now on; `null`: it answers that access was denied.
    select(subject) {
      assert.ok(subject === null || people.has(subject), `the issuer does not know ${subject}`);
      selected = subject;
    },
    // The key that signs the tokens of authorizations made from now on: `published` is the one in the key set;
    // `unpublished` is another, under the same key id.
    signWith(name) {
      assert.ok(Object.hasOwn(signing, name), `no signing key ${name}`);
      signer = name;
    },
    // Every request that arrived, in order: { method, path, status, refusal }. Only a completed TLS handshake brings one.
    requests,
    handshakeFailures,
    async stop() {
      server.closeAllConnections();
      server.close();
      await once(server, 'close');
    },
  };
}
