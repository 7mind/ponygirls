package chronicle

import chronicle.api.*
import io.circe.Json
import ponygirls.wire.Ueba
import java.net.URI
import java.net.http.{HttpClient,WebSocket}
import java.util.UUID
import scala.jdk.CollectionConverters.*
import java.util.concurrent.{CompletableFuture,CompletionStage,LinkedBlockingQueue,TimeUnit}

/** A client that asks which Archive reader serves is told what `search.index` REQUESTED, by a real server booted from
  * that configuration; a client that does not ask gets today's answer, byte for byte. The expected word of each
  * selection is stated here beside the selection, never read from the server's mapping. */
final class ArchiveReaderHelpTest extends munit.FunSuite {
  import SearchSelectionCases.*
  private val legacyWord="legacy"
  private val sharedWord="shared"
  // (what the configuration states, the reader it requests): an absent key requests the default, the legacy reader.
  private val requested: List[(String,Option[Json],String)] = List(("absent",None,legacyWord),("legacy",Some(legacy),legacyWord),("shared",Some(shared),sharedWord))

  private final class Client(port: Int,origin: String,cookie: String) {
    val inbox=new LinkedBlockingQueue[Vector[Byte]]()
    val closed=new CompletableFuture[Int]()
    private val http=HttpClient.newHttpClient()
    private val listener=new UebaClient.Listener {
      def message(ws: WebSocket,value: ServerEnvelope,bytes: Array[Byte]): Unit = { inbox.offer(bytes.toVector); () }
      override def onClose(ws: WebSocket,code: Int,reason: String): CompletionStage[?] = { closed.complete(code); CompletableFuture.completedFuture(null) }
    }
    val ws: WebSocket=http.newWebSocketBuilder().header("Origin",origin).header("Cookie",s"chronicle_session=$cookie")
      .buildAsync(URI.create(s"ws://127.0.0.1:$port/api/ws"),listener).get(10,TimeUnit.SECONDS)
    def send(frame: Array[Byte]): Unit = { ws.sendBinary(java.nio.ByteBuffer.wrap(frame),true).get(10,TimeUnit.SECONDS); () }
    def receive(): Vector[Byte] = { val bytes=inbox.poll(10,TimeUnit.SECONDS); assert(bytes!=null,"missing WebSocket response"); bytes }
    def code(): Int = closed.get(10,TimeUnit.SECONDS)
    def stop(): Unit = { ws.abort(); http.close() }
  }
  private def plain(id: UUID,versions: List[String]): Array[Byte] = Ueba.encode(ClientEnvelope.codecUeba,ClientEnvelope(id,Operation.Hello(versions)))
  private def offer(id: UUID,versions: List[String],ask: Boolean): Array[Byte] =
    Ueba.encode(ArchiveHelpOffer.codecUeba,ArchiveHelpOffer(id,Operation.Hello(versions),ask))
  private def answer(id: UUID,result: Result): Vector[Byte] = Ueba.encode(ServerEnvelope.codecUeba,ServerEnvelope(id,result)).toVector
  private def failure(bytes: Vector[Byte]): (String,String) = UebaClient.server(bytes.toArray).result match {
    case Result.Error(value) => (value.code,value.message)
    case other => fail(s"expected an error, got $other")
  }

  for ((name,selection,word) <- requested) test(s"search.index $name: the Hello that asks is answered with the reader the configuration requests, the Hello that does not is unchanged") {
    val config=atFreePort(Fixtures.config())
    PostgresAdapter.database(config) { store =>
      val base=IdentityCases.json(config,IdentityCases.declared(config))
      val file=ConfigFile.parse(selection.fold(base)(selected(base,_)))
      val (login,secret)=Fixtures.signIn(new Auth(store.db,config),LoginRequest("a","synthetic"))
      IdentityCases.standby(file) { running =>
        def once[A](cookie: String=secret)(use: Client => A): A = {
          val client=new Client(running.port,config.allowedOrigin,cookie)
          try use(client) finally client.stop()
        }
        val current=List(Wire.versions.current)
        val asking=(id: UUID,versions: List[String]) => offer(id,versions,true)

        // Opt-out is explicit. Neither a missing bit nor an invalid one is a second spelling.
        once() { client =>
          val id=UUID.randomUUID()
          client.send(offer(id,current,false))
          assertEquals(client.receive(),answer(id,Result.Hello(Wire.versions,login.user)))
        }
        val missing=plain(UUID.randomUUID(),current)
        List(missing,missing :+ 2.toByte).foreach { frame => once() { client =>
          client.send(frame)
          assertEquals(failure(client.receive())._1,"protocol-error")
          assertEquals(client.code(),4400)
        }}

        // A client that asks: the same request id, versions and user, and the reader; the socket then goes on as any other.
        once() { client =>
          val id=UUID.randomUUID()
          client.send(asking(id,current))
          assertEquals(client.receive(),answer(id,Result.HelloWithArchiveReader(Wire.versions,login.user,word)))
          val next=UUID.randomUUID()
          client.send(UebaClient.frame(ClientEnvelope(next,Operation.Whoami())))
          assertEquals(client.receive(),answer(next,Result.Whoami(login.user)))
        }

        // The refusals of today, whether the Hello asks or not: a repeated Hello, a protocol version the server does not
        // speak, and a session that is not one.
        List(false,true).foreach { malformed =>
          once() { client =>
            client.send(offer(UUID.randomUUID(),current,false))
            client.receive()
            val second=if(malformed) asking(UUID.randomUUID(),current) else plain(UUID.randomUUID(),current)
            client.send(second)
            assertEquals(failure(client.receive()),("protocol-error",if(malformed) "invalid frame" else "Hello already negotiated"))
            assertEquals(client.code(),4400)
          }
        }
        List(false,true).foreach { ask =>
          once() { client =>
            client.send(offer(UUID.randomUUID(),List("2.0.0"),ask))
            assertEquals(failure(client.receive())._1,"version-mismatch")
            assertEquals(client.code(),4406)
          }
          once("not-a-session") { client =>
            client.send(offer(UUID.randomUUID(),current,ask))
            assertEquals(failure(client.receive())._1,"unauthorized")
            assertEquals(client.code(),4401)
          }
        }

        // The public versions route: the body unchanged, and the header names the reader; no other answer carries it.
        val http=HttpClient.newHttpClient()
        try {
          def call(method: String,path: String): java.net.http.HttpResponse[Array[Byte]] = http.send(
            java.net.http.HttpRequest.newBuilder(URI.create(s"http://127.0.0.1:${running.port}$path")).header("Accept",Ueba.MediaType).method(method,java.net.http.HttpRequest.BodyPublishers.noBody()).build(),
            java.net.http.HttpResponse.BodyHandlers.ofByteArray())
          val versions=call("GET","/api/versions")
          assertEquals(versions.statusCode,200)
          assertEquals(versions.body.toVector,Ueba.encode(VersionInfo.codecUeba,Wire.versions).toVector)
          assertEquals(versions.headers.allValues("X-Chronicle-Archive-Reader").asScala.toList,List(word))
          assertEquals(versions.headers.allValues("Cache-Control").asScala.toList,List("no-store"))
          List(call("POST","/api/versions"),call("GET","/api/not-a-route")).foreach { refused =>
            assert(refused.statusCode!=200,s"${refused.statusCode} is no refusal")
            assertEquals(refused.headers.allValues("X-Chronicle-Archive-Reader").size,0,s"${refused.statusCode}")
          }
        } finally http.close()
      }
    }
  }
}
