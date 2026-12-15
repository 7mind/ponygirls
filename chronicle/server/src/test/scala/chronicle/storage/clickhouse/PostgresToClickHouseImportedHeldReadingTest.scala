package chronicle.storage.clickhouse

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.ProblemPassages.{Decision, Part, Point}
import chronicle.api.{Message, SourceIdentity, SearchFilter, SearchMode, SearchQuery}
import chronicle.plugins.{StoreLaunch, StoreModules}
import chronicle.storage.transfer.{CommitEvidence, NativeCost, Phase, Refusal, SourceStanding, TargetStanding, TransferCommandTestInputs, TransferFailure, TransferPairSupport as Pair}
import chronicle.storage.transfer.Manifest.Kind as Logical
import distage.{Module, ModuleDef}
import java.nio.file.{Files, Path}
import java.util.UUID
import java.util.concurrent.{CompletableFuture, CountDownLatch, ExecutionException}
import io.circe.{Json, JsonObject}
import ponygirls.auth.{IndexingChoice, IndexingPreferenceSql, IndexingService}
import ponygirls.clickhouse.{Endpoint, Row}
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*
import scala.util.Using

/** A PostgreSQL archive whose history was written through the product's own doors (an installed publication of two pieces, one published
  * without preparation and installed by the fill, an empty one and one omitted by a one-piece limit) is moved by the real unsliced
  * `migrate-store` command to an owned ClickHouse and started through the dark selected launcher. The stopped verbs then run by the product's
  * command path: `search-fill` answers what PostgreSQL's own answered for an equivalent history, and `search-verify-held` answers what a
  * ClickHouse store answers after the same history written natively. A refusal is told by its type or code, never by its text. */
private[clickhouse] object HeldReading {
  def load: String = StoreCommand.load

  /** The vector of a text, as the model gives it. */
  object Model extends Embedder {
    def vector(text: String): List[Double] = {
      val t = text.toLowerCase
      if (t.contains("harbor")) List(0.9013, 0.2234, 0.0517)
      else if (t.contains("meadow")) List(0.0372, 0.8841, 0.3329)
      else if (t.contains("quartz")) List(-0.0, -0.4521, 0.8873)
      else List(0.4912, 0.5137, -0.5083)
    }
    def documents(owner: String, text: List[String]): IO[List[List[Double]]] = IO.pure(text.map(vector))
    def query(owner: String, text: String): IO[List[Double]] = IO.pure(vector(text))
  }

  /** A passage for each message `n<k>-<label>` (the label is its summary and its tag), Context for `c<k>`. */
  final class Notes extends ScriptedAnnotator {
    def annotate(owner: String, window: ProblemPassages.Window, previous: Option[ProblemPassages.Carry]): IO[Decision] = IO {
      var open = previous.nonEmpty
      val decision = Decision(window.fragments.zipWithIndex.map { (fragment, i) =>
        val (start, end) = (Point(i, 0), Point(i + 1, 0))
        val label = fragment.messageId.dropWhile(_ != '-').drop(1)
        fragment.messageId.head match {
          case 'c' => Part.context(start, end)
          case kind =>
            val continued = open && (kind != 'n' || fragment.byteStart > 0)
            open = true
            Part(start, end, continued, if (label.isEmpty) "observation" else label, if (label.isEmpty) Nil else List(label))
        }
      })
      ProblemPassages.validate(window, previous.nonEmpty, decision)
      decision
    }
  }

  def shaped(base: Config): Config = {
    val hash = base.users.head.passwordHashFile
    val users = List("a" -> true, "b" -> true, "d" -> true).map((id, on) => UserConfig(id, id, hash, on, false))
    val on = base.copy(users = users)
    on.copy(indexingPolicy = on.indexingPolicy.copy(defaultEnabled = true))
  }
  def off(config: Config): Config = config.copy(indexingPolicy = config.indexingPolicy.copy(defaultEnabled = false))

  def choose(db: Database, config: Config, user: String, choice: IndexingChoice): Unit =
    db.transaction(c => IndexingPreferenceSql.store(c, IndexingService.Chronicle, config.indexingPolicy).setChoice(user, choice))

  private val sources = scala.collection.concurrent.TrieMap.empty[String, SourceIdentity]
  /** Revision `revision` + 1 of the session of `producer` (the first when `revision` is 0). */
  def requestOf(messages: List[Message], producer: String, revision: Int, project: String, tags: List[String]) = {
    val source = sources.getOrElseUpdate(producer, Fixtures.snapshot().source.copy(producerSessionId = producer))
    val base = PublicationFixtures.request(messages, Some(source), revision)
    base.copy(metadata = base.metadata.copy(title = s"title $producer", project = Some(project), tags = tags))
  }
  def put(archive: SessionArchive, owner: String, producer: String, messages: List[Message], project: String, tags: List[String]): UUID =
    archive.ingest(owner, requestOf(messages, producer, 0, project, tags)).sessionId
  def publish(worker: Worker): Unit = {
    var rounds = 0
    while (worker.once.unsafeRunSync()) { rounds += 1; munit.Assertions.assert(rounds < 64, "the worker did not settle") }
  }

  import PublicationFixtures.message
  val A1: List[Message] = List(message("n0-harbor", 0, "harbor amber lantern"), message("n1-meadow", 1, "meadow amber slate"))
  val D1: List[Message] = List(message("n0-alpha", 0, "slate ember lantern"))
  val B1: List[Message] = List(message("n0-alpha", 0, "quartz omitted one"), message("n1-beta", 1, "slate omitted two"))
  val M1: List[Message] = List(message("c0", 0, "context amber"))
  /** A passage and a Context message of 11 fragments of control characters, whose JSON is the full first window; the second revision appends a passage, so that
    * the next publication carries the first window. */
  val F1: List[Message] = List(message("n0-tie", 0, "shared finding zero"), message("c1", 1, "\u0001" * (11 * ProblemPassages.maximumFragmentBytes)))
  val F2: List[Message] = F1 :+ message("n2-zebra", 2, "zebra appended")
  /** The roles of the history, each with its owner. */
  val Roles: Vector[(String, String)] = Vector("a1" -> "a", "d1" -> "d", "b1" -> "b", "m1" -> "a", "f1" -> "a")
  type Ids = Map[String, UUID]

  /** The history through PostgreSQL's product: d1 is published without its preparation and installed by the product's fill. */
  def build(enabled: Config, db: Database): Ids = {
    val archive = new PostgresArchive(db, enabled)
    val small = new PostgresArchive(db, enabled) { override protected def piecesCountLimit: Int = 1 }
    val bare = new PostgresArchive(db, enabled) {
      override protected def piecesPreparationLane(lane: PiecesPreparation.CandidateLane): PiecesPreparation.CandidateLane = PiecesFillFixture.noPreparation(lane)
      override protected def installPreparedPieces(work: => Unit): Unit = ()
    }
    def worker(of: PostgresArchive): Worker = ModelFixtures.worker(of, new Notes, Model, enabled, logstage.IzLogger())
    List("a", "b", "d").foreach(choose(db, enabled, _, IndexingChoice.Enable))
    val d1 = put(bare, "d", "prod-d1", D1, "gamma", List("red")); publish(worker(bare))
    val b1 = put(small, "b", "prod-b1", B1, "beta", List("omitted")); publish(worker(small))
    val a1 = put(archive, "a", "prod-a1", A1, "alpha", List("red"))
    val m1 = put(archive, "a", "prod-m1", M1, "beta", List("plain"))
    val f1 = put(archive, "a", "prod-f1", F1, "alpha", List("tie")); publish(worker(archive))
    munit.Assertions.assertEquals(archive.fillPieces(d1, 64), PiecesFill.Outcome.Installed)
    Map("a1" -> a1, "d1" -> d1, "b1" -> b1, "m1" -> m1, "f1" -> f1)
  }

  /** One command of PostgreSQL's own, run on the equivalent history: its label, exit code and every line it printed. */
  final case class Twin(label: String, exit: Int, lines: List[String])
  def twins(served: Config): Vector[Twin] = {
    val json = IdentityCases.json(served, IdentityCases.declared(served))
    Vector("search-fill" -> List.empty[String], "search-verify" -> List("pieces"), "search-verify" -> List.empty[String]).map { (name, extra) =>
      val (exit, out, err) = IdentityCases.written(json)(path => IdentityCases.command((name :: path :: extra)*))
      Twin((name :: extra).mkString(" "), exit, out.linesIterator.toList ++ err)
    }
  }
  final case class Planted(ids: Ids, twins: Vector[Twin])

  /** The sessions a lexical search of `reader` finds, or the code the search answered instead. */
  def finds(search: SearchIndex, reader: String, text: String): Either[String, Set[UUID]] =
    try Right(search.search(reader, SearchQuery(text, SearchMode.Lexical, SearchFilter(None, None, None, None, Nil), 10, 0), SessionScope.none, None, ReadBudget.unrestricted).hits.map(_.session.id).toSet)
    catch { case e: DomainError => Left(e.code) }

  /** The store's own next publication of `f1`: an append over its full first window, published by a worker over the handle, so that the new
    * generation carries the first window from the head the store holds; then a search by a word of each revision. */
  def carry(root: Root, config: Config): Map[String, Either[String, Set[UUID]]] = {
    val archive = root.selected.archive
    archive.ingest("a", requestOf(F2, "prod-f1", 1, "alpha", List("tie")))
    publish(ModelFixtures.worker(archive, new Notes, Model, config, logstage.IzLogger()))
    Vector("finding", "zebra").map(word => word -> finds(root.search, "a", word)).toMap
  }

  // ---- the served store: the production graph with one more root --------------------------------------------------------------------------------

  final class Root(val selected: ClickHouseSelectedStore, val search: SearchIndex)
  private val graph: Module = StoreModules.production.overriddenBy(new ModuleDef {
    make[Embedder].fromValue(Model: Embedder)
    make[Root]
  })
  def serve(path: String): cats.effect.Resource[IO, DarkStoreProcess.Running[Root]] =
    DarkStoreProcess.serve[Root](path, graph, false, EmbeddingIdentity.Watch.production, _ => IO.unit)

  /** One command through the process entrance: its answer and every line it printed. */
  def command(path: String, name: String, arguments: String*): (scala.util.Try[Boolean], Vector[String]) = {
    val printed = Vector.newBuilder[String]
    val answer = scala.util.Try(DarkStoreProcess.command(path, StoreModules.production, StoreLaunch.Command(name, arguments.toList), EmbeddingIdentity.Watch.production,
      line => { printed += line; () }).unsafeRunSync())
    val lines = printed.result()
    val outcome = answer.fold(error => { val (stage, _, cause) = ponygirls.runtime.StartFailure.unstage(error)
      s"failed at stage $stage with ${cause.getClass.getName}${cause match { case e: DomainError => s" code=${e.code}"; case _ => "" }}" }, done => s"answered $done")
    println(s"  command $name ${arguments.toList}: $outcome; printed ${lines.size} lines:\n${lines.map(l => s"      | $l").mkString("\n")}")
    answer -> lines
  }

  /** The configuration file of the selected launcher for `config`, as the process reads it. */
  def configFile[A](config: Config, endpoint: Endpoint)(use: String => A): A = {
    val root = Iterator.iterate(Path.of("").toAbsolutePath)(_.getParent).takeWhile(_ != null).find(p => Files.isRegularFile(p.resolve("build.sbt"))).get.resolve(".local")
    Files.createDirectories(root)
    val dir = Files.createTempDirectory(root, "ih1-owned-")
    try {
      val section = Json.obj("url" -> Json.fromString(endpoint.uri.toString), "database" -> Json.fromString(endpoint.database), "user" -> Json.fromString(endpoint.user))
      val secret = endpoint.passwordFile.fold(section)(p => section.mapObject(_.add("passwordFile", Json.fromString(p.toString))))
      val shared = Json.obj("index" -> Json.fromString("shared"), "indexDeadlineMs" -> Json.fromLong(ArchiveSearchPolicy.statementDeadlineMillis))
      val input = IdentityCases.json(config, IdentityCases.declared(config)).mapObject { fields =>
        val indexing = fields("indexing").getOrElse(Json.obj()).deepMerge(Json.obj("defaultEnabled" -> Json.fromBoolean(config.indexingPolicy.defaultEnabled)))
        fields.add("indexing", indexing).add("storage", Json.fromString("clickhouse")).add("clickhouse", secret).add("search", shared)
      }
      use(Files.writeString(dir.resolve("chronicle.json"), input.noSpaces).toString)
    } finally Using.resource(Files.walk(dir))(_.iterator().asScala.toVector.reverse.foreach(Files.delete))
  }

  /** One transfer for a class, held open on a thread of its own until the class ends. */
  final class Hold[S](start: (S => Unit) => Unit) {
    private val ready = new CompletableFuture[S]
    private val done = new CountDownLatch(1)
    private val thread = new Thread(() => try start { state => ready.complete(state); done.await() } catch { case t: Throwable => ready.completeExceptionally(t); () }, "held-reading")
    thread.start()
    def state: S = try ready.get() catch { case e: ExecutionException => throw e.getCause }
    def release(): Unit = { done.countDown(); thread.join() }
  }
  final case class Arranged(w: StoreCommand.World, f: ClickHouseFixture, path: String, planted: Planted, served: Config)

  /** The PostgreSQL archive of the history, moved by the real command; the selected launcher's configuration file for the same declaration. */
  def arrange(publish: Arranged => Unit): Unit = Pair.postgres { base =>
    val enabled = shaped(base); val served = off(enabled)
    Pair.started(served) { db =>
      val ids = build(enabled, db)
      val twin = Pair.postgres { other =>
        val equivalent = shaped(other); val serving = off(equivalent)
        Pair.started(serving) { second => build(equivalent, second); twins(serving) }
      }
      ClickHouseFixture { f => TransferCommandTestInputs.scratch { dir =>
        val w = new StoreCommand.World(served, db, f, dir)
        try configFile(ClickHouseSelectedFixture.settings(served), f.db.endpoint) { path =>
          val started = System.nanoTime()
          // The units that copy pieces and their links: the cost each acknowledged beside the time since the previous unit's reply (the page's reading is in it).
          val pieces = scala.collection.mutable.ArrayBuffer.empty[(Int, NativeCost.ClickHouse, Int, Double)]
          var last = System.nanoTime()
          w.hooks.afterCommit = (unit, entry) => {
            val now = System.nanoTime()
            val kinds = unit.page.records.map(_.kind).toSet
            entry.evidence match {
              case CommitEvidence.ClickHouse(_, cost, stages) if kinds.exists(k => k == Logical.Piece || k == Logical.PieceLink) =>
                pieces += ((unit.page.records.size, cost, stages.size, (now - last) / 1e9))
              case _ => ()
            }
            last = now
          }
          val ran = w.invoke("run")
          println(s"  the units that copy pieces: ${pieces.size}; records ${pieces.map(_._1).sum}; rowVersions ${pieces.map(_._2.rowVersions).sum}; chargedBytes ${pieces.map(_._2.chargedBytes).sum}; " +
            f"stagedRows ${pieces.map(_._2.stagedRows).sum}; statementCharacters ${pieces.map(_._2.statementCharacters).sum}; staged statements ${pieces.map(_._3).sum}; seconds since the previous reply ${pieces.map(_._4).sum}%.1f")
          StoreCommand.same((ran.code, ran.out.size), (0, 1), ran.text)
          w.decision()
          w.sanitized(ran)
          println(f"  the unsliced command: ${(System.nanoTime() - started) / 1e9}%.1f s, load $load; physical rows/bytes (active parts): ${w.footprint()}; native units:\n    ${w.measure.summary}")
          publish(Arranged(w, f, path, Planted(ids, twin), served))
        } finally Using.resource(Files.walk(dir))(_.sorted(java.util.Comparator.reverseOrder[Path]()).iterator().asScala.filter(_ != dir).toVector).foreach(Files.delete)
      }}
    }
  }

  // ---- the native control: the same history written by ClickHouse's own writers --------------------------------------------------------------

  /** What the held reading is asked of one stored publication; read through a fresh store over the database, before any serving. */
  final case class Facts(pub: PublishedScope, derived: Vector[PieceRun], batches: Vector[StoredBatch], bodyCounts: Map[String, Long],
      vectorCounts: Map[String, Long], lexical: Vector[ClickHouseHeldPiecesRows.Posting], vectors: Vector[ClickHouseHeldPiecesRows.Posting],
      expected: Vector[Expected], generation: StoredGeneration, stored: Vector[(Long, String)])
  /** The expected side of a slot's two postings: what the held inventory derives from the publication's own piece. */
  final case class Expected(slot: Int, ranking: Option[Int], chunk: String, words: String, cost: Long, vector: String)

  /** The text of each piece's `value` as the table holds it, read on a connection of the fixture. */
  def storedValues(f: ClickHouseFixture, session: UUID): Vector[(Long, String)] =
    f.db.rows(s"SELECT ordinal, value FROM ${ChronicleTables.Pieces.name} WHERE source = '$session' ORDER BY ordinal").map(r => r.whole("ordinal") -> r.text("value")).toVector

  /** What the native writer stores as a piece's `value`: the codec's own encoding of the chunk. */
  def codecForm(text: String): String = Wire.encode(chronicle.api.Chunk.codecJson, Wire.decode(chronicle.api.Chunk.codecJson, Wire.parse(text))).noSpaces

  def facts(f: ClickHouseFixture, storage: ClickHouseStorage, deployed: IndexProfile, session: UUID): Facts = storage.reading { view =>
    import ChronicleKinds.{Batch, Gen, Pub, Src}
    val dims = deployed.embedding.dimensions
    val source = SrcRow.value(view.get(Src.name, Src.key(session)).get)
    val g = GenRow.value(view.get(Gen.name, Gen.key(session, source.published.get.generation)).get)
    val pub = PubRow.value(view.get(Pub.name, PubRow.key(source.owner, session)).get)
    val batches = ClickHouseHeldPiecesRows.directory(view, Batch, Batch.prefix(g.lineage, GenerationRows.Kind.Piece.sql), "1", Nil)(BatchRow.value).sortBy(_.lo)
    val derived = batches.map(b => PieceRun(b.stage, b.second, b.lo._2, b.hi._2))
    val native = new ClickHousePublicationPieces(view, storage.indexingPolicy, storage.knownProfiles)
    val plan = native.plan(PublicationPieces.Target.Published(session, g.id))
    val selected = native.pieces(plan, 0, g.pieces.max(1), PublicationPieces.Selection.Whole)
    val expected = selected.map { p =>
      val chunk = p.value.chunk
      val encoded = Wire.encode(chronicle.api.Chunk.codecJson, chunk)
      val vector = p.vector match {
        case PublicationPieces.VectorBits.Piece(bits) => Wire.hash(bits.map(Integer.toUnsignedString).mkString(","))
        case other => other.toString
      }
      Expected(p.slot, p.value.pin.rankingOrdinal, Wire.hash(encoded.noSpaces), Wire.hash(Generations.words(chunk)), ReadBudget.bytes(Json.obj("value" -> encoded)), vector)
    }
    Facts(pub, derived, batches, ClickHouseHeldPiecesRows.stagedCounts(view, source.owner, session, dims, batches, vectors = false),
      ClickHouseHeldPiecesRows.stagedCounts(view, source.owner, session, dims, batches, vectors = true),
      ClickHouseHeldPiecesRows.admitted(view, session, dims, vectors = false), ClickHouseHeldPiecesRows.admitted(view, session, dims, vectors = true), expected, g, storedValues(f, session))
  }

  /** The values of a publication as its store holds them, with each generated stage name replaced by its place of first mention. */
  def shape(f: Facts): Vector[String] = {
    val names = scala.collection.mutable.LinkedHashMap.empty[String, String]
    def stage(s: String): String = if (s.isEmpty) "-" else names.getOrElseUpdate(s, s"stage${names.size}")
    val g = f.generation
    Vector(s"generation count=${g.pieces} version=${g.version} revision=${g.revision} current=${g.published} form=${g.pieceForm}",
      s"publication current=${f.pub.current} retired=${f.pub.retired} version=${f.pub.version} runs=${f.pub.runs.map(r => (stage(r.stage), stage(r.vectors), r.lo, r.hi))}",
      s"derived runs=${f.derived.map(r => (stage(r.stage), stage(r.vectors), r.lo, r.hi))}",
      s"batches=${f.batches.map(b => (b.n, stage(b.stage), stage(b.second), b.lo, b.hi, b.step, b.rows))}",
      s"stage counts body=${f.bodyCounts.toVector.map((k, v) => stage(k) -> v).sortBy(_._1)} vectors=${f.vectorCounts.toVector.map((k, v) => stage(k) -> v).sortBy(_._1)}",
      s"lexical=${f.lexical.map(p => (stage(p.stage), p.slot, p.cost))}",
      s"vectors=${f.vectors.map(p => (stage(p.stage), p.slot, p.cost))}",
      s"stored values are the codec's encoding: ${f.stored.map((o, t) => o -> (t == codecForm(t)))}") ++
      f.expected.map(e => s"expected slot=${e.slot} ranking=${e.ranking} cost=${e.cost}")
  }

  /** What the importer and a native writer store alike: the generation's count and pointer, the scope row's flags, the slots its runs cover, each slot's posting
    * cost, and, for each store by itself, that its postings agree with its pieces (the held inventory's own comparison: digest, words, cost) and that its stored text
    * is the codec's encoding. The two stores' texts are not compared with each other (their ids differ).
    * The partition of the slots into runs, the parts' numbers and steps and the generation's vector form are the import's own and are only reported. */
  def common(f: Facts): Vector[String] = {
    val g = f.generation
    Vector(s"generation count=${g.pieces} version=${g.version} revision=${g.revision} published=${g.published}",
      s"publication current=${f.pub.current} retired=${f.pub.retired} version=${f.pub.version} slots=${f.pub.runs.flatMap(r => r.lo until r.hi)}",
      s"lexical=${f.lexical.map(p => (p.slot, p.cost))}", s"vectors=${f.vectors.map(p => (p.slot, p.cost))}",
      s"postings agree with their pieces: ${f.lexical.zip(f.expected).map((l, e) => l.digest == e.chunk && l.words == e.words && l.cost == e.cost)} ${f.vectors.zip(f.expected).map((v, e) => v.digest == e.vector)}",
      s"stored values are the codec's encoding: ${f.stored.map((o, t) => o -> (t == codecForm(t)))}") ++
      f.expected.map(e => s"expected slot=${e.slot} ranking=${e.ranking} cost=${e.cost}")
  }

  /** The values the inventory compares, both sides, for the deciding report. */
  def report(label: String, f: Facts): Unit = {
    println(s"  $label")
    shape(f).foreach(line => println(s"      $line"))
    println(s"      publication runs equal the batches' runs: ${f.pub.runs == f.derived}")
    val expected = f.expected
    f.lexical.zip(f.vectors).zipWithIndex.foreach { case ((l, v), i) =>
      val e = expected.lift(i)
      println(s"      slot $i: lexical slot=${l.slot} digest ${e.map(_.chunk == l.digest)} words ${e.map(_.words == l.words)} cost ${e.map(_.cost == l.cost)} (${l.cost} vs ${e.map(_.cost)}); " +
        s"vector slot=${v.slot} digest ${e.map(_.vector == v.digest)} cost ${v.cost}")
    }
    f.stored.foreach { (ordinal, text) =>
      val native = codecForm(text)
      println(s"      stored value of ordinal $ordinal is the codec's encoding: ${text == native}; stored: ${text.take(110)}; codec: ${native.take(110)}")
    }
    println(s"      lexical postings ${f.lexical.size}, vector postings ${f.vectors.size}, expected pieces ${expected.size}, ranking ordinals ${expected.map(_.ranking)}")
  }

  /** The live rows of the stage kinds, the lineage segments, the parts and, for the report only, the journal's attempts and the generations, as `control` holds them;
    * a generated id is `<uuid>` (`<id>` in its base64 form) and a digest `<hex>`, the rest is the stored value. */
  val Asserted: Vector[String] = Vector(ChronicleKinds.LSeg.name)
  val Reported: Vector[String] = Vector(ChronicleKinds.Batch.name, "ch.piecesprep", ChronicleKinds.Gen.name)
  def image(f: ClickHouseFixture): Map[String, Vector[String]] = {
    val uuid = "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}".r
    val hex = "[0-9a-f]{64}".r
    def normal(text: String): String = hex.replaceAllIn(uuid.replaceAllIn(text, "<uuid>"), "<hex>").replaceAll("[0-9]{13}-<uuid>", "<stage>").replaceAll("[A-Za-z0-9_-]{48}", "<id>")
    val list = (Asserted ++ Reported).map(k => s"'$k'").mkString(", ")
    val rows = f.db.rows("SELECT kind, key, argMax(body, seq) AS body, argMax(deleted, seq) AS gone, argMax(s1, seq) AS s1, argMax(s2, seq) AS s2, argMax(n1, seq) AS n1, " +
      s"argMax(n2, seq) AS n2, argMax(a1, seq) AS a1, argMax(a2, seq) AS a2 FROM control WHERE kind LIKE 'retrieval.stage-%' OR kind IN ($list) GROUP BY kind, key HAVING gone = 0").toVector
    rows.groupMap(_.text("kind"))(r => normal(s"${r.text("key")} | ${r.text("body")} | ${r.text("s1")} | ${r.text("s2")} | ${r.whole("n1")} | ${r.whole("n2")} | " +
      s"${r.texts("a1").mkString(",")} | ${r.texts("a2").mkString(",")}")).view.mapValues(_.sorted).toMap
  }

  // ---- plants: a stored row of the target changed in the store's own stored form, read back on another connection before the product is asked ----------------

  def put(f: ClickHouseFixture, row: Row): Unit = {
    StoreCommand.run(f.engine().write(_.put(row)))
    require(StoreCommand.run(f.engine().read(_.get(row.kind, row.key))).contains(row), "the planted row is not what the store holds")
  }
  /** The publication of a role as its store holds it now. */
  def storedFacts(f: ClickHouseFixture, config: Config, id: UUID): Facts =
    facts(f, f.storage(f.engine(), config), IndexProfileCatalog.current(config).preferred, id)
  /** A run's bounds moved by one slot (the first part now reaches into the second); the returned action puts the row back. */
  def moveRun(f: ClickHouseFixture, stored: Facts): () => Unit = {
    val b = stored.batches.head
    put(f, BatchRow.row(b.copy(hi = (b.hi._1, b.hi._2 + 1L))))
    () => put(f, BatchRow.row(b))
  }
  /** The publication row naming another generation; the returned action puts the row back. */
  def renameGeneration(f: ClickHouseFixture, stored: Facts): () => Unit = {
    put(f, PubRow.row(stored.pub.copy(generation = UUID.randomUUID())))
    () => put(f, PubRow.row(stored.pub))
  }
  /** The first slot's piece text with the same content in the reverse key order (the order of the source's JSON, not the codec's); the returned action puts the text back. */
  def reorderValue(f: ClickHouseFixture, stored: Facts): () => Unit = {
    val at = s"namespace = '${stored.pub.owner}' AND source = '${stored.pub.source}' AND stage = '${stored.pub.runs.head.stage}' AND ordinal = 0"
    def text = f.db.rows(s"SELECT value FROM ${ChronicleTables.Pieces.name} WHERE $at").map(_.text("value"))
    def write(value: String): Unit = {
      val escaped = value.replace("\\", "\\\\").replace("'", "\\'")
      f.db.command(s"ALTER TABLE ${ChronicleTables.Pieces.name} UPDATE value = '$escaped' WHERE $at SETTINGS mutations_sync=2")
      require(text == Vector(value))
    }
    val original = text
    require(original.size == 1)
    val reordered = Wire.parse(original.head).mapObject(o => JsonObject.fromIterable(o.toList.reverse)).noSpaces
    require(reordered != original.head)
    write(reordered)
    () => write(original.head)
  }
  /** The first slot's `words` text with the same words in the reverse order (the posting evidence counts them in any order, the held proof hashes the text);
    * the returned action puts the text back. */
  def reorderWords(f: ClickHouseFixture, stored: Facts): () => Unit = {
    val at = s"namespace = '${stored.pub.owner}' AND source = '${stored.pub.source}' AND stage = '${stored.pub.runs.head.stage}' AND ordinal = 0"
    def text = f.db.rows(s"SELECT words FROM ${ChronicleTables.Pieces.name} WHERE $at").map(_.text("words"))
    def write(value: String): Unit = {
      f.db.command(s"ALTER TABLE ${ChronicleTables.Pieces.name} UPDATE words = '$value' WHERE $at SETTINGS mutations_sync=2")
      require(text == Vector(value))
    }
    val original = text
    require(original.size == 1)
    val reordered = original.head.split(" ").reverse.mkString(" ")
    require(reordered != original.head && original.head.forall(c => c.isLetterOrDigit || c == ' '))
    write(reordered)
    () => write(original.head)
  }
  /** The first slot's lexical posting removed, counted again on another connection. */
  def dropPosting(f: ClickHouseFixture, stored: Facts): Unit = {
    val at = s"namespace = '${stored.pub.owner}' AND source = '${stored.pub.source}' AND stage = '${stored.pub.runs.head.stage}' AND ordinal = 0"
    def count = f.db.rows(s"SELECT count() AS n FROM ${ChronicleTables.Pieces.name} WHERE $at").head.whole("n")
    require(count == 1)
    f.db.command(s"ALTER TABLE ${ChronicleTables.Pieces.name} DELETE WHERE $at SETTINGS mutations_sync=2")
    require(count == 0)
  }
}

final class PostgresToClickHouseImportedHeldReadingTest extends munit.FunSuite {
  // Measured on 15 Dec 2026, largest completed case time (the class's one-time transfer): 822.8 s; other runs 733.1 s, 709.7 s and 699.6 s
  // (host load 12 to 57). The limit is three times the largest, rounded up to 15 s.
  override val munitTimeout: Duration = 2475.seconds
  import HeldReading.*

  private var held: Hold[Arranged] = null
  private def arranged: Arranged = { assume(held != null, "the transfer case did not start"); held.state }
  override def afterAll(): Unit = try if (held != null) held.release() finally super.afterAll()
  private def timed[A](name: String)(work: => A): A = {
    val before = load; val started = System.nanoTime()
    try work finally println(f"held reading case '$name' completed in ${(System.nanoTime() - started) / 1e9}%.1f s, load $before -> $load")
  }
  private def named(ids: Ids)(line: String): String = ids.foldLeft(line) { case (text, (role, id)) => text.replace(id.toString, role) }

  private type Verbs = Map[String, (scala.util.Try[Boolean], Vector[String])]
  private def runVerbs(path: String, all: Vector[(String, List[String])]): Verbs =
    all.map((name, extra) => s"$name ${extra.mkString(" ")}".trim -> command(path, name, extra*)).toMap
  private val Stopped = Vector("search-fill" -> Nil, "search-verify" -> List("pieces"), "search-verify" -> Nil, "search-verify-held" -> Nil)
  private val Carried = Vector("search-verify" -> List("pieces"), "search-verify-held" -> Nil)
  private def roleSets(ids: Ids)(found: Map[String, Either[String, Set[UUID]]]): Map[String, Either[String, Set[String]]] =
    found.map((word, answer) => word -> answer.map(_.map(id => ids.collectFirst { case (role, `id`) => role }.getOrElse(id.toString))))
  private def factsOf(f: ClickHouseFixture, config: Config, ids: Ids): Map[String, Facts] = {
    val storage = f.storage(f.engine(), config)
    val deployed = IndexProfileCatalog.current(config).preferred
    ids.map((role, id) => role -> scala.util.Try(HeldReading.facts(f, storage, deployed, id))).collect { case (role, scala.util.Success(x)) => role -> x }
  }

  /** What a ClickHouse store answers after the same history written by its own writers, and after the next publication of `f1` that carries its first window. */
  private final case class NativeControl(ids: Ids, facts: Map[String, Facts], stopped: Verbs, carriedFacts: Map[String, Facts], carried: Verbs,
      searches: Map[String, Either[String, Set[String]]], image: Map[String, Vector[String]])
  private lazy val control: NativeControl = {
    val equivalent = shaped(Fixtures.config())
    ClickHouseFixture { nf =>
      configFile(ClickHouseSelectedFixture.settings(equivalent), nf.db.endpoint) { path =>
        val ids = serve(path).use { running => IO.blocking {
          val native = running.root.selected.native
          val ordinary = running.root.selected.archive
          def worker(of: SessionArchive): Worker = ModelFixtures.worker(of, new Notes, Model, equivalent, logstage.IzLogger())
          // The omission of a publication whose count is above the limit, and the publication whose preparation is not made: both as ClickHouse's own writers leave them.
          val limited = new ForwardingArchive(ordinary) { override def publishProblems(claim: Claim, rows: ProblemRows): Boolean = native.publishWithPieces(claim, rows, 1) }
          val bare = new ForwardingArchive(ordinary) { override def publishProblems(claim: Claim, rows: ProblemRows): Boolean = native.publishProblems(claim, rows) }
          val d1 = put(bare, "d", "prod-d1", D1, "gamma", List("red")); publish(worker(bare))
          val b1 = put(limited, "b", "prod-b1", B1, "beta", List("omitted")); publish(worker(limited))
          val a1 = put(ordinary, "a", "prod-a1", A1, "alpha", List("red"))
          val m1 = put(ordinary, "a", "prod-m1", M1, "beta", List("plain"))
          val f1 = put(ordinary, "a", "prod-f1", F1, "alpha", List("tie")); publish(worker(ordinary))
          Map("a1" -> a1, "d1" -> d1, "b1" -> b1, "m1" -> m1, "f1" -> f1)
        }}.unsafeRunSync()
        val stopped = runVerbs(path, Stopped)
        val rows = image(nf)
        val first = factsOf(nf, equivalent, ids)
        val found = serve(path).use(running => IO.blocking(carry(running.root, equivalent))).unsafeRunSync()
        val carried = runVerbs(path, Carried)
        NativeControl(ids, first, stopped, factsOf(nf, equivalent, ids).filter(_._1 == "f1"), carried, roleSets(ids)(found), rows)
      }
    }
  }

  test("a PostgreSQL archive of installed, filled, empty and omitted publications moves by the unsliced command") {
    timed("transfer") {
      held = new Hold[Arranged](publish => arrange(publish))
      val a = held.state
      assertEquals(a.planted.ids.keySet, Roles.map(_._1).toSet)
    }
  }

  test("the held reading's facts of each imported publication beside those of a native store after the same history, before any serving") {
    timed("facts") {
      val a = arranged
      val imported = a.planted.ids.map((role, id) => role -> scala.util.Try(factsOf(a.f, a.served, Map(role -> id))(role)))
      val native = control.facts
      imported.toVector.sortBy(_._1).foreach {
        case (role, scala.util.Success(f)) => report(s"the import, $role", f)
        case (role, scala.util.Failure(e)) => println(s"  the import, $role: no facts (${e.getClass.getName})")
      }
      native.toVector.sortBy(_._1).foreach((role, f) => report(s"the native store, $role", f))
      val differing = native.keySet.toVector.sorted.flatMap { role =>
        imported(role).toOption.flatMap { i =>
          val (n, m) = (common(native(role)), common(i))
          Option.when(n != m)(s"$role\n      native: ${n.diff(m).mkString("\n              ")}\n      import: ${m.diff(n).mkString("\n              ")}")
        }
      }
      differing.foreach(d => println(s"  DIFFERENT $d"))
      // The stage rows, the lineage segments, the parts, the journal's attempts and the generations, beside a native store's: the segments by value and the stage rows by count are asserted, the rest reported.
      val rows = image(a.f)
      (rows.keySet ++ control.image.keySet).toVector.sorted.foreach { kind =>
        val (i, n) = (rows.getOrElse(kind, Vector.empty), control.image.getOrElse(kind, Vector.empty))
        println(s"  rows of $kind: import ${i.size}, native ${n.size}${if (i == n) ", equal" else ""}")
        if (i != n) { println(s"      import only: ${i.diff(n).take(4).mkString("\n                   ")}"); println(s"      native only: ${n.diff(i).take(4).mkString("\n                   ")}") }
      }
      val stage = (rows.keySet ++ control.image.keySet).filter(k => k.startsWith("retrieval.stage-") || Asserted.contains(k)).toVector.sorted
      // The segments are equal by value and every stage kind has as many rows. The stage rows' own values differ (the import's installed heads carry `restored`, its versions `held`
      // beside `latest`, its mode `Float16`): they are the importer's search-pieces family, reported above and not asserted here.
      assertEquals(Asserted.map(k => k -> rows.getOrElse(k, Vector.empty)), Asserted.map(k => k -> control.image.getOrElse(k, Vector.empty)))
      assertEquals(stage.map(k => k -> rows.getOrElse(k, Vector.empty).size), stage.map(k => k -> control.image.getOrElse(k, Vector.empty).size))
      assertEquals(differing, Vector.empty[String])
    }
  }

  test("the stopped verbs on the started import: the ordinary and the held fill walks and both verifiers answer what PostgreSQL and a native store answer after the same history") {
    timed("stopped verbs") {
      val a = arranged
      serve(a.path).use(_ => IO.unit).unsafeRunSync()
      val answers = runVerbs(a.path, Stopped)
      a.planted.twins.foreach(t => println(s"  PostgreSQL ${t.label}: exit ${t.exit}; ${t.lines.size} lines:\n${t.lines.map(l => s"      | $l").mkString("\n")}"))
      def counts(lines: Seq[String], prefix: String): Map[String, String] =
        lines.reverseIterator.find(_.startsWith(prefix)).fold(Map.empty[String, String])(l => "(\\S+?)=(\\S+)".r.findAllMatchIn(l).map(m => m.group(1) -> m.group(2)).toMap)
      // Each verb is judged on its own: a verb that disagrees does not hide the verdicts of the others.
      val disagreements = a.planted.twins.flatMap { twin =>
        val (answer, lines) = answers(twin.label)
        scala.util.Try {
          assertEquals(answer.toOption.contains(true), twin.exit == 0, s"the verdict of ${twin.label}")
          val prefix = if (twin.label == "search-fill") "search-fill examined=" else "search-verify final"
          val (mine, theirs) = (counts(lines, prefix), counts(twin.lines, prefix))
          val shared = mine.keySet intersect theirs.keySet
          assert(theirs.nonEmpty && shared.nonEmpty, s"the final line of ${twin.label} is not told by both stores")
          assertEquals(mine.filter(kv => shared(kv._1)), theirs.filter(kv => shared(kv._1)), s"the counts of ${twin.label}")
        }.failed.toOption.map(e => s"${twin.label}: ${e.getMessage.linesIterator.take(3).mkString(" / ")}")
      }
      // The held verifier is told by its findings, by role, and by its verdict.
      val (importedHeld, importedLines) = answers("search-verify-held")
      val (nativeHeld, nativeLines) = control.stopped("search-verify-held")
      val verdict = scala.util.Try {
        assertEquals(importedHeld.toOption, nativeHeld.toOption, "the verdict of search-verify-held")
        assertEquals(importedLines.map(named(a.planted.ids)).toSet, nativeLines.map(named(control.ids)).toSet, "the findings of search-verify-held")
      }.failed.toOption.map(e => s"search-verify-held: ${e.getMessage.linesIterator.take(6).mkString(" / ")}")
      assertEquals(disagreements ++ verdict, Vector.empty[String])
    }
  }

  test("the store's own next publication of a session over a full first window, which carries that window from the imported head: the shared search finds it by a word of each revision, the verifiers answer what a native store's do, and its rows are a native store's") {
    timed("carried publication") {
      val a = arranged
      val found = serve(a.path).use(running => IO.blocking(carry(running.root, a.served))).unsafeRunSync()
      val searches = roleSets(a.planted.ids)(found)
      println(s"  the searches after the carried publication, by role: $searches; a native store's: ${control.searches}")
      val answers = runVerbs(a.path, Carried)
      val imported = scala.util.Try(factsOf(a.f, a.served, a.planted.ids.filter(_._1 == "f1"))("f1"))
      imported.foreach(f => report("the import, f1, carried", f))
      control.carriedFacts.foreach((role, f) => report(s"the native store, $role, carried", f))
      val disagreements = Vector(
        scala.util.Try(assertEquals(searches, control.searches, "the searches")),
        scala.util.Try(assertEquals(imported.map(common).toOption, control.carriedFacts.get("f1").map(common), "the rows of the carried generation")),
        scala.util.Try {
          val (verdict, lines) = answers("search-verify-held")
          val (nativeVerdict, nativeLines) = control.carried("search-verify-held")
          assertEquals(verdict.toOption, nativeVerdict.toOption, "the verdict of search-verify-held")
          assertEquals(lines.map(named(a.planted.ids)).toSet, nativeLines.map(named(control.ids)).toSet, "the findings of search-verify-held")
        },
        scala.util.Try(assertEquals(answers("search-verify pieces")._1.toOption, control.carried("search-verify pieces")._1.toOption, "the verdict of search-verify pieces"))
      ).flatMap(_.failed.toOption.map(e => e.getMessage.linesIterator.take(6).mkString(" / ")))
      assertEquals(disagreements, Vector.empty[String])
    }
  }
  test("serve, release, serve again: the verbs and a search through the second handle answer what the first answered") {
    timed("restart") {
      val a = arranged
      val (nativeVerdict, nativeLines) = control.carried("search-verify-held")
      def round(): (Map[String, Either[String, Set[String]]], Vector[(String, Vector[String])]) = {
        val searched = serve(a.path).use(running => IO.blocking(Map("harbor" -> finds(running.root.search, "a", "harbor"), "slate" -> finds(running.root.search, "d", "slate"),
          "finding" -> finds(running.root.search, "a", "finding")))).unsafeRunSync()
        val answers = runVerbs(a.path, Stopped)
        // Each round's answers are the expected ones, not only each other's: the fill walks complete, both verifiers pass, the held verifier is the native control's.
        assertEquals(answers("search-fill")._1.toOption, Some(true))
        assert(answers("search-fill")._2.contains("search-fill final ordinary=true held=true complete=true"), answers("search-fill")._2.toString)
        assertEquals((answers("search-verify pieces")._1.toOption, answers("search-verify")._1.toOption), (Some(true), Some(true)))
        assertEquals(answers("search-verify-held")._1.toOption, nativeVerdict.toOption)
        assertEquals(answers("search-verify-held")._2.map(named(a.planted.ids)).toSet, nativeLines.map(named(control.ids)).toSet)
        val lines = answers.toVector.sortBy(_._1).map((label, answered) => label -> (s"answered ${answered._1.toOption}" +: answered._2.map(named(a.planted.ids))))
        (roleSets(a.planted.ids)(searched), lines)
      }
      val first = round()
      val second = round()
      assertEquals(second, first)
      assertEquals(first._1, Map[String, Either[String, Set[String]]]("harbor" -> Right(Set("a1")), "slate" -> Right(Set("d1")), "finding" -> Right(Set("f1"))))
    }
  }

  test("one planted loss on the completed import: the held verifier reports that publication, and only it") {
    timed("planted loss") {
      val a = arranged
      val before = runVerbs(a.path, Stopped)("search-verify-held")._2.map(named(a.planted.ids)).toSet
      dropPosting(a.f, storedFacts(a.f, a.served, a.planted.ids("a1")))
      val (answer, lines) = runVerbs(a.path, Stopped)("search-verify-held")
      val after = lines.map(named(a.planted.ids)).toSet
      assertEquals(answer.toOption, Some(false))
      assertEquals(after -- before, Set("search-verify-held Legacy(Posting) publication session=a1 slot=- count=-"))
      assertEquals((before -- after).size, 1)
      assert((before -- after).forall(_.contains("session=a1")), (before -- after).toString)
    }
  }
}

/** A staged import: the target at Ready, the source Frozen. One stored row of a publication is changed at a time, in the store's own stored form and read back
  * before the command is resumed: each is refused before Verified, by its code, and nothing is verified, completed or retired. */
final class PostgresToClickHouseImportedHeldReadingProofTest extends munit.FunSuite {
  // Measured on 15 Dec 2026, largest completed case time: 310.6 s; other runs 304.0 s, 295.1 s and 293.8 s (host load 12 to 42). The limit is
  // three times the largest, rounded up to 15 s.
  override val munitTimeout: Duration = 945.seconds
  import HeldReading.*

  test("a run's bounds, a publication row naming another generation and a lost posting are each refused before Verified, and nothing is retired") {
    val before = load; val started = System.nanoTime()
    Pair.postgres { base =>
      val enabled = shaped(base); val served = off(enabled)
      Pair.started(served) { db =>
        choose(db, enabled, "a", IndexingChoice.Enable)
        val archive = new PostgresArchive(db, enabled)
        val a1 = put(archive, "a", "prod-a1", A1, "alpha", List("red"))
        publish(ModelFixtures.worker(archive, new Notes, Model, enabled, logstage.IzLogger()))
        ClickHouseFixture { f => TransferCommandTestInputs.scratch { dir =>
          val w = new StoreCommand.World(served, db, f, dir)
          try {
            w.hooks.afterFill = entry => if (entry.next.phase == Phase.Ready) throw TransferFailure(Refusal.Interrupted)
            val first = w.invoke("run")
            StoreCommand.same((first.code, first.unknown, first.refusal), (1, true, None), first.text)
            w.hooks.afterFill = _ => ()
            val SourceStanding.Frozen(frozen) = w.sourceNow(): @unchecked
            val TargetStanding.Reserved(reservation, progress) = w.targetNow(Some(frozen)): @unchecked
            StoreCommand.same(progress.phase, Phase.Ready)
            val stored = storedFacts(f, served, a1)
            // What a refused readback leaves: the source Frozen, the target at the same Ready, nothing verified, retired or completed.
            def refused(what: String, code: Refusal, kind: String): Unit = {
              val head = w.head(); val receipts = w.ledger()
              val ran = w.invoke("resume")
              println(s"  $what: refused code=${ran.refusal} kind=${ran.kind} range=${ran.range} phase=${ran.phaseAtRefusal}")
              StoreCommand.same(ran.code, 1, ran.text)
              StoreCommand.same((ran.refusal, ran.kind, ran.phaseAtRefusal, ran.unknown), (Some(code.toString), Some(kind), Some("Readback"), false), ran.text)
              StoreCommand.same(w.sourceNow(), SourceStanding.Frozen(frozen))
              StoreCommand.same(w.targetNow(Some(frozen)), TargetStanding.Reserved(reservation, progress))
              StoreCommand.same(w.head(), head)
              StoreCommand.same(w.ledger(), receipts)
              assert(!w.ledger().contains("ch.transfer.verified") && !w.ledger().contains("ch.transfer.complete"))
              w.sanitized(ran)
            }
            val restoreRun = moveRun(f, stored); refused("a run's bounds changed", Refusal.InvalidInterval, "Generation"); restoreRun()
            val restoreName = renameGeneration(f, stored); refused("the publication row names another generation", Refusal.ManifestMismatch, "Generation"); restoreName()
            val restoreText = reorderValue(f, stored); refused("a piece's text in the key order of the source's JSON", Refusal.InvalidBytes, "Generation"); restoreText()
            val restoreWords = reorderWords(f, stored); refused("a posting's words in another order", Refusal.ManifestMismatch, "Piece"); restoreWords()
            dropPosting(f, stored); refused("a posting row removed", Refusal.InvalidDensity, "Generation")
          } finally Using.resource(Files.walk(dir))(_.sorted(java.util.Comparator.reverseOrder[Path]()).iterator().asScala.filter(_ != dir).toVector).foreach(Files.delete)
        }}
      }
    }
    println(f"held reading proof case completed in ${(System.nanoTime() - started) / 1e9}%.1f s, load $before -> $load")
  }
}
