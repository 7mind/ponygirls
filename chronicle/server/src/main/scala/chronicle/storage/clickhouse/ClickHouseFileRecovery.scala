package chronicle.storage.clickhouse

import chronicle.storage.files.{Cursor, EraseClaim, ObjectId, Shard}
import java.util.UUID
import ponygirls.clickhouse.{ReadView, WriteView}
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
  private def claim(view: WriteView, id: ObjectId, prior: Option[Entry], state: Disposition): EraseClaim.Ticket = {
    val key = UUID.randomUUID()
    view.put(objectRow(binding, Entry(id, state, prior.flatMap(_.owner), Some(key))))
    claimed(id, Some(key))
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
        case None => check(current.disposition == OrphanClaim)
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
      val page = bytes.candidates(shard, after, PageSize)
      page.entries.map(_.id).distinct.foreach { id =>
        val ticket = storage.unit(ClaimUnit) { view =>
          checkRoot(view, binding)
          val current = get(view, binding, id)
          current.map(_.disposition) match {
            case Some(Named | PurgeClaim) => None
            case Some(OrphanClaim) => Some(claimed(id, current.flatMap(_.ticket)))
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
