package ponygirls.retrieval.mongodb

import ponygirls.mongodb.{Doc, ServerSuite, TestDatabase}
import ponygirls.retrieval.*
import ponygirls.retrieval.contract.ControlledFixtures.query
import ponygirls.retrieval.lexical.LexicalRule
import ponygirls.storage.{StorageFailure, StorageFailureClass}
import scala.concurrent.duration.*

final class MongoStagedCorrectionsSuite extends ServerSuite {
  private val Source = "session"
  private val Version = "ingest-1"
  private val Name = AttributeKey.parse("name")
  private val Tag = AttributeKey.parse("tag")
  private val Alice = AttributeValue("Alice")
  private val Red = AttributeValue("red")
  private val Names = query(RetrievalMode.Lexical).scope.copy(filters = Vector(AttributeFilter.Equal(Tag, Red)))
  private val Incomplete = Left("unavailable" -> Some(UnavailableReason.Incomplete))
  private def checkMissingPage[A](db: TestDatabase, read: (RetrievalReads, ValuesBudget) => List[A], answer: List[A], bytes: Long): Unit = {
    val store = db.store()
    MongoRetrieval.prepare(store)
    val index = new MongoRetrieval("metadata-coverage", None, CandidatePolicy.candidatesPerLeg, None, RetrievalLimits.production, RetrievalLayout.Manifest)
    val authority = ManifestAuthority("writer", None)
    val head = store.write { unit =>
      val view = index.on(unit)
      val incarnation = view.createIncarnation(Source, Incarnation.Initial)(true)
      val draft = view.beginDescription(DescriptionSpec(Source, incarnation, DescriptionTarget.Install(Version, None, Set.empty), "prepare",
        ManifestDescription(Vector.empty, Set("reader"), true, false, None), 2))
      view.appendDescription(draft, 0, Vector(ProjectionAttribute(Name, Alice)))
      view.appendDescription(draft, 1, Vector(ProjectionAttribute(Tag, Red)))
      val stage = view.beginStage(StageSpec(Source, incarnation, Version, None, authority, LexicalRule.id, ManifestMode.WordsOnly, 0, draft,
        Set.empty, None, None, StageProgress.Empty.digest, None))(Some(authority))
      val first = view.sealStage(stage, StageProgress.Empty, 0)(Some(authority))
      assert(view.sealStage(stage, StageProgress.Empty, first.checked)(Some(authority)).sealedVersion)
      view.installStage(stage)(Some(authority))
      view.manifestHead(Source).get
    }
    def observe(): (Either[(String, Option[UnavailableReason]), List[A]], Vector[Long]) = {
      var charged = Vector.empty[Long]
      val budget = ValuesBudget.Admitted(15.seconds, cost => charged :+= cost)
      val result = try Right(store.read(unit => read(index.reads(unit), budget))) catch {
        case error: RetrievalError => Left(error.code -> error.reason)
      }
      result -> charged
    }
    assertEquals(observe(), (Right(answer), Vector(bytes)))
    store.write { unit =>
      val keys = new StagedKeys(index.ns)
      unit.admit(1L, 1L)
      assert(unit.in(MongoRetrieval.Staged).delete(keys.page(head.metadataRevision, 1)))
    }
    assertEquals(observe(), (Incomplete, Vector.empty))
  }
  database.test("Manifest values refuses a missing filter page before charging") { db =>
    checkMissingPage(db, (reads, budget) => reads.values(ValuesQuery(Names, ValueCorpus.Heads, Name, ValueOrder.ByValue, None, None, 1, budget)),
      List(ValueCount(Alice, 1L)), ValueCount.bytes(Alice, 1L))
  }
  database.test("Manifest facets refuses a missing filter page before charging") { db =>
    checkMissingPage(db, (reads, budget) => reads.facets(FacetsQuery(Names, ValueCorpus.Publications, Vector(FacetField(5, Name, 1)), budget)),
      List(FacetValueCount(5, 1, Alice, 1L)), FacetValueCount.bytes(5, 1, Alice, 1L))
  }
  database.test("admission facts have one declaration, refusal and insert through either layout") { db =>
    val store = db.store()
    MongoRetrieval.prepare(store)
    val layouts = Vector(RetrievalLayout.Direct, RetrievalLayout.Manifest)
    val operations = Vector[(Long, RetrievalUnit => Unit)](1L -> (_.setAdmissionEnabled("reader", true)),
      2L -> (_.setAdmissionMembership("reader", "group", true)))
    def index(layout: RetrievalLayout, limits: RetrievalLimits): MongoRetrieval =
      new MongoRetrieval(if (layout == RetrievalLayout.Direct) "direct-facts" else "staged-facts", None, CandidatePolicy.candidatesPerLeg, None, limits, layout)
    def held = (db.rows(MongoRetrieval.AdmissionAccounts), db.rows(MongoRetrieval.AdmissionEdges), store.read(_.head))
    val before = held
    layouts.foreach { layout =>
      val tiny = index(layout, RetrievalLimits.production.copy(unitBytes = 1))
      operations.foreach { (_, write) =>
        val refused = intercept[StorageFailure](store.write(unit => write(tiny.on(unit))))
        assertEquals(refused.failureClass, StorageFailureClass.UnitTooLarge)
        assertEquals(held, before)
      }
    }
    val tiny = index(RetrievalLayout.Manifest, RetrievalLimits.production.copy(unitBytes = 1))
    assertEquals(intercept[StorageFailure] {
      store.write { unit => MongoRetrieval.joint(unit, Vector(tiny)) { views =>
        intercept[StorageFailure](views.head.setAdmissionEnabled("reader", true))
        assert(!unit.wrote)
      } }
    }.failureClass, StorageFailureClass.UnitTooLarge)
    assertEquals(held, before)

    def commands = Vector("find", "insert", "update").map(db.ran)
    operations.foreach { (entries, write) =>
      val outcomes = layouts.map { layout =>
        val adapter = index(layout, RetrievalLimits.production)
        val before = commands
        val (counts, bytes) = store.write { unit =>
          write(adapter.on(unit))
          UnitCounts.written(unit) -> UnitCounts.bytes(unit)
        }
        val sent = commands.zip(before).map(_ - _)
        assertEquals(counts, 1L -> entries)
        assertEquals(sent, Vector(1L, 1L, 0L))
        bytes
      }
      assertEquals(outcomes.head, outcomes.last)
    }
  }
}
