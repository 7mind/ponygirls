package chronicle.storage.clickhouse

import chronicle.{ArchiveProjection, Check, ClaimedMessages, DomainError, EpochWriter, IndexingBudget, MessageChain, MessageFetch, ProblemPassages, ReadBudget, ResumableSha256,
  SnapshotAdmission, StorageFailure, StorageFailureClass, StoredMessages, TextFold, UploadValidation, Wire}
import chronicle.api.{IngestRequest, Message}
import io.circe.Json
import java.nio.charset.StandardCharsets.UTF_8
import java.security.MessageDigest
import java.time.Instant
import java.util.UUID
import ponygirls.clickhouse.{Parameter, ReadView, SnapshotQuery, SnapshotTable, Stage, StagedRow, StagedTable, StagedValue, Staging}
import scala.collection.mutable
import scala.concurrent.duration.FiniteDuration

/** What an ingest staged of a segment: its place in the epoch, what it holds, and the stage of its rows in each table of
  * [[ChronicleTables.SegmentTables]] (None: no row of that table). */
private[clickhouse] final case class StagedSegment(number: Int, first: Int, messages: Int, raw: List[RawRange], firstRecord: Int, records: Int, fragments: Int,
  stages: Vector[Option[Stage]], rawFiles: List[RawFiles.AtFile], rawExtents: List[ClickHouseFilePlacement.Prepared] = Nil)
/** The fragments of a head's metadata values: staged for this head, or the stage the head before it names, whose
  * metadata values are the same. */
private[clickhouse] enum MetadataFragments {
  case Fresh(stage: Stage)
  case Kept(stage: String)
}
/** What an ingest staged for the revision after `base`, and the facts of that revision that follow from the request
  * and from `base` alone. Nothing of it is visible: no row names its stages until a unit records them.
  *
  * @param source the source the rows are staged under: the base's, or a new source's id
  * @param base the head revision the rows continue or replace; None for a source's first revision
  * @param epoch the epoch of the new revision: the base's when it extends the base, else a new one
  * @param extended whether the new revision extends the base: it holds the base's segments and `segment`
  * @param segment what was staged for the epoch, None when the new revision adds nothing to it */
private[clickhouse] final case class StagedRevision(source: UUID, base: Option[StoredRevision], epoch: UUID, extended: Boolean, segment: Option[StagedSegment],
  metadata: Option[MetadataFragments], messages: Int, records: Int, messageBytes: Long, fragments: Long, files: List[StoredFile], chain: String, rawState: Option[String],
  messageTime: Option[String]) {
  /** How many segments of its epoch the new revision holds. */
  def segments: Int = (if (extended) base.fold(0)(_.segments) else 0) + segment.size
  /** Every stage the staging opened, for a case that looks at what became of them. */
  def stages: List[Stage] = segment.toList.flatMap(_.stages.flatten) ++ metadata.collect { case MetadataFragments.Fresh(stage) => stage }
}

/** One message of a page as the store's first statement finds it: its position, what its row costs a read and the
  * UTF-8 bytes of its stored value. */
private[clickhouse] final case class SizedMessage(position: Int, cost: Long, size: Long)

/** A revision's content in the staged tables (the design's sections 2.3 and 2.4): how an ingest lays a revision out and
  * stages it, and how a unit reads the messages a revision holds.
  *
  * '''Epochs.''' An epoch is the content of one or more revisions of a source that each extend the one before: a list
  * of segments (`ch.seg`), numbered from 0, each one step of its growth, staged by one ingest. A revision holds the
  * first `segments` of its epoch (`ch.rev`). So a revision that appends to its predecessor stages the appended rows
  * only, and the predecessor reads on as it did. A message's ordinal is its position in the revision, in every segment.
  *
  * '''The layout decision''' is the PostgreSQL writer's (`EpochWriter.write`, whose rule is private to it and is stated
  * again here: [[extendedFrom]]). A revision extends its predecessor when the request is one raw file that is empty or
  * ends with a line break, under the predecessor's path; its first messages are the predecessor's (by the message
  * chain); and the predecessor's raw bytes are whole lines at the start of the file, with the predecessor's digest. Any
  * other revision begins an epoch and is staged whole. Where PostgreSQL stores a revision of several files, or one whose
  * file does not end with a line break, as one snapshot row (its "legacy layout"), this store stages it like any other
  * revision that begins an epoch: its files as rows of `ch_raw` under their places, the last row of such a file
  * without a line break. No later revision extends it.
  *
  * '''What is read of a revision''' is the rows of the stages that its segments name, and nothing else: every statement
  * here takes the stages from the unit's state of `ch.seg` in the statement itself (the engine's invariant I5). A
  * staged row never changes, and rows under a stage that no row names (a failed ingest's) belong to no revision. */
private[clickhouse] object Content {
  /** The text of one staged `INSERT`, in characters of its values, and its rows: beyond either the rows go on in the
    * next statement. A row larger than the first is a statement of its own. */
  val BatchCharacters: Long = 4L * 1024 * 1024
  val BatchRows = 20000
  /** The UTF-8 bytes of stored message values that one statement fetches. A value is JSON text, and the server writes
    * it into its answer as a JSON string, at most twice as long (a quote and a backslash take two bytes); so an answer
    * stays below the engine's bound of 64 MiB. A value above this is fetched alone, in windows of this size as base64
    * (four bytes for three). */
  val FetchBytes: Long = 24L * 1024 * 1024

  def hex(bytes: Array[Byte]): String = EpochWriter.hex(bytes)
  def unhex(text: String): Array[Byte] = {
    require(text.length % 2 == 0, "not hexadecimal")
    text.grouped(2).map(pair => Integer.parseInt(pair, 16).toByte).toArray
  }
  /** One file whose raw is empty or ends with a line break: what a later revision may extend. */
  def extendable(snapshot: IngestRequest): Boolean = snapshot.files.size == 1 && (snapshot.files.head.content.isEmpty || snapshot.files.head.content.endsWith("\n"))
  /** The end (exclusive) of the line of `content` that starts at `from`: after its line break, or the end of the content. */
  private def lineEnd(content: String, from: Int): Int = { val newline = content.indexOf('\n', from); if (newline < 0) content.length else newline + 1 }
  /** Where the head's raw ends in the request's file when the request extends `head`, in characters; None when it does
    * not (the rule of `EpochWriter.prefixEnd`). */
  def extendedFrom(head: StoredRevision, snapshot: IngestRequest): Option[Int] = RevRow.rawEncoding(head.rawState)._2.filter(_ => extendable(snapshot)).flatMap { _ =>
    val file = snapshot.files.head
    val known = head.files.head
    if (file.path != known.path || snapshot.messages.size < head.messages || hex(MessageChain.extend(MessageChain.initial, snapshot.messages.iterator.take(head.messages))) != head.chain) None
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

  private def text(value: String): StagedValue = StagedValue.Text(value)
  /** Inserts `rows` under a new stage of `table`, in statements within [[BatchCharacters]] and [[BatchRows]]; None
    * without a row. */
  def insert(staging: Staging, table: StagedTable, owner: String, source: UUID, rows: Iterator[StagedRow]): Option[Stage] = if (!rows.hasNext) None else {
    val stage = staging.open(table, owner, source.toString)
    val batch = mutable.ArrayBuffer.empty[StagedRow]
    var characters = 0L
    def flush(): Unit = if (batch.nonEmpty) { stage.insert(batch.toVector); batch.clear(); characters = 0L }
    rows.foreach { row =>
      val size = row.values.iterator.map { case StagedValue.Text(value) => value.length.toLong; case StagedValue.Vector(value) => value.size.toLong * 16 }.sum
      if (batch.nonEmpty && (characters + size > BatchCharacters || batch.size >= BatchRows)) flush()
      batch += row; characters += size
    }
    flush()
    Some(stage)
  }
  /** A row that the server would not take: a staged row travels as one JSON object, of at most `most` bytes
    * ([[StorageLimits.stagedRowBytes]]). The request is refused whole, before any row of it is staged, with the class of
    * a unit that changes more than the store takes: made again it fails again. `texts`: the row's values. */
  private def within(most: Long, table: StagedTable, texts: String*): Unit = {
    // Six bytes are the most a character travels in: only a row that long is measured as it travels.
    if (texts.iterator.map(_.length.toLong).sum * 6L > most) {
      val bytes = texts.iterator.map(Measure.json).sum
      if (bytes > most) throw StorageFailure(StorageFailureClass.UnitTooLarge, Some("staged-row"),
        new IllegalArgumentException(s"a row of ${table.name} of $bytes bytes is more than the $most that one staged row may travel in"))
    }
  }
  def encodeMessage(message: Message, room: Long): (String, Long) = {
    val encoded = Wire.encode(Message.codecJson, message)
    val value = encoded.noSpaces
    if (value.length.toLong * 24L > room) within(room, ChronicleTables.Messages, message.id, value, TextFold.fold(message.text))
    value -> ReadBudget.bytes(Json.obj("value" -> encoded))
  }
  def messageRow(position: Long, message: Message, value: String, cost: Long, size: Long): StagedRow =
    StagedRow(position, List(text(message.id), text(value), text(TextFold.fold(message.text)), text(cost.toString), text(size.toString)))
  def messageFragments(message: Message): Iterator[String] = ArchiveProjection.fragments(TextFold.fold(message.text))
  def fragmentRow(ordinal: Long, value: String): StagedRow = StagedRow(ordinal, List(text(value)))

  /** The values the archive's literal matching reads of a revision's description, as the fragments of their folds. */
  def metadataFragments(snapshot: IngestRequest): List[String] =
    ArchiveProjection.metadataValues(snapshot.metadata, snapshot.source).flatMap(value => ArchiveProjection.fragments(TextFold.fold(value)))

  /** Stages what the revision `snapshot` (the request after the display projection) adds to `base`, the head it was
    * decided against, under `source`, for `owner`: the messages past the base with their folds, costs and sizes, the
    * raw lines past the base's in segments, the keys of their records, the fragments of the messages' folds, and the
    * fragments of the metadata values unless they are those of `described`, the base's description. Staged `INSERT`s
    * only: nothing is read, and nothing names the stages until a unit records them.
    *
    * `internal` when the raw's digest state does not reproduce the request's digest, as the PostgreSQL writer checks
    * what it stored. A message or a raw row that would travel in more than `rowBytes` is refused before any row is
    * staged, with a storage failure of the class `UnitTooLarge` ([[within]]): a message by its stored value, which
    * holds its every field, and the fold of its text; a raw row by its lines. */
  def stage(staging: Staging, owner: String, source: UUID, base: Option[StoredRevision], described: Option[HeadDescription], snapshot: IngestRequest, limits: StorageLimits, preflight: (List[RawFiles.AtFile], Int, List[RawRange], Boolean) => Unit): StagedRevision =
    plan(owner, source, base, described, snapshot, limits, (raw, _, segment, ranges, present) => preflight(raw, segment, ranges, present), None)(staging)

  /** Filesystem preparation runs on the thread holding the shard scope; execute the returned structured-stage
    * plan separately on the engine's worker. The worker does not need the filesystem scope or a byte adapter. */
  def plan(owner: String, source: UUID, base: Option[StoredRevision], described: Option[HeadDescription], snapshot: IngestRequest, limits: StorageLimits,
    preflight: (List[RawFiles.AtFile], (Long, Long), Int, List[RawRange], Boolean) => Unit,
    fs: Option[ClickHouseFilePlacement.Whole]): Staging => StagedRevision = {
    base.foreach { revision => if (RevRow.rawEncoding(revision.rawState)._1 != fs.map(_.placement.binding)) ClickHouseFileRows.bindingFailure() }
    // What a row's values may travel in: the bound of a row, less the owner's name, which every row carries.
    val room = limits.stagedRowBytes - Measure.json(owner)
    val bytes = snapshot.files.iterator.map(file => RawFiles.utf8Bytes(file.content, 0)).toVector
    val total = bytes.sum
    if (total > limits.rawIngestBytes) RawFiles.oversized("raw-ingest", s"$total raw bytes exceed the ${limits.rawIngestBytes} byte ClickHouse ingest bound")
    val extension = base.flatMap(head => extendedFrom(head, snapshot).map(head -> _))
    val head = extension.map(_._1)
    val epoch = head.fold(UUID.randomUUID())(_.epoch)
    val firstPosition = head.fold(0)(_.messages)
    val firstRecord = head.fold(0)(_.records)
    val delta = snapshot.messages.drop(firstPosition)

    // Raw byte cuts and record provenance are independent. In an append both begin at the validated prefix end.
    val digest = Option.when(extendable(snapshot))(head.fold(ResumableSha256()) { previous => fs match {
      case None => ResumableSha256.resume(unhex(previous.rawState.get))
      case Some(selected) => selected.resume(previous)
    } })
    val raw = mutable.ListBuffer.empty[RawFiles.AtFile]
    val onDisk = mutable.ListBuffer.empty[ClickHouseFilePlacement.Delta]
    val keys = mutable.ArrayBuffer.empty[StagedRow]
    val ranges = mutable.ListBuffer.empty[RawRange]
    val files = mutable.ListBuffer.empty[StoredFile]
    val keyDigest = MessageDigest.getInstance("SHA-256")
    val token = RawFiles.token(source, epoch, UUID.randomUUID())
    var records = 0
    var ordinal = 0L
    snapshot.files.zipWithIndex.foreach { (file, place) =>
      val content = file.content
      val offset = head.fold(0L)(_.files.head.bytes)
      val length = bytes(place) - offset
      var end = extension.fold(0)(_._2)
      if (length > 0) {
        if (fs.nonEmpty) onDisk += ClickHouseFilePlacement.Delta(place, offset, length, content, end)
        else {
          val prepared = RawFiles.Native.prepare(token, RawFiles.blocks(content, end, length))
          val plan = RawFiles.AtFile(place, offset, ordinal, prepared)
          raw += plan
          ordinal += prepared.lengths.size
        }
        ranges += RawRange(place, offset, length)
      }
      while (end < content.length) {
        val stop = lineEnd(content, end)
        val line = content.substring(end, stop)
        digest.foreach(_.update(line.getBytes(UTF_8))); end = stop
        UploadValidation.recordLines(line).foreach { record =>
          val json = io.circe.parser.parse(record).fold(_ => throw DomainError("internal", "validated raw record does not parse"), identity)
          val hashed = UploadValidation.parentKeys(List("id", "uuid").flatMap(field => json.hcursor.get[String](field).toOption).distinct).map(key => hex(keyDigest.digest(key.getBytes(UTF_8))))
          if (hashed.nonEmpty) keys += StagedRow((firstRecord + records).toLong, List(text(hashed.mkString(" "))))
          records += 1
        }
      }
      files += StoredFile(file.path, file.sha256, bytes(place))
    }
    // The stored state must give the digest the request was validated with: the head's state continued over the delta.
    digest.foreach(state => Check(hex(state.digest) == snapshot.digest, "internal", "stored raw digest state does not reproduce the request digest"))

    // The messages past the base as they are stored, each encoded once: its value and what its row costs a read. A
    // message whose row could not travel is found here, before the first INSERT, and by its value, not by its text:
    // the value holds every field of the message, and no rule of a request bounds a timestamp. A row is the id, the
    // value and the fold of the text. The id's characters and the text's are in the value, a fold has at most two
    // characters for each of its text (`TextFold`: U+0130 alone folds to two), and a character travels in six bytes
    // at the most: so a row travels in at most twenty-four bytes for each character of its value, and only a value
    // that long is measured as it travels.
    val stored = delta.map(encodeMessage(_, room))
    var (messageBytes, fragmentBound, fragmentRows) = (0L, 0L, 0)
    val messages = delta.iterator.zip(stored).zipWithIndex.map { case ((message, (value, cost)), index) =>
      val size = value.getBytes(UTF_8).length.toLong
      messageBytes += size
      fragmentBound += (message.text.getBytes(UTF_8).length + EpochWriter.fragmentTextBytes - 1) / EpochWriter.fragmentTextBytes
      messageRow((firstPosition + index).toLong, message, value, cost, size)
    }
    val fragments = delta.iterator.flatMap(messageFragments).map { fragment =>
      fragmentRows += 1
      fragmentRow((fragmentRows - 1).toLong, fragment)
    }
    val plannedRaw = raw.toList
    val plannedRanges = ranges.toList
    val number = head.fold(0)(_.segments)
    val hasSegment = delta.nonEmpty || plannedRanges.nonEmpty || keys.nonEmpty
    val payload = RawFiles.payload(owner, source, plannedRaw, limits.stagedRowBytes)
    val external = onDisk.toList
    val cost = fs.fold((0L, 0L))(selected => ClickHouseFilePlacement.costs(selected.placement.binding, source, epoch, number, external, limits))
    preflight(plannedRaw, cost, number, plannedRanges, hasSegment)
    val prepared = fs.toList.flatMap(selected => external.map(selected.placement.prepare(selected.token, source, epoch, number, _)))
    val state = fs match {
      case None => digest.map(hash => hex(hash.state))
      case Some(selected) => RevRow.packedRaw(selected.placement.binding, digest.map(ClickHouseFilePlacement.midstate))
    }

    staging => {
      val stages = Vector(insert(staging, ChronicleTables.Messages, owner, source, messages), RawFiles.stage(staging, owner, source, payload),
        insert(staging, ChronicleTables.Records, owner, source, keys.iterator), insert(staging, ChronicleTables.Fragments, owner, source, fragments))
      val segment = Option.when(prepared.nonEmpty || stages.exists(_.nonEmpty))(
        StagedSegment(number, firstPosition, delta.size, plannedRanges, firstRecord, records, fragmentRows, stages, plannedRaw.map(_.indexOnly), prepared))

      // The fragments of the metadata values: the head's own, under a stage that its description alone names.
      val values = metadataFragments(snapshot)
      val metadata = described.filter(_ => base.exists(known => metadataFragments(known.request) == values)).map(known => Option.when(known.metadataStage.nonEmpty)(MetadataFragments.Kept(known.metadataStage)))
        .getOrElse(insert(staging, ChronicleTables.Fragments, owner, source, values.iterator.zipWithIndex.map((value, index) => StagedRow(index.toLong, List(text(value))))).map(MetadataFragments.Fresh(_)))

      val times = delta.iterator.flatMap(message => ArchiveProjection.parsedTime(message.timestamp)) ++ head.flatMap(_.messageTime).map(Instant.parse)
      StagedRevision(source, base, epoch, head.nonEmpty, segment, metadata, snapshot.messages.size, firstRecord + records, head.fold(0L)(_.messageBytes) + messageBytes,
        head.fold(0L)(_.fragments) + fragmentBound, files.toList, hex(MessageChain.extend(head.fold(MessageChain.initial)(known => unhex(known.chain)), delta)),
        state, times.maxOption.map(_.toString))
    }
  }

  /** The content a revision holds, for the statements of a unit: the rows of `ch_messages` (and of the other tables of
    * a segment) under the stages that the first `revision.segments` segments of its epoch name, in the unit's state.
    * It takes the revision's extent, which a read has without the revision's row ([[Reads.extent]]). */
  final case class Held(owner: String, revision: RevisionExtent) {
    val table: SnapshotTable = SnapshotTable("segs", ChronicleKinds.Seg.name, ChronicleKinds.Seg.prefix(revision.source, revision.epoch))
    /** Every key of a segment the revision holds is below this one, and no other key of the epoch's segments is. */
    private val below = ChronicleKinds.Seg.key(revision.source, revision.epoch, revision.segments)
    val parameters: List[(String, Parameter)] = List("owner" -> Parameter.Text(owner), "source" -> Parameter.Text(revision.source.toString), "held" -> Parameter.Text(below))
    /** The condition that a row of `table` is the revision's: under one of its stages of the table at `place` of
      * [[ChronicleTables.SegmentTables]], `also` narrowing the segments. */
    def rows(place: Int, also: String = ""): String =
      s"namespace = {owner:String} AND source = {source:String} AND stage IN (SELECT a1[$place] FROM segs WHERE key < {held:String}$also)"
  }
  object Held {
    /** The content of a revision whose whole row a unit has read. */
    def apply(owner: String, stored: StoredRevision): Held = Held(owner, stored.extent)
  }
  private val MessagesPlace = ChronicleTables.SegmentTables.indexOf(ChronicleTables.Messages) + 1
  private def between(from: Int, until: Int): List[(String, Parameter)] = List("from" -> Parameter.Whole(from.toLong), "until" -> Parameter.Whole(until.toLong))
  /** The segments that hold a position from `from` to below `until`, and the positions themselves. */
  private def positions(held: Held): String = held.rows(MessagesPlace, " AND n1 < {until:Int64} AND n1 + n2 > {from:Int64}") + " AND ordinal >= {from:Int64} AND ordinal < {until:Int64}"
  private def missing: Nothing = throw DomainError("projection", "message projection missing")

  /** The messages of the revision at the positions from `from` to below `until` (within its count), in their order,
    * each with its stored cost and size: one statement, which fetches no value. `projection` when the store does not
    * hold exactly these positions. `bound`, here and in [[values]]: the statement's own time bound, which an admitted
    * read gives its statements (`SnapshotQuery.within`): the server ends the statement at it, and the read fails
    * `unit-too-long`. */
  def sizes(view: ReadView, held: Held, from: Int, until: Int, bound: Option[FiniteDuration] = None): Vector[SizedMessage] = {
    val rows = view.select(SnapshotQuery(s"SELECT ordinal, toUInt64(cost) AS cost, toUInt64(size) AS size FROM ${ChronicleTables.Messages.name} WHERE ${positions(held)} " +
      "ORDER BY ordinal ASC LIMIT {count:UInt64}", List(held.table), held.parameters ++ between(from, until) ++ List("count" -> Parameter.Whole((until - from).toLong + 1L)), bound)) { record =>
      SizedMessage(record.whole("ordinal").toInt, record.whole("cost"), record.whole("size"))
    }
    if (rows.map(_.position) != (from until until).toVector) missing
    rows
  }
  /** The stored values of `messages`, consecutive positions that [[sizes]] gave, in their order: fetched in statements
    * of at most `most` bytes of values ([[FetchBytes]]; a case gives a small bound), a larger value alone and in
    * windows. */
  def values(view: ReadView, held: Held, messages: Vector[SizedMessage], most: Long = FetchBytes, bound: Option[FiniteDuration] = None): Vector[String] = {
    val values = Vector.newBuilder[String]
    var rest = messages
    while (rest.nonEmpty) {
      if (rest.head.size > most) { values += window(view, held, rest.head, most, bound); rest = rest.tail }
      else {
        var (count, bytes) = (0, 0L)
        while (count < rest.size && rest(count).size <= most && bytes + rest(count).size <= most) { bytes += rest(count).size; count += 1 }
        val (from, until) = (rest.head.position, rest.head.position + count)
        val rows = view.select(SnapshotQuery(s"SELECT ordinal, value FROM ${ChronicleTables.Messages.name} WHERE ${positions(held)} ORDER BY ordinal ASC LIMIT {count:UInt64}",
          List(held.table), held.parameters ++ between(from, until) ++ List("count" -> Parameter.Whole(count.toLong + 1L)), bound))(record => record.whole("ordinal").toInt -> record.text("value"))
        if (rows.map(_._1) != (from until until).toVector) missing
        values ++= rows.map(_._2)
        rest = rest.drop(count)
      }
    }
    values.result()
  }
  /** One value above [[FetchBytes]], cut in the statement: its bytes in windows, each as base64, since a window's ends
    * fall inside characters. */
  private def window(view: ReadView, held: Held, message: SizedMessage, most: Long, bound: Option[FiniteDuration]): String = {
    val bytes = new java.io.ByteArrayOutputStream(message.size.toInt)
    var start = 0L
    while (start < message.size) {
      val part = view.select(SnapshotQuery(s"SELECT base64Encode(substring(value, {start:UInt64}, {length:UInt64})) AS part FROM ${ChronicleTables.Messages.name} WHERE ${positions(held)} LIMIT 2",
        List(held.table), held.parameters ++ between(message.position, message.position + 1) ++ List("start" -> Parameter.Whole(start + 1L), "length" -> Parameter.Whole(most)), bound))(_.text("part"))
      if (part.size != 1) missing
      val decoded = java.util.Base64.getDecoder.decode(part.head)
      if (decoded.isEmpty) missing
      bytes.write(decoded); start += decoded.length
    }
    new String(bytes.toByteArray, UTF_8)
  }
  def message(value: String): Message = Wire.decode(Message.codecJson, Wire.parse(value))
  /** Where the message of the id `id` stands in the revision, an id matched as it is written; None when the revision has
    * no such message. One statement over the ids of the revision's messages. */
  def locate(view: ReadView, held: Held, id: String): Option[Int] = {
    val found = view.select(SnapshotQuery(s"SELECT ordinal FROM ${ChronicleTables.Messages.name} WHERE ${held.rows(MessagesPlace)} AND message_id = {message:String} AND ordinal < {count:Int64} " +
      "ORDER BY ordinal ASC LIMIT 2", List(held.table), held.parameters ++ List("message" -> Parameter.Text(id), "count" -> Parameter.Whole(held.revision.messages.toLong))))(_.whole("ordinal").toInt)
    if (found.size > 1) throw DomainError("projection", "message projection holds an id twice")
    found.headOption
  }
}

/** What a claim holds of its revision's messages on this store (`ClaimedMessages`): their count and a reader that
  * reads them by position, each read a unit of its own that only reads, as PostgreSQL's reader reads them
  * (`StoredMessages`, whose sizes and bounds these are): first the stored sizes of the next `StoredMessages.sizeBatch`
  * positions, which fetches no value, then the values of consecutive messages up to `StoredMessages.runBytes` together;
  * a message above `SnapshotAdmission.largeBodyBytes` alone, inside the fetch's large-decode admission; a message whose
  * decode would exceed the fetch's budget refused (`index-budget-exceeded`) before a value of its batch is fetched. The
  * size of a message is what PostgreSQL measures of it (the bytes of its value as `jsonb` writes it), which is its
  * stored cost less the eleven bytes of the row around it.
  *
  * The revision is immutable, so nothing of it is read again: a read is the revision's rows in the state of its own
  * unit. Once the source was purged that state holds no segment of the revision, the read finds fewer messages than it
  * asked for, and it fails `stale-claim`, "indexing claim is no longer current", as PostgreSQL's does.
  *
  * Each read is a unit of `storage` that only reads. */
private[clickhouse] final class StagedMessages(storage: ClickHouseStorage, held: Content.Held) extends ClaimedMessages {
  private def reading[A](work: ReadView => A): A = storage.reading { view =>
    import ChronicleKinds.Src
    val live = view.get(Src.name, Src.key(held.revision.source)).map(SrcRow.value)
    if (!live.exists(source => source.owner == held.owner && !source.tombstone)) Authority.stale
    work(view)
  }
  val count: Int = held.revision.messages
  /** What the row `{"value"}` of a message costs beyond the value: its braces, the key, the colon and the space. */
  private val RowBytes = 11L
  private def current[A](read: => A): A = try read catch { case error: DomainError if error.code == "projection" => throw DomainError("stale-claim", "indexing claim is no longer current") }
  def reader(fetch: MessageFetch): ProblemPassages.SourceMessages = new ProblemPassages.SourceMessages {
    private var sized = Vector.empty[SizedMessage]
    def count: Int = StagedMessages.this.count
    private def at(position: Int): Option[SizedMessage] = sized.headOption.map(position - _.position).filter(index => index >= 0 && index < sized.size).map(sized)
    private def large(message: SizedMessage): Boolean = message.cost - RowBytes > SnapshotAdmission.largeBodyBytes
    private def decoded(view: ReadView, messages: Vector[SizedMessage]): Vector[Message] =
      current(Content.values(view, held, messages)).map(value => ProblemPassages.SourceMessages.checked(Content.message(value)))
    /** The messages from `first` on that one fetch holds: up to the run's bytes, and no large one. */
    private def run(view: ReadView, first: SizedMessage): Vector[Message] = {
      val from = sized.drop(first.position - sized.head.position)
      var (end, bytes) = (1, first.cost - RowBytes)
      while (end < from.size && !large(from(end)) && bytes + from(end).cost - RowBytes <= StoredMessages.runBytes) { bytes += from(end).cost - RowBytes; end += 1 }
      decoded(view, from.take(end))
    }
    def read(from: Int): Vector[Message] = {
      Check(from >= 0 && from < count, "internal", "stored message read outside the revision")
      // A large message waits for its admission with no unit open, and is read in a unit of its own once admitted.
      def admitted(message: SizedMessage): Vector[Message] = fetch.large(reading(view => decoded(view, Vector(message))))
      at(from) match {
        case Some(message) => if (large(message)) admitted(message) else reading(view => run(view, message))
        case None => reading { view =>
          sized = current(Content.sizes(view, held, from, math.min(count.toLong, from.toLong + StoredMessages.sizeBatch).toInt))
          sized.foreach { message =>
            val size = message.cost - RowBytes
            Check(BigInt(size) * IndexingBudget.messageDecodeFactor <= BigInt(fetch.budgetBytes), IndexingBudget.exceededCode,
              s"message ${message.position} of $size stored bytes would take ${BigInt(size) * IndexingBudget.messageDecodeFactor} bytes to decode, above the budget of ${fetch.budgetBytes}")
          }
          Option.unless(large(sized.head))(run(view, sized.head))
        }.getOrElse(admitted(sized.head))
      }
    }
  }
}
