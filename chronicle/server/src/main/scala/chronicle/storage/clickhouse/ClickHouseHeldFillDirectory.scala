package chronicle.storage.clickhouse

import chronicle.{Check, DomainError}
import java.util.UUID
import ponygirls.clickhouse.{AnswerTooLarge, ClickHouseFailure, Parameter, ReadView, Record, SnapshotQuery, SnapshotTable}

/** An exclusive continuation over the keys of live and ended sources, proof checkpoints and current restore rows.
  * It names keys and carries no authority: the walk classifies each one by the held reading and acts on it only in
  * its own witnessed units. The page is read by one statement of one snapshot. */
private[clickhouse] final class ClickHouseHeldFillDirectory(storage: ClickHouseStorage, units: ClickHouseSearchUnits) {
  def seek(after: Option[UUID], limit: Int): List[UUID] = storage.reading { view =>
    units.confirm(view)
    ClickHouseHeldFillDirectory.page(view, after, limit)
  }
}

private[clickhouse] object ClickHouseHeldFillDirectory {
  import ChronicleKinds.{HeldPieces, HeldRestore, Src, Tombstone}

  val PageSize = 128
  private val Live = 1L
  private val Ended = 2L
  private val Proof = 4L
  private val Restore = 8L
  private val Roles = List(Live -> Src, Ended -> Tombstone, Proof -> HeldPieces, Restore -> HeldRestore)

  // Every kind is read from the start of its prefix: the key predicate below can only skip granules. The four kinds
  // share one bound on rows, bytes and memory, and a statement over it is refused whole.
  private val ScanBytes = 32L * 1024 * 1024
  private val ScanMemory = 64L * 1024 * 1024
  private val LimitCodes = Set(158, 241, 307)
  private val ReplyFrame = 128L
  private val EscapeRoom = 6L
  private val Settings = s" SETTINGS max_threads=1, max_rows_to_read=${ClickHouseSearchFillRows.ScanRows}, max_bytes_to_read=$ScanBytes, " +
    s"max_memory_usage=$ScanMemory, read_overflow_mode='throw'"

  private def refuse(): Nothing = throw DomainError("read-budget", "ClickHouse held fill directory could not complete its bounded scan")
  private def incomplete(): Nothing = throw DomainError("held-fill-directory-unproved", "incomplete ClickHouse held fill key page")

  private def select[A](view: ReadView, query: SnapshotQuery)(read: Record => A): Vector[A] =
    try view.select(query.copy(text = query.text + Settings))(read)
    catch {
      case e: ClickHouseFailure if e.getSuppressed.isEmpty && e.exception.exists(LimitCodes) => refuse()
      case e: AnswerTooLarge if e.getSuppressed.isEmpty => refuse()
    }

  /** The `limit` keys after `after`, in canonical text order, from the union of the four roles. Both reads are
    * total: a key is compared as text and the checkpoint role keeps only rows with a body, because an empty
    * body is the nonce of a logical erase, not a checkpoint. An anchor is a row of another kind and is not read. */
  def page(view: ReadView, after: Option[UUID], limit: Int): List[UUID] = {
    Check(limit >= 1 && limit <= PageSize, "invalid", "held fill directory page size")
    val seek = after.fold("")(_.toString)
    def scan(table: String, role: Long, more: String) =
      s"SELECT key, $role AS role FROM $table WHERE (key > {after:String} OR {after:String} = '')$more"
    val union = List(scan("source_scan", Live, ""), scan("tomb_scan", Ended, ""), scan("proof_scan", Proof, " AND body != ''"),
      scan("restore_scan", Restore, "")).mkString(" UNION ALL ")
    val ordered = s"SELECT key, toUInt64(groupBitOr(role)) AS roles FROM ($union) GROUP BY key ORDER BY key LIMIT {size:UInt64}"
    // One obligatory frame, even for zero candidates; the lookahead is counted. A frame that lost any candidate
    // cannot advance the cursor, and an empty frame is the end only when it says that it was admitted.
    val query = SnapshotQuery("SELECT /* held-fill keys */ expected, toUInt8(fits) AS admitted, arrayMap(r -> r.1, page) AS keys, " +
      "arrayMap(r -> r.2, page) AS roles FROM " +
      s"(SELECT count() AS expected, $ReplyFrame+sum($ReplyFrame+$EscapeRoom*length(key)) <= {reply:UInt64} AS fits, " +
      s"if(fits,arraySort(r -> r.1, groupArray((key,roles))),[]) AS page FROM ($ordered))",
      List(SnapshotTable("source_scan", Src.name, Src.prefix()), SnapshotTable("tomb_scan", Tombstone.name, Tombstone.prefix()),
        SnapshotTable("proof_scan", HeldPieces.name, HeldPieces.prefix()), SnapshotTable("restore_scan", HeldRestore.name, HeldRestore.prefix())),
      List("after" -> Parameter.Text(seek), "size" -> Parameter.Whole(limit.toLong + 1L), "reply" -> Parameter.Whole(view.maxAnswerBytes)))
    val frames = select(view, query) { row =>
      val count = row.whole("expected")
      if (count < 0L || count > limit.toLong + 1L) incomplete()
      val keys = row.texts("keys")
      val roles = row.wholes("roles")
      row.whole("admitted") match {
        case 0L if keys.isEmpty && roles.isEmpty => refuse()
        case 1L if keys.size.toLong == count && roles.size.toLong == count => keys.zip(roles)
        case _ => incomplete()
      }
    }
    val found = frames match {
      case Vector(checked) => checked
      case _ => incomplete()
    }
    def kindOf(roles: Long): Kind = Roles.collectFirst { case (bit, kind) if (roles & bit) != 0L => kind }.getOrElse(Stored.broken(Src))
    found.foldLeft(seek) { case (previous, (key, roles)) =>
      // A live source that is also ended has two answers; no later step may choose one.
      if ((roles & (Live | Ended)) == (Live | Ended)) Stored.broken(Tombstone)
      Stored.id(kindOf(roles), key)
      if (previous.compareTo(key) >= 0) Stored.broken(kindOf(roles))
      key
    }
    found.take(limit).map((key, roles) => Stored.id(kindOf(roles), key)).toList
  }
}
