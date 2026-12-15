package chronicle.storage.clickhouse

import chronicle.*
import chronicle.api.*
import io.circe.parser
import java.lang.management.ManagementFactory
import java.nio.charset.StandardCharsets.UTF_8
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue
import ponygirls.auth.{IndexingChoice, IndexingService}
import ponygirls.clickhouse.{Columns, ReadView, Row, SnapshotTable, Wire as NativeWire, WireAnswer, WireRequest}
import scala.jdk.CollectionConverters.*

/** What the visible fold of a reader's standing costs on the wire of the dark ClickHouse store, and that it answers,
  * charges and refuses as the fold of separate reads does. The separate reads are the building blocks of
  * [[ClickHouseStandingRows]] asked one after another, as the fold asked them before its independent projections were
  * read in one statement ([[unbatched]]): the one fold that is read through the product's entrance and the one that is
  * read through them are taken from one snapshot each, on one store, and compared. The numbers (sends, rows and bytes
  * read, bytes returned, time, load) are printed and pinned nowhere: what is asserted is the relation. */
final class ClickHouseStandingBatchTest extends munit.FunSuite {
  override val munitTimeout = ClickHouseAdapter.LegBound
  import ChronicleKinds.*
  import EmbeddingSpaceSearchCases.{asking, byClauses, hits, near, rows, word}
  import EmbeddingStanding.Visible

  private def load: Double = ManagementFactory.getOperatingSystemMXBean.getSystemLoadAverage
  override def beforeEach(context: BeforeEach): Unit = {
    super.beforeEach(context)
    println(f"standing batch case start (load $load%.2f): ${context.test.name}")
  }
  override def afterEach(context: AfterEach): Unit = {
    println(f"standing batch case end (load $load%.2f): ${context.test.name}")
    super.afterEach(context)
  }

  /** One send of the engine, by its family: a statement of the standing fold carries the number of tables it reads. */
  private final case class Sent(family: String, millis: Long, rows: Long, bytes: Long, reply: Long, refused: Boolean, caps: Long, limit: Option[Long], kinds: List[String]) {
    def standing: Boolean = family.startsWith("standing")
  }
  private val Tables = "standing_rows(_[0-9]+)? AS \\(".r
  private val BytesLimit = "max_bytes_to_read=([0-9]+)".r
  private val Cap = "param_b[0-9]+cap".r
  /** The wire of the store, counting every send, the failed ones too, and forwarding each once. */
  private final class Counted(inner: NativeWire) extends NativeWire {
    private val record = new ConcurrentLinkedQueue[Sent]
    def sent: Vector[Sent] = record.iterator.asScala.toVector
    def send(request: WireRequest): WireAnswer = {
      val started = System.nanoTime()
      var answer = Option.empty[WireAnswer]
      try { val got = inner.send(request); answer = Some(got); got } finally {
        val text = ClickHouseFixture.text(request)
        val family = if (text.contains("FROM standing_rows")) s"standing(${Tables.findAllIn(text).size})" else ClickHouseFixture.named(request)
        val summary = answer.flatMap(_.summary).flatMap(parser.parse(_).toOption).map(_.hcursor)
        def number(name: String): Long = summary.flatMap(_.get[String](name).toOption).flatMap(_.toLongOption).getOrElse(0L)
        val caps = request.query.collect { case (name, value) if Cap.matches(name) => value.toLong }.sum
        record.add(Sent(family, (System.nanoTime() - started) / 1000000L, number("read_rows"), number("read_bytes"), answer.fold(0L)(_.body.length.toLong),
          answer.exists(_.exceptionCode.isDefined), caps, BytesLimit.findFirstMatchIn(text).map(_.group(1).toLong),
          request.query.collect { case (name, value) if name.startsWith("param_snapshot_kind_") => value }))
      }
    }
  }

  /** The sends of a standing fold among `sends`: its statements and the floor that follows each. */
  private def foldSends(sends: Vector[Sent]): Int = sends.indices.count(i => sends(i).standing || (i > 0 && sends(i - 1).standing && sends(i).family == "floor"))

  private def measured[A](counted: Counted, label: String)(work: => A): (A, Vector[Sent]) = {
    val mark = counted.sent.size
    val before = load
    val start = System.nanoTime()
    var result = Option.empty[A]
    def sent: Vector[Sent] = counted.sent.drop(mark)
    try { val got = work; result = Some(got); got } finally {
      val families = sent.map(_.family).foldLeft(List.empty[(String, Int)]) {
        case ((name, n) :: rest, family) if name == family => (name, n + 1) :: rest
        case (done, family) => (family, 1) :: done
      }.reverse.map((name, n) => if (n == 1) name else s"$name x$n").mkString(", ")
      println(f"standing batch $label: ${(System.nanoTime() - start) / 1e9}%.3f s; load $before%.2f -> $load%.2f; ${sent.size} sends " +
        s"(${sent.count(_.standing)} standing); ${sent.map(_.rows).sum} rows read, ${sent.map(_.bytes).sum} bytes read, ${sent.map(_.reply).sum} bytes returned; [$families]")
    }
    result.get -> sent
  }

  /** The fold as separate reads, each building block of the rows asked for itself and in the order of the fold. */
  private def unbatched(view: ReadView, storage: ClickHouseStorage, deployment: IndexProfile, reader: String, allowance: Long): Visible = {
    val native = new ClickHouseStandingRows(view, storage.indexingPolicy, allowance)
    Check(Keys.fits(reader) && native.enabled(Vector(reader)).nonEmpty, "unauthorized", "owner disabled")
    val enabled = reader +: native.enabled(native.peers(reader))
    val preferences = native.indexing(enabled)
    val consenting = enabled.filter(preferences(_).allowed)
    val targets = native.targets(consenting)
    val heads = native.liveHeads(consenting)
    val withHeads = heads.map(_.owner).distinct
    native.loadSpaces(withHeads.flatMap(targets.get), Vector.empty)
    var unknown = withHeads.exists(owner => targets.get(owner).flatMap(native.space).isEmpty)
    val counts = Array.fill(3)(0L)
    heads.grouped(SnapshotTable.MaxPrefixes).foreach { batch =>
      val publications = native.publications(native.sources(batch))
      native.loadSpaces(publications.map(_._2.profile), Vector.empty)
      val eligible = publications.collect { case (source, generation) if generation.revision == source.head &&
          targets.get(source.owner).contains(deployment.profile) && native.space(generation.profile).exists(_ != deployment.embedding.id) => source }
      val jobs = native.jobs(eligible, deployment.profile)
      publications.foreach { (source, generation) =>
        native.space(generation.profile) match {
          case None => unknown = true
          case Some(space) if space == deployment.embedding.id => counts(0) += 1L
          case Some(_) if jobs.get(source.id).exists(_.pending) => counts(1) += 1L
          case Some(_) => counts(2) += 1L
        }
      }
    }
    Visible(unknown, EmbeddingProgress(counts(0), counts(1), counts(2)))
  }

  /** What a reader is told: the result, or the refusal's type and state, and for a refusal the row its cause names, which
    * is all that tells one damaged row from another. */
  private def outcome(read: => Visible): String = try s"answered/$read" catch {
    case refusal: StorageFailure => s"${refusal.failureClass}/${refusal.state}/${Option(refusal.getCause).map(_.getMessage)}"
    case error: DomainError => error.code
  }

  private def publish(f: ManifestArchiveClickHouseFixture, owner: String, title: String): UUID =
    ManifestArchiveClickHouseMeasurement.publish(f, owner, ManifestArchiveClickHouseMeasurement.request(title, s"a session about the $word of $title"))._1

  /** The width of the old version that is planted beside the latest of two rows: either alone is read by one statement, both together are more than one statement may read. */
  private val WideBytes = 17 * 1024 * 1024
  private def sql(text: String): String = text.replace("\\", "\\\\").replace("'", "\\'")
  /** The newest version of a row as the server holds it, read straight from the table and not through the store. */
  private def newestBody(owned: ClickHouseFixture, kind: String, key: String): Option[String] =
    owned.db.rows(s"SELECT body FROM control WHERE kind = '${sql(kind)}' AND key = '${sql(key)}' ORDER BY seq DESC LIMIT 1").headOption.map(_.text("body"))
  /** A row's versions as the server holds them: how many, the widest body in bytes and the digest of the newest. */
  private def history(owned: ClickHouseFixture, row: Row): (Long, Long, String) = {
    val where = s"kind = '${sql(row.kind)}' AND key = '${sql(row.key)}'"
    val all = owned.db.rows(s"SELECT count() AS versions, max(length(body)) AS widest FROM control WHERE $where").head
    val (versions, widest) = (all.whole("versions"), all.whole("widest"))
    (versions, widest, owned.db.rows(s"SELECT lower(hex(SHA256(body))) AS digest FROM control WHERE $where ORDER BY seq DESC LIMIT 1").head.text("digest"))
  }
  private def digest(body: String): String = MessageDigest.getInstance("SHA-256").digest(body.getBytes(UTF_8)).map(byte => f"$byte%02x").mkString
  /** The least allowance at which `of` answers, where it is refused beneath. */
  private def least(of: Long => String): Long = {
    var (low, high) = (0L, 4L * 1024 * 1024)
    assert(of(high).startsWith("answered/"))
    while (low < high) {
      val middle = (low + high) / 2
      if (of(middle).startsWith("answered/")) high = middle else low = middle + 1
    }
    low
  }

  test("the four requests of two published sessions answer completely and read their standing in fewer statements than separate reads") { ClickHouseFixture { owned =>
    val config = Fixtures.config()
    val counted = new Counted(owned.db.wire())
    val f = measured(counted, "construct the fixture")(new ManifestArchiveClickHouseFixture(owned, config, counted))._1
    val ids = List("first", "second").map(title => measured(counted, s"publish $title")(publish(f, "a", title))._1)
    // The plant, read back from the server itself and not through the store: two heads, two publications, one owner.
    def held(kind: Kind): Long = owned.db.rows(s"SELECT count(DISTINCT key) AS n FROM control WHERE kind = '${kind.name}'").head.whole("n")
    assertEquals((held(Src), held(SrcBy), held(Gen)), (2L, 2L, 2L))
    val search = measured(counted, "open the door")(f.mcpSearch())._1
    val storage = f.nativeStore.storage
    val deployment = IndexProfileCatalog.current(config).preferred
    val port = new ClickHouseEmbeddingStanding(storage, deployment)
    val expected = Set.from(ids)

    val (separate, folded) = measured(counted, "the fold as separate reads")(storage.reading(view => unbatched(view, storage, deployment, "a", ClickHouseStandingRows.ReplyBytes)))
    val (direct, standing) = measured(counted, "the fold through the product")(storage.reading(view => port.on(view).visible("a")))
    assertEquals(direct, separate)
    assertEquals(direct, Visible(false, EmbeddingProgress(2, 0, 0)))
    val separately = folded.count(_.standing)
    assert(standing.count(_.standing) < separately, "the fold reads its independent projections in fewer standing statements than separate reads")

    List("cold", "warm").foreach { pass =>
      val mcp = measured(counted, s"MCP semantic search ($pass)")(hits(search.search("a", asking(SearchMode.Semantic), Some(near))))
      val table = measured(counted, s"Table mode:semantic ($pass)")(rows(f.door, "a", s"mode:semantic $word"))
      val clauses = measured(counted, s"Cards clauses mode:semantic ($pass)")(byClauses(f.door, "a", s"mode:semantic $word"))
      val progress = measured(counted, s"MCP progress ($pass)")(search.embeddingProgress("a"))
      assertEquals((mcp._1, table._1, clauses._1), (expected, expected, expected))
      assertEquals(progress._1, EmbeddingProgress(2, 0, 0))
      List(mcp, table, clauses, progress).foreach { (_, sent) =>
        assert(sent.count(_.standing) < separately, "a request reads its standing in fewer statements than separate reads")
        // The same request with its fold as separate reads: what it sent but for its own standing statements and their floors, and the separate fold's.
        val counterpart = sent.size - foldSends(sent) + foldSends(folded)
        assert(sent.size <= counterpart, s"a request sends no more than the same request with separate reads (${sent.size} against $counterpart)")
      }
    }
  }}

  test("the fold of a reader whose group holds an enabled owner, an owner without consent and its corrupted target descriptor answers as separate reads do, and is refused at the same allowance") { ClickHouseFixture { owned =>
    val config = Fixtures.config()
    val f = new ManifestArchiveClickHouseFixture(owned, config, owned.db.wire())
    val shared = new ClickHouseSharedDoorStore(f)
    List("a", "b", "c").foreach(publish(f, _, "plant"))
    shared.share("b", "a")
    shared.share("c", "a")
    shared.accounts.write { unit =>
      unit.accounts.indexing(IndexingService.Chronicle, shared.config.indexingPolicy).setChoice("c", IndexingChoice.Disable)
      ()
    }
    val storage = f.nativeStore.storage
    val deployment = IndexProfileCatalog.current(config).preferred
    // The private owner's target descriptor is damaged: a fold that read it for the owner it must not see would refuse.
    storage.writing(view => view.put(Row(Target.name, Target.key("c"), "not a descriptor", Columns.empty)))
    assertEquals(newestBody(owned, Target.name, Target.key("c")), Some("not a descriptor"))
    def batched(allowance: Long): String = outcome(storage.reading(view => new ClickHouseEmbeddingStanding(storage, deployment, allowance).on(view).visible("a")))
    def separate(allowance: Long): String = outcome(storage.reading(view => unbatched(view, storage, deployment, "a", allowance)))
    val roomy = ClickHouseStandingRows.ReplyBytes
    assertEquals(batched(roomy), separate(roomy))
    assertEquals(batched(roomy), s"answered/${Visible(false, EmbeddingProgress(2, 0, 0))}")
    // The least allowance at which the fold is answered, where it is refused beneath, is the same for both.
    val edge = least(separate)
    assertEquals(least(batched), edge)
    Seq(edge - 1, edge).foreach(allowance => assertEquals(batched(allowance), separate(allowance), s"allowance $allowance"))
    assert(batched(edge - 1).startsWith(s"${StorageFailureClass.UnitTooLarge}/"), "beneath the edge the fold is refused by its read allowance")
  }}

  test("a census of one head over the limit refuses the whole fold, and the census at the limit is answered, as separate reads do") { ClickHouseFixture { owned =>
    val config = Fixtures.config()
    val f = new ManifestArchiveClickHouseFixture(owned, config, owned.db.wire())
    publish(f, "a", "kept")
    val storage = f.nativeStore.storage
    val deployment = IndexProfileCatalog.current(config).preferred
    val limit = ClickHouseStandingRows.MaxHeads
    val zero = new UUID(0L, 0L)
    // Heads without a publication: they count in the census and in the canonical reads and are not classified.
    def plant(from: Int, until: Int): Unit = storage.writing { view =>
      (from until until).foreach { i =>
        val id = new UUID(3L, i.toLong)
        view.put(SrcRow.row(StoredSource(id, "a", chronicle.Wire.hash(id.toString), 1, zero, None, tombstone = false)))
        view.put(SrcByRow.row(HeadDescription("a", id, 1, 1, None, "")))
      }
    }
    def batched: Visible = storage.reading(view => new ClickHouseEmbeddingStanding(storage, deployment).on(view).visible("a"))
    def separate: Visible = storage.reading(view => unbatched(view, storage, deployment, "a", ClickHouseStandingRows.ReplyBytes))
    plant(0, limit - 1)
    assertEquals(batched, separate)
    assertEquals(batched, Visible(false, EmbeddingProgress(1, 0, 0)))
    plant(limit - 1, limit)
    val (one, other) = (intercept[StorageFailure](batched), intercept[StorageFailure](separate))
    assertEquals((one.failureClass, one.state), (StorageFailureClass.UnitTooLarge, Some("standing-heads")))
    assertEquals((one.failureClass, one.state), (other.failureClass, other.state))
  }}

  test("a malformed profile descriptor is refused before a canonical source that is missing, as separate reads refuse them, and a repaired one is not") { ClickHouseFixture { owned =>
    val config = Fixtures.config()
    val f = new ManifestArchiveClickHouseFixture(owned, config, owned.db.wire())
    publish(f, "a", "kept")
    val storage = f.nativeStore.storage
    val deployment = IndexProfileCatalog.current(config).preferred
    // A head that the census lists and the canonical sources do not hold, beside the profile of the owner's target.
    val orphan = SrcByRow.row(HeadDescription("a", new UUID(4L, 1L), 1, 1, None, ""))
    storage.writing(view => view.put(orphan))
    assertEquals(newestBody(owned, orphan.kind, orphan.key), Some(orphan.body))
    assertEquals(newestBody(owned, Src.name, Src.key(new UUID(4L, 1L))), None)
    def batched: String = outcome(storage.reading(view => new ClickHouseEmbeddingStanding(storage, deployment).on(view).visible("a")))
    def separate: String = outcome(storage.reading(view => unbatched(view, storage, deployment, "a", ClickHouseStandingRows.ReplyBytes)))
    val held = storage.reading(_.get(Profile.name, Profile.key(deployment.profile))).getOrElse(fail("the owner's target names no registered profile"))
    storage.writing(view => view.put(held.copy(body = "not a descriptor")))
    assertEquals(newestBody(owned, Profile.name, Profile.key(deployment.profile)), Some("not a descriptor"))
    assertEquals(batched, separate)
    assert(batched.contains(Profile.name), "the profile is the row refused")
    storage.writing(view => view.put(held))
    assertEquals(newestBody(owned, Profile.name, Profile.key(deployment.profile)), Some(held.body))
    assertEquals(batched, separate)
    assert(batched.contains(SrcBy.name), "the head without a canonical source is the row refused")
  }}

  test("the statements that read branches together hold a reply room within the allowance that is left, at the default allowance and at the least that answers") { ClickHouseFixture { owned =>
    val config = Fixtures.config()
    val counted = new Counted(owned.db.wire())
    val f = new ManifestArchiveClickHouseFixture(owned, config, counted)
    val shared = new ClickHouseSharedDoorStore(f)
    List("a", "b").foreach(publish(f, _, "plant"))
    shared.share("b", "a")
    val storage = f.nativeStore.storage
    val deployment = IndexProfileCatalog.current(config).preferred
    def batched(allowance: Long): String = outcome(storage.reading(view => new ClickHouseEmbeddingStanding(storage, deployment, allowance).on(view).visible("a")))
    def separate(allowance: Long): String = outcome(storage.reading(view => unbatched(view, storage, deployment, "a", allowance)))
    val edge = least(separate)
    Seq(ClickHouseStandingRows.ReplyBytes, edge, edge - 1).foreach { allowance =>
      val mark = counted.sent.size
      val told = batched(allowance)
      val together = counted.sent.drop(mark).filter(_.family == "standing(2)")
      together.foreach(sent => assert(sent.caps <= allowance, s"a statement of two reads has a reply room of ${sent.caps} bytes, the allowance is $allowance"))
      if (allowance == ClickHouseStandingRows.ReplyBytes) assert(together.nonEmpty, "the fold reads branches together at the default allowance")
      assertEquals(told, separate(allowance), s"allowance $allowance")
    }
  }}

  test("a pair whose branches each fit one statement's bytes limit and do not together is refused whole by its typed answer where separate reads answer") { ClickHouseFixture { owned =>
    val config = Fixtures.config()
    val counted = new Counted(owned.db.wire())
    val f = new ManifestArchiveClickHouseFixture(owned, config, counted)
    val id = publish(f, "a", "kept")
    val storage = f.nativeStore.storage
    val deployment = IndexProfileCatalog.current(config).preferred
    val profile = storage.reading(_.get(Profile.name, Profile.key(deployment.profile))).getOrElse(fail("the owner's target names no registered profile"))
    val source = storage.reading(_.get(Src.name, Src.key(id))).getOrElse(fail("the head has no canonical source"))
    // The profile and the canonical source of the first head are read together. An old version of each, wide, is read with them.
    val rows = List(profile, source)
    val before = rows.map(history(owned, _))
    val junk = "x" * WideBytes
    rows.foreach(row => storage.writing(view => view.put(row.copy(body = junk))))
    rows.foreach(row => storage.writing(view => view.put(row)))
    assertEquals(rows.map(history(owned, _)), before.map((versions, _, newest) => (versions + 2, WideBytes.toLong, newest)))
    assertEquals(rows.map(row => history(owned, row)._3), rows.map(row => digest(row.body)))

    val mark = counted.sent.size
    val separate = outcome(storage.reading(view => unbatched(view, storage, deployment, "a", ClickHouseStandingRows.ReplyBytes)))
    val read = counted.sent.drop(mark).filter(_.standing)
    // The bytes that each of the two kinds cost one statement of its own: the most that a statement of the separate fold read of it.
    val alone = List(Profile.name, Src.name).map(kind => read.filter(_.kinds == List(kind)).map(_.bytes).max)
    val later = counted.sent.size
    val refusal = intercept[StorageFailure](storage.reading(view => new ClickHouseEmbeddingStanding(storage, deployment).on(view).visible("a")))
    val together = counted.sent.drop(later)
    val limit = together.flatMap(_.limit).distinct.head
    println(s"standing batch bytes limit of one statement: $limit; read by the profile and by the canonical source as separate reads: $alone (together ${alone.sum}); " +
      s"the separate fold's statements by their tables and bytes read: ${read.map(sent => sent.kinds -> sent.bytes)}; refused: ${together.filter(_.refused).map(_.family)}")
    assertEquals(separate, s"answered/${Visible(false, EmbeddingProgress(1, 0, 0))}")
    assert(alone.forall(_ < limit), "each branch alone reads less than the limit")
    assert(alone.sum > limit, "the two together read more than the limit")
    assertEquals((refusal.failureClass, refusal.state), (StorageFailureClass.UnitTooLarge, Some("standing-scan")))
    assertEquals(together.filter(_.refused).map(_.family), Vector("standing(2)"))
  }}
}
