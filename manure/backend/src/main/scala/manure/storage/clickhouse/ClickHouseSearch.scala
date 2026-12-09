package manure.storage.clickhouse

import cats.effect.IO
import java.time.Instant
import java.util.concurrent.atomic.{AtomicBoolean,AtomicReference}
import manure.*
import ponygirls.clickhouse.{ClickHouseEngine,ClickHouseFailure,KeyRange,WriteView}
import ponygirls.retrieval.*
import ponygirls.retrieval.clickhouse.{ClickHouseManifestLedger,ClickHouseRetrieval}

/** A start's intent is not the active index: publish the index only after the binding unit succeeds. */
private[clickhouse] final class SearchOpening(config: Config,ledger: ClickHouseManifestLedger):
  private val requested = new AtomicReference(Option.empty[Option[IndexOpening]])
  private val opened = new AtomicReference(Option.empty[ClickHouseRetrieval])
  private def invariant(what: String): Nothing = throw new IllegalStateException("manure invariant: " + what)
  def tell(opening: Option[IndexOpening]): Unit = requested.set(Some(opening))
  def index: ClickHouseRetrieval = opened.get.getOrElse(invariant("the search index is used before a start opened it"))
  def prepare(view: WriteView): SearchOpening.Prepared =
    val request = requested.get
    val current = opened.get
    val profile = request match
      case Some(decision) => decision.map(_.profile)
      case None => current.flatMap(_.profile)
    val index = current match
      case Some(existing) if existing.profile == profile => existing
      case Some(_) => invariant("the search index is already open under another profile")
      case None => ClickHouseStorage.index(config,profile)
    request.flatten.foreach(_.record(ledger.on(view)))
    migrate(view,index)
    SearchOpening.Prepared(request,index)
  def accept(prepared: SearchOpening.Prepared): Unit =
    opened.set(Some(prepared.index))
    requested.compareAndSet(prepared.request,None)
    ()
  def migrate(view: WriteView,index: ClickHouseRetrieval): Unit =
    if index.migrate(view,None).nonEmpty then throw StoreRefusal(StoreRefusal.Reason.OtherLayout)

private[clickhouse] object SearchOpening:
  final case class Prepared(request: Option[Option[IndexOpening]],index: ClickHouseRetrieval)

private[clickhouse] final class ClickHouseSearch(engine: ClickHouseEngine,units: ClickHouseUnits,
  unprofiled: ClickHouseRetrieval,ledgerRead: IO[Option[AdoptedManifest]],opened: SearchOpening,projection: SearchProjection) extends SearchStore:
  private val staged = new AtomicBoolean(false)
  /** Vector storage is dimension-specific DDL. It cannot participate in a root-binding commit. Provision it before
    * the first use of the already accepted profile, never on a start whose binding work is refused. */
  private[clickhouse] def prepareTables: IO[Unit] = IO.defer {
    if staged.get then IO.unit
    else
      val index = opened.index
      if index.profile.isEmpty then IO.unit
      else engine.createTables(index.tables.filterNot(unprofiled.tables.contains)) *> IO(staged.set(true))
  }
  def writing(unit: WritingUnit): SearchTxn = new SearchWriting(unit,opened.index)
  def transaction[A](body: SearchTxn => A): IO[A] = (prepareTables *> units.transaction(unit => body(writing(unit)))).adaptError(stale)
  def read[A](body: SearchReads => A): IO[A] = prepareTables *> units.read { unit =>
    body(new SearchReading(unit.rows,unit.accounts,opened.index.reads(unit.rows.view)))
  }
  def opening(opening: Option[IndexOpening]): IO[Unit] = IO(opened.tell(opening))
  def adopted(): IO[Option[AdoptedManifest]] = ledgerRead
  private val stale: PartialFunction[Throwable,Throwable] = {
    case ClickHouseFailure(ClickHouseFailure.Kind.LeaseEnded,_) => RetrievalError("stale-claim","retrieval claim no longer current")
  }
  private val engineFailures = unprofiled.units(engine)
  val indexing: RetrievalStore = new RetrievalStore:
    def namespace: String = unprofiled.namespace
    def controlsIndexing: Boolean = unprofiled.controlsIndexing
    def unit[A](body: RetrievalUnit => A): IO[A] = transaction(tx => body(tx.index))
    def read[A](body: RetrievalReads => A): IO[A] = ClickHouseSearch.this.read(tx => body(tx.index))
    def claim(leaseSeconds: Int,now: Instant): IO[Option[WorkClaim]] = unit(_.claim(leaseSeconds,now))
    def failureCode(error: Throwable): Option[String] = engineFailures.failureCode(error).orElse(error match
      case failure: StoreRefusal => Some(failure.getMessage)
      case _ => None)
  def reproject(): IO[Unit] =
    def next(after: Option[String]): IO[Unit] = units.transaction { unit =>
      val store = new MetadataReading(unit.rows,unit.accounts)
      store.artifacts(after,1).headOption.map { artifact =>
        val listing = MetadataRows.listed(artifact)
        if !unit.rows.get(listing.kind,listing.key).contains(listing) then unit.rows.put(listing)
        projection.backfill(writing(unit),artifact)
        artifact.id
      }
    }.flatMap {
      case None => IO.unit
      case id => next(id)
    }
    prepareTables *> next(None)

private class SearchReading(rows: UnitRows,held: => AuthReads,reading: => RetrievalReads) extends SearchReads:
  import ManureKinds.SearchVersion
  import MetadataRows.prefix
  def accounts: AuthReads = held
  lazy val index: RetrievalReads = reading
  protected def key(id: String,version: String): String = prefix(id) + version
  def snapshot(id: String,version: String): Option[String] = rows.get(SearchVersion,key(id,version)).map(_.body)
  def snapshots(id: String): Vector[(String,String)] =
    val start = prefix(id)
    val pageSize = 256
    Iterator.unfold(Option(Option.empty[String])) { cursor => cursor.flatMap { after =>
      val page = rows.range(KeyRange(SearchVersion,start,after,pageSize,false))
      Option.when(page.nonEmpty)(page -> Option.when(page.size == pageSize)(page.lastOption.map(_.key)))
    }}.flatten.map(row => (row.key.substring(start.length),row.body)).toVector

private final class SearchWriting(unit: WritingUnit,retrieval: ClickHouseRetrieval)
  extends SearchReading(unit.rows,unit.accounts,retrieval.reads(unit.rows.view)), SearchTxn:
  override def accounts: AuthTxn = unit.accounts
  override lazy val index: RetrievalUnit = retrieval.on(unit.rows.writing)
  def keepSnapshot(id: String,version: String,metadata: String): Unit =
    Require(unit.rows.get(ManureKinds.Artifact,id).nonEmpty,"not-found")
    if snapshot(id,version).isEmpty then unit.rows.put(MetadataRows.text(ManureKinds.SearchVersion,key(id,version),metadata))
  def replaceSnapshot(id: String,version: String,metadata: String): Unit =
    if snapshot(id,version).exists(_ != metadata) then unit.rows.put(MetadataRows.text(ManureKinds.SearchVersion,key(id,version),metadata))
