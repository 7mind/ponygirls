package chronicle

import cats.effect.IO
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
  import SearchFillWalk.{HeadOutcome,PieceDecision}
  import HeadOutcome.*

  protected def beforeWrite(id: UUID): IO[Unit] = IO.unit
  protected def beforePieces(id: UUID): IO[Unit] = IO.unit
  protected def pauseAfterPieces(pace: FiniteDuration): IO[Unit] = IO.sleep(pace)

  def run(archive: PublishedArchive,pace: FiniteDuration,print: String => Unit): IO[Boolean] = {
    val lane=new SearchFillWalk.Lane {
      def preflight(): Unit = SearchFill.this.preflight()
      def heads(after: Option[UUID],limit: Int): List[(Source,Boolean)] = db.searchUnits.readForFill { (c,pieces,heads) =>
        readSources(c,after,limit).map(row => row -> differs(row,pieces,heads))
      }
      def repairHead(source: Source): HeadOutcome = try write(source) catch {
        case refused: ProjectionRefused if refused.getSuppressed.isEmpty => Unrepresentable
      }
      def headBusy(error: Throwable): Boolean = busy(error)
      def unsafeLineages(): Long = db.searchUnits.readForFill { (c,_,_) =>
        Sql.one(c,UnsafeLineages)(_.getLong(1)).get
      }
      def pieces(after: Option[UUID],limit: Int): List[(UUID,PieceDecision)] = db.searchUnits.readForFill { (c,pieces,_) =>
        readSources(c,after,limit).map(row => row.id -> pieceDecision(row,pieces))
      }
      def piece(id: UUID): PieceDecision = db.searchUnits.readForFill { (c,pieces,_) =>
        Sql.one(c,s"SELECT $SourceColumns FROM ch_sources WHERE id=?",id)(source).fold(PieceDecision.Absent)(pieceDecision(_,pieces))
      }
      def installPieces(id: UUID): PiecesFill.Outcome = archive.installPublishedPieces(id)
    }
    SearchFillWalk.run(lane,retries,retryPause,pace,print,beforeWrite,beforePieces,pauseAfterPieces)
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

  private def write(walked: Source): HeadOutcome = db.searchUnits.writeJoined { (c,_,pieces,heads) =>
    val row=lockWalked(c,walked)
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
  import SearchFillWalk.PieceDecision

  val Retries = 4
  val RetryPause = 100.millis
  private val RepairLockTimeout = 100.millis
  private[chronicle] def tightenRepairLock(c: Connection): Unit = {
    Sql.exec(c,ServerTimeout.tightenTransaction(ServerTimeout.Lock),RepairLockTimeout.toMillis)
    ()
  }
  private val RetrievalVersions = ponygirls.retrieval.postgres.PostgresRetrieval.migrationVersions.toSet
  private val MissingSchemaState = Set("42P01","42703")
  private val startFirst = "start the server or run migrate under this configuration first"
  // Both tombstone paths use the ingest guard order and reread the tombstone under the source lock.
  // The held walk must not perform an ordinary head repair if that observation moved.
  private def lockWalked(c: Connection,walked: Source): Source = {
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
    row
  }
  private[chronicle] def detachWalked(db: Database,walked: Source,point: PiecesSwitch.IndexPoint): Unit = try db.searchUnits.writeJoined { (c,_,pieces,heads) =>
    val row=lockWalked(c,walked)
    if(row!=walked || !row.tombstone || PiecesSwitch.point(pieces,row.id.toString)!=point) PublicationPieces.stale()
    PiecesPurge.detach(pieces,row.id.toString); PiecesPurge.detach(heads,row.id.toString); ()
  } catch { case e if busy(e) => throw StorageFailure(StorageFailureClass.ConflictWithWriter,None,e) }

  private val SourceColumns = "id,owner,source_key,revision,tombstone,published"

  private[chronicle] def readSources(c: Connection,after: Option[UUID]): List[Source] =
    readSources(c,after,SearchFillWalk.PageSize)

  private def readSources(c: Connection,after: Option[UUID],limit: Int): List[Source] = {
    val seek=if(after.nonEmpty) " WHERE id>?" else ""
    Sql.rows(c,s"SELECT $SourceColumns FROM ch_sources$seek ORDER BY id LIMIT ?",(after.toList :+ limit)*)(source)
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

  private[chronicle] def pieceDecision(row: Source,pieces: RetrievalReads): SearchFillWalk.PieceDecision = row.published match {
    case Some(generation) if !row.tombstone =>
      if(pieces.manifestHead(row.id.toString).exists(_.pin.version.startsWith(s"$generation."))) PieceDecision.Current
      else PieceDecision.Fill
    case _ => PieceDecision.Absent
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
}
