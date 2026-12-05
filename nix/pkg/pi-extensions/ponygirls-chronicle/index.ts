/**
 * ponygirls-chronicle — the local Chronicle collector daemon in Pi: a row in the `/pony` overview, the
 * `/chronicle` status pane, and the commands that pause uploads and exclude the current project.
 *
 * The collector is not part of Pi. The extension reaches it only by running the collector's command-line
 * program, asynchronously, and shows the last answer it got. Without the program or its configuration, with a
 * disabled collector or without visible collector state it shows a quiet row and says nothing. It registers no
 * tool and adds nothing to the prompt.
 *
 * Wire-up: loaded when nix/hm/pi.nix lists it in `programs.pi.settings.extensions`.
 */
import { homedir } from "node:os";
import type { ExtensionAPI, ExtensionContext } from "@earendil-works/pi-coding-agent";
import { CustomViewToggle, PONY_ORDER, providePonyEntry } from "@ponygirls/pi-ui";
import { resolveProject } from "../ponygirls-inbox/src/project.ts";
import type { Collector } from "./src/collector.ts";
import { ARGUMENTS, completeChronicleArguments, parseChronicleCommand } from "./src/command.ts";
import { chroniclePane } from "./src/pane.ts";
import { COMMAND, ENTRY_ACTIONS, TITLE, chronicleOverview, chronicleText, outsideText, projectNotice, uploadsNotice, type Control, type Notice } from "./src/presentation.ts";
import { ANSWER_LIMIT_BYTES, ANSWER_TIMEOUT_MS, PROGRAM_VARIABLE, ProgramCollector, collectorProgram } from "./src/program.ts";
import { collectedProject } from "./src/project.ts";
import { Readings, type Project, type Reading } from "./src/readings.ts";

const GLYPH = "📡";
const NO_READING: Reading = { kind: "none" };

export interface ChronicleOptions {
  readonly collector: Collector;
  /** Milliseconds since the epoch: the ages the row and the pane show. */
  readonly clock: () => number;
  readonly home: string;
  /** The project identity of a working directory: `resolveProject` of ponygirls-inbox. */
  readonly resolveProject: (cwd: string) => string;
}

/** What one session holds: its project, the readings for it and its pane. */
interface Session {
  readonly project: Project;
  readonly readings: Readings;
  readonly view: CustomViewToggle;
}

export function registerChronicle(pi: ExtensionAPI, options: ChronicleOptions): void {
  const { collector, clock, home } = options;
  let session: Session | null = null;

  const end = (): void => {
    if (session === null) return;
    session.readings.stop();
    session.view.dispose();
    session = null;
    collector.abandon();
  };
  const project = (cwd: string): Project => {
    try {
      return { kind: "resolved", path: collectedProject(cwd, options.resolveProject(cwd)) };
    } catch (error) {
      // The message names the working directory.
      return { kind: "unresolved", reason: outsideText(error instanceof Error ? error.message : String(error)) };
    }
  };
  /** The session a command or event belongs to: Pi starts one before it runs either. */
  const current = (): Session => {
    if (session === null) throw new Error(`/${COMMAND} ran outside a session`);
    return session;
  };

  pi.on("session_start", (_event, ctx) => {
    end();
    const resolved = project(ctx.cwd);
    const readings = new Readings({ collector, project: resolved, clock });
    session = { project: resolved, readings, view: new CustomViewToggle() };
    readings.start();
  });
  pi.on("session_shutdown", () => { end(); });

  const showStatus = async (ctx: ExtensionContext, { readings, view }: Session): Promise<void> => {
    if (ctx.mode === "tui" && ctx.hasUI) {
      await view.toggle(ctx.ui, (tui, theme, keys, done) => chroniclePane({ readings, clock, home },
        { theme, keys, rows: () => tui.terminal.rows, requestRender: () => tui.requestRender(), close: done }));
      return;
    }
    ctx.ui.notify(chronicleText(await readings.refresh(), { now: clock(), home }), "info");
  };

  /** Runs the control and reads the collector again: the row and the answer show what it did. */
  const control = async ({ project, readings }: Session, name: Control): Promise<Notice> => {
    if (name === "pause" || name === "resume") {
      const answer = await (name === "pause" ? collector.pause() : collector.resume());
      await readings.refresh();
      return uploadsNotice(name, answer);
    }
    if (project.kind === "unresolved") return { text: `${TITLE}: this session's project could not be determined: ${project.reason}`, level: "error" };
    const answer = await (name === "exclude" ? collector.exclude(project.path) : collector.include(project.path));
    return projectNotice(name, answer, await readings.refresh(), project.path, home);
  };

  pi.registerCommand(COMMAND, {
    description: "Chronicle collector: status, pause, project exclusion",
    getArgumentCompletions: completeChronicleArguments,
    handler: async (args, ctx) => {
      const command = parseChronicleCommand(args);
      if (command === null) {
        ctx.ui.notify(`Unknown argument "${args.trim()}". ${ARGUMENTS}`, "warning");
        return;
      }
      if (command.kind === "status") {
        await showStatus(ctx, current());
        return;
      }
      const notice = await control(current(), command.control);
      ctx.ui.notify(notice.text, notice.level);
    },
  });

  // The /pony overview, when it is loaded, lists this entry. Its summary formats the last reading and starts nothing.
  providePonyEntry<ExtensionContext>(pi.events, {
    id: "chronicle", title: TITLE, glyph: GLYPH, order: PONY_ORDER.chronicle, actions: ENTRY_ACTIONS,
    summary: () => chronicleOverview(session === null ? NO_READING : session.readings.last, { now: clock(), home }),
  });
}

export default function (pi: ExtensionAPI): void {
  registerChronicle(pi, {
    collector: new ProgramCollector({ program: collectorProgram(process.env[PROGRAM_VARIABLE]), timeoutMs: ANSWER_TIMEOUT_MS, limitBytes: ANSWER_LIMIT_BYTES }),
    clock: () => Date.now(),
    home: homedir(),
    resolveProject,
  });
}
