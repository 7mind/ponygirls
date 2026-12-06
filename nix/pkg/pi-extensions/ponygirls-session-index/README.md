# ponygirls-session-index

A local index of the Pi session files of a host (`docs/drafts/20261206-1215-session-index-and-recall-proxy.md`,
section 4). This directory holds what keeps the index: a reader of session files, a catalogue, and one worker for
the host. **It registers nothing yet**: no tool, no setting, no command, and it is not in the extension list. The
tool `session_recall`, the switch and the wiring into a session are the next unit and call what is described under
"What a caller has" below.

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

## Tests

`nix build .#checks.x86_64-linux.ponygirls-session-index`: the reader on a file with every entry type; redaction
and the identity of the rules; projects with a real Git repository and worktree; one pass, many passes while
files grow, and a worker killed with SIGKILL after each of its steps; changes other than appends; the lease with
a controlled clock and with two processes; the three settings and every change between two; the catalogue's
counts against a count by other code; a stop during removal, a failing pass and an emptied index; the worker's
process. The trial on a host's real session files is
`scripts/experiments/session-index/worker-trial.mjs`.
