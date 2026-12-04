# Decisions

A persistent, asynchronous question inbox for Pi. Asking records a question and
returns immediately; it does **not** open a modal or suspend the agent. Unanswered
questions are not permission to choose an answer. The agent should continue only
independent work and explain what remains dependent on the decision.

## Use

Home Manager loads this extension with the other ponygirls extensions after the
next configuration activation. To try it without activation:

```bash
pi -e ./nix/pkg/pi-extensions/ponygirls-decisions
```

- `/decisions` or **⌃⌥D** opens the project's pending inbox (⌃ = Control, ⌥ = Alt).
- `/decisions Q12` opens a particular question, including answered history.
- The **📥 K+M · ⌃⌥D** badge separates unanswered questions from this session
  (`K`) and the project's other sessions (`M`) at 120 columns or more, when
  it fits. Narrower terminals show the project total (`📥 N`, or `📥N` in a
  tight slot). The count warns when this session has pending questions and is
  muted otherwise. The badge is clickable in fullscreen or regular mode with
  `regularMouse` enabled, and disappears when nothing is pending.
- The inbox frame shows `pending N` / `all` tabs and the repository name (the
  directory owning the Git common directory, so worktrees show the main repository).
  Questions originating in the active session carry a `[this session]` marker in
  both tabs and in detail. They appear first in both tabs, in non-TUI summaries,
  and in question-ID completions, oldest by creation time first. Ties and questions
  from other sessions follow ascending question number. Rows show creation and
  last-modification ages (for example, `2h 30m ago`); the preview and detail show
  both ages alongside UTC timestamps at minute precision. Long questions are
  ellipsized to reserve room for both ages; narrow rows place ages below the
  question instead. Ages refresh while the inbox is open. Detail also shows the full originating
  session ID.
- The inbox supports keyboard navigation, Markdown context and recommendations,
  suggested answers, and a multiline free-form answer editor. Answers are saved
  explicitly, never by merely moving the selection. Press Escape twice in a row
  to leave a modified multiline answer. Editing the same question at the same
  revision restores the draft, even after closing the inbox. Drafts are kept in
  memory for the current Pi session only; saving clears the draft for that
  question.
  Saving the final pending answer automatically closes the pane. Editing history
  or dismissing a question keeps it open.
- **↑/↓** selects; **⏎** expands detail; **PgUp/PgDn** scrolls; **tab** toggles
  pending/history. **a/e** edits an answer, **o** or **1–9** stages an option,
  **d** stages dismissal, **u** stages reopening. **^S** (Control+S) saves;
  **esc** goes back, with two presses only for a modified multiline answer.
  A stale edit keeps its draft; **^R** explicitly adopts the latest revision.
- History retains answered and dismissed questions. Answers can be revised;
  reopening withdraws the previous answer and makes the question pending again.

Commands also work without custom terminal UI (for example, through RPC):

```text
/decisions answer Q12 Use SQLite; concurrent sessions need atomic ID allocation.
/decisions dismiss Q13
/decisions reopen Q12
```

### Enable or disable automation

Decisions automation is enabled by default. Controls use the same shared settings
code and precedence as `/context-archive`:

```text
/decisions off           # disable for this session
/decisions on            # enable for this session
/decisions inherit       # follow project/global inheritance again
/decisions settings      # shared staged session/project/global dialog
/decisions project on    # trusted project override (also off/inherit)
/decisions default off   # change the global default
/decisions default on
/decisions status        # show effective state, source and defaults path
```

Session overrides survive reload/resume and apply across branches of that session.
Pi does not persist a new session until its first conversation message; toggles in
an otherwise empty or `--no-session` session are not durable across process exit.
New sessions and forks with a different session ID inherit project/global values.
Precedence is session → trusted project → global → builtin ON. Project preferences
live in `<cwd>/.pi/decisions.json` (sparse v1); untrusted project files are ignored
and cannot be edited through these controls. Global preferences live in
`<agent-dir>/decisions.json` (legacy v1 readable, sparse v2 writes), independently
of archive settings. Inheriting sessions observe changes on the next request or settings poll
(approximately one second). Explicit session overrides take precedence. Corrupt
settings visibly disable automation rather than silently selecting a default.

The dialog stages each scope independently: Tab switches scope, Space toggles,
`r` inherits, Ctrl-S applies that scope, and Esc cancels unsaved drafts. Settings
remain accessible even if the question-store project binding fails. Applying a
preference does not answer, dismiss, approve or delete any question.

While off, the agent tool is hidden and calls are rejected, the badge is cleared,
no new project summaries or answer wake-ups are admitted, and automatic decisions
messages are omitted from future provider requests (the stored transcript is not
rewritten). Previously admitted wake-ups cannot be cancelled by this extension;
already-running requests/actions are not revoked. The manual inbox, shortcut and
answer/dismiss/reopen commands remain available; questions are never deleted.
Re-enabling reconciles outstanding answers once, using the existing receipt rules.

Dismissing means “no answer”, not approval. The model tool can record an explicit
chat answer or dismissal on the user's behalf. It cannot reopen, delete, or
rewrite a question.

## Agent tool

```json
{
  "action": "ask",
  "question": "Should the cache expire after 1 hour or remain until invalidated?",
  "context": "Invalidation is reliable locally, but another session may update the source.",
  "options": ["Expire after 1 hour", "Explicit invalidation only"],
  "recommendation": "Use expiry as a bounded backstop; retain explicit invalidation."
}
```

Call `decisions` with `action: "list"` to read pending summaries. `status` may be
`pending`, `answered`, `dismissed`, or `all`; `offset` and `limit` paginate (10 by
default, maximum 50) after applying the same current-session-first order as the
inbox. `action: "get", id: "Q12"` retrieves full context and the current answer.

If the user prefers to answer in chat, the agent should read the full question
with `get`, then record the user's explicit answer or dismissal itself:

```json
{ "action": "answer", "id": "Q12", "revision": 1, "answer": "Use SQLite; concurrent sessions need atomic ID allocation." }
```

```json
{ "action": "dismiss", "id": "Q13", "revision": 1 }
```

Both mutations require the current `revision` returned by `list`/`get`; `answer`
also requires nonempty answer text (at most 16,000 characters), while `dismiss`
does not accept answer text. Preserve the user's meaning and the question's scope.
Use dismissal only when the user explicitly dismisses the question or makes it
obsolete, never to clear an unresolved blocker for convenience. Ambiguous chat
replies require clarification, not an invented answer or assumed approval.
Existing answers can be corrected or dismissed at their current revision when
the user explicitly requests it. A stale revision fails without changing the
question: reread and reconcile with the user rather than blindly retrying over a
newer response. These are recording capabilities, not permission for the agent to
make the user's decision. Scripted tests do not establish model compliance with
this policy.

Repeated `ask` calls with the same project/session/tool-call identity are
idempotent. Resolutions use compare-and-swap, not replay deduplication: reusing a
saved revision fails even when the answer text is unchanged. Separate questions
receive separate IDs even if their text matches.
List summaries and full `get` results include the originating `sessionId` and an
`isCurrentSession` flag computed for the active session. Origin metadata is kept
separate from question text in model-facing messages; the human inbox retains its
visual `[this session]` badge. The `question` argument is plain question text,
without IDs/status/origin prefixes. Stored question text is never silently stripped.

An open requesting session receives a visible answer message automatically,
including the exact question and answer. A busy session receives it at the next
turn boundary: after the current tool batch's results (never between a tool call
and its result), so the next model request in the same run sees it; if the run
would otherwise stop, it continues with the answer. Idle sessions wake. An answer admitted while a user prompt is being prepared
(for example during asynchronous input handlers, or on resume before the first
prompt) is committed ahead of that prompt and joins its run instead of starting a
competing run that would reject the prompt. Abort clears wake intent but
retains the admitted answer in context; dequeuing user input for editing
(`clearQueue`) is not cancellation and keeps the wake. This uses this repository's retained-message API patch, as
well as its editor-border badge patch. Another open session can answer using the same inbox. Other
sessions' questions do not automatically wake the current agent. Resuming the
requesting session reconstructs delivery history from the entire raw session
journal, including abandoned branches and compacted entries. Reload, resume,
compaction and tree navigation do not reset receipts. New/forked session IDs have
independent index receipts. A receipt records durable session content, not proof
that a model understood it.

Successful persisted full JSON results from `get`/`answer`/`dismiss` also count as
full delivery. List summaries and details-only `ask` results do not. The latter
matters for an idempotent ask replay whose stored record may already be answered.
Nested tool execution without its own persisted result cannot supply a receipt.
Full origin notifications are admitted in batches of at most five; omitted
revisions remain eligible. Question state is authoritative; crash-before-persistence
can cause redelivery. The SDK cannot retract an already-admitted notice: a
concurrent full tool read can suppress its duplicate provider-facing body, but
not its stored event or wake intent. Exactly-once delivery is not claimed.

### Compact context

The first automatic index is ID/status only, with no question titles or answers:

```text
Decision inbox — same project, index only
Unanswered in current session: Q8
Unanswered in other sessions: Q1, Q3 (+6 more)
Answered in other sessions: Q2, Q4 (+12 more)
Dismissed in other sessions: Q6
```

Empty rows are omitted. Each row shows at most five IDs, with exact overflow.
Current-session questions come first in the initial index and subsequent changes,
oldest by creation time first. For other sessions, unanswered questions are
oldest-first and resolutions use latest modification rather than question number.
Subsequent insertions contain only uncommunicated revisions, at most five per
message. Answer edits, dismissals and reopenings are
explicit; reopening withdraws the previous answer. Omitted records are never
marked delivered, so later runs can drain overflow. Unchanged state adds no new
message—not even “No changes.” The live badge continues updating independently.
An index receipt is not a full-answer receipt; use `get` for current scoped details.
Only indices matching the active project and recipient session reach the provider;
inherited indices remain in raw history without mislabelling their origin.

Notification snapshots are checked against storage on every model request.
Only one historical notice per question is projected; stale notices become an
explicit superseded/withdrawn warning, not another copy of the latest answer.
A full current tool result suppresses redundant notification bodies. Legacy
title-summary messages are omitted from future provider requests, without
rewriting the transcript. If verification fails, including failed session
binding, the request sees an unavailable warning rather than historical approval.
This does not revoke an already-running action. Answers never expand the
original question's authorization. Explicit reads may repeat data and ordinary
conversation history still replays; deduplication prevents new automatic insertions.

## Persistence and isolation

Storage is `<agent-dir>/decisions/questions.sqlite`, normally
`~/.pi/agent/decisions/questions.sqlite`; `PI_CODING_AGENT_DIR` selects another Pi
home. Node 24's built-in SQLite is used, with no npm runtime dependency.

The canonical Git common directory defines a project: checkout subdirectories,
symlinks, and linked worktrees share one sequence, Q1, Q2, …. Outside Git, the
canonical working directory is the project. Different repositories are isolated.
Moving a repository to a different canonical path creates a different identity.
IDs are never reused after dismissal or reopening. Questions are external to
session branches: forks and `/new` do not roll back project decisions. The saved
`sessionId` is the session that originally asked, not the session that later
answered or reopened it. Resuming that session restores its `[this session]`
markers; a new or forked session does not inherit them.

Creation timestamps are retained permanently. Every successful save (answer,
answer edit, dismissal, reopening, or same-value save) updates the modification
timestamp; reads, duplicate asks and rejected stale writes do not. Existing
questions already have these timestamps; no database migration is required.

Concurrent writes allocate IDs atomically. Answer changes compare the question
revision, so a stale editor cannot silently overwrite someone else's answer.
Storage failures are visible; there is no in-memory fallback, reset, or automatic
data deletion. Polling starts with the session, stops at shutdown/reload, and
refreshes other sessions' changes approximately once a second. While automation is enabled, a storage failure retains the last badge instead of
claiming the inbox is empty. Disabling still clears it even during a storage outage.

A poll, a frame or a key press that finds nothing changed reads neither the
questions nor the session journal. The store reports a generation (SQLite's
`data_version` for other connections' commits, a counter for its own), and the
project's questions are read again only after it moved. The journal is read
whole once per session, then only its new entries. The badge is repainted when
its counts change, and the list draws only the rows it shows.

The database and its immediate directory are private to the Unix user. Questions,
context, and answers remain plaintext local data and appear in relevant session
transcripts. Do not put credentials in questions. Back up the database with
SQLite's backup facility, or close Pi sessions before copying it (including any
SQLite journal/WAL sidecars).

## Validation

```bash
nix build .#checks.x86_64-linux.ponygirls-decisions
```

The check typechecks against the pinned Pi API and runs storage contracts,
concurrency/project-identity tests, component interaction tests, extension
wiring checks, and real Pi SDK tests with a scripted, network-free provider.
The scripted provider verifies tool/message lifecycle, not model judgement.
Terminal journeys must additionally be exercised through a real PTY; component
and SDK tests alone are not evidence of rendered interactive behavior.
