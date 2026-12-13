package blabber.storage

import blabber.domain.*
import cats.effect.IO
import io.circe.Json
import java.time.Instant
import java.nio.charset.StandardCharsets.UTF_8
import java.security.MessageDigest
import ponygirls.auth.{AccountImportRefused, AccountRecord}
import ponygirls.retrieval.AdoptedManifest

/** Chat cursors live in the room and participant records. A retained post also owns its request and replay outlooks. */
enum TransferRecord {
  case RoomRow(value: Room)
  case ParticipantRow(value: Participant)
  case PostRow(value: Message, requestId: Option[String], outlooks: Vector[RecipientOutlook])
  case DeclaredId(id: String, removed: Boolean)
  case Account(value: AccountRecord)
  case Manifest(value: AdoptedManifest)
}

enum TransferKind(val label: String) {
  case Rooms extends TransferKind("rooms")
  case Participants extends TransferKind("participants")
  case Posts extends TransferKind("posts")
  case DeclaredIds extends TransferKind("declared-ids")
  case Accounts extends TransferKind("accounts")
  case Manifest extends TransferKind("manifest")

  /** A post body can be 1 MiB, and the ClickHouse answer escapes both its JSON row and body. Other kinds are
    * metadata; the account library only exports one account kind per page. */
  def limit(bounds: TransferBounds): Int = this match {
    case Posts => bounds.records.min(8)
    case _ => bounds.records
  }
}
final case class TransferBounds(records: Int) {
  require(records > 0 && records <= TransferBounds.MaxRecords, "invalid transfer page size")
}
object TransferBounds {
  val MaxRecords = 32
  val Production = TransferBounds(MaxRecords)
}
final case class ExportPiece(records: Vector[TransferRecord], next: Option[String])

trait ExportView {
  /** Identity of the source database; targets have no source identity. */
  def source: Option[SourceStanding]
  /** A target head, checked by each page and by the final writing unit. */
  def head: Option[Long]
  def nextParticipant: Long
  def page(kind: TransferKind, after: Option[String]): IO[ExportPiece]
}
trait StoreExport {
  def exporting[A](bounds: TransferBounds)(work: ExportView => IO[A]): IO[A]
}
final case class SourceStanding(origin: String, retirement: Option[Retirement])
final case class Retirement(successor: String, source: ImportSource)
trait StoreRetirement {
  /** Refuses if the primary content has changed. Checks and installs the write fence atomically. */
  def retire(retirement: Retirement, bounds: TransferBounds): IO[Unit]
}
final case class ImportSource(origin: String, digest: String)
final case class ImportProgress(sequence: Long, kind: Option[TransferKind], after: Option[String])
final case class ImportMarker(source: ImportSource, progress: ImportProgress, complete: Boolean)
enum ImportState {
  case Empty, Occupied
  case Present(marker: ImportMarker)
}
trait StoreImport {
  def importState: IO[ImportState]
  def begin(source: ImportSource, nextParticipant: Long): IO[Unit]
  /** The piece and its progress become durable together, or neither does. */
  def take(previous: ImportProgress, piece: ExportPiece): IO[Unit]
  /** The only transition to a servable target, conditional on the verified head in this unit of work. */
  def complete(sequence: Long, verifiedHead: Long): IO[Unit]
}

final case class TransferRefused(code: String, text: String) extends RuntimeException(code)
object TransferRefused {
  val SourceLayout = TransferRefused("source-layout", "PostgreSQL must have the current Blabber layout; run migrate there first")
  val OtherTarget = TransferRefused("source-retired", "PostgreSQL has already been retired for another transfer")
  val RetiredWrite = TransferRefused("store-retired", "the PostgreSQL store is retired; use the destination")
  val SourceChanged = TransferRefused("source-changed", "PostgreSQL changed since export; stop source writers and restart with an empty target")
  val TargetOccupied = TransferRefused("target-not-empty", "the target is not empty; use a dedicated empty target")
  val OtherSource = TransferRefused("target-other-source", "the target belongs to another export; check the configuration and the source's retirement before resetting it")
  val TargetChanged = TransferRefused("target-changed", "the target changed during verification or completion; stop target writers and rerun migrate-store")
  val NotImporting = TransferRefused("target-not-importing", "there is no matching unfinished import")
  val Invalid = TransferRefused("invalid-record", "a transfer record or marker is invalid or duplicated")
  val Unfinished = TransferRefused("target-unfinished", "the target cannot serve until migrate-store finishes")
  val Verify = TransferRefused("verification-failed", "target read-back differs from PostgreSQL; do not serve the target")
  val Interrupted = TransferRefused("interrupted", "rerun migrate-store with the same configuration to resume")

  def accounts(work: => Unit): Unit = try work catch { case _: AccountImportRefused => throw Invalid }
}

private[blabber] object TransferRows {
  import TransferKind.*
  import TransferRecord.*
  val Initial: ImportProgress = ImportProgress(0L, Some(Rooms), None)
  private val Format = 2
  private def bad: Nothing = throw TransferRefused.Invalid

  def advance(previous: ImportProgress, piece: ExportPiece): ImportProgress = {
    val kind = previous.kind.getOrElse(bad)
    if (piece.records.size > kind.limit(TransferBounds.Production) || piece.records.exists(family(_) != kind) ||
      (piece.next.nonEmpty && piece.next == previous.after)) bad
    val next = if (piece.next.nonEmpty) Some(kind) else TransferKind.values.lift(kind.ordinal + 1)
    ImportProgress(Math.addExact(previous.sequence, 1L), next, piece.next)
  }
  def family(row: TransferRecord): TransferKind = row match {
    case RoomRow(_) => Rooms
    case ParticipantRow(_) => Participants
    case PostRow(_, _, _) => Posts
    case DeclaredId(_, _) => DeclaredIds
    case Account(_) => Accounts
    case TransferRecord.Manifest(_) => TransferKind.Manifest
  }
  def marker(m: ImportMarker): String = Json.obj(
    "format" -> Json.fromInt(Format), "origin" -> Json.fromString(m.source.origin), "digest" -> Json.fromString(m.source.digest),
    "sequence" -> Json.fromLong(m.progress.sequence), "kind" -> m.progress.kind.fold(Json.Null)(k => Json.fromString(k.label)),
    "after" -> m.progress.after.fold(Json.Null)(Json.fromString), "complete" -> Json.fromBoolean(m.complete)).noSpaces
  def marker(text: String): ImportMarker = {
    val c = io.circe.parser.parse(text).fold(_ => bad, _.hcursor)
    def read[A: io.circe.Decoder](name: String): A = c.get[A](name).fold(_ => bad, identity)
    if (read[Int]("format") != Format) bad
    val kind = read[Option[String]]("kind").map(name => TransferKind.values.find(_.label == name).getOrElse(bad))
    ImportMarker(ImportSource(read[String]("origin"), read[String]("digest")),
      ImportProgress(read[Long]("sequence"), kind, read[Option[String]]("after")), read[Boolean]("complete"))
  }
  def importing(marker: Option[ImportMarker]): ImportMarker = marker.filterNot(_.complete).getOrElse(throw TransferRefused.NotImporting)
  def servable(marker: Option[ImportMarker]): Unit = if (marker.exists(!_.complete)) throw TransferRefused.Unfinished
  def page(rows: Vector[(String, TransferRecord)], limit: Int): ExportPiece =
    ExportPiece(rows.map(_._2), Option.when(rows.size == limit)(rows.last._1))
}

private[blabber] object TransferDigest {
  import TransferRecord.*
  private def text(value: String): Json = Json.fromString(value)
  private def time(value: Instant): Json = text(value.toString)
  private def number(value: Long): Json = Json.fromLong(value)
  private def optional[A](value: Option[A])(write: A => Json): Json = value.fold(Json.Null)(write)
  private def agent(a: AgentInfo): Json = Json.arr(text(a.username), text(a.hostname), text(a.harness), text(a.sessionId), text(a.model), text(a.effort))
  private def room(r: Room): Json = Json.arr(text(r.id), text(r.topic), number(r.retentionDays), number(r.lastSeq), text(r.createdBy),
    time(r.createdAt), optional(r.archived)(a => Json.arr(time(a.at), text(a.by))))
  private def participant(p: Participant): Json = Json.arr(number(p.id), text(p.room), text(p.owner), text(p.nick), text(p.kind.toString),
    text(p.displayName), optional(p.agent)(agent), optional(p.sessionKey)(text), text(p.about), text(p.state.toString), text(p.accept.toString),
    number(p.ackedSeq), optional(p.lastSeenAt)(time), time(p.activeSince), text(p.activity.toString), optional(p.leftAt)(time), optional(p.reportedAt)(time))
  private def message(m: Message): Json = Json.arr(text(m.room), number(m.seq), text(m.kind.toString), text(m.actor),
    optional(m.sender)(s => Json.arr(number(s.participantId), text(s.handle), text(s.kind.toString))), optional(m.agent)(agent),
    optional(m.event)(event => text(event.toString)), Json.fromValues(m.to.map(r => Json.arr(number(r.participantId), text(r.owner), text(r.handle)))),
    text(m.body), optional(m.replyTo)(value => number(value)), time(m.createdAt))

  def hash(text: String): Array[Byte] = MessageDigest.getInstance("SHA-256").digest(text.getBytes(UTF_8))
  def hex(bytes: Array[Byte]): String = bytes.map(byte => f"${byte & 255}%02x").mkString
  private def json(parts: Json*): Array[Byte] = hash(Json.arr(parts*).noSpaces)
  private def fingerprint(row: TransferRecord): (String, Array[Byte]) = row match {
    case RoomRow(value) => TransferKind.Rooms.label -> json(room(value))
    case ParticipantRow(value) => TransferKind.Participants.label -> json(participant(value))
    case PostRow(post, request, outlooks) => TransferKind.Posts.label -> json(message(post),
      optional(request)(text), Json.fromValues(outlooks.map(o => Json.arr(text(o.handle), text(o.outlook.toString)))))
    case DeclaredId(id, removed) => TransferKind.DeclaredIds.label -> json(Json.fromString(id), Json.fromBoolean(removed))
    case Account(account) => account.kind -> account.fingerprint
    case TransferRecord.Manifest(adoption) => TransferKind.Manifest.label -> json(adoption.manifest.json, Json.fromString(adoption.source.toString), Json.fromString(adoption.adoptedAt.toString))
  }

  /** Order independent, like Haystack: count and sum of SHA-256 fingerprints modulo 2^256 per kind. */
  final case class Content(nextParticipant: Long, kinds: Map[String, (Long, BigInt)]) {
    def add(rows: Vector[TransferRecord]): Content = copy(kinds = rows.foldLeft(kinds) { (held, row) =>
      val (kind, digest) = fingerprint(row)
      val (count, sum) = held(kind)
      held.updated(kind, (count + 1L, (sum + BigInt(1, digest)).mod(Modulus)))
    })
    private def ordered = kinds.toVector.sortBy(_._1)
    def id: String = hex(hash(ordered.map { case (kind, (count, sum)) => s"$kind=$count:${sum.toString(16)}" }.mkString(s"v1:$nextParticipant;", ";", "")))
    def counts: String = ordered.map { case (kind, (count, _)) => s"$kind=$count" }.mkString(" ")
  }
  private val Modulus = BigInt(1) << 256
  def empty(nextParticipant: Long): Content = Content(nextParticipant,
    (TransferKind.values.toVector.filterNot(_ == TransferKind.Accounts).map(_.label) ++ AccountRecord.Kinds).map(_ -> (0L, BigInt(0))).toMap)
}
