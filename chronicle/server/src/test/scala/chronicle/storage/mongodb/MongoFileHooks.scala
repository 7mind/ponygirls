package chronicle.storage.mongodb

import chronicle.*
import chronicle.api.*
import java.util.UUID
import java.util.concurrent.CountDownLatch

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
  def passLease(id: UUID): Unit = {
    def passed: Boolean = storage.reading(unit => UploadRows.get(unit, id).exists(a => !a.expires.isAfter(unit.now)))
    Check(UploadHooks.await(passed), "test", "the attempt's lease did not pass")
  }
}

private[mongodb] object MongoFileHooks {
  val parts: Set[StorePart] = Set(StorePart.Uploads, StorePart.Raw)
}
