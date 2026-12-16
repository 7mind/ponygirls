package chronicle.posix

import manure.storage.PosixNative
import scala.util.control.NonFatal

/** One Linux descriptor the bridge returned, owned from the moment its open returned: the number never leaves this
  * class except into a call made while it is held. Use and close are serialized on this object; close marks the number
  * consumed BEFORE the single native close (so a failing close, EINTR included, is never repeated), and every later use
  * fails with [[PosixClosed]] instead of acting on a number the kernel may have given to another open. A second close
  * does nothing. */
private[posix] final class PosixDescriptor private (bridge: PosixNative, number: Int) {
  private var consumed = false

  /** Runs `body` with the number while no close can run. */
  def use[A](body: Int => A): A = synchronized {
    if (consumed) throw new PosixClosed()
    body(number)
  }

  /** Runs `body` with the number, then closes the number before the result is returned; neither can be interleaved with
    * another use or close. If `body` fails, the number is closed and the failure is thrown with a close failure
    * suppressed. If the close fails after `body` succeeded, the result is closed (its failure suppressed) and the close
    * failure is thrown: no result outlives a number that was not closed. */
  def consume[A <: AutoCloseable](body: Int => A): A = synchronized {
    if (consumed) throw new PosixClosed()
    val result = try body(number) catch { case e: Throwable => closeAfter(e); throw e }
    try close() catch { case e: Throwable => PosixDescriptor.closeAfter(result, e); throw e }
    result
  }

  def close(): Unit = synchronized {
    if (!consumed) {
      consumed = true
      bridge.close(number)
    }
  }

  /** Closes this descriptor on the failure path of `primary`: a close failure is added to it as suppressed. */
  def closeAfter(primary: Throwable): Unit =
    try close() catch { case NonFatal(e) if e ne primary => primary.addSuppressed(e) }

  /** The number, for a test's observation of descriptor reuse only (never given to a consumer). */
  private[posix] def observedNumber: Int = number
}

private[posix] object PosixDescriptor {
  /** Calls `open`, owns the number it returns before anything else is allocated, and hands it to `wrap`; if building the
    * owner or `wrap` fails, the number is closed exactly once and the first failure is thrown. A failing `open` returned
    * no number: nothing is owned. */
  def adopt[A](bridge: PosixNative)(open: => Int)(wrap: PosixDescriptor => A): A = {
    val number = open
    val owned = try {
      if (number < 0) throw new IllegalStateException("the bridge returned no descriptor without failing")
      new PosixDescriptor(bridge, number)
    } catch {
      case e: Throwable =>
        if (number >= 0) try bridge.close(number) catch { case NonFatal(c) if c ne e => e.addSuppressed(c) }
        throw e
    }
    try wrap(owned) catch { case e: Throwable => owned.closeAfter(e); throw e }
  }

  def closeAfter(resource: AutoCloseable, primary: Throwable): Unit =
    try resource.close() catch { case NonFatal(e) if e ne primary => primary.addSuppressed(e) }
}
