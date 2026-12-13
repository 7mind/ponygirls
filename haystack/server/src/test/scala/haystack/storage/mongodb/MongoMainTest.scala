package haystack.storage.mongodb

import cats.effect.{IO,Resource}
import haystack.{EmbeddingMain,Main,RefusedProjectionStart,api}
import haystack.auth.{AuthFixtures,MainFixtures}
import haystack.http.Wire
import haystack.retrieval.ProjectionPolicy
import haystack.storage.{HaystackStorage,TestSupport}
import io.circe.Json
import java.net.URI
import java.net.http.{HttpClient,HttpRequest,HttpResponse}
import java.time.Duration as JavaDuration
import ponygirls.auth.IndexingPolicy
import ponygirls.mongodb.TestDatabase
import ponygirls.retrieval.{EmbeddingManifest,ManifestLedger,ManifestSource}
import ponygirls.retrieval.mongodb.{MongoManifestLedger,MongoRetrieval}
import scala.concurrent.duration.*
import scala.util.Using

private[haystack] object MongoMainConfig {
  def selected(json:Json,db:TestDatabase):Json = json.mapObject(_.remove("database").add("storage",Json.fromString("mongodb"))
    .add("mongodb",Json.obj("url"->Json.fromString(db.server.uri),"database"->Json.fromString(db.name))))
}

final class MongoEmbeddingMainTest extends EmbeddingMain("mongo") {
  protected def held:Resource[IO,Held]=MongoStorageAdapter.fixture.map { (store,db,_)=>
    val ledger=new MongoManifestLedger(HaystackStorage.IndexNamespace)
    new Held {
      def selected(json:Json):Json=MongoMainConfig.selected(json,db)
      def adoptions:IO[List[(EmbeddingManifest,ManifestSource)]]=IO.blocking(store.read(ledger.history(_,ManifestLedger.MaxHistory))).map(_.map(x=>x.manifest->x.source))
      def adopt(manifest:EmbeddingManifest):IO[Unit]=ledger.units(store).unit(_.adopt(manifest,ManifestSource.Reported,java.time.Instant.now())).void
      def carryAway:IO[Unit]=IO.blocking(store.write(unit=>MongoStorage.set(unit,MongoStorage.LayoutKey,(MongoStorage.LayoutVersion+1).toString)))
      val carriedAway="unknown database migration"
      def opened:IO[List[String]]=IO.blocking(MongoRetrieval.Collections.map(_._1).filterNot(name=>name==MongoRetrieval.Layouts||name==MongoRetrieval.Manifests)
        .flatMap(name=>db.rows(name).map(doc=>name+" "+doc.getString("_id").getValue)))
      val lexicalSaid:List[String]=Nil
      val modelsViewSaid=List("haystack: "+Main.ModelsViewAbsent)
      val modelsViewUnasked=(404,"not-found")
      val readings:IO[Option[(Int,Map[String,Long])]]=IO.pure(None)
    }
  }
}

final class MongoRefusedProjectionStartTest extends RefusedProjectionStart("mongo") {
  protected def held:Resource[IO,Held]=MongoStorageAdapter.fixture.map { (store,db,_)=>
    new Held {
      def selected(json:Json):Json=MongoMainConfig.selected(json,db)
      def storage(policy:ProjectionPolicy):Resource[IO,HaystackStorage]=Resource.pure(MongoStorage(store,policy,None,IndexingPolicy.defaults, "test-target"))
      val lexicalOutput=""
    }
  }
}

final class MongoMainTest extends haystack.storage.ContractSuite {
  import AuthFixtures.*
  import MainFixtures.*
  private val ExitBound=30.seconds
  private val ReadyBound=60.seconds
  private val Loopback="127.0.0.1"

  test("check-config and serve both refuse URI pools incompatible with the store's maximum") {
    directory { dir=>
      val json=valid(dir).mapObject(_.remove("database").add("storage",Json.fromString("mongodb")).add("mongodb",Json.obj(
        "url"->Json.fromString("mongodb://127.0.0.1:27017/?replicaSet=fixture&minPoolSize=11"),"database"->Json.fromString("synthetic"))))
      val path=file(dir,json).toString
      val expected=(1,List("haystack failure stage=config code=config error=Fault message=\"invalid service configuration\""),"")
      assertEquals(child(dir,Vector.empty,ExitBound,"check-config",path),expected)
      assertEquals(child(dir,Vector.empty,ExitBound,"serve",path),expected)
    }
  }

  test("check-config, migrate and serve select MongoDB without a PostgreSQL section; an item survives a new process") {
    directory { dir=>run(MongoStorageAdapter.fixture.use { (_,db,_)=> IO.blocking {
      val port=Using.resource(new java.net.ServerSocket(0,1,java.net.InetAddress.getByName(Loopback)))(_.getLocalPort)
      val json=Vector("listenPort"->Json.fromInt(port),"auth/allowedHosts"->Json.arr(Json.fromString(Loopback)),
        "auth/allowedOrigins"->Json.arr(Json.fromString(s"http://$Loopback:$port")),"auth/insecureHttpOrigins"->Json.arr(),"auth/cookieSecure"->Json.False)
        .foldLeft(MongoMainConfig.selected(valid(dir),db)) { case (json,(path,value))=>set(json,path,value) }
      val path=file(dir,json).toString
      assertEquals(child(dir,Vector.empty,ExitBound,"check-config",path),(0,Nil,""))
      assertEquals(child(dir,Vector.empty,ExitBound,"migrate",path),(0,Nil,""))
      val client=HttpClient.newBuilder().connectTimeout(JavaDuration.ofSeconds(5)).build()
      def post(route:String,json:Json):String={
        val request=HttpRequest.newBuilder(URI.create(s"http://$Loopback:$port/api/v1/$route")).timeout(JavaDuration.ofSeconds(30))
          .header("Content-Type","application/json").header("Authorization","Bearer "+AliceToken).POST(HttpRequest.BodyPublishers.ofString(json.noSpaces)).build()
        val response=client.send(request,HttpResponse.BodyHandlers.ofString())
        assertEquals(response.statusCode,200,response.body())
        response.body()
      }
      def serving(body: => Unit):Unit={
        val process=start(dir,Vector.empty,"serve",path)
        try {
          val deadline=System.nanoTime()+ReadyBound.toNanos
          while(process.alive && !process.output.linesIterator.contains("haystack: ready") && System.nanoTime()<deadline)Thread.sleep(50)
          assert(process.output.linesIterator.contains("haystack: ready"),process.errors.mkString(" | "))
          body
          process.terminate()
          assertEquals(process.exited(ExitBound),Some(0))
        } finally process.close()
      }
      val operation=TestSupport.op()
      serving {
        post("put",Wire.encode(api.PutRequest.codecJson,api.PutRequest(operation.key.qualified,api.DocumentPayload(operation.documentCanonical),0,java.util.UUID.fromString(operation.requestId))))
        ()
      }
      serving {
        val body=post("get",Wire.encode(api.GetRequest.codecJson,api.GetRequest(operation.key.qualified,None)))
        assertEquals(Wire.decode(api.Item.codecJson,io.circe.parser.parse(body).toOption.get).document.json,operation.documentCanonical)
      }
    }}) }
  }
}
