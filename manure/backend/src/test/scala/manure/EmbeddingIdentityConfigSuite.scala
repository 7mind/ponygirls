package manure

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import io.circe.Json
import java.nio.file.{Files,Path}
import munit.FunSuite
import ponygirls.retrieval.{EmbeddingSpace,EmbeddingTransport,HttpEmbeddingService,RetrievalError}
import ponygirls.runtime.StartFailure
import scala.concurrent.duration.*

/** The `embedding` block where the configuration is read: the two kinds of identity, and what refuses a block. A case
  * loads a configuration file as `check-config` does (`Config.load` in its stage) and reads the configuration or the
  * one line a failed command ends with. Nothing a block names is opened or reached.
  */
final class EmbeddingIdentityConfigSuite extends FunSuite:
  private val base = CurrentWire.parse("""{
    "data_dir": "/var/lib/manure", "api_origin": "https://artifacts.example.test", "content_mode": "path",
    "users": [{"id": "operator", "type": "human", "login": "operator", "passwordHashFile": "/run/secrets/operator"}],
    "database": {"jdbcUrl": "jdbc:postgresql://127.0.0.1:1/x", "user": "manure", "passwordFile": "/run/secrets/db",
      "limits": {"maxConnections": 1, "maxQueued": 1, "queueTimeoutMs": 5000, "connectTimeoutMs": 5000,
        "statementTimeoutMs": 5000, "lockTimeoutMs": 5000, "idleTransactionTimeoutMs": 5000, "socketTimeoutMs": 5000}}
  }""")
  /** What both kinds state: how the operation is reached and bounded, and the worker's settings. */
  private val reached = Json.obj("operationUrl" -> Json.fromString("http://127.0.0.1:1/v1/embeddings"),
    "credentialFile" -> Json.fromString("/run/credentials/manure/embedding-token"),"deadlineMs" -> Json.fromInt(30000),
    "maxResponseBytes" -> Json.fromInt(4194304),"maxBatch" -> Json.fromInt(8),"maxInputBytes" -> Json.fromInt(262144),
    "maxRequestBytes" -> Json.fromInt(4194304),"maxConcurrent" -> Json.fromInt(1),"maxQueued" -> Json.fromInt(4),
    "batchSize" -> Json.fromInt(8),"leaseSeconds" -> Json.fromInt(120),"pollIntervalMs" -> Json.fromInt(1000))
  private val stated = Json.obj("model" -> Json.fromString("private-model-name"),"revision" -> Json.fromString("private-revision"),
    "dimensions" -> Json.fromInt(384),"sendDimensions" -> Json.True,"queryPrefix" -> Json.fromString("query: "),
    "documentPrefix" -> Json.fromString("passage: "),"normalization" -> Json.fromString("cosine"))
  private val manifestUrl = "http://127.0.0.1:1/v1/embedding-manifest"
  private val published = Json.obj("manifestUrl" -> Json.fromString(manifestUrl))
  private val transport = EmbeddingTransport("http://127.0.0.1:1/v1/embeddings","/run/credentials/manure/embedding-token",30.seconds,4194304,8,262144,4194304)
  private val keys = Vector("model","revision","dimensions","sendDimensions","queryPrefix","documentPrefix","normalization")

  /** The configuration with `block`, or the line `check-config` ends with. */
  private def load(block: Json): Either[String,Config] =
    val path = Files.createTempFile("manure-embedding-config-",".json")
    try
      Files.writeString(path,base.mapObject(_.add("embedding",block)).noSpaces)
      StartFailure.stage("config",IO.blocking(Config.load(path))).attempt.unsafeRunSync().left.map(error => Main.failureLine(error)._2)
    finally Files.deleteIfExists(path)
  private def settings(block: Json): Either[String,Option[EmbeddingSettings]] = load(block).map(_.embedding)
  private def refused(code: String,error: String,message: String): Left[String,Nothing] =
    Left(s"""manure failure stage=config code=$code error=$error message="$message"""")
  private val bothOrNeither = refused("embedding-identity","DomainError",
    "embedding: state either manifestUrl (the service reports its identity) or model, revision, dimensions, sendDimensions, queryPrefix, documentPrefix and normalization (the configuration declares it), never both and never neither")

  test("a block that states the embedding space declares its identity, as before; a block that states manifestUrl and none of the space is of a service that reports it") {
    assertEquals(settings(reached.deepMerge(stated)),Right(Some(EmbeddingSettings(transport,
      EmbeddingIdentity.Declared(EmbeddingSpace("private-model-name","private-revision",384,true,"query: ","passage: ","cosine")),1,4,8,120,1.second))))
    assertEquals(settings(reached.deepMerge(published)),Right(Some(EmbeddingSettings(transport,EmbeddingIdentity.Reported(manifestUrl),1,4,8,120,1.second))))
    // A key without a value is not stated, as an absent or null block is no block.
    assertEquals(settings(reached.deepMerge(stated).mapObject(_.add("manifestUrl",Json.Null))).map(_.map(_.identity)),
      Right(Some(EmbeddingIdentity.Declared(EmbeddingSpace("private-model-name","private-revision",384,true,"query: ","passage: ","cosine")))))
    assertEquals(settings(reached.deepMerge(published).deepMerge(Json.obj(keys.map(_ -> Json.Null)*))).map(_.map(_.identity)),Right(Some(EmbeddingIdentity.Reported(manifestUrl))))
    assertEquals(settings(Json.Null),Right(None))
  }

  test("a block that states manifestUrl and any member of the space, and one that states neither, are refused with one line that names the keys and no value") {
    keys.foreach { key =>
      val mixed = reached.deepMerge(published).mapObject(_.add(key,stated.hcursor.downField(key).focus.get))
      assertEquals(load(mixed),bothOrNeither,clue(key))
    }
    assertEquals(load(reached.deepMerge(published).deepMerge(stated)),bothOrNeither)
    assertEquals(load(reached),bothOrNeither)
    assertEquals(load(reached.mapObject(_.add("manifestUrl",Json.Null))),bothOrNeither)
    assertEquals(load(Json.obj()),bothOrNeither)
    // What is no block states no kind: refused as every value of another type is.
    List(Json.arr(),Json.fromInt(5),Json.fromString(manifestUrl)).foreach(other => assertEquals(load(other),refused("bad-envelope","DomainError","bad-envelope"),clue(other)))
    // The line is the same whatever the block holds: nothing of its values is in it.
    bothOrNeither.left.foreach(text => List("private-model-name","private-revision","384","127.0.0.1","query: ").foreach(value => assert(!text.contains(value),value)))
  }

  test("a declared identity states the whole space, and one outside a manifest's bounds is refused where the configuration is read") {
    keys.foreach(key => assertEquals(load(reached.deepMerge(stated).mapObject(_.remove(key))),refused("bad-envelope","DomainError","bad-envelope"),clue(key)))
    val outside = refused("model-identity","RetrievalError","model-identity")
    def declaring(key: String,value: String): Json = reached.deepMerge(stated).mapObject(_.add(key,Json.fromString(value)))
    assertEquals(load(declaring("model","m"*513)),outside)
    assertEquals(load(declaring("revision","r"*513)),outside)
    assertEquals(load(declaring("queryPrefix","q"*1025)),outside)
    assertEquals(load(declaring("documentPrefix","d"*1025)),outside)
    assertEquals(load(declaring("revision","next\u0085line")),outside)
    assertEquals(load(declaring("documentPrefix","\u007f")),outside)
    assert(load(declaring("model","m"*512).deepMerge(Json.obj("queryPrefix" -> Json.fromString("q"*1024)))).isRight)
  }

  test("a reported identity is checked for what the block states of it: the transport's bounds and a full HTTP URL of the manifest") {
    val unusable = refused("config","RetrievalError","config")
    assertEquals(load(reached.deepMerge(Json.obj("manifestUrl" -> Json.fromString("embedding-manifest")))),unusable)
    assertEquals(load(reached.deepMerge(Json.obj("manifestUrl" -> Json.fromString("file:///etc/manifest.json")))),unusable)
    assertEquals(load(reached.deepMerge(published).deepMerge(Json.obj("maxBatch" -> Json.fromInt(0)))),unusable)
    // The operation's credential is sent to the manifest's address: another scheme, host or port is another origin.
    List("https://127.0.0.1:1/v1/embedding-manifest","http://localhost:1/v1/embedding-manifest","http://127.0.0.1:2/v1/embedding-manifest","http://127.0.0.1/v1/embedding-manifest")
      .foreach(elsewhere => assertEquals(load(reached.deepMerge(Json.obj("manifestUrl" -> Json.fromString(elsewhere)))),unusable,clue(elsewhere)))
    assert(load(reached.deepMerge(Json.obj("manifestUrl" -> Json.fromString("http://127.0.0.1:1/elsewhere/manifest?of=the-same-origin")))).isRight)
    assertEquals(load(reached.deepMerge(published).deepMerge(Json.obj("manifestUrl" -> Json.fromInt(1)))),refused("bad-envelope","DomainError","bad-envelope"))
    assertEquals(load(reached.deepMerge(published).deepMerge(Json.obj("batchSize" -> Json.fromInt(9)))),refused("bad-envelope","DomainError","bad-envelope"))
  }

  test("a server's binding asks its embedding service every 30 seconds and bounds one question by 10 seconds: the shared production values") {
    assertEquals(SearchEmbedding.Watch.production,SearchEmbedding.Watch(30.seconds,10.seconds))
    assertEquals(SearchEmbedding.Watch.production,SearchEmbedding.Watch(HttpEmbeddingService.WatchInterval,HttpEmbeddingService.ManifestDeadline))
  }
