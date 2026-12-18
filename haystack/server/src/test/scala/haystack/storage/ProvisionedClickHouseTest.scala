package haystack.storage

import cats.effect.{Deferred, IO}
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import haystack.auth.{AccountService, Auth, AuthFixtures}
import haystack.query.SearchInput
import haystack.application.TestQueries
import haystack.retrieval.{HaystackRetrieval, ProjectionPolicy}
import haystack.storage.clickhouse.{ClickHouseStorage, StoreCollection}
import java.net.URI
import java.nio.file.{Files, Path}
import java.util.UUID
import ponygirls.auth.{AccountFailure, DerivationsOutsideUnits, IndexingPolicy, UnitsOpen}
import ponygirls.clickhouse.{Answer, ClickHouseClient, ClickHouseEngine, ClickHouseFailure, CollectionNotPermitted, Columns, Endpoint, EngineConfig, Engines, HttpWire, KeyRange, Payload, Row, SnapshotQuery, StageNames,
  ReadView, SnapshotTable, StagedColumn, StagedRow, StagedTable, StagedValue, Statement, StatementLimits}
import ponygirls.retrieval.{AttributeKey, AttributeValue, ChunkProvenance, EmbeddingSpace, EpochSeconds, InputChunk, Principals, ProjectionAttribute, RetrievalMode,
  RetrievalProfile, RetrievalQuery, SourceProjection}
import scala.concurrent.duration.*

/** The database and the restricted user that the managed ClickHouse provider made (`nix/clickhouse`): the server runs
  * on the provider's written configuration, and the provider's script provisioned the key these cases work in and
  * another one (`nix/tests/with-provisioned-clickhouse.py`, started by `haystack/scripts/test-clickhouse-provisioned.sh`).
  * Only the server the fixture's marker names is accepted. */
final case class ProvisionedLane(endpoint: Endpoint, otherDatabase: String)
object ProvisionedLane {
  val Marker = "ponygirls-provisioned-clickhouse-test-v1"
  private val Runner = "run haystack/scripts/test-clickhouse-provisioned.sh in the pinned shell"

  /** The lane the environment names, or why it is refused. */
  def from(environment: String => Option[String]): Either[String, ProvisionedLane] = {
    def required(name: String): Either[String, String] = environment(name).toRight(s"$name required; $Runner")
    for {
      url <- required("CLICKHOUSE_PROVISIONED_URL")
      root <- environment("PONYGIRLS_PROVISIONED_CLICKHOUSE_ROOT").toRight(s"refused: not inside the provisioned ClickHouse fixture; $Runner")
      marker = Path.of(root, ".owned-test-only")
      _ <- Either.cond(Files.isRegularFile(marker) && Files.readString(marker).trim == s"$Marker $url", (),
        "refused: CLICKHOUSE_PROVISIONED_URL does not name the fixture's own server")
      database <- required("CLICKHOUSE_PROVISIONED_DATABASE")
      user <- required("CLICKHOUSE_PROVISIONED_USER")
      passwordFile <- required("CLICKHOUSE_PROVISIONED_PASSWORD_FILE")
      other <- required("CLICKHOUSE_PROVISIONED_OTHER_DATABASE")
    } yield ProvisionedLane(Endpoint(URI.create(url), database, user, Some(Path.of(passwordFile))), other)
  }

  /** Fails the calling test when the environment names no provisioned lane. */
  def required: ProvisionedLane = from(sys.env.get).fold(reason => throw new IllegalStateException(reason), identity)
}

/** The provisioned lane: the storage engine and, on it, Haystack's storage, as a service runs them in production: as
  * the restricted user of one key, in the database the provider created, on a server with the provider's written
  * configuration. Every other ClickHouse suite runs as the server's administrator in databases it creates itself, so
  * none of them meets a missing privilege. The cases share the one database the key has and run in their order; nothing
  * here can create or remove a database. What the provider grants, and which statement fails without each privilege,
  * is in `nix/clickhouse/README.md`.
  *
  * Every case runs under the guard of owner decision Q266 (`DerivationsOutsideUnits`), and the sign-ins of the storage's
  * case state it themselves: each makes its one password derivation while no unit of work of the account storage is
  * open. The account plane's contract is not run here: its cases each start from an empty store, and this lane has the
  * one database of its key, which it can neither create nor empty. */
final class ProvisionedClickHouseTest extends munit.FunSuite with DerivationsOutsideUnits {
  import TestSupport.*
  override val munitTimeout = 120.seconds
  private def run[A](program: IO[A]): A = program.unsafeRunSync()
  private lazy val lane = ProvisionedLane.required
  private def engine: cats.effect.Resource[IO, ClickHouseEngine] = ClickHouseEngine.resource(EngineConfig.production(lane.endpoint))

  private val Limits = StatementLimits(20, 25.seconds)
  /** One statement as `endpoint`'s user in `database`, sent as the engine's client sends every statement. */
  private def asked(endpoint: Endpoint, database: String, statement: Statement): Answer[Long] = {
    val wire = HttpWire(endpoint, 5.seconds, 1L << 20)
    try new ClickHouseClient(wire, database, Limits, () => UUID.randomUUID().toString).rows(statement)(_.whole("n")) finally wire.close()
  }
  private def select(text: String): Statement = Statement(text + " FORMAT JSONEachRow", Nil, Nil, Payload.Alone)
  private val Denied = Answer.Failed(403, Some(497))

  private val Text = StagedTable("provisioned_text", List(StagedColumn.SearchableText("body")))
  private val Vectors = StagedTable("provisioned_vectors", List(StagedColumn.Vector("embedding", 3)))
  private val Heads = "provisioned.head"

  test("the engine as the key's user: its tables and two staged ones are created, a unit stages rows and commits, and units read them back by key, by range, by stage and through the text index") {
    val heads = List(SnapshotTable("heads", Heads, ""))
    def tokens(view: ReadView, word: String): Vector[Long] = view.select(SnapshotQuery(
      s"SELECT ordinal AS n FROM ${Text.name} WHERE (source, stage) IN (SELECT key, body FROM heads) AND hasAllTokens(body, ['$word']) ORDER BY ordinal", heads, Nil))(_.whole("n"))
    val (inside, outside, refused) = run(engine.use { engine =>
      for {
        _ <- engine.createTables(List(Text, Vectors))
        // A second start finds them and leaves them.
        _ <- engine.createTables(List(Text, Vectors))
        // Inside the unit its own rows are read: by key, by range (they travel beside the statement) and by a statement.
        inside <- engine.write { view =>
          val words = view.staging.open(Text, "provisioned", "first")
          words.insert(List(StagedRow(0, List(StagedValue.Text("The quick brown Fox"))), StagedRow(1, List(StagedValue.Text("jumps over the lazy dog")))))
          val vectors = view.staging.open(Vectors, "provisioned", "first")
          vectors.insert(List(StagedRow(0, List(StagedValue.Vector(Vector(1f, 0f, 0.5f))))))
          view.put(Row(Heads, "first", view.record(words), Columns(view.record(vectors), "", 2L, 0L, 0L, Vector("kept"), Vector.empty)))
          view.put(Row(Heads, "second", "no-stage", Columns.empty))
          (view.get(Heads, "first").map(_.columns.n1), view.range(KeyRange(Heads, "", None, 10, false)).map(_.key), tokens(view, "fox"), words.id, vectors.id)
        }
        outside <- engine.read { view =>
          val first = view.get(Heads, "first")
          (first.map(_.body), view.range(KeyRange(Heads, "s", None, 10, true)).map(_.key),
            view.staged(Text, "provisioned", "first", inside._4, 0, 10).map(_.values), view.staged(Vectors, "provisioned", "first", inside._5, 0, 10).map(_.values),
            tokens(view, "fox"), tokens(view, "dog"), tokens(view, "absent"),
            view.select(SnapshotQuery("SELECT count() AS n FROM heads WHERE has(a1, 'kept')", heads, Nil))(_.whole("n")))
        }
        // The server itself refuses a block whose lease has ended, and says so in the form the engine reads.
        refused <- engine.write { view =>
          view.relyOnLease(view.stamp - 1000)
          view.put(Row(Heads, "late", "", Columns.empty))
        }.attempt
        late <- engine.read(_.get(Heads, "late"))
      } yield (inside, outside, (refused.left.map(Engines.storeCode), late))
    })
    assertEquals((inside._1, inside._2, inside._3), (Some(2L), Vector("first", "second"), Vector(0L)))
    assertEquals(outside, (Some(inside._4), Vector("second"), Vector(List(StagedValue.Text("The quick brown Fox")), List(StagedValue.Text("jumps over the lazy dog"))),
      Vector(List(StagedValue.Vector(Vector(1f, 0f, 0.5f)))), Vector(0L), Vector(1L), Vector.empty[Long], Vector(1L)))
    assertEquals(refused, (Left(Some("lease-ended")), None))
  }

  test("Haystack's storage as the key's user: it is laid out and started, an item is committed with its projection and found, a declared user signs in, and the index takes a source, a claim, vectors and a publication") {
    val policy = ProjectionPolicy("provisioned-approved-fields", true, Vector("/public"), 4096)
    val profile = Some(RetrievalProfile(EmbeddingSpace("synthetic-fixture", "v1", 3, true, "", "", "cosine"), policy.id))
    val vector = List(1.0, 0.0, 0.0)
    val operation = op("p:provisioned", 0L, doc("provisioned title", "{\"public\":{\"note\":\"approved searchable words\"},\"private\":\"confidential\"}"))
    val direct = SourceProjection("p:direct", s"1/${policy.id}", List(InputChunk("direct", "directly projected words", ChunkProvenance("fields", None, None, None))),
      Vector(ProjectionAttribute(AttributeKey.parse("project"), AttributeValue("p"))), Set("authenticated"), true, false, None, Set(Alice.userId))
    AuthFixtures.directory { directory =>
      val auth = Auth.load(AuthFixtures.passwordConfig(directory))
      run(engine.use { engine =>
        val storage = ClickHouseStorage(engine, policy, profile, IndexingPolicy.defaults)
        val retrieval = TestQueries(new HaystackRetrieval(policy, profile, storage.index, storage.background, None, 16))
        def found(word: String): IO[List[String]] = retrieval.search(word, RetrievalMode.Lexical, Some("p"), false, 0, 20).map(_.hits.map(_.id))
        for {
          _ <- storage.migrate(Activity)
          // A second start-up finds the layout and the binding it wrote.
          _ <- storage.migrate(Activity)
          accounts = new AccountService(UnitsOpen.counted(storage.accounts), () => auth, AuthFixtures.imperative)
          _ <- accounts.install(auth)
          _ <- storage.initializeProjection
          committed <- storage.items.commit(operation, Alice, Now)
          replayed <- storage.items.commit(operation, Alice, Later)
          current <- storage.items.current(operation.key)
          hits <- (found("searchable"), found("confidential")).tupled
          browsed <- storage.items.search(SearchInput("provisioned"))
          // Each sign-in is two units of the engine with its one derivation between them, none open (owner decision Q266).
          signed <- UnitsOpen.outsideIO("the declared user's sign-in", 1)(AuthFixtures.signIn(accounts, "alice", AuthFixtures.AlicePassword, None).attempt)
          wrong <- UnitsOpen.outsideIO("a sign-in with a wrong password", 1)(AuthFixtures.signIn(accounts, "alice", "synthetic-wrong-password", None).attempt)
          // The index's own units, as the indexing worker makes them: the item's job is claimed, its vectors accepted
          // and its generation published; a source put directly is found by its words.
          claim <- storage.background.unit(_.claim(30, Later))
          job = claim.getOrElse(fail("the committed item left no job to claim"))
          _ <- storage.background.unit(_.accept(job, 0, List.fill(job.chunks.size)(vector)))
          accepted <- storage.background.read(_.accepted(job, 0, job.chunks.size))
          _ <- storage.background.unit(_.publish(job))
          semantic <- storage.index.read(_.search(RetrievalQuery(Principals.one("authenticated"), "provisioned", RetrievalMode.Semantic, Vector.empty, false, 0, 10,
            EpochSeconds.fromInstant(Later)), Some(vector)))
          _ <- storage.index.unit(_.put(direct))
          put <- found("directly")
          next <- storage.background.unit(_.claim(30, Later))
        } yield {
          assertEquals((committed.revision, committed.replayed, replayed.replayed, current.map(_.revision)), (1L, false, true, Some(1L)))
          assertEquals((hits, browsed.items.map(_.item)), ((List("p:provisioned"), Nil), Vector("provisioned")))
          assert(signed.isRight, s"the declared user did not sign in: $signed")
          assertEquals(wrong.map(_ => "signed in").left.map { case AccountFailure(code) => code; case other => throw other }, Left("unauthorized"))
          assertEquals((job.sourceId, accepted.map(_.size), semantic.hits.map(_.id).distinct), ("p:provisioned", Some(job.chunks.size), List("p:provisioned")))
          assertEquals((put, next.map(_.sourceId)), (List("p:direct"), Some("p:direct")))
        }
      })
    }
  }

  test("the key's user is refused each statement that names another key's database: its reads, writes and tables there for want of a privilege, while the same statements pass in its own") {
    val other = lane.otherDatabase
    val count = "SELECT count() AS n FROM"
    run(engine.use(_.createTables(Nil)))
    assert(asked(lane.endpoint, lane.endpoint.database, select(s"$count control")).isInstanceOf[Answer.Done[?]])
    assertEquals(asked(lane.endpoint, lane.endpoint.database, select(s"$count $other.control")), Denied)
    assertEquals(asked(lane.endpoint, other, select(s"$count control")), Denied)
    assertEquals(asked(lane.endpoint, lane.endpoint.database, Statement(s"INSERT INTO $other.control FORMAT JSONEachRow", Nil, Nil,
      Payload.Rows("{\"seq\":2,\"body\":\"of an intruder\"}\n".getBytes("UTF-8")))), Denied)
    assertEquals(asked(lane.endpoint, lane.endpoint.database, Statement(s"CREATE TABLE $other.intruder(a Int32) ENGINE = MergeTree ORDER BY a", Nil, Nil, Payload.Alone)), Denied)
    // An engine of this user over the other key's database cannot even create its tables.
    val foreign = run(ClickHouseEngine.resource(EngineConfig.production(lane.endpoint.copy(database = other))).use(_.createTables(Nil)).attempt)
    assertEquals(foreign.left.map { case failure: ClickHouseFailure => failure.code -> failure.exception; case error => throw error },
      Left("store-unavailable" -> Some(497)))
  }

  test("the server answers no statement without the user's secret: not without a password, not with another one, and not for the stock server's passwordless default user") {
    val one = select("SELECT 1 AS n")
    assertEquals(asked(lane.endpoint, lane.endpoint.database, one), Answer.Done(Vector(1L)))
    assertEquals(asked(lane.endpoint.copy(passwordFile = None), lane.endpoint.database, one), Answer.Failed(403, Some(516)))
    assertEquals(asked(lane.endpoint.copy(user = "default", passwordFile = None), lane.endpoint.database, one), Answer.Failed(401, Some(194)))
    val wrong = Files.createTempFile("provisioned-wrong-password-", "")
    try {
      Files.writeString(wrong, "synthetic-wrong-password-not-a-secret\n")
      assertEquals(asked(lane.endpoint.copy(passwordFile = Some(wrong)), lane.endpoint.database, one), Answer.Failed(403, Some(516)))
      assertEquals(asked(lane.endpoint.copy(user = "default", passwordFile = Some(wrong)), lane.endpoint.database, one), Answer.Failed(401, Some(194)))
    } finally Files.delete(wrong)
    // An engine without the secret fails as a store that is not there, before it has read or written anything.
    val failed = run(ClickHouseEngine.resource(EngineConfig.production(lane.endpoint.copy(passwordFile = None))).use(_.read(_.head)).attempt)
    assertEquals(failed.left.map(Engines.storeCode), Left(Some("store-unavailable")))
  }

  // A collection pass is not the key's user's to run: it holds no mutation privilege (nix/clickhouse/README.md,
  // "The restricted user"). The pass asks the server first and writes nothing. Real time
  // against the server's clock: the unit's header is older than the horizon when the pass is asked for, so that a pass
  // which went on would record a floor.
  test("a collection pass as the key's user is refused before it writes anything: the refusal names what its deletes need, no floor is recorded and no slot is taken") {
    val kind = "provisioned.collected"
    val staged = StagedTable("provisioned_collected", List(StagedColumn.Text("body")), List(StageNames.s1(kind)))
    val production = EngineConfig.production(lane.endpoint)
    val config = production.copy(units = production.units.copy(duration = 2.seconds), collection = production.collection.copy(horizon = 4.seconds, stagingHorizon = 4.seconds))
    def floors: Answer[Long] = asked(lane.endpoint, lane.endpoint.database, select("SELECT count() AS n FROM control WHERE kind = 'engine.floor'"))
    val (before, refused, after) = run(ClickHouseEngine.resource(config).use { engine =>
      for {
        _ <- engine.createTables(List(staged))
        _ <- engine.write(_.put(Row(kind, "a", "1", Columns.empty)))
        _ <- engine.write(_.put(Row(kind, "a", "2", Columns.empty)))
        before <- engine.read(_.head)
        _ <- IO.sleep(4500.millis)
        refused <- engine.collect(List(staged)).attempt
        after <- engine.read(_.head)
      } yield (before, refused, after)
    })
    val database = lane.endpoint.database
    refused match {
      case Left(refusal: CollectionNotPermitted) =>
        assertEquals(refusal.missing, List(s"ALTER DELETE ON $database.control", s"ALTER DELETE ON $database.provisioned_collected", "SELECT ON system.mutations"))
      case other => fail(s"the pass was not refused for its privileges: $other")
    }
    assertEquals((after, floors), (before, Answer.Done(Vector(0L))))
  }

  test("Haystack's schedule and command name all privileges missing from the provider's user without moving the floor") {
    import haystack.auth.MainFixtures.*
    import io.circe.Json
    val database = lane.endpoint.database
    val grants = List("control", "retrieval_chunks_v3", "retrieval_parked_v3", "retrieval_vectors_3").map(table => s"ALTER DELETE ON $database.$table") :+
      "SELECT ON system.mutations"
    val line = "haystack failure stage=collect-store code=collection-not-permitted error=CollectionNotPermitted message=\"missing " +
      grants.mkString(", ") + "; deleted data stays until the missing privileges are granted\""
    val count = select("SELECT count() AS n FROM control WHERE kind = 'engine.floor'")
    val before = asked(lane.endpoint, database, count)
    val scheduled = run(engine.use { engine =>
      Deferred[IO, String].flatMap { failed =>
        new StoreCollection(engine, Activity).run(IO.sleep(100.millis), notice => IO(fail(notice)), text => failed.complete(text).void)
          .background.use(_ => failed.get)
      }
    })
    assertEquals(scheduled, line)
    AuthFixtures.directory { dir =>
      val section = clickhouse(lane.endpoint.uri.toString, database, lane.endpoint.user,
        "passwordFile" -> Json.fromString(lane.endpoint.passwordFile.get.toString))
      val path = file(dir, onClickHouse(valid(dir).mapObject(_.remove("database")), section))
      assertEquals(child(dir, Vector.empty, 30.seconds, "collect-store", path.toString), (1, List(line), ""))
    }
    assertEquals((before, asked(lane.endpoint, database, count)), (Answer.Done(Vector(0L)), Answer.Done(Vector(0L))))
  }

  test("a lane is refused without the fixture's marker, and when the marker names another server") {
    val root = Files.createTempDirectory("ponygirls-provisioned-interlock-")
    try {
      val url = "http://127.0.0.1:1"
      def environment(values: (String, String)*): String => Option[String] = values.toMap.get
      val complete = List("CLICKHOUSE_PROVISIONED_URL" -> url, "CLICKHOUSE_PROVISIONED_DATABASE" -> "haystack", "CLICKHOUSE_PROVISIONED_USER" -> "haystack",
        "CLICKHOUSE_PROVISIONED_PASSWORD_FILE" -> "/nonexistent", "CLICKHOUSE_PROVISIONED_OTHER_DATABASE" -> "other")
      assertEquals(ProvisionedLane.from(environment(complete*)).left.map(_.takeWhile(_ != ';')), Left("refused: not inside the provisioned ClickHouse fixture"))
      val inside = complete :+ ("PONYGIRLS_PROVISIONED_CLICKHOUSE_ROOT" -> root.toString)
      val refused = Left("refused: CLICKHOUSE_PROVISIONED_URL does not name the fixture's own server")
      assertEquals(ProvisionedLane.from(environment(inside*)), refused)
      Files.writeString(root.resolve(".owned-test-only"), s"${ProvisionedLane.Marker} http://127.0.0.1:2\n")
      assertEquals(ProvisionedLane.from(environment(inside*)), refused)
      Files.writeString(root.resolve(".owned-test-only"), s"${ProvisionedLane.Marker} $url\n")
      assertEquals(ProvisionedLane.from(environment(inside*)).map(lane => (lane.endpoint.uri.toString, lane.endpoint.database, lane.otherDatabase)), Right((url, "haystack", "other")))
    } finally {
      Files.deleteIfExists(root.resolve(".owned-test-only"))
      Files.delete(root)
    }
  }
}
