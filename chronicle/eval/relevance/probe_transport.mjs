// Chromium owns authentication and the originating socket. Only the bound Node process loads codecs.
import { EXPECTED_LIMITS_V3 } from './agent_protocol_v3.mjs';

const MAX_FRAME = EXPECTED_LIMITS_V3.pageBytes;

// Called by Playwright in the blank, controller-owned document (no dashboard or server scripts).
async function loginRequest({ media, body }) {
  const response = await fetch('/api/login', { method: 'POST', credentials: 'same-origin', redirect: 'error',
    headers: { Accept: media, 'Content-Type': media }, body });
  if (response.status !== 200 || response.headers.get('Content-Type')?.toLowerCase() !== media || !response.body)
    throw new Error('expected successful UEBA login');
  const bytes = new Uint8Array(65536), reader = response.body.getReader();
  let length = 0;
  for (;;) {
    const { value, done } = await reader.read();
    if (done) return bytes.slice(0, length);
    if (value.length > bytes.length - length) { await reader.cancel(); throw new Error('oversize login reply'); }
    bytes.set(value, length); length += value.length;
  }
}

function openSocket(maxFrame) {
  const url = new URL('/api/ws', location.href); url.protocol = 'ws:';
  const socket = new WebSocket(url);
  socket.binaryType = 'arraybuffer';
  window.liveSend = bytes => {
    if (socket.readyState !== WebSocket.OPEN) throw new Error('originating socket unavailable');
    socket.send(bytes);
  };
  window.liveClose = () => socket.close();
  socket.onmessage = async ({ data }) => {
    if (!(data instanceof ArrayBuffer) || data.byteLength > maxFrame) {
      void window.liveClosed('protocol'); socket.close(4003, 'expected bounded binary UEBA'); return;
    }
    try {
      const pong = await window.liveFrame(new Uint8Array(data));
      if (pong !== undefined) window.liveSend(pong);
    } catch { socket.close(); }
  };
  return new Promise((resolve, reject) => {
    const timeout = setTimeout(() => { socket.close(); reject(new Error('socket-open timeout')); }, 10000);
    socket.onopen = () => { clearTimeout(timeout); resolve(); };
    socket.onerror = () => { clearTimeout(timeout); reject(new Error('socket-open error')); };
    socket.onclose = () => { clearTimeout(timeout); reject(new Error('socket closed')); void window.liveClosed('closed'); };
  });
}

// McpRunService.appendEvents charges one ServerEnvelope per event at capture time, not the
// pages that happen to carry it later. The id, state and lastSequence have fixed UEBA widths.
export function chargeTrace(api, runtime, page, prior, limits) {
  let total = prior;
  for (const event of page.events) {
    const captured = page.with({ state: api.McpTestState.Running, observedAt: event.observedAt,
      events: [event], lastSequence: 0n, hasMore: false, failure: undefined });
    const frame = new api.ServerEnvelope(page.runId, new api.Result_McpTestRun(captured));
    const size = runtime.encodeUeba(api.ServerEnvelope.binCodec(), frame).byteLength;
    total += size;
    if (size > limits.pageBytes || total > limits.maximumTraceBytes) throw new Error('MCP trace byte limit exceeded');
  }
  return total;
}

export function probeChannel(api, { encodeUeba, decodeUeba }, send) {
  const pending = new Map();
  let failure;
  function fail(reason) {
    failure ??= new Error(reason === 'protocol' ? 'expected bounded binary UEBA ServerEnvelope' : 'originating socket closed');
    for (const waiter of pending.values()) { clearTimeout(waiter.timer); waiter.reject(failure); }
    pending.clear();
  }
  function receive(bytes) {
    try {
      if (!(bytes instanceof Uint8Array) || bytes.byteLength > MAX_FRAME) throw new Error();
      const frame = decodeUeba(api.ServerEnvelope.binCodec(), bytes);
      if (frame.result instanceof api.Result_Ping) {
        return encodeUeba(api.ClientEnvelope.binCodec(), new api.ClientEnvelope(frame.requestId, new api.Operation_Pong(frame.result.nonce)));
      }
      const waiter = pending.get(frame.requestId);
      if (waiter !== undefined) {
        pending.delete(frame.requestId); clearTimeout(waiter.timer); waiter.resolve(frame);
      }
    } catch { fail('protocol'); throw failure; }
  }
  function request(id, operation) {
    return new Promise((resolve, reject) => {
      if (failure) { reject(failure); return; }
      const frame = operation instanceof api.Operation_Hello
        ? encodeUeba(api.ArchiveHelpOffer.binCodec(), new api.ArchiveHelpOffer(id, operation, false))
        : encodeUeba(api.ClientEnvelope.binCodec(), new api.ClientEnvelope(id, operation));
      const timer = setTimeout(() => { pending.delete(id); reject(new Error('RPC timeout; execution uncertain')); }, 15000);
      pending.set(id, { resolve, reject, timer });
      send(frame).catch(() => fail('closed'));
    });
  }
  return { receive, fail, request };
}

export async function connectProbe(page, origin, api, runtime, login) {
  const bootstrap = origin + '/probe.html';
  await page.context().route('**/*', route => {
    const request = route.request();
    if (request.method() === 'GET' && request.url() === bootstrap) return route.continue();
    return request.method() === 'POST' && request.url() === origin + '/api/login' ? route.continue() : route.abort();
  });
  const document = await page.goto(bootstrap);
  if (document?.status() !== 200 || page.url() !== bootstrap) throw new Error('owned probe page unavailable');
  const body = runtime.encodeUeba(api.LoginRequest.binCodec(), login);
  const reply = await page.evaluate(loginRequest, { media: runtime.UEBA_MEDIA_TYPE, body });
  let user;
  try { user = runtime.decodeUeba(api.LoginResponse.binCodec(), reply).user; }
  catch { throw new Error('invalid UEBA login response'); }
  if (user.id !== login.login) throw new Error('browser principal mismatch');
  const channel = probeChannel(api, runtime, bytes => page.evaluate(frame => window.liveSend(frame), bytes));
  await page.exposeFunction('liveFrame', channel.receive);
  await page.exposeFunction('liveClosed', channel.fail);
  await page.evaluate(openSocket, MAX_FRAME);
  return channel.request;
}
