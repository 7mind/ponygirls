package chronicle.storage.mongodb

import chronicle.*
import java.nio.file.Path
import java.util.UUID

/** The tiny logical fixture shared by the owned source comparison and the Mongo flat pin. */
private[mongodb] object FlatTagHistory {
  val Kept = "kept"
  val Tail = "only in the old tail"
  val Remaining: Set[String] = Set(Kept, "p0", "every")
  val FlatProjection: Set[String] = Remaining ++ Set(Tail, "p1")
}

final class PublicationTagsHistoricalPostgresTest extends munit.FunSuite {
  import FlatTagHistory.*

  private def applyDown(config: Config, script: String): Unit = {
    val psql = Path.of(sys.env.getOrElse("POSTGRES_HOME", fail("use the Chronicle test shell")), "bin", "psql").toString
    val host = config.jdbcUrl.stripPrefix("jdbc:postgresql://").takeWhile(_ != '/')
    val name = OwnedDatabase.name(config)
    val connection = Map("PGHOST" -> host.takeWhile(_ != ':'), "PGPORT" -> host.dropWhile(_ != ':').drop(1),
      "PGUSER" -> config.databaseUser, "PGPASSWORD" -> Fixtures.databasePassword, "PGDATABASE" -> name)
    def run(args: String*): CheckChild.Result = CheckChild.run(List(psql, "-X", "-q", "-v", "ON_ERROR_STOP=1") ++
      args.flatMap(v => List("-v", v)) ++ List("-f", Path.of("scripts", script).toString), sys.env, connection, CheckChild.limit)
    val plan = run()
    assertEquals(plan.exit, 0, plan.err)
    val binding = plan.out.linesIterator.find(_.contains(".plan|")).map(_.dropWhile(_ != '|').drop(1)).get
    val applied = run("mode=apply", "apply_irreversible=yes", s"confirm_database=$name", s"expect_plan=$binding")
    assertEquals(applied.exit, 0, applied.err)
    assert(applied.out.linesIterator.exists(_.endsWith(".result|applied")))
  }

  test("the actual historical flattening retains a different two-way tag projection from its physical pieces and closures") {
    PostgresAdapter.database(Fixtures.config(), SpaceForm.Piece) { store =>
      val pg = store.postgres
      val request = PublicationFixtures.request(PublicationFixtures.dense(3))
      val receipt = pg.ingest("a", request)
      def claimed() = pg.claim(store.catalog.knownProfiles, ClaimScope.Owner("a"), 300, LargeJobs.Admitted).get
      def current() = pg.session("a", receipt.sessionId).view.generationId.get
      val horizon = store.config.indexing.metadataHorizonWindows
      val dimensions = store.config.embedding.dimensions
      val shape = Outline.root(receipt.sessionId, 2, 1, 1, Kept).copy(labels = Vector(Kept, Tail))
      val first = claimed()
      assert(pg.publishProblems(first, new OutlinedRows(shape, first.runId, dimensions, horizon, None, None)))
      val root = current()
      pg.ingest("a", PublicationFixtures.request(PublicationFixtures.dense(5), Some(request.source), 1))
      val next = claimed()
      val parent = pg.publicationParent(next).get
      val reduced = shape.copy(pieces = 1, labels = shape.labels.take(1), windows = 3)
      assert(pg.publishProblems(next, new OutlinedRows(reduced, next.runId, dimensions, horizon, Some(parent), Some(shape))))
      val child = current()
      def membership(c: java.sql.Connection, id: UUID): Set[String] =
        Sql.rows(c, "SELECT tag FROM ch_generation_tags WHERE generation=?", id)(_.getString(1)).toSet
      store.db.transaction { c =>
        assertEquals(membership(c, root), shape.tagCounts.keySet)
        assertEquals(membership(c, child), reduced.passage(0).tags.toSet)
      }
      try {
        applyDown(store.config, "down-036-search-words.sql")
        applyDown(store.config, "down-028-generation-lineage.sql")
        store.db.transaction { c =>
          val pointer = Sql.one(c, "SELECT published FROM ch_sources WHERE id=?", receipt.sessionId)(_.getObject(1, classOf[UUID])).get
          assertEquals(pointer, child)
          val (chunks, closures) = (
            Sql.rows(c, "SELECT value FROM ch_chunks WHERE generation=?", pointer)(r => Wire.decode(chronicle.api.Chunk.codecJson, Sql.json(r, "value"))),
            Sql.rows(c, "SELECT value FROM ch_problem_passages WHERE generation=?", pointer)(r => Wire.decode(chronicle.api.PassageInfo.codecJson, Sql.json(r, "value"))))
          assert(chunks.nonEmpty && closures.nonEmpty)
          val inverse = (chunks.flatMap(_.tags) ++ closures.flatMap(_.tags)).toSet
          val physical = membership(c, pointer)
          assertEquals(inverse, Remaining)
          assertEquals(physical, FlatProjection)
          assertEquals((physical -- inverse, inverse -- physical), (Set(Tail, "p1"), Set.empty[String]))
        }
      } finally store.db.initialize()
    }
  }
}
