package chronicle.storage.mongodb

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import chronicle.{ArchiveDeclaration, Config, DomainError, EmbeddingResolution, Fixtures, IndexProfileCatalog, SearchPolicy, SessionProjection}
import java.lang.management.ManagementFactory
import java.nio.file.Path
import ponygirls.mongodb.{Doc, ServerSuite}
import ponygirls.retrieval.RetrievalLayout
import ponygirls.retrieval.mongodb.{MongoManifestNamespaceBinding, MongoRetrieval, RetrievalLimits}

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

  test("selecting filesystem placement refuses both ready entrances before reservation or writes") {
    timed("unsupported filesystem placement") { f =>
      bare(f)
      val target = settings(f).copy(placement = MongoSearchReady.Placement.Disk(Path.of("unused-file-root")))
      val planned = resolution(target)
      val before = f.collections -> image(f)
      val started = MongoSearchReady.start(target, planned, _ => fail("reported ready"))
      val reopened = MongoSearchReady.reopen(target, planned)
      List(started, reopened).foreach { entrance =>
        val refused = intercept[DomainError](entrance.use(_ => IO(fail("exposed a ready archive"))).unsafeRunSync())
        assertEquals(refused.code, "file-placement")
        assertEquals((f.collections, image(f)), before)
      }
    }
  }
}
