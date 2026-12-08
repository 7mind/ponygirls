import type { ChildContextAccess, ChildContextContributor, ChildContextFragment, ChildContextPlan, ContextFile, WorkspaceReadResult } from "../../child-context/contract.ts";
import { err } from "./errors.ts";
import { MAX_INSTRUCTION_BYTES, parseInstructionSet, selectInstructions } from "./instructions.ts";
import { MAX_PAYLOAD_BYTES, parseReplaySection, type RetainedFragment } from "./protocol.ts";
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
  const accessOnly = contributor?.plan === undefined && contributor?.onAccess !== undefined;
  const plan: ChildContextPlan | undefined = contributor && fromContributor(() => contributor.plan?.(structuredClone({
    ownerId: owner?.record.id ?? null, ownerCwd, ownerData: sameOwner ? owner.record.childContext!.data : null,
    ownerFragments: sameOwner ? owner.accepted : [], availableFiles: available?.contextFiles ?? null, selection: files,
  })));
  const selectable = !plan ? available : (!available && skills !== null) || (plan.availableFiles === null && plan.selection !== null) ? null : { contextFiles: plan.availableFiles ?? [], skills: available?.skills ?? [] };
  const selected = selectInstructions(selectable, skills, plan ? plan.selection : files);
  const requireLease = () => {
    if ((plan || accessOnly) && source?.() !== contributor) throw err("POLICY_DENIED", "Child context registration changed before publication");
  };
  const validate = () => { requireLease(); if (plan) fromContributor(() => plan.validate()); requireLease(); };
  requireLease();
  return {
    selected, validate, workspace: plan?.workspace ?? null,
    prepare(read: WorkspaceReadResult): { instructions: InstructionSet; childContext?: ChildContextStart } {
      requireLease();
      if (!contributor) return { instructions: selected };
      if (!plan) return { instructions: selected, ...(accessOnly ? { childContext: parseContextStart({ contributorId: contributor.id, data: null, verifyInstallation: false }) } : {}) };
      const output = fromContributor(() => plan.prepare(structuredClone(selected.contextFiles), read));
      const set = parseInstructionSet({ skills: selected.skills, contextFiles: output.files });
      const instructions = selectInstructions(set, "all", "all");
      const context = parseContextStart({ contributorId: contributor.id, data: output.data, verifyInstallation: output.verifyInstallation });
      validate();
      return { instructions, ...(contributor.onAccess !== undefined || context.data !== null || context.verifyInstallation ? { childContext: context } : {}) };
    },
  };
}

interface Offer { taskRunId: string; generation: number; toolCallId: string; fragments: ChildContextFragment[]; prefixLength: number }
function parseOffer(raw: unknown, maxPrefixLength: number): Offer {
  const value = raw as Partial<Offer> | null;
  if (!value || typeof value.taskRunId !== "string" || !value.taskRunId || typeof value.generation !== "number" || !Number.isSafeInteger(value.generation) || value.generation < 1 ||
      typeof value.toolCallId !== "string" || !value.toolCallId || !Array.isArray(value.fragments) || value.fragments.length === 0 ||
      typeof value.prefixLength !== "number" || !Number.isSafeInteger(value.prefixLength) || value.prefixLength < 1 || value.prefixLength > maxPrefixLength) throw err("INVALID", "Malformed child context offer");
  const fragments = value.fragments.map((f): ChildContextFragment => {
    if (!f || typeof f !== "object") throw err("INVALID", "Malformed child context fragment");
    const { key, text, offset, replay, file } = f;
    if (typeof key !== "string" || !key || typeof text !== "string" || !text || !Number.isSafeInteger(offset)) throw err("INVALID", "Malformed child context fragment");
    return { key, text, offset, replay: replay === "tool-result-only" ? replay : parseReplaySection(replay),
      ...(file === undefined ? {} : { file: parseInstructionSet({ skills: [], contextFiles: [file] }).contextFiles[0]! }) };
  });
  const { taskRunId, generation, toolCallId, prefixLength } = value;
  const offer = { taskRunId, generation, toolCallId, fragments, prefixLength };
  bounded(offer, MAX_PAYLOAD_BYTES);
  const prefix = new Uint32Array(prefixLength);
  for (const { text, offset } of fragments) {
    if (offset < 0 || offset > prefixLength - text.length) throw err("INVALID", "Child context fragment outside delivered prefix");
    for (let j = 0; j < text.length; j++) {
      const unit = text.charCodeAt(j) + 1, at = offset + j;
      if (prefix[at] !== 0 && prefix[at] !== unit) throw err("INVALID", "Inconsistent child context fragment positions");
      prefix[at] = unit;
    }
  }
  return offer;
}

function retained(offer: Offer, revision: number): RetainedFragment[] {
  return offer.fragments.flatMap(({ text, offset, replay }) => replay === "tool-result-only" ? [] : [{ text, offset, ...replay, toolCallId: offer.toolCallId, revision }]);
}

export class ChildContextReceipts {
  readonly record: AgentRecord;
  readonly accepted: ChildContextFragment[] = [];
  readonly retainedFragments: RetainedFragment[] = [];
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
    if (this.record.childContext && this.record.desiredLifecycle === "open") this.run = { taskRunId, generation, interrupted: false };
  }
  interrupt(taskRunId: unknown): void { if (this.run && this.run.taskRunId === taskRunId) this.run.interrupted = true; }
  retire(): void { this.run = null; this.unresolved += this.offers.size; this.offers.clear(); }

  private inGeneration(taskRunId: unknown, generation: unknown): boolean {
    return this.run !== null && this.run.taskRunId === taskRunId && this.run.generation === generation && this.record.currentTaskRunId === taskRunId && this.record.executionGeneration === generation;
  }

  access(contributor: ChildContextContributor, tool: string, workdir: string, taskRunId: string, generation: number): ChildContextAccess | undefined {
    const context = this.record.childContext;
    if (!this.inGeneration(taskRunId, generation) || this.run!.interrupted || !context || context.contributorId !== contributor.id) return undefined;
    const pending = [...this.offers.values()].filter(p => p.taskRunId === taskRunId && p.generation === generation).flatMap(p => p.fragments);
    return structuredClone({ tool, workdir, data: context.data, files: this.held().contextFiles, accepted: this.accepted, pending });
  }

  private checkExecution(offer: Offer): void {
    if (!this.inGeneration(offer.taskRunId, offer.generation) || this.run!.interrupted || this.record.desiredLifecycle !== "open") throw err("INVALID", "Child context offer does not belong to this execution");
  }

  private checkBudget(offer: Offer, revision: number): void {
    const outstanding = [...this.offers.values()].flatMap(p => p.fragments);
    const fragments = [...this.accepted, ...outstanding, ...offer.fragments];
    bounded(fragments.map(f => f.key), MAX_INSTRUCTION_BYTES);
    bounded(fragments.map(f => f.text), MAX_PAYLOAD_BYTES);
    const retainedFragments = [...this.retainedFragments, ...[...this.offers].flatMap(([seq, pending]) => retained(pending, seq)), ...retained(offer, revision)];
    bounded({ ok: true, retainedFragments }, MAX_PAYLOAD_BYTES);
    const { skills, contextFiles } = this.record.instructions;
    selectInstructions({ skills, contextFiles: [...contextFiles, ...fragments.flatMap(f => f.file ? [f.file] : [])] }, "all", "all");
  }

  restore(revision: number, raw: unknown, maxPrefixLength: number): void {
    try { const offer = parseOffer(raw, maxPrefixLength); this.checkExecution(offer); this.checkBudget(offer, revision); this.offers.set(revision, offer); }
    catch (error) { throw err("RECOVERY_CORRUPT", `Invalid child context offer: ${String(error)}`); }
  }

  prepareOffer(taskRunId: string, generation: number, toolCallId: string, fragments: ChildContextFragment[], prefix: string, maxPrefixLength: number): (store: RunStore) => number {
    if (typeof prefix !== "string" || prefix.length > maxPrefixLength) throw err("INVALID", "Child context exceeds the tool reply limit");
    const offer = parseOffer({ taskRunId, generation, toolCallId, fragments: structuredClone(fragments), prefixLength: prefix.length }, maxPrefixLength);
    if (!offer.fragments.every(f => prefix.startsWith(f.text, f.offset))) throw err("INVALID", "Child context fragment differs from the delivered prefix");
    this.checkBudget(offer, Number.MAX_SAFE_INTEGER);
    return store => {
      this.checkExecution(offer);
      const revision = store.append("agent.context_offered", { agentId: this.record.id, ...offer }).seq;
      this.offers.set(revision, offer);
      return revision;
    };
  }

  accept(revision: unknown, taskRunId: unknown, generation: unknown, store: RunStore | null): boolean {
    const offer = typeof revision === "number" ? this.offers.get(revision) : undefined;
    if (!offer || typeof revision !== "number" || !this.inGeneration(taskRunId, generation) || taskRunId !== offer.taskRunId || generation !== offer.generation) return false;
    if (store) store.append("agent.context_accepted", { agentId: this.record.id, taskRunId, generation, revision });
    this.offers.delete(revision);
    this.accepted.push(...offer.fragments);
    this.retainedFragments.push(...retained(offer, revision));
    return true;
  }
}
