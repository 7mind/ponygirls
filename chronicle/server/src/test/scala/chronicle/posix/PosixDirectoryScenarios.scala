package chronicle.posix

import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.{FileChannel, NonReadableChannelException, NonWritableChannelException}
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{AccessDeniedException, Files, InvalidPathException, LinkOption, NoSuchFileException, Path}
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicReference
import manure.storage.NativeFailure
import scala.collection.mutable.ListBuffer
import scala.jdk.CollectionConverters.*
import scala.util.Using

/** The scenarios of the Chronicle-private directory and file-pin wrapper ([[PosixDirectory]]), each against a real
  * bridge and a directory of its own. Every scenario calls the wrapper; the bridge is called directly only to plant a
  * raw name the JDK cannot spell. The JDK's path reads are the independent observation. */
private[posix] object PosixDirectoryScenarios {
  import PosixCheck.*
  import PosixFailure.{EACCES, EEXIST, EINVAL, EISDIR, ELOOP, ENOENT, ENOTDIR, EOVERFLOW}

  private val NoFollow = LinkOption.NOFOLLOW_LINKS
  private val Budget = PosixScan.MinimumBudget
  private val Undecodable = Array(0xff.toByte, 'u'.toByte)

  val all: Vector[PosixScenario] = Vector(
    PosixScenario("a pin and a held directory stay on their inodes when their names are moved and replaced", pinAndName),
    PosixScenario("linkNew never replaces an occupied destination of any type", exclusiveLink),
    PosixScenario("refusals and successes leak no descriptor; a double close or a late use never acts on a reused number", descriptorOwnership),
    PosixScenario("child, scan, pin and lent channel are owned independently; uses go on during a lend, and a close waits for it", closePaths),
    PosixScenario("absence is established only by ENOENT of a restat under the live parent; a failed reopen is never absence", absence),
    PosixScenario("independent many-batch scans: no shared offset, no restart, early close, empty, errors, undecodable names", scans),
    PosixScenario("a complete listing overflows by type; a prefix question answers more-than-cap", listings),
    PosixScenario("the JDK channel on a pin has exactly its access, positions, EOF and non-growing truncate; a force channel", channels),
    PosixScenario("a held lock survives stat-only checks and excludes another process until released", lockAcrossProcesses),
    PosixScenario("roots are searched from /, ancestors need search only, and identities equal the JDK's", roots),
    PosixScenario("names stand exactly for their bytes; malformed and lossy names are refused before any call", nameCodec),
    PosixScenario("mkdir and createFile never replace, rename replaces, unlink is typed", mutations))

  private def pinAndName(c: PosixScenarioCase): Unit = Using.resource(c.held()) { top =>
    top.mkdir("c")
    Using.resource(top.child("c")) { dir =>
      same(dir.stat().identity, identity(c.at("c")), "the held child is the named directory")
      write(dir, "f", "first")
      val held = Using.resource(dir.openFile("f", PosixExisting.ReadWrite)) { pin =>
        val pinned = pin.stat()
        dir.rename("f", "g")
        write(dir, "f", "second")
        same(dir.statAt("g").identity, pinned.identity, "the moved name is the pinned inode")
        same(identity(c.at("c/g")), pinned.identity, "the JDK sees the pinned inode under the moved name")
        that(dir.statAt("f").identity != pinned.identity, "the replacement name is another inode")
        same(dir.statAt("f").identity, identity(c.at("c/f")), "statAt and the JDK agree on the replacement")
        Using.resource(pin.channel()) { channel =>
          same(channel.write(bytes("X"), 0L), 1, "write through the pin")
          channel.force(true)
        }
        pinned
      }
      same(text(c.at("c/g")), "Xirst", "the pinned inode's bytes changed")
      same(text(c.at("c/f")), "second", "the replacement's bytes did not")
      same(dir.statAt("g").identity, held.identity, "still the pinned inode")
      val directory = dir.stat().identity
      top.rename("c", "c-old")
      top.mkdir("c")
      write(dir, "h", "through the held directory")
      that(Files.exists(c.at("c-old/h"), NoFollow) && !Files.exists(c.at("c/h"), NoFollow), "the held directory, not its old name, took the file")
      same(identity(c.at("c-old")), directory, "the moved name is the held directory")
      that(identity(c.at("c")) != directory, "the replacement directory is another inode")
      dir.withForceChannel(_.force(true))
      same(dir.statAt("h").kind, PosixKind.Regular, "the held directory is usable after its force")
    }
  }

  private def exclusiveLink(c: PosixScenarioCase): Unit = Using.resource(c.held()) { top =>
    write(top, "source", "source")
    write(top, "occupied", "occupied")
    write(top, "sentinel", "sentinel")
    Files.createSymbolicLink(c.at("to-sentinel"), Path.of("sentinel"))
    Files.createSymbolicLink(c.at("dangling"), Path.of("never-made"))
    top.mkdir("directory")
    val watched = Vector("source", "occupied", "sentinel", "to-sentinel", "dangling", "directory")
    val before = watched.map(name => name -> factsOf(top.statAt(name))).toMap
    val contents = Vector("source", "occupied", "sentinel").map(name => name -> text(c.at(name))).toMap
    Vector("occupied", "to-sentinel", "dangling", "directory", "source").foreach { destination =>
      val collision = refused[PosixExists](s"linkNew onto $destination")(top.linkNew("source", destination))
      causedBy(collision, EEXIST, "linkNew", s"linkNew onto $destination")
    }
    same(watched.map(name => name -> factsOf(top.statAt(name))).toMap, before, "no watched entry changed")
    same(Vector("source", "occupied", "sentinel").map(name => name -> text(c.at(name))).toMap, contents, "no watched content changed")
    that(!Files.exists(c.at("never-made"), NoFollow), "the dangling link was not followed")
    top.linkNew("source", "fresh")
    same(top.statAt("fresh").identity, top.statAt("source").identity, "a fresh destination names the source inode")
    same(top.statAt("source").links, 2L, "the source has two links")
    top.linkNew("dangling", "dangling-too")
    same(top.statAt("dangling-too").identity, top.statAt("dangling").identity, "a symlink source is linked itself")
    causedBy(refused[PosixMissing]("linkNew of an absent source")(top.linkNew("absent", "other")), ENOENT, "linkNew", "absent source")
    that(!Files.exists(c.at("other"), NoFollow), "nothing was created for an absent source")
  }

  private def descriptorOwnership(c: PosixScenarioCase): Unit = Using.resource(c.held()) { top =>
    // Judged by what refers to this scenario's own directory and file, never by the process's count of descriptors or
    // a number another thread could take. The double close and the late uses come first, while the wrapper has made no
    // other close in this scenario (the sentinel is planted by the JDK), so that a second close fails on its own line.
    Files.writeString(c.at("sentinel"), "sentinel")
    top.mkdir("d")
    top.mkdir("e")
    val closed = top.child("d")
    val number = closed.descriptor.observedNumber
    closed.close()
    occupying(number, c.at("sentinel")) { sentinel =>
      val again = try { closed.close(); None } catch { case e: Throwable => Some(e) }
      same(again, None, "a second close does nothing")
      sentinel.foreach { channel =>
        that(numbersOf(c.at("sentinel")).contains(number), "the sentinel holds the closed number after a second close of it")
        same(readAll(channel), "sentinel", "the sentinel is open and readable after a double close of its number")
      }
      refused[PosixClosed]("stat after close")(closed.stat())
      refused[PosixClosed]("statAt after close")(closed.statAt("sentinel"))
      refused[PosixClosed]("child after close")(closed.child("x"))
      refused[PosixClosed]("entries after close")(closed.entries(8))
      refused[PosixClosed]("force after close")(closed.withForceChannel(_ => ()))
      sentinel.foreach(_ => that(numbersOf(c.at("sentinel")).contains(number), "the sentinel still holds the number after the late uses"))
    }
    Using.resource(top.child("e")) { other =>
      other.mkdir("only-in-e")
      refused[PosixClosed]("a late use while the number may name another directory")(closed.statAt("only-in-e"))
    }

    Files.createSymbolicLink(c.at("link"), Path.of("sentinel"))
    Files.createSymbolicLink(c.at("dir-link"), Path.of("d"))
    fifo(c.at("fifo"))
    def round(): Unit = {
      Using.resource(top.child("d"))(_.stat())
      Using.resource(top.openFile("sentinel", PosixExisting.Read))(pin => Using.resource(pin.channel())(_.size()))
      Using.resource(top.openFile("sentinel", PosixExisting.Read))(_.stat())
      refused[PosixReopenFailed]("a failed reopen")(top.openFile("sentinel", PosixExisting.Read).channelWith((_, _) => throw new IOException("refused by the scenario")))
      refused[PosixMissing]("openFile of an absent name")(top.openFile("absent", PosixExisting.Read))
      refused[PosixMissing]("child of an absent name")(top.child("absent"))
      refused[PosixMissing]("statAt of an absent name")(top.statAt("absent"))
      native(refused[NativeFailure]("openFile of a symlink")(top.openFile("link", PosixExisting.Read)), ELOOP, "openFile", "symlink")
      same(refused[NativeFailure]("child of a symlink")(top.child("dir-link")).operation(), "openDirectory", "symlinked child")
      native(refused[NativeFailure]("openFile of a FIFO")(top.openFile("fifo", PosixExisting.ReadWrite)), EINVAL, "openFile", "FIFO")
      same(top.statAt("fifo").kind, PosixKind.Other, "a FIFO is stat'ed, not opened")
      causedBy(refused[PosixExists]("createFile of a present name")(top.createFile("sentinel", PosixCreated.ReadWrite)), EEXIST, "createFile", "collision")
      Vector("", ".", "..", "a/b", "a\u0000b", "\uD800").foreach(name => refused[PosixInvalidName](s"name '$name'")(top.statAt(name)))
    }
    (1 to 21).foreach(_ => round())
    same(descriptorsUnder(c.root), Vector(c.root.toString), "after twenty-one rounds of refusals and successes, only the held directory is open under the scenario's directory")
  }

  private def closePaths(c: PosixScenarioCase): Unit = {
    val top = c.held()
    top.mkdir("c")
    Using.resource(top.child("c"))(_.mkdir("x"))
    val child = top.child("c")
    val scan = top.scan("c", Budget)
    val pin = top.createFile("p", PosixCreated.ReadWrite)
    top.close()
    refused[PosixClosed]("the closed parent")(top.stat())
    child.mkdir("y")
    same(scan.directory.statAt("y").kind, PosixKind.Directory, "the scan's directory outlives its parent")
    that(scan.toVector.toSet.contains("x"), "the scan outlives its parent")
    same(pin.stat().kind, PosixKind.Regular, "the pin outlives its parent")
    Using.resource(pin.channel())(channel => same(channel.write(bytes("p")), 1, "the pin's channel"))
    refused[PosixClosed]("a consumed pin")(pin.stat())
    pin.close()
    scan.close()
    refused[PosixClosed]("a closed scan's directory")(scan.directory.stat())
    same(child.statAt("x").kind, PosixKind.Directory, "the child outlives the scan of its name")
    child.close()
    Using.resource(c.held())(again => Using.resource(again.createFile("unused", PosixCreated.Write))(_ => ()))
    same(descriptorsUnder(c.root), Vector.empty, "a pin closed without a channel")

    val lender = c.held()
    lender.withForceChannel(_.force(true))
    same(lender.statAt("p").kind, PosixKind.Regular, "the directory is open after its lent channel closed")
    val lent = new CountDownLatch(1)
    val release = new CountDownLatch(1)
    val borrowed = new AtomicReference[Throwable]()
    val borrower = new Thread(() =>
      try lender.withForceChannel { channel => lent.countDown(); release.await(); channel.force(true) }
      catch { case e: Throwable => borrowed.set(e); lent.countDown() })
    borrower.start()
    lent.await()
    var closer: Thread = null
    try {
      same(borrowed.get(), null, "the channel is lent")
      val observed = new AtomicReference[Either[Throwable, PosixKind]]()
      val user = new Thread(() => observed.set(try { lender.stat(); Right(lender.statAt("p").kind) } catch { case e: Throwable => Left(e) }))
      user.start()
      while (user.isAlive && user.getState != Thread.State.BLOCKED && user.getState != Thread.State.WAITING) Thread.onSpinWait()
      that(!user.isAlive, s"another thread's stat and statAt complete while the channel is lent (it is ${user.getState})")
      user.join()
      same(observed.get(), Right(PosixKind.Regular), "the uses during the lend")
      closer = new Thread(() => lender.close())
      closer.start()
      while (closer.isAlive && closer.getState != Thread.State.WAITING) Thread.onSpinWait()
      that(closer.isAlive, "the close waits while a channel is lent")
      refused[PosixClosed]("a use while the close waits")(lender.stat())
    } finally release.countDown()
    borrower.join()
    if (closer != null) closer.join()
    same(borrowed.get(), null, "the lent channel forced on a live directory")
    refused[PosixClosed]("the directory after the waiting close")(lender.stat())

    val inner = c.held()
    inner.withForceChannel { channel =>
      inner.close()
      refused[PosixClosed]("a use after a close made inside the lend")(inner.stat())
      channel.force(true)
    }
    refused[PosixClosed]("the directory after the lend that closed it")(inner.stat())
    same(descriptorsUnder(c.root), Vector.empty, "the close made inside the lend took effect when the lend returned")
  }

  private def absence(c: PosixScenarioCase): Unit = Using.resource(c.held()) { top =>
    write(top, "present", "present")
    causedBy(refused[PosixMissing]("statAt of an absent name")(top.statAt("absent")), ENOENT, "statAt", "statAt")
    val missing = refused[PosixMissing]("openFile of an absent name")(top.openFile("absent", PosixExisting.Read))
    causedBy(missing, ENOENT, "openFile", "openFile of an absent name")
    suppressedNative(missing, ENOENT, "statAt", "the restat that confirmed the absence")
    val failingOpen: (Int, Array[Byte], Boolean) => Int = (_, _, _) => throw new NativeFailure(ENOENT, "openFile")
    val present = refused[PosixAbsenceUnconfirmed]("ENOENT of openFile for a present name")(top.openFileWith("present", PosixExisting.Read)(failingOpen))
    that(!present.isInstanceOf[NoSuchFileException], "a present name is not absent")
    causedBy(present, ENOENT, "openFile", "the primary failure is kept")
    causedBy(refused[PosixMissing]("ENOENT of openFile for an absent name")(top.openFileWith("absent", PosixExisting.Read)(failingOpen)),
      ENOENT, "openFile", "absent after the restat")
    top.mkdir("locked")
    Using.resource(top.child("locked")) { locked =>
      write(locked, "present", "present")
      permissions(c.at("locked"), "---------")
      try {
        val unobservable = refused[PosixAbsenceUnconfirmed]("ENOENT of openFile with an unobservable restat")(
          locked.openFileWith("present", PosixExisting.Read)(failingOpen))
        causedBy(unobservable, ENOENT, "openFile", "the primary failure is kept")
        suppressedNative(unobservable, EACCES, "statAt", "the restat's own failure")
        native(refused[NativeFailure]("openFile without search permission")(locked.openFile("present", PosixExisting.Read)), EACCES, "openFile", "unsearchable")
        native(refused[NativeFailure]("statAt without search permission")(locked.statAt("present")), EACCES, "statAt", "unsearchable")
      } finally permissions(c.at("locked"), "rwx------")
    }
    val gone = refused[PosixReopenFailed]("a reopen whose proc entry is absent")(
      Using.resource(top.openFile("present", PosixExisting.Read))(_.channelWith((_, options) => FileChannel.open(Path.of("/proc/self/fd/" + Int.MaxValue), options*))))
    that(gone.getCause.isInstanceOf[NoSuchFileException] && !gone.isInstanceOf[NoSuchFileException], "the JDK's absence of a proc entry is not the child's")
    val denied = refused[PosixReopenFailed]("a reopen the kernel denies")(
      Using.resource(top.openFile("present", PosixExisting.ReadWrite))(_.channelWith { (path, options) =>
        permissions(c.at("present"), "r--------")
        FileChannel.open(path, options*)
      }))
    that(denied.getCause.isInstanceOf[AccessDeniedException], s"the JDK's own refusal is the cause: ${denied.getCause}")
    permissions(c.at("present"), "rw-------")
    val pin = top.openFile("present", PosixExisting.Read)
    refused[PosixReopenFailed]("a failed reopen")(pin.channelWith((_, _) => throw new java.io.IOException("refused by the scenario")))
    refused[PosixClosed]("the pin after a failed reopen")(pin.stat())
    same(top.statAt("present").kind, PosixKind.Regular, "the child is still there")
  }

  private def scans(c: PosixScenarioCase): Unit = Using.resource(c.held()) { top =>
    top.mkdir("shard")
    // 40-byte names make 64-byte records: a 280-byte batch holds four, so twelve cross a batch boundary at least twice.
    val names = (0 until 12).map(i => f"candidate-$i%02d-" + "x" * 27).toVector
    Using.resource(top.child("shard"))(shard => names.foreach(name => Using.resource(shard.createFile(name, PosixCreated.Write))(_ => ())))
    same(PosixCheck.names(c.at("shard")), names.toSet, "the JDK lists the planted names")
    val (a, b) = (top.scan("shard", Budget), top.scan("shard", Budget))
    try {
      val (seenA, seenB) = (ListBuffer.empty[String], ListBuffer.empty[String])
      while (a.hasNext || b.hasNext) {
        if (a.hasNext) {
          val name = a.next()
          same(a.directory.statAt(name).kind, PosixKind.Regular, "a point check while a page is live")
          seenA += name
        }
        (1 to 2).foreach(_ => if (b.hasNext) seenB += b.next())
      }
      same(seenA.toVector.sorted, names, "the first scan saw every name once")
      same(seenB.toVector.sorted, names, "the interleaved second scan saw every name once")
      that(a.observedReads >= 4 && b.observedReads >= 4, s"at least three batches and an end: ${a.observedReads}, ${b.observedReads}")
      that(!a.hasNext, "an ended scan stays ended")
      refused[NoSuchElementException]("next after the end")(a.next())
    } finally { a.close(); b.close() }
    val removing = top.scan("shard", Budget)
    try {
      val first = removing.next()
      val removed = names.filterNot(_ == first).last
      Using.resource(top.child("shard"))(_.unlinkFile(removed))
      val seen = first +: removing.toVector
      same(seen.distinct.size, seen.size, "no name twice while a name is removed")
      same(seen.toSet - removed, names.toSet - removed, "every remaining name once")
    } finally removing.close()
    val early = top.scan("shard", Budget)
    early.next()
    early.close()
    refused[PosixClosed]("a scan closed early")(early.hasNext)
    refused[PosixClosed]("its directory")(early.directory.stat())
    top.mkdir("empty")
    Using.resource(top.scan("empty", Budget)) { empty =>
      that(!empty.hasNext, "an empty directory has no name")
      refused[NoSuchElementException]("next of an empty scan")(empty.next())
      same(empty.observedReads, 1, "one empty batch is the end")
    }
    write(top, "plain", "plain")
    native(refused[NativeFailure]("a scan of a file")(top.scan("plain", Budget)), ENOTDIR, "openDirectory", "a scan of a file")
    refused[PosixMissing]("a scan of an absent name")(top.scan("absent", Budget))
    refused[IllegalArgumentException]("a budget below one legal record")(top.scan("shard", Budget - 1))
    raw(c.at("shard"))((bridge, number) => bridge.close(bridge.createFile(number, Undecodable)))
    val undecodable = top.scan("shard", Budget)
    refused[PosixUndecodableName]("a scan meeting an undecodable name")(undecodable.toVector)
    refused[PosixClosed]("an abandoned scan")(undecodable.hasNext)
    refused[PosixClosed]("an abandoned scan's directory")(undecodable.directory.stat())
    raw(c.at("shard"))((bridge, number) => bridge.unlink(number, Undecodable, false))
  }

  private def listings(c: PosixScenarioCase): Unit = Using.resource(c.held()) { top =>
    top.mkdir("list")
    Using.resource(top.child("list")) { list =>
      Vector("one", "two", "three").foreach(name => write(list, name, name))
      same(list.entries(3).toSet, Set("one", "two", "three"), "a complete listing at its cap")
      val overflow = refused[PosixListOverflow]("a complete listing one beyond its cap")(list.entries(2))
      same(overflow.cap, 2, "the overflow's cap")
      causedBy(overflow, EOVERFLOW, "entries", "the overflow")
      list.listing(3) match {
        case PosixListing.Complete(found) => same(found.toSet, Set("one", "two", "three"), "a complete prefix")
        case other => throw new AssertionError(s"a prefix at its cap: $other")
      }
      same(list.listing(2), PosixListing.Exceeds(2), "a prefix question beyond its cap is an answer")
      same(list.listing(0), PosixListing.Exceeds(0), "not empty")
      list.unlinkFile("one")
      list.unlinkFile("two")
      same(list.listing(1), PosixListing.Complete(Vector("three")), "only one name")
      raw(c.at("list"))((bridge, number) => bridge.close(bridge.createFile(number, Undecodable)))
      refused[PosixUndecodableName]("a listing with an undecodable name")(list.entries(4))
      refused[PosixUndecodableName]("a prefix with an undecodable name")(list.listing(4))
      raw(c.at("list"))((bridge, number) => bridge.unlink(number, Undecodable, false))
    }
    top.mkdir("void")
    Using.resource(top.child("void")) { void =>
      same(void.listing(0), PosixListing.Complete(Vector.empty), "empty")
      same(void.entries(0), Vector.empty, "an empty complete listing")
    }
    refused[IllegalArgumentException]("a negative cap")(top.listing(-1))
    val closed = top.child("list")
    closed.close()
    refused[PosixClosed]("a listing that failed is not a prefix answer")(closed.listing(1))
  }

  private def channels(c: PosixScenarioCase): Unit = Using.resource(c.held()) { top =>
    Using.resource(top.createFile("data", PosixCreated.Write)) { pin =>
      same(pin.stat().kind, PosixKind.Regular, "a new regular file")
      Using.resource(pin.channel()) { channel =>
        same(channel.write(bytes("hello world")), 11, "a sequential write")
        same(channel.position(), 11L, "its position")
        refused[NonReadableChannelException]("a write-only channel")(channel.read(ByteBuffer.allocate(1)))
      }
    }
    Using.resource(top.openFile("data", PosixExisting.Read)) { pin =>
      same(pin.stat().identity, identity(c.at("data")), "the pin is the named file")
      Using.resource(pin.channel()) { channel =>
        val five = ByteBuffer.allocate(5)
        same(channel.read(five), 5, "a sequential read")
        same(new String(five.array(), UTF_8), "hello", "its bytes")
        same(channel.position(), 5L, "it advanced the position")
        val positional = ByteBuffer.allocate(20)
        same(channel.read(positional, 6L), 5, "a short positional read")
        same(new String(positional.array(), 0, positional.position(), UTF_8), "world", "its bytes")
        same(channel.position(), 5L, "a positional read keeps the position")
        same(channel.read(ByteBuffer.allocate(1), 11L), -1, "EOF")
        refused[NonWritableChannelException]("a read-only channel")(channel.write(bytes("x")))
      }
    }
    Using.resource(top.openFile("data", PosixExisting.ReadWrite)) { pin =>
      Using.resource(pin.channel()) { channel =>
        same(channel.size(), 11L, "an open neither creates nor truncates")
        same(channel.write(bytes("XY"), 20L), 2, "a positional write beyond the end")
        same(channel.size(), 22L, "it extended the file")
        same(channel.position(), 0L, "and kept the position")
        same(channel.write(bytes("J")), 1, "a sequential write")
        channel.truncate(100L)
        same(channel.size(), 22L, "a truncate beyond the size does not grow the file")
        channel.position(15L)
        channel.truncate(10L)
        same(channel.size(), 10L, "a shrinking truncate")
        same(channel.position(), 10L, "moved the position to the end")
        channel.force(true)
      }
    }
    same(text(c.at("data")), "Jello worl", "the file's bytes")
    Using.resource(top.createFile("both", PosixCreated.ReadWrite)) { pin =>
      Using.resource(pin.channel()) { channel =>
        channel.write(bytes("abc"))
        channel.position(1L)
        val two = ByteBuffer.allocate(2)
        same(channel.read(two), 2, "a new read-write channel reads")
        same(new String(two.array(), UTF_8), "bc", "its bytes")
      }
    }
    top.withForceChannel(_.force(true))
    write(top, "after-force", "after")
    same(top.statAt("after-force").kind, PosixKind.Regular, "the parent is usable after its force")
  }

  private def lockAcrossProcesses(c: PosixScenarioCase): Unit = Using.resource(c.held()) { top =>
    val pin = top.createFile("lock", PosixCreated.ReadWrite)
    val key = pin.stat().identity
    Using.resource(pin.channel()) { channel =>
      val lock = channel.tryLock()
      that(lock != null, "the lock is taken")
      (1 to 50).foreach { _ =>
        same(top.statAt("lock").identity, key, "the lock's name is its pinned inode")
        top.stat()
        that(top.entries(8).contains("lock"), "a listing names the lock")
        same(top.listing(0), PosixListing.Exceeds(0), "a prefix question")
      }
      write(top, "other", "other")
      Using.resource(top.openFile("other", PosixExisting.Read))(other => Using.resource(other.channel())(_.size()))
      same(PosixScenarioChild.challenge(c.at("lock")), "refused", "another process is excluded after the stat-only checks")
      that(lock.isValid, "the JDK's lock is valid")
      lock.release()
      same(PosixScenarioChild.challenge(c.at("lock")), "granted", "another process takes the released lock")
    }
  }

  private def roots(c: PosixScenarioCase): Unit = {
    that(processOwner() != 0, "precondition: the permission cases need a process that is not root")
    Using.resource(PosixDirectory.openRootSearch(Path.of("/"))) { slash =>
      same(slash.stat().identity, identity(Path.of("/")), "/ is a root")
      same(slash.statAt(c.root.getName(0).toString).identity, identity(c.root.getRoot.resolve(c.root.getName(0))), "a name under /")
    }
    Files.createDirectories(c.at("a/b"))
    Files.createDirectory(c.at("a/u"))
    Using.resource(PosixDirectory.openRootSearch(c.at("a/b")))(b => write(b, "f", "facts"))
    permissions(c.at("a"), "-wx------")
    permissions(c.at("a/u"), "-wx------")
    try {
      Using.resource(PosixDirectory.openRootSearch(c.at("a/b"))) { b =>
        same(b.stat().identity, identity(c.at("a/b")), "a root beneath a search-only ancestor")
        same(b.entries(4), Vector("f"), "the final directory is readable")
        same(factsOf(b.statAt("f")), facts(c.at("a/b/f")), "statAt's five facts equal the JDK's")
        same(factsOf(b.stat()), facts(c.at("a/b")), "the held directory's five facts equal the JDK's")
        Using.resource(b.openFile("f", PosixExisting.Read))(pin => same(factsOf(pin.stat()), facts(c.at("a/b/f")), "the pin's facts equal the JDK's"))
      }
      native(refused[NativeFailure]("an unreadable final directory")(PosixDirectory.openRootSearch(c.at("a/u"))), EACCES, "openRootSearch", "unreadable")
    } finally {
      permissions(c.at("a/u"), "rwx------")
      permissions(c.at("a"), "rwx------")
    }
    Files.createSymbolicLink(c.at("s"), Path.of("a"))
    native(refused[NativeFailure]("a symlinked component")(PosixDirectory.openRootSearch(c.at("s/b"))), ENOTDIR, "openRootSearch", "symlinked")
    native(refused[NativeFailure]("a file as the final component")(PosixDirectory.openRootSearch(c.at("a/b/f"))), ENOTDIR, "openRootSearch", "file")
    causedBy(refused[PosixMissing]("an absent root")(PosixDirectory.openRootSearch(c.at("absent"))), ENOENT, "openRootSearch", "absent root")
    refused[PosixInvalidName]("a relative path")(PosixDirectory.openRootSearch(Path.of("relative")))
    refused[PosixInvalidName]("a path that is not normalized")(PosixDirectory.openRootSearch(Path.of(c.root.toString + "/a/../a")))
  }

  private def nameCodec(c: PosixScenarioCase): Unit = Using.resource(c.held()) { top =>
    Vector("", ".", "..", "a/b", "a\u0000b", "\uD800", "\uFFFD").foreach(name => refused[PosixInvalidName](s"name '$name'")(top.mkdir(name)))
    same(PosixCheck.names(c.root), Set.empty[String], "no refused name created anything")
    Vector("-", " leading space", "trailing.", "...", "\u00fcn\u00efc\u00f8d\u00e9").foreach { name =>
      (try Some(c.root.resolve(name)) catch { case _: InvalidPathException => None }) match {
        case Some(path) =>
          top.mkdir(name)
          same(top.statAt(name).identity, identity(path), s"'$name' names the entry the JDK names")
          that(top.entries(16).contains(name), s"'$name' is listed as itself")
        case None => refused[PosixInvalidName](s"'$name', which this file system's encoding cannot spell")(top.mkdir(name))
      }
    }
    raw(c.root)((bridge, number) => bridge.mkdir(number, Undecodable))
    val lossy = Using.resource(Files.newDirectoryStream(c.root))(_.iterator().asScala.filter(_.getFileName.toString.contains('\uFFFD')).toVector)
    same(lossy.size, 1, "precondition: the JDK lists the raw name lossily")
    refused[PosixInvalidName]("a path whose text was decoded lossily")(PosixDirectory.openRootSearch(lossy.head))
    refused[PosixUndecodableName]("a listing with the raw name")(top.entries(16))
    raw(c.root)((bridge, number) => bridge.unlink(number, Undecodable, true))
  }

  private def mutations(c: PosixScenarioCase): Unit = Using.resource(c.held()) { top =>
    top.mkdir("dir")
    same(top.statAt("dir").kind, PosixKind.Directory, "mkdir")
    causedBy(refused[PosixExists]("mkdir of a present directory")(top.mkdir("dir")), EEXIST, "mkdir", "present directory")
    write(top, "file", "file")
    causedBy(refused[PosixExists]("mkdir of a present file")(top.mkdir("file")), EEXIST, "mkdir", "present file")
    causedBy(refused[PosixExists]("createFile of a present file")(top.createFile("file", PosixCreated.Write)), EEXIST, "createFile", "present file")
    same(text(c.at("file")), "file", "a refused createFile truncated nothing")
    Files.createSymbolicLink(c.at("dangling"), Path.of("never-made"))
    refused[PosixExists]("createFile of a dangling symlink")(top.createFile("dangling", PosixCreated.ReadWrite))
    that(!Files.exists(c.at("never-made"), NoFollow), "the symlink was not followed")
    write(top, "new", "new")
    val replacing = top.statAt("new").identity
    top.rename("new", "file")
    same(top.statAt("file").identity, replacing, "rename replaced the destination")
    same(text(c.at("file")), "new", "the destination's bytes are the source's")
    causedBy(refused[PosixMissing]("rename of an absent source")(top.rename("new", "other")), ENOENT, "move", "absent source")
    native(refused[NativeFailure]("unlinkFile of a directory")(top.unlinkFile("dir")), EISDIR, "unlink", "a directory")
    native(refused[NativeFailure]("unlinkDirectory of a file")(top.unlinkDirectory("file")), ENOTDIR, "unlink", "a file")
    top.unlinkFile("file")
    causedBy(refused[PosixMissing]("unlinkFile of an absent name")(top.unlinkFile("file")), ENOENT, "unlink", "absent file")
    top.unlinkDirectory("dir")
    causedBy(refused[PosixMissing]("unlinkDirectory of an absent name")(top.unlinkDirectory("dir")), ENOENT, "unlink", "absent directory")
    top.unlinkFile("dangling")
    same(PosixCheck.names(c.root), Set.empty[String], "every entry was removed")
  }
}
