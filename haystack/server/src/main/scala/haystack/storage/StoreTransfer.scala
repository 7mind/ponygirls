package haystack.storage

import cats.effect.IO
import haystack.domain.*
import io.circe.Json
import java.nio.charset.StandardCharsets.UTF_8
import java.security.MessageDigest
import java.time.Instant
import ponygirls.auth.{AccountImportRefusal, AccountImportRefused, AccountRecord}

/** One revision of an item as a store keeps it, whatever keeps it: what `ItemRepository.revision` answers of it (its
  * text as it was accepted, byte for byte, the item's creation and the revision's own time and author), the token that
  * wrote it, which `history` lists, and whether it is the item's current revision. The revisions of an item are 1, 2,
  * 3 and so on without a gap, they name one creation time and one creator, and exactly the last one is current. */
final case class RevisionSnapshot(key: ItemKey, revision: Long, documentCanonical: String, metadata: ItemMetadata, tokenId: String, current: Boolean)

/** One recorded write: the identity it was made under (the user and the token of its principal and its request id),
  * the digest of its operation, what the first commit under the identity decided (as that commit returned it:
  * `replayed` is false) and when. A store holds one for an identity. */
final case class RecordedWrite(userId: String, tokenId: String, requestId: String, digest: OperationDigest, outcome: Either[Fault, CommitSuccess], at: Instant)

/** How much one piece of an export holds at the most: `records` of them, and as many as weigh `bytes` together (the
  * texts of their documents in UTF-8); always one. */
final case class PieceBounds(records: Int, bytes: Long) {
  require(records >= 1 && bytes >= 1, "invalid piece bounds")
}
object PieceBounds {
  /** What a migration asks for: a piece is one unit of work of the store that takes it, and a document is up to
    * 1 MiB. */
  val production: PieceBounds = PieceBounds(256, 8L * 1024 * 1024)
}

/** Some records of an export in the export's own order, and where to go on: `next` is the position after the last of
  * them, to be passed as `after`; none when nothing follows this piece. A position is a text of the export that issued
  * it: a store reads it, nobody else does, and it means the same in a later export of the same store while what the
  * store holds has not changed. */
final case class ExportPiece[+A](records: Vector[A], next: Option[String])

/** What a store holds of what a migration carries, read at one state of the store for as long as the export lasts.
  *
  * `origin` names the store itself and stays the same for as long as the store exists; `activityProject` is the
  * project the store is bound to. Each kind is read in pieces of a bounded size ([[PieceBounds]]; a piece of account
  * rows may hold fewer than its bound, also none, before the last one), in an order of the store's own in which the
  * revisions of one item follow each other from 1 to its current one. A piece answers what
  * the store's own readers answer: a text that they do not read, and rows that contradict each other (a history with
  * a gap, an item without its current revision), fail the export with a [[TransferRefused]] and are never passed on.
  */
trait ExportView {
  def origin: String
  def activityProject: String
  def revisions(after: Option[String]): IO[ExportPiece[RevisionSnapshot]]
  def writes(after: Option[String]): IO[ExportPiece[RecordedWrite]]
  /** The rows of the account storage (`ponygirls.auth.AccountRecord`: opaque rows of the account library, each with
    * its kind and a fingerprint): the fingerprints of the declared directory, browser sessions, issued tokens,
    * imperative users, pending enrollments, and the indexing preferences of Haystack's accounts. */
  def accounts(after: Option[String]): IO[ExportPiece[AccountRecord]]
}

/** A store that a migration can read. `exporting` runs `work` over one state of the store: every piece of every kind
  * that `work` asks for is of that state, whatever is written meanwhile, or the export fails. It only reads. A store
  * that is not laid out as this binary reads it is refused before `work` runs
  * (`TransferRefusal.SourceNotCurrent`). */
trait StoreExport {
  def exporting[A](bounds: PieceBounds)(work: ExportView => IO[A]): IO[A]
}

/** What an import says of where its records come from: the store ([[ExportView.origin]]) and, as a text of the
  * importer's own, what that store held. A store keeps both from the first unit of an import. */
final case class ImportSource(origin: String, content: String)
/** How far an import came: the number of the last piece the store took (0: none yet) and what its importer said with
  * that piece about where to go on. */
final case class ImportProgress(sequence: Long, resume: String)

/** What a store says of imports. */
enum ImportState {
  /** The store holds nothing of the service: an import can begin. */
  case Empty
  /** The store holds what a server wrote, or laid out: it takes no import. */
  case Occupied
  /** An import began and has not ended. Until it has, the store refuses a server (`HaystackStorage.migrate` and
    * `initializeProjection` fail as a configuration fault). */
  case Unfinished(source: ImportSource, progress: ImportProgress)
  /** The store was filled by an import that ended: it is a store as any other, and takes no import. */
  case Complete(source: ImportSource)
}

/** A store that can be filled from an export, while it holds nothing of the service.
  *
  * '''Units.''' Every call but `importState` is one atomic unit of work: all of it takes effect, with the progress it
  * names, or nothing. `beginImport` takes effect only on an empty store, binds it to the activity project and makes it
  * [[ImportState.Unfinished]]; a piece takes effect only on an unfinished import and only as the next one
  * (`sequence` one above the progress the store holds), so that a piece sent twice, or out of its order, is refused
  * and changes nothing; `completeImport` takes effect only when `sequence` is the progress the store holds and no
  * item is left without its current revision.
  *
  * '''What a piece must be.''' The store keeps its own invariants, as its commits do: the revisions of an item arrive
  * in order, from 1, one creation time and one creator among them, the current one last, and an item arrives once; a
  * recorded write arrives once for an identity; a text must be one the store's readers read; the account rows keep
  * what the account library keeps unique (a session by its digest and its id, a token by its id and its digest). What a commit derives
  * from a revision (what `search` reads, the identities the accounts retain) is derived here by the same code; the
  * retrieval index is left to `HaystackStorage.initializeProjection`. A piece that breaks a rule is refused with a
  * [[TransferRefused]] and nothing of it is kept.
  *
  * '''Failures of the store''' are those of every unit of work ([[HaystackStorage]]): after one that leaves the
  * outcome unknown, `importState` tells whether the piece was taken. */
trait StoreImport {
  def importState: IO[ImportState]
  def beginImport(activityProjectId: String, source: ImportSource, resume: String): IO[Unit]
  def importRevisions(sequence: Long, records: Vector[RevisionSnapshot], resume: String): IO[Unit]
  def importWrites(sequence: Long, records: Vector[RecordedWrite], resume: String): IO[Unit]
  /** Rows of the account storage, through the account library's own import (`ponygirls.auth`): a row arrives once
    * under each key the library keeps unique, and is one its row stores accept. */
  def importAccounts(sequence: Long, records: Vector[AccountRecord], resume: String): IO[Unit]
  def completeImport(sequence: Long): IO[Unit]
}

object StoreImport {
  /** What a server is told of a store in the middle of an import: the text of the configuration fault. */
  val UnfinishedText = "the store is in the middle of a migration: run migrate-store again to finish it, or empty the store"
}

/** Why a store refused an export or an import by its own rules. `text` is fixed and carries no value of the store. */
enum TransferRefusal(val code: String, val text: String) {
  case SourceNotCurrent extends TransferRefusal("source-not-current", "the source is not laid out as this binary reads it: run migrate on it with this binary first")
  case SourceUnreadable extends TransferRefusal("source-unreadable", "the source holds a text this binary does not read: nothing can be carried until it is repaired")
  case SourceInconsistent extends TransferRefusal("source-inconsistent", "the source's rows contradict each other (an item's revisions are not 1 to its current one): nothing can be carried until it is repaired")
  case SourceChanged extends TransferRefusal("source-changed", "the source was written during the export")
  case TargetOccupied extends TransferRefusal("target-not-empty", "the target holds rows of another origin: an import needs an empty store")
  case NotImporting extends TransferRefusal("target-not-importing", "the target has no unfinished import")
  case OutOfOrder extends TransferRefusal("piece-out-of-order", "the piece is not the next one of the import")
  case BrokenChain extends TransferRefusal("revisions-out-of-order", "the revisions of an item are not 1 to its current one, in order")
  case Duplicate extends TransferRefusal("duplicate-record", "the target holds a record under the same key")
  case InvalidRecord extends TransferRefusal("invalid-record", "a record is not one the target's readers read")
}
/** A refusal of an export or of an import. An import that was refused wrote nothing. */
final case class TransferRefused(refusal: TransferRefusal) extends RuntimeException(refusal.code)
object TransferRefused {
  /** A piece of account rows taken by the account library's import: its refusals as this port tells them. */
  def accounts[A](take: => A): A = try take catch {
    case AccountImportRefused(AccountImportRefusal.Duplicate) => throw TransferRefused(TransferRefusal.Duplicate)
    case AccountImportRefused(AccountImportRefusal.Invalid) => throw TransferRefused(TransferRefusal.InvalidRecord)
  }
}

/** A count and a digest of a set of records, whatever order they came in: the digest is the sum, modulo 2^256, of the
  * SHA-256 of each record's encoding. Two sets of the same records have the same; two that differ have the same only
  * if SHA-256 fails. It tells accidents, not an adversary who chooses records. */
final case class KindDigest(count: Long, sum: BigInt) {
  def add(record: Array[Byte]): KindDigest = KindDigest(count + 1, (sum + BigInt(1, record)).mod(KindDigest.Modulus))
  def hex: String = String.format("%064x", sum.bigInteger)
}
object KindDigest {
  private val Modulus = BigInt(1) << 256
  val empty: KindDigest = KindDigest(0L, BigInt(0))
}

/** The encodings by which the records of a migration are counted and digested, on the side that gives them and on the
  * side that took them: of the values a store's readers answer, never of what a store keeps them as. */
object StoreDigest {
  /** The SHA-256 of an unambiguous encoding of the parts: a JSON array of them. */
  def of(parts: Json*): Array[Byte] = MessageDigest.getInstance("SHA-256").digest(Json.arr(parts*).noSpaces.getBytes(UTF_8))
  private def text(value: String): Json = Json.fromString(value)
  private def metadata(m: ItemMetadata): List[Json] = List(text(m.createdAt.toString), text(m.createdBy), text(m.modifiedAt.toString), text(m.modifiedBy))
  def revision(s: RevisionSnapshot): Array[Byte] =
    of((List(text(s.key.project), text(s.key.item), Json.fromLong(s.revision), text(s.documentCanonical)) ++ metadata(s.metadata) ++ List(text(s.tokenId), Json.fromBoolean(s.current)))*)
  def write(w: RecordedWrite): Array[Byte] = {
    val outcome = w.outcome.fold(
      refused => List(text("refused"), text(refused.code), text(refused.message), refused.currentRevision.fold(Json.Null)(Json.fromLong)),
      done => text("committed") :: Json.fromLong(done.revision) :: metadata(done.metadata))
    of((List(text(w.userId), text(w.tokenId), text(w.requestId), text(w.digest.format), text(w.digest.hex)) ++ outcome :+ text(w.at.toString))*)
  }
}

/** The rules of an import that every store keeps the same way: they need no row of the store. */
object ImportRules {
  private def refuse(refusal: TransferRefusal): Nothing = throw TransferRefused(refusal)
  /** The item an import is in the middle of: the last revision it took of it was not the current one. */
  final case class OpenItem(key: ItemKey, revision: Long, createdAt: Instant, createdBy: String)

  /** The next revision of an import after `open`: the one that follows in the open item, or revision 1 of another
    * item when none is open. Answers what is open after it, and the revision as the store's readers read it. */
  def next(open: Option[OpenItem], record: RevisionSnapshot): (Option[OpenItem], StoredItem) = {
    open match {
      case Some(item) =>
        if (item.key != record.key || record.revision != item.revision + 1 || record.metadata.createdAt != item.createdAt || record.metadata.createdBy != item.createdBy)
          refuse(TransferRefusal.BrokenChain)
      case None => if (record.revision != 1L) refuse(TransferRefusal.BrokenChain)
    }
    if (record.revision > Int.MaxValue) refuse(TransferRefusal.InvalidRecord)
    // A key without a qualified id is the key of no item, and a text the readers do not read is no revision.
    val document = try { record.key.qualified; DocumentCodec.decodeStored(record.documentCanonical) } catch { case _: Fault => refuse(TransferRefusal.InvalidRecord) }
    (Option.when(!record.current)(OpenItem(record.key, record.revision, record.metadata.createdAt, record.metadata.createdBy)),
      StoredItem(record.key, record.revision, document, record.documentCanonical, record.metadata))
  }

  /** A request id in the one spelling a store keeps: a UUID in lower case. A commit accepts version 7 only; a store
    * may hold a write of an earlier binary under another version, and keeps it. */
  private val RequestId = "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"
  /** A recorded write as a store keeps one: its request id in the one spelling, the digest format of this binary, and
    * the outcome as the first commit returned it. */
  def write(record: RecordedWrite): Unit =
    if (!record.requestId.matches(RequestId) || record.digest.format != OperationDigest.Format || record.outcome.exists(_.replayed)) refuse(TransferRefusal.InvalidRecord)
}
