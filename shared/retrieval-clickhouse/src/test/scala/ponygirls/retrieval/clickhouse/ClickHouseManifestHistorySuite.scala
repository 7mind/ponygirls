package ponygirls.retrieval.clickhouse

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import ponygirls.clickhouse.{Columns, Engines, Row, ServerSuite}
import ponygirls.retrieval.{AdoptedManifest, ManifestLedger, ManifestSource}
import ponygirls.retrieval.contract.LedgerFixtures.*
import scala.concurrent.duration.*

final class ClickHouseManifestHistorySuite extends ServerSuite {
  import ClickHouseManifestLedger.Kind
  import ClickHouseManifestHistory.{InvalidDensity, InvalidRow, Limit, nativeKey, seek}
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

  store.test("a missing successor refuses even in the lookahead of a row or byte cut") { db =>
    Engines.engine(db, Engines.Units).use { engine =>
      val ledger = new ClickHouseManifestLedger(namespace)
      for {
        _ <- ledger.units(engine).unit { live =>
          Vector(first, second, first).foreach(live.adopt(_, Reported, start))
        }
        one <- engine.read(seek(_, namespace, None, 1, budget).nativeBytes)
        _ <- engine.write(_.delete(Kind, nativeKey(namespace, 2L)))
        _ <- engine.read { view =>
          intercept[InvalidDensity](seek(view, namespace, None, 3, budget))
          intercept[InvalidDensity](seek(view, namespace, None, 1, budget))
          intercept[InvalidDensity](seek(view, namespace, None, 3, one))
          intercept[InvalidDensity](seek(view, namespace, Some(1L), 1, budget))
        }
      } yield ()
    }.unsafeRunSync()
  }

  store.test("a forward traversal outlasts the serving history window without dropping the next place") { db =>
    val ledger = new ClickHouseManifestLedger(namespace)
    val n = ManifestLedger.MaxHistory + 2
    val expected = Vector.tabulate(n)(i => if (i % 2 == 0) first else second)
    Engines.engine(db, Engines.Units).use { engine =>
      for {
        _ <- ledger.units(engine).unit { live =>
          live.adopt(first, Reported, start)
          live.adopt(second, Reported, start)
        }
        // Use the writer's actual two row forms in one fixture insert; the subject is the forward read, not
        // a thousand network round trips through the adoption writer.
        _ <- engine.write { view =>
          val forms = (1L to 2L).map(p => view.get(Kind, nativeKey(namespace, p)).get)
          (3 to n).foreach(p => view.put(forms((p - 1) % forms.size).copy(key = nativeKey(namespace, p.toLong))))
        }
        _ <- engine.read { view =>
          val firstPage = seek(view, namespace, None, ManifestLedger.MaxHistory, budget * 8)
          assert(firstPage.more)
          val lastPage = seek(view, namespace, Some(firstPage.rows.last.place), ManifestLedger.MaxHistory, budget * 8)
          assert(!lastPage.more)
          val seen = firstPage.rows ++ lastPage.rows
          assertEquals(seen.map(_.place), (1L to n.toLong).toVector)
          assertEquals(seen.map(_.document), expected.map(_.json.noSpaces))
          assertEquals(ledger.history(view, ManifestLedger.MaxHistory).map(_.manifest.id), expected.takeRight(ManifestLedger.MaxHistory).reverse.map(_.id).toList)
        }
      } yield ()
    }.unsafeRunSync()
  }

}
