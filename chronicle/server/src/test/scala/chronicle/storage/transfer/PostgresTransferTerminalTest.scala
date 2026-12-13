package chronicle.storage.transfer

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import chronicle.{Fixtures as _, *}
import chronicle.storage.files.DiskByteFixture
import java.nio.file.Path
import Manifest.*
import PostgresTransferFenceFixture.*

final class PostgresTransferTerminalTest extends munit.FunSuite {
  private def run[A](io: IO[A]): A = io.unsafeRunSync()
  private def source(f: Fixture, fence: PostgresTransferFence, base: Path): StoreRetirement =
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
}
