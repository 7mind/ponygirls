package chronicle.storage.mongodb

import cats.effect.IO
import cats.effect.std.Hotswap
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import chronicle.{ArchiveDeclaration, DomainError, IndexProfileCatalog}
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import chronicle.storage.transfer.{Fixtures as F}
import com.mongodb.client.MongoClients
import com.mongodb.client.model.Filters
import java.util.concurrent.atomic.AtomicReference
import org.bson.BsonDocument
import ponygirls.mongodb.{Doc, ServerSuite, TestDatabase}
import ponygirls.retrieval.mongodb.MongoRetrieval
import scala.util.Using

final class MongoTransferRegistryImportRecoveryTest extends ServerSuite {
  import MongoTransfer.Step
  import MongoTransferProtocolTest.open
  import MongoTransferRegistryImportFixtures.*

  private final class Fault extends MongoTransfer.Seam {
    private val armed = new AtomicReference[Option[(Step, Boolean)]](None)
    def arm(step: Step, lost: Boolean): IO[Unit] = IO(armed.set(Some(step -> lost)))
    private def interrupt(step: Step, lost: Boolean): Unit = {
      val next = armed.get()
      if (next.contains(step -> lost) && armed.compareAndSet(next, None)) throw TransferFailure(Refusal.Interrupted)
    }
    override def before(s: Step): Unit = interrupt(s, false)
    override def after(s: Step): Unit = interrupt(s, true)
  }
  private val products = Vector(Users.collection.name, Registry.spaces.name, Registry.profiles.name, Targets.collection.name,
    SpaceChanges.collection.name, MongoRetrieval.Manifests)
  private val observed = products ++ Vector(Layout.collection.name, MongoTransferStage.collection.name,
    MongoTransferJournal.journal.name, MongoTransferJournal.control.name)
  private final case class Durable(head: Long, documents: Vector[Vector[BsonDocument]])
  private def snapshot(db: TestDatabase, read: ponygirls.mongodb.MongoStore): IO[Durable] = IO.blocking {
    Durable(read.read(_.head), observed.map(db.rows))
  }
  private def transition(db: TestDatabase, reader: ponygirls.mongodb.MongoStore, r: Reservation, at: Progress,
    faulting: MongoTransfer, reopen: IO[MongoTransfer], fault: Fault, before: Step, after: Step, label: String, records: Int,
    productsFault: Boolean = false)(work: MongoTransfer => IO[JournalEntry]): IO[(MongoTransfer, Progress)] = for {
    stable <- snapshot(db, reader)
    _ <- fault.arm(before, false)
    _ <- refused(work(faulting), Refusal.Interrupted)
    afterAbort <- reopen
    aborted <- afterAbort.journal(r)
    absent <- afterAbort.committed(r, at.sequence)
    untouched <- snapshot(db, reader)
    _ <- IO { assertEquals(aborted, at); assertEquals(absent, None); assertEquals(untouched, stable) }
    beforeCommit <- if (productsFault)
      fault.arm(Step.Products, true) *> refused(work(afterAbort), Refusal.Interrupted) *>
        snapshot(db, reader).map(s => assertEquals(s, stable)) *> reopen
    else IO.pure(afterAbort)
    _ <- fault.arm(after, true)
    _ <- measured(db, label + " commit (lost reply)", records)(refused(work(beforeCommit), Refusal.Interrupted))
    fresh <- reopen
    saved <- fresh.committed(r, at.sequence).map(_.getOrElse(fail("lost reply has no durable receipt")))
    committed <- fresh.journal(r)
    advanced <- snapshot(db, reader)
    _ <- IO {
      assertEquals(saved.expected, at)
      assertEquals(saved.next.sequence, at.sequence.next)
      assertEquals(committed, saved.next)
      assertEquals(advanced.head, stable.head + 1L)
      saved.evidence match {
        case CommitEvidence.Mongo(_, cost) => println(s"registry import $label measured native: $cost")
        case _ => fail("the MongoDB commit did not report native costs")
      }
    }
    again <- measured(db, label + " replay", records)(work(fresh))
    same <- snapshot(db, reader)
    _ <- IO { assertEquals(again, saved); assertEquals(same, advanced) }
  } yield fresh -> committed

  private def ready(db: TestDatabase, seed: F.Seed, fault: Fault)(body: (StoreRetirement, MongoTransfer, IO[MongoTransfer], Admission, SealedManifest, ponygirls.mongodb.MongoStore) => IO[Unit]): IO[Unit] =
    F.memory(seed, F.Options()).use { pair =>
      Hotswap.create[IO, MongoTransfer].use { handles =>
        // Each swap releases the old importer. A replay and the next new unit both use the fresh handle.
        val reopen = handles.swap(open(db, seed, seam = fault, bounds = Wide))
        reopen.flatMap { target =>
          preflight(pair.source, target, seed, Wide).flatMap { (a, m) =>
            target.reserve(a) *> IO.blocking(db.store()).flatMap(body(pair.source, target, reopen, a, m, _))
          }
        }
      }
    }

  database.test("registry copy and final block abort and replay without moving the head twice") { db =>
    timed("copy boundaries") {
      val seed = history(config, BlockBytes)
      val fault = new Fault
      ready(db, seed, fault) { (source, initial, reopen, a, seal, reader) =>
        val r = a.reservation
        def copy(t: MongoTransfer, at: Progress): IO[(MongoTransfer, Progress)] = at.phase match {
          case Phase.Copy(k, _) => next(source, r, at, Wide).flatMap { u =>
            val work = if ((k.family == Manifest.Family.Registry || k == Kind.ValueBlock) && u.page.records.nonEmpty)
              IO.whenA(k == Kind.Adoption) {
                val tight = ServerSuite.Limits.copy(unitDocuments = u.page.records.size + 2)
                for {
                  stable <- snapshot(db, reader)
                  e <- open(db, seed, limits = tight, bounds = Wide).use(t => refused(t.commit(u), Refusal.Limit))
                  after <- snapshot(db, reader)
                  absent <- t.committed(r, at.sequence)
                  _ <- IO { assertEquals(e.kind, Some(k)); assertEquals(after, stable); assertEquals(absent, None) }
                } yield ()
              } *> transition(db, reader, r, at, t, reopen, fault, Step.Copy, Step.Copy, s"copy $k", u.page.records.size)(_.commit(u))
            else t.commit(u).map(e => t -> e.next)
            work.flatMap((fresh, next) => IO.defer(copy(fresh, next)))
          }
          case _ => IO.pure(t -> at)
        }
        for {
          resumed <- copy(initial, Progress.Initial)
          (t, p) = resumed
          before <- snapshot(db, reader)
          _ <- open(db, seed, bounds = One).use { other =>
            refused(other.journal(r), Refusal.Deployment) *> refused(other.fill(r, p, One), Refusal.Deployment)
          }
          after <- snapshot(db, reader)
          _ <- IO(assertEquals(after, before))
          _ <- until(t, source, r, Wide, p)(_ => false)
          _ <- t.exporting(Wide)(ReadbackWitness.scan(seal, _, Wide))
        } yield ()
      }.unsafeRunSync()
    }
  }

  private def position(p: Progress): Option[MongoTransferControl.Position] = p.phase match {
    case Phase.Link(raw) => Some(MongoTransferControl.position(raw))
    case _ => None
  }
  // Locate the actual focus, using the same staged order, rather than arming the first link/validate call.
  private def focus(db: TestDatabase, p: MongoTransferControl.Position): Option[Kind] = {
    val scratch = db.rows(MongoTransferStage.collection.name)
    val row = if (p.more.nonEmpty) scratch.find(_.getString("_id").getValue == p.last)
      else scratch.find(_.getString("_id").getValue.compareTo(p.last) > 0)
    row.map(MongoTransferStage.kindOf)
  }

  database.test("real registry validation, intermediate coverage and Validated have independent commit boundaries") { db =>
    timed("validation and coverage boundaries") {
      val fault = new Fault
      val seed = history(config, BlockBytes)
      ready(db, seed, fault) { (source, initial, reopen, a, seal, reader) =>
        val r = a.reservation
        def validate(t: MongoTransfer, p: Progress, sweptOne: Boolean): IO[(MongoTransfer, Progress)] = IO.defer {
          val at = position(p).getOrElse(fail("expected validation"))
          if (at.promoting) IO.pure(t -> p)
          else {
            val registrySweep = at.coverage.contains(ImportClosure.FamilyOrder.Registry)
            val local = Option.unless(at.coverage.nonEmpty)(focus(db, at)).flatten.filter(_.family == Manifest.Family.Registry)
            val finalSweep = at.coverage.contains(t.coverageOrder.last) && (!registrySweep || sweptOne)
            val answer = if (registrySweep || local.nonEmpty || finalSweep) {
              val label = local.fold(if (finalSweep) "Validated" else "coverage")(k => s"validate $k")
              transition(db, reader, r, p, t, reopen, fault, Step.Validate, if (finalSweep) Step.Validated else Step.Validate, label, if (finalSweep) 0 else 1)(
                _.fill(r, p, Wide))
            } else t.fill(r, p, Wide).map(e => t -> e.next)
            answer.flatMap((fresh, next) => validate(fresh, next, sweptOne || registrySweep))
          }
        }
        for {
          p <- until(initial, source, r, Wide, Progress.Initial)(_.phase.isInstanceOf[Phase.Link])
          resumed <- validate(initial, p, false)
          (t, v) = resumed
          _ <- IO(products.foreach(name => assertEquals(db.rows(name), Vector.empty)))
          _ <- until(t, source, r, Wide, v)(_ => false)
          _ <- t.exporting(Wide)(ReadbackWitness.scan(seal, _, Wide))
        } yield ()
      }.unsafeRunSync()
    }
  }

  database.test("each registry promotion rolls products back before cleanup and survives a lost reply; verify is not complete") { db =>
    timed("promotion and verify boundaries") {
      val fault = new Fault
      val seed = history(config, BlockBytes)
      ready(db, seed, fault) { (source, initial, reopen, a, seal, reader) =>
        val r = a.reservation
        val wanted = seed.records.collect { case row if row.kind.family == Manifest.Family.Registry => row.kind }.toSet
        val witnessed = scala.collection.mutable.Set.empty[Kind]
        def promote(t: MongoTransfer, p: Progress): IO[MongoTransfer] = IO.defer {
          position(p) match {
            case Some(at) =>
              focus(db, at).filter(_.family == Manifest.Family.Registry) match {
                case Some(k) =>
                  val firstRegistryProduct = witnessed.isEmpty
                  witnessed += k
                  transition(db, reader, r, p, t, reopen, fault, Step.Link, Step.Link, s"promote $k", 1, productsFault = true)(
                    _.fill(r, p, Wide)).flatMap { (fresh, next) =>
                    IO.whenA(firstRegistryProduct)(fence(db, reader)) *> promote(fresh, next)
                  }
                case None => t.fill(r, p, Wide).flatMap(e => promote(t, e.next))
              }
            case None => until(t, source, r, Wide, p)(_ => false).as(t)
          }
        }
        for {
          p <- until(initial, source, r, Wide, Progress.Initial)(p => position(p).exists(_.promoting))
          t <- promote(initial, p)
          _ <- IO(assertEquals(witnessed.toSet, wanted))
          witness <- measured(db, "readback scan", seal.kinds.map(_.count.toInt).sum)(t.exporting(Wide)(ReadbackWitness.scan(seal, _, Wide)))
          stable <- snapshot(db, reader)
          _ <- fault.arm(Step.Verify, false)
          _ <- refused(t.verifyAt(r, witness), Refusal.Interrupted)
          abort <- snapshot(db, reader)
          _ <- IO(assertEquals(abort, stable))
          afterAbort <- reopen
          _ <- fault.arm(Step.Verify, true)
          _ <- refused(afterAbort.verifyAt(r, witness), Refusal.Interrupted)
          seen <- reopen
          standing <- seen.standing()
          verified = standing match {
            case TargetStanding.Verified(v) => v
            case _ => fail("lost verify reply did not commit Verified")
          }
          replay <- seen.verifyAt(r, witness)
          _ <- IO { assertEquals(replay, verified); assertEquals(verified.readHead, witness.readHead); assertEquals(verified.verifiedHead.generation, stable.head + 1L) }
          retirement <- source.retire(r, verified)
          complete <- seen.complete(verified, retirement, None)
          _ <- IO(assertEquals(complete.retirement, retirement))
        } yield ()
      }.unsafeRunSync()
    }
  }

  private def fence(db: TestDatabase, read: ponygirls.mongodb.MongoStore): IO[Unit] = for {
    before <- snapshot(db, read)
    _ <- IO.blocking {
      val c = config
      val profiles = IndexProfileCatalog.current(c)
      val normal = new MongoStorage(db.store(), c, profiles, Limits.production, UnitSeam.none)
      assertEquals(intercept[DomainError](normal.start(ArchiveDeclaration.of(c, profiles), _ => ())).code, "transfer-reserved")
      assertEquals(intercept[DomainError](normal.writing(_.in(Users.collection.name).insert(Doc("_id" -> Doc.text("not imported"))))).code, "transfer-reserved")
      // An empty retirement queue never enters a writing unit. Present one real pending task
      // through the owned native fixture without moving the head; remove it before resuming the importer.
      val entry = Leftover.Rebuilt(F.id(801), F.id(802))
      val pending = Leftovers.document(entry)
      Using.resource(MongoClients.create(db.server.uri)) { c =>
        val queue = c.getDatabase(db.name).getCollection(Leftovers.collection.name, classOf[BsonDocument])
        queue.insertOne(pending)
        try {
          assertEquals(intercept[DomainError](normal.maintenance.retire.unsafeRunSync()).code, "transfer-reserved")
          assertEquals(db.rows(Leftovers.collection.name), Vector(pending))
        } finally queue.deleteOne(Filters.eq("_id", entry.key))
      }
    }
    after <- snapshot(db, read)
    _ <- IO(assertEquals(after, before))
  } yield ()
}
