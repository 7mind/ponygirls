package chronicle.storage.mongodb

import chronicle.*
import chronicle.api.*
import com.mongodb.client.MongoClients
import io.circe.Json
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{Files, Path}
import java.time.Instant
import java.util.UUID
import org.bson.{BsonDocument, BsonInt32}
import ponygirls.mongodb.{MongoLimits, MongoStore}
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*
import scala.util.{Random, Using}

/** An owned-server measurement, not a lane. Run with
  * `chronicleServer/Test/runMain chronicle.storage.mongodb.MongoFindMeasurement 12000 24000`
  * under `nix/tests/with-owned-mongodb.py`. Only the archive around the target grows between samples. */
object MongoFindMeasurement {
  private val Owner = "a"
  private val Other = "b"
  private val Denied = "c"
  private val Target = new UUID(0L, 0L)
  private val View = ContentView(1, None)
  private val TargetMessages = 54416
  private val TargetBytes = 150657426
  private val Page = SessionMessageSearchPolicy.maximumPageSize
  private val DenseCount = 128
  private val SparseStep = 1079
  private val Absent = "#no-such-literal#"
  private val Final = "#last-literal#"
  private val Sparse = "#sparse-literal#"
  private val Dense = "#dense-literal#"
  private val Heavy = "#many-pieces#"
  private val Samples = 3
  private val SourcesPerGroup = 24
  private val ReportEvery = 600
  private val PlantTime = 40.minutes
  private val DiskBytes = 30L * 1000 * 1000 * 1000
  private val DiskRoom = 256L * 1024 * 1024
  private val BodyBytes = 4 * 1024 * 1024
  private val Fixed = Instant.parse("2026-12-12T00:00:00Z")

  private final case class Planted(sources: Int, messages: Long, text: Long, pieces: Long, folds: Long, bson: Long) {
    def +(more: Planted): Planted = Planted(sources + more.sources, messages + more.messages, text + more.text,
      pieces + more.pieces, folds + more.folds, bson + more.bson)
    override def toString: String = s"$sources sources, $messages messages, $text UTF-8 text bytes, $pieces transcript pieces, $folds fold bytes, $bson written BSON bytes"
  }
  private def load: String = Files.readString(Path.of("/proc/loadavg")).takeWhile(_ != ' ')
  private def elapsed(since: Long): Long = (System.nanoTime() - since) / 1000000
  private def bytes(text: String): Int = text.getBytes(UTF_8).length
  private def size(root: Path): Long = Using.resource(Files.walk(root))(_.iterator.asScala.filter(Files.isRegularFile(_)).map(Files.size).sum)
  private def msg(position: Int, text: String): Message = Message(s"m$position", None, if (position % 2 == 0) "user" else "assistant", text, None, position + 1)
  private def hit(position: Int): MessageSearchHit = MessageSearchHit(s"m$position", position)
  private def heavy(position: Int): Boolean = position >= DenseCount && position < DenseCount + Page
  private def sparse(position: Int): Boolean = position % SparseStep == 0

  private final class Plant(storage: MongoStorage, base: IngestRequest) {
    private val bounds = Limits.production.unit
    private val limits = ContentLimits.production
    private val random = new Random(12122026L)
    private val corpus = {
      val words = Vector("query", "record", "frame", "method", "Stream", "result", "process", "assertions", "model", "execution", "worker",
        "notes", "metadata", "value", "Time", "limit", "position", "projection", "checkout", "test", "log", "source", "writes", "document")
      val built = new StringBuilder(BodyBytes + words.map(_.length).max)
      while (built.length < BodyBytes) built.append(words(random.nextInt(words.size))).append(' ')
      built.result()
    }
    private def fill(builder: StringBuilder, wanted: Int): Unit = {
      while (builder.length < wanted) {
        val from = random.nextInt(corpus.length)
        val until = from + math.min(wanted - builder.length, corpus.length - from)
        builder.append(corpus.substring(from, until))
      }
    }
    private def target(): List[Message] = {
      def weight(position: Int): Int = if (heavy(position)) 0 else 1 + position % 37
      def long(position: Int): Int = if (position == DenseCount) 10 * 1024 * 1024 else limits.foldBytes * (2 + position % 5)
      val weights = (0 until TargetMessages).iterator.map(weight).sum
      val remaining = TargetBytes - (DenseCount until DenseCount + Page).iterator.map(long).sum
      var assigned = 0
      (0 until TargetMessages).iterator.map { position =>
        val length = if (heavy(position)) long(position) else if (position == TargetMessages - 1) TargetBytes - assigned else (remaining.toLong * weight(position) / weights).toInt
        assigned += length
        val text = new StringBuilder(length)
        if (position < DenseCount) text.append(Dense)
        if (sparse(position)) text.append(Sparse)
        if (position == TargetMessages - 1) text.append(Final).append(Heavy)
        if (heavy(position)) {
          val step = limits.foldBytes / 2
          while (text.length + Heavy.length <= length) { text.append(Heavy); fill(text, math.min(length, text.length + step - Heavy.length)) }
        }
        fill(text, length)
        require(text.length == length)
        msg(position, text.result())
      }.toList
    }
    private def background(number: Int): List[Message] = {
      val percentile = number % 100
      val count = if (percentile < 35) 12 else if (percentile < 70) 33 else if (percentile < 90) 140 else if (percentile < 99) 600 else 1500
      List.tabulate(count) { position =>
        val length = 220 + random.nextInt(6560)
        val text = new StringBuilder(length)
        // Unrelated sources contain the same literals: a scan outside the pin would have visible wrong hits.
        text.append(Heavy).append(Final).append(Sparse).append(Dense)
        fill(text, length)
        msg(position, text.result())
      }
    }
    private def identity(id: UUID): SourceIdentity = base.source.copy(collectorNamespace = "find-measurement", producerSessionId = id.toString)
    private def row(collection: Collection, document: BsonDocument): Written = Written(collection, document, ContentRows.size(document))
    private def seed(id: UUID, owner: String, request: IngestRequest): Iterator[Written] = {
      val transcript = Cut.separated(id, View.revision, None, SnapshotProjection(request), limits)
      val source = StoredSource(id, owner, Wire.hash(Wire.canonical(Wire.encode(SourceIdentity.codecJson, request.source))), View.revision, false,
        request.source.producerSessionId, request.source.subagentId, None)
      transcript.transcript() ++ Iterator(row(Revisions.collection, Revisions.document(transcript.native.revision)), row(Sources.collection, Sources.document(source)))
    }
    private def request(id: UUID, messages: List[Message]): IngestRequest = base.copy(requestId = id, source = identity(id), messages = messages, files = Nil)
    private def put(sources: Iterator[(UUID, String, IngestRequest)]): Planted = {
      var (sourceCount, messages, text, pieces, folds, bson) = (0, 0L, 0L, 0L, 0L, 0L)
      val rows = sources.flatMap { (id, owner, request) =>
        sourceCount += 1
        messages += request.messages.size
        text += request.messages.iterator.map(message => bytes(SnapshotProjection.text(message.text)).toLong).sum
        seed(id, owner, request)
      }.buffered
      while (rows.hasNext) {
        val batch = Ingest.batch(rows, bounds.documents, bounds.indexEntries, limits.unitBytes)
        bounds.admit(batch.size.toLong, Ingest.entries(batch))
        require(Ingest.bytes(batch) <= limits.unitBytes)
        val (heads, content) = batch.partition(_.collection == Sources.collection)
        require(heads.size <= limits.insertDocuments && Ingest.bytes(heads) <= limits.insertBytes && heads.forall(_.bytes <= MongoStore.DocumentBytes))
        storage.writing { unit =>
          Ingest.insert(unit, content, limits)
          if (heads.nonEmpty) Sources.collection.in(unit).insertAll(heads.map(_.document))
        }
        batch.foreach { row =>
          bson += row.bytes
          if (row.collection == Pieces.collection) { pieces += 1; folds += bytes(row.document.getString("fold").getValue) }
        }
      }
      Planted(sourceCount, messages, text, pieces, folds, bson)
    }
    def largest(): Planted = put(Iterator.single((Target, Owner, request(Target, target()))))
    def group(numbers: Range): Planted = put(numbers.iterator.map { number =>
      val id = new UUID(0L, number.toLong)
      (id, if (number % 80 == 0) Other else Owner, request(id, background(number)))
    })
    /** A probe actually ingested and the same transcript cut by the bulk path. Check values and literal results,
      * including text that expands on projection and a fold spread over several pieces. */
    def validate(): Unit = {
      val id = new UUID(0L, Long.MaxValue)
      val probe = request(id, List(msg(0, "İ \u0000 $fold"), msg(1, "A" * (limits.foldBytes + 1) + " probe"), msg(2, "")))
      val header = """{"type":"session","id":"probe","version":3}"""
      val records = probe.messages.map(message => Json.obj("type" -> Json.fromString("message"), "id" -> Json.fromString(message.id), "text" -> Json.fromString(message.text)).noSpaces)
      val raw = (header :: records).mkString("", "\n", "\n")
      val digest = Wire.hash(raw)
      val real = storage.ingest(Other, probe.copy(requestId = UUID.randomUUID(), source = probe.source.copy(producerSessionId = "real-probe"),
        files = List(RawFile("session.jsonl", digest, raw)), digest = digest)).sessionId
      put(Iterator.single((id, Other, probe)))
      val pinned = storage.messages(Other, real, 0, probe.messages.size, Some(View)).messages
      require(pinned == storage.messages(Other, id, 0, probe.messages.size, Some(View)).messages, "bulk transcript differs from ingest")
      List("probe", "$fold", "İ", "\u0000", Absent).foreach { literal =>
        require(storage.searchSessionMessages(Other, real, View, literal, None, Page) == storage.searchSessionMessages(Other, id, View, literal, None, Page),
          s"bulk Find differs from ingest for $literal")
      }
    }
  }

  private final class Measure(fixture: MongoFixture) extends AutoCloseable {
    private val log = new StatementLog(fixture)
    private val client = MongoClients.create(fixture.db.server.uri)
    private val profile = client.getDatabase(fixture.db.name).getCollection("system.profile", classOf[BsonDocument])
    private val natural = new BsonDocument("$natural", new BsonInt32(1))
    private def number(row: BsonDocument, name: String): Option[Long] = Option(row.get(name)).map(_.asNumber.longValue)
    private def total(values: Vector[Option[Long]]): String =
      if (values.forall(_.isDefined)) values.flatten.sum.toString else "incomplete"
    private def reported(value: Option[Long]): String = value.fold("unreported")(_.toString)
    def apply(label: String, storage: MongoStorage, reader: String, view: ContentView, literal: String, cursor: Option[String], limit: Int,
        expected: List[MessageSearchHit], next: Boolean, mayExpire: Boolean): Option[SessionMessageSearchResult] = {
      var answer = Option.empty[SessionMessageSearchResult]
      var refused = Option.empty[String]
      var millis = 0.0
      var before = ""
      var after = ""
      val statements = log.during {
        before = load
        val start = System.nanoTime()
        try answer = Some(storage.searchSessionMessages(reader, Target, view, literal, cursor, limit))
        catch { case error: DomainError => refused = Some(error.code) }
        finally { millis = (System.nanoTime() - start) / 1e6; after = load }
      }
      val rows = profile.find().sort(natural).iterator()
      val kept = try rows.asScala.filter { row =>
        val collection = row.getString("ns").getValue.stripPrefix(fixture.db.name + ".")
        StatementLog.archiveCollection(collection) || collection == "ponygirls_store"
      }.toVector finally rows.close()
      require(kept.size == statements.size, "profile reports disagree on the statements of the read")
      // An interrupted query can omit examination counters; those fields are not measured zeroes.
      val keys = kept.map(number(_, "keysExamined"))
      val documents = kept.map(number(_, "docsExamined"))
      val returned = kept.map(number(_, "nreturned"))
      val responses = kept.map(number(_, "responseLength"))
      val physical = kept.map(row => Option(row.getDocument("storage", new BsonDocument()).getDocument("data", new BsonDocument())).flatMap(number(_, "bytesRead")))
      println(f"find $label: ${refused.getOrElse("ok")}; ${statements.count(!_.further)} statements + ${statements.count(_.further)} getMore, " +
        f"${total(keys)} keys, ${total(documents)} docs, ${total(returned)} rows, ${total(responses)} response bytes, $millis%.2f ms; load $before->$after")
      statements.zipWithIndex.foreach { (statement, index) =>
        val row = kept(index)
        val plan = statement.plan.fold("")(of => s" by $of")
        println(s"  ${statement.named}$plan (keys ${reported(keys(index))}, documents ${reported(documents(index))}, answered ${reported(returned(index))}); " +
          s"response=${reported(responses(index))} bytes, server=${number(row, "millis").fold("-")(_.toString)} ms, physical-read=${physical(index).fold("-")(_.toString)} bytes, " +
          s"bound=${statement.bound.fold("-")(_.toString)} ms, error=${number(row, "errCode").fold("-")(_.toString)}")
      }
      if (reader == Denied) require(refused.contains("not-found") && !statements.exists(_.collection == Pieces.collection.name))
      else if (answer.isEmpty) require(mayExpire && refused.contains("deadline"), s"$label unexpectedly refused: $refused")
      answer.foreach(found => require(found.view == view && found.hits == expected && found.nextCursor.nonEmpty == next, s"$label has unexpected answers: $found"))
      answer
    }
    def close(): Unit = try log.close() finally client.close()
  }

  private def start(fixture: MongoFixture, config: Config): MongoStorage = {
    val archive = fixture.storage(fixture.db.store(MongoLimits.production), config, Limits.production, UnitSeam.none)
    archive.start(ArchiveDeclaration.of(config, IndexProfileCatalog.current(config)), _ => ())
    archive
  }
  def main(arguments: Array[String]): Unit = {
    val sizes = arguments.toVector.map(_.toInt)
    require(sizes.nonEmpty && sizes.head > 1 && sizes == sizes.distinct.sorted)
    val config = Fixtures.config()
    MongoFixture(fixture => new Plant(start(fixture, config), Fixtures.snapshot()).validate())
    println("find probe: real ingest and bulk cut agree (3 messages, including Unicode, NUL, $fold and a multi-piece fold)")
    MongoFixture(fixture => run(fixture, config, sizes))
  }
  private def run(fixture: MongoFixture, config: Config, sizes: Vector[Int]): Unit = {
    val root = Path.of(sys.env("PONYGIRLS_OWNED_MONGODB_ROOT"))
    val archive = start(fixture, config)
    val plant = new Plant(archive, Fixtures.snapshot())
    val began = System.nanoTime()
    var total = plant.largest()
    var plantMillis = elapsed(began)
    require(total.messages == TargetMessages && total.text == TargetBytes)
    println(s"find target: $total; planted in $plantMillis ms, fixture disk ${size(root)} bytes; load $load")
    archive.writing(unit => JobDocs.put(unit, ActivityPlanting.queued(UUID.randomUUID(), Target, Owner, View.revision, config.profile, Fixed)))
    val claim = archive.claim(archive.knownProfiles, ClaimScope.Owner(Owner), 300).get
    val publication = new OutlinedRows(Outline.root(Target, pieces = 0, perPassage = 1, perWindow = 1, "Find fixture"),
      claim.runId, config.embedding.dimensions, config.indexing.metadataHorizonWindows, None, None)
    require(claim.sessionId == Target && archive.publishProblems(claim, publication))
    val published = archive.session(Owner, Target).view
    require(published.generationId.nonEmpty)
    val sparseHits = (0 until TargetMessages by SparseStep).map(hit).toList
    val heavyHits = (DenseCount until DenseCount + Page).map(hit).toList
    val last = hit(TargetMessages - 1)
    var running = true
    Using.resource(new Measure(fixture)) { measure =>
      sizes.foreach { wanted =>
        val start = System.nanoTime()
        val loadBefore = load
        while (running && total.sources < wanted) {
          val disk = size(root)
          if (plantMillis + elapsed(start) >= PlantTime.toMillis || disk + DiskRoom >= DiskBytes) running = false
          else {
            val count = total.sources
            total += plant.group(count until math.min(wanted, count + SourcesPerGroup))
            if (total.sources / ReportEvery > count / ReportEvery) {
              val millis = plantMillis + elapsed(start)
              println(s"find planting: $total; $millis ms, fixture disk $disk bytes before last group; load $load")
            }
          }
        }
        plantMillis += elapsed(start)
        val minority = (total.sources - 1) / 80
        println(s"find fixture requested=$wanted live=${total.sources}: $total; ${total.sources - minority} under $Owner, $minority under $Other; " +
          s"$plantMillis ms planting, fixture disk ${size(root)} bytes; load $loadBefore->$load")
        (1 to Samples).foreach { sample =>
          def read(name: String, literal: String, hits: List[MessageSearchHit], limit: Int = Page, cursor: Option[String] = None, view: ContentView = View,
              reader: String = Owner): Option[SessionMessageSearchResult] =
            measure(s"${total.sources}/$sample/$name", archive, reader, view, literal, cursor, limit, hits.take(limit), hits.size > limit, mayExpire = true)
          read("absent", Absent, Nil)
          read("final-hit", Final, List(last), view = published)
          read("short-dense", Dense, (0 until DenseCount).map(hit).toList)
          read("sparse", Sparse, sparseHits)
          val split = sparseHits.size / 2
          read("sparse-first", Sparse, sparseHits, limit = split).flatMap(_.nextCursor).foreach(cursor => read("sparse-tail", Sparse, sparseHits.drop(split), cursor = Some(cursor)))
          read("duplicate-heavy", Heavy, heavyHits :+ last).flatMap(_.nextCursor).foreach(cursor => read("continuation", Heavy, List(last), cursor = Some(cursor)))
          read("denied", Final, Nil, reader = Denied)
        }
        List(10.millis, 50.millis, 250.millis, 1.second).foreach { bound =>
          val runtime = fixture.db.store(MongoLimits.production)
          try {
            val bounded = fixture.storage(runtime, config, Limits.production.copy(content = ContentLimits.production.copy(admittedStatement = bound)), UnitSeam.none)
            measure(s"${total.sources}/scaled-${bound.toMillis}ms-absence", bounded, Owner, View, Absent, None, Page, Nil, next = false, mayExpire = true)
          } finally runtime.close()
        }
      }
    }
  }
}
