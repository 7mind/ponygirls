/**
 * Every scenario of U19 (design section 13.3, block "U19."), in the order `full` runs them. Parts A (browsers) and B
 * (real Pi sessions) are built here; part C (the cutover check, the measurement, an embedding endpoint) is listed
 * without a `run` until its unit adds it: `full` fails on each of them with "not built yet".
 */
import type { Scenario } from "../lib/world.ts";
import { pageThroughProxy } from "./proxy.ts";
import { liveSocket } from "./live.ts";
import { accountTransport } from "./accounts.ts";
import { takingBack, roomOfOthers, memberRoom } from "./administrator.ts";
import { disabledAccount, removal, restart, secondAccount, ownDirectSearch, retention } from "./and.ts";
import { piSessionsScenario, archiveScenario, restartScenario, ownAcceptScenario, statusPaneScenario, dmModeScenario, userBlockScenario,
  budgetScenario, heldScenario, searchScenario } from "./sessions.ts";

const partC = (name: string, criterion: string): Scenario => ({ name, part: "C", criterion });

export const SCENARIOS: Scenario[] = [
  pageThroughProxy,
  liveSocket,
  accountTransport,
  takingBack,
  disabledAccount,
  removal,
  restart,
  secondAccount,
  ownDirectSearch,
  roomOfOthers,
  memberRoom,
  retention,
  piSessionsScenario,
  archiveScenario,
  restartScenario,
  ownAcceptScenario,
  statusPaneScenario,
  dmModeScenario,
  userBlockScenario,
  budgetScenario,
  heldScenario,
  searchScenario,
  partC("cutover-port-check", "With a process holding the backend port, the product's …-blabber unit refuses to start with the message that names blabber-pilot, and starts once the port is free."),
  partC("embedding-endpoint", "Run only if one is configured: on a small invented corpus a paraphrase of a message is found by meaning; no text of an account whose indexing is off is sent to the endpoint."),
  partC("password-sign-in-measurement", "The time of a password sign-in is measured on the packaged executable as built and on a build with another CPU baseline; both numbers are reported."),
];
