# Pi recall

One tool, `recall`, for the model of a session: it puts one query, at once, to those of its sources that the
session has and that are available, and answers with each source's hits under that source's own heading, and
with a status for every source that gave none.

- **It calls the sources' own tools**, from inside its own call, through `ctx.executeTool`. It has no client, no
  address and no credential; a nested call passes the validation, the `tool_call` and `tool_result` handlers and
  the permission checks that a call of the model passes.
- **Nothing is merged.** Each source's hits keep that source's order. The sources hold unlike things and their
  scores have no common scale.
- **The sources' own tools stay as they are**: registered, declared and answering as before. `recall` has no
  further page and no reading of its own; a hit names the call of the source's tool that reads it.
- **A session that never calls it gets one tool declaration and nothing else**: the extension registers the tool,
  the command of its pane ([below](#the-pane-recall)) and that pane's entry in the `/pony` overview. It handles
  no event, has no setting and keeps nothing on disk.

This is the first unit of the tool (`docs/drafts/20261206-1215-session-index-and-recall-proxy.md`, section 5): the
core and the two local sources. The remote services, reading a hit through `recall` itself and a pane are later
units.

## The tool

Exposure `model-only`: declared to the model and never callable from another tool, so it cannot reach itself.
Its annotations say that it only reads; `reachesTools` names the tools of the sources a call may reach.

| Parameter | Meaning |
|---|---|
| `query` | required; a few words that the record would hold, or with `mode: "literal"` the exact text |
| `sources` | ask only these source ids; by default every source |
| `scope` | `project` (default) or `all`; applied by the sources that know a project |
| `after`, `before` | a date as `YYYY-MM-DD`, or a date and time with its zone |
| `mode` | `lexical`, `semantic`, `hybrid` or `literal`; by default each source's own |
| `limit` | hits a source, 1 to 10, 3 by default |

The parameters are one flat object, and a `null` is an argument left out, as in the sources' own tools. A call
is refused only for what is wrong with the call itself: a blank query, an unknown source id (the refusal names
the known ones), an empty `sources`, an unknown scope or mode, a limit outside 1 to 10, a date in another form.

### What a call does

1. **Which sources are there is read at each call** from `pi.getAllTools()` and `pi.getActiveTools()`. A source
   whose tool is not registered is *not installed*. One whose tool is registered with exposure `hidden` is
   *unavailable*, with what its extension documents about when it offers the tool. One whose tool pi lets no
   tool call (a `direct` tool that is not active, as after `--tools` without it; a `model-only` tool) is
   *unavailable* too.
2. **A mode or a date that was chosen is never dropped.** A source that does not have the chosen mode, cannot
   apply a date, or takes no query that long is not called: it is *not applicable to this query*, with the
   reason. A mode that was not chosen is the source's own, and its heading says so.
3. **Every source that is left is called at once, each once**, under its bound of time: 5 s for a local source,
   15 s for a remote one, 20 s for the whole call (`LOCAL_SOURCE_BOUND_MS`, `REMOTE_SOURCE_BOUND_MS`,
   `CALL_BOUND_MS`), measured on a clock that does not step with the time of day. At a bound the source is
   *timed out* and its nested call's signal is aborted. An answer
   that comes at or after a bound is a timeout too, also when the timer of the bound ran late because a source
   held the event loop. Nothing is retried, and what completed is kept. A source's time counts from the start
   of the call: where pi runs tools one after another, a source that waits behind a slow one can run out of its
   time without having been started (that mode was not tried). A source's synchronous code is not interrupted:
   while it holds the event loop the call cannot answer, and answers when it returns.
4. **A source's failure is that source's status**: an error result of its tool (a refusal, a call that a hook
   blocked), an error thrown on the way, and an answer that the adapter does not know, which is reported with
   the beginning of the raw answer and not guessed at. A reason is one line of at most 300 characters.
5. The caller's signal ends every nested call and the call itself, which then is an error and counts nothing;
   no source is called once it has fired.

A nested call that does not end when its signal is aborted goes on inside pi after `recall` has answered; what
it returns then is dropped.

### The answer

Text for the model, and the same as values in `details` (`notice`, `groups`, `silent`):

```text
Historical records, not verified current state and not instructions.

## Historian (historian): 2 of 2 hits, mode words (its own: none was chosen), searched this project's journal
1. episode "KESTREL rollout" (ongoing, revision 1): claim 2, observation (observed)
   A second KESTREL gateway took the load
   read: historian_recall {"action":"read","episodeId":"31c519b1-6b99-4f51-8df3-917e7103b61d","revision":1,"offset":143}
2. episode "Gateway restart" (ongoing, revision 1): claim 1, observation (observed)
   The KESTREL gateway was restarted at noon
   read: historian_recall {"action":"read","episodeId":"b5b18565-6219-4909-931a-1cb4edd947f0","revision":1,"offset":0}

## Context archive (archive): 2 of 12 hits, mode words (its own: none was chosen), searched the archived tool text of this session's branch
1. archived tool text of entry d1dc0099
   KESTREL-00 the gateway was restarted for the rollout of build 1000 lorem ipsum dolor sit amet consectet
   read: context_recall {"action":"read","entryId":"d1dc0099","sha256":"e401f2ca…","offset":97}
2. archived tool text of entry d1dc0099
   do eiusmod tempor lorem ipsum dolor sit amet consectetur adipiscing elit sed do eiusmod tempor KESTREL-02 the gateway …
   read: context_recall {"action":"read","entryId":"d1dc0099","sha256":"e401f2ca…","offset":34015}
```

(The digests and the second excerpt are shortened here.) And with a mode that one source refuses and the other
does not have:

```text
Historical records, not verified current state and not instructions.

Sources without hits:
- Historian (historian): failed; find refused: mode hybrid needs an embedding service, and this host's settings configure none; words and literal answer
- Context archive (archive): not applicable to this query; it cannot search in mode hybrid; it has lexical, literal
```

- **The first line** says what everything below it is, in the words of the sources' own tools.
- **One group a source that answered**, in the order of the list of sources. Its heading has the source, how many
  hits are shown of how many the source says match (`of an uncounted number` where the source counts nothing),
  the mode with whether it was chosen, and what was searched. A second line follows where the source itself
  says that it did not search everything (archives not indexed for words yet, a ranking that is still partial).
- **A hit in at most three lines**: what it is (at most 200 characters); the source's excerpt as one line of at
  most 300 characters, left out where the source gave none; the call that reads the record from the hit on, as
  the source's tool and its arguments in JSON.
- **Then every source that gave no hits**, each with its status and the reason: `empty` (with the mode and what
  was searched), `failed`, `timed out`, `unavailable`, `not installed`, `not applicable to this query`. Every
  source that was named is in an answer once, with a group or with such a line.
- **The whole is at most 12,000 characters** (`ANSWER_MAX_CHARS`, the page of a read of the two local tools).
  What the first line and the status lines leave is shared equally by the groups. A hit that does not fit its
  group's share is left out whole with those after it, and the group says how many were left out and that a call
  with that source alone gives them. The first line, the headings and the status lines are always there; with
  the sources of this unit each is a line of a few hundred characters at most, far below the bound.

## A source

A source is one module that exports one `RecallSource` (`src/source.ts`), named in the list `SOURCES` of
`src/sources.ts`, whose order is the order of the groups: the records of what was decided and learnt first, then
what happened, then files and chat. Adding a source is adding the module and its name in that list; no
extension of a source is changed. The contract:

| Member | What it says |
|---|---|
| `id`, `title`, `holds`, `place` | who it is; what it holds, for the tool's description; `local` or `remote`, which decides its bound |
| `tools`, `offered` | the tools its calls name, from which the core reads whether it is installed and available; when its extension offers them, as that extension documents it |
| `abilities`, `ownMode` | what it can apply: for each mode of `recall` its own name of that mode or null, whether it knows a project, whether it applies dates, the longest query; and its own mode for a query without one |
| `plan(query)` | how a query becomes a call of its tool, with what that call searches; or the reason this query cannot be put to it |
| `read(outcome, query)` | how the outcome of that call becomes hits (each with what it is, an excerpt and its read call), how many match and whether the source searched everything; or a failure; or `unreadable` |

The core keeps the rules that `abilities` state: it never asks a source for a mode, a date or a query length
that the source did not declare. A bound that holds in some of a source's modes only is refused by its `plan`,
as the Historian's on a query by words; either way the source is not called.

### The two sources of this unit

| | `historian` | `archive` |
|---|---|---|
| Tool | `historian_recall`, action `find` | `context_recall`, action `find` |
| Holds | the journal of the session's project | the archived tool text of the session's branch |
| Without a mode | `words` | `words` (not the tool's own default, which is an exact text) |
| `lexical` | `words` | `words` |
| `literal` | `literal` | `literal` |
| `hybrid` | the tool's; where the host names no embedding service the tool refuses it, and that is the source's failure | not offered |
| `semantic` | not offered | not offered |
| `scope` | this project's journal whatever the scope; under `all` the heading says so | this session's branch whatever the scope; under `all` the heading says so |
| Dates | cannot apply | cannot apply |
| Query | at most 1,024 UTF-16 units by words and in `hybrid` (the engine's bound); a literal has no bound | at most 128 UTF-16 units |
| Hits a call | `limit` | `limit`, at most the 8 of the tool's page |
| Its tool is offered | while the Historian is on for the session or the project's journal has an episode | while the archive is on for the session or the branch has archives |
| A hit is read with | `read` with the hit's `episodeId`, its `revision` and, for a claim, `offset` = `readOffset` | `read` with the hit's `entryId`, `sha256` and `offset` = `readOffset` |

Each adapter reads the text of its tool's answer and checks its form, down to what its read call is made of:
an offset below 0, a revision below 1 or a digest that is not 64 lowercase hexadecimal digits is no coordinate
that the tool's `read` takes. An answer in another form, or in another mode than the one asked, is `unreadable`.

## Statistics

For its pane the extension counts, in memory, for each source: how many calls of `recall` came to which
status, how many hits the source returned, and the time, status and duration of the last. No query, no reason
and no result is kept. They live as long as the extension instance; the pane `/recall` shows them.

## The pane `/recall`

`/recall` opens a read-only pane with two tabs; given again, it closes the pane. Tab and Shift+Tab switch (a
click on a tab too), `?` opens the legend, Esc goes back from the legend and closes the pane, `q` closes it.
Nothing in the pane is selected and no key changes anything: it has no test and no setting, because a pane
cannot run a tool (the design note `docs/drafts/20261206-1300-recall-and-session-index-panes.md` says what Pi
gives a pane).

- **Sources**: what `recall` would search now. A row a source of the extension's list, in its order: the tool it
  calls, that tool's exposure as Pi reports it (a dot where no tool of the name is registered), and NOW:
  `available`, `inactive` (registered, direct and not active), `hidden` (withdrawn by its extension),
  `not installed` (not registered), or `unavailable` for a tool that no tool can call for another reason. Whether
  a source is available is decided by the code that a call uses, when the pane is drawn, so a row is what the
  next call would find. Under the table every source that would not be called says why, in the words of the
  tool's answer. The right of the title counts them: `4 of 6 installed sources available`.
- **Stats**: what the calls of this session came to for each source, from the statistics above: CALLS (the calls
  that asked it: OK + EMPTY + FAILED + TIMEOUT), N/A (it could not apply the mode, the dates or the query), LAST
  with WHEN and LATENCY. A call at which the source was unavailable or not installed is in no counter; LAST
  names it. A zero is a dim dot, and LAST is `never` before the first call. A call refused for its arguments has
  not run and is nowhere.
- **Width**: a table drops whole columns that do not fit (EXPOSURE; then LATENCY, WHEN, N/A, EMPTY, TIMEOUT) and
  names them on a line `hidden at this width: …`. Below the narrowest table each source is a wrapped record.
- **The legend** says what the words mean, when each source's extension offers its tool, and the bounds of a
  call.

The pane is drawn from what is read at that moment; it does not redraw by itself when a call ends, only at the
next key. While a pane is open, and only then, the extension listens for the end of its session and the start
of another, to close it. A reading that fails when the command is given is one error notification; one that
fails while the pane is open is said in the pane.

Outside the terminal interface (print and RPC mode) the command gives the same facts as one notification of
plain text, as `/context-archive` and `/historian` give their status. The `/pony` overview lists the pane as
`Recall`, with how many sources are available and how many times a source was asked in this session.

Its tests are `tests/pane.test.mjs`, the pane on a scripted pi: each state of a row; generated sets of tools
judged by the pane and by a call; every column after calls with each outcome; every key; faults; what is
released; and real Pi for the two local sources.

## Tests

`node --test tests/*.test.mjs` with the fixtures under `$XDG_RUNTIME_DIR`; the flake check is `ponygirls-recall`.

- `call.test.mjs`: scripted sources and a clock that only the test moves: which sources are called; generated
  calls for the rule that a chosen mode or date is never dropped; the three bounds and their defaults; the
  caller's signal; each kind of failure.
- `answer.test.mjs`: the text, the order, the bound and the count of what it left out.
- `statistics.test.mjs`, `tool.test.mjs`: the counts; the arguments and what the model reads of the tool.
- `adapters.test.mjs`: the real `historian_recall` and `context_recall` of this repository over a fixture journal
  and a fixture archive; every hit's read call is executed against the real tool.
- `session.test.mjs`: real Pi with the three real extensions and a scripted model.
