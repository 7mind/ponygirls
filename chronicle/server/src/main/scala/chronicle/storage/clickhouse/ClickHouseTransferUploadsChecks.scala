package chronicle.storage.clickhouse

import chronicle.{ResumableSha256, Uploads, Wire}
import chronicle.api.{IngestReceipt, UploadOpen, UploadPhase}
import chronicle.storage.transfer.{Manifest, Refusal, TransferFailure}
import chronicle.storage.transfer.Manifest.*
import io.circe.Json
import java.nio.ByteBuffer
import java.time.Instant
import java.util.UUID
import scala.util.control.NonFatal
import ponygirls.clickhouse.{ReadView, Row, UnitLimits}

/** Shared admission for costing, installation and the checked product inverse; no native authority. */
private[clickhouse] object ClickHouseTransferUploadsChecks {
  val MaxMarkers = 256
  val MaxRenderBytes = 4096
  val MaxPopulation = 80000L
  val MaxUploadPrefix = 512L
  val MaxMarkerPrefix = 1024L
  val PrefixDigits = 2

  /** The source's fixed unsigned UUID ranges are the target's two-hex-digit native prefixes. Charge both the
    * whole-family audit and the largest indivisible prefix read before reservation, including skew. */
  def census(kind: Kind, ranges: Vector[RangeSummary]): Unit = {
    val width = kind match {
      case Kind.TerminalUpload => MaxUploadPrefix
      case Kind.UploadPart => MaxMarkerPrefix
      case _ => throw TransferFailure(Refusal.InvalidRecord, Some(kind))
    }
    var population = 0L
    ranges.foreach { r =>
      if (r.count < 0L || r.count > width || r.count > MaxPopulation - population)
        throw TransferFailure(Refusal.Limit, Some(kind), Some(r.range))
      population += r.count
    }
  }
  private val MicrosPerSecond = 1000000L
  private val NanosPerMicro = 1000L
  // The range of the runtime's DateTime64 control columns.
  private val LastSecond = 9999999999L
  def refuse(key: Key, reason: Refusal): Nothing = throw TransferFailure(reason, Some(key.kind), Some(rangeOf(key)))
  def need(ok: Boolean, key: Key, reason: Refusal = Refusal.InvalidRecord): Unit = if (!ok) refuse(key, reason)
  def checked[A](key: Key, reason: Refusal)(decode: => A): A = try decode catch {
    case x: TransferFailure if x.kind.contains(key.kind) && x.range.contains(rangeOf(key)) => throw x
    case NonFatal(_) => refuse(key, reason)
  }
  def micros(t: Instant, at: Key): Long = {
    need(t.getNano % NanosPerMicro == 0L && t.getEpochSecond >= 0L && t.getEpochSecond <= LastSecond, at, Refusal.QueuePrecision)
    t.getEpochSecond * MicrosPerSecond + t.getNano / NanosPerMicro
  }
  def instant(micros: Long): Instant = Instant.ofEpochSecond(micros / MicrosPerSecond, (micros % MicrosPerSecond) * NanosPerMicro)
  def phase(t: Terminal): UploadPhase = UploadPhase.parse(t.toString).get
  def terminal(p: UploadPhase, at: Key): Terminal = {
    need(p != UploadPhase.Open, at, Refusal.LiveWork)
    Terminal.valueOf(p.toString)
  }
  def digest(text: String): Boolean = text.length == 64 && text.forall(c => (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f'))
  def sha(raw: Bytes, end: Long, at: Key): ResumableSha256 = {
    val state = checked(at, Refusal.InvalidBytes)(ResumableSha256.resume(raw.toArray))
    need(state.length == end && (end != 0L || ResumableSha256().state.iterator.sameElements(raw)), at, Refusal.InvalidBytes)
    state
  }

  /** A directory archive keeps the hash state of a terminal upload's raw stream in its compact form: the eight chaining
    * values and the length hashed so far, without the bytes of the block in progress, which only the directory holds.
    * A database archive keeps the whole continuation. Both are 40 bytes when the stream ends on a block boundary. */
  val CompactStateBytes = 40
  private val ShaBlock = 64L
  def compact(state: Bytes): Bytes = state.take(CompactStateBytes)
  def compactState(raw: Bytes, end: Long, at: Key): Unit = need(raw.size == CompactStateBytes &&
    ByteBuffer.wrap(raw.toArray).getLong(CompactStateBytes - java.lang.Long.BYTES) == end &&
    (end != 0L || ResumableSha256().state.iterator.sameElements(raw)), at, Refusal.InvalidBytes)

  /** The one gate of every Files entrance: the reservation's placement is a directory and the parents are those built
    * for exactly that placement. A database reservation is not served by it. */
  def filesScope(placement: Placement, parents: ClickHouseTransferArchiveParents, kind: Option[Kind], range: Option[Int]): Unit = placement match {
    case _: Placement.Files if parents.placement == placement => ()
    case _ => throw TransferFailure(Refusal.Placement, kind, range)
  }

  /** The cut that the parents give for a revision of an upload's source, in the form of an upload's dependency
    * evidence. Anything that is not exactly the one-file epoch revision of this upload is a missing link. */
  def cutOf(owner: String, sourceKey: String, id: RevisionId, epoch: UUID, revision: Record.Revision, held: Vector[Record.RevisionFile], at: Key): Cut = {
    val file = held.headOption.getOrElse(refuse(at, Refusal.MissingLink))
    val end = revision.prefix.getOrElse(refuse(at, Refusal.MissingLink))
    need(revision.id == id && revision.origin == ArchiveOrigin.Epoch(epoch) && revision.files == 1 && held.size == 1 && file.revision == id &&
      file.file == 0 && file.origin == FileId(revision.origin, 0) && file.prefix.length == end.rawBytes &&
      revision.digest.contains(file.prefix.sha256.hex) && end.messageCount == revision.messages, at, Refusal.MissingLink)
    Cut(owner, sourceKey, id, epoch, file.path, file.prefix.sha256.hex, end)
  }
  /** The revision `id` of the parents, checked against the extent that the native row of the same revision states
    * (the epoch and the count of messages). A parent that is not there, or is another revision, is a missing link. */
  def identify(view: ReadView, parents: ClickHouseTransferArchiveParents, id: RevisionId, extent: RevisionExtent, at: Key): Unit = {
    val (revision, held) = parents.revision(view, id).getOrElse(refuse(at, Refusal.MissingLink))
    need(revision.id == id && revision.origin == ArchiveOrigin.Epoch(extent.epoch) && revision.messages == extent.messages &&
      revision.files == held.size, at, Refusal.MissingLink)
  }

  final case class Ends(messages: Int, raw: Long, records: Int) {
    def precedes(other: Ends): Boolean = messages <= other.messages && raw <= other.raw && records <= other.records
  }
  def ends(p: Record.UploadPart): Ends = Ends(p.messageEnd, p.rawEnd, p.recordEnd)
  def ends(p: Prefix): Ends = Ends(p.messageCount, p.rawBytes, p.recordCount)
  def ends(p: UploadBase): Ends = Ends(p.messageCount, p.rawBytes, p.recordCount)
  def ends(a: StoredUpload): Ends = Ends(a.messageEnd, a.rawEnd, a.frontier.recordEnd)
  val Zero: UploadBase = UploadBase(0, 0L, 0, 0L, 0L)
  private val Origin = Ends(0, 0L, 0)

  /** Preflight seeks the entire actual kind-29 group at the typed upload prefix, including one possible spare.
    * Empty is valid only when zero parts were accepted. No later operation fills holes. */
  def markers(parent: Record.TerminalUpload, group: Vector[Record.UploadPart]): Unit = {
    val first = Key(Kind.UploadPart, Vector(Part.Id(parent.upload), Part.Num(0)))
    need(parent.parts <= MaxMarkers && group.size <= MaxMarkers, first, Refusal.Limit)
    need(group.size == parent.parts, first, Refusal.InvalidDensity)
    var previous = ends(parent.base)
    group.zipWithIndex.foreach { (p, ordinal) =>
      val at = key(p)
      need(p.upload == parent.upload && p.position == ordinal, at, Refusal.InvalidDensity)
      val current = ends(p)
      need(previous.precedes(current) && current.precedes(ends(parent.end)) && digest(p.sha256), at)
      previous = current
    }
    need(previous == ends(parent.end), group.lastOption.fold(first)(key), Refusal.InvalidDensity)
  }

  /** Cleaned imported history preserves the observed marker set, not a reconstruction of past density. */
  def survivingMarkers(parent: Record.TerminalUpload, group: Vector[Record.UploadPart]): Unit = {
    val first = Key(Kind.UploadPart, Vector(Part.Id(parent.upload), Part.Num(0)))
    need(parent.parts <= MaxMarkers && group.size <= MaxMarkers, first, Refusal.Limit)
    var previous = ends(parent.base)
    var ordinal = -1
    group.foreach { p =>
      val at = key(p)
      val current = ends(p)
      need(p.upload == parent.upload && p.position > ordinal && p.position < parent.parts && previous.precedes(current) &&
        current.precedes(ends(parent.end)) && digest(p.sha256) && (p.position != parent.parts - 1 || current == ends(parent.end)),
        at, Refusal.InvalidDensity)
      ordinal = p.position
      previous = current
    }
  }

  /** During the frozen census group by (owner, source key, request), ordered by attempt, using identities alone.
    * Gaps are allowed; duplicates, mixed declarations and anything after a committing attempt are not. */
  final case class IntentProof(owner: String, sourceKey: String, request: UUID, serial: Int, upload: UUID, digest: String, committed: Boolean)
  def intentProof(record: Record.TerminalUpload): IntentProof =
    IntentProof(record.owner, record.sourceKey, record.request, record.attempt, record.upload, record.declarationDigest, record.terminal == Terminal.Committed)
  def intentOrder(previous: IntentProof, current: IntentProof): Unit = {
    val at = Key(Kind.TerminalUpload, Vector(Part.Id(current.upload)))
    need(previous.owner == current.owner && previous.sourceKey == current.sourceKey && previous.request == current.request, at)
    need(previous.serial < current.serial, at, Refusal.Duplicate)
    need(!previous.committed && previous.digest == current.digest, at)
  }

  /** The observed history is an indivisible forget block. Preflight charges it separately from promotion. */
  def forgetCost(parent: Record.TerminalUpload, group: Vector[Record.UploadPart], limits: UnitLimits): (Long, Long) = {
    survivingMarkers(parent, group)
    import ChronicleKinds.{Part as Marker, Upload, Intent}
    val bytes = Measure.HeaderBytes + Measure.deletion(Upload.name, Upload.key(parent.upload)) +
      Measure.deletion(Intent.name, Intent.key(parent.owner, parent.sourceKey, parent.request, parent.attempt)) +
      group.iterator.map(p => Measure.deletion(Marker.name, Marker.key(p.upload, p.position))).sum
    val versions = 3L + group.size
    need(parent.terminal == Terminal.Committed || (versions <= limits.rows && bytes <= limits.bytes), key(parent), Refusal.Limit)
    versions -> bytes
  }
  /** Use the exact same rows as the write. Control adds its own header, names, claims, deletions and journal. */
  def cost(record: Record, rows: Vector[Row], limits: UnitLimits): ClickHouseTransferKindSeam.Cost = {
    val largest = rows.iterator.map(RawFiles.maxControlLine).maxOption.getOrElse(0L)
    val bytes = rows.iterator.map(Measure.of).sum
    need(rows.size + 1 <= limits.rows && Measure.HeaderBytes + bytes <= limits.bytes && largest <= limits.rowJson, key(record), Refusal.Limit)
    // Upload promotion never co-consumes another focus.
    ClickHouseTransferKindSeam.Cost(rows.size.toLong, bytes, largest, 0L, 0L, Vector.empty, 0, Set.empty, additionalConsumed = 0)
  }

  /** An empty base has no records (zero raw bytes), no message bytes and no fragments (zero messages). */
  def emptyBase(b: UploadBase, at: Key): Unit = {
    need(b.rawBytes != 0L || b.recordCount == 0, at)
    need(b.messageCount != 0 || (b.messageBytes == 0L && b.fragmentCount == 0L), at)
  }
  def coordinates(b: UploadBase, e: Prefix, at: Key): Unit = {
    need(Origin.precedes(ends(b)) && ends(b).precedes(ends(e)) && b.messageBytes >= 0L && b.messageBytes <= e.messageBytes &&
      b.fragmentCount >= 0L && b.fragmentCount <= e.fragmentCount, at)
    emptyBase(b, at)
  }

  /** Size canonical JSON without sorting objects, expanding numeric exponents or rendering the value. The
    * iterator stack grows only while there is budget for another container. */
  private def inlineSize(json: Json, at: Key): Unit = {
    var room = MaxRenderBytes.toLong
    def take(n: Long): Unit = { need(n <= room, at, Refusal.Limit); room -= n }
    def quoted(s: String): Unit = {
      // Even one UTF-8 byte per UTF-16 code unit would have to fit before counting escapes.
      need(s.length.toLong + 2L <= room, at, Refusal.Limit)
      take(Measure.json(s))
    }
    def number(n: io.circe.JsonNumber): Unit = {
      // The spelling (digits, point, sign and exponent text) is bounded as the JSON value holds it, before any
      // arbitrary-precision value is built from it; no canonical rendering of a longer literal is admitted.
      need(n.toString.length <= MaxRenderBytes, at, Refusal.Limit)
      val parsed = n.toBigDecimal.getOrElse(refuse(at, Refusal.InvalidRecord)).bigDecimal
      if (parsed.signum == 0) take(1L)
      else {
        // Bound the significand work as well as the expansion of a small number with a large exponent.
        need(parsed.unscaledValue().bitLength() <= MaxRenderBytes * 4, at, Refusal.Limit)
        val plain = checked(at, Refusal.Limit)(parsed.stripTrailingZeros())
        val digits = plain.precision().toLong
        val scale = plain.scale().toLong
        take((if (scale <= 0L) digits - scale else if (scale >= digits) scale + 2L else digits + 1L) + (if (plain.signum < 0) 1L else 0L))
      }
    }
    var frames: List[Iterator[(Option[String], Json)]] = List(Iterator.single(None -> json))
    while (frames.nonEmpty) {
      val head = frames.head
      if (!head.hasNext) frames = frames.tail
      else {
        val (name, value) = head.next()
        name.foreach(quoted)
        value.fold(take(4L), b => take(if (b) 4L else 5L), number, quoted,
          array => { take(2L + math.max(0, array.size - 1)); frames = array.iterator.map(v => None -> v) :: frames },
          fields => { take(2L + math.max(0, fields.size - 1) + fields.size.toLong); frames = fields.toIterable.iterator.map((k, v) => Some(k) -> v) :: frames })
      }
    }
  }

  /** Charge both fields before decoding either one or resolving any blocks. */
  def charge(record: Record.TerminalUpload): Unit = {
    val at = key(record)
    (record.declaration +: record.receipt.toVector).foreach {
      case Value.Blocked(_, ref) => need(ref.length <= MaxRenderBytes, at, Refusal.Limit)
      case Value.SemanticJson(json) => inlineSize(json, at)
      case _ => refuse(at, Refusal.InvalidRecord)
    }
  }

  /** Whole values have already been charged before they get here. A typed re-encode must account for every option
    * and member of the admitted semantic value, not just the fields the product happens to interpret. */
  def semantic[A](wire: Value, resolved: Json, at: Key)(decode: Json => Either[?, A], encode: A => Json): A = {
    inlineSize(resolved, at)
    val a = checked(at, Refusal.InvalidRecord)(decode(resolved).fold(_ => refuse(at, Refusal.InvalidRecord), identity))
    val json = encode(a)
    need(resolved == json, at)
    val bytes = canonicalJson(json)
    need(bytes.size <= MaxRenderBytes, at, Refusal.Limit)
    wire match {
      case Value.SemanticJson(value) => need(value == json && bytes.size <= BlockBytes, at)
      case Value.Blocked(ValueForm.SemanticJson, ref) => need(ref.length > BlockBytes && ref.length == bytes.size && ref.sha256 == Digest.hash(bytes), at, Refusal.InvalidBytes)
      case _ => refuse(at, Refusal.InvalidRecord)
    }
    a
  }

  def binding(owner: String, source: String, request: UUID, digest: String, a: UploadOpen, at: Key): Unit =
    need(owner.nonEmpty && Keys.fits(owner) && a.requestId == request && Uploads.sourceKey(a.source) == source &&
      Uploads.stored(a) == a && Uploads.declarationDigest(a) == digest, at)

  def base(declaration: UploadOpen, append: Boolean, actual: UploadBase, at: Key): Unit = {
    need(declaration.base.isDefined == append, at)
    declaration.base match {
      case None => need(actual == Zero, at)
      case Some(b) => need(declaration.expectedRevision > 0 && b.messageCount == actual.messageCount && b.rawBytes == actual.rawBytes, at)
    }
  }

  def receipt(record: Record.TerminalUpload, open: UploadOpen, result: IngestReceipt, at: Key): Unit =
    need(result.requestId == record.request && result.sessionId == record.session &&
      result.revision == checked(at, Refusal.InvalidRecord)(Math.incrementExact(open.expectedRevision)), at)

  /** Dependency evidence for a specific historical cut. On the source this is kind 19 and file zero of kind 23
    * under the owner/key/session of kind 18; on the target it is the product revision under that same mapping. */
  final case class Cut(owner: String, sourceKey: String, id: RevisionId, epoch: UUID, path: String, digest: String, prefix: Prefix) {
    override def toString: String = "UploadCut(<redacted>)"
    def measures: UploadBase = UploadBase(prefix.messageCount, prefix.rawBytes, prefix.recordCount, prefix.messageBytes, prefix.fragmentCount)
  }
  private def bound(cut: Cut, record: Record.TerminalUpload, revision: Int, path: String, digest: String, at: Key): Unit =
    need(cut.owner == record.owner && cut.sourceKey == record.sourceKey && cut.id == RevisionId(record.session, revision) &&
      cut.epoch == record.epoch && cut.path == path && cut.digest == digest, at, Refusal.MissingLink)

  /** Only a bound committed revision (or the genuinely empty stream) can stand in for the retained SHA state.
    * Without a base cut, unchanged raw/message frontiers still give back their respective base measures. */
  def inverses(record: Record.TerminalUpload, open: UploadOpen, baseCut: Option[Cut], committedCut: Option[Cut]): (Option[UploadBaseMeasures], Boolean) =
    inversesIn(record, open, baseCut, committedCut, files = false)
  private def inversesIn(record: Record.TerminalUpload, open: UploadOpen, baseCut: Option[Cut], committedCut: Option[Cut],
    files: Boolean): (Option[UploadBaseMeasures], Boolean) = {
    val at = key(record)
    val b = record.base
    val e = record.end
    val sameRaw = b.rawBytes == e.rawBytes
    val sameMessages = b.messageCount == e.messageCount
    need(record.parts != 0 || (sameRaw && sameMessages), at)
    if (sameRaw) need(b.recordCount == e.recordCount, at)
    if (sameMessages) need(b.messageBytes == e.messageBytes && b.fragmentCount == e.fragmentCount, at)
    val knownBase = open.base match {
      case None => need(baseCut.isEmpty, at); true
      case Some(declared) => baseCut.exists { cut =>
        bound(cut, record, open.expectedRevision, open.rawPath, declared.digest, at)
        need(cut.measures == record.base && Content.hex(cut.prefix.messageChain.bytes.toArray) == declared.messageChain, at)
        true
      }
    }
    val derivesState = if (record.terminal == Terminal.Committed) committedCut.exists { cut =>
      val next = checked(at, Refusal.InvalidRecord)(Math.incrementExact(open.expectedRevision))
      bound(cut, record, next, open.rawPath, open.digest, at)
      // A directory archive's terminal frontier is compact; the committed revision's own continuation is whole.
      need((if (files) cut.prefix.copy(rawState = compact(cut.prefix.rawState)) else cut.prefix) == record.end, at, Refusal.InvalidBytes)
      true
    } else { need(committedCut.isEmpty, at); false }
    // A measure is retained only when neither the bound revision, the frontiers nor an empty base gives it.
    val recordsKnown = knownBase || sameRaw || b.rawBytes == 0L
    val messagesKnown = knownBase || sameMessages || b.messageCount == 0
    val retained = Option.unless(recordsKnown && messagesKnown)(UploadBaseMeasures(
      Option.unless(recordsKnown)(b.recordCount), Option.unless(messagesKnown)(b.messageBytes), Option.unless(messagesKnown)(b.fragmentCount)))
    retained -> (derivesState || record.end.rawBytes == 0L)
  }

  final case class ReceiptBinding(owner: String, sourceKey: String, request: UUID, digest: String, result: IngestReceipt)
  final case class Dependencies(base: Option[Cut], committed: Option[Cut], ingest: Option[ReceiptBinding])
  final case class Values(declaration: Json, receipt: Option[Json])
  final case class Checked(declaration: UploadOpen, receipt: Option[IngestReceipt], expires: Long, ended: Long, retainedBase: Option[UploadBaseMeasures], derivesState: Boolean)

  /** The hash of a directory archive's terminal stream, from what of it survives. The frontier holds the compact
    * state only. A committed revision that is there gives the whole continuation (the parents authenticated its tail
    * against the directory) and its compact part must be the frontier's. Without that revision only a stream that ends
    * on a block boundary is represented: it has no tail to lose, and the compact state is the whole state. Any other
    * ended attempt has bytes that no longer exist anywhere; it is refused, not given an invented tail or digest. */
  private def filesState(record: Record.TerminalUpload, committed: Option[Cut], at: Key): ResumableSha256 = {
    val end = record.end
    compactState(end.rawState, end.rawBytes, at)
    committed.fold {
      need(end.rawBytes % ShaBlock == 0L, at, Refusal.UnrepresentableStaging)
      sha(end.rawState, end.rawBytes, at)
    } { cut =>
      val whole = sha(cut.prefix.rawState, end.rawBytes, at)
      need(compact(cut.prefix.rawState) == end.rawState, at, Refusal.InvalidBytes)
      whole
    }
  }

  /** A direct receipt can coexist with an abandoned attempt. Only the exact committed attempt is evidence for
    * treating a kind-27 bare digest as an upload digest. The caller also checks native intent uniqueness. */
  def terminal(record: Record.TerminalUpload, values: Values, related: Dependencies): Checked = terminalIn(record, values, related, files = false)
  /** The same admission for a directory archive: the frontier is compact, the whole state is the revision's. */
  def filesTerminal(record: Record.TerminalUpload, values: Values, related: Dependencies): Checked = terminalIn(record, values, related, files = true)
  private def terminalIn(record: Record.TerminalUpload, values: Values, related: Dependencies, files: Boolean): Checked = {
    val at = key(record)
    charge(record)
    need(record.attempt > 0 && record.parts >= 0 && record.maxRecordIndex >= -1, at)
    need(record.parts <= MaxMarkers, at, Refusal.Limit)
    val open = declaration(record, values.declaration)
    binding(record.owner, record.sourceKey, record.request, record.declarationDigest, open, at)
    base(open, record.append, record.base, at)
    coordinates(record.base, record.end, at)
    val raw = if (files) filesState(record, Option.when(record.terminal == Terminal.Committed)(related.committed).flatten, at)
      else sha(record.end.rawState, record.end.rawBytes, at)
    val expires = micros(record.expiresAt, at)
    val ended = micros(record.terminalAt, at)
    val committed = record.terminal == Terminal.Committed
    need(record.receipt.isDefined == committed && values.receipt.isDefined == committed, at)
    need(record.terminal != Terminal.Expired || ended >= expires, at)
    val accepted = values.receipt.map(result(record, _))
    accepted.foreach { r =>
      receipt(record, open, r, at)
      need(related.ingest.contains(ReceiptBinding(record.owner, record.sourceKey, record.request, record.declarationDigest, r)), at, Refusal.MissingLink)
      need(open.rawBytes == record.end.rawBytes && open.messageCount == record.end.messageCount && open.digest == Content.hex(raw.digest) &&
        open.messageChain == Content.hex(record.end.messageChain.bytes.toArray) && record.maxRecordIndex < record.end.recordCount && record.failure.isEmpty, at)
    }
    val (retainedBase, derivesState) = inversesIn(record, open, related.base, related.committed, files)
    Checked(open, accepted, expires, ended, retainedBase, derivesState)
  }

  def declaration(record: Record.TerminalUpload, resolved: Json): UploadOpen =
    semantic(record.declaration, resolved, key(record))(UploadOpen.codecJson.decode(Wire.ctx, _), Wire.encode(UploadOpen.codecJson, _))
  def result(record: Record.TerminalUpload, resolved: Json): IngestReceipt =
    semantic(record.receipt.getOrElse(refuse(key(record), Refusal.InvalidRecord)), resolved, key(record))(
      IngestReceipt.codecJson.decode(Wire.ctx, _), Wire.encode(IngestReceipt.codecJson, _))
}
