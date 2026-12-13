package chronicle.storage.clickhouse

import chronicle.{DomainError, GenerationRows, SearchFill, SearchFillWalk}
import java.util.UUID
import ponygirls.clickhouse.{AnswerTooLarge, ClickHouseFailure, Columns, Parameter, ReadView, Record, Row, SnapshotQuery, SnapshotTable}

private[clickhouse] object ClickHouseSearchFillRows {
  import ChronicleKinds.*

  // The seeks below may read every version and whole granules of BOTH kinds, not just the returned page.
  val ScanRows = 65536L
  private val ScanBytes = 32L * 1024 * 1024
  private val ScanMemory = 64L * 1024 * 1024
  private val LimitCodes = Set(158, 241, 307)
  private val ReplyFrame = 128L // Fixed JSON fields, separators and integers.
  private val EscapeRoom = 6L // Worst case expansion of one stored byte in JSON.
  private val Settings = s" SETTINGS max_threads=1, max_rows_to_read=$ScanRows, max_bytes_to_read=$ScanBytes, " +
    s"max_memory_usage=$ScanMemory, read_overflow_mode='throw'"

  private def refuse(): Nothing = throw DomainError("read-budget", "ClickHouse search fill could not complete its bounded scan")

  private def select[A](view: ReadView, query: SnapshotQuery)(read: Record => A): Vector[A] = {
    try view.select(query.copy(text = query.text + Settings))(read)
    catch {
      case e: ClickHouseFailure if e.getSuppressed.isEmpty && e.exception.exists(LimitCodes) => refuse()
      case e: AnswerTooLarge if e.getSuppressed.isEmpty => refuse()
    }
  }

  enum Entry {
    case Live(source: StoredSource)
    case Ended(id: UUID, owner: String)

    def walked: SearchFill.Source = this match {
      case Live(s) => SearchFill.Source(s.id, s.owner, s.key, s.head, false, s.published.map(_.generation))
      // The neutral cursor needs these slots, but an ended source has neither a revision nor a source key.
      case Ended(id, owner) => SearchFill.Source(id, owner, "", 0, true, None)
    }
  }

  private def live(row: Row): Entry.Live = {
    val source = SrcRow.value(row)
    if (source.tombstone || source.head <= 0 || !ownerKey(source.owner) || source.key.isEmpty || !Keys.fits(source.key) ||
      row.columns.s1 != source.owner || row.columns.n1 != source.head ||
      source.published.exists(p => p.revision <= 0 || p.revision > source.head)) Stored.broken(Src)
    Entry.Live(source)
  }
  private def ownerKey(owner: String): Boolean = owner.nonEmpty && Keys.fits(owner)
  private def ended(row: Row): Entry.Ended = {
    if (!ownerKey(row.body)) Stored.broken(Tombstone)
    Entry.Ended(Stored.id(Tombstone, row.key), row.body)
  }

  /** One snapshot, an exclusive canonical text seek and one extra row to catch a double admission at the cut. */
  def page(view: ReadView, after: Option[UUID], limit: Int): Vector[Entry] = {
    require(limit > 0 && limit <= SearchFillWalk.PageSize)
    val seek = after.fold("")(_.toString)
    val ordered = "SELECT key,body,s1,n1,ended FROM (" +
      "SELECT key,body,s1,n1,0 AS ended FROM source_scan WHERE key > {after:String} OR {after:String} = '' " +
      "UNION ALL SELECT key,body,s1,n1,1 AS ended FROM tomb_scan WHERE key > {after:String} OR {after:String} = '') " +
      "ORDER BY key LIMIT {size:UInt64}"
    // One obligatory frame, even for zero candidates. A lost line is not EOF, and a frame missing
    // any candidate (including the lookahead) cannot advance the cursor. Aggregate the bounded seek once.
    val query = SnapshotQuery("SELECT /* search-fill sources */ expected,toUInt8(fits) AS admitted," +
      "arrayMap(r -> r.1, page) AS keys,arrayMap(r -> r.2, page) AS bodies,arrayMap(r -> r.3, page) AS owners," +
      "arrayMap(r -> r.4, page) AS revisions,arrayMap(r -> r.5, page) AS kinds FROM " +
      s"(SELECT count() AS expected, $ReplyFrame+sum($ReplyFrame+$EscapeRoom*(length(key)+length(body)+length(s1))) <= {reply:UInt64} AS fits, " +
      s"if(fits,arraySort(r -> r.1, groupArray((key,body,s1,n1,ended))),[]) AS page FROM ($ordered))",
      List(SnapshotTable("source_scan", Src.name, Src.prefix()), SnapshotTable("tomb_scan", Tombstone.name, Tombstone.prefix())),
      List("after" -> Parameter.Text(seek), "size" -> Parameter.Whole(limit.toLong + 1L), "reply" -> Parameter.Whole(view.maxAnswerBytes)))
    def incomplete(): Nothing = throw DomainError("search-fill-unproved", "incomplete ClickHouse search-fill source page")
    val frames = select(view, query) { row =>
      val count = row.whole("expected")
      if (count < 0L || count > limit.toLong + 1L) incomplete()
      val keys = row.texts("keys")
      val bodies = row.texts("bodies")
      val owners = row.texts("owners")
      val revisions = row.wholes("revisions")
      val kinds = row.wholes("kinds")
      val sizes = List(keys.size, bodies.size, owners.size, revisions.size, kinds.size)
      row.whole("admitted") match {
        case 0L if sizes.forall(_ == 0) => refuse()
        case 1L if sizes.forall(_.toLong == count) => keys.indices.map { i =>
          kinds(i) match {
            case 0L => live(Row(Src.name, keys(i), bodies(i), Columns.empty.copy(s1 = owners(i), n1 = revisions(i))))
            case 1L => ended(Row(Tombstone.name, keys(i), bodies(i), Columns.empty))
            case _ => incomplete()
          }
        }.toVector
        case _ => incomplete()
      }
    }
    val rows = frames match {
      case Vector(checked) => checked
      case _ => incomplete()
    }
    rows.iterator.map(_.walked.id.toString).foldLeft(seek) { (prev, key) =>
      if (prev.compareTo(key) >= 0) Stored.broken(Tombstone)
      key
    }
    rows.take(limit)
  }

  // Two full keys, not a reconstruction from the (possibly erased) revision or the transient purge queue.
  def entry(view: ReadView, id: UUID): Option[Entry] = {
    val found = Reads.all(view, Vector(Src.name -> Src.key(id), Tombstone.name -> Tombstone.key(id))).rows
    if (found(0).nonEmpty && found(1).nonEmpty) Stored.broken(Tombstone)
    found(0).map(live).orElse(found(1).map(ended))
  }

  def generation(view: ReadView, s: StoredSource, p: PublishedGeneration): StoredGeneration = {
    val g = CohortRetirement.generation(view, s.id, p.generation).getOrElse(Stored.broken(Gen))
    if (g.source != s.id || g.id != p.generation || !g.published || g.pointer != p ||
      g.version.exists(_ < 0) || g.pieces < 0) Stored.broken(Gen)
    g
  }

  /** Each statement scans only LSeg under (lineage, piece). Check closed ends and open starts separately;
    * active membership and the upper slot endpoint say nothing about unpublished versions. */
  def unsafe(view: ReadView, g: StoredGeneration): Boolean = g.version.exists { version =>
    val query = SnapshotQuery("SELECT /* search-fill lineage */ countIf((n2 != {open:Int64} AND n2 > {at:Int64}) OR " +
      "(n2 = {open:Int64} AND n1 > {at:Int64})) AS future, " +
      "countIf(n1 < 0 OR n1 > {last:Int64} OR n2 <= n1 OR (n2 != {open:Int64} AND n2 > {last:Int64})) AS invalid FROM segments",
      List(SnapshotTable("segments", LSeg.name, LSeg.prefix(g.lineage, GenerationRows.Kind.Piece.sql))),
      List("open" -> Parameter.Whole(Segment.Open), "at" -> Parameter.Whole(version.toLong), "last" -> Parameter.Whole(Int.MaxValue.toLong)))
    select(view, query)(r => r.whole("future") -> r.whole("invalid")) match {
      case Vector((future, 0L)) => future != 0L
      case _ => Stored.broken(LSeg)
    }
  }
}
