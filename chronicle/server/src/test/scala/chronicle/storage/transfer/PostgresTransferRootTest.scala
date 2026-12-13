package chronicle.storage.transfer

import cats.effect.{IO, Resource}
import cats.effect.unsafe.implicits.global
import chronicle.{Fixtures as _, *}
import chronicle.storage.files.*
import java.nio.file.Files

final class PostgresTransferRootTest extends munit.FunSuite {
  import PostgresTransferFenceFixture.*

  private def run[A](io: IO[A]): A = io.unsafeRunSync()
  private def authority(io: IO[?]): Unit = assertEquals(intercept[TransferFailure](run(io)).code,Refusal.RootAuthority)

  private def installed(body: (PostgresTransferFenceFixture.Fixture, DiskByteFixture.Root, RootBinding, PostgresTransferFence) => Unit): Unit = owned { f =>
    f.db.initialize()
    val archive = run(current(f.db).standing).asInstanceOf[SourceStanding.Active].archive
    DiskByteFixture.unbound { root =>
      val b = root.reserve(archive)
      root.adopt(b)
      body(f,root,b,current(f.db,stored.copy(placement=Manifest.Placement.Files(b))))
    }
  }

  // Baseline: the ordinary fixture opener has no database admission. The transfer-specific
  // entrance must make the refusal before its caller can create even a lazy staging lock.
  private def serving(root: DiskByteFixture.Root,b: RootBinding,fence: PostgresTransferFence): Resource[IO,DiskImmutableBytes] =
    Resource.fromAutoCloseable(IO.blocking(root.open(b)))

  test("a frozen source cannot create its first staging lock on the still-unstamped directory") {
    installed { (_,root,b,fence) =>
      val frozen = run(fence.freeze(request(Manifest.Placement.Files(b))))
      val token = WriterToken(OwnerIdentity(uuid(),OwnerScope.Writer,uuid()),WriterGeneration(uuid()),Shard(83))
      authority(serving(root,b,fence).use(disk => IO.blocking(disk.withStaging(token)(()))))
      assert(!Files.exists(root.path.resolve(FileLayout.shardLock(token.shard))))
      assertEquals(run(fence.rootStanding),(SourceStanding.Frozen(frozen),None))
    }
  }
}
