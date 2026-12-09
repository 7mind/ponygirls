package ponygirls.retrieval.clickhouse

import cats.effect.{IO, Resource}
import cats.effect.unsafe.implicits.global
import java.nio.charset.StandardCharsets.UTF_8
import ponygirls.auth.IndexingPolicy
import ponygirls.clickhouse.{Engines, RecordingWire, ServerSuite, TestDatabase, WireRequest}
import ponygirls.retrieval.*
import ponygirls.retrieval.contract.ControlledFixtures

/** What only this store has of sources projected again (`outstanding`, `putAll`): the statements a unit sends for many
  * sources. The contract of both calls is `ProjectedAgainTest`, on three stores; these cases hold that this store
  * answers them from ranges of keys, each with a limit, and with no statement for a source but the one that stages
  * the chunks of a new head. Each case has a database of its own and reads what the engine sent on its wire. */
final class ClickHouseProjectedAgainSuite extends ServerSuite {
  import ControlledFixtures.{profile, provenance, source}
  private val policy = IndexingPolicy(defaultEnabled = true, allowOptIn = true, allowOptOut = true)
  private def text(i: Int): SourceProjection = source(f"source-$i%03d", s"alpha $i", Set("reader")).copy(owners = Set("owner"))
  /** The index as a store over an engine whose statements are recorded. */
  private def recorded(db: TestDatabase, index: ClickHouseRetrieval): Resource[IO, (RetrievalStore, RecordingWire)] = {
    val wire = new RecordingWire(db.wire())
    Engines.over(db, Engines.Units, wire).evalTap(_.createTables(index.tables)).map(engine => index.units(engine) -> wire)
  }
  /** What a statement is: a unit's opening read, a read of rows of `control` (one key, a range of keys with its limit,
    * a statement over whole kinds), the engine's read of the recorded floor after such a statement, a staged `INSERT`,
    * a unit's block and its read-back. */
  private def named(request: WireRequest): String = {
    val parameters = request.query.toMap
    val statement = parameters.getOrElse("query", new String(request.body, UTF_8))
    val kinds = request.query.collect { case (name, kind) if name == "param_kind" || name.startsWith("param_snapshot_kind_") => kind }.mkString(",")
    if (statement.startsWith("SELECT ifNull((SELECT seq FROM control")) "opening read"
    else if (statement == "INSERT INTO control FORMAT JSONEachRow") "block"
    else if (statement.startsWith("SELECT groupArray(commit_id)")) "read-back"
    else if (statement.startsWith("INSERT INTO retrieval_")) "staged INSERT"
    else if (statement.startsWith("SELECT (SELECT throwIf(max(n1) > {head:UInt64}, {snapshot_collected:String})")) Floor
    else if (parameters.keysIterator.exists(_.startsWith("param_snapshot_kind_"))) s"statement over $kinds"
    else parameters.get("param_limit").fold(s"key of $kinds")(limit => s"range of $kinds, $limit")
  }
  /** The statements `work` sends, in their order. */
  private def sent[A](wire: RecordingWire)(work: IO[A]): IO[List[String]] = IO(wire.requests.size).flatMap(before => work *> IO(wire.requests.drop(before).map(named)))
  private val RuleRead = s"key of ${Names.Rule}"
  private val Floor = "floor"
  private def range(kind: String, limit: Int): String = s"range of $kind, $limit"

  store.test("outstanding asks for the rows of many sources by one range of keys, and for their publications by one more in an account-controlled index; sources that other rows separate cost a range more, and none costs a statement of its own") { db =>
    val controlled = new ClickHouseRetrieval("held", None, CandidatePolicy.candidatesPerLeg, Some(TestPreferences.rows(policy)))
    val all = (1 to 120).toList.map(text)
    // In the order of their keys, which is the order of the ids' base64url form.
    val ordered = all.sortBy(held => Names.base64(held.id))
    run(recorded(db, controlled).use { (index, wire) =>
      for {
        _ <- index.unit(_.putAll(all))
        whole <- sent(wire)(index.read(_.outstanding(all)))
        first <- sent(wire)(index.read(_.outstanding(ordered.take(60))))
        ends <- sent(wire)(index.read(_.outstanding(ordered.take(10) ++ ordered.takeRight(10))))
        absent <- sent(wire)(index.read(_.outstanding((121 to 130).toList.map(text))))
        answers <- index.read(view => (view.outstanding(all), view.outstanding(ordered.take(10) ++ ordered.takeRight(10) ++ List(text(121)))))
      } yield {
        assertEquals(whole, List("opening read", RuleRead, range(Names.Source, 120), range(Names.Publication, 120)))
        assertEquals(first, List("opening read", RuleRead, range(Names.Source, 60), range(Names.Publication, 60)))
        // The first ten and the hundred rows after them; then the last ten. No publication lies among the rows.
        assertEquals(ends, List("opening read", RuleRead, range(Names.Source, 20), range(Names.Source, 10), range(Names.Publication, 20)))
        // Sources the index does not hold have no publication to ask for.
        assertEquals(absent.take(3), List("opening read", RuleRead, range(Names.Source, 10)))
        assert(absent.drop(3).forall(_.startsWith(s"range of ${Names.Source}")), absent.toString)
        assertEquals(answers, (Outstanding(Set.empty, Set.empty), Outstanding(Set(text(121).id), Set.empty)))
      }
    })
  }

  store.test("putAll reads what many new heads need by ranges of keys and one statement over the owners' preferences, and stages each head's chunks by a statement of its own: no other statement for a source, and none at all beyond the sources' rows for heads that are kept") { db =>
    val index = new ClickHouseRetrieval("projected", Some(profile), CandidatePolicy.candidatesPerLeg, Some(TestPreferences.rows(policy)))
    val first = (1 to 40).toList.map(text)
    val second = first.map(held => held.copy(version = "version-2", chunks = List(InputChunk("second", held.chunks.head.text + " again", provenance))))
    run(recorded(db, index).use { (store, wire) =>
      for {
        // The engine's first unit that may write registers its writer: before what is counted.
        _ <- store.unit(_.remove("no-source"))
        fresh <- sent(wire)(store.unit(_.putAll(first)))
        kept <- sent(wire)(store.unit(_.putAll(first)))
        replaced <- sent(wire)(store.unit(_.putAll(second)))
        left <- store.read(_.outstanding(second))
      } yield {
        val preferences = s"statement over ${TestPreferences.Kind}"
        // Heads the index did not hold: no job to replace.
        // A unit that records a stage reads the stage floor of its head, the engine's row, the first time it records.
        val staged = List("staged INSERT", "key of engine.floor") ++ List.fill(39)("staged INSERT")
        // An unmarked namespace must have neither indexed data nor admission facts.
        val data = List(Names.Source, Names.Job, Names.Publication, Names.Accepted, Names.Due, Names.AdmissionEnabled, Names.AdmissionMembership)
        assertEquals(fresh, List("opening read", range(Names.Source, 40), RuleRead, s"key of ${Names.Layout}") ++
          data.map(range(_, 1)) ++ List(preferences, Floor) ++ staged ++ List("block", "read-back"))
        assertEquals(kept, List("opening read", range(Names.Source, 40), RuleRead))
        // New heads over held ones: the jobs they replace by one range, and for each the rows of its earlier job's accepted vectors.
        assertEquals(replaced, List("opening read", range(Names.Source, 40), RuleRead, preferences, Floor, range(Names.Job, 40)) ++
          List("staged INSERT", "key of engine.floor", range(Names.Accepted, RetrievalViews.RowsPerRead)) ++
          List.fill(39)(List("staged INSERT", range(Names.Accepted, RetrievalViews.RowsPerRead))).flatten ++ List("block", "read-back"))
        assertEquals(left, Outstanding(Set.empty, Set.empty))
      }
    })
  }
}
