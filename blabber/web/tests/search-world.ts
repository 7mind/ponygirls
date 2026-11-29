/**
 * A service of the contract suite's in-memory implementation whose search modes a case chooses: the contract world's
 * service has no embedding endpoint (Lexical only), and the search view's cases need Semantic and Hybrid too. The service
 * reads `modes` and `directModes` at every call, so a case may change them while it runs (an endpoint configured or
 * removed). The accounts are those of the contract world (`blabber/contract-suite/src/memory/world.ts`).
 */
import type { SearchMode } from "@ponygirls/blabber-api/blabber/api/SearchMode.js";
import type { OthersDirectPolicy } from "../../contract-suite/src/client.ts";
import type { ServiceLimits } from "../../contract-suite/src/limits.ts";
import type { ManualScheduler } from "../../contract-suite/src/memory/clock.ts";
import { MemoryBlabber, type MemoryAccount } from "../../contract-suite/src/memory/service.ts";

const ACCOUNTS: readonly MemoryAccount[] = [
  { id: "alice", type: "human", displayName: "Alice", admin: false },
  { id: "bob", type: "human", displayName: "Bob", admin: false },
  { id: "carol", type: "human", displayName: "Carol", admin: false },
  { id: "operator", type: "human", displayName: "Operator", admin: true },
  { id: "ci", type: "agent", displayName: "CI service", admin: false },
];

/** What `capabilities` lists; the arrays are the service's own. */
export interface SearchModes { readonly modes: SearchMode[]; readonly directModes: SearchMode[] }

export function serviceServing(scheduler: ManualScheduler, limits: ServiceLimits, othersDirect: OthersDirectPolicy, served: SearchModes): MemoryBlabber {
  return new MemoryBlabber(scheduler, { accounts: ACCOUNTS, othersDirect, modes: served.modes, directModes: served.directModes, limits });
}
