package chronicle.storage.clickhouse

import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.api.*
import java.nio.charset.StandardCharsets.UTF_8
import java.io.IOException
import java.nio.file.{FileVisitResult, Files, NoSuchFileException, Path, SimpleFileVisitor}
import java.nio.file.attribute.BasicFileAttributes
import java.util.UUID
import java.util.concurrent.{Callable, ExecutorService, Executors}
import ponygirls.clickhouse.WriteView
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*
import scala.util.Using

/** Bulk content fixture: regular staged rows and the control rows that name them, without the rest of an ingest. */
private[clickhouse] object FindPlanting {
  final case class Input(owner: String, id: UUID, request: IngestRequest, base: Option[StoredRevision])
  def install(storage: ClickHouseStorage, limits: StorageLimits, batch: Vector[Input], workers: Option[ExecutorService]): Vector[StoredRevision] = {
    val staged = storage.staging { staging =>
      val stages = batch.map { input => (() => Content.stage(staging, input.owner, input.id, input.base, None, input.request, limits, (_, _, _, _) => ())): Callable[StagedRevision] }
      workers.fold(stages.map(_.call()))(pool => pool.invokeAll(stages.asJava).asScala.toVector.map(_.get()))
    }
    storage.writing { view => batch.zip(staged).map { (input, content) =>
      name(view, limits, input, content)
    }}
  }
  private def name(view: WriteView, limits: StorageLimits, input: Input, staged: StagedRevision): StoredRevision = {
    val Input(owner, source, request, base) = input
    require(base.forall(_ => staged.extended), "planted append did not extend")
    staged.segment.foreach { of =>
      require(of.rawFiles.isEmpty, "raw files must be named by ingest")
      view.put(SegRow.row(StoredSegment(source, staged.epoch, of.number, of.first, of.messages, of.raw, of.firstRecord, of.records, of.fragments,
        of.stages.map(_.fold("")(view.record)))))
    }
    val next = request.expectedRevision + 1
    val revision = StoredRevision(source, next, UUID.randomUUID(), staged.epoch, staged.segments, staged.messages, staged.records,
      staged.messageBytes, staged.fragments, staged.files, staged.chain, staged.rawState, staged.messageTime, RevRow.described(request),
      Wire.parse(EpochWriter.envelope(request)))
    val row = RevRow.row(revision)
    require(Measure.of(row) <= limits.rowBytes, "planted revision exceeds the row bound")
    view.put(row)
    val key = Wire.hash(Wire.canonical(Wire.encode(SourceIdentity.codecJson, request.source)))
    if (base.isEmpty) {
      view.put(SourceRow.row(owner, key, source))
      view.put(ProducerRow.row(owner, source, request.source))
    }
    view.put(SrcRow.row(StoredSource(source, owner, key, next, staged.epoch, None, tombstone = false)))
    val metadataStage = staged.metadata.fold("") {
      case MetadataFragments.Fresh(stage) => view.record(stage)
      case MetadataFragments.Kept(stage) => stage
    }
    view.put(SrcByRow.row(HeadDescription(owner, source, next, staged.messages, staged.messageTime, metadataStage)))
    revision
  }
  def message(position: Int, text: String): Message =
    Message(s"m$position", None, if (position % 2 == 0) "user" else "assistant", text, None, position + 1)
  def request(template: IngestRequest, id: UUID, messages: List[Message], base: Option[StoredRevision], appendable: Boolean): IngestRequest = {
    val empty = RawFile("session.jsonl", Wire.hash(""), "")
    template.copy(requestId = UUID.randomUUID(), source = SourceIdentity(id.toString, "native", SourceFormat.Pi, id.toString, None),
      expectedRevision = base.fold(0)(_.revision), digest = empty.sha256, files = Option.when(appendable)(empty).toList, messages = messages)
  }
}

/** Measure Find through the serving storage port; the runner supplies and removes its only database. */
object ClickHouseFindMeasurement {
  private val LargestMessages = 54416
  private val LargestBytes = 150657426L
  private val BackgroundPerCommit = 64
  private val ProgressEvery = BackgroundPerCommit * 8
  private val StagingWorkers = 4
  private val PlantingLimit = 40.minutes
  private val DiskLimit = 30L * 1024 * 1024 * 1024
  private val Dense = "~"
  private val Sparse = "¿ir?"
  private val Final = "é!?"
  private val Absent = "missing ⊘%/"
  private val SparseAt = List(0, LargestMessages / 3, 2 * LargestMessages / 3, LargestMessages - 1)
  private val MessageTable = ChronicleTables.Messages.name

  private def bytes(text: String): Int = text.getBytes(UTF_8).length
  private def load: String = Files.readString(Path.of("/proc/loadavg")).takeWhile(_ != ' ')
  private def ms(nanos: Long): Long = nanos / 1000000L
  private def uuid(number: Int): UUID = new UUID(0L, number.toLong)
  private case class Shape(sessions: Int, messages: Long, textBytes: Long) {
    def plus(other: Shape): Shape = Shape(sessions + other.sessions, messages + other.messages, textBytes + other.textBytes)
  }
  // Generate deterministic ASCII text with varied words, code-like material and lines, rather than a repeated byte.
  // The byte marker in each target message is accounted for separately, including Unicode's multibyte encodings.
  private class Texts {
    private val PoolSize = 1024 * 1024
    private val dictionary = "then update test branch query restore source output build start model verify error text method report selected rename ensure file this that assistant user change memory done continue analysis run command return filter previous elapsed check table revision snapshot version fixture buffer page postgres clickhouse store expected message search decode summary".split(' ')
    private val bank = {
      val rng = new java.util.Random(570177L)
      val text = new java.lang.StringBuilder(PoolSize + 128)
      while (text.length < PoolSize) {
        text.append(dictionary(rng.nextInt(dictionary.length))).append(' ')
        if (rng.nextInt(16) == 0) text.append("[error/trace/").append(rng.nextInt(100000)).append("]\n")
      }
      text.substring(0, PoolSize)
    }
    def body(source: Int, position: Int, length: Int): String = {
      require(length >= 0 && length < PoolSize, "measurement text does not fit its source bank")
      val random = new java.util.Random(source.toLong * 104729 + position.toLong * 50821)
      val from = random.nextInt(PoolSize - length)
      bank.substring(from, from + length)
    }
    def target(position: Int): String = {
      val average = (LargestBytes / LargestMessages).toInt
      val variation = new java.util.Random(position.toLong / 2L).nextInt(average - 128)
      val delta = if (position % 2 == 0) variation else -variation
      val size = average + delta + (if (position < LargestBytes % LargestMessages) 1 else 0)
      val marker = Dense + (if (SparseAt.contains(position)) "¿IR?" else "") + (if (position == LargestMessages - 1) "É!?" else "")
      body(0, position, size - bytes(marker)) + marker
    }
    def background(index: Int): List[Message] = {
      val band = Math.floorMod(index * 37, 100)
      val (count, average) = if (band < 55) (33, 4800) else if (band < 89) (83, 3600) else if (band < 94) (250, 3350)
        else if (band < 99) (760, 3120) else (1663, 3120)
      List.tabulate(count) { position =>
        val variance = new java.util.Random(index.toLong * 191L + position / 2).nextInt(average - 128)
        val length = average + (if (position % 2 == 0) variance else -variance)
        val marker = if (position == 0) "¿IR?É!?~" else ""
        FindPlanting.message(position, body(index + 1, position, length - bytes(marker)) + marker)
      }
    }
  }

  private def claimedGeneration(storage: ClickHouseStorage, profile: String, revision: StoredRevision): ContentView = {
    storage.writing { view =>
      val target = view.get(TargetRow.kind.name, TargetRow.kind.key("a")).map(TargetRow.value).get._2
      val indexing = OwnerAccess.indexing(view, "a", storage.indexingPolicy)
      require(target.profile == profile && indexing.allowed, "synthetic target cannot be published")
      JobRows.queued(view, StoredJob(UUID.randomUUID(), revision.source, "a", revision.revision, target.profile, JobState.Queued, 0L,
        UUID.randomUUID(), 0, None, None, None, 0, None, indexing.epoch, target.epoch, Some(ClickHouseJobTimes.fromMillis(view.stamp)), Some(false), 0))
    }
    val claim = storage.claim(Set(profile), ClaimScope.Owner("a"), 300, LargeJobs.Admitted).get
    require(claim.sessionId == revision.source && claim.revision == revision.revision, "claimed a different revision")
    require(storage.publishProblems(claim, ProblemsPublication.rows(TestPublications.from(claim, Nil))), "target publication did not land")
    val result = storage.session("a", revision.source).view
    require(result.revision == revision.revision && result.generationId.nonEmpty, "target published view is not selected")
    result
  }

  private def crossCheck(storage: ClickHouseStorage, input: IngestRequest): Shape = {
    val id = uuid(Int.MaxValue)
    val known = List("aÉ!?", "ordinary text", "b¿IR? with É!?", "a¿IR?")
    val messages = known.zipWithIndex.map((text, i) => FindPlanting.message(i, text))
    val raw = "{\"type\":\"session\",\"id\":\"s\"}\n" + messages.map(message => Wire.encode(Message.codecJson, message).noSpaces).mkString("", "\n", "\n")
    val file = RawFile("session.jsonl", Wire.hash(raw), raw)
    val request = FindPlanting.request(input, id, messages, None, false).copy(digest = file.sha256, files = List(file))
    val real = storage.ingest("c", request)
    val view = ContentView(real.revision, None)
    List(Final -> List(0, 2), Sparse -> List(2, 3), Absent -> Nil).foreach { (literal, positions) =>
      val hits = positions.map(i => MessageSearchHit(messages(i).id, i))
      val found = storage.searchSessionMessages("c", real.sessionId, view, literal, None, 100)
      require(found.hits == hits && found.nextCursor.isEmpty, "real ingest cross-check did not match")
    }
    Shape(1, messages.size.toLong, known.map(bytes).sum.toLong)
  }

  def main(args: Array[String]): Unit = {
    val (workers, sizeArgs) = args.toList match {
      case "--serial" :: sizes => 1 -> sizes
      case sizes => StagingWorkers -> sizes
    }
    val sizes = sizeArgs.map(_.toInt)
    require(sizes.size >= 2 && sizes.head >= 2 && sizes.zip(sizes.drop(1)).forall((low, high) => low < high) && sizes.last <= 24000,
      "give increasing archive sizes, at least two, at most 24000")
    ClickHouseFixture { fixture => Using.resource(Executors.newFixedThreadPool(workers)) { pool =>
      val root = Path.of(sys.env("PONYGIRLS_OWNED_CLICKHOUSE_ROOT")).toRealPath()
      require(Path.of(System.getProperty("java.io.tmpdir")).toRealPath().startsWith(root), "set java.io.tmpdir to the owned fixture directory")
      val config = Fixtures.config()
      var wire: MeasuredWire = null
      val storage = fixture.storage(fixture.over(inner => { wire = new MeasuredWire(inner); wire }), config)
      wire.capturing = false
      storage.start(ArchiveDeclaration.of(config, IndexProfileCatalog.current(config)), _ => ())
      val template = Fixtures.snapshot()
      val began = System.nanoTime()
      println(s"find fixture: $workers staging workers, $BackgroundPerCommit sessions at most in one naming unit")
      val texts = new Texts
      val target = uuid(0)
      val messages = List.tabulate(LargestMessages)(i => FindPlanting.message(i, texts.target(i)))
      val targetBytes = messages.iterator.map(message => bytes(message.text).toLong).sum
      require(targetBytes == LargestBytes, "target text bytes differ from fixture size")
      println(s"find no-hit scope: all ${messages.size} target folds ($targetBytes UTF-8 bytes of message text); the HTTP read_bytes counter is not the text volume searched")
      val limits = fixture.limits
      val last = List(LargestMessages / 3, 2 * LargestMessages / 3, LargestMessages).foldLeft(Option.empty[StoredRevision]) { (base, count) =>
        val req = FindPlanting.request(template, target, messages.take(count), base, true)
        Some(FindPlanting.install(storage, limits, Vector(FindPlanting.Input("a", target, req, base)), None).head)
      }.get
      val generation = claimedGeneration(storage, config.profile, last)
      var shape = Shape(1, LargestMessages, targetBytes).plus(crossCheck(storage, template))
      var otherOwners = 1
      var index = 0
      var plantingNanos = System.nanoTime() - began
      def diskBytes: Long = {
        val block = Files.getFileStore(root).getBlockSize()
        var total = 0L
        // Merges remove files between visiting their parent and statting them. Count each file seen (including
        // temporary and inactive parts), rounded to a block, without following symlinks or retrying a walk.
        Files.walkFileTree(root, new SimpleFileVisitor[Path] {
          override def visitFile(file: Path, attributes: BasicFileAttributes): FileVisitResult = {
            if (attributes.isRegularFile) total = Math.addExact(total, (attributes.size() + block - 1L) / block * block)
            FileVisitResult.CONTINUE
          }
          override def visitFileFailed(file: Path, error: IOException): FileVisitResult = error match {
            case _: NoSuchFileException if file != root => FileVisitResult.CONTINUE
            case _ => throw error
          }
        })
        total
      }
      var disk = diskBytes
      var halted = false
      for (size <- sizes if !halted) {
        val start = System.nanoTime()
        val until = start + (PlantingLimit.toNanos - plantingNanos).max(0L)
        while (shape.sessions < size && !halted) {
          val batch = math.min(BackgroundPerCommit, size - shape.sessions)
          // A complete group's conservative uncompressed allowance; do not start a group with no room for it.
          val group = Vector.tabulate(batch) { offset =>
            val n = index + offset
            val owner = if (n % 80 == 0) "b" else "a"
            val id = uuid(n + 1)
            FindPlanting.Input(owner, id, FindPlanting.request(template, id, texts.background(n), None, false), None)
          }
          val count = group.iterator.map(_.request.messages.size.toLong).sum
          val text = group.iterator.flatMap(_.request.messages).map(message => bytes(message.text).toLong).sum
          val room = 5L * text + 2048L * count
          if (System.nanoTime() >= until || disk + room >= DiskLimit) halted = true
          else {
            FindPlanting.install(storage, limits, group, Some(pool))
            val crossed = index == 0 || (index + batch) / ProgressEvery > index / ProgressEvery
            shape = shape.plus(Shape(batch, count, text)); index += batch
            otherOwners += group.count(_.owner != "a")
            disk = diskBytes
            if (crossed)
              println(s"find planting: $shape, disk=$disk bytes, planting_ms=${ms(plantingNanos + System.nanoTime() - start)}, load=$load")
          }
        }
        plantingNanos += System.nanoTime() - start
        val physical = fixture.db.rows(s"SELECT toUInt64(count()) AS parts, toUInt64(sum(rows)) AS rows FROM system.parts WHERE active AND database = currentDatabase() AND table = '$MessageTable'").head
        require(physical.whole("rows") == shape.messages, "planted and stored message counts differ")
        println(s"find checkpoint: requested=$size planted=$shape outside_owner_a=$otherOwners message_parts=${physical.whole("parts")} disk=$disk bytes planting_ms=${ms(plantingNanos)} halted=$halted load=$load")
        measure(storage, wire, target, List("source" -> ContentView(last.revision, None), "published" -> generation))
      }
    }}
  }

  private def measure(storage: ClickHouseStorage, wire: MeasuredWire, target: UUID, pins: List[(String, ContentView)]): Unit = {
    val admitted = ReadBudget.admitted(ReadAdmission.unlimited)
    def measured[A](name: String)(read: => A): A = {
      wire.clear(); wire.capturing = true
      val before = load
      val start = System.nanoTime()
      try read finally {
        val elapsed = ms(System.nanoTime() - start)
        wire.capturing = false
        println(s"find read: $name elapsed_ms=$elapsed load=$before/$load")
        wire.sent.zipWithIndex.foreach { (s, i) =>
          val name = if (i > 0 && s.name == "opening read") "epoch opening read" else s.name
          println(s"  $name: read_rows=${s.readRows} read_bytes=${s.readBytes} response=${s.answered} elapsed_ms=${ms(s.nanos)} bound=${s.bound} status=${s.status} code=${s.code.getOrElse("-")}")
        }
      }
    }
    for ((name, view) <- pins) {
      def read(label: String, needle: String, matches: List[Int], limit: Int, after: Option[String] = None): SessionMessageSearchResult =
        measured(s"$name/$label") {
          val page = storage.searchSessionMessages("a", target, view, needle, after, limit, admitted)
          require(page.view == view && page.hits == matches.take(limit).map(i => MessageSearchHit(s"m$i", i)) && page.nextCursor.nonEmpty == (matches.size > limit),
            s"$name/$label returned a wrong page")
          page
        }
      read("no-hit first touch", Absent, Nil, 100)
      read("no-hit repeat", Absent, Nil, 100)
      read("last hit", Final, List(LargestMessages - 1), 100)
      read("sparse wide", Sparse, SparseAt, 100)
      val sparse = read("sparse first", Sparse, SparseAt, 2)
      read("sparse next", Sparse, SparseAt.drop(2), 2, sparse.nextCursor)
      val dense = read("short dense first", Dense, (0 to 100).toList, 100)
      read("short dense next", Dense, (100 to 200).toList, 100, dense.nextCursor)
      // Prove the whole refusal at the byte frontier, including the lookahead locator.
      val charges = scala.collection.mutable.ListBuffer.empty[Long]
      val budget = ReadBudget.admitted(new ReadAdmission { def consume(bytes: Long): Unit = { charges += bytes; () } })
      storage.searchSessionMessages("a", target, view, Sparse, None, 2, budget)
      val exact = charges.sum
      measured(s"$name/budget exactly $exact") {
        require(storage.searchSessionMessages("a", target, view, Sparse, None, 2, ReadBudget.admitted(ReadAdmission.limited(exact).unsafeRunSync())) == sparse,
          "the exact budget changed the answer")
      }
      measured(s"$name/budget one byte short (${exact - 1})") {
        try {
          storage.searchSessionMessages("a", target, view, Sparse, None, 2, ReadBudget.admitted(ReadAdmission.limited(exact - 1).unsafeRunSync()))
          throw new IllegalStateException("a byte-short budget returned a page")
        } catch { case error: DomainError if error.code == "read-budget" => println(s"  refusal: ${error.code}") }
      }
      require(!wire.sent.exists(_.name == "statement: ids of a page"), "an id travelled before the rejected charge")
    }
  }
}
