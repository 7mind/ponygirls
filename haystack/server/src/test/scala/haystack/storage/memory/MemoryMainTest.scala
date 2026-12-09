package haystack.storage.memory

import haystack.{ControlledEmbedding,api}
import haystack.auth.{AuthFixtures,MainFixtures}
import haystack.http.Wire
import haystack.storage.TestSupport
import io.circe.Json
import java.net.URI
import java.net.http.{HttpClient,HttpRequest,HttpResponse}
import java.time.Duration as JavaDuration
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
      val port=Using.resource(new java.net.ServerSocket(0,1,java.net.InetAddress.getByName(Loopback)))(_.getLocalPort)
      val embedding=Json.obj("operationUrl"->Json.fromString(service.operationUrl),"credentialFile"->Json.fromString(write(dir,"embedding.credential","")),
        "deadlineMs"->Json.fromInt(5000),"maxResponseBytes"->Json.fromInt(1048576),"maxBatch"->Json.fromInt(16),"maxInputBytes"->Json.fromInt(8192),"maxRequestBytes"->Json.fromInt(1048576),
        "model"->Json.fromString(space.model),"revision"->Json.fromString(space.revision),"dimensions"->Json.fromInt(space.dimensions),"sendDimensions"->Json.fromBoolean(space.sendDimensions),
        "queryPrefix"->Json.fromString(space.queryPrefix),"documentPrefix"->Json.fromString(space.documentPrefix),"normalization"->Json.fromString(space.normalization))
      val members=Vector("storage"->Json.fromString("memory"),"listenPort"->Json.fromInt(port),"auth/allowedHosts"->Json.arr(Json.fromString(Loopback)),
        "auth/allowedOrigins"->Json.arr(Json.fromString(s"http://$Loopback:$port")),"auth/insecureHttpOrigins"->Json.arr(),"auth/cookieSecure"->Json.False,"retrieval/embedding"->embedding)
      val path=file(dir,members.foldLeft(valid(dir).mapObject(_.remove("database"))) { case (json,(key,value))=>set(json,key,value) }).toString
      assertEquals(child(dir,Vector.empty,ExitBound,"check-config",path),(0,Nil,""))
      val server=start(dir,Vector.empty,"serve",path)
      def eventually[A](probe: => Option[A]):A={
        val deadline=System.nanoTime()+ReadyBound.toNanos
        var result=probe
        while(server.alive && result.isEmpty && System.nanoTime()<deadline){Thread.sleep(50);result=probe}
        result.getOrElse(fail(server.errors.mkString(" | ")))
      }
      val client=HttpClient.newBuilder().connectTimeout(JavaDuration.ofSeconds(5)).build()
      def post(route:String,json:Json):Json={
        val request=HttpRequest.newBuilder(URI.create(s"http://$Loopback:$port/api/v1/$route")).timeout(JavaDuration.ofSeconds(30))
          .header("Content-Type","application/json").header("Authorization","Bearer "+AliceToken).POST(HttpRequest.BodyPublishers.ofString(json.noSpaces)).build()
        val response=client.send(request,HttpResponse.BodyHandlers.ofString())
        assertEquals(response.statusCode,200,response.body())
        io.circe.parser.parse(response.body()).fold(throw _,identity)
      }
      try {
        eventually(Option.when(server.output.linesIterator.contains("haystack: ready"))(()))
        val key="p:harbour"
        val put=post("put",Wire.encode(api.PutRequest.codecJson,api.PutRequest(key,api.DocumentPayload(TestSupport.doc("harbour notes")),0,java.util.UUID.fromString(TestSupport.requestId()))))
        assertEquals(Wire.decode(api.PutResult.codecJson,put).revision,1)
        val query=Wire.encode(api.RetrieveRequest.codecJson,api.RetrieveRequest("harbour",api.RetrievalMode.Semantic,None,false,0,10))
        val hit=eventually(Wire.decode(api.RetrieveResult.codecJson,post("retrieve",query)).sources.headOption)
        assertEquals((hit.key,hit.embeddingSpace),(key,Some(manifest.id)))
        assertEquals(service.manifestQuestions,0)
        server.terminate()
        assertEquals((server.exited(ExitBound),server.errors(KnownJvmNotices++BoundListenerNotices)),(Some(0),Nil))
      } finally server.close()
    }}
  }
}
