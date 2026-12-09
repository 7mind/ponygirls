package manure.storage.mongodb

import cats.effect.IO
import java.time.Instant
import java.util.concurrent.atomic.AtomicReference
import manure.*
import manure.storage.RootLease
import ponygirls.auth.{IndexingPolicy,IndexingService}
import ponygirls.auth.mongodb.MongoAccounts
import ponygirls.mongodb.{MongoFailure,MongoStore,Query,ReadUnit,WriteUnit}
import ponygirls.retrieval.*
import ponygirls.retrieval.mongodb.{MongoManifestLedger,MongoRetrieval,RetrievalLimits}
import ponygirls.runtime.RuntimeFailure
import ponygirls.storage.StorageFailure

private[mongodb] final class MongoSearch(store: MongoStore,root: RootLease,units: MongoUnits,policy: IndexingPolicy,projection: SearchProjection) extends SearchStore:
  private val ledger = new MongoManifestLedger(MongoStorage.Namespace)
  private val preferences = MongoAccounts.preferenceDocuments(IndexingService.Manure,policy)
  private val opened = new AtomicReference(Option.empty[MongoRetrieval])
  private val told = new AtomicReference(Option.empty[Option[IndexOpening]])

  private def engine: MongoRetrieval = opened.get().getOrElse(throw new IllegalStateException("manure invariant: the search index is used before startup"))
  def adopted(): IO[Option[AdoptedManifest]] = IO.blocking(store.read(view => root.run(ledger.current(view))))
  def opening(opening: Option[IndexOpening]): IO[Unit] = IO(told.set(Some(opening)))

  /** Records the opening in the binding transaction. Publish the local view only after commit. */
  def initialize(view: WriteUnit): () => Unit =
    told.getAndSet(None) match
      case None => () => ()
      case Some(next) =>
        val profile = next.map(_.profile)
        val index = opened.get() match
          case Some(current) =>
            if current.profile.map(_.id) != profile.map(_.id) then throw new IllegalStateException("manure invariant: the search index is opened under a second profile")
            current
          case None => new MongoRetrieval(MongoStorage.Namespace,profile,MongoRetrieval.CandidatesPerLeg,Some(preferences),RetrievalLimits.production)
        next.foreach(_.record(ledger.on(view)))
        () => opened.set(Some(index))

  def on(unit: WritingUnit): SearchTxn = new MongoSearchTxn(unit.view,unit.accounts,engine.on(unit.view))
  def transaction[A](body: SearchTxn => A): IO[A] = units.transaction(unit => body(on(unit)))
  def read[A](body: SearchReads => A): IO[A] = units.read { unit =>
    body(new MongoSearchReads(unit.view,unit.accounts,engine.reads(unit.view)))
  }
  val indexing: RetrievalStore = new RetrievalStore:
    val namespace: String = MongoStorage.Namespace
    val controlsIndexing: Boolean = true
    def unit[A](work: RetrievalUnit => A): IO[A] = MongoSearch.this.transaction(tx => work(tx.index))
    def read[A](work: RetrievalReads => A): IO[A] = MongoSearch.this.read(tx => work(tx.index))
    def claim(leaseSeconds: Int,now: Instant): IO[Option[WorkClaim]] = unit(_.claim(leaseSeconds,now))
    def failureCode(error: Throwable): Option[String] = error match
      case failure: StorageFailure => Some(failure.failureClass.code)
      case failure: MongoFailure => Some(failure.code)
      case failure: RuntimeFailure => Some(failure.code)
      case _: RootBindingChanged => Some("root-binding-changed")
      case _ => None

  def reproject(): IO[Unit] =
    def loop(after: Option[String]): IO[Unit] = units.transaction { unit =>
      // A single artifact can use most of the index's per-unit budget.
      new MongoMetadataReads(unit.view,unit.accounts).artifacts(after,1).headOption.map { artifact =>
        projection.backfill(on(unit),artifact)
        artifact.id
      }
    }.flatMap {
      case Some(id) => loop(Some(id))
      case None => IO.unit
    }
    loop(None)

private class MongoSearchReads(view: ReadUnit,val accounts: AuthReads,val index: RetrievalReads) extends SearchReads:
  import MetadataDocuments.*
  def snapshot(id: String,version: String): Option[String] =
    view.in(Snapshots.collection).get(key(id,version)).map(row => Snapshots.stored(row).text(Metadata))
  def snapshots(id: String): Vector[(String,String)] =
    view.in(Snapshots.collection).all(Query(forArtifact(id))).map { row =>
      val held = Snapshots.stored(row)
      (held.text(Version),held.text(Metadata))
    }

private final class MongoSearchTxn(view: WriteUnit,override val accounts: AuthTxn,override val index: RetrievalUnit)
    extends MongoSearchReads(view,accounts,index),SearchTxn:
  import MetadataDocuments.*
  def keepSnapshot(id: String,version: String,metadata: String): Unit =
    Require(view.in(Artifacts.collection).first(Query.id(exact(id)).projected(com.mongodb.client.model.Projections.include("_id"))).nonEmpty,"not-found")
    if view.in(Snapshots.collection).get(key(id,version)).isEmpty then Snapshots.insert(view,MetadataDocuments.snapshot(id,version,metadata))
  def replaceSnapshot(id: String,version: String,metadata: String): Unit =
    if view.in(Snapshots.collection).get(key(id,version)).nonEmpty then Snapshots.put(view,MetadataDocuments.snapshot(id,version,metadata))
