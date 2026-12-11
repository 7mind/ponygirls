package ponygirls.retrieval.clickhouse

import cats.effect.unsafe.implicits.global
import java.nio.file.{Files, Path}
import java.util.SplittableRandom
import java.util.concurrent.atomic.AtomicLong
import ponygirls.clickhouse.{ClickHouseEngine, OwnedServer, PieceBoundEngine, TestDatabase, Wire, WireAnswer, WireRequest}
import ponygirls.retrieval.*
import ponygirls.retrieval.lexical.{LexicalRule, WordCandidates}
import scala.concurrent.duration.*

/** Off-lane measurement. Generates one offered leaf at a time; the installed data and all reads go through the adapter. */
object MeasurePieceBound {
  private val Total = 1000000
  private val Sample = 100000
  private val Carried = 999424
  private val ShortDimensions = 3
  private val WideDimensions = 768
  private val RowEdge = 8192
  private val FloorDelay = 2.minutes
  private val DiskLimit = 30L * 1024 * 1024 * 1024
  private val Source = "session"
  private val Owner = "benchmark"
  private val Audience = Set("reader")
  private val Field = AttributeKey.parse("topic")
  private val Pair = ProjectionAttribute(Field, AttributeValue("archive"))
  private val Word = "archive"
  private val Provenance = ChunkProvenance("body", Some("/passage"), None, None)
  private val Metadata = ManifestDescription(Vector.empty, Audience, eligible = true, archived = false, None)
  private val Authority = ManifestAuthority("benchmark", Some("one-run"))
  private val Observed = Some(Authority)
  private val Page = 1024
  private val Deadline = ReadDeadline.StoreDefault

  private def load(): String = Files.readString(Path.of("/proc/loadavg")).takeWhile(_ != ' ')
  private def seconds(nanos: Long): Double = nanos / 1e9
  private final class Meter(under: Wire) extends Wire {
    val requests = new AtomicLong
    val payload = new AtomicLong
    val control = new AtomicLong
    def send(request: WireRequest): WireAnswer = {
      requests.incrementAndGet()
      val answer = under.send(request)
      if (answer.status == 200) request.query.collectFirst { case ("query", text) => text }.foreach { text =>
        if (text.startsWith("INSERT INTO retrieval_manifest_")) payload.addAndGet(request.body.length.toLong)
        else if (text.startsWith("INSERT INTO control ")) control.addAndGet(request.body.length.toLong)
      }
      answer
    }
  }
  private final class Phase(name: String, meter: Meter, root: Path) {
    private val began = System.nanoTime()
    private val at = load()
    private val requests = meter.requests.get()
    private val payload = meter.payload.get()
    private val control = meter.control.get()
    private var units = 0L
    private var longest = 0L
    private var longestLoad = at
    private var peak = 0L
    private var sampled = 0L
    private def disk(): Unit = {
      val process = new ProcessBuilder("du", "-sB1", root.toString).redirectErrorStream(true).start()
      val text = new String(process.getInputStream.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8)
      require(process.waitFor() == 0, s"disk sample failed: $text")
      val bytes = text.takeWhile(_.isDigit).toLong
      peak = math.max(peak, bytes)
      require(peak <= DiskLimit, s"owned ClickHouse exceeds the 30 GiB measurement allowance: $peak")
      sampled = System.nanoTime()
    }
    disk()
    def step[A](work: => A): A = {
      val started = System.nanoTime()
      val host = load()
      units += 1
      try work finally {
        val elapsed = System.nanoTime() - started
        if (elapsed > longest) { longest = elapsed; longestLoad = host }
        if (System.nanoTime() - sampled >= 5.seconds.toNanos) disk()
        if (units % 256 == 0) line("progress")
      }
    }
    private def line(status: String): Unit =
      println(f"$name $status units=$units requests=${meter.requests.get() - requests} payload=${meter.payload.get() - payload} " +
        f"control=${meter.control.get() - control} wall=${seconds(System.nanoTime() - began)}%.3fs load=$at..${load()} " +
        f"longest=${seconds(longest)}%.3fs longestLoad=$longestLoad sampledPeakBytes=$peak")
    def run[A](body: Phase => A): A = {
      try {
        val result = body(this)
        disk()
        line("done")
        result
      } catch {
        case scala.util.control.NonFatal(error) => line("failed"); throw error
      }
    }
  }
  private final class Experiment(db: TestDatabase, engine: ClickHouseEngine, index: ClickHouseRetrieval, meter: Meter, root: Path, dims: Int) {
    private val mode: ManifestMode.Vectors = ManifestMode.Vectors(index.profile.get, ManifestVectorForm.Float32)
    private val store = index.units(engine)
    private val owners = Set(Owner)
    private val owner = Some(Owner)
    private def phase[A](label: String)(body: Phase => A): A = new Phase(s"${index.namespace}/$label", meter, root).run(body)
    private def unit[A](p: Phase)(work: RetrievalUnit => A): A = p.step(store.unit(work).unsafeRunSync())
    private def read[A](p: Phase)(work: RetrievalReads => A): A = p.step(store.read(work).unsafeRunSync())
    private def chunk(n: Int, fresh: Boolean): InputChunk = {
      val id = f"${if (fresh) 'b' else 'a'}$n%07d"
      if (dims == ShortDimensions) InputChunk(id, Word, Provenance)
      else {
        val rng = new SplittableRandom(n.toLong)
        val segments = Vector.tabulate(3)(i => s"$Word $i ${Vector.fill(8)(java.lang.Long.toHexString(rng.nextLong())).mkString(" ")}")
        InputChunk.withSegments(id, "", Provenance, segments)
      }
    }
    private def vector(n: Int): List[Double] = {
      val rng = new SplittableRandom(n.toLong)
      List.tabulate(dims)(i => if (i == 0) -0.0 else rng.nextDouble(0.125, 0.875).toFloat.toDouble)
    }
    private def piece(n: Int, carried: Boolean, restoring: Boolean): RestorePiece = {
      val ordinal = if (!restoring) HeldOrdinal.Dense
      else HeldOrdinal.Legacy(Option.unless(n % 7 == 0)(Int.MaxValue - n / 2))
      RestorePiece(chunk(n, carried && n >= Carried), ordinal, Some(vector(n)))
    }
    private val life = phase("create")(p => unit(p)(_.createIncarnation(Source, Incarnation.Initial)(true)))
    final case class Installed(pin: ManifestPin, progress: StageProgress, carried: Boolean, restored: Option[HeldPublication])
    def build(label: String, total: Int, parent: Option[ManifestPin], restoring: Boolean): Installed = {
      val expected = phase(s"$label/declare") { _ =>
        (0 until total).iterator.map(n => piece(n, parent.nonEmpty, restoring)).foldLeft(StageProgress.Empty)(HeldProgress.append)
      }
      val held = Option.when(restoring)(HeldPublication("legacy", Source, Incarnation(4L, true), ManifestPin("exported", "sealed-pin"),
        owners, owner, LexicalRule.id, mode, total, expected.digest))
      val (token, imported, progress) = phase(s"$label/stage") { p =>
        val (t, imported) = unit(p) { u =>
          val before = u.manifestHead(Source)
          val d = u.beginDescription(DescriptionSpec(Source, life, DescriptionTarget.Install(label, before, owners), label, Metadata, 1))
          u.appendDescription(d, 0, Vector(Pair))
          val stage = StageSpec(Source, life, label, before, Authority, LexicalRule.id, mode, total, d, owners, owner, parent, expected.digest, None)
          held match {
            case None => u.beginStage(stage)(Observed) -> None
            case Some(h) =>
              val spec = RestoreSpec(stage, h, "sealed-input")
              val proof: HeldProof = _ == HeldAccess.Import(spec)
              val token = u.beginRestore(spec)(Observed, proof)
              token.stage -> Some(token -> proof)
          }
        }
        var progress = StageProgress.Empty
        while (parent.nonEmpty && progress.next < Carried) {
          val n = math.min(Carried - progress.next, ManifestWire.CarryPieces)
          progress = unit(p)(_.stagePart(t, StagePart.Carried(progress.next, n, progress.next))(Observed))
        }
        while (progress.next < total) {
          val count = math.min(if (dims == WideDimensions) 768 else Page, total - progress.next)
          val batch = Vector.tabulate(count)(i => piece(progress.next + i, parent.nonEmpty, restoring))
          progress = unit(p) { u => imported match {
            case Some((token, proof)) => u.restorePart(token, RestorePart.Chunks(progress.next, batch))(Observed, proof)
            case None => u.stagePart(t, StagePart.Chunks(progress.next, batch.map(_.chunk), batch.map(_.components)))(Observed)
          } }
        }
        require(progress == expected, "staged content differs from declared content")
        (t, imported, progress)
      }
      phase(s"$label/seal") { p =>
        var check = SealProgress(0, false)
        while (!check.sealedVersion) {
          val next = unit(p) { u => imported match {
            case Some((token, proof)) => u.sealRestore(token, progress, check.checked)(Observed, proof)
            case None => u.sealStage(token, progress, check.checked)(Observed)
          } }
          require(next.sealedVersion || next.checked > check.checked, "seal did not advance")
          check = next
        }
        require(check.checked == total, "seal ended short of the version")
      }
      val pin = phase(s"$label/install")(p => unit(p) { u => imported match {
        case Some((token, proof)) => u.restore(token)(Observed, proof)
        case None => u.installStage(token)(Observed)
      } })
      Installed(pin, progress, parent.nonEmpty, held.map(_.copy(namespace = index.namespace, incarnation = life, pin = pin)))
    }
    def readback(installed: Installed): Unit = phase(s"${installed.pin.version}/manifestPieces") { p =>
      var actual = StageProgress.Empty
      val total = installed.progress.next
      while (actual.next < total) {
        val first = actual.next
        val size = math.min(Page, total - first)
        val data = read(p)(_.manifestPieces(Source, installed.pin, first, size))
        require(data.size == size, "short manifest page")
        data.foreach { item =>
          val n = actual.next
          require(item.ordinal == n && item.chunkId == chunk(n, installed.carried && n >= Carried).id && item.hasVector,
            s"manifest changed slot $n")
          actual = StageProgress.combine(actual, item.digest)
        }
      }
      require(actual == installed.progress, "manifest readback digest differs from declaration")
    }
    def exportVectors(installed: Installed): Unit = phase(s"${installed.pin.version}/publishedVectors") { p =>
      val held = installed.restored.get
      val proof: HeldProof = _ == HeldAccess.Export(held)
      var first = 0
      var actual = StageProgress.Empty
      while (first < held.chunkCount) {
        val size = math.min(Page, held.chunkCount - first)
        val page = read(p)(_.publishedVectors(Source, installed.pin, first, size, Deadline)(proof))
        require(page.held == held && page.pieces.size == size, "changed held binding or short vector page")
        page.pieces.foreach { v =>
          val expected = piece(actual.next, carried = false, restoring = true)
          require(v.slot == actual.next && v.chunkId == expected.chunk.id && v.ordinal == expected.ordinal &&
            v.components.map(java.lang.Double.doubleToRawLongBits) == expected.components.get.map(java.lang.Double.doubleToRawLongBits),
            s"held vector readback changed slot ${actual.next}")
          actual = HeldProgress.append(actual, expected.copy(components = Some(v.components)))
        }
        first += size
      }
      require(actual == installed.progress, "export digest differs from restored declaration")
    }
    def probes(installed: Installed): Unit = {
      val n = installed.progress.next
      val query = RetrievalQuery(Principals.one(Audience.head), Word, RetrievalMode.Lexical, Vector.empty, false, 0, 1, EpochSeconds(0))
      val scope = query.scope
      val queryVector = Some(vector(0))
      val plan = LexicalRule.compileWeb(Word)
      val request = RankRequest(scope, RetrievalMode.Semantic, None, Vector.empty, HybridReach.Every, WordCandidates.AllMatches,
        SemanticWindow.Chunks, RankRequest.SemanticScan.Completed, SourceOrder.Encoded, 1, RankPage.Page(0, 1), Deadline)
      def probe(label: String)(work: RetrievalReads => String): Unit = {
        val result = phase(s"$n/$label") { p =>
          try read(p)(work) catch {
            case error: RetrievalError => s"refused ${error.code}${error.reason.fold("")(r => s"/${r.id}")}"
            case error: ponygirls.clickhouse.ClickHouseFailure => s"refused ${error.code} exception=${error.exception}"
            case error: ponygirls.storage.StorageFailure => s"refused ${error.failureClass.code}"
          }
        }
        println(s"$n/$label $result")
      }
      def search(mode: RetrievalMode): Unit = probe(s"search-$mode") { r =>
        val answer = r.search(query.copy(mode = mode), Option.unless(mode == RetrievalMode.Lexical)(queryVector.get))
        s"total=${answer.total}, hits=${answer.hits.map(_.chunk.id).mkString(",")}, pending=${answer.pending}"
      }
      def rank(req: RankRequest): Unit = probe(s"rank-${req.mode}") { r =>
        val ranked = r.rank(req, if (req.mode == RetrievalMode.Lexical) None else queryVector)
        s"total=${ranked.total}, leg=${ranked.legRows}, refs=${ranked.refs.map(_.chunkId).mkString(",")}"
      }
      search(RetrievalMode.Lexical); search(RetrievalMode.Semantic); search(RetrievalMode.Hybrid)
      rank(request.copy(mode = RetrievalMode.Lexical, plan = Some(plan)))
      rank(request); rank(request.copy(mode = RetrievalMode.Hybrid, plan = Some(plan)))
      probe("values")(_.values(ValuesQuery(scope, ValueCorpus.Heads, Field, ValueOrder.ByValue, None, None, 1, ValuesBudget.Unrestricted)).toString)
      probe("facets")(_.facets(FacetsQuery(scope, ValueCorpus.Heads, Vector(FacetField(0, Field, 1)), ValuesBudget.Unrestricted)).toString)
      val clause = MemberClause(LexicalRule.compileTerm(Vector(Word)), Vector.empty, Vector.empty)
      probe("members")(_.members(MembersRequest(scope, ValueCorpus.Heads, Vector(clause), SourceOrder.Encoded, Deadline), Vector.empty[MemberRef])(_ :+ _).toString)
      probe("manifestPieces-last") { r =>
        val first = (n - 1) / Page * Page
        val page = r.manifestPieces(Source, installed.pin, first, n - first)
        s"${page.size} pieces, first=${page.head.ordinal}, last=${page.last.ordinal}"
      }
      probe("manifestPieces-oversize")(_.manifestPieces(Source, installed.pin, 0, Page + 1).size.toString)
    }
    def collect(): Unit = {
      phase("purge")(p => unit(p)(_.purgeManifest(Source, life)))
      phase("unlink") { p =>
        var cursor = read(p)(_.collectionCheckpoint)
        var origins = 0L
        var more = true
        while (more) {
          val step = unit(p)(_.collectManifest(cursor))
          require(!step.progressed || step.next > cursor, "collector did not advance")
          cursor = step.next
          origins += step.reclaimedParts
          more = step.progressed
        }
        require(read(p)(_.manifestHead(Source)).isEmpty, "purge left the head reachable")
        p.step(engine.read { view =>
          val prefix = index.namespaceKey + "/"
          (ManifestRows.Kinds.filterNot(Set(ManifestRows.Life, ManifestRows.Checkpoint))).foreach { kind =>
            require(view.range(ponygirls.clickhouse.KeyRange(kind, prefix, None, 1, reverse = false)).isEmpty,
              s"collector left live $kind rows")
          }
        }.unsafeRunSync())
        println(s"logical checkpoint=$cursor unlinkedOrigins=$origins")
      }
      // This owned database uses the minimum two-unit-duration horizons, not the production 10 min/1 h.
      phase("floor-wait")(_ => Thread.sleep((FloorDelay + 1.second).toMillis))
      val manifestTables = index.tables
      def physicalRows(): List[(String, Long)] = manifestTables.map { table =>
        table.name -> db.rows(s"SELECT count() AS n FROM ${table.name}").head.whole("n")
      }
      phase("physical-inventory") { p =>
        val inventory = p.step(engine.read(CollectionTables.in(_, index.namespace)).attempt.unsafeRunSync())
        inventory match {
          case Right(tables) =>
            println(s"collector inventory: ${tables.map(_.name).mkString(",")}")
            println(p.step(engine.collect(tables).unsafeRunSync()).line)
          case Left(error: IllegalStateException) if error.getMessage == "collection requires a laid-out retrieval index" =>
            println(s"collector inventory refused: ${error.getClass.getSimpleName}: ${error.getMessage}")
          case Left(error) => throw error
        }
      }
      // Only the disposable fixture supplies its Manifest tables explicitly. This is not the service inventory.
      val before = phase("physical-before")(p => p.step(physicalRows()))
      println(s"physical rows before explicit test inventory: $before")
      phase("physical-explicit") { p =>
        val result = p.step(engine.collect(manifestTables).unsafeRunSync())
        println(result.line)
        val rows = p.step(physicalRows())
        println(s"physical rows after explicit test inventory: $rows")
        require(result.unfinished.isEmpty && result.ended.forall(_.exception.isEmpty) && rows.forall(_._2 == 0),
          "physical pass left staged rows or failed to collect a table")
      }
    }
  }
  def main(args: Array[String]): Unit = {
    val requested = args.toList match {
      case List("all") => Vector("threshold", "sample", "million")
      case List(name @ ("sample" | "threshold" | "million")) => Vector(name)
      case _ => throw new IllegalArgumentException("expected all, threshold, sample or million")
    }
    val server = OwnedServer.required
    val root = Path.of(sys.env("PONYGIRLS_OWNED_CLICKHOUSE_ROOT"))
    requested.foreach { kind =>
      val dims = if (kind == "sample") WideDimensions else ShortDimensions
      val profile = RetrievalProfile(EmbeddingSpace("benchmark", "synthetic", dims, false, "", "", "cosine"), "piece-bound")
      val index = new ClickHouseRetrieval(kind, Some(profile), ClickHouseRetrieval.CandidatesPerLeg, None, RetrievalLayout.Manifest)
      val direct = new ClickHouseRetrieval(kind, None, ClickHouseRetrieval.CandidatesPerLeg, None)
      val db = new TestDatabase(server)
      try {
        val meter = new Meter(db.wire())
        val (engine, close) = PieceBoundEngine.open(db, meter, FloorDelay)
          .evalTap(_.createTables(index.tables ++ direct.tables)).allocated.unsafeRunSync()
        try {
          val e = new Experiment(db, engine, index, meter, root, dims)
          kind match {
            case "threshold" =>
              e.probes(e.build("lower", RowEdge, None, restoring = false))
              e.probes(e.build("upper", RowEdge + 1, None, restoring = false))
            case "sample" => e.probes(e.build("sample", Sample, None, restoring = false))
            case "million" =>
              val whole = e.build("whole", Total, None, restoring = false)
              e.probes(whole)
              e.readback(whole)
              val carry = e.build("carry", Total, Some(whole.pin), restoring = false)
              e.readback(carry)
              val restored = e.build("held", Total, None, restoring = true)
              e.probes(restored)
              e.readback(restored)
              e.exportVectors(restored)
              e.collect()
          }
        } finally close.unsafeRunSync()
      } finally db.close()
    }
  }
}
