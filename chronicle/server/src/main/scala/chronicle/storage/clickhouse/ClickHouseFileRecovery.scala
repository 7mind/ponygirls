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
  /** The scan's unlink of an orphan ticket: the raw byte store, which the seal of an inherited directory refuses. */
  private def eraseOrphan(ticket: EraseClaim.Ticket): Unit = {
    check(ticket.root == binding)
    bytes.erase(ticket.id)
    acknowledge(ticket, None)
  }
  /** A source's named object, by the ticket of its purge, through the named entry only. */
  private def eraseNamed(ticket: EraseClaim.Ticket, source: UUID, unlink: ClickHouseImportedFilesStart.Unlink): Unit = {
    check(ticket.root == binding)
    unlink(ticket)
    acknowledge(ticket, Some(source))
  }
  private def acknowledge(ticket: EraseClaim.Ticket, source: Option[UUID]): Unit = {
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
          current.upload.foreach { upload =>
            val owner = current.owner.getOrElse(invalid())
            ClickHouseUploadFiles.proofRows(view, current.id, owner).foreach((r, _) => view.delete(r.kind, r.key))
            val key = Part.key(upload.id, upload.ordinal)
            view.get(Part.name, key).map(ClickHouseUploadRows.part).filter(_.file.contains(current.id)).foreach { _ =>
              check(ClickHouseUploadRows.get(view, upload.id).forall(_.parts <= upload.ordinal))
              view.delete(Part.name, key)
            }
          }
          view.delete(FileOrphan.name, orphanKey(ticket.id.shard))
      }
      if (observed(view, binding, ticket.id).nonEmpty) view.delete(FileObserved.name, FileObserved.key(keyId(ticket.id)))
      // Do not forget the fence even when a random ID comes back after deletion.
      view.put(objectRow(binding, Entry(ticket.id, Erased, None, None)))
    }
  }

  private def checkUploadAck(view: WriteView, e: Entry, owner: Owner, writes: List[Row], removals: List[(String, String)]): Unit = {
    val proofKeys = ClickHouseFilePlacement.proofCuts(owner.start, owner.length).map((from, _) => UploadFileProof.name -> UploadFileProof.key(keyId(e.id), from))
    val observation = Option.when(observed(view, binding, e.id).nonEmpty)(FileObserved.name -> FileObserved.key(keyId(e.id)))
    val deletes = (proofKeys ++ removals.iterator ++ observation.iterator).toVector
    val rows = objectRow(binding, Entry(e.id, Erased, None, None)) :: writes
    val bytes = Measure.HeaderBytes + rows.iterator.map(Measure.of).sum + deletes.iterator.map((kind, key) => Measure.deletion(kind, key)).sum
    val versions = 1L + rows.size + deletes.size
    if (versions > view.unitLimits.rows || bytes > view.unitLimits.bytes || rows.exists(RawFiles.maxControlLine(_) > view.unitLimits.rowJson))
      RawFiles.oversized("upload-erase", s"the upload's erase acknowledgment needs $versions versions and $bytes measured bytes")
  }

  /** A bounded continuation after ending an attempt. A part remains the cursor through claim, unlink and ack. */
  def continueUpload(work: ClickHouseUploadMaintenance.PrivateErase): Boolean = ClickHouseImportedFilesStart.named(bytes, work.id) { unlink =>
    val ticket = storage.unit(ClaimUnit) { view =>
      checkRoot(view, binding)
      val current = get(view, binding, work.id).getOrElse(invalid())
      val marker = view.get(Part.name, Part.key(work.upload, work.ordinal)).map(ClickHouseUploadRows.part)
      if (current.disposition == Erased) {
        check(marker.forall(!_.file.contains(work.id)))
        None
      } else {
        val a = ClickHouseUploadRows.required(view, work.upload)
        check(ClickHouseUploadFiles.ended(a) && !a.cleaned && work.ordinal < a.parts)
        val part = marker.getOrElse(invalid())
        val owner = ClickHouseUploadFiles.validate(current, a, part)
        check(view.get(FileOwned.name, FileOwned.key(owner.source, keyId(work.id))).isEmpty)
        checkUploadAck(view, current, owner, List(ClickHouseUploadRows.partRow(part.copy(file = None))), Nil)
        current.disposition match {
          case UploadNamed =>
            val key = UUID.randomUUID()
            view.put(objectRow(binding, current.copy(disposition = UploadClaim, ticket = Some(key))))
            Some(claimed(work.id, Some(key)))
          case UploadClaim => Some(claimed(work.id, current.ticket))
          case _ => invalid()
        }
      }
    }
    ticket.foreach { access =>
      check(access.root == binding && access.id == work.id)
      unlink(access)
      storage.unit(AckUnit) { view =>
        checkRoot(view, binding)
        val current = get(view, binding, access.id).getOrElse(invalid())
        if (current.disposition != Erased) {
          check(current.disposition == UploadClaim && current.ticket.contains(access.claim))
          val a = ClickHouseUploadRows.required(view, work.upload)
          check(ClickHouseUploadFiles.ended(a) && !a.cleaned && work.ordinal < a.parts)
          val part = view.get(Part.name, Part.key(work.upload, work.ordinal)).map(ClickHouseUploadRows.part).getOrElse(invalid())
          val owner = ClickHouseUploadFiles.validate(current, a, part)
          ClickHouseUploadFiles.proofRows(view, current.id, owner).foreach((r, _) => view.delete(r.kind, r.key))
          view.put(ClickHouseUploadRows.partRow(part.copy(file = None)))
          if (observed(view, binding, current.id).nonEmpty) view.delete(FileObserved.name, FileObserved.key(keyId(current.id)))
          view.put(objectRow(binding, Entry(current.id, Erased, None, None)))
        }
      }
    }
  }.nonEmpty

  /** A bounded continuation after a logical purge unit; a busy shard leaves the queue in place. */
  def continuePurge(): Boolean = {
    val (upload, next) = storage.reading { view =>
      checkRoot(view, binding)
      view.range(PurgeQ.page()(None, 1)).headOption.fold((None, None): (Option[ClickHouseUploadMaintenance.PrivateErase], Option[(UUID, ObjectId)])) { marker =>
        val source = Stored.id(PurgeQ, marker.key)
        val upload = ClickHouseUploadMaintenance.pendingPurgeFile(view, marker.body, source)
        upload -> Option.when(upload.isEmpty)(view.range(FileOwned.page(source)(None, 1)).headOption.map(row => source -> ownedId(source, row))).flatten
      }
    }
    upload match {
      case Some(work) => continueUpload(work)
      case None => next.forall { (source, id) =>
        ClickHouseImportedFilesStart.named(bytes, id) { unlink =>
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
          ticket.foreach(eraseNamed(_, source, unlink))
        }.nonEmpty
      }
    }
  }

  /** The scanner can see a positively confirmed name which the current attempt never accepted (an old block
    * arrived after the frontier or marker was superseded). The pending shape does not authorize this path. */
  private def lateUpload(view: WriteView, e: Entry): Option[EraseClaim.Ticket] = {
    val upload = e.upload.getOrElse(invalid())
    val a = ClickHouseUploadRows.get(view, upload.id)
    val p = view.get(Part.name, Part.key(upload.id, upload.ordinal)).map(ClickHouseUploadRows.part)
    (a, p) match {
      case (Some(attempt), Some(marker)) if marker.file.contains(e.id) && attempt.parts > upload.ordinal =>
        ClickHouseUploadFiles.validate(e, attempt, marker)
        check(!attempt.cleaned && attempt.phase != chronicle.api.UploadPhase.Committed)
        None
      case _ =>
        val owner = e.owner.getOrElse(invalid())
        check(view.get(FileOwned.name, FileOwned.key(owner.source, keyId(e.id))).isEmpty)
        val releases = List(FileOrphan.name -> orphanKey(e.id.shard)) ++
          p.filter(_.file.contains(e.id)).map(_ => Part.name -> Part.key(upload.id, upload.ordinal))
        checkUploadAck(view, e, owner, Nil, releases)
        val ticket = UUID.randomUUID()
        rememberOrphan(view, e.id)
        view.put(objectRow(binding, e.copy(disposition = OrphanClaim, ticket = Some(ticket))))
        Some(claimed(e.id, Some(ticket)))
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
      outstanding.foreach(eraseOrphan)
      val page = bytes.candidates(shard, after, PageSize)
      page.entries.map(_.id).distinct.foreach { id =>
        val ticket = storage.unit(ClaimUnit) { view =>
          checkRoot(view, binding)
          val current = get(view, binding, id)
          current.map(_.disposition) match {
            case Some(Named) => requeue(view, current.get); None
            case Some(PurgeClaim | UploadClaim) => None
            case Some(UploadNamed) => lateUpload(view, current.get)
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
        ticket.foreach(eraseOrphan)
      }
      page.next
    }
  }
}
