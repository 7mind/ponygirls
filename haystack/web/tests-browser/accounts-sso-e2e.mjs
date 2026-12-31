// Provider sign-in end to end (shared/account-web/tests/e2e/sso-flow.mjs) against the real Haystack server selected by
// HAYSTACK_SERVER_COMMAND, an owned PostgreSQL database and the built web/dist: accounts enabled, a configured admin
// and a second configured user, and `auth.accounts.sso` naming the flow's own issuer, which runs on another site
// (`localhost`). The flow has the server stopped and started again on the same database, with identities assigned to
// the configured users, and reads the account events that the server wrote to its output.
// Runs alone after `npm run build`: node --import ../scripts/register-generated.mjs tests-browser/accounts-sso-e2e.mjs
// ACCOUNT_E2E_EVIDENCE_DIR=/absolute/dir saves the screenshots of each step there.
import os from "node:os";
import path from "node:path";
import { mkdtemp, readFile, writeFile, rm } from "node:fs/promises";
import { randomBytes } from "node:crypto";
import { fileURLToPath } from "node:url";
import { chromium } from "playwright-core";
import { prerequisites } from "./prerequisites.mjs";
import { writePasswordHash } from "./credentials.mjs";
import { ownedDatabase, configFor, atomicConfig, startServer, stopServer, freePort } from "./native.mjs";
import { startFlowIssuer, runSignInFlow } from "../../../shared/account-web/tests/e2e/sso-flow.mjs";

const ADMIN = "operator";
const COLLEAGUE = "keeper";
const ACCOUNT_KEY_BYTES = 32;
const here = path.dirname(fileURLToPath(import.meta.url));
await prerequisites("main");

let database; let dir; let backend; let issuer;
const cleanup = async () => {
  await stopServer(backend);
  if (issuer) await issuer.stop();
  if (database) await database.close();
  if (dir) await rm(dir, { recursive: true, force: true });
};
process.once("SIGTERM", () => { void cleanup().finally(() => process.exit(143)); });
try {
  dir = await mkdtemp(path.join(os.tmpdir(), "haystack-accounts-sso-"));
  database = await ownedDatabase({ connectionString: process.env.HAYSTACK_TEST_PG, dir });
  const password = randomBytes(24).toString("base64url");
  await writePasswordHash(path.join(dir, "admin.password"), password);
  // An identity is assigned only to a configured user that has a password; nobody signs in with this one.
  await writePasswordHash(path.join(dir, "colleague.password"), randomBytes(24).toString("base64url"));
  await writeFile(path.join(dir, "accounts.key"), randomBytes(ACCOUNT_KEY_BYTES).toString("base64url"), { mode: 0o600 });
  const port = await freePort();
  const base = `http://127.0.0.1:${port}`;
  const flow = await startFlowIssuer({ directory: dir, serviceOrigin: base });
  issuer = flow.issuer;
  const users = [
    { id: ADMIN, type: "human", displayName: "Operator", enabled: true, login: ADMIN, passwordHashFile: path.join(dir, "admin.password"), tokens: [], admin: true },
    { id: COLLEAGUE, type: "human", displayName: "Keeper", enabled: true, login: COLLEAGUE, passwordHashFile: path.join(dir, "colleague.password"), tokens: [] },
  ];
  const configFile = path.join(dir, "config.json");
  const serverLog = path.join(dir, "server.log");
  // Starts the server on the run's database. `assigned`: [{ login, identity }], each identity an element of
  // `identities` of the configured user with that login.
  const start = async (assigned) => {
    const auth = {
      activityProjectId: "agent-activity",
      users: users.map((user) => ({ ...user, identities: assigned.filter((entry) => entry.login === user.login).map((entry) => entry.identity) })),
      accounts: { enabled: true, keyFile: path.join(dir, "accounts.key"), signup: { enabled: false }, enrollment: { enabled: false }, issuer: "Haystack (127.0.0.1)", sso: flow.block },
      cookieSecure: true, allowedHosts: ["127.0.0.1"], allowedOrigins: [base], insecureHttpOrigins: [base], rateLimit: { windowMs: 60000, max: 600 },
    };
    await atomicConfig(configFile, await configFor({ database: database.runtime, port, webRoot: path.resolve(here, "../dist"), auth }));
    backend = await startServer(configFile, port, serverLog);
  };
  await start([]);
  const evidence = process.env.ACCOUNT_E2E_EVIDENCE_DIR ?? null;
  const result = await runSignInFlow({
    baseUrl: base, issuer, admin: { login: ADMIN, password }, colleague: { login: COLLEAGUE },
    server: {
      // A running Haystack reloads `auth` from its file (authReloadMs), and the flow asks for what a start does: the
      // assignments reach the file only once the server that ran without them has stopped.
      restart: async (assigned) => { await stopServer(backend); await start(assigned); },
      // Haystack writes an account event as one JSON object of the event's fields on a line of its output, among the
      // lines of its requests, which are objects without `event`.
      events: async () => (await readFile(serverLog, "utf8")).split("\n").slice(0, -1).filter((line) => line.startsWith("{"))
        .map((line) => JSON.parse(line)).filter((entry) => typeof entry.event === "string"),
    },
    browserType: chromium, launchOptions: { executablePath: process.env.HAYSTACK_CHROMIUM, args: ["--no-sandbox"] },
    evidenceDir: evidence === null ? null : path.resolve(evidence),
  });
  for (const line of result.observed) console.log(`# ${line}`);
  console.log(`ok - provider sign-in end to end against the real Haystack server (${result.durationMs} ms)`);
} catch (error) {
  console.log("not ok - provider sign-in end to end against the real Haystack server");
  console.error(error instanceof Error ? error.message : error);
  process.exitCode = 1;
} finally {
  await cleanup();
}
