package chronicle.storage.mongodb

import cats.effect.IO
import chronicle.SearchVerify
import chronicle.{DomainError, HeldFillWalk, SearchFill, SearchFillWalk}
import java.util.UUID
import scala.collection.mutable
import scala.concurrent.duration.FiniteDuration

/** Mongo-local command operations; the CLI and the active StoreProcess are not assembled here. */
private[chronicle] final class MongoSearchCommands(settings: MongoSearchReady.Settings, resolution: MongoSearchStartup.Resolved,
    open: cats.effect.Resource[IO, MongoSearchReady]) {
  /** The ordinary strict reopen of the deployment: every walk opens its own. */
  def this(settings: MongoSearchReady.Settings, resolution: MongoSearchStartup.Resolved) =
    this(settings, resolution, MongoSearchReady.reopen(settings, resolution))

  val verify: (Boolean, SearchVerify.Reporting) => IO[Boolean] = (pieces, report) =>
    open.use { ready =>
      val lane = new MongoSearchVerify(ready.storage, ready.startup.catalog, ready.confirm)
      new SearchVerify(lane, IO.sleep(SearchVerify.SecondLookPause)).run(pieces, report)
    }

  /** Independent held verdict; ordinary verification keeps its own admission, namespace and piece checks. */
  val verifyHeld: (chronicle.HeldSearchVerify.Finding => Unit) => IO[Boolean] = report =>
    open.use { ready =>
      val lane = MongoHeldReading.open(ready.storage, ready.startup.catalog, resolution)
      new MongoHeldSearchVerify(lane, IO.sleep(SearchVerify.SecondLookPause)).run(report)
    }

  /** The selected in-store `search-fill`: the ordinary search walk, then the held (earlier-space) walk, each on its own strict
    * reopen with this saved resolution, so both decide under one witnessed deployment. Each walk reports its own outcome and
    * the answer is true only if both completed with nothing left. A hard error of the ordinary walk is the answer: the held
    * walk is not run behind it. Neither walk is a verification: a true answer certifies no index.
    * Combined with file placement it refuses before the ordinary half reads or writes anything: the ordinary walk's rootless
    * reopen and the held walk's refusal of disk are not root-aware over every deciding borrow, and native placement is never
    * a fallback. Only the ordinary walk's pieces installs are paced; a held turn is bounded by `MongoSearchCommands.HeldTurn`. */
  val fill: (FiniteDuration, String => Unit) => IO[Boolean] = (pace, report) => settings.placement match {
    case _: MongoSearchReady.Placement.Disk =>
      IO.raiseError(DomainError("file-placement", "search-fill requires native MongoDB placement"))
    case MongoSearchReady.Placement.Native =>
      val ordinary = open.use { ready =>
        val lane = new MongoSearchFillWalk(ready.storage, ready.startup.catalog, resolution)
        SearchFillWalk.run(lane, SearchFill.Retries, SearchFill.RetryPause, pace, report, _ => IO.unit, _ => IO.unit, IO.sleep)
      }
      val results = mutable.TreeMap.empty[String, Int]
      def held = new MongoHeldFillCommands(settings, resolution, MongoHeldReading, open).fill(MongoSearchCommands.HeldTurn) { (id, result) =>
        val line = MongoSearchCommands.heldLine(id, result)
        val _ = results.updateWith(line.name)(count => Some(count.getOrElse(0) + 1))
        if (!MongoSearchCommands.quiet(result)) report(line.text)
      }
      for {
        first <- ordinary
        _ <- IO(report(MongoSearchCommands.ordinaryOutcome(first)))
        second <- held.guarantee(IO(report(s"search-fill-held results ${results.map((name, count) => s"$name=$count").mkString(" ")}")))
        _ <- IO(report(MongoSearchCommands.heldOutcome(second)))
        both = first && second
        _ <- IO(report(MongoSearchCommands.finalOutcome(first, second)))
      } yield both
  }
}

private[mongodb] object MongoSearchCommands {
  /** Bounds of one held pass: the widest source page, 128 restore advances in a source's turn, and as many revisits of a
    * source that moved, was busy or has more work as the ordinary walk retries a busy write. A turn that is still unfinished
    * is reported and makes the pass incomplete; the next command resumes it from the journals. */
  val HeldTurn: HeldFillWalk.Limits = HeldFillWalk.Limits(SearchFillWalk.PageSize, 128, SearchFill.Retries)

  private[mongodb] def ordinaryOutcome(complete: Boolean): String = s"search-fill-ordinary complete=$complete"
  private[mongodb] def heldOutcome(complete: Boolean): String = s"search-fill-held complete=$complete"
  private[mongodb] def finalOutcome(ordinary: Boolean, held: Boolean): String =
    s"search-fill final ordinary=$ordinary held=$held complete=${ordinary && held}"

  private[mongodb] final case class Line(name: String, text: String)

  /** Results that settle a source with nothing to say are counted, not listed. */
  private[mongodb] def quiet(result: HeldFillWalk.Result): Boolean = {
    import HeldFillWalk.Result.*
    result match {
      case OrdinaryCurrent | RestoredCurrent | NoPublication => true
      case _ => false
    }
  }

  /** One result as its type and the session; stored text is never printed. */
  private[mongodb] def heldLine(id: UUID, result: HeldFillWalk.Result): Line = {
    import HeldFillWalk.Result.*
    val (name, detail) = result match {
      case UnprovedAdmission(_, reason) => ("UnprovedAdmission", s"(reason=$reason)")
      case HeldOmission(reason) => ("HeldOmission", s"(reason=$reason)")
      case OrdinaryOmission(reason) => ("OrdinaryOmission", s"(reason=$reason)")
      case OrdinaryHold(why) => ("OrdinaryHold", s"(why=$why)")
      case UnfencedWork(_, reason) => ("UnfencedWork", s"(reason=$reason)")
      case _: Unreadable => ("Unreadable", "")
      case _: Rejected => ("Rejected", "")
      case other => (other.toString, "")
    }
    Line(name, s"search-fill-held $name$detail session=$id")
  }
}
