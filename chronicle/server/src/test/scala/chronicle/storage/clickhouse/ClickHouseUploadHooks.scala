package chronicle.storage.clickhouse

import chronicle.*
import chronicle.api.UploadPhase
import java.util.UUID
import java.util.concurrent.{CountDownLatch, TimeUnit}
import java.util.concurrent.atomic.AtomicReference
import ponygirls.clickhouse.{Parameter, SnapshotQuery, SnapshotTable}
import scala.concurrent.duration.FiniteDuration

trait ClickHouseUploadHooks extends ClickHouseUnbuiltHooks with ClickHouseJobHooks { self: ClickHouseStore =>
  import ChronicleKinds.{Part, Upload}
  import ClickHouseUploadRows.*

  private final case class Hold(point: String, run: () => Unit)
  private val point = new AtomicReference[Option[Hold]](None)
  private def decided(name: String): Unit = point.get() match {
    case entry @ Some(hold) if hold.point == name && point.compareAndSet(entry, None) => hold.run()
    case _ => ()
  }
  override def uploads(config: Config, policy: UploadPolicy): UploadStore = storage.uploadStore(config, policy, decided)
  override def uploadRecord(upload: UUID): Option[UploadRecord] = storage.reading(view => get(view, upload).map(a => UploadRecord(a.serial, a.phase, a.cleaned)))
  override def stagedMessages(upload: UUID): Int = storage.reading { view =>
    get(view, upload).fold(0) { a =>
      val slot = ChronicleTables.SegmentTables.indexOf(ChronicleTables.Messages) + 1
      Math.toIntExact(view.select(SnapshotQuery(s"SELECT count() AS messages FROM ${ChronicleTables.Messages.name} " +
        s"WHERE namespace = {owner:String} AND source = {source:String} AND stage IN (SELECT a1[$slot] FROM names)",
        List(SnapshotTable("names", Part.name, Part.prefix(upload))),
        List("owner" -> Parameter.Text(a.owner), "source" -> Parameter.Text(a.source.toString))))(_.whole("messages")).head)
    }
  }
  override def liveUploads(owner: String): Int = storage.reading(ClickHouseUploads.liveCount(_, owner))
  override def advance(duration: FiniteDuration): Unit = {
    super.advance(duration)
    storage.writing { view =>
      Users.rest(view, Upload, view.range(Upload.page()(None, Users.PageRows))).map(attempt(_, view.stamp)).foreach { a =>
        if (a.phase == UploadPhase.Open) putOpen(view, a.copy(lease = a.lease - duration.toMillis))
        else if (a.phase != UploadPhase.Committed) view.put(attemptRow(a.copy(terminal = a.terminal.map(_ - duration.toMillis))))
      }
    }
  }

  override def held[A](where: UploadPoint)(unit: => A)(meanwhile: => Unit): A = {
    val name = where match {
      case UploadPoint.Open => ClickHouseUploads.OpenUnit
      case UploadPoint.Part => ClickHouseUploads.PartUnit
      case UploadPoint.Commit => ClickHouseUploads.CommitUnit
    }
    val reached = new CountDownLatch(1)
    val release = new CountDownLatch(1)
    val hold = Some(Hold(name, () => {
      reached.countDown()
      Check(release.await(6 * UploadHooks.patience.toSeconds, TimeUnit.SECONDS), "test", s"the unit held at $where was never let go")
    }))
    Check(point.compareAndSet(None, hold), "test", "the fixture already holds an upload")
    val (_, task) = UploadHooks.started("clickhouse-upload-held")(unit)
    try {
      if (UploadHooks.await(reached.getCount == 0L || task.isDone) && reached.getCount != 0L) UploadHooks.outcome(task)
      Check(reached.getCount == 0L, "test", s"the unit ended without reaching $where")
      meanwhile
    } finally {
      point.compareAndSet(hold, None)
      release.countDown()
    }
    UploadHooks.outcome(task)
  }

  override def passLease(upload: UUID): Unit = {
    val deadline = storage.reading(view => required(view, upload).lease)
    Check(UploadHooks.await(storage.reading(_.stamp) >= deadline), "test", "the server did not pass the held upload's lease")
  }
}
