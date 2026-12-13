package chronicle.storage.files

import java.nio.charset.StandardCharsets.UTF_8
import java.security.MessageDigest
import java.util.{HexFormat, UUID}

object ImmutableBytesContract {
  private[chronicle] def token(shard: Shard): WriterToken =
    WriterToken(OwnerIdentity(UUID.randomUUID(), OwnerScope.Writer, UUID.randomUUID()), WriterGeneration(UUID.randomUUID()), shard)

  private[chronicle] def blocks(parts: Array[Byte]*): BoundedBlocks =
    BoundedBlocks(parts.map(_.length.toLong).sum, None, parts.iterator)

  private[chronicle] def put(store: ImmutableBytes, token: WriterToken, parts: Array[Byte]*): Prepared =
    store.withStaging(token) { store.put(token, blocks(parts*)) }
}

abstract class ImmutableBytesContract extends munit.FunSuite {
  import ImmutableBytesContract.*
  private[chronicle] def fresh(run: ObservedImmutableBytes => Unit): Unit
  private val shard = Shard(151)
  private val other = Shard(249)
  private def bytes(text: String): Array[Byte] = text.getBytes(UTF_8)
  private def chosen(n: Long): ObjectId = ObjectId(shard.value.toLong << 56, n)
  private def digest(content: Array[Byte]): String = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content))
  private def erased(s: ImmutableBytes, id: ObjectId): Unit = assert(s.tryReclaim(id.shard) { s.erase(id) }.isDefined)

  test("receipt digest and exact empty range for an empty object") { fresh { s =>
    val receipt = put(s, token(shard))
    assertEquals(receipt.length, 0L)
    assertEquals(receipt.sha256.hex, digest(Array.emptyByteArray))
    assertEquals(s.read(receipt.id, 0L, 0).toVector, Vector.empty[Byte])
    intercept[ByteFailure.Short](s.read(receipt.id, 0L, 1))
  }}

  test("multiblock object returns exact byte slices even through a UTF-8 character") { fresh { s =>
    val all = bytes("año\r\n🐎\u0000last")
    val receipt = put(s, token(shard), all.take(2), all.slice(2, 8), all.drop(8))
    assertEquals(receipt.length, all.length.toLong)
    assertEquals(receipt.sha256.hex, digest(all))
    for (from <- 0 to all.length; until <- from to all.length)
      assertEquals(s.read(receipt.id, from.toLong, until - from).toVector, all.slice(from, until).toVector)
  }}

  test("mutable caller arrays are not backing storage") { fresh { s =>
    val reused = Array[Byte](12)
    val input = BoundedBlocks(2, None, Iterator(12, 34).map { value => reused(0) = value.toByte; reused })
    val t = token(shard)
    val id = s.withStaging(t) { s.put(t, input) }.id
    reused(0) = 77
    val read = s.read(id, 0, 2)
    read(1) = 88
    assertEquals(s.read(id, 0, 2).toVector, Vector[Byte](12, 34))
  }}

  test("invalid ranges precede missing data and lengths are never clipped") { fresh { s =>
    val missing = chosen(8)
    for ((offset, count) <- List((-1L, 1), (0L, -1), (Long.MaxValue, 1), (0L, ImmutableBytes.MaxReadBytes + 1)))
      intercept[ByteFailure.Invalid](s.read(missing, offset, count))
    intercept[ByteFailure.Missing](s.read(missing, 0L, 0))
    val found = put(s, token(shard), bytes("original")).id
    intercept[ByteFailure.Short](s.read(found, 6L, 3))
    intercept[ByteFailure.Short](s.read(found, Long.MaxValue, 0))
  }}

  test("prepared bytes must match declared length and digest and obey streaming bounds") { fresh { s =>
    val t = token(shard)
    val actual = bytes("a\nb")
    val mismatch = Sha256(digest(bytes("a\r\nb")))
    val refuse = Vector(
      BoundedBlocks(4L, None, Iterator(actual)), BoundedBlocks(2L, None, Iterator(actual)),
      BoundedBlocks(3L, Some(mismatch), Iterator(actual)), BoundedBlocks(0L, None, Iterator(Array.emptyByteArray)),
      BoundedBlocks(ImmutableBytes.MaxObjectBytes + 1, None, Iterator.continually(fail("input was consumed"))),
      BoundedBlocks(ImmutableBytes.MaxBlockBytes + 1L, None, Iterator(new Array[Byte](ImmutableBytes.MaxBlockBytes + 1)))
    )
    refuse.foreach { input =>
      intercept[ByteFailure.Invalid](s.withStaging(t) { s.put(t, input) })
    }
    assert(!s.candidates(shard, None, ImmutableBytes.MaxPageSize).entries.exists(_.isInstanceOf[Candidate.Final]))
    val matched = s.withStaging(t) { s.put(t, BoundedBlocks(3L, Some(Sha256(digest(actual))), Iterator(actual))) }
    assertEquals(s.read(matched.id, 0L, 3).toVector, actual.toVector)
  }}

  test("put needs the exact live writer and erase needs the correct exclusive shard") { fresh { s =>
    val t = token(shard)
    val wrong = t.copy(generation = WriterGeneration(UUID.randomUUID()))
    val unread = BoundedBlocks(1, None, Iterator.continually(fail("input was consumed")))
    intercept[ByteFailure.Busy](s.put(t, unread))
    s.withStaging(t) { intercept[ByteFailure.Busy](s.put(wrong, unread)) }
    val receipt = put(s, t, bytes("n"))
    s.withStaging(t) { intercept[ByteFailure.Busy](s.erase(receipt.id)) }
    assert(s.tryReclaim(other) { intercept[ByteFailure.Busy](s.erase(receipt.id)) }.isDefined)
    intercept[ByteFailure.Busy](s.erase(receipt.id))
    assertEquals(s.read(receipt.id, 0L, 1).toVector, bytes("n").toVector)
  }}

  test("a competing ID cannot replace installed bytes") { fresh { s =>
    val id = chosen(51)
    s.chooseId = _ => Some(id)
    val original = bytes("first\n")
    put(s, token(shard), original)
    intercept[ByteFailure.Collision](put(s, token(shard), bytes("second")))
    assertEquals(s.read(id, 0L, original.length).toVector, original.toVector)
  }}

  test("repeatable erasure leaves neighboring objects intact") { fresh { s =>
    val remove = put(s, token(shard), bytes("remove")).id
    val keep = put(s, token(shard), bytes("keep")).id
    erased(s, remove)
    erased(s, remove)
    intercept[ByteFailure.Missing](s.read(remove, 0L, 1))
    assertEquals(s.read(keep, 0L, 4).toVector, bytes("keep").toVector)
  }}

  test("bounded candidate pages stay in their shard and a scan can restart") { fresh { s =>
    val expected = Vector.fill(7)(put(s, token(shard), bytes("a")).id).map(Candidate.Final.apply)
    val elsewhere = put(s, token(other), bytes("b")).id
    val first = s.candidates(shard, None, 2)
    assert(first.next.isDefined)
    intercept[ByteFailure.Invalid](s.candidates(other, first.next, 2))
    intercept[ByteFailure.Invalid](s.candidates(shard, None, 0))
    intercept[ByteFailure.Invalid](s.candidates(shard, None, ImmutableBytes.MaxPageSize + 1))
    var page = first
    var seen = page.entries
    assert(seen.size <= 2)
    for (_ <- 0 until expected.size if page.next.isDefined) {
      page = s.candidates(shard, page.next, 2)
      assert(page.entries.size <= 2)
      seen ++= page.entries
    }
    assert(page.next.isEmpty)
    assertEquals(seen.size, expected.size)
    assertEquals(seen.toSet, expected.toSet[Candidate])
    assertEquals(s.candidates(other, None, 2).entries, Vector[Candidate](Candidate.Final(elsewhere)))
    assertEquals(s.candidates(shard, None, 20).entries.toSet, expected.toSet[Candidate])
  }}
}
