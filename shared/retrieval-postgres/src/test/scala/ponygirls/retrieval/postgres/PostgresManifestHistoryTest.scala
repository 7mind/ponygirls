package ponygirls.retrieval.postgres

import ponygirls.retrieval.*
import ponygirls.retrieval.contract.LedgerFixtures.*
import java.nio.charset.StandardCharsets.UTF_8

final class PostgresManifestHistoryTest extends munit.FunSuite {
  private def ledger[A](run: (OwnTableBackend, PostgresManifestLedger) => A): A = {
    val db = new OwnTableBackend
    try run(db, new PostgresManifestLedger(db.table, "bounded-history")) finally db.drop()
  }

  test("seeks resume in adoption order in the named schema and namespace") {
    ledger { (db, held) =>
      val foreign = new PostgresManifestLedger(db.table, "other-namespace")
      val manifestAndSource = Vector(first -> ManifestSource.Reported, second -> ManifestSource.Declared, first -> ManifestSource.Reported)
      val expected = db.tx { c =>
        foreign.on(c).adopt(second, ManifestSource.Reported, start)
        manifestAndSource.zipWithIndex.map { case ((manifest, source), i) => held.on(c).adopt(manifest, source, start.plusNanos(i * 1000L)) }
      }
      val budget = 100000L
      def seek(after: Option[Long], rows: Int) = PostgresBackend.tx(c =>
        PostgresManifestHistory.seek(c, db.schema, db.table, held.namespace, after, rows, budget))
      val left = seek(None, 1)
      val right = seek(Some(left.rows.last.ordinal), 3)
      assert(left.more)
      assert(!right.more)
      assert((left.rows ++ right.rows).map(_.adoption)==expected,"seek changed the observed adoptions")
      assert((left.rows ++ right.rows).map(_.document)==manifestAndSource.map(_._1.json.noSpaces),"seek changed the stored documents")
    }
  }

  test("native byte admission returns the prefix and refuses an indivisible first row") {
    ledger { (db, held) =>
      val adopted = db.tx { c =>
        Vector(held.on(c).adopt(first, ManifestSource.Reported, start),
          held.on(c).adopt(second, ManifestSource.Declared, start.plusSeconds(1)))
      }
      // Room for the first document, its id, source, namespace and fixed fields, but not a second document.
      val firstBytes = first.json.noSpaces.getBytes(UTF_8).length
      val budget = firstBytes + 160L
      def seek(after: Option[Long], bytes: Long) = db.tx(c =>
        PostgresManifestHistory.seek(c, db.schema, db.table, held.namespace, after, 3, bytes))
      val firstPage = seek(None, budget)
      assert(firstPage.rows.map(_.adoption)==adopted.take(1),"the byte budget did not admit exactly the first adoption")
      assert(firstPage.more)
      assert(seek(Some(firstPage.rows.head.ordinal),100000L).rows.map(_.adoption)==adopted.drop(1),"the byte cut did not resume after the admitted prefix")
      assertEquals(intercept[RetrievalError](seek(None, firstBytes.toLong)).code, "read-budget")
    }
  }
}
