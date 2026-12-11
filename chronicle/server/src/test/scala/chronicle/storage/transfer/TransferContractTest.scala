package chronicle.storage.transfer

import cats.effect.{IO, Resource}
import cats.effect.unsafe.implicits.global
import io.circe.{Decoder, Json}
import io.circe.parser.parse
import java.nio.file.{Files, Path}
import java.util.HexFormat
import Fixtures.*
import Manifest.*

class TransferContractTest extends TransferContractSuite {
  protected def pair(seed: Fixtures.Seed, options: Fixtures.Options): Resource[IO, Fixtures.Pair] = Fixtures.memory(seed, options)
  precisionCases()

  private lazy val golden = parse(Files.readString(Path.of("server/src/test/fixtures/transfer-v1.json"))).fold(throw _, identity)
  private def get[A: Decoder](field: String)(j: Json): A = j.hcursor.get[A](field).fold(throw _, identity)
  private val semanticA = parse("""{"z":[-0,null],"a":1.20e2}""").fold(throw _, identity)
  private val semanticB = parse("""{"a":120.000,"z":[0.0,null]}""").fold(throw _, identity)
  private val snapshot = Digest.hash(utf8("cursor-fixture"))
  private def samples: IO[Map[String, Record]] = accounts.map { opaqueRows =>
    val ordinary = seed().records.groupBy(_.kind).map((k, rows) => k.toString -> rows.head)
    val fs = seed(Placement.Files(fileRoot)).records.find(_.kind == Kind.FileExtent).get
    val raw = Vector.fill(BlockBytes - 1)('x'.toByte) ++ utf8("😀")
    val cp = Record.Checkpoint(checkpoint.copy(part = 1), "input", "output", Some("accepted"), Value.Blocked(ValueForm.Opaque, ref(raw)))
    val r = Vector(
      "framing-left" -> Record.Mutation("a", id(7), "ab", Value.SemanticJson(semanticA), None),
      "framing-right" -> Record.Mutation("a", id(8), "a", Value.SemanticJson(semanticB), Some(id(0))),
      "framing-user-left" -> Record.User("a", "bc", false, ""),
      "framing-user-right" -> Record.User("ab", "c", false, ""),
      "historical-absent-vector" -> Record.Piece(PieceId(gen, 1, id(41)), value(text), VectorBits.Absent, None),
      "legacy-origin" -> Record.Origin(ArchiveOrigin.Legacy(RevisionId(session, 9)), session, None, 0, 0),
      "FileExtent" -> fs, "blocked-checkpoint" -> cp,
      "ValueBlock" -> Record.ValueBlock(key(cp), ValueField.Payload, 0, raw.take(BlockBytes)),
      "value-tail" -> Record.ValueBlock(key(cp), ValueField.Payload, BlockBytes, raw.drop(BlockBytes)),
      "interval-low" -> spanIntervals(0), "interval-high" -> spanIntervals(1), "interval-staged" -> spanIntervals(2),
      "preference" -> Record.Account(opaqueRows.find(_.kind == ponygirls.auth.AccountRecord.Preferences).get))
    val fingerprints = opaqueRows.filter(_.kind == ponygirls.auth.AccountRecord.Fingerprints)
    val unicode = Vector("e\u0301", "é", "\ue000", "𐀀").map(name => s"unicode:$name" -> Record.User(name, "Ω", false, ""))
    ordinary ++ r ++ unicode ++ Vector("fingerprint:owner", "fingerprint:reserved", "fingerprint:zz134").zip(fingerprints.map(Record.Account(_)))
  }
  private def hex(s: String): Bytes = HexFormat.of().parseHex(s).toVector
  private def inputRows(sample: Map[String, Record]): Vector[(Json, Record)] = get[Vector[Json]]("records")(golden).map { spec =>
    spec -> sample(get[String]("sample")(spec))
  }

  test("independent v1 frames, fixed ranges, kind digests and sealed root (including empty kinds)") {
    samples.map { sample =>
      val inputs = inputRows(sample)
      inputs.foreach { (spec, row) =>
        val expectedBytes = spec.hcursor.get[String]("bytes").fold(_ =>
          hex(get[String]("bytesPrefix")(spec)) ++ Vector.fill(get[Int]("repeat")(spec))(get[Int]("repeatByte")(spec).toByte) ++
            spec.hcursor.get[String]("bytesSuffix").toOption.toVector.flatMap(hex), hex)
        val emitted = encode(row)
        assert(emitted == expectedBytes, s"v1 bytes differ for ${get[String]("sample")(spec)}")
        assertEquals(Digest.hash(emitted).hex, get[String]("sha256")(spec))
      }
      val summaries = Kind.values.toVector.map { k =>
        val acc = new KindAccumulator(k)
        val matching = inputs.map(_._2).filter(_.kind == k)
        (if (k.accountKind.nonEmpty) matching.reverse else matching.sortBy(key)(using keyOrder)).foreach(acc.add)
        acc.finish()
      }
      val expected = get[Vector[Json]]("summaries")(golden)
      val fromFixture = expected.map { j =>
        val kind = Kind.values.find(_.id == get[Int]("kind")(j)).get
        val ranges = get[Vector[Json]]("ranges")(j).map(r =>
          RangeSummary(get[Int]("range")(r), get[Long]("count")(r), get[Long]("bytes")(r), Digest.parse(get[String]("sha256")(r))))
        KindSummary(kind, get[Long]("count")(j), get[Long]("bytes")(j), ranges, Digest.parse(get[String]("sha256")(j)))
      }
      assertEquals(summaries, fromFixture)
      val h = header(Placement.Store)
      val sealedManifest = seal(h, summaries)
      assertEquals(sealedManifest.root.hex, get[String]("root")(golden))
      intercept[TransferFailure](seal(h, summaries.filterNot(_.kind == Kind.BrowserSession)))
      val changed = seal(h.copy(frozenAt = h.frozenAt.plusNanos(1000)), summaries)
      assertEquals(intercept[TransferFailure](sealedManifest.requireSame(changed)).code, Refusal.ManifestMismatch)
    }.unsafeToFuture()
  }

  test("semantic JSON decimal and key-order alternatives are identical; opaque lexemes stay different") {
    val prototype: Record.Mutation = Record.Mutation("a", id(7), "hash", Value.SemanticJson(semanticA), None)
    assertEquals(encode(prototype), encode(prototype.copy(result = Value.SemanticJson(semanticB))))
    val exact: Record.Checkpoint = Record.Checkpoint(checkpoint, "input", "output", None, value("-0"))
    assertNotEquals(encode(exact), encode(exact.copy(payload = value("0"))))
  }

  test("cursor v1 framing, strict consumption and unsigned UTF-8/UUID comparison") {
    val cursor = Cursor(Kind.Interval, snapshot, CursorPosition.Keyset(key(spanIntervals(1))))
    val encoded = get[String]("cursor")(golden)
    assertEquals(encodeCursor(cursor), encoded)
    assertEquals(decodeCursor(encoded), cursor)
    assertEquals(intercept[TransferFailure](decodeCursor(encoded + "=")).code, Refusal.InvalidCursor)
    val account = Cursor(Kind.Fingerprint, snapshot, CursorPosition.Account(id(112), utf8("opaque-native-position")))
    assertEquals(encodeCursor(account), get[String]("accountCursor")(golden))
    assertEquals(decodeCursor(get[String]("accountCursor")(golden)).accountPosition(id(112)), utf8("opaque-native-position"))
    assertEquals(intercept[TransferFailure](account.accountPosition(id(113))).code, Refusal.InvalidCursor)
    val a = Key(Kind.Source, Vector(Part.Id(new java.util.UUID(Long.MaxValue, 0))))
    val b = Key(Kind.Source, Vector(Part.Id(new java.util.UUID(Long.MinValue, 0))))
    assert(keyOrder.lt(a, b))
    val privateUse = key(Record.User("\ue000", "", false, ""))
    val supplementary = key(Record.User("𐀀", "", false, ""))
    assert(keyOrder.lt(privateUse, supplementary))
  }
}
