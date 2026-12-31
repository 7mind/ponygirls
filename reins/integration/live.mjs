import { strict as assert } from 'node:assert';
import { once, on } from 'node:events';
import { test } from 'node:test';
import { account as accounts, encode, encoded, network as networks, post, protocol, read, received, writes } from './wire.mjs';
import {
  ClientFrame, ClientFrame_Call, ClientFrame_Finish, ClientFrame_Publish, Command_Prompt, Command_ReadItem, Command_Rename,
  Content_Question, Failure, Item, ItemStatus, NetworkRequest_Connect, NetworkRequest_Disconnect,
  NetworkRequest_Status, NetworkState, Presence, Result_Detail, Result_Refused, Result_Renamed,
  ServerFrame_Dispatch, ServerFrame_Reply, ServerFrame_Roster, Summary, Target_Project, Target_Session,
} from '../web/.cache/test/generated/typescript/reins/api/index.js';
import { withDemo } from './server.mjs';

async function open(base, route, headers, protocols) {
  const socket = new WebSocket(base.replace('http:', 'ws:') + '/api/v1/' + route, { headers, protocols });
  socket.binaryType = 'arraybuffer';
  const events = on(socket, 'message', { close: ['close'], signal: AbortSignal.timeout(20000) });
  await Promise.race([once(socket, 'open'), once(socket, 'error').then(() => { throw new Error('Upgrade refused'); })]);
  assert.equal(socket.protocol, protocol);
  return {
    close: () => socket.close(),
    ended: () => events.next().then(result => result.done),
    send: frame => socket.send(encoded(frame)),
    async read(...kinds) {
      const message = await events.next();
      assert.ok(!message.done);
      const frame = received(message.value[0].data);
      assert.ok(kinds.some(kind => frame instanceof kind));
      return frame;
    },
  };
}

// Runs the shipped launcher, the shared account plane and both TypeScript wire directions.
test('login, enroll, pair, read, revoke: the issued token never authorizes an operator', { timeout: 60000 }, async () => {
  await withDemo(async ({ base, versions }) => {
    assert.equal(versions.current, ClientFrame.BaboonDomainVersion);
    const request = (path, body, headers) => post(base, path, body, headers);
    const signedIn = await request(accounts + '/login', { login: 'demo', password: 'reins-demo-only' }, {});
    assert.equal(signedIn.status, 200);
    const { user } = await read(signedIn);
    const cookie = signedIn.headers.get('set-cookie').split(';')[0];
    const auth = { cookie, 'x-account-actor': user.actor };
    const change = (operation, headers) => request(networks, operation, headers);
    const state = async operation => {
      const response = await change(operation, auth);
      assert.equal(response.status, 200);
      return (await read(response)).state;
    };
    assert.equal((await change(new NetworkRequest_Status(), { ...auth, origin: 'https://other.invalid' })).status, 403);
    assert.equal((await change(new NetworkRequest_Status(), { ...auth, 'x-account-actor': '1'.repeat(64) })).status, 409);
    // A caller that cannot read the receipt must not consume the one-time key.
    const legacy = async (response, status) => {
      assert.equal(response.status, status);
      assert.equal(response.headers.get('cache-control'), 'no-store');
      assert.equal((await response.arrayBuffer()).byteLength, 0);
    };
    await legacy(await fetch(base + '/api/versions'), 406);
    const connect = new NetworkRequest_Connect('tskey-auth-synthetic');
    const raw = encode(networks, connect);
    const tryConnect = (headers, body) => fetch(base + networks, { method: 'POST', headers: { origin: base, ...auth, ...headers }, body });
    await legacy(await tryConnect({ 'content-type': writes['content-type'] }, raw), 406);
    await legacy(await tryConnect({ ...writes, accept: 'application/json' }, raw), 406);
    await legacy(await tryConnect({ ...writes, 'content-type': 'application/json' }, raw), 415);
    await legacy(await tryConnect({ ...writes, 'content-type': writes['content-type'] + '; charset=utf-8' }, raw), 415);
    await legacy(await tryConnect(writes, '{"Connect":{"authKey":"tskey-auth-synthetic"}}'), 400);
    await legacy(await tryConnect(writes, Buffer.concat([raw, raw])), 400);
    assert.equal(await state(new NetworkRequest_Status()), NetworkState.Off);
    assert.equal(await state(connect), NetworkState.Connecting);
    assert.equal(await state(new NetworkRequest_Status()), NetworkState.Online);
    assert.equal(await state(new NetworkRequest_Disconnect()), NetworkState.Off);
    const minted = await request(accounts + '/tokens', { name: 'integration', scopes: ['api'] }, auth);
    assert.ok(minted.ok);
    const { token, secret } = await read(minted);
    const bearer = { authorization: `Bearer ${secret}` };
    assert.ok([401, 403].includes((await change(new NetworkRequest_Status(), bearer)).status));
    const browser = await open(base, 'browser', { origin: base, cookie }, [protocol, `actor.${user.actor}`]);
    const agent = await open(base, 'bridge', bearer, [protocol]);
    try {
      assert.equal((await browser.read(ServerFrame_Roster)).sessions.length, 0);
      const projectKey = '1'.repeat(64);
      // A session is listed as it announced itself: where it runs, what it is called and since when.
      const began = new Date().toISOString();
      const announced = new Presence('sample', 'ada', '~/workspace', projectKey, 'workspace', 's', 'demo', 'Find the knot 🪢', began, false, began, true, true, '1');
      agent.send(new ClientFrame_Publish(announced));
      const [session] = (await browser.read(ServerFrame_Roster)).sessions;
      assert.deepEqual(session.presence, announced);
      browser.send(new ClientFrame_Call(1, new Target_Project(projectKey), new Command_ReadItem('Q17', 0)));
      const dispatched = await agent.read(ServerFrame_Dispatch);
      assert.equal(dispatched.command.id, 'Q17');
      const now = new Date().toISOString();
      const summary = new Summary('Q17', 5, ItemStatus.Pending, 'Which?', now, 's', now);
      const item = new Item(summary, summary.title, '🪢', undefined, new Content_Question(['A', 'B'], [2], 'B', undefined), [], undefined);
      agent.send(new ClientFrame_Finish(dispatched.ticket, new Result_Detail(item)));
      const reply = await browser.read(ServerFrame_Reply);
      assert.equal(reply.id, 1);
      assert.deepEqual(reply.result.item, item);
      // A name goes to the one session and comes back as that session set it.
      browser.send(new ClientFrame_Call(2, new Target_Session(session.route), new Command_Rename(' importer ')));
      const naming = await agent.read(ServerFrame_Dispatch);
      assert.deepEqual(naming.command, new Command_Rename(' importer '));
      agent.send(new ClientFrame_Finish(naming.ticket, new Result_Renamed('importer')));
      const named = await browser.read(ServerFrame_Reply);
      assert.deepEqual([named.id, named.result], [2, new Result_Renamed('importer')]);
      const revoked = await request(accounts + '/tokens/' + encodeURIComponent(token.id) + '/revoke', {}, auth);
      assert.ok(revoked.ok);
      browser.send(new ClientFrame_Call(3, new Target_Session(session.route), new Command_Prompt('Do not deliver')));
      // The heartbeat can notice revocation before the browser makes its call.
      const first = await browser.read(ServerFrame_Roster, ServerFrame_Reply);
      const roster = first instanceof ServerFrame_Roster ? first : await browser.read(ServerFrame_Roster);
      const lost = first instanceof ServerFrame_Reply ? first : await browser.read(ServerFrame_Reply);
      assert.equal(roster.sessions.length, 0);
      assert.equal(lost.id, 3);
      assert.ok(lost.result instanceof Result_Refused);
      assert.ok([Failure.Offline, Failure.Uncertain].includes(lost.result.code));
      assert.ok(await agent.ended(), 'a revoked bridge received a frame');
    } finally { browser.close(); agent.close(); }
  });
});
