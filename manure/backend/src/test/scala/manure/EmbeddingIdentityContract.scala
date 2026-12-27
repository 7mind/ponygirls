package manure

import cats.effect.{Deferred,IO,Ref,Resource}
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import java.nio.file.Files
import java.sql.DriverManager
import java.util.Properties
import manure.{api => wire}
import munit.FunSuite
import ponygirls.auth.IndexingService
import ponygirls.retrieval.*
import ponygirls.retrieval.postgres.{ManifestAnnIndex,PostgresRetrieval,SemanticScan}
import ponygirls.runtime.JdbcDatabase
import ponygirls.storage.{StorageFailure,StorageFailureClass}
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*
import scala.util.Using

/** The embedding identity of the started service, on either store: `Main.resources`' start on PostgreSQL (the
  * production graph, with the interval of the binding's watch and the sink of the lines given by the case), the same
  * services and `Main.startup` over one `MemoryStore` in memory, against a controlled embedding service on the
  * loopback interface ([[ControlledEmbedding]]). Behaviour, not relevance: every text has the same vector.
  *
  * A case reads what a reader of the service is given (search pages, their hits' embedding space and publication),
  * what the embedding service was asked, the lines the start and the binding wrote, the binding's state and the
  * store's ledger of manifests.
  */
abstract class EmbeddingIdentityContract(leg: StoreLeg) extends FunSuite:
  protected val keyword = "identityneedle"
  /** The interval at which the cases' bindings ask their service, where production has 30 s
    * (`EmbeddingIdentityConfigSuite` holds the production values), and the bound of one such question. */
  protected val quick: SearchEmbedding.Watch = SearchEmbedding.Watch(100.millis,5.seconds)
  /** A watch that does not ask by itself within a case: what a binding then learns, it learns from a refused answer. */
  protected val idle: SearchEmbedding.Watch = SearchEmbedding.Watch(1.hour,5.seconds)
  /** An idle watch whose question a case holds back while another start runs: its bound is beyond that start's time
    * and within a case's own. */
  protected val patient: SearchEmbedding.Watch = SearchEmbedding.Watch(1.hour,20.seconds)
  private val pollPause = 50.millis
  /** How long a case waits for something the service does by itself (the watch's next question, a job whose back-off
    * of two seconds has passed): 15 s. */
  private val polls = 300
  private val modes = List(wire.SearchMode.Lexical,wire.SearchMode.Semantic,wire.SearchMode.Hybrid)
  private val vectorModes = List(wire.SearchMode.Semantic,wire.SearchMode.Hybrid)

  /** A manifest of the controlled model: its revision and its dimensions are what the cases change. */
  protected def manifest(revision: String,dimensions: Int): EmbeddingManifest =
    EmbeddingManifest(EmbeddingSpace("controlled-identity",revision,dimensions,false,"query:","doc:","cosine"),
      Some(ManifestDetails("Controlled identity","0"*64,"fixture runtime","float32","mean",512,4,List(3,2))))

  /** A deployment, the two managers, and what its starts and bindings wrote since a case last read it. */
  protected final class Scene(val deployment: Deployment,credential: String,written: Ref[IO,Vector[String]]):
    val config: Config = deployment.config
    private val auth = new Auth(config.users)
    val producer: Identity = auth.authenticate(deployment.ownerToken).get
    val reader: Identity = auth.authenticate(deployment.otherToken).get
    private def block(service: ControlledEmbedding,identity: EmbeddingIdentity): Config = config.copy(embedding=Some(EmbeddingSettings(
      EmbeddingTransport(service.operationUrl,credential,5.seconds,4096,16,1024,4096),identity,1,0,16,30,1.second)))
    /** The configuration whose embedding service reports its identity at `manifestUrl`. */
    def reportedAt(service: ControlledEmbedding,manifestUrl: String): Config = block(service,EmbeddingIdentity.Reported(manifestUrl))
    def reported(service: ControlledEmbedding): Config = reportedAt(service,service.manifestUrl)
    /** The configuration that declares `space` for the embedding operation of `service`. */
    def declared(service: ControlledEmbedding,space: EmbeddingSpace): Config = block(service,EmbeddingIdentity.Declared(space))
    def start(config: Config,watch: SearchEmbedding.Watch): Resource[IO,Started] = deployment.watching(config,watch,line => written.update(_ :+ line))
    /** The lines written since the last call, in their order. */
    def lines: IO[Vector[String]] = written.getAndSet(Vector.empty)
    /** The lines written since the last call of `lines`, left to be read by it. */
    def unread: IO[Vector[String]] = written.get
    def upload(s: Started,suffix: String): IO[Artifact] =
      s.artifacts.init(producer,InitUpload(s"$keyword $suffix",ArtifactKind.Directory,Visibility.Internal,Vector.empty,None,Vector.empty,None,None))
        .flatMap(draft => s.artifacts.finish(producer,draft.artifact.id))
    def search(s: Started,mode: wire.SearchMode): IO[wire.SearchPage] =
      s.search.query(reader,wire.SearchQuery(keyword,mode,wire.SearchFilter(None,None,None,Nil,None,None),20,None),config.apiOrigin)
    /** Runs the indexing worker until nothing is due; how many jobs it worked. */
    def drain(s: Started): IO[Int] = s.worker.once().flatMap(worked => if worked then drain(s).map(_ + 1) else IO.pure(0))
    def state(s: Started): IO[Option[IdentityState]] = s.embedding.binding.traverse(_.state)
    /** Projects one more source and leaves its indexing job unfinished: `service` refuses the embedding operation
      * from here on, so the one attempt fails and the job is returned with its back-off. */
    def unfinished(s: Started,service: ControlledEmbedding,suffix: String): IO[Artifact] = for
      _ <- service.refuse(true)
      held <- upload(s,suffix)
      attempt <- s.worker.once().attempt
      _ <- IO(assertEquals(attempt.left.toOption.collect { case error: RetrievalError => error.code },Some("model-http")))
    yield held
    /** Holds the next question for `service`'s manifest: the first effect ends when the question has arrived, the
      * second lets it be answered. */
    def held(service: ControlledEmbedding): IO[(IO[Unit],IO[Unit])] = for
      asking <- Deferred[IO,Unit]
      answer <- Deferred[IO,Unit]
      _ <- service.whenAsked(asking.complete(()) *> answer.get)
    yield (asking.get,answer.complete(()).void)
    def adoptions: IO[List[(EmbeddingManifest,ManifestSource)]] = deployment.store.manifests.map(_.map(adopted => (adopted.manifest,adopted.source)))

  /** The ports of a start with every unit of work counted while it is open. */
  private final class OpenUnits:
    private val open = new java.util.concurrent.atomic.AtomicInteger
    private val most = new java.util.concurrent.atomic.AtomicInteger
    /** How many units of work are open now, and the most that ever were at once. */
    def now: IO[Int] = IO(open.get)
    def peak: Int = most.get
    private def counted[A](unit: IO[A]): IO[A] =
      IO { most.accumulateAndGet(open.incrementAndGet(),math.max(_,_)); () }.bracket(_ => unit)(_ => IO { open.decrementAndGet(); () })
    private def metadata(underlying: Metadata): Metadata = new Metadata:
      def transaction[A](body: MetadataTxn => A): IO[A] = counted(underlying.transaction(body))
      override def read[A](body: MetadataReads => A): IO[A] = counted(underlying.read(body))
      override lazy val background: Metadata = metadata(underlying.background)
    private def search(underlying: SearchStore): SearchStore = new SearchStore:
      def transaction[A](body: SearchTxn => A): IO[A] = counted(underlying.transaction(body))
      override def read[A](body: SearchReads => A): IO[A] = counted(underlying.read(body))
      def indexing: RetrievalStore = underlying.indexing
      override def prepareIndex(): IO[Unit] = underlying.prepareIndex()
      def adopted(): IO[Option[AdoptedManifest]] = counted(underlying.adopted())
      def opening(opening: Option[IndexOpening]): IO[Unit] = underlying.opening(opening)
      def reproject(): IO[Unit] = counted(underlying.reproject())
    private def binding(underlying: RootBindingStore): RootBindingStore = new RootBindingStore:
      def observe(): IO[RootOwnershipState] = counted(underlying.observe())
      def migrate(): IO[Unit] = counted(underlying.migrate())
      def initialize(work: RootBindingUnit => Unit): IO[Unit] = counted(underlying.initialize(work))
    def over(stores: StartStores): StartStores = StartStores(metadata(stores.metadata),search(stores.search),binding(stores.binding))

  /** Every indexing job of the store as its rows hold it (id, profile, epoch, state), in the order of the ids, where
    * the leg can read them: PostgreSQL's rows. The in-memory index shows none of its rows: None. */
  protected def jobs(sc: Scene): IO[Option[Vector[(String,String,Long,String)]]]
  /** `before` with the one job that was not complete now complete: what the jobs are when that job, and no other,
    * was worked to its end. */
  private def completed(before: Option[Vector[(String,String,Long,String)]]): Option[Vector[(String,String,Long,String)]] =
    before.map(_.map((id,profile,epoch,state) => (id,profile,epoch,if state == "Queued" then "Complete" else state)))

  protected def scene(body: Scene => IO[Unit]): Unit = leg.deployment.use { deployment => for
    credential <- IO.blocking(Files.writeString(deployment.config.dataDir.getParent.resolve("embedding-credential"),""))
    written <- Ref.of[IO,Vector[String]](Vector.empty)
    _ <- body(new Scene(deployment,credential.toString,written))
  yield () }.unsafeRunSync()

  protected def eventually(what: String)(check: IO[Boolean]): IO[Unit] =
    def poll(left: Int): IO[Unit] = check.flatMap { happened =>
      if happened then IO.unit else if left == 0 then IO(fail(what + ": not within the bound of the wait")) else IO.sleep(pollPause) *> poll(left-1)
    }
    poll(polls)
  protected def line(event: ManifestEvent): String = "manure " + event.line
  private val embeddedAgain = "manure " + SearchEmbedding.EmbeddedAgain
  /** The hits of `page` are the artifacts `ids`, each found under the embedding space `space` (none for a lexical
    * page), and `pending` sources are still to be embedded. */
  protected def expect(page: wire.SearchPage,ids: Set[String],space: Option[String],pending: Long): Unit =
    assertEquals(page.hits.map(_.artifact.artifactId).toSet,ids)
    assertEquals(page.total,ids.size.toLong)
    assertEquals(page.hits.map(_.embeddingSpace).toSet,if ids.isEmpty then Set.empty else Set(space))
    assertEquals(page.pending,pending)
  protected def unavailable(result: Either[Throwable,wire.SearchPage]): Unit =
    assertEquals(result.left.toOption.collect { case error: DomainError => (error.code,error.reason) },Some(("search-unavailable",Some(UnavailableReason.EmbeddingFailed))))
  protected def refusal(result: Either[Throwable,Unit]): Option[String] = result.left.toOption.map(error => Main.failureLine(error)._2)
  private def failed(stage: String,code: String): Option[String] = Some(s"""manure failure stage=$stage code=$code error=RetrievalError message="$code"""")

  test("a first start with a reported identity adopts the manifest its service reports and embeds everything stored; a second start keeps it, queues no job and computes no vector") { scene { sc =>
    val first = manifest("v1",3)
    ControlledEmbedding.serving(first).use { service => val config = sc.reported(service); for
      // Stored while the service had no embedding service at all.
      stored <- sc.start(sc.config,quick).use(s => List("one","two").traverse(sc.upload(s,_)).map(_.map(_.id).toSet))
      nothing <- (sc.lines,service.asked).tupled
      _ <- IO(assertEquals(nothing,(Vector.empty,0)))
      before <- IO.realTimeInstant
      all <- sc.start(config,quick).use { s => for
        lines <- sc.lines
        after <- IO.realTimeInstant
        adopted <- sc.deployment.store.manifests
        state <- sc.state(s)
        _ <- IO {
          assertEquals(lines,Vector(line(ManifestEvent.Adopted(None,first))))
          assertEquals(adopted.map(a => (a.manifest,a.source)),List((first,ManifestSource.Reported)))
          assert(adopted.forall(a => !a.adoptedAt.isBefore(before.minusMillis(1)) && !a.adoptedAt.isAfter(after)),adopted.map(_.adoptedAt))
          assertEquals(s.embedding.binding.map(bound => (bound.manifest,bound.source)),Some((first,ManifestSource.Reported)))
          assert(state.exists(_.isInstanceOf[IdentityState.Verified]),state)
          assertEquals(s.search.modes,modes)
        }
        // The projection at start queued what was stored: nothing of it is embedded yet.
        _ <- vectorModes.traverse_(mode => sc.search(s,mode).map(expect(_,Set.empty,Some(first.id),2L)))
        _ <- sc.drain(s).map(assertEquals(_,2))
        later <- sc.upload(s,"three")
        _ <- sc.drain(s).map(assertEquals(_,1))
        _ <- vectorModes.traverse_(mode => sc.search(s,mode).map(expect(_,stored + later.id,Some(first.id),0L)))
        _ <- sc.search(s,wire.SearchMode.Lexical).map(expect(_,stored + later.id,None,0L))
        _ <- service.documents.map(texts => assertEquals(texts.sorted,Vector("one","three","two").map(suffix => s"$keyword $suffix")))
      yield stored + later.id }
      embedded <- service.documents
      _ <- sc.start(config,quick).use { s => for
        lines <- sc.lines
        _ <- IO(assertEquals(lines,Vector(line(ManifestEvent.Kept(first.id)))))
        _ <- sc.drain(s).map(assertEquals(_,0))
        _ <- vectorModes.traverse_(mode => sc.search(s,mode).map(expect(_,all,Some(first.id),0L)))
        _ <- service.documents.map(assertEquals(_,embedded))
        _ <- sc.adoptions.map(assertEquals(_,List((first,ManifestSource.Reported))))
      yield () }
    yield () }
  }}

  test("a start after the service's manifest changed, by its revision and then by its dimensions, adopts it: every source is embedded again, and until then semantic and hybrid answers hold what is embedded again and count the rest as pending") { scene { sc =>
    val first = manifest("v1",3)
    /** A start that finds `replaced` saved and `next` reported, over the two artifacts `ids`. */
    def switched(config: Config,service: ControlledEmbedding,ids: Set[String],replaced: EmbeddingManifest,next: EmbeddingManifest): IO[Unit] = for
      embedded <- service.documents.map(_.size)
      _ <- sc.lines
      _ <- sc.start(config,quick).use { s => for
        lines <- sc.lines
        _ <- IO(assertEquals(lines,Vector(line(ManifestEvent.Adopted(Some(replaced.id),next)),embeddedAgain)))
        // Nothing is embedded under the adopted manifest yet, and no hit of the earlier profile is given.
        _ <- vectorModes.traverse_(mode => sc.search(s,mode).map(expect(_,Set.empty,Some(next.id),2L)))
        _ <- sc.search(s,wire.SearchMode.Lexical).map(expect(_,ids,None,0L))
        _ <- s.worker.once().map(assert(_))
        halfway <- vectorModes.traverse(mode => sc.search(s,mode))
        _ <- IO(halfway.foreach { page =>
          assertEquals((page.hits.size,page.pending),(1,1L))
          assert(page.hits.forall(hit => ids(hit.artifact.artifactId) && hit.embeddingSpace.contains(next.id)),page.hits)
        })
        _ <- sc.drain(s).map(assertEquals(_,1))
        _ <- vectorModes.traverse_(mode => sc.search(s,mode).map(expect(_,ids,Some(next.id),0L)))
        _ <- service.documents.map(texts => assertEquals(texts.size,embedded+2))
      yield () }
    yield ()
    ControlledEmbedding.serving(first).use { service => val config = sc.reported(service); for
      ids <- sc.start(config,quick).use(s => List("one","two").traverse(sc.upload(s,_)).map(_.map(_.id).toSet).flatTap(_ => sc.drain(s).map(assertEquals(_,2))))
      revised = manifest("v2",3)
      _ <- service.serve(revised) *> switched(config,service,ids,first,revised)
      _ <- sc.adoptions.map(assertEquals(_,List(revised,first).map((_,ManifestSource.Reported))))
      shorter = manifest("v2",2)
      _ <- service.serve(shorter) *> switched(config,service,ids,revised,shorter)
      _ <- sc.adoptions.map(assertEquals(_,List(shorter,revised,first).map((_,ManifestSource.Reported))))
    yield () }
  }}

  test("a deployment that declared its identity switches to a service that reports the same seven values: nothing is embedded again and no job is superseded; a job that was unfinished is the job it was, and completes") { scene { sc =>
    val same = manifest("v1",3)
    val saved = EmbeddingManifest(same.space,None)
    ControlledEmbedding.serving(same).use { service => for
      found <- sc.start(sc.declared(service,same.space),quick).use { s => for
        lines <- sc.lines
        ids <- List("one","two").traverse(sc.upload(s,_)).map(_.map(_.id).toSet)
        _ <- sc.drain(s).map(assertEquals(_,2))
        state <- sc.state(s)
        _ <- IO {
          assertEquals(lines,Vector(line(ManifestEvent.Adopted(None,saved))))
          assertEquals((s.embedding.binding.map(bound => (bound.manifest,bound.source)),state),(Some((saved,ManifestSource.Declared)),Some(IdentityState.Declared)))
        }
        last <- sc.unfinished(s,service,"three")
      yield (ids,last.id) }
      (ids,last) = found
      embedded <- service.documents
      before <- jobs(sc)
      // A declared identity is asked nothing.
      _ <- service.asked.map(assertEquals(_,0))
      _ <- sc.adoptions.map(assertEquals(_,List((saved,ManifestSource.Declared))))
      _ <- IO(before.foreach(rows => assertEquals(rows.map(_._4).sorted,Vector("Complete","Complete","Queued"))))
      _ <- sc.start(sc.reported(service),quick).use { s => for
        lines <- sc.lines
        state <- sc.state(s)
        after <- jobs(sc)
        _ <- IO {
          assertEquals(lines,Vector(line(ManifestEvent.Kept(same.id))))
          assertEquals(s.embedding.binding.map(bound => (bound.manifest,bound.source)),Some((same,ManifestSource.Reported)))
          assert(state.exists(_.isInstanceOf[IdentityState.Verified]),state)
          // The start superseded no job and queued none: every job is the one it was, the unfinished one too.
          assertEquals(after,before)
        }
        _ <- service.refuse(false)
        _ <- vectorModes.traverse_(mode => sc.search(s,mode).map(expect(_,ids,Some(same.id),1L)))
        _ <- service.documents.map(assertEquals(_,embedded))
        _ <- eventually("the unfinished job is claimed again after its back-off")(s.worker.once())
        _ <- sc.drain(s).map(assertEquals(_,0))
        _ <- jobs(sc).map(assertEquals(_,completed(before)))
        _ <- vectorModes.traverse_(mode => sc.search(s,mode).map(expect(_,ids + last,Some(same.id),0L)))
        _ <- service.documents.map(assertEquals(_,embedded :+ s"$keyword three"))
      yield () }
      // Nothing is written for a manifest that is kept: the record is still the declared one.
      _ <- sc.adoptions.map(assertEquals(_,List((saved,ManifestSource.Declared))))
    yield () }
  }}

  test("the service unreachable at the start that switches from a declared identity to a reported one: the saved manifest stays bound unverified and no job is superseded; when the service answers, the binding is verified and the job that was unfinished completes") { scene { sc =>
    val same = manifest("v1",3)
    val saved = EmbeddingManifest(same.space,None)
    (ControlledEmbedding.serving(same),ControlledEmbedding.unreachable).tupled.use { (service,absent) => for
      found <- sc.start(sc.declared(service,same.space),quick).use { s => for
        ids <- List("one","two").traverse(sc.upload(s,_)).map(_.map(_.id).toSet)
        _ <- sc.drain(s).map(assertEquals(_,2))
        last <- sc.unfinished(s,service,"three")
      yield (ids,last.id) }
      (ids,last) = found
      before <- jobs(sc)
      _ <- IO(before.foreach(rows => assertEquals(rows.map(_._4).sorted,Vector("Complete","Complete","Queued"))))
      _ <- sc.lines
      _ <- sc.start(sc.reported(absent),quick).use { s => for
        lines <- sc.lines
        state <- sc.state(s)
        after <- jobs(sc)
        _ <- IO {
          assertEquals(lines,Vector(line(ManifestEvent.Unverified(same.id,"model-transport"))))
          assertEquals(s.embedding.binding.map(bound => (bound.manifest,bound.source)),Some((saved,ManifestSource.Reported)))
          assert(state.exists(_.isInstanceOf[IdentityState.Unverified]),state)
          // No profile was taken for "none": every job is the one it was, the unfinished one too.
          assertEquals(after,before)
        }
        _ <- sc.search(s,wire.SearchMode.Lexical).map(expect(_,ids + last,None,0L))
        _ <- vectorModes.traverse_(mode => sc.search(s,mode).attempt.map(unavailable))
        _ <- absent.serve(same)
        _ <- eventually("the binding verifies its manifest once the service answers")(sc.state(s).map(_.exists(_.isInstanceOf[IdentityState.Verified])))
        _ <- eventually("the binding's log tells that its manifest verified again")(sc.unread.map(_.nonEmpty))
        _ <- sc.lines.map(assertEquals(_,Vector(line(ManifestEvent.Restored(same.id)))))
        // What was published under the saved manifest is found, and the unfinished job is still to do.
        _ <- vectorModes.traverse_(mode => sc.search(s,mode).map(expect(_,ids,Some(same.id),1L)))
        _ <- eventually("the unfinished job is claimed again after its back-off")(s.worker.once())
        _ <- sc.drain(s).map(assertEquals(_,0))
        _ <- jobs(sc).map(assertEquals(_,completed(before)))
        _ <- vectorModes.traverse_(mode => sc.search(s,mode).map(expect(_,ids + last,Some(same.id),0L)))
        // The one text of the job that was unfinished, and nothing that was embedded before.
        _ <- absent.documents.map(assertEquals(_,Vector(s"$keyword three")))
      yield () }
      _ <- sc.adoptions.map(assertEquals(_,List((saved,ManifestSource.Declared))))
    yield () }
  }}

  test("nothing saved and no answer: the start fails model-identity-unknown and the service does not come up, whether its embedding service cannot be reached or publishes no manifest; the next start, which is answered, adopts") { scene { sc =>
    val first = manifest("v1",3)
    ControlledEmbedding.unreachable.use { service => val config = sc.reported(service); for
      unreached <- sc.start(config,quick).use(_ => IO.unit).attempt
      _ <- IO(assertEquals(refusal(unreached),failed("embedding","model-identity-unknown")))
      _ <- service.serve(first)
      unpublished <- sc.start(sc.reportedAt(service,service.elsewhereUrl),quick).use(_ => IO.unit).attempt
      _ <- IO(assertEquals(refusal(unpublished),failed("embedding","model-identity-unknown")))
      nothing <- (sc.lines,sc.adoptions).tupled
      _ <- IO(assertEquals(nothing,(Vector.empty,Nil)))
      _ <- sc.start(config,quick).use(s => sc.search(s,wire.SearchMode.Semantic).map(expect(_,Set.empty,Some(first.id),0L)))
      _ <- sc.lines.map(assertEquals(_,Vector(line(ManifestEvent.Adopted(None,first)))))
    yield () }
  }}

  test("a start whose embedding service answers what is no manifest goes on with the saved one, unverified; a credential that cannot be read fails the start itself") { scene { sc =>
    val first = manifest("v1",3)
    ControlledEmbedding.serving(first).use { service => val config = sc.reported(service); for
      id <- sc.start(config,quick).use(s => sc.upload(s,"one").map(_.id).flatTap(_ => sc.drain(s).map(assertEquals(_,1))))
      embedded <- service.documents
      _ <- sc.lines
      _ <- sc.start(sc.reportedAt(service,service.elsewhereUrl),quick).use { s => for
        lines <- sc.lines
        state <- sc.state(s)
        _ <- IO {
          assertEquals(lines,Vector(line(ManifestEvent.Unverified(first.id,"model-identity"))))
          assertEquals(s.embedding.binding.map(_.manifest),Some(first))
          assert(state.exists(_.isInstanceOf[IdentityState.Unverified]),state)
        }
        // The embedding operation answers under the bound manifest: nothing is queued, and what is published is found.
        _ <- sc.drain(s).map(assertEquals(_,0))
        _ <- vectorModes.traverse_(mode => sc.search(s,mode).map(expect(_,Set(id),Some(first.id),0L)))
      yield () }
      unreadable = config.copy(embedding=config.embedding.map(block => block.copy(transport=block.transport.copy(credentialFile=sc.config.dataDir.getParent.resolve("no-such-credential").toString))))
      refused <- sc.start(unreadable,quick).use(_ => IO.unit).attempt
      _ <- IO(assertEquals(refusal(refused),failed("embedding","config")))
      _ <- service.documents.map(assertEquals(_,embedded))
      _ <- sc.adoptions.map(assertEquals(_,List((first,ManifestSource.Reported))))
    yield () }
  }}

  test("an answer of another model is refused by its stamp while a server runs: the query is unavailable, the binding learns of the other manifest at once and holds; a restart adopts it") { scene { sc =>
    val first = manifest("v1",3)
    val other = manifest("v2",3)
    ControlledEmbedding.serving(first).use { service => val config = sc.reported(service); for
      ids <- sc.start(config,idle).use { s => for
        one <- sc.upload(s,"one")
        _ <- sc.drain(s).map(assertEquals(_,1))
        _ <- sc.lines
        counted <- (service.queries,service.documents).tupled
        _ <- service.serve(other)
        // The binding has not asked again: the query reaches the service, whose answer carries the other stamp.
        _ <- sc.search(s,wire.SearchMode.Semantic).attempt.map(unavailable)
        _ <- service.queries.map(assertEquals(_,counted._1+1))
        _ <- eventually("the binding learns of the other manifest from the refused answer")(sc.state(s).map {
          case Some(IdentityState.Changed(reported,_)) => reported == other
          case _ => false
        })
        _ <- eventually("the binding's log tells of the other manifest")(sc.unread.map(_.nonEmpty))
        _ <- sc.lines.map(assertEquals(_,Vector(line(ManifestEvent.Changed(first.id,other)))))
        // Held: neither a query nor an indexing attempt reaches the service now.
        two <- sc.upload(s,"two")
        attempt <- s.worker.once().attempt
        _ <- vectorModes.traverse_(mode => sc.search(s,mode).attempt.map(unavailable))
        after <- (service.queries,service.documents).tupled
        _ <- IO {
          assertEquals(attempt.left.toOption.collect { case error: RetrievalError => error.code },Some("model-identity"))
          assertEquals(after,(counted._1+1,counted._2))
          assertEquals(s.embedding.binding.map(_.manifest),Some(first))
        }
        _ <- sc.search(s,wire.SearchMode.Lexical).map(expect(_,Set(one.id,two.id),None,0L))
      yield Set(one.id,two.id) }
      _ <- sc.adoptions.map(assertEquals(_,List((first,ManifestSource.Reported))))
      _ <- sc.lines
      _ <- sc.start(config,idle).use { s => for
        lines <- sc.lines
        _ <- IO(assertEquals(lines,Vector(line(ManifestEvent.Adopted(Some(first.id),other)),embeddedAgain)))
        _ <- vectorModes.traverse_(mode => sc.search(s,mode).map(expect(_,Set.empty,Some(other.id),2L)))
        // The start queued a job for each under the adopted manifest, the returned one's among them.
        _ <- sc.drain(s).map(assertEquals(_,2))
        _ <- vectorModes.traverse_(mode => sc.search(s,mode).map(expect(_,ids,Some(other.id),0L)))
      yield () }
      _ <- sc.adoptions.map(assertEquals(_,List(other,first).map((_,ManifestSource.Reported))))
    yield () }
  }}

  test("while a server runs its embedding service reports another manifest: indexing attempts fail and are returned with their back-off, semantic and hybrid queries are unavailable, lexical ones answer, and what is published stays; when the service reports the bound manifest again, all of it works without a restart") { scene { sc =>
    val first = manifest("v1",3)
    val other = manifest("v1",2)
    ControlledEmbedding.serving(first).use { service => val config = sc.reported(service); sc.start(config,quick).use { s => for
      one <- sc.upload(s,"one")
      _ <- sc.drain(s).map(assertEquals(_,1))
      published <- vectorModes.traverse(mode => sc.search(s,mode).map(_.hits))
      _ <- sc.lines
      _ <- service.serve(other)
      _ <- eventually("the binding's watch learns of the other manifest")(sc.state(s).map {
        case Some(IdentityState.Changed(reported,_)) => reported == other
        case _ => false
      })
      _ <- eventually("the binding's log tells of the other manifest")(sc.unread.map(_.nonEmpty))
      _ <- sc.lines.map(assertEquals(_,Vector(line(ManifestEvent.Changed(first.id,other)))))
      counted <- (service.queries,service.documents).tupled
      two <- sc.upload(s,"two")
      attempt <- s.worker.once().attempt
      // Returned with its back-off: not due again at once.
      again <- s.worker.once()
      _ <- vectorModes.traverse_(mode => sc.search(s,mode).attempt.map(unavailable))
      held <- (service.queries,service.documents).tupled
      _ <- IO {
        assertEquals(attempt.left.toOption.collect { case error: RetrievalError => error.code },Some("model-identity"))
        assert(!again)
        assertEquals(held,counted)
      }
      _ <- sc.search(s,wire.SearchMode.Lexical).map(expect(_,Set(one.id,two.id),None,0L))
      _ <- service.serve(first)
      _ <- eventually("the binding's watch finds the bound manifest reported again")(sc.state(s).map(_.exists(_.isInstanceOf[IdentityState.Verified])))
      _ <- eventually("the binding's log tells that its manifest verified again")(sc.unread.map(_.nonEmpty))
      _ <- sc.lines.map(assertEquals(_,Vector(line(ManifestEvent.Restored(first.id)))))
      // The publication made before the hold is the one found: nothing embedded under the bound manifest was lost.
      kept <- vectorModes.traverse(mode => sc.search(s,mode))
      _ <- IO { assertEquals(kept.map(_.hits),published); assertEquals(kept.map(_.pending),List(1L,1L)) }
      _ <- eventually("the job that was returned with its back-off is claimed again")(s.worker.once())
      _ <- vectorModes.traverse_(mode => sc.search(s,mode).map(expect(_,Set(one.id,two.id),Some(first.id),0L)))
      _ <- sc.adoptions.map(assertEquals(_,List((first,ManifestSource.Reported))))
    yield () } }
  }}

  test("a declared identity goes through the same start: its adoption is recorded with its source, a start with the same declaration keeps it, and a changed declaration is adopted and everything embedded again") { scene { sc =>
    val first = EmbeddingManifest(manifest("v1",3).space,None)
    val second = EmbeddingManifest(manifest("v2",3).space,None)
    ControlledEmbedding.serving(manifest("v1",3)).use { service => for
      id <- sc.start(sc.declared(service,first.space),quick).use(s => sc.upload(s,"one").map(_.id).flatTap(_ => sc.drain(s).map(assertEquals(_,1))))
      _ <- sc.lines.map(assertEquals(_,Vector(line(ManifestEvent.Adopted(None,first)))))
      _ <- sc.start(sc.declared(service,first.space),quick).use(s => sc.drain(s).map(assertEquals(_,0)))
      _ <- sc.lines.map(assertEquals(_,Vector(line(ManifestEvent.Kept(first.id)))))
      _ <- sc.start(sc.declared(service,second.space),quick).use { s => for
        lines <- sc.lines
        state <- sc.state(s)
        _ <- IO {
          assertEquals(lines,Vector(line(ManifestEvent.Adopted(Some(first.id),second)),embeddedAgain))
          assertEquals(state,Some(IdentityState.Declared))
        }
        _ <- vectorModes.traverse_(mode => sc.search(s,mode).map(expect(_,Set.empty,Some(second.id),1L)))
        _ <- sc.drain(s).map(assertEquals(_,1))
        _ <- vectorModes.traverse_(mode => sc.search(s,mode).map(expect(_,Set(id),Some(second.id),0L)))
      yield () }
      _ <- sc.adoptions.map(assertEquals(_,List(second,first).map((_,ManifestSource.Declared))))
      // Nothing was ever asked of the service about its identity.
      _ <- service.asked.map(assertEquals(_,0))
    yield () }
  }}

  test("migrate asks nothing of the embedding service and adopts nothing, before a first start and after it") { scene { sc =>
    val first = manifest("v1",3)
    ControlledEmbedding.serving(first).use { service => val config = sc.reported(service); for
      _ <- sc.deployment.store.migrate(config,None)
      before <- (service.asked,sc.adoptions,sc.lines).tupled
      _ <- IO(assertEquals(before,(0,Nil,Vector.empty)))
      id <- sc.start(config,idle).use(s => sc.upload(s,"one").map(_.id).flatTap(_ => sc.drain(s).map(assertEquals(_,1))))
      asked <- service.asked
      // The start asked, once: its binding's watch does not ask within the case.
      _ <- IO(assertEquals(asked,1))
      _ <- sc.deployment.store.migrate(config,None)
      after <- (service.asked,sc.adoptions).tupled
      _ <- IO(assertEquals(after,(asked,List((first,ManifestSource.Reported)))))
      // The start after it finds what the one before it left: nothing is embedded again.
      _ <- sc.lines
      _ <- sc.start(config,idle).use(s => sc.drain(s).map(assertEquals(_,0)) *> sc.search(s,wire.SearchMode.Semantic).map(expect(_,Set(id),Some(first.id),0L)))
      _ <- sc.lines.map(assertEquals(_,Vector(line(ManifestEvent.Kept(first.id)))))
    yield () }
  }}

  test("a start that is refused for its payload root asks nothing of the embedding service and leaves the store as it was; so does one whose configuration names a manifest of another origin than the embedding operation, which its own check refuses") { scene { sc =>
    ControlledEmbedding.serving(manifest("v1",3)).use { service => for
      elsewhere <- sc.start(sc.reportedAt(service,"http://127.0.0.1:1/manifest"),quick).use(_ => IO.unit).attempt
      _ <- IO(assertEquals(elsewhere.left.toOption.collect { case error: RetrievalError => error.code },Some("config")))
      _ <- IO.blocking {
        Files.writeString(sc.config.dataDir.resolve("manure.db"),"legacy SQLite preserved bytes")
        Files.createDirectories(sc.config.dataDir.resolve("live/acknowledged"))
        Files.writeString(sc.config.dataDir.resolve("live/acknowledged/file"),"acknowledged payload")
      }
      refused <- sc.start(sc.reported(service),quick).use(_ => IO.unit).attempt
      untouched <- (service.asked,sc.deployment.store.pristine,sc.lines).tupled
      _ <- IO {
        assertEquals(refused.left.toOption.collect { case error: DomainError => error.code },Some("migration-required"))
        assertEquals(untouched,(0,true,Vector.empty))
      }
    yield () }
  }}

  /** Two starts from two payload roots on one store that has no binding: the one from `elsewhere`, whose service
    * reports `refused`, is held at its question until the other, whose service reports `kept`, is ready. The first
    * observed an unbound store and decided on the ledger as it read it; the unit of its binding then finds the
    * store bound to the other root. Its failure. */
  private def raced(sc: Scene,refused: EmbeddingManifest,service: ControlledEmbedding): IO[Either[Throwable,Unit]] =
    ControlledEmbedding.serving(refused).use { held => for
      elsewhere <- IO.blocking(Files.createDirectory(sc.config.dataDir.getParent.resolve("another-root")))
      question <- sc.held(held)
      first <- sc.start(sc.reported(held).copy(payloadDirectory=Some(elsewhere)),patient).use(_ => IO.unit).attempt.start
      _ <- question._1
      // The other start's services are wired by hand: a process has one pool of the production graph, which the
      // first start holds.
      result <- sc.deployment.store.startOver(sc.reported(service),identity,_ => IO.unit).use(_ => question._2 *> first.joinWithNever)
    yield result }

  test("two starts from two payload roots on one fresh store, the first held at its question until the second is ready: the first is refused for its root, and its manifest is not in the ledger") { scene { sc =>
    val kept = manifest("kept",3)
    ControlledEmbedding.serving(kept).use { service => for
      result <- raced(sc,manifest("refused",3),service)
      written <- (sc.adoptions,sc.lines).tupled
      _ <- IO {
        assertEquals(result.left.toOption.collect { case error: DomainError => error.code },Some("migration-required"))
        assertEquals(written,(List((kept,ManifestSource.Reported)),Vector.empty))
      }
    yield () }
  }}

  test("a start that is refused for its root in the unit of its binding leaves the ledger's history as it was, with an earlier adoption too: it would have adopted another manifest") { scene { sc =>
    val earlier = manifest("earlier",3)
    ControlledEmbedding.serving(earlier).use { service => for
      _ <- sc.start(sc.reported(service),quick).use(_ => IO.unit)
      before <- sc.deployment.store.manifests
      // As an administrator left it: the ledger holds an adoption, and the store is bound to no root.
      _ <- sc.deployment.store.unbind *> sc.lines
      result <- raced(sc,manifest("refused",3),service)
      after <- sc.deployment.store.manifests
      _ <- IO {
        assertEquals(result.left.toOption.collect { case error: DomainError => error.code },Some("migration-required"))
        assertEquals(after,before)
        assertEquals(before.map(adopted => (adopted.manifest,adopted.source)),List((earlier,ManifestSource.Reported)))
      }
    yield () }
  }}

  test("a start whose saved adoption was replaced while it asked its service fails conflict and writes nothing, whether it would have kept or adopted; the next start decides on what it finds") { scene { sc =>
    val first = manifest("v1",3)
    val second = manifest("v2",3)
    val meanwhile = manifest("meanwhile",3)
    ControlledEmbedding.serving(first).use { service => val config = sc.reported(service)
      /** A start that is held at its question while another start's adoption of `other` is recorded: its line. */
      def overtaken(other: EmbeddingManifest): IO[Option[String]] = for
        question <- sc.held(service)
        start <- sc.start(config,patient).use(_ => IO.unit).attempt.start
        _ <- question._1
        _ <- sc.deployment.store.adopt(other,ManifestSource.Reported)
        result <- question._2 *> start.joinWithNever
      yield refusal(result)
      for
        _ <- sc.start(config,quick).use(_ => IO.unit) *> sc.lines
        // It read `first` and is told `first`: kept, were the ledger still what it read.
        kept <- overtaken(meanwhile)
        _ <- sc.adoptions.map(assertEquals(_,List(meanwhile,first).map((_,ManifestSource.Reported))))
        // It read `meanwhile` and is told `second`: adopted, were the ledger still what it read.
        _ <- service.serve(second)
        adopted <- overtaken(first)
        written <- (sc.adoptions,sc.lines).tupled
        _ <- IO {
          assertEquals((kept,adopted),(failed("start","conflict"),failed("start","conflict")))
          assertEquals(written,(List(first,meanwhile,first).map((_,ManifestSource.Reported)),Vector.empty))
        }
        _ <- service.whenAsked(IO.unit)
        _ <- sc.start(config,quick).use(_ => IO.unit)
        _ <- sc.lines.map(assertEquals(_,Vector(line(ManifestEvent.Adopted(Some(first.id),second)),embeddedAgain)))
        _ <- sc.adoptions.map(assertEquals(_,List(second,first,meanwhile,first).map((_,ManifestSource.Reported))))
      yield ()
    }
  }}

  test("a start asks its embedding service what it serves once, with no unit of work of the store open") { scene { sc =>
    val units = new OpenUnits
    ControlledEmbedding.serving(manifest("v1",3)).use { service => for
      seen <- Ref.of[IO,Vector[Int]](Vector.empty)
      _ <- service.whenAsked(units.now.flatMap(open => seen.update(_ :+ open)))
      _ <- sc.deployment.store.startOver(sc.reported(service),units.over,_ => IO.unit).use(_ => IO.unit)
      asked <- seen.get
      // The start's units of work were counted: the one that read the ledger before the question, and those after it.
      _ <- IO { assertEquals(asked,Vector(0)); assert(units.peak > 0) }
    yield () }
  }}

  test("queries and the indexing worker share the one client of the binding, with the admission bounds of the block: while its one call is at the service, a query and an indexing attempt are refused without reaching it") { scene { sc =>
    val first = manifest("v1",3)
    ControlledEmbedding.serving(first).use { service => sc.start(sc.reported(service),idle).use { s => for
      _ <- sc.upload(s,"one")
      release <- service.suspend
      running <- sc.search(s,wire.SearchMode.Semantic).start
      _ <- eventually("the query is at the service")(service.queries.map(_ == 1))
      // One call at a time and none waiting (maxConcurrent 1, maxQueued 0): the next is model-busy.
      second <- sc.search(s,wire.SearchMode.Hybrid).attempt
      attempt <- s.worker.once().attempt
      reached <- (service.queries,service.documents).tupled
      _ <- release
      page <- running.joinWithNever
      _ <- IO {
        unavailable(second)
        assertEquals(attempt.left.toOption.collect { case error: RetrievalError => error.code },Some("model-busy"))
        assertEquals(reached,(1,Vector.empty))
        expect(page,Set.empty,Some(first.id),1L)
      }
    yield () } }
  }}

  test("a start that meets a failure of the store at the unit that reads the manifests' ledger, or at the unit of the binding that records its decision, ends with the stage and the failure's code: after a refused unit nothing is adopted, and an adoption whose answer was lost is the one the next start keeps") { scene { sc =>
    val first = manifest("v1",3)
    val faults = new StoreFaults
    ControlledEmbedding.serving(first).use { service => val config = sc.reported(service)
      /** A start whose next unit of `port` fails with `cause` at `point`: the line it ends with names `stage`. */
      def failing(port: String,stage: String,cause: StorageFailure,point: FaultPoint): IO[Unit] =
        faults.fail(port,cause,point,0) *>
          sc.deployment.store.startOver(config,s => StartStores(s.metadata,faults.search(s.search),faults.binding(s.binding)),_ => IO.unit).use(_ => IO.unit).attempt.map { result =>
            val code = cause.failureClass.code
            assertEquals(refusal(result),Some(s"""manure failure stage=$stage code=$code error=StorageFailure message="$code""""))
          }
      for
        // Every class at each: the read of the ledger is the embedding stage's, the unit of the binding no stage's.
        _ <- List(("manifests","embedding"),("initialize","start")).traverse_ { (port,stage) =>
          StorageFailureClass.values.toList.traverse_(failureClass => failing(port,stage,StorageFailure(failureClass,None),FaultPoint.Refused))
        }
        _ <- sc.adoptions.map(assertEquals(_,Nil))
        _ <- failing("initialize","start",StoreFaults.unknown,FaultPoint.AfterCommit)
        _ <- sc.adoptions.map(assertEquals(_,List((first,ManifestSource.Reported))))
        _ <- sc.lines
        _ <- sc.start(config,quick).use(s => sc.search(s,wire.SearchMode.Semantic).map(expect(_,Set.empty,Some(first.id),0L)))
        _ <- sc.lines.map(assertEquals(_,Vector(line(ManifestEvent.Kept(first.id)))))
      yield ()
    }
  }}

final class EmbeddingIdentityMemorySuite extends EmbeddingIdentityContract(MemoryLeg):
  protected def jobs(sc: Scene): IO[Option[Vector[(String,String,Long,String)]]] = IO.pure(None)
final class EmbeddingIdentityPostgresSuite extends EmbeddingIdentityContract(PostgresLeg):
  private def sql[A](sc: Scene)(body: java.sql.Connection => A): IO[A] = JdbcDatabase.resource(sc.config.database).use(_.transaction(body))
  protected def jobs(sc: Scene): IO[Option[Vector[(String,String,Long,String)]]] =
    sql(sc)(c => Some(Jdbc.rows(c,"SELECT id,profile,epoch,state FROM pony_retrieval_jobs ORDER BY id")(r => (r.getString(1),r.getString(2),r.getLong(3),r.getString(4)))))
  private def profiles(sc: Scene): IO[Long] = sql(sc)(c => Jdbc.rows(c,"SELECT count(*) FROM pony_retrieval_profiles")(_.getLong(1)).head)
  /** The rows of the index that hold jobs, accepted vectors, publications and their chunks, as PostgreSQL sends them:
    * equal exactly while none of them changed. */
  private def indexed(config: Config,tables: List[String]): IO[List[(String,Vector[String])]] = JdbcDatabase.resource(config.database).use(_.transaction { c =>
    tables.map(table => table -> Jdbc.rows(c,s"SELECT pg_catalog.record_send(t) FROM $table t")(r => SecretCodec.sha256(r.getBytes(1))).sorted)
  })
  private val published = List("pony_retrieval_generations","pony_retrieval_chunks","pony_retrieval_accepted")

  // PostgreSQL only: the rows are read with SQL.
  test("a start that binds the saved manifest unverified leaves every job, accepted vector, publication and chunk row as it was") { scene { sc =>
    val same = manifest("v1",3)
    val rows = "pony_retrieval_jobs" :: published
    (ControlledEmbedding.serving(same),ControlledEmbedding.unreachable).tupled.use { (service,absent) => for
      _ <- sc.start(sc.reported(service),quick).use(s => List("one","two").traverse_(sc.upload(s,_)) *> sc.drain(s).map(assertEquals(_,2)) *> sc.unfinished(s,service,"three"))
      before <- indexed(sc.config,rows)
      _ <- sc.start(sc.reported(absent),quick).use(s => sc.state(s).map(state => assert(state.exists(_.isInstanceOf[IdentityState.Unverified]),state)))
      after <- indexed(sc.config,rows)
      // Three jobs, one of them unfinished after its one attempt: its whole row is as it was, its fence and its back-off too.
      _ <- IO { assertEquals(after,before); assertEquals(before.map(_._2.size),List(3,2,2,2)) }
    yield () }
  }}

  // PostgreSQL only: an index that an earlier release built has no adoption recorded, which is arranged with SQL.
  test("a deployment whose index was built before adoptions were recorded adopts the manifest of the space it was built under, declared or reported, and embeds nothing again") { scene { sc =>
    val same = manifest("v1",3)
    val declared = EmbeddingManifest(same.space,None)
    def unrecorded: IO[Unit] = JdbcDatabase.resource(sc.config.database).use(_.transaction(c => Jdbc.exec(c,"DELETE FROM pony_retrieval_manifests"))).void
    ControlledEmbedding.serving(same).use { service => for
      ids <- sc.start(sc.declared(service,same.space),quick).use(s => List("one","two").traverse(sc.upload(s,_)).map(_.map(_.id).toSet).flatTap(_ => sc.drain(s).map(assertEquals(_,2))))
      embedded <- service.documents
      rows <- indexed(sc.config,"pony_retrieval_jobs" :: published)
      _ <- unrecorded *> sc.lines
      _ <- sc.start(sc.declared(service,same.space),quick).use(s => sc.drain(s).map(assertEquals(_,0)) *> sc.search(s,wire.SearchMode.Semantic).map(expect(_,ids,Some(same.id),0L)))
      _ <- sc.lines.map(assertEquals(_,Vector(line(ManifestEvent.Adopted(None,declared)))))
      _ <- sc.adoptions.map(assertEquals(_,List((declared,ManifestSource.Declared))))
      _ <- unrecorded
      _ <- sc.start(sc.reported(service),quick).use(s => sc.drain(s).map(assertEquals(_,0)) *> sc.search(s,wire.SearchMode.Semantic).map(expect(_,ids,Some(same.id),0L)))
      _ <- sc.lines.map(assertEquals(_,Vector(line(ManifestEvent.Adopted(None,same)))))
      _ <- sc.adoptions.map(assertEquals(_,List((same,ManifestSource.Reported))))
      after <- (service.documents,indexed(sc.config,"pony_retrieval_jobs" :: published)).tupled
      _ <- IO(assertEquals(after,(embedded,rows)))
    yield () }
  }}

  // PostgreSQL only: the profiles' rows are read and arranged with SQL.
  test("a start that is refused in the unit of its binding has registered no profile; one that fails in that unit after its adoption was written leaves no adoption: the unit is one") { scene { sc =>
    val first = manifest("v1",3)
    val profile = SearchProjection.profile(first)
    val namespace = java.util.Base64.getUrlEncoder.withoutPadding.encodeToString(Exact.utf8(PostgresSearch.Namespace))
    ControlledEmbedding.serving(first).use { service => val config = sc.reported(service); for
      // Refused for another start's adoption, on a store whose tables a start without an embedding service brought up.
      _ <- sc.start(sc.config,quick).use(_ => IO.unit)
      question <- sc.held(service)
      start <- sc.start(config,patient).use(_ => IO.unit).attempt.start
      _ <- question._1 *> sc.deployment.store.adopt(manifest("meanwhile",3),ManifestSource.Reported)
      overtaken <- question._2 *> start.joinWithNever
      registered <- profiles(sc)
      _ <- IO { assertEquals(refusal(overtaken),Some("""manure failure stage=start code=conflict error=RetrievalError message="conflict"""")); assertEquals(registered,0L) }
      // A row that the registration of the profile refuses, after the record of the adoption in the same unit.
      before <- sc.deployment.store.manifests
      _ <- service.whenAsked(IO.unit)
      _ <- sql(sc)(c => Jdbc.exec(c,"INSERT INTO pony_retrieval_profiles(namespace,id,space,descriptor,policy) VALUES(?,?,?,?,?)",namespace,profile.id,"another","another",Exact.utf8("another")))
      failed <- sc.start(config,quick).use(_ => IO.unit).attempt
      after <- sc.deployment.store.manifests
      _ <- IO { assertEquals(refusal(failed),Some("""manure failure stage=start code=config error=RetrievalError message="config"""")); assertEquals(after,before) }
      _ <- sql(sc)(c => Jdbc.exec(c,"DELETE FROM pony_retrieval_profiles"))
      _ <- sc.start(config,quick).use(_ => IO.unit)
      kept <- (sc.adoptions.map(_.headOption),profiles(sc)).tupled
      _ <- IO(assertEquals(kept,(Some((first,ManifestSource.Reported)),1L)))
    yield () }
  }}

  test("while the binding holds, an indexing attempt that fails writes no vector and no publication: the rows of what is published stay as they were") { scene { sc =>
    val first = manifest("v1",3)
    ControlledEmbedding.serving(first).use { service => sc.start(sc.reported(service),idle).use { s => for
      _ <- sc.upload(s,"one") *> sc.drain(s).map(assertEquals(_,1))
      before <- indexed(sc.config,published)
      _ <- service.serve(manifest("v2",3))
      _ <- sc.upload(s,"two")
      // The first attempt reaches the service and is refused by its stamp; the binding then holds the next.
      refusedByStamp <- s.worker.once().attempt
      _ <- eventually("the binding learns of the other manifest from the refused answer")(sc.state(s).map(_.exists(_.isInstanceOf[IdentityState.Changed])))
      _ <- eventually("the returned job is claimed again and held")(s.worker.once().attempt.map(_.isLeft))
      after <- indexed(sc.config,published)
      _ <- IO {
        assertEquals(refusedByStamp.left.toOption.collect { case error: RetrievalError => error.code },Some("model-identity"))
        assertEquals(after,before)
        assertEquals(before.map(_._2.size),List(1,1,1))
      }
    yield () } }
  }}

  /** A JDBC driver ahead of PostgreSQL's that keeps the text of every statement a connection prepares
    * (`AccountHttpPostgresSuite` has one that keeps the commits as well). */
  private final class Recorder extends java.sql.Driver:
    private val postgres = new org.postgresql.Driver
    val statements = new java.util.concurrent.ConcurrentLinkedQueue[String]
    def connect(url: String,info: java.util.Properties): java.sql.Connection = Option(postgres.connect(url,info)).map { opened =>
      classOf[java.sql.Connection].cast(java.lang.reflect.Proxy.newProxyInstance(getClass.getClassLoader,Array[Class[?]](classOf[java.sql.Connection]),(_,method,args) => {
        if method.getName == "prepareStatement" then statements.add(args(0).toString)
        try method.invoke(opened,(if args == null then Array.empty[AnyRef] else args)*) catch case failure: java.lang.reflect.InvocationTargetException => throw failure.getCause
      }))
    }.orNull
    def acceptsURL(url: String): Boolean = postgres.acceptsURL(url)
    def getPropertyInfo(url: String,info: java.util.Properties): Array[java.sql.DriverPropertyInfo] = postgres.getPropertyInfo(url,info)
    def getMajorVersion: Int = postgres.getMajorVersion
    def getMinorVersion: Int = postgres.getMinorVersion
    def jdbcCompliant: Boolean = postgres.jdbcCompliant
    def getParentLogger: java.util.logging.Logger = postgres.getParentLogger
  /** `body` with the recorder ahead of the registered PostgreSQL driver: a pool opened meanwhile opens its
    * connections through it. */
  private def recording(body: Recorder => Unit): Unit =
    val recorder = new Recorder
    val registered = java.sql.DriverManager.getDrivers.asScala.toVector.filter(_.isInstanceOf[org.postgresql.Driver])
    registered.foreach(java.sql.DriverManager.deregisterDriver)
    java.sql.DriverManager.registerDriver(recorder)
    registered.foreach(java.sql.DriverManager.registerDriver)
    try body(recorder) finally java.sql.DriverManager.deregisterDriver(recorder)
  /** Approximate-path statements, in send order: a bounded scope count, an HNSW setting, or a walk ordered by
    * the index expression. The Direct adaptive page sends the scan choice and the walk in the same statement. */
  private def approximate(statements: Vector[String]): Vector[String] = statements.flatMap { sql =>
    if sql.contains("l2_normalize(") then Some(if sql.contains("scan_choice AS MATERIALIZED(") then "count+index" else "index")
    else if sql.contains(") bounded") then Some("count")
    else if sql.contains("hnsw.") then Some("setting")
    else None
  }

  // PostgreSQL only: the statements a search sends are recorded. Beside them the control: the question the service
  // asks its index, asked of the shared index's adaptive scan at bound 0. The prepared page contains both legs,
  // so before provisioning, each control query must refuse because the ANN index is absent. Once provisioned,
  // the same queries send four settings and one page combining the bounded count and the walk. The service's
  // trace is compared with this confirmed approximate path.
  // The two sendings are also compared in what they send through the index's chunks, which is every statement that
  // names their table (the index's rule gate names it in each statement of the index, the read of a hit too):
  // beside its path the control sends what the service sends beside its one ranked page, statement for statement,
  // each taken once. The control is therefore the index's part of `Search.query` in one unit of work: the page,
  // then the read of each hit; the hits are those of an exact read of the same question through the service's own
  // constructor, made before the recording.
  test("a semantic and a hybrid search of the started service read the index's chunks by one ranked page each: no count chooses a scan, and no setting and no statement is of the vector index") { recording { recorder => scene { sc =>
    val served = manifest("v1",3)
    val walked = Vector("setting","setting","setting","setting","count+index")
    /** `read`, with the statements prepared from its beginning to its end. */
    def sent[A](read: IO[A]): IO[(A,Vector[String])] = IO(recorder.statements.clear()) *> read.map(_ -> recorder.statements.asScala.toVector)
    ControlledEmbedding.serving(served).use { service => sc.start(sc.reported(service),idle).use { s => for
      ids <- List("one","two").traverse(sc.upload(s,_)).map(_.map(_.id).toSet)
      _ <- sc.drain(s).map(assertEquals(_,2))
      adaptive = new PostgresRetrieval(PostgresSearch.Namespace,Some(SearchProjection.profile(served)),IndexingService.Manure,sc.config.indexingPolicy,SemanticScan.Adaptive(0))
      now <- IO.realTimeInstant
      // The queries of `Search.query` for the reader, and the one vector the controlled service gives every text.
      queries = List(RetrievalMode.Semantic,RetrievalMode.Hybrid).map(mode =>
        RetrievalQuery(Principals.one(ManagementSearchPrincipal.all.value),keyword,mode,Vector.empty,false,0,20,EpochSeconds.fromInstant(now)))
      vector = Some(List(1.0,0.0,0.0))
      _ <- queries.traverse_ { query =>
        sql(sc)(c => adaptive.reads(c).search(query,vector)).attempt.map {
          case Left(refused: RetrievalError) =>
            assertEquals(refused.code,"config")
            assertEquals(refused.getCause,ManifestAnnIndex.NotReady(ManifestAnnIndex.State.Absent))
          case Left(unexpected) => throw unexpected
          case Right(_) => fail(s"the ${query.mode} adaptive control answered without the Direct ANN index")
        }
      }
      // The concurrent build needs an autocommit connection; keep the scene's configured JDBC bounds.
      _ <- IO.blocking {
        val db = sc.config.database
        val limits = db.limits
        val properties = new Properties
        properties.setProperty("user",db.user)
        properties.setProperty("password",Files.readString(db.passwordFile).stripSuffix("\n"))
        properties.setProperty("loginTimeout",limits.connectTimeout.toSeconds.toString)
        properties.setProperty("socketTimeout",limits.socketTimeout.toSeconds.toString)
        properties.setProperty("options",s"-c statement_timeout=${limits.statementTimeout.toMillis} -c lock_timeout=${limits.lockTimeout.toMillis}")
        Using.resource(DriverManager.getConnection(db.jdbcUrl,properties)) { c =>
          Using.resource(c.createStatement())(_.execute(ManifestAnnIndex.buildSql(served.space.dimensions)))
        }
      }
      found <- List(wire.SearchMode.Semantic,wire.SearchMode.Hybrid).traverse(mode => sent(sc.search(s,mode)))
      exact = PostgresSearch.retrieval(sc.config.indexingPolicy,Some(SearchProjection.profile(served)))
      overTheIndex <- queries.traverse(query => sql(sc)(c => exact.reads(c).search(query,vector).hits).flatMap(hits =>
        sent(sql(sc) { c => val view = adaptive.reads(c); (view.search(query,vector),hits.map(view.visible(query,_))) })))
      _ <- IO {
        /** Those of `statements` that name the table of the index's chunks. */
        def chunks(statements: Vector[String]): Vector[String] = statements.filter(_.contains("pony_retrieval_chunks"))
        overTheIndex.foreach((_,statements) => assertEquals(approximate(statements),walked,"the control: the adaptive scan above its bound"))
        found.zip(overTheIndex).foreach { case ((page,statements),(_,control)) =>
          expect(page,ids,Some(served.id),0L)
          assertEquals(approximate(statements),Vector.empty,"the statements of the index's approximate path")
          val beside = chunks(control).filter(sql => approximate(Vector(sql)).isEmpty)
          val (shared,own) = chunks(statements).partition(beside.contains)
          assertEquals(own.size,1,"the statements through the index's chunks that the control does not send beside its path: a read by meaning sends one ranked page")
          assertEquals(shared.toSet,beside.toSet,"the statements through the index's chunks beside the ranked page: those the control sends beside its path")
        }
      }
    yield () } }
  }}}
