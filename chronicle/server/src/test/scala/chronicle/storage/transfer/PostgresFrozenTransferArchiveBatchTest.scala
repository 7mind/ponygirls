package chronicle.storage.transfer

import cats.effect.unsafe.implicits.global
import chronicle.{Wire as ProductWire, *}
import chronicle.api.{Message, RawFile}
import chronicle.storage.transfer.Manifest.*
import java.lang.reflect.{InvocationTargetException, Method, Proxy}
import java.nio.file.{Files, Path}
import java.sql.{Connection, DriverManager, PreparedStatement}
import java.util.{Properties, UUID}
import java.util.concurrent.atomic.AtomicLong
import ponygirls.runtime.JdbcConnectionFactory
import scala.jdk.CollectionConverters.*
import scala.util.Using

private[transfer] object PostgresFrozenTransferArchiveBatchFixture {
  import UploadFixtures.*

  final case class Cut(id: RevisionId, origin: ArchiveOrigin, records: Vector[Record.Message], keys: Vector[Record.RecordKey])

  def labels(tag: String, i: Int): Vector[String] = Vector(s"line-$tag-$i", s"other-$tag-$i")
  def inlet(messages: Vector[Message], legacy: Boolean, tag: String): chronicle.api.IngestRequest = {
    val raw = (0 until math.max(1, messages.size)).map { i =>
      val ids = labels(tag,i); s"""{"id":"${ids(0)}","uuid":"${ids(1)}"}"""
    }.toList
    val input = request(source().copy(collectorNamespace = tag), 0, Content(raw, messages.toList))
    if (legacy) input.copy(files = input.files :+ RawFile("empty", ProductWire.hash(""), "")) else input
  }
  def writeProduct(f: PostgresTransferFenceFixture.Fixture, input: chronicle.api.IngestRequest): (RevisionId, Option[java.util.UUID]) = {
    val archive = new PostgresArchive(f.db, f.config)
    val saved = archive.ingest("a", input)
    val revision = RevisionId(saved.sessionId, saved.revision)
    revision -> f.db.transaction(c => epochOf(c, revision.session, revision.revision))
  }
  def plant(f: PostgresTransferFenceFixture.Fixture, messages: Vector[Message], legacy: Boolean): Cut = {
    val tag = java.util.UUID.randomUUID().toString
    val (id, epoch) = writeProduct(f, inlet(messages, legacy, tag))
    require(epoch.isEmpty == legacy)
    expected(id, epoch, messages, tag)
  }
  def expected(revision: RevisionId, epoch: Option[java.util.UUID], messages: Vector[Message], tag: String): Cut = {
    val origin = epoch.fold[ArchiveOrigin](ArchiveOrigin.Legacy(revision))(ArchiveOrigin.Epoch.apply)
    val rows: Vector[Record.Message] = messages.zipWithIndex.map { (m, n) =>
      val json = ProductWire.encode(Message.codecJson, m)
      val bytes = canonicalJson(json)
      val value = if (bytes.size <= BlockBytes) Value.SemanticJson(json)
        else Value.Blocked(ValueForm.SemanticJson, ValueRef(bytes.size.toLong, Digest.hash(bytes)))
      Record.Message(origin, n, m.id, value)
    }
    val keys: Vector[Record.RecordKey] = if (epoch.isEmpty) Vector.empty else (0 until math.max(1,messages.size)).iterator.flatMap(i => labels(tag,i).map[Record.RecordKey] { label =>
      Record.RecordKey(origin, i, Digest.hash(utf8(label)))
    }).toVector
    Cut(revision, origin, rows, keys)
  }

  /** Counts the statements prepared and the commits made on every pooled connection of its Database, and the
    * time spent inside the statements by the family their text belongs to. */
  final class Counting extends JdbcConnectionFactory {
    val statements = new AtomicLong; val commits = new AtomicLong
    @volatile var profiling = false
    private val spent = new java.util.concurrent.ConcurrentHashMap[String, AtomicLong]
    private def family(sql: String): String =
      if (sql.contains("jsonb_path_exists")) "decimal-walk"
      else if (sql.contains("value::text")) "payload"
      else if (sql.contains("OPERATOR(pg_catalog.#>)")) "expansion"
      else if (sql.contains("pg_column_size")) "stored-size"
      else "order-fence-lookups"
    private def invoke(target: AnyRef, m: Method, args: Array[AnyRef]): AnyRef =
      try m.invoke(target, Option(args).getOrElse(Array.empty[AnyRef])*)
      catch { case e: InvocationTargetException => throw e.getCause }
    private def timed(sql: String, statement: PreparedStatement): PreparedStatement =
      classOf[PreparedStatement].cast(Proxy.newProxyInstance(classOf[PreparedStatement].getClassLoader, Array(classOf[PreparedStatement]), (_, m, a) => {
        val start = System.nanoTime()
        try invoke(statement, m, a)
        finally if (m.getName.startsWith("execute"))
          spent.computeIfAbsent(family(sql), _ => new AtomicLong).addAndGet(System.nanoTime() - start)
      }))
    def open(url: String, properties: Properties): Connection = {
      val c = DriverManager.getConnection(url, properties)
      classOf[Connection].cast(Proxy.newProxyInstance(classOf[Connection].getClassLoader, Array(classOf[Connection]), (_, m, a) => {
        m.getName match {
          case "prepareStatement" | "createStatement" | "prepareCall" => statements.incrementAndGet()
          case "commit" => commits.incrementAndGet()
          case _ => ()
        }
        val result = invoke(c, m, a)
        if (profiling && m.getName == "prepareStatement") timed(a(0).asInstanceOf[String], result.asInstanceOf[PreparedStatement]) else result
      }))
    }
    def nanos: Map[String, Long] = spent.asScala.view.mapValues(_.get).toMap
    def around[A](run: => A): (A, Long, Long) = {
      val s = statements.get; val c = commits.get
      val result = run
      (result, statements.get - s, commits.get - c)
    }
  }

  def remove(path: Path): Unit = Using.resource(Files.walk(path))(_.iterator().asScala.toVector.reverse.foreach(Files.delete))

  final class Open(db: Database, val base: Path) extends AutoCloseable {
    val fence = PostgresTransferFenceFixture.current(db)
    val frozen = fence.freeze(PostgresTransferFenceFixture.request()).unsafeRunSync()
    val snapshot = ExportWitness.Source(frozen).snapshot
    val orderKinds = Set(Kind.Origin, Kind.Message, Kind.RecordKey)
    private var held: Option[PostgresTransferOrderSeam.CombinedDirectory] = None
    def volume: PostgresTransferOrderSeam.CombinedDirectory = held.get
    var reader: PostgresFrozenTransferArchive = openReader()
    def reopen(): Unit = { close(); reader = openReader() }
    private def openReader(): PostgresFrozenTransferArchive = {

      val next = PostgresTransferOrderDirectory.open(base, frozen, Set(Kind.Message), orderKinds)
      held = Some(next)
      while (next.prepareStep() == PostgresTransferBlockSeam.DirectoryState.Checking) ()
      new PostgresFrozenTransferArchive(frozen, PostgresTransferDatumRenderer, next.order,
        new PostgresFrozenTransferArchiveFiles.Reads(None))
    }
    def close(): Unit = {
      val old = held
      held = None
      old.foreach(_.close())
    }
    def checked[A](use: PostgresTransferFence.ReadSession => A): A = fence.readFrozen(frozen)(use).unsafeRunSync()
    def step(kind: Kind, comparison: Boolean): Boolean = checked { s =>
      if (comparison) reader.compareStep(s, frozen, kind) else reader.prepareStep(s, frozen, kind)
    }
    def prepare(): Unit = prepare(orderKinds.toVector.sortBy(_.ordinal))
    def prepare(kinds: Vector[Kind]): Unit = Vector(false, true).foreach(comp => kinds.foreach(k => while (!step(k, comp)) ()))
    def page(kind: Kind, bounds: Bounds, after: Option[Cursor] = None): PostgresTransferBlockSeam.ParentPage =
      checked(s => reader.parents(s, frozen, kind, after, bounds))
    def cursor(r: Record): Cursor = Cursor(key(r).kind, snapshot, CursorPosition.Keyset(key(r)))
  }

  def use[A](f: PostgresTransferFenceFixture.Fixture)(run: Open => A): A = useWith(f.db)(run)
  def useWith[A](db: Database)(run: Open => A): A = {
    val path = Files.createTempDirectory(Path.of(sys.env("PONYGIRLS_OWNED_CHRONICLE_POSTGRES_ROOT")), "batch-volume-")
    try Using.resource(new Open(db, path))(run)
    finally remove(path)
  }
}

final class PostgresFrozenTransferArchiveBatchTest extends munit.FunSuite {
  import PostgresFrozenTransferArchiveBatchFixture.*
  import PostgresTransferFenceFixture.owned
  import PostgresTransferBlockSeam.Coordinate
  import PostgresTransferOrderSeam.*

  private def check(code: Refusal)(f: => Any): Unit = assertEquals(intercept[TransferFailure](f).code, code)
  private def messages(n: Int): Vector[Message] = Vector.tabulate(n)(i => Message(s"m-$i", None, "user", s"text $i", None, i))
  private val BlockedWidth = BlockBytes + 73
  private def series(tag: String, widths: Vector[Int]): Vector[Message] = {
    val random = new java.util.Random(tag.hashCode)
    widths.zipWithIndex.map((w, i) => Message(s"$tag-$i", None, "user", new String(Array.fill(w)((33 + random.nextInt(90)).toChar)), None, i))
  }
  private def epochId(cut: Cut): UUID = cut.origin match {
    case ArchiveOrigin.Epoch(e) => e
    case _ => fail("expected a product epoch")
  }
  private def sorted(cuts: Vector[Cut]): Vector[Record.Message] = cuts.flatMap(_.records).sortBy(key)(using keyOrder)
  /** Pages the way the greedy bounds dictate, from frames encoded independently of the reader. */
  private def pages[A <: Record](rows: Vector[A], bounds: Bounds): Vector[Vector[A]] = {
    def take(rest: Vector[A]): Vector[Vector[A]] = if (rest.isEmpty) Vector.empty else {
      var framed = 0L
      val page = rest.take(bounds.records).takeWhile { r =>
        val n = encode(r).size.toLong
        val fits = n <= bounds.bytes - framed
        if (fits) framed += n
        fits
      }
      page +: take(rest.drop(page.size))
    }
    take(rows)
  }
  private def walk(o: Open, kind: Kind, bounds: Bounds): Vector[PostgresTransferBlockSeam.ParentPage] = {
    val out = Vector.newBuilder[PostgresTransferBlockSeam.ParentPage]
    var after = Option.empty[Cursor]; var more = true
    while (more) {
      val page = o.page(kind, bounds, after)
      out += page; after = page.read.page.next; more = after.nonEmpty
      if (more) o.reopen()
    }
    out.result()
  }

  test("bounded keysets cross short cuts and verify the full sparse record key on resume") {
    owned { f =>
      f.db.initialize()
      val epoch = Vector(1, 0, 7, 1).map(n => plant(f, messages(n), legacy = false))
      val legacy = Vector(1, 0, 7, 1).map(n => plant(f, messages(n), legacy = true))
      use(f) { opened =>
        opened.prepare()
        val keys = epoch.flatMap(_.keys).sortBy(key)(using keyOrder)
        val tied = keys.sliding(2).collectFirst { case Vector(a, b) if a.origin == b.origin && a.index == b.index => a -> b }.get
        val (one, two) = tied
        val bad = one.copy(digest = Digest.hash(utf8("missing digest")))
        check(Refusal.InvalidCursor)(opened.page(Kind.RecordKey, Bounds.Production, Some(opened.cursor(bad))))
        val narrow = opened.page(Kind.RecordKey, Bounds(1, Bounds.Production.bytes), Some(opened.cursor(one)))
        assertEquals(narrow.read.page.records.map(encode), Vector(encode(two)))
        val expected = (epoch ++ legacy).flatMap(_.records).sortBy(key)(using keyOrder)
        val first = opened.page(Kind.Message, Bounds(5, Bounds.Production.bytes))
        assertEquals(first.read.page.records.map(encode), expected.take(5).map(encode))
        opened.reopen()
        val rest = opened.page(Kind.Message, Bounds.Production, first.read.page.next)
        assertEquals(rest.read.page.records.map(encode), expected.drop(5).map(encode))
        assertEquals(rest.read.page.next, None)
        // Every page width puts a digest tie, a short parent and the epoch to legacy transition on a page edge.
        Vector(1, 2, 3, 5).foreach { width =>
          val got = walk(opened, Kind.RecordKey, Bounds(width, Bounds.Production.bytes)).flatMap(_.read.page.records)
          assertEquals(got.map(encode), keys.map(encode), s"record keys at width $width")
        }
        Vector(1, 2, 3, 5).foreach { width =>
          val got = walk(opened, Kind.Message, Bounds(width, Bounds.Production.bytes)).flatMap(_.read.page.records)
          assertEquals(got.map(encode), expected.map(encode), s"messages at width $width")
        }
      }
    }
  }

  Vector(2, 4).foreach { missing =>
    test(s"compulsory epoch position $missing cannot be erased by the batch selection") {
      owned { f =>
        f.db.initialize()
        val written = plant(f, messages(5), legacy = false)
        f.db.transaction { c =>
          Sql.exec(c, "ALTER TABLE ch_epoch_messages DISABLE TRIGGER USER")
          Sql.exec(c, "DELETE FROM ch_epoch_messages WHERE epoch=? AND position=?", epochId(written), missing)
          Sql.exec(c, "ALTER TABLE ch_epoch_messages ENABLE TRIGGER USER")
        }
        use(f) { opened =>
          opened.prepare()
          check(Refusal.MissingLink)(opened.page(Kind.Message, Bounds.Production))
          check(Refusal.MissingLink)(opened.page(Kind.Message, Bounds(missing + 1, Bounds.Production.bytes)))
        }
      }
    }
  }

  Vector(2, 4).foreach { missing =>
    test(s"a missing epoch position $missing is refused by type by whichever page covers it") {
      owned { f =>
        f.db.initialize()
        val written = plant(f, messages(5), legacy = false)
        f.db.transaction { c =>
          Sql.exec(c, "ALTER TABLE ch_epoch_messages DISABLE TRIGGER USER")
          Sql.exec(c, "DELETE FROM ch_epoch_messages WHERE epoch=? AND position=?", epochId(written), missing)
          Sql.exec(c, "ALTER TABLE ch_epoch_messages ENABLE TRIGGER USER")
        }
        use(f) { opened =>
          opened.prepare()
          check(Refusal.MissingLink)(walk(opened, Kind.Message, Bounds(2, Bounds.Production.bytes)))
        }
      }
    }
  }

  test("an append cut with the same messages and a longer record end keeps both digests of every key") {
    import UploadFixtures.*
    owned { f =>
      f.db.initialize()
      val archive = new PostgresArchive(f.db, f.config)
      val uploads = new PostgresUploads(f.db, f.config, UploadPolicy.production)
      val src = source()
      val first = Content(List("""{"id":"a","uuid":"b"}"""), List(Message("m0", None, "user", "t0", None, 0)))
      val one = archive.ingest("a", request(src, 0, first))
      val delta = Content(List("""{"id":"more"}""", """{"id":"tail","uuid":"last"}"""), Nil)
      val grown = first ++ delta
      val pending = uploads.open("a", declaration(src, 1, grown, Some(first)))
      send(uploads, "a", pending.uploadId, part(0, delta))
      val two = uploads.commit("a", pending.uploadId)
      assertEquals(two.sessionId, one.sessionId)
      val epoch = f.db.transaction(c => epochOf(c, one.sessionId, one.revision)).get
      assertEquals(f.db.transaction(c => epochOf(c, two.sessionId, two.revision)), Some(epoch))
      val origin = ArchiveOrigin.Epoch(epoch)
      def keyOf(i: Int, label: String): Record = Record.RecordKey(origin, i, Digest.hash(utf8(label)))
      val keys = Vector(keyOf(0, "a"), keyOf(0, "b"), keyOf(1, "more"), keyOf(2, "last"), keyOf(2, "tail")).sortBy(key)(using keyOrder)
      val message = Record.Message(origin, 0, "m0", Value.SemanticJson(ProductWire.encode(Message.codecJson, first.messages.head)))
      use(f) { opened =>
        opened.prepare()
        Vector(1, 2, 3).foreach { width =>
          assertEquals(walk(opened, Kind.RecordKey, Bounds(width, Bounds.Production.bytes)).flatMap(_.read.page.records.map(encode)), keys.map(encode))
        }
        assertEquals(walk(opened, Kind.Message, Bounds.Production).flatMap(_.read.page.records.map(encode)), Vector(encode(message)))
      }
    }
  }

  test("a message cursor is resolved to its exact predecessor and refused when no such row is next") {
    owned { f =>
      f.db.initialize()
      val epoch = plant(f, messages(3), legacy = false)
      val legacy = plant(f, messages(3), legacy = true)
      val all = sorted(Vector(epoch, legacy))
      val stray: Record.Message = Record.Message(ArchiveOrigin.Epoch(UUID.randomUUID()), 0, "x", Value.SemanticJson(io.circe.Json.Null))
      use(f) { opened =>
        opened.prepare()
        val last = epoch.records.last
        val cursor = (r: Record.Message) => opened.cursor(r)
        check(Refusal.InvalidCursor)(opened.page(Kind.Message, Bounds.Production, Some(cursor(last.copy(position = epoch.records.size)))))
        check(Refusal.InvalidCursor)(opened.page(Kind.Message, Bounds.Production, Some(cursor(stray))))
        check(Refusal.InvalidCursor)(opened.page(Kind.Message, Bounds.Production, Some(cursor(legacy.records.last.copy(position = legacy.records.size)))))
        val rest = opened.page(Kind.Message, Bounds.Production, Some(cursor(last)))
        assertEquals(rest.read.page.records.map(encode), all.dropWhile(r => key(r) != key(last)).drop(1).map(encode))
      }
    }
  }

  test("a message cursor whose predecessor row is absent is refused, while a present one continues") {
    owned { f =>
      f.db.initialize()
      val epoch = plant(f, messages(4), legacy = false)
      f.db.transaction { c =>
        Sql.exec(c, "ALTER TABLE ch_epoch_messages DISABLE TRIGGER USER")
        Sql.exec(c, "DELETE FROM ch_epoch_messages WHERE epoch=? AND position=?", epochId(epoch), 1)
        Sql.exec(c, "ALTER TABLE ch_epoch_messages ENABLE TRIGGER USER")
      }
      use(f) { opened =>
        opened.prepare()
        check(Refusal.InvalidCursor)(opened.page(Kind.Message, Bounds.Production, Some(opened.cursor(epoch.records(1)))))
        check(Refusal.MissingLink)(opened.page(Kind.Message, Bounds.Production, Some(opened.cursor(epoch.records.head))))
        val rest = opened.page(Kind.Message, Bounds.Production, Some(opened.cursor(epoch.records(2))))
        assertEquals(rest.read.page.records.map(encode), Vector(encode(epoch.records(3))))
      }
    }
  }

  test("a blocked message just outside a fitting prefix is withheld once across the epoch to legacy transition") {
    owned { f =>
      f.db.initialize()
      val epoch = plant(f, series("blocked-epoch", Vector(16, BlockedWidth, 16, 16)), legacy = false)
      val legacy = plant(f, series("blocked-legacy", Vector(BlockedWidth, 16, 16)), legacy = true)
      val all = sorted(Vector(epoch, legacy))
      val withheld = all.collect { case r @ Record.Message(_, _, _, Value.Blocked(_, _)) => key(r) }.toSet
      assertEquals(withheld.size, 2)
      val sizes = all.map(r => encode(r).size.toLong).sorted
      val bounds = Bounds(Bounds.Production.records, sizes.takeRight(2).sum - 1)
      val expected = pages(all, bounds)
      assert(expected.size > 2)
      use(f) { opened =>
        opened.prepare()
        val got = walk(opened, Kind.Message, bounds)
        assertEquals(got.map(_.read.page.records.map(encode)), expected.map(_.map(encode)))
        got.zip(expected).foreach { (page, rows) =>
          assertEquals(page.fields.map(_.entry.parent).toSet, rows.map(key).filter(withheld).toSet)
          assertEquals(page.fields.size, page.fields.map(_.entry.parent).toSet.size)
        }
        assertEquals(got.flatMap(_.fields).map(_.entry.parent).toSet, withheld)
        // A bound below the first frame is refused, never read as the end of data.
        check(Refusal.Limit)(opened.page(Kind.Message, Bounds(Bounds.Production.records, encode(all.head).size.toLong - 1)))
      }
    }
  }

  test("a charge that stops a page leaves the next row next, through every cut and a reopen") {
    owned { f =>
      f.db.initialize()
      val epoch = plant(f, series("charge", Vector.fill(14)(300 * 1024)), legacy = false)
      val legacy = plant(f, series("charge-legacy", Vector.fill(6)(300 * 1024)), legacy = true)
      val all = sorted(Vector(epoch, legacy))
      use(f) { opened =>
        opened.prepare()
        val got = walk(opened, Kind.Message, Bounds.Production)
        assert(got.size > 1, "the charge did not cut the walk")
        assertEquals(got.flatMap(_.read.page.records).map(encode), all.map(encode))
        assertEquals(got.dropRight(1).map(_.read.page.next.nonEmpty).distinct, Vector(true))
      }
    }
  }

  test("the position census breaks at the first key after a reopen on a hole") {
    owned { f =>
      f.db.initialize()
      val unit = Bounds.Production.records
      val cut = plant(f, messages(2 * unit + 10), legacy = true)
      f.db.transaction { c =>
        Sql.exec(c, "ALTER TABLE ch_messages DISABLE TRIGGER USER")
        Sql.exec(c, "DELETE FROM ch_messages WHERE session_id=? AND revision=? AND position=?", cut.id.session, cut.id.revision, unit)
        Sql.exec(c, "ALTER TABLE ch_messages ENABLE TRIGGER USER")
      }
      use(f) { opened =>
        // The Origin certificate would refuse this hole first: here its directory is completed without a certificate,
        // as an older completed directory has it, so that only the position census can find the hole.
        val address = Address(Vector[Component](Coordinate.Id(cut.id.session), Coordinate.Number(cut.id.revision)), None)
        val identity = Identity.Fixed(Kind.Origin, Vector(Part.Archive(cut.origin)))
        val through = Frontier.At(0, address, None, None)
        val entered = Step(Frontier.Start, through, Vector(Entry(Span.One(identity), address)), Vector.empty, Set.empty)
        val ended = Step(through, Frontier.End, Vector.empty, Vector.empty, Set.empty)
        opened.checked { _ =>
          val p = opened.volume.order.partition(opened.frozen, Kind.Origin, _ => None)
          Vector(entered, ended).foreach(p.prepare); Vector(entered, ended).foreach(p.compare)
        }
        while (!opened.step(Kind.Message, comparison = false)) ()
        var frontier = Option.empty[Int]
        while (frontier.isEmpty) {
          assert(!opened.step(Kind.Message, comparison = true), "the census ended before a projection unit")
          opened.checked { _ => opened.volume.order.partition(opened.frozen, Kind.Message, _ => None).compared match {
            case Frontier.At(3, Address(Vector(_, _, Coordinate.Number(position)), None), _, _) => frontier = Some(position.toInt)
            case _ => ()
          }}
        }
        assertEquals(frontier, Some(unit - 1))
        opened.reopen()
        check(Refusal.InvalidDensity)(while (!opened.step(Kind.Message, comparison = true)) ())
      }
    }
  }

  test("the position census refuses a stray projection under an epoch") {
    owned { f =>
      f.db.initialize()
      val epoch = plant(f, messages(2), legacy = false)
      plant(f, messages(3), legacy = true)
      f.db.transaction(c => Sql.exec(c, "INSERT INTO ch_messages(session_id,revision,position,message_id,value) VALUES(?,?,0,'stray','{\"id\":\"stray\"}'::jsonb)",
        epoch.id.session, epoch.id.revision))
      use(f) { opened =>
        opened.prepare(Vector(Kind.Origin, Kind.RecordKey))
        while (!opened.step(Kind.Message, comparison = false)) ()
        check(Refusal.InvalidDensity)(while (!opened.step(Kind.Message, comparison = true)) ())
      }
    }
  }

  test("a prepared range whose locator names another cut of the same size is refused, and an omitted range by the comparison") {
    def forged(f: PostgresTransferFenceFixture.Fixture, cuts: Vector[Cut], locate: Cut => Cut, keep: Cut => Boolean)(run: Open => Unit): Unit = use(f) { opened =>
      opened.prepare(Vector(Kind.Origin, Kind.RecordKey))
      def address(r: RevisionId): Address = Address(Vector[Component](Coordinate.Id(r.session), Coordinate.Number(r.revision)), None)
      def edge(cut: Cut, n: Int): Identity = Identity.Fixed(Kind.Message, Vector(Part.Archive(cut.origin), Part.Num(n)))
      val entries = cuts.filter(keep).map(c => Entry(Span.Closed(edge(c, 0), edge(c, c.records.size - 1)), address(locate(c).id)))
      val through = Frontier.At(0, address(cuts.map(_.id).maxBy(r => (r.session.toString, r.revision))), None, None)
      opened.checked { _ =>
        val p = opened.volume.order.partition(opened.frozen, Kind.Message, _ => None)
        p.prepare(Step(Frontier.Start, through, entries, Vector.empty, Set.empty))
        p.prepare(Step(through, Frontier.End, Vector.empty, Vector.empty, Set.empty))
      }
      run(opened)
    }
    owned { f =>
      f.db.initialize()
      val cuts = Vector.fill(2)(plant(f, messages(3), legacy = false))
      forged(f, cuts, c => cuts.find(_ != c).get, _ => true)(o => check(Refusal.ManifestMismatch)(o.page(Kind.Message, Bounds.Production)))
    }
    owned { f =>
      f.db.initialize()
      val cuts = Vector.fill(2)(plant(f, messages(3), legacy = false))
      forged(f, cuts, identity, c => c != cuts.head)(o => check(Refusal.ManifestMismatch)(while (!o.step(Kind.Message, comparison = true)) ()))
    }
  }

  test("the statements of a full page do not grow with its rows") {
    owned { f =>
      f.db.initialize()
      val width = Bounds.Production.records
      val epoch = plant(f, messages(width + 5), legacy = false)
      plant(f, messages(width + 5), legacy = true)
      val counting = new Counting
      Using.resource(Database.withFactory(f.config, f.db.profiles, counting)) { db =>
        useWith(db) { opened =>
          opened.prepare()
          Vector(Kind.Message, Kind.RecordKey).foreach { kind =>
            val few = counting.around(opened.page(kind, Bounds(width / 16, Bounds.Production.bytes)))
            val full = counting.around(opened.page(kind, Bounds.Production))
            assertEquals(few._1.read.page.records.size, width / 16)
            assertEquals(full._1.read.page.records.size, width)
            assertEquals((full._2, full._3), (few._2, few._3), s"$kind statements and commits")
          }
          val resume = Some(opened.cursor(epoch.records.last))
          val few = counting.around(opened.page(Kind.Message, Bounds(width / 16, Bounds.Production.bytes), resume))
          val full = counting.around(opened.page(Kind.Message, Bounds.Production, resume))
          assertEquals(full._1.read.page.records.size, width)
          assertEquals((full._2, full._3), (few._2, few._3), "legacy messages statements and commits")
        }
      }
    }
  }
}
