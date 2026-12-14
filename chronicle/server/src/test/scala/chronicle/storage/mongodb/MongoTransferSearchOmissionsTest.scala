package chronicle.storage.mongodb

import chronicle.{SearchPolicy, SessionProjection, PiecesPreparationJournal as J}
import chronicle.storage.transfer.Manifest.*
import java.util.UUID
import ponygirls.mongodb.ServerSuite
import ponygirls.retrieval.{Incarnation, RetrievalLayout}
import ponygirls.retrieval.mongodb.{MongoRetrieval, RetrievalLimits}

final class MongoTransferSearchOmissionsTest extends ServerSuite {
  database.test("a detached jobless receipt keeps its retained ordinal without fictitious attempts") { mongo =>
    val store = mongo.store()
    MongoRetrieval.prepare(store)
    val collection = MongoPiecesJournalDocs.collection
    store.direct.ensure(collection.name, collection.indexes)
    val ns = SessionProjection.piecesNamespace
    val retrieval = new MongoRetrieval(ns, None, SearchPolicy.candidatesPerLeg, None, RetrievalLimits.production, RetrievalLayout.Manifest)
    val session = UUID.randomUUID()
    val candidate = UUID.randomUUID()
    val key = J.Key(session, candidate)
    val previous = IndexLife(Incarnation.Initial.epoch, true)
    val remaining = IndexLife(Incarnation.Initial.epoch + 1L, false)
    val record: Record.IndexOmission = Record.IndexOmission(ns, session, candidate, 17, OmissionBinding(PreparationOrigin.PublishedFill, "owner",
      RevisionId(session, 1), UUID.randomUUID(), "prior profile", 11L, 7L, Some(candidate), 3, None), Omission.Count,
      OmissionReceipt(Some(Detached(previous, None)), remaining))
    val reopen = () => mongo.store()
    // The expectation's promotion establishes the life; the omission's promotion finds it and neither opens nor detaches it.
    store.write { unit => MongoTransferSearchLives.establish(unit, retrieval, session, MongoTransferSearchOmissions.life(record.receipt.remaining),
      MongoTransferSearchPiecesRows.expectation(session)) }
    store.write { unit => MongoRetrieval.joint(unit, Vector(retrieval)) { views =>
      MongoTransferSearchOmissions.promote(unit, views.head, record)
    }}
    reopen().read { unit =>
      val history = SearchNative.reading(unit)(MongoPiecesJournal.read(_).history(key))
      val reads = retrieval.reads(unit)
      assertEquals(history.map(_.number), Vector(record.attempt))
      assertEquals(MongoTransferSearchOmissions.product(unit, history.head), record)
      assertEquals(MongoTransferSearchOmissions.life(reads.incarnation(session.toString)), remaining)
      assertEquals(reads.manifestHead(session.toString), None)
    }
  }
}
