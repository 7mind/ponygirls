import assert from "node:assert/strict";
import { mkdirSync, mkdtempSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import test from "node:test";
import { fileURLToPath } from "node:url";
import { createAgentSession, createEventBus, DefaultResourceLoader, SessionManager } from "@earendil-works/pi-coding-agent";
import { requestChildContextEvidence } from "../../child-context/contract.ts";
import { INSTRUCTION_CONTRIBUTOR_ID } from "../child.ts";
import { REGISTER } from "../tests/contribution-fixture.ts";

const main = fileURLToPath(new URL("..", import.meta.url));
const sub = fileURLToPath(new URL("../../ponygirls-subagents", import.meta.url));

test("reloading either optional extension revokes the previous session's command and bridge bindings", async t => {
  const root = mkdtempSync(join(tmpdir(), "context-junkie-reload-")); t.after(() => rmSync(root, { recursive: true, force: true }));
  const cwd = join(root, "cwd"), agentDir = join(root, "agent"); mkdirSync(cwd); mkdirSync(agentDir);
  const previous = process.env.PI_CODING_AGENT_DIR;
  process.env.PI_CODING_AGENT_DIR = agentDir;
  t.after(() => { if (previous === undefined) delete process.env.PI_CODING_AGENT_DIR; else process.env.PI_CODING_AGENT_DIR = previous; });
  const eventBus = createEventBus();
  let publications = 0;
  eventBus.on(REGISTER, () => { publications++; });
  const resourceLoader = new DefaultResourceLoader({ cwd, agentDir, eventBus });
  await resourceLoader.reload();
  const sessionManager = SessionManager.inMemory(cwd);
  const binding = { rootSessionId: sessionManager.getSessionId(), cwd };
  const { session } = await createAgentSession({ cwd, agentDir, resourceLoader, sessionManager });
  t.after(() => session.dispose()); await session.bindExtensions({});
  for (const extensions of [[main], [sub], [main, sub], [sub, main], [sub], [main], []]) {
    writeFileSync(join(agentDir, "settings.json"), JSON.stringify({ extensions }));
    await session.reload();
    const commands = session.extensionRunner.getRegisteredCommands().map(c => c.name);
    assert.deepEqual(commands.filter(name => name === "agents" || name === "context-junkie").sort(), extensions.map(p => p === main ? "context-junkie" : "agents").sort());
    assert.equal(publications, 0);
    assert.deepEqual(requestChildContextEvidence(eventBus, binding, INSTRUCTION_CONTRIBUTOR_ID), extensions.includes(sub) ? { recipients: [], installations: [], storageFailed: false } : undefined);
    assert.equal(requestChildContextEvidence(eventBus, { ...binding, cwd: root }, INSTRUCTION_CONTRIBUTOR_ID), undefined);
  }
});
