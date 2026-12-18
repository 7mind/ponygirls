package manure

import cats.effect.{IO,Ref,Resource}
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import distage.{Activation,ModuleDef}
import distage.StandardAxis.World
import io.circe.Json
import java.nio.file.{Files,LinkOption,Path}
import ponygirls.runtime.{CatsIOInjector,JdbcDatabase,JdbcFailure}
import scala.jdk.CollectionConverters.*
import scala.util.Using

private final case class RootPayloadFingerprint(path: String,sha256: String)

/** The root-identity migration and the starts around it, on either store and a real payload root: `Main.resources` and
  * the commands over PostgreSQL, the same root claims, `Main.startup` and the same commands over one `MemoryStore`.
  * A binding that another node left, an offline import's record and another client are arranged by the fixture;
  * what the store holds is read through the port's observation.
  */
abstract class RootMigrationContract(leg: StoreLeg) extends munit.FunSuite:
  protected val originalVolume="computedisk-original"
  protected val originalPod="11111111-1111-4111-8111-111111111111"
  private val payload=Exact.utf8("portable\u0000資料 payload")
  protected def provider(handle: String,pod: String): RootAuthorityProvider = new RootAuthorityProvider:
    def resource(path: Path): Resource[IO,RootVolumeAuthority] =
      val witness=RootVolumeWitness(RootVolume("storage.example.test",handle),pod,
        "22222222-2222-4222-8222-222222222222","33333333-3333-4333-8333-333333333333",path.getParent)
      val graph=new ModuleDef {
        include(DevelopmentRootAuthority)
        make[DevelopmentRootAuthority.Mount].fromValue(DevelopmentRootAuthority.Mount(path,witness))
      }
      CatsIOInjector().produceGet[RootVolumeAuthority](graph,Activation(World -> World.Mock)).toCats[IO]
  /** One deployment on the suite's store, with its configuration and its owner's token. */
  protected def run(body: (Deployment,Config,String) => IO[Unit]): Unit =
    leg.deployment.use(deployment => body(deployment,deployment.config,deployment.ownerToken)).unsafeRunSync()
  private def files(config: Config): IO[Vector[RootPayloadFingerprint]] = IO.blocking {
    Using.resource(Files.walk(config.dataDir)) { walk =>
      walk.iterator().asScala.filter(path => Files.isRegularFile(path,LinkOption.NOFOLLOW_LINKS)).flatMap { path =>
        val relative=config.dataDir.relativize(path).toString
        if relative == RootMarker.Name.toString || relative.startsWith(RootOwnership.TemporaryPrefix.toString) then None
        else Some(RootPayloadFingerprint(relative,SecretCodec.sha256(Files.readAllBytes(path))))
      }.toVector.sortBy(_.path)
    }
  }
  private def imported(deployment: Deployment,config: Config,deviceDelta: Long): IO[Config] = for
    target <- IO.blocking {
      val control=Files.createDirectory(config.dataDir.getParent.resolve("destination"))
      Files.move(config.dataDir,control.resolve("data"))
      config.copy(payloadDirectory=Some(control.resolve("data")),migrationReceiptDir=Some(control))
    }
    legacy <- RootDirectories.resource(target,true).use { roots => IO.blocking {
      val control=roots.control.get
      val owner=RootBinding.physical(control)
      val payloadRoot=RootBinding.physical(roots.payload)
      def unsigned(value: Long): Json = Json.fromBigInt(BigInt(java.lang.Long.toUnsignedString(value)))
      val id="1"*32
      val source=SecretCodec.sha256(Exact.utf8("owned imported snapshot"))
      val maximumFixtureBytes=1024L*1024L
      val entries=roots.payload.inventory(target.migrationManifestMaxEntries,68,maximumFixtureBytes).map { entry =>
        if entry.directory then Json.obj("path" -> Json.fromString(entry.pathHex),"kind" -> Json.fromString("dir"))
        else Json.obj("path" -> Json.fromString(entry.pathHex),"kind" -> Json.fromString("file"),"size" -> Json.fromLong(entry.size),"sha256" -> Json.fromString(entry.sha256))
      }
      val manifest=Json.obj("format" -> Json.fromString("manure-payload-1"),"source" -> Json.fromString(source),
        "destination" -> Json.fromString(id),"device" -> unsigned(payloadRoot.device ^ deviceDelta),"inode" -> unsigned(payloadRoot.inode),"entries" -> Json.arr(entries*))
      val manifestBytes=Exact.utf8(manifest.noSpaces)
      Files.write(target.migrationReceiptDir.get.resolve("PAYLOAD.json"),manifestBytes)
      Files.writeString(target.migrationReceiptDir.get.resolve("OWNER.json"),Json.obj("format" -> Json.fromString("manure-offline-1"),
        "id" -> Json.fromString(id),"root" -> Json.fromString(target.migrationReceiptDir.get.toString),
        "device" -> unsigned(owner.device ^ deviceDelta),"inode" -> unsigned(owner.inode)).noSpaces)
      Files.writeString(target.migrationReceiptDir.get.resolve("COMPLETE"),Json.obj("source" -> Json.fromString(source),
        "destination" -> Json.fromString(id),"payloadManifestSha256" -> Json.fromString(SecretCodec.sha256(manifestBytes))).noSpaces)
      payloadRoot.copy(device=payloadRoot.device ^ deviceDelta)
    }}
    _ <- deployment.store.imported(ImportedDestination("1"*32,target.migrationReceiptDir.get.toString,SecretCodec.sha256(Exact.utf8("owned imported snapshot")),true))
    _ <- deployment.store.rebind(legacy.bytes)
  yield target
  protected def initialize(deployment: Deployment,config: Config,token: String): IO[String] = deployment.start(config).use { services =>
    val identity=new Auth(config.users).authenticate(token).get
    val request=InitUpload("portable\u0000馬",ArtifactKind.File,Visibility.Internal,
      Vector(ManifestEntry("資料/file.txt",false,payload.length,SecretCodec.sha256(payload))),None,Vector.empty,None,None)
    for
      upload <- services.artifacts.init(identity,request)
      _ <- services.artifacts.putChunk(identity,upload.artifact.id,"資料/file.txt",0,payload,SecretCodec.sha256(payload))
      ready <- services.artifacts.finish(identity,upload.artifact.id)
    yield ready.id
  }
  protected def fails[A](code: String,work: IO[A]): IO[Unit] = work.attempt.map {
    case Left(error: DomainError) => assertEquals(error.code,code)
    case other => fail("expected "+code+", got "+other.map(_ => "success"))
  }
  protected def prepare(deployment: Deployment,config: Config,authority: RootAuthorityProvider,evidence: String): IO[RootMigrationPlan] =
    RootIdentityMigration.prepare(config,deployment.store.migration(config),authority,evidence)
  protected def applyPlan(deployment: Deployment,config: Config,authority: RootAuthorityProvider,plan: RootMigrationPlan,expected: String,
    steps: RootMigrationCheckpoints): IO[RootMigrationResult] =
    RootIdentityMigration.applyPlan(config,deployment.store.migration(config),authority,plan,expected,steps)
  protected def applyQuiet(deployment: Deployment,config: Config,plan: RootMigrationPlan,authority: RootAuthorityProvider): IO[RootMigrationResult] =
    applyPlan(deployment,config,authority,plan,plan.sha256,RootMigrationCheckpoints.quiet)

  test("authority-enabled startup refuses an unbound root before schema or adoption effects") {
    run { (deployment,config,_) =>
      val authority=provider(originalVolume,originalPod)
      for
        beforeFiles <- files(config)
        _ <- fails("migration-required",deployment.store.start(config,Some(authority)).use(_ => IO.unit))
        after <- deployment.store.observe
        afterFiles <- files(config)
        untouched <- deployment.store.pristine
        _ <- IO {assertEquals(after.binding,None);assertEquals(afterFiles,beforeFiles);assert(untouched)}
      yield ()
    }
  }

  test("authority-enabled startup refuses an unmigrated legacy binding without side effects") {
    run { (deployment,config,token) =>
      val authority=provider(originalVolume,originalPod)
      for
        _ <- initialize(deployment,config,token)
        before <- deployment.store.observe
        beforeFiles <- files(config)
        beforeRows <- deployment.store.contents
        _ <- fails("migration-required",deployment.store.start(config,Some(authority)).use(_ => IO.unit))
        after <- deployment.store.observe
        afterFiles <- files(config)
        afterRows <- deployment.store.contents
        _ <- IO {assertEquals(after,before);assertEquals(afterFiles,beforeFiles);assertEquals(afterRows,beforeRows)}
      yield ()
    }
  }

  test("explicit migration handles a prior-node legacy binding, preserves data and replays") {
    run { (deployment,config,token) =>
      val authority=provider(originalVolume,originalPod)
      for
        id <- initialize(deployment,config,token)
        initial <- deployment.store.observe
        old=initial.binding.collect {case physical: PhysicalRootBinding => physical}.get
        prior=old.copy(device=old.device ^ 16L)
        _ <- deployment.store.rebind(prior.bytes)
        before <- deployment.store.contents
        beforeFiles <- files(config)
        plan <- prepare(deployment,config,authority,"owned fixture: independently retained original volume")
        _ <- IO {
          assertEquals(plan.legacy,prior)
          assertEquals(plan.observed,old)
          assertEquals(RootMigrationPlan.decode(plan.json),plan)
          assertEquals(RootMigrationPlan.decode(plan.json).sha256,plan.sha256)
          assert(!Files.exists(config.dataDir.resolve(RootMarker.Name.toString)))
        }
        unmodified <- deployment.store.observe
        _ <- IO {assertEquals(unmodified.binding,Some(prior));assertEquals(unmodified.migration,None)}
        result <- applyQuiet(deployment,config,plan,authority)
        after <- deployment.store.contents
        afterFiles <- files(config)
        _ <- IO {assert(!result.replayed);assert(!result.contextRefreshed);assertEquals(after,before);assertEquals(afterFiles,beforeFiles)}
        receipt <- deployment.store.observe
        _ <- IO {assertEquals(receipt.binding,Some(plan.portable));assertEquals(receipt.migration.get.status,"applied")}
        replay <- applyQuiet(deployment,config,plan,authority)
        _ <- IO(assert(replay.replayed))
        _ <- fails("authority-required",deployment.start(config).use(_ => IO.unit))
        moved=provider(originalVolume,"44444444-4444-4444-8444-444444444444")
        _ <- deployment.store.start(config,Some(moved)).use { services => for
          identity <- IO.fromOption(new Auth(config.users).authenticate(token))(DomainError("unauthorized"))
          _ <- services.artifacts.info(identity,id)
          _ <- services.artifacts.openContent(id,"資料/file.txt",None,None,Some(identity)).use { (_,file) =>
            IO.blocking(assertEquals(file.read(0,payload.length+1).toVector,payload.toVector))
          }
        yield () }
        _ <- fails("authority-mismatch",deployment.store.start(config,Some(provider("computedisk-clone",originalPod))).use(_ => IO.unit))
      yield ()
    }
  }

  RootMigrationPoint.values.foreach { window =>
    test("owned migration fault/replay window "+window.toString) {
      run { (deployment,config,token) =>
        val authority=provider(originalVolume,originalPod)
        val fault=new RootMigrationCheckpoints:
          def reached(point: RootMigrationPoint): Unit = if point == window then throw DomainError("owned-fault")
        for
          _ <- initialize(deployment,config,token)
          before <- deployment.store.contents
          beforeFiles <- files(config)
          plan <- prepare(deployment,config,authority,"owned crash fixture original volume")
          _ <- fails("owned-fault",applyPlan(deployment,config,authority,plan,plan.sha256,fault))
          interrupted <- deployment.store.observe
          _ <- Vector(RootBindingMode.InodeAnchored,RootBindingMode.UnsafeOff).traverse_ { mode =>
            fails("root-binding-policy",deployment.start(config.copy(rootBinding=mode)).use(_ => IO.unit))
          }
          _ <- if window == RootMigrationPoint.AppliedCommitted then IO(assertEquals(interrupted.binding,Some(plan.portable)))
            else fails("migration-pending",deployment.store.start(config,Some(authority)).use(_ => IO.unit))
          result <- applyQuiet(deployment,config,plan,authority)
          _ <- IO(assertEquals(result.replayed,window == RootMigrationPoint.AppliedCommitted))
          after <- deployment.store.contents
          afterFiles <- files(config)
          _ <- IO {assertEquals(after,before);assertEquals(afterFiles,beforeFiles)}
          _ <- deployment.store.start(config,Some(authority)).use(_ => IO.unit)
        yield ()
      }
    }
  }

  test("an exact pending intent resumes with a fresh pod witness without rewriting its plan") {
    run { (deployment,config,token) =>
      val authority=provider(originalVolume,originalPod)
      val moved=provider(originalVolume,"44444444-4444-4444-8444-444444444444")
      val fault=new RootMigrationCheckpoints:
        def reached(point: RootMigrationPoint): Unit =
          if point == RootMigrationPoint.PendingCommitted then throw DomainError("owned-fault")
      for
        _ <- initialize(deployment,config,token)
        plan <- prepare(deployment,config,authority,"owned pending pod replacement fixture")
        _ <- fails("owned-fault",applyPlan(deployment,config,authority,plan,plan.sha256,fault))
        _ <- fails("migration-plan-stale",applyQuiet(deployment,config,plan,provider("computedisk-clone",originalPod)))
        resumed <- applyQuiet(deployment,config,plan,moved)
        after <- deployment.store.observe
        _ <- IO {assert(!resumed.replayed);assert(resumed.contextRefreshed);assertEquals(after.migration.get.plan,plan)}
        replay <- applyQuiet(deployment,config,plan,moved)
        _ <- IO(assert(replay.replayed))
        _ <- deployment.store.start(config,Some(moved)).use(_ => IO.unit)
      yield ()
    }
  }

  test("owned prior-node pending fixture resumes after device and pod witness changes") {
    run { (deployment,config,token) =>
      val authority=provider(originalVolume,originalPod)
      val previousDeviceDelta=16L
      for
        _ <- initialize(deployment,config,token)
        plan <- prepare(deployment,config,authority,"owned historical device witness simulation")
        previous=plan.observed.copy(device=plan.observed.device ^ previousDeviceDelta)
        historical=plan.copy(legacy=previous,observed=previous,volume=plan.volume.copy(podUid="44444444-4444-4444-8444-444444444444"))
        _ <- deployment.store.rebind(previous.bytes)
        _ <- deployment.store.migration(config).use(_.exclusive(_.begin(historical)))
        result <- applyQuiet(deployment,config,historical,authority)
        after <- deployment.store.observe
        _ <- IO {assert(result.contextRefreshed);assertEquals(after.migration.get.plan,historical);assertEquals(after.binding,Some(historical.portable))}
      yield ()
    }
  }

  test("imported legacy receipt tuples and raw hashes survive device-renumbering migration") {
    run { (deployment,config,token) =>
      val authority=provider(originalVolume,originalPod)
      val previousDeviceDelta=16L
      for
        id <- initialize(deployment,config,token)
        target <- imported(deployment,config,previousDeviceDelta)
        before <- deployment.store.contents
        beforeFiles <- files(target)
        beforeState <- deployment.store.observe
        _ <- fails("migration-required",deployment.start(target).use(_ => IO.unit))
        plan <- prepare(deployment,target,authority,"owned imported prior-device receipt simulation")
        _ <- IO {
          assertEquals(plan.imported.get.payload,plan.legacy)
          assertEquals(plan.imported.get.manifestSha256,SecretCodec.sha256(Files.readAllBytes(target.migrationReceiptDir.get.resolve("PAYLOAD.json"))))
          intercept[DomainError](RootMigrationPlan.writeNew(plan,target.migrationReceiptDir.get.resolve("forbidden-plan.json")))
        }
        _ <- applyQuiet(deployment,target,plan,authority)
        _ <- deployment.store.start(target,Some(authority)).use { services =>
          val identity=new Auth(target.users).authenticate(token).get
          services.artifacts.openContent(id,"資料/file.txt",None,None,Some(identity)).use { (_,file) =>
            IO.blocking(assertEquals(file.read(0,payload.length+1).toVector,payload.toVector))
          }
        }
        after <- deployment.store.contents
        afterFiles <- files(target)
        afterState <- deployment.store.observe
        _ <- IO {assertEquals(after,before);assertEquals(afterFiles,beforeFiles);assertEquals(afterState.destination,beforeState.destination)}
        _ <- IO.blocking {
          val owner=target.migrationReceiptDir.get.resolve("OWNER.json")
          Files.writeString(owner,Files.readString(owner)+" ")
        }
        _ <- fails("migration-required",deployment.store.start(target,Some(authority)).use(_ => IO.unit))
      yield ()
    }
  }

  test("an unbound imported root cannot use portable planning as an adoption bypass") {
    run { (deployment,config,token) =>
      val authority=provider(originalVolume,originalPod)
      for
        _ <- initialize(deployment,config,token)
        target <- imported(deployment,config,0L)
        _ <- deployment.store.unbind
        _ <- fails("migration-required",prepare(deployment,target,authority,"owned unbound import"))
        _ <- IO(assert(!Files.exists(target.dataDir.resolve(RootMarker.Name.toString))))
      yield ()
    }
  }

  test("planning refuses a binding that is not a legacy one and leaves the store and the root as they were") {
    run { (deployment,config,token) =>
      val authority=provider(originalVolume,originalPod)
      for
        _ <- initialize(deployment,config,token)
        _ <- deployment.store.rebind(PortableRootBinding("1"*64,1L,"2"*64).bytes)
        before <- deployment.store.observe
        _ <- fails("migration-not-legacy",prepare(deployment,config,authority,"owned portable fixture"))
        after <- deployment.store.observe
        _ <- IO {assertEquals(after,before);assert(!Files.exists(config.dataDir.resolve(RootMarker.Name.toString)))}
      yield ()
    }
  }

  test("partial marker preparation replays only a matching prefix and the same immutable intent") {
    run { (deployment,config,token) =>
      val authority=provider(originalVolume,originalPod)
      val fault=new RootMigrationCheckpoints:
        def reached(point: RootMigrationPoint): Unit =
          if point == RootMigrationPoint.TemporaryCreated then throw DomainError("owned-fault")
      for
        _ <- initialize(deployment,config,token)
        plan <- prepare(deployment,config,authority,"owned partial marker fixture")
        _ <- fails("owned-fault",applyPlan(deployment,config,authority,plan,plan.sha256,fault))
        _ <- fails("migration-plan-conflict",applyQuiet(deployment,config,plan.copy(continuityEvidence="different intent"),authority))
        temporary=config.dataDir.resolve(RootOwnership.TemporaryPrefix.toString+plan.sha256)
        _ <- IO.blocking(Files.write(temporary,Array((plan.marker.head ^ 1).toByte)))
        _ <- fails("migration-pending",applyQuiet(deployment,config,plan,authority))
        _ <- IO.blocking {
          assertEquals(Files.readAllBytes(temporary).toVector,Vector((plan.marker.head ^ 1).toByte))
          Files.write(temporary,plan.marker.take(11).toArray)
        }
        _ <- applyQuiet(deployment,config,plan,authority)
        _ <- IO(assertEquals(Files.readAllBytes(config.dataDir.resolve(RootMarker.Name.toString)).toVector,plan.marker))
      yield ()
    }
  }

  test("same-volume directory copies and replaced marker bytes do not acquire the binding") {
    run { (deployment,config,token) =>
      val authority=provider(originalVolume,originalPod)
      for
        _ <- initialize(deployment,config,token)
        plan <- prepare(deployment,config,authority,"owned directory-copy fixture")
        _ <- applyQuiet(deployment,config,plan,authority)
        copied <- IO.blocking {
          val target=config.dataDir.resolveSibling("copied-root")
          Using.resource(Files.walk(config.dataDir)) { paths => paths.iterator().asScala.foreach { path =>
            val destination=target.resolve(config.dataDir.relativize(path))
            if Files.isDirectory(path,LinkOption.NOFOLLOW_LINKS) then Files.createDirectory(destination)
            else Files.copy(path,destination)
          }}
          config.copy(payloadDirectory=Some(target))
        }
        _ <- fails("authority-mismatch",deployment.store.start(copied,Some(authority)).use(_ => IO.unit))
        _ <- IO.blocking(Files.write(config.dataDir.resolve(RootMarker.Name.toString),plan.marker.map(byte => (byte ^ 1).toByte).toArray))
        _ <- fails("authority-mismatch",deployment.store.start(config,Some(authority)).use(_ => IO.unit))
      yield ()
    }
  }

  test("wrong approval hash or stale authority witness causes no ownership effects") {
    run { (deployment,config,token) =>
      val authority=provider(originalVolume,originalPod)
      for
        _ <- initialize(deployment,config,token)
        before <- deployment.store.observe
        plan <- prepare(deployment,config,authority,"owned stale plan fixture")
        _ <- fails("migration-plan-invalid",applyPlan(deployment,config,authority,plan,"0"*64,RootMigrationCheckpoints.quiet))
        _ <- fails("migration-plan-stale",applyQuiet(deployment,config,plan,provider("computedisk-other",originalPod)))
        _ <- fails("migration-plan-stale",applyQuiet(deployment,config,plan,provider(originalVolume,"44444444-4444-4444-8444-444444444444")))
        after <- deployment.store.observe
        _ <- IO {assertEquals(after,before);assert(!Files.exists(config.dataDir.resolve(RootMarker.Name.toString)))}
      yield ()
    }
  }

  test("approval precedes the claim and a checked refusal releases the store as errored, not successful") {
    run { (deployment,config,token) =>
      val authority=provider(originalVolume,originalPod)
      for
        _ <- initialize(deployment,config,token)
        plan <- prepare(deployment,config,authority,"owned approval fixture")
        exits <- Ref.of[IO,Vector[Resource.ExitCase]](Vector.empty)
        store=deployment.store.migration(config).onFinalizeCase(exit => exits.update(_ :+ exit))
        _ <- RootDirectories.resource(config,true).use { _ =>
          fails("migration-plan-invalid",RootIdentityMigration.applyPlan(config,store,authority,plan,plan.sha256.drop(1),RootMigrationCheckpoints.quiet))
        }
        result <- RootIdentityModule.migration(config,store,provider("other-volume",originalPod)).toCats[IO].use { service =>
          service.applyPlan(plan,plan.sha256,RootMigrationCheckpoints.quiet)
        }
        releases <- exits.get
        _ <- IO {
          val refused=result.left.toOption.getOrElse(fail("stale plan was accepted"))
          assertEquals(refused,DomainError("migration-plan-stale"))
          assertEquals(releases,Vector(Resource.ExitCase.Errored(refused)))
        }
        _ <- applyQuiet(deployment,config,plan,authority)
      yield ()
    }
  }

  test("a failed or cancelled observation remains outside the refusal channel and releases both claims") {
    run { (deployment,config,token) =>
      val authority=provider(originalVolume,originalPod)
      val fault=new IllegalStateException("owned observation fault")
      def interrupted(action: IO[Unit]): RootAuthorityProvider = new RootAuthorityProvider:
        def resource(path: Path): Resource[IO,RootVolumeAuthority] = authority.resource(path).evalTap(_ => action)
      for
        _ <- initialize(deployment,config,token)
        before <- deployment.store.observe
        plan <- prepare(deployment,config,authority,"owned cancellation fixture")
        exits <- Ref.of[IO,Vector[Resource.ExitCase]](Vector.empty)
        store=deployment.store.migration(config).onFinalizeCase(exit => exits.update(_ :+ exit))
        failed <- RootIdentityModule.migration(config,store,interrupted(IO.raiseError(fault))).toCats[IO].use { service =>
          service.applyPlan(plan,plan.sha256,RootMigrationCheckpoints.quiet)
        }.attempt
        cancelled <- RootIdentityMigration.applyPlan(config,store,interrupted(IO.canceled),plan,plan.sha256,RootMigrationCheckpoints.quiet).start.flatMap(_.join)
        releases <- exits.get
        after <- deployment.store.observe
        _ <- IO {
          assertEquals(failed.left.toOption,Some(fault))
          assert(cancelled.isCanceled)
          assertEquals(releases,Vector(Resource.ExitCase.Errored(fault),Resource.ExitCase.Canceled))
          assertEquals(after,before)
          assert(!Files.exists(config.dataDir.resolve(RootMarker.Name.toString)))
        }
        _ <- applyQuiet(deployment,config,plan,authority)
      yield ()
    }
  }

  test("a marker changed after publication cannot commit the binding; restoring it resumes the same intent") {
    run { (deployment,config,token) =>
      val authority=provider(originalVolume,originalPod)
      val marker=config.dataDir.resolve(RootMarker.Name.toString)
      val replace=new RootMigrationCheckpoints:
        def reached(point: RootMigrationPoint): Unit = if point == RootMigrationPoint.MarkerPublished then
          val bytes=Files.readAllBytes(marker)
          Files.write(marker,bytes.updated(0,(bytes.head ^ 1).toByte))
      for
        _ <- initialize(deployment,config,token)
        plan <- prepare(deployment,config,authority,"owned publication race")
        _ <- fails("migration-pending",applyPlan(deployment,config,authority,plan,plan.sha256,replace))
        pending <- deployment.store.observe
        _ <- IO {
          assertEquals(pending.binding,Some(plan.legacy))
          assertEquals(pending.migration,Some(StoredRootMigration(plan,StoredRootMigration.Pending)))
        }
        _ <- IO.blocking(Files.write(marker,plan.marker.toArray))
        resumed <- applyQuiet(deployment,config,plan,authority)
        after <- deployment.store.observe
        _ <- IO { assert(!resumed.replayed);assertEquals(after.binding,Some(plan.portable)) }
      yield ()
    }
  }

  test("private plan writer is create-new and cannot write through a payload-directory alias") {
    run { (deployment,config,token) =>
      val authority=provider(originalVolume,originalPod)
      for
        _ <- initialize(deployment,config,token)
        plan <- prepare(deployment,config,authority,"owned plan file fixture")
        _ <- IO.blocking {
          val path=config.dataDir.getParent.resolve("reviewed-plan.json")
          RootMigrationPlan.writeNew(plan,path)
          assertEquals(RootMigrationPlan.read(path),plan)
          intercept[java.nio.file.FileAlreadyExistsException](RootMigrationPlan.writeNew(plan,path))
          val alias=config.dataDir.getParent.resolve("payload-alias")
          Files.createSymbolicLink(alias,config.dataDir)
          intercept[DomainError](RootMigrationPlan.writeNew(plan,alias.resolve("forbidden-plan.json")))
          assert(!Files.exists(config.dataDir.resolve("forbidden-plan.json")))
        }
      yield ()
    }
  }

  if leg.offers(LegOffer.ClientSample) then test("the commands refuse while another client of the store is connected and leave the store and the root as they were") {
    run { (deployment,config,token) =>
      val authority=provider(originalVolume,originalPod)
      for
        _ <- initialize(deployment,config,token)
        plan <- prepare(deployment,config,authority,"owned other-client fixture")
        before <- deployment.store.observe
        _ <- deployment.store.client.use { _ =>
          fails("migration-active-clients",prepare(deployment,config,authority,"owned other-client fixture")) *>
            fails("migration-active-clients",applyQuiet(deployment,config,plan,authority))
        }
        after <- deployment.store.observe
        _ <- IO {assertEquals(after,before);assert(!Files.exists(config.dataDir.resolve(RootMarker.Name.toString)))}
      yield ()
    }
  }

  else test("a pending receipt fences an already-started writer and leaves the artifact readable") {
    run { (deployment,config,token) =>
      val authority = provider(originalVolume,originalPod)
      val search = new java.util.concurrent.atomic.AtomicReference(Option.empty[SearchStore])
      def fenced[A](work: IO[A]): IO[Unit] = work.attempt.map { result =>
        assertEquals(result.left.toOption.map(_.getMessage),Some("root-binding-changed"))
      }
      for
        id <- initialize(deployment,config,token)
        plan <- prepare(deployment,config,authority,"owned write-fence fixture")
        _ <- deployment.store.startOver(config,stores => { search.set(Some(stores.search)); stores },_ => IO.unit).use { running =>
          for
            before <- deployment.store.contents
            _ <- deployment.store.migration(config).use(_.exclusive(_.begin(plan)))
            _ <- fenced(running.metadata.transaction(_.delete(id)))
            _ <- fenced(running.metadata.transaction(_.putExternalPassword(id,Some(ExternalPasswordSecret("fenced")))))
            index <- IO(search.get.getOrElse(fail("the start did not install its search port")))
            _ <- fenced(index.transaction(_.keepSnapshot(id,"fence-probe","{}")))
            artifact <- running.metadata.read(_.artifact(id))
            after <- deployment.store.contents
            state <- deployment.store.observe
          yield
            assertEquals(artifact.map(_.state),Some(UploadState.Ready))
            assertEquals(after,before)
            assertEquals(state.migration,Some(StoredRootMigration(plan,StoredRootMigration.Pending)))
        }
      yield ()
    }
  }

  test("a plan is bound to the store it was made for: on a copy of that store it is stale and changes nothing") {
    (leg.deployment,leg.deployment).tupled.use { (deployment,copy) =>
      val authority=provider(originalVolume,originalPod)
      val config=deployment.config
      for
        _ <- initialize(deployment,config,deployment.ownerToken)
        plan <- prepare(deployment,config,authority,"owned other-store fixture")
        // Another store that holds the same binding, as a restored copy of the first would.
        _ <- copy.start(copy.config).use(_ => IO.unit)
        _ <- copy.store.rebind(plan.legacy.bytes)
        elsewhere=config.copy(database=copy.config.database)
        before <- copy.store.observe
        _ <- IO(assertEquals(before.binding,Some(plan.legacy)))
        _ <- fails("migration-plan-stale",applyPlan(copy,elsewhere,authority,plan,plan.sha256,RootMigrationCheckpoints.quiet))
        after <- copy.store.observe
        _ <- IO {assertEquals(after,before);assert(!Files.exists(config.dataDir.resolve(RootMarker.Name.toString)))}
        _ <- applyQuiet(deployment,config,plan,authority)
      yield ()
    }.unsafeRunSync()
  }

  // ---- The store's own failures at the root-identity commands (slice S2-PM, design 2.1). ----

  test("a root-identity command that meets a failure of the store is replayed with the same plan, whatever the class and the unit: every state a unit can have left accepts the plan") {
    run { (deployment,config,token) =>
      val authority=provider(originalVolume,originalPod)
      val faults=new StoreFaults
      val failing=deployment.store.migration(config).map(faults.migration)
      val evidence="owned fixture: a store that fails the commands' units"
      def raises[A](cause: Throwable,work: IO[A]): IO[Unit] = work.attempt.map(result => assertEquals(result.left.toOption,Some(cause)))
      def status: IO[Option[String]] = deployment.store.observe.map(_.migration.map(_.status))
      for
        _ <- initialize(deployment,config,token)
        // Planning is two units that cannot write: refused at either, it leaves nothing and is made again.
        _ <- StoreFaults.classes.traverse_ { cause =>
          faults.fail("snapshot",cause,FaultPoint.Refused,0) *> raises(cause,RootIdentityMigration.prepare(config,failing,authority,evidence)) *>
            faults.fail("read",cause,FaultPoint.Refused,0) *> raises(cause,RootIdentityMigration.prepare(config,failing,authority,evidence))
        }
        plan <- RootIdentityMigration.prepare(config,failing,authority,evidence)
        apply=RootIdentityMigration.applyPlan(config,failing,authority,plan,plan.sha256,RootMigrationCheckpoints.quiet)
        // The unit that begins is refused: nothing of it exists.
        _ <- StoreFaults.classes.traverse_(cause => faults.fail("exclusive",cause,FaultPoint.Refused,0) *> raises(cause,apply))
        unbegun <- status
        _ <- IO { assertEquals(unbegun,None); assert(!Files.exists(config.dataDir.resolve(RootMarker.Name.toString))) }
        // It kept its work behind a lost answer: the receipt is pending, and the same plan resumes it.
        _ <- faults.fail("exclusive",StoreFaults.unknown,FaultPoint.AfterCommit,0) *> raises(StoreFaults.unknown,apply)
        begun <- status
        // The unit that finishes is refused: the receipt stays pending with the marker on the root.
        _ <- StoreFaults.classes.traverse_(cause => faults.fail("exclusive",cause,FaultPoint.Refused,1) *> raises(cause,apply))
        unfinished <- deployment.store.observe
        _ <- IO {
          assertEquals((begun,unfinished.migration.map(_.status)),(Some(StoredRootMigration.Pending),Some(StoredRootMigration.Pending)))
          assertEquals(unfinished.binding,Some(plan.legacy))
          assert(Files.exists(config.dataDir.resolve(RootMarker.Name.toString)))
        }
        // It kept its work behind a lost answer: the plan is applied, and the command made again says so.
        _ <- faults.fail("exclusive",StoreFaults.unknown,FaultPoint.AfterCommit,1) *> raises(StoreFaults.unknown,apply)
        finished <- deployment.store.observe
        replay <- apply
        _ <- IO {
          assertEquals((finished.migration.map(_.status),finished.migration.map(_.plan)),(Some(StoredRootMigration.Applied),Some(plan)))
          assertEquals(finished.binding,Some(plan.portable))
          assert(replay.replayed)
        }
        _ <- deployment.store.start(config,Some(authority)).use(_ => IO.unit)
      yield ()
    }
  }

final class RootMigrationMemorySuite extends RootMigrationContract(MemoryLeg)

/** PostgreSQL only, beyond the contract: the receipt's trigger, which ordinary SQL meets and the port never does. */
final class RootMigrationPostgresSuite extends RootMigrationContract(PostgresLeg):
  private def database[A](config: Config)(body: java.sql.Connection => A): IO[A] =
    JdbcDatabase.resource(config.database).use(_.transaction(body))

  test("disabled receipt immutability guard is rejected rather than repaired") {
    run { (deployment,config,token) =>
      val authority=provider(originalVolume,originalPod)
      for
        _ <- initialize(deployment,config,token)
        plan <- prepare(deployment,config,authority,"owned schema-tamper fixture")
        _ <- applyQuiet(deployment,config,plan,authority)
        _ <- database(config)(c => Jdbc.exec(c,"ALTER TABLE manure.root_identity_migrations DISABLE TRIGGER manure_root_identity_immutable"))
        _ <- fails("migration-receipt-invalid",deployment.store.start(config,Some(authority)).use(_ => IO.unit))
      yield ()
    }
  }

  test("applied receipt is immutable to ordinary SQL update and delete") {
    run { (deployment,config,token) =>
      val authority=provider(originalVolume,originalPod)
      for
        _ <- initialize(deployment,config,token)
        plan <- prepare(deployment,config,authority,"owned immutable receipt fixture")
        _ <- applyQuiet(deployment,config,plan,authority)
        changed <- database(config)(c => Jdbc.exec(c,"UPDATE manure.root_identity_migrations SET status='pending'")).attempt
        removed <- database(config)(c => Jdbc.exec(c,"DELETE FROM manure.root_identity_migrations")).attempt
        _ <- IO {
          assertEquals(changed.left.toOption.collect {case e: JdbcFailure => e.sqlState},Some(Some("23514")))
          assertEquals(removed.left.toOption.collect {case e: JdbcFailure => e.sqlState},Some(Some("23514")))
        }
        replay <- applyQuiet(deployment,config,plan,authority)
        _ <- IO(assert(replay.replayed))
      yield ()
    }
  }
