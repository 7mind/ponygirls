package manure

import cats.effect.{IO,Resource}
import io.circe.Json
import java.nio.file.Files

/** Default payload placement over the same metadata store as the in-memory payload leg. */
final class FilesystemPayloadHttpSuite extends PayloadHttpContract(new PayloadHttpContract.Leg:
  import PayloadHttpContract.*
  def resource: Resource[IO,Running] = configuration.flatMap { (work,base,token) =>
    Resource.eval(IO.blocking {
      val directory = Files.createDirectory(work.resolve("payloads"))
      val json = memoryConfig(base).mapObject(_.add("data_dir",Json.fromString(directory.toString))
        .add("native_mode",Json.fromString("shared")).add("posix_library",Json.fromString(sys.env("MANURE_POSIX_LIBRARY"))))
      Config.load(Files.writeString(work.resolve("manure.json"),json.noSpaces))
    }).flatMap(config => Main.resources(config).map(Running(_,token)))
  })
