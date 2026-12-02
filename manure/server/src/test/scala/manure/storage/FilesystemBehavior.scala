package manure.storage

import java.io.IOException
import java.nio.channels.ClosedChannelException
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.*
import java.util.concurrent.{ConcurrentLinkedQueue, CountDownLatch, TimeUnit}
import scala.jdk.CollectionConverters.*
import scala.util.Using

/** Specified-origin. Behavioral/Active; real temporary filesystem = Good Communication.
  * Public handle assertions are Blackbox; external sentinel/tree assertions are Effectual.
  * Deliberate replacements test deterministic boundaries, not probabilistic race coverage.
  * No fake OS: these cases depend on actual descriptors, links, rename and provider behavior.
  */
final class FilesystemBehavior(bridge: PosixNative, childCommand: Vector[String]):
  val cases = scala.collection.mutable.ArrayBuffer.empty[(String, () => Unit)]
  private def test(label: String)(body: => Unit): Unit = cases += ((label, () => body))
  private def assertEquals[A](actual: A, expected: A): Unit = assert(actual == expected, s"$actual != $expected")
  private def intercept[A <: Throwable: scala.reflect.ClassTag](body: => Any): A =
    try
      body
      throw new AssertionError("expected exception")
    catch
      case error: Throwable if summon[scala.reflect.ClassTag[A]].runtimeClass.isInstance(error) => error.asInstanceOf[A]

  private def name(value: String): RelativeName = RelativeName.parse(value)
  private def bytes(value: String): Array[Byte] = value.getBytes(UTF_8)

  private def fixture(body: Path => Unit): Unit =
    val temp = Files.createTempDirectory("manure-confined-test-")
    try body(temp)
    finally
      // Test-owned trusted top-level; Files.walk does not follow symlinks.
      Using.resource(Files.walk(temp)) { paths =>
        paths.iterator().asScala.toVector.sortBy(_.getNameCount).reverse.foreach(Files.deleteIfExists(_))
      }

  /** Raw native setup and observation: string names cannot express every name a directory holds. */
  private def raw[A](directory: Path)(body: Int => A): A =
    val fd = bridge.openRoot(bytes(directory.toString))
    try body(fd)
    finally bridge.close(fd)
  private def rawFiles(directory: Path, names: Array[Byte]*): Unit =
    raw(directory)(fd => names.foreach(leaf => bridge.close(bridge.createFile(fd, leaf))))
  private def hex(value: Array[Byte]): String = value.map(b => f"${b & 0xff}%02x").mkString
  private def rawNames(directory: Path): Set[String] = raw(directory)(fd => bridge.entries(fd, 1000).map(hex).toSet)
  private def hexNames(names: String*): Set[String] = names.map(leaf => hex(bytes(leaf))).toSet

  test("literal names reject all traversal syntax without normalization") {
    Vector("", "/a", "a/", "a//b", ".", "..", "a/../b", "a/./b", "a\\b", "a\u0000b", "\ud800", "x\udfff").foreach { invalid =>
      intercept[IllegalArgumentException](name(invalid))
    }
    assertEquals(name("résumé/馬💩.txt").toString, "résumé/馬💩.txt")
    assertEquals(name("%2e%2e").toString, "%2e%2e") // Literal FS names, not URL decoding.
  }

  test("new handle reads offset writes, EOF and Unicode; force is file-only") {
    fixture { temp =>
      val root = Files.createDirectory(temp.resolve("root"))
      Files.createDirectory(root.resolve("資料"))
      Using.resource(ConfinedDirectory.open(root, bridge)) { directory =>
        Using.resource(directory.createFile(name("資料/馬💩.txt"))) { file =>
          file.write(0, bytes("abcdef"))
          file.write(2, bytes("XY"))
          assertEquals(file.read(0, 100).toVector, bytes("abXYef").toVector)
          assertEquals(file.read(6, 10).length, 0)
          assertEquals(file.read(0, 0).length, 0)
          file.forceFile()
          directory.forceDirectory(name("資料"))
          directory.forceRootDirectory()
          intercept[IllegalArgumentException](file.write(-1, bytes("x")))
          intercept[IllegalArgumentException](file.read(Long.MaxValue, 1))
        }
        intercept[FileAlreadyExistsException](directory.createFile(name("資料/馬💩.txt")))
      }
    }
  }

  test("symlink root and symlink ancestor are rejected on initial open") {
    fixture { temp =>
      val real = Files.createDirectories(temp.resolve("real/root"))
      Files.createSymbolicLink(temp.resolve("alias"), temp.resolve("real"))
      Files.createSymbolicLink(temp.resolve("root-link"), real)
      intercept[IOException](ConfinedDirectory.open(temp.resolve("alias/root"), bridge))
      intercept[IOException](ConfinedDirectory.open(temp.resolve("root-link"), bridge))
      intercept[IllegalArgumentException](ConfinedDirectory.open(real.resolve("../root"), bridge))
    }
  }

  test("symlink payload parent and existing symlink leaf cannot redirect creation") {
    fixture { temp =>
      val root = Files.createDirectory(temp.resolve("root"))
      val outside = Files.createDirectory(temp.resolve("root-sibling"))
      val sentinel = Files.writeString(outside.resolve("sentinel"), "untouched")
      Files.createSymbolicLink(root.resolve("parent"), outside)
      Files.createSymbolicLink(root.resolve("leaf"), sentinel)
      Using.resource(ConfinedDirectory.open(root, bridge)) { directory =>
        intercept[IOException](directory.createFile(name("parent/new")))
        intercept[IOException](directory.forceDirectory(name("parent")))
        intercept[FileAlreadyExistsException](directory.createFile(name("leaf")))
        assertEquals(Files.readString(sentinel), "untouched")
        assert(!Files.exists(outside.resolve("new")))
      }
    }
  }

  test("physical root replacement refuses operations before touching replacement") {
    fixture { temp =>
      val root = Files.createDirectory(temp.resolve("root"))
      Using.resource(ConfinedDirectory.open(root, bridge)) { directory =>
        Files.move(root, temp.resolve("old-root"))
        Files.createDirectory(root)
        Files.writeString(root.resolve("sentinel"), "untouched")
        intercept[RootReplaced](directory.createFile(name("new")))
        intercept[RootReplaced](directory.deleteFile(name("sentinel")))
        intercept[RootReplaced](directory.forceRootDirectory())
        intercept[RootReplaced](directory.forceDirectory(name("sentinel")))
        intercept[RootReplaced](directory.move(name("sentinel"), name("renamed")))
        intercept[RootReplaced](directory.removeTree(name("sentinel"), 10000, 64))
        assertEquals(Files.readString(root.resolve("sentinel")), "untouched")
        assert(!Files.exists(root.resolve("new")))
      }
    }
  }

  test("ancestor replacement with symlink refuses root revalidation") {
    fixture { temp =>
      val ancestor = Files.createDirectory(temp.resolve("ancestor"))
      val root = Files.createDirectory(ancestor.resolve("root"))
      val outside = Files.createDirectories(temp.resolve("outside/root"))
      Using.resource(ConfinedDirectory.open(root, bridge)) { directory =>
        Files.move(ancestor, temp.resolve("old-ancestor"))
        Files.createSymbolicLink(ancestor, outside.getParent)
        intercept[IOException](directory.createFile(name("new")))
        assert(!Files.exists(outside.resolve("new")))
      }
    }
  }

  test("an open file remains pinned after leaf replacement and parent/root renames") {
    fixture { temp =>
      val root = Files.createDirectory(temp.resolve("root"))
      val parent = Files.createDirectory(root.resolve("parent"))
      val sentinel = Files.writeString(temp.resolve("sentinel"), "untouched")
      Using.resource(ConfinedDirectory.open(root, bridge)) { directory =>
        Using.resource(directory.createFile(name("parent/file"))) { file =>
          Files.move(parent.resolve("file"), parent.resolve("original"))
          Files.createSymbolicLink(parent.resolve("file"), sentinel)
          Files.move(parent, root.resolve("old-parent"))
          Files.move(root, temp.resolve("old-root"))
          Files.createDirectory(root)
          file.write(0, bytes("pinned"))
          file.forceFile()
          assertEquals(file.read(0, 20).toVector, bytes("pinned").toVector)
          assertEquals(Files.readString(temp.resolve("old-root/old-parent/original")), "pinned")
          assertEquals(Files.readString(sentinel), "untouched")
          intercept[RootReplaced](directory.createFile(name("other")))
        }
      }
    }
  }

  test("descriptor-relative directory rename supports staging to live but cannot fsync commit") {
    fixture { temp =>
      val root = Files.createDirectory(temp.resolve("root"))
      Files.createDirectories(root.resolve("staging/id/tree"))
      Files.createDirectory(root.resolve("live"))
      Using.resource(ConfinedDirectory.open(root, bridge)) { directory =>
        Using.resource(directory.createFile(name("staging/id/tree/payload"))) { file =>
          file.write(0, bytes("payload"))
          file.forceFile()
        }
        directory.move(name("staging/id/tree"), name("live/id"))
        assert(!Files.exists(root.resolve("staging/id/tree")))
        assertEquals(Files.readString(root.resolve("live/id/payload")), "payload")
        directory.forceDirectory(name("live/id"))
        directory.forceDirectory(name("live"))
        directory.forceRootDirectory()
      }
    }
  }

  test("rename cannot traverse destination parent symlink; symlink source is moved, not followed") {
    fixture { temp =>
      val root = Files.createDirectory(temp.resolve("root"))
      val outside = Files.createDirectory(temp.resolve("outside"))
      val sentinel = Files.writeString(outside.resolve("sentinel"), "untouched")
      Files.createSymbolicLink(root.resolve("escape"), outside)
      Files.createSymbolicLink(root.resolve("link"), sentinel)
      Using.resource(ConfinedDirectory.open(root, bridge)) { directory =>
        intercept[IOException](directory.move(name("link"), name("escape/moved")))
        directory.move(name("link"), name("moved-link"))
        assert(Files.isSymbolicLink(root.resolve("moved-link")))
        assertEquals(Files.readString(sentinel), "untouched")
        assert(!Files.exists(outside.resolve("moved")))
      }
    }
  }

  test("cleanup unlinks symlinks and never descends into their targets") {
    fixture { temp =>
      val root = Files.createDirectory(temp.resolve("root"))
      val tree = Files.createDirectories(root.resolve("tree/nested"))
      val outside = Files.createDirectory(temp.resolve("outside"))
      val sentinel = Files.writeString(outside.resolve("sentinel"), "untouched")
      Files.writeString(tree.resolve("file"), "inside")
      Files.createSymbolicLink(tree.resolve("escape"), outside)
      Files.createSymbolicLink(tree.resolve("cycle"), root.resolve("tree"))
      Using.resource(ConfinedDirectory.open(root, bridge)) { directory =>
        directory.removeTree(name("tree"), 10000, 64)
        assert(!Files.exists(root.resolve("tree")))
        assertEquals(Files.readString(sentinel), "untouched")
        Files.createSymbolicLink(root.resolve("link"), outside)
        directory.removeTree(name("link"), 10000, 64)
        assert(!Files.exists(root.resolve("link"), LinkOption.NOFOLLOW_LINKS))
        assertEquals(Files.readString(sentinel), "untouched")
      }
    }
  }

  test("cleanup bounds abort explicitly without claiming completion") {
    fixture { temp =>
      val root = Files.createDirectory(temp.resolve("root"))
      Files.createDirectories(root.resolve("tree/child/grandchild"))
      Using.resource(ConfinedDirectory.open(root, bridge)) { directory =>
        intercept[IOException](directory.removeTree(name("tree"), maxEntries = 10000, maxDepth = 1))
        assert(Files.exists(root.resolve("tree/child/grandchild")))
        intercept[IOException](directory.removeTree(name("tree"), maxEntries = 1, maxDepth = 64))
        assert(Files.exists(root.resolve("tree")))
      }
    }
  }

  test("cleanup exact inclusive entry/depth bounds succeed") {
    fixture { temp =>
      val root = Files.createDirectory(temp.resolve("root"))
      Files.writeString(root.resolve("leaf"), "inside")
      Files.createDirectories(root.resolve("tree/child"))
      Files.writeString(root.resolve("tree/child/file"), "inside")
      Using.resource(ConfinedDirectory.open(root, bridge)) { directory =>
        directory.removeTree(name("leaf"), 1, 1)
        directory.removeTree(name("tree"), 3, 3)
        Using.resource(Files.list(root))(entries => assertEquals(entries.count(), 0L))
      }
    }
  }

  test("root close refuses live pinned handles and retains claim after unlink and root rename") {
    fixture { temp =>
      val root = Files.createDirectory(temp.resolve("root"))
      val directory = ConfinedDirectory.open(root, bridge)
      try
        Using.resource(directory.createFile(name("file"))) { file =>
          directory.deleteFile(name("file"))
          intercept[OpenFileHandles](directory.close())
          intercept[RootAlreadyClaimed](ConfinedDirectory.open(root, bridge))
          Files.move(root, temp.resolve("renamed"))
          intercept[RootAlreadyClaimed](ConfinedDirectory.open(temp.resolve("renamed"), bridge))
          file.write(0, bytes("unlinked"))
          file.forceFile()
          assertEquals(file.read(0, 100).toVector, bytes("unlinked").toVector)
        }
      finally directory.close()
      Using.resource(ConfinedDirectory.open(temp.resolve("renamed"), bridge))(_.forceRootDirectory())
    }
  }

  test("raw first-adoption inventory binds directories and hashes without UTF8 name loss") {
    fixture { temp =>
      Files.createDirectory(temp.resolve("資料"))
      Files.writeString(temp.resolve("資料/file"),"payload")
      val fd = bridge.openRoot(temp.toString.getBytes(UTF_8))
      try
        val file = bridge.createFile(fd, Array('x'.toByte,0xff.toByte))
        try bridge.write(file,0L,bytes("raw")) finally bridge.close(file)
      finally bridge.close(fd)
      Using.resource(ConfinedDirectory.open(temp,bridge)) { directory =>
        val entries=directory.inventory(4,3,10)
        assertEquals(entries.size,4)
        assertEquals(entries.head,RawInventoryEntry("",true,0L,""))
        assertEquals(entries.find(_.pathHex=="78ff").map(_.size),Some(3L))
        assertEquals(entries.find(_.pathHex=="78ff").map(_.sha256),Some(java.security.MessageDigest.getInstance("SHA-256").digest(bytes("raw")).map(b => f"${b & 255}%02x").mkString))
        intercept[IOException](directory.inventory(3,3,10))
        intercept[IOException](directory.inventory(4,3,9))
        intercept[IOException](directory.inventory(4,2,10))
        Files.createSymbolicLink(temp.resolve("link"),temp.resolve("資料/file"))
        intercept[IOException](directory.inventory(5,3,10))
      }
    }
  }

  test("metadata and worker lease retains physical claim without an open file") {
    fixture { temp =>
      val root = Files.createDirectory(temp.resolve("root"))
      val directory = ConfinedDirectory.open(root, bridge)
      val lease = directory.lease()
      try
        lease.validate()
        assertEquals(lease.run(17), 17)
        intercept[OpenRootLeases](directory.close())
        intercept[RootAlreadyClaimed](ConfinedDirectory.open(root, bridge))
        Files.move(root, temp.resolve("renamed"))
        intercept[RootAlreadyClaimed](ConfinedDirectory.open(temp.resolve("renamed"), bridge))
        var touched = false
        intercept[IOException](lease.run { touched = true })
        assert(!touched, "root validation must precede DB effects")
      finally
        lease.close()
        lease.close()
        directory.close()
      intercept[java.nio.channels.ClosedChannelException](lease.run(1))
      Using.resource(ConfinedDirectory.open(temp.resolve("renamed"), bridge))(_.forceRootDirectory())
    }
  }

  // The lease's two kinds. Their scenarios have threads of their own, and none of them asserts by letting time pass:
  // a thread hands over through a latch, and "it waits" is the thread's state, read, not a pause that is assumed.

  /** Seconds a scenario waits for a hand-over before it fails. A hand-over that comes is taken at once; the bound
    * only ends a scenario whose lease is wrong with a failure, where it would hang otherwise. Three of them, the
    * longest a scenario lasts, are less than the 30 seconds MUnit gives a case, so that the failure is the scenario's.
    */
  private val handOver = 9L

  private def reached(latch: CountDownLatch, what: String): Unit =
    assert(latch.await(handOver, TimeUnit.SECONDS), s"not reached: $what")
  /** A body that is kept inside waits for its release longer than a hand-over is waited for: a scenario whose lease
    * is wrong then fails with what did not happen, not with the body that gave up being held.
    */
  private def held(latch: CountDownLatch, what: String): Unit =
    assert(latch.await(2 * handOver, TimeUnit.SECONDS), s"not reached: $what")

  /** A thread of a scenario. A daemon: one that a wrong lease holds for ever does not keep the process. */
  private final class Actor(label: String, work: () => Unit, make: (Runnable, String) => Thread):
    @volatile private var failure: Option[Throwable] = None
    private val thread = make(() => try work() catch case error: Throwable => failure = Some(error), label)
    thread.setDaemon(true)
    thread.start()
    private def failed(): Unit = failure.foreach(error => throw new AssertionError(s"failed: $label", error))
    /** The thread has ended; what it failed with, if it did. */
    def result(seconds: Long): Option[Throwable] =
      thread.join(TimeUnit.SECONDS.toMillis(seconds))
      assert(!thread.isAlive, s"not ended: $label")
      failure
    /** The thread has ended, and without a failure. */
    def ended(): Unit =
      result(handOver)
      failed()
    def interrupt(): Unit = thread.interrupt()
    /** Interrupts the thread and returns once the thread has taken the interrupt in its wait and waits again: its
      * interrupt status, which this call set, is clear, as only a wait that throws makes it, and its state is
      * `WAITING`. Read, as in `waits`: until then a notification could still let that wait return with the
      * interrupt pending.
      */
    def interruptedInItsWait(): Unit =
      thread.interrupt()
      val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(handOver)
      while thread.isInterrupted || thread.getState != Thread.State.WAITING do
        if thread.getState == Thread.State.TERMINATED then
          failed()
          throw new AssertionError(s"ended where it had to wait: $label")
        assert(System.nanoTime() < deadline, s"not interrupted in its wait: $label")
        Thread.`yield`()
    /** The thread waits for another one: blocked at a monitor, or waiting for a signal without a bound (a hand-over
      * of the scenario's own is a wait with one, and is not taken for it).
      */
    def waits(): Unit =
      val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(handOver)
      while
        val state = thread.getState
        if state == Thread.State.TERMINATED then
          failed()
          throw new AssertionError(s"ended where it had to wait: $label")
        state != Thread.State.BLOCKED && state != Thread.State.WAITING
      do
        assert(System.nanoTime() < deadline, s"not waiting: $label")
        Thread.`yield`()

  private def actor(label: String)(work: => Unit): Actor = new Actor(label, () => work, new Thread(_, _))
  /** Threads that are equal to each other, and whose hash a body can change: an entrant of a lease is the thread
    * itself all the same.
    */
  private final class Alike(work: Runnable, label: String) extends Thread(work, label):
    @volatile var hash = 1
    override def hashCode: Int = hash
    override def equals(other: Any): Boolean = other.isInstanceOf[Alike]
  private def alike(label: String)(work: => Unit): Actor = new Actor(label, () => work, new Alike(_, _))
  /** A closer's thread with an `interrupt` of its own: when the thread calls it on itself, as a close does that
    * restores an interrupt, it first does what the scenario gives it.
    */
  private final class Restoring(work: Runnable, label: String, restore: () => Unit) extends Thread(work, label):
    override def interrupt(): Unit =
      if Thread.currentThread() eq this then restore()
      super.interrupt()
  private def restoring(label: String, restore: () => Unit)(work: => Unit): Actor =
    new Actor(label, () => work, new Restoring(_, _, restore))
  /** A scenario of the lease runs on a thread of its own, which its case waits for with a bound longer than any
    * wait inside it: whatever a wrong lease blocks, and wherever, the case fails and the cases after it run.
    */
  private def leaseTest(label: String)(body: => Unit): Unit =
    test(label)(actor(label)(body).result(3 * handOver).foreach(throw _))
  private def closes(lease: RootLease): Unit = actor("a close")(lease.close()).ended()
  private def named(kind: RootLeaseKind): String = kind match
    case RootLeaseKind.Exclusive => "exclusive"
    case RootLeaseKind.Shared => "shared"

  Vector(RootLeaseKind.Exclusive, RootLeaseKind.Shared).foreach { kind =>
    // What "metadata and worker lease retains physical claim without an open file" holds, for a lease of each kind.
    leaseTest(s"${named(kind)} lease retains physical claim without an open file") {
      fixture { temp =>
        val root = Files.createDirectory(temp.resolve("root"))
        val directory = ConfinedDirectory.open(root, bridge)
        val lease = directory.lease(kind)
        try
          assertEquals(lease.kind, kind)
          lease.validate()
          assertEquals(lease.run(17), 17)
          intercept[OpenRootLeases](directory.close())
          intercept[RootAlreadyClaimed](ConfinedDirectory.open(root, bridge))
          Files.move(root, temp.resolve("renamed"))
          intercept[RootAlreadyClaimed](ConfinedDirectory.open(temp.resolve("renamed"), bridge))
          var touched = false
          intercept[IOException](lease.run { touched = true })
          assert(!touched, "root validation must precede DB effects")
        finally
          lease.close()
          lease.close()
          directory.close()
        intercept[ClosedChannelException](lease.run(1))
        Using.resource(ConfinedDirectory.open(temp.resolve("renamed"), bridge))(_.forceRootDirectory())
      }
    }

    leaseTest(s"${named(kind)} lease: a body enters again, also while a close waits for it; then the body ends, then the close returns") {
      fixture { temp =>
        val directory = ConfinedDirectory.open(temp, bridge)
        val lease = directory.lease(kind)
        val events = new ConcurrentLinkedQueue[String]
        val inside, closeWaits = new CountDownLatch(1)
        try
          // A body that fails has left the lease: the close below would not return otherwise.
          assertEquals(intercept[IllegalStateException](lease.run(throw new IllegalStateException("body"))).getMessage, "body")
          val body = actor("the body") {
            lease.run {
              assertEquals(lease.run(lease.run(16) + 1), 17)
              lease.validate()
              // A second entry that fails leaves the body inside: the close below waits all the same.
              intercept[IllegalStateException](lease.run(throw new IllegalStateException("second entry")))
              inside.countDown()
              held(closeWaits, "a close waits for the body")
              events.add(lease.run("entered while the close waits"))
              events.add("the body ended")
            }
          }
          reached(inside, "the body is inside")
          val close = actor("the close") { lease.close(); events.add("the close returned") }
          close.waits()
          closeWaits.countDown()
          body.ended()
          close.ended()
          assertEquals(events.asScala.toVector, Vector("entered while the close waits", "the body ended", "the close returned"))
          intercept[ClosedChannelException](lease.run(1))
          directory.close()
        finally closeWaits.countDown()
      }
    }

    leaseTest(s"${named(kind)} lease: a replaced root refuses the next body before it runs, and a body inside at its next entry and directory operation") {
      fixture { temp =>
        val root = Files.createDirectory(temp.resolve("root"))
        val directory = ConfinedDirectory.open(root, bridge)
        val lease = directory.lease(kind)
        val ran = new ConcurrentLinkedQueue[String]
        val inside, replaced = new CountDownLatch(1)
        try
          val body = actor("the body inside") {
            lease.run {
              inside.countDown()
              held(replaced, "the root is replaced")
              intercept[RootReplaced](lease.run(ran.add("the second entry")))
              intercept[RootReplaced](lease.validate())
              intercept[RootReplaced](directory.createFile(name("new")))
              intercept[RootReplaced](directory.removeTree(name("sentinel"), 10000, 64))
            }
          }
          reached(inside, "the body is inside")
          Files.move(root, temp.resolve("old-root"))
          Files.createDirectory(root)
          Files.writeString(root.resolve("sentinel"), "untouched")
          val next = actor("the next body")(intercept[RootReplaced](lease.run(ran.add("the next body"))))
          // Refused beside the body inside where the lease is shared; after it where the lease is exclusive.
          kind match
            case RootLeaseKind.Shared => next.ended()
            case RootLeaseKind.Exclusive => next.waits()
          replaced.countDown()
          body.ended()
          next.ended()
          assertEquals(ran.asScala.toVector, Vector.empty)
          assertEquals(Files.readString(root.resolve("sentinel")), "untouched")
          assert(!Files.exists(root.resolve("new")))
          // The claim stays on the root that was opened, and a failed validation has left the lease: with the
          // root put back a body runs, and the close returns.
          intercept[OpenRootLeases](directory.close())
          Files.delete(root.resolve("sentinel"))
          Files.delete(root)
          Files.move(temp.resolve("old-root"), root)
          assertEquals(lease.run(17), 17)
          closes(lease)
          directory.close()
        finally replaced.countDown()
      }
    }
  }

  leaseTest("exclusive lease: a second body and another thread's directory operation wait while the first body is inside") {
    fixture { temp =>
      val directory = ConfinedDirectory.open(temp, bridge)
      val lease = directory.lease()
      assertEquals(lease.kind, RootLeaseKind.Exclusive)
      val events = new ConcurrentLinkedQueue[String]
      val inside, release = new CountDownLatch(1)
      try
        val first = actor("the first body") {
          lease.run { inside.countDown(); held(release, "the first body is let go"); events.add("the first body ended") }
        }
        reached(inside, "the first body is inside")
        val second = actor("the second body")(lease.run(events.add("the second body was entered")))
        second.waits()
        val operation = actor("another thread's directory operation")(directory.createDirectory(name("made")))
        operation.waits()
        assertEquals(events.asScala.toVector, Vector.empty)
        assert(!Files.exists(temp.resolve("made")))
        release.countDown()
        first.ended()
        second.ended()
        operation.ended()
        assertEquals(events.asScala.toVector, Vector("the first body ended", "the second body was entered"))
        assert(Files.isDirectory(temp.resolve("made")))
        closes(lease)
        directory.close()
      finally release.countDown()
    }
  }

  leaseTest("exclusive lease: a body is not entered while a directory operation is held") {
    fixture { temp =>
      val directory = ConfinedDirectory.open(temp, bridge)
      val lease = directory.lease(RootLeaseKind.Exclusive)
      val entered = new CountDownLatch(1)
      // The directory's own monitor: what every directory operation holds for as long as it lasts.
      val body = directory.synchronized {
        val body = actor("a body asked for while a directory operation is held")(lease.run(entered.countDown()))
        body.waits()
        assertEquals(entered.getCount, 1L)
        body
      }
      body.ended()
      assertEquals(entered.getCount, 0L)
      closes(lease)
      directory.close()
    }
  }

  leaseTest("shared lease: a second body is entered and ends, and another thread's directory operation is made, while the first body is inside") {
    fixture { temp =>
      val directory = ConfinedDirectory.open(temp, bridge)
      val lease = directory.lease(RootLeaseKind.Shared)
      val inside, release = new CountDownLatch(1)
      try
        val first = actor("the first body")(lease.run { inside.countDown(); held(release, "the first body is let go") })
        reached(inside, "the first body is inside")
        actor("a second body, entered while the first is inside")(assertEquals(lease.run(17), 17)).ended()
        actor("another thread's directory operation, made while the first body is inside")(directory.createDirectory(name("made"))).ended()
        assert(Files.isDirectory(temp.resolve("made")))
        release.countDown()
        first.ended()
        closes(lease)
        directory.close()
      finally release.countDown()
    }
  }

  leaseTest("shared lease: a body is entered and ends while a directory operation is held; its own directory operation waits") {
    fixture { temp =>
      val directory = ConfinedDirectory.open(temp, bridge)
      val lease = directory.lease(RootLeaseKind.Shared)
      // The directory's own monitor: what every directory operation holds for as long as it lasts.
      val operation = directory.synchronized {
        actor("a body, entered while a directory operation is held")(assertEquals(lease.run(17), 17)).ended()
        val operation = actor("a body's directory operation")(lease.run(directory.createDirectory(name("made"))))
        operation.waits()
        assert(!Files.exists(temp.resolve("made")))
        operation
      }
      operation.ended()
      assert(Files.isDirectory(temp.resolve("made")))
      closes(lease)
      directory.close()
    }
  }

  leaseTest("shared lease: close returns only after every body in progress has ended; a body asked for meanwhile or after it is refused") {
    fixture { temp =>
      val directory = ConfinedDirectory.open(temp, bridge)
      val lease = directory.lease(RootLeaseKind.Shared)
      val events = new ConcurrentLinkedQueue[String]
      val inside = new CountDownLatch(2)
      val releaseFirst, releaseSecond = new CountDownLatch(1)
      def body(label: String, release: CountDownLatch): Actor = actor(label) {
        lease.run {
          inside.countDown()
          held(release, s"$label is let go")
          // Asked from inside a body, a close could never return: it is refused, and the body is inside as before.
          intercept[IllegalStateException](lease.close())
          events.add(s"$label ended")
        }
      }
      try
        val first = body("the first body", releaseFirst)
        val second = body("the second body", releaseSecond)
        reached(inside, "both bodies are inside")
        val close = actor("the close") {
          lease.close()
          events.add(if Thread.interrupted() then "the close returned, its interrupt kept" else "the close returned")
        }
        close.waits()
        // An interrupt does not end the close's wait, as it would not end the wait for a monitor: the close
        // is seen to wait again below, and returns after the bodies.
        close.interrupt()
        // Refused at once: an entry does not wait for the close, which waits for the bodies.
        intercept[ClosedChannelException](lease.run(1))
        intercept[OpenRootLeases](directory.close())
        releaseFirst.countDown()
        first.ended()
        close.waits()
        assertEquals(events.asScala.toVector, Vector("the first body ended"))
        intercept[OpenRootLeases](directory.close())
        releaseSecond.countDown()
        second.ended()
        close.ended()
        assertEquals(events.asScala.toVector,
          Vector("the first body ended", "the second body ended", "the close returned, its interrupt kept"))
        intercept[ClosedChannelException](lease.run(1))
        closes(lease)
        directory.close()
      finally
        releaseFirst.countDown()
        releaseSecond.countDown()
    }
  }

  leaseTest("shared lease: of two threads that are equal to each other the one inside enters again while a close waits, and the other is refused") {
    fixture { temp =>
      val directory = ConfinedDirectory.open(temp, bridge)
      val lease = directory.lease(RootLeaseKind.Shared)
      val events = new ConcurrentLinkedQueue[String]
      val inside, closeWaits = new CountDownLatch(1)
      try
        val body = alike("the thread inside") {
          lease.run {
            // From here on its hash is another one: the lease finds its entrant again all the same.
            Thread.currentThread().asInstanceOf[Alike].hash = 2
            inside.countDown()
            held(closeWaits, "a close waits for the body")
            events.add(lease.run("entered while the close waits"))
            events.add("the body ended")
          }
        }
        reached(inside, "the body is inside")
        val close = actor("the close") { lease.close(); events.add("the close returned") }
        close.waits()
        // Equal to the thread inside, with the hash that thread came in with, and another thread: not a re-entry.
        alike("a thread equal to the one inside") {
          intercept[ClosedChannelException](lease.run(events.add("the equal thread was entered")))
        }.ended()
        closeWaits.countDown()
        body.ended()
        close.ended()
        assertEquals(events.asScala.toVector, Vector("entered while the close waits", "the body ended", "the close returned"))
        directory.close()
      finally closeWaits.countDown()
    }
  }

  leaseTest("shared lease: a close asked with the directory's monitor held is refused; it does not wait for a body that needs that monitor") {
    fixture { temp =>
      val directory = ConfinedDirectory.open(temp, bridge)
      val exclusive = directory.lease()
      val shared = directory.lease(RootLeaseKind.Shared)
      val inside, refused = new CountDownLatch(1)
      try
        val body = actor("the body of the shared lease") {
          shared.run {
            inside.countDown()
            held(refused, "the close is refused")
            // Behind a closer that waited for this body with the monitor held, this would wait for ever.
            directory.forceRootDirectory()
          }
        }
        reached(inside, "the body is inside")
        // A body of an exclusive lease of the same directory holds the directory's monitor.
        actor("a close asked from inside a body of the exclusive lease") {
          exclusive.run(intercept[IllegalStateException](shared.close()))
        }.ended()
        directory.synchronized(intercept[IllegalStateException](shared.close()))
        refused.countDown()
        body.ended()
        // Refused with no body in progress as well: the caller's order fails every time, not by a race. And the
        // refusals changed nothing: a body runs, and a close asked without the monitor returns.
        directory.synchronized(intercept[IllegalStateException](shared.close()))
        assertEquals(shared.run(17), 17)
        closes(shared)
        intercept[ClosedChannelException](shared.run(1))
        closes(exclusive)
        directory.close()
      finally refused.countDown()
    }
  }

  leaseTest("shared lease: an interrupted close restores the interrupt after it has given the count back and left the lease: a thread whose interrupt needs the directory's monitor does not hold a body's entry") {
    fixture { temp =>
      val directory = ConfinedDirectory.open(temp, bridge)
      val exclusive = directory.lease()
      val shared = directory.lease(RootLeaseKind.Shared)
      val events = new ConcurrentLinkedQueue[String]
      val inside, release, restores, exclusiveInside = new CountDownLatch(1)
      try
        val body = actor("the body of the shared lease")(shared.run { inside.countDown(); held(release, "the body is let go") })
        reached(inside, "the body is inside")
        // The closer's own interrupt waits until a body of the exclusive lease holds the directory's monitor,
        // then asks for a directory operation.
        val close = restoring("the close", () => {
          restores.countDown()
          held(exclusiveInside, "a body of the exclusive lease is inside")
          directory.forceRootDirectory()
          events.add("the closer's interrupt had the directory")
        }) {
          shared.close()
          events.add(if Thread.interrupted() then "the close returned, its interrupt kept" else "the close returned")
        }
        close.waits()
        // The body stays inside until the close's wait has thrown: let go at once, its notification could let
        // that wait return with the interrupt pending, and a close has nothing to restore then.
        close.interruptedInItsWait()
        release.countDown()
        body.ended()
        reached(restores, "the close restores its interrupt")
        // Inside the directory's monitor, this body asks the shared lease for an entry. A closer that restored
        // its interrupt with the lease's monitor held would wait for this body, which would wait for it.
        actor("the body of the exclusive lease") {
          exclusive.run {
            exclusiveInside.countDown()
            intercept[ClosedChannelException](shared.run(events.add("a body of the closed lease was entered")))
            events.add("the body of the exclusive lease ended")
          }
        }.ended()
        close.ended()
        assertEquals(events.asScala.toVector, Vector("the body of the exclusive lease ended",
          "the closer's interrupt had the directory", "the close returned, its interrupt kept"))
        closes(exclusive)
        directory.close()
      finally
        release.countDown()
        exclusiveInside.countDown()
    }
  }

  leaseTest("shared lease: an interrupted close whose thread's interrupt throws has closed the lease and given the count back all the same") {
    fixture { temp =>
      val directory = ConfinedDirectory.open(temp, bridge)
      val lease = directory.lease(RootLeaseKind.Shared)
      val inside, release = new CountDownLatch(1)
      try
        val body = actor("the body")(lease.run { inside.countDown(); held(release, "the body is let go") })
        reached(inside, "the body is inside")
        val close = restoring("the close", () => throw new UnsupportedOperationException("interrupt")) {
          assertEquals(intercept[UnsupportedOperationException](lease.close()).getMessage, "interrupt")
        }
        close.waits()
        // As above: the body is let go only when the close's wait has thrown.
        close.interruptedInItsWait()
        release.countDown()
        body.ended()
        close.ended()
        intercept[ClosedChannelException](lease.run(1))
        // The count is back: the directory closes. Left with the closer's failure, it would refuse for ever.
        directory.close()
      finally release.countDown()
    }
  }

  test("strict bounded publication topology and raw orphan cleanup") {
    fixture { temp =>
      Files.createDirectories(temp.resolve("tree/資料"))
      Files.writeString(temp.resolve("tree/資料/file"), "payload")
      Using.resource(ConfinedDirectory.open(temp, bridge)) { directory =>
        val entries = directory.tree(name("tree"), 2, 2)
        assertEquals(entries.map(e => (e.name.value,e.directory)).toSet, Set(("資料",true),("資料/file",false)))
        intercept[IOException](directory.tree(name("tree"), 1, 2))
        Files.createSymbolicLink(temp.resolve("tree/link"), temp.resolve("tree/資料/file"))
        intercept[IOException](directory.tree(name("tree"), 3, 3))
        val fd = bridge.openRoot(temp.resolve("tree").toString.getBytes(UTF_8))
        try
          val file = bridge.createFile(fd, Array('x'.toByte, 0xff.toByte))
          bridge.close(file)
        finally bridge.close(fd)
        assertEquals(directory.cleanupChildren(name("tree"), Set("資料"), 10, 10), 2)
        assertEquals(Files.readString(temp.resolve("tree/資料/file")), "payload")
        assertEquals(directory.cleanupChildren(name("tree"), Set.empty, 10, 10), 1)
      }
    }
  }

  test("close is idempotent; closed directory and file reject IO") {
    fixture { temp =>
      val directory = ConfinedDirectory.open(temp, bridge)
      val file = directory.createFile(name("file"))
      file.close()
      file.close()
      intercept[java.nio.channels.ClosedChannelException](file.read(0, 1))
      intercept[java.nio.channels.ClosedChannelException](file.read(0, 0))
      intercept[java.nio.channels.ClosedChannelException](file.write(0, bytes("x")))
      intercept[java.nio.channels.ClosedChannelException](file.write(0, Array.emptyByteArray))
      intercept[java.nio.channels.ClosedChannelException](file.forceFile())
      // Churn native descriptors: the closed handle must not touch a reused fd.
      Using.resource(directory.createFile(name("replacement"))) { replacement =>
        replacement.write(0, bytes("retained"))
        intercept[java.nio.channels.ClosedChannelException](file.write(0, bytes("wrong")))
        intercept[java.nio.channels.ClosedChannelException](file.truncate(0))
        intercept[java.nio.channels.ClosedChannelException](file.size())
        assertEquals(replacement.read(0, 100).toVector, bytes("retained").toVector)
      }
      directory.close()
      directory.close()
      intercept[java.nio.channels.ClosedChannelException](directory.createFile(name("other")))
    }
  }

  test("mkdirat and existing regular-file handles support Unicode and readonly access") {
    fixture { temp =>
      Using.resource(ConfinedDirectory.open(temp, bridge)) { directory =>
        directory.createDirectory(name("資料"))
        directory.createDirectory(name("資料/nested"))
        intercept[FileAlreadyExistsException](directory.createDirectory(name("資料")))
        intercept[NoSuchFileException](directory.createDirectory(name("absent/child")))
        Using.resource(directory.createFile(name("資料/nested/馬💩")))(_.write(0, bytes("original")))
        Using.resource(directory.openExistingFile(name("資料/nested/馬💩"), ExistingFileAccess.ReadWrite)) { file =>
          file.write(0, bytes("replaced"))
          file.forceFile()
        }
        Using.resource(directory.openExistingFile(name("資料/nested/馬💩"), ExistingFileAccess.ReadOnly)) { file =>
          assertEquals(file.read(0, 100).toVector, bytes("replaced").toVector)
          intercept[IOException](file.write(0, bytes("forbidden")))
        }
        directory.forceDirectory(name("資料/nested"))
        directory.forceDirectory(name("資料"))
        directory.forceRootDirectory()
      }
    }
  }

  test("existing opens reject symlinks, directories and FIFO without blocking") {
    fixture { temp =>
      val sentinel = Files.writeString(temp.resolve("sentinel"), "untouched")
      Files.createDirectory(temp.resolve("directory"))
      Files.createSymbolicLink(temp.resolve("link"), sentinel)
      val mkfifo = new ProcessBuilder("mkfifo", temp.resolve("fifo").toString).start()
      try
        assert(mkfifo.waitFor(10, java.util.concurrent.TimeUnit.SECONDS), "mkfifo deadline")
        assertEquals(mkfifo.exitValue(), 0)
      finally ProbeChildren.stop(mkfifo)
      // A broken FIFO open must fail by deadline, not hang this test process.
      Vector("link", "directory", "fifo").foreach { leaf =>
        assertEquals(ProbeChildren.rejectExisting(childCommand, temp, leaf), 0)
      }
      assertEquals(Files.readString(sentinel), "untouched")
    }
  }

  test("existing device inode is rejected without an IO open") {
    // /dev/null is an actual character inode, not a symlink fixture. No device reads/writes.
    assertEquals(ProbeChildren.rejectExisting(childCommand, Path.of("/dev"), "null"), 0)
  }

  test("existing handles stay pinned when their name becomes a symlink") {
    fixture { temp =>
      Files.writeString(temp.resolve("file"), "original")
      val sentinel = Files.writeString(temp.resolve("sentinel"), "untouched")
      Using.resource(ConfinedDirectory.open(temp, bridge)) { directory =>
        Using.resource(directory.openExistingFile(name("file"), ExistingFileAccess.ReadWrite)) { file =>
          Files.move(temp.resolve("file"), temp.resolve("old"))
          Files.createSymbolicLink(temp.resolve("file"), sentinel)
          file.write(0, bytes("retained"))
          file.forceFile()
          assertEquals(file.read(0, 100).toVector, bytes("retained").toVector)
          assertEquals(Files.readString(temp.resolve("old")), "retained")
          assertEquals(Files.readString(sentinel), "untouched")
        }
      }
    }
  }

  test("cleanup retains raw invalid-UTF8 names and rejects oversized batches") {
    fixture { temp =>
      val tree = Files.createDirectory(temp.resolve("tree"))
      Using.resource(ConfinedDirectory.open(temp, bridge)) { directory =>
        // Raw native setup only: public string names deliberately cannot express this name.
        val fd = bridge.openRoot(tree.toString.getBytes(UTF_8))
        try
          val file = bridge.createFile(fd, Array('x'.toByte, 0xff.toByte))
          bridge.close(file)
        finally bridge.close(fd)
        directory.removeTree(name("tree"), 2, 2)
        assert(!Files.exists(tree))
        Files.createDirectory(tree)
        (1 to 8).foreach(i => Files.writeString(tree.resolve(s"file$i"), "data"))
        intercept[IOException](directory.removeTree(name("tree"), 2, 4))
        assert(Files.exists(tree))
        directory.removeTree(name("tree"), 9, 2)
      }
    }
  }

  test("root inode flock excludes an independent descriptor without a namespace claim") {
    fixture { temp =>
      val root = Files.createDirectory(temp.resolve("root"))
      val fd = bridge.openRoot(root.toString.getBytes(UTF_8))
      try
        bridge.lockRoot(fd)
        intercept[RootLocked](ConfinedDirectory.open(root, bridge))
      finally bridge.close(fd)
      Using.resource(ConfinedDirectory.open(root, bridge))(_.forceRootDirectory())
    }
  }

  test("filesystem observation is descriptor-derived and stable across directory contents") {
    fixture { temp =>
      Using.resource(ConfinedDirectory.open(temp, bridge)) { directory =>
        val observed = directory.filesystemIdentity
        assert(observed.kind != 0 && observed.deviceMajor >= 0 && observed.deviceMinor >= 0)
        directory.createDirectory(name("new"))
        assertEquals(directory.filesystemIdentity,observed)
      }
    }
  }

  test("atomic no-replace rename cannot overwrite an existing marker or symlink") {
    fixture { temp =>
      val outside = Files.writeString(temp.resolve("sentinel"),"untouched")
      val root = Files.createDirectory(temp.resolve("root"))
      Using.resource(ConfinedDirectory.open(root, bridge)) { directory =>
        Using.resource(directory.createFile(name("prepared")))(_.write(0,bytes("new-marker")))
        Files.createSymbolicLink(root.resolve("marker"),outside)
        intercept[FileAlreadyExistsException](directory.moveNew(name("prepared"),name("marker")))
        assertEquals(Files.readString(outside),"untouched")
        directory.deleteFile(name("marker"))
        directory.moveNew(name("prepared"),name("marker"))
        directory.forceRootDirectory()
        assert(!Files.exists(root.resolve("prepared")))
        assertEquals(Files.readString(root.resolve("marker")),"new-marker")
      }
    }
  }

  test("kernel claims contend across processes, inode rename aliases, and failed root close") {
    fixture { temp =>
      val root = Files.createDirectory(temp.resolve("root"))
      val renamed = temp.resolve("renamed")
      val directory = ConfinedDirectory.open(root, bridge)
      try
        Using.resource(directory.createFile(name("file"))) { file =>
          assertEquals(ProbeChildren.exit(childCommand, "--try-root", root), 3)
          intercept[OpenFileHandles](directory.close())
          assertEquals(ProbeChildren.exit(childCommand, "--try-root", root), 3)
          Files.move(root, renamed)
          assertEquals(ProbeChildren.exit(childCommand, "--try-root", renamed), 3)
          file.write(0, bytes("still-owned"))
        }
      finally directory.close()
      assertEquals(ProbeChildren.exit(childCommand, "--try-root", renamed), 0)
    }
  }

  test("kernel claims release after owning process is killed, without lockfile cleanup") {
    fixture { temp =>
      val root = Files.createDirectory(temp.resolve("root"))
      val child = ProbeChildren.start(childCommand, "--hold-root", root)
      try
        ProbeChildren.ready(child)
        intercept[RootAlreadyClaimed](ConfinedDirectory.open(root, bridge))
        Using.resource(Files.list(root))(entries => assertEquals(entries.count(), 0L))
      finally ProbeChildren.stop(child)
      Using.resource(ConfinedDirectory.open(root, bridge))(_.forceRootDirectory())
    }
  }

  test("errno mapping is stable and never includes user-controlled paths") {
    fixture { temp =>
      Using.resource(ConfinedDirectory.open(temp, bridge)) { directory =>
        val secret = "not-for-errors-馬"
        val missing = intercept[NoSuchFileException](directory.openExistingFile(name(secret), ExistingFileAccess.ReadOnly))
        assert(!missing.toString.contains(secret))
        assert(!missing.toString.contains(temp.toString))
        directory.createDirectory(name("dir"))
        val exists = intercept[FileAlreadyExistsException](directory.createDirectory(name("dir")))
        assertEquals(exists.getFile, "storage entry")
      }
    }
  }

  test("raw invalid-UTF8 root Path cannot silently select a Unicode replacement sibling") {
    fixture { temp =>
      val replacement = Files.createDirectory(temp.resolve("root-\ufffd"))
      val fd = bridge.openRoot(temp.toString.getBytes(UTF_8))
      try bridge.mkdir(fd, bytes("root-") ++ Array(0xff.toByte))
      finally bridge.close(fd)
      val raw = Using.resource(Files.list(temp)) { entries =>
        entries.iterator().asScala.find(path => path != replacement).get
      }
      assertEquals(raw.toString, replacement.toString)
      assert(raw != replacement)
      intercept[IllegalArgumentException] {
        Using.resource(ConfinedDirectory.open(raw, bridge))(_.forceRootDirectory())
      }
      Using.resource(ConfinedDirectory.open(replacement, bridge)) { directory =>
        directory.createDirectory(name("accepted-unicode"))
      }
      assert(Files.isDirectory(replacement.resolve("accepted-unicode")))
      Using.resource(Files.list(raw))(entries => assertEquals(entries.count(), 0L))
    }
  }

  test("physical root claims interoperate with Python stdlib in both directions") {
    fixture { temp =>
      val root = Files.createDirectory(temp.resolve("root"))
      val script = """import errno, hashlib, os, socket, sys, time
st = os.stat(sys.argv[1], follow_symlinks=False)
key = ('%d:%d' % (st.st_dev, st.st_ino)).encode('utf-8')
s = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
try:
    s.bind('\0manure-' + hashlib.sha256(key).hexdigest())
except OSError as exc:
    if exc.errno != errno.EADDRINUSE:
        raise
    sys.exit(3)
if sys.argv[2] == 'hold':
    print('READY', flush=True)
    time.sleep(60)
"""
      val command = Vector("python3", "-c", script, root.toString)
      Using.resource(ConfinedDirectory.open(root, bridge)) { directory =>
        assertEquals(ProbeChildren.exit(command :+ "try"), 3)
        directory.forceRootDirectory()
      }
      val child = new ProcessBuilder((command :+ "hold")*).redirectErrorStream(true).start()
      val renamed = temp.resolve("renamed")
      try
        ProbeChildren.ready(child)
        intercept[RootAlreadyClaimed](ConfinedDirectory.open(root, bridge))
        Files.move(root, renamed)
        intercept[RootAlreadyClaimed](ConfinedDirectory.open(renamed, bridge))
      finally ProbeChildren.stop(child)
      Using.resource(ConfinedDirectory.open(renamed, bridge))(_.forceRootDirectory())
    }
  }

  test("cleanup handles 1500 descriptor-relative levels without call-stack dependence") {
    fixture { temp =>
      val tree = Files.createDirectory(temp.resolve("deep"))
      var fd = bridge.openRoot(tree.toString.getBytes(UTF_8))
      try
        (1 to 1500).foreach { _ =>
          bridge.mkdir(fd, bytes("d"))
          val child = bridge.openDirectory(fd, bytes("d"))
          bridge.close(fd)
          fd = child
        }
      finally bridge.close(fd)
      Using.resource(ConfinedDirectory.open(temp, bridge)) { directory =>
        directory.removeTree(name("deep"), 1501, 1501)
      }
      assert(!Files.exists(tree))
    }
  }

  test("pinned file size and truncate shrink, extend, reject readonly and closed handles") {
    fixture { temp =>
      Using.resource(ConfinedDirectory.open(temp, bridge)) { directory =>
        Using.resource(directory.createFile(name("file"))) { file =>
          assertEquals(file.size(), 0L)
          file.write(0, bytes("abcdef"))
          assertEquals(file.size(), 6L)
          Files.move(temp.resolve("file"), temp.resolve("original"))
          Files.writeString(temp.resolve("file"), "replacement")
          file.truncate(3)
          assertEquals(file.size(), 3L)
          assertEquals(file.read(0, 100).toVector, bytes("abc").toVector)
          file.truncate(6)
          assertEquals(file.size(), 6L)
          assertEquals(file.read(0, 100).toVector, (bytes("abc") ++ Array[Byte](0, 0, 0)).toVector)
          file.forceFile()
          assertEquals(Files.readString(temp.resolve("file")), "replacement")
          intercept[IllegalArgumentException](file.truncate(-1))
        }
        val readonly = directory.openExistingFile(name("original"), ExistingFileAccess.ReadOnly)
        try
          assertEquals(readonly.size(), 6L)
          intercept[IOException](readonly.truncate(0))
        finally readonly.close()
        intercept[java.nio.channels.ClosedChannelException](readonly.size())
        intercept[java.nio.channels.ClosedChannelException](readonly.truncate(0))
      }
    }
  }

  test("orphan cleanup keeps a name for exactly its bytes: prefixes, extensions and last-byte neighbours are removed") {
    fixture { temp =>
      val tree = Files.createDirectory(temp.resolve("tree"))
      val id = "0123456789abcdef0123456789abcde" // an artifact id without its last digit
      val longest = "n" * 254 // NAME_MAX is 255 bytes
      val kept = Vector("ab", id + "0", id + "0.json", longest + "0")
      val orphans = Vector("a", "abc", id, id + "1", id + "0.jso", id + "0.tmp", id + "1.json", longest, longest + "1")
      (kept ++ orphans).foreach { leaf =>
        Files.createDirectory(tree.resolve(leaf))
        Files.writeString(tree.resolve(leaf).resolve("file"), "payload")
      }
      Using.resource(ConfinedDirectory.open(temp, bridge)) { directory =>
        assertEquals(directory.cleanupChildren(name("tree"), kept.toSet, 100, 10), orphans.size)
        assertEquals(rawNames(tree), hexNames(kept*))
        kept.foreach(leaf => assertEquals(Files.readString(tree.resolve(leaf).resolve("file")), "payload"))
        assertEquals(directory.cleanupChildren(name("tree"), kept.toSet, 100, 10), 0)
        assertEquals(rawNames(tree), hexNames(kept*))
      }
    }
  }

  test("orphan cleanup compares raw bytes: an invalid-UTF8 entry is no kept name, whatever a decoder makes of it") {
    fixture { temp =>
      val tree = Files.createDirectory(temp.resolve("tree"))
      // Kept beside "x": "x" + U+FFFD, which a replacing decoder makes of the first two names below, and
      // "x" + U+00FF, whose ISO-8859-1 bytes are the first of them.
      val kept = Vector("x", "x\ufffd", "x\u00ff")
      kept.foreach(leaf => Files.writeString(tree.resolve(leaf), "kept"))
      val lone = Array('x'.toByte, 0xff.toByte) // no UTF-8 sequence holds FF
      val truncated = Array('x'.toByte, 0xef.toByte, 0xbf.toByte) // "x" + U+FFFD without its last byte
      val overlong = Array(0xc1.toByte, 0xb8.toByte) // "x" in two bytes, which UTF-8 forbids
      rawFiles(tree, lone, truncated)
      raw(tree) { fd =>
        bridge.mkdir(fd, overlong)
        val inside = bridge.openDirectory(fd, overlong)
        try bridge.close(bridge.createFile(inside, lone))
        finally bridge.close(inside)
      }
      Using.resource(ConfinedDirectory.open(temp, bridge)) { directory =>
        assertEquals(rawNames(tree), hexNames(kept*) ++ Set(lone, truncated, overlong).map(hex))
        assertEquals(directory.cleanupChildren(name("tree"), kept.toSet, 100, 10), 3)
        assertEquals(rawNames(tree), hexNames(kept*))
        kept.foreach(leaf => assertEquals(Files.readString(tree.resolve(leaf)), "kept"))
      }
    }
  }

  test("orphan cleanup decides by the name, never by a hash of it: names with one hash code are different names") {
    fixture { temp =>
      val tree = Files.createDirectory(temp.resolve("tree"))
      // One hash code as strings and as byte arrays: 31 * 'A' + 'a' = 31 * 'B' + 'B' = 31 * 'C' + '#'.
      val colliding = Vector("Aa", "BB", "C#")
      assertEquals(colliding.map(_.hashCode).distinct.size, 1)
      assertEquals(colliding.map(leaf => java.util.Arrays.hashCode(bytes(leaf))).distinct.size, 1)
      val others = Vector("k1", "k2", "k3", "k4", "k5", "k6")
      (colliding ++ others).foreach(leaf => Files.writeString(tree.resolve(leaf), leaf))
      Using.resource(ConfinedDirectory.open(temp, bridge)) { directory =>
        assertEquals(directory.cleanupChildren(name("tree"), (others ++ Vector("Aa", "BB")).toSet, 100, 10), 1)
        assertEquals(rawNames(tree), hexNames((others ++ Vector("Aa", "BB"))*))
        assertEquals(directory.cleanupChildren(name("tree"), (others :+ "Aa").toSet, 100, 10), 1)
        assertEquals(rawNames(tree), hexNames((others :+ "Aa")*))
        assertEquals(Files.readString(tree.resolve("Aa")), "Aa")
      }
    }
  }

  test("orphan cleanup with a kept name given twice, kept names no entry has, a kept name no directory can hold, and none") {
    fixture { temp =>
      val tree = Files.createDirectory(temp.resolve("tree"))
      def populate(): Unit =
        Files.createDirectories(tree.resolve("kept/nested"))
        Files.writeString(tree.resolve("kept/nested/file"), "payload")
        Files.writeString(tree.resolve("orphan"), "orphan")
      Using.resource(ConfinedDirectory.open(temp, bridge)) { directory =>
        populate()
        // No lawful Set holds a name twice; this one's iteration gives it twice, as a list of names would.
        val twice = new scala.collection.immutable.AbstractSet[String]:
          def iterator: Iterator[String] = Iterator("kept", "kept")
          def contains(elem: String): Boolean = elem == "kept"
          def incl(elem: String): Set[String] = throw new UnsupportedOperationException
          def excl(elem: String): Set[String] = throw new UnsupportedOperationException
        assertEquals(directory.cleanupChildren(name("tree"), twice, 100, 10), 1)
        assertEquals(rawNames(tree), hexNames("kept"))
        assertEquals(Files.readString(tree.resolve("kept/nested/file")), "payload")

        // Kept names that no entry has keep nothing else, however near the orphan's name they are.
        populate()
        assertEquals(directory.cleanupChildren(name("tree"), Set("kept", "absent", "orpha", "orphans"), 100, 10), 1)
        assertEquals(rawNames(tree), hexNames("kept"))
        assertEquals(directory.cleanupChildren(name("tree"), Set("kept", "absent"), 100, 10), 0)
        assertEquals(rawNames(tree), hexNames("kept"))

        // A kept name no directory can hold (a NUL; a lone surrogate, which has no UTF-8 form) is refused
        // before anything is removed.
        populate()
        intercept[IllegalArgumentException](directory.cleanupChildren(name("tree"), Set("kept", "a\u0000b"), 100, 10))
        intercept[IllegalArgumentException](directory.cleanupChildren(name("tree"), Set("kept", "\ud800"), 100, 10))
        assertEquals(rawNames(tree), hexNames("kept", "orphan"))

        // No kept name: every entry goes with its tree, whatever its name; the directory itself stays.
        rawFiles(tree, Array(0xff.toByte))
        assertEquals(directory.cleanupChildren(name("tree"), Set.empty, 100, 10), 3)
        assertEquals(rawNames(tree), Set.empty[String])
        assert(Files.isDirectory(tree))
        assertEquals(directory.cleanupChildren(name("tree"), Set("kept"), 100, 10), 0)
      }
    }
  }

  test("orphan cleanup's entry bound counts the directory's entries, is inclusive and fails before anything is removed") {
    fixture { temp =>
      val tree = Files.createDirectory(temp.resolve("tree"))
      val entries = Vector("entry1", "entry2", "entry3", "entry4")
      entries.foreach(leaf => Files.writeString(tree.resolve(leaf), "data"))
      Using.resource(ConfinedDirectory.open(temp, bridge)) { directory =>
        // One entry beyond the bound is the pass's own failure; more overflow the enumeration itself.
        assertEquals(intercept[IOException](directory.cleanupChildren(name("tree"), Set.empty, 3, 10)).getMessage,
          "cleanup bound exceeded")
        intercept[IOException](directory.cleanupChildren(name("tree"), Set.empty, 2, 10))
        // Kept entries count too: the bound is on what is enumerated, not on what is removed.
        assertEquals(intercept[IOException](directory.cleanupChildren(name("tree"), entries.toSet, 3, 10)).getMessage,
          "cleanup bound exceeded")
        assertEquals(rawNames(tree), hexNames(entries*))
        assertEquals(directory.cleanupChildren(name("tree"), Set("entry1"), 4, 10), 3)
        assertEquals(rawNames(tree), hexNames("entry1"))
      }
    }
  }
