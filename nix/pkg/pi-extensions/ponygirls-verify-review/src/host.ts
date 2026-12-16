import { fileURLToPath } from "node:url";
import type { ExtensionToolContext } from "@earendil-works/pi-coding-agent";
import type { Contract } from "./plan.ts";
import type { Candidate, Execution, VerificationHost } from "./coordinator.ts";
import type { ReviewRequest } from "./reviewer.ts";

const SNAPSHOT = fileURLToPath(new URL("./snapshot.mjs", import.meta.url));
const CHECK_SECONDS = 600;
const SNAPSHOT_SECONDS = 60;
const quote = (arg: string) => "'" + arg.replaceAll("'", "'\\''") + "'";

/** All execution, including the read-only Git helper, passes through Pi tool admission and hooks. */
export class PiHost implements VerificationHost {
  readonly review: ReviewRequest;
  private readonly context: Pick<ExtensionToolContext, "executeTool">;
  constructor(context: Pick<ExtensionToolContext, "executeTool">, review: ReviewRequest) {
    this.context = context;
    this.review = review;
  }
  private async bash(worktree: string, command: string, timeout: number, signal: AbortSignal): Promise<Execution> {
    signal.throwIfAborted();
    const script = `cd -- ${quote(worktree)} || exit 1\n${command}`;
    const result = await this.context.executeTool("bash", { command: script, timeout }, { signal });
    const data = result.result.structuredContent;
    if (typeof data !== "object" || data === null || !("output" in data) || typeof data.output !== "string" ||
        !("exit_code" in data) || typeof data.exit_code !== "number" || !("truncated" in data) || typeof data.truncated !== "boolean") {
      throw new Error("Bash blocked, cancelled or missing execution evidence. Use the manual workflow.");
    }
    return { ok: !result.isError && data.exit_code === 0, output: data.output, truncated: data.truncated };
  }
  check(worktree: string, command: string, signal: AbortSignal): Promise<Execution> {
    return this.bash(worktree, command, CHECK_SECONDS, signal);
  }
  async snapshot(plan: Contract, signal: AbortSignal): Promise<Candidate> {
    const command = [process.execPath, SNAPSHOT, plan.base ?? "HEAD", ...plan.files].map(quote).join(" ");
    const { output, ok, truncated } = await this.bash(plan.worktree, command, SNAPSHOT_SECONDS, signal);
    if (truncated) throw new Error("Incomplete worktree snapshot");
    let body: unknown;
    try { body = JSON.parse(output); } catch { throw new Error("Invalid worktree snapshot"); }
    if (body && typeof body === "object" && "refused" in body && typeof body.refused === "string") throw new Error(body.refused);
    if (!ok || !candidate(body) || (plan.base !== undefined && body.base !== plan.base)) throw new Error("Unverified worktree snapshot");
    return body;
  }
}

function candidate(body: unknown): body is Candidate {
  const sha = /^(?:[a-f0-9]{40}|[a-f0-9]{64})$/;
  return typeof body === "object" && body !== null && "revision" in body && typeof body.revision === "string" && /^[a-f0-9]{64}$/.test(body.revision) &&
    "base" in body && typeof body.base === "string" && sha.test(body.base) && "head" in body && typeof body.head === "string" && sha.test(body.head) &&
    "changes" in body && typeof body.changes === "string" && body.changes.length > 0;
}
