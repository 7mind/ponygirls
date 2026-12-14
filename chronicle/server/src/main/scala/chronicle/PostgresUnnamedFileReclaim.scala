package chronicle

import cats.effect.IO
import chronicle.storage.files.*
import java.sql.Connection
import java.time.OffsetDateTime
import java.util.UUID
import scala.concurrent.duration.*

private[chronicle] object PostgresUnnamedFileReclaim {
  val MinimumAge: FiniteDuration = 168.hours
  val PageSize = 32
  private val Actionable = "tail IS NULL AND NOT erased"
  val HighKey = s"SELECT object_id FROM ch_file_objects WHERE $Actionable ORDER BY object_id DESC LIMIT 1"
  def pageQuery(seek: Boolean): String = {
    val after=if(seek) " AND object_id>decode(?,'hex')" else ""
    s"SELECT object_id FROM ch_file_objects WHERE $Actionable AND object_id<=decode(?,'hex')$after ORDER BY object_id LIMIT ?"
  }
  private val ReadCommitted = "SET TRANSACTION ISOLATION LEVEL READ COMMITTED"
  private val DurableWrite = s"$ReadCommitted, READ WRITE; SET LOCAL synchronous_commit TO on"

  private final case class Position(high: ObjectId,after: Option[ObjectId])
  private final case class Identity(id: ObjectId,root: RootBinding,generation: WriterGeneration,owner: ExtentOwner)
  private final case class Unnamed(identity: Identity,observed: Option[OffsetDateTime],oldEnough: Boolean,ticket: Option[UUID]) {
    def pending: Option[Pending] = for { stamp <- observed; claim <- ticket } yield Pending(identity,stamp,claim)
  }
  private final case class Pending(identity: Identity,observed: OffsetDateTime,ticket: UUID)
}

/** A database-owned, unnamed ID is never authority to erase until its exact pending ticket is confirmed.
  * Position is only a hint, serialized by disk maintenance leadership and never persisted. */
private[chronicle] final class PostgresUnnamedFileReclaim(db: Database,gate: PostgresFilePlacement.Gate,
    root: RootBinding,bytes: UnnamedReclaimBytes) {
  import PostgresUnnamedFileReclaim.*
  import PostgresFilePlacement.EraseAdmissionBusy
  import PostgresFileRows.{decodeBinding,invalid,requireMeta,uuid}
  import PostgresTransferFence.{tryUnnamedTransfer,unnamedReclaimActive}

  private var position=Option.empty[Position]
  private def readId(r: java.sql.ResultSet): ObjectId = ObjectId.fromBytes(r.getBytes(1))
  private def discover(lead: () => Boolean): Option[(Position,Vector[ObjectId])] = db.tryPlacementTransaction { c =>
    Sql.exec(c,s"$ReadCommitted, READ ONLY")
    // Never scan a frozen source, and keep the discovery transaction out of every shard scope.
    if(!tryUnnamedTransfer(c,sessionScoped=false) || !unnamedReclaimActive(c,root) || !lead()) None
    else position.orElse(Sql.one(c,HighKey)(readId).map(Position(_,None))).map { from =>
      val parameters=Seq[Sql.Param](from.high.hex) ++ from.after.map(_.hex) :+ PageSize
      (from,Sql.rows(c,pageQuery(from.after.nonEmpty),parameters*)(readId).toVector)
    }
  }.flatten

  def pass: IO[Unit] = IO.blocking(PostgresFileWrites.writerBoundary {
    bytes.withUnnamedMaintenance(root) { lead =>
      discover(lead).foreach { (from,ids) =>
        val atEnd=ids.size<PageSize || ids.lastOption.contains(from.high)
        if(ids.isEmpty) position=None
        ids.zipWithIndex.foreach { (id,index) =>
          // A fault can end this pass. The next pass still resumes after the attempted key (or wraps).
          position=Option.unless(atEnd && index==ids.size-1)(Position(from.high,Some(id)))
          reclaim(id)
        }
      }
    }
    ()
  })

  private def admitted[A](work: Connection => A): A = db.tryPlacementTransaction { c =>
    Sql.exec(c,DurableWrite)
    work(c)
  }.getOrElse(throw new EraseAdmissionBusy)

  private def locked(c: Connection,id: ObjectId): Option[Unnamed] = Sql.one(c,s"""SELECT reservation_binding,generation,
    reservation_source,reservation_scope,reservation_owner,reservation_file,first_observed_at,ticket,
    first_observed_at<=pg_catalog.clock_timestamp()-?::bigint*interval '1 second' AS old_enough
    FROM ch_file_objects WHERE object_id=decode(?,'hex') AND $Actionable FOR UPDATE SKIP LOCKED""",
    MinimumAge.toSeconds,id.hex) { r =>
    val binding=decodeBinding(r.getBytes("reservation_binding"))
    requireMeta(binding.contains(root),"unnamed raw reservation belongs to another root")
    val scope=OwnerScope.values.find(_.toString==r.getString("reservation_scope")).getOrElse(invalid("invalid raw reservation scope"))
    val owner=ExtentOwner(OwnerIdentity(uuid(r,"reservation_source"),scope,uuid(r,"reservation_owner")),r.getInt("reservation_file"))
    val key=Identity(id,root,WriterGeneration(uuid(r,"generation")),owner)
    Unnamed(key,Option(r.getObject("first_observed_at",classOf[OffsetDateTime])),r.getBoolean("old_enough"),Option(uuid(r,"ticket")))
  }

  private def changed(n: Int): Unit = requireMeta(n==1,"unnamed raw transition did not affect its locked row")
  private def decide(c: Connection,id: ObjectId): Option[Pending] = locked(c,id).flatMap { row =>
    row.pending.orElse(row.observed match {
      case None =>
        bytes.probeUnnamed(root,id)
        changed(Sql.exec(c,"UPDATE ch_file_objects SET first_observed_at=pg_catalog.clock_timestamp() WHERE object_id=decode(?,'hex')",id.hex))
        None
      case Some(stamp) if row.oldEnough =>
        bytes.probeUnnamed(root,id)
        val claim=UUID.randomUUID()
        changed(Sql.exec(c,"UPDATE ch_file_objects SET ticket=? WHERE object_id=decode(?,'hex')",claim,id.hex))
        Some(Pending(row.identity,stamp,claim))
      case _ => None
    })
  }

  private def exact(c: Connection,pending: Pending): Boolean =
    locked(c,pending.identity.id).flatMap(_.pending).contains(pending)

  private def reclaim(id: ObjectId): Unit = try {
    gate.tryUnnamedReclaim(id.shard,root) {
      bytes.tryReclaim(id.shard) {
        val ticket=PostgresFileWrites.confirmed[Option[Pending],Pending](record => admitted { c =>
          val result=decide(c,id)
          result.foreach(record)
          result
        })(pending => Option.when(admitted(c => exact(c,pending)))(Some(pending)))
        ticket.foreach { pending =>
          bytes.eraseUnnamed(root,id)
          admitted { c =>
            if(exact(c,pending)) changed(Sql.exec(c,"UPDATE ch_file_objects SET erased=true WHERE object_id=decode(?,'hex')",id.hex))
          }
        }
      }
    }
    ()
  } catch { case busy: EraseAdmissionBusy if busy.getSuppressed.isEmpty => () }
}
