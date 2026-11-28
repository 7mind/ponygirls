/**
 * Part C, the cutover check (U19's table; design section 11.3, "Cutover from the pilot"): with a process holding the
 * backend port, as the pilot holds 47333, the product's `…-blabber` unit refuses to start with the message that names
 * `blabber-pilot`, and starts once the port is free.
 *
 * Reading (README "Readings of the block"): the port is the run's backend port inside the namespace (never 47333, which
 * the rendered port check must name for this run). "The unit" is its rendered commands as systemd runs them
 * (`rendering.json`): `ExecStartPre` (the port check), and `ExecStart` (`serve`) only when that succeeded. "Refuses to
 * start" = the port check exits non-zero with the message naming `blabber-pilot` on its standard error, so `serve` is
 * never run, and the holder still runs. (The proxy is not asked meanwhile: it forwards to whatever holds the backend
 * port, here a process that accepts connections and never answers.) "Starts
 * once the port is free" = after the holder ended (TERM to its recorded id), the same commands run: the check exits 0
 * and `serve` reaches its ready line and answers through the proxy.
 */
import assert from "node:assert/strict";
import { raw } from "../lib/http.ts";
import { words } from "../lib/environment.ts";
import type { Journal } from "../lib/journal.ts";
import type { Scenario, World } from "../lib/world.ts";

/** The pilot's port: the run's port is never it. */
const PILOT_PORT = 47333;
/** The unit the refusal must name. */
const PILOT_UNIT = "blabber-pilot";

async function cutover(world: World, journal: Journal): Promise<void> {
  const env = world.env;
  const backend = env.ports.backend;
  const check = words(env.rendering.units.blabber.pre);
  assert.notEqual(backend, PILOT_PORT, "the run's backend port is not the pilot's");
  assert.deepEqual(check.slice(-2), ["127.0.0.1", String(backend)], "the rendered port check names the run's backend address and port");
  const host = { Host: new URL(world.origin).host };

  journal.step("serve is stopped (TERM to its recorded id); a process of the run holds the backend port");
  await env.stopServer();
  const holder = await env.holdPort(backend);
  try {
    journal.step("the rendered unit is started: its port check, then serve only if the check succeeded");
    const refused = await env.attempt(check, "server-start-check");
    journal.observation(`the port check exited ${refused.code}; its standard error: ${refused.stderr.trim()}`);
    assert.notEqual(refused.code, 0, "the port check refuses while the port is held");
    assert.ok(refused.stderr.includes(PILOT_UNIT), `the refusal names ${PILOT_UNIT}`);
    assert.equal(env.serverRunning, false, "serve was not started");
    assert.equal(holder.done, false, "the holder still holds the port");
    journal.check(`refused with the message naming ${PILOT_UNIT}; serve not run; the holder still holds the port`);
  } finally {
    journal.step("the holder ends (TERM to its recorded id)");
    await holder.stop();
  }

  journal.step("the port is free: the same unit starts (its port check, then serve)");
  await env.startServer();
  const answered = await raw(env.ports.listener, "GET", "/index.html", host, null);
  assert.equal(answered.status, 200, "serve answers through the proxy");
  journal.check("the port check passed, serve reached its ready line and answers through the proxy");
}

export const cutoverScenario: Scenario = {
  name: "cutover-port-check", part: "C", run: cutover,
  criterion: "With a process holding the backend port (as the pilot does), the product's …-blabber unit refuses to start with the message that names blabber-pilot, and starts once the port is free.",
};
