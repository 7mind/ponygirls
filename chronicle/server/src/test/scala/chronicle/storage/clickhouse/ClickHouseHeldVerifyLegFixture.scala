package chronicle.storage.clickhouse

import chronicle.*
import chronicle.PiecesPreparationContract.Owner
import io.circe.Json
import java.nio.charset.StandardCharsets.UTF_8
import java.util.{Base64, UUID}
import java.util.concurrent.{ConcurrentHashMap, CopyOnWriteArrayList}
import ponygirls.clickhouse.{KeyRange, Row as NativeRow}
import ponygirls.retrieval.*
import ponygirls.retrieval.clickhouse.ChronicleTransitionCensus

/** The store-neutral held verifier contract's seams over ClickHouse's actual joined Archive: the neutral
  * [[ClickHouseHeldSwitchLegFixture]] supplies the product's switch lane, and the verifier's lane is a fresh
  * [[ClickHouseHeldReading]] `observe`/`open` of the named deployment (the earlier archive of a case is its peer's storage;
  * every other archive is one that the case itself started and this fixture recorded). The real legacy search and fill come
  * from [[ClickHouseFillLegFixture]] over [[ClickHouseHeldProofLegFixture]], in one owned database for each case.
  *
  * Every plant is made in ClickHouse's own stored form and read back by a storage of its own, never the verifier's lane:
  *  - a physical row of a table (a legacy posting, a held vector, a stored piece) is removed or updated by one statement of
  *    the database, and the read-back is the whole of every table before and after: the one row gone or replaced, every other
  *    row of every table (the journal included, in `control`) exactly as before;
  *  - a row of the control table (the installed head, its pair page, a stored range) is rewritten through the store's own
  *    `writing` with its kind and key kept: the row found must be the one named, the row after is that one with one field
  *    changed (a difference of exactly that path), every other row of the watched kinds is as before, no other table changed,
  *    and the installed life, head (the pin) and stage status are as before;
  *  - where the retrieval port reads a plant, what it answers is checked: the changed record, the neighbours of a changed
  *    slot, the refusal of a missing one;
  *  - a slot of the logical publication is resolved to its physical row through the stored range that holds it: its origin
  *    source, its first stored position and its two stages. */
private[clickhouse] final class ClickHouseHeldVerifyLegFixture extends PiecesPreparationContract.Backend {
  import ClickHouseHeldProofLegFixture.Archive
  import ChronicleKinds.{Gen, HeldRestore, HeldRestoreAnchor, Pub, Src}
  import munit.Assertions.*

  val forms = List(SpaceForm.Piece)
  val pieceCountSealCursor: Boolean = ClickHouseFillLegFixture.pieceCountSealCursor

  // The cases of one suite run one after another; a plant that the verifier's second look runs arrives on another thread.
  @volatile private var running = Option.empty[Case]

  def use(config: Config, form: SpaceForm)(work: PiecesPreparationContract.Fixture => Unit): Unit =
    ClickHouseFillLegFixture.use(config, form)(inner => within(inner, config, work))
  def withAlternate(config: Config, catalog: IndexProfileCatalog)(work: PiecesPreparationContract.Fixture => Unit): Unit =
    ClickHouseFillLegFixture.withAlternate(config, catalog)(inner => within(inner, config, work))
  private def within(inner: PiecesPreparationContract.Fixture, config: Config, work: PiecesPreparationContract.Fixture => Unit): Unit = {
    val made = new Case(inner, config)
    running = Some(made)
    try work(made) finally running = None
  }
  private def current: Case = running.getOrElse(fail("no case of this fixture is running"))

  /** The fill fixture's, except that every transition archive it returns is recorded. The earlier archive is the fill
    * fixture's private wrapper, not a joined Archive: its handle is the case's peer, which shares the database. */
  private final class Case(inner: PiecesPreparationContract.Fixture, val config: Config) extends PiecesPreparationContract.Fixture {
    export inner.{readTransition as _, startTransitionProfile as _, *}
    val initial: Archive = ClickHouseHeldProofLegFixture.archive(inner.competing)
    private val started = new CopyOnWriteArrayList[Archive]()
    val independents = new ConcurrentHashMap[Archive, ClickHouseSearchUnits]()
    def startTransitionProfile(settings: Config): (SessionArchive, Auth) = {
      val result = inner.startTransitionProfile(settings)
      started.add(ClickHouseHeldProofLegFixture.archive(result._1))
      result
    }
    /** After a deployment the journal and the indexes are read through that deployment's units: the earlier archive's reader has
      * the earlier profile. */
    def readTransition[A](work: (PiecesPreparationJournal.Journal, RetrievalReads, RetrievalReads, AnyRef) => A): A =
      if (started.isEmpty) inner.readTransition(work)
      else started.get(started.size - 1).units.readSnapshot { (view, _, pieces, heads) =>
        val reading = ClickHousePiecesJournal.read(view)
        val journal = new PiecesPreparationJournal.Journal {
          export reading.{history, latest}
          def openCount(key: PiecesPreparationJournal.Key): Int = outside
          def replacement(key: PiecesPreparationJournal.Key, fill: Boolean, version: String, life: Incarnation): Option[PiecesPreparationJournal.Attempt] = outside
          def record(attempt: PiecesPreparationJournal.Attempt, replaced: Option[PiecesPreparationJournal.Attempt]): Unit = outside
          def switched(attempt: PiecesPreparationJournal.Attempt, receipt: PiecesPreparationJournal.Receipt): Unit = outside
        }
        work(journal, pieces, heads, ChronicleTransitionCensus.read(view, Vector(SessionProjection.piecesNamespace, SessionProjection.headsNamespace)))
      }
    private def outside: Nothing = throw new UnsupportedOperationException("not a held verifier fixture operation")
    def knows(h: Archive): Boolean = (h eq initial) || started.contains(h)
  }

  /** The joined Archive of an archive the case holds: the case's own earlier archive is its peer, every other one was
    * recorded when the case started it. */
  def handle(a: SessionArchive): Archive = {
    val c = current
    if (a eq c.archive) c.initial
    else {
      val h = ClickHouseHeldProofLegFixture.archive(a)
      assert(c.knows(h), "an archive of no case of this fixture")
      h
    }
  }

  /** A storage of an engine of its own over the database: the read-back of every plant. */
  private def independent(h: Archive): ClickHouseSearchUnits = {
    val c = current
    c.independents.computeIfAbsent(h, _ => new ClickHouseSearchUnits(h.db.storage(h.db.engine(), c.config), h.catalog.preferred))
  }
  private def seen[A](h: Archive)(work: RetrievalReads => A): A = independent(h).readSnapshot((_, _, index, _) => work(index))

  def verifyLane(a: SessionArchive): HeldSearchVerify.Lane = {
    val h = handle(a)
    ClickHouseHeldVerifyFixture.lane(h.native, h.catalog)
  }
  def switchLane(a: SessionArchive): HeldRestoreSwitch.Lane = ClickHouseHeldSwitchLegFixture.lane(a)

  // ---- the stored forms --------------------------------------------------------------------------------------------------

  private val Head = "retrieval.stage-head"
  private val Pair = "retrieval.stage-pair-page"
  private val Description = "retrieval.stage-description"
  private val Range = "retrieval.stage-range"
  private val HeldVectors = "retrieval_manifest_held_vectors"
  private def encoded(s: String) = Base64.getUrlEncoder.withoutPadding().encodeToString(s.getBytes(UTF_8))
  private val Namespace = encoded(SessionProjection.piecesNamespace)
  private def base(source: String) = s"$Namespace/${encoded(source)}"
  private def sql(s: String): String = "'" + s.replace("\\", "\\\\").replace("'", "\\'") + "'"
  private def rangePrefix(t: StageToken) =
    s"${base(t.source)}/${"%019d".formatLocal(java.util.Locale.ROOT, t.incarnation.epoch)}/${encoded(t.id)}/"
  private def parsed(text: String): Json = io.circe.parser.parse(text).fold(e => fail(s"a body is not JSON: $e"), identity)

  /** The leaves at which two bodies differ: a path for each, where a value of another type or a missing member is one. */
  private def differences(a: Json, b: Json, path: String = ""): List[String] = (a.asObject, b.asObject) match {
    case (Some(x), Some(y)) => (x.keys.toList ++ y.keys.toList).distinct.flatMap { k =>
      (x(k), y(k)) match {
        case (Some(p), Some(q)) => differences(p, q, s"$path/$k")
        case _ => List(s"$path/$k")
      }
    }
    case _ => (a.asArray, b.asArray) match {
      case (Some(x), Some(y)) if x.size == y.size => x.zip(y).zipWithIndex.flatMap { case ((p, q), i) => differences(p, q, s"$path/$i") }.toList
      case _ => if (a == b) Nil else List(path)
    }
  }

  /** Every row of every table the plants may touch, as the database holds it, in one sorted text each: the tables of the
    * store's retrieval layout, the legacy postings and vectors, and `control` (the journals, the heads, the pins). */
  private def tables(h: Archive): Map[String, Vector[String]] = {
    val db = h.db.db
    val width = h.catalog.preferred.embedding.dimensions
    val wanted = (Vector("control", ChronicleTables.Pieces.name, ChronicleTables.vectors(width).name) ++ h.units.tables.map(_.name)).distinct
    val existing = db.rows("SELECT name FROM system.tables WHERE database = currentDatabase()").map(_.text("name")).toSet
    wanted.filter(existing).map(t => t -> db.rows(s"SELECT toString(tuple(*)) AS r FROM $t ORDER BY r").map(_.text("r"))).toMap
  }

  /** The rows of the watched kinds, by kind and key, read in one fresh snapshot of an engine of its own: the held-restore row
    * and its anchor, every head of the namespace, the stored ranges of the token, and the installed head's description root
    * and pair pages. */
  private def logical(h: Archive, id: UUID, t: StageToken): Map[(String, String), NativeRow] = independent(h).readSnapshot { (view, _, _, _) =>
    val rows = Map.newBuilder[(String, String), NativeRow]
    def keep(found: Iterable[NativeRow]): Unit = found.foreach(r => rows += (r.kind, r.key) -> r)
    keep(view.get(HeldRestore.name, HeldRestore.key(id)))
    keep(view.get(HeldRestoreAnchor.name, ClickHouseHeldRestoreRows.anchorKey(id, t.incarnation, t.version)))
    keep(view.range(KeyRange(Head, s"$Namespace/", None, 256, reverse = false)))
    keep(view.range(KeyRange(Range, rangePrefix(t), None, 64, reverse = false)))
    view.get(Head, base(t.source)).foreach { head =>
      keep(view.get(Description, head.columns.s1))
      keep(view.range(KeyRange(Pair, head.columns.s1 + "/", None, 64, reverse = false)))
    }
    rows.result()
  }
  private def ranges(h: Archive, t: StageToken): Vector[NativeRow] =
    independent(h).readSnapshot((view, _, _, _) => view.range(KeyRange(Range, rangePrefix(t), None, 64, reverse = false)))

  /** The state that no plant may change: the installed life, the installed head (the pin) and the stage's status. */
  private def point(h: Archive, t: StageToken) = seen(h)(ix => (ix.incarnation(t.source), ix.manifestHead(t.source), ix.stageStatus(t)))

  /** The one stored range that holds the logical slot, with the origin source and the stored position of the slot in it. */
  private def locate(rows: Vector[NativeRow], slot: Int): (NativeRow, String, Long) = {
    val covering = rows.filter(r => r.columns.n1 <= slot && slot < r.columns.n1 + r.columns.n2)
    assertEquals(covering.size, 1, s"the stored ranges that hold slot $slot")
    val range = covering.head
    val body = parsed(range.body).hcursor
    val origin = body.get[String]("originSource").fold(e => fail(s"a range without its origin: $e"), identity)
    val first = body.get[Long]("partFirst").fold(e => fail(s"a range without its first stored position: $e"), identity)
    (range, origin, first + slot - range.columns.n1)
  }
  private def address(origin: String, stage: String, ordinal: Long) =
    s"namespace=${sql(Namespace)} AND source=${sql(origin)} AND stage=${sql(stage)} AND ordinal=$ordinal"

  /** A table after a plant against before it: the rows gone and the rows new, and every other table exactly as before. */
  private def changed(before: Map[String, Vector[String]], after: Map[String, Vector[String]], table: String): (Vector[String], Vector[String]) = {
    assertEquals(after.keySet, before.keySet)
    assertEquals(after.removed(table), before.removed(table), s"a table other than $table changed")
    (before(table).diff(after(table)), after(table).diff(before(table)))
  }

  /** One row of the control table, rewritten under its own kind and key by the store's `writing`: the row found is the one
    * named, what is read afterwards is the changed row, the watched rows are otherwise as before and no table but `control`
    * changed. */
  private def rewrite(h: Archive, id: UUID, t: StageToken, kind: String, key: String)(change: NativeRow => NativeRow): (NativeRow, NativeRow) = {
    val rows = logical(h, id, t); val stored = tables(h); val pin = point(h, t)
    val old = rows.getOrElse((kind, key), fail(s"no stored $kind row $key among the watched rows"))
    val next = change(old)
    assertNotEquals(next, old)
    assertEquals((next.kind, next.key), (old.kind, old.key))
    h.native.writing { view =>
      assertEquals(view.get(kind, key), Some(old), "the stored row is not the one the plant names")
      view.put(next)
    }
    val after = logical(h, id, t)
    assertEquals(after.get((kind, key)), Some(next))
    assertEquals(after.removed((kind, key)), rows.removed((kind, key)), "a watched row other than the planted one changed")
    assertEquals(tables(h).removed("control"), stored.removed("control"), "a table other than control changed")
    assertEquals(point(h, t), pin, "the installed life, pin or status changed")
    (old, next)
  }
  private def jsonChange(row: NativeRow, path: String)(edit: io.circe.ACursor => io.circe.ACursor): NativeRow = {
    val body = edit(parsed(row.body).hcursor).top.getOrElse(fail(s"the field of $path is not in the stored row"))
    assertEquals(differences(parsed(row.body), body), List(path))
    row.copy(body = body.noSpaces)
  }

  // ---- damage to the installed index (the contract's `changeIndex`) --------------------------------------------------

  def changeIndex(a: SessionArchive, receipt: HeldRestoreJournal.Receipt, damage: String): Unit = {
    val h = handle(a); val t = receipt.token.stage; val source = t.source; val id = UUID.fromString(source)
    val count = receipt.binding.count; val pin = receipt.head.pin
    assertEquals(seen(h)(_.manifestHead(source)), Some(receipt.head))
    val record = seen(h)(_.manifestRecords(None, 8)).find(_.source == source).getOrElse(fail(s"no installed record of $source"))
    val content = if (count == 0) Vector.empty[ManifestPiece] else seen(h)(_.manifestPieces(source, pin, 0, count))
    assertEquals(content.size, count)
    val stored = tables(h)
    damage match {
      case "attributes" =>
        val root = logical(h, id, t)((Head, base(source))).columns.s1
        rewrite(h, id, t, Pair, s"$root/0000000000")(row => jsonChange(row, "/pairs/0/value")(_.downField("pairs").downN(0).downField("value")
          .set(Json.fromString("substituted attribute"))))
        val now = seen(h)(_.manifestRecords(None, 8)).find(_.source == source).get
        assertEquals(now.copy(description = record.description), record)
        assertEquals(now.description.attributes.tail, record.description.attributes.tail)
        assertNotEquals(now.description.attributes.head, record.description.attributes.head)
      case "header" =>
        rewrite(h, id, t, Head, base(source))(row => jsonChange(row, "/admissionOwner")(_.downField("admissionOwner").set(Json.fromString("wrong-owner"))))
        val now = seen(h)(_.manifestRecords(None, 8)).find(_.source == source).get
        assertEquals(now.admissionOwner, Some("wrong-owner"))
        assertEquals(now.copy(admissionOwner = record.admissionOwner), record)
      case "component" | "missing-slot" =>
        val slot = 0
        val (range, origin, ordinal) = locate(ranges(h, t), slot)
        if (damage == "component") {
          val at = address(origin, range.columns.s2, ordinal)
          def bits() = h.db.db.rows(s"SELECT embedding FROM $HeldVectors WHERE $at").map(_.wholes("embedding"))
          val old = bits(); assertEquals(old.size, 1)
          val planted = old.head.updated(0, Integer.toUnsignedLong(java.lang.Float.floatToRawIntBits(-0.75f)))
          assertNotEquals(planted, old.head)
          h.db.db.command(s"ALTER TABLE $HeldVectors UPDATE embedding=[${planted.mkString(",")}] WHERE $at SETTINGS mutations_sync=2")
          assertEquals(bits(), Vector(planted))
          val (gone, added) = changed(stored, tables(h), HeldVectors)
          assertEquals((gone.size, added.size), (1, 1))
        } else {
          val table = h.units.tables.map(_.name).find(_.startsWith("retrieval_manifest_chunks")).getOrElse(fail("no stored pieces table"))
          val at = address(origin, range.columns.s1, ordinal)
          def present() = h.db.db.rows(s"SELECT count() AS n FROM $table WHERE $at").head.whole("n")
          assertEquals(present(), 1L)
          h.db.db.command(s"ALTER TABLE $table DELETE WHERE $at SETTINGS mutations_sync=2")
          assertEquals(present(), 0L)
          val (gone, added) = changed(stored, tables(h), table)
          assertEquals((gone.size, added.size), (1, 0))
        }
        neighbours(h, source, pin, content, slot)
        if (damage == "missing-slot") intercept[RetrievalError](seen(h)(_.manifestPieces(source, pin, slot, 1)))
        else assertNotEquals(seen(h)(_.manifestPieces(source, pin, slot, 1)).head.digest, content(slot).digest)
      case "tie" =>
        val slot = 1
        val (range, _, _) = locate(ranges(h, t), slot)
        val codes = parsed(range.body).hcursor.get[Vector[Long]]("ordinals").getOrElse(Vector.fill(range.columns.n2.toInt)(-1L))
        val index = slot - range.columns.n1.toInt
        val legacy = if (codes(index) == 7L) 8L else 7L
        val planted = Json.arr(codes.updated(index, legacy).map(Json.fromLong)*)
        rewrite(h, id, t, Range, range.key) { row =>
          val body = parsed(row.body).mapObject(_.add("ordinals", planted))
          assert(differences(parsed(row.body), body).forall(_.startsWith("/ordinals")), "the plant changed more than the stored ordinals")
          row.copy(body = body.noSpaces)
        }
        neighbours(h, source, pin, content, slot)
        assertNotEquals(seen(h)(_.manifestPieces(source, pin, slot, 1)).head.digest, content(slot).digest)
      case other => fail(s"no such damage: $other")
    }
    assertEquals(seen(h)(_.manifestHead(source)), Some(receipt.head))
  }

  /** The pieces before and after the changed slot answer exactly as they did. */
  private def neighbours(h: Archive, source: String, pin: ManifestPin, content: Vector[ManifestPiece], slot: Int): Unit = {
    if (content.size - slot - 1 > 0) assertEquals(seen(h)(_.manifestPieces(source, pin, slot + 1, content.size - slot - 1)), content.drop(slot + 1))
    if (slot > 0) assertEquals(seen(h)(_.manifestPieces(source, pin, 0, slot)), content.take(slot))
  }

  // ---- the legacy publication --------------------------------------------------------------------------------------------

  /** Removes the one stored row of a legacy posting (its words and its piece body are one physical row) and leaves every
    * other row of every table exactly as it was, `control` included. */
  def dropPosting(a: SessionArchive, chunk: UUID): Unit = {
    val h = handle(a); val db = h.db.db; val pieces = ChronicleTables.Pieces.name
    def located() = db.rows(s"SELECT source, stage, ordinal FROM $pieces WHERE namespace=${sql(Owner)} " +
      s"AND JSONExtractString(value,'id')=${sql(chunk.toString)}").map(r => (r.text("source"), r.text("stage"), r.whole("ordinal")))
    val found = located()
    assertEquals(found.size, 1, s"stored postings of chunk $chunk")
    val (source, stage, ordinal) = found.head
    val slot = s"namespace=${sql(Owner)} AND source=${sql(source)} AND stage=${sql(stage)} AND ordinal=$ordinal"
    val row = db.rows(s"SELECT toString(tuple(*)) AS r FROM $pieces WHERE $slot").map(_.text("r"))
    assertEquals(row.size, 1)
    val before = tables(h)
    db.command(s"ALTER TABLE $pieces DELETE WHERE $slot SETTINGS mutations_sync=2")
    assertEquals(located(), Vector.empty)
    val (gone, added) = changed(before, tables(h), pieces)
    assertEquals((gone, added), (row, Vector.empty))
  }

  /** The native ranking ties of the published pieces before the proof: dense, one for each piece, none for none. */
  def beforeProof(a: SessionArchive, generation: UUID, count: Int): Unit =
    assertEquals(ClickHouseHeldSwitchLegFixture.ties(handle(a), generation, count), Vector.tabulate(count)(i => Option(i)))

  /** What the publication's generation, its published scope and source rows and its stored postings and vectors hold now,
    * read by fresh snapshots and statements. */
  def legacyState(a: SessionArchive, generation: UUID): Any = {
    val h = handle(a); val db = h.db.db
    val scope = h.native.reading(view => view.range(Pub.page(Owner)(None, 64)).map(PubRow.value).filter(_.generation == generation)) match {
      case Vector(one) => one
      case other => fail(s"published scopes of generation $generation: ${other.size}")
    }
    val width = h.catalog.preferred.embedding.dimensions
    def stored(table: String, stage: String) = db.rows(s"SELECT toString(tuple(*)) AS r FROM $table WHERE namespace=${sql(Owner)} " +
      s"AND source=${sql(scope.source.toString)} AND stage=${sql(stage)} ORDER BY r").map(_.text("r"))
    val rows = h.native.reading(view => (view.get(Gen.name, Gen.key(scope.source, generation)), view.get(Src.name, Src.key(scope.source)),
      view.get(Pub.name, PubRow.key(Owner, scope.source))))
    (scope, rows, scope.runs.map(run => (stored(ChronicleTables.Pieces.name, run.stage), stored(ChronicleTables.vectors(width).name, run.vectors))))
  }

  // ---- the heads a verifier arrangement installs directly ------------------------------------------------------------

  /** The head rows of the pieces namespace as stored now, by source (the heads namespace has its own rows). */
  def heads(): Map[String, NativeRow] = independent(current.initial).readSnapshot { (view, _, _, _) =>
    view.range(KeyRange(Head, s"$Namespace/", None, 256, reverse = false)).map(r => r.key.stripPrefix(s"$Namespace/") -> r).toMap
  }

  /** Installs of `sources` in one unit must each have written a live head of the PIECES namespace (and none in the heads
    * namespace), with the owner they were installed for, and nothing else of the heads' rows. */
  def sawHeads(before: Map[String, NativeRow], sources: Seq[UUID]): Unit = {
    val now = heads()
    val named = sources.map(id => encoded(id.toString)).toSet
    assertEquals(now.keySet.diff(before.keySet), named.diff(before.keySet))
    val h = current.initial
    sources.foreach { id =>
      assert(seen(h)(_.incarnation(id.toString)).live, s"head of $id is not live")
      assert(seen(h)(_.manifestHead(id.toString)).nonEmpty, s"no head of $id")
      assertEquals(seen(h)(_.manifestRecords(None, 16)).find(_.source == id.toString).map(_.owners), Some(Set(Owner)))
    }
    before.foreach((key, row) => if (!named.contains(key)) assertEquals(now.get(key), Some(row)))
  }
}

private[clickhouse] object ClickHouseHeldVerifyLegFixture {
  /** The verifier that ships: its wrapper over the selected lane, the pause before each second look, the report and the
    * contract's two-row pages. */
  val invocation: HeldSearchVerifyContract.Verification = (lane, pause, report) => new ClickHouseHeldSearchVerify(lane, pause, Some(2)).run(report)
}
