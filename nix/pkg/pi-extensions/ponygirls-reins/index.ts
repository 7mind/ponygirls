import { hostname } from "node:os";
import { CONFIG_DIR_NAME, getAgentDir, type ExtensionAPI, type ExtensionContext } from "@earendil-works/pi-coding-agent";
import { journalOf } from "@ponygirls/pi-settings";
import { Bridge, type Session } from "./src/bridge.ts";
import { childProcess, credentials } from "./src/configuration.ts";
import { DiskPreferences, DiskTokenFile, localProject, SystemClock, WebSocketTransport } from "./src/node.ts";
import { ReinsSettings } from "./src/settings.ts";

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
  const session: Session = {
    sessionId, current, access: () => settings.access(), name: () => pi.getSessionName() ?? "", isIdle: () => ctx.isIdle(),
    // Pi checks busy again after async input hooks. Specify the race policy even when idle now.
    offer: text => pi.sendUserMessage(text, { deliverAs: "followUp", expandPromptTemplates: false }),
  };
  const bridge = new Bridge(session, {
    credentials: credentials(process.env, new DiskTokenFile()), clock: new SystemClock(), transport: new WebSocketTransport(),
    project: () => localProject(hostname(), agentDir, cwd),
  });
  bridge.start();
  return { settings, bridge, stop: () => { active = false; bridge.stop(); } };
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
  pi.on("session_tree", () => binding?.bridge.refresh());
  pi.on("session_info_changed", () => binding?.bridge.refresh());
  pi.on("agent_start", () => binding?.bridge.startedRun());
  pi.on("agent_settled", () => binding?.bridge.settled());
}
