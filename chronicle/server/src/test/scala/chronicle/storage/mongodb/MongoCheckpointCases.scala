package chronicle.storage.mongodb

import chronicle.*
import chronicle.api.JobState
import io.circe.Json
import java.util.UUID
import org.bson.BsonDocument
import ponygirls.mongodb.WriteUnit
import scala.concurrent.duration.*

/** What the suites of the annotation ledger and of accepted work on the MongoDB storage share: a started storage
  * under limits and a seam of the case's own, and jobs that hold claims as a take hands them out, over sources,
  * revisions and jobs that the cases plant through each concern's writer ([[MongoPlanting]], `JobDocs`). */
trait MongoCheckpointCases extends munit.FunSuite {
  override val munitTimeout: Duration = 2.minutes
  protected val config: Config = Fixtures.config()
  protected val profile: String = IndexProfileCatalog.current(config).preferred.profile
  protected def declared(of: Config): ArchiveDeclaration = ArchiveDeclaration.of(of, IndexProfileCatalog.current(of))
  /** A storage over a store of its own on the fixture's database, started with the suites' configuration. */
  protected def started(fixture: MongoFixture, limits: Limits = Limits.production, seam: UnitSeam = UnitSeam.none): MongoStorage = {
    val storage = fixture.storage(fixture.store(), config, limits, seam)
    storage.start(declared(config), _ => ())
    storage
  }
  /** What a case reads of the storage's ledger and accepted work beside its ports. */
  protected def hooks(of: MongoStorage): MongoCheckpointHooks = new MongoCheckpointHooks { protected def storage: MongoStorage = of }
  /** The limits of production with these bounds of the ledger and of accepted work. */
  protected def bounded(checkpoints: CheckpointLimits): Limits = Limits.production.copy(jobs = Limits.production.jobs.copy(checkpoints = checkpoints))
  /** The lease of the planted jobs, in seconds from the store's clock. */
  protected val lease = 300
  /** A job that is Running under a lease, and the claim that holds it. */
  protected final case class Held(job: StoredJob, claim: Claim)
  /** The claim that holds `job`, as a take hands it out: of the job's fence, run and epochs, bound to an envelope
    * and a reader of its own over `count` messages, with the attempt of the job's budget epoch. */
  protected def claimOf(job: StoredJob, count: Int = 0): Claim = {
    val snapshot = Fixtures.snapshot()
    val messages = ClaimedMessages.decoded(List.tabulate(count)(position => chronicle.api.Message(s"m$position", None, "user", s"message $position", None, position)))
    Claim(job.id, job.source, job.revision, job.fence, job.profile, snapshot, job.owner, job.targetEpoch, job.run, RevisionBinding.captured(UUID.randomUUID(), job.source, job.revision, snapshot, messages),
      messages, new MongoAttempt(job.retryEpoch), job.indexingEpoch)
  }
  /** A source of `owner` with its first revision, which holds no content. */
  protected def planted(storage: MongoStorage, owner: String = "a"): UUID = storage.writing { unit =>
    val id = UUID.randomUUID(); val described = Fixtures.snapshot()
    MongoPlanting.revision(unit, id, 1, described, None)
    MongoPlanting.source(unit, id, owner, 1, described, tombstone = false, None)
    id
  }
  /** The job of the revision `revision` of `source` under `of`, a profile, Running under a lease from the unit's
    * clock, in a run of its own, with the claim that holds it. A revision beyond the source's head becomes its
    * head, with a document of its own. */
  protected def claimed(unit: WriteUnit, source: UUID, revision: Int, of: String): Held = {
    val stored = Sources.get(unit, source).getOrElse(fail(s"no source $source"))
    if (revision > stored.head) {
      MongoPlanting.revision(unit, source, revision, Fixtures.snapshot(), None)
      Sources.advance(unit, source, revision)
    }
    val job = StoredJob(UUID.randomUUID(), source, stored.owner, revision, of, JobState.Running, 1L, UUID.randomUUID(), 1, Some(unit.now.plusSeconds(lease.toLong)), None, None, 0, None, 0L, 0L,
      Some(unit.now), Some(false), 0, 0L)
    JobDocs.put(unit, job)
    Held(job, claimOf(job))
  }
  protected def claimed(storage: MongoStorage, source: UUID, revision: Int): Held = storage.writing(claimed(_, source, revision, profile))
  /** A source of owner a at its first revision with that revision's job, claimed. */
  protected def claimed(storage: MongoStorage): Held = claimed(storage, planted(storage), 1)
  /** The job as `change` makes it, written in the place of its document, with the claim that holds it then. */
  protected def replanted(storage: MongoStorage, job: StoredJob)(change: StoredJob => StoredJob): Held = storage.writing { unit =>
    val changed = change(job)
    JobDocs.put(unit, changed)
    Held(changed, claimOf(changed))
  }
  /** A case's places around the named units of a storage, each told the unit's name: `asked` runs when an operation
    * is about to make a unit, after whatever it read first and on its caller's thread; `before` once the unit's
    * state is taken and before its work; `after` once its work has returned and before the unit ends. So a case lets
    * another process commit between an operation's read and its unit, or while a unit of this process is open. */
  protected final class Around extends UnitSeam {
    @volatile var asked: String => Unit = _ => ()
    @volatile var before: String => Unit = _ => ()
    @volatile var after: String => Unit = _ => ()
    def unit[A](name: String, work: WriteUnit => A): WriteUnit => A = {
      asked(name)
      unit => {
        unit.head
        before(name)
        val answer = work(unit)
        after(name)
        answer
      }
    }
    def left(name: String): Unit = ()
    def part(part: StagedPart): Unit = ()
  }
  /** The key of the claim's decision of `window`, for an input of the window's own, with a content hash. */
  protected def decision(claim: Claim, window: Int): CheckpointKey = IndexCheckpoints.annotation(claim, window, Json.fromString(s"the input of window $window"))
  /** The key of an embedding part of the claim's run. */
  protected def part(claim: Claim, window: Int, part: Int): CheckpointKey = IndexCheckpoints.key(claim, IndexingStage.Embedding, window, part, "synthetic-space", Json.fromString(s"slice $window $part"))
  protected def value(label: String): Json = Json.obj("accepted" -> Json.fromString(label))
  /** The writing units that the store has committed. */
  protected def head(storage: MongoStorage): Long = storage.reading(_.head)
  protected def code(body: => Any): String = intercept[DomainError](body).code
  protected def refusal(body: => Any): DomainError = intercept[DomainError](body)
  protected val stale: DomainError = DomainError("stale-claim", "indexing claim is no longer current")
  /** The class and the state of the storage failure that `body` ends with, of Chronicle's type or of the stores'
    * common one. */
  protected def failed(body: => Any): (StorageFailureClass, Option[String]) = {
    val error = intercept[Throwable](body)
    StorageFailure.classOf(error).getOrElse(throw error) -> StorageFailure.state(error)
  }
  /** The documents of a collection as the server holds them, in the order of their keys, and their keys. */
  protected def rows(fixture: MongoFixture, collection: Collection): Vector[BsonDocument] = fixture.db.rows(collection.name)
  protected def keys(fixture: MongoFixture, collection: Collection): Vector[String] = rows(fixture, collection).map(_.getString("_id").getValue)
  /** A number as a key holds it: zero-padded to ten digits, and an epoch to nineteen. */
  protected def ten(number: Int): String = "%010d".format(number)
  protected def nineteen(number: Long): String = "%019d".format(number)
  /** Every document of the ledger, the windows, the accepted work and the values, by its collection and its key. */
  protected def kept(fixture: MongoFixture): Map[(String, String), BsonDocument] =
    CheckpointPorts.collections.flatMap(collection => rows(fixture, collection).map(row => (collection.name, row.getString("_id").getValue) -> row)).toMap
}
