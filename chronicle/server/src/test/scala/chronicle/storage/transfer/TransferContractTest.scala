package chronicle.storage.transfer

import cats.effect.{IO, Resource}
import cats.effect.unsafe.implicits.global
import io.circe.{Decoder, Json}
import io.circe.parser.parse
import java.nio.file.{Files, Path}
import java.util.HexFormat
import ponygirls.auth.{AccountRecord, IndexingService}
import ponygirls.auth.clickhouse.ClickHouseAccounts
import ponygirls.clickhouse.{Columns, Found, KeyRange, ReadView, Row, SnapshotQuery, StagedRow, StagedTable}
import ponygirls.retrieval.lexical.RuleId
import Fixtures.*
import Manifest.*

class TransferContractTest extends TransferContractSuite {
  protected def pair(seed: Fixtures.Seed, options: Fixtures.Options): Resource[IO, Fixtures.Pair] = Fixtures.memory(seed, options)
  precisionCases()
  memoryExtentBudgets()

  test("loss certification requires a matching keyed decision, and distinguishes lost replies from contradictory replies") {
    import chronicle.TransferProgram.certified
    import LostTargetCancellation.{Closed, Decision}
    val h = header(Placement.Store)
    val destination = TargetId(id(91), "native", Backend.MongoDB)
    val request = FreezeRequest(FreezeId(h.freeze), destination, h.placement)
    val frozen = Frozen(request, h)
    val won = Decision(frozen, None, None, h.placement, id(92))
    val saved = Some(Closed.Lost(won))
    val lost = Left(TransferFailure(Refusal.SourceBusy))
    assertEquals(certified(frozen, lost, saved), Right(won))
    assertEquals(certified(frozen, lost, None), lost)
    val other = frozen.copy(request = request.copy(successor = destination.copy(instance = id(93))))
    assertEquals(certified(other, lost, saved), lost)
    assertEquals(certified(frozen, Right(won.copy(transition = id(94))), saved), Left(TransferFailure(Refusal.SourceChanged)))
  }

  test("invalid transfer arguments fail before admission and a failing diagnostic sink remains a failed effect") {
    import chronicle.{TransferCommand, TransferCommandBindings}
    val args = List("migrate-store", "unused", "cancel", "not-a-uuid")
    val failure = new IllegalStateException("diagnostic sink unavailable")
    def run(err: String => IO[Unit]) = TransferCommand.execute(args, TransferCommandBindings.Release(None, None),
      IO.raiseError(new AssertionError("unexpected stop check")), _ => IO.raiseError(new AssertionError("unexpected result")), err)
    (for {
      code <- run(_ => IO.unit)
      failed <- run(_ => IO.raiseError(failure)).attempt
    } yield {
      assertEquals(code.code, 2)
      assertEquals(failed, Left(failure))
    }).unsafeToFuture()
  }

  private lazy val golden = parse(Files.readString(Path.of("server/src/test/fixtures/transfer-v1.json"))).fold(throw _, identity)
  private def get[A: Decoder](field: String)(j: Json): A = j.hcursor.get[A](field).fold(throw _, identity)
  private val semanticA = parse("""{"z":[-0,null],"a":1.20e2}""").fold(throw _, identity)
  private val semanticB = parse("""{"a":120.000,"z":[0.0,null]}""").fold(throw _, identity)
  private val snapshot = Digest.hash(utf8("cursor-fixture"))
  /** Decode predetermined store-neutral account facts via the public export, without a store or random row IDs.
    * These are the same StoredSession/Token/ImperativeUser/Enrollment fields AccountExportSql constructs. */
  private def fixedAccounts: Map[String, Record] = {
    val rows = get[Vector[Json]]("accountInputs")(golden).map { spec =>
      Row(get[String]("kind")(spec), get[String]("key")(spec), get[Json]("body")(spec).noSpaces, Columns.empty)
    }
    val view = new ReadView {
      val maxAnswerBytes: Long = 1L << 20
      val head: Long = 0L
      val stamp: Long = 0L
      def get(kind: String, key: String): Option[Row] = rows.find(row => row.kind == kind && row.key == key)
      def range(r: KeyRange): Vector[Row] = {
        val sorted = rows.filter(row => row.kind == r.kind && row.key.startsWith(r.prefix)).sortBy(_.key)(using textOrder)
        (if (r.reverse) sorted.reverse else sorted).filter { row =>
          r.beyond.forall(k => if (r.reverse) textOrder.lt(row.key, k) else textOrder.gt(row.key, k))
        }.take(r.limit)
      }
      def getAll(keys: Seq[(String, String)], ranges: Seq[KeyRange]): Found = Found(keys.map(get).toVector, ranges.map(range).toVector)
      def staged(table: StagedTable, namespace: String, source: String, stage: String, from: Long, limit: Int): Vector[StagedRow] =
        throw new UnsupportedOperationException("account goldens have no stages")
      def select[A](query: SnapshotQuery)(decode: ponygirls.clickhouse.Record => A): Vector[A] =
        throw new UnsupportedOperationException("account goldens only use the row view")
    }
    val read = ClickHouseAccounts.exported(view, IndexingService.Chronicle)
    def drain(after: Option[String]): Vector[AccountRecord] = {
      val page = read.records(after, 1)
      page.records ++ page.next.toVector.flatMap(c => drain(Some(c)))
    }
    drain(None).map(r => r.kind -> Record.Account(r)).toMap
  }
  private def samples: IO[Map[String, Record]] = goldenDirectoryAndPreference.map { opaqueRows =>
    val ordinary = seed().records.groupBy(_.kind).map((k, rows) => k.toString -> rows.head)
    val wireRaw = utf8("old\nnew\n")
    val oldRevision = RevisionId(session, 1)
    def wirePrefix(n: Int): Prefix = Prefix(1,1,n,4,1,Vector.fill(40)(1.toByte),hash,Some(now))
    val fs = Record.FileExtent(file, 0, objectId, 2, wireRaw.size, ref(wireRaw).sha256, fileRoot)
    val wireRule = RuleId("fixture-rule", 2, hash.hex)
    val a = PieceId(gen, 0, id(40)); val b = PieceId(gen, 1, id(41))
    val posting = PostingEvidence.fromWords(owner, session, IndexSubject.Publication(gen), a.id.toString, expectedWords)
    val wireChunk = semantic("""{"text":"quartz quartz zebra","summary":"snail","tags":["mink"]}""")
    val wireHead = IndexId("chronicle-heads", legacySession, IndexSubject.Head(1), "1")
    val headsWords = PostingEvidence.fromWords("reserved", legacySession, IndexSubject.Head(1), "0", Vector(CountedWord("titl", 1)))
    val raw = Vector.fill(BlockBytes - 1)('x'.toByte) ++ utf8("😀")
    val cp = Record.Checkpoint(checkpoint.copy(part = 1), "input", "output", Some("accepted"), Value.Blocked(ValueForm.Opaque, ref(raw)))
    val r = Vector(
      "framing-left" -> Record.Mutation("a", id(7), "ab", Value.SemanticJson(semanticA), None),
      "framing-right" -> Record.Mutation("a", id(8), "a", Value.SemanticJson(semanticB), Some(id(0))),
      "framing-user-left" -> Record.User("a", "bc", false, ""),
      "framing-user-right" -> Record.User("ab", "c", false, ""),
      "Revision" -> Record.Revision(oldRevision, id(13), epoch, Some(ref(wireRaw.take(4)).sha256.hex), nil, Some(wirePrefix(4)), 1, 1),
      "Origin" -> Record.Origin(epoch, session, Some(rawPath), 1, 1),
      "Message" -> Record.Message(epoch, 0, "text", semantic("\"x\"")),
      "RecordKey" -> Record.RecordKey(epoch, 0, hash),
      "RevisionFile" -> Record.RevisionFile(oldRevision, 0, file, rawPath, ref(wireRaw.take(4))),
      "File" -> Record.File(file, ref(wireRaw)), "FileBlock" -> Record.FileBlock(file, 0, wireRaw),
      "TerminalUpload" -> Record.TerminalUpload(id(70), owner, "source", id(71), 2, session, id(12), true, nil, "intent",
        UploadBase(0,0,0,0,0), wirePrefix(8), 1, 0, Terminal.Committed, Some(nil), None, now.plusSeconds(3), now),
      "UploadPart" -> Record.UploadPart(id(70), 0, "part", 1, 8, 1),
      "Generation" -> ordinary("Generation").asInstanceOf[Record.Generation].copy(passageCount = 2),
      "Passage" -> Record.Passage(gen, 0, firstPassage, value("s"), nil, 1),
      "Piece" -> Record.Piece(a, wireChunk, vector, Some(LegacySearch(None, vector, posting))),
      "historical-absent-vector" -> Record.Piece(b, wireChunk, VectorBits.Absent, None),
      "IndexExpectation" -> Record.IndexExpectation("chronicle-heads", session, 1, true, Some(owner), Some(newer), Some(profile),
        IndexPolicy.MetadataOnly(Omission.Vector), None, Some(description)),
      "IndexInstallation" -> Record.IndexInstallation(installation, 1, Some(profile), Some(space), Vector(owner), Some(owner), InstallationState.Installed,
        2, hash, description, None, wireRule, Some(HeldVectorForm.Float32)),
      "held-form" -> Record.IndexInstallation(held, 1, Some(profile), Some(space), Vector(owner), Some(owner), InstallationState.Held,
        2, hash, description, None, wireRule, Some(HeldVectorForm.Float16)),
      "head-installation" -> Record.IndexInstallation(wireHead, 1, None, None, Vector("reserved"), Some("reserved"), InstallationState.Installed,
        1, hash, description, None, wireRule, None),
      "IndexPiece" -> Record.IndexPiece(installation, 0, a.id.toString, Some(a), None, true, vector, value(text), nil, nil, posting),
      "head-piece" -> Record.IndexPiece(wireHead, 0, "0", None, None, false, VectorBits.Absent, value(""), nil, strings(Vector("title")), headsWords),
      "legacy-origin" -> Record.Origin(ArchiveOrigin.Legacy(RevisionId(session, 9)), session, None, 0, 0),
      "FileExtent" -> fs, "blocked-checkpoint" -> cp,
      "ValueBlock" -> Record.ValueBlock(key(cp), ValueField.Payload, 0, raw.take(BlockBytes)),
      "value-tail" -> Record.ValueBlock(key(cp), ValueField.Payload, BlockBytes, raw.drop(BlockBytes)),
      "interval-low" -> spanIntervals(0), "interval-high" -> spanIntervals(1), "interval-staged" -> spanIntervals(2),
      "preference" -> Record.Account(opaqueRows.find(_.kind == ponygirls.auth.AccountRecord.Preferences).get))
    val fingerprints = opaqueRows.filter(_.kind == ponygirls.auth.AccountRecord.Fingerprints)
    val unicode = Vector("e\u0301", "é", "\ue000", "𐀀").map(name => s"unicode:$name" -> Record.User(name, "Ω", false, ""))
    ordinary ++ r ++ unicode ++ fixedAccounts ++ Vector("fingerprint:owner", "fingerprint:reserved", "fingerprint:zz134").zip(fingerprints.map(Record.Account(_)))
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
      val emptyBrowser = new KindAccumulator(Kind.BrowserSession).finish()
      assertEquals(emptyBrowser.digest.hex, get[String]("emptyBrowserSha256")(golden))
      val missing = summaries.updated(Kind.BrowserSession.ordinal, emptyBrowser)
      assertNotEquals(seal(header(Placement.Store), missing).root, seal(header(Placement.Store), summaries).root)
      val h = header(Placement.Store)
      val sealedManifest = seal(h, summaries)
      assertEquals(sealedManifest.root.hex, get[String]("root")(golden))
      intercept[TransferFailure](seal(h, summaries.filterNot(_.kind == Kind.BrowserSession)))
      val changed = seal(h.copy(frozenAt = h.frozenAt.plusNanos(1000)), summaries)
      assertEquals(intercept[TransferFailure](sealedManifest.requireSame(changed)).code, Refusal.ManifestMismatch)
    }.unsafeToFuture()
  }

  test("semantic JSON decimal and key-order alternatives are identical; opaque lexemes stay different") {
    val prototype: Record.Profile = Record.Profile(profile, space, "policy", Value.SemanticJson(semanticA))
    assertEquals(encode(prototype), encode(prototype.copy(descriptor = Value.SemanticJson(semanticB))))
    assertEquals(intercept[TransferFailure](encode(prototype.copy(descriptor = value(semanticA.noSpaces)))).code, Refusal.InvalidRecord)
    val blocked = ValueRef(BlockBytes.toLong + 1, hash)
    encode(prototype.copy(descriptor = Value.Blocked(ValueForm.SemanticJson, blocked)))
    assertEquals(intercept[TransferFailure](encode(prototype.copy(descriptor = Value.Blocked(ValueForm.Opaque, blocked)))).code, Refusal.InvalidRecord)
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
