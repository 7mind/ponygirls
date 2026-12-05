/**
 * The collector as its command-line program: every question is one run of it. The program finds its own
 * configuration; this adapter reads none of the collector's files.
 *
 * Every run is a session of its own, outside the terminal's job control. A collector command holds a read lock
 * on the collector's spool for the moment of its read; the terminal's suspend signal reaches every process of
 * Pi's foreground group, and a command frozen at that moment would make the daemon's next write wait out its
 * limit and exit. For the same reason no run outlives its timeout or the Pi session that asked.
 */
import { spawn, type ChildProcessByStdio } from "node:child_process";
import type { Readable } from "node:stream";
import { formatBytes } from "@ponygirls/pi-ui";
import type { Collector, ControlsAnswer, SummaryAnswer, TextAnswer, Unanswered } from "./collector.ts";
import { decodeControls, decodeFailureCode, decodeSummaryReply } from "./contract.ts";

/** Names the program when it is set, as the Home Manager wrapper of Pi can set it. */
export const PROGRAM_VARIABLE = "PONYGIRLS_CHRONICLE_COLLECTOR_BIN";
/** The program on PATH when the variable is unset. */
export const PROGRAM_ON_PATH = "chronicle-collector";
/**
 * How long one run may take. The collector itself waits up to 10 s for its state database before it fails with
 * `spool-busy`; the bound lies above that, so that the code is what the user reads.
 */
export const ANSWER_TIMEOUT_MS = 15_000;
/**
 * The longest answer taken, on stdout or stderr; the program is ended there. A summary or a control's answer
 * that long is refused. The complete status grows with the collector's history and is cut there instead.
 */
export const ANSWER_LIMIT_BYTES = 1024 * 1024;
/** Characters of a failure's own words that are kept. */
const REASON_LIMIT = 200;
const SECOND_MS = 1000;
const KILL = "SIGKILL";
const LINE_FEED = 0x0a;
/** What a question answers that was under way, or waiting its turn, when the session ended. */
const ABANDONED: Unanswered = { kind: "failed", reason: "the Pi session ended" };
const CONTROL_CHARACTERS = /[\u0000-\u001f\u007f-\u009f\u2028\u2029]+/g;

export function collectorProgram(configured: string | undefined): string {
  return configured === undefined ? PROGRAM_ON_PATH : configured;
}

export interface ProgramOptions {
  /** A path, or a name that is looked up on PATH. */
  readonly program: string;
  readonly timeoutMs: number;
  readonly limitBytes: number;
}

/** How a run ended: with an exit status and what it printed, or without either. */
type Run = { readonly kind: "exited"; readonly status: number; readonly stdout: string; readonly stderr: string } | Unanswered;
/** What a run is when its output passed the bound; `within` is the output up to the bound. */
type Overflow = (within: Buffer) => Run;

/** The first line of what a program printed, without control characters and bounded. */
function firstLine(printed: string): string {
  const line = printed.trim().split("\n")[0]!.replace(CONTROL_CHARACTERS, " ").trim();
  return line.length > REASON_LIMIT ? `${line.slice(0, REASON_LIMIT - 1)}…` : line;
}

export class ProgramCollector implements Collector {
  private readonly options: ProgramOptions;
  /** The reading under way and those that wait for it: one process at a time reads. */
  private readings: Promise<unknown> = Promise.resolve();
  /** Ends the run of each process that is alive. */
  private readonly alive = new Set<() => void>();
  /** Counts the sessions that ended: a reading that waited through such an end is not started. */
  private abandoned = 0;

  constructor(options: ProgramOptions) {
    this.options = options;
  }

  summary(path: string): Promise<SummaryAnswer> {
    return this.reading(async () => {
      const run = await this.run(["--summary", path, "--json"], this.refused);
      if (run.kind !== "exited") return run;
      if (run.status !== 0) return this.failure(run);
      try {
        return decodeSummaryReply(run.stdout);
      } catch (error) {
        return { kind: "failed", reason: `the answer does not fit the contract: ${(error as Error).message}` };
      }
    });
  }

  pause(): Promise<ControlsAnswer> { return this.control(["--pause"]); }
  resume(): Promise<ControlsAnswer> { return this.control(["--resume"]); }
  exclude(path: string): Promise<ControlsAnswer> { return this.control(["--exclude", path]); }
  include(path: string): Promise<ControlsAnswer> { return this.control(["--unexclude", path]); }

  statusText(): Promise<TextAnswer> {
    return this.reading(async () => {
      // Over the bound the text is its whole lines within the bound, and a last line that says so.
      const run = await this.run(["--status"], (within) => ({
        kind: "exited", status: 0, stderr: "",
        stdout: `${within.subarray(0, within.lastIndexOf(LINE_FEED) + 1).toString("utf8")}(cut at ${formatBytes(this.options.limitBytes)}; ${PROGRAM_ON_PATH} --status prints all of it)\n`,
      }));
      if (run.kind !== "exited") return run;
      return run.status === 0 ? { kind: "text", text: run.stdout } : this.failure(run);
    });
  }

  abandon(): void {
    this.abandoned += 1;
    for (const end of [...this.alive]) end();
  }

  private async control(command: readonly string[]): Promise<ControlsAnswer> {
    const run = await this.run([...command, "--json"], this.refused);
    if (run.kind !== "exited") return run;
    if (run.status !== 0) return this.failure(run);
    try {
      return { kind: "controls", controls: decodeControls(run.stdout) };
    } catch (error) {
      return { kind: "failed", reason: `the answer does not fit the contract: ${(error as Error).message}` };
    }
  }

  /** Runs after the readings asked for before it, whatever they answered. */
  private reading<Answer>(read: () => Promise<Answer>): Promise<Answer | Unanswered> {
    const asked = this.abandoned;
    const next = this.readings.then<Answer | Unanswered>(() => this.abandoned === asked ? read() : ABANDONED);
    this.readings = next;
    return next;
  }

  /** The program's own code where it printed one, else its exit status and what it said. */
  private failure(run: { readonly status: number; readonly stderr: string }): Unanswered {
    const code = decodeFailureCode(run.stderr);
    if (code !== null) return { kind: "failed", reason: firstLine(code) };
    const said = firstLine(run.stderr);
    return { kind: "failed", reason: said === "" ? `exit status ${run.status}` : `exit status ${run.status}: ${said}` };
  }

  private readonly refused: Overflow = () => ({ kind: "failed", reason: `the answer is longer than ${formatBytes(this.options.limitBytes)}` });

  /** `overflow` decides what the run is when its standard output passes the bound; an error output that long is refused. */
  private run(args: readonly string[], overflow: Overflow): Promise<Run> {
    const { program, timeoutMs, limitBytes } = this.options;
    return new Promise((resolve) => {
      let child: ChildProcessByStdio<null, Readable, Readable>;
      try {
        // `detached` makes the process the leader of a session and a process group of its own.
        child = spawn(program, [...args], { detached: true, stdio: ["ignore", "pipe", "pipe"], windowsHide: true });
      } catch (error) {
        // Node refuses a name it cannot pass on (an empty one) before it starts anything.
        resolve({ kind: "failed", reason: `the program cannot be started (${firstLine((error as Error).message)})` });
        return;
      }
      const stdout: Buffer[] = [];
      const stderr: Buffer[] = [];
      let settled = false;
      const settle = (run: Run): void => {
        if (settled) return;
        settled = true;
        clearTimeout(timer);
        this.alive.delete(abandon);
        resolve(run);
      };
      /** Ends the process and whatever it started in its group; the run is over with `run`, not with what the process still prints. */
      const end = (run: Run): void => {
        if (settled) return;
        settle(run);
        child.stdout.destroy();
        child.stderr.destroy();
        try {
          if (child.pid === undefined) child.kill(KILL);
          else process.kill(-child.pid, KILL);
        } catch (error) {
          // The group is gone when its last process ended between the decision and the signal.
          if ((error as NodeJS.ErrnoException).code !== "ESRCH") throw error;
        }
      };
      const abandon = (): void => { end(ABANDONED); };
      this.alive.add(abandon);
      const timer = setTimeout(() => { end({ kind: "failed", reason: `no answer within ${timeoutMs / SECOND_MS}s` }); }, timeoutMs);
      const collect = (chunks: Buffer[], over: Overflow) => {
        let taken = 0;
        return (chunk: Buffer): void => {
          const room = limitBytes - taken;
          taken += chunk.length;
          if (chunk.length > room) end(over(Buffer.concat([...chunks, chunk.subarray(0, room)])));
          else chunks.push(chunk);
        };
      };
      child.stdout.on("data", collect(stdout, overflow));
      child.stderr.on("data", collect(stderr, this.refused));
      child.on("error", (error: NodeJS.ErrnoException) => {
        settle(error.code === "ENOENT" ? { kind: "absent" } : { kind: "failed", reason: `the program cannot be started (${String(error.code)})` });
      });
      child.on("close", (status, signal) => {
        settle(status === null
          ? { kind: "failed", reason: `the program was ended by ${String(signal)}` }
          : { kind: "exited", status, stdout: Buffer.concat(stdout).toString("utf8"), stderr: Buffer.concat(stderr).toString("utf8") });
      });
    });
  }
}
