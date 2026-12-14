/**
 * ponygirls-pony — /pony and ctrl+alt+p: one pane for the ponygirls
 * extensions. It lists the extensions that are loaded and offer an entry on
 * pi's event bus (the contract is `@ponygirls/pi-ui`'s pony module), shows what
 * each reports, and opens an extension's panes by sending its own slash
 * commands. It imports no extension and no extension imports it: an extension
 * that is not loaded is absent, and without this extension the others are never
 * asked. Outside the terminal UI the command answers with one line per entry.
 * It registers no tool and adds nothing to the prompt.
 *
 * Wire-up: listed in nix/hm/pi.nix `programs.pi.settings.extensions`.
 */
import type { ExtensionAPI, ExtensionContext } from "@earendil-works/pi-coding-agent";
import { CustomViewToggle, collectPonyEntries, type PonyAction } from "@ponygirls/pi-ui";
import { overviewText, readRows } from "./src/overview.ts";
import { PonyPane, REFRESH_MS } from "./src/pane.ts";

const COMMAND = "pony";
const SHORTCUT = "ctrl+alt+p";

/** Where the text answer goes when the session has no UI to notify. */
export type ProcessOutput = (text: string) => void;

export function ponyOverview(write: ProcessOutput): (pi: ExtensionAPI) => void {
  return (pi) => {
    // pi runs this factory again for every session and reload, so the view is one session's.
    const view = new CustomViewToggle("fullscreen");
    pi.on("session_shutdown", () => { view.dispose(); });

    /**
     * Sends the action's command as typed input: pi runs an extension command at once, also during a
     * turn. Text that names no command would reach the model instead, so that is refused here.
     */
    const run = (action: PonyAction): string | null => {
      const name = action.command.split(" ")[0];
      if (!pi.getCommands().some((command) => command.source === "extension" && command.name === name)) {
        return `/${name} is not a command of this session; nothing was sent.`;
      }
      pi.sendUserMessage(`/${action.command}`, { expandPromptTemplates: true });
      return null;
    };

    const show = async (ctx: ExtensionContext): Promise<void> => {
      const entries = collectPonyEntries<ExtensionContext>(pi.events);
      if (ctx.mode !== "tui" || !ctx.hasUI) {
        const text = overviewText(readRows(entries, ctx));
        // pi delivers notifications to RPC clients and drops them in print and JSON runs.
        if (ctx.hasUI) ctx.ui.notify(text, "info");
        else write(`${text}\n`);
        return;
      }
      await view.open(ctx.ui, (tui, theme, keys, done) => new PonyPane({
        entries,
        context: ctx,
        theme,
        keys,
        rows: () => tui.terminal.rows,
        requestRender: () => tui.requestRender(),
        close: done,
        run,
        refreshEveryMs: REFRESH_MS,
      }));
    };

    pi.registerCommand(COMMAND, {
      description: "Overview of the ponygirls extensions: states and panes",
      handler: async (args, ctx) => {
        if (args.trim() !== "") {
          ctx.ui.notify(`/${COMMAND} takes no arguments.`, "warning");
          return;
        }
        await show(ctx);
      },
    });
    pi.registerShortcut(SHORTCUT, {
      description: "Overview of the ponygirls extensions",
      handler: async (ctx) => { await show(ctx); },
    });
  };
}

// In print and JSON runs pi keeps stdout for the model's answer and sends this to stderr.
export default ponyOverview((text) => { process.stdout.write(text); });
