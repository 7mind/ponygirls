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
  let environment: Environment | null = null;
  let browsers: Browsers | null = null;
  let capture: Capture | null = null;
  let provider: ScriptedProvider | null = null;
  let sessions: Sessions | null = null;
  // The environment ends in its order, once, whether the scenarios ran out or a signal arrived: the browsers, the Pi
  // sessions, the scripted provider, the proxy and the server, the capture.
  let teardown: Promise<void> | null = null;
  let current: string | null = null;
  const tearDown = (): Promise<void> => teardown ??= (async () => {
    if (browsers !== null) await browsers.close().catch(() => undefined);
    if (sessions !== null) await sessions.close();
    if (provider !== null) await provider.close();
    if (environment !== null) await environment.stop();
    capture?.close();
  })();
  // TERM or INT (namespace.sh passes either on as TERM, README "Isolation"): the scenario in progress is abandoned, the
  // environment is ended in order, and the driver exits non-zero.
  const signalled = (signal: NodeJS.Signals) => {
    if (teardown !== null) return;
    say(`terminated by ${signal}: ending the environment`);
    const begun = Date.now();
    void tearDown().finally(() => {
      say(`environment ended ${((Date.now() - begun) / 1000).toFixed(1)} s after ${signal}; ${current === null ? "no scenario was running" : `${current} abandoned`}; ${ran - (current === null ? 0 : 1)} ran to their end, ${failed} failed`);
      process.exit(signal === "SIGINT" ? EXIT_INTERRUPTED : EXIT_TERMINATED);
    });
  };
  process.on("SIGTERM", signalled);
  process.on("SIGINT", signalled);
  // namespace.sh passes a signal on to this recorded id (README "Isolation").
  mkdirSync(join(runDir, "pids"), { recursive: true, mode: 0o700 });
  writeFileSync(join(runDir, "pids", "driver"), `${process.pid}\n`);
  process.once("exit", () => rmSync(join(runDir, "pids", "driver"), { force: true }));
  try {
    capture = await Capture.open(required("BLABBER_INTEGRATION_CAPTURE"), join(runDir, "logs", "tcpdump.log"), join(runDir, "logs", "frames.log"));
    environment = await Environment.start(runDir, database, secrets, required("BLABBER_INTEGRATION_ROOT"), required("BLABBER_INTEGRATION_NIX"));
    say(`environment ready in ${((Date.now() - started) / 1000).toFixed(1)} s: proxy ${environment.origin}, backend 127.0.0.1:${environment.ports.backend}, database port ${database.port}`);
    browsers = await Browsers.launch(environment.origin);
    provider = await ScriptedProvider.start();
    const tools = JSON.parse(readFileSync(required("BLABBER_INTEGRATION_TOOLS"), "utf8")) as { pi: string; piExtensions: string; tmux: string };
    const slots: ClientSlot[] = environment.rendering.clients.map((client) => {
      const home = join(client.agentDir, "..", "..");
      return { ...client, home, work: join(home, "..", "work") };
    });
    sessions = new Sessions(runDir, { pi: tools.pi, extension: join(tools.piExtensions, "ponygirls-blabber"), tmux: tools.tmux }, slots, provider, secrets);
    const world = new World(environment, browsers, secrets, new Sql(database, join(required("PG_BIN"), "psql")), capture, String(process.pid), provider, sessions);
    for (const scenario of toRun) {
      const journal = new Journal(join(runDir, "journals", `${scenario.name}.log`), secrets);
      journal.step(`criterion: ${scenario.criterion}`);
      const begun = Date.now();
      ran += 1;
      current = scenario.name;
      try {
        await scenario.run!(world, journal);
        const errors = world.errors();
        if (errors.length > 0) { for (const error of errors) journal.failure(error); throw new Error(`${errors.length} page errors (journal)`); }
        journal.step("passed");
        say(`passed  ${scenario.name}  (${((Date.now() - begun) / 1000).toFixed(1)} s)`);
      } catch (error) {
        failed += 1;
        const text = error instanceof Error ? (error.stack ?? error.message) : String(error);
        journal.failure(text);
        await world.describe(journal);
        const reason = secrets.redact((error instanceof Error ? error.message : String(error)).split("\n")[0]!).slice(0, REASON_CHARS);
        say(`failed  ${scenario.name}  ${reason}  (${((Date.now() - begun) / 1000).toFixed(1)} s)`);
      } finally {
        current = null;
        await world.endScenario();
      }
    }
  } catch (error) {
    failed += 1;
    const text = error instanceof Error ? (error.stack ?? error.message) : String(error);
    writeFileSync(join(runDir, "logs", "driver-failure.log"), secrets.redact(text) + "\n");
    say(`failed  environment  ${secrets.redact((error instanceof Error ? error.message : String(error)).split("\n")[0]!).slice(0, REASON_CHARS)}`);
  } finally {
    await tearDown();
  }
  say(`${ran} ran, ${failed} failed, ${((Date.now() - started) / 1000).toFixed(1)} s`);
  // The process exits when nothing it started is left (no process, socket or timer): how long after the teardown.
  const tornDown = Date.now();
  process.once("exit", () => say(`driver exited ${Date.now() - tornDown} ms after its teardown`));
  return failed > 0 || ran === 0 ? 1 : 0;
}

process.exitCode = await main();

