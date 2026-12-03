package manure

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import io.circe.Json
import java.nio.file.Files

/** The root binding policy through start-up, on either store: `Main.resources` on PostgreSQL, the same root claims and
  * `Main.startup` over one `MemoryStore` in memory. A binding that another node or an administrator left is arranged
  * by the fixture; what the store holds afterwards is read through the port's observation.
  */
abstract class RootBindingPolicyContract(leg: StoreLeg) extends munit.FunSuite:
  private def postgres: Boolean = !leg.memory
  private def configured(base: Config,mode: String): Config =
    val path=base.dataDir.getParent.resolve("config.json")
    val json=CurrentWire.parse(Files.readString(path))
    Files.writeString(path,json.mapObject(_.add("root_binding",Json.obj("mode" -> Json.fromString(mode)))).noSpaces)
    Config.load(path).copy(database=base.database)
  private def binding(deployment: Deployment): IO[Vector[Byte]] = deployment.store.observe.map(_.binding.get.bytes.toVector)
  private def refuses(deployment: Deployment,config: Config,code: String): IO[Unit] = deployment.start(config).use(_ => IO.unit).attempt.map { result =>
    assertEquals(result.left.toOption.collect {case error: DomainError => error.code},Some(code))
  }
  private def run(body: Deployment => IO[Unit]): Unit = BackendFixture.deployment(postgres).use(body).unsafeRunSync()

  test("inode-anchored accepts device drift without rebinding and strict still refuses") {
    run { deployment => val base=deployment.config; for
      _ <- deployment.start(base).use { services =>
        val identity=new Auth(base.users).authenticate(deployment.ownerToken).get
        services.artifacts.init(identity,InitUpload("preserved",ArtifactKind.Directory,Visibility.Internal,Vector.empty,None,Vector.empty,None,None)).void
      }
      original <- binding(deployment)
      prior=RootBinding.decode(original.toArray).asInstanceOf[PhysicalRootBinding]
      drift=prior.copy(device=prior.device ^ 16L)
      _ <- deployment.store.rebind(drift.bytes)
      config <- IO.blocking(configured(base,"inode-anchored"))
      _ <- deployment.start(config).use { services => services.metadata.transaction { tx =>
        assertEquals(tx.artifacts(None,2).size,1)
      }}
      after <- binding(deployment)
      _ <- IO(assertEquals(after,drift.bytes.toVector))
      _ <- refuses(deployment,base,"migration-required")
    yield () }
  }

  test("inode-anchored refuses inode drift before ownership mutation") {
    run { deployment => val base=deployment.config; for
      _ <- deployment.start(base).use(_ => IO.unit)
      original <- binding(deployment)
      prior=RootBinding.decode(original.toArray).asInstanceOf[PhysicalRootBinding]
      changed=prior.copy(inode=prior.inode ^ 16L)
      _ <- deployment.store.rebind(changed.bytes)
      config <- IO.blocking(configured(base,"inode-anchored"))
      _ <- refuses(deployment,config,"migration-required")
      after <- binding(deployment)
      _ <- IO(assertEquals(after,changed.bytes.toVector))
    yield () }
  }

  test("unsafe-off never creates a persistent binding and strict can subsequently adopt an empty root") {
    run { deployment => val base=deployment.config; for
      config <- IO.blocking(configured(base,"unsafe-off"))
      _ <- deployment.start(config).use(_ => IO.unit)
      _ <- deployment.start(config).use(_ => IO.unit)
      _ <- deployment.store.observe.map(state => assertEquals(state.binding,None))
      _ <- deployment.start(base).use(_ => IO.unit)
      _ <- binding(deployment)
    yield () }
  }

  test("unsafe-off ignores an existing physical binding without modifying it") {
    run { deployment => val base=deployment.config; for
      _ <- deployment.start(base).use(_ => IO.unit)
      original <- binding(deployment)
      replacement <- IO.blocking(Files.createDirectory(base.dataDir.resolveSibling("replacement")))
      config <- IO.blocking(configured(base,"unsafe-off").copy(dataDir=replacement))
      _ <- deployment.start(config).use(_ => IO.unit)
      after <- binding(deployment)
      _ <- IO(assertEquals(after,original))
      _ <- refuses(deployment,base.copy(dataDir=replacement),"migration-required")
    yield () }
  }

  Vector("inode-anchored","unsafe-off").foreach { mode =>
    test(mode+" preserves empty-catalogue refusal without sweeping payload") {
      run { deployment => val base=deployment.config; for
        _ <- if mode == "unsafe-off" then deployment.start(base).use(_ => IO.unit) else IO.unit
        _ <- IO.blocking {
          Files.createDirectories(base.dataDir.resolve("staging/unknown"))
          Files.writeString(base.dataDir.resolve("staging/unknown/file"),"preserve")
        }
        config <- IO.blocking(configured(base,mode))
        _ <- refuses(deployment,config,"migration-required")
        _ <- IO.blocking(assertEquals(Files.readString(base.dataDir.resolve("staging/unknown/file")),"preserve"))
      yield () }
    }
    test(mode+" refuses imported state even when control configuration was removed") {
      run { deployment => val base=deployment.config; for
        config <- IO.blocking(configured(base,mode))
        result <- RootDirectories.resource(config,true).use { roots =>
          val state=RootOwnershipState(Some(ImportedDestination("1"*32,"/removed","2"*64,true)),None,true,None)
          RootOwnership.verify(config,roots,state,None).attempt
        }
        _ <- IO(assertEquals(result.left.toOption.collect {case error: DomainError => error.code},Some("root-binding-policy")))
      yield () }
    }
    test(mode+" preserves marker and pending-preparation refusals") {
      run { deployment => val base=deployment.config; for
        config <- IO.blocking(configured(base,mode))
        _ <- IO.blocking(Files.write(base.dataDir.resolve(RootMarker.Name.toString),Array.fill[Byte](RootMarker.Bytes)(1)))
        _ <- refuses(deployment,config,"migration-pending")
        _ <- IO.blocking {
          Files.delete(base.dataDir.resolve(RootMarker.Name.toString))
          Files.writeString(base.dataDir.resolve(RootOwnership.TemporaryPrefix.toString+"foreign"),"preserve")
        }
        _ <- refuses(deployment,config,"migration-pending")
        _ <- IO.blocking(assertEquals(Files.readString(base.dataDir.resolve(RootOwnership.TemporaryPrefix.toString+"foreign")),"preserve"))
      yield () }
    }
    test(mode+" refuses portable binding state rather than downgrading it") {
      run { deployment => val base=deployment.config; for
        _ <- deployment.start(base).use(_ => IO.unit)
        portable=PortableRootBinding("1"*64,1L,"2"*64)
        _ <- deployment.store.rebind(portable.bytes)
        config <- IO.blocking(configured(base,mode))
        _ <- refuses(deployment,config,"root-binding-policy")
        after <- binding(deployment)
        _ <- IO(assertEquals(after,portable.bytes.toVector))
      yield () }
    }
  }

final class RootBindingPolicyMemorySuite extends RootBindingPolicyContract(MemoryLeg)
final class RootBindingPolicyPostgresSuite extends RootBindingPolicyContract(PostgresLeg)
