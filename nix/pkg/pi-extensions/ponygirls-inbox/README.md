# Inbox

The user's persistent, asynchronous inbox for Pi, per project. It holds three kinds
of items; an agent posts the first two and the user resolves them:

- a **question** (`Q1`, `Q2`, …): something the user decides. It has context,
  options (the most advisable first, the recommended ones marked) and a
  recommendation; the user answers or dismisses it.
- an **operator action** (`OA1`, `OA2`, …): something only the user can do, such
  as a merge, a login, a command outside the agent's reach or a message to another
  team. It has instructions and context; the user reports it done or dismisses it,
  each with an optional note. An action that leaves a file when it ends can name
  that file as its marker: the inbox then closes the item when the file appears.
- an **answer** (`A1`, `A2`, …): the model's answer to a question the user asked,
  with the question as asked, the assistant's text just before it and the chat
  message that asked it. It is `asked` until the model answers, then `unread`; the
  user marks it `viewed` (or unread again), and can set an asked entry aside as
  viewed when no answer is coming; an answer that arrives later makes it unread
  again. Marking it sends the model nothing. It
  is meant for long, busy sessions, where an answer can arrive much later than the
  question and the user may have forgotten what they asked and where.

Any inbox item, including an answer or a closed item, can receive a **follow-up**:
ask a further question or leave a note without changing the item's status. Only
open questions and operator actions can be **blocked** with a reason. Blocked
items stay in Pending.

Posting returns immediately; it does **not** suspend the agent. An open (pending
or blocked) or dismissed item is not approval or a report of completion. The
agent should continue only independent work and say what waits on the item.

The extension was called `ponygirls-decisions` (tool `decisions`, command
`/decisions`) while it held questions only. Stored data kept its names: the
database path, the preference files and the session setting record below still
say `decisions`, and receipts journaled under the earlier tool and message names
keep counting.

## Use

Home Manager loads this extension with the other ponygirls extensions after the
next configuration activation. To try it without activation:

```bash
pi -e ./nix/pkg/pi-extensions/ponygirls-inbox
```

- `/inbox` or **⌃⌥D** opens the project's pending inbox (⌃ = Control, ⌥ = Alt).
- `/inbox Q12`, `/inbox OA3` or `/inbox A7` opens a particular item, including resolved history.
- `/question <text>` asks the model a question whose answer goes into the inbox. It
  creates the answer entry at once (`◌ asked`) and sends the model the user message
  `Inbox question A<n>: <text>`, as a steering message while the agent is busy. The
  model answers with the tool's `respond` action. Refused while automation is off,
  since the model then has no tool to answer with.
- The model also answers a genuine question in an ordinary prompt through `respond`
  (a prompt guideline asks it to; instructions get no entry). The answer is written
  once, in the tool call: the chat shows the call with the question and the answer,
  the inbox keeps it. Outside the terminal interface (print, JSON, RPC) nothing shows
  the call, and the tool's result tells the model to give the answer in its reply too.
- The **📥 K+M · ⌃⌥D** badge separates the pending items of this session (`K`)
  from those of the project's other sessions (`M`) at 120 columns or more, when
  it fits. Narrower terminals show the project total (`📥 N`, or `📥N` in a
  tight slot). The count warns when this session has pending items and is
  muted otherwise. The badge is clickable in fullscreen or regular mode with
  `regularMouse` enabled, and disappears when nothing is pending.
- The inbox frame shows `pending N` / `all N` tabs and the repository name (the
  directory owning the Git common directory, so worktrees show the main repository).
  All kinds share one list. A row shows the id, the status (`? pending` for a
  question, `! pending` for an operator action, `⏸ blocked` for either kind,
  `✓ answered`, `✓ done`, `– dismissed`; for an answer `◌ asked`, `✉ unread`,
  `✓ viewed`) and the question or requested action. The pending tab holds open
  questions and actions and answers that are asked or unread.
  Items originating in the active session carry a `[this session]` marker in
  both tabs and in detail. They appear first in the pending tab, in non-TUI summaries,
  and in ID completions, oldest by creation time first. Items of other sessions
  follow: each kind in the order of its numbers, which is the order in which its
  items were created, and a question and an action placed by their creation times
  (a clock set back between two items of one kind does not reorder them). The all
  tab lists newest first by creation time instead, whatever the session (of items
  created at one instant, the higher id first). **s** cycles its order through
  created ↓, modified ↓, created ↑ and modified ↑, and **/** (also from the pending
  tab) searches it: the typed words, case aside, must all be in what the item says
  (id, title, context, options, recommendation, instructions, answer, note and
  follow-ups). While typing, **⏎** or **↓** returns the keys to the list and keeps
  the search; **esc** clears it, as does **esc** in the list while a search is set. Rows
  show creation and last-modification ages (for example, `2h 30m ago`). Long titles
  are ellipsized to reserve room for both ages; narrow rows place ages below the
  title instead, and below about 55 columns the id, status and session marker leave
  the title little or no room (the preview below the list shows it). Ages refresh
  while the inbox is open, when one of the shown ages changes.
- The preview below the list and the detail view show the item: for a question its
  text, context, options and recommendation; for an operator action its request,
  instructions and context. Both show the current blocker, if any, both ages with
  UTC timestamps at minute precision, the saved answer or note, activity history,
  and the full originating session ID.
  Recommended options carry a ★ and the accent colour. An answer shows the user's
  question, the answer and what the assistant said just before the question.
- On an answer, **v** marks it viewed, or sets an asked one aside (it is saved at once
  and returns to the list; viewing the last waiting item closes the pane), **u** marks a
  viewed answer unread again, and **g** closes the
  inbox and scrolls the chat to the message that asked the question. Scrolling works
  in fullscreen mode only, through this repository's Pi patch `reveal-entry.patch`
  (`ctx.ui.revealEntry`): in regular mode the scrollback belongs to the terminal, and a
  message of another session, of another branch or compacted away is not in the
  rendered chat. The pane then says so and keeps showing the question and what came
  before it.
- An option of a question is chosen where it stands, in the list and in the detail
  view: **1–9** chooses that option (**o** the first), **↑/↓** and the digits move
  the choice, and the question, its context and the recommendation stay on the
  screen. Where the pane is too small for all of it, the chosen option is what is
  brought into view when the choice moves and when a resize changes the room the
  preview has: the preview scrolls to it, and the list gives up lines for it, down
  to the row of the question being answered. **PgUp/PgDn** still scroll the preview
  away from it, and it then stays where it was scrolled until the choice moves or
  the preview's room changes. **^S** saves the chosen option as the
  answer, **e** edits its text first, **esc** discards the choice. A choice made on
  a question that is then changed elsewhere is dropped with a notice; nothing
  was typed, so nothing is lost. A staged confirmation is likewise dropped when
  the item changes elsewhere.
- Free text (an answer, note, follow-up, or blocker reason) is written in a
  multiline editor below the item it belongs to; **PgUp/PgDn** scroll the item
  while the editor is open. Nothing is saved by moving the selection or by Enter.
  Press Escape twice in a row to leave modified text. Opening the same editor for
  the same item restores the draft, even after closing the inbox. Answer and note
  drafts are restored only at the same revision. Follow-up and blocker drafts are
  restored even after a change, retaining the original revision until **^R** adopts
  the latest. Drafts for each editor are separate. **e** on a chosen
  option starts from that option's text, not from a kept draft (**a** resumes the
  draft). Drafts are kept in memory for the current Pi session only. Saving a
  follow-up or blocker clears only that draft. Resolving an item retains its
  follow-up draft and clears its other drafts.
- Saving the final open item as answered or done automatically closes the pane.
  Follow-ups, blocking, unblocking, editing history, and dismissing keep it open.
- **↑/↓** selects; **⏎** expands detail; **PgUp/PgDn** scrolls; **tab** toggles
  pending/all. A question: **a/e** writes or edits an answer, **1–9**/**o** choose
  an option, **d** stages dismissal. An operator action: **x** marks it done and
  **d** dismisses it, each opening the editor for an optional note. **c** adds a
  follow-up on any item. On an open question or action, **b** marks it blocked with
  a required reason (or edits the blocker). **u** stages unblocking, or reopening if
  the question or action is resolved.
  **^S** (Control+S) saves; **esc** goes back, with two presses only for modified
  text. A stale edit keeps its draft; **^R** explicitly adopts the latest revision.
- You can resolve a blocked item directly or unblock it to return it to pending.
  History keeps earlier block reasons and follow-ups. Reopening withdraws the
  previous answer or note; it does not restore an earlier blocker.

Commands also work without custom terminal UI (for example, through RPC):

```text
/inbox answer Q12 Use SQLite; concurrent sessions need atomic ID allocation.
/inbox dismiss Q13
/inbox done OA3 Merged; the pipeline on trunk is green.
/inbox dismiss OA4 Not needed: the export goes to the experiments account.
/inbox reopen Q12
/inbox block OA3 Waiting for the reviewer to approve the rollout window.
/inbox follow-up A7 Does that also apply to quoted empty fields?
/inbox unblock OA3
/inbox viewed A7
/inbox unread A7
```

The note after `done OAn` or `dismiss OAn` is optional. A dismissed question
records no text. `block` and `follow-up` require nonblank text (up to 2,000
characters). `/inbox comment` is an alias for `/inbox follow-up`. `unblock` takes
only the ID.

### Enable or disable automation

Inbox automation is enabled by default. Controls use the same shared settings
code and precedence as `/context-archive`:

```text
/inbox off           # disable for this session
/inbox on            # enable for this session
/inbox inherit       # follow project/global inheritance again
/inbox settings      # shared staged session/project/global dialog
/inbox project on    # trusted project override (also off/inherit)
/inbox default off   # change the global default
/inbox default on
/inbox status        # show effective state, source and defaults path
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
remain accessible even if the store's project binding fails. Applying a
preference does not answer, dismiss, approve or delete any item.

While off, the agent tool is hidden and calls are rejected, the badge is cleared,
no new project indexes or wake-ups are admitted, and automatic inbox
messages are omitted from future provider requests (the stored transcript is not
rewritten). Previously admitted wake-ups cannot be cancelled by this extension;
already-running requests/actions are not revoked. The manual inbox, shortcut and
answer/done/dismiss/reopen and follow-up/block/unblock commands remain available;
items are never deleted.
Re-enabling reconciles outstanding responses once, using the existing receipt rules.

Dismissing a question means “no answer”, not approval; dismissing an operator
action means it was not performed, and gives no leave to reach its effect another
way. Done is the user's report: the agent checks the result where it can be
observed. The model tool can record an explicit chat answer, report, dismissal,
follow-up, or blocker on the user's behalf. It cannot unblock, reopen, or delete an
item.

## Agent tool

The tool is `inbox`. An answer to a question the user asked:

```json
{ "action": "respond", "question": "Why does the badge flicker on resize?", "answer": "The pane asks for a frame before Pi measured the footer…" }
```

`question` is the user's question as they asked it, `answer` the complete answer in
Markdown. The entry is anchored to the latest user message on the branch that holds
the question's text (whitespace and case aside), and keeps the assistant's text before
that message (its last 1,500 characters); where no message holds it, the entry has no
anchor and no such text. A `/question` entry is answered with its id and no question:
`{ "action": "respond", "id": "A7", "answer": "…" }`; it is anchored to the message
`Inbox question A7: …`. An entry is answered once: the same answer again returns it
(a replayed call), another one is refused; an entry the user set aside unanswered still
takes its answer and becomes unread. A new entry is created once per tool call.
Answer entries produce no index lines. Writing the original answer or marking it
viewed or unread does not notify the model; a user follow-up does. `answer`,
`done`, `dismiss` and `block` refuse an answer's id.

A question:

```json
{
  "action": "ask",
  "question": "Should the cache expire after 1 hour or remain until invalidated?",
  "context": "Invalidation is reliable locally, but another session may update the source.",
  "options": ["Expire after 1 hour, and invalidate explicitly as well", "Explicit invalidation only"],
  "recommended": [1],
  "recommendation": "Expiry is a bounded backstop when another session updates the source."
}
```

`options` are listed from the most to the least advisable. `recommended` holds the
numbers of the options the asker recommends, counted from 1; it may be empty or
absent, and it may name several options. `recommendation` says why, or gives the
recommended answer when it is not among the options.

An operator action:

```json
{
  "action": "request",
  "request": "Merge MR !4521 (importer: bounded retries) into trunk",
  "instructions": "1. Open the merge request.\n2. Check that the pipeline is green.\n3. Press Merge.",
  "context": "The assistant may not merge. MR !4522 is stacked on it and stays unopened until it lands."
}
```

`request` says in one sentence what the user is asked to do, `instructions` gives
the exact steps or commands, and `context` says why and what waits on it.

An action whose end leaves a file names that file as its `marker`: an absolute
path without control characters or line separators, of a regular file (a directory
of that name is not the marker).
The case it is made for is the exchange script of a sandboxed session, which
creates its `.done` file when it ends:

```json
{
  "action": "request",
  "request": "Run the exchange script importer-log on the host",
  "instructions": "bash \"/tmp/exchange/user/importer-log.sh\"",
  "context": "The log is outside the sandbox; the diagnosis waits on it.",
  "marker": "/tmp/exchange/user/importer-log.done"
}
```

The requesting session looks for the markers of its own pending actions once a
second. When a marker is there, the inbox closes the item as done, without a note,
and the session receives the notice as for any resolution; an idle session wakes.
The notice says that the inbox closed the item on its marker, that the user
has not reported completion, and that the marker means the action ended, not that it
succeeded. So the one call asks the user and arms the resumption of the session:
no watcher is needed beside it, and neither the user nor the agent closes the item.

- Only the requesting session closes an item on its marker, and only before the
  user blocks, resolves, or reopens it. A follow-up leaves marker automation
  in effect. Once blocked, the action is the user's to close, even after unblocking:
  the file can show that the script ended but not that the blocker cleared.
- While automation is off nothing is closed; enabling it again closes what waited.
- A request whose marker exists already is refused: a marker is a file that the
  action creates. A replayed call still returns the item it made; its receipt
  promises a closing only while the item still awaits its marker.
- In a session with an exchange directory (`SMIND_EXCHANGE_DIR`), a request that
  names a script of that directory and gives no marker is refused, with the marker
  to pass. Such a request without a marker would leave the session without a
  resumption and the item open after the script ran. What is recognised is the
  spelling of the `environment` skill, by one expression and nothing more:
  `<directory>/<name>.sh` anywhere in the request, the instructions or the context,
  with a name of letters, digits and `._@+-`, where the directory is not preceded
  by a letter, a digit or one of `_./~-` (the tail of a longer path such as
  `/var/tmp/exchange/...`) and `.sh` is not followed by a letter, a digit or one
  of `_@+-`, nor by a dot and one of those (`job.sh.bak`). A name with a space, a
  script in a subdirectory or a path through `..` is not recognised, and its
  request is taken as before. The expression reads text, not paths: the same
  characters at the end of a URL, or before `..bak`, are refused too, and the
  refusal says what to pass.
- A closing that fails (a storage fault) is reported as any storage fault is, once,
  and tried again at every poll. The poll that failed still closes the other items
  and delivers what the store gives. Of several closings that fail in one poll the
  first is the one reported; another is reported when it is the first.
- `get` shows `marker` and `closedOnMarker`. The latter is true from the closing
  until the item changes again (a report with a note, a dismissal, a reopening).
- The pane shows such an item as `✓ done` without a note; it does not show the
  marker.

Every action takes its own arguments only: `ask` the question, context, options,
recommended and recommendation; `request` the request, instructions, context and
marker;
`list` status, offset and limit; `get` the id and optional offset; `answer` the id,
revision and answer; `respond` the id, question and answer; `done` and `dismiss` the id, revision and note;
`follow-up` and `block` the id, revision and `comment` text. The tool also accepts the action `comment` as an alias for `follow-up`. A call with any other
declared argument (`options` on a request, `answer` on a request, `options` on a
report) is refused with the actions that argument belongs to, and stores nothing:
no argument is dropped silently. An `ask` without a question and a `request`
without a request are told that first. An argument given as `null` counts as left
out.

Call `inbox` with `action: "list"` to read summaries of all kinds. `status` may be
`pending` (includes blocked, and answers asked or unread), `blocked`, `answered`, `done`, `dismissed`,
`asked`, `unread`, `viewed`, or `all`;
`offset` and `limit` paginate (10 by default, maximum 50) in current-session-first
order. `action: "get", id: "Q12"`, `id: "OA3"` or `id: "A7"` retrieves the item with its current
answer or note, the current `blocker`, and up to five recent `activity` entries
in chronological order. If `nextActivityOffset` is non-null, pass it as `offset`
to `get` for the preceding page. If the item's revision changes between pages,
repeat the read from the latest page.

If the user responds in chat, the agent should read the full item with `get`, then
record the user's explicit response itself:

```json
{ "action": "answer", "id": "Q12", "revision": 1, "answer": "Use SQLite; concurrent sessions need atomic ID allocation." }
```

```json
{ "action": "done", "id": "OA3", "revision": 1, "note": "Merged; the pipeline on trunk is green." }
```

```json
{ "action": "dismiss", "id": "Q13", "revision": 1 }
```

```json
{ "action": "block", "id": "Q12", "revision": 1, "comment": "Awaiting an estimate from the storage team." }
```

```json
{ "action": "follow-up", "id": "OA3", "revision": 1, "comment": "Could the rollout wait until Thursday?" }
```

`follow-up` records the user's discussion text without changing the item's status;
`block` records an explicit blocker on an open question or action. Neither conveys
approval or completion.

Every mutation requires the current `revision` returned by `list`/`get`. `answer`
applies to questions and requires nonempty answer text (at most 16,000 characters).
`done` applies to operator actions. `dismiss` applies to both; with `done` and
with the dismissal of an operator action an optional `note` (at most 16,000
characters) carries what the user said beyond done or no, and a dismissed question
takes no text. Preserve the user's meaning and the item's scope.
Use dismissal only when the user explicitly dismisses the item or makes it
obsolete, never to clear an unresolved blocker for convenience. Ambiguous chat
replies require clarification, not an invented answer, an assumed approval or a
report the user did not give.
Existing answers and notes can be corrected or dismissed at their current revision
when the user explicitly requests it. A stale revision fails without changing the
item: reread and reconcile with the user rather than blindly retrying over a
newer response. These are recording capabilities, not permission for the agent to
make the user's decision or to count an action as performed. Scripted tests do not
establish model compliance with this policy.

Repeated `ask` or `request` calls with the same project/session/tool-call identity
are idempotent. Resolutions use compare-and-swap, not replay deduplication: reusing
a saved revision fails even when the text is unchanged. Separate items
receive separate IDs even if their text matches.
List summaries and full `get` results include the `kind`, the originating
`sessionId` and an `isCurrentSession` flag computed for the active session. The model sees
UUID sessions as `#number`, as in `session_recall`. Raw session and tool-call IDs stay in
the stored record and tool details for delivery and deduplication. Origin
metadata is kept separate from the item's text in model-facing messages; the human
inbox retains its visual `[this session]` badge. The `question` and `request`
arguments are plain text, without IDs/status/origin prefixes. Stored text is never
silently stripped.

The original session receives a visible message automatically when the user
resolves a question or action, changes a blocker, or adds a follow-up to any item.
With automation on, a saved follow-up on an inactive session is picked up on
resume. A discussion update includes up to five recent activity entries. On a
question or action it also shows the unchanged status for a follow-up, or the new
status for a blocker change; it is not a new decision or report. A follow-up on an
answer names the original question and where to read the answer. Responding to a
new question in a follow-up creates a separate answer entry. A resolution includes
the question and answer or the action, its outcome, and the user's note, distinct
from any recent discussion. A report of done
tells the agent to check the result where it can be observed; a dismissal tells it
that the action was not performed and that this is not leave to reach its effect
another way. A busy session receives it at the next
turn boundary: after the current tool batch's results (never between a tool call
and its result), so the next model request in the same run sees it; if the run
would otherwise stop, it continues with the response. Idle sessions wake. A response admitted while a user prompt is being prepared
(for example during asynchronous input handlers, or on resume before the first
prompt) is committed ahead of that prompt and joins its run instead of starting a
competing run that would reject the prompt. Abort clears wake intent but
retains the admitted response in context; dequeuing user input for editing
(`clearQueue`) is not cancellation and keeps the wake. This uses this repository's retained-message API patch, as
well as its editor-border badge patch. Another open session can resolve the item using the same inbox. Other
sessions' items do not automatically wake the current agent. Resuming the
requesting session reconstructs delivery history from the entire raw session
journal, including abandoned branches and compacted entries. Reload, resume,
compaction and tree navigation do not reset receipts. New/forked session IDs have
independent index receipts. A receipt records durable session content, not proof
that a model understood it.

Successful persisted JSON results from `get` (latest page), `answer`, `done`,
`dismiss`, `block`, or `follow-up` also count as full delivery. For answer items
this acknowledges the latest follow-up, if any, independently of read status and
whether the original answer has arrived. Older activity pages, list summaries,
and details-only `ask`/`request` results do not. The latter
matters for an idempotent replay whose stored record may already be resolved.
Nested tool execution without its own persisted result cannot supply a receipt.
Full origin notifications are admitted in batches of at most five; omitted
revisions remain eligible. Stored item state is authoritative; crash-before-persistence
can cause redelivery. The SDK cannot retract an already-admitted notice: a
concurrent full tool read can suppress its duplicate provider-facing body, but
not its stored event or wake intent. Exactly-once delivery is not claimed.

### Compact context

The first automatic index is ID/status only, with no titles, answers or notes. Answer
entries are left out of it and of its changes:

```text
Inbox — same project, index only
Unanswered questions in current session: Q8
Pending operator actions in current session: OA3
Blocked in current session: Q7
Unanswered questions in other sessions: Q1, Q3 (+6 more)
Pending operator actions in other sessions: OA2
Answered in other sessions: Q2, Q4 (+12 more)
Done in other sessions: OA1
Dismissed in other sessions: Q6
```

Empty rows are omitted. Each row shows at most five IDs, with exact overflow.
Current-session items come first in the initial index and subsequent changes,
oldest by creation time first. For other sessions, pending items are
oldest-first and resolutions use latest modification rather than the number.
Subsequent insertions contain only uncommunicated revisions, all of them in one
message. Follow-ups, blocker changes, answer and note edits, reports, dismissals,
and reopenings are explicit; reopening withdraws the previous answer or report.

What a session's first index only counts (`+N more`) is known to the session
from then on: its count says that it exists, `list` shows it, and it is named
when it changes. The receipt of a first index therefore has a second list,
`counted`, beside the items it named (`records`), about 50 bytes an item; it
stays in the journal and is not sent to the model.

After its first index a session is told of every change by name, all of them
in one message, however many: a message follows a change, and none follows
while nothing changes—not even “No changes.” An item the session was not told
of is new, so a burst of new items is shown whole; a long absence gives one
long message, about 55 characters an item. The owner decided both on
24 December 2026: nothing is wrong with showing every burst to the model, and
(inbox Q188 of project `/home/pavel/work/flakes`) all changes go into one
message, however many, instead of five per message over the following runs.

Until 24 December 2026 a first index recorded only the items it named and left
the rest for later messages. A project's closed items, hundreds of them, then
made a message of changes for every run of a session, five at a time, though
nothing had changed: in the 93 main sessions on host bigvm0 that held an index
on that day, at least 535 of 1,334 such messages named no item that had changed
since the session's first index. A session whose first index has a receipt
without `counted`, as every index from before that date has, settles what that
index left unnamed once: its next message names every change of an item the
session was told of and five of the items it was never told of, and counts the
rest of those, new arrivals among them; its receipt has `counted` too. What
arrives after that message is shown whole.

The live badge continues updating independently.
An index receipt is not a receipt of the full item; use `get` for current scoped details.
Only indices matching the active project and recipient session reach the provider;
inherited indices remain in raw history without mislabelling their origin.

A notification is checked against storage **once**: by the first request of
the session that carries it. What that request sent in its place, every later
request of the session sends too:

- the update itself, when it was the item's state then;
- an explicit superseded/withdrawn warning, when the item had moved on (the
  warning names the status and revision of that moment);
- an unavailable warning rather than historical approval, when verification
  failed;
- nothing, when a tool result of the same request showed the item's current
  version in full, or the request carried a later notice of the same item.

Of several notices of one item version only the first counts; the others are
left out of every request.

The outcome is recorded in the session (a `custom` entry
`inbox-notice-outcome`), so a reload keeps it; a fork decides the notices it
inherits itself, with their origin named as another session. What changes
after the check reaches the model as new messages, in order: a new notice for
an item of this session, the index line of the next prompt, the session's own
tool results. An earlier notice is not written again when its item changes:
a change of a message that was sent already makes the provider write its
prompt cache again from that message on. In the main sessions of 6 to 8
December 2026, 14 requests that followed an `inbox` call and 4 that followed
an arriving notice wrote their whole prompt again; checking every notice on
every request, the rule until then, is the probable cause (a journal does not
show what a request sent). The owner chose the single check on 8 December 2026
(inbox Q534 of project ponygirls).

Fail-closed cases are not decided and not recorded, and read the same in every
request: a notice in a session without a binding (failed start), of another
project, without a version, or in a session whose journal holds an outcome
record that cannot be read gets the unavailable warning. Legacy title-summary
messages are omitted from provider requests, without rewriting the transcript.
These edits of a request are made in Pi's `context_with_system` hook, whose
result Pi sends as it is: a `context` handler that returns another message
object makes Pi rebuild the prompt and every tool declaration at the front of
the request, which costs the provider's prompt cache whenever a tool is loaded
or a prompt section changes afterwards.
This does not revoke an already-running action. Answers never expand the
original question's authorization, and a report on an operator action authorizes
nothing beyond it. Explicit reads may repeat data and ordinary
conversation history still replays; deduplication prevents new automatic insertions.

## Questions from another Pi extension

Discovery replies synchronously, including before Inbox's `session_start`.
Request once per session, then call `questions()` after session startup. It
opens the manual inbox on first use even when automation is off.

```js
const replies = [];
pi.events.emit("ponygirls-inbox:questions:v1", {
  cwd: ctx.cwd, sessionId: ctx.sessionManager.getSessionId(),
  accept: api => replies.push(api),
});
if (replies.length !== 1) throw new Error("Expected one Inbox extension");
const [api] = replies;
const questions = api.questions();
if (api.projectFor(ctx.cwd) !== questions.project) throw new Error("Project changed; /reload");
const pending = questions.list().filter(q => q.status === "pending");
```

`projectFor(directory)` resolves a project without opening storage. The same
`questions()` object serves one session binding and project. Its `storageKey`
identifies the database. Use `generation()` to invalidate cached reads, as
changes elsewhere in the database can also advance it. `list()` returns all
project questions. `get("Q1")`, `ask(input)` and `resolve(id, revision, resolution)`
return a [Question](src/store.ts). Supply an `AskInput` with a stable
`sessionId` and `toolCallId` for duplicate detection. Resolve only with
`{ status: "answered", answer: "Yes" }` or `{ status: "dismissed", note: null }`.
Stale revisions fail. Rediscover after reload or a session change.

To ask a replacement question, check for `askIfUnchanged` before dismissing
the original. Older v1 hosts lack it. Give the replacement a new origin by
choosing an unused `toolCallId` for `input.sessionId`. Reuse both on retry.

```js
if (typeof questions.askIfUnchanged !== "function") throw new Error("Update Inbox and reload");
const original = questions.get("Q1");
const closed = questions.resolve(original.id, original.revision, { status: "dismissed", note: null });
const replacement = questions.askIfUnchanged(input, { id: closed.id, revision: closed.revision });
```

Inbox checks the revision in the same transaction that creates the question.
Any change, including a comment, raises `conflict` before allocation. A retry
with the same origin returns the question already created, even if the
original has since changed.

## Persistence and isolation

**SQLite is the default.** With `PI_INBOX_POSTGRES_CONFIG` unset, Pi uses
`<agent-dir>/decisions/questions.sqlite`, normally `~/.pi/agent/decisions/questions.sqlite`.
`PI_CODING_AGENT_DIR` selects another Pi home. There are no PostgreSQL connections in this mode.

**PostgreSQL is opt-in.** Set `PI_INBOX_POSTGRES_CONFIG` to the absolute path of a JSON file before starting Pi, or use the [Home Manager module](../../../../reins/modules.md). The inbox and Reins bridge in that Pi use the same backend. The backend selection is independent of whether the Reins bridge is enabled. No connection setting belongs in project files or session settings. Example:

```json
{
  "version": 1,
  "host": "127.0.0.1",
  "port": 5432,
  "database": "pi_inbox",
  "user": "pi_operator",
  "passwordFile": "/run/user/1000/pi-inbox.password",
  "caFile": null
}
```

Provision an empty UTF-8 PostgreSQL 18 database and an unprivileged database owner **per operator**. Do not reuse the Reins account database, share the inbox role between people or point it at unrelated machines whose canonical project paths collide. Pi initializes the private `pi_inbox` schema on first use. Protect its contents and backups like the local inbox. Only literal loopback (`127.0.0.1`, `::1`) allows a null CA. Otherwise supply an absolute CA bundle path for verified TLS. The password file must be a private regular file owned by the operator, mode `0600` or tighter, no symlinks, with one password and at most one final newline. The packaged extension includes the locked `pg` driver. The worker does not use ambient `PG*` settings.

Switching backends selects another inbox; it does **not** copy, merge or delete decisions. Stop Pi and close remote views before switching. Item numbers can coincide; review the item in the selected store before acting. Delivery receipts distinguish PostgreSQL databases from one another and from SQLite. Reins does not acquire inbox credentials and cannot read a project without a live, enabled bridge. Use the same backend in all Pi processes that should share a given inbox. For backups use PostgreSQL tools on PostgreSQL, not the SQLite instructions below.

The synchronous store API uses a dedicated PostgreSQL worker connection per open store. A slow or unreachable database can pause Pi for up to four seconds per operation. An unavailable or malformed configuration is an error, never a request to switch to SQLite. After correcting a connection failure, run `/reload` to reconnect; the inbox will not start a new handshake on every poll. After a lost commit response, check the current item before trying again; writes are not replayed.

The canonical Git common directory defines a project: checkout subdirectories,
symlinks, and linked worktrees share its two sequences, Q1, Q2, … for questions
and OA1, OA2, … for operator actions. Outside Git, the
canonical working directory is the project. Answers have a third sequence, A1, A2, ….
Different repositories are isolated.
Moving a repository to a different canonical path creates a different identity.
IDs are never reused after dismissal or reopening. Items are external to
session branches: forks and `/new` do not roll back the project's inbox. The saved
`sessionId` is the session that originally posted the item, not the session that later
resolved or reopened it. Resuming that session restores its `[this session]`
markers; a new or forked session does not inherit them.

Creation timestamps are retained permanently. Every successful save updates the
modification timestamp and revision, including follow-ups and blocker changes.
Reads, duplicate posts, and rejected stale writes change neither.

In SQLite, questions live in the tables of the first schema (`projects`, `decisions`). What
came later is added to that schema in place, without a new schema version: a
column of recommended options, a second sequence per project, the table
`operator_actions` and its two marker columns, the table `answers` and a third
sequence column. The earlier code names its columns
and tables, so sessions that still run it keep reading and writing what they know
in the same file; they do not see operator actions or recommendation marks until
they are restarted, and a question they ask recommends nothing. A session that
runs the code from before the markers requests and resolves actions as before; an
action it requests has no marker, and it closes none on a marker. Tests run the
earlier store beside the current one on one file, and the current one on a file
from before the markers. Discussion adds an activity column to each item table.
Follow-ups use the existing `comment` activity encoding. Earlier extensions
still read and resolve items, but a blocked item appears pending to them and they
do not read activity on answers; reload those Pi sessions to see this activity
and apply the new delivery rules.

Concurrent writes allocate IDs atomically. Changes compare the item's
revision, so a stale editor cannot silently overwrite someone else's response.
Storage failures are visible; there is no in-memory fallback, reset, or automatic
data deletion. Polling starts with the session, stops at shutdown/reload, and
refreshes other sessions' changes approximately once a second. While automation is enabled, a storage failure retains the last badge instead of
claiming the inbox is empty. Disabling still clears it even during a storage outage.

A poll, a frame or a key press that finds nothing changed reads neither the
items nor the session journal. The store reports a generation (SQLite's
`data_version` for other connections' commits and a counter for its own, or a PostgreSQL
metadata counter committed in the same transaction), and the project's items are read again only after it moved. The journal is read
whole once per session, then only its new entries. A poll also asks the file
system for each marker that a pending action of this session waits for: one status
call each, and usually there is none. The badge is repainted when
its counts change. The list draws at most the eight rows it can show, whatever the
tab holds. With the inbox open, a poll asks for a frame only when a stored item,
a failure to load, or the text of an age changed that the last frame wrote: the
ages of the listed rows and of the item shown, also while that part of the item is
scrolled out of view (at most one frame a minute for it). A key bound to nothing
asks for none. A frame reads the clock once, so the ages it shows are the
ages the next poll compares with. After a resize the pane asks for one frame drawn
for its new height (Pi draws the frame it asks for itself from the output of the
frame before). A list of both kinds is read inside one read transaction, so it is
a state that existed.

The SQLite database and its immediate directory are private to the Unix user. Questions,
requests, context, answers, notes and discussion remain plaintext local data and appear in
relevant session transcripts. Do not put credentials in them. Back up the database with
SQLite's backup facility, or close Pi sessions before copying it (including any
SQLite journal/WAL sidecars).

## Validation

```bash
nix build .#checks.x86_64-linux.ponygirls-inbox
```

The check typechecks against the pinned Pi API and runs storage contracts,
concurrency/project-identity tests, component interaction tests, extension
wiring checks, and real Pi SDK tests with a scripted, network-free provider.
The scripted provider verifies tool/message lifecycle, not model judgement.
Terminal journeys must additionally be exercised through a real PTY; component
and SDK tests alone are not evidence of rendered interactive behavior.
