# Unit S2a: the embedding client of `@ponygirls/pi-search`

Read first: `campaign.md` in this directory (rules with their sources; they bind this unit); section 5 of
`docs/drafts/20261205-1815-local-search-engine.md` (the proposal); the README of
`nix/pkg/pi-extensions/ponygirls-pi-search/` (the package as built so far).

**Base:** the commit your worktree starts from. Work only in that worktree; commit there (one commit per finished
part); do not push.

## Purpose

The engine's semantic search needs vectors for chunks and for queries. They come from an embedding service that
speaks the OpenAI embeddings API and says what it serves in a manifest. The owner's requirement: "It [should] be
possible to wire custom embedding model into it." In this design a custom model is a manifest: the engine reads the
width, the two prefixes and the normalisation from what the service reports or the configuration declares, and
never from its own code. This unit builds that client in TypeScript. It is a port: the four services of this
repository already have it in Scala, and the two must agree.

An error here is silent: vectors made with a wrong prefix or under another model than the index believes rank
badly and nothing fails. The other error is a credential in an error message or a log.

## The reference (read it; where this brief and the reference differ, say so and follow the reference)

- `shared/retrieval-core/src/main/scala/ponygirls/retrieval/Retrieval.scala`: `EmbeddingSpace` and its `id`.
- `shared/retrieval-core/src/main/scala/ponygirls/retrieval/EmbeddingManifest.scala`: the manifest document, its
  bounds, `parse` and `validate`.
- `shared/model-http/src/main/scala/ponygirls/retrieval/EmbeddingService.scala`, `HttpEmbeddingService.scala`,
  `ModelHttp.scala`: the service (reported or declared), the bound client, the stamp `X-Embedding-Space`, the
  request and the checks of an answer, the credential file, the bounds.
- `nix/lib/embedding-options.nix` and `nix/lib/embedding-identity.nix`: the configuration block and the rule that it
  names `manifestUrl` or declares the identity, never both.
- `shared/retrieval-core/src/test/resources/embedding-manifest-cases.json`: documents with their ids, and documents
  that must be refused. The Scala test (`EmbeddingManifestTest.scala`) and the model server's Python test
  (`nix/tests/test_embedding_manifest.py`) both run it. Yours runs it too. It holds escapes of unpaired surrogates
  on purpose.
- One more example, read from a running service on 2026-12-05: the manifest with `model`
  `google/embeddinggemma-2`, `revision` `914f7f89142e33e77833254d9c9b90c3cef7303b:vllm-0.32.0:bf16:text-only:8192:mean:768`,
  `dimensions` 768, `sendDimensions` false, `queryPrefix` `task: search result | query: `, `documentPrefix`
  `title: none | text: `, `normalization` `cosine` has the id
  `dd7f554c00b0b4e81b7bd053acd393da715d046892b5e130c4b224b9439f26be`, which that service sent as its stamp.

## The contract

In `nix/pkg/pi-extensions/ponygirls-pi-search/src/embedding/`, exported from the package (names may be improved;
meanings may not):

```ts
export interface EmbeddingService {
  /** What the service serves, asked now (reported), or what the configuration declares. */
  current(signal: AbortSignal): Promise<EmbeddingManifest>;
  /** A client bound to one manifest: it puts that manifest's prefixes before the texts, expects its dimensions,
   *  and refuses an answer that was not produced under it. */
  bound(manifest: EmbeddingManifest): BoundEmbedder;
}
export interface BoundEmbedder {
  readonly manifest: EmbeddingManifest;
  documents(texts: readonly string[], signal: AbortSignal): Promise<Float32Array[]>;
  query(text: string, signal: AbortSignal): Promise<Float32Array>;
}
export function embeddingService(configuration: EmbeddingConfiguration, dependencies: EmbeddingDependencies): EmbeddingService;
```

- **`EmbeddingSpace`, `EmbeddingManifest`, the id**: as the reference. `spaceId` gives the reference's id for every
  valid case; `parseManifest` accepts every valid case and refuses every refused one, with a refusal that holds
  none of the document's text.
- **`EmbeddingConfiguration`** has the members of the Nix block, one for one: `operationUrl`, `credentialFile`,
  either `manifestUrl` or the seven declared values, `deadlineMs`, `maxBatch`, `maxInputBytes`, `maxRequestBytes`,
  `maxResponseBytes`. It is a typed value, checked when the service is made: both ways of stating the identity, or
  neither, is an error then.
- **`EmbeddingDependencies`**: everything the client touches outside itself, passed in: the `fetch` to use, the
  reader of the credential file, and whatever timing it needs. No module-level state.
- **The credential**: read from the file as the reference reads it ("Empty regular file means no Authorization;
  absent/unreadable is an error"). It appears in no error, no log line and no thrown value.
- **A request and its answer**: as the reference: the prefix of the purpose before each text, `dimensions` sent only
  when the manifest says so, the stamp compared with the bound manifest's id, the count and the order of the
  vectors, each vector's length, finiteness and normalisation handled as the reference handles them. A vector comes
  back as a `Float32Array`.
- **The bounds** are enforced as the reference enforces them: the deadline of a call, the size of a batch, of an
  input, of a request and of an answer (an answer is not read beyond its bound). `documents` may take more texts
  than one request holds; say in the README how it splits them and what happens to a text beyond its bound.
- **Errors** are a closed set of typed values that a caller can tell apart without reading a message: the
  reference's reasons, among them the configuration error, the unreadable credential, the refused manifest, the
  failed or late request, the answer beyond its bound, the answer under another stamp, the malformed answer. A
  cancelled call (the caller's signal) is told apart from a late one.
- **No retry and no back-off here**: one call is one attempt per request. The unit that embeds in the background
  owns that policy.
- Not here: when a manifest is adopted and what happens when it changes while a session runs; any storage.

List in the README every place where your port differs from the reference, and why.

## What the tests must show

1. The shared cases: every valid document's id; every refused document refused; the example above.
2. The id of a space is the reference's for texts with characters above U+FFFF, the characters JSON escapes and
   control characters (the cases hold them; add none that the reference has not confirmed).
3. A reported service: the manifest is fetched with the credential; an answer under the bound stamp is accepted;
   an answer under another stamp, and one without a stamp, are handled as the reference handles them.
4. A declared service: no manifest request is made; what the reference does about a stamp.
5. The request: prefixes, `dimensions` present or absent, batches that respect every bound, results in the order
   of the texts across batches.
6. Each refusal of an answer: wrong count, wrong length, a number that is not finite, a zero vector, a body that is
   no JSON, a status that is not success, an answer larger than its bound (against a real local server, to show
   that reading stops).
7. The deadline, with a short deadline given in the configuration: the call ends after it and not before; and a
   cancelled call ends as cancelled.
8. The credential: an empty file sends no `Authorization`; a missing file is the credential error; no error of any
   test's failure paths holds the credential's text.

Tests need no network beyond loopback and must not skip.

## One live run, outside the tests

Add `live-check.mjs` to the package: given the operation URL, the manifest URL and the path of a credential file as
arguments, it prints the manifest's identity, whether the stamp of an answer equals the id computed from the
manifest, the vectors' length and norm, and whether a query is nearer to a sentence that answers it than to an
unrelated one. It prints no credential. Run it once against the service your task message names and put its output
into your report. It is not part of the flake check.

## Paths

- Yours: `nix/pkg/pi-extensions/ponygirls-pi-search/src/embedding/`, the tests you add under the package's `tests/`,
  `live-check.mjs`, one export line in the package's entry file, the README's section on the embedding client, and
  in `flake.nix` only what the check `ponygirls-pi-search` needs to see the shared cases file.
- Not yours: the rest of the package (the store, the word rule, their tests), every extension, the Scala and Nix
  references, the proposal.

## Acceptance (from the worktree's root; everything committed)

```bash
nix build '.#ponygirls-pi-search' --no-link
nix build '.#checks.x86_64-linux.ponygirls-pi-search' --no-link
```

Both exit 0.

## Report

At most 600 words: what was built, the commits, the count of tests run, the result of each acceptance command, the
output of the live run, every difference from the reference, every place where this brief left behaviour open (with
the options and the one you took), and what you did not verify.
