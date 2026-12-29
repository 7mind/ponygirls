import { spawn } from "node:child_process";

export type Environment = Record<string, string>;

export interface Invocation {
  file: string;
  args: string[];
  cwd: string;
  env: Environment;
  timeoutMs: number;
  maxBytes: number;
}

export interface Execution {
  code: number | null;
  timedOut: boolean;
  stdout: Buffer;
  stderr: Buffer;
  truncated: boolean;
}

export interface Executor {
  run(input: Invocation): Promise<Execution>;
}

class Capture {
  readonly buffer: Buffer;
  length = 0;
  truncated = false;

  constructor(limit: number) { this.buffer = Buffer.alloc(limit); }

  append(bytes: Buffer): void {
    const written = bytes.copy(this.buffer, this.length);
    this.length += written;
    if (written < bytes.length) this.truncated = true;
  }

  bytes(): Buffer { return this.buffer.subarray(0, this.length); }
}

export class HostExecutor implements Executor {
  private readonly signal: AbortSignal;

  constructor(signal: AbortSignal) { this.signal = signal; }

  run(input: Invocation): Promise<Execution> {
    return new Promise((resolve, reject) => {
      this.signal.throwIfAborted();
      const stdout = new Capture(input.maxBytes);
      const stderr = new Capture(input.maxBytes);
      const child = spawn(input.file, input.args, {
        cwd: input.cwd, env: input.env, stdio: ["ignore", "pipe", "pipe"], detached: true,
      });
      // EMFILE/ENFILE schedule a spawn error but leave stdio uninitialized.
      if (!child.stdout || !child.stderr) {
        child.once("error", reject);
        return;
      }
      let timedOut = false;
      const stop = () => {
        cleanup();
        // A child of the digester may still hold the pipes after its parent exits.
        try {
          if (child.pid !== undefined) process.kill(-child.pid, "SIGKILL");
        } catch (error) {
          if ((error as NodeJS.ErrnoException).code !== "ESRCH") reject(error);
        }
        child.stdout.destroy();
        child.stderr.destroy();
      };
      const cleanup = () => {
        clearTimeout(deadline);
        this.signal.removeEventListener("abort", stop);
      };
      const fail = (error: Error) => {
        cleanup();
        reject(error);
      };
      child.once("error", fail);
      this.signal.addEventListener("abort", stop, { once: true });
      const deadline = setTimeout(() => {
        timedOut = true;
        stop();
      }, input.timeoutMs);
      child.stdout.on("data", bytes => stdout.append(bytes));
      child.stderr.on("data", bytes => stderr.append(bytes));
      const pipeError = (error: Error) => { fail(error); stop(); };
      child.stdout.on("error", pipeError);
      child.stderr.on("error", pipeError);
      child.once("close", code => {
        cleanup();
        child.off("error", fail);
        child.stdout.off("error", pipeError);
        child.stderr.off("error", pipeError);
        if (this.signal.aborted) return reject(this.signal.reason);
        resolve({ code, timedOut, stdout: stdout.bytes(), stderr: stderr.bytes(), truncated: stdout.truncated });
      });
    });
  }
}

export interface MemoryResponse {
  code: number | null;
  elapsedMs: number;
  stdout: string;
  stderr: string;
}

export class MemoryExecutor implements Executor {
  readonly calls: Invocation[] = [];
  readonly response: MemoryResponse | Error;

  private readonly signal: AbortSignal;

  constructor(response: MemoryResponse | Error, signal: AbortSignal) {
    this.response = response;
    this.signal = signal;
  }

  async run(input: Invocation): Promise<Execution> {
    this.signal.throwIfAborted();
    this.calls.push(input);
    if (this.response instanceof Error) throw this.response;
    const { stdout, stderr, elapsedMs, code } = this.response;
    const timedOut = elapsedMs >= input.timeoutMs;
    return {
      code: timedOut ? null : code, timedOut,
      stdout: Buffer.from(stdout).subarray(0, input.maxBytes),
      stderr: Buffer.from(stderr).subarray(0, input.maxBytes),
      truncated: Buffer.byteLength(stdout) > input.maxBytes,
    };
  }
}
