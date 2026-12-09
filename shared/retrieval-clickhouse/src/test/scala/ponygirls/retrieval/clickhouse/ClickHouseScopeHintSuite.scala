package ponygirls.retrieval.clickhouse

import cats.effect.IO
import cats.syntax.all.*
import java.net.URLEncoder
import java.nio.charset.StandardCharsets.UTF_8
import java.time.Instant
import ponygirls.auth.IndexingPolicy
import ponygirls.clickhouse.{RecordingWire, ServerSuite, WireRequest}
import ponygirls.retrieval.*
import ponygirls.retrieval.contract.ControlledFixtures

/** What only this store has of a query's id prefixes (`RetrievalQuery.under`): what its statement declares and how many
  * fields its request has, where the prefixes stop fitting and the statement is that of the query without them, and
  * which sources a query leaves out whose prefixes do not hold its scope. The port's sentences are held by
  * `RetrievalContractTest`, on three stores. Each case has a database of its own and reads what the engine sent on its
  * wire. */
final class ClickHouseScopeHintSuite extends ServerSuite with SentStatements {
  import ControlledFixtures.{profile, provenance, vector}
  private val policy = IndexingPolicy(defaultEnabled = true, allowOptIn = true, allowOptOut = true)
  private val modes = List(RetrievalMode.Lexical, RetrievalMode.Semantic, RetrievalMode.Hybrid)
  private def message(id: String, audience: String): SourceProjection =
    SourceProjection(id, "version-1", List(InputChunk("first", s"alpha of $id", provenance)), Vector.empty, Set(audience), eligible = true, archived = false, None, owners = Set("owner"))
  private def member(mode: RetrievalMode, labels: String*): RetrievalQuery =
    RetrievalQuery(Principals.of(labels.toSet), "alpha", mode, Vector.empty, includeArchived = false, 0, 100, EpochSeconds(BigDecimal("4102444800")))
  private def publishAll(unit: RetrievalUnit): Unit =
    Iterator.continually(unit.claim(60, Instant.now())).takeWhile(_.nonEmpty).flatten.foreach { claim => unit.accept(claim, 0, List(vector)); unit.publish(claim) }
  /** The page of a query asked in a unit that only reads, and the request of its one statement beside the unit's opening read and the
    * engine's read of the floor after it. */
  private def asked(store: RetrievalStore, wire: RecordingWire, query: RetrievalQuery): IO[(RetrievalPage, WireRequest)] =
    for {
      before <- IO(wire.requests.size)
      page <- store.read(_.search(query, Option.when(query.mode != RetrievalMode.Lexical)(vector)))
      sent <- IO(wire.requests.drop(before))
    } yield {
      assertEquals((sent.map(named).take(2), sent.map(named).drop(3)), (List("opening read", key(Names.Rule)), List(Floor)), query.mode)
      (page, sent(2))
    }
  /** For each kind a statement declares tables of, the number of beginnings of keys of each table. */
  private def declared(request: WireRequest): Map[String, List[Int]] = {
    val parameters = request.query.toMap
    val tables = request.query.collect { case (name, kind) if name.startsWith("param_snapshot_kind_") => name.stripPrefix("param_snapshot_kind_") -> kind }
    tables.groupMap(_._2) { (table, _) => parameters.keysIterator.count(name => name == s"param_snapshot_prefix_$table" || name.startsWith(s"param_snapshot_prefix_${table}_")) }
  }
  /** A request without what every unit's statement has of its own: the query id it travels under, its snapshot's deadline,
    * and the message that the engine gives its check of that deadline for this sending. */
  private def statementOf(request: WireRequest): (List[(String, String)], String) =
    (request.query.filterNot((name, _) => name == "query_id" || name == "param_snapshot_deadline" || name == "param_snapshot_expired"), new String(request.body, UTF_8))
  private val preferences = TestPreferences.Kind -> List(1)

  store.test("a query that gives id prefixes is one statement whatever their number, with a field for each prefix and for each table of 128 of them: by words it declares the sources' rows under them, by vectors the publications as well; where they do not fit its statement it sends the statement of the query without them; in a unit that wrote rows of those kinds the largest such statement is answered") { db =>
    val index = new ClickHouseRetrieval("scoped", Some(profile), CandidatePolicy.candidatesPerLeg, Some(TestPreferences.rows(policy)))
    val sources = for (room <- List(1, 2, 3); n <- 1 to 3) yield message(s"room$room:$n", s"r:$room")
    /** Prefixes that hold the scope of a member of rooms one and two, `count` of them: nine bytes each beside the two rooms'. */
    def hint(count: Int): IdPrefixes = IdPrefixes.of(Set("room1:", "room2:") ++ (1 to count - 2).map(other => f"other$other%03d:"))
    def tables(count: Int): List[Int] = List.fill(count / 128)(128) ++ List(count % 128).filter(_ > 0)
    run(recorded(db, index).use { (store, wire) =>
      for {
        _ <- store.unit(_.putAll(sources))
        _ <- store.unit(publishAll)
        _ <- modes.traverse_ { mode =>
          val (plain, kinds) = (member(mode, "r:1", "r:2"), if (mode == RetrievalMode.Lexical) 1 else 2)
          for {
            (whole, unhinted) <- asked(store, wire, plain)
            _ = assertEquals(whole.hits.map(_.id).toSet, sources.map(_.id).filterNot(_.startsWith("room3")).toSet, mode)
            _ = assertEquals(declared(unhinted), (List(Names.Source -> List(1)) ++ Option.when(kinds == 2)(Names.Publication -> List(1)) ++ List(preferences)).toMap, mode)
            _ <- List(2, 128, 129, 256, 257, 512).traverse_ { count =>
              asked(store, wire, plain.copy(under = Some(hint(count)))).map { (page, request) =>
                assertEquals(page, whole, s"$mode $count")
                if (count * kinds <= RetrievalStatements.MaxPrefixTerms) {
                  assertEquals(declared(request), (List(Names.Source -> tables(count)) ++ Option.when(kinds == 2)(Names.Publication -> tables(count)) ++ List(preferences)).toMap, s"$mode $count")
                  // A table of the namespace is a kind and a beginning: two fields.
                  assertEquals(request.query.size, unhinted.query.size + kinds * (count + tables(count).size - 2), s"$mode $count")
                } else assertEquals(statementOf(request), statementOf(unhinted), s"$mode $count")
              }
            }
          } yield ()
        }
        // A unit that wrote a source, its job, its accepted vector and its publication reads its own rows beside each table.
        inside <- store.unit { unit =>
          unit.put(message("room1:4", "r:1"))
          publishAll(unit)
          val before = wire.requests.size
          val pages = modes.map { mode =>
            val plain = member(mode, "r:1", "r:2")
            val largest = hint(if (mode == RetrievalMode.Lexical) 512 else 256)
            def search(query: RetrievalQuery): RetrievalPage = unit.search(query, Option.when(mode != RetrievalMode.Lexical)(vector))
            (search(plain.copy(under = Some(largest))), search(plain))
          }
          (pages, wire.requests.drop(before))
        }
      } yield {
        // Each query's statement, and the engine's read of the floor after each, which is apart here.
        val pages = inside._1
        assertEquals(inside._2.map(named).grouped(3).map(g => (g.head, g.last)).toList, List.fill(6)((key(Names.Rule), Floor)))
        val sent = inside._2.grouped(3).map(_(1)).toList
        pages.foreach((hinted, plain) => assertEquals((hinted, hinted.hits.map(_.id).contains("room1:4")), (plain, true)))
        assertEquals((sent.size, inside._2.size), (6, 18))
        sent.foreach { request =>
          // The statement travels in the request's line then, as a field of at most 131 072 bytes; a request has at most 1 000 fields.
          val text = request.query.toMap.getOrElse("query", fail("a statement with rows of its unit travels beside them"))
          assert(URLEncoder.encode(text, UTF_8).length <= 131072, URLEncoder.encode(text, UTF_8).length)
          assert(request.query.size <= 1000, request.query.size)
        }
        // The largest requests of the index: about 600 fields of the 1 000 a request may have.
        val largest = sent.map(_.query.size).max
        assert(largest > 512 && largest <= 640, largest)
      }
    })
  }

  store.test("id prefixes that travel in more than a field of a request takes are too many for a statement, whatever their number: the statement is that of the query without them, and at the bound it is answered") { db =>
    val index = new ClickHouseRetrieval("long", Some(profile), CandidatePolicy.candidatesPerLeg, None)
    // 999 bytes each: their beginnings of keys are 1 332 characters after the namespace's.
    def prefix(n: Int): String = f"$n%03d" + "y" * 995 + ":"
    def hint(count: Int): IdPrefixes = IdPrefixes.of((1 to count).map(prefix).toSet)
    val travelling = RetrievalStatements.travelling(index.statements.under(prefix(1)))
    val fitting = (RetrievalStatements.MaxPrefixBytes / travelling).toInt
    run(recorded(db, index).use { (store, wire) =>
      for {
        _ <- store.unit(_.putAll(List(1, 2).map(n => message(prefix(n) + "1", "r:1").copy(owners = Set.empty))))
        _ <- store.unit(publishAll)
        _ <- modes.traverse_ { mode =>
          val (plain, kinds) = (member(mode, "r:1"), if (mode == RetrievalMode.Lexical) 1 else 2)
          for {
            (whole, unhinted) <- asked(store, wire, plain)
            (page, within) <- asked(store, wire, plain.copy(under = Some(hint(fitting / kinds))))
            (again, beyond) <- asked(store, wire, plain.copy(under = Some(hint(fitting / kinds + 1))))
          } yield {
            assertEquals((whole.hits.size, page, again), (2, whole, whole), mode)
            assertEquals(declared(within), (List(Names.Source -> List(fitting / kinds)) ++ Option.when(kinds == 2)(Names.Publication -> List(fitting / kinds))).toMap, mode)
            assertEquals(statementOf(beyond), statementOf(unhinted), mode)
          }
        }
      } yield assertEquals((travelling, fitting, RetrievalStatements.MaxPrefixBytes), (1341L, 97, 131072L))
    })
  }

  store.test("a query whose id prefixes do not hold its scope leaves out the sources whose keys begin with none of the beginnings read: under none of the prefixes where their bytes are a multiple of three, and otherwise also not those that differ from a prefix in the last bits of its last byte; a source outside its scope is never found, and a source is visible under any prefixes") { db =>
    val index = new ClickHouseRetrieval("partial", Some(profile), CandidatePolicy.candidatesPerLeg, None)
    val sources = List(message("room1:1", "r:1"), message("room2:1", "r:2"), message("roomA:1", "r:A"), message("roon1:1", "r:1"), message("room1:9", "r:other")).map(_.copy(owners = Set.empty))
    val scope = List("r:1", "r:2", "r:A")
    run(recorded(db, index).use { (store, _) =>
      for {
        _ <- store.unit(_.putAll(sources))
        _ <- store.unit(publishAll)
        found <- List("room1:", "room1", "room", "rooms").traverse { prefix =>
          modes.traverse(mode => store.read(_.search(member(mode, scope*).copy(under = Some(IdPrefixes.one(prefix))), Option.when(mode != RetrievalMode.Lexical)(vector))))
            .map(pages => prefix -> pages.map(page => (page.hits.map(_.id).toSet, page.total)))
        }
        visible <- store.read(view => sources.map(source => view.visible(member(RetrievalMode.Lexical, scope*).copy(under = Some(IdPrefixes.one("room1:"))), source.id)))
      } yield {
        def all(ids: String*): List[(Set[String], Long)] = modes.map(_ => (ids.toSet, ids.size.toLong))
        assertEquals(found.toMap, Map(
          // Six bytes: the sources under the prefix, and no other.
          "room1:" -> all("room1:1"),
          // Five bytes: also the ids whose fifth byte has the first four bits of "1", as "2" has and "A" has not.
          "room1" -> all("room1:1", "room2:1"),
          // Four bytes: also the ids whose fourth byte has the first six bits of "m", as "n" has.
          "room" -> all("room1:1", "room2:1", "roomA:1", "roon1:1"),
          // No source of the scope under the prefix, and none whose key begins as its keys do.
          "rooms" -> all()))
        assertEquals(visible, List(true, true, true, true, false))
      }
    })
  }
}
