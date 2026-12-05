# Chronicle: one stored vector and one index entry for each distinct text of an embedding space. Specification of unit SV (2026-12-05)

Status: specification of one unit of the campaign "embedding models", written as unit SV0. No production code and
no test code was written for it. One measurement was made, on synthetic vectors on a PostgreSQL cluster of the
unit's own (M1, section 9); the others are listed there as **not yet measured**. The unit builds the owner's
answers Q439 and Q469 together, after the model-change unit U7, and **replaces U7.R29's outline of "the unit that
stores a new space's vectors as 2-byte floats"**. The design, its options and what was rejected are in the outline
`docs/drafts/20261205-0030-embedding-models/sv0-outline.md` (`95995a23b`), which the coordinator's rulings of
2026-12-05 accepted; this document states requirements and does not repeat it.

Base: `195b65c44` (local `main` with the campaign's line). Unit U7 is cited as specified
(`docs/drafts/20261205-0900-chronicle-embedding-space-change-spec.md`) and as built so far on `agent/em-u7` at
`5ed4f60bb` (its slice S5; read with `git show` at 22:40 UTC). Its requirements are SV.R1 to SV.R27; each names the
case that fails without it (section 10). Names of new things are proposals.

Labels:
- **[C]** read in the code at the base; `X.scala:n` is `chronicle/server/src/main/scala/chronicle/X.scala`, a test
  file is under `chronicle/server/src/test/scala/chronicle/`, `migrations/` and `CONTRACT.md` are under `chronicle/`;
  `U7:X.scala:n` is the same path at `5ed4f60bb`.
- **[P]** read in the source of pgvector 0.8.7, the `src` of the flake's `postgresql_18.pkgs.pgvector` (found with
  `nix eval`); `file:n` is under its `src/`, `sql/vector.sql` beside it.
- **[A]** a count of the campaign's `evidence/AO8/README.md` and the JSON files beside it: the benchmark's sample
  of the team's archive, 1,858,117 pieces of 3,953 sessions. **[M n]** a reading of the team's database,
  `docs/drafts/20261205-0030-embedding-models/production-readings/out/n-*`.
- **[U7]**, **[V]** the model-change specification and the retention specification
  (`docs/drafts/20261205-0100-chronicle-vector-retention-spec.md`: units E1 and E2).
- **[X]** shown by an experiment of this document, under
  `docs/drafts/20261205-2200-chronicle-distinct-vectors-spec/experiments/`.
- **[I]** inferred; what it rests on is named. Every size is computed, not measured. A sentence about what
  PostgreSQL does under concurrency that is marked [I] rests on its documentation and is to be shown by M5.

## 0. Summary

- Today a piece's vector is stored twice, as 4-byte floats, in its rows of `ch_chunks` and `ch_search_chunks`, and
  every search row is an entry of the vector index. Pieces of equal text are entries of one value; from 321 of
  them on a scan of the index can return that group's rows and no other [A; the finding's records].
- After this unit an embedding space has one of two **forms**, recorded with its row and never changed. Every
  space registered before the unit is `piece`: its rows, its index and its statements stay as they are. Every
  space that a release with the unit registers for the first time is `text` (SV.R1).
- A `text` space has two tables of its own: one row for each distinct text, with its vector as 2-byte floats and
  the space's one vector index over them; and one *reference* for each piece that has a vector. The rows of
  `ch_chunks` and `ch_search_chunks` hold no vector (SV.R2 to SV.R5). Nothing of the existing archive is converted.
- A job embeds as today. Its publication stores a text's vector only where the space has none: the first vector
  committed for a text is the text's (SV.R6 to SV.R9). **No embedding call is saved** (section 11, section 15).
- A semantic leg scans the index of texts nearest first and takes, for each text it reaches, the pieces of that
  text that pass today's predicate, in the contract's order of exact ties, under the one limit of 1,000 pieces
  (SV.R10 to SV.R15). The smallest reproduction of the short scan returns its whole window in this form, in 40 of
  40 builds [X M1].
- A piece loses its reference with its search row, by E2's units and under E2's rule; a vector whose last
  reference a commit removed is erased by the next maintenance pass, within one pass (60 s) on a running server
  (SV.R16 to SV.R20).
- A return to a `piece` space writes as that space does. Once a `text` space is registered, no release before this
  unit may be started on the database: such a release answers semantic searches from the rows it wrote itself,
  without a refusal (SV.R21 to SV.R23; section 15 puts two guards).
- Not solved: groups of nearly equal vectors of different texts; a text that many visible pieces have fills a
  window with them; the refusal of a leg that stays short still says "retry later" (section 11).

## 1. Decisions

**By the owner** (inbox, 2026-12-05). Q439: "Yes, introduced with the first model change: vectors written from
then on are 2-byte; no separate conversion of the existing archive". Q469: "Design it into the new space: a
specification of "one stored vector and one index entry for each distinct text of an embedding space" for
Chronicle, built with the 2-byte vectors unit, so that nothing is converted. The present space keeps the defect
until the first model change. The shared index of Haystack and Manure gets the same design as a later unit, before
a Haystack scope reaches 20,000 chunks (4,300 today)." Q427, carried over: "Keep the text, drop the vectors of
pieces that search no longer serves".

**By the coordinator** (the rulings on the outline, 2026-12-05; its numbering):

| | Ruling | Where |
|---|---|---|
| 1, 2 | A pair of tables for each space, created by the start that registers it; a reference row; the two existing tables gain no column and no index | SV.R2, SV.R5 |
| 3 | The key is 32 bytes: SHA-256 of the text's bytes as UTF-8, without the prefix | SV.R3 |
| 4 | One vector index for each `text` space; the ruling on [U7] O7 stands for `piece` spaces only | SV.R2, SV.R14 |
| 5 | Statement 4a, to be confirmed by plans (M2); among a text's pieces the contract's order of exact ties | SV.R10 |
| 6 | Embed as today, store once; phase W, E1's parts and the models' measurements do not change | SV.R7 |
| 7 | Erasure by the queue and the next pass, with a stated bound, cases and mutations | SV.R17 to SV.R20 |
| 8 | Every space registered from this unit on is `text`; one form for good; a return writes as its space does; both forms tested; the one-way step established, two guards put to the owner | SV.R1, SV.R21 to SV.R23, SV.R26 |
| 9 | The budgets' values, the refusal's text and one text's share of a window stay | SV.R13, section 11 |

**Chosen in this specification**, each changeable without the others:

| | Choice | Rejected | Why |
|---|---|---|---|
| C1 | The form is a column of the space's row with the default `piece` (SV.R1). | A list in the code; a table of forms. | A release before the unit names no form when it registers a space (`IndexProfiles.scala:66`), and the default gives that row the form that release writes. |
| C2 | A writer locks the vector rows it refers to before it writes its references, and stores again what an erasure took meanwhile, inside its unit (SV.R6). | Let the foreign key refuse the writer and make its unit again. | PostgreSQL raises no failure of the class "refused for another writer" (`StorageFailure.scala:105`), so a refusal by the key would be a failed attempt of the job. The key stays as the last guard. |
| C3 | The erasure is the maintenance pass's alone, at two of its existing steps, to the end of the queue (SV.R19). | (a) Also the worker's retirement. (b) A bounded number of units a pass, as E1's removal has. | (a) gives no earlier bound than the pass and is a second place to hold. (b) would make the bound depend on the queue's length; a unit deletes rows of at most 1.6 kB and no index entry. |
| C4 | The trigger that queues is a row trigger (SV.R18). | A statement trigger with a transition table, as migration 036's. | A row trigger fires for a row that a foreign key's cascade deletes; whether a statement trigger sees those rows is not established (M5), and a purge deletes by cascade. |
| C5 | One queue for all spaces, made by the migration; it takes a key twice (SV.R18). | A queue for each space; a unique key. | Its DDL is static; a unique key would make two transactions that remove references of one text wait for each other. |
| C6 | A vector table refuses a row of norm zero by a declared check, and has the autovacuum options of `ch_search_chunks` (SV.R2). | The code's check alone; PostgreSQL's defaults. | pgvector leaves such a row out of the index silently [P]; dead entries cost a scan its budget, which is why migration 026 set those options (`migrations/026_staged_generations.sql:21-28`). |

## 2. What it rests on

### 2.1 Measured

- The sample [A]: 1,598,610 distinct texts in 1,858,117 pieces; 259,507 pieces (14.0 %, 14.9 % of the
  characters) repeat an earlier text; 20 texts occur at least 321 times, the largest 3,137 times in 987 sessions;
  3,968 texts have two or three vectors, by the batch they were embedded in; no vector belongs to two texts. One
  of 1,435 real queries got 414 rows of one vector where 1,000 qualify, at `hnsw.ef_search` 200, 400 and 1,000.
- The team's database: `ch_search_chunks` 5,937,951 rows (estimate), heap 3.9 GiB, out of line 30.8 GiB; its
  vector index 9.8 GiB; `ch_chunks` heap 19.2 GiB [M 02, M 03]. One embedding space is registered [M 32].
- [X M1] The smallest reproduction (430 pieces, 330 of one vector): today's form returned fewer than the 430 in
  37 of 40 builds (330 in 36 of them); the form `text` returned 430 in 40 of 40 (section 9).

### 2.2 Terms

- A *piece* is a row of `ch_chunks`; it is *served* while it has a row of `ch_search_chunks`, *staged* while its
  generation has a row of `ch_staged_generations`, and *held* by a published generation as [V E2.R18] defines.
  The brief and the sample's counts call a piece a passage.
- A piece's *text* is `Chunk.text`: the slice of one source fragment that the worker sends to the embedding
  service after the space's document prefix, and nothing else of the piece (`ProblemPassages.scala:223`;
  `Models.scala:174`, `:431`); at most 2,048 bytes as UTF-8 (`ProblemPassages.scala:19`).
- A piece's *space* is the embedding space of its generation's profile (`ch_generations.profile`,
  `ch_index_profiles.embedding_space`). The *configured space* is the deployment's (`IndexProfiles.scala:8-12`).
- A space's *form* is `ch_embedding_spaces.vector_form` (SV.R1). For a `text` space, `<s>` is the first 32
  hexadecimal digits of its id (a SHA-256 in hexadecimal, `shared/retrieval-core/…/Retrieval.scala:20`, `:40`) and
  `<d>` its dimensions; its *vector table* is `ch_text_vectors_<s>`, its *reference table* `ch_text_pieces_<s>`.
- A text's *key* in a space is SV.R3's. A piece's *reference* is its row of the reference table.

### 2.3 What the code does today [C]

| What | Where |
|---|---|
| A window's pieces are embedded in batches of at most 16; each batch's vectors are an embedding part of the run | `Models.scala:419-441`; [V E1.R1] |
| What stands between the service's answer and a stored vector: the guard of the bound manifest before the call and on the answer's headers, before its body is decoded (exactly one `X-Embedding-Space` equal to the manifest's id; nothing is checked for a declared identity); the answer's decoding (as many vectors as inputs, each of the configured dimensions, finite as 4-byte floats, not all zero); the same checks of a part when it is accepted and when the publication reads it; the batch's dimensions at P2 | `shared/model-http/…/EmbeddingService.scala:74-89`, `Models.scala:183`; `shared/model-http/…/ModelHttp.scala:109-120`, `shared/retrieval-core/…/Retrieval.scala:67-70`; `IndexCheckpoints.scala:269-270`, `Models.scala:429-430`, `:554`; `Database.scala:828` |
| P2 writes each piece with its vector, a batch a transaction; P3 copies chunk rows into search rows; an incremental publication reads a parent's pieces with their vectors to write them again | `Database.scala:826-832`, `PassageStorage.scala:343-349`; `:433-435`; `:373-381`, `:413` |
| The vector index: one for each number of dimensions, over the search rows, created by the start | `PostgresLifecycle.scala:218`; `U7:PostgresLifecycle.scala:176-181`, `:278-279` (U7.R7's gate) |
| A leg through the index: one ordered scan of `ch_search_chunks` with the dimension's and the profile's tests, the authorization with the filters, and the scope, under `LIMIT 1000`; its exact pass and its count from the sessions' side | `Search.scala:396`, `:423-427`, `:467-473`; `ArchiveIndex.scala:343-364`, `:404-408` |
| A short leg is counted, run again, and refused if still short | `SemanticLeg.scala:50-62` |
| A retirement deletes search rows and, in the same statement, sets their chunks' vectors to NULL, under E2.R18's rule | `PassageStorage.scala:79-89`, `:482-530` |
| A purge deletes a source's chunks, generations, jobs and revisions in one transaction; the search rows go by the cascade | `Auth.scala:526`; `migrations/002.sql:4` |
| The maintenance pass: six steps one after another, the next pass 60 s after the last ended; a pass ends at its first step that fails | `EpochMaintenance.scala:9-15`, `:23`, `:28` |

### 2.4 pgvector 0.8.7 [P]

- A graph element holds the heap rows of one value, at most ten (`hnsw.h:69`): a row whose value an element near
  it has is added to that element, and when that element is full a new element of the same value is made
  (`hnswinsert.c:608-623`, `:641-663`, `:674-678`). An update of a row that is not HOT is such an insertion.
- A scan's budget `hnsw.max_scan_tuples` counts elements (`hnswutils.c:874-876`, `:907-909`; `hnswscan.c:264`).
- For `halfvec_cosine_ops` the index holds the value's unit vector as 2-byte floats and leaves a value of norm
  zero out without an error (`sql/vector.sql:855-860`; `hnswutils.c:421-428`, `:1419-1428`; `hnswinsert.c:762-763`).
- A `halfvec` of `d` components takes 8 + 2·`d` bytes (`halfvec.h:62-73`): 520 at 256 and 1,544 at 768, in the row.

### 2.5 A known property, stated once

A vector under a key serves every piece of that text in its space, of every owner, until it is erased. So a wrong
vector accepted once for a text is wrong for all its pieces, where today it is wrong for one piece. What stands
between the service's answer and the stored row is the second row of 2.3 and SV.R4; none of it tells a wrong
vector of the right shape from a right one. A comparison of a later call's vector with the stored one is not part
of the unit (section 11).

## 3. The form of a space, and the tables of a `text` space

**SV.R1. A space has one form, recorded with its row, for good.** `ch_embedding_spaces` gains
`vector_form text NOT NULL DEFAULT 'piece'`, checked to be `piece` or `text`. The one statement that registers a
space (`IndexProfiles.register`, `IndexProfiles.scala:65-66`) names the column with `'text'` and keeps
`ON CONFLICT DO NOTHING`: a space without a row becomes `text`, a space with a row keeps its form. No statement
updates the column. Every decision that depends on the form reads it from the row: for the configured space once,
in the start's transaction (SV.R21), and for a generation's space in the unit that retires it (SV.R16).
*Why:* Q439's "no separate conversion" and Q469's "the present space keeps the defect": a space's rows are of one
form, so the form is a property of the space ([U7] O5, column (b)); the default is choice C1. A new database's
first space is `text` (ruling 8). *Rests on:* `migrations/007_owner_profiles.sql:1-4`; `IndexProfiles.scala:65-68`.
*Fails without it:* `TextFormStartTest`, "a start on a database whose configured space a release before the unit
registered leaves that space `piece`, creates no table for it and builds its index as before"; "a start under a
space without a row registers it `text`"; "no start changes a form" (the three starts of [U7] 7.2 in sequence).

**SV.R2. The tables of a `text` space.** In reference form, with `<id>` the space's id:

```sql
CREATE TABLE IF NOT EXISTS ch_text_vectors_<s>(
  text_key bytea PRIMARY KEY CHECK(octet_length(text_key)=32),
  embedding halfvec(<d>) NOT NULL CHECK(l2_norm(embedding)>0))
  WITH (autovacuum_vacuum_scale_factor=0, autovacuum_vacuum_threshold=100000);
CREATE INDEX IF NOT EXISTS ch_text_vectors_<s>_hnsw ON ch_text_vectors_<s> USING hnsw (embedding halfvec_cosine_ops);
CREATE TABLE IF NOT EXISTS ch_text_pieces_<s>(
  chunk uuid PRIMARY KEY REFERENCES ch_chunks(id) ON DELETE CASCADE,
  text_key bytea NOT NULL REFERENCES ch_text_vectors_<s>(text_key));
CREATE INDEX IF NOT EXISTS ch_text_pieces_<s>_text ON ch_text_pieces_<s>(text_key);
CREATE TRIGGER ch_text_pieces_<s>_removed AFTER DELETE ON ch_text_pieces_<s>
  FOR EACH ROW EXECUTE FUNCTION ch_queue_text_erasure('<id>');   -- created once, as migration 036 guards its trigger
```

They are created by the start that registers the space, in its first transaction, and found by every later start
(SV.R21); no migration file names them. The index has pgvector's default parameters, as today's has
(`PostgresLifecycle.scala:218` names none). It is the space's only vector index: **one for each `text` space**
(ruling 4), over a table that is empty when it is created, so that no start reads a stored vector or a large heap
to create it, and U7.R7's gate asks for nothing (SV.R21). Two `text` spaces whose ids begin with the same 32
digits are refused at the registration of the second (`internal`). The foreign keys take no action on a deleted
vector: a statement that would remove a vector to which a reference exists fails as a whole.
*Why:* rulings 1, 2 and 4; choice C6. A table of its own gives the column the space's width, lets a leg scan one
space's entries and compare no vector of another space ([U7] 6.4 says today's layout cannot guarantee that), and
ends a space in `DROP TABLE` (SV.R23). *Rests on:* 2.4; `migrations/036_search_words.sql:66-69` (the guard of a
trigger); `migrations/026_staged_generations.sql:21-28`. *Fails without it:* `TextVectorTablesTest`, "the start
that registers a `text` space creates its two tables, its index and its trigger, and a second start changes
nothing"; "a vector of other dimensions, a key of another length and a vector of norm zero are refused by the
table"; "a vector with a reference cannot be deleted"; N1 (section 10.1).

**SV.R3. The key.** A text's key is the SHA-256 of the text's bytes as UTF-8, 32 bytes, computed by one function
of the server (`StoredVector.key`) from `Chunk.text`, without the space's prefix: the prefix is of the space's
identity, and a key is a key only inside its space's tables. Two texts have one key only by a collision of the
hash: a text has one encoding, because no store holds an unpaired surrogate or U+0000
(`ProblemPassages.scala:104`, `:499-501`; `TextFold.scala:50-51`). One text has two keys in no space. Texts that
differ in a byte are two texts. For every stored piece the key equals
`sha256(convert_to(ch_chunks.value->>'text','UTF8'))`. *Why:* ruling 3; Q469's "each distinct text". The summary
and the tags of a piece are not embedded (2.2), so they are no part of the key: an incremental publication that
changes them keeps the piece's vector (SV.R8). *Fails without it:* `TextVectorTablesTest`, "the key of every
reference equals the SQL hash of its chunk's text" (asserted after every publication of the suite); "two pieces
of one text, with other summaries and tags, in two sessions of two owners, have one key and one vector row".

**SV.R4. The stored value.** A vector is stored as the service returned it and as phase W accepted it (2.3),
cast to `halfvec(<d>)`: the form the benchmark measured (`benchmark-index-prefix.md`, section 7: against 4-byte
storage the ten nearest pieces differ for 5 of 1,435 queries, by one piece each). Before a publication's batch is
written the store refuses, with the code and detail of the existing check of the batch's dimensions (`invalid`,
"publication embedding", `Database.scala:828`), a vector whose 2-byte form has no component other than zero or a
component that is not finite. The table's check is the declared guard of the same. *Why:* Q439. pgvector leaves a
value of norm zero out of the index without an error (2.4): the piece would be served by no leg, silently.
*Fails without it:* `TextVectorPublicationTest`, "a batch with a vector whose components are all below the
smallest 2-byte float fails the job at its publication stage as a vector of other dimensions does, and stores
nothing of the batch"; "a stored vector read back equals the accepted one rounded to 2-byte floats".

**SV.R5. A piece of a `text` space, and the invariant I1T.** Such a piece's `ch_chunks.embedding` and
`ch_search_chunks.embedding` are NULL from its first write; neither table gains a column or an index (ruling 2).
Migration `<n>_text_vectors.sql` drops `NOT NULL` from `ch_search_chunks.embedding`, guarded by the catalogue as
039's statement is (`migrations/039_chunk_vector_nullable.sql:16-18`), so that one start changes the catalogue
and no later start asks for the table's lock. In every state the server produces:

1. a chunk of a `text` space has a reference exactly when it has a search row, or its generation is staged, or a
   source's published generation holds it ([V E2.R18]'s "holds");
2. a reference's vector exists (the foreign key), and a reference's key is SV.R3's of its chunk's text;
3. no chunk and no search row of a `text` space has a vector in its row, and no chunk of a `piece` space has a
   reference;
4. a vector row is inserted once and deleted, **never updated**.

*Why:* 1 is [V E2.R3]'s I1 with "has a reference" for "has a vector", in both directions: without the one a served
piece is in no semantic answer and nothing says so, without the other a vector outlives its use (Q427). 4: an
update that is not HOT makes a second heap row of the element and, after ten, a second element of the same value
(2.4), which is how equal values make the groups this unit removes. A row lock (the foreign key's, SV.R6's)
writes no row version [I; M5]. *Fails without it:* the helper
`TextVectorInvariant.broken`, which counts the rows that break 1 to 3, computed from the `published` pointers as
[V E2.R3]'s helper is: asserted 0 at the end of every case of the PostgreSQL suites of section 10 that run on a
`text` space; and `TextVectorTablesTest`, "after publications, retirements and erasures of the suite the vector
table has no updated row" (`pg_stat_user_tables.n_tup_upd` 0) and "a vector row locked for a reference keeps one
index entry" [as M5 shows].

## 4. The write path

**SV.R6. A publication stores a text's vector where the space has none, and locks what it refers to.** For a job
of a `text` space, in the transaction of each batch of P2 (`Database.scala:826-832`), in this order:

1. the batch's chunks, with `embedding` NULL;
2. for the batch's distinct keys **in the order of the keys**, one statement
   `INSERT INTO ch_text_vectors_<s> … ON CONFLICT (text_key) DO NOTHING`, each with the vector of the batch's
   first piece of that text;
3. `SELECT text_key FROM ch_text_vectors_<s> WHERE text_key = ANY(?) ORDER BY text_key FOR KEY SHARE`; a key of
   the batch that it does not return was erased between 2 and 3 (SV.R19), and 2 and 3 are made again for the
   missing keys, at most `vectorLockRepeats` = 3 times, after which the unit fails `internal`;
4. the batch's references.

So the first vector committed for a key is the text's, and every later piece of the text refers to it, whatever
its own call returned. Two jobs that meet a new text at once both embed it; the insertion that commits first
keeps its vector, the other waits for that commit and inserts nothing [I; M5]. The order of the keys keeps two
batches out of a cycle of such waits [I; M5]. From statement 3 to the transaction's end no erasure removes a row
the batch refers to: the erasure passes over a locked row (SV.R19). The step is idempotent, as P2's rows are
(`ON CONFLICT DO NOTHING`, `PassageStorage.scala:346-349`): a resumed batch writes nothing twice.
*Why:* Q469; choice C2. A vector that a job embedded for a text the space has is discarded here: this unit saves
no call (SV.R7). *Rests on:* `PassageStorage.scala:343-349`; `Database.scala:826-832`.
*Fails without it:* `TextVectorPublicationTest`, "two pieces of one text in one batch, in two batches of one job
and in two jobs store one vector row and two references"; "an embedder that answers the same text with another
vector at its second call: both pieces have the first vector" (also N16); "two publications that write the same
new texts in opposite orders of their pieces both commit" (two connections, each held after statement 2);
"an erasure between statements 2 and 3 of a writer of the same text:
the writer stores the vector again and its publication commits, without a failed attempt" (the ruling's case; the
erasure is run while the writer is held after statement 2); "a writer that finds its key missing four times fails
`internal`" (a fixture that deletes the row at each hold).

**SV.R7. A job embeds as today.** Phase W, the embedding parts (their key, their value, their removal: [V] E1.R1
to E1.R8) and the models' measurements are not changed: a run embeds every piece it publishes, in the batches of
today, whether or not the space has the piece's text. *Why:* ruling 6. Not asking the service for a text the
space has would let an owner read, in the figures of its own document embeddings (`ModelUsageView.scala:7-23`),
that a text it uploaded was in the space already, in somebody's session; and the owner's two answers decide the
stored form and the index, not the calls. *Fails without it:* N15; `WindowReuseContract` and the cases of [V]
E1.R1 stand with their request counts on both forms.

**SV.R8. P3, and an incremental publication.** P3's statement does not change: it copies the chunk's `embedding`,
which is NULL (`PassageStorage.scala:433-435`). An incremental publication that writes a parent's pieces again
under its run's ids (`Models.scala:527-541`) reads no vector of the parent: the new chunk's key is the key of its
text, and statement 3 of SV.R6 must find the row. Where it does not, the parent's piece has lost its reference:
the attempt fails `stale-claim` when the parent is no longer the source's published generation and `internal`
otherwise, as [V E2.R4] has it for a parent's piece without a vector (`PassageStorage.scala:377`, `:388-391`).
*Why:* the text of a rewritten piece is its parent's (only its summary and tags change), so its vector is.
*Fails without it:* `IncrementalPublicationDifferentialTest` on a `text` space (SV.R26): every publication's
search answers equal a full publication's; `VectorRetentionTest`, the two cases of [V E2.R4] with "reference".

**SV.R9. One vector for a text is a rule of the port.** `SearchIndex.search` and `ArchiveIndex` state it: in a
`text` space the pieces of one text have one vector, the first that the store kept for the text, and so one
distance to any query and one score in a semantic leg; among them the order of exact ties decides
(`SearchPolicy.tieBreak`, `Search.scala:142`). *Why:* the contract suites run on the memory model and on
PostgreSQL (SV.R24) and compare their answers with one oracle. *Fails without it:* `SearchIndexContract`, N16.

## 5. Search

**SV.R10. A leg through the index scans texts and takes pieces under one limit.** For a configured space of the
form `text`, the first pass of a semantic leg of Search and of each semantic operand of the Archive, and the
second pass under the larger budget, is this statement (reference form; `<profile>` is
`IndexProfiles.compatibleSql("ch.profile")`, `<predicate>` today's text for the leg: Search's `authorized` with
the scope's test, `Search.scala:396`, `:424`; the Archive's `indexPassTests`, `ArchiveIndex.scala:356-357`):

```sql
SELECT <the leg's columns of ch>, v.embedding FROM ch_text_vectors_<s> v
CROSS JOIN LATERAL (SELECT ch.* FROM ch_text_pieces_<s> r JOIN ch_search_chunks ch ON ch.id = r.chunk
    WHERE r.text_key = v.text_key AND <profile> AND <predicate>
    ORDER BY ch.session_id, ch.ordinal, ch.id OFFSET 0) ch
ORDER BY v.embedding <=> ?::halfvec(<d>) LIMIT <SearchPolicy.candidatesPerLeg>
```

- The scan gives texts nearest first; each text gives the pieces that pass the predicate; the limit counts
  pieces. So every promise of `CONTRACT.md:192` holds in its words ("Live ACLs, … and all structured filters apply
  before EACH candidate LIMIT"; "no unbounded application postfilter … and no unauthorized count contribution").
- The window is at most 1,000 pieces; `total`, `countScope` and `rankingLimit` are as today (`CONTRACT.md:188`).
- Among the pieces of one text the order is session, the piece's place in it, its id (`CONTRACT.md:190`); a text
  with more passing pieces than the window has room for gives the first of that order. Today that cut is the
  index's.
- The table's name and `<d>` are literals of the statement, as the dimension is today; the vector is a parameter.

*Why:* Q469; ruling 5 (statement 4a). A text is one entry of the index (2.4), so no group of one text's rows can
close in the graph. *Rests on:* [X M1]: in 40 of 40 builds the statement returned all 430 pieces where today's
form returned the group alone in 37, with the plan Limit, Nested Loop, Index Scan of the vector index, Sort,
Nested Loop. **Its plan and time on the sample's vectors are not yet measured (M2); if M2 shows the plan leaving
the ordered scan, the leg is the outline's 4b, and this requirement is rewritten with the plans** (ruling 5).
*Fails without it:* N2, N3, N8; `TextVectorSearchTest`, "the leg's plan is an index scan of the space's vector
index under a nested loop, with no sort above the limit, also as a generic plan" (the suites' way of reading a
plan: `SearchManyMatchesTest.scala`, `RecordedStatements`); "a text with 1,200 visible pieces nearest to the
query fills the window with its first 1,000 by the tie order, and the next text's pieces are not in it".

**SV.R11. The other statements that rank by a vector reach it through the reference.** The exact pass of a small
visible set and the ranking of a scope (`Search.scala:426-427`, `:533`; `ArchiveIndex.scala:407-408`), the hybrid
leg's lexical candidates (`Search.scala:436`, `:440`) and the suites' oracle (`Search.scala:474-488`) join each
piece to its reference and to its text's vector by their keys, where today they read the row's vector, and order
as today (the distance, then the tie order). *Why:* a `text` piece's rows hold no vector (SV.R5).
*Fails without it:* `SearchIndexContract` and `ArchiveIndexContract` on a `text` space (SV.R26): the cases of a
scope, of a small visible set and of the hybrid mode; the oracle is theirs.

**SV.R12. The count, and the detection of a short leg.** `SemanticLeg.complete` (`SemanticLeg.scala:50-62`) is not
changed: a leg that returns fewer pieces than min(1,000, its visible set) is run again, exactly up to 20,000
visible pieces and else under the second pass's budget, and refused `unavailable` if it stays short. `ann_rows`
counts pieces. The visible set is counted from the sessions' side as today (`Search.scala:467-473`;
`ArchiveIndex.scala:360-364`) **without the test of the row's dimension**: every search row of a profile of the
configured space counts. *Why:* a search row without a reference (I1T broken) then makes a leg short and refused
instead of passing unseen wherever the window is not full; counting only rows with a reference would hide it.
*Fails without it:* `SemanticLegBudgetTest` on a `text` space; `TextVectorSearchTest`, "a visible search row
whose reference a fixture removed: a leg over fewer than 1,000 visible pieces is refused `unavailable`".

**SV.R13. Budgets and settings.** `CandidateSql.configureStatements`, `SemanticLegBudget.production` and
`CandidatePolicy` keep their values (`shared/retrieval-core/…/Retrieval.scala:83-101`; `SemanticLeg.scala:17`).
A unit of `hnsw.max_scan_tuples` is an element (2.4): today up to ten rows of one vector, then one text,
whatever the number of its pieces. The work for an entry is its pieces' predicates, bounded by the statement's
deadline and the second pass's 5 s, no longer by ten rows. *Why:* ruling 9; nothing measured moves a value.
What a text with thousands of pieces costs is M3's. *Fails without it:* `SemanticLegBudgetTest` asserts the
production values.

**SV.R14. Nothing of another space.** For a `text` space U7.R21 reads: no row of another embedding space is
returned, ranked or counted by a semantic leg, and **a leg through the index compares no vector of another
space**. Every leg and every count of SV.R10 to SV.R12 keeps the test of the search row's profile
(`IndexProfiles.scala:97-99`); a reference is a row of its own space's table, so an equal key in two spaces
joins nothing. *Why:* [U7] Q445: a *waiting* session, published under another space, is left out of semantic
answers; its piece of a text that a session of the configured space also has must not be reached through that
text's entry. *Fails without it:* N1.

**SV.R15. The second ranking and the query's vector.** The candidates' second ranking
(`shared/retrieval-core/…/CandidateSql.scala:28`) and every distance of SV.R10 and SV.R11 are computed from the
stored 2-byte vectors, with the query's vector cast to `halfvec(<d>)`. The cast's type is a parameter of
`CandidateSql.rerankCtes`; the shared index's callers pass `vector` and their statements keep their text. A
query's vector whose 2-byte form is all zero is refused `invalid` with the detail of `SearchPolicy.vector`
(`Search.scala:223-226`). *Why:* Q439; a candidate has no other vector. The sentences of `CONTRACT.md` that
change are in section 13. *Fails without it:* `SearchIndexContract`, the scores of a semantic and of a hybrid
page on a `text` space equal the oracle's from the stored vectors; `TextVectorSearchTest`, "a query's vector whose
2-byte form is all zero is refused `invalid`"; the shared library's own suites unchanged.

## 6. Retirement and erasure

**SV.R16. A reference goes with its piece's search row, or with its chunk.** For a generation of a `text` space
E2's two units (`PassageStorage.scala:79-89`, `:482-530`) differ from today's in two places and in nothing else:
`todo` selects the unit's chunks that have a reference or a search row (today: a vector or a search row, `:487`,
`:523`), and the statement's last clause deletes the references of the chunks it calls `free`, where today it
sets their `embedding` to NULL (`:89`). The rule of [V E2.R18] (the clause `kept`), the locks with
`SKIP LOCKED` and the deletion of the search rows in the same statement stand. The form is that of the
generation's space, read in the unit's transaction (SV.R1). A deleted chunk takes its reference with it by the
cascade: a purge (`Auth.scala:526`), a rebuild's retirement (`PassageStorage.scala:521`), an abandoned staged
generation (`:263-270`), a staged generation that is written again (`Database.scala:803-806`). None of those
statements changes. E2's script (`chronicle/scripts/clear-unserved-vectors.sql`) is of `piece` rows and selects
no chunk of a `text` space, whose `embedding` is NULL. *Why:* when a piece stops having a vector is Q427's and
E2's rule, unchanged; at no commit has a chunk a search row and no reference. *Fails without it:*
`VectorRetentionTest` on a `text` space (SV.R26): every case of [V] E2.R6, E2.R7, E2.R17 and E2.R18, with
"reference" where it says "vector"; "while the configured space is `text`, a generation of a `piece` space is
retired as a `piece` one, and the reverse" (the two orders of a change); `TextVectorInvariant.broken` after each.

**SV.R17. From the commit that removes a vector's last reference, no statement of the service returns the vector
or anything computed from it.** The statements that read a stored vector are those of SV.R10 and SV.R11, and each
reaches it from a piece's reference joined to the piece's search row; there is no other reader, and no read API
answers a vector ([V] 4.1). A vector row without a reference is one entry of its index that gives a scan no
piece. Two statements touch such a row without reading its vector: a writer of the same text (SV.R6, statements 2
and 3), which holds that text itself and whose reference makes the row a referred-to vector again; and the
erasing unit. *Why:* the ruling's second condition on 7: the bound of SV.R20 is of storage, not of what a reader
can obtain. *Fails without it:* `StorageMaintenanceContract`, "between a purge's commit and the next pass a
semantic search by the purged piece's own vector, by a reader who could read the session, has no hit of it and
is the answer it is after the pass".

**SV.R18. Every deletion of a reference queues its key.** The migration creates
`ch_text_erasures(id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY, space text NOT NULL, text_key bytea NOT NULL)`
and the function `ch_queue_text_erasure()`, which inserts `(TG_ARGV[0], OLD.text_key)`; a reference table's row
trigger calls it with its space's id (SV.R2). So a reference that goes by any statement, a cascade included,
leaves its key in the queue in the transaction that removes it. The queue has no unique key, and queueing waits
for no other transaction. *Why:* the erasure must cost what there is to erase, not what the space holds ([V]
E1.R9's rule), and the trigger is the one place that every writer of today and of later passes ([V E2.R18]'s
lesson: the schema promises nothing about who deletes); choices C4 and C5. *Fails without it:*
`TextVectorErasureTest`, "each way a reference goes queues its key under its space: E2's two units, a purge, a
rebuild's retirement, an abandoned staged generation, a staged generation written again, a row deleted by hand";
"two transactions that remove references of one text at once both commit, neither waiting (lock timeout 250 ms)".

**SV.R19. The erasing unit, and the pass that runs it.** A unit is one transaction on `Database.maintenance` for
one `text` space and a position in the queue:

1. it takes at most `vectorsPerStatement` = 1,000 queue rows of the space after the position, in the order of
   their ids, `FOR UPDATE SKIP LOCKED`;
2. it locks the vector rows of their keys `FOR UPDATE SKIP LOCKED`; a vector row that it could not lock is
   *passed over*;
3. in a second statement it deletes each vector row that it locked and to which no row of the space's reference
   table refers;
4. it deletes those of the queue rows it took whose vector row it locked (erased, or found referred to) or does
   not exist; the queue rows of a passed-over key stay;
5. it updates no row and deletes nothing else. A unit that fails has changed nothing.

`PostgresMaintenance` runs units for each `text` space from the queue's start, each from the last id the unit
before it took, until a unit takes no row: as the first work of `deletePurged`, and in `retire` after the three
retirements and before the embedding parts (`PostgresMaintenance.scala:88-92`). The number of units a pass is not
bounded (choice C3). A call that erased, kept or passed over anything logs one line, ids and counts only:
`text vectors erased space=<s> erased=<n> referred=<n> passedOver=<n>`. No port changes: what the two steps
promise covers it (`StorageMaintenance.scala:71-79`, `:100-108`), and each comment gains a sentence (SV.R27).
*Why, condition by condition.* 2: a unit waits for no row lock ([V E2.R17]); the holder of such a lock is a
writer that is adding a reference (SV.R6), or another unit. 3, in a statement after the locks: its snapshot holds
every reference committed before the lock was taken, and none is committed after it, since the insertion of a
reference needs the row's key-share lock, which the unit's lock excludes [I; M5]; the foreign key is the last
guard, as it is for an embedding part ([V] 3.2). 4: a passed-over key is looked at again by the next pass; a key
whose text has a reference again is settled, and is queued again when that reference goes. 1: two units of two
processes take different rows. `vectorsPerStatement` is a named constant: a unit deletes heap rows of at most
1,608 bytes with their primary-key entries and no entry of the vector index, which a vacuum removes [I]; M5
measures a unit, and the bound is lowered where one writes more than the 96 MB of WAL that [V E2.R8] allows.
*Fails without it:* `TextVectorErasureTest`, one case for each condition: N4, N5, N13; "a key passed over stays
queued and is erased by the next pass once the writer has failed, and settled once the writer has committed";
"a queued key whose vector is gone is settled"; "a pass of 2,500 queued keys erases them in three units of at
most `vectorsPerStatement`" (a small bound given to the constructor, and a case that asserts the production
value); "a unit made to fail at its second statement leaves the queue and the vectors as they were".

**SV.R20. The bound.** As `CONTRACT.md:66` states its own: a vector whose last reference a commit removed is
erased by the first maintenance pass that begins after that commit, **on a running server within one pass
(60 s)**, and by the first pass of a server that was down, 60 s after its start (`EpochMaintenance.scala:23`,
`:28`: a pass begins an interval after the one before it ended). It holds under these conditions, which are the
code's as it stands: the pass's first step, `pruneCandidates`, does not fail in that pass, since a pass ends at
its first step that fails (`EpochMaintenance.scala:9-15`) and the erasure is the first work of the second; no
writer of the same text holds the vector's row when the unit reaches it (the key then waits a pass, SV.R19); the
unit itself does not fail. What nobody can obtain meanwhile is SV.R17. *Why:* the ruling's first condition on 7.
Erasing in the transaction that removes the last reference was the outline's rejected option: every retirement
would wait for row locks ([V E2.R17]), and a purge beside a writer of the same text would fail on the foreign
key. *Fails without it:* `StorageMaintenanceContract`, on both stores (SV.R24): "an owner's purge leaves, after
one pass, no vector of the texts that only the purged session had, and leaves the vector of a text that another
session's piece has"; the same of a rebuild's retirement and of an abandoned staged generation;
`TextVectorErasureTest`, "a server started after the commit erases in its first pass"; "a pass whose `tune` fails
has erased what a purge left"; and a case that asserts the production value of `EpochMaintenance.interval` (the
timing rule).

## 7. The start, a return, and what is one-way

**SV.R21. The start.** The migration (the next free number after U7's 040, run by every start in its first
transaction, DDL only): the column of SV.R1; the nullable `ch_search_chunks.embedding` of SV.R5; the queue and
the function of SV.R18. Each `ALTER` is guarded by the catalogue, so that a later start asks for no lock
([V E2.R1]). It writes no row of `ch_chunks` or `ch_search_chunks`, builds no index over them, and a release
before the unit runs beside what it makes: that release names two columns when it registers a space and gets the
default, writes a vector in every search row, and neither reads nor writes the queue. Then, in the same
transaction, the start reads the configured space's row:

- no row, or a row of the form `text`: it registers the space (SV.R1) and creates what SV.R2 names and does not
  find. It does not ask for, and does not create, an index over `ch_search_chunks`: U7.R7's gate
  (`U7:PostgresLifecycle.scala:176-181`, `:278-279`) is of `piece` spaces. Nothing of this reads a stored vector
  or a table that holds rows, so no start is refused for it and no operator's build precedes a change to a new
  space ([U7] 3.5, U7.R28's precondition changes: section 13);
- a row of the form `piece`: everything as U7 has it, U7.R7 included, and no table of SV.R2.

The foreign key to `ch_chunks` asks for a lock on that table when the reference table is first created; a start
holds it from migration 001 on ([V E2.R1]). *Why:* ruling 1 ("created by the start that registers the space"); a
start creates the index of the configured dimensions today (`PostgresLifecycle.scala:218`). *Fails without it:*
`TextFormStartTest`, "the migration's text, executed alone on a migrated database beside a connection that keeps
`ch_search_chunks` in an open read, ends without a wait"; "after the migration no row of `ch_chunks` or
`ch_search_chunks` has another `xmin` and neither table has another index" (N9); "a start under a `text` space
on a search table above `Database.startupSearchIndexBytes` is not refused"; "a start under a `piece` space above
the bound without its index is refused as U7.R7 says"; N10, N11.

**SV.R22. A return, and the statements of a `piece` space.** A space adopted again ([U7] 7.2) has the form of its
row. For a `piece` space every statement that writes, copies, reads, ranks, counts or clears a vector keeps the
text it has in the release before the unit, and `StoredVector` answers for it what U7's object answers
(`U7:StoredVector.scala`). So a return to a space registered before the unit writes 4-byte vectors in rows
again, for the sessions that the change had replaced, and those rows have the defect; a return to a `text`
space finds its tables by its id, with the vectors of what the change had not yet retired. *Why:* ruling 8; a
second form inside a space is not proposed (section 15, P6). *Fails without it:* N7; `TextFormStartTest`, the
case of [U7] U7.R24's return on both orders: `piece` to `text` and back, `text` to `text` and back.

**SV.R23. What is one-way, and leaving a space.** [U7]'s step stands. This unit adds: **once a start has
registered a space as `text`, no release before this unit is started on the database.** The operations text says
so with what follows otherwise, which is read on `agent/em-u7`'s head, bound to that space [U7:C]:

| What that release does | Where |
|---|---|
| It starts. Where the index `ch_search_hnsw_d<d>` is missing and the search table is above 1 GiB it is refused `migration-required` with the command that builds that index; once an operator has built it (it is empty) the release starts. Where the index exists, or the table is small, it starts at once. | `U7:PostgresLifecycle.scala:176-181`, `:278-279` |
| A semantic search is answered from the rows that hold a vector: none at first, so `total` 0 and no hit, with no failure code; later the pieces it wrote itself. The leg, its exact pass and its count all test `vector_dims(ch.embedding)`, which is NULL for a row without a vector, so no leg is short (`needed` is min(1,000, 0)) and none is refused. The Archive's semantic operand the same. The space's refusal does not apply: every profile is of the configured space. | `U7:Search.scala:348`, `:351`, `:372-374`, `:413`, `:433`; `U7:SemanticLeg.scala:43`, `:50-55`; `U7:ArchiveIndex.scala:347`, `:390`, `:393` |
| A hybrid search drops every lexical candidate without a vector: its join asks for the dimensions. | `U7:Search.scala:360` |
| It writes each new piece's 4-byte vector into both rows and no reference. | `U7:PassageStorage.scala:346`, `:434` |
| Its retirements delete search rows and leave their references; nothing erases a vector. A purge's cascade and the trigger still queue keys, which nothing takes. | `U7:PassageStorage.scala:89`, `:487`, `:523` |
| An incremental publication that writes a parent's pieces again finds no vector in a piece that is published: `internal`, which ends the worker's run and the server ([V] C9). | `U7:PassageStorage.scala:377`, `:390`, `:413` |

Installing this unit under an unchanged identity registers no space and is rolled back like any release (SV.R21).
Which guard holds the rule is put to the owner (section 15, P5). **Leaving a space:** its vectors are erased text
by text as its sessions are replaced (SV.R16 to SV.R19); when no reference to it is left, no generation of its
profiles is published or staged and no return is intended, the operator drops its two tables and deletes its
queued keys, by a command the operations text gives, as [U7] 3.5 has the index of the earlier dimensions
dropped. A later start under that space creates them again, empty. *Why:* ruling 8's third condition; the reading
replaces the outline's inference. *Fails without it:* text, read in review; the reading's rows are the cases of
`TextFormStartTest` "what the statements of the release before the unit select on a `text` space", which
executes the six statements of the table as that head has them (their texts copied into the suite, with the
commit) on a database prepared in the form `text`, and asserts the answers above.

## 8. The stores, the one place, the two forms, the texts

**SV.R24. The memory model, and ClickHouse.** The memory model (`MemorySearch.scala`, `MemoryPublications.scala`
in the test tree) keeps the rules that a port shows: for a space of the form `text` a published piece takes the
vector that the model holds for its space and text, and the model holds a text's first; pieces of one text have
one distance; the order of exact ties decides among them; a vector goes at the model's `deletePurged` or `retire`
when no published or staged piece of its space has the text. Both test adapters answer one read for the suites,
the number of texts with a stored vector in a space. A space's form in the memory model is a value of the store,
`text` unless a case plants `piece`. Chronicle's storage on ClickHouse has no publication:
`publishProblems`, `publicationParent` and `retire` raise `NotBuilt` (`storage/clickhouse/UnbuiltPorts.scala:13-15`).
It has no piece and no vector, and this unit builds nothing there; `test.sh clickhouse` stays as it is.
*Why:* the contract suites run on the memory model and on PostgreSQL (`SearchIndexTest.scala:910-911`).
*Fails without it:* N16 and the cases of SV.R20 on the memory model.

**SV.R25. The stored form is decided in one place.** `StoredVector` (U7.R29) answers for a space, from its form:
for `piece`, U7's values; for `text`, the names and the DDL of SV.R2, the key's function (SV.R3), the type
`halfvec(<d>)` to which a parameter is cast, and that no index over the search rows belongs to the space. The
statements of SV.R6, SV.R10, SV.R11, SV.R16 and SV.R19 take the tables' names and the cast from it. No port
gains or loses a member. Like U7.R29 this is held by review; its consequences have the cases of SV.R21 and
SV.R22. *Why:* a third form, or the shared index's later unit, then changes one object and the statements that
read it.

**SV.R26. Both forms are tested for as long as a deployment can hold a `piece` space.** A test database is new,
so every suite that starts a store through `PostgresAdapter.database` (`PostgresAdapter.scala:40-55`) runs on the
form `text` once this unit is built. The fixture `PostgresAdapter.piece` gives the same store with the configured
space registered as the migration leaves an existing one: its row is inserted by the statement of the release
before the unit (`IndexProfiles.scala:66`, which names no form) before the start that would register it, and it
has no table of SV.R2. U7's reset of the registry (`U7:PostgresAdapter.scala:51-55`) also drops the tables of the
spaces it removes. The suites that run a second time on `piece`, each as a second concrete class over the same
cases: search's legs and counts (`SearchIndexPostgresTest`, `IndexedSearchTest`, `IndexedSearchSnapshotTest`,
`VersionedSearchTest`, `SemanticLegBudgetTest`, `SemanticLegCorpusTest`, `SearchManyMatchesTest`,
`ArchiveSearchTest`, `ArchiveIndexTest`, `ArchiveRelevanceTest`); the retention's units (`VectorRetentionTest`,
`GenerationLineageTest`, `IncrementalPublicationDifferentialTest`, `StreamedPublicationDifferentialTest`,
`StagedGenerationTest`, `TransientPublicationTest`, `StorageMaintenancePostgresTest`, `SearchMaintenanceTest`,
`ReindexCohortTest`, `PostgresPassageWorkerTest`); the purge (the PostgreSQL legs of `ArchiveContract` and
`PassagePostgresBoundaryTest`); the start (`EmbeddingIdentityStartTest`, and U7's `EmbeddingSpaceStartPostgresTest`,
`EmbeddingSpaceJobTest` and the PostgreSQL leg of `EmbeddingSpaceSearchContract`). `ClearUnservedVectorsTest`
runs on `piece` alone: the script is of `piece` rows. Where a case of these suites reads or plants a vector by
SQL of its own, it does so through a helper that takes the form; 57 files of the test tree name the vector
columns or the search tables today (by `grep`; not each read). *What it costs:* 26 of the 249 suites that
`test.sh backend` runs on U7's branch (2,742 cases in 634 s, U7's build log) run twice; their own times were not
measured. The second classes are deleted, with `PostgresAdapter.piece`, by the unit that removes the form
`piece`, which no deployment can do before its first model change has finished and no return is intended.
*Why:* ruling 8's first condition: production keeps a `piece` space until its first change, and the cases that
hold today's statements must not move to another form unnoticed. *Fails without it:* N7.

**SV.R27. Texts.** `CONTRACT.md`: the sentences of section 13. `chronicle/docs/operations.md`: a section "Vectors
of a `text` space" with the two forms and how to tell a space's; the tables and their sizes; the erasure, its
line and its bound with SV.R20's conditions; the one-way rule with SV.R23's table and the guard that the owner
chose; the command that drops a left space's tables and its preconditions; that a return to a `piece` space
writes 4-byte vectors again; that a change to a `text` space needs no index built before it. The port comments:
`SearchIndex.search` and `ArchiveIndex` (SV.R9, and "nearest pieces" of a `text` space being compared by their
stored 2-byte vectors); `StorageMaintenance.deletePurged` and `retire` (each: "and the vectors of a `text` space
to which no reference is left"); `PassageStorage`'s comments on `unserve`. The tools that read or write a vector
by SQL of their own say which form they are of, and are changed only where a suite runs them:
`eval/relevance/workflow_v3.py`, `eval/relevance/SearchDiagnostics.scala`, `scripts/ann-budget.py`,
`scripts/upload-bounds.py` ([V] 4.1, R3, R5, R6). *Fails without it:* text, read in review.

## 9. Measurements

**M1, made** [X]: `experiments/m1-short-scan.sql`, run by `m1-repeat.sh`; output `m1-output.txt`. The finding's
smallest reproduction (430 rows of 768 dimensions, 330 of them one vector; synthetic, the finding's seed) is
built in one session in today's form and in the form `text` (the tables of SV.R2; `m1_chunks` stands for
`ch_search_chunks`), from the same rows in the same order, and each form is asked for 4,000 rows at the shared
vector: today's by the reproduction's statement, the form `text` by SV.R10's without a predicate, under the
reproduction's four settings and its `enable_seqscan = off`. 20 sessions, each a build of its own, at
`hnsw.ef_search` 200 (the reproduction's) and at 1,000 (production's: `Retrieval.scala:99`). PostgreSQL 18.7 with
pgvector 0.8.7 from the repository's shell, a cluster of the unit's own with `initdb`'s settings; 2026-12-05
22:45:08 to 22:45:20 UTC; 1-minute load 34.4 before and 33.3 after.

| `hnsw.ef_search` | Today's form: rows returned, of 430 | The form `text`: rows returned, of 430 |
|---|---|---|
| 200 | 330 in 18 builds, 323 in one, 430 in one | 430 in 20 builds |
| 1,000 | 330 in 18 builds, 430 in two | 430 in 20 builds |

The plan of SV.R10's statement in all 40 sessions: Limit, Nested Loop, Index Scan of the vector index, Sort,
Nested Loop, a bitmap scan of the references by their key, Index Scan of the chunks' primary key. What it does
not show: the statement with an authorization predicate; vectors of a model; tables of the archive's size, where
the planner chooses for itself (asked without `enable_seqscan = off`, once and outside the kept output, it
sorted the 101 texts, which is exact); any time.

**M2 to M6, not yet measured.** They wait for the coordinator's word (a landing verification runs on the host).
What each is and how it is taken is the outline's section 12; what they settle here:

| | Settles | Where this document waits for it |
|---|---|---|
| M2 | the plan of SV.R10's statement on the sample's vectors with a predicate, at three shares of visible sessions, also as a generic plan; its time against today's statement; that the query whose window is 414 rows today returns 1,000 | SV.R10 (4a or 4b); section 15, P1 |
| M3 | what a text with thousands of pieces costs when none, one and all are visible | SV.R13 |
| M4 | texts whose unit 2-byte vectors are equal; groups of texts within 1e-4, 1e-3 and 1e-2 of one another | section 11 |
| M5 | one writer's insertions of new and of repeated texts and a batch's transaction; the waits and the order of keys of SV.R6; SV.R19's condition 3 beside a writer; that a row lock leaves one index entry (SV.R5); a unit's time and WAL; whether a statement trigger sees a cascade's rows (C4) | SV.R5, SV.R6, SV.R19, SV.R20 |
| M6 | the sizes of the four relations at 768 dimensions and at a prefix of 256 | the outline's section 10 (computed: 7.7 and 17.5 GiB for the archive) |

Rules for them (the rulings' point 3 and 4): every comparison of times in mirrored rounds, today's form then the
new one and the new one then today's, at least those two; the clock and the first three figures of
`/proc/loadavg` before and after each set; each round's figure and each round's ratio reported; a set at a load
above 70 marked and kept; none repeated for a better figure. The sample's vector files are the team's private
data: the scripts read them into the unit's own cluster and print counts, sizes, the names of a plan's nodes and
times; an `EXPLAIN` runs without `VERBOSE`, and its lines that hold a parameter's value are not kept. They hold
vectors and no text, so a "text" of M2 to M6 is a distinct vector (1,602,580, where the sample has 1,598,610
texts [A]).

## 10. Tests

No test was written or run for this document. A case that needs PostgreSQL executes there and is never skipped.
New suites: `TextVectorTablesTest`, `TextVectorPublicationTest`, `TextVectorSearchTest`, `TextVectorErasureTest`
and `TextFormStartTest` (PostgreSQL); new cases of `SearchIndexContract`, `ArchiveIndexContract` and
`StorageMaintenanceContract` on the memory model and PostgreSQL. The suites of SV.R26 run on both forms. Each
requirement names its cases; the negative ones come first in the build.

### 10.1 The negative cases, first

| | What must not happen | Suite |
|---|---|---|
| N1 | A piece of a session published under another space, of a text that a session of the configured space also has, is in a window, a ranking, a count or a `total` (both spaces `text`; and one `piece`, one `text`). | `TextVectorSearchTest`; U7's `EmbeddingSpaceSearchContract` |
| N2 | Of one text in a session the reader may see and in one it may not, the second's piece is returned or counted: one hit, `total` 1, `ann_rows` 1; the same with the reader's filter and with a scope. | `SearchIndexContract` |
| N3 | A staged piece, which has a reference and no search row, is in a window. | `TextVectorSearchTest` |
| N4 | A vector to which a reference exists is erased: a text in two sessions, one purged, then a pass. | `StorageMaintenanceContract` |
| N5 | An erasing unit waits for a row lock, or removes a row that a writer has locked: a unit beside a writer held after SV.R6's statement 3 ends within a lock timeout of 250 ms, erases nothing of the writer's keys and leaves them queued. | `TextVectorErasureTest` |
| N6 | A vector row is updated, by any statement of the suites. | `TextVectorTablesTest` |
| N7 | A `piece` space gains a table, a reference or a row without a vector; or a statement run for it differs from the one the release before the unit runs (the recorded statements of the legs, the counts, P2, P3 and E2's units, compared as texts with those of `U7:` on the same inputs). | `TextFormStartTest`; the second classes of SV.R26 |
| N8 | The window of a query at a text with 330 pieces among 100 others is short of 430 (M1 as a case, asked for the index as M1 asks). | `TextVectorSearchTest` |
| N9 | The migration writes a row of `ch_chunks` or `ch_search_chunks`, or gives either an index. | `TextFormStartTest` |
| N10 | A start under an unchanged identity on a database of the release before registers a `text` space or creates a table. | `TextFormStartTest` |
| N11 | A second start changes a catalogue row or asks for a lock on `ch_search_chunks` or `ch_embedding_spaces`. | `TextFormStartTest` |
| N12 | A vector whose 2-byte form is all zero is stored. | `TextVectorPublicationTest` |
| N13 | The erasure removes a vector of a publication stopped between P2 and P3, or between two batches of P2. | `TextVectorErasureTest` |
| N14 | A reference goes without its key being queued (each way of SV.R18). | `TextVectorErasureTest` |
| N15 | A job on a `text` space makes another number of embedding requests, or sends other inputs, than on a `piece` space: the embedder's record of both is equal, for a job whose every text the space has and for one whose texts are new. | `TextVectorPublicationTest`; `WindowReuseContract` |
| N16 | Two pieces of one text published with two vectors have two distances: both have the first's, and the same hits in the same order on the memory model and on PostgreSQL. | `SearchIndexContract` |

### 10.2 What the suites need

The helper `TextVectorInvariant.broken` (SV.R5), asserted 0 at the end of every case on a `text` space, with one
case that plants each kind of break and asserts that the helper counts it. The fixture `PostgresAdapter.piece`
(SV.R26). The adapters' read of the texts with a stored vector (SV.R24). A hold of a publication after a named
statement of SV.R6, and of a unit after its locks, for the cases beside a writer; where the suites have no such
hold for a publication, the build adds one to the test adapter and not to the production path.

## 11. Not part of the unit

- **Saving embedding calls.** Not asking the service (ii) for a text that a served piece of the job's owner has
  would need a lookup in phase W through the references to their pieces' owners, a part that holds the vectors
  it read as well as those it embedded, and measurements that count calls made. Not asking (iii) for any text the
  space has would need the lookup by key alone, and gives an owner a count: the finished calls and input tokens
  of its own document embeddings (`ModelUsageView.scala:7-23`), from which it can learn that a text it uploaded
  was in the space already. That count is why (iii) is not taken. The sample's repeats are 14.0 % of its pieces
  and 14.9 % of its characters [A]: **this unit embeds them all.**
- **Nearly equal vectors of different texts.** A group of 33 or more texts whose vectors are nearest to one
  another could close in the graph as 321 rows of one vector do today (inferred in the finding; no graph was
  read). On the sample no two texts have one vector [A]; what is near is M4's. Not solved.
- **A text that many visible pieces have fills a window with them**, as an exact ranking ranks its equal rows
  first today; no bound on one text's share of a window. **The refusal of a leg that stays short still says
  "retry later"** (`SemanticLeg.scala:27-28`), which is no remedy where a group has closed.
- A comparison of a later call's vector with the one the space keeps for the text (2.5). The conversion of a
  `piece` space, which Q439 excludes. Two forms inside one space (section 15, P6). The marker of section 15, G1,
  which is a unit of its own. Dropping a left space's tables without an operator. The shared index of Haystack
  and Manure, a later unit by Q469. Chronicle's ClickHouse storage (SV.R24). Any change of a budget, of
  `SemanticLeg`, of the refusal's text, or of what a `piece` space does.
- The two remedies the outline names for a slow lateral (the reader's corpus hashed once a statement in Search's
  leg; the tie order in the references' index): only if M3 shows the need, and then as an amendment.

## 12. Not established

- Everything section 9 lists as not yet measured: the plan of SV.R10's statement at the archive's size, with a
  predicate and as a generic plan; every time; the sizes; the near texts.
- Marked [I], to be shown by M5: that an `INSERT … ON CONFLICT DO NOTHING` waits for an uncommitted insertion of
  its key and then inserts nothing; that keys in one order keep two batches out of a cycle; that no reference is
  committed to a row that a unit has locked; that a row lock makes no second index entry; that a column added
  with a constant default writes no row.
- What the embedding service does with an input above its `maxInputTokens`: Chronicle sends at most 2,048 bytes
  and a prefix and asks for no cut. A service that cut silently would give two texts one vector under two keys.
- How many existing cases publish one text with two vectors and assert both distances (SV.R9 changes them).
- The repeats' share in the whole archive (the sample is a third of the sessions); what a vacuum of a vector
  table's graph costs while a space is left ([U7] 6.7 saw minutes for 10,000 dead entries); the length of a P2
  batch's transaction when its 500 pieces are new texts, against the deployment's statement timeout, which was
  not read; which processes of the team's deployment run the maintenance pass, and whether its passes fail.
- SV.R23's table was read, not run: no server of `agent/em-u7`'s head was started on a database of the form
  `text`.

## 13. The sentences of other documents that this specification changes

For the coordinator to amend ([U7], [V]) and for the building unit to write (`CONTRACT.md`, SV.R27). Lines are of
the base.

| Where | Today | Becomes |
|---|---|---|
| [U7] 0, `:107-110` | "Where two spaces have the same dimensions they share one vector index today … one for each dimension stays" | adds: a space of the form `text` (unit SV) has a vector index of its own, and a leg through it compares no vector of another space; one index for each dimension is of `piece` spaces |
| [U7] 3.2 | the one-way step | adds: once a `text` space is registered no release before unit SV is started (SV.R23), with the guard the owner chose |
| [U7] 3.5, U7.R7, `:689-706` | "In place of the unconditional statement the start reads the index's state …" | begins "For a configured space of the form `piece`"; adds: for one of the form `text` the start asks for no index over `ch_search_chunks` and creates the space's tables (SV.R21) |
| [U7] 3.5, `:723-725` | "… the operator builds the index while the process of the earlier identity still serves" | holds for a return to a `piece` space whose index was dropped; a change to a new space, which is `text`, needs no build |
| [U7] U7.R16, `:1387-1388` | "it writes every piece … with a vector that this run embedded, validated to the configured dimensions" | "… with a reference to the space's vector of its text: the one this run embedded and stored, or the one the space had (SV.R6); the run embeds and validates every piece's vector as today (SV.R7)" |
| [U7] U7.R17, `:1408-1413` | "the search rows are deleted and the chunks' vectors set to NULL"; "What it loses: its search rows, their word lists, its vectors" | adds: of a `text` space the references in place of the vectors (SV.R16); a text's vector goes within a pass once no piece refers to it (SV.R20) |
| [U7] U7.R21, `:1583-1586` | "the row's vector has the configured dimensions, and the row's profile is a registered profile of the configured space" | adds: for a `text` space the first restriction is the configured space's own vector table, reached through the piece's reference (SV.R14) |
| [U7] 6.4, `:1593-1603` | "*What is not guaranteed: that no vector of another space is compared.*" | is said of `piece` spaces; a leg of a `text` space scans the index of its own space's table and compares none; an entry there is a text |
| [U7] 6.7, `:1702`; O7, `:2408-2415` | "the coordinator decided that D stays"; "… two later spaces of equal dimensions, both stored so, share one again" | D stays for `piece` spaces; every space adopted from unit SV on has an index of its own and no two spaces share one (the ruling 4 on unit SV's outline) |
| [U7] 7.2, `:1761-1764` | "… publishes a new root under the earlier profile" | adds: in that space's own form; a space registered before unit SV is written with 4-byte vectors in rows again (SV.R22; section 15, P6) |
| [U7] 8.1, `:1829` | "a row of `ch_search_chunks` with an insertion into the vector index …" | adds: in a `text` space the insertion into the vector index is of a new text only, in P2's transaction, and each piece has a reference row |
| [U7] 8.4, `:1888-1891` | "their vectors" (twice), "the vector index of the new rows" | for a `text` space: the vectors once a text, their index and the references; computed in unit SV's outline, section 10 (7.7 GiB at 256 dimensions, 17.5 GiB at 768), measured by its M6 |
| [U7] 8.5, `:1934`; U7.R28, `:2008-2013` | "The vector index of the new dimensions is built concurrently (U7.R7) … A start refuses without it"; "For a change between two spaces of the same dimensions: …" | the first is of a return to a `piece` space only; the second paragraph goes, and the operations text has what SV.R27 lists |
| [U7] U7.R28, `:2002`; 8.5, `:1932`; 12, `:2603` | "the unit that stores a new space's vectors as 2-byte floats has landed" | names unit SV and its specification |
| [U7] U7.R29, `:2095-2114`; O5, column (b) | "… by column (b) of O5's table as it stands" and its four points (a second column in both tables; `StoredVector` by the space; the statements; E2's statements) | unit SV's specification replaces them: the form is of the space; a `text` space's vectors are rows of a table of its own, one a distinct text; the two tables gain no column; E2's units delete a reference (SV.R16) |
| [V] E2.R2, `:967-970` | "NULL means: this piece has no search row and no vector"; "`ch_search_chunks.embedding` stays `NOT NULL`" | is of a `piece` space; a piece of a `text` space has NULL in both rows from its first write, and the column is nullable from unit SV's migration on (SV.R5) |
| [V] E2.R3, `:972-978` | the invariant I1 | adds: in a `text` space I1 reads "has a reference" (SV.R5) |
| [V] E2.R4, `:989-995` | "when a selected piece has no vector" | "…, or in a `text` space no reference" (SV.R8) |
| [V] E2.R5, `:1012` | "Nothing in `Search.scala`, `ArchiveIndex.scala` or the shared `CandidateSql` changes." | adds: by E2; unit SV changes them for `text` spaces (SV.R10 to SV.R15) |
| [V] E2.R6, E2.R7, `:1118-1122`, `:1183` | the chunks "that still have a vector or a search row"; "sets … to NULL" | adds: in a `text` space a reference or a search row, and the reference is deleted (SV.R16) |
| `CONTRACT.md:188` | "Both modes exactly rerank retained candidates using their original full-precision PostgreSQL vector cosine distances" | "… using the cosine distances of their stored vectors: 4-byte floats in a space of the form `piece`, 2-byte floats in one of the form `text`, where the pieces of one text have one vector and one distance" |
| `CONTRACT.md:192` | "every rejected index entry spends that budget"; "Full vectors remain `vector`; HNSW uses normalized `halfvec(dimensions)` expression indexing" | adds: an entry is a search row in a `piece` space and a text in a `text` space; "In a `piece` space full vectors are `vector` and HNSW indexes their normalized `halfvec(dimensions)`; in a `text` space a text's vector is stored once, as `halfvec(dimensions)`, and HNSW indexes the texts" |
| `CONTRACT.md:342` | "their nearest original full-vector cosine distance" | "their nearest stored-vector cosine distance" |
| `CONTRACT.md:66` | "… deleted by the server's background upkeep within one pass (60 s)." | adds, if the owner decides P3 so: "The vectors of a purged source's texts that no other piece has are erased by the same upkeep within one pass (60 s); from the purge's commit no read reaches them." |

## 14. Single mutations, for an independent run after the build

Each is one change of the built code; the named case must fail, and no other change is made with it. The unit
erases production data: E1 to E12 are one for each condition of the erasing unit and of the pass that runs it,
T1 to T5 one for each of the trigger and the queue.

| | The change | The case that fails |
|---|---|---|
| E1 | the unit deletes a vector row it locked without the test for a reference (condition 3) | N4 |
| E2 | that test reads the reference table of another `text` space | N4 with two `text` spaces, the text referred to in one |
| E3 | the vector rows are locked without `SKIP LOCKED` (condition 2) | N5 |
| E4 | the unit deletes by the keys it took, not the rows it locked | N5 |
| E5 | the locks and the deletion are one statement | none: no case can stage a reference committed between a statement's snapshot and its lock. Held by review; what the change leaves is a unit that the foreign key fails in that interleaving, not a wrong erasure |
| E6 | the queue rows of a passed-over key are deleted (condition 4) | SV.R19, "a key passed over stays queued and is erased by the next pass once the writer has failed" |
| E7 | the queue rows of a key found referred to are left | SV.R19, "… and settled once the writer has committed" (the queue is empty after the pass) |
| E8 | the queue rows are taken without `FOR UPDATE SKIP LOCKED` (condition 1) | a case of SV.R19 added by the build: "two passes at once erase each key once, and neither waits" |
| E9 | the unit's two statements are two transactions (condition 5) | N5; SV.R19, "a unit made to fail at its second statement leaves the queue and the vectors as they were" |
| E10 | the pass ends after its first unit | SV.R19, "a pass of 2,500 queued keys erases them in three units" |
| E11 | the pass's next unit starts at the queue's start again | N5 (the pass beside a held writer does not end) |
| E12 | `deletePurged` does not run the erasure; `retire` alone does | SV.R20, "a pass whose `tune` fails has erased what a purge left" |
| T1 | the trigger is a statement trigger without a transition table, or is created `FOR EACH STATEMENT` | N14 (a purge's cascade) |
| T2 | the function queues under another space's id, or under none | N14, "under its space"; SV.R20's purge |
| T3 | a start creates the trigger for the first `text` space only | N14 on a second `text` space |
| T4 | the queue has a unique key and the function inserts `ON CONFLICT DO NOTHING` | SV.R18, "two transactions that remove references of one text at once both commit, neither waiting" |
| T5 | the function queues nothing while another reference to the key exists | the same case, continued: after both commits and a pass the text's vector is gone |
| R1 | E2's unit deletes the search rows of a `text` generation and leaves the references | `TextVectorInvariant.broken` in `VectorRetentionTest` |
| R2 | E2's unit deletes the reference of a chunk that E2.R18's rule keeps | the cases of [V E2.R18] on a `text` space |
| R3 | E2's unit takes the form of the configured space, not of the generation's | SV.R16, "while the configured space is `text`, a generation of a `piece` space is retired as a `piece` one, and the reverse" |
| W1 | SV.R6's statement 2 is `ON CONFLICT DO UPDATE` | N6, N16 |
| W2 | the batch's keys are inserted in the order of its pieces | SV.R6, "two publications that write the same new texts in opposite orders of their pieces both commit" |
| W3 | statement 3 is left out | SV.R6, "an erasure between statements 2 and 3 … without a failed attempt" |
| W4 | statements 2 and 3 are not made again for a missing key | the same case |
| W5 | a text's vector is that of the batch's last piece of the text | N16 |
| W6 | the key is of the prefix and the text; or of the text with its summary; or its first 16 bytes | SV.R3's two cases; `TextVectorTablesTest`, the table's check of the key's length |
| W7 | P2 also writes the vector into `ch_chunks.embedding` | `TextVectorInvariant.broken` (I1T, 3) |
| W8 | phase W asks the service for no text that the space has | N15 |
| W9 | the code's check of a zero 2-byte vector is dropped (the table's stays) | SV.R4, "fails the job at its publication stage as a vector of other dimensions does" |
| S1 | the leg has no test of the search row's profile | N1 |
| S2 | the predicate stands above the limit, outside the lateral | N2 (`ann_rows` counts a piece the reader may not see) |
| S3 | the limit counts texts, or stands inside the lateral | SV.R10, "a text with 1,200 visible pieces …" |
| S4 | the lateral has no `ORDER BY` | the same case ("its first 1,000 by the tie order") |
| S5 | the lateral reads the reference table of another `text` space | N1, both spaces `text` |
| S6 | the count keeps the test of the row's dimension, or counts only rows with a reference | SV.R12, "a visible search row whose reference a fixture removed … is refused" |
| S7 | the exact pass or the scope's ranking reads the row's vector | the scope's and the small set's cases of `SearchIndexContract` on a `text` space |
| S8 | a query's vector whose 2-byte form is all zero is passed on | SV.R15, "… is refused `invalid`" |
| L1 | the migration's default is `'text'` | N7, N10 |
| L2 | the registration updates the form of a row that exists | SV.R1, "no start changes a form" |
| L3 | U7.R7's gate is asked for a `text` space | SV.R21, "a start under a `text` space on a search table above the bound is not refused" |
| L4 | the start creates SV.R2's tables for a `piece` space | N7 |
| L5 | the form is taken from the release or the configuration, not from the space's row | SV.R22's return, both orders |
| L6 | an `ALTER` of the migration is not guarded | N11 |
| D1 | the memory model keeps each piece's own vector | N16 on the memory model |
| D2 | the memory model drops a text's vector at a purge although another piece has the text | N4 on the memory model |

## 15. Put to the owner

Each point where what a caller, an operator or an owner observes changes. P1, P2 and P4 are decided and are here
for the record; P3, P5 and P6 are open, each with its options and a recommendation; P7 is for information.

**P1. A whole window, and a fixed order among a text's pieces.** *Decided by the owner (Q469).* A semantic search
whose window is short today because many pieces share a text gets its whole window; one of the sample's 1,435
queries is such [A], and the smallest reproduction returns all its pieces in 40 of 40 builds [X M1]. That the
sample's query returns 1,000 is **not yet measured** (M2). Pieces of one text have one score, where today 3,968
of the sample's texts have two or three vectors [A]; among them the window's cut and every ranking follow the
contract's order of exact ties, where today the cut is the index's.

**P2. Rankings from 2-byte vectors.** *Decided by the owner (Q439).* In a `text` space the second ranking and
every exact ranking are from the stored 2-byte vectors. The benchmark: against 4-byte storage the ten nearest
pieces differ for 5 of 1,435 queries, by one piece each (`benchmark-index-prefix.md`, section 7). Three sentences
of `CONTRACT.md` change (`:188`, `:192`, `:342`; section 13).

**P3. A purged session's last vectors: within a pass, not at the purge's commit.** *Open.* Today a purge removes
a session's vectors at its commit, with its rows. In a `text` space a vector belongs to a text, and the vectors
of the texts that only the purged session had are erased by the next maintenance pass.

| | (a) Within one pass (60 s), unreachable from the commit on (as specified; recommended) | (b) In the purge's own transaction |
|---|---|---|
| What is left after the commit | for at most one pass: rows of a key and a vector, with no owner, no session and no count, which no statement returns (SV.R17); with SV.R20's conditions | nothing |
| What it costs | the sentence added to `CONTRACT.md:66`, whose own bound for a purged source's stored content is the precedent: "within one pass (60 s)" | the purge waits for every writer that is publishing a piece of one of its texts, and is refused by the foreign key where such a writer commits meanwhile: an owner's purge can fail and must be made again; and [V E2.R17]'s "a unit waits for no row lock" is given up for it |

**P4. No embedding call is saved.** *The coordinator's ruling 6.* A job embeds every piece it publishes, as
today, and the vector of a text that the space already has is discarded. The question that Q469 answered had
named about 15 % fewer characters embedded at a change as a benefit: **this unit does not give it** (the sample's
repeats are 14.9 % of its characters [A]). It would take the lookup of section 11, and it would give an owner a
count from which to learn that the space already holds a text of another owner's session; that is why it is not
taken.

**P5. The one-way step, and what guards it.** *Open.* Once a start has registered a `text` space, a release
before this unit that is started on the database answers semantic searches with no hit, or with the pieces it
wrote itself, and no error; writes 4-byte vectors that no reference names; retires nothing of the new form; and
can end its server on an appended session (SV.R23's table, read on U7's branch). Nothing in that release
notices.

| | (G0) The rule alone | (G1) A marker that an earlier release refuses at its start |
|---|---|---|
| What it is | No model change is performed by a release without this unit ([U7] U7.R28, precondition 5), and after the first `text` space is registered no earlier release is started; the operations text says both. The way back is the backup that U7's first retargeting start already requires. | A small unit of its own, landing with or before U7: a table of the features a release must know (for example `ch_required_features(feature)`), read by every start after its migrations; a start that finds a feature it does not have is refused `migration-required` and names it. This unit then writes its feature in the transaction that registers the first `text` space, not in its migration. |
| What it costs | nothing to build | one unit before U7's release is installed anywhere, and one more refusal for the operations text |
| What it leaves | a wrong start is silent, and its damage stays until the backup is restored | installing this unit stays reversible until the first `text` space; a wrong start of a release that has the check is refused before it serves. Releases older than that check are not covered: for them the rule stays |

Recommended: G1, if its unit can land before U7's release is installed on the team's database; otherwise G0 with
the backup. The reason is the second row of SV.R23's table: a search that answers nothing, without a failure,
is the kind of wrong that nobody reports.

**P6. A return to a space registered before this unit.** *Open.* [U7] 7.2 lets an operator return the service to
the earlier manifest; the sessions that the change had replaced are then embedded again.

| | (a) The space keeps its form (as specified; recommended) | (b) Two forms inside one space |
|---|---|---|
| What happens | those sessions are written with 4-byte vectors in rows, as that space's other rows are, and have the defect again. Against the letter of Q439's "vectors written from then on are 2-byte", for those rows | new rows of the old space would be `text` rows beside its `piece` rows |
| What it costs | nothing to build | every leg of that space ranks through two indexes and merges under one limit, every count and every retirement reads both forms, and the old rows keep the defect all the same |

**P7. Not solved** (section 11). Groups of nearly equal vectors of different texts can still close in the graph;
none is known on the sample, and M4 counts what is near. A text that many visible pieces have fills a window with
them, as an exact ranking does today. The refusal of a leg that stays short still says "retry later".
