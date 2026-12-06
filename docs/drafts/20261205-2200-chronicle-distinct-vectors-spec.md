# Chronicle: one stored vector and one index entry for each distinct text of an owner in an embedding space. Specification of unit SV (2026-12-05, amended 2026-12-06)

Status: specification of one unit of the campaign "embedding models", written as unit SV0, amended after its review
and closed after the reviewer's last check (section 16). No production code and no test code was written for it; its
measurements M1 to M7 are of PostgreSQL clusters of the unit's own (section 9). The unit builds the owner's answers
Q439, Q469 and Q475 together, after the model-change unit U7, and **replaces U7.R29's outline of "the unit that stores
a new space's vectors as 2-byte floats"**. The outline `docs/drafts/20261205-0030-embedding-models/sv0-outline.md`
(`95995a23b`) has the options that were weighed; where section 16 says so this document departs from it (the key by
owner, the lock of a publication and an erasure).

Base: `195b65c44` (local `main` with the campaign's line). Unit U7 is cited as specified
(`docs/drafts/20261205-0900-chronicle-embedding-space-change-spec.md`) and as built on `agent/em-u7` at `5ed4f60bb`
(its slice S5, the last that changes its code; the branch's head on 2026-12-06, `444b7e5de`, has since merged other
sessions' work into `Search.scala` and `ArchiveIndex.scala`, which was not read again). The requirements are SV.R1 to
SV.R29 (SV.R30 was removed, section 16); each names the case that fails without it. Names of new things are proposals.

Labels: **[C]** read in the code at the base (`X.scala:n` is `chronicle/server/src/main/scala/chronicle/X.scala`, a
test file is under `chronicle/server/src/test/scala/chronicle/`, `migrations/` and `CONTRACT.md` are under
`chronicle/`; `U7:X.scala:n` is the same path at `5ed4f60bb`). **[P]** read in the source of pgvector 0.8.7, the
`src` of the flake's `postgresql_18.pkgs.pgvector` (found with `nix eval`; `sql/vector.sql` beside it). **[A]** a
count of the campaign's `evidence/AO8/README.md` and the JSON files beside it: the benchmark's sample of the
team's archive. **[M n]** a reading of the team's database,
`docs/drafts/20261205-0030-embedding-models/production-readings/out/n-*`. **[U7]**, **[V]** the model-change
specification and the retention specification (`docs/drafts/20261205-0100-chronicle-vector-retention-spec.md`:
units E1 and E2). **[X]** shown by an experiment of this document, under
`docs/drafts/20261205-2200-chronicle-distinct-vectors-spec/experiments/`; **[X M5 Cn]** is line `Cn` of its
`sample/m5-concurrency.txt` (what PostgreSQL does under concurrency). **[I]** inferred; what it rests on is named.

## 0. Summary

| Of | What holds |
|---|---|
| today | A piece's vector is stored twice, as 4-byte floats, in its rows of `ch_chunks` and `ch_search_chunks`, and every search row is an entry of the vector index. Pieces of equal text are entries of one value; from 321 of them on a scan of the index can return that group's rows and no other [A; the finding's records]. |
| the two forms | After this unit a space has one of two **forms**, recorded with its row for good: `piece` for every space registered before the unit, which stays as it is; `text` for every space registered from the unit on (SV.R1). A `text` space has two tables of its own: one row for each distinct text **of an owner**, with its vector as 2-byte floats and the space's one vector index; and one *reference* for each piece that has a vector. Nothing of the archive is converted, and nothing of one owner's vectors serves another owner's piece (SV.R2 to SV.R5, SV.R28; Q475). All owners' entries are in the space's one index; whether the owner's sentence admits that is asked (P9). |
| the write path | A job embeds as today, and **no embedding call is saved**. Its publication stores a text's vector only where its owner has none. A batch and an erasure exclude each other by one lock of the owner, so no order of them waits in a cycle (SV.R6 to SV.R9, SV.R29). |
| search | A semantic leg scans the index nearest first and takes, for each entry, the pieces of that owner's text that pass today's predicate, in the contract's order of exact ties, under the one limit of 1,000 pieces (SV.R10 to SV.R15). The smallest reproduction returns its whole window in 40 of 40 builds [X M1]. On a stand-in of the leg over the sample (section 9 says in what it differs) the one query that gets 330 rows today got its 1,000, and a round's total was 1.1 to 1.2 times today's where the reader sees all or half of the sessions, about 3 times where it sees a fiftieth [X M2]. |
| erasure | A vector that no reference names any more is erased by the next maintenance pass that reaches its owner and succeeds, if none names it then; while none does, no statement returns it (SV.R16 to SV.R20). A left space's emptied tables stay (SV.R22). |
| the one-way step | Once a `text` space is registered no release before this unit may be started on the database; what such a release does is tabled case by case, and three guards are put to the owner (SV.R21 to SV.R23). |
| not solved | Section 11: a text that many owners hold; groups of nearly equal vectors of different texts (the sample has entries with many near neighbours); a text that fills a window; the refusal's "retry later". |

## 1. Decisions

**By the owner** (inbox):

| | Answered | The answer |
|---|---|---|
| Q439 | 2026-12-05 | "Yes, introduced with the first model change: vectors written from then on are 2-byte; no separate conversion of the existing archive" |
| Q469 | 2026-12-05 21:33 UTC | "Design it into the new space: a specification of "one stored vector and one index entry for each distinct text of an embedding space" for Chronicle, built with the 2-byte vectors unit, so that nothing is converted. The present space keeps the defect until the first model change. The shared index of Haystack and Manure gets the same design as a later unit, before a Haystack scope reaches 20,000 chunks (4,300 today)." |
| **Q475** | 2026-12-06 00:04:38 UTC | "Per owner: one stored vector and one index entry for each distinct text of an owner in an embedding space. Nothing of one owner's search, purge or publication depends on another owner's content. On the team's database (one owner) this is exactly what was decided in Q469." |
| Q480 | asked 2026-12-06 02:50 UTC, **not answered** | What Q475's second sentence asks of a search, which scans one index of all owners' entries (P9). The form specified here is the working form until the answer. |
| Q427 | carried over | "Keep the text, drop the vectors of pieces that search no longer serves" |

*The form not specified* is the outline's and the first version's: one vector for each distinct text of a space,
whoever owns its pieces. The review's second finding showed what it costs, and a sentence does not remove it (P9,
option 4); its effects arise because the embedding service's vectors of one text differ between requests: 3,968 of the
sample's 1,598,610 texts have two or three [A]. It would differ from this document by one key column (SV.R2, SV.R28).

**By the coordinator** (the rulings on the outline, 2026-12-05, its numbering; and the corrections after the
review, 2026-12-06, R1 to R8, which section 16 lists):

| | Ruling | Where |
|---|---|---|
| 1, 2 | A pair of tables for each space, created by the start that registers it; a reference row; the two existing tables gain no column and no index | SV.R2, SV.R5 |
| 3 | The text's key is 32 bytes: SHA-256 of the text's bytes as UTF-8, without the prefix | SV.R3 |
| 4 | One vector index for each `text` space; the ruling on [U7] O7 stands for `piece` spaces only | SV.R2, SV.R14 |
| 5 | Statement 4a, confirmed by the plans of M2's stand-in (section 9); among a text's pieces the contract's order of exact ties | SV.R10 |
| 6 | Embed as today, store once; phase W, E1's parts and the models' measurements do not change | SV.R7 |
| 7 | Erasure by the queue and the next pass, with what the schedule gives, cases and mutations | SV.R17 to SV.R20 |
| 8 | Every space registered from this unit on is `text`; one form for good; a return writes as its space does; both forms tested; the one-way step established, the guards put to the owner | SV.R1, SV.R21 to SV.R23, SV.R26 |
| 9 | The budgets' values, the refusal's text and one text's share of a window stay | SV.R13, section 11 |

**Chosen in this specification**, each changeable without the others:

| | Choice | Rejected | Why |
|---|---|---|---|
| C1 | The form is a column of the space's row with the default `piece` (SV.R1). | A list in the code; a table of forms. | A release before the unit names no form when it registers a space (`IndexProfiles.scala:66`), and the default gives that row the form that release writes. |
| C2 | A publication's batch holds its owner's lock shared for its transaction, and an erasing unit takes it exclusively (SV.R29). | (a) The first version: the batch locks the vector rows it refers to and stores again what an erasure took. (b) Every key locked before a greater key is touched. (c) Let the foreign key refuse the writer. | (a) deadlocks: the review's sequence, reproduced [X M5 C3]. (b) is a statement or two for each key, and a key that goes missing is still inserted again, without a bound. (c) is a failed attempt of the job (`StorageFailure.scala:105`). With the lock no key goes missing behind a batch, so nothing is repeated; the lock is the kind a publication holds already (`Database.scala:713`, `:767`). |
| C3 | The erasure is the maintenance pass's alone, at two of its existing steps, until the queue is short of a unit (SV.R19). | (a) Also the worker's retirement. (b) A bounded number of units a pass, as E1's removal has. | (a) is a second place to hold and promises nothing sooner. (b) would make the promise depend on the queue's length; a unit of 1,000 queue rows took 64 and 75 ms [X M5]. |
| C4 | The trigger that queues is a row trigger (SV.R18). | A statement trigger with a transition table, as migration 036's. | Both see the rows a foreign key's cascade deletes [X M5 C8]; the row trigger is the shorter text, and a cascade of 1,435 pieces with their queue rows took 18 ms, one of 1,175 pieces spread over the table 186 ms [X M5]. |
| C5 | One queue for all spaces, made by the migration; it takes a key twice (SV.R18). | A queue for each space; a unique key. | Its DDL is static; a unique key would make two transactions that remove references of one text wait for each other. |
| C6 | A vector table refuses a row of norm zero by a declared check, and has the autovacuum options of `ch_search_chunks` (SV.R2). | The code's check alone; PostgreSQL's defaults. | pgvector leaves such a row out of the index silently [P]; dead entries cost a scan its budget, which is why migration 026 set those options (`migrations/026_staged_generations.sql:21-28`). |
| C7 | A query's vector is scaled to unit length and then converted to the stored type, in the server (SV.R15). | (a) Refuse a component beyond the type's range. (b) Let the statement's cast decide. | A cosine distance does not depend on the query's length, so scaling loses nothing and leaves no finite vector out of range; (a) would refuse what today is answered, (b) is a database error [X M5 C12]. |
| C8 | *Removed after the last check* (section 16): this unit drops no table of a left space (SV.R22). | | |

**The coordinator's rulings on these choices** (2026-12-06, at the close of the corrections): C2 is accepted as
the form of correction R2, with rows 4 to 6 of SV.R29 beside it; the trigger of SV.R28 is accepted; C7 is accepted;
C8 was accepted and went after the last check; P5's recommendation of the guard G2 stays one, and the owner chooses.

## 2. What it rests on

### 2.1 Measured

| Of | Figures |
|---|---|
| the sample [A] | 1,598,610 distinct texts in 1,858,117 pieces; 259,507 pieces (14.0 %, 14.9 % of the characters) repeat an earlier text; 20 texts occur at least 321 times, the largest 3,137 times in 987 sessions; no vector belongs to two texts. One of 1,435 real queries got 414 rows of one vector where 1,000 qualify. |
| one text embedded in two requests [A, `same-text-vectors-chronicle-sample.json`] | 3,968 texts have two or three stored vectors; the cosine between two of one text is at least 0.99989, and a score can differ between them by at most 0.0145 (median 0.0069, 99th percentile 0.0097). |
| the team's database | `ch_search_chunks` 5,937,951 rows (estimate), heap 3.9 GiB, out of line 30.8 GiB; its vector index 9.8 GiB; `ch_chunks` heap 19.2 GiB [M 02, M 03]; one embedding space [M 32]. **One owner holds all 12,935 published sessions** [M 41, on the campaign's line, 2026-12-05 23:36 UTC]: there "of an owner" and "of the space" are the same vectors, and every figure of the sample is of one owner. |
| this document's experiments [X M1 to M7] | section 9 |

### 2.2 Terms

| Term | Meaning |
|---|---|
| a *piece* | A row of `ch_chunks` (the brief's and the sample's "passage"). It is *served* while it has a row of `ch_search_chunks`, *staged* while its generation has a row of `ch_staged_generations`, and *held* by a published generation as [V E2.R18] defines. |
| its *text*, its *owner* | The text is `Chunk.text`: the slice of one source fragment that the worker sends to the embedding service after the space's document prefix, and nothing else of the piece (`ProblemPassages.scala:223`; `Models.scala:174`, `:431`); at most 2,048 bytes as UTF-8 (`ProblemPassages.scala:19`). The owner is the owner of its session, `ch_sources.owner`, which a job carries in its claim (`Database.scala:550`; SV.R28). |
| its *space*; a space's *form* | The embedding space of its generation's profile (`ch_generations.profile`, `ch_index_profiles.embedding_space`); the *configured space* is the deployment's (`IndexProfiles.scala:8-12`). The form is `ch_embedding_spaces.vector_form` (SV.R1). For a `text` space, `<s>` is the first 32 hexadecimal digits of its id (a SHA-256, `shared/retrieval-core/…/Retrieval.scala:20`, `:40`), `<d>` its dimensions, `ch_text_vectors_<s>` its *vector table* and `ch_text_pieces_<s>` its *reference table*. |
| a *key*, a *reference*, *the owner's lock* | A text's key is SV.R3's. A vector row is found by **the owner and the text's key**; "the owner's text" means that pair. A piece's reference is its row of the reference table. The owner's lock is SV.R29's. |

### 2.3 What the code does today [C]

| What | Where |
|---|---|
| A window's pieces are embedded in batches of at most 16; each batch's vectors are an embedding part of the run | `Models.scala:419-441`; [V E1.R1] |
| What stands between the service's answer and a stored vector: the guard of the bound manifest before the call and on the answer's headers, before its body is decoded (exactly one `X-Embedding-Space` equal to the manifest's id; nothing is checked for a declared identity); the answer's decoding (as many vectors as inputs, each of the configured dimensions, finite as 4-byte floats, not all zero); the same checks of a part when it is accepted and when the publication reads it; the batch's dimensions at P2 | `shared/model-http/…/EmbeddingService.scala:74-89`, `Models.scala:183`; `shared/model-http/…/ModelHttp.scala:109-120`, `shared/retrieval-core/…/Retrieval.scala:67-70`; `IndexCheckpoints.scala:269-270`, `Models.scala:429-430`, `:554`; `Database.scala:828` |
| P2 writes each piece with its vector, a batch a transaction, which first takes its job's staging lock shared and then checks its claim; P3 copies chunk rows into search rows | `Database.scala:826-832`, `:712-719`, `PassageStorage.scala:343-349`; `:433-435` |
| A batch's pieces are of two kinds: those of the windows from the cut on, each with the vector that phase W accepted for it; and, after an append across an open passage, that passage's earlier pieces whose summary or tags change, written again under the run's ids with the parent's text, spans and vector, for which phase W embeds nothing | `Models.scala:548-561`; `:527-541`, `PassageStorage.scala:373-381`, `:413` |
| A session's owner: four statements update `ch_sources`, and none sets `owner`; the schema does not forbid it | `Auth.scala:525`, `Database.scala:326`, `:902`, `PostgresUploads.scala:203`; `migrations/001.sql:8` |
| The vector index: one for each number of dimensions, over the search rows, created by the start | `PostgresLifecycle.scala:218`; `U7:PostgresLifecycle.scala:176-181`, `:278-279` (U7.R7's gate) |
| A leg through the index: one ordered scan of `ch_search_chunks` with the dimension's and the profile's tests, the authorization with the filters, and the scope, under `LIMIT 1000`; its exact pass and its count from the sessions' side | `Search.scala:396`, `:423-427`, `:467-473`; `ArchiveIndex.scala:343-364`, `:404-408` |
| A short leg is counted, run again, and refused if still short | `SemanticLeg.scala:50-62` |
| A retirement deletes search rows and, in the same statement, sets their chunks' vectors to NULL, under E2.R18's rule | `PassageStorage.scala:79-89`, `:482-530` |
| A purge deletes a source's chunks, generations, jobs and revisions in one transaction; the search rows go by the cascade | `Auth.scala:526`; `migrations/002.sql:4` |
| The maintenance pass: six steps one after another; the loop sleeps 60 s and then runs a pass, for ever, so a pass begins 60 s after the one before it ended and the first 60 s after the start; a pass ends at its first step that fails | `EpochMaintenance.scala:9-20`, `:23`, `:28` |
| A transaction's bounds: the deployment's statement timeout and lock timeout (30 s and 35 s in the service's module), a publication's statements under the publication timeout (5 minutes unless configured) | `shared/service-runtime/…/JdbcTransactionEngine.scala:240-250`, `nix/nixos/chronicle.nix:139`, `nix/lib/jdbc-limits-options.nix:1`; `Core.scala:201-202`, `:216` |

### 2.4 pgvector 0.8.7 [P]

| What | Where |
|---|---|
| A graph element holds the heap rows of one value, at most ten: a row whose value an element near it has is added to that element, and when that element is full a new element of the same value is made. An update of a row that is not HOT is such an insertion. | `hnsw.h:69`; `hnswinsert.c:608-623`, `:641-663`, `:674-678` |
| A scan's budget `hnsw.max_scan_tuples` counts elements. | `hnswutils.c:874-876`, `:907-909`; `hnswscan.c:264` |
| For `halfvec_cosine_ops` the index holds the value's unit vector as 2-byte floats and leaves a value of norm zero out without an error. | `sql/vector.sql:855-860`; `hnswutils.c:421-428`, `:1419-1428`; `hnswinsert.c:762-763` |
| A `halfvec` of `d` components takes 8 + 2·`d` bytes, in the row: 520 at 256 and 1,544 at 768. A component is converted by rounding to the nearest 2-byte float, and one that would round to infinity (65,520 and above) is refused. | `halfvec.h:62-73`; `halfutils.h:146-147`, `:244-257` |

### 2.5 What a stored vector serves, and what owners share

A vector under an owner's key serves every piece of that text of that owner in its space, until it is erased. So
a wrong vector accepted once for a text is wrong for all that owner's pieces of it, where today it is wrong for
one piece. What stands between the service's answer and the stored row is the second row of 2.3 and SV.R4; none
of it tells a wrong vector of the right shape from a right one (section 11).

**Between owners** no stored vector serves two owners: an owner's piece is ranked by a vector that a request of that
owner's own job returned, and an owner's publication, purge and erasure read, lock and wait for no vector row or
reference of another owner (SV.R28). What owners share is what they share today. The space's one index: one graph, in
which every owner's entries are and which knows no owner (it is over the vector alone, SV.R2). A search's scan
compares other owners' entries and reads their references before the predicate rejects their pieces, so which pieces
a scan reaches, its budget and its time depend on other owners' content (`CONTRACT.md:192`: "every rejected index
entry spends that budget: other owners' … rows"); a publication's new entry is linked into the same graph [I]. And the
permits of long background work, the publication gate (`Database.scala:128-142`; `:23`, `:43`, `:46`): an erasing unit
that waits for one owner's lock holds one of its process's permits meanwhile, as every transaction of the maintenance
does today. Whether the owner's sentence in Q475 admits the first is asked (P9).

## 3. The form of a space, and the tables of a `text` space

**SV.R1. A space has one form, recorded with its row, for good.** `ch_embedding_spaces` gains
`vector_form text NOT NULL DEFAULT 'piece'`, checked to be `piece` or `text`. The one statement that registers a
space (`IndexProfiles.register`, `IndexProfiles.scala:65-66`) names the column with `'text'` and keeps
`ON CONFLICT DO NOTHING`: a space without a row becomes `text`, a space with a row keeps its form. No statement
updates the column. Every decision that depends on the form reads it from the row: for the configured space once,
in the start's transaction (SV.R21), and for a generation's space in the unit that retires it (SV.R16).
**Amended (section 17, A1):** where the configured space's form is read.
*Why:* Q439's "no separate conversion" and Q469's "the present space keeps the defect": a space's rows are of one
form, so the form is a property of the space ([U7] O5, column (b)); the default is choice C1. A new database's
first space is `text` (ruling 8). *Rests on:* `migrations/007_owner_profiles.sql:1-4`; `IndexProfiles.scala:65-68`.
*Fails without it:* `TextFormStartTest`, "a start on a database whose configured space a release before the unit
registered leaves that space `piece`, creates no table for it and builds its index as before"; "a start under a
space without a row registers it `text`"; "no start changes a form" (the three starts of [U7] 7.2 in sequence).

**SV.R2. The tables of a `text` space.** In reference form, with `<id>` the space's id:

```sql
CREATE TABLE IF NOT EXISTS ch_text_vectors_<s>(owner text NOT NULL, text_key bytea NOT NULL CHECK(octet_length(text_key)=32),
  embedding halfvec(<d>) NOT NULL CHECK(l2_norm(embedding)>0), PRIMARY KEY(owner, text_key))
  WITH (autovacuum_vacuum_scale_factor=0, autovacuum_vacuum_threshold=100000);
CREATE INDEX IF NOT EXISTS ch_text_vectors_<s>_hnsw ON ch_text_vectors_<s> USING hnsw (embedding halfvec_cosine_ops);
CREATE TABLE IF NOT EXISTS ch_text_pieces_<s>(chunk uuid PRIMARY KEY REFERENCES ch_chunks(id) ON DELETE CASCADE,
  owner text NOT NULL, text_key bytea NOT NULL, FOREIGN KEY(owner, text_key) REFERENCES ch_text_vectors_<s>(owner, text_key));
CREATE INDEX IF NOT EXISTS ch_text_pieces_<s>_text ON ch_text_pieces_<s>(owner, text_key);
CREATE TRIGGER ch_text_pieces_<s>_removed AFTER DELETE ON ch_text_pieces_<s>
  FOR EACH ROW EXECUTE FUNCTION ch_queue_text_erasure('<id>');   -- created once, as migration 036 guards its trigger
```

They are created by the start that registers the space, in its first transaction, and found by every later start
(SV.R21); no migration file names them. The index has pgvector's default parameters, as today's has
(`PostgresLifecycle.scala:218` names none). It is the space's only vector index: **one for each `text` space** (ruling
4), over a table that is empty when it is created, so that no start reads a stored vector or a large heap to create it
and U7.R7's gate asks for nothing (SV.R21). It holds one entry for each owner's text, in one graph with every other
owner's (2.5). Two `text` spaces whose ids begin with the same 32 digits are refused at the registration of the second
(`internal`). The foreign keys take no action on a deleted vector: a statement that would remove a vector to which a
reference exists fails as a whole. *Why:* rulings 1, 2 and 4; Q475 (the owner in both keys); choice C6. A table of its
own gives the column the space's width and lets a leg compare no vector of another space ([U7] 6.4 says today's layout
cannot guarantee that). *Rests on:* 2.4; `migrations/036_search_words.sql:66-69`;
`migrations/026_staged_generations.sql:21-28`. *Fails without it:* `TextVectorTablesTest`, "the start that registers a
`text` space creates its two tables, its index and its trigger, and a second start changes nothing"; "a vector of
other dimensions, a key of another length and a vector of norm zero are refused by the table"; "a vector with a
reference cannot be deleted"; N1 (section 10.1).

**SV.R3. The text's key.** A text's key is the SHA-256 of the text's bytes as UTF-8, 32 bytes, computed by one
function of the server (`StoredVector.key`) from `Chunk.text`, without the space's prefix: the prefix is of the
space's identity, and a key is a key only inside its space's tables, with its owner (SV.R28). Two texts have one
key only by a collision of the hash: a text has one encoding, because no store holds an unpaired surrogate or
U+0000 (`ProblemPassages.scala:104`, `:499-501`; `TextFold.scala:50-51`). One text has two keys in no space.
Texts that differ in a byte are two texts. For every stored piece the key equals
`sha256(convert_to(ch_chunks.value->>'text','UTF8'))`. *Why:* ruling 3; Q469's "each distinct text". The summary
and the tags of a piece are not embedded (2.2), so they are no part of the key: an incremental publication that
changes them keeps the piece's vector (SV.R8). *Fails without it:* `TextVectorTablesTest`, "the key of every
reference equals the SQL hash of its chunk's text" (asserted after every publication of the suite); "two pieces
of one text, with other summaries and tags, in two sessions of one owner, have one key and one vector row".

**SV.R4. The stored value.** A vector is stored as the service returned it and as phase W accepted it (2.3), cast to
`halfvec(<d>)`: the form the benchmark measured (`benchmark-index-prefix.md`, section 7; P2 has its figures: a
comparison of exact rankings, not a bound of anything else). Before a publication's batch is written the store
refuses, with the code and detail of the existing check of the batch's dimensions (`invalid`, "publication embedding",
`Database.scala:828`), a vector whose 2-byte form has no component other than zero or a component that is not finite:
the type takes a component below 65,520 in magnitude and refuses one at it [P `halfutils.h:244-257`; X M5 C12]. The
table's check is the declared guard of the first. *Why:* Q439. pgvector leaves a value of norm zero out of the index
without an error (2.4): the piece would be served by no leg, silently; and a component beyond the type's range would
be a database error in the middle of a batch. *Fails without it:* `TextVectorPublicationTest`, "a batch with a vector
whose components are all below the smallest 2-byte float, and one with a component of 65,520, fail the job at its
publication stage as a vector of other dimensions does, and store nothing of the batch"; "a stored vector read back
equals the accepted one rounded to 2-byte floats".

**SV.R5. A piece of a `text` space, and the invariant I1T.** Such a piece's `ch_chunks.embedding` and
`ch_search_chunks.embedding` are NULL from its first write; neither table gains a column or an index (ruling 2).
Migration `<n>_text_vectors.sql` drops `NOT NULL` from `ch_search_chunks.embedding`, guarded by the catalogue as
039's statement is (`migrations/039_chunk_vector_nullable.sql:16-18`; SV.R21 says what its first application
locks). In every state the server produces:

1. a chunk of a `text` space has a reference exactly when it has a search row, or its generation is staged, or a
   source's published generation holds it ([V E2.R18]'s "holds");
2. a reference's vector exists (the foreign key); a reference's key is SV.R3's of its chunk's text, and its owner
   is the owner of its chunk's session (SV.R28);
3. no chunk and no search row of a `text` space has a vector in its row, and no chunk of a `piece` space has a
   reference;
4. a vector row is inserted once and deleted, **never updated**.

*Why:* 1 is [V E2.R3]'s I1 with "has a reference" for "has a vector", in both directions: without the one a served
piece is in no semantic answer and nothing says so, without the other a vector outlives its use (Q427). 2's last
part is Q475. 4: an update that is not HOT makes a second heap row of the element and, after ten, a second
element of the same value (2.4), which is how equal values make the groups this unit removes; the row lock that
a reference's insertion takes through the foreign key writes no row version [X M5 C9]. *Fails without it:* the
helper `TextVectorInvariant.broken`, which counts the rows that break 1 to 3, computed from the `published`
pointers as [V E2.R3]'s helper is: asserted 0 at the end of every case of the PostgreSQL suites of section 10
that run on a `text` space; and `TextVectorTablesTest`, "after publications, retirements and erasures of the
suite the vector table has no updated row" (`pg_stat_user_tables.n_tup_upd` 0).

**SV.R28. A vector is its owner's.** A vector row and a reference carry the owner of the piece's session as the store
records it, `ch_sources.owner`: the job's claim has it (`Database.scala:550`), and a reference takes it from the
claim. Every lookup, insertion and erasure of a vector is by the owner and the text's key, and no statement of the
write path, of a purge or of the erasure reads, locks or waits for a vector row or a reference of another owner. The
search's statement is the exception, as today: it scans the space's one index, in which every owner's entries are, so
that which pieces a scan reaches and its time depend on other owners' content (2.5; `CONTRACT.md:192`). **A session's
owner does not change.** No statement of the service sets `ch_sources.owner` after the row is inserted (2.3); the
migration makes that a rule of the schema, by a trigger `BEFORE UPDATE OF owner ON ch_sources` that raises when the
value changes, created under the catalogue's guard as migration 036 creates its own. *Why:* Q475: "Nothing of one
owner's search, purge or publication depends on another owner's content" (what that asks of a search's scan is put to
the owner, P9). If an owner could change, a session's references would name vectors of its earlier owner. A unit that
transfers a session meets this trigger and needs, in one transaction under both owners' locks: the refusal lifted for
its statement; each reference of the session moved to the new owner's key; where the new owner has no vector of a
text, the earlier owner's copied (of whichever session's request: that unit says whether Q475 admits it) or the
session embedded again; the earlier owner's keys queued. *Fails without it:* N17, N18; `TextVectorTablesTest`, "an
update that changes `ch_sources.owner` is refused, and one that names the column with its own value is not";
`TextVectorInvariant.broken` counts a reference whose owner is not its session's (SV.R5).

## 4. The write path

**SV.R29. The owner's lock: a batch and an erasure exclude each other, and no order of them waits in a cycle.** For a
`text` space `<id>` and an owner, *the owner's lock* is PostgreSQL's advisory lock of a transaction on
`hashtextextended('text-vectors:<id>:<owner>', 0)`, as a job's staging lock is taken (`Database.scala:152`, `:713`). A
publication's batch (SV.R6) takes it **shared**, before it reads or writes a vector row or a reference, and holds it
to its transaction's end. An erasing unit (SV.R19) takes it **exclusively**, waiting at most `vectorLockWait`: 5 s,
and never more than a quarter of the deployment's lock timeout. Both transactions are READ COMMITTED and refuse
`internal` a connection of another level before their first statement (the check of `EmbeddingIdentity.scala:87`), so
that a statement after the lock sees everything committed before the lock was granted. By construction:

| | What holds | Because |
|---|---|---|
| 1 | While a batch's transaction lasts no vector row of its owner is deleted. A key that the batch found or inserted stays: nothing is locked or inserted a second time, and nothing rests on a number of repeats. | Only an erasing unit deletes a vector row, and it does not hold the lock meanwhile. |
| 2 | While an erasing unit's statement runs no reference to a vector of its owner is being written. "No reference" in that statement is the truth for every key it reads; the unit locks no vector row and skips none. | Only a batch writes a reference. |
| 3 | The unit adds two waits and no other, and neither closes a cycle. | (a) *For the lock*: a unit waits for the batches of its owner in flight, a batch for a unit that holds or awaits the lock. A unit that has the lock waits for nothing a batch can hold (2), and a batch asks for the lock once. (b) *At a key*: a batch's insertion of a key that another batch of the same owner has inserted and not committed waits for that batch's end [X M5 C1]. A batch inserts its keys in one statement in ascending order and waits in no later statement for another batch's row (SV.R6); so a batch that waits at a key holds only smaller keys of its own, and a chain of such waits cannot return to its start. [X M5 C2] shows it for two transactions of two insertions each: in opposite orders one fails `deadlock detected`, in one order both commit; that the one statement inserts its rows in its keys' order under every plan C2 does not show, and SV.R6's case of opposite orders asserts it of the statement. Batches of two owners have no key in common, the owner being in the key, so neither waits at the other's [I: C1's other owner inserted its row of the same text after the first owner's batch had ended, not beside it; N18 has the two overlap]. |
| 4 | **A unit that is not granted the lock within `vectorLockWait` (5 s) ends with nothing changed** (a lock timeout, SQLSTATE `55P03`). The pass counts its owner as passed over and goes on with its next owner and step. The owner is asked for again at the pass's other place (`retire`, where it was passed over in `deletePurged` and the pass gets that far), and at both places of every later pass; a pass begins 60 s after the one before it has ended. | [X M5 C4: a fixture's unit that waited at most 1 s gave up with that SQLSTATE; that a pass goes on is this requirement's, held by E8's case, and no run of a pass showed it]; `EpochMaintenance.scala:15`, `:23`, `:28`; SV.R19, SV.R20. |
| 5 | **A batch that arrives while units of its owner wait is served after each unit that queued before it.** Each of those is granted within `vectorLockWait` of its own request or gives up, and one that is granted runs its one statement: 21 to 75 ms for up to 1,000 queue rows [X M5], ended by the deployment's statement timeout at the latest (30 s in the service's module). **How many can queue at once:** a pass runs its units one after another (SV.R19; a pass is one chain of steps, `EpochMaintenance.scala:15`), so one server process has at most one unit of an owner waiting. Every `serve` and `serve-standby` process runs the pass (`plugins/ChroniclePlugin.scala:73`, `:76`; `Main.scala:39-42`, `:136`); a `migrate` does not (`Main.scala:25-31`, `:84-85`). So as many units of one owner can queue as such processes serve the database: one where the service's module runs it, which starts one `serve` (`nix/nixos/chronicle.nix:203-211`). **The batch's own lock timeout bounds its wait** (35 s in the module): a batch that reaches it fails its attempt, as on any lock (`PostgresFailures.scala:48`). No batch of another owner or space waits for the lock. | PostgreSQL grants no shared request past a waiting exclusive one. Shown for one queued unit [X M5 C3]: the unit, asked at 1 s behind a batch that holds 3 s, was granted at 3.030 s, and the batch that asked at 2 s at 3.033 s. Shown for a fixture's unit that waits at most 1 s [X M5 C4]: it gave up, and the batch behind it was granted at 1.518 s. For two queued units: the reviewer's staged queue, in which a batch behind both still waited when the second had the lock (section 16). 2.3's last row. |
| 6 | **An owner that publishes without a pause. The lock is held for one batch's transaction: not for a publication, which is many batches of at most 500 pieces or 8 MiB, each a transaction of its own, and not for one statement.** A batch of 478 new texts held it 3.0 s on the sample, nearly all of it the storing of its vectors with their entries of the index, which a `text` space does in P2's batch and today's form at P3; a batch of 465 texts that its owner had, 0.03 s [X M5]. The code bounds a batch's statements one by one (the publication timeout: 5 minutes unless configured, at most an hour) and not the batch. Publications that never pause do not by that alone starve a unit: none begins behind a waiting unit (5), so the unit is granted the lock at a request when every batch of its owner in its space that is then in flight ends within 5 s. The longest batch measured, 3.036 s, would leave 1.964 s of that wait (`sample/m5.json`: one client, the sample, no `fsync`); neither that nor the fixture's wait of 1 s (C4) shows that production's batches fit. **Where batches in flight outlast 5 s at each request, the unit is passed over pass after pass, for as long as that lasts. SV.R20's promise then says no more than its words: erased by the next pass that is granted the lock, if no reference names it then; unreturned while none does (SV.R17); no time and no number of passes.** | `Database.scala:46`, `:712-719`, `:826-832`; `PublicationRules.scala:21-26`; `PassageStorage.scala:22-23`; `Core.scala:201-202`, `:216-217`; `shared/service-runtime/…/JdbcTransactionEngine.scala:259-265`. The wait is one constant: a longer one is granted behind longer batches and holds the owner's new batches as long (5). What a batch takes on the archive, with several writers and a disk that is synced, is not established (section 12); the building unit's rehearsal times it before the value stands. |

*Why:* correction R2 and the review's first finding: on the first version's protocol two batches that insert in
key order deadlock around a key that an erasure takes between them [X M5 C3]; choice C2. The pass's own way with
a lock, a try that gives up at once (`PostgresMaintenance.scala:170`), is not taken: under publications that
never pause it would never succeed. *Rests on:* `Database.scala:712-719`, `:762-769` (a publication's shared
lock and the exclusive taker's lock timeout, `PostgresFailures.scala:74`). *Fails without it:* N5, N19;
`TextVectorPublicationTest`, "every transaction of the suites that inserts a vector row or a reference has taken
the owner's lock shared before" (the recorded statements).

**SV.R6. A publication stores a text's vector where its owner has none.** For a job of a `text` space the
transaction of each batch of P2 (`Database.scala:826-832`) executes, in this order:

1. the owner's lock, shared (SV.R29);
2. the batch's chunks, with `embedding` NULL;
3. the references of the batch's *pieces written again*, each from its parent's chunk's own reference (SV.R8);
4. for the distinct keys of the batch's *pieces with a newly accepted vector*, **in the order of the keys**, one
   statement `INSERT INTO ch_text_vectors_<s> … ON CONFLICT (owner, text_key) DO NOTHING`, each key with the
   vector of the batch's first such piece of that text;
5. the references of those pieces.

So the first vector committed for an owner's text is that text's vector for that owner, and every later piece of it
refers to that row, whatever its own call returned: it is the owner's own content, from a request of the owner's own
job. Two jobs of one owner that meet a new text at once both embed it; the insertion that commits first keeps its
vector, the other waits for that commit and inserts nothing [X M5 C1]. Jobs of two owners that publish one text store
a row each [X M5 C1]; their keys differ in the owner, so neither waits for the other [I: C1's second owner inserted
after the first's batch had ended; N18 has them overlap]. The step is idempotent, as P2's rows are
(`ON CONFLICT DO NOTHING`, `PassageStorage.scala:346-349`; a reference by its chunk): a resumed batch writes nothing
twice. *Why:* Q469, Q475; corrections R2 and R5. A vector that a job embedded for a text its owner has is discarded
here: this unit saves no call (SV.R7). *Rests on:* 2.3, rows 3 and 4. *Fails without it:* `TextVectorPublicationTest`,
"two pieces of one text in one batch, in two batches of one job and in two jobs of one owner store one vector row and
two references"; "a batch whose two pieces of one text were accepted with two vectors stores the first piece's, and
both refer to it"; "an embedder that answers the same text with another vector at its second call: both pieces have
the first vector" (N16); "two publications of one owner that write the same new texts in opposite orders of their
pieces both commit" (two connections; a trigger of the fixture holds each insertion after its first row); N17, N19.

**SV.R7. A job embeds as today.** Phase W, its requests, its cut and its replay of accepted parts, the embedding
parts (their key, their value, their removal: [V] E1.R1 to E1.R8) and the models' measurements are not changed.
A run embeds what it embeds today: every piece of the windows from its cut on, in the batches of today, whether
or not its owner has the piece's text; and nothing for the pieces an append writes again (SV.R8), as today.
*Why:* ruling 6: the owner's answers decide the stored form and the index, not the calls. What saving a call
would need is in section 11. *Fails without it:* N15; `WindowReuseContract` and the cases of [V] E1.R1 stand
with their request counts on both forms.

**SV.R8. P3, and the pieces that an append writes again.** P3's statement does not change: it copies the chunk's
`embedding`, which is NULL (`PassageStorage.scala:433-435`). After an append across an open passage a batch can
hold pieces of that passage written again under the run's ids with another summary or other tags
(`Models.scala:527-541`); phase W accepted no vector for them, and today they take the parent's
(`PassageStorage.scala:373-381`). In a `text` space such a piece carries the id of the parent's chunk it is
written from and no vector, and `members` reads none. Its reference is statement 3 of SV.R6:
`INSERT … SELECT <the new chunk>, r.owner, r.text_key FROM ch_text_pieces_<s> r WHERE r.chunk = <the parent's chunk>`.
Where that inserts fewer rows than the batch has such pieces, a parent's piece has lost **its own** reference:
the attempt fails `stale-claim` when the parent is no longer the source's published generation and `internal`
otherwise, as [V E2.R4] has it for a parent's piece without a vector (`PassageStorage.scala:377`, `:388-391`);
that another piece, or a row not yet erased, keeps the same key present does not satisfy it. A piece is of one
kind by what it carries, not by its key: where a batch holds a piece written again and a piece with a newly
accepted vector of one text, the first takes its parent's reference, the second's insertion finds that row and
does nothing, and both refer to it; where the parent's reference is missing the batch fails as a whole.
*Why:* correction R5; the text of a piece written again is its parent's, so its vector is the one its parent
refers to. *Fails without it:* `IncrementalPublicationDifferentialTest` on a `text` space (SV.R26), with an
append that writes an open passage's pieces again: every publication's search answers equal a full
publication's; `VectorRetentionTest`, the two cases of [V E2.R4] with "reference", each also while another piece
of the owner has the same text and while the key's row is unreferenced and not yet erased; and
`TextVectorPublicationTest`, "a batch with a piece written again and a new piece of one text".

**SV.R9. One vector for an owner's text is a rule of the port.** `SearchIndex.search` and `ArchiveIndex` state
it: in a `text` space the pieces of one text of one owner have one vector, the first that the store kept for
that owner's text, and so one distance to any query and one score in a semantic leg; among them the order of
exact ties decides (`SearchPolicy.tieBreak`, `Search.scala:142`). Pieces of one text of two owners have each
owner's own vector. *Why:* the contract suites run on the memory model and on PostgreSQL (SV.R24) and compare
their answers with one oracle. *Fails without it:* `SearchIndexContract`, N16, N17.

## 5. Search

**SV.R10. A leg through the index scans texts and takes pieces under one limit.** For a configured space of the
form `text`, the first pass of a semantic leg of Search and of each semantic operand of the Archive, and the
second pass under the larger budget, is this statement (reference form; `<profile>` is
`IndexProfiles.compatibleSql("ch.profile")`, `<predicate>` today's text for the leg: Search's `authorized` with
the scope's test, `Search.scala:396`, `:424`; the Archive's `indexPassTests`, `ArchiveIndex.scala:356-357`):

```sql
SELECT <the leg's columns of ch>, v.embedding, v.embedding <=> ?::halfvec(<d>) AS distance
FROM ch_text_vectors_<s> v
CROSS JOIN LATERAL (SELECT ch.* FROM ch_text_pieces_<s> r JOIN ch_search_chunks ch ON ch.id = r.chunk
    WHERE r.owner = v.owner AND r.text_key = v.text_key AND <profile> AND <predicate>
    ORDER BY ch.session_id, ch.ordinal, ch.id OFFSET 0) ch
ORDER BY v.embedding <=> ?::halfvec(<d>) LIMIT <SearchPolicy.candidatesPerLeg>
```

| Of | What the statement keeps |
|---|---|
| visibility | The scan gives entries nearest first, an entry being one owner's text; each gives the pieces of that owner's text that pass the predicate; the limit counts pieces. So every promise of `CONTRACT.md:192` holds in its words ("Live ACLs, … and all structured filters apply before EACH candidate LIMIT"; "no unbounded application postfilter … and no unauthorized count contribution"). |
| the window | At most 1,000 pieces; `total`, `countScope` and `rankingLimit` are as today (`CONTRACT.md:188`). |
| the order within an entry | Session, the piece's place in it, its id (`CONTRACT.md:190`); an entry with more passing pieces than the window has room for gives the first of that order, **while the plan is the ordered one below**. Today that cut is the index's. |
| `distance` | The cosine distance between the stored vector and the query's converted vector (SV.R15), computed by the operator from the stored row. The Archive's operand ranks its sessions by it, as today's projects the distance to the stored vector beside the index's order (`ArchiveIndex.scala:405`; `CONTRACT.md:342`): never by a value of the index's own arithmetic. |
| literals | The table's name and `<d>` are literals of the statement, as the dimension is today; the vector is a parameter. |

*Why:* Q469, Q475; ruling 5 (statement 4a). An owner's text is one entry of the index (2.4), so no group of one
owner's rows of one text can close in the graph. *Rests on:* [X M1]; and [X M2], a stand-in of this statement over the
sample's vectors of one owner (section 9: the query's vector cast directly, a text keyed by its stored vector's
digest), for which the planner chose this plan, unasked, in all 4,018 timed statements and as a generic plan, at three
shares of visible sessions, and in which the one window that is short today came back whole. *Fails without it:* N2,
N3, N8; `TextVectorSearchTest`, "the leg's plan is an index scan of the space's vector index under a nested loop, with
no sort above the limit, also as a generic plan" (the suites' way of reading a plan: `SearchManyMatchesTest.scala`,
`RecordedStatements`); "a text with 1,200 visible pieces nearest to the query fills the window with its first 1,000 by
the tie order, and the next text's pieces are not in it"; `ArchiveRelevanceTest` on a `text` space, "an operand's
relevance is the distance to the stored vector".

**SV.R11. The other statements that rank by a vector reach it through the reference.** The exact pass of a small
visible set and the ranking of a scope (`Search.scala:426-427`, `:533`; `ArchiveIndex.scala:407-408`), the hybrid
leg's lexical candidates (`Search.scala:436`, `:440`) and the suites' oracle (`Search.scala:474-488`) join each
piece to its reference and, by the owner and the key, to the vector, where today they read the row's vector, and order
as today (the distance, then the tie order). *Why:* a `text` piece's rows hold no vector (SV.R5).
*Fails without it:* `SearchIndexContract` and `ArchiveIndexContract` on a `text` space (SV.R26): the cases of a
scope, of a small visible set and of the hybrid mode; the oracle is theirs.

**SV.R12. The count, and the detection of a short leg.** `SemanticLeg.complete` (`SemanticLeg.scala:50-62`) is not
changed: a leg that returns fewer pieces than min(1,000, its visible set) is run again, exactly up to 20,000 visible
pieces and else under the second pass's budget, and refused `unavailable` if it stays short. `ann_rows` counts pieces.
The visible set is counted from the sessions' side as today (`Search.scala:467-473`; `ArchiveIndex.scala:360-364`)
**without the test of the row's dimension**: every search row of a profile of the configured space counts. *Why:* a
search row without a reference (I1T broken) then makes a leg short and refused instead of passing unseen wherever the
window is not full; counting only rows with a reference would hide it. A full window, and a scope's exact ranking
(`Search.scala:533`), have no such count: there such a piece is missing unseen, which is why I1T is asserted by its
helper (SV.R5). *Fails without it:* `SemanticLegBudgetTest` on a `text` space; `TextVectorSearchTest`, "a visible
search row whose reference a fixture removed: a leg over fewer than 1,000 visible pieces is refused `unavailable`".

**SV.R13. Budgets and settings.** `CandidateSql.configureStatements`, `SemanticLegBudget.production` and
`CandidatePolicy` keep their values (`shared/retrieval-core/…/Retrieval.scala:83-101`; `SemanticLeg.scala:17`). A unit
of `hnsw.max_scan_tuples` is an element (2.4): today up to ten rows of one vector, then one owner's text, whatever the
number of its pieces. The work for an entry is its pieces' predicates, bounded by the statement's deadline and the
second pass's 5 s, no longer by ten rows. *Why:* ruling 9; nothing measured moves a value. What the stand-in's leg
cost (section 9), as ratios of a round's totals [X M2]: 1.09 to 1.24 times today's with every session or half of them
visible, 2.7 to 3.1 times with a fiftieth, where most pieces that an entry leads to fail the predicate (P8). With the
sample's largest text (3,137 pieces) as its query [X M3]: 1.20 and 1.51 times today's median of 48 ms with none of its
pieces visible (the two rounds), 1.02 and 1.37 times with all; every window was full. *Fails without it:*
`SemanticLegBudgetTest` asserts the production values.

**SV.R14. Nothing of another space.** For a `text` space U7.R21 reads: no row of another embedding space is returned,
ranked or counted by a semantic leg, and **a leg through the index compares no vector of another space**. Every leg
and every count of SV.R10 to SV.R12 keeps the test of the search row's profile (`IndexProfiles.scala:97-99`); a
reference is a row of its own space's table, so an equal key in two spaces joins nothing. *Why:* [U7] Q445: a
*waiting* session, published under another space, is left out of semantic answers; its piece of a text that a session
of the configured space also has must not be reached through that text's entry. *Fails without it:* N1.

**SV.R15. One conversion of the query's vector, and every distance from the stored vectors.** For a `text` space the
query's vector is converted once, by one function of the server (`StoredVector.query`), which Search
(`Search.scala:223-226`), the Archive (`ArchiveIndex.scala:402`) and the memory model all call: today's check first,
unchanged (the configured dimensions; every component finite as a 4-byte float; not all zero: else `invalid`, "invalid
search vector dimension/value", before any statement); then the vector scaled to unit length, computed in 8-byte
floats; then each component rounded to the nearest 2-byte float, as the type rounds [P `halfutils.h:146-147`]. The
statement's parameter is the text of that result, cast `::halfvec(<d>)`. **Nothing is refused that today's check
admits**, and the cast cannot fail: after the scaling no component is above 1 in magnitude, where the type's range
ends at 65,520 [X M5 C12], and one component is at least 1/√`<d>`, which no rounding makes zero. Every distance of a
`text` space is the cosine distance between a stored 2-byte vector and that converted vector: the leg's order and
`distance` (SV.R10), the exact pass and the scope's ranking (SV.R11), the candidates' second ranking and the hybrid's
vector ranks (`shared/retrieval-core/…/CandidateSql.scala:28`, whose cast becomes a parameter of
`CandidateSql.rerankCtes`; the shared index's callers pass `vector` and their statements keep their text), and the
Archive's relevance. *Why:* Q439; correction R6 (a finite query vector with a component of 100,000 passes today's
check and fails the type's cast, [X M5 C12]); choice C7. A cosine distance is of the two vectors' directions, and
scaling keeps the query's: **the scaling loses nothing of an answer**. The rounding after it is P2's; in a component's
last place it can differ from the rounding of the unscaled vector, which the measurements cast (section 9). The
sentences of `CONTRACT.md` that change are in section 13. *Fails without it:* `SearchIndexContract` and
`ArchiveIndexContract`, on both stores: "a query's vector with a component of 100,000, and one whose components are
all 1e-30, are answered as the unit vector of their direction is: the hits and scores that the case computes itself
from that unit vector, rounded by the stated rule, and the stored vectors, not from the function" (N21); "a query's
vector that is not finite or is all zero as a 4-byte float is refused `invalid` before any statement"; the scores of a
semantic and of a hybrid page equal the oracle's from the stored vectors; the shared library's suites unchanged.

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

**SV.R17. While no reference names a vector, no statement of the service returns it, as a hit or as a visible piece's
distance: from the commit that removes its last reference until it is erased, or until a batch of its owner refers to
it again.** The statements that read a stored vector are those of SV.R10 and SV.R11, and each returns it only joined
to a piece's reference and that piece's search row; there is no other reader, and no read API answers a vector ([V]
4.1). Not promised, because it is the index's working and no answer: a scan compares the entry of such a row on its
way, as every entry it passes, and counts it against its budget; and after the erasure the entry stays in the graph,
at that cost, until a vacuum removes it, as rows "being … retired and not yet vacuumed" do today (`CONTRACT.md:192`).
So an approximate answer before the erasure is not asserted equal to the one after. One statement makes such a row a
referred-to vector again: a later batch of **the same owner** that publishes the same text (SV.R6, statement 4, finds
the row); that piece is then ranked by the owner's earlier vector of the text, which is SV.R6's rule and the owner's
own content. No piece of another owner comes to refer to the row (SV.R28). *Why:* the ruling's second condition on 7;
correction R4. *Fails without it:* `StorageMaintenanceContract`, "between a purge's commit and the next pass no search
of any mode and no Archive read, by a reader who could read the session, has a hit of it, and an exact ranking over a
scope that held it neither ranks nor counts its pieces"; N17, N18.

**SV.R18. Every deletion of a reference queues its key.** The migration creates
`ch_text_erasures(id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY, space text NOT NULL, owner text NOT NULL,
text_key bytea NOT NULL)` with an index on `(space, owner, id)`, and the function `ch_queue_text_erasure()`,
which inserts `(TG_ARGV[0], OLD.owner, OLD.text_key)`; a reference table's row trigger calls it with its space's
id (SV.R2). So a reference that goes by any statement, a cascade included [X M5 C8], leaves its key in the queue
in the transaction that removes it. The queue has no unique key, and queueing waits for no other transaction.
*Why:* the erasure must cost what there is to erase, not what the space holds ([V] E1.R9's rule), and the
trigger is the one place that every writer of today and of later passes ([V E2.R18]'s lesson: the schema
promises nothing about who deletes); choices C4 and C5. *Fails without it:* `TextVectorErasureTest`, "each way a
reference goes queues its key under its space and owner: E2's two units, a purge, a rebuild's retirement, an
abandoned staged generation, a staged generation written again, a row deleted by hand"; "two transactions that
remove references of one text at once both commit, neither waiting (lock timeout 250 ms)".

**SV.R19. The erasing unit, and the pass that runs it.** A unit is one READ COMMITTED transaction on
`Database.maintenance` for one `text` space and one owner:

| | A unit's step |
|---|---|
| 1 | It begins with the owner's lock, taken exclusively, waiting at most `vectorLockWait` (SV.R29); if the wait runs out the unit has changed nothing and the owner is *passed over* in this pass. |
| 2 | In one statement after that: it takes at most `vectorsPerStatement` = 1,000 queue rows of the space and the owner in the order of their ids; deletes each vector row of the owner whose key is among theirs and to which no row of the space's reference table refers; and deletes the queue rows it took. |
| 3 | It updates no row and deletes nothing else. A unit that fails has changed nothing. |

`PostgresMaintenance` reads, for each `text` space, the owners that have queue rows, and runs units for each, one
after another, until one takes fewer rows than `vectorsPerStatement` or its owner is passed over: as the first work of
`deletePurged`, and in `retire` after the three retirements and before the embedding parts
(`PostgresMaintenance.scala:88-92`). A call that erased or kept a vector, or passed an owner over, logs one line of
counts: `text vectors erased space=<s> owners=<n> erased=<n> referred=<n> passedOver=<n>`. No port changes: what the
two steps promise covers it (`StorageMaintenance.scala:71-79`, `:100-108`; SV.R27). *Why.* 2: its snapshot is later
than the lock, and under the lock no reference of the owner is being written (SV.R29, 2), so each key is decided on
what is true: erased, or kept because a reference exists; a key whose row is gone is only taken off the queue. No row
is skipped, so nothing is taken for absent because a lock hid it. A reference that goes after the snapshot queues its
key again in its own transaction (SV.R18). The foreign key is the last guard: a reference written without the lock
while a unit erases is refused [X M5 C5], and a unit whose snapshot is older than its lock fails on it and erases
nothing [X M5 C6]. 1: a pass waits a bounded time for one owner (SV.R29, 4); what a batch behind queued units waits is
its row 5. `vectorsPerStatement` is a named constant: a unit deletes heap rows of 1.6 to 2 kB (M6) and no entry of the
vector index, which a vacuum removes [I]. A unit of 1,000 queue rows wrote 0.12 MB of WAL where the 997 rows it erased
lay together, and 11.0 MB where its 831 lay on as many pages, each logged whole after a checkpoint [X M5]; [V E2.R8]
allows a statement 96 MB. *Fails without it:* `TextVectorErasureTest`: N4, N5, N13; "a queued key whose vector is gone
is taken off the queue"; "a pass of 2,500 queued keys of one owner erases them in three units" (a small bound given to
the constructor, and a case that asserts the production value); "a unit made to fail after its deletions leaves the
queue and the vectors as they were"; "of two owners' queue rows a unit takes its owner's alone, and an owner passed
over keeps its rows"; "a unit on a connection of another isolation level is refused `internal`".

**SV.R20. What is promised of the erasure.** A vector whose last reference a commit removed is erased by **the next
maintenance pass that reaches its owner's queue rows, is granted the owner's lock, and whose unit succeeds, if no
reference names it when that unit decides**. A batch of the same owner that publishes the same text before then makes
the row a referred-to vector again, ranked as SV.R6 says, and it is then not erased; for a row that stays unreferenced
nothing is weakened. While no reference names it SV.R17 holds. No time is promised, because the schedule gives none:
the loop sleeps 60 s and then runs a pass, so a pass begins 60 s after the one before it ended, the first 60 s after
the start, and lasts as long as its steps do (`EpochMaintenance.scala:23`, `:28`). What puts an erasure off, each time
by a pass: the pass's first step failing (a pass ends at its first step that fails, `:9-15`, and the erasure is the
first work of the second); the owner's lock not granted within `vectorLockWait` (a batch of the owner that outlasts
it, SV.R29, 6; or, with two server processes, the other's unit, which holds the lock and may then fail and roll back,
having erased nothing); the unit failing. The worst ordinary sequence, in words: the commit falls just after a pass
has done its last erasure, in `retire`; the vector then waits for the rest of that pass, the 60 s of sleep, the next
pass's first step and its erasure in `deletePurged`, and one more pass for each of those conditions that then holds.
*Why:* correction R4 (the review's fourth finding: 60 s is the sleep between passes, not a bound of the erasure).
Erasing in the transaction that removes the last reference stays rejected: every purge and retirement would take the
owner's lock exclusively and wait for that owner's publications (P3). *Fails without it:*
`StorageMaintenanceContract`, on both stores (SV.R24): "an owner's purge leaves, after one pass, no vector of the
texts that only the purged session had among that owner's, and leaves the vector of a text that another session of the
owner has"; the same of a rebuild's retirement and of an abandoned staged generation. `TextVectorErasureTest`, on the
server's own loop with the test's `sleep` (`EpochMaintenance.resource`, `:25-29`): "a last reference removed while a
pass is in a later step is erased by the next pass and by nothing before it; a server started after the commit erases
in its first pass, one interval after its start"; "a pass whose first step fails erases nothing, and the next does";
"a pass whose `tune` fails has erased what a purge left"; "an owner passed over in one pass is erased in the next".

## 7. The start, a return, and what is one-way

**SV.R21. The start, and what its migration locks.** The migration (the next free number after U7's 040, run by every
start in its first transaction, DDL only) makes: the column of SV.R1; the nullable `ch_search_chunks.embedding` of
SV.R5; the queue and the function of SV.R18; the trigger of SV.R28. Each `ALTER` and the trigger are guarded by the
catalogue. It writes no row of `ch_chunks` or `ch_search_chunks` and builds no index over them, and a release before
the unit runs beside what it makes: that release names two columns when it registers a space and gets the default,
writes a vector in every search row, and neither reads nor writes the queue. Its two applications are apart:

| | What it executes | What it waits for |
|---|---|---|
| **A first application** | `DROP NOT NULL` under the `ACCESS EXCLUSIVE` lock of `ch_search_chunks`, the new column under that of `ch_embedding_spaces`, the trigger under a lock of `ch_sources`. None scans or rewrites a table. | A transaction that keeps a read of such a table open: until it ends, or until the start's own statement timeout (30 s in the service's module, below its lock timeout of 35 s; 2.3). A start that times out fails, its one transaction is rolled back, nothing of the migration is left, and it is started again ([V] 2.4). For `ch_search_chunks` and `ch_sources` this is no new wait: every start asks for both exclusively already (`migrations/028_generation_lineage.sql:63`, `009_transient_security_epoch.sql:29`). The guarded statement alone, beside an open read, ended `55P03` at a lock timeout of 250 ms [X M5 C11]. |
| **A repeated application** | It reads the catalogue and executes none of those statements. | Nothing: it asks for no lock of its own [X M5 C11]. Only this is "does not wait". |

Then, under the start lock (`PostgresLifecycle.scala:189`), the same transaction reads the configured space's row:

| The row | What the start does |
|---|---|
| none, or of the form `text` | It registers the space (SV.R1) and creates what SV.R2 names and does not find (**amended, section 17, A2:** it creates the five objects where none exists, and refuses a partial state). It does not ask for, and does not create, an index over `ch_search_chunks`: U7.R7's gate (`U7:PostgresLifecycle.scala:176-181`, `:278-279`) is of `piece` spaces. Nothing of this reads a stored vector or a table that holds rows, so no start is refused for it and no operator's build precedes a change to a new space ([U7] 3.5, U7.R28's precondition changes: section 13). |
| of the form `piece` | Everything as U7 has it, U7.R7 included, and no table of SV.R2. |

*Why:* ruling 1 ("created by the start that registers the space"); correction R3 (the review's third finding).
*Fails without it:* `TextFormStartTest`: N9, N10, N11; "a first application beside an open read of
`ch_search_chunks` waits for it, and at its timeout leaves the catalogue as it was"; "a start under a `text`
space on a search table above `Database.startupSearchIndexBytes` is not refused"; "a start under a `piece` space
above the bound without its index is refused as U7.R7 says".

**SV.R22. A return, and the statements of a `piece` space.** A space adopted again ([U7] 7.2) has the form of its
row. For a `piece` space every statement that writes, copies, reads, ranks, counts or clears a vector keeps the
text it has in the release before the unit, and `StoredVector` answers for it what U7's object answers
(`U7:StoredVector.scala`). So a return to a space registered before the unit writes 4-byte vectors in rows
again, for the sessions that the change had replaced, and those rows have the defect; a return to a `text`
space finds its tables by its id, with the vectors of what the change had not yet retired. **The tables of a
registered `text` space exist for as long as its row does**: a left space's vectors are erased text by text as its
sessions are replaced (SV.R16 to SV.R19), and its emptied tables and its index stay; nothing of this unit, no
statement of the service and no function of the migration drops them (SV.R27; section 11). *Why:* ruling 8; a
second form inside a space is not proposed (section 15, P6). *Fails without it:* N7; `TextFormStartTest`, the
case of [U7] U7.R24's return on both orders: `piece` to `text` and back, `text` to `text` and back.

**SV.R23. What is one-way.** [U7]'s step stands. This unit adds: **once a start has registered a space as
`text`, no release before this unit is started on the database**; a new database is in that state from its first
start. The operations text says so with what such a release does, bound to that space, case by case:

| The case | What a release without the unit does | Read at |
|---|---|---|
| Its start; the index `ch_search_hnsw_d<d>` is invalid (an interrupted concurrent build), at any size of the search table | refused `migration-required`, with the command that drops and builds the index | `U7:PostgresLifecycle.scala:176-180` |
| Its start; that index is missing and the table is above 1 GiB | refused `migration-required`, with the command that builds the index | `U7:PostgresLifecycle.scala:181`; `U7:Database.scala:92` |
| Its start; that index is missing and the table is at most 1 GiB | it starts and builds the index | `U7:PostgresLifecycle.scala:278-279` |
| Its start; that index is valid | it starts. The index holds the search rows whose vector has `<d>` dimensions, whatever their profile: no row published in the form `text`, every row of an earlier space of the same dimensions | `U7:PostgresLifecycle.scala:278-279`; `U7:StoredVector.scala:25-29` |
| A semantic or hybrid search, its guard today's (as at `5ed4f60bb`); the reader sees a session published under another space, or an owner whose target is of another space | refused `unavailable` ("visible publications or owner targets have an unknown or incompatible embedding profile"): not silent | `U7:Search.scala:413`; `U7:IndexProfiles.scala:81-95` |
| The same, its guard the one [U7] U7.R19 specifies for slice S6 (not built on 2026-12-06); a visible session is *pending* | refused `unavailable` | [U7] 6.2 |
| A semantic search that its guard admits: the reader sees no session of another space; or, under S6's guard, only *waiting* ones | **answered, with no failure, from the rows that hold a vector**: none of the pieces published in the form `text`, so no hit and `total` 0 at first; later the pieces this release wrote itself. Its leg, its exact pass and its count all test `vector_dims(ch.embedding)`, which is NULL for a row without a vector, so no leg is short (`needed` is min(1,000, 0)) and none is refused. The Archive's semantic operand the same | `U7:Search.scala:348`, `:351`, `:372-374`, `:433`; `U7:SemanticLeg.scala:43`, `:50-55`; `U7:ArchiveIndex.scala:347`, `:390`, `:393` |
| A hybrid search that its guard admits | drops every lexical candidate without a vector: its join asks for the dimensions | `U7:Search.scala:360` |
| A publication | writes each new piece's 4-byte vector into both rows, and no reference | `U7:PassageStorage.scala:346`, `:434` |
| A retirement; a purge | deletes search rows and leaves their references; the cascade and the trigger still queue keys, which nothing takes; nothing erases a vector | `U7:PassageStorage.scala:89`, `:487`, `:523` |
| An append that writes an open passage's pieces again | finds no vector in a published piece: `internal`, which ends the worker's run and the server ([V] C9) | `U7:PassageStorage.scala:377`, `:390`, `:413` |

Every row is read: from the code at `5ed4f60bb`, and the sixth from [U7]'s text. **None was observed**: no
server of that branch was started on a database of the form `text`. The table is of *the last build before this
unit*, which does not exist yet (U7's slices S6 to S8 are not built); the building unit starts that build's
server on a database that a server with the unit prepared, once for each row, records what it saw, and corrects
the table where they differ. A suite cannot hold these rows: it runs one build, and statements alone are not
the service. Installing this unit under an unchanged identity registers no space and is rolled back like any
release (SV.R21). Which guard holds the rule is put to the owner (P5). *Why:* ruling 8's third condition;
correction R7. *Fails without it:* text, read in review; the rehearsal above.

**SV.R30.** *Removed after the last check* (section 16): SV.R22 says what holds, section 11 what stays to be solved.

## 8. The stores, the one place, the two forms, the texts

**SV.R24. The memory model, and ClickHouse.** The memory model (`MemorySearch.scala`, `MemoryPublications.scala`
in the test tree) keeps the rules that a port shows: for a space of the form `text` a published piece takes the
vector that the model holds for its space, its owner and its text, and the model holds an owner's first; pieces
of one owner's text have one distance; the order of exact ties decides among them; a query's vector is converted
by SV.R15's function; a vector goes at the model's `deletePurged` or `retire` when no published or staged piece
of its owner in its space has the text. Both test adapters answer one read for the suites, the number of
(owner, text) pairs with a stored vector in a space. A space's form in the memory model is a value of the store,
`text` unless a case plants `piece`. Chronicle's storage on ClickHouse has no publication: `publishProblems`,
`publicationParent` and `retire` raise `NotBuilt` (`storage/clickhouse/UnbuiltPorts.scala:13-15`). It has no
piece and no vector, and this unit builds nothing there; `test.sh clickhouse` stays as it is. *Why:* the contract
suites run on the memory model and on PostgreSQL (`SearchIndexTest.scala:910-911`). *Fails without it:* N16,
N17, N21 and the cases of SV.R20 on the memory model.

**SV.R25. The stored form is decided in one place.** `StoredVector` (U7.R29) answers for a space, from its form:
for `piece`, U7's values; for `text`, the names and the DDL of SV.R2, the key's function (SV.R3), the conversion
of a stored vector and of a query's (SV.R4, SV.R15), the type `halfvec(<d>)` to which a parameter is cast, the
key of the owner's lock (SV.R29), and that no index over the search rows belongs to the space. The statements of
SV.R6, SV.R8, SV.R10, SV.R11, SV.R16 and SV.R19 take the tables' names and the cast from it. No port gains or
loses a member. Like U7.R29 this is held by review; its consequences have the cases of SV.R21 and SV.R22.
*Why:* a third form, or the shared index's later unit, then changes one object and the statements that read it.

**SV.R26. Both forms are tested for as long as a deployment can hold a `piece` space.** A test database is new, so
every suite that starts a store through `PostgresAdapter.database` (`PostgresAdapter.scala:40-55`) runs on the form
`text` once this unit is built. The fixture `PostgresAdapter.piece` gives the same store with the configured space
registered as the migration leaves an existing one: its row is inserted by the statement of the release before the
unit (`IndexProfiles.scala:66`, which names no form) before the start that would register it, and it has no table of
SV.R2. U7's reset of the registry (`U7:PostgresAdapter.scala:51-55`) also drops the tables of the spaces it removes.
These suites run a second time on `piece`, each as a second concrete class over the same cases:

| Of | Suites |
|---|---|
| search's legs and counts | `SearchIndexPostgresTest`, `IndexedSearchTest`, `IndexedSearchSnapshotTest`, `VersionedSearchTest`, `SemanticLegBudgetTest`, `SemanticLegCorpusTest`, `SearchManyMatchesTest`, `ArchiveSearchTest`, `ArchiveIndexTest`, `ArchiveRelevanceTest` |
| the retention's units | `VectorRetentionTest`, `GenerationLineageTest`, `IncrementalPublicationDifferentialTest`, `StreamedPublicationDifferentialTest`, `StagedGenerationTest`, `TransientPublicationTest`, `StorageMaintenancePostgresTest`, `SearchMaintenanceTest`, `ReindexCohortTest`, `PostgresPassageWorkerTest` |
| the purge | the PostgreSQL legs of `ArchiveContract` and `PassagePostgresBoundaryTest` |
| the start | `EmbeddingIdentityStartTest`, and U7's `EmbeddingSpaceStartPostgresTest`, `EmbeddingSpaceJobTest` and the PostgreSQL leg of `EmbeddingSpaceSearchContract` |

`ClearUnservedVectorsTest` runs on `piece` alone: the script is of `piece` rows. Where a case of these suites
reads or plants a vector by SQL of its own, it does so through a helper that takes the form; 57 files of the
test tree name the vector columns or the search tables today (by `grep`; not each read). *What it costs:* 26 of
the 249 suites that `test.sh backend` runs on U7's branch (2,742 cases in 634 s, U7's build log) run twice; their
own times were not measured. The second classes are deleted, with `PostgresAdapter.piece`, by the unit that
removes the form `piece`, which no deployment can do before its first model change has finished and no return is
intended. *Why:* ruling 8's first condition: production keeps a `piece` space until its first change, and the
cases that hold today's statements must not move to another form unnoticed. *Fails without it:* N7.

**SV.R27. Texts.** `CONTRACT.md`: the sentences of section 13. `chronicle/docs/operations.md`: a section "Vectors of a
`text` space" with the two forms and how to tell a space's; the tables and their sizes; the erasure, its line and what
SV.R20 promises of it, in its words; the lock of a batch and a unit (SV.R29) and of a first application of the
migration (SV.R21); the one-way rule with SV.R23's table and the guard that the owner chose; that the tables of a
registered `text` space are not dropped by hand, and what happens if they are: a maintenance pass fails at its first
step that reads them, and a pass ends at its first step that fails (`EpochMaintenance.scala:9-15`), so no pass runs
the steps after it; that a left space's emptied tables and index stay (SV.R22); that a return to a `piece` space
writes 4-byte vectors again; that a change of `ch_sources.owner` is refused, and what a transfer of a session would
need (SV.R28); that a change to a `text` space needs no index built before it. The port comments: `SearchIndex.search`
and `ArchiveIndex` (SV.R9, SV.R15, and "nearest pieces" of a `text` space being compared by their stored 2-byte
vectors); `StorageMaintenance.deletePurged` and `retire` (each: "and the vectors of a `text` space to which no
reference is left"); `PassageStorage`'s comments on `unserve`. The tools that read or write a vector by SQL of their
own say which form they are of, and are changed only where a suite runs them: `eval/relevance/workflow_v3.py`,
`eval/relevance/SearchDiagnostics.scala`, `scripts/ann-budget.py`, `scripts/upload-bounds.py` ([V] 4.1, R3, R5, R6).
*Fails without it:* text, read in review.

## 9. Measurements

All on PostgreSQL 18.7 with pgvector 0.8.7 of the repository's shell, on clusters of the unit's own; scripts and
outputs are under `experiments/` (its `README.md`). M1 is on synthetic rows. M2 to M7 are on the benchmark's sample,
loaded with the index benchmark's settings (24 GB of shared buffers, every relation read into them;
`scripts/embedding-benchmark/index_bench.py:43-57`), on 2026-12-06: 1,858,117 pieces of 3,953 sessions and 1,435 real
queries, all of **one owner**. **Their form `text` is a stand-in, which differs from the specified one in two
things.** (a) Its legs cast the saved query vector directly to 2-byte floats (`experiments/measure.py:113-117`,
`:255`), where SV.R15 scales it to unit length in 8-byte arithmetic and then rounds. The sample's query vectors have
norms of 0.99990 to 1.00012 (the coordinator's reading of the benchmark's own records of them, not this unit's), so
the two can differ in the last place of a 2-byte float; that the answers are equal was not measured. (b) It keys a
text by the digest of its stored vector (`experiments/forms.sql:14`, `:20`), since the load files hold no text: the
sample's 1,598,610 distinct texts are 1,602,580 entries there, each of the 3,968 texts that have several stored
vectors being an entry for each of them [A]. The building unit's rehearsal measures the leg with SV.R15's conversion,
the text's own key and the service's predicate before a figure is called the unit's (section 12). Rules: a timed set
starts only at a 1-minute load below 50 and, from 00:53 UTC on, on the coordinator's word; a comparison of times is
two mirrored rounds with the load before and after each set; nothing is repeated for a better figure; the scripts
print counts, sizes, plan nodes and times, and nothing of a row.

| | What | Result | 1-minute load |
|---|---|---|---|
| M1 | The finding's smallest reproduction (430 synthetic rows of 768 dimensions, 330 of one vector) in today's form and in the form `text`, each asked for 4,000 rows at the shared vector; 20 builds at each of `hnsw.ef_search` 200 and 1,000 (`m1-output.txt`) | Today's form returned the group's 330 rows alone in 31 of 40 builds. **The form `text`, every piece of one owner, returned all 430 in 40 of 40**, by the plan Limit, Nested Loop, Index Scan of the vector index, Sort, Nested Loop. With the 330 pieces of 330 owners, so 330 entries of one value, it returned 330 alone in 30 of 40: what section 11 says is not solved. (The first version's run, 2026-12-05, the key without the owner: 430 in 40 of 40, today's 330 in 36.) | 42.9 before, 37.8 after (01:22); nothing timed |
| M2 | The stand-in of SV.R10's statement (above) against today's on the sample: plans, windows, times | **Plans:** all 4,018 timed statements of the stand-in, and its generic plan in one `EXPLAIN`, are 4a's ordered scan, chosen unasked: Limit, Nested Loop, Index Scan of the texts' index, Sort, Nested Loop (the references by owner and key, the chunk by its id, the predicate's probe). **Windows:** with every session visible (1,435 queries) today's form is short for one query, 330 rows where 1,000 qualify (that it is the query that got 414 rows at the benchmark's build of the index was not compared), and the stand-in for none: **there that query returned 1,000**. With half the sessions visible (every fifth query, 287) neither is short; with a fiftieth (32,645 visible pieces) today's is short for 6 queries (941 to 998 rows) and the form `text` for 7 (930 to 978), 4 of them the same: the scan's budget, which SV.R12's second pass is for. **Against exact search** (`sample/m2-reference.json`; every session visible): of a query's exact ten nearest pieces (ties counted) a form's ten nearest hold 9.51 on average in today's form and 9.58 in the form `text`; all ten for 1,083 and 1,115 queries; none for 8 and 2. Every miss is the window's (the index's): where a window holds ten, the ten nearest do, in both forms. The two forms' ten nearest are the same pieces for 1,050 queries. **Times** (one client; the execution times of `EXPLAIN ANALYZE`; a set's total for today's form and for the stand-in, and their ratio, which is of a round's totals and not of a query or of the service): all visible 77.2 s and 94.7 s (1.23), mirrored 83.0 s and 90.2 s (1.09); half 25.7 and 28.5 (1.11), mirrored 25.9 and 32.1 (1.24); a fiftieth 105.9 and 326.4 (3.08), mirrored 116.0 and 314.6 (2.71). A statement's median: 54 and 57 ms against 66 and 63; 85 and 86 against 96 and 106; 365 and 401 against 1,137 and 1,095. Buffers read from memory, `text` over today's: 1.17, 1.27, 2.80. **An option, not specified** (`forms-option.sql`, `sample/m2-text5.json`; section 11): the reference's index carries its piece's session, so that the predicate is decided before the search row is read. Against today's form, 287 queries a set: a fiftieth visible 100.5 s and 206.5 s (2.06), mirrored 107.5 and 258.1 (2.40); half 27.3 and 32.8 (1.20), mirrored 25.4 and 32.5 (1.28); a statement's median at a fiftieth 714 and 888 ms; buffers 1.77 at a fiftieth and 1.15 at half; the same counts of rows in its windows as the stand-in's (their pieces were not compared). | 22 to 29 at the start of each set of round 1 (00:38 to 00:49 UTC), 23 to 42 of round 2 (00:49 to 01:00; its last three sets began after the coordinator's word of 00:52 that a verification loads the host, as sets of a measurement under way); each set's own in `sample/m2.json`. The option's sets (02:02 to 02:17 UTC): 39.9, 47.5, 41.4, 31.6 at the start of round 1's, 26.7, 21.6, 20.5, 35.2 of round 2's; the first ended at 63.0, the last at 44.7 |
| M3 | The text with the most pieces as the query, with none, one and all of its sessions visible | The text is in 3,137 pieces of 987 sessions; the visible pieces are 1,279,944 (none of its own), 1,280,265 (one of its own) and all 1,858,117. **Every window is full, 1,000 rows, in both forms**, by the ordered plans of M2. A statement's median of five runs, today's and `text` (and `text` over today's), round 1 and its mirror: none visible 47.7 and 57.1 ms (1.20), 47.8 and 72.1 (1.51); one visible 50.3 and 58.0 (1.15), 56.9 and 78.1 (1.37); all visible 47.6 and 48.4 (1.02), 47.3 and 64.6 (1.37). Buffers read from memory, today's and `text`: 23,433 and 50,793; 23,430 and 50,794; 19,841 and 37,783. The differences are of the whole leg in this test (27,360 buffers and 9 to 24 ms more than today's with none visible), not the cost of rejecting the 3,137 pieces taken alone; where all pass, the plan sorts the entry's pieces and the window is 1,000 of them. | 44.1 before and 44.2 after: the twelve sets ran in four seconds (01:55:25 to 01:55:29 UTC), after the script had waited a minute at 59.8; each set's in `sample/m3.json` |
| M4 | Entries of equal index values; entries near one another (an entry is a distinct stored vector: the head's b) | No two have one index value (the unit vector as 2-byte floats). Through the index, so of approximate neighbours, of an entry's 64 nearest others: in a sample of 18,702 entries (1.17 %), 101 have another within a cosine distance of 1e-4, 187 within 1e-3 and 1,283 within 1e-2; **4 have 32 or more within 1e-3 and 112 within 1e-2**, none within 1e-4. Of the 61 entries in 101 pieces or more, 34 have another within 1e-2 and none has 32 (at most 11). Exactly, by a scan of every entry, for the 19 in 321 pieces or more: 14 have another within 1e-2, at most 5. These count near neighbours of the sampled keys; no group was seen closed in a graph. | 32 before, 39 after (01:05 to 01:08); nothing timed |
| M5 | The write path: what several sessions do (C1 to C12); a writer's batches; erasing units | **Several sessions** (`sample/m5-concurrency.txt`, on scratch tables): C1 a second insertion of an uncommitted key of the same owner waits and inserts nothing; the same text of another owner, inserted after that waiter had returned and so not beside the uncommitted row, is a row of its own; C2 two transactions of one owner that each insert two keys by two statements deadlock with the keys in opposite orders and both commit with one order; C3 the review's three transactions end `deadlock detected` on the first version's statements, and on SV.R29's lock all commit: the unit, asked at 1 s behind a batch that holds 3 s, is granted at 3.030 s, and a batch that asked at 2 s at 3.033 s, after the unit; C4 a fixture's unit that waits at most 1 s gives up (`55P03`) and the batch behind it goes on (no pass ran); C5 a reference written without the lock while a unit erases is refused by the foreign key; C6, C7 at REPEATABLE READ the unit fails on the foreign key and the batch on a serialization error, at READ COMMITTED both are right; C8 a row trigger and a statement trigger both see a cascade's three rows; C9 a reference's insertion leaves the vector row's version; C10 a column added with a default writes no row; C11 the guarded `DROP NOT NULL` beside an open read: a first application ends `55P03`, a repeated one does not wait; C12 the 2-byte type takes 65,519 (as 65,504) and refuses 65,520. **A writer's batches and the erasing units** (one client; full pages in the write-ahead log, just after a checkpoint; no `fsync`; `sample/m5.json`). A batch of 478 or 479 new texts, as SV.R6 writes it and as one insertion into today's stand-in, the order mirrored from batch to batch: 2.97 s against 2.43 s (1.22), 3.04 against 2.50 (1.22), 3.03 against 2.62 (1.16). A batch of 465 texts that the tables hold: 0.034 and 0.033 s against 1.13 and 1.47 s. It stores no vector, so what a batch of new texts takes is the storing of its vectors with their entries of the index. A cascade with its queue rows: 1,435 pieces 18 ms; 930 pieces 13 ms; 1,175 pieces of 980 texts spread over the table 186 ms. Erasing units, each the lock and one statement: 1,000 queue rows with 997 vectors erased on 275 pages, 64 ms and 0.12 MB of WAL; 435 rows, 434 erased, 32 ms; 930 rows whose vectors keep a reference, none erased, 44 ms; of the texts spread over the table 1,000 rows with 831 erased on 831 pages, 75 ms and 11.0 MB of WAL with 1,551 full pages; 175 rows, 149 erased, 21 ms and 1.9 MB. | 32 before, 33 after the sessions (01:12 to 01:13); the timed part 42.2 before, 43.8 after (02:17:40 to 02:18:01), each batch's between 39.5 and 48.7 |
| M6 | Sizes | The sample, at 768 dimensions: the vector table 3.06 GiB (2,048 bytes a row: with an owner's id of 36 characters four rows fill a page; with one of at most 22 bytes five would, 1.64 kB a row, computed), its primary key 0.14 GiB, its vector index 3.06 GiB (today's, over the rows: 3.08 GiB); the references 0.19 GiB with 0.19 GiB of two indexes: **6.63 GiB**. Today's form holds 7.09 GiB of vectors out of line in a table of the rows (the stand-in has one such table, production two), and its index, 3.08 GiB, apart. At a prefix of 256 dimensions: 0.94, 0.14 and 1.24 GiB, with the references **2.70 GiB**. Scaled to the archive's 5,937,951 search rows at the sample's share of distinct vectors, with an owner's id of 36 characters (computed, not a measured size of the archive): **21.2 GiB at 768 dimensions and 8.6 GiB at 256**. The builds (4 workers, 16 GB): today's index over 1,858,117 rows 272 s, the texts' over 1,602,580 rows 300 s | 36 to 54 during the builds (00:15 to 00:26); 41 before, 32 after the sizes |
| M7 | Score differences of neighbouring hits among the ten nearest, exactly; what another stored vector of a hit's text would do | 12,915 neighbouring pairs among the ten nearest of 1,435 queries (the benchmark's reference; a score is 1 less the cosine distance). 1,794 are of one stored vector (difference 0). Of the 11,121 of two vectors: **median 0.0015**, a tenth below 0.0002, a quarter below 0.0006, three quarters below 0.0036 (of all 12,915: median 0.0011); 88 % are below 0.0069 and 96 % below 0.0145, the median and the greatest of the geometric bound of what two vectors of one text can differ by [A], which is a bound and no measured change. **The stand-in's count** [X M7]: 83 of the 14,350 hits have another entry, the nearest stored vector under another key, within a cosine distance of 1.2e-4; their scores from the two differ by a median of 0.00025 (greatest 0.0009), and that vector would change the order of a hit and its neighbour under another key for 22 hits, in 12 queries. Under the stand-in's keys (the head's b) that other entry is, for most of the 83, the other stored vector of the hit's own text, and the 22 count a neighbour that is the same text under its other vector [A]. **On the texts themselves** [A, `same-text-scores-chronicle-sample.json`: the coordinator's measurement]: **78 of 14,350 hits** are of a text with another distinct stored vector (26 queries); the hit's score with that vector differs from its own by a **median of 0.000247** (90th percentile 0.00065, greatest 0.00088); it would change the hit's order with the hit just above or below it, of another text, for **8 hits, in 5 queries**. With the vector of the text's first row as the one stored (the sample's rows are in the order of sessions and pieces, which stands for the order of commits), 35 hits have another vector of their own, and the order with a neighbour of another text changes for **4 hits, in 4 queries**. Among the fifty nearest: 498 of 71,750 hits, median 0.000213, greatest 0.00094; 92 hits in 45 queries; with the first row's vector 45 hits in 43 queries. The order among the pieces of one text is not in these counts (P1). | 41 (01:08); nothing timed. The direct counts are of 2026-12-06 02:48 UTC, at a load of 25 [A] |

What they do not show: SV.R15's conversion and a text's own key (the head's a and b); the service's own predicate (the
stand-in's is one probe of a table of visible sessions for each piece); rows as wide as `ch_search_chunks` (the
stand-in's have three columns); an archive three times the sample; more than one owner or client; production's
write-ahead settings (the cluster ran without `fsync`). The host is shared: a ratio of two sets carries its load.

## 10. Tests

No test was written or run for this document. A case that needs PostgreSQL executes there and is never skipped.
New suites: `TextVectorTablesTest`, `TextVectorPublicationTest`, `TextVectorSearchTest`, `TextVectorErasureTest`
and `TextFormStartTest` (PostgreSQL); new cases of `SearchIndexContract`, `ArchiveIndexContract` and
`StorageMaintenanceContract` on both stores. The suites of SV.R26 run on both forms.

### 10.1 The negative cases, first

| | What must not happen | Suite |
|---|---|---|
| N1 | A piece of a session published under another space, of a text that a session of the configured space also has, is in a window, a ranking, a count or a `total` (both spaces `text`; and one `piece`, one `text`). Its fixture also plants a search row of another space's profile with a reference to a valid key of the configured space's table. | `TextVectorSearchTest`; U7's `EmbeddingSpaceSearchContract` |
| N2 | Of one text in a session the reader may see and in one it may not (of one owner, and of two), the second's piece is returned or counted: one hit, `total` 1, `ann_rows` 1; the same with the reader's filter and with a scope. | `SearchIndexContract` |
| N3 | A staged piece, which has a reference and no search row, is in a window. | `TextVectorSearchTest` |
| N4 | A vector to which a reference exists is erased: a text in two sessions of one owner, one purged, then a pass; and a text whose last piece is purged and which the same owner publishes again before the pass: its vector stays, and the new piece is ranked by it (SV.R20). | `StorageMaintenanceContract` |
| N5 | An erasing unit erases a vector that a batch in flight has stored and not yet referred to, or outwaits its bound: beside a batch held between SV.R6's statements 4 and 5 a unit gives up within `vectorLockWait`, having erased nothing and left the owner's keys queued; the batch commits; the next pass erases none of its vectors. | `TextVectorErasureTest` |
| N6 | A vector row is updated, by any statement of the suites. | `TextVectorTablesTest` |
| N7 | A `piece` space gains a table, a reference or a row without a vector; or a statement run for it differs from the one the last build before the unit runs (the recorded statements of the legs, the counts, P2, P3 and E2's units, compared as texts on the same inputs). | `TextFormStartTest`; the second classes of SV.R26 |
| N8 | The window of a query at a text with 330 pieces among 100 others is short of 430 (M1 as a case, asked for the index as M1 asks). | `TextVectorSearchTest` |
| N9 | The migration writes a row of `ch_chunks` or `ch_search_chunks`, or gives either an index. | `TextFormStartTest` |
| N10 | A start under an unchanged identity on a database of the release before registers a `text` space or creates a table. | `TextFormStartTest` |
| N11 | A repeated application of the unit's migration asks for a lock of `ch_search_chunks`, `ch_embedding_spaces` or `ch_sources`: its text alone, beside open reads of the three, ends within a lock timeout of 250 ms. The case is of the migration's DDL; what the rest of a start locks is [V] 2.4's. | `TextFormStartTest` |
| N12 | A vector whose 2-byte form is all zero, or has a component that is not finite, is stored. | `TextVectorPublicationTest` |
| N13 | The erasure removes a vector of a publication stopped between P2 and P3, or between two batches of P2. | `TextVectorErasureTest` |
| N14 | A reference goes without its key being queued under its space and owner (each way of SV.R18). | `TextVectorErasureTest` |
| N15 | A job on a `text` space makes another number of embedding requests, or sends other inputs, than on a `piece` space: the embedder's record of both is equal, for a job whose every text its owner has, for one whose texts are new, and for an append that writes pieces again. | `TextVectorPublicationTest`; `WindowReuseContract` |
| N16 | Two pieces of one text of one owner published with two vectors have two distances: both have the first's, and the same hits in the same order on the memory model and on PostgreSQL. | `SearchIndexContract` |
| N17 | **A piece is ranked by a vector from another owner's request** (the review's second finding): owner 1 publishes a text privately with the accepted vector [1,0,…], owner 2 the same text with [0,1,…]; a search by owner 2 under a scope of its session with the query [1,0,…] must score its piece 0, not 1, with two vector rows stored; the same after owner 1's purge and before the pass, and after it. The scoped search ranks exactly and does not run SV.R10's lateral (`Search.scala:531-533`), so the same search is also made without the scope, through the index: its piece once, scored 0. | `SearchIndexContract`, both stores |
| N18 | An owner's purge, publication or erasure depends on another owner's rows: after owner 1's purge and one pass, owner 1's vector of a text both hold is gone and owner 2's is there; owner 2's batch of a text that owner 1's open transaction has just inserted commits within a lock timeout of 250 ms; a unit for owner 1 beside a held batch of owner 2 is granted at once. | `TextVectorErasureTest`; `StorageMaintenanceContract` |
| N19 | **Two batches and an erasure wait in a cycle** (the review's first finding): keys A < B of one owner, A stored and not referred to; batch 1 runs to its vectors' insertion and is held; a unit asks; batch 2 asks; batch 1 is released: all three must commit, the unit before batch 2, with nothing failed. The fixture's copy of the first version's statements, run in the same order, ends `deadlock detected` [X M5 C3]. | `TextVectorPublicationTest` |
| N20 | *Removed after the last check* (section 16); the number is not used again. | |
| N21 | A query's vector that today's check admits reaches the database outside the 2-byte type's range, or is refused: one with a component of 100,000 must be answered as the unit vector of its direction is. | `SearchIndexContract`, `ArchiveIndexContract`, both stores |

### 10.2 What the suites need

The helper `TextVectorInvariant.broken` (SV.R5), asserted 0 after every case on a `text` space, with a case that
plants each kind of break and asserts that it is counted. The fixture `PostgresAdapter.piece` (SV.R26). The adapters'
read of the stored vectors (SV.R24). Holds, in the test adapter and not in the production path: of a publication after
a named statement of SV.R6; of a unit before its lock (E6) and after it; a trigger that holds an insertion into a
vector table after its first row. The loop of `EpochMaintenance.resource` with the test's `sleep` (SV.R20).

## 11. Not part of the unit

| What | What is true of it |
|---|---|
| **Saving embedding calls** | Not asking the service for a text that its owner already has would need a lookup by the owner's key in phase W, a part that holds the vectors it read as well as those it embedded, and measurements that count calls made. With the owner in the key such a lookup tells an owner nothing of another owner. It is still not built (ruling 6): the sample's repeats are 14.0 % of its pieces and 14.9 % of its characters [A], and **this unit embeds them all.** |
| **A text that many owners hold** | Each owner that has a text has an entry for it, of equal or nearly equal value, so Q469's defect can return for a text that many owners hold: with one text of 330 owners the smallest reproduction is short in 30 of 40 builds [X M1]. That is one reproduction, in which the reader saw every owner's piece: it gives no number of owners below which the defect cannot occur (the finding's figure for rows of one vector is about 320). On the team's database one owner holds everything [M 41]. Not solved (P9). |
| **Nearly equal vectors of different texts** | A group of 33 or more texts whose vectors are nearest to one another could close in the graph as 321 rows of one vector do today (inferred in the finding; no graph was read). On the sample entries with that many near neighbours exist [X M4: counts of approximate neighbours, for sampled keys]: no two entries have one index value, but of 18,702 sampled 187 have another within a cosine distance of 1e-3 and 4 have 32 or more (within 1e-2: 1,283 and 112). Whether any group is closed in the graph was not read. What the index misses was measured on the stand-in [X M2]: with every session visible the window lacked at least one of a query's exact ten nearest pieces for 320 of 1,435 queries there and for 352 in today's form, and all ten for 2 and for 8. Not solved; these are counts of a whole set and promise nothing of one query. |
| **One text's share of a window; the refusal's text** | A text that many visible pieces have fills a window with them, as an exact ranking ranks its equal rows first today; no bound is added. The refusal of a leg that stays short still says "retry later" (`SemanticLeg.scala:27-28`), which is no remedy where a group has closed. |
| The remedies for a slow lateral (P8) | The outline names two (the reader's corpus hashed once a statement in Search's leg; the tie order in the references' index); neither was measured. A third was [X M2]: the reference's index carries its piece's session, so that the stand-in's predicate is decided before the search row is read. By the rounds' totals, with a fiftieth of the sessions visible it then took 2.06 and 2.40 times today's, where the stand-in of SV.R10's statement took 3.08 and 2.71; with half, 1.20 and 1.28 (1.11 and 1.24). So about a third of the added time went, a rough figure across sets under different loads, and the rest stayed; that the service's answers are the same with it was not measured. It is not specified: the service's predicate reads the search row's session, generation, revision, place and profile (`Search.scala:396`, `GenerationRows.scala:60-61`, `IndexProfiles.scala:99`), and a reference that carried them would have to be kept equal to the row and to tell a staged piece, which has no search row, from a served one. |
| **Reclaiming the tables of a left `text` space** | The tables and the index of a left `text` space stay, emptied as its sessions are replaced (SV.R22). The unit that drops them must solve two sequences. (1) A drop that holds the space's row and asks for `ch_chunks`, as dropping the reference table's foreign key does, while a start that returns to the space holds `ch_chunks` from `migrations/001.sql:16` and asks for the row: the reviewer observed `deadlock detected` on synthetic tables. (2) A retirement of SV.R16 still queued for a generation of the space, whose statement names the reference table: a retirement's row goes only by a later unit than the one that took the generation's last chunks (`PassageStorage.scala:505-506`, `:522-529`); inferred from the statements, not run. Nothing needs the drop before a second change of the model: the first change leaves a `piece` space. |
| Also not | A comparison of a later call's vector with the one the owner's text has (2.5). The conversion of a `piece` space, which Q439 excludes. Two forms inside one space (P6). The guards G1 and G2 of section 15, each a change of the release before this unit. Moving a session to another owner (SV.R28). The shared index of Haystack and Manure, a later unit by Q469. Chronicle's ClickHouse storage (SV.R24). Any change of a budget, of `SemanticLeg`, or of what a `piece` space does. |

## 12. Not established

| What | Why it is open |
|---|---|
| The plan, the answers and the times of SV.R10's statement in the service | The measurements' form `text` is a stand-in: it casts the query's vector directly and keys a text by its stored vector's digest (section 9); its rows have three columns and its predicate is one probe; the sample is a third of the archive's sessions, and every row is of one owner. **The building unit's rehearsal measures the leg with SV.R15's conversion, the text's own key and the service's predicate before a figure is called the unit's.** The repeats' share in the whole archive was not counted. |
| The length of an owner's id on the team's database | Above 22 bytes a vector row of 768 dimensions takes a quarter of a page, not a fifth (M6). No decision depends on it (P10). |
| What the embedding service does with an input above its `maxInputTokens` | Chronicle sends at most 2,048 bytes and a prefix and asks for no cut. A service that cut silently would give two texts one vector under two keys. |
| How many existing cases publish one text with two vectors and assert both distances | SV.R9 changes them; they were not counted. |
| What a vacuum of a vector table's graph costs; how many server processes the team's deployment runs, and whether its passes fail | [U7] 6.7 saw minutes for 10,000 dead entries. The service's module starts one `serve` (SV.R29, 5); the team's deployment was not read for a standby beside it, nor for its passes. |
| **How long a batch of new texts holds its owner's lock on the archive** | M5's 2.97 to 3.04 s are one client's, on the sample (a third of the archive's entries), without `fsync`, on a shared host. With several writers and a disk that is synced it was not measured, and it decides whether an erasing unit is granted the lock at each request (SV.R29, 6: the wait is 5 s). The building unit's rehearsal times it. |
| SV.R23's table; the fairness of SV.R29's lock | The table is read, not run, and of a build that does not exist yet. The lock's order of grants is shown on PostgreSQL 18.7 for one queued unit (C3), for a fixture's wait of 1 s (C4) and by the reviewer's staged queue of two units; its lock manager's source was not read. |

## 13. The sentences of other documents that this specification changes

For the coordinator to amend ([U7], [V]) and the building unit to write (`CONTRACT.md`, SV.R27). Lines: the base's.

| Where | Today | Becomes |
|---|---|---|
| [U7] 0, `:107-110` | "Where two spaces have the same dimensions they share one vector index today … one for each dimension stays" | adds: a space of the form `text` (unit SV) has a vector index of its own, and a leg through it compares no vector of another space; one index for each dimension is of `piece` spaces |
| [U7] 3.2 | the one-way step | adds: once a `text` space is registered no release before unit SV is started (SV.R23), with the guard the owner chose; a left `text` space's emptied tables and index stay (SV.R22) |
| [U7] 3.5, U7.R7, `:689-706` | "In place of the unconditional statement the start reads the index's state …" | begins "For a configured space of the form `piece`"; adds: for one of the form `text` the start asks for no index over `ch_search_chunks` and creates the space's tables (SV.R21) |
| [U7] 3.5, `:723-725` | "… the operator builds the index while the process of the earlier identity still serves" | holds for a return to a `piece` space whose index was dropped; a change to a new space, which is `text`, needs no build |
| [U7] U7.R16, `:1387-1388` | "it writes every piece … with a vector that this run embedded, validated to the configured dimensions" | "… with a reference to its owner's vector of its text in the space: the one this run embedded and stored, or the one the owner had (SV.R6); the run embeds and validates as today (SV.R7)" |
| [U7] U7.R17, `:1408-1413` | "the search rows are deleted and the chunks' vectors set to NULL"; "What it loses: its search rows, their word lists, its vectors" | adds: of a `text` space the references in place of the vectors (SV.R16); an owner's vector of a text goes by the next pass that reaches it once no piece refers to it (SV.R20) |
| [U7] U7.R21, `:1583-1586` | "the row's vector has the configured dimensions, and the row's profile is a registered profile of the configured space" | adds: for a `text` space the first restriction is the configured space's own vector table, reached through the piece's reference (SV.R14) |
| [U7] 6.4, `:1593-1603` | "*What is not guaranteed: that no vector of another space is compared.*" | is said of `piece` spaces; a leg of a `text` space scans the index of its own space's table and compares none; an entry there is an owner's text |
| [U7] 6.7, `:1702`; O7, `:2408-2415` | "the coordinator decided that D stays"; "… two later spaces of equal dimensions, both stored so, share one again" | D stays for `piece` spaces; every space adopted from unit SV on has an index of its own and no two spaces share one (the ruling 4 on unit SV's outline) |
| [U7] 7.2, `:1761-1764` | "… publishes a new root under the earlier profile" | adds: in that space's own form; a space registered before unit SV is written with 4-byte vectors in rows again (SV.R22; section 15, P6) |
| [U7] 8.1, `:1829` | "a row of `ch_search_chunks` with an insertion into the vector index …" | adds: in a `text` space the insertion into the vector index is of a text new to its owner only, in P2's transaction, and each piece has a reference row |
| [U7] 8.4, `:1888-1891` | "their vectors" (twice), "the vector index of the new rows" | for a `text` space: the vectors once for each owner's text, their index and the references; measured on the sample and scaled to the archive (unit SV's M6): 8.6 GiB at 256 dimensions, 21.2 GiB at 768, with an owner's id of 36 characters |
| [U7] 8.5, `:1934`; U7.R28, `:2008-2013` | "The vector index of the new dimensions is built concurrently (U7.R7) … A start refuses without it"; "For a change between two spaces of the same dimensions: …" | the first is of a return to a `piece` space only; the second paragraph goes, and the operations text has what SV.R27 lists |
| [U7] U7.R28, `:2002`; 8.5, `:1932`; 12, `:2603` | "the unit that stores a new space's vectors as 2-byte floats has landed" | names unit SV and its specification |
| [U7] U7.R29, `:2095-2114`; O5, column (b) | "… by column (b) of O5's table as it stands" and its four points (a second column in both tables; `StoredVector` by the space; the statements; E2's statements) | unit SV's specification replaces them: the form is of the space; a `text` space's vectors are rows of a table of its own, one for each distinct text of an owner; the two tables gain no column; E2's units delete a reference (SV.R16) |
| [V] E2.R2, `:967-970` | "NULL means: this piece has no search row and no vector"; "`ch_search_chunks.embedding` stays `NOT NULL`" | is of a `piece` space; a piece of a `text` space has NULL in both rows from its first write, and the column is nullable from unit SV's migration on (SV.R5) |
| [V] E2.R3, `:972-978` | the invariant I1 | adds: in a `text` space I1 reads "has a reference" (SV.R5) |
| [V] E2.R4, `:989-995` | "when a selected piece has no vector" | "…, or in a `text` space no reference" (SV.R8) |
| [V] E2.R5, `:1012` | "Nothing in `Search.scala`, `ArchiveIndex.scala` or the shared `CandidateSql` changes." | adds: by E2; unit SV changes them for `text` spaces (SV.R10 to SV.R15) |
| [V] E2.R6, E2.R7, `:1118-1122`, `:1183` | the chunks "that still have a vector or a search row"; "sets … to NULL" | adds: in a `text` space a reference or a search row, and the reference is deleted (SV.R16) |
| `CONTRACT.md:188` | "Both modes exactly rerank retained candidates using their original full-precision PostgreSQL vector cosine distances" | "… using the cosine distances of their stored vectors: 4-byte floats in a space of the form `piece`; 2-byte floats in one of the form `text`, where an owner's pieces of one text have one vector and one distance and the query's vector is scaled to unit length and rounded to 2-byte floats" |
| `CONTRACT.md:190` | "Current Hybrid recomputes lexical and full-vector ranks over the candidate union" | "… lexical and stored-vector ranks …" (the stored vector as the line above says) |
| `CONTRACT.md:192` | "ranked exactly by full-precision distance when the visible set holds at most20000 chunks" | "ranked exactly by the distance to the stored vectors when …" |
| `CONTRACT.md:192` | "every rejected index entry spends that budget"; "Full vectors remain `vector`; HNSW uses normalized `halfvec(dimensions)` expression indexing" | adds: an entry is a search row in a `piece` space and an owner's text in a `text` space, also one that no piece refers to any more and that is not yet erased or vacuumed; "In a `piece` space full vectors are `vector` and HNSW indexes their normalized `halfvec(dimensions)`; in a `text` space an owner's text has one stored vector, as `halfvec(dimensions)`, and HNSW indexes those" |
| `CONTRACT.md:342` | "their nearest original full-vector cosine distance" | "their nearest stored-vector cosine distance" |
| `CONTRACT.md:66` | "… deleted by the server's background upkeep within one pass (60 s)." | adds, if the owner decides P3 so: "The vectors of a purged source's texts that no other piece of its owner has are erased by the next pass of the same upkeep that reaches them, unless the owner has published the text again by then, which keeps its vector for the new piece. While no piece of the owner has the text, no read returns its vector." No time is added: SV.R20 |

## 14. Single mutations, for an independent run after the build

Each is one change of the built code; the named case must fail, and no other change is made with it. The unit
erases production data: E1 to E13 are one for each part of the erasing unit and of the pass that runs it, T1 to
T5 one for each of the trigger and the queue.

| | The change | The case that fails |
|---|---|---|
| E1 | the unit deletes the vector rows of its keys without the test for a reference | N4 |
| E2 | that test reads the reference table of another `text` space | N4 with two `text` spaces, the text referred to in one |
| E3 | the test for a reference, or the deletion, is by the text's key without the owner | N18 (owner 2's vector goes, or the foreign key fails the unit) |
| E4 | the unit does not take the owner's lock | N5: it erases the held batch's vectors, and the batch's references are then refused |
| E5 | the unit takes the lock shared, or after its statement | N5; N19 |
| E6 | (a) the unit's transaction is REPEATABLE READ; (b) also its check of the level is dropped | (a) SV.R20's first case: every unit refuses itself `internal` before its lock, and nothing is erased. (b) SV.R19, "… of another isolation level is refused"; and, for the stale snapshot's own failure, a case in which the fixture runs a statement on the unit's connection and holds the unit before its lock while a batch writes a reference to a queued vector and commits: the unit must keep the vector and commit, where the mutant fails on the foreign key and erases nothing [X M5 C6, which arranged it so]. The cases tell the refusal `internal` from that foreign-key failure |
| E7 | the unit waits for the lock by the deployment's lock timeout, not `vectorLockWait` | N5, "within `vectorLockWait`" |
| E8 | a lock wait that runs out fails the pass instead of passing the owner over | SV.R20, "an owner passed over in one pass is erased in the next" (the pass's later steps must have run) |
| E9 | the queue rows are taken for the space, not for the owner | SV.R19, "of two owners' queue rows a unit takes its owner's alone" |
| E10 | the queue rows of a key found referred to are left | N4, continued: the queue is empty after the pass |
| E11 | the unit's deletions are two transactions | SV.R19, "a unit made to fail after its deletions leaves the queue and the vectors as they were" |
| E12 | the pass ends after an owner's first unit | SV.R19, "a pass of 2,500 queued keys … in three units" |
| E13 | `deletePurged` does not run the erasure; `retire` alone does | SV.R20, "a pass whose `tune` fails has erased what a purge left" |
| E14 | *Removed after the last check* (section 16); the number is not used again | |
| T1 | the trigger is a statement trigger without a transition table | N14 (a purge's cascade) |
| T2 | the function queues under another space's id or another owner, or under none | N14; SV.R20's purge |
| T3 | a start creates the trigger for the first `text` space only | N14 on a second `text` space |
| T4 | the queue has a unique key and the function inserts `ON CONFLICT DO NOTHING` | SV.R18, "two transactions that remove references of one text at once both commit, neither waiting" |
| T5 | the function queues nothing while another reference to the key exists | the same case, continued: after both commits and a pass the owner's vector of the text is gone |
| R1 | E2's unit deletes the search rows of a `text` generation and leaves the references | `TextVectorInvariant.broken` in `VectorRetentionTest` |
| R2 | E2's unit deletes the reference of a chunk that E2.R18's rule keeps | the cases of [V E2.R18] on a `text` space |
| R3 | E2's unit takes the form of the configured space, not of the generation's | SV.R16, "while the configured space is `text`, a generation of a `piece` space is retired as a `piece` one, and the reverse" |
| W1 | SV.R6's statement 4 is `ON CONFLICT DO UPDATE` | N6, N16 |
| W2 | the batch's keys are inserted in the order of its pieces | SV.R6, "… in opposite orders of their pieces both commit" |
| W3 | the batch does not take the owner's lock, or takes it after its vectors | N5, N19; SV.R29, "every transaction … has taken the owner's lock shared before" |
| W4 | a piece written again gets its reference by its text's key, not from its parent's chunk | SV.R8, the cases of [V E2.R4] "while another piece of the owner has the same text" |
| W5 | a text's vector is that of the batch's last piece of the text | SV.R6, "a batch whose two pieces of one text were accepted with two vectors stores the first piece's" |
| W6 | the key is of the prefix and the text; or of the text with its summary; or its first 16 bytes | SV.R3's two cases; `TextVectorTablesTest`, the table's check of the key's length |
| W7 | P2 also writes the vector into `ch_chunks.embedding` | `TextVectorInvariant.broken` (I1T, 3) |
| W8 | phase W asks the service for no text that the owner has | N15 |
| W9 | the code's check of a 2-byte vector that is all zero or out of range is dropped (the table's stays) | SV.R4, "… fail the job at its publication stage as a vector of other dimensions does" |
| W10 | a vector row or a reference is written under another owner than the claim's, or the vector is found by the text's key alone | N17; `TextVectorInvariant.broken` |
| W11 | the migration does not create the trigger on `ch_sources` | SV.R28, "an update of `ch_sources.owner` is refused" |
| S1 | the leg has no test of the search row's profile | N1, by its planted row (in an archive that keeps I1T the space's own reference table keeps such a row out, and the mutant would pass) |
| S2 | the predicate stands above the limit, outside the lateral | N2 (`ann_rows` counts a piece the reader may not see) |
| S3 | the limit counts texts, or stands inside the lateral | SV.R10, "a text with 1,200 visible pieces …" |
| S4 | the lateral has no `ORDER BY` | the same case ("its first 1,000 by the tie order") |
| S5 | the lateral reads the reference table of another `text` space, or joins by the text's key without the owner | N1, both spaces `text`; N17, by its search through the index (its scoped search ranks exactly and never runs the lateral) |
| S6 | the count keeps the test of the row's dimension, or counts only rows with a reference | SV.R12, "a visible search row whose reference a fixture removed … is refused" |
| S7 | the exact pass or the scope's ranking reads the row's vector | the scope's and the small set's cases of `SearchIndexContract` on a `text` space |
| S8 | the query's vector is cast without the scaling to unit length | N21 |
| S9 | the Archive's operand ranks by a distance that is not computed from the stored row | SV.R10, "an operand's relevance is the distance to the stored vector" |
| L1 | the migration's default is `'text'` | N7, N10 |
| L2 | the registration updates the form of a row that exists | SV.R1, "no start changes a form" |
| L3 | U7.R7's gate is asked for a `text` space | SV.R21, "a start under a `text` space on a search table above the bound is not refused" |
| L4 | the start creates SV.R2's tables for a `piece` space | N7 |
| L5 | the form is taken from the release or the configuration, not from the space's row | SV.R22's return, both orders |
| L6 | an `ALTER` or the trigger of the migration is not guarded by the catalogue | N11 |
| L7, L8 | *Removed after the last check* (section 16); the numbers are not used again | |
| D1 | the memory model keeps each piece's own vector | N16 on the memory model |
| D2 | the memory model drops a text's vector at a purge although another piece of its owner has the text | N4 on the memory model |
| D3 | the memory model holds one vector for a text of a space, whoever owns it | N17 on the memory model |

## 15. Put to the owner

Each point where what a caller, an operator or an owner observes changes. P1, P2 and P4 are decided and are here
for the record, with what the review made them say; P3, P5, P6 and P8 were put to the owner, each with its options
and a recommendation, and P9 as inbox Q480: **the owner decided all five on 2026-12-06 (Q480, Q481), each as
recommended; section 17's A6 to A8 have the answers**; P7 and P10 to P12 are for information.

**P1. The window, a fixed order among a text's pieces, and one score for an owner's pieces of a text.** *Decided by
the owner (Q469; Q475, whose second sentence P9 asks about).* Of the window, what was observed and no general promise:
with every piece of one owner the smallest reproduction returned its whole window in 40 of 40 builds [X M1], and on
the stand-in of M2 (section 9), with every session visible, the one query of 1,435 that gets 330 rows today got 1,000.
An owner's pieces of one text have one score, from the first vector that a request of that owner stored for the text;
today each piece has its own request's vector. How often that can change the order of two hits, measured on the texts
themselves [A]: neighbouring hits of different vectors among a query's ten nearest differ in score by a median of
0.0015; 78 of 14,350 hits are of a text that has another stored vector, whose score differs from the hit's own by a
median of 0.000247 (greatest 0.00088), and which would change the hit's order with a neighbour of another text for 8
hits, in 5 of 1,435 queries (with the vector of the text's first row as the one stored: 4 hits in 4 queries). M7's
stand-in had counted 22 hits in 12 queries, neighbours that are the same text under its other vector among them [X
M7]. Among the pieces of one text the order of exact ties takes the place of each piece's own score, within one entry
and while the plan is the ordered one (SV.R10); that is not in these counts. Its costs: P8 to P12.

**P2. Rankings from 2-byte vectors.** *Decided by the owner (Q439).* In a `text` space every ranking is from the
stored 2-byte vectors and the query's vector as SV.R15 converts it. The benchmark compared exact rankings from
4-byte and 2-byte storage: the ten nearest differ as a set for 5 of 1,435 queries, by one piece each, and in
their order for 40 more (`benchmark-index-prefix.md`, section 7). Five sentences of `CONTRACT.md` change (`:188`,
`:190`, `:192` twice, `:342`; section 13).

**P3. A purged session's last vectors: by the next pass, not at the purge's commit.** *Decided by the owner as
recommended (Q481; section 17, A8).* Today a purge
removes a session's vectors at its commit, with its rows. In a `text` space a vector belongs to an owner's text,
and the vectors of the texts that only the purged session had are erased by the maintenance.

| | (a) By the next pass that reaches them; unreturned while no piece of the owner has the text (as specified; recommended) | (b) In the purge's own transaction |
|---|---|---|
| What is left after the commit | rows of the owner's id, a key and a vector, with no session and no count, which no statement returns while no reference names them (SV.R17); an entry of the index, which a scan can pass and which costs it budget until a vacuum. For how long: until the next pass that reaches the owner, is granted its lock and succeeds, and **no time is promised** (SV.R20). A pass begins 60 s after the one before it ended; it is put off by a failed step, by another process, and by a publication of the same owner in flight: where that owner's batches outlast the unit's wait at every request, **for as long as that lasts, without a bound in time or in passes** (SV.R29, 6). **If the same owner publishes the same text again before that pass, its vector is kept** and ranks the new piece: it is then the vector of a served piece, and the owner's own | nothing in the table; the index's entry until a vacuum, as today's deleted rows |
| What it costs | the sentence added to `CONTRACT.md:66` (section 13), which promises less than that line's "within one pass (60 s)" does for a purged source's stored content; and a publication's batch that arrives while erasing units of its owner wait is served after them (SV.R29, 5) | the purge takes its owner's lock exclusively: it waits for every batch that the same owner is publishing, and fails at its lock timeout where one outlasts it |

**P4. No embedding call is saved.** *The coordinator's ruling 6.* A job embeds as today, and the vector of a
text that its owner already has is discarded. The question that Q469 answered had named about 15 % fewer
characters embedded at a change as a benefit: **this unit does not give it** (section 11).

**P5. The one-way step, and what guards it.** *Decided by the owner: G2 (Q481; section 17, A6).* Once a start has
registered a `text` space, and so on a
new database from its first start, a release before this unit must not be started on the database. What it
would do depends on its guards and on the state of the change (SV.R23's table, read and not yet observed): it
is refused at its start (its index over the search rows invalid, at any size of the table, or missing on a table
above 1 GiB), or it starts and refuses semantic searches, or **answers them with no hit, or with only the pieces it
wrote itself, and no error**; and it writes 4-byte vectors that no reference names. Apart from that step: the first
start with this unit waits for open reads of three tables, up to its statement timeout (SV.R21).

| | (G0) The rule alone | (G1) A table of features that an earlier release refuses | (G2) An earlier release tests for a `text` space |
|---|---|---|---|
| What it is | No model change is performed by a release without this unit ([U7] U7.R28, precondition 5), and after the first `text` space is registered no earlier release is started; the operations text says both. The way back is the backup that U7's first retargeting start already requires; a new database has none. | A small unit landing with or before U7: a table of the features a release must know (for example `ch_required_features(feature)`), read by every start after its migrations; a start that finds a feature it does not have is refused `migration-required` and names it. This unit writes its feature in the transaction that registers the first `text` space, not in its migration. | The review's cheaper form of the same: the last release before this unit tests, under the start lock, whether the catalogue has `ch_embedding_spaces.vector_form` and, if so, whether a row says `text`; then it is refused `migration-required`. No table and no migration. |
| What it costs | nothing to build | one table and one check in U7's release, one refusal for the operations text | one check in U7's release, which names a column and a value of this later unit; the same refusal |
| What it leaves | a wrong start is silent in the cases SV.R23 marks, and its damage stays until a backup is restored | installing this unit stays reversible until the first `text` space; a wrong start of a release that has the check is refused before it serves; later one-way steps can use the table. Releases older than the check are not covered | as G1 for this step alone. The row of a left `text` space still says `text`, so such a release stays refused for good, which errs on the safe side |

Recommended: **G2**, if it can go into U7's release, which is not finished (SV.R23): it is the least that turns the
silent case into a refusal. G1 where the owner wants the same for later steps too. Otherwise G0 with the backup.

**P6. A return to a space registered before this unit.** *Decided by the owner as recommended (Q481; section 17,
A8).* [U7] 7.2 lets an operator return the service to
the earlier manifest; the sessions that the change had replaced are then embedded again.

| | (a) The space keeps its form (as specified; recommended) | (b) Two forms inside one space |
|---|---|---|
| What happens | those sessions are written with 4-byte vectors in rows, as that space's other rows are, and have the defect again. Against the letter of Q439's "vectors written from then on are 2-byte", for those rows | new rows of the old space would be `text` rows beside its `piece` rows |
| What it costs | nothing to build | every leg of that space ranks through two indexes and merges under one limit, every count and every retirement reads both forms, and the old rows keep the defect all the same |

**P7. Not solved** (section 11). Groups of nearly equal vectors of different texts can still close in the graph: on
the sample 4 of 18,702 sampled entries have 32 or more others within a cosine distance of 1e-3 (approximate
neighbours; none seen closed) [X M4], and in today's form as in the stand-in the window lacks one of a query's exact
ten nearest pieces for about a quarter of the queries [X M2]. A text that many visible pieces have fills a window with
them, as an exact ranking does today. The refusal of a leg that stays short still says "retry later". P9 has the text
that many owners hold.

| | The consequence | Its figure | What would remove it, and what is asked |
|---|---|---|---|
| P8 | **A search that sees a small share of the pieces near its query costs more than today's.** Each piece that fails the reader's predicate costs its reference's and its search row's probes first, where today's scan has the row at hand. A search under a narrow filter is such. | On the stand-in (section 9; its predicate is one probe), by a round's totals: **2.7 to 3.1 times today's time with a fiftieth of the sessions visible** (a statement's median 1.1 s against 0.4 s, the slowest 2.1 s), 1.09 to 1.24 times with all or half [X M2]. Ratios of totals, not of a query or of the service. | *Decided by the owner: (a) (Q481; section 17, A8).* The option measured beside it, on the stand-in too: the reference's index carries what the predicate reads of the piece, so that it is decided before the search row is read. With it the totals were **2.1 to 2.4 times today's at a fiftieth visible** and 1.20 to 1.28 times at half [X M2]: about a third of the added time goes, the rest stays. That the service's answers are the same with it was not measured; it is not specified, and in the service it is more than was measured (section 11). (a) The unit as specified, and the remedy decided when the building unit's rehearsal has timed the leg with SV.R15's conversion and the service's own predicate on the archive (section 12): recommended. (b) The option specified and built with the unit. |
| P9 | **All owners' entries are in the space's one index: what does the owner's sentence in Q475 ask of a search?** "Nothing of one owner's search, purge or publication depends on another owner's content." As specified no vector is shared between owners, and an owner's publication, purge and erasure touch no row of another's (SV.R28); but which pieces a search's scan reaches, and its time, depend on other owners' entries, as today (2.5; `CONTRACT.md:192`). One text that many owners hold is the sharpest case: each has an entry of its own, of equal or nearly equal value, and the short scan can return for that text. | With one text of 330 owners the smallest reproduction returned the group alone in 30 of 40 builds [X M1]: one reproduction, in which the reader saw every owner's piece, and no number of owners below which it cannot occur (the finding's figure for rows of one vector is about 320). The team's database has one owner [M 41]. **The owner decided Q475 before this was reproduced.** | *Asked as inbox Q480 (2026-12-06 02:50 UTC) and decided by the owner at 10:19 UTC: option 3 of the list below (option 1 now, option 2 as a later unit if a deployment with many owners needs it); section 17, A7.* The four options as asked follow the table; the coordinator had recommended 1 or 3. |
| P10 | **The archive's vectors take more than the outline computed.** | 21.2 GiB at 768 dimensions (8.6 GiB at 256) with an owner's id of 36 characters, where a vector row is four to a page; about 19 GiB with an id of at most 22 bytes [X M6]; both computed from the sample, neither a measured size of the archive. The outline had computed 17.5 GiB without the owner in the row. | Nothing is asked. Either figure is about half of what [U7] 8.4 has for 4-byte vectors in both tables with their index (17.0 GiB twice and about 10 GiB). **No decision depends on the id's length, so no reading of it is requested.** |
| P11 | **A session's owner can no longer be changed in the database** (SV.R28): an update that changes `ch_sources.owner` is refused by a trigger; one that names the column with its own value is not. No statement of the service makes either today. | none | *The coordinator's ruling.* A transfer of a session between owners would be a unit of its own (SV.R28 says what it needs). |
| P12 | **The emptied tables and the index of a left `text` space stay** (SV.R22): this unit drops none, and they are not to be dropped by hand (SV.R27). | none: what they occupy once emptied was not measured | *For information.* Reclaiming them is a later unit's, with the two sequences it must solve (section 11); nothing needs it before a second change of the model. |

| P9's option | What it is |
|---|---|
| 1. As specified | One vector for each distinct text of an owner, all owners' entries in one index for the space. The sentence is read as: no vector shared between owners; an owner's publication and purge independent of other owners; only visible pieces returned, ranked and counted. The scan's reach and time are shared as today; the 330-owner case is a stated limit. |
| 2. One index for each owner in a space | The sentence holds literally. The search statement is reworked: a reader's search merges a scan for each owner whose sessions it can see; an index is built when an owner first publishes in a space. The specification is reviewed again; nothing of it is measured. |
| 3. Option 1 now, option 2 as a later unit | If a deployment with many owners needs it. The stored rows carry their owner, so that unit builds indexes and converts no stored vector. |
| 4. The per-space form | One vector for a text whoever owns it. It removes the 330-owner case, with the three effects between owners that the first review found (section 1): a piece ranked by the vector of another owner's request; a purged owner's vector kept while another owner's piece refers to it; two owners' publications of one text waiting for each other. |

## 16. Changes after review

The review of `bee3f6dbf` by a second model family blocked on eight findings; the coordinator took all eight
(corrections R1 to R8) with the mutation gaps (G), and ruled on this document's choices (section 1). Unchanged
and not disputed: the membership and the counts of SV.R10 to SV.R14; SV.R16 and SV.R18 (no vector left unqueued
for ever, none erased while referred to); the first registration under the start lock.

| Finding | What changed | Where |
|---|---|---|
| 1. Two batches that insert in key order deadlock around a key that an erasure takes between them | The batch's row locks and its repeat are gone. A batch holds its owner's lock shared and an erasing unit takes it exclusively, so no key goes missing behind a batch and the unit decides each key on one true reading; READ COMMITTED is stated and checked; the review's sequence is a case and a run [X M5 C3] | SV.R29 (new), SV.R6, SV.R19; C2; N5, N19; E4 to E8, W3 |
| 2. A piece was ranked by the vector of another owner's request | The owner decided (Q475): a vector row is keyed by the owner and the text's key. Removed where each stood: another owner's vector under one's piece, a purged owner's vector kept for another's piece, two owners' batches waiting for each other. A session's owner is fixed by a trigger | SV.R28 (new), SV.R2, SV.R5, SV.R9, SV.R17, SV.R18, SV.R24; sections 1, 2.5; N17, N18; E3, W10, W11, S5, D3 |
| 3. The first application of the migration waits for a reader | Its two applications are apart: what the first locks and what bounds its wait; "does not wait" is of the repeated one alone | SV.R21; N11; [X M5 C11] |
| 4. 60 s is the sleep between passes, not a bound of the erasure | The promise is of the next pass that reaches the owner and succeeds, with what puts it off and the worst sequence in words; what the index still does with an unreferenced entry is said; the case runs the server's loop | SV.R20, SV.R17; P3; section 13 (`CONTRACT.md:66`) |
| 5. Pieces that an append writes again have no newly accepted vector, and a lookup by key hid a missing parent's reference | A batch's two kinds of pieces are apart; a piece written again takes its parent's chunk's own reference, and E2.R4's outcomes are of that reference | SV.R6 (statement 3), SV.R7, SV.R8; W4; N15 |
| 6. A finite query vector could be out of the 2-byte type's range; the contract's "full-precision" sentences stood | One conversion in the server for Search, the Archive and the memory model: scaled to unit length, then rounded; nothing new is refused. The Archive's relevance is the distance to the stored vector. Two more contract sentences replaced | SV.R15, SV.R10, SV.R24; C7; N21; S8, S9; section 13 (`CONTRACT.md:190`, `:192`) |
| 7. The table of what an earlier release does stated a conditional result as unconditional | The cases are apart (the start's gate; either search guard; what the reader sees); every row is marked read, none observed; the table is of the last build before the unit and is verified on it by a rehearsal | SV.R23; P5 |
| 8. After a left space's tables were dropped the registry still named it and a maintenance unit could fail | A function that tests, drops and records, on which a unit and a returning start met: **withdrawn after the last check** (below). The review's cheaper guard is G2 | SV.R30, C8, N20, E14, L7 and L8, all removed; P5 |
| G. Mutation gaps | S1's fixture plants a wrong-profile row with a valid reference; W5's case has two vectors in one batch; the old E5 is E6, by a barrier between the snapshot and the lock; N11 is of the migration's DDL | sections 10.1, 14 |

The first version's requirement numbers are kept; SV.R28 and SV.R29 are new (SV.R30 was, and is removed). The negative
cases are N1 to N21 without N20; the mutations E1 to E13, T1 to T5, R1 to R3, W1 to W11, S1 to S9, L1 to L6 and D1 to
D3. What the measurements changed: choice C4's reason (C8: a statement trigger sees a cascade's rows too); READ
COMMITTED as a condition of SV.R6 and SV.R19 (C6, C7); SV.R13, P8 and section 11 state the stand-in's cost at a small
visible share and the one remedy measured (M2); section 11 and P7 what the index still misses (M2, M4); section 13's
sizes are M6's; SV.R29's rows 5 and 6 and section 12 have what a batch and a unit took (M5). M3 moved nothing.

**After the last check** of `765a2d98e` by the same reviewer: revise, 7 blocking; findings 1, 2, 3, 5 and 6 of the
first pass closed. No review follows: each is settled by narrowing, by removal or by the owner (as ruled).

| Finding | What it was | What changed | Where |
|---|---|---|---|
| 4 of the first pass | SV.R17's and SV.R20's head sentences were unconditional, while a batch of the same owner that publishes the same text before the pass makes the row a referred-to vector again | Both say their condition: unreturned while no reference names it; erased if none names it when the unit decides; a same-owner publication of the text before then keeps it. Nothing is weakened for a row that stays unreferenced | SV.R17, SV.R20, SV.R29 (6); N4; section 13 (`CONTRACT.md:66`); P3; section 0 |
| 7 of the first pass | SV.R23's table let a release start with an invalid index on a table of at most 1 GiB; `requireSearchIndex` refuses an invalid index at any size | Four rows as the code has them: invalid at any size, refused; missing above the bound, refused; missing at or below it, it starts and builds; valid, it starts | SV.R23; P5 |
| 8 of the first pass | SV.R30's function waited in a cycle with a start that returns to the space (observed by the reviewer on synthetic tables), and a retirement still queued for the space named the dropped reference table (inferred) | **SV.R30 left the unit**: no function, no column `text_tables`, no first step of an erasing unit. A registered `text` space's tables stay; reclaiming them is not part of the unit | SV.R30 (one line), SV.R2, SV.R19, SV.R21, SV.R22, SV.R27; C8, N20, E14, L7 and L8 removed; sections 0, 11, 13; P5, P12 |
| new: SV.R29, row 5 | "A batch waits behind one unit, not a row of them": the reviewer staged two queued units, and a batch behind both was served after both | The row says what holds: a batch is served after each unit queued before it; how many can queue, from the code (one from each `serve` or `serve-standby` process); the batch's own lock timeout bounds its wait | SV.R29 (5), SV.R19; P3; section 12 |
| new: SV.R28 and Q475 | "No statement of this unit reads, locks or waits for a vector row or a reference of another owner" was false of the search, which scans one index of all owners' entries; an erasing unit that waits holds a permit of the shared gate | The sentence is of the write path, a purge and the erasure; the scan and the gate's permits are named as what owners share; the meaning of the owner's sentence is asked (inbox Q480), with four options | SV.R28, SV.R17; 2.5; sections 0, 1; P9 |
| new: M2 and M3 | The measured legs cast the saved query vector directly, where SV.R15 scales and then rounds; they keyed a text by its stored vector's digest | Said at section 9's head and wherever M2 or M3 is cited; the building unit's rehearsal measures the specified leg before a figure is called the unit's | section 9 (head, M2 to M4); SV.R10, SV.R13, SV.R15; sections 0, 1, 11, 12; P1, P8 |
| new: P1 and M7 | P1 gave M7's count, which is of the nearest stored vector under another key, as an observation of two vectors of one text | M7's count is said as the stand-in's, with what it counted; the coordinator's measurement on the texts themselves is beside it [A] | section 9 (M7); P1 |
| recorded, not blocking | What C1, C2 and C4 show; the longest batch's headroom under the wait; S5's and E6's cases; SV.R15's case; M2's ratios and one median; M3's, M4's and M6's figures; P1, P3, P5, P8, P9 and P11 | Each is said as what it is | SV.R6, SV.R15, SV.R28, SV.R29 (3, 4, 6); section 9; N17; E6, S5; sections 11, 12, 15 |

## 17. Amendments after the build plan (the coordinator's, 2026-12-06)

The build's plan (`docs/drafts/20261205-0030-embedding-models/sv1-build-plan.md`, unit SV1, part A) read this
document against the code as it is on `main` after the model-change unit landed whole (`1936d9ca7`) and found
nineteen places where the two differ (its F1 to F19) and six questions. The rulings are the campaign's
(`unit-SV1-rulings.md`); what they change of this document's letter is here. No requirement's purpose changes. The
owner answered Q480 and Q481 on 2026-12-06 at 10:19 and 10:20 UTC: A6 to A8 are those answers.

**A1. Where a space's form is read (SV.R1, SV.R21; the plan's F2, F3).** SV.R1's "for the configured space once,
in the start's transaction" is replaced. **Every transaction whose statements depend on a space's form reads the
form from the space's row, by the space's key, in that transaction.** A transaction that already reads that row
takes the form from the same statement: a semantic or hybrid search and an Archive operand in such a mode read the
configured space's row where they verify its descriptor (`IndexProfiles.semantic`), so a search sends no statement
more than today. A publication's batch, a retirement's unit (SV.R16) and an erasing unit read it in their own
transaction. No value of it is kept in the process. A generation whose profile has no row of the registry is
retired as `piece`: it has no table and so no reference. **The start** reads the configured space's form twice:
before its migrations, behind a read of the catalogue (a database without `ch_embedding_spaces`, or without the
column, has the form `piece` for a space that has a row, and for a space without a row the form that the
registration will write), for U7.R7's gate, which is asked for a `piece` space alone; and again after the
registration, for what it creates. The two agree, or the start fails `internal`.
*Why.* The objects that build the statements exist before a start has run (`Main.scala:136-142`), and a pool of the
test tree never starts. The form of a registered space never changes, so a read in each transaction is exact, and
it needs no state of the process that a start would have to set.

**A2. What a start creates for a `text` space (SV.R21; the plan's F13, F18).** "creates what SV.R2 names and does
not find" is replaced. For the configured space of the form `text`, after the registration:

| The five objects of SV.R2 (the vector table, its index, the reference table, its index, its trigger) | The start |
|---|---|
| none exists | creates the five, in its first transaction. The tables are empty: nothing is scanned or built over rows |
| all five exist, both indexes valid | creates nothing and asks for no lock of them (each is found by a read of the catalogue in the start's schema; no `CREATE … IF NOT EXISTS` is executed) |
| an index of the two is missing or invalid, its table exists | is refused, `migration-required`, with the statement of the operator's concurrent build, as U7.R7 has it for a `piece` space's index. Nothing is created |
| a table or the trigger is missing, another of the five exists | is refused, `internal`, with a fixed text that names the space. Nothing is created |

*Why.* The five are created in one transaction, so a state with some of them is a hand's work or a concurrent
build that failed. An index built inside a start would run under the start's statement timeout over a filled
table. A reference table made again empty would leave every vector of the space without a reference, and a missing
trigger would leave the erasure's queue without its rows (SV.R18): each silently. *Fails without it:*
`TextFormStartTest`, a case for each row of the table; the plan's negative case N14 for a row deleted by hand.

**A3. What an earlier release does (SV.R23; the plan's F4).** The table's rows 5 to 8 were written against the
model-change unit at `5ed4f60bb`. That unit landed whole: row 5's guard is in no build, the reader's guard is
`IndexProfiles.scala:104-119` on `main`, and the hybrid row is of two statements. Until the build's native run has
observed it, the table is the plan's (its section 3), which reads each row at `1936d9ca7`, the last build before the
unit. The coordinator writes SV.R23's table again from what that run sees, with each row marked observed or read.

**A4. The on-demand checks (SV.R27; the plan's F11).** "The tools are changed only where a suite runs them" is
replaced for two of them. The ANN budget check (`chronicle/scripts/ann-budget.py`) plants its archive and its
crowding rows in both forms and is run on both, with the slice that makes every new space `text`: the archive that
is deployed stays `piece` until its first change, and every space registered from the unit on is `text`. Legs B and
H of the upload harness (`chronicle/scripts/upload-bounds.py`) state the form `piece`, plant it, and keep guarding
it. **Owed before a rollout that performs a change into a `text` space:** the `text` form of leg H's accounting
(it expects an update of `ch_chunks` for each superseded piece, where a `text` space deletes a reference), run once
on the tree to be rolled out.

**A5. The migration's number (SV.R21).** 042. The next free number after U7's 040 goes to the migration of
Chronicle's Models view (the tables of the models' readings), which lands first. A start applies its migrations by
the list in `PostgresLifecycle`, and the numbers of a database need not be contiguous.

**A6. How the unit reaches `main`, and the guard before it (SV.R23; P5; the owner's answer Q481, point 2).** The
unit lands whole, in one landing: until its last change of production code no start registers a `text` space (the
plan's order: the registration is its slice 7), and no build between "before the unit" and "the unit" is on
`main`, so "a release before this unit" is one thing. **The guard is P5's G2, decided by the owner**: "the check in
an earlier release". It is a unit of its own (SVG) that reaches `main` before this one: at its start, after the
start lock and before any gate or migration, a release looks in its own schema whether `ch_embedding_spaces` has
the column `vector_form` and, if so, whether a row has a form that the release does not know (it knows `piece`); if
one has, the start is refused, `migration-required`, with the forms found, and nothing was changed. This unit adds
`text` to the forms that the gate knows, in the place that owns a vector's stored form (`StoredVector`), where its
start learns to serve the form; the gate itself stays, for a form of a still later release.
**What the guard does not cover, as the owner was told with the question:** a release older than the gate. On a
deployment, the release that is rolled back to must be one that has the gate; so a release that has the gate is
rolled out before a release that has this unit, or the rule "no release before this unit after a `text` space is
registered" rests on the operations text and the backup alone for that deployment (P5's G0). The operations text
says which (SV.R27).

**A7. One index for a space, every owner's entries in it (section 1; SV.R9 to SV.R15; the owner's answer Q480).**
Decided: "Option 1 now, and option 2 as a later unit of its own if a deployment with many owners needs it. The
stored rows already carry their owner, so that unit would build indexes and convert no stored vector." So the
specified form stands as written: one vector for each distinct text of an owner, all owners' entries in one index
for the space. The sentence of Q475 is read as section 1 has it: no vector is used across owners; an owner's
publication, purge and erasure read and lock that owner's rows alone; a search returns, ranks and counts only
pieces that the reader may see. **Stated limits of this form, not defects of the unit:** the approximate scan
passes other owners' entries, which spend its budget, so its reach and its time are shared between owners as they
are today; a text that more than about 320 owners each hold can bring the short window back for a search that
arrives there (section 9's measurement on synthetic vectors). **On record as a later unit, built only when a
deployment with many owners needs it:** one index for each owner in a space. It builds indexes over the rows this
unit stores, which carry their owner, and converts no stored vector; what a search then costs for a reader who
sees the sessions of many owners is not known and is that unit's to measure.

**A8. The three other points put to the owner (section 15's P3, P6 and P8; the owner's answer Q481).** Decided: "All
four as recommended: erased by the next maintenance pass; the check in an earlier release; an earlier space keeps
its form on a return; the narrow-filter remedy decided after the build's rehearsal." So, each as this document
already specifies it:
- **A purged session's last vectors are erased by the next maintenance pass** (SV.R17 to SV.R20, SV.R29), not in
  the purge's transaction. From the purge's commit on no statement returns the vector; what stays until the pass
  is a row of the owner's id, the text's key and the vector. No time is promised: the pass can be put off, and an
  erasing unit is passed over for as long as the same owner's batches outlast its wait (SV.R29's rows 4 to 6). A
  publication of the same text by the same owner before the pass keeps the vector. The contract's sentence on a
  purged source's stored content is weakened accordingly (SV.R27).
- **An earlier space keeps its form on a return** (SV.R1, SV.R22): the sessions that a return embeds again under a
  `piece` space are written as that space's other rows are, 4-byte vectors in rows, against the letter of Q439 for
  those rows alone. No space holds two forms.
- **The narrow-filter remedy is decided after the build's rehearsal** (P8; SV.R13's figures of section 9's M2): the
  unit builds
  the search statement as specified, the rehearsal times a leg under the service's real predicate on the archive
  with a fiftieth of the sessions visible, and the figures go to the owner with the remedy that was prepared
  (2.06 to 2.40 times today's on the stand-in) before a change is first performed. Nothing of a remedy is built
  with the unit.

**A9. The first application beside a serving process (SV.R21; the review of the build's first group, 2026-12-06).**
Two statements of SV.R21's row "a first application" are replaced.

1. *"None scans or rewrites a table"* reads: none rewrites a table, and none reads a row of `ch_search_chunks` or
   of `ch_sources`. The check of the new column is validated against the rows of `ch_embedding_spaces` (a row for
   each space that the database has registered), under that table's exclusive lock. (The review measured it on
   PostgreSQL 18: 1,000 planted rows were read, and the table's file was not written again.)
2. *What it waits for.* For `ch_embedding_spaces` the wait can be a cycle and not a wait. When the start's one
   transaction reaches this migration it holds the exclusive locks that the files before it take at every start
   (`ch_chunks`, `001.sql:16`; `ch_generations`, `008_problem_passages.sql:1`; `ch_users`,
   `009_transient_security_epoch.sql:22`; and others). A transaction of another serving process that has read the
   registry and then asks for one of those tables waits for the start, which waits for it: a worker's claim does
   (`Database.scala:477` reads the registry, `:484` reads `ch_users`). PostgreSQL ends one of the two with
   `deadlock detected` (SQLSTATE `40P01`); in the review's reproduction it was the start, and the claim committed.
   A start that is ended so has changed nothing, as one that times out, and is started again. No such cycle forms
   where no other process of the deployment serves during the release's first start, and none at a repeated
   application, which asks for no lock of the registry. It is stated and not removed: the column needs the table's
   exclusive lock, and that lock taken earlier in the start would close the same cycle with every transaction that
   reads the registry after another of those tables.

*What follows for the texts (SV.R27):* the operations text says that the first start of the release is made while
no other process of the deployment serves, or is started again where it ends with `deadlock detected`.

**A10. Where in its transaction a space's form is read (A1; the same review).** A1's sentence "a publication's
batch, a retirement's unit (SV.R16) and an erasing unit read it in their own transaction" gains a rule: **a
transaction that existed before the unit asks for the tables that a start locks exclusively in the order in which
it asked for them before the unit**, for a space of either form. A start asks, at every start and in one
transaction, for the exclusive lock of `ch_chunks` (`001.sql:16`) and then for that of `ch_generations`
(`008_problem_passages.sql:1`), among others. The range retirement's unit as it was first built read
`ch_generations` for its space's form before its first statement opened `ch_chunks`, and so closed a cycle with a
start of another process, at every such start (reproduced in the review; before the unit the two committed). The
read of the form is therefore placed where it adds no table to what the transaction holds at that point in the
release before, or the transaction first takes, by a statement of its own, the lock that its next statement took
first before. *Fails without it:* for each transaction of SV.R6, SV.R8 and SV.R16, on a `piece` space, a case over
the statements it sends: no table that a start locks exclusively is first named earlier than in the release
before.

**A11. The shares of the rehearsal (A8; P8; section 12; the build plan's H2; found by the author of the
rehearsal's tools, 2026-12-06).** A8 has the rehearsal time a leg "under the service's real predicate on the
archive with a fiftieth of the sessions visible", and the stand-in of section 9 made its shares with a probe by
session. The service has no such predicate: a reader may read a session by its owner (the reader's own, or an
owner's with whom the reader shares a group: `Database.scala:298`, with the owner's indexing choice, `:301`), so
of one owner's sessions a reader sees all or none, and the sample is of one owner. The shares are therefore made
in two ways, each by a predicate that the service has, and are not mixed:

- **One owner, as the team's archive is** (the layout that the figures put to the owner are of): every session;
  half and a fiftieth by a `project` filter; a fiftieth by a session scope (79 named sessions, below the scope's
  bound of 1,000: `SessionScope.scala:29`). These are the narrow filters of P8.
- **Several owners**: the same sessions divided among three owners (a fiftieth, half, the rest), read by each
  owner and by a reader who shares a group with all three: the shares by visibility itself. Here a text that two
  owners hold is two vector rows and two index entries (SV.R28), so this layout's "every session" is not the
  first layout's and no ratio is formed between the two. It is the case of a deployment with many owners, for
  which the owner's answer Q480 keeps an index for each owner as a later unit; whether the rehearsal runs it is
  the coordinator's to say when the tools' author has given its cost.

A8's sentence reads accordingly: "… the rehearsal times a leg under predicates that the service has, at the
shares of A11, …".

**A12. The longest wait of an erasing unit for its owner's lock (SV.R29, its first paragraph and row 4; SV.R19,
step 1; the review of the build's second group, 2026-12-06).** SV.R29 has the unit wait "at most `vectorLockWait`:
5 s, and never more than a quarter of the deployment's lock timeout", and its row 4 has a wait that runs out end as
a lock timeout, `55P03`, after which the pass goes on with its next owner and step. Two cases were not said, and
the build's first form failed in each.

- *A statement timeout shorter than that wait.* A unit's transaction is an ordinary one of `Database.maintenance`,
  under the deployment's statement timeout (`databaseLimits.statementTimeoutMs`: any value from 1 ms to an hour is
  accepted; 30 s in the service's module, 2 s in the third case of the restart acceptance). Where it is shorter
  than the wait, PostgreSQL ends the lock's request by the statement timeout, SQLSTATE `57014`, which is no
  pass-over: the unit fails, its step fails, and a pass ends at its first step that fails (SV.R20). An owner whose
  batches outlast the statement timeout at each request would so keep every pass from the rest of `deletePurged`
  and from every later step. **The wait is therefore also never more than half of the statement timeout of the
  unit's session** (a session without one has no such bound). The lock timeout then ends the request first, as
  `55P03`, with that half as its margin, and row 4 holds as written. The request is given no longer statement
  timeout than the deployment's, and a cancellation of it (`57014`: an operator's `pg_cancel_backend`, the
  statement timeout of the deployments of the next point) is not taken for a pass-over: it fails the unit, as it
  fails any statement.
- *A bound below a millisecond.* PostgreSQL counts a lock timeout in whole milliseconds, and 0 is none. **The wait
  is the least of its three bounds in whole milliseconds, and never less than one millisecond.** So with a lock
  timeout below 4 ms the unit waits 1 ms, which is more than a quarter of it (at a lock timeout of 1 ms, the whole
  of it), and with a statement timeout of 1 or 2 ms the statement timeout can end the request first. On such a
  deployment every statement of the service that waits for a lock, or runs, for those few milliseconds fails;
  nothing more is built for it.

SV.R29's sentence reads accordingly: "… takes it **exclusively**, waiting at most `vectorLockWait`: 5 s, never more
than a quarter of the deployment's lock timeout and never more than half of its statement timeout, in whole
milliseconds and at least one." With the module's values the wait is 5 s, as before. *Fails without it:*
`TextVectorErasureTest`: "a unit behind a batch that outlasts the session's statement timeout is passed over, and
the call goes on with its next owner"; the case of the bounds, with its rows of a statement timeout.

**A13. "Once" in SV.R15 (the same review).** SV.R15 has the query's vector "converted once, by one function of the
server". That is one function and one value, and no count of calls: every statement that a search by meaning sends
binds the text that `StoredVector.query` gives for the query's vector, and the memory model ranks by the same
value. The function is pure (today's check, the scaling in 8-byte floats, the rounding), so a search that sends a
further statement (the many-match form, the exact pass after a short leg, an operand of the Archive compiled
again) may call it again: no answer, no refusal and no distance differs by that. The review found that the
builders call it for each statement; that is recorded here and changes nothing.
