import crypto from "node:crypto";
import { syncBuiltinESMExports } from "node:module";

// The work is counted, not timed: every SHA-256 started, every JSON serialisation and every structured copy made
// in this process goes through here.
const counts = { hashes: 0, serialisations: 0, copies: 0 };
const createHash = crypto.createHash;
crypto.createHash = (...args) => { counts.hashes++; return createHash(...args); };
syncBuiltinESMExports();
const stringify = JSON.stringify;
JSON.stringify = (...args) => { counts.serialisations++; return stringify(...args); };
const copy = globalThis.structuredClone;
globalThis.structuredClone = (...args) => { counts.copies++; return copy(...args); };

const since = (before) => ({ hashes: counts.hashes - before.hashes, serialisations: counts.serialisations - before.serialisations, copies: counts.copies - before.copies });
/** The work `run` did, and what it returned. */
export function workIn(run) {
  const before = { ...counts };
  const value = run();
  return { ...since(before), value };
}
export function hashesIn(run) {
  const { hashes, value } = workIn(run);
  return { hashes, value };
}
export async function hashesDuring(run) {
  const before = { ...counts };
  const value = await run();
  return { hashes: since(before).hashes, value };
}
