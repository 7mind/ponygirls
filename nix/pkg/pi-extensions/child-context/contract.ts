export type ChildContextErrorCode = "INVALID" | "POLICY_DENIED" | "PAYLOAD_TOO_LARGE";
export class ChildContextError extends Error {
  readonly code: ChildContextErrorCode;
  constructor(code: ChildContextErrorCode, message: string) { super(message); this.code = code; }
}

export interface ChildContextScope { rootSessionId: string; cwd: string }
export interface ContextFile { path: string; content: string }
export interface ChildContextFragment { key: string; text: string; file?: ContextFile }
export type FileSelection = "all" | string[] | null;

export interface ChildContextSpawn {
  ownerId: string | null;
  ownerCwd: string;
  ownerData: string | null;
  ownerFragments: readonly ChildContextFragment[];
  availableFiles: ContextFile[] | null;
  selection: FileSelection;
}
export interface WorkspaceRead {
  ancestorNames: readonly string[];
  relativeFiles: readonly string[];
  knownPaths: readonly string[];
}
export type WorkspaceReadResult = { files: ContextFile[] } | { error: unknown };
export interface ChildContextPlan {
  availableFiles: ContextFile[] | null;
  selection: FileSelection;
  workspace: WorkspaceRead | null;
  prepare(selected: ContextFile[], read: WorkspaceReadResult): { files: ContextFile[]; data: string | null; verifyInstallation: boolean };
  validate(): void;
}
export interface ChildContextAccess {
  tool: string;
  workdir: string;
  data: string;
  files: readonly ContextFile[];
  accepted: readonly ChildContextFragment[];
  pending: readonly ChildContextFragment[];
}
export interface ChildAccessPlan {
  ancestorNames: readonly string[];
  knownPaths: readonly string[];
  finish(files: ContextFile[], latest: ChildContextAccess): { prefix: string; fragments: ChildContextFragment[] } | undefined;
  failure(): string;
}
export interface ChildContextContributor {
  id: string;
  plan(spawn: ChildContextSpawn): ChildContextPlan | undefined;
  observes?(access: ChildContextAccess): boolean;
  onAccess?(access: ChildContextAccess, directory: string): ChildAccessPlan | undefined;
}
export interface ChildContextEvidence {
  agentId: string;
  parentId: string | null;
  label: string;
  state: string;
  startupPaths: string[];
  expectedHash: string;
  installedHashes: (string | null)[];
  acceptedKeys: string[];
  pendingOffers: number;
  storageFailed: boolean;
}

export interface ChildContextBus {
  emit(channel: string, value: unknown): void;
  on(channel: string, listener: (value: unknown) => void): () => void;
}

const REGISTER = "ponygirls:child-context:register:v1";
const ATTACHED = "ponygirls:child-context:attached:v1";
const INSPECT = "ponygirls:child-context:inspect:v1";
interface Registration extends ChildContextScope { contributor: ChildContextContributor; reply(revoke: (() => void) | null): void }
interface Inspection extends ChildContextScope { contributorId: string; reply(rows: ChildContextEvidence[]): void }
function matches(scope: ChildContextScope | null, other: ChildContextScope | undefined): boolean {
  return scope !== null && other !== undefined && other !== null && scope.rootSessionId === other.rootSessionId && scope.cwd === other.cwd;
}

export function registerChildContext(bus: ChildContextBus, scope: ChildContextScope, contributor: ChildContextContributor): () => void {
  if (!contributor.id || typeof contributor.plan !== "function") throw new Error("Invalid child context contributor");
  const revocations = new Set<() => void>();
  let conflict = false;
  const request: Registration = { ...scope, contributor, reply(revoke) { if (revoke === null) conflict = true; else revocations.add(revoke); } };
  const register = () => {
    bus.emit(REGISTER, request);
    if (conflict) throw new Error("Child context contributor slot is occupied");
  };
  const stopOwner = bus.on(REGISTER, value => {
    const other = value as Registration;
    if (other !== request && matches(scope, other) && typeof other.reply === "function") other.reply(null);
  });
  const stop = bus.on(ATTACHED, value => { if (matches(scope, value as ChildContextScope)) register(); });
  const revoke = () => { stop(); stopOwner(); for (const detach of revocations) detach(); revocations.clear(); };
  try { register(); } catch (error) { revoke(); throw error; }
  return revoke;
}

export function requestChildContextEvidence(bus: ChildContextBus, scope: ChildContextScope, contributorId: string): ChildContextEvidence[] | undefined {
  let result: ChildContextEvidence[] | undefined;
  bus.emit(INSPECT, { ...scope, contributorId, reply: rows => { result = rows; } } satisfies Inspection);
  return result;
}

export function hostChildContext(bus: ChildContextBus, evidence: (contributorId: string) => ChildContextEvidence[] | undefined) {
  let scope: ChildContextScope | null = null;
  let active: { request: Registration; lease: ChildContextContributor; revoke(): void } | undefined;
  const stopRegister = bus.on(REGISTER, value => {
    const request = value as Registration;
    if (!matches(scope, request) || typeof request.reply !== "function" || !request.contributor?.id || typeof request.contributor.plan !== "function") return;
    if (active) { request.reply(active.request === request ? active.revoke : null); return; }
    const source = request.contributor;
    const lease: ChildContextContributor = { id: source.id, plan: input => source.plan(input), observes: input => source.observes?.(input) === true, onAccess: (input, directory) => source.onAccess?.(input, directory) };
    const revoke = () => { if (active?.lease === lease) active = undefined; };
    active = { request, lease, revoke };
    request.reply(revoke);
  });
  const stopInspect = bus.on(INSPECT, value => {
    const request = value as Inspection;
    if (!matches(scope, request) || typeof request.contributorId !== "string" || typeof request.reply !== "function") return;
    const rows = evidence(request.contributorId);
    if (rows !== undefined) request.reply(rows);
  });
  return {
    attach(next: ChildContextScope) {
      if (matches(scope, next)) return;
      active = undefined;
      scope = { ...next };
      bus.emit(ATTACHED, scope);
    },
    current: () => active?.lease,
    close() { active = undefined; scope = null; stopRegister(); stopInspect(); },
  };
}
