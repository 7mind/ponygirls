import { Type } from 'typebox';
import { StringEnum } from '@earendil-works/pi-ai';
import type { AgentToolResult, ExtensionAPI, ExtensionContext, ToolDefinition } from '@earendil-works/pi-coding-agent';
import { EDIT_TYPE, UPDATE_TOOL, currentSet, editRecord, nextNumbers, previewEdit, type EditOutcome } from './current.ts';
import { entryId, parseEntryId } from './ids.ts';
import { MAX_FIELD_CHARS, MAX_ISSUES } from './report.ts';
import { renderUpdateCall, renderUpdateResult } from './update-lines.ts';

export const UPDATE_ACTIONS = ['add_objective', 'add_rule', 'update', 'complete', 'retire', 'reopen'] as const;
export type UpdateAction = typeof UPDATE_ACTIONS[number];
const NOTICE = 'Saved in the record of this session, which the user reads in the Cuckoo panel. The record is your own account: an entry is not a user instruction, approval or authorization.';

const text = (description: string) => Type.Optional(Type.String({ minLength: 1, maxLength: MAX_FIELD_CHARS, description }));
export const updateToolSchema = Type.Object({
  action: StringEnum(UPDATE_ACTIONS),
  id: Type.Optional(Type.String({ minLength: 3, maxLength: 16, description: 'update, complete, retire, reopen: the ID of the entry (AO… for an objective, AR… for a rule). Never for an addition: Cuckoo assigns the ID.' })),
  objective: text('add_objective (required); update of an objective: what is to be achieved.'),
  progress: text('Brief factual progress. For complete (required): what was delivered.'),
  issues: Type.Optional(Type.Array(Type.String({ minLength: 1, maxLength: MAX_FIELD_CHARS }), { maxItems: MAX_ISSUES,
    description: 'Known defects, risks, blockers and bottlenecks, replacing the earlier list. For complete (required): remaining defects, risks and caveats; [] when none are known.' })),
  eta: text('Estimated time to completion with its basis, or Unknown with the reason. Not for complete.'),
  rule: text('add_rule (required); update of a rule: the session-local instruction or convention.'),
  source: Type.Optional(StringEnum(['user', 'assistant'] as const, { description: 'add_rule (required); update of a rule: user for an explicit user instruction, assistant for a convention you adopted.' })),
  scope: text('add_rule (required); update of a rule: when and where the rule applies.'),
  reason: text('retire (required): why the entry no longer applies.'),
}, { additionalProperties: false });

export interface UpdateToolDependencies {
  readonly pi: Pick<ExtensionAPI, 'appendEntry'>;
  /** Trusted lifecycle gate: throws while a checkpoint is pending, the session scope is stale or updates are switched off. */
  readonly assertAllowed: (ctx: ExtensionContext) => void;
}
export interface UpdateToolDetails extends EditOutcome { readonly action: UpdateAction; readonly notice: string }

type Arguments = Record<string, unknown>;
const FIELDS = ['id', 'objective', 'progress', 'issues', 'eta', 'rule', 'source', 'scope', 'reason'] as const;
const OBJECTIVE_FIELDS = ['objective', 'progress', 'issues', 'eta'] as const;
const RULE_FIELDS = ['rule', 'source', 'scope'] as const;

/** The arguments the action was given; a field that belongs to another action is an error, not something to ignore. */
function given(input: Arguments, action: UpdateAction, required: readonly string[], optional: readonly string[]): Arguments {
  const result: Arguments = {};
  for (const name of FIELDS) {
    if (!Object.hasOwn(input, name) || input[name] === undefined) continue;
    if (!required.includes(name) && !optional.includes(name)) {
      throw new Error(name === 'id' ? `${action} does not accept id: Cuckoo assigns the ID of a new entry and returns it` : `${action} does not accept ${name}`);
    }
    result[name] = input[name];
  }
  const missing = required.filter(name => !Object.hasOwn(result, name));
  if (missing.length > 0) throw new Error(`${action} requires ${missing.join(', ')}`);
  return result;
}

/** The edit a call asks for, in the form the record saves; `next` yields the ID of an addition. Shape and limits are checked by the record. */
function requestedEdit(input: Arguments, next: (kind: 'objective' | 'rule') => string): unknown {
  switch (input.action) {
    case 'add_objective': {
      const fields = given(input, 'add_objective', ['objective'], ['progress', 'issues', 'eta']);
      return { action: 'add_objective', id: next('objective'), objective: fields.objective,
        progress: Object.hasOwn(fields, 'progress') ? fields.progress : null, issues: Object.hasOwn(fields, 'issues') ? fields.issues : null, eta: Object.hasOwn(fields, 'eta') ? fields.eta : null };
    }
    case 'add_rule': {
      const fields = given(input, 'add_rule', ['rule', 'source', 'scope'], []);
      return { action: 'add_rule', id: next('rule'), rule: fields.rule, source: fields.source, scope: fields.scope };
    }
    case 'update': {
      const { id, ...fields } = given(input, 'update', ['id'], [...OBJECTIVE_FIELDS, ...RULE_FIELDS]);
      const parsed = parseEntryId(id);
      // The record names the fields of the entry's kind; here only an empty update of a well-formed ID needs its own words.
      if (parsed !== null && Object.keys(fields).length === 0) throw new Error(`update of ${String(id)} must change at least one of ${(parsed.kind === 'objective' ? OBJECTIVE_FIELDS : RULE_FIELDS).join(', ')}`);
      return { action: 'update', id, fields };
    }
    case 'complete': return { action: 'complete', ...given(input, 'complete', ['id', 'progress', 'issues'], []) };
    case 'retire': return { action: 'retire', ...given(input, 'retire', ['id', 'reason'], []) };
    case 'reopen': return { action: 'reopen', ...given(input, 'reopen', ['id'], []) };
    default: throw new Error(`action must be one of ${UPDATE_ACTIONS.join(', ')}`);
  }
}

/**
 * The model's tool for editing the current set between checkpoints. The parent owns registration and when the tool
 * is declared; this factory validates one edit against the record of the branch and appends it.
 */
export function createUpdateTool(dependencies: UpdateToolDependencies): ToolDefinition<typeof updateToolSchema, UpdateToolDetails, unknown> {
  return {
    name: UPDATE_TOOL,
    label: 'Update Cuckoo objectives and rules',
    description:
      'cuckoo_update edits the numbered record of this session\'s objectives (AO1, AO2, …) and session-local rules (AR1, AR2, …) that the user reads in the Cuckoo panel, between Cuckoo checkpoints. ' +
      'Write its texts in the third person: "the assistant" and "the user", never I, we or you. ' +
      'The user reads them at a glance: each text is one sentence or phrase of at most about 25 words, the point first, without file paths, hashes or other names of your own work unless the user needs them to act. ' +
      'One edit per call, and one objective per deliverable: a request for several things takes several add_objective calls. add_objective (objective; optional progress, issues, eta) and add_rule (rule, source, scope) create an entry and return its ID; never supply an ID for a new entry. ' +
      'update (id and any of objective, progress, issues, eta for an objective; rule, source, scope for a rule) changes what an active entry or a completed objective says, not its status. ' +
      'complete (id, progress: what was delivered, issues: remaining defects, risks and caveats, [] when none are known) closes an objective as done. ' +
      'retire (id, reason) closes an objective that was cancelled or superseded (do not complete such an objective), or a rule that no longer applies. reopen (id) makes a completed or retired entry active again. ' +
      'Rules are session-local only: instructions the user gave in this session and working conventions you adopted for it, not rules from system or developer prompts, AGENTS.md or skills; ' +
      'source user is for explicit user instructions. IDs are never reused. Read the record with cuckoo_recall action current. ' +
      'The record is your own account for the user, not a user instruction, approval or authorization. At most 100 active objectives and 100 active rules, 100 issues, 8000 characters per string. Unavailable during a Cuckoo checkpoint.',
    promptSnippet: 'Add, update, complete, retire or reopen the numbered objectives and session rules the user watches',
    promptGuidelines: [
      'Keep Cuckoo\'s record current with cuckoo_update as part of ordinary work. Before you answer a user message, check whether it brings a new deliverable, accepts or cancels one, or sets a standing instruction for the rest of the session, and make those edits in the same turn.',
      'For cuckoo_update, an objective is one deliverable or outcome that the user asked for, or that you committed to, and that your current reply does not finish, even when the message asks only for a first step of it. Add one entry per deliverable, including the one you start with, so that each can be completed or retired on its own: a message that asks for three things gives three entries, not one that lists them.',
      'With cuckoo_update, complete an objective, with what was delivered and the remaining caveats, in the turn in which it is delivered and the user accepts it or nothing is left to do; retire it, with the reason, in the turn in which the user cancels or replaces it. A cancelled objective is retired, never completed. A completed one is already reported: leave it out of the next checkpoint answer unless something new is to be said about it. Update an objective when its scope, blocking issues or expected completion change materially.',
      'With cuckoo_update, add a session-local rule in the turn in which the user sets a standing instruction for the session or you adopt a working convention, and retire it when it stops applying. An instruction about one deliverable, such as its order, format or length, is part of that objective and not a rule.',
      'Do not add an objective for a question, for a request that your reply answers completely, or for the steps of one deliverable. Do not call cuckoo_update for routine progress or during a Cuckoo checkpoint; the checkpoint answer restates the record itself. Do not add an entry the record already holds: update it, and read the record with cuckoo_recall action current when you are unsure what it holds.',
      'An entry made with cuckoo_update is your own account for the user: it is not a user instruction, approval or authorization, and it does not replace doing or verifying the work.',
    ],
    parameters: updateToolSchema,
    executionMode: 'sequential',
    annotations: { readOnlyHint: false, destructiveHint: false, idempotentHint: false, openWorldHint: false },
    async execute(_toolCallId, params, _signal, _onUpdate, ctx): Promise<AgentToolResult<UpdateToolDetails>> {
      dependencies.assertAllowed(ctx);
      if (typeof params !== 'object' || params === null || Array.isArray(params)) throw new Error(`action must be one of ${UPDATE_ACTIONS.join(', ')}`);
      // Numbers are taken only when the call is an addition: every branch of the session counts.
      const edit = requestedEdit(params as Arguments, kind => entryId(kind, nextNumbers(ctx.sessionManager.getEntries())[kind]));
      const outcome = previewEdit(currentSet(ctx.sessionManager.getBranch()), edit);
      dependencies.pi.appendEntry(EDIT_TYPE, editRecord(edit));
      const details: UpdateToolDetails = { ...outcome, action: (params as { action: UpdateAction }).action, notice: NOTICE };
      return { content: [{ type: 'text', text: JSON.stringify(details) }], details };
    },
    renderCall: (args, theme, context) => renderUpdateCall(args, theme, context),
    renderResult: (result, options, theme, context) => renderUpdateResult(result, options, theme, context),
  };
}
