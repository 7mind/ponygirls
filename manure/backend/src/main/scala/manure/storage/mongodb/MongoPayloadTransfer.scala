package manure.storage.mongodb

import cats.effect.IO
import manure.*
import manure.storage.*
import ponygirls.mongodb.{Doc,MongoStore,Query,ReadUnit,WriteUnit}
import scala.collection.immutable.TreeMap

private[mongodb] final class MongoPayloadTransfer(store: MongoStore):
  import MongoPayloadRows.*
  import MongoPayloadTransfer.*
  require(PayloadTransfer.PageBytes % PieceBytes == 0,"payload transfer pages must align to MongoDB pieces")

  def occupied: IO[Boolean] = IO.blocking(store.direct.prepared && store.read(hasData))

  def prepare(mark: ImportMarker): IO[Unit] = IO.blocking {
    MongoPayloadRows.prepare(store)
    Checkpoints.prepare(store)
    store.write { unit =>
      requireIdle(unit)
      checkpoint(unit) match
        case None if mark.progress != ImportMarker.initial => throw TransferFailure.Changed
        case None if !hasData(unit) => save(unit,mark,PayloadProgress.initial)
        case None => throw TransferFailure.Occupied
        case Some(row) if row.text(Owner) == mark.source.owner => ()
        case _ => throw TransferFailure.Changed
    }
  }

  def progress(mark: ImportMarker): IO[PayloadProgress] = IO.blocking(store.read(held(_,mark)))

  def take(mark: ImportMarker,expected: PayloadProgress,next: PayloadProgress,change: PayloadChange): IO[Unit] =
    IO.blocking(store.write { unit =>
      if mark.progress != ImportMarker.initial || expected.finished || held(unit,mark) != expected then throw TransferFailure.Changed
      change match
        case PayloadChange.Tree(a) =>
          val id = artifactId(a.id)
          if !pointers(unit,id).empty then throw TransferFailure.Changed
          checkedManifest(a.manifestJson)
          val version = versionPrefix(id) + java.util.UUID.randomUUID().toString
          Versions.insert(unit,Doc(Id -> Doc.text(version),Manifest -> Doc.text(a.manifestJson)))
          val live = a.state == UploadState.Ready
          Heads.insert(unit,Pointers(Option.unless(live)(version),Option.when(live)(version)).row(id))
        case PayloadChange.Entry(id,node) =>
          if !node.directory then node.size.foreach { size =>
            val file = fileId(importedVersion(unit,id),node.path)
            Files.insert(unit,lengthRow(file,size))
          }
        case PayloadChange.Block(id,path,offset,bytes) =>
          val file = fileId(importedVersion(unit,id),path)
          val size = length(unit,file).getOrElse(throw TransferFailure.Changed)
          if offset < 0 || offset >= size || offset % PieceBytes != 0 ||
            bytes.length != (size-offset).min(PayloadTransfer.PageBytes.toLong) then throw TransferFailure.Invalid
          val rows = bytes.grouped(PieceBytes).zipWithIndex.flatMap { (part,index) =>
            val end = part.lastIndexWhere(_ != 0) + 1
            // Missing pieces (including the omitted zero suffix of a piece) read back as logical zeros.
            Option.when(end > 0)(pieceRow(pieceId(file,offset/PieceBytes+index),part.take(end)))
          }.toVector
          unit.admit(rows.size,rows.size * Pieces.entries)
          unit.in(Pieces.collection).insertAll(rows)
        case PayloadChange.End => ()
      save(unit,mark,next)
    })

  def snapshot(mark: ImportMarker,finished: Boolean): IO[Long] = IO.blocking(store.read { unit =>
    if finished && !held(unit,mark).finished then throw TransferFailure.Changed
    unit.head
  })

  def requireSnapshot(mark: ImportMarker,head: Long): IO[Unit] =
    snapshot(mark,true).flatMap(now => IO.raiseUnless(now == head)(TransferFailure.Changed))

  def tree(mark: ImportMarker,head: Long,a: Artifact): IO[PayloadTree] =
    def atHead[A](work: ReadUnit => A): IO[A] = IO.blocking(store.read { unit =>
      if unit.head != head then throw TransferFailure.Changed
      held(unit,mark)
      work(unit)
    }).adaptError { case _: DomainError | _: IllegalArgumentException => TransferFailure.Differs }
    atHead { unit =>
      val p = pointers(unit,artifactId(a.id))
      val version = if a.state == UploadState.Ready && p.stage.isEmpty then p.live
        else if a.state == UploadState.Uploading && p.live.isEmpty then p.stage else None
      val v = version.getOrElse(throw TransferFailure.Differs)
      val declared = versionManifest(unit,v)
      val topology = TreeMap.from(PayloadTransfer.directories(declared).iterator.map(path => path -> ManifestEntry(path,true)) ++
        declared.iterator.map(e => e.path -> e))
      (v,topology)
    }.map { (version,topology) =>
      def node(unit: ReadUnit,e: ManifestEntry): PayloadNode =
        val file = fileId(version,e.path)
        PayloadNode(e.path,e.directory,if e.directory then None else size(unit,file,e,None),file)
      new PayloadTree:
        def entries(after: Option[PayloadNode]): IO[Vector[PayloadNode]] = atHead { unit =>
          val entries = after.fold(topology.valuesIterator)(last => topology.iteratorFrom(last.path).dropWhile(_._1 == last.path).map(_._2))
          entries.take(PayloadTransfer.EntryPage).map(node(unit,_)).toVector
        }
        def entry(path: String): IO[PayloadNode] = atHead(unit => node(unit,topology.getOrElse(path,throw TransferFailure.Differs)))
        def read(node: PayloadNode,offset: Long,length: Int): IO[Array[Byte]] = atHead { unit =>
          val bytes = new Array[Byte](length)
          fill(unit,node.ref,offset,bytes,0,length,None)
          bytes
        }
    }

private[mongodb] object MongoPayloadTransfer:
  import MongoPayloadRows.*
  private val Checkpoints = new Documents("manure_payload_transfer",Vector.empty)
  private val Cursor = "cursor"
  private val Checkpoint = "store-transfer-v1"
  def requireComplete(unit: ReadUnit,owner: String): Unit =
    if !checkpoint(unit).exists(row => row.text(Owner) == owner && PayloadProgress.read(row.text(Cursor)).finished) then
      throw TransferFailure.Changed
  private def checkpoint(unit: ReadUnit) = unit.in(Checkpoints.collection).get(Checkpoint).map(Checkpoints.stored)
  private def hasData(unit: ReadUnit): Boolean =
    Vector(Claims,Heads,Versions,Files,Pieces,CandidatePieces,Chunks,OrphanScan,Checkpoints).exists(rows =>
      unit.in(rows.collection).first(Query.all).nonEmpty)
  private def requireIdle(unit: ReadUnit): Unit =
    if unit.in(Claims.collection).get(Claim).nonEmpty || chunk(unit).nonEmpty then throw TransferFailure.Changed
  private def held(unit: ReadUnit,mark: ImportMarker): PayloadProgress =
    requireIdle(unit)
    val row = checkpoint(unit).filter(_.text(Owner) == mark.source.owner).getOrElse(throw TransferFailure.Changed)
    PayloadProgress.read(row.text(Cursor))
  private def save(unit: WriteUnit,mark: ImportMarker,p: PayloadProgress): Unit =
    Checkpoints.put(unit,Doc(Id -> Doc.text(Checkpoint),Owner -> Doc.text(mark.source.owner),Cursor -> Doc.text(p.text)))
  private def importedVersion(unit: ReadUnit,id: String): String = pointers(unit,artifactId(id)) match
    case Pointers(Some(v),None) => v
    case Pointers(None,Some(v)) => v
    case _ => throw TransferFailure.Changed
