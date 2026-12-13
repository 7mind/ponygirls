package chronicle.storage.mongodb

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import chronicle.storage.transfer.*
import java.nio.file.{Files, Path}
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import ponygirls.mongodb.ServerSuite
import MongoTransferProtocolTest.{defaultSeed, open, prepare, Single}

final class MongoTransferTerminalTest extends ServerSuite {
  private def expect(io: IO[?], code: Refusal): IO[Unit] = io.attempt.map {
    case Left(error: TransferFailure) => assertEquals(error.code, code)
    case Left(error) => throw error
    case Right(_) => fail(s"expected $code")
  }
  private def load = Files.readString(Path.of("/proc/loadavg")).takeWhile(_ != ' ')
  private def timed[A](name: String)(body: => A): A = {
    val before = load; val started = System.nanoTime()
    try body finally println(f"terminal MongoDB case '$name' completed in ${(System.nanoTime() - started) / 1e9}%.1f s, load $before -> $load")
  }
  private def losing(at: MongoTransfer.Step): MongoTransfer.Seam = new MongoTransfer.Seam {
    private val once = new AtomicBoolean(false)
    override def after(step: MongoTransfer.Step): Unit =
      if (step == at && once.compareAndSet(false, true)) throw TransferFailure(Refusal.Interrupted)
  }

  database.test("MongoDB reopens the winning cancellation after losing Disable; a stale copy cannot commit") { db =>
    timed("lost Disable") {
      Fixtures.memory(defaultSeed, Fixtures.Options()).use { pair =>
        open(db, seam = losing(MongoTransfer.Step.Disable)).use { importer => for {
          absent <- importer.negativeDecision(FreezeId(defaultSeed.header.freeze))
          _ <- IO(assertEquals(absent, None))
          prepared <- prepare(pair.source, importer, defaultSeed)
          (r, manifest) = prepared
          admission <- pair.source.exporting(Single)(importer.preflight(r, manifest, _))
          _ <- importer.reserve(admission)
          progress <- importer.journal(r)
          kind = progress.phase.asInstanceOf[Phase.Copy].kind
          page <- pair.source.exporting(Single)(_.page(kind, None))
          stale = ImportUnit.prepare(r, progress, page, Single)
          c <- pair.source.beginCancel(r.id)
          _ <- expect(importer.disable(c), Refusal.Interrupted)
        } yield (c, stale) }.flatMap { (c, stale) => open(db).use { importer => for {
          // A new process: neither the lost reply nor the first handle's memory exists.
          evidence <- importer.negativeDecision(c.frozen.request.id)
          standing <- importer.standing(Some(c.frozen.request.id))
          _ <- IO(standing match {
            case TargetStanding.Disabled(d) => assertEquals(evidence, Some(NegativeDecision(c, d)))
            case _ => fail("the negative did not commit")
          })
          head <- IO.blocking(db.store().read(_.head))
          // After the decision a stale runner's next committing step is refused by type and changes nothing.
          _ <- expect(importer.commit(stale), Refusal.Disabled)
          _ <- expect(importer.disable(c.copy(transition = UUID.randomUUID())), Refusal.WrongReservation)
          _ <- IO.blocking(assertEquals(db.store().read(_.head), head))
          other <- importer.negativeDecision(FreezeId(UUID.randomUUID()))
          again <- importer.negativeDecision(c.frozen.request.id)
          _ <- IO { assertEquals(other, None); assertEquals(again, evidence) }
        } yield () }}
      }.unsafeRunSync()
    }
  }

  database.test("MongoDB recovers the exact Complete after a lost reply; a serving write and a stale step change nothing") { db =>
    timed("lost Complete") {
      Fixtures.memory(defaultSeed, Fixtures.Options()).use { pair =>
        def runner(target: MongoTransfer, request: FreezeRequest) = new StoreMigration(pair.source, target, None,
          defaultSeed.header.archive, request, Single, IO.pure(false), _ => IO.unit)
        open(db, seam = losing(MongoTransfer.Step.Complete)).use { importer => for {
          id <- importer.targetId
          asked = FreezeRequest(FreezeId(defaultSeed.header.freeze), id, defaultSeed.header.placement)
          lost <- runner(importer, asked).run.attempt
          _ <- IO(lost match {
            case Left(error: TransferFailure) => assertEquals(error.code, Refusal.Interrupted)
            case other => fail(s"expected the lost reply, got $other")
          })
        } yield asked }.flatMap { asked => open(db).use { reopened => for {
          done <- runner(reopened, asked).run
          c = done match { case StoreMigration.Result.Finished(c) => c; case other => fail(s"expected Finished, got $other") }
          standing <- reopened.standing(Some(asked.id))
          _ <- IO(assertEquals(standing, TargetStanding.Complete(c): TargetStanding))
          // A serving write moves the head: the decision is the original event, not today's head.
          _ <- IO.blocking(db.store().write(_.in("after_completion").insert(ponygirls.mongodb.Doc("_id" -> ponygirls.mongodb.Doc.text("serving")))))
          later <- runner(reopened, asked).run
          _ <- IO(assertEquals(later, StoreMigration.Result.Finished(c): StoreMigration.Result))
          // After the terminal decision a stale runner's next committing step is refused by type.
          _ <- expect(reopened.disable(Cancelling(c.retirement.reservation.frozen, UUID.randomUUID())), Refusal.WrongReservation)
          none <- reopened.negativeDecision(asked.id)
          _ <- IO(assertEquals(none, None))
        } yield () }}
      }.unsafeRunSync()
    }
  }
}
