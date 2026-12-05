# Unit U7b: the command-line client falls back to word search during a hold and during a model change

Specification (part A), 2026-12-05, corrected after its review (the campaign's `evidence/U7b/review-spec-1.md`: seven
findings, all taken, each cited line read again); nothing is built. It starts from section 15.2 of
`docs/drafts/20261205-0900-chronicle-embedding-space-change-spec.md` ("15.2" below; "U7" is that document's unit) and
answers the two points its review left open. The owner's decision, Q444: "Fall back in both cases: during a hold and
during a model change, a search without --mode shows word-search results with a notice that says why (and, for a
change, how far it is); built with the model-change unit". Paths without a root are under `chronicle/`; `S/` is
`chronicle/server/src/main/scala/chronicle/`, `T/` is `chronicle/server/src/test/scala/chronicle/`. Marks: **[R]**
read in this worktree at `f6f9ae28c`; **[S]** stated by U7's specification, whose code (branch `agent/em-u7`) was not
opened; **[I]** inferred from what was read. No test, build or server was run.

## 1. What was read

- **[R] The guard has two methods and each is one refusal.** `EmbeddingGuard.before` "fails `model-identity` while the
  binding's state is `Changed`"; `EmbeddingGuard.answer` fails `model-identity` unless the answer carries exactly one
  stamp of the bound manifest (`shared/model-http/…/EmbeddingService.scala:74-83`; the implementation,
  `HttpEmbeddingService.scala:141-150`). Both raise `RetrievalError`, a final case class (`Retrieval.scala:14`).
- **[R] Two callers fold the two into one error.** The shared client, which Haystack, Manure and Blabber use
  (`shared/model-http/…/ModelHttp.scala:161`, `:175`), and Chronicle's own request, `ModelHttp.postGuarded`, which
  asks `before` at `S/Models.scala:91` and `:117` and gives `answer` to `JsonHttp.postCheckedF` at `:117`; every
  `RetrievalError` leaves it as `DomainError(code,detail)` (`:91`, `:126`). `DomainError` is an open case class
  (`S/Core.scala:14`) and has a subclass with the parent's code already: `ModelHttpStatus` (`S/Models.scala:76`).
- **[R] Search maps the code.** `S/Application.scala:129-130`: every `model-identity` of a query's embedding becomes
  `unavailable` with `Application.embeddingHeld` (`:140`); the embedder there is `OpenAIEmbedder` unwrapped
  (`S/plugins/ChroniclePlugin.scala:39`). Archive search answers every failed query embedding `unavailable`, "query
  embedding unavailable" (`:121`). `T/EmbeddingHoldTest.scala:18` pins the hold's answer, at `:48` and `:135`, and at
  `:83` for an answer **without** the stamp while the service "reports the bound manifest throughout" (`:87`).
- **[R] The job's error is the guard's code.** An attempt in flight when a hold begins, and one refused for its stamp,
  are stored `model-identity` (`T/EmbeddingHoldTest.scala:39`, `:78`; `docs/operations.md:1010`, `:1013`).
- **[R] The other three services** normalise every failure of a query embedding where the vector is made, to
  `unavailable` with the reason `embedding-failed` (`shared/model-http/…/QueryVector.scala:10`); what each then
  answers differs (section 2, P1). Their indexing events carry the guard's code (`IndexingWorker.scala:62`).
- **[R] The wire.** `Failure { code: str message: str }` (`models/chronicle.baboon:112`): a code's values are no
  members of the model. The socket sends `Failure(d.code,d.detail)` (`S/Http.scala:449`), the MCP tool the same
  (`S/Mcp.scala:219-223`).
- **[R] Three paths reach `Application`'s search**: the socket (`S/BrowserRpc.scala:35`), the MCP route
  (`S/Mcp.scala:70-84`) and the dashboard's MCP tester, whose model calls a tool through `Mcp.invoke`
  (`S/LiveMcpRunTools.scala:10`; `S/Mcp.scala:102-106`; `S/McpTestRuns.scala:220`). No route answers a search by an
  HTTP status: the one that runs an operation admits job operations alone (`S/Http.scala:327`).
- **[R] The client.** `cli/src/main.ts:78-88`: a search without `--mode` whose failure has the remote code
  `model-transport`, `model-timeout` or `model-http` (`cli/src/errors.ts:14-19`) writes one notice and runs once more
  as lexical, with a new deadline (`main.ts:98`). `remoteFailure` (`errors.ts:61-65`) keeps the remote code; the
  server's text is masked, made terminal-safe and cut to 512 characters with its code (`:46-60`); a code outside
  `failures` (`:20-33`) is "The service returned an unrecognized error.", status 6 (`:4-11`); `definiteFailure` reads
  `failures` (`:67`). **Each wire checks differently**: a socket's envelope is checked field by field
  (`cli/src/transport.ts:189`; `cli/src/wire.ts:47-50`), so its failure has a text message, possibly empty; a tool
  error's `code` and `message` are read unchecked (`cli/src/mcp.ts:41`), so there a message can be absent or no text.
  With a bearer token every command asks `GET /api/versions` before its tool call (`main.ts:58-60`, `:175`). Test:
  `cli/test/cli.test.ts:112-139`; document: `cli/README.md:186-196`.

## 2. Who tells a hold from a refused stamp

The guard already tells them apart, by which of its two methods fails; the distinction is lost where a caller gives
both failures one error. So the question is which caller keeps it.

| | Placement | Reach | Cost and verdict |
|---|---|---|---|
| P1 | The shared side: `before` (or the shared client) raises a code of its own. | The interface (`EmbeddingService.scala:76`, `:112`, the coordinator's file), `HttpEmbeddingService`, the shared suite and the hold cases of four services (by grep: `HttpEmbeddingServiceTest`, Haystack `EmbeddingStartTest:583-586`, Manure `EmbeddingIdentityContract`, Blabber `IndexStartContract:352`, `T/EmbeddingHoldTest:39`); `scripts/verify all`. | A new code would not reach the three other services' search answers: it is dropped where the vector is made (`QueryVector.scala:10`), and each service answers in its own way after that (Manure `search-unavailable`, `manure/backend/…/Search.scala:227`; Haystack 503 "query embedding failed" for a named mode and a lexical answer with a notice for its defaulted tool, `EmbeddingStartTest.scala:569-574`; Blabber 503 `unavailable`, `PostgresMainSuite.scala:168`). None of them names a cause, so point 2 does not arise there. What would change is their indexing events' code and Chronicle's stored job error for a held attempt. Nobody asked for that: Q444 is about Chronicle's client, and their logs already have the hold's own line (`ManifestEvent.Changed`). **Rejected.** |
| P2 | `Application` asks the binding's state (`Embedder.onHold`) when it maps `model-identity`. | `S/Application.scala` only. | It reports the state at the time of the mapping, not what refused the request **[I]**: a `before` refusal followed by `Restored` before the read is answered as a refused stamp though no answer was received. Every stub `Embedder` answers `onHold` false (`S/Models.scala:56`). **Rejected.** |
| P3 | `ModelHttp.postGuarded`, the caller that asks the guard itself, marks a failure of `before` by its type. | `S/Models.scala` and `S/Application.scala`. | One class. The cause is observed where it occurs; the code, and so every stored job error, stays. What it does and does not reach: the paragraph below. **Chosen.** |

**The owner of the distinction is `ModelHttp.postGuarded`**: Chronicle's one place that calls `before` and `answer`
separately; the guard's contract makes each call one refusal, and nothing shared and no other service changes.

*What the type reaches* **[R]**. It passes `OpenAIEmbedder` unchanged, whose `map`s act on a success only
(`S/Models.scala:169`, `:175-178`), and reaches `Application.query`. The archive search erases it, as it erases every
failure of a query embedding (`S/Application.scala:121`): intended, U7b.R4. A job in flight keeps its stored code; an
attempt that the guard refused before its request is logged with another exception class, `chronicle.EmbeddingHeld`
for `chronicle.DomainError`, in `window failed` and `job failed` (`S/Models.scala:296-298`, `:664-672`, `:944`)
**[I]**, and an attempt refused for its stamp is logged as today. A request dispatched before the hold began can be
answered during it and fail by its stamp (`EmbeddingService.scala:112-113`): it is a refused stamp (U7b.R3), which is
what was observed of that request.

## 3. Requirements (part 1: the hold; part 2: the change)

| | Part | Requirement |
|---|---|---|
| U7b.R1 | 1 | A failure of `guard.before`, at either place `ModelHttp.postGuarded` asks it, leaves `postGuarded` as `EmbeddingHeld`, a subclass of `DomainError` with the guard's code and detail; a failure of `guard.answer` leaves as today, a `DomainError` that is no `EmbeddingHeld`. |
| U7b.R2 | 1 | `Application.query` answers `EmbeddingHeld` as the code `embedding-held` with the text `Application.embeddingHeld`, unchanged. |
| U7b.R3 | 1 | `Application.query` answers every other `model-identity` of the query's embedding as `unavailable` with `Application.embeddingStampRefused`: "semantic and hybrid search failed: an answer of the embedding service does not carry the stamp of the model the index was built with; word search is not affected". |
| U7b.R4 | 1 | No other answer changes: a job's error stays `model-identity` (the log line of an attempt refused before its request names the class `EmbeddingHeld`), archive search answers every failed query embedding as today, every other failure of a query embedding keeps its code, and no file under `shared/`, `haystack/`, `manure/` or `blabber/` changes. |
| U7b.R5 | 2 | The refusal of pending sessions (U7.R22 **[S]**) has the code `embedding-change` in the place of `unavailable`, its detail unchanged, in the search and in the archive search; the refusal for `unknown` (U7.R19) keeps `unavailable`. |
| U7b.R6 | 1, 2 | The server answers no other mode than the one asked; no member and no version of `chronicle.api` changes (`models/chronicle.baboon`, `models/lock.json`, the generated codecs and `cli/src/schema-data.ts` are untouched). |
| U7b.R7 | 1; 2 adds its code | A search without `--mode` whose failure has the remote code `embedding-held` (part 2: or `embedding-change`) writes one notice to standard error, runs once more as lexical under a `--timeout-ms` budget of its own, and ends as that run ends, with `mode: lexical`; the notice is written before that run is answered (it is on standard error while the run waits), in the human and the `--json` form. |
| U7b.R8 | 1; 2 adds its words | The notice is `chronicle: hybrid search unavailable (<message> [<code>]); showing lexical results`, where `<message>` is the failure's message with every secret of the request masked, as one terminal-safe line, of a longer one its first `SERVER_TEXT_CHARACTERS` (512) characters and an ellipsis, as the client shows every server text; a message that is empty (either wire) or, in a tool error, absent or no text gives the client's own words for the code ("the embedding service reports another model than the index was built with"; part 2: "the archive is embedded again after a change of the embedding model"). |
| U7b.R9 | 1 | The client decides by the remote code alone: no text of a failure is compared, matched or parsed. |
| U7b.R10 | 1; 2 adds its code | A `chronicle search` whose mode the caller named and whose failure has the remote code `embedding-held` (part 2: or `embedding-change`) is not asked again and ends with status 6, without a notice, printing `chronicle: unavailable: Service temporarily unavailable; no automatic mutation retry was attempted.`, followed by ` Server <code>: <message>` where the server sent a message, as for every failure whose text the client shows (Chronicle's server always sends its sentence with these codes); the codes are not added to `failures`, so `definiteFailure` answers false for them as for every code outside it. |
| U7b.R11 | 1; 2 adds its code | `CONTRACT.md` (at `:135`) lists the code, what it means and that only the command-line client's search without `--mode` asks again as lexical; `docs/operations.md:1010` and `:1013` say what a hold and a refused stamp answer; `nix/hm/chronicle/skills/recall-sessions.md:46` names the code beside `unavailable`. |
| U7b.R12 | 1; 2 adds its sentence | `cli/README.md` (at `:186-196`) names the code and the notice's form and says what a fallback costs: two search operations in the place of one, each with what the client sends before a search (with a bearer token `GET /api/versions`; with a session a socket and its `Hello`); during a hold the first is refused before any embedding request is sent; (part 2) during a change the fallback is for a reader whom the server refuses for pending sessions, whose first operation embeds its query before it is refused, for each search without `--mode` while that refusal lasts, and `--mode lexical` is one operation. |

## 4. Choices

| | Choice | Rejected | Why |
|---|---|---|---|
| C1 | P3 of section 2, by a type that keeps the code. | P1; P2; `postGuarded` gives the hold a code of its own; `Application` matches the guard's detail text. | P1 and P2: section 2. A code of its own from `postGuarded` changes the stored job error (`T/EmbeddingHoldTest:39`, `docs/operations.md:1010`). A text match is what U7b.R9 forbids the client, for the same reason. |
| C2 | A refused stamp is `unavailable` with a sentence of its own, and no fallback. | `embedding-held`; `model-identity` passed through. | The first announces a change that was not observed (point 1). The second changes the code of an answer nobody asked to change, and today's client would print it as an unrecognized error. Q444 names a hold and a change only: section 9, point 1. |
| C3 | The codes `embedding-held` and `embedding-change`, as 15.2 (its C16). | Its (a) a field of `Failure`, (b) an operation, (c) the client reads the text. | As there; (a) holds on the socket **[R]** (`cli/src/transport.ts:189`; `cli/src/wire.ts:47-50`): a released client would reject every failure it receives there. A tool error is read unchecked (`cli/src/mcp.ts:41`) and would pass. |
| C4 | Part 1's client knows `embedding-held` only. | Both codes in part 1. | No server sends the second before part 2; `CONTRACT.md` would name what does not exist. |
| C5 | `Http.failure` (`S/Http.scala:34-36`) gets no case for the two codes. | 15.2, point 1: "the two codes take the status of `unavailable`". | No route answers a search by an HTTP status **[R]** (section 1): a case for it handles what cannot occur. |

## 5. What reads a failure's code, and what it shows afterwards

| Reader **[R]** | Today, for a hold | Afterwards |
|---|---|---|
| The dashboard's search view: it sends `ArchiveSearch` (`web/src/Search.tsx:164-167`) and shows the failure's message through `sentence()` (`:34`, `:185`), no code; `web/src` sends no `Search` (by grep) | "query embedding unavailable." (`S/Application.scala:121`) | the same in part 1. Part 2: the text of U7.R22, as with U7 alone. 15.2 cites `Search.tsx:58-64`, which is the read of a result's source text |
| The dashboard's transport (`web/src/transport/baboon.ts:30-32`: three codes stop it) and the socket (`S/Http.scala:448-458`: `unavailable` closes only before `Hello`) | the failure is sent | the same |
| The MCP tool's text (`S/McpText.scala:86-90`) and JSON | `failure.code` `unavailable` | `embedding-held`; part 2: `embedding-change`. The instructions (`S/Mcp.scala:232`) stay true |
| The dashboard's MCP tester (`S/McpTestRuns.scala:257-262`; `web/src/McpTester.tsx:52`) | a tool call that fails `unavailable` ends the run `mcp-tool-failed`, "one-shot test failed; no automatic retry was performed" | unchanged: neither code is in its set, so both end the run `mcp-tool-failed` |
| The operation record (`S/Mcp.scala:224-225`; `S/Http.scala:595-599`; `CONTRACT.md:137`) | `outcome=unavailable` | `outcome=embedding-held`; the contract's sentence is unchanged |
| `T/EmbeddingHoldTest.scala:18` (`:48`, `:83`, `:135`) | `unavailable` thrice | `:48`, `:135`: `embedding-held`; `:83`: `unavailable` with the text of U7b.R3 |
| `chronicle/scripts/ann-budget.py:366-368` | compares a search's failure code with `unavailable` | not changed: run under a hold its two checks fail. It does not measure a hold |
| `chronicle/scripts/upload-bounds.py:1398`: a command-line search with a named mode, classified by `unavailable` in standard error | `unavailable` | `unavailable` still, by the client's own sentence (U7b.R10) |
| `chronicle/scripts/upload-bounds.py:1412`: the MCP tool, classified by `unavailable` in the tool's text | `unavailable` | not changed: under a hold `failed` (neither the code nor the hold's sentence holds the word); a refused stamp stays `unavailable` |
| `CONTRACT.md:135` | lists `unavailable`: "model/profile failure, never lexical fallback" | also lists the code (U7b.R11); the sentence stays true of the server |
| A released command-line client | section 6 | section 6 |

## 6. Across versions (a search without `--mode`)

| Client | Server | During a hold | During a change, for a reader with pending sessions |
|---|---|---|---|
| of today | part 1 | no fallback: `unrecognized error`, `Server embedding-held: <message>`, status 6 | once U7 is built, `unavailable` (U7.R22 **[S]**): no fallback, status 6 |
| of today | part 2 | as above | no fallback: `Server embedding-change: <message>`, status 6 |
| part 1 | of today (`main`) | no fallback: `unavailable` is no fallback code, whatever its text | – |
| part 1 | part 1 | the fallback | `unavailable` (U7.R22 **[S]**): no fallback |
| part 1 | part 2 | the fallback | no fallback: a code it does not know, status 6 |
| part 2 | part 2 | the fallback | the fallback |

Neither side fails to decode the other: a failure has the two fields it has today.

## 7. Cases

| | Part | Suite | Case |
|---|---|---|---|
| N1 | 1 | `T/EmbeddingGuardRequestTest` (beside `:39-48`) | a refusal at the first and at the second `before` is an `EmbeddingHeld` of the guard's code and detail; a refused answer is of the same code and detail and no `EmbeddingHeld` |
| N2 | 1 | `T/EmbeddingHoldTest` (`:20`, `:117`) | during a hold a semantic and a hybrid search through the MCP tool are answered (`embedding-held`, `Application.embeddingHeld`) and never a result; no embedding request is sent; the lexical search answers; the job in flight keeps `model-identity` |
| N3 | 1 | `T/EmbeddingHoldTest` (`:64`) | an answer without the stamp, and one with another, while the service reports the bound manifest: (`unavailable`, `Application.embeddingStampRefused`), each query's request having reached the service, and no line of a hold |
| N4 | 1 | `T/BrowserWebSocketTest` (its fixture takes an `Embedder`, `:69`) | through the socket: an embedder that raises `EmbeddingHeld` gives `Result.Error` with `embedding-held` and the socket stays open; one that raises a plain `model-identity` gives `unavailable` with the text of U7b.R3; a hybrid search is never answered a result |
| N5 | 1 | `cli/test/cli.test.ts` | without `--mode`, a server that answers `embedding-held` with a message holding a secret of the request and control characters, with a human session and with a bearer token, in the human and the `--json` form: hybrid is asked, then lexical; the server of the case leaves the lexical search unanswered until exactly the notice is on standard error, so the notice is there while that search waits (a client that writes it later is never answered and ends by the harness's bound of a child, 10 s); standard error is exactly the notice with the masked, safe message and the code; the result is the lexical one with `mode: lexical`, in the `--json` form exactly the server's result, status 0; when the lexical run fails `forbidden` the notice precedes it and the status is 3; a message longer than `SERVER_TEXT_CHARACTERS` is shown as its first characters, that many, and an ellipsis; an empty message on the socket, and an absent one in a tool error, give the client's own words |
| N6 | 1 | same | no fallback by text: the code `unavailable` with the hold's sentence as its message is asked once, without a notice, status 6 |
| N7 | 1 | same | a named mode (`hybrid`, `semantic`) with `embedding-held`: asked once, standard error exactly the line of U7b.R10, status 6; and, asserted directly, `definiteFailure('embedding-held')` is false |
| N8 | 1 | same | a code the client does not know (`embedding-other`) is asked once and printed as an unrecognized error, status 6 |
| W1 | 2, waiting | U7's `EmbeddingSpaceSearchContract`, `ArchiveSearchTest` **[S]** | pending sessions answer (`embedding-change`, the text of U7.R22) in the search, through both wires, and in the archive search; `unknown`, a short leg and the archive search's failed query embedding keep `unavailable`; a hold during a change answers `embedding-held` (U7's 6.5) |
| W2 | 2, waiting | `cli/test/cli.test.ts` | N5 with `embedding-change`, once with the text of U7.R22 and once with an arbitrary sentence: the notice holds either as sent, with its numbers |
| W3 | 2, waiting | same | N6 with the text of U7.R22; N7 with `embedding-change`, its direct assertion included |

## 8. Single mutations, for an independent run

| | Part | Mutation | Must fail |
|---|---|---|---|
| F1 | 1 | `postGuarded` raises a plain `DomainError` at the first `before`; separately at the second | N1 |
| F2 | 1 | `postGuarded` raises `EmbeddingHeld` for a refused answer | N1, N3 |
| F3 | 1 | `Application` answers every `model-identity` `embedding-held` | N3, N4 |
| F4 | 1 | `Application` answers `EmbeddingHeld` `unavailable`; separately, a refused stamp with the hold's sentence | N2, N4; N3 |
| F5 | 1 | `EmbeddingHeld` has another code than the guard's | N1, N2 (the job's error) |
| F6 | 1 | the search answers the lexical result itself during a hold | N2, N4 |
| F7 | 1 | the client falls back on every `unavailable` of a search without `--mode`; separately, where the message is the hold's sentence | N6 |
| F8 | 1 | the client falls back for a named mode; separately, the code is added to `failures` | N7; N7's direct assertion |
| F9 | 1 | the notice has the client's own words where the server sent a message; separately, the message is shown unmasked | N5 |
| F10 | 1 | the client falls back on a code it does not know | N8 |
| G1 | 2 | the refusal of pending sessions answers `unavailable`; separately, `unknown` answers `embedding-change` | W1 |
| G2 | 2 | the client does not fall back on `embedding-change`; separately, it falls back only where the message is U7.R22's; separately, it prints another text than the server's | W2 |

## 9. The two parts, and what is not settled

**Part 1** is U7b.R1 to R4, R6 to R12 with the code `embedding-held`, N1 to N8, F1 to F10. It is built on the line
as it is and leaves the tree consistent: the server sends, the client knows and `CONTRACT.md`, the README, the
operations text and the skill name `embedding-held` only. **Part 2** is U7b.R5, the second code in R7, R8, R10 to
R12, W1 to W3, G1 and G2. It is built when the coordinator says that U7's search is on the line; until then its
cases are written against U7's text and wait. Part 1 touches Chronicle and one line of the skill file
(`nix/hm/chronicle/skills/recall-sessions.md:46`: "`unavailable` on semantic or hybrid: use lexical"), which
`chronicle-modules` reads under `verify-chronicle` (`nix/tests/chronicle-modules.nix:177`; `flake.nix:938`) and
`agent-memory-hm-eval` compares under `verify-all` (`nix/tests/agent-memory-hm-eval.nix:93`, `:131`; `flake.nix:977`).

**Covered by no case:** U7b.R7's clause on the lexical run's own `--timeout-ms` budget. The mechanism is the earlier
fallback's (`cli/src/main.ts:98`: each run makes its deadline) and this unit does not change it. A case with a
shortened budget needs, by the repository's timing rule, a case that asserts the production default beside it, and
no case of `cli/test` asserts the default of `--timeout-ms` (30,000 ms; `cli/src/main.ts:98`, `cli/src/help.ts:147`).

Not settled, and not read:

1. **A refused stamp and the fallback.** U7b.R3 gives it none, because Q444 names a hold and a change. It is a failed
   query embedding, as the three codes are on which the client falls back today: a third code would be the owner's.
   The coordinator has let this stand and tells the owner of the third case.
2. **Where U7 raises its refusal** is not known here: U7b.R5 changes the code at that place, whichever it is.
3. **Not read:** the other services' suites beyond the lines cited (the rest by grep); clients outside this tree.
