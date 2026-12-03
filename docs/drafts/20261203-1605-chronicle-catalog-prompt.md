# Prompt for the storage-ports session: Chronicle's MCP catalog and what it costs in context

Written 2026-12-03 by the session that reworked the pi extensions' tool definitions (branch
`agent/tool-definition-size`; report `docs/drafts/20261203-1430-tool-definition-size.md`). The owner decided
(decision Q347) that this problem belongs in the storage-ports campaign's scope instead of being edited from
outside. Paste what follows the line into that session.

---

Take one more problem into the campaign's scope: Chronicle's MCP tool catalog costs more context than it needs
to. Another session measured it and found where the size is; it did not edit Chronicle, because the tools' text
is yours (CH-M1 to CH-M1-3) and its live-provider leg is still open. Treat everything below as that session's
observations and suggestions, not as the owner's requirements: the owner asked only that you include the problem.

## What was measured

From `Mcp.tools` of `chronicle/server/src/main/scala/chronicle/Mcp.scala` at `ae730d4bd` (unchanged on `main`
at `9ff3ffe0d`), by the estimate of `ponygirls-tools-explorer` for Claude models: the JSON of one declaration
`[{name, description, parameters}]` at 2.7 characters per token, with the name as pi registers it
(`mcp__chronicle__<tool>`).

| Tool | Declaration, characters | of them description | of them parameters | about, tokens |
|---|---:|---:|---:|---:|
| `search_sessions` | 5,472 | 2,201 | 3,196 | 2,030 |
| `search_tags` | 3,525 | 808 | 2,646 | 1,310 |
| `list_facets` | 2,641 | 499 | 2,071 | 980 |
| `read_message_context` | 1,889 | 620 | 1,189 | 700 |
| `get_session` | 1,766 | 518 | 1,177 | 655 |
| `get_messages` | 1,670 | 307 | 1,291 | 620 |
| `get_chunks` | 1,494 | 133 | 1,291 | 555 |
| `ingest_status` | 677 | 139 | 465 | 250 |
| `related_sessions` | 598 | 56 | 466 | 220 |
| `whoami` | 513 | 92 | 355 | 190 |
| all ten | | | | about 7,500 |

The server's `instructions` are 1,595 characters more. The deployed server still serves the catalog from before
CH-M1, at about 5,000 tokens.

In pi the server is deferred: nothing is paid until a session loads tools with `tool_search`, and then only the
loaded tools are declared, each with its own text and nothing of the others'. Claude Code and Codex declare what
their own configuration says.

Where the size is: parameters that several tools carry word for word.

| Parameter | Characters each | On tools | Characters beyond the first |
|---|---:|---:|---:|
| `responseFormat` (description 205) | 279 | all 10 | 2,511 |
| `producerSessionIds` (description 406) | 544 | 3 | 1,088 |
| `producerSessionId` (description 448) | 532 | 3 | 1,064 |
| `tags` | 299 | 3 | 598 |
| `sessionIds` | 270 | 3 | 540 |
| `sessionId` | 175 | 3 | 350 |
| `gitBranch`, `project`, `before`, `after` | 133 to 168 | 3 each | 1,192 |
| the rest (`limit`, `revision`, `generationId`, `offset`) | 49 to 62 | 2 to 6 | about 640 |

Together about 7,990 characters, or about 2,960 of the 7,500 tokens.

## What limits a reduction, as that session read it

- `McpSearchGuidanceTest` (the case on MCP discovery, lines 77 to 109 at `ae730d4bd`) requires the id guidance,
  phrase by phrase, on the `sessionIds` and `producerSessionIds` parameters of each of `search_sessions`,
  `list_facets` and `search_tags`, and on the `producerSessionId` parameter of each of `get_session`, `get_chunks`
  and `get_messages`, the refusals included ("conflict", "More than 1000 sessions named: invalid; read one by
  sessionId", "not-found"); and many phrases of the descriptions and of the server's `instructions`. You know
  which of these are requirements and which are how the tests happen to be written.
- A tool loaded alone has to explain itself: with deferred exposure a model often holds one or two of the ten.
- The catalog's text is also in `chronicle/web/tests/tool-catalog-fixture.ts`, in
  `chronicle/eval/relevance/tests/data/recorded-agent-catalog.json` and in what the dashboard's tool catalog shows.
- The live-provider leg for the tools' text has not run. A reduction made before it lets the leg run once, on the
  final text; a reduction made after it needs the leg again.

## Evidence from the other session's pilot that bears on how to shorten

`scripts/tool-definition-pilot` compared old and new definitions of sixteen pi tools on six models (three Claude
models, one behind an OpenAI-compatible API, two GPT models), about 7,000 sessions in four batches and a
confirmation; its README has the protocol, the amendments and the counts, and
`docs/drafts/20261203-1430-tool-definition-size.md` the summary. What transfers:

1. Saying a thing once and pointing to it from other places did not work. A nested argument declared as an empty
   object whose description named the place of its fields was sent as `{}` by a mid-sized Claude model in 2 of 4
   sessions, and left out by another model. So "see `search_sessions` for the id rules" on `list_facets` is a risk
   beyond the tool being loaded alone.
2. Descriptions on nested fields carry weight for weaker models. The same fields declared without their
   descriptions were filled correctly by three Claude models (23 of 23) and wrongly by a fourth model in 5 of 10 (a
   value put inside the neighbouring object); with the fields described again but the tools' descriptions
   shortened, the same model did it in 4 of 27, against 0 of 56 with the old text.
3. Repetition was not idle in the long tools. Every shorter text of the four largest tools (nested arguments, long
   calls, or text that decides whether the model calls the tool at all) made at least one of the models it was run on
   call worse, and those four are unchanged. What got shorter and held on all six models: tools whose call is one flat set of
   arguments that a user's request drives directly. The first candidate was 22% smaller; 7.7% remained.
4. What held in those tools: one fact in one place within a tool (not in the description and again on the
   parameter); no schema keywords for bounds the tool checks itself with a message that names the field, except a
   bound that models do exceed in saved sessions; one `enum` node instead of a union of constants (in five tools;
   in two others it was one of four changes made together after which one model misplaced a field, so it is not
   shown harmless there). A root-level union reaches Claude models through pi as an empty parameter list;
   Chronicle's schemas have none.
5. On reading such a comparison: at 4 to 36 sessions per scenario, two runs of one text differed by as much as two
   texts did (4 and 9 of 24; 22 and 13 of 36). Run the old text twice in the same batch and read every difference
   against that pair; a rule's rate of rejecting an unchanged text belongs beside the rule before the runs.
6. From the last two runs of that pilot: the rate of one fault with one text moved between the hours of a day (1 of
   20, later 20 of 72), so compare only arms that run at the same time, and when a difference is small count
   processes, not sessions. And a change in one tool's text showed in the calls of another: two phrases about a CSS
   selector in a web reader's description doubled the invalid JSON one model wrote into a delegation tool's
   arguments (30% against 15%, eight processes of 72 sessions each).

## Suggested unit of work

1. Decide, with the owner if needed, whether "every tool carries the full id guidance" stays a requirement. If it
   stays, the saving is in wording, not in structure.
2. Candidates, by saving and risk:
   - `responseFormat`: its description (205 characters) on ten tools. A shorter one, for example "json (default)
     or text: a readable report with exact source blocks; text reaches the result's byte budget sooner", saves
     about 100 characters per tool, about 370 tokens with all ten declared, and changes no guidance.
   - `producerSessionId` and `producerSessionIds` (448 and 406 characters, three tools each): shorten in place.
     Their sentences on what is refused (`invalid`, `not-found`, `conflict`) say what the server answers anyway,
     and the test pins them: whether a model needs them before the call is a question for the live leg, and
     dropping them changes what CH-M1 specified.
   - `search_sessions`: its description (2,201 characters) and its `query` parameter (688) are the largest single
     texts. Check each fact for a second statement on a parameter or in the server's `instructions`.
   - The filter parameters on three tools are the schema itself; nothing to gain without changing the API.
3. Measure before and after with the table above. To dump a checkout's catalog, a throwaway test is enough (do
   not commit it):

   ```scala
   package chronicle
   class TmpCatalogDump extends munit.FunSuite {
     test("dump the MCP catalog") {
       val mcp=new Mcp(null.asInstanceOf[Application])
       val out=io.circe.Json.obj("tools"->mcp.tools,"instructions"->io.circe.Json.fromString(Mcp.instructions))
       java.nio.file.Files.writeString(java.nio.file.Paths.get(sys.env("CATALOG_OUT")),out.noSpaces)
     }
   }
   ```

   `CATALOG_OUT=/tmp/catalog.json nix develop .#chronicle --command chronicle/scripts/sbt.sh "testOnly chronicle.TmpCatalogDump"`,
   then per tool `ceil(len(json.dumps([{"name": "mcp__chronicle__" + name, "description": d, "parameters": schema}], separators=(",", ":"), ensure_ascii=False)) / 2.7)`.
4. Verify as the campaign verifies Chronicle (`scripts/verify chronicle`), regenerate the fixtures that hold the
   catalog, and run the live-provider leg on the final text. If you want a comparison of old and new text on tool
   calls, `scripts/tool-definition-pilot` has a runner that builds two arms from two commits, refuses every tool
   call and grades the arguments; its scenarios are for pi's tools and would need Chronicle ones.

## Not decided here

Whether the reduction happens before or after the live-provider leg, and whether the per-tool repetition of the
id guidance stays a requirement. Both are the campaign's and the owner's.
