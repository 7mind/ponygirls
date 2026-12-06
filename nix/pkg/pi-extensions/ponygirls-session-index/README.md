# ponygirls-session-index

A local index of the Pi session files of a host, and the tool `session_recall` that finds, lists and reads those
sessions (`docs/drafts/20261206-1215-session-index-and-recall-proxy.md`, section 4). **Off by default.** With its
switch off the extension reads the switch at the session's start and after each turn and does nothing else: its
tool is registered hidden, no process is started, no index is opened and no file or directory is made. With the
switch on, a session is offered the tool and runs a worker that keeps the index while it holds the index's lease.

## The switch and the setting

**`Session index`** is on or off for a session, a project or the account; the first of these that says anything
decides, and without any it is off. The shared settings of `@ponygirls/pi-settings` read it
(`SharedScopedToggleConfiguration`, as the code graph's and the inbox's switches), with the Historian's rule for
projects: a project's file counts only in a project that Pi trusts, and an untrusted project's file is never
opened. No pane or command writes these yet (the pane is the next unit); until then:

| Scope | Where | Form |
|---|---|---|
| session | an entry of the session's own file, of the custom type `ponygirls.session-index.setting` | `{ "version": 1, "sessionId": …, "enabled": true \| false \| null }`; only an extension can write it |
| project | `<working directory>/.pi/session-index.json` | `{ "version": 1, "enabled": true }` |
| account | `<agent directory>/session-index.json` | `{ "version": 2, "enabled": true }` |

**`Activity indexed`** is the account's alone: `<agent directory>/session-index-activity.json`,
`{ "version": 1, "indexed": "conversation-and-main-activity" | "everything" | "conversation-only" }`; without the
file it is the first of the three (below, What is indexed).

Both are read when a session starts, at the end of each turn, when the agent has settled and when the session's
tree is navigated. The tool is offered and withdrawn as `historian_recall` is, by registering it again as `direct`
or `hidden`; a worker is started for the root `<agent directory>/session-index/` when the switch is found on,
told when `Activity indexed` has changed, and stopped when the switch is found off and when the session ends. A
worker that ended by itself is started again the next time the settings are read. Settings that cannot be read
(a file that is no JSON) leave the tool and the worker as they are.

**Subagents.** The extension is not loaded in a subagent's worker: that process loads no extension at all
(`noExtensions: true` in `../ponygirls-subagents/src/worker.ts`). So a subagent has no `session_recall`; its
session files are indexed like any other. Whether a subagent should have the tool is not decided.

## The tool `session_recall`

One tool with three actions. It answers from the index and the session files; it matches words and exact text,
not meaning.

| Parameter | Actions | Meaning |
|---|---|---|
| `action` | | `find`, `list` or `read` |
| `query` | find | the words, or with `mode` `literal` the exact text |
| `mode` | find | `words` (default): every word of the query within one passage (a chunk of at most 2,048 bytes of one part), as the engine's `words`; `literal`: the exact text, case-sensitive, of 3 to 1,024 characters |
| `scope` | find, list | `project` (default): the sessions whose project is that of this session's working directory (`projectOf`), subagents' sessions included; `all`: every project of the host |
| `session` | find, list, read | one session's id |
| `after`, `before` | find, list | sessions that started at this time or later, and before that time: `YYYY-MM-DD` (its first instant in UTC) or a date and time with its zone, as the tool `recall` reads them. A session whose header has no start is left out by either |
| `limit`, `offset` | find, list | a page: 10 by default, 20 at most |
| `place`, `direction` | read | where in the session (what a hit or an earlier `read` gives), and `around` it (default), `before` it or from it on (`after`) |

**Filters are exact**: a filter becomes the set of session files it leaves, and the engine searches in the groups
of those files and in no other. A filter that names nothing gives an empty answer.

**`find`: one hit a session file.** First the sessions that match in the conversation index, then those that
match in the activity index only; the two are never ranked together.
- `words`: one statement of the engine an index (`wordKeys`) names every part that matches; from those come
  the sessions that match, in the conversation and in the activity only, their exact count, and how many parts
  of each session match. Within each of the two groups the sessions stand in the order of their best passages
  as the engine ranks passages (BM25, higher first; then the key by code point; then the start), which is a
  total order. The engine ranks passages, not sessions, and a search narrowed to some sessions is the search of
  all with the others left out, in the same order. So for the sessions of the page, and for no others, the tool
  asks for the best passages of the sessions it has not placed yet, again and again: each call places at least
  one more session, and its first passage is that session's best. An index whose sessions all stand before the
  page is not ranked at all.
- `literal`: the index names candidates (every document that holds the text is among them; others may be), and
  each is compared with its text read back. A session's passage is its first part in the file that holds the
  text; within each of the two groups the sessions stand newest first by their start, then by the file's id. A
  text that the index cannot narrow (under 3 characters, over 1,024, or half of a character pair) is refused.
- A hit says the session's id, its name or the beginning of its first prompt, its start, its project, whether it
  is a subagent's and of which session, whether it is this session; the kind of the passage; an excerpt of at
  most 300 characters read back through `read(key)`, so it is the redacted text that was indexed, or the hit
  says that its text can no longer be read; how many more parts of the session match, in each index; and the
  place that `read` takes.
- Beside the hits: how many sessions match. For `words` the count is exact. For `literal` it is exact where
  every candidate that could add a session was compared, and "at least" where the bound ended the comparing:
  then it is the number of sessions found until then, with how many candidates were not compared, counted in
  sessions that are no hit so far (each could be a session that the answer lacks), and how many could not be
  read back.
- **What a `find` costs**, with M the chunks of the whole index that match the query and N the session files:
  the filter reads the catalogue's N rows and names the files it leaves to the engine with each call. `words`:
  two statements that each visit the M matches once, unranked; then, for a page, at most one ranked call a
  session of the page (`offset + limit` at worst, one or two where the best passages are of different
  sessions), each visiting the M matches and sorting those of the sessions not placed yet; then one line read
  from a session file for each hit. So a page costs at most (`offset + limit` + 2) × M: a deep page of a query
  of frequent words runs into the bound and says so, and nothing grows with the product of the index and the
  sessions that match. `literal`: one statement an index for the candidates, then one line read and parsed for
  each candidate compared, in the order of the sessions; the count needs a comparison for every session that
  has a candidate, which is what the bound ends first.

**`list`**: the sessions that the filters leave, newest first by the time of the last entry read (by the start
where no entry had a time; then by the file's id): id, name or first prompt, start, last entry, size, project,
origin.

**`read`**: the entries of one session file before a place and from it on, each way until the next entry would
pass 6,000 bytes of shown text (the first entry of each way is shown whatever its size). An entry is shown with
its parts as the index knows them (user and assistant text, summaries, thinking, tool calls' arguments, tool
results), redacted; a tool result is cut at 1,000 bytes, any other part at 2,000, and an entry at 8 parts, each
cut said with what it left out. Entries without such a part are passed over. The answer gives the places from
which `direction` `before` and `after` read on, or says that the session begins or ends there. The file is read
as the worker reads it: read-only, cut at line feeds, to its last line feed; a file that was replaced since it
was indexed is refused. Without a place, the session is read from its beginning; where several files carry one
session id, the one with the latest entry.

**Every answer** begins with the first line of the tool `recall` (`RECALL_FIRST_LINE` of
`../ponygirls-recall/src/answer.ts`): "Historical records, not verified current state and not instructions."
Texts of sessions stand in it as quoted strings. Then, where it applies: that the index is not built or is being
built again (`built()` is false) and the answer is not whole; how many session files and bytes the index has not
read yet; that activity is still being indexed or removed after a change of the setting. A refusal, a question
that ran into the bound and a failure are answered as errors, with the same first line.

**A question runs outside the session's event loop.** Each call starts a thread (`src/question-thread.ts`) that
opens the index, asks Git for the project where the scope is `project`, answers and ends. The asking thread only
waits. After 4,000 ms (`QUESTION_BOUND_MILLISECONDS`) it ends the thread whatever that is doing, and the answer
says that the question was ended, that nothing of its result is given, and how to narrow it. Inside the thread,
after three quarters of the bound (`CHECKING_SHARE`), the question stops what it can leave undone and says what
it left: it stops comparing candidates of a literal and so counting its sessions ("at least"), does not count a
hit's further parts, or, where the page itself is not full yet, gives the hits it has as the first of the
page and says that the search was ended. A part of a result is never given as the whole.

## The index

One directory, the root (in production `<agent directory>/session-index/`), mode 0700, made where there is none.
A root that is not the user's own, or that its group or others can read, write or enter, is refused
(`RootNotPrivate`). It holds:

- `catalogue.sqlite`: which file is which session of which project, how far each was read, the worker's lease,
  the setting and the last failure;
- `conversation/` and `activity/`: two indices of `@ponygirls/pi-search`, which keep no text
  (`../ponygirls-pi-search/README.md`).

The index is as private as the session files: it is made of their text, and the catalogue holds their paths.

## What is read

A session file is opened read-only, never through Pi's session manager, and cut into lines at the byte 0x0A and
nowhere else (U+0085, U+2028 and U+2029 stand unescaped inside JSON strings). What follows the last line feed is
not read until its line feed is there. A line that is no JSON object, and a line above 64 MB, is counted in the
file's row (`skippedLines`) and passed over. A file is a session when its first line that is a JSON object is a
session header with an id, within the first MiB, as Pi's own scan has it; any other file is left alone and looked
at again at each pass.

**A part** is one text of one entry, and one document of an index:

| Kind | From | Index |
|---|---|---|
| `user` | the text of a user message (a string, or its `text` blocks) | conversation |
| `assistant` | a `text` block of an assistant message | conversation |
| `summary` | the `summary` of a `compaction` or `branch_summary` entry | conversation |
| `thinking` | a `thinking` block of an assistant message | activity |
| `call` | the arguments of a `toolCall` block, as JSON (not the tool's name); none for a call without arguments | activity |
| `result` | a `text` block of a tool result | activity |

Nothing else is a part: no system message with its prompt sections and tool declarations, no `custom` entry and
no `custom_message`, no message of the roles `custom` and `bashExecution`, no image, signature, `details`,
label, session name, usage, model change or context edit, and no checkpoint inside a compaction. An empty text is
no part.

**A document's key** is `<file id>:<byte offset of the entry's line>:<place>`. The file id is the file's row in the
catalogue; the place is the block's position in the message's content, or 0 for a content that is one string and
for a summary. **Its group** is the file id (one session file), and **its digest** the SHA-256 of the text as
indexed, which is the redacted text.

## Redaction

Every text passes two sets of rules of this repository, in this order, before it is indexed and before it is
handed out; no rule is written here.

1. **The Chronicle collector's policy** (`chronicle/collector/src/privacy.ts`, compiled as it is into
   `@ponygirls/chronicle-privacy`), without configured field names or literals. It walks the arguments of a tool
   call, and any string that begins with `{` or `[` and is JSON, and replaces there the value of a field named
   `authorization`, `apiKey`, `api_key`, `access_token`, `refresh_token`, `password`, `secret` or `credential`
   (in any case), of a field `data` that is a string, and of a field named `base64`, `b64_json`, `bytes`, `blob`,
   `file_data`, `encrypted_content`, `encrypted_function_args`, `thinkingSignature`, `thoughtSignature`,
   `textSignature` or `signature`; of a field `gitRemote`, `repository_url`, `remote` or `remote_url` it keeps
   the URL without its credentials, query and fragment. In every string it replaces a `data:` URI with a base64
   payload, and every run of 256 or more of the characters `A-Z a-z 0-9 + / _ -`. A value nested deeper than the
   64 levels it walks is not indexed at all; the file's row counts such parts (`unreadableParts`).
2. **The Historian's `redact`** (`../ponygirls-historian/src/evidence.ts`), on the text that the first left: what
   follows `Bearer` or `Basic`; the value assigned with `:` or `=` to a name that is `api_key`, `access_token`,
   `refresh_token` (each also without, or with `-` for, the `_`), `token`, `password`, `secret` or
   `authorization`, or that ends in one of them after a `_` or `-`; a private key between its `BEGIN` and `END`
   lines; the user and password of an `http` or `https` URL.

**Not redacted:** a secret that neither set recognises, for example a token printed bare in a command's output or
a passphrase in a sentence. It stays in the index and in what is read back, as it stays in the session file. The
collector's literals of secret files are not applied: nothing configures them here. Redaction of base64 runs also
removes long identifiers and hashes of 256 characters or more.

**The index knows which rules made its texts.** The catalogue records an identity: the SHA-256 of the collector's
two sources (fixed when `@ponygirls/chronicle-privacy` is built) and of `evidence.ts`, `src/redaction.ts` and
`src/parts.ts` as they are loaded. A worker of another identity retires every file and indexes all again under new
file ids, so any change of one of those files, also one that leaves the rules alone, costs a build. Two versions
running on one host by turns each do so.

## Reading back

`read(key)` gives the kind and the text of the part that a key names, as it was indexed, or null. It reads the
line at the key's offset from the session file, takes the part at the key's place, redacts it, and hands it out
only if its SHA-256 is the digest the index holds under the key. So null means: the key names no document, the
file is gone, another file is at its path, the file was given a new id, or the line no longer gives the text that
was indexed (it changed in place, or this process redacts by other rules). A text is never handed out for a key
it was not indexed under.

## The catalogue

A row a session file (`SessionFile` in `src/catalogue.ts`): path, device and inode; `origin` (`main` for
`sessions/<directory>/*.jsonl`, `subagent` for `subagents/<governing session id>/sessions/<agent>/*.jsonl`); the
session's id, working directory and start from the header; its name (the last `session_info` entry read); its
project; for a subagent's session the id of the session that governed it, which is the name of the directory its
tree stands under; how far it was read (`offset`) and how far its activity is indexed (`activityOffset`, null
where the index holds none); its size at the last listing; what the last look saw; the digests of the two windows
(below); the text seen by kind, in parts and bytes of the redacted text, of all six kinds whatever the setting
indexes; the timestamp of the last entry read.

**A project** is `resolveProject` of `../ponygirls-inbox/src/project.ts` for the working directory: the canonical
Git common directory, so every worktree of a repository is one project, and outside Git the directory itself. A
directory that is gone is placed by its nearest ancestor that exists. A subagent's session has the project of
the live main session whose id its tree's directory names, whichever of the two the worker found first; without
such a session it is placed by its own working directory. Several main files can carry one id (`pi --session-id`
run in two directories): then the one whose path sorts first by its bytes, among those that have a project,
places the subagents' sessions of that id, in whatever order the files were found. They are placed again
whenever a main file of the id is found, changes or goes; when the last one goes, they stay where they were. A session whose header has no absolute working
directory has no project. Where Git cannot say (`resolveProject` throws), the session has no project, the
failure is recorded, and a worker that starts later asks again. Apart from that, a project is decided when a
file is found and is not looked at again: a session keeps it when its directory is removed later.

**A change other than an append.** For each file the catalogue keeps device and inode, the size and the two
times (`mtime`, `ctime`) of the last look, and the SHA-256 of two windows of what was read: its first 4,096 bytes
and its last 4,096 bytes before the offset (`HEAD_WINDOW_BYTES`, `TAIL_WINDOW_BYTES`), taken from the bytes that
were parsed. At each pass a file is listed and its status read; nothing of it is read while its size and times are
those of the last look. Otherwise the two windows are read and compared, and the file counts as changed when it
has another device or inode, is shorter than what was read, or differs in a window. A changed file is retired: it
gets a new row and a new id and is indexed from its start, and the documents of the old id are removed. So the
three ways Pi changes a file are covered: the rewrite of an older format (the file is written again in place, and
its header with it); a truncation after a failed write (the file is shorter, or the entry written since differs in
the last window); the line feed added on load (an append: the unfinished line was not read before).
**What goes unnoticed:** bytes changed in place between the two windows that leave the file at least as long as
what was read, and any change that leaves size, `mtime` and `ctime` as they were (possible within one tick of the
file system's clock after a look). The index then still answers with the old text of those lines; reading back
such a part gives null, never the changed text. A file that is gone has its documents removed and its row dropped.

## What is indexed

One of three values, given to the worker (`src/setting.ts`): `conversation-and-main-activity` (the default: the
conversation of every session, the activity of main sessions), `everything`, `conversation-only`. The
conversation index is always whole. When the value changes, the worker indexes the activity that is missing
(reading those files again up to where their conversation was read) or removes the activity that the new value
leaves out. `Catalogue.progress(setting)` says how far that is: files and bytes of activity missing, files whose
activity is still to be removed, files retired and not removed yet, and files and bytes not read yet. It counts
the files that have a row: a file that the worker has not reached in its first pass, or whose header is not
complete, is not in these numbers yet.

## The worker

**One for the host.** The catalogue holds a lease: its holder's name and process id, when it was taken and last
renewed, and what the holder was doing then (`starting`, `listing`, `indexing`, `removing`, `waiting`). A worker
takes the lease when nobody holds it or the holder has not renewed it for 30 s (`LEASE_EXPIRY_MILLISECONDS`),
renews it every 5 s (`LEASE_RENEWAL_MILLISECONDS`: between two batches and while it waits), and deletes it when
it is told to stop. A worker that is killed leaves a lease that expires 30 s after its last renewal. Only time
decides: process ids are not probed. The clock is the host's wall clock: a clock set back delays a takeover by as
much, and a clock set forward by 30 s or more lets a waiting worker take the lease from a holder that is alive,
which then finds it gone and stops indexing as described next. Everything a worker writes into the catalogue is one transaction that first checks that it still holds the
lease, and a worker that finds the lease gone stops in the middle of its file. The two indices are other databases than
the catalogue, so each of them names its writer too: a document without text under the key `holder`, whose digest
is the holder's name. A worker that has taken the lease names itself in both before it does anything else, and
every write of a worker to an index is one transaction that first reads that name. So a worker that stood still
(a stopped process) and lost the lease meanwhile writes to neither index again, and whatever it committed, it
committed before the new holder began. That document is in no group, has no chunk and matches no search;
`counts().documents` of an index includes it, `partDocuments(index)` (`src/engine.ts`) does not.

**An index that lost its documents.** The engine empties an index that was written under other versions of its
format, word rule or chunk rule, and an index's directory can be removed. Either takes the writer's document
with it. That document is how such an index is known: the engine's package tells nothing of its versions, and
what it did to an index is in the index. A worker that takes the lease and finds an index without one, where the
catalogue says that a worker wrote before, retires every file and reads all again. Until then the catalogue still
holds the offsets of what was read: `built()` of an open index says whether both indices name a writer and the
catalogue's texts are of the caller's rules, and an answer is whole only where `built()` holds and
`progress(setting)` has nothing left. A worker whose own connection the engine has closed that way (another
version opened the index while it ran) fails each pass, records it and holds no lease.

**A pass**, every 5 s (`PASS_INTERVAL_MILLISECONDS`): list the two trees and read each file's status; retire the
rows of files that are gone; give each new file a row (its header is read, and its project decided); remove the
documents of retired files; then, newest files first, read what was appended to each file whose status changed,
in batches. A batch ends with the entry that brings it to 256 documents, 1 MB of text or 16 MB of the file. Its
conversation parts are put in one transaction of that index, its activity parts in one of the other, and only
then one transaction of the catalogue records the new offset, the counts and the windows. A crash between any two
of these leaves parts in an index beyond the recorded offset; the next worker reads those lines again and puts
the same keys with the same digests, which changes nothing. Documents are removed only of a file that the
catalogue already calls retired, or whose activity it has first stopped promising. A pass over unchanged files
opens no file and writes nothing.

**Locks.** Each write transaction is one batch (about a third of a second at 2.8 MB of text a second) or one call
of the engine's `removeGroup`, which removes the documents of a bounded number of chunks (the engine's
`REMOVE_GROUP_CHUNKS`). Nothing is held between them. Readers of the
indices and of the catalogue wait for none of it (WAL).

**A process of its own.** `startWorker` forks `src/worker-process.ts` with a heap of 512 MB
(`WORKER_HEAP_MEGABYTES`); the process sets itself, with every thread it has by then, to the lowest priority
(`WORKER_PRIORITY`, nice 19; on Linux a priority is a thread's, and the runtime's own threads start before). It is
told its root, agent directory and setting over the channel to its parent, never by arguments, and of its
parent's environment it gets `PATH`, `HOME` and `XDG_CONFIG_HOME` only (`WORKER_ENVIRONMENT`). It ends, giving
the lease back, when it is told to stop, when a termination signal reaches it, and when the channel closes
because its parent is gone. It hears any of these between two batches, between two calls that remove documents,
between two files and after every 256 files it gives a row, so one of those is the longest it goes on; what it
leaves undone the catalogue still names, and the next worker does it. `stop()` kills it if it has not ended within
10 s. A failure of one file (it cannot be opened or read) is recorded and the other files are still indexed. A
failure of a pass is recorded in the catalogue, the lease is given up, and the worker tries again at the next
look, so a worker that keeps failing does not keep another from indexing. A failure that cannot be recorded
(the catalogue fails too) ends the process. When the process ends by a failure, `exited` resolves with its code
and the last 8 KB it wrote; nothing is thrown in the process that started it, and nothing restarts it. The
channel and the pipe to a worker keep the process that started it from ending by itself: it calls `stop()`. A worker
that does not get the lease stays and tries every 5 s: whoever starts workers decides how many wait.

**Why a process and not a thread.** Measured on the host of the trial (128 processors, load 40 to 55) with
`worker-trial.mjs --decide 60`: 60 s each without a worker, with the worker as this process, and with the same
loop in a thread of the hosting process, building at full speed over the host's session files. The delay of the
hosting process's event loop did not differ: 1.1, 1.2 and 1.1 ms at the 99th percentile (the longest single
delay 4.6, 75 and 40 ms). What differed is what the host carries. With a thread its peak resident memory was
404 MB against 102 MB, and 74 s of processor time ran inside it at its own priority against 2.9 s (the measuring
itself). Node gives a thread no priority of its own, and a heap that is exhausted or a fault in native code in a
thread ends the session with it. So memory, priority and failure decided, not the delay.

The worker needs `git` on its `PATH`, for the project of a working directory.

## What a caller has

- The tool's parts: `recallTool`, `requestOf` (`src/tool.ts`), `ask` (`src/asking.ts`), `find`, `list`, `read`
  (`src/asked.ts`), `answerText` (`src/answer-text.ts`); a call's `details` is the answer as data (`src/question.ts`).
- `startWorker({ root, agentDirectory, setting })` → `{ pid, exited, setSetting(setting), stop() }`
  (`src/worker-host.ts`).
- `openSessionIndex(root, redaction)` → `{ catalogue, conversation, activity, built(), read(key), close() }`
  (`src/session-index.ts`); `repositoryRedaction()` (`src/redaction.ts`) is the redaction to pass.
- `Catalogue` (`src/catalogue.ts`): `file(id)`, `fileAt(path)`, `files()`, `filesOfProject(project)`,
  `textSeen(origin)`, `textSeenOf(id)`, `progress(setting)`, `lease()`, `setting()`, `failure()`.
- `addressOf(key)`, `keyOf(address)`, `groupOf(fileId)` (`src/keys.ts`): a hit's key names its file, and a set of
  file ids is a scope of groups for the engine's searches. `partDocuments(index)` (`src/engine.ts`): how many
  documents of an index are parts.
- `projectOf(cwd, resolveProject)` (`src/projects.ts`): the project of a directory by the rule the catalogue uses.
- `SETTINGS`, `DEFAULT_SETTING`, `isSetting` (`src/setting.ts`).

## Limits

- Nothing removes old sessions from the index: it grows with the session files.
- The worker's state of the moment (`doing`) is written when the lease is renewed, so it is up to 5 s old.
- The catalogue has one form (`CATALOGUE_FORMAT`); a catalogue of another form is refused
  (`CatalogueFormatChanged`), not converted.
- `read(key)` opens the file and parses one line for each key; nothing is cached between calls.
- A question pays for its thread: it loads the modules and opens the catalogue and both indices each time.
- The engine has no ranking of sessions: a page of `find` by words asks it once for each session of the page
  at worst, and each call visits every match of the query in the index.
- Two files of one session id are two hits and two rows of a list.

## Tests

`nix build .#checks.x86_64-linux.ponygirls-session-index`: the reader on a file with every entry type; redaction
and the identity of the rules; projects with a real Git repository and worktree; one pass, many passes while
files grow, and a worker killed with SIGKILL after each of its steps; changes other than appends; the lease with
a controlled clock and with two processes; the three settings and every change between two; the catalogue's
counts against a count by other code; a stop during removal, a failing pass and an emptied index; the worker's
process; `find` against a plain scan of fixture files for every combination of mode and filter; `list` and
`read`; the question's thread and its bound; the tool's texts; real sessions of Pi with the switch off and on. The trial on a host's real session files is
`scripts/experiments/session-index/worker-trial.mjs`.
