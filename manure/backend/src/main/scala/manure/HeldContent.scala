package manure

import cats.effect.{Deferred,IO,Ref,Resource,Unique}
import cats.syntax.all.*
import fs2.Stream

/** The content that answers hold open, and who closes it.
  *
  * A file route opens its file before it answers (`Http`, owner decision Q355): what the open refuses is then an
  * answer, and a file that was opened is sent whole whatever becomes of its artifact meanwhile. Between the answer
  * and the end of its body the open content needs an owner that nobody can lose, since an answer is a value: a
  * server, a middleware or the request's time may drop it without running a line of its body. So the content is
  * never handed over. Each open has a fiber of this class as its owner, which holds the content inside its `use`
  * from before the open until one of four ends:
  *
  *  - '''The body ends''', however it ends: read to its end, failed, cut by its own time, or left by a reader that
  *    went away. The body tells the owner, and waits until the content is closed.
  *  - '''Nobody began to read''' within `patience` of the open. The owner closes the content: the one thing that
  *    can close what a dropped answer held.
  *  - '''The answer was not made''': the request ended while the open was in progress, or what makes the answer
  *    failed. The owner is ended at once.
  *  - '''The service ends''' ([[end]]): every owner is ended, whatever its body does, and the end waits for them.
  *
  * '''The claim.''' Whether the body began, or may not begin any more, is decided once, by the completion of one
  * `Deferred`: the body's first pull completes it `true`; the owner completes it `false` when `patience` ran out, and
  * when it ends for any other reason before the body began. Who completes it has it. A body that began keeps the
  * content until it ends, and `patience` is nothing to it any more. A body that comes after the owner gave up, and a
  * second run of a body, fails `unavailable` without a call of the content.
  *
  * What a body holds while it is sent is the open content and its owner, a fiber that waits: no unit of work, no
  * connection of a pool and no side of the [[Gate]], which [[Artifacts.openContent]] gave back when the content
  * was open.
  *
  * `patience` is the wait after which nobody is expected to begin: the request's time in the service (`Http`), and
  * an effect a case completes where the order of the two sides is the subject.
  */
private[manure] final class HeldContent(patience: IO[Unit]):
  /** The owners that have not ended, each as what ends it from outside; none once the service ended. */
  private val owners = Ref.unsafe[IO,Option[Map[Unique.Token,IO[Unit]]]](Some(Map.empty))
  /** Completed when the end of the service has closed everything. */
  private val closed = Deferred.unsafe[IO,Unit]
  /** Opens `content` and answers what `answer` makes of it: the opened value, and the body over a stream that reads
    * it ([[HeldContent.Opened]]). A refusal of the open is raised as it is, and then nothing is held. Nothing is
    * opened after the service's end: the open fails `unavailable`.
    *
    * The request that waits here may be ended while the open is in progress: the owner is ended, which closes what
    * it opened, before the cancellation completes. From the open to the answer nothing can end this call, and an
    * `answer` that throws ends the owner before its failure is raised. An answer that was made and is then dropped
    * holds its content until `patience` ran out.
    */
  def open[A,B](content: Resource[IO,A])(answer: HeldContent.Opened[A] => B): IO[B] = IO.uncancelable { poll =>
    for
      token <- IO.unique
      admitted <- Deferred[IO,Boolean]
      opened <- Deferred[IO,Either[Throwable,A]]
      claim <- Deferred[IO,Boolean]
      ended <- Deferred[IO,Unit]
      holding = content.attempt.use {
        case Left(refused) => opened.complete(Left(refused)).void
        case Right(value) =>
          // The owner's side of the claim is taken on every way out, a cancellation included, and it stands before
          // the content is told to the request: nothing can end the owner between the telling and its wait and
          // leave the claim undecided, for a body to take afterwards and read content that was closed. After it the
          // claim is decided, and the content is closed only when the body does not have it or has ended. An owner
          // that is ended before the telling has told nobody: the guarantee below answers the request `unavailable`.
          (opened.complete(Right(value)) *> IO.race(claim.get,patience)).guarantee(claim.complete(false).void) *>
            claim.get.flatMap(begun => if begun then ended.get else IO.unit)
      }
      // Whatever ends the owner, the request that waits for the open is answered, and the owner is forgotten.
      forgotten = opened.complete(Left(DomainError("unavailable"))).void *> owners.update(_.map(_ - token))
      owner <- admitted.get.flatMap(if _ then holding else IO.unit).guarantee(forgotten).start
      // What ends this open from outside: the request's own end, an answer that fails, the end of the service. An
      // owner that is ended before its first step runs nothing of itself, its guarantee neither; so whoever ends
      // it does what the guarantee does, once more or in its place: the request is answered and the owner is
      // forgotten whether the owner had begun or not. It opens nothing then, and what it had opened it closes.
      stop = owner.cancel *> forgotten
      _ <- owners.modify {
        case Some(all) => (Some(all.updated(token,stop)),true)
        case None => (None,false)
      }.flatMap(admitted.complete)
      result <- poll(opened.get).onCancel(stop)
      made <- result match
        case Left(refused) => IO.raiseError(refused)
        case Right(value) =>
          val body = (read: Stream[IO,Byte]) =>
            Stream.bracket(claim.complete(true))(mine => if mine then ended.complete(()) *> owner.join.flatMap(_.embed(IO.unit)) else IO.unit)
              .flatMap(mine => if mine then read else Stream.raiseError[IO](DomainError("unavailable")))
          IO(answer(new HeldContent.Opened(value,body))).handleErrorWith(failed => stop *> IO.raiseError(failed))
    yield made
  }
  /** How many owners have not ended: the contents that are held now, and the opens in progress. Nothing after the
    * service's end. */
  def holding: IO[Int] = owners.get.map(_.fold(0)(_.size))
  /** The end of the service: every content that is still open is closed, whether its body began or not, and this
    * waits until it is. Nothing is opened afterwards. It may be asked for more than once, and beside itself: the
    * first call closes, and every call returns when everything is closed, none before. To be run when the server
    * that sent the answers has stopped, and before the payload root closes, which refuses to close while a file of
    * it is open. */
  def end: IO[Unit] = IO.uncancelable { poll =>
    owners.getAndSet(None).flatMap {
      case Some(all) => all.values.toVector.sequence_ *> closed.complete(()).void
      case None => poll(closed.get)
    }
  }
private[manure] object HeldContent:
  /** The pin is registered synchronously inside the authorization unit, *before* commit can fail.
    * Until acquisition returns, even a lost store answer or cancellation must close the file. On
    * success the open file outlives the read gate; its resource belongs to the body owner above. */
  def pin(acquire: (OpenedPayload => Unit) => IO[(Artifact,OpenedPayload)]): Resource[IO,(Artifact,OpenedPayload)] =
    Resource.eval(IO(new java.util.concurrent.atomic.AtomicReference[OpenedPayload](null))).flatMap { acquired =>
      def cleanup: IO[Unit] = IO.blocking(Option(acquired.getAndSet(null)).foreach(_.close()))
      Resource.makeFull[IO,(Artifact,OpenedPayload)] { poll =>
        poll(acquire(acquired.set)).handleErrorWith { primary =>
          cleanup.attempt.flatMap { closed =>
            closed.left.foreach(primary.addSuppressed)
            IO.raiseError(primary)
          }
        }.onCancel(cleanup)
      }(_ => cleanup)
    }

  /** Content that is open for an answer: `value`, and the answer's body. */
  final class Opened[A] private[HeldContent] (val value: A,claimed: Stream[IO,Byte] => Stream[IO,Byte]):
    /** The body of the answer over `read`, a stream that reads `value`. Its first pull claims the content, its end
      * closes it, and it is run once: when the owner gave the content up before the first pull, and on every run
      * after the first, it fails `unavailable` and `read` is not run. */
    def body(read: Stream[IO,Byte]): Stream[IO,Byte] = claimed(read)
