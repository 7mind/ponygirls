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
  /** For which store the store was left, if it was ([[StoreRetirement]]): what the export's state says. */
  def retirement: Option[Retirement]
  /** Target verification also observes the item ports outside this view. A head-pinned view can refuse
    * `SourceChanged` if the store has moved since it opened. */
  def requireUnchanged: IO[Unit] = IO.unit
  /** The state a target can insist on when completing an import. */
  def completionFence: ImportFence = ImportFence.Unfenced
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

/** For which store a store was left. `successor` names the store that holds what this one held, in a form a person
  * reads and a line may print: the scheme, the host, the port and the database of where it is, never a credential;
  * `content` is the SHA-256 of the content that was carried there, in hexadecimal ([[Retirement.of]]). */
final case class Retirement(successor: String, content: String) {
  /** Whether a store can record it: a name of the bounded form and a digest. */
  def valid: Boolean = successor.matches(Retirement.Name) && content.matches(Retirement.Content)
}
object Retirement {
  /** A store's name: what a URL of a host and a database's name hold, and no more than a row of a ledger takes. */
  val Name = "[A-Za-z0-9._~%:/\\[\\]+-]{1,400}"
  val Content = "[0-9a-f]{64}"
  /** The retirement for `successor` of a store whose carried content, as one text, is `content`. */
  def of(successor: String, content: String): Retirement =
    Retirement(successor, MessageDigest.getInstance("SHA-256").digest(content.getBytes(UTF_8)).map(byte => f"${byte & 0xff}%02x").mkString)
}

/** A store that can be left for another one, which holds what it held, and taken back.
  *
  * '''Retired''', a store refuses every start (`HaystackStorage.migrate` fails as a configuration fault that names the
  * successor), of this binary and of every earlier one, by what the store itself holds; what is already open on it
  * goes on. Its export still opens, and says for what it was retired ([[ExportView.retirement]]).
  *
  * `retire` is one atomic write, made where a start reads: a start is before it or refused. The same retirement
  * again changes nothing; a store that is retired otherwise, or is not laid out as this binary reads it, is refused
  * with a [[TransferRefused]] and nothing is written. `restore` removes exactly this retirement, in one atomic write:
  * the store starts again as it was. A store that is not retired is left as it is; one that is retired otherwise is
  * refused. `restore`, as `standing`, takes a store that an earlier build of this binary laid out and retired: the
  * next start brings its layout up as it does for any earlier store. */
trait StoreRetirement {
  /** The store's own name ([[ExportView.origin]]) and for what it is retired, if it is: one read, which changes
    * nothing. Unlike the export it asks no more of the store's layout than that this binary or an earlier build of it
    * wrote it, so that a store an earlier build retired is taken back by a later one; a layout that holds anything
    * else is refused (`TransferRefusal.SourceNotCurrent`). */
  def standing: IO[StoreStanding]
  def retire(retirement: Retirement): IO[Unit]
  def restore(retirement: Retirement): IO[Unit]
}

/** What a store says of itself to a run that goes back: its name and for what it is retired, if it is. */
final case class StoreStanding(origin: String, retirement: Option[Retirement])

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
  /** The store was filled by an import, in part or whole, and then left for the store it was filled from
    * (`StoreImport.retireImport`): it refuses a server and takes no import. */
  case Retired(source: ImportSource)
  /** The store holds an import of `source` under the layout of another build than this binary. `later` false: an
    * earlier build's import that has not ended; this binary takes no piece of it and does not end it, and may leave
    * the store for its source (`StoreImport.retireImport`). `later` true: the store is laid out by a later build,
    * its import ended or not; this binary changes nothing of it. (An earlier build's import that ended is
    * [[Complete]]: a start brings its layout up.) */
  case OtherBuild(source: ImportSource, later: Boolean)
}

/** The verified target state carried into the import's final unit. */
enum ImportFence {
  case Unfenced
  case Head(value: Long)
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
  /** Completes a verified transfer. Where the read-back returned a fence, a mismatch is `SourceChanged`
    * and must be checked in the same unit that marks the import complete. */
  def completeVerifiedImport(sequence: Long, fence: ImportFence): IO[Unit] = fence match {
    case ImportFence.Unfenced => completeImport(sequence)
    case ImportFence.Head(_) => IO.raiseError(new IllegalStateException("target does not support a head fence"))
  }
  /** Leaves the store for the store its import came from: one unit, which takes effect only on a store that holds an
    * import of `source`, ended or not, and makes it [[ImportState.Retired]]. From then on the store refuses a server
    * (`HaystackStorage.migrate` and `initializeProjection` fail as a configuration fault that names the source), of
    * this binary and of every earlier one, and takes neither a piece nor the import's last unit; nothing takes it
    * back. On a store that was left for `source` already it changes nothing; any other store, and one that a later
    * build than this binary laid out, is refused with a [[TransferRefused]] and nothing is written. */
  def retireImport(source: ImportSource): IO[Unit]
}

object StoreImport {
  /** What a server is told of a store in the middle of an import: the text of the configuration fault. */
  val UnfinishedText = "the store is in the middle of a migration: run migrate-store again to finish it, or empty the store"
  /** What a server is told of a store that was left for the store it was filled from, `origin`. */
  def retiredText(origin: String): String = s"the store was left for the store it was migrated from, $origin, which is served again: empty this store before a new migration"
}

/** Why a store refused an export or an import by its own rules. `text` is fixed and carries no value of the store. */
enum TransferRefusal(val code: String, val text: String) {
  case SourceNotCurrent extends TransferRefusal("source-not-current", "the source is not laid out as this binary reads it: run migrate on it with this binary first")
  case SourceUnreadable extends TransferRefusal("source-unreadable", "the source holds a text this binary does not read: nothing can be carried until it is repaired")
  case SourceInconsistent extends TransferRefusal("source-inconsistent", "the source's rows contradict each other (an item's revisions are not 1 to its current one): nothing can be carried until it is repaired")
  case SourceChanged extends TransferRefusal("source-changed", "the source was written during the export")
  case SourceRetired extends TransferRefusal("source-retired", "the source is retired for another store or with other content: nothing was written")
  case SourceRetiredEarlier extends TransferRefusal("source-retired",
    "the source is retired, and laid out by an earlier build of this server: this binary does not go on from it: finish the migration with the build that began it, or go back with revert-store")
  case RetiredByLater extends TransferRefusal("source-retired",
    "the source was retired by a later build of this server than this binary: nothing was done; finish the migration or go back with that build or a later one")
  case TargetOccupied extends TransferRefusal("target-not-empty", "the target holds rows of another origin: an import needs an empty store")
  case NotImporting extends TransferRefusal("target-not-importing", "the target has no unfinished import")
  case NotOfSource extends TransferRefusal("target-other-source", "the target holds no import of this source: nothing was written")
  case LaterLayout extends TransferRefusal("target-later-build", "the target is laid out by a later build of this server than this binary: nothing was written")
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
