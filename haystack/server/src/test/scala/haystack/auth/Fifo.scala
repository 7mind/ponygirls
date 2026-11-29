package haystack.auth

import cats.effect.{Deferred, IO, Outcome}
import cats.syntax.all.*
import java.io.RandomAccessFile
import java.lang.foreign.{Arena, FunctionDescriptor, Linker, MemorySegment, ValueLayout}
import java.lang.invoke.MethodHandle
import java.nio.file.{Files, Path}
import scala.concurrent.duration.*

/** A FIFO that a configuration load must refuse without opening it: opening a FIFO for reading blocks until a writer
  * opens it. `offering` holds the FIFO open for reading and writing (on Linux such an open never blocks, fifo(7)), puts
  * `offered` in it and runs `load`, so a load that opens the FIFO never blocks in its open. The kernel reports every
  * open of the FIFO through inotify (`IN_OPEN`, queued before the opener's `open` returns): its first open after the
  * hold decides at once that the load opened the FIFO. A load that ends first is decided by the opens queued before a
  * marker file's open that follows its end, so a load that opens and closes at once is not missed.
  *
  * Every way out releases both participants without a blocking call: the hold is closed (a load that reads sees the
  * end of the file), the FIFO is opened for reading and writing and closed again (a load waiting in its open returns
  * and reads the end of the file), the marker is opened (the open watcher returns). Each participant is then joined
  * within [[Bound]], a cancelable load is cancelled, and one that still has not ended is reported. [[Bound]] is never
  * waited for unless something is wrong. Linux only. */
private[haystack] object Fifo {
  /** Fires only when something is wrong: a load that neither ends nor opens the FIFO, or a participant that has not
    * ended after its release. Three times this fits within munit's 30 s timeout of the suites that use it. */
  val Bound: FiniteDuration = 8.seconds

  /** A new FIFO at `path`. */
  def make(path: Path): Path = {
    val made = new ProcessBuilder("mkfifo", path.toString).inheritIO().start().waitFor()
    if (made != 0) throw new AssertionError("mkfifo failed")
    path
  }

  /** `offering` with nothing in the FIFO. */
  def probe[A](path: Path)(load: IO[A]): IO[Either[String, A]] = offering(path, Array.emptyByteArray)(load)

  /** `Right` with what `load` gave when it ended without opening the FIFO at `path`; otherwise `Left` with a fixed
    * reason. `offered` is at most a pipe buffer, so putting it in never waits. */
  def offering[A](path: Path, offered: Array[Byte])(load: IO[A]): IO[Either[String, A]] = IO.blocking {
    val marker = Files.createTempFile(path.getParent, ".fifo-marker-", "")
    // Held before the watches are added, so its own open is not counted.
    val held = new RandomAccessFile(path.toFile, "rw")
    try { val opens = Opens.watch(path, marker); held.write(offered); (marker, held, opens) }
    catch { case e: Throwable => held.close(); Files.deleteIfExists(marker); throw e }
  }.flatMap { (marker, held, opens) =>
    def touch(file: Path): IO[Unit] = IO.blocking(new RandomAccessFile(file.toFile, "r").close())
    (Deferred[IO, Unit]).flatMap { opened =>
      opens.count(opened).start.flatMap { watcher =>
        load.start.flatMap { loading =>
          val decided: IO[Either[String, A]] = IO.race(IO.race(loading.join, opened.get), IO.sleep(Bound)).flatMap {
            case Left(Right(_)) => IO.pure(Left("it opened the FIFO"))
            case Right(_) => IO.pure(Left(s"it neither ended nor opened the FIFO within $Bound"))
            case Left(Left(outcome)) => touch(marker) *> watcher.join.timeoutTo(Bound, IO.raiseError(new AssertionError("the open watcher did not end"))).flatMap {
              case Outcome.Succeeded(count) => count.flatMap(n => if (n > 0) IO.pure(Left("it opened the FIFO")) else outcome match {
                case Outcome.Succeeded(value) => value.map(Right(_))
                case Outcome.Errored(error) => IO.raiseError(error)
                case Outcome.Canceled() => IO.pure(Left("it was cancelled"))
              })
              case Outcome.Errored(error) => IO.raiseError(error)
              case Outcome.Canceled() => IO.raiseError(new AssertionError("the open watcher was cancelled"))
            }
          }
          val release: IO[Vector[String]] =
            IO.blocking(held.close()) *> IO.blocking(new RandomAccessFile(path.toFile, "rw").close()) *> touch(marker) *> (
              // The cancellation is started, not awaited: cancelling a load blocked in an uncancelable call waits for it.
              loading.join.as(true).timeoutTo(Bound, loading.cancel.start *> loading.join.as(true).timeoutTo(Bound, IO.pure(false))),
              watcher.join.as(true).timeoutTo(Bound, IO.pure(false))).tupled.map { (loadEnded, watcherEnded) =>
                Vector("the load did not end after its release: its thread remains").filterNot(_ => loadEnded) ++
                  Vector("the open watcher did not end after its release").filterNot(_ => watcherEnded)
              }
          decided.attempt.flatMap { result =>
            release.guarantee(IO.blocking { opens.close(); Files.deleteIfExists(marker) }.void).flatMap { remaining =>
              if (remaining.nonEmpty) IO.pure(Left((result.fold(_ => Vector.empty, _.left.toOption.toVector) ++ remaining).mkString("; ")))
              else IO.fromEither(result)
            }
          }
        }
      }
    }
  }

  /** inotify `IN_OPEN` watches on a FIFO and a marker file, through the JDK's foreign-function interface. */
  private final class Opens private (fd: Int, fifo: Int, marker: Int) {
    /** Reads the queued opens until the marker's: the FIFO's opens before it. `opened` completes at the FIFO's first. */
    def count(opened: Deferred[IO, Unit]): IO[Int] = {
      def loop(counted: Int): IO[Int] = IO.blocking(Opens.read(fd)).flatMap { watches =>
        val before = counted + watches.takeWhile(_ != marker).count(_ == fifo)
        IO.whenA(before > 0)(opened.complete(()).void) *> (if (watches.contains(marker)) IO.pure(before) else loop(before))
      }
      loop(0)
    }
    def close(): Unit = if (Opens.call(Opens.Close, Int.box(fd)).asInstanceOf[Int] != 0) throw new IllegalStateException("inotify close failed")
  }
  private object Opens {
    private val InOpen = 0x20
    private val InCloexec = 0x80000
    private val EventHeader = 16
    private val linker = Linker.nativeLinker()
    private def function(name: String, descriptor: FunctionDescriptor): MethodHandle =
      linker.downcallHandle(linker.defaultLookup().find(name).orElseThrow(), descriptor)
    import ValueLayout.{ADDRESS, JAVA_INT, JAVA_LONG}
    private lazy val Init = function("inotify_init1", FunctionDescriptor.of(JAVA_INT, JAVA_INT))
    private lazy val AddWatch = function("inotify_add_watch", FunctionDescriptor.of(JAVA_INT, JAVA_INT, ADDRESS, JAVA_INT))
    private lazy val Read = function("read", FunctionDescriptor.of(JAVA_LONG, JAVA_INT, ADDRESS, JAVA_LONG))
    lazy val Close: MethodHandle = function("close", FunctionDescriptor.of(JAVA_INT, JAVA_INT))
    def call(handle: MethodHandle, arguments: AnyRef*): AnyRef = handle.invokeWithArguments(arguments*)

    def watch(fifo: Path, marker: Path): Opens = {
      val fd = call(Init, Int.box(InCloexec)).asInstanceOf[Int]
      if (fd < 0) throw new IllegalStateException("inotify_init1 failed")
      def add(path: Path): Int = {
        val arena = Arena.ofConfined()
        try call(AddWatch, Int.box(fd), arena.allocateFrom(path.toString), Int.box(InOpen)).asInstanceOf[Int] finally arena.close()
      }
      try {
        val (f, m) = (add(fifo), add(marker))
        if (f < 0 || m < 0) throw new IllegalStateException("inotify_add_watch failed")
        new Opens(fd, f, m)
      } catch { case e: Throwable => call(Close, Int.box(fd)); throw e }
    }
    /** One blocking read: the watch descriptors of the events it returns, in their order. */
    def read(fd: Int): Vector[Int] = {
      val arena = Arena.ofConfined()
      try {
        val buffer = arena.allocate(4096, 8)
        val length = call(Read, Int.box(fd), buffer, Long.box(buffer.byteSize)).asInstanceOf[Long]
        if (length <= 0) throw new IllegalStateException("inotify read failed")
        Iterator.unfold(0L)(offset => Option.when(offset < length)(
          (buffer.get(JAVA_INT, offset), offset + EventHeader + Integer.toUnsignedLong(buffer.get(JAVA_INT, offset + 12)))
        )).toVector
      } finally arena.close()
    }
  }
}
