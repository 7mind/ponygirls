# @ponygirls/pi-settings

Shared preference storage helpers and typed scoped-settings controller. This package
does not render a UI, infer consent, select models, or own extension lifecycle effects.

## Scoped controller

`ScopedSettingsSnapshot<V>` carries **unmerged** defaults, managed, global, project
and session layers, project trust, and exact mutation targets. Resolution is
session → trusted project → global → managed → default. Origins describe the
actual supplying layer, not a materialized effective value.

`ScopedSettingsController<V>` owns field validation, independent per-scope drafts,
set/inherit operations, editor/apply admission and reload/target checks.
`{ key, op: 'set', value: null }` is distinct from `{ key, op: 'inherit' }` for a
field whose domain permits null. Callers must not use null as a generic reset marker.

A field may name where its value is stored in a scope when that is not the scope's
own target (`targets`, optional, per scope). It is display only: the row of the
field carries it for the selected scope (`target`), and drafts, Apply and the
target checks keep using the snapshot's `targets`.

A field may be closed in a scope (`closed`, optional, per scope: one sentence that
says why). The controller then stages nothing for the field in that scope, neither
a value nor inheritance, and opens no editor for it; the row carries the sentence
for the selected scope (`closed`). The field is still resolved and shown, and it is
open in every scope it does not name. A field without the member is open everywhere.
A draft that was staged before its field closed is kept and not previewed: the row
shows the saved value, and Apply still submits the draft to the adapter.

The structural controller port is rendered by `@ponygirls/pi-ui`. Its
`beginEdit()`/`beginApply()` actions run outside the pane. Disposing the controller
invalidates callbacks; asynchronous results cannot revive a disposed interaction.

Domain adapters own codecs, legacy migrations, authoritative persistence, current
target/trust checks and lifecycle effects. Recheck cancellation and target identity
**after** dependency callbacks and immediately before mutation. Generic controller
checks cannot replace this boundary. A failed or cancelled Apply does not prove
rollback; a domain operation may have persisted a prefix.

Approval is not a setting. Historian disclosure grants, Cuckoo task consent and
transfer confirmation remain domain operations outside generic checkbox logic.

## Writes from parallel sessions

`withFileLock(path, work)` serializes a synchronous read, change and replacement
of one file on the same host. Take it when saving, not when opening a dialog.
Read the current file **inside** the lock, apply only the requested changes,
validate and write before returning. `writeJsonPreferences` alone replaces a
whole file atomically; it cannot merge changes. A later save to the same field
wins. Session-only changes need no shared file lock.

SQLite holds an exclusive transaction on an empty `.<filename>.lock.sqlite`
beside the file, never on the file that gets renamed. The lock ends on return,
exception or process exit. The empty file stays; do not remove or commit it.
A writer waits up to five seconds. The lock covers cooperating writers only:
restart sessions using an older build before editing shared state concurrently.

## Boolean extensions

`SharedScopedToggleConfiguration` supplies the same layering and native session
records for simple boolean preferences. `FileTogglePreferenceStore` reads legacy
full v1 and writes sparse v2 overrides; `FileProjectTogglePreferenceStore` uses
sparse v1. Existing full read/write callers remain supported. The SDK project
configuration directory is explicitly injected rather than imported at runtime.

## Reading the session journal

pi's `getEntries()` copies the whole journal on every call, and a long session
holds tens of thousands of entries. Code that runs on a timer or before every
model request must not scan it each time. `JournalTail.advance(journalOf(ctx.sessionManager))`
returns the entries appended since its previous call and `restarted: true` when
earlier state must be discarded (another session, a journal loaded again, or one
that does not continue the one read). It copies the journal only after it grew.
What tells an unchanged journal without a copy is the manager, the header object
of the journal it holds, the session id and the number of entries: a journal is
append-only, so its count moves exactly when entries were added, and pi keeps
that count (`getEntryCount()`, which `journalOf` requires and pi's extension
types leave out). The leaf is not such a signal: tree navigation moves it back
to an earlier entry while the entries added in between stay in the journal.
Each append still costs one copy per reader; pi has no call for "the entries
after the Nth".

`SessionSettingReader` keeps one setting type current this way and returns or
throws what `sessionSetting` over the whole journal would;
`SharedScopedToggleConfiguration.read` uses it, so a toggle can be read on every
poll. Entries are returned once: a reader that can fail on an entry keeps that
failure itself.

`SessionMemo.read(journalOf(ctx.sessionManager), also, compute)` is for a value a
status shows of the journal or of the branch, such as a sum over every entry or
pi's context usage (`getBranch()` and pi's `getContextUsage()` copy the branch
too). It computes the value once for each state of the session: again after an
append, a navigation (the leaf moves while the count stays), another journal, or
another `also`, which is what else the value depends on, such as the selected
model. A failure is kept like a value.

Tests include pure resolver/controller contracts and the same toggle behavior
against in-memory stores and real filesystem/native-session adapters.
