package ponygirls.retrieval.clickhouse

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import ponygirls.clickhouse.{Columns, Engines, Row, ServerSuite}
import ponygirls.retrieval.*
import ponygirls.retrieval.lexical.LexicalRule

final class ClickHouseManifestRecordsSeekSuite extends ServerSuite {
  store.test("a Manifest continuation ignores other control keys but refuses a malformed key in its own inventory") { db =>
    val index = new ClickHouseRetrieval("seek", None, 1, None, RetrievalLayout.Manifest)
    val neighbour = new ClickHouseRetrieval("another-manifest-namespace", None, 1, None, RetrievalLayout.Manifest)
    val auth = ManifestAuthority("build", Some("run"))
    val metadata = ManifestDescription(Vector.empty, Set.empty, eligible = true, archived = false, None)
    def install(unit: RetrievalUnit, id: String): Unit = {
      val life = unit.createIncarnation(id, Incarnation.Initial)(true)
      val desc = unit.beginDescription(DescriptionSpec(id, life, DescriptionTarget.Install("version", None, Set.empty), "prepare", metadata, 0))
      val empty = StageProgress.Empty
      val stage = unit.beginStage(StageSpec(id, life, "version", None, auth, LexicalRule.id, ManifestMode.WordsOnly, 0, desc,
        Set.empty, None, None, empty.digest, None))(Some(auth))
      assert(unit.sealStage(stage, empty, 0)(Some(auth)).sealedVersion)
      unit.installStage(stage)(Some(auth))
      ()
    }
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
}
