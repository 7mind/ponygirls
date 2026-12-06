/** Why an answer was refused, by the rule of the contract that it broke (see `parseAnswer`). */
const RULES = [
  'empty-answer', 'unknown-line', 'outside-entry', 'missing-field', 'duplicate-field', 'missing-evidence',
  'invalid-evidence-reference', 'too-few-items', 'too-many-items', 'invalid-text', 'invalid-choice', 'duplicate-episode',
] as const;
export type ResponseValidationRule = typeof RULES[number];

export interface ResponseValidationDiagnostic {
  readonly rule: ResponseValidationRule;
  readonly path: string;
}

const LINE = /^line [1-9][0-9]{0,5}$/u;

/** Only a rule of the contract and the number of a line of the answer may cross the diagnostics boundary. */
export function copyValidationDiagnostic(value: ResponseValidationDiagnostic): ResponseValidationDiagnostic {
  const { rule, path } = value;
  if (!RULES.includes(rule) || typeof path !== 'string' || !LINE.test(path)) throw new Error('Invalid response validation diagnostic');
  return { rule, path };
}

export class ProposalValidationError extends Error {
  readonly diagnostic: ResponseValidationDiagnostic;
  constructor(rule: ResponseValidationRule, line: number) {
    super(`${rule} at line ${line}`);
    this.name = 'ProposalValidationError';
    this.diagnostic = { rule, path: `line ${line}` };
  }
}
