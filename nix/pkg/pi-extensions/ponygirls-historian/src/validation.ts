const RULES = [
  'json-syntax', 'expected-object', 'missing-field', 'unexpected-fields', 'expected-array',
  'too-few-items', 'too-many-items', 'invalid-text', 'invalid-choice', 'invalid-revision',
  'new-episode-revision', 'duplicate-episode', 'invalid-evidence-reference',
] as const;

export interface ResponseValidationDiagnostic {
  readonly rule: typeof RULES[number];
  readonly path: string;
}

const INDEX = String.raw`\[(?:0|[1-9][0-9]{0,9})\]`;
const CLAIM_PATH = String.raw`claims(?:${INDEX}(?:\.(?:section|basis|text|evidence(?:${INDEX})?))?)?`;
const RESPONSE_PATH = new RegExp(String.raw`^\$(?:\.proposals(?:${INDEX}(?:\.(?:episodeId|expectedRevision|title|kind|status|${CLAIM_PATH}))?)?)?$`);

/** Only known schema fields and numeric array positions may cross the diagnostics boundary. */
export function copyValidationDiagnostic(value: ResponseValidationDiagnostic): ResponseValidationDiagnostic {
  const { rule, path } = value;
  if (!RULES.includes(rule) || typeof path !== 'string' || !RESPONSE_PATH.test(path) || (rule === 'json-syntax' && path !== '$')) {
    throw new Error('Invalid response validation diagnostic');
  }
  return { rule, path };
}

export class ProposalValidationError extends Error {
  readonly diagnostic: ResponseValidationDiagnostic;
  constructor(rule: Exclude<ResponseValidationDiagnostic['rule'], 'json-syntax'>, path: string) {
    super(`${rule} at ${path}`);
    this.name = 'ProposalValidationError';
    this.diagnostic = { rule, path };
  }
}
