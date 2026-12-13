package ponygirls.retrieval.clickhouse

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import ponygirls.clickhouse.{Columns, Engines, Row, ServerSuite}
import ponygirls.retrieval.*
import ponygirls.retrieval.lexical.LexicalRule

final class ClickHouseManifestRecordsSeekSuite extends ServerSuite {
  private val auth = ManifestAuthority("build", Some("run"))
  private val metadata = ManifestDescription(Vector.empty, Set.empty, eligible = true, archived = false, None)
  private def install(unit: RetrievalUnit, id: String): Unit = {
    val life = unit.createIncarnation(id, Incarnation.Initial)(true)
    val desc = unit.beginDescription(DescriptionSpec(id, life, DescriptionTarget.Install("version", None, Set.empty), "prepare", metadata, 0))
    val empty = StageProgress.Empty
    val stage = unit.beginStage(StageSpec(id, life, "version", None, auth, LexicalRule.id, ManifestMode.WordsOnly, 0, desc,
      Set.empty, None, None, empty.digest, None))(Some(auth))
    assert(unit.sealStage(stage, empty, 0)(Some(auth)).sealedVersion)
    unit.installStage(stage)(Some(auth))
    ()
  }

  store.test("a Manifest continuation ignores other control keys but refuses a malformed key in its own inventory") { db =>
    val index = new ClickHouseRetrieval("seek", None, 1, None, RetrievalLayout.Manifest)
    val neighbour = new ClickHouseRetrieval("another-manifest-namespace", None, 1, None, RetrievalLayout.Manifest)
    run(Engines.engine(db, Engines.Units).evalTap(_.createTables(index.tables)).use { engine => IO.blocking {
      val own = index.units(engine)
      own.unit { unit => install(unit, "a"); install(unit, "é") }.unsafeRunSync()
      neighbour.units(engine).unit(install(_, "other")).unsafeRunSync()
      engine.write(_.put(Row("fixture.unrelated", "archive/source/life/stage", "", Columns.empty))).unsafeRunSync()
      def page(after: Option[String]): List[String] = own.read(_.manifestRecords(after, 1).map(_.source)).unsafeRunSync()
      assertEquals(page(None), List("a"))
      assertEquals(page(Some("a")), List("é"))
      assertEquals(page(Some("é")), Nil)

      // Keep a real head body but damage the encoded suffix; the corrupt row sorts before the last good cursor.
      val header = index.statements.key(Names.base64("a"))
      engine.write { view =>
        val row = view.get(ManifestRows.Head, header).get
        view.put(row.copy(key = index.statements.key("!")))
      }.unsafeRunSync()
      assertEquals(intercept[RetrievalError](page(Some("é"))).reason, Some(UnavailableReason.Incomplete))
    } })
  }

  store.test("invalid heads below the continuation cannot become an empty page") { db =>
    val index = new ClickHouseRetrieval("seek-width", None, 1, None, RetrievalLayout.Manifest)
    run(Engines.engine(db, Engines.Units).evalTap(_.createTables(index.tables)).use { engine => IO.blocking {
      val own = index.units(engine)
      own.unit(install(_, "b")).unsafeRunSync()
      val cursor = own.read(_.manifestRecords(None, 1).head.source).unsafeRunSync()
      assertEquals(cursor, "b")
      val original = engine.read(_.get(ManifestRows.Head, index.statements.key(Names.base64(cursor))).get).unsafeRunSync()
      def refusal(): Unit = {
        val error = intercept[RetrievalError](own.read(_.manifestRecords(Some(cursor), 1)).unsafeRunSync())
        assertEquals(error.reason, Some(UnavailableReason.Incomplete))
      }

      // Bypass the writer deliberately: the key is canonical and bound to its body, but is too wide.
      val tooWide = "a" * (RetrievalChecks.MaxSourceIdBytes + 1)
      val wideKey = index.statements.key(Names.base64(tooWide))
      val wideBody = io.circe.parser.parse(original.body).toOption.get.mapObject(_.add("source", io.circe.Json.fromString(tooWide))).noSpaces
      engine.write(_.put(original.copy(key = wideKey, body = wideBody))).unsafeRunSync()
      refusal()

      // A different canonical key below the cursor must not hide a head whose body names another source.
      engine.write { view =>
        view.delete(ManifestRows.Head, wideKey)
        view.put(original.copy(key = index.statements.key(Names.base64("a"))))
      }.unsafeRunSync()
      refusal()
    } })
  }
}
