package chronicle.storage.clickhouse

import chronicle.{PiecesSweep, StorageFailure, StorageFailureClass}
import chronicle.PiecesPreparationJournal.{Attempt, Key, Origin}
import java.util.UUID
import ponygirls.clickhouse.{ClickHouseFailure, Parameter, ReadView, SnapshotQuery, SnapshotTable}
import ponygirls.retrieval.StageToken

private[clickhouse] object ClickHousePiecesSweepJournal {
  import ClickHousePiecesJournalRows as Rows

  // Bound retained versions and surrounding granules independently of the size of the page returned.
  private val PhysicalRows = 65536L
  private val PhysicalBytes = 32L * 1024 * 1024
  private val MemoryBytes = 64L * 1024 * 1024
  private val ReadLimitCodes = Set(158, 241, 307)
  private val Settings = s" SETTINGS max_threads=1, max_rows_to_read=$PhysicalRows, max_bytes_to_read=$PhysicalBytes, " +
    s"max_memory_usage=$MemoryBytes, read_overflow_mode='throw'"

  /** A key from the open-pointer walk, not authority to change its checkpoint. Keep the physical key even
    * when malformed so the next pass can move past a refused pointer instead of pinning the lane. */
  final case class Pointer private[ClickHousePiecesSweepJournal] (key: String) {
    def session: String = scala.util.Try(UUID.fromString(key.takeWhile(_ != '/'))).fold(_ => "unknown", _.toString)
    private[ClickHousePiecesSweepJournal] def position: PiecesSweep.Position = {
      val p = Stored.parts(Rows.seek, key)
      val k = Key(Stored.id(Rows.seek, p(0)), Stored.id(Rows.seek, p(1)))
      val number = p(3).toIntOption.filter(_ > 0).getOrElse(Stored.broken(Rows.seek))
      if (key != Rows.seek.key(k.session, k.candidate, Rows.Open, number)) Stored.broken(Rows.seek)
      PiecesSweep.Position(k, number)
    }
  }

  def readKeys(view: ReadView, kind: Kind, prefix: String, tail: String, parameters: List[(String, Parameter)]): Vector[String] =
    try view.select(SnapshotQuery(s"SELECT key FROM held $tail$Settings", List(SnapshotTable("held", kind.name, prefix)), parameters))(_.text("key"))
    catch {
      case e: ClickHouseFailure if e.exception.exists(ReadLimitCodes) =>
        throw StorageFailure(StorageFailureClass.UnitTooLarge, Some("pieces-sweep-read"), e)
    }

  /** Empty physical prefix: the marker is the third component, not a leading key. There is deliberately no
    * second directory. The fixed-size request has at most two key parameters, and the reply is a page of keys
    * under the engine's answer bound. Filtering the marker before LIMIT makes the order of admitted keys exactly
    * (session, candidate, number); no replacement row consumes a place. A too-wide scan refuses the whole page. */
  def seek(view: ReadView, after: Option[Pointer], through: Option[Pointer], limit: Int): Vector[Pointer] = {
    require(limit > 0 && limit <= PiecesSweep.attemptsPerPass)
    val afterSql = after.fold("")(_ => " AND key > {after:String}")
    val throughSql = through.fold("")(_ => " AND key <= {through:String}")
    val params = List("marker" -> Parameter.Text(Keys.text(Rows.Open)), "page" -> Parameter.Whole(limit.toLong)) ++
      after.map(p => "after" -> Parameter.Text(p.key)) ++ through.map(p => "through" -> Parameter.Text(p.key))
    readKeys(view, Rows.seek, "", s"WHERE splitByChar('/', key)[3] = {marker:String}$afterSql$throughSql ORDER BY key LIMIT {page:UInt64}", params)
      .map(Pointer.apply)
  }

  final case class Next[A](key: String, value: A, more: Boolean)
  private val Lookahead = 2
  private val AnchorMarker = Keys.text("replace/")

  final class Writing(view: ClickHouseSearchUnits.ArchiveWrite) {
    private def next[A](kind: Kind, prefix: String, after: Option[String], condition: String, parameters: List[(String, Parameter)])
        (read: String => A): Option[Next[A]] = {
      val lower = after.fold("")(_ => " AND key > {after:String}")
      val page = readKeys(view, kind, prefix, s"WHERE $condition$lower ORDER BY key LIMIT $Lookahead",
        parameters ++ after.map(key => "after" -> Parameter.Text(key)))
      page.headOption.map(key => Next(key, read(key), page.size == Lookahead))
    }

    /** Candidate history has a (session,candidate) prefix. A tombstone walks the whole session's history. */
    def history(session: UUID, candidate: Option[UUID], after: Option[String]): Option[Next[Attempt]] = {
      val prefix = candidate.fold(Rows.kind.prefix(session))(id => Rows.kind.prefix(session, id))
      next(Rows.kind, prefix, after, "1", Nil)(attempt)
    }

    /** Replacement seeks are session-wide, including for a candidate notice. The marker test is total even
      * if pushed down to an unrelated key. Read the selected backlink and its attempt by their exact keys. */
    def anchors(session: UUID, after: Option[String]): Option[Next[Attempt]] =
      next(Rows.seek, Rows.seek.prefix(session), after, "startsWith(splitByChar('/', key)[3], {marker:String})",
        List("marker" -> Parameter.Text(AnchorMarker))) { key =>
        val pointer = view.get(Rows.seek.name, key).getOrElse(Stored.broken(Rows.seek))
        val a = attempt(pointer.body)
        if (a.key.session != session || pointer != Rows.pointer(key, a) || !Rows.lookup(a)(key)) Stored.broken(Rows.seek)
        a
      }

    def hasOpen(session: UUID, candidate: Option[UUID]): Boolean = {
      val prefix = candidate.fold(Rows.seek.prefix(session))(id => Rows.seek.prefix(session, id, Rows.Open))
      readKeys(view, Rows.seek, prefix, "WHERE splitByChar('/', key)[3] = {marker:String} LIMIT 1",
        List("marker" -> Parameter.Text(Keys.text(Rows.Open)))).nonEmpty
    }

    /** Logical control changes only. Check each exact backlink before removing it. */
    def prune(a: Attempt, keepOrdinal: Boolean): Unit = {
      val backlinks = Rows.lookup(a).toVector.sorted
      if (backlinks.nonEmpty) {
        val seen = view.getAll(backlinks.map(key => Rows.seek.name -> key), Nil).rows
        if (!seen.zip(backlinks).forall((row, key) => row.contains(Rows.pointer(key, a)))) Stored.broken(Rows.seek)
      }
      settle(a, keepOrdinal, anchor = false)
    }

    private def attempt(key: String): Attempt = view.get(Rows.kind.name, key).map(Rows.value).getOrElse(Stored.broken(Rows.kind))

    /** Exact open-pointer key and exact journal backlink, both from the writer. A pointer that disappeared
      * between seek and write is not work. A live but inconsistent pointer is a refusal, not evidence. */
    def open(selected: Pointer): Option[Attempt] = view.get(Rows.seek.name, selected.key).map { found =>
      val p = selected.position
      val a = attempt(Rows.key(p.key, p.number))
      if (!a.open || found != Rows.pointer(selected.key, a)) Stored.broken(Rows.seek)
      a
    }

    def latest(k: Key): Attempt = {
      // All ordinals for just this (session, candidate); the point read decodes just the selected ordinal.
      val key = readKeys(view, Rows.kind, Rows.kind.prefix(k.session, k.candidate), "ORDER BY key DESC LIMIT 1", Nil)
        .headOption.getOrElse(Stored.broken(Rows.kind))
      attempt(key)
    }

    def isReplacement(a: Attempt, token: StageToken): Boolean = {
      // Only this candidate's (origin kind, version, incarnation) anchors, newest first.
      val marker = Rows.replacement(a.binding.origin == Origin.PublishedFill, token.version, token.incarnation)
      readKeys(view, Rows.seek, Rows.seek.prefix(a.key.session, a.key.candidate, marker), "ORDER BY key DESC LIMIT 1", Nil)
        .headOption.exists { key =>
          val pointer = view.get(Rows.seek.name, key).getOrElse(Stored.broken(Rows.seek))
          val named = attempt(pointer.body)
          if (pointer != Rows.pointer(key, named) || named.key != a.key || !Rows.lookup(named)(key)) Stored.broken(Rows.seek)
          named == a
        }
    }

    /** The caller already proved this exact attempt still open and performed any index changes in this unit.
      * Keep a marker for the next ordinal, and retain only the applicable replacement for this version/life. */
    def settle(a: Attempt, last: Boolean, anchor: Boolean): Unit = {
      // The engine prices the final overlay, including the index queue, these deletes and the commit header.
      val next = Option.when(last || anchor)(a.retired(anchor))
      next match {
        case Some(marker) => view.put(Rows.row(marker))
        case None => view.delete(Rows.kind.name, Rows.key(a.key, a.number))
      }
      (Rows.lookup(a) -- next.iterator.flatMap(Rows.lookup).toSet).toVector.sorted.foreach(view.delete(Rows.seek.name, _))
    }
  }
}
