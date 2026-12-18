package manure

import cats.effect.{IO,Resource}
import cats.effect.unsafe.IORuntime
import distage.{ModuleDef,Tag}
import izumi.distage.testkit.model.TestConfig
import manure.storage.memory.{MemoryArtifactsFixture,MemoryChoices}
import manure.storage.mongodb.MongoLeg
import ponygirls.storage.{Files,Store}
import ponygirls.testkit.{BackendSpec,CatsFixture}
import scala.concurrent.duration.*

/** A case may compare several fresh stores. Each acquisition, use and release stays inside its deadline and guard. */
private[manure] trait StoreFixtures[Setup <: ArtifactsFixture]:
  def resource: Resource[IO,Setup]
  def chooseMemory: Option[MemoryChoices => Resource[IO,Setup]]

private[manure] final class FilesystemFixtures(leg: StoreLeg) extends StoreFixtures[BackendFixture]:
  def resource: Resource[IO,BackendFixture] = leg.resource
  def chooseMemory: Option[MemoryChoices => Resource[IO,BackendFixture]] = Option.when(leg.memory)(BackendFixture.memory)

private[manure] abstract class ManureSpec extends BackendSpec:
  protected def store: Store.AxisChoiceDef
  protected def files: Files.AxisChoiceDef

  override protected def config: TestConfig =
    val base = super.config
    base.copy(activation = base.activation ++ Store.activation(store) ++ Files.activation(files),
      moduleOverrides = base.moduleOverrides ++ new ModuleDef {
        make[StoreLeg].tagged(Store.Memory).from(() => MemoryLeg)
        make[StoreLeg].tagged(Store.Postgres).from(() => PostgresLeg)
        make[StoreLeg].tagged(Store.Mongo).from(() => MongoLeg)
        make[StoreLeg].tagged(Store.ClickHouse).from(() => ClickHouseLeg)
        make[StoreFixtures[BackendFixture]].tagged(Files.Filesystem).from[FilesystemFixtures]
        make[StoreFixtures[ArtifactsFixture]].tagged(Store.Memory,Files.InStore).fromValue(MemoryArtifactsFixture)
      })

  protected def guarded(operation: IO[Unit])(using IORuntime): IO[Unit] = operation

  private val caseTimeout = 30.seconds
  protected final def withInput[A: Tag](name: String)(body: A => IO[Unit]): Unit = name in {
    (input: A,runner: CatsFixture,runtime: IORuntime) =>
      runner.run(guarded(IO.defer(body(input)).timeout(caseTimeout))(using runtime))
  }

  protected final def withoutStore(name: String)(body: => Unit): Unit = name in {
    (runner: CatsFixture) => runner.run(IO(body).timeout(caseTimeout))
  }

private[manure] abstract class FixtureContract[Setup <: ArtifactsFixture: Tag](
  protected val store: Store.AxisChoiceDef,protected val files: Files.AxisChoiceDef) extends ManureSpec:
  protected final def withFixtures(name: String)(body: StoreFixtures[Setup] => IO[Unit]): Unit =
    withInput[StoreFixtures[Setup]](name)(body)

  protected final def check(name: String)(body: Setup => IO[Unit]): Unit =
    withFixtures(name)(_.resource.use(body))

  protected final def memoryCase(name: String,choices: MemoryChoices)(body: Setup => IO[Unit]): Unit =
    if store == Store.Memory then withFixtures(name) { fixtures =>
      val memory = fixtures.chooseMemory.getOrElse(throw new IllegalStateException("missing memory fixture"))
      memory(choices).use(body)
    }
