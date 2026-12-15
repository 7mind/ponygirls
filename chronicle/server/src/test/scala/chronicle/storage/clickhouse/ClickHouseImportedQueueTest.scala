package chronicle.storage.clickhouse

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.api.*
import chronicle.plugins.{StoreLaunch, StoreModules}
import chronicle.storage.clickhouse.ClickHouseSelectedImportedFixture.Import
import chronicle.storage.transfer.Manifest.Bounds
import java.util.UUID
import ponygirls.clickhouse.ClickHouseEngine
import ponygirls.retrieval.EmbeddingManifest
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
    val unfilled = archive.ingest("a", Fixtures.snapshot())
    val control = archive.ingest("a", Fixtures.snapshot())
    native.writing { view =>
      val job = JobRows.value(JobRows.kind, view.get(JobRows.kind.name, JobRows.kind.key(unfilled.jobId)).getOrElse(fail("no job to plant")).body)
      JobRows.put(view, job.copy(waitingSince = None, bulk = None))
    }
    History(first.jobId, second.jobId, unfilled.jobId, control.jobId, claim)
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
}
