package chronicle.storage.mongodb

import cats.effect.IO
import chronicle.*
import chronicle.api.*
import com.mongodb.client.model.Filters
import java.nio.charset.StandardCharsets.UTF_8
import java.time.Clock
import java.util.UUID
import java.util.concurrent.CountDownLatch
import ponygirls.mongodb.{Doc, Query, Stored}
import scala.concurrent.duration.FiniteDuration

/** Holds a real writer at the file port's decision, with the normal writer queue still active. */
private[mongodb] final class FileGate {
  private final class Hold(val point: UploadPoint) {
    val reached = new CountDownLatch(1)
    val release = new CountDownLatch(1)
  }
  @volatile private var held = Option.empty[Hold]
  def stop(point: UploadPoint): Unit = held.filter(_.point == point).foreach { work =>
    work.reached.countDown()
    Check(work.release.await(UploadHooks.patience.toMillis, java.util.concurrent.TimeUnit.MILLISECONDS), "test", s"the held $point was not released")
  }
  def around[A](point: UploadPoint)(unit: => A)(meanwhile: => Unit): A = {
    val hold = new Hold(point)
    require(held.isEmpty, "one file operation is held at a time")
    held = Some(hold)
    val (_, task) = UploadHooks.started("mongo-store-held")(unit)
    val side = scala.util.Try {
      Check(UploadHooks.await(hold.reached.getCount == 0 || task.isDone) && !task.isDone, "test", s"the unit ended without reaching $point")
      meanwhile
    }
    held = None
    hold.release.countDown()
    side.fold(error => { scala.util.Try(UploadHooks.outcome(task)); throw error }, _ => UploadHooks.outcome(task))
  }
}

trait MongoFileHooks {
  protected def storage: MongoStorage
  protected def fileGate: FileGate
  def uploads(config: Config, policy: UploadPolicy): UploadStore = storage.uploads(config, policy)
  def raws(windowBytes: Int): RawStore = storage.raws(windowBytes)
  def uploadRecord(id: UUID): Option[UploadRecord] = storage.reading(unit => UploadRows.get(unit, id).map(a => UploadRecord(a.attempt, a.phase, a.cleaned)))
  def stagedMessages(id: UUID): Int = storage.reading(unit => UploadRows.get(unit, id).filter(_.phase != UploadPhase.Committed)
    .fold(0)(a => UploadRows.stagedMessageCount(unit, id, a.parts)))
  def liveUploads(owner: String): Int = storage.reading(UploadRows.live(_, owner))
  def held[A](point: UploadPoint)(unit: => A)(meanwhile: => Unit): A = fileGate.around(point)(unit)(meanwhile)
  def arriving[A](unit: => A): Arrival[A] = {
    val (thread, task) = UploadHooks.started("mongo-store-arriving")(unit)
    def queued: Boolean = thread.getStackTrace.exists(frame => frame.getClassName == "ponygirls.mongodb.Gate") &&
      thread.getStackTrace.exists(frame => frame.getClassName == "java.util.concurrent.Semaphore" && frame.getMethodName == "tryAcquire")
    Check(UploadHooks.await(queued || task.isDone) && !task.isDone, "test", "the arriving unit does not wait for the unit in flight")
    new Arrival(task)
  }
  def passLease(id: UUID): Unit = {
    def passed: Boolean = storage.reading(unit => UploadRows.get(unit, id).exists(a => !a.expires.isAfter(unit.now)))
    Check(UploadHooks.await(passed), "test", "the attempt's lease did not pass")
  }

  // These fixture operations supply the boundary of the file contracts, not the owner's mutation port.
  def auth(declared: Config): Auth = auth(declared, new JobBudget(JobLimits.production, Clock.systemUTC()))
  def auth(declared: Config, jobs: JobBudget): Auth = Auth.over(storage.accounts, MongoFileHooks.noMutations, declared, jobs, storage.accountClock)
  private def group(owner: String, reader: String): String = UUID.nameUUIDFromBytes(Keys.of(Keys.text(owner), Keys.text(reader)).getBytes(UTF_8)).toString
  private def membership(group: String, user: String): String = Keys.of(Keys.text(group), Keys.text(user))
  def share(owner: String, reader: String): Unit = storage.writing { unit =>
    val id = group(owner, reader)
    List(owner, reader).foreach(user => Sharing.members.in(unit).put(Doc("_id" -> Doc.text(membership(id, user)), "group" -> Doc.text(id), "user" -> Doc.text(user))))
  }
  def revokeSharing(owner: String, reader: String): Unit = storage.writing { unit => Sharing.members.in(unit).delete(membership(group(owner, reader), reader)); () }
  def purge(id: UUID): Unit = storage.writing { unit =>
    val found = Sources.get(unit, id).getOrElse(Reads.noSession)
    MongoFilePurge.abortUploads(unit, found, storage.limits.unit)
    Sources.collection.in(unit).put(Sources.document(found.copy(tombstone = true, published = None)))
    Epochs.secure(unit, 1)
  }
  def leftBehind(id: UUID): Int = storage.reading { unit =>
    Revisions.collection.in(unit).all(Query(Keys.under(Keys.id(id))).projected(ContentRows.only("base")))
      .map(row => Stored(Revisions.collection.name, row).int("base")).distinct.size
  }
  protected def deleteFixturePurges: IO[Unit] = IO.blocking {
    val ids = storage.reading(unit => Sources.collection.in(unit).all(Query(Filters.eq("tombstone", true))).map(Sources.source).map(_.id))
    val bounds = storage.limits.unit
    ids.foreach { id =>
      while (storage.writing(unit => MongoFilePurge.deleteRaw(unit, id, bounds.documents.toLong, bounds.indexEntries.toLong, storage.limits.content.unitBytes))) {}
      val tables = Vector(Heads.collection, Pieces.collection, Revisions.collection).map(_ -> Keys.under(Keys.id(id)))
      var left = tables
      while (left.nonEmpty) left = storage.writing(unit => Ingest.clear(unit, left, bounds.documents.toLong, bounds.indexEntries.toLong, storage.limits.content.unitBytes))
    }
  }
}

private[mongodb] object MongoFileHooks {
  val parts: Set[StorePart] = Set(StorePart.Uploads, StorePart.Raw)
  val noMutations: OwnerMutations = new OwnerMutations {
    private def absent: Nothing = throw new NotBuilt("OwnerMutations", None)
    def mutate[A](owner: String)(work: OwnerUnit => A): A = absent
    def groups(user: String): GroupsResult = absent
    def receipt(owner: String, request: UUID): Result = absent
    def retryFailedPlan(owner: String): RetryFailedPlan = absent
    def reindexPlan(owner: String)(judged: AccountReading => Unit): OwnerReindexPreview = absent
    def profileSwitchPlan(owner: String)(judged: AccountReading => Unit): OwnerProfileSwitch.Preview = absent
    def reindexStatus(owner: String, request: UUID)(judged: AccountReading => Unit): ReindexStatusResult = absent
  }
}
