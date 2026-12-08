export type ChildContextErrorCode = "INVALID" | "POLICY_DENIED" | "PAYLOAD_TOO_LARGE";
export class ChildContextError extends Error {
  readonly code: ChildContextErrorCode;
  constructor(code: ChildContextErrorCode, message: string) { super(message); this.code = code; }
}

export interface ChildContextScope { rootSessionId: string; cwd: string }
export interface ContextFile { path: string; content: string }
export interface ReplaySection { readonly section: string; readonly separator: string }
export interface ChildContextFragment {
  readonly key: string;
  readonly text: string;
  readonly offset: number;
  readonly replay: "tool-result-only" | ReplaySection;
  readonly file?: ContextFile;
}
export type FileSelection = "all" | string[] | null;

export interface ChildContextSpawn {
  ownerId: string | null;
  ownerCwd: string;
  ownerData: string | null;
  ownerFragments: readonly ChildContextFragment[];
  availableFiles: ContextFile[] | null;
  selection: FileSelection;
}
export interface AccessDirectory { path: string; dev: string; ino: string; birth: string }
export interface WorkspaceFileGroup { directory: string; names: readonly string[]; required: boolean }
export type WorkspaceRead = (directories: readonly string[]) => readonly WorkspaceFileGroup[];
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
  data: string | null;
  files: readonly ContextFile[];
  accepted: readonly ChildContextFragment[];
  pending: readonly ChildContextFragment[];
}
export interface ChildAccessPlan {
  workspace: WorkspaceRead | null;
  finish(files: ContextFile[], latest: ChildContextAccess): { prefix: string; fragments: ChildContextFragment[] } | undefined;
  failure?(): string;
}
export interface ChildContextContributor {
  id: string;
  plan?(spawn: ChildContextSpawn): ChildContextPlan | undefined;
  observes?(access: ChildContextAccess): boolean;
  onAccess?(access: ChildContextAccess, directory: Readonly<AccessDirectory>): ChildAccessPlan | undefined;
}
export interface ChildContextRecipient {
  agentId: string;
  parentId: string | null;
  path: string;
  kind: "ordinary" | "reviewer";
  desiredLifecycle: "open" | "closed";
  observed: "queued" | "starting" | "running" | "awaiting_parent" | "settled" | "lost";
  startupPaths: string[];
  expectedHash: string;
  acceptedKeys: string[];
  pendingOffers: number;
}
export interface ChildContextInstallation { agentId: string; installedHash: string | null }
export interface ChildContextSnapshot {
  recipients: ChildContextRecipient[];
  installations: ChildContextInstallation[];
  storageFailed: boolean;
}

export interface ChildContextBus {
  emit(channel: string, value: unknown): void;
  on(channel: string, listener: (value: unknown) => void): () => void;
}

const REGISTER = "ponygirls:child-context:register:v1";
const ATTACHED = "ponygirls:child-context:attached:v1";
const INSPECT = "ponygirls:child-context:inspect:v2";
interface Registration extends ChildContextScope { contributor: ChildContextContributor; signal: AbortSignal; refuse(reason: string): void }
interface Inspection extends ChildContextScope { contributorId: string; reply(snapshot: ChildContextSnapshot): void }
function matches(scope: ChildContextScope | null, other: ChildContextScope | undefined): boolean {
  return scope !== null && other !== undefined && other !== null && scope.rootSessionId === other.rootSessionId && scope.cwd === other.cwd;
}

function validContributor(value: ChildContextContributor | undefined): value is ChildContextContributor {
  return typeof value?.id === "string" && value.id.length > 0 && (typeof value.plan === "function" || typeof value.onAccess === "function") &&
    (value.plan === undefined || typeof value.plan === "function") && (value.observes === undefined || typeof value.observes === "function") &&
    (value.onAccess === undefined || typeof value.onAccess === "function");
}

export function registerChildContext(bus: ChildContextBus, scope: ChildContextScope, contributor: ChildContextContributor, onRefused: (reason: string) => void): () => void {
  if (!validContributor(contributor)) throw new Error("Invalid child context contributor");
  const lifetime = new AbortController();
  const request: Registration = { ...scope, contributor, signal: lifetime.signal, refuse(reason) { revoke(); onRefused(reason); } };
  const offer = () => bus.emit(REGISTER, request);
  const stop = bus.on(ATTACHED, value => { if (matches(scope, value as ChildContextScope)) offer(); });
  const revoke = () => { stop(); lifetime.abort(); };
  offer();
  return revoke;
}

export function requestChildContextEvidence(bus: ChildContextBus, scope: ChildContextScope, contributorId: string): ChildContextSnapshot | undefined {
  let result: ChildContextSnapshot | undefined;
  bus.emit(INSPECT, { ...scope, contributorId, reply: snapshot => { result = snapshot; } } satisfies Inspection);
  return result;
}

export function hostChildContext(bus: ChildContextBus, evidence: (contributorId: string) => ChildContextSnapshot | undefined) {
  let scope: ChildContextScope | null = null;
  let active: { request: Registration; lease: ChildContextContributor } | undefined;
  const clear = () => { active?.request.signal.removeEventListener("abort", clear); active = undefined; };
  const stopRegister = bus.on(REGISTER, value => {
    const request = value as Registration;
    if (!matches(scope, request) || !(request.signal instanceof AbortSignal) || request.signal.aborted || typeof request.refuse !== "function" || !validContributor(request.contributor)) return;
    if (active) {
      if (active.request !== request) request.refuse(`Child context contributor slot is occupied by ${active.lease.id}`);
      return;
    }
    const source = request.contributor;
    active = { request, lease: { id: source.id, ...(source.plan && { plan: source.plan.bind(source) }),
      ...(source.observes && { observes: source.observes.bind(source) }), ...(source.onAccess && { onAccess: source.onAccess.bind(source) }) } };
    request.signal.addEventListener("abort", clear, { once: true });
  });
  const stopInspect = bus.on(INSPECT, value => {
    const request = value as Inspection;
    if (!matches(scope, request) || typeof request.contributorId !== "string" || typeof request.reply !== "function") return;
    const snapshot = evidence(request.contributorId);
    if (snapshot !== undefined) request.reply(snapshot);
  });
  return {
    attach(next: ChildContextScope) {
      if (matches(scope, next)) return;
      clear();
      scope = { ...next };
      bus.emit(ATTACHED, scope);
    },
    current: () => active?.lease,
    close() { clear(); scope = null; stopRegister(); stopInspect(); },
  };
}
