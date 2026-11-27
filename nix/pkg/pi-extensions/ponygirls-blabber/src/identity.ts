/**
 * Agent identification (`AgentInfo` of the contract): what this session
 * reports about itself at attach, and how the self-reports of others are
 * shown. The server does not verify these values; nothing here or elsewhere
 * in the extension decides anything by them.
 */
import { AgentInfo } from "@ponygirls/blabber-api/blabber/api/AgentInfo.js";
import { HARNESS } from "./client.ts";

/** The server's patterns. `username`, `hostname`, `model` and `effort` may also be empty. */
export const AGENT_PATTERN = {
  username: /^[A-Za-z0-9._@-]{1,64}$/,
  hostname: /^[A-Za-z0-9.-]{1,253}$/,
  harness: /^[a-z0-9-]{1,16}$/,
  sessionId: /^[A-Za-z0-9._-]{1,128}$/,
  model: /^[A-Za-z0-9._:/@+-]{1,200}$/,
  effort: /^[a-z0-9-]{1,16}$/,
} as const;

export type OptionalAgentField = "username" | "hostname" | "model" | "effort";
export const OPTIONAL_AGENT_FIELDS: readonly OptionalAgentField[] = ["username", "hostname", "model", "effort"];
const SESSION_SHOWN_CHARS = 8;
const UNKNOWN = "?";

/** What the session can tell about itself right now; null where it cannot. */
export type IdentitySource = Readonly<Record<OptionalAgentField, string | null>>;

export interface Unreported {
  field: OptionalAgentField;
  reason: "unavailable" | "malformed";
}

export interface SelfIdentity {
  agent: AgentInfo;
  /** The values sent as the empty string, and why. */
  unreported: Unreported[];
}

/**
 * A value that is unavailable or does not match the server's pattern is sent
 * as the empty string, so that attach never fails because of it.
 */
export function selfIdentity(sessionId: string, source: IdentitySource): SelfIdentity {
  const unreported: Unreported[] = [];
  const value = (field: OptionalAgentField): string => {
    const raw = source[field];
    if (raw === null || raw === "") {
      unreported.push({ field, reason: "unavailable" });
      return "";
    }
    if (!AGENT_PATTERN[field].test(raw)) {
      unreported.push({ field, reason: "malformed" });
      return "";
    }
    return raw;
  };
  const agent = new AgentInfo(value("username"), value("hostname"), HARNESS, sessionId, value("model"), value("effort"));
  return { agent, unreported };
}

export function sameAgent(a: AgentInfo, b: AgentInfo): boolean {
  return a.username === b.username && a.hostname === b.hostname && a.harness === b.harness && a.sessionId === b.sessionId && a.model === b.model && a.effort === b.effort;
}

/** Distinguishes the snapshots of one batch. */
export function agentKey(agent: AgentInfo): string {
  return JSON.stringify([agent.username, agent.hostname, agent.harness, agent.sessionId, agent.model, agent.effort]);
}

/** Empty: null. Matching its pattern: the value. Anything else: `?`. */
function shown(value: string, pattern: RegExp, required: boolean): string | null {
  if (value === "") return required ? UNKNOWN : null;
  return pattern.test(value) ? value : UNKNOWN;
}

/** The validated parts of a self-report, each null when the client reported nothing. */
export interface AgentParts {
  harness: string;
  /** `alice@build01`, `alice` or `@build01`. */
  location: string | null;
  model: string | null;
  effort: string | null;
  /** The session id as given, or `?`. */
  session: string;
}

export function agentParts(agent: AgentInfo): AgentParts {
  const username = shown(agent.username, AGENT_PATTERN.username, false);
  const hostname = shown(agent.hostname, AGENT_PATTERN.hostname, false);
  return {
    // The patterns admit no space and none of the punctuation the lines below add, so a value cannot pass for another part.
    harness: shown(agent.harness, AGENT_PATTERN.harness, true)!,
    location: username === null && hostname === null ? null : hostname === null ? username : `${username === null ? "" : username}@${hostname}`,
    model: shown(agent.model, AGENT_PATTERN.model, false),
    effort: shown(agent.effort, AGENT_PATTERN.effort, false),
    session: shown(agent.sessionId, AGENT_PATTERN.sessionId, true)!,
  };
}

/**
 * The last characters: a Pi session id is a UUIDv7, whose leading digits are a
 * timestamp that sessions started within days of each other share.
 */
function shortSession(session: string): string {
  return session.slice(-SESSION_SHOWN_CHARS);
}

/**
 * `pi on alice@build01, model anthropic/claude-opus-5-5 (high), session e3f4a5b6`,
 * without the parts that were not reported. `fullSession` shows the whole session id.
 */
export function describeAgent(agent: AgentInfo, fullSession: boolean): string {
  const parts = agentParts(agent);
  const sections = [parts.location === null ? parts.harness : `${parts.harness} on ${parts.location}`];
  if (parts.model !== null) sections.push(`model ${parts.model}${parts.effort === null ? "" : ` (${parts.effort})`}`);
  else if (parts.effort !== null) sections.push(`effort ${parts.effort}`);
  sections.push(`session ${fullSession ? parts.session : shortSession(parts.session)}`);
  return sections.join(", ");
}

/**
 * `pi · alice@build01 · anthropic/claude-opus-5-5 (high)`: harness, user and
 * host, model and effort, without the parts that were not reported. The
 * session id is left to `who`.
 */
export function agentSummary(agent: AgentInfo): string {
  return agentSummaryParts(agent).join(" · ");
}

/** The parts of `agentSummary`, each shown whole. */
export function agentSummaryParts(agent: AgentInfo): string[] {
  const parts = agentParts(agent);
  const sections = [parts.harness];
  if (parts.location !== null) sections.push(parts.location);
  if (parts.model !== null) sections.push(`${parts.model}${parts.effort === null ? "" : ` (${parts.effort})`}`);
  else if (parts.effort !== null) sections.push(`(${parts.effort})`);
  return sections;
}

/** The roster columns between handle and presence: harness, `username@hostname`, `model (effort)`, `session <last 8>`. */
export function rosterAgentColumns(agent: AgentInfo): string[] {
  const parts = agentParts(agent);
  const columns = [parts.harness];
  if (parts.location !== null) columns.push(parts.location);
  if (parts.model !== null) columns.push(`${parts.model}${parts.effort === null ? "" : ` (${parts.effort})`}`);
  else if (parts.effort !== null) columns.push(`(${parts.effort})`);
  columns.push(`session ${shortSession(parts.session)}`);
  return columns;
}

const REASON_TEXT: Readonly<Record<Unreported["reason"], string>> = {
  unavailable: "not available",
  malformed: "does not match the server's pattern",
};

/** `model (not available), hostname (does not match the server's pattern)`. */
export function unreportedText(unreported: readonly Unreported[]): string {
  return unreported.map((item) => `${item.field} (${REASON_TEXT[item.reason]})`).join(", ");
}
