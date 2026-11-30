package ponygirls.retrieval.postgres

import cats.effect.{Deferred,IO,Ref,Resource}
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import org.http4s.{Response,Status}
import org.http4s.client.Client
import ponygirls.auth.{IndexingChoice,IndexingPolicy}
import ponygirls.retrieval.*
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.time.Instant
import scala.concurrent.duration.*

/** Account-controlled indexing, stated against the port and run on both implementations. */
abstract class IndexingPreferenceGateTest extends BackendSuite {
  import ControlledFixtures.*
  import IndexingChoice.*
  /** The account-controlled index of a fixture's namespace; `db.index` is the same rows without account control. */
  protected final class Controlled(val db: IndexFixture,val policy: IndexingPolicy) {
    val owner=s"${db.namespace}\u0000/α"
    val editor=s"${db.namespace}/editor"
    val index=db.open(db.profile,db.candidatesPerLeg,Some(policy))
    def choice(owner: String,value: IndexingChoice): Unit = db.backend.choose(policy,owner,value)
    def projected(id: String,text: String): SourceProjection = source(id,text,Set("reader")).copy(owners=Set(owner))
    def put(s: SourceProjection): Unit = index.put(s)
    def search(mode: RetrievalMode,text: String="alpha"): RetrievalPage = search(index,query(mode).copy(text=text),vector)
    def search(store: IndexUnderTest,q: RetrievalQuery,v: List[Double]): RetrievalPage = store.unit(_.search(q,Option.when(q.mode!=RetrievalMode.Lexical)(v)))
    def claim(): Option[WorkClaim] = index.unit(_.claim(120,Instant.now()))
    def publish(claim: WorkClaim,v: List[Double]=vector): Unit = index.unit { u =>
      u.accept(claim,0,List.fill(claim.chunks.size)(v))
      u.publish(claim)
      ()
    }
    def worker(client: EmbeddingClient): IndexingWorker = new IndexingWorker(index.store,client,1,120,500.millis,IO.realTimeInstant,_ => IO.unit)
  }
  protected def controlled(p: Option[RetrievalProfile]=Some(profile),defaultEnabled: Boolean=true): Controlled =
    new Controlled(fixture(p),IndexingPolicy(defaultEnabled,allowOptIn=true,allowOptOut=true))
  /** The chunk bodies the lexical index holds for the namespace, where an implementation has rows a case can read. */
  protected def indexedBodies(namespace: String): Option[List[String]]
  /** Scoped recording transport: runs the production admission, credential and JSON pipeline, with no external models. */
  private def provider(calls: Ref[IO,List[List[String]]],telemetry: EmbeddingTelemetry=EmbeddingTelemetry.noop)(beforeResponse: List[String] => IO[Unit]): Resource[IO,EmbeddingClient] =
    Resource.make(IO.blocking(Files.createTempFile("indexing-gate-credential",".txt")))(file => IO.blocking(Files.delete(file))).evalMap { file =>
      val transport=Client[IO](request => Resource.eval(request.as[String].flatMap { raw =>
        val inputs=io.circe.parser.parse(raw).flatMap(_.hcursor.get[List[String]]("input")).fold(throw _,identity)
        calls.update(_:+inputs) *> beforeResponse(inputs).as(Response[IO](Status.Ok).withEntity("""{"data":[{"index":0,"embedding":[1,0,0]}]}"""))
      }))
      val endpoint=EmbeddingEndpoint("http://localhost/fixture","recording","v1",3,false,"doc:","query:","cosine",file.toString,15.seconds,4096,1,4096,8192)
      EmbeddingClient.make(transport,endpoint,1,1,telemetry)
    }

  test("Effectual-GoodCommunication: opt-out hides and retains both indexes, parks newer payloads without deriving lexical entries or sending them") {
    val f=controlled(); val old=f.projected("artifact","alpha original")
    (for {
      calls <- Ref.of[IO,List[List[String]]](Nil)
      _ <- provider(calls)(_ => IO.unit).use { client =>
        val worker=f.worker(client)
        for {
          _ <- IO.blocking(f.put(old))
          _ <- worker.once.map(assertEquals(_,true))
          original <- IO.blocking(List(RetrievalMode.Lexical,RetrievalMode.Semantic,RetrievalMode.Hybrid).map(f.search(_)))
          _ <- IO.blocking {
            f.choice(f.owner,Disable)
            original.foreach { page => assertEquals(page.total,1L) }
            List(RetrievalMode.Lexical,RetrievalMode.Semantic,RetrievalMode.Hybrid).foreach { mode =>
              val hidden=f.search(mode)
              assertEquals((hidden.hits,hidden.total,hidden.pending),(Nil,0L,0L))
            }
            f.choice(f.owner,Enable)
            assertEquals(List(RetrievalMode.Lexical,RetrievalMode.Semantic,RetrievalMode.Hybrid).map(f.search(_)),original)
            f.choice(f.owner,Disable)
            f.put(old.copy(version="version-2",chunks=List(InputChunk("new","alpha\u0000changed",provenance))))
            f.put(f.projected("new-source","alpha newly written"))
            indexedBodies(f.db.namespace).foreach(assertEquals(_,List("alpha original")))
            assertEquals(f.search(RetrievalMode.Lexical).total,0L)
            assertEquals(f.search(RetrievalMode.Semantic).pending,0L)
          }
          _ <- worker.once.map(assertEquals(_,false))
          _ <- calls.get.map(assertEquals(_,List(List("doc:alpha original"))))
          _ <- IO.blocking {
            f.choice(f.owner,Enable)
            val lexical=f.search(RetrievalMode.Lexical)
            assertEquals(lexical.hits.map(_.chunk.text).toSet,Set("alpha\u0000changed","alpha newly written"))
            assertEquals(f.search(RetrievalMode.Lexical,"original").total,0L)
            val semantic=f.search(RetrievalMode.Semantic)
            assertEquals((semantic.hits,semantic.pending),(original(1).hits,2L))
          }
          _ <- worker.once.map(assertEquals(_,true))
          _ <- worker.once.map(assertEquals(_,true))
          _ <- worker.once.map(assertEquals(_,false))
          _ <- calls.get.map(values => assertEquals(values.drop(1).toSet,Set(List("doc:alpha\u0000changed"),List("doc:alpha newly written"))))
          _ <- IO.blocking {
            indexedBodies(f.db.namespace).foreach(bodies => assertEquals(bodies.toSet,Set("alpha\u0000changed","alpha newly written")))
            val semantic=f.search(RetrievalMode.Semantic)
            assertEquals((semantic.hits.map(_.version).toSet,semantic.pending),(Set("version-1","version-2"),0L))
          }
        } yield ()
      }
    } yield ()).unsafeRunSync()
  }

  test("Blackbox-GoodCommunication: default-off lexical-only, multi-owner policy, and explicit source removal") {
    val f=controlled(None,defaultEnabled=false)
    val source=f.projected("cold","alpha cold").copy(owners=Set(f.owner,f.editor))
    f.put(source)
    f.put(f.projected("unknown","alpha unknown").copy(owners=Set.empty))
    assertEquals(f.search(RetrievalMode.Lexical).total,0L)
    f.choice(f.owner,Enable)
    assertEquals(f.search(RetrievalMode.Lexical).total,0L)
    f.choice(f.editor,Enable)
    val lexical=f.search(RetrievalMode.Lexical)
    assertEquals(lexical.hits.map(_.id),List("cold"))
    assertEquals(f.search(RetrievalMode.Lexical,"").hits,lexical.hits.map(_.copy(score=0.0)))
    assert(f.index.unit(_.visible(query(RetrievalMode.Lexical),lexical.hits.head)))
    f.choice(f.owner,Disable)
    assert(!f.index.unit(_.visible(query(RetrievalMode.Lexical),lexical.hits.head)))
    f.index.remove(source.id)
    f.choice(f.owner,Enable)
    assertEquals(f.search(RetrievalMode.Lexical).total,0L)
  }

  test("Blackbox-GoodCommunication: legacy publication is reattributed by indexed version without borrowing its editor's policy") {
    val f=controlled(); val old=f.projected("item","alpha old")
    // An old backend published this exact revision with no stored owner keys.
    f.db.index.put(old); f.db.index.publishAll()
    val published=f.db.index.search(query(RetrievalMode.Semantic)).hits.head
    val lexicalPin=f.db.index.search(query(RetrievalMode.Lexical)).hits.head
    assertEquals(f.search(RetrievalMode.Semantic).total,0L)
    assertEquals(f.search(RetrievalMode.Lexical).total,0L)
    val edited=old.copy(version="version-2",chunks=List(InputChunk("edit","alpha revised",provenance)),owners=Set(f.editor))
    f.put(edited)
    f.choice(f.owner,Disable)
    f.index.unit { u => u.backfillPublishedOwners(old.id) { version =>
      assertEquals(version,old.version)
      Set(f.owner)
    } }
    assertEquals(f.search(RetrievalMode.Lexical).hits.map(_.version),List(edited.version))
    List(RetrievalMode.Semantic,RetrievalMode.Hybrid).foreach { mode =>
      val hidden=f.search(mode)
      assertEquals((hidden.hits,hidden.total,hidden.pending),(Nil,0L,1L))
      assert(!f.index.unit(_.visible(query(mode),published)))
    }
    f.choice(f.owner,Enable)
    assert(!f.index.unit(_.visible(query(RetrievalMode.Lexical),lexicalPin)))
    assertEquals(f.search(RetrievalMode.Semantic).hits,List(published))
    val pinned=f.search(RetrievalMode.Semantic).hits.head
    assert(f.index.unit(_.visible(query(RetrievalMode.Semantic),pinned)))
    f.choice(f.owner,Disable)
    assert(!f.index.unit(_.visible(query(RetrievalMode.Semantic),pinned)))
    f.publish(f.claim().get)
    assertEquals(f.search(RetrievalMode.Semantic).hits.map(_.version),List(edited.version))
  }

  test("a disabled new editor parks the head but does not withdraw an independently eligible older publication") {
    val f=controlled()
    val previous=f.projected("shared-item","alpha approved revision")
    f.put(previous)
    f.publish(f.claim().get)
    val pinned=f.search(RetrievalMode.Semantic).hits.head
    f.choice(f.editor,Disable)
    val changed=previous.copy(version="version-2",owners=Set(f.owner,f.editor),chunks=List(InputChunk("edit","alpha unapproved edit",provenance)))
    f.put(changed)
    assertEquals(f.claim(),None)
    assertEquals(f.search(RetrievalMode.Lexical).hits,Nil)
    List(RetrievalMode.Semantic,RetrievalMode.Hybrid).foreach { mode =>
      val page=f.search(mode)
      assertEquals(page.hits.map(h => (h.version,h.generation,h.chunk.text)),List((pinned.version,pinned.generation,pinned.chunk.text)))
      assertEquals((page.total,page.pending),(1L,0L))
      assert(f.index.unit(_.visible(query(mode),pinned)))
    }
    f.choice(f.owner,Disable)
    assertEquals(f.search(RetrievalMode.Semantic).total,0L)
  }

  test("Blackbox-GoodCommunication: unavailable legacy attribution stays hidden and schedules one head rebuild") {
    val f=controlled(); val s=f.projected("legacy","alpha legacy")
    f.db.index.put(s); f.db.index.publishAll()
    val old=f.db.index.search(query(RetrievalMode.Semantic)).hits.head
    f.put(s)
    (1 to 2).foreach { _ =>
      f.index.unit(_.backfillPublishedOwners(s.id)(_ => Set.empty))
      val hidden=f.search(RetrievalMode.Semantic)
      assertEquals((hidden.total,hidden.pending),(0L,1L))
    }
    f.publish(f.claim().get)
    assertEquals(f.claim(),None)
    val repaired=f.search(RetrievalMode.Semantic)
    assertEquals((repaired.total,repaired.pending),(1L,0L))
    assertNotEquals(repaired.hits.head.generation,old.generation)
  }

  test("Blackbox-GoodCommunication: off/on fences checkpoint, accept and publish even before another worker reclaims") {
    val f=controlled(); val s=f.projected("two","alpha first")
    f.put(s.copy(chunks=s.chunks :+ InputChunk("second","alpha second",provenance)))
    val old=f.claim().get
    f.index.unit(_.accept(old,0,List(vector)))
    def stale(ops: RetrievalUnit => Any): Unit = assertEquals(intercept[RetrievalError](f.index.unit(ops)).code,"stale-claim")
    f.choice(f.owner,Disable)
    assertEquals(f.claim(),None)
    stale(_.renew(old,120))
    stale(_.accepted(old,0,1))
    stale(_.accept(old,1,List(vector)))
    stale(_.publish(old))
    f.choice(f.owner,Enable)
    stale(_.accept(old,1,List(vector)))
    stale(_.publish(old))
    assertEquals(f.index.unit(_.fail(old,Instant.now())),None)
    val reclaimed=f.claim().get // without waiting for lease expiry
    assertEquals(reclaimed.jobId,old.jobId)
    assertEquals(f.index.unit(_.accepted(reclaimed,0,1)),Some(List(vector)))
    assertEquals(f.index.unit(_.accepted(reclaimed,1,1)),None)
    f.index.unit(_.accept(reclaimed,1,List(vector)))
    f.index.unit(_.publish(reclaimed))
    assertEquals(f.search(RetrievalMode.Semantic).pending,0L)
    f.choice(f.owner,Disable)
    stale(_.publish(reclaimed)) // even completed idempotent publish cannot bypass policy
  }

  test("Effectual-GoodCommunication: work waiting inside actual model admission cannot send after opt-out") {
    val f=controlled(); f.put(f.projected("queued","alpha queued"))
    (for {
      calls <- Ref.of[IO,List[List[String]]](Nil)
      inQuery <- Deferred[IO,Unit]
      release <- Deferred[IO,Unit]
      docQueued <- Deferred[IO,Unit]
      telemetry = new EmbeddingTelemetry {
        def queued(purpose: EmbeddingPurpose): IO[Unit] = if(purpose==EmbeddingPurpose.Document) docQueued.complete(()).void else IO.unit
        def started(purpose: EmbeddingPurpose): IO[Unit] = IO.unit
        def finished(purpose: EmbeddingPurpose,outcome: ModelOutcome): IO[Unit] = IO.unit
      }
      _ <- provider(calls,telemetry)(inputs => if(inputs==List("query:slot")) inQuery.complete(()).void *> release.get else IO.unit).use { client =>
        val worker=f.worker(client)
        client.query("slot").background.use { queryResult =>
          inQuery.get *> worker.once.attempt.background.use { workResult => for {
            _ <- docQueued.get
            _ <- IO.blocking(f.choice(f.owner,Disable))
            _ <- release.complete(())
            _ <- queryResult.flatMap(_.embedNever).map(assertEquals(_,vector))
            _ <- workResult.flatMap(_.embedNever).map(r => assertEquals(r.left.toOption.map(refusal),Some("stale-claim")))
            _ <- calls.get.map(assertEquals(_,List(List("query:slot"))))
            _ <- worker.once.map(assertEquals(_,false))
            _ <- IO.blocking(f.choice(f.owner,Enable))
            _ <- worker.once.map(assertEquals(_,true))
            _ <- calls.get.map(assertEquals(_,List(List("query:slot"),List("doc:alpha queued"))))
          } yield () }
        }
      }
    } yield ()).unsafeRunSync()
  }

  test("Effectual-GoodCommunication: an already admitted provider response cannot land across a quick off/on") {
    val f=controlled(); val s=f.projected("in-flight","alpha in flight")
    f.put(s.copy(chunks=s.chunks :+ InputChunk("second","alpha second",provenance)))
    (for {
      calls <- Ref.of[IO,List[List[String]]](Nil)
      entered <- Deferred[IO,Unit]
      release <- Deferred[IO,Unit]
      _ <- provider(calls)(_ => entered.complete(()).void *> release.get).use { client =>
        val worker=f.worker(client)
        worker.once.attempt.background.use { result => for {
          _ <- entered.get
          _ <- IO.blocking {
            f.choice(f.owner,Disable) // must commit despite the provider response being held
            assertEquals(f.search(RetrievalMode.Semantic).pending,0L)
            f.choice(f.owner,Enable)
          }
          _ <- release.complete(())
          _ <- result.flatMap(_.embedNever).map(r => assertEquals(r.left.toOption.map(refusal),Some("stale-claim")))
          _ <- calls.get.map(assertEquals(_,List(List("doc:alpha in flight"))))
          _ <- IO.blocking(assertEquals(f.search(RetrievalMode.Semantic).total,0L))
          _ <- worker.once.map(assertEquals(_,true))
          _ <- calls.get.map(assertEquals(_,List(List("doc:alpha in flight"),List("doc:alpha in flight"),List("doc:alpha second"))))
          _ <- IO.blocking(assertEquals(f.search(RetrievalMode.Semantic).total,1L))
        } yield () }
      }
    } yield ()).unsafeRunSync()
  }

  protected val GateWindow = 2
  protected val GateDimensions = 5
  protected val gateProfile: RetrievalProfile = profile.copy(space=profile.space.copy(dimensions=GateDimensions))
  protected val gatePolicy: IndexingPolicy = IndexingPolicy.defaults.copy(allowOptIn=true,allowOptOut=true)
  /** The account-controlled indexes of window `GateWindow` the window case reads its rows through: every way the
    * implementation has to rank them. */
  protected def gateReaders(db: IndexFixture): List[IndexUnderTest] = List(db.open(Some(gateProfile),GateWindow,Some(gatePolicy)))
  test("Blackbox-GoodCommunication: opt-out gates the hybrid candidate windows before ranking") {
    val f=controlled(Some(gateProfile))
    def leaning(offset: Double): List[Double] = vector.take(1)++List(offset)++List.fill(GateDimensions-2)(0.0)
    val exclusions=(1 to (GateWindow*CandidatePolicy.annChunksPerCandidate+1)).map(i => f.projected(s"excluded-$i","alpha alpha alpha alpha nearest"))
    val expected=(1 to GateWindow).map(i => f.projected(s"allowed-$i","alpha permitted").copy(owners=Set(f.editor)))
    val ordinal=(exclusions++expected).map(_.id).zipWithIndex.toMap
    (exclusions++expected).foreach(f.put)
    Iterator.continually(f.claim()).takeWhile(_.nonEmpty).flatten.foreach { claim =>
      f.publish(claim,leaning((if(claim.sourceId.startsWith("excluded-")) 0.01 else 0.2)+ordinal(claim.sourceId)*0.001))
    }
    // Both gates are necessary: some retained publications have an enabled current head with a different author.
    exclusions.take(4).foreach(s => f.put(s.copy(version="new-head",owners=Set(f.editor))))
    f.choice(f.owner,Disable)
    gateReaders(f.db).foreach { store =>
      List(RetrievalMode.Semantic,RetrievalMode.Hybrid).foreach { mode =>
        val page=f.search(store,query(mode),leaning(0.0))
        assertEquals((page.hits.map(_.id).toSet,page.total,page.pending),(expected.map(_.id).toSet,GateWindow.toLong,4L))
      }
    }
  }
}
class MemoryIndexingPreferenceGateTest extends IndexingPreferenceGateTest with OnMemory {
  // The in-memory index has no rows a case can read beside the port.
  protected def indexedBodies(namespace: String): Option[List[String]] = None
}
/** Beside the dual cases, what only PostgreSQL has: the rows of its lexical index, and a second reader of the window
  * case, the approximate (HNSW) index. */
class PostgresIndexingPreferenceGateTest extends IndexingPreferenceGateTest with OnPostgres {
  protected def indexedBodies(namespace: String): Option[List[String]] = Some(PostgresBackend.tx { c =>
    Jdbc.rows(c,"SELECT body FROM pony_retrieval_head_chunks WHERE namespace=? ORDER BY source_id,ordinal",Jdbc.key(namespace))(r => new String(r.getBytes(1),UTF_8))
  })
  override protected def gateReaders(db: IndexFixture): List[IndexUnderTest] =
    super.gateReaders(db):+new IndexUnderTest(PostgresBackend.store(new PostgresRetrieval(db.namespace,Some(gateProfile),GateWindow,0,Some(PostgresBackend.service -> gatePolicy))))
}
