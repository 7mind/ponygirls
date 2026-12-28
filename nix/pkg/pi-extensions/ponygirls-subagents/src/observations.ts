import { spawn } from "node:child_process";
import { fileURLToPath } from "node:url";
import { isAbsolute } from "node:path";
import type { GitTree } from "./types.ts";

export interface ObservationInput {
  git: GitTree;
  shared: boolean;
  scope?: readonly string[];
}

export interface WorkspaceFacts {
  base: string;
  head: string;
  shared: boolean;
  dirty: number;
  changed: number;
  outsideScope?: string[];
  outsideOmitted?: number;
}

export interface WorkspaceObserver {
  observe(input: ObservationInput, signal: AbortSignal): Promise<WorkspaceFacts>;
}

export class InMemoryWorkspaceObserver implements WorkspaceObserver {
  calls: ObservationInput[] = [];
  handler: WorkspaceObserver["observe"] = async ({ git, shared, scope }) => ({
    base: git.baseCommit, head: git.baseCommit, dirty: 0, changed: 0, shared,
    ...(scope === undefined ? {} : { outsideScope: [], outsideOmitted: 0 }),
  });

  observe(input: ObservationInput, signal: AbortSignal): Promise<WorkspaceFacts> {
    this.calls.push(input);
    return this.handler(input, signal);
  }
}

const MAX_OBSERVATION_BYTES = 64 * 1024;

export class ProcessWorkspaceObserver implements WorkspaceObserver {
  private readonly path: string;
  constructor(path: string) {
    this.path = path.split(":").filter(isAbsolute).join(":");
  }

  async observe(input: ObservationInput, signal: AbortSignal): Promise<WorkspaceFacts> {
    signal.throwIfAborted();
    const request = JSON.stringify(input);
    if (!/^(?:[a-f0-9]{40}|[a-f0-9]{64})$/.test(input.git.baseCommit) || Buffer.byteLength(request) > MAX_OBSERVATION_BYTES) {
      throw new Error("unavailable workspace");
    }
    const helper = fileURLToPath(new URL("./observe-workspace.ts", import.meta.url));
    return new Promise((resolve, reject) => {
      const child = spawn(process.execPath, [helper], {
        detached: true, stdio: ["pipe", "pipe", "ignore"],
        env: { PATH: this.path, GIT_OPTIONAL_LOCKS: "0", GIT_TERMINAL_PROMPT: "0", GIT_CONFIG_NOSYSTEM: "1", GIT_CONFIG_GLOBAL: "/dev/null", GIT_NO_LAZY_FETCH: "1" },
      });
      const stop = () => {
        if (child.pid && child.exitCode === null && child.signalCode === null) {
          try { process.kill(-child.pid, "SIGKILL"); } catch { /* already stopped */ }
        }
        reject(new Error("observation stopped"));
      };
      signal.addEventListener("abort", stop, { once: true });
      child.on("error", reject);
      child.stdin.on("error", stop);
      child.stdin.end(request);
      let bytes = 0;
      const output: Buffer[] = [];
      child.stdout.on("error", stop);
      child.stdout.on("data", (part: Buffer) => {
        bytes += part.length;
        if (bytes > MAX_OBSERVATION_BYTES) stop();
        else output.push(part);
      });
      child.once("close", code => {
        signal.removeEventListener("abort", stop);
        if (code !== 0) return reject(new Error("workspace read failed"));
        try { resolve(JSON.parse(Buffer.concat(output).toString("utf8"))); }
        catch (e) { reject(e); }
      });
    });
  }
}
