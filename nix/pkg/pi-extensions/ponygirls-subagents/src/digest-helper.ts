/** Runs only inside the task's job. Lookup (including symlinks) sees exactly the digester's filesystem. */
import { spawn } from "node:child_process";
import { accessSync, constants } from "node:fs";
import { fileURLToPath } from "node:url";
import { digestOf, type Execution, type Executor, type Invocation } from "../../task-digest/index.ts";
import type { DigestInput, DigestFrame } from "./worker-digest.ts";

function readable(path: string): boolean {
  try { accessSync(path, constants.R_OK); return true; }
  catch { return false; }
}

class JobExecutor implements Executor {
  invoked = false;

  // Stay in the helper's group/namespace: its owner times and stops the entire job, including lookup.
  run(input: Invocation): Promise<Execution> {
    return new Promise((resolve, reject) => {
      const child = spawn(input.file, input.args, { cwd: input.cwd, env: input.env, stdio: ["ignore", "pipe", "pipe"] });
      const stdout = Buffer.alloc(input.maxBytes), stderr = Buffer.alloc(input.maxBytes);
      let out = 0, error = 0, truncated = false;
      child.once("spawn", () => { this.invoked = true; });
      child.stdout.on("data", (bytes: Buffer) => {
        const copied = bytes.copy(stdout, out);
        out += copied;
        if (copied < bytes.length) truncated = true;
      });
      child.stderr.on("data", (bytes: Buffer) => { error += bytes.copy(stderr, error); });
      child.stdout.once("error", reject);
      child.stderr.once("error", reject);
      child.once("error", reject);
      child.once("close", code => resolve({ code, timedOut: false, stdout: stdout.subarray(0, out), stderr: stderr.subarray(0, error), truncated }));
    });
  }
}

async function run(input: DigestInput): Promise<DigestFrame> {
  const { project, user, ...facts } = input;
  const executor = new JobExecutor();
  const digest = await digestOf({
    ...facts, node: process.execPath, env: process.env as Record<string, string>, allowPath: readable,
    directories: { project, user: readable(user) ? user : null, shipped: fileURLToPath(new URL("../../task-digest/shipped/", import.meta.url)) },
  }, executor);
  if (digest.source === "digester") return { status: "ran", text: digest.text };
  return { status: executor.invoked ? "failed" : "not_found_or_not_runnable", note: digest.note! };
}

const frame = await run(JSON.parse(process.argv[2]!) as DigestInput);
process.stdout.write(JSON.stringify(frame) + "\n");
