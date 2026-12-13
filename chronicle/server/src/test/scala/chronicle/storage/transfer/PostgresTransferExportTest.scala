package chronicle.storage.transfer

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import PostgresTransferFenceFixture.*

final class PostgresTransferExportTest extends munit.FunSuite {
  private def run[A](io: IO[A]): A = io.unsafeRunSync()

  test("a caller cannot retire a real Frozen archive with a self-consistent Verified for an invented root") {
    owned { f =>
      f.db.initialize()
      val source = current(f.db)
      val frozen = run(source.freeze(request()))
      val wrong = Reservation(frozen,digest("not the sealed archive"))
      assertEquals(intercept[TransferFailure](run(source.retire(wrong,proof(wrong)))).code,Refusal.WrongReservation)
      assertEquals(run(source.standing),SourceStanding.Frozen(frozen))
    }
  }
}
