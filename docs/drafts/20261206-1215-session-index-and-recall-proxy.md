# A local session index and one recall tool for the Pi extensions

Proposal, 6 December 2026. Nothing of it is built. Section 9 lists what the owner is asked to decide; everything
else the coordinator decided and the owner may strike. Facts carry their source; figures are in section 3.

## 1. What was asked

The owner, on 6 December 2026:

> 1) let's add new extension which would maintain local indices of Pi sessions and let agents search these
> sessions -- so, same as chronicle, but local. Global off by default. The agents should be able to search the
> histories of current project and across all local projects. 2) We now have a lot of various search and recall
> tools. I think, we need to create one extensible extension which would work as a proxy for our search&recall
> tools. So, the agent makes one query (maybe with some filters/parameters). The tool performs
> chronicle/manure/haystack/historian/blabber/context-archive searches -- so for each installed extension our
> meta-search extension registers a proxy. Perhaps, a test/stats panel alike to our websearch panel won't hurt
> also.

How it is read here:

- **Two extensions.** `ponygirls-session-index` with the tool `session_recall` (section 4), and `ponygirls-recall`
  with the tool `recall` (section 5). The names follow `context_recall` and `historian_recall`.
- **"Global off by default"**: the session index is off unless a user switches it on for an account, a project
  or a session, as the Historian is. Once on, both scopes (this project, all projects) are there. The other
  reading, that only the search across projects is off by default, is decision 1 of section 9.
- **"Same as Chronicle"** cannot be exact, and section 2.4 says why: Chronicle's retrieval stands on passages,
  summaries and tags that a language model writes. What is the same: an agent finds earlier sessions by words or
  by meaning, gets one hit a session with its best passage, and reads around a hit.
- **"For each installed extension ... registers a proxy"**: the recall extension holds one adapter a source and
  uses those whose source is installed. A source that is installed but switched off is reported as unavailable.

## 2. What exists

### 2.1 The sources, as a model reaches them today

| Source | Holds | Where | How it is searched | A hit is read with |
|---|---|---|---|---|
| Chronicle | transcripts of earlier sessions | remote | MCP `search_sessions` (deferred) | `read_message_context`, `get_chunks` |
| Haystack | short records of decisions and facts | remote | MCP `retrieve`, `search` (direct) | `get` |
| Manure | files as artifacts; metadata only | remote | MCP `search` (deferred) | `get_artifact`, `fetch_artifact` |
| Blabber | chat rooms | remote | tool `blabber`, action `search` | action `read` |
| Historian | episodes of this project | local | tool `historian_recall`, `find` | action `read` |
| Context archive | archived tool results of this branch | local | tool `context_recall`, `find` | action `read` |

- Chronicle, Haystack and Manure are MCP servers written into `mcp.json` by `nix/hm/pi.nix:373-387`; their tools
  are deferred unless listed in `mcpDirectTools`, and Haystack's three read tools are direct
  (`nix/hm/haystack.nix:60,216`). The bundle has no search client for any of them (`chronicle-api.nix:13` compiles
  the upload types only).
- The Pi extension `ponygirls-chronicle` "registers no tool" (its `README.md:158`); Blabber has no MCP server.
- `cuckoo_recall` and `inbox` take no query, so they are not sources.
- Each source has its own meaning of a query: Chronicle's lexical mode is a web-search syntax and its `mode` is
  required; Haystack `retrieve` ranks title, description and tags; Manure's string is an expression over
  metadata, "never file contents"; the Historian and the archive take all words or an exact text, in journal or
  occurrence order, and have no filters.

### 2.2 What Pi gives an extension for this

- **A tool can run other tools.** Inside a tool's `execute()`, `ctx.executeTool(name, args, {signal})` runs
  another tool "through the same validation, hooks, and permission checks as model-issued calls"; it "never
  rejects for tool failures"; the nested call adds no transcript entry, and a bounded record of it is kept on the
  calling tool's result (Pi `docs/extensions.md`, "Calling Other Tools"; `dist/core/extensions/types.d.ts:316-334`).
- **What is callable** follows the tool's exposure: `direct` while active, `deferred` and `codemode` whenever
  registered, `hidden` and `model-only` never (`extensions.md`, "Tool Exposure"). So a deferred MCP tool can be
  called without the model having loaded it, and a tool that its extension withdrew cannot.
- `pi.getAllTools()` lists every registered tool with its exposure; `reachesTools(input)` lets a tool say which
  tools a call may reach, which the MCP support uses to finish registering the tools of a server that is still
  connecting; `prepareLoadout` lets an orchestrating tool hide the declarations of tools that stay callable.
- **Only a tool has this.** A command or a pane gets no `executeTool`. A pane can show what calls did; it cannot
  run the sources itself (section 6).

### 2.3 Session files

- A session is one JSON Lines file, `~/.pi/agent/sessions/--<path>--/<timestamp>_<id>.jsonl`; its first line
  holds `id`, `timestamp` and `cwd`, and the working directory never changes (Pi `docs/session-format.md:10-14,
  70-79`; `docs/sessions.md:16`). The directory name is a lossy encoding of the working directory.
- Entries are appended one a line (`session-manager.js:847,857`); compaction, context edits and tree navigation
  add entries and delete none (`sessions.md:68`). What is not an append: the rewrite of a file of an older format
  when the session manager opens it (`:757-758`), a truncation after a failed write (`:881`), and a line feed
  added on load (`:377-378`). So the index reads the files itself, never through the session manager, and keeps
  for each file what Chronicle's collector keeps: offset, a digest of the prefix it read, device and inode
  (`chronicle/collector/README.md:313-314`).
- A file must be cut at byte 0x0A only: `node:readline` also breaks a line at U+2028 and U+2029, which JSON
  leaves unescaped (Haystack `ponygirls:pitfall-node-readline-splits-jsonl-at-line-separators`).
- Text is in message parts (`text`, `thinking`, `toolCall`), in tool results, in `compaction` and
  `branch_summary` entries and in extensions' `custom` entries (`session-format.md`, `message-types.md:19-56`).
- An extension learns of its own session's growth at `turn_end`, which fires after persistence and carries the
  new entries (`extensions.md:749-770`); `JournalTail.advance` of `ponygirls-pi-settings` returns only what was
  appended. No event marks a single entry.
- **Subagent sessions** are elsewhere: `<agent dir>/subagents/<governing session id>/sessions/<agent>/*.jsonl`,
  with the worker's worktree as working directory (`ponygirls-subagents/src/worker.ts:1629,1721`). Only the path
  says which session governed them.
- **A project** is already defined for the extensions: `resolveProject(cwd)` of
  `ponygirls-inbox/src/project.ts` gives the canonical Git common directory, so every worktree of a repository
  is one project, and outside Git the directory itself. The Historian and the inbox use it. It needs the
  directory to exist, which a removed worktree does not.

### 2.4 What Chronicle does with a session

- The collector takes every message of a Pi session, on all branches, tool results included
  (`chronicle/collector/src/parsers.ts:41-43`), after redaction of credential fields, secret-file literals,
  base64 runs of 256 characters or more and string `data` fields (`chronicle/collector/README.md:260-264`).
  Subagent sessions are separate sources with the tag `subagent`.
- **The server needs a language model to index.** An annotator sorts the text into Problem and Context and
  writes summaries and tags; "Only real Problem slices become exact-source retrieval pieces", and "vectors embed
  the piece text only" (`chronicle/CONTRACT.md:143-149`). Everything stays readable; only chosen passages are
  retrieved.
- The search a model has: `search_sessions` with `query`, a required `mode` (lexical, semantic, hybrid), `project`
  (an exact path), `after` and `before` on the session's start, `tags`, session ids; "One hit a session, with its
  best chunk"; then `read_message_context` around an anchor with byte bounds (`chronicle/server/.../Mcp.scala:
  14-49`, `CONTRACT.md:476-515`). "Search modes never silently degrade" (`CONTRACT.md:46`).
- Its limits that a local index should not share: text of a live session arrives about a minute after the file
  went quiet; `project` is a path for transcripts and a repository name for Historian summaries; semantic and
  hybrid search under a rare filter ran to a 30 s deadline (Haystack
  `ponygirls:pitfall-chronicle-semantic-search-rare-filter-deadline`).

### 2.5 The local engine: what it has and what it lacks for this

`@ponygirls/pi-search` (`nix/pkg/pi-extensions/ponygirls-pi-search/README.md`):

- An index is one directory of mode 0700 with one SQLite database; several processes may open it; a writer
  waits up to 5 s; `read(body)` takes no write lock.
- A document is `{key, digest, text}`, cut into chunks of at most 2,048 bytes. The text is not kept.
- `words` (every word in one chunk, ranked), `literalCandidates` (a superset to confirm against the text),
  vectors as 2-byte floats, a graph that "lives in memory only and is built from the table at each start", and
  `openSemanticSearch` with `step`, `semantic`, `hybrid` and `status`.

What it lacks for an index of hundreds of sessions:

1. A document has no session, project, time or kind, and a query can be narrowed only to a list of keys.
2. The graph is rebuilt in every process at every start: 0.6 to 1 ms an insertion.
3. `exact` and `missing` scan every vector of every space.
4. Nothing removes the documents of a source that is gone, and nothing ranks across two index directories.
5. A step of the embedding sends one request of 16 chunks.

### 2.6 The web search hub

`nix/pkg/pi-search-hub/` is the precedent for a tool over several backends and for its pane. Its engine runs
sources under deadlines (`overallMs` 60 s, `sourceMs` 30 s), keeps what completed when another failed, and tells
the model each source's status (`success`, `empty`, `failed`, `timeout`, `cancelled`, `not-started`) with a
reason. It fuses by weighted reciprocal rank and removes duplicates by URL. Its pane `/websearch` has tabs for
statistics by source (kept in memory, reset on reload; queries and errors are not retained) and for tests that
"run the same service as the tool". Its backends are a static record; no registration from outside exists.

### 2.7 Earlier decisions that bind

- The search unification (`docs/drafts/20261204-1930-search-unification.md`, approved): the dashboards of the
  four services share `mode:lexical|semantic|hybrid`; "Hybrid is the default. An unchosen mode may fall back
  visibly; a chosen one never does"; each service keeps its own dialect. Its handoff says: "Do not change the
  Haystack CLI or MCP tools, the Manure backend or Blabber's wire contract ... without a new request of the
  owner". The recall tool calls those tools and changes none.
- The memory proposal (`docs/drafts/20261203-1620-agentic-memory-proposal.md`): "Three stores, one rule for
  choosing". It proposes no single recall tool. The recall tool does not replace that rule: it is the first,
  broad look, and a source's own tool stays the precise one.
- This session's measurements (`docs/drafts/20261205-1815-local-search-engine/`): joining a ranking by words
  with a ranking by meaning never beat the better of the two; the search by meaning found the right document on
  the first page for 41 to 46 of 100 questions in other words on tool output, more on prose; a comparison of two
  models did not show that it lets a model answer more.

## 3. Numbers

From a census of every session file of the host bigvm0 on 6 December 2026, numbers only
(`scripts/experiments/session-index/census.mjs`; its output is `session-census-output.txt` in the directory of
this proposal). The trial of the engine at this size is in section 3.4.

### 3.1 How much text there is

| | Main sessions | Subagent sessions | Both |
|---|---:|---:|---:|
| Files | 505 | 12,550 | 13,055 |
| Bytes of the files | 8.8 GB | 16.2 GB | 24.9 GB |
| of them text a search could index | 2.1 GB | 8.6 GB | 10.7 GB |
| of them signatures of thinking, images, JSON structure | 6.6 GB | 7.6 GB | 14.2 GB |

Text by kind, in MB, with how many 2,048-byte chunks the engine would make of it:

| Kind | Main | Subagent | Both | Chunks, both | Repeated exactly |
|---|---:|---:|---:|---:|---:|
| Tool results | 1,009 | 5,993 | 7,002 | 4,596,000 | 38 % |
| Tool call arguments | 436 | 1,180 | 1,616 | 2,117,000 | 19 % |
| Thinking | 155 | 547 | 702 | 1,316,000 | 15 % |
| Summaries of compactions and branches | 195 | 79 | 274 | 141,000 | 14 % |
| Assistant text | 35 | 101 | 137 | 133,000 | 25 % |
| User text (in a subagent session: the task) | 1.3 | 85 | 86 | 65,000 | 29 % |
| Tool declarations and system prompt sections | 68 | 545 | 613 | 607,000 | 98 to 100 % |
| Entries and messages of extensions | 174 | 27 | 201 | 370,000 | mixed |
| **Prose**: user text, assistant text, summaries | 232 | 265 | 497 | 339,000 | 20 % |
| **All text** | 2,107 | 8,557 | 10,664 | 9,448,000 | 42 % |

- **Prose is under 5 % of the text.** What a user typed in all main sessions is 1.3 MB.
- **Tool results are two thirds**, and three of every eight bytes of them occur again elsewhere, byte for byte.
  No part is above 70 KB: Pi already bounds a tool result.
- A summary of a compaction is long (the median is 71 KB, the largest 1.1 MB): it is a model's own account of a
  session so far, the nearest thing a session file has to Chronicle's summaries.
- Repetition was measured on a sixteenth of the hash space of the parts' content.

### 3.2 Where it is and how it grows

- **Five projects hold 96 % of the main sessions' text**, the largest alone 48.5 % (1,022 MB in 58 sessions); of
  135 project directories with a session, the median holds one session and almost no text.
- **By month** (all text, both kinds): October 0.9 GB, November 7.1 GB, the first six days of December 2.7 GB.
  The main sessions alone: 1.4 GB in November.
- **Every subagent session can be attached** to its governing session: the name of its root directory is the id
  of a main session of this host for 12,545 of 12,550, and the working directory places the other five.
- Reading is cheap: all 24.9 GB were read, split, parsed and hashed in 46 s by seven processes (84 MB a second
  a process).

### 3.3 What search by meaning would cost

At the 145 chunks a second measured on the host's embedding server, and 2-byte floats:

| What is embedded | Chunks | To embed | Vectors at 768 d | at 128 d | A scan of all of them, 768 d |
|---|---:|---:|---:|---:|---:|
| Prose of main sessions | 149,000 | 17 min | 229 MB | 38 MB | about 0.15 s |
| Prose of both | 339,000 | 39 min | 521 MB | 87 MB | about 0.35 s |
| All text of both | 9,448,000 | 18 hours | 14.5 GB | 2.4 GB | about 10 s |

The scan times are scaled from this session's earlier measurement (about 0.1 s for 100,000 vectors of 768
dimensions in JavaScript). The engine's graph would instead be built again at each start of each process, at
0.6 to 1 ms a vector: three to six minutes for the prose of both, and hours for all text.

### 3.4 The engine's text index at this size

To be filled from the trial (`session-census-results.md`).

## 4. The session index

### 4.1 What it is

An extension, off by default, that keeps an index of the Pi session files of the host under
`<agent directory>/session-index/` and offers the tool `session_recall` to the sessions in which it is switched
on. What must hold:

- **Nothing is searched that is not there.** An answer says how much of the host's sessions the index does not
  hold yet, as the other recall tools say `unindexed`; an index that is behind is never an empty answer.
- **A filter is exact.** A search of one project, of one session or of a span of time returns nothing from
  outside it and misses nothing inside it that the same search without the filter would find.
- **The session files are only read**, by this extension's own reader, never through the session manager.
- **A session that has the extension off pays nothing** and is offered no tool. Its file is still indexed by
  whichever session has it on: the scope "all projects" is the owner's request, and one account is one owner.
- **Nothing leaves the host** but the text sent to the embedding service that the host's settings name, and
  only if search by meaning is on.

### 4.2 Two indices, because the text is of two kinds

Section 3.1 shows two bodies of text that differ by a factor of twenty in size, and this session's measurements
show they differ in how well a search by meaning finds things in them.

| | Conversation | Activity |
|---|---|---|
| Holds | user text, assistant text, summaries of compactions and branches | thinking, tool call arguments, tool results |
| Size on this host | 0.5 GB, 339,000 chunks | 9.3 GB, 8.0 million chunks |
| Search | words, exact text, meaning | words, exact text |
| By default | searched | searched; its hits are listed apart |

- Each is one index of the engine for the whole host, not one a project: five projects hold 96 % of the text,
  so an index a project would bound nothing where it matters, and a search of all projects would have to merge
  rankings of separate indices, which have no common scale. A project is a filter (4.4).
- The two are never merged into one ranking, for the same reason. An answer lists conversation hits, then
  activity hits.
- **Not indexed**: tool declarations and system prompt sections (they repeat almost wholly), the entries and
  messages of extensions, images, signatures.
- **Redaction** as the Chronicle collector does it, before anything is indexed or shown: credential fields,
  literals of secret files, base64 runs of 256 characters or more.
- **What goes into the activity index** is the owner's decision 2: it is where the size is.

### 4.3 Who keeps it

- **One worker for the host.** Among the Pi processes that have the extension on, one holds a lease (a row in
  the index's catalogue, renewed while it lives, taken over when its holder is gone). That process runs the
  indexing in a worker outside the session's event loop, so that a session's turns are not slowed: the engine
  puts 2.4 MB of text a second, and the first build of this host takes minutes to an hour (3.4).
- The worker looks at the session files every few seconds (13,000 files are a few milliseconds to list), reads
  what was appended since the offset it holds for a file, and puts the new parts. A live session is indexed the
  same way as a finished one, a few seconds behind; no handler of a session indexes anything itself.
- **Change other than an append** (section 2.3: a rewrite of an older format, a truncation) is seen by the
  digest of the prefix, and the file is indexed again from its start. A file that is gone has its documents
  removed.
- **A document** is one part of one entry. Its key is the file, the byte offset of the entry's line and the
  part's place in it, so the text of a hit is read back from the session file; the index keeps no second copy
  of the text. Its digest is the hash of the redacted text.
- The worker also sends the conversation's chunks to the embedding service where search by meaning is on, in
  the engine's steps.
- When no session with the extension on is running, nothing is indexed; the next one catches up.

### 4.4 The tool

`session_recall`, with three actions, as `historian_recall` has:

- **`find`**: `query`; `mode` `words` (default), `literal`, and `hybrid` where an embedding service is set;
  `scope` `project` (default) or `all`; `session` to search one session; `after` and `before` on a session's
  start, as Chronicle; `limit` and `offset`. **One hit a session**, with its best passage, how many more
  passages of that session matched, the session's name, start, project and whether it is a subagent's. Beside
  the hits: how many files and bytes are not indexed yet, and, for `hybrid`, how many passages have no vector.
- **`read`**: a session and an entry: the messages around it within a bound of bytes, tool results cut, with
  the offsets to read on.
- **`list`**: the sessions of the scope, newest first: name or the beginning of the first prompt, start, last
  entry, size, project.
- **A project** is what the Historian and the inbox call one: the repository, so that sessions run in any of its
  worktrees are one project. A session whose directory is gone is placed by the nearest directory that still
  exists; a subagent's session by its governing session, which the census could do for every one of 12,550.
- **`literal`** confirms the index's candidates against the text read from the session files, within a bound of
  time, and says how many candidates it could not check.

### 4.5 Search by meaning

- **Only the conversation is embedded**: 339,000 chunks, 39 minutes once on this host's server, against 18
  hours and 14 GB of vectors for all text (3.3). It is also where this session measured the search by meaning
  to work best.
- **`hybrid` is what the engine's hybrid is**: for a question in a sentence, the ranking by meaning; for a few
  exact words, close to `words`. The tool's text says so and promises no more.
- **The vectors are ranked exactly, without the graph** (decision 3). The engine's graph is built in memory by
  each process at each start; at this size that is three to six minutes and several hundred megabytes for every
  Pi process. An exact scan needs no start and is about a third of a second for all of today's conversation
  at 768 dimensions, less with the 128-dimension model that is coming.
- A change of the embedding model embeds everything again, as the engine already does.

### 4.6 What the engine gains

1. **A document can name a group** (here: its session), a query can be narrowed to a set of groups, and a
   group can be removed. That makes the filters of 4.1 exact, where narrowing after the ranking could return
   nothing although matches exist.
2. **An exact ranking of a query's vector** against the stored vectors of a set of groups, as the vector leg
   of `semantic` and `hybrid`, chosen by the consumer.
3. Nothing else: no second kind of index, no stored text.

### 4.7 Settings

- The switch has the scopes session, project and global, and its default is off (`ponygirls-pi-settings`, as the
  Historian). Off: no tool, no worker, no read of the index.
- Search by meaning follows the host's search settings (`programs.pi.search.embedding`), as the Historian's
  mode does: with a service set, the conversation is embedded and `hybrid` is offered.
- A pane `/session-index` shows the switch and the state of the index (section 6).

## 5. The recall tool

### 5.1 What it is

One tool, `recall`, that puts one query to every source that is installed and available, in parallel, and
answers with the hits of each source under its own heading, with what was not searched and why.

- **It calls the sources' own tools** through `ctx.executeTool`: `mcp__chronicle__search_sessions`,
  `mcp__haystack__retrieve`, `mcp__manure__search`, `blabber`, `historian_recall`, `context_recall`,
  `session_recall`. It has no client, address or credential of its own, and every call passes the hooks and
  permission checks that a call of the model passes.
- **An adapter a source**, each one module with one contract: which tools it calls, what it can apply (modes,
  a project, time bounds, the longest query), how a query becomes that tool's arguments, and how that tool's
  answer becomes hits. Adding a source is adding a module and naming it in one list. No source's extension is
  changed.
- **Installed** is read from `pi.getAllTools()` at each call: a tool that is not registered is "not installed";
  one that is registered and hidden is "unavailable", with the reason its extension gives where one is known
  (the Historian is off; no room is attached); a deferred or active one is called.
- The tool is `model-only`: declared to the model, never callable from another tool, so it cannot call itself.

### 5.2 The query

One flat object:

| Parameter | Meaning |
|---|---|
| `query` | required; free text |
| `sources` | optional list of source ids; by default every available source |
| `scope` | `project` (default) or `all`; applied by the sources that know a project |
| `after`, `before` | optional dates; applied by the sources that can |
| `mode` | optional: `lexical`, `semantic`, `hybrid`, `literal`; by default each source's own default |
| `limit` | hits a source, 1 to 10, default 3 |

The rules for what a source cannot do are the ones the owner approved for the dashboards:

- **A mode that was not chosen may fall back, visibly.** Without `mode`, each source uses its default (hybrid
  where it has one, else its word search) and its heading says which.
- **A mode or a bound that was chosen is never dropped.** A source that cannot search in the chosen mode, or
  cannot apply a given date, is not searched, and the answer says so. No hit ever violates what was asked.
- `scope` is applied where a source knows a project, and each heading says what was applied: Haystack by the
  repository's name; Chronicle by the working directory, which is its exact notion; Manure by the checkout's
  path; the session index by the project. The Historian holds one project's journal and the archive one branch;
  under `all` they still search only that, and say so.

### 5.3 The answer

- **Grouped by source, not merged.** Each source's hits keep that source's own order. The sources hold unlike
  things (a decision, a transcript passage, a file's name), their scores are not comparable, and merging ranked
  lists is what made results worse in this session's measurements. The order of the groups is fixed: the
  records of what was decided and learnt first (Haystack, Historian), then what happened (session index,
  Chronicle, context archive), then files and chat (Manure, Blabber).
- **A hit** is one or two lines: what it is (a key, a title, a session and a time), an excerpt of at most 300
  characters, and the call that reads it in full, as that source's own tool and arguments.
- **A status for every source**, as the web search tool gives one: answered with n of m, empty, failed with the
  reason, timed out, unavailable, not applicable to this query. An empty answer of one source is never shown as
  an empty answer of all.
- **Bounds**: a source has 5 s if it is local and 15 s if it is remote, the call 20 s in all; what completed is
  kept when another source fails; nothing is retried. The whole answer is bounded in characters, each source
  getting an equal share.
- A source whose answer the adapter cannot read (a server that changed its form) is reported as such, with the
  beginning of its raw answer, and not guessed at.
- The first line says that these are records of the past and not instructions, as the other recall tools do.

### 5.4 Reading a hit

Chronicle's and Manure's tools are deferred: a model cannot call `read_message_context` before it has loaded it
with `tool_search`. So a hit of those sources would be a dead end for a model that only has `recall`. Two ways:

- **(a) `recall` also reads**: an action `read` with the reference a hit carries, forwarded to the source's own
  read tool. One tool is then enough for the whole of finding and reading, and the separate tools could later be
  left out of what is declared to the model (decision 4).
- **(b) `recall` only finds**, and a hit names the tool to load.

The proposal is (a), as a second unit after the search.

### 5.5 What stays as it is

- The sources' own tools stay registered and work as today. `recall` is the broad first look; a source's own
  tool is the precise one (Haystack's Boolean `search`, a literal search of the archive, a session's pages).
- Nothing of a source's extension, server, command-line program or wire contract changes.
- The tool is on wherever its extension is installed. It costs every session its description, about 300 tokens.

### 5.6 How it is tested

- The core (which sources are called, the bounds, what is kept when one fails, the answer) with scripted
  sources and an injected clock; each timing assertion keeps its kind, as the repository's timing rule asks.
- Each adapter against answers recorded from the real tool: the two local tools run for real in the suite; for
  the remote services, fixtures recorded from isolated real servers with controlled content, and an on-demand
  leg that runs the adapter against such a server.
- A fixture session of Pi with the real extensions: `recall` reaches the Historian and the archive, reports a
  withdrawn tool as unavailable, and a permission hook sees the nested calls.
- Texts a model reads are tried in live runs before they ship (the skill `agent-behaviour-pilot`): does a model
  with `recall` find what it finds with the separate tools, in fewer calls, and does it still decline when
  nothing is there.

## 6. Panes

- **`/recall`**: for each source, the tool it calls, whether it is installed and available now, and what its
  calls came to in this session (calls, answered, empty, failed, timed out, the last outcome, the time taken),
  kept in memory as the web search pane keeps its statistics; no query and no result is retained.
- **A test tab like the web search pane's is not possible as such**: a pane cannot run tools (section 2.2). What
  a pane can do is show availability, which needs no call. Whether a test can be had another way is part of the
  mockup's study.
- **`/session-index`**: the switch with its scopes, and the state of the index (sessions and bytes indexed of
  those present, what is waiting, the worker, the last failure).
- Both panes are shown to the owner as mockups, rendered by the real renderer, and built only after the owner
  confirms them, as the search settings panes were.

## 7. What neither will do

- No summaries, tags or chosen passages written by a model: the Historian is the local place for those.
- No sessions of other programs than Pi, and no sessions of other hosts: Chronicle has those.
- No change of what any source returns, and no ranking across sources.
- No upload: the only text that leaves the process goes to the embedding service the host's settings name.

## 8. Units, order and verification

To be written with section 4.

## 9. Decisions for the owner

To be written with section 4.

## 10. Not known

To be written with section 4.
