package haystack.auth

import cats.effect.{IO, Outcome}
import java.io.RandomAccessFile
import java.nio.file.Path
import scala.concurrent.duration.*

/** A FIFO that a configuration load must refuse without opening it.
  *
  * `probe` has no writer: a load that opens the FIFO for reading blocks in its open until a writer comes, so it cannot
  * end. A load that ends is therefore proof that it did not block on the FIFO, without observing the open. `offering`
  * holds the FIFO open for reading and writing with the offered bytes in it, so a load that opens it does not block: a
  * load that reads the digest and accepts it shows in its outcome, one that reads past it does not end. `offering` does
  * not see a load that opens the FIFO and closes it without reading; `probe` does, because there such a load blocks.
  *
  * A load that has not ended within [[Bound]] is a `Left` with a fixed reason. On every way out the load is released
  * without a blocking call: the hold is closed, then the FIFO is opened for reading and writing and closed again (on
  * Linux such an open never blocks, fifo(7)), so a load waiting in its open returns and reads the end of the file. The
  * load is then joined within [[Bound]], cancelled if that does not end it, and reported if it still remains. Nothing
  * waits for [[Bound]] unless the load is wrong. */
private[haystack] object Fifo {
  /** Fires only when the load is wrong. Three times this fits within munit's 30 s timeout of the suites that use it. */
  val Bound: FiniteDuration = 8.seconds

  /** A new FIFO at `path`. */
  def make(path: Path): Path = {
    val made = new ProcessBuilder("mkfifo", path.toString).inheritIO().start().waitFor()
    if (made != 0) throw new AssertionError("mkfifo failed")
    path
  }

  /** `Right` with what `load` gave when it ended within [[Bound]] with no writer at the FIFO `path`. */
  def probe[A](path: Path)(load: IO[A]): IO[Either[String, A]] =
    bounded(path, load, IO.unit, s"it did not end within $Bound: an open of a FIFO without a writer blocks")

  /** `Right` with what `load` gave when it ended within [[Bound]] while the FIFO `path` was held open with `offered` in
    * it (at most a pipe buffer, so putting it in never waits). */
  def offering[A](path: Path, offered: Array[Byte])(load: IO[A]): IO[Either[String, A]] =
    IO.blocking { val held = new RandomAccessFile(path.toFile, "rw"); try { held.write(offered); held } catch { case e: Throwable => held.close(); throw e } }
      .flatMap(held => bounded(path, load, IO.blocking(held.close()), s"it did not end within $Bound: while the FIFO is held, a read past what it holds waits"))

  private def bounded[A](path: Path, load: IO[A], unhold: IO[Unit], late: String): IO[Either[String, A]] = load.start.flatMap { loading =>
    val decided: IO[Either[String, A]] = IO.race(loading.join, IO.sleep(Bound)).flatMap {
      case Left(Outcome.Succeeded(value)) => value.map(Right(_))
      case Left(Outcome.Errored(error)) => IO.raiseError(error)
      case Left(Outcome.Canceled()) => IO.pure(Left("it was cancelled"))
      case Right(_) => IO.pure(Left(late))
    }
    // The cancellation is started, not awaited: cancelling a load blocked in an uncancelable call waits for it.
    val released: IO[Boolean] = unhold *> IO.blocking(new RandomAccessFile(path.toFile, "rw").close()) *>
      loading.join.as(true).timeoutTo(Bound, loading.cancel.start *> loading.join.as(true).timeoutTo(Bound, IO.pure(false)))
    decided.attempt.flatMap { result =>
      released.flatMap { ended =>
        if (ended) IO.fromEither(result)
        else IO.pure(Left((result.fold(_ => Vector.empty, _.left.toOption.toVector) :+ "the load did not end after its release: its thread remains").mkString("; ")))
      }
    }
  }
}
