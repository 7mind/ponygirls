# Unit R4: recall reads a hit

Brief of 6 December 2026 for one agent. Read `review-rules.md` in this directory first; it binds the unit.

## Why

A hit of `recall` carries a line `read:` with a tool and its arguments, and a model follows it by calling
that tool. In a real session the tools of Chronicle and Manure are deferred: a model cannot call
`mcp__chronicle__read_message_context` before it has loaded it, so for a model that has only `recall` such a
hit is a dead end. The proposal's section 5.4 answers with "`recall` also reads", and the owner accepted it
(inbox Q489: "All four as proposed."). The sources' own tools stay declared for now (the same answer), so
this unit adds a way and takes none away.

## What is fixed

1. **One more parameter, `read`**: an object `{ tool, args }`, exactly what a hit's `read:` line shows. With
   it `recall` calls that tool with those arguments from inside its own call (`ctx.executeTool`, as a search
   does) and returns what the tool returned. `query` becomes optional; exactly one of `query` and `read` is
   given, and a call with both or with neither is refused before anything is called, with a reason that names
   both.
2. **Only the reads of the sources.** Each source says what a read call of its own is: the tool and, where a
   tool has several actions, the action, from the same place its read lines are made of, so that the two
   cannot differ. A `read` that no installed source knows as its own is refused before any call. `recall`
   is thereby no way to run another tool or another action (a write to Haystack, Manure's fetch, a search):
   a test tries every tool name registered in the fixture session, and every action of the tools that have
   several.
3. **Availability and bounds are a search's**: the one `presence()` decides whether the source's tool can be
   called (a source that is switched off or not installed gives its status and reason, no call); the bound of
   the source (`LOCAL_SOURCE_BOUND_MS`, `REMOTE_SOURCE_BOUND_MS`) ends a read that takes longer, and the
   answer says so. No new constant.
4. **The answer of a read**: the first line that every answer of `recall` has; one line that names the
   source and the tool that read; then the tool's text as it gave it, not laid out again. Where it is longer
   than the answer's bound (`ANSWER_MAX_CHARS`) it is cut at the bound and a last line says how many
   characters were left out and which tool gives the whole. An error result of the tool is the read's
   failure, with the tool's reason as one bounded line. `details` name the source, the tool and what was
   cut, and hold nothing of the text.
5. **What a model reads otherwise stays**: the read lines of answers are the same bytes; the description
   gains what is needed to say that a read line can also be given to `recall` as `read` where its tool is not
   among the model's tools, and the parameter's own text; nothing else of the texts changes. Report the size
   of the tool's declaration (description and parameters as Pi sends them) in characters before and after.
6. **The pane and the statistics do not change**: they count searches. The README says that a read is not
   counted.

## Tests

- For every source that has a read line, from answers recorded from the real tool (the fixtures of R1, R2
  and R3, extended by recorded reads where they hold none): each read line of a recorded search, given to
  `recall` as `read`, returns after its two head lines the text that the tool returns when called directly.
- A real session of Pi in which the model's tools are `recall` alone, with the sources' tools registered but
  not offered (hidden, or deferred as an MCP server's are): a search, then a read of one of its hits through
  `recall`. This is the case the unit is for. If Pi refuses a nested call of a tool that is deferred and not
  loaded, stop and report it with the reproduction: the unit's premise would be false.
- The refusals of 1 and 2; a source switched off (the session index) and one not installed; a read that
  outlasts its bound, under a controlled clock, with the production constants asserted; a result longer
  than the bound; an error result.
- A permission hook of the fixture session sees the nested read as it sees a nested search.
- Each test fails without what it guards; for three of them say how you know.

## Paths and rules

- Yours: `nix/pkg/pi-extensions/ponygirls-recall/` and its check's wiring in `flake.nix` if a fixture needs
  it. Not yours: any source's extension.
- The base of the unit is the main line commit that your task message names.
- No guard for tool results exists any more (`review-rules.md`, "Decided by the owner: not a finding"): a
  read's text is passed on as the tool gave it.
- A checkpoint commit before any long run and at least every fifteen minutes; every run bounded; no push.
  No session of Pi in the owner's `~/.pi/agent`.
- Checks on the committed tree, all exit 0: the bundle `.#ponygirls-pi-extensions`, and the checks
  `ponygirls-recall`, `ponygirls-session-index`, `ponygirls-historian`, `ponygirls-context-archive`,
  `ponygirls-blabber`, `pi-providers-hm-eval`, `subagents-policy-shape`.

## Report (at most 300 words)

The head commit; the parameter and the description's new words, in full; how a source says what its read
is (one example); what the real session with `recall` alone showed, per source; the refusals' reasons as a
model reads them; the declaration's size before and after; the checks with exit codes and the case count;
what you did not verify.
