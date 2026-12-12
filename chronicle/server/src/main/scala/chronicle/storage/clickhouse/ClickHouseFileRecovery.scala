package chronicle.storage.clickhouse

import chronicle.storage.files.{Cursor, EraseClaim, ObjectId, Shard}
import java.util.UUID
import ponygirls.clickhouse.{Columns, ReadView, Row, WriteView}
import scala.concurrent.duration.*

private[clickhouse] object ClickHouseFileRecovery {
  val ClaimUnit = "claimRawErase"
  val AckUnit = "ackRawErase"
  val OrphanAge: FiniteDuration = 7.days
  val PageSize = 32

  def waiting(view: ReadView, source: UUID): Boolean =
    view.range(ChronicleKinds.FileOwned.page(source)(None, 1)).nonEmpty
}

/** No deletion on a write failure or on mere absence of a name. The physical guard covers the fresh snapshot,
  * committed claim, durable unlink and matching acknowledgement, in that order. */
private[clickhouse] final class ClickHouseFileRecovery(storage: ClickHouseStorage, placement: ClickHouseFilePlacement) {
  import ChronicleKinds.*
  import ClickHouseFileRows.*
  import ClickHouseFileRecovery.*
  import Disposition.*

  private val binding = placement.binding
  private val bytes = placement.bytes
  private def claimed(id: ObjectId, key: Option[UUID]): EraseClaim.Ticket = EraseClaim.Ticket(binding, id, key.getOrElse(invalid()))
  private def rememberOrphan(view: WriteView, id: ObjectId): Unit = orphan(view, binding, id.shard) match {
    case Some(other) => check(other == id)
    case None => view.put(orphanRow(binding, id))
  }
  private def claim(view: WriteView, id: ObjectId, prior: Option[Entry], state: Disposition): EraseClaim.Ticket = {
    val key = UUID.randomUUID()
    if (state == OrphanClaim) rememberOrphan(view, id)
    view.put(objectRow(binding, Entry(id, state, prior.flatMap(_.owner), Some(key))))
    claimed(id, Some(key))
  }
  /** A name that was confirmed after its source's purge queue had drained (a held naming block that landed late) is
    * known work, not an orphan: put the source's queue marker back so the ordinary purge claims, erases and
    * acknowledges it. Only a confirmed name does this; a pending reservation stays quarantined. */
  private def requeue(view: WriteView, current: Entry): Unit = current.owner.foreach { owner =>
    val rows = view.getAll(Vector(Tombstone.name -> Tombstone.key(owner.source), PurgeQ.name -> PurgeQ.key(owner.source)), Nil).rows
    (rows(0), rows(1)) match {
      case (Some(tombstone), None) => view.put(Row(PurgeQ.name, PurgeQ.key(owner.source), tombstone.body, Columns.empty))
      case _ => ()
    }
  }
  private def erase(ticket: EraseClaim.Ticket, source: Option[UUID]): Unit = {
    check(ticket.root == binding)
    bytes.erase(ticket.id)
    storage.unit(AckUnit) { view =>
      checkRoot(view, binding)
      val current = get(view, binding, ticket.id).getOrElse(invalid())
      check(current.ticket.contains(ticket.claim))
      source match {
        case Some(owner) =>
          check(current.disposition == PurgeClaim && current.owner.exists(_.source == owner))
          check(view.get(Tombstone.name, Tombstone.key(owner)).nonEmpty)
          view.delete(FileOwned.name, FileOwned.key(owner, keyId(ticket.id)))
        case None =>
          check(current.disposition == OrphanClaim && orphan(view, binding, ticket.id.shard).contains(ticket.id))
          view.delete(FileOrphan.name, orphanKey(ticket.id.shard))
      }
      if (observed(view, binding, ticket.id).nonEmpty) view.delete(FileObserved.name, FileObserved.key(keyId(ticket.id)))
      // Do not forget the fence even when a random ID comes back after deletion.
      view.put(objectRow(binding, Entry(ticket.id, Erased, None, None)))
    }
  }

  /** A bounded continuation after a logical purge unit; a busy shard leaves the queue in place. */
  def continuePurge(): Boolean = {
    val next = storage.reading { view =>
      checkRoot(view, binding)
      view.range(PurgeQ.page()(None, 1)).headOption.flatMap { marker =>
        val source = Stored.id(PurgeQ, marker.key)
        view.range(FileOwned.page(source)(None, 1)).headOption.map(row => source -> ownedId(source, row))
      }
    }
    next.forall { (source, id) =>
      bytes.tryReclaim(id.shard) {
        val ticket = storage.unit(ClaimUnit) { view =>
          checkRoot(view, binding)
          check(view.get(Tombstone.name, Tombstone.key(source)).nonEmpty)
          view.get(FileOwned.name, FileOwned.key(source, keyId(id))).map { row =>
            check(ownedId(source, row) == id)
            val current = get(view, binding, id).filter(_.owner.exists(_.source == source)).getOrElse(invalid())
            current.disposition match {
              case Named => claim(view, id, Some(current), PurgeClaim)
              case PurgeClaim => claimed(id, current.ticket)
              case _ => invalid()
            }
          }
        }
        ticket.foreach(erase(_, Some(source)))
      }.nonEmpty
    }
  }

  /** Dark, unscheduled scan. Callers walk shards and pass through the issuing byte store's opaque continuation.
    * None outside the inner Option means the shard was busy, and the cursor was not used. */
  def scan(shard: Shard, after: Option[Cursor]): Option[Option[Cursor]] = {
    storage.reading(checkRoot(_, binding))
    bytes.tryReclaim(shard) {
      // A claim must be discoverable after unlink, when the directory can no longer resume it for us.
      val outstanding = storage.reading { view =>
        checkRoot(view, binding)
        orphan(view, binding, shard).map { id =>
          val current = get(view, binding, id).filter(_.disposition == OrphanClaim).getOrElse(invalid())
          claimed(id, current.ticket)
        }
      }
      outstanding.foreach(erase(_, None))
      val page = bytes.candidates(shard, after, PageSize)
      page.entries.map(_.id).distinct.foreach { id =>
        val ticket = storage.unit(ClaimUnit) { view =>
          checkRoot(view, binding)
          val current = get(view, binding, id)
          current.map(_.disposition) match {
            case Some(Named) => requeue(view, current.get); None
            case Some(PurgeClaim) => None
            case Some(OrphanClaim) =>
              rememberOrphan(view, id)
              Some(claimed(id, current.flatMap(_.ticket)))
            case other =>
              // Never update a Pending object row in the scan: if its older, in-flight name publishes late,
              // a new observation version would shadow the name at the current head even though we kept its bytes.
              observed(view, binding, id) match {
                case None => view.put(observation(binding, id, view.stamp)); None
                case Some(first) if other.contains(Pending) || view.stamp - first < OrphanAge.toMillis => None
                case Some(_) => Some(claim(view, id, current, OrphanClaim))
              }
          }
        }
        ticket.foreach(erase(_, None))
      }
      page.next
    }
  }
}
