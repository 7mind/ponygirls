package chronicle.storage.mongodb

import chronicle.*
import java.lang.management.ManagementFactory
import java.util.UUID
import org.bson.BsonDocument
import ponygirls.mongodb.{ServerSuite, WriteUnit}
import ponygirls.retrieval.ManifestSource
import ponygirls.retrieval.mongodb.MongoManifestLedger
import scala.util.{Failure, Try, Using}

/** The ordinary fill that a walk starts decides under the deployment the walk witnessed. A walk that arrives with
  * an obsolete occurrence of the embedding ledger (the identical profile, adopted again after another one) is
  * refused inside each deciding unit, and what it had committed before is left as it was. */
final class MongoWitnessedFillTest extends munit.FunSuite {
  import PiecesCarryFixture.{OrdinaryVector, config}
  import PiecesPreparationContract.{Owner, request, rows}
  import PiecesPreparationJournal.{Key, Receipt, State}

  private val catalog = IndexProfileCatalog.current(config)
  private val ledger = new MongoManifestLedger(EmbeddingLedger.namespace)
  private val other = config.copy(embedding = config.embedding.copy(revision = "other-space"))

  private type Image = Map[String, Set[BsonDocument]]
  private def image(db: MongoFixture): Image = db.collections.iterator.map(name => name -> db.db.rows(name).toSet).toMap
  private def changed(before: Image, after: Image): List[String] =
    (before.keySet ++ after.keySet).toList.sorted.filter(name => before.getOrElse(name, Set.empty) != after.getOrElse(name, Set.empty))

  /** Both walks hand their source to the ordinary fill through one entrance each. */
  private val entrances: List[(String, (MongoStorage, MongoSearchStartup.Resolved) => UUID => PiecesFill.Outcome)] = List(
    "search walk" -> ((storage, kept) => new MongoSearchFillWalk(storage, catalog, kept).installPieces),
    "held walk" -> ((storage, kept) => new MongoHeldFillWalk(storage, catalog, kept, MongoHeldReading).ordinary))

  private final class Hook extends UnitSeam {
    var after: String => Unit = _ => ()
    def unit[A](name: String, work: WriteUnit => A): WriteUnit => A = work
    def part(part: StagedPart): Unit = ()
    def left(name: String): Unit = after(name)
  }

  private def timed(name: String)(work: MongoFixture => Unit): Unit = {
    val host = ManagementFactory.getOperatingSystemMXBean
    val load = host.getSystemLoadAverage
    val start = System.nanoTime()
    try MongoFixture(work) finally
      println(f"MongoDB witnessed fill $name: ${(System.nanoTime() - start) / 1e9}%.3f s; load $load%.2f -> ${host.getSystemLoadAverage}%.2f (1 min)")
  }

  private def resolution(start: MongoSearchStartup): MongoSearchStartup.Resolved = {
    val saved = start.saved()
    saved.resolve(EmbeddingResolution.declared(config, saved.adoption))
  }

  /** One published source whose pieces are not filled, the joined deployment started and kept. */
  private def published[A](db: MongoFixture, seam: UnitSeam = UnitSeam.none)
      (work: (MongoSearchStartup, MongoSearchStartup.Resolved, UUID, Key) => A): A = {
    val legacy = db.storage(config)
    legacy.start(ArchiveDeclaration.of(config, catalog), _ => ())
    val id = legacy.ingest(Owner, request(1, None, 0)).sessionId
    val claim = legacy.claim(Set(config.profile), ClaimScope.Owner(Owner), 300).get
    assert(legacy.publishProblems(claim, rows(claim, 2, OrdinaryVector)))
    val key = Key(id, legacy.session(Owner, id).view.generationId.get)
    Using.resource(MongoSearchStartup.open(db.db.endpoint, config, ServerSuite.Limits, seam = seam)) { start =>
      val _ = start.start(resolution(start), _ => ())
      work(start, resolution(start), id, key)
    }
  }

  /** The ledger leaves the kept space on another handle and returns to the identical payload: a new occurrence. */
  private def moved(db: MongoFixture, start: MongoSearchStartup): Unit = {
    val held = start.saved().adoption.get
    val competing = db.store()
    competing.write(unit => ledger.on(unit).adopt(EmbeddingResolution.declared(other, Some(held)).manifest, ManifestSource.Declared, unit.now))
    val returned = competing.write(unit => ledger.on(unit).adopt(held.manifest, held.source, held.adoptedAt))
    assertEquals(returned, held, "the return reused the whole payload")
  }

  private def history(start: MongoSearchStartup, key: Key): Vector[PiecesPreparationJournal.Attempt] =
    start.storage.searchUnits.get.readForFill((native, _, _, _) => MongoPiecesJournal.read(native).history(key))
  private def head(start: MongoSearchStartup, id: UUID) =
    start.storage.searchUnits.get.readForFill((_, _, pieces, _) => pieces.manifestHead(id.toString))
  private def refused(answered: Try[PiecesFill.Outcome]): Throwable = answered match {
    case Failure(error) => error
    case unexpected => fail(s"the obsolete occurrence was not refused: $unexpected")
  }

  for ((name, entrance) <- entrances) {
    test(s"$name: an obsolete occurrence is refused before the first deciding borrow and writes nothing") {
      timed(s"$name obsolete before entrance") { db =>
        published(db) { (start, kept, id, key) =>
          val old = entrance(start.storage, kept)
          moved(db, start)
          // The intervening start keeps the deployment and appoints the new occurrence.
          val _ = start.start(resolution(start), _ => ())
          val before = image(db)
          val answered = Try(old(id))
          val after = image(db)
          println(s"MongoDB witnessed fill $name: the old caller answered $answered; collections changed: ${changed(before, after)}; " +
            s"head ${head(start, id).map(_.pin)}; attempts ${history(start, key).map(a => a.state -> a.receipt)}")
          refused(answered) match {
            case error: DomainError => assertEquals(error.code, "config")
            case error => fail(s"expected a typed refusal of the occurrence, got $error")
          }
          assertEquals(after, before)
          assertEquals(history(start, key), Vector.empty)
          assertEquals(head(start, id), None)
          // The same entrance under the occurrence the deployment now keeps decides as before.
          assertEquals(entrance(start.storage, resolution(start))(id), PiecesFill.Outcome.Installed)
          assertEquals(history(start, key).lastOption.flatMap(_.receipt), head(start, id).map(h => Receipt.Installed(h.pin)))
        }
      }
    }

    test(s"$name: a checkpoint that committed stands when the occurrence moves before the finish") {
      timed(s"$name obsolete before finish") { db =>
        val hook = new Hook
        published(db, hook) { (start, kept, id, key) =>
          var settled = Option.empty[Image]
          hook.after = unit => if (unit == MongoPiecesFill.Checkpoint && settled.isEmpty &&
              history(start, key).lastOption.exists(_.state == State.Sealed)) {
            moved(db, start)
            settled = Some(image(db))
          }
          val answered = Try(entrance(start.storage, kept)(id))
          assert(settled.nonEmpty, "the checkpoint never committed")
          refused(answered) match {
            case error: DomainError => assertEquals(error.code, "config")
            case error => fail(s"expected a typed refusal of the occurrence, got $error")
          }
          assertEquals(image(db), settled.get, "the finish wrote, or earlier progress was erased")
          assertEquals(history(start, key).lastOption.map(a => a.state -> a.receipt), Some(State.Sealed -> None))
          assertEquals(head(start, id), None)
        }
      }
    }

    for (moves <- List(false, true)) {
      test(s"$name: a lost reply of the finish is ${if (moves) "not settled" else "settled"} when the occurrence ${if (moves) "moved" else "is kept"}") {
        timed(s"$name lost finish reply, moved=$moves") { db =>
          val hook = new Hook
          published(db, hook) { (start, kept, id, key) =>
            var committed = Option.empty[Image]
            val lost = StorageFailure(StorageFailureClass.OutcomeUnknown, None, new IllegalStateException("test lost finish reply"))
            hook.after = unit => if (unit == MongoPiecesFill.Finish && committed.isEmpty) {
              if (moves) moved(db, start)
              committed = Some(image(db))
              throw lost
            }
            val answered = Try(entrance(start.storage, kept)(id))
            assert(committed.nonEmpty, "the finish never committed")
            val installed = head(start, id).map(h => Receipt.Installed(h.pin))
            assert(installed.nonEmpty, "the committed finish left no head")
            assertEquals(history(start, key).lastOption.flatMap(_.receipt), installed)
            if (!moves) assertEquals(answered.toOption, Some(PiecesFill.Outcome.Installed))
            else {
              val error = refused(answered)
              assert(error eq lost, "the unknown outcome was replaced by another answer")
              assertEquals(StorageFailure.classOf(error), Some(StorageFailureClass.OutcomeUnknown))
              assert(error.getSuppressed.exists { case e: DomainError => e.code == "config"; case _ => false },
                "the observation did not name the obsolete occurrence")
              assertEquals(image(db), committed.get, "the observation wrote after the occurrence moved")
            }
          }
        }
      }
    }
  }
}
