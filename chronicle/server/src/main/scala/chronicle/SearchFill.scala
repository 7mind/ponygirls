package chronicle

import cats.effect.{IO,Ref}
import cats.syntax.all.*
import chronicle.api.{Completion,ContentView,Metadata,SessionInfo,SourceIdentity}
import java.nio.charset.StandardCharsets.UTF_8
import java.sql.{Connection,ResultSet,SQLException}
import java.time.Instant
import java.time.format.DateTimeParseException
import java.util.{Base64,UUID}
import ponygirls.auth.{IndexingPreferenceSql,IndexingService}
import ponygirls.retrieval.{Adoption,RetrievalError,RetrievalReads,UnavailableReason}
import ponygirls.runtime.ServerTimeout
import ponygirls.storage.{StorageFailure as IndexFailure,StorageFailureClass as IndexFailureClass}
import scala.concurrent.duration.*

/** A bounded keyset walk; only discrepancies leave its read-only snapshots and enter an ingest unit. */
private[chronicle] class SearchFill(db: Database,resolution: EmbeddingResolution,retries: Int,retryPause: FiniteDuration) {
  import SearchFill.*
  import Outcome.*

  protected def beforeWrite(id: UUID): IO[Unit] = IO.unit
  protected def beforePieces(id: UUID): IO[Unit] = IO.unit
  protected def pauseAfterPieces(pace: FiniteDuration): IO[Unit] = IO.sleep(pace)

  def run(archive: PublishedArchive,pace: FiniteDuration,print: String => Unit): IO[Boolean] = for {
    heads <- Ref.of[IO,Report](Report())
    pieces <- Ref.of[IO,PiecesReport](PiecesReport(Map.empty))
    complete <- {
      def report(prefix: String): IO[Unit] = (heads.get,pieces.get).mapN((h,p) => s"$prefix ${h.counts} ${p.counts}").flatMap(line => IO(print(line)))
      def recordedHead(row: Source,outcome: Outcome): IO[Unit] = heads.updateAndGet(_.add(outcome)).flatMap { totals =>
        IO.whenA(outcome==Unrepresentable)(IO(print(s"search-fill unrepresentable session=${row.id}"))) *>
          IO.whenA(totals.examined%ProgressEvery==0)(report("search-fill progress"))
      }
      def recordedPieces(id: UUID,outcome: PieceResult,revisiting: Boolean): IO[Unit] =
        pieces.updateAndGet(report => if(revisiting) report.replaceStale(outcome) else report.add(outcome)).flatMap { totals =>
          val diagnostic=outcome match {
            case PieceResult.Entrance(PiecesFill.Outcome.NotIndexed(reason)) => IO(print(s"search-fill pieces-not-indexed reason=$reason session=$id"))
            case PieceResult.Entrance(PiecesFill.Outcome.Held(PiecesFill.Hold.StoredForm)) => IO(print(s"search-fill pieces-held reason=StoredForm session=$id"))
            case _ => IO.unit
          }
          diagnostic *> IO.whenA(!revisiting && totals.examined%ProgressEvery==0)(report("search-fill progress"))
        }
      def page(after: Option[UUID]): IO[Unit] = IO.blocking(readPage(after)).flatMap { rows =>
        rows.traverse_ { (row,needsWrite) =>
          (if(needsWrite) reconcile(row,retries) else IO.pure(Current)).flatMap(recordedHead(row,_))
        } *> rows.lastOption.fold(IO.unit)(last => IO.defer(page(Some(last._1.id))))
      }
      def checkLineages: IO[Unit] = IO.blocking(db.searchUnits.readForFill { (c,_,_) =>
        Sql.one(c,UnsafeLineages)(_.getLong(1)).get
      }).flatMap { count =>
        IO.whenA(count!=0)(IO(print(s"search-fill pieces-unsafe-lineages=$count")) *>
          IO.raiseError(DomainError("invalid-published-lineage","future piece intervals in published lineages")))
      }
      (IO.blocking(preflight()) *> page(None) *> checkLineages *> walkPieces(archive,pace,recordedPieces) *>
        (heads.get,pieces.get).mapN((h,p) => h.complete && p.complete)).guarantee(report("search-fill"))
    }
  } yield complete

  private def walkPieces(archive: PublishedArchive,pace: FiniteDuration,record: (UUID,PieceResult,Boolean) => IO[Unit]): IO[Unit] = {
    def attempt(id: UUID,left: Int): IO[PieceResult] = beforePieces(id) *> IO.interruptible(archive.installPublishedPieces(id))
      .map(PieceResult.Entrance.apply).handleErrorWith {
        case error if piecesBusy(error) =>
          if(left==0) IO.pure(PieceResult.Deferred) else IO.sleep(retryPause) *> IO.defer(attempt(id,left-1))
        case error => IO.raiseError(error)
      }
    def result(id: UUID,decision: PieceDecision): IO[PieceResult] = decision match {
      case PieceDecision.Current => IO.pure(PieceResult.Current)
      case PieceDecision.Absent => IO.pure(PieceResult.Entrance(PiecesFill.Outcome.Absent))
      case PieceDecision.Fill => attempt(id,retries)
    }
    def settle(id: UUID,outcome: PieceResult,revisiting: Boolean): IO[Unit] = record(id,outcome,revisiting) *>
      IO.whenA(pace>Duration.Zero && outcome==PieceResult.Entrance(PiecesFill.Outcome.Installed))(pauseAfterPieces(pace))
    def page(after: Option[UUID],stale: List[UUID]): IO[List[UUID]] = IO.blocking(db.searchUnits.readForFill { (c,pieces,_) =>
      readSources(c,after).map(row => row.id -> pieceDecision(row,pieces))
    }).flatMap { rows =>
      rows.foldLeftM(stale) { case (pending,(id,decision)) => result(id,decision).flatMap { outcome =>
        settle(id,outcome,revisiting=false).as(if(outcome==StalePieces) id::pending else pending)
      }}.flatMap(pending => rows.lastOption.fold(IO.pure(pending))(last => IO.defer(page(Some(last._1),pending))))
    }
    page(None,Nil).flatMap(_.reverse.traverse_ { id =>
      IO.blocking(db.searchUnits.readForFill { (c,pieces,_) =>
        Sql.one(c,s"SELECT $SourceColumns FROM ch_sources WHERE id=?",id)(source).fold(PieceDecision.Absent)(pieceDecision(_,pieces))
      }).flatMap(result(id,_)).flatMap(outcome => settle(id,outcome,revisiting=true))
    })
  }

  private[chronicle] def preflight(): Unit = {
    val keeps=resolution.decision match {
      case Adoption.Kept(_) | Adoption.Unverified(_,_) => true
      case Adoption.Adopted(_,_) => false
    }
    val saved=resolution.saved.filter(held => keeps && held.manifest.id==resolution.manifest.id)
      .getOrElse(throw DomainError("config",startFirst))
    try db.searchUnits.readForFill { (c,pieces,heads) =>
      val present=Sql.one(c,"""SELECT count(*) FROM pg_class r JOIN pg_namespace n ON n.oid=r.relnamespace
        WHERE n.nspname=current_schema() AND r.relname IN ('ch_schema_migrations','pony_retrieval_migrations','pony_retrieval_lex_rules')""")(_.getInt(1)).get
      Check(present==3,"migration-required",startFirst)
      val chronicle=Sql.rows(c,"SELECT version FROM ch_schema_migrations")(_.getInt(1)).toSet
      val retrieval=Sql.rows(c,"SELECT version FROM pony_retrieval_migrations")(_.getInt(1)).toSet
      val (_,version,markers)=PostgresLifecycle.searchFillSchema
      Check(markers.subsetOf(chronicle) && chronicle.max==version && retrieval==RetrievalVersions,
        "migration-required",startFirst)
      // A start may have adopted while the identity service was being asked. Verify, never resolve again.
      Check(EmbeddingLedger.saved(c).contains(saved),"config",startFirst)
      // Validate the startup bindings even on an empty corpus; a missing marker must not be made by the fill.
      val namespaces=List(SessionProjection.piecesNamespace,SessionProjection.headsNamespace)
        .map(name => Base64.getUrlEncoder.withoutPadding.encodeToString(name.getBytes(UTF_8)))
      Check(Sql.one(c,"SELECT count(*) FROM pony_retrieval_lex_rules WHERE namespace IN (?,?) AND ready",namespaces*)(_.getInt(1)).contains(namespaces.size),
        "migration-required",startFirst)
      pieces.collectionCheckpoint
      heads.collectionCheckpoint
      ()
    } catch {
      case e: RetrievalError if e.code=="config" => throw DomainError("migration-required",startFirst)
      case e: StorageFailure if e.state.exists(MissingSchemaState) => throw DomainError("migration-required",startFirst)
    }
  }

  private def readPage(after: Option[UUID]): List[(Source,Boolean)] = db.searchUnits.readForFill { (c,pieces,heads) =>
    readSources(c,after).map(row => row -> differs(row,pieces,heads))
  }

  private def reconcile(row: Source,left: Int): IO[Outcome] = beforeWrite(row.id) *> IO.blocking(write(row)).handleErrorWith {
    case error if busy(error) =>
      if(left==0) IO.pure(Deferred) else IO.sleep(retryPause) *> IO.defer(reconcile(row,left-1))
    case refused: ProjectionRefused if refused.getSuppressed.isEmpty => IO.pure(Unrepresentable)
    case error => IO.raiseError(error)
  }

  private def write(walked: Source): Outcome = db.searchUnits.writeJoined { (c,_,pieces,heads) =>
    tightenRepairLock(c)
    // Take the startup-sensitive relation locks before any row or advisory locks; do not queue behind DDL.
    Sql.exec(c,"LOCK TABLE ch_jobs IN ROW EXCLUSIVE MODE NOWAIT")
    Sql.exec(c,"LOCK TABLE ch_revision_info, ponygirls_indexing_preferences IN ACCESS SHARE MODE NOWAIT")
    Sql.exec(c,"LOCK TABLE ch_users, ch_uploads, ch_owner_targets, ch_sources IN ROW SHARE MODE NOWAIT")
    Check(Sql.one(c,"SELECT 1 FROM ch_users WHERE id=? FOR SHARE NOWAIT",walked.owner)(_ => true).nonEmpty,"internal","missing source owner")
    if(!PostgresMaintenance.ingestLock(c,walked.owner,walked.key)) throw new Busy
    Sql.one(c,"SELECT 1 FROM ch_uploads WHERE owner=? AND source_key=? AND phase='Open' FOR UPDATE NOWAIT",walked.owner,walked.key)(_ => ())
    // A rebuild can hold the target and source over its entire cohort. Yield rather than block the ingest mutex.
    Check(Sql.one(c,"SELECT 1 FROM ch_owner_targets WHERE owner=? FOR SHARE NOWAIT",walked.owner)(_ => true).nonEmpty,"internal","missing owner target profile")
    if(!IndexingPreferenceSql.tryLockRead(c,IndexingService.Chronicle,List(IndexingPreferenceSql.ownerKey(walked.owner))))
      throw new Busy
    val row=Sql.one(c,s"SELECT $SourceColumns FROM ch_sources WHERE id=? FOR NO KEY UPDATE NOWAIT",walked.id)(source)
      .getOrElse(throw DomainError("internal","missing walked source"))
    Check(row.owner==walked.owner && row.key==walked.key,"internal","source identity changed")
    val id=row.id.toString
    if(row.tombstone) {
      val detachedPieces=PiecesPurge.detach(pieces,id)
      val detachedHead=PiecesPurge.detach(heads,id)
      if(detachedPieces || detachedHead) Detached else Current
    } else {
      val held=heads.manifestHead(id)
      if(held.exists(_.pin.version==row.version)) Current
      else {
        try HeadDualWrite.install(heads,projection(c,row),s"chronicle-search-fill:$id:${row.version}")
        catch {
          case bad: RetrievalError if bad.code=="invalid" || bad.reason.contains(UnavailableReason.CapacityExceeded) =>
            // Escape the joint scope: capacity can be refused after earlier statements have written.
            throw new ProjectionRefused(bad)
        }
        if(held.isEmpty) Installed else Replaced
      }
    }
  }

  private def projection(c: Connection,row: Source): ponygirls.retrieval.SourceProjection = {
    val projected=Sql.rows(c,"SELECT metadata,source,completion,redacted,last_timestamp FROM ch_revision_info WHERE session_id=? AND revision=? LIMIT 2",row.id,row.revision) { r =>
      try {
        val info=SessionInfo(ContentView(row.revision,None),row.id,row.owner,row.revision,None,
          Wire.decode(Metadata.codecJson,Sql.json(r,"metadata")),Wire.decode(SourceIdentity.codecJson,Sql.json(r,"source")),
          Completion.parse(r.getString("completion")).getOrElse(throw DomainError("projection","invalid stored completion")),r.getBoolean("redacted"))
        SessionProjection.liveHead(info,Option(r.getString("last_timestamp")).map(Instant.parse))
      } catch {
        case bad: DomainError if bad.code=="invalid" || bad.code=="projection" => throw new ProjectionRefused(bad)
        case bad: DateTimeParseException => throw new ProjectionRefused(bad)
      }
    }
    projected match {
      case head::Nil => head
      case _ => throw new ProjectionRefused(DomainError("projection","expected one stored head projection"))
    }
  }
}

private[chronicle] object SearchFill {
  val Retries = 4
  val RetryPause = 100.millis
  private val RepairLockTimeout = 100.millis
  private[chronicle] def tightenRepairLock(c: Connection): Unit = {
    Sql.exec(c,ServerTimeout.tightenTransaction(ServerTimeout.Lock),RepairLockTimeout.toMillis)
    ()
  }
  private val PageSize = 128
  private val ProgressEvery = 1000
  private val RetrievalVersions = ponygirls.retrieval.postgres.PostgresRetrieval.migrationVersions.toSet
  private val MissingSchemaState = Set("42P01","42703")
  private val startFirst = "start the server or run migrate under this configuration first"
  private val SourceColumns = "id,owner,source_key,revision,tombstone,published"

  private[chronicle] def readSources(c: Connection,after: Option[UUID]): List[Source] = {
    val seek=if(after.nonEmpty) " WHERE id>?" else ""
    Sql.rows(c,s"SELECT $SourceColumns FROM ch_sources$seek ORDER BY id LIMIT ?",(after.toList :+ PageSize)*)(source)
  }

  private[chronicle] final case class Source(id: UUID,owner: String,key: String,revision: Int,tombstone: Boolean,published: Option[UUID]) {
    def version: String = revision.toString
  }
  private def source(row: ResultSet): Source = Source(row.getObject("id",classOf[UUID]),row.getString("owner"),row.getString("source_key"),
    row.getInt("revision"),row.getBoolean("tombstone"),Option(row.getObject("published",classOf[UUID])))
  private[chronicle] def differs(row: Source,pieces: RetrievalReads,heads: RetrievalReads): Boolean = {
    val id=row.id.toString
    if(row.tombstone) pieces.incarnation(id).live || heads.incarnation(id).live
    else !heads.manifestHead(id).exists(_.pin.version==row.version)
  }

  private[chronicle] val UnsafeLineages = """SELECT count(*) FROM ch_sources s JOIN ch_generations g ON g.id=s.published
    WHERE NOT s.tombstone AND g.lineage_version IS NOT NULL AND EXISTS(
      SELECT 1 FROM ch_lineage_segments i WHERE i.lineage=g.lineage AND i.kind='piece'
      AND (i.until>g.lineage_version OR (i.until IS NULL AND i.since>g.lineage_version)))"""

  def pace(arguments: List[String]): FiniteDuration = arguments match {
    case Nil => Duration.Zero
    case number::Nil if number.nonEmpty && number.forall(c => c>='0' && c<='9') =>
      number.toLongOption.filter(_<=Long.MaxValue/1.millis.toNanos).map(_.millis).getOrElse(throw paceError)
    case _ => throw paceError
  }
  private def paceError = DomainError("config","search-fill pace must be a non-negative whole number of milliseconds within the timer range")

  // Use the ordinary writer's count limit without maintaining a different limit for backfill.
  class PublishedArchive(db: Database,config: Config) extends PostgresArchive(db,config) {
    def installPublishedPieces(id: UUID): PiecesFill.Outcome = fillPieces(id,piecesCountLimit)
  }

  private enum PieceDecision { case Current,Absent,Fill }
  private def pieceDecision(row: Source,pieces: RetrievalReads): PieceDecision = row.published match {
    case Some(generation) if !row.tombstone =>
      if(pieces.manifestHead(row.id.toString).exists(_.pin.version.startsWith(s"$generation."))) PieceDecision.Current
      else PieceDecision.Fill
    case _ => PieceDecision.Absent
  }

  // A rollback or observation failure can be attached before or after a storage boundary wraps the refusal.
  @scala.annotation.tailrec
  private def cleanRefusal(error: Throwable): Boolean = if(error.getSuppressed.nonEmpty) false else {
    val origin=StorageFailure.reported(error)
    (origin eq error) || cleanRefusal(origin)
  }
  private def piecesBusy(error: Throwable): Boolean = StorageFailure.classOf(error).exists {
    case StorageFailureClass.ConflictWithWriter | StorageFailureClass.LockTimeout => cleanRefusal(error)
    case _ => false
  }
  private enum PieceResult {
    case Current, Deferred
    case Entrance(outcome: PiecesFill.Outcome)
  }
  private val StalePieces = PieceResult.Entrance(PiecesFill.Outcome.Stale)
  private final case class PiecesReport(totals: Map[PieceResult,Long]) {
    import PieceResult.*
    import PiecesFill.Outcome as O
    private def count(result: PieceResult): Long = totals.getOrElse(result,0L)
    def examined: Long = totals.values.sum
    def complete: Boolean = count(Deferred)==0 && count(StalePieces)==0
    def add(outcome: PieceResult): PiecesReport = copy(totals.updated(outcome,count(outcome)+1))
    def replaceStale(outcome: PieceResult): PiecesReport = {
      val pending=count(StalePieces)
      Check(pending>0,"internal","no stale pieces outcome to revisit")
      copy(totals.updated(StalePieces,pending-1)).add(outcome)
    }
    def counts: String = {
      val held=PiecesFill.Hold.values.map(reason => s"pieces-held-$reason=${count(Entrance(O.Held(reason)))}")
      val omitted=PiecesPreparationJournal.Reason.values.map(reason => s"pieces-not-indexed-$reason=${count(Entrance(O.NotIndexed(reason)))}")
      (List(s"pieces-examined=$examined",s"pieces-current=${count(Current)}",s"pieces-installed=${count(Entrance(O.Installed))}",
        s"pieces-already-installed=${count(Entrance(O.AlreadyInstalled))}",s"pieces-absent=${count(Entrance(O.Absent))}",
        s"pieces-stale=${count(StalePieces)}",s"pieces-deferred=${count(Deferred)}") ++ held ++ omitted).mkString(" ")
    }
  }

  private final class Busy extends RuntimeException
  private def busy(error: Throwable): Boolean = error.getSuppressed.isEmpty && (error match {
    case _: Busy => true
    // NOWAIT and a lock timeout anywhere in the unit can both reach the JDBC boundary as 55P03.
    case failure: StorageFailure => failure.failureClass==StorageFailureClass.LockTimeout
    // Inside its savepoint the writer groups 55P03 with deadlocks and serialization failures. Retry only the former.
    case IndexFailure(IndexFailureClass.ConflictWithWriter,None) => true
    case IndexFailure(IndexFailureClass.ConflictWithWriter,Some(sql: SQLException)) =>
      sql.getSuppressed.isEmpty && PostgresFailures.lockTimeout(sql)
    case _ => false
  })
  private final class ProjectionRefused(cause: Throwable) extends RuntimeException(cause)
  private enum Outcome { case Installed,Replaced,Current,Detached,Unrepresentable,Deferred }
  private final case class Report(installed: Long=0,replaced: Long=0,current: Long=0,detached: Long=0,unrepresentable: Long=0,deferred: Long=0) {
    def examined: Long = installed+replaced+current+detached+unrepresentable+deferred
    def complete: Boolean = unrepresentable==0 && deferred==0
    def counts: String = s"examined=$examined installed=$installed replaced=$replaced current=$current detached=$detached unrepresentable=$unrepresentable deferred=$deferred"
    def add(outcome: Outcome): Report = outcome match {
      case Outcome.Installed => copy(installed=installed+1)
      case Outcome.Replaced => copy(replaced=replaced+1)
      case Outcome.Current => copy(current=current+1)
      case Outcome.Detached => copy(detached=detached+1)
      case Outcome.Unrepresentable => copy(unrepresentable=unrepresentable+1)
      case Outcome.Deferred => copy(deferred=deferred+1)
    }
  }
}
