package chronicle.storage.mongodb

import cats.effect.{IO, Resource}
import cats.syntax.all.*
import chronicle.{NativeStoreSettings, PiecesCollection, StorageFailure, StorageFailureClass}
import chronicle.PiecesCollection.Namespace
import chronicle.plugins.StoreLaunch
import java.time.{Clock, Duration, Instant}
import logstage.IzLogger
import ponygirls.mongodb.{MongoEndpoint, MongoFailure}
import ponygirls.retrieval.{CollectionBacklog, ManifestCollection}
import ponygirls.runtime.StartFailure

/** The typed account and the strict one-shot of the index collection that [[MongoPiecesUpkeep]] already runs on the
  * serving process's maintenance turn. There is no second lane: the scheduled turn and the one-shot call the same retained
  * upkeep (`MongoStorage.upkeep`, the sweep and then `MongoSearchUnits.piecesCollection`), so queue order, writer turns
  * between steps, exact replay of a lost acknowledgement and the sweep-then-collect failure order are the existing ones.
  * What this adds is a typed [[Outcome]] of a pass, and [[command]], which runs ONE bounded pass of that lane under an
  * [[Offline]] provider that proves the stopped store.
  *
  * '''Authority is an input.''' Nothing here proves that a service, a writable standby, a transfer or another offline
  * writer is absent: that is the provider's proof, held for the whole reopen, pass and report, and no provider ships. The
  * control refuses typed, before any database contact, without one.
  *
  * The report is logical backlog and ages of the two queues at one majority snapshot after the pass, never
  * reclaimable filesystem bytes or an erasure deadline. */
private[chronicle] object MongoCollectionControl {
  val CommandName = "collect-store"

  /** The server's number for a refused privilege (`Unauthorized`); the only evidence of a missing privilege. */
  private val Unauthorized = 13
  /** What one unit of the collection needs of the principal: it reads, writes and removes index documents. The runtime
    * keeps no driver text, so which one of these the server refused is not established. */
  val RequiredActions: List[String] = List("find", "insert", "update", "remove")
  private val Remedy = "grant the service principal exactly the required actions on the Manifest index collection and the store head; no wider role"

  /** What a pass found. `Busy` and `Behind` are work left; `Idle` is nothing left at the final probe of both queues, also
    * when the pass itself collected nothing (see [[Lane.advanced]]); `Failed` and `Unknown` are never "collected". */
  enum State(val code: String) {
    case Idle extends State("idle")
    case Behind extends State("behind")
    case Busy extends State("busy")
    case Failed extends State("failed")
    case Unknown extends State("unknown")
  }
  /** How one queue's turn ended, as the neutral pacing loop ends it. */
  enum End(val label: String) {
    case Idle extends End("idle")
    case Behind extends End("behind")
    case Busy extends End("busy")
    case Failed extends End("failed")
  }
  enum Cause(val code: String) {
    /** The server answered `Unauthorized` to a statement of a unit that had not been sent for commit. */
    case MissingPrivilege extends Cause("missing-privilege")
    /** The commit may or may not have happened and the readback did not settle it. Not a denial. */
    case OutcomeUnknown extends Cause("outcome-unknown")
    /** Any other failure: no privilege is guessed from it. */
    case Fault extends Cause("fault")
  }

  /** A failure as fixed tokens: the unit it ended, its cause, Chronicle's class and the store's fixed code, and the server's
    * error number. No driver text, document or credential is kept. */
  final case class Diagnostic(unit: String, cause: Cause, failure: Option[StorageFailureClass], code: Option[String], server: Option[Int]) {
    def remedy: Option[String] = Option.when(cause == Cause.MissingPrivilege)(Remedy)
  }
  object Diagnostic {
    def of(unit: String, error: Throwable): Diagnostic = {
      val failure = StorageFailure.classOf(error)
      val store = Iterator.iterate(error)(_.getCause).takeWhile(_ != null).take(8).collectFirst { case found: MongoFailure => found }
      val server = store.flatMap(_.server)
      val denied = store.exists(found => found.kind == MongoFailure.Kind.Fault && found.server.contains(Unauthorized))
      val cause =
        if (failure.contains(StorageFailureClass.OutcomeUnknown)) Cause.OutcomeUnknown
        else if (denied) Cause.MissingPrivilege
        else Cause.Fault
      Diagnostic(unit, cause, failure, StorageFailure.state(error), server)
    }
  }

  /** The logical queue at the pass's snapshot. Empty is `Queued(0, None, None)`, never missing; unknown is a [[Diagnostic]]. */
  final case class Queued(items: Long, oldest: Option[Instant], oldestPurge: Option[Instant]) {
    /** Ages at `at`, never negative. `None` is no such work, not a zero age. */
    def oldestAge(at: Instant): Option[Duration] = oldest.map(Queued.age(_, at))
    def oldestPurgeAge(at: Instant): Option[Duration] = oldestPurge.map(Queued.age(_, at))
  }
  object Queued {
    private def age(origin: Instant, at: Instant): Duration = { val found = Duration.between(origin, at); if (found.isNegative) Duration.ZERO else found }
    def of(backlog: CollectionBacklog): Queued = Queued(backlog.items, backlog.oldest, backlog.oldestPurge)
  }

  /** One queue's turn. `steps` counts committed calls including a final idle probe; `advanced` counts the calls that
    * collected (so `advanced == 0` with `end == Idle` is a legitimately idle pass), `reclaimedParts` the origin payloads
    * erased. `queued` is the backlog read after the turn, or why it could not be read. */
  final case class Lane(namespace: Namespace, steps: Int, advanced: Int, reclaimedParts: Int, end: End, failure: Option[Diagnostic],
      queued: Either[Diagnostic, Queued])

  enum Collection {
    /** The collection lane was held by another turn: nothing was done and nothing is known. */
    case Skipped
    case Turn(at: Instant, pieces: Lane, heads: Lane)
  }

  enum Outcome {
    /** The upkeep step was held by an overlapping turn: nothing was done and nothing is known. */
    case Overlapped
    case Ran(sweep: Option[Diagnostic], collection: Collection)

    def diagnostics: List[Diagnostic] = this match {
      case Overlapped => Nil
      case Ran(sweep, Collection.Turn(_, pieces, heads)) =>
        sweep.toList ++ List(pieces, heads).flatMap(lane => lane.failure.toList ++ lane.queued.left.toOption)
      case Ran(sweep, Collection.Skipped) => sweep.toList
    }

    def state: State = this match {
      case Overlapped => State.Busy
      case Ran(_, collection) =>
        val found = diagnostics
        val lanes = collection match {
          case Collection.Turn(_, pieces, heads) => List(pieces, heads)
          case Collection.Skipped => Nil
        }
        if (found.exists(_.cause != Cause.OutcomeUnknown)) State.Failed
        else if (found.nonEmpty) State.Unknown
        else if (collection == Collection.Skipped || lanes.exists(_.end == End.Busy)) State.Busy
        else if (lanes.exists(l => l.end == End.Behind || l.queued.exists(_.items > 0L))) State.Behind
        else State.Idle
    }

    /** The diagnostic a refusal names: a missing privilege first, then another failure, then an unknown outcome. */
    def decisive: Option[Diagnostic] = {
      val found = diagnostics
      found.find(_.cause == Cause.MissingPrivilege).orElse(found.find(_.cause == Cause.Fault)).orElse(found.headOption)
    }

    /** One line of fixed tokens: no stored payload, path, URL, credential or driver text. */
    def line: String = this match {
      case Overlapped => s"Chronicle index collection state=${state.code} pass=overlapped"
      case ran @ Ran(sweep, collection) =>
        def failed(found: Option[Diagnostic]): String = found.fold("none")(d => s"${d.cause.code}@${d.unit}")
        val lanes = collection match {
          case Collection.Skipped => "collection=held-by-another-turn"
          case Collection.Turn(at, pieces, heads) =>
            def age(found: Option[Duration]): String = found.fold("none")(_.getSeconds.toString)
            def lane(l: Lane): String = {
              val queued = l.queued.fold(_ => "items=unknown", q => s"items=${q.items} oldest-age-s=${age(q.oldestAge(at))} oldest-purge-age-s=${age(q.oldestPurgeAge(at))}")
              s"${l.namespace.label}[steps=${l.steps} advanced=${l.advanced} reclaimed-parts=${l.reclaimedParts} end=${l.end.label} $queued failure=${failed(l.failure)}]"
            }
            s"${lane(pieces)} ${lane(heads)}"
        }
        val privilege = ran.decisive.filter(_.cause == Cause.MissingPrivilege).fold("") { d =>
          s" missing-privilege unit=${d.unit} server=${d.server.fold("none")(_.toString)} required-actions=${RequiredActions.mkString(",")} remedy=\"$Remedy\""
        }
        s"Chronicle index collection state=${state.code} sweep=${failed(sweep)} $lanes$privilege"
    }
  }

  /** Records what the neutral pacing loop did, from the very calls it makes, so that the typed account cannot differ from
    * the loop that ran. One recorder is one turn. */
  private[mongodb] final class Recorder(budget: Int, clock: Clock) {
    private final class Tally { var steps = 0; var advanced = 0; var reclaimed = 0; var end = End.Failed; var failure = Option.empty[Diagnostic]
      var queued: Either[Diagnostic, Queued] = Left(Diagnostic("collectionBacklog", Cause.Fault, None, None, None)) }
    private val tallies = Namespace.values.map(_ -> new Tally).toMap

    def step(namespace: Namespace, result: Either[Throwable, ManifestCollection]): Unit = synchronized {
      val tally = tallies(namespace)
      result match {
        case Right(done) if !done.progressed => tally.steps += 1; tally.end = End.Idle
        case Right(done) =>
          tally.steps += 1; tally.advanced += 1; tally.reclaimed += done.reclaimedParts
          if (tally.steps == budget) tally.end = End.Behind
        case Left(error) if StorageFailure.classOf(error).contains(StorageFailureClass.ConflictWithWriter) => tally.end = End.Busy
        case Left(error) => tally.end = End.Failed; tally.failure = Some(Diagnostic.of(MongoPiecesCollection.stepName(namespace), error))
      }
    }
    def backlog(namespace: Namespace, result: Either[Throwable, CollectionBacklog]): Unit = synchronized {
      tallies(namespace).queued = result.fold(error => Left(Diagnostic.of("collectionBacklog", error)), found => Right(Queued.of(found)))
    }
    def turn: Collection = synchronized {
      def lane(namespace: Namespace): Lane = {
        val t = tallies(namespace)
        Lane(namespace, t.steps, t.advanced, t.reclaimed, t.end, t.failure, t.queued)
      }
      Collection.Turn(clock.instant(), lane(Namespace.Pieces), lane(Namespace.Heads))
    }
  }

  /** A pass or a command that a privilege or another failure ended: the typed diagnostic, with the ordinary first failure of
    * the pass as its cause. */
  final case class Failure(diagnostic: Diagnostic, because: Option[Throwable] = None) extends RuntimeException(Failure.message(diagnostic), because.orNull)
  object Failure {
    private def message(d: Diagnostic): String = d.cause match {
      case Cause.MissingPrivilege => s"missing privilege at ${d.unit}: ${Remedy}"
      case Cause.OutcomeUnknown => s"outcome unknown at ${d.unit}"
      case Cause.Fault => s"collection failed at ${d.unit}"
    }
  }

  enum Reason(val code: String, val text: String) {
    case Arguments extends Reason("invalid", "collect-store takes no arguments")
    case WrongStore extends Reason("config", "collect-store requires MongoDB")
    case Unavailable extends Reason("collection-unavailable", "no stopped-store authority provider is installed")
    case Busy extends Reason("collection-busy", "the archive is held by a service, a standby, a transfer or another offline writer")
    case Target extends Reason("collection-target", "the authority does not cover the target that would be collected")
    case AuthorityUnavailable extends Reason("collection-authority-unavailable", "the stopped-store authority could not be taken")
    case AuthorityLost extends Reason("collection-guard-lost", "the stopped-store authority was not held for the whole pass")
  }
  final case class Refused(reason: Reason, because: Option[Throwable] = None) extends RuntimeException(reason.text, because.orNull)

  /** What a pass is collected on: the validated store location and the placement of the bytes. */
  final case class Target(endpoint: MongoEndpoint.Identity, placement: MongoSearchReady.Placement)
  object Target {
    def of(settings: MongoSearchReady.Settings): Target = Target(settings.endpoint.identity, settings.placement)
  }

  /** A held proof that no other writer of the target runs. */
  trait Stopped {
    /** The target this authority covers. */
    def target: Target
    /** Fails when the authority is no longer held. */
    def proof: IO[Unit]
  }
  /** A provider of exclusive stopped-store authority over exactly `target` (and its confirmed placement), held until the
    * resource is released, which the control does only after the strict reopen has closed and the report has been made.
    * It must exclude an active service, a writable standby, a transfer and another offline writer, and must refuse with
    * [[Refused]]`(Reason.Busy)` where it cannot. A flag, a port or process probe, a root path or an operator's promise is
    * not such a provider. */
  trait Offline {
    def exclusive(target: Target): Resource[IO, Stopped]
  }

  /** Store and arguments before any I/O. */
  def admit(selected: Option[NativeStoreSettings], operation: StoreLaunch.Command, installed: Option[Offline]): IO[Offline] = IO.defer {
    if (operation.name != CommandName || operation.arguments.nonEmpty) IO.raiseError(Refused(Reason.Arguments))
    else selected match {
      case Some(_: NativeStoreSettings.Mongo) => IO.fromOption(installed)(Refused(Reason.Unavailable))
      case _ => IO.raiseError(Refused(Reason.WrongStore))
    }
  }

  /** The pass and whether the authority still held when it ended. */
  final case class Passed(outcome: Outcome, held: Boolean)

  /** Authority first, then the strict reopen inside it, one bounded pass of the retained upkeep, the proof again, and only
    * then the release of the reopen and of the authority. A lost proof before the pass refuses with nothing collected. */
  private[mongodb] def once(target: Target, offline: Offline, open: Resource[IO, MongoSearchReady], steps: Int,
      logger: IzLogger, clock: Clock): IO[Passed] = reported(target, offline, open, steps, logger, clock)(IO.pure)

  /** [[once]] with the operator's report made INSIDE the bracket: `report` receives the pass and runs while the reopened
    * handle and the authority are both still held, and what it raises or its cancellation releases them in the same order
    * (the reopen, then the authority). Nothing is reported where the authority could not be taken, did not cover the target,
    * the reopen failed or the proof was already lost before the pass: those raise and no pass ran. */
  private[mongodb] def reported[A](target: Target, offline: Offline, open: Resource[IO, MongoSearchReady], steps: Int,
      logger: IzLogger, clock: Clock)(report: Passed => IO[A]): IO[A] =
    IO.defer(offline.exclusive(target).adaptError {
      case refused: Refused => refused
      case other if scala.util.control.NonFatal(other) => Refused(Reason.AuthorityUnavailable, Some(other))
    }.use { authority =>
      def held: IO[Boolean] = authority.proof.attempt.map(_.isRight)
      def lost: IO[Nothing] = IO.raiseError(Refused(Reason.AuthorityLost))
      IO.raiseUnless(authority.target == target)(Refused(Reason.Target)) *> open.use { ready =>
        held.flatMap {
          case false => lost
          case true => IO.defer(ready.storage.upkeep.fold(IO.raiseError[Outcome](new NotBuilt("collection", None)))(_.pass(steps, logger, clock)))
            .flatMap(outcome => held.map(Passed(outcome, _))).flatMap(report)
        }
      }
    })

  /** What the operator's command answers and tells for a pass: `true` only for an idle pass, which is also told as idle where
    * it collected nothing; `false` where work is left (behind or busy); a typed failure for a pass that failed or whose outcome
    * is unknown; and a lost authority is never success. */
  private[mongodb] def conclude(passed: Passed, told: String => Unit): IO[Boolean] = IO(told(passed.outcome.line + s" authority=${if (passed.held) "held" else "lost"}")) *> {
    if (!passed.held) IO.raiseError(Refused(Reason.AuthorityLost))
    else passed.outcome.state match {
      case State.Idle => IO.pure(true)
      case State.Behind | State.Busy => IO.pure(false)
      case State.Failed | State.Unknown =>
        val found = passed.outcome.decisive.get
        IO.raiseError(Failure(found))
    }
  }

  /** The strict action of `StoreLaunch.Open.strict`; admission of the same command is [[admit]]. The caller supplies the
    * settings and the saved resolution that its launch holds and the installed provider.
    * Call order: admit (before readiness or identity) → `exclusive` → strict reopen → proof → pass → proof → report and
    * verdict → release the reopen → release the authority. The operator receives the result while both are held. */
  def command(settings: MongoSearchReady.Settings, resolved: MongoSearchStartup.Resolved, operation: StoreLaunch.Command,
      installed: Option[Offline], told: String => Unit): Resource[IO, IO[Boolean]] =
    commandOver(settings, MongoSearchReady.reopen(settings, resolved), operation, installed, told)

  /** [[command]] over the given strict reopen. */
  private[mongodb] def commandOver(settings: MongoSearchReady.Settings, open: Resource[IO, MongoSearchReady],
      operation: StoreLaunch.Command, installed: Option[Offline], told: String => Unit): Resource[IO, IO[Boolean]] =
    Resource.eval(admit(settings.config.nativeStore, operation, installed)).map { offline =>
      IO.defer(reported(Target.of(settings), offline, open, PiecesCollection.stepsPerNamespace, IzLogger(), Clock.systemUTC())(conclude(_, told)))
    }

  val known: StartFailure.Known = {
    case Refused(reason, _) => reason.code -> reason.text
    case Failure(found, _) => found.cause match {
      case Cause.MissingPrivilege => "collection-not-permitted" -> s"missing privilege at ${found.unit}; ${Remedy}"
      case Cause.OutcomeUnknown => "collection-outcome-unknown" -> s"the outcome of ${found.unit} is unknown"
      case Cause.Fault => "collection-failed" -> s"collection failed at ${found.unit}"
    }
  }
}
