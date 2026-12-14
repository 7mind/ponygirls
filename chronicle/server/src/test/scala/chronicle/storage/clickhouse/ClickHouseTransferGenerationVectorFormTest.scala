package chronicle.storage.clickhouse

import cats.Eval
import cats.effect.IO
import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.PublicationFixtures.*
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.{Kind as Logical, Wire as _, *}
import io.circe.Json
import java.nio.file.{Files, Path}
import java.time.Instant
import java.util.UUID
import ponygirls.clickhouse.{ClickHouseEngine, Engines, ReadView, Row}
import ponygirls.retrieval.ManifestVectorForm
import ponygirls.retrieval.lexical.LexicalRule

/** The vector form that the importer marks a generation with, on a real ClickHouse: the decision from the sealed rows, the one
  * price of every generation, the row that the importer writes beside the row that the store's own publication writer wrote,
  * and the readback's refusal of a mark on a generation that its source does not point at. The readback's other direction (the
  * mark and the installation of the pointed generation) is read against a real import, in `PostgresToClickHouseGenerationVectorFormTest`. */
final class ClickHouseTransferGenerationVectorFormTest extends munit.FunSuite with ClickHouseContentFixtures {
  override val munitTimeout = ClickHouseAdapter.LegBound
  import ChronicleKinds.{Gen, LSeg, LVer, Src}
  import ClickHouseTransferGenerationVectorForm as Form
  import ClickHouseTransferPublicationCoreValues.{admit, generationKey}
  import ClickHouseTransferSearchPiecesRows.{expectation, index, installation, namespace}
  private val wide = Bounds.Production
  private def loadavg: String = Files.readString(Path.of("/proc/loadavg")).takeWhile(_ != ' ')
  private def timed[A](name: String)(body: => A): A = {
    val before = loadavg; val started = System.nanoTime()
    try body finally println(f"generation form ClickHouse case '$name' completed in ${(System.nanoTime() - started) / 1e9}%.2f s, load $before -> $loadavg")
  }
  private def refusal(body: => Any): TransferFailure = intercept[TransferFailure](body)

  // ---- the decision, from the sealed rows alone --------------------------------------------------------------------------

  test("the form of a generation is that of the installation that its session's expectation names for it, from the sealed rows alone") { timed("decision") {
    val session = UUID.randomUUID(); val g = UUID.randomUUID(); val other = UUID.randomUUID()
    val record: Record.Generation = Record.Generation(GenerationId(session, g), 1, "profile", None, 0, false, None, None)
    val digest = Digest.hash(utf8("a sealed installation"))
    def id(of: UUID) = index(session, of, s"$of.${digest.hex}")
    def installed(of: UUID, form: Option[HeldVectorForm]): Record.IndexInstallation = Record.IndexInstallation(id(of), 0L, Some("profile"), Some("space"),
      Vector("owner"), Some("owner"), InstallationState.Installed, 0, digest, ClickHouseTransferSearchPiecesRows.description(ClickHouseTransferSearchPiecesRows.Header),
      None, LexicalRule.id, form)
    def expecting(publication: UUID, named: Option[IndexId]): Record.IndexExpectation = new Record.IndexExpectation(namespace, session, 0L, true, Some("owner"),
      Some(publication), Some("profile"), if (named.isEmpty) chronicle.storage.transfer.Manifest.IndexPolicy.Held(chronicle.storage.transfer.Manifest.Hold.OwnerDisabled) else chronicle.storage.transfer.Manifest.IndexPolicy.Install, named, None)
    def decide(rows: Record*): ManifestVectorForm = {
      val held = rows.map(r => key(r) -> r).toMap
      Form.decide(record, held.get)
    }
    // No expectation, one for another publication, one that names no installation: no installation of this generation.
    assertEquals(decide(), ManifestVectorForm.Float32)
    assertEquals(decide(expecting(other, Some(id(other))), installed(other, Some(HeldVectorForm.Float16))), ManifestVectorForm.Float32)
    assertEquals(decide(expecting(g, None)), ManifestVectorForm.Float32)
    // The installation that it names decides, in either form, and nothing else of the installation.
    assertEquals(decide(expecting(g, Some(id(g))), installed(g, Some(HeldVectorForm.Float16))), ManifestVectorForm.Float16)
    assertEquals(decide(expecting(g, Some(id(g))), installed(g, Some(HeldVectorForm.Float32))), ManifestVectorForm.Float32)
    // What the sealed record cannot answer is refused, with the code of its kind and never guessed as native.
    assertEquals(refusal(decide(expecting(g, Some(id(g))))).code, Refusal.MissingLink)
    assertEquals(refusal(decide(expecting(g, Some(id(g))), installed(g, None))).code, Refusal.InvalidRecord)
    assertEquals(refusal(decide(expecting(g, Some(id(other))), installed(other, Some(HeldVectorForm.Float16)))).code, Refusal.InvalidRecord)
  }}

  // ---- the price, and the row beside the native writer's ----------------------------------------------------------------

  private final case class Published(source: UUID, id: UUID, stored: StoredGeneration, record: Record.Generation, native: Row)
  private def publish(f: ClickHouseFixture, escaped: Boolean): (ClickHouseStorage, Published) = {
    val db = started(f, f.engine())
    val source = db.ingest("a", request(dense(68))).sessionId
    assert(ModelFixtures.worker(db, new Scripted, new Vectors, config, new WorkerLog().logger).once.unsafeRunSync())
    val s = db.reading(v => SrcRow.value(v.get(Src.name, Src.key(source)).get))
    val id = s.published.get.generation
    val native = db.reading(v => v.get(Gen.name, Gen.key(source, id)).get)
    val g = GenRow.value(native)
    // A cut whose JSON needs escaping where a control line quotes it: quotes, backslashes and a newline.
    val cut = if (escaped) g.cut.get.mapObject(_.add("escaped", Json.fromString("\"quoted\" \\ back\nline "))) else g.cut.get
    val record: Record.Generation = Record.Generation(GenerationId(source, id), g.revision, g.profile, g.formatLabel, g.passages, false, g.publishingRun,
      Some(Lineage(id, 0, None, Some(ProblemRows.Cut.decode(cut, source, id).window), Some(Value.SemanticJson(cut)), g.pieces)))
    db -> Published(source, id, g, record, native)
  }

  test("every generation is priced as the marked row; the marked row fits exactly where it was priced, and one byte less is refused whole") { timed("price") { ClickHouseFixture { f =>
    val (_, p) = publish(f, escaped = true)
    val job = Some(UUID.randomUUID())
    val rowBytes = 16L * BlockBytes
    def admitted(units: ponygirls.clickhouse.UnitLimits, row: Long, form: ManifestVectorForm) =
      admit[Eval](p.record, job, None, units, row, wide, form, Form.Priced)(_ => Eval.later(throw new AssertionError("an inline cut has no window"))).value
    val marked = admitted(Engines.Units, rowBytes, ManifestVectorForm.Float16)
    val plain = admitted(Engines.Units, rowBytes, ManifestVectorForm.Float32)
    // One rule: the charge is the marked row's, whatever the row that is written.
    assertEquals(plain.charge, marked.charge)
    assertEquals(plain.charged, marked.rows)
    assertEquals(marked.charged, marked.rows)
    // What the mark adds, measured once on each side: the body of the row, its measure and its longest control line.
    val (withMark, without) = (marked.rows.head, plain.rows.head)
    println(s"the mark adds ${withMark.body.length - without.body.length} body bytes, ${Measure.of(withMark) - Measure.of(without)} measured bytes and " +
      s"${RawFiles.maxControlLine(withMark) - RawFiles.maxControlLine(without)} control-line bytes to a generation whose cut needs escaping; charged ${marked.charge}")
    assertEquals(withMark.body, without.body.dropRight(1) + ",\"" + GenRow.PieceForm + "\":\"Float16\"}")
    assertEquals(marked.rows.map(Measure.of).sum, marked.charge.bytes)
    assert(plain.rows.map(Measure.of).sum < plain.charge.bytes)
    // The unit that the charge fills exactly takes the marked rows; one byte less is refused before anything is written, in either form.
    val c = marked.charge
    val exact = Engines.Units.copy(bytes = c.bytes + Measure.HeaderBytes, rowJson = c.largestLine.toInt)
    Vector(ManifestVectorForm.Float16, ManifestVectorForm.Float32).foreach { form =>
      admitted(exact, c.largestRow, form)
      Vector(exact.copy(bytes = exact.bytes - 1), exact.copy(rowJson = exact.rowJson - 1)).foreach(tight => assertEquals(refusal(admitted(tight, c.largestRow, form)).code, Refusal.Limit))
      assertEquals(refusal(admitted(exact, c.largestRow - 1, form)).code, Refusal.Limit)
    }
    f.engine(exact).write(v => marked.rows.foreach(v.put)).unsafeRunSync()
    val failed = intercept[ponygirls.storage.StorageFailure](f.engine(exact.copy(bytes = exact.bytes - 1)).write(v => marked.rows.foreach(v.put)).unsafeRunSync())
    assertEquals(failed.failureClass, ponygirls.storage.StorageFailureClass.UnitTooLarge)
  }}}

  test("the importer writes the row of the store's own publication writer, marked when the sealed installation is of the half form") { timed("rows") { ClickHouseFixture { f =>
    val (db, p) = publish(f, escaped = false)
    val s = db.reading(v => SrcRow.value(v.get(Src.name, Src.key(p.source)).get))
    val part = new ClickHouseTransferPublicationCoreImport(Engines.config(f.db, Engines.Units), wide)
    val d = Digest.hash(utf8("half installation"))
    val named = index(p.source, p.id, s"${p.id}.${d.hex}")
    def rowsOf(form: Option[HeldVectorForm], publication: UUID = p.id): Map[Key, Record] = {
      val i = Record.IndexInstallation(named, 0L, Some("profile"), Some("space"), Vector("a"), Some("a"), InstallationState.Installed, 0, d,
        ClickHouseTransferSearchPiecesRows.description(ClickHouseTransferSearchPiecesRows.Header), None, LexicalRule.id, form)
      val e = new Record.IndexExpectation(namespace, p.source, 0L, true, Some("a"), Some(publication), Some(p.stored.profile), chronicle.storage.transfer.Manifest.IndexPolicy.Install, Some(named), None)
      Map(key(e) -> e, key(i) -> i)
    }
    def view(rows: Map[Key, Record]) = new ClickHouseTransferKindSeam.StageView {
      val binding = Digest.hash(utf8("generation form"))
      val bounds = wide
      def get(target: Link): Option[Record] = target match { case Link.Exact(k) => rows.get(k); case _ => None }
      def next(kind: Logical, prefix: Vector[Part], after: Option[Key]): Option[Record] = None
      def group(kind: Logical, prefix: Vector[Part]): Vector[Record] = Vector.empty
      def block(parent: Key, field: ValueField, at: Long): Record.ValueBlock = throw new AssertionError("an inline cut has no window")
    }
    // The publication is installed as its own row: the native rows are removed, and the importer promotes the wire record.
    def promoted(rows: Map[Key, Record]): Row = {
      db.writing { v => v.delete(Gen.name, Gen.key(p.source, p.id)); v.delete(LVer.name, LVer.key(p.stored.lineage, p.stored.version.get)) }
      db.writing(v => part.promote(v, view(rows), p.record, None).install(v, Vector.empty))
      db.reading(v => v.get(Gen.name, Gen.key(p.source, p.id)).get)
    }
    // The wire record of the native publication carries its stored cut; the source no longer points at the generation, as in the
    // importer's own isolated cases, so that only the generation's rows are promoted.
    assertEquals(canonicalJson(p.record.lineage.get.cut.collect { case Value.SemanticJson(j) => j }.get), canonicalJson(p.stored.cut.get))
    val native = db.reading(v => v.get(Gen.name, Gen.key(p.source, p.id)).get)
    db.writing(_.put(SrcRow.row(s.copy(published = None))))
    def fields(r: Row) = io.circe.parser.parse(r.body).toOption.get.asObject.get.toMap
    def differing(a: Row, b: Row): Map[String, (Option[Json], Option[Json])] = {
      val (x, y) = (fields(a), fields(b))
      (x.keySet ++ y.keySet).filter(k => x.get(k) != y.get(k)).map(k => k -> (x.get(k), y.get(k))).toMap
    }
    val unmarked = promoted(Map.empty)
    val named16 = promoted(rowsOf(Some(HeldVectorForm.Float16)))
    val named32 = promoted(rowsOf(Some(HeldVectorForm.Float32)))
    val elsewhere = promoted(rowsOf(Some(HeldVectorForm.Float16), publication = UUID.randomUUID()))
    println(s"native writer's generation row:  ${native.body}\n  importer's, unmarked:          ${unmarked.body}\n  importer's, half installation:  ${named16.body}")
    println(s"fields that differ, native and importer's unmarked: ${differing(native, unmarked)}")
    println(s"columns: native ${native.columns}, importer's ${unmarked.columns}")
    // The importer's row is the native writer's, field for field, but for what the sealed record does not name.
    assertEquals(differing(native, unmarked).keySet -- Set("publishedBy", "retiredBy"), Set.empty[String])
    assertEquals(unmarked.columns, native.columns)
    assertEquals(unmarked.key, native.key)
    // The mark is the only difference of a half installation, and only the installation that the expectation names for it counts.
    assertEquals(differing(unmarked, named16).keySet, Set(GenRow.PieceForm))
    assertEquals(GenRow.value(named16).pieceForm, ManifestVectorForm.Float16)
    Vector(named32, elsewhere).foreach(r => assertEquals(r, unmarked))
  }}}

  // ---- the generation walk: a mark on a generation that its source does not point at ----------------------------------

  private val scan = ClickHouseTransferPublicationCoreInventory.Limits(131072, 32L * BlockBytes, 256, 10000, 16L * BlockBytes)
  private val limits = ClickHouseTransferPublicationCore.Limits(scan, 2048, 2L * BlockBytes, 8192, 6L * BlockBytes)
  private final class Reads(f: ClickHouseFixture, e: ClickHouseEngine) extends ClickHouseTransferPublicationCore.WitnessedReads {
    private val native = new ponygirls.clickhouse.RuntimeInventory(f.db.direct, f.db.name, Engines.Units)
    private val id = TargetId(native.identity(), f.db.name, Backend.ClickHouse)
    private val freeze = FreezeId(UUID.randomUUID()); private val digest = Digest.hash(utf8("generation form verification"))
    private val frozen = Frozen(FreezeRequest(freeze, id, Placement.Store), Header(PostgresLifecycle.searchFillSchema._2, UUID.randomUUID(), freeze.value,
      Instant.EPOCH, Placement.Store, digest, digest, digest, digest))
    private val reservation = Reservation(frozen, digest)
    def at: ExportWitness.Target = { val head = native.current().get; ExportWitness.Target(reservation, NativeHead(id, head.sequence, utf8(head.id))) }
    def read[A](w: ExportWitness.Target)(use: ReadView => A): IO[A] = e.read { view =>
      if (w != at || native.identity() != id.instance || view.head != w.head.generation) throw TransferFailure(Refusal.TargetChanged)
      use(view)
    }
    def census(): ClickHouseTransferPublicationCore = ClickHouseTransferPublicationCore.census(at, limits, this).unsafeRunSync()
  }

  test("the generation census takes a mark on the generation that its source points at and refuses it on any other") { timed("walk") { ClickHouseFixture { f =>
    val (db, p) = publish(f, escaped = false)
    val s = db.reading(v => SrcRow.value(v.get(Src.name, Src.key(p.source)).get))
    val reads = new Reads(f, f.engine())
    reads.census()
    // Marked and pointed: the generation walk has nothing to say (the pieces readback decides it against the installation).
    db.writing(_.put(GenRow.row(p.stored.withPieceForm(ManifestVectorForm.Float16))))
    assertEquals(GenRow.value(db.reading(v => v.get(Gen.name, Gen.key(p.source, p.id)).get)).pieceForm, ManifestVectorForm.Float16)
    reads.census()
    // The same row, its source no longer pointing at it: the mark has no wire field to be carried in, and is refused here.
    db.writing(_.put(SrcRow.row(s.copy(published = None))))
    val error = refusal(reads.census())
    assertEquals((error.code, error.kind, error.range), (Refusal.ManifestMismatch, Some(Logical.Generation), Some(rangeOf(generationKey(p.source, p.id)))))
    // Without the mark the same arrangement is a historical generation, read as before.
    db.writing(_.put(GenRow.row(p.stored)))
    reads.census()
  }}}
}
