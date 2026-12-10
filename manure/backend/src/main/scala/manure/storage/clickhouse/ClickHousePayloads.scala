package manure.storage.clickhouse

import cats.effect.IO
import java.nio.channels.ClosedChannelException
import java.security.MessageDigest
import java.util.Base64
import manure.*
import ponygirls.clickhouse.*

/** Sparse, versioned payload trees. Each staged INSERT is durable at its physical (stage, ordinal) address
  * before returning from `write`. In a metadata writer the references that name it and the upload receipt are
  * one commit. No reader follows a stage ID learned from an INSERT instead of from the indexed version. */
private[manure] final class ClickHousePayloads(session: ClickHousePayloadSession,limits: Limits) extends Payloads:
  import ClickHousePayloads.*

  private final case class File(version: String,id: String,size: Long,cut: Long)
  private val pins = scala.collection.mutable.Map.empty[String,Int]
  private def pin(version: String): Unit = pins.synchronized(pins.update(version,pins.getOrElse(version,0) + 1))
  private def unpin(version: String): Unit = pins.synchronized {
    val left = pins(version) - 1
    if left == 0 then pins.remove(version) else pins.update(version,left)
    ()
  }
  private def pinned(version: String): Boolean = pins.synchronized(pins.contains(version))

  private def id(a: Artifact): String =
    Require(a.id.matches("[0-9a-f]{32}"),"unavailable")
    a.id
  private def version(row: Option[Row],live: Boolean): Option[String] =
    row.map(r => if live then r.columns.s2 else r.columns.s1).filter(_.nonEmpty)
  private def current(view: ReadView,a: Artifact,live: Boolean): Option[String] = version(view.get(Root,id(a)),live)
  private def fresh(view: WriteView,key: String,root: Option[Row]): String =
    val next = SecretCodec.artifactId()
    view.put(Row(Root,key,"",Columns.empty.copy(s1=next,s2=version(root,true).getOrElse(""))))
    next

  def initialize(): Unit = session.run(session.engine.createTables(List(Table)))
  def sidecar(a: Artifact): Unit = ()

  private def findEntry(view: ReadView,v: String,path: String): Option[Row] = view.get(Data,entry(v,path))
  private def implicitDirectory(view: ReadView,v: String,path: String): Boolean =
    view.range(KeyRange(Data,entry(v,path) + "/",None,1,false)).nonEmpty
  private def file(v: String,row: Row): Option[File] =
    Option.when(row.columns.n1 >= 0)(File(v,row.columns.s2,row.columns.n1,row.columns.n2))
  private def fileAt(view: ReadView,v: String,path: String): Option[File] = findEntry(view,v,path).flatMap(file(v,_))
  private def entryRow(v: String,path: String,size: Long): Row =
    Row(Data,entry(v,path),"",Columns.empty.copy(n1=size))

  private def validateParents(view: ReadView,v: String,path: String): Unit =
    val parts = path.split("/")
    val keys = (1 until parts.length).map(n => Data -> entry(v,parts.take(n).mkString("/")))
    keys.grouped(EntryPage).foreach { batch =>
      Require(view.getAll(batch,Nil).rows.flatten.forall(_.columns.n1 == Directory),"invalid-path")
    }
  def stage(a: Artifact): Unit = session.modify { view =>
    val key = id(a)
    val root = view.get(Root,key)
    val existing = version(root,false)
    val v = existing.getOrElse(fresh(view,key,root))
    val manifest = SecretCodec.sha256(a.manifestJson)
    val shape = v + "/manifest"
    if existing.isEmpty || !view.get(Data,shape).exists(_.body == manifest) then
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
              view.put(entryRow(v,e.path,expected))
            case Some(row) if row.columns.n1 == Unwritten && expected == 0 => view.put(entryRow(v,e.path,0L))
            case Some(row) =>
              val actual = row.columns.n1
              Require(if e.directory then actual == Directory else actual != Directory && (e.size != 0 || actual == 0),"invalid-path")
        }
      }
      view.put(Row(Data,shape,manifest,Columns.empty))
  }

  def write(a: Artifact,path: String,offset: Long,bytes: Array[Byte]): Unit =
    Manifest.path(path)
    require(offset >= 0 && bytes.length <= limits.chunkBytes && offset <= limits.maxFileBytes - bytes.length,"invalid write range")
    session.modify { view =>
      val key = id(a)
      val root = view.get(Root,key)
      val v = version(root,false).getOrElse(fresh(view,key,root))
      val row = findEntry(view,v,path)
      if row.isEmpty then
        validateParents(view,v,path)
        Require(!implicitDirectory(view,v,path),"invalid-path")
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
        record(view,active,updated)
        putFile(view,path,active.copy(size=old.size.max(end)))
      else putFile(view,path,active)
    }

  private def putFile(view: WriteView,path: String,f: File): Unit =
    view.put(entryRow(f.version,path,f.size).copy(columns=Columns.empty.copy(s2=f.id,n1=f.size,n2=f.cut)))

  private def record(view: WriteView,f: File,pieces: Vector[(Long,Array[Byte])]): Unit =
    if pieces.nonEmpty then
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
  private def pieceKey(f: File,piece: Long): String = f.version + "/p/" + f.id + "/" + f"$piece%013d"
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

  private def load(view: ReadView,f: File,pieces: Vector[Long]): Map[Long,Array[Byte]] =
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

  private def indices(offset: Long,length: Int): Vector[Long] =
    val first = offset / PieceBytes
    val last = (offset + length - 1) / PieceBytes
    Vector.tabulate((last - first + 1).toInt)(n => first + n)
  private def copyInto(pieces: Map[Long,Array[Byte]],offset: Long,target: Array[Byte],start: Int,length: Int): Unit =
    val end = offset + length
    pieces.foreach { (piece,bytes) =>
      val base = piece * PieceBytes
      val from = offset.max(base)
      val until = end.min(base + bytes.length)
      if until > from then Array.copy(bytes,(from-base).toInt,target,start+(from-offset).toInt,(until-from).toInt)
    }
  private def interval(offset: Long,left: Int): Int = left.min(ReadPieces * PieceBytes - (offset % PieceBytes).toInt)
  private def readCommitted(f: File,offset: Long,length: Int): Array[Byte] =
    val bytes = new Array[Byte](length)
    var done = 0
    while done < length do
      session.checkDeadline()
      val at = offset + done
      val count = interval(at,length - done)
      val data = session.run(session.reading(view => load(view,f,indices(at,count))))
      copyInto(data,at,bytes,done,count)
      done += count
    bytes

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
          val boundary = end / PieceBytes
          val tail = (end % PieceBytes).toInt
          if tail != 0 then
            val prefix = load(view,old,Vector(boundary)).get(boundary)
            prefix.foreach(bytes => record(view,next,Vector(boundary -> bytes.take(tail))))
          coverSuffix(boundary + (if tail == 0 then 0 else 1)).foreach { marker =>
            view.put(Row(Data,maskKey(next,marker),"",Columns.empty.copy(n2=next.cut)))
          }
          putFile(view,path,next)
        }
      }
    }

  // Hash a stable tree under the caller's artifact gate, using fresh, answer-bounded reads. Metadata never waits
  // for another writer, and a long hash does not try to read gigabytes in one statement or keep them in memory.
  private def hash(f: File): String =
    val digest = MessageDigest.getInstance("SHA-256")
    var offset = 0L
    while offset < f.size do
      val count = (f.size - offset).min(ReadPieces.toLong * PieceBytes).toInt
      digest.update(readCommitted(f,offset,count))
      offset += count
    SecretCodec.hex(digest.digest())
  private def verify(a: Artifact,live: Boolean,hashes: Boolean): Boolean =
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
    val root = view.get(Root,key)
    val staged = version(root,false).getOrElse(throw DomainError("unavailable"))
    version(root,true).foreach(retire(view,key,_))
    view.put(Row(Root,key,"",Columns.empty.copy(s2=staged)))
  }
  def forceLive(a: Artifact,fault: String => Unit): Unit = ()

  private def retire(view: WriteView,key: String,v: String): Unit =
    view.put(Row(Retired,key + "/" + v,v,Columns.empty))
  private def detach(view: WriteView,root: Row,removeLive: Boolean): Unit =
    version(Some(root),false).foreach(retire(view,root.key,_))
    if removeLive then version(Some(root),true).foreach(retire(view,root.key,_))
    else if root.columns.s1.nonEmpty && root.columns.s2.nonEmpty then view.put(root.copy(columns=root.columns.copy(s1="")))
    if removeLive || root.columns.s2.isEmpty then view.delete(Root,root.key)

  private def prune(marker: Row): IO[Unit] = session.writing { view =>
    if pinned(marker.body) then false
    else
      // Select metadata only. Count the largest possible staged piece per row (even for topology/cut rows).
      val rows = view.range(KeyRange(Data,marker.body + "/",None,CleanRows,false))
      if rows.nonEmpty then
        rows.foreach(row => view.delete(Data,row.key))
        true
      else
        view.delete(Retired,marker.key)
        false
  }.flatMap(more => if more then prune(marker) else IO.unit)

  private def drain(prefix: String,after: Option[String]): IO[Unit] =
    session.reading(_.range(KeyRange(Retired,prefix,after,PointerPage,false))).flatMap { page =>
      page.foldLeft(IO.unit)((work,marker) => work *> prune(marker)) *>
        IO.defer(if page.size == PointerPage then drain(prefix,Some(page.last.key)) else IO.unit)
    }
  private def clean(a: Artifact,removeLive: Boolean): Unit =
    val key = id(a)
    session.run(session.writing { view =>
      view.get(Root,key).foreach(detach(view,_,removeLive))
    } *> drain(key + "/",None))
  def cleanupStage(a: Artifact): Unit = clean(a,false)
  def cleanup(a: Artifact): Unit = clean(a,true)

  private def orphanStep(view: WriteView,known: Set[String],after: Option[String]): Option[String] =
    val page = view.range(KeyRange(Root,"",after,PointerPage,false))
    page.find(root => !known(root.key) && view.get(ManureKinds.Artifact,root.key).isEmpty) match
      case Some(root) => detach(view,root,true); Some(root.key)
      case None => Option.when(page.size == PointerPage)(page.last.key)
  private def orphans(known: Set[String],after: Option[String]): IO[Unit] = after match
    case Some(key) => session.writing(orphanStep(_,known,Some(key))).flatMap(orphans(known,_))
    case None => drain("",None)
  def cleanupOrphans(known: Set[String]): Unit = session.scope match
    case Some(scope) =>
      val view = scope.writer.getOrElse(throw new IllegalStateException("orphan cleanup within a read"))
      val after = orphanStep(view,known,None)
      // Each further unit revalidates the artifact row; the calling service still holds the mutating gate.
      scope.afterCommit(orphans(known,after))
    case None => session.run(session.writing(orphanStep(_,known,None)).flatMap(orphans(known,_)))

  def open(a: Artifact,path: String): OpenedPayload =
    Manifest.path(path)
    val e = a.manifest.find(e => !e.directory && e.path == path).getOrElse(throw DomainError("not-found"))
    session.inspect { view =>
      val f = current(view,a,true).flatMap(fileAt(view,_,path)).filter(_.size == e.size)
        .getOrElse(throw DomainError("unavailable"))
      pin(f.version)
      new Opened(f)
    }

  private final class Opened(file: File) extends OpenedPayload:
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
  private val PieceBytes = 1 << PieceShift
  private val PieceCount = 1L << (java.lang.Long.SIZE - 1 - PieceShift)
  private val ReadPieces = 8
  private val EntryPage = 32
  private val MaskPage = 4 // At most 4 * 44 keys (getAll permits 256).
  private val PointerPage = 64
  private val CleanRows = 64 // Per row: at most one encoded MiB piece, two bounded control key/index copies.
  private val Unwritten = -1L
  private val Directory = -2L
  private def entry(version: String,path: String): String = version + "/e/" + path
