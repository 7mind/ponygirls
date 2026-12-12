package chronicle.storage.files

import java.security.SecureRandom
import java.util.TreeMap

private[chronicle] final class MemoryImmutableBytes extends ImmutableBytes {
  private final case class Stored(start: Long, bytes: Array[Byte])
  private final case class Content(length: Long, blocks: Vector[Stored])
  private final case class Position(shard: Shard, last: ObjectId, issuer: MemoryImmutableBytes) extends Cursor
  private val random = new SecureRandom()
  private val order: java.util.Comparator[ObjectId] = (left, right) => {
    val high = java.lang.Long.compareUnsigned(left.high, right.high)
    if (high != 0) high else java.lang.Long.compareUnsigned(left.low, right.low)
  }
  private val objects = new TreeMap[ObjectId, Content](order)
  private val users = scala.collection.mutable.Map.empty[Shard, Int]
  private val scopes = new ThreadLocal[Either[Shard, WriterToken]]()

  private def checkUnscoped(): Unit = {
    if (scopes.get() != null) throw ByteFailure.Busy("nested physical byte scope")
  }

  def withStaging[A](token: WriterToken)(body: => A): A = {
    checkUnscoped()
    synchronized {
      val current = users.getOrElse(token.shard, 0)
      if (current < 0) throw ByteFailure.Busy("shard is in reclamation")
      users.update(token.shard, current + 1)
    }
    scopes.set(Right(token))
    try body
    finally {
      scopes.remove()
      synchronized {
        val current = users(token.shard)
        if (current == 1) users.remove(token.shard) else users.update(token.shard, current - 1)
      }
    }
  }

  def tryReclaim[A](shard: Shard)(body: => A): Option[A] = {
    checkUnscoped()
    val acquired = synchronized {
      if (users.contains(shard)) false
      else { users.update(shard, -1); true }
    }
    if (!acquired) None
    else {
      scopes.set(Left(shard))
      try Some(body)
      finally { scopes.remove(); synchronized { users.remove(shard); () } }
    }
  }

  def put(writerToken: WriterToken, boundedBlocks: BoundedBlocks): Prepared =
    putWithId(writerToken, boundedBlocks, ObjectId.generate(writerToken.shard, random))

  private[files] def putWithId(token: WriterToken, input: BoundedBlocks, id: ObjectId): Prepared = {
    if (scopes.get() != Right(token)) throw ByteFailure.Busy("no matching staging scope")
    if (id.shard != token.shard) throw ByteFailure.Invalid("ID is not in the writer's shard")
    val blocks = Vector.newBuilder[Stored]
    var start = 0L
    val prepared = ImmutableBytes.consume(id, input) { block =>
      blocks += Stored(start, block.clone())
      start += block.length
    }
    synchronized {
      if (objects.containsKey(id)) throw ByteFailure.Collision(id)
      objects.put(id, Content(prepared.length, blocks.result()))
    }
    prepared
  }

  def read(id: ObjectId, offset: Long, count: Int): Array[Byte] = {
    val end = ImmutableBytes.end(offset, count)
    val content = synchronized { Option(objects.get(id)).getOrElse(throw ByteFailure.Missing(id)) }
    if (end > content.length) throw ByteFailure.Short(id)
    val output = new Array[Byte](count)
    if (count != 0) {
      val blocks = content.blocks
      var low = 0
      var high = blocks.length
      while (low < high) {
        val mid = low + (high - low) / 2
        val block = blocks(mid)
        if (block.start + block.bytes.length <= offset) low = mid + 1 else high = mid
      }
      var at = offset
      while (at < end) {
        val block = blocks(low)
        val from = (at - block.start).toInt
        val take = math.min(end - at, block.bytes.length - from).toInt
        System.arraycopy(block.bytes, from, output, (at - offset).toInt, take)
        at += take
        low += 1
      }
    }
    output
  }

  def erase(id: ObjectId): Unit = {
    if (scopes.get() != Left(id.shard)) throw ByteFailure.Busy("no matching reclaim scope")
    synchronized { objects.remove(id); () }
  }

  def candidates(shard: Shard, after: Option[Cursor], limit: Int): CandidatePage = {
    ImmutableBytes.checkPage(limit)
    synchronized {
      val first = after match {
        case None => objects.ceilingKey(ObjectId(shard.value.toLong << 56, 0L))
        case Some(Position(s, last, issuer)) if s == shard && (issuer eq this) => objects.higherKey(last)
        case _ => throw ByteFailure.Invalid("foreign candidate continuation")
      }
      val entries = Vector.newBuilder[Candidate]
      var id = first
      var last = first
      var remaining = limit
      while (remaining > 0 && id != null && id.shard == shard) {
        entries += Candidate.Final(id)
        last = id
        id = objects.higherKey(id)
        remaining -= 1
      }
      CandidatePage(entries.result(), Option(id).filter(_.shard == shard).map(_ => Position(shard, last, this)))
    }
  }
}
