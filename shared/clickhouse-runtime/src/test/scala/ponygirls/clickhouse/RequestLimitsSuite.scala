package ponygirls.clickhouse

import cats.effect.IO
import scala.concurrent.duration.*

/** What the server takes of one request ([[RequestLimits]]), against the owned server: a statement at a limit is sent
  * and answered, and one beyond it is refused before anything is sent, as its caller's error and not as a failed
  * read. */
final class RequestLimitsSuite extends ServerSuite {
  import Engines.row

  private def encoded(text: String): Int = java.net.URLEncoder.encode(text, java.nio.charset.StandardCharsets.UTF_8).length
  /** The target of a request as it travels, measured here and not by the engine: `/?`, each field as `name=value` in
    * its encoded form, and a `&` between two. */
  private def line(request: WireRequest): Int = 2 + request.query.map((name, value) => encoded(name) + 1 + encoded(value)).sum + request.query.size - 1
  /** A request that went out, with one of its fields changed. */
  private def changed(request: WireRequest, field: String)(change: String => String): WireRequest =
    request.copy(query = request.query.map((name, value) => if (name == field) name -> change(value) else name -> value))
  /** What the server itself answers to a request that the engine does not send: sent past the client, under a query
    * id of its own. Its status and its exception code. */
  private def server(db: TestDatabase, request: WireRequest): (Int, Option[String]) = {
    val answer = db.wire().send(changed(request, "query_id")(_ => ServerSuite.queryIds()))
    answer.status -> answer.exceptionCode
  }
  private def refusal(call: => Any): String = intercept[IllegalArgumentException](call).getMessage

  /** An adapter's statement over eight declared tables of one kind, seven of 128 prefixes and one of `last`: the sum of
    * their rows. Each prefix of a table is a field of the request. */
  private def counting(last: Int): SnapshotQuery = SnapshotQuery((0 until 8).map(index => s"(SELECT count() FROM t$index)").mkString("SELECT ", " + ", " AS rows"),
    (0 until 8).toList.map(index => SnapshotTable.under(s"t$index", "item", (0 until (if (index == 7) last else SnapshotTable.MaxPrefixes)).toList.map(prefix => f"p$prefix%03d/"))), Nil)

  store.test("a request of 1 000 fields is sent and answered, alone and with a unit's own rows beside it; one field more is refused before anything is sent, as the caller's error that names the limit, and the unit goes on; the server refuses that field too") { db =>
    val wire = new RecordingWire(db.wire())
    val asked = new java.util.concurrent.CopyOnWriteArrayList[WireRequest]
    /** The statement whose request has 1 000 fields, found from the request of the same statement with two prefixes in
      * its last table: what the server answers, the fields that went out, the refusal of one prefix more, what went
      * out for it, and the same read again. */
    def atTheLimit(unit: ReadView): (Vector[Long], Int, String, Int, Vector[Long]) = {
      unit.select(counting(2))(_.whole("rows"))
      val last = 2 + 1000 - wire.requests.last.query.size
      val answered = unit.select(counting(last))(_.whole("rows"))
      asked.add(wire.requests.last)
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
        // The limit is the server's: each of the two requests that it answered, with one parameter more, it refuses.
        import scala.jdk.CollectionConverters.*
        assertEquals(asked.asScala.toList.map(request => server(db, request.copy(query = request.query :+ ("param_more" -> "1")))), List((500, Some("1000")), (500, Some("1000"))))
      }
    })
  }

  store.test("a key, a prefix and a bound that travel in 131 072 bytes are asked and answered, by a key read, a range read, several reads in one statement and an adapter's statement; one byte more is refused before anything is sent and the unit goes on; the server refuses that byte too; and no row is written under a key that cannot be asked") { db =>
    val wire = new RecordingWire(db.wire())
    // In a request's line a letter is one byte, a euro sign nine (three bytes of UTF-8, each as %XX) and a line break
    // four (escaped as a parameter, and the backslash of that as %5C).
    val (most, beyond) = ("k" * 131072, "k" * 131073)
    val (euros, breaks) = ("\u20ac" * 14563, "\n" * 32768)
    val value = "requirement failed: the field %s of a request travels in %d bytes: the server takes 131072 (http_max_field_value_size)"
    def under(prefix: String, wanted: String): SnapshotQuery = SnapshotQuery("SELECT body FROM items WHERE key = {wanted:String}", List(SnapshotTable("items", "item", prefix)), List("wanted" -> Parameter.Text(wanted)))
    run(Engines.over(db, Engines.Units, wire, Pace.system).use { engine =>
      for {
        // A row with a body of four mebibytes: a block's rows are the body of its request, and no limit of a request's
        // line is on them. Its key is the next after the longest. A key of 131 073 bytes is refused where it is written.
        unwritten <- engine.write { unit =>
          List(most -> "at the limit", euros -> "euros", breaks -> "breaks").foreach((key, body) => unit.put(row("item", key, body)))
          unit.put(row("item", "kl", "b" * (4 << 20)))
          refusal(unit.put(row("item", beyond, "x")))
        }
        read <- engine.read { unit =>
          val answered = (unit.get("item", most).map(_.body), unit.get("item", euros).map(_.body), unit.get("item", breaks).map(_.body),
            unit.range(KeyRange("item", most, None, 10, reverse = false)).map(_.body.length), unit.range(KeyRange("item", "k", Some(most), 10, reverse = false)).map(_.key),
            unit.getAll(Vector("item" -> most, "item" -> "none"), Vector(KeyRange("item", "", Some(most), 1, reverse = true))).rows.map(_.map(_.body)),
            unit.select(under(most, most))(_.text("body")))
          val asked = wire.requests.find(_.query.contains("param_key" -> most)).get
          val sent = wire.requests.size
          val refused = List(
            refusal(unit.get("item", beyond)), refusal(unit.get(beyond, "a")), refusal(unit.get("item", euros + "\u20ac")), refusal(unit.get("item", breaks + "\n")),
            refusal(unit.range(KeyRange("item", beyond, None, 10, reverse = false))), refusal(unit.range(KeyRange("item", "k", Some(beyond), 10, reverse = false))),
            refusal(unit.getAll(Vector("item" -> "none", "item" -> beyond), Vector.empty)), refusal(unit.getAll(Vector.empty, Vector(KeyRange("item", "", Some(beyond), 1, reverse = true)))),
            refusal(unit.select(under(beyond, "a"))(_.text("body"))), refusal(unit.select(under("", beyond))(_.text("body"))))
          // Nothing went out for the ten, and the unit goes on: it reads the row after the longest key.
          (answered, refused, wire.requests.size - sent, unit.range(KeyRange("item", "k", Some(most), 10, reverse = false)).map(_.body.length), asked)
        }
      } yield {
        val (answered, refused, sent, after, asked) = read
        assertEquals(answered, (Some("at the limit"), Some("euros"), Some("breaks"), Vector(12), Vector("kl"), Vector(Some("at the limit"), None), Vector("at the limit")))
        assertEquals(refused, List(value.format("param_key", 131073), value.format("param_kind", 131073), value.format("param_key", 131076), value.format("param_key", 131076),
          value.format("param_prefix", 131073), value.format("param_beyond", 131073), value.format("param_v1", 131073), value.format("param_rb0", 131073),
          value.format("param_snapshot_prefix_0", 131073), value.format("param_wanted", 131073)))
        assertEquals((sent, after), (0, Vector(4 << 20)))
        assertEquals(unwritten, "requirement failed: a key that travels in 131073 bytes, which no read could name: the server takes 131072 of a field (http_max_field_value_size)")
        // The limit is the server's: the key read that it answered, with one byte more in its key, it refuses.
        assertEquals((encoded(most), server(db, asked) match { case (status, _) => status }, server(db, changed(asked, "param_key")(_ + "k"))), (131072, 200, (500, Some("1000"))))
      }
    })
  }

  store.test("a request whose line is 1 048 576 bytes is sent and answered, and one byte more is refused before anything is sent: several reads in one statement whose keys travel in more than a megabyte together; the server refuses that byte too") { db =>
    val wire = new RecordingWire(db.wire())
    // Seven keys of 131 072 bytes and an eighth as long as the line has room for.
    val seven = ('a' to 'g').map(letter => "item" -> letter.toString * 131072).toVector
    def reads(last: String): Vector[(String, String)] = seven :+ ("item" -> last)
    run(Engines.over(db, Engines.Units, wire, Pace.system).use { engine =>
      for {
        // The line of the same call with an eighth key of one byte says how long the eighth key may be.
        room <- engine.read { unit => unit.getAll(reads("h"), Vector.empty); 1048576 - line(wire.requests.last) }
        last = "h" * (1 + room)
        _ <- engine.write { unit => unit.put(row("item", seven.head._2, "first")); unit.put(row("item", last, "last")) }
        read <- engine.read { unit =>
          val found = unit.getAll(reads(last), Vector.empty).rows.map(_.map(_.body))
          val (asked, sent) = (wire.requests.last, wire.requests.size)
          val refused = refusal(unit.getAll(reads(last + "h"), Vector.empty))
          (found, asked, refused, wire.requests.size - sent, unit.getAll(reads(last), Vector.empty).rows.count(_.nonEmpty))
        }
      } yield {
        val (found, asked, refused, sent, again) = read
        assertEquals((found, line(asked)), (Vector(Some("first"), None, None, None, None, None, None, Some("last")), 1048576))
        assertEquals((refused, sent, again), ("requirement failed: a request line of 1048577 bytes: the server takes 1048576 (http_max_uri_size)", 0, 2))
        assertEquals(server(db, changed(asked, "param_v7")(_ + "h")), (400, None))
      }
    })
  }

  store.test("a statement of 262 144 bytes is sent and answered, and one byte more is refused before anything is sent; beside a unit's own rows the statement is a field of the request's line, of 131 072 bytes as it travels; the server refuses each byte more") { db =>
    val wire = new RecordingWire(db.wire())
    // An adapter's statement padded by a literal: `letters` bytes of ASCII and `accented` characters of two bytes each.
    def padded(letters: Int, accented: Int): SnapshotQuery = SnapshotQuery(s"SELECT count() AS rows, length('${"x" * letters}${"\u00e9" * accented}') AS padding FROM items", List(SnapshotTable("items", "item", "")), Nil)
    def ask(unit: ReadView, query: SnapshotQuery): Vector[(Long, Long)] = unit.select(query)(found => found.whole("rows") -> found.whole("padding"))
    run(Engines.over(db, Engines.Units, wire, Pace.system).use { engine =>
      for {
        _ <- engine.write(unit => List("a", "b").foreach(key => unit.put(row("item", key, "x"))))
        alone <- engine.read { unit =>
          // Alone, the statement is the body of its request.
          ask(unit, padded(0, 0))
          val room = 262144 - wire.requests.last.body.length
          val answered = ask(unit, padded(room % 2, room / 2))
          val (asked, sent) = (wire.requests.last, wire.requests.size)
          val refused = refusal(ask(unit, padded(room % 2 + 1, room / 2)))
          (answered, room, asked, refused, wire.requests.size - sent, ask(unit, padded(1, 1)))
        }
        beside <- engine.write { unit =>
          // With a row of the unit's own under the declared table, the statement is the field `query` of the line.
          unit.put(row("item", "c", "own"))
          ask(unit, padded(0, 0))
          val room = 131072 - encoded(wire.requests.last.query.toMap.apply("query"))
          val answered = ask(unit, padded(room, 0))
          val (asked, sent) = (wire.requests.last, wire.requests.size)
          val refused = refusal(ask(unit, padded(room + 1, 0)))
          (answered, room, asked, refused, wire.requests.size - sent, ask(unit, padded(1, 1)))
        }
      } yield {
        val (answered, room, asked, refused, sent, again) = alone
        assertEquals((answered, asked.body.length, asked.contentType), (Vector(2L -> room.toLong), 262144, None))
        assertEquals((refused, sent, again), ("requirement failed: a statement of 262145 bytes: the server takes 262144 (max_query_size)", 0, Vector(2L -> 3L)))
        assertEquals(server(db, asked.copy(body = asked.body :+ ' '.toByte)), (400, Some("62")))
        val (own, ownRoom, ownAsked, ownRefused, ownSent, ownAgain) = beside
        assertEquals((own, encoded(ownAsked.query.toMap.apply("query")), ownAsked.contentType.nonEmpty), (Vector(3L -> ownRoom.toLong), 131072, true))
        assertEquals((ownRefused, ownSent, ownAgain), ("requirement failed: the field query of a request travels in 131073 bytes: the server takes 131072 (http_max_field_value_size)", 0, Vector(3L -> 3L)))
        assertEquals(server(db, changed(ownAsked, "query")(_ + " ")), (500, Some("1000")))
      }
    })
  }

  store.test("a field's name of 4 096 bytes is sent and answered, and one byte more is refused before anything is sent; the server refuses that byte too") { db =>
    val wire = new RecordingWire(db.wire())
    val client = new ClickHouseClient(wire, db.name, ServerSuite.Statements, ServerSuite.queryIds)
    // A parameter that the statement does not name: its field is `param_` and the name.
    def named(length: Int): Statement = Statement("SELECT 1 AS one FORMAT JSONEachRow", List("n" * length -> Parameter.Whole(1)), Nil, Payload.Alone)
    assertEquals(client.rows(named(4090))(_.whole("one")), Answer.Done(Vector(1L)))
    assertEquals(refusal(client.rows(named(4091))(_.whole("one"))), "requirement failed: a field's name of 4097 bytes in a request: the server takes 4096 (http_max_field_name_size)")
    assertEquals(wire.requests.map(_.query.map(_._1.length).max), List(4096))
    assertEquals(server(db, wire.requests.head.copy(query = wire.requests.head.query.map((name, value) => if (name.length == 4096) (name + "n") -> value else name -> value))), (500, Some("1000")))
  }

  store.test("the rows beside a statement are bounded together by the server: at the value a statement carries, rows of as many bytes are answered and one byte more is refused by the server; a client with that bound refuses the byte before anything is sent") { db =>
    // The server's default is a gibibyte of rows, the engine's bound, which no case sends. The server's setting travels
    // here with the statement, and the same number is the client's bound: two tables of 72 and 40 bytes of rows.
    def lines(count: Int): Array[Byte] = (1 to count).map(index => s"""{"x":$index}\n""").mkString.getBytes(java.nio.charset.StandardCharsets.UTF_8)
    def counted(taken: Int, rows: Int): Statement = Statement("SELECT (SELECT count() FROM one) + (SELECT count() FROM two) AS rows FORMAT JSONEachRow", Nil,
      List("http_max_multipart_form_data_size" -> taken.toString), Payload.Tables(List(ExternalTable("one", "x UInt8", lines(9)), ExternalTable("two", "x UInt8", lines(rows)))))
    val wire = new RecordingWire(db.wire())
    val bounded = new ClickHouseClient(wire, db.name, ServerSuite.Statements, ServerSuite.queryIds, RequestLimits.server.copy(besideBytes = 112))
    assertEquals((lines(9).length, lines(5).length, RequestLimits.server.besideBytes), (72, 40, 1073741824L))
    assertEquals(bounded.rows(counted(112, 5))(_.whole("rows")), Answer.Done(Vector(14L)))
    assertEquals(refusal(bounded.rows(counted(112, 6))(_.whole("rows"))), "requirement failed: rows of 120 bytes beside a statement: the server takes 112 (http_max_multipart_form_data_size)")
    assertEquals(wire.requests.size, 1)
    // The measure is the server's: the same rows under a value one byte below them it refuses.
    assertEquals(db.direct.rows(counted(111, 5))(_.whole("rows")), Answer.Failed(500, Some(290)))
  }

  // A row's JSON form. The server's limit for a JSON object is 512 MiB, which no case sends: the engine's bound for a
  // row is given short through its configuration (production's is asserted by UnitMachineSuite), and the engine sends
  // the server's limit with a unit's rows at that bound and its room, so the server refuses here what it refuses there.
  // A unit lasts two seconds: what an engine without the bound would wait before it told its caller of a block in doubt.
  private val Short: UnitLimits = Engines.Units.copy(rowJson = 4096, duration = 2.seconds)
  private def utf8(text: String): Int = text.getBytes(java.nio.charset.StandardCharsets.UTF_8).length
  /** The lines of rows in a request's body that hold `mark`, each measured as the bound measures a row: its bytes, the digits of its slot apart. */
  private def measured(request: WireRequest, mark: String): List[Int] = new String(request.body, java.nio.charset.StandardCharsets.UTF_8).linesIterator.filter(line => line.startsWith("{") && line.contains(mark)).toList
    .map(line => utf8(line) - io.circe.parser.parse(line).toOption.flatMap(_.hcursor.get[Long]("seq").toOption).get.toString.length)
  /** A writing unit, or the reason no writing unit ran within ten seconds: a writer that sends a block again and again runs none. */
  private def within[A](unit: IO[A]): IO[Either[String, Unit]] = Engines.code(unit).timeoutTo(10.seconds, IO.pure(Left("no writing unit ran")))

  store.test("a row whose JSON line is at the bound of a row commits and is read back; one byte more is refused unit-too-large before any block is sent, and so is a row of twice the bound, which the server refuses at every attempt; the next writing unit commits") { db =>
    val wire = new RecordingWire(db.wire())
    // A character of the body that JSON writes in six bytes, and the bytes of the body are a sixth of what travels.
    def body(travelling: Int): String = "\u0001" * (travelling / 6) + "x" * (travelling % 6)
    run(Engines.over(db, Short, wire, Pace.system).use { engine =>
      for {
        // The line of a row whose body travels in six bytes says how many the bound has room for.
        _ <- engine.write(_.put(row("item", "probe", body(6))))
        room = 4096 - measured(wire.commits.last, "probe").head + 6
        atTheBound <- within(engine.write(_.put(row("item", "bound", body(room)))))
        line = measured(wire.commits.last, "bound")
        blocks = wire.commits.size
        above <- within(engine.write(_.put(row("item", "above", body(room + 1)))))
        twice <- within(engine.write { unit => unit.put(row("item", "small", "x")); unit.put(row("item", "twice", body(8192))) })
        sent = wire.commits.size - blocks
        next <- within(engine.write(_.put(row("item", "after", "x"))))
        read <- engine.read(unit => (unit.get("item", "bound").map(_.body == body(room)), List("above", "small", "twice").flatMap(unit.get("item", _)), unit.get("item", "after").map(_.body)))
      } yield {
        assertEquals((atTheBound, line, room > 3000 && utf8(body(room)) < room / 5), (Right(()), List(4096), true))
        assertEquals((above, twice, sent, next), (Left("unit-too-large"), Left("unit-too-large"), 0, Right(())), "a block with a row beyond the bound was sent, or no writing unit followed it")
        assertEquals(read, (Some(true), Nil, Some("x")))
      }
    })
  }

  store.test("a unit's own row at the bound of a row travels beside a range read and beside an adapter's statement, which are answered; one byte more and the read fails unit-too-large with nothing sent, and the unit with it; the next writing unit commits") { db =>
    val wire = new RecordingWire(db.wire())
    def body(travelling: Int): String = "\"" * (travelling / 2) + "x" * (travelling % 2)
    val listed = SnapshotQuery("SELECT key, length(body) AS bytes FROM items ORDER BY key", List(SnapshotTable("items", "item", "")), Nil)
    def ranged(unit: ReadView): Vector[(String, Long)] = unit.range(KeyRange("item", "", None, 10, reverse = false)).map(found => found.key -> found.body.length.toLong)
    def selected(unit: ReadView): Vector[(String, Long)] = unit.select(listed)(found => found.text("key") -> found.whole("bytes"))
    /** A unit that puts a row whose line beside a read is one byte beyond the bound and reads by `read`: what the read threw, what went out for it, and what became of the unit, whose work goes on to write. */
    def beyond(engine: ClickHouseEngine, room: Int, read: ReadView => Any): IO[(Option[String], Int, Either[String, Unit])] = {
      var seen = (Option.empty[String], -1)
      within(engine.write { unit =>
        unit.put(row("item", "own", body(room + 1)))
        val sent = wire.requests.size
        val thrown = try { read(unit); None } catch { case scala.util.control.NonFatal(error) => Engines.storeCode(error) }
        seen = (thrown, wire.requests.size - sent)
        unit.put(row("item", "own", "small again"))
      }).map(ended => (seen._1, seen._2, ended))
    }
    run(Engines.over(db, Short, wire, Pace.system).use { engine =>
      for {
        _ <- engine.write(_.put(row("item", "committed", "x")))
        // The unit's own row beside a range read, with a body that travels in two bytes, says how many the bound has room for.
        answered <- engine.write { unit =>
          unit.put(row("item", "own", body(2)))
          ranged(unit)
          val room = 4096 - measured(wire.requests.last, "own").head + 2
          unit.put(row("item", "own", body(room)))
          val (range, lineBesideRange, statement) = (ranged(unit), measured(wire.requests.last, "own"), selected(unit))
          val lineBesideStatement = measured(wire.requests.last, "own")
          // The row's line in the block is longer than beside a read: the unit commits with a smaller row.
          unit.put(row("item", "own", "small"))
          (room, range, statement, lineBesideRange ++ lineBesideStatement)
        }
        (room, range, statement, lines) = answered
        blocks = wire.commits.size
        byRange <- beyond(engine, room, ranged)
        byStatement <- beyond(engine, room, selected)
        sent = wire.commits.size - blocks
        next <- within(engine.write(_.put(row("item", "after", "x"))))
        read <- engine.read(ranged)
      } yield {
        val own = "own" -> (room / 2 + room % 2).toLong
        assertEquals((range, statement, lines), (Vector("committed" -> 1L, own), Vector("committed" -> 1L, own), List(4096, 4096)))
        assertEquals((byRange, byStatement, sent, next), ((Some("unit-too-large"), 0, Left("unit-too-large")), (Some("unit-too-large"), 0, Left("unit-too-large")), 0, Right(())))
        assertEquals(read, Vector("after" -> 1L, "committed" -> 1L, "own" -> 5L))
      }
    })
  }

  store.test("a key at the bound of what a read can name is written, read by a key read and in several reads, and passed as the bound of a range, so that a caller that pages a kind by its last key steps past it; a key or a kind one byte longer is refused where it is written, with nothing sent") { db =>
    val wire = new RecordingWire(db.wire())
    val (most, beyond) = ("k" * 131072, "k" * 131073)
    /** Every key of the kind by its length, a page of one row at a time, each page beyond the last key of the one before. */
    def paged(unit: ReadView): Vector[Int] =
      Iterator.unfold(Option.empty[String])(last => unit.range(KeyRange("item", "", last, 1, reverse = false)).headOption.map(found => found.key.length -> Some(found.key))).toVector
    def written(write: => Unit): Option[String] = try { write; None } catch { case refused: IllegalArgumentException => Some(refused.getMessage) }
    run(Engines.over(db, Engines.Units, wire, Pace.system).use { engine =>
      for {
        unwritten <- engine.write { unit =>
          List("a", most, "z").foreach(key => unit.put(row("item", key, "x")))
          val sent = wire.requests.size
          (List(written(unit.put(row("item", beyond, "x"))), written(unit.delete("item", beyond)), written(unit.put(row(beyond, "a", "x"))), written(unit.delete(beyond, "a")),
            written(unit.attempt(unit.put(row("item", beyond, "inside a scope"))))), wire.requests.size - sent)
        }
        // A row under a key that no read can name would end the paging at the page beyond it.
        read <- engine.read(unit => (paged(unit), unit.get("item", most).map(_.key.length),
          unit.getAll(Vector("item" -> most, "item" -> "none"), Vector(KeyRange("item", "", Some(most), 10, reverse = false))).ranges.map(_.map(_.key))))
      } yield {
        def refused(what: String): Option[String] = Some(s"requirement failed: a $what that travels in 131073 bytes, which no read could name: the server takes 131072 of a field (http_max_field_value_size)")
        assertEquals(read, (Vector(1, 131072, 1), Some(131072), Vector(Vector("z"))))
        assertEquals(unwritten, (List(refused("key"), refused("key"), refused("kind"), refused("kind"), refused("key")), 0))
      }
    })
  }
}
