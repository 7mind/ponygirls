package ponygirls.testkit

import cats.effect.{IO, Resource}
import cats.effect.unsafe.IORuntime
import distage.{DIKey, Lifecycle, ModuleDef}
import distage.config.AppConfig
import distage.plugins.PluginConfig
import io.github.classgraph.ClassInfo
import izumi.distage.testkit.model.TestConfig
import izumi.distage.testkit.scalatest.{AssertIO2, Spec2}
import org.scalactic.source.Position
import org.scalatest.distage.DistageScalatestTestSuiteRunner
import zio.{Task, ZIO}

/** A testkit fork is for exactly one suite. The classpath also contains unselected suites and other database lanes. */
trait SelectedSuite { self: DistageScalatestTestSuiteRunner[Task] =>
  final override def _sbtIsClassDefinedInCurrentTestModule(loader: ClassLoader): ClassInfo => Boolean =
    info => info.getName == getClass.getName
}

/** The fixture's Cats libraries keep one runtime for the suite. Interrupting a test awaits their finalizers. */
final class CatsFixture(runtime: IORuntime) {
  def run[A](effect: => IO[A]): Task[A] = ZIO.uninterruptibleMask { restore =>
    ZIO.attempt(IO.defer(effect).unsafeToFutureCancelable()(using runtime)).flatMap { (result, cancel) =>
      restore(ZIO.fromFuture(_ => result)).onInterrupt(ZIO.fromFuture(_ => cancel()).orDie)
    }
  }

  def managed[A](resource: Resource[IO, A]): Lifecycle[Task, A] =
    Lifecycle.makePair(run(resource.allocated).map((value, release) => (value, run(release))))
}

abstract class BackendSpec extends Spec2[zio.IO] with AssertIO2[zio.IO] with SelectedSuite {
  // Keep the contracts' actual-first argument order, clues and source positions.
  protected final def assertEquals[A, B](actual: A, expected: B)(using CanEqual[A, B], Position): Unit = {
    assertResult(expected)(actual)
    ()
  }
  protected final def assertEquals[A, B](actual: A, expected: B, clue: => Any)(using CanEqual[A, B], Position): Unit = {
    withClue(clue)(assertResult(expected)(actual))
    ()
  }

  override protected def config: TestConfig = super.config.copy(
    pluginConfig = PluginConfig.empty,
    configOverrides = Some(AppConfig.empty),
    parallelTests = TestConfig.Parallelism.Sequential,
    memoizationRoots = Set(DIKey[CatsFixture]),
    moduleOverrides = super.config.moduleOverrides ++ new ModuleDef {
      make[IORuntime].fromResource(() => Lifecycle.make[Task, IORuntime](ZIO.attempt(IORuntime.builder().build()))(rt => ZIO.attempt(rt.shutdown())))
      make[CatsFixture]
    }
  )
}
