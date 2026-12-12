/**
 * ponygirls-subagents — atomic admission scheduler.
 *
 * One fair root admission queue with atomically acquired runnable leases.
 * Single-threaded JS makes each method body atomic; async handlers must
 * never finalize the same run independently (the supervisor serializes
 * controller transitions separately). Compaction, reload, and a new root
 * turn never reset cumulative counters.
 *
 * Limits come from subagents-policy.json (validated by
 * validateSchedulerLimits in policy.ts). Tree depth is not a scheduler
 * limit: SupervisorPolicy.maxDepth, enforced by grant intersection, is its
 * only source.
 */

import { err, type ErrorCode } from "./errors.ts";

export interface SchedulerLimits {
  maxRunnable: number;
  maxResidentWorkers: number;
  maxOpenAgents: number;
}

export const DEFAULT_LIMITS: SchedulerLimits = {
  maxRunnable: 16,
  maxResidentWorkers: 24,
  maxOpenAgents: 48,
};

/** Current admission use against the effective limits (list_agents, close_agent, CAPACITY_EXCEEDED details). */
export interface CapacitySnapshot {
  runnable: number;
  resident: number;
  queued: number;
  created: number;
  open: number;
  reserved: number;
  limits: SchedulerLimits;
}

export interface AgentCreationReservation {
  readonly id: number;
}

export interface LeaseTicket {
  leaseId: string;
  owner: string;
  runnable: boolean;
}

interface Waiter {
  owner: string;
  runnable: boolean;
  resolve: (ticket: LeaseTicket | null) => void;
}

export class AdmissionScheduler {
  private limits: SchedulerLimits;
  private runnableHeld = 0;
  private residentHeld = 0;
  private agentsCreated = 0;
  private openAgents = new Set<string>();
  private reservations = new Map<number, number>();
  private nextReservation = 1;
  private leases = new Map<string, LeaseTicket>();
  private queue: Waiter[] = [];
  private nextLease = 1;

  constructor(limits: Partial<SchedulerLimits> = {}) {
    this.limits = { ...DEFAULT_LIMITS, ...limits };
  }

  getLimits(): SchedulerLimits {
    return { ...this.limits };
  }

  /** Acquire a runnable lease, or return null when saturated or others queue first (never blocks). */
  tryAcquireRunnable(owner: string): LeaseTicket | null {
    if (this.queue.length > 0 || this.runnableHeld >= this.limits.maxRunnable) return null;
    const ticket: LeaseTicket = { leaseId: `lease-${this.nextLease++}`, owner, runnable: true };
    this.leases.set(ticket.leaseId, ticket);
    this.runnableHeld++;
    return ticket;
  }

  /** Whether a runnable lease could be granted now (no queued waiter ahead). */
  hasRunnableCapacity(): boolean {
    return this.queue.length === 0 && this.runnableHeld < this.limits.maxRunnable;
  }

  /** Fair queued acquisition: resolves when a lease is available or cancelled. */
  acquireRunnableQueued(owner: string): { ticket: Promise<LeaseTicket | null>; cancel: () => void } {
    const immediate = this.tryAcquireRunnable(owner);
    if (immediate) return { ticket: Promise.resolve(immediate), cancel: () => {} };
    let waiter: Waiter | undefined;
    const ticket = new Promise<LeaseTicket | null>((resolve) => {
      waiter = { owner, runnable: true, resolve };
      this.queue.push(waiter);
    });
    return {
      ticket,
      cancel: () => {
        if (!waiter) return;
        const i = this.queue.indexOf(waiter);
        if (i >= 0) this.queue.splice(i, 1);
        waiter.resolve(null);
      },
    };
  }

  release(ticket: LeaseTicket): void {
    const held = this.leases.get(ticket.leaseId);
    if (!held) return;
    this.leases.delete(ticket.leaseId);
    if (held.runnable) this.runnableHeld = Math.max(0, this.runnableHeld - 1);
    else this.residentHeld = Math.max(0, this.residentHeld - 1);
    this.pumpQueue();
  }

  /** Track a resident (loaded but not runnable) worker. */
  tryAcquireResident(owner: string): LeaseTicket | null {
    if (this.residentHeld >= this.limits.maxResidentWorkers) return null;
    const ticket: LeaseTicket = { leaseId: `lease-${this.nextLease++}`, owner, runnable: false };
    this.leases.set(ticket.leaseId, ticket);
    this.residentHeld++;
    return ticket;
  }

  /** Reserve a complete spawn/panel atomically; only durable identities count as created. */
  reserveAgentCreation(count: number): { ok: true; reservation: AgentCreationReservation } | { ok: false; code: ErrorCode; message: string } {
    if (!Number.isSafeInteger(count) || count <= 0) throw err("INVALID", "agent reservation requires a positive safe integer");
    const reserved = this.reservedAgentCount();
    if (this.openAgents.size + reserved + count > this.limits.maxOpenAgents) {
      return { ok: false, code: "CAPACITY_EXCEEDED", message: `open maxOpenAgents (${this.limits.maxOpenAgents}) exhausted (${this.openAgents.size} open, ${reserved} reserved, ${count} requested)` };
    }
    const reservation = { id: this.nextReservation++ };
    this.reservations.set(reservation.id, count);
    return { ok: true, reservation };
  }

  commitAgentCreation(reservation: AgentCreationReservation, agentId: string): void {
    const remaining = this.reservations.get(reservation.id);
    if (remaining === undefined || remaining === 0 || this.openAgents.has(agentId)) throw err("CONFLICT", "agent creation requires an unused reservation and a fresh identity");
    if (remaining === 1) this.reservations.delete(reservation.id);
    else this.reservations.set(reservation.id, remaining - 1);
    this.openAgents.add(agentId);
    this.agentsCreated++;
  }

  cancelAgentCreation(reservation: AgentCreationReservation): void {
    this.reservations.delete(reservation.id);
  }

  isAgentOpen(agentId: string): boolean {
    return this.openAgents.has(agentId);
  }

  /** Called only after the identity's durable close fact; idempotent per identity. */
  releaseAgent(agentId: string): void {
    this.openAgents.delete(agentId);
  }

  private reservedAgentCount(): number {
    let count = 0;
    for (const remaining of this.reservations.values()) count += remaining;
    return count;
  }

  get agentsCreatedCount(): number {
    return this.agentsCreated;
  }

  get runnableCount(): number {
    return this.runnableHeld;
  }

  get residentCount(): number {
    return this.residentHeld;
  }

  get queuedCount(): number {
    return this.queue.length;
  }

  setLimits(next: SchedulerLimits): void {
    const grew = next.maxRunnable > this.limits.maxRunnable;
    this.limits = { ...next };
    if (grew) this.pumpQueue();
  }

  snapshot(): CapacitySnapshot {
    return {
      runnable: this.runnableHeld,
      resident: this.residentHeld,
      queued: this.queue.length,
      created: this.agentsCreated,
      open: this.openAgents.size,
      reserved: this.reservedAgentCount(),
      limits: this.getLimits(),
    };
  }

  restoreSnapshot(s: { created: number; openAgentIds: string[] }): void {
    this.agentsCreated = s.created;
    this.openAgents = new Set(s.openAgentIds);
    this.reservations.clear();
  }

  private pumpQueue(): void {
    while (this.queue.length > 0 && this.runnableHeld < this.limits.maxRunnable) {
      const waiter = this.queue.shift();
      if (!waiter) break;
      const ticket: LeaseTicket = { leaseId: `lease-${this.nextLease++}`, owner: waiter.owner, runnable: true };
      this.leases.set(ticket.leaseId, ticket);
      this.runnableHeld++;
      waiter.resolve(ticket);
    }
  }
}

/**
 * Canonical task paths: "/root/<name>", "/root/<name>/<child>".
 * Closed paths are never reused within a root (tombstone set).
 */
export class PathRegistry {
  private taken = new Set<string>(["/root"]);
  private tombstones = new Set<string>();

  static childPath(parentPath: string, taskName: string): string {
    const slug = taskName
      .trim()
      .toLowerCase()
      .replace(/[^a-z0-9]+/g, "-")
      .replace(/^-+|-+$/g, "")
      .slice(0, 48) || "agent";
    return `${parentPath}/${slug}`;
  }

  reserve(path: string): { ok: true } | { ok: false; code: ErrorCode; message: string } {
    if (this.taken.has(path) || this.tombstones.has(path)) {
      return { ok: false, code: "CONFLICT", message: `task path ${path} already used` };
    }
    this.taken.add(path);
    return { ok: true };
  }

  /** Closing retires the path permanently. */
  retire(path: string): void {
    this.taken.delete(path);
    this.tombstones.add(path);
  }

  /**
   * Pre-creation rollback: release a reservation without tombstoning.
   * Only for failures before an identity existed; created agents keep
   * their paths taken (terminal records included) and close() retires.
   */
  release(path: string): void {
    this.taken.delete(path);
  }

  isTaken(path: string): boolean {
    return this.taken.has(path) || this.tombstones.has(path);
  }
}
