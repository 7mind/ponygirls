// A stand-in for the collector's command-line program: it answers the commands the extension uses from one JSON
// file, as the contract of the real program states them. Usage: node fake-collector.mjs WORLD.json COMMAND…
//
// The file: { mode, code, delayMs, floodBytes, log, pidFile, state, controls, configured }. `mode` is "summary"
// for a collector that works, or what it does instead: "disabled", "uninitialized", "unconfigured" (its
// configuration file does not exist: the summary says so, every other command fails), "failed" (every command fails
// with `code`), "old" (it does not know --summary), "garbage" (it prints something else), "partial" (a summary
// without its queue), "flood" (`floodBytes` of output in lines of 64 bytes, each with its number), "pour" (the
// same, and then no end), "hang" (no answer). A run appends its start and its end
// to `log` and writes its process id to `pidFile`, where they are not null.
import { appendFileSync, readFileSync, writeFileSync } from "node:fs";

const [worldPath, ...args] = process.argv.slice(2);
const world = JSON.parse(readFileSync(worldPath, "utf8"));
// As the real program reads them: the command, then its operand where it takes one, then --json.
const [command, operand] = args;
const log = (event) => { if (world.log !== null) appendFileSync(world.log, `${event} ${command}\n`); };
const print = (value) => { process.stdout.write(`${JSON.stringify(value)}\n`); };
const fail = (code) => { process.stderr.write(`${JSON.stringify({ code })}\n`); process.exit(1); };
const usage = (message) => { process.stderr.write(`chronicle-collector: ${message}\nTry 'chronicle-collector --help'.\n`); process.exit(2); };
const covers = (directory, path) => path === directory || path.startsWith(`${directory}/`);

const needsPath = (name) => { if (operand === undefined || operand.startsWith("--")) usage(`${name} needs a path`); };

log("start");
if (world.pidFile !== null) writeFileSync(world.pidFile, String(process.pid));
if (world.delayMs > 0) await new Promise((resolve) => { setTimeout(resolve, world.delayMs); });
if (world.mode === "hang") await new Promise(() => { setInterval(() => {}, 1000); });
if (world.mode === "failed") fail(world.code);
if (world.mode === "unconfigured") {
  if (command !== "--summary") fail("config-read-failed");
  print({ configured: false });
  process.exit(0);
}
if (world.mode === "flood" || world.mode === "pour") {
  const lines = Array.from({ length: world.floodBytes / 64 }, (_, index) => `${String(index).padStart(8, "0")} ${"x".repeat(54)}\n`);
  await new Promise((resolve) => { process.stdout.write(lines.join(""), resolve); });
  if (world.mode === "pour") await new Promise(() => { setInterval(() => {}, 1000); });
  process.exit(0);
}
if (world.mode === "garbage") {
  process.stdout.write("Chronicle collector: at work\n");
  process.exit(0);
}

const change = (next) => {
  if (world.mode === "disabled") fail("collector-disabled");
  world.controls = next;
  writeFileSync(worldPath, JSON.stringify(world));
  print(world.controls);
};
const { paused, exclusions } = world.controls;

if (command === "--summary" && world.mode === "old") usage("unknown argument '--summary'");
else if (command === "--summary" && world.mode === "disabled") print({ enabled: false });
else if (command === "--summary" && world.mode === "uninitialized") print({ initialized: false });
else if (command === "--summary") {
  needsPath("--summary");
  const excludedBy = exclusions.find((exclusion) => covers(exclusion, operand));
  const summary = {
    ...world.state,
    controls: world.controls,
    path: { path: operand, excludedBy: excludedBy === undefined ? null : excludedBy, excludedByConfiguration: world.configured.some((directory) => covers(directory, operand)) },
  };
  if (world.mode === "partial") delete summary.queue;
  print(summary);
} else if (command === "--pause") change({ paused: true, exclusions });
else if (command === "--resume") change({ paused: false, exclusions });
else if (command === "--exclude" || command === "--unexclude") {
  needsPath(command);
  change({ paused, exclusions: command === "--exclude" ? (exclusions.includes(operand) ? exclusions : [...exclusions, operand]) : exclusions.filter((exclusion) => exclusion !== operand) });
} else if (command === "--status") {
  process.stdout.write(world.mode === "disabled" ? "Chronicle collector: disabled\n"
    : `Chronicle collector\nDaemon: ${world.state.daemon}\nQueue: ${world.state.queue.pending} pending\nExcluded: ${exclusions.length === 0 ? "nothing" : exclusions.join(", ")}\n`);
} else usage(`unknown argument '${command}'`);
log("end");
