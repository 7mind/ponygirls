package chronicle.storage.clickhouse

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.api.*
import chronicle.plugins.{StoreLaunch, StoreModules}
import chronicle.storage.clickhouse.ClickHouseSelectedImportedFixture.Import
import chronicle.storage.transfer.Manifest.Bounds
import java.util.UUID
import java.util.concurrent.CountDownLatch
import ponygirls.clickhouse.{ClickHouseEngine, EngineConfig, Engines, Fault, FaultProxy}
import ponygirls.retrieval.EmbeddingManifest
import scala.concurrent.duration.*
import scala.util.Try

/** What a completed Store import does with its job queue when it is served again. The import is REAL
  * ([[ClickHouseSelectedImportedFixture]]) and is served by the production launcher; the comparison is with an ORDINARY
  * native store given the same history and restarted. A claim is told by its answers (`renew`, `progress`, `defer`), not by
  * a displayed status; state is read back through an engine of the case's own, in the stored form. */
final class ClickHouseImportedQueueTest extends ClickHouseAdmissionLoad {
  import ClickHouseSelectedFixture.*

  override val munitTimeout = ClickHouseAdapter.LegBound

  private val production = Bounds.Production
  private val watch = EmbeddingIdentity.Watch.production
  /** A lease that outlasts every case by far, made explicit by reading the job's row against the store's clock. */
  private val Lease = 3600

  private def run[A](work: IO[A]): A = work.unsafeRunSync()
  private def load: Double = java.lang.management.ManagementFactory.getOperatingSystemMXBean.getSystemLoadAverage

  /** The configuration as the launcher resolves it from the file: the trusted authority of the import. */
  private def resolved(path: String): Config = {
    val parsed = DarkStoreProcess.read(path)
    parsed.embedding match {
      case EmbeddingBlock.Declared(embedding) => parsed.resolved(EmbeddingManifest(EmbeddingSpaceDescriptor.from(embedding), None))
      case _: EmbeddingBlock.Reported => fail("the case requires a declared identity")
    }
  }

  private def head(f: ClickHouseFixture): Long = f.db.rows("SELECT max(seq) AS head FROM control").head.whole("head")
  private def stamp(f: ClickHouseFixture): Long = f.db.rows("SELECT toUnixTimestamp64Milli(now64(3)) AS stamp").head.whole("stamp")
  private type Version = (Long, String, String, String, Long, String)
  /** The physical rows of `control` that `where` selects, read back independently of the product. */
  private def rows(f: ClickHouseFixture, where: String): Vector[Version] =
    f.db.rows(s"SELECT seq, kind, key, body, deleted, commit_id FROM control WHERE $where ORDER BY seq, kind, key, commit_id")
      .map(row => (row.whole("seq"), row.text("kind"), row.text("key"), row.text("body"), row.whole("deleted"), row.text("commit_id")))

  /** A job as the store keeps it, its source's head and its row of the queue, read by an engine that is not the product's. */
  private final case class Seen(job: StoredJob, head: Int, queued: Boolean)
  private def seen(reader: ClickHouseEngine, id: UUID): Seen = run(reader.read { view =>
    val job = JobRows.value(JobRows.kind, view.get(JobRows.kind.name, JobRows.kind.key(id)).getOrElse(fail(s"no job $id")).body)
    val source = SrcRow.value(view.get(SrcRow.kind.name, SrcRow.kind.key(job.source)).getOrElse(fail(s"no head of $id")))
    Seen(job, source.head, view.get(ChronicleKinds.JobQ.name, ChronicleKinds.JobQ.key(id)).nonEmpty)
  })
  /** What the two stores must agree on after the same history: a job's revision is its name's. */
  private final case class Standing(name: String, state: JobState, error: Option[String], fence: Long, leased: Boolean, waiting: Boolean, bulk: Option[Boolean], queued: Boolean)
  private def standing(reader: ClickHouseEngine, named: Vector[(String, UUID)]): Vector[Standing] = named.map { (name, id) =>
    val found = seen(reader, id)
    Standing(name, found.job.state, found.job.error, found.job.fence, found.job.until.isDefined, found.job.waitingSince.isDefined, found.job.bulk, found.queued)
  }
  private final case class Answers(progress: Boolean, renew: Boolean, defer: Boolean)
  private def answers(archive: SessionArchive, claim: Claim): Answers =
    Answers(archive.progress(claim, 0, 1), archive.renew(claim, Lease), archive.defer(claim, 1))

  /** Takes a job's waiting time and class away, as an owned writer can: the two fields an ordinary start fills. */
  private def unfill(native: ClickHouseStorage, id: UUID): Unit = native.writing { view =>
    val job = JobRows.value(JobRows.kind, view.get(JobRows.kind.name, JobRows.kind.key(id)).getOrElse(fail("no job to plant")).body)
    JobRows.put(view, job.copy(waitingSince = None, bulk = None))
  }
  /** The same history on any store: a source's first revision, claimed with a live lease; its second revision, whose job
    * waits behind the claimed one; a head job whose waiting time and class are then taken away (planted by an owned writer);
    * and a head job in order. */
  private final case class History(old: UUID, head: UUID, unfilled: UUID, control: UUID, claim: Claim) {
    def named: Vector[(String, UUID)] = Vector("old" -> old, "head" -> head, "unfilled" -> unfilled, "control" -> control)
  }
  private def history(archive: SessionArchive, native: ClickHouseStorage): History = {
    val request = Fixtures.snapshot()
    val first = archive.ingest("a", request)
    val claim = archive.claim(archive.knownProfiles, ClaimScope.Owner("a"), Lease).getOrElse(fail("the first job was not claimed"))
    assertEquals(claim.jobId, first.jobId)
    val second = archive.ingest("a", request.copy(requestId = UUID.randomUUID(), expectedRevision = 1))
    val bare = archive.ingest("a", Fixtures.snapshot())
    val control = archive.ingest("a", Fixtures.snapshot())
    unfill(native, bare.jobId)
    History(first.jobId, second.jobId, bare.jobId, control.jobId, claim)
  }
  /** What the history leaves, read independently before any restart. */
  private def checked(f: ClickHouseFixture, reader: ClickHouseEngine, made: History): Unit = {
    val old = seen(reader, made.old)
    assertEquals((old.job.state, old.queued), (JobState.Running, true))
    assert(old.job.until.exists(_ > ClickHouseJobTimes.fromMillis(stamp(f))), "the claim's lease is live at the store's clock")
    assert(old.head > old.job.revision, "a newer revision of the claimed job's source is the head")
    val head = seen(reader, made.head)
    assertEquals((head.job.state, head.job.revision, head.queued), (JobState.Queued, old.head, true))
    val unfilled = seen(reader, made.unfilled).job
    assertEquals((unfilled.state, unfilled.waitingSince, unfilled.bulk), (JobState.Queued, None, None))
    val control = seen(reader, made.control).job
    assertEquals((control.state, control.waitingSince.isDefined, control.bulk.isDefined), (JobState.Queued, true, true))
  }

  test("a later serving of a completed Store import repairs its queue as an ordinary restart does: the same jobs and the same answers to the stale claim; a strict command repairs nothing; a quiet serving writes nothing") {
    ClickHouseFixture { f =>
      val config = settings(ClickHouseSelectedImportedFixture.configuration())
      file(config, f.db.endpoint, None) { path =>
        val world = new Import(f, resolved(path), production, None)
        world.complete()
        val completed = head(f)
        val original = rows(f, s"seq <= $completed")
        val reader = world.engine

        // First serving: the namespaces are bound; the history is made through its ports and everything is released.
        val made = serve(path).use(running => IO.blocking(history(running.root.archive, running.root.selected.native))).unsafeRunSync()
        val rules = rows(f, "kind = 'retrieval.lex-rule'")
        assert(rules.nonEmpty, "the first serving binds both rules")
        checked(f, reader, made)
        val unrepaired = standing(reader, made.named)
        val orderBefore = seen(reader, made.control).job

        // A strict command and the stopped report repair nothing and write nothing: the stale claim is still honoured.
        val stored = rows(f, "true")
        Try(verify(path, _ => ()).unsafeRunSync())
        Try(DarkStoreProcess.command(path, StoreModules.production, StoreLaunch.Command("collect-store", Nil), watch, _ => ()).unsafeRunSync())
        assertEquals(rows(f, "true"), stored, "a strict command or the stopped report wrote")
        assertEquals(standing(reader, made.named), unrepaired)
        assert(f.storage(f.engine(), resolved(path)).renew(made.claim, Lease), "nothing repaired the queue: the stale claim is honoured")

        // The second serving.
        val before = head(f)
        val began = System.nanoTime()
        val (imported, stale, claimable, order) = serve(path).use { running => IO.blocking {
          val archive = running.root.archive
          val repaired = head(f)
          val took = (System.nanoTime() - began) / 1e9
          val block = f.db.rows(s"SELECT count() AS versions, sum(length(key) + length(body)) AS bytes FROM control WHERE seq > $before AND seq <= $repaired AND kind != 'commit'").head
          val (versions, bytes, slots) = (block.whole("versions"), block.whole("bytes"), repaired - before)
          println(f"cq1 repair of the second serving: $slots slots, $versions versions, $bytes bytes, startup $took%.3f s, load $load%.2f")
          val state = standing(reader, made.named)
          val order = seen(reader, made.control).job
          val told = answers(archive, made.claim)
          val taken = (0 until 3).flatMap(_ => archive.claim(archive.knownProfiles, ClaimScope.Owner("a"), Lease)).map(_.jobId).toSet
          (state, told, taken, order)
        }}.unsafeRunSync()
        val settled = head(f)

        // An ordinary native store, the same history, restarted.
        val (native, nativeStale) = ClickHouseFixture { n =>
          val cfg = ClickHouseSelectedImportedFixture.configuration()
          val declaration = ArchiveDeclaration.of(cfg, IndexProfileCatalog.current(cfg))
          val first = n.storage(n.engine(), cfg)
          first.start(declaration, _ => ())
          val twin = history(first, first)
          checked(n, n.engine(), twin)
          val restarted = n.storage(n.engine(), cfg)
          restarted.start(declaration, _ => ())
          val state = standing(n.engine(), twin.named)
          state -> answers(restarted, twin.claim)
        }
        println(s"cq1 imported: $imported\ncq1 native:   $native\ncq1 answers imported: $stale; native: $nativeStale")
        assertEquals(imported, native, "the imported store's second serving and an ordinary restart show the same jobs")
        assertEquals(stale, nativeStale, "and the same answers to the stale claim")
        assertEquals(stale, Answers(progress = false, renew = false, defer = false))

        // The consequences, read back: the superseded job ended and left the queue, the unfilled head has its values, the head
        // that was in order is as it was, and the newer revision's job is claimable.
        val ended = imported.find(_.name == "old").getOrElse(fail("no old job"))
        assertEquals((ended.state, ended.error, ended.fence, ended.leased, ended.queued), (JobState.Failed, Some(Jobs.supersededRevision), unrepaired.head.fence + 1, false, false))
        assert(imported.exists(s => s.name == "unfilled" && s.waiting && s.bulk.isDefined), "the head got its missing waiting time and class")
        assertEquals((order.waitingSince, order.bulk), (orderBefore.waitingSince, orderBefore.bulk), "a value that was filled changed")
        assert(claimable(made.head), "the newer revision's job is claimable")

        // Reopened once more: the queue is in order, so no writing unit is sent; the completion, the registry, the adoption
        // and both rules are the original ones.
        serve(path).use(_ => IO.unit).unsafeRunSync()
        assertEquals(head(f), settled, "a quiet serving sent a block")
        assertEquals(rows(f, s"seq <= $completed"), original)
        assertEquals(rows(f, "kind = 'retrieval.lex-rule'"), rules)
      }
    }
  }

  // --- the serving writer on its own: bounds, an unknown outcome and a changed completion ---------------------------

  /** The completed import as the one observation reads it, and the continuation of a serving on `settings`. */
  private def observed(settings: EngineConfig, config: Config): ClickHouseSelectedImported.Observed = {
    val placement = NativeStoreSettings.Placement.InStore
    run(ClickHouseDeclaredBootstrap.probe(settings, config, placement)).standing match {
      case ClickHouseDeclaredBootstrap.Standing.Transfer(witness, ClickHouseDeclaredBootstrap.Mode.Complete) =>
        run(ClickHouseSelectedImported.observe(settings, IndexProfileCatalog.current(config), placement, witness))
      case other => fail(s"the import is not complete: $other")
    }
  }
  private def resolution(config: Config, found: ClickHouseSelectedImported.Observed): EmbeddingResolution =
    EmbeddingResolution.declared(config, Some(found.probe.adoption))
  /** One checked serving of the import on `settings`, as the launcher makes it (the writer included), released at once. */
  private def served(settings: EngineConfig, config: Config): Unit = {
    val found = observed(settings, config)
    run(ClickHouseSelectedImported.start(settings, config, resolution(config, found), found).use(_ => IO.unit))
  }
  /** The checked start's handle on `settings` and the writer's answer on it: what the Files entrance would call. */
  private def repaired(settings: EngineConfig, config: Config): ClickHouseImportedQueue.Repaired = {
    val found = observed(settings, config)
    run(ClickHouseImportedStoreStart.lent(settings, config, resolution(config, found), found.probe, ClickHouseSelectedImported.RunBounds).use { handle =>
      IO.blocking(ClickHouseImportedQueue.serving(handle.ready.native, handle.ready.catalog, handle.confirm))
    })
  }
  /** A source whose first revision is claimed with a live lease and whose second revision is then the head: the claimed
    * job is superseded and in flight. The claims of older jobs that stand before it stay as they are (heads, in order). */
  private def superseded(archive: SessionArchive): (UUID, Claim) = {
    val request = Fixtures.snapshot()
    val first = archive.ingest("a", request)
    val claim = Iterator.continually(archive.claim(archive.knownProfiles, ClaimScope.Owner("a"), Lease)).take(8).flatten.find(_.jobId == first.jobId)
      .getOrElse(fail("the new job was not claimed"))
    archive.ingest("a", request.copy(requestId = UUID.randomUUID(), expectedRevision = 1))
    first.jobId -> claim
  }
  private def seeded(path: String): UUID = serve(path).use(running => IO.blocking(superseded(running.root.archive)._1)).unsafeRunSync()
  private def ended(reader: ClickHouseEngine, id: UUID): Boolean = {
    val found = seen(reader, id)
    (found.job.state, found.job.error, found.queued) == ((JobState.Failed, Some(Jobs.supersededRevision), false))
  }
  private def inFlight(reader: ClickHouseEngine, id: UUID): Boolean = {
    val found = seen(reader, id)
    (found.job.state, found.job.until.isDefined, found.queued) == ((JobState.Running, true, true))
  }
  private def commits(f: ClickHouseFixture, from: Long, to: Long): Long =
    f.db.rows(s"SELECT count() AS n FROM control WHERE kind = 'commit' AND seq > $from AND seq <= $to").head.whole("n")

  test("a serving repairs as many superseded jobs as one unit of the engine holds, and a repair beyond it is refused whole: nothing repaired, the head not advanced, no handle; a later serving repairs it") {
    ClickHouseFixture { f =>
      val config = settings(ClickHouseSelectedImportedFixture.configuration())
      file(config, f.db.endpoint, None) { path =>
        val world = new Import(f, resolved(path), production, None)
        world.complete()
        val trusted = resolved(path)
        val reader = world.engine
        def within(rows: Int): EngineConfig = world.settings.copy(units = world.settings.units.copy(rows = rows))

        // One superseded job, repaired under the production unit: the block of the repair is measured.
        val first = seeded(path)
        assert(inFlight(reader, first))
        val at = head(f)
        served(world.settings, trusted)
        val block = f.db.rows(s"SELECT count() AS rows, sum(length(key) + length(body)) AS bytes FROM control WHERE seq = ${head(f)}").head
        val (rowsOne, bytesOne) = (block.whole("rows"), block.whole("bytes"))
        assertEquals(commits(f, at, head(f)), 1L, "one repair is one block")
        assert(ended(reader, first))

        // The same repair under a unit of exactly that many rows is carried to its end ...
        val second = seeded(path)
        val fitted = head(f)
        timed("the largest repair that fits")(served(within(rowsOne.toInt), trusted))
        assertEquals(commits(f, fitted, head(f)), 1L)
        assert(ended(reader, second))

        // ... and under a unit one row short it is refused whole.
        // (The same repair, and beside the superseded job a head that has lost its waiting time and its class.)
        val (third, bare) = serve(path).use { running => IO.blocking {
          val job = superseded(running.root.archive)._1
          val head = running.root.archive.ingest("a", Fixtures.snapshot()).jobId
          unfill(running.root.selected.native, head)
          job -> head
        }}.unsafeRunSync()
        assertEquals((seen(reader, bare).job.waitingSince, seen(reader, bare).job.bulk), (None, None))
        val stored = rows(f, "true")
        val refusal = timed("whole refusal beyond the unit")(Try(served(within(rowsOne.toInt - 1), trusted)))
        refusal match {
          case scala.util.Failure(error) => assertEquals(StorageFailure.classOf(error), Some(StorageFailureClass.UnitTooLarge))
          case scala.util.Success(_) => fail("a repair beyond one unit was served")
        }
        assertEquals(rows(f, "true"), stored, "a refused repair changed the database")
        assert(inFlight(reader, third), "a refused repair ended a job")
        assertEquals((seen(reader, bare).job.waitingSince, seen(reader, bare).job.bulk), (None, None), "a refused repair filled a job")

        // A later serving acts on what it finds.
        served(world.settings, trusted)
        assert(ended(reader, third))
        assert(seen(reader, bare).job.waitingSince.isDefined && seen(reader, bare).job.bulk.isDefined, "the later serving left the head unfilled")
        println(s"cq1 limit: a superseded job is repaired by $rowsOne rows in one block ($bytesOne bytes); one unit of ${world.settings.units.rows} rows holds " +
          s"${(world.settings.units.rows - 1L) / (rowsOne - 1L)} such jobs, and the queue's census ${10000} sources")
      }
    }
  }

  private def timed[A](what: String)(work: => A): A = {
    val started = System.nanoTime()
    val before = load
    try work finally println(f"cq1 $what: ${(System.nanoTime() - started) / 1e9}%.3f s; load $before%.2f -> $load%.2f")
  }

  test("a serving whose repair answer was lost is told an unknown outcome and delivers no handle and no count; the repair is whole in the store, and a later serving finds it and writes nothing") {
    ClickHouseFixture { f =>
      val config = settings(ClickHouseSelectedImportedFixture.configuration())
      file(config, f.db.endpoint, None) { path =>
        val world = new Import(f, resolved(path), production, None)
        world.complete()
        val trusted = resolved(path)
        val reader = world.engine
        val job = seeded(path)
        assert(inFlight(reader, job))
        val (_, proxy) = f.proxied()
        val faulty = Engines.config(f.db, Engines.Units.copy(duration = 5.seconds)).copy(endpoint = f.db.endpoint.copy(uri = proxy.uri))
        val found = observed(world.settings, trusted)
        val before = head(f)
        val killed = new CountDownLatch(1)
        val answered = run(ClickHouseImportedStoreStart.lent(faulty, trusted, resolution(trusted, found), found.probe, ClickHouseSelectedImported.RunBounds).use { handle =>
          IO.blocking {
            proxy.arm(FaultProxy.commit, Fault.DropAnswer(() => { f.db.server.kill(); killed.countDown() }))
            val told = Try(ClickHouseImportedQueue.serving(handle.ready.native, handle.ready.catalog, handle.confirm))
            Engines.await(killed)
            f.db.server.start()
            told
          }
        })
        answered match {
          case scala.util.Failure(error) => assertEquals(StorageFailure.classOf(error), Some(StorageFailureClass.OutcomeUnknown))
          case scala.util.Success(counted) => fail(s"a repair whose answer was lost reported $counted")
        }
        assertEquals(proxy.unused, 0)
        // The block landed whole: the job ended, and the one block is the repair's.
        assert(ended(reader, job))
        assertEquals(commits(f, before, head(f)), 1L)
        // A later serving reads that state: nothing to repair, no block, and nothing counted of the earlier unit.
        val settled = head(f)
        assertEquals(repaired(world.settings, trusted), ClickHouseImportedQueue.Repaired(0, 0))
        assertEquals(head(f), settled, "a later serving wrote")
      }
    }
  }

  private def rewritten(f: ClickHouseFixture, kind: String, to: String, seq: Long): Unit = {
    f.db.command(s"ALTER TABLE control UPDATE commit_id = '$to' WHERE kind = '$kind' AND key = '${ClickHouseTransferRows.Archive}' AND seq = $seq SETTINGS mutations_sync = 2")
    assertEquals(f.db.rows(s"SELECT commit_id FROM control WHERE kind = '$kind' AND key = '${ClickHouseTransferRows.Archive}' AND deleted = 0").head.text("commit_id"), to)
  }

  test("a completion that changed after the checked start authorizes no repair: the writer refuses, the superseded job is in flight and nothing was written") {
    ClickHouseFixture { f =>
      val config = settings(ClickHouseSelectedImportedFixture.configuration())
      file(config, f.db.endpoint, None) { path =>
        val world = new Import(f, resolved(path), production, None)
        val done = world.complete()
        val trusted = resolved(path)
        val reader = world.engine
        val job = seeded(path)
        val found = observed(world.settings, trusted)
        val outcome = run(ClickHouseImportedStoreStart.lent(world.settings, trusted, resolution(trusted, found), found.probe, ClickHouseSelectedImported.RunBounds).use { handle =>
          IO.blocking {
            rewritten(f, ClickHouseTransferRows.CompleteEvent, UUID.randomUUID().toString, done.head.generation)
            val stored = rows(f, "true")
            val told = Try(ClickHouseImportedQueue.serving(handle.ready.native, handle.ready.catalog, handle.confirm))
            assertEquals(rows(f, "true"), stored, "a repair was written under a completion that changed")
            told
          }
        })
        outcome match {
          case scala.util.Failure(_: ClickHouseImportedStoreStart.Refused) => ()
          case other => fail(s"the changed completion was not refused as the checked start refuses one: $other")
        }
        assert(inFlight(reader, job), "a repair ended the job")
      }
    }
  }
}
