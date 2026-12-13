package ponygirls.retrieval.clickhouse

import cats.effect.unsafe.implicits.global
import ponygirls.clickhouse.{ClickHouseEngine, ClickHouseFailure, EngineConfig, OwnedServer, TestDatabase}
import java.nio.file.{Files, Path}
import java.util.SplittableRandom
import ponygirls.retrieval.*
import ponygirls.retrieval.lexical.{LexPlan, LexicalRule, WordCandidates}
import ponygirls.storage.StorageFailure
import scala.util.Using

/** Off-lane: real Manifest installations on an owned server, using the public staging and read ports. */
object MeasureReadLimits {
  private val Namespace = "read-limits"
  private val Dimensions = 768
  private val Word = "cobalt"
  private val Owner = "owner"
  private val Owners = Set(Owner)
  private val Audience = Set("reader")
  private val Writer = ManifestAuthority("benchmark", None)
  private val Authority = Some(Writer)
  private val Version = "v1"
  private val Field = AttributeKey.parse("topic")
  private val Topic = AttributeValue(Word)
  private val Description = ManifestDescription(Vector.empty, Audience, eligible = true, archived = false, None)
  private val Profile = RetrievalProfile(EmbeddingSpace("benchmark", "synthetic", Dimensions, false, "", "", "cosine"), "read-limits")
  private val Mode: ManifestMode.Vectors = ManifestMode.Vectors(Profile, ManifestVectorForm.Float32)
  private val Leg = CandidatePolicy.candidatesPerLeg
  private val Deadline = ReadDeadline.StoreDefault
  private val Page = 1024
  private val SmallRecordPage = 64
  private val ServerMemoryLimit = 241
  private val ServerStatementTimeout = 159
  private val Leaf = 512
  private val LoadLimit = 90.0
  private val LoadCheckMillis = 5000L
  private val LoadFile = Path.of("/proc/loadavg")

  private def load(): Double = Files.readString(LoadFile).takeWhile(_ != ' ').toDouble
  private def quiet(): Double = {
    var current = load()
    while (current > LoadLimit) {
      Thread.sleep(LoadCheckMillis)
      current = load()
    }
    current
  }
  private def id(n: Int): String = f"piece-$n%07d"
  private def session(n: Int): String = f"session-$n%06d"
  private def vector(n: Int): List[Double] = {
    val rng = new SplittableRandom(n.toLong)
    1.0 :: List.fill(Dimensions - 1)(rng.nextFloat().toDouble * 2 - 1)
  }

  private final class Experiment(store: RetrievalStore, count: Int, sessions: Int, textBytes: Int, valueBytes: Int) {
    private def unit[A](f: RetrievalUnit => A): A = store.unit(f).unsafeRunSync()
    private def read[A](f: RetrievalReads => A): A = store.read(f).unsafeRunSync()
    private def piece(n: Int): RestorePiece = RestorePiece(
      InputChunk.withSegments(id(n), Word.padTo(textBytes, 'x'), ChunkProvenance("body", None, None, None), Vector(Word)),
      HeldOrdinal.Dense, Some(vector(n)))
    private def measure(label: String)(f: => String): Unit = {
      val before = quiet()
      val start = System.nanoTime()
      val outcome = try f catch {
        case error: RetrievalError if error.code == "unavailable" =>
          s"refused ${error.code}${error.reason.fold("")(r => s"/${r.id}")} detail=${error.detail}"
        case error: StorageFailure if Set("unit-too-long", "unit-too-large").contains(error.failureClass.code) =>
          s"refused ${error.failureClass.code}"
        case error: ClickHouseFailure if error.exception.contains(ServerMemoryLimit) =>
          s"refused ${error.code}/MEMORY_LIMIT_EXCEEDED exception=$ServerMemoryLimit"
        case error: ClickHouseFailure if error.exception.contains(ServerStatementTimeout) =>
          s"refused ${error.code}/TIMEOUT_EXCEEDED exception=$ServerStatementTimeout"
        case error: ClickHouseFailure =>
          s"failed ${error.code} exception=${error.exception}"
      }
      println(f"$label $outcome seconds=${(System.nanoTime() - start) / 1e9}%.3f load=$before%.2f/${load()}%.2f")
    }
    private def size(s: Int): Int = (s + 1) * count / sessions - s * count / sessions
    private def pair(s: Int): ProjectionAttribute = ProjectionAttribute(Field,
      if (valueBytes == Word.length) Topic else AttributeValue(session(s).padTo(valueBytes, 'v')))
    private def build(s: Int): HeldPublication = {
      val source = session(s)
      val start = s * count / sessions
      val n = size(s)
      val full = Iterator.range(start, start + n).map(piece).foldLeft(StageProgress.Empty)(HeldProgress.append)
      val (stage, life) = unit { u =>
        val life = u.createIncarnation(source, Incarnation.Initial)(true)
        val d = u.beginDescription(DescriptionSpec(source, life, DescriptionTarget.Install(Version, None, Owners), Version, Description, 1))
        u.appendDescription(d, 0, Vector(pair(s)))
        u.beginStage(StageSpec(source, life, Version, None, Writer, LexicalRule.id, Mode, n, d, Owners,
          Some(Owner), None, full.digest, None))(Authority) -> life
      }
      var offered = StageProgress.Empty
      while (offered.next < n) {
        val next = offered.next
        val parts = Vector.tabulate(math.min(Leaf, n - next))(i => piece(start + next + i))
        offered = unit(_.stagePart(stage, StagePart.Chunks(next, parts.map(_.chunk), parts.map(_.components)))(Authority))
        require(offered.next == next + parts.size, s"stage did not append the complete leaf for $source")
      }
      require(offered == full, s"stage did not retain the declared content of $source")
      var sealedTo = SealProgress(0, false)
      while (!sealedTo.sealedVersion) {
        val next = unit(_.sealStage(stage, full, sealedTo.checked)(Authority))
        require(next.sealedVersion || next.checked > sealedTo.checked, s"seal did not advance for $source")
        sealedTo = next
      }
      require(sealedTo.checked == n, s"seal ended short of $n for $source")
      val pin = unit(_.installStage(stage)(Authority))
      HeldPublication(Namespace, source, life, pin, Owners, Some(Owner), LexicalRule.id, Mode, n, full.digest)
    }
    private def rank(label: String, mode: RetrievalMode, scope: RetrievalScope, sources: Int, pieces: Int,
      plan: LexPlan, v: Option[List[Double]]): Unit = {
      measure(s"$label rank-$mode n=$pieces") {
        val request = RankRequest(scope, mode, Option.unless(mode == RetrievalMode.Semantic)(plan), Vector.empty,
          HybridReach.Embedded, WordCandidates.AllMatches, SemanticWindow.Chunks, RankRequest.SemanticScan.Completed,
          SourceOrder.Utf8, 1, RankPage.Page(0, 1), Deadline)
        val result = read(_.rank(request, v))
        if (mode == RetrievalMode.Lexical || sources == 1) require(result.total == sources, s"wrong rank total: $result expected $sources")
        if (mode != RetrievalMode.Lexical) require(result.legRows.contains(pieces.min(Leg).toLong), s"wrong vector window: $result expected ${pieces.min(Leg)}")
        require(result.refs.size == 1 && (sources != 1 || result.refs.head.chunkId == id(0)), s"wrong rank page: $result")
        s"answered sources=${result.total} leg=${result.legRows} first=${result.refs.head.chunkId}"
      }
    }
    def run(broadVectorRankOnly: Boolean): Unit = {
      val before = quiet()
      println(s"shape dimensions=$Dimensions pieces=$count sessions=$sessions owners=1 textBytes=$textBytes " +
        s"segments=[$Word] valueBytes=$valueBytes leaf=$Leaf startingLoad=$before")
      val start = System.nanoTime()
      val held = Vector.tabulate(sessions)(build)
      unit { u =>
        u.setAdmissionEnabled(Owner, true)
        u.setAdmissionEnabled("reader", true)
        u.setAdmissionMembership(Owner, "group", true)
        u.setAdmissionMembership("reader", "group", true)
      }
      println(f"built in ${(System.nanoTime() - start) / 1e9}%.3f seconds load=$before%.2f/${load()}%.2f")
      val q = RetrievalQuery(Principals.one("reader"), Word, RetrievalMode.Lexical, Vector.empty, false, 0, 1,
        EpochSeconds(0)).withReader("reader")
      val plan = LexicalRule.compileWeb(Word)
      val wanted = Some(vector(0))
      if (broadVectorRankOnly) {
        rank("broad", RetrievalMode.Semantic, q.scope, sessions, count, plan, wanted)
        rank("broad", RetrievalMode.Hybrid, q.scope, sessions, count, plan, wanted)
        return
      }
      val only = Some(SourceIds.of(Set(held.head.source, "missing")))
      for ((label, among, sources, pieces) <- Vector(("broad", None, sessions, count), ("among", only, 1, size(0)))) {
        val query = q.copy(among = among)
        val scope = query.scope
        for (mode <- RetrievalMode.values) {
          val v = Option.unless(mode == RetrievalMode.Lexical)(wanted.get)
          measure(s"$label search-$mode n=$pieces") {
            val result = read(_.search(query.copy(mode = mode), v))
            val expected = if (mode == RetrievalMode.Lexical) sources else sources.min(Leg)
            // Every source matches; for semantic all sources fit the window in one-session runs.
            if (mode != RetrievalMode.Hybrid || sources <= Leg) require(result.total == expected, s"wrong search total: $result expected $expected")
            require(result.hits.size == 1 && result.pending == 0L && (sources != 1 || result.hits.head.chunk.id == id(0)), s"wrong search page: $result")
            s"answered sources=${result.total} first=${result.hits.head.chunk.id}"
          }
          rank(label, mode, scope, sources, pieces, plan, v)
        }
        measure(s"$label members n=$pieces") {
          val clause = MemberClause(LexicalRule.compileTerm(Vector(Word)), Vector.empty, Vector.empty)
          val result = read(_.members(MembersRequest(scope, ValueCorpus.Heads, Vector(clause), SourceOrder.Utf8, Deadline),
            Vector.empty[MemberRef])(_ :+ _))
          require(result.size == sources && result.zipWithIndex.forall((r, s) =>
            r.source == session(s) && r.matches == Vector(MemberMatch(0, 0, id(s * count / sessions)))), "wrong or short membership")
          s"answered witnesses=${result.size}"
        }
        val expectedValues = if (valueBytes == Word.length) List(ValueCount(Topic, sources.toLong))
          else List.tabulate(sources.min(ValuesQuery.MaxLimit))(s => ValueCount(pair(s).value, 1L))
        measure(s"$label values sessions=$sources") {
          val result = read(_.values(ValuesQuery(scope, ValueCorpus.Heads, Field, ValueOrder.ByValue, None, None,
            ValuesQuery.MaxLimit, ValuesBudget.Unrestricted)))
          require(result == expectedValues, s"wrong values: ${result.map(_.count)} expected ${expectedValues.map(_.count)}")
          s"answered values=${result.size}"
        }
        measure(s"$label facets sessions=$sources") {
          val result = read(_.facets(FacetsQuery(scope, ValueCorpus.Heads, Vector(FacetField(0, Field, ValuesQuery.MaxLimit)),
            ValuesBudget.Unrestricted)))
          require(result == expectedValues.zipWithIndex.map((v, i) => FacetValueCount(0, i + 1, v.value, v.count)), "wrong facets")
          s"answered buckets=${result.size}"
        }
      }
      val recordLimits = if (sessions > SmallRecordPage) Vector(SmallRecordPage, Page) else Vector(Page)
      recordLimits.foreach { limit =>
        measure(s"manifestRecords sessions=$sessions limit=$limit") {
          val result = read(_.manifestRecords(None, limit))
          require(result.map(_.source) == held.take(limit).map(_.source).toList, "wrong or short record page")
          s"answered records=${result.size}"
        }
      }
      val first = held.head
      for (n <- Vector(Page / 2, Page, Page + 1).filter(_ <= first.chunkCount)) {
        measure(s"manifestPieces page=$n") {
          val result = read(_.manifestPieces(first.source, first.pin, 0, n))
          require(result.size == n && result.zipWithIndex.forall((p, i) => p.ordinal == i && p.chunkId == id(i) && p.hasVector), "wrong or short piece page")
          s"answered pieces=${result.size}"
        }
        measure(s"publishedVectors page=$n") {
          val result = read(_.publishedVectors(first.source, first.pin, 0, n, Deadline)(_ == HeldAccess.Export(first)))
          require(result.held == first && result.pieces.size == n && result.pieces.zipWithIndex.forall((p, i) =>
            p.slot == i && p.chunkId == id(i) && p.components == vector(i)), "wrong or short vector page")
          s"answered vectors=${result.pieces.size}"
        }
      }
      val supplied = SourceProjection(first.source, Version, List.tabulate(first.chunkCount)(i => piece(i).chunk), Vector(pair(0)),
        Audience, true, false, None, Owners, Some(Owner))
      measure(s"outstanding pieces=${first.chunkCount}") {
        val result = read(_.outstanding(Seq(supplied)))
        require(result == Outstanding(Set.empty, Set.empty), s"unchanged projection is outstanding: $result")
        "answered unchanged"
      }
      val admissionFirst = read(_.admissionMemberships(None, 1))
      val admissionSecond = read(_.admissionMemberships(admissionFirst.next, 1))
      require((admissionFirst.rows ++ admissionSecond.rows).toSet == Set(AdmissionEdge(Owner, "group"), AdmissionEdge("reader", "group")) &&
        admissionSecond.next.isEmpty, "wrong or short admission page")
    }
  }

  def main(args: Array[String]): Unit = {
    val broadVectorRankOnly = args.drop(4).toList match {
      case Nil => false
      case List("--broad-vector-rank") => true
      case _ => throw new IllegalArgumentException("expected only --broad-vector-rank after the corpus shape")
    }
    require(args.length >= 4, "expected pieces, sessions, text bytes and value bytes")
    val Array(count, sessions, textBytes, valueBytes) = args.take(4).map(_.toInt): @unchecked
    require(sessions >= 1 && count >= sessions && count <= RetrievalUnit.MaxManifestPieces && sessions <= SourceIds.Max)
    require(textBytes >= Word.length && (valueBytes == Word.length || valueBytes >= session(0).length))
    Using.resource(new TestDatabase(OwnedServer.required)) { db =>
      val index = new ClickHouseRetrieval(Namespace, Some(Profile), Leg, None, RetrievalLayout.Manifest)
      ClickHouseEngine.resource(EngineConfig.production(db.endpoint)).use { engine =>
        engine.createTables(index.tables) *> cats.effect.IO.blocking(
          new Experiment(index.units(engine), count, sessions, textBytes, valueBytes).run(broadVectorRankOnly))
      }.unsafeRunSync()
    }
  }
}
