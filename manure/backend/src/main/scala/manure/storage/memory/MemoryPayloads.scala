package manure.storage.memory

import java.io.IOException
import java.nio.channels.ClosedChannelException
import java.security.MessageDigest
import manure.*

/** Volatile payloads for one running service. Staged and live trees are separate, and publication moves a tree
  * between them in one synchronized step, without entering a metadata unit. A tree version owns its byte blocks:
  * writes replace touched blocks and handles pin the opened version even after the tree is replaced or deleted. */
final class MemoryPayloads(limits: Limits) extends Payloads:
  private sealed trait Entry
  private case object Directory extends Entry
  /** A nonempty leaf reserved when admitting the stage, but not a file until bytes are written. */
  private case object Unwritten extends Entry
  /** Missing blocks and bytes after a block's populated prefix read as zeros up to the logical size. Arrays are
    * never exposed or modified once installed. Block numbers and logical sizes are Longs, not array indices. */
  private final case class File(size: Long, blocks: Map[Long,Array[Byte]]) extends Entry:
    def read(offset: Long,maxBytes: Int): Array[Byte] =
      require(offset >= 0 && maxBytes >= 0 && offset <= Long.MaxValue - maxBytes,"invalid read range")
      val length = math.min(maxBytes.toLong,math.max(0L,size - offset)).toInt
      val result = new Array[Byte](length)
      visitBlocks(offset,length) { (block,inBlock,start,count) =>
        blocks.get(block).foreach { bytes =>
          val available = math.min(count,bytes.length - inBlock)
          if available > 0 then Array.copy(bytes,inBlock,result,start,available)
        }
      }
      result

    def written(offset: Long,bytes: Array[Byte]): File =
      var updated = blocks
      visitBlocks(offset,bytes.length) { (block,inBlock,start,count) =>
        val previous = blocks.get(block)
        val next = new Array[Byte](math.max(inBlock + count,previous.fold(0)(_.length)))
        previous.foreach(data => Array.copy(data,0,next,0,data.length))
        Array.copy(bytes,start,next,inBlock,count)
        updated = updated.updated(block,next)
      }
      File(if bytes.isEmpty then size else size.max(offset + bytes.length),updated)

    def truncated(end: Long): File =
      if end >= size then this
      else
        val boundary = end / blockBytes
        val tail = (end % blockBytes).toInt
        val prefix = blocks.filter((number,_) => number < boundary)
        val remaining = if tail == 0 then prefix else blocks.get(boundary).fold(prefix) { bytes =>
          prefix.updated(boundary,bytes.take(tail))
        }
        File(end,remaining)

    def sha256: String =
      val hash = MessageDigest.getInstance("SHA-256")
      var offset = 0L
      while offset < size do
        val bytes = read(offset,math.min(blockBytes.toLong,size-offset).toInt)
        hash.update(bytes)
        offset += bytes.length
      SecretCodec.hex(hash.digest())

  private val blockBytes = limits.chunkBytes
  private type Tree = Map[String,Entry]
  private val emptyFile = File(0L,Map.empty)
  private final case class Namespaces(staged: Map[String,Tree],live: Map[String,Tree])
  private var namespaces = Namespaces(Map.empty,Map.empty)
  private def staged: Map[String,Tree] = namespaces.staged
  private def published: Map[String,Tree] = namespaces.live
  private def updateStage(key: String,tree: Tree): Unit =
    requireCleanableStage(tree.size.toLong)
    namespaces = namespaces.copy(staged=staged.updated(key,tree))

  private def requireCleanableStage(entries: Long): Unit =
    Require(entries + stageContainers <= limits.cleanupEntries,"invalid-manifest")

  private def withEntry(tree: Tree,path: String,entry: Entry): Tree =
    if !tree.contains(path) then requireCleanableStage(tree.size.toLong + 1)
    tree.updated(path,entry)

  private def visitBlocks(offset: Long,length: Int)(visit: (Long,Int,Int,Int) => Unit): Unit =
    var done = 0
    while done < length do
      val at = offset + done
      val inBlock = (at % blockBytes).toInt
      val count = math.min(length - done,blockBytes - inBlock)
      visit(at / blockBytes,inBlock,done,count)
      done += count

  private def id(a: Artifact): String =
    Require(a.id.matches("[0-9a-f]{32}"),"unavailable")
    a.id

  private def withDirectories(tree: Tree, path: String, includeLeaf: Boolean): Tree =
    val parts = path.split("/")
    val count = if includeLeaf then parts.length else parts.length - 1
    (1 to count).foldLeft(tree) { (entries,n) =>
      val name = parts.take(n).mkString("/")
      entries.get(name) match
        case None => withEntry(entries,name,Directory)
        case Some(Directory) => entries
        case Some(_) => throw DomainError("invalid-path")
    }

  def initialize(): Unit = ()
  def sidecar(a: Artifact): Unit = () // Committed metadata is the only init record.

  def stage(a: Artifact): Unit = synchronized {
    val key = id(a)
    val entries = a.manifest.foldLeft(staged.getOrElse(key,Map.empty)) { (tree,e) =>
      val prepared = withDirectories(tree,e.path,e.directory)
      if e.directory then prepared
      else prepared.get(e.path) match
        case None | Some(Unwritten) => withEntry(prepared,e.path,if e.size == 0 then emptyFile else Unwritten)
        case Some(_) if e.size != 0 => prepared
        case Some(file: File) if file.size == 0 => prepared
        case _ => throw DomainError("invalid-path")
    }
    updateStage(key,entries)
  }

  def write(a: Artifact,path: String,offset: Long,bytes: Array[Byte]): Unit = synchronized {
    require(offset >= 0 && bytes.length <= limits.chunkBytes && offset <= limits.maxFileBytes - bytes.length,"invalid write range")
    val key = id(a)
    val tree = withDirectories(staged.getOrElse(key,Map.empty),path,false)
    val previous = tree.get(path) match
      case None | Some(Unwritten) => emptyFile
      case Some(file: File) => file
      case Some(Directory) => throw DomainError("invalid-path")
    updateStage(key,withEntry(tree,path,previous.written(offset,bytes)))
  }

  def receiptValid(a: Artifact,r: Receipt): Boolean = synchronized {
    r.artifactId == a.id && r.length > 0 && r.length <= limits.chunkBytes && r.offset >= 0 &&
      staged.get(id(a)).flatMap(_.get(r.path)).exists {
        case file: File => r.length <= file.size - r.offset && SecretCodec.sha256(file.read(r.offset,r.length.toInt)) == r.sha256
        case Directory | Unwritten => false
      }
  }

  def truncateTo(a: Artifact,path: String,end: Long): Unit = synchronized {
    require(end >= 0,"invalid file size")
    val key = id(a)
    staged.get(key).foreach { tree => tree.get(path) match
      case Some(file: File) => updateStage(key,tree.updated(path,file.truncated(end)))
      case Some(Directory) => throw DomainError("invalid-path")
      case None | Some(Unwritten) => ()
    }
  }

  def complete(a: Artifact,live: Boolean): Boolean = verified(a,live,true)
  def structureComplete(a: Artifact,live: Boolean): Boolean = verified(a,live,false)
  private def verified(a: Artifact,live: Boolean,hashes: Boolean): Boolean = synchronized {
    (if live then published else staged).get(id(a)).exists { tree =>
      tree.size <= limits.cleanupEntries && a.manifest.forall { entry =>
        tree.get(entry.path).exists {
          case Directory => entry.directory
          case Unwritten => false
          case file: File => !entry.directory && file.size == entry.size && (!hashes || file.sha256 == entry.sha256)
        }
      }
    }
  }

  def publish(a: Artifact,fault: String => Unit): Unit = synchronized {
    val key = id(a)
    val tree = staged.getOrElse(key,throw DomainError("unavailable"))
    withinCleanupBound(tree.size.toLong)
    namespaces = Namespaces(staged - key,published.updated(key,tree))
  }
  // Publication committed the live version in-process; there is no filesystem durability step or fault window.
  def forceLive(a: Artifact,fault: String => Unit): Unit = ()

  private def withinCleanupBound(count: Long): Unit =
    if count > limits.cleanupEntries then throw new IOException("payload entry bound exceeded")
  private val liveContainers = 1 // The artifact's tree.
  private val stageContainers = 2 // The stage and its tree.
  private def remove(namespace: Map[String,Tree],key: String,containers: Int): Map[String,Tree] =
    namespace.get(key).foreach(tree => withinCleanupBound(tree.size.toLong + containers))
    namespace - key
  def cleanupStage(a: Artifact): Unit = synchronized {
    namespaces = namespaces.copy(staged=remove(staged,id(a),stageContainers))
  }
  def cleanup(a: Artifact): Unit = synchronized {
    val key = id(a)
    namespaces = Namespaces(remove(staged,key,stageContainers),remove(published,key,liveContainers))
  }
  def cleanupOrphans(known: Set[String]): Unit = synchronized {
    def keep(namespace: Map[String,Tree],containers: Int): Map[String,Tree] =
      withinCleanupBound(namespace.size.toLong)
      namespace.filter { (key,tree) =>
        val retained = known(key)
        if !retained then withinCleanupBound(tree.size.toLong + containers)
        retained
      }
    namespaces = Namespaces(keep(staged,stageContainers),keep(published,liveContainers))
  }

  def open(a: Artifact,path: String): OpenedPayload = synchronized {
    Manifest.path(path)
    val entry = a.manifest.find(e => !e.directory && e.path == path).getOrElse(throw DomainError("not-found"))
    published.get(id(a)).flatMap(_.get(path)) match
      case Some(file: File) if file.size == entry.size => new Opened(file)
      case _ => throw DomainError("unavailable")
  }

  private final class Opened(initial: File) extends OpenedPayload:
    private var pinned = Some(initial): Option[File]
    private def file: File = pinned.getOrElse(throw new ClosedChannelException)
    def size(): Long = synchronized(file.size)
    def read(offset: Long,maxBytes: Int): Array[Byte] = synchronized(file.read(offset,maxBytes))
    def close(): Unit = synchronized { pinned = None }
