/** One optional continuation of a background task; never run the agent's lookup in the supervisor. */
import { constants, copyFileSync, mkdirSync, mkdtempSync } from "node:fs";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";
import { DIGEST_TIMEOUT_MS } from "../../task-digest/index.ts";
import type { BackgroundLimits, EndedTask } from "./background.ts";
import { installedInView, TASK_STOP_BOUND_MS, type TaskStream, type ToolExecutor, type ToolJobResult, type ToolJobSpec } from "./sandbox.ts";

export interface DigestInput {
  digester: string;
  cwd: string;
  project: string;
  user: string;
  label: string;
  logPath: string;
  startedAt: number;
  endedAt: number;
  exitCode: number | null;
  signal: string | null;
  timedOut: boolean;
  tailBytes: number;
  tailLines: number;
}

export type DigestFrame = { status: "ran"; text: string } | { status: "failed" | "not_found_or_not_runnable"; note: string };
export type DigestResult = DigestFrame | { status: "timed_out" | "not_run" | "cancelled"; note: string };

const MAX_FRAME_BYTES = 32 * 1024;
const MAX_TEXT_BYTES = 12 * 1024;
const MAX_NOTE_BYTES = 512;
const HELPER = "ponygirls-subagents/src/digest-helper.ts";
const DIGEST_FILES = [HELPER, "task-digest/index.ts", "task-digest/executor.ts", "task-digest/reader.cjs", "task-digest/output.cjs",
  "task-digest/shipped/bazel", "task-digest/shipped/junit"];

// Select the runtime inside the view: neither the supervisor's executable nor a PATH entry
// should cause a new runtime bind. The supervisor may have started with different Node flags.
const RUN_HELPER = `
compatible_node() {
  [[ -f "$1" && -x "$1" ]] &&
    "$1" -e 'process.exit(Number(process.versions.node.split(".")[0]) >= 22 && process.features.typescript ? 0 : 1)' >/dev/null 2>&1
}
preferred=$1
shift
if compatible_node "$preferred"; then exec "$preferred" "$@"; fi
IFS=: read -r -a dirs <<< "$PATH"
for dir in "\${dirs[@]}"; do
  if [[ "$dir" == /* ]] && compatible_node "$dir/node"; then
    exec "$dir/node" "$@"
  fi
done
printf '%s\\n' '{"status":"failed","note":"No compatible Node with TypeScript support in this view"}'
`;

function helperPath(spec: ToolJobSpec, directory: string): string {
  const installed = fileURLToPath(new URL("../../", import.meta.url));
  // The packaged extension is already visible through the system runtime. A development or test
  // checkout need not be: stage only these fixed files under the existing read-only log bind.
  const view = spec.view;
  if (!view || installedInView(DIGEST_FILES.map(file => join(installed, file)), view)) return join(installed, HELPER);
  const root = mkdtempSync(join(directory, "digest-"));
  for (const file of DIGEST_FILES) {
    const destination = join(root, file);
    mkdirSync(dirname(destination), { recursive: true });
    copyFileSync(join(installed, file), destination, constants.COPYFILE_EXCL);
  }
  return join(root, HELPER);
}

function validText(value: unknown, limit: number): value is string {
  return typeof value === "string" && value.isWellFormed() && !!value.trim() && Buffer.byteLength(value) <= limit;
}

/** Exactly one canonical frame: reject extra fields, duplicate keys, invalid UTF-8 and trailing data. */
function parseFrame(bytes: Buffer): DigestFrame {
  const invalid: DigestFrame = { status: "failed", note: "invalid digest helper response" };
  try {
    const wire = new TextDecoder("utf-8", { fatal: true, ignoreBOM: true }).decode(bytes);
    const { status, text, note } = JSON.parse(wire);
    let frame: DigestFrame;
    if (status === "ran" && validText(text, MAX_TEXT_BYTES)) frame = { status, text };
    else if ((status === "failed" || status === "not_found_or_not_runnable") && validText(note, MAX_NOTE_BYTES)) frame = { status, note };
    else return invalid;
    return JSON.stringify(frame) + "\n" === wire ? frame : invalid;
  } catch { return invalid; }
}

export class DigestSession {
  readonly name: string;
  private readonly controller = new AbortController();
  private readonly released = Promise.withResolvers<void>();
  readonly stopConfirmed = this.released.promise;
  private readonly cleanup = Promise.withResolvers<void>();
  private readonly early = Promise.withResolvers<void>();
  /** A deadline may release the waiter before the stop receipt, never the capacity charge. */
  readonly earlyReply = this.early.promise;
  private deadline: ReturnType<typeof setTimeout> | undefined;
  private stopDeadline: ReturnType<typeof setTimeout> | undefined;
  private cancelled = false;
  private started = false;
  private launched = false;
  private confirmed: boolean | null = null;
  private outcome: DigestResult | null = null;

  constructor(name: string) { this.name = name; }

  get result(): DigestResult | null { return this.outcome; }
  get uncertain(): boolean { return this.confirmed === false; }

  cancel(): void {
    this.cancelled = true;
    if (this.started) this.abort({ status: "cancelled", note: "digester cancelled" });
  }

  private abort(result: DigestResult): void {
    if (this.outcome) return;
    this.outcome = result;
    clearTimeout(this.deadline);
    this.early.resolve();
    this.stopDeadline = setTimeout(() => this.finish(false, result), TASK_STOP_BOUND_MS);
    this.controller.abort(result.status);
  }

  private finish(confirmed: boolean, result: DigestResult): void {
    if (confirmed) this.released.resolve();
    if (this.confirmed !== null) return;
    clearTimeout(this.deadline);
    clearTimeout(this.stopDeadline);
    this.confirmed = confirmed;
    this.outcome ??= result;
    this.cleanup.resolve();
  }

  start(command: EndedTask | null, spec: ToolJobSpec, executor: ToolExecutor, projectRoot: string, agentDir: string, limits: BackgroundLimits): Promise<void> {
    if (this.cancelled || !command || command.evidence.state === "uncertain") {
      this.finish(true, { status: "not_run", note: "digester not run" });
      return this.cleanup.promise;
    }
    this.started = true;
    const { cwd, logPath, label, startedAt, endedAt, evidence: { exitCode, signal, timedOut } } = command;
    const input: DigestInput = {
      digester: this.name, cwd, logPath, label, startedAt, endedAt, exitCode, signal, timedOut,
      tailBytes: limits.tailBytes, tailLines: limits.tailLines,
      project: join(projectRoot, ".pi", "digests"), user: join(agentDir, "digests"),
    };
    const buffer = Buffer.alloc(MAX_FRAME_BYTES);
    let length = 0;
    const task: TaskStream = {
      signal: this.controller.signal,
      launched: () => { this.launched = true; },
      draining: () => clearTimeout(this.stopDeadline),
      output: (bytes, source) => {
        if (source !== "stdout" || this.outcome) return;
        if (length + bytes.length > buffer.length) return this.abort({ status: "failed", note: "digest helper response too large" });
        length += bytes.copy(buffer, length);
      },
    };
    const failed = (): void => this.finish(!this.launched, { status: "failed", note: "digest helper unavailable" });
    const timeout: DigestResult = { status: "timed_out", note: "timed out" };
    try {
      const helper = helperPath(spec, dirname(logPath));
      // Keep the command's exact executable: bwrap derives runtime mounts from argv[0].
      const argv = [spec.argv[0]!, "-c", RUN_HELPER, "digest", process.execPath, helper, JSON.stringify(input)];
      const remaining = DIGEST_TIMEOUT_MS - Math.max(0, Date.now() - endedAt);
      if (remaining <= 0) {
        this.finish(true, timeout);
        return this.cleanup.promise;
      }
      this.deadline = setTimeout(() => this.abort(timeout), remaining);
      const complete = (result: ToolJobResult) => {
        const frame: DigestResult = result.timedOut ? timeout : result.exitCode === 0 && !result.stderr && !result.truncated
          ? parseFrame(buffer.subarray(0, length)) : { status: "failed", note: "digest helper failed" };
        this.finish(result.stopConfirmed === true, frame);
      };
      void executor.exec({ ...spec, task, argv, timeoutMs: remaining, maxOutputBytes: MAX_FRAME_BYTES }).then(complete, failed);
    } catch { failed(); }
    return this.cleanup.promise;
  }
}
