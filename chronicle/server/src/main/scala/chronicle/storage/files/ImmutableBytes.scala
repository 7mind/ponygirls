package chronicle.storage.files

import java.nio.ByteBuffer
import java.security.SecureRandom
import java.util.{HexFormat, UUID}

private[chronicle] sealed abstract class ByteFailure(message: String, cause: Throwable = null)
    extends RuntimeException(message, cause)
private[chronicle] object ByteFailure {
  final case class Invalid(detail: String) extends ByteFailure(detail)
  final case class Missing(id: ObjectId) extends ByteFailure("immutable bytes are missing")
  final case class Short(id: ObjectId) extends ByteFailure("immutable bytes do not cover the requested range")
  final case class Collision(id: ObjectId) extends ByteFailure("immutable object ID already exists")
  final case class Busy(detail: String) extends ByteFailure(detail)
  final case class Binding(detail: String) extends ByteFailure(detail)
  final case class Io(operation: String, failure: Throwable) extends ByteFailure(operation, failure)
}

private[chronicle] final case class Shard(value: Int) {
  if (value < 0 || value > 255) throw ByteFailure.Invalid("invalid byte shard")
  def hex: String = HexFormat.of().toHexDigits(value.toByte)
}

private[chronicle] final case class ObjectId(high: Long, low: Long) {
  def shard: Shard = Shard((high >>> 56).toInt)
  def bytes: Array[Byte] = ByteBuffer.allocate(ObjectId.Size).putLong(high).putLong(low).array()
  def hex: String = HexFormat.of().formatHex(bytes)
}
private[chronicle] object ObjectId {
  val Size = 16
  def fromBytes(bytes: Array[Byte]): ObjectId = {
    if (bytes.length != Size) throw ByteFailure.Invalid("invalid object ID width")
    val in = ByteBuffer.wrap(bytes)
    ObjectId(in.getLong(), in.getLong())
  }
  def fromHex(hex: String): ObjectId = fromBytes(canonicalHex(hex, Size))
  private[files] def canonicalHex(hex: String, size: Int): Array[Byte] = {
    if (hex.length != size * 2 || !hex.forall(c => (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f')))
      throw ByteFailure.Invalid("noncanonical hexadecimal bytes")
    HexFormat.of().parseHex(hex)
  }
  private[files] def generate(shard: Shard, random: SecureRandom): ObjectId = {
    val bytes = new Array[Byte](Size)
    random.nextBytes(bytes)
    bytes(0) = shard.value.toByte
    fromBytes(bytes)
  }
}

private[chronicle] final case class Sha256(hex: String) {
  ObjectId.canonicalHex(hex, Sha256.Size)
}
private[chronicle] object Sha256 {
  val Size = 32
  def fromBytes(bytes: Array[Byte]): Sha256 = Sha256(HexFormat.of().formatHex(bytes))
}

private[chronicle] final case class RootBinding(version: Int, archive: UUID, nonce: UUID, device: Long, inode: Long) {
  if (version != FileLayout.Version) throw ByteFailure.Binding("unsupported file layout version")
  def encode: Array[Byte] = {
    val out = ByteBuffer.allocate(RootBinding.EncodedBytes)
    out.putInt(version)
    out.putLong(archive.getMostSignificantBits).putLong(archive.getLeastSignificantBits)
    out.putLong(nonce.getMostSignificantBits).putLong(nonce.getLeastSignificantBits)
    out.putLong(device).putLong(inode).array()
  }
}
private[chronicle] object RootBinding {
  val EncodedBytes = Integer.BYTES + 6 * java.lang.Long.BYTES
  def decode(bytes: Array[Byte]): RootBinding = {
    if (bytes.length != EncodedBytes) throw ByteFailure.Binding("malformed file root binding")
    val in = ByteBuffer.wrap(bytes)
    def uuid(): UUID = new UUID(in.getLong(), in.getLong())
    RootBinding(in.getInt(), uuid(), uuid(), in.getLong(), in.getLong())
  }
}

private[chronicle] object FileLayout {
  val Version = 1
  val Objects = "objects"
  val Marker = ".chronicle-files"
  val ServiceLock = ".service.lock"
  val MaintenanceLock = ".maintenance.lock"
  def shardLock(shard: Shard): String = s".shard-${shard.hex}.lock"
  def finalName(id: ObjectId): String = id.hex
  def temporaryName(id: ObjectId): String = s"$TempPrefix${id.hex}"
  private[files] val TempPrefix = ".tmp-"
}

private[chronicle] enum OwnerScope {
  case Writer, Attempt, Epoch
}
private[chronicle] final case class OwnerIdentity(source: UUID, scope: OwnerScope, scopeId: UUID)
private[chronicle] final case class WriterGeneration(value: UUID)
private[chronicle] final case class WriterToken(owner: OwnerIdentity, generation: WriterGeneration, shard: Shard)
private[chronicle] final case class BoundedBlocks(length: Long, expectedSha256: Option[Sha256], blocks: Iterator[Array[Byte]])
private[chronicle] final case class Prepared(id: ObjectId, length: Long, sha256: Sha256)
private[chronicle] enum Candidate(val id: ObjectId) {
  case Temporary(override val id: ObjectId) extends Candidate(id)
  case Final(override val id: ObjectId) extends Candidate(id)
}
/** An in-process continuation, valid only for the issuing store and shard, not a persisted position or a snapshot. */
private[chronicle] trait Cursor
private[chronicle] final case class CandidatePage(entries: Vector[Candidate], next: Option[Cursor])

private[chronicle] trait ImmutableBytes {
  /** Same-thread, non-nesting scope covering both preparation and the archive's naming decision. */
  def withStaging[A](token: WriterToken)(body: => A): A
  /** Nonblocking exclusive scope; callers take it before entering the archive writer. It conveys no erase authority. */
  def tryReclaim[A](shard: Shard)(body: => A): Option[A]
  def put(writerToken: WriterToken, boundedBlocks: BoundedBlocks): Prepared
  def read(id: ObjectId, offset: Long, count: Int): Array[Byte]
  /** Physically erase both names, only after the archive committed its claim. */
  def erase(id: ObjectId): Unit
  def candidates(shard: Shard, after: Option[Cursor], limit: Int): CandidatePage
}
private[chronicle] object ImmutableBytes {
  val MaxBlockBytes = 16 * 1024 * 1024
  val MaxReadBytes = 16 * 1024 * 1024
  val MaxPageSize = 1024
  val MaxObjectBytes = 512L * 1024 * 1024

  private[files] def end(offset: Long, count: Int): Long = {
    if (offset < 0 || count < 0 || count > MaxReadBytes || offset > Long.MaxValue - count)
      throw ByteFailure.Invalid("invalid byte range")
    offset + count
  }
  private[files] def checkPage(limit: Int): Unit = {
    if (limit <= 0 || limit > MaxPageSize) throw ByteFailure.Invalid("invalid candidate page limit")
  }
  private[files] def checkLength(length: Long): Unit = {
    if (length < 0 || length > MaxObjectBytes) throw ByteFailure.Invalid("invalid object length")
  }
  private[files] def consume(id: ObjectId, input: BoundedBlocks)(accept: Array[Byte] => Unit): Prepared = {
    checkLength(input.length)
    val digest = java.security.MessageDigest.getInstance("SHA-256")
    var length = 0L
    input.blocks.foreach { block =>
      if (block.isEmpty || block.length > MaxBlockBytes || block.length > input.length - length)
        throw ByteFailure.Invalid("invalid byte block length")
      digest.update(block)
      accept(block)
      length += block.length
    }
    if (length != input.length) throw ByteFailure.Invalid("declared byte length does not match content")
    val sha256 = Sha256.fromBytes(digest.digest())
    if (input.expectedSha256.exists(_ != sha256)) throw ByteFailure.Invalid("declared byte digest does not match content")
    Prepared(id, length, sha256)
  }
}
