package haystack.storage.mongodb

import cats.effect.IO
import haystack.domain.{Fault, QualifiedId}
import haystack.retrieval.ProjectionPolicy
import haystack.storage.{ExportView, HaystackStorage, ImportFence, IndexManifests, PieceBounds, StoreExport, StoreImport}
import java.time.Clock
import ponygirls.auth.{IdentityHistory, IndexingPolicy, IndexingService}
import ponygirls.auth.mongodb.{MongoAccountStorage, MongoAccounts}
import ponygirls.mongodb.{Doc, MongoStore, ReadUnit, Stored, WriteUnit}
import ponygirls.retrieval.{AdoptedManifest, ManifestLedger, RetrievalProfile, RetrievalStore}
import ponygirls.retrieval.mongodb.{MongoManifestLedger, MongoRetrieval, RetrievalLimits}

/** A database dedicated to Haystack. The account, retrieval and service layouts are prepared before serving;
  * requests and the worker share the same MongoStore, and all their units see the same commit history. */
final class MongoStorage(store: MongoStore, policy: ProjectionPolicy, retrieval: MongoRetrieval, indexing: Option[IndexingPolicy], clock: Clock, origin: String)
    extends HaystackStorage with IndexManifests with StoreImport with StoreExport {
  import Documents.*
  import MongoStorage.*

  val items: MongoItemRepository = new MongoItemRepository(store, Some(policy -> retrieval), indexing)
  val accounts: MongoAccountStorage = new MongoAccountStorage(store, clock, (unit, fingerprints) => new IdentityHistory {
    def retained(username: String): Boolean = fingerprints.retained(username) || unit.in(Identities).get(identityKey(username)).exists { row =>
      if (Stored(Identities, row).text("name") != username) broken("retained identity")
      true
    }
  })
  val index: RetrievalStore = retrieval.units(store)
  val background: RetrievalStore = index
  private val ledger = new MongoManifestLedger(HaystackStorage.IndexNamespace)
  private val transfer = new MongoImport(store, items)
  export transfer.{importState, beginImport, importRevisions, importWrites, importAccounts, completeImport, retireImport}
  override def completeVerifiedImport(sequence: Long, fence: ImportFence): IO[Unit] = transfer.completeVerifiedImport(sequence, fence)


  def migrate(activityProjectId: String): IO[Unit] = IO.blocking {
    QualifiedId.encodeComponent(activityProjectId)
    prepare(store)
    def check(unit: ReadUnit): Unit = {
      checkLayout(unit)
      value(unit, ActivityKey).foreach { activity =>
        if (activity != activityProjectId) throw Fault("config", "activity namespace mismatch")
      }
    }
    MongoAccounts.prepareCollections(store)
    MongoRetrieval.prepareCollections(store)
    store.write { unit =>
      check(unit)
      MongoAccounts.initializeLayout(unit)
      MongoRetrieval.initialize(unit)
      if (value(unit, LayoutKey).isEmpty) set(unit, LayoutKey, LayoutText)
      if (value(unit, ActivityKey).isEmpty) set(unit, ActivityKey, activityProjectId)
    }
  }
  def saved: IO[Option[AdoptedManifest]] = IO.blocking(store.read(ledger.current))
  def openIndex(record: ManifestLedger => Unit): IO[IO[Unit]] = items.openProjection { unit =>
    checkLayout(unit)
    record(ledger.on(unit))
  }
  def initializeProjection: IO[Unit] = openIndex(_ => ()).flatten
  def exporting[A](bounds: PieceBounds)(work: ExportView => IO[A]): IO[A] = MongoReadBack.open(store, bounds, origin)(work)
}

object MongoStorage {
  import Documents.*
  private[mongodb] val LayoutKey = "layout"
  private[storage] val ActivityKey = "activity-project"
  private[mongodb] val LayoutVersion = 1
  private[mongodb] val ImportingLayout = s"$LayoutVersion/importing"
  private[mongodb] val RetiredLayout = s"$LayoutVersion/retired"
  private[mongodb] val Numbered = "([0-9]{1,9})(/importing|/retired)?".r
  private val SafeOrigin = "[A-Za-z0-9._:/-]{1,200}"

  def apply(store: MongoStore, policy: ProjectionPolicy, profile: Option[RetrievalProfile], indexing: IndexingPolicy, origin: String): MongoStorage =
    new MongoStorage(store, policy, index(profile, indexing), Some(indexing), Clock.systemUTC(), origin)
  def index(profile: Option[RetrievalProfile], indexing: IndexingPolicy): MongoRetrieval =
    new MongoRetrieval(HaystackStorage.IndexNamespace, profile, MongoRetrieval.CandidatesPerLeg,
      Some(MongoAccounts.preferenceDocuments(IndexingService.Haystack, indexing)), RetrievalLimits.production)

  private[storage] def prepare(store: MongoStore): Unit = {
    store.direct.prepare()
    Collections.foreach(store.direct.ensure(_, Nil))
  }
  private[storage] def value(unit: ReadUnit, key: String): Option[String] = unit.in(Metadata).get(key).map(Stored(Metadata, _).text("value"))
  private[mongodb] def set(unit: WriteUnit, key: String, value: String): Unit = write(unit, Metadata, Doc("_id" -> text(key), "value" -> text(value)))
  private[mongodb] def retired(layout: String): Boolean = layout match {
    case Numbered(_, "/retired") => true
    case _ => false
  }
  private def checkLayout(unit: ReadUnit): Unit = value(unit, LayoutKey) match {
    case None | Some(LayoutText) => ()
    case Some(ImportingLayout) => throw Fault("config", StoreImport.UnfinishedText)
    case Some(layout) if retired(layout) =>
      val origin = value(unit, RetiredOriginKey).filter(_.matches(SafeOrigin))
      throw Fault("config", origin.fold(UnknownLayout)(StoreImport.retiredText))
    case _ => throw Fault("config", UnknownLayout)
  }
  private[mongodb] val LayoutText = LayoutVersion.toString
  private val UnknownLayout = "unknown database migration"
  private[mongodb] val RetiredOriginKey = "retired-origin"
}
