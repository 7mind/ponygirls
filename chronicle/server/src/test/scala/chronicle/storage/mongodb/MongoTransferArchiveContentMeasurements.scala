package chronicle.storage.mongodb

import chronicle.{Fixtures, IndexProfileCatalog, MessageChain, ReadBudget, UploadFixtures, Wire}
import chronicle.api.{Message, RawFile}
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import java.nio.charset.StandardCharsets.UTF_8
import java.security.MessageDigest
import java.util.UUID

/** Owned measurement, separate from the timed suite. The input is generated, not a copy of production data. */
private[mongodb] object MongoTransferArchiveContentMeasurements {
  import MongoTransferArchiveContentCases.*
  private val legacyMessages = 38403
  private val legacyBytes = 146057486L
  private val text = "rendered archive evidence " * 96
  private def line(number: Int): Message = Message(s"m$number", None, "user",
    if (number == legacyMessages - 1) "e" * 544844 else text, None, number)
  private val content = ContentLimits.production
  private def chunk(offset: Long, length: Int): Array[Byte] = {
    // Valid JSONL, including the unterminated record of a whole legacy file; the final bytes are not zeros.
    val out = Array.tabulate[Byte](length)(i => "{}\n"(((i.toLong + offset) % 3).toInt).toByte)
    if (offset + length == legacyBytes && legacyBytes % 3 == 1) out(length - 1) = '\n'.toByte
    out
  }
  private def timed[A](name: String)(run: => A): A = {
    val started = System.nanoTime()
    val heap = Runtime.getRuntime
    val before = heap.totalMemory() - heap.freeMemory()
    val done = new java.util.concurrent.atomic.AtomicBoolean(false)
    val peak = new java.util.concurrent.atomic.AtomicLong(before)
    val sampler = new Thread(() => {
      while (!done.get()) {
        peak.accumulateAndGet(heap.totalMemory() - heap.freeMemory(), java.lang.Math.max)
        Thread.sleep(10)
      }
    }, "archive-heap-sampler")
    sampler.setDaemon(true)
    sampler.start()
    try run finally {
      done.set(true)
      sampler.join()
      println(s"$name elapsed-ms=${(System.nanoTime() - started) / 1000000L} heap-before=$before heap-sampled-peak=${peak.get()} heap-after=${heap.totalMemory() - heap.freeMemory()}")
    }
  }
  private def legacy(): Unit = MongoFixture { fixture =>
    val config = Fixtures.config()
    val storage = fixture.storage(config)
    storage.start(chronicle.ArchiveDeclaration.of(config, IndexProfileCatalog.current(config)), _ => ())
    val base = Fixtures.snapshot()
    val session = UUID.randomUUID()
    val id = RevisionId(session, base.expectedRevision + 1)
    val physical = ContentEpoch(session, id.revision)
    val binding = UUID.randomUUID()
    val key = chronicle.Uploads.sourceKey(base.source)
    val sizes = (0L until legacyBytes by BlockBytes.toLong).iterator.map(offset => offset -> math.min(BlockBytes.toLong, legacyBytes - offset).toInt)
    val hash = MessageDigest.getInstance("SHA-256")
    var documents = 0L
    var keys = 0L
    var nativeBytes = 0L
    var largest = 0L
    def written(rows: Vector[Written]): Unit = {
      documents += rows.size
      keys += rows.iterator.map(_.collection.entries.toLong).sum
      nativeBytes += rows.iterator.map(_.bytes).sum
      largest = math.max(largest, rows.iterator.map(_.bytes).max)
      storage.writing(Ingest.insert(_, rows, content))
    }
    timed("legacy write") {
      (0 until legacyMessages).iterator.flatMap(pos => UploadCommit.storedMessage(physical, pos, line(pos), content)).grouped(256).foreach(rows => written(rows.toVector))
      sizes.foreach { (offset, length) =>
        val raw = chunk(offset, length)
        hash.update(raw)
        written(MongoFilePlacement.Native.writes(physical, 0, offset, raw, content.rawBytes).toVector)
      }
      val sha = Digest(hash.digest().toVector).hex
      val request = base.copy(digest = sha, messages = Nil, files = Nil)
      val source = StoredSource(session, "a", key, id.revision, false, request.source.producerSessionId, request.source.subagentId, None)
      val revision = StoredRevision(session, id.revision, binding, id.revision, legacyMessages, List(StoredFile("measured.jsonl", sha, legacyBytes)),
        MessageChain.extend(MessageChain.initial, (0 until legacyMessages).iterator.map(line)).toVector, false, None,
        Revisions.described(request), Revisions.envelope(request))
      val sourceBytes = ContentRows.size(Sources.document(source))
      val revisionBytes = ContentRows.size(Revisions.document(revision))
      documents += 2
      keys += Sources.collection.entries + Revisions.collection.entries
      nativeBytes += sourceBytes + revisionBytes
      largest = math.max(largest, math.max(sourceBytes, revisionBytes))
      storage.writing { unit =>
        Sources.insert(unit, source)
        Revisions.insert(unit, revision)
      }
    }
    println(s"native-product documents=$documents keys=$keys bson-bytes=$nativeBytes largest-document=$largest")
    val at = witness(storage, fixture.db.name)
    val plan = timed("legacy census")(prepare(storage, at))
    val work = plan.prepared.examined
    println(s"legacy census messages=$legacyMessages file-bytes=$legacyBytes $work")
    val origin = ArchiveOrigin.Legacy(id)
    def cursor(position: Int): Option[Cursor] = Some(Cursor(Kind.Message, at.snapshot,
      CursorPosition.Keyset(Key(Kind.Message, Vector(Part.Archive(origin), Part.Num(position))))))
    val (late, inspected) = timed("legacy late message") {
      storage.reading(plan.pageMeasured(_, at, Kind.Message, cursor(legacyMessages - 5), Bounds.Production))
    }
    require(late.records.size == 4 && late.records.last.asInstanceOf[Record.Message].id == line(legacyMessages - 1).id)
    println(s"legacy late message work=$inspected")
    val (eof, eofWork) = timed("legacy EOF") {
      storage.reading(plan.pageMeasured(_, at, Kind.Message, cursor(legacyMessages - 1), Bounds.Production))
    }
    require(eof.records.isEmpty && eof.next.isEmpty)
    println(s"legacy EOF work=$eofWork")
    val offset = legacyBytes - 4096
    val (bytes, rawWork) = timed("legacy late raw window")(storage.reading(plan.fileWindowMeasured(_, at, FileId(origin, 0), offset, 4096)))
    require(bytes == chunk(offset, 4096).toVector)
    println(s"legacy late raw work=$rawWork")
    println("Production comparison: 24454 sources, 117325 revisions, 50734 epochs, 2744797 epoch messages, 2946195 epoch record rows, 110084 epoch raw rows, 12498223 legacy messages. This is one legacy revision, not end-to-end throughput.")
  }

  private def edge(): Unit = MongoFixture { fixture =>
    val config = Fixtures.config()
    val storage = fixture.storage(config)
    storage.start(chronicle.ArchiveDeclaration.of(config, IndexProfileCatalog.current(config)), _ => ())
    val limits = MongoTransferArchiveNative.production
    val begin = """{"id":"bound","padding":""""
    val end = "\"}"
    val line = begin + "r" * (limits.lineBytes - begin.length - end.length - 1) + end
    val empty = Message("m", None, "user", "display", Some(""), 0)
    val frame = ReadBudget.bytes(io.circe.Json.obj("value" -> Wire.encode(Message.codecJson, empty))).toInt
    val message = empty.copy(timestamp = Some("s" * (limits.valueBytes - frame)))
    val request = UploadFixtures.request(UploadFixtures.source(), 0, UploadFixtures.Content(List(line), List(message)))
    val receipt = timed("edge product write")(storage.ingest("a", request))
    val uuid = UUID.randomUUID()
    setBase(storage, receipt, Some(uuid))
    val origin = ArchiveOrigin.Epoch(uuid)
    val at = witness(storage, fixture.db.name)
    val archive = timed("edge epoch census")(prepare(storage, at))
    println(s"edge epoch census line-bytes=${request.files.head.content.length} value-charge=${limits.valueBytes} ${archive.prepared.examined}")
    val (record, keyWork) = timed("edge record-key seek") {
      storage.reading(archive.pageMeasured(_, at, Kind.RecordKey, None, Bounds.Production))
    }
    require(record.records == Vector(Record.RecordKey(origin, 0, Digest.parse(Wire.hash("bound")))))
    println(s"edge record-key seek work=$keyWork")
    val canonical = canonicalJson(Wire.encode(Message.codecJson, message))
    val key = Key(Kind.Message, Vector(Part.Archive(origin), Part.Num(0)))
    val offset = (canonical.size.toLong - 1) / BlockBytes * BlockBytes
    val parent: Record.Message = Record.Message(origin, 0, message.id, Value.Blocked(ValueForm.SemanticJson, ValueRef(canonical.size.toLong, Digest.hash(canonical))))
    val charged = MongoTransferArchiveAdmission.message(parent, canonical, ContentEpoch(receipt.sessionId, receipt.revision), content, UnitBounds.production)
    println(s"edge message canonical-bytes=${canonical.size} promoted-cost=${charged.cost}")
    val block = timed("edge final semantic block") {
      storage.reading(archive.valueBlock(_, at, key, ValueField.Message, offset))
    }
    require(block.bytes == canonical.drop(offset.toInt))
  }
  /** One revision's whole manifest read by pages of `records`, each page charged what the product charges it. */
  private def pagedTotals(storage: MongoStorage, archive: MongoTransferArchiveContent, at: ExportWitness.Target, kind: Kind, records: Int, seconds: Long): String = {
    val bounds = Bounds(records, Bounds.Production.bytes)
    val deadline = System.nanoTime() + seconds * 1000000000L
    val started = System.nanoTime()
    var after = Option.empty[Cursor]
    var pages = 0L
    var charged = 0L
    var rows = 0L
    var found = 0L
    var more = true
    while (more && System.nanoTime() < deadline) {
      val (page, work) = storage.reading(archive.pageMeasured(_, at, kind, after, bounds))
      pages += 1
      charged += work.bsonBytes
      rows += work.rows
      found += page.records.size
      after = page.next
      more = after.nonEmpty
    }
    s"$kind page-records=$records pages=$pages records=$found charged-bson-bytes=$charged rows=$rows elapsed-ms=${(System.nanoTime() - started) / 1000000L} " +
      s"complete=${!more}"
  }
  private def manifest(label: String, storage: MongoStorage, database: String, id: RevisionId, count: Int, hash: String, path: Int => String, expectedDocument: Long): Unit = {
    val at = witness(storage, database)
    val archive = prepare(storage, at)
    val bounds = Bounds(1, Bounds.Production.bytes)
    def prior(ordinal: Int) = Some(Cursor(Kind.RevisionFile, at.snapshot, CursorPosition.Keyset(Key(Kind.RevisionFile, Vector(Part.Id(id.session), Part.Num(id.revision), Part.Num(ordinal))))))
    val (early, earlyWork) = timed(s"$label early revision-file page")(storage.reading(archive.pageMeasured(_, at, Kind.RevisionFile, None, bounds)))
    val (late, lateWork) = timed(s"$label late revision-file page")(storage.reading(archive.pageMeasured(_, at, Kind.RevisionFile, prior(count - 2), bounds)))
    require(early.records.head == Record.RevisionFile(id, 0, FileId(ArchiveOrigin.Legacy(id), 0), path(0), ValueRef(0, Digest.parse(hash))))
    require(late.records == Vector(Record.RevisionFile(id, count - 1, FileId(ArchiveOrigin.Legacy(id), count - 1), path(count - 1), ValueRef(0, Digest.parse(hash)))))
    val (eof, end) = storage.reading(archive.pageMeasured(_, at, Kind.RevisionFile, late.next, bounds))
    require(eof == Page(Vector.empty, None))
    println(s"$label manifest entries=$count stored-document-bytes=$expectedDocument early=$earlyWork late=$lateWork eof=$end")
    println(s"$label totals ${pagedTotals(storage, archive, at, Kind.RevisionFile, Bounds.Production.records, 600)}")
    println(s"$label totals ${pagedTotals(storage, archive, at, Kind.RevisionFile, 1, 240)}")
    println(s"$label totals ${pagedTotals(storage, archive, at, Kind.File, Bounds.Production.records, 240)}")
  }
  private def lateFile(): Unit = MongoFixture { fixture =>
    val count = 128
    val config = Fixtures.config().copy(maxFiles = count)
    val storage = fixture.storage(config)
    storage.start(chronicle.ArchiveDeclaration.of(config, IndexProfileCatalog.current(config)), _ => ())
    val hash = Wire.hash("")
    val dir = "directory/" + "x" * 96
    val files = (0 until count).map(i => RawFile(f"$dir/$i%03d.jsonl", hash, "")).toList
    val made = storage.ingest("a", Fixtures.snapshot().copy(digest = hash, messages = Nil, files = files))
    val id = RevisionId(made.sessionId, made.revision)
    val stored = fixture.db.rows(Revisions.collection.name).map(row => new org.bson.RawBsonDocument(row, new org.bson.codecs.BsonDocumentCodec()).getByteBuffer.remaining().toLong).head
    manifest("128-file", storage, fixture.db.name, id, count, hash, i => f"$dir/$i%03d.jsonl", stored)
  }
  private val hash0 = Wire.hash("")
  private val dir0 = "directory/" + "x" * 96
  private def path0(i: Int) = f"$dir0/$i%06d.jsonl"
  /** A source and a revision of empty files, written directly: only the revision's own document varies with the count. */
  private def written(storage: MongoStorage, count: Int): (RevisionId, Long) = {
    val base = Fixtures.snapshot()
    val session = UUID.randomUUID()
    val id = RevisionId(session, base.expectedRevision + 1)
    val request = base.copy(digest = hash0, messages = Nil, files = Nil)
    val revision = StoredRevision(session, id.revision, UUID.randomUUID(), id.revision, 0,
      (0 until count).map(i => StoredFile(path0(i), hash0, 0L)).toList, MessageChain.initial.toVector, false, None,
      Revisions.described(request), Revisions.envelope(request))
    val source = StoredSource(session, "a", chronicle.Uploads.sourceKey(request.source), id.revision, false, request.source.producerSessionId, request.source.subagentId, None)
    storage.writing { unit =>
      Sources.insert(unit, source)
      Revisions.insert(unit, revision)
    }
    id -> ContentRows.size(Revisions.document(revision)).toLong
  }
  private def sizeOf(count: Int): Long = {
    val request = Fixtures.snapshot().copy(digest = hash0, messages = Nil, files = Nil)
    ContentRows.size(Revisions.document(StoredRevision(UUID.randomUUID(), 1, UUID.randomUUID(), 1, 0,
      (0 until count).map(i => StoredFile(path0(i), hash0, 0L)).toList, MessageChain.initial.toVector, false, None,
      Revisions.described(request), Revisions.envelope(request)))).toLong
  }
  /** The largest manifest that admission lets in: a revision document of at most the limits' value bytes. The pages are
    * read by `files` itself, as the archive's pages call it; the census is not run here (see `census`). */
  private def largestManifest(): Unit = MongoFixture { fixture =>
    val config = Fixtures.config()
    val storage = fixture.storage(config)
    storage.start(chronicle.ArchiveDeclaration.of(config, IndexProfileCatalog.current(config)), _ => ())
    val bound = math.min(MongoTransferArchiveNative.production.valueBytes, ponygirls.mongodb.MongoStore.DocumentBytes).toLong
    val per = sizeOf(2000) - sizeOf(1999)
    var count = ((bound - sizeOf(0)) / per).toInt + 2
    while (sizeOf(count) > bound) count -= 1
    require(sizeOf(count + 1) > bound)
    val (id, document) = written(storage, count)
    val stored = fixture.db.rows(Revisions.collection.name).map(row => new org.bson.RawBsonDocument(row, new org.bson.codecs.BsonDocumentCodec()).getByteBuffer.remaining().toLong).head
    require(stored == document)
    println(s"largest manifest: admission bound=$bound entries=$count document-bytes=$stored (one more entry would be ${sizeOf(count + 1)})")
    def page(start: Int, records: Int): Long = {
      val meter = new MongoTransferArchiveNative.Meter(Key(Kind.RevisionFile, Vector(Part.Id(id.session), Part.Num(id.revision))), MongoTransferArchiveNative.production)
      val got = storage.reading(MongoTransferArchiveNative.files(_, id, start, records, Some(count), None, meter))
      require(got.size == records && got.head.path == path0(start))
      meter.nativeBytes
    }
    val early = timed("largest early page")(page(0, 1))
    val late = timed("largest late page")(page(count - 1, 1))
    println(s"largest early charged=$early late charged=$late")
    for (records <- Seq(Bounds.Production.records, 1)) {
      val deadline = System.nanoTime() + 240L * 1000000000L
      val started = System.nanoTime()
      var next = 0
      var pages = 0L
      var charged = 0L
      while (next < count && System.nanoTime() < deadline) {
        val take = math.min(records, count - next)
        charged += page(next, take)
        next += take
        pages += 1
      }
      println(s"largest whole revision page-records=$records pages=$pages files-read=$next of $count charged-bson-bytes=$charged elapsed-ms=${(System.nanoTime() - started) / 1000000L} complete=${next == count}")
    }
  }
  /** The census of a revision reads the revision's document once for each file it holds. */
  private def census(): Unit = for (count <- Seq(128, 512, 2048)) MongoFixture { fixture =>
    val config = Fixtures.config()
    val storage = fixture.storage(config)
    storage.start(chronicle.ArchiveDeclaration.of(config, IndexProfileCatalog.current(config)), _ => ())
    val (_, document) = written(storage, count)
    val at = witness(storage, fixture.db.name)
    val plan = timed(s"census of $count files")(prepare(storage, at))
    println(s"census entries=$count document-bytes=$document ${plan.prepared.examined}")
  }
  /** With no argument every measurement runs; otherwise only those named: legacy, edge, lateFile, largestManifest, census. */
  def main(args: Array[String]): Unit = {
    def wanted(name: String) = args.isEmpty || args.contains(name)
    if (wanted("legacy")) legacy()
    if (wanted("edge")) edge()
    if (wanted("lateFile")) lateFile()
    if (wanted("largestManifest")) largestManifest()
    if (wanted("census")) census()
  }
}
