import type { ScopedSettingsSnapshot } from "@ponygirls/pi-settings";
import { formatAgo, shortId, type Fact, type FactsState, type PonySummary, type UiState } from "@ponygirls/pi-ui";
import { actionLabel, type RemoteAction } from "./activity.ts";
import type { ConnectionStatus } from "./bridge.ts";
import { permission, type Access } from "./settings.ts";

export interface Reading {
  readonly connection: ConnectionStatus;
  readonly settings: ScopedSettingsSnapshot<Access> | null;
  readonly server: string | null;
  readonly recent: RemoteAction | null;
  readonly now: number;
}

const SETUP = "Set PI_REINS_URL and PI_REINS_TOKEN_FILE before starting Pi.";
const OFFLINE = "No offline queue or replay.";
const UNTRUSTED = "Untrusted project. Only a session override can grant access here.";

/**
 * What the bridge's state means for the session, whatever the settings say: the state of the status and the
 * border indicator both come from here.
 */
export function connectionMeaning({ state, presence }: ConnectionStatus): UiState {
  switch (state) {
    case "unconfigured": case "disabled": case "stopped": return "settled";
    case "connecting": return "running";
    case "online": return presence ? "ok" : "error";
    case "settings-error": case "configuration-error": case "project-error": case "inbox-error":
    case "transcript-error": case "protocol-error": case "disconnected": return "error";
  }
}

function stateOf({ connection, settings }: Reading): FactsState {
  if (!settings) return { text: "settings unavailable", state: "error" };
  const { presence } = connection;
  const state = connectionMeaning(connection);
  switch (connection.state) {
    case "unconfigured": return { text: "not configured", state };
    case "disabled": {
      const inbox = permission(settings, "inbox"), prompts = permission(settings, "prompts");
      if (inbox.blocked || prompts.blocked) return { text: "off · untrusted project", state };
      return { text: `off · ${inbox.origin === prompts.origin ? inbox.origin : "settings"}`, state };
    }
    case "stopped": return { text: "not connected", state };
    case "connecting": return { text: "connecting", state };
    case "settings-error": return { text: "settings unavailable", state };
    case "configuration-error": return { text: "check server and token file", state };
    case "project-error": return { text: "cannot identify project or session", state };
    case "inbox-error": return { text: presence?.prompts ? "prompts on · inbox unavailable" : "inbox unavailable", state };
    case "transcript-error": return { text: "connected · messages unreadable", state };
    case "protocol-error": return { text: "invalid server message", state };
    case "disconnected": return { text: "reconnecting · connection failed", state };
    case "online": {
      if (!presence) return { text: "connection lost", state };
      const what = [presence.inbox ? "inbox" : "", presence.prompts ? "prompts" : ""].filter(Boolean).join(" + ");
      return { text: `connected · ${what}`, state };
    }
  }
}

function fact(label: string, ...segments: string[]): Fact {
  return { label, value: segments.map(text => ({ text: text.replace(/[\p{Cc}\u2028\u2029]/gu, " ") })) };
}

function accessFact(reading: Reading, key: keyof Access): Fact {
  const label = key === "inbox" ? "Inbox" : "Prompts";
  if (!reading.settings) return fact(label, "disabled", "settings unavailable");
  const { enabled, blocked, origin } = permission(reading.settings, key);
  if (blocked) return fact(label, "blocked", `${origin} on, project untrusted`);
  const live = reading.connection.presence?.[key] === true;
  const policy = enabled ? `on (${origin})` : `off (${origin})`;
  const current = key === "inbox" ? live && enabled ? "shared" : "not shared" : live && enabled ? "accepted" : "refused";
  return fact(label, current, policy);
}

export function presentation(reading: Reading): { overview: PonySummary; status: PonySummary } {
  const { server, connection, settings, recent, now } = reading;
  const { presence, retryMs, connectedMs } = connection;
  const state = stateOf(reading);
  const setup = connection.state === "unconfigured";
  const host = server ?? "check PI_REINS_URL";
  const progress = retryMs !== null ? retryMs > 0 ? `retry in ${Math.ceil(retryMs / 1000)}s` : "retry due" :
    connectedMs !== null ? `connected ${formatAgo(now - connectedMs, now)}` :
    connection.state === "connecting" ? "connecting" : "not connected";
  const inbox = accessFact(reading, "inbox"), prompts = accessFact(reading, "prompts");
  const last = recent ? [actionLabel(recent), formatAgo(Date.parse(recent.at), now)] : ["none this session"];
  const overview: PonySummary = { state, facts: [[
    setup ? fact("Setup", SETUP) : fact("Server", host, progress), inbox, prompts, fact("Last remote", ...last),
  ]] };
  const connectionFacts = setup ? [fact("Setup", SETUP)] : [fact("Server", host), fact("Connection", progress),
    fact("Token", "PI_REINS_TOKEN_FILE", presence ? "accepted" : "not verified")];
  if (connection.state === "settings-error" || !settings) connectionFacts.push(fact("Settings", "Check reins.json and this session's overrides."));
  if (connection.state === "inbox-error" && presence) connectionFacts.push(fact("Inbox store", "unavailable", "checking again on the next poll"));
  if (connection.state === "transcript-error") connectionFacts.push(fact("Recent messages", "not sent: session journal unreadable", "reading again on the next poll"));
  const access = [inbox, prompts];
  if (settings && !settings.projectTrusted) access.push(fact("Trust", UNTRUSTED));
  access.push(presence ? fact("Visible as", presence.name || shortId(presence.sessionId), presence.project, presence.host)
    : fact("Visible as", "not published"));
  const activity = [fact("Last remote", ...last, ...(recent ? [recent.at] : []))];
  if (recent?.kind === "prompt") activity.push(fact("Submitted", "Offered to Pi, not confirmation that the model received it."));
  if (retryMs !== null) activity.push(fact("While offline", OFFLINE));
  return { overview, status: { state, facts: [connectionFacts, access, activity] } };
}
