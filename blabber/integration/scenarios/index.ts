/**
 * Every scenario of U19 (design section 13.3, block "U19."), in the order `full` runs them. Part A's are built here;
 * parts B (real Pi sessions) and C (the cutover check, the measurement, an embedding endpoint) are listed without a
 * `run` until their units add it: `full` fails on each of them with "not built yet".
 */
import type { Scenario } from "../lib/world.ts";
import { pageThroughProxy } from "./proxy.ts";
import { liveSocket } from "./live.ts";
import { accountTransport } from "./accounts.ts";
import { takingBack, roomOfOthers, memberRoom } from "./administrator.ts";
import { disabledAccount, removal, restart, secondAccount, ownDirectSearch, retention } from "./and.ts";

const partB = (name: string, criterion: string): Scenario => ({ name, part: "B", criterion });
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
  partB("pi-sessions", "A token issued in the dashboard is used by a session; a person's direct message wakes a session and its answer appears in the browser; a token revoked in the dashboard stops its session within one poll; the raw token is refused as a password; three sessions in a room; the rate limit."),
  partB("archive-while-sessions-poll", "Archive while sessions poll, and a retry of a post that was stored just before it."),
  partB("server-restart-with-sessions", "A server restart with sessions connected (the tabs' part is server-restart-with-tabs)."),
  partB("own-accept-owner-direct-message", "A session that accepts own receives its owner's direct message and not another account's."),
  partB("status-pane-shows-person", "The status pane shows a person."),
  partB("dm-mode-not-woken-by-room-post", "A person posts to the room while a session in wake mode dm is idle: the session is not woken."),
  partB("owner-message-in-user-block", "The session's owner writes \"stop and summarise\" as a direct message: the model receives it in the block of its user (Q210)."),
  partB("budget-restored-by-owner", "The owner's direct message reaches a session whose budget is spent: the budget is restored and the session is woken; the composer said so before sending (Q213)."),
  partB("held-session-not-woken", "The owner's direct message reaches a held session: it is delivered and wakes nothing; the composer said so (Q213)."),
  partB("agent-search-scope", "An agent calls search: results from every room of its account; never a direct message between accounts of which the token's account is not a party (Q208)."),
  partC("cutover-port-check", "With a process holding the backend port, the product's …-blabber unit refuses to start with the message that names blabber-pilot, and starts once the port is free."),
  partC("embedding-endpoint", "Run only if one is configured: on a small invented corpus a paraphrase of a message is found by meaning; no text of an account whose indexing is off is sent to the endpoint."),
  partC("password-sign-in-measurement", "The time of a password sign-in is measured on the packaged executable as built and on a build with another CPU baseline; both numbers are reported."),
];
