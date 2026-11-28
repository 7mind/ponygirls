/**
 * An authenticator of the run (RFC 6238 codes from `shared/account-web/tests/e2e/flow.mjs`). The server accepts a code
 * of the steps {T-1, T, T+1} and each step once per account; codes are taken in ascending steps from that window, as
 * the shared flow takes them. Only when the window holds no unused step does it wait for the next step boundary: the
 * TOTP step is the protocol's 30 s, which the run does not control; every such wait is journaled.
 */
import { randomBytes } from "node:crypto";
import { totpCode } from "../../../shared/account-web/tests/e2e/flow.mjs";
import type { Journal } from "./journal.ts";
import type { Secrets } from "./secrets.ts";

const STEP_SECONDS = 30;
const PREVIOUS_STEP_MARGIN_SECONDS = 8;
const BASE32 = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567";
/** The policy's `totp.secretBytes`. */
const SECRET_BYTES = 20;

export class Authenticator {
  private last = -1;
  constructor(readonly key: string, private readonly secrets: Secrets) { secrets.add(key); }

  /** A new key (base32 of 20 random bytes), as the module generates one. */
  static fresh(secrets: Secrets): Authenticator {
    const bytes = randomBytes(SECRET_BYTES);
    let bits = 0, value = 0, out = "";
    for (const byte of bytes) {
      value = (value << 8) | byte; bits += 8;
      while (bits >= 5) { bits -= 5; out += BASE32[(value >> bits) & 31]; }
    }
    if (bits > 0) out += BASE32[(value << (5 - bits)) & 31];
    return new Authenticator(out, secrets);
  }

  private usable(): number | null {
    const now = Date.now() / 1000, step = Math.floor(now / STEP_SECONDS);
    for (const candidate of [step - 1, step, step + 1]) {
      if (candidate <= this.last) continue;
      if (candidate === step - 1 && (step + 1) * STEP_SECONDS - now < PREVIOUS_STEP_MARGIN_SECONDS) continue;
      return candidate;
    }
    return null;
  }

  /** The proof of a newly set-up key: independent of the account's earlier steps. */
  setupCode(): string {
    const previous = this.last;
    this.last = -1;
    const step = this.usable()!;
    this.last = Math.max(previous, step);
    return this.secrets.add(totpCode(this.key, step) as string);
  }

  async nextCode(journal: Journal, purpose: string): Promise<string> {
    for (;;) {
      const step = this.usable();
      if (step !== null) { this.last = step; return this.secrets.add(totpCode(this.key, step) as string); }
      const ms = Math.ceil((STEP_SECONDS - ((Date.now() / 1000) % STEP_SECONDS)) * 1000) + 250;
      journal.observation(`waited ${ms} ms for the next TOTP step (${purpose})`);
      await new Promise((resolve) => setTimeout(resolve, ms));
    }
  }
}
