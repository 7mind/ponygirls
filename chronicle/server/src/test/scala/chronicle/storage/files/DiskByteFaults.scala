package chronicle.storage.files

import java.io.{BufferedReader, IOException, InputStreamReader}
import java.net.{StandardProtocolFamily, UnixDomainSocketAddress}
import java.nio.ByteBuffer
import java.nio.channels.{FileChannel, ServerSocketChannel}
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{Files, Path, StandardCopyOption}
import java.nio.file.{LinkOption, NoSuchFileException}
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.PosixFilePermissions
import java.util.{HexFormat, UUID}
import java.util.concurrent.{CompletableFuture, TimeUnit}
import scala.jdk.CollectionConverters.*
import scala.util.Using

abstract class DiskByteFaults extends munit.FunSuite {
  import ByteFileRoot.{AncestryFacts, DirectoryAccess}
  import DiskByteFixture.*
  import ImmutableBytesContract.{put, token}

  private val shard = Shard(83)
  private val other = Shard(183)
  private val left = "left\n".getBytes(UTF_8)
  private val right = "right\r\n".getBytes(UTF_8)
  private val failure = new IOException("injected file failure")
  private val DeadlineSeconds = 15L
  private def fixed(value: Long): ObjectId = ObjectId(shard.value.toLong << 56, value)
  private def scopeErase(store: DiskImmutableBytes, id: ObjectId): Unit =
    assert(store.tryReclaim(id.shard) { store.erase(id) }.isDefined)
  private def injected(body: => Any): Unit = assert(intercept[ByteFailure.Io](body).getCause eq failure)
  private def candidates(store: DiskImmutableBytes): Vector[Candidate] = store.candidates(shard, None, 10).entries
  private def prepareFixed(store: DiskImmutableBytes, id: ObjectId): Prepared = {
    val s = observed(store)
    s.chooseId = _ => Some(id)
    put(s, token(shard), right)
  }
  private def assertOriginal(store: DiskImmutableBytes, id: ObjectId): Unit =
    assertEquals(store.read(id, 0, left.length).toVector, left.toVector)

  private def writing(file: FileChannel, buffer: ByteBuffer, atMost: Int): Int = {
    val limit = buffer.limit()
    buffer.limit(math.min(limit, buffer.position() + atMost))
    try file.write(buffer) finally buffer.limit(limit)
  }
  private def reading(file: FileChannel, buffer: ByteBuffer, offset: Long, atMost: Int): Int = {
    val limit = buffer.limit()
    buffer.limit(math.min(limit, buffer.position() + atMost))
    try file.read(buffer, offset) finally buffer.limit(limit)
  }

  private def snapshot(path: Path): Map[Path, (AnyRef, Option[Vector[Byte]])] = Using.resource(Files.walk(path)) { walk =>
    walk.iterator().asScala.map { entry =>
      val attrs = Files.readAttributes(entry, classOf[BasicFileAttributes], LinkOption.NOFOLLOW_LINKS)
      // Do not open the empty service or shard lock files: closing another fd can release a held lock.
      val bytes = Option.when(attrs.isRegularFile)(if (attrs.size() == 0L) Vector.empty else Files.readAllBytes(entry).toVector)
      path.relativize(entry) -> (attrs.fileKey(), bytes)
    }.toMap
  }

  test("a foreign root is refused before recording its candidate") { bound { (root, owner) =>
    val keep = Using.resource(root.open(owner))(disk => put(disk, token(shard), left).id)
    val before = snapshot(root.path)
    var recorded = Option.empty[RootBinding]
    val candidate = root.reserve(UUID.randomUUID())
    assertNotEquals(candidate.archive, owner.archive)
    intercept[ByteFailure.Binding] {
      root.checkAdoptable(candidate)
      recorded = Some(candidate)
    }
    assert(clue(recorded).isEmpty)
    assertEquals(snapshot(root.path), before)
    intercept[ByteFailure.Binding](root.adopt(candidate))
    Using.resource(root.open(owner))(assertOriginal(_, keep))
  }}

  test("an unexplained entry is refused without changing the root") { unbound { root =>
    val entry = Files.createFile(root.path.resolve("unexplained"), PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")))
    Files.write(entry, left)
    val binding = root.reserve()
    val before = snapshot(root.path)
    intercept[ByteFailure.Binding](root.checkAdoptable(binding))
    assertEquals(snapshot(root.path), before)
  }}

  private def substituteDirectory(path: Path, parked: Path)(body: => Unit): Unit = {
    Files.move(path, parked, StandardCopyOption.ATOMIC_MOVE)
    try {
      Files.createDirectory(path, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")))
      try body finally Files.delete(path)
    } finally Files.move(parked, path, StandardCopyOption.ATOMIC_MOVE)
  }

  test("a substituted root is refused before delivery of the held handle") { bound { (root, binding) =>
    var delivered = Option.empty[DiskImmutableBytes]
    Using.resource(root.open(binding)) { disk =>
      substituteDirectory(root.path, root.base.resolve("parked")) {
        intercept[ByteFailure.Binding] {
          disk.confirmOrdinaryRoot()
          delivered = Some(disk)
        }
        assert(clue(delivered).isEmpty)
      }
      intercept[ByteFailure.Binding](disk.confirmOrdinaryRoot())
    }
    Using.resource(root.open(binding))(_.confirmOrdinaryRoot())
  }}

  test("ordinary confirmation refuses replacement of just the held objects directory") { bound { (root, binding) =>
    Using.resource(root.open(binding)) { disk =>
      substituteDirectory(root.path.resolve(FileLayout.Objects), root.base.resolve("parked")) {
        intercept[ByteFailure.Binding](disk.confirmOrdinaryRoot())
      }
    }
    Using.resource(root.open(binding))(_.confirmOrdinaryRoot())
  }}

  test("ordinary confirmation cannot revalidate a closed handle") { bound { (root, binding) =>
    val closed = Using.resource(root.open(binding))(disk => disk)
    Using.resource(root.open(binding)) { reopened =>
      reopened.confirmOrdinaryRoot()
      intercept[ByteFailure.Binding](closed.confirmOrdinaryRoot())
    }
  }}

  test("a real hand-off stamp refuses ordinary eligibility and held confirmation without changing bytes") { bound { (root, binding) =>
    Using.resource(root.open(binding)) { disk =>
      val prepared = put(disk, token(shard), left)
      root.publishHandoff(binding, prepared.sha256)
      val before = snapshot(root.path)
      intercept[ByteFailure.Binding](root.checkAdoptable(binding))
      assertEquals(snapshot(root.path), before)
      intercept[ByteFailure.Binding](disk.confirmOrdinaryRoot())
      assertEquals(snapshot(root.path), before)
    }
  }}

  test("partial regular-file writes and reads complete the exact content") { bound { (root, binding) =>
    val io = new ByteDiskIo {
      override def write(file: FileChannel, buffer: ByteBuffer): Int = writing(file, buffer, 2)
      override def read(file: FileChannel, buffer: ByteBuffer, offset: Long): Int = reading(file, buffer, offset, 1)
    }
    Using.resource(root.open(binding, io)) { store =>
      val id = put(store, token(shard), left, right).id
      assertEquals(store.read(id, 1, left.length + right.length - 2).toVector, (left ++ right).slice(1, left.length + right.length - 1).toVector)
    }
  }}

  test("ENOSPC after a partial write leaves only a reclaimable temporary candidate") { bound { (root, binding) =>
    val keep = Using.resource(root.open(binding))(s => put(s, token(shard), left).id)
    val id = fixed(82)
    val noSpace = new IOException("No space left on device")
    val io = new ByteDiskIo {
      private var written = false
      override def write(file: FileChannel, buffer: ByteBuffer): Int =
        if (written) throw noSpace else { written = true; writing(file, buffer, 2) }
    }
    Using.resource(root.open(binding, io)) { s =>
      assert(intercept[ByteFailure.Io](prepareFixed(s, id)).getCause eq noSpace)
    }
    Using.resource(root.open(binding)) { s =>
      assertEquals(candidates(s).filter(_.id == id), Vector[Candidate](Candidate.Temporary(id)))
      intercept[ByteFailure.Missing](s.read(id, 0, 1))
      scopeErase(s, id)
      assert(!candidates(s).exists(_.id == id))
      assertOriginal(s, keep)
    }
  }}

  test("EOF after a partial read refuses the window instead of answering a prefix") { bound { (root, binding) =>
    val id = Using.resource(root.open(binding))(s => put(s, token(shard), left).id)
    val io = new ByteDiskIo {
      override def read(file: FileChannel, buffer: ByteBuffer, offset: Long): Int =
        if (offset > 0) -1 else reading(file, buffer, offset, 1)
    }
    Using.resource(root.open(binding, io)) { s => intercept[ByteFailure.Short](s.read(id, 0, left.length)) }
    Using.resource(root.open(binding))(assertOriginal(_, id))
  }}

  private def installationFault(label: String, io: ByteDiskIo, hasFinal: Boolean, hasTemp: Boolean): Unit = test(label) {
    bound { (root, binding) =>
      val id = fixed(24)
      val keep = Using.resource(root.open(binding))(s => put(s, token(other), left).id)
      Using.resource(root.open(binding, io))(s => injected(prepareFixed(s, id)))
      Using.resource(root.open(binding)) { s =>
        val found = candidates(s)
        assertEquals(found.contains(Candidate.Final(id)), hasFinal)
        assertEquals(found.contains(Candidate.Temporary(id)), hasTemp)
        if (hasFinal) assertEquals(s.read(id, 0, right.length).toVector, right.toVector)
        else intercept[ByteFailure.Missing](s.read(id, 0, 1))
        scopeErase(s, id)
        assert(!candidates(s).exists(_.id == id))
        assertOriginal(s, keep)
      }
    }
  }
  installationFault("failed inode force cannot name a final object", new ByteDiskIo {
    override def force(file: FileChannel, target: ForceTarget): Unit =
      if (target == ForceTarget.Inode) throw failure else super.force(file, target)
  }, hasFinal = false, hasTemp = true)
  installationFault("interruption just before link leaves only the temporary name", new ByteDiskIo {
    override def point(at: DiskPoint): Unit = if (at == DiskPoint.BeforeInstall) throw failure
  }, hasFinal = false, hasTemp = true)
  installationFault("interruption just after link preserves both names without a receipt", new ByteDiskIo {
    override def point(at: DiskPoint): Unit = if (at == DiskPoint.AfterInstall) throw failure
  }, hasFinal = true, hasTemp = true)
  for ((target, label) <- Vector(ForceTarget.Shard -> "shard", ForceTarget.Objects -> "objects ancestor", ForceTarget.Root -> "root ancestor")) {
    installationFault(s"failed $label force leaves installed bytes but no receipt", new ByteDiskIo {
      override def force(file: FileChannel, at: ForceTarget): Unit =
        if (at == target) throw failure else super.force(file, at)
    }, hasFinal = true, hasTemp = false)
  }

  test("prepare forces a shard's parent even if an interrupted creator left the shard present") { bound { (root, binding) =>
    val failed = new ByteDiskIo { override def point(at: DiskPoint): Unit = if (at == DiskPoint.BeforeInstall) throw failure }
    Using.resource(root.open(binding, failed))(s => injected(prepareFixed(s, fixed(1))))
    val parentForce = new ByteDiskIo {
      override def force(file: FileChannel, at: ForceTarget): Unit =
        if (at == ForceTarget.Objects) throw failure else super.force(file, at)
    }
    Using.resource(root.open(binding, parentForce))(s => injected(prepareFixed(s, fixed(2))))
    Using.resource(root.open(binding)) { s =>
      assertEquals(prepareFixed(s, fixed(3)).id, fixed(3))
      assert(candidates(s).contains(Candidate.Temporary(fixed(1))))
    }
  }}

  test("erase retries must force the shard even when both names are already absent") { bound { (root, binding) =>
    val (id, keep) = Using.resource(root.open(binding)) { s =>
      (put(s, token(shard), right).id, put(s, token(shard), left).id)
    }
    val stop = new ByteDiskIo { override def point(at: DiskPoint): Unit = if (at == DiskPoint.AfterUnlink) throw failure }
    Using.resource(root.open(binding, stop))(s => injected(scopeErase(s, id)))
    val refuseForce = new ByteDiskIo {
      override def force(file: FileChannel, at: ForceTarget): Unit =
        if (at == ForceTarget.Shard) throw failure else super.force(file, at)
    }
    Using.resource(root.open(binding, refuseForce)) { s =>
      intercept[ByteFailure.Missing](s.read(id, 0, 1))
      injected(scopeErase(s, id))
    }
    Using.resource(root.open(binding)) { s =>
      scopeErase(s, id)
      assertOriginal(s, keep)
    }
  }}

  test("ID parsing and candidate discovery refuse path or noncanonical components") { bound { (root, binding) =>
    val id = Using.resource(root.open(binding))(s => put(s, token(shard), left).id)
    intercept[ByteFailure.Invalid](ObjectId.fromHex("../outside"))
    intercept[ByteFailure.Invalid](ObjectId.fromHex(id.hex.dropRight(1) + "A"))
    assertEquals(ObjectId.fromBytes(id.bytes), ObjectId.fromHex(id.hex))
    Files.write(finalPath(root.path, id).resolveSibling("unexpected"), right)
    Using.resource(root.open(binding)) { s =>
      intercept[ByteFailure.Binding](candidates(s))
      assertOriginal(s, id)
    }
  }}

  test("a symlink swapped in for a file cannot redirect reads, listing or erase") { fresh { outside =>
    val sentinel = Files.write(outside.resolve("sentinel"), right)
    bound { (root, binding) =>
      Using.resource(root.open(binding)) { s =>
        val id = put(s, token(shard), left).id
        val file = finalPath(root.path, id)
        Files.delete(file)
        Files.createSymbolicLink(file, sentinel)
        intercept[ByteFailure.Binding](s.read(id, 0, 1))
        intercept[ByteFailure.Binding](candidates(s))
        intercept[ByteFailure.Binding](scopeErase(s, id))
        assertEquals(Files.readAllBytes(sentinel).toVector, right.toVector)
        assert(Files.isSymbolicLink(file))
      }
    }
  }}

  test("an otherwise regular object is refused if its permissions expose it") { bound { (root, binding) =>
    Using.resource(root.open(binding)) { s =>
      val id = put(s, token(shard), left).id
      val pathToObject = finalPath(root.path, id)
      Files.setPosixFilePermissions(pathToObject, PosixFilePermissions.fromString("rw-r--r--"))
      intercept[ByteFailure.Binding](s.read(id, 0, 1))
      intercept[ByteFailure.Binding](candidates(s))
    }
  }}

  test("an existing special file refuses before open") { bound { (root, binding) =>
    Using.resource(root.open(binding)) { s =>
      val id = put(s, token(shard), left).id
      val file = finalPath(root.path, id)
      Files.delete(file)
      // Unix socket paths have a modest host limit, independent of the store's file lengths.
      fresh { outside =>
        val socket = outside.resolve("s")
        Using.resource(ServerSocketChannel.open(StandardProtocolFamily.UNIX))(_.bind(UnixDomainSocketAddress.of(socket)))
        Files.setPosixFilePermissions(socket, PosixFilePermissions.fromString("rw-------"))
        Files.move(socket, file)
      }
      intercept[ByteFailure.Binding](s.read(id, 0, 1))
      intercept[ByteFailure.Binding](candidates(s))
      intercept[ByteFailure.Binding](scopeErase(s, id))
      assert(Files.exists(file))
    }
  }}

  test("a substituted shard or root cannot redirect effects to another directory") { fresh { outer =>
    val path = Files.createDirectory(outer.resolve("bound"), PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")))
    val root = Root(outer, path)
    val binding = root.reserve()
    root.adopt(binding)
    val moved = outer.resolve("old-root")
    val outside = Files.createDirectory(outer.resolve("outside"))
    val sentinel = Files.write(outside.resolve("sentinel"), right)
    val id = Using.resource(root.open(binding)) { s =>
      val id = put(s, token(shard), left).id
      val shardDirectory = finalPath(root.path, id).getParent
      val oldShard = outer.resolve("old-shard")
      Files.move(shardDirectory, oldShard)
      Files.createSymbolicLink(shardDirectory, outside)
      intercept[ByteFailure.Binding](s.read(id, 0, 1))
      intercept[ByteFailure.Binding](scopeErase(s, id))
      Files.delete(shardDirectory)
      Files.move(oldShard, shardDirectory)
      Files.move(path, moved)
      Files.createSymbolicLink(path, outside)
      intercept[ByteFailure.Binding](scopeErase(s, id))
      intercept[ByteFailure.Binding](root.open(binding))
      Files.delete(path)
      Files.move(moved, path)
      id
    }
    Using.resource(root.open(binding))(assertOriginal(_, id))
    assertEquals(Files.readAllBytes(sentinel).toVector, right.toVector)
  }}

  test("an untrusted writable ancestor refuses admission without a sticky bit") { fresh { parent =>
    val privateDirectory = PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------"))
    val middle = Files.createDirectory(parent.resolve("middle"), privateDirectory)
    val root = Root(parent, Files.createDirectory(middle.resolve("root"), privateDirectory))
    val binding = root.reserve()
    root.adopt(binding)
    Files.setPosixFilePermissions(parent, PosixFilePermissions.fromString("rwxrwxrwx"))
    intercept[ByteFailure.Binding](Using.resource(root.open(binding))(_ => ()))
    Files.setAttribute(parent, "unix:mode", Integer.parseInt("1777", 8))
    Using.resource(root.open(binding)) { s =>
      val id = put(s, token(shard), left).id
      assertOriginal(s, id)
      Files.setPosixFilePermissions(parent, PosixFilePermissions.fromString("rwxrwxrwx"))
      intercept[ByteFailure.Binding](s.read(id, 0, 1))
      intercept[ByteFailure.Binding](scopeErase(s, id))
      assertEquals(Files.readAllBytes(finalPath(root.path, id)).toVector, left.toVector)
    }
  }}

  private val ServiceUid = 1000
  private val ForeignUid = 1002
  private val OverflowUid = 65534
  private def access(owner: Int, octalMode: String): DirectoryAccess = DirectoryAccess(owner, Integer.parseInt(octalMode, 8))
  private def withAncestry(uid: Int, entries: Map[Path, DirectoryAccess]): ByteDiskIo = new ByteDiskIo {
    override val ancestry: AncestryFacts = new AncestryFacts {
      def processOwner(): Int = uid
      def access(directory: Path): DirectoryAccess = entries(directory)
    }
  }

  test("full ancestry refuses the sandbox's unmapped filesystem root") { unbound { root =>
    val filesystemRoot = root.path.getRoot
    val entries = Iterator.iterate(root.path)(_.getParent).takeWhile(_ != null).map { directory =>
      directory -> (if (directory == filesystemRoot) access(OverflowUid, "0750") else access(ServiceUid, "0700"))
    }.toMap
    val disk = withAncestry(ServiceUid, entries)
    intercept[ByteFailure.Binding](Using.resource(ByteFileRoot.open(root.path, disk))(_ => ()))
    Using.resource(ByteFileRoot.openFrom(root.base, root.path, disk))(_ => ())
  }}

  for ((writers, mode) <- Vector("group" -> "0770", "other users" -> "0707")) {
    test(s"an ancestor writable by $writers is refused without a sticky bit") { unbound { root =>
      val disk = withAncestry(ServiceUid, Map(root.base -> access(ServiceUid, mode), root.path -> access(ServiceUid, "0700")))
      intercept[ByteFailure.Binding](Using.resource(ByteFileRoot.openFrom(root.base, root.path, disk))(_ => ()))
    }}
  }

  test("a sticky directory owned by an unmapped uid is not trusted") { unbound { root =>
    val disk = withAncestry(ServiceUid, Map(root.base -> access(OverflowUid, "1777"), root.path -> access(ServiceUid, "0700")))
    intercept[ByteFailure.Binding](Using.resource(ByteFileRoot.openFrom(root.base, root.path, disk))(_ => ()))
  }}

  test("a trusted sticky directory protects only components with trusted owners") { unbound { root =>
    val leaf = Files.createDirectory(root.path.resolve("leaf"), PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")))
    def disk(childOwner: Int): ByteDiskIo = withAncestry(ServiceUid, Map(
      root.base -> access(0, "1777"), root.path -> access(childOwner, "0755"), leaf -> access(ServiceUid, "0700")
    ))
    intercept[ByteFailure.Binding](Using.resource(ByteFileRoot.openFrom(root.base, leaf, disk(ForeignUid)))(_ => ()))
    Using.resource(ByteFileRoot.openFrom(root.base, leaf, disk(ServiceUid)))(_ => ())
  }}

  test("a copied marker refuses an otherwise valid second root") { bound { (source, original) =>
    bound { (destination, itsOwn) =>
      val id = Using.resource(destination.open(itsOwn))(s => put(s, token(shard), left).id)
      Using.resource(destination.open(itsOwn))(assertOriginal(_, id))
      Files.copy(source.path.resolve(FileLayout.Marker), destination.path.resolve(FileLayout.Marker),
        StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.COPY_ATTRIBUTES)
      intercept[ByteFailure.Binding](destination.open(original))
      intercept[ByteFailure.Binding](destination.open(itsOwn))
    }
  }}

  test("missing or altered marker cannot serve or authorize destructive work") { bound { (root, binding) =>
    val marker = root.path.resolve(FileLayout.Marker)
    val initialMarker = Files.readAllBytes(marker)
    val id = Using.resource(root.open(binding)) { s =>
      val id = put(s, token(shard), left).id
      assert(s.tryReclaim(shard) {
        Files.write(marker, Array[Byte](1, 2))
        intercept[ByteFailure.Binding](s.erase(id))
      }.isDefined)
      intercept[ByteFailure.Binding](s.read(id, 0, 1))
      assertEquals(Files.readAllBytes(finalPath(root.path, id)).toVector, left.toVector)
      intercept[ByteFailure.Binding](root.open(binding))
      Files.write(marker, initialMarker)
      intercept[ByteFailure.Binding](s.read(id, 0, 1))
      id
    }
    Using.resource(root.open(binding))(assertOriginal(_, id))
    Files.delete(marker)
    intercept[ByteFailure.Binding](root.open(binding))
    intercept[ByteFailure.Binding](root.adopt(binding))
  }}

  for (prefix <- Vector(0, 7)) {
    test(if (prefix == 0) "an empty interrupted reservation can resume" else "a partial reservation resumes only its own binding") { unbound { root =>
      val binding = root.reserve()
      val foreign = binding.copy(archive = UUID.randomUUID())
      val stop = new ByteDiskIo {
        private var written = false
        override def write(file: FileChannel, buffer: ByteBuffer): Int =
          if (prefix == 0 || written) throw failure else { written = true; writing(file, buffer, prefix) }
      }
      injected(root.adopt(binding, stop))
      intercept[ByteFailure.Binding](root.open(binding))
      intercept[ByteFailure.Binding](root.adopt(foreign))
      root.adopt(binding)
      Using.resource(root.open(binding)) { s =>
        assertOriginal(s, put(s, token(shard), left).id)
      }
    }}
  }

  test("eligibility leaves a matching partial reservation for adoption to resume") { unbound { root =>
    val binding = root.reserve()
    val stop = new ByteDiskIo {
      private var written = false
      override def write(file: FileChannel, buffer: ByteBuffer): Int = {
        if (written) throw failure
        written = true
        writing(file, buffer, Integer.BYTES)
      }
    }
    injected(root.adopt(binding, stop))
    val before = snapshot(root.path)
    intercept[ByteFailure.Binding](root.checkAdoptable(root.reserve(binding.archive)))
    root.checkAdoptable(binding)
    assertEquals(snapshot(root.path), before)
    root.adopt(binding)
    Using.resource(root.open(binding))(_.confirmOrdinaryRoot())
  }}

  test("eligibility does not read a matching reservation's damaged recovery prefix") { unbound { root =>
    val binding = root.reserve()
    val stop = new ByteDiskIo { override def point(at: DiskPoint): Unit = if (at == DiskPoint.ReservationReady) throw failure }
    injected(root.adopt(binding, stop))
    val reservation = Using.resource(Files.list(root.path))(_.filter(_ != root.path.resolve(FileLayout.ServiceLock)).findFirst().orElseThrow())
    Files.write(reservation, Array((binding.encode.head ^ 0xff).toByte))
    val before = snapshot(root.path)
    root.checkAdoptable(binding)
    assertEquals(snapshot(root.path), before)
    intercept[ByteFailure.Binding](root.adopt(binding))
  }}

  test("eligibility does not recover the objects directory of an already linked marker") { bound { (root, binding) =>
    Files.delete(root.path.resolve(FileLayout.Objects))
    val before = snapshot(root.path)
    root.checkAdoptable(binding)
    assertEquals(snapshot(root.path), before)
    assert(intercept[ByteFailure.Io](root.adopt(binding)).getCause.isInstanceOf[NoSuchFileException])
  }}

  for (oversize <- Vector(false, true)) {
    test(if (oversize) "adoption preserves and refuses an oversized reservation" else "adoption preserves and refuses a foreign reservation prefix") { unbound { root =>
      val binding = root.reserve()
      val stop = new ByteDiskIo { override def point(at: DiskPoint): Unit = if (at == DiskPoint.ReservationReady) throw failure }
      injected(root.adopt(binding, stop))
      val reservation = Using.resource(Files.list(root.path))(_.filter(_ != root.path.resolve(FileLayout.ServiceLock)).findFirst().orElseThrow())
      val encoded = binding.encode
      val malformed = if (oversize) encoded :+ 5.toByte else Array((encoded.head ^ 0xff).toByte)
      Files.write(reservation, malformed)
      intercept[ByteFailure.Binding](root.adopt(binding))
      assertEquals(Files.readAllBytes(reservation).toVector, malformed.toVector)
      assert(!Files.exists(root.path.resolve(FileLayout.Marker)))
    }}
  }

  test("a linked marker is not admission while its adoption reservation remains") { unbound { root =>
    val binding = root.reserve()
    val stop = new ByteDiskIo { override def point(at: DiskPoint): Unit = if (at == DiskPoint.MarkerLinked) throw failure }
    injected(root.adopt(binding, stop))
    intercept[ByteFailure.Binding](root.open(binding))
    root.adopt(binding)
    Using.resource(root.open(binding))(s => assertEquals(candidates(s), Vector.empty[Candidate]))
  }}

  test("a network or user-space mount classification refuses the root") { bound { (root, binding) =>
    val denied = new ByteDiskIo { override def mountType(path: Path): String = "fuse.sshfs" }
    intercept[ByteFailure.Binding](root.open(binding, denied))
  }}

  test("a local mount need not be explicitly listed") { bound { (root, binding) =>
    val accepted = new ByteDiskIo { override def mountType(path: Path): String = "unlisted-local" }
    Using.resource(root.open(binding, accepted))(s => assertOriginal(s, put(s, token(shard), left).id))
  }}

  test("an archive error survives a staging scope and releases the physical guard") { bound { (root, binding) =>
    Using.resource(root.open(binding)) { s =>
      val commitFailed = new IOException("commit outcome unknown")
      val t = token(shard)
      val id = fixed(61)
      assert(intercept[IOException] {
        s.withStaging(t) {
          s.putWithId(t, ImmutableBytesContract.blocks(left), id)
          throw commitFailed
        }
      } eq commitFailed)
      assert(s.tryReclaim(shard)(()).isDefined)
      assertOriginal(s, id)
    }
  }}

  test("a second same-process root owner is refused without disturbing the live object") { bound { (root, binding) =>
    Using.resource(root.open(binding)) { s =>
      intercept[ByteFailure.Busy](root.open(binding))
      intercept[ByteFailure.Busy](root.openExclusive(binding))
      intercept[ByteFailure.Busy](root.adopt(binding))
      assertEquals(result(root, binding, "handoff", shard), "busy")
      assertOriginal(s, put(s, token(shard), left).id)
    }
    Using.resource(root.openExclusive(binding))(s => assert(candidates(s).nonEmpty))
  }}

  private def await[A](future: CompletableFuture[A]): A = future.get(DeadlineSeconds, TimeUnit.SECONDS)
  test("exclusive temporary creation bars competing IDs before the winner installs") { bound { (root, binding) =>
    val atLink = new CompletableFuture[Unit]()
    val go = new CompletableFuture[Unit]()
    val io = new ByteDiskIo {
      override def point(at: DiskPoint): Unit = if (at == DiskPoint.BeforeInstall) { atLink.complete(()); await(go) }
    }
    val id = fixed(901)
    Using.resource(root.open(binding, io)) { s =>
      val winner = CompletableFuture.supplyAsync(() => prepareFixed(s, id))
      try {
        await(atLink)
        intercept[ByteFailure.Collision](prepareFixed(s, id))
        assert(s.tryReclaim(shard) { fail("reclaimed a live writer's shard") }.isEmpty)
      } finally { go.complete(()); await(winner) }
      assertEquals(s.read(id, 0, right.length).toVector, right.toVector)
    }
  }}

  private final class Child(val process: Process) extends AutoCloseable {
    private val reader = new BufferedReader(new InputStreamReader(process.getInputStream, UTF_8))
    def line(): String = await(CompletableFuture.supplyAsync(() => reader.readLine()))
    def finish(): Unit = {
      process.getOutputStream.close()
      assert(process.waitFor(DeadlineSeconds, TimeUnit.SECONDS))
      assertEquals(process.exitValue(), 0)
    }
    def close(): Unit = {
      if (process.isAlive) process.destroyForcibly()
      assert(process.waitFor(DeadlineSeconds, TimeUnit.SECONDS))
      reader.close()
      process.getOutputStream.close()
    }
  }
  private def child(root: Root, binding: RootBinding, command: String, shard: Shard): Child = {
    val classpath = getClass.getClassLoader match {
      case loader: java.net.URLClassLoader => loader.getURLs.map(url => Path.of(url.toURI).toString).mkString(java.io.File.pathSeparator)
      case _ => System.getProperty("java.class.path")
    }
    val javaBinary = Path.of(System.getProperty("java.home"), "bin", "java").toString
    new Child(new ProcessBuilder(javaBinary, "-cp", classpath, "chronicle.ImmutableBytesChild", root.base.toString, root.path.toString,
      HexFormat.of().formatHex(binding.encode), command, shard.value.toString).redirectError(ProcessBuilder.Redirect.INHERIT).start())
  }
  private def result(root: Root, binding: RootBinding, command: String, shard: Shard): String =
    Using.resource(child(root, binding, command, shard)) { process =>
      val line = process.line()
      process.finish()
      line
    }

  test("shared writable service and exclusive handoff contend between processes") { bound { (root, binding) =>
    Using.resource(child(root, binding, "serve", shard)) { standby =>
      val id = ObjectId.fromHex(standby.line())
      Using.resource(root.open(binding)) { main =>
        assertEquals(main.read(id, 0, 1).toVector, Vector[Byte](42))
        assertOriginal(main, put(main, token(shard), left).id)
      }
      intercept[ByteFailure.Busy](root.openExclusive(binding))
      standby.finish()
    }
    Using.resource(root.openExclusive(binding)) { _ =>
      assertEquals(result(root, binding, "serve", shard), "busy")
    }
  }}

  test("a writer paused after prepare fences cross-process claim and erase until naming finishes") { bound { (root, binding) =>
    Using.resource(root.open(binding)) { main =>
      val t = token(shard)
      val id = main.withStaging(t) {
        val prepared = main.put(t, ImmutableBytesContract.blocks(left))
        assertEquals(result(root, binding, "reclaim", shard), "busy")
        assertEquals(result(root, binding, "reclaim", other), "acquired")
        assertOriginal(main, prepared.id)
        prepared.id
      }
      assertEquals(result(root, binding, "reclaim", shard), "acquired")
      assertOriginal(main, id)
    }
  }}

  test("shared staging admits a second process without opening reclamation") { bound { (root, binding) =>
    Using.resource(root.open(binding)) { main =>
      Using.resource(child(root, binding, "stage", shard)) { writer =>
        val id = ObjectId.fromHex(writer.line())
        val local = put(main, token(shard), left).id
        assertOriginal(main, local)
        assertEquals(main.read(id, 0, 1).toVector, Vector[Byte](42))
        assert(main.tryReclaim(shard)(()).isEmpty)
        writer.finish()
        assert(main.tryReclaim(shard)(()).isDefined)
      }
    }
  }}

  test("maintenance leadership transfers after the other process exits without release") { bound { (root, binding) =>
    Using.resource(root.open(binding)) { main =>
      Using.resource(child(root, binding, "maintain", shard)) { leader =>
        assertEquals(leader.line(), "acquired")
        assertEquals(main.tryMaintenance { fail("two leaders acquired exclusive maintenance") }, None)
      }
      assertEquals(main.tryMaintenance { assertEquals(result(root, binding, "maintain", shard), "busy"); 9 }, Some(9))
    }
  }}
}
