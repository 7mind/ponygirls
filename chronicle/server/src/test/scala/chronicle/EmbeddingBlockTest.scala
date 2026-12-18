package chronicle

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import io.circe.Json
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import cats.syntax.all.*
import ponygirls.retrieval.{EmbeddingCodec,EmbeddingManifest,EmbeddingService,HttpEmbeddingService,ManifestEvent,ManifestSource}
import ponygirls.retrieval.postgres.PostgresManifestLedger
import scala.concurrent.duration.*

/** The `embedding` block of a configuration file: its two kinds, what is refused where the file is read, and what a
  * file gives before and after its identity is resolved. No database and no service. */
final class EmbeddingBlockTest extends munit.FunSuite {
  import IdentityCases.{declared,json,reported}
  private val config=Fixtures.config()
  private val manifestUrl="http://127.0.0.1:1/manifest"
  private def refusal(content: Json): (String,String) = { val refused=intercept[DomainError](ConfigFile.parse(content)); (refused.code,refused.detail) }
  private def block(change: Json => Json): Json = json(config,change(declared(config)))

  test("a declared block is today's block: the file states the configuration, and its identity is the block's") {
    val file=IdentityCases.declaredFile(config)
    assertEquals(file.embedding,EmbeddingBlock.Declared(config.embedding))
    assertEquals((file.listenHost,file.listenPort,file.jdbcConfig,file.databaseLimits,file.databaseStartWait),(config.listenHost,config.listenPort,config.jdbcConfig,config.databaseLimits,config.databaseStartWait))
    // An omitted sendDimensions is false, as before.
    assertEquals(ConfigFile.parse(block(_.mapObject(_.remove("sendDimensions")))).embedding,EmbeddingBlock.Declared(config.embedding.copy(sendDimensions=false)))
    // The readers that resolve nothing take the same file.
    import Config.given
    assertEquals(json(config,declared(config)).as[Config],Right(config))
  }
  test("a reported block has manifestUrl and none of the six identity keys; it states the access and no identity") {
    val file=ConfigFile.parse(json(config,reported(config,manifestUrl)))
    val e=config.embedding
    assertEquals(file.embedding,EmbeddingBlock.Reported(EmbeddingAccess(e.endpoint,e.credentialFile,e.timeoutSeconds,e.maxResponseBytes),manifestUrl))
    assertEquals(file.embedding.access,IdentityCases.declaredFile(config).embedding.access,"both kinds keep endpoint, credentialFile, timeoutSeconds and maxResponseBytes")
  }
  test("the identity of a reported file is the manifest it is resolved with: the configuration is the declared one of the same values, with the same space and profile") {
    val file=ConfigFile.parse(json(config,reported(config,manifestUrl)))
    val resolved=file.resolved(IdentityCases.manifest(config))
    assertEquals(resolved,config)
    assertEquals((EmbeddingSpaceDescriptor.from(resolved.embedding).id,resolved.profile),(IdentityCases.manifest(config).id,config.profile))
    val other=config.copy(embedding=config.embedding.copy(model="another-model",revision="another-revision",queryPrefix="q: ",documentPrefix="d: ",sendDimensions=true))
    assertEquals(file.resolved(IdentityCases.manifest(other)),other,"every identity member is the manifest's; the access is the file's")
  }
  test("manifestUrl beside any of the six keys, and a block with neither, is refused where the file is read, naming the keys and no value") {
    EmbeddingBlock.identityKeys.foreach { key =>
      val one=declared(config).hcursor.downField(key).focus.get
      val mixed=json(config,reported(config,manifestUrl).mapObject(_.add(key,one)))
      assertEquals(refusal(mixed),("config",EmbeddingBlock.both),key)
    }
    assertEquals(refusal(json(config,declared(config).mapObject(_.add("manifestUrl",Json.fromString(manifestUrl))))),("config",EmbeddingBlock.both))
    val neither=json(config,reported(config,manifestUrl).mapObject(_.remove("manifestUrl")))
    assertEquals(refusal(neither),("config",EmbeddingBlock.neither))
    // The messages name every key of the choice and hold nothing of the file.
    (EmbeddingBlock.identityKeys:+"manifestUrl").foreach(key => assert(EmbeddingBlock.both.contains(key),key))
    (EmbeddingBlock.identityKeys.filterNot(_=="sendDimensions"):+"manifestUrl").foreach(key => assert(EmbeddingBlock.neither.contains(key),key))
    List(EmbeddingBlock.both,EmbeddingBlock.neither).foreach(message => List(manifestUrl,config.embedding.endpoint,config.embedding.credentialFile).foreach(value => assert(!message.contains(value))))
    // A declared block that lacks one of its required keys is the invalid configuration it was.
    List("model","revision","dimensions","queryPrefix","documentPrefix").foreach(key => assertEquals(refusal(block(_.mapObject(_.remove(key)))),("config","invalid configuration"),key))
    // A reported block that lacks a key of the access, too.
    List("endpoint","credentialFile","timeoutSeconds","maxResponseBytes").foreach { key =>
      assertEquals(refusal(json(config,reported(config,manifestUrl).mapObject(_.remove(key)))),("config","invalid configuration"),key)
    }
    assertEquals(refusal(json(config,Json.fromInt(1))),("config","invalid configuration"))
  }
  test("a reader that resolves nothing refuses a reported block, naming the key") {
    import Config.given
    val content=json(config,reported(config,manifestUrl))
    assertEquals(content.as[Config].left.map(_.message),Left(EmbeddingBlock.unresolved))
    val (directory,path)={ val d=Files.createTempDirectory("chronicle-block-"); (d,d.resolve("config.json")) }
    try {
      Files.writeString(path,content.noSpaces)
      val refused=intercept[DomainError](Config.load(path.toString))
      assertEquals((refused.code,refused.detail),("config",EmbeddingBlock.unresolved))
      // The server's reader takes it.
      assert(ConfigFile.read(path.toString).embedding.isInstanceOf[EmbeddingBlock.Reported])
    } finally { Files.deleteIfExists(path); Files.delete(directory) }
  }
  test("a declared identity outside an embedding manifest's bounds is refused where the file is read, naming the bound") {
    def declaring(change: EmbeddingConfig => EmbeddingConfig): Json = json(config,declared(config.copy(embedding=change(config.embedding))))
    val name=EmbeddingManifest.MaxNameLength; val prefix=EmbeddingManifest.MaxPrefixLength
    assertEquals((name,prefix),(512,1024))
    List[EmbeddingConfig => EmbeddingConfig](_.copy(model=""),_.copy(revision=""),_.copy(model="m"*(name+1)),_.copy(revision="r"*(name+1))).foreach { change =>
      assertEquals(refusal(declaring(change)),("config","embedding.model and embedding.revision must be 1..512 characters"))
    }
    List[EmbeddingConfig => EmbeddingConfig](_.copy(queryPrefix="q"*(prefix+1)),_.copy(documentPrefix="d"*(prefix+1))).foreach { change =>
      assertEquals(refusal(declaring(change)),("config","embedding.queryPrefix and embedding.documentPrefix must be at most 1024 characters"))
    }
    val text="embedding.model, revision, queryPrefix and documentPrefix must be Unicode text without a character of U+007F to U+009F, and their manifest at most 16384 bytes"
    List[EmbeddingConfig => EmbeddingConfig](_.copy(model="m\u007f"),_.copy(revision="r\u0085"),_.copy(queryPrefix="q\u009f"),_.copy(documentPrefix="d\ud800"),
      // Within every length, and a document beyond its bound: each control character is six bytes of it.
      _.copy(queryPrefix="\u0001"*prefix,documentPrefix="\u0001"*prefix,model="\u0001"*name,revision="\u0001"*name)).foreach { change =>
      assertEquals(refusal(declaring(change)),("config",text))
    }
    // At the bounds a block is accepted, and the ledger takes its manifest.
    val widest=config.embedding.copy(model="m"*name,revision="r"*name,queryPrefix="q"*prefix,documentPrefix="d"*prefix)
    assertEquals(ConfigFile.parse(declaring(_ => widest)).embedding,EmbeddingBlock.Declared(widest))
    EmbeddingResolution.declared(config.copy(embedding=widest),None).manifest.validate()
    // The dimensions keep their own refusal.
    assertEquals(refusal(declaring(_.copy(dimensions=4001))),("config","indexed embeddings require 1..4000 dimensions"))
  }
  test("an identity one of whose four texts holds U+0000 is refused, declared where the file is read and reported where its manifest is resolved: Chronicle's catalogue cannot store it") {
    val stored="the embedding identity's model, revision, queryPrefix and documentPrefix must not hold U+0000: Chronicle's catalogue of embedding spaces cannot store that character"
    val held=List[EmbeddingConfig => EmbeddingConfig](_.copy(model="m\u0000"),_.copy(revision="\u0000r"),_.copy(queryPrefix="q\u0000q"),_.copy(documentPrefix="\u0000")).map(change => change(config.embedding))
    held.foreach { embedding =>
      // A manifest may hold the character: the limit is Chronicle's own.
      val manifest=EmbeddingManifest(EmbeddingSpaceDescriptor.from(embedding),None); manifest.validate()
      assertEquals(refusal(json(config,declared(config.copy(embedding=embedding)))),("config",stored))
      val refused=intercept[DomainError](ConfigFile.parse(json(config,reported(config,manifestUrl))).resolved(manifest))
      assertEquals((refused.code,refused.detail),("config",stored))
    }
  }
  test("the settings of a file are validated where it is read, with the same failure whether its identity is declared or reported") {
    val invalid=List[(String,Config => Config)](
      "duplicate users" -> (c => c.copy(users=c.users:+c.users.head)),
      "an origin with a path" -> (c => c.copy(allowedOrigin="http://127.0.0.1:8448/path")),
      "an annotation capacity outside its range" -> (c => c.copy(indexing=c.indexing.copy(annotationSessions=9))),
      "a body bound of zero" -> (c => c.copy(maxBodyBytes=0)),
      "a record bound below its minimum" -> (c => c.copy(maxRecordBytes=1)),
      "an embedding timeout of zero" -> (c => c.copy(embedding=c.embedding.copy(timeoutSeconds=0))),
      "an embedding response bound of zero" -> (c => c.copy(embedding=c.embedding.copy(maxResponseBytes=0))),
      "a session lifetime of zero" -> (c => c.copy(sessionTtlSeconds=0)),
      "a database start wait outside its range" -> (c => c.copy(databaseStartWaitMs=1L)))
    invalid.foreach { (name,change) =>
      val changed=change(config)
      val asDeclared=refusal(json(changed,declared(changed))); val asReported=refusal(json(changed,reported(changed,manifestUrl)))
      assertEquals(asDeclared._1,"config",name)
      assertEquals(asReported,asDeclared,name)
    }
    // A reported file whose settings are valid is read without any identity: none is asked for and none is checked.
    assert(ConfigFile.parse(json(config,reported(config,manifestUrl))).embedding.isInstanceOf[EmbeddingBlock.Reported])
  }
  test("the validation of the settings reads no identity member: it passes on an identity that every identity check refuses") {
    val unidentified=config.copy(embedding=config.embedding.copy(model="",revision="",dimensions=0,queryPrefix="\u0085",documentPrefix="\u0085",sendDimensions=true))
    unidentified.validateSettings()
    assertEquals(intercept[DomainError](unidentified.validateIdentity()).code,"config")
    assertEquals(intercept[DomainError](unidentified.validate()).code,"config")
  }
  test("the production watch of a reported identity asks every 30 seconds with a deadline of 10 seconds, the shared service's") {
    assertEquals(EmbeddingIdentity.Watch.production,EmbeddingIdentity.Watch(30.seconds,10.seconds))
    assertEquals(EmbeddingIdentity.Watch.production,EmbeddingIdentity.Watch(HttpEmbeddingService.WatchInterval,HttpEmbeddingService.ManifestDeadline))
  }
  test("the transitions of a binding wait for the log in a queue of 64 that drops its oldest for a new one: an offer never waits for the log") {
    assertEquals(Main.transitionBacklog,64)
    val transitions=(1 to Main.transitionBacklog+3).toList.map(n => ManifestEvent.Restored("id-"+n): ManifestEvent)
    // Nothing takes: every offer returns (the guard ends a queue whose offer waits), and the newest 64 are kept.
    val waiting=Main.transitionQueue.flatMap(queue => transitions.traverse_(queue.offer).timeout(10.seconds) *> queue.tryTakeN(None)).unsafeRunSync()
    assertEquals(waiting,transitions.drop(3))
  }
  test("the transport of the embedding service has the embedder's own bounds, and the largest request the embedder makes fits its request bound") {
    val access=EmbeddingAccess("http://127.0.0.1:1/v1/embeddings","/synthetic/credential",7,4096)
    val transport=EmbeddingIdentity.transport(access)
    assertEquals((transport.operationUrl,transport.credentialFile,transport.deadline,transport.maxResponseBytes),(access.endpoint,access.credentialFile,7.seconds,4096))
    assertEquals((transport.maxBatch,transport.maxInputBytes,transport.maxRequestBytes),(OpenAIEmbedder.maxBatch,OpenAIEmbedder.maxInputBytes,OpenAIEmbedder.maxRequestBytes))
    assertEquals((OpenAIEmbedder.maxBatch,OpenAIEmbedder.maxInputBytes),(16,16384))
    transport.validate()
    // A full batch of inputs of the most bytes, every byte one that JSON escapes to six, under the longest model name.
    val largest=EmbeddingCodec.payload("\u0001"*EmbeddingManifest.MaxNameLength,List.fill(OpenAIEmbedder.maxBatch)("\u0001"*OpenAIEmbedder.maxInputBytes),4000,true)
    val bytes=largest.noSpaces.getBytes(UTF_8).length
    assert(bytes<=OpenAIEmbedder.maxRequestBytes,s"$bytes bytes of the largest request, bound ${OpenAIEmbedder.maxRequestBytes}")
    assert(bytes>OpenAIEmbedder.maxBatch*OpenAIEmbedder.maxInputBytes*5,"the case's request is near the bound it is held to")
  }
  test("a reported block that its embedding service would refuse is refused where the file is read: a manifest URL that is no full HTTP URL or of another origin than the endpoint's, a transport outside its bounds") {
    def reporting(change: Json => Json): Json = json(config,change(reported(config,manifestUrl)))
    def url(value: String): Json => Json = _.mapObject(_.add("manifestUrl",Json.fromString(value)))
    assertEquals(config.embedding.endpoint,"http://127.0.0.1:1/embedding")
    List("http://127.0.0.1:2/manifest","https://127.0.0.1:1/manifest","http://localhost:1/manifest","http://127.0.0.1/manifest").foreach { other =>
      assertEquals(refusal(reporting(url(other))),("config","the manifest URL is not of the embedding operation's origin"),other)
    }
    List("manifest","/v1/embeddings/manifest","ftp://127.0.0.1:1/manifest","http://user@127.0.0.1:1/manifest").foreach(none => assertEquals(refusal(reporting(url(none)))._1,"config",none))
    // The transport's own bounds: a credential reference, a deadline of at most a day, a full HTTP operation URL.
    assertEquals(refusal(reporting(_.mapObject(_.add("credentialFile",Json.fromString(""))))),("config","invalid embedding bounds"))
    assertEquals(refusal(reporting(_.mapObject(_.add("timeoutSeconds",Json.fromInt(86401))))),("config","invalid embedding bounds"))
    assertEquals(refusal(reporting(block => url("127.0.0.1:1/manifest")(block.mapObject(_.add("endpoint",Json.fromString("127.0.0.1:1/embedding"))))))._1,"config")
    // Any path of the endpoint's origin is a manifest URL, whatever its port's spelling; a declared block is as before.
    List("http://127.0.0.1:1/v1/embeddings/manifest","http://127.0.0.1:1/").foreach(same => assert(ConfigFile.parse(reporting(url(same))).embedding.isInstanceOf[EmbeddingBlock.Reported],same))
    assert(ConfigFile.parse(json(config,declared(config.copy(embedding=config.embedding.copy(timeoutSeconds=86401))))).embedding.isInstanceOf[EmbeddingBlock.Declared])
  }
  test("the service of a reported block refuses, as a configuration failure, a manifest URL of another origin and a transport outside its bounds") {
    def acquired(block: EmbeddingBlock.Reported): Either[Throwable,EmbeddingService] = EmbeddingIdentity.service(block,EmbeddingIdentity.Watch.production,_ => IO.unit).use(IO.pure).attempt.unsafeRunSync()
    val access=EmbeddingAccess("http://127.0.0.1:1/v1/embeddings","/synthetic/credential",1,4096)
    assertEquals(acquired(EmbeddingBlock.Reported(access,"http://127.0.0.1:1/v1/embeddings/manifest")).map(_.source),Right(ManifestSource.Reported))
    List("http://127.0.0.1:2/manifest","https://127.0.0.1:1/manifest","http://localhost:1/manifest").foreach { url =>
      assertEquals(acquired(EmbeddingBlock.Reported(access,url)).left.map { case DomainError(code,detail) => (code,detail) },Left(("config","the manifest URL is not of the embedding operation's origin")),url)
    }
    assertEquals(acquired(EmbeddingBlock.Reported(access,"manifest")).left.map { case DomainError(code,_) => code },Left("config"))
    assertEquals(acquired(EmbeddingBlock.Reported(access.copy(credentialFile=""),"http://127.0.0.1:1/manifest")).left.map { case DomainError(code,_) => code },Left("config"))
  }
  test("reported identity consults the service after release; only a provider failure may retain a saved adoption unverified") {
    import ponygirls.retrieval.{AdoptedManifest,Adoption,BoundEmbedding,RetrievalError}
    val file=ConfigFile.parse(json(config,reported(config,manifestUrl)))
    val saved=AdoptedManifest(IdentityCases.manifest(config),ManifestSource.Reported,java.time.Instant.EPOCH)
    val released=new java.util.concurrent.atomic.AtomicBoolean(false)
    val read=cats.effect.Resource.make(IO(released.set(false)))(_ => IO(released.set(true))).use(_ => IO.pure(Some(saved)))
    def service(failure: Throwable): EmbeddingService = new EmbeddingService {
      def source: ManifestSource = ManifestSource.Reported
      def current: IO[EmbeddingManifest] = {
        assert(released.get())
        IO.raiseError(failure)
      }
      def bind(manifest: EmbeddingManifest,verified: Boolean): cats.effect.Resource[IO,BoundEmbedding] = fail("resolution must not bind")
    }
    val unavailable=RetrievalError("model-timeout","outage")
    val misconfigured=RetrievalError("config","credential unavailable")
    val defect=new IllegalStateException("provider defect")
    val (resolved,answer,refused,failed)=(for {
      resolved <- EmbeddingIdentity.resolve(file,read,service(unavailable))
      answer <- EmbeddingIdentity.asked(service(unavailable))
      refused <- EmbeddingIdentity.resolve(file,read,service(misconfigured)).attempt
      failed <- EmbeddingIdentity.resolve(file,read,service(defect)).attempt
    } yield (resolved,answer,refused,failed)).unsafeRunSync()
    assertEquals((resolved.verified,resolved.resolution.decision),(false,Adoption.Unverified(saved.manifest,unavailable.code)))
    assertEquals(resolved.config,config)
    assertEquals(answer,Left(unavailable.code))
    assertEquals(refused,Left(DomainError(misconfigured.code,misconfigured.detail)))
    assert(failed.left.exists(_ eq defect))
  }
  test("migration 037 creates the shared ledger's table under Chronicle's name: its statement is the ledger's definition but for IF NOT EXISTS") {
    // The resource a start applies.
    val statements=scala.util.Using.resource(scala.io.Source.fromInputStream(getClass.getResourceAsStream("/037_embedding_manifests.sql")))(_.getLines().filterNot(_.startsWith("--")).toList)
    assertEquals(statements,List(
      PostgresManifestLedger.definition("ch_embedding_manifests").replaceFirst("^CREATE TABLE ","CREATE TABLE IF NOT EXISTS "),
      "INSERT INTO ch_schema_migrations VALUES(37) ON CONFLICT DO NOTHING;"))
    assertEquals(EmbeddingLedger.table,"ch_embedding_manifests")
    assert(PostgresManifestLedger.definition(EmbeddingLedger.table).startsWith("CREATE TABLE ch_embedding_manifests("))
  }
}
