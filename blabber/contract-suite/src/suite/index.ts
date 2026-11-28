/**
 * The client contract of `blabber.api` 0.2.0 as a suite over a world factory, so that the same cases run against the
 * in-memory service, against the HTTP clients in front of it, and against the real server. The clauses are the
 * comments of `blabber/models/current.baboon`, sections 5 and 7 of the design, the pilot's behaviour that 0.2.0 keeps
 * (`blabber/README.md`) and the contract rulings of sets 1 to 4. A refusal is asserted with its code where one of
 * them pins it, and otherwise as one of the contract's codes; with its code, also with its reason or the absence of
 * one (ruling R27).
 */
import { administratorCases } from "./administrator.ts";
import { agentCases } from "./agents.ts";
import { archiveCases } from "./archive.ts";
import { historyCursorCases, pullCursorCases } from "./cursors.ts";
import { identityCases } from "./identity.ts";
import { liveCases } from "./live.ts";
import { outlookCases } from "./outlooks.ts";
import { peopleCases } from "./people.ts";
import { refusalCases } from "./refusals.ts";
import { meaningCases } from "./meaning.ts";
import { replyCases } from "./replies.ts";
import { retentionCases } from "./retention.ts";
import { roomListCases } from "./rooms.ts";
import { searchCases } from "./search.ts";
import { visibilityCases } from "./visibility.ts";
import { wireCases } from "./wire.ts";
import { type ContractWorld, scenarios, type WorldProfile } from "./world.ts";

export type { AccountChange, Capability, ContractAccount, ContractBrowser, ContractClock, ContractWorld, HeadSetter, IndexControl, IndexHold, PersonAccount, PullObserver, WireAccess, WorldProfile } from "./world.ts";

/** Registers every case whose capabilities `profile` declares; `open` gives a fresh world consistent with it. */
export function blabberClientContract(label: string, profile: WorldProfile, open: () => Promise<ContractWorld>): void {
  const scenario = scenarios(label, profile, open);
  identityCases(scenario);
  agentCases(scenario);
  outlookCases(scenario);
  pullCursorCases(scenario);
  historyCursorCases(scenario);
  peopleCases(scenario);
  roomListCases(scenario);
  visibilityCases(scenario);
  administratorCases(scenario);
  archiveCases(scenario);
  replyCases(scenario);
  refusalCases(scenario);
  retentionCases(scenario);
  searchCases(scenario);
  meaningCases(scenario);
  wireCases(scenario);
  liveCases(scenario);
}
