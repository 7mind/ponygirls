package chronicle.storage.clickhouse

import cats.effect.IO
import chronicle.Uploads
import chronicle.storage.files.ObjectId
import chronicle.api.UploadPhase
import java.util.UUID
import ponygirls.clickhouse.{Parameter, ReadView, SnapshotQuery, SnapshotTable, WriteView}

private[clickhouse] object ClickHouseUploadMaintenance {
  import ChronicleKinds.*
  import ClickHouseUploadRows.*

  private def settled(view: WriteView, a: StoredUpload, parts: Vector[StoredUploadPart], forget: Boolean): Unit = {
    if (!ClickHouseUploadFiles.ended(a) || parts.exists(_.file.nonEmpty)) Stored.broken(Upload)
    if (forget) {
      if (a.history.nonEmpty && (!view.get(Intent.name, intentKey(a)).exists(row => binding(row) == intended(a)) ||
        parts.exists(_.segment.nonEmpty))) Stored.broken(Upload)
      parts.foreach(p => view.delete(Part.name, Part.key(a.id, p.ordinal)))
      view.delete(Intent.name, intentKey(a))
      view.delete(Upload.name, Upload.key(a.id))
    } else {
      parts.filter(p => p.segment.nonEmpty || (a.parts == 1 && p.ends.nonEmpty))
        .foreach(p => view.put(partRow(p.released(keepEnds = a.parts > 1))))
      view.put(attemptRow(a.copy(frontier = a.frontier.copy(pending = Set.empty), cleaned = true)))
    }
    if (!a.cleaned) dropPurgeCursor(view, a)
  }

  final case class PrivateErase(upload: UUID, ordinal: Int, id: ObjectId)
  private def nextFile(parts: Vector[StoredUploadPart]): Option[PrivateErase] =
    parts.iterator.flatMap(p => p.file.map(PrivateErase(p.upload, p.ordinal, _))).nextOption()

  /** The purge marker keeps the identity used before a committed source id existed. No open or committed upload
    * owns private work here: mark ended the former, and the latter transferred its stages at the switch. */
  private def purgeAttempt(view: ReadView, owner: String, source: UUID): Option[StoredUpload] = {
    val marker = view.get(PurgeQ.name, PurgeQ.key(source)).getOrElse(Stored.broken(PurgeQ))
    val key = marker.columns.s1
    if (marker.body != owner) Stored.broken(PurgeQ)
    // Older purge markers predate private upload work.
    if (key.isEmpty) None
    else view.range(UploadPurge.page(owner, key)(None, 1)).headOption.map { cursor =>
      val attempt = required(view, Stored.id(UploadPurge, Stored.parts(UploadPurge, cursor.key)(2)))
      if (attempt.owner != owner || attempt.key != key || attempt.cleaned || !ClickHouseUploadFiles.ended(attempt)) Stored.broken(UploadPurge)
      attempt
    }
  }
  def pendingPurgeFile(view: ReadView, owner: String, source: UUID): Option[PrivateErase] =
    purgeAttempt(view, owner, source).flatMap(a => nextFile(partsOf(view, a)))

  def eraseSource(view: WriteView, owner: String, source: UUID): Boolean = purgeAttempt(view, owner, source).exists { a =>
    val parts = partsOf(view, a)
    // Leave the source and attempt cursors until the physical acknowledgement no longer names this part.
    if (nextFile(parts).isEmpty) settled(view, a, parts, forget = false)
    true
  }

  def abortForPurge(view: WriteView, owner: String, key: String, source: UUID): Unit = active(view, owner, key).foreach { pointer =>
    val attempt = required(view, pointer.id)
    if (attempt.owner != owner || attempt.key != key || attempt.source != source || attempt.lease != pointer.lease) Stored.broken(UploadSrc)
    end(view, attempt, UploadPhase.Aborted, Some(Uploads.purged), None)
  }

  private def next(view: WriteView): Either[PrivateErase, Boolean] = {
    val stop = micros(Math.subtractExact(view.stamp, Uploads.retention.toMillis))
    val open = phase(UploadPhase.Open)
    val committed = phase(UploadPhase.Committed)
    val candidate = view.select(SnapshotQuery(s"SELECT key FROM attempts WHERE (n1 = $open AND t1 <= {now:Int64}) OR " +
      s"(n1 NOT IN ($open, $committed) AND (n2 = 0 OR t1 < {retain:Int64})) ORDER BY key ASC LIMIT 1",
      List(SnapshotTable("attempts", Upload.name, "")), List("now" -> Parameter.Whole(micros(view.stamp)), "retain" -> Parameter.Whole(stop)))) {
      row => Stored.id(Upload, row.text("key"))
    }.headOption
    candidate.fold[Either[PrivateErase, Boolean]](Right(false)) { id =>
      val before = required(view, id)
      val current = if (before.phase == UploadPhase.Open) {
        if (before.lease > view.stamp) Stored.broken(Upload)
        end(view, before, UploadPhase.Expired, None, None)
      } else before
      val forget = current.endedMicros.exists(_ < stop)
      if (current.cleaned && !forget) Stored.broken(Upload)
      val parts = partsOf(view, current)
      nextFile(parts).toLeft {
        settled(view, current, parts, forget)
        true
      }
    }
  }

  private[clickhouse] def step(view: WriteView): Boolean = next(view).fold(_ => Stored.broken(Part), identity)

  val UnitName = "sweepUploads"
  def sweep(storage: ClickHouseStorage): IO[Unit] = IO.blocking {
    storage.unit(UnitName)(next) match {
      case Left(work) =>
        val fs = storage.filePlacement.getOrElse(ClickHouseFileRows.bindingFailure())
        new ClickHouseFileRecovery(storage, fs).continueUpload(work)
      case Right(more) => more
    }
  }.iterateWhile(identity).void
}
