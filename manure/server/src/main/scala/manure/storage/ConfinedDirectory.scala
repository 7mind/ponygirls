package manure.storage

import java.io.IOException
import java.nio.CharBuffer
import java.nio.channels.ClosedChannelException
import java.nio.charset.{Charset, CodingErrorAction, StandardCharsets}
import java.nio.file.*
import java.security.MessageDigest
import scala.jdk.CollectionConverters.*

/** Literal UTF-8 components, not URL decoding, Unicode normalization or manifest policy. */
final class RelativeName private (private[storage] val components: Vector[Array[Byte]], val value: String):
  override def toString: String = value

object RelativeName:
  def parse(value: String): RelativeName =
    val parts = value.split("/", -1).toVector
    require(parts.forall(p => p.nonEmpty && p != "." && p != ".." &&
      !p.contains('\\') && !p.contains('\u0000')), "invalid relative name")
    new RelativeName(parts.map(PosixErrors.utf8), value)

final class RootReplaced extends IOException("storage root identity changed")
final class RootAlreadyClaimed extends IOException("physical storage root already claimed in this network namespace")
final class RootLocked extends IOException("physical storage root locked")
final case class RootFilesystem(kind: Long, deviceMajor: Long, deviceMinor: Long)
final class OpenFileHandles extends IOException("close refused: storage file handles remain open")
final class OpenRootLeases extends IOException("close refused: storage operation leases remain open")

/** How a [[RootLease]] admits the bodies of `run`. Given when the lease is made ([[ConfinedDirectory.lease]]) and
  * fixed for its life.
  */
enum RootLeaseKind:
  /** One body at a time, inside the directory's monitor: the lease as it was before it had kinds. */
  case Exclusive
  /** Bodies beside each other, outside the directory's monitor; `close` alone, after every body in progress. */
  case Shared

/** A service/worker lifetime reservation. Validate immediately before metadata effects;
  * acquiring a lease alone is not permission to use a subsequently replaced root.
  *
  * `run` validates the root (the directory is open and its configured path still names the inode it was opened
  * with), then runs `body`; a failed validation runs nothing of it. The thread that is inside a body may enter `run`
  * again. `close` ends the lease, once: it does not return while another thread's body is in progress, no body is
  * entered after it (`ClosedChannelException`), and only then may the directory be closed, which refuses while a
  * lease is open (`OpenRootLeases`). What a body excludes meanwhile is the lease's [[kind]]: [[ExclusiveRootLease]],
  * [[SharedRootLease]].
  */
sealed abstract class RootLease extends AutoCloseable:
  def kind: RootLeaseKind
  def run[A](body: => A): A
  def validate(): Unit = run(())
  def close(): Unit

object RootLease:
  /** Lifetime and in-process exclusion for a private in-memory store, with no physical root to validate. This
    * cannot claim a database against another process. */
  private[manure] def processLocal(): RootLease = new ExclusiveRootLease(work => work(),() => ())

/** The exclusive kind: the lease as it was before it had kinds, and what `ConfinedDirectory.lease()` makes.
  *
  * `run` holds this lease's monitor and, inside it, the directory's (`validated`), across the validation and the
  * body: one body at a time in a process, and none beside a directory operation of another thread. A second entry by
  * the body's thread is the monitors' own re-entry. `close` takes this lease's monitor: it waits for the body in
  * progress, and for nothing when the body's own thread calls it. Lock order: this lease, then the directory.
  */
private[storage] final class ExclusiveRootLease(
  validated: (() => Any) => Any,
  released: () => Unit
) extends RootLease:
  def kind: RootLeaseKind = RootLeaseKind.Exclusive
  private var closed = false
  def run[A](body: => A): A = synchronized {
    if closed then throw new ClosedChannelException
    validated(() => body).asInstanceOf[A]
  }
  override def close(): Unit = synchronized {
    if !closed then
      closed = true
      released()
  }

/** The shared kind: bodies beside each other. For a store whose unit of work makes its statements inside the body,
  * so that the exclusive kind would let the service run one unit at a time.
  *
  * `run` counts its thread in, validates by the directory's check (`checked`) without the directory's monitor, runs
  * the body and counts the thread out, also when the validation or the body fails. Any number of threads are inside
  * at once, and an entry waits for nothing. A thread is the thread object itself, whatever `equals` and `hashCode`
  * its class defines. An entry by a thread that is inside already is admitted whatever waits: a closer that held it
  * back would wait for the body that waits for it.
  *
  * `close` holds the lease alone. It marks the lease as closing under the monitor of the counts, before it waits.
  * A thread that is not counted in by then is refused at once (`ClosedChannelException`): it does not wait for the
  * close. A thread that was counted in before the mark is a body in progress, also where its validation or its body
  * only begins after the mark, and the close waits for it. `close` returns only after every body in progress has
  * ended and after the directory's count of this lease was given back, which happens once. Its wait is not ended by
  * an interrupt, as the wait for a monitor is not; the interrupt is kept for the caller. It is set again last, after
  * the count was given back and with no monitor of this lease held: `Thread.interrupt` is the caller's to override,
  * and an override that waits for the directory, or throws, meets a lease that is closed and left.
  *
  * That is what this lease calls. The runtime's own wait may call more, and the lease cannot prevent it: on a native
  * image a wait that was signalled and is then interrupted takes the monitor of the counts again and, holding it,
  * calls `interrupt` of the waiting thread's class (Substrate VM's `JavaMonitorConditionObject.await`; HotSpot's wait
  * is native and calls nothing of the thread's). An override that waits for an entry of this lease or for the
  * directory, or throws, would then meet the lease marked as closing and not left. So the thread that asks for a
  * shared `close` must not be of a class whose `interrupt` or `isInterrupted` waits or throws: a rule for callers,
  * beside the one on what a closer holds. A thread of class `java.lang.Thread` keeps it.
  *
  * `close` waits with nothing of this lease held, but with whatever its caller holds. Two holds would close a cycle
  * through this module alone; with either the close is refused before it changes anything (`IllegalStateException`),
  * whether or not a body is in progress:
  *
  *  - the caller is inside a body of this lease: the close would wait for its own caller;
  *  - the caller holds the directory's monitor (`ownsDirectory`), as it does inside a body of an exclusive lease of
  *    the same directory: a body in progress that then asked for a directory operation would wait for the closer
  *    that waits for it.
  *
  * What this lease cannot see is the caller's to keep in order: a `close` must not be asked with anything held that
  * a body in progress needs. It waits for those bodies holding what its caller holds, and this lease tracks none of
  * it. That is every monitor of the caller's, a `ConfinedFile`'s included: a closer that holds `file.synchronized`
  * waits for ever for a body that is blocked in `file.write` on that monitor. And it is another lease or directory: a
  * `close` asked from inside a body of another lease (a shared lease, or an exclusive lease of another directory),
  * or with another directory's monitor held, puts that lease or directory before this lease, and no body of this
  * lease may then wait for it, which it would by closing that lease, by entering it where it is exclusive, or by an
  * operation of that directory. Two exclusive leases are under the same rule. A `close` asked from outside every
  * body, with no monitor held, keeps it.
  *
  * The invariants of the root, and what keeps each under this kind:
  *
  *  - No body is entered on a root that was replaced under its path. `checked` is `ConfinedDirectory.checked()`, the
  *    check of the exclusive kind and of every directory operation. It reads the root's path and identity, which are
  *    fixed when the directory is opened and which nothing writes afterwards (the bridge copies the path's bytes at
  *    each call); a descriptor that it opens, reads the identity of and closes itself; and the directory's `closed`,
  *    which `ConfinedDirectory.close` alone sets, and never while a lease is open. No directory operation changes any
  *    of these, and the bridge keeps nothing between calls. So the check needs no monitor and does not wait for the
  *    directory operation in progress (a tree's removal, a cleaning pass). It is a check at an instant under either
  *    kind: no monitor ever kept a root from being replaced after it.
  *  - A body that is inside when the root is replaced is not interrupted. Its next entry fails that check before the
  *    entry's body runs (`RootReplaced`, or the failure of the path itself), and its next directory operation fails it
  *    inside the directory's monitor before the operation touches anything.
  *  - The claim on the root is not released under work in progress. The directory counts its open leases and refuses
  *    to close while there is one. This lease gives its count back in `close`, after the last body in progress has
  *    ended and when none can be entered. Every read of the directory's `closed` by a body is therefore ordered before
  *    the one write of it, through the monitor of `inside` and the directory's: that read needs no monitor either.
  *  - A file handle outlives its body. The directory counts its open handles under its own monitor and refuses to
  *    close while there is one, whatever the kind of its leases.
  *  - File work is serialised by the directory, not by this lease. Each directory operation is one `synchronized`
  *    call of the directory with its own validation, under either kind. What the exclusive kind adds is that a whole
  *    body excludes every other body and every directory operation of another thread. Here a body does not: where the
  *    file work of two bodies must not interleave, their callers keep them apart.
  *
  * Locks. The monitor of `inside` guards the counts and `closing`. Under it this lease reads and writes the map
  * (by identity: no method of a thread's class runs) and `closing`, waits, notifies and makes its own two refusals;
  * a closer's wait releases it. The monitor of `closers` orders the closers and is held while the count is given
  * back, which takes the directory's monitor: lease, then directory, the order of the exclusive kind. This lease
  * calls nothing of a caller's under either: no body, no validation, not `Thread.interrupt` (what the runtime's wait
  * calls under the monitor of `inside` on a native image is the closer's rule above). No directory operation calls a
  * lease, and a closer that holds the directory's monitor is refused, so nothing takes them in the other order.
  */
private[storage] final class SharedRootLease(
  checked: () => Unit,
  ownsDirectory: () => Boolean,
  released: () => Unit
) extends RootLease:
  def kind: RootLeaseKind = RootLeaseKind.Shared
  /** The threads inside a body, each with the number of its entries. By identity: two threads are never one
    * entrant, and a thread is found again whatever its class makes of `equals` and `hashCode`.
    */
  private val inside = new java.util.IdentityHashMap[Thread, Integer]
  private var closing = false // under the monitor of `inside`
  private val closers = new Object
  private var closed = false // under the monitor of `closers`
  def run[A](body: => A): A =
    val thread = Thread.currentThread()
    inside.synchronized {
      val entries = Option(inside.get(thread)).fold(0)(_.intValue)
      if closing && entries == 0 then throw new ClosedChannelException
      inside.put(thread, entries + 1)
    }
    try
      checked()
      body
    finally inside.synchronized {
      val entries = inside.get(thread).intValue - 1
      if entries != 0 then inside.put(thread, entries)
      else
        inside.remove(thread)
        if inside.isEmpty then inside.notifyAll()
    }
  override def close(): Unit =
    if ownsDirectory() then
      throw new IllegalStateException("close refused: called with the directory's monitor held")
    var interrupted = false
    try
      inside.synchronized {
        if inside.containsKey(Thread.currentThread()) then
          throw new IllegalStateException("close refused: called from inside a body of this lease")
        closing = true
        while !inside.isEmpty do
          try inside.wait()
          catch case _: InterruptedException => interrupted = true
      }
      closers.synchronized {
        if !closed then
          closed = true
          released()
      }
    // `Thread.interrupt` is the caller's to override: called last, with no monitor of this lease held.
    finally if interrupted then Thread.currentThread().interrupt()

final case class TreeEntry(name: RelativeName, directory: Boolean)
final case class RawInventoryEntry(pathHex: String, directory: Boolean, size: Long, sha256: String)

enum ExistingFileAccess:
  case ReadOnly, ReadWrite

/** Linux descriptor authority, not a complete durable artifact store.
  *
  * The explicitly injected native bridge owns no-follow traversal, type-safe pinned regular
  * opens (O_PATH + trusted procfs), mkdirat, fsync, renameat and raw-name unlink. Opening
  * automatically claims the physical dev/ino in the current Linux network namespace
  * and locks the root inode across network namespaces on the same kernel.
  * New directory operations revalidate the configured root before using the original fd.
  * File handles remain pinned after renames/unlink; root close refuses until all close.
  * Same-UID hostile inode moves/hardlinks are outside this boundary. These primitives
  * do not implement publication, metadata transactions or crash recovery.
  */
final class ConfinedDirectory private (
  bridge: PosixNative,
  rootPath: Array[Byte],
  root: Int,
  identity: Vector[Long],
  claim: Int
) extends AutoCloseable:
  import PosixErrors.call
  private var closed = false
  private var files = 0
  private var leases = 0

  /** Trusted operator mount path only, not a payload-relative path. */
  def filesystemIdentityAt(path: Path): RootFilesystem = synchronized {
    checked()
    require(path.isAbsolute,"absolute mount path required")
    val fd = call(bridge.openRoot(PosixErrors.utf8(path.toString)))
    try
      val values = call(bridge.filesystemIdentity(fd))
      if values.length != 3 then throw new IOException("invalid mount filesystem observation")
      RootFilesystem(values(0),values(1),values(2))
    finally call(bridge.close(fd))
  }

  def hasRootEntryPrefix(prefix: RelativeName,maxEntries: Int): Boolean = synchronized {
    checked()
    require(prefix.components.size == 1 && maxEntries > 0,"bounded single-component prefix required")
    val bytes=prefix.components.head.toVector
    call(bridge.entries(root,maxEntries)).exists(_.toVector.startsWith(bytes))
  }

  /** Root ownership spans all DB transactions, file work and workers, not merely
    * open payload handles. Close refusal retains both the root and physical claim.
    */
  def lease(): RootLease = synchronized {
    checked()
    leases += 1
    new ExclusiveRootLease(
      body => synchronized { checked(); body() },
      () => synchronized { leases -= 1 }
    )
  }

  /** A lease of the kind named; the exclusive one is what `lease()` makes. A shared lease is counted and given back
    * as the exclusive one is. It validates by the same `checked()`, which it calls outside this directory's monitor:
    * [[SharedRootLease]] says why that is sound. It is told whether its caller holds this monitor, and refuses to
    * close for one that does.
    */
  def lease(kind: RootLeaseKind): RootLease = kind match
    case RootLeaseKind.Exclusive => lease()
    case RootLeaseKind.Shared => synchronized {
      checked()
      leases += 1
      new SharedRootLease(
        () => checked(),
        () => Thread.holdsLock(this),
        () => synchronized { leases -= 1 }
      )
    }

  /** Strict, bounded no-follow topology inventory for publication. Invalid UTF-8,
    * symlinks and special inodes fail closed; cleanup still uses the raw-name API.
    * Enumeration is not a snapshot against hostile same-UID inode manipulation.
    */
  def tree(name: RelativeName, maxEntries: Int, maxDepth: Int): Vector[TreeEntry] = synchronized {
    require(maxEntries > 0 && maxDepth > 0, "positive topology bounds required")
    checked()
    val found = scala.collection.mutable.ArrayBuffer.empty[TreeEntry]
    withComponents(name.components) { start =>
      def visit(fd: Int, prefix: String, depth: Int): Unit =
        if depth > maxDepth then throw new IOException("topology bound exceeded")
        val entries = call(bridge.entries(fd, maxEntries - found.size + 1))
        if entries.length > maxEntries - found.size then throw new IOException("topology bound exceeded")
        entries.foreach { raw =>
          val decoder = StandardCharsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
          val leaf = try decoder.decode(java.nio.ByteBuffer.wrap(raw)).toString
            catch case _: java.nio.charset.CharacterCodingException => throw new IOException("invalid payload name")
          val relative = RelativeName.parse(if prefix.isEmpty then leaf else prefix + "/" + leaf)
          val kind = call(bridge.kind(fd, raw))
          if kind != PosixNative.DIRECTORY && kind != PosixNative.REGULAR then
            throw new IOException("invalid payload topology")
          if found.size >= maxEntries then throw new IOException("topology bound exceeded")
          found += TreeEntry(relative, kind == PosixNative.DIRECTORY)
          if kind == PosixNative.DIRECTORY then
            withFd(call(bridge.openDirectory(fd, raw)))(child => visit(child, relative.value, depth + 1))
        }
      visit(start, "", 1)
    }
    found.toVector
  }

  /** Raw-name, descriptor-only first-adoption verification. Includes root and
    * every directory/file in unsigned-byte lexical DFS order; invalid UTF-8
    * names remain reversible hex. Symlinks/special entries refuse. The declared
    * aggregate byte/entry/depth budgets are inclusive and never truncate.
    */
  def inventory(maxEntries: Int, maxDepth: Int, maxBytes: Long): Vector[RawInventoryEntry] = synchronized {
    require(maxEntries > 0 && maxDepth > 0 && maxBytes >= 0, "invalid inventory bounds")
    checked()
    val found = scala.collection.mutable.ArrayBuffer(RawInventoryEntry("",true,0L,""))
    var remainingBytes = maxBytes
    def hex(value: Array[Byte]): String = value.map(b => f"${b & 0xff}%02x").mkString
    def visit(fd: Int, prefix: Array[Byte], depth: Int): Unit =
      val entries = call(bridge.entries(fd,maxEntries-found.size+1))
      if entries.length > maxEntries-found.size then throw new IOException("inventory bound exceeded")
      val sorted = entries.toVector.sortWith((a,b) => java.util.Arrays.compareUnsigned(a,b) < 0)
      sorted.foreach { leaf =>
        if depth >= maxDepth || found.size >= maxEntries then throw new IOException("inventory bound exceeded")
        val path = if prefix.isEmpty then leaf else prefix ++ Array('/'.toByte) ++ leaf
        call(bridge.kind(fd,leaf)) match
          case PosixNative.DIRECTORY =>
            found += RawInventoryEntry(hex(path),true,0L,"")
            withFd(call(bridge.openDirectory(fd,leaf)))(child => visit(child,path,depth+1))
          case PosixNative.REGULAR =>
            val entry = withFd(call(bridge.openFile(fd,leaf,false))) { file =>
              val size = call(bridge.size(file))
              if size < 0 || size > remainingBytes then throw new IOException("inventory byte bound exceeded")
              remainingBytes -= size
              val hash = MessageDigest.getInstance("SHA-256")
              var offset = 0L
              while offset < size do
                val bytes = call(bridge.read(file,offset,math.min(1048576L,size-offset).toInt))
                if bytes.isEmpty then throw new IOException("inventory file changed")
                hash.update(bytes); offset += bytes.length
              if call(bridge.size(file)) != size then throw new IOException("inventory file changed")
              RawInventoryEntry(hex(path),false,size,hex(hash.digest()))
            }
            found += entry
          case _ => throw new IOException("invalid inventory topology")
      }
    visit(root,Array.emptyByteArray,1)
    checked()
    found.toVector
  }

  def physicalIdentity: Vector[Long] = synchronized { checked(); identity }

  def filesystemIdentity: RootFilesystem = synchronized {
    checked()
    val values = call(bridge.filesystemIdentity(root))
    if values.length != 3 then throw new IOException("invalid root filesystem observation")
    RootFilesystem(values(0),values(1),values(2))
  }

  def forceRootDirectory(): Unit = synchronized {
    checked()
    call(bridge.sync(root))
  }

  def forceDirectory(name: RelativeName): Unit = synchronized {
    checked()
    withComponents(name.components)(fd => call(bridge.sync(fd)))
  }

  /** Create one directory; its parent must already exist. No recursive path fallback. */
  def createDirectory(name: RelativeName): Unit = synchronized {
    checked()
    withParent(name)((parent, leaf) => call(bridge.mkdir(parent, leaf)))
  }

  /** CREATE_NEW, 0600; caller owns the pinned regular handle. */
  def createFile(name: RelativeName): ConfinedFile = synchronized {
    checked()
    acquireFile(name)((parent, leaf) => bridge.createFile(parent, leaf))
  }

  /** Existing regular inode only; no FIFO/device open to discover its type.
    * Requires the native bridge's trusted procfs fd-reopen facility, with no fallback.
    */
  def openExistingFile(name: RelativeName, access: ExistingFileAccess): ConfinedFile = synchronized {
    checked()
    acquireFile(name)((parent, leaf) => bridge.openFile(parent, leaf, access == ExistingFileAccess.ReadWrite))
  }

  private def acquireFile(name: RelativeName)(open: (Int, Array[Byte]) => Int): ConfinedFile =
    var fd = -1
    try
      // Assign before temporary parent fds close: a close failure must not leak the file.
      withParent(name) { (parent, leaf) => fd = call(open(parent, leaf)) }
      val file = new ConfinedFile(bridge, fd, () => synchronized { files -= 1 })
      files += 1
      file
    catch
      case error: Throwable =>
        if fd >= 0 then PosixErrors.suppress(error)(call(bridge.close(fd)))
        throw error

  /** Atomic entry rename, including symlink entries. Replaces destinations under POSIX
    * rules; not no-replace, not durable rename, and not a publish acknowledgement.
    */
  def move(source: RelativeName, destination: RelativeName): Unit = synchronized {
    checked()
    withParent(source) { (from, leaf) =>
      withParent(destination) { (to, target) => call(bridge.move(from, leaf, to, target)) }
    }
  }

  /** Atomic no-replace rename; explicit EEXIST rather than replacing a foreign marker. */
  def moveNew(source: RelativeName, destination: RelativeName): Unit = synchronized {
    checked()
    withParent(source) { (from, leaf) =>
      withParent(destination) { (to, target) => call(bridge.moveNew(from, leaf, to, target)) }
    }
  }

  def deleteFile(name: RelativeName): Unit = synchronized {
    checked()
    withParent(name)((parent, leaf) => call(bridge.unlink(parent, leaf, false)))
  }

  /** Inclusive finite entry/depth limits; the named root counts as one. Names returned by
    * readdir remain raw bytes (including invalid UTF-8), never decoded and re-encoded.
    * Structural races can fail or leave partial cleanup; no pathname retry or link walk.
    */
  def removeTree(name: RelativeName, maxEntries: Int, maxDepth: Int): Unit = synchronized {
    require(maxEntries > 0 && maxDepth > 0, "positive cleanup bounds required")
    checked()
    withParent(name)((parent, leaf) => removeEntry(parent, leaf, maxEntries, maxDepth))
  }

  /** Exclusive-owner orphan cleanup. Retained names compare exact raw UTF-8
    * bytes; invalid UTF-8 names can be removed without decode/re-encode. Callers
    * must revalidate metadata under their process/DB exclusion before invoking.
    * Enumeration and each removed tree are independently bounded; overflow is
    * an explicit failure, never a claim that the pass completed.
    * Each entry is looked up once in a hash set of the retained names ([[RawName]]):
    * while the names' hash codes differ, as those of artifact ids do, the pass holds
    * this monitor for a time linear in the entries and the names. Names with one hash
    * code share a bucket and are compared one by one: at worst the scan this replaced.
    */
  def cleanupChildren(name: RelativeName, keep: Set[String], maxEntries: Int, maxDepth: Int): Int = synchronized {
    require(maxEntries > 0 && maxDepth > 0, "positive cleanup bounds required")
    checked()
    val retained = new java.util.HashSet[RawName]
    keep.foreach(kept => retained.add(new RawName(PosixErrors.utf8(kept))))
    withComponents(name.components) { parent =>
      val entries = call(bridge.entries(parent, maxEntries + 1))
      if entries.length > maxEntries then throw new IOException("cleanup bound exceeded")
      var removed = 0
      entries.foreach { leaf =>
        if !retained.contains(new RawName(leaf)) then
          removeEntry(parent, leaf, maxEntries, maxDepth)
          removed += 1
      }
      if removed > 0 then call(bridge.sync(parent))
      removed
    }
  }

  private def removeEntry(parent: Int, leaf: Array[Byte], maxEntries: Int, maxDepth: Int): Unit =
    // Reserve the root, then reserve every enumerated child before descending. The
    // combined raw-name arrays, not just each individual batch, stay within the budget.
    var remaining = maxEntries - 1
    final class Frame(val parent: Int, val leaf: Array[Byte], val fd: Int,
      val depth: Int, val entries: Array[Array[Byte]]):
      var next = 0
    val stack = scala.collection.mutable.ArrayBuffer.empty[Frame]
    def visit(parent: Int, leaf: Array[Byte], depth: Int): Unit =
      if depth > maxDepth then throw new IOException("cleanup bound exceeded")
      if call(bridge.kind(parent, leaf)) == PosixNative.DIRECTORY then
        val child = call(bridge.openDirectory(parent, leaf))
        try
          // One extra entry detects overflow, never silently truncates enumeration.
          val entries = call(bridge.entries(child, remaining + 1))
          if entries.length > remaining then throw new IOException("cleanup bound exceeded")
          remaining -= entries.length
          stack += new Frame(parent, leaf, child, depth, entries)
        catch
          case error: Throwable =>
            PosixErrors.suppress(error)(call(bridge.close(child)))
            throw error
      else call(bridge.unlink(parent, leaf, false))
    {
      try
        visit(parent, leaf, 1)
        while stack.nonEmpty do
          val frame = stack.last
          if frame.next < frame.entries.length then
            if frame.depth >= maxDepth then throw new IOException("cleanup bound exceeded")
            val entry = frame.entries(frame.next)
            frame.next += 1
            visit(frame.fd, entry, frame.depth + 1)
          else
            // Remove ownership before close, including a close that reports an error.
            stack.remove(stack.size - 1)
            call(bridge.close(frame.fd))
            call(bridge.unlink(frame.parent, frame.leaf, true))
      catch
        case error: Throwable =>
          stack.reverseIterator.foreach(frame => PosixErrors.suppress(error)(call(bridge.close(frame.fd))))
          throw error
    }

  private def checked(): Unit =
    if closed then throw new ClosedChannelException
    withFd(call(bridge.openRoot(rootPath))) { current =>
      if call(bridge.identity(current)).toVector != identity then throw new RootReplaced
    }

  private def withParent[A](name: RelativeName)(f: (Int, Array[Byte]) => A): A =
    withComponents(name.components.init)(parent => f(parent, name.components.last))

  private def withComponents[A](components: Vector[Array[Byte]])(f: Int => A): A =
    // Iterative traversal avoids stack exhaustion from deep untrusted relative names.
    var current = root
    var owned = false
    try
      components.foreach { component =>
        val next = call(bridge.openDirectory(current, component))
        if owned then
          try call(bridge.close(current))
          catch
            case error: Throwable =>
              // close is consumed even on error; never retry a possibly reused fd.
              owned = false
              PosixErrors.suppress(error)(call(bridge.close(next)))
              throw error
        current = next
        owned = true
      }
      val result = f(current)
      if owned then
        owned = false
        call(bridge.close(current))
      result
    catch
      case error: Throwable =>
        if owned then PosixErrors.suppress(error)(call(bridge.close(current)))
        throw error

  private def withFd[A](fd: Int)(f: Int => A): A = PosixErrors.withFd(bridge, fd)(f)

  /** Refusal retains root and claim. Once closing starts, both fds are consumed exactly
    * once even if close reports an error; the error is propagated, never called success.
    * All root work is serialized; file work retains ownership through its handle count.
    * The one thing done outside this monitor, the validation of a shared lease, is kept
    * before any close by the lease count.
    */
  override def close(): Unit = synchronized {
    if !closed then
      if files != 0 then throw new OpenFileHandles
      if leases != 0 then throw new OpenRootLeases
      closed = true
      var failure: Throwable = null
      try call(bridge.close(root))
      catch case error: Throwable => failure = error
      try call(bridge.close(claim))
      catch
        case error: Throwable =>
          if failure == null then failure = error else failure.addSuppressed(error)
      if failure != null then throw failure
  }

object ConfinedDirectory:
  /** Existing root only. Claim precedes payload effects. Claim names interoperate with
    * Python: manure- + SHA256(unsigned decimal dev + ':' + unsigned decimal ino).
    * Abstract AF_UNIX claims interoperate within this network namespace. The directory
    * flock additionally excludes cooperating native instances across network namespaces.
    */
  def open(path: Path, bridge: PosixNative): ConfinedDirectory =
    require(path.getFileSystem == FileSystems.getDefault, "default filesystem required")
    // Path's roundtrip must use the same byte encoding as the explicit native ABI.
    // A non-UTF8 Unix filesystem charset could otherwise roundtrip a different inode.
    require(Option(System.getProperty("sun.jnu.encoding")).map(Charset.forName)
      .contains(StandardCharsets.UTF_8), "UTF-8 filesystem filename encoding required")
    val absolute = path.toAbsolutePath
    // UnixPath may retain undecodable raw bytes which toString replaces with U+FFFD.
    // Reject before native open: encoding that display string could claim a sibling inode.
    require(absolute.getFileSystem.getPath(absolute.toString) == absolute,
      "root must round-trip through its Unicode representation")
    require(absolute.iterator().asScala.forall(p => p.toString != "." && p.toString != ".."),
      "dot root components forbidden")
    val encoded = PosixErrors.utf8(absolute.toString)
    val root = PosixErrors.call(bridge.openRoot(encoded))
    var claim = -1
    try
      val identity = PosixErrors.call(bridge.identity(root)).toVector
      if identity.size != 2 then throw new IOException("invalid physical root identity")
      val key = identity.map(java.lang.Long.toUnsignedString).mkString(":")
      val digest = MessageDigest.getInstance("SHA-256").digest(PosixErrors.utf8(key))
      val claimName = "manure-" + digest.map(b => f"${b & 0xff}%02x").mkString
      claim = PosixErrors.call(bridge.claim(PosixErrors.utf8(claimName)))
      try bridge.lockRoot(root)
      catch
        case failure: NativeFailure if failure.errno() == 11 => throw new RootLocked
        case failure: NativeFailure => PosixErrors.call(throw failure)
      new ConfinedDirectory(bridge, encoded, root, identity, claim)
    catch
      case error: Throwable =>
        if claim >= 0 then PosixErrors.suppress(error)(PosixErrors.call(bridge.close(claim)))
        PosixErrors.suppress(error)(PosixErrors.call(bridge.close(root)))
        throw error

/** Pinned regular inode; no method resolves the old payload pathname. */
final class ConfinedFile private[storage] (
  bridge: PosixNative,
  fd: Int,
  released: () => Unit
) extends AutoCloseable:
  private var closed = false
  private def ensureOpen(): Unit = if closed then throw new ClosedChannelException

  def write(offset: Long, bytes: Array[Byte]): Unit = synchronized {
    ensureOpen()
    require(offset >= 0 && offset <= Long.MaxValue - bytes.length, "invalid write range")
    PosixErrors.call(bridge.write(fd, offset, bytes))
  }

  def read(offset: Long, maxBytes: Int): Array[Byte] = synchronized {
    ensureOpen()
    require(offset >= 0 && maxBytes >= 0 && offset <= Long.MaxValue - maxBytes, "invalid read range")
    PosixErrors.call(bridge.read(fd, offset, maxBytes))
  }

  def size(): Long = synchronized {
    ensureOpen()
    PosixErrors.call(bridge.size(fd))
  }

  /** Exact ftruncate semantics: may shrink or extend; requires a writable handle. */
  def truncate(size: Long): Unit = synchronized {
    ensureOpen()
    require(size >= 0, "invalid file size")
    PosixErrors.call(bridge.truncate(fd, size))
  }

  def forceFile(): Unit = synchronized {
    ensureOpen()
    PosixErrors.call(bridge.sync(fd))
  }

  override def close(): Unit = synchronized {
    if !closed then
      closed = true
      try PosixErrors.call(bridge.close(fd))
      finally released() // Linux close consumes the fd even when reporting an error.
  }

/** One entry name as `readdir` gives it, as an element of a set: its raw bytes, never decoded.
  * Two are equal exactly when their bytes are (`Arrays.equals`, the comparison the orphan pass
  * made against one retained name after another), and the hash is `Arrays.hashCode` of the same
  * bytes, so equal names hash alike and a hash alone never makes two names equal. A name that is
  * not valid UTF-8 therefore equals no name that a string encodes to.
  * The array is wrapped, not copied: nothing writes it afterwards.
  */
private[storage] final class RawName(private val bytes: Array[Byte]):
  override def hashCode: Int = java.util.Arrays.hashCode(bytes)
  override def equals(other: Any): Boolean = other match
    case that: RawName => java.util.Arrays.equals(bytes, that.bytes)
    case _ => false

private[storage] object PosixErrors:
  def utf8(value: String): Array[Byte] =
    require(!value.contains('\u0000'), "NUL forbidden")
    val encoder = StandardCharsets.UTF_8.newEncoder()
      .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
    try
      val bytes = encoder.encode(CharBuffer.wrap(value))
      val result = new Array[Byte](bytes.remaining())
      bytes.get(result)
      result
    catch case _: java.nio.charset.CharacterCodingException =>
      throw new IllegalArgumentException("invalid Unicode name")

  /** Fixed labels only: never include payloads, user names, root paths or native strerror. */
  def call[A](body: => A): A =
    try body
    catch
      case failure: NativeFailure =>
        val mapped: IOException = failure.errno() match
          case 1 | 13 => new AccessDeniedException("storage entry")
          case 2 => new NoSuchFileException("storage entry")
          case 17 => new FileAlreadyExistsException("storage entry")
          case 20 => new NotDirectoryException("storage entry")
          case 39 => new DirectoryNotEmptyException("storage entry")
          case 40 => new FileSystemLoopException("storage entry")
          case 98 => new RootAlreadyClaimed
          case n => new IOException(s"POSIX storage operation failed (errno $n)")
        throw mapped

  def suppress(error: Throwable)(cleanup: => Unit): Unit =
    try cleanup
    catch case closeError: Throwable => error.addSuppressed(closeError)

  def withFd[A](bridge: PosixNative, fd: Int)(f: Int => A): A =
    val result = try f(fd)
    catch
      case error: Throwable =>
        suppress(error)(call(bridge.close(fd)))
        throw error
    call(bridge.close(fd))
    result
