package chronicle.storage.mongodb

import chronicle.*
import chronicle.api.*
import chronicle.storage.files.{ImmutableBytes, WriterToken}
import java.nio.charset.StandardCharsets.UTF_8
import java.time.Instant
import java.util.UUID
import ponygirls.mongodb.{ReadUnit, WriteUnit}
import scala.collection.mutable
import MongoExtentRows.{Cost, Tail, invalid}
import MongoFilePlacement.{External, boundary, fresh, view}
import MongoExternalFileRows.{extentOwner, shaHeader, shaLength}

private[mongodb] final class MongoExternalUploads(storage: MongoStorage, placement: External, config: Config, policy: UploadPolicy,
    known: (ReadUnit, String, UUID) => MongoUpload, source: (ReadUnit, MongoUpload) => Option[StoredSource],
    head: (ReadUnit, MongoUpload) => Option[HeadLayout], target: (ReadUnit, String) => OwnerTarget) {
  import UploadRows.*
  private val limits = storage.limits
  private val bounds = limits.unit
  private def state(a: MongoUpload): UploadState = Uploads.state(a, UploadPolicy.limits(config))
  private def base(r: ReadUnit, a: MongoUpload): Option[HeadLayout] = if (a.declaration.base.nonEmpty) head(r, a) else None
  private def epoch(a: MongoUpload, previous: Option[HeadLayout]): ContentEpoch =
    previous.fold(ContentEpoch(a.source, a.declaration.expectedRevision + 1))(_.extent.epoch)
  private def tail(r: ReadUnit, a: MongoUpload): Option[Tail] = placement.selected(r, extentOwner(a))
  private def selected(r: ReadUnit, a: MongoUpload): Tail = tail(r, a).filter(_.end == a.rawEnd).getOrElse(invalid("missing upload extent tail"))
  private def token(held: Tail): WriterToken = WriterToken(held.owner.identity, held.generation, held.shard)
  private def resumed(r: ReadUnit, a: MongoUpload): ResumableSha256 = {
    val end = shaLength(a.rawState)
    if (end != a.rawEnd || end < 0L) invalid("upload SHA length disagrees with the archive")
    val from = end - (end & 63L)
    val bytes = if (from == end) Array.emptyByteArray else tail(r, a) match {
      case Some(found) if found.end == end => placement.privateWindow(r, found, from, end)
      case Some(_) => invalid("upload tail disagrees with the SHA length")
      case None =>
        val previous = base(r, a).getOrElse(invalid("upload SHA is missing its base"))
        placement.window(r, previous.extent.epoch, 0, previous.files.head.bytes, from, end)
    }
    ResumableSha256.resume(a.rawState ++ bytes)
  }
  private def batches(rows: Iterator[Written])(work: Vector[Written] => Unit): Unit = {
    val pending = rows.buffered
    while (pending.hasNext) {
      val next = Ingest.batch(pending, bounds.documents.toLong, bounds.indexEntries.toLong, limits.content.unitBytes)
      work(next)
    }
  }
  private def insert(w: WriteUnit, batch: Vector[Written]): Unit = {
    bounds.admit(batch.size.toLong, Ingest.entries(batch))
    Ingest.insert(w, batch, limits.content)
  }

  def append(owner: String, id: UUID, sent: UploadPart, bodyBytes: Long): UploadState = boundary {
    val received = Uploads.received(sent, bodyBytes, config)
    val raw = sent.raw.getBytes(UTF_8)
    val writer = UUID.randomUUID()
    val ordinal = sent.ordinal
    def checked(r: ReadUnit, a: MongoUpload): Option[UploadState] = {
      Uploads.writable(a).foreach(error => throw error)
      source(r, a)
      if (ordinal < a.parts) { Uploads.replayed(part(r, id, ordinal).digest, sent); Some(state(a)) }
      else { Uploads.admitted(config, a, sent, received); None }
    }
    def updated(a: MongoUpload, now: Instant, state: Array[Byte]): MongoUpload = a.copy(parts = a.parts + 1,
      messages = a.messages + received.messages.size, rawBytes = a.rawBytes + received.rawBytes, recordEnd = a.recordEnd + received.records,
      rawState = state, chain = MessageChain.extend(a.chain, received.messages), maxRecordIndex = math.max(a.maxRecordIndex, received.maxRecordIndex.getOrElse(-1)),
      lastPart = Some(sent.sha256), last = (a.last ++ received.messageTime).maxOption, expires = now.plusMillis(policy.ttl.toMillis), observed = now, partWriter = None)
    lazy val body = MongoExternalFileRows.encode(received)
    lazy val marker = Part(writer, body.length, sent.sha256)
    def charge(a: MongoUpload, after: MongoUpload): Cost = placement.insertCost(parts, partDocument(id, ordinal, marker)) +
      placement.replaceCost(attempts, encode(a), encode(after))
    val max = ImmutableBytes.MaxObjectBytes.toInt
    def offsets: Iterator[(Int, Int)] = Iterator.iterate(0)(at => at + math.min(max, raw.length - at)).takeWhile(_ < raw.length)
      .map(at => at -> (at + math.min(max, raw.length - at)))
    def admitAcceptance(a: MongoUpload, held: Tail, now: Instant): Unit = {
      val (cost, _) = offsets.foldLeft((charge(a, updated(a, now, a.rawState)), held)) { case ((cost, t), (from, end)) =>
        (cost + placement.plannedName(t, end.toLong - from), t.copy(end = t.end + (end.toLong - from)))
      }
      placement.budget.admit(cost)
    }
    val initial = storage.unit(MongoExternalUploads.ReservePart) { w =>
      val a = known(w, owner, id)
      if (!a.live(w.now) && a.phase == UploadPhase.Open) { expire(w, a); Left(Uploads.expired) }
      else checked(w, a) match {
        case Some(found) => Right(Left(found))
        case None =>
          val previous = base(w, a)
          if (duplicates(w, a, previous.map(_.extent), received.messages.map(_.id))) throw Uploads.duplicateIds
          val owned = extentOwner(a)
          val next = MongoFilePlacement.token(owned.identity, writer)
          val original = tail(w, a)
          val prefix = view(epoch(a, previous), 0, a.rawEnd)
          val planned = original.fold(placement.plannedTail(owned, next, prefix)) { old =>
            if (old.end != a.rawEnd) invalid("upload tail disagrees with part marker")
            old.copy(generation = next.generation, shard = next.shard)
          }
          val reserved = a.copy(partWriter = Some(writer))
          admitAcceptance(reserved, planned, w.now)
          if (!a.live(freshTime(w, id))) throw Uploads.expired
          placement.joined(w, placement.replaceCost(attempts, encode(a), encode(reserved))) {
            original match {
              case None => placement.extent.reserve(w, owned, next, prefix, None); ()
              case Some(old) => placement.extent.takeOver(w, owned, token(old), next)
            }
          }
          put(w, reserved)
          Right(Right(next -> a.partWriter))
      }
    }.fold(error => throw error, identity)
    initial.fold(identity, (next, earlier) => {
      var replay = Option.empty[UploadState]
      def continuing[A](name: String)(work: (WriteUnit, MongoUpload, Tail) => A): Option[A] = if (replay.nonEmpty) None else storage.unit(name) { w =>
        val a = known(w, owner, id)
        checked(w, a).toLeft {
          if (!a.live(w.now)) throw Uploads.expired
          if (!a.partWriter.contains(writer)) throw Ingest.overtaken
          val held = selected(w, a)
          if (token(held) != next) throw Ingest.overtaken
          work(w, a, held)
        }
      } match {
        case Left(found) => replay = Some(found); None
        case Right(result) => Some(result)
      }
      continuing(MongoExternalUploads.AdmitPart)((w, a, held) => admitAcceptance(a, held, w.now))
      earlier.foreach { previous =>
        val range = Keys.under(Keys.id(id), Keys.number(ordinal), Keys.id(previous))
        var clearing = Vector(MongoExternalFileRows.structured.collection -> range, messageIds -> range)
        while (replay.isEmpty && clearing.nonEmpty) continuing(MongoUploads.PartClearUnit) { (w, _, _) =>
          Ingest.clear(w, clearing, bounds.documents.toLong, bounds.indexEntries.toLong, limits.content)
        }.foreach(clearing = _)
      }
      val rows = MongoExternalFileRows.structured.writes(blob(id, ordinal, writer), 0L, body, limits.content.rawBytes) ++
        names(id, ordinal, writer, received.messages.iterator.map(_.id))
      batches(rows.takeWhile(_ => replay.isEmpty)) { batch => continuing(MongoUploads.PartCopyUnit)((w, _, _) => insert(w, batch)) }
      replay.getOrElse {
        try placement.extent.staging(next) {
          val prepared = offsets.map { (from, until) => (from, placement.extent.prepare(next, placement.blocks(raw, from, until))) }.toVector
          continuing(MongoUploads.PartAcceptUnit) { (w, a, _) =>
            // Hold the real acceptance unit for the contract, not the earlier writer reservation.
            storage.uploadPartChecked()
            val hash = shaHeader(resumed(w, a).update(raw).state)
            val now = freshTime(w, id)
            if (!a.live(now)) throw Uploads.expired
            val after = updated(a, now, hash)
            placement.joined(w, charge(a, after)) {
              prepared.foreach((from, made) => placement.extent.name(w, extentOwner(a), a.rawEnd + from, made))
            }
            record(w, id, ordinal, marker)
            put(w, after)
            state(after)
          }.orElse(replay).getOrElse(invalid("upload ended without an ordinal outcome"))
        } catch {
          case failed if StorageFailure.classOf(failed).contains(StorageFailureClass.OutcomeUnknown) =>
            storage.reading { r =>
              val a = known(r, owner, id)
              if (a.parts > ordinal && acceptedBy(r, id, ordinal, writer)) Some(state(a)) else None
            }.getOrElse(throw failed)
        }
      }
    })
  }

  def commit(start: MongoUpload): IngestReceipt = boundary {
    val (owner, key, id) = (start.owner, start.key, start.id)
    val owned = IngestOwner(id, start.source)
    val writer = UUID.randomUUID()
    val envelope = Uploads.envelope(start.declaration)
    val ordinal = start.declaration.expectedRevision + 1
    def check(r: ReadUnit): Either[IngestReceipt, MongoUpload] = {
      val a = known(r, owner, id)
      a.receipt.toLeft {
        Uploads.writable(a).foreach(error => throw error)
        if (a.parts != start.parts) throw Ingest.overtaken
        a
      }
    }
    def privateRead[A](work: (ReadUnit, MongoUpload) => A): Either[IngestReceipt, A] = storage.reading(r => check(r).map(a => work(r, a)))
    def load(index: Int): MongoExternalFileRows.PartData = privateRead((r, _) => MongoExternalFileRows.read(r, id, index)).fold(_ => throw Ingest.overtaken, identity)
    def validation(): Either[IngestReceipt, Option[DomainError]] = privateRead { (r, a) =>
      val completed = a.copy(rawState = resumed(r, a).state)
      val primary = Uploads.failing(completed, 0L)
      (completed, primary)
    }.map { (completed, primary) => primary.orElse {
      val waiting = mutable.Map.empty[String, String]
      (0 until start.parts).foreach(index => load(index).messages.iterator.flatMap(_.parentId).foreach(parent => waiting.update(Uploads.key(parent), parent)))
      (0 until start.parts).iterator.takeWhile(_ => waiting.nonEmpty).foreach(index => load(index).keys.foreach(waiting.remove))
      if (waiting.nonEmpty) privateRead { (r, a) => base(r, a).foreach { previous =>
        waiting.valuesIterator.filter(_.length <= MessageIdChars).toVector.grouped(LookupIds).foreach { batch =>
          baseMessages(r, previous.extent, batch.toList).foreach(id => waiting.remove(Uploads.key(id)))
        }
        if (waiting.nonEmpty) MongoUploads.rawRecords(r, previous, previous.files.head.bytes, placement, None) { ids =>
          UploadValidation.parentKeys(ids).foreach(id => waiting.remove(Uploads.key(id)))
        }
      }}
      Uploads.failing(completed, waiting.size.toLong)
    }}
    val validationResult = validation()
    validationResult.fold(identity, refusal => {
      def naming(r: ReadUnit, cut: CutRevision, found: Option[StoredSource]): Naming = Ingest.naming(r, storage.ownerIndexing(r, owner, None), limits.jobs.checkpoints,
        owner, key, envelope, start.digest, target(r, owner), found, cut, joined = storage.namingSearchUnits.nonEmpty)
      def after(a: MongoUpload, n: Naming, now: Instant): MongoUpload = a.end(now, UploadPhase.Committed, None)
        .copy(receipt = Some(n.receipt), cleaned = false, writer = None, partWriter = None)
      def cost(a: MongoUpload, n: Naming, now: Instant): Cost = placement.publicationCost(n,
        placement.deleteCost(Ingests.collection) + placement.replaceCost(attempts, encode(a), encode(after(a, n, now))))
      val prepared = storage.unit(UploadCommit.PrepareUnit) { w => check(w) match {
        case Left(receipt) => Right(Left(receipt))
        case Right(a) if !a.live(freshTime(w, id)) =>
          put(w, a.end(w.now, UploadPhase.Expired, None)); Left(Uploads.expired)
        case Right(a) => refusal match {
          case Some(error) => put(w, a.end(w.now, UploadPhase.Failed, Some(error.code))); Left(error)
          case None =>
            val found = source(w, a)
            val previous = head(w, a)
            val prefix = previous.filter(_ => a.declaration.base.nonEmpty)
            val place = epoch(a, prefix)
            val descriptor = StoredFile(a.declaration.rawPath, a.declaration.digest, a.rawEnd)
            val stored = StoredRevision(a.source, ordinal, UUID.randomUUID(), place.base, a.messageEnd, List(descriptor), a.chain.toVector, extendable = true,
              a.last.map(_.toString), Revisions.described(envelope), Revisions.envelope(envelope))
            val pos = prefix.fold(0)(_.extent.messages)
            val first = prefix.fold(0L)(_.files.head.bytes)
            def transcript(): Iterator[Written] = {
              var position = pos
              (0 until a.parts).iterator.flatMap { index =>
                val messages = load(index).messages
                val from = position
                position += messages.size
                messages.iterator.zipWithIndex.flatMap((message, index) => UploadCommit.message(place, from + index, message, limits.content))
              }
            }
            val cut = CutRevision(stored, place, pos, List(first), () => transcript())
            val plan = naming(w, cut, found)
            val reserve = tail(w, a)
            val prefixView = view(place, 0, first)
            val reservation = Option.when(reserve.isEmpty)(fresh(extentOwner(a).identity))
            val extentCost = reserve.fold {
              val planned = placement.plannedTail(extentOwner(a), reservation.get, prefixView)
              placement.plannedInitialPublish(w, planned)
            }(placement.plannedPublish(w, _))
            placement.budget.admit(cost(a, plan, w.now) + extentCost)
            val earlier = Ingests.lease(w, owner, key)
            if (found.isEmpty && earlier.exists(_.owner.source != a.source)) throw Ingest.overtaken
            val current = IngestLease(owned, earlier.fold(Some(id): Option[UUID])(_.uploadTail))
            val preparing = a.copy(writer = Some(writer))
            val lease = MongoExternalUploads.ingestLease(w, owner, key, current)
            val updates = lease + placement.replaceCost(attempts, encode(a), encode(preparing))
            reservation.fold(placement.budget.admit(updates)) { next =>
              placement.joined(w, updates) {
                placement.extent.reserve(w, extentOwner(a), next, prefixView, None)
                ()
              }
            }
            Ingests.put(w, owner, key, current)
            put(w, preparing)
            Right(Right((cut, earlier.fold(Vector.empty[(Collection, org.bson.conversions.Bson)])(_ => Ingest.unnamed(a.source, previous, raw = false)))))
        }
      }}.fold(error => throw error, identity)
      prepared.fold(identity, (cut, clearing) => {
        var replay = Option.empty[IngestReceipt]
        def writing[A](name: String)(work: (WriteUnit, MongoUpload, Option[StoredSource]) => A): Option[A] = if (replay.nonEmpty) None else storage.unit(name) { w =>
          check(w).map { a =>
            if (!a.writer.contains(writer) || !Ingests.get(w, owner, key).contains(owned)) throw Ingest.overtaken
            work(w, a, source(w, a))
          }
        } match {
          case Left(receipt) => replay = Some(receipt); None
          case Right(result) => Some(result)
        }
        var left = clearing
        while (replay.isEmpty && left.nonEmpty) writing(Ingest.ClearingUnit) { (w, _, _) =>
          val remaining = Ingest.clear(w, left, bounds.documents.toLong - 1L,
            bounds.indexEntries.toLong - Ingests.collection.entries, limits.content)
          if (remaining.isEmpty) Ingests.put(w, owner, key, IngestLease(owned, Some(id)))
          remaining
        }.foreach(left = _)
        if (replay.isEmpty) batches(cut.content().takeWhile(_ => replay.isEmpty)) { batch => writing(Ingest.ContentUnit)((w, _, _) => insert(w, batch)) }
        val receipt = try {
          writing(MongoUploads.CommitUnit) { (w, a, found) =>
            val now = freshTime(w, id)
            if (!a.live(now)) { put(w, a.end(now, UploadPhase.Expired, None)); Left(Uploads.expired) }
            else {
              val plan = naming(w, cut, found)
              val held = selected(w, a)
              val base = cost(a, plan, now)
              MongoHeadDualWrite.naming(storage, w, cut.revision, owner) {
                val joined = base + placement.plannedPublish(w, held)
                (joined.documents, joined.entries)
              } {
                placement.joined(w, base) { placement.extent.publish(w, extentOwner(a), token(held), a.rawEnd) }
                plan.write(w)
                Ingests.delete(w, owner, key)
                put(w, after(a, plan, now))
                Right(plan.receipt)
              }
            }
          }.orElse(replay.map(Right(_))).getOrElse(invalid("upload commit ended without its receipt")).fold(error => throw error, identity)
        } catch {
          case failed if StorageFailure.classOf(failed).contains(StorageFailureClass.OutcomeUnknown) =>
            storage.reading(r => known(r, owner, id).receipt).getOrElse(throw failed)
        }
        try new UploadSweep(storage).settle(id) catch { case failed if StorageFailure.classOf(failed).nonEmpty => () }
        receipt
      })
    })
  }
}
private[mongodb] object MongoExternalUploads {
  val ReservePart = "uploadExtentReserve"
  val AdmitPart = "uploadExtentAdmit"
  def ingestLease(r: ReadUnit, owner: String, key: String, lease: IngestLease): Cost = {
    val id = Ingests.key(owner, key)
    val document = ponygirls.mongodb.Doc("_id" -> ponygirls.mongodb.Doc.text(id), "attempt" -> ponygirls.mongodb.Doc.text(lease.owner.attempt.toString),
      "source" -> ponygirls.mongodb.Doc.text(lease.owner.source.toString))
    lease.uploadTail.foreach(upload => document.append("uploadTail", ponygirls.mongodb.Doc.text(upload.toString)))
    val existing = Ingests.collection.in(r).get(id)
    Cost(1L, Ingests.collection.entries.toLong * (1L + existing.size), ContentRows.size(document) + existing.fold(0L)(ContentRows.size))
  }
}
