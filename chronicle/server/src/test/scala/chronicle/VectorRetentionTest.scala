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
  * chunks that break invariant I1, and the chunks that are clearable. Both are computed here from what the sources'
  * published generations hold (`publishedPieces`: what a view of each reads, GenerationRows.members, and each one's own
  * chunks), reached from the sources' `published` pointers alone, not by the statements under test. */
private[chronicle] object VectorRetentionFixtures {
  import munit.Assertions.{assert,assertEquals,fail,intercept}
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
    * search row). The vector is read where the chunk's space keeps it
    * (docs/drafts/20261205-2200-chronicle-distinct-vectors-spec.md, SV.R5, SV.R26). Of a space of the form `piece`
    * that is the chunk's row, and its search row's. Of one of the form `text` it is the vector of the chunk's owner and
    * text that the chunk's reference names: a chunk without a reference has none, and its search row, which holds no
    * vector of its own, has the chunk's. So a chunk is [[served]] when it has a vector and a search row, and
    * [[unserved]] when it has neither, in both forms. */
  final case class Stored(id: UUID,generation: Option[UUID],ordinal: Int,value: String,document: String,vector: Option[String],searchVector: Option[String]) {
    /** The chunk once search no longer serves it: its text as it was, no search row, no vector. */
    def unserved: Stored = copy(vector=None,searchVector=None)
    def served: Boolean = vector.nonEmpty && searchVector==vector
  }
  private def stored(c: Connection): String = {
    val referred=TextVectorInvariant.registered(c).filter(TextVectorInvariant.established(c,_)).map(PostgresAdapter.vectorText(_,"ch"))
    val (vector,searchVector)=if(referred.isEmpty) ("ch.embedding::text","s.embedding::text") else
      (("ch.embedding::text"::referred).mkString("coalesce(",",",")"),s"CASE WHEN s.id IS NULL THEN NULL ELSE ${("s.embedding::text"::referred).mkString("coalesce(",",",")")} END")
    s"SELECT ch.id,ch.generation,ch.ordinal,ch.value::text,ch.document::text,$vector,$searchVector FROM ch_chunks ch LEFT JOIN ch_search_chunks s ON s.id=ch.id"
  }
  private def read(r: java.sql.ResultSet): Stored = Stored(uuid(r,1),Option(uuid(r,2)),r.getInt(3),r.getString(4),r.getString(5),Option(r.getString(6)),Option(r.getString(7)))
  /** Every chunk, by generation, ordinal and id. */
  def chunks(c: Connection): List[Stored] = Sql.rows(c,s"${stored(c)} ORDER BY ch.generation,ch.ordinal,ch.id")(read)
  /** The chunks labelled with the generation, by ordinal and id. */
  def chunks(c: Connection,generation: UUID): List[Stored] = Sql.rows(c,s"${stored(c)} WHERE ch.generation=? ORDER BY ch.ordinal,ch.id",generation)(read)
  /** The ids of the chunks that the sources' published generations hold (vector-retention spec E2.R18): for every
    * `published` pointer of a source, whichever source's generation it names, what a view of that generation reads as
    * its pieces (the chunks of the origins of its valid piece segments, whichever source they are of), and the
    * generation's own chunks. */
  def publishedPieces(c: Connection): Set[UUID] = Sql.rows(c,"SELECT published FROM ch_sources WHERE published IS NOT NULL ORDER BY id")(uuid(_,1)).flatMap { generation =>
    Sql.rows(c,s"SELECT ch.id FROM (${GenerationRows.members(GenerationRows.Kind.Piece)}) m JOIN ch_chunks ch ON ch.generation=m.origin AND ch.ordinal>=m.lo AND ch.ordinal<m.hi",generation)(uuid(_,1))++
      Sql.rows(c,"SELECT id FROM ch_chunks WHERE generation=?",generation)(uuid(_,1))
  }.toSet
  def stagedGenerations(c: Connection): Set[UUID] = Sql.rows(c,"SELECT generation FROM ch_staged_generations")(uuid(_,1)).toSet
  /** Invariant I1 (vector-retention spec E2.R3): a chunk has a vector when it has a search row, or its generation is
    * staged, or a source's published generation holds it. The chunks that break it. It is of the chunks whose space
    * stores a vector in a chunk's row: a chunk of a space of the form `text` has none, and its invariant is I1T
    * (TextVectorInvariant.broken). */
  def broken(c: Connection): List[UUID] = {
    val pieces=publishedPieces(c); val staged=stagedGenerations(c)
    Sql.rows(c,"""SELECT ch.id,ch.generation,EXISTS(SELECT 1 FROM ch_search_chunks s WHERE s.id=ch.id) FROM ch_chunks ch WHERE ch.embedding IS NULL
      AND NOT EXISTS(SELECT 1 FROM ch_generations g JOIN ch_index_profiles p ON p.profile=g.profile JOIN ch_embedding_spaces e ON e.id=p.embedding_space WHERE g.id=ch.generation AND e.vector_form='text')
      ORDER BY ch.id""")(r => (uuid(r,1),Option(uuid(r,2)),r.getBoolean(3)))
      .collect { case (id,generation,served) if served || generation.exists(staged) || pieces(id) => id }
  }
  /** The clearable chunks (vector-retention spec E2.R10): those of a generation that have a vector and no search row,
    * whose generation is not staged, and that no source's published generation holds. A chunk without a generation is
    * never clearable. */
  def clearable(c: Connection): List[Stored] = {
    val pieces=publishedPieces(c); val staged=stagedGenerations(c)
    chunks(c).filter(row => row.vector.nonEmpty && row.searchVector.isEmpty && row.generation.exists(generation => !staged(generation)) && !pieces(row.id))
  }
  /** The statement with which the release before migration 039 wrote the search rows of a staged generation's chunks
    * (PassageStorage.writeSearchRows at ba396b417; this release's no longer names the old `document` column). */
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
    /** What the passes of the case say of the retirements that they leave queued: the maintenance's retirement and the
      * retirement of `rootLogging`'s archive write here. */
    val log=new WorkerLog
    /** A worker of roots, as the server wires its archive: the archive's retirement has the process's log. */
    val rootLogging: Worker = ModelFixtures.worker(new PostgresArchive(db,full,RevisionLayoutPolicy.production,RawStream.Policy.production,log.logger),annotator,vectors,full,logstage.IzLogger())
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
    /** The maintenance's retirement, as a pass runs it; as the server wires it, on the view of long background work. */
    def retire(): Unit = maintenance.retire.unsafeRunSync()
    private val maintenance=new PostgresMaintenance(db.maintenance,log.logger)
    /** The lines with which the passes named the retirements that they left queued for chunks that a staged or a
      * published generation holds (PassageStorage.warn), in the order in which they were written. */
    def warnings: List[String] = log.lines.filter(_.startsWith("search row retirement left queued"))
    /** The queued retirements: generations (with whether a rebuild asked for their rows), lineages, ranges. */
    def queued: (List[(UUID,Boolean)],List[UUID],List[(UUID,Int,Int)]) = db.transaction { c =>
      (Sql.rows(c,"SELECT generation,payload FROM ch_generation_retirements ORDER BY generation")(r => (uuid(r,1),r.getBoolean(2))),
        Sql.rows(c,"SELECT lineage FROM ch_lineage_retirements ORDER BY lineage")(uuid(_,1)),
        Sql.rows(c,"SELECT origin,piece_lo,piece_hi FROM ch_search_retirements ORDER BY origin,piece_lo")(r => (uuid(r,1),r.getInt(2),r.getInt(3))))
    }
    val nothingQueued: (List[(UUID,Boolean)],List[UUID],List[(UUID,Int,Int)]) = (Nil,Nil,Nil)
    /** The chunks that break the invariant of their space's form: I1 of the chunks of a `piece` space
      * ([[VectorRetentionFixtures.broken]]), and I1T of those of a `text` space, each chunk that a line of
      * TextVectorInvariant.broken names. A break of I1T that is of no chunk (a vector row updated, a space without
      * its tables) has no id to give, and fails here. */
    def broken: List[UUID] = db.transaction { c =>
      VectorRetentionFixtures.broken(c)++TextVectorInvariant.broken(c).map(line => UUID.fromString(line.drop(line.lastIndexOf(": ")+2))).distinct
    }
    /** Takes the vector from the chunks of the statement's `where` (of `ch_chunks ch`), as a case plants a chunk that
      * breaks its invariant or one that a retirement cleared: of a `piece` space the row's vector is set to NULL, of
      * a `text` space the chunk's reference is deleted. The number of the chunks. */
    def unvectored(c: Connection,where: String,args: Sql.Param*): Int = PostgresAdapter.stored(db,config) match {
      case StoredVector.Piece => Sql.exec(c,s"UPDATE ch_chunks ch SET embedding=NULL WHERE $where",args*)
      case text: StoredVector.Text => Sql.exec(c,s"DELETE FROM ${text.pieces} r USING ch_chunks ch WHERE ch.id=r.chunk AND $where",args*)
    }
    /** Every row version of the chunks and of the search rows: equal before and after what locked and wrote none. */
    def versions: List[String] = db.transaction { c =>
      Sql.rows(c,"SELECT concat_ws('|','chunk',id,ctid,xmin,xmax,coalesce(embedding::text,'no vector')) FROM ch_chunks ORDER BY id")(_.getString(1))++
        Sql.rows(c,"SELECT concat_ws('|','search row',id,ctid,xmin,xmax) FROM ch_search_chunks ORDER BY id")(_.getString(1))++
        TextVectorInvariant.registered(c).filter(TextVectorInvariant.established(c,_)).flatMap(text => Sql.rows(c,s"SELECT concat_ws('|','reference',chunk,ctid,xmin,xmax) FROM ${text.pieces} ORDER BY chunk")(_.getString(1)))
    }
    /** A generation of the session that is neither published nor staged and has no lineage, written by SQL: chunks at
      * `ordinals` and at each ordinal of `also`, with vectors; with their search rows if `served` (what a switch leaves
      * of the generation it replaced), without them otherwise (what the retirement of the release before migration 039
      * left of one). */
    def origin(session: UUID,ordinals: Range,served: Boolean,also: List[Int]=Nil): UUID = db.transaction { c =>
      val generation=UUID.randomUUID()
      val chunk="SELECT gen_random_uuid(),?,jsonb_build_object('text','planted '||i,'summary','planted summary','tags',jsonb_build_array('planted')),to_tsvector('english','planted'),('[1,'||abs(i%97)/100.0||',0]')::vector,i"
      Sql.exec(c,"INSERT INTO ch_generations(id,session_id,revision,profile,passage_format,passage_count,run_id) SELECT ?,s.id,s.revision,?,'ContextAwareProblems',0,? FROM ch_sources s WHERE s.id=?",generation,config.profile,UUID.randomUUID(),session)
      Sql.exec(c,s"INSERT INTO ch_chunks(id,generation,value,document,embedding,ordinal) $chunk FROM generate_series(?,?) i",generation,ordinals.start,ordinals.end-1)
      also.foreach(ordinal => Sql.exec(c,s"INSERT INTO ch_chunks(id,generation,value,document,embedding,ordinal) $chunk FROM (SELECT ?::integer AS i) one",generation,ordinal))
      // The statement of PassageStorage.writeSearchRows without its bounds: an integer's last ordinal is below none.
      if(served) {
        Sql.exec(c,"INSERT INTO ch_search_chunks(id,generation,session_id,revision,profile,document,embedding,ordinal) SELECT ch.id,ch.generation,g.session_id,g.revision,g.profile,ch.document,ch.embedding,ch.ordinal FROM ch_chunks ch JOIN ch_generations g ON g.id=ch.generation WHERE g.id=?",generation)
        PostgresAdapter.settled(c,config)
      }
      // A chunk with a vector and no search row is what a release before migration 039 left: rows of the form `piece`.
      else assert(PostgresAdapter.stored(db,config)==StoredVector.Piece,"chunks with vectors and without search rows are planted in a space of the form piece")
      generation
    }
    /** A segment row of `lineage` that holds the rows of `kind` of `origin` at [lo, hi) from version `since` until
      * version `until` (None: open). */
    def segment(lineage: UUID,origin: UUID,kind: String,since: Int,until: Option[Int],lo: Int,hi: Int): Unit = db.transaction { c =>
      assertEquals(Sql.exec(c,"INSERT INTO ch_lineage_segments(lineage,origin,kind,since,until,lo_major,lo,hi_major,hi) VALUES(?,?,?,?,NULLIF(?,-1),0,?,0,?)",lineage,origin,kind,since,until.getOrElse(-1),lo.toLong,hi.toLong),1)
    }
    /** A publication of `owner`'s new source stopped between its chunks and its search rows: (its claim, its rows, its
      * staged generation, whose chunks have vectors and no search rows). */
    def stopped(owner: String): (Claim,ProblemRows,UUID) = {
      archive.ingest(owner,request(steady(4),None,0))
      val claim=ArchiveStateFixtures.claim(store,owner)
      val rows=ProblemsPublication.rows(ProblemPublicationFixtures.oneProblem(claim))
      store.failing(StoreFault(StoreOperation.SearchEntries(0),StorageFailureClass.DeadlineExceeded,FaultEffect.Refused,1))
      intercept[StorageFailure](store.archive.publishProblems(claim,rows))
      val staged=store.staged(claim.jobId).getOrElse(fail("the stopped publication staged nothing"))
      val written=chunks(staged)
      assert(written.nonEmpty && written.forall(row => row.vector.nonEmpty && row.searchVector.isEmpty),written.toString)
      (claim,rows,staged)
    }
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
      PostgresAdapter.settled(c,config)
      generation
    }
  }
  /** One emptied database of the runner whose configured embedding space is registered in `form`, with the workers
    * of a case. A suite states its form: a start registers a space without a row in the form `text`, and a space of
    * the form `piece` is one that the fixture plants as a release before the unit registered it (SV.R26). */
  def archive(form: SpaceForm)(run: Archive => Unit): Unit = PostgresAdapter.database(Fixtures.config(),form)(store => run(new Archive(store)))

  /** The line with which a pass names a retirement that it left queued (PassageStorage.warn): of a generation, or of
    * a range of an origin's pieces. */
  def leftQueued(generation: UUID,chunks: Int): String =
    s"search row retirement left queued: it names chunks that a staged or a published generation holds generation=$generation chunks=$chunks"
  def leftQueued(origin: UUID,lo: Int,hi: Int,chunks: Int): String =
    s"search row retirement left queued: it names chunks that a staged or a published generation holds origin=$origin pieceLo=$lo pieceHi=$hi chunks=$chunks"

  /** The chunks of `generation` at `ordinals`, and whether a source's published generation holds them (vector-retention
    * spec E2.R18). */
  final case class Ruled(what: String,generation: UUID,ordinals: Range,held: Boolean)
  /** Three sources of owner `a` and, planted by SQL, generations whose chunks have vectors (and their search rows, if
    * `served`): of each part of the second clause of the rule of an erasure (vector-retention spec E2.R18) a class of
    * chunks whose answer that part decides. None of the generations is staged.
    *  - A lineage of three versions `a`, `b` and `c` of the first source, whose second is that source's published
    *    generation: a state no release produces (a published generation is its lineage's latest version), and the one
    *    in which each condition on a segment has a segment that it alone decides.
    *  - `earlier`: the one version of another lineage of the first source, which no source publishes.
    *  - `plain`: the published generation of the second source, which has no lineage and holds its own chunks, at
    *    whatever ordinal: two of them are at the least and at the greatest ordinal that the column can hold.
    *  - `foreign`: a generation of the second source, of which the first source's published lineage holds a range. The
    *    origin of a segment and the generation that holds it are of two sources (the first state of the review).
    *  - `borrowed`: a generation of the first source that the third source's `published` names, so the source that
    *    publishes a generation is not the generation's own; no segment names it as origin, and it holds its own chunks.
    *    `lent`: a generation of the second source of which `borrowed`'s lineage holds a range.
    * No writer of the server produces the last two; the schema admits them (a segment names any two generations, and
    * `ch_sources.published` has no foreign key), and a reader follows them. The classes cover every planted chunk. */
  def ruled(f: Archive,served: Boolean): List[Ruled] = {
    val first=f.first("a",steady(3)); val second=f.first("a",steady(3)); val third=f.first("a",steady(3)); drain(f.worker)
    val (a,b,c)=(f.origin(first,0 until 60,served),f.origin(first,60 until 70,served),f.origin(first,70 until 80,served))
    val earlier=f.origin(first,10 until 20,served); val plain=f.origin(second,0 until 5,served,List(Int.MinValue,Int.MaxValue))
    val foreign=f.origin(second,0 until 10,served); val borrowed=f.origin(first,0 until 10,served); val lent=f.origin(second,0 until 10,served)
    f.db.transaction { conn =>
      List(a -> 0,b -> 1,c -> 2).foreach((generation,version) => assertEquals(Sql.exec(conn,"UPDATE ch_generations SET lineage=?,lineage_version=? WHERE id=?",a,version,generation),1))
      List(earlier,borrowed).foreach(root => assertEquals(Sql.exec(conn,"UPDATE ch_generations SET lineage=id,lineage_version=0 WHERE id=?",root),1))
      List(first -> b,second -> plain,third -> borrowed).foreach((source,generation) => assertEquals(Sql.exec(conn,"UPDATE ch_sources SET published=? WHERE id=?",generation,source),1))
    }
    val open=Option.empty[Int]
    f.segment(a,a,"piece",0,Some(1),0,10); f.segment(a,a,"piece",0,open,10,20); f.segment(a,a,"piece",0,Some(2),20,30); f.segment(a,a,"piece",2,open,30,40)
    f.segment(a,a,"span",0,open,40,50); f.segment(a,a,"piece",1,open,50,55); f.segment(a,b,"piece",1,open,60,70); f.segment(a,c,"piece",2,open,70,80)
    f.segment(earlier,earlier,"piece",0,open,10,20); f.segment(a,foreign,"piece",0,open,0,4); f.segment(borrowed,lent,"piece",0,open,2,6)
    // What the rule says of each class at version 1 of the lineage of `a`, which the first source publishes.
    val classes=List(
      Ruled("in a segment that the published version closed",a,0 until 10,false),Ruled("in an open segment",a,10 until 20,true),
      Ruled("in a segment that a later version closed",a,20 until 30,true),Ruled("in a segment of a later version",a,30 until 40,false),
      Ruled("in a segment that is not of pieces",a,40 until 50,false),Ruled("in a segment that begins with the published version",a,50 until 55,true),
      Ruled("in no segment, above every one of its origin",a,55 until 60,false),Ruled("the published version's own",b,60 until 70,true),
      Ruled("a later version's own",c,70 until 80,false),
      Ruled("of another lineage of the source, at ordinals that the published lineage holds of another origin",earlier,10 until 20,false),
      Ruled("of a published generation without a lineage",plain,0 until 5,true),
      Ruled("of that generation, at the least ordinal of all",plain,Int.MinValue to Int.MinValue,true),
      Ruled("of that generation, at the greatest ordinal of all",plain,Int.MaxValue to Int.MaxValue,true),
      Ruled("of another source's generation, in a segment of the published lineage",foreign,0 until 4,true),
      Ruled("of another source's generation, above that segment",foreign,4 until 10,false),
      Ruled("of a generation that another source publishes, in no segment",borrowed,0 until 10,true),
      Ruled("below the segment of the lineage of a generation that another source publishes",lent,0 until 2,false),
      Ruled("in the segment of the lineage of a generation that another source publishes",lent,2 until 6,true),
      Ruled("above that segment",lent,6 until 10,false))
    classes.foreach(found => assertEquals(f.chunks(found.generation).count(row => found.ordinals.contains(row.ordinal)),found.ordinals.size,found.what))
    assertEquals(classes.map(_.ordinals.size).sum,List(a,b,c,earlier,plain,foreign,borrowed,lent).map(f.chunks(_).size).sum,"every planted chunk is in a class")
    classes
  }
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
abstract class VectorRetentionCases(form: SpaceForm) extends munit.FunSuite {
  import VectorRetentionFixtures.*
  override val munitTimeout=5.minutes
  /** One emptied database of the runner whose configured space is of the suite's form, with the workers of a case. */
  private def archive(run: Archive => Unit): Unit = VectorRetentionFixtures.archive(form)(run)
  /** A case of rows that only a space of the form `piece` has: a state that a release before the unit left, or the
    * outcome that a suite of the form `text` has in its place (each such case says which). */
  private def pieceOnly(name: String)(body: => Unit): Unit = form match { case SpaceForm.Piece => test(name)(body); case SpaceForm.Text => () }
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
    assertEquals(first,PassageStorage.Step(Some(PassageStorage.Retirement(planted(bound),false)),None))
    assertEquals(f.chunks(old),before.map(row => if(row.id==planted(bound+1)) row else row.unserved))
    assertEquals(f.broken,Nil)
    val second=f.db.transaction(PassageStorage.retireStep(_,old,first.next.get))
    assertEquals(second,PassageStorage.Step(Some(PassageStorage.Retirement(planted(bound+1),false)),None))
    assertEquals(f.chunks(old),before.map(_.unserved))
    assertEquals(f.queued._1,List((old,false)))
    assertEquals(f.db.transaction(PassageStorage.retireStep(_,old,second.next.get)),PassageStorage.Step(Option.empty[PassageStorage.Retirement],None))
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
    assertEquals(first,PassageStorage.Step(Some(bound),None))
    assertEquals(f.chunks(origin),before.map(row => if(row.ordinal>=bound) row else row.unserved))
    assertEquals(f.queued._3,List((origin,bound,bound+1)))
    assertEquals(f.broken,Nil)
    assertEquals(f.db.transaction(PassageStorage.retireRangeStep(_,origin,bound)),PassageStorage.Step(Option.empty[Int],None))
    assertEquals(f.chunks(origin),before.map(row => if(row.ordinal>bound) row else row.unserved))
    assertEquals(f.queued,f.nothingQueued)
    assertEquals(f.broken,Nil)
  }}
  test("E2.R8: the bound of a unit that clears vectors is 1,250, chunks of a generation's unit and ordinals of a range's; the other statements of a generation's rows keep their 10,000") {
    assertEquals((PassageStorage.vectorRowsPerStatement,PassageStorage.rowsPerStatement),(1250,10000))
  }
  test("E2.R6: a retirement interrupted between two units: the chunks of the finished unit have neither search row nor vector, the others have both; continued by a later pass, none has either") { archive { f =>
    val session=f.first("a",steady(3)); drain(f.worker)
    val old=f.plant(session,1,bound+8)
    f.db.transaction(c => Sql.exec(c,"INSERT INTO ch_generation_retirements(generation,payload) VALUES(?,false)",old))
    val before=f.chunks(old)
    assert(f.db.transaction(PassageStorage.retireStep(_,old,PassageStorage.Retirement.start)).next.nonEmpty)
    assertEquals(f.chunks(old),before.map(row => if(row.ordinal>bound) row else row.unserved))
    assertEquals((f.queued._1,f.broken),(List((old,false)),Nil))
    f.retire()
    assertEquals(f.chunks(old),before.map(_.unserved))
    assertEquals(f.queued,f.nothingQueued)
    assertEquals(f.broken,Nil)
  }}
  // Of the form `piece` alone: no release before the unit wrote a row of a space of the form `text`, and a unit of
  // this one deletes a chunk's search row and its reference in one statement.
  pieceOnly("E2.R6: a retirement that the previous release began (the search rows of its first units gone, their vectors there, the retirement still queued) is finished: every chunk of the generation is cleared") { archive { f =>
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
    assertEquals(f.db.transaction(c => f.unvectored(c,"ch.id=?",planted.id)),1)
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
    assertEquals(f.db.transaction(c => f.unvectored(c,"ch.id=?",planted.id)),1)
    // I1 is broken by the chunk that has a search row and no vector, and not by the one that has a vector and no
    // search row. I1T has both directions (SV.R5: a chunk of a `text` space has a reference exactly when it is
    // served, staged or held), so there the chunk whose search row is gone breaks it too, until the unit takes its
    // reference.
    assertEquals(f.broken,form match { case SpaceForm.Piece => List(planted.id); case SpaceForm.Text => List(unserved.id,planted.id) })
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
      assert(PassageStorage.retireStep(unit,generation,PassageStorage.Retirement.start).next.nonEmpty,"the unit took the generation's chunks")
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
    assertEquals(f.warnings,Nil,"a chunk passed over for a lock is no fault of its retirement")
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
    assertEquals(f.warnings,Nil,"a chunk passed over for a lock is no fault of its range")
    assertEquals(f.broken,Nil)
  }}

  /** A source of 12 pieces whose published root another source's published root holds three pieces of, [1, 4), through
    * an open piece segment that names it as origin: the first state of the review. The origin of a segment and the
    * generation that holds it are of two sources, which no writer of the server produces and a reader follows. (The
    * source, its published root, the root's chunks, those of them that the other source's generation holds, that
    * generation.) */
  private def heldElsewhere(f: Archive): (UUID,UUID,List[Stored],Set[UUID],UUID) = {
    val session=f.first("a",steady(12)); drain(f.worker)
    val origin=f.published("a",session)
    val other=f.first("a",steady(3)); drain(f.worker)
    val holder=f.published("a",other)
    assertEquals(f.db.transaction(c => Sql.one(c,"SELECT concat_ws('|',lineage,lineage_version) FROM ch_generations WHERE id=?",holder)(_.getString(1))),Some(s"$holder|0"))
    f.segment(holder,origin,"piece",0,None,1,4)
    val rows=f.chunks(origin)
    assert(rows.size==12 && rows.forall(_.served),rows.toString)
    (session,origin,rows,rows.filter(row => row.ordinal>=1 && row.ordinal<4).map(_.id).toSet,holder)
  }
  private def queue(f: Archive,origin: UUID,lo: Int,hi: Int): Unit =
    f.db.transaction(c => assertEquals(Sql.exec(c,"INSERT INTO ch_search_retirements(session_id,origin,piece_lo,piece_hi) SELECT session_id,id,?,? FROM ch_generations WHERE id=?",lo,hi,origin),1))
  private def queue(f: Archive,generation: UUID): Unit =
    f.db.transaction(c => assertEquals(Sql.exec(c,"INSERT INTO ch_generation_retirements(generation,payload) VALUES(?,false)",generation),1))

  test("E2.R18: the first state of the review: of a replaced generation's chunks that another source's published generation holds through an open piece segment, the unit of the generation's retirement changes nothing; it retires the other chunks of its batch, the retirement stays queued, and each pass that runs the unit says so in one line, the worker's retirement with its job, for a generation and for a range alike; once no generation holds them, the next pass retires them") { archive { f =>
    val (session,origin,before,held,holder)=heldElsewhere(f)
    // A range that the source's retirements find, of the other source's published generation: all three of its pieces.
    f.db.transaction(c => assertEquals(Sql.exec(c,"INSERT INTO ch_search_retirements(session_id,origin,piece_lo,piece_hi) VALUES(?,?,0,3)",session,holder),1))
    val others=f.chunks(holder)
    assert(others.size==3 && others.forall(_.served),others.toString)
    // The source's next root replaces `origin`, and the worker's own retirement runs the units.
    assertNotEquals(f.republish("a",session,f.rootLogging),origin)
    assertEquals(f.chunks(origin),before.map(row => if(held(row.id)) row else row.unserved))
    assertEquals(f.chunks(holder),others)
    val left=(List((origin,false)),Nil,List((holder,0,3)))
    assertEquals(f.queued,left)
    assertEquals(f.warnings,List(leftQueued(origin,3),leftQueued(holder,0,3,3)).map(line => s"$line jobId=${f.job(session)}"))
    assertEquals(f.broken,Nil)
    // The maintenance's passes: the same units, the same lines each time, and no row locked or written.
    val versions=f.versions
    f.retire(); f.retire()
    assertEquals(f.versions,versions)
    assertEquals(f.queued,left)
    assertEquals(f.warnings.drop(2),List.fill(2)(List(leftQueued(origin,3),leftQueued(holder,0,3,3))).flatten)
    assertEquals(f.broken,Nil)
    // The segment gone, no generation holds the three chunks: the pass that follows retires them and ends the
    // generation's retirement. The range still names pieces of a published generation.
    assertEquals(f.db.transaction(c => Sql.exec(c,"DELETE FROM ch_lineage_segments WHERE origin=? AND lineage<>?",origin,origin)),1)
    f.retire()
    assertEquals(f.chunks(origin),before.map(_.unserved))
    assertEquals(f.queued,(Nil,Nil,List((holder,0,3))))
    assertEquals(f.warnings.drop(6),List(leftQueued(holder,0,3,3)))
    // The queued row gone, the passes say nothing more.
    assertEquals(f.db.transaction(c => Sql.exec(c,"DELETE FROM ch_search_retirements WHERE origin=? AND piece_lo=0",holder)),1)
    f.retire()
    assertEquals((f.queued,f.warnings.size,f.chunks(holder)),(f.nothingQueued,7,others))
    assertEquals(f.broken,Nil)
  }}
  test("E2.R18: a unit locks neither a chunk that it keeps nor that chunk's search row: beside a unit that has not committed, another transaction locks them without a wait, and is refused a chunk that the unit retired") { archive { f =>
    val (session,origin,before,held,_)=heldElsewhere(f)
    assertNotEquals(f.republish("a",session,f.rootSwitching),origin)
    f.db.transaction(PassageStorage.retiringLineages(_,None)).foreach(PassageStorage.retireLineage(f.db,_))
    assertEquals(f.queued,(List((origin,false)),Nil,Nil))
    def refused(c: Connection,sql: String): String = {
      val point=c.setSavepoint()
      try intercept[java.sql.SQLException](Using.resource(c.createStatement())(_.execute(sql))).getSQLState finally c.rollback(point)
    }
    f.db.transaction { unit =>
      assertEquals(PassageStorage.retireStep(unit,origin,PassageStorage.Retirement.start),PassageStorage.Step(Option.empty[PassageStorage.Retirement],Some(PassageStorage.Kept(origin,None,3L))))
      assertEquals(VectorRetentionFixtures.chunks(unit,origin),before.map(row => if(held(row.id)) row else row.unserved))
      OwnedDatabase.connected(f.config) { other =>
        other.setAutoCommit(false)
        held.foreach { id =>
          assertEquals(Sql.one(other,"SELECT 1 FROM ch_chunks WHERE id=? FOR UPDATE NOWAIT",id)(_.getInt(1)),Some(1))
          assertEquals(Sql.one(other,"SELECT 1 FROM ch_search_chunks WHERE id=? FOR UPDATE NOWAIT",id)(_.getInt(1)),Some(1))
        }
        // The arrangement does refuse a row that the unit holds.
        assertEquals(refused(other,s"SELECT 1 FROM ch_chunks WHERE id='${before.find(row => !held(row.id)).get.id}' FOR UPDATE NOWAIT"),"55P03")
        other.rollback()
      }
    }
    assertEquals(f.chunks(origin),before.map(row => if(held(row.id)) row else row.unserved))
    assertEquals(f.broken,Nil)
  }}
  test("E2.R18: the second state of the review: a range queued for pieces of a published generation changes no row of them, stays queued, and the pass names it by its origin and the whole of its range, with the number of the pieces that its unit met") { archive { f =>
    val session=f.first("a",steady(12)); drain(f.worker)
    val published=f.published("a",session)
    // The review's range, and one that is longer than a unit: its unit meets the seven pieces from 5 on.
    queue(f,published,1,4); queue(f,published,5,2000)
    val before=f.chunks; val versions=f.versions
    assert(before.size==12 && before.forall(_.served),before.toString)
    f.retire()
    assertEquals((f.chunks,f.versions),(before,versions))
    assertEquals(f.queued,(Nil,Nil,List((published,1,4),(published,5,2000))))
    assertEquals(f.warnings,List(leftQueued(published,1,4,3),leftQueued(published,5,2000,7)))
    assertEquals(f.broken,Nil)
  }}
  test("E2.R18: the second state of the review: a retirement queued for a generation whose pieces a published descendant holds changes nothing of those pieces and retires the generation's other chunks; it stays queued, and the pass names it; a view of the descendant reads as before") { archive { f =>
    val (session,root,parent,version)=grown(f)
    val read=reads(f,"a",session,f.archive.session("a",session).view)
    // The generation's own guard lets it through: it is neither published nor staged. Its pieces [0, 100) are pieces of
    // the published version, by the lineage's segments.
    queue(f,root)
    f.retire()
    assertEquals(f.chunks(root),parent.map(row => if(row.ordinal<100) row else row.unserved))
    assert(f.chunks(version).forall(_.served))
    // The range that the version's switch queued found its chunks done, and ended.
    assertEquals(f.queued,(List((root,false)),Nil,Nil))
    assertEquals(f.warnings,List(leftQueued(root,100)))
    assertEquals(reads(f,"a",session,f.archive.session("a",session).view),read)
    assertEquals(f.published("a",session),version)
    assertEquals(f.broken,Nil)
  }}
  test("E2.R18: a range queued for chunks of a staged generation changes nothing of them, stays queued, and the pass names it; the stopped publication, resumed, writes its search rows from the chunks' vectors and switches, and the range is kept then for the published generation") { archive { f =>
    val (claim,rows,staged)=f.stopped("b")
    val before=f.chunks(staged)
    queue(f,staged,0,before.size)
    val versions=f.versions
    f.retire()
    assertEquals((f.chunks(staged),f.versions),(before,versions))
    assertEquals(f.queued,(Nil,Nil,List((staged,0,before.size))))
    assertEquals(f.warnings,List(leftQueued(staged,0,before.size,before.size)))
    assert(f.store.archive.publishProblems(claim,rows),"the resumed publication switches")
    assertEquals(f.published("b",claim.sessionId),staged)
    val published=f.chunks(staged)
    assertEquals(published,before.map(row => row.copy(searchVector=row.vector)))
    f.retire()
    assertEquals(f.chunks(staged),published)
    assertEquals(f.queued,(Nil,Nil,List((staged,0,before.size))))
    assertEquals(f.warnings,List.fill(2)(leftQueued(staged,0,before.size,before.size)))
    assertEquals(f.broken,Nil)
  }}
  test("E2.R18: of each part of the rule a class of chunks whose answer that part decides, each named by a queued retirement: the units change nothing of the chunks that a source's published generation holds, whichever source the generation, the origin of a segment or the publishing source is of, and retire every other chunk; each pass names the retirements that it leaves queued, with the number of their chunks that are held") { archive { f =>
    val classes=ruled(f,served=true)
    def of(found: Ruled): List[Stored] = f.chunks(found.generation).filter(row => found.ordinals.contains(row.ordinal))
    val List(a,b,c,earlier,plain,foreign,borrowed,lent)=classes.map(_.generation).distinct: @unchecked
    val held=classes.filter(_.held).flatMap(of).map(_.id).toSet
    assertEquals(held.size,60)
    // What a view of each published generation reads, and each one's own chunks, say the same.
    assertEquals(f.db.transaction(publishedPieces),held)
    val before=f.chunks
    assert(before.forall(_.served),"every chunk has its search row and its vector")
    // Generations that no source publishes by their retirements (a published one is not retired, by the guard of the
    // generation's unit), the others by ranges over all their pieces, which have no guard but the rule.
    List(a,c,earlier,foreign).foreach(queue(f,_))
    List((b,60,70),(plain,0,5),(borrowed,0,10),(lent,0,10)).foreach((origin,lo,hi) => queue(f,origin,lo,hi))
    val named=classes.map(_.generation).toSet
    val expected=before.map(row => if(row.generation.exists(named) && !held(row.id)) row.unserved else row)
    def queued: (Set[(UUID,Boolean)],List[UUID],Set[(UUID,Int,Int)]) = { val (generations,lineages,ranges)=f.queued; (generations.toSet,lineages,ranges.toSet) }
    val left=(Set(a -> false,foreign -> false),List.empty[UUID],Set((b,60,70),(plain,0,5),(borrowed,0,10),(lent,0,10)))
    val lines=List(leftQueued(a,25),leftQueued(foreign,4),leftQueued(b,60,70,10),leftQueued(plain,0,5,5),leftQueued(borrowed,0,10,10),leftQueued(lent,0,10,4)).sorted
    f.retire()
    assertEquals(f.chunks,expected)
    classes.foreach(found => assert(of(found).forall(row => if(found.held) row.served else row==row.unserved),found.what))
    assertEquals(queued,left)
    assertEquals(f.warnings.sorted,lines)
    assertEquals(f.broken,Nil)
    // The next pass: the same lines, and no row locked or written.
    val versions=f.versions
    f.retire()
    assertEquals((f.chunks,f.versions),(expected,versions))
    assertEquals(queued,left)
    assertEquals(f.warnings.sorted,(lines++lines).sorted)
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
          f.unvectored(x,"ch.generation=?",root)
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
  // Of the form `piece` alone: on `text` the fault is TextVectorPublicationTest's (SV.R8: a published piece without a
  // reference), and a case that ends with that piece is failed by the fixture's assertion of I1T.
  pieceOnly("E2.R4: a published parent's piece without a vector is an internal fault, and the count of the chunks that break I1 is that one piece") { archive { f =>
    val (session,root)=appended(f)
    val piece=f.chunks(root).find(_.ordinal==100).get
    assertEquals(f.broken,Nil)
    f.db.transaction(c => assertEquals(Sql.exec(c,"UPDATE ch_chunks SET embedding=NULL WHERE id=?",piece.id),1))
    val fault=intercept[DomainError](f.worker.once.unsafeRunSync())
    assertEquals((fault.code,fault.detail),("internal","a published piece has no vector"))
    assertEquals(f.published("a",session),root)
    assertEquals(f.broken,List(piece.id))
  }}

  // Of the form `piece` alone: the statements of a release before migration 039 are of vectors in rows.
  pieceOnly("E2.R16: the statements of the release before migration 039 (the search rows of a staged generation, the parent's pieces of an incremental publication, the exact search) answer as before on a database whose unserved vectors are cleared") { archive { f =>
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
      val query=PassageStorage.membersQuery(root,session,revision,0L,260L,StoredVector.Piece)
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

  test("U7.R16, U7.R17: a job of another embedding space publishes a root and replaces the lineage that its source published, by the switch and the retirement of every publication: afterwards every search row of the session is of the new generation and the deployment's profile; the replaced lineage's generations have no search row, no word list and no vector, and their passages, spans and chunks read as before by the view that named them; every chunk of the published generation has its vector and its search row; no retirement is left queued, and no pass named one that it left") { archive { f =>
    // A lineage of two versions under the first profile.
    val session=f.first("a",steady(70)); drain(f.worker)
    f.revise("a",session,steady(140)); drain(f.worker)
    val replaced=f.published("a",session)
    val lineage=f.db.transaction(c => Sql.rows(c,"SELECT g.id FROM ch_generations g JOIN ch_generations p ON p.lineage=g.lineage WHERE p.id=? ORDER BY g.lineage_version",replaced)(uuid(_,1)))
    assertEquals((lineage.size,lineage.last),(2,replaced))
    val view=f.archive.session("a",session).view
    val (read,held)=(reads(f,"a",session,view),lineage.map(f.chunks))
    assert(held.flatten.nonEmpty && held.flatten.exists(_.served))
    // The start under another embedding space, and a worker of that process whose annotation model refuses every
    // call; its archive's retirement writes to the case's log, as the maintenance's does.
    val changed=f.store.under(EmbeddingSpaceCases.space(f.config,"space-2"))
    val refusing=new PublicationFixtures.Scripted(refusing=true)
    drain(ModelFixtures.worker(new PostgresArchive(changed.db,changed.config,RevisionLayoutPolicy.production,RawStream.Policy.production,f.log.logger),refusing,new Vectors,changed.config,logstage.IzLogger()))
    f.retire()
    val root=f.published("a",session)
    assert(root!=replaced)
    assertEquals(refusing.calls.get,0,"no annotation request")
    assertEquals(f.db.transaction(c => Sql.one(c,"SELECT g.lineage=g.id,g.lineage_version,g.profile,(SELECT l.parent::text FROM ch_generation_lineage l WHERE l.generation=g.id) FROM ch_generations g WHERE g.id=?",root)(r =>
      (r.getBoolean(1),r.getInt(2),r.getString(3),Option(r.getString(4))))),Some((true,0,changed.config.profile,None)),"a root of the deployment's profile")
    assertEquals(f.db.transaction(c => Sql.rows(c,"SELECT DISTINCT generation,profile FROM ch_search_chunks WHERE session_id=?",session)(r => (uuid(r,1),r.getString(2)))),List((root,changed.config.profile)))
    assertEquals(lineage.map(f.chunks),held.map(_.map(_.unserved)),"the replaced lineage: no search row and no vector, the texts as they were")
    assertEquals(f.db.transaction(c => Sql.one(c,"SELECT count(*) FROM ch_search_words w JOIN ch_chunks ch ON ch.id=w.id JOIN ch_generations g ON g.id=ch.generation WHERE g.lineage=(SELECT lineage FROM ch_generations WHERE id=?)",replaced)(_.getInt(1))),Some(0),"no word list of the replaced lineage")
    assertEquals(reads(f,"a",session,view),read,"the replaced publication reads as before by its view")
    val pieces=f.chunks(root)
    assertEquals((pieces.size,pieces.forall(_.served)),(140,true),"every chunk of the published generation has its vector and its search row")
    assertEquals((f.queued,f.broken,f.warnings),(f.nothingQueued,Nil,Nil))
  }}
}
class VectorRetentionTest extends VectorRetentionCases(SpaceForm.Text)
class VectorRetentionPieceTest extends VectorRetentionCases(SpaceForm.Piece)
