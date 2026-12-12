package manure.storage.postgres

import java.nio.channels.ClosedChannelException
import java.security.MessageDigest
import java.sql.Connection
import manure.*
import ponygirls.runtime.Migration
import scala.collection.mutable
import scala.util.Using

private[manure] object PostgresPayloads:
  private val PieceBytes = 64 * 1024
  private val ReadBytes = 1024 * 1024
  private val DeletePieces = 16
  private val VersionPage = 64
  private val OrphanWorkUnits = 16
  private[postgres] val Staged = 0
  private[postgres] val Live = 1
  private val Retired = 2

  private def migration(version: Int,name: String,resource: String): Migration =
    val source = getClass.getResourceAsStream(resource)
    Require(source != null,"unavailable")
    Migration(version,name,Using.resource(scala.io.Source.fromInputStream(source,"UTF-8"))(_.mkString))
  val migrations: List[Migration] = List(migration(7,"store-payloads","/007_payloads.sql"),
    migration(8,"store-payload-orphan-scan","/008_payload_orphan_scan.sql"))

  private[postgres] def key(path: Array[Byte]): Array[Byte] = MessageDigest.getInstance("SHA-256").digest(path)

  private def pieces(c: Connection,entry: Long,first: Long,last: Long): Vector[(Long,Array[Byte])] =
    Jdbc.rows(c,"SELECT piece,bytes FROM manure.payload_pieces WHERE entry=? AND piece BETWEEN ? AND ? ORDER BY piece",
      entry,first,last)(r => (r.getLong(1),r.getBytes(2)))

  /** The caller breaks large reads into blocks; sparse absent rows and short piece prefixes mean zeroes. */
  private[postgres] def fill(c: Connection,entry: Long,offset: Long,result: Array[Byte],start: Int,length: Int): Unit =
    val end = offset + length
    pieces(c,entry,offset / PieceBytes,(end-1) / PieceBytes).foreach { (number,bytes) =>
      val pieceStart = number * PieceBytes
      val from = offset.max(pieceStart)
      val count = (end.min(pieceStart+bytes.length)-from).toInt
      if count > 0 then Array.copy(bytes,(from-pieceStart).toInt,result,start+(from-offset).toInt,count)
    }


/** Fixed-offset sparse pieces. Only the version state changes at publication; immutable live versions can be
  * unlinked without deleting any pieces an open response still owns. Retired versions are the durable GC queue. */
private[manure] final class PostgresPayloads(session: PostgresPayloadSession,limits: Limits) extends Payloads,PayloadExecution.VerifyBetweenUnits:
  import PostgresPayloads.*

  private final case class Entry(id: Long,directory: Boolean,size: Option[Long])
  private final case class Version(id: Long,artifact: String,state: Int)
  private final case class OrphanScan(after: Long,through: Long)
  // Only accessed under the session monitor, including the open/retire ordering.
  private val pins = mutable.LongMap.empty[Int]
  private def read[A](body: Connection => A): A = session.unit(false)(body)
  private def change[A](body: Connection => A): A = session.unit(true)(body)

  private def id(a: Artifact): String =
    Require(a.id.matches("[0-9a-f]{32}"),"unavailable")
    a.id

  private def current(c: Connection,artifact: String,state: Int): Option[Long] =
    Jdbc.rows(c,"SELECT version FROM manure.payload_versions WHERE artifact=? AND state=? AND state<2",artifact,state)(_.getLong(1)).headOption

  private def stageVersion(c: Connection,artifact: String): Long = current(c,artifact,Staged).getOrElse {
    Jdbc.rows(c,"INSERT INTO manure.payload_versions(artifact,state) VALUES (?,?) RETURNING version",artifact,Staged)(_.getLong(1)).head
  }

  private def entry(c: Connection,version: Long,path: String): Option[Entry] =
    val bytes = Exact.utf8(path)
    Jdbc.rows(c,"SELECT entry,path,directory,size FROM manure.payload_entries WHERE version=? AND path_key=?",version,key(bytes)) { r =>
      // A maximum-length UTF-8 path does not fit a btree key. Never treat a digest match alone as identity.
      Require(java.util.Arrays.equals(r.getBytes(2),bytes),"invalid-path")
      val size = r.getLong(4)
      val logical = Option.unless(r.wasNull())(size)
      Entry(r.getLong(1),r.getBoolean(3),logical)
    }.headOption

  private def reserve(c: Connection,version: Long,path: String,directory: Boolean,size: Option[Long]): Entry =
    entry(c,version,path) match
      case Some(found) =>
        Require(found.directory == directory,"invalid-path")
        if size.contains(0L) && !found.size.contains(0L) then
          Require(found.size.isEmpty,"invalid-path")
          setSize(c,found.id,0L)
          found.copy(size = size)
        else found
      case None =>
        val admitted = Jdbc.rows(c,"UPDATE manure.payload_versions SET entries=entries+1 WHERE version=? AND entries<? RETURNING entries",
          version,limits.cleanupEntries-1)(_.getInt(1))
        Require(admitted.nonEmpty,"invalid-manifest")
        val bytes = Exact.utf8(path)
        val value: Jdbc.Param = size match
          case Some(n) => n
          case None => null
        val made = Jdbc.rows(c,"INSERT INTO manure.payload_entries(version,path_key,path,directory,size) VALUES (?,?,?,?,?) RETURNING entry",
          version,key(bytes),bytes,directory,value)(_.getLong(1)).head
        Entry(made,directory,size)

  private def setSize(c: Connection,entry: Long,size: Long): Unit =
    Jdbc.exec(c,"UPDATE manure.payload_entries SET size=? WHERE entry=?",size,entry)

  private def ancestors(path: String): Vector[String] =
    path.indices.iterator.filter(i => path.charAt(i) == '/').map(i => path.substring(0,i)).toVector

  def initialize(): Unit = () // The migration prepares the namespaces without clearing them.
  def sidecar(a: Artifact): Unit = () // Committed metadata is the only init record.

  def stage(a: Artifact): Unit =
    val artifact = id(a)
    val nodes = mutable.LinkedHashMap.empty[String,(Boolean,Option[Long])]
    def add(path: String,directory: Boolean,size: Option[Long]): Unit =
      if !nodes.contains(path) then
        Require(nodes.size < limits.cleanupEntries-1,"invalid-manifest")
        nodes.update(path,(directory,size))
    a.manifest.foreach { e =>
      Manifest.path(e.path)
      ancestors(e.path).foreach(add(_,true,None))
      add(e.path,e.directory,Option.when(!e.directory && e.size == 0)(0L))
    }
    val version = change(c => stageVersion(c,artifact))
    // Init's metadata transaction need not commit to leave a discoverable stage. Repair fills any missing nodes.
    nodes.foreach { (path,kind) => change(c => reserve(c,version,path,kind._1,kind._2)) }

  private def put(c: Connection,entry: Long,number: Long,bytes: Array[Byte]): Unit =
    Jdbc.exec(c,"INSERT INTO manure.payload_pieces(entry,piece,bytes) VALUES (?,?,?) ON CONFLICT (entry,piece) DO UPDATE SET bytes=EXCLUDED.bytes",
      entry,number,bytes)

  def write(a: Artifact,path: String,offset: Long,bytes: Array[Byte]): Unit =
    Manifest.path(path)
    require(offset >= 0 && bytes.length <= limits.chunkBytes && offset <= limits.maxFileBytes-bytes.length,"invalid write range")
    val artifact = id(a)
    change { c =>
      val version = stageVersion(c,artifact)
      val file = entry(c,version,path).getOrElse {
        ancestors(path).foreach(reserve(c,version,_,true,None))
        reserve(c,version,path,false,None)
      }
      Require(!file.directory,"invalid-path")
      val end = offset + bytes.length
      if bytes.nonEmpty then
        val first = offset / PieceBytes
        val last = (end-1) / PieceBytes
        val old = pieces(c,file.id,first,last).toMap
        var done = 0
        while done < bytes.length do
          val at = offset + done
          val number = at / PieceBytes
          val inPiece = (at % PieceBytes).toInt
          val count = math.min(bytes.length-done,PieceBytes-inPiece)
          val previous = old.get(number)
          val next = new Array[Byte](math.max(inPiece+count,previous.fold(0)(_.length)))
          previous.foreach(data => Array.copy(data,0,next,0,data.length))
          Array.copy(bytes,done,next,inPiece,count)
          put(c,file.id,number,next)
          done += count
        setSize(c,file.id,file.size.fold(end)(_.max(end)))
      else if file.size.isEmpty then setSize(c,file.id,0L)
    }

  def receiptValid(a: Artifact,r: Receipt): Boolean =
    if r.artifactId != a.id || r.offset < 0 || r.length <= 0 || r.length > limits.chunkBytes then false
    else read { c =>
      current(c,id(a),Staged).flatMap(entry(c,_,r.path)).exists { file =>
        file.size.exists { size =>
          r.length <= size-r.offset && {
            val bytes = new Array[Byte](r.length.toInt)
            fill(c,file.id,r.offset,bytes,0,bytes.length)
            SecretCodec.sha256(bytes) == r.sha256
          }
        }
      }
    }

  private def deletePieces(c: Connection,entry: Long,batch: Vector[Long]): Unit =
    val removed = Jdbc.rows(c,"DELETE FROM manure.payload_pieces WHERE entry=? AND piece BETWEEN ? AND ? RETURNING piece",
      entry,batch.head.min(batch.last),batch.head.max(batch.last))(_.getLong(1))
    Require(removed.size == batch.size,"unavailable")

  def truncateTo(a: Artifact,path: String,end: Long): Unit =
    require(end >= 0,"invalid file size")
    val artifact = id(a)
    val boundary = end / PieceBytes
    val tail = (end % PieceBytes).toInt
    val firstWhole = if tail == 0 then boundary else boundary+1
    def step(): Boolean = change { c =>
      current(c,artifact,Staged).flatMap(entry(c,_,path)) match
        case Some(file) if file.size.exists(_ > end) =>
          val fromBack = Jdbc.rows(c,"SELECT piece FROM manure.payload_pieces WHERE entry=? AND piece>=? ORDER BY piece DESC LIMIT ?",
            file.id,firstWhole,DeletePieces)(_.getLong(1))
          if fromBack.nonEmpty then
            deletePieces(c,file.id,fromBack)
            // Commit the shortened length with each removed suffix; no discarded byte can reappear on regrowth.
            setSize(c,file.id,end.max(fromBack.last * PieceBytes))
            true
          else
            if tail > 0 then pieces(c,file.id,boundary,boundary).headOption.foreach { (_,bytes) =>
              if bytes.length > tail then put(c,file.id,boundary,bytes.take(tail))
            }
            setSize(c,file.id,end)
            false
        case _ => false
    }
    while step() do ()

  def complete(a: Artifact,live: Boolean): Boolean = verified(a,live,true)
  def structureComplete(a: Artifact,live: Boolean): Boolean = verified(a,live,false)
  private def verified(a: Artifact,live: Boolean,hashes: Boolean): Boolean =
    read(c => current(c,id(a),if live then Live else Staged)).exists { version =>
      a.manifest.forall { e =>
        read(c => entry(c,version,e.path)).exists { found =>
          found.directory == e.directory && (e.directory || found.size.contains(e.size) && (!hashes || digest(found.id,e.size) == e.sha256))
        }
      }
    }

  private def digest(entry: Long,size: Long): String =
    val hash = MessageDigest.getInstance("SHA-256")
    var offset = 0L
    while offset < size do
      if Thread.currentThread().isInterrupted then throw new InterruptedException
      val bytes = new Array[Byte](math.min(ReadBytes.toLong,size-offset).toInt)
      read(c => fill(c,entry,offset,bytes,0,bytes.length))
      hash.update(bytes)
      offset += bytes.length
    SecretCodec.hex(hash.digest())

  def publish(a: Artifact,fault: String => Unit): Unit =
    val artifact = id(a)
    fault("after_tree_fsync")
    change { c =>
      val stage = current(c,artifact,Staged).getOrElse(throw DomainError("unavailable"))
      Jdbc.exec(c,"UPDATE manure.payload_versions SET state=? WHERE artifact=? AND state=? AND state<2",Retired,artifact,Live)
      Jdbc.exec(c,"UPDATE manure.payload_versions SET state=? WHERE version=?",Live,stage)
    }
    fault("after_rename")

  def forceLive(a: Artifact,fault: String => Unit): Unit = () // The switch committed synchronously.

  /** A deletion step either removes up to DeletePieces or proves the relevant piece range empty, then removes
    * one entry. Only an exhausted entry index allows deletion of the queue marker. No bytea is fetched. */
  private def reapStep(version: Long): Boolean = change { c =>
    if pins.contains(version) || Jdbc.rows(c,"SELECT 1 FROM manure.payload_versions WHERE version=? AND state=?",version,Retired)(_.getInt(1)).isEmpty then false
    else
      Jdbc.rows(c,"SELECT entry FROM manure.payload_entries WHERE version=? ORDER BY entry LIMIT 1",version)(_.getLong(1)).headOption match
        case Some(entry) =>
          val batch = Jdbc.rows(c,"SELECT piece FROM manure.payload_pieces WHERE entry=? ORDER BY piece LIMIT ?",entry,DeletePieces)(_.getLong(1))
          if batch.nonEmpty then deletePieces(c,entry,batch)
          else Require(Jdbc.rows(c,"DELETE FROM manure.payload_entries WHERE entry=? RETURNING entry",entry)(_.getLong(1)) == Vector(entry),"unavailable")
          true
        case None =>
          Require(Jdbc.rows(c,"DELETE FROM manure.payload_versions WHERE version=? RETURNING version",version)(_.getLong(1)) == Vector(version),"unavailable")
          false
  }
  private def reap(version: Long): Unit = while reapStep(version) do ()

  def cleanupStage(a: Artifact): Unit = cleanupId(id(a),false)
  def cleanup(a: Artifact): Unit = cleanupId(id(a),true)
  private def cleanupId(artifact: String,live: Boolean): Unit =
    change { c =>
      if live then Jdbc.exec(c,"UPDATE manure.payload_versions SET state=? WHERE artifact=? AND state<2",Retired,artifact)
      else Jdbc.exec(c,"UPDATE manure.payload_versions SET state=? WHERE artifact=? AND state=? AND state<2",Retired,artifact,Staged)
    }
    var after = 0L
    var more = true
    while more do
      val page = read(c => Jdbc.rows(c,"SELECT version,artifact,state FROM manure.payload_versions WHERE artifact=? AND version>? ORDER BY version LIMIT ?",
        artifact,after,VersionPage)(versionRow))
      page.foreach(v => if v.state == Retired then reap(v.id))
      page.lastOption.foreach(v => after = v.id)
      more = page.size == VersionPage

  private def versionRow(r: java.sql.ResultSet): Version = Version(r.getLong(1),r.getString(2),r.getInt(3))

  private def orphanPage(scan: OrphanScan,count: Int): Vector[Version] = read(c => Jdbc.rows(c,
    "SELECT version,artifact,state FROM manure.payload_versions WHERE version>? AND version<=? ORDER BY version LIMIT ?",
    scan.after,scan.through,count)(versionRow))

  def cleanupOrphans(known: Set[String]): Unit =
    var scan = read { c =>
      Jdbc.rows(c,"SELECT after_version,through_version FROM manure.payload_orphan_scan WHERE singleton") { r =>
        OrphanScan(r.getLong(1),r.getLong(2))
      }.headOption.getOrElse {
        val tail = Jdbc.rows(c,"SELECT version FROM manure.payload_versions ORDER BY version DESC LIMIT 1")(_.getLong(1))
        OrphanScan(0L,tail.headOption.getOrElse(0L))
      }
    }
    var versionsLeft = limits.cleanupEntries
    var workLeft = OrphanWorkUnits
    var exhausted = false
    while versionsLeft > 0 && workLeft > 0 && !exhausted do
      val count = math.min(VersionPage,versionsLeft)
      val page = orphanPage(scan,count).iterator
      workLeft -= 1
      var pending = false
      var visited = 0
      while page.hasNext && !pending && workLeft > 0 do
        val version = page.next()
        if version.state == Retired || !known(version.artifact) then
          if version.state != Retired then
            change(c => Jdbc.exec(c,"UPDATE manure.payload_versions SET state=? WHERE version=?",Retired,version.id))
            workLeft -= 1
          pending = true
          while pending && workLeft > 0 do
            pending = reapStep(version.id)
            workLeft -= 1
        if !pending then
          scan = scan.copy(after=version.id)
          visited += 1
      versionsLeft -= visited
      exhausted = !pending && !page.hasNext && (visited < count || scan.after == scan.through)
    if !exhausted && orphanPage(scan,1).nonEmpty then
      // A partially reaped version retains its marker and sorts after the checkpoint.
      change(c => Jdbc.exec(c,"""INSERT INTO manure.payload_orphan_scan(singleton,after_version,through_version) VALUES (true,?,?)
        ON CONFLICT (singleton) DO UPDATE SET after_version=EXCLUDED.after_version,through_version=EXCLUDED.through_version""",
        scan.after,scan.through))
      throw new PayloadExecution.CleanupIncomplete
    change(c => Jdbc.exec(c,"DELETE FROM manure.payload_orphan_scan WHERE singleton"))

  def open(a: Artifact,path: String): OpenedPayload = session.synchronized {
    Manifest.path(path)
    val listed = a.manifest.find(e => !e.directory && e.path == path).getOrElse(throw DomainError("not-found"))
    val (version,file) = read { c =>
      val version = current(c,id(a),Live).getOrElse(throw DomainError("unavailable"))
      val file = entry(c,version,path).filter(e => !e.directory && e.size.contains(listed.size)).getOrElse(throw DomainError("unavailable"))
      (version,file.id)
    }
    pins.update(version,pins.getOrElse(version,0)+1)
    new Opened(version,file,listed.size)
  }

  private final class Opened(version: Long,entry: Long,length: Long) extends OpenedPayload,PayloadExecution.ReadBlock:
    val readBlockBytes: Int = ReadBytes
    private var closed = false
    private def checkOpen(): Unit = if closed then throw new ClosedChannelException
    def size(): Long = synchronized { checkOpen(); length }
    def read(offset: Long,maxBytes: Int): Array[Byte] = synchronized {
      checkOpen()
      require(offset >= 0 && maxBytes >= 0 && offset <= Long.MaxValue-maxBytes,"invalid read range")
      val size = math.min(maxBytes.toLong,0L.max(length-offset)).toInt
      val output = new Array[Byte](size)
      var done = 0
      while done < size do
        val count = math.min(size-done,ReadBytes)
        PostgresPayloads.this.read(c => fill(c,entry,offset+done,output,done,count))
        done += count
      output
    }
    def close(): Unit = synchronized {
      if !closed then
        closed = true
        val last = session.synchronized {
          val remaining = pins(version)-1
          if remaining == 0 then pins.remove(version) else pins.update(version,remaining)
          remaining == 0
        }
        // If this fails, the marker remains eligible for the next sweep or start.
        if last then reap(version)
    }
