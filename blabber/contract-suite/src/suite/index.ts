/**
 * The client contract of `blabber.api` 0.2.0 as a suite over a world factory, so that the same cases run against the
 * in-memory service, against the HTTP clients in front of it, and against the real server. The clauses are the
 * comments of `blabber/models/current.baboon` and sections 5 and 7 of the design. Where neither pins a failure code,
 * a refusal is asserted as a `BlabberFailure` of any code.
 */
import { administratorCases } from "./administrator.ts";
import { agentCases } from "./agents.ts";
import { archiveCases } from "./archive.ts";
import { historyCursorCases, pullCursorCases } from "./cursors.ts";
import { identityCases } from "./identity.ts";
import { peopleCases } from "./people.ts";
import { replyCases } from "./replies.ts";
import { roomListCases } from "./rooms.ts";
import { searchCases } from "./search.ts";
import { visibilityCases } from "./visibility.ts";
import { type ContractWorld, scenarios } from "./world.ts";

export type { ContractAccount, ContractBrowser, ContractWorld } from "./world.ts";

export function blabberClientContract(label: string, open: () => Promise<ContractWorld>): void {
  const scenario = scenarios(label, open);
  identityCases(scenario);
  agentCases(scenario);
  pullCursorCases(scenario);
  historyCursorCases(scenario);
  peopleCases(scenario);
  roomListCases(scenario);
  visibilityCases(scenario);
  administratorCases(scenario);
  archiveCases(scenario);
  replyCases(scenario);
  searchCases(scenario);
}
