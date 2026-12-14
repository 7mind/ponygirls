package chronicle.storage.mongodb

import chronicle.*
import java.util.UUID
import ponygirls.retrieval.mongodb.MongoRetrieval

final class MongoPiecesPreparationEnvelopeTest extends munit.FunSuite {
  import PiecesPreparationContract.{Owner, claim, request, rows}
  import PiecesPreparationJournal.{Key, State}

  test("combined publication budget refuses atomically, then admits the exact joined switch") { MongoFixture { fixture =>
    val config = Fixtures.config()
    val catalog = IndexProfileCatalog.current(config)
    val f = new MongoPiecesFixture.Case(fixture, config, catalog)
    val vector = List(1.0, 0.0, 0.0)
    val initial = request(1, None, 0)
    val id = f.archive.ingest(Owner, initial).sessionId
    val first = claim(f, config)
    assert(f.archive.publishProblems(first, rows(first, 0, vector)))
    f.archive.ingest(Owner, request(1, Some(initial.source), 1))
    val second = claim(f, config)
    val payload = rows(second, 0, vector)
    final class Prepared extends RuntimeException
    intercept[Prepared] {
      f.afterCommit(() => {
        val staged = f.staged(second)
        if (f.joined((j, _) => j.latest(Key(id, staged))).exists(_.state == State.Sealed)) throw new Prepared
      })(f.archive.publishProblems(second, payload))
    }
    val candidate = f.staged(second)
    def images = Vector(Sources.collection.name, GenerationDocs.collection.name, Published.collection.name, StagedDocs.collection.name,
      JobDocs.collection.name, Leftovers.collection.name, MongoPiecesJournalDocs.collection.name, MongoRetrieval.Staged)
      .flatMap(collection => fixture.db.rows(collection).map(row => (collection, row.getString("_id").getValue) -> row)).toMap
    def pointers = f.readIndex((pieces, heads) => pieces.manifestHead(id.toString) -> heads.manifestHead(id.toString))
    val before = images
    val prior = pointers
    // five native switch documents, one retired lineage, one journal row, seven reserved Manifest documents, and the
    // prune notice that the switch enqueues for the generation it replaces
    val debit = 15
    val entries = 32 // the receipt replaces both the open-attempt key and the replacement anchor; the notice adds its one key
    val limited = f.opened(config, catalog, UnitBounds(debit - 1, entries))
    val failure = intercept[Throwable](limited.publishProblems(second, payload))
    assertEquals(StorageFailure.classOf(failure), Some(StorageFailureClass.UnitTooLarge))
    assertEquals(images, before)
    assertEquals(pointers, prior)
    val allowed = f.opened(config, catalog, UnitBounds(debit, entries))
    val start = System.nanoTime()
    assert(allowed.publishProblems(second, payload))
    val elapsed = (System.nanoTime() - start) / 1000000L
    val after = images
    val changed = after.iterator.collect { case (key, row) if !before.get(key).contains(row) => row }.toVector
    assertEquals(f.archive.session(Owner, id).view.generationId, Some(candidate))
    assertNotEquals(pointers._1, prior._1)
    assertEquals(pointers._2, prior._2)
    println(s"joined pieces switch: $debit documents / $entries index entries; ${changed.size} changed surviving images, " +
      s"${changed.map(ContentRows.size).sum} BSON bytes, $elapsed ms end-to-end; ${debit - 1} documents refused intact")
  }}
}
