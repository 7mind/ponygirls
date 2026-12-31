package manure.storage.memory

import cats.effect.{IO,Resource}
import java.time.Instant
import manure.*
import manure.storage.RootLease
import ponygirls.auth.{AccountEffects,AccountRules,IndexingPolicy,IndexingPreference,IndexingService,MemoryAccountRows}
import ponygirls.retrieval.{AdoptedManifest,AdoptionHistory,CandidatePolicy,IndexingAllowance,IndexProbe,IndexState,ManifestLedger,MemoryManifestLedger,MemoryModelReadings,MemoryRetrieval,ModelReadingsStore,RetrievalProfile,RetrievalReads,RetrievalStore,RetrievalUnit,WorkClaim}

/** Manure's own rows. The account rows are not among them: they are the account library's in-memory rows
  * (`MemoryAccountRows`), which the store holds beside these and keeps or undoes with each unit. */
private[manure] final case class MemoryData(artifacts: Map[String,Artifact],receipts: Map[(String,String,Long),Receipt],
  oneTime: Map[String,OneTimeGrant],content: Map[String,ContentGrant],passwords: Map[String,ExternalPasswordSecret],
  snapshots: Map[(String,String),String],editing: Map[String,Editing],values: Map[(String,String),String],
  edits: Map[(String,Long),Edit])

/** What one unit of work changes of the data, and the accounts of the unit: the one [[StoreAuthTxn]], which PostgreSQL
  * has over the shared tables, here over the account library's in-memory rows, under the same owner keys. The store's
  * start-up of those rows is nothing; the creators' history reads the artifacts as this unit has them, the authors'
  * its edits. */
private[manure] final class MemoryChanges(initial: MemoryData,rows: MemoryAccountRows,val choices: MemoryChoices):
  var data: MemoryData = initial
  private val store = rows.store(fingerprints => fingerprints,AccountRules.standard,AccountEffects.none)
  val accounts: AuthTxn = new StoreAuthTxn(store,() => (),user => data.artifacts.values.exists(_.createdByUser == user),
    user => data.edits.values.exists(_.author.contains(user)))
  /** The accounts of a unit of work that only reads: [[StoreAuthReads]], which PostgreSQL has over the shared tables,
    * here over the reads of the account library's in-memory rows, which have no call that writes. */
  val reading: AuthReads = new StoreAuthReads(rows.reads(AccountRules.standard))
  /** The account's indexing preference as this unit of work sees it, its own changes included. */
  def preference(owner: String,policy: IndexingPolicy): IndexingPreference = store.indexing(IndexingService.Manure,policy).get(owner)

/** Where the ports leave a store a choice, what this store does: a case tells it, to see the callers on a store that
  * chooses otherwise than PostgreSQL does.
  *
  * `dueOnly`: whether [[MetadataReads.due]] answers only the ids that may be due (an expiry at or before `now`, or an
  * upload), as a store does that can tell them without reading every artifact; otherwise every id, as PostgreSQL
  * answers.
  *
  * `part`: how many grants or snapshots one call of the four operations in parts removes at the most
  * ([[MetadataTxn.delete]], `revokeArtifact`, `revokeCredential`, `sweepGrants`), as a store does that bounds what one
  * unit of work changes; without it everything, and `false`, as PostgreSQL answers. */
final case class MemoryChoices(dueOnly: Boolean,part: Option[Int]):
  Require(part.forall(_ > 0),"bad-envelope")
object MemoryChoices:
  /** What PostgreSQL does at each choice. */
  val asPostgres: MemoryChoices = MemoryChoices(dueOnly=false,part=None)

/** What a store holds about its payload root: whether its schema was brought up, the binding byte for byte, the record
  * an offline import left and the receipt of a root-identity migration. */
private[manure] final case class MemoryRootState(schema: Boolean,binding: Option[Vector[Byte]],
  destination: Option[ImportedDestination],receipt: Option[StoredRootMigration])
private[manure] object MemoryRootState:
  val empty = MemoryRootState(false,None,None,None)

/** The data of one in-memory deployment: what its PostgreSQL database would hold, the rows of the search index and
  * what the store holds about its payload root included. It outlives the stores built over it, as a database outlives
  * a process: another `MemoryMetadata` over the same data is the service started again or configured otherwise.
  */
final class MemoryStore(choices: MemoryChoices):
  private var committed = MemoryStore.noData
  /** The account library's rows of this deployment, on the system's clock. */
  private val accounts = new MemoryAccountRows
  private val rows = new MemoryRetrieval.Rows
  /** The ledger of the manifests the index was built with, in the index's namespace. */
  private val ledger = new MemoryManifestLedger(MemoryMetadata.Namespace,new MemoryManifestLedger.Rows)
  /** Readings have their own units; writing one does not hold the catalogue or the payload-root lease. */
  private[memory] val modelReadings: ModelReadingsStore = ModelReadingsStore.memory(
    new MemoryModelReadings(MemoryMetadata.Namespace,new MemoryModelReadings.Rows,MemoryStore.ReadingsExpiryPart))
  private var root = MemoryRootState.empty
  private var connected = Set.empty[AnyRef]
  /** The name and the number this store has for itself, drawn at random when it is created. */
  private val unique = java.util.UUID.randomUUID()
  private[manure] val name: String = "memory-" + unique
  private[manure] val number: Long = (unique.getLeastSignificantBits & Long.MaxValue).max(1L)
  /** A client of the store for as long as the resource is held: a started service, a root-identity command, or a
    * suite standing in for another process. */
  private[manure] def client: Resource[IO,AnyRef] =
    Resource.make(IO { val token = new AnyRef; synchronized { connected += token }; token })(token => IO(synchronized { connected -= token }))
  /** Everything but the accounts and what the store holds about its root, as the units of work left it. */
  private[manure] def data: MemoryData = synchronized(committed)
  /** Whether the store is as it was created. */
  private[manure] def pristine: Boolean = synchronized(root == MemoryRootState.empty && committed == MemoryStore.noData && accounts.holdsNothing && ledger.unit(_.current).isEmpty)
  /** Runs `work` as one unit of work of the ledger of the index's manifests: alone, on the adoptions as the units
    * before it left them. */
  private[manure] def manifests[A](work: ManifestLedger => A): A = synchronized(ledger.unit(work))
  /** Runs `work` as one unit of work on what the store holds about its payload root: alone (no unit of work of any
    * port runs beside it), under `lease` where one is given, on the state as the units before it left it. Its
    * changes are kept when `work` returns and none of them when it throws. */
  private[manure] def rootUnit[A](lease: Option[RootLease])(work: MemoryRootUnit => A): A = synchronized {
    def run: A =
      val unit = new MemoryRootUnit(root,committed.artifacts.isEmpty,connected)
      val result = work(unit)
      root = unit.state
      result
    lease.fold(run)(_.run(run))
  }
  /** Runs `work` as one unit of work: alone, under the root lease, on the data as the units before it left them and
    * with the index `index` builds over this store's rows for the unit. The changes, those of the index and of the
    * account rows included, are kept when `work` returns and none of them when it throws. */
  private[manure] def unit[A](root: RootLease,index: (MemoryRetrieval.Rows,MemoryChanges) => MemoryRetrieval)(work: (MemoryChanges,RetrievalUnit) => A): A =
    synchronized { root.run { accounts.unit {
      val changes = new MemoryChanges(committed,accounts,choices)
      index(rows,changes).unit { retrieval =>
        val result = work(changes,retrieval)
        committed = changes.data
        result
      }
    }}}
  /** Runs `work` as one unit of work that only reads: alone, under the root lease, over the data as the units before
    * it left them and the reads of the index `index` builds over this store's rows. Nothing is kept of it: what it is
    * given has no call that writes. */
  private[manure] def read[A](root: RootLease,index: (MemoryRetrieval.Rows,MemoryChanges) => MemoryRetrieval)(work: (MemoryChanges,RetrievalReads) => A): A =
    synchronized { root.run {
      val view = new MemoryChanges(committed,accounts,choices)
      index(rows,view).read(retrieval => work(view,retrieval))
    }}
  /** The index and account preferences of the same committed state, without using the payload root. */
  private[memory] def indexState(index: (MemoryRetrieval.Rows,MemoryChanges) => MemoryRetrieval,now: Instant): IndexState = synchronized {
    index(rows,new MemoryChanges(committed,accounts,choices)).indexState(now)
  }
object MemoryStore:
  private val ReadingsExpiryPart = 1024
  private val noData = MemoryData(Map.empty,Map.empty,Map.empty,Map.empty,Map.empty,Map.empty,Map.empty,Map.empty,Map.empty)

/** The process-local implementation over one [[MemoryStore]]: `transaction` is [[Metadata]], `search` is
  * [[SearchStore]], and an artifact and its projection into [[ponygirls.retrieval.MemoryRetrieval]] change in the
  * same serialized step.
  * The index is account-controlled by the indexing preferences of the in-memory accounts, under `config`'s policy,
  * and has the profile it is opened under, as on PostgreSQL: by the unit of the binding of a start that told it
  * what to open ([[SearchStore.opening]], [[initialize]]), or at once for a store a start brought up before
  * ([[open]]); a use of it before is a fault. `config` is otherwise used as [[SearchProjection]] uses it.
  *
  * The accounts are not written by hand: `MetadataTxn.accounts` is [[StoreAuthTxn]], the implementation PostgreSQL
  * has, over the account library's in-memory rows (`ponygirls.auth.MemoryAccountRows`), which refuse what the shared
  * tables refuse; the account rules are the library's own on both stores. Manure's own part of an account unit, the
  * creators' history, reads the artifacts of the unit, as the statement over `manure.artifacts` does.
  *
  * Where it cannot equal PostgreSQL:
  *  - One unit of work runs at a time, of either port and of either kind: there are no lock waits, no admission and
  *    no pool, a query's unit of work sees one state from its first call to its last, a unit that only reads waits
  *    for the unit that writes before it, and a unit inside another is refused.
  *  - Lexical matching, every lexical score, the arithmetic of scores and the order of sources with equal scores are
  *    `MemoryRetrieval`'s, whose Scaladoc lists them: whole words without stemming, stop words, phrases or negation,
  *    ids compared by code unit. (The semantic leg is no difference: it is the exact scan here, and on PostgreSQL
  *    `PostgresSearch.retrieval` names the exact scan too.)
  *  - `reproject` is one unit of work, and there is nothing of the catalogue to recompute: the catalogue matches on
  *    the artifacts themselves ([[CataloguePolicy.select]]).
  *  - Text that cannot be encoded as UTF-8 is not refused in artifacts and snapshots. (Account ids are kept under
  *    Manure's owner keys here too, and a user id that UTF-8 cannot encode has no key on either store.)
  *  - The account rows are the account library's in-memory ones, whose Scaladoc lists where they cannot equal
  *    PostgreSQL: no lock waits, ids ordered by code unit, text and instants kept as given.
  */
final class MemoryMetadata(store: MemoryStore,root: RootLease,config: Config) extends Metadata:
  private val projection = new SearchProjection(config)
  private val opened = new java.util.concurrent.atomic.AtomicReference(Option.empty[Option[RetrievalProfile]])
  /** What a start told this store to open its index under, until the start's unit took it. */
  private val told = new java.util.concurrent.atomic.AtomicReference(Option.empty[Option[IndexOpening]])
  /** The index is the one of `profile` from here on: once; again under the same profile it changes nothing. */
  def open(profile: Option[RetrievalProfile]): Unit =
    if !opened.compareAndSet(None,Some(profile)) && opened.get.exists(_.map(_.id) != profile.map(_.id)) then
      throw new IllegalStateException("manure invariant: the search index is opened under a second profile")
  /** The index's part of the start's unit of the payload root ([[MemoryRootBinding.initialize]]), after that unit's
    * own work and on its ledger: the record of the decision of an opening a start told, then the index under the
    * decided profile. Nothing for a store no start told anything. */
  private[manure] def initialize(ledger: ManifestLedger): Unit = told.getAndSet(None).foreach { opening =>
    opening.foreach(_.record(ledger))
    open(opening.map(_.profile))
  }
  /** The index of one unit of work: account-controlled by the preferences that unit sees. */
  private def index(rows: MemoryRetrieval.Rows,changes: MemoryChanges): MemoryRetrieval =
    val allowance = new IndexingAllowance:
      def allows(owner: String): Boolean = changes.preference(owner,config.indexingPolicy).enabled(config.indexingPolicy)
      def epoch(owner: String): Long = changes.preference(owner,config.indexingPolicy).epoch
    val profile = opened.get.getOrElse(throw new IllegalStateException("manure invariant: the search index is used before a start opened it"))
    new MemoryRetrieval(MemoryMetadata.Namespace,profile,CandidatePolicy.candidatesPerLeg,Some(allowance),rows,() => Instant.now())
  private def unit[A](work: MemoryTxn => A): A = store.unit(root,index)((changes,retrieval) => work(new MemoryTxn(changes,retrieval,projection)))
  private def reading[A](work: MemoryReads => A): A = store.read(root,index)((changes,retrieval) => work(new MemoryReads(changes,retrieval)))
  val measurements: ModelMeasurements = new ModelMeasurements:
    val readings: ModelReadingsStore = store.modelReadings
    val recording: ModelReadingsStore = store.modelReadings
    val adoptions: AdoptionHistory = new AdoptionHistory:
      def last(limit: Int): IO[List[AdoptedManifest]] = IO.blocking(store.manifests(_.history(limit)))
    def probe(clock: IO[Instant]): IndexProbe = new IndexProbe:
      def state: IO[Option[IndexState]] = clock.flatMap(now => IO.blocking(Some(store.indexState(index,now))))
  def transaction[A](body: MetadataTxn => A): IO[A] = IO.blocking(unit(body))
  override def read[A](body: MetadataReads => A): IO[A] = IO.blocking(reading(body))
  val search: SearchStore = new SearchStore:
    def transaction[A](body: SearchTxn => A): IO[A] = IO.blocking(unit(body))
    override def read[A](body: SearchReads => A): IO[A] = IO.blocking(reading(body))
    val indexing: RetrievalStore = new RetrievalStore:
      val namespace: String = MemoryMetadata.Namespace
      val controlsIndexing: Boolean = true
      def unit[A](work: RetrievalUnit => A): IO[A] = IO.blocking(MemoryMetadata.this.unit(tx => work(tx.index)))
      def read[A](work: RetrievalReads => A): IO[A] = IO.blocking(MemoryMetadata.this.reading(tx => work(tx.index)))
      def claim(leaseSeconds: Int,now: Instant): IO[Option[WorkClaim]] = unit(_.claim(leaseSeconds,now))
      def failureCode(error: Throwable): Option[String] = None
    def adopted(): IO[Option[AdoptedManifest]] = IO.blocking(store.manifests(_.current))
    def opening(opening: Option[IndexOpening]): IO[Unit] = IO(told.set(Some(opening)))
    def reproject(): IO[Unit] = IO.blocking(unit(tx => tx.stored.foreach(projection.backfill(tx,_))))
object MemoryMetadata:
  /** The index's namespace, as on PostgreSQL. */
  private[manure] val Namespace = "manure"

/** What one unit of work reads of the data, as both ports see it: no call that writes. */
private[manure] sealed abstract class MemoryView(changes: MemoryChanges) extends MetadataReads,SearchReads:
  protected def s: MemoryData = changes.data
  /** Every artifact, in the order of the ids. */
  def stored: Vector[Artifact] = s.artifacts.values.toVector.sortWith((a,b) => Exact.compare(a.id,b.id) < 0)
  private def following(after: Option[String]): Vector[Artifact] = stored.filter(a => after.forall(Exact.compare(a.id,_) > 0))
  def artifact(id: String): Option[Artifact] = s.artifacts.get(id)
  def artifacts(after: Option[String],limit: Int): Vector[Artifact] = following(after).take(limit)
  def ids(after: Option[String],limit: Int): Vector[String] = following(after).take(limit).map(_.id)
  /** Every id, or, where the store was told so, only the ids that may be due: an expiry at or before `now`, or an
    * upload, whatever its age. */
  def due(after: Option[String],limit: Int,now: Double): Vector[String] =
    val candidates = if changes.choices.dueOnly then following(after).filter(a => a.expiresAtSeconds.exists(_ <= now) || a.state == UploadState.Uploading) else following(after)
    candidates.take(limit).map(_.id)
  def catalogue(selection: CataloguePolicy.Selection): Vector[Artifact] = CataloguePolicy.select(s.artifacts.values,selection)
  def snapshot(id: String,version: String): Option[String] = s.snapshots.get((id,version))
  def snapshots(id: String): Vector[(String,String)] = s.snapshots.toVector.collect { case ((artifact,version),metadata) if artifact == id => (version,metadata) }
  def externalPassword(id: String): Option[ExternalPasswordSecret] = s.passwords.get(id)
  def reservation: Long = s.artifacts.values.map(_.reservedBytes).sum
  def sessions(user: Option[String]): Long = s.artifacts.values.count(a => a.state != UploadState.Ready && user.forall(_ == a.createdByUser)).toLong
  def receipts(id: String,path: String): Vector[Receipt] = s.receipts.values.filter(r => r.artifactId == id && r.path == path).toVector.sortBy(_.offset)
  def oneTime(hash: String): Option[OneTimeGrant] = s.oneTime.get(hash)
  def content(hash: String): Option[ContentGrant] = s.content.get(hash)
  def editing(id: String): Option[Editing] = s.editing.get(id)
  def values(id: String): Vector[ValueEntry] = s.values.toVector.collect { case ((artifact,key),json) if artifact == id => ValueEntry(key,json) }
    .sortWith((a,b) => Exact.compare(a.key,b.key) < 0)
  def edits(id: String,before: Option[Long],limit: Int): Vector[Edit] =
    Require(limit > 0, "bad-envelope")
    s.edits.values.filter(edit => edit.artifactId == id && before.forall(edit.revision < _)).toVector.sortBy(-_.revision).take(limit)

/** One unit of work that only reads, as both ports see it. */
private[manure] final class MemoryReads(changes: MemoryChanges,val index: RetrievalReads) extends MemoryView(changes):
  val accounts: AuthReads = changes.reading

/** One unit of work on the data that may write, as both ports see it. */
private[manure] final class MemoryTxn(changes: MemoryChanges,val index: RetrievalUnit,projection: SearchProjection) extends MemoryView(changes),MetadataTxn,SearchTxn:
  private def s_=(next: MemoryData): Unit = changes.data = next
  val accounts: AuthTxn = changes.accounts
  def put(a: Artifact): Unit =
    s = s.copy(artifacts=s.artifacts.updated(a.id,a))
    projection.put(this,a)
  /** What one call may remove of grants and snapshots: everything, or the part the store was told. */
  private def part: Int = changes.choices.part.getOrElse(Int.MaxValue)
  /** Removes the grants `chosen` names, at most a part of them, the lowest hashes first; whether more are left. */
  private def revoke(chosen: (Option[String],Option[String],String) => Boolean): Boolean =
    val hashes = (s.oneTime.values.filter(g => chosen(g.userId,g.tokenId,g.artifactId)).map(_.hash) ++
      s.content.values.filter(g => chosen(g.userId,g.tokenId,g.artifactId)).map(_.hash)).toVector.sortWith(Exact.compare(_,_) < 0)
    val removed = hashes.take(part).toSet
    s = s.copy(oneTime=s.oneTime.filterNot((hash,_) => removed(hash)),content=s.content.filterNot((hash,_) => removed(hash)))
    hashes.size > removed.size
  /** In parts where the store was told so: while the grants and the snapshots of the artifact are more than a part,
    * a call removes a part of the grants, or, when no grant is left, hides the artifact from every query and removes
    * a part of the snapshots; the call that finds no more than a part removes them and the artifact. */
  def delete(id: String): Boolean =
    val grants = s.oneTime.values.count(_.artifactId == id) + s.content.values.count(_.artifactId == id)
    val snapshots = s.snapshots.keys.filter(_._1 == id).toVector.sortWith((a,b) => Exact.compare(a._2,b._2) < 0)
    if grants.toLong + snapshots.size <= part then
      projection.remove(this,id); revokeArtifact(id); clearReceipts(id)
      s = s.copy(artifacts=s.artifacts-id,passwords=s.passwords-id,snapshots=s.snapshots.filterNot(_._1._1 == id),
        editing=s.editing-id,values=s.values.filterNot(_._1._1 == id),edits=s.edits.filterNot(_._1._1 == id))
      false
    else if grants > 0 then { revokeArtifact(id); true }
    else
      projection.remove(this,id)
      s = s.copy(snapshots=s.snapshots -- snapshots.take(part))
      true
  def keepSnapshot(id: String,version: String,metadata: String): Unit =
    Require(s.artifacts.contains(id), "not-found")
    if !s.snapshots.contains((id,version)) then s = s.copy(snapshots=s.snapshots.updated((id,version),metadata))
  def replaceSnapshot(id: String,version: String,metadata: String): Unit =
    if s.snapshots.contains((id,version)) then s = s.copy(snapshots=s.snapshots.updated((id,version),metadata))
  def putExternalPassword(id: String,password: Option[ExternalPasswordSecret]): Unit =
    if password.nonEmpty then Require(s.artifacts.contains(id), "not-found")
    s = s.copy(passwords=password.fold(s.passwords-id)(p => s.passwords.updated(id,p)))
  def putEditing(e: Editing): Unit =
    Require(s.artifacts.contains(e.artifactId), "not-found")
    s = s.copy(editing=s.editing.updated(e.artifactId,e))
  def putEdit(e: Edit): Unit =
    Require(s.artifacts.contains(e.artifactId), "not-found")
    Require(!s.edits.contains((e.artifactId,e.revision)), "unavailable")
    val removed = e.change.remove.map(key => (e.artifactId,key))
    s = s.copy(edits=s.edits.updated((e.artifactId,e.revision),e),
      values=(s.values -- removed) ++ e.change.set.map(entry => (e.artifactId,entry.key) -> entry.json))
  def putReceipt(r: Receipt): Unit =
    Require(s.artifacts.contains(r.artifactId) && !s.receipts.contains((r.artifactId,r.path,r.offset)), "chunk-conflict")
    s = s.copy(receipts=s.receipts.updated((r.artifactId,r.path,r.offset),r))
  def deleteReceipt(id: String,path: String,offset: Long): Unit = s = s.copy(receipts=s.receipts-((id,path,offset)))
  def clearReceipts(id: String): Unit = s = s.copy(receipts=s.receipts.filterNot(_._1._1 == id))
  def putOneTime(g: OneTimeGrant): Unit =
    Require(s.artifacts.contains(g.artifactId), "not-found")
    s = s.copy(oneTime=s.oneTime.updated(g.hash,g))
  def putContent(g: ContentGrant): Unit =
    Require(s.artifacts.contains(g.artifactId) && !s.content.contains(g.hash), "grant-invalid")
    s = s.copy(content=s.content.updated(g.hash,g))
  def deleteContent(hash: String): Unit = s = s.copy(content=s.content-hash)
  def trimContent(id: String,max: Int,newestHash: String): Unit =
    Require(max > 0, "bad-envelope")
    val keep = s.content.values.filter(g => g.artifactId == id && g.hash != newestHash).toVector
      .sortWith((a,b) => if a.createdAt == b.createdAt then Exact.compare(a.hash,b.hash) > 0 else a.createdAt > b.createdAt)
      .take(max-1).map(_.hash).toSet + newestHash
    s = s.copy(content=s.content.filter((_,g) => g.artifactId != id || keep(g.hash)))
  def revokeArtifact(id: String): Boolean = revoke((_,_,artifact) => artifact == id)
  def revokeCredential(user: String,token: String): Boolean = revoke((owner,made,_) => owner.contains(user) && made.contains(token))
  def sweepGrants(now: Double): Boolean =
    val expired = (s.oneTime.values.filter(_.expiresAt <= now).map(_.hash) ++ s.content.values.filter(_.expiresAt <= now).map(_.hash)).toVector.sortWith(Exact.compare(_,_) < 0)
    val removed = expired.take(part).toSet
    s = s.copy(oneTime=s.oneTime.filterNot((hash,_) => removed(hash)),content=s.content.filterNot((hash,_) => removed(hash)))
    expired.size > removed.size
