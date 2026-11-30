# Bounded model HTTP

`ponygirls.retrieval.EmbeddingEndpoint(operationUrl,model,revision,dimensions,sendDimensions,documentPrefix,queryPrefix,normalization,credentialFile,deadline,maxResponseBytes,maxBatch,maxInputBytes,maxRequestBytes)`.

`EmbeddingClient.resource(config,maxConcurrent,maxQueued,telemetry)` or
`EmbeddingClient.make(http4sClient,config,maxConcurrent,maxQueued,telemetry)`.
`documents(List[String]): IO[List[List[Double]]]`, `query(String): IO[List[Double]]`. Controlled document work can use `documents(text, admit: IO[Unit])`. The shared client runs `admit` after its running slot and credential read, before transport; an error aborts without sending. A successful grant admits the request and cannot be recalled. Query embeddings do not use this gate.

No endpoint means construct no client and declare lexical-only; no automatic model fallback. Credentials come only from the explicit absolute file, read at call time; no environment lookup. Trusted operator references may be managed symlinks (e.g. agenix): resolve each time, require a regular resolved leaf and open NOFOLLOW. Actual bytes are bounded to 16385 with strict UTF8 decoding, not a metadata-size precheck. Empty regular files deliberately mean no Authorization. Containing/resolved directories and operators must not race replacement with special files; this is not the untrusted payload-path confinement boundary. Queue+running admission, cancellation and whole-call deadlines are bounded. `EmbeddingTelemetry` receives only purpose/outcome, never text/URLs/credentials. Response indexes/cardinality/order/dimensions/finite nonzero float-representability are validated. No model calls in ordinary source writes.

`JsonHttp` is the reusable bounded transport, also composed with Chronicle's existing request admission and accounting. `EmbeddingCodec` is the common request/response implementation. Neither owns Chronicle annotation prompts.

## Index store, worker and query vector

Backend-neutral code over the index port of `shared/retrieval-core`; nothing here names a database.

`RetrievalStore` is an index for code that runs units of work of its own: `namespace`, `controlsIndexing`, `unit[A](work: RetrievalUnit => A): IO[A]` (one atomic, isolated unit of work; `work` is synchronous, runs once and is not interrupted by cancellation once begun) and `failureCode(error): Option[String]` (the fixed code of a failure of the store itself, for logs). `PostgresRetrieval.units(transactions)` (`shared/retrieval-postgres`) and `RetrievalStore.memory(index: MemoryRetrieval)` implement it. A service that writes the index beside its own data puts the index's `RetrievalUnit` into its own units of work instead.

`IndexingWorker(store: RetrievalStore,embedder,batchSize,leaseSeconds,pollInterval,clock: IO[Instant],events: IndexingEvent => IO[Unit])` exposes `once` and `run`. Each step is a unit of work of its own: `claim`, per batch `accepted` (a batch accepted under an earlier claim is not sent again), outside any unit `EmbeddingClient.documents(...)`, then `accept`, and at the end `publish`. In an account-controlled index the batch is sent only after `requireCurrent` passed inside the client's admission. Heartbeats renew fenced claims every third of the lease; an error or cancellation returns the job with `fail` and the store's back-off (`clock` is the retry clock). `run` claims the next job right after a success and sleeps `pollInterval` only when idle or after a failure. Every failed attempt (error, cancellation, lost lease) reaches `events` as `IndexingEvent.AttemptFailed(namespace,sourceId,attempt,retryAt,code)`, a failed claim as `ClaimFailed(namespace,code)`; `code` is a `RetrievalError`'s own, the store's `failureCode`, or `internal`; `line` renders identifiers and fixed codes only, never chunk text.

`QueryVector(embedding,mode,text): IO[Option[List[Double]]]` is None for lexical queries, the query's embedding otherwise; no client is `unavailable` with `NotConfigured`, any provider failure `unavailable` with `EmbeddingFailed`, never provider text.
