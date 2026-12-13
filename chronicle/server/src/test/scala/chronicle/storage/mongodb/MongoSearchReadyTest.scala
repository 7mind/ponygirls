package chronicle.storage.mongodb

import cats.effect.{Deferred, IO}
import cats.effect.unsafe.implicits.global
import chronicle.{ArchiveDeclaration, Config, DomainError, EmbeddingResolution, Fixtures, IndexProfileCatalog, SearchPolicy, SessionProjection}
import chronicle.PiecesPreparationContract
import chronicle.storage.files.{ByteFailure, DiskByteFixture, FileLayout, Sha256}
import java.lang.management.ManagementFactory
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import ponygirls.mongodb.{Doc, ServerSuite, WriteUnit}
import ponygirls.retrieval.RetrievalLayout
import ponygirls.retrieval.mongodb.{MongoManifestNamespaceBinding, MongoRetrieval, RetrievalLimits}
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

  test("an interrupted root reservation resumes only at that root; a failed installation releases it and real raw bytes survive reopen") {
    timed("disk recovery and raw reopen") { f => DiskByteFixture.unbound { root =>
      import PiecesPreparationContract.{Owner, request}
      bare(f)
      val store = f.store()
      val target = settings(f).copy(placement = MongoSearchReady.Placement.Disk(root.path))
      val install = resolution(target)
      val cancelled = for {
        reserved <- Deferred[IO, Unit]
        fiber <- MongoSearchReady.startWith(target, install, _ => fail("reported ready"),
          reserved.complete(()) *> IO.never[Unit], UnitSeam.none).use(_ => IO(fail("exposed a ready archive"))).start
        _ <- reserved.get
        _ <- fiber.cancel
        result <- fiber.join
      } yield result.isCanceled
      assert(cancelled.unsafeRunSync())
      val binding = store.read(MongoFilePlacement.binding).get
      val marker = root.path.resolve(FileLayout.Marker)
      val reserved = image(f)
      assertEquals(intercept[DomainError] {
        MongoSearchReady.reopen(target, install).use(_ => IO(fail("exposed a ready archive"))).unsafeRunSync()
      }.code, "migration-required")
      assert(!Files.exists(marker))
      assertEquals(image(f), reserved)
      val original = Files.move(root.path, root.base.resolve("original"))
      val permissions = PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------"))
      Files.createDirectory(root.path, permissions)
      intercept[ByteFailure.Binding] {
        MongoSearchReady.start(target, install, _ => fail("reported ready"))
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
      val failed = MongoSearchReady.startWith(target, install, _ => fail("reported ready"), IO.unit, seam)
        .use(_ => IO(fail("exposed a ready archive"))).attempt.unsafeRunSync()
      assertEquals(failed.left.toOption, Some(fault))
      assert(Files.exists(marker))
      assertEquals(image(f), reserved)
      Using.resource(root.openExclusive(binding))(_ => ())

      val offered = request(1, None, 0)
      val expected = offered.files.map(_.content)
      assert(expected.exists(_.nonEmpty))
      val (id, witness) = MongoSearchReady.start(target, install, _ => ()).use { ready => IO.blocking {
        val id = ready.storage.ingest(Owner, offered).sessionId
        assertEquals(ready.storage.raws(4096).raw(Owner, id, None).files.map(_.content), expected)
        assert(f.db.rows(MongoExtentRows.Objects.name).nonEmpty)
        assert(f.db.rows(RawStrides.collection.name).isEmpty)
        id -> ready.witness
      }}.unsafeRunSync()
      val keep = resolution(target)
      val before = image(f)
      MongoSearchReady.reopen(target, keep).use { ready => IO.blocking {
        assertEquals(ready.witness, witness)
        assertEquals(ready.storage.raws(4096).raw(Owner, id, None).files.map(_.content), expected)
      }}.unsafeRunSync()
      assertEquals(image(f), before)
      assertEquals(store.read(MongoFilePlacement.binding), Some(binding))
      val moved = root.base.resolve("moved-during-report")
      val called = new java.util.concurrent.atomic.AtomicBoolean(false)
      def replace(): Unit = if (!Files.exists(moved)) {
        Files.move(root.path, moved)
        Files.createDirectory(root.path, permissions)
      }
      try {
        val refused = MongoSearchReady.start(target, resolution(target), _ => replace())
          .use(_ => IO(called.set(true))).attempt.unsafeRunSync()
        assert(!called.get(), "startup must reconfirm the held root before invoking the ready callback")
        assert(refused.left.toOption.exists(_.isInstanceOf[ByteFailure.Binding]))
      } finally if (Files.exists(moved)) {
        Files.delete(root.path)
        Files.move(moved, root.path)
      }
      Using.resource(root.openExclusive(binding))(_ => ())
      val native = target.copy(placement = MongoSearchReady.Placement.Native)
      assertEquals(intercept[DomainError](MongoSearchReady.reopen(native, keep).use(_ => IO.unit).unsafeRunSync()).code,
        "file-placement")
      assertEquals(image(f), before)
    }}
  }

  test("a foreign root is refused before reservation so an eligible root can still start") {
    timed("foreign first root") { f => DiskByteFixture.bound { (foreign, _) => DiskByteFixture.unbound { fresh =>
      bare(f)
      val store = f.store()
      val target = settings(f).copy(placement = MongoSearchReady.Placement.Disk(foreign.path))
      val install = resolution(target)
      val before = image(f)
      intercept[ByteFailure.Binding] {
        MongoSearchReady.start(target, install, _ => fail("reported ready"))
          .use(_ => IO(fail("exposed a ready archive"))).unsafeRunSync()
      }
      assertEquals(store.read(MongoFilePlacement.binding), None)
      assertEquals(image(f), before)
      val eligible = target.copy(placement = MongoSearchReady.Placement.Disk(fresh.path))
      MongoSearchReady.start(eligible, install, _ => ()).use(_ => IO.unit).unsafeRunSync()
      val binding = store.read(MongoFilePlacement.binding).get
      Using.resource(fresh.openExclusive(binding))(_ => ())
    }}}
  }

  test("an occupied or stamped file root yields no ready handle and a native archive cannot switch to files") {
    timed("busy, stamped and native") { f => DiskByteFixture.unbound { root =>
      bare(f)
      val target = settings(f).copy(placement = MongoSearchReady.Placement.Disk(root.path))
      MongoSearchReady.start(target, resolution(target), _ => ()).use(_ => IO.unit).unsafeRunSync()
      val keep = resolution(target)
      val before = image(f)
      val binding = f.store().read(MongoFilePlacement.binding).get
      def reopen = MongoSearchReady.reopen(target, keep).use(_ => IO(fail("exposed a ready archive"))).unsafeRunSync()
      Using.resource(root.openExclusive(binding)) { _ => intercept[ByteFailure.Busy](reopen) }
      // A hard link to the real marker is the physical shape of a hand-off, not successor database authority.
      val stamp = Files.createLink(root.path.resolve(".handoff-v1-" + Sha256.fromBytes(new Array[Byte](Sha256.Size)).hex),
        root.path.resolve(FileLayout.Marker))
      intercept[ByteFailure.Binding](reopen)
      assert(Files.exists(stamp))
      assertEquals(image(f), before)
      MongoFixture { native =>
        bare(native)
        val storage = native.storage(config)
        storage.ingest(PiecesPreparationContract.Owner, PiecesPreparationContract.request(1, None, 0))
        val populated = image(native)
        val wrong = settings(native).copy(placement = target.placement)
        val error = intercept[DomainError] {
          MongoSearchReady.start(wrong, resolution(wrong), _ => fail("reported ready"))
            .use(_ => IO(fail("exposed a ready archive"))).unsafeRunSync()
        }
        assertEquals(error.code, "file-placement")
        assertEquals(image(native), populated)
      }
    }}
  }
}
