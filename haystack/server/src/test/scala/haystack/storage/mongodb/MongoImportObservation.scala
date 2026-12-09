package haystack.storage.mongodb

import cats.effect.IO
import com.mongodb.client.model.{Filters, Projections, Sorts}
import haystack.domain.QualifiedId
import haystack.storage.*
import java.nio.charset.StandardCharsets.UTF_8
import ponygirls.auth.AccountRecord
import ponygirls.auth.mongodb.HaystackMongoAccountObserver
import ponygirls.mongodb.{MongoStore, Query, ReadUnit, Stored}

/** Read-back of an import. Each piece must see the head where verification started. */
private object MongoImportObservation {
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
    })
    private def afterKey(after: Option[String]): Query =
      Query(after.fold(Query.all.filter)(key => Filters.gt("_id", key))).sorted(Sorts.ascending("_id"))

    def revisions(after: Option[String]): IO[ExportPiece[RevisionSnapshot]] = atHead { unit =>
      val query = afterKey(after).projected(Projections.include("_id")).limited(Math.addExact(bounds.records, 1))
      val keys = unit.in(Documents.Revisions).all(query).map(Stored(Documents.Revisions, _).id)
      val revisions = Vector.newBuilder[RevisionSnapshot]
      var used = 0L
      var accepted = 0
      var fitting = true
      while (accepted < keys.size.min(bounds.records) && fitting) {
        val id = keys(accepted)
        val key = id.takeWhile(_ != '/')
        val held = Stored(Documents.Revisions, unit.in(Documents.Revisions).get(id).getOrElse(Documents.broken("revision")))
        val item = Documents.storedItem(QualifiedId.decodeKey(key), held)
        val size = item.documentCanonical.getBytes(UTF_8).length.toLong
        fitting = accepted == 0 || size <= bounds.bytes - used
        if (fitting) {
          val current = unit.in(Documents.Items).first(Query.id(key).projected(Projections.include("revision")))
            .exists(doc => Stored(Documents.Items, doc).long("revision") == item.revision)
          revisions += RevisionSnapshot(item.key, item.revision, item.documentCanonical, item.metadata, held.text("token"), current)
          accepted += 1
          used += size
        }
      }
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
      val all = HaystackMongoAccountObserver.records(unit)
      val from = after.fold(0)(_.toInt)
      val selected = all.slice(from, from + bounds.records)
      val next = from + selected.size
      ExportPiece(selected, Option.when(next < all.size)(next.toString))
    }
  }
}
