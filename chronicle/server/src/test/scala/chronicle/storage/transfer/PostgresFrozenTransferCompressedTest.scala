package chronicle.storage.transfer

import cats.effect.unsafe.implicits.global
import chronicle.{Wire as ProductWire, *}
import chronicle.api.{Chunk, Message, Span}
import java.util.UUID
import Manifest.*
import PostgresTransferFenceFixture.{current, owned}
import UploadFixtures.{header, pi, request, source}

final class PostgresFrozenTransferCompressedTest extends munit.FunSuite {
  private def finish(step: => Boolean): Unit = {
    var remaining = 16
    var done = step
    while (!done && remaining > 0) { remaining -= 1; done = step }
    assert(done)
  }

  private def checkMessage(text: String): Unit = owned { f =>
    f.db.initialize()
    val archive = new PostgresArchive(f.db, f.config)
    val input = header(1) ++ pi("message", "s", "user", text, 1)
    archive.ingest("a", request(source(), 0, input))
    val want = canonicalJson(ProductWire.encode(Message.codecJson, input.messages.head))
    val ref = ValueRef(want.size.toLong, Digest.hash(want))
    val (stored, compression) = f.db.transaction(c => Sql.one(c,
      "SELECT pg_column_size(value),pg_column_compression(value) FROM ch_epoch_messages")(r => r.getLong(1) -> Option(r.getString(2))).get)
    assert(compression.nonEmpty && stored > 8188, s"fixture did not exercise the compressed admission: $stored/$compression")
    println(s"compressed archive fixture: stored=$stored compression=$compression canonical=${want.size} oldCharge=${(stored+4)*256}")

    val fence = current(f.db)
    val frozen = fence.freeze(PostgresTransferFenceFixture.request()).unsafeRunSync()
    val volume = new PostgresTransferOrderMemory
    val kinds = PostgresFrozenTransferArchive.orderKinds
    def reopen() = new PostgresFrozenTransferArchive(frozen, PostgresTransferDatumRenderer, volume.open(frozen, kinds),
      new PostgresFrozenTransferArchiveFiles.Reads(None))
    def checked[A](run: PostgresTransferFence.ReadSession => A): A = fence.readFrozen(frozen)(run).unsafeRunSync()
    val reader = reopen()
    // A message read takes its revision's legacy evidence from the Origin partition: complete and compare that first.
    for (kind <- List(Kind.Origin, Kind.Message)) {
      finish(checked(s => reader.prepareStep(s, frozen, kind)))
      finish(checked(s => reader.compareStep(s, frozen, kind)))
    }
    val page = try checked(s => reader.parents(s, frozen, Kind.Message, None, Bounds.Production)) catch {
      case e: TransferFailure =>
        println(s"compressed archive refusal: ${e.code} ${e.kind}")
        throw e
    }
    val row = page.read.page.records match {
      case Vector(row: Record.Message) => row
      case _ => fail("expected one epoch message")
    }
    if (want.size <= BlockBytes) {
      row.message match {
        case Value.SemanticJson(value) => assertEquals(canonicalJson(value), want)
        case _ => fail("expected an inline message")
      }
      assertEquals(page.fields, Vector.empty)
    } else {
      assertEquals(row.message, Value.Blocked(ValueForm.SemanticJson, ref))
      val field = page.fields match {
        case Vector(field) => field
        case _ => fail("expected one blocked field")
      }
      f.reopened { freshFence =>
        val reopened = reopen()
        want.grouped(BlockBytes).zipWithIndex.foreach { (expected, i) =>
          val at = i.toLong * BlockBytes
          val bytes = freshFence.readFrozen(frozen)(s =>
            reopened.block(s, field.entry, PostgresTransferBlockSeam.Window.Datum(at))).unsafeRunSync()
          assertEquals(bytes, expected)
        }
      }
    }
  }

  private def mixed(size: Int): String = {
    val rng = new java.util.Random(82304)
    val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789"
    val random = Array.fill(size / 3)(alphabet(rng.nextInt(alphabet.length))).mkString
    random + "x" * (size - random.length)
  }

  test("a product-written mixed-entropy epoch message exports the independently encoded value") {
    checkMessage(mixed(88 * 1024))
  }

  test("a blocked compressed epoch message yields every canonical window after reopen") {
    checkMessage(mixed(BlockBytes + 73))
  }

  import PostgresCompressedDatumFixture.*
  private val cap = 2L * BlockBytes
  private def prove(f: PostgresTransferFenceFixture.Fixture, witness: Frozen, probe: StatementProbe, id: String) =
    checked(f, witness, probe)(s => PostgresTransferDatumRenderer.admit(s, Kind.Message, query(s, id)).prove())

  private def refuse(f: PostgresTransferFenceFixture.Fixture, witness: Frozen, id: String, expectExpansion: Boolean): Unit = {
    val probe = new StatementProbe
    val refusal = intercept[TransferFailure](prove(f, witness, probe, id))
    assertEquals((refusal.code, refusal.kind), (Refusal.Limit, Some(Kind.Message)))
    val statements = probe.observations.map(_.sql)
    assert(statements.nonEmpty && !statements.exists(_.contains("value::text")), "refusal must precede the text fetch")
    assertEquals(statements.exists(_.contains("pg_catalog.#>")), expectExpansion)
  }

  test("the stored bound gates the expansion probe, not the native expanded-value cap") {
    owned { f =>
      f.db.initialize()
      val below = plant(f.db, "below", "lz4", 2084000, BlockBytes)
      val above = plant(f.db, "above", "lz4", 2085000, BlockBytes)
      assert(below.compression.nonEmpty && above.compression.nonEmpty)
      assert(below.stored <= cap && cap < above.stored && above.stored - below.stored < 2048, s"$below / $above")
      assert(below.expanded > cap && above.expanded > cap)
      val witness = current(f.db).freeze(PostgresTransferFenceFixture.request()).unsafeRunSync()
      refuse(f, witness, "below", expectExpansion = true)
      refuse(f, witness, "above", expectExpansion = false)
    }
  }

  test("the packed charge is the true expanded size within the probe cap and the worst case above it") {
    owned { f =>
      f.db.initialize()
      val within = plant(f.db, "within", "lz4", 0, 600000)
      val above = plant(f.db, "above", "lz4", 100000, 3000000)
      val plain = plant(f.db, "plain", "external", 0, 1000)
      assert(within.compression.nonEmpty && above.compression.nonEmpty && plain.compression.isEmpty)
      assert(within.stored <= 64 * 1024 && above.stored > 64 * 1024, s"$within / $above")
      def charged(id: String): Long = f.db.transaction(c => Sql.one(c,
        s"SELECT ${PostgresFrozenTransferRead.packedJsonbBytes("value")} FROM zz_transfer_datum_fixture WHERE id=?", id)(_.getLong(1))).get
      assertEquals(charged("within"), within.expanded * 6)
      assertEquals(charged("above"), (above.stored + 4) * 256 * 6)
      assertEquals(charged("plain"), plain.stored * 6)

      f.db.transaction { c =>
        Sql.exec(c, "CREATE TABLE zz_words(id int PRIMARY KEY, words tsvector NOT NULL)")
        Sql.exec(c, "ALTER TABLE zz_words ALTER COLUMN words SET COMPRESSION lz4")
        Sql.exec(c, "INSERT INTO zz_words SELECT 1, to_tsvector('simple', (SELECT string_agg('word' || lpad(i::text, 6, '0'), ' ') FROM generate_series(1, 3000) i))")
      }
      val (stored, compression, size, charge) = f.db.transaction(c => Sql.one(c,
        s"SELECT pg_column_size(words), pg_column_compression(words), pg_column_size(words || ''::tsvector), ${PostgresFrozenTransferRead.packedWordsBytes("words")} FROM zz_words")(r =>
        (r.getLong(1), Option(r.getString(2)), r.getLong(3), r.getLong(4))).get)
      assert(compression.contains("lz4") && size > stored, s"$stored/$compression/$size")
      assertEquals(charge, size * 6)
    }
  }

  test("a product publication with compressed word evidence matches the uncharged oracle's canonical Piece") {
    owned { f =>
      f.db.initialize()
      f.db.transaction(c => Sql.exec(c, "ALTER TABLE ch_search_words ALTER COLUMN words SET COMPRESSION lz4"))
      val alphabet = ('a' to 'z') ++ ('0' to '9')
      val tokens = new scala.util.Random(53081).shuffle(for (a <- alphabet; b <- alphabet) yield s"$a$b")
      val text = tokens.take(682).mkString(" ")
      // One long repeated lexeme supplies a compressible run; the other distinct terms
      // keep the physical vector above the old threshold even after compression.
      val summary = ("x" * 500) + " " + tokens.slice(682, 848).mkString(" ")
      val tags = tokens.drop(1015).grouped(21).map(_.mkString(" ")).toList
      val m = PublicationFixtures.message("body", 0, text)
      val archive = new PostgresArchive(f.db, f.config)
      val revision = archive.ingest("a", PublicationFixtures.request(List(m)))
      val claim = archive.claim(Set(f.config.profile), ClaimScope.Owner("a"), Worker.Leases.production.lease.toSeconds.toInt).get
      val piece = Chunk(UUID.randomUUID(), revision.sessionId, text, summary, tags, List(Span(m.id, 0, text.length)), 0.0)
      assert(archive.publish(claim, List(IndexedChunk(piece, List(1.0, 0.0, 0.0)))))
      val (stored, compression) = f.db.transaction(c => Sql.one(c,
        "SELECT pg_column_size(words),pg_column_compression(words) FROM ch_search_words WHERE id=?", piece.id)(r =>
        r.getLong(1) -> Option(r.getString(2))).get)
      assert(compression.nonEmpty && stored > 5457, s"word fixture did not exercise the refusal: $stored/$compression")
      println(s"compressed words fixture: stored=$stored compression=$compression oldCharge=${(stored+4)*256*6}")

      val kind = Kind.Piece
      val fence = current(f.db)
      val witness = fence.freeze(PostgresTransferFenceFixture.request()).unsafeRunSync()
      val volume = new PostgresTransferOrderMemory
      val reader = new PostgresFrozenTransferPublication(PostgresTransferDatumRenderer, volume.open(witness, Set(kind)))
      finish(fence.readFrozen(witness)(s => reader.prepareOrder(s, witness, kind)).unsafeRunSync())
      finish(fence.readFrozen(witness)(s => reader.compareOrder(s, witness, kind)).unsafeRunSync())
      def read(s: PostgresTransferFence.ReadSession): Record.Piece =
        reader.parents(s, witness, kind, None, Bounds.Production).read.page.records match {
          case Vector(row: Record.Piece) => row
          case _ => fail("expected the published Piece")
        }
      // Independent oracle path: bypass only the charge for this one frozen words row. All
      // evidence reads, validity checks and canonical encoding still run on the product row.
      val probes = new java.util.concurrent.atomic.AtomicInteger
      val oracle = new StatementProbe(oracleSql = sql => {
        val from = sql.lastIndexOf(" FROM ONLY ")
        if (from >= 0 && sql.substring(from).contains(".\"ch_search_words\" WHERE id=?") &&
          sql.take(from).contains("pg_column_compression(words)")) {
          probes.incrementAndGet()
          "SELECT 0::bigint" + sql.substring(from)
        } else sql
      })
      val expected = checked(f, witness, oracle)(read)
      assertEquals(probes.get(), 1)
      assertEquals(expected.id.id, piece.id)
      assertEquals(expected.payload, Value.SemanticJson(ProductWire.encode(Chunk.codecJson, piece)))
      assert(expected.legacySearch.nonEmpty)
      val actual = try fence.readFrozen(witness)(read).unsafeRunSync() catch {
        case e: TransferFailure =>
          println(s"compressed words refusal: ${e.code} ${e.kind}")
          throw e
      }
      assertEquals(encode(actual), encode(expected))
    }
  }

  for (method <- Vector("pglz", "lz4", "external")) {
    test(s"$method JSONB observes the native cap and refuses one more byte before fetching text") {
      owned { f =>
        f.db.initialize()
        // Binary scalar string: four-byte varlena header, container header, and string JEntry.
        val n = 2 * BlockBytes - 12
        val exact = plant(f.db, "exact", method, 0, n)
        val excess = plant(f.db, "excess", method, 0, n + 1)
        assertEquals((exact.expanded, excess.expanded), (cap, cap + 1L))
        assertEquals(exact.compression, Option.unless(method == "external")(method))
        assertEquals(excess.compression, exact.compression)
        val witness = current(f.db).freeze(PostgresTransferFenceFixture.request()).unsafeRunSync()
        val want = utf8("\"" + ("x" * n) + "\"")
        assertEquals(prove(f, witness, new StatementProbe, "exact").ref, ValueRef(want.size.toLong, Digest.hash(want)))
        refuse(f, witness, "excess", expectExpansion = exact.compression.nonEmpty)
      }
    }
  }
}
