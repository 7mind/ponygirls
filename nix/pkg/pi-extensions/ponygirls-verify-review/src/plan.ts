import { Type, type Static } from "typebox";
import { Value } from "typebox/value";
import { resolve } from "node:path";

export const TOOL = "verify_review";
export const MAX_FILES = 32;
const MAX_COMMAND = 4096;
const MAX_CASES = 16;
const text = (maxLength: number) => Type.String({ minLength: 1, maxLength, pattern: "\\S" });
const check = Type.Object({
  id: Type.String({ pattern: "^[a-zA-Z0-9][a-zA-Z0-9_.-]{0,63}$" }),
  command: text(MAX_COMMAND),
}, { additionalProperties: false });
const plan = Type.Object({
  worktree: Type.Optional(Type.String({ description: "Git root; omit when the session is at the root." })),
  base: Type.Optional(Type.String({ pattern: "^(?:[a-f0-9]{40}|[a-f0-9]{64})$", description: "Full base commit; defaults to HEAD on the first call." })),
  files: Type.Array(text(1024), { minItems: 1, maxItems: MAX_FILES, description: "All changed paths plus relevant callers, relative to the root. Only shareable text files." }),
  requirements: Type.String({ minLength: 1, maxLength: 12000, pattern: "\\S", description: "Binding behavior, inputs and task-specific rules with sources. Omit the built-in review rubric, file summaries and check results: supplied automatically. No secrets." }),
  suite: text(MAX_COMMAND),
  cases: Type.Array(check, { minItems: 1, maxItems: MAX_CASES, description: "Required cases. Each command must test its case and exit nonzero on failure. Only an exact VERIFY_REVIEW_PASS <id> line from a successful suite covers it." }),
  second: Type.Boolean({ description: "True when a separate independent approval is required." }),
}, { additionalProperties: false });
export const parameters = Type.Object({
  risk: Type.String({ minLength: 1, maxLength: 1000, pattern: "\\S", description: "One risk question; on return name the correction and affected callers." }),
  plan: Type.Optional(plan),
  followUp: Type.Optional(Type.String({ minLength: 1, description: "Previous receipt ID instead of plan, for the same task and requirements. Reruns all checks." })),
}, { additionalProperties: false });

export type Plan = Static<typeof plan>;
export type Request = Static<typeof parameters>;
export type Contract = Omit<Plan, "worktree"> & { worktree: string };
export interface ModelKey { readonly provider: string; readonly id: string }

export function supported(model: ModelKey | undefined): model is ModelKey {
  if (!model) return false;
  return ((model.provider === "openai-codex" || model.provider === "openai") && /^gpt-\d+(?:\.\d+)?-sol$/.test(model.id)) ||
    ((model.provider === "ai-gateway-anthropic" || model.provider === "anthropic") && /^claude-fable-\d+(?:-\d+)?$/.test(model.id));
}

// Pi allows hooks to mutate validated arguments. Revalidate at the execution boundary.
export function request(value: unknown, cwd: string): { risk: string; plan: Contract } | { risk: string; followUp: string } {
  if (!Value.Check(parameters, value) || (value.plan === undefined) === (value.followUp === undefined)) {
    throw new Error("Supply risk and exactly one of plan or followUp");
  }
  if (value.followUp !== undefined) return { risk: value.risk, followUp: value.followUp };
  const p = value.plan!;
  if (new Set(p.files).size !== p.files.length || p.files.some(path => path.startsWith("/") || /[\x00-\x1f\x7f]/.test(path) ||
      path.split("/").some(component => ["", ".", "..", ".git"].includes(component.toLowerCase())))) throw new Error("Expected unique worktree-relative file paths");
  if (new Set(p.cases.map(c => c.id)).size !== p.cases.length || p.cases.some(c => c.id === "suite" || /[\r\n]/.test(c.id))) throw new Error("Expected distinct case IDs other than suite");
  if ([p.suite, ...p.cases.map(c => c.command), p.worktree ?? cwd].some(s => !s.trim() || s.includes("\0"))) throw new Error("Invalid command or worktree");
  return { risk: value.risk, plan: { ...structuredClone(p), worktree: resolve(cwd, p.worktree ?? ".") } };
}
