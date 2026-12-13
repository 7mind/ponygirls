package blabber.storage.mongodb

import blabber.domain.Limits
import blabber.storage.*
import cats.effect.IO
import com.mongodb.client.model.{Filters, Sorts}
import java.nio.charset.StandardCharsets.UTF_8
import org.bson.BsonDocument
import ponygirls.auth.IndexingService
import ponygirls.auth.mongodb.{MongoAccountReadBack, MongoAccounts}
import ponygirls.mongodb.{Doc, MongoStore, Query, ReadUnit, Stored, WriteUnit}
import ponygirls.retrieval.mongodb.MongoRetrieval
import ponygirls.storage.{StorageFailure, StorageFailureClass}

final class MongoTransfer(store: MongoStore) extends StoreImport with StoreExport {
  import ChatDocuments.*
  import MongoBlabberStorage.{Declared, FirstParticipant, ledger, prepare, writeLayout}
  import MongoTransfer.*
  import TransferRecord.*
  import TransferRefused.*

  private def empty(view: ReadUnit): Boolean =
    !(MongoChatStore.Collections.map(_._1) :+ Declared).exists(view.in(_).first(Query.all).nonEmpty) &&
      !MongoAccounts.hasData(view) && !MongoRetrieval.hasData(view)

  def importState: IO[ImportState] = IO.blocking {
    store.direct.prepare()
    store.read(view => marker(view).fold(if (empty(view)) ImportState.Empty else ImportState.Occupied)(ImportState.Present(_)))
  }
  def begin(source: ImportSource, nextParticipant: Long): IO[Unit] = IO.blocking {
    prepare(store)
    store.write { view =>
      if (!empty(view)) throw TargetOccupied
      if (nextParticipant < FirstParticipant) throw Invalid
      // The counter with no layout is deliberately unservable even to an earlier binary.
      insert(view, Layouts, ParticipantCounter, 1, Doc("_id" -> Doc.text(ParticipantCounter), "next" -> Doc.long(nextParticipant)))
      MongoAccounts.initializeLayout(view)
      MongoRetrieval.initialize(view)
      save(view, ImportMarker(source, TransferRows.Initial, complete = false))
    }
  }
  def take(previous: ImportProgress, piece: ExportPiece): IO[Unit] = IO.blocking(store.write { view =>
    val held = TransferRows.importing(marker(view))
    if (held.progress != previous) throw NotImporting
    val next = TransferRows.advance(previous, piece)
    if (previous.kind.contains(TransferKind.Accounts))
      accounts(MongoAccounts.imported(view, piece.records.collect { case Account(value) => value }))
    else piece.records.foreach {
      case RoomRow(value) =>
        if (RowChecks.room(value.id, value.retentionDays).nonEmpty || value.lastSeq < 0) throw Invalid
        insert(view, Rooms, value.id, RoomEntries, room(value))
      case ParticipantRow(p) =>
        if (RowChecks.participant(p).nonEmpty || p.id < FirstParticipant || p.id >= counter(view) || view.in(Rooms).get(p.room).isEmpty) throw Invalid
        insert(view, Participants, p.id.toString, ParticipantEntries, participant(p))
      case PostRow(message, request, outlooks) =>
        val head = view.in(Rooms).get(message.room).map(room).getOrElse(throw Invalid).lastSeq
        if (RowChecks.message(message, request).nonEmpty || message.seq < 1 || message.seq > head ||
          message.body.getBytes(UTF_8).length > Limits.MaxBodyBytes || message.sender.exists(_.participantId >= counter(view)) ||
          message.to.exists(_.participantId >= counter(view))) throw Invalid
        for (id <- request; sender <- message.sender) {
          if (view.in(Messages).first(requestQuery(sender.participantId, id)).nonEmpty) throw Invalid
        }
        insert(view, Messages, messageId(message.room, message.seq), MessageEntries, post(message, request, outlooks))
      case DeclaredId(id, removed) => insert(view, Declared, id, 1, Doc("_id" -> Doc.text(id), "removed" -> Doc.flag(removed)))
      case Manifest(a) =>
        if (ledger.current(view).nonEmpty) throw Invalid
        ledger.on(view).adopt(a.manifest, a.source, a.adoptedAt)
      case Account(_) => throw Invalid
    }
    save(view, held.copy(progress = next))
  })
  def complete(sequence: Long, verifiedHead: Long): IO[Unit] = IO.blocking(store.write { view =>
    if (view.head != verifiedHead) throw TargetChanged
    val held = TransferRows.importing(marker(view))
    if (held.progress.sequence != sequence || held.progress.kind.nonEmpty) throw NotImporting
    writeLayout(view)
    save(view, held.copy(complete = true))
  }).adaptError {
    case failure if StorageFailure.classOf(failure).contains(StorageFailureClass.ConflictWithWriter) => TargetChanged
  }

  def exporting[A](bounds: TransferBounds)(work: ExportView => IO[A]): IO[A] = IO.blocking(store.read { opened =>
    if (marker(opened).isEmpty) throw Invalid
    val openedHead = opened.head
    val openedNext = counter(opened)
    new ExportView {
      val source = None
      val head = Some(openedHead)
      val nextParticipant = openedNext
      def page(kind: TransferKind, after: Option[String]): IO[ExportPiece] = IO.blocking(store.read { view =>
        if (view.head != openedHead) throw TargetChanged
        val limit = kind.limit(bounds)
        val query = Query(after.fold(Filters.empty())(key => Filters.gt("_id", key))).sorted(Sorts.ascending("_id")).limited(limit)
        def range(collection: String)(read: BsonDocument => TransferRecord): ExportPiece =
          TransferRows.page(view.in(collection).all(query).map(row => Stored(collection, row).id -> read(row)), limit)
        kind match {
          case TransferKind.Rooms => range(Rooms)(row => RoomRow(room(row)))
          case TransferKind.Participants => range(Participants) { row =>
            val p = participant(row)
            if (Stored(Participants, row).id != p.id.toString) throw Invalid
            ParticipantRow(p)
          }
          case TransferKind.Posts => range(Messages) { row =>
            val held = post(row)
            val m = held.message
            val key = messageId(m.room, m.seq)
            if (Stored(Messages, row).id != key) throw Invalid
            for (id <- held.requestId; sender <- m.sender) {
              if (!view.in(Messages).first(requestQuery(sender.participantId, id)).exists(Stored(Messages, _).id == key)) throw Invalid
            }
            PostRow(m, held.requestId, held.outlooks)
          }
          case TransferKind.DeclaredIds => range(Declared) { row => val held = Stored(Declared, row); DeclaredId(held.id, held.flag("removed")) }
          case TransferKind.Accounts =>
            val piece = MongoAccountReadBack.on(view, IndexingService.Blabber).records(after, limit)
            ExportPiece(piece.records.map(Account(_)), piece.next)
          case TransferKind.Manifest => ExportPiece(ledger.current(view).toVector.map(Manifest(_)), None)
        }
      })
    }
  }).flatMap(work)
}
object MongoTransfer {
  import ChatDocuments.{Layouts, ParticipantCounter}
  private val MarkerKey = "migration"
  private def entries(collection: String): Long = 1L + MongoChatStore.Collections.find(_._1 == collection).get._2.size
  private val RoomEntries = entries(ChatDocuments.Rooms)
  private val ParticipantEntries = entries(ChatDocuments.Participants)
  private val MessageEntries = entries(ChatDocuments.Messages)
  private[mongodb] def requireServable(view: ReadUnit): Unit = TransferRows.servable(marker(view))
  private def marker(view: ReadUnit): Option[ImportMarker] = view.in(Layouts).get(MarkerKey).map(row => TransferRows.marker(Stored(Layouts, row).text("value")))
  private def save(view: WriteUnit, marker: ImportMarker): Unit = {
    view.admit(1, 1)
    view.in(Layouts).put(Doc("_id" -> Doc.text(MarkerKey), "value" -> Doc.text(TransferRows.marker(marker))))
  }
  private def counter(view: ReadUnit): Long = Stored(Layouts, view.in(Layouts).get(ParticipantCounter).getOrElse(throw TransferRefused.Invalid)).long("next")
  private def requestQuery(sender: Long, id: String): Query = Query(Filters.and(Filters.eq("sender.id", sender), Filters.eq("requestId", id)))
  private def insert(view: WriteUnit, collection: String, key: String, entries: Long, value: BsonDocument): Unit = {
    val rows = view.in(collection)
    if (rows.get(key).nonEmpty) throw TransferRefused.Invalid
    view.admit(1, entries)
    rows.insert(value)
  }
}
