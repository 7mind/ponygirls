package chronicle

import java.sql.Connection
import java.util.UUID

/** Invariant I1T of the spaces of the form `text`
  * (docs/drafts/20261205-2200-chronicle-distinct-vectors-spec.md, SV.R5), as the rows that break it, read by SQL of
  * the test tree from the tables and from the sources' `published` pointers, as VectorRetentionFixtures.broken reads
  * I1; and the fixtures' record of the updates of a vector row (the invariant's fourth point, the negative case N6). */
object TextVectorInvariant {
  /** The registered spaces of the form `text`, by id. */
  def registered(c: Connection): List[StoredVector.Text] =
    Sql.rows(c,"SELECT id,(descriptor->>3)::int FROM ch_embedding_spaces WHERE vector_form='text' ORDER BY id")(r => StoredVector.Text(r.getString(1),r.getInt(2)))
  /** Whether the two tables of `text` are there. */
  def established(c: Connection,text: StoredVector.Text): Boolean =
    Sql.one(c,"SELECT to_regclass(?) IS NOT NULL AND to_regclass(?) IS NOT NULL",text.vectors,text.pieces)(_.getBoolean(1)).contains(true)
  /** What breaks I1T, a line for each break with the kind of the break and the chunk's id; Nil where it holds. A
    * registered space of the form `text` of which a table is missing is a break itself, a line with the space's id:
    * its tables exist for as long as its row does, and without one of them its served pieces are without references
    * or its references without vectors, which the points below could not read. Of every other registered space of
    * the form `text`:
    *
    *  1. a chunk of the space has a reference exactly when it has a search row, or its generation is staged, or a
    *     source's published generation holds it;
    *  2. a reference's vector row is there; its key is the SHA-256 of its chunk's text, and its owner the owner of
    *     its chunk's session;
    *  3. no chunk and no search row of the space has a vector in its row, and the space's reference table has a
    *     reference of no chunk of another space;
    *  4. no vector row was updated: of the vector tables that a fixture watches ([[watch]]), since it began to. */
  def broken(c: Connection): List[String] = {
    val held=VectorRetentionFixtures.publishedPieces(c); val staged=VectorRetentionFixtures.stagedGenerations(c)
    val (made,missing)=registered(c).partition(established(c,_))
    val rows=missing.map(text => s"a registered space of the form text without its two tables: ${text.space}")++made.flatMap { text =>
      Sql.rows(c,s"""SELECT ch.id,ch.generation,p.embedding_space,ch.embedding IS NOT NULL,
          EXISTS(SELECT 1 FROM ch_search_chunks s WHERE s.id=ch.id),EXISTS(SELECT 1 FROM ch_search_chunks s WHERE s.id=ch.id AND s.embedding IS NOT NULL),
          r.chunk IS NOT NULL,coalesce(r.text_key=sha256(convert_to(ch.value->>'text','UTF8')),false),coalesce(r.owner=src.owner,false),v.owner IS NOT NULL
        FROM ch_chunks ch LEFT JOIN ch_generations g ON g.id=ch.generation LEFT JOIN ch_index_profiles p ON p.profile=g.profile LEFT JOIN ch_sources src ON src.id=g.session_id
          LEFT JOIN ${text.pieces} r ON r.chunk=ch.id LEFT JOIN ${text.vectors} v ON v.owner=r.owner AND v.text_key=r.text_key
        WHERE p.embedding_space=? OR r.chunk IS NOT NULL ORDER BY ch.id""",text.space) { r =>
        val id=r.getObject(1,classOf[UUID]); val generation=Option(r.getObject(2,classOf[UUID])); val own=Option(r.getString(3)).contains(text.space)
        val (vector,served,servedVector,referred,keyed,owned,stored)=(r.getBoolean(4),r.getBoolean(5),r.getBoolean(6),r.getBoolean(7),r.getBoolean(8),r.getBoolean(9),r.getBoolean(10))
        val needed=served || generation.exists(staged) || held(id)
        List(
          (own && needed && !referred) -> "a served, staged or held piece without a reference",
          (own && !needed && referred) -> "a reference of a piece that is neither served, staged nor held",
          (referred && !stored) -> "a reference without its vector",
          (referred && !keyed) -> "a reference under another key than its text's",
          (referred && !owned) -> "a reference under another owner than its session's",
          (own && vector) -> "a chunk with a vector in its row",
          (own && servedVector) -> "a search row with a vector in its row",
          (referred && !own) -> "a reference of a chunk of another space").collect { case (true,kind) => s"$kind: $id" }
      }.flatten
    }
    rows++(if(watching(c)) Sql.rows(c,s"SELECT 'a vector row updated: '||space FROM $updates ORDER BY space")(_.getString(1)) else Nil)
  }
  private val updates = "text_vector_test_updates"
  private val updated = "text_vector_test_updated"
  private def watching(c: Connection): Boolean = Sql.one(c,"SELECT to_regclass(?) IS NOT NULL",updates)(_.getBoolean(1)).contains(true)
  /** Begins the record of the updates of a vector row, for every registered space of the form `text` whose tables
    * are there and that is not watched yet: a row trigger of the fixture on the space's vector table adds a row to a
    * table of the fixture for each row version that an update writes, in the updating transaction. It changes
    * nothing of what the statement does. Nothing is made where no such space is. */
  def watch(c: Connection): Unit = registered(c).filter(established(c,_)) match {
    case Nil => ()
    case spaces =>
      Sql.exec(c,s"CREATE TABLE IF NOT EXISTS $updates(space text NOT NULL)")
      Sql.exec(c,s"CREATE OR REPLACE FUNCTION $updated() RETURNS trigger LANGUAGE plpgsql AS $$$$ BEGIN INSERT INTO $updates VALUES(TG_ARGV[0]); RETURN NULL; END $$$$")
      spaces.foreach { text =>
        if(Sql.one(c,"SELECT 1 FROM pg_trigger WHERE tgrelid=to_regclass(?) AND tgname=?",text.vectors,updated)(_ => true).isEmpty)
          Sql.exec(c,s"CREATE TRIGGER $updated AFTER UPDATE ON ${text.vectors} FOR EACH ROW EXECUTE FUNCTION $updated('${text.space}')")
      }
  }
  /** Ends the record: the fixture's triggers, its function and its table go. */
  def unwatch(c: Connection): Unit = { Sql.exec(c,s"DROP FUNCTION IF EXISTS $updated() CASCADE"); Sql.exec(c,s"DROP TABLE IF EXISTS $updates"); () }
}
