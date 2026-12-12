package chronicle.storage.mongodb

import chronicle.*
import chronicle.api.*
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets.UTF_8
import java.time.Instant
import java.util.UUID
import ponygirls.mongodb.{ReadUnit, WriteUnit}

private[mongodb] final class MongoUploads(storage: MongoStorage, config: Config, policy: UploadPolicy) extends UploadStore {
  import MongoUploads.*
  import UploadRows.{owner as enabled, *}
  private val bounds = storage.limits.unit
  private val content = storage.limits.content
  private lazy val external = storage.files match {
    case MongoFilePlacement.Native => None
    case selected: MongoFilePlacement.External => Some(new MongoExternalUploads(storage, selected, config, policy, known, sameSource, head, target))
  }
  val limits: UploadLimits = UploadPolicy.limits(config)

  private def state(a: MongoUpload): UploadState = Uploads.state(a, limits)
  private def terminalState(unit: ReadUnit, a: MongoUpload): UploadState =
    if (a.retained.isEmpty) state(a)
    else state(a.copy(lastPart = Option.when(a.parts > 0)(a.parts - 1).flatMap(terminalPart(unit, a, _)).map(_.digest)))
  private def known(unit: ReadUnit, owner: String, id: UUID): MongoUpload = {
    enabled(unit, owner)
    get(unit, id).filter(_.owner == owner).getOrElse(throw OwnerNotFound)
  }
  private def current(unit: WriteUnit, owner: String, id: UUID): MongoUpload = expire(unit, known(unit, owner, id))
  private def settled[A](name: String)(work: WriteUnit => Either[DomainError, A]): A = storage.unit(name)(work).fold(error => throw error, identity)
  private def target(unit: ReadUnit, owner: String): OwnerTarget = storage.uploadTarget(unit, owner)
  private def head(unit: ReadUnit, a: MongoUpload): Option[HeadLayout] =
    Option.when(a.declaration.expectedRevision > 0) {
      Content.layout(unit, a.source, a.declaration.expectedRevision).getOrElse(Reads.noView)
    }
  private def sameSource(unit: ReadUnit, a: MongoUpload): Option[StoredSource] = {
    val source = Sources.keyed(unit, a.owner, a.key)
    Uploads.unpurged(source.exists(_.tombstone))
    Uploads.unmoved(source.fold(0)(_.head), source.forall(_.id == a.source), a.declaration)
    source
  }

  def open(owner: String, declaration: UploadOpen): UploadState = {
    Uploads.declared(declaration, config)
    val open = Uploads.stored(declaration)
    val key = Uploads.sourceKey(open.source)
    val digest = receiptDigest(Uploads.declarationDigest(open))
    storage.unit(OpenUnit) { unit =>
      enabled(unit, owner)
      val source = Sources.keyed(unit, owner, key)
      val earlier = latest(unit, owner, key, open.requestId)
      source.flatMap(s => Receipts.get(unit, s.id, open.requestId)) match {
        case Some(found) =>
          Uploads.committedAs(found.digest, digest)
          val committed = earlier.filter(a => a.phase == UploadPhase.Committed && a.digest == found.digest &&
            a.source == found.receipt.sessionId && a.receipt.contains(found.receipt)).getOrElse(throw Uploads.committedElsewhere)
          terminalState(unit, committed)
        case None =>
          earlier.foreach(a => Uploads.boundTo(a.digest, digest))
          val pending = UploadRows.open(unit, owner, key)
          pending.filter(_.live(unit.now)) match {
            case Some(a) if a.requestId == open.requestId => state(a)
            case Some(_) => throw Uploads.sourceBusy
            case None =>
              target(unit, owner)
              Uploads.unpurged(source.exists(_.tombstone))
              val revision = source.fold(0)(_.head)
              Uploads.startable(revision, open)
              val session = source.map(_.id).orElse(Ingests.get(unit, owner, key).map(_.source)).getOrElse(UUID.randomUUID())
              val base = open.base.map { declared =>
                Content.layout(unit, session, revision).filter(h => h.extendable && h.files.size == 1 &&
                  Uploads.continues(open, declared, h.files.head.path, h.files.head.sha256, h.files.head.bytes, h.extent.messages, h.chain.toArray))
                  .getOrElse(throw Uploads.baseMismatch)
              }
              if (external.nonEmpty) {
                Uploads.withinOwnerBound(live(unit, owner), policy)
                bounds.admit(1L + pending.size, attempts.entries + pending.size * EndedWrite)
              }
              val sha = ResumableSha256()
              val records = base.fold(0L)(h => rawRecords(unit, h, h.files.head.bytes, storage.files, Some(sha))(_ => ()))
              if (external.isEmpty) Uploads.withinOwnerBound(live(unit, owner), policy)
              val now = unit.now
              val a = MongoUpload(UUID.randomUUID(), owner, key, session, earlier.fold(1)(a => Math.addExact(a.attempt, 1)), open, digest,
                UploadPhase.Open, 0, 0, 0L, records, external.fold(sha.state)(_ => MongoExternalFileRows.shaHeader(sha.state)), base.fold(MessageChain.initial)(_.chain.toArray), -1, None,
                base.flatMap(_.last).map(Instant.parse), now.plusMillis(policy.ttl.toMillis), None, None, None, cleaned = false, now, None, None)
              if (external.isEmpty) bounds.admit(1L + pending.size, (1L + pending.size) * attempts.entries)
              pending.foreach(expire(unit, _))
              put(unit, a)
              state(a)
          }
      }
    }
  }

  def status(owner: String, id: UUID): UploadState = storage.writing(unit => terminalState(unit, current(unit, owner, id)))
  def abort(owner: String, id: UUID): UploadState = storage.writing { unit =>
    val a = current(unit, owner, id)
    if (a.phase != UploadPhase.Open) terminalState(unit, a)
    else { val aborted = a.end(unit.now, UploadPhase.Aborted, None); put(unit, aborted); state(aborted) }
  }

  private def payload(unit: ReadUnit, id: UUID, ordinal: Int): UploadPart = {
    val found = part(unit, id, ordinal)
    val data = MongoFilePlacement.Native.partWindow(unit, id, ordinal, found)
    val value = Wire.decode(UploadPart.codecJson, Wire.parse(new String(data, UTF_8)))
    Check(value.ordinal == ordinal && value.sha256 == found.digest, "internal", "upload part does not match its stored marker")
    value
  }

  def appendPart(owner: String, id: UUID, sent: UploadPart, bodyBytes: Long): UploadState = external match {
    case Some(selected) => selected.append(owner, id, sent, bodyBytes)
    case None => appendNative(owner, id, sent, bodyBytes)
  }

  private def appendNative(owner: String, id: UUID, sent: UploadPart, bodyBytes: Long): UploadState = {
    val received = Uploads.received(sent, bodyBytes, config)
    val raw = sent.raw.getBytes(UTF_8)
    val body = Wire.encode(UploadPart.codecJson, sent).noSpaces.getBytes(UTF_8)
    val writer = UUID.randomUUID()
    val marker = Part(writer, body.length, sent.sha256)
    val docs = (MongoFilePlacement.Native.partWrites(id, sent.ordinal, writer, body, content.rawBytes) ++ names(id, sent.ordinal, writer, received.messages.iterator.map(_.id))).buffered
    val room = attempts.entries + parts.entries
    def batch(): Vector[Written] = Ingest.batch(docs, math.max(1L, bounds.documents - 2L), math.max(1L, bounds.indexEntries.toLong - room), content.unitBytes)
    val first = batch()
    def checked(unit: ReadUnit, a: MongoUpload): Option[UploadState] = {
      Uploads.unpurged(Sources.keyed(unit, owner, a.key).exists(_.tombstone))
      if (sent.ordinal < a.parts) { Uploads.replayed(part(unit, id, sent.ordinal).digest, sent); Some(state(a)) }
      else { Uploads.admitted(config, a, sent, received); None }
    }
    def inserted(unit: WriteUnit, rows: Vector[Written]): Unit = Ingest.insert(unit, rows, content)
    def accepted(unit: WriteUnit, a: MongoUpload): UploadState = {
      val hashed = ResumableSha256.resume(a.rawState).update(raw).state
      val chain = MessageChain.extend(a.chain, received.messages)
      val now = freshTime(unit, id)
      if (!a.live(now)) throw Uploads.expired
      val updated = a.copy(parts = a.parts + 1, messages = a.messages + received.messages.size, rawBytes = a.rawBytes + received.rawBytes,
        recordEnd = a.recordEnd + received.records, rawState = hashed,
        chain = chain, maxRecordIndex = math.max(a.maxRecordIndex, received.maxRecordIndex.getOrElse(-1)),
        lastPart = Some(sent.sha256), last = (a.last ++ received.messageTime).maxOption, expires = now.plusMillis(policy.ttl.toMillis), observed = now, partWriter = None)
      record(unit, id, sent.ordinal, marker)
      put(unit, updated)
      state(updated)
    }
    val initial = settled[Either[UploadState, Option[UUID]]](PartUnit) { unit =>
      val a = current(unit, owner, id)
      Uploads.writable(a).toLeft {
        checked(unit, a).map(Left(_)).getOrElse {
          val base = if (a.declaration.base.nonEmpty) head(unit, a).map(_.extent) else None
          if (duplicates(unit, a, base, received.messages.map(_.id))) throw Uploads.duplicateIds
          storage.uploadPartChecked()
          if (!docs.hasNext && a.partWriter.isEmpty) {
            bounds.admit(first.size + 2L, Ingest.entries(first) + room)
            inserted(unit, first)
            Left(accepted(unit, a))
          } else {
            bounds.admit(1, attempts.entries)
            if (!a.live(freshTime(unit, id))) throw Uploads.expired
            put(unit, a.copy(partWriter = Some(writer)))
            Right(a.partWriter)
          }
        }
      }
    }
    initial.fold(identity, clearing => {
      def continuing[A](name: String)(work: (WriteUnit, MongoUpload) => A): Either[UploadState, A] = storage.unit(name) { unit =>
        val a = known(unit, owner, id)
        Uploads.writable(a).foreach(error => throw error)
        checked(unit, a).toLeft {
          if (!a.live(unit.now)) throw Uploads.expired
          if (!a.partWriter.contains(writer)) throw Ingest.overtaken
          work(unit, a)
        }
      }
      /** Once: the units that remove this writer's staging, which stop at the first storage failure and leave what is
        * left of it to the sweep. What is left is read by nothing: a piece is read only under the writer that the marker
        * of an accepted part names (`payload`), and a name counts only where it is of that writer (`UploadRows.acceptedMessages`). */
      def discard(): Unit = try {
        var ranges = candidate(id, sent.ordinal, writer)
        while (ranges.nonEmpty) ranges = storage.unit(PartClearUnit) { unit =>
          if (acceptedBy(unit, id, sent.ordinal, writer)) Vector.empty else {
            val a = get(unit, id).filter(_.partWriter.contains(writer))
            val left = Ingest.clear(unit, ranges, bounds.documents.toLong - a.size, bounds.indexEntries.toLong - a.size * attempts.entries, content)
            if (left.isEmpty) a.foreach(held => put(unit, held.copy(partWriter = None)))
            left
          }
        }
      } catch { case failed: Throwable if StorageFailure.classOf(failed).nonEmpty => () }
      val result = try {
        var winner = Option.empty[UploadState]
        clearing.foreach { previous =>
          var ranges = candidate(id, sent.ordinal, previous)
          while (ranges.nonEmpty && winner.isEmpty) continuing(PartClearUnit) { (unit, _) =>
            Ingest.clear(unit, ranges, bounds.documents.toLong, bounds.indexEntries.toLong, content)
          }.fold(found => winner = Some(found), left => ranges = left)
        }
        var rows = first
        while (rows.nonEmpty && winner.isEmpty) {
          continuing(PartCopyUnit) { (unit, _) => bounds.admit(rows.size.toLong, Ingest.entries(rows)); inserted(unit, rows) }.left.foreach(found => winner = Some(found))
          rows = batch()
        }
        winner.fold(continuing(PartAcceptUnit) { (unit, a) => bounds.admit(2, room); accepted(unit, a) })(Left(_))
      } catch {
        case refused: DomainError => discard(); throw refused
        case failed if StorageFailure.classOf(failed).contains(StorageFailureClass.ConflictWithWriter) => discard(); throw failed
      }
      result.fold(found => { discard(); found }, identity)
    })
  }

  def commit(owner: String, id: UUID): IngestReceipt = {
    val admitted = settled(JudgeUnit) { unit =>
      val a = current(unit, owner, id)
      a.receipt match {
        case Some(receipt) => Right(Left(receipt))
        case None => Uploads.writable(a).toLeft(Right(a))
      }
    }
    admitted.fold(identity, a => external.fold(new UploadCommit(storage, a, target, sameSource, head, known, payload).run())(_.commit(a)))
  }
}

private[mongodb] object MongoUploads {
  val OpenUnit = "uploadOpen"
  val PartUnit = "uploadPart"
  val PartClearUnit = "uploadPartClear"
  val PartCopyUnit = "uploadPartCopy"
  val PartAcceptUnit = "uploadPartAccept"
  val JudgeUnit = "uploadJudge"
  val CommitUnit = "uploadCommit"
  private val UploadDigestPrefix = "upload:"
  def receiptDigest(digest: String): String = UploadDigestPrefix + digest
  def bareUploadDigest(digest: String): Option[String] = Option.when(digest.startsWith(UploadDigestPrefix))(digest.substring(UploadDigestPrefix.length))

  /** Run the same JSONL line rule on streamed raw bytes, without joining a base into one String. CRLF contributes
    * one separator and empty lines contribute no record, so either delimiter can be handled independently. */
  def rawRecords(unit: ReadUnit, head: HeadLayout, length: Long, placement: MongoFilePlacement, digest: Option[ResumableSha256])(ids: List[String] => Unit): Long = {
    val line = new ByteArrayOutputStream
    var records = 0L
    def take(): Unit = if (line.size() > 0) {
      records += UploadValidation.records(line.toString(UTF_8))(ids)
      line.reset()
    }
    placement.read(unit, head.extent.epoch, 0, head.files.head.bytes, 0L, length) { (piece, from, size) =>
      digest.foreach(_.update(piece, from, size))
      var i = from
      var start = from
      while (i < from + size) {
        if (piece(i) == '\n' || piece(i) == '\r') {
          line.write(piece, start, i - start)
          take()
          start = i + 1
        }
        i += 1
      }
      line.write(piece, start, i - start)
    }
    take()
    records
  }
}
