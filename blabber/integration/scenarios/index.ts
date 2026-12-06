/**
 * Every scenario of U19 (design section 13.3, block "U19."), in the order `full` runs them, each with its stated limit:
 * once it passes, the scenario fails and the next one runs (README "Between scenarios"). A limit is about four times the
 * scenario's duration observed on 2026-11-28 (at loads of 30 to 70), at least 120 s; the heartbeat's 95 s of real time
 * and the 25 s polls of part B are inside their scenarios' limits. The real embedding endpoint is the one conditional
 * scenario (listed, not run: none is configured for a run). The Models view's scenario, the last of part C and the
 * one that runs alone as the check of the view's mounting, waits in real time for one minute boundary of the
 * server's clock: after its setup, one bound of its own (90 s, `scenarios/models.ts`) is around all it checks, so
 * its duration depends on where in a minute it begins (README, "Readings of the block"). Its limit is about four
 * times the longest that wait allows, and is the bound of its setup too.
 */
import type { Listed, Scenario } from "../lib/world.ts";
import { pageThroughProxy } from "./proxy.ts";
import { liveSocket } from "./live.ts";
import { accountTransport } from "./accounts.ts";
import { takingBack, roomOfOthers, memberRoom } from "./administrator.ts";
import { disabledAccount, removal, restart, secondAccount, ownDirectSearch, retention } from "./and.ts";
import { piSessionsScenario, archiveScenario, restartScenario, ownAcceptScenario, statusPaneScenario, dmModeScenario, userBlockScenario,
  budgetScenario, heldScenario, searchScenario } from "./sessions.ts";
import { cutoverScenario } from "./cutover.ts";
import { meaningScenario, realEmbeddingScenario } from "./meaning.ts";
import { measurementScenario } from "./measurement.ts";
import { modelsScenario } from "./models.ts";

const SECOND_MS = 1000;
const limited = (scenario: Scenario, seconds: number): Listed => ({ kind: "scenario", scenario, limitMs: seconds * SECOND_MS });

export const SCENARIOS: Listed[] = [
  limited(pageThroughProxy, 120),
  limited(liveSocket, 240),
  limited(accountTransport, 120),
  limited(takingBack, 150),
  limited(disabledAccount, 120),
  limited(removal, 120),
  limited(restart, 120),
  limited(secondAccount, 120),
  limited(ownDirectSearch, 120),
  limited(roomOfOthers, 120),
  limited(memberRoom, 120),
  limited(retention, 120),
  limited(piSessionsScenario, 150),
  limited(archiveScenario, 120),
  limited(restartScenario, 120),
  limited(ownAcceptScenario, 120),
  limited(statusPaneScenario, 120),
  limited(dmModeScenario, 120),
  limited(userBlockScenario, 120),
  limited(budgetScenario, 120),
  limited(heldScenario, 120),
  limited(searchScenario, 120),
  limited(cutoverScenario, 120),
  limited(meaningScenario, 240),
  { kind: "conditional", scenario: realEmbeddingScenario },
  limited(measurementScenario, 600),
  limited(modelsScenario, 300),
];
