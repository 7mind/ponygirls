// The hybrid switch in the panes: what the settings pane and the status pane show of it, and the one write, of the
// switch file, that the settings pane makes. Nothing of this file runs in a session whose panes are not opened.
import { lstatSync, rmSync } from "node:fs";
import { join } from "node:path";
import { SEARCH_SETTINGS_FILE, nodeSearchSettingsDependencies, readSearchSettings } from "@ponygirls/pi-search";
import { writeJsonPreferences, type ScopedSettingsScope } from "@ponygirls/pi-settings";
import { formatCount, type Fact, type FactSegment } from "@ponygirls/pi-ui";
import { HYBRID_SWITCH_FILENAME, HYBRID_SWITCH_VERSION, readHybridSwitch, type HybridSessionStatus, type HybridSwitch } from "./hybrid.ts";

/** The switch as the panes need it: what the path says, whether anything is there, and whether that is a link. */
export interface HybridSwitchPlace {
  readonly read: HybridSwitch;
  /** false where nothing is at the path, not even a link: `read` is off because no file says anything. */
  readonly present: boolean;
  /** A symbolic link is the host's (Home Manager links files into the Nix store): it is read through and never written. */
  readonly link: boolean;
}

/** Nothing is thrown: what cannot be asked of the path is in the reader's reason. */
export function hybridSwitchPlace(path: string): HybridSwitchPlace {
  const read = readHybridSwitch(path);
  try {
    const status = lstatSync(path, { throwIfNoEntry: false });
    return { read, present: status !== undefined, link: status !== undefined && status.isSymbolicLink() };
  } catch {
    return { read, present: true, link: false };
  }
}

/**
 * Makes the switch at `path` say `enabled`, or removes it for null. The file is written beside the path and renamed
 * over it: the path holds what it held or the whole new file. A symbolic link at the path is neither replaced nor
 * removed nor written through, whether its target exists or not: this throws. The link is asked for just before
 * the write, which is not one step with it.
 */
export function writeHybridSwitch(path: string, enabled: boolean | null): void {
  const status = lstatSync(path, { throwIfNoEntry: false });
  if (status !== undefined && status.isSymbolicLink()) throw new Error(`${HYBRID_SWITCH_FILENAME} is a symbolic link, which the host's configuration sets: it is not written`);
  if (enabled === null) rmSync(path, { force: true });
  else writeJsonPreferences(path, { version: HYBRID_SWITCH_VERSION, enabled });
}

/** What the host's search settings say of an embedding service, for the panes: its host name, and nothing else of its configuration. */
export type EmbeddingReading =
  | { readonly kind: "configured"; readonly host: string }
  | { readonly kind: "none" }
  | { readonly kind: "refused"; readonly reason: string };

/** What the panes take from outside. A registration without it has the panes of before the switch could be set in one. */
export interface HybridPanes {
  /** The path of the switch file, for the pane to name. */
  readonly path: string;
  place(): HybridSwitchPlace;
  write(enabled: boolean | null): void;
  /** Reads the host's search settings; makes no request. Faulty settings are an answer, not a rejection. */
  embedding(): Promise<EmbeddingReading>;
}

export function systemHybridPanes(agentDirectory: string): HybridPanes {
  const path = join(agentDirectory, HYBRID_SWITCH_FILENAME);
  return {
    path,
    place: () => hybridSwitchPlace(path),
    write: (enabled) => { writeHybridSwitch(path, enabled); },
    embedding: async () => {
      try {
        const { embedding } = await readSearchSettings(agentDirectory, nodeSearchSettingsDependencies());
        return embedding === null ? { kind: "none" } : { kind: "configured", host: new URL(embedding.operationUrl).hostname };
      } catch (error) {
        return { kind: "refused", reason: error instanceof Error ? error.message : String(error) };
      }
    },
  };
}

/** The Home Manager option that names the embedding service. */
const SERVICE_OPTION = "programs.pi.search.embedding";
export const HYBRID_LABEL = "Hybrid search (experiment)";
export const HYBRID_ACCOUNT_ONLY = "One switch for the whole account: set it on the global tab.";
const MANAGED = `Set by the host's configuration: ${HYBRID_SWITCH_FILENAME} is a link into the Nix store and is not written here.`;

/** What a pane is given of the hybrid mode when it opens. */
export interface HybridPaneState {
  /** The switch as it stands now, which a session that has started may not follow. */
  readonly place: HybridSwitchPlace;
  /** What the hybrid half of the running session has come to; null where the session started without the mode. */
  readonly session: HybridSessionStatus | null;
  /**
   * The host's search settings as the file holds them when the pane opens; null where they were not read. A session
   * reads them itself, once, when it first needs the service: what it holds can be older than this.
   */
  readonly embedding: EmbeddingReading | null;
}

/** The facts of the status pane: the mode, state first, and what the host's search settings say of the embedding service where they were read. */
export function hybridFacts(state: HybridPaneState): Fact[] {
  const { place, session, embedding } = state;
  const saved = place.read.kind === "on";
  const mode: FactSegment[] = [];
  if (session === null) {
    if (place.read.kind === "faulty") mode.push({ text: "off", state: "attention" }, { text: `${HYBRID_SWITCH_FILENAME} is faulty: ${place.read.reason}`, state: "attention" });
    else if (saved) mode.push({ text: "off in this session", state: "settled" }, { text: "on after /reload and in new sessions" });
    // Where the path is a link the pane cannot switch it on, and does not say that it can.
    else if (place.link) mode.push({ text: "off", state: "settled" });
    else mode.push({ text: "off", state: "settled" }, { text: "an experiment: /context-archive settings switches it on" });
  } else {
    const on = saved ? "on" : "on in this session";
    if (session.kind === "failed") mode.push({ text: "failed", state: "error" }, { text: session.reason, state: "error" }, { text: "mode hybrid is refused in this session" });
    else if (session.kind === "unconfigured") mode.push({ text: on, state: "attention" }, { text: "mode hybrid is refused", state: "attention" });
    else if (session.kind === "not-begun") mode.push({ text: on, state: "ok" }, { text: "the embedding has not begun in this session" });
    else {
      if (session.hold === null) mode.push({ text: on, state: "ok" });
      else mode.push({ text: on, state: "attention" }, { text: `mode hybrid is refused: held for this session (${session.hold})`, state: "attention" });
      if (session.withVector === session.chunks && session.inGraph === session.chunks) mode.push({ text: `${formatCount(session.chunks)} passages embedded and ready to rank` });
      else mode.push({ text: `${formatCount(session.withVector)} of ${formatCount(session.chunks)} passages embedded` }, { text: `${formatCount(session.inGraph)} ready to rank` });
      if (session.unavailable > 0) mode.push({ text: `${formatCount(session.unavailable)} not of this branch or of an original that verifies` });
    }
    if (!saved) mode.push({ text: "off after /reload and in new sessions" });
    if (place.read.kind === "faulty") mode.push({ text: `${HYBRID_SWITCH_FILENAME} is faulty: ${place.read.reason}`, state: "attention" });
  }
  if (place.link) mode.push({ text: "set by the host's configuration" });
  const facts: Fact[] = [{ label: "Hybrid", value: mode }];
  if (embedding === null) return facts;
  const service: FactSegment[] = embedding.kind === "configured" ? [{ text: `${SEARCH_SETTINGS_FILE} names ${embedding.host}` }]
    : embedding.kind === "none" ? [{ text: "not configured", state: "attention" }, { text: `${SERVICE_OPTION} names one` }]
    : [{ text: "settings refused", state: "attention" }, { text: embedding.reason, state: "attention" }];
  // The file as it stands is not what a session that has read it works with, and a failed request is that session's.
  if (session !== null && (session.kind === "embedding" || session.kind === "unconfigured")) service.push({ text: "this session keeps its earlier reading until /reload" });
  if (session !== null && session.kind === "embedding" && session.lastFailure !== null) service.push({ text: `this session's last request failed (${session.lastFailure})`, state: "attention" });
  facts.push({ label: "Embedding", value: service });
  return facts;
}

/** The description of the settings row: what the mode sends, what the host's search settings name now, and when a change applies. */
export function hybridDescription(place: HybridSwitchPlace, embedding: EmbeddingReading): string {
  const faulty = place.read.kind === "faulty" && !place.link ? `Off: ${HYBRID_SWITCH_FILENAME} is faulty (${place.read.reason}); saving a value here replaces it. `
    : place.read.kind === "faulty" ? `Off: ${HYBRID_SWITCH_FILENAME} is faulty (${place.read.reason}). ` : "";
  const service = embedding.kind === "configured" ? `They name ${embedding.host} now.`
    : embedding.kind === "none" ? `They name none now (${SERVICE_OPTION} names one); a session that finds none refuses mode hybrid.`
    : `They cannot be used now (${embedding.reason}); a session that finds them so refuses mode hybrid.`;
  return `${faulty}Experiment: find gains mode=hybrid, which ranks archived passages by words and by meaning. While on, archived tool results and ` +
    `commands and each hybrid query are sent to the embedding service of the host's search settings, which a session reads once, when it first ` +
    `needs the service. ${service} The switch is read when a session starts: a change applies after /reload and in new sessions.`;
}

/**
 * The note of the settings row: what the switch still needs, and how the running session differs from it; both where
 * both hold. `on` is what the layers of the pane come to, a staged change included; `sessionOn` whether the session
 * started with the mode.
 */
export function hybridNote(place: HybridSwitchPlace, embedding: EmbeddingReading, sessionOn: boolean, on: boolean): string {
  const needs = place.read.kind === "faulty" && !on ? "switch file faulty"
    : on && embedding.kind === "none" ? "needs an embedding service"
    : on && embedding.kind === "refused" ? "search settings refused" : "";
  const session = on && !sessionOn ? "not in this session yet: /reload" : !on && sessionOn ? "this session keeps it until /reload" : "";
  return [needs, session].filter((part) => part !== "").join(" · ");
}

/** Where the row cannot be set, and why: everywhere but on the global tab, and there too where the path is a link. */
export function hybridClosed(place: HybridSwitchPlace): Readonly<Record<ScopedSettingsScope, string>> {
  return { session: HYBRID_ACCOUNT_ONLY, project: HYBRID_ACCOUNT_ONLY, global: place.link ? MANAGED : "" };
}
