package manure

import cats.effect.{IO,Resource}
import distage.{Activation,ModuleDef}
import distage.StandardAxis.World
import izumi.distage.testkit.model.TestConfig
import java.nio.file.{Files,Path}
import ponygirls.runtime.CatsIOInjector
import ponygirls.testkit.{BackendSpec,CatsFixture}
import scala.concurrent.duration.*

private object VolumeFixture extends ModuleDef:
  final class Mounted(val backend: BackendFixture,val authority: RootVolumeAuthority)

  make[Resource[IO,Mounted]].tagged(World.Real).from { () =>
    RootAuthorityFixture.resource.flatMap(f => f.authority.map(new Mounted(f.backend,_)))
  }
  make[Resource[IO,Mounted]].tagged(World.Mock).from { () =>
    BackendFixture.resource(false).flatMap { backend =>
      val inputs = new ModuleDef {
        make[DevelopmentRootAuthority.Mount].fromValue(DevelopmentRootAuthority.Mount(backend.rootPath,witness(backend.rootPath)))
      }
      CatsIOInjector().produceGet[RootVolumeAuthority](DevelopmentRootAuthority ++ inputs,Activation(World -> World.Mock))
        .toCats[IO].map(new Mounted(backend,_))
    }
  }

  def witness(path: Path): RootVolumeWitness = RootVolumeWitness(RootVolume("storage.example.test","computedisk-original"),
    RootAuthorityFixture.PodUid,RootAuthorityFixture.PvcUid,RootAuthorityFixture.PvUid,path)

abstract class VolumeAuthorityContract(world: World.AxisChoiceDef) extends BackendSpec:
  override protected def config: TestConfig =
    val base = super.config
    base.copy(activation = base.activation ++ Activation(World -> world),moduleOverrides = base.moduleOverrides ++ VolumeFixture)

  "the root authority rejects substitution behind an open descriptor and accepts the original after restoration" in {
    (mounted: Resource[IO,VolumeFixture.Mounted],fixture: CatsFixture) => fixture.run(mounted.use { f => IO.blocking {
      val directory = f.backend.root
      val path = f.backend.rootPath
      val expected = VolumeFixture.witness(path)
      assertEquals(f.authority.observe(directory),expected)
      val parked = Files.createTempDirectory(path.getParent,"parked-").resolve("original")
      Files.move(path,parked)
      try
        Files.createDirectory(path)
        try assertEquals(intercept[DomainError](f.authority.observe(directory)).code,"authority-unavailable")
        finally Files.delete(path)
      finally Files.move(parked,path)
      assertEquals(f.authority.observe(directory),expected)
    }}.timeout(60.seconds))
  }

final class DummyVolumeAuthorityTest extends VolumeAuthorityContract(World.Mock)
final class KubernetesVolumeAuthorityTest extends VolumeAuthorityContract(World.Real)
