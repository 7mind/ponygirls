package blabber.http

import blabber.application.{ChatFailure, ChatNotices, LiveReads, PersonPresence, StoreFailures}
import blabber.domain.{Caller, Fault, FaultCode}
import distage.{ModuleDef, TagKK}
import izumi.functional.bio.{Error2, F}

private[http] trait LiveAccess[F[+_, +_]] {
  import LiveAccess.*

  def current(standing: F[Unavailable, Option[Standing]]): F[Denied, Standing]
  def authorise(caller: Caller, standing: F[Unavailable, Option[Standing]]): F[Denied, Option[Visibility]]
  def audience(rooms: Set[String]): F[Nothing, Audience]
  def report(caller: Caller, previous: Option[String], shown: Option[String], remaining: Iterable[Report]): F[ChatFailure, Unit]
  def withdrawAll(reports: Iterable[Report]): F[Nothing, Unit]
}

private[http] object LiveAccess {
  sealed trait Denied
  case object SessionEnded extends Denied
  final case class Unavailable(name: String) extends Denied
  final case class Report(caller: Caller, room: String)

  /** A membership read narrows the offer, never the authorisation. */
  final case class Audience(members: Option[Map[String, Set[String]]]) {
    def includes(account: String, room: String, administrator: Boolean, known: Option[Set[String]]): Boolean =
      members.forall(_.get(room).exists(_.contains(account))) || administrator || known.exists(_.contains(room))
  }

  final case class Visibility(administrator: Boolean, heads: Map[String, Int]) {
    /** Applied to the writer's latest state, including offers that arrived during the read. */
    def reconcile(pending: Map[String, Int], known: Option[Set[String]], wasAdministrator: Boolean): (Map[String, Int], Boolean) = {
      val rejected = pending.keySet -- heads.keySet
      val changed = known.exists(rooms => rooms != heads.keySet || wasAdministrator != administrator)
      (pending -- rejected, rejected.nonEmpty || changed)
    }
  }

  /** Dispatch and hub shutdown must continue even after an unclassified failure of a store operation. */
  trait Background[F[+_, +_]] {
    def observe[A](work: F[ChatFailure, A]): F[Unavailable, A]
  }

  final class Impl[F[+_, +_]: Error2](reads: LiveReads[F], presence: PersonPresence[F], background: Background[F], notices: ChatNotices[F]) extends LiveAccess[F] {
    def current(standing: F[Unavailable, Option[Standing]]): F[Denied, Standing] = standing.fromOption(SessionEnded)

    /** The transaction checks the credential too. A change after it invalidates the whole read: the writer
      * starts its take again, not just the room lookup, even when the second check found no session. */
    def authorise(caller: Caller, standing: F[Unavailable, Option[Standing]]): F[Denied, Option[Visibility]] = for {
      before <- current(standing)
      heads <- reads.readableRooms(caller.copy(accountAdministrator = before.administrator)).leftMap {
        case fault: Fault if fault.code == FaultCode.Unauthorized => SessionEnded
        case error => Unavailable(StoreFailures.name(error))
      }
      after <- standing
    } yield Option.when(after.contains(before))(Visibility(before.administrator, heads))

    def audience(rooms: Set[String]): F[Nothing, Audience] = background.observe(reads.members(rooms)).redeem(
      error => notices.report(s"blabber live dispatch failure error=${error.name}").as(Audience(None)),
      members => F.pure(Audience(Some(members))))

    /** An exhausted writer conflict is dropped: the next ping reports again and an unwithdrawn report ages out. */
    private def written(write: F[ChatFailure, Unit]): F[ChatFailure, Unit] =
      write.catchAll(error => if (StoreFailures.refusedForWriter(error)) F.unit else F.fail(error))

    def report(caller: Caller, previous: Option[String], shown: Option[String], remaining: Iterable[Report]): F[ChatFailure, Unit] = {
      val ended = previous.filterNot(shown.contains).filterNot(old => remaining.exists(r => r.caller.accountId == caller.accountId && r.room == old))
      F.traverse_(ended)(old => written(presence.withdrawn(caller, old))) *> F.traverse_(shown)(room => written(presence.shows(caller, room)))
    }

    def withdrawAll(reports: Iterable[Report]): F[Nothing, Unit] =
      F.traverse_(reports.toVector.distinctBy(r => (r.caller.accountId, r.room))) { r =>
        background.observe(written(presence.withdrawn(r.caller, r.room))).catchAll(error => notices.report(s"blabber live failure step=withdraw error=${error.name}"))
      }
  }

  def module[F[+_, +_]: TagKK]: ModuleDef = new ModuleDef {
    make[LiveAccess[F]].from[Impl[F]]
  }
}
