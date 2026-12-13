package chronicle.storage.transfer

import cats.effect.unsafe.implicits.global
import io.circe.Json
import io.circe.parser.parse
import java.io.{ByteArrayInputStream, ByteArrayOutputStream, DataOutputStream, ObjectInputStream, ObjectOutputStream}
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{Files, Path}
import java.security.MessageDigest
import java.util.{Base64, HexFormat}
import scala.collection.immutable.HashMap
import Manifest.*

final class TransferFrameComparisonTest extends munit.FunSuite {
  private val h = Fixtures.header(Placement.Store)
  private val reservation = Reservation(Frozen(FreezeRequest(FreezeId(h.freeze),
    TargetId(Fixtures.id(111), "comparison", Backend.MongoDB), h.placement), h), Fixtures.hash)
  private val snapshot = ExportWitness.Source(reservation.frozen).snapshot
  private val bounds = Bounds.Production
  private val left: Record.User = Record.User("a", "bc", false, "")
  private val right: Record.User = Record.User("ab", "c", false, "")
  private val users = Page(Vector(left, right), None)
  private lazy val samples = parse(Files.readString(Path.of("server/src/test/fixtures/transfer-v1.json"))).fold(throw _, identity)
    .hcursor.get[Vector[Json]]("records").fold(throw _, identity)
  private def fixture(name: String): Bytes = {
    val spec = samples.find(_.hcursor.get[String]("sample").contains(name)).get
    HexFormat.of().parseHex(spec.hcursor.get[String]("bytes").fold(throw _, identity)).toVector
  }
  private def progress(k: Kind) = Progress(Sequence(23), Phase.Copy(k, None))
  private def cursor(r: Record) = Cursor(r.kind, snapshot, CursorPosition.Keyset(key(r)))
  private def refusal(code: Refusal)(act: => Any): Unit = assertEquals(intercept[TransferFailure](act).code, code)
  private def sha(bytes: Bytes): Digest = Digest(MessageDigest.getInstance("SHA-256").digest(bytes.toArray).toVector)

  test("a byte cut leaves the next row pending; one missing byte for the first row is a refusal") {
    val weight = fixture("framing-user-left").size
    val one = Bounds(2, weight)
    val seed = Fixtures.Seed(h, users.records, Map.empty)
    Fixtures.memory(seed, Fixtures.Options()).use { p =>
      val request = FreezeRequest(FreezeId(h.freeze), p.targetId, h.placement)
      for {
        _ <- p.source.freeze(request)
        first <- p.source.exporting(one)(_.page(Kind.User, None))
        last <- p.source.exporting(one)(_.page(Kind.User, first.next))
        refused <- p.source.exporting(Bounds(2, weight - 1))(_.page(Kind.User, None)).attempt
      } yield {
        assertEquals(first.records, Vector[Record](left)); assert(first.next.nonEmpty)
        assertEquals(last, Page(Vector(right), None))
        assertEquals(refused.swap.toOption.collect { case t: TransferFailure => t.code }, Some(Refusal.Limit))
        first.check(Kind.User, None, first.next.get.snapshot, one)
        refusal(Refusal.Limit)(first.check(Kind.User, None, first.next.get.snapshot, Bounds(2, weight - 1)))
      }
    }.unsafeToFuture()
  }

  test("warming does not grant a page's order, bounds or continuation under a different request") {
    val exact = Bounds(2, fixture("framing-user-left").size + fixture("framing-user-right").size)
    users.check(Kind.User, None, snapshot, exact)
    def check(p: Page, after: Option[Cursor] = None): Unit = p.check(Kind.User, after, snapshot, exact)
    refusal(Refusal.Limit)(users.check(Kind.User, None, snapshot, exact.copy(bytes = exact.bytes - 1)))
    refusal(Refusal.Duplicate)(check(Page(Vector(left, left), None)))
    refusal(Refusal.Duplicate)(check(Page(Vector(right, left), None)))
    refusal(Refusal.InvalidCursor)(check(users.copy(next = Some(cursor(left)))))
    val prior = Some(cursor(left)); refusal(Refusal.InvalidCursor)(check(Page(Vector(right), prior), prior))
    refusal(Refusal.InvalidCursor)(check(users, Some(cursor(right).copy(snapshot = Fixtures.hash))))
    refusal(Refusal.InvalidRecord)(Page(Vector(left.copy(login = "\ud800")), None).check(Kind.User, None, snapshot, exact))
  }

  test("an invalid tail of an over-budget supplied unit still takes precedence over the byte limit") {
    val budget = Bounds(4, fixture("framing-user-left").size)
    val tail: Record.User = right.copy(id = "d")
    val page = Page(Vector(left, right, right.copy(id = "c"), tail), None)
    val unit = ImportUnit(reservation, progress(Kind.User), page, Fixtures.hash)
    refusal(Refusal.Limit)(unit.check(budget))
    val malformed = page.copy(records = page.records.updated(3, tail.copy(credentialIdentity = "\ud800")))
    refusal(Refusal.InvalidRecord)(unit.copy(page = malformed).check(budget))
  }

  test("a base Java-serialized user can be read, framed and written without persisting its cache") {
    // ObjectOutputStream of the framing-user-left fixture with the unmodified Record at 21d80168d.
    val stream = Base64.getMimeDecoder.decode(
      """rO0ABXNyAC9jaHJvbmljbGUuc3RvcmFnZS50cmFuc2Zlci5NYW5pZmVzdCRSZWNvcmQkVXNlcpTwr8m1H8ewAgAEWgAHZW5hYmxl
        |ZEwAEmNyZWRlbnRpYWxJZGVudGl0eXQAEkxqYXZhL2xhbmcvU3RyaW5nO0wAAmlkcQB+AAFMAAVsb2dpbnEAfgABeHIAKmNocm9u
        |aWNsZS5zdG9yYWdlLnRyYW5zZmVyLk1hbmlmZXN0JFJlY29yZHfb3lgWmVXtAgABTAAEa2luZHQAKkxjaHJvbmljbGUvc3RvcmFn
        |ZS90cmFuc2Zlci9NYW5pZmVzdCRLaW5kO3hwc3IAMGNocm9uaWNsZS5zdG9yYWdlLnRyYW5zZmVyLk1hbmlmZXN0JEtpbmQkJGFu
        |b24kNljTOiFrwaVoAgAAeHIAKGNocm9uaWNsZS5zdG9yYWdlLnRyYW5zZmVyLk1hbmlmZXN0JEtpbmR3bgRVxigjTQIAA0kAAmlk
        |TAALYWNjb3VudEtpbmR0AA5Mc2NhbGEvT3B0aW9uO0wABmZhbWlseXQALExjaHJvbmljbGUvc3RvcmFnZS90cmFuc2Zlci9NYW5p
        |ZmVzdCRGYW1pbHk7eHAAAAABc3IAJnNjYWxhLnJ1bnRpbWUuTW9kdWxlU2VyaWFsaXphdGlvblByb3h5AAAAAAAAAAECAAFMAAtt
        |b2R1bGVDbGFzc3QAEUxqYXZhL2xhbmcvQ2xhc3M7eHB2cgALc2NhbGEuTm9uZSRGUCT2U8qUrAIAAHhyAAxzY2FsYS5PcHRpb27+
        |aTf92w5mdAIAAHhwc3IAMmNocm9uaWNsZS5zdG9yYWdlLnRyYW5zZmVyLk1hbmlmZXN0JEZhbWlseSQkYW5vbiQ1l8XKItMYPfAC
        |AAJJAAtfJG9yZGluYWwkMUwAByRuYW1lJDFxAH4AAXhyACpjaHJvbmljbGUuc3RvcmFnZS50cmFuc2Zlci5NYW5pZmVzdCRGYW1p
        |bHliZKbtxz+ctAIAAHhwAAAAAHQACUF1dGhvcml0eQB0AAB0AAFhdAACYmM=""".stripMargin)
    val restored = new ObjectInputStream(new ByteArrayInputStream(stream)).readObject().asInstanceOf[Record]
    assertEquals(restored, left: Record)
    assertEquals(encode(restored), fixture("framing-user-left"))
    val bytes = new ByteArrayOutputStream
    val out = new ObjectOutputStream(bytes); out.writeObject(restored); out.close()
    assertEquals(bytes.toByteArray.toVector, stream.toVector)
  }

  test("same-key copies validate their own width and words; frame warming is not product identity") {
    val id = PieceId(Fixtures.gen, 0, Fixtures.id(40))
    val words = Fixtures.vector
    val row: Record.Piece = Record.Piece(id, Fixtures.semantic("""{"text":"quartz quartz zebra","summary":"snail","tags":["mink"]}"""), words,
      Some(LegacySearch(None, words, PostingEvidence.fromWords(Fixtures.owner, Fixtures.session,
        IndexSubject.Publication(id.origin), id.id.toString, Fixtures.expectedWords))))
    val lookup = HashMap[Record, Int](row -> 1)
    val expected = fixture("Piece")
    val exported = encode(row).toArray; java.util.Arrays.fill(exported, 0.toByte)
    assertEquals(encode(row), expected)
    val twin = Record.Piece(row.id, row.payload, row.vector, row.legacySearch)
    assertEquals(lookup.get(twin), Some(1)); assertEquals(encode(twin), expected); assertEquals(lookup.get(twin), Some(1))
    assertEquals(twin.productIterator.toList, List(row.id, row.payload, row.vector, row.legacySearch))
    val original = ImportUnit.prepare(reservation, progress(row.kind), Page(Vector(row), None), bounds)
    val bad = row.copy(vector = VectorBits.Present(3, Vector(0, 0)))
    refusal(Refusal.InvalidRecord)(encode(bad).size)
    val changed = row.copy(vector = VectorBits.Present(2, Vector(0x80000000, 0x3eaaa001)))
    refusal(Refusal.JournalDivergence)(original.copy(page = Page(Vector(changed), None)).check(bounds))
    // First vector precedes optional legacy search (which still holds the original words).
    val pattern = HexFormat.of().parseHex("0100000002800000003eaaa000").toVector
    val start = expected.indexOfSlice(pattern); assert(start >= 0)
    val replacement = expected.updated(start + pattern.size - 1, 1.toByte)
    Seq(row -> expected, changed -> replacement).foreach { (p, bytes) =>
      val acc = new KindAccumulator(Kind.Piece); acc.add(p)
      assertEquals(acc.finish().ranges, Vector(RangeSummary(0, 1, expected.size.toLong, sha(bytes))))
    }
  }

  test("mutable account fingerprint is reobserved even when checking the original unit") {
    Fixtures.goldenDirectoryAndPreference.map { accounts =>
      val row: Record.Account = Record.Account(accounts.head)
      val expected = fixture("fingerprint:owner")
      assertEquals(encode(row), expected)
      val unit = ImportUnit.prepare(reservation, progress(row.kind), Page(Vector(row), None), bounds)
      val actual = row.account.fingerprint; val offset = expected.indexOfSlice(actual.toVector); assert(offset >= 0)
      actual(0) = (~actual(0)).toByte
      assertEquals(key(row).parts, Vector[Part](Part.Hash(Digest(actual.toVector))))
      assertEquals(encode(row), expected.updated(offset, actual(0)))
      refusal(Refusal.JournalDivergence)(unit.check(bounds))
    }.unsafeToFuture()
  }

  test("unit SHA frames reservation, sequence, kind, cursors and individual fixture rows; range SHA only concatenates rows") {
    val frames = Vector(fixture("framing-user-left"), fixture("framing-user-right"))
    val at = progress(Kind.User)
    def long(n: Long) = ByteBuffer.allocate(8).putLong(n).array().toVector
    def unitHash(fields: Vector[Bytes]): Digest = {
      val result = new ByteArrayOutputStream; val out = new DataOutputStream(result)
      def field(b: Bytes): Unit = { out.writeInt(b.size); out.write(b.toArray) }
      field("chronicle-transfer-copy-unit-v1".getBytes(UTF_8).toVector); out.writeInt(fields.size); fields.foreach(field)
      sha(result.toByteArray.toVector)
    }
    val meta = Vector(reservation.binding.bytes, long(at.sequence.value), long(Kind.User.id), Vector.empty[Byte])
    val split = Page(Vector(left), Some(cursor(left)))
    val fullUnit = ImportUnit.prepare(reservation, at, users, bounds)
    val splitUnit = ImportUnit.prepare(reservation, at, split, bounds)
    assertEquals(fullUnit.digest, unitHash(meta ++ Vector(Vector.empty[Byte]) ++ frames))
    assertEquals(splitUnit.digest, unitHash(meta ++ Vector(encodeCursor(cursor(left)).getBytes(UTF_8).toVector, frames.head)))
    assertNotEquals(splitUnit.digest, fullUnit.digest)
    Seq(Vector(users), Vector(split, Page(Vector(right), None))).foreach { pages =>
      val acc = new KindAccumulator(Kind.User); pages.foreach(_.records.foreach(acc.add))
      assertEquals(acc.finish().ranges, Vector(RangeSummary('a'.toInt, 2, frames.flatten.size.toLong, sha(frames.flatten))))
    }
  }
}
