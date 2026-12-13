package chronicle.storage.mongodb

import chronicle.{AccountReading, Check, DomainError, RawStore}
import chronicle.api.{RawFile, RawFileInfo, RawManifest, RawResult}
import java.nio.charset.StandardCharsets.UTF_8
import java.util.UUID
import org.bson.conversions.Bson
import ponygirls.mongodb.{Doc, Query, ReadUnit, Stored}

/** A byte placement: file keys and the units that own them are the caller's. A placement gives it bounded writes
  * and streams a selected byte range, even when its ends fall inside different pieces. */
private[mongodb] trait FileBytes {
  def writes(file: String, from: Long, bytes: Array[Byte], step: Int): Iterator[Written]
  def read(unit: ReadUnit, file: String, from: Long, until: Long)(each: (Array[Byte], Int, Int) => Unit): Unit
  final def window(unit: ReadUnit, file: String, from: Long, until: Long): Array[Byte] = {
    val bytes = new Array[Byte](Math.toIntExact(until - from))
    var at = 0
    read(unit, file, from, until) { (piece, start, length) =>
      System.arraycopy(piece, start, bytes, at, length)
      at += length
    }
    bytes
  }
}
private[mongodb] final class MongoFileBytes(val collection: Collection) extends FileBytes {
  private def key(file: String, at: Long): String = file + Keys.Separator + Keys.number(at)
  def writes(file: String, from: Long, bytes: Array[Byte], step: Int): Iterator[Written] =
    (0L until bytes.length.toLong by step.toLong).iterator.map { at =>
      val piece = java.util.Arrays.copyOfRange(bytes, at.toInt, math.min(bytes.length.toLong, at + step).toInt)
      val document = Doc("_id" -> Doc.text(key(file, from + at)), "bytes" -> Doc.bytes(piece))
      Written(collection, document, ContentRows.size(document))
    }
  def read(unit: ReadUnit, file: String, from: Long, until: Long)(each: (Array[Byte], Int, Int) => Unit): Unit =
    readRange(unit, file, from, until, None, _ => ())(each)

  /** The transfer already knows its committed end. Count and bound the whole native rows touched, including
    * the predecessor whose bytes may be almost entirely outside its logical window. */
  def readLimited(unit: ReadUnit, file: String, from: Long, until: Long, maxRows: Int)(inspect: Long => Unit)(each: (Array[Byte], Int, Int) => Unit): Unit =
    readRange(unit, file, from, until, Some(maxRows), row => inspect(ContentRows.size(row)))(each)

  private def readRange(unit: ReadUnit, file: String, from: Long, until: Long, maxRows: Option[Int],
    inspect: org.bson.BsonDocument => Unit)(each: (Array[Byte], Int, Int) => Unit): Unit = {
    var next = from
    def broken: Nothing = throw DomainError("internal", "raw file pieces do not cover the requested bytes")
    def accept(document: org.bson.BsonDocument): Unit = {
      inspect(document)
      val row = Stored(collection.name, document)
      val at = ContentRows.long(collection, row.id.substring(file.length + Keys.Separator.length))
      val bytes = row.bytes("bytes")
      if (at > next || (next != from && at != next) || at + bytes.length <= next) broken
      val end = math.min(at + bytes.length, until)
      each(bytes, (next - at).toInt, (end - next).toInt)
      next = end
    }
    if (from < until) {
      if (from > 0) collection.in(unit).first(Query(ContentRows.between(key(file, 0), key(file, from + 1)))
        .sorted(Doc("_id" -> Doc.int(-1)))).fold(broken)(accept)
      val range = Query(ContentRows.between(key(file, if (from > 0) from + 1 else 0L), key(file, until))).sorted(ContentRows.ascending)
      collection.in(unit).foreach(maxRows.fold(range)(range.limited))(accept)
      if (next != until) broken
    }
  }
}
private[mongodb] object MongoFileBytes {
  val archive = new MongoFileBytes(RawStrides.collection)
  def raw(epoch: ContentEpoch, file: Int): String = epoch.key(Keys.number(file))
  def source(id: UUID): Bson = Keys.under(Keys.id(id))
}

private[mongodb] final class MongoRawStore(storage: MongoStorage, placement: MongoFilePlacement, maxRawReadBytes: Long, windowSize: Int) extends RawStore {
  require(windowSize > 0, "raw windows have a positive size")
  private final class Pinned(val id: UUID, val revision: Int, val file: RawFileInfo, val binding: UUID, val epoch: ContentEpoch) extends RawStore.Pin {
    val windowBytes: Int = windowSize
    def belongsTo(store: MongoRawStore): Boolean = store eq MongoRawStore.this
  }
  private final case class RawRevision(extent: RevisionExtent, binding: UUID, files: List[StoredFile])
  private val rawFields = ContentRows.only("base", "messages", "binding", "files")
  private def revision(unit: ReadUnit, reader: String, id: UUID, asked: Option[Int], validate: Boolean): RawRevision = {
    val source = Sources.readable(unit, reader, id).getOrElse(Reads.noSession)
    val number = asked.getOrElse(source.head)
    if (validate) Check(number > 0, "invalid", "content revision must be positive")
    if (number < 1) Reads.noView
    val row = Revisions.collection.in(unit).first(Query.id(Revisions.key(id, number)).projected(rawFields)).getOrElse(Reads.noView)
    val stored = Stored(Revisions.collection.name, row)
    val extent = Revisions.extent(row)
    val files = Revisions.files(stored)
    Check(extent.source == id && extent.revision == number && extent.base > 0 && extent.base <= number && files.forall(_.bytes >= 0L),
      "internal", "invalid raw revision extent")
    RawRevision(extent, ContentRows.uuid(Revisions.collection, "binding", stored.text("binding")), files)
  }
  private def info(number: Int, file: StoredFile): RawFileInfo = RawFileInfo(number, file.path, file.sha256, file.bytes)
  private def read[A](judged: AccountReading => Unit)(work: ReadUnit => A): A = storage.reading { unit =>
    storage.accountUnits.joinReading(unit)(judged)
    work(unit)
  }
  def raw(reader: String, id: UUID, asked: Option[Int]): RawResult = storage.reading { unit =>
    val row = revision(unit, reader, id, asked, validate = true)
    val size = try row.files.iterator.map(_.bytes).foldLeft(0L)(Math.addExact) catch {
      case _: ArithmeticException => throw DomainError("internal", "invalid aggregate raw size")
    }
    Check(size <= maxRawReadBytes, "too-large", s"raw revision of $size bytes exceeds the raw read bound of $maxRawReadBytes bytes")
    RawResult(row.files.zipWithIndex.map { (file, number) =>
      RawFile(file.path, file.sha256, new String(placement.window(unit, row.extent.epoch, number, file.bytes, 0L, file.bytes), UTF_8))
    }, row.extent.revision)
  }
  def manifest(reader: String, judged: AccountReading => Unit, id: UUID, asked: Option[Int]): RawManifest = read(judged) { unit =>
    val row = revision(unit, reader, id, asked, validate = false)
    RawManifest(id, row.extent.revision, row.files.zipWithIndex.map((file, number) => info(number, file)))
  }
  def pin(reader: String, judged: AccountReading => Unit, id: UUID, number: Int, file: Int): RawStore.Pin = read(judged) { unit =>
    val row = revision(unit, reader, id, Some(number), validate = false)
    new Pinned(id, number, info(file, row.files.lift(file).getOrElse(throw DomainError("not-found", "raw file not found"))), row.binding, row.extent.epoch)
  }
  def window(reader: String, judged: AccountReading => Unit, pin: RawStore.Pin, from: Long, until: Long): Array[Byte] = {
    val held = pin match {
      case p: Pinned if p.belongsTo(this) => p
      case _ => throw new IllegalArgumentException("pin belongs to another raw store")
    }
    read(judged) { unit =>
      val row = revision(unit, reader, held.id, Some(held.revision), validate = false)
      val file = held.file.index
      if (row.binding != held.binding || row.extent.epoch != held.epoch || !row.files.lift(file).exists(info(file, _) == held.file)) Reads.noView
      Check(0 <= from && from < until && until <= held.file.bytes && until - from <= windowSize, "internal", "invalid raw window")
      placement.window(unit, row.extent.epoch, file, held.file.bytes, from, until)
    }
  }
}
