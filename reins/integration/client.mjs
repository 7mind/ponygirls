import { test } from 'node:test';
import assert from 'node:assert/strict';
import { once } from 'node:events';
import { withDemo } from './server.mjs';
import { entry, exercise, fixture, presence, time, until } from '../web/tests/contract.mjs';
import { BrowserLink } from '../web/.cache/test/web/src/browser-link.js';
import { LiveClient } from '../web/.cache/test/web/src/live.js';
import { BaboonCodecContext } from '../web/.cache/test/generated/typescript/BaboonSharedRuntime.js';
import * as api from '../web/.cache/test/generated/typescript/reins/api/index.js';

const protocol = `reins.${api.ClientFrame.BaboonDomainVersion}`;
const codec = BaboonCodecContext.Default;

// Node supplies the same-origin browser headers and cookie jar for one isolated server.
async function endpoints(base) {
  const account = '/api/account/v1';
  const post = (path, body, headers) => fetch(base + account + path, { method: 'POST', redirect: 'error',
    body: JSON.stringify(body), headers: { origin: base, 'content-type': 'application/json', 'x-account-request': '1', ...headers } });
  const login = await post('/login', { login: 'demo', password: 'reins-demo-only' }, {});
  assert.ok(login.ok);
  const cookie = login.headers.get('set-cookie').split(';')[0];
  const { user } = await login.json();
  const sessionHeaders = { cookie, 'x-account-actor': user.actor };
  const paired = await post('/tokens', { name: 'browser test', scopes: ['api'] }, sessionHeaders);
  assert.ok(paired.ok);
  const { secret } = await paired.json();
  const bridge = async () => {
    const socket = new WebSocket(base.replace('http:', 'ws:') + '/api/v1/bridge', {
      protocols: [protocol], headers: { authorization: `Bearer ${secret}` },
    });
    await once(socket, 'open');
    return socket;
  };
  const agent = await bridge();
  const clients = [];
  class BrowserSocket extends WebSocket {
    constructor(url, protocols) {
      super(url, { protocols, headers: { origin: base, cookie } });
      clients.push(this);
    }
  }
  const page = Object.assign(new EventTarget(), {
    location: new URL(base), WebSocket: BrowserSocket, setTimeout, clearTimeout,
    fetch: (path, options) => fetch(base + path, { ...options, headers: { ...options.headers, cookie, origin: base, 'sec-fetch-site': 'same-origin' } }),
  });
  const link = new BrowserLink(page, user);
  const encoded = frame => JSON.stringify(api.ClientFrame.jsonCodec().encode(codec, frame));
  const send = frame => agent.send(encoded(frame));
  const attach = () => send(new api.ClientFrame_Publish(presence('1')));
  return { link, agent, send, attach, clients, bridge, encoded, logout: () => post('/logout', {}, sessionHeaders) };
}

test('project and prompt contract over the browser transport and the shipped server', { timeout: 60000 }, async () => {
  await withDemo(async ({ base }) => {
    const { link, agent, send, attach } = await endpoints(base);
    const host = fixture();
    agent.addEventListener('message', ({ data }) => {
      const dispatch = api.ServerFrame.jsonCodec().decode(codec, JSON.parse(data));
      send(new api.ClientFrame_Finish(dispatch.ticket, host.answer(dispatch.command)));
    });
    try { await exercise(link, host, attach, () => agent.close()); }
    finally { agent.close(); }
  });
});

test("a refused tailnet key reaches the page with its reason and the tailnet's own words", { timeout: 60000 }, async () => {
  await withDemo(async ({ base }) => {
    const { link, agent, send, attach } = await endpoints(base);
    let state;
    const client = new LiveClient(link, s => { state = s; });
    agent.addEventListener('message', ({ data }) => {
      const dispatch = api.ServerFrame.jsonCodec().decode(codec, JSON.parse(data));
      send(new api.ClientFrame_Finish(dispatch.ticket, new api.Result_Page([], undefined)));
    });
    try {
      attach();
      await until(() => state?.connection === 'live' && state.sessions.length && !state.loading);
      // The demo's stand-in tailnet refuses this key.
      assert.equal((await client.network({ authKey: 'tskey-auth-refused' })).value.state, 'connecting');
      const { detail, ...settled } = (await client.network('status')).value;
      assert.deepEqual(settled, { state: 'failed', url: '', failure: 'refused' });
      assert.ok(detail.length > 0);
      assert.deepEqual((await client.network('disconnect')).value, { state: 'off', url: '', failure: null, detail: null });
    } finally { client.close(); agent.close(); }
  });
});

test('no automatic replay after a lost prompt receipt, no state retained on logout', { timeout: 60000 }, async () => {
  await withDemo(async ({ base }) => {
    const { link, agent, clients, send, attach, logout } = await endpoints(base);
    let state, prompts = 0;
    const client = new LiveClient(link, s => { state = s; });
    agent.addEventListener('message', ({ data }) => {
      const dispatch = api.ServerFrame.jsonCodec().decode(codec, JSON.parse(data));
      if (dispatch.command instanceof api.Command_Prompt) {
        prompts++;
        clients.at(-1).close();
      } else send(new api.ClientFrame_Finish(dispatch.ticket, new api.Result_Page([], undefined)));
    });
    try {
      attach();
      await until(() => state?.connection === 'live' && state.sessions.length && !state.loading);
      assert.equal((await client.network('status')).value.state, 'off');
      assert.equal((await client.network({ authKey: 'tskey-auth-synthetic' })).value.state, 'connecting');
      assert.equal((await client.network('status')).value.state, 'online');
      const answer = await client.prompt(state.sessions[0], 'do not replay');
      assert.deepEqual(answer, { ok: false, error: 'uncertain' });
      await until(() => clients.length > 1 && state.connection === 'live' && !state.loading);
      assert.equal(prompts, 1);
      assert.ok((await logout()).ok);
      client.refresh();
      await until(() => state.connection === 'signed-out');
      assert.equal(state.sessions.length, 0);
      assert.equal(state.items.length, 0);
    } finally { client.close(); agent.close(); }
  });
});

test('a watched session shows the tail its bridge sent; nothing is left of a bridge that went; its next connection sends the tail again', { timeout: 60000 }, async () => {
  await withDemo(async ({ base }) => {
    const { link, agent, clients, send, attach, bridge, encoded } = await endpoints(base);
    let state;
    const client = new LiveClient(link, s => { state = s; });
    const idle = socket => socket.addEventListener('message', ({ data }) => {
      const dispatch = api.ServerFrame.jsonCodec().decode(codec, JSON.parse(data));
      socket.send(encoded(new api.ClientFrame_Finish(dispatch.ticket, new api.Result_Page([], undefined))));
    });
    const shown = () => state.transcript?.entries?.map(e => e.text);
    idle(agent);
    let again;
    try {
      attach();
      await until(() => state?.connection === 'live' && state.sessions.length && !state.loading);
      const [first] = state.sessions;
      client.watch(first);
      // A session that has sent nothing reads as empty, not as unknown.
      await until(() => shown()?.length === 0);
      send(new api.ClientFrame_Transcript(true, [entry('first', time), entry('second', time)]));
      await until(() => shown().length === 2);
      send(new api.ClientFrame_Transcript(false, [entry('third', time)]));
      await until(() => shown().length === 3);
      assert.deepEqual(shown(), ['first', 'second', 'third']);
      // Leaving the session and returning to it is a new reading of the kept tail, on the same connection.
      client.watch(null);
      assert.equal(state.transcript, null);
      client.watch(first);
      await until(() => shown()?.length === 3);
      assert.deepEqual(shown(), ['first', 'second', 'third']);
      assert.equal(clients.length, 1);

      agent.close();
      await until(() => state.sessions.length === 0);
      assert.equal(state.transcript, null);
      again = await bridge();
      idle(again);
      again.send(encoded(new api.ClientFrame_Publish(presence('1'))));
      await until(() => state.sessions.length === 1 && !state.loading);
      const [second] = state.sessions;
      assert.notEqual(second.key, first.key);
      // The server holds nothing of the earlier connection for the new one.
      client.watch(second);
      await until(() => state.transcript?.session === second.key && shown()?.length === 0);
      again.send(encoded(new api.ClientFrame_Transcript(true, [entry('sent again', time)])));
      await until(() => shown().length === 1);
      assert.deepEqual(shown(), ['sent again']);
    } finally { client.close(); agent.close(); again?.close(); }
  });
});
