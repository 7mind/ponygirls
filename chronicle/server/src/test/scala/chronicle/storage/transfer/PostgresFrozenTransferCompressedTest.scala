package chronicle.storage.transfer

import cats.effect.unsafe.implicits.global
import chronicle.{Wire as ProductWire, *}
import chronicle.api.Message
import Manifest.*
import PostgresTransferFenceFixture.{current, owned}
import UploadFixtures.{header, pi, request, source}

final class PostgresFrozenTransferCompressedTest extends munit.FunSuite {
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
    def reopen() = new PostgresFrozenTransferArchive(PostgresTransferDatumRenderer, volume.open(frozen, kinds),
      new PostgresFrozenTransferArchiveFiles.Reads(None))
    def checked[A](run: PostgresTransferFence.ReadSession => A): A = fence.readFrozen(frozen)(run).unsafeRunSync()
    val reader = reopen()
    def index(run: PostgresTransferFence.ReadSession => Boolean): Unit = {
      var remaining = 16
      var done = checked(run)
      while (!done && remaining > 0) { remaining -= 1; done = checked(run) }
      assert(done)
    }
    index(s => reader.prepareStep(s, frozen, Kind.Message))
    index(s => reader.compareStep(s, frozen, Kind.Message))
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
