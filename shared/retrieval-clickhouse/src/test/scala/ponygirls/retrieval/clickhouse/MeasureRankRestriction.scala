package ponygirls.retrieval.clickhouse

import cats.effect.unsafe.implicits.global
import io.circe.Json
import io.circe.parser.parse
import io.circe.syntax.*
import java.net.URLEncoder
import java.nio.charset.StandardCharsets.UTF_8
import ponygirls.clickhouse.*
import ponygirls.retrieval.*
import ponygirls.retrieval.lexical.{LexicalRule, WordCandidates}
import scala.collection.mutable.ArrayBuffer

/** Off-lane owned-server measurement, not a timing test. The synthetic rows are the read-side projections;
  * they have one native piece/vector per head and one attribute (one pair page per Manifest head). */
object MeasureRankRestriction {
  private val Heads = 24506
  private val Dimensions = 256
  private val Batch = 512
  private val Leg = 1000
  private val WideTermBytes = 90000
  private val Owner = "owner"
  private val Reader = "reader"
  private val Group = "rank-group"
  private val Version = "measured"
  private val Word = "alpha"
  private val Field = AttributeKey.parse("topic")
  private val Value = AttributeValue("measured")
  private val Attribute = ProjectionAttribute(Field, Value)
  private val Profile = RetrievalProfile(EmbeddingSpace("fixture", "rank-restriction", Dimensions, false, "", "", "cosine"), "measured")
  private val Preferences = PreferenceRows("measure.preference", "rank-restriction/", Names.digest, "n1", "n2", defaultEnabled = true)
  private val Wanted = 1.0 :: List.fill(Dimensions - 1)(0.0)
  private val Namespace = "rank-restriction"
  private val SourcePrefix = "d0000000-0000-4000-8000-"
  private val GenerationPrefix = "e0000000-0000-4000-8000-"
  private def source(n: Int): String = SourcePrefix + f"$n%012d"
  private def generation(n: Int): String = GenerationPrefix + f"$n%012d"
  private val Sources = Vector.tabulate(Heads)(source)
  private val ScopeQuery = RetrievalScope(SourceAdmission.Reader(Reader), Vector(AttributeFilter.Equal(Field, Value)), false, EpochSeconds(0), None)
  private val Semantic = RankRequest(ScopeQuery, RetrievalMode.Semantic, None, Vector.empty, HybridReach.Embedded,
    WordCandidates.AllMatches, SemanticWindow.Chunks, RankRequest.SemanticScan.Completed, SourceOrder.Utf8, 1, RankPage.Page(0, 1), ReadDeadline.StoreDefault)
  private val Lexical = Semantic.copy(mode = RetrievalMode.Lexical, plan = Some(LexicalRule.compileWeb(Word)))

  private def quoted(text: String): String = s"unhex('${java.util.HexFormat.of().formatHex(text.getBytes(UTF_8))}')"
  private def constant(value: StagedValue): String = value match {
    case StagedValue.Text(s) => quoted(s)
    case StagedValue.Texts(xs) => xs.map(quoted).mkString("[", ",", "]")
    case StagedValue.Wholes(xs) => xs.mkString("[", ",", "]")
    case _ => throw new IllegalStateException("unexpected synthetic chunk column")
  }
  private def head(index: ClickHouseRetrieval, n: Int): Row = {
    val key = index.statements.key(Names.base64(source(n)))
    val g = generation(n)
    val owners = Vector(Preferences.key(Owner))
    val terms = SourceRow.scopeTerms(Set.empty, if (index.manifest) Vector.empty else Vector(Attribute)) :+
      SourceRow.admissionTerm(Names.base64(Owner))
    if (!index.manifest) SourceRow(Version, "digest", Profile.id, 0L, g, true, false, "", owners,
      false, terms, Some(Staged(g, 1)), Some(Staged(g, 1))).row(key)
    else Row(ManifestRows.Head, key, Json.obj("version" -> Version.asJson, "id" -> g.asJson, "generation" -> g.asJson,
      "profile" -> Profile.id.asJson, "space" -> Profile.space.id.asJson, "count" -> 1.asJson).noSpaces,
      Columns.empty.copy(s1 = key + "/metadata", n1 = SourceRow.Eligible, a1 = terms, a2 = owners))
  }
  private def load(db: TestDatabase, engine: ClickHouseEngine, index: ClickHouseRetrieval, heads: Int): Unit = {
    engine.createTables(index.tables).unsafeRunSync()
    engine.write { u =>
      u.put(Row(Names.Rule, index.namespaceKey, index.statements.ruleDigest, Columns.empty.copy(n1 = ClickHouseRetrieval.Layout)))
    }.unsafeRunSync()
    index.units(engine).unit { u =>
      List(Owner, Reader).foreach { account =>
        u.setAdmissionEnabled(account, true)
        u.setAdmissionMembership(account, Group, true)
      }
    }.unsafeRunSync()
    (0 until heads).grouped(Batch).foreach { group => engine.write { u =>
      group.foreach { n =>
        val row = head(index, n)
        u.put(row)
        val g = generation(n)
        if (index.manifest) {
          u.put(Row(ManifestRows.PairPage, row.key + "/metadata/0", "", Columns.empty.copy(s1 = row.columns.s1,
            a1 = SourceRow.scopeTerms(Set.empty, Vector(Attribute)))))
          val body = Json.obj("originSource" -> Names.base64(source(n)).asJson, "root" -> g.asJson, "partFirst" -> 0.asJson).noSpaces
          u.put(Row(ManifestRows.Range, row.key + "/range/0", body, Columns.empty.copy(s1 = g, s2 = g, n2 = 1L)))
        } else u.put(PublicationRow(g, Version, Profile.id, Profile.space.id, row.columns.a2, Some(Staged(g, 1)), Vector(g)).row(row.key))
      }
    }.unsafeRunSync() }
    val digits = "leftPad(toString(number), 12, '0')"
    val prefix = s"'${index.namespaceKey}', base64URLEncode(concat('$SourcePrefix', $digits)), concat('$GenerationPrefix', $digits), 0"
    val chunk = InputChunk("piece", Word, ChunkProvenance("body", None, None, None))
    val columns = ChunkRows.values(chunk).map(constant).mkString(", ")
    val chunks = if (index.manifest) Names.ManifestChunks else Names.Chunks
    db.command(s"INSERT INTO ${chunks.name} SELECT $prefix, $columns FROM numbers($heads)")
    val vector = s"arrayMap(i -> toFloat32(if(i = 0, 1, (number % 7) * 0.001)), range($Dimensions))"
    val values = if (index.manifest) s"arrayMap(x -> toUInt64(reinterpretAsUInt32(x)), $vector)" else vector
    db.command(s"INSERT INTO ${index.vectors.get.name} SELECT $prefix, $values FROM numbers($heads)")
  }

  private val LoadLimit = 90.0
  private val LoadPollMillis = 5000L
  private def loadAverage(): Double = java.nio.file.Files.readString(java.nio.file.Path.of("/proc/loadavg")).takeWhile(_ != ' ').toDouble
  private def waitForLoad(): Unit = while (loadAverage() >= LoadLimit) Thread.sleep(LoadPollMillis)
  private def encoded(text: String): Int = URLEncoder.encode(text, UTF_8).length
  private final class Observed(inner: Wire) extends Wire {
    private final case class Exchange(stage: String, target: Long, field: Int, body: Int, overlay: Boolean, rows: Long, admitted: Int, millis: Double)
    private val seen = ArrayBuffer.empty[Exchange]
    def send(r: WireRequest): WireAnswer = {
      val start = System.nanoTime()
      val a = inner.send(r)
      val millis = (System.nanoTime() - start) / 1e6
      val params = r.query.toMap
      val sql = params.getOrElse("query", new String(r.body, UTF_8))
      val stage = if (params.contains("param_rule_digest")) "binding"
        else if (sql.contains(" AS union_count")) "veto"
        else if (params.contains("param_frame")) "frame"
        else if (sql.contains(" AS generation FROM ")) "lookup"
        else "engine"
      val target = 1L + r.query.iterator.map((key, value) => encoded(key).toLong + encoded(value) + 2L).sum
      val rows = a.summary.flatMap(s => parse(s).toOption.flatMap(_.hcursor.get[String]("read_rows").toOption.flatMap(_.toLongOption))).getOrElse(0L)
      val admitted = if (stage == "lookup" && a.status == 200) a.body.count(_ == '\n'.toByte) else 0
      seen.synchronized { seen += Exchange(stage, target, r.query.iterator.map(p => encoded(p._2)).maxOption.getOrElse(0),
        r.body.length, r.contentType.exists(_.startsWith("multipart/")), rows, admitted, millis) }
      a
    }
    def measure[A](label: String)(run: => A): A = {
      waitForLoad()
      val before = seen.synchronized(seen.size)
      val start = System.nanoTime()
      try run finally {
        val millis = (System.nanoTime() - start) / 1e6
        val sent = seen.synchronized(seen.drop(before).toVector)
        println(f"$label elapsedMs=$millis%.1f load=${loadAverage()}%.2f requests=${sent.size}%d maxTarget=${sent.map(_.target).maxOption.getOrElse(0L)}%d")
        sent.groupBy(_.stage).toSeq.sortBy(_._1).foreach { (stage, group) =>
          println(f"  $stage n=${group.size}%d target=${group.map(_.target).sum}%d/${group.map(_.target).max}%d maxField=${group.map(_.field).max}%d " +
            f"body=${group.map(_.body.toLong).sum}%d/${group.map(_.body).max}%d overlayMax=${group.filter(_.overlay).map(_.body).maxOption.getOrElse(0)}%d " +
            f"rows=${group.map(_.rows).sum}%d returnedIds=${group.map(_.admitted).sum}%d wireMs=${group.map(_.millis).sum}%.1f")
        }
      }
    }
  }

  private def run(db: TestDatabase, engine: ClickHouseEngine, wire: Observed, index: ClickHouseRetrieval, heads: Int): Unit = {
    val layout = index.layout
    val sample = if (heads == Heads) Batch else 64
    wire.measure(s"$layout load heads=$heads pieces=$heads dimensions=$Dimensions")(load(db, engine, index, heads))
    val scope = Scope.checked(ScopeQuery)
    // Spread the sample through the namespace, so a prefix is not helped by selecting one contiguous run.
    val sampled = Vector.tabulate(sample)(i => Names.base64(Sources(i * heads / sample)))
    for (targeted <- List(false, true)) {
      val got = wire.measure(s"$layout lookup targeted=$targeted offered=${sampled.size}") {
        engine.read { view =>
          val batches = if (targeted) sampled.grouped(SnapshotTable.MaxPrefixes) else Iterator.single(sampled)
          batches.flatMap(batch => view.select(index.statements.headNames(scope, batch, targeted))(_.text("generation"))).toVector
        }.unsafeRunSync()
      }
      require(got.size == sampled.size)
    }
    def direct(keys: Vector[String]) = wire.measure(s"$layout direct predicate offered=${keys.size}") {
      val scoped = scope.copy(among = Some(IdScope.Keys(keys)))
      val sql = new RankSql(index, scoped, true, SourceOrder.Utf8)
      val query = sql.lexical(Lexical, RankWords.compile(Lexical.plan, Vector.empty, score = true), 0L, RankReadLimits.production.frameBytes)
      try {
        val result = engine.read(view => new RankRead(view, Lexical.deadline, index.rankReadLimits).frameWithin(query)).unsafeRunSync()
        require(result.total == keys.size)
        println(s"  direct answered total=${result.total}")
      } catch {
        case error: IllegalArgumentException if ScopeParameters.exceedsRequestBound(error) => println(s"  direct refused unsent: ${error.getMessage}")
      }
    }
    direct(sampled)
    if (heads == Heads) {
      val keys = Sources.map(Names.base64)
      // These equal-width IDs take 57 URL bytes each in the existing array syntax, ignoring the brackets.
      val fieldFit = (RequestLimits.server.valueBytes - 6) / 57
      direct(keys.take(fieldFit))
      direct(keys.take(fieldFit + 1))
      direct(keys)
      println(s"$layout direct packed key bytes before framing=${keys.iterator.map(_.length.toLong + 1L).sum - 1L}")
    }
    val store = index.units(engine)
    def ownHead(view: WriteView): Unit = {
      val row = head(index, 0)
      view.put(row.copy(columns = row.columns.copy(n1 = 0L)))
    }
    def restricted(r: RankRequest, count: Int): RankRequest = r.copy(restriction = Some(RankRestriction.of(Sources.take(count))))
    def rank(r: RankRequest, count: Int, overlay: Boolean): Either[RetrievalError, Ranked] = {
      def read(u: RetrievalReads): Ranked = u.rank(restricted(r, count), Option.unless(r.mode == RetrievalMode.Lexical)(Wanted))
      val work = if (!overlay) store.read(read) else engine.write { view =>
        ownHead(view)
        // A caught unsent refusal has no sticky engine failure; the overlay must not commit on either outcome.
        val outcome = try Right(read(index.reads(view))) catch { case e: RetrievalError => Left(e) }
        throw new OverlayResult(outcome)
      }
      try Right(work.unsafeRunSync()) catch {
        case e: OverlayResult => e.outcome
        case e: RetrievalError => Left(e)
      }
    }
    def measure(r: RankRequest, n: Int, overlay: Boolean, label: String): Boolean = {
      val intersected = r.scope.among.fold(n)(ids => Sources.take(n).count(ids.values))
      val admitted = intersected - (if (overlay) 1 else 0)
      wire.measure(s"$layout $label offered=$n intersected=$intersected admitted=$admitted pieces=$admitted dimensions=$Dimensions overlay=$overlay") {
        rank(r, n, overlay) match {
          case Right(answer) =>
            val expected = if (r.mode == RetrievalMode.Lexical) admitted else admitted.min(Leg)
            require(answer.total == expected && answer.refs.map(_.source) == List(source(if (!overlay) 0 else if (r.mode == RetrievalMode.Lexical) 1 else 7)))
            require(r.mode == RetrievalMode.Lexical || answer.legRows.contains(expected.toLong))
            println(s"  answered total=${answer.total}, leg=${answer.legRows}")
            true
          case Left(e) if e.reason.contains(UnavailableReason.CapacityExceeded) =>
            println(s"  whole refusal ${e.code}/${e.reason.get.id}")
            false
          case Left(e) => throw e
        }
      }
    }
    for (overlay <- List(false, true); n <- List(sample, heads); r <- List(Lexical, Semantic)) {
      require(measure(r, n, overlay, r.mode.toString))
    }
    val explicit = Semantic.copy(scope = ScopeQuery.copy(among = Some(SourceIds.of(Sources.take(sample).toSet))))
    require(measure(explicit, heads, false, "explicit intersection"))
    if (heads != Heads) return
    val near = Semantic.copy(excluded = Vector(LexicalRule.compileTerm(Vector("q" * WideTermBytes))))
    var passes = Batch
    var refuses = Heads
    require(measure(near, passes, true, s"boundary termBytes=$WideTermBytes"))
    require(!measure(near, refuses, true, s"boundary termBytes=$WideTermBytes"))
    while (refuses - passes > 1) {
      val middle = (passes + refuses) / 2
      if (measure(near, middle, true, s"boundary termBytes=$WideTermBytes")) passes = middle else refuses = middle
    }
    println(s"$layout boundary termBytes=$WideTermBytes overlay=true largestPass=$passes firstWholeRefusal=$refuses")
    // Inspect the exact unsent requests at the refusal to distinguish a URI bound from a field or SQL bound.
    val admitted = IdScope.PackedAdmittedGenerations(Vector.range(1, refuses).map(generation))
    val sql = new RankSql(index, scope.copy(filters = AttributeFilter.compile(Vector.empty), among = Some(admitted)), false, near.sourceOrder)
    val program = RankWords.compile(near.plan, near.excluded, score = true)
    val wanted = Singles.of(Wanted, Dimensions)
    val frameBytes = index.rankReadLimits.frameBytes
    val plans = List("selection" -> sql.vectorRank(near, program, wanted, 0L, frameBytes, None),
      "veto" -> sql.vectorVetoes(near, program, wanted, 0L, frameBytes))
    try engine.write { view =>
      ownHead(view)
      val read = new RankRead(view, near.deadline, index.rankReadLimits)
      plans.foreach { (label, query) =>
        try {
          read.frameWithin(query)
          throw new IllegalStateException(s"$label unexpectedly fits at the whole-refusal boundary")
        } catch {
          case e: IllegalArgumentException if ScopeParameters.exceedsRequestBound(e) => println(s"  $label unsent: ${e.getMessage}")
        }
      }
      throw new ProbeDone
    }.unsafeRunSync() catch { case _: ProbeDone => () }
  }
  private final class ProbeDone extends RuntimeException
  private final class OverlayResult(val outcome: Either[RetrievalError, Ranked]) extends RuntimeException

  def main(args: Array[String]): Unit = {
    val heads = args.toList match {
      case Nil => Heads
      case List("--smoke") => Batch
      case _ => throw new IllegalArgumentException("expected no arguments or --smoke")
    }
    for (layout <- List(RetrievalLayout.Direct, RetrievalLayout.Manifest)) {
      waitForLoad()
      val db = new TestDatabase(OwnedServer.required)
      try {
        val wire = new Observed(db.wire())
        val index = new ClickHouseRetrieval(Namespace, Some(Profile), Leg, Some(Preferences), layout)
        Engines.over(db, UnitLimits.production, wire).use(engine => cats.effect.IO.blocking(run(db, engine, wire, index, heads))).unsafeRunSync()
      } finally db.close()
    }
  }
}
