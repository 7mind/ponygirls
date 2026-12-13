package chronicle.storage.clickhouse

import chronicle.{DomainError, HeldPiecesJournal, HeldPiecesProof, HeldPiecesWork, StorageFailure, StorageFailureClass, Wire}
import io.circe.Json
import java.util.UUID
import ponygirls.clickhouse.{AnswerTooLarge, ClickHouseFailure, Columns, Parameter, ReadView, Record, Row, SnapshotQuery, SnapshotTable}
import ponygirls.retrieval.StageProgress

private[clickhouse] object ClickHouseHeldPiecesRows {
  import ChronicleKinds.HeldPieces
  import HeldPiecesJournal.*
  import HeldPiecesWork.{Invalid, Row as Checkpoint, requireFact}
  import HeldPiecesProof.{Pairs, Reason}
  import Json.{fromBoolean as flag, fromInt as num, fromLong as whole, fromString as text, obj}
  import Stored.*

  // A nonce identifies the exact native submission, including a logical erase. Absence of a row is not a receipt.
  def entry(session: UUID, nonce: UUID, saved: Option[Checkpoint]): Row = Row(HeldPieces.name, HeldPieces.key(session), saved.fold("") { r =>
    require(r.cursor.session == session)
    obj("attempt" -> text(r.cursor.attempt.toString), "sequence" -> whole(r.cursor.sequence), "phase" -> text(r.cursor.phase.toString),
      "generation" -> text(r.generation.toString), "basis" -> text(r.basis), "interval" -> whole(r.interval),
      "next" -> num(r.content.next), "digest" -> text(r.content.digest), "pairs" -> num(r.pairs.count), "pairDigest" -> text(r.pairs.digest),
      "tag" -> text(r.tag), "fixed" -> num(r.fixed), "done" -> flag(r.done), "omission" -> maybe(r.omission.map(_.toString))).noSpaces
  }, Columns.empty.copy(s1 = nonce.toString))

  def checkpoint(session: UUID, row: Row): Option[Checkpoint] = {
    def enumValue[A](read: => A): A = try read catch { case _: IllegalArgumentException => broken(HeldPieces) }
    val nonce = id(HeldPieces, row.columns.s1)
    val saved = Option.when(row.body.nonEmpty) {
      val p = fields(HeldPieces, row.body)
      val cursor = Cursor(session, p.id(HeldPieces, "attempt"), p.whole(HeldPieces, "sequence"), enumValue(Phase.valueOf(p.text(HeldPieces, "phase"))))
      val r = Checkpoint(cursor, p.id(HeldPieces, "generation"), p.text(HeldPieces, "basis"), p.whole(HeldPieces, "interval"),
        StageProgress(p.number(HeldPieces, "next"), p.text(HeldPieces, "digest")), Pairs(p.number(HeldPieces, "pairs"), p.text(HeldPieces, "pairDigest")),
        p.text(HeldPieces, "tag"), p.number(HeldPieces, "fixed"), p.flag(HeldPieces, "done"), p.maybeText(HeldPieces, "omission").map(s => enumValue(Reason.valueOf(s))))
      def digest(s: String) = s.matches("[0-9a-f]{64}")
      if (cursor.sequence < 0 || r.interval != 0 || r.content.next < 0 || r.pairs.count < 0 || r.fixed < 0 ||
        !digest(r.content.digest) || !digest(r.pairs.digest) || (r.tag.nonEmpty && !digest(r.tag)) ||
        (if (r.omission.nonEmpty && cursor.sequence == 0) !r.omission.exists(_.toString == r.basis) else !r.basis.matches("[0-9a-f]{128}"))) broken(HeldPieces)
      r
    }
    if (entry(session, nonce, saved) != row) broken(HeldPieces)
    saved
  }

  // Logical inventory limits complement the native physical guards; LIMIT only bounds a reply, not the read.
  val Pieces = 263
  private val Directory = ClickHousePublicationPiecesRows.MaxPageRows - 1
  private val ReadRows = ClickHousePublicationPiecesRows.ScanRows
  private val ReadBytes = 32L * 1024 * 1024
  private val Memory = 64L * 1024 * 1024
  private val Limits = s" SETTINGS max_threads=1, max_rows_to_read=$ReadRows, max_bytes_to_read=$ReadBytes, max_memory_usage=$Memory, read_overflow_mode='throw'"
  private val LimitCodes = Set(158, 241, 307)

  def overBudget(): Nothing = throw DomainError("read-budget", "held ClickHouse proof exceeds its whole-read envelope")
  def need[A](found: Option[A], reason: Reason): A = found.getOrElse(throw new Invalid(reason))
  def evidence[A](reason: Reason)(validate: => A): A = try validate catch {
    case StorageFailure(StorageFailureClass.Fault, Some("stored-row"), _) => throw new Invalid(reason)
    case e: DomainError if Set("projection", "internal", "stale-publication").contains(e.code) => throw new Invalid(reason)
    case _: chronicle.PublicationPieces.NotDense => throw new Invalid(reason)
    case _: AnswerTooLarge => overBudget()
  }
  def commitment(values: IterableOnce[String]): String = Wire.hash(Json.arr(values.iterator.map(text).toSeq*).noSpaces)

  def select[A](view: ReadView, sql: String, tables: List[SnapshotTable], args: List[(String, Parameter)])(read: Record => A): Vector[A] =
    try view.select(SnapshotQuery(s"$sql$Limits", tables, args))(read)
    catch { case f: ClickHouseFailure if f.exception.exists(LimitCodes) => overBudget() }

  def directory[A](view: ReadView, kind: Kind, prefix: String, where: String, args: List[(String, Parameter)])(read: Row => A): Vector[A] = {
    val name = "held_directory"
    val fields = "key,body,s1,s2,n1,n2,t1,a1,a2"
    // Use a single sentinel on a reply that cannot fit. Six bytes per String byte cover JSON escaping.
    val bytes = "512+6*(length(key)+length(body)+length(s1)+length(s2)+arraySum(arrayMap(x -> length(x)+8,a1))+arraySum(arrayMap(x -> length(x)+8,a2)))"
    val sql = s"SELECT if(ok,key,'') AS pkey,if(ok,body,'') AS pbody,if(ok,s1,'') AS ps1,if(ok,s2,'') AS ps2,n1,n2,t1," +
      s"if(ok,a1,[]) AS pa1,if(ok,a2,[]) AS pa2,ok FROM (SELECT $fields," +
      s"count() OVER () <= $Directory AND sum($bytes) OVER () <= {reply:UInt64} AS ok,row_number() OVER () AS rn " +
      s"FROM (SELECT $fields FROM $name WHERE $where LIMIT ${Directory + 1})) WHERE ok OR rn=1"
    select(view, sql, List(SnapshotTable(name, kind.name, prefix)), args :+ ("reply" -> Parameter.Whole(view.maxAnswerBytes.min(ReadBytes)))) { r =>
      if (r.whole("ok") != 1L) overBudget()
      read(Row(kind.name, r.text("pkey"), r.text("pbody"), Columns(r.text("ps1"), r.text("ps2"), r.whole("n1"), r.whole("n2"), r.whole("t1"), r.texts("pa1"), r.texts("pa2"))))
    }
  }

  def runStages(run: PieceRun): Boolean = ClickHouseTransferSources.stageName(run.stage) && ClickHouseTransferSources.stageName(run.vectors)
  def requireScope(view: ReadView, kind: Kind, session: UUID, canonical: String): Unit = {
    // Before ACL filtering, use the same live-source relation and suffix (including malformed aliases) as legacy search.
    // A raw alias excluded by LiveSources is not in this relation; that exclusion is checked again on every borrow.
    val rows = select(view, "SELECT key FROM held_scope WHERE substring(key,-36)={sid:String} LIMIT 2",
      List(SnapshotTable("held_scope", kind.name, "")), List("sid" -> Parameter.Text(session.toString)))(_.text("key"))
    requireFact(rows == Vector(canonical), if (kind == ChronicleKinds.Pub) Reason.Posting else Reason.Attributes)
  }

  def stagedCounts(view: ReadView, owner: String, session: UUID, dimension: Int, parts: Vector[StoredBatch], vectors: Boolean): Map[String, Long] = {
    val table = if (vectors) ChronicleTables.vectors(dimension).name else ChronicleTables.Pieces.name
    val column = if (vectors) "s2" else "s1"
    val name = "held_batches"
    parts.grouped(SnapshotTable.MaxPrefixes).flatMap { batch =>
      val keys = batch.map(BatchRow.row(_).key)
      val sql = s"SELECT /* held acknowledged stage */ stage,count() AS n FROM $table WHERE namespace={owner:String} AND source={sid:String} " +
        s"AND stage IN (SELECT $column FROM $name WHERE key IN {keys:Array(String)}) GROUP BY stage"
      select(view, sql, List(SnapshotTable.under(name, ChronicleKinds.Batch.name, keys.toList)),
        List("owner" -> Parameter.Text(owner), "sid" -> Parameter.Text(session.toString), "keys" -> SearchStatements.plain(keys))) { r =>
        r.text("stage") -> r.whole("n")
      }
    }.toMap
  }

  final case class Posting(owner: String, stage: String, slot: Int, digest: String, words: String, cost: Long)
  def admitted(view: ReadView, source: UUID, dimension: Int, vectors: Boolean): Vector[Posting] = {
    val table = if (vectors) ChronicleTables.vectors(dimension).name else ChronicleTables.Pieces.name
    val stage = if (vectors) "vector_stage" else "piece_stage"
    val shape = if (vectors) "lower(hex(SHA256(arrayStringConcat(arrayMap(x -> toString(reinterpretAsUInt32(x)),r.embedding),',')))) AS digest," +
      "'' AS words,toUInt64(length(r.embedding)) AS cost" else
      "lower(hex(SHA256(r.value))) AS digest,lower(hex(SHA256(r.words))) AS words,toUInt64(r.cost) AS cost"
    // No namespace predicate: the shared legacy join uses source + stage + ordinal only. Physical prefix: empty.
    val runs = "SELECT substring(key,-36) AS sid, run.1 AS piece_stage,run.2 AS vector_stage,run.3 AS lo,run.4 AS hi " +
      "FROM (SELECT key,arrayJoin(arrayMap(i -> (a2[4*i+1],a2[4*i+2],toUInt64OrNull(a2[4*i+3]),toUInt64OrNull(a2[4*i+4])),range(intDiv(length(a2),4)))) AS run " +
      "FROM held_publication WHERE substring(key,-36)={sid:String})"
    val sql = s"SELECT /* held legacy ${if (vectors) "vector" else "lexical"} */ r.namespace AS owner,r.stage AS stage,r.ordinal AS slot,$shape " +
      s"FROM $table AS r ALL INNER JOIN ($runs) AS h ON r.source=h.sid AND r.stage=h.$stage " +
      s"WHERE r.source={sid:String} AND r.ordinal>=h.lo AND r.ordinal<h.hi ORDER BY slot LIMIT ${Pieces + 1}"
    select(view, sql, List(SnapshotTable("held_publication", ChronicleKinds.Pub.name, "")), List("sid" -> Parameter.Text(source.toString))) { r =>
      val slot = r.whole("slot"); requireFact(slot.isValidInt && slot >= 0, Reason.Posting)
      Posting(r.text("owner"), r.text("stage"), slot.toInt, r.text("digest"), r.text("words"), r.whole("cost"))
    }
  }
}
