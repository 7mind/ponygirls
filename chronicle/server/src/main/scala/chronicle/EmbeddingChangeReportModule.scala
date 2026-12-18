package chronicle

import cats.effect.IO
import cats.syntax.all.*
import distage.ModuleDef
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import ponygirls.retrieval.Adoption
import ponygirls.runtime.CheckedIO
import ponygirls.storage.Store
import scala.concurrent.duration.*
import EmbeddingChangeCount.{Destination,Listed,Moment,Outcome,Owner,Unselected}
import EmbeddingChangeReport.{Decisions,Failure,Observations}

private[chronicle] object EmbeddingChangeReportModule extends ModuleDef {
  trait Units {
    private[chronicle] def listed(observe: Moment => Unit): Listed
    private[chronicle] def session(destination: Destination,id: UUID,observe: Moment => Unit): Outcome
  }
  final case class Callbacks(observe: Moment => Unit,print: String => Unit)

  /** A fixed archive at the unit boundary. Only a database unit emits moments carrying a connection. */
  final case class Target(earlier: String,indexing: Boolean,sessions: Map[UUID,Outcome])
  final case class Archive(destination: Destination,selected: Map[String,Target],unselected: Unselected)
  private final class Dummy(archive: Archive) extends Units {
    private val outcomes=archive.selected.valuesIterator.flatMap(_.sessions).toMap
    def listed(observe: Moment => Unit): Listed = {
      val owners=archive.selected.toList.sortBy(_._1)(using TextOrder.codePoints).map { (id,target) =>
        Owner(id,target.earlier,target.indexing,target.sessions.keys.toList.sortBy(_.toString))
      }
      Listed(archive.destination,owners,archive.unselected)
    }
    def session(destination: Destination,id: UUID,observe: Moment => Unit): Outcome = {
      require(destination==archive.destination)
      outcomes(id)
    }
  }

  /** One step of the count: a blocking section, which a stop does not interrupt, and after it a boundary at which a
    * stop that arrived meanwhile takes effect, before anything of the next step is done or printed. The boundary is
    * `IO.cede`. The runtime's loop ends a canceled fiber before its next node (cats-effect 3.7.1, `IOFiber.runLoop`:
    * `if (shouldFinalize())`), and what makes another thread's request visible to the loop is its read barrier,
    * which it makes when a fiber resumes ("insert a read barrier after every async boundary", `IOFiber.run`) and
    * otherwise only every `cancelationCheckThreshold` nodes: after a blocking section alone the request is seen in
    * practice, and after the boundary by the runtime's own rule. */
  private def step[A](work: => A): IO[A] = IO.blocking(work) <* IO.cede

  private final class DecisionSteps(units: Units,callbacks: Callbacks) extends Decisions[CheckedIO] {
    private def checked[A](work: => A): CheckedIO[Failure,A] =
      step(work).map[Either[Failure,A]](Right(_)).recover { case failed: Failure => Left(failed) }
    def listed: CheckedIO[Failure,Listed] = checked(units.listed(callbacks.observe))
    def session(destination: Destination,id: UUID): CheckedIO[Failure,Outcome] = checked {
      callbacks.observe(Moment.Before(id))
      val outcome=units.session(destination,id,callbacks.observe)
      callbacks.observe(Moment.Classed(id,outcome))
      outcome
    }
  }

  private abstract class Output(callbacks: Callbacks) extends Observations[CheckedIO] {
    def header(lines: => List[String]): CheckedIO[Nothing,Unit] = step {
      lines.foreach(callbacks.print)
      callbacks.observe(Moment.Listed)
    }.map(Right(_))
    def write(lines: => List[String]): CheckedIO[Nothing,Unit] = step(lines.foreach(callbacks.print)).map(Right(_))
  }
  private final class LiveOutput(callbacks: Callbacks) extends Output(callbacks) {
    def monotonic: CheckedIO[Nothing,FiniteDuration] = IO.monotonic.map(Right(_))
  }
  final class ManualClock {
    private val elapsed=new AtomicLong()
    def advance(by: FiniteDuration): Unit = { require(by>=Duration.Zero); elapsed.addAndGet(by.toNanos); () }
    def now: FiniteDuration = elapsed.get().nanos
  }
  private final class DummyOutput(callbacks: Callbacks,clock: ManualClock) extends Output(callbacks) {
    def monotonic: CheckedIO[Nothing,FiniteDuration] = IO(Right(clock.now))
  }

  include(EmbeddingChangeReport.logic[CheckedIO])
  make[Units].tagged(Store.Postgres).using[EmbeddingChangeCount]
  make[Units].tagged(Store.Memory).from[Dummy]
  make[Decisions[CheckedIO]].from[DecisionSteps]
  make[Observations[CheckedIO]].tagged(Store.Postgres).from[LiveOutput]
  make[Observations[CheckedIO]].tagged(Store.Memory).from[DummyOutput]
  make[ManualClock].tagged(Store.Memory)

  def run(count: EmbeddingChangeCount,profile: String,decision: Adoption,candidates: Int,callbacks: Callbacks): IO[Boolean] = IO.defer {
    val graph=this ++ new ModuleDef {
      make[EmbeddingChangeCount].fromValue(count)
      make[Callbacks].fromValue(callbacks)
    }
    ChronicleInjector().produceGet[EmbeddingChangeReport[CheckedIO]](graph,Store.activation(Store.Postgres))
      .use(_.run(profile,decision,candidates).flatMap(IO.fromEither))
  }
}
