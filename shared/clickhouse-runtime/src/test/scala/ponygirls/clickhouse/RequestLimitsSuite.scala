package ponygirls.clickhouse

import cats.effect.IO

/** What the server takes of one request ([[RequestLimits]]), against the owned server: a statement at a limit is sent
  * and answered, and one beyond it is refused before anything is sent, as its caller's error and not as a failed
  * read. */
final class RequestLimitsSuite extends ServerSuite {
  import Engines.row

  /** An adapter's statement over eight declared tables of one kind, seven of 128 prefixes and one of `last`: the sum of
    * their rows. Each prefix of a table is a field of the request. */
  private def counting(last: Int): SnapshotQuery = SnapshotQuery((0 until 8).map(index => s"(SELECT count() FROM t$index)").mkString("SELECT ", " + ", " AS rows"),
    (0 until 8).toList.map(index => SnapshotTable.under(s"t$index", "item", (0 until (if (index == 7) last else SnapshotTable.MaxPrefixes)).toList.map(prefix => f"p$prefix%03d/"))), Nil)

  store.test("a request of 1 000 fields is sent and answered, alone and with a unit's own rows beside it; one field more is refused before anything is sent, as the caller's error that names the limit, and the unit goes on") { db =>
    val wire = new RecordingWire(db.wire())
    /** The statement whose request has 1 000 fields, found from the request of the same statement with two prefixes in
      * its last table: what the server answers, the fields that went out, the refusal of one prefix more, what went
      * out for it, and the same read again. */
    def atTheLimit(unit: ReadView): (Vector[Long], Int, String, Int, Vector[Long]) = {
      unit.select(counting(2))(_.whole("rows"))
      val last = 2 + 1000 - wire.requests.last.query.size
      val answered = unit.select(counting(last))(_.whole("rows"))
      val (fields, sent) = (wire.requests.last.query.size, wire.requests.size)
      val refused = intercept[IllegalArgumentException](unit.select(counting(last + 1))(_.whole("rows"))).getMessage
      (answered, fields, refused, wire.requests.size - sent, unit.select(counting(last))(_.whole("rows")))
    }
    run(Engines.over(db, Engines.Units, wire, Pace.system).use { engine =>
      for {
        // Three rows under the 128 prefixes, two of them under the first prefixes that the last table has too.
        _ <- engine.write(unit => List("p000/a", "p001/a", "p127/a", "q/a").foreach(key => unit.put(row("item", key, "x"))))
        read <- engine.read(atTheLimit)
        // With a row of the unit's own the statement travels in the request line, with two fields for each table's rows.
        own <- engine.write { unit =>
          unit.put(row("item", "p001/own", "own"))
          val seen = atTheLimit(unit)
          unit.put(row("item", "after", "written after the refusal"))
          (seen, wire.requests.last.query.count((name, _) => name == "query" || name.startsWith("snapshot_own_")))
        }
        after <- engine.read(_.get("item", "after").map(_.body))
      } yield {
        val refusal = "requirement failed: a request of 1001 fields: the server takes 1000 (http_max_fields)"
        assertEquals(read, (Vector(23L), 1000, refusal, 0, Vector(23L)))
        assertEquals(own, ((Vector(31L), 1000, refusal, 0, Vector(31L)), 17))
        assertEquals(after, Some("written after the refusal"))
      }
    })
  }
}
