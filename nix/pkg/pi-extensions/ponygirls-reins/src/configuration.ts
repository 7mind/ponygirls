import { isAbsolute } from "node:path";
import type { Credentials } from "./bridge.ts";

export interface OperatorEnvironment {
  readonly PI_REINS_URL?: string;
  readonly PI_REINS_TOKEN_FILE?: string;
  readonly PI_SUBAGENTS_WORKER?: string;
  readonly PI_SUBAGENTS_AGENT_ID?: string;
  readonly PI_SESSION_ID?: string;
}

export function childProcess(env: OperatorEnvironment): boolean {
  return env.PI_SUBAGENTS_WORKER !== undefined || env.PI_SUBAGENTS_AGENT_ID !== undefined || env.PI_SESSION_ID !== undefined;
}

export interface TokenFile { readPrivate(path: string): string }

export function serverOrigin(base: string | undefined): string | null {
  if (!base) return null;
  // Match the supplied authority before URL normalization (e.g. 127.1, dot segments).
  const match = /^(https?):\/\/(\[[a-f\d:.]+\]|[a-z\d.-]+)(?::\d+)?\/?$/i.exec(base);
  if (match === null || !URL.canParse(base)) return null;
  const url = new URL(base);
  if (url.port === "0" || (url.protocol === "http:" && match[2] !== "127.0.0.1" && match[2] !== "[::1]")) return null;
  return url.origin;
}

export function credentials(env: OperatorEnvironment, file: TokenFile): (() => Credentials) | null {
  const { PI_REINS_URL: base, PI_REINS_TOKEN_FILE: path } = env;
  if (base === undefined && path === undefined) return null;
  return () => {
    try {
      const origin = serverOrigin(base);
      if (!path || !isAbsolute(path) || origin === null) throw new Error();
      const url = new URL(origin);
      url.protocol = url.protocol === "https:" ? "wss:" : "ws:";
      url.pathname = "/api/v1/bridge";
      const raw = file.readPrivate(path);
      if (!/^[\w-]{43}\n?$/.test(raw)) throw new Error();
      return { url: url.href, token: raw.slice(0, 43) };
    } catch { throw new Error("Invalid Reins configuration"); }
  };
}
