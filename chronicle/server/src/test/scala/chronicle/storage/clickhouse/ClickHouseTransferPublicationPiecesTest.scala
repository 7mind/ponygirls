package chronicle.storage.clickhouse

import cats.effect.IO
import chronicle.Wire
import chronicle.api.Chunk
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.{Kind as Logical, *}
import java.util.UUID
import ponygirls.clickhouse.{Engines, RuntimeInventory as Physical}

final class ClickHouseTransferPublicationPiecesTest extends ClickHouseTransferFixture {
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
    val open = ClickHouseTransfer.resource(cfg, deployment, Placement.Store, digest, digest, digest, batches)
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
