package chronicle

import java.nio.charset.StandardCharsets.UTF_8
import java.security.MessageDigest
import java.sql.Connection
import java.util.UUID

/** The stored form of an embedding space's vectors, decided in this one place
  * (docs/drafts/20261205-2200-chronicle-distinct-vectors-spec.md, SV.R25, which takes the place of U7.R29 of
  * docs/drafts/20261205-0900-chronicle-embedding-space-change-spec.md). A space has one form, recorded with its row
  * for good (`ch_embedding_spaces.vector_form`, migration 044, SV.R1): [[StoredVector.Piece]] for every space that
  * was registered without a form, [[StoredVector.Text]] for a space whose row says `text`. A value of this type
  * answers, for one space, what the start and the statements that write, copy, read, test, rank, clear and erase its
  * vectors take from the form.
  *
  * Where a form is read (the specification's section 17, A1). Every transaction whose statements depend on the form
  * of a space reads it from the space's row, by the space's id, in that transaction ([[StoredVector.of]]); one that
  * reads that row anyway takes the form from the same read. The form of a registered space never changes, so the
  * read is exact, and no value of it is kept in the process.
  *
  * Where in its transaction (the same section, A10). A start of another process locks tables exclusively at every
  * start, in one transaction and in the order of its migrations, and keeps each to that transaction's end:
  * ch_chunks first (migration 001), ch_generations (008) and the registry's ch_index_profiles (011) among those
  * after it; the registry's ch_embedding_spaces at the first application of migration 044 alone. A transaction
  * that holds one of them and then asks for one that the start locked earlier waits for the start while the start
  * waits for it, and PostgreSQL ends one of the two. So a transaction that the release before the forms had asks
  * for those tables in the order in which it asked for them in that release, on a space of either form. A read of
  * a form by a profile or by a generation ([[StoredVector.ofProfile]], [[StoredVector.ofGeneration]]) names tables
  * that such a transaction did not name at that point; where its next statement cannot be built without the form,
  * the transaction first asks, by a statement of its own (`LOCK TABLE … IN ACCESS SHARE MODE`), for what that
  * statement asked for first, and reads the form then: a publication's batch and its read of the parent's pieces
  * (PostgresArchive), and the two units of a retirement of search rows (PassageStorage). */
sealed trait StoredVector {
  /** The form's name in `ch_embedding_spaces.vector_form`. */
  def form: String
}
object StoredVector {
  /** The names of the stored forms that this release serves, as the row of an embedding space names the form of the
    * space's vectors in `ch_embedding_spaces.vector_form` (migration 044): those of [[Piece]] and of [[Text]]. A
    * start refuses a database in which a space of a form that is not listed here, or of no recorded form, is
    * registered ([[PostgresLifecycle]]; the specification's section 17, A6); a release that serves a further form
    * lists its name here. */
  val forms: List[String] = List(Piece.form,Text.form)
  /** The form `piece`: a piece's vector is in its own rows, 4-byte floats in a column of pgvector's type `vector`,
    * of ch_chunks and of ch_search_chunks, searched through an index over the search rows' normalized 2-byte form,
    * one index for each number of dimensions. Its values are the column that holds the vector, the function that
    * reads a stored value's number of dimensions, and that index by its name and its definition.
    *
    * The index statement of a start and the operator's command that a refused start names take the name and the
    * definition from here ([[PostgresLifecycle]]). The statements that write, copy, read, test, rank and clear a
    * stored vector of this form (PassageStorage, Search, ArchiveIndex, and the shared CandidateSql) name the column,
    * the function and the type to which they cast a vector that they are given as a parameter (`vector`) in their own
    * texts, which agree with these values and are the texts of the release before the form `text` (SV.R22). The type
    * of a parameter's cast is no value of this object: no statement takes it from here. */
  case object Piece extends StoredVector {
    val form = "piece"
    /** The column of ch_chunks and of ch_search_chunks that holds a piece's vector. */
    val column = "embedding"
    /** The function that answers the number of dimensions of a stored value. */
    val dimensionsOf = "vector_dims"
    /** The name of the vector index of the search rows of `dimensions` dimensions. */
    def index(dimensions: Int): String = s"ch_search_hnsw_d$dimensions"
    /** What the index of `dimensions` dimensions is built on and of: the search rows whose vector has that many
      * dimensions, by the cosine distance of the normalized vector in its 2-byte form. */
    def indexDefinition(dimensions: Int): String =
      s"ON ch_search_chunks USING hnsw ((l2_normalize($column)::halfvec($dimensions)) halfvec_cosine_ops) WHERE $dimensionsOf($column)=$dimensions"
    /** The operator's build of [[index]] beside a serving release (psql, autocommit): the index a start would build,
      * by the same name and definition. */
    def indexBuild(dimensions: Int): String = s"CREATE INDEX CONCURRENTLY IF NOT EXISTS ${index(dimensions)} ${indexDefinition(dimensions)}"
  }
  /** The form `text` of the space whose id is `space`, of `dimensions` dimensions: one stored vector, 2-byte floats
    * of pgvector's type `halfvec`, and one entry of the space's one vector index for each distinct text of an owner,
    * in a table of the space's own; and a reference from each piece that has a vector, in a second one (SV.R2). A
    * piece's rows of ch_chunks and of ch_search_chunks hold no vector (NULL, SV.R5), and no index over the search
    * rows belongs to the space: a start asks for none and builds none ([[PostgresLifecycle]], SV.R21).
    *
    * The relations are named by the first 32 hexadecimal digits of the id, and the names and `dimensions` are
    * literals of the statements that take them from here: a value is made only of an id of 64 hexadecimal digits, as
    * a registered space has (the SHA-256 of its descriptor), and of a number of dimensions that the index admits;
    * anything else is refused, `internal`. */
  final case class Text(space: String,dimensions: Int) extends StoredVector {
    Check(Text.id.matches(space) && dimensions>=1 && dimensions<=ponygirls.retrieval.Vectors.maxDimensions,"internal","the form text is of a registered embedding space: an id of 64 hexadecimal digits and its dimensions")
    def form: String = Text.form
    private def suffix: String = space.take(Text.suffixDigits)
    /** The vector table: a row for each distinct text of an owner, found by the owner and the text's key. */
    val vectors = s"ch_text_vectors_$suffix"
    /** The space's one vector index, over the vector table. */
    val index = s"${vectors}_hnsw"
    /** The reference table: a row for each piece that has a vector, with the owner and the key of its text. */
    val pieces = s"ch_text_pieces_$suffix"
    /** The index of the references by the owner and the key. */
    val piecesIndex = s"${pieces}_text"
    /** The row trigger of the reference table that queues the key of each reference that goes (migration 044's
      * `ch_queue_text_erasure`, SV.R18). */
    val trigger = s"${pieces}_removed"
    /** The type to which a statement casts a vector that it is given as a parameter. */
    val parameter = s"halfvec($dimensions)"
    /** The key of the owner's lock (SV.R29): a transaction takes it as a job's staging lock is taken, by
      * `hashtextextended(key, 0)`. */
    def lock(owner: String): String = Text.lock(space,owner)
    /** The cosine distance between a stored vector, the SQL expression `stored`, and a query's vector: a parameter
      * of the statement, the text of [[query]]'s result, cast to the stored type (SV.R15). Every distance of the
      * space is this one: a leg's order, an exact ranking, a second ranking of candidates and an Archive operand's
      * relevance. */
    def distance(stored: String): String = s"$stored <=> ?::$parameter"
    /** The distance that a leg through the space's index gives out, for the readers of the leg's rows: [[distance]]
      * with pgvector's `+ 0` (its README, "Iterative index scans": "`+ 0` is needed for Postgres 17+"), another
      * expression than the one that the leg's scan is ordered by, which stays the bare operator, as the index scan
      * needs it ([[nearest]]). The index's order is approximate: it orders an entry by the inner product of the value
      * that it holds and the query's, entries that are equal for it come from it in an order that it does not define,
      * and their stored distances differ. Were the leg's column the expression of its `ORDER BY`, PostgreSQL would
      * take the leg's rows for sorted by the column (it plans a statement with its parameters' values, and from 17
      * on hands a materialized relation's order to its readers), and a reader's `ORDER BY distance, …` would be an
      * incremental sort over the index's order: with a limit, the first rows that arrive, whichever the nearer are.
      * With another expression a reader sorts the distances themselves. The value is the same. */
    def output(stored: String): String = s"(${distance(stored)}) + 0"
    /** The source, the order and the limit of a leg through the space's index (SV.R10), for a statement that selects
      * its columns before it (`SELECT … FROM` and this text). The entries of the vector table, `v`, come nearest
      * first to the query's vector ([[distance]]: the statement's last parameter of this text), an entry being one
      * owner's text. Each gives the search rows `ch` of the pieces that refer to it, by the owner and the key, and
      * that pass `predicate` (an SQL condition over `ch`, whose parameters come first), in the order of the columns
      * `ties` of `ch`. `limit` counts pieces. So the predicate stands before the limit, an owner's pieces of one
      * text are one entry of the scan whatever their number, and an entry with more passing pieces than the limit
      * leaves room for gives its first ones in the order of `ties`, while the plan is the ordered one: the index
      * scan under a nested loop, the entry's pieces sorted inside it, no sort above the limit. `OFFSET 0` keeps the
      * entry's pieces a subquery of their own, as it keeps a leg's authorization one. Only rows of the reference
      * table of this space are joined: an equal key in another space's table joins nothing (SV.R14). */
    def nearest(predicate: String,ties: String,limit: Int): String =
      s"$vectors v CROSS JOIN LATERAL(SELECT ch.* FROM $pieces r JOIN ch_search_chunks ch ON ch.id=r.chunk WHERE r.owner=v.owner AND r.text_key=v.text_key AND $predicate ORDER BY $ties OFFSET 0) ch ORDER BY ${distance("v.embedding")} LIMIT $limit"
    /** The joins by which a statement that ranks pieces exactly reaches each one's stored vector, as `v.embedding`
      * (SV.R11): the reference of the piece whose chunk's id is the SQL expression `chunk`, and by its owner and
      * its key the owner's vector of the text. A piece without a reference joins nothing. */
    def referred(chunk: String): String = s" JOIN $pieces referred ON referred.chunk=$chunk JOIN $vectors v ON v.owner=referred.owner AND v.text_key=referred.text_key"
    /** [[referred]] as two lookups by key, for a statement that asks for the pieces of the sessions it admits,
      * session by session, and ranks them exactly: the reference of the piece whose chunk's id is the SQL expression
      * `chunk`, by that key, and then the owner's vector of the text, by the owner and the text's key, as
      * `v.embedding`. Each is a lateral subquery that `OFFSET 0` keeps a subquery of its own, so each is asked for
      * a piece that the statement kept and for no other, at most once a piece, whatever is estimated of the pieces;
      * the two joins of [[referred]] leave it to that estimate whether the reference table is scanned whole and
      * hashed. A piece without a reference gives no row: neither lookup is an outer join. */
    def keyed(chunk: String): String =
      s" CROSS JOIN LATERAL(SELECT p.owner,p.text_key FROM $pieces p WHERE p.chunk=$chunk OFFSET 0) referred CROSS JOIN LATERAL(SELECT t.embedding FROM $vectors t WHERE t.owner=referred.owner AND t.text_key=referred.text_key OFFSET 0) v"
    /** The exact ranking of a set of pieces by their stored vectors (SV.R11): the exact pass of a leg, and a
      * scope's ranking. `rows` is the set, a FROM clause with its conditions in which the pieces' search rows are
      * `ch` and their vectors are reached by [[referred]] or by [[keyed]] (`v`); `columns` are what the statement
      * reads of each piece. The relation that this gives, named `ch`, has those columns and `distance`, the nearest
      * `limit` of the set by the distance and then by `ties` (columns of `ch`).
      *
      * The distance is computed for every row of the set, behind `OFFSET 0`, and the rows are sorted outside it. The
      * stored type is the type of the space's vector index, so the order of the distance alone is one that the index
      * could give a statement that asked for it of the vector table, with the ties sorted inside each distance; but
      * the index's order of entries is approximate, and a scan of it ends at its budget, so a pass that took its
      * order there would not be exact. No path through the index crosses the fence. The query's vector is the
      * statement's parameter here, before those of `rows`. */
    def exact(columns: String,rows: String,ties: String,limit: Int): String =
      s"(SELECT $columns,${distance("v.embedding")} AS distance FROM $rows OFFSET 0) ch ORDER BY ch.distance,$ties LIMIT $limit"
    /** The exact ranking of a set of pieces that a statement gives by their ids (SV.R11): the relation that
      * [[exact]] gives over [[keyed]] for the same set, read for the set as a whole where those read piece by
      * piece. `ids` is a select of one column, the ids of the set's chunks, each id once; `columns` are columns of
      * the search row `ch`, what the statement reads of each piece. The relation, named `ch`, has those columns,
      * `embedding` and `distance`: the nearest `limit` of the set by the distance and then by `ties` (columns of
      * `ch`). The query's vector is the statement's parameter here, after those of `ids`.
      *
      * What it does, in four steps.
      *
      *  1. `set_refs`: the references of the set's pieces, read under one condition, the chunk among the set's
      *     ids as one array.
      *  2. For each owner among them, that owner's vectors whose key is one of the set's, each with its distance
      *     computed there, so that no vector is carried further. The keys are one array an owner, and a key stands
      *     in it once however many pieces of the set have the text: the references' owners and keys are made
      *     distinct before they are gathered (a select of its own, which the planner can hash; made distinct
      *     inside the aggregate they would be sorted for every execution). The query's vector is converted in a
      *     sub-select of its own, once an execution: a string parameter under a cast is no constant to a plan that
      *     is made without the values, which would convert it again for every vector.
      *  3. References and distances are joined by the owner and the key, and the nearest are taken by the
      *     distance alone, with every row that ties with the last (`WITH TIES`): rows of four narrow columns.
      *  4. Each of those rows is given its search row, read by its key in a lateral subquery that `OFFSET 0`
      *     keeps a subquery of its own; they are ordered by the distance and then by `ties`, whose columns are the
      *     search row's, and `limit` are taken. So a search row is read a second time for every row that step 3
      *     keeps: the nearest `limit` and all that tie with the last of them, which is the whole set where its
      *     pieces lie at one distance. Only then is the vector read, by its key in a lateral subquery of its own:
      *     for at most `limit` rows, whatever ties. The statement's order, by the distance and `ties`, stands
      *     once more above that last lookup, and `limit` with it.
      *
      * How a table is reached is the planner's choice, and nothing here promises it. Neither array is hashed:
      * PostgreSQL hashes the values of a constant array alone, and both arrays are computed in the statement. And
      * the planner knows the length of neither: it chooses the path to the references of step 1 and to the
      * vectors of step 2 on an estimate of ten elements, with the statement's values as without them.
      *
      *  - Through the key in its order. PostgreSQL 18 answers a key among an array's values by walking the index
      *    in the key's order, descending it anew only where the next value lies far from the last, where a lookup
      *    a piece descends the index once a piece. The cost follows the set.
      *  - Through a bitmap of the key. While the bitmap holds every page of its rows it reads those rows and no
      *    other, and the cost follows the set. A bitmap that does not fit `work_mem` keeps whole pages, and every
      *    row of such a page, of the set or not, is compared with the array's elements one by one: those pages'
      *    rows by the set's pieces. So the statement is sent under a floor of `work_mem`, under which a bitmap of
      *    any set that is ranked exactly keeps every page ([[SemanticLegBudget.exactSetWorkMemory]] has the
      *    measurement and [[SemanticLegBudget.exactSetBitmapPages]] the arithmetic; [[PieceRetrieval.run]] gives
      *    the floor to this statement and takes it back).
      *  - A read of the whole table with the array as its filter. The planner takes it where it holds it cheaper
      *    than ten lookups by the key: a table of fewer pages than about ten times `random_page_cost`, whatever
      *    the set. It then costs at most the table's rows by the array's elements: for step 1 the set's ids, for
      *    step 2 an owner's distinct keys, at most that owner's rows of the table. This is recorded, not
      *    prevented: on a scratch database (2026-12-15) with `random_page_cost` at 50, two tables of 104 pages and
      *    a set of 10,000 pieces of as many texts, the statement took 939 ms where the ranking by two lookups a
      *    piece took 157.
      *
      * The two lookups of step 4 are each asked once a row that reaches them, as those of [[keyed]] are, by the
      * key or, where the planner holds that cheaper, by a read of the table.
      *
      * Why the join of step 3 is a full join behind a fence. The estimate of the two relations says nothing of
      * a set of a hundred thousand pieces, and a nested loop over them would read one of them once for every row
      * of the other. PostgreSQL executes a full join by hashing or by merging, never as a nested loop, and the
      * two tests that keep the matched rows stand outside the fence, where they cannot make it an inner join. So
      * the join costs what its rows cost, whatever is estimated. Its matched rows are the inner join's; an
      * unmatched row would be a reference without its vector, which the reference table's foreign key excludes,
      * or a vector of no reference of the set, which step 2 does not read.
      *
      * Why it is the ranking of [[exact]] over [[keyed]]. The rows: a piece of the set that has a reference
      * whose text has a vector, as two inner lookups give them; `chunk` is the references' key and the owner with
      * the text's key the vectors', so each reference is read once and each of its keys names one vector, which
      * every reference of that key is joined with (several pieces of one text). The distances: the same operator
      * over the same stored value and the same parameter under the same cast ([[distance]]). The order: each of
      * the first `limit` rows by the distance and `ties` has a distance no greater than the `limit`th smallest,
      * so step 3 keeps it; step 4 reads, by its key and in the statement's one snapshot, the search row that
      * `ids` read, for every row that step 3 keeps, so the rows that it orders by the distance and `ties` and
      * cuts at `limit` are the first `limit` of the set in that order; and each of them has its vector, which
      * step 3 joined it with, so the last lookup takes none of them away. No path through the space's vector
      * index gives the order: the distance is computed behind a fence and ordered above a join.
      *
      * What it costs that [[exact]] does not: working memory that grows with the set. [[exact]] sorts for its
      * `limit` rows and keeps no more; this materializes the set's references, makes their keys distinct, joins
      * them and sorts the narrow rows of step 3, and what `work_mem` does not hold of those goes to temporary
      * files. The array of the set's ids and each owner's array of keys are held in memory whatever `work_mem`
      * is. */
    def ranked(columns: String,ids: String,ties: String,limit: Int): String = {
      val distances=s"SELECT o.owner,t.text_key,t.distance FROM (SELECT k.owner,array_agg(k.text_key) AS keys FROM (SELECT DISTINCT g.owner,g.text_key FROM set_refs g) k GROUP BY k.owner) o CROSS JOIN LATERAL(SELECT t.text_key,t.embedding <=> (SELECT ?::$parameter) AS distance FROM $vectors t WHERE t.owner=o.owner AND t.text_key=ANY(o.keys) OFFSET 0) t"
      val near=s"WITH set_refs AS MATERIALIZED(SELECT p.chunk,p.owner,p.text_key FROM $pieces p WHERE p.chunk=ANY(ARRAY($ids))) SELECT j.chunk,j.owner,j.text_key,j.distance FROM (SELECT r.chunk,r.owner,r.text_key,d.distance,d.text_key AS held FROM set_refs r FULL JOIN ($distances) d ON d.owner=r.owner AND d.text_key=r.text_key OFFSET 0) j WHERE j.chunk IS NOT NULL AND j.held IS NOT NULL ORDER BY j.distance FETCH FIRST $limit ROWS WITH TIES"
      val first=s"SELECT $columns,near.owner,near.text_key,near.distance FROM ($near) near CROSS JOIN LATERAL(SELECT $columns FROM ch_search_chunks ch WHERE ch.id=near.chunk OFFSET 0) ch ORDER BY near.distance,$ties LIMIT $limit"
      s"(SELECT $columns,v.embedding,ch.distance FROM ($first) ch CROSS JOIN LATERAL(SELECT t.embedding FROM $vectors t WHERE t.owner=ch.owner AND t.text_key=ch.text_key OFFSET 0) v OFFSET 0) ch ORDER BY ch.distance,$ties LIMIT $limit"
    }
    /** What the vector index and the references' index are built on and of: the start's statements and the
      * operator's builds that a refused start names take them from here. */
    private val indexDefinition = s"ON $vectors USING hnsw (embedding halfvec_cosine_ops)"
    private val piecesIndexDefinition = s"ON $pieces(owner,text_key)"
    /** The space's five objects (SV.R2), in the order in which they are made. The vector table refuses a key of
      * another length than a SHA-256's and a vector of norm zero, which the index would leave out without an error;
      * dead rows of it cost a scan of the index its budget, so it has the autovacuum options of ch_search_chunks
      * (migration 026). The vector index has pgvector's default parameters and is the space's only one. A reference
      * goes with its chunk; neither foreign key takes an action on a deleted vector, so a statement that would remove
      * a vector to which a reference exists fails as a whole. */
    private def definitions: List[String] = List(
      s"CREATE TABLE $vectors(owner text NOT NULL,text_key bytea NOT NULL CHECK(octet_length(text_key)=32),embedding halfvec($dimensions) NOT NULL CHECK(l2_norm(embedding)>0),PRIMARY KEY(owner,text_key)) WITH (autovacuum_vacuum_scale_factor=0,autovacuum_vacuum_threshold=100000)",
      s"CREATE INDEX $index $indexDefinition",
      s"CREATE TABLE $pieces(chunk uuid PRIMARY KEY REFERENCES ch_chunks(id) ON DELETE CASCADE,owner text NOT NULL,text_key bytea NOT NULL,FOREIGN KEY(owner,text_key) REFERENCES $vectors(owner,text_key))",
      s"CREATE INDEX $piecesIndex $piecesIndexDefinition",
      s"CREATE TRIGGER $trigger AFTER DELETE ON $pieces FOR EACH ROW EXECUTE FUNCTION ch_queue_text_erasure('$space')")
    /** What the catalog has of the five objects, each looked for by its name in the schema where the caller's
      * connection makes its relations (`current_schema()`): the vector table, the state of its index, the reference
      * table, the state of its index, the trigger. An index is the space's own only on the space's own table: its
      * state is `valid` or `invalid` for an index of the name on that table, `elsewhere` for an index of the name on
      * another relation, and `missing` where the schema has no index of the name. A read of the catalog: it asks
      * for no lock of the tables. */
    private def found(c: Connection): (Boolean,String,Boolean,String,Boolean) = {
      def relation(name: String): String = s"(SELECT r.oid FROM pg_class r JOIN pg_namespace n ON n.oid=r.relnamespace WHERE r.relname='$name' AND n.nspname=current_schema())"
      def state(name: String,table: String): String =
        s"coalesce((SELECT CASE WHEN i.indrelid IS DISTINCT FROM ${relation(table)} THEN 'elsewhere' WHEN i.indisvalid THEN 'valid' ELSE 'invalid' END FROM pg_index i WHERE i.indexrelid=${relation(name)}),'missing')"
      Sql.one(c,s"SELECT ${relation(vectors)} IS NOT NULL,${state(index,vectors)},${relation(pieces)} IS NOT NULL,${state(piecesIndex,pieces)},EXISTS(SELECT 1 FROM pg_trigger t WHERE t.tgrelid=${relation(pieces)} AND t.tgname='$trigger' AND NOT t.tgisinternal)")(r =>
        (r.getBoolean(1),r.getString(2),r.getBoolean(3),r.getString(4),r.getBoolean(5))).get
    }
    /** The space's five objects for a start that has registered the space, in the start's transaction (SV.R21 as
      * the specification's section 17 amends it, A2, and the amendment A15). Where the catalog has none of them and
      * the space had no row before this start, which registered it (`registers`), they are made: the tables
      * are empty, so nothing is scanned or built over rows. Where it has all five and both indexes are valid,
      * nothing is executed and no lock of them is asked for. Any other state is refused and nothing is made, since
      * the five are made in one transaction, with the space's row: a state with some of them is a hand's work or a
      * concurrent build that failed, and a space that had its row before the start and has none of them has lost
      * them. An index that is missing or invalid while both tables and the trigger are there:
      * `migration-required`, with the operator's concurrent build, as a start refuses for the index of a `piece`
      * space; a start that built it would do so over a filled table under its own statement timeout. An index of
      * the name on another relation is not the space's, whose own is then missing: refused alike, with the
      * renaming of that index, which frees the name, before the build, which would find the name taken; and where
      * the catalog has none of the five, with the renaming alone, since the start's own statement would find the
      * name taken and the start after it makes the index with its table. The other relation's index is renamed and
      * not dropped: it is that relation's, and where it is a constraint's PostgreSQL does not drop it without the
      * constraint. A table or the trigger missing while another of the five is there, and none of the five for a
      * space that had its row before this start: `migration-required`, the code whose detail a refused start
      * prints (Main), with which of the two tables and the trigger the catalog has and the remedy, the database
      * restored from a backup that has them. A reference table given back empty would leave every vector of the
      * space without a reference, a missing trigger the erasure's queue without its rows, and both tables given
      * back empty every published piece of the space without its vector: each silently. Before that: a second
      * space of the form `text` whose id begins with the same digits would be named as this one is, and is
      * refused, `internal`. */
    def establish(c: Connection,registers: Boolean): Unit = {
      Sql.one(c,"SELECT id FROM ch_embedding_spaces WHERE vector_form=? AND id<>? AND left(id,?)=? ORDER BY id LIMIT 1",Text.form,space,Text.suffixDigits,suffix)(_.getString(1)).foreach { other =>
        throw DomainError("internal",s"two embedding spaces of the form text whose ids begin with the same ${Text.suffixDigits} digits: $space and $other")
      }
      val (vectorTable,vectorIndex,referenceTable,referenceIndex,queueing)=found(c)
      val indexes=List((index,vectors,vectorIndex,indexDefinition),(piecesIndex,pieces,referenceIndex,piecesIndexDefinition))
      val psql="in psql as the table's owner (the serving release may keep running): SET statement_timeout=0; SET lock_timeout=0;"
      // What frees a name that an index of another relation has: the new name is the operator's to choose.
      def rename(name: String): String = s"free the name by renaming that index to a new name of the operator's choice, in psql as that relation's owner: ALTER INDEX $name RENAME TO <new name>;"
      // Without its table an index of the space's own is not there: its state is `missing`, or `elsewhere`.
      if(registers && !vectorTable && !referenceTable && !queueing) {
        indexes.foreach { (name,_,state,_) =>
          Check(state!="elsewhere","migration-required",s"the name $name of an index of the embedding space $space, which has no table yet, is taken by an index of another relation; before starting this release, ${rename(name)}")
        }
        definitions.foreach(Sql.exec(c,_))
      }
      else {
        def has(there: Boolean): String = if(there) "exists" else "is missing"
        Check(vectorTable && referenceTable && queueing,"migration-required",s"the embedding space $space of the form text has not all of its two tables and its trigger: the vector table $vectors ${has(vectorTable)}, the reference table $pieces ${has(referenceTable)}, its trigger $trigger ${has(queueing)}; a start makes them together, with their indexes, when it registers a space, and gives none of them back; before starting this release, restore the database from a backup that has them")
        indexes.foreach { (name,table,state,definition) =>
          val build=s"CREATE INDEX CONCURRENTLY IF NOT EXISTS $name $definition"
          Check(state!="elsewhere","migration-required",s"the name $name of an index of $table, the table of the embedding space $space, is taken by an index of another relation; before starting this release, ${rename(name)} then $psql $build;")
          Check(state!="invalid","migration-required",s"index $name is invalid (an interrupted concurrent build); before starting this release, $psql DROP INDEX CONCURRENTLY $name; $build;")
          Check(state=="valid","migration-required",s"index $name of the embedding space $space is missing; before starting this release, $psql $build;")
        }
      }
    }
    /** Whether the space stores `vector`, a vector of the space's dimensions that phase W accepted (SV.R4 as the
      * specification's section 17 amends it, A14): whether it has a direction, the condition of the conversion
      * ([[unit]]) and that of the check of a query's vector (SV.R15, [[SearchPolicy.queryVector]]). Every component
      * is finite as a 4-byte float, and not all are zero as 4-byte floats. Nothing else is refused: a component
      * beyond the stored type's range, and components that are all below its smallest value, are a direction as
      * any other, and are stored as the unit vector of it. */
    def storable(vector: Seq[Double]): Boolean = vector.forall(value => value.isFinite && value.toFloat.isFinite) && vector.exists(_.toFloat!=0.0f)
    /** The one conversion of the server, of both sides of every distance of the space (SV.R15; SV.R4 as amended,
      * A14): a vector that a publication stores, and a query's vector. The vector scaled to unit length, computed
      * in 8-byte floats; then each component rounded as the stored type rounds ([[half]]). Of a vector of the
      * space's dimensions that has a direction ([[storable]]), which the caller has checked by its own check,
      * with its own code: else `internal`. So the conversion does not fail: no component of the result is beyond
      * the type's range, and one is at least 1/√`dimensions` in magnitude, which no rounding makes zero. A cosine
      * distance is of the two vectors' directions, so the scaling changes no answer; and the space's index, which
      * holds each value scaled to unit length and rounded again, is given one that is of unit length already, as
      * the index of a space of the form `piece` is (`l2_normalize(embedding)::halfvec`). */
    def unit(values: Seq[Double]): Vector[Float] = {
      Check(values.size==dimensions && storable(values),"internal","a vector that an embedding space of the form text converts is of its dimensions and has a direction")
      val norm=math.sqrt(values.map(value => value*value).sum)
      values.map(value => half(value/norm)).toVector
    }
    /** A query's vector as the statements of this space compare it (SV.R15): the check of a query's vector first
      * (the space's dimensions; every component finite as a 4-byte float; not all zero as 4-byte floats: else
      * `invalid`, [[SearchPolicy.queryVector]]); then the conversion ([[unit]]). */
    def query(values: List[Double]): Vector[Float] = { SearchPolicy.queryVector(values,dimensions); unit(values) }
  }
  object Text {
    val form = "text"
    private val id = "[0-9a-f]{64}".r
    /** The digits of a space's id that name its relations: with the longest name's prefix and suffix they stay
      * within PostgreSQL's 63 bytes of an identifier. */
    private val suffixDigits = 32
    /** The key of the owner's lock of the space whose id is `space` (SV.R29), by the space's id alone: an erasing
      * unit asks for the lock before it reads anything, the space's row included ([[TextVectorErasure.unit]]). */
    def lock(space: String,owner: String): String = s"text-vectors:$space:$owner"
  }
  /** The form of the space `space` as its row has it, read in the caller's transaction; None for a space without a
    * row. */
  def of(c: Connection,space: String): Option[StoredVector] =
    Sql.one(c,"SELECT vector_form,id,(descriptor->>3)::int FROM ch_embedding_spaces WHERE id=?",space)(read)
  /** The form of the space `space` as its row has it, where that row's descriptor is `descriptor` (its JSON as
    * text); None where the space has no row of that descriptor. A semantic search verifies the configured space's
    * descriptor by this read, and takes the form from the same row: it sends no statement more for the form
    * (the specification's section 17, A1). */
  def ofDescribed(c: Connection,space: String,descriptor: String): Option[StoredVector] =
    Sql.one(c,"SELECT vector_form,id,(descriptor->>3)::int FROM ch_embedding_spaces WHERE id=? AND descriptor=?::jsonb",space,descriptor)(read)
  /** The form of the embedding space of the registered profile `profile`, read in the caller's transaction; None
    * for a profile without a row. */
  def ofProfile(c: Connection,profile: String): Option[StoredVector] =
    Sql.one(c,"SELECT e.vector_form,e.id,(e.descriptor->>3)::int FROM ch_index_profiles p JOIN ch_embedding_spaces e ON e.id=p.embedding_space WHERE p.profile=?",profile)(read)
  /** The form of the embedding space of the profile of the generation `generation`, read in the caller's
    * transaction; None for a generation whose profile has no row of the registry, or that is gone. */
  def ofGeneration(c: Connection,generation: UUID): Option[StoredVector] =
    Sql.one(c,"SELECT e.vector_form,e.id,(e.descriptor->>3)::int FROM ch_generations g JOIN ch_index_profiles p ON p.profile=g.profile JOIN ch_embedding_spaces e ON e.id=p.embedding_space WHERE g.id=?",generation)(read)
  private def read(r: java.sql.ResultSet): StoredVector = r.getString(1) match {
    case Piece.form => Piece
    case Text.form => Text(r.getString(2),r.getInt(3))
    case other => throw DomainError("internal",s"an embedding space of an unknown form $other")
  }
  /** A text's key (SV.R3): the SHA-256 of the text's bytes as UTF-8, as 64 hexadecimal digits, which a statement
    * gives to PostgreSQL as `decode(?,'hex')`, 32 bytes. It is of `Chunk.text` alone: not of the space's document
    * prefix, nor of the piece's summary or tags. For every stored piece it equals
    * `sha256(convert_to(ch_chunks.value->>'text','UTF8'))`. A key is a key only inside the tables of its space, with
    * its owner. */
  def key(text: String): String = MessageDigest.getInstance("SHA-256").digest(text.getBytes(UTF_8)).map(b => f"${b & 255}%02x").mkString
  /** `value` as pgvector's type `halfvec` stores a component that it is given as text: rounded to the nearest 4-byte
    * float, and that to the nearest 2-byte float, ties to the even one at each step; an infinity where the type
    * refuses the value (65,520 and above in magnitude). The result is the 2-byte float's value, which every wider
    * type holds exactly. */
  def half(value: Double): Float = java.lang.Float.float16ToFloat(java.lang.Float.floatToFloat16(value.toFloat))
}
