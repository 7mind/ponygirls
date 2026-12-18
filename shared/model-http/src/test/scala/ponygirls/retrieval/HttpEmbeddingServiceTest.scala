package ponygirls.retrieval

import cats.effect.{Deferred,IO,Ref,Resource}
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import org.http4s.*
import org.http4s.client.Client
import org.http4s.ember.server.EmberServerBuilder
import org.typelevel.ci.CIString
import com.comcast.ip4s.*
import io.circe.Json
import java.nio.file.{Files,Path}
import java.time.Instant
import scala.concurrent.duration.*

/** The embedding service over HTTP against an in-process server: what it asks, what it accepts and refuses, and what
  * a binding makes of what its service reports. The cases that exercise the watch give it a short interval through
  * the constructor; `the production watch interval and manifest deadline` holds the values they replace. */
class HttpEmbeddingServiceTest extends munit.FunSuite {
  override val munitTimeout = 60.seconds
  private val emptyCredential=Files.createTempFile("controlled-manifest-empty-credential",".txt")
  override def afterAll(): Unit = { Files.deleteIfExists(emptyCredential); () }

  private val ManifestPath="/identity/manifest"
  private val OperationPath="/v1/embeddings"
  /** A watch interval that no case lives to see: what a binding learns under it, it learns without the interval. */
  private val beyondTheCase=1.hour
  private val shortInterval=20.millis
  private val manifestDeadline=2.seconds
  private val maxResponseBytes=65536
  private val stamp=CIString(EmbeddingService.SpaceHeader)
  private val vector="""{"data":[{"index":0,"embedding":[1,0,0]}]}"""

  private def manifest(revision: String): EmbeddingManifest = EmbeddingManifest(EmbeddingSpace("controlled",revision,3,false,"query:","doc:","cosine"),
    Some(ManifestDetails("Controlled","a"*64,"controlled-runtime 1","float32","mean",512,3,List(3,2))))
  private val bound=manifest("immutable-v1")
  private val other=manifest("immutable-v2")
  private val third=manifest("immutable-v3")

  private def ok(text: String): IO[Response[IO]] = IO.pure(Response[IO](Status.Ok).withEntity(text))
  private def reports(manifest: EmbeddingManifest): IO[Response[IO]] = ok(manifest.json.noSpaces)
  private def status(status: Status): IO[Response[IO]] = IO.pure(Response[IO](status).withEntity("secret fixture provider body"))
  /** An embedding answer that carries one stamp header for each of `stamps`, in their order. */
  private def stamped(body: String,stamps: String*): IO[Response[IO]] =
    IO.pure(Response[IO](Status.Ok).withEntity(body).transformHeaders(headers => Headers(headers.headers++stamps.map(Header.Raw(stamp,_)))))

  private final case class Seen(method: Method,uri: Uri,headers: Headers,body: String,at: Long)
  /** An in-process embedding service: what it answers is set while it runs, and what it was asked is kept. */
  private final class Served(base: String,manifestAnswer: Ref[IO,IO[Response[IO]]],embeddingAnswer: Ref[IO,IO[Response[IO]]],seen: Ref[IO,List[Seen]]) {
    val operationUrl=s"$base$OperationPath?fixed=true"
    val manifestUrl=s"$base$ManifestPath?of=embeddings"
    def manifest(answer: IO[Response[IO]]): IO[Unit] = manifestAnswer.set(answer)
    def embedding(answer: IO[Response[IO]]): IO[Unit] = embeddingAnswer.set(answer)
    def all: IO[List[Seen]] = seen.get
    def manifests: IO[List[Seen]] = all.map(_.filter(_.uri.path.renderString==ManifestPath))
    def embeddings: IO[List[Seen]] = all.map(_.filter(_.uri.path.renderString==OperationPath))
    /** Passes when the service was asked for its manifest `more` times from now on: every question but the last of
      * them was answered and taken in by then. */
    def questions(more: Int): IO[Unit] = manifests.map(_.size).flatMap(before => eventually(s"$more more questions")(manifests.map(_.size>=before+more)))
  }
  private def served: Resource[IO,Served] = for {
    manifestAnswer <- Resource.eval(Ref.of[IO,IO[Response[IO]]](status(Status.NotFound)))
    embeddingAnswer <- Resource.eval(Ref.of[IO,IO[Response[IO]]](status(Status.NotFound)))
    seen <- Resource.eval(Ref.of[IO,List[Seen]](Nil))
    app = HttpApp[IO] { request => request.as[String].flatMap { body =>
      seen.update(_:+Seen(request.method,request.uri,request.headers,body,System.nanoTime())) *> (request.uri.path.renderString match {
        case ManifestPath => manifestAnswer.get.flatten
        case OperationPath => embeddingAnswer.get.flatten
        case _ => status(Status.NotFound)
      })
    } }
    server <- EmberServerBuilder.default[IO].withHost(Host.fromString("127.0.0.1").get).withPort(Port.fromInt(0).get).withHttpApp(app).build
  } yield new Served(s"http://127.0.0.1:${server.address.getPort}",manifestAnswer,embeddingAnswer,seen)

  /** The sink of a service's events, and a clock whose every reading is a second after the one before: the time of a
    * state tells which reading made it. */
  private final class Told(events: Ref[IO,List[ManifestEvent]],readings: Ref[IO,Long]) {
    val sink: ManifestEvent => IO[Unit] = event => events.update(_:+event)
    val clock: IO[Instant] = readings.getAndUpdate(_+1).map(Instant.ofEpochSecond)
    def all: IO[List[ManifestEvent]] = events.get
    /** What the sink was told once it was told `count` events. A binding's state changes before its event is told:
      * a case that has seen a state waits here for the event of the transition that made it. */
    def reached(count: Int): IO[List[ManifestEvent]] = eventually(s"the sink was told $count events")(events.get.map(_.size>=count)) *> events.get
  }
  private def reading(n: Long): Instant = Instant.ofEpochSecond(n)
  private def transport(server: Served,credential: Path): EmbeddingTransport = EmbeddingTransport(server.operationUrl,credential.toString,3.seconds,maxResponseBytes,16,16384,262144)
  private def scenarioWith[A](watch: FiniteDuration,deadline: FiniteDuration,credential: Path)(test: (Served,Told,EmbeddingService) => IO[A]): A = (for {
    server <- served
    told <- Resource.eval((Ref.of[IO,List[ManifestEvent]](Nil),Ref.of[IO,Long](0L)).mapN(new Told(_,_)))
    service <- HttpEmbeddingService.reported(transport(server,credential),server.manifestUrl,watch,deadline,told.sink,told.clock)
  } yield (server,told,service)).use(test.tupled).unsafeRunSync()
  private def scenario[A](watch: FiniteDuration)(test: (Served,Told,EmbeddingService) => IO[A]): A = scenarioWith(watch,manifestDeadline,emptyCredential)(test)

  private def eventually(what: String)(holds: IO[Boolean]): IO[Unit] = {
    def poll: IO[Unit] = holds.flatMap(reached => if(reached) IO.unit else IO.sleep(2.millis) *> poll)
    poll.timeoutTo(20.seconds,IO.raiseError(new AssertionError(s"not reached: $what")))
  }
  private def failure(result: Either[Throwable,Any]): RetrievalError = result match {
    case Left(error: RetrievalError) => error
    case result => fail(s"no retrieval error: $result")
  }
  private def recording(calls: Ref[IO,List[String]]): EmbeddingTelemetry = new EmbeddingTelemetry {
    def call(purpose: EmbeddingPurpose): IO[EmbeddingCall] = IO.pure(new EmbeddingCall {
      def queued: IO[Unit] = calls.update(_:+"queued")
      def started: IO[Unit] = calls.update(_:+"started")
      def left: IO[Unit] = calls.update(_:+"left")
      def ended(end: EmbeddingCallEnd): IO[Unit] = calls.update(_:+s"ended-$end")
    })
  }
  private def isVerified(state: IdentityState): Boolean = state match { case _: IdentityState.Verified => true; case _ => false }
  private def isUnverified(state: IdentityState): Boolean = state match { case _: IdentityState.Unverified => true; case _ => false }
  private def reportsOf(state: IdentityState): Option[EmbeddingManifest] = state match { case IdentityState.Changed(reported,_) => Some(reported); case _ => None }

  test("Reported: current is the manifest the service publishes, asked by a GET of the manifest URL") {
    scenario(beyondTheCase) { (server,_,service) => for {
      _ <- server.manifest(reports(bound))
      answered <- service.current
      asked <- server.all
    } yield {
      assertEquals(answered,bound)
      assertEquals(service.source,ManifestSource.Reported)
      assertEquals(asked.map(seen => (seen.method,seen.uri.path.renderString,seen.uri.query.params.get("of"),seen.body)),List((Method.GET,ManifestPath,Some("embeddings"),"")))
    } }
  }
  test("Reported: the credential of the embedding operation goes with the question as Bearer, and no header for an empty credential") {
    val credential=Files.createTempFile("controlled-manifest-credential",".txt")
    try scenarioWith(beyondTheCase,manifestDeadline,credential) { (server,_,service) => for {
      _ <- server.manifest(reports(bound))
      _ <- IO.blocking(Files.writeString(credential,"fixture-bearer-secret\n"))
      _ <- service.current
      _ <- IO.blocking(Files.writeString(credential,""))
      _ <- service.current
      asked <- server.manifests
    } yield assertEquals(asked.map(_.headers.get(CIString("Authorization")).map(_.head.value)),List(Some("Bearer fixture-bearer-secret"),None)) }
    finally Files.delete(credential)
  }
  private val marked=EmbeddingManifest(bound.space.copy(model="secret fixture model"),bound.details)
  private def member(name: String,value: Json): String = marked.json.mapObject(_.add(name,value)).noSpaces
  private def padded(bytes: Int): String = { val document=bound.json.noSpaces; document+" "*(bytes-document.length) }
  List(
    ("a manifest without details",ok(marked.copy(details=None).json.noSpaces),"model-identity"),
    ("a manifest whose details are null",ok(member("details",Json.Null)),"model-identity"),
    ("a manifest of another format",ok(member("format",Json.fromString("embedding-manifest-v2"))),"model-identity"),
    ("a manifest with a member beyond its format",ok(member("secret",Json.fromString("fixture"))),"model-identity"),
    ("a manifest outside its bounds",ok(member("dimensions",Json.fromInt(1))),"model-identity"),
    ("an answer that is no JSON",ok("secret fixture provider body"),"model-identity"),
    ("an answer that is no UTF-8",IO.pure(Response[IO](Status.Ok).withEntity(Array[Byte](0xc3.toByte,0x28.toByte))),"model-identity"),
    ("an answer beyond the bound of a manifest",ok(padded(EmbeddingManifest.MaxBytes+1)),"model-response-bound"),
    ("HTTP 500",status(Status.InternalServerError),"model-http"),
    ("HTTP 401",status(Status.Unauthorized),"model-http")
  ).foreach { (name,answer,code) => test(s"Reported: current refuses $name with $code and tells nothing of the answer") {
    scenario(beyondTheCase) { (server,_,service) => for {
      _ <- server.manifest(answer)
      result <- service.current.attempt
      asked <- server.all
    } yield {
      val error=failure(result)
      assertEquals(error.code,code)
      assert(!error.toString.contains("secret") && !error.toString.contains("fixture"),error.toString)
      assertEquals(error.getCause,null)
      assertEquals(asked.size,1)
    } }
  } }
  test("Reported: a manifest of exactly the bound of its bytes is accepted") {
    scenario(beyondTheCase) { (server,_,service) => for {
      _ <- server.manifest(ok(padded(EmbeddingManifest.MaxBytes)))
      answered <- service.current
    } yield assertEquals(answered,bound) }
  }
  List(Status.MovedPermanently,Status.Found,Status.TemporaryRedirect).foreach { redirect => test(s"Reported: a redirect of the manifest (${redirect.code}) is never followed: model-http, and its target is not asked") {
    scenario(beyondTheCase) { (server,_,service) => for {
      _ <- server.manifest(IO.pure(Response[IO](redirect).putHeaders(Header.Raw(CIString("Location"),server.manifestUrl.replace(ManifestPath,"/elsewhere")))))
      result <- service.current.attempt
      asked <- server.all
    } yield {
      assertEquals(failure(result).code,"model-http")
      assertEquals(asked.map(_.uri.path.renderString),List(ManifestPath))
    } }
  } }
  test("Reported: a service whose port is closed is model-transport, without its address") {
    val closed=EmbeddingTransport("http://127.0.0.1:1/v1/embeddings?token=controlled-secret",emptyCredential.toString,3.seconds,65536,16,16384,262144)
    val result=HttpEmbeddingService.reported(closed,"http://127.0.0.1:1/identity/manifest",beyondTheCase,manifestDeadline,_ => IO.unit,IO.realTimeInstant).use(_.current.attempt).unsafeRunSync()
    val error=failure(result)
    assertEquals(error.code,"model-transport")
    assertEquals(error.getMessage,"model transport failed")
    assertEquals(error.getCause,null)
  }
  test("Reported: an answer slower than the manifest deadline is model-timeout, after the deadline and not before") {
    val deadline=300.millis
    scenarioWith(beyondTheCase,deadline,emptyCredential) { (server,_,service) => for {
      _ <- server.manifest(IO.sleep(deadline*4) *> reports(bound))
      timed <- service.current.attempt.timed
    } yield {
      assertEquals(failure(timed._2).code,"model-timeout")
      assert(timed._1>=deadline,timed._1)
    } }
  }
  test("Reported: the manifest URL is of the operation's scheme, host and port, else config; nothing is asked at construction") {
    served.use { server =>
      val port=Uri.unsafeFromString(server.operationUrl).port.get
      def constructed(operationUrl: String,manifestUrl: String,watch: FiniteDuration,deadline: FiniteDuration): IO[Either[Throwable,Unit]] =
        HttpEmbeddingService.reported(transport(server,emptyCredential).copy(operationUrl=operationUrl),manifestUrl,watch,deadline,_ => IO.unit,IO.realTimeInstant).use(_ => IO.unit).attempt
      val refused=List(
        "another host"->s"http://localhost:$port$ManifestPath",
        "another port"->s"http://127.0.0.1:${port+1}$ManifestPath",
        "the scheme's port in place of the operation's"->s"http://127.0.0.1$ManifestPath",
        "another scheme"->s"https://127.0.0.1:$port$ManifestPath",
        "no full URL"->ManifestPath,
        "a user"->s"http://user:secret@127.0.0.1:$port$ManifestPath",
        "a fragment"->s"http://127.0.0.1:$port$ManifestPath#fragment"
      ).traverse_ { (name,url) => constructed(server.operationUrl,url,beyondTheCase,manifestDeadline).map(result => assertEquals(failure(result).code,"config",name)) }
      val accepted=List(
        server.operationUrl->server.manifestUrl,
        "http://models.test/v1/embeddings"->"http://models.test:80/identity/manifest",
        "https://models.test:443/v1/embeddings"->"https://MODELS.test/identity/manifest"
      ).traverse_ { (operationUrl,manifestUrl) => constructed(operationUrl,manifestUrl,beyondTheCase,manifestDeadline).map(result => assertEquals(result,Right(()),manifestUrl)) }
      val timings=List(Duration.Zero->manifestDeadline,-1.second->manifestDeadline,beyondTheCase->Duration.Zero,beyondTheCase-> -1.second).traverse_ { (watch,deadline) =>
        constructed(server.operationUrl,server.manifestUrl,watch,deadline).map(result => assertEquals(failure(result).code,"config",s"$watch $deadline"))
      }
      refused *> accepted *> timings *> server.all.map(asked => assertEquals(asked,Nil))
    }.unsafeRunSync()
  }
  test("Reported: a transport outside its own bounds is config at construction, before anything is bound or asked") {
    served.use { server =>
      val valid=transport(server,emptyCredential)
      List(valid.copy(credentialFile=""),valid.copy(deadline=Duration.Zero),valid.copy(deadline=1.day+1.second),valid.copy(maxResponseBytes=0),valid.copy(maxBatch=0),
        valid.copy(maxBatch=1025),valid.copy(maxInputBytes=0),valid.copy(maxRequestBytes=0)).traverse { outside =>
        HttpEmbeddingService.reported(outside,server.manifestUrl,shortInterval,manifestDeadline,_ => IO.unit,IO.realTimeInstant).use(_ => IO.unit).attempt
      }.flatMap(constructed => server.all.map { asked =>
        constructed.foreach(result => assertEquals(failure(result).code,"config"))
        assertEquals(asked,Nil)
      })
    }.unsafeRunSync()
  }

  test("Bound: a client sends the manifest's prefixes, model and dimensions to the operation URL and accepts the stamped answer") {
    List(false,true).foreach { send =>
      val served=EmbeddingManifest(EmbeddingSpace("controlled-model","immutable-v1",3,send,"find:","keep:","cosine"),bound.details)
      scenario(beyondTheCase) { (server,_,service) => service.bind(served,true).use { binding => for {
        client <- binding.client(1,0,EmbeddingTelemetry.noop)
        _ <- server.embedding(stamped("""{"data":[{"index":1,"embedding":[0,1,0]},{"index":0,"embedding":[1,0,0]}]}""",served.id))
        documents <- client.documents(List("first","second"))
        _ <- server.embedding(stamped(vector,served.id))
        query <- client.query("third")
        sent <- server.all
      } yield {
        assertEquals(documents,List(List(1.0,0.0,0.0),List(0.0,1.0,0.0)))
        assertEquals(query,List(1.0,0.0,0.0))
        assertEquals(sent.map(seen => (seen.method,seen.uri.path.renderString,seen.uri.query.params.get("fixed"))),List.fill(2)((Method.POST,OperationPath,Some("true"))))
        val payloads=sent.map(seen => io.circe.parser.parse(seen.body).toOption.get.hcursor)
        assertEquals(payloads.map(_.get[List[String]]("input").toOption),List(Some(List("keep:first","keep:second")),Some(List("find:third"))))
        assertEquals(payloads.map(_.get[String]("model").toOption),List.fill(2)(Some("controlled-model")))
        assertEquals(payloads.map(_.get[Int]("dimensions").toOption),List.fill(2)(if(send) Some(3) else None))
        assertEquals(binding.manifest,served)
        assertEquals(binding.source,ManifestSource.Reported)
      } } }
    }
  }
  test("Bound: a stamped answer of other dimensions than the manifest's is refused") {
    scenario(beyondTheCase) { (server,_,service) => service.bind(bound,true).use { binding => for {
      client <- binding.client(1,0,EmbeddingTelemetry.noop)
      _ <- server.embedding(stamped("""{"data":[{"index":0,"embedding":[1,0]}]}""",bound.id))
      result <- client.query("fixture").attempt
    } yield assertEquals(failure(result).code,"model-output") } }
  }
  List[(String,List[String])](
    "without the stamp"->Nil,
    "with another stamp"->List(other.id),
    "with the stamp twice"->List(bound.id,bound.id),
    "with the stamp beside another"->List(bound.id,other.id),
    "with the stamp among other text"->List(s"${bound.id}, ${bound.id}"),
    "with the stamp in capital letters"->List(bound.id.toUpperCase)
  ).foreach { (name,stamps) => test(s"Bound: an answer $name is refused model-identity, gives no vector, and the watch asks at once") {
    scenario(beyondTheCase) { (server,_,service) => for {
      _ <- server.manifest(reports(bound))
      _ <- service.bind(bound,true).use { binding => for {
        client <- binding.client(1,0,EmbeddingTelemetry.noop)
        _ <- server.embedding(stamped(vector,stamps*))
        query <- client.query("fixture").attempt
        documents <- client.documents(List("fixture")).attempt
        _ <- eventually("the watch has asked and was answered")(binding.state.map(_!=IdentityState.Verified(reading(0))))
        state <- binding.state
        sent <- server.embeddings
        _ <- server.embedding(stamped(vector,bound.id))
        accepted <- client.query("fixture")
      } yield {
        List(query,documents).foreach { result =>
          val error=failure(result)
          assertEquals(error.code,"model-identity")
          assert(!error.toString.contains(other.id) && !error.toString.contains(bound.id),error.toString)
        }
        assertEquals(sent.size,2)
        assert(isVerified(state),state)
        assertEquals(accepted,List(1.0,0.0,0.0))
      } }
    } yield () }
  } }
  test("Bound: after an answer with another stamp the binding is Changed without the watch interval, and holds: no request, no admission") {
    scenario(beyondTheCase) { (server,told,service) => for {
      _ <- server.manifest(reports(bound)) *> server.embedding(stamped(vector,bound.id))
      _ <- service.bind(bound,true).use { binding => for {
        calls <- Ref.of[IO,List[String]](Nil)
        admitted <- Ref.of[IO,Boolean](false)
        client <- binding.client(1,1,recording(calls))
        initial <- binding.state
        _ <- client.query("fixture")
        _ <- server.manifest(reports(other)) *> server.embedding(stamped(vector,other.id))
        refused <- client.query("fixture").attempt
        _ <- eventually("the binding is Changed")(binding.state.map(reportsOf(_).nonEmpty))
        changed <- binding.state
        reached <- calls.get
        heldDocuments <- client.documents(List("fixture"),admitted.set(true)).attempt
        heldQuery <- client.query("fixture").attempt
        ran <- admitted.get
        held <- calls.get
        invalidWhileHeld <- client.documents(Nil).attempt
        sent <- server.embeddings
        questions <- server.manifests
        events <- told.reached(1)
      } yield {
        assertEquals(failure(invalidWhileHeld).code,"model-identity")
        assertEquals(initial,IdentityState.Verified(reading(0)))
        assertEquals(failure(refused).code,"model-identity")
        assertEquals(changed,IdentityState.Changed(other,reading(1)))
        assertEquals(questions.size,1)
        List(heldDocuments,heldQuery).foreach(result => assertEquals(failure(result).code,"model-identity"))
        assertEquals(sent.size,2)
        assert(!ran)
        // Neither held call waited or got a slot: each is told its end alone, with the code its caller is told.
        assertEquals(held,reached++List.fill(2)("ended-Failed(Some(model-identity))"))
        assertEquals(events,List(ManifestEvent.Changed(bound.id,other)))
      } }
    } yield () }
  }
  test("Bound: a call that waits for its slot while the binding becomes Changed is not sent and not admitted") {
    scenario(shortInterval) { (server,_,service) => for {
      release <- Deferred[IO,Unit]
      _ <- server.manifest(reports(bound)) *> server.embedding(release.get *> stamped(vector,bound.id))
      _ <- service.bind(bound,true).use { binding => for {
        calls <- Ref.of[IO,List[String]](Nil)
        admitted <- Ref.of[IO,Boolean](false)
        client <- binding.client(1,1,recording(calls))
        running <- client.query("fixture").start
        _ <- eventually("the first call is with the service")(server.embeddings.map(_.size==1))
        waiting <- client.documents(List("fixture"),admitted.set(true)).attempt.start
        _ <- eventually("the second call waits")(calls.get.map(_.count(_=="queued")==2))
        _ <- server.manifest(reports(other))
        _ <- eventually("the binding is Changed")(binding.state.map(reportsOf(_).nonEmpty))
        _ <- release.complete(())
        answered <- running.joinWithNever
        held <- waiting.joinWithNever
        ran <- admitted.get
        sent <- server.embeddings
      } yield {
        assertEquals(answered,List(1.0,0.0,0.0))
        assertEquals(failure(held).code,"model-identity")
        assert(!ran)
        assertEquals(sent.size,1)
      } }
    } yield () }
  }
  test("Bound: a call admitted before the binding became Changed may reach the service once; its answer is refused model-identity by its stamp and gives no vector") {
    scenario(shortInterval) { (server,_,service) => for {
      entered <- Deferred[IO,Unit]
      release <- Deferred[IO,Unit]
      _ <- server.manifest(reports(bound)) *> server.embedding(stamped(vector,bound.id))
      _ <- service.bind(bound,true).use { binding => for {
        client <- binding.client(1,0,EmbeddingTelemetry.noop)
        admitted <- client.documents(List("fixture"),entered.complete(()) *> release.get).attempt.start
        _ <- eventually("the call is in its admission")(entered.tryGet.map(_.nonEmpty))
        unsent <- server.embeddings
        _ <- server.manifest(reports(other)) *> server.embedding(stamped(vector,other.id))
        _ <- eventually("the binding is Changed")(binding.state.map(reportsOf(_).nonEmpty))
        _ <- release.complete(())
        result <- admitted.joinWithNever
        sent <- server.embeddings
      } yield {
        assertEquals(unsent,Nil)
        assertEquals(failure(result).code,"model-identity")
        assert(sent.size<=1,sent.size)
      } }
    } yield () }
  }
  /** Bodies that a client refuses for themselves, with the code of that refusal. */
  private val unreadable=List(
    ("no JSON","no vectors","model-json"),
    ("beyond the bound of an answer",vector+" "*(maxResponseBytes+1-vector.length),"model-response-bound"))
  for {
    (body,text,own) <- unreadable
    (stamping,stamps,code) <- List(("without the stamp",Nil,"model-identity"),("with another stamp",List(other.id),"model-identity"),("with the bound stamp",List(bound.id),own))
  } test(s"Bound: an answer $stamping whose body is $body fails $code: the stamp decides first") {
    scenario(beyondTheCase) { (server,_,service) => for {
      _ <- server.manifest(reports(bound)) *> server.embedding(stamped(text,stamps*))
      result <- service.bind(bound,true).use(_.client(1,0,EmbeddingTelemetry.noop).flatMap(_.query("fixture").attempt))
    } yield assertEquals(failure(result).code,code) }
  }
  test("Bound: when the service reports the bound manifest again the binding is Verified and its calls succeed") {
    scenario(shortInterval) { (server,told,service) => for {
      _ <- server.manifest(reports(other)) *> server.embedding(stamped(vector,bound.id))
      _ <- service.bind(bound,true).use { binding => for {
        client <- binding.client(1,0,EmbeddingTelemetry.noop)
        _ <- eventually("the binding is Changed")(binding.state.map(reportsOf(_).nonEmpty))
        held <- client.query("fixture").attempt
        unsent <- server.embeddings
        _ <- server.manifest(reports(bound))
        _ <- eventually("the binding is Verified")(binding.state.map(isVerified))
        answered <- client.query("fixture")
        sent <- server.embeddings
        events <- told.reached(2)
      } yield {
        assertEquals(failure(held).code,"model-identity")
        assertEquals(unsent,Nil)
        assertEquals(answered,List(1.0,0.0,0.0))
        assertEquals(sent.size,1)
        assertEquals(events,List(ManifestEvent.Changed(bound.id,other),ManifestEvent.Restored(bound.id)))
      } }
    } yield () }
  }
  test("Bound: a service that cannot be asked leaves the saved manifest bound and Unverified; its calls reach the service, and it is Verified when the service answers") {
    val saved=EmbeddingManifest(bound.space,None)
    scenario(shortInterval) { (server,told,service) => for {
      _ <- server.manifest(status(Status.ServiceUnavailable)) *> server.embedding(stamped(vector,bound.id))
      _ <- service.bind(saved,false).use { binding => for {
        client <- binding.client(1,0,EmbeddingTelemetry.noop)
        initial <- binding.state
        _ <- server.questions(3)
        unasked <- binding.state
        answered <- client.query("fixture")
        _ <- server.embedding(stamped(vector,other.id))
        refused <- client.query("fixture").attempt
        _ <- server.embedding(stamped(vector,bound.id))
        unverified <- told.all
        _ <- server.manifest(reports(bound))
        _ <- eventually("the binding is Verified")(binding.state.map(isVerified))
        again <- client.query("fixture")
        sent <- server.embeddings
        events <- told.reached(1)
      } yield {
        assertEquals(initial,IdentityState.Unverified(reading(0)))
        assertEquals(unasked,initial)
        assertEquals(answered,List(1.0,0.0,0.0))
        assertEquals(failure(refused).code,"model-identity")
        assertEquals(unverified,Nil)
        assertEquals(again,List(1.0,0.0,0.0))
        assertEquals(sent.size,3)
        assertEquals(events,List(ManifestEvent.Restored(bound.id)))
        assertEquals(binding.manifest,saved)
      } }
    } yield () }
  }
  test("Bound: a manifest outside its bounds is not bound (model-identity) and nothing is asked; admission limits that no client can have are config") {
    scenario(shortInterval) { (server,_,service) => for {
      _ <- server.manifest(reports(bound))
      unbound <- List(bound.space.copy(revision=""),bound.space.copy(queryPrefix="q"*(EmbeddingManifest.MaxPrefixLength+1)),bound.space.copy(dimensions=1))
        .traverse(space => service.bind(EmbeddingManifest(space,bound.details),true).use(_ => IO.unit).attempt)
      _ <- IO.sleep(shortInterval*5)
      asked <- server.all
      limits <- service.bind(bound,true).use(_.client(0,0,EmbeddingTelemetry.noop).attempt)
    } yield {
      unbound.foreach(result => assertEquals(failure(result).code,"model-identity"))
      assertEquals(asked,Nil)
      assertEquals(failure(limits).code,"config")
    } }
  }

  /** A caller that makes the embedding request itself, as the contract of [[EmbeddingGuard]] says: `before` when its
    * call begins and again immediately before the request, after its own `admission`; `answer` as the check of the
    * answer's headers. What it gives is the answer's text; `decoded` counts the answers it was given. */
  private def ownRequest(http: Client[IO],server: Served,guard: EmbeddingGuard,admission: IO[Unit],decoded: Ref[IO,Int]): IO[String] =
    guard.before *> admission *> guard.before *>
      JsonHttp.postCheckedF(http,server.operationUrl,"",3.seconds,maxResponseBytes,Json.obj("input"->Json.arr(Json.fromString("fixture"))))(guard.answer)(json => decoded.update(_+1).as(json.noSpaces))
  test("Guard: a caller that makes its request itself gets its value for a stamped answer, model-identity and nothing of an answer without the bound stamp, wakes the watch by it, and is held while the binding is Changed") {
    scenario(beyondTheCase) { (server,told,service) => JsonHttp.client(5.seconds).use { http => for {
      _ <- server.manifest(reports(bound)) *> server.embedding(stamped(vector,bound.id))
      _ <- service.bind(bound,true).use { binding => for {
        decoded <- Ref.of[IO,Int](0)
        own = ownRequest(http,server,binding.guard,IO.unit,decoded)
        accepted <- own
        handed <- decoded.get
        _ <- server.embedding(stamped(vector))
        unstamped <- own.attempt
        _ <- eventually("the watch has asked and was answered")(binding.state.map(_!=IdentityState.Verified(reading(0))))
        confirmed <- binding.state
        _ <- server.manifest(reports(other)) *> server.embedding(stamped(vector,other.id))
        stampedOtherwise <- own.attempt
        _ <- eventually("the binding is Changed")(binding.state.map(reportsOf(_).nonEmpty))
        changed <- binding.state
        sent <- server.embeddings
        questions <- server.manifests
        held <- own.attempt
        unsent <- server.embeddings
        refused <- decoded.get
        events <- told.reached(1)
      } yield {
        assertEquals(accepted,io.circe.parser.parse(vector).toOption.get.noSpaces)
        assertEquals(handed,1)
        List(unstamped,stampedOtherwise,held).foreach(result => assertEquals(failure(result).code,"model-identity"))
        assertEquals(confirmed,IdentityState.Verified(reading(1)))
        assertEquals(changed,IdentityState.Changed(other,reading(2)))
        assertEquals(questions.size,2)
        assertEquals(sent.size,3)
        assertEquals(unsent.size,3)
        assertEquals(refused,1)
        assertEquals(events,List(ManifestEvent.Changed(bound.id,other)))
      } }
    } yield () } }
  }
  test("Guard: a caller whose own admission ends after the binding became Changed is held at its second question: no request") {
    scenario(shortInterval) { (server,_,service) => JsonHttp.client(5.seconds).use { http => for {
      _ <- server.manifest(reports(bound)) *> server.embedding(stamped(vector,bound.id))
      _ <- service.bind(bound,true).use { binding => for {
        decoded <- Ref.of[IO,Int](0)
        entered <- Deferred[IO,Unit]
        release <- Deferred[IO,Unit]
        waiting <- ownRequest(http,server,binding.guard,entered.complete(()) *> release.get,decoded).attempt.start
        _ <- eventually("the caller is in its own admission")(entered.tryGet.map(_.nonEmpty))
        _ <- server.manifest(reports(other))
        _ <- eventually("the binding is Changed")(binding.state.map(reportsOf(_).nonEmpty))
        _ <- release.complete(())
        held <- waiting.joinWithNever
        sent <- server.embeddings
      } yield {
        assertEquals(failure(held).code,"model-identity")
        assertEquals(sent,Nil)
      } }
    } yield () } }
  }
  test("Guard: a declared binding's guard is EmbeddingGuard.none: an unstamped answer passes and nothing is asked") {
    served.use { server => (HttpEmbeddingService.declared(transport(server,emptyCredential).endpoint(bound.space)),JsonHttp.client(5.seconds)).tupled.use { (service,http) => for {
      _ <- server.manifest(reports(other)) *> server.embedding(stamped(vector))
      decoded <- Ref.of[IO,Int](0)
      current <- service.current
      result <- service.bind(current,true).use(binding => ownRequest(http,server,binding.guard,IO.unit,decoded).map(_->binding.guard))
      asked <- server.all
    } yield {
      assertEquals(result._1,io.circe.parser.parse(vector).toOption.get.noSpaces)
      assert(result._2 eq EmbeddingGuard.none)
      assertEquals(asked.map(seen => (seen.method,seen.uri.path.renderString)),List((Method.POST,OperationPath)))
    } } }.unsafeRunSync()
  }
  test("JsonHttp.postCheckedF: the accepted value is postF's: a callback that outlasts the deadline is not interrupted, and its value is the call's") {
    val deadline=100.millis
    (for {
      accepted <- Ref.of[IO,Boolean](false)
      released <- Ref.of[IO,Boolean](false)
      checked <- Ref.of[IO,Boolean](false)
      http = Client[IO](_ => Resource.make(IO.pure(Response[IO](Status.Ok).withEntity("{}")))(_ => released.set(true)))
      result <- JsonHttp.postCheckedF(http,"http://127.0.0.1/fixture","",deadline,1024,Json.obj())(_ => checked.set(true))(_ => IO.sleep(deadline*3) *> accepted.set(true).as("candidate")).attempt
      state <- (checked.get,accepted.get,released.get).tupled
    } yield {
      assertEquals(result,Right("candidate"))
      assertEquals(state,(true,true,true))
    }).unsafeRunSync()
  }

  test("Watch: events are told once for each transition, with the ids of the bound and the reported manifest, and none while nothing changes") {
    scenario(shortInterval) { (server,told,service) => for {
      _ <- server.manifest(reports(bound))
      _ <- service.bind(bound,true).use { binding =>
        def expect(events: ManifestEvent*): IO[Unit] = told.all.map(all => assertEquals(all,events.toList))
        /** The state once `reached` holds, and again after questions that change nothing: both must be one state. */
        def settled(what: String)(reached: IdentityState => Boolean): IO[IdentityState] = for {
          _ <- eventually(what)(binding.state.map(reached))
          state <- binding.state
          _ <- server.questions(3)
          later <- binding.state
          _ <- IO(assertEquals(later,state,what))
        } yield state
        val unverifiedByStatus=ManifestEvent.Unverified(bound.id,"model-http")
        val unverifiedByAnswer=ManifestEvent.Unverified(bound.id,"model-identity")
        val changed=ManifestEvent.Changed(bound.id,other)
        val changedAgain=ManifestEvent.Changed(bound.id,third)
        val restored=ManifestEvent.Restored(bound.id)
        for {
          _ <- server.questions(3)
          verified <- binding.state
          _ <- IO(assert(isVerified(verified) && verified!=IdentityState.Verified(reading(0)),verified))
          _ <- expect()
          _ <- server.manifest(status(Status.InternalServerError))
          _ <- settled("Unverified by a status")(isUnverified)
          _ <- expect(unverifiedByStatus)
          _ <- server.manifest(reports(bound))
          _ <- eventually("Verified again")(binding.state.map(isVerified)) *> server.questions(3)
          _ <- expect(unverifiedByStatus,restored)
          _ <- server.manifest(ok("no manifest"))
          _ <- settled("Unverified by an answer that is no manifest")(isUnverified)
          _ <- expect(unverifiedByStatus,restored,unverifiedByAnswer)
          _ <- server.manifest(reports(other))
          held <- settled("Changed")(reportsOf(_).contains(other))
          _ <- expect(unverifiedByStatus,restored,unverifiedByAnswer,changed)
          _ <- server.manifest(status(Status.InternalServerError)) *> server.questions(3)
          unasked <- binding.state
          _ <- IO(assertEquals(unasked,held))
          _ <- expect(unverifiedByStatus,restored,unverifiedByAnswer,changed)
          _ <- server.manifest(reports(third))
          heldAgain <- settled("Changed to a third manifest")(reportsOf(_).contains(third))
          _ <- IO(assert(heldAgain!=held))
          _ <- expect(unverifiedByStatus,restored,unverifiedByAnswer,changed,changedAgain)
          _ <- server.manifest(reports(bound))
          _ <- eventually("Verified at the end")(binding.state.map(isVerified)) *> server.questions(3)
          _ <- expect(unverifiedByStatus,restored,unverifiedByAnswer,changed,changedAgain,restored)
        } yield ()
      }
    } yield () }
  }
  test("Watch: a sink that fails loses its event, and the binding goes on learning") {
    (for {
      server <- served
      told <- Resource.eval(Ref.of[IO,List[ManifestEvent]](Nil))
      service <- HttpEmbeddingService.reported(transport(server,emptyCredential),server.manifestUrl,shortInterval,manifestDeadline,
        event => told.update(_:+event) *> IO.raiseError(new RuntimeException("controlled sink failure")),IO.realTimeInstant)
    } yield (server,told,service)).use { (server,told,service) => for {
      _ <- server.manifest(reports(other))
      _ <- service.bind(bound,true).use { binding =>
        // The state is Verified before the sink is told of it: released in between, the binding tells nothing of it.
        eventually("the binding is Changed")(binding.state.map(reportsOf(_).nonEmpty)) *> server.manifest(reports(bound)) *>
          eventually("the binding is Verified")(binding.state.map(isVerified)) *> eventually("the sink was told twice")(told.get.map(_.size>=2))
      }
      events <- told.get
    } yield assertEquals(events,List(ManifestEvent.Changed(bound.id,other),ManifestEvent.Restored(bound.id))) }.unsafeRunSync()
  }
  test("Watch: a binding asks its service after the watch interval and not before") {
    val interval=300.millis
    scenario(interval) { (server,_,service) => for {
      _ <- server.manifest(reports(bound))
      begun <- IO(System.nanoTime())
      asked <- service.bind(bound,true).use(_ => eventually("two questions")(server.manifests.map(_.size>=2)) *> server.manifests)
    } yield {
      assert(asked(0).at-begun>=interval.toNanos,asked(0).at-begun)
      assert(asked(1).at-asked(0).at>=interval.toNanos,asked(1).at-asked(0).at)
    } }
  }
  test("Watch: nothing is asked once the binding's resource is released") {
    val interval=200.millis
    scenario(interval) { (server,_,service) => for {
      _ <- server.manifest(reports(bound))
      _ <- service.bind(bound,true).use(binding => eventually("a question was answered")(binding.state.map(_!=IdentityState.Verified(reading(0)))))
      released <- server.manifests
      _ <- IO.sleep(interval*5)
      later <- server.manifests
    } yield {
      assert(released.nonEmpty)
      assertEquals(later.size,released.size)
    } }
  }
  test("Watch: the production watch interval and manifest deadline") {
    assertEquals(HttpEmbeddingService.WatchInterval,30.seconds)
    assertEquals(HttpEmbeddingService.ManifestDeadline,10.seconds)
  }

  test("Declared: the manifest of the configured space without details; no manifest is ever asked for; an answer needs no stamp") {
    served.use { server =>
      val endpoint=transport(server,emptyCredential).endpoint(bound.space)
      HttpEmbeddingService.declared(endpoint).use { service => for {
        _ <- server.manifest(reports(other))
        current <- service.current
        _ <- List(current->true,bound->false).traverse_ { (manifest,verified) => service.bind(manifest,verified).use { binding => for {
          client <- binding.client(1,0,EmbeddingTelemetry.noop)
          before <- binding.state
          _ <- server.embedding(stamped(vector))
          unstamped <- client.query("fixture")
          _ <- server.embedding(stamped(vector,other.id))
          stampedOtherwise <- client.documents(List("fixture"))
          after <- binding.state
        } yield {
          assertEquals(before,IdentityState.Declared)
          assertEquals(after,IdentityState.Declared)
          assertEquals(unstamped,List(1.0,0.0,0.0))
          assertEquals(stampedOtherwise,List(List(1.0,0.0,0.0)))
          assertEquals(binding.manifest,manifest)
          assertEquals(binding.source,ManifestSource.Declared)
        } } }
        another <- service.bind(other,true).use(_ => IO.unit).attempt
        invalid <- service.bind(EmbeddingManifest(bound.space,bound.details.map(_.copy(weights="unverified"))),true).use(_ => IO.unit).attempt
        asked <- server.all
      } yield {
        assertEquals(current,EmbeddingManifest(bound.space,None))
        assertEquals(service.source,ManifestSource.Declared)
        assertEquals(failure(another).code,"model-identity")
        assertEquals(failure(invalid).code,"model-identity")
        assertEquals(asked.map(seen => (seen.method,seen.uri.path.renderString)),List.fill(4)((Method.POST,OperationPath)))
        val payloads=asked.map(seen => io.circe.parser.parse(seen.body).toOption.get.hcursor.get[List[String]]("input").toOption)
        assertEquals(payloads,List.fill(2)(List(Some(List("query:fixture")),Some(List("doc:fixture")))).flatten)
      } }
    }.unsafeRunSync()
  }
  test("Declared: an invalid endpoint is config, and a space outside a manifest's bounds model-identity, at construction") {
    val endpoint=EmbeddingTransport("http://127.0.0.1:1/v1/embeddings",emptyCredential.toString,3.seconds,65536,16,16384,262144).endpoint(bound.space)
    def constructed(endpoint: EmbeddingEndpoint): Either[Throwable,Unit] = HttpEmbeddingService.declared(endpoint).use(_ => IO.unit).attempt.unsafeRunSync()
    assertEquals(constructed(endpoint),Right(()))
    List(endpoint.copy(revision=""),endpoint.copy(operationUrl="relative"),endpoint.copy(maxBatch=0)).foreach(invalid => assertEquals(failure(constructed(invalid)).code,"config"))
    assertEquals(failure(constructed(endpoint.copy(documentPrefix="d"*(EmbeddingManifest.MaxPrefixLength+1)))).code,"model-identity")
  }
}
