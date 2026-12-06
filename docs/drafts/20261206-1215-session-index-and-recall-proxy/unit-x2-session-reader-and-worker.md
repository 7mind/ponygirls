# Unit X2: the session index's reader, catalogue and worker

Read first: the proposal `docs/drafts/20261206-1215-session-index-and-recall-proxy.md`, sections 2.3, 2.5, 3
and 4 in full, and its decisions (section 9); `session-census-results.md` in this directory and the three
scripts of `scripts/experiments/session-index/` (the census already reads every session file of a host and sorts
its parts by kind: start from what it learnt, not from a blank page); the engine's README
(`nix/pkg/pi-extensions/ponygirls-pi-search/README.md`); Pi's `docs/session-format.md` and `docs/sessions.md`
(under the path that `nix build --no-link --print-out-paths '.#pi-coding-agent'` prints, in
`lib/node_modules/pi-monorepo/docs`); `docs/drafts/20261205-1815-local-search-engine/campaign.md`, whose rules
bind this unit.

This unit builds what keeps the index: no tool, no setting pane, no wiring into a session. Those are unit X3.

## What is fixed

**Where.** A new extension directory `nix/pkg/pi-extensions/ponygirls-session-index/` (`src/`, `tests/`,
`README.md`; an `index.ts` that registers nothing yet is acceptable if the bundle needs one), with a check
`ponygirls-session-index` in `flake.nix`. It is not added to the extension list of `nix/hm/pi.nix` in this unit.

**The index's root** is one directory given by the caller (in production `<agent directory>/session-index/`),
mode 0700, holding the catalogue and two indices of the engine: `conversation` and `activity`.

**The reader.**
- A session file is read as bytes and cut at byte 0x0A only; an incomplete last line is not read; a line that
  is no JSON object is counted and skipped. Files are opened read-only and never through Pi's session manager.
- **Parts and their kinds**: conversation is user text, assistant text, and the summaries of `compaction` and
  `branch_summary` entries; activity is thinking, tool call arguments and tool result text. Nothing else is a
  part: no tool declaration, system prompt section, entry or message of an extension, image or signature.
- **A document is one part.** Its key holds the file's id in the catalogue, the byte offset of the entry's
  line and the part's place in the entry, so that the text can be read back from the file by the key alone.
  Its group is the file (one session). Its digest is the hash of the text as indexed.
- **Redaction** before a text is indexed or handed out. Reuse what the repository has (the Chronicle
  collector's rules in `chronicle/collector/src/`, the Historian's `redact` in
  `nix/pkg/pi-extensions/ponygirls-historian/src/evidence.ts`) by importing it where that is possible without
  pulling in its package; do not write a third set of rules. The README says exactly what is redacted and what
  is not. A base64 run of 256 characters or more is never indexed.
- **Reading back**: given a key, the text of that part as it was indexed, or "not there" when the file is gone
  or changed. This is what the tool's excerpts and the confirmation of an exact text will use.

**The catalogue**, a database of its own in the root, holds for each session file: its path, device and inode;
whether it is a main or a subagent session; the session's id, working directory, start and name; its project;
for a subagent session the governing session; how far it was read; what is needed to notice that it changed
other than by an append; and for the pane of a later unit: the bytes of text seen for each kind (also for
the kinds that the current setting does not index), the worker's lease with its holder and what it is doing,
the progress of a change of the setting, and the last failure.
- **A project** is `resolveProject` of `nix/pkg/pi-extensions/ponygirls-inbox/src/project.ts` for the session's
  working directory, as the Historian uses it. A directory that is gone is placed by its nearest ancestor that
  exists. A subagent session (`<agent directory>/subagents/<governing session id>/sessions/<agent>/`) takes the
  project of its governing session; the census could attach every one of 12,550.
- **A change other than an append** must be noticed for the ways Pi changes a file (proposal 2.3: the rewrite of
  an older format, a truncation after a failed write, a line feed added on load) without reading the whole file
  again at each look: a 1.5 GB file is looked at every few seconds. Say in the README what is compared and
  what kind of change would go unnoticed. A changed file is indexed again from its start; a file that is gone
  has its documents removed.

**What is indexed** is a value given to the worker, one of three (the owner's decision, proposal 9.2): the
conversation of every session and the activity of main sessions (the default); everything; the conversation
only. When the value changes, the worker indexes what is missing or removes what the new value leaves out,
and the catalogue says how far that is.

**The worker.**
- **One for the host**: a lease in the catalogue, renewed while its holder lives and taken over when the holder
  is gone or silent (named constants; the clock injected). Two workers never index at once.
- It looks at the two trees of session files every few seconds, newest files first, reads what was appended,
  puts the new parts, and only then records how far it read: after a crash at any point the next pass arrives
  at the same index, since a `put` of the same key and digest changes nothing.
- It holds a write lock of either database only briefly, so that readers and a second process are not held
  beyond the engine's 5 s; and it renews its lease between batches.
- **Outside a session's event loop.** The engine puts 2.8 MB of text a second, its calls do not return before
  they end, and the first build of a host is minutes to an hour. Choose between a thread and a process of its
  own by measuring, and say what you measured: with the worker building at full speed, the event loop of a
  process that hosts or starts it must not be delayed (its delay at the 99th percentile within 20 ms of the same
  process without the worker), a failure or the memory of the worker must not take a session down, and the
  worker should run at a lowered priority. A process is the expected answer; a thread needs the numbers.
- It stops cleanly when told to and when its parent is gone, and leaves no lease behind that outlives it by
  more than the expiry.
- **Documents carry a group, and removing a session's documents removes its group**: that is unit X1 of the
  engine, built in parallel with this one. Until the coordinator tells you that X1 is on the main line, build
  and test everything that does not need it (the reader, the catalogue, the lease, the loop) and keep the two
  places that need it small and named. Then merge the main line and finish.

## What the tests must show

Each property with a test that fails without what it guards; say for 2, 4 and 6 how you know.

1. **The reader**, on generated session files that hold every entry type and part kind of Pi's format, the
   three line separators unescaped inside a string, an entry of 300,000 characters, a last line without a line
   feed, and a line that is no JSON: the parts found, their kinds, keys and texts; reading back by key gives
   the indexed text; nothing that is not a part is indexed.
2. **Redaction**: what the README says is redacted never reaches an index or a read-back text.
3. **Projects**: a session in a worktree of a repository, in a directory that is gone, outside Git, and a
   subagent's session, each placed as fixed above.
4. **Arriving at the same index**: for generated corpora, building in one pass, building in many passes while
   files grow, and building with the worker killed at every point between two steps and started again, all end
   with the same documents, groups and catalogue. A pass over an unchanged corpus puts nothing.
5. **Changes other than appends**: each way named above is noticed and the file indexed again; a file removed
   has no document left; what the README says goes unnoticed is shown to go unnoticed.
6. **The lease**: two workers on one root: one indexes; when it is killed, the other takes over after the
   expiry and not before; a holder that is alive keeps it. The defaults of the lease's constants are asserted
   in a test of their own.
7. **The setting**: each of the three values gives exactly its documents; each change between two values ends
   in what a fresh build with the new value gives; the catalogue's progress is true meanwhile.
8. **The catalogue's counts** of text by kind equal an independent count over the same files.

## The trial on this host, before the unit lands

A script `scripts/experiments/session-index/worker-trial.mjs` (numbers only, under the census's rules: the
owner's session files are private; print counts, sizes and times, never a path, a name, an id or a word of
content; the root in a directory made with `mkdtemp` under `$XDG_RUNTIME_DIR`, mode 0700, removed at the end,
also on failure) that runs the real worker with the default setting over every session file of the host and
reports: the time and the text put a second; the indices' and the catalogue's sizes; documents and bytes by
kind against an independent recount of the same files up to the offsets read (they must be equal); a second
pass (how long, how many puts: files of live sessions grow, so say what grew); the worker killed once in the
middle and started again (the same equality); the delay of a host process's event loop meanwhile; the worker's
peak memory and processor time. The numbers go into `session-census-results.md` as a section "The worker".

## Paths

- Yours: the new directory; its check in `flake.nix`; the trial script and the section of results.
- Not yours: the engine (unit X1 is changing it), the other extensions, the Home Manager modules. If the engine
  lacks something beyond X1's brief (`unit-x1-engine-groups.md`), report it with the case.

## Rules

- The rules of the campaign file named above: work in your worktree only; never walk `/nix/store`
  recursively; stage new files before `nix build`; batch mode; every loop bounded; do not read or print process
  environments or credential files; nothing under `~/.pi/agent` is read but the two trees of session files,
  and those only by the trial script.
- A session of Pi in a test never uses the owner's real agent directory: extensions that are on globally
  record such a session. Use an agent directory of your own under `$XDG_RUNTIME_DIR`.
- The repository's timing rule (its `AGENTS.md`): a controlled clock or a short interval given through a
  constructor is allowed when the production path is the one executed, a separate test asserts the production
  default and the assertion keeps its kind. "It is forbidden to lengthen a test timeout, shorten a production
  deadline, add retries, filter cases or relax an assertion in order to obtain a pass."
- Commit a checkpoint early and at least every fifteen minutes ("WIP checkpoint: ..."): a restart of the
  harness can come at any moment and loses what is not committed. Bound every test run. Do not push.
- No new dependency; match the style of the neighbouring extensions; nothing that this brief does not ask for.
  Where it leaves something open, choose the smaller thing and list the place. Corrections after a review
  subtract: repair the defect or delete the claim.

## Checks (all exit 0 on the committed tree)

`nix build '.#ponygirls-pi-extensions' --no-link`, and the checks `ponygirls-session-index`,
`ponygirls-pi-search`, `pi-providers-hm-eval`.

## Report (at most 500 words)

The head commit; thread or process, with the numbers that decided it; what is compared to notice a change and
what goes unnoticed; what is redacted, and by whose rules; for each of the eight properties its test and, for
2, 4 and 6, how you know it fails without what it guards; the trial's numbers as a table; what the later unit
(the tool) can rely on, as the list of functions it will call; the places left open; the checks with exit
codes and the case count; what you did not verify.
