/**
 * The integration driver (README). Runs inside the run's namespaces under the owned PostgreSQL fixture
 * (`namespace.sh`): renders the module, starts the stack, runs the named scenarios one after another, each within its
 * stated limit, restores the environment after each, prints one line per scenario (`passed`/`failed`, and for a
 * failure a short reason without secrets; `not run` with its reason for the conditional scenario and for those after an
 * environment that could not be restored), ends what it started, and exits 1 when a scenario failed, could not run or
 * none ran (2 for a usage error).
 */
import { appendFileSync, mkdirSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { join } from "node:path";
import { Browsers } from "./lib/browser.ts";
import { Capture } from "./lib/capture.ts";
import { within } from "./lib/deadline.ts";
import { RecordedEmbedding } from "./lib/embedding.ts";
import { Sql } from "./lib/database.ts";
import { Environment, requireNotPilotPort, requirePilotPortReserved } from "./lib/environment.ts";
import { Journal } from "./lib/journal.ts";
import { Sessions, type ClientSlot } from "./lib/pi.ts";
import { ScriptedProvider } from "./lib/provider.ts";
import { Secrets } from "./lib/secrets.ts";
import { World, type Baselines, type Listed } from "./lib/world.ts";
import { SCENARIOS } from "./scenarios/index.ts";

const REASON_CHARS = 240;
/** The driver's exit status after INT or TERM (128 + the signal's number, as a shell reports it). */
const EXIT_INTERRUPTED = 130;
const EXIT_TERMINATED = 143;
/** How long the work of a scenario that passed its limit has to settle once it is abandoned (its sessions and profiles
 * ended, every new device, profile, command and start refused): above the longest single request of a device (60 s)
 * and a stop's 15 s, not a start's 120 s. Work that does not settle in it leaves the environment unpromised: the rest is
 * not run (README "Between scenarios"). */
const ABANDON_BOUND_MS = 80_000;
const NOT_RESTORED = "the environment could not be restored";

function loadAverage(): string { return readFileSync("/proc/loadavg", "utf8").split(" ")[0]!; }

function required(name: string): string {
  const value = process.env[name];
  if (value === undefined || value === "") throw new Error(`${name} is not set: start the driver with run.sh`);
  return value;
}

function selected(args: string[]): Listed[] | string {
  const out: Listed[] = [];
  for (const arg of args) {
    const chosen = arg === "full" ? SCENARIOS : arg === "browser" ? SCENARIOS.filter((entry) => entry.scenario.part === "A")
      : arg === "sessions" ? SCENARIOS.filter((entry) => entry.scenario.part === "B")
      : arg === "part-c" ? SCENARIOS.filter((entry) => entry.scenario.part === "C")
      : SCENARIOS.filter((entry) => entry.scenario.name === arg);
    if (chosen.length === 0) return `unknown scenario ${arg}; known: browser, sessions, part-c, full, ${SCENARIOS.map((entry) => entry.scenario.name).join(", ")}`;
    for (const scenario of chosen) if (!out.includes(scenario)) out.push(scenario);
  }
  return out;
}

async function main(): Promise<number> {
  const chosen = selected(process.argv.slice(2));
  if (typeof chosen === "string") { console.error(`driver: ${chosen}`); return 2; }
  const runDir = required("BLABBER_INTEGRATION_RUN");
  const descriptor = JSON.parse(required("PONYGIRLS_TEST_DATABASE_BLABBER")) as { jdbcUrl: string; user: string; passwordFile: string };
  const database = { ...descriptor, port: Number(new URL(descriptor.jdbcUrl.replace(/^jdbc:/, "")).port) };
  const secrets = new Secrets();
  const results = join(runDir, "results.txt");
  const say = (line: string) => { const clean = secrets.redact(line); console.log(clean); appendFileSync(results, clean + "\n"); };

  let failed = 0, ran = 0, unrestored = 0, abandonedUnsettled = false;
  /** What an abandoned scenario left once its work settled and was ended once more (none expected). */
  let abandonedLeftovers: string[] = [];
  const notRun: string[] = [];
  const conditional = (entry: Listed & { kind: "conditional" }) => {
    say(`not run  ${entry.scenario.name}  ${entry.scenario.notRun}`);
    notRun.push(`${entry.scenario.name} (conditional: ${entry.scenario.notRun})`);
  };
  if (!chosen.some((entry) => entry.kind === "scenario")) { for (const entry of chosen) if (entry.kind === "conditional") conditional(entry); say("no scenario ran"); return 1; }

  const started = Date.now();
  // Each resource is held from the moment its acquisition begins (as the promise of it), so that the teardown ends what
  // was acquired, also what is still being acquired: it awaits the acquisition and then ends it.
  let capture: Promise<Capture> | null = null;
  let environment: Environment | null = null;
  let browsers: Promise<Browsers> | null = null;
  let provider: Promise<ScriptedProvider> | null = null;
  let embedding: Promise<RecordedEmbedding> | null = null;
  let sessions: Sessions | null = null;
  const release = async <T>(acquired: Promise<T> | null, end: (resource: T) => Promise<void> | void): Promise<void> => {
    if (acquired === null) return;
    const resource = await acquired.then((value) => value, () => null);
    if (resource !== null) await end(resource);
  };
  // The environment ends in its order, once, whether the scenarios ran out or a signal arrived: the browsers, the Pi
  // sessions, the scripted provider, the proxy and the server, the embedding endpoint, the capture. Nothing is started
  // after it began.
  let teardown: Promise<void> | null = null;
  let current: string | null = null;
  let ending: string | null = null;
  const tearDown = (): Promise<void> => teardown ??= (async () => {
    await release(browsers, (resource) => resource.close().catch(() => undefined));
    if (sessions !== null) await sessions.close();
    await release(provider, (resource) => resource.close());
    if (environment !== null) await environment.stop();
    await release(embedding, (resource) => resource.close());
    await release(capture, (resource) => resource.close());
  })();
  // TERM or INT (namespace.sh passes either on as TERM, README "Isolation"), whenever it arrives, also during the normal
  // teardown: recorded, the scenario in progress is abandoned, the environment is ended in order (the teardown in
  // progress is awaited, not repeated), and the driver exits non-zero.
  let interrupted: NodeJS.Signals | null = null;
  const signalled = (signal: NodeJS.Signals) => {
    if (interrupted !== null) return;
    interrupted = signal;
    const during = teardown !== null ? "during the teardown" : current !== null ? `during ${current}` : ending !== null ? `while ${ending} ended` : "outside a scenario";
    say(`terminated by ${signal} ${during}: ending the environment`);
    const begun = Date.now();
    const abandoned = current;
    const finished = ran - (abandoned === null ? 0 : 1);
    void tearDown().finally(() => {
      say(`environment ended ${((Date.now() - begun) / 1000).toFixed(1)} s after ${signal}; ${abandoned === null ? "no scenario was running" : `${abandoned} abandoned`}; ${finished} ran to their end before it`);
      process.exit(signal === "SIGINT" ? EXIT_INTERRUPTED : EXIT_TERMINATED);
    });
  };
  process.on("SIGTERM", signalled);
  process.on("SIGINT", signalled);
  // namespace.sh passes a signal on to this recorded id (README "Isolation").
  mkdirSync(join(runDir, "pids"), { recursive: true, mode: 0o700 });
  writeFileSync(join(runDir, "pids", "driver"), `${process.pid}\n`);
  process.once("exit", () => rmSync(join(runDir, "pids", "driver"), { force: true }));
  /** Throws once a signal arrived: nothing new is acquired or started after it. */
  const proceed = <T>(work: () => T): T => {
    if (interrupted !== null) throw new Error(`interrupted by ${interrupted}`);
    return work();
  };
  try {
    const opened = capture = proceed(() => Capture.open(required("BLABBER_INTEGRATION_CAPTURE"), join(runDir, "logs", "tcpdump.log"), join(runDir, "logs", "frames.log")));
    await opened;
    // No port of the run is the pilot's: the namespace reserves it before anything allocates one.
    proceed(() => requirePilotPortReserved());
    // The scripted embedding endpoint first: the second rendering names its port (part C, search by meaning).
    const recorded = embedding = proceed(() => RecordedEmbedding.start());
    const endpoint = await recorded;
    const stack = environment = await proceed(() => Environment.create(runDir, database, secrets, required("BLABBER_INTEGRATION_ROOT"), required("BLABBER_INTEGRATION_NIX"), endpoint.port));
    await proceed(() => stack.start());
    say(`environment ready in ${((Date.now() - started) / 1000).toFixed(1)} s: proxy ${stack.origin}, backend 127.0.0.1:${stack.ports.backend}, database port ${database.port}`);
    const launched = browsers = proceed(() => Browsers.launch(stack.origin));
    const chromium = await launched;
    const starting = provider = proceed(() => ScriptedProvider.start());
    const model = await starting;
    requireNotPilotPort(model.port, "the scripted provider");
    const tools = JSON.parse(readFileSync(required("BLABBER_INTEGRATION_TOOLS"), "utf8")) as { pi: string; piExtensions: string; tmux: string; baseline: Baselines };
    const slots: ClientSlot[] = stack.rendering.clients.map((client) => {
      const home = join(client.agentDir, "..", "..");
      return { ...client, home, work: join(home, "..", "work") };
    });
    const agents = sessions = proceed(() => new Sessions(runDir, { pi: tools.pi, extension: join(tools.piExtensions, "ponygirls-blabber"), tmux: tools.tmux }, slots, model, secrets));
    const world = new World(stack, chromium, secrets, new Sql(database, join(required("PG_BIN"), "psql")), await opened, String(process.pid), model, agents,
      endpoint, tools.baseline);
    for (const [position, entry] of chosen.entries()) {
      if (interrupted !== null) break;
      if (entry.kind === "conditional") { conditional(entry); continue; }
      const { scenario, limitMs } = entry;
      const journal = new Journal(join(runDir, "journals", `${scenario.name}.log`), secrets);
      journal.step(`criterion: ${scenario.criterion}`);
      const load = loadAverage();
      journal.step(`limit: ${limitMs / 1000} s; load at its start: ${load}`);
      const begun = Date.now();
      ran += 1;
      current = scenario.name;
      // The scenario's own work, abandoned (not awaited further) when its limit passes first: at once, before its
      // diagnostics, so that from then on it acquires and starts nothing.
      const work = scenario.run(world, journal);
      let overran = false;
      try {
        await within(work, limitMs, `the scenario passed its limit of ${limitMs / 1000} s`).catch((error: unknown) => {
          overran = error instanceof Error && error.message.startsWith("the scenario passed its limit");
          if (overran) world.abandon(scenario.name);
          throw error;
        });
        const errors = world.errors();
        if (errors.length > 0) { for (const error of errors) journal.failure(error); throw new Error(`${errors.length} page errors or provider failures (journal): ${errors[0]!.startsWith("the scripted provider") ? errors[0] : "a page error"}`); }
        journal.step("passed");
        say(`passed  ${scenario.name}  (${((Date.now() - begun) / 1000).toFixed(1)} s, load ${load} at its start)`);
        for (const line of world.takeReports()) say(`        ${scenario.name}: ${line}`);
      } catch (error) {
        failed += 1;
        const text = error instanceof Error ? (error.stack ?? error.message) : String(error);
        journal.failure(text);
        // A failure of the scripted provider is the scenario's reason, whatever the scenario's own wait reported.
        const provided = world.provider.takeFailures();
        for (const failure of provided) journal.failure(failure);
        await world.describe(journal);
        const reason = provided[0] ?? secrets.redact((error instanceof Error ? error.message : String(error)).split("\n")[0]!).slice(0, REASON_CHARS);
        say(`failed  ${scenario.name}  ${reason}  (${((Date.now() - begun) / 1000).toFixed(1)} s, load ${load} at its start)`);
        for (const line of world.takeReports()) say(`        ${scenario.name}: ${line}`);
      } finally {
        current = null;
        ending = scenario.name;
        await world.endScenario(journal);
        if (overran) {
          // Abandoned: its sessions and profiles ended and nothing new of it is admitted; it gets a bounded time to settle.
          // Then what it acquired meanwhile is ended too, and what is left is counted: the next scenario runs only when
          // the work settled and nothing is left.
          abandonedUnsettled = !await within(work.then(() => true, () => true), ABANDON_BOUND_MS, "unsettled").catch(() => false);
          if (!abandonedUnsettled) {
            await world.endScenario(journal);
            abandonedLeftovers = world.leftovers();
          }
          journal.failure(abandonedUnsettled ? `after its limit, the scenario's work did not settle within ${ABANDON_BOUND_MS / 1000} s of its abandonment`
            : abandonedLeftovers.length > 0 ? `after its limit, the scenario's work settled, but its cleanup left ${abandonedLeftovers.join(", ")}`
            : "after its limit, the scenario's work settled once it was abandoned; its cleanup left nothing");
          if (!abandonedUnsettled && abandonedLeftovers.length === 0) world.resume();
        }
        ending = null;
      }
      // The environment the next scenario is promised: restored, or the rest is not run.
      if (interrupted !== null || !chosen.slice(position + 1).some((next) => next.kind === "scenario")) continue;
      try {
        if (abandonedUnsettled) throw new Error(`the work of ${scenario.name} did not settle after its limit`);
        if (abandonedLeftovers.length > 0) throw new Error(`the cleanup after ${scenario.name}'s limit could not be verified: ${abandonedLeftovers.join(", ")} left`);
        const done = await stack.restore();
        if (done.length > 0) journal.step(`environment restored after the scenario: ${done.join("; ")}`);
      } catch (error) {
        journal.failure(`the environment could not be restored: ${error instanceof Error ? (error.stack ?? error.message) : String(error)}`);
        say(`failed  environment  ${NOT_RESTORED} after ${scenario.name}: ${secrets.redact((error instanceof Error ? error.message : String(error)).split("\n")[0]!).slice(0, REASON_CHARS)}`);
        failed += 1;
        for (const rest of chosen.slice(position + 1)) {
          if (rest.kind === "conditional") { conditional(rest); continue; }
          say(`not run  ${rest.scenario.name}  ${NOT_RESTORED}`);
          notRun.push(`${rest.scenario.name} (${NOT_RESTORED})`);
          unrestored += 1;
        }
        break;
      }
    }
  } catch (error) {
    failed += 1;
    const text = error instanceof Error ? (error.stack ?? error.message) : String(error);
    writeFileSync(join(runDir, "logs", "driver-failure.log"), secrets.redact(text) + "\n");
    say(`failed  environment  ${secrets.redact((error instanceof Error ? error.message : String(error)).split("\n")[0]!).slice(0, REASON_CHARS)}`);
  } finally {
    if (interrupted === null) say("ending the environment");
    await tearDown();
  }
  say(`${ran} ran, ${failed} failed, ${notRun.length} not run, ${((Date.now() - started) / 1000).toFixed(1)} s`);
  for (const entry of notRun) say(`not run: ${entry}`);
  // The process exits when nothing it started is left (no process, socket or timer): how long after the teardown.
  const tornDown = Date.now();
  process.once("exit", () => say(`driver exited ${Date.now() - tornDown} ms after its teardown`));
  if (interrupted !== null) return interrupted === "SIGINT" ? EXIT_INTERRUPTED : EXIT_TERMINATED;
  return failed > 0 || unrestored > 0 || ran === 0 ? 1 : 0;
}

process.exitCode = await main();

