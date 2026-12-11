package manure

import cats.effect.{IO,Resource}
import java.nio.file.Path
import manure.storage.{ConfinedDirectory,PosixNative}

final class FilesystemPayloadsSuite extends PayloadsContract(FilesystemPayloadsLeg)

private object FilesystemPayloadsLeg extends PayloadsContract.Filesystem:
  def directory: Resource[IO,Path] = BackendFixture.temporary
  def at(path: Path): Resource[IO,Payloads] =
    Resource.make(IO.blocking(ConfinedDirectory.open(path,PosixNative.shared(sys.env("MANURE_POSIX_LIBRARY")))))(root =>
      IO.blocking(root.close())).map(root => new FilesystemPayloads(root,PayloadsContract.limits))
