import { createHash } from 'node:crypto';
import { readFileSync } from 'node:fs';
import { SOURCES_SHA256 } from '@ponygirls/chronicle-privacy/identity.js';
import { privacyPolicy } from '@ponygirls/chronicle-privacy/privacy.js';
import { redact } from '../../ponygirls-historian/src/evidence.ts';

/** What makes the text of a part the text that is indexed and handed out. `identity` names the rules: an index
 *  records it, and texts redacted under another identity are indexed again. */
export interface Redaction {
  readonly identity: string;
  /** The redacted text, or null where the rules could not read the value: such a part is not indexed. */
  text(value: string): string | null;
  /** The redacted JSON of a tool call's arguments (a JSON value), or null as for `text`. */
  json(value: unknown): string | null;
}

type Json = Parameters<ReturnType<typeof privacyPolicy>['redact']>[0];

/** The sources whose bytes decide what the text of a part is, beside the collector's, whose digest its package carries. */
export const OWN_RULE_SOURCES = ['../../ponygirls-historian/src/evidence.ts', './redaction.ts', './parts.ts', './guarded.ts'];

/** The identity of the rules: one digest of the collector's sources' digest and of the bytes of the other sources. */
export function identityOf(collectorSources: string, sources: readonly Uint8Array[]): string {
  const identity = createHash('sha256').update(collectorSources);
  for (const source of sources) identity.update(createHash('sha256').update(source).digest());
  return identity.digest('hex');
}

/** The repository's two sets of rules, one after the other: the Chronicle collector's policy without configured
 *  fields or literals, then the Historian's `redact`. No rule is written here. */
export function repositoryRedaction(): Redaction {
  const policy = privacyPolicy({ fieldNames: [], textPatterns: [] });
  const identity = identityOf(SOURCES_SHA256, OWN_RULE_SOURCES.map((source) => readFileSync(new URL(source, import.meta.url))));
  const cleaned = (value: Json): Json | undefined => {
    // The collector refuses a value nested deeper than its limit; what it did not walk is not indexed.
    try { return policy.redact(value).value; } catch { return undefined; }
  };
  return {
    identity,
    text(value) {
      const result = cleaned(value);
      return typeof result === 'string' ? redact(result) : null;
    },
    json(value) {
      const result = cleaned(value as Json);
      return result === undefined ? null : redact(JSON.stringify(result));
    },
  };
}
