package chronicle.storage.clickhouse

import chronicle.storage.files.RootBinding
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.{Bytes, Cursor, Digest, Header, Placement, Record}
import io.circe.{Codec, Decoder, Encoder}
import java.util.Base64
import java.util.UUID
import ponygirls.clickhouse.{Columns, KeyRange, ReadView, Row, StageNames, StagedColumn, StagedTable, WriteView}
import scala.util.control.NonFatal

private[clickhouse] object ClickHouseTransferRows {
  val State = "ch.transfer.state"
  val Archive = "archive"
  val Approved = "admitted"
  val ProgressKey = "progress"
  val SourceSeal = "authority-seal"
  val RunningSeal = "authority-validation"
  val Serving = "complete"
  val Negative = "ch.transfer.negative"
  val VerifiedEvent = "ch.transfer.verified"
  val CompleteEvent = "ch.transfer.complete"
  val Journal = "ch.transfer.journal"
  val Intent = "ch.transfer.intent"
  val Named = "ch.transfer.stage"
  val Claim = "ch.transfer.key"
  val Enrollment = "ch.transfer.enrollment"
  val KindSpan = "ch.transfer.span"
  val Capacity = "capacity"
  val Remaining = "ch.transfer.remaining"
  val Index = "ch.transfer.primary"
  val Alias = "ch.transfer.alias"
  val Checked = "ch.transfer.checked"
  val BlockState = "ch.transfer.block"
  val ValidatingBlock = "ch.transfer.checked.block"
  val OpenBlocks = "open-blocks"
  val RunKey = "run"
  val LastIntent = "promotion-intent"
  val FamilyTable: StagedTable = StagedTable("ch_transfer_family", List(StagedColumn.Text("record")), List(StageNames.s1(Named)))
  val AuthorityTable: StagedTable = StagedTable("ch_transfer_authority", List(StagedColumn.Text("record")), List(StageNames.s1(Named)))

  def check(ok: Boolean, code: Refusal, kind: Option[Manifest.Kind] = None): Unit =
    if (!ok) throw TransferFailure(code, kind)
  def refuse(code: Refusal): Nothing = throw TransferFailure(code)
  def lookup(view: ReadView, kind: String, key: String): Row = view.get(kind, key).getOrElse(refuse(Refusal.JournalDivergence))
  def slot(sequence: Sequence): String = "%020d".formatLocal(java.util.Locale.ROOT, sequence.value)
  def single(kind: String, prefix: String, after: Option[String]): KeyRange = KeyRange(kind, prefix, after, 1, reverse = false)
  def empty(kind: String, key: String): Row = Row(kind, key, "", Columns.empty)

  private given Codec[Digest] = Codec.from(Decoder.decodeString.emapTry(s => scala.util.Try(Digest.parse(s))), Encoder.encodeString.contramap(_.hex))
  private given Codec[Bytes] = Codec.from(Decoder.decodeString.emapTry(s => scala.util.Try(Base64.getDecoder.decode(s).toVector)),
    Encoder.encodeString.contramap(bytes => Base64.getEncoder.encodeToString(bytes.toArray)))
  private given Codec[RootBinding] = Codec.forProduct5("version", "archive", "nonce", "device", "inode")(RootBinding.apply)(r => (r.version, r.archive, r.nonce, r.device, r.inode))
  private given Codec[Placement] = Codec.from(Decoder.decodeOption[RootBinding].map(_.fold[Placement](Placement.Store)(Placement.Files.apply)),
    Encoder.encodeOption[RootBinding].contramap {
      case Placement.Store => None
      case Placement.Files(binding) => Some(binding)
    })
  private given Codec[Backend] = Codec.from(Decoder.decodeString.emapTry(s => scala.util.Try(Backend.valueOf(s))), Encoder.encodeString.contramap(_.toString))
  private given Codec[FreezeId] = Codec.from(Decoder.decodeUUID.map(FreezeId.apply), Encoder.encodeUUID.contramap(_.value))
  private given Codec[TargetId] = Codec.forProduct3("instance", "database", "backend")(TargetId.apply)(t => (t.instance, t.database, t.backend))
  private given Codec[FreezeRequest] = Codec.forProduct3("id", "successor", "placement")(FreezeRequest.apply)(r => (r.id, r.successor, r.placement))
  private given Codec[Header] = Codec.forProduct9("layout", "archive", "freeze", "frozenAt", "placement", "deployment", "accountKey", "adoption", "policy")(Header.apply)(h =>
    (h.sourceLayout, h.archive, h.freeze, h.frozenAt, h.placement, h.deployment, h.accountKeyIdentity, h.adoption, h.policy))
  private given Codec[Frozen] = Codec.forProduct2("request", "header")(Frozen.apply)(f => (f.request, f.header))
  private given Codec[Cancelling] = Codec.forProduct2("frozen", "transition")(Cancelling.apply)(c => (c.frozen, c.transition))
  private given Codec[Disabled] = Codec.forProduct3("id", "target", "transition")(Disabled.apply)(d => (d.id, d.target, d.transition))
  private given Codec[Reservation] = Codec.forProduct2("frozen", "root")(Reservation.apply)(r => (r.frozen, r.root))
  private given Codec[NativeHead] = Codec.forProduct3("target", "generation", "token")(NativeHead.apply)(h => (h.target, h.generation, h.token))
  final case class DisabledAt(cancelling: Cancelling, receipt: Disabled)
  given Codec[DisabledAt] = Codec.forProduct2("cancelling", "receipt")(DisabledAt.apply)(v => (v.cancelling, v.receipt))
  final case class CompleteAt(retirement: UUID, handoff: Option[UUID])
  given Codec[CompleteAt] = Codec.forProduct2("retirement", "handoff")(CompleteAt.apply)(v => (v.retirement, v.handoff))

  private given Codec[Cursor] = Codec.from(Decoder.decodeString.emapTry(s => scala.util.Try(Manifest.decodeCursor(s))),
    Encoder.encodeString.contramap(Manifest.encodeCursor))
  private given Codec[Manifest.Kind] = Codec.from(Decoder.decodeString.emapTry(s => scala.util.Try(Manifest.Kind.valueOf(s))), Encoder.encodeString.contramap(_.toString))
  private given Codec[Sequence] = Codec.from(Decoder.decodeLong.map(Sequence.apply), Encoder.encodeLong.contramap(_.value))
  private given Codec[Phase] = Codec.from(Decoder.instance { c => c.get[String]("phase").flatMap {
    case "copy" => for { kind <- c.get[Manifest.Kind]("kind"); after <- c.get[Option[Cursor]]("after") } yield Phase.Copy(kind, after)
    case "link" => c.get[Option[Bytes]]("after").map(Phase.Link.apply)
    case "fill" => c.get[Option[Bytes]]("after").map(Phase.Fill.apply)
    case "ready" => Right(Phase.Ready)
    case _ => Left(io.circe.DecodingFailure("invalid transfer phase", c.history))
  }}, Encoder.instance {
    case Phase.Copy(kind, after) => io.circe.Json.obj("phase" -> JsonText("copy"), "kind" -> summon[Codec[Manifest.Kind]].apply(kind),
      "after" -> Encoder.encodeOption[Cursor].apply(after))
    case Phase.Link(after) => io.circe.Json.obj("phase" -> JsonText("link"), "after" -> Encoder.encodeOption[Bytes].apply(after))
    case Phase.Fill(after) => io.circe.Json.obj("phase" -> JsonText("fill"), "after" -> Encoder.encodeOption[Bytes].apply(after))
    case Phase.Ready => io.circe.Json.obj("phase" -> JsonText("ready"))
  })
  private def JsonText(s: String): io.circe.Json = io.circe.Json.fromString(s)
  given Codec[Progress] = Codec.forProduct2("sequence", "phase")(Progress.apply)(p => (p.sequence, p.phase))
  given Codec[StageContent] = Codec.forProduct2("length", "digest")(StageContent.apply)(s => (s.length, s.digest))
  given Codec[NamedStage] = Codec.forProduct3("content", "stage", "reference")(NamedStage.apply)(s => (s.content, s.stage, s.collectorReference))
  /** A private content witness for the already-sealed manifest: canonical record hashes in order for keyed
    * records, and a count and modular sum for unordered accounts. Unlike a streaming SHA-256 midstate, neither
    * accumulator needs to keep the unfinished bytes of a record. */
  final case class StagedSeal(ordered: Digest, opaque: Digest, orderedCount: Long, opaqueCount: Long) {
    def add(row: Record): StagedSeal = {
      val hashed = Digest.hash(Manifest.encode(row))
      if (row.kind.accountKind.isEmpty)
        copy(ordered = Digest.hash(ordered.bytes ++ hashed.bytes), orderedCount = Math.incrementExact(orderedCount))
      else {
        val sum = (BigInt(1, opaque.bytes.toArray) + BigInt(1, hashed.bytes.toArray)).toByteArray.takeRight(opaque.bytes.size).toVector
        copy(opaque = Digest(Vector.fill(opaque.bytes.size - sum.size)(0.toByte) ++ sum), opaqueCount = Math.incrementExact(opaqueCount))
      }
    }
  }
  object StagedSeal {
    private val DigestBytes = 32
    val empty: StagedSeal = StagedSeal(Digest.hash(Manifest.utf8("chronicle-authority-validation-v1")), Digest(Vector.fill(DigestBytes)(0.toByte)), 0L, 0L)
  }
  given Codec[StagedSeal] = Codec.forProduct4("ordered", "opaque", "orderedCount", "opaqueCount")(StagedSeal.apply)(s =>
    (s.ordered, s.opaque, s.orderedCount, s.opaqueCount))
  final case class SealProgress(sequence: Sequence, evidence: StagedSeal)
  given Codec[SealProgress] = Codec.forProduct2("sequence", "evidence")(SealProgress.apply)(s => (s.sequence, s.evidence))

  /** Certified per-kind work envelopes, not a second list of the archive's keys. Actual addresses must
    * fit the encoder charges certified for their table; only a fresh exact intent authorizes an insert. */
  final case class InsertBound(rows: Int,characters: Long,bytes: Long,largest: Long,reference: Int,intent: Long,line: Long) {
    def union(b: InsertBound): InsertBound = InsertBound(rows.max(b.rows),characters.max(b.characters),bytes.max(b.bytes),
      largest.max(b.largest),reference.max(b.reference),intent.max(b.intent),line.max(b.line))
  }
  given Codec[InsertBound] = Codec.forProduct7("rows","characters","bytes","largest","reference","intent","line")(InsertBound.apply)(b =>
    (b.rows,b.characters,b.bytes,b.largest,b.reference,b.intent,b.line))
  final case class Erasures(additional: Int, windows: Int)
  given Codec[Erasures] = Codec.forProduct2("additional","windows")(Erasures.apply)(e => (e.additional,e.windows))
  /** Most records take only their focus. Preserve the *individual* price rather than letting a
    * cheaper focus borrow another's allowance. Deviations are bounded admission evidence (an
    * equality digest, not a cursor or payload index) in the existing capacity row. */
  final case class Peak(versions: Long,bytes: Long,readBytes: Long,count: Int,tables: Map[String,InsertBound],batch: Boolean,position: Int,
    common: Erasures, exceptions: Map[String,Erasures]) {
    def erasures(k: Manifest.Key): Erasures = if (exceptions.isEmpty) common else exceptions.getOrElse(Digest.hash(Manifest.encodeKey(k)).hex,common)
  }
  given Codec[Peak] = Codec.forProduct9("versions","bytes","readBytes","count","tables","batch","position","common","exceptions")(Peak.apply)(p =>
    (p.versions,p.bytes,p.readBytes,p.count,p.tables,p.batch,p.position,p.common,p.exceptions))
  given Codec[Map[String,Peak]] = Codec.from(Decoder.decodeMap[String,Peak],Encoder.encodeMap[String,Peak])
  final case class At(table: String, namespace: String, source: String, id: String) {
    def key: String = Digest.hash(Manifest.canonicalJson(summon[Codec[At]].apply(this))).hex
  }
  given Codec[At] = Codec.forProduct4("table", "namespace", "source", "id")(At.apply)(a => (a.table, a.namespace, a.source, a.id))
  final case class StageProof(at: At, kind: Manifest.Kind, frames: Vector[StageContent], content: StageContent,keys: Vector[String] = Vector.empty)
  given Codec[StageProof] = Codec.forProduct5("at", "kind", "frames", "content","keys")(StageProof.apply)(s => (s.at,s.kind,s.frames,s.content,s.keys))

  final case class Receipt(expected: Progress, next: Progress, digest: Digest, stages: Vector[NamedStage], staged: Long, characters: Long,
    products: Vector[StageProof] = Vector.empty)
  given Codec[Receipt] = Codec.forProduct7("expected","next","digest","stages","staged","characters","products")(Receipt.apply)(r =>
    (r.expected,r.next,r.digest,r.stages,r.staged,r.characters,r.products))
  val SizedStage = "0000000000000-00000000-0000-0000-0000-000000000000"
  def intent(r: Reservation,c: At): Row = data(Intent,c.key,c,Columns.empty.copy(s1 = r.binding.hex))
  def promotionIntent(r: Reservation,c: At,sequence: Sequence,prior: Digest): Vector[Row] = Vector(intent(r,c),
    Row(State,LastIntent,c.key,Columns.empty.copy(s1 = prior.hex,n1 = sequence.value)))
  def pack[A: Codec](value: A): String = summon[Codec[A]].apply(value).noSpaces
  def unpack[A: Codec](text: String): A = try {
    val json = io.circe.parser.parse(text).fold(_ => refuse(Refusal.JournalDivergence), identity)
    val result = json.as[A].fold(_ => refuse(Refusal.JournalDivergence), identity)
    check(summon[Codec[A]].apply(result) == json, Refusal.JournalDivergence)
    result
  } catch { case NonFatal(_) => refuse(Refusal.JournalDivergence) }
  def data[A: Codec](kind: String, key: String, value: A, columns: Columns = Columns.empty): Row = Row(kind, key, pack(value), columns)
  def reservation(row: Row): Reservation = unpack[Reservation](row.body)
  def state(r: Reservation, serving: Boolean): Row = data(State, Archive, r, Columns.empty.copy(s1 = if (serving) Serving else ""))
  def readbackHead(row: Row): NativeHead = unpack[NativeHead](row.body)
  def verifiedRow(read: NativeHead): Row = data(VerifiedEvent, Archive, read)
  def progress(view: ReadView): Progress = unpack[Progress](lookup(view, State, ProgressKey).body)
  def setProgress(view: WriteView, next: Progress): Unit = view.put(data(State, ProgressKey, next))
  def negative(view: ReadView, id: FreezeId): Option[DisabledAt] = view.get(Negative, id.value.toString).map(row => unpack[DisabledAt](row.body))
}

/** Final changes, not calls to put/delete. Delegate even a repeated write to the real unit, and track a discarded
  * scope as the runtime does. The receipt's own two costs go in fixed-width native columns. */
private[clickhouse] final class TransferChanges(view: WriteView, stageAdmission: () => Unit) extends WriteView {
  export view.{head, stamp, maxAnswerBytes, unitLimits, range, get, getAll, select, staged, record, relyOnLease}
  def staging: ponygirls.clickhouse.Staging = { stageAdmission(); view.staging }
  private var changes = Map.empty[(String, String), Option[Row]]
  def put(row: Row): Unit = { view.put(row); changes = changes.updated((row.kind, row.key), Some(row)) }
  def delete(kind: String, key: String): Unit = { view.delete(kind, key); changes = changes.updated((kind, key), None) }
  def attempt[A](work: => A): A = {
    val before = changes
    var kept = false
    try {
      val result = view.attempt(work)
      kept = true
      result
    } finally if (!kept) changes = before
  }
  def servingLayout(previous: Option[Row]): Boolean = changes.getOrElse(ChronicleKinds.Layout.name -> ChronicleKinds.LayoutKey, previous)
    .exists(row => LayoutRow.version(row).contains(ChronicleKinds.LayoutVersion))
  def changedRows: Vector[Row] = changes.valuesIterator.flatten.toVector
  def changed: Boolean = changes.nonEmpty
  def versions: Long = changes.size + 1L
  def bytes: Long = changes.iterator.map {
    case (_, Some(row)) => Measure.of(row)
    case ((kind, key), None) => Measure.deletion(kind, key)
  }.sum + Measure.HeaderBytes
}
