import type { ChildContextAccess, ChildContextContributor, ChildContextFragment, ChildContextPlan, ContextFile, WorkspaceReadResult } from "../../child-context/contract.ts";
import { err } from "./errors.ts";
import { MAX_INSTRUCTION_BYTES, parseInstructionSet, selectInstructions } from "./instructions.ts";
import { MAX_PAYLOAD_BYTES, parseRetainedFragments } from "./protocol.ts";
import type { RunStore } from "./store.ts";
import type { AgentRecord, ChildContextStart, InstructionSet, ResourceSelection } from "./types.ts";

export type ChildContextSource = () => ChildContextContributor | undefined;

function bounded(value: unknown, limit: number): void {
  if (Buffer.byteLength(JSON.stringify(value)) > limit) throw err("PAYLOAD_TOO_LARGE", "Child context exceeds its transport limit");
}

export function parseContextStart(raw: unknown): ChildContextStart {
  const value = raw as Partial<ChildContextStart> | null;
  if (!value || typeof value.contributorId !== "string" || !value.contributorId || typeof value.verifyInstallation !== "boolean" ||
      (value.data !== null && typeof value.data !== "string")) throw err("INVALID", "Malformed child context startup data");
  const result = { contributorId: value.contributorId, data: value.data, verifyInstallation: value.verifyInstallation };
  bounded(result, MAX_INSTRUCTION_BYTES);
  return result;
}

function fromContributor<T>(call: () => T): T {
  try { return call(); } catch (error) {
    const e = error as { code?: unknown; message?: unknown } | null;
    if (e && (e.code === "POLICY_DENIED" || e.code === "INVALID" || e.code === "PAYLOAD_TOO_LARGE") && typeof e.message === "string" && !e.message.startsWith(`${e.code}: `)) throw err(e.code, e.message);
    throw error;
  }
}

export function planChildContext(source: ChildContextSource | undefined, owner: ChildContextReceipts | null, ownerCwd: string, available: InstructionSet | null, skills: ResourceSelection | null, files: ResourceSelection | null) {
  const contributor = source?.();
  const sameOwner = contributor !== undefined && owner?.record.childContext?.contributorId === contributor.id;
  const plan: ChildContextPlan | undefined = contributor && fromContributor(() => contributor.plan(structuredClone({
    ownerId: owner?.record.id ?? null, ownerCwd, ownerData: sameOwner ? owner.record.childContext!.data : null,
    ownerFragments: sameOwner ? owner.accepted : [], availableFiles: available?.contextFiles ?? null, selection: files,
  })));
  const selectable = !plan ? available : (!available && skills !== null) || (plan.availableFiles === null && plan.selection !== null) ? null : { contextFiles: plan.availableFiles ?? [], skills: available?.skills ?? [] };
  const selected = selectInstructions(selectable, skills, plan ? plan.selection : files);
  const requireLease = () => {
    if (plan && source?.() !== contributor) throw err("POLICY_DENIED", "Child context registration changed before publication");
  };
  const validate = () => { requireLease(); if (plan) fromContributor(() => plan.validate()); requireLease(); };
  requireLease();
  return {
    selected, validate, workspace: plan?.workspace ?? null,
    prepare(read: WorkspaceReadResult): { instructions: InstructionSet; childContext?: ChildContextStart } {
      if (!plan || !contributor) return { instructions: selected };
      requireLease();
      const output = fromContributor(() => plan.prepare(structuredClone(selected.contextFiles), read));
      const set = parseInstructionSet({ skills: selected.skills, contextFiles: output.files });
      const instructions = selectInstructions(set, "all", "all");
      const context = parseContextStart({ contributorId: contributor.id, data: output.data, verifyInstallation: output.verifyInstallation });
      validate();
      return { instructions, ...(context.data !== null || context.verifyInstallation ? { childContext: context } : {}) };
    },
  };
}

interface Offer { taskRunId: string; generation: number; fragments: ChildContextFragment[]; prefixLength: number; offsets: number[] }
function parseOffer(raw: unknown, maxPrefixLength: number): Offer {
  const value = raw as Partial<Offer> | null;
  if (!value || typeof value.taskRunId !== "string" || !value.taskRunId || typeof value.generation !== "number" || !Number.isSafeInteger(value.generation) || value.generation < 1 ||
      !Array.isArray(value.fragments) || value.fragments.length === 0 || !Array.isArray(value.offsets) || value.offsets.length !== value.fragments.length ||
      typeof value.prefixLength !== "number" || !Number.isSafeInteger(value.prefixLength) || value.prefixLength < 1 || value.prefixLength > maxPrefixLength) throw err("INVALID", "Malformed child context offer");
  const fragments = value.fragments.map((f): ChildContextFragment => {
    if (!f || typeof f.key !== "string" || !f.key || typeof f.text !== "string" || !f.text) throw err("INVALID", "Malformed child context fragment");
    return { key: f.key, text: f.text, ...(f.file === undefined ? {} : { file: parseInstructionSet({ skills: [], contextFiles: [f.file] }).contextFiles[0]! }) };
  });
  const { prefixLength, offsets } = value;
  bounded({ fragments, offsets }, MAX_PAYLOAD_BYTES);
  const prefix = new Uint32Array(prefixLength);
  for (const [i, { text }] of fragments.entries()) {
    const offset = offsets[i]!;
    if (!Number.isSafeInteger(offset) || offset < 0 || offset > prefixLength - text.length) throw err("INVALID", "Child context fragment outside delivered prefix");
    for (let j = 0; j < text.length; j++) {
      const unit = text.charCodeAt(j) + 1, at = offset + j;
      if (prefix[at] !== 0 && prefix[at] !== unit) throw err("INVALID", "Inconsistent child context fragment positions");
      prefix[at] = unit;
    }
  }
  return { taskRunId: value.taskRunId, generation: value.generation, fragments, prefixLength, offsets };
}

export class ChildContextReceipts {
  readonly record: AgentRecord;
  readonly accepted: ChildContextFragment[] = [];
  private readonly offers = new Map<number, Offer>();
  private unresolved = 0;
  private run: { taskRunId: string; generation: number; interrupted: boolean } | null = null;
  constructor(record: AgentRecord) { this.record = record; }

  held(): InstructionSet {
    const base = this.record.instructions;
    if (!this.accepted.length) return base;
    const files = [...base.contextFiles], seen = new Set(files.map(f => f.path));
    for (const { file } of this.accepted) if (file && !seen.has(file.path)) { seen.add(file.path); files.push(file); }
    return { skills: base.skills, contextFiles: files };
  }

  get pendingCount(): number { return this.unresolved + this.offers.size; }
  start(taskRunId: string, generation: number): void {
    this.retire();
    if (this.record.childContext && this.record.childContext.data !== null && this.record.desiredLifecycle === "open") this.run = { taskRunId, generation, interrupted: false };
  }
  interrupt(taskRunId: unknown): void { if (this.run && this.run.taskRunId === taskRunId) this.run.interrupted = true; }
  retire(): void { this.run = null; this.unresolved += this.offers.size; this.offers.clear(); }

  private inGeneration(taskRunId: unknown, generation: unknown): boolean {
    return this.run !== null && this.run.taskRunId === taskRunId && this.run.generation === generation && this.record.currentTaskRunId === taskRunId && this.record.executionGeneration === generation;
  }

  access(contributor: ChildContextContributor, tool: string, workdir: string, taskRunId: string, generation: number): ChildContextAccess | undefined {
    const context = this.record.childContext;
    if (!this.inGeneration(taskRunId, generation) || this.run!.interrupted || !context || context.contributorId !== contributor.id || context.data === null) return undefined;
    const pending = [...this.offers.values()].filter(p => p.taskRunId === taskRunId && p.generation === generation).flatMap(p => p.fragments);
    return structuredClone({ tool, workdir, data: context.data, files: this.held().contextFiles, accepted: this.accepted, pending });
  }

  private check(offer: Offer): void {
    if (!this.inGeneration(offer.taskRunId, offer.generation) || this.run!.interrupted || this.record.desiredLifecycle !== "open") throw err("INVALID", "Child context offer does not belong to this execution");
    const outstanding = [...this.offers.values()].flatMap(p => p.fragments);
    const fragments = [...this.accepted, ...outstanding, ...offer.fragments];
    bounded(fragments.map(f => f.key), MAX_INSTRUCTION_BYTES);
    parseRetainedFragments(fragments.map(f => f.text));
    const { skills, contextFiles } = this.record.instructions;
    selectInstructions({ skills, contextFiles: [...contextFiles, ...fragments.flatMap(f => f.file ? [f.file] : [])] }, "all", "all");
  }

  restore(revision: number, raw: unknown, maxPrefixLength: number): void {
    try { const offer = parseOffer(raw, maxPrefixLength); this.check(offer); this.offers.set(revision, offer); }
    catch (error) { throw err("RECOVERY_CORRUPT", `Invalid child context offer: ${String(error)}`); }
  }

  offer(store: RunStore, taskRunId: string, generation: number, fragments: ChildContextFragment[], prefix: string, maxPrefixLength: number): number {
    if (typeof prefix !== "string" || prefix.length > maxPrefixLength) throw err("INVALID", "Child context exceeds the tool reply limit");
    const offer = parseOffer({ taskRunId, generation, fragments, prefixLength: prefix.length, offsets: fragments.map(f => prefix.indexOf(f.text)) }, maxPrefixLength);
    this.check(offer);
    const revision = store.append("agent.context_offered", { agentId: this.record.id, ...offer }).seq;
    this.offers.set(revision, offer);
    return revision;
  }

  accept(revision: unknown, taskRunId: unknown, generation: unknown, store: RunStore | null): boolean {
    const offer = typeof revision === "number" ? this.offers.get(revision) : undefined;
    if (!offer || typeof revision !== "number" || !this.inGeneration(taskRunId, generation) || taskRunId !== offer.taskRunId || generation !== offer.generation) return false;
    if (store) store.append("agent.context_accepted", { agentId: this.record.id, taskRunId, generation, revision });
    this.offers.delete(revision);
    this.accepted.push(...offer.fragments);
    return true;
  }
}
