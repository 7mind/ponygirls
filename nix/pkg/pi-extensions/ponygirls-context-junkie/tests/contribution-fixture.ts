import { type ChildContextContributor, type ChildContextSpawn } from "../../child-context/contract.ts";
import { type Admission } from "../child.ts";
import { DISCOVERY_OFF, type Discovery } from "../rules.ts";

export const REGISTER = "ponygirls:child-context:register:v1";

export function rootSelection(ownerCwd: string): ChildContextSpawn {
  return { ownerId: null, ownerCwd, ownerData: null, ownerFragments: [], availableFiles: [], selection: "all" };
}

export function readContribution(contributor: ChildContextContributor | undefined, cwd: string): Admission | undefined {
  if (!contributor) return;
  const plan = contributor.plan?.(rootSelection(cwd));
  if (!plan) return { grants: DISCOVERY_OFF, mainFiles: [] };
  const mainFiles = plan.availableFiles ?? [];
  const { data } = plan.prepare(mainFiles, { files: [] });
  return { grants: data === null ? DISCOVERY_OFF : (JSON.parse(data) as { grants: Discovery }).grants, mainFiles };
}
