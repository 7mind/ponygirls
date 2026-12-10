package manure.storage.mongodb

import cats.effect.{IO,Resource}
import com.mongodb.client.model.{Filters,Sorts}
import java.nio.channels.ClosedChannelException
import java.security.MessageDigest
import java.util.UUID
import manure.*
import org.bson.conversions.Bson
import ponygirls.mongodb.{Doc,MongoEndpoint,MongoLimits,MongoStore,Query,ReadUnit,WriteUnit}

object MongoPayloads:
  import MongoPayloadRows.*

  /** A companion database has its own runtime head and writer. Payload commits never invalidate or wait for the
    * metadata transaction that called the port. Both use the same replica set and durability guarantees. */
  def resource(main: MongoEndpoint,limits: Limits): Resource[IO,MongoPayloads] =
    MongoStore.resource(endpoint(main),MongoLimits.production,"manure-payloads").flatMap(guarded(_,limits))

  private[mongodb] def guarded(store: MongoStore,limits: Limits): Resource[IO,MongoPayloads] =
    Resource.make(IO.blocking {
      prepare(store)
      val owner = UUID.randomUUID().toString
      store.write { unit =>
        Require(unit.in(Claims.collection).get(Claim).isEmpty,"payload-store-locked")
        Claims.insert(unit,Doc(Id -> Doc.text(Claim),Owner -> Doc.text(owner)))
      }
      new MongoPayloads(store,limits,owner)
    })(payloads => IO.blocking(payloads.release()))

/** A version owns a topology document, file lengths and sparse fixed-size byte blocks. Only the two pointers
  * are public; a version row also acts as the persistent retirement record until every dependent row is gone. */
final class MongoPayloads private (store: MongoStore,limits: Limits,owner: String) extends Payloads:
  import MongoPayloadRows.*

  private var pins = Map.empty[String,Long]
  private var released = false
  private def claimed(unit: ReadUnit): Unit =
    Require(unit.in(Claims.collection).get(Claim).exists(Claims.stored(_).text(Owner) == owner),"payload-store-locked")
  private def writing[A](work: WriteUnit => A): A =
    if released then throw new ClosedChannelException
    store.write { unit => claimed(unit); work(unit) }
  private def release(): Unit = synchronized {
    // On an uncertain commit or a crash the claim stays locked unless release actually committed.
    if !released then
      Require(pins.isEmpty,"payload-store-busy")
      try writing(unit => Claims.delete(unit,Claim)) finally released = true
  }

  // These are already prepared by acquiring the store claim; committed metadata is the only init record.
  def initialize(): Unit = ()
  def sidecar(a: Artifact): Unit = ()

  private def ensureStage(unit: WriteUnit,a: Artifact,id: String,p: Pointers): String =
    p.stage.getOrElse {
      checkedManifest(a.manifestJson)
      val version = versionPrefix(id) + UUID.randomUUID().toString
      Versions.insert(unit,Doc(Id -> Doc.text(version),Manifest -> Doc.text(a.manifestJson)))
      Heads.put(unit,p.copy(stage=Some(version)).row(id))
      version
    }
  def stage(a: Artifact): Unit = synchronized {
    val id = artifactId(a.id)
    writing { unit => ensureStage(unit,a,id,pointers(unit,id)); () }
  }

  private def versionManifest(unit: ReadUnit,version: String): Vector[ManifestEntry] =
    val marker = unit.in(Versions.collection).get(version).getOrElse(throw DomainError("unavailable"))
    manure.Manifest.decode(Versions.stored(marker).text(MongoPayloadRows.Manifest))
  private def manifestFile(unit: ReadUnit,version: String,path: String): Option[ManifestEntry] =
    versionManifest(unit,version).find(e => e.path == path && !e.directory)
  private def size(unit: ReadUnit,version: String,entry: ManifestEntry): Option[Long] =
    length(unit,fileId(version,entry.path)).orElse(Option.when(entry.size == 0)(0L))

  def write(a: Artifact,path: String,offset: Long,bytes: Array[Byte]): Unit = synchronized {
    manure.Manifest.path(path)
    require(offset >= 0 && bytes.length <= limits.chunkBytes && offset <= limits.maxFileBytes - bytes.length,"invalid write range")
    val id = artifactId(a.id)
    writing { unit =>
      val p = pointers(unit,id)
      val entry = a.manifest.find(e => !e.directory && e.path == path).getOrElse(throw DomainError("invalid-path"))
      Require(offset <= entry.size - bytes.length,"invalid-range")
      val last = offset + bytes.length
      val startBlock = offset / PieceBytes
      val blocks = if bytes.isEmpty then 0L else (last-1L) / PieceBytes - startBlock + 1L
      // New versions have no old piece images. For an existing stage count both images of any replacement.
      // Piece keys and length-row keys never change, so each changed document costs only one index entry.
      val byteCost = if p.stage.isEmpty then VersionRowBytes + 2 * HeadRowBytes + PathRowBytes + blocks * PieceRowBytes
                     else 2 * (PathRowBytes + blocks * PieceRowBytes)
      if byteCost > UnitBytes then throw tooLarge
      val version = ensureStage(unit,a,id,p)
      val file = fileId(version,path)
      val previousSize = size(unit,version,entry)
      val nextSize = if bytes.isEmpty then previousSize.getOrElse(0L) else last.max(previousSize.getOrElse(0L))
      val lengthWrite = !previousSize.contains(nextSize)
      val changes = blocks + (if lengthWrite then 1L else 0L)
      unit.admit(changes,changes)
      val rows = unit.in(Pieces.collection)
      var done = 0
      while done < bytes.length do
        val at = offset + done
        val inPiece = (at % PieceBytes).toInt
        val count = math.min(bytes.length-done,PieceBytes-inPiece)
        val key = pieceId(file,at / PieceBytes)
        val previous = rows.get(key).fold(Array.emptyByteArray)(piece)
        val next = java.util.Arrays.copyOf(previous,math.max(previous.length,inPiece+count))
        Array.copy(bytes,done,next,inPiece,count)
        rows.put(pieceRow(key,next))
        done += count
      if lengthWrite then unit.in(Files.collection).put(lengthRow(file,nextSize))
    }
  }

  private def fill(unit: ReadUnit,file: String,offset: Long,target: Array[Byte],start: Int,count: Int): Unit =
    if count > 0 then
      val until = offset + count
      val filter = between(pieceId(file,offset / PieceBytes),pieceId(file,(until-1L) / PieceBytes + 1L))
      unit.in(Pieces.collection).foreach(Query(filter).sorted(Sorts.ascending(Id)).hinted(Sorts.ascending(Id))) { row =>
        val base = pieceNumber(Pieces.stored(row).id) * PieceBytes
        val bytes = piece(row)
        val from = base.max(offset)
        val end = (base + bytes.length).min(until)
        if end > from then Array.copy(bytes,(from-base).toInt,target,start+(from-offset).toInt,(end-from).toInt)
      }

  def receiptValid(a: Artifact,r: Receipt): Boolean = synchronized {
    if r.artifactId != a.id || r.length <= 0 || r.length > limits.chunkBytes || r.offset < 0 then false
    else store.read { unit =>
      pointers(unit,artifactId(a.id)).stage.exists { version =>
        manifestFile(unit,version,r.path).exists { entry =>
          size(unit,version,entry).exists { length =>
            if r.offset > length || r.length > length-r.offset then false
            else
              val bytes = new Array[Byte](r.length.toInt)
              fill(unit,fileId(version,r.path),r.offset,bytes,0,bytes.length)
              SecretCodec.sha256(bytes) == r.sha256
          }
        }
      }
    }
  }

  /** Delete from the high end. Each committed batch also clips the visible length, so a retry never exposes a
    * dangling tail and needs no in-memory cursor. The boundary piece is trimmed only once higher keys are gone. */
  def truncateTo(a: Artifact,path: String,end: Long): Unit = synchronized {
    require(end >= 0,"invalid file size")
    manure.Manifest.path(path)
    val id = artifactId(a.id)
    def step(unit: WriteUnit): Boolean = pointers(unit,id).stage.exists { version =>
      val file = fileId(version,path)
      length(unit,file).filter(_ > end).exists { size =>
        val inPiece = (end % PieceBytes).toInt
        val boundary = end / PieceBytes
        val firstWhole = boundary + (if inPiece == 0 then 0L else 1L)
        val range = between(pieceId(file,firstWhole),endOf(piecePrefix(file)))
        val room = budget(Pieces,PieceRowBytes,1,1,PathRowBytes)
        val deleted = removeBatch(unit,Pieces,range,Sorts.descending(Id),room)
        if deleted.nonEmpty then
          val remaining = size.min(pieceNumber(deleted.last) * PieceBytes)
          Files.put(unit,lengthRow(file,remaining))
          true
        else
          if inPiece != 0 then
            val key = pieceId(file,boundary)
            unit.in(Pieces.collection).get(key).foreach { row =>
              val data = piece(row)
              if data.length > inPiece then Pieces.put(unit,pieceRow(key,data.take(inPiece)))
            }
          Files.put(unit,lengthRow(file,end))
          false
      }
    }
    while writing(step) do ()
  }

  def complete(a: Artifact,live: Boolean): Boolean = verify(a,live,true)
  def structureComplete(a: Artifact,live: Boolean): Boolean = verify(a,live,false)
  private def verify(a: Artifact,live: Boolean,hashes: Boolean): Boolean = synchronized {
    val entries = a.manifest
    val found = store.read { unit =>
      val p = pointers(unit,artifactId(a.id))
      (if live then p.live else p.stage).flatMap { version =>
        val declared = versionManifest(unit,version)
        val byPath = declared.map(e => e.path -> e).toMap
        val paths = scala.collection.immutable.TreeSet.from(byPath.keys)
        def directory(path: String): Boolean =
          val prefix = path + "/"
          byPath.get(path).exists(_.directory) || paths.rangeFrom(prefix).headOption.exists(_.startsWith(prefix))
        val lengths = unit.in(Files.collection).all(Query(within(filePrefix(version))).hinted(Sorts.ascending(Id)))
          .map(Files.stored).map(row => row.id -> row.long(Length)).toMap
        val matches = entries.forall { entry =>
          if entry.directory then directory(entry.path)
          else byPath.get(entry.path).exists { e =>
            !e.directory && lengths.get(fileId(version,e.path)).orElse(Option.when(e.size == 0)(0L)).contains(entry.size)
          }
        }
        Option.when(matches)(version)
      }
    }
    found.exists(version => !hashes || entries.forall(e => e.directory || digest(fileId(version,e.path),e.size) == e.sha256))
  }

  private def digest(file: String,size: Long): String =
    val sha = MessageDigest.getInstance("SHA-256")
    var offset = 0L
    while offset < size do
      val bytes = new Array[Byte](math.min(ReadBytes.toLong,size-offset).toInt)
      store.read(fill(_,file,offset,bytes,0,bytes.length))
      sha.update(bytes)
      offset += bytes.length
    SecretCodec.hex(sha.digest())

  def publish(a: Artifact,fault: String => Unit): Unit = synchronized {
    writing { unit =>
      val id = artifactId(a.id)
      val p = pointers(unit,id)
      Require(p.stage.nonEmpty,"unavailable")
      Heads.put(unit,Pointers(None,p.stage).row(id))
    }
  }
  // There is no filesystem fault window. Returning from publish already means a majority journal commit.
  def forceLive(a: Artifact,fault: String => Unit): Unit = ()

  private def budget(rows: Documents,rowBytes: Long,heldDocuments: Int,heldEntries: Int,heldBytes: Long): Int =
    val docs = store.limits.unitDocuments.toLong - heldDocuments
    val entries = (store.limits.unitIndexEntries.toLong - heldEntries) / rows.entries
    val bytes = (UnitBytes - heldBytes) / rowBytes
    docs.min(entries).min(bytes).max(0L).toInt

  /** Probe only _id via its index. Counting at the writer's maximum does not fetch the BSON holding the bytes. */
  private def removeBatch(unit: WriteUnit,rows: Documents,range: Bson,order: Bson,room: Int): Vector[String] =
    val selected = unit.in(rows.collection).all(keys(range,order,room.max(1))).map(rows.stored(_).id)
    if selected.nonEmpty then
      if room == 0 then throw tooLarge
      unit.admit(selected.size,selected.size * rows.entries)
      val removed = unit.in(rows.collection).deleteAll(Filters.in(Id,selected*))
      if removed != selected.size then throw DomainError("unavailable")
    selected

  private def detach(id: String,live: Boolean): Unit = writing { unit =>
    val previous = pointers(unit,id)
    val next = Pointers(None,if live then None else previous.live)
    if next != previous then
      if next.empty then Heads.delete(unit,id)
      else Heads.put(unit,next.row(id))
  }
  private def collect(id: String,version: String): Unit =
    def step(unit: WriteUnit): Boolean =
      if pins.contains(version) || pointers(unit,id).contains(version) then false
      else
        val range = within(filePrefix(version))
        val order = Sorts.ascending(Id)
        def remove(rows: Documents,bytes: Long): Boolean =
          removeBatch(unit,rows,range,order,budget(rows,bytes,0,0,0L)).nonEmpty
        // The first nonempty batch ends this step, even if it deleted the last row in that range.
        if remove(Pieces,PieceRowBytes) || remove(Files,PathRowBytes) then true
        else
          if budget(Versions,VersionRowBytes,0,0,0L) == 0 then throw tooLarge
          unit.admit(1,Versions.entries)
          Require(unit.in(Versions.collection).delete(version),"unavailable")
          false
    while writing(step) do ()

  private def scan(range: Bson)(each: String => Unit): Unit =
    var after = Option.empty[String]
    var more = true
    while more do
      val query = after.fold(range)(last => Filters.and(range,Filters.gt(Id,last)))
      val page = store.read(_.in(Versions.collection).all(keys(query,Sorts.ascending(Id),ScanPage)).map(Versions.stored(_).id))
      page.foreach(each)
      after = page.lastOption
      more = page.size == ScanPage

  def cleanupStage(a: Artifact): Unit = cleanup(a,live=false)
  def cleanup(a: Artifact): Unit = cleanup(a,live=true)
  private def cleanup(a: Artifact,live: Boolean): Unit = synchronized {
    val id = artifactId(a.id)
    detach(id,live)
    scan(within(versionPrefix(id)))(collect(id,_))
  }
  def cleanupOrphans(known: Set[String]): Unit = synchronized {
    scan(Query.all.filter) { version =>
      val id = artifactOf(version)
      if !known(id) then detach(id,true)
      collect(id,version)
    }
  }

  def open(a: Artifact,path: String): OpenedPayload = synchronized {
    manure.Manifest.path(path)
    val entry = a.manifest.find(e => !e.directory && e.path == path).getOrElse(throw DomainError("not-found"))
    val version = store.read { unit =>
      claimed(unit)
      pointers(unit,artifactId(a.id)).live.filter { version =>
        manifestFile(unit,version,path).exists(e => size(unit,version,e).contains(entry.size))
      }.getOrElse(throw DomainError("unavailable"))
    }
    pins = pins.updated(version,pins.getOrElse(version,0L) + 1L)
    new Opened(version,fileId(version,path),entry.size)
  }

  private def unpin(version: String): Unit = synchronized {
    val count = pins(version)
    pins = if count == 1L then pins - version else pins.updated(version,count-1L)
  }
  private final class Opened(version: String,file: String,length: Long) extends OpenedPayload:
    private var closed = false
    private def check(): Unit = if closed then throw new ClosedChannelException
    def size(): Long = synchronized { check(); length }
    def read(offset: Long,maxBytes: Int): Array[Byte] = synchronized {
      check()
      require(offset >= 0 && maxBytes >= 0 && offset <= Long.MaxValue - maxBytes,"invalid read range")
      val bytes = new Array[Byte](math.min(maxBytes.toLong,math.max(0L,length-offset)).toInt)
      var done = 0
      while done < bytes.length do
        val count = math.min(ReadBytes,bytes.length-done)
        store.read(fill(_,file,offset+done,bytes,done,count))
        done += count
      bytes
    }
    def close(): Unit = synchronized {
      if !closed then
        closed = true
        unpin(version)
    }
