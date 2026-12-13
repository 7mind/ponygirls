package chronicle.storage.mongodb

import chronicle.storage.transfer.{Refusal, TransferFailure}
import chronicle.storage.transfer.Manifest.*
import java.time.Instant
import java.util.UUID
import org.bson.{BsonDocument, BsonValue}
import ponygirls.mongodb.{Doc, MongoFailure, Stored}
import scala.jdk.CollectionConverters.*

/** Scratch only. The control owns keys, links, frame commitments and separate block windows. */
private[mongodb] object MongoTransferWorkImportRows {
  private val Scratch = "work stage"
  private def bad(kind: Kind): Nothing = throw TransferFailure(Refusal.InvalidRecord, Some(kind))
  private def id(uuid: UUID): BsonValue = Doc.text(uuid.toString)
  private def readId(in: Stored, field: String): UUID = UUID.fromString(in.text(field))
  private def optional[A](in: Stored, field: String)(read: => A): Option[A] =
    if (Option(in.document.get(field)).exists(_.isNull)) None else Some(read)
  private def optId(in: Stored, field: String): Option[UUID] = optional(in, field)(readId(in, field))
  private def instant(t: Instant): BsonDocument = Doc("seconds" -> Doc.long(t.getEpochSecond), "nanos" -> Doc.int(t.getNano))
  private def time(in: Stored, field: String): Instant = {
    val t = in.nested(field)
    Instant.ofEpochSecond(t.long("seconds"), t.int("nanos").toLong)
  }
  private def run(r: Run): BsonDocument = Doc("job" -> id(r.job), "run" -> id(r.run))
  private def run(in: Stored): Run = Run(readId(in, "job"), readId(in, "run"))
  private def scope(w: AttemptWindow): BsonDocument = Doc("run" -> run(w.run), "retry" -> Doc.long(w.retry), "window" -> Doc.int(w.window))
  private def scope(in: Stored): AttemptWindow = AttemptWindow(run(in.nested("run")), in.long("retry"), in.int("window"))
  private def checkpoint(at: CheckpointId): BsonDocument = Doc("run" -> run(at.run), "stage" -> Doc.int(at.stage.ordinal),
    "window" -> Doc.int(at.window), "part" -> Doc.int(at.part))
  private def checkpoint(in: Stored, kind: Kind): CheckpointId = CheckpointId(run(in.nested("run")),
    Stage.values.lift(in.int("stage")).getOrElse(bad(kind)), in.int("window"), in.int("part"))

  private def value(v: Value, k: Key): BsonDocument = v match {
    case Value.Opaque(raw) => Doc("opaque" -> Doc.bytes(raw.toArray))
    case Value.SemanticJson(json) => Doc("json" -> Doc.text(new String(
      MongoTransferWorkAcceptedCodec.canonical(json, 0, k).toArray, java.nio.charset.StandardCharsets.UTF_8)))
    case Value.Blocked(form, ref) => Doc("form" -> Doc.int(form.ordinal), "size" -> Doc.long(ref.length), "sha" -> Doc.bytes(ref.sha256.bytes.toArray))
  }
  private def value(in: Stored, kind: Kind): Value = {
    val v = in.nested("value")
    if (v.document.containsKey("opaque")) Value.Opaque(v.bytes("opaque").toVector)
    else if (v.document.containsKey("json")) Value.SemanticJson(io.circe.parser.parse(v.text("json")).getOrElse(bad(kind)))
    else Value.Blocked(ValueForm.values.lift(v.int("form")).getOrElse(bad(kind)), ValueRef(v.long("size"), Digest(v.bytes("sha").toVector)))
  }

  def stage(row: Record): BsonDocument = row match {
    case r: Record.Job => Doc("job" -> id(r.job), "source" -> id(r.revision.session), "revision" -> Doc.int(r.revision.revision),
      "profile" -> Doc.text(r.profile), "run" -> id(r.run), "state" -> Doc.int(r.state.ordinal), "attempts" -> Doc.int(r.attempts),
      "fence" -> Doc.long(r.fence), "until" -> Doc.optional(r.holdUntil)(instant), "error" -> Doc.optional(r.error)(Doc.text),
      "failed" -> Doc.optional(r.failureStage)(Doc.text), "completed" -> Doc.int(r.completedWindows), "total" -> Doc.optional(r.totalWindows)(Doc.int),
      "retry" -> Doc.long(r.retryEpoch), "transient" -> Doc.int(r.transientFailures), "range" -> Doc.optional(r.transientRange)(Doc.int),
      "epoch" -> Doc.long(r.indexingEpoch), "waiting" -> Doc.optional(r.waitingSince)(instant), "bulk" -> Doc.optional(r.bulk)(Doc.flag))
    case r: Record.Collector => Doc("owner" -> Doc.text(r.owner), "collector" -> Doc.text(r.collector), "sequence" -> Doc.long(r.sequence),
      "value" -> value(r.report, key(r)), "received" -> instant(r.receivedAt))
    case r: Record.CohortRequest => Doc("owner" -> Doc.text(r.owner), "request" -> id(r.request),
      "profile" -> Doc.text(r.targetProfile), "selection" -> Doc.text(r.selectionHash), "value" -> value(r.result, key(r)), "created" -> instant(r.createdAt))
    case r: Record.CohortMember => Doc("owner" -> Doc.text(r.owner), "request" -> id(r.request), "source" -> id(r.session),
      "revision" -> Doc.int(r.revision), "run" -> run(r.run), "epoch" -> Doc.long(r.targetEpoch),
      "previous" -> Doc.optional(r.previous)(id), "completed" -> Doc.optional(r.completed)(id), "retirement" -> Doc.optional(r.retirement)(id))
    case r: Record.Continuation => Doc("run" -> run(r.run), "donor" -> run(r.ended))
    case r: Record.Checkpoint => Doc("at" -> checkpoint(r.id), "input" -> Doc.text(r.inputHash), "output" -> Doc.text(r.outputHash),
      "content" -> Doc.optional(r.contentHash)(Doc.text), "value" -> value(r.payload, key(r)))
    case r: Record.CheckpointRef => Doc("at" -> checkpoint(r.id), "donor" -> checkpoint(r.source), "input" -> Doc.text(r.inputHash), "output" -> Doc.text(r.outputHash))
    case r: Record.Attempt => Doc("at" -> scope(r.window), "attempt" -> Doc.int(r.attempt), "input" -> Doc.text(r.inputHash),
      "fence" -> Doc.long(r.fence), "rejection" -> Doc.optional(r.rejection)(Doc.text), "accepted" -> Doc.optional(r.acceptedContinuations)(Doc.int),
      "kept" -> Doc.optional(r.continuedKeptHash)(Doc.text), "chain" -> Doc.optional(r.chain)(id))
    case r: Record.Partial => Doc("at" -> scope(r.window), "profile" -> Doc.text(r.profile), "content" -> Doc.text(r.contentHash),
      "input" -> Doc.text(r.inputHash), "attempt" -> Doc.int(r.attempt), "fragments" -> Doc.int(r.windowFragments), "covered" -> Doc.int(r.coveredFragments),
      "continuations" -> Doc.int(r.continuations), "stops" -> Doc.array(r.stops.map(Doc.int)), "chain" -> id(r.chain), "format" -> Doc.text(r.format),
      "value" -> value(r.kept, key(r)), "hash" -> Doc.text(r.keptHash))
    case r: Record.ActiveChain => Doc("at" -> scope(r.window), "chain" -> Doc.optional(r.chain)(id))
    case _ => bad(row.kind)
  }

  def restore(kind: Kind, doc: BsonDocument): Record = {
    val in = Stored(Scratch, doc)
    try kind match {
      case Kind.Job => Record.Job(readId(in, "job"), RevisionId(readId(in, "source"), in.int("revision")), in.text("profile"), readId(in, "run"),
        JobState.values.lift(in.int("state")).getOrElse(bad(kind)), in.int("attempts"), in.long("fence"), optional(in, "until")(time(in, "until")),
        in.textOption("error"), in.textOption("failed"), in.int("completed"), in.intOption("total"), in.long("retry"), in.int("transient"),
        in.intOption("range"), in.long("epoch"), optional(in, "waiting")(time(in, "waiting")), optional(in, "bulk")(in.flag("bulk")))
      case Kind.Collector => Record.Collector(in.text("owner"), in.text("collector"), in.long("sequence"), value(in, kind), time(in, "received"))
      case Kind.CohortRequest => Record.CohortRequest(in.text("owner"), readId(in, "request"), in.text("profile"), in.text("selection"), value(in, kind), time(in, "created"))
      case Kind.CohortMember => Record.CohortMember(in.text("owner"), readId(in, "request"), readId(in, "source"), in.int("revision"),
        run(in.nested("run")), in.long("epoch"), optId(in, "previous"), optId(in, "completed"), optId(in, "retirement"))
      case Kind.Continuation => Record.Continuation(run(in.nested("run")), run(in.nested("donor")))
      case Kind.Checkpoint => Record.Checkpoint(checkpoint(in.nested("at"), kind), in.text("input"), in.text("output"), in.textOption("content"), value(in, kind))
      case Kind.CheckpointRef => Record.CheckpointRef(checkpoint(in.nested("at"), kind), checkpoint(in.nested("donor"), kind), in.text("input"), in.text("output"))
      case Kind.Attempt => Record.Attempt(scope(in.nested("at")), in.int("attempt"), in.text("input"), in.long("fence"), in.textOption("rejection"),
        in.intOption("accepted"), in.textOption("kept"), optId(in, "chain"))
      case Kind.Partial => Record.Partial(scope(in.nested("at")), in.text("profile"), in.text("content"), in.text("input"), in.int("attempt"),
        in.int("fragments"), in.int("covered"), in.int("continuations"), doc.getArray("stops").getValues.asScala.map(_.asInt32.getValue).toVector,
        readId(in, "chain"), in.text("format"), value(in, kind), in.text("hash"))
      case Kind.ActiveChain => Record.ActiveChain(scope(in.nested("at")), optId(in, "chain"))
      case _ => bad(kind)
    } catch { case _: MongoFailure | _: java.time.DateTimeException | _: IllegalArgumentException | _: org.bson.BsonInvalidOperationException => bad(kind) }
  }
}
