package chronicle.storage.clickhouse

import cats.effect.IO
import chronicle.EmbeddingLedger
import chronicle.storage.transfer.*
import chronicle.storage.transfer.ImportClosure.{BlockObligation, FamilyOrder}
import chronicle.storage.transfer.Manifest.*
import io.circe.Json
import ponygirls.clickhouse.{ClickHouseEngine, Engines, ReadView, RuntimeInventory as Physical, StagedColumn, StagedTable, UnitLimits}
import ponygirls.retrieval.EmbeddingManifest
import scala.collection.mutable.ArrayBuffer

final class ClickHouseTransferPartsTest extends ClickHouseTransferFixture {
  import ClickHouseTransfer.{Continue, FrozenAdmission, FrozenPlan}
  import ClickHouseTransferKindSeam.*
  import ClickHouseTransferRows.{given, *}

  private val epochs = Record.Epochs(53L, 28L)
  private def open[A](fixture: ClickHouseFixture, parts: Vector[ClickHouseTransferKindSeam], units: UnitLimits = Engines.Units)(work: Target => A): A =
    run(ClickHouseEngine.resource(Engines.config(fixture.db, units)).use(e => IO.blocking(work(new Target(fixture, e, units, families = parts)))))
  private def id(fixture: ClickHouseFixture): TargetId =
    TargetId(new Physical(fixture.db.direct, fixture.db.name, Engines.Units).identity(), fixture.db.name, Backend.ClickHouse)
  private def copied(t: StoreImport, source: FrozenMemory): Progress = copyTo(t, source, !_.phase.isInstanceOf[Phase.Copy])

  private abstract class EmptyPart(val kinds: Set[Kind], val family: FamilyOrder) extends ClickHouseTransferKindSeam {
    def tables: Vector[StagedTable] = Vector.empty
    def groups: Map[Kind, GroupLimit] = Map.empty
    def stage(row: Record): NativeRow = fail(s"unexpected stage of ${row.kind}")
    def restore(kind: Kind, native: Json): Record = fail(s"unexpected restore of $kind")
    def cost(row: Record, input: FrozenRecord): IO[Cost] = IO(fail(s"unexpected cost of ${row.kind}"))
    def validate(stage: StageView, row: Record, position: Option[Bytes]): Option[Bytes] = fail(s"unexpected validation of ${row.kind}")
    def promote(unit: ReadView, stage: StageView, row: Record, position: Option[Bytes]): Promotion = fail(s"unexpected promotion of ${row.kind}")
    def coverage(stage: StageView, position: Option[Bytes]): Option[Bytes] = None
    def page(unit: ReadView, at: ExportWitness.Target, kind: Kind, after: Option[Cursor], bounds: Bounds): Page = Page(Vector.empty, None)
    def productBlock(unit: ReadView, at: ExportWitness.Target, obligation: BlockObligation, offset: Long): Bytes = fail("unexpected product block")
    def checkProducts(unit: ReadView, at: ExportWitness.Target, after: Option[Bytes], bounds: Bounds): Option[Bytes] = None
  }

  private class Trace {
    val coverage = ArrayBuffer.empty[(Kind, Option[Bytes])]
    val products = ArrayBuffer.empty[Kind]
  }

  /** The existing Registry Plan has cross-kind checks. Both test adapters feed ONE registry census per
    * preflight, just as the unsplit entrance does; only the first returns and finishes that native plan. */
  private def split(registry: ClickHouseTransferRegistryImport, trace: Trace): Vector[ClickHouseTransferKindSeam] = {
    var pending = Option.empty[FrozenPlan]
    val first = Set(Kind.Adoption, Kind.Space)
    val second = Set(Kind.Profile, Kind.OwnerTarget)
    def profileStart(at: ExportWitness.Target): Bytes = utf8(s"next:${Kind.Profile.id}:${at.snapshot.hex}")
    class Restricted(val kinds: Set[Kind]) extends FrozenAdmission {
      export registry.{family, tables, groups}
      private val lead = kinds.minBy(_.id)
      def stage(row: Record): NativeRow = { require(kinds(row.kind)); registry.stage(row) }
      def restore(kind: Kind, native: Json): Record = { require(kinds(kind)); registry.restore(kind, native) }
      def cost(row: Record, input: FrozenRecord): IO[Cost] = { require(kinds(row.kind)); registry.cost(row, input) }
      def admitFrozen(source: ExportView, manifest: SealedManifest): IO[FrozenPlan] = if (kinds == first)
        registry.admitFrozen(source, manifest).map { plan => pending = Some(plan); plan }
      else IO {
        val plan = pending.getOrElse(fail("registry census not opened")); pending = None
        new FrozenPlan {
          def cost(row: Record, input: FrozenRecord): IO[Cost] = { require(kinds(row.kind)); plan.cost(row, input) }
        }
      }
      def validate(stage: StageView, row: Record, position: Option[Bytes]): Option[Bytes] = {
        require(kinds(row.kind)); registry.validate(stage, row, position)
      }
      def promote(unit: ReadView, stage: StageView, row: Record, position: Option[Bytes]): Promotion = {
        require(kinds(row.kind)); registry.promote(unit, stage, row, position)
      }
      def coverage(stage: StageView, position: Option[Bytes]): Option[Bytes] = {
        trace.coverage += ((lead, position))
        if (kinds == second) registry.coverage(stage, position)
        else {
          // The outer tag already binds the reservation and part. Only the logical space ID is needed here.
          val previous = position.map(p => Key(Kind.Space, Vector(Part.Text(new String(p.toArray, java.nio.charset.StandardCharsets.UTF_8)))))
          stage.next(Kind.Space, Vector.empty, previous).map {
            case s: Record.Space => utf8(s.id)
            case _ => fail("not a space row")
          }
        }
      }
      def page(unit: ReadView, at: ExportWitness.Target, kind: Kind, after: Option[Cursor], bounds: Bounds): Page = {
        require(kinds(kind)); registry.page(unit, at, kind, after, bounds)
      }
      def productBlock(unit: ReadView, at: ExportWitness.Target, obligation: BlockObligation, offset: Long): Bytes = {
        require(kinds(obligation.parent.kind)); registry.productBlock(unit, at, obligation, offset)
      }
      def checkProducts(unit: ReadView, at: ExportWitness.Target, after: Option[Bytes], bounds: Bounds): Option[Bytes] = {
        trace.products += lead
        // The native registry inverse already splits its work at kind boundaries. Keep its opening ledger
        // audit with Adoption and its reverse user coverage with OwnerTarget.
        val cut = profileStart(at)
        if (kinds == first) registry.checkProducts(unit, at, after, bounds).filterNot(_ == cut)
        else registry.checkProducts(unit, at, after.orElse(Some(cut)), bounds)
      }
    }
    Vector(new Restricted(first), new Restricted(second))
  }

  private def finishRead(t: Target, source: FrozenMemory): (Vector[Bytes], StagedSeal) = {
    val frames = ArrayBuffer.empty[Bytes]
    val readback = run(t.importer.exporting(batches)(v => ReadbackWitness.scan(source.manifest, new ExportView {
      export v.{witness, requireUnchanged, validateClosure, fileWindow}
      def page(kind: Kind, after: Option[Cursor]): IO[Page] = v.page(kind, after).map { page =>
        frames ++= page.records.map(encode)
        page
      }
    }, batches)))
    val verified = run(t.importer.verifyAt(source.reservation, readback))
    assertEquals(run(t.importer.standing()), TargetStanding.Verified(verified))
    frames.toVector -> run(t.engine.read(v => unpack[SealProgress](lookup(v, State, RunningSeal).body).evidence))
  }

  test("split registry resumes inside the first sweep and between parts, preserves retained DDL, frames and verified seal") {
    val base = profile.preferred
    val retained = base.embedding.copy(dimensions = base.embedding.dimensions + 2, revision = "retained earlier width")
    val document = canonicalJson(Json.obj("retained" -> Json.fromString("a" * BlockBytes + "😀")))
    val blocked = Record.Profile("retained/blocked", retained.id, "retired policy",
      Value.Blocked(ValueForm.SemanticJson, ValueRef(document.size.toLong, Digest.hash(document))))
    val blocks = document.grouped(BlockBytes).zipWithIndex.map((b, i) =>
      Record.ValueBlock(key(blocked), ValueField.Descriptor, i.toLong * BlockBytes, b)).toVector
    val adopted = EmbeddingManifest(base.embedding, None)
    val rows = authority ++ Vector(Record.Adoption(EmbeddingLedger.namespace, 1L, adopted.id,
      Value.Opaque(utf8(adopted.json.noSpaces)), false, chronicle.storage.transfer.Fixtures.now),
      Record.Space(base.embedding.id, base.embedding.dimensions, Value.SemanticJson(base.embedding.json)),
      Record.Space(retained.id, retained.dimensions, Value.SemanticJson(retained.json)),
      Record.Profile(base.profile, base.embedding.id, base.policy.toString, Value.SemanticJson(base.descriptor)), blocked) ++
      deployment.users.map(u => Record.OwnerTarget(u.id, base.profile, 7L)) ++ blocks
    def registry(f: ClickHouseFixture) = new ClickHouseTransferRegistryImport(deployment, Engines.config(f.db, Engines.Units), batches)
    val baseline = ClickHouseFixture { f =>
      val source = new FrozenMemory(id(f), rows)
      open(f, Vector(registry(f))) { t =>
        run(t.importer.reserve(source.admit(t.importer)))
        fill(t.importer, source, copied(t.importer, source))
        finishRead(t, source)
      }
    }
    ClickHouseFixture { f =>
      val source = new FrozenMemory(id(f), rows)
      val trace = new Trace
      def parts = split(registry(f), trace)
      val inside = open(f, parts.reverse) { t =>
        run(t.importer.reserve(source.admit(t.importer)))
        var at = copied(t.importer, source)
        while (trace.coverage.isEmpty && at.phase != Phase.Ready) at = run(t.importer.fill(source.reservation, at, batches)).next
        assertEquals(trace.coverage.toVector, Vector(Kind.Adoption -> None))
        at
      }
      val between = open(f, parts) { t =>
        assertEquals(run(t.importer.standing()), TargetStanding.Reserved(source.reservation, inside))
        var at = inside
        val spaceSteps = rows.count(_.kind == Kind.Space) + 1
        while (trace.coverage.size < spaceSteps && at.phase != Phase.Ready) at = run(t.importer.fill(source.reservation, at, batches)).next
        assertEquals(trace.coverage.map(_._1).toVector, Vector.fill(spaceSteps)(Kind.Adoption))
        assert(trace.coverage.tail.forall(_._2.nonEmpty))
        at
      }
      open(f, parts.reverse) { t =>
        assertEquals(run(t.importer.journal(source.reservation)), between)
        assert(t.physical.catalog(ChronicleTables.all(Vector(base.embedding.dimensions, retained.dimensions)) :+ AuthorityTable :+ FamilyTable)
          .names.contains(ChronicleTables.vectors(retained.dimensions).name))
        fill(t.importer, source, between)
        assertEquals(trace.coverage.find(_._1 == Kind.Profile), Some(Kind.Profile -> None))
        assertEquals(finishRead(t, source), baseline)
        assertEquals(trace.products.toVector.distinct, Vector(Kind.Adoption, Kind.Profile))
      }
    }
  }

  test("the run binding is independent of part order and partition, but binds limits and staged inventory") {
    ClickHouseFixture { f =>
      val source = new FrozenMemory(id(f), Vector(epochs))
      val limit = GroupLimit(1, 2, batches.bytes)
      val extra = StagedTable("ch_test_parts", List(StagedColumn.Text("payload")))
      def part(owns: Set[Kind], rule: GroupLimit, staged: Vector[StagedTable]) = new EmptyPart(owns, FamilyOrder.Work) {
        override def groups = Map.from(Option.when(kinds(Kind.Job))(Kind.Job -> rule))
        override def tables = staged
      }
      val left = part(Set(Kind.Job), limit, Vector(ChronicleTables.Raw, ChronicleTables.Messages))
      val right = part(Set(Kind.Collector, Kind.CohortRequest), limit, Vector(ChronicleTables.Messages))
      val parts = Vector(left, right)
      intercept[IllegalArgumentException] { ClickHouseTransferParts.compose(Vector(left, left)) }
      assert(ClickHouseTransferParts.compose(Vector(left)).head eq left)
      open(f, parts) { t => run(t.importer.reserve(source.admit(t.importer))) }
      val repartitioned = Vector(part(Set(Kind.Job, Kind.Collector), limit, Vector(ChronicleTables.Messages)),
        part(Set(Kind.CohortRequest), limit, Vector(ChronicleTables.Raw)))
      for (same <- Vector(parts.reverse, repartitioned)) open(f, same) { t =>
        assertEquals(run(t.importer.standing()), TargetStanding.Reserved(source.reservation, Progress.Initial))
      }
      val changedLimit = part(left.kinds, limit.copy(rows = limit.rows + 1), left.tables)
      val changedTables = part(right.kinds, limit, right.tables :+ extra)
      for (changed <- Vector(Vector(changedLimit, right), Vector(left, changedTables), Vector(part(left.kinds ++ right.kinds, limit, left.tables))))
        open(f, changed)(t => refused(Refusal.Deployment)(run(t.importer.standing())))
    }
  }

  test("a cursor from another focus, operation or binding, or a damaged tag, never reaches a part") {
    val first: Record.Space = Record.Space(profile.preferred.embedding.id, profile.preferred.embedding.dimensions, Value.SemanticJson(profile.preferred.embedding.json))
    val second = Record.Profile(profile.preferred.profile, first.id, profile.preferred.policy.toString, Value.SemanticJson(profile.preferred.descriptor))
    val tail = utf8("opaque")
    val calls = ArrayBuffer.empty[(Kind, Option[Bytes])]
    val sweeps = ArrayBuffer.empty[(Kind, Option[Bytes])]
    def part(kind: Kind) = new EmptyPart(Set(kind), FamilyOrder.Registry) {
      override def validate(s: StageView, row: Record, p: Option[Bytes]): Option[Bytes] = {
        calls += ((row.kind, p)); Option.when(p.isEmpty)(tail)
      }
      override def coverage(s: StageView, p: Option[Bytes]): Option[Bytes] = {
        sweeps += ((kind, p)); Option.when(p.isEmpty)(tail)
      }
    }
    def stage(at: Digest) = new StageView {
      val binding = at
      val bounds = batches
      def get(link: Link): Option[Record] = fail("unexpected read")
      def next(kind: Kind, prefix: Vector[Part], after: Option[Key]): Option[Record] = fail("unexpected seek")
      def group(kind: Kind, prefix: Vector[Part]): Vector[Record] = fail("unexpected group")
      def block(parent: Key, field: ValueField, offset: Long): Record.ValueBlock = fail("unexpected block")
    }
    val split = ClickHouseTransferParts.compose(Vector(part(Kind.Profile), part(Kind.Space))).head
    val view = stage(digest)
    val cursor = split.validate(view, first, None).get
    refused(Refusal.InvalidCursor)(split.validate(view, second, Some(cursor)))
    refused(Refusal.InvalidCursor)(split.coverage(view, Some(cursor)))
    refused(Refusal.InvalidCursor)(split.validate(stage(Digest.hash(digest.bytes)), first, Some(cursor)))
    refused(Refusal.InvalidCursor)(split.validate(view, first, Some(cursor.updated(cursor.size - 1, 0.toByte))))
    assertEquals(split.validate(view, first, Some(cursor)), None)
    assertEquals(calls.toVector, Vector(Kind.Space -> None, Kind.Space -> Some(tail)))
    val sweep = split.coverage(view, None).get
    val partition = Digest.hash(utf8(s"${FamilyOrder.Registry}:${Kind.Space.id}/${Kind.Profile.id}")).bytes
    val context = Digest.hash(utf8("chronicle-transfer-parts/coverage/") ++ view.binding.bytes ++ partition).bytes
    val payload = java.nio.ByteBuffer.allocate(Integer.BYTES).putInt(-Kind.Profile.id).array().toVector
    val fabricated = Digest.hash(context ++ payload).bytes ++ payload
    refused(Refusal.InvalidCursor)(split.coverage(view, Some(fabricated)))
    refused(Refusal.InvalidCursor)(split.coverage(view, Some(sweep.updated(0, (sweep.head ^ 1).toByte))))
    refused(Refusal.InvalidCursor)(split.coverage(stage(Digest.hash(digest.bytes)), Some(sweep)))
    split.coverage(view, Some(sweep))
    assertEquals(sweeps.toVector, Vector(Kind.Space -> None, Kind.Space -> Some(tail)))
  }

  test("an admitting part with no source rows checks its facts in all three sweeps and can resume at the cap") {
    ClickHouseFixture { f =>
      val source = new FrozenMemory(id(f), Vector(epochs))
      val first = new EmptyPart(Set(Kind.Job), FamilyOrder.Work) {}
      class Probe extends EmptyPart(Set(Kind.Collector), FamilyOrder.Work) with FrozenAdmission {
        var admissionFact = false
        var coverageFact = false
        var productFact = false
        var cap = 0
        var oversize = false
        var admits = 0
        var finishes = 0
        var products = 0
        val positions = ArrayBuffer.empty[Option[Bytes]]
        def raw: Bytes = Vector.fill(cap + (if (oversize) 1 else 0))(5.toByte)
        private def required(ok: Boolean): Unit = if (!ok) throw TransferFailure(Refusal.MissingLink, Some(Kind.Collector))
        def admitFrozen(view: ExportView, manifest: SealedManifest): IO[FrozenPlan] = IO {
          admits += 1
          new FrozenPlan {
            def cost(row: Record, input: FrozenRecord): IO[Cost] = Probe.this.cost(row, input)
            override def finish: IO[Unit] = IO { finishes += 1; required(admissionFact) }
          }
        }
        override def coverage(stage: StageView, position: Option[Bytes]): Option[Bytes] = {
          positions += position
          required(coverageFact)
          position match {
            case None => Some(raw)
            case Some(p) => assertEquals(p, raw); None
          }
        }
        override def checkProducts(unit: ReadView, at: ExportWitness.Target, after: Option[Bytes], bounds: Bounds): Option[Bytes] = {
          products += 1; required(productFact); None
        }
      }
      val probe = new Probe
      open(f, Vector(probe, first)) { t =>
        val target = t.importer
        val before = run(target.standing())
        refused(Refusal.MissingLink, Some(Kind.Collector))(source.admit(target))
        assertEquals((probe.admits, probe.finishes), (1, 1))
        assertEquals(run(target.standing()), before)
        probe.admissionFact = true
        run(target.reserve(source.admit(target)))
        probe.cap = run(t.engine.read(v => unpack[Map[String, Peak]](lookup(v, State, Capacity).body).valuesIterator.map(_.position).max))
        var at = copied(target, source)
        while (probe.positions.isEmpty && at.phase != Phase.Ready) {
          run(target.fill(source.reservation, at, batches).attempt) match {
            case Right(entry) => at = entry.next
            case Left(e: TransferFailure) => assertEquals((e.code, e.kind), (Refusal.MissingLink, Some(Kind.Collector)))
            case Left(e) => throw e
          }
        }
        assertEquals(probe.positions.toVector, Vector(None))
        val unchanged = t.physical.current()
        assertEquals(run(target.committed(source.reservation, at.sequence)), None)
        probe.coverageFact = true
        probe.oversize = true
        refused(Refusal.Limit)(run(target.fill(source.reservation, at, batches)))
        assertEquals(t.physical.current(), unchanged)
        assertEquals(run(target.journal(source.reservation)), at)
        assertEquals(run(target.committed(source.reservation, at.sequence)), None)
        probe.oversize = false
        fill(target, source, at)
        assertEquals(probe.positions.toVector, Vector(None, None, None, Some(probe.raw)))
        refused(Refusal.MissingLink, Some(Kind.Collector))(run(target.exporting(batches)(_.validateClosure)))
        assertEquals(probe.products, 1)
        probe.productFact = true
        finishRead(t, source)
        assertEquals(probe.products, 2)
      }
    }
  }

  test("the tagged coverage envelope that cannot fit a journal row refuses before reservation") {
    ClickHouseFixture { f =>
      val base = profile.preferred
      val space = Record.Space(base.embedding.id, base.embedding.dimensions, Value.SemanticJson(base.embedding.json))
      val rawDeclared = 4096
      val rowPart = new EmptyPart(Set(Kind.Space), FamilyOrder.Registry) {
        override def stage(row: Record): NativeRow = ClickHouseTransferRegistryImportRows.stage(row)
        override def cost(row: Record, input: FrozenRecord): IO[Cost] =
          IO.pure(Cost(0, 0, 0, 0, 0, Vector.empty, rawDeclared, Set.empty, 0))
      }
      val other = new EmptyPart(Set(Kind.Adoption), FamilyOrder.Registry) {}
      val parts = Vector(rowPart, other)
      val tag = ClickHouseTransferParts.tagBytes(ClickHouseTransferParts.compose(parts).head)
      val source = new FrozenMemory(id(f), Vector(epochs, space))
      // Allow the largest possible per-row receipt plus all untagged control operations, but not a
      // coverage receipt at the newly padded cap (which includes one further tag for the empty part).
      val late = Sequence(Long.MaxValue - 1L)
      val more = Vector.fill(rawDeclared + tag * 2)(0.toByte)
      val maximal = Continue(true, Some(s"${slot(late)}/${slot(late)}"), batches.records - 1, Some(more), FamilyOrder.values.size, true).bytes
      val prior = Progress(late, Phase.Link(Some(maximal)))
      val next = Progress(late.next, Phase.Link(Some(maximal)))
      val limit = RawFiles.maxControlLine(data(Journal, slot(late), Receipt(prior, next, source.reservation.root, Vector.empty, 0, 0))) - 1
      val units = Engines.Units.copy(rowJson = limit.toInt)
      open(f, parts, units) { t =>
        val empty = run(t.importer.standing())
        val e = refused(Refusal.Limit)(source.admit(t.importer))
        assertEquals((e.kind, e.range), (None, None))
        assertEquals(run(t.importer.standing()), empty)
      }
    }
  }
}
