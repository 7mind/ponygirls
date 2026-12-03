package manure

import cats.effect.{IO,Resource}
import java.time.Instant
import manure.storage.RootLease
import ponygirls.auth.{AccountEffects,AccountRules,IndexingPolicy,IndexingPreference,IndexingService,MemoryAccountRows}
import ponygirls.retrieval.{CandidatePolicy,IndexingAllowance,MemoryRetrieval,RetrievalReads,RetrievalStore,RetrievalUnit,WorkClaim}

/** Manure's own rows. The account rows are not among them: they are the account library's in-memory rows
  * (`MemoryAccountRows`), which the store holds beside these and keeps or undoes with each unit. */
private[manure] final case class MemoryData(artifacts: Map[String,Artifact],receipts: Map[(String,String,Long),Receipt],
  oneTime: Map[String,OneTimeGrant],content: Map[String,ContentGrant],passwords: Map[String,ExternalPasswordSecret],
  snapshots: Map[(String,String),String])

/** What one unit of work changes of the data, and the accounts of the unit: the one [[StoreAuthTxn]], which PostgreSQL
  * has over the shared tables, here over the account library's in-memory rows, under the same owner keys. The store's
  * start-up of those rows is nothing; the creators' history reads the artifacts as this unit has them. */
private[manure] final class MemoryChanges(initial: MemoryData,rows: MemoryAccountRows):
  var data: MemoryData = initial
  private val store = rows.store(fingerprints => fingerprints,AccountRules.standard,AccountEffects.none)
  val accounts: AuthTxn = new StoreAuthTxn(store,() => (),user => data.artifacts.values.exists(_.createdByUser == user))
  /** The account's indexing preference as this unit of work sees it, its own changes included. */
  def preference(owner: String,policy: IndexingPolicy): IndexingPreference = store.indexing(IndexingService.Manure,policy).get(owner)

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
final class MemoryStore:
  private var committed = MemoryStore.noData
  /** The account library's rows of this deployment, on the system's clock. */
  private val accounts = new MemoryAccountRows
  private val rows = new MemoryRetrieval.Rows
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
  private[manure] def pristine: Boolean = synchronized(root == MemoryRootState.empty && committed == MemoryStore.noData && accounts.holdsNothing)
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
      val changes = new MemoryChanges(committed,accounts)
      index(rows,changes).unit { retrieval =>
        val result = work(changes,retrieval)
        committed = changes.data
        result
      }
    }}}
object MemoryStore:
  private val noData = MemoryData(Map.empty,Map.empty,Map.empty,Map.empty,Map.empty,Map.empty)

/** Handwritten contract dummy, not a second database/isolation emulator. Exact PG
  * lock contention and uncertain commit cases live in real-adapter-only suites.
  *
  * It implements both ports over one [[MemoryStore]]: `transaction` is [[Metadata]], `search` is [[SearchStore]], and
  * an artifact and its projection into [[ponygirls.retrieval.MemoryRetrieval]] change in the same serialized step.
  * The index is account-controlled by the indexing preferences of the in-memory accounts, under `config`'s policy,
  * and has the embedding profile `config` names; `config` is otherwise used as [[SearchProjection]] uses it.
  *
  * The accounts are not written by hand: `MetadataTxn.accounts` is [[StoreAuthTxn]], the implementation PostgreSQL
  * has, over the account library's in-memory rows (`ponygirls.auth.MemoryAccountRows`), which refuse what the shared
  * tables refuse; the account rules are the library's own on both stores. Manure's own part of an account unit, the
  * creators' history, reads the artifacts of the unit, as the statement over `manure.artifacts` does.
  *
  * Where it cannot equal PostgreSQL:
  *  - One unit of work runs at a time, of either port: there are no lock waits, no admission and no pool, a query's
  *    unit of work sees one state from its first call to its last, and a unit inside another is refused.
  *  - Lexical matching, every lexical score, the semantic scan, the arithmetic of scores and the order of sources with
  *    equal scores are `MemoryRetrieval`'s, whose Scaladoc lists them: whole words without stemming, stop words,
  *    phrases or negation, always the exact scan, ids compared by code unit.
  *  - `reproject` is one unit of work, and there is nothing of the catalogue to recompute: the catalogue matches on
  *    the artifacts themselves ([[CataloguePolicy.select]]).
  *  - Text that cannot be encoded as UTF-8 is not refused in artifacts and snapshots. (Account ids are kept under
  *    Manure's owner keys here too, and a user id that UTF-8 cannot encode has no key on either store.)
  *  - The account rows are the account library's in-memory ones, whose Scaladoc lists where they cannot equal
  *    PostgreSQL: no lock waits, ids ordered by code unit, text and instants kept as given.
  */
final class MemoryMetadata(store: MemoryStore,root: RootLease,config: Config) extends Metadata:
  private val projection = new SearchProjection(config)
  /** The index of one unit of work: account-controlled by the preferences that unit sees. */
  private def index(rows: MemoryRetrieval.Rows,changes: MemoryChanges): MemoryRetrieval =
    val allowance = new IndexingAllowance:
      def allows(owner: String): Boolean = changes.preference(owner,config.indexingPolicy).enabled(config.indexingPolicy)
      def epoch(owner: String): Long = changes.preference(owner,config.indexingPolicy).epoch
    new MemoryRetrieval(MemoryMetadata.Namespace,SearchProjection.profile(config),CandidatePolicy.candidatesPerLeg,Some(allowance),rows,() => Instant.now())
  private def unit[A](work: MemoryTxn => A): A = store.unit(root,index)((changes,retrieval) => work(new MemoryTxn(changes,retrieval,projection)))
  def transaction[A](body: MetadataTxn => A): IO[A] = IO.blocking(unit(body))
  val search: SearchStore = new SearchStore:
    def transaction[A](body: SearchTxn => A): IO[A] = IO.blocking(unit(body))
    val indexing: RetrievalStore = new RetrievalStore:
      val namespace: String = MemoryMetadata.Namespace
      val controlsIndexing: Boolean = true
      def unit[A](work: RetrievalUnit => A): IO[A] = IO.blocking(MemoryMetadata.this.unit(tx => work(tx.index)))
      def read[A](work: RetrievalReads => A): IO[A] = IO.blocking(MemoryMetadata.this.unit(tx => work(tx.index)))
      def claim(leaseSeconds: Int,now: Instant): IO[Option[WorkClaim]] = unit(_.claim(leaseSeconds,now))
      def failureCode(error: Throwable): Option[String] = None
    def reproject(): IO[Unit] = IO.blocking(unit(tx => tx.stored.foreach(projection.backfill(tx,_))))
object MemoryMetadata:
  /** The index's namespace, as on PostgreSQL. */
  private val Namespace = "manure"

/** One unit of work on the data, as both ports see it. */
private[manure] final class MemoryTxn(changes: MemoryChanges,val index: RetrievalUnit,projection: SearchProjection) extends MetadataTxn,SearchTxn:
  private def s: MemoryData = changes.data
  private def s_=(next: MemoryData): Unit = changes.data = next
  val accounts: AuthTxn = changes.accounts
  /** Every artifact, in the order of the ids. */
  def stored: Vector[Artifact] = s.artifacts.values.toVector.sortWith((a,b) => Exact.compare(a.id,b.id) < 0)
  def artifact(id: String): Option[Artifact] = s.artifacts.get(id)
  def artifacts(after: Option[String],limit: Int): Vector[Artifact] = stored.filter(a => after.forall(Exact.compare(a.id,_) > 0)).take(limit)
  def catalogue(selection: CataloguePolicy.Selection): Vector[Artifact] = CataloguePolicy.select(s.artifacts.values,selection)
  def put(a: Artifact): Unit =
    s = s.copy(artifacts=s.artifacts.updated(a.id,a))
    projection.put(this,a)
  def delete(id: String): Unit =
    projection.remove(this,id); revokeArtifact(id); clearReceipts(id)
    s = s.copy(artifacts=s.artifacts-id,passwords=s.passwords-id,snapshots=s.snapshots.filterNot(_._1._1 == id))
  def snapshot(id: String,version: String): Option[String] = s.snapshots.get((id,version))
  def snapshots(id: String): Vector[(String,String)] = s.snapshots.toVector.collect { case ((artifact,version),metadata) if artifact == id => (version,metadata) }
  def keepSnapshot(id: String,version: String,metadata: String): Unit =
    Require(s.artifacts.contains(id), "not-found")
    if !s.snapshots.contains((id,version)) then s = s.copy(snapshots=s.snapshots.updated((id,version),metadata))
  def replaceSnapshot(id: String,version: String,metadata: String): Unit =
    if s.snapshots.contains((id,version)) then s = s.copy(snapshots=s.snapshots.updated((id,version),metadata))
  def externalPassword(id: String): Option[ExternalPasswordSecret] = s.passwords.get(id)
  def putExternalPassword(id: String,password: Option[ExternalPasswordSecret]): Unit =
    if password.nonEmpty then Require(s.artifacts.contains(id), "not-found")
    s = s.copy(passwords=password.fold(s.passwords-id)(p => s.passwords.updated(id,p)))
  def reservation: Long = s.artifacts.values.map(_.reservedBytes).sum
  def sessions(user: Option[String]): Long = s.artifacts.values.count(a => a.state != UploadState.Ready && user.forall(_ == a.createdByUser)).toLong
  def receipts(id: String,path: String): Vector[Receipt] = s.receipts.values.filter(r => r.artifactId == id && r.path == path).toVector.sortBy(_.offset)
  def putReceipt(r: Receipt): Unit =
    Require(s.artifacts.contains(r.artifactId) && !s.receipts.contains((r.artifactId,r.path,r.offset)), "chunk-conflict")
    s = s.copy(receipts=s.receipts.updated((r.artifactId,r.path,r.offset),r))
  def deleteReceipt(id: String,path: String,offset: Long): Unit = s = s.copy(receipts=s.receipts-((id,path,offset)))
  def clearReceipts(id: String): Unit = s = s.copy(receipts=s.receipts.filterNot(_._1._1 == id))
  def oneTime(hash: String): Option[OneTimeGrant] = s.oneTime.get(hash)
  def putOneTime(g: OneTimeGrant): Unit =
    Require(s.artifacts.contains(g.artifactId), "not-found")
    s = s.copy(oneTime=s.oneTime.updated(g.hash,g))
  def content(hash: String): Option[ContentGrant] = s.content.get(hash)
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
  def revokeArtifact(id: String): Unit = s = s.copy(oneTime=s.oneTime.filterNot(_._2.artifactId == id),content=s.content.filterNot(_._2.artifactId == id))
  def revokeCredential(user: String,token: String): Unit =
    s = s.copy(oneTime=s.oneTime.filterNot((_,g) => g.userId.contains(user) && g.tokenId.contains(token)),content=s.content.filterNot((_,g) => g.userId.contains(user) && g.tokenId.contains(token)))
  def sweepGrants(now: Double): Unit = s = s.copy(oneTime=s.oneTime.filter(_._2.expiresAt > now),content=s.content.filter(_._2.expiresAt > now))
