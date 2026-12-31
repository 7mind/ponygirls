package blabber.storage.clickhouse

import blabber.domain.{Handle, Limits}
import blabber.retrieval.SearchIndex
import blabber.storage.*
import cats.effect.IO
import ponygirls.auth.IndexingService
import ponygirls.auth.clickhouse.{AccountKinds, ClickHouseAccounts}
import ponygirls.clickhouse.{ClickHouseEngine, Columns, KeyRange, ReadView, Row, SnapshotQuery, SnapshotTable, WriteView}
import ponygirls.retrieval.clickhouse.{ClickHouseManifestLedger, ClickHouseRetrieval}
import ponygirls.storage.{StorageFailure, StorageFailureClass}

final class ClickHouseTransfer(engine: ClickHouseEngine, retrieval: ClickHouseRetrieval, shape: StoreShape) extends StoreImport with StoreExport {
  import BlabberKinds.*
  import ClickHouseTransfer.*
  import TransferRecord.{Account, Manifest, ParticipantRow, PostRow, RoomRow}
  import TransferRefused.*

  private val bucket = StoreShape.ProductionBucket
  private val bodyBytes = Limits.MaxBodyBytes.max(shape.bodyBytes)

  private def empty(view: ReadView): Boolean =
    !(BlabberKinds.All ++ AccountKinds.All ++ ClickHouseRetrieval.Kinds :+ ClickHouseManifestLedger.Kind)
      .exists(kind => view.range(KeyRange(kind, "", None, 1, reverse = false)).nonEmpty)

  def importState: IO[ImportState] = engine.laidOut.flatMap { tables =>
    if (!tables.control) IO.pure(ImportState.Empty)
    else engine.read(view => marker(view).fold(if (empty(view)) ImportState.Empty else ImportState.Occupied)(ImportState.Present(_)))
  }
  def begin(source: ImportSource, nextParticipant: Long): IO[Unit] = IO(shape.page(bodyBytes)) *> engine.createTables(retrieval.tables) *> engine.write { view =>
    if (!empty(view)) throw TargetOccupied
    if (nextParticipant < 1L) throw Invalid
    // Reserve the layout key with an unreadable layout as well, so binaries from before migrate-store cannot serve.
    view.put(Row(Layout, LayoutKey, ImportingLayout, Columns.empty))
    view.put(BlabberRows.counter(nextParticipant))
    ClickHouseAccounts.initialize(view)
    if (retrieval.migrate(view, None).nonEmpty) throw Invalid
    save(view, ImportMarker(source, TransferRows.Initial, complete = false))
  }
  def take(previous: ImportProgress, piece: ExportPiece): IO[Unit] = engine.write { view =>
    val held = TransferRows.importing(marker(view))
    if (held.progress != previous) throw NotImporting
    val next = TransferRows.advance(previous, piece)
    if (previous.kind.contains(TransferKind.Accounts))
      accounts(ClickHouseAccounts.imported(view, piece.records.collect { case Account(value) => value }))
    else piece.records.foreach {
      case RoomRow(room) =>
        if (RowChecks.room(room.id, room.retentionDays).nonEmpty || room.lastSeq < 0) throw Invalid
        inserted(view, BlabberRows.room(room))
        inserted(view, BlabberRows.head(room.id, room.lastSeq))
        name(view, room.createdBy)
        room.archived.foreach(a => name(view, a.by))
      case ParticipantRow(p) =>
        if (RowChecks.participant(p).nonEmpty || p.id < 1L || p.id >= counter(view) || view.get(Room, p.room).isEmpty) throw Invalid
        val row = BlabberRows.participant(p, writes = 0L)
        inserted(view, row)
        inserted(view, BlabberRows.seen(p))
        inserted(view, BlabberRows.participantId(p.id, row.key))
        val owned = view.get(Member, Keys.member(p.owner, p.room)).fold(0)(_.columns.n1.toInt)
        view.put(BlabberRows.member(p.owner, p.room, Math.addExact(owned, 1)))
        name(view, p.owner)
      case PostRow(message, request, outlooks) =>
        val head = required(view.get(Head, message.room)).columns.n1
        if (RowChecks.message(message, request).nonEmpty || message.seq < 1 || message.seq > head ||
          message.sender.exists(_.participantId >= counter(view)) || message.to.exists(_.participantId >= counter(view))) throw Invalid
        val stored = StoredMessage(message, request, outlooks)
        if (stored.message.body.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > bodyBytes) throw Invalid
        inserted(view, BlabberRows.message(stored, bucket))
        for (id <- request; sender <- message.sender) inserted(view, BlabberRows.request(sender.participantId, id, message.room, message.seq))
        inserted(view, BlabberRows.due(stored))
        (message.actor +: (message.to.map(_.owner) ++ outlooks.map(outlook => Handle.ownerOf(outlook.handle)))).distinct.foreach(name(view, _))
      case TransferRecord.DeclaredId(id, removed) => inserted(view, BlabberRows.declared(id, view.stamp, Option.when(removed)(view.stamp)))
      case Manifest(a) =>
        if (ledger.current(view).nonEmpty) throw Invalid
        ledger.on(view).adopt(a.manifest, a.source, a.adoptedAt)
      case Account(_) => throw Invalid
    }
    save(view, held.copy(progress = next))
  }
  def complete(sequence: Long, verifiedHead: Long): IO[Unit] = engine.write { view =>
    if (view.head != verifiedHead) throw TargetChanged
    val held = TransferRows.importing(marker(view))
    if (held.progress.sequence != sequence || held.progress.kind.nonEmpty) throw NotImporting
    if (!view.get(Layout, LayoutKey).exists(_.body == ImportingLayout)) throw Invalid
    view.delete(Layout, LayoutKey)
    StoreLayout.settle(view, bucket, bodyBytes)
    save(view, held.copy(complete = true))
  }.adaptError {
    case failure if StorageFailure.classOf(failure).contains(StorageFailureClass.ConflictWithWriter) => TargetChanged
  }

  def exporting[A](bounds: TransferBounds)(work: ExportView => IO[A]): IO[A] = engine.read { opened =>
    val held = required(marker(opened))
    val openedHead = opened.head
    val storedBucket = if (held.complete) required(StoreLayout.read(opened)) else bucket
    val openedNext = counter(opened)
    new ExportView {
      val source = None
      val head = Some(openedHead)
      val nextParticipant = openedNext
      private def atHead[A](read: ReadView => A): IO[A] = engine.read { view =>
        if (view.head != openedHead) throw TargetChanged
        read(view)
      }
      // Participants require a membership row; scan the other way too, to reject stray memberships and wrong counts.
      private def checkMembers(after: Option[String]): IO[Unit] = atHead { view =>
        val limit = TransferKind.Participants.limit(bounds)
        val members = view.range(KeyRange(Member, "", after, limit, reverse = false))
        if (members.nonEmpty) {
          val prefixes = members.map(_.key.split(Keys.Separator, -1) match {
            case Array(owner, room) if Keys.part(owner) && Keys.part(room) => Keys.participants(room) + owner + Keys.Separator
            case _ => throw Verify
          })
          val counts = view.select(SnapshotQuery(
            """SELECT concat(parts[2], '/', parts[1]) AS member_key, count() AS total
              |FROM (SELECT splitByChar('/', key) AS parts FROM participants) GROUP BY member_key""".stripMargin,
            List(SnapshotTable.under("participants", Participant, prefixes.toList)), Nil)) { row =>
            row.text("member_key") -> row.whole("total")
          }.toMap
          if (members.exists(row => !counts.get(row.key).contains(row.columns.n1))) throw Verify
        }
        Option.when(members.size == limit)(members.last.key)
      }.flatMap(_.fold(IO.unit)(key => checkMembers(Some(key))))

      def page(kind: TransferKind, after: Option[String]): IO[ExportPiece] = atHead { view =>
        val limit = if (kind == TransferKind.Posts) kind.limit(bounds).min(shape.page(bodyBytes)) else kind.limit(bounds)
        def range(name: String)(read: Row => TransferRecord): ExportPiece =
          TransferRows.page(view.range(KeyRange(name, "", after, limit, reverse = false)).map(row => row.key -> read(row)), limit)
        kind match {
          case TransferKind.Rooms => range(Room)(row => RoomRow(BlabberRows.room(row, required(view.get(Head, row.key)))))
          case TransferKind.Participants => range(Participant) { row =>
            val p = BlabberRows.participant(row, required(view.get(Seen, row.key)))
            if (!view.get(ParticipantId, Keys.participantId(p.id)).exists(_.body == row.key) ||
              !view.get(Member, Keys.member(p.owner, p.room)).exists(_.columns.n1 > 0) ||
              row != BlabberRows.participant(p, BlabberRows.writes(row))) throw Verify
            ParticipantRow(p)
          }
          case TransferKind.Posts => range(Message) { row =>
            val held = BlabberRows.message(row)
            val m = held.message
            val due = BlabberRows.due(held)
            if (row != BlabberRows.message(held, storedBucket) || !view.get(Due, due.key).contains(due)) throw Verify
            for (id <- held.requestId; sender <- m.sender) {
              if (!view.get(Request, Keys.request(sender.participantId, id)).exists(BlabberRows.request(_) == (m.room -> m.seq))) throw Invalid
            }
            PostRow(m, held.requestId, held.outlooks)
          }
          case TransferKind.DeclaredIds => range(DeclaredId)(row => TransferRecord.DeclaredId(row.key, BlabberRows.declaredRemoved(row)))
          case TransferKind.Accounts =>
            if (!ClickHouseAccounts.current(view)) throw Invalid
            val piece = ClickHouseAccounts.exported(view, IndexingService.Blabber).records(after, limit)
            ExportPiece(piece.records.map(Account(_)), piece.next)
          case TransferKind.Manifest => ExportPiece(ledger.current(view).toVector.map(Manifest(_)), None)
        }
      }.flatMap(piece => IO.whenA(kind == TransferKind.Participants && piece.next.isEmpty)(checkMembers(None)).as(piece))
    }
  }.flatMap(work)
}
object ClickHouseTransfer {
  private val MarkerKey = "migration"
  private val ImportingLayout = "unfinished transfer"
  private val ledger = new ClickHouseManifestLedger(SearchIndex.Namespace)
  private[clickhouse] def requireServable(view: ReadView): Unit = TransferRows.servable(marker(view))
  private def marker(view: ReadView): Option[ImportMarker] = view.get(BlabberKinds.Import, MarkerKey).map(row => TransferRows.marker(row.body))
  private def save(view: WriteView, marker: ImportMarker): Unit = view.put(Row(BlabberKinds.Import, MarkerKey, TransferRows.marker(marker), Columns.empty))
  private def required[A](value: Option[A]): A = value.getOrElse(throw TransferRefused.Invalid)
  private def counter(view: ReadView): Long = required(view.get(BlabberKinds.Counter, BlabberKinds.CounterKey)).columns.n1
  private def inserted(view: WriteView, row: Row): Unit = {
    if (view.get(row.kind, row.key).nonEmpty) throw TransferRefused.Invalid
    view.put(row)
  }
  private def name(view: WriteView, id: String): Unit = view.put(BlabberRows.identity(id))
}
