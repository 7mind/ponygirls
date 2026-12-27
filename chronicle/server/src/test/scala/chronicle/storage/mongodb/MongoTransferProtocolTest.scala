package chronicle.storage.mongodb

import cats.effect.{IO, Resource}
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import chronicle.{DeclaredUser, Wire}
import chronicle.api.{MutationReceipt, Result}
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import chronicle.storage.transfer.{Fixtures as TransferFixtures}
import com.mongodb.client.MongoClients
import com.mongodb.client.model.{Filters, Updates}
import java.util.concurrent.atomic.AtomicReference
import org.bson.BsonDocument
import ponygirls.auth.{AccountRecord, IndexingService}
import ponygirls.auth.mongodb.{MongoAccounts, MongoAccountTransferData}
import ponygirls.mongodb.{Doc, MeasuredResult, MeasuredWrite, MongoLimits, ServerSuite, TestDatabase}
import scala.util.Using

final class MongoTransferProtocolTest extends ServerSuite {
  import MongoTransferProtocolTest.*
  import MongoTransfer.Step

  private final class Fault extends MongoTransfer.Seam {
    private val armed = new AtomicReference[Option[(Step, Boolean)]](None)
    def arm(step: Step, lost: Boolean): IO[Unit] = IO(armed.set(Some(step -> lost)))
    private def interrupt(step: Step, lost: Boolean): Unit = {
      val next = armed.get()
      if (next.contains(step -> lost) && armed.compareAndSet(next, None)) throw TransferFailure(Refusal.Interrupted)
    }
    override def before(step: Step): Unit = interrupt(step, false)
    override def after(step: Step): Unit = interrupt(step, true)
  }
  private def expect(io: IO[Any], refusal: Refusal): IO[TransferFailure] = io.attempt.map {
    case Left(error: TransferFailure) => assertEquals(error.code, refusal); error
    case Left(other) => throw other
    case Right(_) => fail(s"expected $refusal")
  }
  private def native[A](db: TestDatabase)(f: com.mongodb.client.MongoDatabase => A): IO[A] = IO.blocking {
    Using.resource(MongoClients.create(db.server.uri))(client => f(client.getDatabase(db.name)))
  }
  private def nextCopy(source: StoreRetirement, r: Reservation, progress: Progress): IO[ImportUnit] = progress.phase match {
    case Phase.Copy(kind, after) => source.exporting(Single)(_.page(kind, after)).map(ImportUnit.prepare(r, progress, _, Single))
    case _ => IO.raiseError(new AssertionError("not copying"))
  }
  private def copyAll(source: StoreRetirement, target: StoreImport, r: Reservation, start: Progress): IO[Progress] = start.phase match {
    case Phase.Copy(_, _) => nextCopy(source, r, start).flatMap(target.commit).flatMap(e => IO.defer(copyAll(source, target, r, e.next)))
    case _ => IO.pure(start)
  }
  private def fillAll(target: StoreImport, r: Reservation, start: Progress): IO[Progress] = start.phase match {
    case Phase.Ready => IO.pure(start)
    case _ => target.fill(r, start, Single).flatMap(e => IO.defer(fillAll(target, r, e.next)))
  }
  private def copyAndFill(source: StoreRetirement, target: StoreImport, r: Reservation): IO[Unit] =
    copyAll(source, target, r, Progress.Initial).flatMap(fillAll(target, r, _)).void
  private def fixture[A](db: TestDatabase, seed: TransferFixtures.Seed = defaultSeed, fault: MongoTransfer.Seam = MongoTransfer.Seam.none, bounds: Bounds = Single)(
    test: (StoreRetirement, MongoTransfer, Admission, SealedManifest) => IO[A]): IO[A] =
    TransferFixtures.memory(seed, TransferFixtures.Options()).use { pair =>
      open(db, seed, seam = fault, bounds = bounds).use { importer =>
        prepare(pair.source, importer, seed).flatMap { (reservation, manifest) =>
          pair.source.exporting(bounds)(importer.preflight(reservation, manifest, _)).flatMap(test(pair.source, importer, _, manifest))
        }
      }
    }

  database.test("unknown empty objects created without a head move refuse admission") { db =>
    fixture(db) { (_, target, admission, _) => for {
      _ <- IO.blocking(db.store().direct.ensure("foreign_empty", Nil))
      _ <- expect(target.reserve(admission), Refusal.TargetOccupied)
      state <- target.standing()
      _ <- IO(assertEquals(state, TargetStanding.Occupied))
    } yield () }.unsafeRunSync()
  }

  database.test("late foreign DDL is detected after commit, not hidden by rollback of the reservation") { db =>
    val foreign = new MongoTransfer.Seam {
      override def after(step: Step): Unit = if (step == Step.Reserve) db.store().direct.ensure("foreign_empty", Nil)
    }
    fixture(db, fault = foreign) { (source, target, admission, _) => for {
      _ <- expect(target.reserve(admission), Refusal.TargetOccupied)
      state <- open(db).use(_.standing())
      _ <- IO(assertEquals(state, TargetStanding.Reserved(admission.reservation, Progress.Initial)))
      cancelling <- source.beginCancel(admission.reservation.id)
      disabled <- target.disable(cancelling)
      held <- open(db).use(_.standing())
      _ <- IO(assertEquals(held, TargetStanding.Disabled(disabled)))
    } yield () }.unsafeRunSync()
  }

  for (lost <- Vector(false, true)) database.test(s"a populated product namespace renamed across reservation cannot start copy (lost reply=$lost)") { db =>
    Resource.fromAutoCloseable(IO.blocking(new TestDatabase(db.server))).use { sibling =>
      val group = Doc("_id" -> Doc.text(TransferFixtures.id(70).toString), "name" -> Doc.text("foreign"), "owner" -> Doc.text("outside"))
      val race = new MongoTransfer.Seam {
        override def after(step: Step): Unit = step match {
          case Step.AdmissionInventory =>
            Using.resource(MongoClients.create(db.server.uri)) { client =>
              client.getDatabase(sibling.name).getCollection(Sharing.groups.name).renameCollection(new com.mongodb.MongoNamespace(db.name, Sharing.groups.name))
            }
          case Step.Reserve if lost => throw TransferFailure(Refusal.Interrupted)
          case _ => ()
        }
      }
      IO.blocking(sibling.store().write(_.in(Sharing.groups.name).insert(group))) *> fixture(db, fault = race) { (source, target, admission, _) =>
        val r = admission.reservation
        for {
          _ <- expect(target.reserve(admission), if (lost) Refusal.Interrupted else Refusal.TargetOccupied)
          _ <- open(db).use { reopened => for {
            _ <- expect(reopened.reserve(admission), Refusal.TargetOccupied)
            first <- nextCopy(source, r, Progress.Initial)
            _ <- expect(reopened.commit(first), Refusal.TargetOccupied)
            state <- reopened.standing()
            _ <- IO(assertEquals(state, TargetStanding.Reserved(r, Progress.Initial)))
            cancelling <- source.beginCancel(r.id)
            _ <- reopened.disable(cancelling)
          } yield () }
          _ <- IO(assertEquals(db.rows(MongoTransferAuthority.stage.name), Vector.empty))
        } yield ()
      }
    }.unsafeRunSync()
  }

  database.test("standing cannot mislabel another handle's intervening reserve as Occupied") { db =>
    fixture(db) { (_, writer, admission, _) =>
      val recorded = new AtomicReference[Option[TargetStanding]](None)
      val between = new MongoTransfer.Seam {
        override def after(step: Step): Unit = if (step == Step.Standing)
          recorded.set(Some(writer.reserve(admission).unsafeRunSync()))
      }
      open(db, seam = between).use(_.standing()).map { standing =>
        assertEquals(standing, TargetStanding.Reserved(admission.reservation, Progress.Initial))
        assertEquals(Some(standing), recorded.get())
      }
    }.unsafeRunSync()
  }

  database.test("a prepared genesis of the same count and generation but with extra fields is occupied") { db =>
    fixture(db) { (_, target, admission, _) => for {
      _ <- native(db)(_.getCollection("ponygirls_store").updateOne(Filters.eq("_id", "head"), Updates.set("unexpected", true)))
      _ <- expect(target.reserve(admission), Refusal.TargetOccupied)
      state <- target.standing()
      _ <- IO(assertEquals(state, TargetStanding.Occupied))
    } yield () }.unsafeRunSync()
  }

  database.test("empty cancellation survives a lost reply and defeats a delayed positive reservation") { db =>
    val fault = new Fault
    fixture(db, fault = fault) { (source, target, admission, _) => for {
      cancelling <- source.beginCancel(admission.reservation.id)
      _ <- fault.arm(Step.Disable, true)
      _ <- expect(target.disable(cancelling), Refusal.Interrupted)
      _ <- open(db).use { reopened => for {
        witness <- reopened.disable(cancelling)
        state <- reopened.standing(Some(admission.reservation.id))
        _ <- IO(assertEquals(state, TargetStanding.Disabled(witness)))
        _ <- expect(reopened.reserve(admission), Refusal.Disabled)
      } yield () }
    } yield () }.unsafeRunSync()
  }

  database.test("copy abort, lost reply, divergent replay and gap have exact durable progress and native costs") { db =>
    val fault = new Fault
    fixture(db, fault = fault) { (source, target, admission, _) =>
      val r = admission.reservation
      for {
        _ <- fault.arm(Step.Reserve, true)
        _ <- expect(target.reserve(admission), Refusal.Interrupted)
        first <- nextCopy(source, r, Progress.Initial)
        _ <- open(db, seam = fault).use { reopened => for {
          reserved <- reopened.reserve(admission)
          _ <- IO(assertEquals(reserved, TargetStanding.Reserved(r, Progress.Initial)))
          _ <- fault.arm(Step.Copy, false)
          _ <- expect(reopened.commit(first), Refusal.Interrupted)
          progress <- reopened.journal(r)
          _ <- IO { assertEquals(progress, Progress.Initial); assertEquals(db.rows(MongoTransferAuthority.stage.name), Vector.empty) }
          _ <- fault.arm(Step.Copy, true)
          _ <- expect(reopened.commit(first), Refusal.Interrupted)
        } yield () }
        _ <- open(db).use { reopened => for {
          old <- reopened.committed(r, first.expected.sequence).map(_.get)
          replay <- reopened.commit(first)
          _ <- IO {
            assertEquals(replay, old)
            assertEquals(db.store().read(_.head), old.evidence match { case CommitEvidence.Mongo(head, _) => head.generation; case _ => fail("not Mongo") })
            val rows = db.rows(MongoTransferAuthority.stage.name) ++ db.rows(MongoTransferJournal.control.name) ++
              db.rows(MongoTransferJournal.journal.name) ++ db.rows("ponygirls_store") ++ db.rows(ponygirls.retrieval.mongodb.MongoRetrieval.Layouts)
            val bytes = rows.map(MongoTransferAuthority.size).sum
            old.evidence match {
              case CommitEvidence.Mongo(_, cost) => assertEquals(cost, NativeCost.Mongo(5, 7, bytes))
              case _ => fail("not Mongo")
            }
          }
          altered = first.page.records.map { case u: Record.User => u.copy(credentialIdentity = "different"); case row => row }
          changed = ImportUnit.prepare(r, first.expected, first.page.copy(records = altered), Single)
          _ <- expect(reopened.commit(changed), Refusal.JournalDivergence)
          later <- nextCopy(source, r, first.next.copy(sequence = first.next.sequence.next))
          _ <- expect(reopened.commit(later), Refusal.JournalGap)
          held <- reopened.journal(r)
          _ <- IO(assertEquals(held, first.next))
        } yield () }
      } yield ()
    }.unsafeRunSync()
  }

  database.test("a native copy page fits exactly, and going over either charge by one leaves nothing committed") { db =>
    fixture(db) { (source, target, admission, _) =>
      val r = admission.reservation
      for {
        _ <- target.reserve(admission)
        first <- nextCopy(source, r, Progress.Initial)
        _ <- open(db, limits = ServerSuite.Limits.copy(unitDocuments = 4, unitIndexEntries = 7)).use { tight =>
          expect(tight.commit(first), Refusal.Limit).flatMap(error => IO(assertEquals(error.kind, Some(Kind.User))))
        }
        _ <- open(db, limits = ServerSuite.Limits.copy(unitDocuments = 5, unitIndexEntries = 6)).use { tight =>
          expect(tight.commit(first), Refusal.Limit).flatMap(error => IO(assertEquals(error.kind, Some(Kind.User))))
        }
        held <- target.journal(r)
        _ <- IO {
          assertEquals(held, Progress.Initial)
          assertEquals(db.rows(MongoTransferAuthority.stage.name), Vector.empty)
          assertEquals(db.rows(MongoTransferJournal.journal.name), Vector.empty)
        }
        fits <- open(db, limits = ServerSuite.Limits.copy(unitDocuments = 5, unitIndexEntries = 7)).use(_.commit(first))
        _ <- IO(assertEquals(fits.next, first.next))
      } yield ()
    }.unsafeRunSync()
  }

  database.test("a recreated runtime at the same database name is not the successor admitted before freeze") { db =>
    fixture(db) { (_, _, admission, _) =>
      native(db)(_.drop()) *> open(db).use { other => for {
        id <- other.targetId
        _ <- IO(assertNotEquals(id, admission.reservation.target))
        _ <- expect(other.reserve(admission), Refusal.WrongReservation)
      } yield () }
    }.unsafeRunSync()
  }

  database.test("reopened deployment and key changes refuse new writes but recover the recorded unit") { db =>
    fixture(db) { (source, target, admission, _) =>
      val r = admission.reservation
      val deployed = deployment(authoritySeed)
      val alternatives = Vector(
        deployed.copy(users = deployed.users.map(u => u.copy(admin = !u.admin))) -> Refusal.Deployment,
        deployed.copy(accounts = Digest.hash(utf8("different account epoch"))) -> Refusal.AccountKey,
        deployed.copy(accountKeyId = Some("different-key")) -> Refusal.AccountKey)
      for {
        _ <- target.reserve(admission)
        first <- nextCopy(source, r, Progress.Initial)
        committed <- target.commit(first)
        next <- nextCopy(source, r, committed.next)
        head <- IO.blocking(db.store().read(_.head))
        _ <- alternatives.traverse_ { (different, refusal) =>
          MongoTransfer.open(db.endpoint, ServerSuite.Limits, different, Single).use { reopened => for {
            stored <- reopened.committed(r, first.expected.sequence)
            replay <- reopened.commit(first)
            _ <- IO { assertEquals(stored, Some(committed)); assertEquals(replay, committed) }
            _ <- expect(reopened.commit(next), refusal)
            held <- reopened.journal(r)
            _ <- IO(assertEquals(held, committed.next))
          } yield () }
        }
        _ <- IO(assertEquals(db.store().read(_.head), head))
      } yield ()
    }.unsafeRunSync()
  }

  database.test("a resumed link one key short of the enrollment singleton cannot promote a prefix") { db =>
    fixture(db) { (source, target, admission, _) =>
      val r = admission.reservation
      for {
        _ <- target.reserve(admission)
        link <- copyAll(source, target, r, Progress.Initial)
        head <- IO.blocking(db.store().read(_.head))
        _ <- open(db, limits = ServerSuite.Limits.copy(unitIndexEntries = 11)).use { reopened => for {
          _ <- expect(reopened.fill(r, link, Single), Refusal.Limit)
          held <- reopened.journal(r)
          _ <- IO(assertEquals(held, link))
        } yield () }
        _ <- IO {
          assertEquals(db.store().read(_.head), head)
          MongoTransferAuthority.collections.foreach(c => assertEquals(db.rows(c.name), Vector.empty))
          MongoAccountTransferData.catalogue.keys.foreach(c => assertEquals(db.rows(c), Vector.empty))
        }
      } yield ()
    }.unsafeRunSync()
  }

  database.test("closure detects changed staged authority while product rows are still absent") { db =>
    fixture(db) { (source, target, admission, _) =>
      val r = admission.reservation
      def validate(progress: Progress): IO[Unit] = target.fill(r, progress, Single).attempt.flatMap {
        case Right(entry) => IO(assertEquals(db.rows(Users.collection.name), Vector.empty)) *> IO.defer(validate(entry.next))
        case Left(error: TransferFailure) =>
          IO(assertEquals(error.code, Refusal.ManifestMismatch)) *> target.journal(r).map(held => assertEquals(held, progress))
        case Left(other) => IO.raiseError(other)
      }
      for {
        _ <- target.reserve(admission)
        link <- copyAll(source, target, r, Progress.Initial)
        _ <- native(db)(_.getCollection(MongoTransferAuthority.stage.name).updateOne(Filters.eq("kind", Kind.User.id), Updates.set("row.credential", "substituted")))
        _ <- validate(link)
        _ <- IO(assertEquals(db.rows(Users.collection.name), Vector.empty))
      } yield ()
    }.unsafeRunSync()
  }

  database.test("lost validation, link, fill, verify and complete replies are read back on fresh handles") { db =>
    val fault = new Fault
    fixture(db, fault = fault) { (source, target, admission, manifest) =>
      val r = admission.reservation
      // Use the step seam to stop at the actual durable transition, not the encoding of its continuation.
      def untilLost(at: Progress): IO[Progress] = target.fill(r, at, Single).attempt.flatMap {
        case Right(entry) if entry.next.phase != Phase.Ready => IO.defer(untilLost(entry.next))
        case Right(_) => IO.raiseError(new AssertionError("maintenance did not hit the requested step"))
        case Left(TransferFailure(Refusal.Interrupted, _, _)) => open(db).use { reopened => for {
          stored <- reopened.committed(r, at.sequence).map(_.get)
          replay <- reopened.fill(r, at, Single)
          _ <- IO(assertEquals(replay, stored))
        } yield stored.next }
        case Left(other) => IO.raiseError(other)
      }
      for {
        _ <- target.reserve(admission)
        link <- copyAll(source, target, r, Progress.Initial)
        _ <- fault.arm(Step.Validate, true)
        valAt <- untilLost(link)
        _ <- IO(assertEquals(db.rows(Users.collection.name), Vector.empty))
        _ <- fault.arm(Step.Link, true)
        linked <- untilLost(valAt)
        _ <- IO(assertEquals(db.rows(Users.collection.name).size, 1))
        _ <- fault.arm(Step.Fill, true)
        ready <- untilLost(linked)
        _ <- IO(assertEquals(ready.phase, Phase.Ready))
        witness <- target.exporting(Single)(ReadbackWitness.scan(manifest, _, Single))
        _ <- fault.arm(Step.Verify, true)
        _ <- expect(target.verifyAt(r, witness), Refusal.Interrupted)
        verified <- open(db).use(_.verifyAt(r, witness))
        _ <- IO(assertEquals(verified.verifiedHead.generation, verified.readHead.generation + 1L))
        first <- nextCopy(source, r, Progress.Initial)
        _ <- expect(target.commit(first), Refusal.NotImporting)
        _ <- expect(target.fill(r, ready, Single), Refusal.NotImporting)
        retirement <- source.retire(r, verified)
        _ <- expect(target.complete(verified, retirement.copy(reservation = r.copy(root = Digest.hash(Vector.empty))), None), Refusal.WrongRetirement)
        _ <- fault.arm(Step.Complete, true)
        _ <- expect(target.complete(verified, retirement, None), Refusal.Interrupted)
        _ <- open(db).use { reopened => for {
          before <- reopened.standing()
          _ <- IO.blocking {
            val config = chronicle.Fixtures.config()
            val serving = new MongoStorage(db.store(), config, chronicle.IndexProfileCatalog.current(config), Limits.production, UnitSeam.none)
            serving.writing(_.in("after_completion").insert(Doc("_id" -> Doc.text("serving"))))
          }
          completed <- reopened.complete(verified, retirement, None)
          _ <- IO(assertEquals(before, TargetStanding.Complete(completed)))
        } yield () }
      } yield ()
    }.unsafeRunSync()
  }

  database.test("an independently moved head cannot be labelled verified") { db =>
    fixture(db) { (source, target, admission, manifest) =>
      val r = admission.reservation
      for {
        _ <- target.reserve(admission)
        _ <- copyAndFill(source, target, r)
        witness <- target.exporting(Single)(ReadbackWitness.scan(manifest, _, Single))
        _ <- native(db)(_.createCollection("late_ddl"))
        _ <- expect(target.verifyAt(r, witness), Refusal.TargetOccupied)
        _ <- native(db)(_.getCollection("late_ddl").drop())
        _ <- IO.blocking(db.store().write(_.in("moving").insert(Doc("_id" -> Doc.text("moved")))))
        _ <- expect(target.verifyAt(r, witness), Refusal.TargetChanged)
      } yield ()
    }.unsafeRunSync()
  }

  database.test("a replaced owned collection with the same indexes cannot reuse a readback witness") { db =>
    fixture(db) { (source, target, admission, manifest) =>
      val r = admission.reservation
      for {
        _ <- target.reserve(admission)
        _ <- copyAndFill(source, target, r)
        witness <- target.exporting(Single)(ReadbackWitness.scan(manifest, _, Single))
        _ <- native(db)(_.getCollection(Users.collection.name).drop())
        _ <- IO.blocking(db.store().direct.ensure(Users.collection.name, Users.collection.indexes))
        _ <- open(db).use(reopened => expect(reopened.verifyAt(r, witness), Refusal.TargetChanged))
        held <- target.standing()
        _ <- IO { assert(held.isInstanceOf[TargetStanding.Reserved]); assertEquals(db.store().read(_.head), witness.readHead.generation) }
      } yield ()
    }.unsafeRunSync()
  }

  database.test("an unrelated empty namespace after retirement does not veto first Complete") { db =>
    fixture(db) { (source, target, admission, manifest) =>
      val r = admission.reservation
      for {
        _ <- target.reserve(admission)
        _ <- copyAndFill(source, target, r)
        witness <- target.exporting(Single)(ReadbackWitness.scan(manifest, _, Single))
        verified <- target.verifyAt(r, witness)
        retirement <- source.retire(r, verified)
        _ <- native(db)(_.createCollection("external_empty_after_retirement"))
        complete <- open(db).use(_.complete(verified, retirement, None))
        _ <- IO(assertEquals(complete.head.generation, verified.verifiedHead.generation + 1L))
      } yield ()
    }.unsafeRunSync()
  }

  database.test("destructive DDL of the verified catalogue refuses first Complete") { db =>
    fixture(db) { (source, target, admission, manifest) =>
      val r = admission.reservation
      for {
        _ <- target.reserve(admission)
        _ <- copyAndFill(source, target, r)
        witness <- target.exporting(Single)(ReadbackWitness.scan(manifest, _, Single))
        verified <- target.verifyAt(r, witness)
        retirement <- source.retire(r, verified)
        _ <- native(db)(_.getCollection(Users.collection.name).drop())
        _ <- open(db).use { reopened =>
          expect(reopened.verifyAt(r, witness), Refusal.TargetChanged) *> expect(reopened.complete(verified, retirement, None), Refusal.TargetChanged)
        }
        held <- target.standing()
        _ <- IO(assertEquals(held, TargetStanding.Verified(verified)))
      } yield ()
    }.unsafeRunSync()
  }

  database.test("renaming a genuine Complete marker over an unlaid import does not enable its ordinary writer or start") { db =>
    val config = chronicle.Fixtures.config()
    val catalog = chronicle.IndexProfileCatalog.current(config)
    val declaration = chronicle.ArchiveDeclaration.of(config, catalog)
    def ordinary(db: TestDatabase): MongoStorage = new MongoStorage(db.store(), config, catalog, Limits.production, UnitSeam.none)
    val writeId = Doc("_id" -> Doc.text("ordinary"))
    def code(work: => Unit): Option[String] = try { work; None } catch { case error: chronicle.DomainError => Some(error.code) }
    Resource.fromAutoCloseable(IO.blocking(new TestDatabase(db.server))).use { donor =>
      val completed = fixture(donor) { (source, target, admission, manifest) =>
        val r = admission.reservation
        for {
          _ <- target.reserve(admission)
          _ <- copyAndFill(source, target, r)
          witness <- target.exporting(Single)(ReadbackWitness.scan(manifest, _, Single))
          verified <- target.verifyAt(r, witness)
          retirement <- source.retire(r, verified)
          _ <- target.complete(verified, retirement, None)
          _ <- IO.blocking {
            val serving = ordinary(donor)
            serving.start(declaration, _ => ())
            serving.writing(_.in("serving_probe").insert(writeId))
            assertEquals(donor.rows("serving_probe"), Vector(writeId))
          }
        } yield ()
      }
      completed *> fixture(db) { (source, target, admission, _) =>
        val r = admission.reservation
        def untilUser(at: Progress): IO[Unit] = target.fill(r, at, Single).flatMap { next =>
          IO.blocking(db.rows(Users.collection.name).nonEmpty).flatMap { present =>
            if (present) IO.unit
            else IO.defer(untilUser(next.next))
          }
        }
        for {
          _ <- target.reserve(admission)
          link <- copyAll(source, target, r, Progress.Initial)
          _ <- untilUser(link)
          head <- IO.blocking(db.store().read(_.head))
          _ <- native(donor)(_.getCollection(MongoTransferJournal.control.name).renameCollection(
            new com.mongodb.MongoNamespace(db.name, MongoTransferJournal.control.name), new com.mongodb.client.model.RenameCollectionOptions().dropTarget(true)))
          _ <- IO.blocking {
            val unproved = ordinary(db)
            val write = code(unproved.writing(_.in("serving_probe").insert(writeId)))
            val start = code(ordinary(db).start(declaration, _ => ()))
            assertEquals((write, start), (Some("transfer-reserved"), Some("transfer-reserved")))
            assertEquals(db.rows("serving_probe"), Vector.empty)
            assertEquals(db.rows(Layout.collection.name), Vector.empty)
            assertEquals(db.store().read(_.head), head)
          }
        } yield ()
      }
    }.unsafeRunSync()
  }

  database.test("loss of control and anchor reports a change while the asked reservation's journal survives") { db =>
    fixture(db) { (source, target, admission, _) =>
      val r = admission.reservation
      for {
        _ <- target.reserve(admission)
        first <- nextCopy(source, r, Progress.Initial)
        _ <- target.commit(first)
        _ <- native(db) { native =>
          native.getCollection(MongoTransferJournal.control.name).drop()
          native.getCollection(MongoTransferJournal.anchor.name).drop()
        }
        standing <- open(db).use(_.standing(Some(r.id)).attempt)
        progress <- open(db).use(_.journal(r).attempt)
        unrelated <- open(db).use { reopened =>
          reopened.standing(Some(FreezeId(TransferFixtures.id(9000)))) <*
            expect(reopened.journal(r.copy(root = Digest.hash(Vector.empty))), Refusal.WrongReservation)
        }
        _ <- native(db) { native =>
          native.getCollection(MongoTransferJournal.journal.name).drop()
          native.getCollection(MongoTransferAuthority.stage.name).drop()
        }
        boundary <- open(db).use(_.standing(Some(r.id)))
        _ <- IO {
          assertEquals(unrelated, TargetStanding.Occupied)
          assertEquals(boundary, TargetStanding.Occupied)
          assertEquals((standing, progress), (Left(TransferFailure(Refusal.TargetChanged)), Left(TransferFailure(Refusal.TargetChanged))))
        }
      } yield ()
    }.unsafeRunSync()
  }

  database.test("losing the control collection cannot pass standing or start with unlaid imported product data") { db =>
    fixture(db) { (source, target, admission, manifest) =>
      val r = admission.reservation
      for {
        _ <- target.reserve(admission)
        _ <- copyAndFill(source, target, r)
        witness <- target.exporting(Single)(ReadbackWitness.scan(manifest, _, Single))
        _ <- native(db)(_.getCollection(MongoTransferJournal.control.name).drop())
        _ <- open(db).use { reopened => for {
          _ <- expect(reopened.standing(Some(r.id)), Refusal.TargetChanged)
          _ <- expect(reopened.standing(), Refusal.TargetChanged)
          _ <- expect(reopened.verifyAt(r, witness), Refusal.TargetChanged)
        } yield () }
        _ <- IO.blocking {
          val config = chronicle.Fixtures.config()
          val catalog = chronicle.IndexProfileCatalog.current(config)
          val storage = new MongoStorage(db.store(), config, catalog, Limits.production, UnitSeam.none)
          assertEquals(intercept[chronicle.DomainError](storage.start(chronicle.ArchiveDeclaration.of(config, catalog), _ => ())).code,
            "transfer-reserved")
          assertEquals(db.rows(Layout.collection.name), Vector.empty)
          assertEquals(db.rows(Users.collection.name).size, 1)
        }
      } yield ()
    }.unsafeRunSync()
  }

  database.test("readback of a substituted native authority row fails even without a head change") { db =>
    fixture(db) { (source, target, admission, manifest) =>
      val r = admission.reservation
      for {
        _ <- target.reserve(admission)
        _ <- copyAndFill(source, target, r)
        _ <- native(db)(_.getCollection(Users.collection.name).updateOne(Filters.eq("_id", TransferFixtures.owner), Updates.set("credential", "substitution")))
        refusal <- expect(target.exporting(Single)(ReadbackWitness.scan(manifest, _, Single)), Refusal.ManifestMismatch)
        _ <- IO(assertEquals(refusal.kind, Some(Kind.User)))
      } yield ()
    }.unsafeRunSync()
  }

  database.test("readback of a target that holds an identity of provider sign-in is refused, and of the same target without one is taken") { db =>
    fixture(db) { (source, target, admission, manifest) =>
      val r = admission.reservation
      for {
        _ <- target.reserve(admission)
        _ <- copyAndFill(source, target, r)
        _ <- target.exporting(Single)(ReadbackWitness.scan(manifest, _, Single))
        _ <- native(db)(_.getCollection(Catalogue.Identities).insertOne(new org.bson.Document("_id", "0" * 64)))
        _ <- expect(target.exporting(Single)(ReadbackWitness.scan(manifest, _, Single)), Refusal.SourceLayout)
      } yield ()
    }.unsafeRunSync()
  }

  database.test("disable over verified wins on both standings after reopen") { db =>
    fixture(db) { (source, target, admission, manifest) =>
      val r = admission.reservation
      for {
        _ <- target.reserve(admission)
        _ <- copyAndFill(source, target, r)
        read <- target.exporting(Single)(ReadbackWitness.scan(manifest, _, Single))
        _ <- target.verifyAt(r, read)
        cancelling <- source.beginCancel(r.id)
        disabled <- target.disable(cancelling)
        _ <- open(db).use { reopened => for {
          exact <- reopened.standing(Some(r.id))
          global <- reopened.standing()
          _ <- IO { assertEquals(exact, TargetStanding.Disabled(disabled)); assertEquals(global, exact) }
          _ <- expect(reopened.verifyAt(r, read), Refusal.Disabled)
        } yield () }
      } yield ()
    }.unsafeRunSync()
  }

  database.test("a deferred kind is a typed preflight refusal, not an empty copy lane") { db =>
    val seed = TransferFixtures.seed()
    TransferFixtures.memory(seed, TransferFixtures.Options()).use { pair =>
      open(db, seed).use { target => for {
        admitted <- prepare(pair.source, target, seed)
        error <- expect(pair.source.exporting(Single)(target.preflight(admitted._1, admitted._2, _)), Refusal.UnrepresentableStaging)
        deferred = admitted._2.kinds.find(s => s.count > 0L && s.kind.id >= Kind.Source.id &&
          s.kind != Kind.ValueBlock && !MongoTransfer.installedKinds(s.kind)).get.kind
        _ <- IO(assertEquals(error.kind, Some(deferred)))
        state <- target.standing()
        _ <- IO(assert(state.isInstanceOf[TargetStanding.Empty]))
              } yield () }
    }.unsafeRunSync()
  }

  database.test("two opaque fingerprints with the same native key abort as one copy unit") { db =>
    fixture(db, bounds = Bounds.Production) { (source, target, admission, _) =>
      val r = admission.reservation
      def walk(at: Progress): IO[Progress] = at.phase match {
        case Phase.Copy(Kind.Fingerprint, _) => IO.pure(at)
        case _ => nextCopy(source, r, at).flatMap(target.commit).flatMap(e => IO.defer(walk(e.next)))
      }
      for {
        _ <- target.reserve(admission)
        at <- walk(Progress.Initial)
        genuine <- source.exporting(Bounds.Production)(view => ExportRows.first(view, Kind.Fingerprint))
        other <- TransferFixtures.differentOwnerFingerprint
        page = Page(genuine :+ Record.Account(other), None)
        _ <- expect(target.commit(ImportUnit.prepare(r, at, page, Bounds.Production)), Refusal.Duplicate)
        held <- target.journal(r)
        _ <- IO(assertEquals(held, at))
      } yield ()
    }.unsafeRunSync()
  }

  for (prior <- Vector(10, 100, 1000)) database.test(s"an enrollment link retains $prior prior native enrollments and reports its charge") { db =>
    val source = TransferFixtures.accounts.unsafeRunSync().find(_.kind == AccountRecord.Enrollments).get
    val service = IndexingService.Chronicle
    val shape = MongoAccountTransferData.native(service, source)
    val seeded = Vector.tabulate(prior) { n =>
      shape.document.clone().append("_id", Doc.text(s"enrollment-$n")).append("username", Doc.text(s"user-$n"))
        .append("digest", Doc.text(Digest.hash(utf8(s"seed-$n")).hex))
    }
    val store = db.store()
    MongoAccounts.prepareCollections(store)
    store.write(_.in(shape.collection).insertAll(seeded))
    val authority = new MongoTransferAuthority(Map.empty, None)
    val record = Record.Account(source)
    val staged = authority.stageRow(record)
    val stage = MongoTransferAuthority.stage
    store.direct.ensure(stage.name, stage.indexes)
    store.write(stage.in(_).insert(staged))
    val start = System.nanoTime()
    val answer = store.writeMeasured { unit =>
      val held = stage.in(unit).get(staged.getString("_id").getValue).get
      authority.link(unit, authority.staged(held))
      assert(stage.in(unit).delete(held.getString("_id").getValue))
      MeasuredWrite.Record("measurement_journal", Doc("_id" -> Doc.text("link")), ())
    }
    val millis = (System.nanoTime() - start) / 1000000.0
    assertEquals(db.rows(shape.collection).size, prior + 1)
    assertEquals(db.rows(stage.name), Vector.empty)
    answer match {
      case MeasuredResult.Recorded(_, seen) =>
        // 4 enrollment keys, 5 stage keys (_id plus four uniqueness values), fence and marker.
        assertEquals((seen.cost.documents, seen.cost.indexEntries), (4L, 11L))
        println(f"MongoDB enrollment link prior=$prior%d elapsedMs=$millis%.2f documents=${seen.cost.documents}%d keys=${seen.cost.indexEntries}%d bsonBytes=${seen.cost.bsonBytes}%d")
      case _ => fail("the measured link did not commit")
    }
  }

  database.test("native membership and declared administrator use the ordinary product rows") { db =>
    val owner = TransferFixtures.owner
    val declared = deployment(authoritySeed).users.head
    val authority = new MongoTransferAuthority(Map(owner -> declared), None)
    val user = authoritySeed.records.collectFirst { case row: Record.User if row.id == owner => row }.get
    val group = authoritySeed.records.collectFirst { case row: Record.Group => row }.get
    val store = db.store()
    store.write { unit =>
      authority.link(unit, user)
      authority.link(unit, group)
      authority.link(unit, Record.Member(group.id, owner))
    }
    assert(db.store().read(Sharing.isMember(_, group.id, owner)))
    assert(db.store().read(Users.get(_, owner)).exists(_.admin))
  }
}

private[mongodb] object MongoTransferProtocolTest {
  val Single: Bounds = Bounds(1, Bounds.Production.bytes)
  val authoritySeed: TransferFixtures.Seed = {
    val owner = TransferFixtures.owner
    val request = TransferFixtures.id(7)
    val group = TransferFixtures.id(5)
    val semantic = Value.SemanticJson(Wire.encode(Result.codecJson, Result.Mutation(MutationReceipt(request, "Invite", Some(group)))))
    TransferFixtures.Seed(TransferFixtures.header(Placement.Store), Vector(Record.User(owner, owner, false, "credential"),
      Record.Group(group, owner, "group"), Record.Invite(TransferFixtures.id(6), group, owner, TransferFixtures.now, true),
      Record.Mutation(owner, request, "mutation-digest", semantic, Some(TransferFixtures.id(8))), Record.Epochs(12, 3)), Map.empty)
  }
  lazy val defaultSeed: TransferFixtures.Seed = MongoTransferRegistryImportFixtures.closeUsers(authoritySeed)
  def deployment(seed: TransferFixtures.Seed): MongoTransfer.Deployment = {
    val h = seed.header
    val users = seed.records.collect { case u: Record.User => DeclaredUser(u.id, u.login, u.enabled, u.id == TransferFixtures.owner, u.credentialIdentity) }.toList
    MongoTransfer.Deployment(Set(h.sourceLayout), h.deployment, h.accountKeyIdentity, h.adoption, h.policy, users,
      Some(Digest.hash(Vector.fill(32)(0.toByte)).hex.take(16)), MongoTransferRegistryImportFixtures.config.indexingPolicy.defaultEnabled,
      chronicle.IndexProfileCatalog.current(MongoTransferRegistryImportFixtures.config))
  }
  def open(db: TestDatabase, seed: TransferFixtures.Seed = defaultSeed, limits: MongoLimits = ServerSuite.Limits,
    seam: MongoTransfer.Seam = MongoTransfer.Seam.none, bounds: Bounds = Single): Resource[IO, MongoTransfer] = MongoTransfer.open(db.endpoint, limits, deployment(seed), bounds, seam)

  def prepare(source: StoreRetirement, importer: MongoTransfer, seed: TransferFixtures.Seed): IO[(Reservation, SealedManifest)] = for {
    identity <- importer.targetId
    frozen <- source.freeze(FreezeRequest(FreezeId(seed.header.freeze), identity, seed.header.placement))
    manifest <- source.exporting(Single)(ExportView.scan(_, Single))
  } yield Reservation(frozen, manifest.root) -> manifest

  def reserveOnly(db: TestDatabase, seam: MongoTransfer.Seam = MongoTransfer.Seam.none): IO[TargetStanding] =
    TransferFixtures.memory(defaultSeed, TransferFixtures.Options()).use { pair =>
      open(db, seam = seam).use { importer => for {
        ready <- prepare(pair.source, importer, defaultSeed)
        admission <- pair.source.exporting(Single)(importer.preflight(ready._1, ready._2, _))
        reserved <- importer.reserve(admission)
      } yield reserved }
    }

  private object ExportRows {
    def first(view: ExportView, kind: Kind): IO[Vector[Record]] = {
      def loop(after: Option[Cursor]): IO[Vector[Record]] = view.page(kind, after).flatMap { page =>
        if (page.records.nonEmpty || page.next.isEmpty) IO.pure(page.records) else IO.defer(loop(page.next))
      }
      loop(None)
    }
  }
}
