package chronicle

import chronicle.api.*
import cats.effect.{Deferred,IO,Ref}
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import io.circe.Json
import org.http4s.{Message as _,*}
import org.http4s.client.Client
import java.util.UUID
import java.nio.charset.StandardCharsets.UTF_8
import scala.collection.mutable.ListBuffer
import scala.concurrent.duration.*

abstract class PassageWorkerContract(adapter: StoreAdapter) extends munit.FunSuite {
  override val munitTimeout=adapter.caseBound(super.munitTimeout)
  protected def suiteConfig(): Config = { val base=Fixtures.config(); base.copy(annotation=base.annotation.copy(timeoutSeconds=900,requestPolicy=AnnotationRequestPolicy("glm-max-reasoning:responseTokens65536",65536,io.circe.Json.obj("chat_template_kwargs"->io.circe.Json.obj("reasoning_effort"->io.circe.Json.fromString("max"))))),indexing=IndexingCapacity(2,2,3)) }
  /** A case's configuration, catalog and archive, and the change of an owner's target profile. */
  protected def withArchive(f: (Config,IndexProfileCatalog,SessionArchive & PassageReader,(String,String) => Unit) => Unit): Unit =
    adapter.store(suiteConfig())(store => f(store.config,store.catalog,store.archive,store.retarget))
  private final class Recording(delegate: SessionArchive) extends SessionArchive {
    val progressCalls=ListBuffer.empty[(Int,Int)]
    val publications=ListBuffer.empty[ProblemsPublication]
    val failures=ListBuffer.empty[String]
    def knownProfiles: Set[String] = delegate.knownProfiles
    def ingest(owner: String,r: IngestRequest): IngestReceipt = delegate.ingest(owner,r)
    def session(reader: String,id: UUID): SessionInfo = delegate.session(reader,id)
    def claim(profiles: Set[String],scope: ClaimScope,lease: Int,large: LargeJobs): Option[Claim] = delegate.claim(profiles,scope,lease,large)
    def claimInLane(profiles: Set[String],scope: ClaimScope,lease: Int,lane: ClaimLane): ClaimOutcome = delegate.claimInLane(profiles,scope,lease,lane)
    def renew(claim: Claim,lease: Int): Boolean = delegate.renew(claim,lease)
    def authorizeModelDispatch(claim: Claim): Unit = delegate.authorizeModelDispatch(claim)
    def defer(claim: Claim,total: Int): Boolean = delegate.defer(claim,total)
    def handoff(claim: Claim,next: IndexLane): Boolean = delegate.handoff(claim,next)
    export delegate.{offerPrefix,claimPrefix,authorizePrefix,prefixCheckpoint,savePrefix,renewPrefix,finishPrefix}
    def progress(claim: Claim,done: Int,total: Int): Boolean = synchronized { progressCalls+=((done,total)); delegate.progress(claim,done,total) }
    def publishProblems(claim: Claim,publication: ProblemRows): Boolean = synchronized { publications+=ProblemsPublication.collect(publication); delegate.publishProblems(claim,publication) }
    def publicationParent(claim: Claim): Option[PublicationParent] = delegate.publicationParent(claim)
    def retire(claim: Claim): Unit = delegate.retire(claim)
    def fail(claim: Claim,code: String): Unit = synchronized { failures+=code; delegate.fail(claim,code) }
    def fail(claim: Claim,code: String,stage: IndexingStage): Unit = synchronized { failures+=code; delegate.fail(claim,code,stage) }
    def reserveAnnotation(c: Claim,key: CheckpointKey): AnnotationReservation = delegate.reserveAnnotation(c,key)
    def rejectAnnotation(c: Claim,key: CheckpointKey,attempt: Int,reason: String): Int = delegate.rejectAnnotation(c,key,attempt,reason)
    def reserveAnnotation(c: Claim,key: CheckpointKey,prefix: Boolean): AnnotationReservation = delegate.reserveAnnotation(c,key,prefix)
    def rejectAnnotation(c: Claim,key: CheckpointKey,attempt: Int,reason: String,prefix: Boolean): Int = delegate.rejectAnnotation(c,key,attempt,reason,prefix)
    def loadPartial(c: Claim,key: CheckpointKey): PartialLoad = delegate.loadPartial(c,key)
    def discardPartial(c: Claim,key: CheckpointKey): Unit = delegate.discardPartial(c,key)
    def continueAnnotation(c: Claim,key: CheckpointKey,attempt: Int,partial: AnnotationPartial): Int = delegate.continueAnnotation(c,key,attempt,partial)
    def acceptAnnotation(c: Claim,key: CheckpointKey,attempt: Int,continuations: Int,value: Json): Unit = delegate.acceptAnnotation(c,key,attempt,continuations,value)
    def checkpoint(c: Claim,key: CheckpointKey): Option[Json] = delegate.checkpoint(c,key)
    def checkpoint(c: Claim,key: CheckpointKey,value: Json): Unit = delegate.checkpoint(c,key,value)
    def windowWork(c: Claim,key: CheckpointKey): Option[WindowWork] = delegate.windowWork(c,key)
    def windowDecision(c: Claim,key: CheckpointKey,published: Boolean): WindowDecision = delegate.windowDecision(c,key,published)
    def publishedContent(c: Claim): Option[PublishedContent] = delegate.publishedContent(c)
    def discardCheckpoints(c: Claim,stage: IndexingStage,window: Int): Int = delegate.discardCheckpoints(c,stage,window)
    def holdTransient(c: Claim,stage: Option[IndexingStage],deadline: Deadline): TransientOutcome = delegate.holdTransient(c,stage,deadline)
    def holdProvider(c: Claim,failure: ProviderFailure,deadline: Deadline): ProviderOutcome = delegate.holdProvider(c,failure,deadline)
  }
  protected def source(texts: List[String]): IngestRequest = {
    val messages=texts.zipWithIndex.map((text,index) => Message(s"m$index",None,"assistant",text,None,index))
    val raw=messages.map(m => Json.obj("id"->Json.fromString(m.id),"text"->Json.fromString(m.text)).noSpaces+"\n").mkString
    Fixtures.snapshot().copy(messages=messages,files=List(RawFile("synthetic.jsonl",Wire.hash(raw),raw)),digest=Wire.hash(raw))
  }
  protected final class Embeddings extends Embedder {
    val batches=ListBuffer.empty[List[String]]
    val vectors=ListBuffer.empty[List[Double]]
    def query(owner: String,text: String): IO[List[Double]] = IO.raiseError(new AssertionError("worker queried embedding"))
    def documents(owner: String,text: List[String]): IO[List[List[Double]]] = IO {
      assertEquals(owner,"a"); batches+=text
      text.map { _ => val vector=List(1.0,vectors.size.toDouble,0.0); vectors+=vector; vector }
    }
  }
  protected def worker(archive: SessionArchive,config: Config,catalog: IndexProfileCatalog,model: ProblemPassageAnnotator,embedder: Embedder): Worker =
    WorkerFixture(archive,model,embedder,config,catalog,ModelAdmission.make(config.indexing).unsafeRunSync(),logstage.IzLogger(),ModelFixtures.failureBackoff,ModelFixtures.snapshots)

  test("BG/GoodCommunication: actual passage Worker carries one problem, embeds each prefix in batches, coalesces spans and publishes final metadata") { withArchive { (config,catalog,delegate,_) =>
    val archive=new Recording(delegate)
    val request=source(List("A"+"α🙂\u0001\n"*50000))
    val receipt=archive.ingest("a",request)
    val embedding=new Embeddings
    var calls=0
    val model=new ScriptedAnnotator {
      def annotate(owner: String,window: ProblemPassages.Window,previous: Option[ProblemPassages.Carry]): IO[ProblemPassages.Decision] = IO {
        assertEquals(owner,"a")
        if(calls>0) { assert(embedding.batches.nonEmpty); assertEquals(previous.get.initialSummary,"status 1") }
        assertEquals(archive.progressCalls.last._1,calls)
        calls+=1
        ProblemPassageFixtures.one(window,previous.nonEmpty,s"status $calls",List("one"))
      }
    }
    val worked1=worker(archive,config,catalog,model,embedding).once.unsafeRunSync(); assert(worked1)
    assert(calls>=3); assertEquals(archive.progressCalls.toList,(0 to calls).map(i => (i,calls)).toList)
    assert(embedding.batches.forall(batch => batch.nonEmpty && batch.size<=config.indexing.embeddingBatchSize))
    assertEquals(embedding.batches.flatten.mkString,request.messages.map(_.text).mkString)
    val published=archive.publications.last
    assertEquals(published.passages.size,1); assertEquals(published.spans.size,1)
    assertEquals(published.spans.head.source.end,request.messages.head.text.getBytes(UTF_8).length)
    assertEquals(published.chunks.map(_.vector),embedding.vectors.toList)
    assert(published.chunks.forall(_.chunk.summary==s"status $calls"))
    assertEquals(archive.publications.size,1); assertEquals(delegate.session("a",receipt.sessionId).indexedRevision,Some(1))
    assertEquals(delegate.passages("a",receipt.sessionId,0,100,None).format,PassageFormat.ContextAwareProblems)
  }}
  test("BG/GoodCommunication: actual Worker publishes inside-message A-B-A as three passages with exact source and fresh namespaces") { withArchive { (config,catalog,delegate,_) =>
    val archive=new Recording(delegate); val request=source(List("AAA🙂BBBBAAAA")); val receipt=archive.ingest("a",request)
    val embedding=new Embeddings; val model=new ProblemPassageFixtures.Dummy
    val worked2=worker(archive,config,catalog,model,embedding).once.unsafeRunSync(); assert(worked2)
    val first=archive.publications.last
    assertEquals(first.passages.map(_.tags),Vector(List("A"),List("B"),List("A")))
    assertEquals(first.chunks.map(_.chunk.text).mkString,request.messages.head.text)
    val view=delegate.session("a",receipt.sessionId).view
    val page=delegate.passages("a",receipt.sessionId,0,100,Some(view))
    assertEquals(page.total,3L)
    page.passages.foreach(p => assertEquals(delegate.passageSpans("a",receipt.sessionId,p.id,0,100,Some(view)).total,1L))
    archive.ingest("a",request.copy(requestId=UUID.randomUUID(),expectedRevision=1))
    val worked3=worker(archive,config,catalog,model,new Embeddings).once.unsafeRunSync(); assert(worked3)
    val second=archive.publications.last
    assert(first.passages.map(_.id).toSet.intersect(second.passages.map(_.id).toSet).isEmpty)
    assert(first.chunks.map(_.chunk.id).toSet.intersect(second.chunks.map(_.chunk.id).toSet).isEmpty)
    assertEquals(delegate.passages("a",receipt.sessionId,0,100,Some(view)),page)
  }}
  List(false,true).foreach { exhaust =>
    test(s"BG/GoodCommunication: actual HTTP passage retries ${if(exhaust) "exhaust five" else "only the truncated window"} without recomputing embedded prefixes") { withArchive { (config,catalog,delegate,_) =>
      val archive=new Recording(delegate); val request=source((0 until 160).map(i => s"A substep $i").toList); archive.ingest("a",request)
      val embedding=new Embeddings; val requests=ListBuffer.empty[Json]
      // A successful publication can outlast the telemetry window. This case checks accounting, not expiry.
      val clock=if(exhaust) new JavaModelTelemetryClock(java.time.Clock.systemUTC(),cats.effect.Clock[IO]) else new ModelTelemetryClock {
        def read: IO[ModelTelemetryTime] = IO.pure(ModelTelemetryTime(0L,java.time.Instant.EPOCH))
      }
      val store=ModelTelemetry.make(clock).unsafeRunSync()
      val admission=ModelAdmission.make(config.indexing).unsafeRunSync()
      val app: HttpApp[IO]=cats.data.Kleisli { req => req.as[String].map { body =>
        val payload=Wire.parse(body)
        assertEquals(payload.hcursor.get[Int]("max_tokens").toOption,Some(65536))
        assertEquals(payload.hcursor.downField("chat_template_kwargs").get[String]("reasoning_effort").toOption,Some("max"))
        val input=Wire.parse(payload.hcursor.downField("messages").downN(1).get[String]("content").toOption.get)
        requests+=payload
        val texts=input.hcursor.get[Vector[Json]]("fragments").toOption.get.map(_.hcursor.get[String]("text").toOption.get)
        if(requests.size>1 && (exhaust || requests.size<=3)) assertEquals(embedding.batches.flatten.size,64)
        else if(requests.size==4) assertEquals(embedding.batches.flatten.size,128)
        val previous=input.hcursor.downField("previous").get[List[String]]("tags").toOption.flatMap(_.headOption)
        val finish=if(requests.size==2 || (exhaust && requests.size>1)) "length" else "stop"
        val response=ProblemPassageFixtures.envelope(ProblemPassageFixtures.json(ProblemPassageFixtures.plan(texts,previous)).noSpaces,finish)
          .mapObject(_.add("usage",Json.obj("prompt_tokens"->Json.fromInt(1),"completion_tokens"->Json.fromInt(1))))
        Response[IO](Status.Ok).withEntity(response.noSpaces)
      }}
      val model=new OpenAIProblemPassageAnnotator(new ModelHttp(Client.fromHttpApp(app),store,admission,ModelFixtures.marks),config)
      val worked4=WorkerFixture(archive,model,embedding,config,catalog,admission,logstage.IzLogger(),ModelFixtures.failureBackoff,ModelFixtures.snapshots).once.unsafeRunSync(); assert(worked4)
      if(exhaust) {
        assertEquals(requests.size,6); assertEquals(embedding.batches.flatten.size,64); assertEquals(archive.publications.size,0)
        assertEquals(archive.progressCalls.toList,List((0,3),(1,3)))
        assert(requests.drop(1).forall(_==requests(1)))
      } else {
        assertEquals(requests.size,4); assertEquals(requests(1),requests(2)); assertEquals(embedding.batches.flatten.size,160)
        assertEquals(archive.progressCalls.toList,List((0,3),(1,3),(2,3),(3,3))); assertEquals(archive.publications.size,1)
      }
      val value=store.snapshot("a").unsafeRunSync().samples.find(_.purpose==ModelWorkload.IndexAnnotation).get
      assertEquals(value.inFlight,0); assertEquals(value.finishedCalls,requests.size.toLong); assertEquals(value.input.knownTokens,requests.size.toLong)
    }}
  }
  List(false,true).foreach { withPrefix =>
    test(s"BG/GoodCommunication regression: superseding a passage claim before length prevents a stale retry ${if(withPrefix) "after an embedded prefix" else "on the first window"}") { withArchive { (config,catalog,delegate,retarget) =>
      val archive=new Recording(delegate); val original=source((0 until 160).map(i => s"A substep $i").toList)
      val receipt=archive.ingest("a",original); val embedding=new Embeddings; val requests=ListBuffer.empty[Json]
      val invalidatingAttempt=if(withPrefix) 2 else 1
      val app: HttpApp[IO]=cats.data.Kleisli { req => req.as[String].map { body =>
        val payload=Wire.parse(body); requests+=payload
        assertEquals(payload.hcursor.get[Int]("max_tokens").toOption,Some(65536))
        assertEquals(payload.hcursor.downField("chat_template_kwargs").get[String]("reasoning_effort").toOption,Some("max"))
        val input=Wire.parse(payload.hcursor.downField("messages").downN(1).get[String]("content").toOption.get)
        val texts=input.hcursor.get[Vector[Json]]("fragments").toOption.get.map(_.hcursor.get[String]("text").toOption.get)
        val previous=input.hcursor.downField("previous").get[List[String]]("tags").toOption.flatMap(_.headOption)
        val finish=if(requests.size==invalidatingAttempt) { retarget("a",catalog.preferred.profile); "length" } else "stop"
        Response[IO](Status.Ok).withEntity(ProblemPassageFixtures.envelope(ProblemPassageFixtures.json(ProblemPassageFixtures.plan(texts,previous)).noSpaces,finish).noSpaces)
      }}
      val model=new OpenAIProblemPassageAnnotator(ModelFixtures.http(Client.fromHttpApp(app),config),config)
      val worked=worker(archive,config,catalog,model,embedding).once.unsafeRunSync()
      assert(worked)
      assertEquals(requests.size,invalidatingAttempt,"an already-superseded claim must not make another HTTP attempt")
      assertEquals(embedding.batches.flatten.toList,if(withPrefix) original.messages.take(64).map(_.text) else Nil)
      assertEquals(archive.progressCalls.toList,if(withPrefix) List((0,3),(1,3)) else List((0,3)))
      assertEquals(archive.failures.toList,List("stale-claim")); assertEquals(archive.publications.size,0)
      assertEquals(delegate.session("a",receipt.sessionId).indexedRevision,None)
    }}
  }
  test("BG/GoodCommunication: a stale claim after embedding cannot annotate another window or publish") { withArchive { (config,catalog,delegate,retarget) =>
    val archive=new Recording(delegate); val request=source((0 until 160).map(i => s"A substep $i").toList); archive.ingest("a",request)
    var calls=0; var invalidated=false
    val base=new ProblemPassageFixtures.Dummy
    val model=new ScriptedAnnotator {
      def annotate(owner: String,window: ProblemPassages.Window,previous: Option[ProblemPassages.Carry]): IO[ProblemPassages.Decision] = { calls+=1; base.annotate(owner,window,previous) }
    }
    val embedder=new Embedder {
      def query(owner: String,text: String): IO[List[Double]] = IO.raiseError(new AssertionError("unexpected query"))
      def documents(owner: String,text: List[String]): IO[List[List[Double]]] = IO {
        if(!invalidated) { invalidated=true; retarget("a",catalog.preferred.profile) }
        text.map(_ => List(1.0,0.0,0.0))
      }
    }
    val worked5=worker(archive,config,catalog,model,embedder).once.unsafeRunSync(); assert(worked5)
    // The new checkpoint commit guard rejects the stale vector before reporting this window complete.
    assertEquals(calls,1); assertEquals(archive.publications.size,0); assertEquals(archive.progressCalls.toList,List((0,3)))
  }}
  test("BG/GoodCommunication: a fresh worker resumes validated decisions and each committed partial embedding batch") { withArchive { (config,catalog,delegate,_) =>
    val original=source((0 until 96).map(i => s"A source-$i").toList); val receipt=delegate.ingest("a",original)
    val annotations=ListBuffer.empty[Int]; val embedded=ListBuffer.empty[String]; var failed=false
    val failedPiece=config.indexing.embeddingBatchSize
    val base=new ProblemPassageFixtures.Dummy
    val model=new ScriptedAnnotator {
      def annotate(owner: String,window: ProblemPassages.Window,previous: Option[ProblemPassages.Carry]): IO[ProblemPassages.Decision] = {
        annotations+=window.fragments.head.messagePosition; base.annotate(owner,window,previous)
      }
    }
    val embedder=new Embedder {
      def query(owner: String,text: String): IO[List[Double]] = IO.raiseError(new AssertionError("unexpected query"))
      def documents(owner: String,text: List[String]): IO[List[List[Double]]] = IO {
        embedded++=text
        if(text.head==s"A source-$failedPiece" && !failed) { failed=true; throw DomainError("model-timeout","model deadline exceeded") }
        text.map(_ => List(1.0,0.0,0.0))
      }
    }
    assert(worker(delegate,config,catalog,model,embedder).once.unsafeRunSync())
    assert(failed); assertEquals(delegate.session("a",receipt.sessionId).indexedRevision,None)
    assert(worker(delegate,config,catalog,model,embedder).once.unsafeRunSync())
    assertEquals(delegate.session("a",receipt.sessionId).indexedRevision,Some(1))
    assertEquals(annotations.toList,List(0,64))
    assertEquals(embedded.count(_=="A source-0"),1)
    assertEquals(embedded.count(_==s"A source-$failedPiece"),2)
    assertEquals(embedded.count(_==s"A source-${failedPiece*2}"),1)
  }}
  test("BG/GoodCommunication: an unconfigured old target cannot call the sole current model under an old identity") { withArchive { (config,catalog,delegate,retain) =>
    val archive=new Recording(delegate); val receipt=archive.ingest("a",source(List.fill(12)("A substep")))
    retain("a","unconfigured-old-policy")
    val forbidden=new ScriptedAnnotator {
      def annotate(owner: String,window: ProblemPassages.Window,previous: Option[ProblemPassages.Carry]): IO[ProblemPassages.Decision] = IO.raiseError(new AssertionError("unconfigured claim called current model"))
    }
    assert(!WorkerFixture(archive,forbidden,new Embeddings,config,catalog,ModelAdmission.make(config.indexing).unsafeRunSync(),logstage.IzLogger(),ModelFixtures.failureBackoff,ModelFixtures.snapshots).once.unsafeRunSync())
    assertEquals(archive.publications.size,0); assertEquals(delegate.session("a",receipt.sessionId).indexedRevision,None)
    assertEquals(archive.progressCalls.toList,Nil)
  }}
  test("an unavailable document embedder does not stop annotation of another conversation with one annotation slot") { withArchive { (base,catalog,delegate,_) =>
    val config=base.copy(indexing=base.indexing.copy(annotationSessions=1,embeddingSessions=1))
    delegate.ingest("a",source(List("ready for embedding")))
    (for {
      embeddingStarted <- Deferred[IO,Unit]
      secondAnnotated <- Deferred[IO,Unit]
      archive=new ForwardingArchive(delegate) {
        override def checkpoint(c: Claim,key: CheckpointKey,value: Json): Unit = {
          super.checkpoint(c,key,value)
          if(c.owner=="b" && key.stage==IndexingStage.Annotation) secondAnnotated.complete(()).unsafeRunSync()
        }
      }
      model=new ScriptedAnnotator {
        def annotate(owner: String,window: ProblemPassages.Window,previous: Option[ProblemPassages.Carry]): IO[ProblemPassages.Decision] =
          IO.pure(ProblemPassageFixtures.one(window,false,"accepted",Nil))
      }
      embedder=new Embedder {
        def query(owner: String,text: String): IO[List[Double]] = IO.raiseError(new AssertionError("unexpected query"))
        def documents(owner: String,text: List[String]): IO[List[List[Double]]] = embeddingStarted.complete(()).void *> IO.never
      }
      _ <- worker(archive,config,catalog,model,embedder).run.background.use { _ =>
        embeddingStarted.get.timeoutTo(5.seconds,IO.raiseError(new AssertionError("first conversation did not reach embedding"))) *>
          IO(archive.ingest("b",source(List("needs annotation")))).flatMap { second =>
            secondAnnotated.get.timeoutTo(5.seconds,IO.raiseError(new AssertionError("embedding occupied the only annotation slot"))) *>
              IO(assertEquals(archive.session("b",second.sessionId).indexedRevision,None,"no vectors were available to publish"))
          }
      }
    } yield ()).unsafeRunSync()
  }}
  test("a held embedding identity parks only embedding; a fresh worker publishes from the durable decision without repeating annotation") { withArchive { (base,catalog,delegate,_) =>
    val config=base.copy(indexing=base.indexing.copy(annotationSessions=1,embeddingSessions=1))
    val job=delegate.ingest("a",source(List("wait for the right space")))
    val held=new Embedder {
      override def onHold: IO[Boolean] = IO.pure(true)
      def query(owner: String,text: String): IO[List[Double]] = IO.raiseError(new AssertionError("unexpected query"))
      def documents(owner: String,text: List[String]): IO[List[List[Double]]] = IO.raiseError(new AssertionError("held provider called"))
    }
    val calls=new java.util.concurrent.atomic.AtomicInteger
    val model=new ScriptedAnnotator {
      def annotate(owner: String,window: ProblemPassages.Window,previous: Option[ProblemPassages.Carry]): IO[ProblemPassages.Decision] = IO {
        calls.incrementAndGet()
        ProblemPassageFixtures.one(window,false,"accepted",Nil)
      }
    }
    val first=worker(delegate,config,catalog,model,held)
    first.step(new first.Lane(0)).unsafeRunSync()
    assertEquals(calls.get,1)
    first.step(new first.Lane(1)).unsafeRunSync()
    assertEquals(delegate.session("a",job.sessionId).indexedRevision,None)
    val resumed=worker(delegate,config,catalog,model,new Embeddings)
    resumed.step(new resumed.Lane(1)).unsafeRunSync()
    assertEquals(delegate.session("a",job.sessionId).indexedRevision,Some(1))
    assertEquals(calls.get,1)
  }}
  test("an embedding worker finding an undecided suffix hands off before any document request can stall annotation") { withArchive { (base,catalog,delegate,_) =>
    val config=base.copy(indexing=base.indexing.copy(annotationSessions=1,embeddingSessions=1))
    val request=source(List.fill(ProblemPassages.maximumWindowFragments+1)("A"))
    val job=delegate.ingest("a",request)
    val claim=delegate.claim(delegate.knownProfiles,ClaimScope.Owner("a"),300).get
    val input=ProblemPassages.Source(request.messages).next(ProblemPassages.SourceCursor.start).get
    val key=IndexCheckpoints.annotation(claim,0,ProblemPassages.input(input,None))
    delegate.checkpoint(claim,key,CheckpointJson.decision(ProblemPassageFixtures.one(input,false,"accepted",Nil)))
    assert(delegate.handoff(claim,IndexLane.Embedding))
    val embeddings=new Embeddings
    val split=worker(delegate,config,catalog,new ProblemPassageFixtures.Dummy,embeddings)
    split.step(new split.Lane(1)).unsafeRunSync()
    assertEquals(embeddings.batches.size,0,"the embedder must not hold up the undecided suffix")
    assertEquals(delegate.claim(delegate.knownProfiles,ClaimScope.ForStage(IndexLane.Annotation),300).map(_.jobId),Some(job.jobId))
  }}
  test("a later blocked annotation does not hold a committed prefix of the same job away from embedding") { withArchive { (base,catalog,delegate,_) =>
    val config=base.copy(indexing=base.indexing.copy(annotationSessions=1,embeddingSessions=1))
    val job=delegate.ingest("a",source(List.fill(ProblemPassages.maximumWindowFragments+1)("A")))
    (for {
      blocked <- Deferred[IO,Unit]
      embedded <- Deferred[IO,Unit]
      archive=new ForwardingArchive(delegate) {
        override def savePrefix(ticket: PrefixLease,key: CheckpointKey,value: Json): Unit = {
          super.savePrefix(ticket,key,value)
          if(key.stage==IndexingStage.Embedding) embedded.complete(()).unsafeRunSync()
        }
      }
      model=new ScriptedAnnotator {
        def annotate(owner: String,window: ProblemPassages.Window,previous: Option[ProblemPassages.Carry]): IO[ProblemPassages.Decision] =
          if(previous.nonEmpty) blocked.complete(()).void *> IO.never
          else IO.pure(ProblemPassageFixtures.one(window,false,"accepted",Nil))
      }
      _ <- worker(archive,config,catalog,model,new Embeddings).run.background.use { _ =>
        blocked.get.timeoutTo(5.seconds,IO.raiseError(new AssertionError("did not reach second annotation"))) *>
          embedded.get.timeoutTo(5.seconds,IO.raiseError(new AssertionError("committed prefix blocked by later annotation"))) *>
          IO(assertEquals(delegate.session("a",job.sessionId).indexedRevision,None))
      }
    } yield ()).unsafeRunSync()
  }}
  test("an identity hold starting at the prefix poll still prevents an ordinary embedding claim") { withArchive { (base,catalog,delegate,_) =>
    val config=base.copy(indexing=base.indexing.copy(annotationSessions=1,embeddingSessions=1))
    delegate.ingest("a",source(List("new job")))
    val held=new java.util.concurrent.atomic.AtomicBoolean(false)
    val claims=new java.util.concurrent.atomic.AtomicInteger
    val archive=new ForwardingArchive(delegate) {
      override def claimPrefix(profiles: Set[String],leaseSeconds: Int): Option[PrefixLease] = { held.set(true); None }
      override def claim(profiles: Set[String],scope: ClaimScope,lease: Int,large: LargeJobs): Option[Claim] = {
        claims.incrementAndGet()
        super.claim(profiles,scope,lease,large)
      }
    }
    val embedding=new Embedder {
      override def onHold: IO[Boolean] = IO(held.get)
      def query(owner: String,text: String): IO[List[Double]] = IO.raiseError(new AssertionError("unexpected query"))
      def documents(owner: String,text: List[String]): IO[List[List[Double]]] = IO.raiseError(new AssertionError("held provider called"))
    }
    val w=worker(archive,config,catalog,new ProblemPassageFixtures.Dummy,embedding)
    w.step(new w.Lane(1)).unsafeRunSync()
    assert(held.get)
    assertEquals(claims.get,0)
  }}
  test("one input-specific prefix failure cannot suppress an unrelated ready publication") { withArchive { (base,catalog,archive,_) =>
    val config=base.copy(indexing=base.indexing.copy(annotationSessions=1,embeddingSessions=1,providerBackoff=true))
    archive.ingest("a",source(List.fill(ProblemPassages.maximumWindowFragments+1)("A")))
    val model=new ScriptedAnnotator {
      def annotate(owner: String,window: ProblemPassages.Window,previous: Option[ProblemPassages.Carry]): IO[ProblemPassages.Decision] =
        if(previous.nonEmpty) IO.raiseError(new ModelHttpStatus(503,"unavailable"))
        else IO.pure(ProblemPassageFixtures.one(window,false,"accepted",Nil))
    }
    val embedding=new Embedder {
      def query(owner: String,text: String): IO[List[Double]] = IO.raiseError(new AssertionError("unexpected query"))
      def documents(owner: String,text: List[String]): IO[List[List[Double]]] =
        if(owner=="a") IO.raiseError(new ModelHttpStatus(400,"input rejected"))
        else IO.pure(text.map(_ => List(1.0,0.0,0.0)))
    }
    val w=worker(archive,config,catalog,model,embedding)
    w.step(new w.Lane(0)).unsafeRunSync()
    val other=archive.ingest("b",source(List("B")))
    w.step(new w.Lane(0)).unsafeRunSync()
    w.step(new w.Lane(1)).unsafeRunSync()
    assertEquals(archive.session("b",other.sessionId).indexedRevision,Some(1))
  }}
  test("an embedding request outlasting the initial prefix lease still commits under a renewed ticket") { adapter.store(suiteConfig()) { store =>
    val config=store.config.copy(indexing=store.config.indexing.copy(annotationSessions=1,embeddingSessions=1))
    val a=store.archive
    val input=source(List.fill(ProblemPassages.maximumWindowFragments+1)("A"))
    a.ingest("a",input)
    val producer=a.claim(a.knownProfiles,ClaimScope.ForStage(IndexLane.Annotation),900).get
    val window=ProblemPassages.Source(input.messages).next(ProblemPassages.SourceCursor.start).get
    val key=IndexCheckpoints.annotation(producer,0,ProblemPassages.input(window,None))
    a.checkpoint(producer,key,CheckpointJson.decision(ProblemPassageFixtures.one(window,false,"accepted",Nil)))
    a.offerPrefix(producer,0,1)
    val saveCount=new java.util.concurrent.atomic.AtomicInteger
    val advanced=new java.util.concurrent.atomic.AtomicBoolean(false)
    val renewed=Deferred[IO,Unit].unsafeRunSync()
    val held=new ForwardingArchive(a) {
      override def renewPrefix(t: PrefixLease,leaseSeconds: Int): Boolean = {
        val afterAdvance=advanced.get
        val result=super.renewPrefix(t,leaseSeconds)
        if(afterAdvance && result) renewed.complete(()).unsafeRunSync()
        result
      }
      override def savePrefix(t: PrefixLease,k: CheckpointKey,v: Json): Unit = {
        super.savePrefix(t,k,v); saveCount.incrementAndGet(); ()
      }
    }
    val leases=Worker.Leases.production.copy(renewal=100.millis)
    val embedding=new Embedder {
      def query(owner: String,text: String): IO[List[Double]] = IO.raiseError(new AssertionError("unexpected query"))
      def documents(owner: String,text: List[String]): IO[List[List[Double]]] = {
        val halfway=leases.lease/2+1.second
        val crossing=if(saveCount.get==0) IO.blocking { store.advance(halfway); advanced.set(true) } *>
          renewed.get.timeout(5.seconds) *> IO.blocking(store.advance(halfway)) else IO.unit
        crossing.as(text.map(_ => List(1.0,0.0,0.0)))
      }
    }
    val w=WorkerFixture(held,new ProblemPassageFixtures.Dummy,embedding,config,store.catalog,ModelAdmission.make(config.indexing).unsafeRunSync(),new WorkerLog().logger,
      ModelFixtures.failureBackoff,ModelFixtures.snapshots,leases=leases)
    w.step(new w.Lane(1)).unsafeRunSync()
    assert(saveCount.get>0,"no embedding survived the initial lease deadline")
    assertEquals(a.claimPrefix(a.knownProfiles,300),None)
  }}
  test("a restart during an annotation provider hold still drains the committed prefix without publishing") { withArchive { (base,catalog,delegate,_) =>
    val config=base.copy(indexing=base.indexing.copy(annotationSessions=1,embeddingSessions=1,providerBackoff=true))
    val job=delegate.ingest("a",source(List.fill(ProblemPassages.maximumWindowFragments+1)("A")))
    val calls=new java.util.concurrent.atomic.AtomicInteger
    val model=new ScriptedAnnotator {
      def annotate(owner: String,window: ProblemPassages.Window,previous: Option[ProblemPassages.Carry]): IO[ProblemPassages.Decision] = IO {
        calls.incrementAndGet()
        if(previous.nonEmpty) throw new ModelHttpStatus(503,"unavailable")
        ProblemPassageFixtures.one(window,false,"accepted",Nil)
      }
    }
    val embeddings=new Embeddings
    val first=worker(delegate,config,catalog,model,embeddings)
    assertEquals(first.step(new first.Lane(0)).unsafeRunSync(),Worker.CoolDown.production.delay(1))
    assertEquals(calls.get,2)
    val restarted=worker(delegate,config,catalog,model,embeddings)
    restarted.step(new restarted.Lane(1)).unsafeRunSync()
    assertEquals(embeddings.batches.flatten.size,ProblemPassages.maximumWindowFragments,"a held annotation suffix cannot hold the committed prefix")
    assertEquals(calls.get,2)
    assertEquals(delegate.session("a",job.sessionId).indexedRevision,None)
  }}
  test("a refused prefix pauses only the embedding lane; it can resume while annotation is still blocked") { adapter.store(suiteConfig()) { store =>
    val delegate=store.archive; val catalog=store.catalog; val base=store.config
    val config=base.copy(indexing=base.indexing.copy(annotationSessions=1,embeddingSessions=1,providerBackoff=true))
    delegate.ingest("a",source(List.fill(ProblemPassages.maximumWindowFragments+1)("A")))
    (for {
      blocked <- Deferred[IO,Unit]
      attempts <- Ref.of[IO,Int](0)
      model=new ScriptedAnnotator {
        def annotate(owner: String,window: ProblemPassages.Window,previous: Option[ProblemPassages.Carry]): IO[ProblemPassages.Decision] =
          if(previous.nonEmpty) blocked.complete(()).void *> IO.never
          else IO.pure(ProblemPassageFixtures.one(window,false,"accepted",Nil))
      }
      embedder=new Embedder {
        def query(owner: String,text: String): IO[List[Double]] = IO.raiseError(new AssertionError("unexpected query"))
        def documents(owner: String,text: List[String]): IO[List[List[Double]]] = attempts.getAndUpdate(_+1).flatMap {
          case 0 => IO.raiseError(new ModelHttpStatus(503,"unavailable"))
          case _ => IO.pure(text.map(_ => List(1.0,0.0,0.0)))
        }
      }
      split=worker(delegate,config,catalog,model,embedder)
      embedding=new split.Lane(1)
      _ <- split.step(new split.Lane(0)).background.use { _ => for {
        _ <- blocked.get.timeout(5.seconds)
        delay <- split.step(embedding)
        _ <- IO {
          assertEquals(delay,Worker.CoolDown.production.delay(1))
          assertEquals(delegate.claimPrefix(delegate.knownProfiles,300),None)
          store.advance(delay)
        }
        _ <- split.step(embedding)
        calls <- attempts.get
        _ <- IO(assert(calls>1,"the accepted prefix was lost during back-off"))
      } yield () }
    } yield ()).unsafeRunSync()
  }}
  test("BG/GoodCommunication: finite worker lanes let an independent owner publish while another annotation is blocked; cancellation releases both gates") { withArchive { (config,catalog,delegate,_) =>
    val a=delegate.ingest("a",source(List("A blocked"))); val b=delegate.ingest("b",source(List("A ready")))
    (for {
      blocked <- Deferred[IO,Unit]
      published <- Deferred[IO,Unit]
      admission <- ModelAdmission.make(config.indexing)
      model=new ScriptedAnnotator {
        def annotate(owner: String,window: ProblemPassages.Window,previous: Option[ProblemPassages.Carry]): IO[ProblemPassages.Decision] =
          if(owner=="a") blocked.complete(()).void *> IO.never else IO.pure(ProblemPassageFixtures.one(window,false,"ready",Nil))
      }
      embedder=new Embedder {
        def query(owner: String,text: String): IO[List[Double]] = IO.raiseError(new AssertionError("unexpected query"))
        def documents(owner: String,text: List[String]): IO[List[List[Double]]] = IO.pure(text.map(_ => List(1.0,0.0,0.0)))
      }
      archive=new SessionArchive {
        def knownProfiles=delegate.knownProfiles
        def ingest(owner: String,r: IngestRequest)=delegate.ingest(owner,r)
        def session(owner: String,id: UUID)=delegate.session(owner,id)
        def claim(p: Set[String],s: ClaimScope,l: Int,large: LargeJobs)=delegate.claim(p,s,l,large)
        def claimInLane(p: Set[String],s: ClaimScope,l: Int,lane: ClaimLane)=delegate.claimInLane(p,s,l,lane)
        def renew(c: Claim,l: Int)=delegate.renew(c,l)
        def authorizeModelDispatch(c: Claim): Unit=delegate.authorizeModelDispatch(c)
        def defer(c: Claim,t: Int)=delegate.defer(c,t)
        def handoff(c: Claim,next: IndexLane)=delegate.handoff(c,next)
        export delegate.{offerPrefix,claimPrefix,authorizePrefix,prefixCheckpoint,savePrefix,renewPrefix,finishPrefix}
        def progress(c: Claim,n: Int,t: Int)=delegate.progress(c,n,t)
        def publish(c: Claim,chunks: List[IndexedChunk])=delegate.publish(c,chunks)
        def retire(c: Claim): Unit=delegate.retire(c)
        def publishProblems(c: Claim,p: ProblemRows): Boolean = {
          val result=delegate.publishProblems(c,p)
          if(c.owner=="b") published.complete(()).unsafeRunSync()
          result
        }
        def publicationParent(c: Claim)=delegate.publicationParent(c)
        def fail(c: Claim,code: String)=delegate.fail(c,code)
        def fail(c: Claim,code: String,stage: IndexingStage)=delegate.fail(c,code,stage)
        def reserveAnnotation(c: Claim,key: CheckpointKey): AnnotationReservation = delegate.reserveAnnotation(c,key)
        def rejectAnnotation(c: Claim,key: CheckpointKey,attempt: Int,reason: String): Int = delegate.rejectAnnotation(c,key,attempt,reason)
        def reserveAnnotation(c: Claim,key: CheckpointKey,prefix: Boolean): AnnotationReservation = delegate.reserveAnnotation(c,key,prefix)
        def rejectAnnotation(c: Claim,key: CheckpointKey,attempt: Int,reason: String,prefix: Boolean): Int = delegate.rejectAnnotation(c,key,attempt,reason,prefix)
        def loadPartial(c: Claim,key: CheckpointKey): PartialLoad = delegate.loadPartial(c,key)
        def discardPartial(c: Claim,key: CheckpointKey): Unit = delegate.discardPartial(c,key)
        def continueAnnotation(c: Claim,key: CheckpointKey,attempt: Int,partial: AnnotationPartial): Int = delegate.continueAnnotation(c,key,attempt,partial)
        def acceptAnnotation(c: Claim,key: CheckpointKey,attempt: Int,continuations: Int,value: Json): Unit = delegate.acceptAnnotation(c,key,attempt,continuations,value)
        def checkpoint(c: Claim,key: CheckpointKey): Option[Json] = delegate.checkpoint(c,key)
        def checkpoint(c: Claim,key: CheckpointKey,value: Json): Unit = delegate.checkpoint(c,key,value)
        def windowWork(c: Claim,key: CheckpointKey): Option[WindowWork] = delegate.windowWork(c,key)
        def windowDecision(c: Claim,key: CheckpointKey,published: Boolean): WindowDecision = delegate.windowDecision(c,key,published)
        def publishedContent(c: Claim): Option[PublishedContent] = delegate.publishedContent(c)
        def discardCheckpoints(c: Claim,stage: IndexingStage,window: Int): Int = delegate.discardCheckpoints(c,stage,window)
        def holdTransient(c: Claim,stage: Option[IndexingStage],deadline: Deadline): TransientOutcome = delegate.holdTransient(c,stage,deadline)
        def holdProvider(c: Claim,failure: ProviderFailure,deadline: Deadline): ProviderOutcome = delegate.holdProvider(c,failure,deadline)
      }
      fiber <- WorkerFixture(archive,model,embedder,config,catalog,admission,logstage.IzLogger(),ModelFixtures.failureBackoff,ModelFixtures.snapshots).run.start
      _ <- blocked.get.timeout(3.seconds)
      _ <- published.get.timeout(3.seconds)
      _ <- IO { assertEquals(delegate.session("a",a.sessionId).indexedRevision,None); assertEquals(delegate.session("b",b.sessionId).indexedRevision,Some(1)) }
      _ <- fiber.cancel
      _ <- admission.annotationSession.use(_ => admission.request(ModelWorkload.IndexAnnotation).use(_ => IO.unit)).timeout(1.second)
    } yield ()).unsafeRunSync()
  }}
}
class DummyPassageWorkerTest extends PassageWorkerContract(MemoryAdapter)
/** The PostgreSQL leg of the passage worker's contract, with the cases of PostgreSQL alone, on a store whose configured embedding space is registered in `form`
  * (docs/drafts/20261205-2200-chronicle-distinct-vectors-spec.md, SV.R26): once for each form. */
abstract class PostgresPassageWorkerCases(form: SpaceForm) extends PassageWorkerContract(new PostgresFormAdapter(form)) {
  private def withDatabase(f: (Config,IndexProfileCatalog,Database) => Unit): Unit = PostgresAdapter.database(suiteConfig(),form)(store => f(store.config,store.catalog,store.db))
  test("R-g part 1: an HTTP answer with points at fragments' scalar counts completes in one attempt and stores and publishes what a canonical answer does") { withDatabase { (config,catalog,db) =>
    val archive=new PostgresArchive(db,config)
    // Problems A, B, A in three one-fragment messages; an alias provider writes each fragment end at its scalar count.
    def indexed(alias: Boolean): List[String] = {
      val receipt=archive.ingest("a",source(List("A first","B second","A third")))
      val app: HttpApp[IO]=cats.data.Kleisli { req => req.as[String].map { body =>
        val input=Wire.parse(Wire.parse(body).hcursor.downField("messages").downN(1).get[String]("content").toOption.get)
        val fragments=input.hcursor.get[Vector[Json]]("fragments").toOption.get
        val counts=fragments.map(_.hcursor.get[Int]("scalarCount").toOption.get)
        def written(point: ProblemPassages.Point): ProblemPassages.Point =
          if(alias && point.fragmentIndex>0 && point.scalarOffset==0) ProblemPassages.Point(point.fragmentIndex-1,counts(point.fragmentIndex-1)) else point
        val plan=ProblemPassageFixtures.plan(fragments.map(_.hcursor.get[String]("text").toOption.get),None)
        val answer=ProblemPassages.Decision(plan.parts.map(part => part.copy(start=written(part.start),end=written(part.end))))
        Response[IO](Status.Ok).withEntity(ProblemPassageFixtures.envelope(ProblemPassageFixtures.json(answer).noSpaces,"stop").noSpaces)
      }}
      val model=new OpenAIProblemPassageAnnotator(ModelFixtures.http(Client.fromHttpApp(app),config),config)
      assert(worker(archive,config,catalog,model,new Embeddings).once.unsafeRunSync())
      db.transaction { c =>
        val job=Sql.one(c,"SELECT state,error FROM ch_jobs WHERE id=?",receipt.jobId)(r => (r.getString(1),Option(r.getString(2)))).get
        val attempts=Sql.rows(c,"SELECT rejection_reason FROM ch_annotation_attempts WHERE job_id=? ORDER BY attempt",receipt.jobId)(r => Option(r.getString(1)))
        assertEquals((job,attempts),(("Complete",None),List(None)))
        val generation=Sql.one(c,"SELECT published FROM ch_sources WHERE id=?",receipt.sessionId)(_.getObject(1,classOf[UUID])).get
        Sql.rows(c,"SELECT 'checkpoint|'||value FROM ch_index_checkpoints WHERE job_id=? AND stage='Annotation' ORDER BY window_ordinal",receipt.jobId)(_.getString(1))++
        Sql.rows(c,"SELECT concat_ws('|','passage',ordinal,initial_summary,(value-'id')::text,span_count) FROM ch_problem_passages WHERE generation=? ORDER BY ordinal",generation)(_.getString(1))++
        Sql.rows(c,"SELECT concat_ws('|','chunk',ordinal,(value-'id'-'sessionId')::text,document::text,embedding::text) FROM ch_chunks WHERE generation=? ORDER BY ordinal",generation)(_.getString(1))++
        Sql.rows(c,"SELECT concat_ws('|','search',ordinal,revision,profile,document::text,embedding::text) FROM ch_search_chunks WHERE generation=? ORDER BY ordinal",generation)(_.getString(1))
      }
    }
    val aliased=indexed(true); val canonical=indexed(false)
    assertEquals(aliased,canonical)
    assertEquals(canonical.map(_.takeWhile(_!='|')),"checkpoint" :: List("passage","chunk","search").flatMap(List.fill(3)(_)))
  }}
}
class PostgresPassageWorkerTest extends PostgresPassageWorkerCases(SpaceForm.Text)
class PostgresPassageWorkerPieceTest extends PostgresPassageWorkerCases(SpaceForm.Piece)
