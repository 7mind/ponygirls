package chronicle

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import io.circe.Json
import java.time.Instant
import java.util.concurrent.ConcurrentLinkedQueue
import org.http4s.{Headers,HttpApp,Response,Status}
import org.http4s.client.Client
import org.typelevel.ci.CIString
import ponygirls.retrieval.{EmbeddingGuard,EmbeddingService,IdentityState,RetrievalError}
import scala.jdk.CollectionConverters.*

/** Chronicle's embedding request and the guard of its embedding identity: where `ModelHttp.postGuarded` asks the guard,
  * what a refusal leaves undone, and what the embedder is wired with. No database; the service is an in-process app. */
final class EmbeddingGuardRequestTest extends munit.FunSuite {
  private val config=Fixtures.config()
  private val context=ModelCallContext("a",ModelWorkload.IndexEmbedding)
  private val refusal=RetrievalError("model-identity","synthetic refusal of the guard")
  /** One call of `postGuarded` against a service that answers `body` with the stamp `stamp`; `refuse` names the guard's
    * question that fails (the n-th `before`, or `answer`). What happened, in order, and how the call ended: a failure
    * as its code, its detail and whether it is the hold's type (`EmbeddingHeld`). */
  private def call(body: String,refuse: String): (List[String],Either[(String,String,Boolean),Json]) = {
    val events=new ConcurrentLinkedQueue[String]()
    def event(name: String): IO[Unit] = IO { events.add(name); () }
    val app: HttpApp[IO]=cats.data.Kleisli(_ => event("request").as(Response[IO](Status.Ok).withEntity(body).putHeaders(org.http4s.Header.Raw(CIString(EmbeddingService.SpaceHeader),"stamp"))))
    val asked=new java.util.concurrent.atomic.AtomicInteger(0)
    val guard=new EmbeddingGuard {
      def before: IO[Unit] = IO(asked.incrementAndGet()).flatMap(n => event(s"before-$n") *> IO.raiseWhen(refuse==s"before-$n")(refusal))
      def answer(headers: Headers): IO[Unit] = event("answer:"+headers.headers.filter(_.name==CIString(EmbeddingService.SpaceHeader)).map(_.value).mkString(",")) *> IO.raiseWhen(refuse=="answer")(refusal)
    }
    val http=ModelFixtures.http(Client.fromHttpApp(app),config)
    val result=http.postGuarded(ModelFixtures.unmarked,context,"http://127.0.0.1:1/embedding",config.embedding.credentialFile,1,65536,Json.obj(),event("dispatch"),guard) { json => events.add("decode"); json }
      .attempt.unsafeRunSync().left.map { case error @ DomainError(code,detail) => (code,detail,error.isInstanceOf[EmbeddingHeld]) }
    (events.asScala.toList,result)
  }
  test("the guard is asked when the call begins and again before the dispatch check, and is given the answer's headers before the body is decoded") {
    assertEquals(call("""{"data":[]}""","nothing"),(List("before-1","before-2","dispatch","request","answer:stamp","decode"),Right(Json.obj("data"->Json.arr()))))
  }
  test("a refusal when the call begins, or when it has its turn, sends nothing and does not run the dispatch check; it leaves as the hold, with the guard's code and detail") {
    assertEquals(call("{}","before-1"),(List("before-1"),Left(("model-identity","synthetic refusal of the guard",true))))
    assertEquals(call("{}","before-2"),(List("before-1","before-2"),Left(("model-identity","synthetic refusal of the guard",true))))
  }
  test("a refused answer gives nothing of its body, whatever the body holds: the failure is the guard's, and it is no hold") {
    List("""{"data":[]}""","no JSON"," "*70000).foreach { body =>
      assertEquals(call(body,"answer"),(List("before-1","before-2","dispatch","request","answer:stamp"),Left(("model-identity","synthetic refusal of the guard",false))),body.take(12))
    }
    // The body's own failures are what they were when the guard accepts the answer.
    assertEquals(call("no JSON","nothing")._1,List("before-1","before-2","dispatch","request","answer:stamp"))
  }
  test("the annotation's path asks no guard: postDecoded is as before") {
    val app: HttpApp[IO]=cats.data.Kleisli(_ => IO.pure(Response[IO](Status.Ok).withEntity("""{"choices":[]}""")))
    val http=ModelFixtures.http(Client.fromHttpApp(app),config)
    assertEquals(http.post(ModelFixtures.unmarked,ModelCallContext("a",ModelWorkload.IndexAnnotation),"http://127.0.0.1:1/chat",config.annotation.credentialFile,1,65536,Json.obj()).unsafeRunSync(),Json.obj("choices"->Json.arr()))
  }
  test("the embedder is wired with the identity of its configuration's embedding space, and is on hold exactly while its service reports another manifest") {
    val http=ModelFixtures.http(Client.fromHttpApp(HttpApp.notFound[IO]),config)
    val other=config.copy(embedding=config.embedding.copy(revision="another-space"))
    assertEquals(intercept[DomainError](new OpenAIEmbedder(http,config,ModelFixtures.declared(other))).code,"internal")
    def bound(state: IdentityState): OpenAIEmbedder = new OpenAIEmbedder(http,config,new EmbeddingIdentity(EmbeddingResolution.declared(config,None),EmbeddingGuard.none,IO.pure(state),_ => ()))
    val now=Instant.parse("2026-12-05T00:00:00Z")
    assertEquals(List(IdentityState.Declared,IdentityState.Verified(now),IdentityState.Unverified(now),IdentityState.Changed(IdentityCases.manifest(other),now)).map(state => bound(state).onHold.unsafeRunSync()),
      List(false,false,false,true))
    assertEquals(ModelFixtures.embedder(http,config).onHold.unsafeRunSync(),false)
  }
}
