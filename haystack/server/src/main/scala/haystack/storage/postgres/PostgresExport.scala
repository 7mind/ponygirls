package haystack.storage.postgres

import cats.effect.IO
import cats.effect.std.Dispatcher
import haystack.domain.*
import haystack.storage.{CommitSuccess, ExportPiece, ExportView, PieceBounds, RecordedWrite, Retirement, RevisionSnapshot, TransferRefusal, TransferRefused}
import io.circe.Json
import io.circe.parser.parse
import java.sql.{Connection, SQLException}
import java.time.Instant
import ponygirls.auth.{AccountExportSql, AccountRecord, IndexingService}
import ponygirls.runtime.{JdbcDatabase, JdbcFailure}

/** What a migration carries of a PostgreSQL store, read on the connection of one transaction that only reads, at one
  * snapshot (`REPEATABLE READ, READ ONLY`): every piece of every kind is of the state the transaction's first statement
  * saw, whatever commits meanwhile. It takes no lock that a serving process waits for, and writes nothing.
  *
  * '''Statements.''' A piece is a fixed number of statements, each a range of a primary key with a limit, in that
  * key's own order (the database's collation: the order the key's index has), whatever the store holds: the revisions
  * after a position with their items' rows, cut by the weight of their texts; the items' keys of the same range; the
  * recorded writes after a position; the rows of one account table after a position. No statement reads a table to
  * its end.
  *
  * '''What it refuses.''' The rows are judged as the repository's readers judge them, and beyond: a text outside the
  * write envelope is `SourceUnreadable`; a revision without its item, an item without its revisions, revisions that
  * are not 1 to the item's current one, and a current revision that is not the item's own row are
  * `SourceInconsistent`. Nothing of such a piece is passed on. */
private[postgres] final class PostgresExport(c: Connection, bounds: PieceBounds, val origin: String, val activityProject: String, val retirement: Option[Retirement],
    outcome: String => Either[Fault, CommitSuccess]) extends ExportView {
  import PostgresExport.*

  def revisions(after: Option[String]): IO[ExportPiece[RevisionSnapshot]] = IO.blocking(c.synchronized(guarded(revisionPiece(after.map(position(_, 4))))))
  def writes(after: Option[String]): IO[ExportPiece[RecordedWrite]] = IO.blocking(c.synchronized(guarded(writePiece(after.map(position(_, 3))))))
  /** The shared account tables on the same connection, by the account library's own statements (`AccountExportSql`). */
  def accounts(after: Option[String]): IO[ExportPiece[AccountRecord]] = IO.blocking(c.synchronized(guarded {
    val piece = AccountExportSql.on(c, IndexingService.Haystack).records(after, bounds.records)
    ExportPiece(piece.records, piece.next)
  }))

  private def revisionPiece(after: Option[Vector[Json]]): ExportPiece[RevisionSnapshot] = {
    // The position: the key and the number of the last revision given, and whether it was its item's current one.
    val before = after.map(at => (ItemKey(text(at(0)), text(at(1))), whole(at(2)), at(3).asBoolean.getOrElse(invalidPosition())))
    val where = before.fold("")(_ => "WHERE (r.project_id,r.item_id,r.revision) > (?,?,?)")
    val rows = Sql.rows(c, s"""SELECT project_id,item_id,revision,document_text,modified_at,modified_by,token_id,head,created_at,created_by,head_at,head_by,
        CASE WHEN head=revision THEN head_text=document_text END AS head_same,available
      FROM (SELECT page.*,sum(size) OVER inorder AS weight,row_number() OVER inorder AS ordinal,count(*) OVER () AS available
        FROM (SELECT r.project_id,r.item_id,r.revision,r.document_text,r.modified_at,r.modified_by,r.token_id,octet_length(r.document_text) AS size,
            i.revision AS head,i.created_at,i.created_by,i.modified_at AS head_at,i.modified_by AS head_by,i.document_text AS head_text
          FROM item_revisions r LEFT JOIN items i ON i.project_id=r.project_id AND i.item_id=r.item_id $where
          ORDER BY r.project_id,r.item_id,r.revision LIMIT ?) page
        WINDOW inorder AS (ORDER BY project_id,item_id,revision)) weighed
      WHERE weight<=? OR ordinal=1 ORDER BY project_id,item_id,revision""",
      before.fold(Seq.empty[Any])((key, revision, _) => Seq(key.project, key.item, revision)) ++ Seq(bounds.records, bounds.bytes)) { r =>
      val key = ItemKey(r.getString(1), r.getString(2))
      val revision = r.getLong(3)
      // A revision whose item has no row is a revision of nothing.
      val head = r.getLong(8)
      if (r.wasNull()) inconsistent()
      val current = revision == head
      if (revision > head || (current && !(r.getBoolean(13) && r.getTimestamp(5).toInstant == r.getTimestamp(11).toInstant && r.getString(6) == r.getString(12)))) inconsistent()
      val document = r.getString(4)
      try DocumentCodec.decodeStored(document) catch { case _: Fault => throw TransferRefused(TransferRefusal.SourceUnreadable) }
      RevisionSnapshot(key, revision, document, ItemMetadata(r.getTimestamp(9).toInstant, r.getString(10), r.getTimestamp(5).toInstant, r.getString(6)), r.getString(7), current) -> r.getInt(14)
    }
    val records = rows.map(_._1)
    // The revisions of an item follow each other from 1 to its current one, across pieces too.
    records.foldLeft(before.map((key, revision, complete) => (key, revision, complete))) { (last, record) =>
      val follows = last match {
        case Some((key, revision, false)) => record.key == key && record.revision == revision + 1
        case _ => record.revision == 1L
      }
      if (!follows) inconsistent()
      Some((record.key, record.revision, record.current))
    }
    // Nothing follows this piece when the statement found fewer rows than it asked for and none was cut by weight.
    val ended = rows.headOption.forall((_, available) => available == rows.size && available < bounds.records)
    val last = records.lastOption.map(record => (record.key, record.revision, record.current)).orElse(before)
    if (ended && last.exists(!_._3)) inconsistent()
    // Every item of the range has its revisions here, and no other item lies in it: an item without a revision would
    // otherwise be passed over in silence.
    val expected = records.map(_.key).distinct.filterNot(key => before.exists(_._1 == key))
    val lower = before.map(_._1)
    val upper = if (ended) None else records.lastOption.map(_.key)
    val range = (lower.map(_ => "(project_id,item_id) > (?,?)") ++ upper.map(_ => "(project_id,item_id) <= (?,?)")).mkString(" AND ")
    val items = Sql.rows(c, s"SELECT project_id,item_id FROM items ${if (range.isEmpty) "" else "WHERE " + range} ORDER BY project_id,item_id LIMIT ?",
      (lower ++ upper).toSeq.flatMap(key => Seq(key.project, key.item)) :+ (expected.size + 1))(r => ItemKey(r.getString(1), r.getString(2)))
    if (items != expected) inconsistent()
    ExportPiece(records, if (ended) None else last.map((key, revision, complete) =>
      Json.arr(Json.fromString(key.project), Json.fromString(key.item), Json.fromLong(revision), Json.fromBoolean(complete)).noSpaces))
  }

  private def writePiece(after: Option[Vector[Json]]): ExportPiece[RecordedWrite] = {
    val where = after.fold("")(_ => "WHERE (principal_user,token_id,request_id) > (?,?,?::uuid)")
    val records = Sql.rows(c, s"""SELECT principal_user,token_id,request_id::text,digest_format,digest,outcome::text,created_at FROM write_requests $where
      ORDER BY principal_user,token_id,request_id LIMIT ?""", after.fold(Seq.empty[Any])(_.map(text)) :+ bounds.records) { r =>
      RecordedWrite(r.getString(1), r.getString(2), r.getString(3), OperationDigest(r.getString(4), r.getString(5)),
        (try outcome(r.getString(6)) catch { case _: Fault => throw TransferRefused(TransferRefusal.SourceUnreadable) }).map(_.copy(replayed = false)), r.getTimestamp(7).toInstant)
    }
    ExportPiece(records, Option.when(records.size == bounds.records)(records.last).map(last =>
      Json.arr(Json.fromString(last.userId), Json.fromString(last.tokenId), Json.fromString(last.requestId)).noSpaces))
  }
}
private[postgres] object PostgresExport {
  private def inconsistent(): Nothing = throw TransferRefused(TransferRefusal.SourceInconsistent)
  private def invalidPosition(): Nothing = throw new IllegalArgumentException("invalid export position")
  private def position(value: String, parts: Int): Vector[Json] = parse(value).toOption.flatMap(_.asArray).filter(_.size == parts).getOrElse(invalidPosition())
  private def text(json: Json): String = json.asString.getOrElse(invalidPosition())
  private def whole(json: Json): Long = json.asNumber.flatMap(_.toLong).getOrElse(invalidPosition())
  /** A failure of a statement as the transaction engine tells one: the SQLSTATE and no text of the server. */
  private def guarded[A](body: => A): A = try body catch {
    case safe: JdbcFailure => throw safe
    case failure: SQLException => throw JdbcFailure("database-unavailable", Option(failure.getSQLState).filter(_.matches("[A-Z0-9]{5}")))
  }

  /** The store itself: the cluster, the database in it, and the instant its first migration was applied. None of a
    * database whose ledger does not hold that migration. */
  def origin(c: Connection): Option[String] = {
    val parts = Sql.rows(c, """SELECT (SELECT system_identifier::text FROM pg_control_system()),(SELECT oid::text FROM pg_database WHERE datname=current_database()),
            (SELECT (extract(epoch FROM applied_at)*1000000)::bigint::text FROM schema_migrations WHERE version='0001-initial')""")(r => Vector(r.getString(1), r.getString(2), r.getString(3))).head
    Option.when(parts.forall(_ != null))(parts.mkString("postgresql/", "/", ""))
  }

  /** `work` over an export of the database, inside one transaction of it: the transaction's first statement makes it
    * one that only reads at one snapshot; the layout is then checked (the migrations of this binary, all of them and
    * no other but the row that retires the store, the account tables at the account library's versions, and
    * the full set of retrieval tables and views of a supported retrieval ledger if installed:
    * `SourceNotCurrent` otherwise, and nothing is changed), and the store's identity and activity project are read.
    * A retired store is exported as any other; the view says for what it was retired. The effects of `work` run to their end before the transaction does. */
  def open[A](database: JdbcDatabase, bounds: PieceBounds, outcome: String => Either[Fault, CommitSuccess])(work: ExportView => IO[A]): IO[A] =
    Dispatcher.sequential[IO].use { dispatcher =>
      database.transaction { c =>
        val view = guarded {
          Sql.update(c, "SET TRANSACTION ISOLATION LEVEL REPEATABLE READ, READ ONLY")
          def notCurrent(): Nothing = throw TransferRefused(TransferRefusal.SourceNotCurrent)
          if (!Sql.rows(c, "SELECT to_regclass('schema_migrations') IS NOT NULL AND to_regclass('store_metadata') IS NOT NULL")(_.getBoolean(1)).head) notCurrent()
          // The ledger as the transaction's snapshot has it: this binary's migrations, and whether the store is retired.
          // A store that is retired and not laid out as this binary reads it was retired by an earlier build: `migrate`
          // would refuse it, so it is told as that, with the one command that takes it.
          def retiredEarlier(): Nothing = throw TransferRefused(TransferRefusal.SourceRetiredEarlier)
          val applied = Sql.rows(c, "SELECT version FROM schema_migrations")(_.getString(1)).toSet
          val retirement = Migrations.laidOut(applied).getOrElse(
            if (Migrations.retiredEarlier(applied)) retiredEarlier() else if (Migrations.retiredByLater(applied).nonEmpty) throw TransferRefused(TransferRefusal.RetiredByLater) else notCurrent())
          // Account tables that are not this binary's: below its version an earlier build's, above it a later build's.
          if (!AccountExportSql.current(c)) {
            if (retirement.isEmpty) notCurrent() else if (Migrations.accountsLater(c)) throw TransferRefused(TransferRefusal.RetiredByLater) else retiredEarlier()
          }
          Migrations.requireRetrievalLayout(c)
          val activity = Sql.rows(c, "SELECT activity_project_id FROM store_metadata WHERE id=1")(_.getString(1)).headOption.getOrElse(notCurrent())
          // The store itself: the cluster, the database in it, and the instant its first migration was applied.
          new PostgresExport(c, bounds, origin(c).getOrElse(notCurrent()), activity, retirement, outcome)
        }
        dispatcher.unsafeRunSync(work(view))
      }
    }
}
