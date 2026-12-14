package chronicle.storage.clickhouse

import chronicle.*
import java.time.Instant
import java.util.UUID
import ponygirls.clickhouse.WriteView
import ponygirls.retrieval.{AdoptedManifest, EmbeddingManifest, ManifestSource}
import ponygirls.retrieval.clickhouse.ClickHouseManifestLedger
import scala.util.{Failure, Try}

/** The ordinary fill that a walk starts decides under the deployment the walk witnessed. A walk that arrives with an
  * obsolete occurrence of the embedding ledger (the identical manifest, adopted again after another one) is refused
  * inside each deciding unit; what it had committed before is left as it was. */
final class ClickHouseWitnessedFillTest extends munit.FunSuite {
  import ClickHousePiecesFillFixtures.{Seen, World}
  import ClickHouseSearchFillFixture.{load, slots, walk}
  import PiecesPreparationJournal.{Key, Receipt, State}
  override val munitTimeout = ClickHouseAdapter.LegBound

  private val ledger = new ClickHouseManifestLedger(EmbeddingLedger.namespace)

  private def timed(name: String)(work: (ClickHouseFixture, World) => Unit): Unit = {
    val start = System.nanoTime()
    val before = load
    try ClickHouseFixture(f => work(f, new World(f, f.engine(), new UnitGate)))
    finally println(f"ClickHouse witnessed fill $name: ${(System.nanoTime() - start) / 1e9}%.3f s; load $before to $load")
  }

  private def adopted(w: World): AdoptedManifest = w.storage.writing(view =>
    ledger.on(view).adopt(EmbeddingManifest(EmbeddingSpaceDescriptor.from(w.config.embedding), None), ManifestSource.Declared, Instant.now()))

  /** The ledger leaves the held space on another handle and returns to the identical payload: a new occurrence. */
  private def moved(w: World, held: AdoptedManifest): Unit = {
    val competing = w.another(UnitSeam.none)
    val other = w.config.embedding.copy(revision = "other-space")
    competing.writing(view => ledger.on(view).adopt(EmbeddingManifest(EmbeddingSpaceDescriptor.from(other), None), ManifestSource.Declared, Instant.now()))
    val returned = competing.writing(view => ledger.on(view).adopt(held.manifest, held.source, held.adoptedAt))
    assertEquals(returned, held, "the return reused the whole payload")
  }

  /** Both walks hand their source to the ordinary fill through one entrance each; the caller witnesses the deployment
    * as it starts: the search walk at its preflight, the held walk by the occurrence it is given. */
  private val entrances: List[(String, (World, AdoptedManifest, Option[ClickHouseStorage]) => UUID => PiecesFill.Outcome)] = List(
    "search walk" -> { (w, held, on) =>
      val lane = walk(w, on = on, saved = Some(held))
      lane.preflight()
      lane.installPieces
    },
    "held walk" -> { (w, held, on) =>
      val storage = on.getOrElse(w.storage)
      new ClickHouseHeldFillWalk(storage, w.catalog, ClickHouseHeldReading.observe(storage, w.catalog)).ordinary
    })

  private def refused(answered: Try[PiecesFill.Outcome]): Throwable = answered match {
    case Failure(error) => error
    case unexpected => fail(s"the obsolete occurrence was not refused: $unexpected")
  }

  private def state(f: ClickHouseFixture, w: World, key: Key) = (slots(f), w.seen(key))

  for ((name, entrance) <- entrances) {
    test(s"$name: an obsolete occurrence is refused before the first deciding borrow and writes nothing") {
      timed(s"$name obsolete before entrance") { (f, w) =>
        val (key, _) = w.root(2)
        val held = adopted(w)
        val old = entrance(w, held, None)
        moved(w, held)
        val before = state(f, w, key)
        val answered = Try(old(key.session))
        val after = state(f, w, key)
        println(s"ClickHouse witnessed fill: the old caller answered $answered; commit slots ${before._1} -> ${after._1}; " +
          s"head ${after._2.point.head.map(_.pin)}; attempts ${after._2.history.map(a => a.state -> a.receipt)}")
        refused(answered) match {
          case error: DomainError => assertEquals(error.code, ClickHouseHeldReading.OccurrenceChanged)
          case error => fail(s"expected a typed refusal of the occurrence, got $error")
        }
        assertEquals(after, before)
        assertEquals(after._2.history, Vector.empty)
        assertEquals(after._2.point.head, None)
        // A fresh caller under the occurrence the deployment now keeps decides as before.
        assertEquals(entrance(w, held, None)(key.session), PiecesFill.Outcome.Installed)
        val installed = w.seen(key)
        assertEquals(installed.history.lastOption.flatMap(_.receipt), installed.point.head.map(h => Receipt.Installed(h.pin)))
      }
    }

    test(s"$name: a checkpoint that committed stands when the occurrence moves before the finish") {
      timed(s"$name obsolete before finish") { (f, w) =>
        val (key, _) = w.root(2)
        val held = adopted(w)
        val old = entrance(w, held, None)
        var settled = Option.empty[(Long, Seen)]
        w.gate.before = name => if (name == ClickHousePiecesFill.Finish && settled.isEmpty) {
          moved(w, held)
          settled = Some(state(f, w, key))
        }
        val answered = try Try(old(key.session)) finally w.gate.before = _ => ()
        assert(settled.nonEmpty, "the finish was never entered")
        val after = state(f, w, key)
        println(s"ClickHouse witnessed fill: the old caller answered $answered before its finish; head ${after._2.point.head.map(_.pin)}; " +
          s"attempts ${after._2.history.map(a => a.state -> a.receipt)}")
        refused(answered) match {
          case error: DomainError => assertEquals(error.code, ClickHouseHeldReading.OccurrenceChanged)
          case error => fail(s"expected a typed refusal of the occurrence, got $error")
        }
        assertEquals(after, settled.get, "the finish wrote, or earlier progress was erased")
        assertEquals(after._2.history.lastOption.map(a => a.state -> a.receipt), Some(State.Sealed -> None))
        assertEquals(after._2.point.head, None)
      }
    }

    for (moves <- List(false, true)) {
      test(s"$name: a lost reply of the finish is ${if (moves) "not settled" else "settled"} when the occurrence ${if (moves) "moved" else "is kept"}") {
        timed(s"$name lost finish reply, moved=$moves") { (f, w) =>
          val (key, _) = w.root(2)
          val held = adopted(w)
          var committed = Option.empty[(Long, Seen)]
          val lost = StorageFailure(StorageFailureClass.OutcomeUnknown, None, new IllegalStateException("test lost finish reply"))
          val seam = new UnitSeam {
            def unit[A](name: String, work: WriteView => A): WriteView => A = work
            def left(name: String): Unit = if (name == ClickHousePiecesFill.Finish && committed.isEmpty) {
              if (moves) moved(w, held)
              committed = Some(state(f, w, key))
              throw lost
            }
          }
          val old = entrance(w, held, Some(w.another(seam)))
          val answered = Try(old(key.session))
          assert(committed.nonEmpty, "the finish never committed")
          val after = state(f, w, key)
          println(s"ClickHouse witnessed fill: lost finish reply, moved=$moves, the old caller answered $answered; " +
            s"suppressed ${answered.failed.toOption.map(_.getSuppressed.toList)}; head ${after._2.point.head.map(_.pin)}")
          val installed = after._2.point.head.map(h => Receipt.Installed(h.pin))
          assert(installed.nonEmpty, "the committed finish left no head")
          assertEquals(after._2.history.lastOption.flatMap(_.receipt), installed)
          if (!moves) assertEquals(answered.toOption, Some(PiecesFill.Outcome.Installed))
          else {
            val error = refused(answered)
            assert(error eq lost, "the unknown outcome was replaced by another answer")
            assertEquals(StorageFailure.classOf(error), Some(StorageFailureClass.OutcomeUnknown))
            assert(error.getSuppressed.exists { case e: DomainError => e.code == ClickHouseHeldReading.OccurrenceChanged; case _ => false },
              "the observation did not name the obsolete occurrence")
            assertEquals(after, committed.get, "the observation wrote after the occurrence moved")
          }
        }
      }
    }
  }
}
