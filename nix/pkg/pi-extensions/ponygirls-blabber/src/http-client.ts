/**
 * The HTTP implementation of the client contract: generated DTOs through the
 * generated JSON codecs, a bearer token, no redirects.
 *
 * The token is read once per request series and dropped by any failure, so
 * the next request reads it again; it never appears in an error.
 */
import { BaboonCodecContext } from "@ponygirls/blabber-api/BaboonSharedRuntime.js";
import { Ack, Ack_JsonCodec } from "@ponygirls/blabber-api/blabber/api/Ack.js";
import { AttachRequest, AttachRequest_JsonCodec } from "@ponygirls/blabber-api/blabber/api/AttachRequest.js";
import { AttachResult, AttachResult_JsonCodec } from "@ponygirls/blabber-api/blabber/api/AttachResult.js";
import { DetachRequest, DetachRequest_JsonCodec } from "@ponygirls/blabber-api/blabber/api/DetachRequest.js";
import { Failure_JsonCodec } from "@ponygirls/blabber-api/blabber/api/Failure.js";
import { HistoryRequest, HistoryRequest_JsonCodec } from "@ponygirls/blabber-api/blabber/api/HistoryRequest.js";
import { HistoryResult, HistoryResult_JsonCodec } from "@ponygirls/blabber-api/blabber/api/HistoryResult.js";
import { PostRequest, PostRequest_JsonCodec } from "@ponygirls/blabber-api/blabber/api/PostRequest.js";
import { PostResult, PostResult_JsonCodec } from "@ponygirls/blabber-api/blabber/api/PostResult.js";
import { PullRequest, PullRequest_JsonCodec } from "@ponygirls/blabber-api/blabber/api/PullRequest.js";
import { PullResult, PullResult_JsonCodec } from "@ponygirls/blabber-api/blabber/api/PullResult.js";
import { RosterRequest, RosterRequest_JsonCodec } from "@ponygirls/blabber-api/blabber/api/RosterRequest.js";
import { RosterResult, RosterResult_JsonCodec } from "@ponygirls/blabber-api/blabber/api/RosterResult.js";
import { VersionInfo, VersionInfo_JsonCodec } from "@ponygirls/blabber-api/blabber/api/VersionInfo.js";
import { BlabberFailure, CLIENT_CODE, PROTOCOL_VERSION, clientFailure, type BlabberClient } from "./client.ts";
import { SettingsError } from "./settings.ts";
import type { Scheduler, Timing } from "./timing.ts";
import { isAck, isAttachResult, isFailure, isHistoryResult, isPostResult, isPullResult, isRosterResult, isVersionInfo, type Check } from "./wire.ts";

export const VERSION_HEADER = "X-Blabber-Version";
/** A pull of 50 bodies of 8 KiB is under half of this. */
const MAX_RESPONSE_BYTES = 2 * 1024 * 1024;
const MAX_FAILURE_DETAIL_CHARS = 500;
const MS_PER_SECOND = 1000;

export const ROUTES = {
  versions: "/api/versions",
  attach: "/api/v1/attach",
  detach: "/api/v1/detach",
  post: "/api/v1/post",
  pull: "/api/v1/pull",
  history: "/api/v1/history",
  roster: "/api/v1/roster",
} as const;

interface Codec<T> {
  encode(ctx: BaboonCodecContext, value: T): unknown;
  decode(ctx: BaboonCodecContext, json: unknown): T;
}

export interface HttpClientInit {
  /** Base URL without a trailing slash. */
  endpoint: string;
  /** Reads the token now. Throws `SettingsError` when it is unavailable. */
  readToken(): string;
  fetch: typeof fetch;
  timing: Timing;
  scheduler: Scheduler;
}

/** `Retry-After` in whole seconds; the date form is not interpreted. */
export function retryAfterMs(header: string | null): number | null {
  if (header === null || !/^\d{1,9}$/.test(header.trim())) return null;
  return Number(header.trim()) * MS_PER_SECOND;
}

/** The code of a failure response whose body is not a `Failure`. */
function codeOfStatus(status: number): string {
  if (status === 401) return "unauthorized";
  if (status === 403) return "forbidden";
  if (status === 429) return "rate-limited";
  if (status >= 500) return "unavailable";
  return CLIENT_CODE.invalidResponse;
}

export class HttpBlabberClient implements BlabberClient {
  private readonly init: HttpClientInit;
  private token: string | null = null;

  constructor(init: HttpClientInit) {
    this.init = init;
  }

  versions(signal: AbortSignal): Promise<VersionInfo> {
    return this.request("GET", ROUTES.versions, undefined, false, this.init.timing.requestDeadlineMs, signal, isVersionInfo, VersionInfo_JsonCodec.instance);
  }

  attach(request: AttachRequest, signal: AbortSignal): Promise<AttachResult> {
    return this.call(ROUTES.attach, AttachRequest_JsonCodec.instance, request, this.init.timing.requestDeadlineMs, signal, isAttachResult, AttachResult_JsonCodec.instance);
  }

  detach(request: DetachRequest, signal: AbortSignal): Promise<Ack> {
    return this.call(ROUTES.detach, DetachRequest_JsonCodec.instance, request, this.init.timing.requestDeadlineMs, signal, isAck, Ack_JsonCodec.instance);
  }

  post(request: PostRequest, signal: AbortSignal): Promise<PostResult> {
    return this.call(ROUTES.post, PostRequest_JsonCodec.instance, request, this.init.timing.requestDeadlineMs, signal, isPostResult, PostResult_JsonCodec.instance);
  }

  pull(request: PullRequest, signal: AbortSignal): Promise<PullResult> {
    const deadline = request.waitMs + this.init.timing.pollDeadlineSlackMs;
    return this.call(ROUTES.pull, PullRequest_JsonCodec.instance, request, deadline, signal, isPullResult, PullResult_JsonCodec.instance);
  }

  history(request: HistoryRequest, signal: AbortSignal): Promise<HistoryResult> {
    return this.call(ROUTES.history, HistoryRequest_JsonCodec.instance, request, this.init.timing.requestDeadlineMs, signal, isHistoryResult, HistoryResult_JsonCodec.instance);
  }

  roster(request: RosterRequest, signal: AbortSignal): Promise<RosterResult> {
    return this.call(ROUTES.roster, RosterRequest_JsonCodec.instance, request, this.init.timing.requestDeadlineMs, signal, isRosterResult, RosterResult_JsonCodec.instance);
  }

  private call<Q, R>(path: string, requestCodec: Codec<Q>, request: Q, deadlineMs: number, signal: AbortSignal, check: Check, responseCodec: Codec<R>): Promise<R> {
    return this.request("POST", path, requestCodec.encode(BaboonCodecContext.Default, request), true, deadlineMs, signal, check, responseCodec);
  }

  private async request<R>(method: "GET" | "POST", path: string, body: unknown, authenticated: boolean, deadlineMs: number,
    signal: AbortSignal, check: Check, codec: Codec<R>): Promise<R> {
    try {
      return await this.exchange(method, path, body, authenticated, deadlineMs, signal, check, codec);
    } catch (error) {
      // Never keep a token across a failure: the next request reads it again.
      this.token = null;
      if (error instanceof BlabberFailure) throw error;
      if (error instanceof SettingsError) throw clientFailure(CLIENT_CODE.invalidCredential, error.detail);
      throw error;
    }
  }

  private async exchange<R>(method: "GET" | "POST", path: string, body: unknown, authenticated: boolean, deadlineMs: number,
    signal: AbortSignal, check: Check, codec: Codec<R>): Promise<R> {
    if (signal.aborted) throw clientFailure(CLIENT_CODE.aborted, "the request was cancelled");
    const headers: Record<string, string> = { Accept: "application/json", [VERSION_HEADER]: PROTOCOL_VERSION };
    if (method === "POST") headers["Content-Type"] = "application/json";
    if (authenticated) {
      if (this.token === null) this.token = this.init.readToken();
      headers.Authorization = `Bearer ${this.token}`;
    }
    const deadline = new AbortController();
    const timer = this.init.scheduler.setTimeout(() => deadline.abort(), deadlineMs);
    const failed = (): BlabberFailure => signal.aborted
      ? clientFailure(CLIENT_CODE.aborted, "the request was cancelled")
      : clientFailure(CLIENT_CODE.network, deadline.signal.aborted ? "no response before the deadline" : "the request failed");
    try {
      let response: Response;
      try {
        response = await this.init.fetch(`${this.init.endpoint}${path}`, {
          method, headers, redirect: "manual", signal: AbortSignal.any([signal, deadline.signal]),
          ...(method === "POST" ? { body: JSON.stringify(body) } : {}),
        });
      } catch {
        throw failed();
      }
      if (response.status >= 300 && response.status < 400) {
        await response.body?.cancel();
        throw new BlabberFailure(CLIENT_CODE.redirectRefused, "the server answered with a redirect", response.status, null);
      }
      let text: string;
      try {
        text = await readBounded(response);
      } catch (error) {
        if (error instanceof BlabberFailure) throw error;
        throw failed();
      }
      let json: unknown;
      try {
        json = JSON.parse(text);
      } catch {
        json = undefined;
      }
      if (!response.ok) {
        const retryAfter = retryAfterMs(response.headers.get("retry-after"));
        if (!isFailure(json)) throw new BlabberFailure(codeOfStatus(response.status), `HTTP ${response.status} without a failure body`, response.status, retryAfter);
        const failure = Failure_JsonCodec.instance.decode(BaboonCodecContext.Default, json);
        throw new BlabberFailure(failure.code, failure.message.slice(0, MAX_FAILURE_DETAIL_CHARS), response.status, retryAfter);
      }
      if (!check(json)) throw new BlabberFailure(CLIENT_CODE.invalidResponse, "the response does not match contract 0.1.0", response.status, null);
      return codec.decode(BaboonCodecContext.Default, json);
    } finally {
      this.init.scheduler.clearTimeout(timer);
    }
  }
}

async function readBounded(response: Response): Promise<string> {
  const declared = response.headers.get("content-length");
  if (declared !== null && /^\d+$/.test(declared) && Number(declared) > MAX_RESPONSE_BYTES) {
    await response.body?.cancel();
    throw new BlabberFailure(CLIENT_CODE.invalidResponse, "the response exceeds the size limit", response.status, null);
  }
  if (response.body === null) return "";
  const reader = response.body.getReader();
  const chunks: Uint8Array[] = [];
  let size = 0;
  for (;;) {
    const part = await reader.read();
    if (part.done) break;
    size += part.value.length;
    if (size > MAX_RESPONSE_BYTES) {
      await reader.cancel();
      throw new BlabberFailure(CLIENT_CODE.invalidResponse, "the response exceeds the size limit", response.status, null);
    }
    chunks.push(part.value);
  }
  return new TextDecoder("utf-8").decode(Buffer.concat(chunks));
}
