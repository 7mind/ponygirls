package chronicle.storage.files

import chronicle.storage.transfer.PostgresTransferRoot.{OfflineOpening, ServingOpening}
import cats.effect.{IO, Resource}
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.{FileChannel, FileLock}
import java.nio.file.{FileAlreadyExistsException, NoSuchFileException, Path}
import java.security.SecureRandom
import java.util.UUID
import chronicle.posix.PosixScan
import scala.util.Using

/** Internal placement capability; ordinary byte-store puts do not convey archive inventory authority. */
private[chronicle] trait ReservedObjectBytes extends ImmutableBytes {
  def putReserved(expected: RootBinding, token: WriterToken, input: BoundedBlocks)(authorize: ObjectId => Unit): Prepared
  def unnamedReclaimBytes: Option[UnnamedReclaimBytes]
}

/** Private capability for reclaim backed by real serving-root and shard exclusion. */
private[chronicle] trait UnnamedReclaimBytes {
  def tryReclaim[A](shard: Shard)(work: => A): Option[A]
  def withUnnamedMaintenance[A](expected: RootBinding)(work: (() => Boolean) => A): A
  def probeUnnamed(expected: RootBinding, id: ObjectId): Unit
  def eraseUnnamed(expected: RootBinding, id: ObjectId): Unit
}

private[chronicle] final class DiskImmutableBytes private (
    val binding: RootBinding,
    private val root: ByteFileRoot,
    service: FileChannel,
    serviceKey: ByteFileRoot.Physical,
    objects: ByteFileRoot.Dir
) extends ReservedObjectBytes with UnnamedReclaimBytes with AutoCloseable {
  import ByteFileRoot.*

  private final class ShardLock(val channel: FileChannel, val key: Physical) {
    private var held: FileLock = null
    private var users = 0

    def acquire(shared: Boolean): Boolean = synchronized {
      if (held != null) {
        if (!held.isValid) throw ByteFailure.Binding("live file lock was lost")
        if (!shared || !held.isShared) false
        else { users += 1; true }
      } else lock(channel, shared) match {
        case None => false
        case Some(acquired) => held = acquired; users = 1; true
      }
    }
    def release(): Unit = synchronized {
      users -= 1
      if (users == 0) {
        val releasing = held
        held = null
        releasing.release()
      }
    }
  }
  // An independently owned incremental scan of one shard (its own open of the directory, never rewound). A name
  // that does not decode exactly abandons it and is a malformed candidate, never skipped.
  private final class Scan(val names: PosixScan) {
    def dir: Dir = names.directory
    object entries {
      def hasNext: Boolean = decoded("malformed file candidate name")(names.hasNext)
      def next(): String = decoded("malformed file candidate name")(names.next())
    }
    var position = 0L
  }
  private final case class Continuation(scan: Scan, position: Long) extends Cursor

  private val scopes = new ThreadLocal[Either[Shard, WriterToken]]()
  private val random = new SecureRandom()
  private val locks = scala.collection.mutable.Map.empty[String, ShardLock]
  private val scans = scala.collection.mutable.Map.empty[Shard, Scan]
  private var active = 0
  private var closed = false
  @volatile private var bindingFailed = false
  private val objectPath = Path.of(FileLayout.Objects)
  private val rootPath = Path.of(".")

  private def withActive[A](body: => A): A = {
    synchronized {
      if (closed) throw ByteFailure.Binding("file root is closed")
      active += 1
    }
    try body
    finally synchronized { active -= 1 }
  }
  private def usingRoot[A](operation: String)(body: => A): A = withActive { io(operation)(body) }
  /** Last check on this held handle before ordinary delivery, not protection against later changes. */
  def confirmOrdinaryRoot(): Unit = usingRoot("confirm ordinary file root") {
    if (bindingFailed) throw ByteFailure.Binding("file root binding failed; reopen required")
    try {
      root.checkServing(binding)
      confirmObjects()
    } catch { case failure: ByteFailure.Binding => bindingFailed = true; throw failure }
    if (bindingFailed) throw ByteFailure.Binding("file root binding failed; reopen required")
  }

  private def checkBoundRoot(): Unit = {
    if (bindingFailed) throw ByteFailure.Binding("file root binding failed; reopen required")
    try root.expectMarker(binding)
    catch { case failure: ByteFailure.Binding => bindingFailed = true; throw failure }
    if (bindingFailed) throw ByteFailure.Binding("file root binding failed; reopen required")
  }
  private def useLock[A](name: String, shared: Boolean)(body: => A): Option[A] = {
    val acquired = io("acquire file lock") {
      checkBoundRoot()
      val local = synchronized { locks.getOrElseUpdate(name, newLock(name)) }
      Option.when(local.acquire(shared))(local)
    }
    acquired.map { local =>
      Using.resource(new AutoCloseable {
        def close(): Unit = io("release file lock")(local.release())
      })(_ => body)
    }
  }
  // A classic record lock is dropped by the close of ANY descriptor of its inode in this process, and opening a lock file
  // closes one (the pin's, at the hand-over). So the name of a lock file is read first, without an open, and a name that
  // is the inode of the service lock or of a lock file this store already holds or caches is refused unopened.
  // (Called holding this store's monitor, so `locks` is stable.)
  private def newLock(name: String): ShardLock = {
    val held = locks.valuesIterator.map(_.key).toSet + serviceKey
    absent(regularKey(root.dir, name)).foreach { key =>
      if (held(key)) throw ByteFailure.Binding("a lock file is an alias of a lock this root holds")
    }
    val (channel, key) = keyedLockFile(root.dir, name, mayCreate = true)
    new ShardLock(channel, key)
  }
  private def scope[A](shard: Shard, state: Either[Shard, WriterToken], shared: Boolean)(body: => A): Option[A] =
    withActive {
      if (scopes.get() != null) throw ByteFailure.Busy("nested physical byte scope")
      useLock(FileLayout.shardLock(shard), shared) {
        scopes.set(state)
        try body finally scopes.remove()
      }
    }

  def withStaging[A](token: WriterToken)(body: => A): A =
    scope(token.shard, Right(token), shared = true)(body).getOrElse(throw ByteFailure.Busy("shard is in reclamation"))
  def tryReclaim[A](shard: Shard)(body: => A): Option[A] = scope(shard, Left(shard), shared = false)(body)
  def tryMaintenance[A](body: => A): Option[A] = withActive {
    if (scopes.get() != null) throw ByteFailure.Busy("maintenance leadership precedes shard scopes")
    useLock(FileLayout.MaintenanceLock, shared = false)(body)
  }

  private def shardPath(shard: Shard): Path = objectPath.resolve(shard.hex)
  private def openShard(shard: Shard): Dir = {
    val directory = child(objects, shard.hex)
    try {
      root.checkChild(shardPath(shard), directory)
      directory
    } catch { case e: Throwable => closeAfterFailure(directory, e) }
  }
  private def scanShard(shard: Shard): PosixScan = {
    val scan = scanChild(objects, shard.hex, DiskImmutableBytes.ScanBudget)
    try {
      root.checkChild(shardPath(shard), scan.directory)
      scan
    } catch { case e: Throwable => closeAfterFailure(scan, e) }
  }
  private def confirmObjects(): Unit = root.checkChild(objectPath, objects)

  def put(writerToken: WriterToken, boundedBlocks: BoundedBlocks): Prepared =
    putWithId(writerToken, boundedBlocks, ObjectId.generate(writerToken.shard, random))

  def putReserved(expected: RootBinding, token: WriterToken, input: BoundedBlocks)(authorize: ObjectId => Unit): Prepared =
    putReservedWithId(expected, token, input, ObjectId.generate(token.shard, random))(authorize)

  private[files] def putReservedWithId(expected: RootBinding, token: WriterToken, input: BoundedBlocks, id: ObjectId)
      (authorize: ObjectId => Unit): Prepared = {
    if (expected != binding) throw ByteFailure.Binding("reservation does not match the file root")
    checkPut(token, input, id)
    usingRoot("probe immutable byte names") {
      checkBoundRoot()
      confirmObjects()
      absent(openShard(id.shard)).foreach { shard =>
        Using.resource(shard) { dir =>
          val finalExists = entryExists(dir, FileLayout.finalName(id))
          val tempExists = entryExists(dir, FileLayout.temporaryName(id))
          if (finalExists || tempExists) throw ByteFailure.Collision(id)
        }
      }
      // A missing shard is an absence, not permission to create it until the archive owns this ID.
      confirmObjects()
    }
    authorize(id)
    putWithId(token, input, id)
  }

  private def checkPut(token: WriterToken, input: BoundedBlocks, id: ObjectId): Unit = {
    if (scopes.get() != Right(token)) throw ByteFailure.Busy("no matching staging scope")
    if (id.shard != token.shard) throw ByteFailure.Invalid("ID is not in the writer's shard")
    ImmutableBytes.checkLength(input.length)
  }

  private[files] def putWithId(token: WriterToken, input: BoundedBlocks, id: ObjectId): Prepared = {
    checkPut(token, input, id)
    usingRoot("prepare immutable bytes") {
      checkBoundRoot()
      val temporary = FileLayout.temporaryName(id)
      val destination = FileLayout.finalName(id)
      root.createDirectory(objectPath, objects, id.shard.hex)
      Using.resource(openShard(id.shard)) { directory =>
        try {
          val prepared = Using.resource(createFile(directory, temporary)) { file =>
            val result = ImmutableBytes.consume(id, input) { block => writeAll(file, ByteBuffer.wrap(block), root.disk) }
            root.disk.force(file, ForceTarget.Inode)
            result
          }
          root.disk.point(DiskPoint.BeforeInstall)
          root.install(shardPath(id.shard), directory, temporary, destination)
          root.disk.point(DiskPoint.AfterInstall)
          unlink(directory, temporary)
          root.force(shardPath(id.shard), directory, ForceTarget.Shard)
          // A previous creator may have stopped before forcing the shard's name.
          root.force(objectPath, objects, ForceTarget.Objects)
          root.force(rootPath, root.dir, ForceTarget.Root)
          prepared
        } catch { case _: FileAlreadyExistsException => throw ByteFailure.Collision(id) }
      }
    }
  }

  def read(id: ObjectId, offset: Long, count: Int): Array[Byte] = {
    val until = ImmutableBytes.end(offset, count)
    usingRoot("read immutable bytes") {
      checkBoundRoot()
      confirmObjects()
      val content = absent(Using.resource(openShard(id.shard)) { directory =>
        Using.resource(readFile(directory, FileLayout.finalName(id))) { file =>
          if (until > file.size()) throw ByteFailure.Short(id)
          val buffer = ByteBuffer.allocate(count)
          var at = offset
          while (buffer.hasRemaining) {
            val n = root.disk.read(file, buffer, at)
            if (n < 0) throw ByteFailure.Short(id)
            if (n == 0) throw new IOException("no progress reading a regular file")
            at += n
          }
          buffer.array()
        }
      })
      content.getOrElse(throw ByteFailure.Missing(id))
    }
  }

  def erase(id: ObjectId): Unit = {
    if (scopes.get() != Left(id.shard)) throw ByteFailure.Busy("no matching reclaim scope")
    usingRoot("erase immutable bytes") {
      checkBoundRoot()
      confirmObjects()
      absent(openShard(id.shard)) match {
        case Some(shard) => Using.resource(shard) { directory =>
          val names = Vector(FileLayout.finalName(id), FileLayout.temporaryName(id))
          // Check both before removing either; do not treat a special entry as owned bytes.
          names.foreach(name => absent(regular(directory, name)))
          names.foreach(name => absent(unlink(directory, name)))
          root.disk.point(DiskPoint.AfterUnlink)
          root.force(shardPath(id.shard), directory, ForceTarget.Shard)
        }
        case None => root.force(objectPath, objects, ForceTarget.Objects)
      }
    }
  }

  def unnamedReclaimBytes: Option[UnnamedReclaimBytes] = Some(this)

  def withUnnamedMaintenance[A](expected: RootBinding)(work: (() => Boolean) => A): A = usingRoot("unnamed byte maintenance") {
    checkUnnamedBinding(expected)
    checkBoundRoot()
    if (scopes.get() != null) throw ByteFailure.Busy("maintenance leadership precedes shard scopes")
    // Acquire leadership inside discovery only after a fresh Active check. Keep it when that
    // transaction ends, but do not create a lock file (even on a fresh root) on a frozen source.
    var leader = Option.empty[ShardLock]
    Using.resource(new AutoCloseable {
      def close(): Unit = leader.foreach(_.release())
    }) { _ => work(() => {
      if (leader.nonEmpty) throw ByteFailure.Busy("unnamed maintenance leadership already held")
      val local = synchronized { locks.getOrElseUpdate(FileLayout.MaintenanceLock, newLock(FileLayout.MaintenanceLock)) }
      leader = Option.when(local.acquire(shared = false))(local)
      leader.nonEmpty
    }) }
  }

  private def checkUnnamedBinding(expected: RootBinding): Unit =
    if (expected != binding) throw ByteFailure.Binding("unnamed reclaim does not match the file root")

  private def withUnnamedShard[A](expected: RootBinding, id: ObjectId)(work: Option[Dir] => A): A = {
    checkUnnamedBinding(expected)
    if (scopes.get() != Left(id.shard)) throw ByteFailure.Busy("no matching reclaim scope")
    usingRoot("inspect unnamed immutable bytes") {
      checkBoundRoot()
      confirmObjects()
      absent(openShard(id.shard)) match {
        case Some(shard) => Using.resource(shard)(dir => work(Some(dir)))
        case None => work(None)
      }
    }
  }

  private def unnamedNames(dir: Dir, id: ObjectId): (String, String) = {
    val finalName = FileLayout.finalName(id)
    val tempName = FileLayout.temporaryName(id)
    val destination = absent(regularKey(dir, finalName))
    val temporary = absent(regularKey(dir, tempName))
    if (destination.nonEmpty && temporary.nonEmpty && destination != temporary)
      throw ByteFailure.Binding(s"unnamed file ${id.hex} has distinct final and temporary inodes")
    (finalName, tempName)
  }

  def probeUnnamed(expected: RootBinding, id: ObjectId): Unit = withUnnamedShard(expected, id) { shard =>
    shard.foreach(dir => { val _ = unnamedNames(dir, id) })
  }

  def eraseUnnamed(expected: RootBinding, id: ObjectId): Unit = withUnnamedShard(expected, id) { shard =>
    shard.foreach { dir =>
      val (finalName, tempName) = unnamedNames(dir, id)
      absent(unlink(dir, finalName))
      root.disk.point(DiskPoint.AfterUnnamedFinal)
      absent(unlink(dir, tempName))
      root.disk.point(DiskPoint.AfterUnnamedTemporary)
      root.force(shardPath(id.shard), dir, ForceTarget.Shard)
    }
    // Force again on a retry even if both entries (or the shard) are absent. An interrupted install
    // need not have forced the shard's name in objects or the objects directory's name in root.
    root.force(objectPath, objects, ForceTarget.Objects)
    root.force(rootPath, root.dir, ForceTarget.Root)
    root.disk.point(DiskPoint.AfterUnnamedForce)
  }

  private def discard(shard: Shard): Unit = scans.remove(shard).foreach(_.names.close())
  private def candidate(dir: Dir, shard: Shard, name: String): Candidate = {
    val temporary = name.startsWith(FileLayout.TempPrefix)
    val encoded = if (temporary) name.substring(FileLayout.TempPrefix.length) else name
    val id = try ObjectId.fromHex(encoded) catch {
      case _: ByteFailure.Invalid => throw ByteFailure.Binding("malformed file candidate name")
    }
    if (id.shard != shard) throw ByteFailure.Binding("file candidate is in the wrong shard")
    regular(dir, name)
    if (temporary) Candidate.Temporary(id) else Candidate.Final(id)
  }
  def candidates(shard: Shard, after: Option[Cursor], limit: Int): CandidatePage = {
    ImmutableBytes.checkPage(limit)
    usingRoot("list immutable byte candidates") {
      checkBoundRoot()
      confirmObjects()
      scans.synchronized {
        val selected = after match {
          case None =>
            discard(shard)
            val next = absent(scanShard(shard)).map(new Scan(_))
            next.foreach(scans.update(shard, _))
            next
          case Some(Continuation(scan, position)) if scans.get(shard).contains(scan) && scan.position == position => Some(scan)
          case _ => throw ByteFailure.Invalid("foreign or expired candidate continuation")
        }
        selected.fold(CandidatePage(Vector.empty, None)) { scan =>
          try {
            root.checkChild(shardPath(shard), scan.dir)
            val found = Vector.newBuilder[Candidate]
            var visited = 0
            while (visited < limit && scan.entries.hasNext) {
              val entry = scan.entries.next()
              absent(candidate(scan.dir, shard, entry)).foreach(found += _)
              visited += 1
            }
            scan.position += visited
            val next = if (scan.entries.hasNext) Some(Continuation(scan, scan.position))
            else { discard(shard); None }
            CandidatePage(found.result(), next)
          } catch {
            case e: Throwable =>
              try discard(shard) catch { case scala.util.control.NonFatal(close) if close ne e => e.addSuppressed(close) }
              throw e
          }
        }
      }
    }
  }

  def close(): Unit = synchronized {
    if (!closed) {
      if (active != 0) throw ByteFailure.Busy("file root still has active operations")
      closed = true
      try io("close file root") {
        closeAll(scans.valuesIterator.map(_.names) ++ locks.valuesIterator.map(_.channel) ++ Iterator(objects, service, root))
      } finally release(root.physical)
    }
  }
}

private[chronicle] object DiskImmutableBytes {
  import ByteFileRoot.*

  /** Bytes of one batch of a shard or objects scan (the bound of what a scan holds at once). */
  private val ScanBudget = 32 * 1024

  /** Observe an existing root's device and inode. The caller must persist the reservation before adoption. */
  def reserve(path: Path, archive: UUID): RootBinding = reserveOpened(archive)(ByteFileRoot.open(path, ByteDiskIo))
  private[files] def reserveFrom(base: Path, path: Path, archive: UUID): RootBinding =
    reserveOpened(archive)(ByteFileRoot.openFrom(base, path, ByteDiskIo))
  private def reserveOpened(archive: UUID)(opened: => ByteFileRoot): RootBinding = io("reserve file root") {
    Using.resource(opened) { root =>
      RootBinding(FileLayout.Version, archive, UUID.randomUUID(), root.physical.device, root.physical.inode)
    }
  }

  /** Check identity, marker and entries without adopting. A pass means no root entry
    * contradicts this binding or indicates a hand-off. This neither excludes other
    * actors across the caller's commit nor validates recovery contents of an interrupted
    * adoption. Adoption can still refuse with a ByteFailure.
    */
  def checkAdoptable(path: Path, binding: RootBinding): Unit =
    checkAdoptableOpened(binding)(ByteFileRoot.open(path, ByteDiskIo))
  private[files] def checkAdoptableFrom(base: Path, path: Path, binding: RootBinding): Unit =
    checkAdoptableOpened(binding)(ByteFileRoot.openFrom(base, path, ByteDiskIo))
  private def checkAdoptableOpened(binding: RootBinding)(opened: => ByteFileRoot): Unit = io("check file root eligibility") {
    Using.resource(opened)(_.checkAdoptable(binding))
  }

  def adopt(path: Path, binding: RootBinding): Unit = adoptOpened(binding)(ByteFileRoot.open(path, ByteDiskIo))
  private[files] def adoptFrom(base: Path, path: Path, binding: RootBinding, disk: ByteDiskIo): Unit =
    adoptOpened(binding)(ByteFileRoot.openFrom(base, path, disk))
  private def adoptOpened(binding: RootBinding)(opened: => ByteFileRoot): Unit = io("adopt file root") {
    Using.resource(opened) { root =>
      root.checkAdoptable(binding)
      claim(root.physical)
      try Using.resource(lockFile(root.dir, FileLayout.ServiceLock, mayCreate = true)) { service =>
        lock(service, shared = false).getOrElse(throw ByteFailure.Busy("file root is serving or adopting"))
        root.adopt(binding)
      } finally release(root.physical)
    }
  }

  def open(path: Path, binding: RootBinding): DiskImmutableBytes = openServing(binding, shared = true)(ByteFileRoot.open(path, ByteDiskIo))
  def openExclusive(path: Path, binding: RootBinding): DiskImmutableBytes = openServing(binding, shared = false)(ByteFileRoot.open(path, ByteDiskIo))
  private[files] def openFrom(base: Path, path: Path, binding: RootBinding, shared: Boolean, disk: ByteDiskIo): DiskImmutableBytes =
    openServing(binding, shared)(ByteFileRoot.openFrom(base, path, disk))
  // The checked opener consumes the database witnesses. The path-only byte backend has no
  // authority to decide whether a stamp should be present, or whether the archive may write.
  final class Location private[files](opened: () => ByteFileRoot) {
    def offline(role: OfflineOpening): Offline = new Offline(acquire(role.binding,false,root => {
      root.checkTransfer(role.binding,role.allowed); ()
    })(opened()))
    def serving(role: ServingOpening): Resource[IO,DiskImmutableBytes] = {
      def check(root: ByteFileRoot): Unit = {
        if (root.checkTransfer(role.binding,role.required) != role.required.nonEmpty) throw ByteFailure.Binding("missing hand-off link")
      }
      Resource.fromAutoCloseable(IO.blocking(acquire(role.binding,role.shared,check)(opened()))).evalTap { disk =>
        role.admit.flatMap(_ => IO.blocking(disk.usingRoot("confirm serving authority")(check(disk.root))))
      }
    }
  }
  def location(path: Path): Location = new Location(() => ByteFileRoot.open(path, ByteDiskIo))
  private[files] def locationFrom(base: Path,path: Path,io: ByteDiskIo): Location = new Location(() => ByteFileRoot.openFrom(base,path,io))

  final class Offline private[files](disk: DiskImmutableBytes) extends AutoCloseable {
    private def use[A](action: => A): A = synchronized { disk.usingRoot("check transfer root")(action) }
    def check(allowed: Option[Sha256]): Boolean = use(disk.root.checkTransfer(disk.binding,allowed))
    def publish(digest: Sha256): Unit = use(disk.root.publish(disk.binding,digest))
    def read(id: ObjectId,offset: Long,count: Int): Array[Byte] = synchronized { disk.read(id,offset,count) }
    // There are exactly 256 possible canonical shard names. Never silently omit a non-shard.
    def shards(): Vector[Shard] = use {
      disk.confirmObjects()
      Using.resource(scanChild(disk.root.dir,FileLayout.Objects,ScanBudget)) { objects =>
        val found = Vector.newBuilder[Shard]
        while (decoded("unexpected object shard")(objects.hasNext)) {
          val name = decoded("unexpected object shard")(objects.next())
          val octet = try ObjectId.canonicalHex(name,1).head catch {
            case _: ByteFailure.Invalid => throw ByteFailure.Binding("unexpected object shard")
          }
          val shard = Shard(octet & 255)
          Using.resource(disk.openShard(shard))(_ => ())
          found += shard
        }
        found.result()
      }
    }
    def page(shard: Shard,after: Option[Cursor],limit: Int): CandidatePage = synchronized { disk.candidates(shard,after,limit) }
    def close(): Unit = synchronized { disk.close() }
  }
  private def openServing(binding: RootBinding, shared: Boolean)(opened: => ByteFileRoot): DiskImmutableBytes =
    acquire(binding,shared,_.checkServing(binding))(opened)
  private def acquire(binding: RootBinding, shared: Boolean, check: ByteFileRoot => Unit)(opened: => ByteFileRoot): DiskImmutableBytes = io("open file root") {
    val root = opened
    try {
      check(root)
      claim(root.physical)
      try {
        val (service, serviceKey) = absent(keyedLockFile(root.dir, FileLayout.ServiceLock, mayCreate = false))
          .getOrElse(throw ByteFailure.Binding("service lock missing from adopted root"))
        try {
          lock(service, shared).getOrElse(throw ByteFailure.Busy("file root is in use"))
          check(root)
          val objects = absent(child(root.dir, FileLayout.Objects))
            .getOrElse(throw ByteFailure.Binding("objects directory missing from adopted root"))
          try {
            root.checkChild(Path.of(FileLayout.Objects), objects)
            new DiskImmutableBytes(binding, root, service, serviceKey, objects)
          } catch { case e: Throwable => closeAfterFailure(objects, e) }
        } catch { case e: Throwable => closeAfterFailure(service, e) }
      } catch { case e: Throwable => release(root.physical); throw e }
    } catch { case e: Throwable => closeAfterFailure(root, e) }
  }
}
