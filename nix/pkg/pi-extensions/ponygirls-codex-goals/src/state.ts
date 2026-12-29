import type { GoalRecord, GoalStatus } from "./goal.ts";
import type { GoalStore } from "./store.ts";

export const STATE_CHANNEL = "ponygirls-codex-goals:state-v1";

type GoalSnapshot =
  | { kind: "unavailable"; sessionId: string }
  | { kind: "cleared"; sessionId: string; revision: number }
  | { kind: "committed"; sessionId: string; revision: number; goalId: string; objective: string; status: GoalStatus };

export interface GoalSource {
  read(): Readonly<GoalSnapshot>;
  subscribe(wake: () => void): () => void;
}

export interface GoalRequest {
  rootSessionId: string;
  respond(source: GoalSource): void;
}

export interface GoalState {
  source: GoalSource;
  active(): boolean;
  close(): void;
}

/** Account for writes from the controller, commands and tools, even when transcript delivery fails. */
export function observeGoals(inner: GoalStore) {
  const { sessionId } = inner;
  let uncertain = false;
  const listeners = new Set<() => void>();
  function changed(): void {
    for (const wake of listeners) {
      queueMicrotask(async () => {
        if (!listeners.has(wake)) return;
        try { await wake(); } catch (error) { console.error("Goal state listener failed", error); }
      });
    }
  }

  const store: GoalStore = {
    sessionId, sidecarPath: inner.sidecarPath,
    get lockHeld() { return inner.lockHeld; },
    acquireLock: () => inner.acquireLock(),
    releaseLock: () => inner.releaseLock(),
    load: () => inner.load(),
    commit(revision, mutate) {
      let before: GoalRecord | null = null;
      const result = inner.commit(revision, current => {
        before = current.goal;
        return mutate(current);
      });
      if (result.ok) {
        if (uncertain || goalChanged(before, result.value.goal)) changed();
        uncertain = false;
      } else if (result.error.code === "indeterminate") {
        uncertain = true;
        changed();
      }
      return result;
    },
  };

  function open(everCommitted: () => boolean, isCurrent: () => boolean): GoalState {
    let closed = false;
    function close(): void {
      closed = true;
      listeners.clear();
    }
    function active(): boolean {
      if (!closed && !isCurrent()) close();
      return !closed;
    }
    function check(): void {
      if (!active()) throw new Error("Goal session ended");
    }
    const source: GoalSource = {
      read() {
        check();
        const unavailable = Object.freeze({ kind: "unavailable", sessionId } as const);
        if (uncertain || !inner.lockHeld) return unavailable;
        const loaded = inner.load();
        if (!loaded.ok) return unavailable;
        const { revision, goal, cleared } = loaded.value;
        if (revision === 0 && everCommitted()) return unavailable;
        if (!goal) {
          if (revision !== 0 && !cleared) return unavailable;
          return Object.freeze({ kind: "cleared", sessionId, revision } as const);
        }
        return Object.freeze({ kind: "committed", sessionId, revision, goalId: goal.id, objective: goal.objective, status: goal.status } as const);
      },
      subscribe(wake) {
        check();
        if (typeof wake !== "function") throw new TypeError("Expected a goal listener");
        const listener = () => { if (active()) return wake(); };
        listeners.add(listener);
        return () => { listeners.delete(listener); };
      },
    };
    return { source: Object.freeze(source), active, close };
  }
  return { store, open };
}

function goalChanged(before: GoalRecord | null, after: GoalRecord | null): boolean {
  if (before === null || after === null) return before !== after;
  return before.id !== after.id || before.objective !== after.objective || before.status !== after.status;
}
