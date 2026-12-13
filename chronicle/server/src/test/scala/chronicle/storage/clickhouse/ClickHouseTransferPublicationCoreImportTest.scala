package chronicle.storage.clickhouse

import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.PublicationFixtures.*
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.{Kind as Logical, Wire as _, *}
import chronicle.storage.transfer.ImportClosure.BlockObligation
import io.circe.Json
import java.time.Instant
import java.util.UUID
import ponygirls.clickhouse.{Engines, ReadView, RuntimeInventory as Physical}

final class ClickHouseTransferPublicationCoreImportTest extends munit.FunSuite with ClickHouseContentFixtures {
  override val munitTimeout = ClickHouseAdapter.LegBound
  import ChronicleKinds.{Gen, LSeg, LVer, Src}
  private val wide = Bounds.Production
  private val scalar = Bounds(1, wide.bytes)
  private val first = Position(0, 0L)
  private val end = Position(Points.Open._1, Points.Open._2)

  test("the installed core independently pages the whole native group, historical flat identity and blocked cut") {
    ClickHouseFixture { f =>
      val engine = f.engine()
      val db = started(f, engine)
      val source = db.ingest("a", request(dense(68))).sessionId
      assert(ModelFixtures.worker(db, new Scripted, new Vectors, config, new WorkerLog().logger).once.unsafeRunSync())
      val s = db.reading(v => SrcRow.value(v.get(Src.name, Src.key(source)).get))
      val id = s.published.get.generation
      val g = db.reading(v => GenRow.value(v.get(Gen.name, Gen.key(source, id)).get))
      val physical = new Physical(f.db.direct, f.db.name, Engines.Units)
      val target = TargetId(physical.identity(), f.db.name, Backend.ClickHouse)
      val digest = Digest.hash(utf8("publication verification"))
      val freeze = FreezeId(UUID.randomUUID())
      val frozen = Frozen(FreezeRequest(freeze, target, Placement.Store), Header(PostgresLifecycle.searchFillSchema._2, UUID.randomUUID(),
        freeze.value, Instant.EPOCH, Placement.Store, digest, digest, digest, digest))
      val r = Reservation(frozen, digest)
      def at: ExportWitness.Target = {
        val head = physical.current().get
        ExportWitness.Target(r, NativeHead(target, head.sequence, utf8(head.id)))
      }
      val part = new ClickHouseTransferPublicationCoreImport(Engines.config(f.db, Engines.Units), wide)
      val cut = g.cut.get.mapObject(_.add("opaque", Json.fromString("z" * BlockBytes)))
      val body = canonicalJson(cut)
      val ref = ValueRef(body.size, Digest.hash(body))
      val root: Record.Generation = Record.Generation(GenerationId(source, id), g.revision, g.profile, g.formatLabel, g.passages,
        false, g.publishingRun, Some(Lineage(id, 0, None, Some(ProblemRows.Cut.decode(cut, source, id).window),
          Some(Value.Blocked(ValueForm.SemanticJson, ref)), g.pieces)))
      val flatId = UUID.randomUUID()
      val supportedId = UUID.randomUUID()
      val flat = root.copy(id = GenerationId(source, flatId), format = None, passageCount = 0, run = None, lineage = None)
      val supported = root.copy(id = GenerationId(source, supportedId), format = g.formatLabel, passageCount = 0, run = None, lineage = None)
      val pins = Vector(root, flat, supported)
      val windows = new ClickHouseTransferKindSeam.StageView {
        val binding = r.binding
        val bounds = wide
        def get(target: Link): Option[Record] = None
        def next(kind: Logical, prefix: Vector[Part], after: Option[Key]): Option[Record] = None
        def group(kind: Logical, prefix: Vector[Part]): Vector[Record] = Vector.empty
        def block(parent: Key, field: ValueField, at: Long): Record.ValueBlock = {
          assertEquals((parent, field), (key(root), ValueField.Cut))
          Record.ValueBlock(parent, field, at, body.slice(at.toInt, at.toInt + BlockBytes))
        }
      }
      val ctx = SegmentKind.Context
      val contextRows = ClickHouseTransferPublicationCoreImport.CoreRows - SegmentKind.values.length - pins.size + 1
      val intervals: Vector[Record.Interval] = SegmentKind.values.toVector.filterNot(_ == ctx).map { lane =>
        new Record.Interval(id, lane, Some(0), Some(id), first, id, None, end)
      } ++ Vector.tabulate(contextRows) { n =>
        new Record.Interval(id, ctx, Some(0), Some(id), Position(0, n.toLong), id, None,
          if (n + 1 == contextRows) end else Position(0, n.toLong + 1))
      }
      // Reuse ordinary source, revision and job products, not a transfer receipt or an expected-frame oracle.
      db.writing { v =>
        v.put(SrcRow.row(s.copy(published = None)))
        v.delete(Gen.name, Gen.key(source, id))
        v.delete(LVer.name, LVer.key(id, g.version.get))
        Points.kinds.foreach(lane => v.delete(LSeg.name, LSegRow.key(Segment(id, lane, 0, (0, 0L), Points.Open, id, Segment.Open))))
      }
      val installedAt = System.nanoTime()
      db.writing { v =>
        (pins ++ intervals).foreach(row => part.promote(v, windows, row, None).install(v, Vector.empty))
      }
      val install = (System.nanoTime() - installedAt) / 1e9
      val scope = PubRow.key("a", source)
      val tags = PubTagRow.key("a", source)
      val misplaced = at
      assert(engine.read(_.get(PubRow.kind.name, scope)).unsafeRunSync().nonEmpty)
      val extraScope = intercept[TransferFailure](engine.read(part.checkProducts(_, misplaced, None, wide)).unsafeRunSync())
      assertEquals((extraScope.code, extraScope.kind), (Refusal.ManifestMismatch, Some(Logical.Generation)))
      db.writing(_.delete(PubRow.kind.name, scope))
      val tagsOnly = at
      assert(engine.read(_.get(PubTagRow.kind.name, tags)).unsafeRunSync().nonEmpty)
      val extraTags = intercept[TransferFailure](engine.read(part.checkProducts(_, tagsOnly, None, wide)).unsafeRunSync())
      assertEquals((extraTags.code, extraTags.kind), (Refusal.ManifestMismatch, Some(Logical.PublicationTag)))
      db.writing(_.delete(PubTagRow.kind.name, tags))

      val w = at
      val readAt = System.nanoTime()
      val o = BlockObligation(r.binding, key(root), ValueField.Cut, ValueForm.SemanticJson, ref)
      val startWindow = engine.read(part.productBlock(_, w, o, 0)).unsafeRunSync()
      val fresh = new ClickHouseTransferPublicationCoreImport(Engines.config(f.db, Engines.Units), wide)
      val reopened = f.engine()
      def read[A](work: ReadView => A): A = reopened.read(work).unsafeRunSync()
      assertEquals(read(fresh.checkProducts(_, w, None, wide)), None)
      def all(k: Logical): Vector[Record] = {
        var after = Option.empty[Cursor]
        val out = Vector.newBuilder[Record]
        var n = 0
        while ({
          val page = read(fresh.page(_, w, k, after, scalar)); n += 1
          assert(n <= ClickHouseTransferPublicationCoreImport.CoreRows + 1)
          out ++= page.records; after = page.next; after.nonEmpty
        }) ()
        out.result()
      }
      assertEquals(all(Logical.Generation).map(encode), pins.sortBy(key)(using keyOrder).map(encode))
      assertEquals(all(Logical.Interval).map(encode), intervals.sortBy(key)(using keyOrder).map(encode))
      assertEquals(startWindow ++ read(fresh.productBlock(_, w, o, BlockBytes)), body)
      val absent = chronicle.api.ContentView(g.revision, Some(flatId))
      val unavailable = intercept[DomainError](db.pageChunks("a", source, 0, 1, Some(absent), ReadBudget.unrestricted))
      assertEquals(unavailable.code, "unavailable")
      val pin = chronicle.api.ContentView(g.revision, Some(supportedId))
      val chunks = db.pageChunks("a", source, 0, 1, Some(pin), ReadBudget.unrestricted)
      assertEquals(chunks.view, pin)
      assertEquals(chunks.chunks, Nil)
      val seen = (System.nanoTime() - readAt) / 1e9
      val coexisting = f.db.rows("SELECT sum(bytes_on_disk) AS bytes FROM system.parts WHERE database=currentDatabase() AND active").head.whole("bytes")
      println(f"publication core isolated envelope: ${intervals.size + pins.size} rows, ${body.size} cut bytes, install $install%.2fs, read $seen%.2fs, active bytes $coexisting")
      db.writing { v =>
        val installed = GenRow.value(v.get(Gen.name, Gen.key(source, id)).get)
        v.put(GenRow.row(installed.copy(cut = Some(cut.mapObject(_.add("opaque", Json.fromString("y" * BlockBytes)))))))
      }
      assertEquals(intercept[TransferFailure](read(fresh.productBlock(_, w, o, BlockBytes))).code, Refusal.TargetChanged)
      val changed = at
      assertEquals(intercept[TransferFailure](read(fresh.productBlock(_, changed, o, BlockBytes))).code, Refusal.InvalidBytes)
      val last = intervals.last
      val extra: Record.Interval = new Record.Interval(new UUID(0L, 0L), last.segment, last.since, last.stagedBy, last.lo, last.origin, last.until, last.hi)
      db.writing { v =>
        val prior = ClickHouseTransferPublicationCoreIntervals.intervalRow(last)
        v.delete(prior.kind, prior.key)
        v.put(ClickHouseTransferPublicationCoreIntervals.intervalRow(extra))
      }
      val orphan = at
      val refused = intercept[TransferFailure](read(fresh.checkProducts(_, orphan, None, wide)))
      assertEquals((refused.code, refused.kind, refused.range), (Refusal.MissingLink, Some(Logical.Interval), Some(rangeOf(key(extra)))))
    }
  }
}
