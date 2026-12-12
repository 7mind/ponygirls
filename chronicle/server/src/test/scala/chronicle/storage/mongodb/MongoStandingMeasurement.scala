package chronicle.storage.mongodb

import chronicle.*
import chronicle.api.JobState
import java.nio.file.{Files, Path}
import java.util.UUID
import ponygirls.auth.IndexingService
import ponygirls.auth.mongodb.MongoAccounts
import scala.concurrent.duration.FiniteDuration

/** Synthetic standing metadata, using the product writers and indexes. No revision, vector, retrieval or
  * payload row is needed by these reads. Long-ended historical jobs remain when a source leaves the set. */
private[mongodb] final class MongoStandingPlant(fixture: MongoFixture) {
  private val earlier = Fixtures.config()
  val config = EmbeddingSpaceCases.space(earlier, "standing-measurement")
  val catalog = IndexProfileCatalog.current(config)
  private val old = IndexProfileCatalog.current(earlier).preferred
  val storage = fixture.storage(config)
  private val preferences = MongoAccounts.preferenceDocuments(IndexingService.Chronicle, config.indexingPolicy)
  private val timing = ModelsTiming.production
  storage.start(ArchiveDeclaration.of(config, catalog), _ => ())
  Registry.register(storage, List(old))

  def measured(bounds: MongoStandingRows.Bounds, observed: MongoStandingRows.Cost => Unit): MongoEmbeddingStanding =
    measured(bounds, timing.probeDeadline, timing.readDeadline, observed)
  def measured(bounds: MongoStandingRows.Bounds, probe: FiniteDuration, read: FiniteDuration,
      observed: MongoStandingRows.Cost => Unit): MongoEmbeddingStanding =
    new MongoEmbeddingStanding(storage, catalog.preferred, preferences, probe, read, bounds, observed)

  private val Dominant = "a"
  private val SharedReader = "b"
  private val PrivateOwner = "c"
  private val Mixed = 8
  private val Batch = 256
  private val HistoryDepth = 8
  private val RichHistoryEvery = 16
  private val Head = 3
  private var producerPadding = ""
  def wideProducer(bytes: Int): Unit = {
    require(size == 0)
    producerPadding = "x" * bytes
  }
  private def uuid(domain: Long, n: Int): UUID = new UUID(domain, n.toLong)
  def session(n: Int): UUID = uuid(1L, n)
  val privateSession: UUID = session(-1)
  private def generation(n: Int): UUID = uuid(2L, n)
  private def jobId(n: Int, rev: Int): UUID = uuid(3L + rev, n)
  private def source(n: Int, owner: String): StoredSource = {
    val variant = Math.floorMod(n, Mixed)
    val dead = variant == 0
    val at = if (variant == 3) Head - 1 else Head
    val pin = Option.when(!dead && variant != 1)(PublishedGeneration.Lineage(generation(n), at, generation(n), 0))
    StoredSource(session(n), owner, f"${n.toLong}%064x", Head, dead, if (dead) "" else s"standing-$n$producerPadding", None, pin)
  }
  private def create(unit: ponygirls.mongodb.WriteUnit, n: Int, owner: String): Unit = {
    val stored = source(n, owner)
    val variant = Math.floorMod(n, Mixed)
    stored.published.foreach { pin =>
      val profile = if (variant == 2 || variant == 6) config.profile else old.profile
      val publishingJob = if (profile == config.profile) jobId(n, pin.revision) else uuid(16L, n)
      val run = uuid(20L + pin.revision, n)
      GenerationDocs.insert(unit, StoredGeneration(pin.generation, stored.id, profile, GenerationRows.formats.head,
        pin.lineage, run, publishingJob, pin.revision, variant, if (variant == 6) 0 else variant + 1,
        Some(pin.version), None, retired = false, Some(Runs.root(pin.lineage))), None)
      putJob(unit, n, owner, pin.revision, JobState.Complete, 0L, profile, publishingJob)
    }
    val ready = variant == 2 || variant == 6
    if (!ready && variant != 7) putJob(unit, n, owner, Head, if (variant == 5) JobState.Queued else JobState.Failed, if (variant == 5) 1L else 0L)
    if (n % RichHistoryEvery == 4) {
      (1 until Head).foreach(rev => putJob(unit, n, owner, rev, JobState.Complete, 0L))
      // Additional occupiers of the same (source, revision) prefix cannot be used as the current job.
      (1 to HistoryDepth).foreach { i => putJob(unit, n, owner, Head, JobState.Complete, 0L, s"historical-$i", uuid(32L + i, n)) }
    }
  }
  private def putJob(unit: ponygirls.mongodb.WriteUnit, n: Int, owner: String, revision: Int, state: JobState, retry: Long): Unit =
    putJob(unit, n, owner, revision, state, retry, config.profile, jobId(n, revision))
  private def putJob(unit: ponygirls.mongodb.WriteUnit, n: Int, owner: String, revision: Int, state: JobState, retry: Long, profile: String, id: UUID): Unit =
    JobDocs.put(unit, StoredJob(id, session(n), owner, revision, profile, state, 0L, uuid(20L + revision, n), 0,
      None, None, None, 0, None, 0L, 0L, Some(unit.now), Some(false), 0, retry))

  private var size = 0
  private var ever = 0
  def heads: Int = size
  def setHeads(count: Int): Unit = {
    if (count > size) (size until count).grouped(Batch).foreach { batch =>
      storage.writing { unit => batch.foreach { n =>
        Sources.insert(unit, source(n, Dominant))
        if (n >= ever) create(unit, n, Dominant)
      }}
    }
    else (count until size).grouped(Batch).foreach { batch =>
      storage.writing(unit => batch.foreach(n => Sources.collection.in(unit).delete(session(n).toString)))
    }
    ever = math.max(ever, count)
    size = count
  }
  def pending(n: Int, value: Boolean): Unit = {
    require(n >= 0 && n < size && n % Mixed == 4)
    storage.writing(putJob(_, n, Dominant, Head, if (value) JobState.Queued else JobState.Failed, 0L))
  }
  def privateHead(): Unit = storage.writing { unit =>
    Sources.insert(unit, source(-1, PrivateOwner))
    create(unit, -1, PrivateOwner)
  }
  def overlap(from: Int, until: Int): Unit = storage.writing { unit =>
    (from until until).foreach { n =>
      val group = uuid(50L, n)
      Sharing.create(unit, group, SharedReader, s"Standing group $n")
      Sharing.add(unit, group, SharedReader)
      if (n % 2 == 0) Sharing.add(unit, group, Dominant)
    }
  }
  def stateHead: Long = storage.reading(_.head)
}

object MongoStandingMeasurement {
  private val Bounds = MongoStandingRows.production
  private val Sizes = Vector(500, 1500)
  private val LargestPlant = 9000
  private val ScaledWork = 2048
  private val WideBytes = 32 * 1024
  private val WideHeads = 320
  private def load: String = Files.readString(Path.of("/proc/loadavg")).takeWhile(_ != ' ')

  def main(arguments: Array[String]): Unit = MongoFixture { fixture =>
    val scaled = arguments.toList match {
      case Nil => false
      case "--scaled" :: Nil => true
      case _ => throw new IllegalArgumentException("expected no arguments or --scaled")
    }
    val plant = new MongoStandingPlant(fixture)
    plant.privateHead()
    plant.overlap(0, 20)
    val log = new StatementLog(fixture)
    var cost = MongoStandingRows.Cost(0L, 0L)
    def port(bounds: MongoStandingRows.Bounds): MongoEmbeddingStanding = plant.measured(bounds, cost = _)
    def result(body: => Any): String = try body.toString catch {
      case failure: DomainError => failure.code
      case failure: StorageFailure => s"${failure.failureClass}:${failure.state.getOrElse("unclassified") }"
    }
    def measure(name: String)(body: => Any): Unit = {
      val before = plant.stateHead
      var answer = ""
      var micros = 0L
      val beforeLoad = load
      val trace = log.during {
        cost = MongoStandingRows.Cost(0L, 0L)
        val began = System.nanoTime()
        answer = result(body)
        micros = (System.nanoTime() - began) / 1000L
      }
      require(!trace.exists(_.scanned) && plant.stateHead == before, s"standing scan or mutation: $name")
      val plans = trace.flatMap(_.plan).distinct.mkString(";")
      println(s"standing $name heads=${plant.heads} work=${cost.work} bson=${cost.bson} keys=${trace.map(_.keys).sum} docs=${trace.map(_.documents).sum} " +
        s"returned=${trace.map(_.answered).sum} calls=${trace.count(!_.further)} getMore=${trace.count(_.further)} micros=$micros load=$beforeLoad/${load} answer=$answer plans=$plans")
    }
    try {
      val normal = port(Bounds)
      for (size <- Sizes) {
        plant.setHeads(size)
        measure("dominant visible")(normal.visible("a"))
        measure("overlap visible")(normal.visible("b"))
        measure("archive")(normal.archive)
        measure("rebuilding absent")(normal.rebuilding)
        val late = (size - 5) / 8 * 8 + 4
        plant.pending(late, true); measure("rebuilding late")(normal.rebuilding); plant.pending(late, false)
        plant.pending(4, true); measure("rebuilding early")(normal.rebuilding); plant.pending(4, false)
      }
      measure("status shared")(normal.status("b", plant.session(4)))
      measure("status inaccessible")(normal.status("b", plant.privateSession))
      plant.overlap(20, 100)
      measure("status inaccessible 100 groups")(normal.status("b", plant.privateSession))
      plant.overlap(100, 102)
      measure("status inaccessible 102 groups")(normal.status("b", plant.privateSession))
      val statusFit = Bounds.copy(probesAndRows = cost.work.toInt)
      measure("status at scaled key fit")(port(statusFit).status("b", plant.privateSession))
      measure("status at scaled first key refusal")(port(statusFit.copy(probesAndRows = statusFit.probesAndRows - 1)).status("b", plant.privateSession))

      def boundary(name: String, largest: Int)(body: => Any): Unit = {
        var lo = 0
        var hi = largest
        def fits(n: Int): Boolean = {
          plant.setHeads(n)
          try { body; true } catch {
            case failure: StorageFailure if failure.failureClass == StorageFailureClass.UnitTooLarge => false
          }
        }
        require(fits(lo) && !fits(hi), s"$name must bracket its capacity boundary")
        while (hi - lo > 1) {
          val at = (lo + hi) / 2
          if (fits(at)) lo = at else hi = at
        }
        plant.setHeads(lo); measure(s"$name fit")(body)
        plant.setHeads(hi); measure(s"$name first refusal")(body)
      }
      val limited = if (scaled) port(Bounds.copy(probesAndRows = ScaledWork)) else normal
      val largest = if (scaled) Sizes.last else LargestPlant
      val label = if (scaled) " scaled" else ""
      boundary(s"dominant visible$label", largest)(limited.visible("a"))
      boundary(s"overlap visible$label", largest)(limited.visible("b"))
      boundary(s"archive$label", largest)(limited.archive)
      boundary(s"rebuilding absent$label", largest)(limited.rebuilding)
      plant.pending(4, true); measure("rebuilding early above exhaustion envelope")(limited.rebuilding); plant.pending(4, false)

      plant.setHeads(0)
      plant.wideProducer(WideBytes)
      boundary("archive wide BSON", WideHeads)(normal.archive)
    } finally log.close()
  }
}
