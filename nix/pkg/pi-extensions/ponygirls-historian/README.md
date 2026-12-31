# Historian

An opt-in, evidence-linked project lab notebook for pinned Pi 1.8.0 / Node 24+.
A tool-less worker interprets significant research, experiments, deployments,
blockers and discoveries from the governing session and its descendants.
Mechanical activity is omitted unless needed for reproduction. These are model
interpretations, not verified current state or a complete transcript backup.
A person reads the journal in a pane; the session's model reads it with the tool
[`historian_recall`](#historian_recall-the-journal-for-the-sessions-model).

## Enablement and disclosure

**Default OFF, no extension-level model default, no model fallback.** Load after
`ponygirls-subagents` for descendant coverage. Home Manager supplies the managed
model below; otherwise select an authenticated model explicitly:

```text
/historian model PROVIDER MODEL THINKING
/historian on
/historian status
/historian journal
/historian off
```

Enabling is a setting and the whole decision: capture runs while Historian is
effectively on (the session setting, then the trusted project's, then the global
one) and a worker model is configured. Nothing else is asked or stored. While it
is on, the provider of the configured model receives eligible sanitized evidence
from this session family, plus recent published episodes of the shared project
journal. It does not receive other roots' raw histories. Redaction is best
effort, not universal secret detection. Do not enable for data that may not be
sent to the selected provider. A changed model, in any scope or as the managed
default, is used from the next attempt. Thinking is explicit:
`off|minimal|low|medium|high|xhigh`.

Reading is a second disclosure, and it does not depend on capture. While Historian
is on, and also while it is off in a project whose journal has an episode, the
session's own model is offered the tool `historian_recall`. What the tool answers
(titles, claims, and where their evidence came from) is a tool result of the
session, so it reaches the provider of the session's model, which need not be the
worker's.

Searching by meaning is a third. On a host whose settings name an embedding service
(`programs.pi.search.embedding`), a `find` of the mode `hybrid` sends titles and
claims of the project's journal, each handed over while its revision was the
episode's latest, and the model's queries, to that service, also while capture is
off. It sends no evidence text, and no other action or mode sends anything.

Controls mirror `/context-archive`:

| Command | Effect |
| --- | --- |
| `settings` | Stage session/trusted-project/global configuration in the shared dialog |
| `on`, `off` | Override this root session, across branches/reloads |
| `inherit` | Remove the local enablement override |
| `default on`, `default off` | Change global defaults; local overrides still win |
| `default model PROVIDER MODEL THINKING` | Set global model selection |
| `model inherit` | Inherit project/global model selection |
| `default model inherit` | Clear writable global selection; inherit managed model, if any |
| `[default] focus TEXT`, `focus inherit` | Configure/inherit the journal objective focus |
| `status`, `journal` | Read status or the journal without inference |

Bare `/historian` remains a status view. In `settings`, Tab selects scope, Space
stages a switch (capture, Chronicle upload), `e` edits a complete model/focus, `r`
stages inheritance, Ctrl-S applies that scope, and Esc discards unsaved drafts. Managed model and journal root
are read-only metadata. Apply writes what is staged for that scope and asks nothing.
ON is refused while it would have no model (`Configure a Historian model before
enabling`, for a project `… before requesting project ON`); the draft stays. Beside
the capture switch the dialog notes what keeps a switched-on capture from running:
`needs a model`, or `not running yet (runtime off by … setting)` while the applied
configuration is off. Native session writes can leave a prefix if a later append
fails; errors do not claim rollback.

The fourth row, `Chronicle upload`, is the switch for summary uploads (see
[Chronicle summary uploads](#chronicle-summary-uploads)), settable in each tab like
the capture switch. Its description names the host of the destination, or says that
none is configured and that `/historian chronicle configure URL TOKEN_FILE` sets
one. Beside a switch that is effectively on without a complete destination the
dialog notes `needs a destination`. With the row selected, the global tab names
`historian-chronicle.json` as the file its value is saved to. An Apply saves in a
fixed order: the capture settings, then the upload switch of the tab, then, for ON
in the session or project tab, the fingerprint of the token. In the project tab the
capture settings and the switch are one write of the project file, at the location
that was read, confirmed and locked when the Apply began; a location that no longer
matches is refused. In the global tab the switch and the fingerprint are one write.
If a later step fails, the error says what was saved before it.

Project preferences live at `<cwd>/.pi/historian.json`, independently of the shared
journal identity, and are set in the `settings` dialog. Only the file of a trusted
project counts. Beside the capture settings it can hold the upload switch, an
optional boolean `upload`; builds before this field refuse a file that has it
(unknown field). A project that is ON there is on for every session in it that has
no session enablement override, also after a restart; a session's own model or
focus does not switch it off.

Capture never reaches back. It starts at a fresh boundary when Historian is switched
on, after an interval in which it was off, after a configuration that could not be
read, after a project lost and regained trust, and after every other change of the
effective configuration. What was said before the boundary is not captured; already
captured pending evidence is retained. The upload switch is no part of that
configuration: switching it in any scope starts no boundary, adds no coverage notice
and leaves a running attempt running. A write of the project file that leaves
enablement, model and focus as they apply to the session starts none either.

The textual commands write the same settings as the dialog. Settings remain
independent of task goals, verification, and other extensions' permissions.

Command arguments autocomplete subcommands, defaults, available providers/models,
and thinking levels. Focus remains free text (with session `inherit` completion).
In the TUI, `/historian`, `/historian status`, `/historian journal` and a badge
click open one pane with two tabs: `Status`, what the Historian does for the
session, and `Journal`, what it recorded for the project. `/historian journal`
(`j` in `/pony`) opens it on `Journal`, the others on `Status`; `tab`,
`shift+tab` or a click on a tab shows the other one. `esc` or `q` closes.

```text
── Historian   Status   Journal  ──────────────────────── off · global ──
  State      off (global setting) · not capturing this session
  Model      openai-codex/gpt-6.1-sol · medium
  Project    ~/work/flakes/ponygirls
  Journal    ~/.pi/agent/historian/projects/4be1c0a9…/journal.md

  Activity   idle · nothing pending · no commits this run
  Chronicle  upload on → chronicle.example · idle · nothing pending
  Attempts   none this session
─────────────────────────────────────────────────────────────────────────
↑↓ scroll  d details  tab journal  esc close
```

The title's right side reads `on`/`off` and the scope that decides it, or
`attention` when there is an error; an enabled Historian without a model is one.
Zero counters read as words; a non-zero counter carries its number
(`2 pending`, `1 failed in a row`). An error is its own row, first in its
group, and absent otherwise. Paths are home-relative, the project hash is
shortened, a repository is named by its directory rather than its `.git`
directory, and the Chronicle destination is shown as its host, followed by what
decides the upload switch when that is not the global scope: `session setting`,
`project setting`, or `default` while no scope sets it
(`upload on → chronicle.example · project setting`). `d` switches to
the complete status text (full paths and identifiers, setting origins, every
counter, the latest attempt receipts, coverage notices and the standing
explanations) and back. The `Status` tab is the state at the time the pane was
opened. Outside the TUI the complete text is the notification of `status`: a
client of RPC mode receives it, and print mode, where Pi shows no notification
of an extension, shows nothing.

The `Journal` tab lists the episodes of the project's journal by their latest
revision, the newest first, and shows the latest revision of the selected one
under the list:

```text
── Historian   Status   Journal  ───────────────────────────────────────────────── on · session ──
  EPISODE                                               STATUS        KIND           REV  WHEN
▌ Export of the Lark index times out                    ongoing       investigation    3  3m ago
  Chunk size 16 passes the F-22 fixture                 succeeded     experiment       1  15m ago
  Rollout of the KESTREL gateway waits for a registry…  blocked       deployment       2  1h 6m ago
──────────────────────────────────────────────────────────────────────────────────────────────────
  Export of the Lark index times out
  episode 1 of 3 · investigation · 3 revisions

  Revision 3 · ongoing · 3m ago · this session

  observation (observed)
  ./lark-export --chunk 62 --sample "lilac" ended with "deadline exceeded" after 600 s; the same
  command with --chunk 16 finished in 41 s.

  2 earlier revisions (⏎ read)
──────────────────────────────────────────────────────────────────────────────────────────────────
↑↓ select  ⏎ read  s this session  tab status  esc close
```

- **The list.** `↑`/`↓` (or `k`/`j`), Page Up/Page Down, Home/End, the wheel and
  a click select an episode. `s` narrows the list to the episodes that this
  session wrote a revision of, and back. A column that does not fit is dropped
  whole and named in the footer (`hidden at this width: KIND, REV`); the title
  gives way last. A terminal too short for both has the list alone.
- **One episode.** `⏎` or a double click reads the selected episode: every
  revision, the newest first, each claim under its section and basis; a revision
  whose title was another says `titled then: …`. There the arrows, Page Up/Page
  Down, Home/End and the wheel scroll, `←`/`→` read the neighbours in the order of
  the list, and `esc` goes back to the list. `e` shows the time of each revision
  in full and, under each claim, where its evidence came from: time, actor and
  session, as `historian_recall` gives them, never the evidence itself.
- **It follows the journal.** Once a second an open `Journal` tab looks whether
  the journal gained a revision, of this session or another, and whether the
  ages moved on; only then is it drawn again, with the selection on its episode.
  An episode that is being read stays as it was opened.
- **It reads and writes nothing else.** The tab reads the journal that the
  session has open and creates none: a project without a journal says so. A
  journal or an episode that cannot be read is said in its place, with the
  reason, and read again a second later. A revision with a value that this build
  does not know (a status of a later build) is refused, not drawn as something
  else.
- **A model's text is drawn as text.** In titles, claims, actors and sessions,
  control characters (an escape sequence, a control that reorders text) are
  drawn as visible escapes such as `\u{1b}`.

The Markdown file that the `Journal` fact names stays the complete projection:
every revision, the oldest first, with the entry ID, the digest and the coverage
notes of each piece of evidence. Outside the TUI the notification of
`/historian journal` is the newest 20 episodes, a line each, and the path of
that file, to a client of RPC mode; print mode shows nothing.

A global ON requires a global model, managed or writable; a session ON requires an
effective one. A fork gets a new session identity and does not inherit the session
settings of its parent. OFF is not a
project-wide switch: another enabled root can keep publishing to the project.
Defaults mutations serialize with capture/admission and canonical commits. A
contending settings operation waits up to five seconds for the current short
transaction, then rereads/revalidates under the lock. Exhaustion reports the
settings scope and timeout; it does not claim the setting changed. Actual session
ownership remains fail-fast and exclusive.

The `📜` badge shows enablement, `📜 writing` active work, `📜 !` a fault. Click the badge or
use `status` to distinguish backlog, provider drain,
projection errors and coverage; `d` in that pane lists the coverage notices. A failed attempt is a fault until an
attempt is validated: the activity reads the failures in a row and when the next attempt is due
(`3 failed in a row · next attempt in 8m`). A session that waits while another session of the project uploads shows
no fault. No silent provider fallback occurs.

## Chronicle summary uploads

Summary upload is a separate switch, **default OFF**, with the scopes of the capture
settings: the session's value decides, else the trusted project's, else the global
one, else it is off. `/historian on` does not switch upload on, and switching upload
on does not enable capture. The `settings` dialog shows it as its fourth row,
`Chronicle upload`, in each tab; the commands below switch the global scope. The
destination and the fingerprint of its token are global in every case: a session or
a project chooses whether to upload, never where to.

```text
/historian chronicle configure URL ABSOLUTE_TOKEN_FILE
/historian chronicle settings
/historian chronicle on
/historian chronicle status
/historian chronicle off
/historian chronicle retry
```

`configure` stores a disabled destination, with an installation namespace generated
by the command and no token fingerprint. It accepts an HTTPS origin or full
`/api/ingest` URL; HTTP is allowed only for loopback. URL credentials, queries and
fragments are rejected. The bearer must be in a private runtime file at an absolute
path outside `/nix/store`; never put the bearer in a command, URL or Nix expression.
`chronicle settings` edits only the global upload settings: the destination, the
global switch and a retry. `on`, like `Enable uploads` there, switches the global
scope on and asks nothing. Switching upload on in any scope, also in the `settings`
dialog, first reads the private bearer file and, once the switch itself is saved,
stores its SHA-256 `tokenHash` fingerprint in the global upload file; the global
switch itself changes only when the global scope is the one switched. Without a
complete destination, or with a token file that cannot be read, nothing is saved in
any scope and the error names which of the two it is. An ON that fails to save its
switch stores no fingerprint; if only the fingerprint cannot be stored, the scope
is on without a binding (`upload-binding-required`) until it is switched on again.
OFF and inherit read no token file. The fingerprint
identifies the credential of the destination and binds queued summaries to it. It is
not the secret bearer; the bearer itself is never written to the preferences file.
`chronicle status` and the status text name the scope that decides
(`Chronicle upload: ON (project setting; new commits only)`), or `default` while
no scope sets the switch (`Chronicle upload: OFF (default; new commits only)`).

Upload covers only **episode revisions that a session commits while its upload switch
is effectively on**, across active and future project journals. There is no journal scanner, historical
backfill or upload of revisions committed while upload was OFF or its settings were unavailable. Invalid upload settings are reported visibly; local summaries still publish without enqueueing or spending inference retries. The canonical
commit and durable enqueue share the short authorization transaction; they use the
stored credential pin without opening the bearer file. Missing or rotated
credentials therefore do not prevent local summary publication. A switch that is
effectively on while the global file holds no fingerprint (the destination was
reconfigured after a session or project was switched on) queues nothing: the
revision is published locally and the upload error is `upload-binding-required`
until upload is switched on again in some scope.

The delivery pump runs only while Pi is active, without model inference.
The sessions of a project share one journal and one upload queue, and one of them delivers at a time: a session that
finds another one delivering sends nothing in that pass and reports nothing. A session delivers only while its own
effective switch is on: what one session queued stays queued while no running session of the project has upload on.
`upload-binding-required` is read from the settings each time the status or the badge is shown (on for the session,
no complete binding), so it appears and ends when another session reconfigures or binds the destination, before
this session's next pass. Every other upload error of a session describes its last pass: it ends when upload is OFF for that session, when nothing is left to deliver for the configured binding or when unreadable
upload settings can be read again, while a queued summary keeps the error of its last delivery. A change of upload
settings ends a delivery in flight only when, read afresh, upload is off for the session or the binding is another
than the one the request was started with; a change that a narrower scope shadows (`chronicle off` under a session
that is on) leaves the request running. A delivery that
the session aborted (OFF, a changed destination) leaves it neither an error nor a wait when it settles. Unreadable upload
settings, and a Historian configuration that cannot be read for the session's or the project's switch, are
`upload-settings-unavailable`, a failing journal store is `upload-storage-unavailable`, and an uploader
lock that cannot be taken for another reason than its holder is `uploader-lock-unavailable`.
`/historian off` stops new local capture/publication, but already queued
summaries can still drain while Chronicle upload is ON. `/historian chronicle off`
switches the global scope off, which pauses upload for every session that no
session or project switch decides, and retains pending items. It cannot retract a request
already admitted or data already accepted by Chronicle.

Chronicle and Historian must both support compact Baboon UEBA. `/api/ingest` accepts
one `IngestRequest` and returns one `IngestReceipt` (`application/x-baboon-ueba`);
there is no JSON fallback. The SQLite outbox keeps its original JSON representation.
A retry converts the prepared request at send time, preserving its UUID, revision,
summary, JSONL content and digests even if it was queued before the upgrade.

Each queued payload has a stable UUID and at most three automatic delivery
attempts, durably counted across reloads. Pending items remain bound to the endpoint,
namespace and bearer fingerprint. OFF, a destination change or a different
bearer fingerprint pauses incompatible pending work rather than silently rerouting
it. Each network attempt reopens the current token-file path and checks the pin;
moving the same credential file does not change its binding. After a token rotation,
switch upload on again, with `chronicle on` or in any tab of the dialog: it stores the new fingerprint; old pending items are not reassigned to the new credential.
A changed credential/destination starts an isolated wire source namespace, even for
the same Chronicle owner, because an Ingest-only bearer cannot establish owner
continuity. Earlier streams remain separate archived sources; there is no automatic
merge or backfill. `retry` retries the same binding and exact payload; it sends no
old work somewhere else; while upload is OFF for the session it is refused as `upload-off`, and while it is on
without a stored fingerprint as `upload-binding-required`. Permanent rejections and oversized
payloads stop visibly; other episodes continue. Status counts refer to the current
configured bearer binding, including while OFF; pending other bindings are reported
separately. Status does not open the credential file.

Payloads contain summary text, summary/provenance metadata and evidence references,
**never raw evidence bodies**. Summary redaction is best effort, not a guarantee
that summaries contain no secrets. Chronicle's configured providers and ACL/sharing
rules apply after ingestion. Review the destination and its downstream disclosure
policy before enabling.

The destination, its fingerprint and the global switch live only in
`<agentDir>/historian-chronicle.json`. Version 1 requires `endpoint`, `tokenFile`,
`collectorNamespace` and `tokenHash` (null until upload is switched on in some scope);
`enabled`, the global switch, is a boolean or absent. Absent means that the global
scope does not set it (the dialog's inherit), so every file written before the
switch could be left out stays valid; builds before that refuse a file without it.
A session's switch is a `historian.upload` record in its journal, a project's the
`upload` field of its file. Reconfiguring the destination (`configure`,
or `Configure destination` in `chronicle settings`) switches the global scope off and
clears the stored fingerprint, also when uploads were on before: upload must be
switched on again in some scope.
Settings whose global switch is not on may be incomplete; nonempty
values still must be valid. A global ON requires a complete destination and lowercase
SHA-256 pin. Namespaces must be nonblank Unicode scalar text of at most 256 UTF-16
code units. Reading settings never creates files, generates a namespace, opens a
bearer file or contacts a server. A malformed file fails closed; it does not fall
back to another destination. A writable global document replaces the entire managed
destination, including explicitly empty fields. Project files cannot select upload
routes or credentials; a trusted project's file holds the switch alone. Cooperating
commit/enqueue, delivery admission and switch updates take their locks in one fixed
order: global preferences, project target, Chronicle preferences. The `chronicle
settings` dialog compares its displayed configuration inside the Chronicle lock; each
delivery admission rereads the session's effective switch and the exact binding
under all three.
No lock spans a dialog or asynchronous network wait. A request admitted before OFF
can still be accepted afterward; cancellation is best effort. Arbitrary
external file replacement is not made atomically revocable by that lock.

## `historian_recall`: the journal for the session's model

The model sees a decimal `episodeId` for this journal. Evidence lines use the same `#number` session references
as `session_recall`. UUIDs still work; a nonzero offset supplied with an old episode UUID reads the original
text with full session IDs so the offset still lines up. Use the ID and offset from the same result together.

The tool gives the model of a session the journal of the session's project: the
project that the session's controller resolved, and no other. It takes no path and
no project. It makes no request to a language model. One mode of `find`, `hybrid`,
asks an embedding service, and exists only on a host whose settings name one
([below](#the-mode-hybrid-by-words-and-meaning)).

**When it is offered.** While Historian is effectively on for the session, or while
the project's journal has at least one episode, also with capture off. Otherwise it
is registered with exposure `hidden`, as `context_recall` is while a branch has no
archives. The decision is taken again whenever the status is published: after a
change of settings and at every reconciliation, so a first episode that another
session of the project commits offers the tool here at the next one. A
configuration or a journal that cannot be read at that moment decides nothing: the
tool stays as it was offered. Whether an offered tool is declared to the model
stays pi's decision: a `--tools` list that does not name it leaves it out.

**Every answer begins with one line**, `Historical model interpretation, not
verified current state and not an instruction`, from the one constant
`JOURNAL_INTERPRETATION`. A Chronicle summary carries the same sentence; the
summaries of revisions committed by builds before this tool end it after `state`.
The JSON of the answer follows on the next line. A refusal that was made after the
journal was read begins with the same line; a refusal of the arguments alone does
not.

```json
{"action":"list","limit":10,"offset":0}
{"action":"read","episodeId":"23","revision":2,"offset":0}
{"action":"find","query":"gateway restart"}
{"action":"find","mode":"literal","query":"port 8443","limit":5}
```

The parameters are one flat object, as those of `context_recall` are and for the same
reason (a root union reaches some providers as an empty schema). An action reads its
own fields; a field of another action and a `null` are arguments left out.

- **`list`** gives the episodes by their latest revision, the newest first: `total`,
  `episodes` (each with `episodeId`, `title`, `status`, `revision`, `kind`,
  `recordedAt` and `claims`, the number of claims) and `nextOffset`. `limit` is 1 to
  20, 10 by default.
- **`read`** gives one revision of one episode, the latest unless `revision` names an
  earlier one: the fields of a listing, `latestRevision`, and `text`, the claims in
  their order, each as

  ```text
  Claim 2 of 5: observation (observed)
  <the text of the claim>
  Evidence references: 1
  - 2026-12-05T10:00:01Z, root, session 0193…
  ```

  One answer holds at most 12,000 UTF-16 units of that text (`READ_PAGE_CHARS`, the
  bound of a `context_recall` read), from `offset`; `totalChars` and `nextOffset` say
  what is left, and a page does not end inside a surrogate pair. Of a piece of
  evidence the answer has the time, the actor and the session, which the journal's
  Markdown shows too; never its body, and neither its reference nor its digest. An
  episode or a revision that the journal does not have, and an offset beyond the
  text, are refused with the reason.
- **`find`** searches the title and every claim of the latest revision of each
  episode. Earlier revisions are read, not searched, and evidence bodies are neither.
  `mode: "words"`, the default, finds the texts that hold every word of the query, in
  any case and order; `HTTPServer` also counts as `http` and `server`; there is no
  stemming and no search by meaning. `mode: "literal"` finds the texts that contain
  the query exactly, case-sensitive; an empty literal is in every text. In both
  modes the hits are in the journal's order: the episode revised last first, its
  title before its claims. Nothing is ranked, so the pages of a `find` join whatever
  the index holds at each call. A hit has `episodeId`, `title`, `status`,
  `revision` and `matched`: `title`, or `claim` with the claim's number, `section`,
  `basis`, an `excerpt` and `readOffset`, the `offset` at which `read` begins with
  that claim. The excerpt is up to 120 UTF-16 units before and after the place where
  the literal begins, or where the first word begins that the query asks for (also a
  part of a longer run of letters, as `Server` in `HTTPServer`). `total` counts the
  texts that match; `limit` and `offset` page as in `list`. An offset beyond the last
  hit, a word query without a letter or digit and the engine's other refusals are
  errors of the call, with the reason: an empty first page means that nothing
  matches.

### The mode `hybrid`: by words and meaning

```json
{"action":"find","mode":"hybrid","query":"why the web server had to be started again"}
```

`find` with `mode: "hybrid"` ranks the titles and claims of the latest revisions by
the engine's join of two rankings: one of the passages that hold every word of the
query, and one by meaning, from the vectors of an embedding service. For a question
written as a sentence, which no passage holds word for word, it is the ranking by
meaning; for a few words that one title or claim holds it is close to `words`,
which stays the mode to use when the words are known. **It can miss**: on real tool output a
ranking by meaning put the answering document on the first page of ten for 46 of
100 questions asked in other words, and for 15 of the 24 whose document was prose
(`docs/drafts/20261205-1815-local-search-engine/semantic-check-results.md`); it was
not measured on a journal. An absence is confirmed with `words` or `literal`, never
with this mode.

- **When it exists.** When the host's settings for the search engine name an
  embedding service: `search-defaults.json` in Pi's agent directory, which Home
  Manager writes from `programs.pi.search.embedding`. The extension reads the file
  once a session, with the engine's reader, after the Historian of the session has
  started (nothing of the Historian waits for it), and makes no request then.
  With a service, the tool's description gains two sentences and the text of `mode`
  the word `hybrid`. Without the file the tool is as it is described above, and
  `mode: "hybrid"` is refused with the reason that no embedding service is
  configured. A faulty file is no service: the refusal is the same, and the status
  line of the index ends with `Search by meaning: no embedding service (…)` and the
  reader's reason. There is no setting, switch or command for the mode. The `Status`
  tab of the pane says how it stands in the session (the fact `Hybrid`, below).
- **The fact `Hybrid` of the `Status` tab.** `/historian` shows it last, after
  `Attempts`, once the session has read the host's settings. It is display only: it
  shows what the session already holds, and opening the pane on that tab reads no
  file, asks no service and changes nothing. It reads `unavailable · no embedding service is
  configured (programs.pi.search.embedding)`, or `unavailable · the search settings
  are refused: …` with the reader's reason; `available · <host> · not used in this
  session`; `available · <host> · the last find was ranked`, with `· N passages
  pending` and `· N episodes unindexed` where N is above 0; `available · <host> ·
  the last find was refused (…)`; or `failed · … · refused until the next session`.
  The last also stands where the text index failed in the session (`failed · the
  search index failed in this session (…) · …`), since the mode needs that index.
  Between the opening of the engine's half and the end of the first find it reads
  `available · <host> · opened`. `<host>` is the host name of the service's
  address, kept from the session's one reading of the settings; nothing else of the
  service's configuration is shown, neither its key file nor the rest of its
  address. A pane that shows a fault of the Historian shows that fault alone.
- **What is sent, and where.** To the service the settings name, and nowhere else:
  titles and claims of this project's journal, a claim longer than a chunk of the
  index in its chunks, and the queries of the mode. No evidence text. A text is
  handed to the engine only while the journal has its revision as the episode's
  latest: it is taken from the journal when the engine asks for it, by the key and
  the digest of its document. The engine keeps the one text it was handed last and
  sends it again only for a document that the index still holds under the same
  digest. So a request can carry a text of a revision that the journal has moved on
  from only until the index is brought up to date with the revision that replaced
  it, and only that one text; its vector belongs to the replaced document and goes
  with it. No passage of a superseded revision is returned: the journal is read
  again after the ranking.
- **Embedding happens inside a `find` of this mode and nowhere else.** Such a call
  brings the text index up to date as every `find` does (the same bound), then gives
  the engine steps, then asks for the page. A step makes at most one request to the
  service (the service's manifest, or the texts of at most 16 chunks) and may keep
  the process busy for 100 ms (`STEP_WORK_MILLISECONDS`); between two steps the
  session gets a turn of the event loop. No step begins once the call has spent
  2 s on them (`HYBRID_BUDGET_MILLISECONDS`, by the clock that is passed in), when
  the engine has nothing left to embed, or while the engine waits after a failed
  request. The first call of a session opens the engine's semantic half; its graph
  over the stored vectors is built again by the steps of each session, while the
  vectors themselves stay in the index's directory. No handler of the extension, no
  timer, no other action and no other mode opens that half or starts a step: a
  session that never asks in this mode pays nothing but the reading of the settings
  file. Two calls of one session run one after the other.
- **The answer** has `hits`, best first, `pending`, `unindexed` and `nextOffset`. A
  hit is a ranked passage as a hit of the other modes: `episodeId`, `title`,
  `status`, `revision` and `matched`, with the claim's number, `section`, `basis`,
  `readOffset` and an `excerpt`, which is the beginning of the passage, up to 240
  UTF-16 units. A passage is a title, a claim, or a chunk of a claim that is longer
  than a chunk, so a long claim can stand in two hits. The engine ranks within the
  best 100 of each of its rankings: a page beyond them, and an offset beyond what is
  ranked, are refused with the engine's reason, as is a query without a letter or
  digit.
- **`pending` and `unindexed` say what took no part.** `pending` is the engine's
  count of passages that could not be ranked by meaning (no vector yet, or the graph
  of this session does not hold it yet; a text that the service's bounds refuse stays
  so), plus the ranked passages of this page that were dropped because the journal
  gained a revision of their episode while the query was out. `unindexed` is the
  number of episodes, of the journal as it is when the call ends, whose latest
  revision took no part at all: the text index did not hold it when the engine was
  asked, because it was not indexed yet or was committed while the call ran. Unlike
  in the two other modes, these episodes are left out, not read from the journal.
  While either is above 0 the ranking is partial and may change between calls; a
  later call indexes and embeds more. A journal without an episode is answered with
  an empty first page, without the index and the engine; what the engine refuses of
  a query or of a page is refused there too.
- **When its half fails**, the Historian and the rest of the tool are as before:
  `list`, `read`, `words` and `literal` do not use it. A call is refused with the
  reason, never answered in another mode or by words alone because the service
  failed. Three failures of the service leave the mode in use: it could not be
  asked for its manifest, the query could not be embedded, or a request for the
  journal's texts failed. After the last one every call is refused (`the embedding
  service failed a request for the journal's texts (…)`) until the engine has asked
  again with success, which it does after its own wait: 2 s after the first
  failure, doubled up to 5 minutes; nothing here asks in a loop. Anything else ends
  the mode for the
  session: the engine's opening throws (the USearch addon cannot be loaded), a step
  or the question throws, or the service answers under another identity than the
  one the index was bound to (a hold). The half is closed, no further request is
  made, and every later call of the mode is refused with that reason until the next
  session. The text index failing refuses the mode too. The reason stands once in
  the status line of the index: `Search by meaning: the last find was refused (…)`
  or `Search by meaning: failed (…); mode hybrid is refused until the next session.`
- **When the session ends**, and when the model's call is cancelled, a request that
  is out is aborted, and nothing of what it answers afterwards is stored or used.
- **Limits.** The budget bounds the beginning of steps, not a request that is out:
  a call lasts at most the budget, one request for texts and the request for the
  query beyond it, each bounded by the deadline of the service's configuration (30 s
  by default). No lock or transaction of the journal, and none of the index, is held
  while a request is out. The ranking of a page is the engine's and is not held to
  the journal's text as the answers of the two other modes are; what is shown of a
  hit is read from the journal. The vectors lie in the index's directory beside the
  journal, as private as the index.

### The search index

`find` uses the text index of `@ponygirls/pi-search` (SQLite with a trigram table and
a word table), in the directory `search/` beside `journal.sqlite`. The journal is the
source of truth: the tool reads it through the connection that the session's
controller has open, writes nothing to it, and neither opens nor creates one (a
journal that the session could not open is a refusal with that reason). The index
is derived, stores no text but which words and trigrams each text has, and can be
deleted at any time. The engine creates the directory with mode 0700 and refuses
one that its group or others can enter.

- **Documents.** One for the title and one for each claim of an episode's latest
  revision. The key names the episode and the claim's position (`title <episode>`,
  `claim <position> <episode>`); the digest of all of them names the revision
  (`1:<revision>`, where 1 is the number of this scheme).
- **Up to date at every `find`.** A `find` reads the latest revisions from the
  journal and asks the index for the digest of every document it holds, in one
  statement (`SearchIndex.digests`); from that it says of each episode whether the
  index holds that revision:
  whether the title's document and every claim's are there under the revision's
  digest. An episode it does not hold so, also one that a writer left half-way, is
  put: its
  documents replaced and those of claims the new revision does not have removed, in
  one transaction an episode. The sessions of a project share the directory; what one
  put, another finds held, and none keeps a memory of its own of what the index
  holds. A document of the index never goes back to an earlier revision: an episode
  that the index holds under a later revision than the call read from the journal is
  left as it is, and that call reads the episode from the journal and counts it in
  `unindexed` (the tool as it first landed wrote the earlier revision over the later
  one and counted 0; the hits are the same). One `find` puts at most 64 episodes (`MAX_EPISODES_INDEXED_A_CALL`) and
  puts no further episode once it has spent 100 ms on this
  (`INDEXING_BUDGET_MILLISECONDS`, read before each episode it is to put from a
  clock that is passed in), the newest episodes first. The episodes that the index
  holds cost neither a question nor a look at the clock, so a call reaches the ones
  it does not hold however many it holds, and the index of a journal of any size
  becomes whole: after as many calls as its episodes divided by 64, where a call's
  time suffices for 64 (the tool as it first landed asked a digest for every text
  before it reached an episode to put, and above about 3,650 episodes never did).
  The 100 ms are of the putting. Reading all digests, twice in such a call, and
  reading the texts that are not indexed yet come on top: a filling call took 62 ms
  at 1,700 synthetic episodes and 275 ms at 17,000. An episode that the call read as
  not held is asked about again, before its transaction and inside it. Only an
  episode that the call itself put counts among its 64: not one that another session
  put meanwhile, and not one that the index holds under a later revision.
- **An answer never depends on how much the index holds.** The question to the index
  and the check of which episodes it holds are one read transaction of the index, so a
  session that replaces an episode's documents meanwhile cannot change an answer.
  Every episode that the index does not hold at that moment is read from the journal
  in that call: a literal by `indexOf`, words by the engine's word rule over the
  whole text. `unindexed` counts those episodes. In both modes the index only names
  the texts that can match: each of them is read from the journal and held to the
  literal or to the word rule there, so no answer rests on the index alone, and its
  ranking is not used: a word search asks for the keys of the documents that hold
  the words, all of them in one statement (`SearchIndex.wordKeys`). The question is a read transaction of the engine
  (`SearchIndex.read`), which takes no write lock: two sessions of a project that
  search at one moment do not wait for each other.
- **A claim longer than a chunk of the index** (2,048 bytes of UTF-8; a claim can
  have 8,000 characters) is not asked of it in a word search: the engine finds
  chunks, each by its own words, and would miss a claim whose words stand in two of
  them. Such a claim is read from the journal at every word search, like an episode
  that is not indexed.
- **Cost.** No handler of the session touches the index, and neither do `list` and
  `read`: the first `find` of a session opens it, and the session's end closes it. A
  session that never calls `find` pays nothing for the index. Deciding whether the
  tool is offered asks the open journal whether it has an episode, one statement at
  each publication of the status, and reads the configuration once more only while
  it has none. Each `find` reads every latest revision from the journal and all
  digests of the index. A `find` that finds every latest revision held reads them
  once and answers its question in that same read. One that finds a revision not
  held reads them once more, in the read transaction of its question, after its
  puts, whether or not it could put anything: what is to be put must be known
  before the puts, a write is refused inside a read, and which revisions are held
  must be read with the question. The second reading took 60 to 70 ms of a filling
  call's 275 ms at 17,000 synthetic episodes. Either `find` asks the index one
  question, and a digest by itself only for the episodes it is about to put. Its time grows in proportion to the journal and to the texts that the
  index names, each of which is read: on synthetic episodes of the shape of a real
  journal a search for a word that 73% of the texts hold took 19 ms at 1,700 episodes
  and about 230 ms at 17,000 (`scripts/experiments/local-search/journal-find-scaling.mjs`;
  the tool as it first landed read the ranking in pages of a hundred and took time
  with the square of the journal). Reading the journal itself
  (`JournalStore.latest`) is not in these times and grows with it too.
- **When it fails.** A failure of the index (no space, no permission, a damaged file,
  a directory that is not private, another session that kept this one from writing
  for more than the engine's five seconds) is kept by the search and reaches neither the
  Historian nor the session: capture, the worker, the upload, the panes, `list` and
  `read` do not use the index, and `find` reads the whole journal from then on, with
  the same answers. The last line of the status text (`/historian status`, behind `d`
  in the pane) names the failure: `Recall search index: failed (…)`. The index is not
  opened again in that session and is never removed by the extension.
- **Limits.** The order of the hits moves only with the journal: a revision
  committed between two pages brings its episode to the front. The engine has no
  stemming, takes a text of a script without spaces as one word from punctuation to
  punctuation (the literal mode finds a term inside it), and folds a capital sigma
  by its surroundings. An evidence record whose time,
  actor or session is not text as the Historian writes it refuses `read`, and a
  `find` that hits a claim of that revision, with a reason that holds nothing of the
  record.

## Home Manager defaults

Home Manager defaults to `openai-codex/gpt-6.1-sol` with `medium` effort. It does
not enable Historian. Explicit configuration or overrides:

```nix
programs.pi.historian = {
  journalRoot = "/home/alice/.local/state/pi/historian";
  model = {
    provider = "openai-codex";
    id = "gpt-6.1-sol";
    thinking = "medium";
  };
};
```

The journal root defaults to null (`<agentDir>/historian`). Set
`programs.pi.historian.model = null;` to opt out of the managed model default.
A configured root must be absolute; a model requires all three nonempty/validated
fields. Home Manager writes `historian-defaults.json` whenever either effective
option is non-null, never the mutable `historian.json`. No credentials are
stored in these options. Model precedence is session override → trusted project
override → writable global override → managed default → unconfigured. Enablement/focus changes do not pin an
inherited model. A changed managed model is used by every scope that inherits it,
from the next attempt and at a fresh capture boundary.

The optional Chronicle destination is independent of the model and journal root:

```nix
programs.pi.historian.chronicle = {
  endpoint = "https://chronicle.example";
  tokenFile = "/run/user/1000/chronicle-token";
  collectorNamespace = "historian-alice-workstation";
};
```

It defaults to null. When non-null, all three fields are required. Supply a stable
namespace across rebuilds; Home Manager never generates one. Home Manager writes
only `{ version = 1; endpoint; tokenFile; collectorNamespace; }` to the separate
`historian-chronicle-defaults.json`, never mutable `historian-chronicle.json`,
`enabled`, `tokenHash` or bearer contents. Managed defaults alone always remain OFF.
Runtime global settings fully override them; capture/model changes
do not alter upload settings. Provision the private bearer file separately and
make it available at that runtime path inside any sandbox.

The root is the parent of `projects/<identity>/`. It is read when constructing a
session controller (restart/reload to change it). Existing journals and pending
evidence are **not migrated**. Keep it outside repositories and explicitly bind a
custom location read-write in a sandbox. Stable session ownership remains under
`<agentDir>/historian/projects/<identity>/` across root changes; a custom journal
also has its own lease. An undrained old request blocks a replacement controller,
even when its requested storage root differs.

## Scope, recovery and storage

Canonical Git common directories identify projects, so linked worktrees share a
journal; independent clones do not. Outside Git, canonical cwd is the identity.
Default storage is outside the repository:

```text
<agentDir>/historian.json                    # writable preferences
<agentDir>/historian-defaults.json           # optional managed capture defaults
<agentDir>/historian-chronicle.json          # private upload destination, fingerprint, global switch
<agentDir>/historian-chronicle-defaults.json # optional managed upload destination; never ON
<agentDir>/historian/projects/<sha256-project-identity>/journal.sqlite
<agentDir>/historian/projects/<sha256-project-identity>/journal.md
<agentDir>/historian/projects/<sha256-project-identity>/search/   # the text index of historian_recall; derived
```

Global v1 files remain readable without a migration write. Global mutations write
sparse v2: absent enabled/model/focus fields inherit, and the store keeps the
enablement generation. Files of earlier builds carry an `approvedModel` field: its
value is not read, and every write sets it to null, because those builds refuse a
file without it. Session journals of earlier builds hold `historian.consent` and
`historian.project-consent` records: they are no setting, whatever they contain.
Legacy model `null` still means inheritance; the
shared dialog uses an explicit inherit operation, not a generic null sentinel.
Project v1 stores sparse settings (enablement, model, focus, the upload switch) plus
UUID revision/enablement-generation tokens and rejects every other field. Cooperating
mutation and capture/commit paths acquire locks in fixed global → canonical
project-target → Chronicle-preferences order, including across agent directories.
No lock spans a dialog, feed read or provider inference. Arbitrary external file
replacement is not made atomically revocable by those locks.

Directories are private, database/projection files are mode 0600. SQLite is
canonical; Markdown is a recoverable projection, not an editable source of truth.
A SQLite lease excludes a second publisher for the same root, including across
OS processes. Process death releases the lease. Different roots publish under
transactions and optimistic episode revisions; no publication transaction spans
inference. Shared journal context contains only the latest 12 episode revisions.

Concurrent sessions on one host share the SQLite journal in write-ahead logging
(WAL) mode. Keep the journal on a local filesystem with its `-wal` and `-shm`
sidecars. The integrity check and Markdown rendering read snapshots without
holding the writer lock. After writing a temporary file, a session replaces
`journal.md` only if no session has invalidated or published the projection since
that snapshot. Otherwise it discards the temporary file; any outstanding change
remains due at the next reconciliation. Markdown can lag during sustained writes.
SQLite still serializes writers and reports contention that outlasts the
five-second wait. The separate session lease remains exclusive and fail-fast.

There is **no historical backfill**. Enablement, a changed or unreadable configuration,
new attachments and late source availability establish discard boundaries. Captured
pending evidence survives OFF, cancellation and restart; raw offline/disabled/preactivation history
is not captured later. OFF fences new canonical revisions, requests
cancellation and preserves existing journal entries. It cannot retract a provider
request already admitted. Admission precedes asynchronous SDK/authentication work:
a request admitted while ON can first reach the provider after global OFF succeeds.
This is a capture/admission/publication fence, not an atomic network-submission
revocation or provider-side erasure guarantee. A provider that has not drained
retains ownership and blocks overlapping retries. Projection recovery can run while OFF without
another model request. Global changes are observed at reconciliation boundaries.

Reconciliation runs every 10 seconds, ON or OFF. The session's settings and the
entries to capture are read from what was appended to the journal since the
previous read (`SessionSettingsReader`, `JournalEntries`), with the result of a
scan of the whole journal: a reconciliation over an unchanged journal copies none
of it.

Restored native histories retain predecessor identity but exclude their entire
reconstructed prefix, measured after SDK migration and confirmed mailbox replay.
Unknown replay outcomes fail the reload before source publication/new task
dispatch. Reloads without checkpoints also exclude confirmed mailbox reconstruction.
If replayed notes exist only in SDK memory and no finalized native file establishes
the boundary, reload fails with `RECOVERY_OWNER_UNCONFIRMED` before new inference;
accepted notes remain retained, but that task does not run. The pinned SDK does
not expose a public setup-only flush operation; guessing a zero-byte boundary
would disclose the replay when the next user message materializes the file.
Original sources are read independently. First deliveries queued while
a child was unloaded can also fall within this excluded prefix: their recipient
history is omitted, even if sender-side evidence exists. This is an explicit
coverage limitation, not implicit permission to disclose reconstructed history.

## Attempts and output validation

`status` separates the current streak of failed attempts in a row (`Activity`) from durable
per-session admission totals in the selected journal (`Attempts`); its details list
the latest ten attempt receipts. Receipts retain attempt/batch
identity, a context digest, provider/model/effort, objective version, audit times,
monotonic duration, safe outcome/category, and available numeric response/usage
metrics. They do not retain rejected response/error bodies or duplicate raw evidence.
Receipt metadata remains for the journal's lifetime. Schema-1/2 journals upgrade to
schema 3 without inventing historical attempt counts or upload eligibility. A persisted
journal UUID and durable summary outbox preserve source identities and exact pending request bytes.

The `d` (Details) view of `/historian status` also lists the ten most recent answers that
the contract refused, in the project journal, across sessions, newest completion first.
Each entry names the first rule that the answer broke and the line of the answer, for example
`invalid-evidence-reference at line 7`. Only the rule and the number of the line are kept,
not the line, provider error text, or the failed response. When the tail fills, older
rule/line pairs are removed without deleting their attempt receipts. Successes do not evict
these details; older receipts recorded without them cannot be reconstructed, and receipts of
objective v2 keep the path into its JSON that they were recorded with. The tail stays local to
the SQLite journal and is not included in the Markdown, worker context, or Chronicle uploads.

- Counts are controller **admissions**, not wire requests; prerequisite failures
  can submit nothing, and SDK/provider retries can occur within one admission.
- `validated` means output passed validation, **not that publication succeeded**.
  A commit receipt links its attempt when publication occurs.
- `recovered` counts failed attempts with a later validated response for that same
  batch, not necessarily a published revision. Success does not erase failures.
- A new lease holder marks abandoned `running` attempts `interrupted`: outcome,
  elapsed duration and usage remain unknown. Cancellation/deadline is not drain.
- Usage is SDK-reported telemetry, not an independent measurement of actual usage.

The answer is read as [the contract with the model](#the-contract-with-the-model) says. A
provider rejection never switches model or transport as a fallback.

The worker sets no output limit of its own. A response is sized as for every other Pi request: by the model's own
maximum, within what the context window leaves after the input. A batch whose estimated input leaves less than 8,192
tokens of the context window (or less than the model's own maximum, when that is smaller) is refused as
`context-capacity` before any request. A response that the provider ends at
its output limit fails as `output-truncated`. The answer (text, and any block that is not reasoning) is bounded by
48,000 characters while it streams and at completion; exceeding that cancels the request as `output-limit`. Reasoning
is not bounded by characters. A request that takes longer than 600 seconds is cancelled as `deadline`.

The pinned Codex adapter does **not** send an output limit on the wire. For it the
600-second deadline and the answer's character bound are the operative safeguards.

A batch holds at most 48 events. An attempt that fails as `output-truncated`, `output-limit` or
`context-capacity` on a batch of more than one event did not fit: the next attempt follows at once with at most half
as many events. That failure has its receipt and the status line `Batch limit: K of 48 events (an answer did not fit)`;
it is not counted in the streak, sets no error and is not notified. Every committed batch doubles the limit again, up
to 48, and applied settings restore it. With a single event such a failure counts like any other.

Any other failed attempt, a `deadline` or a validated answer whose commit the journal rejects among them, is retried
after 10 seconds, a second one in a row after 20 seconds, and from the third on every 10 minutes, for as long as
evidence is pending and Historian is on. A validated and committed attempt, applied settings or a pass that finds
Historian off end the streak with its error and its wait. A failure is notified when it starts a streak or differs
from the failure before it; a repeated one updates the status only. The status text reads
`failed attempts in a row: N; next attempt in 2m14s`, and the error row keeps the message of the last failure. An
attempt whose receipt cannot be stored ends the session's attempts: the error row keeps the storage error, applied
settings do not resume, and a restart of the session does.

## The contract with the model

Objective v3 keeps the model's part small: it reads plain text, writes plain text, and the
journal's bookkeeping is done in code. Every model gets the same request.

**What the model reads.** The recent episodes come first, each as a line
`E1 | kind | status | title` with its claims indented under it, each under the type name that
an answer uses (`OBSERVATION: ...`); then the coverage gaps; then
the batch, each event as a line `e1 | time | actor` with the recorded message indented under
it. A string of a message is written as it is, so a command or a pattern can be copied
character for character without unescaping. Recorded content never begins a line at the left
margin, where only Historian's own lines begin: inside a recorded string every line end,
whatever character makes it, is followed by the indentation (an empty line stays empty), and in
a title, a time, an actor or a key it becomes a blank. The journal's identities (episode ids,
revision numbers, evidence refs and digests, native session and entry ids) are not shown.

Two kinds of event are shown instead as their JSON text, with JSON's escapes, after the name
`message as JSON, escaped:`. One is an event whose text was cut at capture for its length; its
gap says so. The other is a message that nests arrays and objects deeper than 16 levels, whose
indentation would otherwise grow with every level. Of 12,304 events of real sessions looked at on
6 December 2026, 8 had been cut and the deepest had 8 levels; the text shown for an event was at
most 1.66 times its stored JSON, and 1.08 times over all of them. That factor has a bound but not
a small one: a message made of very short values nested 16 levels deep takes up to 18 times its
stored size, since every value is a line of its own behind its indentation.

**What the model writes.** One item on a line:

```text
EPISODE: E2
OBSERVATION e3: ./check --fixture F-22 returned 57 rows, the expected count.
STATUS: succeeded
EPISODE: new
TITLE: Export of the Lark index times out
KIND: investigation
PROCEDURE e7, e8: Ran ./lark-export --chunk 62 --sample "lilac".
HYPOTHESIS e8: The chunk size may be the cause; not verified.
STATUS: ongoing
```

An entry is an `EPISODE` line (`new`, or the id of an episode of the request) and the lines up
to the next one, in any order. A claim is its type (`OBJECTIVE`, `PROCEDURE`, `OBSERVATION`,
`OUTCOME`, `HYPOTHESIS`, `LEARNING`, `DECISION`), the ids of the events that it rests on, a
colon and a statement of one line. The type is read in any case, because a model on real
batches often writes `Observation e3:`; the names of the fields and the ids are read as they
are shown. `STATUS` is required. `TITLE` and `KIND` are required for a
new episode; an update that omits them keeps the episode's (a stored title that redaction made
longer than the bound is kept as far as the bound, without a split character). An answer
without entries is the word `NOTHING`. The bounds are 12 entries, 30 claims in an entry, 300
characters in a title and 8,000 in a statement. A line of the answer ends at every character
that ends a line for some reader: line feed, carriage return, vertical tab, form feed, next
line, line and paragraph separator.

**What code derives.**
- The episode's identity and the revision that an update expects: those of the episode that
  the request showed under that id. A journal that another session moved meanwhile still
  refuses the commit, and the batch is tried again with the current journal.
- The evidence refs, from the ids of the request.
- Section and basis of a claim. `HYPOTHESIS` is (learning, hypothesis) and `DECISION` is
  (decision, decision). Any other type is its section, with basis `observed` when the claim
  cites at least one event that a tool returned (a tool result, or a shell command of the
  user) and `reported` otherwise. The model is not asked to tell observed from reported: the
  events that it cites decide.

**What is refused.** An answer with a line outside this form, an unknown id, a claim without
evidence, a missing or repeated field or an entry without claims is refused whole as
`invalid-proposals`, and the batch is tried again; no part of it is repaired or skipped. The
status names the rule: `empty-answer`, `unknown-line`, `outside-entry` (a field or a claim
before the first `EPISODE` line), `missing-field`, `duplicate-field`, `missing-evidence`,
`invalid-evidence-reference`, `too-few-items` (an entry without claims), `too-many-items`,
`invalid-text`, `invalid-choice` (an unknown episode id, kind or status) and
`duplicate-episode`. Four things are read as they stand, not refused: blanks around a line, a
field name without its colon (`EPISODE new`), ids separated by blanks instead of commas, and an
id that a claim gives twice.

**What this does not establish.**
- That the cited events entail the statement. Citation instructions require literal sources and
  matching action results; the validation checks that the cited events exist.
- That an `observed` claim rests on an observation of the thing itself. It rests on what a tool
  returned, also when the tool relays what someone wrote: a file, a recalled journal entry, the
  report of a subagent.
- That the answer is complete. An answer that a provider cut short and reported as complete is
  accepted when the lines received form whole entries.

**Why not JSON, and why no schema is enforced.** A JSON answer needs every double quote and
backslash of a quoted command escaped, inside three levels of brackets. Measured on 6 December
2026 with synthetic batches in the shape of Pi sessions: asked for JSON in the prompt alone,
weaker models broke its syntax; with the same JSON enforced by the provider (Token Factory,
constrained decoding), a model that wrote an unescaped quote closed the string there, the
grammar closed the rest, and the claim was cut without any error: in 23 of 75 answers that
validated, at least one claim ended where a quoted literal would have begun (counted by that
pattern, 38 of 426 claims). In lines there is nothing to escape, and an answer outside the
contract is always a visible failure.

## Evidence and limitations

- Native session/entry identities and raw digests bind evidence. Copies are not
  new execution. Claims require citations; valid citations do not prove entailment.
- Observations, reports, hypotheses and decisions remain distinct; which of the first two a
  claim is follows from the events that it cites, not from the model's word. Revisions
  preserve corrections; a successful command is not a verified postcondition.
- The worker has no tools, filesystem reader, MCP, delegation, project instructions
  or discovered extensions. It receives only bounded evidence and published context.
- Hidden thinking, system instructions and Historian self-activity are excluded.
  Missing, nested, unsupported and truncated evidence produces coverage notices.
  Nested tool internals and external artifacts are not fetched automatically.
- Pending sanitized bodies remain durable. After processing, only bodies cited by
  accepted claims are retained; receipts keep refs/digests rather than duplicate
  batches. This is logical retention, **not guaranteed forensic erasure**.
- Capture is paged, with at most 10,000 pending events; uncaptured cursors stay put.
  Input/output/runtime/retry limits are explicit. Failed attempts do not end a session's journaling, except one whose
  receipt cannot be stored: evidence stays pending and is retried at the pace above. No fixed freshness guarantee is
  made under sustained backlog. Recent coverage notices are bounded to 100 per root.
- Polling/backoff uses monotonic time. Source/recording timestamps are audit labels,
  not proof of causality or current external-system state.
- Scripted tests establish transport, persistence and authorization contracts,
  **not semantic relevance or faithfulness**. A live, held-out synthetic evaluation
  still requires an explicitly selected provider. No existing private
  history is used by the test suite.

## Validation

Use the pinned SDK/shared packages, not unpinned npm installs:

```bash
nix build --no-link .#checks.x86_64-linux.ponygirls-historian
nix build --no-link .#checks.x86_64-linux.ponygirls-subagents
```

The Historian check runs TypeScript, every `tests/*.test.mjs`, and real Pi loader
checks against the packaged extension. The tests of `historian_recall`
(`tests/recall*.test.mjs`) run the real search engine, which the check links, over
generated journals: an answer of `find` is held to the engine's word rule and to
`indexOf` applied to every latest claim, with the index empty, half filled, full
and failing. Those of the mode `hybrid` (`tests/recall-hybrid*.test.mjs`) run the
engine's semantic half and its graph, with an embedding service that the test
scripts: no socket is opened. Local equivalents are `tsc -p tsconfig.json`
and `PI_OFFLINE=1 PI_TELEMETRY=0 node --test tests/*.test.mjs` with the same pinned
SDK links. Store contracts exercise memory/real SQLite; process tests exercise
ownership, process death, shared publication and bounded settings contention.
The pane (`tests/pane*.test.mjs`) is drawn from journals written through the store,
with the clock of the test for its ages and its once-a-second look.
Runtime tests use isolated scripted providers with no live network, including two
independent Pi SDK processes sharing a project and agent directory. The supervisor suite includes real SDK
checkpoint/reload/migration and reconstruction-boundary checks.
