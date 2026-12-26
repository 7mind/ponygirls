# ponygirls-session-index

A local index of the Pi session files of a host, and the tool `session_recall` that finds, lists and reads those
sessions (`docs/drafts/20261206-1215-session-index-and-recall-proxy.md`, section 4). **Off by default.** With its
switch off the extension reads the switch at the session's start and after each turn and does nothing else: its
tool is registered hidden, no process is started, no index is opened and no file or directory is made. With the
switch on, a session is offered the tool and runs a worker that keeps the index while it holds the index's lease.
Where the account's search settings name an embedding service, the worker also embeds the conversation, and the
tool's mode `hybrid` ranks by meaning (below, Search by meaning); the extension has no switch of its own for it.

## The switch and the setting

**`Session index`** is on or off for a session, a project or the account; the first of these that says anything
decides, and without any it is off. The shared settings of `@ponygirls/pi-settings` read it
(`SharedScopedToggleConfiguration`, as the code graph's and the inbox's switches), with the Historian's rule for
projects: a project's file counts only in a project that Pi trusts, and an untrusted project's file is never
opened. A trusted project's file must be the project's own: where `.pi` is not a real directory or the file not
a real file (a link to somewhere else), the switch cannot be read. The settings pane writes it (below, The panes):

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
told when `Activity indexed` has changed, and stopped when the switch is found off and when the session ends; the
tool is withdrawn with the session. A worker that ended by itself is started again the next time the settings are
read, three times a session at most (`WORKER_RESTARTS`): a worker ends by itself where it cannot work (a root
that is refused, a catalogue of another form), and would again. What it said is shown as a warning where the
session has a user interface, and the tool's answer says why it has none. Settings that cannot be read (a file
that is no JSON) leave the tool and the worker as they are.

**Subagents.** The extension is not loaded in a subagent's worker: that process loads no extension at all
(`noExtensions: true` in `../ponygirls-subagents/src/worker.ts`), so it has no `session_recall` of its own; its
session files are indexed like any other. The subagents extension can let a child call tools of the governing
session that its policy's `allowedTools` name. Whether `session_recall` can reach a child that way was not
examined; nothing here arranges or prevents it, and a call that came that way would be answered as the
governing session's (its working directory, its file as "this session"). Whether a subagent should have the tool
is not decided.

## The panes

`/session-index` (or `/session-index status`) opens the status pane, `/session-index settings` the settings pane;
either command given again closes its pane. Outside the terminal interface each says its rows as text: as a
notification where Pi delivers one (an RPC client), on the process output where it does not (a print or JSON
run, where Pi sends it to the standard error). The `/pony` overview lists the entry `Session index`; its summary
is what the session holds (the switch as it was last read, the setting, its worker) and reads no file.
Nothing of the panes runs before a command or the overview asks, and nothing stays subscribed after a pane has
closed: the end of the session and a new session close an open pane, and are listened for only while one is open.

**How a pane reads.** The session's own process reads the two settings (small files, and the session's entries).
The catalogue and the sizes of the index's files are read in a process of its own, as a question of the tool is
(`inProcess` in `src/asking.ts`, with `src/pane-thread.ts`), under a bound of 2 s (`PANE_READ_BOUND_MILLISECONDS`)
that the host's clock brings (`WALL_CLOCK`, which a pane passes as the tool does; a test's clock is its own):
on the trial's host a catalogue of 13,403 session files took 227 ms to read inside one process (350 ms at the
longest of 20), it grows with the session files, and a read waits up to 5 s for another connection's lock. So
opening a pane keeps the session's process busy for about 1.5 ms (5.1 ms at the longest of 20, load 35 to 55),
and the pane has its facts after about 0.5 s (0.8 s at the longest). Those figures are of the catalogue alone,
measured before the status pane had its fact `Meaning`: its reading also opens the conversation index and,
where a file of a graph is on disk, maps it and counts the vectors newer than it (on a fixture of 10,800
passages with 9,776 vectors newer than the graph, 24 ms more inside one process; not measured on the trial's
host). A reading that is not there at the bound is ended, and the pane says `not read in time` in place of the
facts; one that fails says what the reader said.
The reader opens the catalogue for reading only (`readCatalogue`) and makes nothing: where the directory, the
file or its tables are not there, the pane says `no catalogue yet`. A file without a table (empty, or made by a
worker that was interrupted before its first transaction) is known from its own first bytes and is not opened,
since the engine would put its write-ahead log beside it. Beside a catalogue that has its tables and that no
process has open, the engine does put the two files of the log back (`catalogue.sqlite-wal`, `-shm`) and leaves
them. The figures are of one moment (one read transaction)
and are read when a pane opens and after a save; an open pane does not follow the worker.

**Off reads nothing.** While the switch is off for the session, the status pane shows `State` and `Switch`, the
settings pane says `not read: the session index is off in this session` where it would show figures, and neither
starts the reading's process, opens the catalogue or makes a file, also beside an index that other sessions keep.

**The status pane** is a facts pane (`FactsView`); `d` shows the same facts as the text that a print run gets.

- `Error`, first, and the title then reads `attention`. Two things are errors. A worker of this session that
  ended by itself (a root that is refused, a catalogue of another form), while no worker of the session runs:
  what it said, and whether another one is started. And the failure that the catalogue holds: the catalogue
  keeps the last failure only and never clears it, and a worker records one for a pass that failed (it then
  gives the lease up and tries again 5 s later) as well as for one file or one directory's project (it then
  goes on). So the pane shows it, as `failed 4m ago: <what was recorded>`, while nobody holds the lease or the
  failure is not older than the present holder's taking of the lease; an older one is of an earlier worker.
  A limit of that: once the last worker has stopped and given the lease back, the last failure is shown again,
  however old (its age is said), until a worker takes the lease.
- `State`: the switch as the session's entry, the project's file and the account's file say now, with the scope
  that decides; then whether this session is offered the tool. A session follows the files at the end of its
  next turn: until then the fact says so. While the file of `Activity indexed` is faulty, a session whose
  switch is on keeps its tool and its worker as they are until the file is repaired or a value is saved;
  switching off is carried out at once. The fact says the first of these where the session has no tool.
- `Indexes`: what the account has the index hold. Where the worker last began a pass under another value, that
  is said: the holder of the lease may be another session's worker, which follows at the end of that session's
  next turn. Where the setting's file is faulty, its fault, and the value that this session last gave its worker.
- `Indexed`: of the session files that have a row, those read in full (nothing of them left to read); and the
  text counted in what was read, of whichever file, that the setting indexes (`textSeen`). While activity is
  still to be added or removed the index holds less or more than that.
- `Waiting`: `nothing`, or what `progress(setting)` has: files with bytes not read and those bytes; files whose
  activity is to be added, with the bytes to read again (in a first build every main session that is not read
  yet is among them, with its header: so `progress` counts); files whose activity is to be removed; files that
  are gone or changed and not cleared yet. A file whose last line is not finished waits with that line.
- `Meaning`: how far the search by meaning is (below, The state, for a pane), read after the catalogue in the
  same process and under the same bound, and only where the status pane reads the index at all: off, and
  before any catalogue, nothing of it is opened and the pane has no such fact. The settings pane does not ask
  for it and reads the catalogue alone. It opens the conversation index as a question does, which adds the
  engine's own tables to an index that lacks them. Its segments, in this order, each left out where its datum
  is not there:
  - without an embedding service in the account's search settings: `off · no embedding service in the search
    settings`, and nothing else; where the settings cannot be read, the reader's reason in the fact's place;
  - how far the embedding is: the passages of now, and beside them the worker's own record, never a count of
    the pane's. `339,004 passages · 127,604 not embedded 40s ago`: the first number is the passages now; the
    second is the worker's last count of the passages without a vector, with that count's age. They are two
    segments because they are of two moments: the count is no part of the passages (after session files were
    removed the fact can read `88 passages · 178 not embedded 40s ago`). While it embeds, the worker counts
    again at most once a minute; where no worker embeds the count keeps its age.
    `339,004 passages · how many have a vector is not counted yet` before the worker has counted.
    `339,004 passages embedded`, one figure, only where the record says complete with a count of none and
    said so from before the passages were counted until after, with no write of `complete` between (as a
    question checks it); where the worker wrote meanwhile, the two segments stand, `… · 0 not embedded 40s
    ago`. `embedding complete · 339,004 passages · 12 could not be embedded 40s ago` where such a record
    holds a count: those passages cannot be embedded;
  - `mode hybrid has nothing to rank with yet` while no model is adopted or no graph is saved; where the graph's
    addon cannot be loaded or the service cannot be asked as the adopted model, that reason instead. While no
    file of a graph is on disk this is all the fact says after the count: the engine tells the adopted model
    only with a count of every vector newer than the mapped graph, which a pane does not pay for no graph;
  - `model <name>, <dimensions> wide`: the model the index adopted (a name over 24 characters is cut). Another
    model than before has no words of its own: the worker's one request that was answered as another model
    is a failure it records (the `Error` below) until its next step has adopted that model, and from then the
    fact reads as embedding under the adopted one, with nothing to rank with until a graph is saved under it;
  - `graph of N vectors saved 40s ago`, by the time of the saved graph's file, and `M not in it yet`: the
    vectors newer than the saved graph. A question ranks up to 4,096 of them one by one and is made without
    the rest (below, the search by meaning); the fact does not say how many those are.
  The two ages of this fact have one unit from an hour on (`2h ago`), which keeps the count to one line of 60
  columns. With the mockup's figures the fact is two lines at 100 columns; a model's name of over 21
  characters with a width of four digits, counts of a million and more, or the reason why the service cannot
  be asked as the adopted model make it three.
  A failure of embedding stands while the worker's record holds one (the worker clears it when a request
  succeeds): it is an `Error` fact, `embedding failed 2m ago: <what was recorded>`, and the title reads
  `attention`; `Meaning` reads as it otherwise does.
- `Worker`: whose worker holds the lease (this session's, by its process id, or another session's), or that
  nobody does, or that the lease was not renewed for 30 s; what the holder was doing at its last renewal, and
  when that was. `idle` is the worker's `waiting`. `first build` stands exactly while no pass has begun or no
  file was settled yet, `indexing` afterwards: the catalogue records the setting when a pass begins and nothing
  when one ends. The fact has no count of its own: `Indexed` carries the numbers.
- `Index`: the directory, and the sizes of the files under it added up.

**The settings pane** is the shared pane of three scopes (`ScopedSettingsView`).

- `Session index` is the switch: a session's entry, the project's file and the account's file, in the forms of
  the table above; `r` takes a scope's value back (the entry then says `null`, a file `{ "version": … }`). In a
  project that Pi does not trust the project tab is closed and the project's file is not opened. Where the
  switch cannot be read (a file that is no JSON or of another form, a trusted project's file that is a link),
  neither pane opens, and the command says the reader's reason. The row's description says that a saved change
  applies to this session at once, or, while the setting's file is faulty, the sentence above on what a session
  then keeps.
- `Activity indexed` is the account's setting, a row that is closed on the tabs session and project. Enter opens
  Pi's selection dialog with the three values. A save writes `session-index-activity.json`; taking the value
  back removes the file. A file that is a symbolic link is the host's: its value is shown as managed, the row
  is closed on the global tab too, and nothing writes it. A file that cannot be read or is of another form is
  shown with the reader's reason, in the pane and in the text outside the terminal interface, and stays as it
  is until a value is chosen and saved, which replaces it. The row's note and description give what is left of
  a change as `progress` has it, and only where the value the row shows, a choice staged on the selected tab
  included, is the value the index was read for: after a change of the file from outside, and for a staged
  choice, they say nothing of what is left.
- **The figures of the value list are counted on the host.** Each value shows the text it indexes of what the
  worker has seen: the conversation of every session for `none`, with the activity of the main sessions for
  `main sessions`, with all activity for `every session` (`textSeen('main')` and `textSeen('subagent')`, which
  count every kind whatever is indexed). Where files wait, the list says of how many files the figures are and
  how many have more to read (`counted in 3,180 session files; 9,875 of 13,055 have more to read`): a file is in
  the figures from its first text on, also while more of it waits (`filesWithText`). Where no value has a
  figure, the reason is said once for all three, in the row's description, beside the list's name and in the
  text outside the terminal interface: `not measured yet` without a catalogue and before any text was counted,
  `not read: the session index is off in this session`, `not read in time`. No size on disk and no time to
  build is shown for a value: neither is measured.
- **A saved change is carried out at once in this session**, by the function that follows the settings at the
  end of a turn (`reconcile` in `index.ts`), called after every save, also one that failed halfway: the tool is
  offered or withdrawn, the worker started, told or stopped. Then the index is read again for the pane. Other
  sessions follow at the end of their next turn.

## The tool `session_recall`

A UUID session gets a profile-local reference such as `#17` in results and read calls. Supply it unchanged, including
`#`: a plain `17` is a custom Pi session ID. Original UUIDs still work. These references are for Pi tools, not
`pi --session-id` or Chronicle; the session files, index and quoted passages keep their original identifiers.

One tool with three actions. It answers from the index and the session files. The modes `words` and `literal`
match words and exact text, not meaning; the mode `hybrid` ranks the conversation by meaning and by words
together, where the account has an embedding service (below, Search by meaning).

| Parameter | Actions | Meaning |
|---|---|---|
| `action` | | `find`, `list` or `read` |
| `query` | find | the words, or with `mode` `literal` the exact text, taken as written: spaces count, and three spaces are a text to look for; with `mode` `hybrid` a question or a description in a sentence |
| `mode` | find | `words` (default): every word of the query within one passage (a chunk of at most 2,048 bytes of one part), as the engine's `words`; `literal`: the exact text, case-sensitive, of 3 to 1,024 characters; `hybrid`: a ranking of the conversation by meaning and by words (below, Search by meaning) |
| `scope` | find, list | `project` (default): the sessions whose project is that of this session's working directory (`projectOf`), subagents' sessions included; `all`: every project of the host |
| `session` | find, list, read | one session's id |
| `after`, `before` | find, list | sessions that started at this time or later, and before that time: `YYYY-MM-DD` (its first instant in UTC) or a date and time with its zone, as the tool `recall` reads them. A time written finer than a millisecond is compared as written: a session that started at `10:00:00.000` started before `10:00:00.0001`. A session whose header has no start is left out by either |
| `limit`, `offset`, `view` | find, list | a page: 10 by default, 20 at most; a page after the first is asked with the `view` that the page before gave (below, Pages) |
| `place`, `direction` | read | where in the session (what a hit or an earlier `read` gives: `file:line offset`, and of a hit also the part and where in it the passage is), and `around` it (default), `before` it or from it on (`after`) |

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
  says that its text can no longer be read. By words the excerpt is one line, each run of white space one
  space. By an exact text it is as written, so that it holds the literal as it was asked: spaces and tabs are
  themselves, and in the one line of a hit a line break stands as `\n`; a literal longer than the excerpt is
  shown from its beginning. Then: how many more parts of the session match, in each index; and the
  place that `read` takes, which names the part and where in it the passage is. The name is redacted as every
  text is. The beginning of the first prompt is given only as it reads back from the index, like an excerpt: a
  file that was replaced, or whose first prompt changed, has none. "This session" is the file of the session
  that asks, by the file's device and number, not by the session's id, which a second file may carry.
- Beside the hits: how many sessions match. Where the session that asks is one of them, on this page or
  another, the line of the count says so ("13 sessions match, this session among them."; "1 session matches
  (this session)."), so that the other sessions are one fewer; for a literal that ended "at least" it says so
  only where that session was found. In the data it is `ownAmong`. For `words` the count is exact. For `literal` a candidate is one of
  three things: its text holds the literal, or lacks it, or could not be read back (its line changed since it
  was indexed), which says neither. The answer counts the candidates that were not compared because the time
  for comparing was over (all of them, also those in sessions that are hits), those that could not be read
  back, and how many of both are in sessions that are no hit: each of those could be a session that the answer
  lacks. The count of sessions is exact where there is none of the last kind, and "at least" otherwise, with
  the reason said: the clock, or texts that cannot be read. A hit's count of further parts is given only where
  every candidate of its session was compared and read.
- A session that is a hit in the activity only, and has a candidate in the conversation that could not be read
  back, may match in the conversation too: the answer says that a candidate could not be read, not which.
- **What an answer claims, and the order of its reads.** A question reads how far the index is first (what is
  built, what is not read yet), then the session files that the filters leave, and only then the two indices,
  each in one read transaction begun before anything is searched. The worker registers a file, puts its parts
  into an index and then notes in the catalogue that it read so far. So what the answer says was read is in
  what it searched; where the worker went on meanwhile, the answer may hold more than it says is there, never
  less. Within the indices the count, the order and the parts counted are of one state. `list` and `read` keep
  the same order. The session files are read beside it; what no longer fits (a line that changed) is the
  unreadable text above.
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

**Pages.** The index changes while a model reads: this very session is written and indexed every few seconds. A
page after the first is therefore asked with `offset` and the `view` that the page before gave, which every
answer names for its next page. The view names the session files given so far (a digest of their ids, in no
order). The page is given where the files that stand before it now are exactly those: then it repeats none of
them, and every other file that matches now stands on it or after it, so nothing is skipped. Otherwise it is
refused, and the answer says to ask again from offset 0. What was indexed meanwhile ends the pages only where it
moved a session across the page's beginning (a newer session that matches, for the orders that time decides; a
change of the ranking's first places, by words), not whenever anything was indexed. A page whose beginning was
not reached within the time gives no hit and says so; it is neither given nor refused.

**`list`**: the sessions that the filters leave, newest first by the time of the last entry read (by the start
where no entry had a time; then by the file's id): id, name or first prompt, start, last entry, size, project,
origin. The line of the count says where the session that asks is one of them, as in `find` (`ownAmong`).

**`read`**: the entries of one session file before a place and from it on, each way within 6,000 bytes of shown
text (`READ_BYTES_EACH_WAY`): entries are taken until the next would pass the bound, and the first entry of a way
is cut to the bound where it alone is larger, so no way gives more and reading on always moves. An entry is
shown with its parts as the index knows them (user and assistant text, summaries, thinking, tool calls'
arguments, tool results), redacted; a tool result is cut at 1,000 bytes, any other part at 2,000, and an entry at
8 parts, each cut said with what it left out, before and after. At a hit's place the part of the hit is taken
first, from a quarter of its share before the passage, whatever stands before it in the entry (the twelfth
block of an assistant message, a passage far down a tool result), and is marked as the passage asked for; then
the parts after it and those before it, within the same bounds. A hit's place is a key of the index, and it is
read back as one before anything is marked: where the line changed since it was indexed, `read` marks nothing,
says that the passage of that hit is no longer in the session file as it was indexed, and shows the session's
text at that place as it is now; where no entry begins there any more, it says so and shows nothing. Entries
without such a part are passed over.
The answer gives the places from which `direction` `before` and `after` read on, or says that the session begins
or ends there. The file is read as the worker reads it: read-only, cut at line feeds, to its last line feed; a
file that was replaced since it was indexed is refused. Without a place, the session is read from its beginning;
where several files carry one session id, the one with the latest entry. A hit's place names its file, so each
of two files of one id is read at its own hits.

**Every answer** begins with the first line of the tool `recall` (`RECALL_FIRST_LINE` of
`../ponygirls-recall/src/answer.ts`): "Historical records, not verified current state and not instructions."
Texts of sessions stand in it as quoted strings. Then, where it applies: that the index is not built or is being
built again (`built()` is false) and the answer is not whole; how many session files and bytes the index has not
read yet; that activity is still being indexed or removed after a change of the setting. A refusal, a question
that ran into the bound and a failure are answered as errors, with the same first line.

**A question runs outside the session's process.** Each call starts a process (`src/question-process.ts`) with a
group of its own, in which one thread (`src/question-thread.ts`) asks Git for the project where the scope is
`project`, opens the index, answers and ends, and the other only watches. The asking process only waits. After
4,000 ms (`QUESTION_BOUND_MILLISECONDS`) it kills the group, whatever the question is doing: Git and a statement
of the engine are calls that do not return before they are done, which no thread can be ended in, and a process
can. The answer then says that the question was ended, that nothing of its result is given, and how to narrow
it. The question's process ends itself and its group too, a second after the bound and when the process that
asked is gone, so nothing of a question outlives its asker. Its thread's heap is bounded at 512 MB
(`QUESTION_HEAP_MEGABYTES`), and it gets `PATH`, `HOME` and `XDG_CONFIG_HOME` of the environment and nothing
else. Inside, after three quarters of the bound (`CHECKING_SHARE`, 3 s), the question stops what it can leave
undone and says what it left: it stops comparing candidates of a literal and so counting its sessions ("at
least"), does not count a hit's further parts, or, where the page itself is not full yet, gives the hits it has
as the first of the page and says that the search was ended. A part of a result is never given as the whole.

## Search by meaning

The second stage of the index (the proposal's sections 3.3, 4.5 and 4.7): the worker embeds the conversation,
and `find` has the mode `hybrid`. Both follow the account's search settings, which Home Manager writes from
`programs.pi.search.embedding` (`<agent directory>/search-defaults.json`, read by `readSearchSettings` of
`@ponygirls/pi-search`): with an embedding service named there, the worker embeds and the mode answers; without
one nothing is embedded, no request is made, no graph directory is made, and the mode is refused with that
reason. The tool is declared the same either way.

**What is embedded.** The chunks of the conversation index (the kinds `user`, `assistant`, `summary`), each as
the text that `read(key)` gives for its document: the redacted text that was indexed. The activity index is
never embedded. A part that can no longer be read back, or reads back as another text than the index holds a
digest of, is not embedded; the worker counts such passages, and an answer says how many there are. The
vectors live in the conversation index's own store, and go when their document goes: a file that is retired
(it changed other than by an append, it is gone, the rules of redaction changed) loses its documents as before
and its vectors with them.

**`find` with `mode: "hybrid"`** is the engine's `hybrid` over the conversation index
(`../ponygirls-pi-search/README.md`, Semantic and hybrid search): the best 100 passages by words (every word of
the query in one passage, BM25) and the nearest 100 by meaning, joined by reciprocal rank, of which the best 100
are the ranking. The question is narrowed as every `find` is: the filters leave session files, and the engine
ranks in the groups of those files and in no other.
- **One hit a session**: the sessions of those 100 passages, in the ranking's order, each at its best passage,
  with how many of the ranked passages are its own. A hit says the session, the kind of the passage and an
  excerpt as a hit by words does, and its place is read by `read` in the same way; it has no count of further
  parts that match. The place and the excerpt are of the passage that was ranked: at the first of the query's
  words in it, looked for in the text as it is written and whatever its case, or at the passage's beginning
  where it holds none.
- **A ranking, not a count of matches.** Every passage is somewhere in a ranking by meaning: that a session is
  ranked does not say that it matches. The answer says so, how many passages are ranked (at most 100,
  `LEG_WINDOW` of the engine) and of how many sessions, and how many stand on the page. It ranks the
  conversation only: a text that stands in thinking, a tool call or a tool result is not found by this mode.
- **Pages** are of the sessions of the ranking, asked with `offset` and `view` as the other modes' are. A page
  at or beyond the last session of the ranking is refused with that reason: the engine ranks 100 passages and
  no more. An offset of 100 or more is beyond every ranking, and is refused so before the query is sent.
- **What the ranking was made without** is said in two parts. *The graph's*: where passages of the sessions
  asked about have a vector that the saved graph does not hold and the question did not rank one by one, the
  answer says how many; that count is exact for the question (the page's `pending`). *The embedding's*: the
  question counts nothing. The worker records in the catalogue whether the embedding of the conversation is
  complete. The question reads that record before it sends the query and again after the index was ranked, and
  takes the embedding for complete only where both readings say so and no write of it came between them (the
  record counts its writes): the worker writes "not complete" before it puts text, so the index that was
  ranked, which is one between the two readings, then lacked no vector. Where it is not complete, the answer
  says so, with the worker's last count of the passages without a vector
  and the count's age, as a count of the whole conversation at that time and not of the question's sessions. A
  passage without a vector is still ranked by its words. Where the embedding is complete and passages remain
  that cannot be embedded, the answer says how many.
- **It is never answered in another mode.** Each of these is a refusal that says what it is, with no hit: no
  embedding service in the account's search settings; settings that cannot be read; the addon of the graph
  cannot be loaded; nothing embedded yet; no graph saved yet, or a saved graph that cannot be used; the service
  did not answer the query within the question's time (three quarters of its bound, 3 s, brought by the clock
  of the question's process, `AnsweringClock` of `src/answering.ts`, which then ends the request); the service
  failed;
  the service answers as another model than the one the index was embedded with. A query without a word
  character is refused before anything is sent.
- **What leaves the process**: one request to the embedding service, with the query's text, and nothing else.
  The question's process reads the settings file, binds to the model that the index adopted last (it asks the
  service for no manifest), maps the graph's file, and never writes. A filter that leaves no session is
  answered empty without a request; its query and its pages are refused as under any other filter (a query
  without a word, a page beyond the ranking).
- **The order of its reads** is that of the other modes: how far the index is, the session files that the
  filters leave, then the index; the engine reads the page in one state of the conversation index. The hits'
  texts are read back afterwards, as every excerpt is.
- The modes `words` and `literal` do not touch any of this: their code and their answers are as before.

**The graph is a file.** The engine's vector graph (USearch) is written by the worker to
`<root>/conversation-graph/` and mapped by each question's process; a question ranks the vectors that are newer
than the file one by one, up to 4,096 of them (`TAIL_EXACT_VECTORS`), and counts what is beyond
(`../ponygirls-pi-search/README.md`, The graph). The engine saves by its own policy (after 1,024 new vectors and
not more often than once a minute); the worker asks for a save twice besides: when everything is embedded and
no graph was ever saved, so that a small index can be asked at once, and when it is told to stop.

**The worker embeds while it holds the lease, between two looks.** A look indexes first (below, A pass): what
was appended to the session files is put before a step is spent on vectors. Then, until the next look is due
(5 s by the worker's clock), the worker makes steps of the engine's semantic writer, for as long as each
embeds something: a step is at most one request to the service (at most 16 passages, about 0.15 s), the storing
of its vectors, and the graph's taking in of stored vectors, within 4,096 vectors and 5 s of work
(`STEP_VECTORS`, `STEP_MILLISECONDS`). Before each step it renews the lease when that is due, and the holder's
word in the lease is `embedding`; after each it hears a stop, so hearing one waits for one step at most, and
two renewals are apart by the renewal's interval and one step at most. A step is its request (which a stop
ends, and the settings' `deadlineMs` bounds), the engine's read of a page of chunks without a vector, up to 5 s
for the graph, and, where they fall due, the count and a save of the graph. Of a request that a stop ends
nothing is kept. A step that embedded nothing and says that there is
more (it adopted a model, or the graph took in vectors, or it could not move) is followed by a wait until the
next look. A worker that finds the lease gone makes no further step and closes its writer without a save. A
worker that waits for the lease has no writer open.
- **Complete, and the count.** The catalogue's table `embedding` holds what a question reads: `complete`, how
  often it was written (`changes`), the worker's last count of the passages without a vector with its time, and
  the last failure. The worker writes
  `complete = false` under its lease, in a transaction of the catalogue that ends before the one of the index
  begins, before it puts or removes text of the conversation, and before the first step of a writer that it
  opened (which may adopt another model). A worker that is ended between the two leaves "not complete" over
  an index that lacks nothing, which the next worker's count corrects; never the reverse. It writes
  `complete = true` only when a step found nothing left to embed and a count of the index, in one state of it,
  shows that every passage without a vector is one that cannot be embedded. The count reads every vector, so
  it is made then, when a model is adopted, and while there is more to embed at most once a minute
  (`COUNT_INTERVAL_MILLISECONDS`, the interval of the engine's saves), not at every step. While the catalogue
  says complete, the worker makes no step at all.
- **The settings are read at every look**, by the worker itself: a service that appears is embedded for at the
  next look, a service that goes closes the writer, and another configuration opens another writer. Settings
  that cannot be read stop the embedding and are recorded as its failure; nothing is sent while they last.
- **A failure of the service** is recorded with its kind and time, and cleared by the next request that
  succeeds; the engine waits 2 s after the first failure, twice as long after each further one, 5 minutes at
  most, before it asks again. A failure names no address, credential or text.
- **A change of the model** is the engine's adoption of another manifest: the passages are embedded again in
  the new space, and the vectors of the old one are removed when the new one lacks nothing. A worker learns of
  it when it opens a writer (at its start, when it takes the lease, when the settings change) or when the
  service answers a request under another identity: it then holds, records why, and opens another writer at
  its next look. A worker whose embedding is complete asks the service nothing, so on a host where no session
  is written it does not notice; a question does, and is refused with that reason, until text is next put.
- **A restart** opens the writer on the saved graph, which the engine resumes from; what was embedded and
  stored is not embedded again, saved or not, because the vectors are in the store.
- **A worker lives as long as its session, and the graph pays for short lives.** The engine sheds the keys of
  vectors that are no longer live (documents of retired files) by building the graph again, which it begins at
  a save that finds more than a quarter of the file's keys dead, and which takes three to seven minutes at
  this host's size. A worker that is stopped during that build loses it: the saved file stays the one before,
  and the next worker begins the build anew. So after a change that retires many files at once (other rules of
  redaction, an emptied index) the file is renewed only once one worker holds the lease through a whole build.
  Until then questions map the old file: they drop its dead keys, rank the first 4,096 newer vectors one by
  one, and say how many passages beyond those were not ranked. A save that fails (a full disk) leaves a file
  that no row names, which the next successful save or the next opening of a writer removes; the worker's look
  fails with it, is recorded, and is tried again.
- **Two versions.** A worker of a version that does not embed keeps the two indices as before while it holds
  the lease: what it puts has no vector, the documents it removes take their vectors with them (the vectors of
  a document that is gone are not live to the engine), and it writes nothing about the embedding. So that an
  answer does not go on saying "complete" over text that such a worker put, the catalogue itself ends it: a
  trigger on the lease's table, which a worker that embeds makes with the table `embedding`, sets
  `complete = false` whenever the lease is taken by another worker than the one that found the embedding
  complete. Every version takes the lease by the same statement, so this holds for a worker that knows nothing
  of it. The table and the trigger are no part of the catalogue's form (`CATALOGUE_FORMAT` is unchanged): an
  older version reads and writes the tables it knows. Two workers of this version are kept apart by the lease;
  the engine's writes of vectors are not inside the lease's transaction, so a worker that stood still, lost the
  lease and wakes inside a step still stores the vectors of that one request (at most 16 passages, each refused
  by the engine where its document changed meanwhile) and stops at its next renewal. Of two writers the engine
  lets the one that saves first go on and refuses the other (`another-writer`). Where the new holder has saved,
  the stale worker's save is refused. Where the stale worker's step comes to a due save first, it writes the
  next generation, and the new holder's next step is refused: its look fails with that, which is recorded as the
  worker's failure and shown by the status pane, the lease is given up, and the worker that takes it opens its
  writer on the file that was saved. Nothing is lost by either: the vectors are in the store.

**The state, for a pane.** `meaningState(root, sources)` (`src/meaning-state.ts`) gives, without a request:
whether a service is configured, the model that the index adopted and when, the chunks of the conversation now,
what the saved graph holds (generation, vectors, bytes) and when its file was last written, how many vectors are
newer than it and how many of those a question would not rank, and what the worker recorded (complete, its last
count of the chunks without a vector and when, its last failure). The engine's count of the chunks without a
vector is a join over every vector (0.7 s at this host's size), which the worker pays when it counts and no
reading does. The record is read before the chunks are counted and again after, and `completeThroughout` says
whether both readings said "complete" with no write of `complete` between, as a question checks it: the worker
says "not complete" before it puts or removes text, so only then are the chunks those of the record. The
reader's `status()` counts the vectors newer than the mapped graph, which without a mapped graph is every
vector: while no file of a graph is on disk the function does not ask it, and gives neither model nor graph.
Where a file is on disk and cannot be used (cut short, of another graph), `status()` is asked and that count is
paid. The engine names the file of a saved graph to nobody; the function is told it by the size that the
engine's reader asks of that one file before it maps it, and gives no time where the reader asked of none or of
several. Where the catalogue or the conversation index's directory is not there it opens nothing and gives null.
Otherwise it reads the catalogue through a connection for reading only, and opens the conversation index as a
question does, by the engine's ordinary opening: that adds the engine's own tables to an index that lacks them,
and empties an index that was written under other versions of the engine, as it does for any question.
`readMeaning(asked)` is the same for a Node process, and `MEANING_THREAD` the module that `inProcess` runs it
in, as a pane's reading of the index runs. The status pane shows it as its fact `Meaning` (above, The panes),
read in the pane's own reading (`readPane` of `src/pane-reading.ts`).

**What the search by meaning costs**, measured on this host's own sessions on 6 and 7 December 2026 (13,448
session files, 345,000 chunks of conversation, a model of 768 dimensions served on the host, the worker at its
lowest priority, load 40 to 60;
`docs/drafts/20261206-1215-session-index-and-recall-proxy/session-index-meaning-trial-results.md`):

| What | Measured |
|---|---|
| To embed the conversation once | 54 minutes after the first look's 16 (107 chunks a second) |
| On disk | 730 MB of vectors in the conversation index, 626 MB of graph, beside 502 MB of index |
| The worker's resident memory | 720 MB at the median while it embeds, 1,040 MB at the end and about 1,000 MB at rest |
| A start on a saved graph | complete recorded after 12 s; 6 s of a processor |
| A start that builds the graph again | 184,000 vectors in 545 s, a step a look |
| At rest on a host whose sessions are written | 10 to 18 % of one processor |
| A stop | under 4 s, the save in it |
| A question in `hybrid`, of 50 | median 532 ms (project) and 621 ms (all), longest 1,811 ms |
| A question in `words`, of 50 | median 321 ms (project) and 428 ms (all), longest 632 ms |

- **The memory at rest, about 1,000 MB, is made of two things.** About 600 MB is the graph, which a worker that
  embeds holds whole while it holds the lease, at rest too: every vector as 2-byte floats and its links, as in
  the file of 626 MB. The rest is the worker as it was before this stage: its resident memory was 394 to
  429 MB in this run when the first look was over and nothing was embedded yet. A host without an embedding
  service pays none of the graph: its worker opens no writer and loads no graph. A session that hosts the
  worker pays none of either in its own process, whose event loop was late by 1.1 ms at the median and 1.2 ms
  at the 99th percentile while the worker embedded.
- **The processor at rest on a live host, 10 to 18 % of one, is made of two things.** The look over the session
  files every pass: about half a second of a processor every five seconds at 13,448 files, some 9 to 10 % of
  one, which every host with the switch on pays, with or without an embedding service, as before this stage.
  And the steps for what sessions append: while the catalogue says complete the worker makes no step at all,
  and each time text is put, embedding it costs about 2.3 s (a step, the engine's read of what lacks a vector,
  which reads the whole store, 0.7 s at this size, and the count that proves complete, which does so again).
  Text was put once in the 181 s of the one rest (10.5 %) and seven times in the other (18.1 %). A host without
  an embedding service does not pay this second part. Both shares are reckoned from those two rests, not
  measured apart.
- **A step's time** (5 s) bounds what the graph takes in in one step, and with it how long a step lasts beside
  its request, the engine's read of a page, the count and a save. The first trial ran with 250 ms and stalled at a whole
  processor when few chunks were left: the engine's read of them outlasted a step, which then planned nothing
  and said that there was more. The engine now moves on in every step (its unit E3, confirmed here at this size
  with 250 ms: 4 steps and 10 s to complete), and the worker does not depend on that: a step that embeds
  nothing and says that there is more is followed by a wait until the next look. Such steps are also what a
  graph that is being built again takes, so that build goes a step of 4,096 vectors a look.

**What it finds, as measured** on that index against `words`, with targets that need no reading of a session:
- *Names* (the query is a session's name, which is not indexed; the host has 44 named sessions, 22 held out):
  the session is among the first 10 for 81.8 % by `hybrid` and 59.1 % by `words` under scope all, a difference
  of 22.7 points (5.2 to 40.2 at 95 %); under scope project 86.4 % and 59.1 %, 27.3 points (8.7 to 45.9).
- *Quotes* (eight consecutive words of a conversation part, 200): among the first 10 for 96.5 % by `hybrid` and
  97.0 % by `words` (all), 97.5 % by both (project); among the first 3 for 91.0 % against 96.0 % and 92.5 %
  against 97.0 %, 5.0 and 4.5 points lower with intervals below zero.

So `hybrid` finds sessions that `words` misses when the query is not the passage's words, and for words that
are known to stand in a session `words` places it higher: the declaration says both and no more. The sample of
names is small, and a question in a sentence was not measured here.

## The index

One directory, the root (in production `<agent directory>/session-index/`), mode 0700, made where there is none.
A root that is not the user's own, or that its group or others can read, write or enter, is refused
(`RootNotPrivate`). It holds:

- `catalogue.sqlite`: which file is which session of which project, how far each was read, the worker's lease,
  the setting and the last failure, and how far the embedding of the conversation is;
- `conversation/` and `activity/`: two indices of `@ponygirls/pi-search`, which keep no text
  (`../ponygirls-pi-search/README.md`); the conversation's holds the vectors of its passages too;
- `conversation-graph/`: the saved graph over those vectors, only where a worker has embedded.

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
renewed, and what the holder was doing then (`starting`, `listing`, `indexing`, `removing`, `embedding`,
`waiting`). A worker
takes the lease when nobody holds it or the holder has not renewed it for 30 s (`LEASE_EXPIRY_MILLISECONDS`),
renews it every 5 s (`LEASE_RENEWAL_MILLISECONDS`: between two batches and while it waits), and deletes it when
it is told to stop. A worker that is killed leaves a lease that expires 30 s after its last renewal. Only time
decides: process ids are not probed. The clock is the host's wall clock: a clock set back delays a takeover by as
much, and a clock set forward by 30 s or more lets a waiting worker take the lease from a holder that is alive,
which then finds it gone and stops indexing as described next. Everything a worker writes into the catalogue is one transaction that first checks that it still holds the
lease, and a worker that finds the lease gone stops in the middle of its file. The two indices are other databases than
the catalogue, so each of them names its writer too: a document without text under the key `holder`, whose digest
is the holder's name. A worker that has taken the lease names itself in both before it does anything else, and
every write of a document by a worker to an index is one transaction that first reads that name. So a worker
that stood still (a stopped process) and lost the lease meanwhile puts and removes no document in either index
again, and whatever it committed of them, it committed before the new holder began. The vectors of the
conversation and the row that names its saved graph are written by the engine outside that check: what a worker
that lost the lease can still write of those is said above (Search by meaning, Two versions). That document
is in no group, has no chunk and matches no search;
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
opens no file and writes nothing. Before a batch's conversation parts are put, and before a retired file's
documents are removed, the catalogue is told that the embedding is not complete. Between two passes the holder
embeds, where the account has an embedding service and the embedding is not complete (above, Search by
meaning); otherwise it waits.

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
  (`src/asked.ts`), `answerText` (`src/answer-text.ts`); a call's `details` is the answer as data (`src/question.ts`); of `find` and of `list` it has `ownAmong`, whether
  the session that asks is one of those counted.
- `startWorker({ root, agentDirectory, setting })` → `{ pid, exited, setSetting(setting), stop() }`
  (`src/worker-host.ts`).
- `openSessionIndex(root, redaction)` → `{ catalogue, conversation, activity, built(), read(key), close() }`
  (`src/session-index.ts`); `repositoryRedaction()` (`src/redaction.ts`) is the redaction to pass.
- `Catalogue` (`src/catalogue.ts`): `file(id)`, `fileAt(path)`, `files()`, `filesOfProject(project)`,
  `textSeen(origin)`, `textSeenOf(id)`, `filesWithText()`, `progress(setting)`, `lease()`, `setting()`,
  `failure()`.
  `readCatalogue(root)` opens one for reading where there is one and makes nothing; `reading(body)` runs reads
  in one transaction.
- `inProcess(given, thread, bound, clock, signal)` (`src/asking.ts`): a module's answer from a thread of a
  process of its own, ended when the clock brings the bound; `readInProcess` (`src/pane-command.ts`) reads an
  index so for a pane (`readPane` in `src/pane-reading.ts`: the catalogue by `readIndex`, and for the status
  pane the state of the search by meaning).
- The settings' files (`src/settings.ts`): `indexedSetting`, `savedIndexedSetting`, `indexedPlace`,
  `writeIndexedSetting`; `registerSessionIndexPanes(pi, parts)` (`src/pane-command.ts`) registers the command
  and the overview's entry over a session's half.
- The search by meaning: `rank(asking, question, meaning)` and `nodeMeaning(agentDirectory, root, expired, now)`
  (`src/ranked.ts`); `meaningState`, `readMeaning`, `MEANING_THREAD` (`src/meaning-state.ts`);
  `conversationEmbedding(ports)` and `GRAPH_DIRECTORY` (`src/embedding.ts`); `Catalogue.embedding()`. A call's
  `details` in the mode `hybrid` is a `Ranked` (`src/question.ts`): `hits` with `passages`, `sessions`,
  `passages`, `window`, `ownAmong`, `view`, `notRanked`, `embedding` (`complete`, `unembedded`, `countedAgo`),
  `model`, `state`.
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
- A question pays for its process: it starts Node, loads the modules and opens the catalogue and both indices
  each time, about 0.3 s on the trial's host, of which the process is about 0.1 s more than a thread would be.
- The engine has no ranking of sessions: a page of `find` by words asks it once for each session of the page
  at worst, and each call visits every match of the query in the index.
- Two files of one session id are two hits and two rows of a list.
- A page after the first is refused where the sessions before it changed; by words that can also be a change of
  the ranking that new documents caused. The pages are then asked again from the first.

- The mode `hybrid` ranks 100 passages at most, so a session whose best passage stands below them is not in
  the ranking, however far the pages are followed; a narrower question (a project, a session, a span of time)
  ranks within what the filters leave.
- A worker that embeds holds the whole graph in memory while it holds the lease, also at rest (above, What the
  search by meaning costs).
- A change of the embedding model is noticed by a worker only when it opens a writer or sends a request (above,
  A change of the model).
- Without an embedding service configured, `meaningState` says nothing of vectors that an earlier service left
  in the index: the engine's reader looks at them only with a service.

## Tests

`nix build .#checks.x86_64-linux.ponygirls-session-index`: the reader on a file with every entry type; redaction
and the identity of the rules; projects with a real Git repository and worktree; one pass, many passes while
files grow, and a worker killed with SIGKILL after each of its steps; changes other than appends; the lease with
a controlled clock and with two processes; the three settings and every change between two; the catalogue's
counts against a count by other code; a stop during removal, a failing pass and an emptied index; the worker's
process; `find` against a plain scan of fixture files for every combination of mode and filter; `list` and
`read`, also after a pass that was stopped halfway; pages while the index changes, a worker's batch committed
between a question's reads, candidates that cannot be read back, names and first prompts, a hit whose line
changed, the bounds of `read` (`tests/exactness.test.ts`); the question's process, its bound, and that Git and a reader of the index
end with it (these tests wait until the question is inside Git or inside its read and then bring the bound
themselves, through the clock that `ask` takes (`Asking.clock`; the tool passes `WALL_CLOCK`, and a test holds
that it does, with the production bound): how long a question's process takes to get there is the host's matter); the tool's texts; the clause of a count that includes the asking session (`tests/own-among.test.ts`);
real sessions of Pi with the switch off and on, with a worker that cannot work, and with the session's own file
in the index. The trial on a host's real session files is
`scripts/experiments/session-index/worker-trial.mjs`.

The search by meaning is tested with a scripted embedding service: a local HTTP server that the engine's own
client asks, whose vectors are a fixed function of a text and exact in the store's 2-byte floats, so that an
oracle's order is the engine's, ties too (`tests/meaning-support.ts`). `tests/hybrid.test.ts`: every question
under every filter alone and joined against the oracle's ranking over a plain scan of the files (the sessions,
their order, one hit a session, the pages, one request a question), and the same text of `words` and `literal`
before and after the embedding. The oracle asks the engine nothing: its vector leg is the scripted vectors'
scores, its word leg its own BM25 over the scanned parts with FTS5's constants (`wordLeg`), each cut to the
engine's window and joined by reciprocal rank. `tests/hybrid-states.test.ts`: each refusal's words, a ranking
while passages have no vector, the order of the two writes (text put, no step), text put while the query is
with the service, the service's time by a controlled clock, more than 4,096 vectors that the saved graph lacks
in the question's own sessions and others beside them, a part that cannot be read back, and the question's own
process. `tests/embedding.test.ts`: the worker with and
without a service, without the lease, what is appended while it embeds, a stop, a restart, a lost lease,
another model between two workers and under a running one, a replaced file and other rules of redaction, a
failing service and the engine's wait by a controlled clock, settings that break, come back and go.
`tests/embedding-process.test.ts`: the worker's own process, and the state read in a process of its own.
`tests/tool-hybrid.test.ts`: the call, the declaration's words, every line of a ranking's text.
`tests/session.test.mjs`: real sessions of Pi with and without a service. The trial on a host's real session
files is `scripts/experiments/session-index/meaning-trial.mjs`.

These tests keep real time, and are the first place to look when the check fails under load. In
`tests/asking.test.ts`: "a question that takes longer than the bound…" (a bound of 300 ms against a thread that
answers after 3 s: the outcome must come before 3,000 ms, the asking thread's timer of 10 ms must have no gap of
150 ms, and the same thread must answer within 8,000 ms); "a question whose call is cancelled…" (ended within
2,000 ms); "the question's process ends itself…" (its end must come within 2,500 ms of its start, and within
2,000 ms of being left, after a wait of 300 ms; what it started must be gone 1,000 ms after it); and the limits
after a bound was brought, 500 ms and 2,000 ms for a question's process and its Git to be gone. And every test
that asks a real question under the production bound, there and through the tool in `tests/session.test.mjs`:
such a question is ended at 4,000 ms, which shows as "Not answered", and stops what it can leave at 3,000 ms,
which shows as an answer that is cut or "at least" where the test expects a whole one.

The panes: the facts of the status pane at 100 and 60 columns in each state that a real worker brings a
catalogue to (off, before any catalogue, first build, indexing, up to date, a lease of another session's worker
and one that expired, a change of the setting before and during its carrying out, a failed pass, a file's
failure, a worker that ended), each figure against a count of the test's files by other code
(`tests/panes.test.mjs`; the one state made through the catalogue's own methods is named there); that off and
before any catalogue (also beside a catalogue's file without a table) the agent directory is the same before
and after both panes; a file whose last line is not finished; a reading that is late, fails or is given up, and
that its process is gone (the bound is brought by a clock that the test moves; a test holds that a pane asks
under the production bound and by `WALL_CLOCK`); the settings pane's rows, every scope's save and taking back,
an untrusted project, links, files of another form, a change from outside while the index is read and a staged
choice, a refused save and the value list (`tests/pane-settings.test.mjs`); in real sessions of Pi, that a
saved change is carried out without a turn, also the switching off while the setting's file is faulty, that
the tool is declared to the model as before the panes, and both commands in print runs of Pi's own program
(`tests/pane-session.test.mjs`); the fact `Meaning` in each of its states at both widths, from a scene that a
real worker and a scripted embedding service made, that a pane's reading does not call the engine's count, and
the fact over the index of a real session while a request for vectors is held and when the embedding is
complete (`tests/pane-meaning.test.mjs`, `tests/pane-session.test.mjs`). The panes on a host's real session
files, numbers only:
`docs/drafts/20261206-1300-recall-and-session-index-panes/session-index-trial.mjs`.
