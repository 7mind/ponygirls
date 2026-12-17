package ponygirls.dev

import io.github.classgraph.ClassInfo
import izumi.distage.testkit.scalatest.SpecWiring

final class WiringTest extends SpecWiring(Launcher) {
  // sbt forks each developer suite. Never register suites that this fork was not asked to run.
  override def _sbtIsClassDefinedInCurrentTestModule(loader: ClassLoader): ClassInfo => Boolean =
    info => info.getName == getClass.getName
}
