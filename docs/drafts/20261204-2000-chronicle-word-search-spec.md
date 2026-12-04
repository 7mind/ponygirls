# Chronicle word search: specification (2026-12-04)

Status: specification of the campaign "Chronicle word search" (owner decision Q70). No production code and no test code
was written for it. Base: `main` at `bcf3ffee97015166169f94634a376da2dd00509b`.

The implementing units follow this document. Each requirement `R<n>` names the test or command that shows whether it
holds. Section 1 lists the choices that are the owner's; until he answers, the units build the recommended option, and
each choice says what changes under the other.

Labels: **[O]** observed in this unit's experiments (owned local PostgreSQL 18.7, evidence files named), **[C]** read in
the code on `main`, **[P]** a production fact of the campaign brief (not measured again), **[I]** inferred.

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

## 1. Open choices for the owner

Each is built as recommended unless the owner answers otherwise.

**O1. Stop words.** PostgreSQL's `english` configuration drops about 130 common words (`to`, `for`, `each`, `is`, `not`,
`the`) from the lists and from what is typed. Consequences **[O `E/04-forms.txt`]**: `for_each` finds nothing by
words; `to_string` and `is_valid` are matched as `string` and `valid` and so find more than asked.
- (a) *Recommended:* keep `english`, the configuration that the owner approved ("PostgreSQL's existing stemmer") and
  that the production figures were measured with.
- (b) The same stemmer without the stop list (a configuration `ch_words` of our own). Then `for_each` and `to_string`
  are matched exactly. Cost: lists 19 % larger (2,526 against 2,130 bytes a passage, `E/06-rate.txt`), and a phrase
  made of words that most passages hold reads the list of every such passage: `of the` rechecked 34,739 of 60,720
  local passages in 178 ms (`E/08-plan.txt`); at 5.8 million passages that is tens of seconds, a `deadline` failure
  for an input that (a) simply does not match by words.
- Under (b): the three functions of R12 name `ch_words` instead of `english`, R8's guard is dropped, the MCP search
  keeps `english` for what is typed (the shared ranking code names it).

**O2. How a word match is shown as evidence.** The API model has two kinds of evidence, `Literal` and `Semantic`.
- (a) *Recommended:* no model change. A word match is evidence of kind `Literal`: the published view, and the bytes of
  the typed words where they stand in the piece as typed, else the whole piece (section 9). The hint of a hit reads
  "Text match for …".
- (b) A third kind `Word` in the model (a new model version, codecs of the web UI and the CLI).

**O3. Whether the archive's word rule is the store's own.** Owner decision Q254 leaves "ranking and the lexical query
language" to each store and was applied to `SearchIndex`. The archive's text operands were on the fixed side so far
(the stored-fragment rule). Section 10 words the port so that the hybrid word rule is the store's own, as Q254 reads
when applied to the archive: PostgreSQL stems, ClickHouse's `words-v1` does not.
- (a) *Recommended:* store-defined, with the cut (`WordRule`) offered to every store as backend-neutral code.
- (b) The port fixes cut and stemming for every store. That needs a stemmer in the JVM, which the build does not have,
  and a change of `words-v1` in `shared/`, which this campaign must not assume.

**O4. Mixed-case terms in the MCP search.** Its query language has no grouping, so "the compound or its parts" cannot be
written for one term among others (`E/05-websearch.txt`: `a1 (b1 or c1)` is read as `a1 & b1 | c1`).
- (a) *Recommended:* a typed term is cut only at characters that are not letters or digits. `ArchiveIndex` then finds
  the compound in any case and not `PostgresArchiveIndex`; `archive index` finds both. Nothing that matches today is
  lost.
- (b) Expand each mixed-case term into both alternatives (the query doubles with each such term; a bound and a rule
  for queries beyond it are needed).

**O5. A text operand without a word** (`->`, `!=`) in hybrid mode.
- (a) *Recommended:* it has no lexical part and selects by its semantic window alone; `mode:lexical` finds it literally.
- (b) Refuse it as `invalid` in hybrid mode. (c) Search it by today's substring rule (unbounded again for such input).

**O6. When the old index goes.** The last unit (section 12, U5) drops `ch_search_fts` (3.3 GB) and stops writing the
old `document` columns. After it, no release older than the MCP unit's can serve. Recommended: land U5 only after the
owner has run the MCP unit's release in production.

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
Hindi word at each vowel sign. The letters and decimal digits of ASCII, Latin, Cyrillic, Greek and CJK are words under both. The
ClickHouse campaign's `words-v1` is not changed; the difference is reported to it (section 10).

**R1.** `WordRule.wordCharacter(codePoint: Int): Boolean` is as decided above.

**R2.** `WordRule.words(text: String): List[String]` is the longest runs of word characters of `TextFold.fold(text)`,
in order. Everything else separates words and is part of none. So `deploy/team-services/gateway_deploy.py` gives
`deploy team services gateway deploy py`; `sha256`, `k8s`, `e907de146`, `v2` are one word each (a change between
letters and digits does not cut); a combining mark that is not Alphabetic separates (`cafe` U+0301 `s` gives `cafe`,
`s`), as the fold does not normalize.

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

**R8. The stop-word guard** (only under O1 (a)). The parts of an operand are asked only when the store drops none of
them: typed `toString` asks for `tostring` alone, because the store would reduce `to string` to `string`
**[O `E/08-plan.txt`, part 2]**. The words of an operand are asked as the store reads them (`to_string` is asked as
`string`): what the user wrote is searched the way PostgreSQL searches any English text; what the rule inferred from
case must not widen it.

**R9. No word.** An operand with `words(operand)` empty has no lexical part in hybrid mode (O5). A field without a word
has an empty list and matches nothing. A word longer than 2,047 bytes is in no list and in no query: PostgreSQL ignores
it on both sides with a notice **[O `E/05-websearch.txt`, "words too long"]**; an archive operand has at most 512
bytes **[C `ExpressionSyntax.scala:37`]**.

*Tests.* `WordRuleTest` (pure, in `chronicle/scripts/fast-suites.txt`): the examples of R2 to R5 and R7's table as
fixed values of `words`, `parts` and `spaced`; a digest of `wordCharacter`, `isUpperCase` and `isLowerCase` over every
code point (as `TextFoldTest` pins the fold: another Unicode version in the JDK fails here); 143,519 word characters
**[O]**. R6 to R8 are properties of the store: `WordRulePostgresTest` (section 3).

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
not: in the `C` cluster only ASCII is classified (142,877 scalar values differ), and in the `C.UTF-8` cluster this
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

**R13. The parser adds no cut and loses no word.** For cut text (word characters and single spaces) `to_tsvector` gives
exactly one position a word, in order, and the same vector in both clusters. *Observed* (`E/03-parser.txt`): of the
12,532,693 cut texts, under a configuration without stop words every one has exactly as many positions as words and
its highest position is that number; under `english` (which drops stop words and keeps their positions) no position
lies beyond the number of words; and the digests of all vectors of both configurations are equal between the
cluster of locale `C` and the cluster of libc `C.UTF-8`. The parser asks the database's locale which characters are
letters, so this is a fact of this host's libc and of the suite's locale, not of every libc: R14 is the guard.

**R14. The probe.** One read-only statement gives a digest of the lists of every scalar value alone and between a small
and a capital letter. With the functions:

```sql
SELECT md5(string_agg(ch_word_list(chr(cp))::text || '|' || ch_word_list('a'||chr(cp)||'B')::text, ',' ORDER BY cp))
FROM generate_series(1,1114111) cp WHERE cp NOT BETWEEN 55296 AND 57343;
```

It is `67d02b745ee69cac686c8bf425812dfd` in both owned clusters (10 s; `E/10-objects-*.txt`; the same statement
without any function: `E/12-probe.sql`, `E/12-probe.txt`). The operator's script runs it first and stops when the
database gives another digest (R33). It is not run at a start: 10 s, for a property that changes only with the
database host's libc or locale.

**R15.** `ch_metadata_words(metadata, source)` lists the values of `ArchiveProjection.metadataValues` in its order: for
generated metadata the texts handed to `ch_word_list` are that list **[C `ArchiveProjection.scala:65-66`; the JSON
member names are an assumption of this document, the test settles them]**.

*Tests.* `WordRulePostgresTest` (PostgreSQL), written after `TextFoldPostgresTest`:
- "specified: PostgreSQL cuts every scalar value as the definition does": every scalar value but U+0000, alone and in
  the ten contexts of `E/WordRuleProto.java`, through `ch_words_plain` and `ch_words_cased`; no difference; the count
  of inputs asserted (R10, R11).
- "specified: PostgreSQL agrees with the definition on generated texts" (R10).
- "specified: a list has one position for each word and for each part, and a gap between the runs": generated cut
  texts; `ch_word_list` against `WordRule` (count of positions; first position of the second run is the first run's
  highest plus 1,025) (R12, R13).
- "specified: the probe of this database is the script's": the digest of R14 equals the constant in
  `chronicle/scripts/build-036-search-words.sql` (R14).
- "specified: a database of the production locale gives the same lists": the first three cases and the probe in a
  database of the case's own made with `CREATE DATABASE … TEMPLATE template0 LOCALE_PROVIDER libc LOCALE 'C.UTF-8'`
  (`OwnedDatabase` gives the pattern; if the suite's cluster refuses that locale the case fails, it does not skip)
  (R11, R13).
- "specified: the values of a head's metadata are the projection's": R15.
- the table of R7 and the examples of R8 and R9 as matches of `ch_word_list(stored) @@ <query of the operand>`, the
  query built by the production code of section 7.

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

**R16. Which parts of a passage go in:** text, summary and tags, as today's `document` **[C `PassageStorage.scala:251-253`]**.
The production figures of the brief include them, and the MCP search shares the list. Consequence, stated: a piece
whose summary holds the word matches although its own text does not (every piece of a passage carries the passage's
summary and tags); the evidence then is the whole piece (R59).

**R17. Gaps.** Between the words and the parts of a field, and between text, summary and tags, lie 1,024 empty
positions. No query can bridge them: an archive operand of at most 512 bytes asks for a distance of at most 255; an
MCP query of at most 2,048 characters for at most 1,023 (two words and 1,022 one-letter stop words between them need
2,047 characters); the distance across a gap is at least 1,025. The tags of a passage are one field: a phrase can run
from one tag into the next, as it can today.

**R18. Bounds of a vector.** A piece's text has at most 2,048 bytes, its summary at most 1,000 code points, its at most
16 tags at most 64 each **[C `ProblemPassages.scala:19-26`]**. A field of `n` characters has at most `n/2+1` words and
at most `n` parts, so the highest position is at most 1.5 · 4,087 + 3 + 5 · 1,024 = 11,254, below PostgreSQL's 16,383
**[O `E/04-forms.txt`: positions beyond 16,383 are set to 16,383; `E/10b-trigger.txt`: 7,191 at one bound case]**.
A lexeme keeps at most 255 positions in one vector **[O]**: in a passage that repeats one word more often, a phrase
through a later occurrence can be missed; the single word is found.

**R19. Size.** On 60,720 synthetic passages of the production averages (the repository's own text; text 1,446
characters, summary 385) **[O `E/06-rate.txt`]**: today's `document` has 101 lexemes and 1,730 stored bytes; the list
108 distinct lexemes and 2,130 stored bytes under `english` (1.23 times), 127 and 2,526 without stop words. The gaps between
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
(`ch_chunks.ordinal`, never null; a search row of a release before migration 028 has none). None of them ever changes
for a chunk **[C `PassageStorage.writeSearchRows`]**. They are repeated so that the lexical part reads one narrow row a
matching piece and never the search row.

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

**R21. Removed with the search row.** The foreign key removes a list when its search row goes. All three ways a search
row is deleted are covered **[C]**: a superseded range (`PassageStorage.retireRangeStep`), a retired generation
(`retireStep`, search rows or chunks), an abandoned staged generation (`deleteAbandonedStep`, through `ch_chunks`).
Held rows of earlier origins of a lineage keep their search rows and so their lists; the statements choose the
published pieces by `GenerationRows.piece`, as the semantic part does (R42).

**R22. No statistics of `words`, no index on `session_id`.** With statistics the planner estimates how many rows a word
matches and, for a word that most passages hold, reads the whole table and every vector: 282 to 333 ms for 60,720 rows
where the index needs 7 to 8 ms **[O `E/07-table.txt`, `E/08-plan.txt`]**; at 5.8 million rows that plan is a
`deadline`. Without statistics it has one fixed estimate and takes the index. An index on `session_id` would offer the
planner the other bad plan (every list of every session of the corpus); the MCP search's scope does not need it for a
lexical leg, which starts from the word index.

**R23. Cost of the foreign key** at insert: 3.2 s against 2.9 s for 60,720 rows **[O `E/07-table.txt`]**. Each insert
locks its search row `FOR KEY SHARE`: during the rebuild the 3.9 GB heap of `ch_search_chunks` is written once (row
headers); no row version and no index entry is made **[I]**.

**R24. The old `document` columns and `ch_search_fts`.** Until U5 they are written and kept as today: the previous
release and, until U4, the MCP search read them. U5 drops the index `ch_search_fts`, makes `ch_chunks.document` and
`ch_search_chunks.document` nullable and stops writing them. The columns themselves stay: dropping them frees no space
without rewriting 47 GB and 128 GB tables (section 13).

*Tests.* `SearchWordsStorageTest` (PostgreSQL):
- "specified: every search row has its word list, and it is the list of its stored chunk": after a root publication,
  an incremental publication and a resumed search-row phase, `ch_search_chunks` and `ch_search_words` have the same
  ids, and each row's columns and `words` equal the search row's, the chunk's ordinal and `ch_passage_words(value)`
  (R16, R20).
- "specified: a list goes with its search row": after `retire` of a replaced generation, of a superseded range and of
  an abandoned staged generation no list is without a search row (R21).
- "specified: the planner has no statistics of the lists": after `ANALYZE`, `pg_stats` has no row for
  `ch_search_words.words`; and "regression: a word in every passage is read through the index": 5,000 synthetic rows
  inserted by SQL, `EXPLAIN` of R41's part shows `Bitmap Index Scan on ch_search_words_fts` and no `Seq Scan on
  ch_search_words`, and the same rows in a copy of the table that has statistics show the `Seq Scan` (the reproduction;
  the unit sets the row count where the copy shows it) (R22).

## 6. The rebuild of existing passages and the upgrade path

Precedent **[C]**: `Database.candidateIndex` and `docs/operations.md`, "Upgrading to the epoch layout": the operator
builds beside the serving release; a start builds by itself only below a size bound and otherwise refuses with
`migration-required` and the operator's commands.

**Number.** `main` ends at migration 034; other branches already hold `035_shared_tokens.sql`
(`agent/chronicle-tokens-on-library` and branches that include it). This document writes 036. If 036 is taken on
`main` when U2 starts, U2 takes the next free number for the file, the ledger row and both scripts.

**R25. Migration `036_search_words.sql`** holds, each written to run again and to take no lock when its object exists
(the catalog is asked first, as migration 034 does): the five functions of R10 and R12, the table and its setting of
section 5 without the GIN index, the function and trigger of R20, the column and trigger of R53. It writes no ledger
row and builds no index.

**R26. The ledger row 36** means: every search row has its list, every head has its metadata lists, and
`ch_search_words_fts` exists and is valid. It is written by the operator's script after its final check (R35) or by a
start that did the work itself (R28).

**R27. The start** (`PostgresLifecycle.start`, first phase), in this order:
1. Row 36 present: the index `ch_search_words_fts` must be valid, else `migration-required` with the psql commands of
   R36 (as `requireCandidateIndex` treats an invalid index). Then the migration file.
2. Row 36 absent, and `ch_search_chunks` has at most `Database.startupWordRows` = 10,000 rows and `ch_sources` at most
   `Database.startupWordHeads` = 50,000 (each counted with `LIMIT` bound + 1): the migration file, then R28.
3. Otherwise `migration-required`: "ch_search_chunks has more than 10000 rows and the word lists of this release are
   not built; before starting this release run chronicle/scripts/build-036-search-words.sql (docs/operations.md,
   "Word lists")".

**R28. A small start fills by itself,** in the start's transaction: the lists of the search rows that have none
(`INSERT … SELECT … WHERE NOT EXISTS`, the expression of R20), the metadata lists of the heads that have none (R54),
`CREATE INDEX IF NOT EXISTS ch_search_words_fts`, the ledger row. 10,000 lists are about 9 to 12 s at the measured 0.9
to 1.2 ms a passage **[O `E/10b-trigger.txt`, `E/06-rate.txt`]**, 50,000 heads about 7 s at 0.14 ms **[O
`E/09-metadata.txt`]**, each one statement under the service's 30 s. A new database and every test database take this
branch with nothing to fill.

**R29. No catch-up.** From the moment the migration file has run (by the script or by a start) every new search row and
every new head has its lists by trigger, whichever release writes it. So nothing is "published in between": the start
never compares the two tables of a large archive.

**R30. The previous release beside the new objects** runs unchanged **[C]**: its inserts into `ch_search_chunks` and
`ch_revision_info` name their columns; its deletes cascade; it reads neither the table nor the column. It can be
started again after the new release without any script; the lists stay complete (R29).

**The operator's script** `chronicle/scripts/build-036-search-words.sql` (psql, autocommit, as the table's owner, with
`statement_timeout=0`; pure SQL and PL/pgSQL):

**R31.** It can run beside the serving release and be interrupted and run again at any point. It only inserts into
`ch_search_words`, updates the `words` of head rows of `ch_revision_info` that have none, and creates objects.

**R32. Steps.** (1) Preflight, read-only: server version 18, `unicode_version()` 16.0, counts of search rows, lists
and heads, the probe. (2) `\ir ../migrations/036_search_words.sql` under `lock_timeout` 5 s: the same file the start
runs, so there is one definition of every object. (3) The lists, in batches. (4) The heads' metadata lists (R54).
(5) The index. (6) The final check and the ledger row.

**R33. The probe decides.** The script holds the digest of R14 as a constant and stops before step 2 when the database
gives another one, printing both: the database's parser or tables differ from the tested ones, and the lists would
not be what the tests hold. What then: section 13.

**R34. Batches.** A `DO` block that commits after each batch: the next 2,000 search rows by `id` after the last one
(`WHERE s.id > last AND s.id < until AND NOT EXISTS(list) ORDER BY s.id LIMIT 2000`), inserted with the expression of
R20 and `ON CONFLICT DO NOTHING`. `-v from=… -v until=…` confine a run to a range of ids, so that several sessions
can share the work; without them it is all ids. A run that starts again skips what exists.

**R35. The end.** `CREATE INDEX CONCURRENTLY IF NOT EXISTS ch_search_words_fts …`; then the check: no search row
without a list, no head without metadata lists, the index valid. Only then `INSERT INTO ch_schema_migrations
VALUES(36) ON CONFLICT DO NOTHING`. A failed check prints the three counts and writes nothing.

**R36. An interrupted index build** leaves an invalid index: `DROP INDEX CONCURRENTLY ch_search_words_fts;` and the
script again. The start names these commands (R27).

**R37. One expression.** The script and the start run the same migration file, and the script's batches and the start's
fill call `ch_passage_words` and `ch_metadata_words`: there is no second expression to hold equal. The test compares
the outcomes.

**R38. Back-out.** Starting the previous release needs nothing (R30). `chronicle/scripts/down-036-search-words.sql`
(read-only preflight, then `mode=apply` with the confirmation it names, as the other down-scripts) removes the
objects when they are no longer wanted: the two triggers, the table, the column `ch_revision_info.words`, the seven
functions, ledger row 36. After U5 see R24.

**R39. Estimate for production [I from P and O].** Lists: 5.8 million passages at 0.9 to 1.2 ms each is 1.4 to 1.9
hours of one session's CPU on this (loaded) host; several sessions over ranges of ids divide it while cores are free.
Reading 5.8 million chunk values out of the 128 GB `ch_chunks` in id order is random reading; its time on production
was not measured. Index: 33 to 41 µs a row here, so 3 to 4 minutes serial. Disk: about 18 GB (R19), and write-ahead
log of the same order while it runs. Metadata lists: 12,094 heads, about 2 s, 9 MB.

*Tests.* `SearchWordsMigrationTest` (PostgreSQL, databases of its own through `OwnedDatabase`, the script run by
`psql` as `SharedSessionsMigrationTest` and `EpochDownScriptTest` run theirs):
- "specified: the script builds what a start builds": the same archive (published sessions, a lineage with held rows,
  an unpublished head) once started by this release below the bounds and once given the script before the start; both
  have the same lists, metadata lists, objects (`pg_get_functiondef`, columns, triggers, index) and ledger (R25 to
  R28, R32, R37).
- "specified: the script can be interrupted and run again, and beside inserts": a run confined to half the ids, search
  rows published in between, the script again; every search row has its list; row 36 only after the last run (R29,
  R31, R34, R35).
- "specified: a large archive refuses the start until the lists are built": the bounds injected as constructor
  parameters (as `startupCandidateIndexBytes` is), `migration-required` with the script's name; after the script the
  start succeeds. `TimingDefaultsTest`'s way of asserting a production default is used for the two bounds (R27).
- "specified: an invalid word index refuses the start": R27 (1), R36.
- "specified: the previous release's statements keep the lists complete": the statements of `writeSearchRows`,
  `retireRangeStep` and `ArchiveProjection.info` as the release before this campaign has them (their SQL repeated in
  the test) against a migrated database (R30).
- "specified: the down-script leaves the schema as it was before migration 036": R38.
`NativeResourcesTest` and `META-INF/native-image/chronicle/native-image.properties` take the new migration file as they
took 034.

## 7. The archive statement

`PostgresArchiveIndex.compile`, used by `browse` and `sourceSearch` **[C `ArchiveIndex.scala:313-388`]**.

**R40. Modes.** `mode:lexical`: unchanged, statement and result (the `g`, `e` and `l` parts, the fragment tables, the
literal positions). `mode:semantic`: unchanged. Hybrid (the default): the semantic part unchanged; the lexical part is
R41 to R45 and names neither `ch_archive_fragments` nor `ch_epoch_fragments`.

**R41. The query of an operand.** With `W = WordRule.words(operand).mkString(" ")` and `P =
WordRule.parts(operand).mkString(" ")`, bound as text:
- no word: no lexical part (R9);
- `P == W`: `Q = phraseto_tsquery('english', W)`;
- else `Q = CASE WHEN numnode(phraseto_tsquery('english', P)) = 2n-1 THEN phraseto_tsquery('english', W) ||
  phraseto_tsquery('english', P) ELSE phraseto_tsquery('english', W) END`, `n` the number of parts (R8: with no part
  dropped, `n` lexemes and `n-1` operators).

**R42. The pieces part,** for text operand `i`, with the corpus as today plus the head's metadata lists (`i.words AS
metadata_words`):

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
(version 3, no name) are refused `invalid` once after the upgrade, in every mode; column-ordered cursors are not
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

**R52. `ArchiveSearchPolicy.configureLexical`** is called as today (hybrid and lexical): at least 16 MB a plan node keeps
the bitmap of a frequent word exact.

*Tests.*
- `ArchiveWordSearchTest` (PostgreSQL): R7's table and R8's examples through `browse` in hybrid mode with a vector that
  selects nothing else (the corpus holds more than `candidatesPerLeg` pieces nearer to the operand's vector than the
  session under test; `SemanticLegBudgetTest` and `IndexedSearchTest` show how such a corpus is arranged; where a
  case needs no membership, the word part is observed by its evidence and by its 1/61 in the score) (R41 to R44);
  a staged, a replaced and a superseded piece are not found, a held piece of an earlier origin is (R42); an
  unpublished head is found by a word of its title and not by a word of its text, and by both in `mode:lexical` (R43,
  R51); `matchedView` of each (R45); an operand without a word (R9, R41).
- `ArchiveWordSearchTest`, "specified: the hybrid statement reads no fragment table": the text of
  `PostgresArchiveIndex.statement` for hybrid names no `ch_archive_fragments` and no `ch_epoch_fragments`, and for
  `mode:lexical` is the text of the release before (a stored copy of that text is not kept: the case builds the
  expected text from the present `LexicalCandidates` code paths, which do not change) (R40).
- `ArchiveRelevanceTest`: the present cases with the lexical term coming from words and metadata (R47);
  `ArchiveIndexContract`, "a relevance cursor names its rule": the PostgreSQL rule's name and the refusal of the
  unnamed cursor (R48).
- `SearchWordsStorageTest`'s plan case (R22) covers the plan of R42.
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

So every revision stored after the migration file ran has its lists, whichever release stored it (R29, R30).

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

**R59. The place.** `WordRule.place(text: String, operand: String): Option[TextFold.Occurrence]`, pure: the first place
in `text` where `words(operand)` or `parts(operand)` stand as adjacent `words(text)` or adjacent `parts(text)`,
compared as folded words without stemming; the span runs from the first byte of the code point whose fold holds the
first character of the first word to the last byte of the code point whose fold holds the last character of the last
word, in UTF-8 bytes of `text`; of several places the one that starts first, of those the longest. The evidence is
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
a hit lands on the span, as today.

*Tests.* `WordRuleTest`: `place` on fixed values (the typed forms of R7 in a path, a camel-case name and a sentence;
U+0130; a capital sigma; a stem-only match gives none). `ArchiveSearchTest` and `ArchiveLiteralWitnessTest`: hybrid
evidence of a word in a piece's text (the exact bytes), by stem (the piece), in a summary only (the piece), with a
semantic piece (order, no piece twice), metadata only (none); budget charges as for a semantic witness (R57 to R60).
`ArchiveIndexContract`: section 10.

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
4. "Each `ArchiveSourceMatch{view,span,kind,operand,summary}` …": after "… fails rather than returning an unrelated
   preview." add: "In Hybrid, `Literal` evidence is a word match: the published view and the bytes where the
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

`web/tests-browser/search-serp.mjs:197` asserts the second string and changes with it.

**For the ClickHouse campaign** (its files are not edited; this is a report to it). Under the new wording its
`ArchiveIndex` adapter implements for hybrid: the window as designed; the word part over the pieces by its own
`words-v1` (the text index over `words` that its design 5.3 already has for `SearchIndex`), and over the head's
metadata values by the same rule (their words computed in the adapter or stored); `mode:lexical` stays the port's
literal rule. So its question Q-C8 (the literal scan at an archive's size) no longer concerns the default mode, only
`mode:lexical` and Find. Whether Q254 covers this is O3: as worded it does ("ranking and the lexical query language
are backend-defined"), but it was decided for `SearchIndex` while the archive's operands were port-fixed, so the owner
is asked. Two differences of the stores to tell that campaign: PostgreSQL stems and cuts at case, `words-v1` does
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

So `gateway_deploy.py` becomes `"gateway deploy py"`, `-flake.lock terraform` becomes `-"flake lock" "terraform"`,
`statement_timeout OR lock_timeout` becomes `"statement timeout" or "lock timeout"`, and an item without a word
becomes `""`, which PostgreSQL drops as it drops a stop word. No case cut on this side (O4).

**R63. The syntax survives.** For a text whose runs are words of small ASCII letters and digits, `or`, dashes and
quotes in any arrangement, `websearch_to_tsquery('english', websearch(text))` equals `websearch_to_tsquery('english',
text)`. *Observed:* 0 of 138,868 generated texts differ (5,822 with OR, 25,070 with NOT, 3,679 with a phrase;
`E/11-rewrite.txt`). Precedence on PostgreSQL 18 **[O `E/05-websearch.txt`]**: AND binds tighter than `or` (`a1 b1 or
c1 d1` is `a1 & b1 | c1 & d1`); a leading `-` negates the next term or phrase, also across a space; there is no
grouping; `or` inside quotes is a stop word of the phrase.

**R64. What changes for a caller.** A term with punctuation is a phrase of its words instead of one token
(`gateway_deploy.py`, `flake.lock`, `kubectl-get-pods`), matched against lists that are cut the same way: a lexical
search finds the word in paths, file names, dotted names and URLs, where today it finds 4 of 746 and 3 of 1,051 such
conversations **[P]**. The parts of a camel-case name in a passage are found when typed as words. Scores change (a
list holds each word twice); scores are the store's (Q254). Spellings of `or` other than the word between spaces
(`or.`) are operands, not operators.

**R65. Statements.** Lexical mode reads `ch_search_words` alone (it has every column the authorization and the order
need). Hybrid: the nearest pieces as today, joined to their lists by id; the lexical leg takes its best
`candidatesPerLeg` pieces from `ch_search_words` (profile compatible, list matches, authorized, scope) and joins
`ch_search_chunks` for the vectors of those. The empty query lists the sessions with a piece, as today (every search
row has a list, R20). The scope's predicate stands on the list row's `session_id`.

**R66.** `PostgresSearch.searchLegacy` (the suites' oracle) computes `ch_passage_words(ch.value)` in its statement and
takes the same rewritten text, so that it stays the oracle of the same rule.

**R67.** The tool description of `search_sessions` (`Mcp.scala`, `queryField`) gets one sentence: "Each term and phrase
is cut into words at every character that is not a letter or a digit (gateway_deploy.py is the phrase gateway deploy
py); passages are indexed by the same cut and by the parts of camel-case names."

*Tests.* `WordRuleTest`: `websearch` on fixed values (R62). `WordRulePostgresTest`, "specified: the rewritten query
keeps the query's operators": the property of R63 over generated texts, and the precedence cases as fixed values.
`SearchRulesPostgresTest` and `IndexedSearchTest`: their lexical cases with the new rule; new cases "specified: a
lexical search finds a word inside a path, a file name and a camel-case name" and "regression: a term that matches
today still matches" (plain words, phrases, OR, minus, on the same published corpus through `search` before and after
the rewrite; the before side is today's statement kept in the test) (R64, R65). `SearchIndexContract`: unchanged
assertions must pass (they assert nothing a store defines). `McpSearchGuidanceTest`: R67.

## 12. The unit plan

Landing order U1, U2, then U3 and U4 in either order, U5 last. Each unit works in its own worktree from `main` as it
stands when it starts, commits on its own branch, pushes nothing, and ends with `scripts/verify chronicle` on its tip
(reported as the repository's `AGENTS.md` asks). The inner loop is `nix develop .#chronicle --command
chronicle/scripts/test.sh <part>`.

| Unit | Purpose | Supported inputs | Owns | Must not edit | Offers the next unit | Tests (kind) | Acceptance |
|---|---|---|---|---|---|---|---|
| U1 word rule | `WordRule`: `wordCharacter`, `words`, `spaced`, `parts`, `place`, `websearch` | this document, sections 2, 9 (R59), 11 (R62) | `server/src/main/scala/chronicle/WordRule.scala`; tests `WordRuleTest.scala`; one line in `scripts/fast-suites.txt` | every other file | the six functions with these signatures | `WordRuleTest` (pure) | `test.sh fast`; `scripts/verify chronicle` |
| U2 storage and rebuild | migration 036, the start, both scripts, the operations section | sections 3 to 6, 8 (R53, R54); U1 on `main` | `migrations/036_search_words.sql`; `PostgresLifecycle.scala` (start only), `Database.scala` (the two bounds); `native-image.properties` (the resource); `scripts/build-036-search-words.sql`, `scripts/down-036-search-words.sql`; `docs/operations.md` (new section "Word lists (migration 036)"); tests `WordRulePostgresTest`, `SearchWordsStorageTest`, `SearchWordsMigrationTest`; `NativeResourcesTest` | `ArchiveIndex.scala`, `Search.scala`, `PassageStorage.scala`, `ArchiveProjection.scala`, `CONTRACT.md`, the web | the table, the column, the functions, a database whose every search row and head has its lists | the three suites (PostgreSQL) | `test.sh backend`; the script run against an owned database by `SearchWordsMigrationTest`; `scripts/verify chronicle` |
| U3 archive default | hybrid by words, evidence, the port's wording, the web texts | sections 7, 9, 10; U1, U2 on `main` | `ArchiveIndex.scala`, `ArchiveSearch.scala`; `CONTRACT.md` items 1 to 6; `web/src/Search.tsx`, `Archive.tsx`, `ExpressionEditor.tsx` (the strings of section 10), `web/tests-browser/search-serp.mjs`; tests `ArchiveWordSearchTest` (new), `ArchiveIndexContract`, `MemorySearch`, `ArchiveIndexTest`, `ArchiveSearchTest`, `ArchiveRelevanceTest`, `ArchiveLiteralWitnessTest` | `Search.scala`, `Mcp.scala`, migrations, `shared/`, the API model | hybrid on the lists; the named ranking | as listed (PostgreSQL; contract on both stores; browser) | `test.sh backend web browser`; `scripts/verify chronicle` |
| U4 MCP search | the MCP search on the lists | section 11; U1, U2 on `main` | `Search.scala`, `Mcp.scala` (one description); `CONTRACT.md` item 7, `README.md` (one sentence); tests `SearchRulesPostgresTest`, `IndexedSearchTest`, `SearchIndexTest` (PostgreSQL cases), `McpSearchGuidanceTest`, `WordRulePostgresTest` (the R63 case) | `ArchiveIndex.scala`, `ArchiveSearch.scala`, the web, `shared/` | nothing reads `document` or `ch_search_fts` any more | as listed | `test.sh backend`; `scripts/verify chronicle` |
| U5 clean-up | R24 | U3, U4 on `main`; the owner's word (O6) | a migration of the next free number (drop `ch_search_fts`, the two columns nullable); `PassageStorage.scala` (`writePieces`, `writeSearchRows`: no `document`); `docs/operations.md` | everything else | — | `SearchWordsStorageTest` (no `document` written; the index gone); a start on a database of U4's release | `test.sh backend`; `scripts/verify chronicle` |

**Fixtures that insert rows by SQL [C, read, not run].** Several suites insert `ch_chunks` and `ch_search_chunks`
rows themselves, with a `document` whose words are not in the chunk's JSON (`IndexedSearchTest.scala:90`,
`IndexedSearchSnapshotTest.scala:71`, `VersionedSearchTest.scala:28`, `ArchiveIndexTest.scala:80`,
`GenerationLineageTest.scala:79` and `:362`; `TestPublications.scala:17` derives it from the chunk). From U2 on the
trigger gives each such search row the list of its chunk JSON; every one of these fixtures stores a complete chunk JSON,
so the trigger does not fail on them. From U3 (archive) and U4 (MCP) on, the words a search finds are those of the
JSON's `text`, `summary` and `tags`: the unit whose statement a fixture serves moves the fixture's words into the
JSON's `text` and owns that change. Positional inserts into `ch_revision_info` and `ch_search_chunks` keep working:
the new column is the last one and nullable, and the search table gets none.

**Parallel.** U3 and U4 share no source file except `CONTRACT.md` (different paragraphs) and `WordRulePostgresTest`
(U4 adds one case); they can run at the same time, and the second to land rebases. Inside U3 the web strings and the
browser test can be a second agent's work on the same branch; they land with the server change, never before it.
U1 is small enough to precede everything in one short session; U2 is the largest (three suites and two scripts).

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

- **Production.** No rebuild and no deployment; both need the owner's request. The production database's libc and
  whether its probe gives R14's digest are not known (a request to the coordinator). If the digest differs there, the
  lists of production would differ from the tested ones in the words that hold the code points its libc classifies
  otherwise; what to do then is a decision of its own.
- **Text outside the published pieces:** Context slices, conversations not indexed yet, text newer than the
  publication. Hybrid finds them by metadata only; `mode:lexical` finds them **[P: 0 to 15 % of the sampled lost
  conversations]**.
- **Parts of words** (`kube` for `kubectl`, a name ending in the word after one letter): not found by words, by design.
- **`mode:lexical`** stays unbounded: its statement, cost and the 30 s deadline are as on 2026-12-04. So does Find.
- **The stemmer's oddities** (`lens` becomes `len` and does not find `lenses`) and, under O1 (a), the stop words.
- **A typed phrase that needs the compound for one word and the parts for another** (stored `archiveindex HTTPServer`,
  typed `ArchiveIndex http server`): not found; each run is searched as a whole.
- **Scripts written without spaces** (CJK): a run of letters is one word; a run above 2,047 bytes is in no list.
- **Normalization:** a decomposed letter is cut at its combining mark; `İ` gives `i` and a cut (R5).
- **The space of the old `document` columns** (about 12 GB in `ch_search_chunks`, more in `ch_chunks`) is not
  reclaimed; that needs a rewrite of both tables.
- **ClickHouse:** nothing of its storage is built or changed here; `words-v1` is as it was.
- **Haystack, Manure, `shared/`, the API model:** not changed.
- **Ranking quality** of the word part (a constant per operand, as today) and of the MCP search's new scores: not
  evaluated; the repository's relevance evaluation was not run.
- **A bound on the cost of a frequent word or phrase** (R50): none is specified; the search fails `deadline` rather
  than answer in part.
- **Not verified by this unit:** that the existing suites pass with the two triggers in place (section 12,
  "Fixtures"); the trigger of R53 (written here, not run; the trigger of R20 and all five functions were run);
  every statement of section 7 against the real schema (the experiments used tables of
  the same shape, not a migrated Chronicle database); the JSON member names in `ch_metadata_words` (R15); that the
  suite's cluster accepts a database of locale `C.UTF-8` inside the Nix sandbox (it does on this host outside it);
  times on production's disks; the plan of R42 at 5.8 million rows.
