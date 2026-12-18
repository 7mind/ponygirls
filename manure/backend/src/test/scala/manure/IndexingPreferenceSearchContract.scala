package manure

import cats.effect.{IO,Ref,Resource}
import cats.syntax.all.*
import com.comcast.ip4s.{Host,Port}
import io.circe.Json
import java.nio.file.Files
import manure.{api => wire}
import org.http4s.{HttpApp,Response,Status}
import org.http4s.ember.server.EmberServerBuilder
import ponygirls.auth.{IndexingChoice,IndexingPolicy}
import ponygirls.retrieval.EmbeddingEndpoint
import ponygirls.runtime.JdbcDatabase
import ponygirls.storage.{Files as PayloadFiles,Store}
import scala.concurrent.duration.*

/** Specified-origin, Good Communication: the started service on either store (on PostgreSQL the live service graph
  * and an owned database, in memory the same services over one `MemoryStore`), with a loopback scripted embedding
  * provider (behavior, not relevance quality).
  */
abstract class IndexingPreferenceSearchContract(protected val store: Store.AxisChoiceDef) extends ManureSpec:
  protected def files: PayloadFiles.AxisChoiceDef = PayloadFiles.Filesystem
  protected val keyword = "prefneedle"
  private val filePath = "file.txt"
  private val payload = Exact.utf8("payload is never embedded\n")

  private def provider: Resource[IO,(String,Ref[IO,Vector[String]])] = for
    submitted <- Resource.eval(Ref.of[IO,Vector[String]](Vector.empty))
    app = HttpApp[IO] { req => for
      raw <- req.as[String]
      json <- IO.fromEither(io.circe.parser.parse(raw))
      texts <- IO.fromEither(json.hcursor.get[List[String]]("input"))
      _ <- submitted.update(_ ++ texts)
      body = Json.obj("data" -> Json.fromValues(texts.indices.map { i =>
        Json.obj("index" -> Json.fromInt(i),"embedding" -> Json.arr(Json.fromInt(1),Json.fromInt(0),Json.fromInt(0)))
      }))
    yield Response[IO](Status.Ok).withEntity(body.noSpaces) }
    server <- EmberServerBuilder.default[IO].withHost(Host.fromString("127.0.0.1").get).withPort(Port.fromInt(0).get).withHttpApp(app).build
  yield (s"http://127.0.0.1:${server.address.getPort}/embeddings",submitted)

  private def documents(submitted: Ref[IO,Vector[String]]): IO[Vector[String]] =
    submitted.get.map(_.collect { case text if text.startsWith("doc:") => text.stripPrefix("doc:") })

  /** The deployment's configuration with the scripted model and opt-in and opt-out allowed, its start, the two
    * managers and what the provider was sent. */
  protected def fixture(name: String)(body: (Config,Config => Resource[IO,Started],Identity,Identity,Ref[IO,Vector[String]]) => IO[Unit]): Unit =
    withInput[StoreLeg](name) { leg => (leg.deployment,provider).tupled.use { case (deployment,(url,submitted)) => for
      credential <- IO.blocking(Files.writeString(deployment.config.dataDir.getParent.resolve("embedding-credential"),""))
      endpoint = EmbeddingEndpoint(url,"controlled-indexing","immutable-v1",3,false,"doc:","query:","cosine",credential.toString,
        5.seconds,4096,16,1024,4096)
      config = deployment.config.copy(embedding=Some(BackendFixture.declared(endpoint,1,0,16,30,1.second)),indexingPolicy=IndexingPolicy(true,true,true))
      auth = new Auth(config.users)
      _ <- body(config,deployment.start,auth.authenticate(deployment.ownerToken).get,auth.authenticate(deployment.otherToken).get,submitted)
    yield () }}

  protected def upload(s: Started,owner: Identity,suffix: String,withFile: Boolean = false): IO[Artifact] =
    val hash = SecretCodec.sha256(payload)
    val files = if withFile then Vector(ManifestEntry(filePath,false,payload.length.toLong,hash)) else Vector.empty
    val input = InitUpload(s"$keyword $suffix",ArtifactKind.Directory,Visibility.Internal,files,None,Vector.empty,None,None)
    for
      draft <- s.artifacts.init(owner,input)
      _ <- if withFile then s.artifacts.putChunk(owner,draft.artifact.id,filePath,0,payload,hash).void else IO.unit
      ready <- s.artifacts.finish(owner,draft.artifact.id)
    yield ready

  protected def choose(s: Started,config: Config,owner: Identity,choice: IndexingChoice): IO[Unit] =
    s.metadata.transaction(_.accounts.indexingPreferences(config.indexingPolicy).setChoice(owner.userId,choice)).void

  protected def search(s: Started,config: Config,reader: Identity,mode: wire.SearchMode,owner: Option[String] = None): IO[wire.SearchPage] =
    s.search.query(reader,wire.SearchQuery(keyword,mode,wire.SearchFilter(None,None,owner,Nil,None,None),20,None),config.apiOrigin)

  protected def expect(page: wire.SearchPage,ids: Set[String],pending: Long = 0L): Unit =
    assertEquals(page.hits.map(_.artifact.artifactId).toSet,ids)
    assertEquals(page.total,ids.size.toLong)
    assertEquals(page.pending,pending)

  protected def expectAll(s: Started,config: Config,reader: Identity,ids: Set[String],owner: Option[String] = None): IO[Unit] =
    wire.SearchMode.all.traverse_(mode => search(s,config,reader,mode,owner).map(expect(_,ids)))

  protected def work(s: Started,expected: Boolean): IO[Unit] = s.worker.once().map(assertEquals(_,expected))

  private def catalogue(s: Started,config: Config,reader: Identity): IO[Vector[Artifact]] =
    BackendFixture.catalogue(s.artifacts,config.limits,SystemDomainClock).list(reader,
      wire.CatalogueQuery(keyword,false,None,Some(wire.ArtifactState.Ready),wire.CatalogueSort.Name,wire.SortDirection.Asc,20,None,Nil,None,None)).rethrow.map(_._1)

  fixture("a rejected or lexical query never reaches the provider; authorization precedes validation") { (config,start,_,reader,submitted) =>
    val malformed = wire.SearchQuery(keyword,wire.SearchMode.Hybrid,wire.SearchFilter(None,None,None,Nil,None,None),0,None)
    val unknown = reader.copy(tokenDigest=SecretCodec.sha256(SecretCodec.token()))
    start(config).use { s => for
      unauthorized <- s.search.query(unknown,malformed,config.apiOrigin).attempt
      invalid <- s.search.query(reader,malformed,config.apiOrigin).attempt
      _ <- search(s,config,reader,wire.SearchMode.Lexical)
      withheld <- submitted.get
      _ <- search(s,config,reader,wire.SearchMode.Semantic)
      sent <- submitted.get
      _ <- IO {
        assertEquals(unauthorized.left.toOption.collect { case error: DomainError => error.code },Some("unauthorized"))
        assertEquals(invalid.left.toOption.collect { case error: DomainError => error.code },Some("bad-envelope"))
        assertEquals(withheld,Vector.empty[String])
        assertEquals(sent,Vector("query:" + keyword))
      }
    yield () }
  }

  fixture("producer opt-out hides retained and new search content without changing upload, catalogue or links") { (config,start,producer,reader,submitted) =>
    for
      saved <- start(config).use { s => for
        _ <- IO(assertEquals(producer.userId,"owner\u0000馬"))
        old <- upload(s,producer,"retained",withFile=true)
        other <- upload(s,reader,"control")
        grant <- s.artifacts.createGrant(producer,old.id)
        _ <- work(s,true) *> work(s,true)
        _ <- expectAll(s,config,reader,Set(old.id,other.id))
        oldSemantic <- search(s,config,reader,wire.SearchMode.Semantic,Some(producer.userId)).map(_.hits.head)
        initialDocs <- documents(submitted)
        before <- catalogue(s,config,reader)
        _ <- choose(s,config,producer,IndexingChoice.Disable)
        after <- catalogue(s,config,reader)
        info <- s.artifacts.info(reader,old.id)
        _ <- IO {
          assertEquals(after,before)
          assertEquals(after.map(_.id).toSet,Set(old.id,other.id))
          assertEquals(info,old)
        }
        content <- s.artifacts.redeem(old.id,grant)
        _ <- s.artifacts.openContent(old.id,filePath,Some(content._1),None,None).use { (_,file) =>
          IO.blocking(assertEquals(file.read(0,1024).toVector,payload.toVector))
        }
        fresh <- upload(s,producer,"staged",withFile=true)
        patched <- s.artifacts.patch(producer,fresh.id,ArtifactPatch(Some(s"$keyword latest"),None,TtlPatch.Unchanged))
        _ <- expectAll(s,config,reader,Set(other.id)) *> expectAll(s,config,producer,Set(other.id))
        _ <- expectAll(s,config,reader,Set.empty,Some(producer.userId))
        _ <- work(s,false)
        _ <- documents(submitted).map(assertEquals(_,initialDocs))
      yield (old,other,patched.artifact,oldSemantic,initialDocs) }
      (old,other,latest,oldSemantic,initialDocs) = saved
      _ <- start(config).use { s => for
        // Preference and the latest disabled head both survive restart.
        _ <- expectAll(s,config,reader,Set(other.id)) *> work(s,false)
        all <- catalogue(s,config,reader)
        _ <- IO(assertEquals(all.map(a => a.id -> a.name).toMap,Vector(old,other,latest).map(a => a.id -> a.name).toMap))
        _ <- choose(s,config,producer,IndexingChoice.Enable)
        lexical <- search(s,config,reader,wire.SearchMode.Lexical,Some(producer.userId))
        semantic <- search(s,config,reader,wire.SearchMode.Semantic,Some(producer.userId))
        _ <- IO {
          expect(lexical,Set(old.id,latest.id))
          expect(semantic,Set(old.id),pending=1L)
          assertEquals(semantic.hits,List(oldSemantic))
          assertEquals(lexical.hits.find(_.artifact.artifactId == latest.id).map(_.artifact.name),Some(latest.name))
        }
        _ <- work(s,true) *> work(s,false)
        _ <- expectAll(s,config,reader,Set(old.id,latest.id),Some(producer.userId))
        _ <- documents(submitted).map(assertEquals(_,initialDocs ++ Vector(latest.name,filePath)))
      yield () }
    yield ()
  }

final class IndexingPreferenceSearchMemorySuite extends IndexingPreferenceSearchContract(Store.Memory)
final class IndexingPreferenceSearchPostgresSuite extends IndexingPreferenceSearchContract(Store.Postgres):
  fixture("the PostgreSQL root start resumes the v5 index before opening the search profile") { (config,start,_,_,submitted) =>
    JdbcDatabase.resource(config.database).use { db =>
      val profile = BackendFixture.profile(config).get
      val index = PostgresSearch.retrieval(config.indexingPolicy,Some(profile))
      val rehearsal = new ponygirls.retrieval.postgres.ManureLegacyCutoverCorpus.Rehearsal(db,index,profile,this)
      for
        old <- rehearsal.prepare
        _ <- start(config).use(_ => rehearsal.verify(old,rehearsal.store))
        sent <- submitted.get
        _ = assertEquals(sent,Vector.empty[String])
      yield ()
    }
  }

  fixture("a throwing binding callback on a v5 database commits no index preparation") { (config,_,_,_,_) =>
    import ponygirls.retrieval.postgres.ManureLegacyCutoverCorpus
    JdbcDatabase.resource(config.database).use { db =>
      val search = new PostgresSearch(PostgresSearch.ledger,config.indexingPolicy,new SearchProjection(config))
      val binding = new PostgresRootBinding(db,new plugins.UnleasedTransactions(db),search)
      val refused = new IllegalStateException("binding refused")
      def oldLayout = db.transaction { c =>
        val ledger = Jdbc.rows(c,"SELECT version FROM pony_retrieval_migrations ORDER BY version")(_.getInt(1))
        val markerAbsent = Jdbc.rows(c,"SELECT to_regclass('pony_retrieval_lex_rules') IS NULL")(_.getBoolean(1)).head
        (ledger,markerAbsent,ManureLegacyCutoverCorpus.snapshot(c,PostgresSearch.Namespace))
      }
      for
        _ <- binding.migrate()
        _ <- db.transaction { c =>
          ManureLegacyCutoverCorpus.layout(c)
          ManureLegacyCutoverCorpus.plant(c,PostgresSearch.Namespace,BackendFixture.profile(config).get)
        }
        before <- oldLayout
        _ = assertEquals((before._1,before._2),(Vector(1,2,3,4,5),true))
        result <- binding.initialize { unit =>
          unit.adopt(PhysicalRootBinding(1L,1L))
          throw refused
        }.attempt
        _ = assertEquals(result,Left(refused))
        after <- oldLayout
        _ = assertEquals(after,before)
        state <- binding.observe()
        _ = assertEquals(state.binding,None)
      yield ()
    }
  }

  // PostgreSQL only: the rows of a deployment from before attribution existed are written with SQL (legacy data).
  fixture("startup restores exact creator attribution to a historical semantic publication without replacing it") { (config,start,producer,reader,_) =>
    val disabled = config.copy(indexingPolicy=config.indexingPolicy.copy(defaultEnabled=false))
    for
      saved <- start(config).use { s => for
        old <- upload(s,producer,"historical")
        _ <- work(s,true)
        original <- search(s,config,reader,wire.SearchMode.Semantic).map(_.hits.head)
        _ <- s.artifacts.patch(producer,old.id,ArtifactPatch(Some(s"$keyword new head"),None,TtlPatch.Unchanged))
        head <- search(s,config,reader,wire.SearchMode.Lexical).map(_.hits.head)
        // Emulate the migration defaults on a pre-attribution head and retained, older generation.
        _ <- JdbcDatabase.resource(config.database).use(_.transaction { c =>
          Jdbc.exec(c,"UPDATE pony_retrieval_sources SET owner_keys='{}'")
          Jdbc.exec(c,"UPDATE pony_retrieval_generations SET owner_keys='{}'")
          ()
        })
      yield (head,original) }
      (head,original) = saved
      _ <- start(disabled).use { s => for
        _ <- expectAll(s,disabled,reader,Set.empty) *> work(s,false)
        _ <- choose(s,disabled,producer,IndexingChoice.Enable)
        lexical <- search(s,disabled,reader,wire.SearchMode.Lexical)
        semantic <- search(s,disabled,reader,wire.SearchMode.Semantic)
        _ <- IO {
          expect(lexical,Set(head.artifact.artifactId))
          assertEquals(lexical.hits,List(head))
          expect(semantic,Set(head.artifact.artifactId),pending=1L)
          assertEquals(semantic.hits,List(original))
        }
      yield () }
    yield ()
  }
