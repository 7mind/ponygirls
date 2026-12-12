package haystack.storage

import cats.effect.{IO, Resource}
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
  case TargetChangedAfterRetire extends StoreMigrationRefusal("target-changed",
    "the source is retired and the target is unfinished: the completion could not use the verified target state; stop target writers and verify again with migrate-store, or go back with revert-store")
  case Interrupted extends StoreMigrationRefusal("interrupted", "interrupted: run the command again to go on")
  /** `successor`: the store the source was left for, as its retirement names it. */
  case SourceRetired(successor: String) extends StoreMigrationRefusal("source-retired",
    s"the source was retired by a migration to $successor, which is not the configured target with what the source holds: nothing was done; give the command that store, or go back with revert-store first")
  /** What going back says of a source that was left for another store than the one it was given. */
  case RetiredForAnother(successor: String) extends StoreMigrationRefusal("source-retired",
    s"the source was retired by a migration to $successor, which is not the store of this file's section clickhouse: nothing was done; give the command the file that names that store")
  case RetiredForAnotherMongo(successor: String) extends StoreMigrationRefusal("source-retired",
    s"the source was retired by a migration to $successor, which is not the store of this file's section mongodb: nothing was done; give the command the file that names that store")
  /** A target that going back left: it holds an import and takes no other, whatever became of that run. */
  case TargetRetired extends StoreMigrationRefusal("target-retired",
    "the target was left for the store it was migrated from and takes no migration: if that store is still retired, finish going back with revert-store; empty the target store before a new migration")
  /** A target whose import another build's layout holds: this binary takes no piece of it. */
  case TargetOtherBuild extends StoreMigrationRefusal("target-other-build",
    "the target holds a migration under the layout of another build of this server: this binary does not go on with it; finish the migration with the build that began it, or go back with revert-store")
  /** The same of an earlier build's unfinished import when the source is not retired: that build's run ended before
    * `retire`, and with this binary the way on is a new run on an empty target. */
  case TargetOtherBuildUnretired extends StoreMigrationRefusal("target-other-build",
    "the target holds an unfinished migration under the layout of an earlier build of this server, and the source is not retired: this binary does not go on with it; empty the target store and run the command again, or finish the migration with the build that began it")
  /** The same of a target under a later build's layout when the source is not retired: there is nothing to go back
    * from, and this binary cannot tell whether that build's import ended (a store that build completed and serves
    * holds the same row), so the line names that build and not the emptying of the target as the way on. */
  case TargetLaterBuildUnretired extends StoreMigrationRefusal("target-other-build",
    "the target is laid out by a later build of this server, and the source is not retired: this binary cannot tell whether that build's migration ended; use the build that laid the target out, and empty the target store only if that build's run is known not to have completed")
  /** What going back says of a target that a later build laid out: a build takes back only what it can read. */
  case TargetLaterBuild extends StoreMigrationRefusal("target-later-build", "the target is laid out by a later build of this server than this binary: nothing was done; go back with that build or a later one")
  case SourceNotRetired extends StoreMigrationRefusal("source-not-retired", "the source is not retired: there is nothing to go back from, and nothing was done")
  case TargetNotOfSource extends StoreMigrationRefusal("target-other-source",
    "the target holds something other than the migration this source was retired for: nothing was done; empty the target store and run the command again")
  case TargetUnreachable extends StoreMigrationRefusal("target-unreachable",
    "the target was not reached, so it cannot be retired: nothing was done; run the command again when it can be reached, or with --target-unreachable, and then empty the target before it is ever started")
}
final case class StoreMigrationRefused(refusal: StoreMigrationRefusal) extends RuntimeException(refusal.code)

/** The migration of everything primary a store holds into a store that holds nothing, over the ports alone: it reads
  * the source through [[StoreExport]] and its `items`, fills the target through [[StoreImport]] and reads it back
  * through [[StoreExport]] and its `items`. It names no backend.
  *
  * '''One run''', every step of which but the fifth only reads the source:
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
  *  5. `retire`. The run's one write to the source ([[StoreRetirement]]): it is retired for `successor`, the name of
  *     the target, with the digest of the content the run carried. From here on no server starts on the source.
  *  6. `complete`. The target's last unit of the import. A target that returned a verification fence checks it
  *     inside that unit; a mismatch leaves the target unfinished and the outcome says the source is already retired.
  * At no instant do both stores take a server: the source is retired before the target is completed, so a crash or
  * a completion refusal between those writes leaves both unservable rather than enabling two writers to diverge.
  * A verification refusal before retirement leaves the source as it was. A subsequent run verifies again before
  * attempting completion, or an operator can go back with `revert-store`.
  *
  * '''A source that is retired''' when a run begins is one that an earlier run retired. Retired for this target and
  * with the content the source holds, it is the source of a run that died between steps 5 and 6, or of a completed
  * one: the run goes on as on any source, and steps 5 and 6 find their work done or do it. Retired for another
  * store, or with other content, it is refused (`SourceRetired`, which names that store) before the target is
  * written to.
  *
  * `after` runs when a unit of the target, or the source's retirement, has ended, with which one: what stops a run
  * there for a test. `stopped` is asked before every unit: a run that is told to stop fails `Interrupted` with nothing
  * in progress.
  *
  * What it does not carry is what the ports rebuild: the retrieval index (`HaystackStorage.initializeProjection` of
  * the first server on the target). `report` gets one line for each step and piece: counts and names of kinds, never
  * a value of the store. */
final class StoreMigration(source: HaystackStorage & StoreExport & StoreRetirement, target: HaystackStorage & StoreImport & StoreExport, successor: String, activityProjectId: String,
    bounds: PieceBounds, report: String => IO[Unit], after: StoreMigration.Step => IO[Unit], stopped: IO[Boolean]) {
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

  /** A source that an earlier build retired and this binary does not export. What the run can still say truly: for
    * which store the source was left, when that is not the target; that the target is complete, when it is (the
    * completed cut-over); and otherwise, the run of the earlier build having ended before its last unit, what this
    * binary can do, which is to go back. */
  private def retiredEarlier[A]: IO[A] = source.standing.flatMap { standing =>
    standing.retirement.filter(_.successor != successor).fold(stage("target", target.importState).flatMap {
      case ImportState.Complete(_) => stage("target", refuse[A](StoreMigrationRefusal.TargetComplete))
      case _ => IO.raiseError[A](TransferRefused(TransferRefusal.SourceRetiredEarlier))
    })(held => refuse[A](StoreMigrationRefusal.SourceRetired(held.successor)))
  }

  def run: IO[Summary] = proceed *> stage("source", source.exporting(bounds) { view =>
    for {
      _ <- IO.raiseWhen(view.activityProject != activityProjectId)(StoreMigrationRefused(StoreMigrationRefusal.OtherProject))
      // A source that was left for another store is refused before the target is asked anything.
      _ <- view.retirement.filter(_.successor != successor).fold(IO.unit)(held => refuse(StoreMigrationRefusal.SourceRetired(held.successor)))
      // A target that takes no import is refused before the source is read through.
      state <- stage("target", target.importState.flatTap {
        case ImportState.Complete(_) => refuse(StoreMigrationRefusal.TargetComplete)
        case ImportState.Occupied => refuse(StoreMigrationRefusal.TargetOccupied)
        case ImportState.Retired(_) => refuse(StoreMigrationRefusal.TargetRetired)
        // An import under another build's layout is gone on with by that build alone: refused before a piece is read.
        // Emptying the target is named only where nothing else holds it: an earlier build's unfinished import of a
        // source that is not retired. A later build's layout may be a completed store that build serves.
        case ImportState.OtherBuild(_, false) if view.retirement.isEmpty => refuse(StoreMigrationRefusal.TargetOtherBuildUnretired)
        case ImportState.OtherBuild(_, true) if view.retirement.isEmpty => refuse(StoreMigrationRefusal.TargetLaterBuildUnretired)
        case ImportState.OtherBuild(_, _) => refuse(StoreMigrationRefusal.TargetOtherBuild)
        case _ => IO.unit
      })
      carried <- content(view)
      _ <- report("source " + carried.counts)
      // Nor does a run go on from a source that was left for this store with other content than it holds now.
      _ <- view.retirement.filter(_ != Retirement.of(successor, carried.text)).fold(IO.unit)(held => refuse(StoreMigrationRefusal.SourceRetired(held.successor)))
      from = ImportSource(view.origin, carried.text)
      progress <- stage("target", state match {
        case ImportState.Unfinished(held, progress) if held == from => report(s"target resumed after piece=${progress.sequence}").as(progress)
        case ImportState.Unfinished(_, _) => refuse(StoreMigrationRefusal.TargetOtherSource)
        // The store itself refuses the first unit if it is no longer empty.
        case _ => target.beginImport(activityProjectId, from, Resume(Revisions, None).text) *> report("target begun") *> after(Step.Begun).as(ImportProgress(0L, Resume(Revisions, None).text))
      })
      pieces <- stage("copy", copyFrom(view, progress))
    } yield (carried, view.origin, pieces)
  }.recoverWith { case TransferRefused(TransferRefusal.SourceRetiredEarlier) => retiredEarlier }).flatMap { (carried, origin, pieces) =>
    // What the source holds now, outside the export the copy read: anything written since is seen here.
    val unchanged = source.exporting(bounds)(view => content(view).map(_ -> view.origin)).map(_ == (carried, origin))
    def targetRead[A](work: IO[A]): IO[A] = work.adaptError {
      case TransferRefused(TransferRefusal.SourceChanged) => StoreMigrationRefused(StoreMigrationRefusal.TargetChanged)
    }
    stage("verify", target.exporting(bounds) { view =>
      val sameHead = targetRead(view.requireUnchanged)
      for {
        held <- targetRead(content(view))
        _ <- if (held == carried) report("verify content " + held.counts) else report("verify content differs in " + carried.differing(held).mkString(",")) *> refuse(StoreMigrationRefusal.ContentDiffers)
        _ <- sameHead
        // Don't attribute mixed-state answers to corrupt data. If the target is steady, a difference is the
        // target's fault only if the source still holds what was carried.
        _ <- answers.attempt.flatMap(result => sameHead *> IO.fromEither(result)).recoverWith {
          case StoreMigrationRefused(StoreMigrationRefusal.AnswersDiffer) =>
            unchanged.flatMap(same => refuse(if (same) StoreMigrationRefusal.AnswersDiffer else StoreMigrationRefusal.SourceChanged))
        }
        _ <- unchanged.flatMap(same => if (same) report("verify source unchanged") else refuse(StoreMigrationRefusal.SourceChanged))
        _ <- after(Step.Verified)
        _ <- sameHead
      } yield view.completionFence
    }).flatMap { fence =>
      val complete = target.completeVerifiedImport(pieces, fence).adaptError {
        case TransferRefused(TransferRefusal.SourceChanged) => StoreMigrationRefused(StoreMigrationRefusal.TargetChangedAfterRetire)
      }
      stage("retire", proceed *> source.retire(Retirement.of(successor, carried.text)) *> report("retire source") *> after(Step.Retired)) *>
        stage("complete", proceed *> complete *> report(s"complete pieces=$pieces")).as(Summary(carried, pieces))
    }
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
    /** No unit: the target was verified; the source is not retired yet and the target's last unit has not been made. */
    case Verified
    /** The source's retirement: no server starts on the source, and the target's last unit has not been made. */
    case Retired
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

/** Going back from a migration: the source of a completed, or nearly completed, migration is taken back, and the
  * target is left for it. It carries nothing: what the target was given since the migration stays there, and the
  * source starts again with what it held when it was retired.
  *
  * '''One run''', in this order, so that at no instant both stores take a server:
  *  1. `source`. The source says for what it was retired ([[StoreRetirement.standing]], which also takes a store
  *     that an earlier build laid out and retired): not retired, there is nothing to go back from
  *     (`SourceNotRetired`); retired for another store than `successor`, the configured target, the run is refused
  *     (`RetiredForAnother`, which names that store).
  *  2. `target`. The target is asked in which state it is, and one unit leaves it for the source
  *     (`StoreImport.retireImport`): from here on no server starts on either store. A target that holds the source's
  *     import, ended or not, is left; one that was left for this source already, by a run that died after this step,
  *     is found so; one that holds nothing has nothing to leave. Any other target is refused (`TargetNotOfSource`):
  *     it is not the store the source was retired for. A build takes back only what it can read: a source that a
  *     later build retired is refused in step 1, as far as the source tells (`StoreRetirement.standing`), and a
  *     target that a later build laid out here (`TargetLaterBuild`), before it is marked. `target` is opened here, when the source is known to be
  *     retired for it. Without a target (`None`: its server was not reached, and the run was told to go on without
  *     it) nothing is asked and nothing is left: the run says that the target is not retired.
  *  3. `restore`. The source's retirement is removed ([[StoreRetirement.restore]]): a server starts on it again.
  * A run that dies between steps 2 and 3 leaves both stores refused; the next run finds the target left and
  * completes. `report` gets one line for each step; `after` runs when a step has ended, with which one. */
final class StoreReturn(source: StoreRetirement, target: Resource[IO, Option[StoreImport]], successor: String, report: String => IO[Unit], after: StoreReturn.Step => IO[Unit],
    wrongTarget: String => StoreMigrationRefusal) {
  def this(source: StoreRetirement, target: Resource[IO, Option[StoreImport]], successor: String, report: String => IO[Unit], after: StoreReturn.Step => IO[Unit]) =
    this(source, target, successor, report, after, StoreMigrationRefusal.RetiredForAnother.apply)
  private def refuse[A](refusal: StoreMigrationRefusal): IO[A] = IO.raiseError(StoreMigrationRefused(refusal))

  def run: IO[Unit] = for {
    found <- stage("source", source.standing.flatMap {
      case StoreStanding(_, None) => refuse[(String, Retirement)](StoreMigrationRefusal.SourceNotRetired)
      case StoreStanding(_, Some(held)) if held.successor != successor => refuse[(String, Retirement)](wrongTarget(held.successor))
      case StoreStanding(origin, Some(held)) => report("source retired").as(origin -> held)
    })
    (origin, retirement) = found
    // The import of this source that the source was retired for: its origin, and the content that was carried.
    mine = (from: ImportSource) => from.origin == origin && Retirement.of(successor, from.content) == retirement
    _ <- stage("target", target.use(_.fold(report(StoreReturn.NotRetired))(store => store.importState.flatMap {
      case ImportState.Retired(from) if mine(from) => report("target retired already")
      case ImportState.Complete(from) if mine(from) => store.retireImport(from) *> report("target retired")
      case ImportState.Unfinished(from, _) if mine(from) => store.retireImport(from) *> report("target retired")
      // An earlier build's unfinished import is left as this build's own; a later build's layout is not touched.
      case ImportState.OtherBuild(from, false) if mine(from) => store.retireImport(from) *> report("target retired")
      case ImportState.OtherBuild(_, true) => refuse[Unit](StoreMigrationRefusal.TargetLaterBuild)
      case ImportState.Empty => report("target empty")
      case _ => refuse[Unit](StoreMigrationRefusal.TargetNotOfSource)
    })))
    _ <- after(StoreReturn.Step.TargetRetired)
    _ <- stage("restore", source.restore(retirement) *> report(StoreReturn.Restored))
  } yield ()
}
object StoreReturn {
  /** What a run says of a target it was told to go on without. */
  val NotRetired = "target not retired: empty it before it is ever started"
  /** What a completed run says: what going back costs, and what the target needs. */
  val Restored = "source restored: it starts again as it was when it was migrated, nothing written to the target since is carried back, and the target is to be emptied before a new migration"
  enum Step {
    /** The target was left for the source, or found so, or there was nothing to leave: the source is still retired. */
    case TargetRetired
  }
}
