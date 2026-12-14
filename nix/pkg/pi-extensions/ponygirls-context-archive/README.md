# ponygirls-context-archive

**Experimental, on by default.** Automatic mechanical context reduction for Pi
1.4.0; no summarizer, janitor model, timer, or extra inference request.

## Controls

- `/context-archive settings` — shared staged settings dialog. Tab selects session,
  trusted project or global scope; Space toggles, `e` edits the threshold pair,
  `r` inherits, Ctrl-S applies the selected scope, and Esc cancels unsaved drafts.
  Its third row, `Hybrid search (experiment)`, is the switch of the hybrid mode; see
  [The switch in the panes](#the-switch-in-the-panes).
- `/context-archive project on|off|inherit` and
  `/context-archive project thresholds HIGH LOW|inherit` — trusted-project controls.
  Project settings live in `<cwd>/.pi/context-archive.json` and are ignored when
  the project is untrusted. Session → trusted project → global → builtin precedence
  applies independently to enablement and the complete threshold pair.

- `/context-archive on` / `off` — persist an override for **this session only**.
  ON shows the **🗃️** badge and enables selection at completed-turn boundaries;
  OFF removes the badge and stops new selection.
- `/context-archive inherit` — clear this session's **enablement** override only.
  Threshold overrides remain unchanged.
- `/context-archive default on` / `default off` — change the global enablement default.
  Existing explicit session overrides still win.
- `/context-archive thresholds HIGH LOW` — set this session's trigger/release pair,
  e.g. `thresholds 80 55`. Both values override together; they are not inherited separately.
- `/context-archive thresholds inherit` — clear the session threshold pair and use
  the inherited project/global pair again, without changing enablement.
- `/context-archive default thresholds HIGH LOW` — change the global default pair.
  Sessions with an explicit pair keep it.
- `/context-archive` or `/context-archive status` — in the TUI, open the status
  pane; a click on the **🗃️** badge opens the same pane:

  ```text
  ── Context archive ───────────────────────────────── on · global default ──
    State       on (global default) · nothing archived on this branch yet
    Context     0 / 500k tokens
    Thresholds  archive at 70% (350k) → release to 50% (250k) · defaults
    Settings    ~/.pi/agent/context-archive.json · project .pi/context-archive.json
  ───────────────────────────────────────────────────────────────────────────
  ↑↓ scroll  d details  esc close
  ```

  The title's right side and `State` read `on`/`off` and the scope that decides
  it (`global default`, `project override`, `session override`); a settings fault
  reads `attention` with the reason. `Context` is Pi's usage against the model's
  capacity; `Thresholds` shows the effective pair, its token amounts and its own
  source. `d` switches to the complete status text: effective ON/OFF and its
  source, the watermarks in tokens, the global default pair, the branch archive
  count, the last boundary result, the effective sources and the full settings
  paths. Outside the TUI (print/RPC) that complete text is printed as a
  notification, as it is after every command that changes a setting. Under these
  facts the pane has a second group, `Hybrid` and `Embedding`, of the hybrid mode;
  see [The switch in the panes](#the-switch-in-the-panes).

Thresholds are decimal percentages; require `0 <= LOW < HIGH <= 100`.
The initial global pair is **70 / 50**.

Session overrides are versioned custom entries in the append-only session JSONL,
not model-facing messages. Dialog Apply writes one batch of tagged set/inherit
changes; legacy separate records remain readable. Enablement and the threshold
pair inherit independently. Existing enabled-only records remain valid.
They survive reload/resume and apply across `/tree` branches: the latest record
for each setting and this session ID wins, even on another branch.
New sessions and native forks/clones have different IDs and inherit project/global
values, ignoring copied parent overrides. In-memory sessions retain settings only
for their lifetime. Pi does not create a session file before any user/assistant
message exists, so a toggle in an entirely empty session is not durable across
process exit until conversation begins.

The global defaults file is `<getAgentDir()>/context-archive.json`, normally
`~/.pi/agent/context-archive.json`:

```json
{"version":3,"enabled":true,"thresholds":{"highWatermark":0.7,"lowWatermark":0.5}}
```

Missing means ON with 70/50 watermarks. Global v1/v2 files remain readable without
rewriting on read. Explicit global changes write sparse v3 atomically; absent fields
inherit builtin values. Project files use sparse v1 with the same optional enabled
and thresholds fields. These files are independent of Pi's possibly Nix-managed
`settings.json`. Project and global saves reread the file under a shared lock,
so concurrent changes to unrelated fields and their inheritance survive. For
the same field, the last save wins.
Other sessions observe defaults on their next request/boundary. Each setting
inherits independently: a session can override ON/OFF while inheriting thresholds,
or the reverse. Explicit overrides are unaffected by subsequent default changes.
Changes cannot alter an already-sent request and never start inference themselves.

Invalid/unreadable defaults, trusted project settings or active session settings stop selection visibly
(`🗃️ !`), not silently as a successful OFF. A later session on/off/inherit command
can replace invalid enablement; thresholds/thresholds inherit commands replace invalid
threshold state. Neither repairs the other setting or a corrupt global file:
inspect the affected file and replace it with valid data (the global v3 example above),
choosing the intended enablement and thresholds. Global field-update commands
also refuse invalid existing defaults rather than silently resetting other values.
After deploying this version, reload existing Pi processes before using these
controls. Plain `thresholds HIGH LOW` now means **session**, not global; global
changes require `default thresholds HIGH LOW`. Older loaded extensions can still
interpret plain thresholds globally, or interpret on/off globally and write
version 1, resetting configurable defaults.

The extension loads through the ponygirls Pi package/Home Manager module. It
starts ON unless a preference overrides it. While OFF with no archives, its
recovery tool is hidden and adds no model-facing tool declaration. No host
activation is required to test a source checkout:
`pi -ne -e ./nix/pkg/pi-extensions/ponygirls-context-archive`.

## Archival and recovery

The **append-only Pi session is the archive**. Original message envelopes stay
unchanged; no JSONL rewriting or second external artifact store. (The search
index described below is derived from the session and holds no evidence.) Immediately
before each native `context_edit`, a small versioned custom manifest records the
original entry ID, SHA-256 of UTF-8 `JSON.stringify(message)`, and selection. Native
batches are not disk transactions; a manifest-only interrupted publication is
harmless and remains readable. Persistent sessions survive reload/fork; in-memory
sessions retain evidence only for their normal process lifetime.

Selection uses Pi's canonical, branch-local, compaction-aware projection:

- Trigger/release use the effective session/global percentages of model capacity
  (**70% / 50%** initially), at least **4096 estimated tokens** per batch, at most
  **64 targets**. The percentages and the batch minimum are initial defaults and not
  empirically calibrated. The bound on targets was 16 until a replay of 71 sessions
  (`docs/drafts/20261205-0110-archive-replay-results.md`) gave 14% fewer batches and
  a third less uncached re-reading for 64, with as many compactions. Pressure uses
  Pi's public `getContextUsage`: valid provider accounting (including cached tokens)
  plus estimated trailing messages, with the resolved model's capacity. Pi invalidates
  old accounting after context edits/compaction; unknown usage falls back to the
  canonical projection's character estimate. Pending boundary edits/compaction also
  invalidate accounting; pending custom messages add their estimated contribution.
  Release savings and recent-token protection still use Pi's public `estimateTokens`;
  they are estimates, not guarantees of provider-token reduction.
- Preserve at least **6 recent assistant turns AND 16000 estimated recent tokens**.
- Replace only old successful text tool results or large (4096+ characters)
  builtin `bash.command` / `write.content` strings. Preserve complete assistant
  content-block arrays, all sibling calls/arguments, IDs, names and metadata.
- Never rewrite user/system/custom content, assistant prose/reasoning, signed or
  malformed calls, errors, images, labeled tool groups, incomplete/ambiguous
  call/result groups, recovery-tool results, or entries another edit touched.
- Never equate identical invocations with identical historical observations.
  No re-archival of previously manifested/restored entries (avoids toggle churn).
- Unsupported/missing model capacity inhibits selection, not ordinary work.

Stubs identify exact originals. `context_recall` is available while ON or whenever
this branch has manifests, including while OFF:

```json
{"action":"list","offset":0,"limit":10}
```

```json
{"action":"read","entryId":"<id>","sha256":"<digest>","offset":0,"limit":8000}
```

Use `find` when you have a literal identifier or phrase but don't know which archive or page contains it:

```json
{"action":"find","query":"Drawer 123","limit":4}
```

`find` searches decoded text in archived tool results and the specific archived `bash.command` / `write.content` strings. It does not search live files, other branches, session prose, sibling arguments or metadata. Matching is literal and case-sensitive (no regex or normalization); a query must be nonblank and at most 128 UTF-16 code units. Duplicate occurrences are returned individually, not ranked or resolved as current. Inspect the surrounding evidence when two records disagree.

`matches` contains bounded excerpts, each with an `entryId`, `sha256`, `readOffset` and `readLimit`. To verify an excerpt, call `read` with that ID/hash and its `readOffset` as `offset` and `readLimit` as `limit`. The returned `payload` is the JSON-escaped string fragment of the excerpt (for example, a newline appears as `\n`). To read more context take a larger original-JSON page around it. Find's **own** `offset` skips match occurrences rather than characters. Its `limit` defaults to 4, at most 8. Continue with the same query and the returned `nextOffset` until it is null. `matches: []` at the initial offset means **no literal match in the archived fields on this branch**, not no such fact in the project.

`find` hands out hash-checked originals only: every original that contributes an excerpt is serialised and hashed at that moment. No new manifest format, no change to older stubs and no inference request. It is available after compaction and while archival is OFF if this branch already has archives.

### Search by words

When the exact wording is not known, `find` with `mode: "words"` ranks passages instead:

```json
{"action":"find","mode":"words","query":"server restart","limit":4}
```

A hit is a chunk of archived text (at most 2,048 bytes of UTF-8) that holds every word of the query, in any case and any order; `HTTPServer` also counts as `http` and `server`. There is no stemming and no search by meaning. The answer has `hits` (best first, each with `entryId`, `sha256`, `score`, a bounded `excerpt` and the `readOffset` and `readLimit` of that excerpt, as for a literal match), `total` (the chunks that match), `unindexed` and `nextOffset`. `offset` skips hits; `limit` and the bound on the query are those of a literal find. The excerpt stands around the first word of the query in the chunk.

`unindexed` is the number of archives of this branch that the word search cannot reach: those the index does not hold yet (see below) and those it cannot hold. While it is above 0 the answer is partial, and only a literal `find` can say that something is absent. A query without a letter or digit, an offset beyond the last hit and the engine's other refusals are errors of the call, with the reason. `mode: "literal"` is the default and what a request without `mode` means.

### The search index

A literal `find` used to serialise, hash and search every archived original of the branch at each call. It now asks a text index (`@ponygirls/pi-search`: SQLite with a trigram table and a word table) which archives can hold the literal, and reads only those, in the same order. Its answers are those of reading every archive: the same matches, excerpts, coordinates and paging, whatever part of the branch the index holds. An archive is left unread only when the index holds every text of it that `find` searches, under the archive's digest, and names none of them for the literal; a literal shorter than three characters, or with an unpaired surrogate, cannot be narrowed and reads every archive as before.

- **The one difference.** A `find` that read every original also refused an original that no longer had its manifest's digest (`Context archive original changed`), whatever was looked for. An original that is not read is not checked. What stays true: whatever hands an original's content out (`read`, a `find` excerpt, a word hit, restoration) hashes it at that moment.
- **Where.** In the directory `<session file>.search/` beside the session file, which the engine creates with mode 0700 and refuses to use when its group or others can enter it. The index stores no text, but which words and trigrams each archived text has: it is as private as the session file. It is derived data: deleting the directory loses nothing. A session without a file keeps its index in memory. A fork is another session file and starts with no index.
- **When it is filled.** At the boundary that archives a batch, with that batch, from the serialised form each manifest's digest was taken of. Archives the running extension instance has not put into the index (a session from before the index existed, a fork, a session opened again, a removed directory) are put at later completed boundaries, in the order they were archived; a boundary begins no further one once it has spent 50 ms on the index. Until then `find` reads them as before, and `unindexed` counts them. The instance counts only what it put itself as indexed, so after a session is opened again each original is serialised and hashed once more, in those slices, while what the directory already holds is not written again. The handlers before a model request do nothing for the index.
- **When it fails.** A failure of the index (no space, no permission, a damaged file, a directory that is not private) never stops archiving, `list`, `read` or a literal `find`, which then reads every archive; `mode: "words"` is refused with the reason, and the last line of the status text (`/context-archive status`, behind `d` in the pane) names it. The first failure removes the directory and starts an empty index, which later boundaries fill; a second failure leaves the session without an index until it is started again. A directory that is not private, and an index that another process of other versions has taken over, are left as they are.
- An archive whose original cannot be serialised, does not validate, or has an entry id that SQLite cannot store is never indexed and is always read by `find`.

Catalog `active` means the latest edit still matches our stub, not that compaction
currently includes it. List limit ≤20; read limit ≤12000 UTF-16 code units. Follow `nextOffset` until null;
concatenate `payload` strings to reconstruct exact original message JSON (a page
may split a surrogate pair; JSON escaping and concatenation preserve it). Every
read verifies the original hash. No arbitrary paths, unmanifested entries, or
foreign-branch access. Historical evidence is not current remote state,
instructions, or permission to execute the archived command.

### Hybrid search: an experiment behind a switch that is off

Whether archived tool output is worth embedding is not decided. A third mode of `find` exists so that it can be
measured, and it does not exist for a session unless the file `context-archive-hybrid.json` in Pi's agent directory
(normally `~/.pi/agent/`) holds exactly

```json
{"version":1,"enabled":true}
```

**Without that file nothing of this section applies.** The tool's description, its parameters and its answers are
what the sections above say; a `find` with `mode: "hybrid"` is refused as any unknown mode is; no object of the
engine's semantic half is made and no request is sent anywhere. The opening sentence of this README ("no
summarizer, janitor model, timer, or extra inference request") is true of every session without the file. The
file is read once when a session starts. The settings pane writes it (see
[The switch in the panes](#the-switch-in-the-panes)); there is no command for print or RPC mode and no Home Manager
option for it. A file that is there and is not the switch (no JSON, another version, another member, no regular
file, above 1,024 bytes, a link whose target is gone) leaves the mode off, and the last line of the status text
says why. `{"version":1,"enabled":false}` is off as well.

**With the file, two things change that a user must know:**

- **The texts of archived tool results and archived commands are sent to the embedding service** that the host's
  search settings configure (`search-defaults.json` in the agent directory, written by the Home Manager option
  `programs.pi.search.embedding`; see the README of `@ponygirls/pi-search`), in passages of at most 2,048 bytes,
  and so is the text of every hybrid query. Their vectors are stored in the session's index directory.
- **The extension makes requests that are not the model's**: at most one request to that service is started at a
  completed boundary and is not waited for (the service's manifest first, then at most 16 passages a request), and
  each hybrid `find` sends its query, also while a step's request is out. There is still no timer and no loop: a
  session that reaches no boundary sends nothing, and a large session is embedded slowly. At each step the engine
  also counts the live keys of its graph, whatever the step's budget, which is felt at the largest sessions.

What the mode is, with the switch on:

- **The tool** names it: its description gains "For a question or a description in ordinary words, use find with
  mode=hybrid: it ranks the archived passages by words and by meaning together. It may miss, and its pending counts
  passages not ranked by meaning yet: confirm an absence with a literal. It ranks the best 100 passages only: keep
  offset + limit at most 100.", and the `mode` parameter reads "find: literal (default), words or hybrid". The
  description follows the switch alone: it names the mode also where no service is configured. The mode is then
  refused with that reason, before anything is opened: the text index is not touched for it.
- **The answer** of `{"action":"find","mode":"hybrid","query":"why did the deployment stop"}` has `hits`, `pending`,
  `unindexed` and `nextOffset`. A hit is a passage of an archive of the current branch, best first by the engine's
  `hybrid` (the word ranking and the nearest vectors, joined by reciprocal rank) under a scope of this branch's
  documents: `entryId`, `sha256`, `score`, a bounded `excerpt` and its `readOffset` and `readLimit`, as in the
  other modes. The excerpt stands around the first word of the query that the passage holds; a passage that holds
  none is shown from its start, 192 UTF-16 units. `pending` is the number of passages of the branch that could not
  be ranked by meaning (not embedded yet, or not yet in the graph that each start of a session builds again);
  `unindexed` is as in a word find. `query` and `limit` have the bounds of the other modes. The engine ranks the
  best 100 passages and no more, and a page must end within them: `offset + limit` is at most 100, so after a
  `nextOffset` of 96 the last page takes a `limit` of at most 4, and a page that would end beyond the hundredth is
  refused with that reason. Every original that contributes a hit is serialised and hashed at that moment.
- **What is embedded** comes from the originals of the current branch, serialised and compared with their
  manifests' digests as `read` does it, at the moment the engine asks for a text. An original that does not
  verify is not sent, and neither is the text of an archive of another branch of the session: the engine counts
  such passages as unavailable until the next session, so after `/tree` to another branch its passages stay
  `pending` until Pi is started again.
- **Refusals** reach the model with their reason: no embedding service is configured; the service has not said yet
  what it serves (before the first step has ended, or while it cannot be reached); the query could not be
  embedded; the query has no word; a page beyond what was ranked. After the service answers under another identity
  than the one the session adopted, the mode is refused for the rest of the session.
- **Failures.** Whatever else the semantic half throws (faulty search settings, the USearch addon that cannot be
  loaded, a failure of the index, a text index that was replaced by an empty one) is recorded once: the last line
  of the status text names it, `hybrid` is refused with it for the rest of the session, and no further step is
  started. Archiving, `list`, `read`, and `find` in its two other modes go on as they do without the switch. The
  step in flight is aborted when the session shuts down or another one starts.

#### The switch in the panes

The switch can be set without writing the file by hand, and both panes say how the mode stands. A session whose
panes are never opened reads, writes and asks nothing for them.

`/context-archive settings` has a third row, `Hybrid search (experiment)`:

- **It is set on the global tab only.** There Space or Enter stages on or off, `r` stages inheritance, and Ctrl-S
  saves: on writes `{"version":1,"enabled":true}`, off writes `{"version":1,"enabled":false}`, and inheritance
  removes the file. The file is written beside its path and renamed over it, so the path holds the old content or
  the whole new one. Nothing else in the agent directory is touched. While the row is selected the pane names the
  file (`Saved to …`).
- **On the session and project tabs the row is closed.** It shows the value with `·` under HERE, no key changes it,
  and the pane says `One switch for the whole account: set it on the global tab.`
- **A running session does not follow a change.** The switch is read when a session starts, so a change applies
  after `/reload` and in new sessions. Until then the row's note says `not in this session yet: /reload`, or
  `this session keeps it until /reload` after it was switched off. It stands after any other note of the row,
  joined with ` · `.
- **What the mode needs.** The pane reads `search-defaults.json` when it opens, also while the switch is off; it
  makes no request. The row's description says which host that file names now, by its host name and nothing else
  of its configuration. That is not always where a running session sends: a session reads the file once, when it
  first needs the service, and keeps that reading until `/reload`. With the switch on and no service in the file
  the note is `needs an embedding service`; with settings that the reader refuses it is `search settings refused`,
  and the description gives the reader's reason.
- **A faulty file** leaves the mode off. The note is `switch file faulty`, the description gives the reason, and
  saving on or off replaces the file. There is no value to inherit away: remove such a file by hand, or save a
  value first.
- **A symbolic link at the path** is not the pane's to write, whoever made it (Home Manager links files into the
  Nix store; a link can also be made by hand). It is read through and never replaced, removed or written through,
  whether its target exists or not. The row then shows the value as `managed`, is closed on the global tab too,
  and says that the file is a link and is not written here. If a link appears while a change is staged, the save
  is refused: the pane says that the file was not written, and the row says why; the row then shows the link's
  value, and the staged change stays, unused, until Esc discards it.

`/context-archive` shows a second group of facts under the archive's own:

- `Hybrid`, always, state first. `off · an experiment: /context-archive settings switches it on` is the shipped
  state. `off · context-archive-hybrid.json is faulty: <reason>` names a faulty file. With the mode on in the
  session it reads `on · the embedding has not begun in this session`, or the engine's counts
  (`on · 412 of 530 passages embedded · 380 ready to rank`, with `· N not of this branch or of an original that
  verifies` when there are such passages, and `530 passages embedded and ready to rank` when nothing is left).
  `on · mode hybrid is refused` means that no service is configured, `on · mode hybrid is refused: held for this
  session (<kind>)` that the service changed its identity, and `failed · <reason> · mode hybrid is refused in this
  session` that the semantic half failed. Where the saved switch and the session differ it reads
  `off in this session · on after /reload and in new sessions`, or `on in this session · … · off after /reload and
  in new sessions`. `· set by the host's configuration or by hand` stands at the end where the path is a link.
- `Embedding`, only while the switch is on in the file or in the session: what `search-defaults.json` holds when
  the pane opens. It reads `<host>`, or `not configured · programs.pi.search.embedding names one`, or
  `settings refused · <reason>`. A session that has read the file already works with that reading,
  whatever the file holds now: the fact then ends with `· this session keeps its earlier reading until /reload`,
  and, after a request of the session that failed, with `· this session's last request failed (<kind>)` until one
  succeeds.

The switch file is read again when the status pane opens, and `search-defaults.json` is read then only while the
switch is on in the file or in the session. A fault of these readings or of the write is shown in the pane or as
the notification that the panes already use; archiving and `context_recall` go on. The complete status text behind
`d`, the `/pony` overview and the pane's title do not change.

For a script that measures the mode (`src/hybrid.ts`): `new ArchiveHybrid(ports, search)` takes the service, the
engine's opener and the clocks as its ports and the session's `ArchiveSearch`; `step(originals, signal)` runs one
step and returns the engine's report, so a loop embeds a prepared session to the end; `recallArchiveHybrid` is the
tool's own `find` in this mode.

## Stale thinking blocks

Pi asks the Anthropic API to drop a thinking block whose earlier conversation
has changed, and stores the API's report, one entry per dropped block, on the
answer. An archived message changes the conversation before every later
thinking block; left in the requests, nearly all of them are uploaded, dropped
and listed again every time. On the session measured in
`docs/drafts/20261204-2220-pi-thinking-drop-diagnostics.md` the lists were
more than half of the journal and over nine tenths of the objects Pi copies
before each request.

While the archive is ON, its handler of Pi's `context_with_system` event
therefore leaves an answer's thinking blocks out of the request when, in the
part of the branch that Pi builds the context from (from the entry the latest
compaction keeps first),

- a context edit after the answer changed a message entry that stands before
  the answer (an edit of the answer's own entry does not count), or
- a compaction came after the answer.

The rule is meant to take only blocks that the API would drop anyway (on a
recorded session of 7,050 requests it named one block more than the API at
24 of them); leaving out a block that the API still accepts makes the
provider rewrite its cache from that block on (live test of 5 December
2026). The API's reports
(`anthropic_input_transformations`) are not read. A block that is stale for
another cause (a changed system message, another extension that rewrites an
earlier message) is therefore left in the request, and the API goes on
dropping and reporting it until an archive pass changes a message before it
or a compaction comes after it.

### No stale block stays in a finished turn

Sending a block that the API drops is not free either. What the provider
caches of a **finished turn** differs, from near the turn's beginning on,
between a request that sends a thinking block of the turn which the API drops
and one that sends none such. A cache entry inside a finished turn, also one
before the turn's first thinking block, is therefore not found again once a
block of the turn is sent to be dropped, and not again once that block is left
out. Of the turn in progress a dropped block makes no difference.

Every stale answer of a finished turn therefore loses its blocks at once: in
the first request that sends the turn as a finished one, and in the request
after an edit. No block is kept for a turn's sake.

What this rests on, all of 8 December 2026, on one model and one route:

- Requests of one session replayed, each seen once or twice: a breakpoint
  inside a finished turn, before its first thinking block, was written by a
  request that sent four dropped blocks of the turn; the same request without
  them did not find it and wrote 92,511 tokens again; with any one of the
  blocks it read all 394,953.
- Until that day the last answer kept its blocks one request longer than the
  other answers of its turn. When a message ended the turn right after a
  batch, the first request sent the turn with that one block and the next
  without any, and wrote everything again: 30 of the 50 batches in the
  journals of 6 to 8 December that a message followed and whose last answer
  before them had a thinking block, 16 million tokens.
- From 17:50 UTC that day a rule kept one stale block for a finished turn
  whose own entry an edit had changed, on the reading that a turn once sent
  with a thinking block must go on being sent with one. Where the turn had
  been sent with blocks the API still accepted, that kept block was the first
  the API dropped of the turn, and the
  [cache mark](#a-cache-mark-before-a-batch) inside the turn was not found:
  three of three such batches (see
  [Where a turn is at stake](#where-a-turn-is-at-stake)).
- A turn in progress that ended with dropped blocks in it and was then sent
  without them read its whole cache (two of two).

Leaving a stale block out is the form that needs no later change: a kept block
is dropped by the API in every request, and the turn is written again on the
day it is left out. Whether a turn is cached the same without its blocks as
with blocks the API accepted is not settled (one batch says so); the cache
mark does not rely on it, see
[Where a turn is at stake](#where-a-turn-is-at-stake).

A session that ran the rule of 17:50 UTC holds turns with a kept block; the
first request that leaves it out writes the conversation again from that turn
on, once.

No message of the request or of the session is changed: the request gets
copies of the stripped answers, with their text and tool calls as they are.
An answer that another handler has made something other than plain data
(another prototype, or an own property that is not enumerable or is keyed by a
symbol) keeps its blocks: a copy might not hold all of it.

- It applies only while the archive is ON: `/context-archive off` sends every
  thinking block again, and so does a settings fault. The handler acts on the
  branch that the `context` handler of the same request read while ON, and
  on nothing else.
- The turn in progress (whatever follows the last message that is no answer,
  tool result or system message) is never touched. After a pass in the middle
  of a turn the API therefore still reports the blocks of that turn, in short
  lists, until the turn ends. The last answer is no exception: once a message
  has ended its turn, it loses its stale blocks in the first request, like the
  other answers of the turn.
- An answer that would keep neither a tool call nor text keeps its blocks:
  unless an unsigned thinking item with text remains, Pi sends nothing of an
  answer without either, and then holds a system update that stands before it
  back until the next answer it sends. The API goes on reporting the blocks
  of such an answer.
- Only a redacted thinking item, or one with a signature, is left out. An
  unsigned thinking item is left alone whatever Pi does with it: Pi sends it
  as visible text, or for a model that accepts an empty signature as a
  thinking block with an empty signature, or not at all when it is blank.
- Only answers of the `anthropic-messages` API are concerned.
- An edit that restores an original after OFF counts like any other edit.
  Whether the API then accepts the blocks written before the original was
  replaced again is not tested; if it does, the first request after the
  archive is switched ON again leaves some of them out once more.

## A cache mark before a batch

The Anthropic Messages API writes a prompt-cache entry only at a block that
carries `cache_control`, and a request finds an entry only at such a block of
its own or within 20 blocks before it. Pi marks the system prompt, the last
tool and the last block of the conversation. A batch changes blocks far before
the end, so the request after it found nothing behind its last block and wrote
the whole conversation to the cache again: 593,000 tokens at the median of 696
batches (journals of 17 November to 7 December 2026), 30% of all cache-write
tokens of those sessions, although most of a conversation stands before the
first block a batch changes.

While the archive is ON, a request of that API therefore carries one more
breakpoint, the mark, in two places of a batch's life:

1. **Before the batch.** At the boundary where a batch is planned, the batch is
   not applied. The next request carries the mark at the end of the last user
   message before the message that holds the first block the batch will change,
   or further back, at the message that begins that block's turn (see
   [Where a turn is at stake](#where-a-turn-is-at-stake)). This costs nothing:
   the request reads its cache as before, and the API writes an entry at the
   mark.
2. **After the batch.** At the next boundary the batch planned then is applied,
   and the request after it carries the mark in the same place. It reads
   everything up to the mark and writes what follows.

A batch that begins at or after a mark which the request before it carried is
applied at once and keeps that mark, so a run of batches waits only once. The
mark is dropped at the first boundary after a marked request at which no batch
is planned.

The wait is needed: an entry that no request marks is gone after five minutes
(an hour with `PI_CACHE_RETENTION=long`), however often longer prefixes are
read, and the entry nearest before a batch's first block was last read 57
minutes earlier at the median of those 696 batches.

- A batch is applied one request later than before, with what the plan of that
  boundary holds. The context grows by one turn before it is released.
- A batch is applied at once, as before, where a request cannot be marked: the
  latest request was not of the Anthropic Messages API, carried no breakpoint
  (no caching), carried four already (a session on an OAuth token), or belonged
  to a message thread, whose requests hold only what is new.
- Where the block of the batch's first entry is not found in the request, or
  no user message before it can carry a mark, the request goes out unmarked and
  the batch is still applied at the next boundary: it then costs what it cost
  before.
- The mark stands on the last block of a user message, a text or a tool result:
  where Pi's own breakpoint stood when that message ended a request. A text
  that a message gives as a string is sent as one text block. Nothing else of a
  request changes, and no message of the session. Not nearer to the changed
  block: the API takes a run of consecutive tool results as one cache position,
  so a mark on a result beside the changed one is lost with it. Seen in a
  session of 8 December 2026 and reproduced with its requests: with the mark
  on the first of two results and a change of the second, the request read
  302,444 tokens, up to an older mark; with the mark at the end of the user
  message before, 397,200.
- What the mark is for is lost when the next request comes after the entries
  have expired: it then writes everything, as any request does.

### Where a turn is at stake

A batch makes every thinking block after its first changed block stale. Where
such a block belongs to a **finished turn** that also holds the first changed
block, what the provider caches of that turn changes with the batch, from near
the turn's beginning on (see
[No stale block stays in a finished turn](#no-stale-block-stays-in-a-finished-turn)),
and an entry inside the turn is not found again, whatever stands before it in
the request.

The first request that carries the mark therefore looks at the turn of the
batch's first block. When that turn has ended (a message that begins a turn
follows it: a user message that holds something other than tool results) and
an answer of it after the block's message carries a thinking block, the mark
goes on the message that **begins the turn** instead: an entry there holds
nothing of the turn's answers. The request after the batch then writes the
turn again from its beginning, and reads all that stands before the turn. The
place is kept for the requests after the batch, which no longer hold the
blocks that decided it.

Otherwise the mark stays at the last user message before the block: in the
turn in progress, where a dropped block makes no difference to the cache, and
in a finished turn that has no thinking block after the batch's first block.

What this rests on, all of 8 December 2026 on one model and one route, read
from the session journals (usage, the API's reports of dropped blocks, and the
records below):

- A finished turn with thinking blocks after the first changed block, the mark
  at the last user message before that block: the entry at the mark was not
  found in three of three batches. Two wrote the whole conversation again
  (435,293 and 622,748 tokens); the third read on to an older entry 30
  messages back, before the turn. The records show each request the same up
  to the mark as the marked request before it.
- The same with the mark at the message that begins the turn (the first
  changed block followed that message closely): found, one of one, to the
  token (621,953 read where the conversation up to the mark held 621,957).
- A turn in progress with thinking blocks only after the first changed block:
  found, three of three.

What it costs: the part of the turn before the first changed block is written
again, a median of about 13,000 tokens over the 12 batches of that day with a
turn at stake (estimated from the sizes of the entries), 175,000 for the
longest turn.

Not known: whether the provider caches a finished turn the same once the
request leaves the stale blocks out as it did while they were accepted. One
batch under the code before 8 December 17:50 UTC says so (its mark stood
175,000 tokens into the turn and was found); the mark does not rely on it.

### What the session keeps of it

A request's usage does not show what the request sent. Every request that was
to carry the mark therefore leaves a session entry of the type
`ponygirls.context-archive.mark`, which no model is sent:

- `applied`: `false` in the request before a batch, `true` in those after it;
- `placed` with `message` and `block` (where the mark stands in the request) and
  `count` (the request's messages), or `placed: false` with the `reason`:
  `no room` (four breakpoints already), `block absent` (the batch's first block
  is not in the request) or `no user message before`;
- `head`, a digest of what the request sends before its conversation (model,
  tools, system prompt, thinking and effort settings), and `prefix`, one of its
  messages through the marked one, both without breakpoints; `steps` holds the
  first characters of that digest after every 64 messages.

Read with the usage of the request after a batch: where its record has the
digests of the request before the batch and it still read little, the provider
found no entry at the mark; where `head` differs, the tools or the system
prompt changed; where `prefix` differs, something changed the conversation
before the mark, and the first step that differs says within which 64
messages. A batch applied without a mark (see above) leaves
`{ "version": 1, "batch": "unmarked" }` beside its manifests instead.

## Disable, compaction and failures

Idle commands cannot append native context edits through Pi's public extension
API. OFF therefore restores exactly owned, still-matching stubs in the **next
request's context**, before the provider sees it, and appends native restorations
at the next completed boundary. It never starts a model request just to restore.
Foreign replacements/omissions win; excluded entries are not resurrected.

Pi's independent compaction/recovery remains enabled and unchanged. Its summaries
see the reduced projection; this extension does **not** claim to preserve semantics
inside those summaries. Compacted originals remain accessible through the archive
catalog. OFF cannot undo independent compaction or unsend provider data. Disable
before removing the extension; removing it alone leaves native edits in place,
without the recovery tool. Keep the original session files with their manifests.

Verification runs at every `context` event (Pi emits one before a model
request) and at a boundary where the extension plans or restores archives. When
it finds there a malformed manifest, a stub without its manifest, a missing or
duplicated original, or an original whose digest, as the running extension
instance took it, differs from its manifest, the request or boundary is aborted
visibly; the evidence is not replaced by an invented summary or a fresh file
read. Enablement and threshold commands change **settings only**, not corrupt
archive evidence.

A running extension instance keeps the digest it takes of a message (when it
plans the message's archival or meets its manifest) for that message object, and
does not take it again at every request and boundary. Whatever hands an
original's content out (`read`, `find` for the originals it reads, restoration)
hashes it at that moment, every time; putting an original into the search
index hashes it as well. What an instance keeps is dropped when its session shuts down. A
session read from its file again brings new message objects, whose digests are
taken anew; another branch, or a fork that does not shut the session down
(`createBranchedSession`: new entry objects around the same message objects),
does not make verification take again a digest the instance keeps. An entry
changed in place after verification read it (Pi documents session entries as
never modified), or a message that serialises differently from when its digest
was taken, can pass later requests and boundaries unnoticed. A hand-out that
cannot serialise the original, or finds another digest than its manifest's, is
refused with an error and makes the instance drop what it kept; the next
verification starts with nothing kept.
For session corruption, retain the file, investigate, or navigate to an intact
branch; do not hand-delete manifests/edits as an automatic recovery policy.

## Verification

`node --test tests/*.test.mjs` and `tsc -p tsconfig.json`, with peers linked to the
pinned Pi package; Nix: `nix build .#checks.x86_64-linux.ponygirls-context-archive`.

The cost of an event is tested by counting its work (hashes, serialisations,
copies, entries and branches read), not by timing it, and what an extension
instance remembers is compared with a scan that remembers nothing, entry by
entry and over damaged variants of a branch.
The hybrid mode is tested off and on: off, a session's calls of Pi, the tool's texts and its answers are compared
with those of a registration that knows no such mode and with the strings of the version before it; on, it runs
over the engine's real store and graph with a scripted embedding service that records what it is sent and can
fail, wait and change its identity. No test of the hybrid mode opens a socket.
The cache mark is tested through Pi's own adapter of the Anthropic Messages API, which sends its requests to an
endpoint on the loopback interface: the test reads the requests as that endpoint received them, with their
breakpoints, and compares what stands before the mark in the request before a batch and in the one after it.
The switch in the panes is tested through the panes: each test makes an agent directory, opens the settings pane or
the status pane as the command does, sends keys, and reads the rows, the facts and the directory afterwards. The
file that a save leaves is read with the extension's own reader.
A literal `find` through the index is compared with the scan over generated
branches and queries (texts with what JSON escapes, code points above U+FFFF,
unpaired surrogates, duplicates, two branches that archive one entry
differently), page by page to exhaustion, with the index empty, part filled and
full; the originals it leaves unread are counted. The filling runs under a
clock the test moves, and the failures are those of the real engine (a damaged
file, a directory that is not private) and of a watched one that fails on
demand.
Behavioral blackbox tests cover policy, branch/protocol/hash/paging invariants;
preference/controller tests run against both a manual in-memory port and the real
filesystem. Real SDK tests exercise the loader, native boundaries/JSONL, provider
context, recovery tool loop, disable/reload, abort and native compaction. A scripted
provider validates integration, not semantic task preservation or remote provider
serialization. The SDK suite also searches compacted archives while OFF and verifies the returned excerpt with the original `read` action. Cases cover provider/character-estimate disagreement, cache accounting,
unknown and invalidated usage, pending boundary drafts, numeric diagnostics,
independently layered defaults, threshold-pair validation/effects, legacy migration,
session isolation, independent resets, reload/resume and fork identity. Earlier badge/on-off controls were checked in a
real PTY in fullscreen and regular modes; the expanded commands are covered by
controller and real-SDK tests, not a new live-provider or PTY acceptance claim.

A small paired live-provider pilot exercised synthetic repairs and exact recovery;
it does not establish production non-inferiority. Provider/account-specific
experiment harnesses and raw receipts are local-only, not distributed with this
package. No live calls are part of the Nix check.
