package haystack.storage.clickhouse

import cats.effect.IO
import haystack.domain.*
import haystack.storage.{ExportPiece, ExportView, ImportProgress, ImportRules, ImportSource, PieceBounds, RecordedWrite, RevisionSnapshot, TransferRefusal, TransferRefused}
import io.circe.Json
import io.circe.parser.parse
import java.nio.charset.StandardCharsets.UTF_8
import ponygirls.auth.{AccountRecord, IndexingService}
import ponygirls.auth.clickhouse.ClickHouseAccounts
import ponygirls.clickhouse.{ClickHouseEngine, Columns, KeyRange, ReadView, Row}

/** The import that fills a store or filled it: the one row of [[HaystackKinds.Store]] under [[HaystackKinds.ImportKey]].
  * Its body is JSON: whether the import ended, where its records come from, how far it came, and what the store itself
  * needs to judge the next piece: the item it is in the middle of (`open`: its key, the last revision taken, its
  * creation), and the greatest key of an item it began (`high`). Every unit of an import writes this row with the
  * piece it took, so the progress is that of the rows the store holds, whatever became of a unit. */
private[clickhouse] final case class ImportMarker(complete: Boolean, source: ImportSource, progress: ImportProgress, open: Option[ImportRules.OpenItem], high: String) {
  def row: Row = Row(HaystackKinds.Store, HaystackKinds.ImportKey, Json.obj(
    "complete" -> Json.fromBoolean(complete), "origin" -> Json.fromString(source.origin), "content" -> Json.fromString(source.content),
    "sequence" -> Json.fromLong(progress.sequence), "resume" -> Json.fromString(progress.resume),
    "open" -> open.fold(Json.Null)(item => Json.obj("item" -> Json.fromString(item.key.qualified), "revision" -> Json.fromLong(item.revision),
      "createdAt" -> Json.fromString(item.createdAt.toString), "createdBy" -> Json.fromString(item.createdBy))),
    "high" -> Json.fromString(high)).noSpaces, Columns.empty)
}
private[clickhouse] object ImportMarker {
  import Stored.*
  private val What = "import"
  def of(row: Row): ImportMarker = {
    val held = fields(row.body, What)
    val open = held("open").filterNot(_.isNull).map(_.asObject.getOrElse(broken(What))).map(item =>
      ImportRules.OpenItem(QualifiedId.decodeKey(item.text("item", What)), item.whole("revision", What), item.instant("createdAt", What), item.text("createdBy", What)))
    ImportMarker(held("complete").flatMap(_.asBoolean).getOrElse(broken(What)), ImportSource(held.text("origin", What), held.text("content", What)),
      ImportProgress(held.whole("sequence", What), held.text("resume", What)), open, held.text("high", What))
  }
  def read(view: ReadView): Option[ImportMarker] = view.get(HaystackKinds.Store, HaystackKinds.ImportKey).map(of)
  /** The import the unit's state is in the middle of. */
  def unfinished(view: ReadView): ImportMarker = read(view).filter(!_.complete).getOrElse(throw TransferRefused(TransferRefusal.NotImporting))
}

/** What a migration carries of a store on the engine, read by the readers the repository reads by. Every piece is a
  * unit that only reads, and each is of the state at one head: the head the export opened at. A unit that opens at
  * another head fails the export (`SourceChanged`): something was written meanwhile.
  *
  * The revisions go item by item in the order of the items' keys, the order every read of many items has
  * ([[ItemRow.page]]: the items by their weights), and for each item its revisions from 1: the rows of its revisions
  * and their texts, each a range of keys with a limit. The rows must say one thing: the revisions are 1 to the item's
  * current one, the current one is the item's own row, and all name the item's creation; otherwise the export fails
  * `SourceInconsistent`. A position is the key and the number of the last revision given. */
private[clickhouse] final class ClickHouseExport(engine: ClickHouseEngine, bounds: PieceBounds, pageBytes: Long, val activityProject: String, head: Long) extends ExportView {
  import ClickHouseExport.*
  /** A store on the engine has no name of its own: the project it is bound to stands for it, and what it holds is what
    * tells two such stores apart. */
  val origin: String = "clickhouse/" + activityProject
  /** No tool leaves a store on the engine for another one: one that was left for its source is not exported at all
    * (`ClickHouseStorage.exporting` refuses its layout). */
  val retirement: Option[haystack.storage.Retirement] = None
  private def at[A](work: ReadView => A): IO[A] = engine.read { view =>
    if (view.head != head) throw TransferRefused(TransferRefusal.SourceChanged)
    work(view)
  }

  override def requireUnchanged: IO[Unit] = at(_ => ())

  def revisions(after: Option[String]): IO[ExportPiece[RevisionSnapshot]] = at { view =>
    val before = after.map(position(_, 3)).map(at => (text(at(0)), at(1).asNumber.flatMap(_.toLong).getOrElse(invalidPosition()), at(2).asBoolean.getOrElse(invalidPosition())))
    val out = Vector.newBuilder[RevisionSnapshot]
    var taken = 0
    var weight = 0L
    var last = before
    // The piece takes no more: it holds its number of records, or the next text would pass its weight.
    var closed = false
    def full: Boolean = closed || taken >= bounds.records
    /** The revisions of an item from `from` on, while the piece has room. */
    def emit(item: StoredItem, from: Long): Unit = {
      val key = item.key.qualified
      var next = from
      while (next <= item.revision && !full) {
        val want = math.min(math.min(bounds.records - taken, DocumentsPerRead).toLong, item.revision - next + 1).toInt
        val beyond = Option.when(next > 1)(Keys.revision(key, next - 1))
        // One row more than the item's current revision allows: a revision beyond it would be read here.
        val closing = next + want > item.revision
        val metas = view.range(KeyRange(HaystackKinds.Revision, Keys.revisions(key), beyond, want + (if (closing) 1 else 0), reverse = false))
        val texts = view.range(KeyRange(HaystackKinds.Document, Keys.revisions(key), beyond, want, reverse = false))
        if (metas.size != want || texts.map(_.key) != metas.map(_.key)) inconsistent()
        metas.zip(texts).foreach { (meta, document) =>
          val size = document.body.getBytes(UTF_8).length.toLong
          // Always one record; another one only while the texts weigh the bound together at the most.
          if (!full && taken > 0 && weight + size > bounds.bytes) closed = true
          if (!full) {
            val held = RevisionRow.of(meta)
            val current = next == item.revision
            if (RevisionRow.number(meta.key) != next || held.metadata.createdAt != item.metadata.createdAt || held.metadata.createdBy != item.metadata.createdBy ||
                (current && (held.metadata != item.metadata || document.body != item.documentCanonical))) inconsistent()
            DocumentCodec.decodeStored(document.body)
            out += RevisionSnapshot(item.key, next, document.body, held.metadata, held.token, current)
            taken += 1
            weight += size
            last = Some((key, next, current))
            next += 1
          }
        }
      }
    }
    // The rest of the item the position is inside, then the items after it.
    before.filter(!_._3).foreach { (key, revision, _) => emit(view.get(HaystackKinds.Item, key).map(ItemRow.stored).getOrElse(inconsistent()), revision + 1) }
    var more = true
    while (more && !full && last.forall(_._3)) {
      val page = ItemRow.page(view, last.fold("")(_._1), bounds.records, pageBytes)
      // An item of the page that the piece had no room for is still to be given: only a page whose every item was
      // given to its current revision is behind the export.
      var emitted = 0
      page.items.foreach { item =>
        if (!full && last.forall(_._3)) {
          emit(item, 1L)
          if (last.contains((item.key.qualified, item.revision, true))) emitted += 1
        }
      }
      more = page.more || emitted < page.items.size
    }
    // Nothing follows this piece when the store's last page of items was given whole.
    val ended = !more && last.forall(_._3)
    ExportPiece(out.result(), if (ended) None else last.map((key, revision, complete) => Json.arr(Json.fromString(key), Json.fromLong(revision), Json.fromBoolean(complete)).noSpaces))
  }

  def writes(after: Option[String]): IO[ExportPiece[RecordedWrite]] = at { view =>
    val rows = view.range(KeyRange(HaystackKinds.Write, "", after, bounds.records, reverse = false))
    val records = rows.map { row =>
      val held = WriteRow.of(row)
      if (Keys.write(Principal(held.user, "", held.token), held.request) != row.key) inconsistent()
      RecordedWrite(held.user, held.token, held.request, OperationDigest(held.format, held.digest), held.outcome, held.at)
    }
    ExportPiece(records, Option.when(rows.size == bounds.records)(rows.last.key))
  }

  /** The account adapter's rows, by its own export over the unit's view. */
  def accounts(after: Option[String]): IO[ExportPiece[AccountRecord]] = at { view =>
    if (!ClickHouseAccounts.current(view)) throw TransferRefused(TransferRefusal.SourceNotCurrent)
    val piece = ClickHouseAccounts.exported(view, IndexingService.Haystack).records(after, bounds.records)
    ExportPiece(piece.records, piece.next)
  }
}
private[clickhouse] object ClickHouseExport {
  /** The texts one statement asks for: a text is up to 1 MiB, the server escapes it, and an answer stays below the
    * engine's bound of 64 MiB. */
  val DocumentsPerRead = 16
  private def inconsistent(): Nothing = throw TransferRefused(TransferRefusal.SourceInconsistent)
  private def invalidPosition(): Nothing = throw new IllegalArgumentException("invalid export position")
  private def position(value: String, parts: Int): Vector[Json] = parse(value).toOption.flatMap(_.asArray).filter(_.size == parts).getOrElse(invalidPosition())
  private def text(json: Json): String = json.asString.getOrElse(invalidPosition())
}
