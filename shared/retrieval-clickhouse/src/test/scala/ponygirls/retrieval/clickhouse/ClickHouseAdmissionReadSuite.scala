package ponygirls.retrieval.clickhouse

import ponygirls.clickhouse.{ClickHouseEngine, Engines, HeldReadEngine, ServerSuite, Wire, WireAnswer, WireRequest}
import ponygirls.retrieval.*

final class ClickHouseAdmissionReadSuite extends ServerSuite {
  store.test("admission cursors follow whole encoded keys, including account prefixes before the edge separator") { db =>
    val index = new ClickHouseRetrieval("admission-order", None, 1, None)
    val accounts = Vector("猫", "ab", "ab>", "z") // 54yr, YWI, YWI-, eg
    val edges = Vector(AdmissionEdge("猫", "z"), AdmissionEdge("ab>", "z"),
      AdmissionEdge("ab", "猫"), AdmissionEdge("ab", "z"), AdmissionEdge("z", "z"))
    run(Engines.engine(db, Engines.Units).use { engine =>
      val store = index.units(engine)
      store.unit { u =>
        accounts.reverse.foreach(u.setAdmissionEnabled(_, true))
        edges.reverse.foreach(e => u.setAdmissionMembership(e.account, e.group, true))
      } *> store.read { u =>
        assertEquals(u.admissionAccounts(None, 4), AdmissionPage(accounts, None))
        assertEquals(u.admissionAccounts(Some("ab"), 1), AdmissionPage(Vector("ab>"), Some("ab>")))
        assertEquals(u.admissionMemberships(None, 5), AdmissionPage(edges, None))
        assertEquals(u.admissionMemberships(Some(edges(1)), 1), AdmissionPage(Vector(edges(2)), Some(edges(2))))
        assertEquals(u.admissionMemberships(Some(edges(2)), 1), AdmissionPage(Vector(edges(3)), Some(edges(3))))
      }
    })
  }

  store.test("the engine's answer budget cuts pages of maximum-width account and edge keys short") { db =>
    val index = new ClickHouseRetrieval("admission-bound", None, 1, None)
    val budget = 128L * 1024
    val config = Engines.config(db, Engines.Units).copy(maxAnswerBytes = budget)
    val width = RetrievalChecks.MaxSourceIdBytes
    val accounts = (0 until 8).map(i => s"$i" + "\u0000" * (width - 1)).toVector
    val group = "é" * (width / 2)
    val edges = accounts.map(AdmissionEdge(_, group))
    run(ClickHouseEngine.resource(config).evalTap(_.createTables(Nil)).use { engine =>
      val store = index.units(engine)
      store.unit { u =>
        accounts.foreach(u.setAdmissionEnabled(_, true))
        edges.foreach(e => u.setAdmissionMembership(e.account, e.group, true))
      } *> store.read { u =>
        def check[A](expected: Vector[A])(read: (Option[A], Int) => AdmissionPage[A]): Unit = {
          var after = Option.empty[A]
          var left = expected
          while (left.nonEmpty) {
            val page = read(after, AdmissionPage.MaxLimit)
            assert(page.rows.nonEmpty && page.rows.size < expected.size)
            assertEquals(page.rows, left.take(page.rows.size))
            left = left.drop(page.rows.size)
            assertEquals(page.next, Option.when(left.nonEmpty)(page.rows.last))
            after = page.next
          }
        }
        check(accounts)(u.admissionAccounts)
        check(edges)(u.admissionMemberships)
      }
    })
  }

  for (quoteIntegers <- List("0", "1")) store.test(s"a compact edge fits the exact answer boundary with integer quoting $quoteIntegers") { db =>
    val index = new ClickHouseRetrieval("admission-boundary", None, 1, None)
    val edge = AdmissionEdge("a" * RetrievalChecks.MaxSourceIdBytes, "g" * 4078)
    // The base64url columns take 10,923 + 5,438 bytes and the JSON with a one-digit count takes 22 more.
    val config = Engines.config(db, Engines.Units).copy(maxAnswerBytes = 16383L)
    val inner = db.wire()
    val wire = new Wire {
      def send(request: WireRequest): WireAnswer =
        inner.send(request.copy(query = request.query :+ ("output_format_json_quote_64bit_integers" -> quoteIntegers)))
    }
    run(HeldReadEngine.over(wire, config).evalTap(_.createTables(Nil)).use { engine =>
      val store = index.units(engine)
      store.unit(_.setAdmissionMembership(edge.account, edge.group, true)) *> store.read { u =>
        assertEquals(u.admissionMemberships(None, 1), AdmissionPage(Vector(edge), None))
      }
    })
  }

  store.test("a compact page can continue before a lookahead fact that does not fit the engine answer") { db =>
    val index = new ClickHouseRetrieval("admission-compact", None, 1, None)
    val config = Engines.config(db, Engines.Units).copy(maxAnswerBytes = 16L * 1024)
    val width = RetrievalChecks.MaxSourceIdBytes
    val first = AdmissionEdge("abc", "g")
    val last = AdmissionEdge("z" * width, "g" * width)
    run(ClickHouseEngine.resource(config).evalTap(_.createTables(Nil)).use { engine =>
      val store = index.units(engine)
      store.unit { u =>
        u.setAdmissionEnabled(last.account, true)
        u.setAdmissionMembership(first.account, first.group, true)
        u.setAdmissionMembership(last.account, last.group, true)
      } *> store.read { u =>
        assertEquals(u.admissionAccounts(None, 2), AdmissionPage(Vector(last.account), None))
        assertEquals(u.admissionMemberships(None, 2), AdmissionPage(Vector(first), Some(first)))
        assertEquals(intercept[RetrievalError](u.admissionMemberships(Some(first), 1)), RetrievalError.unavailable(UnavailableReason.CapacityExceeded))
        assertEquals(u.admissionMemberships(Some(last), 1), AdmissionPage[AdmissionEdge](Vector.empty, None))
      }
    })
  }
}
