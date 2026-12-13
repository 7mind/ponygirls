package chronicle.storage.transfer

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import chronicle.{Fixtures as _, *}
import chronicle.storage.files.DiskByteFixture
import java.nio.file.{Files, Path}
import scala.jdk.CollectionConverters.*
import scala.util.Using
import Manifest.*
import PostgresTransferFenceFixture.*

final class PostgresTransferTerminalTest extends munit.FunSuite {
  private def run[A](io: IO[A]): A = io.unsafeRunSync()
  private def source(f: PostgresTransferFenceFixture.Fixture, fence: PostgresTransferFence, base: Path): StoreRetirement =
    new PostgresTransferExport(fence,base,f.db.profiles,f.config.indexingPolicy.defaultEnabled,Bounds.Production,Bounds.Production,None)

  test("Active PostgreSQL with a plausible committed negative but no closed cancellation refuses both commands") {
    owned { f => DiskByteFixture.fresh { base =>
      f.db.initialize()
      val sourcePort = source(f,current(f.db),base)
      val active = run(sourcePort.standing).asInstanceOf[SourceStanding.Active]
      val data = Fixtures.Seed(Fixtures.header(Placement.Store).copy(archive=active.archive),Vector.empty,Map.empty)
      run(Fixtures.memory(data,Fixtures.Options()).use { other =>
        val asked = request().copy(successor=other.targetId)
        for {
          _ <- other.source.freeze(asked)
          cancel <- other.source.beginCancel(asked.id)
          receipt <- other.target.disable(cancel)
          reopened <- other.reopenTarget
          runner = new StoreMigration(sourcePort,reopened,None,active.archive,asked,Bounds.Production,IO.pure(false),_ => IO.unit)
          forward <- runner.run.attempt
          backward <- runner.cancel.attempt
          stillActive <- sourcePort.standing
          stillDisabled <- reopened.standing(Some(asked.id))
          _ <- IO {
            assertEquals(stillActive,active: SourceStanding)
            assertEquals(stillDisabled,TargetStanding.Disabled(receipt): TargetStanding)
            val refusals = Vector(forward,backward).collect { case Left(f: TransferFailure) => f.code }
            assertEquals(refusals,Vector.fill(2)(Refusal.MissingTerminalEvidence))
          }
        } yield ()
      })
    }}
  }

  private def names(base: Path): Set[String] = Using.resource(Files.list(base))(_.iterator().asScala.map(_.getFileName.toString).toSet)

  test("a stalled preparation opener cannot recreate coverage after thaw and cleanup") {
    val before = Files.readString(Path.of("/proc/loadavg")).takeWhile(_ != ' ')
    try owned { f => DiskByteFixture.fresh { base =>
      import java.util.concurrent.{CompletableFuture, CountDownLatch, FutureTask, TimeUnit}
      import PostgresTransferOrderSeam.{CombinedDirectory, Factory}
      f.db.initialize()
      val fence = current(f.db)
      val active = run(fence.standing).asInstanceOf[SourceStanding.Active]
      val data = Fixtures.Seed(Fixtures.header(Placement.Store).copy(archive=active.archive),Vector.empty,Map.empty)
      run(Fixtures.observingSource(data,Fixtures.Options(),fence.standing).use { pair => IO.blocking {
        val asked = request().copy(successor=pair.targetId)
        val frozen = run(fence.freeze(asked))
        val entered = new CompletableFuture[Set[Kind]]()
        val release = new CountDownLatch(1)
        val factory = new Factory {
          def open(path: Path,witness: Frozen,blocks: Set[Kind],orders: Set[Kind]): CombinedDirectory = {
            assert(entered.complete(blocks))
            assert(release.await(5,TimeUnit.SECONDS))
            PostgresTransferOrderDirectory.open(path,witness,blocks,orders)
          }
        }
        val stalled = new FutureTask(() => run(PostgresTransferPreparation.openWith(fence,frozen,base,f.db.profiles,
          f.config.indexingPolicy.defaultEnabled,None,factory).use(_ => IO.unit).attempt))
        val worker = new Thread(stalled,"stalled-transfer-preparation")
        worker.setDaemon(true)
        worker.start()
        try {
          val kinds = entered.get(5,TimeUnit.SECONDS)
          def close(c: Cancelling): Unit = {
            val d = run(pair.target.disable(c))
            assertEquals(run(fence.thaw(c,d,None)),active: SourceStanding)
            Using.resource(PostgresTransferBlockDirectory.open(base,frozen,kinds))(_.cleanup(active,TargetStanding.Disabled(d)))
            assertEquals(names(base),Set("lock"))
          }
          run(fence.beginCancel(asked.id).attempt) match {
            case Right(c) =>
              close(c)
              release.countDown()
              val failure = stalled.get(5,TimeUnit.SECONDS).left.toOption.collect { case e: TransferFailure => e.code }
              assertEquals(failure,Some(Refusal.SourceChanged))
            case Left(e: TransferFailure) if e.code == Refusal.SourceBusy =>
              release.countDown()
              assertEquals(stalled.get(5,TimeUnit.SECONDS),Right(()))
              close(run(fence.beginCancel(asked.id)))
              val late = PostgresTransferPreparation.openWith(fence,frozen,base,f.db.profiles,
                f.config.indexingPolicy.defaultEnabled,None,factory)
              assertEquals(intercept[TransferFailure](run(late.use(_ => IO.unit))).code,Refusal.SourceChanged)
            case Left(e) => throw e
          }
          assertEquals(names(base),Set("lock"))
        } finally {
          release.countDown()
          stalled.get(5,TimeUnit.SECONDS)
          ()
        }
      }})
    }} finally println(s"terminal PG opener case load $before -> ${Files.readString(Path.of("/proc/loadavg")).takeWhile(_ != ' ')}")
  }
}
