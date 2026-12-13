package chronicle

import cats.effect.IO
import cats.syntax.all.*
import java.sql.Connection
import java.util.UUID
import chronicle.storage.files.ImmutableBytes

/** Physical work discovers candidates only from committed inventory. Archive proofs and companion cleanup
  * commit before any shard scope is entered; reclaim itself takes a fresh claim and acknowledgement unit.
  * A busy or stale candidate ends that tail's work for the pass, never a loop on an unchanged cursor. */
private[chronicle] final class PostgresFileCleanup(db: Database,writers: PostgresFileWrites.Staging,armUnnamedReclaim: Boolean) {
  import PostgresFilePlacement.{EraseAdmissionBusy,EraseUnit,EraseUnits,ReclaimResult}
  import PostgresUploads.FileSweep
  import PostgresFileRows.uuid
  import PostgresMaintenance.ingestLock

  private val selected=writers.selected
  private val placement=selected.placement
  private val unnamed=Option.when(armUnnamedReclaim)(selected.unnamedReclaim(db,writers.gate))
  def reclaimUnnamed: IO[Unit] = unnamed.fold(IO.unit)(_.pass)
  private val pageSize=ImmutableBytes.MaxPageSize
  private val units=new EraseUnits {
    def gate: PostgresFilePlacement.Gate = writers.gate
    def read[A](work: Connection => A): A = admitted(c => readSnapshot(c)(work))
    def write[A](step: EraseUnit)(work: Connection => A): A = admitted(work)
  }
  private def admitted[A](work: Connection => A): A = db.tryPlacementTransaction(work).getOrElse(throw new EraseAdmissionBusy)
  private def snapshot[A](work: Connection => A): A = db.transaction(c => readSnapshot(c)(work))
  private def readSnapshot[A](c: Connection)(work: Connection => A): A = {
    c.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ)
    c.setReadOnly(true)
    work(c)
  }
  private def pages[A](load: Option[UUID] => Vector[A],id: A => UUID)(work: A => IO[Unit]): IO[Unit] = {
    def from(after: Option[UUID]): IO[Unit] = IO.blocking(load(after)).flatMap { page =>
      page.traverse_(work) *> IO.defer(if(page.size==pageSize) from(page.lastOption.map(id)) else IO.unit)
    }
    from(None)
  }
  private def seek(column: String,after: Option[UUID]): String = if(after.isDefined) s" AND $column>?" else ""
  private final case class Work(id: UUID,owner: String,key: String)
  private def works(c: Connection,query: String,after: Option[UUID]): Vector[Work] =
    Sql.rows(c,query,(after.toList :+ pageSize)*)(r => Work(uuid(r,"id"),r.getString("owner"),r.getString("source_key"))).toVector
  private def withIngest[A](item: Work)(f: Connection => A): IO[Option[A]] = IO.blocking(db.trySweepTransaction { c =>
    Option.when(ingestLock(c,item.owner,item.key))(f(c))
  }.flatten)

  /** A committed tombstone and absence of revisions establish permanent retirement, independent of epochs. */
  def deletePurged(deleteEpoch: (UUID,String,String) => IO[Unit]): IO[Unit] = {
    def sources(after: Option[UUID]): Vector[Work] = snapshot(c => works(c,
      s"SELECT id,owner,source_key FROM ch_sources WHERE tombstone${seek("id",after)} ORDER BY id LIMIT ?",after))
    pages[Work](sources,_.id) { item =>
      withIngest(item) { c =>
        placement.retireSourceWhen(c,item.id) {
          // Purge does not take this ingest lock. An open (and a part) can slip between its abort and
          // tombstone; a surviving live attempt still checks its staged digest before it notices the purge.
          val live=Sql.one(c,"""SELECT 1 FROM ch_uploads WHERE owner=? AND source_key=? AND phase='Open'
            AND expires_at>clock_timestamp() LIMIT 1""",item.owner,item.key)(_ => true).nonEmpty
          PostgresFileRows.requireBinding(PostgresFileRows.source(c,item.id,lock=false).flatMap(_._1),Some(selected.binding))
          !live
        }
      }.flatMap(_.filter(identity).traverse_ { _ =>
        pages[UUID](after => snapshot(c => Sql.rows(c,
          s"SELECT id FROM ch_epochs WHERE session_id=?${seek("id",after)} ORDER BY id LIMIT ?",
          ((Seq[Sql.Param](item.id) ++ after.toList) :+ pageSize)*)(uuid(_,"id")).toVector),identity)(
          epoch => deleteEpoch(epoch,item.owner,item.key)) *>
          pages[UUID](after => snapshot(c => placement.tails(c,item.id,after,pageSize)),identity)(drain)
      })
    }
  }

  def sweepUploads: IO[Unit] = {
    def attempts(after: Option[UUID]): Vector[Work] = snapshot(c => works(c,s"""SELECT id,owner,source_key FROM ch_uploads
      WHERE ((phase='Open' AND expires_at<=clock_timestamp()) OR (phase<>'Open' AND NOT cleaned))${seek("id",after)}
      ORDER BY id LIMIT ?""",after))
    def sweep(item: Work): IO[Unit] = withIngest(item)(PostgresUploads.retireForSweep(_,item.id,selected)).flatMap {
      case Some(FileSweep.MoreCompanions) => sweep(item)
      case Some(FileSweep.Retired(owner)) =>
        pages[UUID](after => snapshot(c => placement.endedTails(c,owner,after,pageSize)),identity)(drain) *>
          withIngest(item)(PostgresUploads.finishFileSweep(_,item.id,selected)).void
      case _ => IO.unit
    }
    pages[Work](attempts,_.id)(sweep)
  }

  private def drain(tail: UUID): IO[Unit] = IO.blocking(snapshot(c => placement.next(c,tail))).flatMap(_.traverse_ { candidate =>
    IO.blocking(PostgresFileWrites.writerBoundary(placement.reclaim(units,candidate.id,Some(candidate.generation)))).flatMap {
      case ReclaimResult.Erased => drain(tail)
      case ReclaimResult.Busy | ReclaimResult.Skipped => IO.unit
    }
  })
}
