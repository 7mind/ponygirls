package chronicle.storage.transfer

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import chronicle.{Fixtures as PgFixtures, Wire as ProductWire, *}
import chronicle.api.*
import chronicle.storage.transfer.Manifest.*
import io.circe.Json
import java.lang.management.{ManagementFactory, MemoryType}
import java.util.UUID
import scala.jdk.CollectionConverters.*

abstract class PostgresFrozenTransferPublicationCases extends munit.FunSuite {
  import PostgresTransferFenceFixture.*
  import PostgresFrozenTransferPublicationOrder.ReplayProof

  protected def volume(): (Frozen,Set[Kind]) => PostgresTransferOrderSeam.Index
  private val kinds = Set(Kind.StagedGeneration,Kind.Generation,Kind.Interval,Kind.Passage,Kind.Span,Kind.Context,
    Kind.Piece,Kind.PieceLink,Kind.PublicationTag,Kind.LineageTag,Kind.TagDelta)
  private val rows = Bounds(17,Bounds.Production.bytes)
  private val one = Bounds(1,Bounds.Production.bytes)
  private def run[A](io: IO[A]): A = io.unsafeRunSync()
  private val noStage: ReplayProof = (_,_,_,_,_,_) => false
  private def reader(index: PostgresTransferOrderSeam.Index, replay: ReplayProof): PostgresFrozenTransferPublication =
    new PostgresFrozenTransferPublication(PostgresTransferDatumRenderer,index,replay)

  private def order(fence: PostgresTransferFence, frozen: Frozen, reader: PostgresFrozenTransferPublication): Unit = {
    def walk(kind: Kind, comparison: Boolean): Unit = {
      var done = false; var steps = 0
      while (!done) {
        done = run(fence.readFrozen(frozen) { s =>
          if (comparison) reader.compareOrder(s,frozen,kind) else reader.prepareOrder(s,frozen,kind)
        })
        steps += 1
        assert(steps < 1024,"fixture order walk did not terminate")
      }
    }
    kinds.toVector.sortBy(_.id).foreach(walk(_,false))
    kinds.toVector.sortBy(_.id).foreach(walk(_,true))
  }
  private def scan(fence: PostgresTransferFence, frozen: Frozen, reader: PostgresFrozenTransferPublication,
    kind: Kind, bounds: Bounds, after: Option[Cursor] = None): Vector[Record] = {
    val out = Vector.newBuilder[Record]
    var done = false; var next = after; var pages = 0
    while (!done) {
      val p = run(fence.readFrozen(frozen)(s => reader.parents(s,frozen,kind,next,bounds)))
      out ++= p.read.page.records
      assertEquals(p.fields.map(f => (f.entry.parent,f.entry.field)),p.read.page.records.flatMap { r =>
        values(r).collect { case (field,Value.Blocked(_,_)) => key(r) -> field }
      })
      next = p.read.page.next.map(c => decodeCursor(encodeCursor(c)))
      done = next.isEmpty; pages += 1
      assert(pages < 1024,"fixture parent walk did not terminate")
    }
    out.result()
  }

  private def requestFor(texts: Vector[String], source: SourceIdentity, revision: Int): IngestRequest = {
    val messages = texts.zipWithIndex.map((t,i) => Message(s"m$i",None,"user",t,None,i)).toList
    val raw = messages.map(m => Json.obj("id" -> Json.fromString(m.id),"text" -> Json.fromString(m.text)).noSpaces+"\n").mkString
    PgFixtures.snapshot().copy(source=source,expectedRevision=revision,digest=ProductWire.hash(raw),
      messages=messages,files=List(RawFile("session.jsonl",ProductWire.hash(raw),raw)))
  }
  private val summary = "stems running run repeated"
  private val tags = List("the", "é", "\uFF21", "\uD801\uDC00", "running")
  private def scripted(annotating: () => Unit = () => ()): ScriptedAnnotator = new ScriptedAnnotator {
    def annotate(owner: String,window: ProblemPassages.Window,previous: Option[ProblemPassages.Carry]): IO[ProblemPassages.Decision] = IO {
      annotating()
      import ProblemPassages.*
      Decision(window.fragments.zipWithIndex.map { (f,i) =>
        val lo = Point(i,0); val hi = Point(i+1,0)
        if (f.text.startsWith("context ")) Part(lo,hi,false,"",Nil,Kind.Context)
        else Part(lo,hi,false,summary,tags)
      })
    }
  }
  private def embed(f: (String,String) => List[Double]): Embedder = new Embedder {
    def documents(owner: String,text: List[String]): IO[List[List[Double]]] = IO(text.map(f(owner,_)))
    def query(owner: String,text: String): IO[List[Double]] = IO.raiseError(new AssertionError("unexpected query"))
  }
  private def worker(f: PostgresTransferFenceFixture.Fixture, archive: SessionArchive, answers: ScriptedAnnotator, vectors: Embedder): Worker =
    ModelFixtures.worker(archive,answers,vectors,f.config,logstage.IzLogger())
  private def bits(values: Vector[Float]): VectorBits = VectorBits.Present(values.size,values.map(java.lang.Float.floatToRawIntBits))
  private def counted(body: Chunk): Vector[CountedWord] = {
    // The test knows the expected words independently of the SQL English positional list. Repeat occurrences matter.
    val words = (body.text.split(' ').map(_.toLowerCase(java.util.Locale.ROOT)).toVector ++
      Vector("stems","running","run","repeated") ++ tags.map(_.toLowerCase(java.util.Locale.ROOT)))
    words.groupMapReduce(identity)(_ => 1L)(_+_).iterator.map(CountedWord.apply).toVector
  }

  test("pins reconstruct distinct logical versions from immutable origins across narrowed pages, and standing is fresh at EOF") {
    owned { f =>
      f.db.initialize()
      val archive = new PostgresArchive(f.db,f.config)
      val vectors = embed((owner,_) => if (owner == "a") List(1.0,0.0,0.0) else List(0.0,1.0,0.0))
      val runtime = worker(f,archive,scripted(),vectors)
      val source = PgFixtures.snapshot().source
      val contents = Vector.tabulate(76)(i => if (i%2 == 1) s"context $i" else s"the running $i")
      val root = archive.ingest("a",requestFor(contents,source,0)); assert(run(runtime.once))
      val pin = archive.session("a",root.sessionId).view
      val other = archive.ingest("b",requestFor(Vector("the running 0"),PgFixtures.snapshot().source,0)); assert(run(runtime.once))
      archive.ingest("a",requestFor(contents ++ Vector("the running tail","context tail"),source,1)); assert(run(runtime.once))
      val latest = archive.session("a",root.sessionId).view
      val retired = archive.session("b",other.sessionId).view
      PgFixtures.rebuild(f.db,"b"); assert(run(runtime.once))
      val otherView = archive.session("b",other.sessionId).view
      assertEquals(intercept[DomainError](archive.pageChunks("b",other.sessionId,0,10,Some(retired))).code,"indexed-view-retired")
      val pins = Vector(("a",root.sessionId,pin),("a",root.sessionId,latest),("b",other.sessionId,otherView))
      val oracle = pins.map { (owner,session,view) =>
        val observed = archive.pageChunks(owner,session,0,100,Some(view)).chunks.toVector
        val passages = archive.passages(owner,session,0,100,Some(view)).passages.toVector
        val spans = passages.map(p => p.id -> archive.passageSpans(owner,session,p.id,0,100,Some(view)).spans.toVector).toMap
        (observed,passages,spans)
      }
      assert(oracle(0)._1.nonEmpty && oracle(1)._1.nonEmpty && oracle(1)._1.exists(c => oracle(0)._1.exists(_.id == c.id)))
      val fence = current(f.db)
      val frozen = run(fence.freeze(request()))
      val open = volume()
      val initial = reader(open(frozen,kinds),noStage)
      order(fence,frozen,initial)
      val generationPage = run(fence.readFrozen(frozen)(s => initial.parents(s,frozen,Kind.Generation,None,one))).read.page
      assertEquals(generationPage.records.size,1)
      f.reopened { reopened =>
        val origin = pin.generationId.get
        val plans = run(reopened.readFrozen(frozen) { s =>
          PostgresFrozenTransferPublicationSql.requireNative(s,Kind.Piece)
          PostgresFrozenTransferPublicationOrder.enableSeeks(s)
          val heap = PostgresFrozenTransferPublicationSql.lockedHeap(s)
          val range = PostgresFrozenTransferPublicationOrder.heapBlock(s,heap.horizonBlocks-1)
          val prefix = Vector(0,oracle(0)._1.size-6).map(i => PostgresFrozenTransferPublicationOrder.piecePrefixQuery(s,origin,Some(i),5))
          (range +: prefix).map(q => Sql.rows(s.connection,"EXPLAIN (ANALYZE, BUFFERS, FORMAT TEXT) "+q.sql,q.args*)(_.getString(1)).mkString("\n"))
        })
        assert(plans.head.contains("Tid Range Scan"),plans.head)
        plans.tail.foreach { plan =>
          assert(plan.contains("ch_chunks_order") && !plan.contains("Sort") && !plan.contains("Rows Removed by Filter"),plan)
        }
        println(plans.mkString("\n--\n"))
        val actual = reader(open(frozen,kinds),noStage)
        val gs = (generationPage.records ++ scan(reopened,frozen,actual,Kind.Generation,one,generationPage.next)).collect { case r: Record.Generation => r }
        val retiredId = GenerationId(other.sessionId,retired.generationId.get)
        val expectedIds = pins.map((_,session,view) => GenerationId(session,view.generationId.get)).toSet + retiredId
        assertEquals(gs.map(_.id).toSet,expectedIds)
        assertEquals(gs.filter(_.retired).map(_.id),Vector(retiredId))
        assertEquals(gs.map(key),gs.map(key).sorted(using keyOrder))
        val (readPieces,measure) = sample(scan(reopened,frozen,actual,Kind.Piece,rows))
        val ps = readPieces.collect { case r: Record.Piece => r }
        assert(!ps.exists(_.id.origin == retired.generationId.get))
        val removed = oracle(0)._1.map(_.id).toSet -- oracle(1)._1.map(_.id).toSet
        assert(removed.nonEmpty)
        assertEquals(ps.filter(p => removed(p.id.id)).map(p => p.vector -> p.legacySearch),Vector.fill(removed.size)(VectorBits.Absent -> None))
        val intervals = scan(reopened,frozen,actual,Kind.Interval,one).collect { case r: Record.Interval => r }
        validateIntervals(intervals)
        val passages = scan(reopened,frozen,actual,Kind.Passage,rows).collect { case r: Record.Passage => r }
        val spans = scan(reopened,frozen,actual,Kind.Span,rows).collect { case r: Record.Span => r }
        assert(scan(reopened,frozen,actual,Kind.Context,rows).nonEmpty)
        val links = scan(reopened,frozen,actual,Kind.PieceLink,rows).collect { case r: Record.PieceLink => r }
        val pt = scan(reopened,frozen,actual,Kind.PublicationTag,one).collect { case r: Record.PublicationTag => r }
        val lt = scan(reopened,frozen,actual,Kind.LineageTag,one).collect { case r: Record.LineageTag => r }
        assertEquals(scan(reopened,frozen,actual,Kind.TagDelta,rows),Vector.empty)
        assertEquals(scan(reopened,frozen,actual,Kind.StagedGeneration,rows),Vector.empty)
        def members(g: Record.Generation,k: SegmentKind, own: UUID, at: Position): Boolean = g.lineage.exists { l =>
          intervals.exists(i => i.lineage == l.id && i.segment == k && i.origin == own && i.since.exists(_ <= l.version) &&
            i.until.forall(_ > l.version) && summon[Ordering[Position]].lteq(i.lo,at) && summon[Ordering[Position]].lt(at,i.hi))
        }
        pins.zip(oracle).foreach { case ((owner,session,view),(expectedPieces,expectedPassages,expectedSpans)) =>
          val g = gs.find(_.id == GenerationId(session,view.generationId.get)).get
          val p = ps.filter(r => members(g,SegmentKind.Piece,r.id.origin,Position(0,r.id.ordinal))).sortBy(_.id.ordinal)
          val found = p.map(r => semantic(r.payload,Chunk.codecJson))
          assertEquals(found,expectedPieces)
          assertEquals(p.map(_.id.ordinal),expectedPieces.indices.toVector)
          val fromOwner = if (owner == "a") bits(Vector(1f,0f,0f)) else bits(Vector(0f,1f,0f))
          p.zip(found).foreach { (record,body) =>
            val served = latest.generationId == view.generationId || otherView.generationId == view.generationId
            if (served) {
              assertEquals(record.vector,fromOwner)
              val legacy = record.legacySearch.get
              assertEquals(legacy.vector,fromOwner)
              assertEquals(legacy.rank,Some(record.id.ordinal))
              assertEquals(legacy.postings,PostingEvidence.fromWords(owner,session,IndexSubject.Publication(record.id.origin),body.id.toString,counted(body)))
            }
            assert(links.exists(l => l.origin == record.id.origin && l.id == record.id.id && l.position == record.id.ordinal))
          }
          val all = passages.filter(r => members(g,SegmentKind.Passage,r.origin,Position(0,r.position))).sortBy(_.position)
          assertEquals(all.map(r => semantic(r.payload,PassageInfo.codecJson)),expectedPassages)
          assert(all.forall(_.initialSummary == Value.Opaque(utf8(summary))))
          all.foreach { passage =>
            val fromSpans = spans.filter(r => r.passage == passage.id && members(g,SegmentKind.Span,r.origin,Position(passage.position,r.position))).sortBy(_.position)
            assertEquals(fromSpans.map(r => PassageSourceSpan(r.bytes.messageId,r.bytes.position,r.bytes.start,r.bytes.end)),expectedSpans(passage.id))
          }
        }
        assertEquals(pt.filter(_.generation == pin.generationId.get).map(_.tag),tags.sorted(using textOrder).toVector)
        assertEquals(lt.filter(_.lineage == pin.generationId.get).map(r => r.tag -> r.pieces).toMap,
          tags.map(_ -> oracle(1)._1.size.toLong).toMap)
        val samplePage = run(reopened.readFrozen(frozen)(s => actual.parents(s,frozen,Kind.Piece,None,rows))).read
        println(s"publication piece scan: ${ps.size} pieces, first candidates=${samplePage.candidates}, native=${samplePage.nativeBytes}, framed=${samplePage.frameBytes}; ${measure._1} ms, heap peak=${measure._2}")
        val take = ps.indexWhere(_.id.origin == pin.generationId.get)
        assert(take >= 0)
        val cut = Option.when(take > 0)(Cursor(Kind.Piece,ExportWitness.Source(frozen).snapshot,CursorPosition.Keyset(key(readPieces(take-1)))))
        val lead = readPieces(take)
        val full = run(reopened.readFrozen(frozen)(s => actual.parents(s,frozen,Kind.Piece,cut,rows))).read.page
        assert(full.records.size > 1)
        val narrow = run(reopened.readFrozen(frozen)(s => actual.parents(s,frozen,Kind.Piece,cut,Bounds(17,encode(lead).size.toLong)))).read.page
        assertEquals(narrow.records,Vector(lead))
        assertEquals(narrow.records ++ scan(reopened,frozen,actual,Kind.Piece,rows,narrow.next),readPieces.drop(take))
        val forged = key(lead).copy(parts=key(lead).parts.dropRight(1) :+ Part.Id(uuid()))
        val wrongCut = Cursor(Kind.Piece,ExportWitness.Source(frozen).snapshot,CursorPosition.Keyset(forged))
        assertEquals(intercept[TransferFailure](run(reopened.readFrozen(frozen)(s => actual.parents(s,frozen,Kind.Piece,Some(wrongCut),one)))).code,Refusal.InvalidCursor)
        for (kind <- Vector(Kind.Generation,Kind.Passage)) {
          val (page,timing) = sample(run(reopened.readFrozen(frozen)(s => actual.parents(s,frozen,kind,None,rows))).read)
          println(s"publication $kind: candidates=${page.candidates}, native=${page.nativeBytes}, framed=${page.frameBytes}; ${timing._1} ms, heap peak=${timing._2}")
        }
        val moved = run(reopened.beginCancel(frozen.request.id))
        assertEquals(intercept[TransferFailure](run(reopened.readFrozen(frozen)(s => actual.parents(s,frozen,Kind.TagDelta,None,one)))).code,Refusal.SourceChanged)
        run(reopened.thaw(moved,negative(moved),None))
      }
    }
  }

  test("an unversioned queued stage can replay accepted work, while its same-owner published pieces keep the first stored text vector") {
    owned { f =>
      f.db.initialize()
      var attempt: Option[(Claim,Option[PublicationParent])] = None
      val archive = new PostgresArchive(f.db,f.config) {
        override def publishProblems(claim: Claim, rows: ProblemRows): Boolean = {
          attempt = Some(claim -> rows.parent)
          super.publishProblems(claim,rows)
        }
      }
      val same = "the running same"
      val prior = archive.ingest("a",requestFor(Vector(same,same),PgFixtures.snapshot().source,0))
      val a = List(1.0,0.0,0.0); val b = List(0.0,1.0,0.0)
      var calls = 0
      val model = embed { (_,_) => calls += 1; if (calls%2 == 1) a else b }
      assert(run(worker(f,archive,scripted(),model).once))
      val original = archive.session("a",prior.sessionId).view
      val originalPieces = archive.pageChunks("a",prior.sessionId,0,10,Some(original)).chunks.toVector
      val next = archive.ingest("a",requestFor(Vector(same,same),PgFixtures.snapshot().source,0))
      // A failure at P3 leaves native P1/P2 rows and accepted work committed. The job, not the fixture, queues the run.
      f.db.transaction { c =>
        Sql.exec(c,"""CREATE FUNCTION test_stop_publication() RETURNS trigger LANGUAGE plpgsql
          AS $$BEGIN RAISE EXCEPTION 'fixture stops before switch'; END$$""")
        Sql.exec(c,"CREATE TRIGGER test_stop_publication BEFORE INSERT ON ch_search_chunks FOR EACH STATEMENT EXECUTE FUNCTION test_stop_publication()")
      }
      try assert(run(worker(f,archive,scripted(),model).once))
      finally f.db.transaction(c => Sql.exec(c,"DROP FUNCTION test_stop_publication() CASCADE"))
      val (claim,parent) = attempt.get
      assertEquals(claim.jobId,next.jobId)
      assertEquals(parent,None)
      val dropped = f.db.transaction(c => Sql.one(c,"""SELECT st.generation FROM ch_staged_generations st JOIN ch_jobs j
        ON j.id=st.job_id AND j.run_id=st.run_id JOIN ch_generations g ON g.id=st.generation
        WHERE j.state='Queued' AND st.phase='Pieces' AND g.lineage IS NOT NULL AND g.lineage_version IS NULL AND j.id=?""",next.jobId)(_.getObject(1,classOf[UUID]))).get
      def receipts(c: java.sql.Connection, table: String): Vector[(String,Int,Int,String,String,Json)] = Sql.rows(c,s"""SELECT
        stage,window_ordinal,part,input_hash,output_hash,value::text FROM ONLY $table
        WHERE job_id=? AND run_id=? ORDER BY stage,window_ordinal,part""",claim.jobId,claim.runId) { r =>
        (r.getString(1),r.getInt(2),r.getInt(3),r.getString(4),r.getString(5),ProductWire.parse(r.getString(6)))
      }.toVector
      val accepted = f.db.transaction(c => receipts(c,"ch_index_checkpoints"))
      assertEquals(accepted.filter(_._1 == "Embedding").flatMap(r => CheckpointJson.vectors(r._6)),Vector(a,b))
      val scratch = f.db.transaction(c => Sql.rows(c,"SELECT value::text FROM ch_chunks WHERE generation=? ORDER BY ordinal",dropped) { r =>
        ProductWire.decode(Chunk.codecJson,ProductWire.parse(r.getString(1)))
      }.toVector)
      assertEquals(scratch.map(_.text),Vector(same,same))
      val replay: ReplayProof = (s,_,g,st,parent,horizon) => {
        g.id == dropped && g.session == claim.sessionId && g.profile == claim.profile && st.run == Run(claim.jobId,claim.runId) &&
          parent.isEmpty && horizon == f.config.indexing.metadataHorizonWindows &&
          receipts(s.connection,s.table("ch_index_checkpoints")) == accepted
      }
      val fence = current(f.db)
      val frozen = run(fence.freeze(request()))
      val withoutProof = reader(volume()(frozen,kinds),noStage)
      assertEquals(intercept[TransferFailure](run(fence.readFrozen(frozen)(s => withoutProof.prepareOrder(s,frozen,Kind.StagedGeneration)))).code,
        Refusal.UnrepresentableStaging)
      val actual = reader(volume()(frozen,kinds),replay)
      order(fence,frozen,actual)
      assertEquals(scan(fence,frozen,actual,Kind.StagedGeneration,one),Vector.empty)
      val records = scan(fence,frozen,actual,Kind.Generation,one).collect { case g: Record.Generation => g }
      assertEquals(records.map(_.id.id),Vector(original.generationId.get))
      val kept = scan(fence,frozen,actual,Kind.Piece,one).collect { case p: Record.Piece => p }
      assertEquals(kept.map(p => semantic(p.payload,Chunk.codecJson)),originalPieces)
      assertEquals(kept.map(_.vector),Vector.fill(2)(bits(Vector(1f,0f,0f))))
      assertEquals(kept.map(_.legacySearch.map(_.vector)),Vector.fill(2)(Some(bits(Vector(1f,0f,0f)))))
      val cancelled = run(fence.beginCancel(frozen.request.id))
      run(fence.thaw(cancelled,negative(cancelled),None))
      f.db.transaction(c => PassageStorage.abandon(c,dropped))
      PassageStorage.deleteAbandoned(f.db,dropped)
      val noModel = worker(f,archive,scripted(() => fail("replay dispatched annotation")),embed((_,_) => fail("replay dispatched embedding")))
      assert(run(noModel.once))
      val restaged = archive.session("a",next.sessionId).view
      assert(restaged.generationId.nonEmpty && !restaged.generationId.contains(dropped))
      assertEquals(archive.pageChunks("a",next.sessionId,0,10,Some(restaged)).chunks.toVector,scratch)
    }
  }

  test("a published inline vector and its legacy vector preserve the independently observed float words") {
    // The existing fixture plants the predecessor's embedding registration on an empty owned archive, then
    // uses a genuine current start. Under that retained registration the ordinary worker writes `piece` vectors.
    PostgresAdapter.database(PgFixtures.config(),SpaceForm.Piece) { store =>
      val answer = List(1.0,-0.0,0.3333333333333333)
      val original = store.postgres.ingest("a",requestFor(Vector("the running inline"),PgFixtures.snapshot().source,0))
      val runtime = ModelFixtures.worker(store.postgres,scripted(),embed((_,_) => answer),store.config,logstage.IzLogger())
      assert(run(runtime.once))
      val view = store.postgres.session("a",original.sessionId).view
      val origin = view.generationId.get
      val oracle = store.postgres.pageChunks("a",original.sessionId,0,10,Some(view)).chunks.toVector
      val bitsFromStore = store.db.transaction { c =>
        val observed = Sql.one(c,"""SELECT c.embedding::real[],s.embedding::real[] FROM ch_chunks c
          JOIN ch_search_chunks s ON s.id=c.id WHERE c.generation=? AND c.id=?""",origin,oracle.head.id) { row =>
          def components(n: Int): VectorBits = bits(row.getArray(n).getArray.asInstanceOf[Array[java.lang.Float]].toVector.map(_.floatValue))
          components(1) -> components(2)
        }.get
        observed
      }
      val fence = current(store.db)
      val frozen = run(fence.freeze(request()))
      try {
        val readerNow = reader(volume()(frozen,kinds),noStage)
        order(fence,frozen,readerNow)
        val exported = scan(fence,frozen,readerNow,Kind.Piece,one).collect { case p: Record.Piece => p }
        assertEquals(exported.map(p => semantic(p.payload,Chunk.codecJson)),oracle)
        assertEquals(exported.map(p => p.vector -> p.legacySearch.get.vector),Vector(bitsFromStore))
      } finally {
        val cancelled = run(fence.beginCancel(frozen.request.id))
        run(fence.thaw(cancelled,negative(cancelled),None))
      }
    }
  }

  private def semantic[A](value: Value,codec: baboon.runtime.shared.BaboonJsonCodec[A]): A = value match {
    case Value.SemanticJson(json) => ProductWire.decode(codec,json)
    case _ => fail("the product fixture's value did not fit inline")
  }
  private def sample[A](f: => A): (A,(Long,Long)) = {
    val pools = ManagementFactory.getMemoryPoolMXBeans.asScala.filter(_.getType == MemoryType.HEAP)
    pools.foreach(_.resetPeakUsage())
    val start = System.nanoTime()
    val a = f
    a -> ((System.nanoTime()-start)/1000000L,pools.map(_.getPeakUsage.getUsed).sum)
  }
}

// The integration unit supplies the second leg of these same cases with the owned durable order index.
final class PostgresFrozenTransferPublicationTest extends PostgresFrozenTransferPublicationCases {
  protected def volume(): (Frozen,Set[Kind]) => PostgresTransferOrderSeam.Index = {
    val state = new PostgresTransferOrderMemory
    (f,k) => state.open(f,k)
  }
}
