import { decodeUeba, encodeUeba, UEBA_MEDIA_TYPE } from '../../generated/typescript/BaboonSharedRuntime.js';
import { account, body, HTTP_MS } from './http.js';
import * as api from '../../generated/typescript/reins/api/index.js';
import type { Link, Listener } from './link.js';
import type { Answer, Network, NetworkAction, NetworkFailure, User } from './model.js';

const protocol = `reins.ueba.${api.ClientFrame.BaboonDomainVersion}`;
const MAX_HTTP_BYTES = 4096;
const REPLY_MS = 45_000;
const FIRST_RETRY_MS = 1000;
const MAX_RETRY_MS = 30_000;
const MAX_PENDING = 24;
const MAX_BYTES = 1024 * 1024;
const states: Record<api.NetworkState, Network['state']> = {
  Off: 'off', Connecting: 'connecting', Online: 'online', Failed: 'failed',
};
const failures: Record<api.NetworkFailure, NetworkFailure> = {
  Unreachable: 'unreachable', Refused: 'refused', ApprovalPending: 'approval-pending', MagicDnsOff: 'magicdns-off',
  HttpsOff: 'https-off', NodeInvalid: 'node-invalid', Timeout: 'timeout', Internal: 'internal',
};

interface Waiting {
  write: boolean;
  timer: number;
  finish(result: Answer<api.Result>): void;
}

/** Authentication and pending calls never migrate from one socket to the next. */
export class BrowserLink implements Link {
  private readonly page: Window & typeof globalThis;
  private readonly actor: string;
  private listener: Listener | null = null;
  private socket: WebSocket | null = null;
  private readonly calls = new Map<number, Waiting>();
  private request = 0;
  private attempt = 0;
  private timeout: number | undefined;
  private delay = FIRST_RETRY_MS;
  private ready = false;

  constructor(page: Window & typeof globalThis, user: User) {
    this.page = page;
    this.actor = user.actor;
  }

  start(listener: Listener): void {
    this.listener = listener;
    this.page.addEventListener('offline', this.offline);
    this.page.addEventListener('online', this.online);
    this.page.addEventListener('pageshow', this.restored);
    this.page.addEventListener('focus', this.focused);
    void this.dial();
  }

  private readonly offline = () => this.drop('lost');
  private readonly online = () => { if (!this.ready) this.reconnect(); };
  private readonly restored = (event: PageTransitionEvent) => { if (event.persisted) this.reconnect(); };
  private readonly focused = () => {
    if (!this.ready) return;
    const attempt = this.attempt;
    void this.validate(attempt).catch(() => { if (this.attempt === attempt) this.drop('lost'); });
  };

  private async validate(attempt: number): Promise<boolean> {
    const actor = (await account(this.page))?.actor;
    if (this.attempt !== attempt) return false;
    if (actor === this.actor) return true;
    this.drop('signed-out');
    return false;
  }

  private async dial(): Promise<void> {
    if (!this.listener) return;
    const attempt = ++this.attempt;
    try {
      if (!await this.validate(attempt)) return;
      const response = await this.page.fetch('/api/versions', { headers: { Accept: UEBA_MEDIA_TYPE },
        cache: 'no-store', redirect: 'error', signal: AbortSignal.timeout(HTTP_MS) });
      if (!response.ok) throw new Error('Version check unavailable');
      const versions = decodeUeba(api.VersionInfo.binCodec(), await body(response, MAX_HTTP_BYTES));
      if (attempt !== this.attempt) return;
      if (versions.current !== api.ClientFrame.BaboonDomainVersion) { this.drop('incompatible'); return; }
      const origin = this.page.location.origin.replace(/^http/, 'ws');
      const socket = new this.page.WebSocket(`${origin}/api/v1/browser`, [protocol, `actor.${this.actor}`]);
      this.socket = socket;
      socket.binaryType = 'arraybuffer';
      this.timeout = this.page.setTimeout(() => this.drop('lost'), HTTP_MS);
      const lost = () => { if (socket === this.socket) this.drop('lost'); };
      socket.onclose = lost;
      socket.onerror = lost;
      socket.onmessage = ({ data }) => {
        if (socket !== this.socket) return;
        if (socket.protocol !== protocol || !(data instanceof ArrayBuffer)) {
          socket.close(4003, 'Expected binary UEBA');
          this.drop('incompatible');
          return;
        }
        let frame: api.ServerFrame;
        try {
          if (data.byteLength > MAX_BYTES) throw new Error('Oversized frame');
          frame = decodeUeba(api.ServerFrame.binCodec(), new Uint8Array(data));
        } catch { this.drop('lost'); return; }
        if (frame instanceof api.ServerFrame_Roster) {
          this.page.clearTimeout(this.timeout);
          this.ready = true;
          this.delay = FIRST_RETRY_MS;
          this.listener?.signal({ state: 'live', roster: frame.sessions });
        } else if (frame instanceof api.ServerFrame_Transcript) {
          this.listener?.transcript(frame);
        } else if (frame instanceof api.ServerFrame_Reply) {
          const call = this.calls.get(frame.id);
          if (!call) { this.drop('lost'); return; }
          this.calls.delete(frame.id);
          this.page.clearTimeout(call.timer);
          call.finish({ ok: true, value: frame.result });
        } else this.drop('lost');
      };
    } catch { if (attempt === this.attempt) this.drop('lost'); }
  }

  private reset(): void {
    this.attempt++;
    this.page.clearTimeout(this.timeout);
    this.ready = false;
    const socket = this.socket;
    this.socket = null;
    socket?.close();
    this.request = 0;
    for (const call of this.calls.values()) {
      this.page.clearTimeout(call.timer);
      call.finish({ ok: false, error: call.write ? 'uncertain' : 'offline' });
    }
    this.calls.clear();
  }

  private drop(state: 'lost' | 'signed-out' | 'incompatible'): void {
    this.reset();
    if (!this.listener) return;
    if (state === 'lost') {
      this.timeout = this.page.setTimeout(() => void this.dial(), this.delay);
      this.delay = Math.min(MAX_RETRY_MS, 2 * this.delay);
    }
    this.listener.signal({ state });
  }

  reconnect(): void {
    this.reset();
    this.listener?.signal({ state: 'lost' });
    void this.dial();
  }
  watch(route: string | null): void {
    const socket = this.socket;
    if (!socket || !this.ready || socket.readyState !== this.page.WebSocket.OPEN) return;
    try {
      const frame = encodeUeba(api.ClientFrame.binCodec(), new api.ClientFrame_Watch(route ?? undefined));
      if (frame.byteLength > MAX_BYTES) throw new Error('Oversized frame');
      socket.send(frame);
    } catch { this.drop('lost'); }
  }
  close(): void {
    this.listener = null;
    this.page.removeEventListener('offline', this.offline);
    this.page.removeEventListener('online', this.online);
    this.page.removeEventListener('pageshow', this.restored);
    this.page.removeEventListener('focus', this.focused);
    this.reset();
  }

  async call(target: api.Target, command: api.Command): Promise<Answer<api.Result>> {
    const socket = this.socket;
    if (!socket || !this.ready || socket.readyState !== this.page.WebSocket.OPEN) return { ok: false, error: 'offline' };
    if (this.calls.size >= MAX_PENDING || socket.bufferedAmount > MAX_BYTES) return { ok: false, error: 'busy' };
    const id = ++this.request;
    const write = command instanceof api.Command_Prompt || command instanceof api.Command_UpdateItem || command instanceof api.Command_Rename;
    let raw: Uint8Array<ArrayBuffer>;
    try { raw = encodeUeba(api.ClientFrame.binCodec(), new api.ClientFrame_Call(id, target, command)); }
    catch { return { ok: false, error: 'invalid' }; }
    if (raw.byteLength > MAX_BYTES) return { ok: false, error: 'invalid' };
    return new Promise(resolve => {
      const timer = this.page.setTimeout(() => this.drop('lost'), REPLY_MS);
      this.calls.set(id, { write, timer, finish: resolve });
      try { socket.send(raw); } catch { this.drop('lost'); }
    });
  }

  async network(operation: NetworkAction): Promise<Answer<Network>> {
    if (!this.ready) return { ok: false, error: 'offline' };
    const attempt = this.attempt;
    const failed = operation === 'status' ? 'unavailable' : 'uncertain';
    const request = operation === 'status' ? new api.NetworkRequest_Status() : operation === 'disconnect'
      ? new api.NetworkRequest_Disconnect() : new api.NetworkRequest_Connect(operation.authKey);
    let encoded: Uint8Array<ArrayBuffer>;
    try { encoded = encodeUeba(api.NetworkRequest.binCodec(), request); }
    catch { return { ok: false, error: 'invalid' }; }
    if (encoded.byteLength > MAX_HTTP_BYTES) return { ok: false, error: 'invalid' };
    try {
      const response = await this.page.fetch('/api/v1/network', { method: 'POST', redirect: 'error', cache: 'no-store',
        headers: { Accept: UEBA_MEDIA_TYPE, 'Content-Type': UEBA_MEDIA_TYPE, 'X-Account-Actor': this.actor },
        body: encoded, signal: AbortSignal.timeout(HTTP_MS) });
      // Network failures are status-only. Never interpret a proxy's body as a service refusal.
      if (!response.ok) await body(response, 0);
      if (attempt !== this.attempt) return { ok: false, error: failed };
      if (response.status === 401) this.drop('signed-out');
      if (response.status === 409) {
        await this.validate(attempt);
        return { ok: false, error: 'conflict' };
      }
      if (!response.ok) return { ok: false, error: response.status === 400 ? 'invalid' : failed };
      const result = decodeUeba(api.NetworkStatus.binCodec(), await body(response, MAX_HTTP_BYTES));
      if (attempt !== this.attempt || !states[result.state] || typeof result.url !== 'string' ||
          (result.state === api.NetworkState.Online ? !/^https:\/\/[a-z\d.-]+$/i.test(result.url) : result.url !== '')) {
        return { ok: false, error: failed };
      }
      return { ok: true, value: { state: states[result.state], url: result.url,
        failure: result.failure === undefined ? null : failures[result.failure], detail: result.detail === undefined ? null : result.detail } };
    } catch { return { ok: false, error: failed }; }
  }
}
