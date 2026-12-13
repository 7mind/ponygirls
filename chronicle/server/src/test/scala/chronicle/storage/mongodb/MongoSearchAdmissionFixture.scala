package chronicle.storage.mongodb

import chronicle.*
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import ponygirls.mongodb.{Doc, MongoStore, Query}
import ponygirls.retrieval.mongodb.MongoRetrieval

private[mongodb] final class MongoSearchAdmissionFixture(val fixture: MongoFixture, afterMutation: (String, String) => Unit) {
  private val fence = new AtomicReference[Option[() => Unit]](None)
  private val hooks = MongoSearchUnits.Hooks(afterMutation, () => fence.getAndSet(None).foreach(_()))
  val runtime: MongoStore = fixture.store()
  runtime.direct.prepare()
  MongoRetrieval.initialize(runtime)
  // A joined publication writes the pieces journal; no start ensures its collection yet (the joined start is a
  // later unit), so this fixture does, as MongoPiecesFixture.Case does.
  runtime.direct.ensure(MongoPiecesJournalDocs.collection.name, MongoPiecesJournalDocs.collection.indexes)

  def handle(config: Config): MongoStorage = handle(runtime, config, Limits.production, UnitSeam.none)
  def independent(config: Config): MongoStorage = handle(fixture.store(), config, Limits.production, UnitSeam.none)
  def handle(store: MongoStore, config: Config, limits: Limits, seam: UnitSeam): MongoStorage =
    MongoStorage.withSearchUnits(store, config, IndexProfileCatalog.current(config), limits, seam, hooks, MongoFilePlacement.Native)
  def search(storage: MongoStorage): MongoSearchUnits = storage.searchUnits.getOrElse(sys.error("missing fixture search units"))
  def start(storage: MongoStorage, config: Config, report: String => Unit): Unit =
    storage.start(ArchiveDeclaration.of(config, IndexProfileCatalog.current(config)), report)
  def advanceSource(view: SearchNative.Writing, id: UUID, revision: Int): Unit =
    Check(view.in(Sources.collection.name).update(Query.id(id.toString).filter, Doc("$set" -> Doc("head" -> Doc.int(revision)))),
      "test", "fixture source head was not updated")
  def beforeFence[A](run: => A)(pause: () => Unit): A = {
    require(fence.compareAndSet(None, Some(pause)), "fixture fence already held")
    try run finally fence.set(None)
  }
}
