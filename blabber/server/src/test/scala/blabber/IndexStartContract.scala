package blabber

import blabber.application.PostLimiter
import blabber.domain.{Caller, ConfigFault, FaultCode}
import blabber.retrieval.{Labels, SearchIndex}
import blabber.storage.{BlabberStorage, SearchSource, StoreOpening}
import blabber.support.*
import blabber.support.Fixtures.{Alice, MainRoom, Projection, limits}
import blabber.support.ManifestServer.{CutDimensions, DocumentPrefix, NativeDimensions, QueryPrefix}
import cats.effect.{IO, Ref, Resource}
import cats.syntax.all.*
import java.nio.file.Path
import java.time.Instant
import java.time.temporal.ChronoUnit
import ponygirls.retrieval.*
import scala.concurrent.duration.*

/** The start of a server's index with an embedding endpoint, on a store ([[IndexStart]], the code `Main` starts
  * with): the store's own record of adopted manifests, the real embedding service over HTTP against a controlled
  * one on a loopback port ([[ManifestServer]]), the storage the start builds, the library's worker as the start
  * makes it and the search service over the start's query client. A case is a store of its own and one process
  * after another on it, each from its start to its end, as a server that is started, stopped and started again.
  *
  * The watch of a reported identity has a short interval here, given through the start's timing
  * ([[IndexStartContract.Timing]]); `ConfigSuite` holds the production timing. No case asserts when the watch asks:
  * a case waits for the state the binding reaches by itself. */
abstract class IndexStartContract extends ChatSuite {
  import IndexStartContract.*
  protected def label: String
  /** A store of the case's own, which outlives the processes of the case. */
  protected def store: Resource[IO, Store]

  private val temp = new TempPaths
  override def afterEach(context: AfterEach): Unit = try temp.release() finally super.afterEach(context)
  /** An empty credential file: the controlled service asks for no authentication. */
  private def credential(): Path = temp.file("blabber-embedding-credential", "")
  private def check(name: String)(body: (Store, ManifestServer) => IO[Unit]): Unit =
    test(s"$name [$label]")(run(store.use(held => ManifestServer.resource.use(server => body(held, server)))))

  private val First = ManifestServer.manifest("checkpoint-1", NativeDimensions)
  private val Second = ManifestServer.manifest("checkpoint-2", NativeDimensions)
  private val Cut = ManifestServer.manifest("checkpoint-2", CutDimensions)
  /** The manifest of a configuration that declares the space of [[First]]: without details. */
  private val FirstDeclared = EmbeddingManifest(First.space, None)
  /** The example configuration's worker and admission settings. */
  private val BatchSize = 4
  private def retrieval(embedding: Option[EmbeddingConfig]): RetrievalConfig =
    RetrievalConfig(Projection, embedding, maxConcurrent = 2, maxQueued = 8, batchSize = BatchSize, leaseSeconds = 120, pollInterval = 500.millis)
  private def reported(server: ManifestServer): Option[EmbeddingConfig] = Some(EmbeddingConfig.Reported(server.transport(credential()), server.manifestUrl))
  private def declared(server: ManifestServer): Option[EmbeddingConfig] =
    Some(EmbeddingConfig.Declared(ManifestServer.declared(server.operationUrl, credential(), First.space)))

  /** One process of a case, from its start on: the index its start opened, the services over it, the worker the
    * start made on the world's clock, what its log was told, and the time of the start's clock. */
  private final class Serving(val index: Indexed, val world: World, val worker: Option[IndexingWorker], lines: Ref[IO, Vector[String]], val at: Instant) {
    def said: IO[Vector[String]] = lines.get
    def binding: BoundEmbedding = index.embedding.getOrElse(fail("the start bound no embedding service")).binding
    private def working: IndexingWorker = worker.getOrElse(fail("the start made no worker"))
    def once: IO[Boolean] = working.once
    /** Runs the worker until no job is due; how many it completed. */
    def drain: IO[Int] = once.flatMap(worked => if (worked) drain.map(_ + 1) else IO.pure(0))
  }
  /** The start of a process on `process` under `embedding`, as `Main` builds it, but for its timing and its log;
    * its clock stands at `at`. */
  private def start(process: Process, embedding: Option[EmbeddingConfig], lines: Ref[IO, Vector[String]], at: Instant): IndexStart =
    new IndexStart(process.opening, retrieval(embedding), Timing, IO.pure(at), line => lines.update(_ :+ line), Staged.named)
  /** A process on the store, started by the start code and serving until `body` ends: the layout, the open index,
    * the services, the projection at start, then `body`. The service's clock starts at the time of the run (the
    * library judges a lease by the real clock). */
  private def serving[A](held: Store, embedding: Option[EmbeddingConfig])(body: Serving => IO[A]): IO[A] = held.process.use { process =>
    for {
      at <- IO.realTimeInstant.map(_.truncatedTo(ChronoUnit.MILLIS))
      lines <- Ref.of[IO, Vector[String]](Vector.empty)
      answer <- Resource.eval(start(process, embedding, lines, at).layout).flatMap(_.opened).use { index =>
        for {
          world <- World.create(index.storage.chat, index.storage.background, limits, PostLimiter.Capacity, othersDirectAllowed = true,
            SearchSetup(index.queries, CandidatePolicy.candidatesPerLeg, Projection), at)
          _ <- index.project(world.reproject)
          answer <- body(new Serving(index, world, index.worker(world.time.now), lines, at))
        } yield answer
      }
    } yield answer
  }
  /** What a start that failed raised: the stage and the failure; a start that succeeded fails the case. */
  private def refused(held: Store, embedding: Option[EmbeddingConfig]): IO[Staged] = serving(held, embedding)(_ => IO.unit).attempt.map {
    case Left(staged: Staged) => staged
    case other => fail(s"the start was not refused: $other")
  }

  private val meaning = Vector(RetrievalMode.Semantic, RetrievalMode.Hybrid)
  /** What `caller` gets for the common word by meaning, in each of the two modes: the sequences found, the total and
    * the pending count. */
  private def answers(world: World, caller: Caller = Alice): IO[Vector[(Set[Int], Long, Long)]] =
    meaning.traverse(mode => world.find(caller, Common, mode).map(page => (page.hits.map(_.message.seq).toSet, page.total, page.pending)))
  private def all(found: Set[Int], total: Long, pending: Long): Vector[(Set[Int], Long, Long)] = Vector.fill(meaning.size)((found, total, pending))
  /** The index's own answer to a semantic query of the room, with the vector of the common word under `manifest`:
    * each hit with the embedding space it was built from. */
  private def ranked(serving: Serving, manifest: EmbeddingManifest): IO[List[(String, Option[String])]] = serving.world.time.now.flatMap { now =>
    val query = RetrievalQuery(Principals.one(Labels.room(MainRoom)), Common, RetrievalMode.Semantic, Vector.empty, includeArchived = true, 0, 10, EpochSeconds.fromInstant(now))
    serving.index.storage.chat.read(_.searchIndex(query, Some(ManifestServer.vector(Common, manifest.space.dimensions)))).map(_.hits.map(hit => hit.id -> hit.embeddingSpace))
  }
  private def verified(state: IdentityState): Boolean = state match { case _: IdentityState.Verified => true; case _ => false }
  private def unverified(state: IdentityState): Boolean = state match { case _: IdentityState.Unverified => true; case _ => false }
  private def attached(serving: Serving): IO[Unit] = serving.world.attach(Alice, Session, "api").void
  private def posted(serving: Serving, body: String): IO[Unit] = serving.world.post(Alice, Session, body).void

  check("a host's in-process provider opens only a declared identity, serves both clients and is released on a failed serving scope") { (held, server) =>
    val transport = server.transport(credential())
    val settings = DummyEmbeddingSettings(NativeDimensions, transport.endpoint(First.space).limits)
    val configured = Some(EmbeddingConfig.Declared(transport.endpoint(settings.space)))
    val stop = new IllegalStateException("synthetic failure after serving")
    for {
      lines <- Ref.of[IO, Vector[String]](Vector.empty)
      acquired <- Ref.of[IO, Int](0)
      released <- Ref.of[IO, Int](0)
      provider = Resource.make(acquired.update(_ + 1) *> DummyEmbeddingService.declared(settings))(_ => released.update(_ + 1))
      at <- IO.realTimeInstant.map(_.truncatedTo(ChronoUnit.MILLIS))
      open = (embedding: Option[EmbeddingConfig]) => held.process.evalMap(start(_, embedding, lines, at).layout).flatMap(_.openedDeclared(provider))
      _ <- List(None, reported(server)).traverse_ { other =>
        open(other).use(_ => IO.unit).attempt.map(result => assert(result.left.exists(_.isInstanceOf[ConfigFault])))
      }
      before <- (acquired.get, released.get, held.history).tupled
      _ = assertEquals(before, (0, 0, Nil))
      result <- open(configured).use { index => for {
        world <- World.create(index.storage.chat, index.storage.background, limits, PostLimiter.Capacity, othersDirectAllowed = true,
          SearchSetup(index.queries, CandidatePolicy.candidatesPerLeg, Projection), at)
        _ <- index.project(world.reproject)
        serving = new Serving(index, world, index.worker(world.time.now), lines, at)
        _ <- attached(serving) *> posted(serving, Common)
        done <- serving.drain
        found <- answers(world)
        active <- (acquired.get, released.get).tupled
        _ = assertEquals((done, found, active), (1, all(Set(1), 1L, 0L), (1, 0)))
        _ <- IO.raiseError[Unit](stop)
      } yield () }.attempt
      after <- (acquired.get, released.get, held.history.map(_.map(_.manifest.space)), server.questions, server.received).tupled
      _ = assertEquals(result, Left(stop))
      _ = assertEquals(after, (1, 1, List(settings.space), 0, Vector.empty))
    } yield ()
  }

  check("a first start with a reported identity adopts the manifest the service reports, embeds every message the store holds under it, and semantic and hybrid search find them; a second start under the same manifest keeps it, queues no job and asks the service for no vector") { (held, server) =>
    for {
      // A run without an endpoint: two messages, found by words, and nothing of an identity.
      _ <- serving(held, None) { s => for {
        _ <- attached(s) *> posted(s, Kestrel) *> posted(s, Osprey)
        lexical <- s.world.find(Alice, Common)
        said <- s.said
        saved <- held.history
        _ = assertEquals((lexical.total, s.index.embedding.isEmpty, s.worker.isEmpty, s.world.search.capabilities.modes, said, saved),
          (2L, true, true, Vector(RetrievalMode.Lexical), Vector.empty, Nil))
      } yield () }
      _ <- server.serve(First)
      adopted <- serving(held, reported(server)) { s => for {
        said <- s.said
        saved <- held.history
        state <- s.binding.state
        _ = assertEquals((said, saved), (Vector(ManifestEvent.Adopted(None, First).line), List(AdoptedManifest(First, ManifestSource.Reported, s.at))))
        _ = assertEquals((s.binding.manifest, s.binding.source, state), (First, ManifestSource.Reported, IdentityState.Verified(s.at)))
        before <- answers(s.world)
        embedded <- s.drain
        after <- answers(s.world)
        documents <- server.received(DocumentPrefix)
        queries <- server.received(QueryPrefix)
        _ = assertEquals((before, embedded, after), (all(Set.empty, 0L, 2L), 2, all(Set(1, 2), 2L, 0L)))
        // Each body once, under the manifest's document prefix; each query under its query prefix.
        _ = assertEquals((documents, queries.distinct), (Vector(Kestrel, Osprey), Vector(Common)))
      } yield s.at }
      sent <- server.received(DocumentPrefix)
      jobs <- held.jobs
      _ <- serving(held, reported(server)) { s => for {
        said <- s.said
        saved <- held.history
        idle <- s.once
        after <- answers(s.world)
        jobsNow <- held.jobs
        sentNow <- server.received(DocumentPrefix)
        _ = assertEquals((said, saved), (Vector(ManifestEvent.Kept(First.id).line), List(AdoptedManifest(First, ManifestSource.Reported, adopted))))
        _ = assertEquals((idle, jobsNow == jobs, sentNow, after), (false, true, sent, all(Set(1, 2), 2L, 0L)))
      } yield () }
    } yield ()
  }

  check("a start after the service's manifest changed, in its revision and then in its dimensions, adopts the reported one and embeds every source again: until a source is embedded again semantic and hybrid search count it as pending and the index ranks no vector of the earlier manifest; the record holds every adoption") { (held, server) =>
    def changed(next: EmbeddingManifest, earlier: List[EmbeddingManifest]): IO[Unit] = server.serve(next) *> held.jobs.flatMap(jobsBefore => serving(held, reported(server)) { s => for {
      said <- s.said
      saved <- held.history
      jobsQueued <- held.jobs
      earlierVectors <- held.published
      sentBefore <- server.received(DocumentPrefix)
      before <- answers(s.world)
      rankedBefore <- ranked(s, next)
      one <- s.once
      between <- answers(s.world)
      rankedBetween <- ranked(s, next)
      rest <- s.drain
      after <- answers(s.world)
      rankedAfter <- ranked(s, next)
      sentAfter <- server.received(DocumentPrefix)
      _ = assertEquals(said, Vector(ManifestEvent.Adopted(earlier.headOption.map(_.id), next).line, IndexStart.embeddedAgain(2)))
      _ = assertEquals(saved.map(adoption => (adoption.manifest, adoption.source)), (next :: earlier).map(_ -> ManifestSource.Reported))
      // The projection at start queued the work: the jobs are not those the earlier start left.
      _ = assert(jobsQueued != jobsBefore, "the start queued jobs")
      // The vectors of the earlier manifest are there, and none of them is ranked.
      _ = assert(earlierVectors.nonEmpty, "the store holds what was published under the earlier manifest")
      _ = assertEquals((before, rankedBefore), (all(Set.empty, 0L, 2L), Nil))
      _ = assertEquals((one, between, rankedBetween), (true, all(Set(1), 1L, 1L), List(SearchSource.id(MainRoom, 1) -> Some(next.id))))
      _ = assertEquals((rest, after, rankedAfter.map(_._2).distinct), (1, all(Set(1, 2), 2L, 0L), List(Some(next.id))))
      _ = assertEquals(sentAfter.drop(sentBefore.size), Vector(Kestrel, Osprey))
    } yield () })
    for {
      _ <- server.serve(First)
      _ <- serving(held, reported(server))(s => attached(s) *> posted(s, Kestrel) *> posted(s, Osprey) *> s.drain.map(assertEquals(_, 2)))
      _ <- changed(Second, List(First))
      _ <- changed(Cut, List(Second, First))
    } yield ()
  }

  check("the switch of a deployment from a declared identity to a reported one with the same seven values, while the service answers, embeds nothing again: the declared start records its adoption; the reported start keeps it, queues no job and supersedes none, so that a job which a failed attempt had returned is the same job after the start (its id, its profile, its state and its count of attempts), and it alone is then embedded") { (held, server) =>
    val profile = RetrievalProfile(First.space, Projection.id).id
    for {
      _ <- server.serve(First)
      at <- serving(held, declared(server)) { s => for {
        said <- s.said
        state <- s.binding.state
        _ <- attached(s) *> posted(s, Kestrel) *> posted(s, Osprey)
        embedded <- s.drain
        saved <- held.history
        // A third message, and one attempt at it while the service is away: its job is returned, an attempt counted.
        _ <- posted(s, Plover) *> server.away
        failed <- s.once.attempt
        _ <- server.serve(First)
        asked <- server.questions
        _ = assertEquals((said, s.binding.manifest, s.binding.source, state), (Vector(ManifestEvent.Adopted(None, FirstDeclared).line), FirstDeclared, ManifestSource.Declared, IdentityState.Declared))
        // A declared identity is recorded as it is adopted, and its service is asked nothing.
        _ = assertEquals((embedded, failed.isLeft, saved, asked), (2, true, List(AdoptedManifest(FirstDeclared, ManifestSource.Declared, s.at)), 0))
      } yield s.at }
      sent <- server.received(DocumentPrefix)
      jobs <- held.jobs
      indexing <- held.indexing
      vectors <- held.published
      waiting = indexing.filterNot(_.state == held.complete)
      // Two jobs complete and the third unfinished: queued again after its one attempt.
      _ = assertEquals((sent, indexing.size, waiting.map(job => (job.profile, job.state, job.attempts))), (Vector(Kestrel, Osprey, Plover), 3, Vector((profile, held.queued, 1))))
      _ <- serving(held, reported(server)) { s => for {
        said <- s.said
        state <- s.binding.state
        saved <- held.history
        // After the start and before the worker: every job is the row the declared start left, the unfinished one too.
        jobsNow <- held.jobs
        indexingNow <- held.indexing
        vectorsNow <- held.published
        before <- answers(s.world)
        _ <- s.world.time.advance(RetrievalUnit.RetryBase)
        worked <- s.once
        idle <- s.once
        done <- held.indexing
        after <- answers(s.world)
        sentNow <- server.received(DocumentPrefix)
        _ = assertEquals((said, s.binding.manifest, s.binding.source, verified(state)), (Vector(ManifestEvent.Kept(First.id).line), First, ManifestSource.Reported, true))
        // Kept: the record still holds the declared adoption alone.
        _ = assertEquals(saved, List(AdoptedManifest(FirstDeclared, ManifestSource.Declared, at)))
        _ = assertEquals((indexingNow.filterNot(_.state == held.complete), indexingNow, jobsNow == jobs, vectorsNow == vectors, before), (waiting, indexing, true, true, all(Set(1, 2), 2L, 1L)))
        // That job completes, under its own id, at its second attempt; no other job exists and no other text was sent.
        _ = assertEquals((worked, idle, done.size, done.filterNot(_.state == held.complete), done.filter(job => waiting.exists(_.id == job.id))),
          (true, false, 3, Vector.empty, waiting.map(_.copy(state = held.complete, attempts = 2))))
        _ = assertEquals((sentNow, after), (sent :+ Plover, all(Set(1, 2, 3), 3L, 0L)))
      } yield () }
    } yield ()
  }

  check("the same switch while the embedding service cannot be asked: the saved manifest stays bound, unverified, no job is superseded and none is queued, lexical search answers; once the service answers the binding is verified and the job that was waiting is embedded under the saved manifest") { (held, server) =>
    for {
      _ <- server.serve(First)
      // Two messages embedded, a third stored and not embedded yet: its job waits.
      at <- serving(held, declared(server))(s => attached(s) *> posted(s, Kestrel) *> posted(s, Osprey) *> s.drain *> posted(s, Plover).as(s.at))
      jobs <- held.jobs
      vectors <- held.published
      _ <- server.away
      _ <- serving(held, reported(server)) { s => for {
        said <- s.said
        state <- s.binding.state
        saved <- held.history
        jobsNow <- held.jobs
        vectorsNow <- held.published
        _ = assertEquals((said, s.binding.manifest, unverified(state)), (Vector(ManifestEvent.Unverified(First.id, "model-http").line), FirstDeclared, true))
        _ = assertEquals((saved, jobsNow == jobs, vectorsNow == vectors), (List(AdoptedManifest(FirstDeclared, ManifestSource.Declared, at)), true, true))
        lexical <- s.world.find(Alice, Common)
        _ = assertEquals(lexical.total, 3L)
        _ <- server.serve(First)
        _ <- eventually("the binding is verified once its service answers")(s.binding.state.map(verified))
        _ <- eventually("the log is told")(s.said.map(_.contains(ManifestEvent.Restored(First.id).line)))
        embedded <- s.drain
        after <- answers(s.world)
        savedAfter <- held.history
        _ = assertEquals((embedded, after, savedAfter), (1, all(Set(1, 2, 3), 3L, 0L), saved))
      } yield () }
    } yield ()
  }

  check("with no manifest saved and an embedding service that cannot be asked the start fails model-identity-unknown in its manifest stage: nothing is adopted, and the layout alone, which is the command migrate, asks no service and adopts nothing") { (held, _) =>
    val (operationUrl, manifestUrl) = ManifestServer.nowhere()
    val nowhere = Some(EmbeddingConfig.Reported(ManifestServer.transport(operationUrl, credential()), manifestUrl))
    for {
      lines <- Ref.of[IO, Vector[String]](Vector.empty)
      _ <- held.process.use(process => start(process, nowhere, lines, Instant.EPOCH).layout)
      laidOut <- (lines.get, held.history).tupled
      failure <- refused(held, nowhere)
      saved <- held.history
      _ = assertEquals(laidOut, (Vector.empty, Nil))
      _ = assertEquals(failure, Staged(IndexStart.ManifestStage,
        RetrievalError(IndexStart.IdentityUnknown, "the embedding service did not report its manifest (model-transport) and none is saved")))
      _ = assertEquals(saved, Nil)
    } yield ()
  }

  check("a reported identity is held against the settings at start as a declared one is where the configuration is read: a response bound below the smallest answer of the manifest's dimensions refuses the start with the configuration's failure and adopts nothing, and the same bound admits a manifest of fewer dimensions; a credential that cannot be read fails the start whatever is saved") { (held, server) =>
    // The smallest answer of a full batch in the native dimensions, as `ConfigSuite` writes it out (F8).
    val smallest = ("""{"data":[""" + (0 until BatchSize).map(i => s"""{"index":$i,"embedding":[1,0,0,0,0,0,0,0]}""").mkString(",") + "]}").length
    def bounded(maxResponseBytes: Int): Option[EmbeddingConfig] = Some(EmbeddingConfig.Reported(server.transport(credential()).copy(maxResponseBytes = maxResponseBytes), server.manifestUrl))
    val unreadable = Some(EmbeddingConfig.Reported(server.transport(Path.of("/nonexistent/blabber-embedding-credential")), server.manifestUrl))
    for {
      _ <- server.serve(First)
      tooSmall <- refused(held, bounded(smallest - 1))
      afterRefusal <- held.history
      _ = assertEquals((tooSmall, afterRefusal), (Staged(IndexStart.ManifestStage, ConfigFault("invalid configuration: retrieval.embedding.maxResponseBytes")), Nil))
      _ <- serving(held, bounded(smallest))(s => s.said.map(assertEquals(_, Vector(ManifestEvent.Adopted(None, First).line))))
      // Fewer dimensions make a smaller answer: what refused the native manifest admits the cut one.
      _ <- server.serve(Cut)
      _ <- serving(held, bounded(smallest - 1))(s => s.said.map(assertEquals(_, Vector(ManifestEvent.Adopted(Some(First.id), Cut).line, IndexStart.embeddedAgain(0)))))
      unusable <- refused(held, unreadable)
      saved <- held.history
      _ = assertEquals(unusable, Staged(IndexStart.ManifestStage, ConfigFault("retrieval.embedding: model credential file unavailable")))
      _ = assertEquals(saved.map(_.manifest), List(Cut, First))
    } yield ()
  }

  check("while a server runs and its embedding service starts to report another manifest and to stamp its answers with it: an indexing attempt fails and is returned with its back-off, semantic and hybrid search are unavailable as for any failed query embedding, lexical search answers, the binding holds without asking the service for a vector, and what was published stays; when the service reports the bound manifest again, indexing and search go on without a restart; a restart instead adopts the other manifest") { (held, server) =>
    for {
      _ <- server.serve(First)
      _ <- serving(held, reported(server)) { s =>
        def unavailable: IO[Vector[String]] = meaning.traverse(mode => expectFault(s.world.find(Alice, Common, mode), FaultCode.Unavailable).map(_.message))
        for {
          _ <- attached(s) *> posted(s, Kestrel)
          _ <- s.drain.map(assertEquals(_, 1))
          _ <- posted(s, Osprey)
          vectors <- held.published
          _ <- server.serve(Second)
          failed <- s.once.attempt
          failedAt <- s.world.time.now
          refusedQueries <- unavailable
          lexical <- s.world.find(Alice, Common)
          _ <- eventually("the binding learns that its service reports another manifest")(s.binding.state.map {
            case IdentityState.Changed(reported, _) => reported == Second
            case _ => false
          })
          said <- s.said
          _ = assert(failed.isLeft, "the attempt failed")
          _ = assertEquals(said.filter(_.startsWith("retrieval indexing")), Vector(IndexingEvent.AttemptFailed(SearchIndex.Namespace, SearchSource.id(MainRoom, 2), 1,
            Some(failedAt.plusMillis(RetrievalUnit.RetryBase.toMillis)), "model-identity").line))
          _ = assertEquals(said.count(_ == ManifestEvent.Changed(First.id, Second).line), 1)
          _ = assertEquals((refusedQueries, lexical.total), (Vector.fill(meaning.size)(QueryEmbeddingFailed), 2L))
          // Held: not before the back-off, and after it the attempt and the queries fail without reaching the service.
          early <- s.once
          _ <- s.world.time.advance(RetrievalUnit.RetryBase)
          askedBefore <- server.received
          heldAttempt <- s.once.attempt
          heldAt <- s.world.time.now
          heldQueries <- unavailable
          askedAfter <- server.received
          vectorsHeld <- held.published
          _ = assertEquals((early, heldAttempt.isLeft, heldQueries, askedAfter == askedBefore, vectorsHeld == vectors),
            (false, true, Vector.fill(meaning.size)(QueryEmbeddingFailed), true, true))
          // The service goes back to the bound manifest: the same process goes on.
          _ <- server.serve(First)
          _ <- eventually("the binding is verified again")(s.binding.state.map(verified))
          _ <- eventually("the log is told")(s.said.map(_.contains(ManifestEvent.Restored(First.id).line)))
          // The job waits for the back-off of its second attempt, and is embedded once that has passed.
          waiting <- s.once
          _ <- s.world.time.advance(RetrievalUnit.retryDelay(2))
          worked <- s.once
          after <- answers(s.world)
          documents <- server.received(DocumentPrefix)
          saved <- held.history
          attempts <- s.said.map(_.filter(_.startsWith("retrieval indexing")))
          _ = assertEquals(attempts.lastOption, Some(IndexingEvent.AttemptFailed(SearchIndex.Namespace, SearchSource.id(MainRoom, 2), 2,
            Some(heldAt.plusMillis(RetrievalUnit.retryDelay(2).toMillis)), "model-identity").line))
          _ = assertEquals((attempts.size, waiting, worked, after, saved.map(_.manifest)), (2, false, true, all(Set(1, 2), 2L, 0L), List(First)))
          // What was embedded under the bound manifest was never sent again.
          _ = assertEquals(documents.count(_ == Kestrel), 1)
          _ <- server.serve(Second)
        } yield ()
      }
      _ <- serving(held, reported(server)) { s => for {
        said <- s.said
        saved <- held.history
        before <- answers(s.world)
        embedded <- s.drain
        after <- answers(s.world)
        _ = assertEquals((said, saved.map(_.manifest)), (Vector(ManifestEvent.Adopted(Some(First.id), Second).line, IndexStart.embeddedAgain(2)), List(Second, First)))
        _ = assertEquals((before, embedded, after), (all(Set.empty, 0L, 2L), 2, all(Set(1, 2), 2L, 0L)))
      } yield () }
    } yield ()
  }

  /** A start on a process whose store is as `change` presents it, from its layout to its end, with `inQuestion`
    * running inside each question for the manifest: what the start raised, and what its log was told. */
  private def attempted(held: Store, server: ManifestServer, embedding: Option[EmbeddingConfig], change: StoreOpening => StoreOpening,
    inQuestion: Process => IO[Unit]): IO[(Either[Throwable, Unit], Vector[String])] = held.process.use { process =>
    for {
      lines <- Ref.of[IO, Vector[String]](Vector.empty)
      _ <- server.whenAsked(inQuestion(process))
      outcome <- Resource.eval(start(process.copy(opening = change(process.opening)), embedding, lines, Instant.EPOCH).layout).flatMap(_.opened).use(_ => IO.unit).attempt
      _ <- server.whenAsked(IO.unit)
      said <- lines.get
    } yield (outcome, said)
  }

  check("the order of a start: a layout that fails ends the start before the embedding service is asked and before anything is adopted; the service is asked while no unit of work of the store is open; the adoption is written in the unit of work that initialises the index under the manifest's profile, so a start that fails in that unit after the record leaves neither an adoption nor a registered profile and says nothing of a decision, and the next start adopts") { (held, server) =>
    val failure = new IllegalStateException("synthetic failure of a start")
    /** The store with a layout without a profile that fails once the store is laid out. */
    def unlaid(opening: StoreOpening): StoreOpening = new StoreOpening {
      def unprofiled: IO[BlabberStorage] = opening.unprofiled *> IO.raiseError(failure)
      def saved: IO[Option[AdoptedManifest]] = opening.saved
      def profiled(space: EmbeddingSpace, record: ManifestLedger => Unit): IO[BlabberStorage] = opening.profiled(space, record)
    }
    /** The store whose unit of the index's initialisation fails after the start's record in it. */
    def failingAfterRecord(opening: StoreOpening): StoreOpening = new StoreOpening {
      def unprofiled: IO[BlabberStorage] = opening.unprofiled
      def saved: IO[Option[AdoptedManifest]] = opening.saved
      def profiled(space: EmbeddingSpace, record: ManifestLedger => Unit): IO[BlabberStorage] = opening.profiled(space, ledger => { record(ledger); throw failure })
    }
    for {
      _ <- server.serve(First)
      idle <- Ref.of[IO, Vector[Boolean]](Vector.empty)
      watching = (process: Process) => process.idle.flatMap(now => idle.update(_ :+ now))
      first <- attempted(held, server, reported(server), unlaid, watching)
      afterFirst <- (server.questions, idle.get, held.history).tupled
      _ = assertEquals((first, afterFirst), ((Left(Staged(IndexStart.MigrateStage, failure)), Vector.empty), (0, Vector.empty, Nil)))
      second <- attempted(held, server, reported(server), failingAfterRecord, watching)
      afterSecond <- (server.questions, idle.get, held.history, held.profiles).tupled
      _ = assertEquals(second, (Left(Staged(IndexStart.MigrateStage, failure)), Vector.empty))
      _ = assertEquals(afterSecond, (1, Vector(true), Nil, 0))
      _ <- serving(held, reported(server)) { s =>
        (s.said, held.history).tupled.map(assertEquals(_, (Vector(ManifestEvent.Adopted(None, First).line), List(AdoptedManifest(First, ManifestSource.Reported, s.at)))))
      }
    } yield ()
  }

  check("a start that its store refuses in the unit that initialises the index under the adopted manifest's profile, for what the store came to hold while the embedding service was asked, fails in its second migrate stage and leaves no adoption, and its log names no decision") { (held, server) =>
    for {
      _ <- server.serve(First)
      // After the layout without a profile, and before the storage with the profile is laid out.
      outcome <- attempted(held, server, reported(server), identity, _ => held.spoil(RetrievalProfile(First.space, Projection.id)))
      after <- (server.questions, held.history).tupled
      _ = outcome match {
        case (Left(Staged(IndexStart.MigrateStage, RetrievalError("config", _, _))), said) => assertEquals(said, Vector.empty)
        case other => fail(s"the start was not refused by its store in the stage migrate: $other")
      }
      _ = assertEquals(after, (1, Nil))
    } yield ()
  }

  check("a start whose saved adoption was replaced while its embedding service was asked, by another start that adopted, fails conflict in its manifest stage and writes nothing; the next start decides on what it finds") { (held, server) =>
    val elsewhere = Instant.parse("2026-12-05T04:00:00Z")
    for {
      _ <- server.serve(First)
      // The other start's adoption commits inside this start's question: this start read no adoption before it.
      outcome <- attempted(held, server, reported(server), identity, _ => held.adopt(Second, elsewhere))
      after <- held.history
      _ = assertEquals(outcome, (Left(Staged(IndexStart.ManifestStage, RetrievalError(IndexStart.RecordChanged, "the manifest ledger changed while the embedding service was asked"))), Vector.empty))
      _ = assertEquals(after, List(AdoptedManifest(Second, ManifestSource.Reported, elsewhere)))
      _ <- serving(held, reported(server)) { s =>
        (s.said, held.history.map(_.map(_.manifest))).tupled.map(assertEquals(_, (Vector(ManifestEvent.Adopted(Some(Second.id), First).line, IndexStart.embeddedAgain(0)), List(First, Second))))
      }
    } yield ()
  }

  check("a store that a release before the record of manifests indexed under a declared space: the first start of this release adopts the declared manifest as the first adoption and embeds nothing again") { (held, server) =>
    val endpoint = ManifestServer.declared(server.operationUrl, credential(), First.space)
    for {
      _ <- server.serve(First)
      // As that release started: the storage with the profile of the configured space, laid out, and the endpoint's
      // client; no adoption is recorded.
      _ <- held.process.use { process =>
        (Resource.eval(process.opening.profiled(First.space, _ => ())), EmbeddingClient.resource(endpoint, 2, 8, EmbeddingTelemetry.noop)).tupled.use { (storage, client) =>
          for {
            at <- IO.realTimeInstant.map(_.truncatedTo(ChronoUnit.MILLIS))
            world <- World.create(storage.chat, storage.background, limits, PostLimiter.Capacity, othersDirectAllowed = true,
              SearchSetup(Some(client), CandidatePolicy.candidatesPerLeg, Projection), at)
            _ <- world.attach(Alice, Session, "api") *> world.post(Alice, Session, Kestrel) *> world.post(Alice, Session, Osprey)
            worker = SearchIndex.worker(storage.index.getOrElse(fail("a storage with a profile has the worker's index")), client, BatchSize, 120, 500.millis, world.time.now, _ => IO.unit)
            _ <- (worker.once, worker.once, worker.once).tupled.map(assertEquals(_, (true, true, false)))
          } yield ()
        }
      }
      before <- held.history
      sent <- server.received(DocumentPrefix)
      jobs <- held.jobs
      _ <- serving(held, Some(EmbeddingConfig.Declared(endpoint))) { s => for {
        said <- s.said
        saved <- held.history
        idle <- s.once
        after <- answers(s.world)
        jobsNow <- held.jobs
        sentNow <- server.received(DocumentPrefix)
        _ = assertEquals((before, said, saved), (Nil, Vector(ManifestEvent.Adopted(None, FirstDeclared).line), List(AdoptedManifest(FirstDeclared, ManifestSource.Declared, s.at))))
        _ = assertEquals((idle, jobsNow == jobs, sentNow, after), (false, true, sent, all(Set(1, 2), 2L, 0L)))
      } yield () }
    } yield ()
  }
}

object IndexStartContract {
  /** A process's hold of a store: what `Main` gives its start of the store it opened; and `idle`, for a case that
    * looks at the store while its start runs: whether no unit of work of the process is open on the store now. */
  final case class Process(opening: StoreOpening, idle: IO[Boolean])
  /** The store of a case: a process on it at a time, and what the store holds, read beside the processes. */
  trait Store {
    /** A process on the store, with a pool or an engine of its own, as a server that was started has. */
    def process: Resource[IO, Process]
    /** The adoptions the store's record holds, the last one first, read by the shared ledger itself. */
    def history: IO[List[AdoptedManifest]]
    /** Every row of an indexing job the index holds, as text: a job queued, claimed, returned or superseded is
      * another row or one more. */
    def jobs: IO[Vector[String]]
    /** Every indexing job the index holds now, in the order of the store's rows. */
    def indexing: IO[Vector[Job]]
    /** The store's names of the state of a job that waits to be claimed and of the state of one that is finished. */
    def queued: String
    def complete: String
    /** Every row of what the index has published, as text. */
    def published: IO[Vector[String]]
    /** How many index profiles the store holds a row for; a store that keeps no row for a profile answers 0. */
    def profiles: IO[Int]
    /** An adoption of `manifest` at `at` as another start makes it, by the shared ledger itself, in a unit of work
      * of its own. */
    def adopt(manifest: EmbeddingManifest, at: Instant): IO[Unit]
    /** From now on the store refuses the initialisation of an index under `profile`, by what it holds; the layout
      * of a storage without a profile is not refused where the store can tell the two apart. */
    def spoil(profile: RetrievalProfile): IO[Unit]
  }
  /** An indexing job as its store names it: its id, the profile it is for, its state and its count of attempts. */
  final case class Job(id: String, profile: String, state: String, attempts: Int)
  /** A failure of a start with the stage it arose in, the innermost, as `Main` names its stages. */
  final case class Staged(stage: String, error: Throwable) extends RuntimeException(stage, error)
  object Staged {
    val named: String => PartialFunction[Throwable, Throwable] = stage => { case error if !error.isInstanceOf[Staged] => Staged(stage, error) }
  }
  /** A watch of 50 ms, so that a case does not wait production's 30 s for what a binding learns by its watch; the
    * deadline of a request for the manifest is of the order of production's. */
  val Timing: ManifestTiming = ManifestTiming(watchInterval = 50.millis, deadline = 5.seconds)

  private val Session = "pi:a1"
  /** The message of a search by meaning whose query could not be embedded, as the wire contract fixes it: written
    * out here, so that a change of the text fails the cases. */
  private val QueryEmbeddingFailed = "query embedding failed"
  /** A word of every message, and the messages. */
  val Common = "harbour"
  private val Kestrel = "harbour kestrel"
  private val Osprey = "harbour osprey"
  private val Plover = "harbour plover"
}
