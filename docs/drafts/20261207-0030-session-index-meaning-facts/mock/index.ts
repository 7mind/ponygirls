// A mockup, not a part of any extension: the status pane /session-index with the proposed fact of the search by
// meaning, in six states. The facts around the new one are the landed pane's own (`statusFacts` of the session
// index, over a state that this file invents); the new fact is drawn here. Nothing reads an index, a settings
// file or a session, nothing is embedded and no request is made: every value is a fixed one of the state that
// the command names.
//
//   /mock-meaning STATE       none | nothing | embedding | complete | failing | again
//
// The pane is the real FactsView. `capture.sh` beside this directory puts the landed extension next to this file.
import type { ExtensionAPI } from "@earendil-works/pi-coding-agent";
import { CustomViewToggle, FactsView, cutText, formatCount, type Fact, type FactGroup, type FactSegment, type FactsState } from "@ponygirls/pi-ui";
import { statusFacts, type PaneState } from "../ponygirls-session-index/src/panes.ts";

const MAIN = "conversation-and-main-activity";
/** The clock of every invented reading. */
const NOW = Date.parse("2026-12-07T00:30:00.000Z");
const SECOND = 1_000, MINUTE = 60 * SECOND;
const WORKER = 48_213;
/** A model's name is cut at this many characters, so that the fact keeps to two lines at 100 columns. */
const MODEL_NAME_CHARACTERS = 24;
const PASSAGES = 339_004;

/** What X5's function gives for a root (its brief, point 7), as the pane would hold it. */
interface Meaning {
  /** Whether the account's search settings name an embedding service. */
  configured: boolean;
  /** The model the index adopted; null before the first vector. */
  model: { name: string; width: number } | null;
  /** The passages of the conversation, and how many have a vector. */
  passages: number;
  embedded: number;
  /** The saved graph: its vectors, when it was saved, and how many stored vectors it lacks; null where none is saved. */
  graph: { vectors: number; savedAgo: string; lacks: number } | null;
  /** The state the worker records. */
  complete: boolean;
  /** The last failure of embedding, where it stands. */
  failure: { ago: string; text: string } | null;
  /** Whether the vectors are being made anew because the service answers as another model than the one before. */
  again: boolean;
}

interface Shown { meaning: Meaning; doing: string; indexing: boolean }
const QUIET = { complete: false, failure: null, again: false };
const NOMIC = { name: "nomic-embed-text-v1.5", width: 768 };
const STATES: Readonly<Record<string, Shown>> = {
  // 1. The commonest state today.
  none: { doing: "waiting", indexing: false, meaning: { ...QUIET, configured: false, model: null, passages: PASSAGES, embedded: 0, graph: null } },
  // 2. A service is configured; the worker indexes first, and has embedded nothing yet.
  nothing: { doing: "indexing", indexing: true, meaning: { ...QUIET, configured: true, model: null, passages: 84_512, embedded: 0, graph: null } },
  // 3. Embedding in progress on a large index.
  embedding: { doing: "embedding", indexing: false, meaning: { ...QUIET, configured: true, model: NOMIC, passages: PASSAGES, embedded: 211_400,
    graph: { vectors: 208_896, savedAgo: "40s ago", lacks: 2_504 } } },
  // 4. Complete and at rest.
  complete: { doing: "waiting", indexing: false, meaning: { ...QUIET, configured: true, model: NOMIC, passages: PASSAGES, embedded: PASSAGES, complete: true,
    graph: { vectors: PASSAGES, savedAgo: "3m ago", lacks: 0 } } },
  // 5. The service fails.
  failing: { doing: "waiting", indexing: false, meaning: { ...QUIET, configured: true, model: NOMIC, passages: PASSAGES, embedded: 211_400,
    graph: { vectors: 208_896, savedAgo: "6m ago", lacks: 2_504 }, failure: { ago: "2m ago", text: "the embedding service answered 503 Service Unavailable" } } },
  // 6. The service answers as another model than the one adopted: every vector is made anew.
  again: { doing: "embedding", indexing: false, meaning: { ...QUIET, configured: true, model: { name: "bge-m3", width: 1_024 }, passages: PASSAGES, embedded: 2_048,
    graph: null, again: true } },
};

/** The proposed fact. Its order is fixed: how far the embedding is, what stands in its way, the model, the graph. */
function meaningFact(meaning: Meaning): Fact {
  if (!meaning.configured) return { label: "Meaning", value: [{ text: "off", state: "settled" }, { text: "no embedding service in the search settings" }] };
  const { passages, embedded, model, graph } = meaning;
  const value: FactSegment[] = [];
  if (meaning.again) value.push({ text: "embedding again under another model", state: "running" });
  value.push(meaning.complete ? { text: `${formatCount(passages)} passages embedded`, state: "ok" }
    : { text: `${formatCount(embedded)} of ${formatCount(passages)} passages embedded`, state: meaning.failure !== null || embedded === 0 ? "attention" : "running" });
  if (embedded === 0) value.push({ text: "mode hybrid has nothing to rank with yet" });
  if (model !== null) value.push({ text: `model ${cutText(model.name, MODEL_NAME_CHARACTERS)}, ${formatCount(model.width)} wide` });
  if (graph !== null) {
    value.push({ text: `graph of ${formatCount(graph.vectors)} vectors saved ${graph.savedAgo}` });
    if (graph.lacks > 0) value.push({ text: `${formatCount(graph.lacks)} not in it yet` });
  } else if (model !== null) value.push({ text: "no graph saved under it yet" });
  return { label: "Meaning", value };
}

/** A whole pane's state around the fact: an index of the size of the first mockup's host, kept by this session's worker. */
function paneState(shown: Shown): PaneState {
  const files = 13_055, waiting = shown.indexing ? 9_875 : 0;
  const gigabytes = (value: number): number => Math.round(value * 1024 ** 3);
  const text = (conversation: number, activity: number) => ({
    user: { parts: 40_000, bytes: gigabytes(conversation * 0.3) }, assistant: { parts: 90_000, bytes: gigabytes(conversation * 0.6) }, summary: { parts: 2_000, bytes: gigabytes(conversation * 0.1) },
    thinking: { parts: 70_000, bytes: gigabytes(activity * 0.2) }, call: { parts: 300_000, bytes: gigabytes(activity * 0.2) }, result: { parts: 300_000, bytes: gigabytes(activity * 0.6) },
  });
  const share = shown.indexing ? 0.25 : 1;
  return {
    enabled: true, source: "global", place: { read: { kind: "absent" }, link: false }, setting: MAIN,
    half: { offered: true, setting: MAIN, worker: WORKER, ended: null },
    root: "/home/fixture/.pi/agent/session-index", home: "/home/fixture",
    index: { kind: "read", reading: {
      at: NOW, files, neverRead: waiting, withText: files - waiting,
      progress: { setting: MAIN, unread: { files: waiting, bytes: gigabytes(shown.indexing ? 18.8 : 0) }, activityMissing: { files: 0, bytes: 0 }, activityToRemove: 0, retired: 0 },
      lease: { holder: "mock", pid: WORKER, acquired: NOW - 90 * MINUTE, renewed: NOW - 2 * SECOND, doing: shown.doing }, leaseExpired: false, failure: null,
      text: { main: text(0.2 * share, 1.6 * share), subagent: text(0.3 * share, 7.2 * share) },
      diskBytes: gigabytes(shown.indexing ? 0.6 : shown.meaning.embedded === 0 ? 2.3 : 3.3),
    } },
  };
}

/** The landed pane's facts with the proposed one after `Waiting`, and the failure of embedding as the first fact. */
function facts(shown: Shown): { state: FactsState; groups: FactGroup[] } {
  const landed = statusFacts(paneState(shown));
  const [first, ...rest] = landed.groups;
  const failure = shown.meaning.failure;
  const error: Fact[] = failure === null ? [] : [{ label: "Error", value: [{ text: `embedding failed ${failure.ago}: ${failure.text}`, state: "error" }] }];
  return { state: failure === null ? landed.state : { text: "attention", state: "attention" }, groups: [[...error, ...first, meaningFact(shown.meaning)], ...rest] };
}

export default function (pi: ExtensionAPI): void {
  let pane = new CustomViewToggle();
  pi.registerCommand("mock-meaning", {
    description: "Mockup: the status pane /session-index with the fact of the search by meaning",
    handler: async (args, ctx) => {
      const shown = STATES[args.trim()];
      if (shown === undefined) { ctx.ui.notify(`States: ${Object.keys(STATES).join(", ")}`, "warning"); return; }
      const drawn = facts(shown);
      pane.dispose(); pane = new CustomViewToggle();
      await pane.toggle(ctx.ui, (tui, theme, keys, done) => new FactsView({ title: "Session index", state: drawn.state, facts: () => drawn.groups,
        details: () => "(the complete status text)", theme, keys, rows: () => tui.terminal.rows, requestRender: () => tui.requestRender(), close: done }));
    },
  });
  pi.on("session_shutdown", () => { pane.dispose(); });
}
