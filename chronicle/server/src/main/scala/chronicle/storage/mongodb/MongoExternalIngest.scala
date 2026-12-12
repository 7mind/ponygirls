package chronicle.storage.mongodb

import chronicle.{DomainError, OwnerTarget, StorageFailure, StorageFailureClass}
import chronicle.api.{IngestReceipt, IngestRequest}
import chronicle.storage.files.{ExtentOwner, ImmutableBytes, OwnerIdentity, OwnerScope}
import java.util.UUID
import ponygirls.mongodb.{ReadUnit, WriteUnit}
import MongoExtentRows.{Cost, Tail, invalid}
import MongoFilePlacement.{External, boundary, fresh, view}

/** Complete ingest names and publishes only in the archive switch. An abandoned ingest may have written
  * transcript rows and reserved empty extent tails; it never leaves a named raw delta that needs adoption. */
private[mongodb] final class MongoExternalIngest(storage: StorageUnits, external: External, decide: ReadUnit => Ingested,
    owner: String, key: String, request: IngestRequest, digest: String, head: Option[HeadLayout], input: IngestCut) {
  private val cut = input.native
  private val source = cut.revision.source
  private val owned = IngestOwner(UUID.randomUUID(), source)
  private val identity = OwnerIdentity(source, OwnerScope.Writer, owned.attempt)
  private val token = fresh(identity)
  private val limits = storage.limits
  private val MaxObject = ImmutableBytes.MaxObjectBytes
  private val files = cut.revision.files.iterator.zip(cut.raw).zipWithIndex.map { case ((file, start), index) =>
    (ExtentOwner(identity, index), start, file.bytes)
  }.toVector
  private def naming(r: ReadUnit, admitted: Ingested.Admitted): Naming = Ingest.naming(r, storage.ownerIndexing(r, owner, None), limits.jobs.checkpoints,
    owner, key, request, digest, admitted.target, admitted.source, cut, joined = storage.namingSearchUnits.nonEmpty)
  private def companion(r: ReadUnit, admitted: Ingested.Admitted, n: Naming): Cost = {
    val expiry = admitted.expiring.fold(Cost.empty) { a =>
      external.replaceCost(UploadRows.attempts, UploadRows.encode(a), UploadRows.encode(a.end(r.now, chronicle.api.UploadPhase.Expired, None)))
    }
    external.publicationCost(n, expiry + external.deleteCost(Ingests.collection))
  }
  private def sizes(start: Long, end: Long): Iterator[Long] = Iterator.iterate(start)(at => at + math.min(MaxObject, end - at))
    .takeWhile(_ < end).map(at => math.min(MaxObject, end - at))
  private def counts(n: Cost): Unit = {
    val objects = files.iterator.map { (_, from, end) => if (end == from) 0L else (end - from - 1L) / MaxObject + 1L }.sum
    val nonempty = files.count((_, from, end) => from < end)
    limits.unit.admit(n.documents + 2L * files.size + nonempty + 2L * objects,
      n.entries + 8L * files.size + 2L * nonempty + 6L * objects)
  }
  private def selected(r: ReadUnit, o: ExtentOwner, end: Long): Tail = external.selected(r, o)
    .filter(t => t.generation == token.generation && t.end == end).getOrElse(invalid("missing ingest staging tail"))

  def run(): IngestReceipt = boundary {
    var replay = Option.empty[IngestReceipt]
    def judged[A](name: String, first: Boolean = false)(work: (WriteUnit, Ingested.Admitted) => A): Option[A] = {
      if (replay.nonEmpty) None else storage.unit(name) { w => decide(w) match {
        case Ingested.Replayed(receipt) => Left(receipt)
        case admitted: Ingested.Admitted =>
          val earlier = Ingests.get(w, owner, key)
          if (first && admitted.source.isEmpty && earlier.exists(_.source != source)) throw Ingest.overtaken
          if (!first && !earlier.contains(owned)) throw Ingest.overtaken
          Right(work(w, admitted))
      }} match {
        case Left(receipt) => replay = Some(receipt); None
        case Right(result) => Some(result)
      }
    }
    def projected(w: WriteUnit, base: Cost, beforeReserve: Boolean): Cost = {
      files.iterator.foldLeft(base) { case (cost, (o, from, end)) =>
        val tail = if (beforeReserve) external.plannedTail(o, token, view(cut.epoch, o.fileIndex, from)) else selected(w, o, from)
        val (charged, planned) = sizes(from, end).foldLeft((cost, tail)) { case ((sum, held), size) =>
          (sum + external.plannedName(held, size), held.copy(end = held.end + size))
        }
        charged + (if (beforeReserve) external.plannedInitialPublish(w, planned) else external.plannedPublish(w, planned))
      }
    }
    var clearing = judged(Ingest.FirstUnit, first = true) { (w, admitted) =>
      val named = naming(w, admitted)
      val base = companion(w, admitted, named)
      counts(base)
      external.budget.admit(projected(w, base, beforeReserve = true))
      val old = Ingests.lease(w, owner, key)
      Ingests.put(w, owner, key, IngestLease(owned, old.flatMap(_.uploadTail)))
      old.fold(Vector.empty[(Collection, org.bson.conversions.Bson)])(_ => Ingest.unnamed(source, head, raw = false))
    }.getOrElse(Vector.empty)
    while (clearing.nonEmpty && replay.isEmpty) judged(Ingest.ClearingUnit) { (w, _) =>
      // A sweep may already have cleared the carried upload's transcript. Drop its obligation only with
      // the last deletion, and only from this ingest's lease.
      val debt = Ingests.lease(w, owner, key).flatMap(_.uploadTail).size
      val remaining = Ingest.clear(w, clearing, limits.unit.documents.toLong - debt,
        limits.unit.indexEntries.toLong - debt * Ingests.collection.entries, limits.content)
      if (remaining.isEmpty && debt != 0) Ingests.put(w, owner, key, owned)
      remaining
    }.foreach(clearing = _)
    val documents = input.transcript().buffered
    while (replay.isEmpty && documents.hasNext) {
      val rows = Ingest.batch(documents, limits.unit.documents.toLong, limits.unit.indexEntries.toLong, limits.content.unitBytes)
      judged(Ingest.ContentUnit) { (w, _) =>
        limits.unit.admit(rows.size.toLong, Ingest.entries(rows))
        Ingest.insert(w, rows, limits.content)
      }
    }
    files.foreach { (file, from, _) => judged(MongoExternalIngest.ReserveUnit) { (w, _) =>
      external.joined(w, Cost.empty) { external.extent.reserve(w, file, token, view(cut.epoch, file.fileIndex, from), None) }
    }}
    judged(MongoExternalIngest.AdmitUnit) { (w, a) =>
      external.budget.admit(projected(w, companion(w, a, naming(w, a)), beforeReserve = false))
    }
    replay.getOrElse {
      try external.extent.staging(token) {
        val prepared = files.iterator.zip(input.deltas()).flatMap { case ((file, from, end), bytes) =>
          if (end - from != bytes.length) invalid("ingest file delta length changed")
          var at = 0
          sizes(from, end).map { size =>
            val begin = at
            at += Math.toIntExact(size)
            (file, from + begin, external.extent.prepare(token, external.blocks(bytes, begin, at)))
          }
        }.toVector
        judged(Ingest.NamingUnit) { (w, admitted) =>
          val named = naming(w, admitted)
          val base = companion(w, admitted, named)
          MongoHeadDualWrite.naming(storage, w, cut.revision, owner) {
            val cost = projected(w, base, beforeReserve = false)
            (cost.documents, cost.entries)
          } {
            external.joined(w, base) {
              prepared.foreach((o, at, made) => external.extent.name(w, o, at, made))
              files.foreach((o, _, end) => external.extent.publish(w, o, token, end))
            }
            admitted.expiring.foreach(UploadRows.expire(w, _))
            named.write(w)
            Ingests.delete(w, owner, key)
            named.receipt
          }
        }.orElse(replay).getOrElse(throw DomainError("internal", "external ingest ended without naming"))
      } catch {
        case failed if StorageFailure.classOf(failed).contains(StorageFailureClass.OutcomeUnknown) =>
          storage.reading(w => Receipts.get(w, source, request.requestId).filter(_.digest == digest).map(_.receipt)).getOrElse(throw failed)
      }
    }
  }
}
private[mongodb] object MongoExternalIngest {
  val ReserveUnit = "ingestExtentReserve"
  val AdmitUnit = "ingestExtentAdmit"
}
