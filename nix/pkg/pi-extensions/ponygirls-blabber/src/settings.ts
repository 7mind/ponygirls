/**
 * Connection settings: the defaults file `blabber.json` in Pi's agent
 * directory and the runtime overrides `BLABBER_URL`, `BLABBER_TOKEN`,
 * `BLABBER_TOKEN_FILE`. Nothing here opens a connection, and no message of
 * this module contains a token.
 */
import { closeSync, constants, fstatSync, openSync, readSync } from "node:fs";
import { isAbsolute } from "node:path";

export const DEFAULTS_FILENAME = "blabber.json";
export const DEFAULTS_VERSION = 1;
/** A token is 43 base64url characters (32 bytes). */
export const TOKEN_PATTERN = /^[A-Za-z0-9_-]{43}$/;
const DEFAULTS_KEYS = ["version", "endpoint", "tokenFile", "allowInsecureHttp"] as const;
const MAX_ENDPOINT_CHARS = 2048;
/** A token, its optional LF and one more byte, so that an oversized file is seen as such. */
const TOKEN_FILE_READ_BYTES = 45;
const LOOPBACK_HOSTS: ReadonlySet<string> = new Set(["127.0.0.1", "[::1]", "localhost"]);
const LOOPBACK_SUFFIX = ".localhost";

export const SETTINGS_CODE = {
  invalidDefaults: "invalid-defaults",
  invalidEndpoint: "invalid-endpoint",
  insecureTransport: "insecure-transport",
  ambiguousCredentials: "ambiguous-credentials",
  missingEndpoint: "missing-endpoint",
  missingCredential: "missing-credential",
  invalidCredential: "invalid-credential",
} as const;

export class SettingsError extends Error {
  readonly code: string;
  readonly detail: string;
  constructor(code: string, detail: string) {
    super(`${code}: ${detail}`);
    this.name = "SettingsError";
    this.code = code;
    this.detail = detail;
  }
}

export interface ConnectionDefaults {
  endpoint: string;
  tokenFile: string;
  allowInsecureHttp: boolean;
}

export type Credential = { kind: "literal"; token: string } | { kind: "file"; path: string };

export interface Connection {
  /** Normalized base URL without a trailing slash; routes are appended to it. */
  endpoint: string;
  credential: Credential;
}

export type SettingsResolution =
  | { kind: "unconfigured" }
  | { kind: "error"; code: string; detail: string }
  | { kind: "ready"; connection: Connection };

/** The variables that override the defaults file. An empty value is unset. */
export interface SettingsEnvironment {
  readonly BLABBER_URL?: string;
  readonly BLABBER_TOKEN?: string;
  readonly BLABBER_TOKEN_FILE?: string;
}

export function parseDefaults(text: string): ConnectionDefaults {
  let raw: unknown;
  try {
    raw = JSON.parse(text);
  } catch {
    throw new SettingsError(SETTINGS_CODE.invalidDefaults, "the defaults file is not JSON");
  }
  if (typeof raw !== "object" || raw === null || Array.isArray(raw)) throw new SettingsError(SETTINGS_CODE.invalidDefaults, "the defaults file must hold one JSON object");
  const row = raw as Record<string, unknown>;
  const known: readonly string[] = DEFAULTS_KEYS;
  const unknown = Object.keys(row).filter((key) => !known.includes(key));
  if (unknown.length > 0) throw new SettingsError(SETTINGS_CODE.invalidDefaults, `unknown key${unknown.length === 1 ? "" : "s"} ${unknown.map((key) => JSON.stringify(key)).join(", ")}`);
  const missing = DEFAULTS_KEYS.filter((key) => !Object.hasOwn(row, key));
  if (missing.length > 0) throw new SettingsError(SETTINGS_CODE.invalidDefaults, `missing key${missing.length === 1 ? "" : "s"} ${missing.join(", ")}`);
  if (row.version !== DEFAULTS_VERSION) throw new SettingsError(SETTINGS_CODE.invalidDefaults, `version must be ${DEFAULTS_VERSION}`);
  if (typeof row.endpoint !== "string") throw new SettingsError(SETTINGS_CODE.invalidDefaults, "endpoint must be a string");
  if (typeof row.tokenFile !== "string") throw new SettingsError(SETTINGS_CODE.invalidDefaults, "tokenFile must be a string");
  if (typeof row.allowInsecureHttp !== "boolean") throw new SettingsError(SETTINGS_CODE.invalidDefaults, "allowInsecureHttp must be true or false");
  return { endpoint: row.endpoint, tokenFile: row.tokenFile, allowInsecureHttp: row.allowInsecureHttp };
}

/** Said instead of an endpoint that holds a percent sign; does not repeat it. */
export const ENDPOINT_HAS_PERCENT = "the endpoint must not contain a percent sign: it is an origin with an optional plain path prefix";

function isLoopback(hostname: string): boolean {
  const host = hostname.toLowerCase();
  return LOOPBACK_HOSTS.has(host) || host.endsWith(LOOPBACK_SUFFIX);
}

/** `https:` always; `http:` only to a loopback host or with the explicit opt-in. No credentials, query, fragment or percent sign. */
export function normalizeEndpoint(value: string, allowInsecureHttp: boolean): string {
  if (value.length > MAX_ENDPOINT_CHARS || /[\x00-\x20\x7f\\]/.test(value)) throw new SettingsError(SETTINGS_CODE.invalidEndpoint, "the endpoint is not a URL");
  // WHATWG parsing drops an empty query or fragment, so their markers are refused in the text.
  if (value.includes("?") || value.includes("#")) throw new SettingsError(SETTINGS_CODE.invalidEndpoint, "the endpoint must not carry a query or a fragment");
  // No legitimate endpoint needs an escape, and one that cannot be decoded would hide a token encoded beside it.
  if (value.includes("%")) throw new SettingsError(SETTINGS_CODE.invalidEndpoint, ENDPOINT_HAS_PERCENT);
  let url: URL;
  try {
    url = new URL(value);
  } catch {
    throw new SettingsError(SETTINGS_CODE.invalidEndpoint, "the endpoint is not a URL");
  }
  if (url.protocol !== "https:" && url.protocol !== "http:") throw new SettingsError(SETTINGS_CODE.invalidEndpoint, "the endpoint must be an https: or http: URL");
  if (url.username !== "" || url.password !== "" || value.slice(value.indexOf("//") + 2).split("/")[0]!.includes("@")) {
    throw new SettingsError(SETTINGS_CODE.invalidEndpoint, "the endpoint must not carry credentials");
  }
  if (url.protocol === "http:" && !isLoopback(url.hostname) && !allowInsecureHttp) {
    throw new SettingsError(SETTINGS_CODE.insecureTransport, "plain http is allowed only to a loopback host or with allowInsecureHttp set to true in the defaults file");
  }
  const normalized = `${url.origin}${url.pathname.replace(/\/+$/, "")}`;
  // The parser escapes characters it does not take as they are (non-ASCII, quotes, braces): that is no plain path either.
  if (normalized.includes("%")) throw new SettingsError(SETTINGS_CODE.invalidEndpoint, ENDPOINT_HAS_PERCENT);
  return normalized;
}

/** The token-file codec: exactly one token and at most one trailing LF. */
export function decodeTokenFile(content: string): string {
  const token = content.endsWith("\n") ? content.slice(0, -1) : content;
  if (!TOKEN_PATTERN.test(token)) throw new SettingsError(SETTINGS_CODE.invalidCredential, "the token file must hold exactly 43 base64url characters and at most one trailing line feed");
  return token;
}

function validLiteralToken(token: string): string {
  if (!TOKEN_PATTERN.test(token)) throw new SettingsError(SETTINGS_CODE.invalidCredential, "BLABBER_TOKEN must be exactly 43 base64url characters");
  return token;
}

function validTokenPath(path: string, name: string): string {
  if (!isAbsolute(path) || /[\x00-\x1f\x7f]/.test(path)) throw new SettingsError(SETTINGS_CODE.invalidCredential, `${name} must be an absolute path`);
  return path;
}

function nonEmpty(value: string | undefined): string | null {
  return value === undefined || value === "" ? null : value;
}

/**
 * `defaultsText` is the content of the defaults file, or null when there is
 * none. Without a file and without any override the service is unconfigured.
 */
export function resolveConnection(defaultsText: string | null, env: SettingsEnvironment): SettingsResolution {
  try {
    const url = nonEmpty(env.BLABBER_URL);
    const token = nonEmpty(env.BLABBER_TOKEN);
    const tokenFile = nonEmpty(env.BLABBER_TOKEN_FILE);
    if (token !== null && tokenFile !== null) {
      throw new SettingsError(SETTINGS_CODE.ambiguousCredentials, "BLABBER_TOKEN and BLABBER_TOKEN_FILE are both set; unset one of them");
    }
    if (defaultsText === null && url === null && token === null && tokenFile === null) return { kind: "unconfigured" };
    const defaults = defaultsText === null ? null : parseDefaults(defaultsText);
    const endpointText = url !== null ? url : defaults !== null ? defaults.endpoint : null;
    if (endpointText === null) throw new SettingsError(SETTINGS_CODE.missingEndpoint, "a token is set but no endpoint; set BLABBER_URL or create the defaults file");
    const endpoint = normalizeEndpoint(endpointText, defaults !== null && defaults.allowInsecureHttp);
    let credential: Credential;
    if (token !== null) credential = { kind: "literal", token: validLiteralToken(token) };
    else if (tokenFile !== null) credential = { kind: "file", path: validTokenPath(tokenFile, "BLABBER_TOKEN_FILE") };
    else if (defaults !== null) credential = { kind: "file", path: validTokenPath(defaults.tokenFile, "tokenFile") };
    else throw new SettingsError(SETTINGS_CODE.missingCredential, "BLABBER_URL is set but no token; set BLABBER_TOKEN_FILE or BLABBER_TOKEN, or create the defaults file");
    return { kind: "ready", connection: { endpoint, credential } };
  } catch (error) {
    if (error instanceof SettingsError) return { kind: "error", code: error.code, detail: error.detail };
    throw error;
  }
}

/**
 * Reads the token file now; the caller decides how long the value lives.
 * The file is opened without blocking: opening a FIFO without a writer would
 * otherwise stop Pi's event loop. Anything but a regular file is refused.
 */
export function readTokenFile(path: string): string {
  let fd: number;
  try {
    fd = openSync(path, constants.O_RDONLY | constants.O_NONBLOCK);
  } catch {
    throw new SettingsError(SETTINGS_CODE.invalidCredential, "the token file cannot be opened");
  }
  try {
    if (!fstatSync(fd).isFile()) throw new SettingsError(SETTINGS_CODE.invalidCredential, "the token file is not a regular file");
    const buffer = Buffer.alloc(TOKEN_FILE_READ_BYTES);
    let size = 0;
    for (;;) {
      const read = readSync(fd, buffer, size, buffer.length - size, null);
      if (read === 0) break;
      size += read;
      if (size === buffer.length) break;
    }
    return decodeTokenFile(buffer.subarray(0, size).toString("latin1"));
  } catch (error) {
    if (error instanceof SettingsError) throw error;
    throw new SettingsError(SETTINGS_CODE.invalidCredential, "the token file cannot be read");
  } finally {
    closeSync(fd);
  }
}

export function readToken(credential: Credential): string {
  return credential.kind === "literal" ? credential.token : readTokenFile(credential.path);
}

/** Said instead of the endpoint when it carries the credential; repeats neither. */
export const ENDPOINT_CARRIES_CREDENTIAL = "the endpoint contains the credential; set an endpoint without it and replace the token";
/** Said instead of the token file's path when it carries the credential; repeats neither. */
export const TOKEN_PATH_CARRIES_CREDENTIAL = "the token file's path contains the credential; keep the token in a file whose path does not contain it, and replace the token";
const NOT_TOKEN_CHARACTERS = /[^A-Za-z0-9_-]/g;

/**
 * Whether the endpoint carries the token, as typed or percent-decoded. As in
 * the response check, every character a token cannot contain is dropped
 * first, so separators cannot hide it; the comparison ignores case because
 * URL normalization lowercases the host.
 */
export function endpointCarriesToken(endpoint: string, token: string): boolean {
  const forms = [endpoint];
  try {
    forms.push(decodeURIComponent(endpoint));
  } catch {
    // A malformed escape decodes to nothing; the text as typed is still compared.
  }
  const needle = token.toLowerCase();
  return forms.some((form) => form.replace(NOT_TOKEN_CHARACTERS, "").toLowerCase().includes(needle));
}

/**
 * A ready resolution whose token can be read now and is part of neither the
 * endpoint nor the token file's path; otherwise the error, without the
 * endpoint, the path or the token in it. This runs before either is shown,
 * requested or recorded.
 */
export function requireUsableCredential(resolution: SettingsResolution, read: (credential: Credential) => string): SettingsResolution {
  if (resolution.kind !== "ready") return resolution;
  let token: string;
  try {
    token = read(resolution.connection.credential);
  } catch (error) {
    if (error instanceof SettingsError) return { kind: "error", code: error.code, detail: error.detail };
    throw error;
  }
  if (endpointCarriesToken(resolution.connection.endpoint, token)) return { kind: "error", code: SETTINGS_CODE.invalidEndpoint, detail: ENDPOINT_CARRIES_CREDENTIAL };
  // The path is shown by /blabber; one that carries the token is refused like such an endpoint, by the same comparison.
  const credential = resolution.connection.credential;
  if (credential.kind === "file" && endpointCarriesToken(credential.path, token)) return { kind: "error", code: SETTINGS_CODE.invalidCredential, detail: TOKEN_PATH_CARRIES_CREDENTIAL };
  return resolution;
}

/**
 * Whether an endpoint saved in a state entry passes today's rules: it is its
 * own normalized form and does not carry the token. One that fails is never
 * shown and counts as another endpoint than any the settings name.
 */
export function savedEndpointUsable(endpoint: string, token: string): boolean {
  try {
    return normalizeEndpoint(endpoint, true) === endpoint && !endpointCarriesToken(endpoint, token);
  } catch (error) {
    if (error instanceof SettingsError) return false;
    throw error;
  }
}

/** What `/blabber` prints when nothing is configured. */
export function configurationHelp(defaultsPath: string): string {
  return [
    "Blabber is not configured.",
    `Create ${defaultsPath} with`,
    `  {"version":1,"endpoint":"https://blabber.example","tokenFile":"/absolute/path/to/token","allowInsecureHttp":false}`,
    "or set BLABBER_URL together with BLABBER_TOKEN_FILE (or BLABBER_TOKEN) before starting Pi.",
    "The token file holds the 43-character token and at most one trailing line feed.",
  ].join("\n");
}
