import crypto from "node:crypto";
import { syncBuiltinESMExports } from "node:module";

// The work is counted, not timed: every SHA-256 started in this process goes through here.
const createHash = crypto.createHash;
let hashes = 0;
crypto.createHash = (...args) => { hashes++; return createHash(...args); };
syncBuiltinESMExports();

export function hashesIn(run) {
  const before = hashes;
  const value = run();
  return { hashes: hashes - before, value };
}
export async function hashesDuring(run) {
  const before = hashes;
  const value = await run();
  return { hashes: hashes - before, value };
}
