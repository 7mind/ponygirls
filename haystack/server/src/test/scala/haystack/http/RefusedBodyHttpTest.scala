package haystack.http

import cats.effect.IO
import cats.effect.unsafe.{IORuntime,IORuntimeConfig,Scheduler}
import cats.syntax.all.*
import fs2.{Chunk,Stream}
import haystack.api
import ponygirls.wire.Ueba
import haystack.auth.{Auth,AuthFixtures}
import haystack.storage.{ContractSuite,MemoryStorageAdapter,TestSupport}
import java.util.concurrent.{ConcurrentLinkedQueue,CountDownLatch,Executors,Semaphore,TimeUnit}
import java.util.concurrent.atomic.{AtomicBoolean,AtomicLong}
import org.http4s.{Header,Method,Request,Status,Uri}
import org.http4s.server.websocket.WebSocketBuilder2
import org.typelevel.ci.CIString
import scala.concurrent.{Await,ExecutionContext}
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*
import scala.util.Try

/** Blackbox-GoodCommunication through the production routes: what the server reads of a request body that it refuses
  * as too large, and what it answers. A body is a stream the case builds, which says how much of it was read and
  * whether it was read to its end; there is no socket here (the transport suite has the cases on real connections).
  * The limit and the bound are stated as the contract has them, not taken from the code. On the in-memory storage
  * only: what is read of a body does not depend on the store. */
class RefusedBodyHttpTest extends ContractSuite {
  import AuthFixtures.*
  /** The most a request body may have. */
  private val Limit=3*1024*1024
  /** The most the server reads of a body it refuses, before it answers. */
  private val Bound=4L*Limit
  private val PieceBytes=64*1024
  private val Piece=Chunk.array(Array.fill[Byte](PieceBytes)(' '))
  private val Key="refused:absent"
  /** `bytes` spaces in pieces: not a UEBA request. */
  private def spaces(bytes:Long):Stream[IO,Byte]=Stream.chunk(Piece).repeat.take(bytes)
  /** UEBA has no trailing whitespace. Use a valid DTO with a key beyond the domain limit: an invalid-id
    * answer proves it made it all the way through decoding and dispatch. */
  private def fullGet:Stream[IO,Byte]={
    def encoded(n:Int)=Ueba.encode(api.GetRequest.codecUeba,api.GetRequest(Key+"x"*n,None))
    val request=encoded(Limit-encoded(Limit).length+Limit)
    assertEquals(request.length,Limit)
    Stream.chunk(Chunk.array(request))
  }
  /** What the server read of one body. */
  private final class Reading {
    val bytes=new AtomicLong
    val toItsEnd=new AtomicBoolean
    def of(body:Stream[IO,Byte]):Stream[IO,Byte]=body.chunks.evalTap(chunk=>IO(bytes.addAndGet(chunk.size.toLong)).void).unchunks++Stream.exec(IO(toItsEnd.set(true)))
  }
  private val NoLength=Option.empty[Long]
  /** A route that reads a body, and what a request to it presents. */
  private final case class Route(path:String,presented:Vector[(String,String)])
  /** A route that admits an identity before it reads its body: as alice's configured bearer. */
  private val Get=Route("/api/v1/get",Vector("Authorization"->("Bearer "+AliceToken)))
  /** The legacy login reads its body before any identity is admitted: no credential, an allowed origin. */
  private val Login=Route("/api/v1/login",Vector("Origin"->Secure))
  /** `POST` to `route` with `body`: the status and the failure's code of the answer, which must come within the
    * deadline of a case that holds nothing back, and what was read of the body. */
  private def answered(route:Route,body:Stream[IO,Byte],declared:Option[Long],headers:(String,String)*):((Status,String),(Long,Boolean))=directory { dir=>
    val auth=Auth.load(config(dir));val reading=new Reading
    run(MemoryStorageAdapter.store.use { store=>for{
      server<-ServerUnderTest.start(store,auth,imperative)
      ws<-WebSocketBuilder2[IO]
      all=Vector("Host"->"ts.test:8445","Accept"->Ueba.MediaType,"Content-Type"->Ueba.MediaType)++route.presented++declared.map(length=>"Content-Length"->length.toString)++headers
      request=all.foldLeft(Request[IO](Method.POST,Uri.unsafeFromString(route.path)).withBodyStream(reading.of(body)))((request,header)=>request.putHeaders(Header.Raw(CIString(header._1),header._2)))
      response<-server.http.routes(ws).orNotFound(request).timeout(5.seconds)
      bytes<-response.body.compile.to(Array)
    }yield (response.status->Ueba.decode(api.Failure.codecUeba,bytes).fold(throw _,identity).code,reading.bytes.get->reading.toItsEnd.get)})
  }
  private val TooLarge=Status.PayloadTooLarge->"too-large"
  private val InvalidId=Status.BadRequest->"invalid-id"

  Vector(Limit+1L,Bound).foreach { declared=>
    test(s"a body declared beyond the limit and within the bound is read to its end and dropped, then refused as too-large: $declared bytes") {
      assertEquals(answered(Get,spaces(declared),Some(declared)),(TooLarge,(declared,true)))
    }
  }
  test("a body declared beyond the bound is refused at once: nothing of it is read, and the answer does not wait for it") {
    assertEquals(answered(Get,spaces(PieceBytes.toLong)++Stream.never[IO],Some(Bound+1)),(TooLarge,(0L,false)))
  }
  Vector("100-continue","100-Continue").foreach { expectation=>
    test(s"a request that expects 100 Continue and declares a length beyond the limit is refused at once, its body unread: Expect: $expectation") {
      assertEquals(answered(Get,Stream.never[IO],Some(Limit+1L),"Expect"->expectation),(TooLarge,(0L,false)))
    }
  }
  test("the expectation of 100 Continue changes nothing else: a declared body within the limit is read and answered, and a body without a declared length that passes the limit is read to its end") {
    assertEquals(answered(Get,fullGet,Some(Limit.toLong),"Expect"->"100-continue"),(InvalidId,(Limit.toLong,true)))
    assertEquals(answered(Get,spaces(Limit+1L),NoLength,"Expect"->"100-continue"),(TooLarge,(Limit+1L,true)))
  }
  Vector(Limit+1L,Bound).foreach { length=>
    test(s"a body without a declared length that passes the limit is read to its end and dropped, then refused as too-large: $length bytes") {
      assertEquals(answered(Get,spaces(length),NoLength),(TooLarge,(length,true)))
    }
  }
  // The handler takes the bound and one byte of the body. That byte comes in a piece which the stream below the
  // handler had already read: the stream's read-ahead, which the bound does not count. No piece after it is read.
  test("of a body without a declared length that goes on beyond the bound the handler takes the bound and one byte, in the one piece that the stream had read ahead, and refuses it") {
    val (answer,(read,toItsEnd))=answered(Get,Stream.chunk(Piece).repeat,NoLength)
    assertEquals((answer,toItsEnd),(TooLarge,false))
    assert(read>Bound && read<=Bound+PieceBytes,s"$read bytes were read")
  }
  test("a body of exactly the limit is read and parsed as before, with and without a declared length") {
    val get=Ueba.encode(api.GetRequest.codecUeba,api.GetRequest(Key,None))
    for(declared<-Vector(true,false)) {
      assertEquals(answered(Get,fullGet,Option.when(declared)(Limit.toLong)),(InvalidId,(Limit.toLong,true)))
      assertEquals(answered(Get,Stream.chunk(Chunk.array(get)),Option.when(declared)(get.length.toLong)),(Status.NotFound->"not-found",(get.length.toLong,true)))
    }
  }
  test("a refused body whose reading fails is refused as too-large all the same; a body within the limit whose reading fails is answered as before") {
    def failing(bytes:Long):Stream[IO,Byte]=spaces(bytes)++Stream.raiseError[IO](new java.io.IOException("synthetic: the sender is gone"))
    assertEquals(answered(Get,failing(PieceBytes.toLong),Some(Limit+1L))._1,TooLarge)
    assertEquals(answered(Get,failing(Limit.toLong+PieceBytes),NoLength)._1,TooLarge)
    assertEquals(answered(Get,failing(PieceBytes.toLong),NoLength)._1,Status.ServiceUnavailable->"unavailable")
  }
  // The reading and dropping of a refused body is for a sender whose identity was admitted. The legacy login reads
  // its body before any: there a refusal leaves the body unread, as it did before the bound existed.
  test("a login, which no identity precedes, with a declared length beyond the limit is refused at once: nothing of its body is read, and the answer does not wait for it") {
    assertEquals(answered(Login,Stream.never[IO],Some(Limit+1L)),(TooLarge,(0L,false)))
  }
  test("of a login's body without a declared length the server reads on only until the limit is passed, in the one piece that the stream had read ahead, and refuses it") {
    val (answer,(read,toItsEnd))=answered(Login,Stream.chunk(Piece).repeat,NoLength)
    assertEquals((answer,toItsEnd),(TooLarge,false))
    assert(read>Limit && read<=Limit+PieceBytes,s"$read bytes were read")
  }
  test("a login's body within the limit is read to its end and answered as before") {
    val login=Ueba.encode(api.LoginRequest.codecUeba,api.LoginRequest(AliceToken))
    assertEquals(answered(Login,Stream.chunk(Chunk.array(login)),Some(login.length.toLong)),(Status.Unauthorized->"unauthorized",(login.length.toLong,true)))
  }
  /** An effect runtime whose timers fire only when a case fires them, with the delay each was set for: time stands
    * for a request that runs on it. (The account plane's suite has a scheduler of this kind, private to its package,
    * which does not keep the delays.) */
  private final class HeldTimers extends Scheduler {
    private val pending=new ConcurrentLinkedQueue[(FiniteDuration,Runnable)]
    /** A permit for each timer that was set: a case waits for one. */
    val set=new Semaphore(0)
    def sleep(delay:FiniteDuration,task:Runnable):Runnable={
      val timer=delay->task
      pending.add(timer)
      set.release()
      ()=>{ pending.remove(timer);() }
    }
    def nowMillis():Long=0L
    def monotonicNanos():Long=0L
    /** The delays of the timers that are set and neither fired nor cancelled. */
    def delays:Vector[FiniteDuration]=pending.asScala.toVector.map(_._1)
    /** Fires every timer that is set, as if its delay had passed. */
    def fire():Unit=Iterator.continually(pending.poll()).takeWhile(_!=null).foreach(_._2.run())
    private val compute=Executors.newFixedThreadPool(2)
    private val blocking=Executors.newCachedThreadPool()
    val runtime:IORuntime=IORuntime(ExecutionContext.fromExecutor(compute),ExecutionContext.fromExecutor(blocking),this,()=>{ compute.shutdown();blocking.shutdown() },IORuntimeConfig())
  }
  /** The time a request body may take, as the contract has it. */
  private val BodyTime=30.seconds
  /** Long enough for an answer that did not wait for the body's time to show itself. */
  private val NoAnswerYet=250.millis
  // (what stalls, the bytes of the body before it stalls, its declared length, the answer when the body's time is over)
  Vector(
    ("a body without a declared length that passed the limit and is being dropped",Limit.toLong+PieceBytes,NoLength,TooLarge),
    ("a body declared beyond the limit that is being dropped",PieceBytes.toLong,Some(Limit+1L),TooLarge),
    ("a body within the limit",PieceBytes.toLong,NoLength,Status.ServiceUnavailable->"unavailable")).foreach { (what,sent,declared,expected)=>
    test(s"a body that stalls is answered when its time of 30 seconds is over and not before, a refused one as too-large: $what") { directory { dir=>
      val auth=Auth.load(config(dir));val timers=new HeldTimers;val stalled=new CountDownLatch(1)
      try run(MemoryStorageAdapter.store.use { store=>for{
        server<-ServerUnderTest.start(store,auth,imperative)
        ws<-WebSocketBuilder2[IO]
        all=Vector("Host"->"ts.test:8445","Accept"->Ueba.MediaType,"Content-Type"->Ueba.MediaType)++Get.presented++declared.map(length=>"Content-Length"->length.toString)
        request=all.foldLeft(Request[IO](Method.POST,Uri.unsafeFromString(Get.path)).withBodyStream(spaces(sent)++Stream.exec(IO(stalled.countDown()))++Stream.never[IO]))((request,header)=>request.putHeaders(Header.Raw(CIString(header._1),header._2)))
        // The request alone runs where time stands.
        answer<-IO(server.http.routes(ws).orNotFound(request).flatMap(response=>response.body.compile.to(Array).map(bytes=>
          response.status->Ueba.decode(api.Failure.codecUeba,bytes).fold(throw _,identity).code)).unsafeToFuture()(using timers.runtime))
        _<-IO.blocking(assert(stalled.await(5,TimeUnit.SECONDS),"the body did not come to its stall"))
        // The body's time runs beside its reading: its timer may be set after the body has come to its stall.
        _<-IO.blocking(assert(timers.set.tryAcquire(5,TimeUnit.SECONDS),"no timer was set"))
        _=assertEquals(timers.delays,Vector(BodyTime),"the one timer of the request is the body's")
        early<-IO.blocking(Try(Await.ready(answer,NoAnswerYet)))
        _=assert(early.isFailure,"answered before the body's time was over")
        _<-IO(timers.fire())
        answered<-IO.fromFuture(IO.pure(answer)).timeout(5.seconds)
      }yield assertEquals(answered,expected)}) finally timers.runtime.shutdown()
    }}
  }
  test("a put whose body is refused writes nothing, with and without a declared length") { directory { dir=>
    val auth=Auth.load(config(dir))
    val put=Ueba.encode(api.PutRequest.codecUeba,api.PutRequest("refused:written",api.DocumentPayload(TestSupport.doc("refused")),0,java.util.UUID.fromString(TestSupport.requestId())))
    run(MemoryStorageAdapter.store.use { store=>for{
      server<-ServerUnderTest.start(store,auth,imperative)
      ws<-WebSocketBuilder2[IO]
      statuses<-Vector(Some(Limit+1L),NoLength).traverse { declared=>
        val all=Vector("Host"->"ts.test:8445","Authorization"->("Bearer "+AliceToken),"Accept"->Ueba.MediaType,"Content-Type"->Ueba.MediaType)++declared.map(length=>"Content-Length"->length.toString)
        val request=all.foldLeft(Request[IO](Method.POST,Uri.unsafeFromString("/api/v1/put")).withBodyStream(Stream.chunk(Chunk.array(put))++spaces(Limit+1L-put.length)))((request,header)=>request.putHeaders(Header.Raw(CIString(header._1),header._2)))
        server.http.routes(ws).orNotFound(request).timeout(5.seconds).map(_.status)
      }
      written<-store.recordedWrites
    }yield assertEquals((statuses,written),(Vector(Status.PayloadTooLarge,Status.PayloadTooLarge),0L))})
  }}
}
