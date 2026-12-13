package chronicle.storage.mongodb

import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.storage.transfer.TargetStanding
import com.mongodb.client.MongoClients
import java.lang.management.ManagementFactory
import java.util.concurrent.atomic.{AtomicBoolean, AtomicReference}
import org.bson.BsonDocument
import ponygirls.auth.{IndexingChoice, IndexingService}
import ponygirls.mongodb.{CutProxy, Doc, MongoEndpoint, MongoInventory, MongoStore, Query, ServerSuite}
import ponygirls.retrieval.{ManifestSource, RetrievalError}
import ponygirls.retrieval.mongodb.{MongoManifestLedger, MongoRetrieval}
import scala.jdk.CollectionConverters.*
import scala.util.Using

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
  private def startup(endpoint: MongoEndpoint, settings: Config = config, limits: Limits = Limits.production): MongoSearchStartup =
    MongoSearchStartup.open(endpoint, settings, ServerSuite.Limits.copy(unitDocuments = limits.unit.documents,
      unitIndexEntries = limits.unit.indexEntries), limits)
  private def bare(fixture: MongoFixture, store: MongoStore, settings: Config = config): Unit =
    fixture.storage(store, settings, Limits.production, UnitSeam.none).start(
      ArchiveDeclaration.of(settings, IndexProfileCatalog.current(settings)), _ => ())
  private def declared(start: MongoSearchStartup, settings: Config = config): MongoSearchStartup.Resolved = {
    val saved = start.saved()
    saved.resolve(EmbeddingResolution.declared(settings, saved.adoption))
  }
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
  private def indexes(fixture: MongoFixture) = fixture.collections.iterator.map(name => name -> fixture.indexes(name)).toMap
  private type DatabaseState = (Map[String, Set[BsonDocument]], Map[String, Set[(String, BsonDocument, Boolean)]])
  private def state(fixture: MongoFixture): DatabaseState = image(fixture) -> indexes(fixture)

  test("joined installation after bare layout and a write-free reopen keep both pins, the publication journal, policy and the ingest receipt") {
    timed("restart") { fixture =>
      import PiecesPreparationContract.{Owner, request, rows}
      import PiecesPreparationJournal.{Key, Receipt}
      val settings = config.copy(indexingPolicy = config.indexingPolicy.copy(allowOptOut = true))
      val runtime = fixture.store()
      val input = request(1, None, 0)
      assertEquals(MongoSearchStartup.saved(runtime).adoption, None)
      assertEquals(fixture.collections, Set.empty[String], "resolution reads no schema into existence")
      bare(fixture, runtime, settings)
      val bareHead = runtime.read(_.head)
      def products(storage: MongoStorage, receipt: chronicle.api.IngestReceipt, published: java.util.UUID) = {
        val session = receipt.sessionId
        storage.searchUnits.get.readForFill { (native, account, pieces, heads) =>
          val history = MongoPiecesJournal.read(native).history(Key(session, published))
          assert(account.enabled(Owner))
          assert(pieces.admissionAccounts(None, 10).rows.contains(Owner))
          assert(heads.admissionAccounts(None, 10).rows.contains(Owner))
          (pieces.manifestHead(session.toString).get, heads.manifestHead(session.toString).get, history, native.preference(Owner))
        }
      }
      val (installed, received, published, before, dbBefore) = Using.resource(startup(fixture.db.endpoint, settings)) { first =>
        val installed = first.start(declared(first, settings), _ => ())
        assertEquals(runtime.read(_.head), bareHead + 1L)
        assertEquals(runtime.read(ledger.current), Some(installed.adoption))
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
        val before = products(first.storage, received, published)
        assertEquals(before._3.last.receipt, Some(Receipt.Installed(before._1.pin)))
        assertEquals(before._4, preference)
        assertEquals(runtime.read(unit => Receipts.get(unit, received.sessionId, input.requestId).map(_.receipt)), Some(received))
        (installed, received, published, before, state(fixture))
      }
      Using.resource(startup(fixture.db.endpoint, settings)) { next =>
        val keep = declared(next, settings)
        assertEquals(next.reopen(keep), installed)
        assertEquals(products(next.storage, received, published), before)
        assertEquals(state(fixture), dbBefore, "the read-only reopen did not write")
        assertEquals(next.start(keep, _ => ()), installed)
        assertEquals(next.storage.ingest(Owner, input), received)
        assertEquals(products(next.storage, received, published), before)
        assertEquals(state(fixture), dbBefore, "the same start and ingest receipt replay did not write")
      }
    }
  }

  test("startup refuses a stale resolution and reopen will not bless a moved adoption, even with an identical payload") {
    timed("moving adoption") { fixture =>
      val runtime = fixture.store()
      bare(fixture, runtime)
      Using.resource(startup(fixture.db.endpoint)) { first =>
        val held = first.start(declared(first), _ => ())
        val stale = declared(first)
        val other = config.copy(embedding = config.embedding.copy(revision = "other-space"))
        val competing = fixture.store()
        competing.write(unit => ledger.on(unit).adopt(EmbeddingResolution.declared(other, Some(held.adoption)).manifest,
          ManifestSource.Declared, unit.now))
        val afterMove = state(fixture)
        assertEquals(code(first.start(stale, _ => ())), "conflict")
        assertEquals(code(first.reopen(stale)), "config")
        assertEquals(code(first.reopen(declared(first))), "config", "reopen may not adopt")
        assertEquals(state(fixture), afterMove)

        val returned = competing.write(unit => ledger.on(unit).adopt(held.adoption.manifest,
          held.adoption.source, held.adoption.adoptedAt))
        assertEquals(returned, held.adoption, "ABA reused the entire payload")
        val fresh = first.saved()
        assertEquals(fresh.adoption, Some(returned))
        val kept = fresh.resolve(EmbeddingResolution.declared(config, fresh.adoption))
        val afterReturn = state(fixture)
        assertEquals(code(first.reopen(kept)), "config", "the registry and manifest alone do not prove joined installation")
        assertEquals(code(first.reopen(stale)), "config", "the old resolution does not name this occurrence")
        assertEquals(code(first.start(stale, _ => ())), "conflict")
        assertEquals(state(fixture), afterReturn)

        val rebound = first.start(kept, _ => ())
        assertEquals(rebound.adoption, held.adoption)
        assert(rebound.ordinal > held.ordinal)
        assertEquals(first.reopen(kept), rebound)
        assertEquals(code(first.reopen(stale)), "config")
      }
    }
  }

  test("an incompatible retrieval layout refuses both entrances without changing authority") {
    timed("incompatible layout") { fixture =>
      val runtime = fixture.store()
      bare(fixture, runtime)
      Using.resource(startup(fixture.db.endpoint)) { entry =>
        entry.start(declared(entry), _ => ())
        val keep = declared(entry)
        runtime.write { unit =>
          val layouts = unit.in(MongoRetrieval.Layouts)
          val current = layouts.first(Query.all).get
          val field = current.entrySet().asScala.find(_.getValue == Doc.int(MongoRetrieval.Layout)).get.getKey
          layouts.put(current.append(field, Doc.int(MongoRetrieval.Layout + 1)))
        }
        val before = state(fixture)
        assertEquals(code(entry.reopen(keep)), "migration-required")
        assertEquals(code(entry.start(keep, _ => ())), "migration-required")
        assertEquals(state(fixture), before)
      }
    }
  }

  test("a pristine or partial bare layout refuses joined startup without making or repairing anything") {
    timed("pristine and partial bare layout") { fixture =>
      Using.resource(startup(fixture.db.endpoint)) { entry =>
        val planned = declared(entry)
        val empty = state(fixture)
        assertEquals(code(entry.start(planned, _ => ())), "bare-layout-required")
        assertEquals(state(fixture), empty)
        val runtime = fixture.store()
        bare(fixture, runtime)
        val missing = MutationReceipts.collection.name
        assert(fixture.collections.contains(missing))
        Using.resource(MongoClients.create(fixture.db.server.uri)) { client =>
          client.getDatabase(fixture.db.name).getCollection(missing).drop()
        }
        val partial = state(fixture)
        assertEquals(code(entry.start(planned, _ => ())), "bare-layout-required")
        assertEquals(state(fixture), partial)
      }
    }
  }

  test("a partial unique login index refuses joined startup without making or repairing anything") {
    timed("partial bare index") { fixture =>
      val runtime = fixture.store()
      bare(fixture, runtime)
      val listed = MongoInventory.read(fixture.db.endpoint, ServerSuite.Limits).objects.flatMap(_.indexes)
      println(s"Owned MongoDB bare listIndexes fields (${listed.size} indexes): ${listed.map(_.keySet().asScala.toVector.sorted.mkString(",")).distinct.sorted.mkString("; ")}")
      Using.resource(MongoClients.create(fixture.db.server.uri)) { client =>
        val users = client.getDatabase(fixture.db.name).getCollection(Users.collection.name)
        users.dropIndex("login")
        users.createIndex(Doc("login" -> Doc.int(1)), new com.mongodb.client.model.IndexOptions().name("login").unique(true)
          .partialFilterExpression(Doc("notAChronicleField" -> Doc("$exists" -> org.bson.BsonBoolean.TRUE))))
        def listedIndexes = users.listIndexes(classOf[BsonDocument]).asScala.toSet
        val before = state(fixture) -> listedIndexes
        Using.resource(startup(fixture.db.endpoint)) { entry =>
          assertEquals(code(entry.start(declared(entry), _ => ())), "bare-layout-required")
        }
        assertEquals(state(fixture) -> listedIndexes, before)
      }
    }
  }

  test("a reserved target refuses joined startup before and after the importer creates its catalogue") {
    timed("reserved target") { fixture =>
      val runtime = fixture.store()
      Using.resource(startup(fixture.db.endpoint)) { entry =>
        val planned = declared(entry)
        val held = MongoTransferProtocolTest.reserveOnly(fixture.db).unsafeRunSync()
        def unchanged(): Unit = {
          val before = state(fixture)
          assertEquals(code(entry.start(planned, _ => ())), "transfer-reserved")
          assertEquals(code(entry.reopen(planned)), "transfer-reserved")
          assertEquals(state(fixture), before)
          assertEquals(MongoTransferProtocolTest.open(fixture.db).use(_.standing()).unsafeRunSync(), held)
        }
        unchanged()
        val before = fixture.collections
        new MongoTransferInventory(runtime, fixture.db.endpoint).prepareReserved()
        assert((fixture.collections -- before).nonEmpty)
        unchanged()
      }
    }
  }

  test("reservation winning immediately before joined DDL keeps its catalogue") {
    timed("reservation during DDL") { fixture =>
      val runtime = fixture.store()
      runtime.direct.prepare()
      val control = MongoTransferJournal.control
      // An existing, empty control collection gives the first guard read a snapshot time before the reservation.
      runtime.direct.ensure(control.name, control.indexes)
      val connection = new com.mongodb.ConnectionString(fixture.db.server.uri)
      val port = connection.getHosts.get(0).split(":")(1).toInt
      Using.resource(new CutProxy(port)) { proxy =>
        val endpoint = MongoEndpoint(s"mongodb://127.0.0.1:${proxy.port}/?replicaSet=${connection.getRequiredReplicaSetName}&directConnection=true",
          fixture.db.name, None)
        Using.resource(startup(endpoint)) { entry =>
          val planned = declared(entry)
          val reservationImage = new AtomicReference[Option[(TargetStanding, DatabaseState)]](None)
          val create = new AtomicBoolean(false)
          proxy.before("create")(create.set(true))
          // After the initial native guard read, before any subsequent statement by the startup.
          proxy.onReply("find") {
            val held = MongoTransferProtocolTest.reserveOnly(fixture.db).unsafeRunSync()
            reservationImage.set(Some(held -> state(fixture)))
          }
          assertEquals(code(entry.start(planned, _ => ())), "bare-layout-required")
          val (held, before) = reservationImage.get().get
          assert(!create.get(), "startup did not send a create command")
          assertEquals(state(fixture), before)
          assertEquals(MongoTransferProtocolTest.open(fixture.db).use(_.standing()).unsafeRunSync(), held)
        }
      }
    }
  }

  test("the first joined installation on a bare archive fits its measured envelope and refuses whole with one fewer credit") {
    timed("installation envelope") { fixture =>
      val runtime = fixture.store()
      runtime.direct.prepare()
      val runtimeNames = fixture.collections
      bare(fixture, runtime)
      val bareImage = image(fixture)
      Using.resource(startup(fixture.db.endpoint)) { entry => entry.start(declared(entry), _ => ()) }
      val committed = image(fixture).filterNot((name, _) => runtimeNames(name)).map { (name, rows) =>
        name -> (rows -- bareImage.getOrElse(name, Set.empty))
      }
      val documents = committed.valuesIterator.map(_.size).sum
      val entries = committed.iterator.filter(_._2.nonEmpty).map((name, rows) => (1 + fixture.indexes(name).size) * rows.size).sum
      println(s"MongoDB first joined installation envelope: $documents product documents, $entries index entries for ${config.users.size} declared users, no sessions")
      MongoFixture { smaller =>
        val limited = smaller.store()
        bare(smaller, limited)
        val before = image(smaller).filter(_._2.nonEmpty)
        val bound = UnitBounds(documents - 1, Limits.production.unit.indexEntries)
        Using.resource(startup(smaller.db.endpoint, limits = Limits.production.copy(unit = bound))) { bounded =>
          val refused = intercept[Throwable](bounded.start(declared(bounded), _ => ()))
          assertEquals(StorageFailure.classOf(refused), Some(StorageFailureClass.UnitTooLarge))
          assertEquals(bounded.saved().adoption, None)
          assertEquals(image(smaller).filter(_._2.nonEmpty), before,
            "the refusal added no authoritative product rows or head movement")
        }
      }
    }
  }
}
