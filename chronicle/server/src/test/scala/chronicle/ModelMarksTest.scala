package chronicle

import cats.effect.{Deferred,IO}
import cats.effect.unsafe.implicits.global
import chronicle.api.Message
import io.circe.Json
import java.nio.charset.StandardCharsets.UTF_8
import java.util.UUID
import org.http4s.{Http as _,Message as _,*}
import org.http4s.client.Client
import ponygirls.retrieval.{AnnotationCall,AnnotationCallEnd,AnnotationPurpose,EmbeddingCall,EmbeddingCallEnd,EmbeddingGuard,EmbeddingPurpose,EmbeddingTelemetry,FailureName,IdentityState,ModelRecorder,MonotonicNanos,
  RetrievalError}

/** The marks of Chronicle's model calls (docs/drafts/20261205-0030-embedding-models/v3-chronicle-mounting-plan.md,
  * P1 to P4): what the shared recorder holds after calls of the embedder, the annotator and the MCP test model
  * through the request client they share, each against an in-process model; the name each failure is counted under;
  * and that no mark changes what a caller is answered. No database. */
final class ModelMarksTest extends munit.FunSuite {
  private val config=Fixtures.config()
  /** A recorder whose clock stands still: every duration is zero, which is a count at a histogram's first place. */
  private def recorder: ModelRecorder = new ModelRecorder(new MonotonicNanos { def read(): Long = 0L })
  /** What `recorder` held, by the series' names; a series that held nothing is absent. */
  private def drained(recorder: ModelRecorder): Map[String,Long] = recorder.drain().readings.map(reading => reading.series.name -> reading.value).toMap
  private def http(app: HttpApp[IO],marks: ModelMarks,capacity: IndexingCapacity): ModelHttp = (for {
    telemetry <- ModelTelemetry.make(new JavaModelTelemetryClock(java.time.Clock.systemUTC(),cats.effect.Clock[IO]))
    admission <- ModelAdmission.make(capacity)
  } yield new ModelHttp(Client.fromHttpApp(app),telemetry,admission,marks)).unsafeRunSync()
  private def http(app: HttpApp[IO],marks: ModelMarks): ModelHttp = http(app,marks,config.indexing)
  private def answering(body: Json): HttpApp[IO] = cats.data.Kleisli(_ => IO.pure(Response[IO](Status.Ok).withEntity(body.noSpaces)))
  private def code(result: Either[Throwable,?]): String = result match {
    case Left(refused: DomainError) => refused.code
    case other => fail(s"a refusal with a code was expected: $other")
  }

  private val tokens=Json.obj("prompt_tokens"->Json.fromInt(11),"completion_tokens"->Json.fromInt(7))
  /** The embedding model's answer to `inputs` inputs: a vector of `width` components each, and its usage. */
  private def vectors(inputs: Int,width: Int): Json = Json.obj("usage"->Json.obj("prompt_tokens"->Json.fromInt(13)),
    "data"->Json.arr((0 until inputs).map(index => Json.obj("index"->Json.fromInt(index),"embedding"->Json.arr((Json.fromInt(1)::List.fill(width-1)(Json.fromInt(0)))*)))*))
  /** An embedding model that answers each request with a vector of `width` components for each input. */
  private def embedding(width: Int): HttpApp[IO] = cats.data.Kleisli(_.as[String].map(body => Response[IO](Status.Ok).withEntity(vectors(Wire.parse(body).hcursor.get[List[String]]("input").toOption.get.size,width).noSpaces)))
  private val window=ProblemPassages.Source(List(Message("u",None,"user","synthetic",None,0))).next(ProblemPassages.SourceCursor.start).get
  private val decision="""{"parts":[{"kind":"Problem","start":{"fragmentIndex":0,"scalarOffset":0},"end":{"fragmentIndex":1,"scalarOffset":0},"continuePrevious":false,"summary":"synthetic","tags":[]}]}"""
  /** The annotation model's answer of `content`, finished as `finish`. */
  private def annotated(finish: String,content: String): Json = Json.obj("choices"->Json.arr(Json.obj("finish_reason"->Json.fromString(finish),"message"->Json.obj("content"->Json.fromString(content)))))
  private val asked=Vector(Json.obj("role"->Json.fromString("system"),"content"->Json.fromString(McpToolModelCodec.system)),Json.obj("role"->Json.fromString("user"),"content"->Json.fromString("synthetic request")))
  private def mcp(http: ModelHttp): IO[McpModelReply] = {
    val model=new OpenAIMcpTestModel(http,config.annotation)
    model.complete("a",model.request(asked,McpTestFixtures.definitions),McpTestFixtures.definitions,Set.empty)
  }
  private val refusal=RetrievalError("model-identity","synthetic refusal of the guard")
  /** An embedder whose identity's guard refuses as `guard` does. */
  private def guarded(http: ModelHttp,guard: EmbeddingGuard): OpenAIEmbedder =
    new OpenAIEmbedder(http,config,new EmbeddingIdentity(EmbeddingResolution.declared(config,None),guard,IO.pure(IdentityState.Declared),_ => ()))

  test("a failed call is counted under one of the eleven names: the name of its code, a code that refines another under the code it refines, every other code and failure under `other`") {
    val ten=List("model-timeout","model-transport","model-http","model-json","model-response-bound","model-output","model-busy","model-identity","invalid","config")
    assertEquals(FailureName.values.toList.map(_.code),ten:+"other")
    ten.foreach { code =>
      assertEquals(ModelMarks.name(DomainError(code,"a detail that is never read")).code,code)
      assertEquals(ModelMarks.name(RetrievalError(code,"a detail that is never read")).code,code)
    }
    List("model-output/truncated","model-output/refusal","model-output/unknown-tool").foreach(refined => assertEquals(ModelMarks.name(DomainError(refined,"")),FailureName.Output,refined))
    assertEquals(ModelMarks.name(ModelRejection.from(ModelRejectionReason.TokenLimit)),FailureName.Output)
    assertEquals(ModelMarks.name(ModelRejection.from(ModelRejectionReason.ResponseByteBound)),FailureName.Output)
    assertEquals(ModelMarks.name(new ModelHttpStatus(503,"model returned HTTP 503")),FailureName.Http)
    assertEquals(ModelMarks.name(new EmbeddingHeld("model-identity","held")),FailureName.Identity)
    List[Throwable](DomainError("stale-claim","lost"),DomainError("mcp-approval-required",""),DomainError("mcp-context-limit",""),DomainError("model-outputs",""),DomainError("",""),
      new IllegalStateException("model-output"),StorageFailure(StorageFailureClass.Unavailable,None,new RuntimeException("model-http"))).foreach(error => assertEquals(ModelMarks.name(error),FailureName.Other,error.toString))
  }

  test("the embedder's calls: a completed one with its inputs, their bytes with the prefix and the prompt's tokens; vectors of another size, a refused stamp and a status are failed calls without tokens; a hold is a failed call that was told its end alone") {
    val held=recorder; val marks=ModelMarks.of(held)
    val texts=List("one","zwölf ☂")
    val embedder=ModelFixtures.embedder(http(embedding(config.embedding.dimensions),marks),config)
    assertEquals(embedder.documents("a",texts).unsafeRunSync(),List.fill(2)(List(1.0,0.0,0.0)))
    assertEquals(embedder.query("b","which").unsafeRunSync(),List(1.0,0.0,0.0))
    // The answer has its usage and a vector for each input, of two components where the space has three.
    assertEquals(code(ModelFixtures.embedder(http(embedding(config.embedding.dimensions-1),marks),config).documents("a",texts).attempt.unsafeRunSync()),"model-output")
    assertEquals(code(ModelFixtures.embedder(http(cats.data.Kleisli(_ => IO.pure(Response[IO](Status.ServiceUnavailable))),marks),config).documents("a",texts).attempt.unsafeRunSync()),"model-http")
    val stamp=new EmbeddingGuard { def before: IO[Unit] = IO.unit; def answer(headers: Headers): IO[Unit] = IO.raiseError(refusal) }
    assertEquals(code(guarded(http(embedding(config.embedding.dimensions),marks),stamp).documents("a",texts).attempt.unsafeRunSync()),"model-identity")
    val hold=new EmbeddingGuard { def before: IO[Unit] = IO.raiseError(refusal); def answer(headers: Headers): IO[Unit] = IO.unit }
    val refused=guarded(http(cats.data.Kleisli(_ => IO.raiseError(new AssertionError("a held request is not sent"))),marks),hold).documents("a",texts).attempt.unsafeRunSync()
    assert(refused.left.exists(_.isInstanceOf[EmbeddingHeld]),refused.toString)
    val bytes=texts.map(text => (config.embedding.documentPrefix+text).getBytes(UTF_8).length.toLong).sum
    assertEquals(drained(held),Map(
      "embedding/documents/completed" -> 1L,"embedding/documents/texts" -> 2L,"embedding/documents/bytes" -> bytes,"embedding/documents/input_tokens" -> 13L,"embedding/documents/usage_calls" -> 1L,
      "embedding/documents/failed/model-output" -> 1L,"embedding/documents/failed/model-http" -> 1L,"embedding/documents/failed/model-identity" -> 2L,
      // In flight one at a time; five calls ended; four of them got a slot (the held one did not), and one completed.
      "embedding/documents/in_flight_max" -> 1L,"embedding/documents/ended_max" -> 5L,"embedding/documents/wait" -> 4L,"embedding/documents/request" -> 1L,"embedding/documents/total" -> 1L,
      "embedding/queries/completed" -> 1L,"embedding/queries/texts" -> 1L,"embedding/queries/bytes" -> (config.embedding.queryPrefix+"which").getBytes(UTF_8).length.toLong,
      "embedding/queries/input_tokens" -> 13L,"embedding/queries/usage_calls" -> 1L,"embedding/queries/in_flight_max" -> 1L,"embedding/queries/ended_max" -> 1L,
      "embedding/queries/wait" -> 1L,"embedding/queries/request" -> 1L,"embedding/queries/total" -> 1L,"embedding/all/ended_max" -> 6L))
    // Every slot was given back: nothing is in flight in the minute that follows.
    assertEquals(drained(held),Map.empty[String,Long])
  }

  test("the annotator's calls: an accepted answer is completed, with the prompt's and the completion's tokens where it reported both; an answer that the annotator refuses is failed `model-output` and adds no tokens") {
    val held=recorder
    def annotate(answer: Json): Either[Throwable,ProblemPassages.Decision] = new OpenAIProblemPassageAnnotator(http(answering(answer),ModelMarks.of(held)),config).annotate("a",window,None).attempt.unsafeRunSync()
    val usage="usage"->tokens
    assert(annotate(annotated("stop",decision).mapObject(_.add(usage._1,usage._2))).isRight)
    // No usage, and a usage of which one of the two counters is no number: completed calls that reported no tokens.
    assert(annotate(annotated("stop",decision)).isRight)
    assert(annotate(annotated("stop",decision).mapObject(_.add("usage",tokens.mapObject(_.add("prompt_tokens",Json.fromString("bad")))))).isRight)
    // Refused answers, each with its usage: an answer that is no decision, and one cut at the token limit.
    assertEquals(code(annotate(annotated("stop","{}").mapObject(_.add(usage._1,usage._2)))),"model-output")
    assertEquals(code(annotate(annotated("length","").mapObject(_.add(usage._1,usage._2)))),"model-output/truncated")
    assertEquals(drained(held),Map(
      "annotation/annotation/completed" -> 3L,"annotation/annotation/input_tokens" -> 11L,"annotation/annotation/output_tokens" -> 7L,"annotation/annotation/usage_calls" -> 1L,
      "annotation/annotation/failed/model-output" -> 2L,"annotation/annotation/in_flight_max" -> 1L,"annotation/annotation/ended_max" -> 5L,
      "annotation/annotation/wait" -> 5L,"annotation/annotation/request" -> 3L,"annotation/annotation/total" -> 3L,"annotation/all/ended_max" -> 5L))
  }

  test("the MCP test model's calls are those of the purpose `mcp-test`: an accepted reply is completed with its tokens, a reply that the model's client refuses is failed `model-output` without them") {
    val held=recorder
    val reply=McpTestFixtures.finalReply("synthetic response").mapObject(_.add("usage",tokens))
    assertEquals(mcp(http(answering(reply),ModelMarks.of(held))).unsafeRunSync().response,Some("synthetic response"))
    // An answer without a choice, with its usage.
    assertEquals(code(mcp(http(answering(Json.obj("usage"->tokens)),ModelMarks.of(held))).attempt.unsafeRunSync()),"model-output")
    assertEquals(drained(held),Map(
      "annotation/mcp-test/completed" -> 1L,"annotation/mcp-test/input_tokens" -> 11L,"annotation/mcp-test/output_tokens" -> 7L,"annotation/mcp-test/usage_calls" -> 1L,
      "annotation/mcp-test/failed/model-output" -> 1L,"annotation/mcp-test/in_flight_max" -> 1L,"annotation/mcp-test/ended_max" -> 2L,
      "annotation/mcp-test/wait" -> 2L,"annotation/mcp-test/request" -> 1L,"annotation/mcp-test/total" -> 1L,"annotation/all/ended_max" -> 2L))
  }

  /** A model that answers each round of a run with tool calls of the ids that `ids` gives for the round (the replies
    * the run was given before it), and with its usage. */
  private def calling(ids: Int => List[String]): HttpApp[IO] = cats.data.Kleisli(_.as[String].map { body =>
    val round=Wire.parse(body).hcursor.get[Vector[Json]]("messages").toOption.get.count(_.hcursor.get[String]("role").toOption.contains("assistant"))
    Response[IO](Status.Ok).withEntity(McpTestFixtures.toolReply(ids(round).map(id => (id,"search",Json.obj())),None).mapObject(_.add("usage",tokens)).noSpaces)
  })
  /** One run of the MCP test to its end, over the model's own client on `http` and tools that answer at once. */
  private def run(http: ModelHttp): McpRunSnapshot = (for {
    authorization <- McpTestFixtures.authorization
    clock <- McpTestFixtures.clock
    tools <- McpTestFixtures.tools((access,_,_,admission) => access.fresh *> IO { admission.consume(1L); Json.obj() })
    ended <- McpTestRuns.resource(tools,new OpenAIMcpTestModel(http,config.annotation),authorization,clock,McpTestFixtures.encoding,IO(UUID.randomUUID())).use { runner =>
      runner.connection(UUID.randomUUID()).use { connection =>
        for {
          catalog <- runner.catalog(McpTestFixtures.identity)
          id <- IO(UUID.randomUUID())
          _ <- runner.start(McpTestFixtures.identity,connection,catalog.instanceId,id,"synthetic request")
          ended <- McpTestFixtures.settled(runner,McpTestFixtures.identity,catalog.instanceId,id)
        } yield ended
      }
    }
  } yield ended).unsafeRunSync()
  test("what a run of the MCP test refuses of a reply that the model's client accepted: a reply that uses a tool call id of an earlier round again fails the run `model-output`, and its call is failed `model-output` without tokens; a reply that takes the run beyond its tool calls fails the run `mcp-call-limit`, and its call is completed, with its tokens") {
    val held=recorder
    // Each round asks for one search under the same id: the second reply is the one refused.
    val reused=run(http(calling(_ => List("call-1")),ModelMarks.of(held)))
    assertEquals((reused.state,reused.failure.map(_.code)),(McpRunState.Failed,Some("model-output")))
    assertEquals(drained(held),Map(
      "annotation/mcp-test/completed" -> 1L,"annotation/mcp-test/input_tokens" -> 11L,"annotation/mcp-test/output_tokens" -> 7L,"annotation/mcp-test/usage_calls" -> 1L,
      "annotation/mcp-test/failed/model-output" -> 1L,"annotation/mcp-test/in_flight_max" -> 1L,"annotation/mcp-test/ended_max" -> 2L,
      "annotation/mcp-test/wait" -> 2L,"annotation/mcp-test/request" -> 1L,"annotation/mcp-test/total" -> 1L,"annotation/all/ended_max" -> 2L))
    // Each round asks for four searches under ids of its own: the reply of the round after the last that the run's
    // tool calls admit is the one the run stops at.
    val each=4
    val rounds=(McpRunLimits.maximumToolCalls/each+1).toLong
    val limited=run(http(calling(round => (0 until each).toList.map(index => s"call-$round-$index")),ModelMarks.of(held)))
    assertEquals((limited.state,limited.failure.map(_.code)),(McpRunState.Failed,Some("mcp-call-limit")))
    assertEquals(drained(held),Map(
      "annotation/mcp-test/completed" -> rounds,"annotation/mcp-test/input_tokens" -> 11L*rounds,"annotation/mcp-test/output_tokens" -> 7L*rounds,"annotation/mcp-test/usage_calls" -> rounds,
      "annotation/mcp-test/in_flight_max" -> 1L,"annotation/mcp-test/ended_max" -> rounds,
      "annotation/mcp-test/wait" -> rounds,"annotation/mcp-test/request" -> rounds,"annotation/mcp-test/total" -> rounds,"annotation/all/ended_max" -> rounds))
  }

  test("a run's check of its caller comes before its refusal of a reply, as it did: a run whose caller's authority changed while the model answered with a tool call id of an earlier round ends as one that lost its authority, its trace erased, and that reply's call is a failed call `model-output` all the same") {
    val held=recorder
    (for {
      authorization <- McpTestFixtures.authorization
      clock <- McpTestFixtures.clock
      tools <- McpTestFixtures.tools((access,_,_,admission) => access.fresh *> IO { admission.consume(1L); Json.obj() })
      begun <- Deferred[IO,Unit]
      checking <- Deferred[IO,Unit]
      checked <- Deferred[IO,Unit]
      // The model answers its first round when the case lets it. Its second answer, under the id of the first, comes
      // when the caller's authority has changed; the run's next check of its caller is held where it has read that.
      app: HttpApp[IO]=cats.data.Kleisli(_.as[String].flatMap { body =>
        val second=Wire.parse(body).hcursor.get[Vector[Json]]("messages").toOption.get.exists(_.hcursor.get[String]("role").toOption.contains("assistant"))
        (if(second) authorization.revision(2L) *> authorization.nextVerifyWait(checking,checked) else begun.get)
          .as(Response[IO](Status.Ok).withEntity(McpTestFixtures.toolReply(List(("call-1","search",Json.obj())),None).mapObject(_.add("usage",tokens)).noSpaces))
      })
      ended <- McpTestRuns.resource(tools,new OpenAIMcpTestModel(http(app,ModelMarks.of(held)),config.annotation),authorization,clock,McpTestFixtures.encoding,IO(UUID.randomUUID())).use { runner =>
        runner.connection(UUID.randomUUID()).use { connection =>
          for {
            catalog <- runner.catalog(McpTestFixtures.identity)
            id <- IO(UUID.randomUUID())
            _ <- runner.start(McpTestFixtures.identity,connection,catalog.instanceId,id,"synthetic request")
            _ <- begun.complete(())
            // The authority is as it was before the held check goes on, so that the case can read the run: the check
            // fails by what it read.
            _ <- checking.get.timeoutTo(scala.concurrent.duration.DurationInt(10).seconds,IO.raiseError(new AssertionError("the run checks its caller once the model has answered"))) *> authorization.revision(1L) *> checked.complete(())
            ended <- McpTestFixtures.settled(runner,McpTestFixtures.identity,catalog.instanceId,id)
          } yield ended
        }
      }
    } yield {
      assertEquals((ended.state,ended.failure.map(_.code),ended.events),(McpRunState.AuthorizationLost,Some("authorization-changed"),Nil))
      assertEquals(drained(held),Map(
        "annotation/mcp-test/completed" -> 1L,"annotation/mcp-test/input_tokens" -> 11L,"annotation/mcp-test/output_tokens" -> 7L,"annotation/mcp-test/usage_calls" -> 1L,
        "annotation/mcp-test/failed/model-output" -> 1L,"annotation/mcp-test/in_flight_max" -> 1L,"annotation/mcp-test/ended_max" -> 2L,
        "annotation/mcp-test/wait" -> 2L,"annotation/mcp-test/request" -> 1L,"annotation/mcp-test/total" -> 1L,"annotation/all/ended_max" -> 2L))
    }).unsafeRunSync()
  }

  test("a call whose caller cancels it is a cancelled call, and one that waits for the slot of its purpose is not in flight: the most in flight is the purpose's slots") {
    val held=recorder
    (for {
      arrived <- Deferred[IO,Unit]
      release <- Deferred[IO,Unit]
      // The first request is held until the case lets it go; every later one is answered at once.
      app: HttpApp[IO]=cats.data.Kleisli(_.as[String].flatMap(body => arrived.complete(()).flatMap(first => IO.whenA(first)(release.get)).as(
        Response[IO](Status.Ok).withEntity(vectors(Wire.parse(body).hcursor.get[List[String]]("input").toOption.get.size,config.embedding.dimensions).noSpaces))))
      // The recorder's marks, of which a query's `queued` is told to the case as well.
      waits <- Deferred[IO,Unit]
      marks=new ModelMarks(new EmbeddingTelemetry {
        def call(purpose: EmbeddingPurpose): IO[EmbeddingCall] = held.embedding.call(purpose).map(told => if(purpose!=EmbeddingPurpose.Query) told else new EmbeddingCall {
          def queued: IO[Unit] = told.queued *> waits.complete(()).void
          def started: IO[Unit] = told.started
          def left: IO[Unit] = told.left
          def ended(end: EmbeddingCallEnd): IO[Unit] = told.ended(end)
        })
      },held.annotation)
      embedder=ModelFixtures.embedder(http(app,marks,IndexingCapacity(2,1,2)),config.copy(embedding=config.embedding.copy(timeoutSeconds=60)))
      first <- embedder.documents("a",List("one")).start
      _ <- arrived.get
      second <- embedder.documents("a",List("two")).start
      cancelled <- embedder.query("a","which").start
      // Both wait for the one slot that the first call holds; the query's caller gives up once the query has told
      // that it waits.
      _ <- waits.get *> cancelled.cancel
      waiting <- IO(drained(held))
      _ <- release.complete(()) *> first.joinWithNever *> second.joinWithNever
      ended <- IO(drained(held))
    } yield {
      assertEquals(waiting,Map("embedding/documents/in_flight_max" -> 1L,"embedding/documents/wait" -> 1L,"embedding/queries/cancelled" -> 1L,"embedding/queries/ended_max" -> 1L,"embedding/all/ended_max" -> 1L))
      assertEquals(ended.get("embedding/documents/completed"),Some(2L))
      assertEquals(ended.get("embedding/documents/in_flight_max"),Some(1L),"the second call got the slot when the first had given it back")
      assertEquals(ended.get("embedding/documents/wait"),Some(1L))
    }).unsafeRunSync()
  }

  /** Marks of which every one fails, thrown where `thrown` and as a failed effect otherwise. */
  private def failing(thrown: Boolean): ModelMarks = {
    def fault: IO[Unit] = if(thrown) throw new IllegalStateException("a mark that throws") else IO.raiseError(new IllegalStateException("a mark that fails"))
    new ModelMarks(new EmbeddingTelemetry {
      def call(purpose: EmbeddingPurpose): IO[EmbeddingCall] = IO.pure(new EmbeddingCall {
        def queued: IO[Unit] = fault; def started: IO[Unit] = fault; def left: IO[Unit] = fault; def ended(end: EmbeddingCallEnd): IO[Unit] = fault
      })
    },_ => IO.pure(new AnnotationCall {
      def queued: IO[Unit] = fault; def started: IO[Unit] = fault; def left: IO[Unit] = fault; def ended(end: AnnotationCallEnd): IO[Unit] = fault
    }))
  }
  /** A recorder that gives no marks: asking it for a call's fails, thrown where `thrown`. */
  private def markless(thrown: Boolean): ModelMarks = {
    def fault[A]: IO[A] = if(thrown) throw new IllegalStateException("no marks") else IO.raiseError(new IllegalStateException("no marks"))
    new ModelMarks(new EmbeddingTelemetry { def call(purpose: EmbeddingPurpose): IO[EmbeddingCall] = fault },_ => fault)
  }
  /** The marks of a recorder whose every number of a completed call is at the greatest it holds. */
  private def full: ModelMarks = {
    val held=recorder
    def filled[A](call: IO[A])(ended: A => IO[Unit]): Unit = (1 to 2).foreach(_ => call.flatMap(ended).unsafeRunSync())
    EmbeddingPurpose.values.foreach(purpose => filled(held.embedding.call(purpose))(_.ended(EmbeddingCallEnd.Completed(Int.MaxValue,Long.MaxValue,Some(Long.MaxValue)))))
    AnnotationPurpose.values.foreach(purpose => filled(held.annotation(purpose))(_.ended(AnnotationCallEnd.Completed(Some(ponygirls.retrieval.TokenUsage(Long.MaxValue,Long.MaxValue))))))
    ModelMarks.of(held)
  }
  test("no mark changes an answer: with marks that throw or fail, a recorder that gives no marks and a full recorder, the embedder, the annotator and the MCP test model answer what the model answered, and refuse what they refuse with their own failure") {
    val reply=McpTestFixtures.finalReply("synthetic response").mapObject(_.add("usage",tokens))
    List[(String,ModelMarks)]("marks that throw" -> failing(true),"marks that fail" -> failing(false),"no marks, thrown" -> markless(true),"no marks, failed" -> markless(false),"a full recorder" -> full).foreach { (name,marks) =>
      assertEquals(ModelFixtures.embedder(http(embedding(config.embedding.dimensions),marks),config).documents("a",List("one")).unsafeRunSync(),List(List(1.0,0.0,0.0)),name)
      assertEquals(ModelFixtures.embedder(http(embedding(config.embedding.dimensions),marks),config).query("a","which").unsafeRunSync(),List(1.0,0.0,0.0),name)
      assertEquals(new OpenAIProblemPassageAnnotator(http(answering(annotated("stop",decision).mapObject(_.add("usage",tokens))),marks),config).annotate("a",window,None).unsafeRunSync().parts.size,1,name)
      assertEquals(mcp(http(answering(reply),marks)).unsafeRunSync().response,Some("synthetic response"),name)
      assertEquals(code(ModelFixtures.embedder(http(embedding(config.embedding.dimensions-1),marks),config).documents("a",List("one")).attempt.unsafeRunSync()),"model-output",name)
      assertEquals(code(new OpenAIProblemPassageAnnotator(http(answering(annotated("stop","{}")),marks),config).annotate("a",window,None).attempt.unsafeRunSync()),"model-output",name)
      assertEquals(code(mcp(http(answering(Json.obj()),marks)).attempt.unsafeRunSync()),"model-output",name)
    }
  }
}
