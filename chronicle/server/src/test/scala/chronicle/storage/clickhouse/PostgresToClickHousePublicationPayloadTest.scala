package chronicle.storage.clickhouse

import cats.effect.{IO, Resource}
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import chronicle.*
import chronicle.PublicationFixtures.*
import chronicle.api.PassageSourceSpan
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.{Kind as Logical, *}
import chronicle.storage.transfer.TransferPairSupport.*
import com.sun.net.httpserver.HttpServer
import java.net.{InetSocketAddress, URI, URLDecoder}
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{Files, Path}
import java.util.UUID
import scala.jdk.CollectionConverters.*
import scala.util.Using
import ponygirls.clickhouse.{ClickHouseEngine, EngineConfig, Engines, Fault, HttpWire, ReadLimits, RuntimeInventory as Physical, Wire as NativeWire, WireAnswer, WireRequest}

final class PostgresToClickHousePublicationPayloadTest extends munit.FunSuite {
  override val munitTimeout = ClickHouseAdapter.LegBound

  test("an owned product-written slice keeps historical passages, Context and opening windows across native recovery") {
    ClickHouseTransferPublicationPayloadPair.joinedHistory()
  }

  test("a Context-only publication reopens on its real parents within a finite native answer budget") {
    ClickHouseTransferPublicationPayloadPair.joinedContext()
  }

  test("a ninth keyed archive record refuses the whole manifest before reservation") {
    ClickHouseTransferPublicationPayloadPair.excessKeys()
  }

  test("a Context-only publication reaches Ready with a small native answer budget") {
    ClickHouseTransferPublicationPayloadPair.smallAnswer()
  }
}

private[clickhouse] object ClickHouseTransferPublicationPayloadPair extends munit.Assertions {
  final case class Shape(first: List[chronicle.api.Message], second: List[chronicle.api.Message], payloadRows: Int)
  private val crossing = "a " * (ProblemPassages.maximumSourceJsonBytes / 2)
  private val beforeCut = List(message("n0-first", 0, "first"), context(1), message("n2-second", 2, "second"),
    message("k3-second", 3, crossing), context(4), message("k5-second", 5, "second ends here"))
  val Small = Shape(beforeCut, beforeCut ++ List(message("w6-second", 6, "appended"), context(7)), 14)
  val Cap = Shape(long(93, 16), long(95, 16), ClickHouseTransferPublicationPayloadProof.CensusRows)
  private val payloadKinds = ClickHouseTransferPublicationPayloadRows.lanes.map(_._1)
  private val isolatedKinds = Authority ++ Vector(Logical.Adoption, Logical.Space, Logical.Profile, Logical.OwnerTarget,
    Logical.Source, Logical.Revision, Logical.Origin, Logical.Job, Logical.Generation, Logical.Interval) ++ payloadKinds :+ Logical.ValueBlock
  private def directory: Resource[IO, Path] = Resource.make(IO.blocking(Files.createTempDirectory("chronicle-payload-pair"))) { p =>
    IO.blocking(Using.resource(Files.walk(p))(_.iterator().asScala.toVector.reverse.foreach(Files.delete)))
  }
  private def drain(view: ExportView, kind: Logical, bounds: Bounds): IO[Vector[Record]] = {
    def loop(at: Option[Cursor], acc: Vector[Record], left: Int): IO[Vector[Record]] = IO.defer {
      assert(left > 0)
      view.page(kind, at).flatMap { page =>
        page.check(kind, at, view.witness.snapshot, bounds)
        val all = acc ++ page.records
        page.next.fold(IO.pure(all))(next => loop(Some(next), all, left - 1))
      }
    }
    loop(None, Vector.empty, 256)
  }
  private def slice(read: PostgresTransferPreparation, included: Vector[Logical]): StoreExport = new StoreExport {
    def exporting[A](bounds: Bounds)(work: ExportView => IO[A]): IO[A] = read.requireUnchanged *> work(new ExportView {
      val witness = ExportWitness.Source(read.frozen)
      def requireUnchanged: IO[Unit] = read.requireUnchanged
      def validateClosure: IO[Unit] = read.requireUnchanged
      def fileWindow(file: FileId, offset: Long, length: Int): IO[Bytes] = read.fileWindow(file, offset, length)
      def page(kind: Logical, after: Option[Cursor]): IO[Page] =
        if (included.contains(kind)) read.page(kind, after, bounds) else IO.pure(Page(Vector.empty, None))
    })
  }
  private final class Joined(source: Inputs, cfg: EngineConfig, physical: Physical) {
    private val binding = source.binding
    private val archive = new ClickHouseTransferArchiveImport(physical, cfg, Wide)
    private val extensions = Vector(new ClickHouseTransferRegistryImport(source.declaration, cfg, Wide), archive,
      new ClickHouseTransferUploadsImport(cfg, Wide), new ClickHouseTransferWorkQueueImport(source.declaration, cfg, Wide),
      new ClickHouseTransferPublicationCoreImport(cfg, Wide), new ClickHouseTransferPublicationPayload(cfg, Wide))
    val included: Vector[Logical] = (Authority ++ extensions.flatMap(_.kinds) :+ Logical.ValueBlock).distinct.sortBy(_.id)
    def opened(engine: ClickHouseEngine): ClickHouseTransfer = new ClickHouseTransfer(engine, physical, cfg, source.declaration,
      binding.placement, binding.accountKeyIdentity, binding.adoption, binding.policy, Wide, extensions)
    def reportArchive(data: Slice): Unit = {
      val keyed = data.rows(Logical.RecordKey).collect { case k: Record.RecordKey => k }
      val byOrigin = keyed.groupBy(_.origin)
      val groupFrames = byOrigin.values.map(_.iterator.map(k => ClickHouseTransferStage.prepare(k, data.reservation.binding, _ => archive).frameBytes).sum)
      val raw = data.rows(Logical.Origin).collect { case o: Record.Origin => o.recordEnd -> byOrigin.getOrElse(o.id, Vector.empty).size }
      val fileBytes = data.rows(Logical.File).collect { case file: Record.File => file.length.length }.sum
      println(s"real Archive: (raw frontier, keyed group) $raw, peak group frame bytes ${groupFrames.maxOption.getOrElse(0L)}, raw file bytes $fileBytes")
    }
  }
  private def capture(read: PostgresTransferPreparation, included: Vector[Logical]): IO[Slice] = for {
    _ <- read.prepareForSeal(Wide, Single)
    view = slice(read, included)
    rows <- view.exporting(Single)(v => included.traverse(k => drain(v, k, Single).map(k -> _)).map(_.toMap))
    manifest <- view.exporting(Wide)(ExportView.scan(_, Wide))
  } yield Slice(view, manifest, Reservation(read.frozen, manifest.root), rows)

  private def reportCapacity(engine: ClickHouseEngine): IO[Unit] = engine.read { view =>
    import ClickHouseTransferRows.{given, *}
    val row = lookup(view, State, Capacity)
    val capacity = unpack[Map[String, Peak]](row.body)
    val peaks = capacity.toVector.sortBy(_._1)
    println(s"admission charges: capacity row ${Measure.of(row)} bytes, " +
      s"max step ${peaks.maxBy(_._2.bytes)._1} ${peaks.map(_._2.bytes).max} bytes, " +
      s"max read ${peaks.maxBy(_._2.readBytes)._1} ${peaks.map(_._2.readBytes).max} bytes, " +
      s"Archive inserts ${capacity.get(Logical.Revision.toString).toVector.flatMap(_.tables.toVector.sortBy(_._1)).map { (name, b) => (name, b.rows, b.bytes, b.largest, b.intent) }}")
  }

  private def elapsed(from: Long): Double = (System.nanoTime() - from) / 1e9
  private def load: String = Using.resource(scala.io.Source.fromFile("/proc/loadavg"))(_.mkString.takeWhile(_ != ' '))
  private final class ScanMeter(inner: NativeWire) extends NativeWire {
    private var peaks = Map.empty[String, (Long, Long)]
    private var peakAnswer = 0
    def seen: Map[String, (Long, Long)] = synchronized(peaks)
    def answerBytes: Int = synchronized(peakAnswer)
    def send(request: WireRequest): WireAnswer = {
      val answer = inner.send(request)
      synchronized { peakAnswer = peakAnswer.max(answer.body.length) }
      val sql = ClickHouseFixture.text(request)
      val name = if (sql.contains(" AS p_stage")) Some("named physical") else if (sql.contains(" AS pkey")) Some("control inventory") else None
      for (label <- name; header <- answer.summary; json <- io.circe.parser.parse(header).toOption) {
        def n(k: String) = json.hcursor.get[String](k).toOption.flatMap(_.toLongOption).getOrElse(0L)
        synchronized {
          val (rows, bytes) = peaks.getOrElse(label, (0L, 0L))
          peaks = peaks.updated(label, (rows.max(n("read_rows")), bytes.max(n("read_bytes"))))
        }
      }
      answer
    }
  }
  private def footprint(f: ClickHouseFixture): Long = f.db.rows("SELECT sum(bytes_on_disk) AS bytes FROM system.parts WHERE database=currentDatabase() AND active").head.whole("bytes")

  def joinedHistory(): Unit = run(Small, withRealParents = true)
  // The runMain census probe measures Payload in isolation, above the joined Archive envelope.
  def run(shape: Shape): Unit = run(shape, withRealParents = false)

  private def run(shape: Shape, withRealParents: Boolean): Unit = {
    val startedAt = System.nanoTime()
    println(s"payload pair: ${shape.payloadRows} rows, starting load $load")
    postgres { initial =>
      val config = initial.copy(indexing = initial.indexing.copy(incrementalPublication = true))
      started(config) { db =>
        val pg = new PostgresArchive(db, config)
        // A retained opening larger than one window, written through the PG publication port. The final description,
        // original positions and the decision's scope are unchanged. This synthetic history tests opaque UTF-8 bytes.
        val original = "a" * (BlockBytes + 1) + "😀\\\n"
        // The first passage closes before the cut and uses the highest wire UUID to make span order differ
        // from physical passage ordinal order, independent of the worker's randomly chosen namespace.
        val firstPassage = new UUID(-1L, -1L)
        val archive = new ForwardingArchive(pg) {
          override def publishProblems(claim: Claim, rows: ProblemRows): Boolean = pg.publishProblems(claim, new ProblemRows {
            def parent: Option[PublicationParent] = rows.parent
            private var replaced = Option.empty[UUID]
            private var sentOpening = false
            def passages(from: Int)(write: (Int, ProblemRows.Passages) => Unit): ProblemRows.Replayed = rows.passages(from) { (step, batch) =>
              def changed(p: ProblemPassages.Passage, initial: String) = if (p.ordinal == 0) {
                replaced = Some(p.id)
                p.copy(id = firstPassage, initialSummary = initial)
              } else p
              // The worker can omit a separate opening when a passage opens and closes in one step.
              // Supply both notifications to the actual PG writer so its insert keeps A before updating to B.
              val opening = if (sentOpening || batch.opened.exists(_.ordinal == 0)) batch.opened
                else batch.opened ++ batch.closed.filter(_.ordinal == 0)
              val opened = opening.map(changed(_, original))
              sentOpening ||= opened.exists(_.ordinal == 0)
              val closed = batch.closed.map(p => changed(p, p.summary))
              val spans = batch.spans.map(s => if (replaced.contains(s.passageId)) s.copy(passageId = firstPassage) else s)
              write(step, batch.copy(opened = opened, closed = closed, spans = spans))
            }
            def pieces(from: Int, stored: ProblemRows.Stored)(write: (Int, Vector[ProblemRows.Piece]) => Unit): Unit = rows.pieces(from, stored)(write)
          })
        }
        val worker = ModelFixtures.worker(archive, new Scripted, new Vectors, config, new WorkerLog().logger)
        // The child reclassifies the last window only: the carried passage keeps its earlier spans,
        // and actual Context has no passage or span row of its own.
        val first = shape.first
        val second = shape.second
        val create = request(first)
        val receipt = pg.ingest("a", create)
        assert(worker.once.unsafeRunSync())
        val historical = pg.session("a", receipt.sessionId).view
        pg.ingest("a", request(second, Some(create.source), 1))
        assert(worker.once.unsafeRunSync())
        val head = pg.session("a", receipt.sessionId).view
        assertNotEquals(head.generationId, historical.generationId)
        val pins = Vector(historical -> first, head -> second)
        val observed = pins.map { (view, messages) =>
          val ps = pg.passages("a", receipt.sessionId, 0, 100, Some(view)).passages
          val ss = ps.map(p => p.id -> pg.passageSpans("a", receipt.sessionId, p.id, 0, 100, Some(view)).spans).toMap
          val cs = messages.zipWithIndex.collect { case (m, n) if m.id.startsWith("c") => PassageSourceSpan(m.id, n, 0, m.text.getBytes(UTF_8).length) }
          (view, ps, ss, cs)
        }
        db.transaction(c => Sql.exec(c, "UPDATE ch_jobs SET waiting_since=date_trunc('milliseconds',waiting_since)"))
        val source = inputs(config, db)
        val binding = source.binding
        ClickHouseFixture { f =>
          val cfg = Engines.config(f.db, Engines.Units)
          val physical = new Physical(f.db.direct, f.db.name, Engines.Units)
          val joined = new Joined(source, cfg, physical)
          def opened(engine: ClickHouseEngine): StoreImport = if (withRealParents) joined.opened(engine) else {
            val extensions = Vector(new ClickHouseTransferRegistryImport(source.declaration, cfg, Wide)) ++ ClickHouseTransferPublicationPayloadParents(cfg, Wide)
            new ClickHouseTransfer(engine, physical, cfg, source.declaration, binding.placement,
              binding.accountKeyIdentity, binding.adoption, binding.policy, Wide, extensions)
          }
          val included = if (withRealParents) joined.included else isolatedKinds
          val fence = new PostgresTransferFence(db, binding)
          val fixture = for {
            tmp <- directory
            empty <- Resource.eval(pristine(opened(f.engine())))
            frozen <- Resource.eval(fence.freeze(FreezeRequest(FreezeId(UUID.randomUUID()), empty.head.target, Placement.Store)))
            read <- PostgresTransferPreparation.open(fence, frozen, tmp, db.profiles, config.indexingPolicy.defaultEnabled, None)
          } yield read
          fixture.use { read => for {
            captured <- capture(read, included)
            rows = captured.rows
            payload = payloadKinds.flatMap(rows)
            blocks = rows(Logical.ValueBlock).map(_.asInstanceOf[Record.ValueBlock])
            _ <- IO {
              assertEquals(payload.size, shape.payloadRows)
              val p = rows(Logical.Passage).collectFirst { case p: Record.Passage if p.origin == historical.generationId.get && p.position == 0 => p }.get
              assertEquals(blocks.map(b => (b.parent, b.field)).distinct, Vector(key(p) -> ValueField.Summary))
              assertEquals(blocks.flatMap(_.bytes), original.getBytes(UTF_8).toVector)
              val root = rows(Logical.Span).collect { case s: Record.Span if s.origin == historical.generationId.get => s }
              val child = rows(Logical.Span).collect { case s: Record.Span if s.origin == head.generationId.get => s }
              assert(child.exists(s => s.position > 0 && root.exists(p => p.passage == s.passage && p.position < s.position)))
              assertNotEquals(root.head.passage, firstPassage)
              assertEquals(root.last.passage, firstPassage)
            }
            _ <- IO {
              if (withRealParents) {
                joined.reportArchive(captured)
                reportCounts(captured)
              }
            }
            copyMeter <- IO(new ScanMeter(f.db.wire()))
            copyEngine <- IO(f.over(_ => copyMeter))
            t0 <- IO(System.nanoTime())
            copied <- copy(opened(copyEngine), captured, Wide)
            staged <- IO(footprint(f))
            _ <- IO(println(f"payload copy: ${payload.size / elapsed(t0)}%.2f rows/s, staged active bytes $staged, " +
              s"peak observed HTTP answer body ${copyMeter.answerBytes} bytes, load $load"))
            _ <- if (withRealParents) reportCapacity(f.engine()) else IO.unit
            interrupted <- IO.blocking {
              locally {
                val (engine, proxy) = f.proxied()
                val t = opened(engine)
                proxy.arm(call => call.parameter("query").exists(_.startsWith(s"INSERT INTO ${ChronicleTables.Passages.name} ")),
                  Fault.DropAnswer(() => ()))
                var p = copied
                var dropped = false
                val start = System.nanoTime()
                var validation = Option.empty[Double]
                while (!dropped && p.sequence.value < 512L && p.phase != Phase.Ready) {
                  p.phase match {
                    case Phase.Link(Some(pos)) if !ClickHouseTransfer.Continue.unpack(pos).validating =>
                      if (validation.isEmpty) validation = Some(elapsed(start))
                    case _ => ()
                  }
                  t.fill(captured.reservation, p, Wide).attempt.unsafeRunSync() match {
                    case Left(e: TransferFailure) if proxy.unused == 0 =>
                      assertEquals(e.code, Refusal.Interrupted)
                      assertEquals(t.journal(captured.reservation).unsafeRunSync(), p)
                      dropped = true
                    case Left(e) => throw e
                    case Right(e) => p = e.next
                  }
                }
                assert(dropped)
                val inserted = f.db.rows(s"SELECT stage FROM ${ChronicleTables.Passages.name}").map(_.text("stage"))
                assertEquals(inserted.size, 1)
                val names = f.db.rows(s"SELECT count() AS n FROM control WHERE kind='${ChronicleKinds.Batch.name}'").head.whole("n")
                assertEquals(names, 0L)
                println(f"payload validate: ${payload.size / validation.get}%.2f rows/s, load $load")
                (p, inserted.head, elapsed(start) - validation.get)
              }
            }
            resumeMeter <- IO(new ScanMeter(f.db.wire()))
            target <- IO(opened(f.over(_ => resumeMeter)))
            saved <- target.journal(captured.reservation)
            _ <- IO(assertEquals(saved, interrupted._1))
            start <- IO(System.nanoTime())
            _ <- fill(target, captured.reservation, Wide, saved)
            _ <- IO {
              val n = f.db.rows(s"SELECT count() AS n FROM control WHERE kind='${ChronicleKinds.Batch.name}' AND s1='${interrupted._2}'").head.whole("n")
              assertEquals(n, 0L)
              val peak = footprint(f).max(staged)
              println(f"payload promote: ${payload.size / (elapsed(start) + interrupted._3)}%.2f rows/s, sampled active-part peak $peak bytes, load $load")
            }
            reopenedAt <- IO(System.nanoTime())
            recorder <- IO(new java.util.concurrent.atomic.AtomicReference[ScanMeter]())
            reopened <- IO(opened(f.over(inner => { val meter = new ScanMeter(inner); recorder.set(meter); meter })))
            _ <- reopened.exporting(Single) { v => for {
              actual <- drain(v, Logical.ValueBlock, Single)
              spans <- drain(v, Logical.Span, Single)
              _ <- IO {
                assertEquals(actual.map(encode), blocks.map(encode))
                assertEquals(spans.map(encode), rows(Logical.Span).map(encode))
                val b = blocks.head
                val at = v.witness.asInstanceOf[ExportWitness.Target]
                val p = rows(Logical.Passage).find(r => key(r) != b.parent).get
                val faked = ImportClosure.BlockObligation(at.reservation.binding, key(p), b.field, ValueForm.Opaque,
                  ValueRef(blocks.flatMap(_.bytes).size.toLong, Digest.hash(blocks.flatMap(_.bytes))))
                val raw = f.engine()
                val payload = new ClickHouseTransferPublicationPayload(cfg, Wide)
                val failure = intercept[TransferFailure](raw.read(view => payload.productBlock(view, at, faked, 0L)).unsafeRunSync())
                assertEquals((failure.code, failure.kind, failure.range), (Refusal.InvalidBytes, Some(Logical.Passage), Some(rangeOf(key(p)))))
              }
            } yield () }
            verified <- verify(reopened, captured, Wide)
            _ <- IO(println(f"payload Ready readback: ${elapsed(reopenedAt)}%.2f s, max physical (rows, bytes): ${recorder.get.seen}, peak observed HTTP answer bodies: resume ${resumeMeter.answerBytes}, readback ${recorder.get.answerBytes} bytes, load $load"))
            completeAt <- IO(System.nanoTime())
            retired <- fence.retire(captured.reservation, verified)
            _ <- reopened.complete(verified, retired, None)
            _ <- IO(println(f"payload Complete: ${elapsed(completeAt)}%.2f s, load $load"))
          } yield () }.unsafeRunSync()
          val product = f.storage(f.engine(), config)
          observed.foreach { (view, ps, ss, cs) =>
            val id = receipt.sessionId
            assertEquals(product.passages("a", id, 0, 100, Some(view)).passages, ps)
            ss.foreach { (passage, expected) => assertEquals(product.passageSpans("a", id, passage, 0, 100, Some(view)).spans, expected) }
            val context = product.reading { read =>
              val g = GenRow.value(read.get(ChronicleKinds.Gen.name, GenRow.key(id, view.generationId.get)).get)
              val held = Generations.Held.version("a", g, GenerationRows.Kind.Context)
              read.select(held.query("r.value AS value", (0, 0L), Points.Open, cs.size + 1L, "r.ordinal ASC"))(r => chronicle.Wire.decode(PassageSourceSpan.codecJson, chronicle.Wire.parse(r.text("value"))))
            }
            assertEquals(context.toList, cs)
          }
        }
      }
    }
    println(f"payload pair completed: ${elapsed(startedAt)}%.2f s, load $load")
  }

  private def reportCounts(data: Slice): Unit = println(s"frozen slice (kind, rows, frame bytes): " +
    data.manifest.kinds.filter(_.count > 0).map(k => (k.kind, k.count, k.bytes)))

  /** Meter the body at the real finite client budget. Only the endpoint changes between this engine and a
    * direct one. Relay native status/query id/exception/summary, not an estimate from decoded rows. */
  private def measuredEndpoint(cfg: EngineConfig, meter: ScanMeter): Resource[IO, URI] = Resource.make(IO.blocking {
    val server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0)
    server.createContext("/", exchange => try {
      def decoded(s: String) = URLDecoder.decode(s, UTF_8)
      val query = Option(exchange.getRequestURI.getRawQuery).toList.flatMap(_.split('&')).map { field =>
        val pair = field.split("=", 2)
        decoded(pair(0)) -> decoded(pair(1))
      }
      val request = WireRequest(query, exchange.getRequestBody.readAllBytes(),
        Option(exchange.getRequestHeaders.getFirst("Content-Type")), cfg.statements.deadline)
      val answer = meter.send(request)
      val headers = exchange.getResponseHeaders
      answer.exceptionCode.foreach(headers.set("X-ClickHouse-Exception-Code", _))
      answer.summary.foreach(headers.set("X-ClickHouse-Summary", _))
      answer.queryId.foreach(headers.set("X-ClickHouse-Query-Id", _))
      exchange.sendResponseHeaders(answer.status, if (answer.body.isEmpty) -1L else answer.body.length.toLong)
      exchange.getResponseBody.write(answer.body)
    } finally exchange.close())
    server.start()
    server
  })(server => IO.blocking(server.stop(0))).map(s => URI.create(s"http://127.0.0.1:${s.getAddress.getPort}"))

  def joinedContext(): Unit = {
    val begin = System.nanoTime()
    println(s"real-parent Context: starting load $load")
    postgres { config => started(config) { db =>
      val pg = new PostgresArchive(db, config, RevisionLayoutPolicy.Epochs)
      val message = context(0)
      val req = request(List(message))
      val file = req.files.head
      val raw = file.content.stripSuffix("}\n") + ",\"uuid\":\"raw-alias\"}\n{}\n{}\n"
      val hash = chronicle.Wire.hash(raw)
      pg.ingest("a", req.copy(files = List(file.copy(content = raw, sha256 = hash)), digest = hash))
      assert(ModelFixtures.worker(pg, new Scripted, new Vectors, config, new WorkerLog().logger).once.unsafeRunSync())
      db.transaction(c => Sql.exec(c, "UPDATE ch_jobs SET waiting_since=date_trunc('milliseconds',waiting_since)"))
      val source = inputs(config, db)
      val fence = new PostgresTransferFence(db, source.binding)
      ClickHouseFixture { f =>
        // Archive's Source census needs 1,065,216 bytes. Registry needs 513 measured row headers plus the
        // actual locator keys after the runtime's one-sixth answer conversion. Leave bounded room for those
        // keys and the remaining joined reads without changing the engine's default or the 120 KiB case.
        val cap = 2000000L
        val cfg = Engines.config(f.db, Engines.Units).copy(maxAnswerBytes = cap)
        val physical = new Physical(f.db.direct, f.db.name, Engines.Units)
        val joined = new Joined(source, cfg, physical)
        val fixture = for {
          upstream <- Resource.fromAutoCloseable(IO.blocking(HttpWire(cfg.endpoint, cfg.connectTimeout, cap)))
          meter = new ScanMeter(upstream)
          endpoint <- measuredEndpoint(cfg, meter)
          open = ClickHouseEngine.resource(cfg.copy(endpoint = cfg.endpoint.copy(uri = endpoint)))
          engine <- open
          target = joined.opened(engine)
          tmp <- directory
          empty <- Resource.eval(pristine(target))
          frozen <- Resource.eval(fence.freeze(FreezeRequest(FreezeId(UUID.randomUUID()), empty.head.target, Placement.Store)))
          read <- PostgresTransferPreparation.open(fence, frozen, tmp, db.profiles, config.indexingPolicy.defaultEnabled, None)
        } yield (target, open, meter, read)
        fixture.use { (target, open, meter, read) => for {
          data <- capture(read, joined.included)
          expected = SpanBytes(message.id, 0, 0, message.text.getBytes(UTF_8).length)
          _ <- IO {
            assertEquals(data.rows(Logical.Passage), Vector.empty)
            assertEquals(data.rows(Logical.Span), Vector.empty)
            assertEquals(data.rows(Logical.Context).collect { case r: Record.Context => r.bytes }, Vector(expected))
            reportCounts(data)
            joined.reportArchive(data)
            val sourceFloor = ClickHouseTransferSources.minimumAnswerBytes(ClickHouseTransferArchiveImportPlan.limits)
            val registryKinds = (ClickHouseTransferRegistry.kinds - Logical.Adoption + Logical.User).toVector.sortBy(_.id)
            val locatorBytes = registryKinds.map(k => k -> data.rows(k).iterator.map(r =>
              utf8(ClickHouseTransferRegistry.address(key(r)).key).size.toLong).sum)
            val registryCharge = (ClickHouseTransferRegistry.CensusRows + 1L) * Measure.HeaderBytes + locatorBytes.map(_._2).max
            println(s"real-parent Context: cap $cap, source floor $sourceFloor, registry charge $registryCharge " +
              s"with locator bytes $locatorBytes, runtime measured room ${ReadLimits.of(cap).answerBytes}")
          }
          copied <- copy(target, data, Wide)
          _ <- reportCapacity(f.engine())
          _ <- fill(target, data.reservation, Wide, copied)
          _ <- open.use { reopened =>
            val fresh = joined.opened(reopened)
            fresh.exporting(Single) { view => for {
              contexts <- drain(view, Logical.Context, Single)
              keys <- drain(view, Logical.RecordKey, Single)
              origins <- drain(view, Logical.Origin, Single)
              _ <- IO {
                assertEquals(contexts.map(encode), data.rows(Logical.Context).map(encode))
                val hashes = Vector(message.id, "raw-alias").map(id => Digest.hash(utf8(id))).sortBy(_.hex)
                assertEquals(keys.collect { case r: Record.RecordKey => r.index -> r.digest }, hashes.map(0 -> _))
                assertEquals(origins.collect { case r: Record.Origin => r.recordEnd }, Vector(3))
                val spans = contexts.collect { case r: Record.Context => r.bytes }
                assertEquals(spans, Vector(expected))
                println(s"real-parent Context at reopen: $spans")
              }
            } yield () } *> verify(fresh, data, Single).void
          }
          _ <- IO(println(s"real-parent Context: peak observed HTTP answer body ${meter.answerBytes} bytes; measured scans ${meter.seen}"))
        } yield () }.unsafeRunSync()
      }
    }}
    println(f"real-parent Context completed: ${elapsed(begin)}%.2f s, load $load")
  }

  def excessKeys(): Unit = {
    val begin = System.nanoTime()
    println(s"whole-manifest RecordKey refusal: starting load $load")
    postgres { config => started(config) { db =>
      val pg = new PostgresArchive(db, config, RevisionLayoutPolicy.Epochs)
      pg.ingest("a", request(List.tabulate(5)(context)))
      pg.ingest("a", request(List.tabulate(4)(context)))
      db.transaction(c => Sql.exec(c, "UPDATE ch_jobs SET waiting_since=date_trunc('milliseconds',waiting_since)"))
      val source = inputs(config, db)
      val fence = new PostgresTransferFence(db, source.binding)
      ClickHouseFixture { f =>
        val cfg = Engines.config(f.db, Engines.Units)
        val joined = new Joined(source, cfg, new Physical(f.db.direct, f.db.name, Engines.Units))
        val target = joined.opened(f.engine())
        val fixture = for {
          tmp <- directory
          empty <- Resource.eval(pristine(target))
          frozen <- Resource.eval(fence.freeze(FreezeRequest(FreezeId(UUID.randomUUID()), empty.head.target, Placement.Store)))
          read <- PostgresTransferPreparation.open(fence, frozen, tmp, db.profiles, config.indexingPolicy.defaultEnabled, None)
        } yield (empty, read)
        fixture.use { (empty, read) => for {
          diskBefore <- IO(footprint(f))
          data <- capture(read, joined.included)
          result <- data.source.exporting(Wide)(target.preflight(data.reservation, data.manifest, _)).attempt
          after <- pristine(target)
          diskAfter <- IO(footprint(f))
          _ <- IO {
            val keys = data.rows(Logical.RecordKey).collect { case k: Record.RecordKey => k }
            assertEquals(keys.groupBy(_.origin).values.map(_.size).toVector.sorted, Vector(4, 5))
            assertEquals(result.left.toOption, Some(TransferFailure(Refusal.Limit, Some(Logical.RecordKey), Some(rangeOf(key(keys.last))))))
            assertEquals(after, empty)
            assertEquals(diskAfter, diskBefore)
            println(s"whole-manifest RecordKey refusal: ${keys.size} keys, range ${rangeOf(key(keys.last))}, identical empty inventory; active bytes $diskBefore/$diskAfter")
          }
        } yield () }.unsafeRunSync()
      }
    }}
    println(f"whole-manifest RecordKey refusal completed: ${elapsed(begin)}%.2f s, load $load")
  }

  def smallAnswer(): Unit = postgres { config =>
    started(config) { db =>
      val pg = new PostgresArchive(db, config)
      pg.ingest("a", request(List(context(0))))
      assert(ModelFixtures.worker(pg, new Scripted, new Vectors, config, new WorkerLog().logger).once.unsafeRunSync())
      db.transaction(c => Sql.exec(c, "UPDATE ch_jobs SET waiting_since=date_trunc('milliseconds',waiting_since)"))
      val source = inputs(config, db)
      val binding = source.binding
      val fence = new PostgresTransferFence(db, binding)
      val included = Authority ++ Vector(Logical.Source, Logical.Revision, Logical.Origin, Logical.Job, Logical.Generation, Logical.Interval,
        Logical.Passage, Logical.Span, Logical.Context)
      ClickHouseFixture { f =>
        val cfg = Engines.config(f.db, Engines.Units).copy(maxAnswerBytes = 120L * 1024L)
        val native = new Physical(f.db.direct, f.db.name, Engines.Units)
        val fixture = for {
          engine <- ponygirls.clickhouse.ClickHouseEngine.resource(cfg)
          target = new ClickHouseTransfer(engine, native, cfg, source.declaration, binding.placement, binding.accountKeyIdentity,
            binding.adoption, binding.policy, Wide, ClickHouseTransferPublicationPayloadParents(cfg, Wide))
          tmp <- directory
          empty <- Resource.eval(pristine(target))
          frozen <- Resource.eval(fence.freeze(FreezeRequest(FreezeId(UUID.randomUUID()), empty.head.target, Placement.Store)))
          read <- PostgresTransferPreparation.open(fence, frozen, tmp, db.profiles, config.indexingPolicy.defaultEnabled, None)
        } yield (target, read)
        fixture.use { (target, read) => for {
          _ <- read.prepareForSeal(Wide, Single)
          view = slice(read, included)
          rows <- view.exporting(Single)(v => included.traverse(k => drain(v, k, Single).map(k -> _)).map(_.toMap))
          _ <- IO {
            assertEquals(rows(Logical.Passage), Vector.empty)
            assertEquals(rows(Logical.Context).size, 1)
          }
          manifest <- view.exporting(Wide)(ExportView.scan(_, Wide))
          captured = Slice(view, manifest, Reservation(read.frozen, manifest.root), rows)
          copied <- copy(target, captured, Wide)
          _ <- fill(target, captured.reservation, Wide, copied)
          _ <- verify(target, captured, Single)
        } yield () }.unsafeRunSync()
      }
    }
  }

}
