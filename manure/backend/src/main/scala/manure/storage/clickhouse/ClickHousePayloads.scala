package manure.storage.clickhouse

import cats.effect.IO
import java.nio.channels.ClosedChannelException
import java.security.MessageDigest
import java.util.Base64
import manure.*
import ponygirls.clickhouse.*

/** Sparse, versioned payload trees. Each staged INSERT is durable at its physical (stage, ordinal) address
  * before returning from `write`. In a metadata writer the references that name it and the upload receipt are
  * one commit. No reader follows a stage ID learned from an INSERT instead of from the indexed version.
  * The session owns the database writer lease for the lifetime of the service, not just for individual units.
  * The placement mark excludes filesystem services; the lease token and server expiry fence store services at
  * each commit. Together with the service's local gate this keeps the verified tree stable between units. */
private[manure] final class ClickHousePayloads(session: ClickHousePayloadSession,limits: Limits,orphanPassUnits: Int)
  extends Payloads with PayloadExecution.VerifyBetweenUnits:
  import ClickHousePayloads.*
  import ClickHousePayloadIndex as Inventory

  def this(session: ClickHousePayloadSession,limits: Limits) = this(session,limits,ClickHousePayloads.OrphanPassUnits)
  require(orphanPassUnits > 0,"invalid orphan pass budget")
  private val fileLimit = effectiveFileBytes(limits)

  private final case class Pin(count: Int,skipped: Boolean)
  private val pins = scala.collection.mutable.Map.empty[String,Pin]
  // The persisted retirement cursor may have passed a pinned version. The last close invalidates that cursor
  // without waiting for the database, and a new process starts with a different epoch because it has no pins.
  private var pinEpoch = SecretCodec.artifactId()
  private def pinnedEpoch: String = pins.synchronized(pinEpoch)
  private def pin(version: String): Unit = pins.synchronized {
    val previous = pins.getOrElse(version,Pin(0,false))
    pins.update(version,previous.copy(count=previous.count + 1))
  }
  private def unpin(version: String): Unit = pins.synchronized {
    val previous = pins(version)
    if previous.count == 1 then
      pins.remove(version)
      if previous.skipped then pinEpoch = SecretCodec.artifactId()
    else pins.update(version,previous.copy(count=previous.count - 1))
  }
  private def pinned(version: String,orphanScan: Boolean): Boolean = pins.synchronized {
    pins.get(version).exists { previous =>
      if orphanScan && !previous.skipped then pins.update(version,previous.copy(skipped=true))
      true
    }
  }

  private def id(a: Artifact): String =
    Require(a.id.matches("[0-9a-f]{32}"),"unavailable")
    a.id
  private def current(view: ReadView,a: Artifact,live: Boolean): Option[String] = version(view.get(Root,id(a)),live)
  private def fresh(view: WriteView,key: String,root: Option[Row]): String =
    val next = SecretCodec.artifactId()
    val slot = root.fold(Inventory.append(view,Inventory.Roots,key))(_.columns.n1)
    view.put(Row(Root,key,"",Columns.empty.copy(s1=next,s2=version(root,true).getOrElse(""),n1=slot)))
    next

  def initialize(): Unit = session.run(session.engine.createTables(List(Table)))
  def sidecar(a: Artifact): Unit = ()

  private def implicitDirectory(view: ReadView,v: String,path: String): Boolean =
    view.range(KeyRange(Data,entry(v,path) + "/",None,1,false)).nonEmpty
  private def validateParents(view: ReadView,v: String,path: String): Unit =
    val parts = path.split("/")
    val keys = (1 until parts.length).map(n => Data -> entry(v,parts.take(n).mkString("/")))
    keys.grouped(EntryPage).foreach { batch =>
      Require(view.getAll(batch,Nil).rows.flatten.forall(_.columns.n1 == Directory),"invalid-path")
    }
  def stage(a: Artifact): Unit = session.modify { view =>
    Require(a.manifest.forall(e => e.directory || e.size <= fileLimit),"invalid-manifest")
    val key = id(a)
    val root = view.get(Root,key)
    val existing = version(root,false)
    val v = existing.getOrElse(fresh(view,key,root))
    val manifest = SecretCodec.sha256(a.manifestJson)
    val shape = v + "/manifest"
    val previousShape = if existing.isEmpty then None else view.get(Data,shape)
    if !previousShape.exists(_.body == manifest) then
      val index = new Inventory.NewData(view,v)
      // A child is evidence of its implicit parent. Storing only explicit entries avoids multiplying path bytes.
      a.manifest.grouped(EntryPage).foreach { batch =>
        val entries = if existing.isEmpty then Vector.fill(batch.size)(None)
          else view.getAll(batch.map(e => Data -> entry(v,e.path)),Nil).rows
        batch.zip(entries).foreach { (e,stored) =>
          val expected = if e.directory then Directory else if e.size == 0 then 0L else Unwritten
          if existing.nonEmpty then validateParents(view,v,e.path)
          stored match
            case None =>
              if existing.nonEmpty && !e.directory then Require(!implicitDirectory(view,v,e.path),"invalid-path")
              index.add(entry(v,e.path))
              view.put(entryRow(v,e.path,expected))
            case Some(row) if row.columns.n1 == Unwritten && expected == 0 => view.put(entryRow(v,e.path,0L))
            case Some(row) =>
              val actual = row.columns.n1
              Require(if e.directory then actual == Directory else actual != Directory && (e.size != 0 || actual == 0),"invalid-path")
        }
      }
      if previousShape.isEmpty then index.add(shape)
      view.put(Row(Data,shape,manifest,Columns.empty))
      index.seal()
  }

  def write(a: Artifact,path: String,offset: Long,bytes: Array[Byte]): Unit =
    Manifest.path(path)
    require(offset >= 0 && bytes.length <= limits.chunkBytes && offset <= fileLimit - bytes.length,"invalid write range")
    session.modify { view =>
      val key = id(a)
      val root = view.get(Root,key)
      val v = version(root,false).getOrElse(fresh(view,key,root))
      val row = findEntry(view,v,path)
      val index = new Inventory.NewData(view,v)
      if row.isEmpty then
        validateParents(view,v,path)
        Require(!implicitDirectory(view,v,path),"invalid-path")
        index.add(entry(v,path))
      Require(!row.exists(_.columns.n1 == Directory),"invalid-path")
      val old = row.flatMap(file(v,_)).getOrElse(File(v,"",0L,0L))
      val active = if old.id.nonEmpty then old else old.copy(id=SecretCodec.artifactId())
      if bytes.nonEmpty then
        val end = offset + bytes.length
        val start = offset / PieceBytes
        val count = ((end - 1) / PieceBytes - start + 1).toInt
        val blocks = Vector.tabulate(count) { n =>
          val piece = start + n
          val inBlock = (offset - piece * PieceBytes).max(0L).toInt
          val from = (piece * PieceBytes - offset).max(0L).toInt
          val length = (bytes.length - from).min(PieceBytes - inBlock)
          (piece,inBlock,from,length)
        }
        val fragments = blocks.collect { case (piece,inBlock,_,length) if inBlock != 0 || length != PieceBytes => piece }
        val prior = load(view,active,fragments)
        val updated = blocks.map { (piece,inBlock,from,length) =>
          val previous = prior.getOrElse(piece,Array.emptyByteArray)
          val next = java.util.Arrays.copyOf(previous,previous.length.max(inBlock + length))
          Array.copy(bytes,from,next,inBlock,length)
          piece -> next
        }
        record(view,index,active,updated)
        putFile(view,path,active.copy(size=old.size.max(end)))
      else putFile(view,path,active)
      index.seal()
    }

  def receiptValid(a: Artifact,r: Receipt): Boolean =
    if r.artifactId != a.id || r.offset < 0 || r.length <= 0 || r.length > limits.chunkBytes then false
    else
      // Never validate a stage that is only named by the current writer's uncommitted changes.
      session.checkDeadline()
      session.run(session.reading { view =>
        current(view,a,false).flatMap(fileAt(view,_,r.path)).exists { f =>
          r.length <= f.size - r.offset && {
            val bytes = new Array[Byte](r.length.toInt)
            try
              copyInto(load(view,f,indices(r.offset,bytes.length)),r.offset,bytes,0,bytes.length)
              SecretCodec.sha256(bytes) == r.sha256
            catch case error: DomainError if error.code == "unavailable" => false
          }
        }
      })

  def truncateTo(a: Artifact,path: String,end: Long): Unit =
    require(end >= 0,"invalid file size")
    session.modify { view =>
      current(view,a,false).foreach { v =>
        val row = findEntry(view,v,path)
        Require(!row.exists(_.columns.n1 == Directory),"invalid-path")
        row.flatMap(file(v,_)).filter(_.size > end).foreach { old =>
          val next = old.copy(size=end,cut=Math.addExact(old.cut,1L))
          val index = new Inventory.NewData(view,v)
          val boundary = end / PieceBytes
          val tail = (end % PieceBytes).toInt
          if tail != 0 then
            val prefix = load(view,old,Vector(boundary)).get(boundary)
            prefix.foreach(bytes => record(view,index,next,Vector(boundary -> bytes.take(tail))))
          val masks = coverSuffix(boundary + (if tail == 0 then 0 else 1)).map(maskKey(next,_)).toVector
          inventoryNew(view,index,masks)
          masks.foreach(key => view.put(Row(Data,key,"",Columns.empty.copy(n2=next.cut))))
          putFile(view,path,next)
          index.seal()
        }
      }
    }

  // The caller's gate and the store lease protect this tree across independent, answer-bounded read units.
  private def hash(f: File): String =
    val digest = MessageDigest.getInstance("SHA-256")
    var offset = 0L
    while offset < f.size do
      if Thread.currentThread().isInterrupted then throw new InterruptedException
      val count = (f.size - offset).min(ReadPieces.toLong * PieceBytes).toInt
      val data = session.inspect(view => load(view,f,indices(offset,count)))
      val bytes = new Array[Byte](count)
      copyInto(data,offset,bytes,0,count)
      digest.update(bytes)
      offset += count
    SecretCodec.hex(digest.digest())
  private def verify(a: Artifact,live: Boolean,hashes: Boolean): Boolean =
    require(session.scope.isEmpty,"tree verification inside a metadata unit")
    session.inspect(current(_,a,live)).exists { v =>
      a.manifest.grouped(EntryPage).forall { batch =>
        val files = session.inspect { view =>
          val rows = view.getAll(batch.map(e => Data -> entry(v,e.path)),Nil).rows
          batch.zip(rows).map { (e,row) =>
            if e.directory then
              if row.fold(implicitDirectory(view,v,e.path))(_.columns.n1 == Directory) then Some(None) else None
            else row.flatMap(file(v,_)).filter(_.size == e.size).map(f => Some((f,e.sha256)))
          }
        }
        files.forall(_.exists(_.forall((f,sha) => !hashes || hash(f) == sha)))
      }
    }
  def complete(a: Artifact,live: Boolean): Boolean =
    try verify(a,live,true)
    catch case error: DomainError if error.code == "unavailable" => false
  def structureComplete(a: Artifact,live: Boolean): Boolean = verify(a,live,false)

  def publish(a: Artifact,fault: String => Unit): Unit = session.modify { view =>
    val key = id(a)
    val root = view.get(Root,key).filter(_.columns.s1.nonEmpty).getOrElse(throw DomainError("unavailable"))
    version(Some(root),true).foreach(retire(view,key,_))
    view.put(root.copy(columns=root.columns.copy(s1="",s2=root.columns.s1)))
  }
  def forceLive(a: Artifact,fault: String => Unit): Unit = ()

  private def retire(view: WriteView,key: String,v: String): Unit =
    val marker = key + "/" + v
    val count = Inventory.dataSize(view,v)
    require(count > 0,"missing retired payload inventory")
    val global = Inventory.append(view,Inventory.Retirements,marker)
    val local = Inventory.append(view,Inventory.retirementsOf(key),marker)
    view.put(Row(Retired,marker,v,Columns.empty.copy(s1=global.toString,s2=local.toString,n2=count)))
  private def requireRow(view: ReadView,kind: String,key: String): Row =
    view.get(kind,key).getOrElse(throw new IllegalStateException("missing indexed payload row"))
  private def detach(view: WriteView,root: Row,removeLive: Boolean): Unit =
    version(Some(root),false).foreach(retire(view,root.key,_))
    if removeLive then version(Some(root),true).foreach(retire(view,root.key,_))
    else if root.columns.s1.nonEmpty && root.columns.s2.nonEmpty then view.put(root.copy(columns=root.columns.copy(s1="")))
    if removeLive || root.columns.s2.isEmpty then
      Inventory.remove(view,Inventory.Roots,root.columns.n1,root.key) { (key,n) =>
        val moved = requireRow(view,Root,key)
        view.put(moved.copy(columns=moved.columns.copy(n1=n)))
      }
      view.delete(Root,root.key)

  private def finalizeRetirement(view: WriteView,marker: Row): Unit =
    val artifact = marker.key.takeWhile(_ != '/')
    Inventory.remove(view,Inventory.Retirements,marker.columns.s1.toLong,marker.key) { (key,n) =>
      val moved = requireRow(view,Retired,key)
      view.put(moved.copy(columns=moved.columns.copy(s1=n.toString)))
    }
    Inventory.remove(view,Inventory.retirementsOf(artifact),marker.columns.s2.toLong,marker.key) { (key,n) =>
      val moved = requireRow(view,Retired,key)
      view.put(moved.copy(columns=moved.columns.copy(s2=n.toString)))
    }
    Inventory.deleteSize(view,marker.body)
    view.delete(Retired,marker.key)

  private def pruningStep(view: WriteView,directory: String,position: Long): Option[Long] =
    Inventory.next(view,directory,position).map { key =>
      val marker = requireRow(view,Retired,key)
      val v = marker.body
      if pinned(v,directory == Inventory.Retirements) then position + 1
      else
        val cursor = marker.columns.n1
        val count = marker.columns.n2
        require(cursor >= 0 && cursor <= count,"invalid payload retirement cursor")
        if cursor == count then finalizeRetirement(view,marker)
        else
          require(cursor % Inventory.Page == 0,"misaligned payload retirement cursor")
          val page = cursor / Inventory.Page
          val keys = Inventory.dataPage(view,v,page)
          require(keys.size == (count - cursor).min(Inventory.Page.toLong) && keys.distinct.size == keys.size &&
            keys.forall(_.startsWith(v + "/")),"invalid payload retirement page")
          // All names are inventoried in the same commit that creates them. No range over a retired version,
          // reads of payload columns, or reprobe of a previously deleted page is needed to advance the marker.
          keys.foreach(view.delete(Data,_))
          Inventory.deletePage(view,v,page)
          view.put(marker.copy(columns=marker.columns.copy(n1=cursor + keys.size)))
        position
    }

  private def drain(directory: String,position: Long): IO[Unit] =
    session.writing(pruningStep(_,directory,position)).flatMap {
      case Some(next) => drain(directory,next)
      case None => IO.unit
    }
  private def clean(a: Artifact,removeLive: Boolean): Unit =
    val key = id(a)
    session.run(session.writing { view =>
      view.get(Root,key).foreach(detach(view,_,removeLive))
    } *> drain(Inventory.retirementsOf(key),0L))
  def cleanupStage(a: Artifact): Unit = clean(a,false)
  def cleanup(a: Artifact): Unit = clean(a,true)

  private def orphanStep(view: WriteView,known: Set[String],from: Long): Option[Long] =
    val page = Inventory.page(view,Inventory.Roots,from)
    val orphan = page.indexWhere(key => !known(key) && view.get(ManureKinds.Artifact,key).isEmpty)
    if orphan >= 0 then
      val row = requireRow(view,Root,page(orphan))
      require(row.columns.n1 == from + orphan,"invalid indexed payload root")
      detach(view,row,true)
      Some(from + orphan)
    else Option.when(page.size == Inventory.Page)(from + page.size)
  // One checkpoint per metadata unit. The service supplies fresh known IDs after each incomplete pass.
  private def cleanupStep(view: WriteView,known: Set[String]): Boolean =
    val checkpoint = Inventory.checkpoint(view)
    val scan = checkpoint.getOrElse(Inventory.Checkpoint(Inventory.Roots,0L,""))
    val more = scan.directory match
      case Inventory.Roots => orphanStep(view,known,scan.position).map(at => scan.copy(position=at))
        .orElse(Inventory.next(view,Inventory.Retirements,0L).map(_ => Inventory.Checkpoint(Inventory.Retirements,0L,pinnedEpoch)))
      case Inventory.Retirements =>
        val epoch = pinnedEpoch
        val position = if scan.pinEpoch == epoch then scan.position else 0L
        // Recheck before declaring completion: a last close can race the directory read.
        pruningStep(view,scan.directory,position).orElse(Option.when(epoch != pinnedEpoch)(0L))
          .map(at => scan.copy(position=at,pinEpoch=epoch))
      case _ => throw new IllegalStateException("invalid payload cleanup directory")
    more match
      case Some(next) =>
        Inventory.checkpoint(view,next)
        true
      case None =>
        if checkpoint.isDefined then Inventory.clearCheckpoint(view)
        false

  private def cleanupPass(known: Set[String],left: Int): IO[Unit] =
    if left == 0 then IO.raiseError(new PayloadExecution.CleanupIncomplete)
    else session.writing(cleanupStep(_,known)).flatMap(more => if more then cleanupPass(known,left - 1) else IO.unit)

  def cleanupOrphans(known: Set[String]): Unit = session.scope match
    case Some(scope) =>
      val view = scope.writer.getOrElse(throw new IllegalStateException("orphan cleanup within a read"))
      // Small sweeps finish in one pass. Its remaining bounded units run after the metadata writer releases
      // the queue, while the service still holds the gate. Each detach also checks the current artifact row.
      if cleanupStep(view,known) then scope.afterCommit(cleanupPass(known,orphanPassUnits - 1))
    case None =>
      session.run(cleanupPass(known,orphanPassUnits))

  def open(a: Artifact,path: String): OpenedPayload =
    Manifest.path(path)
    val e = a.manifest.find(e => !e.directory && e.path == path).getOrElse(throw DomainError("not-found"))
    session.inspect { view =>
      val f = current(view,a,true).flatMap(fileAt(view,_,path)).filter(_.size == e.size)
        .getOrElse(throw DomainError("unavailable"))
      pin(f.version)
      new Opened(f)
    }

  private final class Opened(file: File) extends OpenedPayload with PayloadExecution.ReadBlock:
    // Leave room for an unaligned first piece without needing a second query for the same HTTP read.
    val readBlockBytes: Int = (ReadPieces - 1) * PieceBytes
    private var closed = false
    private var cached = Map.empty[Long,Array[Byte]]
    private def check(): Unit = if closed then throw new ClosedChannelException
    def size(): Long = synchronized { check(); file.size }
    def read(offset: Long,maxBytes: Int): Array[Byte] = synchronized {
      check()
      require(offset >= 0 && maxBytes >= 0 && offset <= Long.MaxValue - maxBytes,"invalid read range")
      val length = maxBytes.toLong.min((file.size - offset).max(0L)).toInt
      val result = new Array[Byte](length)
      var done = 0
      while done < length do
        val at = offset + done
        val count = interval(at,length - done)
        val needed = indices(at,count)
        val missing = needed.filterNot(cached.contains)
        val available = if missing.isEmpty then cached else cached.filter((i,_) => needed.contains(i)) ++
          session.run(session.reading(view => load(view,file,missing)))
        copyInto(available,at,result,done,count)
        cached = Map(needed.last -> available.getOrElse(needed.last,Array.emptyByteArray))
        done += count
      result
    }
    def close(): Unit = synchronized { if !closed then { closed = true; cached = Map.empty; unpin(file.version) } }

private[manure] object ClickHousePayloads:
  private[clickhouse] val Root = "manure.payload.root"
  private[clickhouse] val Data = "manure.payload.data"
  private[clickhouse] val Retired = "manure.payload.retired"
  private val Namespace = "manure.payload"
  private[clickhouse] val Table = StagedTable("manure_payload_bytes",List(StagedColumn.Text("payload")),List(StageNames.s1(Data)))
  private val Encode = Base64.getUrlEncoder
  private val Decode = Base64.getUrlDecoder
  private val PieceShift = 20
  private[clickhouse] val PieceBytes = 1 << PieceShift
  // At the minimum 256 KiB chunk size, a 64 MiB file has at most one full page of receipts per scan.
  val SupportedFileBytes: Long = 64L * PieceBytes
  def effectiveFileBytes(limits: Limits): Long = limits.maxFileBytes.min(SupportedFileBytes)
  private val PieceCount = 1L << (java.lang.Long.SIZE - 1 - PieceShift)
  private val PieceDigits = (PieceCount - 1).toString.length
  private val ReadPieces = 8
  private val OrphanPassUnits = 16
  private val EntryPage = 32
  private val MaskPage = 4 // At most 4 * 44 keys (getAll permits 256).
  private[clickhouse] val Unwritten = -1L
  private[clickhouse] val Directory = -2L
  private[clickhouse] def entry(version: String,path: String): String = version + "/e/" + path

  import ClickHousePayloadIndex as Inventory
  private[clickhouse] final case class File(version: String,id: String,size: Long,cut: Long)
  private[clickhouse] def version(row: Option[Row],live: Boolean): Option[String] =
    row.map(r => if live then r.columns.s2 else r.columns.s1).filter(_.nonEmpty)
  private[clickhouse] def findEntry(view: ReadView,v: String,path: String): Option[Row] = view.get(Data,entry(v,path))
  private[clickhouse] def file(v: String,row: Row): Option[File] =
    Option.when(row.columns.n1 >= 0)(File(v,row.columns.s2,row.columns.n1,row.columns.n2))
  private def fileAt(view: ReadView,v: String,path: String): Option[File] = findEntry(view,v,path).flatMap(file(v,_))
  private[clickhouse] def entryRow(v: String,path: String,size: Long): Row =
    Row(Data,entry(v,path),"",Columns.empty.copy(n1=size))

  private[clickhouse] def putFile(view: WriteView,path: String,f: File): Unit =
    view.put(entryRow(f.version,path,f.size).copy(columns=Columns.empty.copy(s2=f.id,n1=f.size,n2=f.cut)))

  private def inventoryNew(view: WriteView,index: Inventory.NewData,keys: Vector[String]): Unit =
    val present = view.getAll(keys.map(Data -> _),Nil).rows
    keys.zip(present).foreach { (key,row) => if row.isEmpty then index.add(key) }
  private[clickhouse] def record(view: WriteView,index: Inventory.NewData,f: File,pieces: Vector[(Long,Array[Byte])]): Unit =
    if pieces.nonEmpty then
      inventoryNew(view,index,pieces.map((n,_) => pieceKey(f,n)))
      val stage = view.staging.open(Table,Namespace,f.version)
      stage.insert(pieces.zipWithIndex.map { case ((_,bytes),i) =>
        require(bytes.nonEmpty && bytes.length <= PieceBytes,"invalid payload piece")
        StagedRow(i.toLong,List(StagedValue.Text(Encode.encodeToString(bytes))))
      })
      val name = view.record(stage)
      pieces.zipWithIndex.foreach { case ((piece,bytes),i) =>
        val key = pieceKey(f,piece)
        view.put(Row(Data,key,i.toString,Columns.empty.copy(s1=name,n1=bytes.length,n2=f.cut)))
      }

  // Equal-width ordinals make each SnapshotTable prefix an exact key, including 1 versus 10.
  private def pieceKey(f: File,piece: Long): String =
    val digits = java.lang.Long.toString(piece)
    f.version + "/p/" + f.id + "/" + ("0" * (PieceDigits - digits.length)) + digits
  private def maskKey(f: File,node: Long): String = f.version + "/t/" + f.id + "/" + node.toString
  // Prefix decomposition of a deleted suffix. A lookup needs at most one marker per level, even after many cuts.
  private def masks(piece: Long): Vector[Long] = Iterator.iterate(PieceCount + piece)(_ >>> 1).takeWhile(_ != 0L).toVector
  private def coverSuffix(start: Long): Iterator[Long] = Iterator.unfold(start) { at =>
    Option.when(at < PieceCount) {
      val size = if at == 0 then PieceCount else java.lang.Long.lowestOneBit(at)
      ((PieceCount + at) / size,at + size)
    }
  }
  private def visible(view: ReadView,f: File,pieces: Vector[Long]): Vector[(Long,Row)] =
    val keys = pieces.map(piece => Data -> pieceKey(f,piece))
    val found = view.getAll(keys,Nil).rows.zip(pieces).collect { case (Some(row),piece) => (piece,row) }
    val beforeCut = found.filter(_._2.columns.n2 < f.cut)
    val cut = beforeCut.grouped(MaskPage).flatMap { batch =>
      val keys = batch.flatMap((p,_) => masks(p).map(n => Data -> maskKey(f,n))).distinct
      view.getAll(keys,Nil).rows.flatten.map(row => row.key -> row.columns.n2)
    }.toMap
    found.filter((piece,row) => row.columns.n2 == f.cut || !masks(piece).exists(n => cut.get(maskKey(f,n)).exists(_ > row.columns.n2)))

  private[clickhouse] def load(view: ReadView,f: File,pieces: Vector[Long]): Map[Long,Array[Byte]] =
    require(pieces.size <= ReadPieces,"too many payload pieces in one answer")
    if pieces.isEmpty || f.id.isEmpty then Map.empty
    else
      val refs = visible(view,f,pieces)
      if refs.isEmpty then Map.empty
      else
        val query = SnapshotQuery(s"""SELECT p.key AS k, b.payload AS payload FROM names AS p INNER JOIN
          (SELECT stage, ordinal, payload FROM ${Table.name}
           WHERE namespace = {namespace:String} AND source = {version:String} AND stage IN (SELECT s1 FROM names)) AS b
          ON b.stage = p.s1 AND b.ordinal = toUInt32(p.body)
          LIMIT {cap:UInt64}""",List(SnapshotTable.under("names",Data,refs.toList.map(_._2.key))),
          List("namespace" -> Parameter.Text(Namespace),"version" -> Parameter.Text(f.version),"cap" -> Parameter.Whole(refs.size.toLong + 1)))
        val rows = view.select(query)(r => r.text("k") -> Decode.decode(r.text("payload")))
        val byKey = rows.toMap
        Require(rows.size == refs.size && byKey.size == refs.size,"unavailable")
        refs.map { (piece,row) =>
          val bytes = byKey.getOrElse(row.key,throw DomainError("unavailable"))
          Require(bytes.length == row.columns.n1 && bytes.length <= PieceBytes,"unavailable")
          piece -> bytes
        }.toMap

  private[clickhouse] def indices(offset: Long,length: Int): Vector[Long] =
    val first = offset / PieceBytes
    val last = (offset + length - 1) / PieceBytes
    Vector.tabulate((last - first + 1).toInt)(n => first + n)
  private[clickhouse] def copyInto(pieces: Map[Long,Array[Byte]],offset: Long,target: Array[Byte],start: Int,length: Int): Unit =
    val end = offset + length
    pieces.foreach { (piece,bytes) =>
      val base = piece * PieceBytes
      val from = offset.max(base)
      val until = end.min(base + bytes.length)
      if until > from then Array.copy(bytes,(from-base).toInt,target,start+(from-offset).toInt,(until-from).toInt)
    }
  private def interval(offset: Long,left: Int): Int = left.min(ReadPieces * PieceBytes - (offset % PieceBytes).toInt)
