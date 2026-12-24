import { homedir, hostname, userInfo } from "node:os";
import { CONFIG_DIR_NAME, getAgentDir, type ExtensionAPI, type ExtensionContext } from "@earendil-works/pi-coding-agent";
import { journalOf } from "@ponygirls/pi-settings";
import { ACTIVITY_ENTRY, readAction, type RemoteAction } from "./src/activity.ts";
import { Badge, staleContext } from "./src/badge.ts";
import { Bridge, TIMING, type Session } from "./src/bridge.ts";
import { childProcess, credentials, serverOrigin } from "./src/configuration.ts";
import { DiskPreferences, DiskTokenFile, localProject, SystemClock, WebSocketTransport } from "./src/node.ts";
import { ReinsSettings } from "./src/settings.ts";
import { indicatorOf } from "./src/indicator.ts";
import { FirstPrompt, instant, lastSpoken, TranscriptFeed } from "./src/transcript.ts";
import { registerUI, ReinsView, type ViewContext } from "./src/ui.ts";

/** The OS user this Pi runs as; empty where the system has no name for it. */
function account(): string {
  try { return userInfo().username; } catch { return ""; }
}

function bind(pi: ExtensionAPI, ctx: ExtensionContext) {
  const agentDir = getAgentDir();
  const cwd = ctx.cwd;
  const journal = journalOf(ctx.sessionManager);
  const sessionId = journal.getSessionId(), header = journal.getHeader();
  let active = true;
  const current = () => active && ctx.mode === "tui" && ctx.hasUI && ctx.cwd === cwd &&
    ctx.sessionManager === journal && journal.getSessionId() === sessionId && journal.getHeader() === header;
  const settings = new ReinsSettings(pi, { cwd, sessionManager: journal, isProjectTrusted: () => ctx.isProjectTrusted() },
    new DiskPreferences(), agentDir, CONFIG_DIR_NAME, current);
  let recent: RemoteAction | null | undefined;
  const first = new FirstPrompt();
  const session: Session = {
    sessionId, current, access: () => settings.access(), name: () => pi.getSessionName() ?? "", isIdle: () => ctx.isIdle(),
    firstMessage: () => first.read(journal),
    startedAt: () => header !== null && "timestamp" in header ? instant(header.timestamp) : undefined,
    spoken: () => lastSpoken(journal),
    rename(name) { pi.setSessionName(name); return pi.getSessionName() ?? ""; },
    tail: () => new TranscriptFeed(journal),
    // Pi checks busy again after async input hooks. Specify the race policy even when idle now.
    offer: text => pi.sendUserMessage(text, { deliverAs: "followUp", expandPromptTemplates: false }),
    record(action) {
      recent = action;
      try { pi.appendEntry(ACTIVITY_ENTRY, { version: 1, sessionId, ...action }); }
      catch { ctx.ui.notify("Reins: the remote action occurred but its transcript entry could not be saved.", "error"); }
    },
  };
  const clock = new SystemClock(), server = serverOrigin(process.env.PI_REINS_URL);
  const bridge = new Bridge(session, {
    credentials: credentials(process.env, new DiskTokenFile()), clock, transport: new WebSocketTransport(),
    project: () => localProject(hostname(), account(), homedir(), agentDir, cwd),
  });
  const context: ViewContext = {
    sessionId, current, clock, settings, server, refresh: () => bridge.refresh(),
    reading() {
      if (recent === undefined) {
        const last = journal.getEntries().findLast(entry => entry.type === "custom" && entry.customType === ACTIVITY_ENTRY);
        recent = last?.type === "custom" ? readAction(last.data, sessionId) : null;
      }
      let snapshot;
      try { snapshot = settings.read(); } catch { snapshot = null; }
      return { server, connection: bridge.connection(), settings: snapshot, recent, now: Date.parse(clock.timestamp()) };
    },
  };
  let view = new ReinsView(context);
  bridge.start();
  const badge = new Badge(() => ctx.ui);
  let stopBadge = () => {};
  const showConnection = () => {
    try {
      if (current()) { badge.show(indicatorOf(bridge.connection())); return; }
      // The session was replaced under a context that still stands: the bridge stops itself by the same test,
      // and the indicator goes with it.
      badge.remove();
    } catch (error) {
      // Pi replaced the context without a shutdown and took its widgets with it: the border is not this
      // binding's to touch any more.
      if (!staleContext(error)) throw error;
    }
    stopBadge();
  };
  showConnection();
  // The bridge moves on its own clock and tells nobody: it is read at the same pace. Without a server to reach
  // nothing can change, and nothing is armed.
  if (bridge.status !== "unconfigured") stopBadge = clock.every(TIMING.pollMs, showConnection);
  return {
    get view() { return view; }, bridge,
    navigate() { view.dispose(); view = new ReinsView(context); bridge.refresh(); },
    stop() { active = false; stopBadge(); badge.remove(); bridge.stop(); view.dispose(); },
  };
}

export default function reins(pi: ExtensionAPI): void {
  if (childProcess(process.env)) return;
  let binding: ReturnType<typeof bind> | undefined;
  const stop = () => { binding?.stop(); binding = undefined; };
  pi.on("session_start", (_event, ctx) => {
    stop();
    if (ctx.mode === "tui" && ctx.hasUI) binding = bind(pi, ctx);
  });
  pi.on("session_shutdown", stop);
  pi.on("session_tree", () => binding?.navigate());
  pi.on("session_info_changed", () => binding?.bridge.refresh());
  pi.on("agent_start", () => binding?.bridge.startedRun());
  pi.on("agent_settled", () => binding?.bridge.settled());
  registerUI(pi, () => binding?.view);
}
