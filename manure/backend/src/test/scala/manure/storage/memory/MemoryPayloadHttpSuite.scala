package manure.storage.memory

import cats.effect.{IO,Resource}
import io.circe.Json
import java.nio.file.Files
import manure.{Config,Main,PayloadHttpContract}
import scala.util.Using

final class MemoryPayloadHttpSuite extends PayloadHttpContract(new PayloadHttpContract.Leg:
  import PayloadHttpContract.*
  def resource: Resource[IO,Running] = configuration.flatMap { (work,base,token) =>
    val config = Resource.eval(IO.blocking {
      val json = memoryConfig(base).mapObject(_.add("files",Json.fromString("store")))
      Config.load(Files.writeString(work.resolve("manure.json"),json.noSpaces))
    })
    def onlyFiles: IO[Unit] = IO.blocking {
      Using.resource(Files.list(work)) { entries =>
        assert(entries.allMatch(path => Files.isRegularFile(path)),"store-backed payloads created a directory")
      }
    }
    Resource.onFinalize(onlyFiles).flatMap(_ => config.flatMap(c => Main.resources(c).map(Running(_,token))))
  })
