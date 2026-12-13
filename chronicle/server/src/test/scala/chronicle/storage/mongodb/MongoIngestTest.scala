package chronicle.storage.mongodb

import chronicle.*
import chronicle.api.*
import io.circe.Json
import java.nio.charset.StandardCharsets.{ISO_8859_1, UTF_8}
import java.util.UUID
import com.mongodb.client.MongoClients
import org.bson.{BsonDocument, BsonInt32}
import ponygirls.mongodb.{MongoStore, WriteUnit}
import scala.jdk.CollectionConverters.*
import scala.concurrent.duration.*

/** A case's place around the units that the storage makes for the case's own calls (`UnitSeam`): their names, in
  * their order, and what the case does before one of them, on the caller's thread and outside every unit, or inside
  * one, once its work has run and before it commits. What the case does there makes units of its own, which are
  * neither counted nor stood around. A unit is named by its name and by how many of that name the storage made
  * before it since the last [[reset]]. */
private[mongodb] final class CaseSeam extends UnitSeam {
  private var asked = Vector.empty[String]
  private var busy = false
  private var before: PartialFunction[(String, Int), Unit] = PartialFunction.empty
  private var inside: PartialFunction[(String, Int), Unit] = PartialFunction.empty
  def units: Vector[String] = synchronized(asked)
  def reset(): Unit = synchronized { asked = Vector.empty; before = PartialFunction.empty; inside = PartialFunction.empty }
  /** From now on, and until the next of these: `work` runs before the units it is defined at. */
  def outside(work: PartialFunction[(String, Int), Unit]): Unit = synchronized { asked = Vector.empty; before = work; inside = PartialFunction.empty }
  /** From now on, and until the next of these: `work` runs inside the units it is defined at, before their commit. */
  def within(work: PartialFunction[(String, Int), Unit]): Unit = synchronized { asked = Vector.empty; before = PartialFunction.empty; inside = work }
  private def meanwhile(work: => Unit): Unit = { synchronized { busy = true }; try work finally synchronized { busy = false } }
  def unit[A](name: String, work: WriteUnit => A): WriteUnit => A = {
    val place = synchronized(if (busy) None else { val at = (name, asked.count(_ == name)); asked :+= name; Some((at, before, inside)) })
    place.fold(work) { (at, outside, within) =>
      if (outside.isDefinedAt(at)) meanwhile(outside(at))
      if (within.isDefinedAt(at)) unit => { val result = work(unit); meanwhile(within(at)); result } else work
    }
  }
  def left(name: String): Unit = ()
  def part(part: StagedPart): Unit = ()
}
/** What a case throws where an attempt of an ingest is to end as a process ends: between two of its units. */
private[mongodb] final class Abandoned extends RuntimeException("the case ends the attempt here")

/** What a case of the MongoDB storage's content arranges and reads beside the ports: requests whose raw file is a
  * header and a record for each message, storages under bounds and seams of the case's own, and the documents of
  * content as the server holds them. */
private[mongodb] trait MongoContentFixtures { self: munit.FunSuite =>
  protected val config: Config = Fixtures.config()
  protected def declared(of: Config = config): ArchiveDeclaration = ArchiveDeclaration.of(of, IndexProfileCatalog.current(of))
  /** A storage over a store of its own on the fixture's database, as a process has one, started. */
  protected def started(fixture: MongoFixture, limits: Limits = Limits.production, seam: UnitSeam = UnitSeam.none, of: Config = config): MongoStorage = {
    val storage = fixture.storage(fixture.store(), of, limits, seam)
    storage.start(declared(of), _ => ())
    storage
  }
  /** A storage over a second store on a database that a start has prepared, as a process beside the first has one. */
  protected def beside(fixture: MongoFixture, limits: Limits = Limits.production, seam: UnitSeam = UnitSeam.none): MongoStorage = fixture.storage(fixture.store(), config, limits, seam)
  /** Bounds under which a text of some tens of bytes is several pieces, a raw file of some hundreds several strides,
    * and a request of some tens of messages several units. A unit that names a revision holds five documents and
    * eleven index entries, and six and sixteen where it ends one job superseded. */
  protected val small: Limits = Limits.production.copy(unit = UnitBounds(documents = 12, indexEntries = 30), content = ContentLimits.production.copy(pieceBytes = 16, foldBytes = 8, rawBytes = 64))

  protected def identity(): SourceIdentity = SourceIdentity(UUID.randomUUID().toString, "native", SourceFormat.Pi, "session", None)
  protected val header = """{"type":"session","id":"s","version":3}"""
  protected def line(id: String, text: String): String = Json.obj("type" -> Json.fromString("message"), "id" -> Json.fromString(id), "text" -> Json.fromString(text)).noSpaces
  protected def file(path: String, lines: List[String], ended: Boolean = true): RawFile = { val raw = lines.mkString("\n") + (if (ended && lines.nonEmpty) "\n" else ""); RawFile(path, Wire.hash(raw), raw) }
  /** The revision after `expected` of the source `source`: the messages `(id, text)` in their order, and one raw file
    * of the header and a record for each. */
  protected def revision(source: SourceIdentity, expected: Int, messages: List[(String, String)]): IngestRequest = {
    val raw = file("session.jsonl", header :: messages.map((id, text) => line(id, text)))
    Fixtures.snapshot().copy(source = source, expectedRevision = expected, digest = raw.sha256, files = List(raw),
      messages = messages.zipWithIndex.map { case ((id, text), index) => Message(id, None, if (index % 2 == 0) "user" else "assistant", text, None, index + 1) })
  }
  /** The same request under another request id, as the revision after `expected`. */
  protected def again(request: IngestRequest, expected: Int): IngestRequest = request.copy(requestId = UUID.randomUUID(), expectedRevision = expected)
  protected def numbered(count: Int, from: Int = 0): List[(String, String)] = (from until from + count).map(index => s"m$index" -> s"the text of message $index").toList
  protected def sourceKey(request: IngestRequest): String = Wire.hash(Wire.canonical(Wire.encode(SourceIdentity.codecJson, request.source)))

  protected def code(body: => Any): (String, String) = { val refused = intercept[DomainError](body); (refused.code, refused.detail) }
  /** The failure of the store that `body` ends with. */
  protected def raised(body: => Any): Throwable = try { body; fail("the store did not fail") } catch { case error: Throwable if StorageFailure.classOf(error).nonEmpty => error }
  /** The class of a failure of the store, as every caller of the ports takes it (`StorageFailure.classOf`), and its
    * code: the state the storage classified it with, or the code of a class of the stores' common vocabulary. */
  protected def failure(body: => Any): (Option[StorageFailureClass], Option[String]) = raised(body) match { case error => (StorageFailure.classOf(error), StorageFailure.state(error).orElse(StorageFailure.code(error))) }

  /** A statement on the storage's collections as the server's profiler kept it: its collection and its operation in
    * the server's word for it, the bytes that the server answered it with, and the time bound that it travelled
    * with, in milliseconds (of a later batch of an answer, its first statement's). */
  protected final case class Sent(named: String, bytes: Long, bound: Option[Long])
  /** The statements that the server ran on the storage's collections while `work` ran, in the order in which it took
    * them: the database's profiler, read by a client of the case's own. */
  protected def sent(fixture: MongoFixture)(work: => Unit): Vector[Sent] = {
    val client = MongoClients.create(fixture.db.server.uri)
    try {
      val database = client.getDatabase(fixture.db.name)
      def level(value: Int): Unit = { database.runCommand(new BsonDocument("profile", new BsonInt32(value))); () }
      def bound(of: BsonDocument): Option[Long] = Option(of.get("maxTimeMS")).map(_.asNumber.longValue)
      database.getCollection("system.profile").drop()
      level(2)
      try work finally level(0)
      database.getCollection("system.profile", classOf[BsonDocument]).find().sort(new BsonDocument("$natural", new BsonInt32(1))).asScala.toVector.flatMap { kept =>
        val collection = kept.getString("ns").getValue.stripPrefix(fixture.db.name + ".")
        val command = kept.getDocument("command", new BsonDocument())
        val operation = kept.getString("op").getValue match { case "command" => command.getFirstKey; case other => other }
        Option.when(StatementLog.archiveCollection(collection))(Sent(s"$collection $operation", Option(kept.get("responseLength")).fold(0L)(_.asNumber.longValue),
          bound(command).orElse(Option(kept.get("originatingCommand")).flatMap(first => bound(first.asDocument)))))
      }
    } finally client.close()
  }
  /** `work` on a thread of its own, awaited: what a case does beside a unit that its own thread holds open. */
  protected def elsewhere(work: => Unit): Unit = {
    var failed = Option.empty[Throwable]
    val thread = new Thread(() => try work catch { case error: Throwable => failed = Some(error) })
    thread.start(); thread.join()
    failed.foreach(error => throw error)
  }

  protected val contentCollections: Vector[Collection] = Vector(Heads.collection, Pieces.collection, RawStrides.collection)
  protected def keys(fixture: MongoFixture, collection: Collection): Vector[String] = fixture.db.rows(collection.name).map(_.getString("_id").getValue)
  /** The documents of content as the server holds them now, each under its collection's name and its key. */
  protected def content(fixture: MongoFixture): Map[(String, String), BsonDocument] =
    contentCollections.flatMap(collection => fixture.db.rows(collection.name).map(document => (collection.name, document.getString("_id").getValue) -> document)).toMap
  /** Every document of the storage's collections of content, jobs included, as the server holds them now. */
  protected def everything(fixture: MongoFixture): Map[String, Vector[BsonDocument]] = (ContentPorts.collections :+ JobDocs.collection).map(collection => collection.name -> fixture.db.rows(collection.name)).toMap
  /** How many writing units the store has committed. */
  protected def units(storage: MongoStorage): Long = storage.reading(_.head)
  protected def head(storage: MongoStorage, id: UUID, reader: String = "a"): IngestRequest = MongoContentHooks.headSnapshot(storage, reader, id)
  protected def sourceOf(storage: MongoStorage, id: UUID): StoredSource = storage.reading(Sources.get(_, id)).getOrElse(fail(s"no source $id"))
  protected def revisionOf(storage: MongoStorage, id: UUID, number: Int): StoredRevision = storage.reading(Content.revision(_, id, number)).getOrElse(fail(s"no revision $number of $id"))
  /** The revision `number` of a source as the request that it was, whatever the head is. */
  protected def stored(storage: MongoStorage, id: UUID, number: Int): IngestRequest = storage.reading(unit => MongoContentHooks.snapshot(unit, Content.revision(unit, id, number).getOrElse(fail(s"no revision $number of $id"))))
  protected def jobOf(storage: MongoStorage, id: UUID): StoredJob = storage.reading(JobDocs.get(_, id)).getOrElse(fail(s"no job $id"))
  protected def owner(storage: MongoStorage, request: IngestRequest, of: String = "a"): Option[IngestOwner] = storage.reading(Ingests.get(_, of, sourceKey(request)))
  /** What the documents of exactly these revisions of one source are: the heads, the pieces and the strides that a
    * cut of each writes, the first for no head and each later one for the one before it. */
  protected def cut(id: UUID, limits: Limits, requests: List[IngestRequest]): Set[(String, String)] = {
    var known = Option.empty[HeadLayout]
    requests.zipWithIndex.flatMap { (request, index) =>
      val made = Cut.revision(id, index + 1, known, SnapshotProjection(request), limits.content)
      known = Some(HeadLayout(made.revision.extent, made.revision.files, made.revision.chain, made.revision.extendable, made.revision.last))
      made.content().map(written => (written.collection.name, written.document.getString("_id").getValue))
    }.toSet
  }
}

/** `ingest` on the MongoDB storage (`Ingest`, `IngestAttempt`, `Cut`): what a first revision writes, what an append
  * writes and what begins an epoch, the refusals and the replay, the jobs of a head switch, the decision of a unit
  * that may write, what a second process's writer leaves, the store's bound of a document; and an ingest larger than
  * a unit, with the ownership of the content that no revision holds. What every store has of an ingest is
  * ArchiveContract's, whose MongoDB leg runs the cases this storage has the parts for. */
final class MongoIngestTest extends munit.FunSuite with MongoContentFixtures {
  override val munitTimeout: Duration = 3.minutes

  test("a source's first revision is one unit: the revision, the source with its head, the receipt and the job, Queued and of the owner's target; the heads of its messages, the pieces of their texts and the strides of its raw file; and no ownership of unnamed content") { MongoFixture { fixture =>
    val storage = started(fixture)
    val before = units(storage)
    val plain = revision(identity(), 0, List("u1" -> "First QUESTION Σ", "a1" -> "an answer\twith a tab", "e1" -> ""))
    val request = plain.copy(messages = plain.messages.zip(List(Some("2026-03-01T10:00:00.5Z"), Some("no time"), Some("2026-03-01T09:00:00Z"))).map((message, time) => message.copy(timestamp = time)))
    val log = new StatementLog(fixture)
    var receipt = Option.empty[IngestReceipt]
    val statements = try log.during { receipt = Some(storage.ingest("a", request)) } finally log.close()
    val id = receipt.get.sessionId
    assertEquals((receipt.get.requestId, receipt.get.revision, units(storage)), (request.requestId, 1, before + 1))
    assertEquals(sourceOf(storage, id), StoredSource(id, "a", sourceKey(request), 1, tombstone = false, "session", None, None))
    // The revision: its epoch, its counts, its file, its chain, its latest time, and the envelope without messages and files.
    val made = revisionOf(storage, id, 1)
    val raw = request.files.head
    assertEquals(made, StoredRevision(id, 1, made.binding, 1, 3, List(StoredFile(raw.path, raw.sha256, raw.content.getBytes(UTF_8).length.toLong)), MessageChain.extend(MessageChain.initial, request.messages).toVector,
      extendable = true, Some("2026-03-01T10:00:00.500Z"), ReadBudget.bytes(Json.obj("metadata" -> Wire.encode(Metadata.codecJson, request.metadata), "source" -> Wire.encode(SourceIdentity.codecJson, request.source),
        "completion" -> Json.fromString("Quiescent"), "redacted" -> Json.False)), EpochWriter.envelope(request)))
    assertEquals(made.request, request.copy(messages = Nil, files = Nil))
    assertEquals(keys(fixture, Revisions.collection), Vector(s"$id/0000000001"))
    // The content: a head for each message, a piece for each text that is not empty, the raw file as one stride.
    val epoch = ContentEpoch(id, 1)
    assertEquals(fixture.db.rows("ch_messages").map(Heads.head), request.messages.zipWithIndex.map { (message, position) =>
      StoredHead(position, message.id, message.role, Wire.encode(Message.codecJson, message.copy(text = "")).noSpaces, ReadBudget.bytes(Json.obj("value" -> Wire.encode(Message.codecJson, message))),
        message.text.getBytes(UTF_8).length.toLong, 65536, ReadBudget.bytes(Json.fromString(message.id)).toInt, ReadBudget.bytes(Json.fromString(message.role)).toInt)
    }.toVector)
    assertEquals(keys(fixture, Heads.collection), (0 to 2).map(position => Heads.key(epoch, position)).toVector)
    assertEquals(fixture.db.rows("ch_message_pieces").map(document => document.getString("_id").getValue -> Pieces.piece(document)), request.messages.take(2).zipWithIndex.map { (message, position) =>
      Pieces.key(epoch, position, 0) -> StoredPiece(position, 0, new String(message.text.getBytes(UTF_8), ISO_8859_1), TextFold.fold(message.text), ReadBudget.bytes(Json.fromString(message.id)).toInt)
    }.toVector)
    assertEquals(fixture.db.rows("ch_raw").map(RawStrides.stride).map(stride => (stride.file, stride.at, new String(stride.bytes, UTF_8))), Vector((0, 0L, raw.content)))
    // The job: Queued, of the owner's target, waiting since the unit's time as fresh work.
    val profile = declared().profiles.preferred.profile
    val job = jobOf(storage, receipt.get.jobId)
    assertEquals(job, StoredJob(receipt.get.jobId, id, "a", 1, profile, JobState.Queued, 0L, job.run, 0, None, None, None, 0, None, 0L, 0L, job.waitingSince, Some(false), 0, 0L))
    assert(job.waitingSince.exists(since => !since.isAfter(storage.reading(_.now))), job.toString)
    assertEquals(fixture.db.rows("ch_jobs").size, 1)
    assertEquals(storage.reading(Receipts.get(_, id, request.requestId)), Some(StoredReceipt(Wire.hash(Wire.canonical(Wire.encode(IngestRequest.codecJson, request))), receipt.get)))
    assertEquals(fixture.db.rows("ch_receipts").size, 1)
    assertEquals(head(storage, id), request)
    // Nothing of the ingest says that content is unnamed: the ownership is read, in the unit that writes, and never written.
    assertEquals(fixture.db.rows("ch_ingests"), Vector.empty)
    val decision = Vector("ch_users query", "ch_sources query", "ch_uploads query", "ch_targets query", "ch_ingests query")
    assertEquals(statements.map(_.named), decision ++ decision ++ Vector("ponygirls_indexing_preferences query", "ch_messages insert", "ch_message_pieces insert", "ch_raw insert", "ch_revisions insert", "ch_sources insert", "ch_jobs insert",
      "ch_receipts insert", "ponygirls_store findAndModify"), "a unit that reads, and the one unit that writes, which decides again")
    assert(!statements.exists(_.scanned), statements.mkString("\n"))
    // Neither epoch of AccessEpochs moves for new content.
    assertEquals((storage.security(), storage.indexing()), (0L, 0L))
  }}

  test("a revision that extends its head writes what it adds, into the head's epoch, and the head reads on as it did; an equal revision writes no content; a revision that does not extend its head begins an epoch and is written whole: other first messages, another path, several files, a file without a last line break") { MongoFixture { fixture =>
    val storage = started(fixture, small)
    val of = identity()
    val first = revision(of, 0, List("u1" -> "first question"))
    val id = storage.ingest("a", first).sessionId
    def held: Set[(String, String)] = content(fixture).keySet
    assertEquals(held, cut(id, small, List(first)))
    val added = List("a1" -> ("x" * 70), "u2" -> ("Σ" * 40), "a2" -> "Unicode Σ answer")
    val second = revision(of, 1, ("u1" -> "first question") :: added)
    assertEquals(storage.ingest("a", second).revision, 2)
    val (r1, r2) = (revisionOf(storage, id, 1), revisionOf(storage, id, 2))
    assertEquals((r1.base, r2.base, r1.messages, r2.messages, r2.extent.continues(r1.extent)), (1, 1, 1, 4, true))
    // What the second revision added: the heads and the pieces from position 1 on, and strides from the head's last byte on.
    val firstBytes = first.files.head.content.getBytes(UTF_8).length.toLong
    val fresh = held -- cut(id, small, List(first))
    assertEquals(fresh, cut(id, small, List(first, second)) -- cut(id, small, List(first)))
    assertEquals(fresh.filter(_._1 == "ch_messages").map(_._2), (1 to 3).map(position => Heads.key(r1.extent.epoch, position)).toSet)
    assertEquals(fresh.filter(_._1 == "ch_raw").map(_._2).min, RawStrides.key(r1.extent.epoch, 0, firstBytes))
    assertEquals(fixture.db.rows("ch_message_pieces").map(Pieces.piece).filter(_.position == 1).map(_.octets), Vector("x" * 16, "x" * 16, "x" * 16, "x" * 16, "x" * 6, "", "", "", ""),
      "seventy bytes of text are five steps of sixteen, and their fold nine slices of eight")
    assertEquals((head(storage, id), stored(storage, id, 1), MongoContentHooks.raw(storage, "a", id, 1).files), (second, first, first.files))
    // The same content as a third revision: the revision, and no document of content.
    val two = held
    val log = new StatementLog(fixture)
    val statements = try log.during(assertEquals(storage.ingest("a", again(second, 2)).revision, 3)) finally log.close()
    val decision = Vector("ch_users query", "ch_sources query", "ch_receipts query", "ch_uploads query", "ch_targets query")
    assertEquals(statements.map(_.named), (decision :+ "ch_revisions query") ++ decision ++ Vector("ch_ingests query", "ponygirls_indexing_preferences query", "ch_purged_sources query", "ch_jobs query", "ch_windows query", "ch_revisions insert", "ch_sources update", "ch_jobs update",
      "ch_jobs insert", "ch_receipts insert", "ponygirls_store findAndModify"),
      "the head's document is read once, without its envelope, and the one unit that writes reads the head's job and what it keeps for its windows, ends it and queues the next")
    assert(!statements.exists(_.scanned), statements.mkString("\n"))
    val r3 = revisionOf(storage, id, 3)
    assertEquals((r3.base, r3.messages, r3.files, r3.chain, held), (1, 4, r2.files, r2.chain, two))
    assertEquals(head(storage, id).copy(requestId = second.requestId, expectedRevision = 1), second)
    // Revisions that do not extend their head: each begins an epoch and is written whole.
    val changed = revision(of, 3, List("u1" -> "another first question", "a1" -> "short"))
    val renamed = changed.copy(requestId = UUID.randomUUID(), expectedRevision = 4, files = changed.files.map(_.copy(path = "renamed.jsonl")))
    val two1 = file("one.jsonl", List(header, line("u1", "another first question")))
    val two2 = file("sub/two.jsonl", List(line("a1", "short"), line("extra", "a record that is no message")), ended = false)
    val several = changed.copy(requestId = UUID.randomUUID(), expectedRevision = 5, files = List(two1, two2), digest = Wire.hash(two1.content + two2.content),
      messages = changed.messages.zip(List(1, 2)).map((message, record) => message.copy(recordIndex = record)))
    val open = file("session.jsonl", header :: changed.messages.map(message => line(message.id, message.text)), ended = false)
    val unended = changed.copy(requestId = UUID.randomUUID(), expectedRevision = 6, files = List(open), digest = open.sha256)
    val afterOpen = unended.copy(requestId = UUID.randomUUID(), expectedRevision = 7, files = changed.files, digest = changed.digest)
    List(changed, renamed, several, unended, afterOpen).foreach { request =>
      val before = held
      val receipt = storage.ingest("a", request)
      val made = revisionOf(storage, id, receipt.revision)
      val epoch = ContentEpoch(id, receipt.revision)
      assertEquals(made.base, receipt.revision, s"revision ${receipt.revision} begins an epoch")
      val wrote = held -- before
      assertEquals(wrote.filter(_._1 == "ch_messages").map(_._2), Set(Heads.key(epoch, 0), Heads.key(epoch, 1)), s"revision ${receipt.revision} is written whole")
      assertEquals(wrote.filter(_._1 == "ch_raw").map(_._2).filter(_.endsWith("/" + "0" * 19)), request.files.indices.map(index => RawStrides.key(epoch, index, 0L)).toSet, s"every file of revision ${receipt.revision} from its first byte")
      assertEquals(head(storage, id), request, s"revision ${receipt.revision}")
      assertEquals(made.extendable, request.files.size == 1 && request.files.head.content.endsWith("\n"), "only one file that ends with a line break can be extended")
    }
    assertEquals((1 to 8).map(number => revisionOf(storage, id, number).base), Vector(1, 1, 1, 4, 5, 6, 7, 8))
    assertEquals(revisionOf(storage, id, 6).files, List(StoredFile("one.jsonl", two1.sha256, two1.content.length.toLong), StoredFile("sub/two.jsonl", two2.sha256, two2.content.length.toLong)))
    // Every earlier revision is still read as it was stored.
    assertEquals(List(1, 2, 3, 4, 6).map(number => MongoContentHooks.raw(storage, "a", id, number).files), List(first.files, second.files, second.files, changed.files, several.files))
    assertEquals(List(1, 2, 4, 6, 7).map(number => stored(storage, id, number).messages), List(first.messages, second.messages, changed.messages, several.messages, unended.messages))
    assertEquals(fixture.db.rows("ch_ingests"), Vector.empty)
  }}

  test("an epoch of twelve appends is read in the order of its positions, the tenth message before the eleventh, and its raw in the order of its bytes; every revision of it reads the messages below its own count") { MongoFixture { fixture =>
    val storage = started(fixture, small)
    val of = identity()
    val all = (0 until 12).map(index => s"m$index" -> s"text of message $index").toList
    val requests = (1 to 12).map(count => revision(of, count - 1, all.take(count)))
    val ids = requests.map(request => storage.ingest("a", request).sessionId).toList.distinct
    assertEquals(ids.size, 1)
    val id = ids.head
    val last = revisionOf(storage, id, 12)
    assertEquals((last.base, last.messages), (1, 12))
    assertEquals(keys(fixture, Heads.collection), (0 until 12).map(position => Heads.key(last.extent.epoch, position)).toVector)
    assertEquals(head(storage, id), requests.last)
    (1 to 12).foreach(number => assertEquals(stored(storage, id, number), requests(number - 1), s"revision $number"))
    assertEquals(storage.reading(unit => Content.locate(unit, last.extent, "m10", None).map(_.position)), Some(10))
    val tenth = revisionOf(storage, id, 10).extent
    assertEquals(storage.reading(unit => Content.locate(unit, tenth, "m10", None)), None, "a message beyond a revision's count is no message of it")
  }}

  test("an ingest is refused as the port states it and then writes nothing: an owner that is no enabled user, a head that is not the expected revision, a request id bound to another payload, a target this deployment does not execute, a purged source, a source at its last revision; a repeat of a request answers its first receipt, whatever the head has become, in a unit that only reads") { MongoFixture { fixture =>
    def indexing(on: Boolean): Config = config.copy(indexingPolicy = config.indexingPolicy.copy(defaultEnabled = on))
    val storage = started(fixture, of = indexing(true))
    val request = revision(identity(), 0, List("u1" -> "first question"))
    val receipt = storage.ingest("a", request)
    val id = receipt.sessionId
    def unchanged(what: String)(refusal: => Any): Unit = { val before = (everything(fixture), units(storage)); refusal; assertEquals((everything(fixture), units(storage)), before, what) }
    unchanged("refusals") {
      assertEquals(code(storage.ingest("unknown-user", revision(identity(), 0, Nil))), ("unauthorized", "owner disabled"))
      assertEquals(code(storage.ingest("x" * 2000, revision(identity(), 0, Nil))), ("unauthorized", "owner disabled"))
      assertEquals(code(storage.ingest("a", revision(identity(), 1, Nil))), ("conflict", "expected revision mismatch; current=0"))
      assertEquals(code(storage.ingest("a", again(request, 0))), ("conflict", "expected revision mismatch; current=1"))
      assertEquals(code(storage.ingest("a", again(request, 2))), ("conflict", "expected revision mismatch; current=1"))
      assertEquals(code(storage.ingest("a", request.copy(metadata = request.metadata.copy(title = "changed replay")))), ("conflict", "request ID bound to different payload"))
      assertEquals(code(storage.ingest("a", request.copy(messages = Nil, files = Nil))), ("invalid", "snapshot limits"))
      // The same source key under another owner is another source.
      assertEquals(code(storage.ingest("b", again(request, 1))), ("conflict", "expected revision mismatch; current=0"))
    }
    // A repeat answers the first receipt: three statements of one unit that only reads.
    val log = new StatementLog(fixture)
    try assertEquals(log.during(assertEquals(storage.ingest("a", request), receipt)).map(_.named), Vector("ch_users query", "ch_sources query", "ch_receipts query")) finally log.close()
    val second = storage.ingest("a", again(request, 1))
    assertEquals((second.sessionId, second.revision), (id, 2)); assertNotEquals(second.jobId, receipt.jobId)
    unchanged("a repeat under a newer head")(assertEquals(storage.ingest("a", request), receipt))
    // A disabled owner; then a target that this deployment's catalog does not execute.
    storage.writing(Users.enable(_, "a", false))
    unchanged("a disabled owner")(assertEquals(code(storage.ingest("a", again(request, 2))), ("unauthorized", "owner disabled")))
    storage.writing(Users.enable(_, "a", true))
    val target = storage.reading(Targets.get(_, "a")).get
    storage.writing(Targets.put(_, "a", OwnerTarget("a-profile-of-another-deployment", 1L)))
    unchanged("an obsolete target") {
      assertEquals(code(storage.ingest("a", again(request, 2))), ("unavailable", "retained target profile is not executable by this deployment"))
      assertEquals(storage.ingest("a", request), receipt, "a repeat is answered before the target is asked")
    }
    assertEquals(fixture.storage(fixture.store(), indexing(false), Limits.production, UnitSeam.none).ingest("a", again(request, 2)).revision, 3, "while the owner's indexing is off its target is not asked")
    storage.writing(Targets.put(_, "a", target))
    // A purged source, as a purge would leave its document; then a source at the last revision it can have.
    val live = sourceOf(storage, id)
    storage.writing(_.in("ch_sources").put(Sources.document(live.copy(tombstone = true))))
    unchanged("a purged source") {
      assertEquals(code(storage.ingest("a", again(request, 3))), ("gone", "source purged; use a new collector namespace to restore"))
      assertEquals(code(storage.ingest("a", again(request, 5))), ("gone", "source purged; use a new collector namespace to restore"))
    }
    storage.writing(_.in("ch_sources").put(Sources.document(live.copy(head = Int.MaxValue))))
    unchanged("the last revision")(assertEquals(code(storage.ingest("a", again(request, Int.MaxValue))), ("too-large", "a source has at most 2147483647 revisions")))
  }}

  test("a head switch ends the unfinished jobs of older revisions superseded, under a new fence, but a Running one whose lease has not ended; Failed and Complete ones are not written; the new head's job waits since, and in the class of, the superseded Queued job before it") { MongoFixture { fixture =>
    val storage = started(fixture)
    val request = revision(identity(), 0, List("u1" -> "first question"))
    val first = storage.ingest("a", request); val id = first.sessionId
    val queued = jobOf(storage, first.jobId)
    // The first job waits since long ago, as bulk work.
    val long = java.time.Instant.parse("2020-01-01T00:00:00Z")
    storage.writing(JobDocs.put(_, queued.copy(waitingSince = Some(long), bulk = Some(true))))
    val second = storage.ingest("a", again(request, 1))
    val superseded = jobOf(storage, first.jobId)
    assertEquals(superseded, queued.copy(waitingSince = Some(long), bulk = Some(true), state = JobState.Failed, error = Some(Jobs.supersededRevision), fence = queued.fence + 1))
    val next = jobOf(storage, second.jobId)
    assertEquals((next.revision, next.state, next.waitingSince, next.bulk, next.fence), (2, JobState.Queued, Some(long), Some(true), 0L))
    // Running under a lease that has not ended, as a claim leaves a job: kept; its successor waits from now, as fresh work.
    val now = storage.reading(_.now)
    val leased = next.copy(state = JobState.Running, fence = 1L, attempts = 1, until = Some(now.plusSeconds(300)))
    storage.writing(JobDocs.put(_, leased))
    val third = storage.ingest("a", again(request, 2))
    assertEquals(jobOf(storage, second.jobId), leased)
    val fresh = jobOf(storage, third.jobId)
    assert(fresh.waitingSince.exists(!_.isBefore(now)) && fresh.bulk.contains(false), fresh.toString)
    // The lease ended: superseded by the next head; and the Queued third with it, whose place in the order the fourth takes.
    storage.writing(JobDocs.put(_, leased.copy(until = Some(now.minusMillis(1)))))
    val untouched = fixture.db.rows("ch_jobs").find(_.getString("_id").getValue == first.jobId.toString)
    val fourth = storage.ingest("a", again(request, 3))
    assertEquals(List(second, third).map(receipt => { val job = jobOf(storage, receipt.jobId); (job.state, job.error, job.until) }), List.fill(2)((JobState.Failed, Some(Jobs.supersededRevision), Option.empty[java.time.Instant])))
    assertEquals(jobOf(storage, second.jobId).fence, 2L)
    assertEquals(jobOf(storage, fourth.jobId).waitingSince, fresh.waitingSince)
    assertEquals(fixture.db.rows("ch_jobs").find(_.getString("_id").getValue == first.jobId.toString), untouched, "a finished job is not written again")
    assertEquals(fixture.db.rows("ch_jobs").map(JobDocs.job).map(job => (job.revision, job.state)).sortBy(_._1), Vector((1, JobState.Failed), (2, JobState.Failed), (3, JobState.Failed), (4, JobState.Queued)))
    assertEquals(sourceOf(storage, id).head, 4)
  }}

  test("a head switch reads its source's unfinished jobs and none of the finished ones: of a source with a thousand finished jobs of older revisions and one unfinished, the unit that names the next revision examines the keys of the queue's index that hold the one, and fetches the one document") { MongoFixture { fixture =>
    val storage = started(fixture)
    val request = revision(identity(), 0, List("u1" -> "first question"))
    val first = storage.ingest("a", request)
    val id = first.sessionId
    // A history of a thousand revisions, each with its job, ended: the head is revision 1001, whose job is Queued.
    val (one, queued) = (revisionOf(storage, id, 1), jobOf(storage, first.jobId))
    storage.writing { unit =>
      (1 to 1000).foreach(number => JobDocs.put(unit, queued.copy(id = if (number == 1) queued.id else UUID.randomUUID(), revision = number).superseded))
      JobDocs.put(unit, queued.copy(id = UUID.randomUUID(), revision = 1001))
      Revisions.insert(unit, one.copy(revision = 1001))
      Sources.advance(unit, id, 1001)
    }
    // Other owners' and other sources' unfinished jobs, of the same profile.
    (0 until 20).foreach(index => storage.ingest(if (index % 2 == 0) "a" else "b", revision(identity(), 0, List("o" -> "another session"))))
    val log = new StatementLog(fixture)
    var next = Option.empty[IngestReceipt]
    val statements = try log.during { next = Some(storage.ingest("a", again(request, 1001))) } finally log.close()
    val jobs = statements.filter(statement => statement.collection == "ch_jobs" && statement.operation == "query")
    assertEquals(jobs.map(statement => (statement.plan, statement.answered, statement.documents)), Vector((Some("IXSCAN { state: 1, profile: 1, owner: 1, source: 1 }"), 1L, 1L)), jobs.mkString("; "))
    assert(jobs.forall(_.keys <= 4), s"the keys of the unfinished jobs of the profile that lie before and at the source's: ${jobs.mkString("; ")}")
    // The head's job ended superseded and the next revision's is queued: what the switch did before, by the other reading.
    val of = fixture.db.rows("ch_jobs").map(JobDocs.job).filter(_.source == id)
    assertEquals(of.groupMapReduce(_.state)(_ => 1)(_ + _), Map(JobState.Failed -> 1001, JobState.Queued -> 1))
    assertEquals((next.map(_.revision), of.filter(_.unfinished).map(job => (job.id, job.revision)), of.filter(_.revision == 1001).map(job => (job.state, job.error))),
      (Some(1002), Vector((next.get.jobId, 1002)), Vector((JobState.Failed, Some(Jobs.supersededRevision)))))
  }}

  test("the unit that may write decides again at its own state, in one process: a request that another ingest stored meanwhile answers that ingest's receipt, and the revision is there once; a source that another request advanced is a conflict that names the new head; a source's first revision by two requests is one source, the other's; an owner disabled meanwhile is unauthorized, and nothing is written") { MongoFixture { fixture =>
    val seam = new CaseSeam
    val storage = started(fixture, seam = seam)
    // The same request, stored between the unit that reads and the unit that may write.
    val request = revision(identity(), 0, List("u1" -> "first question"))
    var inner = Option.empty[IngestReceipt]
    seam.outside { case (Ingest.FirstUnit, 0) => inner = Some(storage.ingest("a", request)) }
    val receipt = storage.ingest("a", request)
    assertEquals((Some(receipt), receipt.revision, seam.units), (inner, 1, Vector(Ingest.FirstUnit)))
    val id = receipt.sessionId
    assertEquals((keys(fixture, Revisions.collection), keys(fixture, Heads.collection).size, fixture.db.rows("ch_jobs").size, head(storage, id)), (Vector(s"$id/0000000001"), 1, 1, request))
    // Another request advanced the source meanwhile.
    val (mine, other) = (revision(request.source, 1, List("u1" -> "first question", "a1" -> "mine")), revision(request.source, 1, List("u1" -> "first question", "a1" -> "the other's")))
    seam.outside { case (Ingest.FirstUnit, 0) => assertEquals(storage.ingest("a", other).revision, 2) }
    val before = everything(fixture).view.mapValues(_.size).toMap
    assertEquals(code(storage.ingest("a", mine)), ("conflict", "expected revision mismatch; current=2"))
    assertEquals(head(storage, id), other)
    assertEquals(everything(fixture)("ch_revisions").size, before("ch_revisions") + 1, "the other's revision, and nothing of the overtaken request")
    assertEquals(content(fixture).keySet, cut(id, Limits.production, List(request, other)))
    // A source's first revision by two requests of one source key.
    val (one, two) = (revision(identity(), 0, List("u1" -> "one")), revision(identity(), 0, List("u1" -> "two")))
    val same = two.copy(source = one.source)
    var winner = Option.empty[IngestReceipt]
    seam.outside { case (Ingest.FirstUnit, 0) => winner = Some(storage.ingest("a", same)) }
    assertEquals(code(storage.ingest("a", one)), ("conflict", "expected revision mismatch; current=1"))
    assertEquals(fixture.db.rows("ch_sources").map(Sources.source).filter(_.key == sourceKey(one)).map(source => (source.id, source.head)), Vector((winner.get.sessionId, 1)))
    assertEquals(head(storage, winner.get.sessionId), same)
    // The owner disabled meanwhile.
    val late = revision(identity(), 0, List("u1" -> "late"))
    seam.outside { case (Ingest.FirstUnit, 0) => storage.writing(Users.enable(_, "a", false)) }
    val (documents, committed) = (everything(fixture), units(storage))
    assertEquals(code(storage.ingest("a", late)), ("unauthorized", "owner disabled"))
    assertEquals((everything(fixture).updated("ch_users", Vector.empty), units(storage)), (documents.updated("ch_users", Vector.empty), committed + 1), "the one unit that committed is the case's own")
    storage.writing(Users.enable(_, "a", true))
    seam.reset()
    assertEquals(storage.ingest("a", late).revision, 1)
  }}

  test("two stores on one database: an ingest whose unit was open while another store's unit committed fails with the store's conflict-with-writer and leaves nothing, no source, no revision, no content, no job; made again, as a route makes a refused unit again, it is the source's first revision") { MongoFixture { fixture =>
    val seam = new CaseSeam
    val storage = started(fixture, seam = seam)
    val other = beside(fixture)
    val request = revision(identity(), 0, List("u1" -> "first question"))
    val before = (everything(fixture), units(storage))
    var foreign = Option.empty[IngestReceipt]
    seam.within { case (Ingest.FirstUnit, 0) => foreign = Some(other.ingest("b", revision(identity(), 0, List("o1" -> "another owner's session")))) }
    val refusal = raised(storage.ingest("a", request))
    // The refusal is the store's own, the stores' common type: the class every caller makes a unit again for.
    assert(refusal.isInstanceOf[ponygirls.storage.StorageFailure] && StoreUnits.refused(refusal), refusal.toString)
    assertEquals((StorageFailure.classOf(refusal), StorageFailure.code(refusal)), (Some(StorageFailureClass.ConflictWithWriter), Some("conflict-with-writer")))
    val left = everything(fixture)
    assertEquals(units(storage), before._2 + 1)
    assertEquals(left("ch_sources").map(Sources.source).map(source => (source.id, source.owner)), Vector((foreign.get.sessionId, "b")), "the one new source is the other writer's")
    assertEquals((left("ch_revisions").size, left("ch_messages").size, left("ch_message_pieces").size, left("ch_raw").size, left("ch_receipts").size, left("ch_jobs").size, left("ch_ingests").size), (1, 1, 1, 1, 1, 1, 0))
    seam.reset()
    val receipt = storage.ingest("a", request)
    assertEquals((receipt.revision, head(storage, receipt.sessionId)), (1, request))
    // The same loss under the repeat that a route makes of a refused unit (StoreUnits): the request is made again from
    // its first read, once, and the caller is answered the receipt as if nothing had been refused.
    val next = revision(identity(), 0, List("u1" -> "a session that a route would take"))
    seam.within { case (Ingest.FirstUnit, 0) => other.ingest("b", revision(identity(), 0, List("o2" -> "the other writer again"))); () }
    val repeats = new java.util.concurrent.atomic.AtomicInteger(0)
    val answered = {
      import cats.effect.unsafe.implicits.global
      StoreUnits.unrefused(StoreUnits.Repeats.production, _ => cats.effect.IO { repeats.incrementAndGet(); () })(cats.effect.IO.blocking(storage.ingest("a", next))).unsafeRunSync()
    }
    assertEquals((answered.revision, repeats.get, seam.units), (1, 1, Vector(Ingest.FirstUnit, Ingest.FirstUnit)))
    assertEquals(head(storage, answered.sessionId), next)
  }}

  test("no document of this store holds more than the server's bound of one: a request whose revision's document, which holds the request without messages and files, or one of whose messages without its text would measure more is refused whole, as a unit too large, before a unit that may write begins; one at the bound is stored and read, extended and repeated") { MongoFixture { fixture =>
    val storage = started(fixture, of = config.copy(maxBodyBytes = 32 * 1024 * 1024))
    // With short file paths, metadata can no longer put this document over the store's bound.
    // Saturate all eight fields, the tags and every source identity string. Display NULs take seven JSON bytes
    // after projection and escaping; workdir, tags and identity use other controls for six JSON bytes per unit.
    val metadataBytes = 8192
    val display = "\u0000" * metadataBytes
    val workdir = "\u0001" * metadataBytes
    val (identityUnits, tagCount, tagUnits) = (256, 32, 128)
    val identityText = "\u0001" * identityUnits
    val of = SourceIdentity(identityText, identityText, SourceFormat.Historian, identityText, Some(identityText))
    val metadata = Metadata(title = display, project = Some(display), workdir = Some(workdir), gitRemote = Some(display),
      gitBranch = Some(display), gitCommit = Some(display), producer = display, model = Some(display),
      startedAt = Some("2026-01-01T00:00:00.123456789+00:00:01"), endedAt = Some("+1000000000-01-01T00:00:00.123456789+00:00:01"),
      tags = List.fill(tagCount)("\u0001" * tagUnits))
    val saturated = revision(of, 0, List("u1" -> "first question")).copy(metadata = metadata)
    val projected = SnapshotProjection(saturated)
    val saturatedId = storage.ingest("a", saturated).sessionId
    val sizes = fixture.db.rows("ch_revisions").map(ContentRows.size)
    assertEquals(sizes, Vector(482292L))
    assertEquals(MongoStore.DocumentBytes.toLong, 16777216L)
    assert(sizes.head < MongoStore.DocumentBytes)
    assertEquals(head(storage, saturatedId), projected)
    val base = revision(identity(), 0, List("u1" -> "first question"))
    def withPath(request: IngestRequest, bytes: Int): IngestRequest =
      request.copy(files = request.files.map(_.copy(path = "x" * bytes)))
    def measured(request: IngestRequest): Long = ContentRows.size(Revisions.document(Cut.revision(UUID.randomUUID(), 1, None, SnapshotProjection(request), ContentLimits.production).revision))
    // A legal ASCII file path can still fill the document: each character adds exactly one BSON byte.
    val room = (MongoStore.DocumentBytes - measured(withPath(base, 0))).toInt
    val (largest, beyond) = (withPath(base, room), withPath(base, room + 1))
    val before = (everything(fixture), units(storage))
    val log = new StatementLog(fixture)
    val refusal = try log.during {
      val refused = raised(storage.ingest("a", beyond))
      assertEquals((StorageFailure.classOf(refused), StorageFailure.state(refused)), (Some(StorageFailureClass.UnitTooLarge), Some("revision-row")))
    } finally log.close()
    assertEquals(refusal.map(_.named), Vector("ch_users query", "ch_sources query", "ch_uploads query", "ch_targets query", "ch_ingests query"), "decided after the unit that reads, before a unit that may write")
    assertEquals((everything(fixture), units(storage)), before)
    val receipt = storage.ingest("a", largest)
    val id = receipt.sessionId
    assertEquals(fixture.db.rows("ch_revisions").map(ContentRows.size).sorted, sizes :+ MongoStore.DocumentBytes.toLong)
    assert(head(storage, id).files.head.path == largest.files.head.path)
    // The next revision extends it; a stale expectation is a conflict; a repeat answers its first receipt.
    val next = withPath(revision(base.source, 1, List("u1" -> "first question", "a1" -> "an answer")), room)
    val second = storage.ingest("a", next)
    assertEquals((second.sessionId, second.revision, revisionOf(storage, id, 2).base), (id, 2, 1))
    assertEquals(code(storage.ingest("a", again(largest, 1))), ("conflict", "expected revision mismatch; current=2"))
    assertEquals((storage.ingest("a", largest), storage.ingest("a", next)), (receipt, second))
    assertEquals(head(storage, id), next)
    // A message is measured without its text, whichever of its other fields is long: no rule of a request bounds a timestamp.
    def stamped(digits: Int): IngestRequest = { val short = revision(identity(), 0, List("m1" -> "short", "m2" -> ("a long text " * 100))); short.copy(messages = short.messages.map(message => if (message.id == "m2") message.copy(timestamp = Some("9" * digits)) else message)) }
    def headBytes(request: IngestRequest): Long = ContentRows.size(Heads.document(ContentEpoch(UUID.randomUUID(), 1), Cut.message(1, request.messages(1), ContentLimits.production)._1))
    val digits = (MongoStore.DocumentBytes - headBytes(stamped(0))).toInt
    val after = (everything(fixture).view.mapValues(_.size).toMap, units(storage))
    val refused = raised(storage.ingest("a", stamped(digits + 1)))
    assertEquals((StorageFailure.classOf(refused), StorageFailure.state(refused)), (Some(StorageFailureClass.UnitTooLarge), Some("message-row")))
    assertEquals((everything(fixture).view.mapValues(_.size).toMap, units(storage)), after)
    val exact = stamped(digits)
    val kept = storage.ingest("a", exact).sessionId
    assertEquals(fixture.db.rows("ch_messages").map(document => ContentRows.size(document)).max, MongoStore.DocumentBytes.toLong)
    assertEquals(head(storage, kept).messages.map(message => (message.text, message.timestamp.map(_.length))), exact.messages.map(message => (message.text, message.timestamp.map(_.length))))
  }}

  test("a text is cut into pieces and a raw file into strides, so neither meets the bound of a document: a message of 20 MiB of two-byte letters with as much raw is stored under production's bounds, in several units, each within the bound of a unit's bytes, and is read back as it was sent, by the head's read and by a claim's") { MongoFixture { fixture =>
    val large = config.copy(maxFileBytes = 256L * 1024 * 1024)
    val seam = new CaseSeam
    val storage = started(fixture, seam = seam, of = large)
    val text = "яблоко " * (20 * 1024 * 1024 / 13)
    assert(text.getBytes(UTF_8).length > 20 * 1000 * 1000)
    val request = revision(identity(), 0, List("u1" -> "a question", "a1" -> text, "u2" -> "and after it"))
    var sizes = Vector.empty[Long]
    var known = Set.empty[(String, String)]
    def observe(): Unit = { val now = content(fixture); sizes :+= (now -- known).values.map(ContentRows.size).sum; known = now.keySet }
    seam.outside { case (Ingest.ContentUnit | Ingest.NamingUnit, _) => observe() }
    val before = units(storage)
    val receipt = storage.ingest("a", request)
    val id = receipt.sessionId
    assert(sizes.size > 2 && seam.units == (Ingest.FirstUnit +: Vector.fill(sizes.size - 1)(Ingest.ContentUnit) :+ Ingest.NamingUnit), seam.units.toString)
    assertEquals(units(storage), before + sizes.size + 1)
    assert(sizes.forall(_ <= ContentLimits.production.unitBytes) && sizes.sum > 60L * 1024 * 1024, sizes.toString)
    assertEquals(fixture.db.rows("ch_ingests"), Vector.empty)
    val made = revisionOf(storage, id, 1)
    val pieces = keys(fixture, Pieces.collection).count(_.startsWith(Heads.key(made.extent.epoch, 1) + "/"))
    assertEquals(pieces, (text.getBytes(UTF_8).length + 65535) / 65536)
    assert(fixture.db.rows("ch_message_pieces").map(document => ContentRows.size(document)).max < 300 * 1024, "a piece holds a step of the text twice at the most and a slice of its fold with what follows it")
    assertEquals(keys(fixture, RawStrides.collection).size, (request.files.head.content.getBytes(UTF_8).length + 1024 * 1024 - 1) / (1024 * 1024))
    assert(head(storage, id) == request, "the head is the request")
    assert(Content.claimed(storage, made.extent).decoded == request.messages, "a claim reads the messages")
  }}

  test("an ingest larger than a unit writes its content in units of its own, each within the bounds of a unit, and then names it in one unit; meanwhile the source's ownership document says that content of it is unnamed, a reader of the head and of a pinned revision finds none of it, and afterwards nothing is unnamed") { MongoFixture { fixture =>
    val seam = new CaseSeam
    val storage = started(fixture, small, seam)
    val of = identity()
    val first = revision(of, 0, numbered(1))
    val id = storage.ingest("a", first).sessionId
    assertEquals(seam.units, Vector(Ingest.FirstUnit), "a request that fits one unit is one unit")
    val one = revisionOf(storage, id, 1)
    val second = revision(of, 1, numbered(30))
    var wrote = Vector.empty[(Int, Int, Boolean)]
    var known = content(fixture).keySet
    var owners = Set.empty[Option[IngestOwner]]
    def observe(): Unit = {
      val now = content(fixture).keySet
      val fresh = now -- known
      wrote :+= (fresh.size, fresh.toList.map((collection, _) => if (collection == "ch_messages") 3 else 1).sum, fresh.exists(_._1 == "ch_messages"))
      known = now
      owners += owner(storage, second)
      // The head is the first revision, whole, and what is being written beside it is no content of any revision.
      assertEquals((sourceOf(storage, id).head, head(storage, id), stored(storage, id, 1)), (1, first, first))
      assertEquals(storage.reading(unit => (Content.locate(unit, one.extent, "m0", None).map(_.position), Content.locate(unit, one.extent, "m1", None))), (Some(0), None))
      assertEquals(keys(fixture, Revisions.collection), Vector(s"$id/0000000001"))
    }
    seam.outside { case (Ingest.ContentUnit | Ingest.NamingUnit, _) => observe() }
    val before = units(storage)
    val receipt = storage.ingest("a", second)
    assertEquals((receipt.sessionId, receipt.revision), (id, 2))
    // The first unit holds the ownership document beside its content; every unit is within the bounds.
    assert(wrote.size > 5 && seam.units == (Ingest.FirstUnit +: Vector.fill(wrote.size - 1)(Ingest.ContentUnit) :+ Ingest.NamingUnit), seam.units.toString)
    assertEquals(units(storage), before + wrote.size + 1)
    assert(wrote.forall((documents, entries, _) => documents >= 1 && documents <= small.unit.documents - 1 && entries <= small.unit.indexEntries - 1), wrote.toString)
    assert(wrote.init.forall((documents, entries, _) => documents == small.unit.documents - 1 || entries >= small.unit.indexEntries - 2), s"a unit of content is filled to a bound: $wrote")
    assert(known.exists((collection, key) => collection == "ch_messages" && key == Heads.key(one.extent.epoch, 1)), "the document of a message that the head does not hold was there while a reader found none")
    // One attempt owned the unnamed content from its first unit to its last, under the source's id; then nothing does.
    assertEquals(owners.map(_.map(_.source)), Set(Option(id)))
    assertEquals(owners.size, 1)
    assertEquals((owner(storage, second), fixture.db.rows("ch_ingests")), (None, Vector.empty))
    assertEquals(content(fixture).keySet, cut(id, small, List(first, second)))
    assertEquals((head(storage, id), stored(storage, id, 1), revisionOf(storage, id, 2).base), (second, first, 1))
    assertEquals(fixture.db.rows("ch_jobs").map(JobDocs.job).map(job => (job.revision, job.state)).sortBy(_._1), Vector((1, JobState.Failed), (2, JobState.Queued)))
    // A repeat of the large request reads and writes nothing.
    val after = (everything(fixture), units(storage))
    seam.reset()
    assertEquals(storage.ingest("a", second), receipt)
    assertEquals((everything(fixture), units(storage), seam.units), (after._1, after._2, Vector.empty))
  }}

  test("a unit of content is bounded by its bytes as well as by its documents: under a small bound of bytes each unit of an ingest holds as many documents as fit it, and one that does not fit it alone") { MongoFixture { fixture =>
    val seam = new CaseSeam
    val bytes = 600L
    val storage = started(fixture, Limits.production.copy(content = small.content.copy(unitBytes = bytes)), seam)
    val request = revision(identity(), 0, numbered(12) :+ ("long" -> ("y" * 700)))
    var sizes = Vector.empty[Vector[Long]]
    var known = Set.empty[(String, String)]
    seam.outside { case (Ingest.ContentUnit | Ingest.NamingUnit, _) => val now = content(fixture); sizes :+= (now -- known).values.map(ContentRows.size).toVector; known = now.keySet }
    val id = storage.ingest("a", request).sessionId
    assert(sizes.size > 8 && sizes.forall(unit => unit.nonEmpty && (unit.sum <= bytes || unit.size == 1)), sizes.toString)
    assert(sizes.exists(unit => unit.size == 1 && unit.sum > bytes), "a document of more bytes than a unit's bound is a unit of its own")
    assertEquals((head(storage, id), fixture.db.rows("ch_ingests")), (request, Vector.empty))
  }}

  test("an ingest of several units whose naming unit would be beyond the bounds of a unit is refused whole, as a unit too large, in its first unit, before anything of it is written; a request without content is one unit of the four documents that name it") { MongoFixture { fixture =>
    val storage = started(fixture)
    val tight = beside(fixture, small.copy(unit = UnitBounds(documents = 4, indexEntries = 30)))
    val before = (everything(fixture), units(storage))
    assertEquals(failure(tight.ingest("a", revision(identity(), 0, numbered(1)))), (Some(StorageFailureClass.UnitTooLarge), Some(UnitBounds.State)))
    assertEquals((everything(fixture), units(storage)), before)
    val empty = file("session.jsonl", Nil)
    val bare = Fixtures.snapshot().copy(source = identity(), digest = empty.sha256, files = List(empty), messages = Nil)
    val receipt = tight.ingest("a", bare)
    assertEquals((receipt.revision, units(storage), head(storage, receipt.sessionId), content(fixture)), (1, before._2 + 1, bare, Map.empty[(String, String), BsonDocument]))
  }}

  test("an attempt that ended between two of its units leaves its content with the ownership document, read by nobody; the next ingest of the source, also one that fits a unit, takes the ownership over in its first unit, deletes what no revision holds in units of deletes alone, each within the bounds of a unit, writes its own content and names it") { MongoFixture { fixture =>
    val seam = new CaseSeam
    val storage = started(fixture, small, seam)
    val of = identity()
    val first = revision(of, 0, numbered(1))
    val id = storage.ingest("a", first).sessionId
    val lost = revision(of, 1, numbered(40))
    // The attempt ends before its fifth unit of content: a process that ended there.
    seam.outside { case (Ingest.ContentUnit, 4) => throw new Abandoned }
    intercept[Abandoned](storage.ingest("a", lost))
    val abandoned = owner(storage, lost).getOrElse(fail("the ownership document of an attempt in flight"))
    val left = content(fixture).keySet -- cut(id, small, List(first))
    assert(left.size > 4 * (small.unit.documents - 2), left.size.toString)
    assertEquals((abandoned.source, sourceOf(storage, id).head, head(storage, id), keys(fixture, Revisions.collection)), (id, 1, first, Vector(s"$id/0000000001")))
    // A small request for the same head: one message more.
    val next = revision(of, 1, numbered(2))
    var deleted = Vector.empty[(Int, Int)]
    var inserted = Vector.empty[Int]
    var known = content(fixture).keySet
    var taken = Option.empty[IngestOwner]
    seam.outside {
      case (Ingest.ClearingUnit, 0) => taken = owner(storage, next); assertEquals(content(fixture).keySet, known, "the unit that takes the ownership over writes nothing else")
      case (Ingest.ClearingUnit | Ingest.ContentUnit | Ingest.NamingUnit, _) =>
        val now = content(fixture).keySet
        val gone = known -- now
        if (gone.nonEmpty) deleted :+= (gone.size, gone.toList.map((collection, _) => if (collection == "ch_messages") 3 else 1).sum)
        assert(gone.isEmpty || (now -- known).isEmpty, "a unit deletes or inserts")
        if ((now -- known).nonEmpty) inserted :+= (now -- known).size
        known = now
        assertEquals((sourceOf(storage, id).head, head(storage, id)), (1, first))
    }
    val receipt = storage.ingest("a", next)
    assertEquals((receipt.sessionId, receipt.revision), (id, 2))
    assert(taken.exists(mine => mine.source == id && mine.attempt != abandoned.attempt), taken.toString)
    assertEquals(deleted.map(_._1).sum, left.size)
    assert(deleted.size > 3 && deleted.forall((documents, entries) => documents <= small.unit.documents && entries <= small.unit.indexEntries), deleted.toString)
    assert(deleted.init.forall((documents, entries) => documents == small.unit.documents || entries >= small.unit.indexEntries - 1), s"a unit of deletes is filled to a bound: $deleted")
    assertEquals(inserted.sum, (cut(id, small, List(first, next)) -- cut(id, small, List(first))).size)
    val cleared = seam.units.count(_ == Ingest.ClearingUnit)
    assertEquals(seam.units, Vector(Ingest.FirstUnit) ++ Vector.fill(cleared)(Ingest.ClearingUnit) ++ Vector.fill(inserted.size)(Ingest.ContentUnit) :+ Ingest.NamingUnit)
    assertEquals((content(fixture).keySet, head(storage, id), stored(storage, id, 1), fixture.db.rows("ch_ingests")), (cut(id, small, List(first, next)), next, first, Vector.empty))
    // An abandoned attempt of a revision that began an epoch: the next ingest clears that epoch whole, and may extend the head.
    val replacing = revision(of, 2, ("other" -> "another first message") :: numbered(20, 1))
    seam.outside { case (Ingest.ContentUnit, 2) => throw new Abandoned }
    intercept[Abandoned](storage.ingest("a", replacing))
    assert(keys(fixture, Heads.collection).exists(_.startsWith(Heads.key(ContentEpoch(id, 3), 0))), "content of the epoch that the attempt began")
    seam.reset()
    val third = revision(of, 2, numbered(3))
    assertEquals(storage.ingest("a", third).revision, 3)
    assertEquals((content(fixture).keySet, head(storage, id), revisionOf(storage, id, 3).base, fixture.db.rows("ch_ingests")), (cut(id, small, List(first, next, third)), third, 1, Vector.empty))
    // And the abandoned request itself, made again, is stored whole: an epoch of its own.
    val fourth = again(replacing, 3)
    assertEquals(storage.ingest("a", fourth).revision, 4)
    assertEquals((head(storage, id), revisionOf(storage, id, 4).base, content(fixture).keySet), (fourth, 4, cut(id, small, List(first, next, third, fourth))))
  }}

  test("a take-over asks nothing of the epoch of a head that no revision may extend: of a source whose head holds several raw files, the unit that deletes what no revision holds sends the statements of the three ranges of the epoch that the next revision begins, whatever the number of the head's files") { MongoFixture { fixture =>
    val seam = new CaseSeam
    val storage = started(fixture, small, seam)
    val of = identity()
    // A head of three raw files: no revision extends it, so every later revision begins an epoch.
    val files = (0 until 3).toList.map(index => file(s"part-$index.jsonl", List(header, line(s"r$index", "a record"))))
    val first = revision(of, 0, numbered(1)).copy(files = files, digest = Wire.hash(files.map(_.content).mkString))
    val id = storage.ingest("a", first).sessionId
    assert(!storage.reading(Content.layout(_, id, 1)).getOrElse(fail("the head's layout")).extendable)
    // An attempt of the next revision that ends after its first unit: its content stays, in the epoch that it began.
    seam.outside { case (Ingest.ContentUnit, 0) => throw new Abandoned }
    intercept[Abandoned](storage.ingest("a", revision(of, 1, numbered(40))))
    seam.reset()
    val left = content(fixture).keySet -- cut(id, small, List(first))
    assert(owner(storage, first).nonEmpty && left.nonEmpty && left.forall((_, key) => key.startsWith(ContentEpoch(id, 2).key())), left.toString)
    val next = revision(of, 1, numbered(2))
    var receipt = Option.empty[IngestReceipt]
    val statements = sent(fixture) { receipt = Some(storage.ingest("a", next)) }.map(_.named)
    val asked = statements.filter(name => contentCollections.exists(collection => name.startsWith(collection.name + " ")) && !name.endsWith(" insert"))
    assertEquals(asked, Vector("ch_messages query", "ch_messages remove", "ch_message_pieces query", "ch_message_pieces remove", "ch_raw query"), statements.mkString(", "))
    assertEquals((receipt.map(_.revision), content(fixture).keySet, fixture.db.rows("ch_ingests")), (Some(2), cut(id, small, List(first, next)), Vector.empty))
  }}

  test("an abandoned attempt of a source that does not exist yet leaves its content under the id that the ownership document stores; no reader finds a source; the next ingest of that source key takes that id for the source, deletes what was left and stores its own revision; a request that was cut under another id is refused for the other writer and made again under that id") { MongoFixture { fixture =>
    val seam = new CaseSeam
    val storage = started(fixture, small, seam)
    val lost = revision(identity(), 0, numbered(30))
    seam.outside { case (Ingest.ContentUnit, 2) => throw new Abandoned }
    intercept[Abandoned](storage.ingest("a", lost))
    val abandoned = owner(storage, lost).getOrElse(fail("the ownership document of an attempt in flight"))
    val left = content(fixture).keySet
    assert(left.nonEmpty && left.forall(_._2.startsWith(s"${abandoned.source}/0000000001/")), left.take(3).toString)
    assertEquals((fixture.db.rows("ch_sources"), fixture.db.rows("ch_revisions"), fixture.db.rows("ch_jobs"), fixture.db.rows("ch_receipts")), (Vector.empty, Vector.empty, Vector.empty, Vector.empty))
    assertEquals(code(head(storage, abandoned.source)), ("not-found", "session not found"))
    // Another request of the same source key, small: the source takes the stored id.
    seam.reset()
    val first = revision(lost.source, 0, numbered(2))
    val receipt = storage.ingest("a", first)
    assertEquals((receipt.sessionId, receipt.revision), (abandoned.source, 1))
    assertEquals(seam.units.head, Ingest.FirstUnit)
    assertEquals((content(fixture).keySet, head(storage, receipt.sessionId), fixture.db.rows("ch_ingests")), (cut(abandoned.source, small, List(first)), first, Vector.empty))
    // A request whose unit that reads ran before another attempt's first unit: it was cut under an id of its own.
    val (early, other) = (revision(identity(), 0, numbered(2)), revision(identity(), 0, numbered(30)))
    val racing = other.copy(source = early.source)
    seam.outside { case (Ingest.FirstUnit, 0) =>
      val inner = new CaseSeam
      val second = beside(fixture, small, inner)
      inner.outside { case (Ingest.ContentUnit, 1) => throw new Abandoned }
      intercept[Abandoned](second.ingest("a", racing))
    }
    val refused = raised(storage.ingest("a", early))
    assertEquals((StorageFailure.classOf(refused), StorageFailure.state(refused), StoreUnits.refused(refused)), (Some(StorageFailureClass.ConflictWithWriter), Some("ingest-owner"), true))
    val kept = owner(storage, early).getOrElse(fail("the other attempt's ownership"))
    assertEquals(fixture.db.rows("ch_sources").size, 1, "no source of the refused request")
    seam.reset()
    val made = storage.ingest("a", early)
    assertEquals((made.sessionId, made.revision, head(storage, made.sessionId)), (kept.source, 1, early))
    assertEquals((content(fixture).keySet, fixture.db.rows("ch_ingests")), (cut(abandoned.source, small, List(first)) ++ cut(kept.source, small, List(early)), Vector.empty))
  }}

  test("an ingest takes the ownership over while the earlier owner is between two of its units, in one process: the earlier attempt fails at its next unit, refused for the other writer, and writes no more; whichever of the two is made again and names its revision first is the head, whole, and the other ends as the port says of that head") { MongoFixture { fixture =>
    val seam = new CaseSeam
    val storage = started(fixture, small, seam)
    val of = identity()
    val first = revision(of, 0, numbered(1))
    val id = storage.ingest("a", first).sessionId
    val (mine, other) = (revision(of, 1, numbered(30)), revision(of, 1, numbered(1) ++ numbered(25, 100)))
    // The other attempt takes the ownership over and ends there, before it deleted anything.
    var between = Set.empty[(String, String)]
    seam.outside { case (Ingest.ContentUnit, 3) =>
      val inner = new CaseSeam
      val second = beside(fixture, small, inner)
      between = content(fixture).keySet
      inner.outside { case (Ingest.ClearingUnit, 0) => throw new Abandoned }
      intercept[Abandoned](second.ingest("a", other))
    }
    val refused = raised(storage.ingest("a", mine))
    assertEquals((StorageFailure.classOf(refused), StorageFailure.state(refused), StoreUnits.refused(refused)), (Some(StorageFailureClass.ConflictWithWriter), Some("ingest-owner"), true))
    assertEquals(seam.units, Vector(Ingest.FirstUnit) ++ Vector.fill(4)(Ingest.ContentUnit), "the unit that found another owner is the attempt's last")
    assertEquals(content(fixture).keySet, between, "the refused unit wrote nothing, and the attempt that took over had deleted nothing yet")
    assertEquals((sourceOf(storage, id).head, head(storage, id), owner(storage, mine).map(_.source)), (1, first, Some(id)))
    // Made again, the first request takes the ownership back, clears both attempts' content and is the head.
    seam.reset()
    val receipt = storage.ingest("a", mine)
    assertEquals((receipt.revision, head(storage, id), content(fixture).keySet, fixture.db.rows("ch_ingests")), (2, mine, cut(id, small, List(first, mine)), Vector.empty))
    // The other request, made again, is then a conflict; and a take-over by a request that names its revision first
    // ends the earlier attempt as the port says of the new head: a conflict, or the receipt of the same request.
    assertEquals(code(storage.ingest("a", other)), ("conflict", "expected revision mismatch; current=2"))
    val (third, rival) = (revision(of, 2, numbered(60)), revision(of, 2, numbered(31)))
    var won = Option.empty[IngestReceipt]
    seam.outside { case (Ingest.ContentUnit, 2) => won = Some(storage.ingest("a", rival)) }
    assertEquals(code(storage.ingest("a", third)), ("conflict", "expected revision mismatch; current=3"))
    assertEquals((won.map(_.revision), head(storage, id), content(fixture).keySet, fixture.db.rows("ch_ingests")), (Some(3), rival, cut(id, small, List(first, mine, rival)), Vector.empty))
    val fourth = revision(of, 3, numbered(70))
    seam.outside { case (Ingest.ContentUnit, 5) => won = Some(storage.ingest("a", fourth)) }
    val answered = storage.ingest("a", fourth)
    assertEquals((Some(answered), answered.revision, head(storage, id), content(fixture).keySet), (won, 4, fourth, cut(id, small, List(first, mine, rival, fourth))))
    assertEquals(keys(fixture, Revisions.collection).size, 4)
  }}

  test("two stores on one database, and an ingest larger than a unit: another store's ingest that takes the ownership over while a unit of content is open refuses that unit, of which nothing exists; one that named its revision between two units ends the attempt as a conflict; in both the head is one request's revision, whole, and nothing is unnamed") { MongoFixture { fixture =>
    val seam = new CaseSeam
    val storage = started(fixture, small, seam)
    val other = beside(fixture, small)
    val of = identity()
    val first = revision(of, 0, numbered(1))
    val id = storage.ingest("a", first).sessionId
    val (mine, rival) = (revision(of, 1, numbered(30)), revision(of, 1, numbered(1) ++ numbered(8, 200)))
    // The other store's ingest runs whole while the third unit of content is open: it takes over, clears, writes, names.
    var won = Option.empty[IngestReceipt]
    seam.within { case (Ingest.ContentUnit, 2) => won = Some(other.ingest("a", rival)) }
    val refused = raised(storage.ingest("a", mine))
    assertEquals((StorageFailure.classOf(refused), StorageFailure.code(refused)), (Some(StorageFailureClass.ConflictWithWriter), Some("conflict-with-writer")))
    assertEquals((won.map(_.revision), head(storage, id), content(fixture).keySet, fixture.db.rows("ch_ingests")), (Some(2), rival, cut(id, small, List(first, rival)), Vector.empty))
    seam.reset()
    assertEquals(code(storage.ingest("a", mine)), ("conflict", "expected revision mismatch; current=2"))
    // Between two units: the attempt's next unit decides at the new head.
    val (third, fourth) = (revision(of, 2, numbered(40)), revision(of, 2, numbered(1) ++ numbered(8, 300)))
    seam.outside { case (Ingest.ContentUnit, 3) => won = Some(other.ingest("a", fourth)) }
    assertEquals(code(storage.ingest("a", third)), ("conflict", "expected revision mismatch; current=3"))
    assertEquals((won.map(_.revision), head(storage, id), content(fixture).keySet, fixture.db.rows("ch_ingests")), (Some(3), fourth, cut(id, small, List(first, rival, fourth)), Vector.empty))
    assertEquals((stored(storage, id, 1), stored(storage, id, 2)), (first, rival))
  }}

  test("every unit of an attempt decides again before it writes: an owner disabled between two units of content ends the ingest unauthorized, and what it wrote stays unnamed under its ownership until the next ingest of the source, which deletes it") { MongoFixture { fixture =>
    val seam = new CaseSeam
    val storage = started(fixture, small, seam)
    val of = identity()
    val first = revision(of, 0, numbered(1))
    val id = storage.ingest("a", first).sessionId
    val second = revision(of, 1, numbered(30))
    var between = Set.empty[(String, String)]
    seam.outside { case (Ingest.ContentUnit, 2) => storage.writing(Users.enable(_, "a", false)); between = content(fixture).keySet }
    assertEquals(code(storage.ingest("a", second)), ("unauthorized", "owner disabled"))
    assertEquals(seam.units, Vector(Ingest.FirstUnit, Ingest.ContentUnit, Ingest.ContentUnit, Ingest.ContentUnit))
    assertEquals((content(fixture).keySet, owner(storage, second).map(_.source), sourceOf(storage, id).head, keys(fixture, Revisions.collection)), (between, Some(id), 1, Vector(s"$id/0000000001")))
    assert((between -- cut(id, small, List(first))).nonEmpty)
    storage.writing(Users.enable(_, "a", true))
    seam.reset()
    assertEquals((head(storage, id), storage.ingest("a", second).revision, head(storage, id)), (first, 2, second))
    assertEquals((content(fixture).keySet, fixture.db.rows("ch_ingests")), (cut(id, small, List(first, second)), Vector.empty))
  }}
}
