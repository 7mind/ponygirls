package haystack.storage.memory

import haystack.{ControlledEmbedding,api}
import haystack.auth.{AuthFixtures,MainFixtures}
import haystack.http.Wire
import haystack.storage.TestSupport
import io.circe.Json
import java.net.URI
import java.net.http.{HttpClient,HttpRequest,HttpResponse}
import java.time.Duration as JavaDuration
import java.nio.file.Path
import scala.concurrent.duration.*
import scala.util.Using

final class MemoryMainTest extends munit.FunSuite {
  import AuthFixtures.*
  import MainFixtures.*
  private val ReadyBound=60.seconds
  private val ExitBound=30.seconds
  private val Loopback="127.0.0.1"

  test("memory serves without a database section, adopts a declared embedding and finds a published item semantically") {
    directory { dir=>Using.resource(new ControlledEmbedding) { service=>
      val manifest=ControlledEmbedding.manifest("revision-1",3)
      service.serve(manifest)
      val space=manifest.space
      val embedding=Json.obj("operationUrl"->Json.fromString(service.operationUrl),"credentialFile"->Json.fromString(write(dir,"embedding.credential","")),
        "deadlineMs"->Json.fromInt(5000),"maxResponseBytes"->Json.fromInt(1048576),"maxBatch"->Json.fromInt(16),"maxInputBytes"->Json.fromInt(8192),"maxRequestBytes"->Json.fromInt(1048576),
        "model"->Json.fromString(space.model),"revision"->Json.fromString(space.revision),"dimensions"->Json.fromInt(space.dimensions),"sendDimensions"->Json.fromBoolean(space.sendDimensions),
        "queryPrefix"->Json.fromString(space.queryPrefix),"documentPrefix"->Json.fromString(space.documentPrefix),"normalization"->Json.fromString(space.normalization))
      serving(dir,Some(embedding)) { server=>
        val key=server.putHarbour()
        val hit=server.eventually(server.retrieve(api.RetrievalMode.Semantic).sources.headOption)
        assertEquals((hit.key,hit.embeddingSpace),(key,Some(manifest.id)))
        assertEquals(service.manifestQuestions,0)
      }
    }}
  }

  test("memory serves lexical retrieval with neither a database nor an embedding section") {
    directory { dir=>serving(dir,None) { server=>
      val key=server.putHarbour()
      val hits=server.retrieve(api.RetrievalMode.Lexical).sources
      assertEquals(hits.map(hit=>hit.key->hit.embeddingSpace),List(key->None))
    }}
  }

  private final class Served(server:Child,port:Int) {
    def eventually[A](probe: => Option[A]):A={
      val deadline=System.nanoTime()+ReadyBound.toNanos
      var result=probe
      while(server.alive && result.isEmpty && System.nanoTime()<deadline){Thread.sleep(50);result=probe}
      result.getOrElse(fail(server.errors.mkString(" | ")))
    }
    private val client=HttpClient.newBuilder().connectTimeout(JavaDuration.ofSeconds(5)).build()
    private def post(route:String,json:Json):Json={
      val request=HttpRequest.newBuilder(URI.create(s"http://$Loopback:$port/api/v1/$route")).timeout(JavaDuration.ofSeconds(30))
        .header("Content-Type","application/json").header("Authorization","Bearer "+AliceToken).POST(HttpRequest.BodyPublishers.ofString(json.noSpaces)).build()
      val response=client.send(request,HttpResponse.BodyHandlers.ofString())
      assertEquals(response.statusCode,200,response.body())
      io.circe.parser.parse(response.body()).fold(throw _,identity)
    }
    def putHarbour():String={
      val key="p:harbour"
      val answer=post("put",Wire.encode(api.PutRequest.codecJson,api.PutRequest(key,api.DocumentPayload(TestSupport.doc("harbour notes")),0,java.util.UUID.fromString(TestSupport.requestId()))))
      assertEquals(Wire.decode(api.PutResult.codecJson,answer).revision,1)
      key
    }
    def retrieve(mode:api.RetrievalMode):api.RetrieveResult={
      val query=Wire.encode(api.RetrieveRequest.codecJson,api.RetrieveRequest("harbour",mode,None,false,0,10))
      Wire.decode(api.RetrieveResult.codecJson,post("retrieve",query))
    }
  }

  private def serving(dir:Path,embedding:Option[Json])(body:Served=>Unit):Unit={
    val port=Using.resource(new java.net.ServerSocket(0,1,java.net.InetAddress.getByName(Loopback)))(_.getLocalPort)
    val members=Vector("storage"->Json.fromString("memory"),"listenPort"->Json.fromInt(port),"auth/allowedHosts"->Json.arr(Json.fromString(Loopback)),
      "auth/allowedOrigins"->Json.arr(Json.fromString(s"http://$Loopback:$port")),"auth/insecureHttpOrigins"->Json.arr(),"auth/cookieSecure"->Json.False)
    val base=members.foldLeft(valid(dir).mapObject(_.remove("database"))) { case (json,(key,value))=>set(json,key,value) }
    val json=embedding.fold(base.hcursor.downField("retrieval").withFocus(_.mapObject(_.remove("embedding"))).top.get)(value=>set(base,"retrieval/embedding",value))
    val path=file(dir,json).toString
    assertEquals(child(dir,Vector.empty,ExitBound,"check-config",path),(0,Nil,""))
    val server=start(dir,Vector.empty,"serve",path)
    try {
      val served=new Served(server,port)
      served.eventually(Option.when(server.output.linesIterator.contains("haystack: ready"))(()))
      body(served)
      server.terminate()
      assertEquals((server.exited(ExitBound),server.errors(KnownJvmNotices++BoundListenerNotices)),(Some(0),Nil))
    } finally server.close()
  }
}
