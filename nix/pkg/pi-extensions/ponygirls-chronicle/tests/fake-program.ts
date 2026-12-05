/** The fake collector program as an executable in a directory of its own, with the file it answers from. */
import { chmodSync, existsSync, mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import type { CollectorControls } from "../src/contract.ts";
import { HEALTHY, type CollectorState } from "./fixtures.ts";

export type FakeMode = "summary" | "disabled" | "uninitialized" | "unconfigured" | "failed" | "old" | "garbage" | "partial" | "flood" | "pour" | "hang";

/** What the fake program answers from; see tests/fake-collector.mjs. */
export interface FakeWorld {
  mode: FakeMode;
  code: string;
  delayMs: number;
  floodBytes: number;
  /** The file every run appends its start and its end to, or null. */
  log: string | null;
  /** The file every run writes its process id to, or null. */
  pidFile: string | null;
  state: CollectorState;
  controls: CollectorControls;
  configured: readonly string[];
}

export interface FakeProgram {
  /** The executable: what `PONYGIRLS_CHRONICLE_COLLECTOR_BIN` would name. */
  readonly program: string;
  /** An existing directory to ask about, with a subdirectory `inner`. */
  readonly directory: string;
  /** Changes what the program answers from now on. */
  set(change: Partial<FakeWorld>): void;
  world(): FakeWorld;
  /** The file a world may name as its `log`. */
  readonly logPath: string;
  /** The file a world may name as its `pidFile`. */
  readonly pidPath: string;
  /** The process id of the newest run that wrote one, or null. */
  pid(): number | null;
  /** The starts and ends of the runs that were logged, in order. */
  log(): string[];
  remove(): void;
}

const SCRIPT = join(import.meta.dirname, "fake-collector.mjs");

/**
 * `launcher`: how the executable starts the program. "exec" replaces the shell with it, so that the process the
 * adapter started is the program; "child" leaves the shell waiting for it, as a wrapper script that does more
 * than start a program does.
 */
export function fakeProgram(launcher: "exec" | "child"): FakeProgram {
  const root = mkdtempSync(join(tmpdir(), "chronicle-fake-"));
  const worldPath = join(root, "world.json");
  const logPath = join(root, "runs.log");
  const pidPath = join(root, "run.pid");
  const program = join(root, "chronicle-collector");
  const directory = join(root, "project");
  mkdirSync(join(directory, "inner"), { recursive: true });
  const write = (world: FakeWorld): void => { writeFileSync(worldPath, JSON.stringify(world)); };
  const read = (): FakeWorld => JSON.parse(readFileSync(worldPath, "utf8")) as FakeWorld;
  write({ mode: "summary", code: "spool-busy", delayMs: 0, floodBytes: 0, log: null, pidFile: null, state: HEALTHY, controls: { paused: false, exclusions: [] }, configured: [] });
  // The program is one path, as the real one is: the node that runs the tests and the file to answer from are in it.
  writeFileSync(program, `#!/bin/sh\n${launcher === "exec" ? "exec " : ""}'${process.execPath}' '${SCRIPT}' '${worldPath}' "$@"\n`);
  chmodSync(program, 0o755);
  return {
    program, directory, logPath, pidPath,
    pid: () => existsSync(pidPath) ? Number(readFileSync(pidPath, "utf8")) : null,
    set: (change) => { write({ ...read(), ...change }); },
    world: read,
    log: () => existsSync(logPath) ? readFileSync(logPath, "utf8").split("\n").filter((line) => line !== "") : [],
    remove: () => { rmSync(root, { recursive: true, force: true }); },
  };
}
