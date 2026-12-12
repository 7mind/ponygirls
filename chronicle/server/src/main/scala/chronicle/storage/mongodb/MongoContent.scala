package chronicle.storage.mongodb

import chronicle.{ArchiveProjection, Check, ClaimedMessages, DomainError, IndexingBudget, MessageChain, MessageFetch, ProblemPassages, ReadBudget, SessionMessageSearchPolicy,
  SnapshotAdmission, StorageFailure, StorageFailureClass, StoredMessages, TextFold, Wire}
import chronicle.api.{IngestRequest, Message}
import com.mongodb.client.model.Filters
import io.circe.Json
import java.nio.ByteBuffer
import java.nio.charset.{CharacterCodingException, CodingErrorAction}
import java.nio.charset.StandardCharsets.{ISO_8859_1, UTF_8}
import java.security.MessageDigest
import java.time.Instant
import java.util.UUID
import org.bson.BsonDocument
import ponygirls.mongodb.{MongoStore, Query, ReadUnit, Stored}
import scala.concurrent.duration.FiniteDuration
import scala.jdk.CollectionConverters.*

/** What an ingest reads of the head that its request may extend: everything of the head's document but its envelope. */
private[mongodb] final case class HeadLayout(extent: RevisionExtent, files: List[StoredFile], chain: Vector[Byte], extendable: Boolean, last: Option[String])

/** A document of content as an ingest writes it: its collection, the document, and the bytes it measures. */
private[mongodb] final case class Written(collection: Collection, document: BsonDocument, bytes: Long)

/** What a request adds to the store as the revision after the head it was decided against: the revision as its
  * document will hold it, and the documents of the content that the revision holds beyond its head's, which are cut
  * as they are asked for: of each message its head and then its pieces, the messages in the order of their
  * positions, and then the strides of each raw file in the order of their offsets.
  *
  * @param epoch the epoch of the revision: its head's when it extends the head, else one that it begins
  * @param position the first position that `content` writes, and `raw` the first byte of each raw file that it
  *                 writes: the head's counts when the revision extends its head, else the start of everything */
private[mongodb] final case class CutRevision(revision: StoredRevision, epoch: ContentEpoch, position: Int, raw: List[Long], content: () => Iterator[Written])
private[mongodb] final case class IngestCut(native: CutRevision, transcript: () => Iterator[Written], deltas: () => Iterator[Array[Byte]])

/** How a revision's content is laid out and cut into the documents that hold it.
  *
  * '''The layout decision''' is the PostgreSQL writer's (`EpochWriter.write`, whose rule is private to it and is
  * stated again here: [[extendedFrom]]). A revision extends its head when the head is one raw file that is empty or
  * ends with a line break, the request is such a file under the head's path, its first messages are the head's (by
  * the message chain), and the head's raw bytes are whole lines at the start of the file, with the head's digest.
  * Then its content is what it adds: the messages from the head's count on and the raw bytes from the head's size
  * on, in the head's epoch. Any other revision begins an epoch and is cut whole, every file from its first byte.
  *
  * '''A message''' is a head, which holds everything of it but its text, and the pieces of its text: the bytes of
  * the text's UTF-8 form in steps of [[ContentLimits.pieceBytes]], each byte stored as the code point of its number,
  * so that the server cuts and measures the text by bytes; and beside them the fold of the text in slices of at most
  * [[ContentLimits.foldBytes]], cut between code points, each followed by the next [[FoldLookahead]] bytes of the
  * fold, so that an occurrence of a literal that begins in a slice lies whole in that slice's piece. A message has as
  * many pieces as the more numerous of the two needs, and a message with an empty text none. '''A raw file''' is
  * strides of [[ContentLimits.rawBytes]] bytes from the byte that its revision adds it from.
  *
  * '''The store's own bound.''' One document holds at most `MongoStore.DocumentBytes`. A text and a raw file are cut,
  * so neither meets it; a revision's document, which holds the request without messages and files, and a head, which
  * holds a message without its text, are one document each: a request with a larger one is refused before anything
  * of it is written, a storage failure of the class `UnitTooLarge` (state [[RevisionRow]] or [[MessageRow]]). Made
  * again it fails again. PostgreSQL has no such bound: there an envelope is bounded by the request's size alone. */
private[mongodb] object Cut {
  /** The bytes of a fold that follow a slice in its piece: the longest fold of a literal that Find takes. A literal
    * has at most `SessionMessageSearchPolicy.maximumQueryBytes` bytes, and its fold at most six for each of them: a
    * U+0000 of a literal is six stored characters (`SnapshotProjection.text`), and no other character's fold has as
    * many bytes for a byte of it. */
  val FoldLookahead: Int = 6 * SessionMessageSearchPolicy.maximumQueryBytes
  /** The states of the storage's refusal of a request whose revision or one of whose messages, without its text, does
    * not fit one document. */
  val RevisionRow = "revision-row"
  val MessageRow = "message-row"
  /** The most bytes that a character of a request takes in a stored document: a control character as JSON writes it. */
  private val CharacterBytes = 6L
  /** What a head's document holds beside the message's own texts, at the most: its key, its numbers and its names. */
  private val HeadFrame = 1024L

  /** One file whose raw is empty or ends with a line break: what a later revision may extend. */
  def extendable(snapshot: IngestRequest): Boolean = snapshot.files.size == 1 && (snapshot.files.head.content.isEmpty || snapshot.files.head.content.endsWith("\n"))
  /** The end (exclusive) of the line of `content` that starts at `from`: after its line break, or the end of the content. */
  private def lineEnd(content: String, from: Int): Int = { val newline = content.indexOf('\n', from); if (newline < 0) content.length else newline + 1 }
  private def hex(bytes: Array[Byte]): String = bytes.map(byte => f"${byte & 255}%02x").mkString
  /** Where the head's raw ends in the request's file when the request extends `head`, in characters; None when it
    * does not (the rule of `EpochWriter.prefixEnd`). */
  def extendedFrom(head: HeadLayout, snapshot: IngestRequest): Option[Int] = if (!head.extendable || !extendable(snapshot)) None else {
    val file = snapshot.files.head
    val known = head.files.head
    if (file.path != known.path || snapshot.messages.size < head.extent.messages ||
      MessageChain.extend(MessageChain.initial, snapshot.messages.iterator.take(head.extent.messages)).toVector != head.chain) None
    else {
      val digest = MessageDigest.getInstance("SHA-256")
      var (chars, bytes) = (0, 0L)
      while (bytes < known.bytes && chars < file.content.length) {
        val end = lineEnd(file.content, chars)
        val line = file.content.substring(chars, end).getBytes(UTF_8)
        digest.update(line); bytes += line.length; chars = end
      }
      Option.when(bytes == known.bytes && hex(digest.digest()) == known.sha256)(chars)
    }
  }

  /** The last point at or before `at` at which the UTF-8 text `bytes` may be cut: its end, or before a byte that
    * begins a scalar. */
  private def boundary(bytes: Array[Byte], at: Int): Int = { var point = at; while (point < bytes.length && (bytes(point) & 0xC0) == 0x80) point -= 1; point }
  /** The product read charge for one message, including the port's result wrapper. */
  def messageCost(value: Json): Long = ReadBudget.bytes(Json.obj("value" -> value))

  /** The head of the stored message `message` at `position`, and the pieces of its text. */
  def message(position: Int, message: Message, limits: ContentLimits): (StoredHead, Vector[StoredPiece]) = {
    val bytes = message.text.getBytes(UTF_8)
    val idCost = Math.toIntExact(ReadBudget.bytes(Json.fromString(message.id)))
    val head = StoredHead(position, message.id, message.role, Wire.encode(Message.codecJson, message.copy(text = "")).noSpaces, messageCost(Wire.encode(Message.codecJson, message)),
      bytes.length.toLong, limits.pieceBytes, idCost, Math.toIntExact(ReadBudget.bytes(Json.fromString(message.role))))
    val octets = (0L until bytes.length.toLong by limits.pieceBytes.toLong).map(from => new String(bytes, from.toInt, math.min(limits.pieceBytes.toLong, bytes.length - from).toInt, ISO_8859_1)).toVector
    val fold = TextFold.fold(message.text).getBytes(UTF_8)
    val slices = Vector.newBuilder[String]
    var start = 0
    while (start < fold.length) {
      val end = boundary(fold, math.min(fold.length.toLong, start.toLong + limits.foldBytes).toInt)
      val beyond = boundary(fold, math.min(fold.length.toLong, end.toLong + FoldLookahead).toInt)
      slices += new String(fold, start, beyond - start, UTF_8)
      start = end
    }
    val pieces = octets.zipAll(slices.result(), "", "").zipWithIndex.map { case ((held, slice), number) => StoredPiece(position, number, held, slice, idCost) }
    head -> pieces
  }
  private def written(collection: Collection, document: BsonDocument): Written = Written(collection, document, ContentRows.size(document))
  private def tooLarge(state: String, what: String, bytes: Long): Nothing = throw StorageFailure(StorageFailureClass.UnitTooLarge, Some(state),
    new IllegalArgumentException(s"$what would measure $bytes bytes, and one document of this store holds ${MongoStore.DocumentBytes} at the most"))

  /** The revision `number` of `source` that `snapshot` (the request after the display projection) is after `head`,
    * the head it was decided against (None: the source's first revision), with the content that it adds. Nothing is
    * read and nothing is written. A request whose revision's document, or one of whose heads, would not fit one
    * document is refused here ([[RevisionRow]], [[MessageRow]]), before anything of it is cut. */
  def revision(source: UUID, number: Int, head: Option[HeadLayout], snapshot: IngestRequest, limits: ContentLimits): CutRevision =
    separated(source, number, head, snapshot, limits).native

  def separated(source: UUID, number: Int, head: Option[HeadLayout], snapshot: IngestRequest, limits: ContentLimits): IngestCut = {
    val extension = head.flatMap(known => extendedFrom(known, snapshot).map(known -> _))
    val extended = extension.map(_._1)
    val epoch = extended.fold(ContentEpoch(source, number))(_.extent.epoch)
    val position = extended.fold(0)(_.extent.messages)
    val delta = snapshot.messages.drop(position)
    val files = snapshot.files.map(file => StoredFile(file.path, file.sha256, file.content.getBytes(UTF_8).length.toLong))
    val times = delta.iterator.flatMap(message => ArchiveProjection.parsedTime(message.timestamp)) ++ extended.flatMap(_.last).map(Instant.parse)
    val stored = StoredRevision(source, number, UUID.randomUUID(), epoch.base, snapshot.messages.size, files,
      MessageChain.extend(extended.fold(MessageChain.initial)(_.chain.toArray), delta).toVector, extendable(snapshot), times.maxOption.map(_.toString), Revisions.described(snapshot),
      Revisions.envelope(snapshot))
    // The envelope's characters are a lower bound of the document's bytes: one that is too long is not measured.
    val row = if (stored.envelope.length > MongoStore.DocumentBytes) stored.envelope.length.toLong else ContentRows.size(Revisions.document(stored))
    if (row > MongoStore.DocumentBytes) tooLarge(RevisionRow, "the revision's document, which holds the request without its messages and files,", row)
    delta.iterator.zipWithIndex.foreach { (message, index) =>
      // Only a message whose texts beside its text could fill a document is cut to be measured.
      if (CharacterBytes * (2L * (message.id.length + message.role.length) + message.parentId.fold(0)(_.length) + message.timestamp.fold(0)(_.length)) + HeadFrame > MongoStore.DocumentBytes) {
        val bytes = ContentRows.size(Heads.document(epoch, this.message(position + index, message.copy(text = ""), limits)._1))
        if (bytes > MongoStore.DocumentBytes) tooLarge(MessageRow, s"the document of message ${position + index} without its text", bytes)
      }
    }
    val raw = extension.fold(snapshot.files.map(_ => 0L))(known => List(known._1.files.head.bytes))
    def transcript(): Iterator[Written] = delta.iterator.zipWithIndex.flatMap { (message, index) =>
      val (head, pieces) = this.message(position + index, message, limits)
      Iterator.single(written(Heads.collection, Heads.document(epoch, head))) ++ pieces.iterator.map(piece => written(Pieces.collection, Pieces.document(epoch, piece)))
    }
    def deltas(): Iterator[Array[Byte]] = snapshot.files.iterator.map { file =>
      extension.fold(file.content)(known => file.content.substring(known._2)).getBytes(UTF_8)
    }
    def content(): Iterator[Written] = transcript() ++ deltas().zipWithIndex.flatMap { (added, index) =>
      MongoFilePlacement.Native.writes(epoch, index, raw(index), added, limits.rawBytes)
    }
    IngestCut(CutRevision(stored, epoch, position, raw, () => content()), () => transcript(), () => deltas())
  }
}

/** What a unit reads of the revisions and of the content they hold.
  *
  * '''What a revision holds.''' A revision's content is the documents of its epoch ([[ContentEpoch]]) below its
  * counts: the heads and the pieces of the messages at the positions below its count of messages, and of each raw
  * file the strides below that file's size. A revision that extends its predecessor holds what the predecessor holds
  * and what it added; a revision's document is written once and never changed, so what a revision holds never
  * changes. Every read here states its positions or its bytes below those counts: a document of an epoch beyond the
  * counts of a revision is a later revision's, or no revision's yet ([[Ingest]]), and is no part of an answer about
  * that revision.
  *
  * A statement takes `within`, its own time bound, where a read under a budget gives its statements one. */
private[mongodb] object Content {
  private def keys(keys: Iterable[(UUID, Int)]): java.util.List[String] = keys.map(Revisions.key(_, _)).toSeq.distinct.asJava
  /** The extent of the revision `revision` of `source`, by a statement that answers nothing of the revision's
    * envelope; None for a revision the source does not have. */
  def extent(unit: ReadUnit, source: UUID, revision: Int, within: Option[FiniteDuration]): Option[RevisionExtent] =
    Revisions.collection.in(unit).first(ContentRows.bounded(Query.id(Revisions.key(source, revision)).projected(Revisions.extentFields), within)).map(Revisions.extent)
  def extent(unit: ReadUnit, source: UUID, revision: Int): Option[RevisionExtent] = extent(unit, source, revision, None)
  /** The extents of the revisions `revisions` of `source`, each that the source has: one statement, by their keys. */
  def extents(unit: ReadUnit, source: UUID, revisions: Iterable[Int], within: Option[FiniteDuration]): Map[Int, RevisionExtent] = if (revisions.isEmpty) Map.empty else
    Revisions.collection.in(unit).all(ContentRows.bounded(Query(Filters.in("_id", keys(revisions.map(source -> _)))).projected(Revisions.extentFields), within)).map(Revisions.extent)
      .map(found => found.revision -> found).toMap
  def extents(unit: ReadUnit, source: UUID, revisions: Iterable[Int]): Map[Int, RevisionExtent] = extents(unit, source, revisions, None)
  /** The revision `revision` of `source`, its whole document, which holds the envelope; None for a revision the
    * source does not have. */
  def revision(unit: ReadUnit, source: UUID, revision: Int, within: Option[FiniteDuration]): Option[StoredRevision] =
    Revisions.collection.in(unit).first(ContentRows.bounded(Query.id(Revisions.key(source, revision)), within)).map(Revisions.revision)
  def revision(unit: ReadUnit, source: UUID, revision: Int): Option[StoredRevision] = this.revision(unit, source, revision, None)
  /** The revisions `keys`, each a source and a revision of it, whole: each that the store has. One statement, by
    * their keys; a caller bounds how many it names, since each answers its envelope. */
  def revisions(unit: ReadUnit, keys: Iterable[(UUID, Int)], within: Option[FiniteDuration]): Map[(UUID, Int), StoredRevision] = if (keys.isEmpty) Map.empty else
    Revisions.collection.in(unit).all(ContentRows.bounded(Query(Filters.in("_id", this.keys(keys))), within)).map(Revisions.revision).map(found => (found.source, found.revision) -> found).toMap
  def revisions(unit: ReadUnit, keys: Iterable[(UUID, Int)]): Map[(UUID, Int), StoredRevision] = revisions(unit, keys, None)
  /** The descriptions of the revisions `keys`, each that the store has: their envelopes and latest times and nothing
    * else of their documents. One statement, by their keys. */
  def descriptions(unit: ReadUnit, keys: Iterable[(UUID, Int)], within: Option[FiniteDuration]): Map[(UUID, Int), DescribedRevision] = if (keys.isEmpty) Map.empty else
    Revisions.collection.in(unit).all(ContentRows.bounded(Query(Filters.in("_id", this.keys(keys))).projected(Revisions.describedFields), within)).map(Revisions.described)
      .map(found => (found.source, found.revision) -> found).toMap
  def descriptions(unit: ReadUnit, keys: Iterable[(UUID, Int)]): Map[(UUID, Int), DescribedRevision] = descriptions(unit, keys, None)
  /** The description of the revision `revision` of `source`: its envelope and its latest time, by its key; None for
    * a revision the source does not have. */
  def description(unit: ReadUnit, source: UUID, revision: Int, within: Option[FiniteDuration]): Option[DescribedRevision] =
    Revisions.collection.in(unit).first(ContentRows.bounded(Query.id(Revisions.key(source, revision)).projected(Revisions.describedFields), within)).map(Revisions.described)
  /** What the stored members of the description of the revision `revision` of `source` cost a read
    * ([[Revisions.described]]), by a statement that answers nothing else of the revision; None for a revision the
    * source does not have. */
  def described(unit: ReadUnit, source: UUID, revision: Int, within: Option[FiniteDuration]): Option[Long] =
    Revisions.collection.in(unit).first(ContentRows.bounded(Query.id(Revisions.key(source, revision)).projected(ContentRows.only("described")), within))
      .map(document => Stored(Revisions.collection.name, document).long("described"))
  /** What an ingest reads of the revision `revision` of `source` as the head that its request may extend: the
    * document without its envelope. */
  def layout(unit: ReadUnit, source: UUID, revision: Int): Option[HeadLayout] =
    Revisions.collection.in(unit).first(Query.id(Revisions.key(source, revision)).projected(Revisions.layoutFields)).map(Revisions.layout)

  private def missing: Nothing = throw DomainError("projection", "message projection missing")
  private val sizeFields = ContentRows.only("cost", "size", "step", "idCost", "roleCost")
  private def sized(document: BsonDocument): SizedMessage = {
    val stored = Stored(Heads.collection.name, document)
    SizedMessage(Heads.position(stored.id), stored.long("cost"), stored.long("size"), stored.int("step"), stored.int("idCost"), stored.int("roleCost"))
  }
  /** The messages of the revision at the positions from `from` to below `until` (within its count), in their order,
    * each with the numbers that a read charges and cuts by: one statement over a range of keys, which answers nothing
    * of a message's content. `projection` when the store does not hold exactly these positions. */
  def sizes(unit: ReadUnit, extent: RevisionExtent, from: Int, until: Int, within: Option[FiniteDuration]): Vector[SizedMessage] =
    readSizes(unit, extent, from, until, within, None)

  def archiveSizes(unit: ReadUnit, extent: RevisionExtent, from: Int, until: Int, inspect: Long => Unit): Vector[SizedMessage] =
    readSizes(unit, extent, from, until, None, Some(inspect))

  private def readSizes(unit: ReadUnit, extent: RevisionExtent, from: Int, until: Int, within: Option[FiniteDuration],
    inspect: Option[Long => Unit]): Vector[SizedMessage] = {
    require(from >= 0 && from <= until && until <= extent.messages, "the positions of a revision's messages are below its count")
    val found = if (from == until) Vector.empty else
      Heads.collection.in(unit).all(ContentRows.bounded(Query(Heads.between(extent.epoch, from, until)).sorted(ContentRows.ascending).projected(sizeFields), within)).map { row =>
        inspect.foreach(_(ContentRows.size(row)))
        sized(row)
      }
    if (found.map(_.position) != (from until until).toVector) missing
    found
  }
  /** The stored messages `messages`, consecutive positions that [[sizes]] gave, in their order: of each its head's
    * rest and the bytes of its text from its pieces. Two statements, each over a range of keys; the pieces answer
    * their octets and not their folds. `projection` when the store does not hold exactly these heads, or the pieces
    * of a message do not hold exactly the bytes that its head states; `stored-row` when those bytes are no UTF-8
    * ([[decoded]]). */
  def values(unit: ReadUnit, extent: RevisionExtent, messages: Vector[SizedMessage], within: Option[FiniteDuration]): Vector[Message] =
    readValues(unit, extent, messages, within, None)

  /** A transfer admits the aggregate sizes before reconstructing and checks the independent head identity. */
  def archiveValues(unit: ReadUnit, extent: RevisionExtent, messages: Vector[SizedMessage], inspect: Long => Unit,
    admitRest: Int => Unit): Vector[Message] = readValues(unit, extent, messages, None, Some(inspect -> admitRest))

  private def readValues(unit: ReadUnit, extent: RevisionExtent, messages: Vector[SizedMessage], within: Option[FiniteDuration],
    archive: Option[(Long => Unit, Int => Unit)]): Vector[Message] = if (messages.isEmpty) Vector.empty else {
    val (from, until) = (messages.head.position, messages.last.position + 1)
    require(messages.map(_.position) == (from until until).toVector && until <= extent.messages, "the messages of one fetch are consecutive positions of the revision")
    val fields = if (archive.isEmpty) ContentRows.only("rest", UploadCommit.RestBytes) else ContentRows.only("rest", UploadCommit.RestBytes, "id", "role")
    val rests = Heads.collection.in(unit).all(ContentRows.bounded(Query(Heads.between(extent.epoch, from, until)).sorted(ContentRows.ascending).projected(fields), within)).map { document =>
      archive.foreach(_._1(ContentRows.size(document)))
      val stored = Stored(Heads.collection.name, document)
      val position = Heads.position(stored.id)
      val split = Option.when(document.containsKey(UploadCommit.RestBytes))(stored.int(UploadCommit.RestBytes))
      val identity = archive.map { (_, admitRest) =>
        if (position < from || position >= until || split.exists(_ <= 0)) missing
        split.foreach(admitRest)
        stored.text("id") -> stored.text("role")
      }
      (position, stored.text("rest"), split, identity)
    }
    if (rests.map(_._1) != messages.map(_.position)) missing
    val texts = messages.map(message => new java.io.ByteArrayOutputStream(Math.toIntExact(message.size)))
    val extras = rests.map(_._3.map(size => new java.io.ByteArrayOutputStream(size)))
    var last = (from - 1, -1)
    Pieces.collection.in(unit).foreach(ContentRows.bounded(Query(Pieces.between(extent.epoch, from, until)).sorted(ContentRows.ascending).projected(ContentRows.only("octets", UploadCommit.RestPiece)), within)) { document =>
      archive.foreach(_._1(ContentRows.size(document)))
      val stored = Stored(Pieces.collection.name, document)
      val (position, number) = Pieces.named(stored.id)
      // The pieces of a message are numbered from 0 without a gap, and the server answers them in the keys' order.
      if (position < from || position >= until || number != (if (position == last._1) last._2 + 1 else 0)) missing
      last = (position, number)
      val index = position - from
      val text = octets(stored)
      if (archive.nonEmpty && text.length > messages(index).size - texts(index).size()) missing
      texts(index).write(text)
      if (document.containsKey(UploadCommit.RestPiece)) {
        val extra = extras(index).getOrElse(missing)
        val bytes = stored.bytes(UploadCommit.RestPiece)
        if (archive.nonEmpty && bytes.length > rests(index)._3.getOrElse(missing) - extra.size()) missing
        extra.write(bytes)
      }
    }
    messages.lazyZip(rests).lazyZip(texts).lazyZip(extras).map { (message, rest, text, extra) =>
      if (text.size.toLong != message.size) missing
      val fields = extra.fold(rest._2) { buffer =>
        if (!rest._3.contains(buffer.size())) missing
        decoded(buffer.toByteArray)
      }
      val decodedMessage = stored(fields).copy(text = decoded(text.toByteArray))
      if (rest._4.exists(_ != (decodedMessage.id -> decodedMessage.role))) missing
      decodedMessage
    }
  }
  /** The text whose UTF-8 form the stored octets `bytes` are: a whole text, or the part of one between two points at
    * which it may be cut. Octets that are no UTF-8, which no writer of this storage stores, are the store's
    * `stored-row`: a read answers no replacement character for them. */
  def decoded(bytes: Array[Byte]): String =
    try UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString
    catch { case _: CharacterCodingException => ContentRows.broken(Pieces.collection, "octets") }
  /** The largest code point of a stored octet. */
  private val Octet = '\u00ff'
  /** The bytes that the field `field` of a piece's document holds as octets: the field `octets`, or a part of it
    * that a statement answered under another name. */
  def octets(piece: Stored, field: String = "octets"): Array[Byte] = {
    val held = piece.text(field)
    if (held.exists(_ > Octet)) ContentRows.broken(Pieces.collection, "octets")
    held.getBytes(ISO_8859_1)
  }
  /** The message that a head's rest holds, without its text. */
  def stored(rest: String): Message = (for {
    json <- io.circe.parser.parse(rest).toOption
    message <- Message.codecJson.decode(Wire.ctx, json).toOption
  } yield message).getOrElse(ContentRows.broken(Heads.collection, "rest"))
  /** The message of the id `id` in the revision, an id matched as it is written, with its numbers; None when the
    * revision has no such message. One statement, by the index `named` and below the revision's count: a head of
    * the epoch at or beyond that count is a later revision's or no revision's, and is no message of this one. */
  def locate(unit: ReadUnit, extent: RevisionExtent, id: String, within: Option[FiniteDuration]): Option[SizedMessage] = {
    val found = Heads.collection.in(unit).all(ContentRows.bounded(Query(Filters.and(Filters.eq("epoch", Heads.epochField(extent.epoch)), Filters.eq("id", id),
      Filters.lt("_id", Heads.key(extent.epoch, extent.messages)))).hinted(Heads.Named.keys).projected(sizeFields).limited(2), within)).map(sized)
    if (found.size > 1) throw DomainError("projection", "message projection holds an id twice")
    found.headOption
  }
  /** The bytes of the raw file at `file` of the revision, which has `bytes` of them: its strides below that size, by
    * one statement over a range of keys. `projection` unless they follow one another from the file's first byte to
    * its last. Used by the fixtures' whole-file snapshot projection. The raw port reads through [[FileBytes]]. */
  def raw(unit: ReadUnit, extent: RevisionExtent, file: Int, bytes: Long): Array[Byte] = {
    def missing: Nothing = throw DomainError("projection", "raw file projection missing")
    val whole = new java.io.ByteArrayOutputStream(Math.toIntExact(bytes))
    if (bytes > 0L) RawStrides.collection.in(unit).foreach(Query(RawStrides.between(extent.epoch, file, 0L, bytes)).sorted(ContentRows.ascending)) { document =>
      val stride = RawStrides.stride(document)
      if (stride.file != file || stride.at != whole.size.toLong) missing
      whole.write(stride.bytes)
    }
    if (whole.size.toLong != bytes) missing
    whole.toByteArray
  }
  /** What a claim of the revision reads of its messages (`ClaimedMessages`), each read a unit of `storage` of its own. */
  def claimed(storage: StorageUnits, extent: RevisionExtent): ClaimedMessages = new ClaimedContent(storage, extent)
}

/** One message of a revision as a read finds it before it fetches anything of it: its position, what its row costs a
  * read, the UTF-8 bytes of its text and the step its text is cut by, and what its id and its role cost. */
private[mongodb] final case class SizedMessage(position: Int, cost: Long, size: Long, step: Int, idCost: Int, roleCost: Int)

/** What a claim holds of its revision's messages on this store (`ClaimedMessages`): their count and a reader that
  * reads them by position, each read a unit of its own that only reads, as PostgreSQL's reader reads them
  * (`StoredMessages`, whose sizes and bounds these are): first the stored numbers of the next
  * `StoredMessages.sizeBatch` positions, which fetches no value, then the values of consecutive messages up to
  * `StoredMessages.runBytes` together; a message above `SnapshotAdmission.largeBodyBytes` alone, inside the fetch's
  * large-decode admission, with no unit open while it waits; a message whose decode would exceed the fetch's budget
  * refused (`index-budget-exceeded`) before a value of its batch is fetched, by every read of its reader: a reader
  * keeps the numbers of a batch only once it has judged them. The size of a message is what PostgreSQL
  * measures of it (the bytes of its value as `jsonb` writes it), which is its stored cost less the eleven bytes of
  * the row around it.
  *
  * The revision is immutable. Every fetch first checks the source in the same snapshot, including after a wait
  * for large-decode admission. A purged source or a fetch missing its revision's messages fails `stale-claim`. */
private[mongodb] final class ClaimedContent(storage: StorageUnits, extent: RevisionExtent) extends ClaimedMessages {
  val count: Int = extent.messages
  /** What the row `{"value"}` of a message costs beyond the value: its braces, the key, the colon and the space. */
  private val RowBytes = 11L
  private def current[A](read: => A): A = try read catch { case error: DomainError if error.code == "projection" => throw DomainError("stale-claim", "indexing claim is no longer current") }
  private def live[A](read: ReadUnit => A): A = storage.reading { unit =>
    if (!Sources.get(unit, extent.source).exists(source => !source.tombstone && source.head >= extent.revision)) Authority.stale
    read(unit)
  }
  def reader(fetch: MessageFetch): ProblemPassages.SourceMessages = new ProblemPassages.SourceMessages {
    private var sized = Vector.empty[SizedMessage]
    def count: Int = ClaimedContent.this.count
    private def at(position: Int): Option[SizedMessage] = sized.headOption.map(position - _.position).filter(index => index >= 0 && index < sized.size).map(sized)
    private def bytes(message: SizedMessage): Long = message.cost - RowBytes
    private def large(message: SizedMessage): Boolean = bytes(message) > SnapshotAdmission.largeBodyBytes
    private def decoded(unit: ReadUnit, messages: Vector[SizedMessage]): Vector[Message] = current(Content.values(unit, extent, messages, None)).map(ProblemPassages.SourceMessages.checked)
    /** The messages from `first` on that one fetch holds: up to the run's bytes, and no large one. */
    private def run(unit: ReadUnit, first: SizedMessage): Vector[Message] = {
      val from = sized.drop(first.position - sized.head.position)
      var (end, held) = (1, bytes(first))
      while (end < from.size && !large(from(end)) && held + bytes(from(end)) <= StoredMessages.runBytes) { held += bytes(from(end)); end += 1 }
      decoded(unit, from.take(end))
    }
    def read(from: Int): Vector[Message] = {
      Check(from >= 0 && from < count, "internal", "stored message read outside the revision")
      // A large message waits for its admission with no unit open, and is read in a unit of its own once admitted.
      def admitted(message: SizedMessage): Vector[Message] = fetch.large(live(unit => decoded(unit, Vector(message))))
      at(from) match {
        case Some(message) => if (large(message)) admitted(message) else live(unit => run(unit, message))
        case None => live { unit =>
          val batch = current(Content.sizes(unit, extent, from, math.min(count.toLong, from.toLong + StoredMessages.sizeBatch).toInt, None))
          batch.foreach { message =>
            Check(BigInt(bytes(message)) * IndexingBudget.messageDecodeFactor <= BigInt(fetch.budgetBytes), IndexingBudget.exceededCode,
              s"message ${message.position} of ${bytes(message)} stored bytes would take ${BigInt(bytes(message)) * IndexingBudget.messageDecodeFactor} bytes to decode, above the budget of ${fetch.budgetBytes}")
          }
          // The numbers of a batch are kept for the reads that follow only once every message of it is within the budget.
          sized = batch
          Option.unless(large(batch.head))(run(unit, batch.head))
        }.getOrElse(admitted(sized.head))
      }
    }
  }
}
