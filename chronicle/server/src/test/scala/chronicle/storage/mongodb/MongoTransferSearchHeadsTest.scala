package chronicle.storage.mongodb

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import chronicle.SessionProjection
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import chronicle.storage.transfer.{Fixtures as F, TransferPairSupport as Pair}
import ponygirls.mongodb.{MongoLimits, ServerSuite, TestDatabase}
import ponygirls.retrieval.Incarnation
import ponygirls.retrieval.mongodb.MongoRetrieval

final class MongoTransferSearchHeadsTest extends ServerSuite {
  import MongoTransferRegistryImportFixtures.{One, Wide, pages, refused}

  private val namespace = SessionProjection.headsNamespace
  private val session = F.id(914)
  // The life PostgreSQL's purge leaves a tombstoned source: dead, one epoch above the initial one.
  private val life = Incarnation(Incarnation.Initial.epoch + 1L, false)
  private val source = Record.Source(session, F.owner, "deleted", 1, None, true)
  private val expectation: Record.IndexExpectation = Record.IndexExpectation(namespace, session, life.epoch, life.live, Some(F.owner), None, None,
    IndexPolicy.Absent, None, None)

  private def fixture(db: TestDatabase, search: Vector[Record], archive: Vector[Record] = Vector(source),
    bounds: Bounds = Wide, limits: MongoLimits = ServerSuite.Limits)(work: (MongoTransfer, Pair.Slice) => IO[Unit]): Unit = {
    val base = MongoTransferProtocolTest.defaultSeed
    val input = base.copy(records = base.records ++ archive ++ search)
    MongoTransferProtocolTest.open(db, input, bounds = bounds, limits = limits).use { target => for {
      id <- target.targetId
      frozen = Frozen(FreezeRequest(FreezeId(input.header.freeze), id, Placement.Store), input.header)
      rows = input.records.groupBy(_.kind).view.mapValues(_.sortBy(key)(using keyOrder)).toMap
      read = F.frozenSlice(frozen, rows, (kind, after, bounds) => IO {
        val rest = rows(kind).dropWhile(r => after.exists(_.position match {
          case CursorPosition.Keyset(k) => keyOrder.lteq(key(r), k)
          case _ => throw TransferFailure(Refusal.InvalidCursor, Some(kind))
        }))
        val taken = rest.take(bounds.records)
        Page(taken, Option.when(rest.size > taken.size)(Cursor(kind, ExportWitness.Source(frozen).snapshot, CursorPosition.Keyset(key(taken.last)))))
      }, IO.unit)
      manifest <- read.exporting(bounds)(ExportView.scan(_, bounds))
      _ <- work(target, Pair.Slice(read, manifest, Reservation(frozen, manifest.root), rows))
    } yield () }.unsafeRunSync()
  }

  database.test("readback preserves a sparse native life without fabricating a head and refuses an orphan installed head") { db =>
    fixture(db, Vector(expectation)) { (target, slice) =>
      val manifest = slice.manifest
      val readback = target.exporting(One)(ReadbackWitness.scan(manifest, _, One))
      for {
        copied <- Pair.copy(target, slice, Wide)
        _ <- Pair.fill(target, slice.reservation, Wide, copied)
        _ <- target.exporting(One) { view => for {
          heads <- pages(view, Kind.IndexInstallation)
          lives <- pages(view, Kind.IndexExpectation)
          _ <- IO { assertEquals(heads, Vector.empty); assertEquals(lives, Vector(expectation)) }
          _ <- ReadbackWitness.scan(manifest, view, One)
        } yield () }
        _ <- IO.blocking {
          val r = chronicle.Fixtures.snapshot()
          val orphan = MongoTransferSearchHeadsRows.projection(F.id(915), 1, F.owner, r, None)
          db.store().write(w => MongoRetrieval.joint(w, Vector(MongoTransferSearchHeads.retrieval)) { heads =>
            MongoHeadDualWrite.install(heads.head, orphan, r.requestId.toString)
          })
        }
        failure <- refused(readback, Refusal.MissingLink)
        _ <- IO(assertEquals(failure.kind, Some(Kind.IndexInstallation)))
      } yield ()
    }
  }

  database.test("the first-copy layout marker does not consume room on a later full archive page") { db =>
    val bounds = Bounds(64, Wide.bytes)
    val limits = ServerSuite.Limits.copy(unitDocuments = 67)
    val tombstones = Vector.tabulate(bounds.records)(i => Record.Source(F.id(1000 + i), F.owner, s"removed-$i", 1, None, true))
    fixture(db, Vector.empty, tombstones, bounds, limits) { (target, slice) => for {
      _ <- Pair.copy(target, slice, bounds)
      _ <- IO.blocking {
        val staged = db.rows(MongoTransferStage.collection.name).filter(MongoTransferStage.kindOf(_) == Kind.Source)
        assertEquals(staged.size, tombstones.size)
      }
    } yield () }
  }

  // A live life of a tombstoned source is none that a purge leaves: refused in the pieces namespace beside the heads row.
  private val pieces = expectation.copy(namespace = SessionProjection.piecesNamespace, incarnation = Incarnation.Initial.epoch, live = true)
  private val laterLife = expectation.copy(incarnation = life.epoch + 1)
  for ((label, good, wrong) <- Vector(("a pieces-namespace row beside a metadata head", Vector(expectation), pieces),
    ("a later incarnation requiring fabricated history", Vector.empty, laterLife))) {
    database.test(s"preflight refuses $label with the target still pristine") { db =>
      fixture(db, good :+ wrong) { (target, slice) => for {
        before <- Pair.pristine(target)
        err <- refused(slice.source.exporting(Wide)(target.preflight(slice.reservation, slice.manifest, _)), Refusal.UnrepresentableStaging)
        after <- Pair.pristine(target)
        _ <- IO {
          assertEquals(err.kind, Some(wrong.kind))
          assertEquals(err.range, Some(rangeOf(key(wrong))))
          assertEquals(after, before)
        }
      } yield () }
    }
  }
}
