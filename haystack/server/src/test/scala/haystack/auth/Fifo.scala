package haystack.auth

import cats.effect.{Deferred, IO}
import cats.syntax.all.*
import java.io.{FileOutputStream, RandomAccessFile}
import java.nio.file.Path
import java.util.concurrent.CountDownLatch

/** A FIFO that a configuration load must refuse without opening it: opening a FIFO for reading blocks until a writer
  * opens it. `probe` runs `load` with a writer waiting at the FIFO's other end, so that a load that opens it never
  * blocks: `Left` when the writer's open returned first (the load opened the FIFO; the writer then closes, so a load that
  * reads sees the end of the file and ends), otherwise `Right` with what the load gave. The writer is released on every
  * way out: by its own close once the load opened it, else by an open of the reading end here. No real time is waited
  * for. `probe` is Blabber's test support (`blabber.support.Fifo`); `offering` adds what the writer writes once open. */
private[haystack] object Fifo {
  /** A new FIFO at `path`. */
  def make(path: Path): Path = {
    val made = new ProcessBuilder("mkfifo", path.toString).inheritIO().start().waitFor()
    if (made != 0) throw new AssertionError("mkfifo failed")
    path
  }

  def probe[A](path: Path)(load: IO[A]): IO[Either[Unit, A]] = offering(path, Array.emptyByteArray)(load)

  /** `probe` with a writer that writes `offered` (at most a pipe buffer, so the write never waits) as soon as its open
    * returns. */
  def offering[A](path: Path, offered: Array[Byte])(load: IO[A]): IO[Either[Unit, A]] = (Deferred[IO, Unit], IO(new CountDownLatch(1))).flatMapN { (opened, release) =>
    val writer = IO.blocking(new FileOutputStream(path.toFile))
      .bracket(out => IO.blocking(out.write(offered)) *> opened.complete(()) *> IO.blocking(release.await()))(out => IO.blocking(out.close()))
    writer.start.flatMap { waiting =>
      val outcome = load.start.flatMap { loading =>
        IO.race(loading.joinWithNever, opened.get).flatMap {
          case Left(value) => IO.pure(Right(value))
          case Right(_) => IO(release.countDown()) *> loading.join.as(Left(()))
        }
      }
      outcome.guarantee(opened.tryGet.flatMap {
        case Some(_) => IO(release.countDown()) *> waiting.joinWithNever
        // The writer waits in its open, or holds its end until released: an open of the reading end here never blocks.
        case None => IO.blocking(new RandomAccessFile(path.toFile, "r")).bracket(_ => IO(release.countDown()) *> waiting.joinWithNever)(r => IO.blocking(r.close()))
      })
    }
  }
}
