// The command /recall: the pane in a terminal interface, the same facts as text elsewhere, and the entry of the
// /pony overview. Nothing of this runs before the command or the overview asks.
import type { ExtensionAPI, ExtensionContext } from '@earendil-works/pi-coding-agent';
import { CustomViewToggle, PONY_ENTER, PONY_ORDER, providePonyEntry } from '@ponygirls/pi-ui';
import type { ToolsNow } from './call.ts';
import { recallOverview, recallPaneModel, recallText, type RecallPaneModel } from './pane.ts';
import { RecallView } from './pane-view.ts';
import type { RecallParts } from './tool.ts';

export const RECALL_COMMAND = 'recall';
const OVERVIEW_GLYPH = '🧭';
/** The place in the overview: with the reference panes, after the web search. */
const OVERVIEW_ORDER = PONY_ORDER.search + 5;

/** The session's tools as a call of `recall` reads them when it begins. */
export function toolsNow(pi: Pick<ExtensionAPI, 'getAllTools' | 'getActiveTools'>): ToolsNow {
  return { registered: pi.getAllTools().map(({ name, exposure, parameters }) => ({ name, exposure, parameters })), active: new Set(pi.getActiveTools()) };
}

/**
 * `write` puts text on the process output, for a run in which nobody is notified. In a print or JSON run pi keeps the
 * standard output for the model's answer and sends what is written here to the standard error.
 */
export function registerRecallPane(pi: ExtensionAPI, parts: RecallParts, write: (text: string) => void = text => { process.stdout.write(text); }): void {
  let pane = new CustomViewToggle();
  const read = (): RecallPaneModel => recallPaneModel(parts.sources, toolsNow(pi), parts.statistics.snapshot(), parts.timers.now());

  /** Opens the pane, or closes the one that is open. While one is open, and only then, the end of its session closes it. */
  async function toggle(ctx: ExtensionContext): Promise<void> {
    const shown = pane;
    const close = (): void => { shown.dispose(); if (pane === shown) pane = new CustomViewToggle(); };
    const release = [pi.on('session_shutdown', close), pi.on('session_start', close)];
    try {
      await shown.toggle(ctx.ui, (tui, theme, keys, done) => {
        // Read here, so that the command given again closes the pane whatever a reading would do. A reading that
        // fails before there is a pane is the command's failure, said as a notification.
        read();
        return new RecallView({ read, sources: parts.sources, bounds: parts.bounds, theme, keys,
          rows: () => tui.terminal.rows, requestRender: () => tui.requestRender(), close: done });
      });
    } finally {
      for (const unsubscribe of release) unsubscribe();
    }
  }

  pi.registerCommand(RECALL_COMMAND, {
    description: 'Recall sources: which are available now, what the calls came to',
    handler: async (_args, ctx) => {
      // As /pony says its overview: a notification where pi delivers one (the terminal, an RPC client), the process
      // output where it drops them (a print or JSON run).
      const say = (text: string, level: 'info' | 'error'): void => { if (ctx.hasUI) ctx.ui.notify(text, level); else write(`${text}\n`); };
      try {
        // Outside the terminal interface the same facts are text.
        if (ctx.mode === 'tui' && ctx.hasUI) await toggle(ctx);
        else say(recallText(read()), 'info');
      } catch (error) {
        say(`Recall: ${error instanceof Error ? error.message : String(error)}`, 'error');
      }
    },
  });
  // The /pony overview, when it is loaded, lists this entry; the command is the one registered above.
  providePonyEntry<ExtensionContext>(pi.events, {
    id: 'recall', title: 'Recall', glyph: OVERVIEW_GLYPH, order: OVERVIEW_ORDER,
    actions: [{ key: PONY_ENTER, label: 'recall', command: RECALL_COMMAND }],
    summary: () => recallOverview(read()),
  });
}
