package chronicle.storage.clickhouse

import cats.effect.IO
import chronicle.Wire
import chronicle.api.Chunk
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.{Kind as Logical, *}
import java.util.UUID
import ponygirls.clickhouse.{Engines, RuntimeInventory as Physical}

final class ClickHouseTransferPublicationPiecesTest extends ClickHouseTransferFixture {
  private def retained(id: GenerationId, pieces: Long, retired: Boolean = false): Record.Generation =
    Record.Generation(id, 1, profile.preferred.profile, None, 0L, retired, None,
      Some(Lineage(id.id, 0, None, None, None, pieces)))

  // FrozenMemory's closure checker does not resolve alternate Generation links. Keep the fixture
  // frozen and have target admission judge the missing coverage, not that fixture checker.
  private def atTarget(src: FrozenMemory): ExportView = new ExportView {
    export src.{witness, requireUnchanged, fileWindow, page}
    def validateClosure: IO[Unit] = src.requireUnchanged
  }

  test("the default entrance refuses a retained lineage declaring pieces at both child streams' EOF") { ClickHouseFixture { f =>
    val cfg = Engines.config(f.db, Engines.Units)
    val physical = new Physical(f.db.direct, f.db.name, cfg.units)
    val target = TargetId(physical.identity(), f.db.name, Backend.ClickHouse)
    val session = UUID.randomUUID()
    val origin = UUID.randomUUID()
    val g = retained(GenerationId(session, origin), 1L)
    val revision = RevisionId(session, g.revision)
    val legacy = ArchiveOrigin.Legacy(revision)
    val ask = chronicle.PublicationFixtures.request(Nil).copy(files = Nil)
    val base = profile.preferred
    val registry = Vector(Record.Space(base.embedding.id, base.embedding.dimensions, Value.SemanticJson(base.embedding.json)),
      Record.Profile(base.profile, base.embedding.id, base.policy.toString, Value.SemanticJson(base.descriptor))) ++
      deployment.users.toVector.map(u => Record.OwnerTarget(u.id, base.profile, 7L))
    val intervals = SegmentKind.values.toVector.map(lane =>
      Record.Interval(origin, lane, Some(0), Some(origin), Position(0, 0L), origin, None, Position(Points.Open._1, Points.Open._2)))
    val rows = authority ++ registry ++ intervals ++ Vector(
      Record.Source(session, "owner", chronicle.Uploads.sourceKey(ask.source), g.revision, None, false),
      Record.Revision(revision, UUID.randomUUID(), legacy, Some(ask.digest),
        Value.SemanticJson(Wire.parse(chronicle.EpochWriter.envelope(ask))), None, 0, 0),
      Record.Origin(legacy, session, None, 0, 0))
    val open = ClickHouseTransferSliceOpen.resource(cfg, deployment, Placement.Store, digest, digest, digest, batches)
    run(open.use { importer => IO.blocking {
      val before = run(importer.standing())
      before match {
        case TargetStanding.Empty(inv) => inv.requireEmpty()
        case other => fail(s"expected pristine target, got $other")
      }
      def preflight(pin: Record.Generation): Either[Throwable, Admission] = {
        val src = new FrozenMemory(target, rows :+ pin)
        val view = atTarget(src)
        val manifest = run(ExportView.scan(view, batches))
        run(importer.preflight(Reservation(src.frozen, manifest.root), manifest, view).attempt)
      }
      // Same complete manifest apart from the generation's count; a genuinely empty lineage is admissible.
      preflight(g.copy(lineage = g.lineage.map(_.copy(pieces = 0L)))).fold(e => throw e, _ => ())
      val result = preflight(g)
      assertEquals(run(importer.standing()), before)
      result match {
        case Left(e: TransferFailure) =>
          assertEquals((e.code, e.kind, e.range), (Refusal.InvalidDensity, Some(Logical.Generation), Some(rangeOf(key(g)))))
        case Left(e) => throw e
        case Right(_) => fail("the default entrance issued an admission with both child streams empty and a nonzero piece count")
      }
    } })
  }}

  private def restored(gens: Vector[Record.Generation]): ClickHouseTransferKindSeam.StageView = new ClickHouseTransferKindSeam.StageView {
    private val frames = gens.map(g => key(g) -> ClickHouseTransferPublicationCoreImportRows.stage(g).document)
    val binding: Digest = digest
    val bounds: Bounds = batches
    def next(kind: Logical, prefix: Vector[Part], after: Option[Key]): Option[Record] = {
      assertEquals(prefix, Vector.empty[Part])
      kind match {
        case Logical.Generation => frames.find((k, _) => after.forall(keyOrder.lt(_, k))).map((_, frame) =>
          ClickHouseTransferPublicationCoreImportRows.restore(kind, frame))
        case Logical.Piece | Logical.PieceLink => None
        case other => fail(s"empty piece coverage read $other")
      }
    }
    def get(link: Link): Option[Record] = fail(s"empty piece coverage looked up $link")
    def group(kind: Logical, prefix: Vector[Part]): Vector[Record] = fail(s"empty piece coverage grouped $kind")
    def block(parent: Key, field: ValueField, offset: Long): Record.ValueBlock = fail(s"empty piece coverage fetched $field")
  }

  test("restored coverage refuses the contradiction when both children are absent") { ClickHouseFixture { f =>
    val part = new ClickHouseTransferPublicationPieces(deployment, Engines.config(f.db, Engines.Units), batches)
    val g = retained(GenerationId(UUID.randomUUID(), UUID.randomUUID()), 1L)
    val denied = refused(Refusal.InvalidDensity, Some(Logical.Generation))(part.coverage(restored(Vector(g)), None))
    assertEquals(denied.range, Some(rangeOf(key(g))))
  }}

  test("the empty piece census reaches EOF at its parent limit and refuses the next generation") { ClickHouseFixture { f =>
    val cfg = Engines.config(f.db, Engines.Units)
    val physical = new Physical(f.db.direct, f.db.name, cfg.units)
    val target = TargetId(physical.identity(), f.db.name, Backend.ClickHouse)
    val one = Bounds(1, batches.bytes)
    val part = new ClickHouseTransferPublicationPieces(deployment, cfg, one)
    val cap = ClickHouseTransferPublicationPiecesProof.ParentRows
    val session = new UUID(0L, 1L)
    val zero = retained(GenerationId(session, new UUID(0L, 0L)), 0L)
    val flat = retained(GenerationId(session, new UUID(0L, 1L)), 0L).copy(lineage = None)
    val pins = Vector(zero, flat) ++ Vector.tabulate(cap - 2)(n =>
      retained(GenerationId(session, new UUID(0L, n.toLong + 2L)), 1L, retired = true))
    val overflow = retained(GenerationId(new UUID(0x2000000000000000L, 1L), UUID.randomUUID()), 1L, retired = true)
    def admit(rows: Vector[Record.Generation]): Unit = {
      val view = atTarget(new FrozenMemory(target, rows, one))
      val manifest = run(ExportView.scan(view, one))
      run(part.admitFrozen(view, manifest))
      ()
    }
    val frozenStart = System.nanoTime()
    admit(pins)
    val frozenTime = (System.nanoTime() - frozenStart) / 1e9
    val stage = restored(pins)
    val restoredStart = System.nanoTime()
    assertEquals(part.coverage(stage, None), None)
    val restoredTime = (System.nanoTime() - restoredStart) / 1e9
    val denied = refused(Refusal.Limit, Some(Logical.Generation))(admit(pins :+ overflow))
    assertEquals(denied.range, Some(rangeOf(key(overflow))))
    val bytes = pins.iterator.map(g => encode(g).size.toLong + encodeKey(key(g)).size).sum
    println(f"empty piece census: ${pins.size}%d generations, $bytes%d canonical frame and locator bytes, frozen $frozenTime%.3f s; restored callback $restoredTime%.3f s")
  }}

  test("the default entrance refuses the over-cap piece before reservation even with one-record pages") { ClickHouseFixture { f =>
    val cfg = Engines.config(f.db, Engines.Units)
    val physical = new Physical(f.db.direct, f.db.name, cfg.units)
    val target = TargetId(physical.identity(), f.db.name, Backend.ClickHouse)
    val origin = UUID.randomUUID()
    val session = UUID.randomUUID()
    val cap = ClickHouseTransferPublicationPiecesProof.MaxPieces
    val rows = Vector.tabulate(cap + 1) { n =>
      val id = UUID.randomUUID()
      val c = Chunk(id, session, "piece", "sentence", Nil, List(chronicle.api.Span(s"m$n", 0, 5)), 0.0)
      Record.Piece(PieceId(origin, n, id), Value.SemanticJson(Wire.encode(Chunk.codecJson, c)), VectorBits.Absent, None)
    }
    val src = new FrozenMemory(target, Record.Epochs(1L, 1L) +: rows, Bounds(1, batches.bytes))
    // The target, not the fixture's closure checker, must choose the first refusal.
    val stream = new ExportView {
      export src.{witness, requireUnchanged, fileWindow, page}
      def validateClosure: IO[Unit] = src.requireUnchanged
    }
    val manifest = run(ExportView.scan(stream, batches))
    val reservation = Reservation(src.frozen, manifest.root)
    val open = ClickHouseTransferSliceOpen.resource(cfg, deployment, Placement.Store, digest, digest, digest, batches)
    run(open.use { importer => IO.blocking {
      val before = run(importer.standing())
      val started = System.nanoTime()
      val denied = refused(Refusal.Limit, Some(Logical.Piece))(run(importer.preflight(reservation, manifest, stream)))
      assertEquals(denied.range, Some(rangeOf(key(rows.last))))
      assertEquals(run(importer.standing()), before)
      println(f"piece census: ${rows.size}%d rows and ${rows.map(encode(_).size).sum}%d wire bytes, ${(System.nanoTime() - started) / 1e9}%.3f s; refused before reservation")
    } })
  }}

  test("readback of a native carried publication uses acknowledged products, exact bits, and the message's position") {
    ClickHouseAdapter.store(chronicle.Fixtures.config()) { contract =>
      import chronicle.{Claim, ForwardingArchive, ProblemRows, PublicationParent}
      val store = contract.asInstanceOf[ClickHouseStore].storage
      val bits = scala.collection.mutable.Map.empty[UUID, VectorBits]
      val capture = new ForwardingArchive(store) {
        override def publishProblems(claim: Claim, rows: ProblemRows): Boolean = store.publishProblems(claim, new ProblemRows {
          def parent: Option[PublicationParent] = rows.parent
          def passages(from: Int)(write: (Int, ProblemRows.Passages) => Unit): ProblemRows.Replayed = rows.passages(from)(write)
          def pieces(from: Int, stored: ProblemRows.Stored)(write: (Int, Vector[ProblemRows.Piece]) => Unit): Unit =
            rows.pieces(from, stored) { (step, pieces) =>
              val supplied = pieces.map { p =>
                // A finite signed zero and subnormal are indistinguishable by a similarity score.
                val vector = Vector(1.0, -0.0, java.lang.Float.intBitsToFloat(1).toDouble)
                bits(p.chunk.id) = VectorBits.Present(vector.size, vector.map(x => java.lang.Float.floatToRawIntBits(x.toFloat)))
                p.copy(embedded = ProblemRows.Embedded.Accepted(vector))
              }
              write(step, supplied)
            }
        })
      }
      val published = ClickHouseTransferPublicationTagsScenario.write(capture, contract.config)
      val actual = store.reading(v => ClickHouseTransferPublicationPiecesRead.products(v, batches.bytes))
      val old = published.root.generationId.get
      val child = published.child.generationId.get
      val rootPin = store.pageChunks("a", published.session, 0, 20, Some(published.root))
      val childPin = store.pageChunks("a", published.session, 0, 20, Some(published.child))
      val byId = actual.map(p => p.chunk.id -> p).toMap
      val ids = rootPin.chunks.map(_.id).toSet ++ childPin.chunks.map(_.id)
      assertEquals(byId.keySet, ids)
      assert(actual.exists(p => p.link.origin == child && p.link.position != p.message))
      assert(childPin.chunks.exists(c => byId(c.id).link.origin == old))
      actual.foreach(p => assertEquals(p.piece.vector, bits(p.chunk.id)))
    }
  }

}
