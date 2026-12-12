package ponygirls.retrieval.clickhouse

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import ponygirls.clickhouse.{Columns, Engines, Row, ServerSuite}
import ponygirls.retrieval.{AdoptedManifest, ManifestSource}
import ponygirls.retrieval.contract.LedgerFixtures.*
import scala.concurrent.duration.*

final class ClickHouseManifestHistorySuite extends ServerSuite {
  import ClickHouseManifestLedger.Kind
  import ClickHouseManifestHistory.{InvalidRow, Limit, seek}
  import ManifestSource.{Declared, Reported}

  override val munitTimeout: Duration = ServerSuite.TestBound + 5.seconds
  private val namespace = "mødel/registry"
  private val budget = 256L * 1024

  store.test("forward pages retain the product's ordinal, exact document, source and reverse-clock times across a reopen") { db =>
    val a = AdoptedManifest(first, Reported, start.plusSeconds(5))
    val b = AdoptedManifest(second.copy(details = None), Declared, start.plusNanos(1000))
    val returned = a.copy(adoptedAt = start)
    val expected = Vector(a, b, returned)
    val ledger = new ClickHouseManifestLedger(namespace)
    Engines.engine(db, Engines.Units).use { engine =>
      ledger.units(engine).unit { live =>
        def adopt(r: AdoptedManifest) = live.adopt(r.manifest, r.source, r.adoptedAt)
        assertEquals(adopt(a), a)
        assertEquals(adopt(a.copy(adoptedAt = start)), a)
        assertEquals(adopt(b), b)
        assertEquals(adopt(returned), returned)
      } *> new ClickHouseManifestLedger(namespace + "x").units(engine).unit(_.adopt(second, Reported, start)).void
    }.unsafeRunSync()
    Engines.engine(db, Engines.Units).use { engine => engine.read { view =>
      val one = seek(view, namespace, None, 1, budget)
      val cut = seek(view, namespace, None, 3, one.nativeBytes)
      assertEquals(cut.rows, one.rows)
      assert(cut.more)
      intercept[Limit](seek(view, namespace, None, 3, one.nativeBytes - 1))
      val continued = seek(view, namespace, Some(one.rows.last.place), 1, budget)
      val last = seek(view, namespace, Some(continued.rows.last.place), 1, budget)
      val all = one.rows ++ continued.rows ++ last.rows
      assertEquals(all.map(_.place), Vector(1L, 2L, 3L))
      assertEquals(all.map(_.adoption), expected)
      assertEquals(all.map(_.document), expected.map(_.manifest.json.noSpaces))
      assertEquals(ledger.history(view, 8), expected.reverse.toList)
      assertEquals(ClickHouseManifestHistory.get(view, namespace, 2L, budget), Some(all(1)))
      assertEquals(ClickHouseManifestHistory.get(view, namespace, 4L, budget), None)
      assert(!last.more)
      assertEquals(seek(view, namespace, Some(last.rows.last.place), 1, budget).rows, Vector.empty)
    }}.unsafeRunSync()
  }

  store.test("forward read and serving ledger both refuse malformed decimal place, body, id and source") { db =>
    val stem = Names.base64(namespace) + "/"
    val document = first.json.noSpaces
    val cols = Columns.empty.copy(s1 = first.id, s2 = "reported", t1 = 1234567L)
    val valid = Row(Kind, stem + "0000000000000000001", document, cols)
    val invalid = Vector(valid.copy(key = stem + "000000000000000000١"), valid.copy(body = " " + document),
      valid.copy(columns = cols.copy(s1 = second.id)), valid.copy(columns = cols.copy(s2 = "different")))
    Engines.engine(db, Engines.Units).use { engine => IO.blocking {
      val ledger = new ClickHouseManifestLedger(namespace)
      invalid.foreach { row =>
        engine.write(_.put(row)).unsafeRunSync()
        intercept[InvalidRow](engine.read(seek(_, namespace, None, 1, budget)).unsafeRunSync())
        intercept[IllegalStateException](engine.read(ledger.current).unsafeRunSync())
        engine.write(_.delete(row.kind, row.key)).unsafeRunSync()
      }
    }}.unsafeRunSync()
  }
}
