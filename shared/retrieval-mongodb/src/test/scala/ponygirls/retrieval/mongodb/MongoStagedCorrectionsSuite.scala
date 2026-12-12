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

  for (shape <- Vector("predecessor", "queue", "checkpoint")) database.test(s"Manifest backlog refuses the $shape layout without binding or mutation") { db =>
    val store = db.store()
    MongoRetrieval.prepare(store)
    val staged = new MongoRetrieval("backlog", None, CandidatePolicy.candidatesPerLeg, None, RetrievalLimits.production, RetrievalLayout.Manifest)
    import MongoRetrieval.{Layouts, Staged}
    import StagedDocuments.row
    val keys = new StagedKeys(staged.ns)
    val rule = StagedView.layoutRule(staged.ns)
    store.write { w =>
      w.admit(1L, 1L)
      shape match {
        case "predecessor" => w.in(Layouts).put(rule.clone().append("retrievalLayout", Doc.text("manifest")))
        case "queue" => w.in(Staged).put(row(keys.stageWork("old")))
        case "checkpoint" => w.in(Staged).put(row(keys.checkpoint))
      }
    }
    def contents = (store.read(_.head), db.rows(Layouts), db.rows(Staged), db.rows(MongoRetrieval.AdmissionAccounts))
    val before = contents
    assertEquals(intercept[RetrievalError](store.read(r => staged.reads(r).collectionBacklog)).code, "config")
    assertEquals(intercept[RetrievalError](store.write(w => staged.on(w).createIncarnation(Source, Incarnation.Initial)(true))).code, "config")
    var caught = false
    assertEquals(intercept[RetrievalError] {
      store.write { w => MongoRetrieval.joint(w, Vector(staged)) { views =>
        val u = views.head
        u.setAdmissionEnabled("reader", true)
        assertEquals(intercept[RetrievalError](u.collectionBacklog).code, "config")
        caught = true
      } }
    }.code, "config")
    assert(caught)
    assertEquals(contents, before)
  }

  database.test("Manifest backlog sees joint queue inserts and deletes without changing a pinned read") { db =>
    val store = db.store()
    MongoRetrieval.prepare(store)
    val staged = new MongoRetrieval("backlog", None, CandidatePolicy.candidatesPerLeg, None, RetrievalLimits.production, RetrievalLayout.Manifest)
    def unit[A](f: (RetrievalUnit, java.time.Instant) => A): A = store.write { w =>
      MongoRetrieval.joint(w, Vector(staged))(views => f(views.head, w.now))
    }
    def read[A](f: RetrievalReads => A): A = store.read(r => f(staged.reads(r)))
    val idle = CollectionBacklog(0L, None, None)
    val other = "another-source"
    val (first, second) = unit { (u, _) =>
      u.createIncarnation(Source, Incarnation.Initial)(true) -> u.createIncarnation(other, Incarnation.Initial)(true)
    }
    val before = unit { (u, at) =>
      u.purgeManifest(Source, first)
      val backlog = CollectionBacklog(1L, Some(at), Some(at))
      assertEquals(u.collectionBacklog, backlog)
      backlog
    }
    def drain(u: RetrievalUnit, pending: CollectionBacklog): Unit = {
      var cursor = u.collectionCheckpoint
      Iterator.range(0, 16).takeWhile(_ => u.collectionBacklog.items > 0L).foreach { _ =>
        val step = u.collectManifest(cursor)
        assert(step.progressed)
        val remaining = u.collectionBacklog
        assert(remaining == idle || remaining == pending)
        assertEquals(u.collectManifest(cursor), step)
        assertEquals(u.collectionBacklog, remaining)
        cursor = step.next
      }
      assertEquals(u.collectionBacklog, idle)
    }
    db.store().read { w =>
      val pinned = staged.reads(w)
      assertEquals(pinned.collectionBacklog, before)
      unit((u, _) => drain(u, before))
      unit { (u, at) =>
        u.purgeManifest(other, second)
        val pending = CollectionBacklog(1L, Some(at), Some(at))
        assertEquals(u.collectionBacklog, pending)
        drain(u, pending)
      }
      assertEquals(pinned.collectionBacklog, before)
    }
    assertEquals(read(_.collectionBacklog), idle)
  }

  database.test("Manifest backlog gives replaced metadata and a writer last-unpin fresh origins") { db =>
    val store = db.store()
    MongoRetrieval.prepare(store)
    val staged = new MongoRetrieval("backlog", None, CandidatePolicy.candidatesPerLeg, None, RetrievalLimits.production, RetrievalLayout.Manifest)
    def unit[A](f: (RetrievalUnit, java.time.Instant) => A): A = store.write { w =>
      MongoRetrieval.joint(w, Vector(staged))(views => f(views.head, w.now))
    }
    def read[A](f: RetrievalReads => A): A = store.read(r => f(staged.reads(r)))
    val authority = ManifestAuthority("writer", None)
    val empty = StageProgress.Empty
    val idle = CollectionBacklog(0L, None, None)
    val life = unit((u, _) => u.createIncarnation(Source, Incarnation.Initial)(true))
    val offered = ManifestDescription(Vector.empty, Set.empty, eligible = true, archived = false, None)
    def prepare(version: String, expected: Option[ManifestHead], parent: Option[ManifestPin]): StageToken = unit { (u, _) =>
      val d = u.beginDescription(DescriptionSpec(Source, life, DescriptionTarget.Install(version, expected, Set.empty), version, offered, 0))
      u.beginStage(StageSpec(Source, life, version, expected, authority, LexicalRule.id, ManifestMode.WordsOnly, 0, d,
        Set.empty, None, parent, empty.digest, None))(Some(authority))
    }
    def seal(u: RetrievalUnit, token: StageToken): Unit = assert(u.sealStage(token, empty, 0)(Some(authority)).sealedVersion)
    def publish(token: StageToken): ManifestHead = unit { (u, _) =>
      seal(u, token)
      u.installStage(token)(Some(authority))
      u.manifestHead(Source).get
    }
    def drain(): Unit = {
      Iterator.range(0, 16).takeWhile(_ => read(_.collectionBacklog).items > 0L).foreach { _ =>
        assert(unit((u, _) => u.collectManifest(u.collectionCheckpoint)).progressed)
      }
      assertEquals(read(_.collectionBacklog), idle)
    }
    val parent = publish(prepare("parent", None, None))
    val child = prepare("child", Some(parent), Some(parent.pin))
    val winner = publish(prepare("winner", Some(parent), None))
    assertEquals(read(_.collectionBacklog).items, 1L) // the pinned parent is not queued yet
    val retiredAt = read(_.collectionBacklog).oldest.get
    // Leave no other retirement that could determine the minimum instead of the metadata check.
    drain()
    assert(!MongoStagedFixture.storeTime(store).isBefore(retiredAt))
    val edited = unit { (u, at) =>
      u.describeManifest(Source, winner, offered.copy(audience = Set("reader")))
      assertEquals(u.collectionBacklog, CollectionBacklog(1L, Some(at), None))
      at
    }
    assert(edited.isAfter(retiredAt))
    drain()
    val refresh = unit { (u, _) =>
      val current = u.manifestHead(Source).get
      u.beginDescription(DescriptionSpec(Source, life, DescriptionTarget.Refresh(current), "refresh", offered, 0))
    }
    assert(!MongoStagedFixture.storeTime(store).isBefore(edited))
    val applied = unit { (u, at) =>
      val head = u.applyDescription(refresh)
      assertEquals(u.collectionBacklog, CollectionBacklog(1L, Some(at), None))
      assertEquals(u.applyDescription(refresh), head)
      assertEquals(u.collectionBacklog, CollectionBacklog(1L, Some(at), None))
      at
    }
    assert(applied.isAfter(edited))
    drain()
    assert(!MongoStagedFixture.storeTime(store).isBefore(applied))
    val unpinned = unit { (u, at) =>
      seal(u, child)
      assertEquals(u.collectionBacklog, CollectionBacklog(1L, Some(at), None))
      at
    }
    assert(unpinned.isAfter(applied))
    assertEquals(read(_.collectionBacklog), CollectionBacklog(1L, Some(unpinned), None))
    drain()
  }

  database.test("Manifest backlog distinguishes epoch zero from a malformed origin") { db =>
    val store = db.store()
    MongoRetrieval.prepare(store)
    val staged = new MongoRetrieval("backlog", None, CandidatePolicy.candidatesPerLeg, None, RetrievalLimits.production, RetrievalLayout.Manifest)
    val keys = new StagedKeys(staged.ns)
    store.write(w => staged.on(w).createIncarnation(Source, Incarnation.Initial)(true))
    def seed(key: String, fields: (String, org.bson.BsonValue)*): Unit = store.write { w =>
      w.admit(1L, 1L)
      w.in(MongoRetrieval.Staged).put(StagedDocuments.row(key, fields*))
    }
    val valid = keys.stageWork("valid")
    seed(valid, WorkOrigin.Time -> Doc.long(0L), WorkOrigin.Purge -> Doc.flag(true))
    def backlog = store.read(r => staged.reads(r).collectionBacklog)
    val epoch = Some(java.time.Instant.EPOCH)
    assertEquals(backlog, CollectionBacklog(1L, epoch, epoch))
    seed(keys.stageWork("broken"), WorkOrigin.Purge -> Doc.flag(false))
    val refused = intercept[ponygirls.mongodb.MongoFailure](backlog)
    assertEquals(refused.kind, ponygirls.mongodb.MongoFailure.Kind.StoredRow)
  }
}
