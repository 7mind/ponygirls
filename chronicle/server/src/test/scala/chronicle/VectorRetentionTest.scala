package chronicle

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import chronicle.api.*
import io.circe.Json
import java.sql.Connection
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import scala.concurrent.duration.*
import scala.util.Using
import ProblemPassages.{Decision,Part,Point}

/** What the suites of the vector retention (docs/drafts/20261205-0100-chronicle-vector-retention-spec.md, section 4)
  * arrange and read alike: sources whose every message is a piece, the worker's scripted models, the chunks as the tables
  * hold them, and the two readings of the tables that the suites hold the server and the operator's script against: the
  * chunks that break invariant I1, and the chunks that are clearable. Both are computed here from what a view of each
  * published generation reads (GenerationRows.members), not by the statements under test. */
private[chronicle] object VectorRetentionFixtures {
  def message(id: String,position: Int,text: String): Message = Message(id,None,"user",text,None,position)
  def request(values: List[Message],source: Option[SourceIdentity],revision: Int): IngestRequest = {
    val raw=values.map(m => Json.obj("id"->Json.fromString(m.id),"text"->Json.fromString(m.text)).noSpaces+"\n").mkString
    val base=Fixtures.snapshot()
    base.copy(source=source.getOrElse(base.source),expectedRevision=revision,messages=values,files=List(RawFile("session.jsonl",Wire.hash(raw),raw)),digest=Wire.hash(raw))
  }
  /** `count` messages, each one piece with a text of its own (so a vector of its own): passage alpha, whose summary and
    * tag never change, and from message `beta` on passage beta, whose summary and tag name the window they were given in.
    * An append that adds a window changes beta's final summary: its publication writes beta's pieces before its cut
    * again, with the vectors its parent holds for them, and keeps alpha's rows. */
  def twoPassages(count: Int,beta: Int): List[Message] = (0 until count).map { p =>
    message(if(p==0) "n0-alpha" else if(p<beta) s"k$p-alpha" else if(p==beta) s"n$p-beta" else s"w$p-beta",p,s"finding number $p")
  }.toList
  /** `count` messages, each one piece of the one passage alpha. */
  def steady(count: Int): List[Message] = twoPassages(count,Int.MaxValue)
  /** Per fragment a part directed by its message's id: `n` a new passage, `k` continues with the id's label as summary and
    * tag, `w` continues with a summary and a tag that name the window. */
  final class Scripted extends ScriptedAnnotator {
    def annotate(owner: String,window: ProblemPassages.Window,previous: Option[ProblemPassages.Carry]): IO[Decision] = IO {
      var open=previous.nonEmpty
      val first=window.fragments.head.messagePosition
      val decision=Decision(window.fragments.zipWithIndex.map { (fragment,i) =>
        val (start,end)=(Point(i,0),Point(i+1,0)); val label=fragment.messageId.dropWhile(_!='-').drop(1)
        val kind=fragment.messageId.head
        val continued=open && (kind!='n' || fragment.byteStart>0); open=true
        if(kind=='w') Part(start,end,continued,s"$label w$first",List(label,s"w$first")) else Part(start,end,continued,label,List(label))
      })
      ProblemPassages.validate(window,previous.nonEmpty,decision); decision
    }
  }
  /** The same vector for the same text, another for another. */
  def embedding(text: String): List[Double] = { val h=Wire.hash(text); List(1.0,Integer.parseInt(h.take(4),16)/65536.0,Integer.parseInt(h.slice(4,8),16)/65536.0) }
  final class Vectors extends Embedder {
    def documents(owner: String,text: List[String]): IO[List[List[Double]]] = IO(text.map(embedding))
    def query(owner: String,text: String): IO[List[Double]] = IO.raiseError(new AssertionError("worker queried embedding"))
  }
  def drain(worker: Worker): Unit = while(worker.once.unsafeRunSync()) {}
  def uuid(r: java.sql.ResultSet,column: Int): UUID = r.getObject(column,classOf[UUID])

  /** A chunk as the tables hold it: its vector as text (None: no vector), and the vector of its search row (None: no
    * search row). */
  final case class Stored(id: UUID,generation: UUID,ordinal: Int,value: String,document: String,vector: Option[String],searchVector: Option[String]) {
    /** The chunk once search no longer serves it: its text as it was, no search row, no vector. */
    def unserved: Stored = copy(vector=None,searchVector=None)
    def served: Boolean = vector.nonEmpty && searchVector==vector
  }
  private val stored="SELECT ch.id,ch.generation,ch.ordinal,ch.value::text,ch.document::text,ch.embedding::text,s.embedding::text FROM ch_chunks ch LEFT JOIN ch_search_chunks s ON s.id=ch.id"
  private def read(r: java.sql.ResultSet): Stored = Stored(uuid(r,1),uuid(r,2),r.getInt(3),r.getString(4),r.getString(5),Option(r.getString(6)),Option(r.getString(7)))
  /** Every chunk, by generation, ordinal and id. */
  def chunks(c: Connection): List[Stored] = Sql.rows(c,s"$stored ORDER BY ch.generation,ch.ordinal,ch.id")(read)
  /** The chunks labelled with the generation, by ordinal and id. */
  def chunks(c: Connection,generation: UUID): List[Stored] = Sql.rows(c,s"$stored WHERE ch.generation=? ORDER BY ch.ordinal,ch.id",generation)(read)
  /** The ids of the chunks that the sources' published generations hold as their pieces: what a view of each reads. */
  def publishedPieces(c: Connection): Set[UUID] = Sql.rows(c,"SELECT published FROM ch_sources WHERE published IS NOT NULL ORDER BY id")(uuid(_,1)).flatMap { generation =>
    Sql.rows(c,s"SELECT ch.id FROM (${GenerationRows.members(GenerationRows.Kind.Piece)}) m JOIN ch_chunks ch ON ch.generation=m.origin AND ch.ordinal>=m.lo AND ch.ordinal<m.hi",generation)(uuid(_,1))
  }.toSet
  def stagedGenerations(c: Connection): Set[UUID] = Sql.rows(c,"SELECT generation FROM ch_staged_generations")(uuid(_,1)).toSet
  /** Invariant I1 (vector-retention spec E2.R3): a chunk has a vector when it has a search row, or its generation is
    * staged, or it is a piece of its source's published generation. The chunks that break it. */
  def broken(c: Connection): List[UUID] = {
    val pieces=publishedPieces(c); val staged=stagedGenerations(c)
    Sql.rows(c,"SELECT ch.id,ch.generation,EXISTS(SELECT 1 FROM ch_search_chunks s WHERE s.id=ch.id) FROM ch_chunks ch WHERE ch.embedding IS NULL ORDER BY ch.id")(r => (uuid(r,1),uuid(r,2),r.getBoolean(3)))
      .collect { case (id,generation,served) if served || staged(generation) || pieces(id) => id }
  }
  /** The clearable chunks (vector-retention spec E2.R10): those that have a vector and no search row, whose generation is
    * not staged, and that are no piece of a published generation. */
  def clearable(c: Connection): List[Stored] = {
    val pieces=publishedPieces(c); val staged=stagedGenerations(c)
    chunks(c).filter(row => row.vector.nonEmpty && row.searchVector.isEmpty && !staged(row.generation) && !pieces(row.id))
  }
  /** The statement with which the release before migration 039 wrote the search rows of a staged generation's chunks
    * (PassageStorage.writeSearchRows at ba396b417; this release has it unchanged). */
  val earlierSearchRows="INSERT INTO ch_search_chunks(id,generation,session_id,revision,profile,document,embedding,ordinal) SELECT ch.id,ch.generation,g.session_id,g.revision,g.profile,ch.document,ch.embedding,ch.ordinal FROM ch_chunks ch JOIN ch_generations g ON g.id=ch.generation WHERE g.id=? AND ch.ordinal>=? AND ch.ordinal<? ON CONFLICT DO NOTHING"
  /** The retirements of search rows that the switches of the source queued, completed as the release before migration
    * 039 completed them (PassageStorage.retireStep and retireRangeStep at ba396b417, each queue row in one statement):
    * the search rows are deleted, the vectors of their chunks stay. The lineages are retired by this release's code,
    * which that migration does not change. */
  def retireAsBefore(db: Database,session: UUID): Unit = {
    db.transaction(PassageStorage.retiringLineages(_,Some(session))).foreach(PassageStorage.retireLineage(db,_))
    db.transaction { c =>
      Sql.rows(c,"SELECT r.generation FROM ch_generation_retirements r JOIN ch_generations g ON g.id=r.generation WHERE g.session_id=? AND NOT r.payload ORDER BY r.generation",session)(uuid(_,1)).foreach { generation =>
        Sql.exec(c,"DELETE FROM ch_search_chunks t USING (SELECT id FROM ch_chunks WHERE generation=?) b WHERE t.id=b.id",generation)
        Sql.exec(c,"DELETE FROM ch_generation_retirements WHERE generation=?",generation)
      }
      Sql.rows(c,"SELECT origin,piece_lo,piece_hi FROM ch_search_retirements WHERE session_id=? ORDER BY origin,piece_lo",session)(r => (uuid(r,1),r.getInt(2),r.getInt(3))).foreach { (origin,lo,hi) =>
        Sql.exec(c,"DELETE FROM ch_search_chunks WHERE id IN(SELECT id FROM ch_chunks WHERE generation=? AND ordinal>=? AND ordinal<?)",origin,lo,hi)
        Sql.exec(c,"DELETE FROM ch_search_retirements WHERE origin=? AND piece_lo=?",origin,lo)
      }
    }
  }
  /** The id of a planted chunk: they order as their numbers do. */
  def planted(number: Int): UUID = UUID.fromString(f"00000000-0000-4000-8000-$number%012d")

  /** One emptied database of the runner with the workers of a case. */
  final class Archive(val store: PostgresStore) {
    val config: Config = store.config
    val db: Database = store.db
    val archive: PostgresArchive = store.postgres
    /** A configuration under which every publication is a root. */
    val full: Config = config.copy(indexing=config.indexing.copy(incrementalPublication=false))
    private val annotator=new Scripted; private val vectors=new Vectors
    private def stopped(archive: SessionArchive): SessionArchive = new ForwardingArchive(archive) { override def retire(c: Claim): Unit = () }
    /** The worker as the server runs it: an append continues the published generation, and a switch is followed by the
      * retirement of what it replaced. */
    val worker: Worker = ModelFixtures.worker(archive,annotator,vectors,config,logstage.IzLogger())
    /** A worker that stops after its switch: what the switch queued for retirement stays queued. */
    val switching: Worker = ModelFixtures.worker(stopped(archive),annotator,vectors,config,logstage.IzLogger())
    /** The same two for publications that are roots. */
    val rootWorker: Worker = ModelFixtures.worker(new PostgresArchive(db,full),annotator,vectors,full,logstage.IzLogger())
    val rootSwitching: Worker = ModelFixtures.worker(stopped(new PostgresArchive(db,full)),annotator,vectors,full,logstage.IzLogger())
    /** A worker over `archive` with this case's models. */
    def workerOver(archive: SessionArchive): Worker = ModelFixtures.worker(archive,annotator,vectors,config,logstage.IzLogger())
    def first(owner: String,values: List[Message]): UUID = archive.ingest(owner,request(values,None,0)).sessionId
    /** The next revision of the session: `values` in place of its head's messages. */
    def revise(owner: String,session: UUID,values: List[Message]): Unit = {
      archive.ingest(owner,request(values,Some(archive.headSnapshot(owner,session).source),archive.session(owner,session).revision)); ()
    }
    def published(owner: String,session: UUID): UUID = archive.session(owner,session).view.generationId.getOrElse(throw new AssertionError("not published"))
    def job(session: UUID): UUID = db.transaction(c => Sql.one(c,"SELECT id FROM ch_jobs WHERE session_id=? ORDER BY revision DESC LIMIT 1",session)(uuid(_,1))).get
    /** The session's head published again as a root by `worker` (a retry of its Complete job). */
    def republish(owner: String,session: UUID,worker: Worker): UUID = { archive.retry(owner,job(session)); drain(worker); published(owner,session) }
    def chunks(generation: UUID): List[Stored] = db.transaction(VectorRetentionFixtures.chunks(_,generation))
    def chunks: List[Stored] = db.transaction(VectorRetentionFixtures.chunks(_))
    /** The maintenance's retirement, as a pass runs it. */
    def retire(): Unit = store.maintenance.retire.unsafeRunSync()
    /** The queued retirements: generations (with whether a rebuild asked for their rows), lineages, ranges. */
    def queued: (List[(UUID,Boolean)],List[UUID],List[(UUID,Int,Int)]) = db.transaction { c =>
      (Sql.rows(c,"SELECT generation,payload FROM ch_generation_retirements ORDER BY generation")(r => (uuid(r,1),r.getBoolean(2))),
        Sql.rows(c,"SELECT lineage FROM ch_lineage_retirements ORDER BY lineage")(uuid(_,1)),
        Sql.rows(c,"SELECT origin,piece_lo,piece_hi FROM ch_search_retirements ORDER BY origin,piece_lo")(r => (uuid(r,1),r.getInt(2),r.getInt(3))))
    }
    val nothingQueued: (List[(UUID,Boolean)],List[UUID],List[(UUID,Int,Int)]) = (Nil,Nil,Nil)
    def broken: List[UUID] = db.transaction(VectorRetentionFixtures.broken)
    /** A generation of the session that is neither published nor staged, with chunks numbered [from, until) (their ids
      * `planted`, their ordinals their numbers) and their search rows, written by this release's own statement: what a
      * switch leaves of the generation it replaced. */
    def plant(session: UUID,from: Int,until: Int): UUID = db.transaction { c =>
      val generation=UUID.randomUUID()
      Sql.exec(c,"INSERT INTO ch_generations(id,session_id,revision,profile,passage_format,passage_count,run_id) SELECT ?,s.id,s.revision,?,'ContextAwareProblems',0,? FROM ch_sources s WHERE s.id=?",generation,config.profile,UUID.randomUUID(),session)
      Sql.exec(c,"""INSERT INTO ch_chunks(id,generation,value,document,embedding,ordinal)
        SELECT ('00000000-0000-4000-8000-'||lpad(i::text,12,'0'))::uuid,?,jsonb_build_object('text','planted finding '||i,'summary','planted summary','tags',jsonb_build_array('planted')),
          to_tsvector('english','planted'),('[1,'||(i%97)/100.0||','||(i%89)/100.0||']')::vector,i FROM generate_series(?,?) i""",generation,from,until-1)
      PassageStorage.writeSearchRows(c,generation,from,until)
      generation
    }
  }
  def archive(run: Archive => Unit): Unit = PostgresAdapter.database(Fixtures.config())(store => run(new Archive(store)))
}

/** A piece that search no longer serves keeps its text and loses its vector (vector-retention spec, section 4; migration
  * 039): the nullable column, the retirements that clear the vectors of the chunks whose search rows they delete,
  * invariant I1, the reader that meets a piece without a vector, and the locks of a retirement's unit beside a purge
  * and beside a transaction that holds one of its rows.
  *
  * PostgreSQL only: the subject is rows that no port answers (a vector is read by search and by a publication, never
  * through a port), the row locks of a unit, and the catalog. What a reader sees of a retirement is
  * StorageMaintenanceContract's and PublicationContract's, on both stores. The concurrent cases order their sessions
  * by transactions that the case holds open on connections of its own; no trigger is involved. Each case ends with the
  * count of the chunks that break I1: none, but for the one case that plants such a chunk. */
final class VectorRetentionTest extends munit.FunSuite {
  import VectorRetentionFixtures.*
  override val munitTimeout=5.minutes
  private val bound=PassageStorage.vectorRowsPerStatement
  /** The sessions of this database that wait for a lock in a statement like `like`. */
  private def waiting(f: Archive,like: String): Boolean =
    f.db.transaction(c => Sql.one(c,"SELECT count(*) FROM pg_stat_activity WHERE datname=current_database() AND wait_event_type='Lock' AND query LIKE ?",like)(_.getInt(1)).get)>0
  /** `body` on a thread of its own, which must end within the suites' patience: it may wait for no lock. */
  private def prompt[A](what: String)(body: => A): A = {
    val (_,task)=UploadHooks.started(what)(body)
    val ended=try { task.get(UploadHooks.patience.toSeconds,TimeUnit.SECONDS); true } catch { case _: java.util.concurrent.TimeoutException => false }
    assert(ended,s"$what did not return within ${UploadHooks.patience}: it waits")
    UploadHooks.outcome(task)
  }
  /** A source whose published generation replaced another one, of `pieces` pieces, by a switch whose retirement has
    * not begun: (the session, the replaced generation, its chunks before the retirement). */
  private def replaced(f: Archive,pieces: Int): (UUID,UUID,List[Stored]) = {
    val session=f.first("a",steady(pieces)); drain(f.worker)
    val generation=f.published("a",session)
    assertNotEquals(f.republish("a",session,f.rootSwitching),generation)
    val rows=f.chunks(generation)
    assert(rows.size==pieces && rows.forall(_.served),"the switch leaves the replaced generation's search rows and vectors to the retirement")
    assertEquals(f.queued._1,List((generation,false)))
    (session,generation,rows)
  }
  /** A source whose published generation is the second version of a lineage: 200 pieces published as a root and 60
    * appended by a switch whose retirement has not begun. The version superseded the root's pieces [100, 200): beta's,
    * which it wrote again up to its cut at 192, and the cut's window. (The session, the root, its chunks before the
    * retirement, the version.) */
  private def grown(f: Archive): (UUID,UUID,List[Stored],UUID) = {
    val session=f.first("a",twoPassages(200,100)); drain(f.worker)
    val root=f.published("a",session); val rows=f.chunks(root)
    assert(rows.size==200 && rows.forall(_.served))
    f.revise("a",session,twoPassages(260,100)); drain(f.switching)
    val version=f.published("a",session)
    assertEquals(f.db.transaction(c => Sql.one(c,"SELECT concat_ws('|',lineage,lineage_version) FROM ch_generations WHERE id=?",version)(_.getString(1))),Some(s"$root|1"))
    assertEquals(f.chunks(root),rows,"the switch leaves the superseded search rows and vectors to the retirement")
    assertEquals(f.queued,(Nil,Nil,List((root,100,200))))
    (session,root,rows,version)
  }
  private def left(f: Archive,session: UUID): List[Int] = f.db.transaction(c => List(
    "SELECT count(*) FROM ch_chunks ch JOIN ch_generations g ON g.id=ch.generation WHERE g.session_id=?","SELECT count(*) FROM ch_search_chunks WHERE session_id=?",
    "SELECT count(*) FROM ch_generations WHERE session_id=?","SELECT count(*) FROM ch_jobs WHERE session_id=?","SELECT count(*) FROM ch_revisions WHERE session_id=?")
    .map(sql => Sql.one(c,sql,session)(_.getInt(1)).get))
  /** What an explicit view of the session reads: its chunk, passage and span pages. */
  private def reads(f: Archive,owner: String,session: UUID,view: ContentView): List[String] = {
    def encode(result: Result): String = Wire.encode(Result.codecJson,result).noSpaces
    val passages=f.archive.passages(owner,session,0,100,Some(view))
    (0 until f.archive.pageChunks(owner,session,0,1,Some(view)).total by 50).map(offset => encode(Result.Chunks(f.archive.pageChunks(owner,session,offset,50,Some(view))))).toList++
      List(encode(Result.Passages(passages)))++passages.passages.map(passage => encode(Result.PassageSpans(f.archive.passageSpans(owner,session,passage.id,0,100,Some(view)))))
  }

  test("E2.R1: a start makes ch_chunks.embedding nullable, on a database that the release before it left and on a new one, and a second start leaves it so") {
    OwnedDatabase.created("vector_retention")(config => OwnedDatabase.service(config) { db =>
      def column(): (Boolean,Int) = db.transaction(c => Sql.one(c,"SELECT a.attnotnull,(SELECT count(*)::int FROM ch_schema_migrations WHERE version=39) FROM pg_attribute a WHERE a.attrelid='ch_chunks'::regclass AND a.attname='embedding'")(r => (r.getBoolean(1),r.getInt(2))).get)
      db.initialize()
      assertEquals(column(),(false,1),"a new database")
      // The column as the release before migration 039 leaves it.
      db.transaction { c => Sql.exec(c,"ALTER TABLE ch_chunks ALTER COLUMN embedding SET NOT NULL"); Sql.exec(c,"DELETE FROM ch_schema_migrations WHERE version=39") }
      assertEquals(column(),(true,0))
      db.initialize()
      assertEquals(column(),(false,1),"a database of the release before")
      db.initialize()
      assertEquals(column(),(false,1),"a second start")
    })
  }
  test("E2.R1: the migration's text, executed alone on a database whose column is nullable already, beside a connection that keeps ch_chunks in an open read, ends without a wait under a lock timeout of 250 ms; the same ALTER without its guard does not") { archive { f =>
    val migration=Using.resource(getClass.getResourceAsStream("/039_chunk_vector_nullable.sql"))(stream => Using.resource(scala.io.Source.fromInputStream(stream))(_.mkString))
    def execute(c: Connection,sql: String): Unit = Using.resource(c.createStatement())(statement => { statement.execute(sql); () })
    OwnedDatabase.connected(f.config) { reader =>
      reader.setAutoCommit(false)
      assertEquals(Sql.one(reader,"SELECT count(*) FROM ch_chunks")(_.getInt(1)),Some(0))
      OwnedDatabase.connected(f.config) { start =>
        execute(start,"SET lock_timeout='250ms'")
        execute(start,migration)
        // The arrangement does stop a statement that asks for the table's lock.
        val unguarded=intercept[java.sql.SQLException](execute(start,"ALTER TABLE ch_chunks ALTER COLUMN embedding DROP NOT NULL"))
        assertEquals(unguarded.getSQLState,"55P03")
      }
      reader.rollback()
    }
    assertEquals(f.broken,Nil)
  }}

  test("E2.R6: a root replaces a generation: after the retirement no chunk of the replaced generation has a search row or a vector, and its id, generation, value, document and ordinal are what they were; every chunk of the published generation has the vector of its search row; a view of the replaced generation reads as before") { archive { f =>
    val session=f.first("a",steady(20)); drain(f.worker)
    val replaced=f.published("a",session); val view=f.archive.session("a",session).view
    val before=f.chunks(replaced); val read=reads(f,"a",session,view)
    assert(before.size==20 && before.forall(_.served) && before.map(_.vector).distinct.size==20,before.toString)
    val replacing=f.republish("a",session,f.rootSwitching)
    assertNotEquals(replacing,replaced)
    assertEquals(f.chunks(replaced),before,"the switch changes no row of the generation it replaces")
    f.retire()
    assertEquals(f.chunks(replaced),before.map(_.unserved))
    val own=f.chunks(replacing)
    assert(own.size==20 && own.forall(_.served),own.toString)
    assertEquals(own.map(_.vector),before.map(_.vector),"the same texts, the same vectors")
    assertEquals(reads(f,"a",session,view),read)
    assertEquals(f.queued,f.nothingQueued)
    assertEquals(f.broken,Nil)
  }}
  test("E2.R6: a root replaces a lineage of three versions: the chunks of every origin lose their vectors and keep their text, by the worker's own retirement") { archive { f =>
    val session=f.first("a",twoPassages(200,100)); drain(f.worker)
    List(260,300).foreach { count => f.revise("a",session,twoPassages(count,100)); drain(f.worker) }
    val lineage=f.db.transaction(c => Sql.rows(c,"SELECT g.id FROM ch_generations g JOIN ch_generations p ON p.lineage=g.lineage JOIN ch_sources s ON s.published=p.id WHERE s.id=? ORDER BY g.lineage_version",session)(uuid(_,1)))
    assertEquals(lineage.size,3)
    val before=lineage.flatMap(f.chunks)
    // The versions' own retirements took the vectors of the ranges they superseded; the pieces the published version holds are served.
    val held=f.db.transaction(publishedPieces)
    assert(before.forall(row => if(held(row.id)) row.served else row==row.unserved) && held.size==300 && before.size>300,s"${before.size} chunks, ${held.size} held")
    val replacing=f.republish("a",session,f.rootWorker)
    assert(!lineage.contains(replacing))
    assertEquals(lineage.flatMap(f.chunks),before.map(_.unserved))
    val own=f.chunks(replacing)
    assert(own.size==300 && own.forall(_.served),own.toString)
    assertEquals(f.queued,f.nothingQueued)
    assertEquals(f.broken,Nil)
  }}
  test("E2.R6, E2.R8: a unit clears at most vectorRowsPerStatement chunks: a generation of one more than the bound needs two units, and a third finds no chunk and ends the retirement") { archive { f =>
    val session=f.first("a",steady(3)); drain(f.worker)
    val old=f.plant(session,1,bound+2)
    f.db.transaction(c => Sql.exec(c,"INSERT INTO ch_generation_retirements(generation,payload) VALUES(?,false)",old))
    val before=f.chunks(old)
    assert(before.size==bound+1 && before.forall(_.served))
    val first=f.db.transaction(PassageStorage.retireStep(_,old,PassageStorage.Retirement.start))
    assertEquals(first,Some(PassageStorage.Retirement(planted(bound),false)))
    assertEquals(f.chunks(old),before.map(row => if(row.id==planted(bound+1)) row else row.unserved))
    assertEquals(f.broken,Nil)
    val second=f.db.transaction(PassageStorage.retireStep(_,old,first.get))
    assertEquals(second,Some(PassageStorage.Retirement(planted(bound+1),false)))
    assertEquals(f.chunks(old),before.map(_.unserved))
    assertEquals(f.queued._1,List((old,false)))
    assertEquals(f.db.transaction(PassageStorage.retireStep(_,old,second.get)),None)
    assertEquals(f.queued,f.nothingQueued)
    assertEquals(f.broken,Nil)
  }}
  test("E2.R7, E2.R8: a unit of a superseded range clears at most vectorRowsPerStatement ordinals: a range of one more than the bound needs two units") { archive { f =>
    val session=f.first("a",steady(3)); drain(f.worker)
    val origin=f.plant(session,0,bound+2)
    // The range [0, bound+1) of the origin's pieces; the piece after it is outside every unit.
    f.db.transaction(c => Sql.exec(c,"INSERT INTO ch_search_retirements(session_id,origin,piece_lo,piece_hi) VALUES(?,?,0,?)",session,origin,bound+1))
    val before=f.chunks(origin)
    val first=f.db.transaction(PassageStorage.retireRangeStep(_,origin,0))
    assertEquals(first,Some(bound))
    assertEquals(f.chunks(origin),before.map(row => if(row.ordinal>=bound) row else row.unserved))
    assertEquals(f.queued._3,List((origin,bound,bound+1)))
    assertEquals(f.broken,Nil)
    assertEquals(f.db.transaction(PassageStorage.retireRangeStep(_,origin,bound)),None)
    assertEquals(f.chunks(origin),before.map(row => if(row.ordinal>bound) row else row.unserved))
    assertEquals(f.queued,f.nothingQueued)
    assertEquals(f.broken,Nil)
  }}
  test("E2.R8: a unit that clears vectors works on 1,250 chunks; the other statements of a generation's rows keep their 10,000") {
    assertEquals((PassageStorage.vectorRowsPerStatement,PassageStorage.rowsPerStatement),(1250,10000))
  }
  test("E2.R6: a retirement interrupted between two units: the chunks of the finished unit have neither search row nor vector, the others have both; continued by a later pass, none has either") { archive { f =>
    val session=f.first("a",steady(3)); drain(f.worker)
    val old=f.plant(session,1,bound+8)
    f.db.transaction(c => Sql.exec(c,"INSERT INTO ch_generation_retirements(generation,payload) VALUES(?,false)",old))
    val before=f.chunks(old)
    assert(f.db.transaction(PassageStorage.retireStep(_,old,PassageStorage.Retirement.start)).nonEmpty)
    assertEquals(f.chunks(old),before.map(row => if(row.ordinal>bound) row else row.unserved))
    assertEquals((f.queued._1,f.broken),(List((old,false)),Nil))
    f.retire()
    assertEquals(f.chunks(old),before.map(_.unserved))
    assertEquals(f.queued,f.nothingQueued)
    assertEquals(f.broken,Nil)
  }}
  test("E2.R6: a retirement that the previous release began (the search rows of its first units gone, their vectors there, the retirement still queued) is finished: every chunk of the generation is cleared") { archive { f =>
    val (_,generation,before)=replaced(f,12)
    // One unit of the release before migration 039, of five chunks (PassageStorage.retireStep at ba396b417).
    assertEquals(f.db.transaction(c => Sql.exec(c,"DELETE FROM ch_search_chunks t USING (SELECT id FROM ch_chunks WHERE generation=? ORDER BY id LIMIT 5) b WHERE t.id=b.id",generation)),5)
    val began=f.chunks(generation)
    assertEquals((began.count(row => row.vector.nonEmpty && row.searchVector.isEmpty),began.count(_.served)),(5,7))
    f.retire()
    assertEquals(f.chunks(generation),before.map(_.unserved))
    assertEquals(f.queued,f.nothingQueued)
    assertEquals(f.broken,Nil)
  }}
  test("E2.R6: a chunk of a replaced generation that has a search row and no vector (I1 broken, planted by SQL) loses its search row, and its row is not written again") { archive { f =>
    val (_,generation,before)=replaced(f,12)
    val planted=before(4)
    assertEquals(f.db.transaction(c => Sql.exec(c,"UPDATE ch_chunks SET embedding=NULL WHERE id=?",planted.id)),1)
    assertEquals(f.broken,List(planted.id))
    def version(): Option[String] = f.db.transaction(c => Sql.one(c,"SELECT concat_ws('|',ctid,xmin) FROM ch_chunks WHERE id=?",planted.id)(_.getString(1)))
    val written=version()
    f.retire()
    assertEquals(f.chunks(generation),before.map(_.unserved))
    assertEquals(version(),written)
    assertEquals(f.queued,f.nothingQueued)
    assertEquals(f.broken,Nil)
  }}
  test("E2.R6: a call on a generation whose chunks are done locks no row and writes none") { archive { f =>
    val (_,generation,before)=replaced(f,12)
    f.retire()
    assertEquals(f.chunks(generation),before.map(_.unserved))
    def versions(): List[String] = f.db.transaction(c => Sql.rows(c,"SELECT concat_ws('|',id,ctid,xmin,xmax) FROM ch_chunks WHERE generation=? ORDER BY id",generation)(_.getString(1)))
    val done=versions()
    f.db.transaction(c => Sql.exec(c,"INSERT INTO ch_generation_retirements(generation,payload) VALUES(?,false)",generation))
    f.retire()
    assertEquals(versions(),done)
    assertEquals(f.queued,f.nothingQueued)
    assertEquals(f.broken,Nil)
  }}
  test("E2.R6: a retirement queued for a generation that is published, or staged, changes no row of it") { archive { f =>
    val session=f.first("a",steady(12)); drain(f.worker)
    val published=f.published("a",session)
    // A publication of another source stopped before its search rows: its generation is staged, with its chunks.
    f.archive.ingest("b",request(steady(4),None,0))
    val claim=ArchiveStateFixtures.claim(f.store,"b")
    f.store.failing(StoreFault(StoreOperation.SearchEntries(0),StorageFailureClass.DeadlineExceeded,FaultEffect.Refused,1))
    intercept[StorageFailure](f.store.archive.publishProblems(claim,ProblemsPublication.rows(ProblemPublicationFixtures.oneProblem(claim))))
    val staged=f.store.staged(claim.jobId).getOrElse(fail("the stopped publication staged nothing"))
    val before=f.chunks
    assert(f.chunks(published).forall(_.served) && f.chunks(staged).nonEmpty && f.chunks(staged).forall(row => row.vector.nonEmpty && row.searchVector.isEmpty),before.toString)
    f.db.transaction(c => Sql.exec(c,"INSERT INTO ch_generation_retirements(generation,payload) VALUES(?,false),(?,false)",published,staged))
    f.retire()
    assertEquals(f.chunks,before)
    assertEquals(f.queued,f.nothingQueued)
    assertEquals(f.broken,Nil)
  }}
  test("E2.R6: an explicit rebuild's retirement deletes the chunks of the generations it retires, as before") { archive { f =>
    val session=f.first("a",steady(12)); drain(f.worker)
    val old=f.published("a",session)
    Fixtures.rebuild(f.db,"a"); drain(f.switching)
    val rebuilt=f.published("a",session)
    assertEquals((f.queued._1,f.chunks(old).size),(List((old,true)),12))
    f.retire()
    assertEquals((f.chunks(old),f.chunks(rebuilt).count(_.served)),(Nil,12))
    assertEquals(f.queued,f.nothingQueued)
    assertEquals(f.broken,Nil)
  }}

  test("E2.R7: an incremental version: the parent's pieces it supersedes lose their vectors with their search rows; the pieces it keeps of the parent keep both; the pieces it wrote again carry the parent's vectors") { archive { f =>
    val (_,root,parent,version)=grown(f)
    f.retire()
    assertEquals(f.chunks(root),parent.map(row => if(row.ordinal<100) row else row.unserved))
    val own=f.chunks(version)
    assertEquals(own.map(_.ordinal),(100 until 260).toList)
    assert(own.forall(_.served),own.toString)
    // The parent's pieces of beta before the cut, written again under the version's ids with the parent's vectors.
    assertEquals(own.filter(_.ordinal<192).map(row => row.ordinal -> row.vector),parent.filter(row => row.ordinal>=100 && row.ordinal<192).map(row => row.ordinal -> row.vector))
    assert(own.map(_.id).intersect(parent.map(_.id)).isEmpty)
    assertEquals(f.queued,f.nothingQueued)
    assertEquals(f.broken,Nil)
  }}

  test("E2.R7: in a superseded range a chunk whose search row is gone already loses its vector, and one that has a search row and no vector (I1 broken, planted by SQL) loses its search row and is not written again") { archive { f =>
    val session=f.first("a",steady(3)); drain(f.worker)
    val origin=f.plant(session,0,12)
    f.db.transaction(c => Sql.exec(c,"INSERT INTO ch_search_retirements(session_id,origin,piece_lo,piece_hi) VALUES(?,?,0,12)",session,origin))
    val before=f.chunks(origin)
    assert(before.size==12 && before.forall(_.served))
    val (unserved,planted)=(before(3),before(7))
    assertEquals(f.db.transaction(c => Sql.exec(c,"DELETE FROM ch_search_chunks WHERE id=?",unserved.id)),1)
    assertEquals(f.db.transaction(c => Sql.exec(c,"UPDATE ch_chunks SET embedding=NULL WHERE id=?",planted.id)),1)
    assertEquals(f.broken,List(planted.id))
    def version(): Option[String] = f.db.transaction(c => Sql.one(c,"SELECT concat_ws('|',ctid,xmin) FROM ch_chunks WHERE id=?",planted.id)(_.getString(1)))
    val written=version()
    f.retire()
    assertEquals(f.chunks(origin),before.map(_.unserved))
    assertEquals(version(),written)
    assertEquals(f.queued,f.nothingQueued)
    assertEquals(f.broken,Nil)
  }}

  test("E2.R17: a unit beside a purge that holds its chunks waits for nothing: every chunk is passed over, no search row and no vector changes, the retirement stays queued, and the purge completes") { archive { f =>
    val (session,generation,before)=replaced(f,12)
    val purge=OwnedDatabase.connected(f.config) { holder =>
      holder.setAutoCommit(false)
      assertEquals(Sql.one(holder,"SELECT 1 FROM ch_search_chunks WHERE id=? FOR KEY SHARE",before.head.id)(_.getInt(1)),Some(1))
      // The purge's first deletion deletes every chunk of the source and waits, inside its cascade, for that search row.
      val (_,purging)=UploadHooks.started("vector-retention-purge")(f.store.purge(session))
      assert(UploadHooks.await(waiting(f,"DELETE FROM ch_chunks%") || purging.isDone) && !purging.isDone,"the purge does not wait inside its first deletion")
      prompt("the maintenance's retirement beside the purge")(f.retire())
      assert(!purging.isDone && waiting(f,"DELETE FROM ch_chunks%"),"the purge still waits")
      assertEquals(f.chunks(generation),before)
      assertEquals(f.queued._1,List((generation,false)))
      assertEquals(f.broken,Nil)
      holder.commit()
      purging
    }
    UploadHooks.outcome(purge)
    assertEquals(left(f,session),List(0,0,0,0,0))
    assertEquals(f.queued,f.nothingQueued)
    assertEquals(f.broken,Nil)
  }}
  test("E2.R17: a purge beside a unit waits for it and completes: nothing of the source is left") { archive { f =>
    val (session,generation,before)=replaced(f,12)
    val purge=f.db.transaction { unit =>
      // A unit's statements in a transaction that the case keeps open: the lock of the retirement's row, then the statement of E2.R6.
      assert(PassageStorage.retireStep(unit,generation,PassageStorage.Retirement.start).nonEmpty,"the unit took the generation's chunks")
      assertEquals(VectorRetentionFixtures.chunks(unit,generation),before.map(_.unserved))
      val (_,purging)=UploadHooks.started("vector-retention-purge")(f.store.purge(session))
      assert(UploadHooks.await(waiting(f,"DELETE FROM ch_chunks%") || purging.isDone) && !purging.isDone,"the purge does not wait for the unit")
      purging
    }
    UploadHooks.outcome(purge)
    assertEquals(left(f,session),List(0,0,0,0,0))
    assertEquals(f.queued,f.nothingQueued)
    assertEquals(f.broken,Nil)
  }}
  test("E2.R17: a chunk that another transaction holds is passed over and taken by the next call: every other chunk of the generation is done, the held one keeps its search row and its vector, and the retirement stays queued until the call that passes over none") { archive { f =>
    val (_,generation,before)=replaced(f,12)
    val held=before(5)
    OwnedDatabase.connected(f.config) { holder =>
      holder.setAutoCommit(false)
      assertEquals(Sql.one(holder,"SELECT 1 FROM ch_chunks WHERE id=? FOR UPDATE",held.id)(_.getInt(1)),Some(1))
      prompt("the retirement beside a held chunk")(f.retire())
      assertEquals(f.chunks(generation),before.map(row => if(row.id==held.id) row else row.unserved))
      assertEquals(f.queued._1,List((generation,false)))
      assertEquals(f.broken,Nil)
      holder.rollback()
    }
    f.retire()
    assertEquals(f.chunks(generation),before.map(_.unserved))
    assertEquals(f.queued,f.nothingQueued)
    assertEquals(f.broken,Nil)
  }}
  test("E2.R17: a chunk whose search row another transaction holds is passed over and taken by the next call: it keeps its search row and its vector meanwhile") { archive { f =>
    val (_,generation,before)=replaced(f,12)
    val held=before(5)
    OwnedDatabase.connected(f.config) { holder =>
      holder.setAutoCommit(false)
      assertEquals(Sql.one(holder,"SELECT 1 FROM ch_search_chunks WHERE id=? FOR KEY SHARE",held.id)(_.getInt(1)),Some(1))
      prompt("the retirement beside a held search row")(f.retire())
      assertEquals(f.chunks(generation),before.map(row => if(row.id==held.id) row else row.unserved))
      assertEquals(f.queued._1,List((generation,false)))
      assertEquals(f.broken,Nil)
      holder.commit()
    }
    f.retire()
    assertEquals(f.chunks(generation),before.map(_.unserved))
    assertEquals(f.queued,f.nothingQueued)
    assertEquals(f.broken,Nil)
  }}
  test("E2.R17: a superseded range: a chunk that another transaction holds, and then one whose search row it holds, is passed over; the range's row is unchanged after such a call; the call that passes over none ends the range") { archive { f =>
    val (_,root,parent,_)=grown(f)
    val held=parent(150)
    def passedOver(): Unit = {
      assertEquals(f.chunks(root),parent.map(row => if(row.ordinal<100 || row.id==held.id) row else row.unserved))
      assertEquals(f.queued,(Nil,Nil,List((root,100,200))))
      assertEquals(f.broken,Nil)
    }
    OwnedDatabase.connected(f.config) { holder =>
      holder.setAutoCommit(false)
      assertEquals(Sql.one(holder,"SELECT 1 FROM ch_chunks WHERE id=? FOR UPDATE",held.id)(_.getInt(1)),Some(1))
      prompt("the range's retirement beside a held chunk")(f.retire())
      passedOver()
      holder.rollback()
      assertEquals(Sql.one(holder,"SELECT 1 FROM ch_search_chunks WHERE id=? FOR KEY SHARE",held.id)(_.getInt(1)),Some(1))
      prompt("the range's retirement beside a held search row")(f.retire())
      passedOver()
      holder.commit()
    }
    f.retire()
    assertEquals(f.chunks(root),parent.map(row => if(row.ordinal<100) row else row.unserved))
    assertEquals(f.queued,f.nothingQueued)
    assertEquals(f.broken,Nil)
  }}

  /** A source of 200 pieces published as a root, and its append of 60 queued: the append's publication reads the root's
    * pieces of beta before its cut, from piece 100 on. (The session, the root.) */
  private def appended(f: Archive): (UUID,UUID) = {
    val session=f.first("a",twoPassages(200,100)); drain(f.worker)
    val root=f.published("a",session)
    f.revise("a",session,twoPassages(260,100))
    (session,root)
  }
  test("E2.R4: an incremental publication whose parent was replaced and cleared fails stale-claim at its publication stage, and its next attempt publishes") { archive { f =>
    val (source,root)=appended(f)
    val planted=new AtomicBoolean(false)
    // Between the attempt's choice of its parent and its publication the parent is replaced, by SQL: another generation
    // is the source's published one, and the parent's search rows and vectors are gone, as its retirement leaves them.
    val replacing=new ForwardingArchive(f.archive) {
      override def publicationParent(c: Claim): Option[PublicationParent] = {
        val parent=super.publicationParent(c)
        if(planted.compareAndSet(false,true)) f.db.transaction { x =>
          assertEquals(parent.map(_.generation),Some(root))
          val replacement=UUID.randomUUID()
          Sql.exec(x,"INSERT INTO ch_generations(id,session_id,revision,profile,passage_format,passage_count,run_id) SELECT ?,session_id,revision,profile,'ContextAwareProblems',0,? FROM ch_generations WHERE id=?",replacement,UUID.randomUUID(),root)
          Sql.exec(x,"UPDATE ch_sources SET published=? WHERE id=?",replacement,source)
          Sql.exec(x,"DELETE FROM ch_search_chunks WHERE generation=?",root)
          Sql.exec(x,"UPDATE ch_chunks SET embedding=NULL WHERE generation=?",root)
        }
        parent
      }
    }
    val worker=f.workerOver(replacing)
    assert(worker.once.unsafeRunSync())
    assert(planted.get)
    val failed=f.store.job(f.job(source))
    assertEquals((failed.state,failed.attempts,failed.error,failed.stage),(JobState.Queued,1,Some("stale-claim"),Some(IndexingStage.Publication)))
    assertEquals(f.broken,Nil,"the parent is neither published nor served")
    drain(worker)
    val published=f.published("a",source)
    assertEquals(f.store.job(f.job(source)).state,JobState.Complete)
    val own=f.chunks(published)
    assert(own.size==260 && own.forall(_.served),own.toString)
    assertEquals(f.chunks(root).count(_.vector.nonEmpty),0)
    assertEquals(f.broken,Nil)
  }}
  test("E2.R4: a published parent's piece without a vector is an internal fault, and the count of the chunks that break I1 is that one piece") { archive { f =>
    val (session,root)=appended(f)
    val piece=f.chunks(root).find(_.ordinal==100).get
    assertEquals(f.broken,Nil)
    f.db.transaction(c => assertEquals(Sql.exec(c,"UPDATE ch_chunks SET embedding=NULL WHERE id=?",piece.id),1))
    val fault=intercept[DomainError](f.worker.once.unsafeRunSync())
    assertEquals((fault.code,fault.detail),("internal","a published piece has no vector"))
    assertEquals(f.published("a",session),root)
    assertEquals(f.broken,List(piece.id))
  }}

  test("E2.R16: the statements of the release before migration 039 (the search rows of a staged generation, the parent's pieces of an incremental publication, the exact search) answer as before on a database whose unserved vectors are cleared") { archive { f =>
    // A lineage with superseded ranges, a replaced generation, and a publication stopped before its search rows: their
    // retirements are queued and not run, so no vector is cleared yet.
    val (session,root,_,version)=grown(f)
    val other=f.first("a",steady(20)); drain(f.worker)
    f.republish("a",other,f.rootSwitching)
    f.archive.ingest("b",request(steady(4),None,0))
    val claim=ArchiveStateFixtures.claim(f.store,"b")
    f.store.failing(StoreFault(StoreOperation.SearchEntries(0),StorageFailureClass.DeadlineExceeded,FaultEffect.Refused,1))
    intercept[StorageFailure](f.store.archive.publishProblems(claim,ProblemsPublication.rows(ProblemPublicationFixtures.oneProblem(claim))))
    val staged=f.store.staged(claim.jobId).getOrElse(fail("the stopped publication staged nothing"))
    val revision=f.archive.session("a",session).revision
    /** The search rows that the earlier release's statement writes for the staged chunks, in a transaction that is rolled back. */
    def searchRows(): List[String] = f.db.transaction { c =>
      val point=c.setSavepoint()
      Sql.exec(c,earlierSearchRows,staged,0,Int.MaxValue)
      val written=Sql.rows(c,"SELECT concat_ws('|',ordinal,embedding::text) FROM ch_search_chunks WHERE generation=? ORDER BY ordinal",staged)(_.getString(1))
      c.rollback(point); written
    }
    /** The parent's pieces as the earlier release's `members` read them: the statement, which this release has unchanged, and that release's reading of a row's vector. */
    def members(): List[(Int,Vector[Double])] = f.db.transaction { c =>
      val query=PassageStorage.membersQuery(root,session,revision,0L,260L)
      Sql.rows(c,query.sql,query.args*)(r => (r.getInt(1),r.getString(3).stripPrefix("[").stripSuffix("]").split(',').toVector.map(_.toDouble)))
    }
    def exact(): List[String] = List(SearchMode.Semantic,SearchMode.Hybrid).map(mode =>
      Wire.encode(Result.codecJson,Result.Search(f.store.search.searchLegacy("a",SearchQuery("finding number",mode,SearchFilter(None,None,None,None,Nil),10,0),Some(embedding("finding number 7"))))).noSpaces)
    val before=(searchRows(),members(),exact())
    assert(before._1.size==f.chunks(staged).size && before._2.map(_._1)==(0 until 260).toList && before._3.forall(_.contains(session.toString)),before.toString)
    assertEquals(f.chunks.count(_.vector.isEmpty),0)
    f.retire()
    assertEquals(f.db.transaction(clearable),Nil)
    assertEquals(f.chunks.count(_.vector.isEmpty),120,"the superseded range and the replaced generation")
    assertEquals((searchRows(),members(),exact()),before)
    assertEquals(f.published("a",session),version)
    assertEquals(f.broken,Nil)
  }}
}
