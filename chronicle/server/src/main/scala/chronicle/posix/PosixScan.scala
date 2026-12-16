package chronicle.posix

/** A bounded continuing scan of one directory that was opened for this scan alone ([[PosixDirectory.scan]]): it reads
  * the kernel's records of that open's own description through the bridge's `readEntries`, one batch of at most
  * `budget` bytes at a time, and so never shares an offset with another scan, never rewinds, restarts or snapshots.
  * It holds at most one decoded batch (the lookahead `hasNext` needs); an empty batch is the kernel's end of directory.
  * Every name of a batch is decoded before any of them is given out; a name that does not decode, or any failure of the
  * read, abandons the scan: its directory is closed and every later call fails. Names created or removed while the scan
  * runs may or may not appear; none appears twice.
  *
  * `directory` is the scanned directory itself, usable for `stat`, `statAt`, `child` and the other point operations
  * while a page is live; the scan owns it, and `close()` (or abandonment) closes it. A caller that stops early calls
  * `close()`. */
private[chronicle] final class PosixScan private[posix] (val directory: PosixDirectory, budget: Int)
    extends Iterator[String] with AutoCloseable {
  private var batch: Vector[String] = Vector.empty
  private var at = 0
  private var ended = false
  private var stopped = false
  private var reads = 0

  def hasNext: Boolean = synchronized { fill(); at < batch.size }

  def next(): String = synchronized {
    fill()
    if (at >= batch.size) throw new NoSuchElementException("the scan has ended")
    val name = batch(at)
    at += 1
    name
  }

  def close(): Unit = synchronized {
    stopped = true
    batch = Vector.empty
    directory.close()
  }

  /** How many batches the bridge was asked for, for a test's observation of batch boundaries only. */
  private[posix] def observedReads: Int = synchronized(reads)

  private def fill(): Unit = {
    if (stopped) throw new PosixClosed()
    if (at >= batch.size && !ended) {
      batch = Vector.empty
      at = 0
      try {
        reads += 1
        val raw = directory.readEntries(budget)
        if (raw.isEmpty) ended = true
        else batch = raw.iterator.map(PosixNames.decode(_, "readEntries")).toVector
      } catch {
        case e: Throwable =>
          stopped = true
          batch = Vector.empty
          directory.closeAfter(e)
          throw e
      }
    }
  }
}

private[chronicle] object PosixScan {
  /** The smallest budget that holds any legal record: a linux_dirent64 with a 255-byte name and its NUL, 8-aligned. */
  val MinimumBudget: Int = 280
}
