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

  // Both PUT and the repair writer share this artifact-wide receipt budget, including across chunk-size changes.
  private val SmallestUploadChunkBytes = 256L * KiB
  val MaximumArtifactReceipts = 1024L
  val MaximumFileBytes: Long = MaximumArtifactReceipts * SmallestUploadChunkBytes
  val MaximumManifestEntries = 2304
  val MaximumProjectionPathBytes = 16L * MiB
  private val ProjectionFramingPerPath = 512L
  private val ProjectionWordsPerScalar = 80L

  private def minimumChunkCount(size: Long): Long = if size == 0 then 0L else (size-1L)/SmallestUploadChunkBytes+1L
  private[mongodb] def receiptCapacity(limits: Limits): Long =
    MaximumArtifactReceipts.min(minimumChunkCount(limits.maxArtifactBytes)+limits.maxFilesPerArtifact-1L)

  /** A path is stored twice, in text and provenance. Per scalar allow up to three lowercased scalars at four
    * bytes each and three pairs of BSON word/count elements (21 framing bytes per pair, even with four-digit
    * array keys). The per-path allowance also covers the chunk fields and a page header even if it stands alone.
    * Keep at least half the 32 MiB retrieval unit for source metadata and non-path chunks. */
  private def projectionPathBytes(path: String): Long =
    2L * Exact.utf8(path).length + ProjectionWordsPerScalar * path.codePointCount(0,path.length) + ProjectionFramingPerPath

  private def checkEnvelope(entries: Vector[ManifestEntry],limits: Limits): Unit =
    Require(entries.size <= MaximumManifestEntries,"invalid-manifest")
    Require(entries.forall(e => e.directory || e.size <= MaximumFileBytes.min(limits.maxFileBytes)),"invalid-manifest")
    Require(entries.iterator.filterNot(_.directory).map(e => minimumChunkCount(e.size)).sum <= receiptCapacity(limits),"invalid-manifest")
    Require(entries.iterator.map(e => projectionPathBytes(e.path)).sum <= MaximumProjectionPathBytes,"invalid-manifest")

  /** A companion database has its own runtime head and writer. Payload commits never invalidate or wait for the
    * metadata transaction that called the port. Both use the same replica set and durability guarantees. */
  def resource(main: MongoEndpoint,limits: Limits): Resource[IO,MongoPayloads] =
    MongoStore.resource(endpoint(main),MongoLimits.production,"manure-payloads").flatMap(guarded(_,limits))

  private[mongodb] def guarded(store: MongoStore,limits: Limits): Resource[IO,MongoPayloads] =
    guarded(store,limits,() => ())

  private[mongodb] def guarded(store: MongoStore,limits: Limits,beforeCheckpoint: () => Unit): Resource[IO,MongoPayloads] =
    Resource.make(IO.blocking {
      prepare(store)
      val owner = UUID.randomUUID().toString
      store.write { unit =>
        Require(unit.in(Claims.collection).get(Claim).isEmpty,"payload-store-locked")
        Claims.insert(unit,Doc(Id -> Doc.text(Claim),Owner -> Doc.text(owner)))
      }
      new MongoPayloads(store,limits,owner,beforeCheckpoint)
    })(payloads => IO.blocking(payloads.release()))

/** A version owns a topology document, file lengths and sparse fixed-size byte blocks. Only the two pointers
  * are public; a version row also acts as the persistent retirement record until every dependent row is gone.
  * Verification can run between metadata units: the process gate stays held, and the companion's single durable
  * writer claim excludes another serving process even across units. Losing a database session does not release
  * the claim; only an orderly release or explicit removal after the former writer has stopped makes it available. */
final class MongoPayloads private (store: MongoStore,limits: Limits,owner: String,
    beforeCheckpoint: () => Unit) extends Payloads,PayloadExecution.VerifyBetweenUnits:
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
      val version = newVersion(unit,a,id)
      Heads.put(unit,p.copy(stage=Some(version)).row(id))
      version
    }
  private def newVersion(unit: WriteUnit,a: Artifact,id: String): String =
    checkedManifest(a.manifestJson)
    val version = versionPrefix(id) + UUID.randomUUID().toString
    Versions.insert(unit,Doc(Id -> Doc.text(version),Manifest -> Doc.text(a.manifestJson)))
    version
  def stage(a: Artifact): Unit = synchronized {
    MongoPayloads.checkEnvelope(a.manifest,limits)
    val id = artifactId(a.id)
    writing { unit => ensureStage(unit,a,id,pointers(unit,id)); () }
  }

  private def versionManifest(unit: ReadUnit,version: String): Vector[ManifestEntry] =
    val marker = unit.in(Versions.collection).get(version).getOrElse(throw DomainError("unavailable"))
    manure.Manifest.decode(Versions.stored(marker).text(MongoPayloadRows.Manifest))
  private def manifestFile(unit: ReadUnit,version: String,path: String): Option[ManifestEntry] =
    versionManifest(unit,version).find(e => e.path == path && !e.directory)
  private def visibleChunk(unit: ReadUnit): Option[Chunk] =
    chunk(unit).filter(_.accepted)
  private def size(unit: ReadUnit,file: String,entry: ManifestEntry,overlay: Option[Chunk]): Option[Long] =
    overlay.filter(_.file == file).map(_.length).orElse(length(unit,file)).orElse(Option.when(entry.size == 0)(0L))

  /** Success requires a checkpoint commit acknowledged by a majority from the journal; an unknown outcome of
    * either unit fails the call and the same range may be sent again or rewritten. The durable checkpoint alone
    * selects the whole new range or the unchanged earlier bytes, across cleanup and reopen, and receipts match
    * only their exact range and digest. Cleanup preserves accepted bytes and removes unaccepted candidates,
    * which are unreadable. */
  def write(a: Artifact,path: String,offset: Long,bytes: Array[Byte]): Unit = synchronized {
    manure.Manifest.path(path)
    require(offset >= 0 && bytes.length <= limits.chunkBytes && offset <= limits.maxFileBytes - bytes.length,"invalid write range")
    val id = artifactId(a.id)
    val entries = a.manifest
    // Normal PUTs were admitted by stage. Keep the same envelope for a direct port write that creates a stage.
    val entry = entries.find(e => !e.directory && e.path == path).getOrElse(throw DomainError("invalid-path"))
    Require(offset <= entry.size - bytes.length,"invalid-range")
    settleChunk((_,_) => true)
    val token = UUID.randomUUID().toString
    writing { unit =>
      val p = pointers(unit,id)
      val last = offset + bytes.length
      val first = offset / PieceBytes
      val blocks = if bytes.isEmpty then 0 else ((last-1L) / PieceBytes - first + 1L).toInt
      val byteCost = (if p.stage.isEmpty then VersionRowBytes else 0L) + ChunkRowBytes + blocks * PieceRowBytes
      if blocks > MaxChunkPieces || byteCost > UnitBytes then throw tooLarge
      val version = p.stage.getOrElse {
        MongoPayloads.checkEnvelope(entries,limits)
        newVersion(unit,a,id)
      }
      val file = fileId(version,path)
      val previousSize = size(unit,file,entry,None).getOrElse(0L)
      val nextSize = if bytes.isEmpty then previousSize else last.max(previousSize)
      unit.admit(blocks+1L,blocks+1L)
      val rows = unit.in(Pieces.collection)
      val candidate = unit.in(CandidatePieces.collection)
      var done = 0
      while done < bytes.length do
        val at = offset + done
        val inPiece = (at % PieceBytes).toInt
        val count = math.min(bytes.length-done,PieceBytes-inPiece)
        val key = pieceId(file,at / PieceBytes)
        val previous = rows.get(key).fold(Array.emptyByteArray)(piece)
        val next = java.util.Arrays.copyOf(previous,math.max(previous.length,inPiece+count))
        Array.copy(bytes,done,next,inPiece,count)
        candidate.insert(pieceRow(key,next))
        done += count
      unit.in(Chunks.collection).insert(Chunk(token,version,file,first,blocks,nextSize,p.stage.isEmpty,false).row)
    }
    beforeCheckpoint()
    writing { unit =>
      val c = chunk(unit).filter(c => c.token == token && !c.accepted).getOrElse(throw DomainError("unavailable"))
      if c.attach then
        val p = pointers(unit,id)
        Require(p.stage.isEmpty,"unavailable")
        Heads.put(unit,p.copy(stage=Some(c.version)).row(id))
      Chunks.put(unit,c.copy(accepted=true).row)
    }
  }

  /** Read the persistent checkpoint in the same fenced unit that discards or folds in the candidate. A lost
    * reply is not a deletion decision. Both the probe and the write budget are independent of file size. */
  private def settleChunk(wanted: (ReadUnit,Chunk) => Boolean): Unit =
    writing { unit =>
      chunk(unit).filter(wanted(unit,_)).foreach { c =>
        val expected = c.pieceIds
        val found = unit.in(CandidatePieces.collection)
          .all(keys(Query.all.filter,Sorts.ascending(Id),c.count+1)).map(CandidatePieces.stored(_).id)
        Require(found == expected,"unavailable")
        val docs = if c.accepted then 2L*c.count+2L else c.count+1L
        // Accepted folding charges the candidate deletion and both images of the destination piece.
        val bytes = (if c.accepted then 3L*c.count*PieceRowBytes+2*PathRowBytes else c.count*PieceRowBytes) + ChunkRowBytes
        if bytes > UnitBytes then throw tooLarge
        unit.admit(docs,docs)
        val candidate = unit.in(CandidatePieces.collection)
        if c.accepted then
          val base = unit.in(Pieces.collection)
          candidate.foreach(Query(Filters.in(Id,expected*))) { row => piece(row); base.put(row) }
          unit.in(Files.collection).put(lengthRow(c.file,c.length))
        if expected.nonEmpty then Require(candidate.deleteAll(Filters.in(Id,expected*)) == expected.size,"unavailable")
        Require(unit.in(Chunks.collection).delete(c.id),"unavailable")
      }
    }

  private def fill(unit: ReadUnit,file: String,offset: Long,target: Array[Byte],start: Int,count: Int,
                   overlay: Option[Chunk]): Unit =
    if count > 0 then
      val until = offset + count
      val filter = between(pieceId(file,offset / PieceBytes),pieceId(file,(until-1L) / PieceBytes + 1L))
      def read(rows: Documents): Unit =
        unit.in(rows.collection).foreach(Query(filter).sorted(Sorts.ascending(Id)).hinted(Sorts.ascending(Id))) { row =>
          val base = pieceNumber(rows.stored(row).id) * PieceBytes
          val bytes = piece(row)
          val from = base.max(offset)
          val end = (base + bytes.length).min(until)
          if end > from then Array.copy(bytes,(from-base).toInt,target,start+(from-offset).toInt,(end-from).toInt)
        }
      read(Pieces)
      if overlay.exists(_.file == file) then read(CandidatePieces)

  def receiptValid(a: Artifact,r: Receipt): Boolean = synchronized {
    if r.artifactId != a.id || r.length <= 0 || r.length > limits.chunkBytes || r.offset < 0 then false
    else store.read { unit =>
      pointers(unit,artifactId(a.id)).stage.exists { version =>
        manifestFile(unit,version,r.path).exists { entry =>
          val file = fileId(version,r.path)
          val overlay = visibleChunk(unit)
          size(unit,file,entry,overlay).exists { length =>
            if r.offset > length || r.length > length-r.offset then false
            else
              val bytes = new Array[Byte](r.length.toInt)
              fill(unit,file,r.offset,bytes,0,bytes.length,overlay)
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
    settleChunk((_,c) => artifactOf(c.version) == id && c.file == fileId(c.version,path))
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
      (if live then p.live else p.stage).map { version =>
        (version,versionManifest(unit,version),visibleChunk(unit).filter(_.version == version))
      }
    }
    // The adapter monitor keeps this selected version unchanged across structure and digest read units.
    found.exists { (version,declared,overlay) =>
      val byPath = declared.map(e => e.path -> e).toMap
      val paths = scala.collection.immutable.TreeSet.from(byPath.keys)
      def directory(path: String): Boolean =
        val prefix = path + "/"
        byPath.get(path).exists(_.directory) || paths.rangeFrom(prefix).headOption.exists(_.startsWith(prefix))
      val types = entries.forall(e => if e.directory then directory(e.path) else byPath.get(e.path).exists(!_.directory))
      types && entries.iterator.filterNot(_.directory).grouped(ScanPage).forall { batch =>
        val files = batch.map(e => fileId(version,e.path))
        val lengths = store.read { unit =>
          unit.in(Files.collection).all(Query(Filters.in(Id,files*)).hinted(Sorts.ascending(Id)))
            .map(Files.stored).map(row => row.id -> row.long(Length)).toMap
        }
        batch.iterator.zip(files).forall { (entry,file) =>
          overlay.filter(_.file == file).map(_.length).orElse(lengths.get(file))
            .orElse(Option.when(byPath(entry.path).size == 0)(0L)).contains(entry.size)
        }
      } && (!hashes || entries.forall(e => e.directory || digest(fileId(version,e.path),e.size,overlay) == e.sha256))
    }
  }

  private def digest(file: String,size: Long,overlay: Option[Chunk]): String =
    val sha = MessageDigest.getInstance("SHA-256")
    var offset = 0L
    while offset < size do
      val bytes = new Array[Byte](math.min(ReadBytes.toLong,size-offset).toInt)
      store.read(fill(_,file,offset,bytes,0,bytes.length,overlay))
      sha.update(bytes)
      offset += bytes.length
    SecretCodec.hex(sha.digest())

  def publish(a: Artifact,fault: String => Unit): Unit = synchronized {
    val id = artifactId(a.id)
    settleChunk((_,c) => !c.accepted && artifactOf(c.version) == id)
    writing { unit =>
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
  private[mongodb] def collectStep(id: String,version: String): Boolean = synchronized {
    writing { unit =>
      Require(artifactOf(version) == id,"unavailable")
      if pins.contains(version) || pointers(unit,id).contains(version) then false
      else
        Require(!chunk(unit).exists(_.version == version),"unavailable")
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
    }
  }
  private def collect(id: String,version: String): Unit =
    while collectStep(id,version) do ()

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
    settleChunk((unit,c) => artifactOf(c.version) == id && (live || !c.accepted || !pointers(unit,id).live.contains(c.version)))
    detach(id,live)
    scan(within(versionPrefix(id)))(collect(id,_))
  }
  private val OrphanScanId = "scan"
  private val After = "after"
  private val Through = "through"
  private final case class Scan(after: String,through: String):
    def row = Doc(Id -> Doc.text(OrphanScanId),After -> Doc.text(after),Through -> Doc.text(through))
  private def readScan(unit: ReadUnit): Option[Scan] =
    unit.in(OrphanScan.collection).get(OrphanScanId).map { doc =>
      val row = OrphanScan.stored(doc)
      Scan(row.text(After),row.text(Through))
    }
  private def orphanPage(scan: Scan): Vector[(String,Boolean)] = store.read { unit =>
    val range = Filters.and(Filters.gt(Id,scan.after),Filters.lte(Id,scan.through))
    val versions = unit.in(Versions.collection).all(keys(range,Sorts.ascending(Id),ScanPage)).map(Versions.stored(_).id)
    val ids = versions.map(artifactOf).distinct
    val attached = if ids.isEmpty then Map.empty else unit.in(Heads.collection).all(Query(Filters.in(Id,ids*)))
      .map(Heads.stored).map(row => row.id -> pointers(row)).toMap
    versions.map(version => (version,attached.get(artifactOf(version)).exists(_.contains(version))))
  }
  def cleanupOrphans(known: Set[String]): Unit = synchronized {
    settleChunk((_,_) => true)
    val starting = store.read { unit =>
      readScan(unit).orElse {
        unit.in(Versions.collection).first(keys(Query.all.filter,Sorts.descending(Id),1))
          .map(row => Scan("",Versions.stored(row).id))
      }
    }
    starting.foreach { initial =>
      var scan = initial
      var work = OrphanWorkUnits
      var done = false
      while !done && work > 0 do
        val page = orphanPage(scan)
        work -= 1
        var visited = 0
        var pending = false
        while !pending && visited < page.size && work > 0 do
          val (version,attached) = page(visited)
          val id = artifactOf(version)
          if !known(id) && attached then
            detach(id,true)
            work -= 1
          if (!attached || !known(id)) && !pins.contains(version) then
            pending = true
            while pending && work > 0 do
              pending = collectStep(id,version)
              work -= 1
          if !pending then
            scan = scan.copy(after=version)
            visited += 1
        done = !pending && visited == page.size && (visited < ScanPage || scan.after == scan.through)
      if !done then
        // The current version stays after the checkpoint until every dependent range has been probed.
        writing(unit => OrphanScan.put(unit,scan.row))
        throw new PayloadExecution.CleanupIncomplete
      writing(unit => OrphanScan.delete(unit,OrphanScanId))
    }
  }

  def open(a: Artifact,path: String): OpenedPayload = synchronized {
    manure.Manifest.path(path)
    val entry = a.manifest.find(e => !e.directory && e.path == path).getOrElse(throw DomainError("not-found"))
    val version = store.read { unit =>
      claimed(unit)
      pointers(unit,artifactId(a.id)).live.filter { version =>
        manifestFile(unit,version,path).exists(e => size(unit,fileId(version,path),e,visibleChunk(unit)).contains(entry.size))
      }.getOrElse(throw DomainError("unavailable"))
    }
    pins = pins.updated(version,pins.getOrElse(version,0L) + 1L)
    new Opened(version,fileId(version,path),entry.size)
  }

  private def unpin(version: String): Unit = synchronized {
    val count = pins(version)
    pins = if count == 1L then pins - version else pins.updated(version,count-1L)
  }
  private final class Opened(version: String,file: String,length: Long) extends OpenedPayload,PayloadExecution.ReadBlock:
    val readBlockBytes: Int = PieceBytes
    private var closed = false
    private def check(): Unit = if closed then throw new ClosedChannelException
    def size(): Long = synchronized { check(); length }
    def read(offset: Long,maxBytes: Int): Array[Byte] = synchronized {
      check()
      require(offset >= 0 && maxBytes >= 0 && offset <= Long.MaxValue - maxBytes,"invalid read range")
      val bytes = new Array[Byte](math.min(maxBytes.toLong,math.max(0L,length-offset)).toInt)
      var done = 0
      while done < bytes.length do
        val count = math.min(readBlockBytes,bytes.length-done)
        store.read(unit => fill(unit,file,offset+done,bytes,done,count,visibleChunk(unit)))
        done += count
      bytes
    }
    def close(): Unit = synchronized {
      if !closed then
        closed = true
        unpin(version)
    }
