/**
 * The dashboard's logic against the contract suite's in-memory service behind its HTTP bridge (blabber/contract-suite,
 * "For the dashboard"): the service on its manual clock, the page's timers on a manual clock of their own, the live
 * socket through the service's own socket model, and the people and agents a case needs. No real waits: time moves
 * only when a case moves it.
 */
import { AgentInfo } from "@ponygirls/blabber-api/blabber/api/AgentInfo.js";
import { Accept } from "@ponygirls/blabber-api/blabber/api/Accept.js";
import { AttachRequest } from "@ponygirls/blabber-api/blabber/api/AttachRequest.js";
import { JoinRequest } from "@ponygirls/blabber-api/blabber/api/JoinRequest.js";
import { PostRequest } from "@ponygirls/blabber-api/blabber/api/PostRequest.js";
import { SayRequest } from "@ponygirls/blabber-api/blabber/api/SayRequest.js";
import { PRODUCTION_LIMITS } from "../../contract-suite/src/limits.ts";
import { openHttpBridge, type HttpBridge } from "../../contract-suite/src/memory/bridge.ts";
import { ManualScheduler, settle, TEST_EPOCH_MS } from "../../contract-suite/src/memory/clock.ts";
import type { LivePeer } from "../../contract-suite/src/memory/live.ts";
import { actorOf, type MemoryBlabber } from "../../contract-suite/src/memory/service.ts";
import { contractService, memoryProfile } from "../../contract-suite/src/memory/world.ts";
import { Api } from "../src/api.ts";
import type { LiveRuntime, SocketLike } from "../src/live.ts";
import type { Clock } from "../src/workspace.ts";

/** Timers of the page that run only when a case advances them. */
export class PageClock implements Clock {
  private time: number;
  private next = 1;
  private timers = new Map<number, { at: number; fn: () => void }>();
  constructor(start: number) { this.time = start; }
  now = (): number => this.time;
  setTimeout = (fn: () => void, ms: number): number => { const id = this.next++; this.timers.set(id, { at: this.time + ms, fn }); return id; };
  clearTimeout = (id: number): void => { this.timers.delete(id); };
  /** Moves the page's time forward, firing what falls due in order and letting its consequences run. */
  async advance(ms: number): Promise<void> {
    const end = this.time + ms;
    await turns();
    for (;;) {
      const due = [...this.timers.entries()].filter(([, timer]) => timer.at <= end).sort((a, b) => a[1].at - b[1].at || a[0] - b[0])[0];
      if (due === undefined) break;
      this.timers.delete(due[0]);
      this.time = due[1].at;
      due[1].fn();
      await turns();
    }
    this.time = end;
  }
  pending(): number { return this.timers.size; }
}

/** Enough event-loop turns for a chain of loopback HTTP requests to finish (each request is several turns). */
export async function turns(count = 50): Promise<void> {
  for (let index = 0; index < count; index++) await settle();
}

/** Waits for `holds`, one event-loop turn at a time; fails after `limit` turns. No timer is involved. */
export async function until(holds: () => boolean, what: string, limit = 20_000): Promise<void> {
  for (let turn = 0; turn < limit; turn++) {
    if (holds()) return;
    await new Promise<void>((resolve) => setImmediate(resolve));
  }
  throw new Error(`expected ${what}`);
}

export interface Person {
  account: string;
  session: string;
  /** The cookie the person's browser holds now (another sign-in in the same browser replaces it). */
  cookie: { value: string };
  api: Api;
}

/** What new sockets of the page meet: the service, nothing (the connection fails), or a service that never answers. */
export type Network = "up" | "down" | "silent";

export interface World {
  /** For the sockets opened from now on. */
  network: Network;
  scheduler: ManualScheduler;
  service: MemoryBlabber;
  bridge: HttpBridge;
  page: PageClock;
  signIn(account: string): Person;
  /** A runtime for the page's live socket of `person`: the service's socket model, the browser answering its heartbeat. */
  live(person: Person): LiveRuntime & { sockets: number };
  /** An agent session of `account` attached in `room`; returns a function that posts (the posts per minute are kept
   * by moving the service's clock a minute on when the limit is reached). */
  agent(account: string, nick: string, room: string): Promise<(body: string, to?: string[]) => Promise<number>>;
  /** The person joins and says something. */
  join(person: Person, room: string): Promise<void>;
  say(person: Person, room: string, body: string, to?: string[]): Promise<number>;
  close(): Promise<void>;
}

let requestIds = 0;
const MINUTE_MS = 60_000;
const requestId = (): string => `request-${++requestIds}`;

/** A fetch of the person's browser: its cookie and the page's origin on every request. `before` runs first and may
 * hold the request or fail it as the network would. */
export function browserFetch(cookie: { value: string }, origin: string, before: (body: string) => Promise<void> = async () => undefined): typeof fetch {
  return async (input, init) => {
    await before(typeof init?.body === "string" ? init.body : "");
    const headers = new Headers(init?.headers);
    headers.set("Cookie", `blabber-dev=${cookie.value}`);
    headers.set("Origin", origin);
    return fetch(input, { ...init, headers });
  };
}

export async function openWorld(): Promise<World> {
  const scheduler = new ManualScheduler(TEST_EPOCH_MS);
  const service = contractService(scheduler, memoryProfile("allowed"));
  const bridge = await openHttpBridge(service, PRODUCTION_LIMITS, 0, []);
  const page = new PageClock(TEST_EPOCH_MS);
  const tokens = new Map<string, string>();
  const token = (account: string): string => {
    const found = tokens.get(account);
    if (found !== undefined) return found;
    const issued = service.issueToken(account);
    tokens.set(account, issued);
    return issued;
  };
  const world: World = {
    network: "up", scheduler, service, bridge, page,
    signIn(account) {
      const cookie = { value: service.signIn(account, undefined) };
      return { account, session: cookie.value, cookie, api: new Api(browserFetch(cookie, bridge.origin), bridge.origin) };
    },
    live(person) {
      let sockets = 0;
      const runtime = {
        now: page.now, setTimeout: page.setTimeout, clearTimeout: page.clearTimeout,
        random: () => 0.5,
        nonce: () => `n${++sockets}-${page.now()}`,
        get sockets() { return sockets; },
        open: (): SocketLike => {
          sockets++;
          let ended = false;
          const socket: SocketLike = { readyState: 0, send: () => undefined, close: () => undefined, onopen: null, onmessage: null, onclose: null };
          if (world.network === "down") {
            setImmediate(() => { (socket as { readyState: number }).readyState = 3; socket.onclose?.({ code: 1006 }); });
            return socket;
          }
          if (world.network === "silent") {
            socket.close = () => { ended = true; };
            setImmediate(() => { if (ended) return; (socket as { readyState: number }).readyState = 1; socket.onopen?.(); });
            return socket;
          }
          const finish = (code: number) => {
            if (ended) return;
            ended = true;
            (socket as { readyState: number }).readyState = 3;
            setImmediate(() => socket.onclose?.({ code }));
          };
          const peer: LivePeer = {
            text: (text) => setImmediate(() => { if (!ended) socket.onmessage?.({ data: text }); }),
            // The browser answers the server's control pings itself.
            ping: (payload) => setImmediate(() => { if (!ended) endpoint.pong(payload); }),
            close: (code) => finish(code),
            drop: () => finish(1006),
          };
          const endpoint = service.openLive(service.liveCaller({ kind: "cookie", session: person.cookie.value, actor: undefined }), peer);
          socket.send = (text) => setImmediate(() => { if (!ended) endpoint.text(text, true); });
          socket.close = () => { if (ended) return; ended = true; (socket as { readyState: number }).readyState = 3; endpoint.close(); setImmediate(() => endpoint.ended()); };
          setImmediate(() => { if (ended) return; (socket as { readyState: number }).readyState = 1; socket.onopen?.(); });
          return socket;
        },
      };
      return runtime;
    },
    async agent(account, nick, room) {
      const client = service.sessionClient(token(account));
      const sessionKey = `pi:${account}-${nick}`;
      await client.attach(new AttachRequest(room, sessionKey, new AgentInfo(account, "host-1.example", "pi", `${account}-${nick}`, "model-x", "high"), nick, "", Accept.Room, undefined), new AbortController().signal);
      let posted = 0;
      return async (body, to = []) => {
        if (posted > 0 && posted % PRODUCTION_LIMITS.postsPerMinute === 0) await scheduler.advance(MINUTE_MS);
        posted++;
        return (await client.post(new PostRequest(room, sessionKey, to, body, undefined, requestId()), new AbortController().signal)).seq;
      };
    },
    async join(person, room) {
      await service.personClient(() => person.cookie.value, actor(person)).join(new JoinRequest(room, "", undefined), new AbortController().signal);
    },
    async say(person, room, body, to = []) {
      return (await service.personClient(() => person.cookie.value, actor(person)).say(new SayRequest(room, to, body, undefined, requestId()), new AbortController().signal)).seq;
    },
    async close() {
      service.close();
      await bridge.close();
    },
  };
  return world;
}

/** The contract's public actor value of the person's account. */
function actor(person: Person): string { return actorOf(person.account); }
