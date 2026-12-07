# Chronicle word search: specification (2026-12-04)

Status: specification of the campaign "Chronicle word search" (owner decision Q70). No production code and no test code
was written for it. Base: `main` at `bcf3ffee97015166169f94634a376da2dd00509b`. Reviewed by two independent readers in two rounds (section 14).

The implementing units follow this document. Each requirement `R<n>` names the test or command that shows whether it
holds. Section 1 lists the choices and who decided each. The last section lists what changed after the first review.

Labels: **[O]** observed in this unit's experiments (owned local PostgreSQL 18.7, evidence files named), **[C]** read in
the code on `main`, **[P]** a production fact of the campaign brief (not measured again), **[F1]** to **[F7]** facts the
coordinator read on production after the first review (`…/review-spec/CORRECTIONS-1.md`; outputs
`…/out/74-probe-production.txt`, `…/out/75-spec-facts.txt`, both under the debug directory named below), **[I]**
inferred.

Evidence: `/home/pavel/work/flakes/debug/20261204-161500-chronicle-search-timeout/campaign/spec-evidence/` (below:
`E/`), index in `E/README.md`. Its timings were taken on a host loaded by other builds: orders of magnitude.

## 0. Summary

- A **word** is a longest run of letters and digits of the folded text. A **part** is a word of the text after a space
  was put at each change of case. Both are one pure function, `chronicle.WordRule`, as `TextFold` is for the fold.
- PostgreSQL computes the same cuts in SQL functions that migration 036 creates. A test holds them equal to the pure
  function on every scalar value. The character classes are PostgreSQL's own tables (`COLLATE "pg_unicode_fast"`),
  not the host's libc.
- A passage's **word list** is one `tsvector`: for each of text, summary and tags, the words and then the parts, stemmed
  by PostgreSQL's `english` configuration, with a gap of 1,024 positions between every two runs.
- The lists live in a new table `ch_search_words`, one row a search row, written by a trigger of the database whenever a
  search row is inserted and removed with it by a foreign key. `ch_search_chunks` is never updated.
- Existing passages are rebuilt by an operator's script beside the serving release. The new release fills by itself
  only a database of at most 10,000 search rows and otherwise refuses with `migration-required`.
- In hybrid mode a text operand's lexical part becomes: a published piece of the source holds the operand's words or
  parts as a phrase, or a metadata value of the head does. `mode:lexical` and `mode:semantic` do not change.
- The MCP search moves to the same lists in a later unit; its query text is rewritten term by term.

## 1. Choices: one decided by the owner, four by the coordinator, one a gate

After the first review (2026-12-04): O1 is decided by the owner (decision Q73 of the project's inbox). O2 (a), O3 (a),
O4 (a) and O5 (a) are decided by the coordinator as recommended; each can be changed later without a rebuild, and the
owner keeps them (decision Q75). O6 is a gate, not a question.

**O1. Stop words (decided by the owner: (a)).** PostgreSQL's `english` configuration drops about 130 common words
(`to`, `for`, `each`, `is`, `not`, `the`) from the lists and from what is typed. The owner, decision Q73, 2026-12-04:
"Standard setting, as approved: common words are ignored. Fast in every case; names that contain a common
word are matched loosely, and names made only of common words are found by meaning or with mode:lexical."
- (a) *Decided:* `english` with its stop list, for the lists and for what is typed. Its consequences:
  1. `for_each` finds nothing by words; `to_string` and `is_valid` are matched as `string` and `valid` and so find
     more than asked **[O `E/04-forms.txt`]**.
  2. By R8, a camel-case name with a stop-word part (`fromJson`, `getById`, `onClick`) is asked as the compound only.
     Typed `fromJson` finds `fromJson` and `FROMJSON` and does not find `from_json`; typed `from_json` is asked as
     `json` and finds `fromJson` and every other `json` **[O `E/13-float-words.txt`, last table; `FROMJSON` is not in that
     table: it follows from the fold, I]**.
  3. In the MCP search, from U4 on, a hyphenated or dotted term whose words are all stop words (`for-each`, `it.each`,
     `if-then`, `do-while`, `or-a`) matches nothing. Today it matches: the present parser keeps such a compound as
     one lexeme, which is no stop word **[O `E/14-stop-compounds.txt`]**. This is a loss against today's MCP search.
- Rejected by the owner: (b) the same stemmer without the stop list, stored and asked (exact for such names, lists
  19 % larger, and a phrase of words that most passages hold can run into the `deadline`: `E/06-rate.txt`,
  `E/08-plan.txt`).
- Rejected by the owner: (c) store every word and ask as `english` (the matching of (a) with the list size of (b)).

O2 to O5 were decided by the campaign's coordinator, as was R64's rule that words joined in one MCP term by an operator
character or a colon are a phrase. The owner keeps all five (decision Q75, 2026-12-04): "Keep all five. Further detail
choices of this kind are the assistant's: it records each in the specification's change list and files in the inbox
only what is costly to reverse (anything built into stored data, the API model, or another campaign's contract)." The
change list is section 14.

**O2. How a word match is shown as evidence (decided: (a)).** The API model has two kinds of evidence, `Literal` and
`Semantic`.
- (a) No model change. A word match is evidence of kind `Literal`: the published view, and the bytes of the typed
  words where they stand in the piece as typed, else the whole piece (section 9). The hint of a hit reads "Text match
  for …". The choice was made without reading what the web client demands of a `Literal`: it refused one that is
  not pinned to the head's view, and with it the whole page. U3's review found that; the client's rule is R61 now.
- (b) A third kind `Word` in the model (a new model version, codecs of the web UI and the CLI).

**O3. Whether the archive's word rule is the store's own (decided: (a)).** Owner decision Q254 leaves "ranking and the
lexical query language" to each store and was applied to `SearchIndex`. The archive's text operands were on the fixed
side so far (the stored-fragment rule). Section 10 words the port so that the hybrid word rule is the store's own, as
Q254 reads when applied to the archive: PostgreSQL stems, ClickHouse's `words-v1` does not.
- (a) Store-defined, with the cut (`WordRule`) offered to every store as backend-neutral code.
- (b) The port fixes cut and stemming for every store. That needs a stemmer in the JVM, which the build does not have,
  and a change of `words-v1` in `shared/`, which this campaign must not assume.

**O4. Mixed-case terms in the MCP search (decided: (a)).** Its query language has no grouping, so "the compound or its
parts" cannot be written for one term among others (`E/05-websearch.txt`: `a1 (b1 or c1)` is read as `a1 & b1 | c1`).
- (a) A typed term is cut only at characters that are not letters or digits. `ArchiveIndex` then finds the compound in
  any case and not `PostgresArchiveIndex`; `archive index` finds both. What is lost against today's MCP search is
  consequence 3 of O1 (a): terms made only of stop words joined by a hyphen or a dot. No other loss is known.
- (b) Expand each mixed-case term into both alternatives (the query doubles with each such term; a bound and a rule
  for queries beyond it are needed).

**O5. A text operand without a word** (`->`, `!=`) **in hybrid mode (decided: (a)).**
- (a) It has no lexical part and selects by its semantic window alone; `mode:lexical` finds it literally.
- (b) Refuse it as `invalid` in hybrid mode. (c) Search it by today's substring rule (unbounded again for such input).

**O6. When the old index goes (a gate).** The last unit (section 12, U5) drops `ch_search_fts` (3.3 GB) and stops
writing the old `document` columns. After it, no release older than U4's can serve. U5 does not start before the owner
has run U4's release in production.

The coordinator's defaults that the owner may strike are built as stated in the campaign brief: metadata values are
matched by words (section 8); `mode:lexical` stays the complete substring search; the lists are shared with the MCP
search; existing passages are rebuilt once.

## 2. The word rule

One pure object, `chronicle.WordRule`, in `chronicle/server/src/main/scala/chronicle/WordRule.scala`. It uses
`TextFold.fold` and `java.lang.Character` and nothing else.

**Decision.** A *word character* is a code point with the Unicode property Alphabetic or of General_Category Nd
(`Character.isAlphabetic(cp) || Character.getType(cp)==Character.DECIMAL_DIGIT_NUMBER`).

*Why, and what is rejected.* The coordinator's hypothesis was categories L and N, as `words-v1` has it. PostgreSQL's
regular expressions have no category classes. Their class `[[:alnum:]]` under `pg_unicode_fast` is exactly Alphabetic
or Nd: 0 of 1,112,063 scalar values differ from the JDK's tables, in both clusters **[O `E/01-compare.txt`]**. L and N
differs from it in 2,410 scalar values: 915 of category No (superscripts, fractions, circled digits) are words only
under L and N; 927 of Mn, 438 of Mc and 130 of So (dependent vowel signs of Indic and other scripts, circled letters)
only under Alphabetic. L and N would need those 2,410 exceptions spelled out in every SQL expression, and it cuts a
Hindi word at each vowel sign. The letters and decimal digits of ASCII, Latin, Cyrillic, Greek and CJK are words under
both. The
ClickHouse campaign's `words-v1` is not changed; the difference is reported to it (section 10).

**R1.** `WordRule.wordCharacter(codePoint: Int): Boolean` is as decided above.

**R2.** `WordRule.words(text: String): List[String]` is the longest runs of word characters of `TextFold.fold(text)`,
in order. Everything else separates words and is part of none. So `deploy/team-services/gateway_deploy.py` gives
`deploy team services gateway deploy py`; `sha256`, `k8s`, `e907de146`, `v2` are one word each (a change between
letters and digits does not cut); a combining mark that is not Alphabetic separates (`cafe` U+0301 `s` gives `cafe`,
`s`), as the fold does not normalize. A word is the rule's unit; PostgreSQL may read one word as two tokens (R13).

**R3.** `WordRule.spaced(text: String): String` is `text` with one U+0020 put between two adjacent code points `a`,
`b` when
1. `a` is Lowercase or Nd, and `b` is Uppercase (`archiveIndex`, `sha256Sum`); or
2. `a` and `b` are Uppercase and the code point after `b` is Lowercase (`HTTPServer` gives `HTTP Server`).

Lowercase and Uppercase are `Character.isLowerCase` and `Character.isUpperCase` (the Unicode properties). A titlecase
letter is neither and cuts nowhere. The two conditions never hold at overlapping places, so the order of applying
them does not matter **[I, and O: R10's test]**.

**R4.** `WordRule.parts(text: String): List[String]` is `words(spaced(text))`. So `ArchiveIndex` gives `archive`,
`index`; `HTTPServer` gives `http`, `server`; `UTF8String` gives `utf8`, `string`; `K8S` gives `k8`, `s` (a capital
after a digit cuts; the compound `k8s` is kept by R2 wherever both are stored or asked, R6 and R7); `archiveindex`,
`ARCHIVEINDEX` and `sha256` give themselves.

*"The compound is kept as well"* means exactly: of every stored field both `words` and `parts` are in its list (R6),
and of a typed operand both are asked (R7). Nothing else joins or splits words.

**R5.** The fold is applied before the cut, to the whole text (`words`) or to the whole spaced text (`parts`). The word
class is closed under the fold except for U+0130, whose fold is `i` and U+0307: `İstanbul` gives `i`, `stanbul`
**[O `E/02-closure.txt`: 1 word character leaves the class, no separator enters it]**. This is stated, not corrected:
text and operand are cut alike.

**R6. A stored field matches** by the list of R12: its `words`, a gap, its `parts`, each stemmed by the store.

**R7. A typed operand asks** for its `words` as a phrase or, when `parts(operand) != words(operand)`, for its `parts`
as a phrase (R8 restricts the second). A *phrase* is: the words stand in this order, adjacent, in one run of one
field. So against the stored text `chronicle.ArchiveIndex` **[O `E/04-forms.txt`, table "A. matches"; run with the
stemmer without its stop list; none of these words is a stop word, so `english` gives the same lexemes **I**]**:

| Typed | Asked | Matches by |
|---|---|---|
| `ArchiveIndex` | `archiveindex`, or `archive index` | both |
| `archiveindex` | `archiveindex` | the words |
| `Archive Index` | `archive index` | the parts |
| `chronicle.ArchiveIndex` | `chronicle archiveindex`, or `chronicle archive index` | both |
| `chronicle.archiveindex` | `chronicle archiveindex` | the words |

In the same table: typed `ArchiveIndex` matches stored `PostgresArchiveIndex`, `ArchiveIndex.scala`, `archive_index`,
`archiveindex` and `ARCHIVEINDEX`, and not `the archive of an index` or `index archive`; `chive` matches none. Typed
`gateway_deploy.py` matches stored `deploy/team-services/gateway_deploy.py` and `gateway deploy py` and does not match
`gateway deploy notes py`, `py gateway deploy` or `mygateway`. A match of `gateway deploy py` is no accident of the
construction: under a word rule the separators `_`, `.`, `/` and the space are the same thing.

**R8. The stop-word guard.** The parts of an operand are asked only when the store drops none
of them: typed `toString` asks for `tostring` alone, because the store would reduce `to string` to `string`. The store
decides it by comparing itself with itself: the parts read with `english` and read without a stop list (`simple`) have
the same number of query nodes (R41) **[O `E/13-float-words.txt`, part 3]**. The words of an operand are asked as the
store reads them (`to_string` is asked as
`string`): what the user wrote is searched the way PostgreSQL searches any English text; what the rule inferred from
case must not widen it.

**R9. No word.** An operand with `words(operand)` empty has no lexical part in hybrid mode (O5). A field without a word
has an empty list and matches nothing. A word longer than 2,047 bytes is in no list and in no query: PostgreSQL ignores
it on both sides with a notice **[O `E/05-websearch.txt`, "words too long"]**; an archive operand has at most 512
bytes **[C `ExpressionSyntax.scala:37`]**.

*Tests.* `WordRuleTest` (pure, in `chronicle/scripts/fast-suites.txt`): the examples of R2 to R5 and R7's table as
fixed values of `words`, `parts` and `spaced`; a digest of `wordCharacter`, `isUpperCase` and `isLowerCase` over every
code point (as `TextFoldTest` pins the fold: another Unicode version in the JDK fails here); 143,519 word characters
**[O]**. R6 is a property of the lists: `WordRulePostgresTest` (section 3). R7 to R9 as matches are properties of the
statement that asks: `ArchiveWordSearchTest` (section 7).

*Rejected for the whole rule.* Lucene's analysis chain, ParadeDB `pg_search` and a custom PostgreSQL parser: the
design note's section 0c gives the reasons; nothing here changes them.

## 3. PostgreSQL's form of the rule

**Decision.** The cut of *stored* text is SQL, in functions of the database, so that the rebuild is pure SQL. The cut
of *typed* text is `WordRule` in the server, and the result is bound as plain text to `phraseto_tsquery`. A test holds
the two equal (R10).

*Why not SQL on both sides,* as the coordinator proposed: the server needs the pure function anyway. The MCP search
must hand its query to the shared ranking code as text for `websearch_to_tsquery('english', ?)`
**[C `shared/retrieval-core/.../CandidateSql.scala`, `rerankCtes`]**; the archive statement must know before it is
built whether an operand has a word (R9) and whether it has parts of its own (R7); evidence is located in a piece's
text by the same cut (section 9). One definition in Scala, one in SQL, one test between them is the arrangement
`TextFold` already has.

**R10.** Migration 036 creates (exact text; `E/10-objects.sql` ran it):

```sql
CREATE OR REPLACE FUNCTION ch_words_plain(value text) RETURNS text LANGUAGE sql IMMUTABLE PARALLEL SAFE
  RETURN regexp_replace(lower(value COLLATE "pg_unicode_fast"), '[^[:alnum:]]+', ' ', 'g');
CREATE OR REPLACE FUNCTION ch_words_cased(value text) RETURNS text LANGUAGE sql IMMUTABLE PARALLEL SAFE
  RETURN ch_words_plain(regexp_replace(regexp_replace(value COLLATE "pg_unicode_fast",
    '([[:lower:][:digit:]])([[:upper:]])', '\1 \2', 'g'), '([[:upper:]])([[:upper:]][[:lower:]])', '\1 \2', 'g'));
```

For every text `t` that PostgreSQL holds: `btrim(ch_words_plain(t), ' ')` is `WordRule.words(t).mkString(" ")` and
`btrim(ch_words_cased(t), ' ')` is `WordRule.parts(t).mkString(" ")`.
*Observed:* 0 of 12,532,693 inputs differ (every scalar value but U+0000 alone and in ten contexts of letters,
capitals, digits and sigmas; 300,000 generated texts), in both clusters, for the inline expressions
(`E/02-equal.txt`) and for these functions (`E/10-objects-c.txt`, `E/10-objects-cutf8.txt`).

**R11. No dependence on the host's libc in the cut.** The classes are taken under `COLLATE "pg_unicode_fast"`, written
in the function bodies. *Observed* (`E/01-compare.txt`): under that collation `[[:alnum:]]`, `[[:digit:]]`,
`[[:upper:]]` and `[[:lower:]]` equal Alphabetic-or-Nd, Nd, `isUpperCase` and `isLowerCase` for every scalar value, in
the cluster of locale `C` and in the cluster of libc `C.UTF-8` alike. Under the database's default collation they do
not: in the `C` cluster only ASCII is classified (143,457 scalar values differ from Alphabetic-or-Nd), and in the
`C.UTF-8` cluster this
host's libc classifies 4,672 code points as letters that Unicode 16.0 has not assigned. The expression measured on
production (`sql/67-cut-rule-recovery.sql`) used the default collation; its ASCII results stand, its form is not kept.

| Asked by the brief | Example | `[[:alnum:]]` under `pg_unicode_fast` | `WordRule` |
|---|---|---|---|
| Cyrillic | `АрхивИндекс` | all letters; cut at the capital `И` | the same: `архив`, `индекс` |
| Greek | `ΑρχείοΕυρετήριο`, final sigma | all letters; folded by `TextFold`'s rule | the same |
| CJK | U+4E2D, U+65E5 | letters (no case, no cut inside a run) | the same |
| Combining marks | U+0301; U+093F (Devanagari vowel sign) | U+0301 separator; U+093F word character | the same |
| Digits of other scripts | U+0660, U+0966, U+1D7CE | digits | the same |
| Supplementary-plane letters | U+10400 (capital), U+10428 (small) | letters, Uppercase and Lowercase | the same |

Each row is a line of `E/01-classes-*.txt` against `E/01-classes-java.txt`; all are covered by R10's count.

**R12. The list of a field, of a passage and of a head's metadata** (migration 036, exact text):

```sql
CREATE OR REPLACE FUNCTION ch_word_list(value text) RETURNS tsvector LANGUAGE sql IMMUTABLE PARALLEL SAFE
  RETURN ts_delete(to_tsvector('english'::regconfig, ch_words_plain(value)) || '''-'':1024'::tsvector
    || to_tsvector('english'::regconfig, ch_words_cased(value)), '-');
CREATE OR REPLACE FUNCTION ch_passage_words(value jsonb) RETURNS tsvector LANGUAGE sql IMMUTABLE PARALLEL SAFE
  RETURN ts_delete(ch_word_list(value->>'text') || '''-'':1024'::tsvector || ch_word_list(value->>'summary')
    || '''-'':1024'::tsvector
    || ch_word_list(array_to_string(ARRAY(SELECT jsonb_array_elements_text(value->'tags')), ' ')), '-');
CREATE OR REPLACE FUNCTION ch_metadata_words(metadata jsonb, source jsonb) RETURNS tsvector[]
  LANGUAGE sql IMMUTABLE PARALLEL SAFE
  RETURN ARRAY(SELECT ch_word_list(field.value) FROM unnest(ARRAY[metadata->>'title', metadata->>'producer',
      source->>'format', source->>'producerSessionId', metadata->>'project', metadata->>'workdir',
      metadata->>'gitRemote', metadata->>'gitBranch', metadata->>'gitCommit', metadata->>'model']
      || ARRAY(SELECT jsonb_array_elements_text(metadata->'tags'))) WITH ORDINALITY field(value, place)
    WHERE field.value IS NOT NULL ORDER BY field.place);
```

`'''-'':1024'::tsvector` is a filler: one lexeme `-`, which no cut text can yield, at position 1,024. Concatenation
moves what follows behind it, and `ts_delete` removes the filler, so 1,024 empty positions lie between two runs.

**R13. The parser splits some words, alike on both sides, and loses none.** For cut text (word characters and single
spaces) the tokens of PostgreSQL's parser, joined, are the text's words, joined: the parser only splits. It splits a
word that begins with digits, `e`, digits and then goes on: `5e907de146` is the tokens `5e907` and `de146`, `1e4a5b6c`
is `1e4` and `a5b6c`, because the beginning is read as a number in exponent form **[F5; O
`E/13-float-words.txt`]**. `1e5`, `e907de146`, `a1e5b`, `123abc`, `0x1f` and `7e` are one token each; no other split
was observed. A vector has one position for each token, in the text's order (under `english` a stop word keeps its
position and has no lexeme). Stored text and typed text pass the same parser, so a text asked as a phrase matches its
own vector; that is what matching needs. "One position a word" does not hold, and nothing may rely on it.

*Observed* (`E/13-float-words.txt`, both clusters, equal digests): of 300,000 generated cut texts whose words mix
digits, `e` and other letters (27,587 of 704,923 distinct words split, every one of the shape above, into two tokens)
none has tokens that are not its words, none a vector whose lexemes in the order of their positions are not its tokens,
27,431 have more positions than words and none fewer, and every one matches itself as a phrase under `simple` and
under `english`. `E/03-parser.txt` (12,532,693 cut texts, whose contexts hold no `e` between digits) shows the same
vectors in the cluster of locale `C` and in the cluster of libc `C.UTF-8`. The parser asks the database's locale which
characters are letters, so that is a fact of the tested libc and locale, not of every libc: R14 is the guard.

**R14. The probe.** One read-only statement gives a digest of the lists of every scalar value alone and between a small
and a capital letter. With the functions:

```sql
SELECT md5(string_agg(ch_word_list(chr(cp))::text || '|' || ch_word_list('a'||chr(cp)||'B')::text, ',' ORDER BY cp))
FROM generate_series(1,1114111) cp WHERE cp NOT BETWEEN 55296 AND 57343;
```

It is `67d02b745ee69cac686c8bf425812dfd` in both owned clusters (10 s; `E/10-objects-*.txt`; the same statement
without any function: `E/12-probe.sql`, `E/12-probe.txt`) and in production's database `chronicle` (PostgreSQL 18.7,
Unicode 16.0, ctype `C.UTF-8`, 5.6 s) **[F1]**. The operator's script runs it first and stops when the
database gives another digest (R33). It is not run at a start: 10 s, for a property that changes only with the
database host's libc or locale.

**R15.** `ch_metadata_words(metadata, source)` lists the values of `ArchiveProjection.metadataValues` in its order: for
generated metadata the texts handed to `ch_word_list` are that list **[C `ArchiveProjection.scala:65-66`; the JSON
member names are an assumption of this document, the test settles them]**.

**R68. The domain of the functions of R12** (ruling of the campaign: they are not made tolerant).
- `ch_passage_words(value)` gives a list when `value->'text'` and `value->'summary'` are strings and `value->'tags'`
  is an array; empty strings and an empty array are in the domain (an empty field has an empty run; all three empty:
  the empty list). Outside it **[O `E/16-domain.txt`]**: a `text` or a `summary` that is missing or JSON `null` gives
  SQL `NULL`, which the column `words NOT NULL` refuses (`not_null_violation`); a `tags` that is a scalar or an object
  raises ("cannot extract elements from a scalar", for an object "… from an object"). A missing `tags` gives a list.
- `ch_metadata_words(metadata, source)` gives an array for every pair of JSON values whose `metadata->'tags'` is
  missing or an array; a value that is missing or `null` is left out. A `tags` that is a scalar or an object raises.
- What guarantees the domain for what the server writes **[C]**: a chunk is stored as `Wire.encode(Chunk.codecJson,
  chunk)` (`PassageStorage.scala:253`), and the model's `Chunk` has `text: str`, `summary: str`, `tags: lst[str]`,
  none optional (`models/chronicle.baboon:69`); a revision's `metadata` and `source` are stored as
  `Wire.encode(Metadata.codecJson, …)` and `Wire.encode(SourceIdentity.codecJson, …)` (`ArchiveProjection.scala:101`),
  and `Metadata` has `tags: lst[str]` (`models/chronicle.baboon:16`). The generated codecs were not read here; on
  production all 56,569 rows of `ch_revision_info` have objects with `tags` an array of strings **[F3]**, and all 1,632
  sampled chunk values have `text` and `summary` strings and `tags` an array **[F4]**: a sample, which does not show
  that all 5.8 million are so.
- A value outside the domain fails the statement that would store its list: inside the trigger of R20 the insert of
  the search rows, by whichever release runs it; inside the trigger of R53 the insert of the revision; inside the
  script the batch (R34). This is intended: a chunk without its text is a broken row, and a search that silently
  skips it would hide that.

*Tests.* `WordRulePostgresTest` (PostgreSQL), written after `TextFoldPostgresTest`:
- "specified: PostgreSQL cuts every scalar value as the definition does": every scalar value but U+0000, alone and in
  the ten contexts of `E/WordRuleProto.java`, through `ch_words_plain` and `ch_words_cased`; no difference; the count
  of inputs asserted (R10, R11).
- "specified: PostgreSQL agrees with the definition on generated texts" (R10). The generator's alphabet holds digits
  and `e`, so that words of the exponent shape of R13 occur; the case asserts that some did.
- "specified: a list is the vector of the words, a gap, the vector of the parts": generated texts as above;
  `ch_word_list(t)` has the positions of `to_tsvector('english', W)`, and position p of `to_tsvector('english', P)`
  stands at h + 1,024 + p, h the highest position of `to_tsvector('english', W)`, 0 when it has none, with `W` and `P` the output of `WordRule.words` and `WordRule.parts`
  joined by spaces and bound as text. No count of words enters the assertion (R12, R13).
- "specified: the parser only splits, and a text matches itself": for the same texts the tokens of `ts_parse`, joined,
  are the words, joined; each text with a lexeme matches its own list when asked as a phrase; the fixed values of R13
  (`5e907de146` two tokens, `e907de146` one) (R13).
- "specified: the probe of this database is the script's": the digest of R14 equals the constant in
  `chronicle/scripts/build-036-search-words.sql` (R14).
- "specified: a database of the production locale gives the same lists": the first three cases and the probe in a
  database of the case's own made with `CREATE DATABASE … TEMPLATE template0 LOCALE_PROVIDER libc LOCALE 'C.UTF-8'`
  (`OwnedDatabase` gives the pattern; if the suite's cluster refuses that locale the case fails, it does not skip)
  (R11, R13).
- "specified: the values of a head's metadata are the projection's": R15.
- "specified: the stored JSON that gives a list, and the one that fails": R68.

The matches of R7, R8 and R9 are asked through the statement that U3 writes: `ArchiveWordSearchTest` (section 7).
This suite builds no query of an operand.

## 4. The stored word list of a passage

**Decision.** One `tsvector` a passage, `ch_passage_words(value)` of the stored chunk JSON (R12): for each of text,
summary and tags, the words, a gap, the parts; a gap between the fields.

**Forms tried** (`E/04-forms.txt`):

| Form | Result |
|---|---|
| A. words, gap, parts in one vector (chosen) | all rows of R7's table hold; a phrase that continues after a compound holds (`archiveindex.scala` against `ArchiveIndex.scala`); the last word of one run and the first of the next are no phrase |
| B. shared positions (the compound at the position of its first or of its last part) | a phrase that continues after the compound fails one way, a phrase that leads into it the other way (`chronicle.archiveindex` true and `archiveindex.scala` false, or the reverse) |
| C. parts and compounds in one stream | `chronicle Archive Index` false, `archiveindex.scala` false, and the accident `archiveindex archive` true |
| The parts of mixed-case words only, beside the plain words | not run **[I]**: a typed phrase across a part and its neighbour (`Index.scala`) would have no run to stand in |

**R16. Which parts of a passage go in:** text, summary and tags, as today's `document` **[C
`PassageStorage.scala:251-253`]**.
The production figures of the brief include them, and the MCP search shares the list. Consequence, stated: a piece
whose summary holds the word matches although its own text does not (every piece of a passage carries the passage's
summary and tags); the evidence then is the whole piece (R59).

**R17. Gaps.** Between the words and the parts of a field, and between text, summary and tags, lie 1,024 empty
positions. No query can bridge them: an archive operand of at most 512 bytes asks for a distance of at most 255; an
MCP query of at most 2,048 characters for at most 1,023 (two words and 1,022 one-letter stop words between them need
2,047 characters); the distance across a gap is 1,025 or more. The tags of a passage are one field: a phrase can run
from one tag into the next, as it can today.

*A known limit, found in U4's review.* The arithmetic above takes a stop word to need two typed characters. The
letter U+0130 folds to `i` and a combining mark, which the cut removes, so one typed character is a stop word of its
own; an MCP query with more than 1,024 of them between two words asks for a distance beyond the gap and can match a
passage that holds the two words in different fields at exactly that distance **[I: the reader of U4; not run]**.
Only a crafted query does that, and the passage it finds holds both words. It is left: the gap is built into the
stored lists, and an archive operand (512 bytes, two bytes for that letter) stays below it.

**R18. Bounds of a vector.** A piece's text has at most 2,048 bytes, its summary at most 1,000 code points, its at most
16 tags at most 64 each **[C `ProblemPassages.scala:19-26`]**. A field of `n` characters has at most `n/2+1` positions
in its words' run (a word that R13 splits has at least two characters a token) and at most `n` in its parts' run, so
the highest position is at most 1.5 · 4,087 + 3 + 5 · 1,024 = 11,254, below PostgreSQL's 16,383
**[O `E/04-forms.txt`: positions beyond 16,383 are set to 16,383; `E/10b-trigger.txt`: 7,191 at one bound case]**.

A lexeme keeps at most 255 positions in one run and at most 256 in the whole vector, counted over all six runs in
their order (text words, text parts, summary words, summary parts, tags words, tags parts) **[O
`E/19-positions.txt`]**. So a word that stands 128 times or more in a piece's text has no position left in the summary
and the tags, and only its first 256 − n in the text's parts when it stands n times; from 256 times on, its later
occurrences in the text have none either. Not found then: a phrase through an occurrence that lost its position (a
phrase with that word in the summary or the tags; a phrase that only the parts carry, through a later occurrence).
The single word is always found, and so is every phrase without it.

**R19. Size.** On 60,720 synthetic passages of the production averages (the repository's own text; text 1,446
characters, summary 385) **[O `E/06-rate.txt`]**: today's `document` has 101 lexemes and 1,730 stored bytes; the list
108 distinct lexemes and 2,130 stored bytes under `english` (1.23 times), 127 and 2,526 without stop words. The gaps
between
fields change nothing in size. The GIN index over the lists was 21 MB where the index over today's documents was
35 MB: the cut text has fewer distinct lexemes than whole paths and URLs. For production **[I from P]**: 2,054 bytes
today, so about 2.5 KB a list; 5.8 million rows about 15 to 16 GB with row overhead; the index about 2 GB; the primary
key about 0.3 GB.

*Tests.* `WordRulePostgresTest` holds R17 (two runs of one field; two fields of one passage; the last tag and the
first word of the text's parts) and R18 (the bound case built from `ProblemPassages`' constants has a highest position
below 16,383). R16 and R19: `SearchWordsStorageTest` (section 5) compares stored lists with `ch_passage_words` of the
stored chunk.

## 5. Where the word lists live

**Constraint [P, C].** `ch_search_chunks` carries an HNSW index and a GIN index; an `UPDATE` of a row makes a new row
version with new entries in every index. So nothing of this campaign updates `ch_search_chunks`.

**Decision.** A table of their own, insert-only, one row a search row:

```sql
CREATE TABLE ch_search_words(
  id uuid PRIMARY KEY REFERENCES ch_search_chunks(id) ON DELETE CASCADE,
  generation uuid NOT NULL, session_id uuid NOT NULL, revision integer NOT NULL, profile text NOT NULL,
  ordinal integer NOT NULL, words tsvector NOT NULL);
ALTER TABLE ch_search_words ALTER COLUMN words SET STATISTICS 0;
-- built by the script or by a small start, not by the migration file:
CREATE INDEX ch_search_words_fts ON ch_search_words USING gin(words);
```

`generation`, `session_id`, `revision` and `profile` are the search row's; `ordinal` is the chunk's
(`ch_chunks.ordinal`, never null; a search row of a release before migration 028 has none). They are repeated so that
the lexical part reads one narrow row a matching piece and never the search row. No statement of the server changes
them for a chunk; one down-script does, and R70 closes that.

**R20. Written with the search row, by the database.**

```sql
CREATE OR REPLACE FUNCTION ch_write_search_words() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  INSERT INTO ch_search_words(id,generation,session_id,revision,profile,ordinal,words)
  SELECT added.id,added.generation,added.session_id,added.revision,added.profile,ch.ordinal,ch_passage_words(ch.value)
  FROM added JOIN ch_chunks ch ON ch.id=added.id;
  RETURN NULL;
END;
$$;
CREATE TRIGGER ch_search_words_written AFTER INSERT ON ch_search_chunks
  REFERENCING NEW TABLE AS added FOR EACH STATEMENT EXECUTE FUNCTION ch_write_search_words();
```

Every statement that inserts search rows inserts their lists in the same statement, whoever runs it: this release,
the previous release serving beside the rebuild, a down-script. A row that `ON CONFLICT DO NOTHING` did not insert is
not in `added` **[O `E/10b-trigger.txt`: 60,720 search rows in two statements, 60,720 lists, none missing]**.

*Rejected:* a second `INSERT` in `PassageStorage.writeSearchRows`, the coordinator's hypothesis. It would hold only
for the new release. Chunk ids are random, so the rows that the old release writes between the rebuild and the
upgrade could be found again only by comparing 5.8 million ids at the start. The repository has triggers for
invariants that must hold across releases **[C migrations 017, 034]**.

**R21. Removed with the search row.** The foreign key removes a list when its search row goes: by every delete of a
search row, direct or through the foreign keys above it (`ch_chunks`, `ch_generations`). The deletes that exist
**[C]**: a superseded range (`PassageStorage.retireRangeStep`, `:368`), a retired generation (`retireStep`, `:388`,
search rows or chunks), an abandoned staged generation (`deleteAbandonedStep`, `:210` and `:215`), a purged session
(`Auth.scala:526`), a staged generation's chunks written again (`Database.scala:775`), and the down-scripts
(`down-024-epoch-layout.sql:266`, `down-026-staged-generations.sql:97-107`, `down-028-generation-lineage.sql:170-176`).
Held rows of earlier origins of a lineage keep their search rows and so their lists; the statements choose the
published pieces by `GenerationRows.piece`, as the semantic part does (R42).

**R22. No statistics of `words`, no index on `session_id`.** With statistics the planner estimates how many rows a word
matches and, for a word that most passages hold, reads the whole table and every vector: 282 to 333 ms for 60,720 rows
where the index needs 7 to 8 ms **[O `E/07-table.txt`, `E/08-plan.txt`]**; at 5.8 million rows that plan is a
`deadline`. Without statistics it has one fixed estimate and takes the index. An index on `session_id` would offer the
planner the other bad plan (every list of every session of the corpus); the MCP search's scope does not need it for a
lexical leg, which starts from the word index. The empty lexical query has no word to start from, and does not read
the lists at all (R65).

*Amended with U10 (R80; section 14).* Since migration 042 the lists have a second index, and it is not on `session_id`:
`ch_search_words_place` on `ch_search_words(uuid_send(session_id),ordinal)`, a list's place: its session, as the bytes
`uuid_send` gives the id, and its ordinal. The MCP search's statements for many matches read the lists of a reader's
sessions through it (R81, R85). Both rules of this requirement hold for it.
- *No statement that does not name the expression can use it,* so it offers no existing statement another plan. A plain
  index on `(session_id, ordinal)` is ruled out by measurement (probe 3 of section 14: a local copy of production's
  size, 6.16 million lists of 12,746 sessions, the statements of the release before the index; the seconds are that
  copy's). Merely present, it changed the plan of 21 of the 33 kinds of statement and scope run: of every scoped
  statement of the MCP search, and of the statement for many matches under a `project` filter. In the statement for many
  matches, under a scope and under that filter, the read of the matching rows became a loop over the sessions that
  builds the word's whole bitmap once a session: the three frequent words tried were cancelled at 60 s under the
  `project` filter without a scope and under a scope of 1,000 sessions, and the two most frequent of them under a scope
  of 300, where they had taken 1.0 to 5.3 s; under a scope of 30 they were 3.5 to 5.1 times slower. The operator builds
  the index beside a serving earlier release (R80), so such an index would do this to the release in service. With the
  index on the expression no plan changed in 157 planned cases, before and after an `ANALYZE`, and 85 of 87 timed cases
  kept their time within the spread; the other two are the count for two rare words (0.7 against 0.3 ms and 5.5 against
  3.8 ms, one plan on both sides), which the probe takes for the order of its runs.
- *No statistics of the expression,* as none of `words`: its statistics target is 0, so `ANALYZE` stores nothing of it
  and the planner keeps one fixed estimate for it, which grows with the table as its estimate of a word does. With
  statistics of the expression the planner left the intersection of the two indexes in the first step of R81 at about
  ten times the copy's sessions and took the index of the place alone, the word tested on every list it returns: the
  plan this requirement exists to prevent. That is from plans made without execution under statistics enlarged inside a
  transaction, not from a larger table: without statistics of the expression the two forms without a scope that the
  probe derived were one intersection a step in each of 216 such plans, where with them 104 of the same 216 were not.

**R23. Cost of the trigger and of the foreign key.** The trigger computes the list where the search row is inserted:
the two statements that inserted 60,720 search rows took 28.8 s and 24.3 s with it, 0.8 to 0.95 ms a row **[O
`E/10b-trigger.txt`]**. The server writes search rows 500 a statement, each statement committed **[F6;
`Database.scala:132`, `:812-818`]**: such a statement takes about 0.4 to 0.6 s longer, and the search-row phase of a
root publication of N pieces about N ms longer. The serving previous release pays this from the moment the script has
run the migration file, before any upgrade. The foreign key at insert: 3.2 s against 2.9 s for 60,720 rows **[O
`E/07-table.txt`]**. Each insert locks its search row `FOR KEY SHARE`: during the rebuild the 3.9 GB heap of
`ch_search_chunks` is written once (row headers); no row version and no index entry is made **[I]**.

**R24. The old `document` columns and `ch_search_fts`.** Until U5 they are written and kept as today: the previous
release and, until U4, the MCP search read them. U5 drops the index `ch_search_fts`, makes `ch_chunks.document` and
`ch_search_chunks.document` nullable and stops writing them. The columns themselves stay: dropping them frees no space
without rewriting 47 GB and 128 GB tables (section 13).

**R70. The copied columns stay true.** A statement that changes `generation`, `session_id`, `revision` or `profile` of
a search row, or `value` or `ordinal` of a chunk that has a search row, would leave a stale list row. Read for such
statements in the server, `chronicle/scripts` and the migrations **[C]**: there is one,
`chronicle/scripts/down-028-generation-lineage.sql:153-157` (it relabels the held chunks and search rows to the
published generation and its revision), and its preflight does not refuse while later objects exist. U2 changes that
preflight: while `ch_search_words` exists (in the schema the script works in), `down-028` refuses before its first
change, as its other refusals do (exit 3), and names `chronicle/scripts/down-036-search-words.sql`. That is the order
the operations text already asks of every rollback (the later migration's down-script first). `ch_revision_info`'s
`metadata` and `source` are changed by no statement of the server, the scripts or the migrations; suites change them
(`ArchiveSearchTest.scala:63`, `ArchiveLiteralWitnessTest.scala:95`, `StartTimeDomainCheckTest.scala:66`,
`PostgresAdapter.scala:119`) and the chunk's `value` (`ArchiveSearchTest.scala:67`): a case that then asks for a word
of the changed value sets the list in the same statement (section 12, "Fixtures").

*Tests.* `GenerationLineageTest`, the down-028 case (`:226-290`): "specified: down-028 refuses while the word lists
exist" (exit 3, the script named, nothing changed), then `down-036` and the case as it stands (U2).

*Tests.* `SearchWordsStorageTest` (PostgreSQL):
- "specified: every search row has its word list, and it is the list of its stored chunk": after a root publication,
  an incremental publication and a resumed search-row phase, `ch_search_chunks` and `ch_search_words` have the same
  ids, and each row's columns and `words` equal the search row's, the chunk's ordinal and `ch_passage_words(value)`
  (R16, R20).
- "specified: a list goes with its search row": after `retire` of a replaced generation, of a superseded range and of
  an abandoned staged generation no list is without a search row (R21).
- "specified: the planner has no statistics of the lists": after `ANALYZE`, `pg_stats` has no row for
  `ch_search_words.words` (R22). The plan that this setting protects is asserted on the statement that reads the
  lists, in U3 (`ArchiveWordSearchTest`, section 7).
- "specified: a search row whose chunk is outside the domain fails its insert": R68.

## 6. The rebuild of existing passages and the upgrade path

Precedent **[C]**: `Database.candidateIndex` and `docs/operations.md`, "Upgrading to the epoch layout": the operator
builds beside the serving release; a start builds by itself only below a size bound and otherwise refuses with
`migration-required` and the operator's commands.

**Number.** `main` ends at migration 034; other branches already hold `035_shared_tokens.sql`
(`agent/chronicle-tokens-on-library` and branches that include it). This document writes 036. If 036 is taken on
`main` when U2 starts, U2 takes the next free number for the file, the ledger row and both scripts.

**R25. Migration `036_search_words.sql`** holds, each written to run again and to take no lock when its object exists
(the catalog is asked first, in the schema where the start makes its relations, `current_schema()`, as
`034_shared_sessions.sql:33` does): the five functions of R10 and R12, the table and its setting of section 5 without
the GIN index, the function and trigger of R20, the column and trigger of R53. It writes no ledger row and builds no
index. Its locks: R72.

**R26. The ledger row 36** means: every search row has its list, every head has its metadata lists, and
`ch_search_words_fts` exists and is valid. It is written by the operator's script after its final check (R35) or by a
start that did the work itself (R28).

**R27. The start** (`PostgresLifecycle.start`, first phase). The check stands after `034_shared_sessions.sql` and after
every migration of a lower number that has landed by then: before `002.sql` neither the ledger nor `ch_search_chunks`
exists **[C `PostgresLifecycle.scala:86`]**. It reads the ledger and counts the tables of the start's schema. In this
order:
1. Row 36 present: the index `ch_search_words_fts` must be valid, else `migration-required` with the psql commands of
   R36 (as `requireCandidateIndex` treats an invalid index). Then the migration file.
2. Row 36 absent, and `ch_search_chunks` has at most `Database.startupWordRows` = 10,000 rows and `ch_sources` at most
   `Database.startupWordHeads` = 50,000 (each counted with `LIMIT` bound + 1): the migration file, then R28.
3. Otherwise `migration-required`: "ch_search_chunks has more than 10000 rows and the word lists of this release are
   not built; before starting this release run chronicle/scripts/build-036-search-words.sql (docs/operations.md,
   "Word lists")". When it is the heads that exceed their bound, the same sentence names `ch_sources` and that
   bound.

An invalid index `ch_search_words_fts` refuses the start in every case, also without row 36: R28's `CREATE INDEX IF
NOT EXISTS` would pass over it and then write the ledger row, against R26. With row 36 present and the index missing
the start refuses and names the script.

**R28. A small start fills by itself,** in the start's transaction: the lists of the search rows that have none
(`INSERT … SELECT … WHERE NOT EXISTS`, the expression of R20), the metadata lists of the heads that have none (R54),
`CREATE INDEX IF NOT EXISTS ch_search_words_fts`, the ledger row. 10,000 lists are about 9 to 12 s at the measured 0.9
to 1.2 ms a passage **[O `E/10b-trigger.txt`, `E/06-rate.txt`]**, 50,000 heads about 7 s at 0.14 ms **[O
`E/09-metadata.txt`]**, each one statement under the service's 30 s. A new database and every test database take this
branch with nothing to fill. The fill is one statement and takes no row locks as the script's batches do (R34). It
needs none: every start applies `028_generation_lineage.sql` earlier in the same transaction
(`PostgresLifecycle.scala:134`), and that file's `ALTER TABLE ch_search_chunks ADD COLUMN IF NOT EXISTS` (`:63`)
holds the table exclusively until the start commits, so no deletion of search rows is in flight at the fill **[C;
the lock's behaviour I, not run: reader A of U2's check]**. The fill can fail on a chunk outside the domain (R68).
The start then fails as it fails on any statement, leaves nothing, and is started again; nothing is repeated inside
a start.

**R29. No catch-up.** From the moment the migration file has run (by the script or by a start) every new search row and
every new head has its lists by trigger, whichever release writes it. So nothing is "published in between": the start
never compares the two tables of a large archive.

**R30. The previous release beside the new objects** runs unchanged **[C]**: its inserts into `ch_search_chunks` and
`ch_revision_info` name their columns; its deletes cascade; it reads neither the table nor the column. It can be
started again after the new release without any script; the lists stay complete (R29).

**The operator's script** `chronicle/scripts/build-036-search-words.sql` (psql, autocommit, as the tables' owner (R71),
with `statement_timeout=0`; pure SQL and PL/pgSQL):

**R31.** It can run beside the serving release and be interrupted and run again at any point. It only inserts into
`ch_search_words`, updates the `words` of head rows of `ch_revision_info` that have none, and creates objects. What
the serving release does meanwhile stops it in no case but the ones it names: a deletion of search rows is met by
R34's row locks, which never wait; a lock by R72; a chunk outside the domain by R34's report. A search row that was
passed over and then not deleted is left for the next run (R34, R35).

**R32. Steps.** (1) Preflight, read-only, before any object: the role (R71), server version 18, `unicode_version()`
16.0, counts of search rows, lists and heads, the probe. (2) `\ir ../migrations/036_search_words.sql` under
`lock_timeout` 5 s: the same file the start
runs, so there is one definition of every object. (3) The lists, in batches. (4) The heads' metadata lists (R54).
(5) The index. (6) The final check and the ledger row.

*Step 2 under the start lock (added by U2b).* Before step 2 the script takes `pg_advisory_lock(71393721)`, the lock
under which a start applies the migration files (`PostgresLifecycle.start`; there a transaction-level lock, here a
session-level one, because the script runs in autocommit and a transaction-level lock would not span the file). It
asks for it while `lock_timeout` is still 0, prints `BUILD036.start_lock|held`, runs the file under the 5 s, and
gives the lock back; a session that ends inside step 2 gives it back by ending. Without the lock, sessions that run
step 2 at the same moment fail by chance: `CREATE OR REPLACE FUNCTION` rewrites its catalog row also when the
function exists (`tuple concurrently updated`), and two sessions can both find a table absent and create it (a
duplicate key of the catalog) **[O the rehearsal of the coordinator's runner, 2 of the 7 runs that started five
sessions together after a first one had made the objects; U2b's case of six sessions started together, on the
script before the lock: 4 of 21 runs]**. A session that failed so had changed nothing and was run again.

**R33. The probe decides.** The script holds the digest of R14 as a constant and stops before step 2 when the database
gives another one, printing both: the database's parser or tables differ from the tested ones, and the lists would
not be what the tests hold. What then: section 13.

**R34. Batches.** A `DO` block that commits after each batch: the next 200 search rows by `id` after the last one that
have no list and that no other transaction holds locked (`WHERE s.id > last AND s.id < until AND NOT EXISTS(list)
ORDER BY s.id LIMIT 200 FOR KEY SHARE OF s SKIP LOCKED`), inserted with the expression of R20 and `ON CONFLICT DO
NOTHING`. The number of rows (`batch_rows`) is a named value of the script. The list is asked for inside the batch's
own bounds (`NOT EXISTS(SELECT 1 FROM ch_search_words w WHERE w.id = s.id AND w.id > last AND w.id < until)`), and so
it is in the report of a failed batch and in a confined run's count. The bounds change no result: a list has its
search row's id. Without them the planner of a large archive runs the test as a merge anti-join whose scan of the
lists' primary key starts at the smallest id, so that every batch reads every list below it **[M production,
2026-12-05: R39; O `SearchWordsMigrationTest`, "specified: a run over a range does not read the lists below it"]**.
`-v from=… -v until=…` confine a run to a range of ids, both bounds exclusive, so that several sessions can share the
work; without them it is all ids. Sessions over ranges may be started together: step 2 of each waits for the start
lock (R32). A confined run ends after its batches with `BUILD036.result|range-complete` and prints how many search
rows of its range have no list (`BUILD036.range.search_rows_without_list`); a bound that is no id is refused in the
preflight (`refused-invalid-range`). A run that starts again skips what exists.

*A batch beside a deletion of search rows.* The serving release deletes search rows in statements of many rows: a
retirement (`PassageStorage.scala:368`, `:388`) and a purge (`Auth.scala:526`, by cascade from `ch_chunks`) were
traced; the rule below does not depend on which statement deletes. A batch that locked its rows only at its
foreign key's check could deadlock with such a statement: the statement has deleted row B and waits for row A, which
the check has locked, while the check of B waits for the statement; PostgreSQL then ends one of the two, possibly
the service's **[I: traced by both readers of U2's first review; not run]**. So the batch takes its locks first and
waits for none: `FOR KEY SHARE … SKIP LOCKED` locks each row as it is listed and passes over a row that another
transaction holds locked. The foreign key's check at the statement's end then finds every row locked by its own
transaction and never waits; `ch_search_words` has this one foreign key. A deletion that comes later waits for the
commit of each running batch it meets, at 200 rows about a second each, and then removes the row and its list by
cascade. A row that was passed over because its deletion was in flight has no list if that deletion is rolled back:
the final check (R35) finds it, the script ends without ledger row 36, and the next run lists it. Nothing is repeated
inside a run **[O U2's cases "a deletion in flight neither makes the script wait nor stops its batches" and "a search
row whose deletion was rolled back is listed by the next run"]**. (The first version of this requirement repeated a
batch on `foreign_key_violation`. It rejected a row lock in the select for two reasons: a retirement would wait for a
whole batch of 2,000 rows, and a select that waits for a row can itself deadlock with a retirement. The repetition
did not cover the deadlock at the foreign key's check. `SKIP LOCKED` waits for no row, and a batch of 200 rows makes
the retirement's wait about a second.)

*A batch with a chunk outside the domain (R68).* When a batch fails, the script prints the ids,
and only the ids, of the search rows of that batch whose chunk is outside the domain (`text` or `summary` is missing or no
string, or `tags` is present and no array: outside R68's domain; a chunk without `tags` is inside it), then the error, and stops. Every earlier batch is committed; no
ledger row is written **[O `E/16-domain.txt`, last part: 20 lists committed, the one id named, no ledger row]**. What
is done with such rows is the owner's decision (section 13).

**R35. The end.** `CREATE INDEX CONCURRENTLY IF NOT EXISTS ch_search_words_fts …`; then the check: no search row
without a list, no head without metadata lists, the index valid. Only then `INSERT INTO ch_schema_migrations
VALUES(36) ON CONFLICT DO NOTHING`. A failed check prints the three counts, writes nothing and ends the script with
`BUILD036.result|check-failed` and exit status 3.

**R36. An interrupted index build** leaves an invalid index: `DROP INDEX CONCURRENTLY ch_search_words_fts;` and the
script again. The start names these commands (R27).

**R37. One expression.** The script and the start run the same migration file, and the script's batches and the start's
fill call `ch_passage_words` and `ch_metadata_words`: there is no second expression to hold equal. The test compares
the outcomes.

**R38. Back-out.** Starting the previous release needs nothing (R30). `chronicle/scripts/down-036-search-words.sql`
(read-only preflight with the role check of R71, then `mode=apply` with the confirmation it names, as the other
down-scripts) removes the objects when they are no longer wanted: the two triggers, the table, the column
`ch_revision_info.words`, the seven
functions, ledger row 36. `down-036` prints `DOWN036.plan` and `DOWN036.result|…` and takes the variables of the other
down-scripts. After U5 see R24.

**R39. What the rebuild costs on production.** A batch's reading and cutting were measured there on 2026-12-05 as
read-only statements with the functions' bodies written out; the insert of the lists is not in these times **[O
`…/out/83-*.txt`, `…/out/84-id-order.txt`: production's server]**. The ids are version-3 UUIDs: id order is no
physical order (correlation 0.005), and a passage costs 1.75 to 1.9 uncached block reads of `ch_chunks` and its
out-of-line JSON (128 GB, not in the warm-up) at about 2.6 ms each. 2,000 passages took 10.3 to 11.3 s in one session,
8.8 to 9.6 s of it reading, and 7.3 to 8.0 s in each of six sessions side by side. For 5.9 million passages that is
about 9 hours in one session and about 1.1 hours with six sessions over disjoint ranges of ids **[I from O]**; more
sessions were not measured. (The first version of this requirement estimated 1.4 to 1.9 hours from the cut alone, 0.9
to 1.2 ms a passage on the test host, and named the reading as not measured.) A batch's row locks write the page of
each listed search row once more: besides the lists' own write-ahead log, up to the search table's heap again
(3.9 GB) in page images per checkpoint interval **[I, not measured]**. Index: 33 to 41 µs a row on the test host, so 3
to 4 minutes serial **[I from O]**; its concurrent build waits for every open transaction that holds a lock on
`ch_search_words`, a deletion of search rows in flight included **[O U2's rollback case]**. Disk: about 18 GB (R19),
and write-ahead log of the same order while it runs. Metadata lists: 12,094 heads, about 2 s, 9 MB.

*What the rebuild cost on production* **[M 2026-12-05: the runner's logs, `…/out/96-build-baseline-*.txt`,
`…/out/114-sizes-after-1.txt`, `…/out/101-*`, `…/out/108-*`]**, on 6.08 million search rows beside the serving
release. The read-only pass over every search row (the triggers' domain, R68, and the span shape of R59): 9.3 minutes
in six sessions; a block read cost 0.43 ms that day, not the 2.6 ms of the night's measurement above. The batches: 68
minutes in six sessions over ranges, 30,295 batches, with the script as it then was. Its `NOT EXISTS` ran as a merge
anti-join that read every list below the batch (0.17 s and 0.5 µs a list below, a batch) until, between an estimated
424,000 and 363,000 remaining rows of a range (the plans were read at steps), the planner changed to a nested loop;
from there a session listed about 1,300 rows a second. Unit U2c has given the lists the batch's bounds (R34); the
corrected script has not run at that size. A batch held its row locks 0.1 to 0.2 s whatever its length. Steps 4 to 6:
under 8 minutes, about 7 of them the index (1.9 GB; one parallel worker, `maintenance_work_mem` 1 GB); steps 1 to 4,
the 12,709 heads' metadata lists among them, took under 20 s. Write-ahead log from before the pass to the end: 55 GB
in 103 minutes with the service's own (about 1.2 GB in the pass's 15 minutes), 5.6 million page images; three
checkpoints were started by its volume (`max_wal_size` 16 GB). Disk: 19.6 GB (the table 3.1 GB and 13.8 GB out of line
with 0.2 GB of index, its primary key 0.3 GB, the word index 1.9 GB). At none of the monitor's polls, 24 s apart, did
a session of the service wait behind the rebuild; no deadlock, no restart, no reclaim of cached pages (memory 149 to
203 GB of 275).

**R71. The script runs as the tables' owner, and checks it.** Before any object the preflight compares `current_user`
with the owner of `ch_search_chunks` and of `ch_revision_info` (`pg_class.relowner`). When it is another role the
script stops, prints both names and how to become the owner: `psql -X -v ON_ERROR_STOP=1 -c 'SET ROLE <owner>' -f
chronicle/scripts/build-036-search-words.sql` in the admin session, or a session of that role. On production the
tables are owned by `chronicle` and the operator's admin session is `postgres`, a superuser **[F2]**. Without the
check the superuser would own `ch_search_words` and the functions: the trigger then runs the service's insert into a
table that the service's role may not write, so every publication of the serving release fails ("permission denied for
table ch_search_words"), and the next start's `CREATE OR REPLACE FUNCTION` fails ("must be owner of function") **[O
`E/18-owner.txt`]**. The operations text says the same.

**R72. The locks of the migration file beside a serving release.** The script runs the file under `lock_timeout` 5 s,
and under the start lock (R32): a release that starts at that moment waits for the script's step 2, within its own
lock timeout, and the script waits, without a bound, for a start's first phase.

| Statement | Lock | It waits for | While it waits, at most 5 s |
|---|---|---|---|
| `ALTER TABLE ch_revision_info ADD COLUMN words tsvector[]` | `ACCESS EXCLUSIVE` on `ch_revision_info` | every open transaction that has read or written the table | every statement of the service that needs the table queues behind it: every archive read and session read, every ingest |
| `CREATE TRIGGER ch_revision_words_written` | `SHARE ROW EXCLUSIVE` on `ch_revision_info` | open transactions that wrote the table (ingests) | new writes of the table queue; reads go on |
| `CREATE TABLE ch_search_words … REFERENCES ch_search_chunks` | `SHARE ROW EXCLUSIVE` on `ch_search_chunks` | open transactions that inserted or deleted search rows (the search-row writers, retirements) | new inserts and deletes of search rows queue; searches go on |
| `CREATE TRIGGER ch_search_words_written` | the same | the same | the same |
| the seven functions, the setting of the new table | no lock on a table of the service | | |

`SHARE ROW EXCLUSIVE` also waits for a `VACUUM`, an `ANALYZE` or an index build on the table; the outcome is the same, a
timeout, and the file is run again. (An automatic vacuum that blocks the statement is cancelled by PostgreSQL after
`deadlock_timeout`, unless it prevents wraparound **[I, not run]**.)

The lock modes were read from `pg_locks` on tables of the same shape **[O `E/17-locks.txt`]**. Once granted, each
statement is a change of the catalog (a nullable column without a default, a trigger, an empty table: no scan and no
rewrite **I**) and, in autocommit, releases its lock at once. A statement that waited longer than `lock_timeout` fails
("canceling statement due to lock timeout") and has changed nothing; a reader that asked while it waited was answered
when it gave up **[O the same file]**. So a statement of the service waits at most 5 s longer than it would have; the
service's own lock timeout is 35 s and its statement deadline 30 s, so only a statement that needed more than 25 s by
itself can fail from it **[I]**. The script stops at the statement that timed out; the file is run again, and its
guards pass over what exists.

A start that runs the file itself (R27 (2): a database on which the script has not run) holds the same locks until its
transaction commits. As for migrations 033 and 034 that first application is an offline step: the previous release
does not serve beside it. On a database on which the script has run, a start's guards find every object and take
no lock.

*Tests.* `SearchWordsMigrationTest` (PostgreSQL, databases of its own through `OwnedDatabase`, the script run by
`psql` as `SharedSessionsMigrationTest` and `EpochDownScriptTest` run theirs):
- "specified: the script builds what a start builds": the same archive (published sessions, a lineage with held rows,
  an unpublished head) once started by this release below the bounds and once given the script before the start; both
  have the same lists, metadata lists, objects (`pg_get_functiondef`, columns, triggers, index) and ledger (R25 to
  R28, R32, R37).
- "specified: the script can be interrupted and run again, and beside inserts": a run confined to half the ids, search
  rows published in between, the script again; every search row has its list; row 36 only after the last run (R29,
  R31, R34, R35).
- "specified: a deletion in flight neither makes the script wait nor stops its batches": a transaction of the case
  has deleted search rows and stays open; the script, confined to the range of all ids, lists every other row, and at
  no poll of `pg_locks` does a statement of its session wait for a lock; after the commit no list is without its
  search row (R31, R34).
- "specified: a search row whose deletion was rolled back is listed by the next run": the same with the whole script
  and a rollback; the only statement that waits is the index build; the run ends `check-failed` without row 36, and
  the next run lists the row and writes row 36 (R34, R35).
- "specified: a range that is no id is refused before any object": R34.
- "specified: a chunk outside the domain stops the script with its id": one search row whose chunk value is `{}`
  (planted with the trigger disabled); the script exits with an error, its output names that id and no other, the
  batches before it are committed, row 36 is absent (R34, R68).
- "specified: the script refuses another role than the tables' owner": a second role of the cluster owns the tables
  of a database of the case's own; run as the fixture's superuser the script stops before any object
  (`ch_search_words` does not exist afterwards) and names the owner; run with `SET ROLE` it builds (R71).
- "specified: a lock that is not granted in time leaves nothing": a transaction of the case holds `ch_revision_info`;
  the script (its `lock_timeout` given as a short value through a psql variable, the default asserted separately)
  stops with the timeout, the column does not exist; after the transaction ends the script again builds (R72).
- "specified: a large archive refuses the start until the lists are built": the bounds injected as constructor
  parameters (as `startupCandidateIndexBytes` is), `migration-required` with the script's name; after the script the
  start succeeds. `TimingDefaultsTest`'s way of asserting a production default is used for the two bounds (R27).
- "specified: an invalid word index refuses the start": R27 (1), R36.
- "specified: the previous release's statements keep the lists complete": the statements of `writeSearchRows`,
  `retireRangeStep` and `ArchiveProjection.info` as the release before this campaign has them (their SQL repeated in
  the test) against a migrated database (R30).
- "specified: the down-script leaves the schema as it was before migration 036": R38.
- "specified: step 2 waits for the start lock, and the wait is not bounded by its lock timeout": a connection of the
  case holds the lock; the script, given a short lock timeout, waits longer than that and has made no object; after
  the release it ends as without the lock (R32).
- "specified: the start lock is released before the batches": while the script is in its batches, and again while
  its index build waits, a connection of the case gets the lock (R32).
- "specified: sessions started together over ranges all end range-complete": six sessions at once on a database
  without the objects, each over a range of its own; a last run without a range ends `built` (R32, R34).
`NativeResourcesTest` and `META-INF/native-image/chronicle/native-image.properties` take the new migration file as they
took 034.

## 7. The archive statement

`PostgresArchiveIndex.compile`, used by `browse` and `sourceSearch` **[C `ArchiveIndex.scala:313-388`]**.

**R40. Modes.** `mode:lexical`: unchanged, statement and result (the `g`, `e` and `l` parts, the fragment tables, the
literal positions). `mode:semantic`: unchanged but for the test of R73. Hybrid (the default): the semantic part
unchanged but for that test; the lexical part is R41 to R45 and names neither `ch_archive_fragments` nor
`ch_epoch_fragments`.

**R41. The query of an operand.** With `W = WordRule.words(operand).mkString(" ")` and `P =
WordRule.parts(operand).mkString(" ")`, bound as text:
- no word: no lexical part (R9);
- `P == W`: `Q = phraseto_tsquery('english', W)`;
- else `Q = CASE WHEN numnode(phraseto_tsquery('english', P)) = numnode(phraseto_tsquery('simple', P)) THEN
  phraseto_tsquery('english', W) || phraseto_tsquery('english', P) ELSE phraseto_tsquery('english', W) END` (R8). Both
  sides of the comparison pass the same parser, and `simple` drops nothing: the counts are equal exactly when
  `english` dropped no part. No count of words enters it, so a word that the parser splits (R13) does not disturb
  it: for `archive index 5e907de146` both are 7, for `to string` 1 and 3, for `get by id` 3 and 5 **[F5; O
  `E/13-float-words.txt`, part 3]**.

**R42. The pieces part,** for text operand `i` that has a word, with the corpus as today plus the head's metadata
lists (`i.words AS metadata_words`; only in such a statement, R69):

```sql
w<i> AS MATERIALIZED(SELECT w.session_id, min(w.ordinal) AS ordinal
  FROM ch_search_words w JOIN corpus c ON c.id=w.session_id
  WHERE w.words @@ <Q> AND c.indexing_allowed
    AND <GenerationRows.piece("c.published","c.lineage","c.lineage_version","w")>
  GROUP BY w.session_id)
```

*Which pieces count:* those of the published generation of a session of the corpus whose owner's indexing is on: the
predicate `published` of the semantic part **[C `ArchiveIndex.scala:299`]** with the list row in the search row's
place. A staged generation, a replaced one and a superseded range are not counted, also while their rows wait for
retirement.

*Profile:* none is asked. A list needs no vector; the requirement of a compatible embedding space stays where it is,
on the read as a whole (`IndexProfiles.semantic`) and on the semantic part.

*The required field conjuncts* (`candidateFilter`) are not applied inside this part: they bound a window, and the
lexical part has none; the expression applies every field afterwards, as it does to today's lexical part.

**R43. The metadata part:** `v<i> AS MATERIALIZED(SELECT c.id FROM corpus c WHERE c.indexing_allowed AND EXISTS(SELECT 1
FROM unnest(c.metadata_words) value(list) WHERE value.list @@ <Q>))` (section 8).

*`<Q>` is evaluated once per statement and operand.* In R42 and R43 `<Q>` is written `(SELECT query FROM q<i>)`,
and the expression of R41 stands in a CTE of its own, `q<i> AS MATERIALIZED(SELECT … AS query)`, for each operand
that has a word. Written inline, a custom plan folds the expression to a constant, but a generic plan evaluates it
for every row the predicate rechecks: 351 ms against 42 ms for 60,000 rechecked rows, 69 ms against 26 ms for the
metadata part over 12,000 heads **[O U3's author, `…/campaign/evidence-u3/03-*`]**. The service's driver prepares a
statement that a connection repeats, and which plan the server then keeps at production's size is not known (8 of
8 custom on 3,300 rows **[O `04-*`]**). With the CTE the plan's conditions hold no `phraseto_tsquery` in either
mode. The planner no longer sees the query's words; R22 does not rest on them (no statistics, one fixed estimate).

**R44. Membership** of operand `i` in hybrid: `EXISTS(w<i>) OR EXISTS(v<i>) OR EXISTS(a<i>)`. `NOT` excludes what the
operand selected, as today.

**R45. `matchedView`** of a row that a text operand that is not negated selected: the published view when a piece
selected it (`w<i>` or `a<i>`); else the head's view (a metadata value in hybrid; in `mode:lexical` the literal match,
as today). The evidence of a hybrid row lives in the published view.

**R46. The total and its scope** keep their meaning: `total` counts every row the expression selects;
`textScope` is `BoundedCandidateSets` with `annChunkLimitPerOperand` in hybrid and semantic, `ExactLexical` in
`mode:lexical` and without a text operand. The word part is complete: no window, no limit.

**R47. Order under relevance.** As today: each text operand that is not negated adds 1/61 when the lexical part
selected the row (`w<i>` or `v<i>`; in `mode:lexical` `l<i>`) and 1/(60+rank) for the semantic part; then last
timestamp, then id.

**R48. The ranking gets a name.** `PostgresArchiveIndex.ranking = ArchiveRanking.named("postgres-words-1", <the
present score form>)`. A score now says something else than under the release before, so its relevance cursors
(version 3, no name) are refused `invalid` once after the upgrade, in every mode, `mode:lexical` included: the check
stands on the order of the page, not on its mode **[C `ArchiveIndex.scala:163-165`]**, and R40's "unchanged" speaks of a
request's statement and result, not of a cursor that the release before issued. Column-ordered cursors are not
affected. `ArchiveRanking.unnamed` stays: `ArchiveIndexContract` forges a foreign cursor with it **[C
`ArchiveIndexContract.scala:547`]**.

**R49. One state, authorization, deadline, budget:** unchanged. The parts are CTEs of the page statement and read its
snapshot; they join the corpus, which holds only what the reader may read.

**R50. The cost, stated honestly.** The lexical part of one operand reads the index entries of the operand's lexemes
and one row of `ch_search_words` for each piece that holds all of them; for a phrase (an operand of several words,
or one with parts) it also reads the list of each such piece to check adjacency. It is not bounded by a constant: it
grows with the number of those pieces, up to every published piece.
- **[P]** With the present index and wider rows: 395,612 pieces in 553 ms (1.4 µs a piece); a phrase rechecked 30,983
  rows in 428 ms (14 µs a row).
- **[O]** Here: 47,138 rows in 7 to 8 ms; phrases 5 to 8 µs a rechecked row (`E/08-plan.txt`, `E/07-table.txt`).
- **[I]** A word in every one of 5.8 million pieces is then about 8 s, and a phrase whose words all stand in two
  million pieces about 28 s: such a search can fail `deadline`. It fails; it is not cut and not replaced.
- The metadata part reads the lists of every head of the corpus: 18 ms for 12,000 heads **[O `E/09-metadata.txt`]**.
- Not in the default statement any more: the candidate fragments of the whole archive (0.4 to 9.9 s an operand **[P]**).

**R51. Indexing off, unpublished, newer than published.** A session whose owner's indexing is off is selected by no text
part, as today. A session without a published generation is found in hybrid only by its metadata values and by
fields; text newer than the publication only after it is published. `mode:lexical` finds both. This is the stated
change of membership **[P: of 150 sampled lost conversations a word, 0 to 24 have the word in no published piece]**.

**R52. `ArchiveSearchPolicy.configureLexical`** is called as today (hybrid and lexical): at least 16 MB a plan node
keeps
the bitmap of a frequent word exact.

**R69. Statements without a hybrid text operand keep their text.** The corpus is one text for every statement today
**[C `ArchiveIndex.scala:292`]**. It carries `i.words AS metadata_words` only when the statement has a text operand in
hybrid mode that has a word. Every other statement reads neither the metadata lists nor `ch_search_words` and has the
text it has without this campaign: the list page of the Archive view (no text operand; every open tab polls it), a
statement of fields only, `mode:lexical`, `mode:semantic` (but for its semantic part's test since unit U6, R73), and
the count of the visible pieces (`visibleCount`). A hybrid statement whose text operands have no word reads neither
list as well, but its text changes: such an operand has no lexical part at all (R9, R41, O5 (a)), so the statement
names no fragment table either (R40).

**R73. A semantic part tests a candidate's session without reading the corpus again** (unit U6, the owner's decision
Q81; section 14). The index pass of `a<i>` keeps a search row `ch` that the vector index returns when `CASE WHEN
ch.session_id IN (SELECT c.id FROM corpus c WHERE c.indexing_allowed AND (<restrictions>)) THEN <keyed> END` holds.
`<keyed>` is `GenerationRows.publishedPiece("ch")`: `(SELECT true FROM ch_sources ks WHERE ks.id=ch.session_id AND
(ks.published=ch.generation OR (SELECT true FROM ch_generations p WHERE p.id=ks.published AND
ks.published<>ch.generation AND <piece>)) OFFSET 0)`, where `<piece>` is `GenerationRows.piece` for `ks.published`
with p's lineage and version (the segments' probe). Until this unit the pass asked `(SELECT true FROM corpus c WHERE
c.id=ch.session_id AND <published> AND (<restrictions>) OFFSET 0)`, which PostgreSQL evaluates for every row the index
returns as a scan of the whole materialized corpus: as many rows as the reader has sessions.
- *The same rows.* The corpus has one row a session. For a row with `indexing_allowed` its `published`, `lineage` and
  `lineage_version` are those of the generation that `ch_sources.published` names, or NULL when there is none, and
  then no search row is a piece in either form. A row of the published generation needs no look at the generation's
  row: that row exists, because a search row's generation references `ch_generations` (migration 002), where
  `ch_sources.published` references nothing. The membership is never NULL **[C: the independent reader's answers 1, 2
  and 9]**. **[O `SemanticLegCorpusTest`, "specified: a semantic leg's index pass keeps the rows its previous text
  kept": the previous text stands in the test as history; three readers, ten expressions, indexing on and off. M
  production, the coordinator's derived text: both forms side by side in one snapshot, 1,000 rows each, equal ids and
  distances in order, 485 of them through the segments' probe]**
- *The order is fixed.* Between conditions joined by AND the planner chooses the order by estimated cost, and it put
  the lookups by key before the membership: every row the index returned then paid them, rows of sessions that the
  reader may not read included **[O the author's measurement on an owned cluster,
  `…/campaign/evidence-u6/05-forms-measured.log`: 61,000 lookups for 1,000 kept rows, 520 to 545 ms against 181 to 217
  ms]**. The CASE evaluates the membership first and the lookup only for a row of a session of the set. Nothing inside
  a CASE is pulled up into a join, so the scan of the vector index with its order and its limit stays the access path.
  The set does not depend on the row: PostgreSQL reads it from the corpus once and hashes it.
- *The generation's row only for a row of another origin,* under an explicit `ks.published<>ch.generation` (a one-time
  filter in the plan), as `GenerationRows.publishedInfo` reads for the MCP search. `GenerationLineageTest`'s bound for
  the archive's statement is with it "the corpus's two reads and one for each row of another origin"; it was "the
  corpus's two reads" (changed by ruling: U6-B of section 14).
- *Cost.* A candidate costs a probe of the hash table and, for a row of the reader's sessions, a lookup by key: 0.07
  to 0.19 s a part on production for a reader with 12,900 sessions, where the previous text took 2.2 to 3.0 s, 2.1 to
  2.9 s of it the scans of the corpus **[M, the product's statement at `f92bdf1f1`: the membership hashed, the corpus
  scanned once, 1,000 lookups of `ch_sources`, 12 of `ch_generations`; section 14]**. *Known limit:* the set is hashed
  while its estimated size fits the hash memory (`subplan_is_hashable`: the planner's estimate of the set's rows × 40
  bytes within `work_mem` × `hash_mem_multiplier`: about 210,000 rows at a `work_mem` of 4 MB, 840,000 at the 16 MB
  that a search with a word part sets at least, 3.4 million at the 64 MB of production's role) **[C the author's
  reading of PostgreSQL 18.7, `subselect.c`]**. Beyond that the corpus is scanned for every candidate again: with the
  hash refused, 4.7 to 7 ms a candidate at 20,000 sessions, against 17 to 21 ms for the previous text **[O the same
  log]**. The restrictions are then evaluated for every corpus row for every candidate, where the previous text
  compared the session first; with a restriction that is costly to evaluate this can exceed the measured figure **[C
  the reader's note; not measured]**. Nothing is specified for such a reader.
- *Unchanged:* the exact pass of a part, the corpus, the count of the visible pieces, the second pass, the order of
  the statement's arguments (the restrictions keep their place between the two vector arguments), and R40 to R52.
- *Tests.* `SemanticLegCorpusTest` (PostgreSQL): "specified: a semantic leg reads the corpus once, not once for every
  candidate" (the executed plan: the scan of the vector index with its order; the corpus scan inside the part has one
  loop, where the previous text had one for every row the index returned, 1,400 on the fixture; `ch_sources` by key
  only for rows of sessions of the set; `ch_generations` only for rows of another origin), and the case of the same
  rows. `GenerationLineageTest`: the bound as changed.

*Tests.*
- `ArchiveWordSearchTest` (PostgreSQL): R7's table and R8's examples through `browse` in hybrid mode with a vector that
  selects nothing else (the corpus holds more than `candidatesPerLeg` pieces nearer to the operand's vector than the
  session under test; `SemanticLegBudgetTest` and `IndexedSearchTest` show how such a corpus is arranged; where a
  case needs no membership, the word part is observed by its evidence and by its 1/61 in the score) (R41 to R44);
  a staged, a replaced and a superseded piece are not found, a held piece of an earlier origin is (R42); an
  unpublished head is found by a word of its title and not by a word of its text, and by both in `mode:lexical` (R43,
  R51); `matchedView` of each (R45); an operand without a word (R9, R41).
- `ArchiveWordSearchTest`, "specified: the hybrid statement reads no fragment table": the text of
  `PostgresArchiveIndex.statement` for hybrid names no `ch_archive_fragments` and no `ch_epoch_fragments` (R40).
- `ArchiveWordSearchTest`, "specified: a statement without a hybrid word operand reads no word list": the texts of
  `PostgresArchiveIndex.statement` for the empty expression, for fields only, for `mode:lexical` and `mode:semantic`
  with a text operand, and for a hybrid operand without a word name neither `ch_search_words` nor `metadata_words`
  nor `i.words`; the text for a hybrid operand with a word names all of them (R69).
- `ArchiveWordSearchTest`, the guard: `ArchiveIndex 5e907de146` is found by its parts in `PostgresArchiveIndex
  5e907de146`; `toString` does not find `to string` and finds `toString`; `fromJson` does not find `from_json`, and
  `from_json` finds `fromJson` (R8, R41, O1).
- `ArchiveWordSearchTest`, "regression: a word in every passage is read through the index": 5,000 synthetic search
  rows inserted by SQL; `EXPLAIN` of the hybrid page statement for a word that every one holds shows `Bitmap Index
  Scan on ch_search_words_fts` and no `Seq Scan on ch_search_words`, under `plan_cache_mode` `auto` and
  `force_generic_plan`; the lexical part with its predicate in the inline form and the text as a constant, as a
  custom plan saw it before the query moved into `q<i>`, over a copy of the table that has statistics shows the
  `Seq Scan` (the reproduction: `E/07-table.txt`; 5,000 passages of about 100 words) (R22, R42).
- `ArchiveWordSearchTest`, "specified: an operand's query is evaluated once, also in a generic plan": under
  `force_generic_plan` the plan of the prepared page statement (not executed) has `phraseto_tsquery` in no
  condition, for an operand of one word, one with parts, and both in one statement (R43).
- `ArchiveRelevanceTest`: the present cases with the lexical term coming from words and metadata (R47);
  `ArchiveIndexContract`, "a relevance cursor names its rule": the PostgreSQL rule's name and the refusal of the
  unnamed cursor (R48).
- `ArchiveIndexContract` (both stores), changed cases: section 10.

## 8. Metadata values

**Decision.** `ch_revision_info` gets a nullable column `words tsvector[]`: one list (R12) for each value of
`ArchiveProjection.metadataValues`, no index. The archive statement evaluates it for the heads of the corpus (R43).

*Why an array:* a phrase must not run from one value into the next, and up to 42 values with gaps of 1,024 do not fit
the positions of one vector. *Why stored:* computed at the read it costs 260 ms an operand for 12,000 heads, stored
18 ms; 747 bytes a head **[O `E/09-metadata.txt`]**.

**R53. Written at ingest, by the database:**

```sql
CREATE OR REPLACE FUNCTION ch_write_revision_words() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  NEW.words := ch_metadata_words(NEW.metadata, NEW.source);
  RETURN NEW;
END;
$$;
CREATE TRIGGER ch_revision_words_written BEFORE INSERT ON ch_revision_info
  FOR EACH ROW EXECUTE FUNCTION ch_write_revision_words();
```

So every revision stored after the migration file ran has its lists, whichever release stored it (R29, R30). The
domain of the function, and what happens outside it: R68.

**R54. Rebuilt once, for heads only:** `UPDATE ch_revision_info i SET words = ch_metadata_words(i.metadata, i.source)
FROM ch_sources s WHERE i.session_id=s.id AND i.revision=s.revision AND i.words IS NULL` (script step 4; a small start,
R28). A head only ever moves to a newer row, which the trigger filled, so after this statement every head has its
lists for good. Older revisions keep `NULL`: nothing reads them.

**R55.** A source's generated tags are not metadata values; they are in the lists of its pieces (R16). The tags of the
metadata are values.

**R56.** A head whose `words` is `NULL` is selected by no metadata part. After a start none exists (R26, R54):
`SearchWordsMigrationTest` asserts it for both ways of building.

*Tests.* `WordRulePostgresTest` (R15); `SearchWordsStorageTest`, "specified: every stored revision has its metadata
lists" (an ingest of each layout: epoch, legacy, backfill) (R53); `ArchiveWordSearchTest` (R43: title, project, branch,
a tag; a phrase inside one value is found and across two values is not).

## 9. Evidence for a word match

`ArchiveSearchWitnesses.read`, `Search.tsx` **[C]**. Under O2 (a) the API model is unchanged.

**R57. What the page statement keeps.** For each row of the page and each text operand that is not negated, in the
operands' order: the lowest ordinal of a matching piece (`w<i>.ordinal`, R42). At most
`ArchiveSearchPolicy.maximumMatches` of them are read.

**R58. The piece** is read through the row's published view by its ordinal (`GenerationRows.chunks(generation, ordinal,
1)`), charged and validated as a semantic witness is (same session, one span, the view's generation).

**R59. The place.** `WordRule.place(text: String, operand: String): Option[TextFold.Occurrence]`, pure. A *place* of a
list of words is where they stand as adjacent `words(text)` or adjacent `parts(text)`, compared as folded words
without stemming; its span runs from the first byte of the code point whose fold holds the first character of the
first word to the last byte of the code point whose fold holds the last character of the last word, in UTF-8 bytes of
`text`. The result is the place of `words(operand)` that starts first, of those the longest; only when
`words(operand)` stand nowhere, the place of `parts(operand)` chosen the same way. So for typed `toString`, whose
parts R8 does not ask, a `toString` in the text is marked and an earlier `to string` is not. (Left: a piece that
matched by stem or in its summary, and whose text holds `to string` and no `toString`, gets that place; the pure
function does not know the store's stop words.) An operand without a word has no place (R9); an unpaired surrogate,
which no store holds, counts three bytes, as in `TextFold.occurrence`. The evidence is
`ArchiveSourceMatch(published view, span, Literal, operand, None)` with
- the place in the piece's text, moved by the piece's span start (a piece's text is the bytes of its span **[C
  `ProblemPassages.scala:63`]**; a text whose byte length is not the span's fails the read `projection`), or
- the piece's whole span when there is no such place: the match was by stem (`gateways` for `gateway`), or in the
  summary or tags.

**R60. Order and number.** The word places first, by operand; then the semantic pieces as today, a piece already shown
as a word place left out; at most `maximumMatches` in all. A row selected only by a metadata value has no evidence,
as a head that holds an operand only in its metadata has none today. In `mode:lexical` and `mode:semantic` the
evidence is today's.

**R61. Web.** `Search.tsx`'s hint of a hit of kind `Literal` reads "Text match for <operand>" (section 10). The link of
a hit lands on the span, as today. The client's check of a page (`web/src/search-source.ts`,
`validateArchiveSearchPage`) accepts a `Literal` match pinned to the head's view (the literal of `mode:lexical`) or
to the row's published view (the place of a word, R59), in both cases without a summary, and refuses any other
view. One file holds a result that both sides test, `chronicle/tests/archive-search-word-place.json`: a case of
`ArchiveSearchTest` produces it from a real hybrid search (the ids replaced by fixed ones in order of first
appearance) and compares it with the committed file; a case of `web/tests/archive-search-source.test.ts` decodes it
with the generated codec and passes it through that check. The file is regenerated only together with the client.

**R78. What a page charges, and the search's own bound** (added with U8, section 14: R58 says how one piece is charged,
and no requirement had added the charges of a page up). Every archive search has a source budget of its own, whatever
its caller's: `ArchiveSearchPolicy.maximumSourceBytes`, 256 KiB of the JSON text of what the search selects. A value
is charged before it is fetched or decoded, and every charge is passed on to the caller's budget. A page charges
- its rows and the lookahead row, eleven for a page of ten; a row carries its tags twice (`tags`, `tag_values`);
- for every place a returned row shows, a word's (R59) and a semantic piece's alike: the view it is read through and
  the whole stored piece (`GenerationRows.chunks`, `GenerationRows.chunk`), whatever part of it the place needs.

A page whose rows all show `maximumMatches` places therefore reads twenty pieces. At production's median sizes (a
piece 2,659 bytes, a row 2,200) such a page charges about 80 KB; the largest of 120 pages sampled there charged 180 KB
(section 14, "Measured on production for U8"). The serialized result has a bound of its own, `maximumResultBytes`
(128 KiB), and a page that the source budget admits can exceed it. Both refusals are `read-budget` with nothing
returned, each in its own words: "archive search source byte budget exceeded" and "archive search result byte budget
exceeded". `CONTRACT.md`'s sentence on the search's admission names 256KiB (section 10, item 10).

*Tests.* `WordRuleTest`: `place` on fixed values (the typed forms of R7 in a path, a camel-case name and a sentence;
U+0130; a capital sigma; a stem-only match gives none; `toString` in `to string … toString` gives the second, and in
`to string` alone the first). `ArchiveSearchTest` and `ArchiveLiteralWitnessTest`: hybrid
evidence of a word in a piece's text (the exact bytes), by stem (the piece), in a summary only (the piece), with a
semantic piece (order, no piece twice), metadata only (none); budget charges as for a semantic witness (R57 to R60).
`ArchiveIndexContract`: section 10.
`ArchiveSearchSourceBudgetTest` (PostgreSQL, R78): over eleven sessions whose pieces and rows have production's median
sizes, a default search for two words is answered with the place of each word in every row, and its page charges
eleven rows, twenty views and twenty whole pieces, more than 64 KiB and within the bound; the same sessions with
short pieces are the control; a page over the bound, and a page within it whose result is over the result's bound,
are refused each in its own words. `ArchiveIndexContract` (both stores): a page one byte over the bound is refused in
the bound's words for an unrestricted caller.

## 10. The contract texts that change

Paragraphs are named by their first words: other branches edit the same files and line numbers move.

**`chronicle/CONTRACT.md`**

1. "Archive is all authorized live raw HEADs …": the sentence "Text membership is exact normalized HEAD literal
   matching in Lexical, bounded published ANN membership in Semantic, and the UNBOUNDED exact lexical union with
   bounded ANN in Hybrid." becomes:
   > Text membership is exact normalized HEAD literal matching in Lexical and bounded published ANN membership in
   > Semantic. In Hybrid it is that ANN membership or a word match: a piece of the published generation, or a metadata
   > value of the HEAD, holds the operand's words as a phrase under the store's word rule. The word match has no
   > candidate bound. On PostgreSQL the rule cuts at every character that is not a letter or a digit, also at a change
   > of case while keeping the compound, and stems with the `english` configuration (`WordRule`,
   > `docs/drafts/20261204-2000-chronicle-word-search-spec.md`). A HEAD that is not published, and text newer than its
   > publication, match in Hybrid only by metadata; Lexical finds them.
2. "Boolean membership, HEAD substring fragments, …": "For every distinct positive text operand, Lexical/Hybrid literal
   membership contributes `1/61`." becomes "… Lexical literal membership and Hybrid word membership contribute `1/61`."
   The last sentence, "Literal HEAD membership stays unbounded, including stale or unindexed heads beyond the ANN chunk
   limit.", becomes "Lexical literal membership stays unbounded, including stale or unindexed heads; Hybrid word
   membership is unbounded over published pieces and HEAD metadata."
3. "Literal evidence is binary …": the last sentence becomes "Dashboard Lexical substring retrieval remains distinct
   from MCP's published-passage websearch/RRF algorithm; Dashboard Hybrid and MCP read the same word lists."
   The clause after the semicolon holds only when U4 is on `main` too: U3 writes the sentence without it (section 12).
4. "Each `ArchiveSourceMatch{view,span,kind,operand,summary}` …": "Literal evidence selects actual HEAD messages using
   PostgreSQL whole-field `lower`/`strpos`, never metadata fragments or a fabricated first chunk." becomes "In
   Lexical, literal evidence selects actual HEAD messages using PostgreSQL whole-field `lower`/`strpos`, never metadata
   fragments or a fabricated first chunk." After "… fails rather than returning an unrelated preview." add: "In
   Hybrid, `Literal` evidence is a word match: the published view and the bytes where the
   operand's words stand in the lowest matching piece's text as typed, else that piece's whole span (a match by stem,
   or in the piece's summary or tags)."
5. "Semantic evidence comes only from …": "when both kinds exist, one literal span and one semantic span; otherwise up
   to two literals, or the first real spans from at most two selected candidate chunks" becomes "word or literal
   places first (in Hybrid one a positive operand, in the operands' order), then semantic chunks not already shown, two
   in all".
6. "`ArchiveSearchPolicy` bounds page size …": "to reduce lossy trigram bitmap rechecks" becomes "to reduce lossy
   bitmap rechecks".
7. (U4) The line "`SearchResult{hits,total,countScope:…` … Lexical search uses an indexable `document @@
   websearch_to_tsquery` GIN predicate" becomes "… an indexable `words @@ websearch_to_tsquery` GIN predicate over the
   pieces' word lists; each typed term and phrase is cut into words first (`gateway_deploy.py` is the phrase `gateway
   deploy py`)"; and "MCP `search_sessions` retains its existing structured filters and PostgreSQL websearch query
   contract" gets ", applied to the word-cut terms".
8. (U4) "Exact ties (equal cover density, …": "A candidate receives lexical RRF credit only when its document satisfies
   the full `@@ websearch_to_tsquery('english', query)` predicate" becomes "… only when its word list satisfies the
   full `@@ websearch_to_tsquery('english', …)` predicate of the word-cut query". The same paragraph's first sentence
   says where a chunk's place is read (added while U4 was reviewed, U4-E of section 14): "(Hybrid's ranking and
   lexical leg, and Lexical with a text, read it from the chunk's word list; a semantic leg's exact pass, Semantic
   and the empty Lexical query read the search row's, unknown for rows published before it: last)".

9. (U3, added by ruling while it was built) "Column ordering retains version2 opaque cursors.": the second sentence
   becomes "Relevance uses version4 with the name of the store's ranking (`postgres-words-1`), exact numeric score
   text and nullable timestamp, binding the exact expression, reader, requested column tuple and UUID. A relevance
   cursor of another ranking, or the unnamed version3 cursor of a release before the word search, fails `invalid`:
   the page is asked again from its start." (R48).
10. (U8) "`ArchiveSearchPolicy` bounds page size …": "Mandatory cumulative source/locator admission is64KiB" becomes
    "… is256KiB" (R78).

**`chronicle/web/README.md`** (U3), "The small Search syntax popover explains …": "Hybrid's unbounded exact lexical
union" becomes "Hybrid's whole-word matching in published passages and metadata".

**`chronicle/README.md`** (U4): in "Current semantic/hybrid queries require …", after "Current lexical queries use the
GIN `@@` predicate and report exact matching-session totals." add: "They read the pieces' word lists (text, summary and
tags cut at every character that is not a letter or a digit and at changes of case, stemmed); a typed term is cut the
same way, without the case cut." The README says nothing of archive text operands today and gets nothing for them.

**`ArchiveIndex` trait documentation** (`ArchiveIndex.scala`), "The expression": "in `Hybrid` both." becomes:
> in `Hybrid` the sessions of that window and the sessions that the operand's words select: those with a piece of the
> published generation, or with a metadata value of the head, that matches the operand in the backend's language of
> words (which words a text has and how they are compared is the backend's, owner decisions Q254 and Q70; the cut
> `WordRule` is there for every backend), among the universe's sessions whose owner's indexing is on. This part has
> no window: it is complete.

"`matchedView`": becomes "of a row: the published view when a text operand that is not negated selected it through a
piece (its words in `Hybrid`, its window); else the head's view when one selected it literally (`Lexical`) or by a
metadata value (`Hybrid`); none when none did." In "Literal evidence (not in `Semantic` mode)": "(`Lexical` mode)", and
a new item: "''Word'' evidence (`Hybrid` mode): for each text operand that is not negated, in their order, the piece
of the lowest ordinal that matches it: the published view and the bytes where the operand stands in the piece's text
([[WordRule.place]]), else the piece's span; its kind is `Literal`." "When both kinds exist, …" becomes "Word or
literal places first, then semantic pieces not already shown, up to the bound."
`PostgresArchiveIndex.ranking`'s comment names the rule and says "a literal match (`Lexical`) or a word match
(`Hybrid`)".

**`ArchiveIndexContract`** (both stores). A hybrid case asserts only what holds under any store's word rule: operands
are single words in small letters that no stemmer changes and no stop list holds, stored between spaces.
- The case that ends with `hybrid.matchedView` (`ArchiveIndexContract.scala:231-234`): the hybrid search for the word of
  the unpublished head revision selects the row through its window, so `matchedView` is the published view and the
  message read through it is the published one; a new line asserts the head's view for `mode:lexical successor`.
- The loops over `List("lexical","semantic","hybrid")` (`:242`, `:523`) and the indexing case (`:570`) keep their
  assertions where the hybrid row is published; where a loop relies on hybrid finding text of a head that is not
  published, the hybrid leg expects what R51 says.
- The case "semantic witnesses come from exact retained candidates, not first chunks, and coexist with a newer HEAD
  pin" (added by ruling; the first list had missed it): the hybrid search for the word of the unpublished head
  revision asserts the published view as `matchedView`, every match `Semantic` at the published view and the nearest
  retained piece first, without a number of matches; a new line asserts the head's view and a `Literal` first match
  for `mode:lexical needle`.
- The case of the word place also holds a piece that begins inside its message: the place is moved by the piece's
  span start (R59).
- New cases: "specified: hybrid finds a word of a published piece and of a head's metadata, and not a part of a word";
  "specified: hybrid does not find text that is not published; lexical does"; "specified: hybrid evidence of a word is
  a place in a published piece".
`MemorySearch` (the in-memory store) gets the hybrid word part in its own language of words, over the published
pieces' documents and the head's metadata values, and says so under "What a backend defines".

**Web UI.**

| Place | Today | New |
|---|---|---|
| `ExpressionEditor.tsx:30` | "… Semantic uses bounded published-chunk candidates; Hybrid also includes exact lexical HEAD matches." | "… Semantic uses bounded published-chunk candidates; Hybrid also matches whole words, stemmed, in published passages and in metadata such as title, project and branch: a word inside a path, a file name or a camel-case name counts, a part of a word does not." |
| `Search.tsx:124` | "Up to N published chunks per text operand, not a row cap. Hybrid also includes exact lexical HEAD matches. " | "Up to N published chunks per text operand, not a row cap. Hybrid also includes whole-word matches in published passages and metadata. " |
| `Search.tsx:91` | chip "exact text only · not indexed", hint "Not indexed yet: matched by exact text only" | chip "not indexed", hint "Not indexed yet: found by its metadata, or by exact text with mode:lexical" |
| `Search.tsx:44` | "Literal match for …" | "Text match for …" |
| `Search.tsx:182` | "Plain words find passages by meaning and by exact text." | "Plain words find passages by meaning and by whole words." |
| `Archive.tsx:183` | "… Its total is exact under those bounded candidate sets." | "… Its total is exact under those bounded candidate sets. Text also matches whole words in published passages and metadata." |

`web/tests-browser/search-serp.mjs:197` asserts the second string and changes with it. `web/src/search-source.ts`
gets the rule of R61, with a unit case and a browser case of a `Literal` at the published view.

**For the ClickHouse campaign** (its files are not edited; this is a report to it). Under the new wording its
`ArchiveIndex` adapter implements for hybrid: the window as designed; the word part over the pieces by its own
`words-v1` (the text index over `words` that its design 5.3 already has for `SearchIndex`), and over the head's
metadata values by the same rule (their words computed in the adapter or stored); `mode:lexical` stays the port's
literal rule. So its question Q-C8 (the literal scan at an archive's size) no longer concerns the default mode, only
`mode:lexical` and Find. Whether Q254 covers this is O3: as worded it does ("ranking and the lexical query language
are backend-defined"), but it was decided for `SearchIndex` while the archive's operands were port-fixed; the
coordinator decided O3 (a), and the owner keeps it (Q75). Two differences of the stores to tell that campaign:
PostgreSQL stems and cuts at case, `words-v1` does
neither; `WordRule`'s word class differs from `words-v1`'s in 2,410 scalar values (section 2). No contradiction with
that campaign's decisions was found.

## 11. The MCP search

`PostgresSearch.statement` **[C `Search.scala:316-345`]**: `websearch_to_tsquery('english', ?)` over
`ch_search_chunks.document`, and the shared `CandidateSql.rerankCtes`, which names a column `document` and binds the
query text to `websearch_to_tsquery('english', ?)` twice.

**Decision.** A later unit than the archive default (U4, parallel to U3). Until it lands, the MCP search reads
`document` and `ch_search_fts` by today's rule while the web default reads the lists; both are written. From U4 on it
reads `ch_search_words`: the list as the candidates' `document`, the rewritten query text wherever the query text is
bound. `shared/` is not changed.

**R62. The rewrite,** `WordRule.websearch(text: String): String`, pure. The text is read left to right as items: a
quoted phrase (from a `"` to the next `"` or the end), or a run of characters that are neither whitespace nor `"`.
- A run that is `or` in any ASCII case is emitted as `or`.
- Of any other run the leading `-` characters are emitted as they are; then, when something follows them, `"`, the
  `words` of the rest joined by single spaces, `"`.
- A phrase is emitted as `"`, its `words` joined by single spaces, `"`.
- The items are joined by single spaces.
- *Whitespace* in this requirement is exactly six characters, U+0009 to U+000D and U+0020: the ones that separate
  items in PostgreSQL's parser. Every other character, a no-break or an ideographic space included, belongs to its run
  or its phrase and is cut by `words`, as PostgreSQL reads such a run as one item today **[O
  `…/out/76-websearch-spaces.txt`, `77-websearch-ascii-spaces.txt`, `79-websearch-more.txt`: the six and 23 other space
  and control characters, on production's server, own strings; that no further character separates is inferred, I]**.

So `gateway_deploy.py` becomes `"gateway deploy py"`, `-flake.lock terraform` becomes `-"flake lock" "terraform"`,
`statement_timeout OR lock_timeout` becomes `"statement timeout" or "lock timeout"`, and an item without a word
becomes `""`, which PostgreSQL drops as it drops a stop word; a run of dashes alone has nothing after its dashes and
stays as it is (`-`, `--`). No case cut on this side (O4).

**R63. The syntax survives where there is nothing to cut.** For a text made of words of small ASCII letters and
digits, `or`, dashes, quotes and spaces in any arrangement *in which no dash stands directly after a letter or a
digit*, `websearch_to_tsquery('english', websearch(text))` equals `websearch_to_tsquery('english', text)`.
*Observed:* 0 of the 138,868 generated texts of that kind differ (5,822 with OR, 25,070 with NOT, 3,679 with a
phrase; `E/11-rewrite.txt`, second table). A dash directly after a letter or a digit is a hyphen inside a term, and
there the rewrite changes the query on purpose: the hyphen is a separator, as on the stored side, so `a-x1` becomes
`"a x1"`; of all 200,024 generated texts, 23,685 hold such a hyphen and differ (the same file, first table).
Precedence on PostgreSQL 18 **[O `E/05-websearch.txt`]**: AND binds tighter than `or` (`a1 b1 or
c1 d1` is `a1 & b1 | c1 & d1`); a leading `-` negates the next term or phrase, also across a space; there is no
grouping; `or` inside quotes is a stop word of the phrase.

**R64. What changes for a caller.** A term with punctuation is a phrase of its words instead of one token
(`gateway_deploy.py`, `flake.lock`, `kubectl-get-pods`), matched against lists that are cut the same way: a lexical
search finds the word in paths, file names, dotted names and URLs, where today it returns 4 of the 746 conversations
that the whole-word rule lost for `terraform` and 3 of 1,051 for `gateway` **[F7, `…/out/72-mcp-lexical-totals.txt`]**.
The parts of a camel-case name in a passage are found when typed as words. Scores change (a list holds each word
twice); scores are the store's (Q254). A run that is exactly `or`, between whitespace or quotes and in any
ASCII case, is the operator, as today (`"a"or"b"`); `or.`, which PostgreSQL reads as the operator today when a term
follows, is an operand, and its word a stop word **[O `…/out/79-websearch-more.txt`]**.

Words joined inside one run by `!`, `&`, `|`, `(`, `)` or `:` are a phrase. PostgreSQL's parser ends an item at each
of these characters, so today `fn(arg)`, `alpha|beta` and `key:value` are two terms joined by AND; rewritten they are
`"fn arg"`, `"alpha beta"` and `"key value"`, and a leading dash negates the whole run (`-fn(arg) xray`: today
`!fn & arg & xray`, rewritten `!(fn <-> arg) & xray`) **[O `…/out/78-websearch-operator-characters.txt`,
`80-websearch-closing-parenthesis.txt`: each of the six between two words that are no stop words]**. It is the
hyphen's case again (R63): the run is cut as stored text is. The generator of R63 has none of these characters. A
passage that holds the two words apart is found today and not afterwards. (Ruling of the campaign's coordinator,
2026-12-04, kept by the owner (decision Q75); the alternative was to end a run at these characters as PostgreSQL does.)

*What is lost against today.* A hyphenated or dotted term whose words are all stop words: stored `use for-each here`
holds today the lexeme `for-each`, which typed `for-each` matches; the rewrite gives `"for each"`, an empty query, no
row. The same for `it.each`, `if-then`, `do-while`, `or-a` **[O `E/14-stop-compounds.txt`]**. It follows from O1 (a).
A term with one word that is no stop word still matches (`read-only` is asked as `read`, `flake.lock` as `flake lock`).

**R65. Statements.** Lexical mode with a text reads `ch_search_words` alone (it has every column the authorization and
the order need: a chunk's place in its session is the list row's `ordinal`). Hybrid: the nearest pieces as today,
joined to their lists by id; the lexical leg takes its best `candidatesPerLeg` pieces from `ch_search_words` (profile
compatible, list matches, authorized, scope) and joins `ch_search_chunks` for the vectors of those. The empty query
lists the sessions with a piece, as today (every search row has a list, R20). It is the typed text being empty,
tested where today's code tests it **[C `Search.scala:322`]**; every other typed text is bound rewritten. *The empty
lexical query does not read the lists:* under a scope ("is this session indexed") it would scan every list, where
today it reaches the scope's rows through the index `ch_search_session` of `ch_search_chunks`; R22 gives the lists
no index on `session_id`. Its statement stays today's on `ch_search_chunks`, without `document` and with the lexical
score the constant 0 (U4-B of section 14). A text without a lexeme (`->`, `!=`, blanks only) is no empty query: it
matches nothing in lexical mode, today and rewritten alike; the rewrites are `-""`, `""` and the empty text **[O
`…/out/81-empty-tsquery.txt`, `82-rewritten-arrow.txt`: production's server, own strings]**. The scope's predicate
stands on the list row's `session_id`. Today's lexical leg tests the vector's dimension before its limit **[C
`Search.scala:339`]**; the list row has no vector, so the leg selects without that test and keeps it where it joins
`ch_search_chunks`. This move changes the candidates only where a piece of a compatible profile holds a vector of
another dimension **[I]**; rows the product wrote cannot hold one **[C `Retrieval.scala:38-40`,
`IndexProfiles.scala:79-80`, `:99`, `Database.scala:808`: U4's author]**. *Semantic mode* reads no list. The shared
rerank asks the candidates of every mode for a column `document` **[C `CandidateSql.scala:26-28`]**; the semantic
statement gives it `NULL::tsvector`, so that no statement reads a table's `document` (the offer to U5). Its results
do not change: the lexical score orders only a window that semantic mode does not read (U4-C of section 14).

**R66.** `PostgresSearch.searchLegacy` (the suites' oracle) computes `ch_passage_words(ch.value)` in its statement and
takes the same rewritten text, so that it stays the oracle of the same rule.

**R67.** The tool description of `search_sessions` (`Mcp.scala`, `queryField`) gets one sentence: "Each term and phrase
is cut into words at every character that is not a letter or a digit (gateway_deploy.py is the phrase gateway deploy
py); passages are indexed by the same cut and by the parts of camel-case names."

**R74. A text that matches very many pieces** (unit U7; the owner's decisions Q82 and Q83; section 14). R65's
statements rank every piece whose list matches: they read its list, compute its score and decide the reader's access,
piece by piece, and a single word in 1.5 million pieces ran into the statement deadline that way. Two numbers bound
the ranking: `SearchPolicy.rankedPieces` = 200,000 and `SearchPolicy.rankedSessionPieces` = 8 (the owner's, Q83). The
adapter has them as `LexicalRanking`, bound in the plugin (`LexicalRanking.production`); a test gives it others.
- *Lexical mode with a text.* While the text matches at most 200,000 pieces that the search can return (the reader's,
  after the filter, inside the scope), every one of them is ranked and the result is the one R65's statement gives:
  hits, scores, order and `total`. Above that every session with a matching piece is still a hit, `total` is still the
  exact number of those sessions (`ExactMatches`, no `rankingLimit`), and a session's score and chunk are the best of
  its first 8 matching pieces, "first" in the order the tie-break has within a session (the chunk's place in its
  session, then its id). A session with at most 8 matching pieces is scored as ever.
- *Hybrid with a text.* Above 200,000 matching pieces of a compatible profile the lexical leg takes its best
  `candidatesPerLeg` pieces among each session's first 8 matching pieces. The semantic leg, the union, the rerank,
  `total`, `countScope` and `rankingLimit` are as in R65.
- *Unchanged:* the empty query, semantic mode, facets and tags, `searchLegacy` (the suites' oracle ranks every piece),
  the API model, `MemorySearch` and the ClickHouse store: from which of a session's pieces a score is taken is a
  store's own, as a score is, and no fixture of the contract suite has 200,000 matching pieces.

**R75. One count chooses between two statements.** Before the page statement of a search with a text in lexical or
hybrid mode, `PostgresSearch.bound` counts the word lists that hold the text's words together, up to one past 200,000
and no further: `SELECT CASE WHEN bound.tree<>'T' THEN (SELECT count(*) FROM (SELECT 1 FROM ch_search_words ch WHERE
ch.words @@ regexp_replace(bound.tree,'<(-|[0-9]+)>','&','g')::tsquery LIMIT ?) m) END FROM (SELECT
querytree(websearch_to_tsquery('english',?)) AS tree) bound`. `querytree` gives the query without its negated parts,
and each phrase operator is read as AND, so the count is an upper bound of the matching pieces that the index answers
without reading a list (a phrase's own query has every list that holds its words read, to compare the words' places).
The replacement works on the tree's text and cannot meet a lexeme: the bound text is R62's, whose words are of letters
and digits alone. A text without an indexable part (a negation only) has the tree `T`, may match any list and is not
counted. Since U10 the statement returns a second column beside the count, whether the text has a phrase (R82); the
count itself, its limit and its plan are as they were.
- *At most 200,000 lists:* R65's statement, byte for byte as before this unit (since U10 with another scope clause where
  the search has a scope: R86). The count applies no authorization, no filter and no scope (a scope had no index on the
  lists then, and U10 leaves the count as it was): it decides which statement runs and never what a search returns, and
  every matching piece of every reader is among the lists counted.
- *More, or no count:* the statement for many matches. `corpus` is the reader's sessions as the facets have them
  (readable, the owner's indexing on, a published generation, the filter, the scope). `picked` is the list rows of
  those sessions that match the text and are pieces of the session's published generation (`GenerationRows.piece`; in
  hybrid of a compatible profile), taken without their lists: all of them while they are at most 200,000, else the
  first 8 of each session in the tie-break's order. How the statement finds them is R79 (since U9; before it every
  matching piece was tested, sorted and numbered). Only the picked pieces' lists are read, by key, and ranked; from
  there the statement is R65's. So a phrase or a negation whose words stand together in more than 200,000 lists while
  at most 200,000 pieces match has every piece ranked, by this statement. Since U10 the statement for many matches has
  two forms, of which R82 says which a text takes: R79's, and the one that reads the lists through the index of a list's
  place (R81 without a scope, R85 under one). Both pick the same pieces.
- *The reader's access* is decided once a session here and once a piece in R65's statement. They admit the same
  pieces: the access test of a piece reads the metadata of the piece's own revision where the piece is the published
  generation's own row, and the corpus that of the generation's revision, which is the same revision in every row a
  publication writes **[C `PassageStorage.scala:328`: the author and the independent reader; M production 2026-12-05:
  of 6,136,487 list rows none has a revision other than its generation's]**.
- *Once a search.* The count is taken in the read's transaction when the first pass has built R65's statement, so that
  what a search refuses before it reads is refused first, and its choice holds for both passes of a hybrid search. It
  is not charged to the read budget, as the count of the visible set is not.

**R76. The cost, as measured on production's lists** (2026-12-05; the product's two statements at `e0fe68337` with
production's parameters, read-only; the reader who owns all 12,818 sessions of the corpus; lexical mode; section 14).
- *The count:* 23 to 37 ms for a text whose words stand together in 1,670 to 7,140 lists (searches of about 100 and
  240 ms), and 0.5 to 0.7 s when it stops at the bound. It reads no list; PostgreSQL reads the table's row of every
  counted match for its visibility.
- *The statement for many matches:* 4.0 s for a word in 0.48 million pieces, 9.0 to 11.0 s for one in 1.51 million,
  and 16.4 to 18.5 s for words in 2.4 to 4.5 million (the most frequent of 46 words tried stands in 78 % of all
  lists). The time is linear in the matching pieces: their rows are read, joined to the corpus and sorted to number
  each session's pieces (for 4.5 million: 3.1 s, 4.5 s and 5.3 s, the sort on disk with 292 MB), and then about 96,000
  lists are ranked (3.4 s).
- *Known limits, recorded by the owner's decision Q84 and not corrected here.* The deadline of 30 s is about 1.6 to
  1.8 times away in matching pieces for the most frequent words, and the archive grew by 4.7 % a day on the afternoon
  of the measurement: the rule answers every word tried today, and not for good. A phrase of frequent words that
  matches few pieces is slower than before this unit, by the count and by a second read of the matched lists (`error
  message`, 71,117 matching pieces: 0.7 s and 7.7 s against 5.6 s). The extra grows with the matching pieces up to the
  number; near 200,000 it was not measured, and the one measured pair, read linearly, gives 6 to 7 s. A phrase that
  needed more than about 20 s can therefore now run into the deadline, and one that needed a few seconds into the 5 s
  of an admitted read (the dashboard's MCP tester). A search for a negated word alone reads every list, as before. A
  design with durable headroom is a later proposal to the owner.
- *Hybrid mode and a scope, measured with the product's statements* (the same day, section 14). Hybrid mode's
  statement for many matches took 9.8 to 10.0 s for the word in 1.51 million pieces, where lexical mode's took 9.6 s:
  the profile test is a filter of the scan of the lists and runs for every matching row before the join with the
  reader's sessions, about 1.2 s for 1.5 million. Under a scope a frequent word takes the statement for many matches
  as well, because the count knows no scope: for a scope of three sessions lexical mode took 2.3 to 2.4 s after the
  count, where R65's scoped statement took 2.5 to 2.6 s, and hybrid mode 3.6 to 3.7 s, where it took 2.3 to 2.9 s.
  Before and after the unit a scoped search reads every matching list row of every owner: a scope has no index on the
  lists. (So until U10: R85 and R86.)
- *Since U9* (R79; measured on 2026-12-06 with 6.2 million lists in 13,100 sessions, old and new statement in
  alternating rounds without `EXPLAIN`; section 14, "Measured on production for U9"). The statement for many matches
  took 7.0 to 10.4 s for the most frequent word tried (4.59 million matching pieces, 74 % of all lists) where the
  statement of the bullets above took 11.7 to 16.4 s, 5.3 to 9.2 s against 7.7 to 13.2 s for a word in 2.4 million
  pieces, 5.0 to 6.2 s against 6.1 to 9.0 s for one in 1.53 million, and 2.4 to 2.6 s against 2.7 to 4.2 s for one in
  0.48 million; in hybrid mode 5.3 to 5.6 s against 7.4 to 9.3 s (1.53 million) and 10 s against 15 to 17 s (4.59
  million). One statement's time varies by 2 to 3 s between runs there: in all 37 pairs of these searches the new
  statement was the faster, at 0.47 to 0.89 of the old one's time. No difference outside the spread: a scope of three
  sessions, a word just above the number (its pieces are counted), and the phrase of frequent words that matches few
  pieces (`error message`, 72,008 pieces: 3.9 to 5.9 s against 4.5 to 4.6 s). What still grows with the matching
  pieces: the one read of their rows, its join with the reader's sessions and the pass that counts them, 5.1 of 8.8 s
  for the most frequent word, about 1.1 s a million. What grows with the sessions that hold the word: their rows below
  the window (1.3 s) and the ranking of 8 lists a session (1.6 s). The deadline is 2.9 to 4.3 times that word's time
  away, where it was 1.8 to 2.6 times away in the same rounds. The other limits above stand: a scope, the phrase, a
  negation alone.
- *Since U10* (R80 to R88). Nothing of this requirement was measured again on production: the index that the new forms
  read through does not exist there yet. A text with a phrase without a scope and a text without an indexable part keep
  the statement of "Since U9", with its times and its limits. What the forms through the index cost was measured on a
  local copy of production's size, whose seconds are not production's (section 14, "Measured on the large local copy for
  U10"); under a scope the two statements were measured on production only before the unit (section 14, "Measured on
  production for U10").

**R77. Texts.** `CONTRACT.md`: the paragraph on lexical search and the one on Hybrid's lexical candidates each have a
sentence of R74 with the two numbers, "counted inside the scope where the search has one". The tool description of
`search_sessions`: "A lexical query that matches more than 200000 passages still finds and counts every matching
session but ranks each session by its first 8 matching passages; hybrid's lexical leg then takes its candidates among
each session's first 8 matching passages: add a word to rank by all."

*Tests of R74 to R77.* `SearchManyMatchesTest` (PostgreSQL, 14 cases, small numbers given to the adapter): a session
is scored by its first matching pieces, the first by place whatever the ids; at the number every piece is ranked and
one more it is not; a reader who may read few of many matching pieces has every one ranked; Hybrid's leg takes its
candidates from the first matching pieces, the best of them by rank when more are picked than it takes, and no piece
of an incompatible profile; the lists of pieces that are not picked are not ranked (the executed plan); one count that
stops one past the number chooses the statement, once a search, and a search within the number sends R65's statement
unchanged; the count reads a phrase as its words together and negated parts not at all, touches no lexeme and holds
every list the text matches; a phrase above the count's bound that matches no more than the number, and a text of a
negation only, are answered as before; the statement for many matches returns what R65's returns while it ranks every
piece. `GenerationLineageTest` and `IndexedSearchTest`: that last property over a lineage (held pieces of an earlier
origin, superseded, staged and retired pieces, an unpublished head, another owner's pieces) and over 12,000 sessions
of three owners, with and without a filter, in lexical and in hybrid mode. `TimingDefaultsTest`: the product's numbers
as wired. `McpSearchGuidanceTest`: R77.

**R79. The statement for many matches finds a session's first pieces in two steps** (unit U9; the owner's decision
Q89; section 14). R74's rule and every answer are unchanged, at every value of the numbers; what changes is the work.
(Since U10 this is one of the two forms of the statement for many matches, below "R79's statement" or "the statement
that reads every matching row"; R82 says which texts take it.) Before U9 the statement tested, sorted and numbered every
matching piece to keep 8 a session. Now, after `corpus`:
- `matched` is the list rows of the reader's sessions that match the text (in hybrid of a compatible profile; the
  compatible profiles are selected once a statement). It is the one scan of the lists' index and the one join with
  `corpus`; the rows are taken without their lists and untested. A row has `own`: whether it is a row of its session's
  published generation, which is a piece without a further test; a row of another generation carries its session's
  lineage and version, which are all its test needs (`GenerationRows.piece`: a probe of the lineage's segments).
- `many` decides whether the pieces number more than `rankedPieces`, exactly, by the cheapest of three ways in their
  order. More own rows than that: they do, and no row was tested. No more rows of both kinds than that: they do not.
  Between the two the pieces are counted: `whole` is every piece of `matched`, each row of another generation tested
  once, and whatever follows reads `whole` and tests nothing again.
- Not more: `picked` is every piece (`whole`).
- More: two steps with a window W = `SearchPolicy.rankedWindow` = 64 (`LexicalRanking.window`; a literal of the
  statement's text) and K = `rankedSessionPieces`. Step 1: `head` is each session's first K pieces at an ordinal below
  W. `unfinished` is the sessions of the corpus with fewer than K rows in `head`, also those with none. Step 2: `rest`
  is the pieces from W on of the unfinished sessions alone. `picked` is each session's first K of `head` and `rest`
  numbered together in the tie-break's order.

*The same pieces.* A session with K pieces below W has its first K pieces among them, and nothing of it is in `rest`.
Any other session has all its pieces below W in `head` and all from W on in `rest`: together all its pieces, of which
the first K are kept. So the two steps pick what numbering every piece picked, whatever W is; 64 was the faster of the
two values measured on production (section 14).

*What the statement does not do* (each held by a case that reads an executed plan): ask the lists' index more than
once; test, sort or number a row from W on of a session that step 1 finished; read the list of a piece that is not
picked; build a relation or a set whose size grows with K; join anything after `matched`.

*Nothing after `matched` is left to the planner's estimates.* The lists' column has no statistics (R22), so the
planner takes every word for rare and estimates a few rows where millions match. Whether a row's session is
unfinished is therefore asked of a hashed set of ids inside a `CASE` (which is never made a join), the branches are
gated by scalar subqueries of `many` (decided as the statement runs, so a cached generic plan does the same work),
and what is tested is decided inside a `CASE`, after the row's ordinal and session have admitted it. The planner
hashes the set while its estimate of the unfinished sessions, 40 bytes each, fits the hash memory (`work_mem` times
`hash_mem_multiplier`): 3.3 million of them under a `work_mem` of 64 MB, 209,715 under PostgreSQL's default of 4 MB.

*Tests of R79.* `SearchManyMatchesTest`, 16 further cases: a window below 1 is refused as a configuration error; a
session is finished by its matches below the window, and only an unfinished session is read beyond it; each of the
three ways of `many` (no row tested for the count; every piece ranked without a count, a row of another generation
tested once; the pieces counted exactly, rows that a version holds and rows that none holds); the index asked once;
what is sorted and numbered; no row from the window on of a finished session tested; nothing joined and the set
hashed, under both memory settings; with 100,000 pieces a session no node returns more rows than the reader has
matching rows and sessions; with the largest number of pieces a session the answers are those of the statement before
the two steps, under every window; the lists of pieces that neither step picks are not ranked; and "the window
changes no answer" over three generated archives and over sessions in every state a reader's corpus distinguishes
(the answers compared with the statement before U9, kept in the test and checked equal to the base's text, and in
lexical mode with a model). `GenerationLineageTest` and `IndexedSearchTest`: the window changes no answer over a
lineage (held, superseded, staged and retired pieces, another owner's, hundreds of own pieces beyond the lineage's)
and over 12,000 sessions of three owners, with and without a filter, in both modes. `TimingDefaultsTest`: 64 as
wired.

**R80. The index of a list's place, and the start's rule for it** (unit U10; the owner's decisions Q93 and Q99; section
14). Migration 042 (`chronicle/migrations/042_search_words_place.sql`) makes the index of R22's amendment where it is
missing, `CREATE INDEX ch_search_words_place ON ch_search_words(uuid_send(session_id),ordinal)`, and sets the statistics
target of its expression to 0 in the transaction of the build (`ALTER INDEX ch_search_words_place ALTER COLUMN 1 SET
STATISTICS 0`); an index that is there already it leaves as it is. It runs at every start, records ledger row 42 and has
no down-script. Nothing else of the schema changes: no column, no table, no trigger, no other index.
- *A start builds the index itself only on a small table,* by the rule of the other indexes that a start builds
  (`requireCandidateIndex`): inside its first transaction, on a table whose main heap measures at most 1 GiB
  (`Database.startupPlaceIndexBytes`; `pg_relation_size`, the rows without their out-of-line lists). Above the bound a
  missing index, and at any size an invalid one (an interrupted concurrent build), refuse the start `migration-required`
  with the operator's psql commands, complete and in their order: `SET statement_timeout=0; SET lock_timeout=0;`, for an
  invalid index `DROP INDEX CONCURRENTLY ch_search_words_place;`, then `Database.placeIndexBuild` (`CREATE INDEX
  CONCURRENTLY IF NOT EXISTS ch_search_words_place ON ch_search_words(uuid_send(session_id),ordinal);`) and
  `Database.placeIndexUnmeasured` (`ALTER INDEX ch_search_words_place ALTER COLUMN 1 SET STATISTICS 0;`).
- *Asked three times* (`PostgresLifecycle.requirePlaceIndex`). Before the start's first migration, where a table that
  migration 036 has not made yet measures no byte and has no index, so that the ask passes; again once the lists' table
  is there (`PostgresLifecycle.placeIndex`, after the word lists' step); and, only where something is to build or to
  correct, a third time under the table's `SHARE` lock, which the start then holds to the end of that transaction, so
  that what the ask finds the build finds. A start that finds the index valid, the target 0 and no statistics stored
  takes no lock for it and changes nothing.
- *No statistics of the expression, by construction and by correction.* Established by the unit's author on PostgreSQL
  18.7: with the target 0 `ANALYZE` stores no row for the expression; a row that an `ANALYZE` stored before the target
  was set (between the operator's two commands) stays through the `ALTER INDEX`, through every later `ANALYZE` and
  through `REINDEX`; `pg_clear_attribute_stats` (PostgreSQL 18) removes it, for the table's owner. So a start that finds
  another target sets it to 0, and one that finds stored statistics removes them, both under the lock, each with a line
  of the start's report once the whole start has succeeded (`index ch_search_words_place: the statistics target of its
  expression set to 0 (it was the default)`, or the number it was; `index ch_search_words_place: the planner statistics
  of its expression removed`). It corrects rather than refuses: both are catalog statements that read no row of the
  table, and an automatic `ANALYZE` between the two commands is nobody's error.
- *Beside an earlier release.* No statement of a release before U10 names the expression, so none can use the index
  (R22). Such a release keeps the index with every list it writes (in probe 3, 10,000 lists written through the trigger
  in 100 statements took 12.0 s with the index and 14.5 s without, medians of three runs inside each other's spread)
  and, by the reviewer's reading, reads the ledger rows 6, 33 and 36 alone. So the operator builds the index beside the
  serving release before the upgrade, and the earlier release starts and serves on a database that has it. The
  down-script of migration 036 drops the table and with it this index and leaves ledger row 42; the next start of this
  release builds both again within its bounds, whatever the ledger says. The build script of 036 does not build this
  index.
- *Known and not closed* (review 1, its finding R1; PostgreSQL's part of it inferred, not run). The start decides
  "nothing to correct" from a read of the catalog without the table's lock. An `ANALYZE` of the lists that began before
  the operator's `ALTER INDEX` can store its row after a start has passed that check; the release then serves with
  statistics of the expression until its next start removes them. No answer changes; the consequence is the planner risk
  of R22. The operations text tells the operator to start no release while such an `ANALYZE` runs.

**R81. The statement through the index, without a scope** (unit U10; decision Q99; section 14). For the texts R82 names,
the statement for many matches without a scope is the form `Ranked.Placed` of `PostgresSearch.statement`. It picks the
pieces R79's statement picks, and reads the lists of the reader's sessions through `ch_search_words_place`, intersected
with the word index. After `corpus` (R75):
- `asked` holds the text's query, computed once and where the planner cannot see it: `query`, what the text asks;
  `together`, what the word index is asked; `plain`, whether the two are one. For a text without a phrase they are one:
  the index is asked the query itself and answers it exactly, negated words included, without reading a list.
- *A fence* (`reached`) is a subquery closed by `OFFSET 0` that reads nothing but the lists: the list rows whose
  `uuid_send(session_id)` is one of an array that a subquery makes of the ids of a relation of sessions (`=
  ANY(ARRAY(SELECT uuid_send(x.id) FROM … x))`), within a range of ordinals, whose words match `(SELECT together FROM
  asked)`, in hybrid of a compatible profile; where the text is not `plain`, also the query itself. The rows leave the
  fence without their lists and are given their session's row of `corpus` (`own`, the lineage and its version, as R79's
  `matched` has them) by a full join of which the pairs alone are kept (`FULL JOIN corpus c ON c.id=ch.session_id WHERE
  CASE WHEN ch.id IS NULL THEN false ELSE c.id IS NOT NULL END`).
- *Step 1.* `below` is the fence over the sessions of `corpus` at an ordinal below W (R79's window, 64). `win` is the
  pieces among its rows, `head` each session's first K of them and `unfinished` the sessions of `corpus` with fewer than
  K in `head`, as in R79.
- *Step 2.* `beyond` is the fence over the unfinished sessions from W on, and `rest` the pieces among its rows.
- *The count.* `win` and `rest` are pieces of the reader, so their number is a lower bound of the reader's matching
  pieces. More of them than `rankedPieces` (`bounded`): the reader has more, and no other row of the lists is read;
  `matched` stands under a gate that a scalar subquery of `bounded` decides as the statement runs, and is never
  executed. Otherwise `matched`, `whole` and `many` run as in R79 and decide exactly. Whenever the answer is "more",
  `picked` is each session's first K of `head` and `rest` numbered together; else it is `whole`.
- *What it reads when the steps do not decide:* both steps and then every matching row, the word index asked three
  times. That is more than R79's statement reads; R83 and R84 bound when it happens, and section 13 says where it still
  does.
- From `picked` on the statement is R75's: only the picked pieces' lists are read, by key, and ranked.

*Why this form* (probe 3 on its local copy, section 14; the seconds are the copy's). The array of sessions comes from a
subquery because the planner then knows no length of it: with the sessions as an array bound by the client, whose 12,746
elements it knew, it left the intersection for a text of two words, which was cancelled at 60 s (run with the plain
index of R22). The query stands where the planner cannot see it because with the query visible inside the step it
estimated a text of three or four frequent words at under one list and took the word index alone, the array a filter on
every matching row: cancelled at 60 s (27 to 34 s with the plain index) where the form built took 5.1 to 5.8 s. Both
steps go through the index because with one of them still reading every matching row the statement was as slow as the
one before, or slower. Step 2 is no join of the lists with the unfinished sessions and no `IN`: both were cancelled at
60 s for the densest word. The join with `corpus` is written as a full join (the coordinator's ruling 2) because
PostgreSQL executes a full join by hashing or by merging, never by a loop, and an inner join could be planned as a loop
wherever the planner takes both sides for a few rows: it takes a fence for a few always, and `corpus` under a filter (9
sessions estimated where 5,731 passed). The answer does not depend on it: by its `WHERE` it is the inner join. With the
inner join put back, once, by the author, step 1 became a nested loop on the suite's fixture and three cases failed;
should a later PostgreSQL reduce the full join all the same, no answer changes and those cases fail.

*Nothing of the plan is forced,* and no planner setting is added: that each step is one intersection of the two indexes,
and not the index of the place alone with the words tested on every list of the reader's sessions, is the planner's
choice among fixed estimates (R22). It is held by the plan cases of R88 at the size of a suite's fixture and was
measured on the copy: in the first run each of 124 steps in 77 executed plans was one intersection, and each of the 124
joins a hash full join with `corpus` as the hashed side (at most 1,174 kB in one batch), also under the filter for which
`corpus` was estimated at 9 sessions, under a forced generic plan and in hybrid mode.

**R82. Which texts take which statement** (unit U10; decision Q99; the coordinator's ruling 1). `PostgresSearch.taken`
chooses once a search, with the count of R75, whose statement returns a second column since U10: whether the text has a
phrase (`PostgresSearch.phrased`: the text of `websearch_to_tsquery('english',?)` holds a phrase operator, `~
'<(-|[0-9]+)>'`). That is PostgreSQL's reading of the bound text, learned without a further round trip: a quoted term of
several lexemes is a phrase, and so is a run that R62 quotes (`gateway_deploy.py`), also inside a negated part; a quoted
term of which stemming and the stop words leave one lexeme is none.
- *At most 200,000 lists hold the words together:* R65's statement (`Ranked.Every`), as R75 says.
- *More; the text has an indexable part and no phrase; no scope:* R81 (`Ranked.Placed`).
- *More; the text has an indexable part; a scope:* R85 (`Ranked.Placed`), with a phrase or without.
- *More, or no count: a text with a phrase without a scope, and a text without an indexable part with a scope or
  without:* R79's statement (`Ranked.Many`), to the character as before U10; cases pin its text by digests taken from
  the base's builder. A phrase's lists must be read to compare the places of its words, by the steps and then again by
  `matched`: on the probe's copy a phrase of two frequent words took 13.0 s through the form with the count where R79's
  statement took 6.5 s. For a text without an indexable part the word index answers nothing; such a text keeps the cost
  it had (R76: a negated word alone reads every list; on the copy 46.2 s without a scope and 27.1 s under a scope of 30
  for one negated word, single runs). That it could read a scope's lists through the index of the place alone is a new
  ability and was not built (ruling 1).
- *A hybrid search whose session has less than 64 MB of `work_mem`* is sent R79's statement also where the second and
  the third item name a form through the index (R87).
- `LexicalRanking.place` (`PlaceForms.Sent` or `Withheld`) says whether the forms through the index are sent at all. The
  product sends them (`LexicalRanking.production`; nothing of a configuration or of a request sets it); a suite
  withholds them, so that every such search takes R79's statement, and compares the answers. It switches that choice and
  nothing else: not the count, not R86's clause, not R87's memory.

**R83. The gate after step 1: the second step is made for a dense text alone** (unit U10, its correction round; the
owner's decision Q103; section 14). In R81's statement the rows of `below` are counted against the sessions of `corpus`
(`density`): a text is *dense* when the rows number more than `SearchPolicy.rankedDensity` = 8 times the sessions
(`LexicalRanking.dense`; strictly more; compared as `numeric`, so that no value overflows). This 8 is another number
than K, which is 8 as well.
- *Dense:* R81 as it stands.
- *Not dense:* `win` and `rest` are gated and empty, so `beyond`, which `rest` alone reads, is never executed: the index
  of the place is asked no second time. The two steps decide nothing; `matched` is read, once, and the answer is formed
  from it as R79 forms it: `many` has R79's expressions, and R79's two steps over `matched` and `whole` stand in the
  statement a second time under the names `read_win`, `read_head`, `read_unfinished` and `read_rest`, made by the one
  builder that makes them for R79's statement. No row is tested twice and nothing joins after the read. Such a text pays
  step 1 before R79's statement.
- *No answer depends on the gate:* the statement returns the same rows whichever way it goes (the equality cases run it
  at 0, at the product's number and at the largest number).

*Why, and why 8* (the first and the second run on the copy, section 14; the copy's figures). As first built the
statement went on to step 2 for every text, and answered some texts slower than R79's statement: for a text with few
matches below the window in most sessions step 2 asks the index of the place for most of the reader's lists to find a
few rows (for the word in 0.47 million lists, 5.1 million entries for 150,000 rows), and where the two steps then do not
decide, `matched` is read as well. The whole request against the request before, medians of four rounds: that word 1.23;
a word in 201,455 lists and one in 310,976, which the steps did not decide, 1.68 each; the word in 0.47 million lists
under the `project` filter 1.51. By the plans the rows of step 1 for each session of the corpus separate the texts:
45.9, 33.2, 14.6 and 11.1 for the four that were faster or even (0.64, 0.73, 0.92 and 1.02 of the request before), 6.8,
3.1 and 2.0 for the three slower ones, and alike under both filters. 8 lies between the two groups; it was chosen from
this one measurement on one copy and is a heuristic of speed. With the gate (the second run) the eight cases of a text
that is not dense took 1.13 to 1.22 times the request before, which is the acceptance of decision Q103 ("dense texts as
built, the others about 1.2 times today's"). A separate statement that asks the density before the choice was measured
and rejected: it builds both bitmaps a further time (0.35 to 1.05 s on the copy), which by arithmetic on the measured
medians takes 0.09 to 0.16 of the request before from every dense text and turns two even texts into slower ones (0.92
to 1.05; 1.02 to 1.18).

**R84. The line before step 1: a corpus too small for the window makes no step through the index** (unit U10, its
correction round; the owner's decision Q104; section 14). `density` asks whether the text is dense only of a corpus
whose sessions times W number more than `rankedPieces` (strictly; as `numeric`): with the product's 64 and 200,000, of
more than 3,125 sessions. A smaller corpus is not dense whatever its rows, and `below`, which the gate's count and `win`
alone read, is never executed: neither index is asked for a step, and the statement is R79's read of every matching row
with the count of `corpus` before it. The two numbers are those the statement carries already. No answer depends on the
line. The scoped form (R85) has neither the gate nor the line.

*Why* (the second and the third run on the copy). Under a filter that leaves few sessions the two steps seldom find more
pieces than are ranked whole, and a dense text then paid both steps and the read of every matching row as well: 1.21,
1.29 and 1.44 times the request before for three dense texts under a time filter that leaves 3,549 of the copy's 12,746
sessions, and 1.19 for the densest word under one that leaves 520. With the line, in each of the 12 executed plans of a
corpus under it (filters that leave 520, 2,210 and 3,125 sessions; two of the plans generic, one hybrid) `below` and
step 2 are never executed, the index of the place is asked nowhere and the word index once, and the whole plan reads the
buffers of the plan before (none more in six cases, 32 more in one, 48 more in the hybrid one); a filter that leaves
3,125 sessions is under the line and one that leaves 3,126 over it, by one executed plan each. The times under the line
rest on two rounds: 0.88 to 1.08 of the request before for three texts; for the densest word 1.27 in the first round
under both filters and 1.01 and 1.09 in the second, which establishes nothing for that word (section 13).

*The band that stays,* accepted by decision Q104 ("skip both steps for at most 3,125 conversations; the band above it
stays at 1.2 to 1.44 for dense texts"): a dense text over the line that the two steps do not decide pays both steps and
then R79's read. On the copy that is a filter that leaves between 3,125 and about 4,200 to 5,500 of the reader's
sessions, by arithmetic on the rows the steps find for the three dense texts run; measured are the 1.21 to 1.44 above,
on one filter. *Not taken:* the stricter rule, step 2 only where step 1 alone has proved the count. By arithmetic on
step 1 timed alone it lowers the worst case from 1.44 to about 1.23 and raises four texts that are even or faster as
built (0.89 to 1.07) to 1.18 to 1.22.

**R85. Under a scope the statement for many matches reads the scope's lists through the index** (unit U10; decision
Q99). The scope stands in `corpus` (R75). For every text with an indexable part, with a phrase or without, `matched` is
the fence of R81 over the sessions of `corpus` at every ordinal (`Ranked.Placed` under a scope); from `whole` on the
statement is R79's to the character. For a text with a phrase the fence asks the word index for the words together and
tests the phrase on the lists of the rows that both indexes return, inside the fence: the lists of the scope's rows that
hold the words, not of every such row of the archive. Before U10 a scoped search of a frequent word read every matching
row of every reader's sessions (R76).

*Measured on the copy* (the first run; the page statement alone, medians of four rounds; the densest word, the word in
0.47 million lists and a phrase of two frequent words under five scopes of 3 to 1,000 sessions): 0.06 to 0.68 of R79's
statement, the form the faster one in every round of each of the 15 cases. *More work than before* is possible where the
scope's sessions hold many lists and the text few of them, because the scope's index entries then cost more than the
word's rows (review 1, its finding R3). Probe 3 has it for a rare word forced through the form, 25 against 105 ms under
1,000 sessions, a word for which the product sends R65's statement; for a text the product sends here no such case was
measured.

**R86. The scoped statement for few matches evaluates its scope once a statement** (unit U10; decision Q99; the
coordinator's ruling 1). *The defect.* Since the scoped search exists (commit `2b6a69473` of 2026-12-02, another
campaign's), R65's statement under a scope carried the scope as `ch.session_id=ANY(?::uuid[])` on every list row the
word index returns. The driver binds the scope's literal as a string, the cast of a string is no constant to the
planner, and the literal was cast again for every row. Measured on production (2026-12-06, read-only, the deployed
release's statement; section 14, "Measured on production for U10"): 0.45 ms a row under a scope of 1,000 sessions, so
1,500 ms for a word in 3,311 lists, where the same statement with the parameter typed `uuid[]` took 59 ms and the search
without a scope 196 ms; 4,322 ms for a word in 9,603 lists. By arithmetic, not run: 90 s at the statement's bound of
200,000 rows under 1,000 sessions.

*The rule.* The scope's clause on a list row is `PostgresSearch.among`: `AND CASE WHEN ch.session_id IN (SELECT named.id
FROM unnest(?::uuid[]) named(id)) THEN true END`, in the lexical statement and in hybrid's lexical leg, with the same
bound literal. The set of the scope's ids is made once a statement, by one cast, and hashed; a row is tested in constant
time, before its access is decided. The membership stands inside a `CASE`, which is never made a join, so the form
depends neither on a value the planner sees nor on its estimates: a cached generic plan is the same plan. The rows are
reached through the word index alone, as before; the clause elsewhere (`within`: in the corpus, and on the search rows
where a statement reads those) is unchanged. Not through the index of the place, by the coordinator's choice (decision
Q75): there the worst plan, the word tested on every list of the scope's sessions, would cost more than this statement
can ever cost without it. On the copy the statement took 15 ms where the one before took 1,662 ms, for a word in 3,010
lists under 1,000 sessions (medians of four rounds). The corrected statement was not measured on production.

**R87. Working memory** (unit U10; decision Q99; the coordinator's ruling 1 and the correction round). The statements
that read the lists build the bitmap of every list that holds a word, and the forms through the index intersect it with
the bitmap of the reader's sessions. A bitmap that does not fit `work_mem` keeps whole pages, and every list on such a
page is read and tested again.
- *A lexical search with a text* gives its transaction at least `SearchPolicy.minimumListWorkMemory` = 64 MB of
  `work_mem` before the count, its first statement that reads the lists (`SearchPolicy.configureLists`: `SELECT
  set_config('work_mem',greatest(pg_size_bytes(current_setting('work_mem')),pg_size_bytes(?))::text||'B',true)`). It
  holds to the end of that transaction and for it alone; a session that has more keeps what it has. On the copy a
  session of 4 MB with this statement sent first ran as one of 64 MB; without it the statement through the index was
  cancelled at 60 s for both words tried, and in probe 3 so was the statement of the release before for its three
  frequent words, which took 39.3 s under 16 MB for the densest of them; with 32 MB all ran as with 64 MB.
- *A hybrid search sets nothing* (the coordinator's choice, decision Q75): there `work_mem` is also what the vector
  scan's memory is a multiple of (`SearchPolicy.scanMemoryMultiplier`), another campaign's budget, which a floor would
  raise from 16 MB to 256 MB in every deployment whose sessions have PostgreSQL's default of 4 MB (ruling 1). Instead a
  hybrid search takes a form through the index only where its session's `work_mem` is at least 64 MB: `taken` reads the
  setting by one statement of its own (`SELECT pg_size_bytes(current_setting('work_mem'))>=pg_size_bytes(?)`), which
  reads no table, changes nothing and is sent only where a form through the index would be taken. With less the search
  is sent R79's statement, with a scope and without, to the character. R86's clause stands in every case; it needs no
  memory.
- *Why the rule for hybrid* (review 1, its finding R2; the first run on the copy, single runs under `EXPLAIN ANALYZE`):
  under 16 MB the hybrid statement through the index took 25.9 s where the statement before took 3.7 s (the word in
  201,455 lists), and did not end within 60 s where the statement before took 11.8 s and 30.8 s (the word in
  0.47 million lists and the densest). As first built that was a `deadline` where the release before answered. With
  32 MB and with 64 MB it ran as measured otherwise.
- 64 MB is what the measured deployment gives the service's role in its database; a threshold of cost, on which no
  answer depends.

**R88. What the statements through the index must not do** (unit U10; the brief's R-H; ruling 1). Each line is held by a
case that reads an executed plan; the statements the unit changes are planned with their values and also under
`plan_cache_mode = force_generic_plan`, as prepared statements with the driver's parameter types. The cases run on an
archive that the suite builds by SQL (28,896 lists in 96 sessions of two owners, 8,760 of them with the word). The
statements must not:
- test the words' condition as a filter on rows found by `ch_search_words_place` alone, in any step, at any scope;
- ask the word index more than once a step, or build its bitmap once a session;
- join a fence's rows with `corpus` otherwise than by one hash join, also under a filter that the planner estimates at
  one session;
- read `matched` where the two steps decide;
- execute a node of step 2 for a text that is not dense, or a node of either step for a corpus under the line; join
  anything after the read of `matched` there;
- read a list for a piece that is not picked;
- ask `ch_search_words_place` in a statement the unit does not change (the statements for few matches, R79's statement,
  the count, the archive's search).

*Generic plans.* By a run of the author's with the product's driver settings on one connection, a text is sent unnamed
and planned with its values four times, from its fifth use as a named statement, and PostgreSQL may keep a generic plan
from the tenth. Nothing the forms rest on changes with it: the sessions and the query come from subqueries either way,
the branches are gated as the statement runs, and the scope is a hashed set. *What a suite cannot hold:* the planner's
choice at production's size. The runs on the copy stand for it (R81), and production is not measured (section 13).

*Tests of R80 to R88.* `SearchManyMatchesTest`, 19 further cases (49 in all). "The statement through the index answers
as the statement without it": over three generated archives, with texts of one, two and three words, each way of
deciding the count met in lexical and in hybrid mode apart, the gate at 0, at the product's number and at the largest, a
corpus under and over the line, with a filter and without; and over the suites' fixtures in the states a reader's corpus
distinguishes; the other side is the search from which the forms are withheld. Fixed values for each way the count is
decided and for the scope. Which texts take which statement (a quoted pair, a run that the word rule cuts, a pair with a
stop word, a "phrase" of one lexeme, a text without an indexable part), with the digests of the statements that stay to
the character. R86: the reproduction, which failed first on the filter that casts the literal, and the same rows from
the statement before, which the test keeps and runs. R87: the value inside the transaction and after it; a hybrid search
at 4 MB, 16 MB and 65,535 kB against 64 MB, 65,536 kB and 128 MB. The boundaries of the gate and of the line on fixed
fixtures, both ways on executed plans. The plan cases of R88. A piece of a profile that is not compatible, from the
window on of a session that step 1 does not finish, is no candidate of hybrid's leg (added after the run of deliberate
faults, section 14). No case compares the rows that a scan of the word index returned while an entry of that index is
pending: the fixtures of such cases end with a flush and assert that a second flush finds nothing (section 14).
`SearchWordsMigrationTest`, 3 further cases: a start builds the index with the target 0 and an `ANALYZE` stores nothing
of its expression, also after the index was dropped with its ledger row present; above the bound a missing index, and an
invalid one at any size, refuse with the commands, which are run as printed and let the next start pass; another target
and stored statistics, each and both, are corrected and reported. `TimingDefaultsTest`: the forms sent, 64 MB, 1 GiB and
the density 8 as wired. `NativeResourcesTest`: the migration among the native image's resources. Five assertions of
earlier cases were edited, each because the unit changes its expected value by its purpose (section 14, U10-K).

*Tests.* `WordRuleTest`: `websearch` on fixed values (R62). `WordRulePostgresTest`, "specified: the rewritten query
keeps the query's operators": the property of R63 over generated texts, and the precedence cases as fixed values.
`SearchRulesPostgresTest` and `IndexedSearchTest`: their lexical cases with the new rule; new cases "specified: a
lexical search finds a word inside a path, a file name and a camel-case name", "regression: a term with a word that
is no stop word still matches" (plain words, phrases, OR, minus, hyphenated and dotted terms such as `read-only` and
`flake.lock`, on the same published corpus through `search` before and after the rewrite; the before side is today's
statement kept in the test) and "specified: a hyphenated or dotted term made only of stop words matched before and
matches nothing now" (`for-each`, `it.each`: the before side finds the session, the after side has no hit; O1) (R64,
R65); and "specified: words joined by an operator character or a colon in one run were joined by AND and are a
phrase now" (`fn(arg)`, `key:value`: a session that holds the two words apart is found before and not after, one that
holds them adjacent both times; R64).
The property case of R63 generates its texts without a dash directly after a letter or digit and asserts, as a
fixed value, that `a-x1` is rewritten to `"a x1"`. `SearchIndexContract`: unchanged
assertions must pass (they assert nothing a store defines). `McpSearchGuidanceTest`: R67.

## 12. The unit plan

Landing order U1, U2, then U3 and U4 in either order, U5 last. Each unit works in its own worktree from `main` as it
stands when it starts, commits on its own branch and pushes nothing. The inner loop is `nix develop .#chronicle
--command chronicle/scripts/test.sh <part>`.

*Who verifies (ruling of the campaign).* A unit runs the inner-loop parts it touched and reports their counts. The
coordinator runs `scripts/verify chronicle` on the tree that lands: the unit's commits cherry-picked onto the current
`main`. That is the final tree the repository's rule names; a unit's tip differs from it whenever `main` moved.

*The gate (O6).* U5 does not start before the owner has run U4's release in production.

| Unit | Purpose | Supported inputs | Owns | Must not edit | Offers the next unit | Tests (kind) | The unit runs |
|---|---|---|---|---|---|---|---|
| U1 word rule | `WordRule`: `wordCharacter`, `words`, `spaced`, `parts`, `place`, `websearch` | this document, sections 2, 9 (R59), 11 (R62) | `server/src/main/scala/chronicle/WordRule.scala`; tests `WordRuleTest.scala`; one line in `scripts/fast-suites.txt` | every other file | the six functions with these signatures | `WordRuleTest` (pure) | `test.sh fast` |
| U2 storage and rebuild | migration 036, the start, both scripts, the operations section | sections 3 to 6, 8 (R53, R54); U1 on `main` | `migrations/036_search_words.sql`; `PostgresLifecycle.scala` (start only), `Database.scala` (the two bounds); `native-image.properties` (the resource); `scripts/build-036-search-words.sql`, `scripts/down-036-search-words.sql`; `scripts/down-028-generation-lineage.sql` (its preflight, R70); `scripts/ann-budget.py:297` (below); `scripts/upload-bounds.py:1745-1751` (below); `nix/pkg/chronicle/source.nix` (the two new scripts in the list of scripts that the suites may read under `scripts/verify`); `docs/operations.md` (new section "Word lists (migration 036)", with R71 and R72); tests `WordRulePostgresTest`, `SearchWordsStorageTest`, `SearchWordsMigrationTest`, `NativeResourcesTest`, `GenerationLineageTest` (the down-028 case only) | `ArchiveIndex.scala`, `Search.scala`, `PassageStorage.scala`, `ArchiveProjection.scala`, `CONTRACT.md`, the web | the table, the column, the functions, a database whose every search row and head has its lists | the three suites and the down-028 case (PostgreSQL). None of them builds a query of an operand or reads a statement of `ArchiveIndex.scala` | `test.sh backend` (it runs the scripts against owned databases through `SearchWordsMigrationTest`) |
| U3 archive default | hybrid by words, evidence, the port's wording, the web texts | sections 7, 9, 10; U1, U2 on `main` | `ArchiveIndex.scala`, `ArchiveSearch.scala`; `CONTRACT.md` items 1 to 6; `web/README.md` (one phrase); `web/src/Search.tsx`, `Archive.tsx`, `ExpressionEditor.tsx` (the strings of section 10), `web/src/search-source.ts` and `web/tests/archive-search-source.test.ts` (R61), `tests/archive-search-word-place.json` with its entry in `nix/pkg/chronicle/source.nix`, `web/tests-browser/search-serp.mjs`; tests `ArchiveWordSearchTest` (new: the matches of R7 to R9, the guard, the statement texts of R40 and R69, the plan case of R22), `ArchiveIndexContract`, `MemorySearch`, `MemorySearchRulesTest`, `ArchiveIndexTest`, `ArchiveSearchTest`, `ArchiveRelevanceTest`, `ArchiveLiteralWitnessTest` | `Search.scala`, `Mcp.scala`, migrations, `shared/`, the API model | hybrid on the lists; the named ranking | as listed (PostgreSQL; contract on both stores; browser) | `test.sh backend web browser` |
| U4 MCP search | the MCP search on the lists | section 11; U1, U2 on `main` | `Search.scala`, `Mcp.scala` (one description); `CONTRACT.md` items 7 and 8, `README.md` (one sentence); `scripts/ann-budget.py:271`, `scripts/upload-bounds.py` (the oracle, below); tests `SearchRulesPostgresTest`, `IndexedSearchTest`, `SearchIndexTest` (PostgreSQL cases), `McpSearchGuidanceTest`, `WordRulePostgresTest` (the R63 case), `GenerationLineageTest` (the `hidden` fixture and the search assertions of the visibility case) | `ArchiveIndex.scala`, `ArchiveSearch.scala`, the web, `shared/` | nothing reads `document` or `ch_search_fts` any more | as listed | `test.sh backend`; `test-ann-budget.sh` on demand (below) |
| U5 clean-up | R24 | U3, U4 on `main`; the gate O6 | a migration of the next free number (drop `ch_search_fts`, the two columns nullable); `PassageStorage.scala` (`writePieces`, `writeSearchRows`: no `document`); `scripts/upload-bounds.py` (`PIECE_FIELDS`, below); `docs/operations.md` | everything else | — | `SearchWordsStorageTest` (no `document` written; the index gone); a start on a database of U4's release | `test.sh backend` |

**Units added after this plan** (each in section 14): U2b (step 2 of the script under the start lock), U2c (a batch of
the script reads only the lists of its range), U6 (R73), U7 (R74 to R77), U8 (R78), U9 (R79) and U10 (R80 to R88, with
R22 amended). The owner ordered U6 and U7 after the measurement on production (decisions Q81 and Q82), and both precede
the deployment. U8 follows it: the deployed release refused most pages whose rows show two places, and the owner chose
the correction (decision Q87). U9 is the owner's choice among the measured options for very frequent words in the MCP
search (decision Q89). U10 is design C of the second proposal on those words, ordered by the owner (decisions Q93 and
Q99): one index on a word list's place and the MCP search's statements that read through it. It owns migration 042 with
the start's rule for the index (`migrations/042_search_words_place.sql`, `PostgresLifecycle.scala`, `Database.scala`,
one entry of `native-image.properties`), the statements of `Search.scala`, and its cases in `SearchManyMatchesTest`,
`SearchWordsMigrationTest` and `TimingDefaultsTest`; it changes no answer of any read, not `CONTRACT.md`, no tool
description and nothing of `shared/`; the operations text has a section for the index. U5 keeps its gate.

**Fixtures and harness scripts that write rows by SQL [C, read, not run].** From U2 on the trigger gives every inserted
search row the list of its chunk JSON, and fails the insert when that JSON is outside the domain (R68). From U3
(archive) and U4 (MCP) on, the words a search finds are those of the JSON's `text`, `summary` and `tags`, not those of
`document`. Positional inserts into `ch_revision_info` and `ch_search_chunks` keep working: the new column is the last
one and nullable, and the search table gets none. "Verify" below: `scripts/verify chronicle` runs it.

| File | Runs in | What it does today | Unit | Change |
|---|---|---|---|---|
| `scripts/ann-budget.py:297-301` | on demand (`test-ann-budget.sh`; `chronicle/README.md:92-95`) | stores the invisible chunks as `'{}'::jsonb`, then their search rows | U2 | the chunk value becomes a complete chunk JSON whose `text` is `topicalpha`: with `{}` the trigger fails the insert |
| `scripts/ann-budget.py:271` | the same | puts `topic…` into `document` only | U4 | the same word goes into the cloned chunk JSON's `text` (`jsonb_set`), so that the hybrid leg's lexical side finds what it finds today |
| `scripts/upload-bounds.py:2410-2455` | on demand (`test-upload-bounds.sh`, phase H: 60 GiB, hours) | the oracle of the product's hybrid leg: `document @@ websearch_to_tsquery('english', query)` on `ch_search_chunks`, also in `answer_chunk` | U4 | the oracle reads `ch_search_words.words` by id and binds the query as R62 rewrites it (the harness's own lines; `E/11-rewrite.py` has them); its queries include a chunk's text, so the typed text cannot stay |
| `scripts/upload-bounds.py:2345-2347` | the same | compares `chunk.document` and `search.document` between publications | U5 | the two fields leave `PIECE_FIELDS` when the columns are no longer written |
| `scripts/upload-bounds.py:1745-1751` | on demand (`test-upload-bounds.sh`, phase A, stage `l5`) | runs the down-scripts from 031 to 025 and asserts each applies | U2 | `down-036` goes first in `downs` (gone: `to_regclass('public.ch_search_words') IS NULL`); reported as not run |
| `GenerationLineageTest.scala:226-290` | verify (backend) | runs `down-028` on a started database | U2 | R70: the refusal asserted, then `down-036` first |
| `GenerationLineageTest.scala:336-408` (`hidden`, the visibility case's searches) | verify (backend) | the hidden word is only in `document` (`:381`, `:387`); `:398-408` search it through `PostgresSearch` | U4 | the hidden rows' chunk JSON gets the word in its `summary` before the rows are inserted again (first in its `text`, which made a piece longer than its span: U3-K of section 14); `:387` asks the lists |
| `GenerationLineageTest.scala:409-417` (the visibility case's archive expressions) | verify (backend) | hybrid `goal` over rows whose summaries hold it | U3 | none expected: the hidden rows' lists hold `goal` too and R42's predicate must leave them out. U3 runs it and reports |
| `MemorySearchRulesTest.scala:66` | verify (fast and backend) | "literal and window are two legs: 2, 2, 1" for `mode:hybrid needle` | U3 | the values stay (all three sessions are published); the words of the assertion and of `MemorySearch`'s ranking say "words and window" |
| `IndexedSearchTest.scala:90` | verify (backend) | `targetterm` and `commonterm` only in `document` | U4 | the words go into the chunk JSON's `text` |
| `GenerationLineageTest.scala:496` | verify (backend) | asserts that the plan of every page reads `ch_search_chunks` | U4, by ruling (U4-A) | for the Lexical page the relation asserted is `ch_search_words`, where its candidates come from |
| `McpSourceBoundaryTest.scala:182` | verify (backend) | grants its SELECT-only role an enumerated list of tables | U4, by ruling (U4-D) | the list gets `ch_search_words`: `related_sessions` is a lexical search and reads the lists |
| `ArchiveIndexTest.scala:80-81`, `:88-96` | verify (backend) | `needlealpha` in `document` and in the fragments; hybrid over 1,105 unpublished heads | U3 | already U3's suite: hybrid expects R51 |
| `IndexedSearchSnapshotTest.scala:71`, `VersionedSearchTest.scala:28` | verify (backend) | `document` given apart from the chunk JSON; the searches are semantic, or lexical for `archive` | none | the chunk JSON's text is "synthetic PostgreSQL archive" (`Fixtures.scala:100`), which holds both searched words |
| `GenerationLineageTest.scala:79`, `:362`, `TestPublications.scala:17` | verify (backend) | `document` from a parameter or from the chunk | none | the chunk JSON is complete; the lists come from it |
| `ArchiveSearchTest.scala:63`, `:67`, `ArchiveLiteralWitnessTest.scala:95` | verify (backend) | change `metadata` or a chunk's `value` after the insert (R70) | U3 | a case that then asks for a word of the changed value sets `words` in the same statement |

A unit that changes what an on-demand check guards runs it and reports (the repository's rule). U2 and U4 run
`test-ann-budget.sh` (it needs the native server of the tree, about 5 minutes and 12 GB). Phase H of
`test-upload-bounds.sh` is not asked of U4: its README entry names uploads and their storage as its occasion; U4
reports the edit of the oracle as not run.

**Parallel.** U3 and U4 share no source file except `CONTRACT.md` (different paragraphs) and `WordRulePostgresTest`
(U4 adds one case). `GenerationLineageTest` is touched by U2 (the down-028 case) and by U4 (the `hidden` fixture and
the searches); U3 only runs it. U3 and U4 can run at the same time, and the second to land rebases. Inside U3 the web
strings and the
browser test can be a second agent's work on the same branch; they land with the server change, never before it.
U1 is small enough to precede everything in one short session; U2 is the largest (three suites and two scripts).

**Rulings for U3 and U4** (2026-12-04, before either was built; section 14). The clause "; Dashboard Hybrid and MCP
read the same word lists" of `CONTRACT.md`'s item 3 holds only when both units are on `main`: neither writes it, the
coordinator adds it then. "`SearchIndexTest` (PostgreSQL cases)" in U4's row means what the PostgreSQL leg of
`SearchIndexContract` needs to store its corpus (a searched word stands in the chunk JSON's `text`); the contract's
assertions are not edited. Test fixtures that both units need are extended beside what is there; the second unit to
land rebases. `ArchiveIndexContract` and the port's wording change only as sections 7 and 10 state: what would bind
another store beyond that goes to the owner first (Q75).

**Files of the plan that other branches changed in the last two days** (`git log --all --since="2 days ago"`, commits
not on `main` at the base; read 2026-12-04 20:25 UTC):

| File | Branches |
|---|---|
| `ArchiveIndex.scala`, `ArchiveIndexContract.scala` | `agent/engine-combined` |
| `Search.scala`, `MemorySearch.scala`, `SearchIndexTest.scala` | `agent/chronicle-clickhouse-search`, `agent/engine-combined` |
| `Mcp.scala`, `web/src/Archive.tsx` | `agent/chronicle-refresh-pacing-operation-record`, `agent/engine-combined` (`Mcp.scala`) |
| `PostgresLifecycle.scala`, `CONTRACT.md`, `README.md`, `docs/operations.md`, `migrations/` (035), `scripts/fast-suites.txt` | the ClickHouse branches (`agent/chronicle-clickhouse-*`), `agent/chronicle-tokens-on-library`, `agent/chronicle-credentials-object`, `agent/chronicle-owner-mutations`, `agent/chronicle-raw-store` and branches that include them |
| `ArchiveSearchTest.scala`, `ArchiveRelevanceTest.scala` | `agent/storage-ports-2`, `agent/publication-case-bound` and branches that include them |
| `PassageStorage.scala`, `ArchiveSearch.scala`, `ArchiveProjection.scala`, `web/src/Search.tsx`, `ArchiveIndexTest.scala` | none |

The trigger design keeps this campaign out of `PassageStorage.scala` and `ArchiveProjection.scala` until U5.

## 13. What is not covered

- **Production.** No rebuild and no deployment; both need the owner's request. Production's probe gives R14's digest
  **[F1]**: for the tested code points its parser and tables are the tested ones. Should a later database host give
  another digest, the script stops (R33), and what to do then is a decision of its own.
- **Chunks outside the domain of R68.** The sample of production found none **[F4]**; it is a sample. If the rebuild
  meets one, the script names it and stops (R34); what is done with such a row is the owner's decision.
- **Stop words (O1).** Names made only of common words (`for_each`) are not found by words; names with a common word
  are matched loosely (`to_string` as `string`); a camel-case name with a common part is asked as the compound only;
  the MCP search loses hyphenated and dotted terms made only of common words (R64).
- **Text outside the published pieces:** Context slices, conversations not indexed yet, text newer than the
  publication. Hybrid finds them by metadata only; `mode:lexical` finds them **[P: 0 to 15 % of the sampled lost
  conversations]**.
- **A stored piece that is not its one span's bytes.** The place of a word is read from a piece with exactly one
  source span whose byte length is its text's, as a publication stores it; a piece of another shape fails the page
  that shows its place (`projection`), as an invalid semantic or literal witness does. A row-level sample of 1,760
  published pieces on production has none **[O `…/out/94-piece-span-shape.txt`]**; a sample is no census, and the
  read-only pass before the rebuild counts all of them (`…/rebuild-036/pass.sql`). Of the sampled pieces 967 begin
  inside their message. A fixture that changes a piece's text by SQL has to keep the shape (U3-K of section 14).
- **The Find box after a word hit.** The link of a hit carries `find=<operand>`, and the conversation's Find is a
  substring search: a hit by stem, by parts or across another separator opens at the right place with a Find that
  reports no hit, as hits by meaning do today (U3-I of section 14).
- **Parts of words** (`kube` for `kubectl`, a name ending in the word after one letter): not found by words, by design.
- **`mode:lexical`** stays unbounded: its statement, cost and the 30 s deadline are as on 2026-12-04. So does Find.
- **The stemmer's oddities** (`lens` becomes `len` and does not find `lenses`).
- **A typed phrase that needs the compound for one word and the parts for another** (stored `archiveindex HTTPServer`,
  typed `ArchiveIndex http server`): not found; each run is searched as a whole.
- **Scripts written without spaces** (CJK): a run of letters is one word; a run above 2,047 bytes is in no list.
- **Normalization:** a decomposed letter is cut at its combining mark; `İ` gives `i` and a cut (R5).
- **A capital sigma at the end of a word.** The fold reads the whole text: in stored `ΟΔΟΣ.Name` the sigma is followed,
  across the dot, by a letter and is folded as the non-final one, while typed `ΟΔΟΣ` ends there and is folded as the
  final one. The two words differ; the typed one does not find the stored one.
- **A word that fills a vector's positions** (R18): from 128 occurrences in one piece's text, phrases with that word in
  the piece's summary and tags, and some that only the parts carry, are not found.
- **The space of the old `document` columns** (about 12 GB in `ch_search_chunks`, more in `ch_chunks`) is not
  reclaimed; that needs a rewrite of both tables.
- **ClickHouse:** nothing of its storage is built or changed here; `words-v1` is as it was.
- **Haystack, Manure, `shared/`, the API model:** not changed.
- **Ranking quality** of the word part (a constant per operand, as today) and of the MCP search's new scores: not
  evaluated; the repository's relevance evaluation was not run.
- **A bound on the cost of a frequent word or phrase in the archive's statement** (R50): none is specified; the search
  fails `deadline` rather than answer in part. The MCP search has R74: it answers every word, within the limits of
  R76.
- **Pages the search view still refuses (R78).** A page is refused, with nothing returned, when its eleven rows and the
  pieces it shows charge more than 256 KiB, or when its serialized result is over 128 KiB. On production a row is
  large only by its tags (its other parts stay near 2 KB), which it carries twice: of 12,989 conversations on
  2026-12-06 one has 2,761 tags, 85 KB of its row, the next seven have 756 to 1,359, 26 to 41 KB each, and 19 are over
  16 KB (section 14, "Measured on production for U8"). By these sizes the source budget refuses a page on which the
  three or four conversations with the most tags stand together, and the result's bound, which holds the tags once,
  is reached at about the same page. The largest sampled page, with the first of them, charged 180 KB. Not built, by
  the owner's choice (decision Q87): reading only the fields a place needs, charging the tags once, a word hit
  without a place, the place computed in the database. The result's bound counts every character of U+007F to U+009F
  as six bytes where the charge counts one or two, so a text full of them can pass the one and fail the other; no
  stored text was examined for it.
- **Very frequent words in the MCP search after U9 (R79).** The statement for many matches still reads the row of
  every matching piece once, joins it with the reader's sessions and counts, so its time still grows with the archive
  (R76, "Since U9"): for the most frequent word tried 7 to 10 s of the 30 s deadline on 2026-12-06, when 600 to 800
  sessions with 230,000 to 340,000 pieces had started on each of the four days before. A scope gains nothing (it has
  no index on the lists); a negation alone reads every list, as before. Step 1 sorts the rows below the window in
  memory, 58 MB for that word: under a smaller `work_mem`, or in a larger archive, it sorts on disk. Not built:
  reading only the rows below the window and those of the unfinished sessions through an index on session and ordinal,
  and a record of each word's first pieces a session; both were measured on synthetic data and are with the owner as a
  second proposal. Not measured: a filter, more than one word in hybrid mode, a generic plan of a prepared statement, a
  cold cache, concurrent searches. Since U10 (the next item) the first of the two designs is built and a scope reads its
  lists through that index; this item stands as it is for the texts that keep R79's statement (R82).
- **The index of a list's place and the statements through it (U10, R80 to R88).** *Not covered.* A text with a phrase
  without a scope, a text without an indexable part, and a hybrid search whose session has less than 64 MB of `work_mem`
  read every matching row as after U9, with the limits of the item above. Slower than before the unit, by the
  measurement on the local copy (section 14; ratios of the whole request, the copy's): a text that is not dense, 1.13 to
  1.22, which pays step 1 before the read; a dense text under a filter that leaves the reader more than 3,125 sessions
  and so few that the two steps do not decide, 1.21 to 1.44, which pays both steps before the read. A text that is rare
  inside a large scope can cost more than before (R85). A release can serve with planner statistics of the index's
  expression until its next start, where an `ANALYZE` of the lists was running when the operator set the target (R80).
  Not built: a record of each word's first pieces a session (design D, which decision Q93 orders after this unit). *Not
  verified:* the new statements on production (no time and no plan there: the index does not exist on production yet);
  hybrid mode at production's size beyond the copy's cases (the copy has vectors for 40 sessions); a cold cache;
  searches beside each other; the densest word under a filter that leaves at most 3,125 sessions (two rounds on the
  copy: 1.27 of the request before in the first, 1.01 and 1.09 in the second, with the plan and the buffers of the
  statement before); the band between 3,125 and about 4,200 to 5,500 filtered sessions (1.21 to 1.44 measured for dense
  texts, on one filter); production's estimate of the reader's corpus, which is an input of every hash join of the
  forms; the request through the service; the operator's commands on a database of production's size (on the copy the
  build took 5 to 8 s, a local disk's seconds, with no other session writing) and beside writers; a start beside writers
  of lists or beside a running `ANALYZE`, and a start under a role that does not own the table; the planner's choice in
  a larger archive as an execution (R22's horizon is from plans under enlarged statistics); equal rows under a forced
  generic plan (plans alone were read there); every plan table and the memory table of the copy beyond one `EXPLAIN
  ANALYZE` a case.
- **Two costs this specification did not state** were measured on production after the rebuild (section 14, "Measured
  on production"): the semantic part of the archive statement scanned the reader's whole corpus for each of its 1,000
  candidates an operand, and the MCP search ranked every matching piece, so that one very frequent word ran into the
  statement deadline. The owner had both corrected before the deployment (decisions Q81 to Q84): R73, and R74 to R77.
  What stays: R73's limit for a reader whose sessions do not fit the hash memory, and R76's limits (the margin to the
  deadline for the most frequent words, phrases of frequent words, a negation alone).
- **Not verified by this unit:** that the existing suites pass with the two triggers in place (section 12,
  "Fixtures": read, not run); the trigger of R53 (written here, not run; the trigger of R20 and all five functions
  were run); every statement of section 7 against the real schema (the experiments used tables of the same shape, not
  a migrated Chronicle database); the JSON member names in `ch_metadata_words` (R15); the generated codecs behind R68
  (the model and F3, F4 were read, not the codecs); that the suite's cluster accepts a database of locale `C.UTF-8`
  inside the Nix sandbox (it does on this host outside it); times on production's disks; the plan of R42 at 5.8
  million rows; the script itself (when this specification was written, its batch loop and its report had been run
  as prototypes on tables of the same shape: `E/15-race-retry.sql`, `E/16-domain.sql`; U2 has built it since and
  tests it, with row locks in place of the prototype's repetition, R34).

## 14. Changes after the first review

Commit `0c1ac4cb3` was read by two independent readers and the coordinator
(`…/campaign/review-spec/CORRECTIONS-1.md`). Requirement numbers kept their meaning; R68 to R72 are new. One line an
item: what changed and where; the evidence file where an experiment was run.

| Item | Change | Where | Evidence |
|---|---|---|---|
| B1 | The guard compares `english` with `simple` and counts no words; R13 says what holds (the parser only splits, alike on both sides) and names the split of exponent-shaped words; the generators hold such words | R8, R13, R41, R18 (wording), tests of section 3 | `E/13-float-words.txt` |
| B2 | The property is stated for texts without a dash directly after a letter or digit; such a dash is a separator | R63, tests of section 11 | `E/11-rewrite.txt` (both tables) |
| B3 | The loss of hyphenated and dotted terms made only of stop words is stated; the claim that nothing is lost is gone; R8's consequence for camel-case names with a stop-word part is stated; U4's regression case says what it asserts | O1, O4, R64, tests of section 11, section 13 | `E/14-stop-compounds.txt`, `E/13-float-words.txt` |
| B4 | A batch that fails `foreign_key_violation` is run again, at most 5 times, and takes no row lock; a small start fails and is started again; a test with a concurrent retirement | R28, R31, R34, tests of section 6 | `E/15-race.txt` |
| B5 | The cases that need U3's statement moved from U2's suites to `ArchiveWordSearchTest` | tests of sections 2, 3, 5 and 7; section 12 | — |
| B6 | Both harness scripts and the named suites: where each runs, which unit owns which change, whose cases in a shared file | section 12, "Fixtures and harness scripts" and the unit table | — (read, not run) |
| B7 | The domain of the functions as a requirement, what guarantees it, what fails outside it; the script names the rows of a failed batch | R68 (new), R28, R34, R53, tests of sections 3, 5 and 6, section 13 | `E/16-domain.txt` |
| B8 | "None of them ever changes" is gone; `down-028` refuses while `ch_search_words` exists; the statements that change what a list is made from are listed | section 5, R70 (new), section 12 | — (read) |
| B9 | Statements without a hybrid word operand read no word list and keep their text | R69 (new), R42, tests of section 7 | — |
| B10 | The lock of each statement of the migration file, who waits and how long, what a timeout leaves | R72 (new), R25, tests of section 6 | `E/17-locks.txt` |
| B11 | The script checks that it runs as the tables' owner before any object | R71 (new), R32, R38, tests of section 6 | `E/18-owner.txt` |
| T1 | The trigger's cost a statement of 500 rows and a root publication; paid by the previous release from the migration file on | R23 | `E/10b-trigger.txt` |
| T2 | "Every delete", with the deletes that exist | R21 | — |
| T3 | The start's check stands after migration 034 and reads the start's schema | R25, R27 | — |
| T4 | Three more sentences that become untrue | section 10 (`CONTRACT.md` items 4 and 8, `web/README.md`) | — |
| T5 | The positions of a lexeme are shared by all runs: from how many occurrences what is lost | R18, section 13 | `E/19-positions.txt` |
| T6 | `place` takes the operand's words first, its parts only when the words stand nowhere | R59 and its test | — |
| T7 | A capital sigma at the end of a typed word | section 13 | — |
| T8 | 143,457, the count against Alphabetic-or-Nd | R11 | `E/01-compare.txt` |
| T9 | Production's probe digest is known and equal | R14, section 13 | F1 |
| N6 | A unit runs the parts it touched; the coordinator verifies the landed tree | section 12 | — |
| N7 | O1 decided by the owner (Q73); O2 to O5 decided by the coordinator; O6 a gate | section 1 | — |

**Second check (2026-12-04, commit `c6179125d`).** The same readers checked the corrections against their own findings
(`…/campaign/review-spec/CHECK-2.md`). Reader B passed. Reader A blocked on one missing row of section 12 and settled it
by text. The coordinator applied the texts below; they were not reviewed again.

| Item | Change | Where | Source |
|---|---|---|---|
| C2-A | The on-demand harness `upload-bounds.py` runs `down-028` in its phase A: U2 puts `down-036` first; `down-036` prints and takes variables as the other down-scripts | section 12 (fixtures table, U2's row), R38 | reader A, blocking; its three texts applied verbatim |
| C2-B | `nix/pkg/chronicle/source.nix` names the two new scripts, and U2 owns that | section 12 (U2's row) | reader A, not blocking; the coordinator's wording |
| C2-C | `SHARE ROW EXCLUSIVE` also waits for a vacuum, an analyze or an index build | R72 | reader A, not blocking; the sentence on automatic vacuum is the coordinator's |
| C2-D | The gap's arithmetic in the list test (h + 1,024 + p) | tests of section 3 | reader B, not blocking; its text |
| C2-E | The report predicate of a failed batch agrees with R68 (a chunk without `tags` is inside the domain) | R34 | reader B, not blocking; the coordinator's wording |
| C2-F | `FROMJSON` is inferred, not in the cited table; the error text for a `tags` that is an object | O1, R68 | reader B, not blocking; the coordinator's wording |

**While U1 was built and reviewed (2026-12-04).** U1's author listed the behaviour that R59 and R62 left open. An
independent reader traced the code against R1 to R5, R9, R59 and R62 and found nothing that blocks; the unit's tests
killed all 24 mutations of a list that was fixed before the code existed (`…/campaign/review-u1/`). The texts below are
the coordinator's.

| Item | Change | Where | Source |
|---|---|---|---|
| U1-A | The six characters that separate items | R62 | the author's open choice (Java's whitespace and space characters), ruled otherwise on measurements of PostgreSQL's parser |
| U1-B | A run of dashes alone stays as it is | R62 | the author's choice, as the prototype; accepted |
| U1-C | An operand without a word has no place; an unpaired surrogate counts three bytes | R59 | the author's choices, as `TextFold.occurrence`; accepted |
| U1-D | Words joined in one run by an operator character of a tsquery or by a colon were joined by AND and are a phrase; U4's case for it | R64, tests of section 11 | found by the coordinator while checking U1-A; measured; R62 itself is unchanged |
| U1-E | Which `or` is the operator | R64 | U1's reader, not blocking; measured |

U1's reader checked the author's correction and these texts (`…/campaign/review-u1/REVIEW-2.md`). The correction passed.
Of the texts one sentence of R64 blocked: its example `a|b` holds a stop word, and the closing parenthesis had been
measured only at the end of a run. Both are corrected here, the second by a further measurement
(`…/out/80-websearch-closing-parenthesis.txt`); the sentence on `or.` and the word "whitespace" in R62 were made
exact as the reader noted. These last corrections were not reviewed again.

**Before U3 and U4 were built (2026-12-04).** A drafting agent wrote their briefs and review material from this document
and reported where it leaves behaviour open or disagrees with itself. The rulings below are the coordinator's (decision
Q75).

| Item | Change | Where | Source |
|---|---|---|---|
| Q75 | The owner keeps O2 to O5 and R64's phrase rule, and says who decides further detail choices | section 1, R64 | decision Q75 |
| P-A | A hybrid statement whose text operands have no word names no fragment table and reads no list: its text changes | R69 | R69's list against R9, R40, R41 and O5 (a); the drafting agent's report |
| P-B | An unnamed relevance cursor is refused once in `mode:lexical` too | R48 | R40 against R48; read in the code |
| P-C | "The empty query" is the typed text; a text without a lexeme matches nothing, today and rewritten | R65 | the drafting agent's report; measured |
| P-D | The dimension test of the lexical leg stays at its join | R65 | the drafting agent's report; the coordinator's ruling |
| P-E | Who writes item 3's clause on MCP; what U4's row means by `SearchIndexTest`; shared fixtures; the port's wording | section 12 | the drafting agent's report; the coordinator's rulings |

An independent reader checked these texts before they landed (`…/campaign/review-spec/CHECK-3.md`). It blocked one
sentence of R65: the measurement cited for the rewrite of `->` had bound `-`, and the rewrite is `-""`. That was
measured since (`…/out/82-rewritten-arrow.txt`) and the sentence corrected. Its notes were applied: the lines cited in
R48, R69's heading, two sentences that still said the owner may strike a choice, a pointer at item 3 of section 10,
and the wording of R65's inference. These corrections were not reviewed again.

**While U2 was built and reviewed (2026-12-05).** U2's author listed ten places where sections 5 and 6 left behaviour
open. Two independent readers reviewed the unit (`…/campaign/review-u2/`): the migration, the triggers, the start and
both down-scripts hold; both blocked the script's batch loop (B1 below). The unit's tests killed all 14 mutations of a
list fixed before its code existed. After the author's correction both readers passed it, and the tests killed all 6
mutations of a second list, fixed before the corrected code existed (`…/campaign/review-u2/mutation-mapping.md`). The
texts below are the coordinator's and were not reviewed.

| Item | Change | Where | Source |
|---|---|---|---|
| U2-A | A batch locks its rows first and waits for none (`FOR KEY SHARE … SKIP LOCKED`); 200 rows a batch; the repetition on `foreign_key_violation` (B4 of the first review) is gone; a passed-over row is left to the final check and the next run | R28, R31, R34, tests of section 6, section 13 | both readers' finding B1 (a deadlock with a deletion of two rows of a batch); the coordinator's ruling |
| U2-B | The rebuild's duration is estimated from batches measured on production (read-only): about 9 hours in one session, about 1.1 hours with six, where the first version said 1.4 to 1.9 hours; the row locks' write-ahead log is estimated, not measured | R39 | the coordinator's measurement, 2026-12-05 |
| U2-C | A confined run ends `range-complete` with the count of rows without a list; a bound that is no id is refused in the preflight | R34 | the author's open point 3 and reader B's note; accepted |
| U2-D | An invalid index refuses the start also without row 36; row 36 without the index refuses; the heads' bound has its own sentence | R27 | the author's open points 1 and 2; accepted (R26 needs the first) |
| U2-E | A failed final check ends `check-failed` with exit status 3 | R35 | the author's open point 9; accepted |
| U2-F | Accepted as built, no requirement text changed: `lock_timeout` is 5 s for the migration file and 0 afterwards; the script works in `current_schema()`, `down-036` in `public`; the preflight's probe is R14's statement with the functions' bodies written out (no function exists yet); `down-028` refuses in every mode, before its `absent` exit; `down-036` says in its header that the server is stopped, and its plan token binds the counts of lists | R32, R33, R38, R72 | the author's open points 4 to 7 and 10 |
| U2-G | `IndexedSearchTest`'s index-disabled control plans its statement without executing it: its subject is the planner's choice, and the executed sequential scan took 19 to 24 s under the 30 s statement bound | no requirement; `IndexedSearchTest.scala:141-143` | the author's request after one failure under load; the coordinator's ruling. Both assertions stand |
| U2-H | `ann-budget.py:136` no longer overrides `annotation.requestPolicy` with a string. With the override the harness stops at its first server start (seen on U2's branch; the line is `main`'s since `2a964acc7`). Without it U2 ran `test-ann-budget.sh` once: 15 checks, none failed | no requirement; section 12's table of fixtures names the harness | found by U2's on-demand run |
| U2-I | Noted, not changed: a start that finds revisions without an epoch whose archive projection is missing or of another lexical version rewrites the info rows of several sessions in one transaction (`ArchiveProjection.scala:132-156`). Beside the script's step 4 (one `UPDATE` of the heads' info rows, about 2 s) the two could deadlock; PostgreSQL would end one of them, and either is run again. No test covers it | R54 | reader B's check of the corrections (read, not run), not blocking |
| U2-J | The operations text: a deletion can meet several running batches one after another, about a second each; 5.9 million search rows in both places | `chronicle/docs/operations.md`, "Word lists" | reader B's notes 1 and 3 |

**While U4 was built and reviewed (2026-12-05).** U4's author asked the coordinator four times before writing a part;
the coordinator ruled under the owner's decision Q75 (`…/campaign/RULINGS-while-U3-U4-build.md`). An independent
reader reviewed the unit (`…/campaign/review-u4/`): everything on the bar held except one sentence of `CONTRACT.md`
that the author had amended (U4-E); after the correction the reader checked it once more. Its tests killed 12 of 15
mutations of a list fixed before its code existed (U4-K). The texts below are the coordinator's and were not reviewed.

| Item | Change | Where | Source |
|---|---|---|---|
| U4-A | `GenerationLineageTest.scala:496` asserts, for the Lexical page, the relation its candidates come from (`ch_search_words`); the page stays within the case's two authorization bounds (17 against 32, 16 against 22) | section 12, fixtures | the fixtures table had missed the line; the author's question; ruling |
| U4-B | The empty lexical query keeps today's statement on `ch_search_chunks`, without `document`, the lexical score 0; a plan case holds that the scoped statement goes through `ch_search_session`. Rejected again: an index on `ch_search_words(session_id)` | R22, R65 | the author's question (R65 against R22 for one supported input); ruling |
| U4-C | The semantic statement gives its candidates `NULL::tsvector AS document`; a case drops `ch_search_fts` and both `document` columns in a database of its own and every mode, pass, the empty query and the oracle answer as before | R65 | the author's question (ruling 8 of his brief against the offer to U5); ruling |
| U4-D | `McpSourceBoundaryTest.scala:182`: the SELECT-only role may read `ch_search_words`. A role of its own that runs the read tools needs that grant from this release on; production has no such role | section 12, fixtures; `chronicle/docs/operations.md` | the author's question after a failed case; ruling; the coordinator's read of production's roles |
| U4-E | In hybrid's ranking and lexical leg and in lexical mode with a text a chunk's place is the list row's `ordinal`; a semantic leg's exact pass, semantic mode and the empty lexical query read the search row's, which is unknown for rows from before migration 028. `CONTRACT.md`'s sentence on exact ties says so | R65; section 10, item 8 | the author's open point; the reader's blocking finding on the first wording; corrected |
| U4-F | Two cases hold the rewritten text in hybrid for a term the rule cuts: at the lexical leg (a piece that only the leg can bring) and at the shared rerank (the credit decides the order). The first runs under a scope, so through the exact pass only | section 11, tests | the reader's note: binding the typed text there passed every suite |
| U4-G | A known limit of R17 for one crafted input (U+0130) | R17 | the reader's note; not run |
| U4-H | Accepted as built, no requirement text changed: hybrid's nearest pieces are joined to their lists by an inner join (R26: every search row has its list); the oracle computes the lists in every mode and binds the rewritten text in semantic mode too, unused; `Operation.Related` (`related_sessions`) is a lexical search whose seed text is now rewritten like any other | R65, R66 | the author's open points 4 and 5, his list of callers |
| U4-I | For U5: the "before" side of four cases of `SearchRulesPostgresTest` reads `ch_search_chunks.document` as `TestPublications.scala:17`, `:21` write it; `chronicle/scripts/ann-recall-probe.py:42-43` mirrors the semantic leg with `ch.document` | section 12, the row of U5 | the author's requests |
| U4-J | Not run by anybody: phase H of `test-upload-bounds.sh` (60 GiB, hours); the oracle's edit there compiles, and its rewrite equals the prototype on 200,000 generated texts. `test-ann-budget.sh` was run once on the unit's head before the corrections: 15 checks, none failed | section 12, harness scripts | the author's report |
| U4-K | Three of the 15 mutations survived the unit's tests on its first head: the lexical score bound with the typed text, hybrid's ranking bound with the typed text, and hybrid's lexical leg without its limit. No "Tests" paragraph names these cases, so none blocked the landing. The correction of U4-F added a case for the second; cases for the other two are added after the landing, and the three mutations are run again (`…/campaign/review-u4/mutation-mapping.md`, "Second run") | section 11, tests | the mutation run |

**While U3 was built and reviewed (2026-12-05).** U3's author asked the coordinator before writing two parts, and the
coordinator ruled under the owner's decision Q75 (`…/campaign/RULINGS-while-U3-U4-build.md`); after the author's first
report the coordinator ordered one correction before the review (U3-C). An independent reader then reviewed the unit
(`…/campaign/review-u3/`): the statement, the result sets and the contract texts held, and two findings blocked (U3-D,
U3-E); after the corrections the reader checked them once more. Its tests killed 15 of 17 mutations of a list fixed
before its code existed; cases were added for the two survivors (U3-E, U3-J), and a second run killed both. For U4's
three surviving mutations (U4-K) two cases were added after its landing, and a second run killed all three. The
repository's verification failed three times on the way to this landing: once on the fixture of U3-K, and twice only
in a case of another campaign whose leases run in real time (`ClaimOrderLargeClickHouseTest`, on a loaded host; every
other member check passed in both runs). The run of record waited for a lull of the host's load and built that member
check first and by itself (`…/campaign/landing/`). The texts below are the coordinator's and were not reviewed.

| Item | Change | Where | Source |
|---|---|---|---|
| U3-A | The contract case "semantic witnesses … newer HEAD pin" asserts for hybrid the published view and semantic evidence only, and the head's pin for `mode:lexical` | section 10, `ArchiveIndexContract` | the first list had missed the case; the author's question; ruling. It changes the suite that the ClickHouse port implements |
| U3-B | `CONTRACT.md`'s sentence on relevance cursors names version 4, the ranking's name and the refusal of older cursors | section 10, item 9 | R48 made the sentence untrue; the author's note; ruling |
| U3-C | An operand's query stands in a CTE `q<i>` and is evaluated once in every plan; a plan case holds it under `force_generic_plan` | R43; section 7, tests | the author's measurement (a generic plan rechecks about eight times slower); the coordinator's correction before the review |
| U3-D | The web client accepts a `Literal` match at the row's published view. Before, it refused the page: the default search would have failed in the browser for nearly every query that finds a word, with every suite passing (the unit test asserted the refusal, the browser fixture pinned its `Literal` to the head). One result file is now produced by a server test and checked by a web test | O2; R61; section 10, Web UI; section 12, the row of U3 | the reader's blocking finding: O2 (a) had been chosen without reading the client's rule; corrected, with the author's walk of every check the client makes on a page |
| U3-E | Cases with a piece that begins inside its message hold the place's move by the span start, on PostgreSQL and in the contract's case on both stores | R59; section 10, `ArchiveIndexContract` | the reader's blocking finding: every fixture's pieces began at byte 0; corrected |
| U3-F | Accepted as built, no requirement text changed: `MemorySearch`'s word part is its existing `words` (every word of the operand in one piece's document or one metadata value; no phrase, stem or case cut); the page column of the word places is charged with the page as semantic references are; a page row carries no metadata lists (the word statement lists the corpus columns, with an assertion); a hybrid statement without a text operand keeps its `matchedView` text; "a relevance cursor names its rule" is a case of `ArchiveRelevanceTest`, the contract's existing cursor case covers the refusal on both stores | sections 7, 9 | the author's open places 3 to 9 |
| U3-G | Not committed as a test: the 114 distinct statements of reads without a hybrid text operand were byte-identical at base and head in a server-log comparison; the committed case of R69 asserts that such a statement names no word list | R69 | the author's report; the reader's note |
| U3-H | `CONTRACT.md` item 3 has its clause on the MCP search since both units are on `main` | section 10, item 3 | section 12, "Parallel" |
| U3-J | A published row that only a metadata value selected has no place of a word: a case on PostgreSQL and the same property in the contract's case of the word place, on both stores | R60; section 9, tests | the mutation run: the cases that asserted "metadata only: none" used a head without a published view, where no implementation could give a piece |
| U3-K | `GenerationLineageTest`'s fixture `hidden` puts its word into the pieces' summary, not into their text. With the text, as the fixtures table had told U4, a piece was longer than its span and the archive's word place refused it: each unit alone passed the suite, the two together failed the repository's verification once (`…/campaign/evidence-u3/verify-925e503d7.log`). The fabricated pieces of `IndexedSearchTest`, of `SearchRulesPostgresTest` and of `ann-budget.py` are still of another shape; none of them is read by a hybrid archive search | section 12, fixtures; section 13 | the first verification of U3 on top of U4. The reader of U3 had named the shape as not established by reading; the coordinator measured it on production only after this failure |
| U3-I | Known and left: the link of a hit carries `find=<operand>`, and the conversation's Find is a substring search. A word hit by stem, by parts or across another separator (`deploy py` for `deploy.py`) opens the conversation at the right place with a Find that reports no hit; hits by meaning behave so already. No test shows the page after landing | section 13 | the reader's note in the check of the corrections |

**After U2 had landed: step 2 under the start lock (U2b, 2026-12-05).** A rehearsal of the coordinator's runner for
the rebuild on production started five sessions of the script together, as the operations text allowed once a first
session had printed `BUILD036.objects|present`, and one of them failed in step 2 (`tuple concurrently updated`). The
instruction did not prevent what it named: every session runs the migration file. Unit U2b serializes step 2 by the
start lock. An independent reader passed it, with two notes that became sentences of the operations text (the script
is run only as `psql -f` in a session of its own; no release is started while sessions of the script are in step 2),
and its tests killed 3 of 3 mutations of a list fixed before its code existed. The texts below are the coordinator's
and were not reviewed.

| Item | Change | Where | Source |
|---|---|---|---|
| U2-K | Step 2 of the script runs under the start lock (`pg_advisory_lock(71393721)`, session-level, asked for while `lock_timeout` is 0, released after the file); a new output line `BUILD036.start_lock|held`; sessions over ranges may be started together | R32, R34, R72; section 6, tests | the rehearsal of the runner (`…/rebuild-036/rehearsal/20261205T053016Z`, `…053622Z`); unit U2b (`…/campaign/unit-U2b-step2-lock.md`, `…/campaign/review-u2b/`) |
| U2-L | The operations text no longer tells the operator to start one session and wait; it says what the start lock means for a release that starts beside the script | `chronicle/docs/operations.md`, "Word lists" | the same |
| U2-M | Not covered by a test: a real start of a release against the script's lock (a session of the case stands in for it); the script behind a connection pooler in transaction mode (production's admin socket is a direct connection) | section 13 | U2b's author |

**While the lists were built on production: a batch reads only the lists of its range (U2c, 2026-12-05).** The rebuild
on production ran slower than estimated; a look at the running batches showed why: their `NOT EXISTS` ran as a merge
anti-join that read every list below the batch. The owner let that run finish with the reviewed script (decision Q79);
unit U2c corrected the script for the next use. Its case was written first and fails on the old script (5,001 entries
of the lists' primary key read where 401 are needed); it makes the test database plan as production did by three
planner settings of the script's session, and a control inside the case fails if a later planner no longer does so
under them. An independent reader passed it with nothing blocking. Planned on production after the rebuild
(`…/out/113-batch-plan-old-new-custom-1.txt`, plans only): wherever the old statement's plan was the merge anti-join
without a condition on the lists, the new one's is a nested loop whose scan of the lists has the id and both bounds as
its condition. The texts below are the coordinator's and were not reviewed.

| Item | Change | Where | Source |
|---|---|---|---|
| U2-N | The three `NOT EXISTS` of the script that ask for a search row's list (the batch, the report of a failed batch, a confined run's count) name the list inside the batch's or the range's bounds; one case holds the number of index entries a confined run reads | R34; `build-036-search-words.sql`; `SearchWordsMigrationTest`, "a run over a range does not read the lists below it" | production's batches (`…/out/100` to `108`); unit U2c (`…/campaign/unit-U2c-batch-range.md`), its review (`…/campaign/review-u2c/`) |
| U2-O | R39 has what the rebuild cost on production, and the operations text's "How long" and "Cost" give those numbers in place of the estimates; a sentence on the cache the lists need | R39; `chronicle/docs/operations.md`, "Word lists" | the runner's logs and the counters read before, during and after (`…/out/96-*`, `114`) |
| U2-P | Noted, not changed: the final check of step 6 and the runner's own check ask `NOT EXISTS` without bounds over all ids, once a run (seconds on production); with complete lists a run over all ids plans its one batch as a hash anti-join over both tables, which is what that pass needs | R35 | the reader of U2c; `…/out/113-*` |
| U2-Q | Not covered by a test: the reads of the failed-batch report under the device (its result is covered by the domain case); the corrected script at production's size and with a build's statistics (planned only, after the build) | section 13 | the reader of U2c |

**Measured on production after the rebuild (2026-12-05, 14:14 to 14:31 UTC).** The statements of `main` at
`3dcf9958a`, extracted by an agent without access to production and run read-only by the coordinator with `EXPLAIN
(ANALYZE, BUFFERS)`, each twice, for the reader who owns all 12,768 conversations, under the service's `work_mem` and
its 30 s statement bound; the query vector was a stored piece's, the embedding service was not called
(`…/campaign/measure/`, `…/campaign/measure-run/`, `…/out/99-measure-*`). The criteria were written before the first
number (`…/campaign/measure-run/CRITERIA.md`). Every archive plan read the lists through `ch_search_words_fts`,
evaluated each operand's query once (R41 to R43) and worked on the reader's corpus; none came near the bound. Times
are of the second run.

| Statement | Time | Of it |
|---|---|---|
| Search view, `lense subagent` | 7.2 s | corpus 0.7 s; word parts 0.05 s (6,910 pieces) and 1.9 s (473,830); semantic parts 2.3 s and 2.2 s |
| Search view, `subagent` | 5.0 s, 6.4 s | corpus 0.7 s; word part 1.9 to 3.0 s; semantic part 2.3 s |
| Search view, `error` | 7.2 s | word part 4.1 s (1,498,807 pieces); semantic part 2.2 s |
| Search view, `file` | 9.0 s | word part 6.0 s (2,381,359 pieces); semantic part 2.2 s |
| Search view, the phrase `error message` | 6.9 s | word part 3.9 s (70,775 pieces of 304,850 rechecked: 12.8 µs a rechecked row); semantic part 2.2 s |
| Search view, `archiveindex` | 5.3 s | word part 2.4 s (21,798 pieces of 163,785 rechecked); semantic part 2.3 s |
| Archive view, `lense subagent` | 7.1 s | as the Search view's |
| MCP lexical, `lense subagent` | 96 to 108 ms | 1,526 pieces; on the old column through the product on 2026-12-04: 238 to 385 ms |
| MCP lexical, `lense` | 240 ms | 7,661 pieces, 31 µs a piece; the same statement on the old column and table: 144 ms, 7,588 pieces, 19 µs |
| MCP lexical, `error` | cancelled at 30 s, twice | 1,498,807 pieces match; on the old column and table 18.5 s for 1,058,840 |
| MCP hybrid, `lense subagent` | 292 to 331 ms | |
| MCP lexical and hybrid under a scope of three sessions; the empty scoped query | 14 to 123 ms | |

What the numbers say. The word part costs what R50 states: 2.5 to 4 µs a matching piece with its join, sort and
aggregate, and 13 to 14 µs a rechecked row of a phrase; it is linear in the matches and a frequent word takes seconds.
The semantic part costs 2.2 s an operand for this reader, 2.1 s of it one test: for each of its 1,000 candidates the
statement scans the materialized corpus (12,768 rows) for the candidate's session. That text is the deployed
release's, unchanged by this work (`ArchiveIndex.scala:326` at `e907de146`, `:390` at `3dcf9958a`). So the search of
the incident takes 7.2 s where the coordinator's criteria had expected less than 3 s; the criteria's baseline, 3.9 to
5.1 s on 2026-12-04, had been the old fragment scans alone and not the whole search, which was never measured (its
parts add up to about 9 s). The MCP search ranks every matching piece and checks its access a piece: about 31 µs a
piece on the lists against 19 µs on the old column, and the word rule matches more pieces (1.50 against 1.06 million
for `error`), so a single word in more than about a million pieces runs into the bound, which the deployed release
reaches at about 1.6 million. One more statement was cancelled in the measurement and is no finding: the coordinator
ran the MCP hybrid search's exact pass over the whole archive, which the product runs only for a visible set of at
most 20,000 pieces or under a scope. Not measured: the embedding call, concurrent load, the generic plans of a
prepared statement at this size, a cold cache (the lists and their index are not in the deployment's warm-up; a
frequent word reads the list row of every match, 273,011 blocks for `subagent`), result quality. Both costs were put
to the owner as decisions Q81 (the semantic part's test) and Q82 (the MCP search's frequent word).

**After the measurement: a semantic part tests a candidate without reading the corpus again (U6, 2026-12-05).** The
owner had the semantic part's test corrected before the deployment (decision Q81). The coordinator's brief prescribed
two tests joined by AND. The unit's author measured on an owned cluster that the planner then evaluates the lookups by
key before the membership, and found that an existing plan assertion fails with every form that reads the generation
by key inside the part; the coordinator ruled the form of R73 and the changed assertion while the unit was built
(`…/campaign/review-u6/RULINGS-1.md`). An independent reader passed the unit with nothing blocking
(`…/campaign/review-u6/REVIEW-1.md`). Its tests killed all 11 mutations of a list fixed before its code existed (three
of them added with the rulings): six by a result, one of these only through an existing suite
(`SemanticLegBudgetTest`; in the unit's own suite that mutant fails the assertion on the form of the statement's
text), four by a plan assertion alone, as the list foresaw for the three that change no result and for the return of
the previous text, and one by an error of the statement in two named cases. The texts below are the coordinator's and
were not reviewed.

| Item | Change | Where | Source |
|---|---|---|---|
| U6-A | The form: `CASE WHEN <membership> THEN <keyed test> END` with a bare `IN`; the published generation's row only for a row of another origin, under an explicit `<>`. The brief's two wrapped subqueries joined by AND are withdrawn | R73 | the author's measurement (`…/campaign/evidence-u6/05-forms-measured.log`); ruling 1 |
| U6-B | `GenerationLineageTest.scala:520-521`: the archive statement reads `ch_generations` at most twice for the corpus and once for each row of another origin (it was: twice); the comment says so | R73 | ruling 2; the independent reader's answer 11 |
| U6-C | For a row of the published generation the equal results rest on a foreign key (`ch_search_chunks.generation`, migration 002); `ch_sources.published` has none | R73 | ruling 1; the reader's answer 9 |
| U6-D | Known limit, not corrected: a membership set that does not fit the hash memory is scanned for every candidate, with the restrictions evaluated for every corpus row | R73 | the author's answer; the reader's note |
| U6-E | Argued and not held by a fixture: a session whose `published` names no generation, a tombstoned source with search rows, a source without an owner target | R73, "The same rows" | the reader's note |
| U6-F | The on-demand check `test-ann-budget.sh` failed once on the unit's commit, in the MCP semantic search, which the unit does not touch, and passed twice afterwards (on the base, and on the unit's commit again). Its criterion for that search stood at 16, 19 and 18 of 20 with a threshold of 18, where two runs of the night before gave 20. On the landing tree of the two units it passed with 20, 19 and 19. Reported, not explained: `…/campaign/evidence-u6/ann-budget-RUNS.md` | section 13 | the author's run; the coordinator's controls |

**After the measurement: the MCP search answers a text that matches very many pieces (U7, 2026-12-05).** The owner
held the deployment for this unit (decision Q82) and chose its behaviour from a measured proposal (Q83): every query
is answered, and above 200,000 matching pieces a session is scored by its first 8. Two statements of the coordinator
to the owner were wrong and are corrected in R76: the count that chooses the statement does not cost "about a
millisecond", and the deadline is not "about three times this archive" away but 1.6 to 1.8 times for the most frequent
words. On the corrected numbers the owner decided to land the unit as built and to have durable headroom proposed
apart (Q84). While the unit was built the coordinator ruled twice (`…/campaign/review-u7/RULINGS-1.md`): the brief's
count would have read every candidate's list of a phrase, and the numbers enter through a binding of the plugin. An
independent reader passed the unit and, after one correction round (two texts, two cases), its corrections
(`…/campaign/review-u7/REVIEW-1.md`, `CHECK-2-result.md`). Its tests killed all 14 mutations of a first list, fixed
before its code existed but for two entries added with the rulings, and 6 of the 8 of a second list (U7-G says why
there are two); the two survivors were missing tests and not defects, corrections 1 added a case for each, and a
second run killed both. The texts below are the coordinator's and were not reviewed.

| Item | Change | Where | Source |
|---|---|---|---|
| U7-A | The count is an upper bound that reads no list (the query's tree, phrases as AND; a tree `T` is not counted). The brief's count with the text's own query is withdrawn | R75 | the author's question; ruling 2 |
| U7-B | The numbers are a constructor value of the adapter (`LexicalRanking`), bound in `ChroniclePlugin.scala` and asserted as wired defaults | R74 | ruling 1 |
| U7-C | The brief's "must not get slower … about a millisecond" is read so: a search whose words stand together in at most 200,000 lists runs R65's statement after a count that reads no list; that count costs 11 to 42 ms for a rare word | R75, R76 | ruling 2; the measurement on production |
| U7-D | The author's departures from the brief, accepted: the picked pieces' lists are looked up by key and not carried along (smaller temporary files; 9.0 s against 8.3 s in the coordinator's prototypes); the scope stands in `corpus` only; the count is taken after R65's statement is built | R75 | the author's report; the reader ("none changes a result or a refusal") |
| U7-E | The tool description said of hybrid what holds only of lexical mode ("finds and counts every matching session"), and the contract's sentences left out the scope; both corrected | R77 | the reader's recorded finding; corrections 1 |
| U7-F | Two cases added after the run of deliberate faults: a piece of an incompatible profile is no candidate of Hybrid's lexical leg in the statement for many matches; above the number the leg takes the best of the picked pieces by rank | R74 | the two survivors of the first run; corrections 1 |
| U7-G | By an error of the coordinator's filing the author read the first list of deliberate faults (14 entries) after his cases were written, and added one case afterwards (the order of a session's pieces, with fixed ids). A second list of eight entries that he had not seen was run with it; rulings are filed apart since | section 12 | the author's disclosure; `…/campaign/review-u7/mutation-report-1.md` |
| U7-H | Known limits, recorded by the owner's decision Q84 and not corrected: R76 | R76, section 13 | the measurement on production |

**Measured on production for U6 and U7 (2026-12-05, 17:08 to 18:31 UTC).** Read-only, through the guarded wrapper,
each statement planned without execution first; the reader who owns every session. For U6 the statements are the
coordinator's derivations of the extracted two-word statement with the part's test in the form of R73; for U7 they are
the product's own at `e0fe68337`, lexical mode (`…/campaign/review-u6/production-prototype.md`,
`…/campaign/review-u7/production-product-statements.md`, `production-count.md`).

| Statement | Time | Of it |
|---|---|---|
| Search view, `lense subagent`, the semantic parts as R73 | 4.1 s, 3.2 s (before: 7.2 s) | semantic parts 0.10 to 0.20 s each (before: 2.2 to 2.3 s) |
| One semantic part, the previous text and R73's side by side in one snapshot | 2.9 s and 0.07 s | 1,000 rows each, equal ids and distances in order; 485 through the segments' probe |
| MCP, the count of R75 | 23 to 37 ms; 0.5 to 0.7 s when it stops at the bound | no list read; 1,934 to 136,632 blocks of the table |
| MCP lexical, `subagent` (0.48 million matching pieces, 12,590 sessions) | 4.0 s | 38,295 lists ranked |
| MCP lexical, `error` (1.51 million, 12,149 sessions) | 11.0 s, 9.0 s (before: cancelled at 30 s) | 92,091 lists ranked |
| MCP lexical, `file` (2.40 million) | 18.5 s | 5.0 s of it waiting for 87,393 blocks |
| MCP lexical, `run` (3.65 million) | 16.9 s | |
| MCP lexical, `test` (4.51 million, 78 % of all lists) | 16.4 s | rows 3.1 s; join and piece test 4.5 s; sort 4.6 s (292 MB on disk); numbering 0.7 s; 96,433 lists ranked 3.4 s. With `work_mem` 1 GB: 18.0 s |
| MCP lexical, the phrase `error message` (71,117 pieces, all ranked) | 0.7 s and 7.7 s (before: 5.6 s) | 236,791 rows removed by the recheck in both |

The archive grew from 6,063,534 to 6,135,361 indexed pieces between 12:33 and 18:31 UTC that day (12,000 an hour).

**Measured on production with the product's statements of both units (2026-12-05, 19:58 to 20:06 UTC).** An agent
without access to production extracted the statements at `f92bdf1f1`, the two units on `main`, from the server's log
of the product's own calls on an owned cluster, and showed each to run through `psql` with the product's result
(`…/campaign/measure2/STATEMENTS.md`). Against the extraction at `3dcf9958a`: the MCP statements for few matches are
byte for byte the same, and the archive's statements differ in `a0` and `a1` alone. The coordinator ran them
read-only, each planned first, each with what the product sends before it in the same transaction
(`…/campaign/measure-run/RESULTS-product-statements-u6u7.md`).

| Statement | Time | Of it |
|---|---|---|
| Search view, `lense subagent` | 4.3 s, 3.5 s (before the units: 7.2 s) | corpus 0.8 s; word parts 0.07 to 0.09 s (7,197 pieces) and 2.3 to 3.1 s (479,937); semantic parts 0.07 to 0.19 s each |
| Search view, `subagent` | 3.4 s, 3.1 s (before: 5.0 s, 6.4 s) | word part 2.1 to 2.4 s; semantic part 0.13 to 0.14 s |
| Search view, `error` | 6.7 s (before: 7.2 s) | word part 5.7 s (1,514,077 pieces); semantic part 0.12 s |
| Search view, `mode:semantic subagent` | 0.90 s, 0.94 s | corpus 0.7 s; semantic part about 0.15 s |
| MCP lexical, `lense subagent` (the count: 1,726) | 59 ms, 77 ms | R65's statement |
| MCP lexical, `lense` (7,197) | 186 ms, 265 ms | R65's statement |
| MCP hybrid, `lense subagent` (1,726) | 371 ms, 396 ms | R65's statement |
| MCP lexical, `error` (the count stops at 200,001) | 9.6 s | 1,514,082 list rows matched, 92,306 lists ranked, 12,177 sessions |
| MCP hybrid, `error` | 10.0 s, 9.8 s | the profile test for every matched list row: about 1.2 s |
| MCP lexical, `error`, a scope of three sessions | 2.3 s, 2.4 s (R65's scoped statement: 2.5 s, 2.6 s) | 1,514,082 list rows read, 757 pieces ranked |
| MCP hybrid, `error`, the same scope | 3.6 s, 3.7 s (R65's scoped statement: 2.3 s, 2.9 s) | the profile test for every matched list row |

In every semantic part the plan is R73's: the scan of the vector index as the access path, the membership hashed, the
corpus scanned once (12,880 rows), 1,000 lookups of `ch_sources`, 12 of `ch_generations` under the one-time filter.
Not run: an exact pass (the product sends one only for a visible set of at most 20,000 pieces or under a scope), the
most frequent words in hybrid mode. Not measured: generic plans of a prepared statement, a cold cache, concurrent
load, the embedding call.

**After the deployment: the search view refused pages of word places by its own byte budget (U8, 2026-12-05 and 06).**
The owner deployed `main` with the units through U7 on 2026-12-05 at 22:47 UTC; the release started on production's
lists and served. Its search view then answered a search for two words with "archive search source byte budget
exceeded": the operation record has two requests of `ArchiveSearch` with the outcome `read-budget`, 2.2 s each. This
was a defect of U3 and was not expected. Every archive search has a source budget of its own, then 64 KiB (R78).
Before U3 the place of a literal match cost about 150 bytes of coordinates computed in the database, and a row read at
most one whole piece, a semantic one. Since U3 the place of a word is computed in the service from the stored piece
(R58, R59), so a row reads up to two whole pieces and a page up to twenty: 53 KB at production's median piece before
its rows are counted. It was not seen before the deployment, for four reasons that are all the coordinator's: R58
says how one piece is charged and no requirement added a page's charges up; the suites' pieces hold a sentence (about
400 bytes as charged in the new suite's control, the coordinator's arithmetic from the reader's estimate of that
page; no other suite's fixture was measured; production's median is 2,659); U3's review asked how one read is charged
and no question asked what a page charges; and the measurements on production above ran the page statement and the
three statements that read the page's rows after it (one of them sums the rows' charged bytes; under `EXPLAIN ANALYZE`
it shows a time and no sum), but not the reads of the stored pieces, up to twenty a page, for which the extraction
had no runnable script, and nobody added a request's charges up against the budget. (An earlier text of this
paragraph said that the measurements "never carried out the reads that follow"; that was wrong for the three
statements named here.) The owner chose among four corrections (decision Q87): the bound becomes 256 KiB and
the results stay as they are. Not chosen: the same with a later unit that reads only the fields a place needs and
charges the tags once; a word hit that points at its passage without a place; the place computed in the database.
An independent reader passed the unit with two findings recorded (`…/campaign/review-u8/REVIEW-1.md`). The unit's
tests noticed a positive control and all six entries of a list of deliberate faults, four fixed before the code
existed and two added with the ruling, each by an assertion on an answer, on a refusal's words or on the number of
charges, none by a failing statement (`…/campaign/evidence-u8/mutation-run-1/`). Corrections 1 closed the first
recorded finding (U8-D) and the reader checked them (`CHECK-2-result.md`); the second, that the reproduction's third
case is true of this correction alone, lapsed with the owner's choice. The texts below are the coordinator's and
were not reviewed.

| Item | Change | Where | Source |
|---|---|---|---|
| U8-A | The bound is 256 KiB (`ArchiveSearchPolicy.maximumSourceBytes`; before: 64 KiB). Nothing else of the product changes: the statements, the reads, the results and the result's bound are as they were | R78; `CONTRACT.md` | the owner's decision Q87, option 1 |
| U8-B | `ArchiveSearchSourceBudgetTest` reproduces the defect with pieces and rows of production's median sizes: on the deployed code its two regression cases fail with production's message and its control with short pieces passes (`…/campaign/evidence-u8/01-new-suite-on-base-6bdb46397.log`). From this unit on, a unit that changes what a search reads has a test at production's sizes | R78, tests | the unit |
| U8-C | Three existing cases held the old number or filled a page to the bound. `ArchiveSearchTest` and `ArchiveIndexContract` build their page from the constant, assertions unchanged. `ArchiveLiteralWitnessTest`, "literal positions leave the page budget as it was …", pads the title of the lookahead row alone: eleven padded titles at the new number made a result of about 237 KB, over the result's bound | tests | ruling 1 (`…/campaign/rulings/U8-RULING-1.md`) |
| U8-D | The contract's case of the search's own bound asserts the refusal's words on both stores. At the new number the result's bound refuses the same page with the same code, so the case would have passed with the search's own bound dropped, and the in-memory store had no other holder of it | `ArchiveIndexContract` | the reader's recorded finding; corrections 1 (`…/campaign/rulings/U8-CORRECTIONS-1.md`) |
| U8-E | A page that the source budget admits can be over the result's bound and is then refused in that bound's words. No page answered before is refused now: one bound was widened and nothing else changed | R78 | the author's reading, confirmed by the reader; a case holds both refusals |
| U8-F | Recorded, not corrected: no test states the number 256 KiB itself. A lowering fails the reproduction; a later raise is held by the contract's sentence alone | R78 | the reader's check of the corrections |
| U8-G | Known limit, by the owner's choice: the pages of section 13, "Pages the search view still refuses" | section 13 | the measurement on production; decision Q87 |
| U8-H | Not verified by this unit: the corrected request on production, which the next deployment carries out first; the six-byte count of the result's bound (read in the code, no test) | | the author's report |

**Measured on production for U8 (2026-12-05, 22:57 UTC, to 2026-12-06, 00:08 UTC).** Read-only, through the guarded
wrapper, each statement planned first. The sizes are of the JSON text as the budget charges it; no stored text was
selected (`…/out/134` to `137`). The sample pages are the product's page statement, as extracted at `f92bdf1f1`, with
the charges added as the code adds them, a derivation of the coordinator's (`…/campaign/measure-run/budget.py`,
`budget-pages.py`): the first 301 rows as 30 consecutive pages of ten, each with its lookahead row. The vector is a
stored piece's, not the embedding of the typed words, so the semantic places are not those of the owner's own page.

| What | Sizes in bytes |
|---|---|
| A stored piece as charged (9,851 sampled) | mean 2,265, median 2,659, 99th percentile 3,514, largest 3,986; in the mean the text is 1,477 of it, the summary 420, the tags 146, the spans 54 |
| The parts of a page row (12,944 conversations) | metadata: mean 462, largest 739; source: largest 299; tags, twice: median 376, 99th percentile 5,242, largest 84,798 |
| Conversations by their tags as charged, twice (12,989, an hour later) | over 8 KB: 71; over 16 KB: 19; over 32 KB: 2; over 64 KB: 1. The eight largest: 84,798, 41,300, 30,590, 30,012, 28,956, 26,774, 26,550, 26,004 |

| Search | Pages over 64 KiB | Largest page | Pages over 256 KiB | Over 64 KiB by the accounting before U3 (estimated) |
|---|---|---|---|---|
| `subagent lense` | 17 of 30; 15 of the 19 pages whose rows all show two word places | 133,460 bytes | 0 | 1 |
| `error` | 19 of 30 | 180,496 bytes, with the row of 87 KB | 0 | 5 |
| `subagent` | 0 of 30 | 45,441 bytes | 0 | 0 |
| `mode:semantic` | 0 of 30 | 44,869 bytes | 0 | 0 |

The two refused requests took 2.2 s each up to their refusal, which comes after the page statement; the operation
record holds no request's text. The page statement of the search the owner reported, `subagent lense`, was run on the
deployed release between 23:55 and 00:24 UTC: 4.0, 3.0 and 3.1 s under `EXPLAIN ANALYZE`, and 4.1, 3.0 and 2.8 s with
its per-node timing switched off, the first run of each kind reading 170,000 and 287,000 blocks from disk. So the
instrumentation does not explain the difference, and why two requests ended sooner than this statement runs alone is
not established; a request that is answered leaves its time in the operation record.

**After U8's deployment (2026-12-06, 01:45 UTC).** The owner published `main` with U8 and deployed it (decision Q90).
What U8-H left open was then measured, read-only: the charges of a request, by the product's page statement with the
reads that follow it, stay within 262,144 bytes on all 120 sample pages of the four searches of the table above (the
largest 181,428 bytes; 36 of them would exceed the old 65,536), and the reads of the stored pieces that follow the
page statement are key lookups of under a millisecond together. Three searches of the search view from the owner's
browser were then answered by the service, in 1.5, 2.2 and 2.1 s by its operation record. The page statement took 2.1
to 4.1 s over that night's runs, so the 2.2 s of the two refused requests lie inside its spread and nothing is left
to explain. One setting of the coordinator's measuring scripts was not the deployed release's: they set
`hnsw.ef_search` to 200, as the tree they were extracted from, and the deployed release sets 1000 since another
campaign's change in `shared/retrieval`; the coordinator had compared one directory of the two trees and not every
input of the service. Repeated with 1000, the page statement and the sample pages are the same within the spread
(2.9 and 3.0 s; the largest of 30 pages 128,822 bytes).

**The MCP search finds a session's first pieces in two steps (U9, 2026-12-06).** After U7 the search for a very
frequent word was answered, in 9 to 19 s of the 30 s deadline, and its time grew with the archive. The owner asked for
a measured proposal on durable headroom (decision Q84) and chose from it (decision Q89): build the two-step statement
now, which needs no stored data, and prototype two further designs before anything is stored on production. The
coordinator's brief fixed the requirements before any code (the same answers at every value of the numbers; one read
of the lists; the count of R74 kept exact; four kinds of work the statement must not do). An independent reader
blocked the unit once, on a setting only a test can give, and passed its correction
(`…/campaign/review-u9/REVIEW-1.md`, `CHECK-2-result.md`). Its tests were run against a list of deliberate faults that
was fixed before its code existed, twice: before the correction (a positive control and 23 entries) and after it (the
same with two entries remapped, one adjusted and three added for the corrected pick: 26). No fault survived either
run. In the second, 20 were noticed by a compared answer, 4 by a plan or count assertion alone, as foreseen for work
that changes no answer, and 2 by the assertions on the numbers themselves; four entries could only be realized as the
nearest change to the code as built. The texts below are the coordinator's and were not reviewed.

| Item | Change | Where | Source |
|---|---|---|---|
| U9-A | The form as built: `matched` (one scan of the lists' index, one join with the corpus, rows untested), `whole`, `many`, `win`, `head`, `unfinished`, `rest`, `picked`; the window a literal of the text. The author's departures from the brief's sketch, accepted: after `matched` nothing joins (the planner estimates a few rows where millions match, so a join's method would be chosen blind); `whole` is a relation of its own, made only where a branch reads it; `win` and `rest` are not materialized; the compatible profiles of hybrid are selected once a statement | R79 | the author's report; review 1, answers 1 to 5 and 8 |
| U9-B | The count of R74 stays exact. The coordinator's proposal to the owner had said that the test "at most 200,000 matching pieces of this reader" would move before the visibility test and become an upper bound, so that a few answers could differ; the brief asked for the exact count by three ways instead, and for the most frequent words no row is tested for it. No answer changes and `CONTRACT.md` is untouched. The owner was told | R79, R74 | the brief; decision Q89 |
| U9-C | Review 1 blocked on one input. The pick asked whether a numbered row of step 2 had one of the places its session had left, of a set of K minus the session's rows in `head` for every unfinished session; with a K that only a test gives (`LexicalRanking(0,Int.MaxValue,-1,1)`) the set would have K places for every such session and, by the reviewer's reading (not run), could not be built, where the statement before the unit answers. Corrected by removing the set: `head` and `rest` are numbered together and the first K kept. A plan case with 100,000 pieces a session failed first on the uncorrected tree (a node returned 499,997 rows against a bound of 25); answer cases with the largest K ran on the corrected tree only | R79 | review 1; `…/campaign/rulings/U9-CORRECTIONS-1.md`; check 2 |
| U9-D | The case that holds "the set is hashed" pins both memory settings (64 MB and 4 MB of `work_mem`, `hash_mem_multiplier` 2). One commit of the coordinator's after the review, three lines of wording: a comment and a clue had called 64 MB "the service's" `work_mem`; it is one deployment's setting for the service's role (the coordinator's own wording in the corrections) | R79 | corrections 1, item 2; the landing |
| U9-E | Recorded, not corrected: `matched` joins every matching row with the reader's sessions, which `own` and the exact count need, and is read three times (the count, step 1, step 2); a cheaper exact form may exist (the matching rows grouped by session and generation before the join) and was neither built nor measured. On production the read, the join and the count are 5.1 of 8.8 s for the most frequent word | R76, section 13 | review 1, answer 9; "Measured on production for U9" |
| U9-F | The on-demand check `test-ann-budget.sh` was not run for this unit. By its script (read, not run) its searches match 5,000 pieces, so they take R65's statements and the count, which are byte for byte those of the release before (the extraction at the unit's head against the one before it: `…/campaign/measure4/STATEMENTS.md`); the unit changes no semantic leg, budget or second pass of them | section 12 | the extraction; `chronicle/README.md` |
| U9-G | Known limits, not corrected: R76, "Since U9", and section 13 | R76, section 13 | the measurement |
| U9-H | Not verified by this unit: the request through the service after a deployment (before it, by the operation record: 15.3 s, 9.7 s and 6.5 s for `test`, `file` and `error` in lexical mode and 7.1 s for `error` in hybrid mode); a filter; a negation; a generic plan at production's size; a cold cache; concurrent searches | section 13 | `…/campaign/measure-run/RESULTS-mcp-whole-request-baseline-before-u9.md` |

**Measured on production for U9 (2026-12-06, 03:35 to 04:45 UTC).** Read-only, through the guarded wrapper, each new
statement planned without execution first. "Before": the statement for many matches of the deployed release. "U9":
the product's statement at the unit's head, extracted from the product's own calls by an agent without access to
production, twice: before the correction of U9-C and after it (`…/campaign/measure3`, `measure4`; results
`…/campaign/measure-run/RESULTS-u9-product-statements.md`). The reader owns all 13,099 sessions of the corpus.

*The same answers.* In one snapshot (one read-only transaction at repeatable read) the three statements, before the
unit, the unit before its correction and the corrected unit, pick the same pieces (their number, their sessions and
a digest of their ids). The counts are of the minute of each run; the archive is written to all the time.

| Text | The way `many` takes | Rows of the reader that match (of them own) | Picked pieces, of sessions |
|---|---|---|---|
| `test` | more own rows than 200,000: two steps | 4,588,844 | 97,811 of 12,533 |
| `file` | the same | 2.4 million | 97,584 of 12,670 |
| `error` | the same | 1,528,438 (1,380,240) | 93,379 of 12,337 |
| `subagent` | the same; the window finishes 1,727 of the corpus's 13,099 sessions | 484,177 | 38,971 of 12,753 |
| `rollout` | between: the pieces are counted, more than 200,000: two steps over the counted rows | 224,886 (166,681) | 25,232 of 5,220 |
| `proxy` | no more rows of both kinds than 200,000: every piece ranked | 199,896 (175,467) | 199,896 of 8,727 |
| `cursor` | the same | 173,982 | 173,982 of 6,916 |
| the phrase `error message` | the same | 72,008 (66,386) | 72,008 of 6,613 |
| `error`, hybrid mode | two steps | | 93,387 of 12,338 |

The whole page (the total and the 20 hits with their scores) of the statement before the unit and of the corrected
one in one snapshot: equal for `test`, `error`, `rollout` and `cursor`.

`many` (R79) can end in four ways, and these texts take three of them: more own rows than the number; no more rows
of both kinds than the number; the pieces counted and more than the number. The fourth, the pieces counted and at
most the number, needs a text whose matching rows exceed the number by fewer than those of them that are no visible
pieces. For `rollout` every matching row was a visible piece in that minute (`whole` returned as many rows as
`matched`), and no text tried reached the fourth way; `SearchManyMatchesTest` holds it. For `proxy` and `cursor` the
product itself sends R65's statement: the count of R74 is 199,896 and 173,984 for them, under 200,001. The statement
for many matches was run on them to take its second way, which the product takes for the phrase (the count of R74
stops at 200,001 lists that hold both words).

*Times*, plain execution (no `EXPLAIN`; the page reduced to a count and a digest), old and new in alternating rounds:
old first for every search, and new first as well for `test`, `file` and `error` in lexical mode with the corrected
statement. All runs of the unit before and after its correction are together (17 and 20 of the 37 pairs of the first
six rows; the two statements differ in one sort of 133,300 rows):

| Search | Before | U9 | Pairs in which U9 was the faster; U9 / before |
|---|---|---|---|
| lexical `test` | 11.7 to 16.4 s (8 runs) | 7.0 to 10.4 s (9 runs) | 8 of 8; 0.47 to 0.89, median 0.62 |
| lexical `file` | 7.7 to 13.2 s (8 runs) | 5.3 to 9.2 s (8 runs) | 7 of 7; 0.55 to 0.77, median 0.67 |
| lexical `error` | 6.1 to 9.0 s (9 runs) | 5.0 to 6.2 s (9 runs) | 9 of 9; 0.56 to 0.83, median 0.72 |
| lexical `subagent` | 2.7 to 4.2 s (6 runs) | 2.4 to 2.6 s (6 runs) | 6 of 6; 0.61 to 0.89, median 0.73 |
| hybrid `error` | 7.4 to 9.3 s (5 runs) | 5.3 to 5.6 s (5 runs) | 5 of 5; 0.60 to 0.75, median 0.66 |
| hybrid `test` | 15.2, 17.0 s | 10.0, 10.2 s | 2 of 2 |
| lexical `cursor` (every piece ranked; the product sends R65's statement for this word, see above) | 5.0 to 5.9 s (3 runs) | 2.7 to 4.6 s (3 runs) | 3 of 3; 0.47 to 0.92 |
| lexical `rollout` (the pieces counted) | 1.5 to 2.0 s (3 runs) | 1.5 to 1.6 s (3 runs) | 2 of 3: no difference outside the spread |
| the phrase `error message` | 4.5 to 4.6 s (3 runs) | 3.9 to 5.9 s (3 runs) | 2 of 3: no difference outside the spread |
| lexical `error` and `test` in a scope of three sessions | 1.4 to 3.2 s (4 runs) | 1.5 to 2.3 s (4 runs) | 2 of 4: no difference outside the spread |

*The corrected statement's plan for `test`* (`EXPLAIN ANALYZE`, 8.8 s): one scan of the lists' index; the read of
4,588,844 rows 2.3 s, with the join and the pass that counts 5.1 s; step 1 sorts 588,701 rows in memory (57.8 MB) and
tests 31,806 rows of another generation; 1,562 sessions are unfinished; step 2 takes 37,207 of the later rows and
tests 2,984; the pick sorts 133,300 rows and keeps 97,836; `whole` is never executed; every membership is a hashed
subplan; the rows of `matched` take 0.3 GB of temporary files, where the statement before the unit wrote 0.6 GB (the
rows and their sort) and tested 483,000 rows of another generation.

Not run: a negation alone (it reads every list and cannot finish at this size, as before), a filter, two words that
are no phrase, a phrase that matches more pieces than the number. Four runs sent nothing: one was refused by the
wrapper's guard, and three ended at the wrapper's first read, whose message is not kept (the guard's refusal is the
likely cause). The earlier comparison of this section's kind (in the first proposal to the owner: 15.4 to 16.9 s
against 8.7 to 10.1 s for the most frequent word) was two runs of each form under `EXPLAIN ANALYZE`, with the
coordinator's own derivation of the statement, which did not count: it gave the same direction. Whether the
instrumentation adds to a statement's time there was not established, and the times above are without it.

Four sentences of this section were corrected on 2026-12-06 after an agent had read the coordinator's texts against
their sources: the first version said "in both orders" of every search, "four runs were refused by the guard", "the
set cannot be built" as if it had been run, and nothing of the fourth way of the count or of the two words that the
product answers with its other statement.

**The MCP search reads a reader's lists through an index of their place (U10, 2026-12-06 and 07).** After U9 the search
for a very frequent word still read the row of every matching piece, and its time grew with the archive (section 13).
The owner chose from the second proposal on durable headroom (decision Q93, option 3): build design C, an index on a
list's session and ordinal with the statements that read through it, then design D for the frequent words. A probe on a
local copy of production's size fixed design C's shape (probe 3: `…/campaign/durable-headroom/probe-3/REPORT.md`), and
the owner answered "Build C as described" (decision Q99): the index on an expression that no existing statement can use,
without planner statistics; the two-step statement through it for phrase-free texts above the number; texts with a
phrase keep unit U9's statement; the scoped statements through the index; the scope evaluated once; a floor of working
memory. The coordinator's brief fixed the requirements before any code (`…/campaign/unit-U10-place-index.md`, R-A to
R-I; R-A: no answer changes). Two rulings answered the author while he built (`…/campaign/rulings/U10-ruling-1.md`,
`U10-ruling-2.md`), and one correction round followed the review and the first runs on the copy (`U10-corrections-1.md`:
the gate R-J, the line R-K, hybrid's memory, and the items F.1 and F.2). An independent reader passed the unit with five
recorded findings and none that blocks, and passed the tree prepared for the landing in the one check after the round,
with one comment recorded (`…/campaign/review-u10/REVIEW-1.md`, `CHECK-2-result.md`). Another agent ran the unit's own
statements three times on the local copy ("Measured on the large local copy for U10" below). The unit's tests were run
against a list of deliberate faults that the coordinator had fixed before the code existed, on the unit's first tree
and again on the tree of the reader's check (U10-O). No requirement was renumbered: R22 is amended and R80 to R88 are
new. The texts of this unit, here and in the operations text, were written by an agent from the sources named, on the
coordinator's brief, and had not been reviewed when they were committed. The coordinator read them afterwards against
the code and the reports and added, in a commit of its own: the next paragraph, the second run in U10-O, U10-R, the
last paragraph of "Measured on production for U10", and one sentence of the operations text on an `ANALYZE` beside the
operator's build.

*The tree that lands is not the tree the reader checked.* The reader's check and the second run of deliberate faults saw
the first landing branch (`751021ef1`); the first run had been made on the unit's first tree, before its correction
round. Minutes after the check another campaign landed on the main line and took the migration's number (U10-J), and the
branch was made again on 2026-12-07: thirteen of its commits picked onto the newer main line, three small conflicts
resolved with both sides kept (a test file, the start, the resource line), one commit that gives the migration the
number 042, the correction of U10-R, these texts, and one comment of the count (it said that a scope has no index on the
lists). No reader saw that tree. The coordinator read the resolutions and the renumbering, and compared the unit's added
and removed lines on both branches: 1,633 of the first branch's 1,637 stand unchanged among the 1,635 of the picks, and
the others are the pinned ledger's line, which the main line had changed already, and the resource line, which holds the
other campaign's entry beside the unit's. One run of all the backend's suites passed on the picked tree (273 suites,
3,174 cases), and the repository's verification is run on the tree that lands, as for every unit
(`…/campaign/landing/u10/PREP-REPORT-2.md`, `resolution-2.diff`, `range-diff-2.txt`).

| Item | Change | Where | Source |
|---|---|---|---|
| U10-A | Design C as built: one index, `ch_search_words_place` on `(uuid_send(session_id), ordinal)`, on an expression that no statement of an earlier release can use and without planner statistics; the two-step statement through it for a text without a phrase above the number; a text with a phrase keeps U9's statement; under a scope the statement for many matches reads the scope's lists through it; the scope of the scoped statement for few matches is evaluated once; a floor of working memory. No answer of any read changes; `CONTRACT.md`, the tool descriptions and the API model are untouched. The author's departures from the brief's notes, accepted: for a text without a phrase the fence asks the query itself, so that a negated word is answered by the index; the phrase's test and hybrid's profile test stand inside the fence, which returns no list; `win` and `rest` are materialized; the hook that withholds the forms is a value of `LexicalRanking`, since the plugin is not the unit's to edit | R22, R80 to R82, R85 | decisions Q93 (option 3) and Q99; the brief; probe 3; the author's report |
| U10-B | The gate after step 1 (R-J of the correction round): the second step through the index is made for a dense text alone, any other reads every matching row once after step 1. As first built, texts with few matches below the window in most sessions were 1.23 to 1.68 times the request before on the copy. The owner, decision Q103: "Go on with the gate: dense texts as built, the others about 1.2 times today's." Measured after it: 1.13 to 1.22 | R83 | the first and the second run on the copy; `U10-corrections-1.md`, section B; decision Q103 |
| U10-C | A separate statement that asks the density before the product chooses was measured and rejected by the coordinator: it builds both bitmaps a further time, and by arithmetic on the measured medians leaves only the densest word, also under either filter, and three frequent words faster than before. The gate inside the statement knows the density after step 1 at no further read | R83 | `…/campaign/u10-large-copy/density/REPORT.md`; `…/campaign/review-u10/LARGE-COPY-RESULT-2.md` |
| U10-D | The line before step 1 (R-K): a corpus whose sessions times the window are no more than the pieces ranked whole makes no step through the index. Found by the second run on the copy, which the first run and the coordinator's ruling had both missed: a dense text under a filter that leaves few sessions paid both steps and the read, 1.19 to 1.44. The owner, decision Q104: "Go on as described: skip both steps for at most 3,125 conversations; the band above it stays at 1.2 to 1.44 for dense texts." | R84, section 13 | the second run, section 6; `U10-corrections-1.md`, section B2; the third run; decision Q104 |
| U10-E | The stricter rule (step 2 only when step 1 alone proved the count) was measured, by arithmetic on step 1 timed alone, and not taken: the worst case falls from 1.44 to about 1.23, and four texts that are even or faster as built go to 1.18 to 1.22. The coordinator's choice; decision Q104 confirms it | R84 | `…/campaign/u10-large-copy/round-2/gate-n/REPORT.md`; `U10-corrections-1.md`, section B2 |
| U10-F | The coordinator's choice under decision Q75: the floor of working memory is set for a lexical search alone, because in hybrid the same setting sizes the vector scan, another campaign's budget; a hybrid search takes a form through the index only where its session has at least the floor's memory, and is sent U9's statement otherwise. The first half is ruling 1; the second was added in the correction round after the reviewer's finding R2 and the first run on the copy (under 16 MB the hybrid form took 25.9 s where the statement before took 3.7 s, and did not end within 60 s for two more frequent words): without it a role with less memory would have got a `deadline` where the release before answered | R87 | ruling 1, section 3; review 1, R2; `U10-corrections-1.md`, section C; the first run, section 5 |
| U10-G | The coordinator's choice under decision Q75: the scoped statement for few matches is corrected without going through the new index. The rows are reached through the word index alone and tested against a hashed set of the scope's sessions. Through the index of the place its worst plan, the word tested on every list of the scope's sessions, would cost more than this statement can ever cost without it. The form must not depend on the planner seeing the scope's value (a generic plan) | R86 | the brief, R-F; ruling 1, sections 4 and 5; `…/campaign/measure-scope/RESULTS.md` |
| U10-H | The coordinator's choice under decision Q75: a fence's rows meet `corpus` in a full join of which the pairs are kept, the author's proposal, accepted with three conditions (the answer never depends on it; a plan case holds it under a filter of few estimated sessions; its cost is known). The comment that said which side is hashed was corrected in the round to what the copy showed: `corpus` in 124 of 124 joins, at most 1,174 kB; the fence as the hashed side, about 100 bytes a row, is what a table of the author's showed | R81 | ruling 2, section 3; the first run, section 2; `U10-corrections-1.md`, D.1 |
| U10-I | The coordinator's rulings on the choice of the statement: a text without an indexable part keeps U9's statement at every scope (reading a scope's lists through the index alone would be a new ability); the count's statement gains a second column, and its first column, its limit and its plan stay; the hook that withholds the forms switches that one choice and is reachable neither from the configuration nor from a request | R82 | ruling 1, sections 2 and 3 |
| U10-J | The coordinator's choices under decision Q75. The migration's number: 041 as built, the next free number at the unit's base, and 042 as landed, because another campaign's migration 041 (`041_model_readings.sql`) landed on `main` on 2026-12-06 while the unit was reviewed; the brief, the rulings, the reports and the commits of the author's branch say 041 of this migration. The native image's resource line: the start reads its migration files as resources, and the native executable holds those that `native-image.properties` names; the file is outside the brief's list, the one entry was accepted, and `NativeResourcesTest` had failed without it | R80 | the author's report; `…/campaign/landing/u10/PREP-REPORT.md`, `PREP-TASK-2.md` |
| U10-K | Five assertions of earlier cases whose expected value the unit changes by its purpose were edited, each minimally, in a commit that holds nothing else (line numbers of the unit's base `b92ed2132`). `SearchManyMatchesTest.scala:444`: under a scope the statement for few matches is the kept text with the scope clause replaced, and both return the same rows. `:451`, `:477`: a text without a phrase above the number is sent the form through the index, a phrase and a text without an indexable part beside it the statement as it was. `SearchWordsMigrationTest.scala:180`: the script of 036 builds what a start builds apart from the index of a list's place, named by its definition. `:642`: the schema after the down-script of 036 is the one before, minus what 036 made, minus that index. In the correction round one case of the unit's own, the fixed fixture of the count, was changed twice, as the rulings expect | tests of R80 to R88 | rulings 1 and 2; the author's reports |
| U10-L | The landing's one commit for another campaign's case: `SharedTokensMigrationTest`, "the ledger after a start", pins the whole of `ch_schema_migrations`, and a start now writes the unit's row. The landing adds the row to the expected list, as `42cef846f` did for migration 40; without it the case was seen to fail on the picked tree (30 cases, 1 failed, the one number the whole difference). On the first landing branch that was row 41; on the main line as it stood when the landing was made again (2026-12-07) the row is 42 | R80 | `…/campaign/landing/u10/PREP-REPORT.md`, section 3; `PREP-TASK-2.md` |
| U10-M | Review 1 passed the unit's first tree with five recorded findings. R1 (an `ANALYZE` in flight at a start): left for these texts, as R80's last item, section 13 and a sentence of the operations text. R2 (hybrid without the memory): corrected in the round (U10-F); the reviewer had not blocked because ruling 1 had decided it, and the coordinator read it as a refusal where the base answers. R3 (two more cases of more work: a text rare inside a large scope; rows of other generations tested by the steps and again by `whole`): recorded (U10-P). R4 (that hybrid met each way of the count was not asserted): corrected in the round, asserted for each mode. R5 (only the inner join had been run as a fault against the plan cases): recorded; the run of deliberate faults answers it (U10-O) | R80, R85, R87 | `…/campaign/review-u10/REVIEW-1.md` with the coordinator's reading |
| U10-N | The reviewer's one check after the round passed the tree prepared for the landing; the reviewer ran nothing. Recorded, not corrected: the comment of one first-round case (`SearchManyMatchesTest.scala:1561-1566` of that tree) describes steps that its iteration with a window of 1 no longer makes, since 7 sessions times 1 are under the line of R84; there it holds the answer only, and the wide window still reaches the steps. Inferred by the reviewer and put into the operations text: the build script of 036 run again beside a start that builds or corrects the index would have PostgreSQL end one of the two | R84; the operations text | `…/campaign/review-u10/CHECK-2-result.md` |
| U10-O | The run of deliberate faults on the unit's first tree, the coordinator's list: a control and 44 faults, 45 entries: 26 noticed by a compared answer (the control and 25 faults), 11 by a plan or count assertion alone, 5 only by a comparison of a text, 3 survived. Each entry is counted by its main form (six entries also had a second form, which is not counted); for two entries the fault as listed could not be applied and its nearest applicable form was run. The three survivors: hybrid's profile test missing on step 2's rows, for which a case was added (F.1: no case had, in a session that step 1 does not finish, a matching row from the window on of a profile that is not compatible; the new fixed case and three generated ones failed with the test taken out, tried once and restored); one that changes no answer as the statement is built (recorded); one on the order of two steps inside the start (recorded). The run also showed an assertion of the unit that failed at random, in 2 of 44 runs of the suite (F.2): a plan case compares the rows the word index's scan returned with the fixture's 8,760 lists and obtained 9,428 and 9,381. The cause, reproduced by the author outside the suite on PostgreSQL 18.7: the index takes new entries into a pending list, and a scan that read an entry there and meets it again in the index, moved there by a flush meanwhile, counts it twice (9,000 rows for 8,760 lists in 26 of 30 rounds with a flush during the scans, never without); that the suite's flusher was an autovacuum worker is inferred. Corrected at the fixtures, no assertion touched: three fixtures (this unit's, U9's and U7's) flush the list and assert that a second flush finds nothing. No plan case took another plan afterwards. *The second run, on the first landing branch* (2026-12-06 23:38 to 2026-12-07 02:10 UTC; the list with 18 entries added for the correction round: a control and 62 faults, 63 entries, in three agents' shares): 31 noticed by a compared answer, 6 by which statement a search was sent, 22 by a plan or count assertion alone, 1 only by a refusal's text, 3 survived. The survivors: the two recorded ones of the first run (the one that changes no answer; the order of two steps inside the start), and a read of the session's memory sent for a lexical search as well, which changes no answer and no statement that is sent, while its form that does is noticed. The first run's third survivor, hybrid's profile test on step 2's rows, is noticed by answers. The control, the first step made empty, is noticed by plan and count assertions alone and by no answer: with the gate an empty first step makes the text not dense, and the answer comes from the read of every matching row; the faults of single steps stand for the answers there. The assertion that had failed at random failed in none of the 67 runs of the suite | tests of R80 to R88 | `U10-corrections-1.md`, section F; the author's report of the round; the coordinator (the second run: its report is with the campaign's fault lists, which no author is shown) |
| U10-P | Recorded, not corrected: where the forms do more work than U9's statement. A dense text over the line that the two steps do not decide: both steps, then every matching row, and the rows of another generation that the steps tested are tested again by `whole`. A text that is not dense: step 1 before the read. A search that takes a step through the index builds the word's bitmap twice, and three times when a dense text is not decided. A text that is rare inside a large scope. Every publication writes one more index entry a list (no cost outside the spread in probe 3) | R81, R83 to R85, section 13 | the author's report, (a); review 1, R3; the author's report of the round |
| U10-Q | Not verified by this unit: section 13's list for it. Above all: no statement of the unit has run on production, where the index does not exist yet; the operator's two commands precede the first deployment of the release | section 13 | the reports of the three runs; `…/campaign/landing/u10/PREP-REPORT.md` |
| U10-R | A case of unit U3, corrected at its fixture; it lands with this unit (the coordinator's addition). `ArchiveIndexTest`, "specified: Hybrid membership by a word of a published piece is unbounded beyond ANN1000", ran past its 30 s bound in two full runs of the backend's suites on 2026-12-06 (34.8 s and 36.7 s; about 1.2 s alone), one of them the first landing branch's. An agent found a cause and reproduced it with a transaction held open: an autovacuum pass that reads `ch_sources` and `ch_revision_info` while the fixture's seeding transaction is open records each as holding no row; the planner then expects one row from each and joins the suite's 1,105 heads by nested loops, seconds a statement, until the next pass a minute later. That the two runs were in that state is inferred: their clusters are gone, and they lasted about 35 s where the reproductions lasted 60 s and more. The fixture now runs `ANALYZE` after its seeding has committed (five lines; no assertion, no bound and no product code changed): a record made after the commit is the last one. Not corrected: other suites that fill their tables in one transaction and search at once have the same exposure, and switching autovacuum off in the shared test script would change every suite's statistics. Inferred, not tested: a table that a migration fills in one transaction is in the fixture's position on production until the first pass after its commit; production's lists were filled batch by batch | `ArchiveIndexTest.scala`, `seed` | `…/campaign/archive-index-timeout/REPORT.md` |

**Measured on the large local copy for U10 (2026-12-06, 18:47 to 22:28 UTC).** *What the copy is.* Probe 3's local
PostgreSQL 18.7 cluster: the product's schema with synthetic rows modelled on production's sizes, 6.18 million lists of
12,746 sessions that one reader owns, with marker words in 4.5 million lists (A, the densest), 1.5 million (B) and
0.47 million (C), production's planner settings as the campaign had read them and 64 MB of `work_mem` for the role.
*What it is not:* production's lists (its word index is 1.40 times production's bytes a row, and 615 lexemes stand in
more than 200,000 lists where production has about 850), other readers or groups, a cold cache, or searches beside each
other; it has vectors for 40 sessions, so a hybrid statement shows there its part over the lists and nothing else; the
host was shared and loaded. Every time below is the copy's and none is production's. The local database was removed
after the third run.

*How.* An agent without access to production extracted, at each tree, the statements the product sends from the
product's own calls, and ran each search in one read-only transaction at repeatable read as the unit sends it and with
the forms withheld, which is the statement of the release before, byte for byte the probe's extraction of it; "before"
below is that side. *Three runs:* from 18:47 to 19:58 UTC on the unit's first tree, `12992813e`; from 20:56 to 21:35 UTC
on `41d8e1bb3`, with the gate of R83 and hybrid's rule of R87; from 22:11 to 22:28 UTC on `928093b9e`, with the line of
R84, stopped early by the campaign's rule on the host's free disk with one round of times complete and the second in
part. The ids are the author's branch's; the unit's two later commits change a test file alone, and the landing
renumbers the migration and changes no statement.

*The same rows.* The page, the picked rows and the score of every ranked session were equal in 101 of 101 cases of the
first run (each class of text, both filters, five scopes, hybrid with both passes), in 44 of 44 of the second (the gate
both ways and both answers of the count, in each mode) and in 16 of 16 of the third (a corpus under and over the line).
Rows under a forced generic plan were not compared. In hybrid the page is weak evidence, since 40 sessions have vectors;
the picked rows are compared before that join.

*The plans* (one `EXPLAIN ANALYZE` a case). First run: in 77 executed plans of the forms through the index each of 124
steps is one intersection of the two indexes, and in none are the words a filter on rows of the index of the place
alone; each of the 124 joins with `corpus` is a hash full join with `corpus` as the hashed side (at most 1,174 kB, one
batch), also where a fence returned 584,537 rows and where `corpus` was estimated at 9 sessions for 5,731; `matched` was
not executed in 38 of 38 cases that the steps decided; the 54 executed plans of statements the unit does not change, and
the count's, never use the index; 14 plans of the forms under a forced generic plan show the same. Second run: for a
text that is not dense, in 12 of 12 plans step 2 is never executed, the word index is asked twice, and from `matched` on
the executed nodes and their rows are those of the plan before. Third run: the 12 plans of R84.

*Times of the whole request* (the count and the page statement, in lexical mode with the statement that sets the memory
before them; wall clock, no `EXPLAIN`; medians of four rounds, in two of which the unit ran first; the second run; ms):

| Text on the copy | The gate, the two steps | Before | U10 | U10 : before (range of the four rounds) | The first run, before the gate |
|---|---|---|---|---|---|
| A, the densest word | dense, decided | 7,526 | 4,789 | 0.64 (0.61 to 0.66) | 0.64 |
| three frequent words | dense, decided | 7,953 | 5,306 | 0.67 (0.66 to 0.69) | 0.73 |
| B | dense, decided | 4,507 | 4,287 | 0.95 (0.92 to 1.00) | 0.92 |
| two words, A and B | dense, decided | 4,095 | 4,373 | 1.07 (1.06 to 1.10) | 1.02 |
| A under a `project` filter that leaves 5,731 sessions | dense, decided | 4,799 | 2,879 | 0.60 (0.57 to 0.70) | 0.60 |
| A in hybrid mode | dense, decided | 8,539 | 5,495 | 0.64 (0.61 to 0.71) | 0.59, the page statement alone |
| C | not dense | 2,216 | 2,694 | 1.22 (1.07 to 1.26) | 1.23 |
| a word in 201,455 lists | not dense | 1,713 | 1,965 | 1.15 (1.10 to 1.16) | 1.68 |
| C under the `project` filter | not dense | 1,529 | 1,798 | 1.18 (1.15 to 1.22) | 1.51 |
| C in hybrid mode | not dense | 2,551 | 2,953 | 1.16 (1.11 to 1.20) | 1.28, the page statement alone |
| A under a time filter that leaves 3,549 sessions | dense, not decided | 3,892 | 4,704 | 1.21 (1.18 to 1.24) | not run |
| B under that filter | dense, not decided | 2,258 | 3,251 | 1.44 (1.34 to 1.44) | not run |
| three frequent words under that filter | dense, not decided | 4,746 | 6,146 | 1.29 (1.26 to 1.32) | not run |

*What the gate changed:* the eight cases of a text that is not dense are at 1.13 to 1.22 where the six of them that the
first run timed as whole requests were at 1.23 to 1.68; the dense texts that the steps decide stayed inside their first
ranges but two, which moved in opposite directions (two words 1.02 to 1.07, three words 0.73 to 0.67) with plans that do
the first run's work and the gate's count. *What the line changed:* under a filter that leaves at most 3,125 sessions
the plan is the one before with the count of the corpus added (R84); the densest word under 520 sessions, 1.19 before
the line, has two rounds after it, 1.27 and 1.01. *The band that stays:* the last three rows of the table, on one
filter; in the third run they have one round each (1.12, 1.49, 1.24). *What rests on one or two rounds:* every time of
the third run (under the line 0.88 to 1.08 for B, C and three words, and 1.27 then 1.01 and 1.09 for A; over it A and C
stayed inside the second run's ranges, and B and the word in 201,455 lists had one of their two rounds just outside),
and every figure of a plan.

*Under a scope* (the first run; the page statement alone, medians of four rounds): the statement for many matches took
0.06 to 0.68 of the one before in 15 cases (A, C and a phrase under five scopes of 3 to 1,000 sessions; A under 1,000:
1,374 against 2,493 ms), faster in every round of each; the scoped statement for few matches 15.0 against 1,662 ms for a
word in 3,010 lists under 1,000 sessions. *Memory* (single runs under `EXPLAIN ANALYZE`): a lexical search in a session
of 4 MB runs as with 64 MB when the product's statement that sets the memory is sent first, and was cancelled at 60 s
for A and for C without it; a hybrid search through the index under 16 MB is R87's figures, and since the correction
round it is sent the statement before there, byte for byte. *Against the decision's text:* decision Q99's text gave the
probe's series with the largest gain for the densest word, 12.8 against 5.2 s; the four rounds of the first run have
8.25 against 5.08 s for the page statement alone. Why the time of the statement before differs between the series is not
established.

Not run on the copy: the archive's search; other readers; a cold cache; a larger archive or other statistics; hybrid's
semantic leg at size; filters other than `project` and the time filter; a scope given by producer session ids; more than
four words. Reports: `…/campaign/u10-large-copy/REPORT.md`, `density/REPORT.md`, `round-2/REPORT.md`,
`round-2/gate-n/REPORT.md`, `round-3/REPORT.md`, and the agent's messages with the coordinator's readings in
`…/campaign/review-u10/LARGE-COPY-RESULT-1.md` to `-4.md`.

**Measured on production for U10 (2026-12-06, 16:42 to 16:48 UTC).** Only the defect of R86, before the unit was built.
Nothing of the unit's statements has run on production: the index does not exist there. Read-only, through the guarded
wrapper, planned without execution first: the scoped statement for few matches of the deployed release, as the probe
extracted it at the deployed commit, in two forms that differ in the type of the scope's parameter alone: as the
product's driver declares it (a string, cast again for every row), and as `uuid[]`, with which nothing is cast a row.
The scope is the first n published sessions in a fixed pseudo-random order; `work_mem` 64 MB, as the service's role has
it. The plan is the one the probe saw on its copy: the scope is a filter on every row the word index returns, evaluated
before the visibility subplan.

| Word (rows the word index returns) | Scope | As the product sends it | Without a cast a row | No scope |
|---|---|---|---|---|
| `tsvector` (3,311) | 1,000 sessions | 1,500 ms under `EXPLAIN ANALYZE`, of them the heap scan with its filter 1,499 ms; plain, three alternating rounds: 1,486, 1,493, 1,504 ms | 59 ms; plain: 70, 59, 58 ms | 196 ms |
| `tsvector` | 300 | 431 ms | | |
| `tsvector` | 30 | 55 ms | | |
| `tsvector` | 3 | 42 ms | | |
| `virtiofs` (9,603) | 1,000 | 4,322 ms, of them the heap scan 4,319 ms | 108 ms | 422 ms |

0.45 ms for every row the word index returns under a scope of 1,000 ids, 0.13 ms under 300; the copy gave 0.55 ms. The
page is the same in all six plain runs. By arithmetic, not run: at the statement's bound of 200,000 rows a scope of
1,000 ids costs 90 s, one of 300 ids 26 s, and the 30 s deadline is passed where rows times ids exceed about 67 million.
Not measured: the request through the service, hybrid mode, a scope given by producer session ids, concurrent load, and
the corrected statement; every figure outside the three rounds is one run. The clause is as old as the scoped search
(commit `2b6a69473` of 2026-12-02, another campaign's), so the cost a row is no regression of this campaign's units
(`…/campaign/measure-scope/RESULTS.md`).

*Through the service, before the unit (2026-12-07, 01:01 to 01:09 UTC; the coordinator's addition).* Fifteen real MCP
searches against the deployed release (the build of `3ff457ff8`), one at a time, in lexical mode, under a scope of 74
producer session ids that 76 archived sessions carry, 63 of them published; the page asked lies beyond every result, so
that an answer is its total alone. The times are the service's own, from its record of operations of a second or more.
The scoped statement for few matches: 1,373 ms, no line in the record (so under 1,000 ms) and 1,102 ms for a word in
35,603 lists; 3,150, 2,194 and 2,296 ms for one in 91,618; 3,903, 3,080 and 3,118 ms for one in 134,202. By the
arithmetic above the cast alone costs 1.0, 2.6 and 3.8 s for 63 sessions and 1.2, 3.1 and 4.6 s for 76; how many the
service binds was not read. The scoped statement for many matches, whose scope stands on the sessions and not on every
list row: 4,997, 3,432 and 4,247 ms, and 3,679, 3,430 and 2,699 ms, for two words in far more than 200,000 lists. The
record's lines were assigned to the requests by their order; the record as read does not name the client, so a search
of another session in those minutes is not excluded. The same requests are to be sent after the deployment
(`…/campaign/measure-scope/BASELINE-SERVICE.md`).
