package chronicle

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import chronicle.api.*
import java.util.UUID
import scala.util.Using

/** The statements that this build sends for a space of the form `piece`, as the last build before the unit of the
  * stored vectors sends them (`1936d9ca7`; docs/drafts/20261205-2200-chronicle-distinct-vectors-spec.md, SV.R22, the
  * negative case N7): written out here from that build's sources, each before this build's statement of it was made
  * to depend on a space's form. A statement is compared as its text with every run of white space as one space.
  * Two are not that build's but main's, which changed them after that build and before the unit landed: [[chunks]]
  * and [[searchRows]] no longer name the old `document` column (the word search's unit of the old search columns,
  * `4a9af245d`, migration 043); taken again at the unit's third merge with main, from `PassageStorage.scala` at
  * `8477286fa`. */
private[chronicle] object PieceStatements {
  def text(statement: String): String = statement.replaceAll("\\s+"," ").trim
  /** P2: a batch's chunks with their vectors, and its pieces (PassageStorage.writePieces). */
  val chunks = "INSERT INTO ch_chunks(id,generation,value,embedding,ordinal) VALUES(?,?,?::jsonb,?::vector,?) ON CONFLICT DO NOTHING"
  val pieces = "INSERT INTO ch_problem_pieces(generation,chunk_id,passage_ordinal,piece_ordinal) VALUES(?,?,?,?) ON CONFLICT DO NOTHING"
  /** P2 of an append: the parent's pieces that it writes again, read with their vectors (PassageStorage.members). */
  val members = "WITH m AS MATERIALIZED (SELECT origin,lo,hi FROM ch_lineage_segments WHERE lineage=? AND kind=? AND since IS NOT NULL AND until IS NULL AND (hi_major,hi)>(0,?) AND (hi_major,hi)<=(0,?) UNION ALL (SELECT origin,lo,hi FROM ch_lineage_segments WHERE lineage=? AND kind=? AND since IS NOT NULL AND until IS NULL AND (hi_major,hi)>(0,?) ORDER BY hi_major,hi LIMIT 1)) SELECT ch.ordinal,ch.value,ch.embedding::text,pc.passage_ordinal,em.position FROM m JOIN ch_chunks ch ON ch.generation=m.origin AND ch.ordinal>=greatest(m.lo,?) AND ch.ordinal<least(m.hi,?) JOIN ch_problem_pieces pc ON pc.generation=ch.generation AND pc.chunk_id=ch.id JOIN ch_revisions r ON r.session_id=? AND r.revision=? JOIN ch_epoch_messages em ON em.epoch=r.epoch AND em.message_id=ch.value->'spans'->0->>'messageId' WHERE m.lo<? ORDER BY ch.ordinal"
  /** E2's two units of a retirement of search rows (PassageStorage.retireRangeStep, retireStep), each with the part
    * that both have (`unserve`), which sets the vectors of the chunks that it frees to NULL. */
  private val unserve = "holding AS MATERIALIZED(SELECT m.lo,m.hi FROM ch_sources s JOIN ch_generations p ON p.id=s.published JOIN ch_lineage_segments m ON m.lineage=p.lineage AND m.kind='piece' AND m.since<=p.lineage_version AND (m.until IS NULL OR m.until>p.lineage_version) WHERE m.origin=?), kept AS MATERIALIZED(SELECT t.id FROM todo t WHERE EXISTS(SELECT 1 FROM ch_staged_generations st WHERE st.generation=?) OR EXISTS(SELECT 1 FROM ch_sources s WHERE s.published=?) OR EXISTS(SELECT 1 FROM holding h WHERE t.ordinal>=h.lo AND t.ordinal<h.hi)), held AS MATERIALIZED(SELECT ch.id FROM ch_chunks ch JOIN todo t ON t.id=ch.id WHERE NOT EXISTS(SELECT 1 FROM kept k WHERE k.id=ch.id) FOR NO KEY UPDATE OF ch SKIP LOCKED), taken AS MATERIALIZED(SELECT s.id FROM ch_search_chunks s JOIN held h ON h.id=s.id FOR UPDATE OF s SKIP LOCKED), free AS MATERIALIZED(SELECT h.id FROM held h WHERE EXISTS(SELECT 1 FROM taken t WHERE t.id=h.id) OR NOT EXISTS(SELECT 1 FROM ch_search_chunks s WHERE s.id=h.id)), deleted AS(DELETE FROM ch_search_chunks s USING taken t WHERE s.id=t.id), cleared AS(UPDATE ch_chunks ch SET embedding=NULL FROM free f WHERE ch.id=f.id AND ch.embedding IS NOT NULL)"
  val retireRange = s"WITH todo AS MATERIALIZED(SELECT ch.id,ch.ordinal FROM ch_chunks ch WHERE ch.generation=? AND ch.ordinal>=? AND ch.ordinal<? AND (ch.embedding IS NOT NULL OR EXISTS(SELECT 1 FROM ch_search_chunks s WHERE s.id=ch.id))), $unserve SELECT (SELECT count(*) FROM todo)-(SELECT count(*) FROM free),(SELECT count(*) FROM kept)"
  val retireGeneration = s"WITH batch AS MATERIALIZED(SELECT id FROM ch_chunks WHERE generation=? AND id>? ORDER BY id LIMIT 1250), todo AS MATERIALIZED(SELECT ch.id,ch.ordinal FROM ch_chunks ch JOIN batch b ON b.id=ch.id WHERE ch.embedding IS NOT NULL OR EXISTS(SELECT 1 FROM ch_search_chunks s WHERE s.id=ch.id)), $unserve SELECT (SELECT id FROM batch ORDER BY id DESC LIMIT 1),(SELECT count(*) FROM todo)-(SELECT count(*) FROM free),(SELECT count(*) FROM kept)"
  /** P3: the search rows of the staged chunks (PassageStorage.writeSearchRows). */
  val searchRows = "INSERT INTO ch_search_chunks(id,generation,session_id,revision,profile,embedding,ordinal) SELECT ch.id,ch.generation,g.session_id,g.revision,g.profile,ch.embedding,ch.ordinal FROM ch_chunks ch JOIN ch_generations g ON g.id=ch.generation WHERE g.id=? AND ch.ordinal>=? AND ch.ordinal<? ON CONFLICT DO NOTHING"
}

/** The write path of a space of the form `text` (docs/drafts/20261205-2200-chronicle-distinct-vectors-spec.md, SV.R4
  * to SV.R8, SV.R28, SV.R29), and that a space of the form `piece` is written as before (SV.R22, N7). On the suite's
  * database, by the worker and by the archive's port. */
final class TextVectorPublicationTest extends munit.FunSuite {
  import VectorRetentionFixtures.*
  /** A store whose configured space is of the form `text`, with the workers of a case and the space. Every row of
    * the space's two tables is written under its owner's lock, or the writing statement fails ([[locked]]). */
  private def text(run: (Archive,StoredVector.Text) => Unit): Unit = PostgresAdapter.database(Fixtures.config(),SpaceForm.Text) { store =>
    store.db.transaction(StoredVector.of(_,EmbeddingSpaceDescriptor.from(store.config.embedding).id)) match {
      // The fixture's triggers go when the case ends: the space's tables stay for the cases and the suites that
      // follow, whose own statements write rows of them under no lock.
      case Some(space: StoredVector.Text) => locked(store.db,space); try run(new Archive(store),space) finally store.db.transaction { c => Sql.exec(c,"DROP FUNCTION text_vector_test_locked() CASCADE"); () }
      case other => fail(s"the configured space of a store of the form text is $other")
    }
  }
  /** SV.R29, for every transaction of a case: a trigger of the fixture on the space's two tables refuses a row that
    * is inserted by a transaction that does not hold the lock of the row's owner in share mode at that moment. The
    * lock is the advisory lock of the key that StoredVector.Text.lock gives, as pg_locks shows one of a 64-bit key. */
  private def locked(db: Database,space: StoredVector.Text): Unit = db.transaction { c =>
    Sql.exec(c,s"""CREATE OR REPLACE FUNCTION text_vector_test_locked() RETURNS trigger LANGUAGE plpgsql AS $$$$
      DECLARE key bigint := hashtextextended('text-vectors:'||TG_ARGV[0]||':'||NEW.owner,0);
      BEGIN
        IF NOT EXISTS(SELECT 1 FROM pg_locks l WHERE l.locktype='advisory' AND l.pid=pg_backend_pid() AND l.granted AND l.mode='ShareLock' AND l.objsubid=1
            AND l.classid::bigint=((key>>32) & 4294967295) AND l.objid::bigint=(key & 4294967295)) THEN
          RAISE EXCEPTION 'a row of % written without the lock of its owner',TG_TABLE_NAME USING ERRCODE='TV001';
        END IF;
        RETURN NEW;
      END $$$$""")
    List(space.vectors,space.pieces).foreach(table => Sql.exec(c,s"CREATE TRIGGER text_vector_test_locked BEFORE INSERT ON $table FOR EACH ROW EXECUTE FUNCTION text_vector_test_locked('${space.space}')"))
  }
  private def floats(r: java.sql.ResultSet,column: Int): Vector[Float] = r.getArray(column).getArray.asInstanceOf[Array[java.lang.Float]].toVector.map(_.floatValue)
  /** The space's vector rows: owner, the text's key, the stored components. */
  private def vectors(f: Archive,space: StoredVector.Text): List[(String,String,Vector[Float])] =
    f.db.transaction(c => Sql.rows(c,s"SELECT owner,encode(text_key,'hex'),embedding::real[] FROM ${space.vectors} ORDER BY owner,text_key")(r => (r.getString(1),r.getString(2),floats(r,3))))
  /** The space's references by their chunks' generations and ordinals: the chunk's text, the owner, the key. */
  private def references(f: Archive,space: StoredVector.Text): List[(String,String,String)] =
    f.db.transaction(c => Sql.rows(c,s"SELECT ch.value->>'text',r.owner,encode(r.text_key,'hex') FROM ${space.pieces} r JOIN ch_chunks ch ON ch.id=r.chunk ORDER BY ch.generation,ch.ordinal")(r => (r.getString(1),r.getString(2),r.getString(3))))
  private def broken(f: Archive): List[String] = f.db.transaction(TextVectorInvariant.broken)
  /** `value`, below 65,520 in magnitude, rounded to the nearest 2-byte float, a tie to the even one: written out
    * here and not taken from the server. A 2-byte float below 2^-14, its smallest normal value, is a multiple of
    * 2^-24; one from there on is a number of eleven significant binary digits. */
  private def twoBytes(value: Double): Double = { val exponent=math.max(Math.getExponent(value),-14); Math.scalb(Math.rint(Math.scalb(value,10-exponent)),exponent-10) }
  /** `vector` as a space of the form `text` stores it (SV.R4 as the specification's section 17 amends it, A14), by
    * the stated rule and not by the server's function: scaled to unit length, computed in 8-byte floats; then each
    * component rounded as the stored type rounds one, to the nearest 4-byte float and that to the nearest 2-byte
    * one. */
  private def unit(vector: Seq[Double]): Vector[Float] = {
    val norm=math.sqrt(vector.map(value => value*value).sum)
    vector.map(value => twoBytes((value/norm).toFloat.toDouble).toFloat).toVector
  }
  /** Messages that are a piece each, with these texts: of the one passage `label`. */
  private def texts(label: String,values: String*): List[Message] = values.toList.zipWithIndex.map((text,position) => message(if(position==0) s"n0-$label" else s"k$position-$label",position,text))
  /** The claim of `owner`'s one queued job and its publication of one problem, each piece with the vector that `of`
    * gives its ordinal. */
  private def publication(f: Archive,owner: String,of: Int => List[Double]): (Claim,ProblemRows) = {
    val claim=ArchiveStateFixtures.claim(f.store,owner)
    val built=ProblemPublicationFixtures.oneProblem(claim)
    val vectored=new ProblemsPublication(built.chunks.zipWithIndex.map((indexed,ordinal) => indexed.copy(vector=of(ordinal))),built.passages,built.spans,built.links,built.context)
    (claim,ProblemsPublication.rows(vectored))
  }
  private def stored(f: Archive): (Int,Int) = f.db.transaction(c => Sql.one(c,"SELECT (SELECT count(*) FROM ch_chunks),(SELECT count(*) FROM ch_search_chunks)")(r => (r.getInt(1),r.getInt(2))).get)

  test("N7: a publication into a space of the form piece sends the statements of the release before the unit for its chunks with their vectors, its pieces, the parent's pieces that an append writes again, and its search rows") { archive(SpaceForm.Piece) { f =>
    val recorded=new RecordedStatements
    Using.resource(Database.withFactory(f.config,IndexProfileCatalog.current(f.config),recorded)) { db =>
      val worker=f.workerOver(new PostgresArchive(db,f.config))
      val session=f.first("a",twoPassages(200,100)); drain(worker)
      f.revise("a",session,twoPassages(260,100)); drain(worker)
      val sent=recorded.taken().map(PieceStatements.text).distinct
      def of(part: String): List[String] = sent.filter(_.contains(part))
      assertEquals(of("INSERT INTO ch_chunks"),List(PieceStatements.chunks))
      assertEquals(of("INSERT INTO ch_problem_pieces"),List(PieceStatements.pieces))
      assertEquals(of("JOIN ch_problem_pieces pc ON"),List(PieceStatements.members),"the append wrote pieces of its parent again")
      assertEquals(of("INSERT INTO ch_search_chunks"),List(PieceStatements.searchRows))
      assertEquals(f.broken,Nil)
    }
  }}

  test("SV.R6, SV.R3, SV.R5, SV.R28: a job's pieces of one text store one vector row, the accepted vector scaled to unit length and rounded to 2-byte floats (A14), and a reference each; a second session of the owner with other summaries and tags finds the rows; another owner's piece of the same text has a row of its own; no row of a piece holds a vector") { text { (f,space) =>
    val first=f.first("a",texts("alpha","one","two","one","three","two","one")); drain(f.worker)
    val keys=List("one","two","three","four").map(text => text -> StoredVector.key(text)).toMap
    assertEquals(vectors(f,space),List("one","two","three").map(text => ("a",keys(text),unit(embedding(text)))).sortBy(_._2))
    assertEquals(references(f,space),List("one","two","one","three","two","one").map(text => (text,"a",keys(text))))
    assertEquals(broken(f),Nil)
    val second=f.first("a",texts("beta","one","four")); drain(f.worker)
    assertNotEquals(f.published("a",second),f.published("a",first))
    assertEquals(vectors(f,space).map(row => (row._1,row._2)),List("one","two","three","four").map(text => ("a",keys(text))).sortBy(_._2))
    assertEquals(references(f,space).count(_._1=="one"),4)
    f.first("b",texts("alpha","one")); drain(f.worker)
    assertEquals(vectors(f,space).filter(_._2==keys("one")),List(("a",keys("one"),unit(embedding("one"))),("b",keys("one"),unit(embedding("one")))))
    assertEquals(references(f,space).count(_._2=="b"),1)
    assertEquals(broken(f),Nil)
    assertEquals(f.db.transaction(c => Sql.one(c,"SELECT count(*) FROM ch_chunks WHERE embedding IS NOT NULL")(_.getInt(1))),Some(0))
  }}

  test("SV.R6: of two pieces of one text that one batch holds with two accepted vectors the first piece's is stored, and both refer to it; a later job of the owner that was given a third vector for the text stores none") { text { (f,space) =>
    val accepted=Vector(List(1.0,0.0,0.0),List(0.0,1.0,0.0),List(0.0,0.0,1.0))
    f.archive.ingest("a",ProblemPublicationFixtures.request(List("the same text","the same text","another text")))
    val (claim,rows)=publication(f,"a",accepted)
    assert(f.archive.publishProblems(claim,rows))
    val same=StoredVector.key("the same text")
    assertEquals(references(f,space).map(row => (row._1,row._3)),List("the same text" -> same,"the same text" -> same,"another text" -> StoredVector.key("another text")))
    assertEquals(vectors(f,space).toSet,Set(("a",same,unit(accepted(0))),("a",StoredVector.key("another text"),unit(accepted(2)))))
    f.archive.ingest("a",ProblemPublicationFixtures.request(List("the same text")))
    val (later,third)=publication(f,"a",_ => List(0.0,0.6,0.8))
    assert(f.archive.publishProblems(later,third))
    assertEquals(vectors(f,space).filter(_._2==same),List(("a",same,unit(accepted(0)))))
    assertEquals(references(f,space).count(_._3==same),3)
    assertEquals(broken(f),Nil)
  }}

  test("SV.R6: two pieces of one text in two batches of one job store one vector row, the first batch's, and two references") { text { (f,space) =>
    val count=PassageStorage.rowsPerBatch+1
    f.archive.ingest("a",ProblemPublicationFixtures.request((0 until count).toList.map(i => if(i==count-1) "text 0" else s"text $i")))
    val (claim,rows)=publication(f,"a",ordinal => List(1.0,ordinal.toDouble,0.0))
    assert(f.archive.publishProblems(claim,rows))
    assertEquals((vectors(f,space).size,references(f,space).size),(count-1,count))
    assertEquals(vectors(f,space).filter(_._2==StoredVector.key("text 0")).map(_._3),List(unit(List(1.0,0.0,0.0))))
    assertEquals(broken(f),Nil)
  }}

  test("SV.R4 as amended (A14): a batch with a vector whose components are all 1e-30, and one with a component of 100,000, are stored as the unit vector of their direction: the value that the case computes itself, rounded by the stated rule, not from the function") { text { (f,space) =>
    f.archive.ingest("a",ProblemPublicationFixtures.request(List("a text","another text")))
    val claim=ArchiveStateFixtures.claim(f.store,"a")
    val built=ProblemPublicationFixtures.oneProblem(claim)
    // Each is finite and not all zero as 4-byte floats: what phase W accepts. As it was given, the 2-byte type
    // holds neither: the first would be all zero, and the second has a component beyond the type's range.
    val (small,large)=(List(1e-30,1e-30,1e-30),List(100000.0,-75000.0,0.0))
    val rows=ProblemsPublication.rows(new ProblemsPublication(List(built.chunks(0).copy(vector=small),built.chunks(1).copy(vector=large)),built.passages,built.spans,built.links,built.context))
    assert(f.archive.publishProblems(claim,rows))
    assertEquals(vectors(f,space).map(row => row._2 -> row._3).toMap,Map(StoredVector.key("a text") -> unit(small),StoredVector.key("another text") -> unit(large)))
    // The rule by hand. The directions are 1/√3 three times, and 0.8, -0.6 and 0; a 2-byte float from 0.5 to 1 is a
    // multiple of 1/2048: the nearest to 0.57735… is 1182/2048, to 0.8 it is 1638/2048, and to 0.6 it is 1229/2048.
    assertEquals((unit(small),unit(large)),(Vector.fill(3)(0.5771484375f),Vector(0.7998046875f,-0.60009765625f,0.0f)))
    assertEquals((references(f,space).size,broken(f)),(2,Nil))
  }}

  test("N12, SV.R4 as amended (A14): a batch with a vector that has a component which is not finite as a 4-byte float, and one whose components are all zero as 4-byte floats, fail the job at its publication stage as a vector of other dimensions does, and store nothing of the batch; nothing else is refused") { text { (f,space) =>
    f.archive.ingest("a",ProblemPublicationFixtures.request(List("a text","another text")))
    val claim=ArchiveStateFixtures.claim(f.store,"a")
    val built=ProblemPublicationFixtures.oneProblem(claim)
    def batch(second: List[Double]): ProblemRows = ProblemsPublication.rows(new ProblemsPublication(List(built.chunks(0),built.chunks(1).copy(vector=second)),built.passages,built.spans,built.links,built.context))
    def refused(second: List[Double]): (String,String) = {
      val error=intercept[DomainError](f.archive.publishProblems(claim,batch(second)))
      assertEquals((stored(f),vectors(f,space),references(f,space)),((0,0),Nil,Nil),second.toString)
      (error.code,error.detail)
    }
    val dimensions=refused(List(1.0,0.0))
    assertEquals(dimensions,("invalid","publication embedding"))
    // Not finite as a 4-byte float: 1e39 is finite as an 8-byte one.
    List(List(1.0,1e39,0.0),List(1.0,-1e39,0.0),List(1.0,Double.NaN,0.0),List(Double.NegativeInfinity,0.0,0.0)).foreach(vector => assertEquals(refused(vector),dimensions,vector.toString))
    // All zero as 4-byte floats: 1e-46 is not zero as an 8-byte one.
    List(List(1e-46,-1e-46,1e-46),List(0.0,0.0,0.0)).foreach(vector => assertEquals(refused(vector),dimensions,vector.toString))
    // Nothing else is refused: the smallest 4-byte float as the one component other than zero is a direction.
    val least=List(0.0,java.lang.Float.MIN_VALUE.toDouble,0.0)
    assert(f.archive.publishProblems(claim,batch(least)))
    assertEquals(vectors(f,space).filter(_._2==StoredVector.key("another text")).map(_._3),List(Vector(0.0f,1.0f,0.0f)))
    assertEquals(broken(f),Nil)
  }}

  test("SV.R4 as amended (A14): a stored vector read back equals the accepted one scaled to unit length and rounded to 2-byte floats") { text { (f,space) =>
    val random=new scala.util.Random(20261207L)
    // Of many lengths, each with components that the 2-byte type takes as they are, and rounds to zero only a zero.
    val accepted=Vector(List(3.0,4.0,0.0),List(1.0,0.5,0.25),List(-0.001,0.002,0.003))++Vector.fill(60)(List.fill(3)((if(random.nextBoolean()) 1.0 else -1.0)*(0.1+random.nextDouble())*math.pow(10,random.between(-3,4).toDouble)))
    assert(accepted.flatten.forall(value => math.abs(value)<65520 && (value==0.0 || math.abs(value)>1e-5)))
    f.archive.ingest("a",ProblemPublicationFixtures.request(accepted.indices.toList.map(place => s"text $place")))
    val (claim,rows)=publication(f,"a",accepted)
    assert(f.archive.publishProblems(claim,rows))
    val read=vectors(f,space).map(row => row._2 -> row._3).toMap
    accepted.indices.foreach(place => assertEquals(read.get(StoredVector.key(s"text $place")),Some(unit(accepted(place))),accepted(place).toString))
    assertEquals(read.size,accepted.size)
    // The rule by hand, of 3, 4, 0: 0.6 and 0.8 as 2-byte floats, 1229/2048 and 1638/2048.
    assertEquals(unit(accepted(0)),Vector(0.60009765625f,0.7998046875f,0.0f))
    // Every vector of the case is one that the cast alone would store as another value.
    assert(accepted.forall(vector => unit(vector)!=vector.map(value => twoBytes(value.toFloat.toDouble).toFloat)))
    assertEquals(broken(f),Nil)
  }}

  test("N15, SV.R7: a job on a space of the form text asks the embedding service for what a job on a space of the form piece asks: the same requests with the same inputs, for texts that are new, for texts that the owner has, and for an append that writes pieces again") {
    def asked(form: SpaceForm): List[(String,List[String])] = {
      val requests=new java.util.concurrent.ConcurrentLinkedQueue[(String,List[String])]()
      val embedder=new Embedder {
        def documents(owner: String,text: List[String]): IO[List[List[Double]]] = IO { requests.add((owner,text)); text.map(embedding) }
        def query(owner: String,text: String): IO[List[Double]] = IO.raiseError(new AssertionError("worker queried embedding"))
      }
      PostgresAdapter.database(Fixtures.config(),form) { store =>
        val f=new Archive(store)
        val worker=ModelFixtures.worker(f.archive,new Scripted,embedder,f.config,logstage.IzLogger())
        val session=f.first("a",twoPassages(200,100)); drain(worker)
        f.first("a",twoPassages(200,100)); drain(worker)
        f.revise("a",session,twoPassages(260,100)); drain(worker)
        assertEquals(f.db.transaction(c => Sql.one(c,"SELECT count(*) FROM ch_jobs WHERE state<>'Complete'")(_.getInt(1))),Some(0),form.toString)
      }
      import scala.jdk.CollectionConverters.*
      requests.asScala.toList
    }
    val piece=asked(SpaceForm.Piece)
    assert(piece.map(_._2.size).sum>=460,piece.map(_._2.size).toString)
    assertEquals(asked(SpaceForm.Text),piece)
  }

  test("SV.R8: an append writes pieces of its open passage again: each takes the reference of its parent's chunk, and a new piece of the same text as one of them refers to the same vector row; no vector is stored for a text that the owner has") { text { (f,space) =>
    // The append's last message has the text of piece 150, which the append writes again.
    val appended=twoPassages(260,100).map(m => if(m.recordIndex==259) m.copy(text="finding number 150") else m)
    val session=f.first("a",twoPassages(200,100)); drain(f.worker)
    val root=f.published("a",session)
    val before=vectors(f,space)
    assertEquals((before.size,references(f,space).size),(200,200))
    f.revise("a",session,appended); drain(f.switching)
    val version=f.published("a",session)
    assertNotEquals(version,root)
    val own=f.db.transaction(c => Sql.rows(c,s"SELECT ch.ordinal,encode(r.text_key,'hex') FROM ch_chunks ch JOIN ${space.pieces} r ON r.chunk=ch.id WHERE ch.generation=? ORDER BY ch.ordinal",version)(r => (r.getInt(1),r.getString(2))))
    // Its own chunks: beta's pieces before the cut, written again, and the pieces from the cut on.
    assert(own.map(_._1).contains(150) && own.map(_._1).contains(259) && own.size>60,own.map(_._1).toString)
    assertEquals(own.filter(row => Set(150,259)(row._1)).map(_._2).distinct,List(StoredVector.key("finding number 150")))
    assertEquals(own.forall((ordinal,key) => key==StoredVector.key(if(ordinal==259) "finding number 150" else s"finding number $ordinal")),true)
    val after=vectors(f,space)
    assertEquals(after.size,259)
    assertEquals(after.filter(row => before.exists(_._2==row._2)),before,"the rows of the first publication, as they were")
    assertEquals(broken(f),Nil)
  }}

  test("SV.R8: an append whose parent's piece has lost its own reference fails, internal, while another piece of the owner has the same text and the text's vector row is there; nothing of the batch is stored") { text { (f,space) =>
    val session=f.first("a",twoPassages(200,100)); drain(f.worker)
    val root=f.published("a",session)
    // Another session of the owner has the text of the parent's piece 150: the key's vector row stays referred to.
    f.first("a",texts("gamma","finding number 150")); drain(f.worker)
    f.revise("a",session,twoPassages(260,100))
    val piece=f.chunks(root).find(_.ordinal==150).get
    f.db.transaction(c => assertEquals(Sql.exec(c,s"DELETE FROM ${space.pieces} WHERE chunk=?",piece.id),1))
    val (rows,held)=(vectors(f,space),references(f,space))
    val fault=intercept[DomainError](f.worker.once.unsafeRunSync())
    assertEquals((fault.code,fault.detail),("internal","a published piece has no reference"))
    assertEquals(f.published("a",session),root)
    assertEquals((vectors(f,space),references(f,space)),(rows,held))
    assertEquals(broken(f).map(_.takeWhile(_!=':')),List("a served, staged or held piece without a reference"))
    f.store.breaking()
  }}

  test("SV.R6, SV.R29: two publications of one owner that write the same new texts in opposite orders of their pieces both commit, each holding the owner's lock in share mode: the keys are inserted in their order") { text { (f,space) =>
    val (low,high)=("a first text","a second text")
    assert(StoredVector.key(low)!=StoredVector.key(high))
    f.archive.ingest("a",ProblemPublicationFixtures.request(List(low,high)))
    val one=publication(f,"a",_ => List(1.0,0.0,0.0))
    f.archive.ingest("a",ProblemPublicationFixtures.request(List(high,low)))
    val other=publication(f,"a",_ => List(0.0,1.0,0.0))
    // A trigger of the fixture holds a batch before each vector row that it inserts: each batch has inserted its
    // first key, and not yet its second, when the other inserts its first.
    f.db.transaction { c =>
      Sql.exec(c,"CREATE FUNCTION text_vector_test_hold() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN PERFORM pg_sleep(0.4); RETURN NEW; END $$")
      Sql.exec(c,s"CREATE TRIGGER text_vector_test_hold BEFORE INSERT ON ${space.vectors} FOR EACH ROW EXECUTE FUNCTION text_vector_test_hold()")
    }
    // The second publication on a pool of its own: a pool's publications pass its gate one at a time.
    Using.resource(new Database(f.config,IndexProfileCatalog.current(f.config))) { second =>
      val beside=new PostgresArchive(second,f.config)
      val together=new java.util.concurrent.CyclicBarrier(2)
      def published(archive: SessionArchive,rows: (Claim,ProblemRows)): java.util.concurrent.FutureTask[Boolean] =
        UploadHooks.started("text-vector-publication") { together.await(10,java.util.concurrent.TimeUnit.SECONDS); archive.publishProblems(rows._1,rows._2) }._2
      val tasks=List(published(f.archive,one),published(beside,other))
      assertEquals(tasks.map(task => task.get(30,java.util.concurrent.TimeUnit.SECONDS)),List(true,true))
    }
    f.db.transaction { c => Sql.exec(c,s"DROP TRIGGER text_vector_test_hold ON ${space.vectors}"); Sql.exec(c,"DROP FUNCTION text_vector_test_hold()") }
    assertEquals((vectors(f,space).map(_._2).toSet,references(f,space).size),(Set(low,high).map(StoredVector.key),4))
    assertEquals(vectors(f,space).map(_._3).distinct.size,1,"both rows are of the publication whose batch inserted first")
    assertEquals(broken(f),Nil)
  }}
}
