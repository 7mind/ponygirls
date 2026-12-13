package chronicle.storage.mongodb

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import chronicle.{ArchiveDeclaration, DomainError, EmbeddingLedger, EmbeddingResolution, Fixtures, IndexProfileCatalog, SearchVerify}
import java.lang.management.ManagementFactory
import java.util.UUID
import ponygirls.mongodb.ServerSuite
import ponygirls.retrieval.ManifestSource
import ponygirls.retrieval.mongodb.MongoManifestLedger
import scala.collection.mutable.ListBuffer

final class MongoSearchCommandsTest extends munit.FunSuite {
  import chronicle.PiecesPreparationContract.{Owner, request, rows}
  import chronicle.PiecesPreparationJournal.Receipt
  private val config = Fixtures.config()
  private def settings(f: MongoFixture) = MongoSearchReady.Settings(f.db.endpoint, config, ServerSuite.Limits, Limits.production, MongoSearchReady.Placement.Native)
  private def resolved(target: MongoSearchReady.Settings): MongoSearchStartup.Resolved = {
    val saved = MongoSearchReady.saved(target.endpoint, target.runtime).unsafeRunSync()
    saved.resolve(EmbeddingResolution.declared(config, saved.adoption))
  }
  private def timed(name: String)(run: MongoFixture => Unit): Unit = {
    val host = ManagementFactory.getOperatingSystemMXBean
    val load = host.getSystemLoadAverage
    val start = System.nanoTime()
    try MongoFixture(run) finally
      println(f"MongoDB search verify command $name: ${(System.nanoTime() - start) / 1e9}%.3f s; load $load%.2f -> ${host.getSystemLoadAverage}%.2f (1 min)")
  }
  private def image(f: MongoFixture) = f.collections.iterator.map(name => name -> (f.db.rows(name).toSet, f.indexes(name))).toMap

  test("verify reports an ordinary durable receipt discrepancy with or without piece readback and does not repair it") {
    timed("ordinary receipt") { f =>
      val target = settings(f)
      val bare = f.storage(config)
      bare.start(ArchiveDeclaration.of(config, IndexProfileCatalog.current(config)), _ => ())
      val id = MongoSearchReady.start(target, resolved(target), _ => ()).use { ready => IO.blocking {
        val storage = ready.storage
        val receipt = storage.ingest(Owner, request(1, None, 0))
        val claim = storage.claim(Set(config.profile), chronicle.ClaimScope.Owner(Owner), 300).get
        assert(storage.publishProblems(claim, rows(claim, 1, List(1.0, 0.0, 0.0))))
        receipt.sessionId
      }}.unsafeRunSync()
      val command = new MongoSearchCommands(target, resolved(target))
      def verify(pieces: Boolean) = {
        val output = ListBuffer.empty[String]
        val clean = SearchVerify.reporting(line => { output += line; () })(command.verify(pieces, _)).unsafeRunSync()
        (clean, output.toList)
      }
      val before = image(f)
      assert(verify(true)._1)
      assertEquals(image(f), before)
      val collection = MongoPiecesJournalDocs.collection
      val current = f.db.rows(collection.name).map(MongoPiecesJournalDocs.attempt).find { attempt =>
        attempt.key.session == id && attempt.receipt.exists(_.isInstanceOf[Receipt.Installed])
      }.get
      val pin = current.receipt.get.asInstanceOf[Receipt.Installed].pin
      val altered = current.copy(receipt = Some(Receipt.Installed(pin.copy(id = UUID.randomUUID().toString))))
      val store = f.store()
      store.write { unit =>
        unit.admit(1L, 2L * collection.entries)
        collection.in(unit).put(MongoPiecesJournalDocs.document(altered))
      }
      val corrupted = image(f)
      List(false, true).foreach { pieces =>
        val (clean, output) = verify(pieces)
        assert(!clean)
        assertEquals(output.filter(_.startsWith(s"search-verify ${SearchVerify.Kind.ReceiptMismatch.label} session=$id ")).size, 1)
        assertEquals(image(f), corrupted)
      }
      // A receipt finding is emitted between page reads. Move the ledger at exactly that boundary.
      val ledger = new MongoManifestLedger(EmbeddingLedger.namespace)
      val other = config.copy(embedding = config.embedding.copy(revision = "moved-verify-space"))
      var moved = false
      val failure = SearchVerify.reporting { line =>
        if (!moved && line.startsWith(s"search-verify ${SearchVerify.Kind.ReceiptMismatch.label} ")) {
          store.write { unit =>
            val manifest = EmbeddingResolution.declared(other, ledger.current(unit)).manifest
            ledger.on(unit).adopt(manifest, ManifestSource.Declared, unit.now)
          }
          moved = true
        }
      }(command.verify(false, _)).attempt.unsafeRunSync()
      assert(moved)
      assertEquals(failure.left.toOption.collect { case error: DomainError => error.code }, Some("config"))
    }
  }

  test("verify never prepares a pristine or merely bare database") {
    timed("unprepared") { f =>
      val target = settings(f)
      def refused(): Unit = {
        val before = image(f)
        val command = new MongoSearchCommands(target, resolved(target))
        val failure = SearchVerify.reporting(_ => ())(command.verify(true, _)).attempt.unsafeRunSync()
        assertEquals(failure.left.toOption.collect { case error: DomainError => error.code }, Some("migration-required"))
        assertEquals(image(f), before)
      }
      refused()
      f.storage(config).start(ArchiveDeclaration.of(config, IndexProfileCatalog.current(config)), _ => ())
      refused()
    }
  }
}
