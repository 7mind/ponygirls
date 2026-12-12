package ponygirls.retrieval.mongodb

import cats.effect.IO
import java.time.Instant
import java.util.concurrent.atomic.AtomicInteger
import org.bson.{BsonDocument, BsonNull}
import ponygirls.auth.{IndexingChoice, IndexingPolicy, IndexingPreference}
import ponygirls.mongodb.{Doc, MongoStore, OwnedMongo, Query, ReadUnit, Stored, TestDatabase, WriteUnit}
import ponygirls.retrieval.{CandidatePolicy, IndexProbe, ManifestLedgerStore, RetrievalChecks, RetrievalProfile, RetrievalStore, RetrievalUnit}
import ponygirls.retrieval.contract.{Backend, BackendSuite, LedgerBackend, ManifestCapabilities}
import ponygirls.storage.{StorageFailure, StorageFailureClass}
import scala.concurrent.duration.*

/** The accounts' indexing preferences as the cases keep them in the test's database: the stand-in of the account
  * adapter, which no library has on MongoDB. One document for an account that made a choice, as
  * [[PreferenceDocuments]] states them: `choice` and `override`, each a boolean or null, and `epoch`, which advances
  * as `IndexingPreferenceSql` advances it. */
private[mongodb] object TestPreferences {
  val Collection = "test_indexing_preferences"
  val Prefix = "preference/"
  /** The SHA-256 of the account's id in hexadecimal digits, as `IndexingPreferenceSql.ownerKey` is. */
  def key(owner: String): String = RetrievalChecks.hash(owner)
  def documents(policy: IndexingPolicy): PreferenceDocuments = PreferenceDocuments(Collection, Prefix, key, policy.defaultEnabled)
  private def flag(choice: IndexingChoice) = choice.setting.fold(BsonNull.VALUE)(Doc.flag)
  private def choice(setting: Option[Boolean]): IndexingChoice = IndexingChoice.values.find(_.setting == setting).get
  /** Changes the account's preference in the caller's unit: nothing where `select` leaves it as it is; else the
    * epoch advances exactly when the change turns the account's effective indexing on or off under `policy`. The
    * one document is declared to the unit, as an adapter declares what it writes. */
  def change(unit: WriteUnit, policy: IndexingPolicy, owner: String)(select: IndexingPreference => IndexingPreference): Unit = {
    val id = Prefix + key(owner)
    val before = unit.in(Collection).get(id).map(Stored(Collection, _)).fold(IndexingPreference.inherited) { held =>
      IndexingPreference(choice(Fields.flag(held, "choice")), choice(Fields.flag(held, "override")), held.long("epoch"))
    }
    val requested = select(before)
    if (before != requested) {
      val epoch = if (before.enabled(policy) == requested.enabled(policy)) before.epoch else before.epoch + 1
      unit.admit(1L, 1L)
      unit.in(Collection).put(Doc("_id" -> Doc.text(id), "choice" -> flag(requested.choice), "override" -> flag(requested.overrideChoice), "epoch" -> Doc.long(epoch)))
    }
  }
  def choose(unit: WriteUnit, policy: IndexingPolicy, owner: String, chosen: IndexingChoice): Unit = change(unit, policy, owner)(_.copy(choice = chosen))
}

/** MongoDB through `MongoRetrieval`: one store over a database of the owned server, a unit of the store for each unit
  * of work. Every index of the backend shares the database's collections, as the namespaces of a service do. */
private[mongodb] final class MongoBackend(val db: TestDatabase, val store: MongoStore) extends Backend {
  def manifestCapabilities: ManifestCapabilities = MongoBackend.capabilities
  override def manifestFixture(profile: RetrievalProfile, window: Int, initial: ponygirls.retrieval.contract.ManifestCallerRows): ponygirls.retrieval.contract.ManifestFixture = {
    adapter("manifest-preparation", Some(profile), window, None)
    new MongoStagedFixture(store, profile, window, initial)
  }
  import MongoRetrieval.{Chunks, Sources, Vectors}
  private var prepared = false
  /** The adapter itself, over a database that is laid out. */
  def adapter(namespace: String, profile: Option[RetrievalProfile], candidatesPerLeg: Int, policy: Option[IndexingPolicy], limits: RetrievalLimits): MongoRetrieval = {
    synchronized {
      if (!prepared) {
        MongoRetrieval.prepare(store)
        store.direct.ensure(TestPreferences.Collection, Nil)
        prepared = true
      }
    }
    new MongoRetrieval(namespace, profile, candidatesPerLeg, policy.map(TestPreferences.documents), limits)
  }
  def adapter(namespace: String, profile: Option[RetrievalProfile], candidatesPerLeg: Int, policy: Option[IndexingPolicy]): MongoRetrieval =
    adapter(namespace, profile, candidatesPerLeg, policy, RetrievalLimits.production)
  def index(namespace: String, profile: Option[RetrievalProfile], candidatesPerLeg: Int, policy: Option[IndexingPolicy]): RetrievalStore =
    adapter(namespace, profile, candidatesPerLeg, policy).units(store)
  override def admissionManifest(namespace: String): RetrievalStore =
    new MongoRetrieval(namespace, None, CandidatePolicy.candidatesPerLeg, None, RetrievalLimits.production,
      ponygirls.retrieval.RetrievalLayout.Manifest).units(store)
  def choose(policy: IndexingPolicy, owner: String, choice: IndexingChoice): Unit = store.write(TestPreferences.choose(_, policy, owner, choice))
  def probe(namespace: String, profile: Option[RetrievalProfile], policy: Option[IndexingPolicy], clock: IO[Instant], deadline: FiniteDuration): IndexProbe =
    adapter(namespace, profile, CandidatePolicy.candidatesPerLeg, policy).probe(store, clock, deadline)
  def replaceRuleDigest(namespace: String,from: String,to: String): Boolean = store.write { unit =>
    val id="rule/" + Keys.base64(namespace)
    val layouts=unit.in(MongoRetrieval.Layouts)
    if(layouts.get(id).isEmpty) false else {
      unit.admit(1L,1L)
      layouts.updateAll(Doc("_id" -> Doc.text(id),"spec_sha256" -> Doc.text(from)),Doc("$set" -> Doc("spec_sha256" -> Doc.text(to))))==1L
    }
  }
  override def omitPublishedVector(namespace: String, source: String, ordinal: Int): Unit = store.write { unit =>
    val sourceKey = Keys.source(Keys.base64(namespace), source)
    val held = Stored(Sources, unit.in(Sources).get(sourceKey).get)
    val pub = PubDoc.of(held.nested("pub"))
    val key = Keys.vectorPage(pub.job, Keys.firstOf(ordinal))
    val vectors = unit.in(Vectors)
    unit.admit(1L, 1L)
    val filter = Doc("_id" -> Doc.text(key), "held.n" -> Doc.int(ordinal))
    val change = Doc("$pull" -> Doc("held" -> Doc("n" -> Doc.int(ordinal))))
    munit.Assertions.assertEquals(vectors.updateAll(filter, change), 1L)
  }
  /** One unit that sets the lease of every claimed job of the namespace a second into the past of the store's clock.
    * A claimed job stays in its queue, so no document's `queue` changes. */
  def endLeases(namespace: String): Unit = store.write { unit =>
    unit.in(Sources).updateAll(Doc("ns" -> Doc.text(Keys.base64(namespace)), "job.state" -> Doc.text(JobState.Running.code)),
      Doc("$set" -> Doc("job.lease" -> Doc.long(Doc.micros(unit.now) - MongoBackend.PastMicros))))
    ()
  }

  /** Makes the calls of `work` in one unit, through one view of `adapter`, and holds that together they have the
    * library declare exactly `documents` documents and `entries` index entries to the unit: what they write or, where
    * that is more, the room that the largest source they project needs. A unit in which the caller has declared all
    * of the store's bound of a unit but that much admits them; one in which it has declared one document more, or
    * one index entry more, is refused `unit-too-large` and moves no head. Answers whether the unit that was kept
    * sent a write, and the bytes the library counted in it. */
  def counted(adapter: MongoRetrieval, documents: Long, entries: Long)(work: RetrievalUnit => Any): (Boolean, Long) = {
    val (wrote, bytes, _) = declaring(adapter, documents, entries)(work)
    (wrote, bytes)
  }
  /** [[counted]], answering the documents and the index entries that the library counted as written and deleted in
    * the unit that was kept: no more than it declared, and less where a projection asked for the room of its source. */
  def writing(adapter: MongoRetrieval, documents: Long, entries: Long)(work: RetrievalUnit => Any): (Long, Long) = declaring(adapter, documents, entries)(work)._3
  private def declaring(adapter: MongoRetrieval, documents: Long, entries: Long)(work: RetrievalUnit => Any): (Boolean, Long, (Long, Long)) = {
    val (most, mostEntries) = (store.limits.unitDocuments.toLong, store.limits.unitIndexEntries.toLong)
    def beside(declared: (Long, Long)): (Boolean, Long, (Long, Long)) = store.write { unit =>
      unit.admit(declared._1, declared._2)
      work(adapter.on(unit))
      (unit.wrote, UnitCounts.bytes(unit), UnitCounts.written(unit))
    }
    val head = store.read(_.head)
    List((most - documents + 1, mostEntries - entries), (most - documents, mostEntries - entries + 1)).foreach { declared =>
      munit.Assertions.assertEquals(munit.Assertions.intercept[StorageFailure](beside(declared)).failureClass, StorageFailureClass.UnitTooLarge, s"with $declared declared beside")
      munit.Assertions.assertEquals(store.read(_.head), head, "a refused unit moves no head")
    }
    beside((most - documents, mostEntries - entries))
  }

  private def ordered: Query = Query.all.sorted(Doc("_id" -> Doc.int(1)))
  private def documents(unit: ReadUnit, namespace: String): Vector[BsonDocument] = unit.in(Sources).all(Query(Doc("ns" -> Doc.text(Keys.base64(namespace)))).sorted(Doc("_id" -> Doc.int(1))))
  private def pages(unit: ReadUnit, collection: String, keys: Set[String]): Vector[BsonDocument] =
    unit.in(collection).all(Query(Doc("_id" -> Doc("$in" -> Doc.texts(keys.toVector.sorted)))).sorted(Doc("_id" -> Doc.int(1))))
  /** The head of the store and, at that state, the namespace's source documents with the pages they name: a unit
    * that wrote anything moved the head, and one that wrote a document of the namespace changed one here. */
  def held(namespace: String): AnyRef = store.read { unit =>
    val found = documents(unit, namespace)
    val sources = found.map(document => SourceDoc.of(Stored(Sources, document)))
    (unit.head, found, pages(unit, Chunks, sources.flatMap(_.chunkPages).toSet), pages(unit, Vectors, sources.flatMap(_.vectorPages).toSet))
  }
  /** The sources of the namespace by their ids, in the order of their keys. */
  def sources(namespace: String): Vector[(String, SourceDoc)] = store.read { unit =>
    documents(unit, namespace).map { document => val stored = Stored(Sources, document); Keys.id(Keys.base64(namespace), stored.id) -> SourceDoc.of(stored) }
  }
  /** The document of the source, where the index holds one: none after a purge. */
  def document(namespace: String, id: String): Option[BsonDocument] = store.read(_.in(Sources).get(Keys.source(Keys.base64(namespace), id)))
  /** The texts of the chunks of a head, in the order of the source, the parts of a cut chunk joined. */
  def bodies(head: Head): Vector[String] = store.read { unit =>
    val found = pages(unit, Chunks, head.pages.toSet).map(document => Stored(Chunks, document)).map(page => page.id -> Fields.documents(page, "pieces")).toMap
    ChunkPages.chunks(head.pages.flatMap(found)).map(_._2.text)
  }

  /** At one state of the store, of every namespace of the database: every page of chunks and of vectors is named by a
    * source's document, every named page of chunks exists, and each document's `queue` is what its job and scope
    * imply. A call that left a page behind, a head without a page, or a job out of its queue, fails here. */
  def consistent(): Unit = if (synchronized(prepared)) store.read { unit =>
    val sources = unit.in(Sources).all(ordered).map(Stored(Sources, _))
    val documents = sources.map(SourceDoc.of)
    def keys(collection: String): Set[String] = unit.in(collection).all(Query.all.projected(Doc("_id" -> Doc.int(1)))).map(Stored(collection, _).id).toSet
    val (chunks, vectors) = (keys(Chunks), keys(Vectors))
    val (namedChunks, namedVectors) = (documents.flatMap(_.chunkPages).toSet, documents.flatMap(_.vectorPages).toSet)
    munit.Assertions.assertEquals(chunks -- namedChunks, Set.empty[String], "a page of chunks that no source's document names")
    munit.Assertions.assertEquals(namedChunks -- chunks, Set.empty[String], "a named page of chunks that does not exist")
    munit.Assertions.assertEquals(vectors -- namedVectors, Set.empty[String], "a page of vectors that no source's document names")
    sources.zip(documents).foreach((stored, document) => munit.Assertions.assertEquals(stored.textOption("queue"), document.queue, s"the queue of the source under ${stored.id}"))
  }
}
private[mongodb] object MongoBackend {
  val capabilities: ManifestCapabilities = ManifestCapabilities(stagedVersions = true, carriedRanges = true, e13 = true, raisedPieceLimit = true, collectionBacklog = true)
  private val PastMicros = 1000000L
}

/** The cases of a contract suite on MongoDB: one database of the owned server and one store for the suite, a
  * namespace of its own for each fixture. Without the owned server's environment every case fails. */
private[mongodb] trait OnMongo extends BackendSuite {
  override protected def admissionReadback: Boolean = true
  override protected def unbuiltRestoreDoomsJoint: Boolean = true
  override protected def manifestCapabilities: ManifestCapabilities = MongoBackend.capabilities
  private var opened = Option.empty[MongoBackend]
  /** The suite's backend, opened by its first case. */
  protected def mongo: MongoBackend = synchronized {
    opened.getOrElse {
      val db = new TestDatabase(OwnedMongo.required)
      val started = new MongoBackend(db, db.store())
      opened = Some(started)
      started
    }
  }
  protected def backend(): Backend = mongo
  /** After every case: what the database holds is consistent ([[MongoBackend.consistent]]). */
  override def afterEach(context: AfterEach): Unit = {
    try synchronized(opened).foreach(_.consistent())
    finally super.afterEach(context)
  }
  override def afterAll(): Unit = {
    synchronized(opened).foreach(_.db.close())
    super.afterAll()
  }
}

/** MongoDB through `MongoManifestLedger`: a database of the owned server that is laid out, and two stores over it, as
  * two processes of a service are. The ledger stores of the backend are over one store and the other in turn. So the
  * units of a case that run at the same time are of two writers: those of one store run one after another, and of two
  * that are open at once through the two stores one fails `conflict-with-writer`, as the contract's cases of such
  * units allow. */
private[mongodb] final class MongoLedgerBackend(val db: TestDatabase, stores: Vector[MongoStore]) extends LedgerBackend {
  private val handed = new AtomicInteger
  stores.headOption.foreach(MongoRetrieval.prepare)
  def ledger(namespace: String): ManifestLedgerStore = new MongoManifestLedger(namespace).units(stores(handed.getAndIncrement() % stores.size))
}
