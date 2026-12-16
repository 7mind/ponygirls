package chronicle.posix

import manure.storage.PosixNative
import scala.util.control.NonFatal

/** One Linux descriptor the bridge returned, owned from the moment its open returned: the number never leaves this
  * class except into a call made during a use. Uses run concurrently and never wait for each other; only the close
  * (and the consumption of a pin) is serialized against them:
  *
  *  - `use` is admitted only while the descriptor is open and is counted until it returns;
  *  - `close` stops admitting uses at once, waits until the uses of other threads have returned, marks the number
  *    consumed and makes the single native close (a failing close, EINTR included, is never repeated). A close made
  *    inside a use of the same thread (a caller's function lent a channel) cannot wait for itself: the number is then
  *    closed when the last use returns. A second close does nothing;
  *  - after the close every use fails with [[PosixClosed]] instead of acting on a number the kernel may have given to
  *    another open.
  *
  * The uses in flight are kept under this object's monitor and nowhere else: each holds a slot of `holders` with its
  * thread (a nested use of one thread holds a slot of its own), and `users` counts the taken slots. A use takes its slot
  * and is counted in one step, and gives both back in one step as the first thing after `body`; the only allocation,
  * the growth of `holders`, comes before anything changes. So no failure of this bookkeeping leaves a use counted (which
  * would keep every later close waiting), and nothing of a use stays with its thread once it returned. */
private[posix] final class PosixDescriptor private (bridge: PosixNative, number: Int) {
  private var open = true
  private var deferred = false
  private var holders = new Array[Thread](1)
  private var users = 0

  /** Runs `body` with the number; no close acts on it until `body` returns. */
  def use[A](body: Int => A): A = {
    val thread = Thread.currentThread()
    var primary: Throwable = null
    val slot = synchronized {
      if (!open) throw new PosixClosed()
      if (users == holders.length) holders = java.util.Arrays.copyOf(holders, users * 2)
      var free = 0
      while (holders(free) ne null) free += 1
      holders(free) = thread
      users += 1
      free
    }
    try body(number)
    catch { case e: Throwable => primary = e; throw e }
    finally {
      val closeNow = synchronized {
        holders(slot) = null
        users -= 1
        val last = users == 0 && deferred
        if (last) deferred = false
        if (users == 0) notifyAll()
        last
      }
      if (closeNow) {
        if (primary == null) bridge.close(number)
        else try bridge.close(number) catch { case NonFatal(e) if e ne primary => primary.addSuppressed(e) }
      }
    }
  }

  /** Stops admitting uses, waits for the uses of other threads, runs `body` with the number alone, then closes the
    * number before the result is returned. If `body` fails, the number is closed and the failure is thrown with a close
    * failure suppressed. If the close fails after `body` succeeded, the result is closed (its failure suppressed) and the
    * close failure is thrown: no result outlives a number that was not closed. */
  def consume[A <: AutoCloseable](body: Int => A): A = {
    synchronized {
      if (!open) throw new PosixClosed()
      if (holders.contains(Thread.currentThread())) throw new IllegalStateException("a descriptor is consumed inside its own use")
      open = false
      awaitIdle()
    }
    val result = try body(number) catch {
      case e: Throwable =>
        try bridge.close(number) catch { case NonFatal(c) if c ne e => e.addSuppressed(c) }
        throw e
    }
    try bridge.close(number) catch { case e: Throwable => PosixDescriptor.closeAfter(result, e); throw e }
    result
  }

  def close(): Unit = {
    val closeNow = synchronized {
      if (!open) false
      else {
        val inOwnUse = holders.contains(Thread.currentThread())
        open = false
        if (inOwnUse) { deferred = true; false }
        else { awaitIdle(); true }
      }
    }
    if (closeNow) bridge.close(number)
  }

  /** Closes this descriptor on the failure path of `primary`: a close failure is added to it as suppressed. */
  def closeAfter(primary: Throwable): Unit =
    try close() catch { case NonFatal(e) if e ne primary => primary.addSuppressed(e) }

  /** Waits (holding the monitor between waits) until no use runs; an interrupt is kept for the caller, not obeyed, so
    * that a descriptor that stopped admitting uses is always closed. */
  private def awaitIdle(): Unit = {
    var interrupted = false
    while (users > 0) {
      try wait() catch { case _: InterruptedException => interrupted = true }
    }
    if (interrupted) Thread.currentThread().interrupt()
  }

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
