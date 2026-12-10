package blabber.storage.mongodb

import blabber.auth.{BlabberAuth, DeclaredIdRecords, Standing}
import blabber.domain.ConfigFault
import blabber.retrieval.{ProjectionPolicy, SearchIndex}
import blabber.storage.{BlabberStorage, ChatStore, ModelMeasurements, StoreOpening}
import cats.effect.IO
import java.time.Clock
import ponygirls.auth.{DeclaredInstallation, IdentityHistory, IndexingPolicy, IndexingService}
import ponygirls.auth.mongodb.{MongoAccounts, MongoAccountStorage}
import ponygirls.mongodb.{Doc, MongoStore, Query, ReadUnit, Stored, WriteUnit}
import ponygirls.retrieval.{AdoptedManifest, EmbeddingSpace, ManifestLedger, RetrievalProfile, RetrievalStore}
import ponygirls.retrieval.mongodb.{MongoManifestLedger, MongoRetrieval, RetrievalLimits}

/** Chat, accounts, and search all share the snapshot and commit fence of the same store. */
final class MongoBlabberStorage(store: MongoStore, retrieval: MongoRetrieval, standing: Standing, clock: Clock) extends BlabberStorage {
  import MongoBlabberStorage.*
  val accounts: MongoAccountStorage = new MongoAccountStorage(store, clock, identities)
  def declared(check: (DeclaredIdRecords, BlabberAuth) => Unit): DeclaredInstallation[BlabberAuth] =
    accounts.checked[BlabberAuth]((view, s) => check(new DeclaredRows(view), s))
  def declaredIds: IO[Map[String, Boolean]] = IO.blocking(store.read(recorded))
  val chat: ChatStore = new MongoChatStore(store, retrieval, view => captured => MongoAccounts.reading(view, clock)(standing.in(_).of(captured)))
  val background: ChatStore = chat
  val index: Option[RetrievalStore] = Option.when(retrieval.profile.nonEmpty)(retrieval.units(store))
  val models: Option[ModelMeasurements] = None

  def migrate: IO[Unit] = migrate(_ => ())
  def migrate(record: ManifestLedger => Unit): IO[Unit] = IO.blocking {
    prepare(store)
    store.write { view =>
      MongoTransfer.requireServable(view)
      initialize(view)
      MongoAccounts.initializeLayout(view)
      MongoRetrieval.initialize(view)
      record(ledger.on(view))
    }
  }
}
object MongoBlabberStorage {
  import ChatDocuments.{Layouts, Messages, ParticipantCounter, Participants, Rooms}
  private[mongodb] val Declared = "blabber_declared_ids"
  private val LayoutId = "layout"
  private val LayoutVersion = 1
  private[mongodb] val FirstParticipant = 1L
  private[mongodb] val ledger = new MongoManifestLedger(SearchIndex.Namespace)

  def apply(store: MongoStore, policy: ProjectionPolicy, space: Option[EmbeddingSpace], indexing: IndexingPolicy, standing: Standing): MongoBlabberStorage =
    new MongoBlabberStorage(store, index(policy, space, indexing), standing, Clock.systemUTC())

  def index(policy: ProjectionPolicy, space: Option[EmbeddingSpace], indexing: IndexingPolicy): MongoRetrieval =
    new MongoRetrieval(SearchIndex.Namespace, space.map(RetrievalProfile(_, policy.id)), MongoRetrieval.CandidatesPerLeg,
      Some(MongoAccounts.preferenceDocuments(IndexingService.Blabber, indexing)), RetrievalLimits.production)

  def opening(store: MongoStore, policy: ProjectionPolicy, indexing: IndexingPolicy, standing: Standing): StoreOpening = new StoreOpening {
    def unprofiled: IO[BlabberStorage] = {
      val built = MongoBlabberStorage(store, policy, None, indexing, standing)
      built.migrate.as(built)
    }
    def saved: IO[Option[AdoptedManifest]] = IO.blocking(store.read(ledger.current))
    def profiled(space: EmbeddingSpace, record: ManifestLedger => Unit): IO[BlabberStorage] = {
      val built = MongoBlabberStorage(store, policy, Some(space), indexing, standing)
      built.migrate(record).as(built)
    }
  }

  private[mongodb] def prepare(store: MongoStore): Unit = {
    store.direct.prepare()
    MongoChatStore.Collections.foreach((name, indexes) => store.direct.ensure(name, indexes))
    store.direct.ensure(Declared, Nil)
    MongoAccounts.prepareCollections(store)
    MongoRetrieval.prepareCollections(store)
  }

  private[mongodb] def writeLayout(view: WriteUnit): Unit = {
    view.admit(1, 1)
    view.in(Layouts).insert(Doc("_id" -> Doc.text(LayoutId), "version" -> Doc.int(LayoutVersion)))
  }

  private def initialize(view: WriteUnit): Unit = {
    val layouts = view.in(Layouts)
    layouts.get(LayoutId) match {
      case None =>
        if (layouts.get(ParticipantCounter).nonEmpty || List(Rooms, Participants, Messages).exists(name => view.in(name).first(Query.all).nonEmpty))
          throw ConfigFault("the chat layout is missing for existing chat data")
        writeLayout(view)
        view.admit(1, 1)
        layouts.insert(Doc("_id" -> Doc.text(ParticipantCounter), "next" -> Doc.long(FirstParticipant)))
      case Some(doc) =>
        if (Stored(Layouts, doc).int("version") != LayoutVersion) throw ConfigFault("the chat rows are of another layout")
        val counter = layouts.get(ParticipantCounter).getOrElse(throw new IllegalStateException("store invariant: missing participant counter"))
        if (Stored(Layouts, counter).long("next") < FirstParticipant) throw new IllegalStateException("store invariant: invalid participant counter")
    }
  }

  private def identities(view: ReadUnit, fingerprints: IdentityHistory): IdentityHistory =
    id => fingerprints.retained(id) || MongoChatStore.names(view, id)

  private def recorded(view: ReadUnit): Map[String, Boolean] =
    view.in(Declared).all(Query.all).map { doc =>
      val row = Stored(Declared, doc)
      row.id -> row.flag("removed")
    }.toMap

  private final class DeclaredRows(view: WriteUnit) extends DeclaredIdRecords {
    def recorded: Map[String, Boolean] = MongoBlabberStorage.recorded(view)
    def ownsChatData(id: String): Boolean = MongoChatStore.names(view, id)
    def install(id: String): Unit = {
      val rows = view.in(Declared)
      if (rows.get(id).nonEmpty) throw new IllegalStateException("store invariant: a declared id is recorded once")
      view.admit(1, 1)
      rows.insert(document(id, removed = false))
    }
    def reinstate(id: String): Unit = change(id, removed = false)
    def remove(id: String): Unit = change(id, removed = true)
    private def document(id: String, removed: Boolean) = Doc("_id" -> Doc.text(id), "removed" -> Doc.flag(removed))
    private def change(id: String, removed: Boolean): Unit = {
      val rows = view.in(Declared)
      if (rows.get(id).nonEmpty) {
        view.admit(1, 1)
        rows.put(document(id, removed))
      }
    }
  }
}
