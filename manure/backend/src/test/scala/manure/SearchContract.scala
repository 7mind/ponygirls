package manure

import cats.effect.IO
import cats.effect.std.Semaphore
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import manure.{api => wire}
import munit.FunSuite
import ponygirls.retrieval.*
import scala.concurrent.duration.*

/** Specified-origin Blackbox/Good Communication: controlled vectors establish
  * filter/publication behavior, not model relevance quality.
  *
  * The behaviour of search over the storage ports ([[SearchStore]], and [[Metadata]]'s projection of what it stores),
  * stated once and run on the in-memory store and on PostgreSQL. A case asserts which artifacts are found, how many,
  * with what pinned metadata and which are pending; never a lexical score or the order of equal scores, which are each
  * store's own.
  */
abstract class SearchContract(leg: StoreLeg) extends FunSuite:
  private def run(body: BackendFixture => IO[Unit]): Unit = leg.resource.use(body).unsafeRunSync()
  /** `config` with an embedding model: its space names the index's profile; its endpoint is never called. */
  private def modelled(config: Config): Config = config.copy(embedding=Some(BackendFixture.declared(
    EmbeddingEndpoint("http://127.0.0.1:1/embeddings","controlled-metadata","immutable-v1",3,false,"","","cosine","/nonexistent-unused",5.seconds,1024,1,1024,4096),1,1,1,30,1.second)))
  private val embedding=new EmbeddingClient:
    def documents(values: List[String]): IO[List[List[Double]]] = IO.pure(values.map(_ => List(1.0,0.0,0.0)))
    def query(value: String): IO[List[Double]] = IO.pure(List(1.0,0.0,0.0))
  private val unfiltered=wire.SearchFilter(None,None,None,Nil,None,None)
  /** Embeds every due job with the controlled vector and publishes it, in one unit of work of the worker's index. */
  private def publish(stores: Stores): IO[Unit] = stores.search.indexing.unit { index =>
    var claim=index.claim(30,java.time.Instant.now())
    while claim.nonEmpty do
      val work=claim.get
      if work.chunks.nonEmpty then index.accept(work,0,List.fill(work.chunks.size)(List(1.0,0.0,0.0)))
      index.publish(work)
      claim=index.claim(30,java.time.Instant.now())
  }
  private def named(name: String): InitUpload = InitUpload(name,ArtifactKind.Directory,Visibility.Internal,Vector.empty,None,Vector.empty,None,None)

  test("lexical/semantic/hybrid apply all exact metadata filters before counts and bounded selection") { run { f =>
      val configured=modelled(f.config)
      val stores=f.backend.stores(configured)
      val projection=new SearchProjection(f.config)
      // Published while "other" is not yet configured; it must still find the artifacts after live authentication.
      val publishedBeforeOther=f.backend.stores(configured.copy(users=configured.users.filter(_.id==f.identity.userId)))
      val search=SearchFixture.query(stores.search,f.lease,f.config,f.auth,f.clock,projection,Some(embedding))
      val input=InitUpload("needle",ArtifactKind.Directory,Visibility.Internal,Vector.empty,None,(Vector("needle tag\u0000馬","release") ++ Vector.tabulate(MetadataRules.MaxTags-2)(i => "tag-"+i)),Some("host\u0000例"),Some("/project/𐀀"))
      for
        a <- f.artifacts.init(f.identity,input)
        ready <- f.artifacts.finish(f.identity,a.artifact.id)
        b <- f.artifacts.init(f.identity,input.copy(tags=Vector("needle tag\u0000馬")))
        excluded <- f.artifacts.finish(f.identity,b.artifact.id)
        _ <- f.backend.bootstrap(configured) *> publishedBeforeOther.metadata.transaction { tx => tx.put(ready);tx.put(excluded) }
        _ <- publish(stores)
        _ <- wire.SearchMode.all.traverse_ { mode =>
          val filter=wire.SearchFilter(Some(wire.Visibility.Internal),Some(wire.ArtifactKind.Directory),Some(f.identity.userId),input.tags.toList,input.hostname,input.projectPath)
          val query=wire.SearchQuery("needle",mode,filter,1,None)
          for
            page <- search.query(f.other,query,f.config.apiOrigin)
            _ <- IO {
              assertEquals(page.total,1L);assertEquals(page.hits.map(_.artifact.artifactId),List(ready.id))
              assertEquals(page.hits.head.artifact.tags,input.tags.toList)
              assertEquals(page.hits.head.artifact.hostname,input.hostname)
              assertEquals(page.hits.head.policyId,"manure-metadata-paths-v2")
            }
            _ <- Vector(filter.copy(tags=List("Release")),filter.copy(hostname=Some("Host\u0000例")),filter.copy(projectPath=Some("/Project/𐀀"))).traverse_ { changed =>
              search.query(f.other,query.copy(filter=changed),f.config.apiOrigin).map(page => assertEquals(page.total,0L))
            }
            invalid <- search.query(f.other,query.copy(filter=filter.copy(tags=List("x","x"))),f.config.apiOrigin).attempt
            _ <- IO(assertEquals(invalid.left.toOption.collect { case error: DomainError => error.code },Some("bad-envelope")))
          yield ()
        }
        _ <- wire.SearchMode.all.traverse_ { mode =>
          val query=wire.SearchQuery("needle",mode,unfiltered,f.config.limits.maxListLimit,None)
          for
            page <- search.query(f.other,query,f.config.apiOrigin)
            _ <- IO {
              assertEquals(f.config.limits.maxListLimit,200)
              assertEquals(page.total,2L)
              assertEquals(page.hits.map(_.artifact.artifactId).toSet,Set(ready.id,excluded.id))
            }
            rejected <- search.query(f.other,query.copy(limit=query.limit+1),f.config.apiOrigin).attempt
            _ <- IO(assertEquals(rejected.left.toOption.collect { case error: DomainError => error.code },Some("bad-envelope")))
            // The limit bounds the hits of a page, not the count; which of two equal matches comes first is the store's.
            bounded <- search.query(f.other,query.copy(limit=1),f.config.apiOrigin)
            _ <- IO {
              assertEquals((bounded.hits.size,bounded.total),(1,2L))
              assert(bounded.hits.map(_.artifact.artifactId).toSet.subsetOf(Set(ready.id,excluded.id)))
            }
            expandedConfig=f.config.copy(limits=f.config.limits.copy(maxListLimit=201))
            expanded=SearchFixture.query(stores.search,f.lease,expandedConfig,f.auth,f.clock,projection,Some(embedding))
            larger <- expanded.query(f.other,query.copy(limit=201),f.config.apiOrigin)
            _ <- IO(assertEquals(larger.hits.map(_.artifact.artifactId).toSet,Set(ready.id,excluded.id)))
          yield ()
        }
        _ <- IO {
          val longTag="𐀀"*128
          val key=AttributeKey.parse(projection.tagKey(longTag))
          assertEquals(key.value.length,68)
          assert(projection.tagKey("release") != projection.tagKey("Release"))
        }
      yield ()
  }}

  test("semantic declares an in-scope unpublished artifact as pending; unavailability keeps its fixed reason") { run { f =>
      val configured=modelled(f.config)
      val stores=f.backend.stores(configured)
      val failing=new EmbeddingClient:
        def documents(values: List[String]): IO[List[List[Double]]] = IO.raiseError(new RuntimeException("provider detail"))
        def query(value: String): IO[List[Double]] = IO.raiseError(new RuntimeException("provider detail"))
      def search(client: Option[EmbeddingClient]): Search = SearchFixture.query(stores.search,f.lease,f.config,f.auth,f.clock,new SearchProjection(f.config),client)
      def query(mode: wire.SearchMode): wire.SearchQuery = wire.SearchQuery("needle",mode,unfiltered,10,None)
      def failure(result: Either[Throwable,wire.SearchPage]): Option[(String,Option[UnavailableReason])] =
        result.left.toOption.collect { case error: DomainError => (error.code,error.reason) }
      val input=named("needle")
      for
        a <- f.artifacts.init(f.identity,input)
        published <- f.artifacts.finish(f.identity,a.artifact.id)
        _ <- f.backend.bootstrap(configured) *> stores.metadata.transaction(_.put(published)) *> publish(stores)
        b <- f.artifacts.init(f.identity,input)
        unpublished <- f.artifacts.finish(f.identity,b.artifact.id)
        _ <- stores.metadata.transaction(_.put(unpublished))
        semantic <- search(Some(embedding)).query(f.other,query(wire.SearchMode.Semantic),f.config.apiOrigin)
        lexical <- search(Some(embedding)).query(f.other,query(wire.SearchMode.Lexical),f.config.apiOrigin)
        failed <- search(Some(failing)).query(f.other,query(wire.SearchMode.Hybrid),f.config.apiOrigin).attempt
        unconfigured <- search(None).query(f.other,query(wire.SearchMode.Semantic),f.config.apiOrigin).attempt
        _ <- IO {
          assertEquals(semantic.hits.map(_.artifact.artifactId),List(published.id))
          assertEquals(semantic.pending,1L)
          assertEquals(lexical.hits.map(_.artifact.artifactId).toSet,Set(published.id,unpublished.id))
          assertEquals(lexical.pending,0L)
          assertEquals(failure(failed),Some(("search-unavailable",Some(UnavailableReason.EmbeddingFailed))))
          assertEquals(failure(unconfigured),Some(("search-unavailable",Some(UnavailableReason.NotConfigured))))
        }
      yield ()
  }}

  test("all 32 supported tags can be combined with every other exact search filter") { run { f =>
      val tags=Vector.tabulate(MetadataRules.MaxTags)(i => "tag-" + i)
      val input=InitUpload("needle",ArtifactKind.Directory,Visibility.Internal,Vector.empty,None,tags,Some("host"),Some("/project"))
      val search=SearchFixture.query(f.search,f.lease,f.config,f.auth,f.clock,new SearchProjection(f.config),None)
      for
        initialized <- f.artifacts.init(f.identity,input)
        ready <- f.artifacts.finish(f.identity,initialized.artifact.id)
        page <- search.query(f.other,wire.SearchQuery("needle",wire.SearchMode.Lexical,
          wire.SearchFilter(Some(wire.Visibility.Internal),Some(wire.ArtifactKind.Directory),Some(f.identity.userId),tags.toList,input.hostname,input.projectPath),1,None),f.config.apiOrigin)
        _ <- IO { assertEquals(page.total,1L);assertEquals(page.hits.map(_.artifact.artifactId),List(ready.id)) }
      yield ()
  }}

  test("an artifact and its projection take effect together: it is found once ready, under its last committed content, and not after its deletion; a transaction that fails changes neither") { run { f =>
    val search=SearchFixture.query(f.search,f.lease,f.config,f.auth,f.clock,new SearchProjection(f.config),None)
    /** The artifacts a lexical query finds, each with the name its hit shows. */
    def found(text: String): IO[List[(String,String)]] =
      search.query(f.other,wire.SearchQuery(text,wire.SearchMode.Lexical,unfiltered,10,None),f.config.apiOrigin).map(_.hits.map(hit => (hit.artifact.artifactId,hit.artifact.name)))
    for
      initialized <- f.artifacts.init(f.identity,named("firstneedle"))
      id=initialized.artifact.id
      uploading <- found("firstneedle")
      ready <- f.artifacts.finish(f.identity,id)
      published <- found("firstneedle")
      failed <- f.metadata.transaction { tx => tx.put(ready.copy(name="abandonedneedle")); throw DomainError("unavailable") }.attempt
      afterFailure <- (found("firstneedle"),found("abandonedneedle"),f.artifacts.info(f.identity,id)).tupled
      _ <- f.artifacts.patch(f.identity,id,ArtifactPatch(Some("secondneedle"),None,TtlPatch.Unchanged))
      afterRename <- (found("firstneedle"),found("secondneedle"),f.search.transaction(_.snapshots(id).size)).tupled
      _ <- f.artifacts.delete(f.identity,id)
      afterDelete <- (found("secondneedle"),f.search.transaction(_.snapshots(id))).tupled
      _ <- IO {
        assertEquals(uploading,Nil)
        assertEquals(published,List((id,"firstneedle")))
        assert(failed.isLeft)
        assertEquals(afterFailure,(List((id,"firstneedle")),Nil,ready))
        // One snapshot for each version that was projected, kept while the artifact is stored.
        assertEquals(afterRename,(Nil,List((id,"secondneedle")),2))
        assertEquals(afterDelete,(Nil,Vector.empty))
      }
    yield ()
  }}

  test("an artifact is found until its expiry; at that instant itself it is no longer found") { run { f =>
    val search=SearchFixture.query(f.search,f.lease,f.config,f.auth,f.clock,new SearchProjection(f.config),None)
    val found=search.query(f.other,wire.SearchQuery("expiryneedle",wire.SearchMode.Lexical,unfiltered,10,None),f.config.apiOrigin).map(_.hits.map(_.artifact.artifactId))
    for
      initialized <- f.artifacts.init(f.identity,named("expiryneedle").copy(expiresInSeconds=Some(60)))
      ready <- f.artifacts.finish(f.identity,initialized.artifact.id)
      expiry=ready.expiresAtSeconds.get
      _ <- IO { f.clock.now = Math.nextDown(expiry) }
      before <- found
      _ <- IO { f.clock.now = expiry }
      at <- found
      _ <- IO { assertEquals(before,List(ready.id)); assertEquals(at,Nil) }
    yield ()
  }}

  test("a hit shows the artifact as its indexed version did: a renamed artifact keeps its published version in semantic results until the new one is published") { run { f =>
    val configured=modelled(f.config)
    val stores=f.backend.stores(configured)
    val projection=new SearchProjection(f.config)
    val search=SearchFixture.query(stores.search,f.lease,f.config,f.auth,f.clock,projection,Some(embedding))
    /** What a query in `mode` finds: for each hit its artifact, the name it shows and its version; and the pending count. */
    def found(mode: wire.SearchMode): IO[(List[(String,String,String)],Long)] =
      search.query(f.other,wire.SearchQuery("versionneedle",mode,unfiltered,10,None),f.config.apiOrigin)
        .map(page => (page.hits.map(hit => (hit.artifact.artifactId,hit.artifact.name,hit.sourceVersion)),page.pending))
    for
      gate <- Semaphore[IO](1L)
      // The service with the model configured: every ready artifact gets a job for the worker.
      artifacts=TestArtifacts(stores.metadata,f.payloads,f.config.limits,f.clock,f.auth,f.lease,gate,f.faults)
      _ <- f.backend.bootstrap(configured)
      initialized <- artifacts.init(f.identity,named("versionneedle early"))
      first <- artifacts.finish(f.identity,initialized.artifact.id)
      unpublished <- found(wire.SearchMode.Semantic)
      _ <- publish(stores)
      renamed <- artifacts.patch(f.identity,first.id,ArtifactPatch(Some("versionneedle late"),None,TtlPatch.Unchanged))
      second=renamed.artifact
      semantic <- found(wire.SearchMode.Semantic)
      hybrid <- found(wire.SearchMode.Hybrid)
      lexical <- found(wire.SearchMode.Lexical)
      _ <- publish(stores)
      republished <- found(wire.SearchMode.Semantic)
      _ <- IO {
        val (early,late)=((first.id,"versionneedle early",projection.version(first)),(first.id,"versionneedle late",projection.version(second)))
        assert(early._3 != late._3)
        assertEquals(unpublished,(Nil,1L))
        assertEquals(semantic,(List(early),1L))
        assertEquals(hybrid,(List(early),1L))
        assertEquals(lexical,(List(late),0L))
        assertEquals(republished,(List(late),0L))
      }
    yield ()
  }}

  test("start-up's reprojection changes no result and may be repeated; under a newly configured model it queues every artifact for the worker") { run { f =>
    val configured=modelled(f.config)
    val stores=f.backend.stores(configured)
    val before=SearchFixture.query(f.search,f.lease,f.config,f.auth,f.clock,new SearchProjection(f.config),None)
    val after=SearchFixture.query(stores.search,f.lease,f.config,f.auth,f.clock,new SearchProjection(f.config),Some(embedding))
    def page(search: Search,mode: wire.SearchMode): IO[wire.SearchPage] =
      search.query(f.other,wire.SearchQuery("startneedle",mode,unfiltered,10,None),f.config.apiOrigin)
    def ids(page: wire.SearchPage): Set[String] = page.hits.map(_.artifact.artifactId).toSet
    for
      first <- f.artifacts.init(f.identity,named("startneedle alpha")).flatMap(a => f.artifacts.finish(f.identity,a.artifact.id))
      second <- f.artifacts.init(f.identity,named("startneedle beta")).flatMap(a => f.artifacts.finish(f.identity,a.artifact.id))
      uploading <- f.artifacts.init(f.identity,named("startneedle gamma"))
      initial <- page(before,wire.SearchMode.Lexical)
      _ <- f.search.reproject() *> f.search.reproject()
      repeated <- page(before,wire.SearchMode.Lexical)
      // The service is started again with a model configured.
      _ <- f.backend.bootstrap(configured) *> stores.search.reproject()
      queued <- page(after,wire.SearchMode.Semantic)
      _ <- publish(stores)
      _ <- stores.search.reproject()
      published <- page(after,wire.SearchMode.Semantic)
      lexical <- page(after,wire.SearchMode.Lexical)
      stored <- f.metadata.transaction(_.artifacts(None,10))
      _ <- IO {
        assertEquals(ids(initial),Set(first.id,second.id))
        assertEquals(repeated,initial)
        assertEquals((queued.hits,queued.pending),(Nil,2L))
        assertEquals((ids(published),published.total,published.pending),(Set(first.id,second.id),2L,0L))
        assertEquals((ids(lexical),lexical.total),(Set(first.id,second.id),2L))
        assertEquals(stored.toSet,Set(first,second,uploading.artifact))
      }
    yield ()
  }}

  test("start-up brings a snapshot kept in an earlier form to the current one, and a hit of that version is delivered in the current form before and after") { run { f =>
    val projection=new SearchProjection(f.config)
    val search=SearchFixture.query(f.search,f.lease,f.config,f.auth,f.clock,projection,None)
    val delivered=search.query(f.other,wire.SearchQuery("formneedle",wire.SearchMode.Lexical,unfiltered,10,None),f.config.apiOrigin).map(_.hits.map(_.artifact))
    def decoded(metadata: String): wire.Artifact = CurrentWire.decode(wire.Artifact.codecJson,CurrentWire.parse(metadata))
    for
      initialized <- f.artifacts.init(f.identity,InitUpload("formneedle",ArtifactKind.Directory,Visibility.Internal,Vector.empty,None,Vector("kept"),Some("host"),Some("/project")))
      ready <- f.artifacts.finish(f.identity,initialized.artifact.id)
      version=projection.version(ready)
      current <- f.search.transaction(_.snapshot(ready.id,version)).map(_.get)
      // The form of a snapshot from before tags, hostname and project path existed.
      earlier=CurrentWire.parse(current).mapObject(_.remove("tags").remove("hostname").remove("projectPath")).noSpaces
      kept <- f.search.transaction { tx =>
        tx.replaceSnapshot(ready.id,version,earlier)
        tx.replaceSnapshot(ready.id,"0"*64,earlier) // A version without a snapshot gets none.
        tx.keepSnapshot(ready.id,version,current) // The first snapshot of a version stays.
        tx.snapshots(ready.id)
      }
      // A snapshot needs its artifact: the unit of work that keeps one for an unknown id fails as a whole.
      orphan <- f.search.transaction(_.keepSnapshot("f"*32,version,current)).attempt
      orphans <- f.search.transaction(_.snapshots("f"*32))
      before <- delivered
      _ <- f.search.reproject()
      upgraded <- f.search.transaction(_.snapshots(ready.id))
      after <- delivered
      _ <- f.search.reproject()
      repeated <- f.search.transaction(_.snapshots(ready.id))
      _ <- IO {
        val expected=projection.snapshot(ready).copy(tags=Nil,hostname=None,projectPath=None)
        assertEquals(decoded(current),projection.snapshot(ready))
        assertEquals(kept,Vector((version,earlier)))
        assert(orphan.isLeft)
        assertEquals(orphans,Vector.empty)
        assertEquals(before,List(expected))
        assertEquals(upgraded.map((v,metadata) => (v,decoded(metadata))),Vector((version,expected)))
        assert(upgraded.head._2 != earlier)
        assertEquals(after,List(expected))
        assertEquals(repeated,upgraded)
      }
    yield ()
  }}

  test("a manager whose id is 4096 bytes long publishes and is found under exactly that id as the creator, and finds what others published") { run { f =>
    val wide=java.util.Base64.getUrlEncoder.withoutPadding.encodeToString(
      (0 until 96).flatMap(i => java.security.MessageDigest.getInstance("SHA-256").digest(Exact.utf8(s"manure-wide-search-contract:$i"))).toArray)
    val token=SecretCodec.token()
    /** The artifacts of `creator` that `reader` finds, each with the creator its hit shows. */
    def found(search: Search,reader: Identity,creator: String): IO[List[(String,String)]] =
      search.query(reader,wire.SearchQuery("wideneedle",wire.SearchMode.Lexical,wire.SearchFilter(None,None,Some(creator),Nil,None,None),10,None),f.config.apiOrigin)
        .map(_.hits.map(hit => (hit.artifact.artifactId,hit.artifact.createdByUser)))
    for
      hash <- IO.blocking(java.nio.file.Files.writeString(f.rootPath.resolveSibling("wide.hash"),SecretCodec.sha256(token)+"\n"))
      config=f.config.copy(users=f.config.users :+ UserConfig(wide,"human",Vector(TokenRef("wide",hash)),""))
      auth=new Auth(config.users)
      identity=auth.authenticate(token).get
      stores=f.backend.stores(config)
      gate <- Semaphore[IO](1L)
      artifacts=TestArtifacts(stores.metadata,f.payloads,config.limits,f.clock,auth,f.lease,gate,f.faults)
      search=SearchFixture.query(stores.search,f.lease,config,auth,f.clock,new SearchProjection(config),None)
      // The service is started again with the wide manager configured.
      _ <- AccountFixture.accounts(stores.metadata,auth).initialize()
      own <- artifacts.init(identity,named("wideneedle own")).flatMap(a => artifacts.finish(identity,a.artifact.id))
      others <- artifacts.init(f.identity,named("wideneedle others")).flatMap(a => artifacts.finish(f.identity,a.artifact.id))
      byWide <- (found(search,identity,wide),found(search,identity,f.identity.userId)).tupled
      byOther <- found(search,f.other,wide)
      byDigest <- found(search,identity,SecretCodec.sha256(wide))
      _ <- IO {
        assertEquals(Exact.utf8(wide).length,4096)
        assertEquals((identity.userId,own.createdByUser),(wide,wide))
        assertEquals(byWide,(List((own.id,wide)),List((others.id,f.identity.userId))))
        assertEquals(byOther,List((own.id,wide)))
        assertEquals(byDigest,Nil) // The creator filter is the exact id, never a digest of it.
      }
    yield ()
  }}

/** In memory, lexical matching is by whole words and the semantic scan is always exact (see `MemoryMetadata`). */
  // ---- Units of work that only read (slice S2-PM, design 2.2). ----

  test("both units of a query only read; a query that meets a changed declared directory runs that unit again as one that may write, and finds what it found") { run { f =>
    val faults=new StoreFaults
    val search=SearchFixture.query(faults.search(f.search),f.lease,f.config,f.auth,f.clock,new SearchProjection(f.config),None)
    val file=f.config.users.find(_.id == f.identity.userId).get.passwordHashFile.get
    /** The artifacts a lexical query finds, and the kinds of the units it took. */
    def query: IO[(List[String],Vector[String])] = faults.units *>
      search.query(f.other,wire.SearchQuery("readneedle",wire.SearchMode.Lexical,unfiltered,10,None),f.config.apiOrigin)
        .flatMap(page => faults.units.map(units => (page.hits.map(_.artifact.artifactId),units)))
    for
      initialized <- f.artifacts.init(f.identity,named("readneedle"))
      ready <- f.artifacts.finish(f.identity,initialized.artifact.id)
      unchanged <- query
      _ <- IO.blocking(java.nio.file.Files.writeString(file,ponygirls.auth.Password.hash("replacement-password".toCharArray)+"\n"))
      changed <- query
      reconciled <- query
      _ <- IO {
        assertEquals(unchanged,(List(ready.id),Vector("search.read","search.read")))
        assertEquals(changed,(List(ready.id),Vector("search.read","search.transaction","search.read")))
        assertEquals(reconciled,unchanged)
      }
    yield ()
  }}

  test("the checked query distinguishes a store refusal, a closed retrieval reason and an unexpected fault") { run { f =>
    val faults = new StoreFaults
    val service = SearchFixture.service(f,faults.search(f.search))
    val query = service.query(f.other,wire.SearchQuery("faultneedle",wire.SearchMode.Lexical,unfiltered,10,None),f.config.apiOrigin)
    val retrieval = RetrievalError("private-code","private detail",Some(UnavailableReason.CapacityExceeded))
    val defect = new IllegalStateException("unexpected fault")
    for
      _ <- faults.fail("search",StoreFaults.unknown,FaultPoint.Refused,0)
      refused <- query
      _ <- faults.fail("search",retrieval,FaultPoint.Refused,1)
      unavailable <- query
      _ <- faults.fail("search",defect,FaultPoint.Refused,1)
      failed <- query.attempt
      _ <- IO {
        assertEquals(refused,Left(StoreFaults.unknown))
        assertEquals(unavailable,Left(DomainError("search-unavailable",retrieval.reason)))
        assertEquals(failed.left.toOption,Some(defect))
      }
    yield ()
  }}

  test("a password change during embedding invalidates the session at delivery; the rejected reconciliation commits nothing") { run { f =>
    val configured=modelled(f.config)
    val stores=f.backend.stores(configured)
    val accounts=AccountFixture.accounts(stores.metadata,f.auth)
    val file=f.config.users.find(_.id == f.identity.userId).get.passwordHashFile.get
    val rotating=new EmbeddingClient:
      def documents(values: List[String]): IO[List[List[Double]]] = embedding.documents(values)
      def query(value: String): IO[List[Double]] = IO.blocking {
        java.nio.file.Files.writeString(file,ponygirls.auth.Password.hash("rotated-password".toCharArray)+"\n")
      } *> embedding.query(value)
    val search=SearchFixture.query(stores.search,f.lease,f.config,f.auth,f.clock,new SearchProjection(f.config),Some(rotating))
    val query=wire.SearchQuery("rotationneedle",wire.SearchMode.Semantic,unfiltered,10,None)
    def reconciled: IO[Boolean] = stores.search.read(_.accounts.reconciled(f.auth.accountUsers))
    for
      _ <- f.backend.bootstrap(configured)
      (_,session) <- SignInAdmission.run(accounts.login(_,"owner","fixture-password",None))
      reader <- accounts.browser(session.secret).map(_.get)
      before <- reconciled
      refused <- search.query(reader,query,f.config.apiOrigin).attempt
      after <- reconciled
      _ <- search.query(f.identity,query.copy(mode=wire.SearchMode.Lexical),f.config.apiOrigin)
      committed <- reconciled
      _ <- IO {
        assertEquals(refused.left.toOption.collect { case error: DomainError => error.code },Some("unauthorized"))
        assertEquals((before,after,committed),(true,false,true))
      }
    yield ()
  }}

  // ---- The store's own failures at the indexing worker (slice S2-PM, design 2.1). ----

  test("the indexing worker over a store that fails its units: a unit of a claimed job refused for another writer is made again at once and the job is published; any other class ends the attempt and leaves the job to a later one; a refused claim costs the job nothing") { run { f =>
    val configured=modelled(f.config)
    val stores=f.backend.stores(configured)
    val faults=new StoreFaults
    val search=SearchFixture.query(stores.search,f.lease,f.config,f.auth,f.clock,new SearchProjection(f.config),Some(embedding))
    /** The artifacts a semantic query finds, and how many wait for the worker. */
    def found: IO[(Int,Long)] = search.query(f.other,wire.SearchQuery("faultneedle",wire.SearchMode.Semantic,unfiltered,10,None),f.config.apiOrigin)
      .map(page => (page.hits.size,page.pending))
    def raises[A](cause: Throwable,work: IO[A]): IO[Unit] = work.attempt.map(result => assertEquals(result.left.toOption,Some(cause)))
    val conflict=ponygirls.storage.StorageFailure(ponygirls.storage.StorageFailureClass.ConflictWithWriter,None)
    for
      now <- IO.realTimeInstant
      // This case injects unit failures, not elapsed back-off: the earlier failed jobs must remain pending when
      // the worker tries the next source, regardless of how long the intervening database operations took.
      worker = SearchFixture.worker(faults.search(stores.search).indexing,Some(embedding),configured.embedding,IO.pure(now))
      gate <- Semaphore[IO](1L)
      artifacts=TestArtifacts(stores.metadata,f.payloads,f.config.limits,f.clock,f.auth,f.lease,gate,f.faults)
      ready=(name: String) => artifacts.init(f.identity,named(name)).flatMap(initialized => artifacts.finish(f.identity,initialized.artifact.id))
      _ <- f.backend.bootstrap(configured)
      // One job as the worker makes it when nothing fails: its units, the last of which publishes.
      _ <- ready("faultneedle one")
      _ <- faults.units
      first <- worker.once()
      units <- faults.units.map(_.size)
      one <- found
      _ <- IO { assert(first && units >= 3,s"a job's units: $units"); assertEquals(one,(1,0L)) }
      // The publication is refused for another writer: made again at once, within the attempt.
      _ <- ready("faultneedle two")
      _ <- faults.fail("indexing",conflict,FaultPoint.Refused,units-1)
      second <- worker.once()
      begun <- faults.units.map(_.size)
      two <- found
      _ <- IO { assert(second); assertEquals(begun,units+1,"the refused unit was not made again once"); assertEquals(two,(2,0L)) }
      // Every other class at that unit ends the attempt: the job is not published by it, and is left to a later attempt.
      _ <- StoreFaults.classes.filterNot(_ == conflict).zipWithIndex.traverse_ { (cause,i) => for
        _ <- ready(s"faultneedle other $i")
        _ <- faults.fail("indexing",cause,FaultPoint.Refused,units-1)
        _ <- raises(cause,worker.once())
        left <- found
        _ <- IO(assertEquals(left,(2,(i+1).toLong),cause.getMessage))
      yield () }
      // A refused claim, whatever the class, gives the worker no job and costs the job nothing: the next claim takes it.
      _ <- ready("faultneedle claimed")
      _ <- StoreFaults.classes.traverse_(cause => faults.fail("indexing",cause,FaultPoint.Refused,0) *> raises(cause,worker.once()))
      claimed <- worker.once()
      last <- found
      _ <- IO { assert(claimed); assertEquals(last,(3,3L)) }
    yield ()
  }}

final class SearchMemorySuite extends SearchContract(MemoryLeg)
final class SearchPostgresSuite extends SearchContract(PostgresLeg)
