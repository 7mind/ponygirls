package manure

import manure.storage.*
import java.io.IOException
import java.nio.file.{FileAlreadyExistsException, NoSuchFileException}
import java.security.MessageDigest
import scala.util.Using
import io.circe.Json

/** One opened version of a live payload file. The caller owns it until close, even after the
  * authorization unit of work and the process gate end or the artifact is deleted.
  */
trait OpenedPayload extends AutoCloseable:
  /** The size in bytes of this opened file. */
  def size(): Long
  /** Reads `maxBytes` from the byte offset, or the remaining bytes if fewer, without a shared cursor.
    * A read past or at the end returns an empty array, as does a zero-length read. The nonnegative
    * range must fit in a Long.
    */
  def read(offset: Long, maxBytes: Int): Array[Byte]
  /** Releases the opened version. Closing again is harmless; a closed handle refuses size and read. */
  override def close(): Unit

/** Synchronous blocking work, called under the service's process gate except at startup. Inputs are
  * the caller's validated artifact ids, manifest paths and chunk ranges, unless stated otherwise.
  * Payload identities are scoped by artifact id, stage/live and exact manifest path. The file system
  * confines names under the claimed root without following links; a database must isolate those keys
  * equivalently. Work is bounded by the service's limits, and byte I/O uses bounded chunks/read blocks.
  * For a persistent store, durability means surviving restart, for example via a durable commit rather
  * than fsync in a database. Payload writes may survive a failed metadata unit, but an acknowledged
  * metadata change must never depend on uncommitted payload writes. For a volatile store the same
  * ordering and visibility apply within the lifetime of the process.
  */
trait Payloads:
  /** Prepares or reopens the two namespaces for recovery without discarding existing data. The file
    * system creates and forces the staging and live directories and their parent. A backend with
    * namespaces already prepared can do nothing.
    */
  def initialize(): Unit
  /** Prepares the staged tree, including manifest directories, implicit parents and empty files.
    * Repeating this during repair preserves existing staged bytes and does not touch live content.
    * The prepared entries are durable (new directories, empty files and their containing directories
    * are forced on the file system). If init's metadata unit never commits, the stage is an orphan.
    */
  def stage(a: Artifact): Unit
  /** Writes the file system's private init record (id, owner, token id, activity and manifest; no
    * secrets), separate from payload content. It forces a temporary file, renames it atomically, and
    * forces the staging directory; a crash before metadata commits may leave an orphan record or temp.
    * Recovery trusts metadata, not this copy; a database with no separate init record can do nothing.
    */
  def sidecar(a: Artifact): Unit
  /** Writes only the given byte range in the staged file, creating it if needed and zero-filling gaps
    * logically. The bytes and their address are durable before the corresponding receipt may commit
    * (the file system forces the file, its parent and the stage root). A crash before receipt commit
    * can leave bytes without a receipt; those bytes do not count as acknowledged progress.
    */
  def write(a: Artifact, path: String, offset: Long, bytes: Array[Byte]): Unit
  /** Checks the staged bytes for the receipt's exact range and SHA-256 without changing anything.
    * An absent file, short range, mismatched digest, negative offset or length outside 1..chunkBytes
    * makes the receipt invalid. Repair drops invalid receipts; the file system also treats an I/O
    * failure reading the staged bytes as invalid. The caller checks manifest bounds separately.
    */
  def receiptValid(a: Artifact, r: Receipt): Boolean
  /** Durably removes staged bytes at and beyond `end` without changing the prefix; a missing or
    * shorter file is not created or extended. The file system forces a shortened file. Recovery
    * uses the end of the last retained receipt, or zero, and can repeat the truncation.
    */
  def truncateTo(a: Artifact, path: String, end: Long): Unit
  /** Checks the selected namespace without modifying it: the tree and all manifest entries must
    * exist with the declared types, exact lengths and file SHA-256 digests. Recovery checks live
    * first, then staged; a false result never authorizes publication from that namespace.
    */
  def complete(a: Artifact, live: Boolean): Boolean
  /** Makes the same read-only check as `complete` except for file digests. Finish uses this to
    * distinguish a structurally incomplete upload from one whose hashes do not match.
    */
  def structureComplete(a: Artifact, live: Boolean): Boolean
  /** After the publishing mark commits, promotes a verified staged tree to replace the live tree.
    * Success leaves the complete tree durably live and the staged tree gone; private staging records
    * may remain until `cleanupStage`. The file system forces the staged tree, removes any old live
    * tree, atomically renames the staged tree and forces both rename parents and the live hierarchy.
    * A database can instead commit the namespace change atomically. An interruption can leave the
    * complete tree staged or live; if neither copy verifies, recovery returns the upload to repair
    * rather than marking it ready. The fault callback exposes the file-system interruption points.
    */
  def publish(a: Artifact, fault: String => Unit): Unit
  /** Makes an already verified live tree durable before the ready mark can commit after an interrupted
    * publication. The file system forces the live tree, its containing directory and the root;
    * a database whose live publication is already durably committed can do nothing.
    */
  def forceLive(a: Artifact, fault: String => Unit): Unit
  /** Removes staging entries (including private records and temps) without removing live content.
    * Removal is durable and safe to repeat after the ready commit or an interruption. The file system
    * forces the parents of removals it performs.
    */
  def cleanupStage(a: Artifact): Unit
  /** After metadata deletion commits, durably removes both staged and live entries for the id.
    * Missing entries are harmless, and orphan cleanup can finish an interrupted deletion.
    */
  def cleanup(a: Artifact): Unit
  /** Durably removes staged and live entries (including private staging records and temps) whose ids
    * are absent from the caller's freshly revalidated set. Keeps known ids intact; interrupted passes
    * are safe to repeat. The file system forces changed directories and fails on a cleanup bound
    * rather than reporting a partial pass as complete.
    */
  def cleanupOrphans(known: Set[String]): Unit
  /** Opens only a manifest-listed regular payload file of the declared size in the live namespace.
    * Refuses invalid paths, unlisted paths, directories, missing entries and wrong sizes; it does not
    * rehash. Authorization and the ready check are the caller's. After success, the handle pins the
    * opened bytes independently of the metadata unit of work and later deletion; the caller closes
    * it. The file system pins an inode; a database must retain the opened version or its bytes.
    */
  def open(a: Artifact, path: String): OpenedPayload

final class FilesystemPayloads(root: ConfinedDirectory, limits: Limits) extends Payloads:
  private def name(value: String): RelativeName = RelativeName.parse(value)
  private def prefix(a: Artifact, live: Boolean): String =
    Require(a.id.matches("[0-9a-f]{32}"), "unavailable")
    if live then "live/" + a.id else "staging/" + a.id + "/tree"
  private def directory(value: String): Unit =
    try
      root.createDirectory(name(value))
      root.forceDirectory(name(value))
      forceParent(value)
    catch case _: FileAlreadyExistsException => root.forceDirectory(name(value))
  private def directories(value: String): Unit =
    val parts = value.split("/")
    parts.indices.foreach(i => directory(parts.take(i + 1).mkString("/")))
  private def forceParent(value: String): Unit =
    val end = value.lastIndexOf('/')
    if end < 0 then root.forceRootDirectory() else root.forceDirectory(name(value.substring(0, end)))
  private def absent(body: => Unit): Unit = try body catch case _: NoSuchFileException => ()
  private def remove(value: String): Unit = absent {
    root.removeTree(name(value), limits.cleanupEntries, 68)
    forceParent(value)
  }
  def initialize(): Unit =
    directory("staging"); directory("live"); root.forceRootDirectory()
  def stage(a: Artifact): Unit =
    val base = prefix(a, false)
    directories(base)
    a.manifest.foreach { e =>
      val path = base + "/" + e.path
      if e.directory then directories(path)
      else
        directories(path.substring(0,path.lastIndexOf('/')))
        if e.size == 0 then
          try Using.resource(root.createFile(name(path)))(_.forceFile())
          catch case _: FileAlreadyExistsException =>
            Using.resource(root.openExistingFile(name(path), ExistingFileAccess.ReadOnly)) { file =>
              Require(file.size() == 0, "invalid-path")
            }
          forceParent(path)
    }
    root.forceDirectory(name(base)); forceParent(base)
  def sidecar(a: Artifact): Unit =
    val target = "staging/" + a.id + ".json"
    val temporary = "staging/" + a.id + ".tmp"
    val value = Json.obj("artifact_id" -> Json.fromString(a.id), "owner" -> Json.fromString(a.createdByUser),
      "token" -> Json.fromString(a.createdByToken), "activity" -> Json.fromDoubleOrNull(a.lastActivityAt),
      "manifest" -> io.circe.parser.parse(a.manifestJson).getOrElse(throw DomainError("unavailable"))).noSpaces
    absent(root.deleteFile(name(temporary)))
    Using.resource(root.createFile(name(temporary))) { file => file.write(0, Exact.utf8(value)); file.forceFile() }
    root.move(name(temporary), name(target)); root.forceDirectory(name("staging"))
  def write(a: Artifact, path: String, offset: Long, bytes: Array[Byte]): Unit =
    val target = prefix(a, false) + "/" + path
    directories(target.substring(0,target.lastIndexOf('/')))
    val file = try root.openExistingFile(name(target), ExistingFileAccess.ReadWrite)
      catch case _: NoSuchFileException => root.createFile(name(target))
    Using.resource(file) { f => f.write(offset, bytes); f.forceFile() }
    forceParent(target)
    root.forceDirectory(name(prefix(a, false)))
  def receiptValid(a: Artifact, r: Receipt): Boolean =
    if r.length <= 0 || r.length > limits.chunkBytes || r.offset < 0 then false
    else try Using.resource(root.openExistingFile(name(prefix(a,false) + "/" + r.path), ExistingFileAccess.ReadOnly)) { file =>
      val bytes = file.read(r.offset, r.length.toInt)
      bytes.length == r.length && SecretCodec.sha256(bytes) == r.sha256
    }
    catch case _: IOException => false
  def truncateTo(a: Artifact, path: String, end: Long): Unit = absent {
    Using.resource(root.openExistingFile(name(prefix(a,false) + "/" + path), ExistingFileAccess.ReadWrite)) { file =>
      if file.size() > end then { file.truncate(end); file.forceFile() }
    }
  }
  def complete(a: Artifact, live: Boolean): Boolean = verified(a,live,true)
  def structureComplete(a: Artifact, live: Boolean): Boolean = verified(a,live,false)
  private def verified(a: Artifact, live: Boolean, hashes: Boolean): Boolean =
    val base = prefix(a, live)
    try
      val topology = root.tree(name(base), limits.cleanupEntries, 65).map(e => e.name.value -> e.directory).toMap
      a.manifest.forall { e =>
        if e.directory then topology.get(e.path).contains(true)
        else topology.get(e.path).contains(false) && Using.resource(root.openExistingFile(name(base + "/" + e.path), ExistingFileAccess.ReadOnly)) { file =>
          if file.size() != e.size then false
          else if !hashes then true
          else
            val hash = MessageDigest.getInstance("SHA-256")
            var offset = 0L
            while offset < e.size do
              val bytes = file.read(offset, math.min(1048576L,e.size-offset).toInt)
              Require(bytes.nonEmpty, "unavailable"); hash.update(bytes); offset += bytes.length
            SecretCodec.hex(hash.digest()) == e.sha256
        }
      }
    catch case _: IOException | _: DomainError => false
  private def forceTree(a: Artifact, live: Boolean): Unit =
    val base = prefix(a,live)
    val topology = root.tree(name(base),limits.cleanupEntries,65)
    topology.filterNot(_.directory).foreach { e =>
      Using.resource(root.openExistingFile(name(base + "/" + e.name.value), ExistingFileAccess.ReadOnly))(_.forceFile())
    }
    topology.filter(_.directory).sortBy(_.name.value.count(_ == '/')).reverse.foreach(e => root.forceDirectory(name(base + "/" + e.name.value)))
    root.forceDirectory(name(base))
  def publish(a: Artifact, fault: String => Unit): Unit =
    forceTree(a,false); fault("after_tree_fsync")
    remove(prefix(a,true))
    root.move(name(prefix(a,false)),name(prefix(a,true)))
    fault("after_rename")
    // Both rename parents, not only destination, must be durable.
    root.forceDirectory(name("staging/" + a.id)); root.forceDirectory(name("staging"))
    forceLive(a,fault)
  def forceLive(a: Artifact, fault: String => Unit): Unit =
    forceTree(a,true)
    fault("fsync_live_dir"); root.forceDirectory(name("live"))
    fault("fsync_data_dir"); root.forceRootDirectory()
  def cleanupStage(a: Artifact): Unit =
    remove("staging/" + a.id)
    absent { root.deleteFile(name("staging/" + a.id + ".json")); root.forceDirectory(name("staging")) }
    absent { root.deleteFile(name("staging/" + a.id + ".tmp")); root.forceDirectory(name("staging")) }
  def cleanup(a: Artifact): Unit =
    remove(prefix(a,true)); cleanupStage(a)
  def cleanupOrphans(known: Set[String]): Unit =
    root.cleanupChildren(name("live"),known,limits.cleanupEntries,68)
    root.cleanupChildren(name("staging"),known ++ known.map(_ + ".json") ++ known.map(_ + ".tmp"),limits.cleanupEntries,68)
    root.forceRootDirectory()
  private final class OpenedFile(file: ConfinedFile) extends OpenedPayload:
    def size(): Long = file.size()
    def read(offset: Long, maxBytes: Int): Array[Byte] = file.read(offset,maxBytes)
    def close(): Unit = file.close()

  def open(a: Artifact,path: String): OpenedPayload =
    Manifest.path(path)
    Require(a.manifest.exists(e => !e.directory && e.path == path), "not-found")
    val file = root.openExistingFile(name(prefix(a,true) + "/" + path), ExistingFileAccess.ReadOnly)
    try
      Require(file.size() == a.manifest.find(_.path == path).get.size, "unavailable")
      new OpenedFile(file)
    catch case error: Throwable =>
      try file.close() catch case closeError: Throwable => error.addSuppressed(closeError)
      throw error
