package haystack.http

import cats.effect.IO
import cats.syntax.all.*
import fs2.{Chunk,Stream}
import haystack.api
import haystack.auth.{Auth,AuthFixtures}
import haystack.storage.{ContractSuite,MemoryStorageAdapter,TestSupport}
import java.util.concurrent.atomic.{AtomicBoolean,AtomicLong}
import org.http4s.{Header,Method,Request,Status,Uri}
import org.http4s.server.websocket.WebSocketBuilder2
import org.typelevel.ci.CIString
import scala.concurrent.duration.*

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
  /** `bytes` spaces in pieces: nothing a JSON parser would accept as a request. */
  private def spaces(bytes:Long):Stream[IO,Byte]=Stream.chunk(Piece).repeat.take(bytes)
  /** A request of `get` for an item that does not exist, with spaces after it up to `bytes`. */
  private def paddedGet(bytes:Int):Stream[IO,Byte]={
    val request=Wire.encode(api.GetRequest.codecJson,api.GetRequest(Key,None)).noSpaces.getBytes(java.nio.charset.StandardCharsets.UTF_8)
    Stream.chunk(Chunk.array(request))++spaces(bytes.toLong-request.length)
  }
  /** What the server read of one body. */
  private final class Reading {
    val bytes=new AtomicLong
    val toItsEnd=new AtomicBoolean
    def of(body:Stream[IO,Byte]):Stream[IO,Byte]=body.chunks.evalTap(chunk=>IO(bytes.addAndGet(chunk.size.toLong)).void).unchunks++Stream.exec(IO(toItsEnd.set(true)))
  }
  private val NoLength=Option.empty[Long]
  /** `POST /api/v1/get` with `body`, as alice's configured bearer: the status and the failure's code of the answer,
    * which must come within the deadline of a case that holds nothing back, and what was read of the body. */
  private def answered(body:Stream[IO,Byte],declared:Option[Long],headers:(String,String)*):((Status,String),(Long,Boolean))=directory { dir=>
    val auth=Auth.load(config(dir));val reading=new Reading
    run(MemoryStorageAdapter.store.use { store=>for{
      server<-ServerUnderTest.start(store,auth,imperative)
      ws<-WebSocketBuilder2[IO]
      all=Vector("Host"->"ts.test:8445","Authorization"->("Bearer "+AliceToken),"Content-Type"->"application/json")++declared.map(length=>"Content-Length"->length.toString)++headers
      request=all.foldLeft(Request[IO](Method.POST,Uri.unsafeFromString("/api/v1/get")).withBodyStream(reading.of(body)))((request,header)=>request.putHeaders(Header.Raw(CIString(header._1),header._2)))
      response<-server.http.routes(ws).orNotFound(request).timeout(5.seconds)
      text<-response.as[String]
    }yield (response.status->Wire.decode(api.Failure.codecJson,Wire.parse(text.getBytes(java.nio.charset.StandardCharsets.UTF_8))).code,reading.bytes.get->reading.toItsEnd.get)})
  }
  private val TooLarge=Status.PayloadTooLarge->"too-large"
  private val NotFound=Status.NotFound->"not-found"

  Vector(Limit+1L,Bound).foreach { declared=>
    test(s"a body declared beyond the limit and within the bound is read to its end and dropped, then refused as too-large: $declared bytes") {
      assertEquals(answered(spaces(declared),Some(declared)),(TooLarge,(declared,true)))
    }
  }
  test("a body declared beyond the bound is refused at once: nothing of it is read, and the answer does not wait for it") {
    assertEquals(answered(spaces(PieceBytes.toLong)++Stream.never[IO],Some(Bound+1)),(TooLarge,(0L,false)))
  }
  Vector("100-continue","100-Continue").foreach { expectation=>
    test(s"a request that expects 100 Continue and declares a length beyond the limit is refused at once, its body unread: Expect: $expectation") {
      assertEquals(answered(Stream.never[IO],Some(Limit+1L),"Expect"->expectation),(TooLarge,(0L,false)))
    }
  }
  test("the expectation of 100 Continue changes nothing else: a declared body within the limit is read and answered, and a body without a declared length that passes the limit is read to its end") {
    assertEquals(answered(paddedGet(Limit),Some(Limit.toLong),"Expect"->"100-continue"),(NotFound,(Limit.toLong,true)))
    assertEquals(answered(spaces(Limit+1L),NoLength,"Expect"->"100-continue"),(TooLarge,(Limit+1L,true)))
  }
  Vector(Limit+1L,Bound).foreach { length=>
    test(s"a body without a declared length that passes the limit is read to its end and dropped, then refused as too-large: $length bytes") {
      assertEquals(answered(spaces(length),NoLength),(TooLarge,(length,true)))
    }
  }
  // The handler takes the bound and one byte of the body. That byte comes in a piece which the stream below the
  // handler had already read: the stream's read-ahead, which the bound does not count. No piece after it is read.
  test("of a body without a declared length that goes on beyond the bound the handler takes the bound and one byte, in the one piece that the stream had read ahead, and refuses it") {
    val (answer,(read,toItsEnd))=answered(Stream.chunk(Piece).repeat,NoLength)
    assertEquals((answer,toItsEnd),(TooLarge,false))
    assert(read>Bound && read<=Bound+PieceBytes,s"$read bytes were read")
  }
  test("a body of exactly the limit is read and parsed as before, with and without a declared length") {
    assertEquals(answered(paddedGet(Limit),Some(Limit.toLong)),(NotFound,(Limit.toLong,true)))
    assertEquals(answered(paddedGet(Limit),NoLength),(NotFound,(Limit.toLong,true)))
  }
  test("a refused body whose reading fails is refused as too-large all the same; a body within the limit whose reading fails is answered as before") {
    def failing(bytes:Long):Stream[IO,Byte]=spaces(bytes)++Stream.raiseError[IO](new java.io.IOException("synthetic: the sender is gone"))
    assertEquals(answered(failing(PieceBytes.toLong),Some(Limit+1L))._1,TooLarge)
    assertEquals(answered(failing(Limit.toLong+PieceBytes),NoLength)._1,TooLarge)
    assertEquals(answered(failing(PieceBytes.toLong),NoLength)._1,Status.ServiceUnavailable->"unavailable")
  }
  test("a put whose body is refused writes nothing, with and without a declared length") { directory { dir=>
    val auth=Auth.load(config(dir))
    val put=Wire.encode(api.PutRequest.codecJson,api.PutRequest("refused:written",api.DocumentPayload(TestSupport.doc("refused")),0,java.util.UUID.fromString(TestSupport.requestId()))).noSpaces.getBytes(java.nio.charset.StandardCharsets.UTF_8)
    run(MemoryStorageAdapter.store.use { store=>for{
      server<-ServerUnderTest.start(store,auth,imperative)
      ws<-WebSocketBuilder2[IO]
      statuses<-Vector(Some(Limit+1L),NoLength).traverse { declared=>
        val all=Vector("Host"->"ts.test:8445","Authorization"->("Bearer "+AliceToken),"Content-Type"->"application/json")++declared.map(length=>"Content-Length"->length.toString)
        val request=all.foldLeft(Request[IO](Method.POST,Uri.unsafeFromString("/api/v1/put")).withBodyStream(Stream.chunk(Chunk.array(put))++spaces(Limit+1L-put.length)))((request,header)=>request.putHeaders(Header.Raw(CIString(header._1),header._2)))
        server.http.routes(ws).orNotFound(request).timeout(5.seconds).map(_.status)
      }
      written<-store.recordedWrites
    }yield assertEquals((statuses,written),(Vector(Status.PayloadTooLarge,Status.PayloadTooLarge),0L))})
  }}
}
