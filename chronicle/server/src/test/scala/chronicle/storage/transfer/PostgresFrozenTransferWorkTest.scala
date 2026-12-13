package chronicle.storage.transfer

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import chronicle.{Fixtures as PgFixtures, Wire as ProductWire, *}
import chronicle.api.{CollectorCounters, CollectorPhase, CollectorProgressAck, CollectorProgressUpdate, IngestReceipt, OwnerReindexResult}
import chronicle.storage.transfer.Manifest.*
import chronicle.PostgresTransferBlockSeam.*
import chronicle.PostgresFrozenTransferRead.Query
import chronicle.PostgresTransferRenderSeam.*
import io.circe.Json
import java.lang.management.ManagementFactory
import java.lang.reflect.{InvocationTargetException, Proxy}
import java.nio.charset.StandardCharsets.UTF_8
import java.sql.{Connection, DriverManager, ResultSet}
import java.time.Instant
import java.util.{Properties, UUID}
import java.util.concurrent.{ConcurrentLinkedQueue, FutureTask, TimeUnit}
import java.util.concurrent.atomic.AtomicInteger
import org.postgresql.PGConnection
import ponygirls.runtime.JdbcConnectionFactory
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*
import scala.util.Using

abstract class PostgresFrozenTransferWorkSuite(renderer: Renderer) extends munit.FunSuite {
  import PostgresTransferFenceFixture.*
  import PostgresFrozenTransferRead.{NativeBytes, admit}

  private val one = Bounds(1,Bounds.Production.bytes)
  private val wider = Bounds(32,Bounds.Production.bytes)
  private val leaseSeconds = 300
  private def run[A](io: IO[A]): A = io.unsafeRunSync()
  private def refusal(io: IO[?]): Refusal = intercept[TransferFailure](run(io)).code
  private def ident(r: ResultSet, column: String): UUID = r.getObject(column,classOf[UUID])
  private def optId(r: ResultSet, column: String): Option[UUID] = Option(ident(r,column))
  private def at(r: ResultSet, column: String): Option[Instant] = Option(r.getTimestamp(column)).map(_.toInstant)
  private def of(c: Claim): Run = Run(c.jobId,c.runId)
  private def reopen(cursor: Option[Cursor]): Option[Cursor] = cursor.map(c => decodeCursor(encodeCursor(c)))
  private def frozen(db: Database): (PostgresTransferFence,Frozen) = {
    val fence = current(db)
    fence -> run(fence.freeze(request()))
  }
  private def page(fence: PostgresTransferFence, witness: Frozen, kind: Kind, after: Option[Cursor], bounds: Bounds): ParentPage =
    run(fence.readFrozen(witness)(s => new PostgresFrozenTransferWork(fence,renderer).parents(s,witness,kind,after,bounds)))
  private def block(fence: PostgresTransferFence, witness: Frozen, entry: Entry, offset: Long): IO[Bytes] =
    fence.readFrozen(witness)(s => new PostgresFrozenTransferWork(fence,renderer).block(s,entry,Window.Raw(offset)))
  private def scan(fence: PostgresTransferFence, witness: Frozen, kind: Kind, bounds: Bounds,
    after: Option[Cursor] = None): Vector[Record] = {
    val records = Vector.newBuilder[Record]
    var next = after
    var pages = 0
    var more = true
    while (more) {
      val p = page(fence,witness,kind,next,bounds)
      records ++= p.read.page.records
      next = reopen(p.read.page.next)
      more = next.nonEmpty
      pages += 1
      assert(pages < 300,"fixture scan did not terminate")
    }
    records.result()
  }
  private def assertPages(f: PostgresTransferFenceFixture.Fixture, fence: PostgresTransferFence, witness: Frozen, kind: Kind, expected: Vector[Record]): Unit = {
    val ordered = expected.sortBy(key)(using keyOrder)
    assert(scan(fence,witness,kind,one) == ordered,s"$kind changed product records in single-row pages")
    assert(scan(fence,witness,kind,wider) == ordered,s"$kind changed product records in wide pages")
    if (ordered.nonEmpty) {
      val byteBound = Bounds(wider.records,ordered.map(r => encode(r).size.toLong).max)
      val first = page(fence,witness,kind,None,byteBound)
      f.reopened { other =>
        val tail = first.read.page.next.toVector.flatMap(c => scan(other,witness,kind,byteBound,reopen(Some(c))))
        assert(first.read.page.records ++ tail == ordered,s"$kind did not resume after the emitted byte prefix")
      }
      if (first.read.page.records.size < ordered.size) assert(first.read.page.next.nonEmpty)
      val sample = seek(fence,witness,kind,key(ordered.head),Bounds(4,NativeBytes))
      val visits = sample.range ++ sample.points
      println(s"frozen-work kind=$kind indexes=${visits.map(_.index).distinct.mkString("/")} visits=${visits.map(_.visits).mkString("/")}")
    }
  }
  private final case class Visit(index: String, visits: Int, hits: Long, reads: Long)
  private def explain(c: Connection, query: Query, bounded: Int): Visit = {
    val json = Sql.one(c,s"EXPLAIN (ANALYZE, BUFFERS, SERIALIZE TEXT, FORMAT JSON) ${query.sql}",query.args*)(r => ProductWire.parse(r.getString(1))).get
    val root = json.hcursor.downArray.downField("Plan")
    val scan = if (root.get[String]("Node Type").toOption.contains("Limit")) root.downField("Plans").downArray else root
    assert(scan.get[String]("Node Type").toOption.exists(_.startsWith("Index")))
    assert(scan.downField("Index Cond").succeeded,"the actual statement did not seek the key")
    val index = scan.get[String]("Index Name").toOption.get
    val loops = scan.get[Int]("Actual Loops").toOption.get
    val rows = scan.get[Int]("Actual Rows").toOption.get
    val perLoop = rows + scan.get[Int]("Rows Removed by Filter").getOrElse(0) + scan.get[Int]("Rows Removed by Index Recheck").getOrElse(0)
    assertEquals(loops,1)
    assert(perLoop <= bounded,"the actual statement walked rows outside the requested range")
    Visit(index,perLoop,root.get[Long]("Shared Hit Blocks").getOrElse(0L),root.get[Long]("Shared Read Blocks").getOrElse(0L))
  }
  private final case class Seek(rows: Vector[Key], range: Vector[Visit], points: Vector[Visit])
  private def seek(fence: PostgresTransferFence, witness: Frozen, kind: Kind, after: Key, bound: Bounds): Seek =
    run(fence.readFrozen(witness) { s =>
      val reader = new PostgresFrozenTransferWork(fence,renderer)
      val cursor = Cursor(kind,ExportWitness.Source(witness).snapshot,CursorPosition.Keyset(after))
      val rows = reader.parents(s,witness,kind,Some(cursor),bound).read.page.records.map(key)
      val range = reader.orderedRange(s,kind,Some(after))
      val (prefix,_) = admit(kind,range.candidates(s.connection,bound.records),NativeBytes)
      val walks = Vector(explain(s.connection,range.sizeProbe(bound.records),bound.records)) ++
        Option.when(prefix.nonEmpty)(explain(s.connection,range.payload(prefix.size),prefix.size))
      assert(walks.forall(_.index == s"${range.order.relation}_pkey"),"the native primary key did not serve the range seek")
      // Each datum query binds the key of a consumed row, not the preceding cursor. A point query may use
      // another applicable index (e.g. the embedding-only one); explain still requires an indexed one-row visit.
      val points = rows.flatMap(reader.datumQueries(s,_)).map(explain(s.connection,_,1))
      Seek(rows,walks,points)
    })
  private def assertFrozenHold(fence: PostgresTransferFence, witness: Frozen, expected: Run): Unit = {
    val (state,runId,hold) = run(fence.readFrozen(witness) { s =>
      Sql.one(s.connection,s"SELECT state, run_id, lease_until FROM ONLY ${s.table("ch_jobs")} WHERE id=?",expected.job)(r =>
        (r.getString("state"),ident(r,"run_id"),at(r,"lease_until"))).get
    })
    assert(state == "Queued" && hold.exists(_.isAfter(witness.header.frozenAt)),"the interrupted worker did not leave an active queue hold")
    assertEquals(runId,expected.run)
    val jobs = page(fence,witness,Kind.Job,None,wider).read.page.records
    val exported = jobs.collectFirst { case job: Record.Job if job.job == expected.job => job }.get
    assertEquals((exported.state,exported.run,exported.holdUntil),(JobState.Queued,runId,hold))
  }
  private def take(archive: PostgresArchive, owner: String): Claim =
    archive.claim(archive.knownProfiles,ClaimScope.Owner(owner),leaseSeconds).getOrElse(fail("no product claim"))
  private def report(id: String, sequence: Long, instant: Instant): CollectorProgressUpdate =
    CollectorProgressUpdate(id,sequence,uuid(),CollectorPhase.Uploading,instant.toString,
      CollectorCounters(1,1,0,0,0,0,1,0,0,0,0,0,9007199254740993L),431L,213L,Some(300L),None)

  test("job export refuses a live lease and retains the absolute hold, charged attempt, failure stage, and waiting facts") {
    owned { f =>
      f.db.initialize()
      val archive = new PostgresArchive(f.db,f.config.copy(indexing=f.config.indexing.copy(providerBackoff=true)))
      val held = archive.ingest("a",WindowReuseFixtures.request(WindowReuseFixtures.messages(0,420)))
      val failed = archive.ingest("b",WindowReuseFixtures.request(WindowReuseFixtures.messages(0,200)))
      val complete = archive.ingest("c",PgFixtures.snapshot())
      val claim = take(archive,"a")
      assertEquals(claim.jobId,held.jobId)
      val fence = current(f.db)
      assertEquals(refusal(fence.freeze(request())),Refusal.LiveWork)
      assert(archive.progress(claim,2,7))
      val failure = ProviderFailure("model-timeout",IndexingStage.Embedding,ProviderFailureClass.Charged,None)
      val (consecutive,hold) = archive.holdProvider(claim,failure,5.seconds.fromNow) match {
        case ProviderOutcome.Held(n,until) => (n,until)
        case _ => fail("the product did not hold the leased attempt")
      }
      val broken = take(archive,"b")
      assertEquals(broken.jobId,failed.jobId)
      assert(archive.progress(broken,1,4))
      archive.fail(broken,IndexingBudget.exceededCode,IndexingStage.Embedding)
      val published = take(archive,"c")
      assertEquals(published.jobId,complete.jobId)
      assert(archive.progress(published,1,1))
      assert(archive.publishProblems(published,CurrentIndexDatabase.publication(published,false)))
      def saved(c: Claim, state: JobState, until: Option[Instant], failure: Option[(String,IndexingStage)],
        failures: Int, done: Int, total: Option[Int]): Record.Job = f.db.transaction { sql =>
        Sql.one[Record.Job](sql,"SELECT waiting_since,bulk,annotation_retry_epoch,transient_range,attempts FROM ch_jobs WHERE id=?",c.jobId) { r =>
          assert(r.getInt("attempts") > 0,"the fixture did not charge an attempt")
          Record.Job(c.jobId,RevisionId(c.sessionId,c.revision),c.profile,c.runId,state,r.getInt("attempts"),c.fence,until,failure.map(_._1),failure.map(_._2.toString),
            done,total,r.getLong("annotation_retry_epoch"),failures,Option(r.getObject("transient_range",classOf[java.lang.Integer])).map(_.intValue()),
            c.indexingEpoch,at(r,"waiting_since"),Option(r.getObject("bulk",classOf[java.lang.Boolean])).map(_.booleanValue()))
        }.get
      }
      val expected = Vector(saved(claim,JobState.Queued,Some(hold),Some(failure.code -> failure.stage),consecutive,0,None),
        saved(broken,JobState.Failed,None,Some(IndexingBudget.exceededCode -> IndexingStage.Embedding),0,1,Some(4)),
        saved(published,JobState.Complete,None,None,0,1,Some(1)))
      val witness = run(fence.freeze(request()))
      assertPages(f,fence,witness,Kind.Job,expected)
    }
  }

  test("collector reports and a shared cohort UUID remain owner-scoped; completion and retirement are different facts") {
    owned { f =>
      f.db.initialize()
      val archive = new PostgresArchive(f.db,f.config)
      val service = new PostgresOwnerReindex(f.db)
      val collectors = new PostgresCollectorProgressStore(f.db)
      val request = uuid()
      val instant = Instant.parse("2026-10-26T00:00:00.654321Z")
      val requests = Vector.newBuilder[Record]
      val members = Vector.newBuilder[Record]
      val collected = Vector.newBuilder[Record]
      Vector("a","b").zipWithIndex.foreach { (owner,i) =>
        val input = PgFixtures.snapshot()
        val initial = archive.ingest(owner,input)
        val first = take(archive,owner)
        def publish(c: Claim): UUID = {
          assert(archive.publishProblems(c,CurrentIndexDatabase.publication(c,false)))
          archive.session(owner,c.sessionId).view.generationId.get
        }
        val previous = publish(first)
        val plan = service.preview(owner)
        val receipt = service(owner,request,plan.targetProfile,plan.selectionHash,true)
        val (created,declared,epoch) = f.db.transaction { c =>
          val at = Sql.one(c,"SELECT created_at FROM ch_reindex_requests WHERE owner=? AND request_id=?",owner,request)(r => r.getTimestamp(1).toInstant).get
          val (job,runId,epoch) = Sql.one(c,"SELECT j.id,j.run_id,t.epoch FROM ch_jobs j JOIN ch_sources s ON s.id=j.session_id JOIN ch_owner_targets t ON s.owner=t.owner WHERE j.id=?",
            initial.jobId)(r => (r.getObject(1,classOf[UUID]),r.getObject(2,classOf[UUID]),r.getLong(3))).get
          (at,Run(job,runId),epoch)
        }
        if (i == 1) archive.ingest(owner,input.copy(requestId=uuid(),expectedRevision=initial.revision))
        val taken = take(archive,owner)
        val generation = publish(taken)
        val status = service.status(owner,request)
        assertEquals((status.complete,status.superseded),(if (i == 0) 1L -> 0L else 0L -> 1L))
        assertEquals(service(owner,request,plan.targetProfile,plan.selectionHash,true),receipt)
        val receiptJson = ProductWire.encode(OwnerReindexResult.codecJson,OwnerReindexResult(request,receipt.targetProfile,receipt.heads,
          receipt.queued,receipt.alreadyCurrent,receipt.invalidatedClaims))
        requests += Record.CohortRequest(owner,request,plan.targetProfile,plan.selectionHash,Value.SemanticJson(receiptJson),created)
        members += Record.CohortMember(owner,request,initial.sessionId,initial.revision,declared,epoch,Some(previous),
          Option.when(i == 0)(generation),Some(generation))
        assertEquals(intercept[DomainError](archive.pageChunks(owner,initial.sessionId,0,1,Some(chronicle.api.ContentView(initial.revision,Some(previous))))).code,
          "indexed-view-retired")
        val update = report("collector-shared",9007199254740993L+i,instant)
        CollectorProgress.validate(update)
        assertEquals(collectors.update(owner,update,instant),CollectorProgressAck(update.sequence,true))
        assertEquals(collectors.update(owner,update,instant.plusSeconds(5)),CollectorProgressAck(update.sequence,false))
        collectors.status(owner).foreach { (seen,received) =>
          assertEquals((seen,received),(update,instant))
          collected += Record.Collector(owner,seen.collectorId,seen.sequence,Value.SemanticJson(ProductWire.encode(CollectorProgressUpdate.codecJson,seen)),received)
        }
      }
      val (fence,witness) = frozen(f.db)
      assertPages(f,fence,witness,Kind.Collector,collected.result())
      assertPages(f,fence,witness,Kind.CohortRequest,requests.result())
      assertPages(f,fence,witness,Kind.CohortMember,members.result())
      val wrong = page(fence,witness,Kind.CohortMember,None,one).read.page.next
      assertEquals(refusal(fence.readFrozen(witness)(s => new PostgresFrozenTransferWork(fence,renderer).parents(s,witness,Kind.CohortRequest,wrong,one))),Refusal.InvalidCursor)
    }
  }

  test("real retries retain accepted opaque checkpoint lexemes and both hashes of references to ended work") {
    owned { f =>
      val config = f.config.copy(indexing=f.config.indexing.copy(incrementalPublication=false,providerBackoff=true))
      Using.resource(new Database(config,IndexProfileCatalog.current(config))) { db =>
        db.initialize()
        val archive = new PostgresArchive(db,config)
        val ann = new WindowReuseFixtures.Annotator("work transfer")
        val stoppedOwner = "b"
        val beforeFailure = new AtomicInteger(-1)
        val dispatched = new ConcurrentLinkedQueue[List[String]]()
        val embedder = new Embedder {
          def documents(owner: String, text: List[String]): IO[List[List[Double]]] = IO {
            if (owner == stoppedOwner) dispatched.add(text)
            if (beforeFailure.getAndDecrement() == 0) throw DomainError("model-timeout","fixture interrupted a later batch")
            text.map(_ => List(1e-10,-0.0,1.25))
          }
          def query(owner: String,text: String): IO[List[Double]] = IO.raiseError(new AssertionError("unexpected query"))
        }
        val worker = ModelFixtures.worker(archive,ann,embedder,config,new WorkerLog().logger)
        val messages = WindowReuseFixtures.messages(0,68)
        val initial = archive.ingest("a",WindowReuseFixtures.request(messages))
        assert(run(worker.once))
        val first = checkpoints(db)
        assert(first.exists(r => r.id.stage == Stage.Annotation && r.contentHash.nonEmpty))
        val extended = WindowReuseFixtures.messages(0,72)
        val appended = archive.ingest("a",WindowReuseFixtures.request(extended,Some(archive.headSnapshot("a",initial.sessionId).source),1))
        assert(run(worker.once))
        val prior = checkpoints(db)
        val lastPublished = archive.session("a",initial.sessionId).view.generationId.get
        val annotations = ann.calls.get()
        archive.retry("a",appended.jobId)
        assert(run(worker.once))
        assertEquals(ann.calls.get(),annotations)
        assert(archive.session("a",initial.sessionId).view.generationId.exists(_ != lastPublished))
        // A successful publication retires the run's embedding parts. A later model call failing during phase W
        // leaves its accepted first part in the current queued run, with no manufactured storage rows.
        beforeFailure.set(1)
        val stopped = archive.ingest(stoppedOwner,WindowReuseFixtures.request(WindowReuseFixtures.messages(0,config.indexing.embeddingBatchSize+1)))
        assert(run(worker.once))
        val expected = checkpoints(db)
        val embedded = expected.filter(r => r.id.run.job == stopped.jobId && r.id.stage == Stage.Embedding)
        assert(embedded.nonEmpty && embedded.forall(_.contentHash.isEmpty))
        assert(embedded.exists(r => opaque(r).contains("-0.0") && opaque(r).toLowerCase.contains("e-10")))
        val referenced = refs(db)
        val source = prior.map(r => r.id -> r).toMap
        val ended = prior.filter(_.id.run.job == appended.jobId).map(_.id.run.run).toSet
        assert(referenced.exists(r => r.id.run.job == appended.jobId && !ended(r.id.run.run) && ended(r.source.run.run)))
        assert(referenced.forall(r => source.get(r.source).exists(k => k.outputHash == r.outputHash && k.inputHash != r.inputHash)))
        val (fence,witness) = frozen(db)
        val stoppedRun = embedded.head.id.run
        assert(embedded.forall(_.id.run == stoppedRun))
        assertFrozenHold(fence,witness,stoppedRun)
        assertPages(f,fence,witness,Kind.Checkpoint,expected)
        assertPages(f,fence,witness,Kind.CheckpointRef,referenced)

        val beforeResume = dispatched.iterator().asScala.toVector
        assertEquals(beforeResume.map(_.size),Vector(config.indexing.embeddingBatchSize,1))
        val cancel = run(fence.beginCancel(witness.request.id))
        run(fence.thaw(cancel,negative(cancel),None))
        // Clear the hold through the product's operator action, not the database clock. This action does not
        // rotate an unfinished run. A real worker must reuse the first batch and dispatch only the failed second one.
        archive.retry(stoppedOwner,stopped.jobId)
        assert(run(worker.once))
        val finished = db.transaction(c => Sql.one(c,"SELECT state, run_id FROM ch_jobs WHERE id=?",stopped.jobId)(r =>
          r.getString("state") -> ident(r,"run_id"))).get
        assertEquals(finished,("Complete",stoppedRun.run))
        assert(archive.session(stoppedOwner,stopped.sessionId).view.generationId.nonEmpty)
        assert(dispatched.iterator().asScala.toVector == (beforeResume :+ beforeResume.last),"the resumed worker did not reuse the accepted embedding batch")
      }
    }
  }

  private def stage(text: String): Stage = text match {
    case "Annotation" => Stage.Annotation
    case "Embedding" => Stage.Embedding
    case _ => fail("unrecognized product checkpoint stage")
  }
  /** Independently capture the exact product text and coordinates, not decoded or re-rendered payload JSON. */
  private def checkpoints(db: Database): Vector[Record.Checkpoint] = db.transaction { c =>
    Sql.rows[Record.Checkpoint](c,"SELECT k.*,pg_catalog.convert_to(k.value,'UTF8') AS original FROM ch_index_checkpoints k") { r =>
      val coord = CheckpointId(Run(ident(r,"job_id"),ident(r,"run_id")),stage(r.getString("stage")),r.getInt("window_ordinal"),r.getInt("part"))
      Record.Checkpoint(coord,r.getString("input_hash"),r.getString("output_hash"),Option(r.getString("content_hash")),Value.Opaque(r.getBytes("original").toVector))
    }.toVector
  }
  private def opaque(row: Record.Checkpoint): String = row.payload match {
    case Value.Opaque(bytes) => new String(bytes.toArray,UTF_8)
    case _ => fail("expected captured opaque text")
  }
  private def refs(db: Database): Vector[Record.CheckpointRef] = db.transaction { c =>
    Sql.rows[Record.CheckpointRef](c,"SELECT * FROM ch_index_checkpoint_refs") { r =>
      val ref = CheckpointId(Run(ident(r,"job_id"),ident(r,"run_id")),stage(r.getString("stage")),r.getInt("window_ordinal"),r.getInt("part"))
      val target = CheckpointId(Run(ident(r,"source_job"),ident(r,"source_run")),stage(r.getString("source_stage")),r.getInt("source_window"),r.getInt("source_part"))
      Record.CheckpointRef(ref,target,r.getString("input_hash"),r.getString("output_hash"))
    }.toVector
  }

  test("active chains distinguish an absent row, a cleared marker, and a live kept decision after a retry") {
    owned { f =>
      val config = ModelFixtures.continuations(f.config)
      Using.resource(new Database(config,IndexProfileCatalog.current(config))) { db =>
        db.initialize()
        val archive = new PostgresArchive(db,config)
        val expectedAttempts = Vector.newBuilder[Record]
        val expectedPartials = Vector.newBuilder[Record]
        val expectedMarkers = Vector.newBuilder[Record]
        Vector("a" -> 0,"b" -> 1,"c" -> 2,"a" -> 0).foreach { (owner,i) =>
          val job = archive.ingest(owner,WindowReuseFixtures.request(WindowReuseFixtures.messages(0,4)))
          val beforeRetry = take(archive,owner)
          assertEquals(beforeRetry.jobId,job.jobId)
          archive.fail(beforeRetry,"model-timeout",IndexingStage.Annotation)
          archive.retry(owner,job.jobId)
          val claim = take(archive,owner)
          assertEquals(claim.jobId,job.jobId)
          val source = ProblemPassages.Source(claim.messages.decoded).next(ProblemPassages.SourceCursor.start).get
          val k = IndexCheckpoints.annotation(claim,0,ProblemPassages.input(source,None))
          def reserve(prefix: Boolean): Int = archive.reserveAnnotation(claim,k,prefix) match {
            case AnnotationReservation.Reserved(n) => n
            case _ => fail("real annotation reservation was not obtained")
          }
          val reserved = reserve(false)
          val epoch = db.transaction(c => Sql.one(c,"SELECT annotation_retry_epoch FROM ch_jobs WHERE id=?",job.jobId)(_.getLong(1))).get
          assert(epoch > 0)
          val window = AttemptWindow(of(claim),epoch,k.window)
          if (i != 2) {
            def part(from: Int,to: Int,summary: String) = ProblemPassages.Part(ProblemPassages.Point(from,0),ProblemPassages.Point(to,0),false,summary,List("kept"))
            val kept = ProblemPassages.Decision(Vector(part(0,1,"keep α")))
            val initial = AnnotationPartial(kept,source.fragments.size,1,1,Vector(1),uuid())
            archive.continueAnnotation(claim,k,reserved,initial)
            val (partial,last) = if (i == 0) {
              val next = reserve(true)
              val updated = initial.copy(kept=ProblemPassages.Decision(kept.parts :+ part(1,2,"another kept β")),
                covered=2,continuations=2,stops=Vector(1,2))
              archive.continueAnnotation(claim,k,next,updated)
              (updated,next)
            } else (initial,reserved)
            archive.loadPartial(claim,k) match {
              case found @ PartialLoad.Found(saved,rows,chain) =>
                assertEquals(chain,Some(partial.chain))
                assertEquals(ProductWire.parse(saved.kept.get),partial.keptJson)
                val state = ProblemPassages.State.start(claim.sessionId,claim.runId)
                val resumable = ProblemPassages.resumable(state,source,claim.profile,k,found,
                  (window,covered,carry) => scala.util.Try(ProblemPassageHttp.request(config.annotation,ProblemPassages.tail(window,covered),carry)).isSuccess)
                assertEquals(resumable,Right(partial))
                rows.foreach { recorded =>
                  expectedAttempts += Record.Attempt(window,recorded.attempt,k.inputHash,claim.fence,recorded.reason,None,recorded.keptHash,recorded.chain)
                }
                if (i == 0) expectedPartials += Record.Partial(window,claim.profile,k.contentHash.get,k.inputHash,last,partial.windowFragments,
                  partial.covered,partial.continuations,partial.stops,partial.chain,saved.format.get,Value.SemanticJson(partial.keptJson),partial.keptHash)
              case _ => fail("real kept work was not resumable")
            }
            if (i == 1) {
              archive.discardPartial(claim,k)
              assertEquals(archive.loadPartial(claim,k),PartialLoad.Missing(1))
            }
            expectedMarkers += Record.ActiveChain(window,Option.when(i == 0)(partial.chain))
          } else {
            val decision = ProblemPassages.Decision(Vector(ProblemPassages.Part.context(ProblemPassages.Point(0,0),source.terminal)))
            archive.acceptAnnotation(claim,k,reserved,0,CheckpointJson.decision(decision))
            expectedAttempts += Record.Attempt(window,reserved,k.inputHash,claim.fence,None,Some(0),None,None)
          }
          // Leave each current run held, not claimable while setting up the next source of the same owner.
          assert(archive.holdTransient(claim,Some(IndexingStage.Annotation),5.seconds.fromNow).isInstanceOf[TransientOutcome.Held])
        }
        val native = db.transaction(c => Sql.one(c,"SELECT max(pg_catalog.pg_column_size(kept)),max(pg_catalog.octet_length(kept::text)) FROM ch_annotation_partials")
          (r => (r.getLong(1),r.getLong(2)))).get
        val (fence,witness) = frozen(db)
        val started = System.nanoTime()
        val (partialPage,allocated) = run(fence.readFrozen(witness) { s =>
          val before = allocation()
          val found = new PostgresFrozenTransferWork(fence,renderer).parents(s,witness,Kind.Partial,None,wider)
          found -> (allocation()-before)
        })
        println(s"frozen-work kept storedMax=${native._1} textMax=${native._2} framed=${partialPage.read.frameBytes} wallMs=${(System.nanoTime()-started)/1000000} allocatedBytes=$allocated")
        assertPages(f,fence,witness,Kind.Attempt,expectedAttempts.result())
        assertPages(f,fence,witness,Kind.Partial,expectedPartials.result())
        assertPages(f,fence,witness,Kind.ActiveChain,expectedMarkers.result())
      }
    }
  }

  test("a product start retargets unfinished work and exports its continuing coordinates without inventing a run") {
    owned { f =>
      f.db.initialize()
      val original = new PostgresArchive(f.db,f.config)
      def pending(owner: String): (IngestReceipt,Run) = {
        val receipt = original.ingest(owner,PgFixtures.snapshot())
        val claim = take(original,owner)
        archiveHold(original,claim)
        receipt -> of(claim)
      }
      val old = Vector("a","b").map(pending)
      val changed = EmbeddingSpaceCases.space(f.config,"space-next")
      Using.resource(new Database(changed,IndexProfileCatalog.current(changed))) { db =>
        db.initialize()
        val archive = new PostgresArchive(db,changed)
        val expected = old.zip(Vector("a","b")).map { case ((receipt,ended),owner) =>
          // Read the replacement's binding independently of the link (the old run has already ended).
          val next = db.transaction { c =>
            Sql.one(c,"SELECT id,run_id FROM ch_jobs WHERE session_id=? AND profile=? AND state='Queued'",receipt.sessionId,changed.profile)(r => Run(ident(r,"id"),ident(r,"run_id"))).get
          }
          assert(next != ended)
          assertEquals(archive.session(owner,receipt.sessionId).view.revision,receipt.revision)
          Record.Continuation(next,ended)
        }
        val (fence,witness) = frozen(db)
        assertPages(f,fence,witness,Kind.Continuation,expected)
      }
    }
  }

  private def archiveHold(archive: PostgresArchive, claim: Claim): Unit = {
    val cause = ProviderFailure("model-timeout",IndexingStage.Embedding,ProviderFailureClass.Charged,None)
    assert(archive.holdProvider(claim,cause,5.seconds.fromNow).isInstanceOf[ProviderOutcome.Held])
  }

  test("actual size, payload and lookup statements seek past a longer legitimate collector prefix") {
    owned { f =>
      f.db.initialize()
      val store = new PostgresCollectorProgressStore(f.db)
      val instant = Instant.parse("2026-10-26T00:00:00.123456Z")
      def update(id: String): Unit = {
        val value = report(id,1L,instant)
        assert(store.update("a",value,instant).accepted)
      }
      val marker = "m"
      update(marker)
      (0 until 8).foreach(i => update(s"z-$i"))
      val bound = Bounds(4,NativeBytes)
      val after = Key(Kind.Collector,Vector(Part.Text("a"),Part.Text(marker)))
      val expected = Vector.tabulate(bound.records)(i => Key(Kind.Collector,Vector(Part.Text("a"),Part.Text(s"z-$i"))))
      val (fence,first) = frozen(f.db)
      val sparse = seek(fence,first,Kind.Collector,after,bound)
      val cancel = run(fence.beginCancel(first.request.id))
      run(fence.thaw(cancel,negative(cancel),None))
      (0 until 80).foreach(i => update(s"a-$i"))
      val dense = run(fence.freeze(request()))
      val longer = seek(fence,dense,Kind.Collector,after,bound)
      assert(sparse.rows == expected && longer.rows == expected,"lookup parameters are not the admitted page's keys")
      assertEquals(longer.range.map(_.visits),sparse.range.map(_.visits))
      assertEquals(longer.points.map(_.visits),sparse.points.map(_.visits))
      println(s"frozen-work shifted collector prefix: sparse range=${sparse.range} points=${sparse.points}; dense range=${longer.range} points=${longer.points}")
    }
  }

  /** Generate the actual wide worker output rather than writing checkpoint rows. The annotation and embedding
    * widths are normal production-path limits; only the double lexemes are chosen to straddle admission. */
  private def wideCheckpoint(f: PostgresTransferFenceFixture.Fixture, number: Double)(check: (Database,Record.Checkpoint,Record.Checkpoint,Long) => Unit): Unit = {
    val width = ponygirls.retrieval.Vectors.maxDimensions
    val config = f.config.copy(embedding=f.config.embedding.copy(dimensions=width,maxResponseBytes=2*BlockBytes),
      indexing=f.config.indexing.copy(providerBackoff=true))
    Using.resource(new Database(config,IndexProfileCatalog.current(config))) { db =>
      db.initialize()
      val archive = new PostgresArchive(db,config)
      val ann = new WindowReuseFixtures.Annotator("wide vectors")
      val vectors = List(1e-10,-0.0) ::: List.fill(width-2)(number)
      val calls = new AtomicInteger(0)
      val embedder = new Embedder {
        def documents(owner: String, text: List[String]): IO[List[List[Double]]] = IO {
          if (calls.getAndIncrement() != 0) throw DomainError("model-timeout","fixture interrupted a later batch")
          text.map(_ => vectors)
        }
        def query(owner: String,text: String): IO[List[Double]] = IO.raiseError(new AssertionError("unexpected query"))
      }
      val worker = ModelFixtures.worker(archive,ann,embedder,config,new WorkerLog().logger)
      val batch = config.indexing.embeddingBatchSize
      val receipt = archive.ingest("a",WindowReuseFixtures.request(WindowReuseFixtures.messages(0,batch+1)))
      assert(run(worker.once))
      assertEquals(calls.get(),2,"the fixture stopped after committing the first embedding part")
      val rows = checkpoints(db).filter(_.id.run.job == receipt.jobId)
      val annotation = rows.find(_.id.stage == Stage.Annotation).get
      val embedding = rows.find(_.id.stage == Stage.Embedding).get
      assert(opaque(embedding).contains("-0.0") && opaque(embedding).toLowerCase.contains("e-10"))
      val stored = db.transaction(c => Sql.one(c,"SELECT pg_catalog.pg_column_size(value) FROM ch_index_checkpoints WHERE job_id=? AND stage='Embedding'",receipt.jobId)(_.getLong(1))).get
      check(db,annotation,embedding,stored)
    }
  }
  private def bytesOf(record: Record.Checkpoint): Bytes = record.payload match {
    case Value.Opaque(bytes) => bytes
    case _ => fail("expected exact independently captured checkpoint bytes")
  }
  private def allocation(): Long = ManagementFactory.getThreadMXBean match {
    case bean: com.sun.management.ThreadMXBean if bean.isThreadAllocatedMemoryEnabled => bean.getThreadAllocatedBytes(Thread.currentThread().threadId())
    case _ => 0L
  }

  test("a shortened parent page leaves the raw descriptor for resume; a reopened last block verifies the whole checkpoint") {
    owned { f => wideCheckpoint(f,0.12345678901234567) { (db,annotation,embedding,stored) =>
      val raw = bytesOf(embedding)
      assert(raw.size > BlockBytes,"the worker did not produce a blocked checkpoint")
      val (fence,witness) = frozen(db)
      assertFrozenHold(fence,witness,embedding.id.run)
      val first = page(fence,witness,Kind.Checkpoint,None,Bounds(wider.records,encode(annotation).size.toLong))
      assert(first.read.page.records == Vector(annotation))
      assert(first.fields.isEmpty,"a descriptor escaped the unconsumed suffix")
      val saved = reopen(first.read.page.next)
      val (entry,tail) = f.reopened { other =>
        val started = System.nanoTime()
        val (second,allocated) = run(other.readFrozen(witness) { s =>
          val before = allocation()
          val found = new PostgresFrozenTransferWork(other,renderer).parents(s,witness,Kind.Checkpoint,saved,wider)
          found -> (allocation()-before)
        })
        val elapsed = (System.nanoTime()-started)/1000000
        val ref = ValueRef(raw.size,Digest.hash(raw))
        assert(second.read.page.records == Vector(embedding.copy(payload=Value.Blocked(ValueForm.Opaque,ref))))
        val held = second.fields match {
          case Vector(PreparedField(value,Grid.Raw)) => value
          case _ => fail("no exact raw descriptor was returned with its parent")
        }
        assert(held.ref == ref && held.parent == key(embedding) && held.field == ValueField.Payload)
        val visits = run(other.readFrozen(witness) { s =>
          val reader = new PostgresFrozenTransferWork(other,renderer)
          reader.orderedRange(s,Kind.Checkpoint,Some(key(annotation)))
          reader.datumQueries(s,key(embedding)).map(explain(s.connection,_,1))
        })
        println(s"frozen-work raw stored=$stored expanded=${raw.size} nativeCharge=${second.read.nativeBytes} framed=${second.read.frameBytes} wallMs=$elapsed allocatedBytes=$allocated lookups=$visits")
        val early = run(block(other,witness,held,0))
        assert(early == raw.take(BlockBytes))
        assertEquals(refusal(block(other,witness,held,1)),Refusal.InvalidBytes)
        assertEquals(refusal(block(other,witness,held.copy(ref=held.ref.copy(sha256=digest("equal length, wrong bytes"))),0)),Refusal.InvalidBytes)
        assertEquals(refusal(block(other,witness,held.copy(locator=Locator(Vector.empty)),0)),Refusal.InvalidBytes)
        held -> early
      }
      f.reopened { other =>
        val start = System.nanoTime()
        val last = run(block(other,witness,entry,BlockBytes))
        assert(tail ++ last == raw)
        println(s"frozen-work raw late window bytes=${last.size} wallMs=${(System.nanoTime()-start)/1000000}")
      }
      val cancel = run(fence.beginCancel(witness.request.id))
      assertEquals(refusal(block(fence,witness,entry,BlockBytes)),Refusal.SourceChanged)
      val eof = reopen(Some(Cursor(Kind.Checkpoint,ExportWitness.Source(witness).snapshot,CursorPosition.Keyset(key(embedding)))))
      assertEquals(refusal(fence.readFrozen(witness)(s => new PostgresFrozenTransferWork(fence,renderer).parents(s,witness,Kind.Checkpoint,eof,one))),Refusal.SourceChanged)
      run(fence.thaw(cancel,negative(cancel),None))
    }}
  }

  test("a compressed worker checkpoint that exceeds the extraction budget refuses without advancing") {
    owned { f => wideCheckpoint(f,1.2345678901234567e-20) { (db,annotation,embedding,stored) =>
      assert(stored < BlockBytes && bytesOf(embedding).size > BlockBytes)
      val (fence,witness) = frozen(db)
      assertFrozenHold(fence,witness,embedding.id.run)
      val first = page(fence,witness,Kind.Checkpoint,None,wider)
      assert(first.read.page.records == Vector(annotation) && first.fields.isEmpty)
      val after = reopen(first.read.page.next)
      assert(after.nonEmpty)
      val start = System.nanoTime()
      val (error,allocated) = run(fence.readFrozen(witness) { s =>
        val before = allocation()
        val failed = intercept[TransferFailure](new PostgresFrozenTransferWork(fence,renderer).parents(s,witness,Kind.Checkpoint,after,wider))
        failed.code -> (allocation()-before)
      })
      assertEquals(error,Refusal.Limit)
      println(s"frozen-work raw refused stored=$stored expanded=${bytesOf(embedding).size} wallMs=${(System.nanoTime()-start)/1000000} allocatedBytes=$allocated")
      assert(run(fence.standing) == SourceStanding.Frozen(witness))
    }}
  }

  private final class Sessions(beforeCommit: Int => Unit) extends JdbcConnectionFactory {
    private val seen = new ConcurrentLinkedQueue[Integer]()
    def pids: Vector[Int] = seen.iterator().asScala.map(_.intValue()).toVector
    def open(url: String, properties: Properties): Connection = {
      val c = DriverManager.getConnection(url,properties)
      val pid = c.unwrap(classOf[PGConnection]).getBackendPID
      seen.add(pid)
      Proxy.newProxyInstance(classOf[Connection].getClassLoader,Array(classOf[Connection]),(_,method,args) => {
        if (method.getName == "commit") beforeCommit(pid)
        try method.invoke(c,Option(args).getOrElse(Array.empty[Object])*) catch { case e: InvocationTargetException => throw e.getCause }
      }).asInstanceOf[Connection]
    }
  }
  test("a waiting checked work page observes the committed cancellation, not its pre-wait snapshot") {
    owned { f =>
      f.db.initialize()
      val archive = new PostgresArchive(f.db,f.config)
      archive.ingest("a",PgFixtures.snapshot())
      val (fence,witness) = frozen(f.db)
      Using.resource(f.connection()) { observe =>
        Sql.exec(observe,"ALTER ROLE CURRENT_USER SET default_transaction_isolation TO 'repeatable read'")
        val sessions = new Sessions(_ => ())
        Using.resource(Database.withFactory(f.config,f.db.profiles,sessions)) { readerDb =>
          val other = current(readerDb)
          assert(page(other,witness,Kind.Job,None,one).read.page.records.nonEmpty)
          val waitFor = 10.seconds
          val read = other.readFrozen(witness)(s => new PostgresFrozenTransferWork(other,renderer).parents(s,witness,Kind.Job,None,one))
          val reader = new FutureTask[Refusal](() => refusal(read))
          val holder = new Sessions(pid => {
            Thread.ofPlatform().daemon().start(reader)
            val until = waitFor.fromNow
            def waiting(): Boolean = sessions.pids.exists { p =>
              Sql.one(observe,"""SELECT EXISTS(SELECT 1 FROM pg_catalog.pg_locks w JOIN pg_catalog.pg_locks h
                ON h.locktype=w.locktype AND h.database=w.database AND h.classid=w.classid AND h.objid=w.objid AND h.objsubid=w.objsubid
                WHERE w.pid=? AND h.pid=? AND w.locktype='advisory' AND w.mode='ShareLock' AND NOT w.granted AND h.granted)""",p,pid)(_.getBoolean(1)).contains(true)
            }
            var blocked = false
            while (!blocked && until.hasTimeLeft() && !reader.isDone) blocked = waiting()
            assert(blocked,"the independent observer did not see the reader waiting for the holder's lock")
          })
          val cancel = Using.resource(Database.withFactory(f.config,f.db.profiles,holder))(db => run(current(db).beginCancel(witness.request.id)))
          assertEquals(reader.get(waitFor.toSeconds,TimeUnit.SECONDS),Refusal.SourceChanged)
          run(fence.thaw(cancel,negative(cancel),None))
          val next = run(fence.freeze(request()))
          val oldCursor = Cursor(Kind.Job,ExportWitness.Source(witness).snapshot,CursorPosition.Keyset(Key(Kind.Job,Vector(Part.Id(uuid())))))
          assertEquals(refusal(fence.readFrozen(next)(s => new PostgresFrozenTransferWork(fence,renderer).parents(s,next,Kind.Job,reopen(Some(oldCursor)),one))),Refusal.InvalidCursor)
        }
      }
    }
  }

  test("a locale key index is refused without falling back to an expression sort") {
    owned { f =>
      f.db.initialize()
      val instant = Instant.parse("2026-10-26T00:00:00Z")
      val store = new PostgresCollectorProgressStore(f.db)
      assert(store.update("a",report("collector-a",1,instant),instant).accepted)
      f.db.transaction { c =>
        Sql.exec(c,"CREATE COLLATION work_locale (provider = icu, locale = 'en')")
        Sql.exec(c,"ALTER TABLE ch_collector_progress ALTER COLUMN collector_id TYPE text COLLATE work_locale")
      }
      val (fence,witness) = frozen(f.db)
      val read = fence.readFrozen(witness)(s => new PostgresFrozenTransferWork(fence,renderer).parents(s,witness,Kind.Collector,None,one))
      assertEquals(refusal(read),Refusal.SourceLayout)
    }
  }
}

// F3b2f also runs this suite with the production single-datum renderer.
final class PostgresFrozenTransferWorkTest extends PostgresFrozenTransferWorkSuite(new Renderer {
  override def admit(s: PostgresTransferFence.ReadSession, kind: Kind, q: Query): Admitted = new Admitted {
    override def nativeCharge: NativeCharge = NativeCharge(0,0,0)
    private def read(): (Json,Bytes) = {
      val json = Sql.one(s.connection,q.sql,q.args*)(r => ProductWire.parse(r.getString(1)))
        .getOrElse(throw TransferFailure(Refusal.InvalidBytes,Some(kind)))
      json -> canonicalJson(json)
    }
    override def prove(): Proof = {
      val (json,bytes) = read()
      Proof(json,ValueRef(bytes.size,Digest.hash(bytes)))
    }
    override def window(expected: ValueRef, offset: Long): Bytes = {
      val (_,bytes) = read()
      if (ValueRef(bytes.size,Digest.hash(bytes)) != expected) throw TransferFailure(Refusal.InvalidBytes,Some(kind))
      bytes.slice(offset.toInt,offset.toInt+BlockBytes)
    }
  }
})
