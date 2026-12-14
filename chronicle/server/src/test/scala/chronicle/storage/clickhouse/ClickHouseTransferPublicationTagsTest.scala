package chronicle.storage.clickhouse

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.api.{ContentView, IngestRequest}
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.{Kind as Logical, *}
import java.util.UUID
import ponygirls.clickhouse.{Engines, RuntimeInventory as Physical}

private[clickhouse] object ClickHouseTransferPublicationTagsScenario {
  import PublicationFixtures.*
  val carried = List("alpha", "zeta") // UTF-8 order is the reverse of their SHA-256 order.
  val earlier = "old-piece"
  val replacement = "new-piece"
  val passageOnly = "closed-passage-only"
  val metadataOnly = "metadata-only"
  final case class Published(session: UUID, root: ContentView, child: ContentView, inputs: IngestRequest)

  def write(archive: SessionArchive, config: Config): Published = {
    val apart = new ForwardingArchive(archive) {
      override def publishProblems(claim: Claim, rows: ProblemRows): Boolean = archive.publishProblems(claim, new ProblemRows {
        def parent: Option[PublicationParent] = rows.parent
        def passages(from: Int)(write: (Int, ProblemRows.Passages) => Unit): ProblemRows.Replayed = rows.passages(from) { (i, update) =>
          write(i, update.copy(closed = update.closed.map(p => p.copy(tags =
            List(if (p.ordinal == 0) passageOnly else s"passage-${claim.revision}-${p.ordinal}")))))
        }
        def pieces(from: Int, stored: ProblemRows.Stored)(write: (Int, Vector[ProblemRows.Piece]) => Unit): Unit =
          rows.pieces(from, stored) { (i, batch) => write(i, batch.map { p =>
            val tags = if (p.ordinal == 0) carried ++ carried.take(1) else List(if (claim.revision == 1) earlier else replacement)
            p.copy(chunk = p.chunk.copy(tags = tags))
          }) }
      })
    }
    val runtime = ModelFixtures.worker(apart, new Scripted, new Vectors, config, logstage.IzLogger())
    // Fill the same first window through JSON expansion, not a keyed row for every Context fragment.
    val padding = "\u0001" * (11 * ProblemPassages.maximumFragmentBytes)
    val messages = passages(2) ++ List(message("c2-padding", 2, padding), message("k3-tail", 3, "a finding in the final window"))
    val base = request(messages)
    val first = archive.ingest("a", base.copy(metadata = base.metadata.copy(title = "historical metadata", tags = List(metadataOnly))))
    require(runtime.once.unsafeRunSync())
    val root = archive.session("a", first.sessionId).view
    val childRequest = request(messages :+ message("n4-next", 4, "an appended finding"), Some(base.source), 1)
    val inputs = childRequest.copy(metadata = childRequest.metadata.copy(title = "current metadata", tags = List(metadataOnly)))
    archive.ingest("a", inputs)
    require(runtime.once.unsafeRunSync())
    Published(first.sessionId, root, archive.session("a", first.sessionId).view, inputs)
  }
}

final class ClickHouseTransferPublicationTagsTest extends ClickHouseTransferFixture {
  import ClickHouseTransferPublicationTagsScenario.*

  // The missing parent kinds are deliberately outside these negative slices. Let the real
  // default entrance, not the synthetic source's closure check, choose the refusal.
  private def admitSlice(target: StoreImport, fixture: FrozenMemory, limits: Bounds): chronicle.storage.transfer.Admission = {
    val source = new ExportView {
      val witness = fixture.witness
      def requireUnchanged = fixture.requireUnchanged
      def validateClosure = fixture.requireUnchanged
      def page(k: Logical, after: Option[Cursor]) = fixture.page(k, after)
      def fileWindow(file: FileId, offset: Long, length: Int) = fixture.fileWindow(file, offset, length)
    }
    val manifest = run(ExportView.scan(source, limits))
    run(target.preflight(Reservation(fixture.frozen, manifest.root), manifest, source))
  }

  test("the default entrance refuses the entire oversized counter group under a one-row copy bound") {
    ClickHouseFixture { f =>
      val one = Bounds(1, batches.bytes)
      val cfg = Engines.config(f.db, Engines.Units)
      val native = new Physical(f.db.direct, f.db.name, cfg.units)
      val id = TargetId(native.identity(), f.db.name, Backend.ClickHouse)
      val lineage = UUID.randomUUID()
      val rows = Vector.tabulate(32)(i => Record.LineageTag(lineage, f"$i%03d" + "η" * 950, i.toLong + 1L))
      val pre = new FrozenMemory(id, Vector(Record.Epochs(1L, 1L)) ++ rows, one)
      val part = new ClickHouseTransferPublicationTags(cfg, one)
      val limit = ClickHouseTransferPublicationTagsFacts.GroupBytes
      val weight = rows.map(r => ClickHouseTransferStage.prepare(r, digest, _ => part).frameBytes +
        ClickHouseTransferPublicationTagsFacts.orderBytes(key(r)) + Measure.of(ClickHouseTransferPublicationTagsRead.address(r).get))
      val crossed = weight.scanLeft(0L)(_ + _).drop(1).indexWhere(_ > limit)
      val started = System.nanoTime()
      run(ClickHouseTransferSliceOpen.resource(cfg, deployment, Placement.Store, digest, digest, digest, one).use { importer => IO.blocking {
        val before = run(importer.standing())
        val denied = refused(Refusal.Limit, Some(Logical.LineageTag))(admitSlice(importer, pre, one))
        assertEquals(denied.range, Some(rangeOf(key(rows(crossed)))))
        assertEquals(run(importer.standing()), before)
      } })
      println(f"tag census: $crossed%d rows at ${weight.take(crossed).sum}%d charged bytes before ${weight.take(crossed + 1).sum}%d refused, ${(System.nanoTime() - started) / 1e9}%.3f s")
    }
  }

  test("a product root and incremental replacement give their own membership, not current or carried tags") {
    ClickHouseAdapter.store(chronicle.Fixtures.config()) { s =>
      val store = s.asInstanceOf[ClickHouseStore].storage
      val written = write(s.archive, s.config)
      val root = written.root.generationId.get; val child = written.child.generationId.get
      val lineage = store.reading(v => SrcRow.value(v.get(SrcRow.kind.name, SrcRow.kind.key(written.session)).get).published.get.lineage)
      assertEquals(lineage, root)
      val expected = Set(Record.PublicationTag(root, passageOnly), Record.PublicationTag(root, "passage-1-1"),
        Record.PublicationTag(root, earlier), Record.PublicationTag(root, carried.head), Record.PublicationTag(root, carried.last),
        Record.PublicationTag(child, "passage-2-1"), Record.PublicationTag(child, "passage-2-2"))
      val found = store.reading(v => new ClickHouseTransferPublicationTagsRead.Products(v).memberships().toSet)
      assertEquals(found, expected.toSet[Record])
      val pinned = s.archive.passages("a", written.session, 0, 10, Some(written.root)).passages
      assert(pinned.exists(_.tags.contains(passageOnly)))
      store.reading(v => new ClickHouseTransferPublicationTagsRead.Products(v).check())
      // Changing only original text while keeping the digest addresses and counts is not equality.
      store.writing { v =>
        val keys = carried.map(t => TagCounts.row(ChronicleKinds.LTag, root, t, 1L).key)
        val hold = keys.map(k => v.get(ChronicleKinds.LTag.name, k).get)
        hold.zip(hold.reverse).foreach((a, b) => v.put(a.copy(columns = a.columns.copy(s1 = b.columns.s1))))
      }
      refused(Refusal.InvalidRecord, Some(Logical.LineageTag)) {
        store.reading(v => new ClickHouseTransferPublicationTagsRead.Products(v).counters(Logical.LineageTag))
      }
    }
  }

  test("a retained zero delta refuses at its generation before reservation") {
    ClickHouseFixture { f =>
      val cfg = Engines.config(f.db, Engines.Units)
      val native = new Physical(f.db.direct, f.db.name, cfg.units)
      val id = TargetId(native.identity(), f.db.name, Backend.ClickHouse)
      val row = Record.TagDelta(UUID.randomUUID(), "outstanding", 0L)
      val frozen = new FrozenMemory(id, Vector(Record.Epochs(1L, 1L), row))
      run(ClickHouseTransferSliceOpen.resource(cfg, deployment, Placement.Store, digest, digest, digest, batches).use { importer => IO.blocking {
        val before = run(importer.standing())
        val denied = refused(Refusal.UnrepresentableStaging, Some(Logical.TagDelta))(admitSlice(importer, frozen, batches))
        assertEquals(denied.range, Some(rangeOf(key(row))))
        assertEquals(run(importer.standing()), before)
      } })
    }
  }
}
