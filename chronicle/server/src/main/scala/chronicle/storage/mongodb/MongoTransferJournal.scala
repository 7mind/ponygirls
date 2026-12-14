package chronicle.storage.mongodb

import chronicle.DomainError
import chronicle.storage.files.RootBinding
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import java.time.Instant
import java.util.UUID
import org.bson.{BsonDocument, BsonValue}
import ponygirls.mongodb.{Doc, MeasuredCommit, Query, ReadUnit, Stored, WriteUnit}
import scala.jdk.CollectionConverters.*

private[mongodb] object MongoTransferJournal {
  val control: Collection = Collection("ch_transfer_control", Vector.empty)
  val journal: Collection = Collection("ch_transfer_journal", Vector.empty)
  val anchor: Collection = Collection("ch_transfer_anchor", Vector.empty)
  private val StateId = "target"
  private val ValidationId = "validation"

  enum Mode { case Reserved, Verified, Disabled, Complete }
  final case class State(reservation: Reservation, progress: Progress, head: NativeHead, mode: Mode,
    certificate: Map[Kind, Certificate], admitted: Admitted, catalogue: Option[Digest] = None,
    inspected: Option[NativeHead] = None, verifiedAt: Option[NativeHead] = None, transition: Option[UUID] = None,
    handoff: Option[UUID] = None) {
    def verified: Verified = Verified(reservation, inspected.get, verifiedAt.get)
    /** The decision this row delivers. A file-placed archive needs the stored hand-off to be the exact one of its own
      * binding and retirement; a database-placed one carries none. Anything else is not a valid Complete. */
    def completed: Complete = {
      val retirement = Retirement(reservation, verified, transition.get)
      val proof = reservation.placement match {
        case Placement.Files(binding) =>
          val stored = RootHandoff(binding, retirement, handoff.getOrElse(throw TransferFailure(Refusal.RootAuthority)))
          if (stored != RootAuthority.handoff(binding, retirement)) throw TransferFailure(Refusal.RootAuthority)
          Some(stored)
        case Placement.Store =>
          if (handoff.nonEmpty) throw TransferFailure(Refusal.RootAuthority)
          None
      }
      Complete(verified, retirement, head, proof)
    }
  }
  final case class Admitted(declaration: Digest, accountKey: Digest, linkDocuments: Long, linkKeys: Long, bounds: Bounds)
  final case class Certificate(count: Long, bytes: Long, sum: Digest) {
    def add(row: Record): Certificate = {
      val wire = encode(row)
      val added = (BigInt(1, sum.bytes.toArray) + BigInt(1, Digest.hash(wire).bytes.toArray)).toByteArray.takeRight(32)
      Certificate(Math.incrementExact(count), Math.addExact(bytes, wire.size.toLong), Digest(Vector.fill(32 - added.length)(0.toByte) ++ added))
    }
  }
  val EmptyCertificate: Certificate = Certificate(0L, 0L, Digest(Vector.fill(32)(0.toByte)))

  private def uuid(value: UUID): BsonValue = Doc.text(value.toString)
  private def uuid(in: Stored, name: String): UUID = UUID.fromString(in.text(name))
  private def digest(value: Digest): BsonValue = Doc.bytes(value.bytes.toArray)
  private def digest(in: Stored, name: String): Digest = Digest(in.bytes(name).toVector)
  private def token(value: Bytes): BsonValue = Doc.bytes(value.toArray)
  private def optional[A](in: Stored, name: String)(read: BsonValue => A): Option[A] = Option(in.document.get(name)).filterNot(_.isNull).map(read)
  private def kind(id: Int): Kind = Kind.values.find(_.id == id).getOrElse(throw TransferFailure(Refusal.InvalidRecord))
  private def native(in: Stored, target: TargetId): NativeHead = NativeHead(target, in.long("generation"), in.bytes("nonce").toVector)
  private def native(head: NativeHead): BsonDocument = Doc("generation" -> Doc.long(head.generation), "nonce" -> token(head.token))

  // Negative reservations must carry the original binding even for placement that preflight would refuse.
  private def frozen(value: Frozen): BsonDocument = {
    val h = value.header
    val root = h.placement match {
      case Placement.Store => None
      case Placement.Files(binding) => Some(Doc("version" -> Doc.int(binding.version), "archive" -> uuid(binding.archive),
        "nonce" -> uuid(binding.nonce), "device" -> Doc.long(binding.device), "inode" -> Doc.long(binding.inode)))
    }
    val t = value.request.successor
    Doc("instance" -> uuid(t.instance), "database" -> Doc.text(t.database), "sourceLayout" -> Doc.int(h.sourceLayout),
      "archive" -> uuid(h.archive), "freeze" -> uuid(h.freeze), "at" -> Doc.text(h.frozenAt.toString), "placement" -> Doc.optional(root)(identity),
      "deployment" -> digest(h.deployment), "accounts" -> digest(h.accountKeyIdentity), "adoption" -> digest(h.adoption), "policy" -> digest(h.policy))
  }
  private def frozen(in: Stored): Frozen = {
    val target = TargetId(uuid(in, "instance"), in.text("database"), Backend.MongoDB)
    val id = uuid(in, "freeze")
    val placement = optional(in, "placement") { doc =>
      val root = Stored(in.collection, doc.asDocument())
      Placement.Files(RootBinding(root.int("version"), uuid(root, "archive"), uuid(root, "nonce"), root.long("device"), root.long("inode")))
    }.getOrElse(Placement.Store)
    Frozen(FreezeRequest(FreezeId(id), target, placement), Header(in.int("sourceLayout"), uuid(in, "archive"), id,
      Instant.parse(in.text("at")), placement, digest(in, "deployment"), digest(in, "accounts"), digest(in, "adoption"), digest(in, "policy")))
  }

  private def progress(p: Progress): BsonDocument = {
    val fields = Doc("sequence" -> Doc.long(p.sequence.value))
    p.phase match {
      case Phase.Copy(k, after) => fields.append("phase", Doc.text("copy")).append("kind", Doc.int(k.id))
        .append("cursor", Doc.optional(after)(c => Doc.text(encodeCursor(c))))
      case Phase.Link(after) => fields.append("phase", Doc.text("link")).append("cursor", Doc.optional(after)(token))
      case Phase.Fill(after) => fields.append("phase", Doc.text("fill")).append("cursor", Doc.optional(after)(token))
      case Phase.Ready => fields.append("phase", Doc.text("ready"))
    }
  }
  private def progress(in: Stored): Progress = Progress(Sequence(in.long("sequence")), in.text("phase") match {
    case "copy" => Phase.Copy(kind(in.int("kind")), in.textOption("cursor").map(decodeCursor))
    case "link" => Phase.Link(optional(in, "cursor")(_.asBinary().getData.toVector))
    case "fill" => Phase.Fill(optional(in, "cursor")(_.asBinary().getData.toVector))
    case "ready" => Phase.Ready
    case _ => throw TransferFailure(Refusal.InvalidRecord)
  })

  private def certificates(values: Map[Kind, Certificate]): BsonValue = Doc.array(values.toVector.sortBy(_._1.id).map { (k, c) =>
    Doc("kind" -> Doc.int(k.id), "count" -> Doc.long(c.count), "bytes" -> Doc.long(c.bytes), "sum" -> digest(c.sum))
  })
  private def certificates(in: Stored): Map[Kind, Certificate] = in.document.getArray("certificate").iterator.asScala.map { value =>
    val c = Stored(control.name, value.asDocument())
    kind(c.int("kind")) -> Certificate(c.long("count"), c.long("bytes"), digest(c, "sum"))
  }.toMap

  def current(unit: ReadUnit): Option[State] = control.in(unit).get(StateId).map { document =>
    val in = Stored(control.name, document)
    val reservation = Reservation(frozen(in.nested("source")), digest(in, "root"))
    def witness(field: String): Option[NativeHead] = optional(in, field)(value => native(Stored(control.name, value.asDocument()), reservation.target))
    val admitted = in.nested("admitted")
    State(reservation, progress(in.nested("progress")), native(in.nested("head"), reservation.target), Mode.valueOf(in.text("mode")),
      certificates(in), Admitted(digest(admitted, "declaration"), digest(admitted, "accountKey"), admitted.long("documents"), admitted.long("keys"), Bounds(admitted.int("rows"),admitted.long("bytes"))),
      optional(in, "catalogue")(v => Digest(v.asBinary().getData.toVector)), witness("inspected"), witness("verified"), in.textOption("transition").map(UUID.fromString),
      optional(in, "handoff")(value => UUID.fromString(value.asString().getValue)))
  }
  def put(unit: WriteUnit, state: State): Unit = control.in(unit).put(document(state))
  /** The hand-off is one more field of this document, present only when there is one: a Store control keeps its form. */
  def document(state: State): BsonDocument = {
    val doc = Doc(
      "_id" -> Doc.text(StateId), "source" -> frozen(state.reservation.frozen), "root" -> digest(state.reservation.root),
      "progress" -> progress(state.progress), "head" -> native(state.head), "mode" -> Doc.text(state.mode.toString),
      "certificate" -> certificates(state.certificate), "catalogue" -> Doc.optional(state.catalogue)(digest),
      "admitted" -> Doc("declaration" -> digest(state.admitted.declaration), "accountKey" -> digest(state.admitted.accountKey),
        "documents" -> Doc.long(state.admitted.linkDocuments), "keys" -> Doc.long(state.admitted.linkKeys),
        "rows" -> Doc.int(state.admitted.bounds.records), "bytes" -> Doc.long(state.admitted.bounds.bytes)),
      "inspected" -> Doc.optional(state.inspected)(native), "verified" -> Doc.optional(state.verifiedAt)(native),
      "transition" -> Doc.optional(state.transition)(uuid))
    state.handoff.foreach(proof => doc.append("handoff", uuid(proof)))
    doc
  }

  def anchorReservation(unit: WriteUnit, r: Reservation): Unit =
    anchor.in(unit).insert(Doc("_id" -> Doc.text(StateId), "binding" -> digest(r.binding)))
  def anchored(unit: ReadUnit): Boolean = anchor.in(unit).first(Query.id(StateId)).nonEmpty
  def checkAnchor(unit: ReadUnit, r: Reservation): Unit = {
    if (!anchor.in(unit).get(StateId).exists(doc => digest(Stored(anchor.name, doc), "binding") == r.binding))
      throw TransferFailure(Refusal.TargetChanged)
  }
  def checkInitialControl(unit: ReadUnit, r: Reservation): Unit = {
    checkAnchor(unit, r)
    def extra(c: Collection): Boolean = c.in(unit).first(Query(com.mongodb.client.model.Filters.ne("_id", StateId))).nonEmpty
    if (extra(control) || extra(anchor)) throw TransferFailure(Refusal.TargetOccupied)
  }

  def validation(unit: ReadUnit): Map[Kind, Certificate] = control.in(unit).get(ValidationId)
    .fold(Map.empty[Kind, Certificate])(doc => certificates(Stored(control.name, doc)))
  def validation(unit: WriteUnit, values: Map[Kind, Certificate]): Unit =
    control.in(unit).put(Doc("_id" -> Doc.text(ValidationId), "certificate" -> certificates(values)))

  private def negativeKey(id: FreezeId): String = s"disabled/${id.value}"
  def negative(unit: ReadUnit, id: FreezeId): Option[(Cancelling, Disabled)] = control.in(unit).get(negativeKey(id)).map { doc =>
    val in = Stored(control.name, doc)
    val source = frozen(in.nested("source"))
    Cancelling(source, uuid(in, "cancelling")) -> Disabled(id, source.request.successor, uuid(in, "disabled"))
  }
  def disable(unit: WriteUnit, cancelling: Cancelling, disabled: Disabled): Unit = control.in(unit).insert(Doc(
    "_id" -> Doc.text(negativeKey(disabled.id)), "source" -> frozen(cancelling.frozen),
    "cancelling" -> uuid(cancelling.transition), "disabled" -> uuid(disabled.transition)))

  // The _id index serves both exact replay and a one-row reservation probe if standing was destroyed.
  private def journalKey(r: Reservation, sequence: Sequence): String =
    Keys.of(Keys.id(r.id.value), Keys.id(r.target.instance), Keys.text(r.binding.hex), Keys.number(sequence.value))
  private def hasJournal(unit: ReadUnit, range: org.bson.conversions.Bson): Boolean =
    journal.in(unit).first(Query(range).projected(ContentRows.only("_id"))).nonEmpty
  def namesReservation(unit: ReadUnit, r: Reservation): Boolean =
    hasJournal(unit, Keys.under(Keys.id(r.id.value), Keys.id(r.target.instance), Keys.text(r.binding.hex)))
  def namesFreeze(unit: ReadUnit, freeze: FreezeId, target: => TargetId): Boolean =
    hasJournal(unit, Keys.under(Keys.id(freeze.value))) &&
      hasJournal(unit, Keys.under(Keys.id(freeze.value), Keys.id(target.instance)))

  def marker(r: Reservation, expected: Progress, next: Progress, sum: Digest, head: NativeHead): BsonDocument = Doc(
    "_id" -> Doc.text(journalKey(r, expected.sequence)), "binding" -> digest(r.binding),
    "expected" -> progress(expected), "next" -> progress(next), "digest" -> digest(sum), "nonce" -> token(head.token))

  def evidence(head: NativeHead, receipt: MeasuredCommit): CommitEvidence = {
    if (receipt.head != head.generation) throw TransferFailure(Refusal.TargetChanged)
    val cost = receipt.cost
    CommitEvidence.Mongo(head, NativeCost.Mongo(cost.documents, cost.indexEntries, cost.bsonBytes))
  }
  def entry(unit: ReadUnit, r: Reservation, sequence: Sequence): Option[JournalEntry] =
    journal.in(unit).get(journalKey(r, sequence)).map { marker =>
      val in = Stored(journal.name, marker)
      if (digest(in, "binding") != r.binding) throw TransferFailure(Refusal.WrongReservation)
      val receipt = MeasuredCommit.fromMarker(journal.name, marker)
      JournalEntry(r, progress(in.nested("expected")), progress(in.nested("next")), digest(in, "digest"),
        evidence(NativeHead(r.target, receipt.head, in.bytes("nonce").toVector), receipt))
    }

  def guard(unit: ReadUnit): Unit = {
    val refused = control.in(unit).first(Query.id(StateId)) match {
      case Some(doc) => doc.get("mode") != Doc.text(Mode.Complete.toString) || !Layout.held(unit).contains(Layout.Number.toString)
      case None => anchored(unit) || (Layout.held(unit).isEmpty && MongoTransferInventory.unlaidData(unit))
    }
    if (refused) throw DomainError("transfer-reserved", "this MongoDB store is reserved for transfer or has lost its serving layout")
  }
}
