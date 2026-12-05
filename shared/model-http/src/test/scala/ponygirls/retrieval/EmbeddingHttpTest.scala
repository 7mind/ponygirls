package ponygirls.retrieval

import cats.effect.{Deferred,IO,Ref,Resource}
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import org.http4s.*
import org.http4s.client.Client
import org.http4s.ember.server.EmberServerBuilder
import com.comcast.ip4s.*
import io.circe.Json
import java.nio.file.Files
import scala.concurrent.duration.*

class EmbeddingHttpTest extends munit.FunSuite {
  override val munitTimeout = 30.seconds
  private val emptyCredential=Files.createTempFile("controlled-model-empty-credential",".txt")
  override def afterAll(): Unit = { Files.deleteIfExists(emptyCredential); () }
  private val reply="""{"data":[{"index":0,"embedding":[1,0,0]}]}"""
  private def config(url: String): EmbeddingEndpoint = EmbeddingEndpoint(url,"controlled","immutable-v1",3,false,"doc:","query:","cosine",emptyCredential.toString,3.seconds,65536,16,16384,262144)
  private def server(app: HttpApp[IO]): Resource[IO,(Client[IO],String)] = for {
    s <- EmberServerBuilder.default[IO].withHost(Host.fromString("127.0.0.1").get).withPort(Port.fromInt(0).get).withHttpApp(app).build
    c <- JsonHttp.client(5.seconds)
  } yield (c,s"http://127.0.0.1:${s.address.getPort}/full/operation?fixed=true")
  private def response(text: String): HttpApp[IO] = cats.data.Kleisli(_ => IO.pure(Response[IO](Status.Ok).withEntity(text)))
  private def query(body: String,cfg: EmbeddingEndpoint => EmbeddingEndpoint): Either[Throwable,List[Double]] = server(response(body)).use { (http,url) =>
    EmbeddingClient.make(http,cfg(config(url)),1,1,EmbeddingTelemetry.noop).flatMap(_.query("fixture")).attempt
  }.unsafeRunSync()
  test("Blackbox-GoodCommunication: explicit full URL, prefixes, model, dimension option and response order") {
    List(false,true).foreach { send =>
      val app: HttpApp[IO]=cats.data.Kleisli { request => request.as[String].map { raw =>
        val json=io.circe.parser.parse(raw).toOption.get
        assertEquals(request.uri.path.renderString,"/full/operation")
        assertEquals(request.uri.query.params.get("fixed"),Some("true"))
        assertEquals(request.headers.get(org.typelevel.ci.CIString("Authorization")),None)
        assertEquals(json.hcursor.get[String]("model").toOption,Some("controlled"))
        assertEquals(json.hcursor.get[List[String]]("input").toOption,Some(List("doc:first","doc:second")))
        assertEquals(json.hcursor.get[Int]("dimensions").toOption,if(send) Some(3) else None)
        Response[IO](Status.Ok).withEntity("""{"data":[{"index":1,"embedding":[0,1,0]},{"index":0,"embedding":[1,0,0]}]}""")
      } }
      server(app).use { (http,url) => EmbeddingClient.make(http,config(url).copy(sendDimensions=send),1,0,EmbeddingTelemetry.noop).flatMap(_.documents(List("first","second"))).map(values => assertEquals(values,List(List(1.0,0.0,0.0),List(0.0,1.0,0.0)))) }.unsafeRunSync()
    }
  }
  List(
    "missing data"->"{}",
    "wrong count"->"""{"data":[]}""",
    "wrong index"->"""{"data":[{"index":1,"embedding":[1,0,0]}]}""",
    "missing index"->"""{"data":[{"embedding":[1,0,0]}]}""",
    "wrong dimensions"->"""{"data":[{"index":0,"embedding":[1,0]}]}""",
    "zero"->"""{"data":[{"index":0,"embedding":[0,0,0]}]}""",
    "null"->"""{"data":[{"index":0,"embedding":[null,0,0]}]}""",
    "float overflow"->"""{"data":[{"index":0,"embedding":[1e100,0,0]}]}""",
    "float underflow"->"""{"data":[{"index":0,"embedding":[1e-200,0,0]}]}""",
    "malformed JSON"->"not json"
  ).foreach { (name,body) => test(s"Blackbox-GoodCommunication: rejects $name without fallback") { assert(query(body,identity).isLeft) } }
  test("Blackbox-GoodCommunication: duplicate indexes rejected, no implicit truncation") {
    val body="""{"data":[{"index":0,"embedding":[1,0,0]},{"index":0,"embedding":[1,0,0]}]}"""
    server(response(body)).use { (http,url) => EmbeddingClient.make(http,config(url),1,0,EmbeddingTelemetry.noop).flatMap(_.documents(List("one","two"))).attempt.map(r => assert(r.isLeft)) }.unsafeRunSync()
  }
  test("Blackbox-GoodCommunication: body bound and HTTP status never expose provider body") {
    assertEquals(query(reply,c => c.copy(maxResponseBytes=5)).left.toOption.get.asInstanceOf[RetrievalError].code,"model-response-bound")
    val app: HttpApp[IO]=cats.data.Kleisli(_ => IO.pure(Response[IO](Status.TooManyRequests).withEntity("secret fixture provider body")))
    server(app).use { (http,url) => EmbeddingClient.make(http,config(url),1,0,EmbeddingTelemetry.noop).flatMap(_.query("fixture")).attempt.map { result =>
      val error=result.left.toOption.get
      assertEquals(error.getMessage,"model returned HTTP 429")
      assert(!error.toString.contains("secret"))
    } }.unsafeRunSync()
  }
  test("Blackbox-GoodCommunication: whole-call deadline includes body progress") {
    val body=fs2.Stream.emit('{'.toByte).covary[IO]++fs2.Stream.awakeEvery[IO](20.millis).as(' '.toByte)
    val app: HttpApp[IO]=cats.data.Kleisli(_ => IO.pure(Response[IO](Status.Ok).withBodyStream(body)))
    server(app).use { (http,url) => EmbeddingClient.make(http,config(url).copy(deadline=150.millis),1,0,EmbeddingTelemetry.noop).flatMap(_.query("fixture")).attempt.map(r => assertEquals(r.left.toOption.get.asInstanceOf[RetrievalError].code,"model-timeout")) }.unsafeRunSync()
  }
  test("Blackbox-GoodCommunication: explicit credential file only; secrets never in descriptors/errors") {
    val path=Files.createTempFile("controlled-embedding-credential",".txt")
    try {
      Files.writeString(path,"fixture-bearer-secret\n")
      val app: HttpApp[IO]=cats.data.Kleisli { request => IO {
        assertEquals(request.headers.get(org.typelevel.ci.CIString("Authorization")).map(_.head.value),Some("Bearer fixture-bearer-secret"))
        Response[IO](Status.Ok).withEntity(reply)
      } }
      server(app).use { (http,url) =>
        val cfg=config(url).copy(credentialFile=path.toString)
        assert(!cfg.space.json.noSpaces.contains("secret")); assert(!cfg.space.json.noSpaces.contains(path.toString))
        EmbeddingClient.make(http,cfg,1,0,EmbeddingTelemetry.noop).flatMap(_.query("fixture")).void *>
          EmbeddingClient.make(http,cfg.copy(credentialFile=path.toString+"-absent"),1,0,EmbeddingTelemetry.noop).flatMap(_.query("fixture")).attempt.map { r =>
            val error=r.left.toOption.get
            assertEquals(error.getMessage,"model credential file unavailable")
            assert(!error.toString.contains(path.toString))
          }
      }.unsafeRunSync()
    } finally Files.delete(path)
  }
  test("Effectual-GoodCommunication: document admission runs after credential resolution and before sending") {
    val path=Files.createTempFile("controlled-document-credential",".txt")
    try {
      Files.writeString(path,"fixture-original\n")
      val app: HttpApp[IO]=cats.data.Kleisli { request => IO {
        assertEquals(request.headers.get(org.typelevel.ci.CIString("Authorization")).map(_.head.value),Some("Bearer fixture-original"))
        assert(!Files.exists(path),"request was sent before the grant")
        Response[IO](Status.Ok).withEntity(reply)
      } }
      server(app).use { (http,url) =>
        EmbeddingClient.make(http,config(url).copy(credentialFile=path.toString),1,0,EmbeddingTelemetry.noop).flatMap { client =>
          client.documents(List("fixture"),IO.blocking(Files.delete(path))).map(result => assertEquals(result,List(List(1.0,0.0,0.0))))
        }
      }.unsafeRunSync()
    } finally Files.deleteIfExists(path)
  }
  test("Blackbox-GoodCommunication: input/body/batch bounds reject before provider call") {
    val calls=new java.util.concurrent.atomic.AtomicInteger()
    val app: HttpApp[IO]=cats.data.Kleisli(_ => IO { calls.incrementAndGet(); Response[IO](Status.Ok).withEntity(reply) })
    server(app).use { (http,url) => EmbeddingClient.make(http,config(url).copy(maxInputBytes=8,maxBatch=1,maxRequestBytes=100),1,0,EmbeddingTelemetry.noop).flatMap { client =>
      client.query("long fixture").attempt.flatMap(r => IO(assert(r.isLeft))) *>
        client.documents(List("a","b")).attempt.flatMap(r => IO(assert(r.isLeft))) *>
        IO(assertEquals(calls.get(),0))
    } }.unsafeRunSync()
  }
  test("Blackbox-GoodCommunication: bounded admission, queued cancellation and running cancellation release capacity") {
    (for {
      hold <- Deferred[IO,Unit]
      entered <- Deferred[IO,Unit]
      twoQueued <- Deferred[IO,Unit]
      queueCount <- Ref.of[IO,Int](0)
      events <- Ref.of[IO,List[EmbeddingCallEnd]](Nil)
      telemetry = new EmbeddingTelemetry {
        def call(p: EmbeddingPurpose): IO[EmbeddingCall] = IO.pure(new EmbeddingCall {
          def queued: IO[Unit] = queueCount.updateAndGet(_+1).flatMap(n => if(n>=2) twoQueued.complete(()).void else IO.unit)
          def started: IO[Unit] = IO.unit
          def left: IO[Unit] = IO.unit
          def ended(end: EmbeddingCallEnd): IO[Unit] = events.update(_:+end)
        })
      }
      app: HttpApp[IO] = cats.data.Kleisli(_ => entered.complete(()).void *> hold.get.as(Response[IO](Status.Ok).withEntity(reply)))
      _ <- server(app).use { (http,url) => for {
        client <- EmbeddingClient.make(http,config(url),1,1,telemetry)
        first <- client.query("one").start
        _ <- entered.get
        queued <- client.query("two").start
        _ <- twoQueued.get
        busy <- client.query("three").attempt
        _ <- IO(assertEquals(busy.left.toOption.get.asInstanceOf[RetrievalError].code,"model-busy"))
        _ <- queued.cancel
        _ <- first.cancel
        _ <- hold.complete(())
        next <- client.query("next")
        _ <- IO(assertEquals(next,List(1.0,0.0,0.0)))
        outcomes <- events.get
        _ <- IO { assert(outcomes.contains(EmbeddingCallEnd.Cancelled)); assert(outcomes.exists { case _: EmbeddingCallEnd.Completed => true; case _ => false }) }
      } yield () }
    } yield ()).unsafeRunSync()
  }
  test("BA: URL/revision/dimensions/normalization are explicit validated config") {
    List("relative","file:///tmp/model","http://user:secret@localhost/model","http://localhost/model#fragment").foreach { url => intercept[RetrievalError](config(url).validate()) }
    intercept[RetrievalError](config("http://127.0.0.1/model").copy(revision="").validate())
    intercept[RetrievalError](config("http://127.0.0.1/model").copy(dimensions=4001).validate())
  }
  test("Blackbox-GoodCommunication: controlled connection refusal has safe diagnostics without URL/payload/credential path") {
    val cfg=config("http://127.0.0.1:1/model?token=controlled-secret")
    val result=JsonHttp.client(1.second).use { http => EmbeddingClient.make(http,cfg,1,0,EmbeddingTelemetry.noop).flatMap(_.query("controlled private input")).attempt }.unsafeRunSync()
    val error=result.left.toOption.get
    assertEquals(error.getMessage,"model transport failed")
    assertEquals(error.getCause,null)
    assert(!error.toString.contains("controlled"))
    assertEquals(cfg.toString,"EmbeddingEndpoint(<redacted>)")
  }

  /** A telemetry that keeps every mark it is told, each with the number of its call (from 1, in the order the calls
    * began) and in the order the marks were told; `queuedTwice` ends when a second call was told `queued`. */
  private final class Marked(marks: Ref[IO,Vector[(Int,String)]],val queuedTwice: Deferred[IO,Unit]) extends EmbeddingTelemetry {
    private val begun=new java.util.concurrent.atomic.AtomicInteger
    def call(purpose: EmbeddingPurpose): IO[EmbeddingCall] = IO { val number=begun.incrementAndGet(); new EmbeddingCall {
      private def mark(text: String): IO[Unit] = marks.update(_:+(number->text))
      def queued: IO[Unit] = marks.modify { before => val after=before:+(number->"queued"); (after,after.count(_._2=="queued")) }.flatMap(n => IO.whenA(n==2)(queuedTwice.complete(()).void))
      def started: IO[Unit] = mark("started")
      def left: IO[Unit] = mark("left")
      def ended(end: EmbeddingCallEnd): IO[Unit] = mark(s"ended $end")
    } }
    /** The marks of the call of `number`, in their order. */
    def of(number: Int): IO[Vector[String]] = marks.get.map(_.collect { case (`number`,text) => text })
    def all: IO[Vector[(Int,String)]] = marks.get
  }
  private def marked: IO[Marked] = (Ref.of[IO,Vector[(Int,String)]](Vector.empty),Deferred[IO,Unit]).mapN(new Marked(_,_))
  /** A server that tells `entered` of each request and answers it once `released` ends. */
  private def held(entered: Deferred[IO,Unit],released: Deferred[IO,Unit]): HttpApp[IO] = cats.data.Kleisli(_ => entered.complete(()).void *> released.get.as(Response[IO](Status.Ok).withEntity(reply)))
  private def code(result: Either[Throwable,Any]): String = result.left.toOption.get.asInstanceOf[RetrievalError].code
  private val oneQuery="ended Completed(1,9,None)"

  test("Marks: a call that completes is told queued, started, left and its end, each once and in that order, with the inputs it sent and their bytes with the prefix") {
    val body="""{"data":[{"index":0,"embedding":[1,0,0]},{"index":1,"embedding":[0,1,0]}]}"""
    (for {
      seen <- marked
      _ <- server(response(body)).use { (http,url) => EmbeddingClient.make(http,config(url),1,0,seen).flatMap(_.documents(List("a\u00f1b","\u65e5\u672c"))) }
      // "doc:" and a, a letter of two bytes, b: 8 bytes; "doc:" and two letters of three bytes: 10.
      _ <- seen.all.map(assertEquals(_,Vector(1->"queued",1->"started",1->"left",1->"ended Completed(2,18,None)")))
    } yield ()).unsafeRunSync()
  }
  test("Marks: a call cancelled while it waits for a slot is told queued and its end, never started and never left; the call that held the slot is told its own") {
    (for {
      seen <- marked
      entered <- Deferred[IO,Unit]
      released <- Deferred[IO,Unit]
      _ <- server(held(entered,released)).use { (http,url) => for {
        client <- EmbeddingClient.make(http,config(url),1,1,seen)
        first <- client.query("one").start
        _ <- entered.get
        waiting <- client.query("two").start
        _ <- seen.queuedTwice.get
        _ <- waiting.cancel
        _ <- seen.of(2).map(assertEquals(_,Vector("queued","ended Cancelled")))
        _ <- released.complete(())
        _ <- first.joinWithNever
        _ <- seen.of(1).map(assertEquals(_,Vector("queued","started","left",oneQuery)))
      } yield () }
    } yield ()).unsafeRunSync()
  }
  test("Marks: a call cancelled while it holds its slot is told left before its end, once") {
    (for {
      seen <- marked
      entered <- Deferred[IO,Unit]
      released <- Deferred[IO,Unit]
      _ <- server(held(entered,released)).use { (http,url) => for {
        client <- EmbeddingClient.make(http,config(url),1,0,seen)
        only <- client.query("one").start
        _ <- entered.get
        _ <- only.cancel
        _ <- seen.all.map(assertEquals(_,Vector(1->"queued",1->"started",1->"left",1->"ended Cancelled")))
        _ <- released.complete(())
      } yield () }
    } yield ()).unsafeRunSync()
  }
  /** What a call that its deadline ended can have been told before its end: the deadline is a timer of the host, and it
    * may pass while the call holds its slot, as it took the slot, while it waited for one, or before it was admitted. */
  private val beforeADeadline=List(Vector("queued","started","left"),Vector("queued","left"),Vector("queued"),Vector.empty[String])
  private val timedOut="ended Failed(Some(model-timeout))"
  test("Marks: a call whose deadline passes while it waits for a slot is told a failure of model-timeout as its end, after queued, never started and never left") {
    val seenSchedule=(for {
      seen <- marked
      granted <- Deferred[IO,Unit]
      released <- Deferred[IO,Unit]
      schedule <- server(response(reply)).use { (http,url) => for {
        client <- EmbeddingClient.make(http,config(url).copy(deadline=200.millis),1,1,seen)
        // The first call keeps its slot beyond every deadline once its grant holds it: the grant cannot be interrupted.
        first <- client.documents(List("one"),IO.uncancelable(_ => granted.complete(()).void *> released.get)).attempt.start
        held <- IO.race(granted.get,first.joinWithNever)
        schedule <- held match {
          case Left(()) => for {
            // The slot is taken until the case releases it, after the second call has ended: no schedule gives the
            // second call a slot, and nothing but its own deadline ends it.
            waited <- client.query("two").attempt
            second <- seen.of(2)
            _ <- IO {
              assertEquals(code(waited),"model-timeout")
              assertEquals(second.lastOption,Some(timedOut))
              // Told `queued` before, unless the deadline passed before the call was told that.
              assert(List(Vector("queued"),Vector.empty[String]).contains(second.dropRight(1)),second.toString)
            }
            _ <- released.complete(())
            // The first call ends before the server is closed; nothing is asserted of how.
            _ <- first.joinWithNever
          } yield s"the second call waited for the slot and was told ${second.dropRight(1).mkString("[",", ","]")} before its end"
          case Right(ended) => for {
            // The first call's own deadline passed before its grant held it: no call waited for a slot in this run, and
            // what holds is what holds of any call that its deadline ended.
            first <- seen.of(1)
            _ <- IO {
              assertEquals(code(ended),"model-timeout")
              assertEquals(first.lastOption,Some(timedOut))
              assert(beforeADeadline.contains(first.dropRight(1)),first.toString)
            }
          } yield "the first call's deadline passed before its grant held the slot"
        }
      } yield schedule }
    } yield schedule).unsafeRunSync()
    println(s"EmbeddingHttpTest: the deadline in the queue: $seenSchedule")
  }
  test("Marks: a deadline that ends a call is a failed call of model-timeout, as its caller is told, never a cancelled one, wherever the call was when it passed; a call that held its slot then is told left before it") {
    val seenSchedule=(for {
      seen <- marked
      entered <- Deferred[IO,Unit]
      released <- Deferred[IO,Unit]
      schedule <- server(held(entered,released)).use { (http,url) => for {
        client <- EmbeddingClient.make(http,config(url).copy(deadline=200.millis),1,0,seen)
        // The server answers no request before the case has made its assertions: nothing but the deadline ends the call.
        // The case fails for its two relocations (the end told inside the slot; the deadline outside the marks) when
        // the whole call's deadline is delivered before the exchange's own, which is the usual order because it is set
        // first; when the exchange's is delivered first the failure is raised inside the slot and neither shows.
        result <- client.query("one").attempt
        marks <- seen.all
        reached <- entered.tryGet
        _ <- IO {
          assertEquals(code(result),"model-timeout")
          assertEquals(marks.lastOption,Some(1 -> timedOut))
          val before=marks.dropRight(1).map(_._2)
          assert(beforeADeadline.contains(before),before.toString)
          // A request that reached the server was sent by a call that had been told `started`.
          if(reached.nonEmpty) assertEquals(before,Vector("queued","started","left"))
        }
        _ <- released.complete(())
      } yield s"the call was told ${marks.dropRight(1).map(_._2).mkString("[",", ","]")} before its end, and its request ${if(reached.nonEmpty) "reached" else "did not reach"} the server" }
    } yield schedule).unsafeRunSync()
    println(s"EmbeddingHttpTest: the deadline of a call: $seenSchedule")
  }
  test("Marks: a call refused before admission is told its end alone, with its code: a bound of the request, a full queue, a guard that holds") {
    (for {
      seen <- marked
      entered <- Deferred[IO,Unit]
      released <- Deferred[IO,Unit]
      requests <- Ref.of[IO,Int](0)
      app: HttpApp[IO] = cats.data.Kleisli(request => requests.update(_+1) *> held(entered,released)(request))
      holding = new EmbeddingGuard {
        def before: IO[Unit] = IO.raiseError(RetrievalError("model-identity","controlled hold"))
        def answer(headers: Headers): IO[Unit] = IO.unit
      }
      _ <- server(app).use { (http,url) => for {
        client <- EmbeddingClient.make(http,config(url).copy(maxInputBytes=16),1,0,seen)
        bound <- client.query("an input beyond its bound").attempt
        first <- client.query("one").start
        _ <- entered.get
        busy <- client.query("two").attempt
        heldClient <- EmbeddingClient.guarded(http,config(url),1,0,seen,holding)
        refused <- heldClient.query("three").attempt
        _ <- IO(assertEquals(List(bound,busy,refused).map(code),List("invalid","model-busy","model-identity")))
        _ <- seen.of(1).map(assertEquals(_,Vector("ended Failed(Some(invalid))")))
        _ <- seen.of(3).map(assertEquals(_,Vector("ended Failed(Some(model-busy))")))
        _ <- seen.of(4).map(assertEquals(_,Vector("ended Failed(Some(model-identity))")))
        _ <- released.complete(())
        _ <- first.joinWithNever
        _ <- seen.of(2).map(assertEquals(_,Vector("queued","started","left",oneQuery)))
        _ <- requests.get.map(assertEquals(_,1))
      } yield () }
    } yield ()).unsafeRunSync()
  }
  test("Marks: a failure is told with the code of its retrieval error, whoever raised it, and without a code when it is no such error") {
    (for {
      seen <- marked
      _ <- server(response(reply)).use { (http,url) => for {
        client <- EmbeddingClient.make(http,config(url),1,0,seen)
        stale <- client.documents(List("one"),IO.raiseError(RetrievalError("stale-claim","controlled refusal of a grant"))).attempt
        plain <- client.documents(List("two"),IO.raiseError(new IllegalStateException("controlled failure of a grant"))).attempt
        _ <- IO { assertEquals(code(stale),"stale-claim"); assert(plain.left.exists(_.isInstanceOf[IllegalStateException])) }
        _ <- seen.of(1).map(assertEquals(_,Vector("queued","started","left","ended Failed(Some(stale-claim))")))
        _ <- seen.of(2).map(assertEquals(_,Vector("queued","started","left","ended Failed(None)")))
      } yield () }
    } yield ()).unsafeRunSync()
  }
  test("Marks: a telemetry that fails fails no call: one that gives no marks, and one whose every mark fails, raised or thrown") {
    def failing[A]: IO[A] = IO.raiseError(new IllegalStateException("controlled telemetry failure"))
    def thrown: Nothing = throw new IllegalStateException("controlled telemetry failure")
    val marksFail: EmbeddingCall => EmbeddingTelemetry = marks => new EmbeddingTelemetry { def call(purpose: EmbeddingPurpose): IO[EmbeddingCall] = IO.pure(marks) }
    val telemetries=List[(String,EmbeddingTelemetry)](
      "no marks, raised" -> new EmbeddingTelemetry { def call(purpose: EmbeddingPurpose): IO[EmbeddingCall] = failing },
      "no marks, thrown" -> new EmbeddingTelemetry { def call(purpose: EmbeddingPurpose): IO[EmbeddingCall] = thrown },
      "marks raise" -> marksFail(new EmbeddingCall { def queued: IO[Unit] = failing; def started: IO[Unit] = failing; def left: IO[Unit] = failing; def ended(end: EmbeddingCallEnd): IO[Unit] = failing }),
      "marks throw" -> marksFail(new EmbeddingCall { def queued: IO[Unit] = thrown; def started: IO[Unit] = thrown; def left: IO[Unit] = thrown; def ended(end: EmbeddingCallEnd): IO[Unit] = thrown }))
    server(response(reply)).use { (http,url) => telemetries.traverse_ { (name,telemetry) => for {
      client <- EmbeddingClient.make(http,config(url).copy(maxInputBytes=16),1,0,telemetry)
      vector <- client.query("one")
      refused <- client.query("an input beyond its bound").attempt
      _ <- IO { assertEquals(vector,List(1.0,0.0,0.0),name); assertEquals(code(refused),"invalid",name) }
    } yield () } }.unsafeRunSync()
  }
  test("Marks: the tokens of a completed call are the answer's usage.prompt_tokens where that is a whole number in digits, and none otherwise; no usage fails a call") {
    def answer(usage: String): String = s"""{"data":[{"index":0,"embedding":[1,0,0]}]$usage}"""
    val cases=List(
      ""","usage":{"prompt_tokens":17,"total_tokens":17}""" -> Some(17L),
      ""","usage":{"prompt_tokens":0}""" -> Some(0L),
      ""","usage":{"prompt_tokens":999999999999999999}""" -> Some(999999999999999999L),
      "" -> None,
      ""","usage":null""" -> None,
      ""","usage":{"total_tokens":17}""" -> None,
      ""","usage":{"prompt_tokens":17.5}""" -> None,
      ""","usage":{"prompt_tokens":17.0}""" -> None,
      ""","usage":{"prompt_tokens":1e2}""" -> None,
      ""","usage":{"prompt_tokens":-17}""" -> None,
      ""","usage":{"prompt_tokens":"17"}""" -> None,
      ""","usage":{"prompt_tokens":1000000000000000000}""" -> None,
      ""","usage":"none"""" -> None)
    cases.foreach { (usage,expected) =>
      assertEquals(EmbeddingCodec.inputTokens(io.circe.parser.parse(answer(usage)).toOption.get),expected,usage)
      (for {
        seen <- marked
        vector <- server(response(answer(usage))).use { (http,url) => EmbeddingClient.make(http,config(url),1,0,seen).flatMap(_.query("one")) }
        _ <- IO(assertEquals(vector,List(1.0,0.0,0.0),usage))
        _ <- seen.all.map(marks => assertEquals(marks.last,1->s"ended Completed(1,9,$expected)",usage))
      } yield ()).unsafeRunSync()
    }
  }
}
