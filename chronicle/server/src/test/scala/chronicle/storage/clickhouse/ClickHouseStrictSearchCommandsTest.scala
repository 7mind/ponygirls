package chronicle.storage.clickhouse

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.plugins.{StoreLaunch, StoreModules}
import ponygirls.runtime.StartFailure.unstage

/** The strict commands of the selected ClickHouse launcher. This first version records the launcher as it is before
  * the commands exist: the ordinary verifier runs, and `search-fill` and `search-verify-held` are answered by their
  * stage with the code `unavailable`. */
final class ClickHouseStrictSearchCommandsTest extends ClickHouseAdmissionLoad {
  import ClickHouseSelectedFixture.*
  override val munitTimeout = ClickHouseAdapter.LegBound

  private def command(path: String, name: String, arguments: List[String]): IO[Boolean] =
    DarkStoreProcess.command(path, StoreModules.production, StoreLaunch.Command(name, arguments), EmbeddingIdentity.Watch.production,
      line => println(s"baseline $name $arguments printed: $line"))

  test("baseline: search-verify runs; search-fill, a pace and search-verify-held are answered `unavailable` by their stage") {
    ClickHouseFixture { fixture =>
      val config = settings(Fixtures.config())
      prepare(config, fixture.db.endpoint)
      file(config, fixture.db.endpoint, None) { path =>
        serve(path).use(_ => IO.unit).unsafeRunSync()
        assert(command(path, "search-verify", List("pieces")).unsafeRunSync())
        for ((name, arguments) <- List("search-fill" -> Nil, "search-fill" -> List("5"), "search-fill" -> List("x"), "search-verify-held" -> Nil,
            "search-verify-held" -> List("pieces"))) {
          val answer = command(path, name, arguments).attempt.unsafeRunSync()
          println(s"baseline $name $arguments answers $answer")
          answer match {
            case Left(error) =>
              val (where, _, cause) = unstage(error)
              assertEquals(where, name)
              cause match {
                case refusal: DomainError => assertEquals(refusal.code, "unavailable")
                case other => fail(s"expected a typed refusal, got $other")
              }
            case Right(done) => fail(s"$name $arguments answered $done")
          }
        }
      }
    }
  }
}
