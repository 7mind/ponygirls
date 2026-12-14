package chronicle.storage.mongodb

import chronicle.*
import scala.concurrent.duration.FiniteDuration

/** The two search readers of the MongoDB legs, each with the real Archive door beside it, for the one case of
  * SearchIndexContract that needs Accounts and Archive together (a scope names at most 1,000 sessions, and a
  * producer's id names at most 1,000). Neither adapter changes what its reader answers: [[Ordinary]] is
  * [[MongoAdapter]]'s store and search (`SearchPorts.scoped`), [[ManifestReader]] is [[MongoManifestSearchFixture]]'s store
  * and Manifest search; each only adds the door ([[ManifestArchiveMongoDoorAdapter.door]]), on a storage of the
  * same database that holds a joined publication, with the store's own configuration and preferred profile.
  * `MongoAdapter.parts` does not gain Archive: the other legs' stores have no door. */
private[mongodb] object MongoJoinedCapabilityAdapter {
  /** `base` with the door of its joined storage. The storage is built when a case first asks for the door, so a case
    * that never does runs exactly as it did without it. */
  final class Joined(val base: ContractStore, readerOf: ContractStore => SearchIndex, doorStorage: ContractStore => MongoStorage) extends ContractStore {
    export base.{archiveIndex as _, under as _, *}
    lazy val archiveIndex: ArchiveIndex = {
      val storage = doorStorage(base)
      println(s"m12b joined door: reader ${readerOf(base).getClass.getName}, door over ${storage.getClass.getName}, producer lookup ${classOf[ManifestArchiveMongoProducerLookup].getName}")
      ManifestArchiveMongoDoorAdapter.door(storage, base.config, base.catalog.preferred)
    }
    def under(declared: Config): ContractStore = new Joined(base.under(declared), readerOf, doorStorage)
  }

  /** The ordinary reader: the storage's own search over [[MongoContractStore]], with its archive. */
  object Ordinary extends StoreAdapter {
    override val parts: Set[StorePart] = MongoAdapter.parts + StorePart.Archive
    override val lastPhase: Boolean = MongoAdapter.lastPhase
    override val ownerOperationBound: Option[OwnerOperationBound] = MongoAdapter.ownerOperationBound
    override def form(config: Config): SpaceForm = MongoAdapter.form(config)
    def unstarted(config: Config)(run: (ArchiveLifecycle, AccessEpochs) => Unit): Unit = MongoAdapter.unstarted(config)(run)
    def activity(seed: ActivityTestData.Seed)(run: ActivityIndex => Unit): Unit = MongoAdapter.activity(seed)(run)
    def hints(seed: HintTestData.Seed)(run: HintFixture => Unit): Unit = MongoAdapter.hints(seed)(run)
    def store(config: Config)(run: ContractStore => Unit): Unit = MongoFixture { fixture =>
      val store = new MongoContractStore(config, fixture)
      store.lifecycle.start(store.declaration(config), _ => ())
      run(new Joined(store, _.search, base => new MongoPiecesFixture.Case(fixture, base.config, base.catalog).archive))
    }
  }

  /** The Manifest reader: the joined storage's Manifest search, whose door is over the same joined storage. */
  object ManifestReader extends ManifestSearchAdapter(MongoManifestSearchFixture) {
    private val fixture = MongoManifestSearchFixture
    override val parts: Set[StorePart] = fixture.parts + StorePart.Archive
    override val lastPhase: Boolean = fixture.lastPhase
    override def form(config: Config): SpaceForm = fixture.form(config)
    override def store(config: Config)(run: ContractStore => Unit): Unit = fixture.store(config)(dark => run(joined(dark)))
    private def joined(dark: ContractStore): Joined = new Joined(dark, s => fixture.index(s, ManifestSearchAdapter.contractDeadline), fixture.storage)
    private def dark(s: ContractStore): ContractStore = s.asInstanceOf[Joined].base
    def index(s: ContractStore, within: FiniteDuration): SearchIndex = fixture.index(dark(s), within)
    def units(s: ContractStore): SearchUnits = fixture.units(dark(s))
    def probeWithin(s: ContractStore, within: FiniteDuration)(run: (SearchIndex, () => List[String]) => Unit): Unit =
      fixture.probeWithin(dark(s), within)(run)
    override def preferenceDuring(s: ContractStore, change: () => Unit): SearchIndex = fixture.preferenceDuring(dark(s), change)
    def publishWithLimit(s: ContractStore, taken: Claim, chunks: List[IndexedChunk], maximum: Int): Boolean =
      fixture.publishWithLimit(dark(s), taken, chunks, maximum)
  }
}
