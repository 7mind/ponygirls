package ponygirls.retrieval.clickhouse

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import ponygirls.clickhouse.{Engines, ServerSuite}
import ponygirls.retrieval.*
import ponygirls.retrieval.contract.ControlledFixtures
import ponygirls.retrieval.lexical.LexicalRule

final class ClickHouseStagedManifestSuite extends ServerSuite {
  private val authority = ManifestAuthority("build", Some("run"))
  private val source = "session"
  private val account = "owner"
  private val reader = "reader"
  private val group = "group"
  private val metadata = ManifestDescription(Vector.empty, Set.empty, eligible = true, archived = false, None)

  store.test("admission through an already-open Direct handle is effective before and after Manifest binding") { db =>
    val direct = new ClickHouseRetrieval("admission", None, 1, None)
    val staged = new ClickHouseRetrieval(direct.namespace, None, 1, None, RetrievalLayout.Manifest)
    run(Engines.engine(db, Engines.Units).evalTap(_.createTables(direct.tables ++ staged.tables)).use { engine => IO.blocking {
      val old = direct.units(engine)
      val next = staged.units(engine)
      old.unit { u =>
        u.setAdmissionEnabled(account, true)
        u.setAdmissionEnabled(reader, true)
      }.unsafeRunSync()
      val piece = InputChunk("one", "alpha", ControlledFixtures.provenance)
      val progress = StageProgress.append(StageProgress.Empty, piece, None)
      next.unit { u =>
        val life = u.createIncarnation(source, u.incarnation(source))(true)
        val d = u.beginDescription(DescriptionSpec(source, life, DescriptionTarget.Install("v", None, Set.empty), "prepare", metadata, 0))
        val s = u.beginStage(StageSpec(source, life, "v", None, authority, LexicalRule.id, ManifestMode.WordsOnly, 1, d, Set.empty,
          Some(account), None, progress.digest, None))(Some(authority))
        assertEquals(u.stagePart(s, StagePart.Chunks(0, Vector(piece), Vector(None)))(Some(authority)), progress)
        assert(u.sealStage(s, progress, 0)(Some(authority)).sealedVersion)
        u.installStage(s)(Some(authority))
      }.unsafeRunSync()
      val q = ControlledFixtures.query(RetrievalMode.Lexical).withReader(reader)
      def read() = next.read(_.search(q, None)).unsafeRunSync().hits.map(_.id)
      assertEquals(read(), Nil)
      old.unit { u => u.setAdmissionMembership(account, group, true); u.setAdmissionMembership(reader, group, true) }.unsafeRunSync()
      assertEquals(read(), List(source))
      old.unit(_.setAdmissionEnabled(reader, false)).unsafeRunSync()
      assertEquals(read(), Nil)
      assertEquals(intercept[RetrievalError](old.read(_.search(q, None)).unsafeRunSync()).code, "config")
    } })
  }

  store.test("an exact description page fits; a larger page leaves the prefix unchanged") { db =>
    val staged = new ClickHouseRetrieval("bounds", None, 1, None, RetrievalLayout.Manifest)
    val at = ManifestWire.PairPagePairs
    val values = Vector.tabulate(at + 1)(n => ProjectionAttribute(ControlledFixtures.field, AttributeValue(ManifestWire.digit(n))))
    run(Engines.engine(db, Engines.Units).evalTap(_.createTables(staged.tables)).use { engine => IO.blocking {
      val store = staged.units(engine)
      val token = store.unit { u =>
        val life = u.createIncarnation(source, Incarnation.Initial)(true)
        u.beginDescription(DescriptionSpec(source, life, DescriptionTarget.Install("next", None, Set.empty), "pairs", metadata, values.size))
      }.unsafeRunSync()
      def append(first: Int, pairs: Vector[ProjectionAttribute]): Int = store.unit(_.appendDescription(token, first, pairs)).unsafeRunSync()
      val error = intercept[RetrievalError](append(0, values))
      assertEquals(error.reason, Some(UnavailableReason.CapacityExceeded))
      assertEquals(append(0, values.take(at)), at)
      assertEquals(append(at, values.drop(at)), values.size)
    } })
  }
}
