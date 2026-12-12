package chronicle.storage.clickhouse

import cats.effect.IO
import chronicle.{UploadPolicy, Uploads}
import chronicle.api.UploadPhase
import java.util.UUID
import ponygirls.clickhouse.{Parameter, SnapshotQuery, SnapshotTable, WriteView}

private[clickhouse] object ClickHouseUploadMaintenance {
  import ChronicleKinds.*
  import ClickHouseUploadRows.*

  private def settled(view: WriteView, a: StoredUpload, forget: Boolean): Unit = {
    if (a.phase == UploadPhase.Open || a.phase == UploadPhase.Committed) Stored.broken(Upload)
    val parts = partsOf(view, a)
    if (forget) {
      parts.foreach(p => view.delete(Part.name, Part.key(a.id, p.ordinal)))
      view.delete(Intent.name, Intent.key(a.owner, a.key, a.requestId, a.serial))
      view.delete(Upload.name, Upload.key(a.id))
    } else {
      parts.filter(_.segment.nonEmpty).foreach(p => view.put(partRow(p.released)))
      view.put(attemptRow(a.copy(frontier = a.frontier.copy(pending = Set.empty), cleaned = true)))
    }
    if (!a.cleaned) view.delete(UploadPurge.name, UploadPurge.key(a.source, a.id))
  }

  /** A source-keyed cursor survives erasure of any revision. No live or committed upload should own private work
    * on a tombstoned source: the former was ended by mark, and the latter transferred its stages at the switch. */
  def eraseSource(view: WriteView, owner: String, source: UUID): Boolean =
    view.range(UploadPurge.page(source)(None, 1)).headOption.exists { cursor =>
      val attempt = required(view, Stored.id(UploadPurge, Stored.parts(UploadPurge, cursor.key)(1)))
      if (attempt.owner != owner || attempt.source != source || attempt.cleaned) Stored.broken(UploadPurge)
      settled(view, attempt, forget = false)
      true
    }

  def abortForPurge(view: WriteView, owner: String, key: String, source: UUID): Unit = active(view, owner, key).foreach { pointer =>
    val attempt = required(view, pointer.id)
    if (attempt.owner != owner || attempt.key != key || attempt.source != source || attempt.lease != pointer.lease) Stored.broken(UploadSrc)
    end(view, attempt, UploadPhase.Aborted, Some(Uploads.purged), None)
  }

  private def step(view: WriteView): Boolean = {
    val stop = view.stamp - Uploads.retention.toMillis
    val open = phase(UploadPhase.Open)
    val committed = phase(UploadPhase.Committed)
    val candidate = view.select(SnapshotQuery(s"SELECT key FROM attempts WHERE (n1 = $open AND t1 <= {now:Int64}) OR " +
      s"(n1 NOT IN ($open, $committed) AND (n2 = 0 OR t1 < {retain:Int64})) ORDER BY key ASC LIMIT 1",
      List(SnapshotTable("attempts", Upload.name, "")), List("now" -> Parameter.Whole(micros(view.stamp)), "retain" -> Parameter.Whole(micros(stop))))) {
      row => Stored.id(Upload, row.text("key"))
    }.headOption
    candidate.exists { id =>
      val before = required(view, id)
      val current = if (before.phase == UploadPhase.Open) {
        if (before.lease > view.stamp) Stored.broken(Upload)
        end(view, before, UploadPhase.Expired, None, None)
      } else before
      val forget = current.terminal.exists(_ < stop)
      if (current.cleaned && !forget) Stored.broken(Upload)
      settled(view, current, forget)
      true
    }
  }

  val UnitName = "sweepUploads"
  def sweep(storage: ClickHouseStorage): IO[Unit] = IO.blocking(storage.unit(UnitName)(step)).iterateWhile(identity).void
}
