package haystack.storage.mongodb

import cats.effect.IO
import cats.syntax.all.*
import com.mongodb.client.model.{Filters, Projections, Sorts}
import haystack.domain.{Fault, QualifiedId, StoredItem}
import haystack.storage.*
import java.nio.charset.StandardCharsets.UTF_8
import ponygirls.auth.{AccountRecord, IndexingService}
import ponygirls.auth.mongodb.MongoAccountReadBack
import ponygirls.mongodb.{MongoFailure, MongoStore, Query, ReadUnit, Stored}
import scala.jdk.CollectionConverters.*

/** Read-back of an import. Each piece must see the head where verification started. */
private[mongodb] object MongoReadBack {
  def open[A](store: MongoStore, bounds: PieceBounds, name: String)(work: ExportView => IO[A]): IO[A] = IO.blocking(store.read { unit =>
    import MongoStorage.*
    def notCurrent(): Nothing = throw TransferRefused(TransferRefusal.SourceNotCurrent)
    value(unit, LayoutKey) match {
      case Some(LayoutText | ImportingLayout) => ()
      case _ => notCurrent()
    }
    val activity = value(unit, ActivityKey).getOrElse(notCurrent())
    new View(store, bounds, name, activity, unit.head)
  }).flatMap(work)

  private final class View(store: MongoStore, bounds: PieceBounds, val origin: String, val activityProject: String, head: Long) extends ExportView {
    val retirement = None
    private def atHead[A](read: ReadUnit => A): IO[A] = IO.blocking(store.read { unit =>
      if (unit.head != head) throw TransferRefused(TransferRefusal.SourceChanged)
      read(unit)
    }).adaptError {
      case f: Fault if f.code == "unavailable" || f.code == "invalid-id" => TransferRefused(TransferRefusal.SourceUnreadable)
      case f: MongoFailure if f.code == "stored-row" => TransferRefused(TransferRefusal.SourceUnreadable)
    }
    override def requireUnchanged: IO[Unit] = atHead(_ => ())
    override val completionFence: ImportFence = ImportFence.Head(head)
    private def inconsistent(): Nothing = throw TransferRefused(TransferRefusal.SourceInconsistent)
    private def afterKey(after: Option[String]): Query =
      Query(after.fold(Query.all.filter)(key => Filters.gt("_id", key))).sorted(Sorts.ascending("_id"))

    /** The ordered revision scan checks each history it encounters. A reverse check in bounded head-pinned
      * pages catches a current item whose history would otherwise never be encountered. */
    private def checkHeads(after: Option[String]): IO[Unit] = atHead { unit =>
      val query = afterKey(after).projected(Projections.include("_id", "revision")).limited(bounds.records)
      val items = unit.in(Documents.Items).all(query).map(Stored(Documents.Items, _))
      val keys = items.map(item => Documents.revisionKey(item.id, item.long("revision")))
      if (keys.nonEmpty && unit.in(Documents.Revisions).count(Filters.in("_id", keys.asJava), None) != keys.size.toLong) inconsistent()
      Option.when(items.size == bounds.records)(items.last.id)
    }.flatMap(next => next.fold(IO.unit)(key => checkHeads(Some(key))))

    def revisions(after: Option[String]): IO[ExportPiece[RevisionSnapshot]] =
      IO.whenA(after.isEmpty)(checkHeads(None)) *> revisionPage(after)

    private def revisionPage(after: Option[String]): IO[ExportPiece[RevisionSnapshot]] = atHead { unit =>
      val query = afterKey(after).projected(Projections.include("_id")).limited(Math.addExact(bounds.records, 1))
      val keys = unit.in(Documents.Revisions).all(query).map(Stored(Documents.Revisions, _).id)
      val revisions = Vector.newBuilder[RevisionSnapshot]
      var used = 0L
      var accepted = 0
      var fitting = true
      def keyOf(id: String): String = id.takeWhile(_ != '/')
      var cached = Option.empty[(String, StoredItem)]
      def currentOf(key: String): StoredItem = cached.filter(_._1 == key).map(_._2).getOrElse {
        val row = unit.in(Documents.Items).get(key).getOrElse(inconsistent())
        val item = Documents.storedItem(QualifiedId.decodeKey(key), Stored(Documents.Items, row))
        cached = Some(key -> item)
        item
      }
      var previous = after.map { id =>
        val key = keyOf(id)
        val number = id.drop(key.length + 1).toLongOption.getOrElse(inconsistent())
        (key, number, currentOf(key).revision == number)
      }
      while (accepted < keys.size.min(bounds.records) && fitting) {
        val id = keys(accepted)
        val key = keyOf(id)
        val held = Stored(Documents.Revisions, unit.in(Documents.Revisions).get(id).getOrElse(Documents.broken("revision")))
        val item = Documents.storedItem(QualifiedId.decodeKey(key), held)
        val size = item.documentCanonical.getBytes(UTF_8).length.toLong
        fitting = accepted == 0 || size <= bounds.bytes - used
        if (fitting) {
          val latest = currentOf(key)
          val expected = previous match {
            case Some((same, number, false)) if same == key => number + 1
            case Some((other, _, true)) if other != key => 1L
            case None => 1L
            case _ => inconsistent()
          }
          val current = latest.revision == item.revision
          if (item.revision != expected || item.revision > latest.revision || Documents.revisionKey(key, expected) != id ||
            item.metadata.createdAt != latest.metadata.createdAt || item.metadata.createdBy != latest.metadata.createdBy ||
            (current && (item.metadata != latest.metadata || item.documentCanonical != latest.documentCanonical))) inconsistent()
          previous = Some((key, expected, current))
          revisions += RevisionSnapshot(item.key, item.revision, item.documentCanonical, item.metadata, held.text("token"), current)
          accepted += 1
          used += size
        }
      }
      if (accepted == keys.size && previous.exists(!_._3)) inconsistent()
      ExportPiece(revisions.result(), Option.when(accepted < keys.size)(keys(accepted - 1)))
    }
    def writes(after: Option[String]): IO[ExportPiece[RecordedWrite]] = atHead { unit =>
      val rows = unit.in(Documents.Writes).all(afterKey(after).limited(Math.addExact(bounds.records, 1)))
      val selected = rows.take(bounds.records)
      val records = selected.map { row =>
        val record = Documents.recorded(row)
        if (Stored(Documents.Writes, row).id != Documents.writeKey(record.userId, record.tokenId, record.requestId))
          throw TransferRefused(TransferRefusal.SourceInconsistent)
        record
      }
      ExportPiece(records, Option.when(rows.size > selected.size)(Stored(Documents.Writes, selected.last).id))
    }
    def accounts(after: Option[String]): IO[ExportPiece[AccountRecord]] = atHead { unit =>
      val page = MongoAccountReadBack.on(unit, IndexingService.Haystack).records(after, bounds.records)
      ExportPiece(page.records, page.next)
    }
  }
}
