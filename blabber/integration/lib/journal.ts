/**
 * A scenario's journal (`journals/<scenario>.log`, uncommitted): its steps, observations and what it found, each line
 * redacted (`Secrets`). Observations that a scenario records without judging them (U19's brief) are marked as such.
 */
import { appendFileSync } from "node:fs";
import type { Secrets } from "./secrets.ts";

export class Journal {
  private readonly started = Date.now();
  constructor(private readonly file: string, private readonly secrets: Secrets) {}

  private write(kind: string, text: string): void {
    const seconds = ((Date.now() - this.started) / 1000).toFixed(1).padStart(6);
    appendFileSync(this.file, `${seconds}s ${kind} ${this.secrets.redact(text)}\n`);
  }
  step(text: string): void { this.write("step       ", text); }
  check(text: string): void { this.write("check      ", text); }
  /** Recorded, not judged: the scenario passes or fails independently of it. */
  observation(text: string): void { this.write("observation", text); }
  failure(text: string): void { this.write("failure    ", text); }
}
