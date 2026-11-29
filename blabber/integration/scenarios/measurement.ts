/**
 * Part C, the native password sign-in, a measurement (U19's table; design section 14, item 25, decision Q242): the time
 * of a password sign-in on the packaged executable as built (the packaging's default CPU target, `-march=x86-64-v3
 * -H:CPUFeatures=SHA`) and on a build for the oldest baseline (`-march=compatibility`, the target before Q242), both
 * reported; it passes when both are measured.
 *
 * The other build (`environment.nix`) is the packaged executable's native artifact built through the packaging's
 * cpuTarget parameter for the oldest baseline: the two derivations differ in that parameter only. The journal records
 * this machine's CPU model and each build's features (its baseline's, from the toolchain's `native-image -march=list`,
 * and the ones added to it), and the scenario fails unless this machine's CPU has each of them. Each build runs as the
 * rendered `…-blabber` unit (same configuration, database and port; for the other build only `serve`'s executable
 * differs), started with the units' commands. The builds alternate, two rounds each (packaged, other, packaged, other),
 * so that a drift of the machine's load falls on both; after each start one sign-in is not counted (the first after a
 * start), then `SIGN_INS` are timed.
 *
 * A sign-in is the account plane's `POST /api/account/v1/login` through the proxy with a declared account's password
 * (alice and bob alternately; their PBKDF2-SHA256 hashes have 600,000 rounds, `lib/environment.ts`), one at a time,
 * each from a loopback address of its own (the server's limit of ten sign-in attempts a minute per client is never
 * reached: each device is a client of its own, and an attempt that ends signed in does not count),
 * timed from the request's start to the answer's end on the driver; each session is signed out after it, untimed.
 * Reported: per build the median, the quartiles and the range of the counted sign-ins, their count, and the load at the
 * start and end of each round.
 */
import assert from "node:assert/strict";
import { readFileSync, realpathSync } from "node:fs";
import { words, type ServerUnit } from "../lib/environment.ts";
import type { Journal } from "../lib/journal.ts";
import type { NativeBuild, Scenario, World } from "../lib/world.ts";

/** Timed sign-ins per round. */
const SIGN_INS = 10;
const ROUNDS = 2;
const ACCOUNTS = ["alice", "bob"] as const;
const MS_PER_NS = 1e-6;

const loadAverage = (): string => readFileSync("/proc/loadavg", "utf8").split(" ")[0]!;

/** The CPU features of `baseline` in the output of `native-image -march=list`, its "all of 'other'" resolved. */
function featuresOf(list: string, baseline: string): string[] {
  const lines = list.split("\n");
  const at = lines.indexOf(`'${baseline}'`);
  const line = lines[at + 1]?.trim() ?? "";
  if (at < 0 || !line.startsWith("CPU features: ")) throw new Error(`native-image -march=list names no baseline ${baseline}`);
  return line.slice("CPU features: ".length).split(" + ").flatMap((term) => {
    const inherited = /^all of '(.+)'$/.exec(term);
    return inherited === null ? [term] : featuresOf(list, inherited[1]!);
  });
}

/** The name of a feature of GraalVM's list among the flags of `/proc/cpuinfo` (where the two differ). */
const CPUINFO_FLAG: Readonly<Record<string, string>> = { SSE3: "pni", LZCNT: "abm", CLMUL: "pclmulqdq", SHA: "sha_ni" };

/** A build's features: its baseline's and the ones added to it. */
function featuresOfBuild(list: string, build: NativeBuild): string[] {
  return [...new Set([...featuresOf(list, build.march), ...build.features])];
}

/** A build's CPU target as the toolchain's flags. */
const flagsOf = (build: NativeBuild): string =>
  `-march=${build.march}${build.features.length === 0 ? "" : ` -H:CPUFeatures=${build.features.join(",")}`}`;

/** The `q`-quantile of sorted values (linear between neighbours). */
function quantile(sorted: number[], q: number): number {
  const position = (sorted.length - 1) * q;
  const below = Math.floor(position), above = Math.ceil(position);
  return sorted[below]! + (sorted[above]! - sorted[below]!) * (position - below);
}

const seconds = (ms: number): string => (ms / 1000).toFixed(3);

function summary(times: number[]): string {
  const sorted = [...times].sort((a, b) => a - b);
  return `median ${seconds(quantile(sorted, 0.5))} s, quartiles ${seconds(quantile(sorted, 0.25))}–${seconds(quantile(sorted, 0.75))} s, range ${seconds(sorted[0]!)}–${seconds(sorted[sorted.length - 1]!)} s, n=${sorted.length}`;
}

/** One sign-in of `account` from a new address, timed; then its session is signed out (untimed). */
async function signIn(world: World, account: (typeof ACCOUNTS)[number]): Promise<number> {
  const device = world.device();
  const begun = process.hrtime.bigint();
  await device.signIn(account, world.password(account));
  const took = Number(process.hrtime.bigint() - begun) * MS_PER_NS;
  await device.signOut();
  return took;
}

async function run(world: World, journal: Journal): Promise<void> {
  const env = world.env;
  const packagedExecutable = `${world.baselines.packaged.artifact}/libexec/blabber-server`;
  assert.equal(realpathSync(words(env.rendering.units.blabber.start)[0]!), packagedExecutable, "the rendered unit runs the packaged artifact this measurement names");
  const cpuinfo = readFileSync("/proc/cpuinfo", "utf8");
  const model = /^model name\s*:\s*(.+)$/m.exec(cpuinfo)?.[1] ?? "(no model name)";
  const flags = new Set((/^flags\s*:\s*(.+)$/m.exec(cpuinfo)?.[1] ?? "").split(/\s+/));
  const list = readFileSync(world.baselines.marchList, "utf8");
  world.report(`CPU ${model}`);
  for (const build of [world.baselines.packaged, world.baselines.measured]) {
    const features = featuresOfBuild(list, build);
    journal.observation(`this machine's CPU: ${model}; ${flagsOf(build)}: ${features.join(" + ")}`);
    const missing = features.filter((feature) => !flags.has(CPUINFO_FLAG[feature] ?? feature.toLowerCase()));
    assert.deepEqual(missing, [], `this machine's CPU has every feature of ${flagsOf(build)}`);
    world.report(`${flagsOf(build)}: ${features.length} features, each among this CPU's flags: ${features.join(" + ")}`);
  }
  const builds: Array<{ label: string; unit: ServerUnit; times: number[]; rounds: string[] }> = [
    { label: `packaged (${flagsOf(world.baselines.packaged)})`, unit: env.rendered, times: [], rounds: [] },
    { label: `oldest baseline (${flagsOf(world.baselines.measured)})`, unit: env.withExecutable(`the rendered unit with the ${flagsOf(world.baselines.measured)} executable`, `${world.baselines.measured.artifact}/libexec/blabber-server`), times: [], rounds: [] },
  ];
  for (let round = 1; round <= ROUNDS; round += 1) {
    for (const build of builds) {
      journal.step(`round ${round}: serve as ${build.unit.label}`);
      await env.switchServer(build.unit);
      await signIn(world, ACCOUNTS[0]);
      const loadBefore = loadAverage();
      const times: number[] = [];
      for (let index = 0; index < SIGN_INS; index += 1) times.push(await signIn(world, ACCOUNTS[index % ACCOUNTS.length]!));
      const loadAfter = loadAverage();
      build.times.push(...times);
      build.rounds.push(`round ${round}: ${summary(times)}, load ${loadBefore}→${loadAfter}`);
      journal.observation(`${build.label}, round ${round}: ${times.map((time) => seconds(time)).join(" ")} s; load ${loadBefore}→${loadAfter}`);
    }
  }
  for (const build of builds) {
    assert.equal(build.times.length, ROUNDS * SIGN_INS, `every sign-in of ${build.label} was measured`);
    world.report(`${build.label}: ${summary(build.times)}`);
    for (const line of build.rounds) world.report(`  ${line}`);
  }
  journal.step("serve switched back to the rendered unit");
  await env.switchServer(env.rendered);
}

export const measurementScenario: Scenario = {
  name: "password-sign-in-measurement", part: "C", run,
  criterion: "The native password sign-in (section 14, item 25, decision Q242): the time of a password sign-in is measured on the packaged executable as built (the packaging's default CPU target, -march=x86-64-v3 -H:CPUFeatures=SHA) and on a build for the oldest baseline (-march=compatibility), and both numbers are reported; it passes when both are measured.",
};
