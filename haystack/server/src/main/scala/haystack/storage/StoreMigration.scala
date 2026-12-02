package haystack.storage

import cats.effect.IO
import cats.effect.implicits.*
import cats.syntax.all.*
import haystack.domain.{Fault, ItemKey, StoredItem}
import io.circe.Json
import io.circe.parser.parse
import ponygirls.auth.AccountRecord
import ponygirls.runtime.StartFailure.stage

/** Why a migration did not go on. `text` is fixed and says what the operator does next. */
enum StoreMigrationRefusal(val code: String, val text: String) {
  case OtherProject extends StoreMigrationRefusal("config", "activity namespace mismatch")
  case TargetOccupied extends StoreMigrationRefusal("target-not-empty", "the target holds rows that no migration of this source wrote: empty the target store and run again")
  case TargetOtherSource extends StoreMigrationRefusal("target-other-source",
    "the target holds an unfinished migration of another source, or the source changed since it began: empty the target store and run again")
  case TargetComplete extends StoreMigrationRefusal("target-complete", "the target holds a completed migration: nothing was done")
  case ContentDiffers extends StoreMigrationRefusal("verification-failed", "the target does not hold what the source holds: the migration is not completed; empty the target store and run again")
  case AnswersDiffer extends StoreMigrationRefusal("verification-failed", "the target does not answer as the source does: the migration is not completed; empty the target store and run again")
  case SourceChanged extends StoreMigrationRefusal("source-changed",
    "the source was written during the run: the migration is not completed; stop every server of the source, empty the target store and run again")
  case TargetChanged extends StoreMigrationRefusal("target-changed",
    "the target was written while the run read it back: the migration is not completed; stop whatever else writes the target store and run the command again")
  case Interrupted extends StoreMigrationRefusal("interrupted", "interrupted: run the command again to go on")
}
final case class StoreMigrationRefused(refusal: StoreMigrationRefusal) extends RuntimeException(refusal.code)

/** The migration of everything primary a store holds into a store that holds nothing, over the ports alone: it reads
  * the source through [[StoreExport]] and its `items`, fills the target through [[StoreImport]] and reads it back
  * through [[StoreExport]] and its `items`. It names no backend.
  *
  * '''One run''', every step of which only reads the source:
  *  1. `source`. One export of the source is opened and stays open until the last piece is copied. All of it is read
  *     once and counted and digested by kind ([[StoreDigest]]): that is the ''content'' the run carries, and with the
  *     store's own name what the target is told its records come from.
  *  2. `target`. An empty target begins the import. A target in the middle of an import of the same store with the
  *     same content goes on after the last piece it holds; any other target is refused, and nothing is written (one
  *     that holds a completed import or rows of another origin, before the source is read through).
  *  3. `copy`. Piece by piece, in the kinds' order (revisions, recorded writes, account rows), each piece one unit of
  *     the target that also records where to go on.
  *  4. `verify`, with the source's export closed. The target is read through its own export, and holds the content
  *     counted in step 1, kind by kind, or the run fails. A target whose export fails as written to while it is
  *     open (another writer committed between two pieces of the read-back) fails the run as that, `TargetChanged`:
  *     nothing was compared, and the next run reads the target back anew. Then the answers of the two stores'
  *     `items` are compared: all current items, and of each item its history and every revision, and the four sets
  *     of observed values (the account rows are compared by their content alone: what a session or a token answers
  *     needs its secret).
  *     Last, the source is exported and counted once more: content other than the first is a source that was written
  *     during the run, which fails it (answers that differ are told as that too, when it is the reason).
  *  5. `complete`. The target's last unit of the import.
  * A run that fails or dies before step 5 leaves the target in the middle of the import, which no server starts on;
  * the next run goes on from it or refuses it. `after` runs when a unit of the target has ended, with which one: what
  * stops a run there for a test. `stopped` is asked before every unit: a run that is told to stop fails `Interrupted`
  * with nothing in progress.
  *
  * What it does not carry is what the ports rebuild: the retrieval index (`HaystackStorage.initializeProjection` of
  * the first server on the target). `report` gets one line for each step and piece: counts and names of kinds, never
  * a value of the store. */
final class StoreMigration(source: HaystackStorage & StoreExport, target: HaystackStorage & StoreImport & StoreExport, activityProjectId: String, bounds: PieceBounds,
    report: String => IO[Unit], after: StoreMigration.Step => IO[Unit], stopped: IO[Boolean]) {
  import StoreMigration.*

  private def refuse[A](refusal: StoreMigrationRefusal): IO[A] = IO.raiseError(StoreMigrationRefused(refusal))
  private val proceed: IO[Unit] = stopped.flatMap(IO.raiseWhen(_)(StoreMigrationRefused(StoreMigrationRefusal.Interrupted)))

  /** Every record of a kind, piece by piece. */
  private def each[A](read: Option[String] => IO[ExportPiece[A]])(take: Vector[A] => IO[Unit]): IO[Unit] = {
    def loop(after: Option[String]): IO[Unit] = proceed *> read(after).flatMap(piece => take(piece.records) *> piece.next.fold(IO.unit)(next => loop(Some(next))))
    loop(None)
  }
  private def digest[A](read: Option[String] => IO[ExportPiece[A]], encode: A => Array[Byte]): IO[KindDigest] =
    IO.ref(KindDigest.empty).flatMap(sum => each(read)(records => sum.update(held => records.foldLeft(held)((digest, record) => digest.add(encode(record))))) *> sum.get)
  /** What an export holds, counted and digested by kind. */
  private def content(view: ExportView): IO[Content] = for {
    revisions <- digest(view.revisions, StoreDigest.revision)
    writes <- digest(view.writes, StoreDigest.write)
    // The account rows come kind after kind; each kind has its count and digest, also one without a row.
    accounts <- IO.ref(AccountRecord.Kinds.map(_ -> KindDigest.empty).toMap).flatMap(sums =>
      each(view.accounts)(records => sums.update(held => records.foldLeft(held)((kinds, record) => kinds.updated(record.kind, kinds(record.kind).add(record.fingerprint))))) *> sums.get)
  } yield Content(Vector(Revisions -> revisions, Writes -> writes) ++ AccountRecord.Kinds.map(kind => kind -> accounts(kind)))

  /** The pieces of one kind from `from` on, each a unit of the target under the next number; answers the number of
    * the last one. The last piece of a kind names the next kind as where to go on, also when it is empty. */
  private def copy[A](kind: String, following: String, read: Option[String] => IO[ExportPiece[A]], write: (Long, Vector[A], String) => IO[Unit])(sequence: Long, from: Option[String]): IO[Long] =
    proceed *> read(from).flatMap { piece =>
      val resume = piece.next.fold(Resume(following, None))(position => Resume(kind, Some(position)))
      write(sequence + 1, piece.records, resume.text) *> report(s"copy kind=$kind piece=${sequence + 1} records=${piece.records.size}") *> after(Step.Piece(sequence + 1)) *>
        piece.next.fold(IO.pure(sequence + 1))(next => copy(kind, following, read, write)(sequence + 1, Some(next)))
    }
  private def copyFrom(view: ExportView, progress: ImportProgress): IO[Long] = {
    val resume = Resume.of(progress.resume)
    def revisions(sequence: Long, from: Option[String]): IO[Long] = copy(Revisions, Writes, view.revisions, target.importRevisions)(sequence, from)
    def writes(sequence: Long, from: Option[String]): IO[Long] = copy(Writes, Accounts, view.writes, target.importWrites)(sequence, from)
    def accounts(sequence: Long, from: Option[String]): IO[Long] = copy(Accounts, Done, view.accounts, target.importAccounts)(sequence, from)
    resume.kind match {
      case Revisions => revisions(progress.sequence, resume.after).flatMap(writes(_, None)).flatMap(accounts(_, None))
      case Writes => writes(progress.sequence, resume.after).flatMap(accounts(_, None))
      case Accounts => accounts(progress.sequence, resume.after)
      case Done => IO.pure(progress.sequence)
      case _ => refuse(StoreMigrationRefusal.TargetOtherSource)
    }
  }

  /** What `items` answers of an item or a revision, as far as two stores answer the same: the document as its text. */
  private def answer(item: StoredItem): (ItemKey, Long, String, haystack.domain.ItemMetadata) = (item.key, item.revision, item.documentCanonical, item.metadata)
  private def same[A](ask: ItemRepository => IO[A]): IO[A] =
    (ask(source.items), ask(target.items)).parTupled.flatMap((first, second) => if (first == second) IO.pure(first) else refuse(StoreMigrationRefusal.AnswersDiffer))
  private val answers: IO[Unit] = for {
    current <- same(_.allCurrent().map(_.map(answer).sortBy(_._1.qualified)))
    revisions <- current.parTraverseN(Readers) { (key, _, _, _) =>
      proceed *> same(_.history(key)).flatMap(history => history.traverse_(meta => same(_.revision(key, meta.revision).map(_.map(answer)))).as(history.size))
    }
    _ <- ValueSets.traverse_(set => same(_.observedValues(set)))
    _ <- report(s"verify answers items=${current.size} revisions=${revisions.sum}")
  } yield ()

  def run: IO[Summary] = proceed *> stage("source", source.exporting(bounds) { view =>
    for {
      _ <- IO.raiseWhen(view.activityProject != activityProjectId)(StoreMigrationRefused(StoreMigrationRefusal.OtherProject))
      // A target that takes no import is refused before the source is read through.
      state <- stage("target", target.importState.flatTap {
        case ImportState.Complete(_) => refuse(StoreMigrationRefusal.TargetComplete)
        case ImportState.Occupied => refuse(StoreMigrationRefusal.TargetOccupied)
        case _ => IO.unit
      })
      carried <- content(view)
      _ <- report("source " + carried.counts)
      from = ImportSource(view.origin, carried.text)
      progress <- stage("target", state match {
        case ImportState.Unfinished(held, progress) if held == from => report(s"target resumed after piece=${progress.sequence}").as(progress)
        case ImportState.Unfinished(_, _) => refuse(StoreMigrationRefusal.TargetOtherSource)
        // The store itself refuses the first unit if it is no longer empty.
        case _ => target.beginImport(activityProjectId, from, Resume(Revisions, None).text) *> report("target begun") *> after(Step.Begun).as(ImportProgress(0L, Resume(Revisions, None).text))
      })
      pieces <- stage("copy", copyFrom(view, progress))
    } yield (carried, view.origin, pieces)
  }).flatMap { (carried, origin, pieces) =>
    // What the source holds now, outside the export the copy read: anything written since is seen here.
    val unchanged = source.exporting(bounds)(view => content(view).map(_ -> view.origin)).map(_ == (carried, origin))
    stage("verify", for {
      // The target's own export says "written during the export" of the target: here that is not the source.
      held <- target.exporting(bounds)(content).adaptError { case TransferRefused(TransferRefusal.SourceChanged) => StoreMigrationRefused(StoreMigrationRefusal.TargetChanged) }
      _ <- if (held == carried) report("verify content " + held.counts) else report("verify content differs in " + carried.differing(held).mkString(",")) *> refuse(StoreMigrationRefusal.ContentDiffers)
      // Answers that differ are the target's fault only if the source still holds what was carried.
      _ <- answers.recoverWith { case StoreMigrationRefused(StoreMigrationRefusal.AnswersDiffer) =>
        unchanged.flatMap(same => refuse(if (same) StoreMigrationRefusal.AnswersDiffer else StoreMigrationRefusal.SourceChanged)) }
      // The last read of the run: the source as it is when everything else was compared.
      _ <- unchanged.flatMap(same => if (same) report("verify source unchanged") else refuse(StoreMigrationRefusal.SourceChanged))
      _ <- after(Step.Verified)
    } yield ()) *> stage("complete", proceed *> target.completeImport(pieces) *> report(s"complete pieces=$pieces")).as(Summary(carried, pieces))
  }
}
object StoreMigration {
  /** The kinds a migration carries, in the order it copies them, and what follows the last. */
  val Revisions = "revisions"
  val Writes = "writes"
  /** The pieces of the account rows; their content is counted by the account library's own kinds (`AccountRecord.Kinds`). */
  val Accounts = "accounts"
  private val Done = "done"
  private val ValueSets = Vector("type", "status", "importance", "tags")
  /** How many items are asked of both stores at once when their answers are compared. */
  private val Readers = 4

  /** A unit of the target that has ended. */
  enum Step {
    /** The import's first unit: the target is in the middle of an import that holds no piece. */
    case Begun
    /** The unit of the piece with this number. */
    case Piece(sequence: Long)
    /** No unit: the target was verified and its last unit has not been made. */
    case Verified
  }
  /** What a store holds of what a migration carries: for each kind how many records and their digest. */
  final case class Content(kinds: Vector[(String, KindDigest)]) {
    /** The content as one text: what a target is told, and compares, as the content of its source. */
    def text: String = kinds.map((kind, digest) => s"$kind=${digest.count}:${digest.hex}").mkString(";")
    /** The counts alone, for a line. */
    def counts: String = kinds.map((kind, digest) => s"$kind=${digest.count}").mkString(" ")
    def count(kind: String): Long = kinds.collectFirst { case (`kind`, digest) => digest.count }.getOrElse(0L)
    /** The kinds of which `other` holds something else. */
    def differing(other: Content): Vector[String] = kinds.collect { case (kind, digest) if !other.kinds.contains(kind -> digest) => kind }
  }
  final case class Summary(content: Content, pieces: Long)

  /** Where a migration goes on after a piece: in which kind, after which position of the source's export. */
  private final case class Resume(kind: String, after: Option[String]) {
    def text: String = Json.obj("kind" -> Json.fromString(kind), "after" -> after.fold(Json.Null)(Json.fromString)).noSpaces
  }
  private object Resume {
    /** A text this code did not write names no kind, and no run goes on from it. */
    def of(text: String): Resume = parse(text).toOption.flatMap(_.asObject).flatMap(fields =>
      fields("kind").flatMap(_.asString).map(kind => Resume(kind, fields("after").flatMap(_.asString)))).getOrElse(Resume("", None))
  }
}
