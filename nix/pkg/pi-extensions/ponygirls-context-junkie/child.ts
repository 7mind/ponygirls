import { basename, sep } from "node:path";
import { PROJECT_CONTEXT_FILE_NAMES } from "@earendil-works/pi-coding-agent";
import {
  ChildContextError, type ChildAccessPlan, type ChildContextAccess, type ChildContextContributor,
  type ChildContextPlan, type ChildContextSnapshot, type ChildContextSpawn, type ContextFile,
} from "../child-context/contract.ts";
import { DISCOVERY_KEYS, DISCOVERY_OFF, decodeInstruction, discoveryGrants, isPathTool, nestedInstructionGroups, ownerSource, renderProjectContextFile, trustedInstruction, type Discovery, type InstructionSource } from "./rules.ts";
import type { InventoryRow } from "./view-contract.ts";

export const INSTRUCTION_CONTRIBUTOR_ID = "context-junkie";
export interface Admission { grants: Discovery; mainFiles: ContextFile[] }
interface Admitted { grants: Discovery; sources: Record<string, InstructionSource> }
const MAX_NESTED_TEXT = 12_000;
const LOOKUP_FAILED = "Instruction lookup failed: files unavailable, changed or exceed limits";

function decode(data: string): Admitted {
  const state = JSON.parse(data) as Admitted | null;
  if (!state?.grants || !DISCOVERY_KEYS.every(key => typeof state.grants[key] === "boolean") ||
    !state.sources || typeof state.sources !== "object" || Array.isArray(state.sources) || !Object.values(state.sources).every(source => source === "project" || source === "global")) {
    throw new ChildContextError("INVALID", "Invalid Context junkie child state");
  }
  return state;
}

function startup(spawn: ChildContextSpawn, admission: () => Admission | undefined, agentDir: string | undefined): ChildContextPlan | undefined {
  const initial = admission();
  if (!initial) return;
  const root = spawn.ownerId === null;
  const base = spawn.availableFiles;
  const mainFiles = root && base !== null ? initial.mainFiles.filter(f => !base.some(b => b.path === f.path)).map(f => ({ ...f })) : [];
  const selectMain = mainFiles.length > 0 && spawn.selection !== null;
  if (!selectMain && !DISCOVERY_KEYS.some(key => initial.grants[key])) return;
  const owner = !root && spawn.ownerData !== null ? decode(spawn.ownerData) : null;
  const grants = discoveryGrants(initial.grants, root ? initial.grants : owner?.grants ?? DISCOVERY_OFF);
  const active = DISCOVERY_KEYS.some(key => grants[key]);
  if (!active && !selectMain) return;

  const availableFiles = base && mainFiles.length ? [...base, ...mainFiles] : base;
  const paths = new Set(availableFiles?.map(f => f.path));
  const requested = spawn.selection;
  const localNames = grants.worktree && Array.isArray(requested) ? requested.filter(name => !paths.has(name)) : [];
  if (localNames.some(name => name.includes("\0") || name.split(sep).includes("..") || !PROJECT_CONTEXT_FILE_NAMES.includes(basename(name)))) {
    throw new ChildContextError("INVALID", LOOKUP_FAILED);
  }
  const ownerNames = localNames.length && Array.isArray(requested) ? requested.filter(name => paths.has(name)) : requested;
  const mainPaths = new Set(mainFiles.map(f => f.path));
  const acceptedPaths = new Set(spawn.ownerFragments.map(f => f.key));
  const classify = (file: ContextFile): InstructionSource | undefined => {
    if (root) return mainPaths.has(file.path) ? "project" : ownerSource(file.path, spawn.ownerCwd, agentDir);
    if (acceptedPaths.has(file.path)) return "project";
    return owner && Object.hasOwn(owner.sources, file.path) ? owner.sources[file.path] : undefined;
  };
  const global = !grants.global ? [] : root ? trustedInstruction(agentDir) : (availableFiles ?? []).filter(f => classify(f) === "global");
  const project = grants.parent ? (availableFiles ?? []).filter(f => classify(f) === "project") : [];
  const usedMain = grants.parent || requested === "all" ? mainFiles : mainFiles.filter(f => requested?.includes(f.path));
  return {
    availableFiles, selection: localNames.length && !ownerNames?.length ? null : ownerNames,
    workspace: grants.worktree ? directories => [
      ...directories.map(directory => ({ directory, names: PROJECT_CONTEXT_FILE_NAMES, required: false })),
      ...localNames.map(name => ({ directory: ".", names: [name], required: true })),
    ] : null,
    prepare(selected, read) {
      if ("error" in read) throw new ChildContextError("INVALID", LOOKUP_FAILED);
      if (!active) return { files: selected, data: null, verifyInstallation: false };
      const files: ContextFile[] = [], sources = new Map<string, InstructionSource>(), seen = new Set<string>();
      const selectedPaths = new Set(selected.map(f => f.path)), localPaths = new Set(read.files.map(f => f.path));
      const add = (file: ContextFile, source: InstructionSource | undefined) => {
        if (seen.has(file.path)) return;
        files.push(file);
        seen.add(file.path);
        if (source) sources.set(file.path, source);
      };
      const automatic = (file: ContextFile) => !selectedPaths.has(file.path) && !localPaths.has(file.path);
      for (const f of global.filter(automatic)) add(f, "global");
      for (const f of project.filter(automatic)) add(f, "project");
      for (const f of selected) add(f, classify(f));
      for (const f of read.files) add(decodeInstruction(f), "project");
      return { files, data: JSON.stringify({ grants, sources: Object.fromEntries(sources) } satisfies Admitted), verifyInstallation: true };
    },
    validate() {
      const latest = admission();
      if (DISCOVERY_KEYS.some(key => grants[key] && !latest?.grants[key])) throw new ChildContextError("POLICY_DENIED", "AGENTS.md discovery settings narrowed before spawn");
      if (usedMain.some(f => !latest?.mainFiles.some(current => current.path === f.path && current.content === f.content))) {
        throw new ChildContextError("POLICY_DENIED", "Parent context changed before spawn");
      }
    },
  };
}

function knownPaths(access: ChildContextAccess): Set<string> {
  return new Set([...access.files.map(f => f.path), ...access.accepted.map(f => f.key), ...access.pending.map(f => f.key)]);
}

function onAccess(access: ChildContextAccess): ChildAccessPlan {
  return {
    workspace: directories => nestedInstructionGroups(directories, knownPaths(access)),
    finish(raw, latest) {
      const found = raw.map(decodeInstruction);
      const seen = knownPaths(latest);
      const replay = { section: "RetainedContext", separator: "\n\n" };
      let prefix = "";
      const fragments = found.filter(f => !seen.has(f.path) && seen.add(f.path)).map(file => {
        const offset = prefix.length, text = renderProjectContextFile(file);
        prefix += text + replay.separator;
        return { key: file.path, text, offset, replay, file };
      });
      if (!fragments.length) return;
      if (prefix.length - replay.separator.length > MAX_NESTED_TEXT) throw new ChildContextError("PAYLOAD_TOO_LARGE", "Nested instruction text exceeds the tool response limit");
      return { prefix, fragments };
    },
    failure: () => `[Instruction discovery failed after ${access.tool} succeeded]\n`,
  };
}

export function createInstructionContributor(admission: () => Admission | undefined, agentDir: string | undefined): ChildContextContributor {
  return {
    id: INSTRUCTION_CONTRIBUTOR_ID,
    plan: spawn => startup(spawn, admission, agentDir),
    observes: access => isPathTool(access.tool) && access.data !== null && decode(access.data).grants.nested && admission()?.grants.nested === true,
    onAccess,
  };
}

export function instructionInventory({ recipients, installations, storageFailed }: ChildContextSnapshot): InventoryRow[] {
  const byAgent = Map.groupBy(installations, source => source.agentId);
  return recipients.filter(row => row.kind === "ordinary").map(({ agentId, parentId, path, desiredLifecycle, observed, expectedHash, startupPaths, acceptedKeys, pendingOffers }) => {
    const sources = byAgent.get(agentId) ?? [];
    const confirmed = sources.filter(source => source.installedHash === expectedHash).length;
    return { agentId, parentId, label: basename(path), state: desiredLifecycle === "closed" ? "closed" : observed,
      paths: [...new Set([...(confirmed ? startupPaths : []), ...acceptedKeys])],
      complete: confirmed > 0 && confirmed === sources.length && pendingOffers === 0 && !storageFailed };
  });
}
