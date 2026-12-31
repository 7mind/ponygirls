/**
 * HTTP from the driver to the rendered proxy (or, for comparison only, straight to the backend): raw requests with an
 * exact `Host`, a `fetch` over them for the contract suite's clients, and the account plane of the shared module
 * (`shared/service-auth/README.md`, "Account HTTP protocol v1"). Each device of the driver connects from a loopback
 * address of its own (127.0.0.N): the proxy forwards it as `X-Forwarded-For`, which the server takes from its local
 * proxy, so that the server's per-client limit of sign-in attempts (ten a minute; one that ends signed in does not count)
 * counts each device apart, as it counts clients in use. Chromium's pages connect from 127.0.0.1.
 */
import { request as httpRequest } from "node:http";
import { randomBytes } from "node:crypto";
import { UEBA_MEDIA_TYPE } from "@ponygirls/blabber-api/BaboonSharedRuntime.js";
import { decodeAccountResponse, encodeAccountRequest } from "../../../shared/account-web/account-ueba.js";
import { httpPersonClient, httpSessionClient, MAX_RESPONSE_BYTES, PLAIN_HTTP_COOKIE } from "../../contract-suite/src/http.ts";
import type { PersonClient, SessionClient } from "../../contract-suite/src/client.ts";
import type { Secrets } from "./secrets.ts";

const DEADLINE_MS = 60_000;
export const ACCOUNT_API = "/api/account/v1";

/** Validate the JS module's output before passing it on to Node or a browser tab. */
export function accountBytes(method: string, path: string, body: unknown): Uint8Array {
  const bytes = encodeAccountRequest(method, path, body);
  if (!(bytes instanceof Uint8Array)) throw new Error("expected a binary account request");
  return bytes;
}

export interface RawResponse { status: number; headers: Array<[string, string]>; body: Buffer<ArrayBuffer> }

/** One request on its own connection to 127.0.0.1:`port` with exactly the headers given (`Host` included). */
export function raw(port: number, method: string, path: string, headers: Record<string, string>, body: Uint8Array | null,
  localAddress = "127.0.0.1"): Promise<RawResponse> {
  return new Promise((resolve, reject) => {
    const request = httpRequest({ host: "127.0.0.1", port, method, path, localAddress, setHost: false, timeout: DEADLINE_MS,
      headers: { ...headers, ...(body === null ? {} : { "Content-Length": String(body.byteLength) }) } }, (response) => {
      const chunks: Buffer[] = [];
      let size = 0;
      response.on("data", (chunk: Buffer) => {
        size += chunk.length;
        if (size > MAX_RESPONSE_BYTES) response.destroy(new Error("oversized HTTP reply"));
        else chunks.push(chunk);
      });
      response.on("end", () => {
        const pairs: Array<[string, string]> = [];
        for (let i = 0; i < response.rawHeaders.length; i += 2) pairs.push([response.rawHeaders[i]!, response.rawHeaders[i + 1]!]);
        resolve({ status: response.statusCode ?? 0, headers: pairs, body: Buffer.concat(chunks) });
      });
      response.on("error", reject);
    });
    request.on("timeout", () => request.destroy(new Error(`${method} ${path.split("?")[0]}: no answer within the deadline`)));
    request.on("error", reject);
    if (body !== null) request.write(body);
    request.end();
  });
}

export const header = (response: RawResponse, name: string): string[] =>
  response.headers.filter(([key]) => key.toLowerCase() === name.toLowerCase()).map(([, value]) => value);

/** No media sniffing: a proxy's reply is not a service error. */
export function uebaBody(response: RawResponse): Buffer {
  const types = header(response, "Content-Type");
  if (types.length !== 1 || types[0]!.toLowerCase() !== UEBA_MEDIA_TYPE) throw new Error(`expected a UEBA reply (status ${response.status})`);
  return response.body;
}

/** A `fetch` for the contract suite's clients: every request to the proxy from `localAddress`, `Host` from the URL. */
export function proxyFetch(port: number, localAddress: string): typeof fetch {
  return (async (input: string | URL | Request, init?: RequestInit) => {
    const url = new URL(String(input));
    const headers: Record<string, string> = { Host: url.host };
    for (const [key, value] of Object.entries((init?.headers ?? {}) as Record<string, string>)) headers[key] = value;
    const body = init?.body ?? null;
    if (body !== null && !(body instanceof Uint8Array)) throw new Error("expected a binary request");
    const answer = await raw(port, init?.method ?? "GET", url.pathname + url.search, headers, body, localAddress);
    const responseHeaders = new Headers();
    for (const [key, value] of answer.headers) responseHeaders.append(key, value);
    return new Response(answer.status === 204 || answer.status === 101 ? null : answer.body, { status: answer.status, headers: responseHeaders });
  }) as typeof fetch;
}

let addresses = 1;
/** The loopback addresses a run can give its devices (127.0.0.2 to 127.255.255.254; 127.0.0.1 is Chromium's). */
const LAST_ADDRESS = 0xfffffe;
/** A loopback address no device of the run used before. */
export function nextAddress(): string {
  addresses += 1;
  if (addresses > LAST_ADDRESS) throw new Error("the run used every loopback address");
  return `127.${(addresses >> 16) & 0xff}.${(addresses >> 8) & 0xff}.${addresses & 0xff}`;
}

export class AccountFailure extends Error {
  constructor(readonly status: number, readonly code: string | null, what: string) { super(`${what}: status ${status}${code === null ? "" : `, ${code}`}`); }
}

export interface AccountUser { id: string; login: string; displayName: string; actor: string }

/** A browser session held by the driver (a device of its own): its cookie, its account's actor, its clients. */
export class Device {
  cookie: string | null = null;
  user: AccountUser | null = null;
  constructor(readonly origin: string, readonly port: number, readonly address: string, private readonly secrets: Secrets) {}

  private headers(actor: boolean): Record<string, string> {
    return { Host: new URL(this.origin).host, Accept: UEBA_MEDIA_TYPE, "X-Account-Request": "1", Origin: this.origin,
      ...(this.cookie === null ? {} : { Cookie: `${PLAIN_HTTP_COOKIE}=${this.cookie}` }),
      ...(actor && this.user !== null ? { "X-Account-Actor": this.user.actor } : {}) };
  }

  private take(response: RawResponse): void {
    for (const value of header(response, "Set-Cookie")) {
      const match = new RegExp(`^${PLAIN_HTTP_COOKIE}=([^;]*)`).exec(value);
      if (match !== null) this.cookie = match[1] === "" ? null : this.secrets.add(match[1]!);
    }
  }

  /** An account-plane request; a failure becomes an `AccountFailure` naming the path's operation, never a value. */
  async account(method: string, path: string, body: unknown | null, what: string, actor = true): Promise<unknown> {
    const route = ACCOUNT_API + path;
    const response = await raw(this.port, method, route, { ...this.headers(actor), ...(body === null ? {} : { "Content-Type": UEBA_MEDIA_TYPE }) },
      body === null ? null : accountBytes(method, route, body), this.address);
    const result = decodeAccountResponse(method, route, response.status, uebaBody(response));
    this.take(response);
    if (response.status !== 200) {
      const code = (result as { error?: { code?: string } }).error?.code ?? null;
      throw new AccountFailure(response.status, code, what);
    }
    return result;
  }

  async signIn(login: string, password: string, totp?: string): Promise<AccountUser> {
    const result = await this.account("POST", "/login", totp === undefined ? { login, password } : { login, password, totp }, `sign-in of ${login}`, false) as { user: AccountUser };
    this.user = result.user;
    return result.user;
  }
  async signOut(): Promise<void> { await this.read(); await this.account("POST", "/logout", {}, "sign-out"); this.user = null; }
  /** `GET /api/account/v1`: the account, its tokens. */
  async read(): Promise<{ user: AccountUser; tokens: Array<{ id: string; name: string; revoked: boolean }> }> {
    const result = await this.account("GET", "", null, "account read", false) as { user: AccountUser; tokens: Array<{ id: string; name: string; revoked: boolean }> };
    this.user = result.user;
    return result;
  }
  async issueToken(name: string): Promise<{ id: string; secret: string }> {
    await this.read();
    const result = await this.account("POST", "/tokens", { name, scopes: ["api"] }, "token issue") as { token: { id: string }; secret: string };
    return { id: result.token.id, secret: this.secrets.add(result.secret) };
  }
  async revokeToken(id: string): Promise<void> { await this.read(); await this.account("POST", `/tokens/${encodeURIComponent(id)}/revoke`, {}, "token revocation"); }
  /** The administrator's operations (`/admin/…`), with the actor of a fresh profile read as the shared client does. */
  async admin(path: string, body: unknown, what: string): Promise<unknown> {
    const profile = await this.account("GET", "/profile", null, "profile read", false) as { user: AccountUser };
    this.user = profile.user;
    return this.account("POST", `/admin${path}`, body, what);
  }

  person(): PersonClient {
    if (this.user === null) throw new Error("the device is not signed in");
    return httpPersonClient({ origin: this.origin, cookie: () => `${PLAIN_HTTP_COOKIE}=${this.cookie ?? ""}`, actor: this.user.actor, fetch: proxyFetch(this.port, this.address) });
  }
}

export function sessionClient(origin: string, port: number, token: string): SessionClient {
  return httpSessionClient({ origin, token, fetch: proxyFetch(port, nextAddress()) });
}
/** A request id for `say` and `post`. */
export const requestId = (): string => randomBytes(12).toString("hex");

