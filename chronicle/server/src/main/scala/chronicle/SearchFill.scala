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

  def run(print: String => Unit): IO[Boolean] = Ref.of[IO,Report](Report()).flatMap { totals =>
    def recorded(row: Source,outcome: Outcome): IO[Unit] = totals.updateAndGet(_.add(outcome)).flatMap { report =>
      IO {
        if(outcome==Unrepresentable) print(s"search-fill unrepresentable session=${row.id}")
        if(report.examined%ProgressEvery==0) print(s"search-fill progress ${report.counts}")
      }
    }
    def page(after: Option[UUID]): IO[Unit] = IO.blocking(readPage(after)).flatMap { rows =>
      rows.traverse_ { (row,needsWrite) =>
        (if(needsWrite) reconcile(row,retries) else IO.pure(Current)).flatMap(recorded(row,_))
      } *> rows.lastOption.fold(IO.unit)(last => IO.defer(page(Some(last._1.id))))
    }
    (IO.blocking(preflight()) *> page(None) *> totals.get.map(_.complete))
      .guarantee(totals.get.flatMap(report => IO(print(s"search-fill ${report.counts}"))))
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
      Check(RequiredChronicle.subsetOf(chronicle) && chronicle.max==ChronicleVersion && retrieval==RetrievalVersions,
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
    Sql.exec(c,ServerTimeout.tightenTransaction(ServerTimeout.Lock),RepairLockTimeout.toMillis)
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
  private val PageSize = 128
  private val ProgressEvery = 1000
  private val ChronicleVersion = 48
  // Includes marker 6 from ArchiveProjection.backfill and marker 36 from PostgresLifecycle.wordLists.
  private val RequiredChronicle = Set(2,3,6,8,9,14,17,20,21,22) ++ (24 to 29) ++ (31 to ChronicleVersion)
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
