package chronicle.storage.mongodb

import cats.effect.unsafe.implicits.global
import chronicle.*
import java.lang.management.ManagementFactory
import org.bson.BsonDocument
import ponygirls.auth.{IndexingChoice, IndexingService}
import ponygirls.mongodb.{CutProxy, Doc, MongoEndpoint, MongoStore, Query, ServerSuite}
import ponygirls.retrieval.{ManifestSource, RetrievalError}
import ponygirls.retrieval.mongodb.{MongoManifestLedger, MongoRetrieval}
import scala.jdk.CollectionConverters.*

final class MongoSearchRestartTest extends munit.FunSuite {
  test("bare start on a joined handle is not preparation of the search layout") { timed("bare start") { fixture =>
    val config = Fixtures.config()
    val catalog = IndexProfileCatalog.current(config)
    val storage = MongoStorage.withSearchUnits(fixture.store(), config, catalog, Limits.production, UnitSeam.none,
      MongoSearchUnits.Hooks.none, MongoFilePlacement.Native)
    storage.start(ArchiveDeclaration.of(config, catalog), _ => ())
    assert(!fixture.collections.contains(MongoPiecesJournalDocs.collection.name))
    assert(!fixture.collections.contains(MongoRetrieval.Layouts))
    val refusal = intercept[RetrievalError](storage.searchUnits.get.readForFill((_, _, pieces, _) => pieces.manifestHead("absent")))
    assertEquals(refusal.code, "config")
  }}

  private val config = Fixtures.config()
  private val ledger = new MongoManifestLedger(EmbeddingLedger.namespace)
  private def startup(store: MongoStore, settings: Config = config, limits: Limits = Limits.production): MongoSearchStartup =
    new MongoSearchStartup(store, settings, limits)
  private def declared(store: MongoStore, settings: Config = config): EmbeddingResolution =
    EmbeddingResolution.declared(settings, MongoSearchStartup.saved(store))
  private def code(work: => Any): String = intercept[DomainError](work).code
  private def timed(name: String)(work: MongoFixture => Unit): Unit = {
    val host = ManagementFactory.getOperatingSystemMXBean
    val load = host.getSystemLoadAverage
    val start = System.nanoTime()
    try MongoFixture(work) finally
      println(f"MongoDB search startup $name: ${(System.nanoTime() - start) / 1e9}%.3f s; load $load%.2f -> ${host.getSystemLoadAverage}%.2f (1 min)")
  }
  private def image(fixture: MongoFixture): Map[String, Set[BsonDocument]] =
    fixture.collections.iterator.map(name => name -> fixture.db.rows(name).toSet).toMap

  test("cold joined installation and a write-free reopen keep both pins, the publication journal, policy and the ingest receipt") {
    timed("restart") { fixture =>
      import PiecesPreparationContract.{Owner, request, rows}
      import PiecesPreparationJournal.{Key, Receipt}
      val settings = config.copy(indexingPolicy = config.indexingPolicy.copy(allowOptOut = true))
      val original = fixture.store()
      val first = startup(original, settings)
      val input = request(1, None, 0)
      assertEquals(MongoSearchStartup.saved(original), None)
      assertEquals(fixture.collections, Set.empty[String], "resolution reads no schema into existence")
      val installed = first.start(declared(original, settings), _ => ())
      assertEquals(original.read(_.head), 1L)
      assertEquals(original.read(ledger.current), Some(installed.adoption))
      val coldLayouts = fixture.db.rows(MongoRetrieval.Layouts).toSet
      val received = first.storage.ingest(Owner, input)
      val claim = first.storage.claim(Set(settings.profile), ClaimScope.Owner(Owner), 300).get
      assertEquals(claim.jobId, received.jobId)
      assert(first.storage.publishProblems(claim, rows(claim, 1, List(1.0, 0.0, 0.0))))
      assertEquals((fixture.db.rows(MongoRetrieval.Layouts).toSet -- coldLayouts).size, 2,
        "real ingest and publication, not startup, bound the two namespaces")
      val published = first.storage.session(Owner, received.sessionId).view.generationId.get
      val preference = first.storage.accounts.write(_.accounts.indexing(IndexingService.Chronicle, settings.indexingPolicy)
        .setChoice(Owner, IndexingChoice.Disable))
      assert(!preference.enabled(settings.indexingPolicy))
      val session = received.sessionId
      def state(storage: MongoStorage) = storage.searchUnits.get.readForFill { (native, account, pieces, heads) =>
        val history = MongoPiecesJournal.read(native).history(Key(session, published))
        assert(account.enabled(Owner))
        assert(pieces.admissionAccounts(None, 10).rows.contains(Owner))
        assert(heads.admissionAccounts(None, 10).rows.contains(Owner))
        (pieces.manifestHead(session.toString).get, heads.manifestHead(session.toString).get, history, native.preference(Owner))
      }
      val before = state(first.storage)
      assertEquals(before._3.last.receipt, Some(Receipt.Installed(before._1.pin)))
      assertEquals(before._4, preference)
      assertEquals(original.read(unit => Receipts.get(unit, session, input.requestId).map(_.receipt)), Some(received))
      val dbBefore = image(fixture)
      original.close()

      val reopened = fixture.store()
      val next = startup(reopened, settings)
      val keep = declared(reopened, settings)
      assertEquals(next.reopen(keep), installed)
      assertEquals(state(next.storage), before)
      assertEquals(image(fixture), dbBefore, "the read-only reopen did not write")
      assertEquals(next.start(keep, _ => ()), installed)
      assertEquals(next.storage.ingest(Owner, input), received)
      assertEquals(state(next.storage), before)
      assertEquals(image(fixture), dbBefore, "the same start and ingest receipt replay did not write")
    }
  }

  test("startup refuses a stale resolution and reopen will not bless a moved adoption, even of the same manifest") {
    timed("moving adoption") { fixture =>
      val runtime = fixture.store()
      val first = startup(runtime)
      val held = first.start(declared(runtime), _ => ())
      val stale = declared(runtime)
      val other = config.copy(embedding = config.embedding.copy(revision = "other-space"))
      val competing = fixture.store()
      val moved = competing.write(unit => ledger.on(unit).adopt(EmbeddingResolution.declared(other, Some(held.adoption)).manifest,
        ManifestSource.Declared, unit.now))
      val afterMove = image(fixture)
      assertEquals(code(first.start(stale, _ => ())), "conflict")
      assertEquals(code(first.reopen(stale)), "config")
      val pending = EmbeddingResolution.declared(config, Some(moved))
      assertEquals(code(first.reopen(pending)), "config")
      assertEquals(image(fixture), afterMove)

      val returned = competing.write(unit => ledger.on(unit).adopt(held.adoption.manifest,
        held.adoption.source, held.adoption.adoptedAt))
      val kept = declared(runtime)
      assertEquals(kept.saved, Some(returned))
      val afterReturn = image(fixture)
      assertEquals(code(first.reopen(kept)), "config", "the registry and manifest alone do not prove joined installation")
      assertEquals(code(first.reopen(stale)), "config", "the old resolution does not name this occurrence")
      assertEquals(image(fixture), afterReturn)
    }
  }

  test("an incompatible retrieval layout refuses both entrances without changing authority") {
    timed("incompatible layout") { fixture =>
      val runtime = fixture.store()
      val entry = startup(runtime)
      entry.start(declared(runtime), _ => ())
      val keep = declared(runtime)
      runtime.write { unit =>
        val layouts = unit.in(MongoRetrieval.Layouts)
        val current = layouts.first(Query.all).get
        val field = current.entrySet().asScala.find(_.getValue == Doc.int(MongoRetrieval.Layout)).get.getKey
        layouts.put(current.append(field, Doc.int(MongoRetrieval.Layout + 1)))
      }
      val before = image(fixture)
      assertEquals(code(entry.reopen(keep)), "migration-required")
      assertEquals(code(entry.start(keep, _ => ())), "migration-required")
      assertEquals(image(fixture), before)
    }
  }

  test("a reserved target refuses joined startup before DDL and leaves its catalogue and head intact") {
    timed("reserved target") { fixture =>
      val runtime = fixture.store()
      val planned = declared(runtime)
      MongoTransferProtocolTest.reserveOnly(fixture.db).unsafeRunSync()
      val before = image(fixture)
      val indexes = fixture.collections.iterator.map(name => name -> fixture.indexes(name)).toMap
      val entry = startup(runtime)
      assertEquals(code(entry.start(planned, _ => ())), "transfer-reserved")
      assertEquals(code(entry.reopen(planned)), "transfer-reserved")
      assertEquals(image(fixture), before)
      assertEquals(fixture.collections.iterator.map(name => name -> fixture.indexes(name)).toMap, indexes)
    }
  }

  test("reservation winning immediately before joined DDL keeps its catalogue") {
    timed("reservation during DDL") { fixture =>
      val connection = new com.mongodb.ConnectionString(fixture.db.server.uri)
      val port = connection.getHosts.get(0).split(":")(1).toInt
      val proxy = new CutProxy(port)
      val endpoint = MongoEndpoint(s"mongodb://127.0.0.1:${proxy.port}/?replicaSet=${connection.getRequiredReplicaSetName}&directConnection=true",
        fixture.db.name, None)
      val runtime = MongoStore.open(endpoint, ServerSuite.Limits, "chronicle-test")
      try {
        val entry = startup(runtime)
        val planned = declared(runtime)
        val reservationImage = new java.util.concurrent.atomic.AtomicReference[Option[Map[String, Set[BsonDocument]]]](None)
        proxy.before("create") {
          MongoTransferProtocolTest.reserveOnly(fixture.db).unsafeRunSync()
          reservationImage.set(Some(image(fixture)))
        }
        assertEquals(code(entry.start(planned, _ => ())), "transfer-reserved")
        assertEquals(image(fixture), reservationImage.get().get)
      } finally { runtime.close(); proxy.close() }
    }
  }

  test("cold installation fits its measured document envelope and refuses whole with one fewer credit") {
    timed("installation envelope") { fixture =>
      val runtime = fixture.store()
      runtime.direct.prepare()
      val runtimeNames = fixture.collections
      val entry = startup(runtime)
      entry.start(declared(runtime), _ => ())
      val committed = image(fixture).filterNot((name, _) => runtimeNames(name))
      val documents = committed.valuesIterator.map(_.size).sum
      val entries = committed.iterator.filter(_._2.nonEmpty).map((name, rows) => (1 + fixture.indexes(name).size) * rows.size).sum
      println(s"MongoDB cold joined startup envelope: $documents product documents, $entries index entries for ${config.users.size} declared users, no sessions")
      MongoFixture { smaller =>
        val bound = UnitBounds(documents - 1, Limits.production.unit.indexEntries)
        val limited = smaller.db.store(ServerSuite.Limits.copy(unitDocuments = bound.documents))
        val bounded = startup(limited, limits = Limits.production.copy(unit = bound))
        val refused = intercept[Throwable](bounded.start(declared(limited), _ => ()))
        assertEquals(StorageFailure.classOf(refused), Some(StorageFailureClass.UnitTooLarge))
        assertEquals(limited.read(_.head), 0L)
        assertEquals(MongoSearchStartup.saved(limited), None)
        assert(image(smaller).filterNot((name, _) => runtimeNames(name)).valuesIterator.forall(_.isEmpty),
          "the refusal left no authoritative product rows, including layout, account, registry and admission")
      }
    }
  }
}
