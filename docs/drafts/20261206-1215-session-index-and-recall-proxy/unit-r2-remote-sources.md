# Unit R2: the recall tool's adapters for Haystack, Chronicle, Manure and Blabber

Read first: the brief of unit R1 (`unit-r1-recall-core.md`) and what R1 built (the README of
`nix/pkg/pi-extensions/ponygirls-recall/` states the contract of a source); the proposal
`docs/drafts/20261206-1215-session-index-and-recall-proxy.md`, sections 2.1, 2.7 and 5; for each service what a
model reads about it (`nix/hm/chronicle/context.md` and `nix/hm/chronicle/skills/recall-sessions.md`,
`nix/hm/manure/context.md`, the Haystack and Blabber sections of the Home Manager modules) and the definition of
its tools (`chronicle/server/src/main/scala/chronicle/Mcp.scala`, `haystack/server/.../http/Mcp.scala`,
`manure/manure/mcp.py`, `nix/pkg/pi-extensions/ponygirls-blabber/README.md`);
`docs/drafts/20261204-1930-search-unification.md`, section 2, for each service's query dialect.

## What is fixed

Four sources join the list, each one module under the contract of R1, in the proposal's order (Haystack first of
all; Chronicle after the session index's future place; then Manure and Blabber). No service, tool,
command-line program or wire contract is changed: an adapter calls the tool that is there.

| Source | Calls | Without a chosen mode | A chosen mode | Project scope | Dates | A hit is read with |
|---|---|---|---|---|---|---|
| `haystack` | `mcp__haystack__retrieve` | the tool's own default | `lexical`, `semantic`, `hybrid` | `project` = the repository's name | cannot | `mcp__haystack__get` with the key |
| `chronicle` | `mcp__chronicle__search_sessions` | `lexical` | `lexical`, `semantic`, `hybrid` | `project` = the working directory | `after`, `before` on a session's start | `mcp__chronicle__read_message_context` with the hit's session, view and anchor |
| `manure` | `mcp__manure__search` | the tool's own default | as a `mode:` term of the expression | a `project:` term, if the dialect has one | only if the dialect has such a term | `mcp__manure__get_artifact` with the id |
| `blabber` | `blabber`, action `search` | the tool's own default | `lexical`, `hybrid` if the tool takes them | none: it searches what the tool searches | cannot | `blabber`, action `read` |

- **Chronicle's default is `lexical`**, not hybrid: its semantic and hybrid modes ran to a 30 s deadline under
  a filter that few sessions pass (Haystack record `ponygirls:pitfall-chronicle-semantic-search-rare-filter-deadline`),
  and a project is such a filter. `hybrid` and `semantic` are used when chosen, under the remote bound.
- `literal` none of the four can do: not applicable, with the reason.
- The repository's name is `projectDisplayName(resolveProject(cwd))` of `ponygirls-inbox/src/project.ts`; under
  scope `all` no project is given. Each heading says what was applied, as R1's do.
- The free text is passed as the query. Where a service's query is a language of its own (Chronicle's lexical
  syntax, Manure's expression), say in the README what a quote, a minus or a colon in a caller's query does,
  and make sure that no text of a caller can become an attribute term or a mode that the caller did not
  choose through `recall`'s own parameters.
- A remote source has the remote bound of R1 (15 s). A server that is not configured is "not installed"; one
  that is configured and not connected is that source's failure with the reason Pi gives.
- **What a hit shows**: Haystack: the key, the matching field and the snippet; Chronicle: the session's id,
  start and project, and the best passage; Manure: the artifact's id, name, tags and time; Blabber: the room,
  the sender, the time and the excerpt. Each within R1's bound of 300 characters for an excerpt.
- An answer in a form the adapter does not know is "unreadable", as R1 defines it. These are remote services
  whose deployed version can differ from this repository's: read defensively, never guess.

## Fixtures come from the real tools

An adapter is delivered only with a test against an answer that the real tool gave, on controlled content
written for the test (nothing private, nothing of the production services):

- For each service, a script under `nix/pkg/pi-extensions/ponygirls-recall/tests/real/` that starts the
  service's own server from this repository on a database or directory it owns, as that service's own suites
  do (`scripts/verify` and the `scripts/test.sh` of each service show how), puts the controlled content, calls
  the tool as Pi would (through the server's MCP endpoint, or for Blabber through the extension's tool), and
  records the raw outcomes as fixture files that are committed. The check `ponygirls-recall` runs the adapters
  against the recorded fixtures; the script is the on-demand leg that records them again and fails when an
  answer's form has changed.
- Say for each service how its fixture was made and at which commit. If a real server of a service cannot be
  started within this unit, stop at that service, report why, and deliver the others: an adapter without a
  fixture from its real tool is not delivered.
- The cases: hits; no hit; each mode the adapter passes; the project filter; for Chronicle the dates; an error
  of the tool (a refused query); and the read call of each hit executed against the same real server.

## What the tests must show

1. For each source: a query becomes exactly the call the table says, for every mode, scope and date; what it
   cannot apply makes it "not applicable" and uncalled.
2. No text of a caller's query changes the mode, the scope or the filters (generated queries with the
   dialect's metacharacters).
3. Each recorded real answer becomes the hits it holds; each hit's read call, executed against the real server
   when the fixture was recorded, returned that hit.
4. An answer of an unknown form, a cut answer, and an error result are that source's status, and the other
   sources' hits are kept.
5. R1's tests pass unchanged; list each line of an existing test that changed, with its reason.

## Paths, rules, checks

- Yours: `nix/pkg/pi-extensions/ponygirls-recall/`; the check in `flake.nix` if the fixtures need something.
- Not yours: the four services, their clients and tools, the other extensions, the Home Manager modules.
- The rules of `docs/drafts/20261205-1815-local-search-engine/campaign.md` and of R1's brief hold: your worktree
  only; no real agent directory; no production service is called, and no credential is read or printed: the
  servers you start are yours and local; a checkpoint commit at least every fifteen minutes; every run bounded;
  no push; where the brief is silent, the smaller thing, listed in the report.
- Checks, all exit 0 on the committed tree: the bundle, `ponygirls-recall`, `ponygirls-historian`,
  `ponygirls-context-archive`, `pi-providers-hm-eval`, and the check of `nix/tests/subagents-policy-shape.nix`.

## Report (at most 450 words)

The head commit; for each service: delivered or not, how its fixture was made, what a caller's quote, minus
and colon do, and one real hit as `recall` shows it; the tests of the five properties and how you know 2 and 3
fail without what they guard; the existing test lines changed; the places left open; the checks with exit codes
and the case count; what you did not verify.
