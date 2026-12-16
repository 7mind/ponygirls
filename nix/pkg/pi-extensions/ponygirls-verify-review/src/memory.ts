import type { Candidate, Decision, Execution, Packet, VerificationHost } from "./coordinator.ts";
import { digest } from "./coordinator.ts";
import type { Contract } from "./plan.ts";

/** An in-process candidate and check runner. No filesystem, model or subprocess access. */
export class MemoryHost implements VerificationHost {
  readonly commands = new Map<string, () => Execution>();
  decide: (request: Packet) => Decision;
  changes: string;
  constructor(changes: string, decide: (request: Packet) => Decision) {
    this.changes = changes;
    this.decide = decide;
  }
  async snapshot(plan: Contract, signal: AbortSignal): Promise<Candidate> {
    signal.throwIfAborted();
    const head = digest("base");
    return { base: plan.base ?? head, head, revision: digest(this.changes), changes: this.changes };
  }
  async check(_worktree: string, command: string, signal: AbortSignal): Promise<Execution> {
    signal.throwIfAborted();
    const execute = this.commands.get(command);
    if (!execute) throw new Error("Unknown check command");
    return execute();
  }
  async review(packet: Packet, signal: AbortSignal): Promise<Decision> {
    signal.throwIfAborted();
    return this.decide(packet);
  }
}
