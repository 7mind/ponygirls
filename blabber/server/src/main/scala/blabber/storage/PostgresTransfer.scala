package blabber.storage

import blabber.domain.ConfigFault
import cats.effect.IO
import cats.effect.std.Dispatcher
import java.sql.{Connection, SQLException}
import ponygirls.auth.{AccountExportSql, AccountRecord, IndexingService}
import ponygirls.retrieval.postgres.{PostgresManifestLedger, RetrievalTables}
import ponygirls.runtime.{JdbcDatabase, JdbcFailure}

final class PostgresTransfer(database: JdbcDatabase) extends StoreExport with StoreRetirement {
  import PostgresTransfer.*

  def exporting[A](bounds: TransferBounds)(work: ExportView => IO[A]): IO[A] = Dispatcher.sequential[IO].use { dispatcher =>
    database.transaction { c =>
      Sql.update(c, "SET TRANSACTION ISOLATION LEVEL REPEATABLE READ, READ ONLY")
      val (openedSource, _) = standing(c)
      val view = new ExportView {
        val source = Some(openedSource)
        val head = None
        val nextParticipant = counter(c)
        def page(kind: TransferKind, after: Option[String]): IO[ExportPiece] = IO.blocking(c.synchronized {
          try PostgresTransfer.page(c, bounds, kind, after) catch {
            case failure: SQLException => throw JdbcFailure("database-unavailable", Option(failure.getSQLState).filter(_.matches("[A-Z0-9]{5}")))
          }
        })
      }
      dispatcher.unsafeRunSync(work(view))
    }
  }

  def retire(mark: Retirement, bounds: TransferBounds): IO[Unit] = database.transaction { c =>
    // Serialize with schema changes and other retirements. SHARE ROW EXCLUSIVE drains all writers (including
    // pulls), excludes new ones, and lets reads go on. READ COMMITTED then sees every write that drained.
    lockSchema(c)
    val (source, inventory) = standing(c)
    if (source.origin != mark.source.origin) throw TransferRefused.SourceChanged
    source.retirement match {
      case Some(existing) if existing != mark => throw TransferRefused.OtherTarget
      case Some(_) => ()
      case None =>
        val guarded = ServiceTables ++ inventory.tables.toVector.sorted
        Sql.update(c, s"LOCK TABLE ${guarded.mkString(",")} IN SHARE ROW EXCLUSIVE MODE")
        val content = TransferKind.values.foldLeft(TransferDigest.empty(counter(c))) { (sum, kind) =>
          @scala.annotation.tailrec
          def loop(held: TransferDigest.Content, after: Option[String]): TransferDigest.Content = {
            val piece = page(c, bounds, kind, after)
            val next = held.add(piece.records)
            if (piece.next.isEmpty) next else loop(next, piece.next)
          }
          loop(sum, None)
        }
        if (content.id != mark.source.digest) throw TransferRefused.SourceChanged
        install(c, mark, guarded)
    }
  }
}
object PostgresTransfer {
  import TransferKind.*
  import TransferRecord.*
  import PostgresChatStore.{MessageColumns, ParticipantColumns, RoomColumns, participant, recordedPost, room}
  import TransferDigest.{hash, hex}

  private val RetiredSqlState = "PGB01"
  // The advisory lock of the runtime and retrieval schema migrations.
  private val SchemaLock = 71393722
  private[storage] val retirementFailure: PartialFunction[Throwable, Throwable] = {
    case failure: JdbcFailure if failure.sqlState.contains(RetiredSqlState) => TransferRefused.RetiredWrite
  }
  private val SessionPosition = s"${AccountRecord.Kinds.indexOf(AccountRecord.Sessions)}:"
  private val RetirementTable = "blabber_store_retirement"
  private val RetirementVersion = Int.MaxValue
  private val Ledger = "ponygirls_runtime_migrations"
  private val ManifestLedger = new PostgresManifestLedger(PostgresManifestLedger.AdapterTable, blabber.retrieval.SearchIndex.Namespace)
  // Includes worker writes and model readings as well as everything the transfer carries. No queries of the index's
  // content or layout-specific projection during transfer. Adapter views are checked in standing; writes through
  // an automatically updatable view run the triggers on its base table.
  private val ServiceTables = Vector("rooms", "participants", "messages", "message_recipients", "declared_ids",
    "ponygirls_account_users", "ponygirls_account_sessions", "ponygirls_account_tokens", "ponygirls_imperative_users",
    "ponygirls_imperative_enrollments", "ponygirls_indexing_preferences", "ponygirls_account_identities")

  private def exists(c: Connection, name: String): Boolean = Sql.rows(c, "SELECT to_regclass(?) IS NOT NULL", name)(_.getBoolean(1)).head
  private def retirement(c: Connection): Option[Retirement] = Option.when(exists(c, RetirementTable)) {
    Sql.rows(c, s"SELECT successor,origin,digest FROM $RetirementTable WHERE singleton") { row =>
      Retirement(row.getString(1), ImportSource(row.getString(2), row.getString(3)))
    }.headOption.getOrElse(throw TransferRefused.Invalid)
  }
  private[storage] def requireActive(c: Connection): Unit =
    retirement(c).foreach(mark => throw ConfigFault(s"the PostgreSQL store is retired for ${mark.successor}; serve the completed target"))

  private def lockSchema(c: Connection): Unit = { Sql.rows(c, "SELECT pg_advisory_xact_lock(?)", SchemaLock)(_ => ()); () }

  /** A startup transaction must see any committed retirement before it writes, or make retirement wait. */
  private[storage] def lockActive(c: Connection): Unit = {
    lockSchema(c)
    requireActive(c)
  }

  private def standing(c: Connection): (SourceStanding, RetrievalTables.Inventory) = {
    def notCurrent: Nothing = throw TransferRefused.SourceLayout
    val tables = Sql.rows(c, "SELECT count(to_regclass(name)) FROM unnest(?::text[]) AS names(name)", Sql.TextArray(ServiceTables))(_.getInt(1)).head
    if (!exists(c, Ledger) || tables != ServiceTables.size || !AccountExportSql.current(c)) notCurrent
    val inventory = RetrievalTables.transferLayout(c) match {
      case RetrievalTables.TransferLayout.Installed(found) => found
      case _ => notCurrent
    }
    val retired = retirement(c)
    val retirementSuffix = retired.map(mark => (RetirementVersion, "retired", mark.source.digest))
    val supported = List(PostgresBlabberStorage.preFenceMigrations, PostgresBlabberStorage.migrations)
    // Decode only an integer version: JDBC truncates a fractional numeric one, so it would read as a declared version.
    val actual = Sql.rows(c, s"""SELECT version,name,checksum FROM $Ledger WHERE namespace=?
      AND pg_catalog.pg_typeof(version)='pg_catalog.int4'::pg_catalog.regtype ORDER BY version""", PostgresBlabberStorage.Namespace) { r =>
      (r.getInt(1), r.getString(2), r.getString(3))
    }
    if (!supported.exists(history => actual == history.map(m => (m.version, m.name, m.checksum)).toVector ++ retirementSuffix)) notCurrent
    val origin = Sql.rows(c, s"""SELECT d.oid::text, d.datname, m.applied_at FROM pg_database d, $Ledger m
      WHERE d.datname=current_database() AND m.namespace=? AND m.version=1""", PostgresBlabberStorage.Namespace) { row =>
      "postgresql/" + hex(hash(io.circe.Json.arr(io.circe.Json.fromString(row.getString(1)), io.circe.Json.fromString(row.getString(2)),
        io.circe.Json.fromString(row.getTimestamp(3).toInstant.toString)).noSpaces))
    }.headOption.getOrElse(notCurrent)
    (SourceStanding(origin, retired), inventory)
  }

  private def install(c: Connection, mark: Retirement, guarded: Vector[String]): Unit = {
    Sql.update(c, s"CREATE TABLE $RetirementTable (singleton boolean PRIMARY KEY CHECK (singleton), successor text NOT NULL, origin text NOT NULL, digest text NOT NULL)")
    Sql.update(c, s"INSERT INTO $RetirementTable VALUES (true,?,?,?)", mark.successor, mark.source.origin, mark.source.digest)
    // A previous binary also refuses to start: the version is outside its checksummed migration history.
    Sql.update(c, s"INSERT INTO $Ledger(namespace,version,name,checksum) VALUES (?,?,'retired',?)", PostgresBlabberStorage.Namespace, RetirementVersion, mark.source.digest)
    Sql.update(c, s"""CREATE FUNCTION blabber_refuse_retired_write() RETURNS trigger LANGUAGE plpgsql AS $$$$
      BEGIN RAISE EXCEPTION 'the Blabber store is retired' USING ERRCODE = '$RetiredSqlState'; END $$$$""")
    guarded.foreach(table => Sql.update(c, s"CREATE TRIGGER blabber_retired BEFORE INSERT OR UPDATE OR DELETE OR TRUNCATE ON $table FOR EACH STATEMENT EXECUTE FUNCTION blabber_refuse_retired_write()"))
  }

  /** PostgreSQL's sequence is a monotone allocation watermark, not an MVCC row; capture it once per export and
    * recheck it with all allocating writers excluded at cut-over. Aborted allocations may leave gaps. */
  private def counter(c: Connection): Long = Sql.rows(c, "SELECT last_value, is_called FROM participants_id_seq") { r =>
    val last = r.getLong(1)
    if (r.getBoolean(2)) Math.addExact(last, 1L) else last
  }.head

  private def page(c: Connection, bounds: TransferBounds, kind: TransferKind, after: Option[String]): ExportPiece = {
    val limit = kind.limit(bounds)
    def simple(table: String, columns: String, key: String, position: Option[Any])(read: java.sql.ResultSet => (String, TransferRecord)): ExportPiece = {
      val where = position.fold("")(_ => s"WHERE $key > ?")
      TransferRows.page(Sql.rows(c, s"SELECT $columns FROM $table $where ORDER BY $key LIMIT ?", (position.toSeq :+ limit)*)(read), limit)
    }
    kind match {
      case Rooms => simple("rooms", RoomColumns, "id", after)(r => { val value = room(r); value.id -> RoomRow(value) })
      case Participants => simple("participants", ParticipantColumns, "id", after.map(_.toLong))(r => { val value = participant(r); value.id.toString -> ParticipantRow(value) })
      case Posts =>
        val where = after.fold("")(_ => "WHERE (m.room_id,m.seq) > (?,?)")
        val key = after.toSeq.flatMap(_.split("/", -1) match {
          case Array(room, seq) => Seq(room, seq.toInt)
          case _ => throw TransferRefused.Invalid
        })
        val rows = Sql.rows(c, s"SELECT $MessageColumns,m.request_id,m.outlook_handles,m.outlooks FROM messages m $where ORDER BY m.room_id,m.seq LIMIT ?",
          (key :+ limit)*) { r =>
          val post = recordedPost(r)
          s"${post.message.room}/${post.message.seq}" -> PostRow(post.message, Option(r.getString("request_id")), post.outlooks)
        }
        TransferRows.page(rows, limit)
      case DeclaredIds => simple("declared_ids", "id, removed_at IS NOT NULL", "id", after)(r => r.getString(1) -> DeclaredId(r.getString(1), r.getBoolean(2)))
      case Accounts =>
        // AccountExportSql scans sessions in digest order. Only the public session id crosses the checkpoint
        // boundary; resolve it back to the library's cursor in this same PostgreSQL snapshot.
        def sessionPosition(position: String, from: String, to: String): String =
          if (!position.startsWith(SessionPosition) || position == SessionPosition) position
          else SessionPosition + Sql.rows(c, s"SELECT $to FROM ponygirls_account_sessions WHERE $from=?", position.substring(SessionPosition.length))(_.getString(1))
            .headOption.filter(_.nonEmpty).getOrElse(throw TransferRefused.Invalid)
        val piece = AccountExportSql.on(c, IndexingService.Blabber).records(after.map(sessionPosition(_, "id", "digest")), limit)
        ExportPiece(piece.records.map(Account(_)), piece.next.map(sessionPosition(_, "digest", "id")))
      case TransferKind.Manifest =>
        if (after.nonEmpty) throw TransferRefused.Invalid
        ExportPiece(ManifestLedger.on(c).current.toVector.map(TransferRecord.Manifest(_)), None)
    }
  }
}
