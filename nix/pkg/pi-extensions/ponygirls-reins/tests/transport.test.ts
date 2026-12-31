import assert from "node:assert/strict";
import { on, once } from "node:events";
import { createServer } from "node:http";
import { test, type TestContext } from "node:test";
import { WebSocket, WebSocketServer } from "ws";
import { ClientFrame_Finish, ClientFrame_Publish, ClientFrame_Transcript } from "@ponygirls/reins-api/reins/api/ClientFrame.js";
import { Failure } from "@ponygirls/reins-api/reins/api/Failure.js";
import { Result_Refused, Result_Submitted } from "@ponygirls/reins-api/reins/api/Result.js";
import { Bridge, type Credentials, type Transport } from "../src/bridge.ts";
import { MemoryClock, MemorySession, MemoryTransport } from "../src/memory.ts";
import { WebSocketTransport } from "../src/node.ts";
import { MAX_FRAME_BYTES, PROTOCOL } from "../src/protocol.ts";
import { readFrame, wire } from "./wire.ts";

const token = "test".repeat(10) + "123";
interface Peer {
  frame(): Promise<Uint8Array>;
  send(data: Uint8Array): void;
  closed(): Promise<void>;
}
interface Fixture {
  transport: Transport;
  credentials: Credentials;
  peer(): Promise<Peer>;
}

function memory(): Fixture {
  const transport = new MemoryTransport();
  return { transport, credentials: { url: "ws://127.0.0.1", token }, peer: async () => {
    const socket = transport.sockets[0];
    socket.accept();
    return {
      frame: async () => { const f = socket.sent.shift(); assert.ok(f); return f; },
      send: data => socket.events.received(data),
      closed: async () => { assert.equal(socket.isOpen(), false); },
    };
  } };
}

async function server(t: TestContext, protocol: string | false) {
  const listener = new WebSocketServer({ host: "127.0.0.1", port: 0, handleProtocols: () => protocol });
  await once(listener, "listening");
  t.after(() => {
    for (const socket of listener.clients) socket.terminate();
    listener.close();
  });
  const address = listener.address();
  assert.ok(address && typeof address !== "string");
  const accepted = Promise.withResolvers<{ socket: WebSocket; peer: Peer }>();
  listener.on("connection", (socket, request) => {
    assert.equal(request.url, "/api/v1/bridge");
    assert.equal(request.headers.authorization, `Bearer ${token}`);
    assert.equal(request.headers["sec-websocket-protocol"], PROTOCOL);
    assert.equal(request.headers.origin, undefined);
    assert.equal(request.headers.cookie, undefined);
    const messages = on(socket, "message");
    const closed = once(socket, "close");
    accepted.resolve({ socket, peer: {
      send: data => socket.send(data), closed: async () => { await closed; },
      async frame() {
        const { value: [data, binary] } = await messages.next();
        assert.equal(binary, true);
        assert.ok(Buffer.isBuffer(data));
        return data;
      },
    } });
  });
  return { transport: new WebSocketTransport(), credentials: { url: `ws://127.0.0.1:${address.port}/api/v1/bridge`, token },
    peer: async () => (await accepted.promise).peer, accepted: accepted.promise };
}

function contract(name: string, setup: (t: TestContext) => Fixture | Promise<Fixture>) {
  test(`${name}: malformed prompts are invalid even when inbox is off; no commands or unapproved execution`, { timeout: 5000 }, async t => {
    const fixture = await setup(t);
    const session = new MemorySession();
    session.flags.prompts = true;
    const bridge = new Bridge(session, { transport: fixture.transport, clock: new MemoryClock(), credentials: () => fixture.credentials,
      project: () => ({ host: "test", user: "ada", cwd: "~/repo", project: "repo", projectKey: "9".repeat(64), openInbox() { throw new Error("Unavailable"); } }),
    });
    bridge.start();
    t.after(() => bridge.stop());
    const peer = await fixture.peer();
    // The next frame of the relay's conversation; the session's recent messages travel beside it.
    const next = async () => {
      for (;;) {
        const frame = readFrame(await peer.frame());
        if (!(frame instanceof ClientFrame_Transcript)) return frame;
      }
    };
    const send = (ticket: string, text: string) => peer.send(wire(ticket, { Prompt: { text } }));
    const first = await next();
    assert.ok(first instanceof ClientFrame_Publish);
    assert.equal(first.presence.sessionId, session.sessionId);
    assert.ok(first.presence.prompts && !first.presence.inbox);
    send("1", "\t/skill:foo");
    assert.deepEqual(await next(), new ClientFrame_Finish("1", new Result_Refused(Failure.Invalid)));
    send("3", "two\nlines");
    assert.deepEqual(await next(), new ClientFrame_Finish("3", new Result_Submitted(false)));
    const busy = await next();
    assert.ok(busy instanceof ClientFrame_Publish && busy.presence.busy);
    session.flags.prompts = false;
    send("4", "after revocation");
    await peer.closed();
    assert.deepEqual(session.prompts, ["two\nlines"]);
  });
}

contract("memory", memory);
contract("loopback", t => server(t, PROTOCOL));

for (const protocol of [false, "wrong"] as const) test(`loopback: missing or mismatched protocol (${protocol}) does not establish a link`, { timeout: 5000 }, async t => {
  const fixture = await server(t, protocol);
  const closed = Promise.withResolvers<void>();
  let opened = false;
  const socket = fixture.transport.connect(fixture.credentials, { opened: () => { opened = true; }, received: () => assert.fail(),
    disconnected: () => closed.resolve(), ping: assert.fail });
  await closed.promise;
  assert.equal(opened, false);
  assert.equal(socket.isOpen(), false);
});

for (const attack of ["text", "oversized"]) test(`loopback: ping is observable, pong automatic, ${attack} messages terminate before dispatch`, { timeout: 5000 }, async t => {
  const fixture = await server(t, PROTOCOL);
  const opened = Promise.withResolvers<void>(), ping = Promise.withResolvers<void>(), closed = Promise.withResolvers<void>();
  let received = false;
  const socket = fixture.transport.connect(fixture.credentials, { opened: () => opened.resolve(), received: () => { received = true; },
    disconnected: () => closed.resolve(), ping: () => ping.resolve() });
  const { socket: remote } = await fixture.accepted;
  await opened.promise;
  const pong = once(remote, "pong");
  remote.ping();
  await Promise.all([ping.promise, pong]);
  const ended = once(remote, "close");
  if (attack === "text") remote.send('{"Dispatch":{"ticket":"1","command":{"Prompt":{"text":"bad"}}}}');
  else remote.send(Buffer.alloc(MAX_FRAME_BYTES + 1));
  if (attack === "text") assert.equal((await ended)[0], 1003);
  await closed.promise;
  assert.equal(socket.isOpen(), false);
  assert.equal(received, false);
});

test("loopback: never follow a redirect with bridge credentials", { timeout: 5000 }, async t => {
  const listener = createServer();
  const paths: string[] = [];
  listener.on("upgrade", (request, socket) => {
    paths.push(request.url!);
    socket.end("HTTP/1.1 302 Found\r\nLocation: /new\r\nContent-Length: 0\r\nConnection: close\r\n\r\n");
  });
  listener.listen(0, "127.0.0.1");
  await once(listener, "listening");
  t.after(() => { listener.close(); });
  const address = listener.address();
  assert.ok(address && typeof address !== "string");
  const closed = Promise.withResolvers<void>();
  new WebSocketTransport().connect({ token, url: `ws://127.0.0.1:${address.port}/api/v1/bridge` }, {
    opened: assert.fail, ping: assert.fail, received: () => assert.fail(), disconnected: () => closed.resolve(),
  });
  await closed.promise;
  assert.deepEqual(paths, ["/api/v1/bridge"]);
});
