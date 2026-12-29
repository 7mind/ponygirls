import type { GateFinding, ReviewFeedback, WorkspaceFingerprint } from "./gate.ts";
import { MAX_PAYLOAD_BYTES, MAX_TEXT_BYTES } from "./protocol.ts";
import type { ReviewPin } from "./review-session.ts";

export type Evaluation = { form: "fresh"; reason: string } | { form: "retained" };
export interface ReviewSnapshot {
  pin?: ReviewPin;
  tokens: number | null;
  window: number | null;
}
export interface ReviewInput {
  taskRunId: string;
  reviewId: string;
  candidateId: string;
  /** A plain fresh evaluation starts with its gate input. Copies and restored attempts defer the fresh budget. */
  prompt: string | null;
  freshPrompt(prefixBytes: number, envelopeBytes: number): string;
  retention?: { round: number; evaluation: Evaluation; restore?: { pin: ReviewPin; prompt: string } };
}

const MAX_CHANGED_PATHS = 50;
const MAX_FINDINGS = 10;
const MAX_TARGET_CHARS = 256;
const DELIVERY_HEADROOM = 256;

export function fitsReviewPrompt(text: string): boolean {
  return Buffer.byteLength(text) <= MAX_TEXT_BYTES && Buffer.byteLength(JSON.stringify(text)) + DELIVERY_HEADROOM <= MAX_PAYLOAD_BYTES;
}

/** A path, finding or command result cannot introduce another line of controller text. */
export function quoteReviewField(value: string): string {
  return JSON.stringify(value).replace(/[\u0085\u2028\u2029]/g, c => `\\u${c.charCodeAt(0).toString(16).padStart(4, "0")}`);
}

function changes(before: WorkspaceFingerprint, after: WorkspaceFingerprint): string[] {
  const old = new Map(before.files.map(f => [f.path, f]));
  const current = new Map(after.files.map(f => [f.path, f]));
  const delta: string[] = [];
  for (const path of [...new Set([...old.keys(), ...current.keys()])].sort()) {
    const a = old.get(path), b = current.get(path);
    if (!a) delta.push(`added ${quoteReviewField(path)}`);
    else if (!b) delta.push(`removed ${quoteReviewField(path)}`);
    else if (a.kind !== b.kind || a.mode !== b.mode || a.hash !== b.hash) delta.push(`changed ${quoteReviewField(path)}`);
  }
  return delta;
}

function finding(f: GateFinding): string {
  const target = f.target.length <= MAX_TARGET_CHARS ? f.target : `${f.target.slice(0, MAX_TARGET_CHARS).toWellFormed()}…`;
  return `${quoteReviewField(f.id)} ${quoteReviewField(target)}`;
}

/** Reserve the verdict, evidence and all copyable blocker IDs before spending space on optional lists. */
export function recheckPrompt(before: WorkspaceFingerprint, after: WorkspaceFingerprint, feedback: ReviewFeedback[],
  own: ReviewFeedback, render: (section: string) => string): string | null {
  const verdict = own.verdict!;
  const blockers = verdict.decision === "revise" ? verdict.blockers : [];
  const sections = [
    { label: "Fingerprint changes", rows: changes(before, after), limit: MAX_CHANGED_PATHS },
    { label: "Your previous advisories", rows: (verdict.advisories ?? []).map(finding), limit: MAX_FINDINGS },
    { label: "Other reviewers’ previous blockers", rows: feedback.flatMap(f => f !== own && f.verdict?.decision === "revise"
      ? f.verdict.blockers.map(b => `reviewer ${f.reviewerIndex + 1}: ${finding(b)}: ${quoteReviewField(b.problem)} => ${quoteReviewField(b.requiredChange)}`) : []), limit: MAX_FINDINGS },
  ].map(s => ({ ...s, limit: Math.min(s.limit, s.rows.length) }));
  const fixed = [
    "Check each of your blockers against the corrections and read what the corrections changed. This is not a new full pass. Only a correction or a returning blocker can justify a blocker; report other observations as advisories.",
    'If your correction request remains unresolved, mark the blocker with returns: "<your prior blocker id>". The second consecutive return stops the gate.',
    "Your previous blockers (id and target):", ...blockers.map(finding),
  ];
  for (;;) {
    const lines = [...fixed];
    for (const { label, rows, limit } of sections) {
      if (rows.length) lines.push(`${label}${limit < rows.length ? ` (${rows.length - limit} omitted)` : ""}:`, ...rows.slice(0, limit));
    }
    const prompt = render(lines.join("\n"));
    if (fitsReviewPrompt(prompt)) return prompt;
    const trim = sections.findLast(s => s.limit > 0);
    if (!trim) return null;
    trim.limit--;
  }
}
