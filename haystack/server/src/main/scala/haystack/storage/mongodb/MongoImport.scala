package haystack.storage.mongodb

import cats.effect.IO
import cats.syntax.all.*
import haystack.domain.QualifiedId
import haystack.storage.{ImportFence, ImportProgress, ImportRules, ImportSource, ImportState, RecordedWrite, RevisionSnapshot, StoreImport, TransferRefusal, TransferRefused}
import ponygirls.auth.AccountRecord
import ponygirls.auth.mongodb.MongoAccounts
import ponygirls.mongodb.{Doc, MongoStore, Query, ReadUnit, Stored, WriteUnit}
import ponygirls.retrieval.mongodb.MongoRetrieval
import ponygirls.storage.{StorageFailure, StorageFailureClass}

/** A piece and its progress are one transaction. The target's own retirement marker is not a source retirement. */
private[mongodb] final class MongoImport(store: MongoStore, items: MongoItemRepository) extends StoreImport {
  import Documents.*
  import MongoStorage.*
  import MongoImport.*

  private def read(unit: ReadUnit): Option[Marker] = unit.in(Metadata).get(ImportKey).map { doc =>
    val held = Stored(Metadata, doc)
    val open = held.textOption("item").map { id =>
      ImportRules.OpenItem(QualifiedId.decodeKey(id), held.long("revision"), instant(held, "createdAt"), held.text("createdBy"))
    }
    Marker(ImportSource(held.text("origin"), held.text("content")), ImportProgress(held.long("sequence"), held.text("resume")), open, held.flag("complete"))
  }
  private def save(unit: WriteUnit, marker: Marker): Unit = write(unit, Metadata, Doc(
    "_id" -> text(ImportKey), "origin" -> text(marker.source.origin), "content" -> text(marker.source.content),
    "sequence" -> Doc.long(marker.progress.sequence), "resume" -> text(marker.progress.resume), "complete" -> Doc.flag(marker.complete),
    "item" -> Doc.optional(marker.open)(open => text(open.key.qualified)), "revision" -> Doc.optional(marker.open)(open => Doc.long(open.revision)),
    "createdAt" -> Doc.optional(marker.open)(open => text(open.createdAt.toString)), "createdBy" -> Doc.optional(marker.open)(open => text(open.createdBy))))

  private def empty(unit: ReadUnit): Boolean =
    !Collections.exists(name => unit.in(name).first(Query.all).nonEmpty) && !MongoAccounts.hasData(unit) && !MongoRetrieval.hasData(unit)
  private def number(layout: Option[String]): Option[Int] = layout.collect { case Numbered(n, _) => n.toInt }
  private def importing(unit: ReadUnit): Marker = {
    if (!value(unit, LayoutKey).contains(ImportingLayout)) refuse(TransferRefusal.NotImporting)
    read(unit).filterNot(_.complete).getOrElse(refuse(TransferRefusal.NotImporting))
  }
  def importState: IO[ImportState] = IO.blocking {
    prepare(store)
    store.read { unit => read(unit) match {
      case None => if (empty(unit)) ImportState.Empty else ImportState.Occupied
      case Some(marker) =>
        val layout = value(unit, LayoutKey)
        if (layout.exists(retired)) ImportState.Retired(marker.source)
        else number(layout) match {
          case Some(n) if n == LayoutVersion || (n < LayoutVersion && marker.complete) =>
            if (marker.complete) ImportState.Complete(marker.source) else ImportState.Unfinished(marker.source, marker.progress)
          case Some(n) if n < LayoutVersion => ImportState.OtherBuild(marker.source, later = false)
          case _ => ImportState.OtherBuild(marker.source, later = true)
        }
    }}
  }
  def beginImport(activityProjectId: String, source: ImportSource, resume: String): IO[Unit] = IO.blocking {
    QualifiedId.encodeComponent(activityProjectId)
    prepare(store)
    MongoAccounts.prepareCollections(store)
    MongoRetrieval.prepareCollections(store)
    store.write { unit =>
      if (!empty(unit)) refuse(TransferRefusal.TargetOccupied)
      MongoAccounts.initializeLayout(unit)
      MongoRetrieval.initialize(unit)
      set(unit, LayoutKey, ImportingLayout)
      set(unit, ActivityKey, activityProjectId)
      save(unit, Marker(source, ImportProgress(0L, resume), None, complete = false))
    }
  }
  private def next(unit: ReadUnit, sequence: Long): Marker = {
    val marker = importing(unit)
    if (sequence != marker.progress.sequence + 1) refuse(TransferRefusal.OutOfOrder)
    marker
  }
  private def piece(sequence: Long, resume: String)(take: (WriteUnit, Marker) => Marker): IO[Unit] = IO.blocking(store.write { unit =>
    val marker = next(unit, sequence)
    try save(unit, take(unit, marker).copy(progress = ImportProgress(sequence, resume)))
    catch { case _: IllegalArgumentException => refuse(TransferRefusal.InvalidRecord) }
  })
  def importRevisions(sequence: Long, records: Vector[RevisionSnapshot], resume: String): IO[Unit] = piece(sequence, resume) { (unit, marker) =>
    val open = records.foldLeft(marker.open) { (previous, record) =>
      val (following, stored) = ImportRules.next(previous, record)
      if (previous.isEmpty && unit.in(Items).get(stored.key.qualified).nonEmpty) refuse(TransferRefusal.Duplicate)
      items.saveRevision(unit, stored, record.tokenId, record.current)
      following
    }
    marker.copy(open = open)
  }
  def importWrites(sequence: Long, records: Vector[RecordedWrite], resume: String): IO[Unit] = piece(sequence, resume) { (unit, marker) =>
    records.foreach { record =>
      ImportRules.write(record)
      val key = writeKey(record.userId, record.tokenId, record.requestId)
      if (unit.in(Writes).get(key).nonEmpty) refuse(TransferRefusal.Duplicate)
      items.saveWrite(unit, key, record)
    }
    marker
  }
  def importAccounts(sequence: Long, records: Vector[AccountRecord], resume: String): IO[Unit] =
    piece(sequence, resume) { (unit, marker) =>
      TransferRefused.accounts(MongoAccounts.imported(unit, records))
      marker
    }
  def completeImport(sequence: Long): IO[Unit] = complete(sequence, _ => ())
  override def completeVerifiedImport(sequence: Long, fence: ImportFence): IO[Unit] = fence match {
    case ImportFence.Head(head) => complete(sequence, unit => {
      if (unit.head != head) refuse(TransferRefusal.SourceChanged)
    }).adaptError {
      // A concurrent writer after the snapshot check can still win the runtime's commit fence.
      case failure if StorageFailure.classOf(failure).contains(StorageFailureClass.ConflictWithWriter) => TransferRefused(TransferRefusal.SourceChanged)
    }
    case ImportFence.Unfenced => IO.raiseError(new IllegalStateException("MongoDB completion requires its verified head"))
  }
  private def complete(sequence: Long, check: WriteUnit => Unit): IO[Unit] = IO.blocking(store.write { unit =>
    check(unit)
    val marker = importing(unit)
    if (sequence != marker.progress.sequence) refuse(TransferRefusal.OutOfOrder)
    if (marker.open.nonEmpty) refuse(TransferRefusal.BrokenChain)
    set(unit, LayoutKey, LayoutText)
    save(unit, marker.copy(complete = true))
  })
  def retireImport(source: ImportSource): IO[Unit] = IO.blocking {
    prepare(store)
    store.write { unit =>
      if (!read(unit).exists(_.source == source)) refuse(TransferRefusal.NotOfSource)
      val layout = value(unit, LayoutKey)
      if (!layout.exists(retired)) {
        if (!number(layout).exists(_ <= LayoutVersion)) refuse(TransferRefusal.LaterLayout)
        set(unit, LayoutKey, RetiredLayout)
        set(unit, RetiredOriginKey, source.origin)
      }
    }
  }
}

private object MongoImport {
  private val ImportKey = "import"
  private final case class Marker(source: ImportSource, progress: ImportProgress, open: Option[ImportRules.OpenItem], complete: Boolean)
  private def refuse(reason: TransferRefusal): Nothing = throw TransferRefused(reason)
}
