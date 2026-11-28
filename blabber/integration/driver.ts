/**
 * The integration driver (README). Runs inside the run's namespaces under the owned PostgreSQL fixture
 * (`namespace.sh`): renders the module, starts the stack, runs the named scenarios one after another, prints one line
 * per scenario (`passed`/`failed`, and for a failure a short reason without secrets), ends what it started, and exits 1
 * when a scenario failed or none ran (2 for a usage error).
 */
import { appendFileSync, mkdirSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { join } from "node:path";
import { Browsers } from "./lib/browser.ts";
import { Capture } from "./lib/capture.ts";
import { Sql } from "./lib/database.ts";
import { Environment } from "./lib/environment.ts";
import { Journal } from "./lib/journal.ts";
import { Sessions, type ClientSlot } from "./lib/pi.ts";
import { ScriptedProvider } from "./lib/provider.ts";
import { Secrets } from "./lib/secrets.ts";
import { World, type Scenario } from "./lib/world.ts";
import { SCENARIOS } from "./scenarios/index.ts";

const REASON_CHARS = 240;
/** The driver's exit status after INT or TERM (128 + the signal's number, as a shell reports it). */
const EXIT_INTERRUPTED = 130;
const EXIT_TERMINATED = 143;

function required(name: string): string {
  const value = process.env[name];
  if (value === undefined || value === "") throw new Error(`${name} is not set: start the driver with run.sh`);
  return value;
}

function selected(args: string[]): Scenario[] | string {
  const out: Scenario[] = [];
  for (const arg of args) {
    const chosen = arg === "full" ? SCENARIOS : arg === "browser" ? SCENARIOS.filter((scenario) => scenario.part === "A")
      : arg === "sessions" ? SCENARIOS.filter((scenario) => scenario.part === "B")
      : SCENARIOS.filter((scenario) => scenario.name === arg);
    if (chosen.length === 0) return `unknown scenario ${arg}; known: browser, sessions, full, ${SCENARIOS.map((scenario) => scenario.name).join(", ")}`;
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

  const toRun = chosen.filter((scenario) => scenario.run !== undefined);
  let failed = 0, ran = 0;
  for (const scenario of chosen) if (scenario.run === undefined) {
    say(`failed  ${scenario.name}  not built yet (part ${scenario.part})`);
    failed += 1;
  }
  if (toRun.length === 0) { say("no scenario ran"); return 1; }

  const started = Date.now();
  // Each resource is held from the moment its acquisition begins (as the promise of it), so that the teardown ends what
  // was acquired, also what is still being acquired: it awaits the acquisition and then ends it.
  let capture: Promise<Capture> | null = null;
  let environment: Environment | null = null;
  let browsers: Promise<Browsers> | null = null;
  let provider: Promise<ScriptedProvider> | null = null;
  let sessions: Sessions | null = null;
  const release = async <T>(acquired: Promise<T> | null, end: (resource: T) => Promise<void> | void): Promise<void> => {
    if (acquired === null) return;
    const resource = await acquired.then((value) => value, () => null);
    if (resource !== null) await end(resource);
  };
  // The environment ends in its order, once, whether the scenarios ran out or a signal arrived: the browsers, the Pi
  // sessions, the scripted provider, the proxy and the server, the capture. Nothing is started after it began.
  let teardown: Promise<void> | null = null;
  let current: string | null = null;
  let ending: string | null = null;
  const tearDown = (): Promise<void> => teardown ??= (async () => {
    await release(browsers, (resource) => resource.close().catch(() => undefined));
    if (sessions !== null) await sessions.close();
    await release(provider, (resource) => resource.close());
    if (environment !== null) await environment.stop();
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
    const stack = environment = await proceed(() => Environment.create(runDir, database, secrets, required("BLABBER_INTEGRATION_ROOT"), required("BLABBER_INTEGRATION_NIX")));
    await proceed(() => stack.start());
    say(`environment ready in ${((Date.now() - started) / 1000).toFixed(1)} s: proxy ${stack.origin}, backend 127.0.0.1:${stack.ports.backend}, database port ${database.port}`);
    const launched = browsers = proceed(() => Browsers.launch(stack.origin));
    const chromium = await launched;
    const starting = provider = proceed(() => ScriptedProvider.start());
    const model = await starting;
    const tools = JSON.parse(readFileSync(required("BLABBER_INTEGRATION_TOOLS"), "utf8")) as { pi: string; piExtensions: string; tmux: string };
    const slots: ClientSlot[] = stack.rendering.clients.map((client) => {
      const home = join(client.agentDir, "..", "..");
      return { ...client, home, work: join(home, "..", "work") };
    });
    const agents = sessions = proceed(() => new Sessions(runDir, { pi: tools.pi, extension: join(tools.piExtensions, "ponygirls-blabber"), tmux: tools.tmux }, slots, model, secrets));
    const world = new World(stack, chromium, secrets, new Sql(database, join(required("PG_BIN"), "psql")), await opened, String(process.pid), model, agents);
    for (const scenario of toRun) {
      if (interrupted !== null) break;
      const journal = new Journal(join(runDir, "journals", `${scenario.name}.log`), secrets);
      journal.step(`criterion: ${scenario.criterion}`);
      const begun = Date.now();
      ran += 1;
      current = scenario.name;
      try {
        await scenario.run!(world, journal);
        const errors = world.errors();
        if (errors.length > 0) { for (const error of errors) journal.failure(error); throw new Error(`${errors.length} page errors or provider failures (journal): ${errors[0]!.startsWith("the scripted provider") ? errors[0] : "a page error"}`); }
        journal.step("passed");
        say(`passed  ${scenario.name}  (${((Date.now() - begun) / 1000).toFixed(1)} s)`);
      } catch (error) {
        failed += 1;
        const text = error instanceof Error ? (error.stack ?? error.message) : String(error);
        journal.failure(text);
        // A failure of the scripted provider is the scenario's reason, whatever the scenario's own wait reported.
        const provided = world.provider.takeFailures();
        for (const failure of provided) journal.failure(failure);
        await world.describe(journal);
        const reason = provided[0] ?? secrets.redact((error instanceof Error ? error.message : String(error)).split("\n")[0]!).slice(0, REASON_CHARS);
        say(`failed  ${scenario.name}  ${reason}  (${((Date.now() - begun) / 1000).toFixed(1)} s)`);
      } finally {
        current = null;
        ending = scenario.name;
        await world.endScenario(journal);
        ending = null;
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
  say(`${ran} ran, ${failed} failed, ${((Date.now() - started) / 1000).toFixed(1)} s`);
  // The process exits when nothing it started is left (no process, socket or timer): how long after the teardown.
  const tornDown = Date.now();
  process.once("exit", () => say(`driver exited ${Date.now() - tornDown} ms after its teardown`));
  if (interrupted !== null) return interrupted === "SIGINT" ? EXIT_INTERRUPTED : EXIT_TERMINATED;
  return failed > 0 || ran === 0 ? 1 : 0;
}

process.exitCode = await main();

