# Chronicle: one stored vector and one index entry for each distinct text of a new embedding space. Outline of unit SV0 (part A, 2026-12-05)

The outline of a specification. No code, no test and no measurement was made for it, and no server was started.
Every choice is put as options with what each costs and a recommendation; the coordinator rules, and part B writes
`docs/drafts/20261205-2200-chronicle-distinct-vectors-spec.md` from the rulings. Base `195b65c44`; unit U7's files
were read on `agent/em-u7` at `cf34cd081` with `git show`. A *piece* is a row of `ch_chunks`: what the brief and
the sample's counts call a passage. Names of new things are proposals.

Labels. **[C]** read in the code at the base; `X.scala:n` is `chronicle/server/src/main/scala/chronicle/X.scala`.
**[P]** read in the source of pgvector 0.8.7, the `src` of the flake's `postgresql_18.pkgs.pgvector` (found with
`nix eval`); `file:n` is under its `src/`, `sql/vector.sql` beside it. **[A]** a count of the campaign's
`evidence/AO8/README.md` and the JSON files beside it (the sample: 1,858,117 pieces of 3,953 sessions). **[M n]**
`production-readings/out/n-*`. **[U7]**, **[V]** the model-change and the retention specifications
(`docs/drafts/20261205-0900-…`, `…-0100-…`). **[I]** inferred from what is named. What PostgreSQL does under
concurrency, and which plan it takes, is [I] throughout: part B shows it on a server (section 12) or it goes.

Decided by the owner. Q439: "vectors written from then on are 2-byte; no separate conversion of the existing
archive". Q469: "one stored vector and one index entry for each distinct text of an embedding space … so that
nothing is converted. The present space keeps the defect until the first model change."

## 0. In short: the recommended options together

A space has one of two *forms*, recorded with its row. `piece` is today's: a 4-byte vector in every row of
`ch_chunks` and `ch_search_chunks`; every space registered before this unit has it, and nothing of it changes.
`text` is the form of every space registered from this unit on. Such a space has two tables of its own: one row
for each distinct text, with its vector as 2-byte floats and the space's one vector index over them; and one
reference row for each piece that has a vector. A search scans the index of texts nearest first and takes, for
each text it reaches, the pieces of that text that the reader may see, under the one limit of 1,000 pieces. A job
embeds as today and stores a text's vector only where the space has none. A vector whose last reference is gone is
queued and erased by the next pass.

## 1. What "text" is

| | |
|---|---|
| **What a vector is made from** [C] | For each piece of a window the worker sends the space's document prefix followed by the piece's text (`Models.scala:174`, `:431`); the request holds the model, the inputs, the encoding and, where the space says so, the dimensions (`shared/model-http/…/ModelHttp.scala:105-108`). A piece's text is a slice of one source fragment (`ProblemPassages.scala:223`) of at most 2,048 bytes as UTF-8 (`:19`). Its summary and tags are not sent: the call takes the texts alone (`Models.scala:431`). Prefix, model, revision and dimensions are the space's identity (`IndexProfiles.scala:8-12`). |
| **The key** | SHA-256 of the text's bytes as UTF-8, without the prefix, as 32 bytes; a key only inside its space's tables. Option: 16 bytes of it, about 0.3 GiB less on the team's database [I]. Recommended: 32, so that the next row needs no arithmetic. |
| **Two texts, one key; one text, two keys** | Two texts with one key: only by a collision of the hash. A text has one encoding, since no store holds an unpaired surrogate or U+0000 (`ProblemPassages.scala:104`, `:499-501`; `TextFold.scala:50-51`). One text with two keys: not within a space. Texts that differ in one byte (a blank, a normalisation form) are two texts. |
| **A vector is not exactly a function of the text** | 3,968 of the sample's 1,598,610 texts have two or three vectors, by the batch they were embedded in; no vector belongs to two texts [A]. Section 7. |
| **Truncation** | Chronicle cuts nothing: an input above 16,384 bytes with its prefix is refused before the request (`Models.scala:180`), and a prefix has at most 1,024 characters (`shared/retrieval-core/…/EmbeddingManifest.scala:78`). What the service does with an input above its `maxInputTokens` (a detail of the manifest, `:14`, not of its identity; the managed server's `max-model-len`, `nix/nixos/chronicle-models.nix:102`) was not read; the request asks for no cut. A service that cut silently would give two texts of one beginning one vector under two keys: two entries of one value (section 8), never a wrong vector under a key. A cut of dimensions is the space's `dimensions`: another width is another space, with tables of its own. |

## 2. Where a space's vectors live, and what refers to them

For a space of the form `text`; `<s>` is the first 32 hexadecimal digits of its id, `<d>` its dimensions:

    CREATE TABLE ch_text_vectors_<s>(text_key bytea PRIMARY KEY, embedding halfvec(<d>) NOT NULL);
    CREATE INDEX ch_text_vectors_<s>_hnsw ON ch_text_vectors_<s> USING hnsw (embedding halfvec_cosine_ops);
    CREATE TABLE ch_text_pieces_<s>(chunk uuid PRIMARY KEY REFERENCES ch_chunks(id) ON DELETE CASCADE,
      text_key bytea NOT NULL REFERENCES ch_text_vectors_<s>(text_key));
    CREATE INDEX ch_text_pieces_<s>_text ON ch_text_pieces_<s>(text_key);

| | |
|---|---|
| **The rows** | A vector row for each distinct text that a staged or a served piece of the space has; a row of `ch_text_pieces_<s>`, the piece's *reference*, for each piece of the space that is staged or served. `ch_chunks.embedding` and `ch_search_chunks.embedding` of such a piece are NULL from its first write; neither table gains a column. The invariant I1 [V E2.R3] reads "has a reference" where it reads "has a vector"; that a reference's vector exists is the declared foreign key. |
| **Never updated** [P] | A vector row is written once and deleted, never updated. An update that is not HOT gives the row's graph element a second heap row, up to ten, and after that a second element of the same value (`hnsw.h:69`; `hnswinsert.c:608-623`, `:641-663`, `:674-678`): that is how equal values make the groups this unit removes. |
| **The stored value** | The vector the service returned, as 2-byte floats: the form the benchmark measured (`benchmark-index-prefix.md`, section 7: the ten nearest differ for 5 of 1,435 queries, by one piece each). The index holds its unit vector, again 2-byte (`hnswutils.c:421-428`, `:1419-1428`; `sql/vector.sql:855-860`), as today's holds `l2_normalize(embedding)::halfvec(<d>)` (`PostgresLifecycle.scala:218`). pgvector leaves a value of norm zero out of the index without an error (`hnswutils.c:424-425`; `hnswinsert.c:762-763`), so a write refuses a vector whose 2-byte form is all zero, as an all-zero vector is refused today (`shared/retrieval-core/…/Retrieval.scala:67-70`). |
| **`StoredVector`** (U7.R29; on `agent/em-u7` an object of one value) | Answers for a space: its form, read from the space's row; for `piece` what it answers today; for `text` the names and definitions above, the parameter's type `halfvec(<d>)`, and that no index over the search rows belongs to the space. U7.R7's gate then asks for nothing: the start that registers the space creates the two tables and the index in its transaction, over no row. |
| **The migration** (the number after U7's 040; DDL only) | `ch_embedding_spaces` gains `vector_form text NOT NULL DEFAULT 'piece'`: every row that exists, and every space that a release before this unit registers, has the form that release writes [I: a constant default writes no row]; this unit registers a space with `'text'`, explicitly. `ch_search_chunks.embedding` loses `NOT NULL`, guarded as 039's statement is: the catalogue only. The queue of section 6 with its trigger function. No row of `ch_chunks` or `ch_search_chunks` is written, and no index is built over them: nothing is converted. |

| Choice | Recommended | Alternative | What the alternative costs |
|---|---|---|---|
| **2a. The tables** | A pair for each space, created by the start, as the start creates the index of the configured dimensions today (`PostgresLifecycle.scala:218`). The index is created over an empty table; leaving a space ends in `DROP TABLE`; the column has the space's width, so no leg tests a dimension. | One pair for all such spaces, the space's id in every row, a partial index for each space. | Its DDL is static. But the id is 65 bytes more in every row and index entry; the index of a second space is created over the rows of the first, a pass over 3 to 8 GiB (section 10) in the start's transaction, so U7.R7's refusal and the operator's concurrent build stay; leaving a space is millions of deletions and a vacuum of its graph. |
| **2b. The reference** | A row of `ch_text_pieces_<s>`. The two existing tables gain nothing, and a retirement deletes a reference where E2's unit rewrites the chunk's row today. | A column `text_key` in `ch_search_chunks` and in `ch_chunks`. | One index probe fewer for each piece of a leg. But two partial indexes over heaps of 3.9 and 19.2 GiB [M 02], each a pass that a start does not make (the rule of migrations 017, 036 and 038, [U7] 3.5: the operator's concurrent build, here twice); no declared key from a piece to its vector; E2's unit goes on rewriting the chunk's row. |

What 2a costs as recommended: DDL in the code and not in a migration file; statements that carry a table's name as
they carry the dimension today; a set of relations that depends on the registered spaces (the schema's cases, a
rollback's text). Not proposed for either: declarative partitioning by space, which the repository has not used.

## 3. The index

One HNSW index for each space of the form `text`, with pgvector's default parameters, as today's has
(`PostgresLifecycle.scala:218` names none). With 2a it cannot be otherwise. For spaces of the new form this
departs from the coordinator's ruling on [U7] O7 ("one for each dimension"), at none of the costs O7 weighed: the
legs' text changes in any case (section 4), no existing index is converted or shared, and no predicate reads a
vector. It gives what [U7] 6.4 says today's layout does not: a leg through the index compares no vector of another
space. An entry is one text: a graph element holds the heap rows of one value, at most ten (`hnsw.h:69`), and a
text is one heap row. The index `ch_search_hnsw_d<d>` of a `piece` space is not touched: a row without a vector is
not in it, its predicate `vector_dims(embedding)=<d>` being NULL for that row.

## 4. The search statements

Today [C] a leg through the index is one ordered scan of `ch_search_chunks` whose predicate tests the row's
dimension and profile, the reader's authorization with the filters, and the scope, under `LIMIT 1000`
(`Search.scala:396`, `:423-425`; `ArchiveIndex.scala:404-405`). For a space of the form `text`, **4a**:

    SELECT ch.…, v.embedding FROM ch_text_vectors_<s> v
    CROSS JOIN LATERAL (SELECT ch.* FROM ch_text_pieces_<s> r JOIN ch_search_chunks ch ON ch.id = r.chunk
        WHERE r.text_key = v.text_key AND <the profile's test> AND <authorization, filters, scope: today's text>
        ORDER BY ch.session_id, ch.ordinal, ch.id OFFSET 0) ch
    ORDER BY v.embedding <=> ?::halfvec(<d>) LIMIT 1000

| What is promised today | How the statement keeps it |
|---|---|
| **The visibility inside the ordered scan** (`CONTRACT.md:192`: "Live ACLs, … and all structured filters apply before EACH candidate LIMIT") | The scan gives texts nearest first; each text gives its pieces that pass today's predicate, whose text does not change; the limit counts those pieces. No piece that the reader may not see is returned, ranked or counted. The profile's test stays (section 7). |
| **The window of 1,000** (`CONTRACT.md:188`) | At most 1,000 pieces; `total`, `countScope` and `rankingLimit` do not change. |
| **The order among pieces of one text** (they have one distance) | Session, the piece's place in it, its id: the contract's order of exact ties (`CONTRACT.md:190`; `Search.scala:142`). Today the cut among equal distances is the index's. A text with more visible pieces than the window has room for gives the first of that order. Whether the statement also states the order above the scan (an incremental sort) is settled by part B's plans. |
| **The count that detects a short window** (`SemanticLeg.scala:50-62`) | Unchanged. `ann_rows` counts pieces; the visible set is counted from the sessions' side as today (`Search.scala:467-473`; `ArchiveIndex.scala:360-364`), without the dimension's test: every search row of the space's profiles counts, so that one without a reference would make a leg short and refused, not pass unseen. |
| **The exact ranking** of a small visible set and of a scope (`Search.scala:426-427`, `:533`; `ArchiveIndex.scala:407-408`) | The same statements; each visible piece is joined to its reference and its text's vector, two probes by key, and ordered by `v.embedding <=> ?::halfvec(<d>)` and the tie order. |
| **The scan's budgets** [P] | `hnsw.max_scan_tuples` counts graph elements, not rows (`hnswutils.c:874-876`, `:907-909`; `hnswscan.c:264`). Today an element is up to ten rows of one vector; then it is one text, whatever the number of its pieces. The values stay (200,000, then 1,000,000 and 5 s: `SemanticLeg.scala:17`): nothing measured moves them. What a unit buys changes: the work for an entry is its pieces' checks, bounded by the statement's deadline and no longer by ten rows. |
| **The second ranking** (`shared/retrieval-core/…/CandidateSql.scala:28`) | Over the candidates' stored vectors as today, the parameter cast to `halfvec(<d>)`; the cast becomes a parameter of the shared `CandidateSql`, whose other callers keep `vector`. `CONTRACT.md:188` ("original full-precision … distances") and `:192` ("Full vectors remain `vector`") change for such a space. |
| **The Archive's operands** | The same form, with `indexPassTests` as the predicate (`ArchiveIndex.scala:343-357`). A session's rank is by its nearest piece; pieces of one text in two sessions then tie exactly, and "equal distances share a rank" (`CONTRACT.md:344`). The hybrid leg's lexical candidates take their vectors through the reference where they join `ch_search_chunks` today (`Search.scala:436`, `:440`). |

**What a text with thousands of pieces costs** (the sample's largest: 3,137 pieces in 987 sessions [A]), each time
a scan reaches it. *None visible:* every reference is read and every piece's predicate evaluated, for one unit of
the budget; today the same rows are fetched and rejected one by one, as 314 elements, and such a group is where a
scan stops short. *One visible:* the same checks, one row. *All visible:* every piece is checked and sorted, and
the first that fit enter; such a text fills the window alone, as its equal rows would in an exact ranking. If
part B finds the checks slow (M3), two remedies that change no result: test the piece's session against the
reader's corpus first, hashed once a statement, as the Archive's leg does (`ArchiveIndex.scala:343-357`); keep the
tie order in the reference's index, so that the lateral stops at the window's end.

**4b**, the alternative: the scan filters texts by `EXISTS(a visible piece)` under a limit of 1,000 texts, and a
second step takes their visible pieces and limits them to 1,000. One relation under the scan, which is today's
plan shape; the visibility of the window's pieces is evaluated twice, and the first limit counts texts.
Recommended: 4a; 4b only if part B shows 4a's plan leaving the ordered scan (a join under the limit is the one
thing here that is new to the planner).

## 5. The write path

Today [C]: phase W embeds every piece of a window in batches of at most 16 and keeps each batch's vectors as an
embedding part of the run (`Models.scala:419-441`; [V E1.R1]: a run embeds what it publishes); P2 writes each piece
with its vector from those parts, a batch a transaction (`Models.scala:551-554`; `Database.scala:826-832`); P3
copies chunk rows into search rows with up to four writers (`PassageStorage.scala:434`, `:26`).

| | For a space of the form `text` |
|---|---|
| **Storing** | In P2's transaction, after the chunks: the batch's distinct texts go into `ch_text_vectors_<s>` in the order of their keys with `ON CONFLICT DO NOTHING`, then the references. P3 copies no vector. An incremental publication that writes a parent's pieces again reads no vector (`PassageStorage.scala:373-381`, `:413` do today): the text is the same, and so is the key. E2.R4's two outcomes stay, for a parent's piece without a reference. |
| **Two jobs that meet the same new text at once** [I] | Both embed it. The insertion that commits first keeps its vector; the other waits for that commit and inserts nothing; both refer to the one row. Keys in one order keep two batches out of a cycle of waits. A writer whose text's vector the erasure removes between its two statements is refused by the foreign key and is made again, as an operation refused for another writer is (`IndexCheckpoints.scala:25-33`). |
| **The index insertion moves** | From P3, four writers a process, to P2, one writer a job; and it happens only for a text the space did not have. What that does to the rate of a change is U7.R26's measurement, to be taken with this unit built; part B measures one writer's rate and the length of a batch's transaction (M5). |

**5a. Whether a text that the space has is embedded again.** The owner's answers decide the stored form and the
index, not the calls.

| | (i) Embed as today, store once | (ii) No call for a text that a served piece of the job's owner has | (iii) No call for a text the space has (the brief's wording) |
|---|---|---|---|
| Calls | as today | fewer by the owner's own repeats: not known, the sample's files carry no owner | fewer by the repeats: 14.0 % of the sample's pieces, 14.9 % of its characters [A]; of 5.94 million pieces at most about 0.83 million [I] |
| Phase W | unchanged; E1.R1 and the cases that count requests stand | one lookup a batch, through the references to their pieces' owners | one lookup a batch, by key |
| An embedding part (E1) | the batch's vectors as the service returned them | the vectors of all the batch's pieces, those read from the space among them, so that P2 never needs a row that the erasure may have taken | as (ii) |
| The models' measurements | unchanged | of calls made and their texts; a batch with nothing new makes no call (`Models.scala:181` refuses an empty one) | as (ii) |
| What another owner's text shows | nothing | nothing | **a count.** An owner reads the finished calls and the input tokens of its own document embeddings over the last seconds (`ModelUsageView.scala:7-23`), and every signed-in user the service's `texts` (`v1-models-measurements-design.md`, O12). A piece of a guessed text that costs no call is in the space already, in somebody's session. |

Recommended: (i). (iii) can be added later without a change of the stored form. Under (i) a vector that a job
embeds for a text the space has is discarded at P2.

## 6. Erasure and privacy

| | |
|---|---|
| **When a reference goes** | With its piece's search row, in the statement of E2's unit that deletes that row (`PassageStorage.scala:79-89`: for a `text` space the last clause deletes the reference where it sets the chunk's vector to NULL), under E2.R18's rule as it stands: nothing of a chunk changes while its generation is staged or a published generation holds it. And with its chunk, by the cascade: a purge (`Auth.scala:526`), a rebuild's retirement, an abandoned staged generation. |
| **When a vector is erased** (Q427 carried over: "drop the vectors of pieces that search no longer serves") | When no reference to it is left. A trigger on the deletion of references queues their keys, as migration 036 writes the word lists by a trigger (`migrations/036_search_words.sql:67-68`); the queue takes a key twice, so that queueing waits for nobody. A unit of the worker's retirement and of the maintenance pass (`Database.scala:921`; `PostgresMaintenance.scala:88`) takes a bounded number of queued keys, locks their vector rows with `SKIP LOCKED`, and in a second statement deletes those to which no reference exists. So the rule is evaluated in the statement that erases ([V E2.R18]), the unit waits for no row lock ([V E2.R17]), and the foreign key is the last guard, as it is for an embedding part ([V] 3.2). Option: erase in the transaction that removes the last reference; a purge would leave nothing at its commit, and every retirement would wait for row locks, which E2.R17 excludes. Recommended: the queue. |
| **An owner's purge** | Leaves of the session no chunk, search row, word list or reference, at its commit; and of its texts' vectors those that no other piece refers to, until the next pass. Until then no statement returns them: a leg emits pieces, and there is none. A vector that another session's piece refers to stays, and nothing says that the purged session had it: a vector row holds a key and a vector, no owner and no count. |
| **An owner's "indexing off"** | Leaves everything, as today: its publications are hidden (`Database.scala:292-295`, `:369`), not removed. Its texts' entries stay in the index and are visited and rejected. |
| **Can a reader learn that another owner has a piece of the same text?** | By an answer or a count of a search: no. Hits, `total`, the window and both counts of section 4 are of pieces the reader may see. By the refusal of a leg that stays short, and by a search's duration: what the entries that the reader may not see cost, as today (`CONTRACT.md:192` names it). By the write path: only under 5a (iii), by the count named there. |

## 7. The same text with another vector

| | |
|---|---|
| **Which vector the space keeps** | The first committed for the key, for as long as a reference to it exists; it is never replaced (section 2). A text embedded again after its vector was erased gets the vector of that later call. The memory model keeps the same rule, since the contract suites run on both stores. |
| **What follows** | Every piece of a text has one distance to a query, where today the pieces of 3,968 of the sample's texts have two or three [A]; among them the tie order alone decides. A piece's vector may be one that another job stored, of another owner, in another batch, and, where the embedding role's runtime changed under an unchanged revision (`nix/nixos/chronicle-models.nix:48-53`), by another runtime. A wrong vector under a key would serve every later piece of that text until it is erased. |
| **[U7]'s "No row of another embedding space is returned, ranked or counted" (U7.R21)** | Stays true, on other grounds. The test of the search row's profile (`IndexProfiles.scala:97-99`) stays in every leg and count; it is what keeps a *waiting* session out, whose piece of a text that a session of the configured space also has must not be reached through an equal key. A reference is a row of its own space's table, so an equal key in two spaces joins nothing. The test of the row's dimension goes: the column has the width. U7.R16's "a vector that this run embedded" becomes "the space's vector of the piece's text". |

## 8. What is not solved

| | |
|---|---|
| **Nearly equal vectors of different texts** | [P, as the finding infers; no graph was read] a group closes when its elements fill each other's 32 bottom-layer places (`hnsw.h:54`, `:127`): 33 elements, which is 321 rows of one vector today and would be 33 or more *texts* whose vectors are nearest to one another. On the sample no two texts have one vector [A]. Eight of its fifteen largest groups of one vector are texts of 2,030 to 2,044 characters, in 322 to 443 sessions each [A], which by their lengths may be variants of one text (no text was read). With synthetic vectors a group of 2,000 within a step of 1e-4 to 1e-2 of one vector did not trap a scan (4,000 rows of 4,000), and 20,000 vectors 7.9e-5 rad apart on a quarter circle did (`bundle/M3-finding.md`, sections 3 and 2). |
| **What can be measured of them on the sample** (M4) | The texts whose unit 2-byte vectors are equal, which share an element; the sizes of the groups of texts within a cosine distance of 1e-4, 1e-3 and 1e-2 of one another, and whether one has 33 members; the windows of the 1,435 queries through the new statement. |
| **What the detection still does** (`SemanticLeg.scala:50-62`, unchanged) | A leg short of min(1,000, the visible set) is run again, exactly up to 20,000 visible pieces and else under the larger budget, and is refused `unavailable` if it stays short. It still meets a budget spent on entries whose pieces the reader may not see, or that are staged, or erased and not yet vacuumed: within the query's project, 3 of 881 queries of the sample had a short first pass at `ef_search` 1,000, two of them not at a group of one vector (849 of 26,211 visible pieces, 902 of 21,062) [A]. And a closed group of near texts, if one exists. It does not see a trap that fills the window, as today. Its text says "retry later" (`SemanticLeg.scala:27-28`), which is no remedy for a closed group: this unit does not change it. |
| **Also unchanged** | A text that fills a window with its own pieces (section 4); every space of the form `piece`. |

## 9. The transition

| | |
|---|---|
| **Which spaces** | Every space that a release with this unit registers for the first time is of the form `text`: the space of the first model change, every later one, and the first space of a new database. Every space registered before is `piece` for good. For the build: a test database is new, so the existing suites run on the form `text`; the cases of the form `piece`, which production keeps until its first change, need a fixture that registers their space as the migration marks an existing one. |
| **A deployment that never changes its model** | Keeps everything: its rows, the 4-byte vectors, the index `ch_search_hnsw_d<d>`, its statements word for word, and the defect (Q469). The migration writes none of its rows. |
| **The first change** ([U7] 3 to 5) | The start registers the new space as `text` and creates its tables. U7.R7 refuses nothing for it, and the operator's concurrent build of [U7] 3.5 and U7.R28 is not needed for it. The job that embeds again publishes roots whose pieces have references; the replaced lineages are retired by E2's unit as today and lose their 4-byte vectors. |
| **A return to an earlier manifest** ([U7] 7.2) | Meets that space's own form, as U7.R29's outline has it. Back to a `piece` space: the sessions not yet replaced are served at once, and the replaced ones are embedded again into 4-byte vectors in rows, with the defect; that is against the letter of Q439's "from then on" for those rows, and the alternative, two forms inside one space, is not proposed. Back to a `text` space: its tables are found by its id, with the vectors of what the change had not yet retired. |
| **One-way** | [U7]'s step stands. This unit adds one: once a start has registered a space as `text`, no release before this unit is started on the database. [I from C] Bound to that space, such a release would write 4-byte vectors in rows for new pieces, which no reference names, and would answer from those rows alone, without a refusal: its legs and its count test `vector_dims(ch.embedding)` (`Search.scala:424`, `:471`), which is NULL for a row without a vector. Installing this unit under an unchanged identity registers no space and can be rolled back like any release [I]. |
| **Leaving a space** | Its vectors are erased text by text as its sessions are replaced (section 6). When nothing refers to it and no return is intended, the operator drops its two tables, as [U7] 3.5 has the index of the earlier dimensions dropped. What a vacuum of its graph costs meanwhile is not established ([U7] 6.7 saw minutes for 10,000 dead entries). |

## 10. Space on the team's database

5,937,951 search rows (an estimate) [M 02]. Distinct texts: 86.0 % of the sample's pieces [A], so at most about
5.11 million [I]: the sample is a third of the sessions, and repeats across sessions grow with their number. Every
size below is computed and none is measured; part B replaces the figures of a row (M6).

| For a change of the whole archive | to 256 dimensions | to 768 dimensions |
|---|---:|---:|
| the vectors, once a text: a heap row of 584 or 1,608 bytes, 13 or 5 to a page | 3.0 GiB | 7.8 GiB |
| their primary key | 0.25 GiB | 0.25 GiB |
| the vector index: 0.86 of [U7] 8.4's figure (today's, at 768, is 9.8 GiB [M 03]) | about 3.4 GiB | about 8.4 GiB |
| the references: 5.94 million rows of 84 bytes, and their two indexes | 1.0 GiB | 1.0 GiB |
| **sum** | **7.7 GiB** | **17.5 GiB** |
| for comparison, [U7] 8.4 as written: 4-byte vectors in both tables, and the index | 15.4 GiB | 44 GiB |
| for comparison, [U7] O5, column (b): 2-byte vectors in both tables, and the index | 9.8 GiB | 27 GiB |

`ch_chunks` and `ch_search_chunks` hold their rows without vectors, as [U7] 8.4 counts them. The embedding parts
stay JSON text until their run has ended (E1), a third as large at 256 dimensions. A deployment that changes
nothing gains one empty table.

## 11. What carries over to the shared index of Haystack and Manure

A later unit, before a Haystack scope reaches 20,000 chunks (Q469). The shared adapter was not read for this
outline. From the finding's record: it has the same index definition and settings and an exact scan up to 20,000
chunks, and its groups are tags (462 chunks of one tag among the sample's 4,300 [A]). What carries over: the key
by the embedded text within a space; one vector row and one index entry a text; a reference for each chunk; the
ordered scan of texts with the caller's scope and authorization evaluated for each chunk under the one limit; the
first vector kept and never updated; the erasure when the last reference goes. What does not: its tables, its
other stores, its four chunks a candidate, and whether a record's tags stay chunks.

## 12. What part B measures, and how

After the coordinator's word. A PostgreSQL 18.7 cluster of this unit's own under
`/mnt/dev-data/pavel-legacy-rehearsal/` (a directory of its own, removed at the end), with pgvector 0.8.7 from the
repository's shell; no service's database. The sample's load files are private: each script prints counts, sizes,
the names of a plan's nodes and times, and no row. They hold vectors and no text, so a "text" of M2 to M6 is a
distinct vector (1,602,580, where the sample has 1,598,610 texts [A]).

| | What | How | Expected |
|---|---|---|---|
| M1 | the smallest reproduction in the new form | `bundle/m3/s7-repro-short-scan.sql` with its 330 rows of one vector as one text with 330 references, statement 4a asked for 4,000; 20 builds; today's form beside it as the control | 430 of 430 in every build; the control 330 in most |
| M2 | 4a's plan and time against today's statement | the sample's pieces in both forms, with production's index definition and settings; the 1,435 queries at `ef_search` 1,000; `EXPLAIN (ANALYZE, BUFFERS)` of each; totals of rounds as `benchmark-index-prefix.md` compares them; with every session visible, with one project's (half the pieces), and with a small share, the predicate a test of the session; and as a generic plan | an ordered index scan under a nested loop, no sort of the table; the query whose window is 414 rows today (found by its count) returns 1,000; the ratio of the times |
| M3 | a text with thousands of pieces | the largest group's vector as the query, with none, one and all of its sessions visible | rows read and time, for each |
| M4 | near texts (section 8) | from the built index, and exact distances within its candidates | the counts of section 8 |
| M5 | the write path, on scratch tables | one writer's insertions into the sample's index, of new texts and of repeats; two sessions that insert the same keys in one order and in opposite orders; an erasure beside the insertion of a reference; a chunk deleted with its reference by the cascade; a row lock on a vector row, then the number of its index tuples | rates and a batch's time; no deadlock in one order; the foreign key refuses; the key is queued; no second tuple |
| M6 | sizes | `pg_relation_size` of the four relations at 768 dimensions and at a prefix of 256 | section 10's figures of a row |

## 13. Open points for the coordinator

| | Point | Recommended |
|---|---|---|
| 1 | 2a: a pair of tables for each space, or one pair for all | for each space |
| 2 | 2b: a reference row, or a key column in the two existing tables with two indexes that an operator builds | the reference row |
| 3 | The key: 32 bytes of SHA-256, or 16 | 32 |
| 4 | Section 3: one index for each such space, against the ruling on [U7] O7 | one for each space |
| 5 | 4a or 4b; the order among a text's pieces | 4a, confirmed by part B's plans; the contract's tie order |
| 6 | 5a: embed as today and store once; or save calls within an owner; or across owners, with the count that opens | (i), embed as today |
| 7 | Erasure by a queue and the next pass, or inside the transaction that removes the last reference | the queue |
| 8 | Section 9: every newly registered space is `text`, a new database's too; a return to a `piece` space writes 4-byte vectors in rows again | both as stated |
| 9 | The budgets' values kept; the refusal's "retry later" not changed; no bound on one text's places in a window | as stated |

Sentences that the specification will change, for the coordinator to amend: [U7] 3.5 and U7.R7 (no index over the
search rows for a `text` space), U7.R16 (its third point), U7.R17, U7.R21 with 6.4, 6.7 and O7, 7.2, 8.1, 8.4,
U7.R28 (precondition 5, the operator's build, the paragraph on equal dimensions), and U7.R29 with O5's column (b),
which it replaces; [V] E2.R2, E2.R3, E2.R4, E2.R6 and E2.R7 for a `text` space; `CONTRACT.md:188`, `:192`, `:342`.
