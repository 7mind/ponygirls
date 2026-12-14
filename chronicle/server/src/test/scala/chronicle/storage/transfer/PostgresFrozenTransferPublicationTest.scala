package chronicle.storage.transfer

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import chronicle.{Fixtures as PgFixtures, Wire as ProductWire, *}
import chronicle.api.*
import chronicle.storage.transfer.Manifest.*
import io.circe.Json
import java.lang.reflect.{InvocationTargetException, Method, Proxy}
import java.sql.{Connection, DriverManager, PreparedStatement, ResultSet}
import java.util.Properties
import scala.util.Using
import java.lang.management.{ManagementFactory, MemoryType}
import java.util.UUID
import scala.jdk.CollectionConverters.*

abstract class PostgresFrozenTransferPublicationCases extends munit.FunSuite {
  import PostgresTransferFenceFixture.*

  protected def volume(): (Frozen,Set[Kind]) => PostgresTransferOrderSeam.Index
  private val kinds = Set(Kind.StagedGeneration,Kind.Generation,Kind.Interval,Kind.Passage,Kind.Span,Kind.Context,
    Kind.Piece,Kind.PieceLink,Kind.PublicationTag,Kind.LineageTag,Kind.TagDelta)
  private val rows = Bounds(17,Bounds.Production.bytes)
  private val one = Bounds(1,Bounds.Production.bytes)
  private def run[A](io: IO[A]): A = io.unsafeRunSync()
  private def reader(index: PostgresTransferOrderSeam.Index): PostgresFrozenTransferPublication =
    new PostgresFrozenTransferPublication(PostgresTransferDatumRenderer,index)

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
      // Capture what was committed before freeze, independently of the reader's ordering and interval selectors.
      val (generationsSeen,contextsSeen,linksSeen,ranksSeen,intervalsSeen) = f.db.transaction { c =>
        import PostgresFrozenTransferPublicationSql.{uuid as id,int as optionalInt}
        val gs = Sql.rows(c,"""SELECT g.session_id,g.id,g.revision,g.profile,g.passage_format,g.passage_count,g.retired,g.run_id,
          g.lineage,g.lineage_version,l.parent,l.last_window,l.cut,l.pieces
          FROM ch_generations g LEFT JOIN ch_generation_lineage l ON l.generation=g.id""") { r =>
          val lineage = optionalInt(r,10).map(v => Lineage(id(r,9),v,Option(id(r,11)),optionalInt(r,12),
            Option(r.getString(13)).map(raw => Value.SemanticJson(ProductWire.parse(raw))),r.getLong(14)))
          Record.Generation(GenerationId(id(r,1),id(r,2)),r.getInt(3),r.getString(4),Option(r.getString(5)),r.getLong(6),r.getBoolean(7),Option(id(r,8)),lineage)
        }.toSet
        val ctx = Sql.rows(c,"""SELECT p.generation,p.ordinal,p.message_id,p.message_position,p.start_byte,p.end_byte
          FROM ch_context_spans p JOIN ch_generations g ON g.id=p.generation WHERE NOT g.retired""") { r =>
          Record.Context(id(r,1),r.getLong(2),SpanBytes(r.getString(3),r.getInt(4),r.getInt(5),r.getInt(6)))
        }.toSet
        val links = Sql.rows(c,"""SELECT p.generation,p.chunk_id,p.piece_ordinal,p.passage_ordinal
          FROM ch_problem_pieces p JOIN ch_generations g ON g.id=p.generation WHERE NOT g.retired""") { r =>
          Record.PieceLink(id(r,1),id(r,2),r.getInt(3),r.getInt(4))
        }.toSet
        val ranks = Sql.rows(c,"SELECT id,ordinal FROM ch_search_chunks")(r => id(r,1) -> optionalInt(r,2)).toMap
        val intervals = Sql.rows(c,"""SELECT s.lineage,s.kind,s.since,s.staged_by,s.lo_major,s.lo,s.origin,s.until,s.hi_major,s.hi
          FROM ch_lineage_segments s JOIN ch_generations g ON g.id=s.lineage WHERE s.since IS NOT NULL AND NOT g.retired""") { r =>
          val segment = SegmentKind.values.find(_.toString.equalsIgnoreCase(r.getString(2))).get
          Record.Interval(id(r,1),segment,optionalInt(r,3),Option(id(r,4)),Position(r.getInt(5),r.getLong(6)),id(r,7),optionalInt(r,8),Position(r.getInt(9),r.getLong(10)))
        }.toSet
        (gs,ctx,links,ranks,intervals)
      }
      val fence = current(f.db)
      val frozen = run(fence.freeze(request()))
      val open = volume()
      val initial = reader(open(frozen,kinds))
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
        val actual = reader(open(frozen,kinds))
        val gs = (generationPage.records ++ scan(reopened,frozen,actual,Kind.Generation,one,generationPage.next)).collect { case r: Record.Generation => r }
        val retiredId = GenerationId(other.sessionId,retired.generationId.get)
        val expectedIds = pins.map((_,session,view) => GenerationId(session,view.generationId.get)).toSet + retiredId
        assertEquals(gs.map(_.id).toSet,expectedIds)
        assertEquals(gs.map(r => r: Record).toSet,generationsSeen)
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
        assertEquals(intervals.map(r => r: Record).toSet,intervalsSeen)
        val passages = scan(reopened,frozen,actual,Kind.Passage,rows).collect { case r: Record.Passage => r }
        val spans = scan(reopened,frozen,actual,Kind.Span,rows).collect { case r: Record.Span => r }
        assert(contextsSeen.nonEmpty)
        assertEquals(scan(reopened,frozen,actual,Kind.Context,rows).toSet,contextsSeen)
        val links = scan(reopened,frozen,actual,Kind.PieceLink,rows).collect { case r: Record.PieceLink => r }
        assertEquals(links.map(r => r: Record).toSet,linksSeen)
        assertEquals(ps.flatMap(p => p.legacySearch.map(s => p.id.id -> s.rank)).toMap,ranksSeen)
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
              assertEquals(legacy.rank,ranksSeen(record.id.id))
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
        val eagerTag = run(reopened.readFrozen(frozen)(s => actual.parents(s,frozen,Kind.PublicationTag,None,rows))).read
        assert(eagerTag.page.records.size > 1)
        val shortTag = run(reopened.readFrozen(frozen)(s => actual.parents(s,frozen,Kind.PublicationTag,None,
          Bounds(rows.records,encode(eagerTag.page.records.head).size.toLong)))).read
        assertEquals(shortTag.page.records,Vector(eagerTag.page.records.head))
        assertEquals(shortTag.nativeBytes,eagerTag.nativeBytes)
        assert(shortTag.frameBytes < eagerTag.frameBytes)
        println(s"publication eager tag accounting: ${shortTag.nativeBytes} bytes cropped, ${eagerTag.nativeBytes} bytes wide, ${shortTag.candidates} and ${eagerTag.candidates} candidates")
        val rootPieces = ps.filter(_.id.origin == pin.generationId.get)
        val carried = rootPieces.find(p => oracle(1)._1.exists(_.id == p.id.id) && p.id.ordinal > 0).get
        val prev = rootPieces.find(_.id.ordinal == carried.id.ordinal-1).get
        def cursorFor(row: Record) = Cursor(row.kind,ExportWitness.Source(frozen).snapshot,CursorPosition.Keyset(key(row)))
        val negativeRead = new ReadProbe(Some(carried.id.id))
        Using.resource(Database.withFactory(f.config,IndexProfileCatalog.current(f.config),negativeRead)) { db =>
          val fenceUnderProbe = current(db)
          assertEquals(intercept[TransferFailure](run(fenceUnderProbe.readFrozen(frozen)(s => actual.parents(s,frozen,Kind.Piece,Some(cursorFor(prev)),one)))).code,
            Refusal.MissingLink)
        }
        val trace = new ReadProbe
        val (pieceQueries,passageQueries,cutQueries,intervalRead,intervalQueries,clippedInterval,clippedQueries) = Using.resource(Database.withFactory(f.config,IndexProfileCatalog.current(f.config),trace)) { db =>
          val checked = current(db)
          def record(kind: Kind,after: Option[Cursor]): Vector[PostgresFrozenTransferRead.Query] = {
            run(checked.readFrozen(frozen)(s => actual.parents(s,frozen,kind,after,one)))
            trace.drain()
          }
          val stableTail = rootPieces.lastIndexWhere(p => oracle(1)._1.exists(_.id == p.id.id)) - 1
          assert(stableTail > rootPieces.size/2)
          val pieceQueries = Vector(0,stableTail).map(i => rootPieces(i+1).id.id -> record(Kind.Piece,Some(cursorFor(rootPieces(i)))))
          val rootPassages = passages.filter(_.origin == pin.generationId.get)
          val passageQueries = Vector(0,rootPassages.size-3).map(i => record(Kind.Passage,Some(cursorFor(rootPassages(i)))))
          val cutQueries = Vector(pin,latest).map { view =>
            val id = view.generationId.get
            val at = gs.indexWhere(_.id.id == id)
            assert(at >= 0 && gs(at).lineage.exists(_.cut.nonEmpty))
            val after = Option.when(at > 0)(cursorFor(gs(at-1)))
            id -> record(Kind.Generation,after)
          }
          val intervalRead = run(checked.readFrozen(frozen)(s => actual.parents(s,frozen,Kind.Interval,None,one))).read
          val intervalQueries = trace.drain()
          val clipped = Bounds(2,encode(intervalRead.page.records.head).size.toLong)
          val clippedInterval = run(checked.readFrozen(frozen)(s => actual.parents(s,frozen,Kind.Interval,None,clipped))).read
          (pieceQueries,passageQueries,cutQueries,intervalRead,intervalQueries,clippedInterval,trace.drain())
        }
        val measuredPlans = run(reopened.readFrozen(frozen) { s =>
          PostgresFrozenTransferPublicationOrder.enableSeeks(s)
          def plans(queries: Vector[PostgresFrozenTransferRead.Query],isRead: String => Boolean): Vector[ScanVisits] = {
            val measured = queries.filter(q => isRead(q.sql)).distinct.flatMap(analyze(s,_))
            assert(measured.nonEmpty)
            assert(measured.forall(_.visited <= 2),measured.toString)
            measured
          }
          val piece = pieceQueries.map { (_,queries) => (
            plans(queries,sql => sql.contains("ch_chunks") && sql.startsWith("SELECT generation,ordinal FROM")),
            plans(queries,sql => sql.contains("ch_chunks") && sql.startsWith("WITH datum(value)")),
            plans(queries,sql => sql.startsWith("SELECT ") && (sql.contains("ch_text_vectors_") || sql.contains("ch_search_words") || sql.contains("ch_lineage_segments")))) }
          val passage = passageQueries.map(queries => plans(queries,sql => sql.startsWith("WITH datum(value)") && sql.contains("ch_problem_passages")))
          val interval = plans(intervalQueries,sql => sql.startsWith("SELECT 1 FROM ONLY") && sql.contains("lineage_version=?"))
          assertEquals(piece.head,piece.last)
          assertEquals(passage.head,passage.last)
          (piece,passage,interval)
        })
        println(s"publication actual scalar/payload/auxiliary relation visits: $measuredPlans")
        def intervalMetadata(queries: Vector[PostgresFrozenTransferRead.Query]): Long = run(reopened.readFrozen(frozen) { s =>
          val chargeQueries = queries.filter(q => q.sql.contains("ch_generations") && q.sql.contains("octet_length(profile)"))
          assert(chargeQueries.nonEmpty)
          chargeQueries.map(q => Sql.one(s.connection,q.sql,q.args*)(_.getLong(1)).get).sum
        })
        assertEquals(clippedInterval.page.records,intervalRead.page.records)
        val firstMetadata = intervalMetadata(intervalQueries)
        val clippedMetadata = intervalMetadata(clippedQueries)
        assert(clippedMetadata > firstMetadata)
        // The coverage assertion is against executed plans, not a reconstruction from SQL text or keys.
        val extraPlans = run(reopened.readFrozen(frozen) { s =>
          PostgresFrozenTransferPublicationOrder.enableSeeks(s)
          def pointPlan(label: String, matching: Vector[PostgresFrozenTransferRead.Query], relation: String => Boolean) = {
            assertEquals(matching.size,1,label)
            val visits = analyze(s,matching.head).filter(v => relation(v.relation))
            assertEquals(visits.size,1,label)
            assert(visits.forall(v => v.visited == 1 && v.rejected == 0),s"$label: $visits")
            label -> visits.head
          }
          val cuts = cutQueries.flatMap { (id,queries) =>
            val bound = queries.filter(q => q.args == Vector(id) && q.sql.contains("ch_generation_lineage"))
            Vector(
              pointPlan("cut metadata",bound.filter(_.sql.startsWith("SELECT parent,last_window")),_ == "ch_generation_lineage"),
              pointPlan("cut scalar",bound.filter(_.sql.contains("pg_catalog.pg_column_size(value)")),_ == "ch_generation_lineage"),
              pointPlan("cut payload",bound.filter(_.sql.contains("SELECT value::text FROM datum")),_ == "ch_generation_lineage"))
          }
          val refs = pieceQueries.map { (id,queries) =>
            pointPlan("text reference",queries.filter(q => q.args == Vector("a",id) && q.sql.startsWith("SELECT owner=?,pg_catalog.encode(text_key") &&
              q.sql.contains("ch_text_pieces_")),_.startsWith("ch_text_pieces_"))
          }
          cuts ++ refs
        })
        println(s"publication cut and reference plans (visited, rejected): $extraPlans")
        val hiddenHead = missingObligation(f.config,frozen,Kind.Generation,new ReadProbe(skippedGeneration = latest.generationId))
        val hiddenParent = missingObligation(f.config,frozen,Kind.Generation,new ReadProbe(skippedGeneration = pin.generationId))
        val hiddenInterval = missingObligation(f.config,frozen,Kind.Interval,new ReadProbe(hiddenLineage = pin.generationId))
        assertEquals(hiddenHead,Some(Refusal.ManifestMismatch))
        assertEquals(hiddenInterval,Some(Refusal.ManifestMismatch))
        val regressions = Map(
          "R1 historical parent" -> (hiddenParent == Some(Refusal.ManifestMismatch)),
          "R5 interval native bytes" -> (intervalRead.nativeBytes >= firstMetadata && clippedInterval.nativeBytes >= clippedMetadata),
          "R7 cut scalar, cut payload, and text reference scan nodes" -> (extraPlans.map(_._1).toSet == Set("cut metadata","cut scalar","cut payload","text reference")))
        assert(regressions.values.forall(identity),s"$regressions; interval charges ${intervalRead.nativeBytes}/${clippedInterval.nativeBytes}, metadata $firstMetadata/$clippedMetadata")
        println(s"publication interval native bytes ${intervalRead.nativeBytes}/${clippedInterval.nativeBytes}, including metadata $firstMetadata/$clippedMetadata")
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
        // Layout mutation, not data corruption: the frozen tables and independently captured rows are unchanged.
        f.db.transaction(c => Sql.exec(c,"DROP INDEX ch_generations_lineage_version"))
        assertEquals(intercept[TransferFailure](run(reopened.readFrozen(frozen)(s => actual.parents(s,frozen,Kind.Interval,None,one)))).code,Refusal.SourceLayout)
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
      val fence = current(f.db)
      val frozen = run(fence.freeze(request()))
      val actual = reader(volume()(frozen,kinds))
      order(fence,frozen,actual)
      assertEquals(scan(fence,frozen,actual,Kind.StagedGeneration,one),Vector.empty)
      val records = scan(fence,frozen,actual,Kind.Generation,one).collect { case g: Record.Generation => g }
      assertEquals(records.map(_.id.id),Vector(original.generationId.get))
      val kept = scan(fence,frozen,actual,Kind.Piece,one).collect { case p: Record.Piece => p }
      assertEquals(kept.map(p => semantic(p.payload,Chunk.codecJson)),originalPieces)
      assertEquals(kept.map(_.vector),Vector.fill(2)(bits(Vector(1f,0f,0f))))
      assertEquals(kept.map(_.legacySearch.map(_.vector)),Vector.fill(2)(Some(bits(Vector(1f,0f,0f)))))
      val all = kinds.toVector.flatMap(kind => scan(fence,frozen,actual,kind,rows))
      assert(!all.map(key).exists(_.parts.contains(Part.Id(dropped))))
      val generationLinks = all.flatMap(links).collect { case Link.Generation(id) => id }
      assert(generationLinks.forall(id => records.exists(_.id.id == id)))
      val retainedWork = run(fence.readFrozen(frozen)(s => receipts(s.connection,s.table("ch_index_checkpoints"))))
      assertEquals(retainedWork,accepted)
      val cancelled = run(fence.beginCancel(frozen.request.id))
      run(fence.thaw(cancelled,negative(cancelled),None))
      f.db.transaction(c => PassageStorage.abandon(c,dropped))
      PassageStorage.deleteAbandoned(f.db,dropped)
      val noModel = worker(f,archive,scripted(() => throw new AssertionError("replay dispatched annotation")),
        embed((_,_) => throw new AssertionError("replay dispatched embedding")))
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
        val readerNow = reader(volume()(frozen,kinds))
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

  test("a queued predecessor's flat stage exports its linked pieces before legacy search rows exist") {
    PostgresAdapter.database(PgFixtures.config(),SpaceForm.Piece) { store =>
      val stageId = uuid()
      val written = Vector.newBuilder[ProblemRows.Piece]
      var held: Option[(Run,ProblemRows.Counts)] = None
      // Replay the P0 insertion statements of 964db53e4 (PassageStorage.stage), not a relabelled
      // current lineage. The current compatible P1/P2 statements write the worker's real replay batches.
      val archive = new PostgresArchive(store.db,store.config) {
        override def publishProblems(claim: Claim, logical: ProblemRows): Boolean = {
          store.db.transaction { c =>
            Sql.exec(c,"INSERT INTO ch_generations(id,session_id,revision,profile,passage_format,passage_count,run_id) VALUES(?,?,?,?,?,0,?)",
              stageId,claim.sessionId,claim.revision,claim.profile,PassageFormat.ContextAwareProblems.toString,claim.runId)
            Sql.exec(c,"INSERT INTO ch_staged_generations(generation,job_id,run_id,phase,resume) VALUES(?,?,?,'Passages',?::jsonb)",
              stageId,claim.jobId,claim.runId,Json.obj("step" -> Json.fromInt(0)).noSpaces)
          }
          // As in the predecessor, reads of checkpoints and the staged writes have separate units. In
          // particular the stage's job FK lock must not be held across the worker's own checkpoint lock.
          val replayed = logical.passages(0)((_,row) => store.db.transaction(c => PassageStorage.writePassages(c,stageId,Vector(row))))
          val staged = chronicle.StagedGeneration(stageId,StagedPhase.Pieces,0,Some(replayed.counts))
          Check(store.db.transaction(c => PassageStorage.resume(c,claim,staged)),"fixture", "flat stage did not record its passage frontier")
          val accumulated = new ProblemRows.Stored {
            def passage(ordinal: Int): ProblemRows.Final = store.db.transaction(c => PassageStorage.finals(c,stageId,ordinal,1)).head
            def carried(ordinals: Vector[Long]): Vector[ProblemRows.Final] = throw new AssertionError("flat root has no parent")
            def members(from: Long,until: Long): Vector[ProblemRows.Piece] = throw new AssertionError("flat root has no parent")
          }
          logical.pieces(0,accumulated) { (step,part) =>
            store.db.transaction { c =>
              part.foreach { piece =>
                val chunk = piece.chunk
                Sql.exec(c,"""INSERT INTO ch_chunks(id,generation,value,document,embedding,ordinal)
                  VALUES(?,?,?::jsonb,to_tsvector('english',?),?::vector,?) ON CONFLICT DO NOTHING""",chunk.id,stageId,
                  ProductWire.encode(Chunk.codecJson,chunk).noSpaces,SearchWords.document(chunk),piece.vector.get.mkString("[",",","]"),piece.ordinal)
                Sql.exec(c,"INSERT INTO ch_problem_pieces(generation,chunk_id,passage_ordinal,piece_ordinal) VALUES(?,?,?,?) ON CONFLICT DO NOTHING",
                  stageId,chunk.id,piece.passageOrdinal,piece.ordinal)
              }
              Check(PassageStorage.resume(c,claim,staged.copy(step=step)),"fixture","flat stage did not record its piece frontier")
            }
            written ++= part
          }
          held = Some(Run(claim.jobId,claim.runId) -> replayed.counts)
          // Stop after P2 as if P3 had failed: the worker records its ordinary failure/queue outcome.
          throw DomainError("fixture-stop","P3 not committed")
        }
      }
      val source = PgFixtures.snapshot().source
      val texts = Vector("the running first","the running second")
      val receipt = archive.ingest("a",requestFor(texts,source,0))
      val runtime = ModelFixtures.worker(archive,scripted(),embed((_,_) => List(1.0,0.0,0.0)),store.config,logstage.IzLogger())
      val ran = run(runtime.once)
      assert(ran)
      val (claim,counts) = held.get
      val expected = written.result()
      assertEquals(expected.size,2)
      val before = store.db.transaction(c => Sql.one(c,"""SELECT j.state,st.resume FROM ch_staged_generations st JOIN ch_jobs j
        ON j.id=st.job_id AND j.run_id=st.run_id WHERE st.generation=?""",stageId)(r => r.getString(1) -> ProductWire.parse(r.getString(2)))).get
      assertEquals(before._1,"Queued")
      val fence = current(store.db)
      val frozen = run(fence.freeze(request()))
      try {
        val actual = reader(volume()(frozen,kinds))
        order(fence,frozen,actual)
        assertEquals(scan(fence,frozen,actual,Kind.StagedGeneration,one),Vector(Record.StagedGeneration(stageId,claim,PublicationPhase.Pieces,Value.SemanticJson(before._2))))
        val exported = scan(fence,frozen,actual,Kind.Piece,one).collect { case p: Record.Piece => p }
        assertEquals(exported.map(p => semantic(p.payload,Chunk.codecJson)),expected.map(_.chunk))
        assertEquals(exported.map(_.legacySearch),Vector(None,None))
        assertEquals(exported.map(_.vector),Vector.fill(2)(bits(Vector(1f,0f,0f))))
        assertEquals(scan(fence,frozen,actual,Kind.PieceLink,one).toSet,expected.map(p => Record.PieceLink(stageId,p.chunk.id,p.ordinal,p.passageOrdinal)).toSet)
        val generations = scan(fence,frozen,actual,Kind.Generation,one).collect { case g: Record.Generation => g }
        assertEquals(generations.map(_.id),Vector(GenerationId(receipt.sessionId,stageId)))
        assertEquals(generations.flatMap(_.lineage),Vector.empty)
      } finally {
        val cancelled = run(fence.beginCancel(frozen.request.id))
        run(fence.thaw(cancelled,negative(cancelled),None))
      }
      // Finish the predecessor's P3 and original atomic switch (964db53e4), keeping lineage/version
      // absent. This is a claimed queued run, not a directly inserted historical generation.
      val resumed = archive.claim(store.catalog.knownProfiles,ClaimScope.Owner("a"),60,LargeJobs.Admitted).get
      assertEquals(Run(resumed.jobId,resumed.runId),claim)
      store.db.transaction { c =>
        Sql.exec(c,"""INSERT INTO ch_search_chunks(id,generation,session_id,revision,profile,document,embedding)
          SELECT ch.id,ch.generation,g.session_id,g.revision,g.profile,ch.document,ch.embedding
          FROM ch_chunks ch JOIN ch_generations g ON g.id=ch.generation WHERE g.id=? AND ch.ordinal>=? AND ch.ordinal<? ON CONFLICT DO NOTHING""",
          stageId,0,counts.pieces)
        assertEquals(Sql.exec(c,"DELETE FROM ch_staged_generations WHERE generation=? AND job_id=? AND run_id=?",stageId,claim.job,claim.run),1)
        Sql.exec(c,"UPDATE ch_generations SET passage_count=? WHERE id=?",counts.passages.toLong,stageId)
        Sql.exec(c,"UPDATE ch_sources SET published=? WHERE id=?",stageId,receipt.sessionId)
        ReindexCohort.published(c,resumed,stageId)
        assertEquals(Sql.exec(c,"""UPDATE ch_jobs SET state='Complete',error=NULL,failure_stage=NULL,lease_until=NULL
          WHERE id=? AND run_id=? AND fence=? AND state='Running' AND lease_until>clock_timestamp()""",claim.job,claim.run,resumed.fence),1)
      }
      val pin = store.postgres.session("a",receipt.sessionId).view
      assertEquals(pin.generationId,Some(stageId))
      store.postgres.ingest("a",requestFor(texts :+ "the running third",source,1))
      assert(run(ModelFixtures.worker(store.postgres,scripted(),embed((_,_) => List(1.0,0.0,0.0)),store.config,logstage.IzLogger()).once))
      assertNotEquals(store.postgres.session("a",receipt.sessionId).view,pin)
      assertEquals(store.postgres.pageChunks("a",receipt.sessionId,0,10,Some(pin)).chunks.toVector,expected.map(_.chunk))
      assert(!store.db.transaction(c => PassageStorage.retiring(c,Some(receipt.sessionId))).contains(stageId))
      val history = run(fence.freeze(request()))
      try {
        val scans = run(fence.readFrozen(history) { s =>
          PostgresFrozenTransferPublicationOrder.enableSeeks(s)
          val t = s.table("ch_generations")
          val block = Sql.one(s.connection,s"SELECT split_part(trim(both '()' FROM ctid::text),',',1)::bigint FROM ONLY $t WHERE id=?",stageId)(_.getLong(1)).get
          analyze(s,PostgresFrozenTransferPublicationOrder.flatHeapBlock(s,block))
        })
        assert(scans.exists(v => v.relation == "ch_generations" && v.visited > 0 && v.visited <= Bounds.Production.records))
        println(s"publication flat-history heap plan (visited, rejected): $scans")
        assertEquals(missingObligation(store.config,history,Kind.Generation,new ReadProbe(skippedGeneration = Some(stageId))),Some(Refusal.ManifestMismatch))
      }
      finally {
        val cancelled = run(fence.beginCancel(history.request.id))
        run(fence.thaw(cancelled,negative(cancelled),None))
      }
    }
  }

  test("a flat-history block with no unversioned generation is still a TID range scan when TID scans start disabled") {
    owned { f =>
      f.db.initialize()
      val archive = new PostgresArchive(f.db,f.config)
      val runtime = worker(f,archive,scripted(),embed((_,_) => List(1.0,0.0,0.0)))
      for (_ <- 0 until 12) {
        archive.ingest("a",requestFor(Vector("context for a versioned root"),PgFixtures.snapshot().source,0))
        assert(run(runtime.once))
      }
      val unversioned = 192
      val profiles = IndexProfileCatalog.current(f.config).knownProfiles
      val source = PgFixtures.snapshot().source
      for (revision <- 0 until unversioned) {
        // No windows need accepted work. Replay the predecessor's P0 (964db53e4), then stop;
        // the next ingest supersedes that queued job, leaving its stage for the sweep.
        val job = archive.ingest("a",requestFor(Vector.empty,source,revision))
        val claim = archive.claim(profiles,ClaimScope.Owner("a"),60,LargeJobs.Admitted).get
        assertEquals(claim.jobId,job.jobId)
        val id = uuid()
        f.db.transaction { c =>
          Sql.exec(c,"INSERT INTO ch_generations(id,session_id,revision,profile,passage_format,passage_count,run_id) VALUES(?,?,?,?,?,0,?)",
            id,claim.sessionId,claim.revision,claim.profile,PassageFormat.ContextAwareProblems.toString,claim.runId)
          Sql.exec(c,"INSERT INTO ch_staged_generations(generation,job_id,run_id,phase,resume) VALUES(?,?,?,'Passages',?::jsonb)",
            id,claim.jobId,claim.runId,Json.obj("step" -> Json.fromInt(0)).noSpaces)
        }
        archive.fail(claim,"worker-fault")
      }
      // Pack the real versioned roots at the start of the heap, separately from the stopped stages.
      // The fixture verifies the selected block's contents rather than assuming a tuple size.
      f.db.transaction { c =>
        Sql.exec(c,"ALTER TABLE ch_generations SET (fillfactor=10)")
        Sql.exec(c,"CLUSTER ch_generations USING ch_generations_lineage_version")
        Sql.exec(c,"ANALYZE ch_generations")
      }
      val fence = current(f.db)
      val frozen = run(fence.freeze(request()))
      run(fence.readFrozen(frozen) { s =>
        val heap = PostgresFrozenTransferPublicationSql.lockedHeap(s,Kind.Generation)
        val table = s.table("ch_generations")
        val block = Sql.one(s.connection,s"""SELECT block FROM (SELECT split_part(trim(both '()' FROM ctid::text),',',1)::bigint AS block,
          lineage_version FROM ONLY $table) rows GROUP BY block HAVING bool_and(lineage_version IS NOT NULL) ORDER BY block LIMIT 1""")(_.getLong(1)).get
        assert(block >= 0 && block < heap.horizonBlocks)
        assertEquals(Sql.one(s.connection,s"SELECT count(*) FROM ONLY $table WHERE lineage_version IS NULL")(_.getInt(1)),Some(unversioned))
        PostgresFrozenTransferPublicationOrder.enableSeeks(s)
        Sql.exec(s.connection,"SET LOCAL enable_tidscan=off")
        val q = PostgresFrozenTransferPublicationOrder.flatHeapBlock(s,block)
        val explained = Sql.one(s.connection,"EXPLAIN (ANALYZE, BUFFERS, FORMAT JSON) "+q.sql,q.args*)(_.getString(1)).get
        val plan = ProductWire.parse(explained).asArray.get.head.hcursor.downField("Plan")
        val scans = plan.get[Vector[Json]]("Plans").toOption.get.map(_.hcursor).filter(_.get[String]("Relation Name").contains("ch_generations"))
        assertEquals(scans.size,1)
        val scan = scans.head
        val node = scan.get[String]("Node Type").toOption.get
        val tid = scan.get[String]("TID Cond").toOption
        println(s"flat-history plan: $node; TID condition=$tid; filter rejects=${scan.get[Long]("Rows Removed by Filter").getOrElse(0L)}")
        assertEquals(node,"Tid Range Scan")
        assertEquals(tid,Some(s"((ctid >= '($block,0)'::tid) AND (ctid < '(${block+1},0)'::tid))"))
        assert(scan.get[String]("Filter").isLeft)
      })
    }
  }

  private def semantic[A](value: Value,codec: baboon.runtime.shared.BaboonJsonCodec[A]): A = value match {
    case Value.SemanticJson(json) => ProductWire.decode(codec,json)
    case _ => fail("the product fixture's value did not fit inline")
  }
  // The probe affects preparation and any comparison that reuses its native ID selector.
  private def missingObligation(config: Config,frozen: Frozen,kind: Kind,probe: ReadProbe): Option[Refusal] =
    Using.resource(Database.withFactory(config,IndexProfileCatalog.current(config),probe)) { db =>
      val checked = current(db)
      val partial = reader(volume()(frozen,kinds))
      def walk(step: PostgresTransferFence.ReadSession => Boolean): Unit = {
        var done = false; var n = 0
        while (!done) {
          done = run(checked.readFrozen(frozen)(step))
          n += 1; assert(n < 1024)
        }
      }
      walk(s => partial.prepareOrder(s,frozen,kind))
      try { walk(s => partial.compareOrder(s,frozen,kind)); None }
      catch { case e: TransferFailure => Some(e.code) }
    }

  /** Observe the reader's actual statements and bindings. The optional negative read hides only two
    * independently nullable results for one genuine carried piece; it never constructs storage rows. */
  private final class ReadProbe(hidden: Option[UUID] = None, skippedGeneration: Option[UUID] = None,
    hiddenLineage: Option[UUID] = None) extends ponygirls.runtime.JdbcConnectionFactory {
    private val seen = new java.util.concurrent.ConcurrentLinkedQueue[PostgresFrozenTransferRead.Query]
    def drain(): Vector[PostgresFrozenTransferRead.Query] = {
      val result = seen.iterator().asScala.toVector
      seen.clear(); result
    }
    private def invoke(target: AnyRef,m: Method,args: Array[AnyRef]): AnyRef =
      try m.invoke(target,Option(args).getOrElse(Array.empty[AnyRef])*)
      catch { case e: InvocationTargetException => throw e.getCause }
    private def proxy[A <: AnyRef](kind: Class[A])(call: (Method,Array[AnyRef]) => AnyRef): A =
      kind.cast(Proxy.newProxyInstance(kind.getClassLoader,Array(kind),(ignored,m,args) => call(m,args)))
    def open(url: String,properties: Properties): Connection = {
      val actual = DriverManager.getConnection(url,properties)
      proxy(classOf[Connection]) { (method,args) =>
        val result = invoke(actual,method,args)
        if (method.getName != "prepareStatement") result
        else {
          val sql = args(0).asInstanceOf[String]
          val statement = result.asInstanceOf[PreparedStatement]
          val parameters = scala.collection.mutable.Map.empty[Int,Sql.Param]
          proxy(classOf[PreparedStatement]) { (operation,values) =>
            operation.getName match {
              case "setString" | "setInt" | "setLong" | "setBoolean" | "setObject" if values.length == 2 =>
                values(1) match {
                  case v: String => parameters(values(0).asInstanceOf[Int]) = v
                  case v: java.lang.Integer => parameters(values(0).asInstanceOf[Int]) = v.intValue
                  case v: java.lang.Long => parameters(values(0).asInstanceOf[Int]) = v.longValue
                  case v: java.lang.Boolean => parameters(values(0).asInstanceOf[Int]) = v.booleanValue
                  case v: UUID => parameters(values(0).asInstanceOf[Int]) = v
                  case _ => ()
                }
              case _ => ()
            }
            val observed = invoke(statement,operation,values)
            if (operation.getName != "executeQuery" || values != null) observed
            else {
              val bound = parameters.toVector.sortBy(_._1).map(_._2)
              seen.add(PostgresFrozenTransferRead.Query(sql,bound))
              val hiddenRow = hidden.exists(bound.contains) && (sql.startsWith("SELECT ordinal,generation=?") || sql.startsWith("SELECT owner=?,pg_catalog.encode(text_key"))
              val badWalk = skippedGeneration.nonEmpty && sql.startsWith("SELECT id FROM ONLY") && sql.contains("ch_generations")
              val badRoot = hiddenLineage.exists(bound.contains) && sql.startsWith("SELECT session_id,revision,profile,passage_format,passage_count,retired")
              if (!hiddenRow && !badWalk && !badRoot) observed
              else proxy(classOf[ResultSet]) { (m,a) =>
                if (hiddenRow && m.getName == "next") java.lang.Boolean.FALSE
                else if (badWalk && m.getName == "next") {
                  val result = observed.asInstanceOf[ResultSet]
                  var more = result.next()
                  while (more && skippedGeneration.contains(result.getObject(1,classOf[UUID]))) more = result.next()
                  java.lang.Boolean.valueOf(more)
                } else if (badRoot && m.getName == "getBoolean" && a(0) == java.lang.Integer.valueOf(6)) java.lang.Boolean.TRUE
                else invoke(observed,m,a)
              }
            }
          }
        }
      }
    }
  }

  private final case class ScanVisits(relation: String, visited: Long, rejected: Long)
  private def analyze(s: PostgresTransferFence.ReadSession, q: PostgresFrozenTransferRead.Query): Vector[ScanVisits] = {
    val encoded = Sql.one(s.connection,"EXPLAIN (ANALYZE, BUFFERS, FORMAT JSON) "+q.sql,q.args*)(_.getString(1)).get
    val result = ProductWire.parse(encoded).asArray.get.head.hcursor.downField("Plan").focus.get
    def loop(node: Json): Vector[ScanVisits] = {
      val c = node.hcursor
      val current = c.get[String]("Relation Name").toOption.map { relation =>
        val scans = c.get[String]("Node Type").toOption.get
        assert(Set("Index Scan","Index Only Scan","Tid Scan","Tid Range Scan")(scans),s"$relation in $scans")
        val loops = c.get[Long]("Actual Loops").getOrElse(0L)
        val rejected = loops*Vector("Rows Removed by Filter","Rows Removed by Index Recheck").map(c.get[Long](_).getOrElse(0L)).sum
        ScanVisits(relation,loops*c.get[Long]("Actual Rows").getOrElse(0L)+rejected,rejected)
      }
      current.toVector ++ c.get[Vector[Json]]("Plans").getOrElse(Vector.empty).flatMap(loop)
    }
    loop(result)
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
