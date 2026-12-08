import { createInstructionContributor, INSTRUCTION_CONTRIBUTOR_ID, instructionInventory, type Admission } from "../child.ts";
import type { Supervisor } from "../../ponygirls-subagents/src/supervisor.ts";

export function contribution(admission: () => Admission | undefined, agentDir: string | undefined) {
  const contributor = createInstructionContributor(admission, agentDir);
  return () => contributor;
}

export function inventory(supervisor: Supervisor) {
  return instructionInventory(supervisor.childContextSnapshot(INSTRUCTION_CONTRIBUTOR_ID));
}
