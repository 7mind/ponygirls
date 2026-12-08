package ponygirls.retrieval.mongodb

import java.time.Instant
import java.util.concurrent.{CountDownLatch, Executors, Future, TimeUnit}
import org.bson.BsonDocument
import ponygirls.mongodb.{Doc, MongoFailure, MongoStore, ServerSuite, Stored, TestDatabase}
import ponygirls.retrieval.*
import ponygirls.storage.{StorageFailure, StorageFailureClass}

/** What only this store has of the ledger of adopted manifests (`MongoManifestLedger`; its contract is
  * `ManifestLedgerContractTest`, on four stores): the documents it writes, units of two stores that adopt at once, a
  * unit that adopts nothing, and a document that `adopt` did not write. Each case has a database of its own. */
final class MongoManifestLedgerSuite extends ServerSuite {
  import ManifestSource.{Declared, Reported}
  private val details = ManifestDetails("Controlled model", "a" * 64, "controlled-runtime 1.0", "float32", "mean", 512, 8, List(8, 4, 2))
  private def revision(n: Int): EmbeddingManifest = EmbeddingManifest(EmbeddingSpace("controlled-fixture", s"immutable-v$n", 4, false, "query: ", "document: ", "cosine"), Some(details))
  private val start = Instant.parse("2026-12-05T10:00:00.000001Z")
  private val ledger = new MongoManifestLedger("ledger")
  private val prefix = Keys.base64("ledger") + "/"
  /** A store on the case's database with the library's collections. */
  private def opened(db: TestDatabase): MongoStore = { val store = db.store(); MongoRetrieval.prepare(store); store }
  private def held(store: MongoStore): (Option[AdoptedManifest], List[AdoptedManifest]) = store.read(unit => (ledger.current(unit), ledger.history(unit, ManifestLedger.MaxHistory)))
  private def background[A](work: => A): Future[A] = {
    val executor = Executors.newSingleThreadExecutor()
    try executor.submit(() => work) finally executor.shutdown()
  }
  private def failureClass(work: => Any): Option[StorageFailureClass] = try { work; None } catch { case failure: StorageFailure => Some(failure.failureClass) }

  database.test("an adoption is one document: under the namespace's key and its place from 1 in nineteen digits, with the manifest's compact document, its id, its source and its time in microseconds; a ledger of another namespace whose name begins the same has documents of its own; current and history read in a unit that only reads") { db =>
    val store = opened(db)
    val (one, two) = store.write { unit => val view = ledger.on(unit); (view.adopt(revision(1), Reported, start), view.adopt(revision(2), Declared, start.plusNanos(1999))) }
    val beside = new MongoManifestLedger("ledger-beside")
    store.write(beside.on(_).adopt(revision(3), Reported, start))
    val documents = db.rows(MongoRetrieval.Manifests).map(Stored(MongoRetrieval.Manifests, _)).filter(_.id.startsWith(prefix))
    assertEquals(documents.map(_.id), Vector(prefix + "0000000000000000001", prefix + "0000000000000000002"))
    assertEquals(documents.map(document => (document.text("id"), document.text("document"), document.text("source"), document.long("at"))),
      Vector((revision(1).id, revision(1).json.noSpaces, "reported", start.getEpochSecond * 1000000L + 1), (revision(2).id, revision(2).json.noSpaces, "declared", start.getEpochSecond * 1000000L + 2)))
    assertEquals(documents.map(_.document.keySet.size), Vector(5, 5))
    assertEquals(two.adoptedAt, start.plusNanos(1000))
    assertEquals(held(store), (Some(two), List(two, one)))
    assertEquals(store.read(unit => (beside.current(unit).map(_.manifest), beside.history(unit, 10).size)), (Some(revision(3)), 1))
    assertEquals(store.read(unit => ledger.history(unit, 1)), List(two))
    assertEquals(intercept[RetrievalError](store.read(unit => ledger.history(unit, 0))).code, "invalid")
  }

  database.test("a unit that adopts nothing sends no write and moves no head: the current adoption's manifest again, a read of the current adoption and of the history; and an adoption moves the head by one") { db =>
    val store = opened(db)
    val adopted = store.write(ledger.on(_).adopt(revision(1), Reported, start))
    val head = store.read(_.head)
    assertEquals(store.write { unit => val view = ledger.on(unit); (view.adopt(revision(1).copy(details = None), Declared, start.plusSeconds(1)), view.current, view.history(5), unit.wrote) },
      (adopted, Some(adopted), List(adopted), false))
    assertEquals(store.read(_.head), head)
    store.write(ledger.on(_).adopt(revision(2), Reported, start.plusSeconds(2)))
    assertEquals(store.read(_.head), head + 1)
  }

  database.test("of two stores' units that adopt at once the one that ends later is refused conflict-with-writer and nothing of it exists, whichever wrote first; made again it reads what the other left and adopts after it") { db =>
    val (one, other) = (opened(db), db.store())
    // The first store's unit reads the ledger and waits; the second adopts and ends; the first then adopts at a place that is taken.
    val (read, proceed) = (new CountDownLatch(1), new CountDownLatch(1))
    val late = background(failureClass(one.write { unit =>
      val view = ledger.on(unit)
      assertEquals(view.current, None)
      read.countDown()
      assert(proceed.await(30, TimeUnit.SECONDS))
      view.adopt(revision(1), Reported, start)
    }))
    assert(read.await(30, TimeUnit.SECONDS))
    val first = other.write(ledger.on(_).adopt(revision(2), Reported, start.plusSeconds(1)))
    proceed.countDown()
    assertEquals(late.get(30, TimeUnit.SECONDS), Some(StorageFailureClass.ConflictWithWriter))
    assertEquals(held(one), (Some(first), List(first)))
    val second = one.write(ledger.on(_).adopt(revision(1), Reported, start.plusSeconds(2)))
    assertEquals(held(other), (Some(second), List(second, first)))
    // The first store's unit has adopted and is open; the second's adoption meets its document and is refused at once; the first ends well.
    val (written, release) = (new CountDownLatch(1), new CountDownLatch(1))
    val open = background(one.write { unit =>
      val adopted = ledger.on(unit).adopt(revision(3), Reported, start.plusSeconds(3))
      written.countDown()
      assert(release.await(30, TimeUnit.SECONDS))
      adopted
    })
    assert(written.await(30, TimeUnit.SECONDS))
    assertEquals(failureClass(other.write(ledger.on(_).adopt(revision(4), Reported, start.plusSeconds(4)))), Some(StorageFailureClass.ConflictWithWriter))
    release.countDown()
    val third = open.get(30, TimeUnit.SECONDS)
    assertEquals(held(other), (Some(third), List(third, second, first)))
    val fourth = other.write(ledger.on(_).adopt(revision(4), Reported, start.plusSeconds(4)))
    assertEquals(held(one), (Some(fourth), List(fourth, third, second, first)))
    assertEquals(db.rows(MongoRetrieval.Manifests).map(Stored(MongoRetrieval.Manifests, _).id), (1 to 4).map(place => prefix + f"$place%019d").toVector)
  }

  database.test("a document that adopt did not write fails the call that reads it stored-row, and is neither left out nor written over: a text that is not its manifest's compact document, another id than its document's, an unknown source, an _id that names no place, a missing field; history fails only where it reads the document") { db =>
    val store = opened(db)
    store.write(ledger.on(_).adopt(revision(1), Reported, start))
    val second = store.write(ledger.on(_).adopt(revision(2), Reported, start.plusSeconds(1)))
    def kind(work: => Any): Option[MongoFailure.Kind] = try { work; None } catch { case failure: MongoFailure => Some(failure.kind) }
    val manifests = MongoRetrieval.Manifests
    val last = prefix + "0000000000000000002"
    val written = store.read(_.in(manifests).get(last)).get
    /** The documents of the namespace after the first one are taken away, and `document` is put in their place. */
    def replaced(document: BsonDocument): Unit = store.write { unit =>
      unit.in(manifests).deleteAll(Doc("_id" -> Doc("$gt" -> Doc.text(prefix + "0000000000000000001"), "$lt" -> Doc.text(prefix + "~"))))
      unit.in(manifests).insert(document)
    }
    val spaced = revision(2).json.spaces2
    val changes = List[(String, BsonDocument => BsonDocument)](
      "a document with spaces" -> (_.append("document", Doc.text(spaced))),
      "no manifest" -> (_.append("document", Doc.text("{}"))),
      "another manifest's document" -> (_.append("document", Doc.text(revision(5).json.noSpaces))),
      "another id" -> (_.append("id", Doc.text(revision(5).id))),
      "an unknown source" -> (_.append("source", Doc.text("guessed"))),
      "a time that is no number of microseconds" -> (_.append("at", Doc.text("2026-12-05T10:00:01Z"))),
      "a missing source" -> { document => document.remove("source"); document },
      "a place of fewer digits" -> (_.append("_id", Doc.text(prefix + "2"))),
      "a place that is no number" -> (_.append("_id", Doc.text(prefix + "000000000000000000x"))))
    changes.foreach { (what, change) =>
      replaced(change(written.clone()))
      val before = db.rows(manifests)
      assertEquals(kind(store.read(ledger.current)), Some(MongoFailure.Kind.StoredRow), what)
      assertEquals(kind(store.read(ledger.history(_, 2))), Some(MongoFailure.Kind.StoredRow), what)
      assertEquals(kind(store.write(ledger.on(_).adopt(revision(3), Reported, start.plusSeconds(2)))), Some(MongoFailure.Kind.StoredRow), what)
      assertEquals(kind(store.write(ledger.on(_).adopt(revision(2), Reported, start.plusSeconds(2)))), Some(MongoFailure.Kind.StoredRow), what)
      assertEquals(db.rows(manifests), before, what)
    }
    // The document as adopt wrote it is read again; a foreign document below the last one fails only the history that reaches it.
    replaced(written)
    store.write(unit => unit.in(manifests).put(unit.in(manifests).get(prefix + "0000000000000000001").get.append("source", Doc.text("guessed"))))
    assertEquals(store.read(unit => (ledger.current(unit), ledger.history(unit, 1))), (Some(second), List(second)))
    assertEquals(kind(store.read(ledger.history(_, 2))), Some(MongoFailure.Kind.StoredRow))
  }
}
