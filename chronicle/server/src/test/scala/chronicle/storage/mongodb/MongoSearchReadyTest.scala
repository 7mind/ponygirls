package chronicle.storage.mongodb

import cats.effect.{Deferred, IO}
import cats.effect.unsafe.implicits.global
import chronicle.{ArchiveDeclaration, Config, DomainError, EmbeddingResolution, Fixtures, IndexProfileCatalog, PiecesPreparationContract, SearchPolicy, SessionProjection}
import chronicle.storage.files.{ByteFailure, DiskByteFixture, FileLayout, Sha256}
import java.lang.management.ManagementFactory
import java.nio.file.{Files, Path}
import java.nio.file.attribute.PosixFilePermissions
import ponygirls.mongodb.{Doc, ServerSuite, WriteUnit}
import ponygirls.retrieval.RetrievalLayout
import ponygirls.retrieval.mongodb.{MongoManifestNamespaceBinding, MongoRetrieval, RetrievalLimits}
import scala.jdk.CollectionConverters.*
import scala.util.Using

final class MongoSearchReadyTest extends munit.FunSuite {
  private val config = Fixtures.config()
  private def settings(f: MongoFixture, configured: Config = config): MongoSearchReady.Settings =
    MongoSearchReady.Settings(f.db.endpoint, configured, ServerSuite.Limits, Limits.production, MongoSearchReady.Placement.Native)
  private def resolution(settings: MongoSearchReady.Settings): MongoSearchStartup.Resolved = {
    val saved = MongoSearchReady.saved(settings.endpoint, settings.runtime).unsafeRunSync()
    saved.resolve(EmbeddingResolution.declared(settings.config, saved.adoption))
  }
  private def bare(f: MongoFixture): Unit =
    f.storage(config).start(ArchiveDeclaration.of(config, IndexProfileCatalog.current(config)), _ => ())
  private def timed(name: String)(run: MongoFixture => Unit): Unit = {
    val host = ManagementFactory.getOperatingSystemMXBean
    val load = host.getSystemLoadAverage
    val start = System.nanoTime()
    try MongoFixture(run) finally
      println(f"MongoDB search ready $name: ${(System.nanoTime() - start) / 1e9}%.3f s; load $load%.2f -> ${host.getSystemLoadAverage}%.2f (1 min)")
  }
  private def image(f: MongoFixture) = f.collections.iterator.map(name => name -> f.db.rows(name).toSet).filter(_._2.nonEmpty).toMap
  private def headIndex = new MongoRetrieval(SessionProjection.headsNamespace, None, SearchPolicy.candidatesPerLeg, None,
    RetrievalLimits.production, RetrievalLayout.Manifest)

  test("an incompatible second namespace leaves the first absent and the joined installation uncommitted") {
    timed("second binding") { f =>
      bare(f)
      val store = f.store()
      MongoRetrieval.prepare(store)
      val prior = f.db.rows(MongoRetrieval.Layouts).toSet
      store.write(unit => MongoManifestNamespaceBinding.checkOrBind(unit, Vector(headIndex)))
      val second = (f.db.rows(MongoRetrieval.Layouts).toSet -- prior).head
      store.write { unit =>
        unit.admit(1L, 1L)
        unit.in(MongoRetrieval.Layouts).put(second.append("foreign", Doc.flag(true)))
      }
      val before = image(f)
      val target = settings(f)
      val failure = MongoSearchReady.start(target, resolution(target), _ => fail("reported ready"))
        .use(_ => IO(fail("exposed a ready archive"))).attempt.unsafeRunSync()
      assertEquals(failure.left.toOption.collect { case error: DomainError => error.code }, Some("migration-required"))
      assertEquals(image(f), before)
      assertEquals(MongoSearchReady.saved(target.endpoint, target.runtime).unsafeRunSync().adoption, None)
    }
  }

  test("strict reopen of a zero-session archive requires a rule that ordinary reads can do without") {
    timed("missing empty binding") { f =>
      bare(f)
      val target = settings(f)
      val started = MongoSearchReady.start(target, resolution(target), _ => ()).use(ready => IO.pure(ready.witness)).unsafeRunSync()
      val keep = resolution(target)
      assertEquals(MongoSearchReady.reopen(target, keep).use(ready => IO.pure(ready.witness)).unsafeRunSync(), started)
      val store = f.store()
      val layouts = f.db.rows(MongoRetrieval.Layouts).toSet
      val rule = layouts.find(_.containsKey("retrievalLayout")).get.getString("_id").getValue
      store.write { unit =>
        unit.admit(1L, 1L)
        assert(unit.in(MongoRetrieval.Layouts).delete(rule))
      }
      val before = image(f)
      val failure = MongoSearchReady.reopen(target, keep).use(_ => IO(fail("exposed a ready archive"))).attempt.unsafeRunSync()
      assertEquals(failure.left.toOption.collect { case error: DomainError => error.code }, Some("migration-required"))
      assertEquals(image(f), before)
    }
  }

  private def diskSettings(f: MongoFixture, root: DiskByteFixture.Root): MongoSearchReady.Settings =
    settings(f).copy(placement = MongoSearchReady.Placement.Disk(root.path))

  private def diskAccess(root: DiskByteFixture.Root): MongoSearchReady.DiskAccess = {
    def at(path: Path) = DiskByteFixture.Root(root.base, path)
    MongoSearchReady.DiskAccess((path, archive) => at(path).reserve(archive), (path, binding) => at(path).checkAdoptable(binding),
      (path, binding) => at(path).adopt(binding), (path, binding) => at(path).open(binding))
  }

  private def startDisk(target: MongoSearchReady.Settings, root: DiskByteFixture.Root, resolved: MongoSearchStartup.Resolved,
      report: String => Unit, afterReservation: IO[Unit] = IO.unit, seam: UnitSeam = UnitSeam.none) =
    MongoSearchReady.startWith(target, resolved, report, afterReservation, seam, diskAccess(root))

  private def reopenDisk(target: MongoSearchReady.Settings, root: DiskByteFixture.Root, resolved: MongoSearchStartup.Resolved) =
    MongoSearchReady.reopenWith(target, resolved, diskAccess(root))

  private def diskImage(root: Path): Map[String, Vector[Byte]] = Using.resource(Files.walk(root)) { walk =>
    walk.iterator().asScala.filterNot(_ == root).map { file =>
      root.relativize(file).toString -> (if (Files.isRegularFile(file)) Files.readAllBytes(file).toVector else Vector.empty[Byte])
    }.toMap
  }

  private val stampDigest = Sha256.fromBytes(new Array[Byte](Sha256.Size))

  for (stamp <- Vector(false, true)) {
    test(if (stamp) "a real handoff stamp cannot reserve an empty archive" else "a foreign marker cannot reserve an empty archive") {
      timed(if (stamp) "first start with stamp" else "first start with foreign marker") { f => DiskByteFixture.bound { (root, binding) =>
        if (stamp) root.publishHandoff(binding, stampDigest)
        bare(f)
        val store = f.store()
        val head = store.read(_.head)
        val before = f.collections -> image(f)
        val directory = diskImage(root.path)
        val target = diskSettings(f, root)
        val planned = resolution(target)
        // A laid-out archive no serving installed is never started, under a directory selection as under a native one (ruling J).
        assertEquals(intercept[DomainError](reopenDisk(target, root, planned)
          .use(_ => IO(fail("exposed a ready archive"))).unsafeRunSync()).code, "migration-required")
        intercept[ByteFailure.Binding] {
          startDisk(target, root, planned, _ => fail("reported ready")).use(_ => IO(fail("exposed a ready archive"))).unsafeRunSync()
        }
        assertEquals(store.read(MongoFilePlacement.binding), None)
        assertEquals(store.read(_.head), head)
        assertEquals((f.collections, image(f)), before)
        assertEquals(diskImage(root.path), directory)
        DiskByteFixture.unbound { empty =>
          val valid = diskSettings(f, empty)
          startDisk(valid, empty, planned, _ => ()).use(_ => IO.unit).unsafeRunSync()
          Using.resource(empty.openExclusive(store.read(MongoFilePlacement.binding).get))(_ => ())
        }
      }}
    }
  }

  test("a passed ownership check does not hide a typed adoption recovery refusal") {
    timed("typed adoption recovery refusal") { f => DiskByteFixture.unbound { root =>
      bare(f)
      val target = diskSettings(f, root)
      val store = f.store()
      val prepareDamagedRoot = IO.blocking {
        val binding = store.read(MongoFilePlacement.binding).get
        root.adopt(binding)
        Files.delete(root.path.resolve(FileLayout.Objects))
        root.checkAdoptable(binding)
        (binding, image(f), diskImage(root.path))
      }
      val run = for {
        observed <- Deferred[IO, (chronicle.storage.files.RootBinding, Map[String, Set[org.bson.BsonDocument]], Map[String, Vector[Byte]])]
        refusal <- startDisk(target, root, resolution(target), _ => fail("reported ready"),
          prepareDamagedRoot.flatMap(snapshot => observed.complete(snapshot).void)).use(_ => IO(fail("exposed a ready archive"))).attempt
        snapshot <- observed.tryGet.map(_.get)
      } yield (refusal, snapshot)
      val (refusal, (binding, reserved, directory)) = run.unsafeRunSync()
      assert(refusal.left.toOption.exists(_.isInstanceOf[ByteFailure.Io]))
      assertEquals(store.read(MongoFilePlacement.binding), Some(binding))
      assertEquals(image(f), reserved)
      assertEquals(diskImage(root.path), directory)
    }}
  }

  test("an interrupted root reservation resumes only at that root; a failed installation releases it and real raw bytes survive reopen") {
    timed("disk recovery and raw reopen") { f => DiskByteFixture.unbound { root =>
      import PiecesPreparationContract.{Owner, request}
      bare(f)
      val store = f.store()
      val target = settings(f).copy(placement = MongoSearchReady.Placement.Disk(root.path))
      val install = resolution(target)
      val cancelled = for {
        reserved <- Deferred[IO, Unit]
        fiber <- startDisk(target, root, install, _ => fail("reported ready"),
          reserved.complete(()) *> IO.never[Unit], UnitSeam.none).use(_ => IO(fail("exposed a ready archive"))).start
        _ <- IO.race(reserved.get, fiber.joinWithNever)
        _ <- fiber.cancel
        result <- fiber.join
      } yield result.isCanceled
      assert(cancelled.unsafeRunSync())
      val binding = store.read(MongoFilePlacement.binding).get
      val marker = root.path.resolve(FileLayout.Marker)
      val reserved = image(f)
      assertEquals(intercept[DomainError] {
        reopenDisk(target, root, install).use(_ => IO(fail("exposed a ready archive"))).unsafeRunSync()
      }.code, "migration-required")
      assert(!Files.exists(marker))
      assertEquals(image(f), reserved)
      val original = Files.move(root.path, root.base.resolve("original"))
      val permissions = PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------"))
      Files.createDirectory(root.path, permissions)
      intercept[ByteFailure.Binding] {
        startDisk(target, root, install, _ => fail("reported ready"))
          .use(_ => IO(fail("exposed a ready archive"))).unsafeRunSync()
      }
      assert(!Files.exists(marker))
      assertEquals(image(f), reserved)
      Files.delete(root.path)
      Files.move(original, root.path)

      val fault = new IllegalArgumentException("fixture refused the joined installation")
      val seam = new UnitSeam {
        def unit[A](name: String, work: WriteUnit => A): WriteUnit => A = work
        def left(name: String): Unit = ()
        def part(part: StagedPart): Unit = ()
        override def archiveInstallation[A](work: WriteUnit => A): WriteUnit => A = unit => { work(unit); throw fault }
      }
      val failed = startDisk(target, root, install, _ => fail("reported ready"), IO.unit, seam)
        .use(_ => IO(fail("exposed a ready archive"))).attempt.unsafeRunSync()
      assertEquals(failed.left.toOption, Some(fault))
      assert(Files.exists(marker))
      assertEquals(image(f), reserved)
      Using.resource(root.openExclusive(binding))(_ => ())

      val offered = request(1, None, 0)
      val expected = offered.files.map(_.content)
      assert(expected.exists(_.nonEmpty))
      val (id, witness) = startDisk(target, root, install, _ => ()).use { ready => IO.blocking {
        val id = ready.storage.ingest(Owner, offered).sessionId
        assertEquals(ready.storage.raws(4096).raw(Owner, id, None).files.map(_.content), expected)
        assert(f.db.rows(MongoExtentRows.Objects.name).nonEmpty)
        assert(f.db.rows(RawStrides.collection.name).isEmpty)
        id -> ready.witness
      }}.unsafeRunSync()
      val keep = resolution(target)
      intercept[ByteFailure.Binding] {
        startDisk(target, root, keep, _ => {
          if (!Files.exists(original)) {
            Files.move(root.path, original)
            Files.createDirectory(root.path, permissions)
          }
        }).use(_ => IO(fail("exposed a ready archive after replacement"))).unsafeRunSync()
      }
      Files.delete(root.path)
      Files.move(original, root.path)
      Using.resource(root.openExclusive(binding))(_ => ())
      val before = image(f)
      reopenDisk(target, root, keep).use { ready => IO.blocking {
        assertEquals(ready.witness, witness)
        assertEquals(ready.storage.raws(4096).raw(Owner, id, None).files.map(_.content), expected)
      }}.unsafeRunSync()
      assertEquals(image(f), before)
      assertEquals(store.read(MongoFilePlacement.binding), Some(binding))
      val native = target.copy(placement = MongoSearchReady.Placement.Native)
      List(MongoSearchReady.start(native, keep, _ => fail("reported ready")), MongoSearchReady.reopen(native, keep)).foreach { entrance =>
        assertEquals(intercept[DomainError](entrance.use(_ => IO(fail("exposed a native archive"))).unsafeRunSync()).code,
          "file-placement")
        assertEquals(image(f), before)
      }
      assert(f.db.rows(RawStrides.collection.name).isEmpty)
    }}
  }

  test("an occupied or stamped file root yields no ready handle and a native archive cannot switch to files") {
    timed("busy, stamped and native") { f => DiskByteFixture.unbound { root =>
      bare(f)
      val target = settings(f).copy(placement = MongoSearchReady.Placement.Disk(root.path))
      startDisk(target, root, resolution(target), _ => ()).use(_ => IO.unit).unsafeRunSync()
      val keep = resolution(target)
      val before = image(f)
      val binding = f.store().read(MongoFilePlacement.binding).get
      def reopen = reopenDisk(target, root, keep).use(_ => IO(fail("exposed a ready archive"))).unsafeRunSync()
      Using.resource(root.openExclusive(binding)) { _ => intercept[ByteFailure.Busy](reopen) }
      root.publishHandoff(binding, stampDigest)
      val stamped = diskImage(root.path)
      intercept[ByteFailure.Binding](reopen)
      assertEquals(diskImage(root.path), stamped)
      assertEquals(image(f), before)
      MongoFixture { native => DiskByteFixture.unbound { fresh =>
        bare(native)
        val storage = native.storage(config)
        storage.ingest(PiecesPreparationContract.Owner, PiecesPreparationContract.request(1, None, 0))
        val populated = image(native)
        val wrong = diskSettings(native, fresh)
        val error = intercept[DomainError] {
          startDisk(wrong, fresh, resolution(wrong), _ => fail("reported ready"))
            .use(_ => IO(fail("exposed a ready archive"))).unsafeRunSync()
        }
        assertEquals(error.code, "file-placement")
        assertEquals(image(native), populated)
        assertEquals(diskImage(fresh.path), Map.empty[String, Vector[Byte]])
      }}
    }}
  }
}
