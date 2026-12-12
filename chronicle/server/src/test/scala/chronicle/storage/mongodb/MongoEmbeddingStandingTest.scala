package chronicle.storage.mongodb

import chronicle.*
import chronicle.api.IngestReceipt
import java.util.UUID
import ponygirls.auth.{IndexingChoice, IndexingService}
import ponygirls.auth.mongodb.MongoAccounts
import ponygirls.mongodb.{Doc, Query}

final class MongoEmbeddingStandingTest extends EmbeddingStandingContract(MongoAdapter) {
  private def mongo(store: ContractStore): MongoStorage = store.archive.asInstanceOf[MongoStorage]
  protected def standing(store: ContractStore): EmbeddingStanding = mongo(store).embeddingStanding
  protected def unknownPublication(store: ContractStore, session: IngestReceipt, owner: String): Unit = {
    val storage = mongo(store)
    val generation = storage.session(owner, session.sessionId).view.generationId.get
    storage.writing { unit =>
      assert(GenerationDocs.collection.in(unit).update(Query.id(generation.toString).filter,
        Doc("$set" -> Doc("profile" -> Doc.text(unknownProfile)))))
    }
  }
  import ArchiveStateFixtures.{answered, question, revision, source}
  import EmbeddingStanding.{Archive, Visible}

  private def published(storage: MongoStorage, config: Config, owner: String): (IngestReceipt, chronicle.api.SourceIdentity) = {
    val identity = source()
    val made = storage.ingest(owner, revision(identity, 0, question))
    val claim = storage.claim(Set(config.profile), ClaimScope.Owner(owner), 300).get
    assertEquals(claim.jobId, made.jobId)
    assert(storage.publishProblems(claim, ProblemsPublication.rows(ProblemPublicationFixtures.oneProblem(claim))))
    made -> identity
  }
  private def indexing(storage: MongoStorage, config: Config, owner: String, choice: IndexingChoice): Unit = storage.accounts.write { unit =>
    unit.accounts.indexing(IndexingService.Chronicle, config.indexingPolicy).setChoice(owner, choice)
    ()
  }
  private def share(storage: MongoStorage, owner: String, readers: String*): Unit = {
    val group = UUID.randomUUID()
    val invitations = readers.map(reader => reader -> UUID.randomUUID())
    storage.mutations.mutate(owner) { unit =>
      unit.created(group, "Standing group")
      invitations.foreach((reader, invite) => unit.invited(invite, group, reader))
    }
    invitations.foreach((reader, invite) => storage.mutations.mutate(reader)(_.accepted(invite, group)))
  }
  private def assembly(storage: MongoStorage, config: Config, bounds: MongoStandingRows.Bounds): MongoEmbeddingStanding = {
    val prefs = MongoAccounts.preferenceDocuments(IndexingService.Chronicle, config.indexingPolicy)
    val timing = ModelsTiming.production
    new MongoEmbeddingStanding(storage, IndexProfileCatalog.current(config).preferred, prefs, timing.probeDeadline, timing.readDeadline, bounds, _ => ())
  }

  test("joined standing refuses delivery after consent went off and back on on another handle") { MongoFixture { fixture =>
    val config = Fixtures.config()
    val joined = new MongoSearchAdmissionFixture(fixture, (_, _) => ())
    val reader = joined.handle(config)
    val writer = joined.independent(config)
    joined.start(reader, config, _ => ())
    published(reader, config, "a")
    val port = reader.embeddingStanding
    val units = joined.search(reader)
    val one = Visible(false, EmbeddingProgress(1, 0, 0))
    Seq(false, true).foreach { restore =>
      var folded = false
      val denied = intercept[DomainError] {
        joined.beforeFence {
          units.readJoined { (native, _, _, _) =>
            val result = port.on(native).visible("a")
            assertEquals(result, one)
            folded = true
            result
          }
        } { () =>
          assert(folded)
          val (_, committed) = UploadHooks.started("mongo-standing-consent-change") {
            indexing(writer, config, "a", IndexingChoice.Disable)
            if (restore) indexing(writer, config, "a", IndexingChoice.Enable)
          }
          UploadHooks.outcome(committed)
        }
      }
      assertEquals(denied.code, "unavailable")
      assertEquals(port.visible("a"), if (restore) one else Visible(false, EmbeddingProgress(0, 0, 0)))
      if (!restore) indexing(writer, config, "a", IndexingChoice.Enable)
    }
  }}

  test("overlapping memberships admit enabled direct peers only, through the last page") { MongoFixture { fixture =>
    val base = Fixtures.config()
    val template = base.users.head
    val config = base.copy(users = base.users ++ List("d", "e").map(id => template.copy(id = id, login = id)))
    val storage = fixture.storage(config)
    storage.start(ArchiveDeclaration.of(config, IndexProfileCatalog.current(config)), _ => ())
    val port = assembly(storage, config, MongoStandingRows.production.copy(page = 2))
    share(storage, "b", "a", "d", "e")
    share(storage, "b", "a")
    share(storage, "c", "b")
    published(storage, config, "a")
    val live = Vector.fill(3)(published(storage, config, "b")._1)
    val purge = published(storage, config, "b")._1
    val indirect = published(storage, config, "c")._1
    val disabled = published(storage, config, "d")._1
    val optedOut = published(storage, config, "e")._1
    storage.writing(Users.enable(_, "d", false))
    indexing(storage, config, "e", IndexingChoice.Disable)
    storage.mutations.mutate("b")(unit => assert(unit.purge(purge.sessionId)))
    assertEquals(port.visible("a"), Visible(false, EmbeddingProgress(4, 0, 0)))
    assertEquals(port.archive, Archive(EmbeddingProgress(5, 0, 0), EmbeddingProgress(5, 0, 0)))
    live.foreach(made => assertEquals(port.status("a", made.sessionId), ArchiveStatus.Complete))
    Vector(purge, indirect, disabled).foreach(made => assertEquals(intercept[DomainError](port.status("a", made.sessionId)).code, "not-found"))
    assertEquals(port.status("a", optedOut.sessionId), ArchiveStatus.Complete)
  }}

  test("flat standing counts its own pieces while a newer head and another generation are unselected") { MongoFixture { fixture =>
    val config = Fixtures.config()
    val storage = fixture.storage(config)
    storage.start(ArchiveDeclaration.of(config, IndexProfileCatalog.current(config)), _ => ())
    val (made, identity) = published(storage, config, "a")
    val pin = storage.session("a", made.sessionId).view
    val selected = pin.generationId.get
    val actualPieces = storage.pageChunks("a", made.sessionId, 0, 8, Some(pin)).chunks.size.toLong
    assert(actualPieces > 0L)
    storage.writing { unit =>
      val old = GenerationDocs.generation(GenerationDocs.collection.in(unit).get(selected.toString).get)
      assert(GenerationDocs.collection.in(unit).update(Query.id(selected.toString).filter,
        Doc("$set" -> Doc("version" -> org.bson.BsonNull.VALUE, "lineage" -> org.bson.BsonNull.VALUE))))
      Sources.publish(unit, made.sessionId, Some(PublishedGeneration.Flat(selected, old.revision)))
    }
    val port = storage.embeddingStanding
    val expected = Archive(EmbeddingProgress(1, 0, 0), EmbeddingProgress(actualPieces, 0, 0))
    assertEquals(port.archive, expected)
    val next = storage.ingest("a", revision(identity, 1, answered))
    val claim = storage.claim(Set(config.profile), ClaimScope.Owner("a"), 300).get
    assertEquals(claim.jobId, next.jobId)
    storage.writing { unit =>
      val staged = UUID.randomUUID()
      GenerationDocs.insert(unit, StoredGeneration(staged, made.sessionId, unknownProfile, GenerationRows.formats.head, staged,
        claim.runId, claim.jobId, claim.revision, 0, 99, None, None, retired = false, None), None)
    }
    assertEquals(storage.session("a", made.sessionId).view, pin)
    assertEquals(port.archive, expected)
    assertEquals(port.visible("a"), Visible(false, expected.sessions))
    assertEquals(port.status("a", made.sessionId), ArchiveStatus.Running)
  }}

  test("standing refuses a selected flat generation that holds a foreign publication's rows") { MongoFixture { fixture =>
    val config = Fixtures.config()
    val storage = fixture.storage(config)
    storage.start(ArchiveDeclaration.of(config, IndexProfileCatalog.current(config)), _ => ())
    val (foreign, _) = published(storage, config, "b")
    val foreignPin = storage.session("b", foreign.sessionId).view.generationId.get
    val own = storage.ingest("a", revision(source(), 0, question))
    val claim = storage.claim(Set(config.profile), ClaimScope.Owner("a"), 300).get
    val port = storage.embeddingStanding
    val foreignRoot = Runs.root(foreignPin)
    def read(run: => Any): Either[(StorageFailureClass, Option[String]), Any] = try Right(run) catch {
      case failure: StorageFailure => Left(failure.failureClass -> failure.state)
    }
    def reject(holds: UUID => Held): Unit = {
      val selected = UUID.randomUUID()
      storage.writing { unit =>
        GenerationDocs.insert(unit, StoredGeneration(selected, own.sessionId, claim.profile, GenerationRows.formats.head,
          None, Some(claim.runId), None, claim.revision, 1, 3, None, None, retired = false, Some(holds(selected))), None)
        Sources.publish(unit, own.sessionId, Some(PublishedGeneration.Flat(selected, claim.revision)))
      }
      assertEquals(intercept[DomainError](storage.passages("a", own.sessionId, 0, 1, None)).code, "not-found")
      val refused = Left(StorageFailureClass.Fault -> Some("stored-row"))
      assertEquals((read(port.visible("a")), read(port.archive)), (refused, refused))
    }
    reject(_ => foreignRoot)
    reject { id =>
      val root = Runs.root(id)
      root.copy(span = root.span ++ foreignRoot.span)
    }
  }}

  test("indexed bounded folds count late rows, reject the first nonfit, and may stop on a pending witness") { MongoFixture { fixture =>
    val plant = new MongoStandingPlant(fixture)
    val log = new StatementLog(fixture)
    val page = 5
    val bounds = MongoStandingRows.production.copy(page = page)
    var cost = MongoStandingRows.Cost(0L, 0L)
    val broad = plant.measured(bounds, cost = _)
    plant.setHeads(20)
    val at = plant.stateHead
    try {
      val trace = log.during {
        assertEquals(broad.visible("a"), Visible(false, EmbeddingProgress(5, 0, 9)))
        assertEquals(broad.archive, Archive(EmbeddingProgress(5, 0, 9), EmbeddingProgress(9, 0, 50)))
        assert(!broad.rebuilding)
      }
      val sourceRows = trace.filter(_.collection == Sources.collection.name)
      assert(sourceRows.size > 3 && sourceRows.forall(!_.scanned))
      assertEquals(sourceRows.map(_.documents).sum, 60L)
      val jobRows = trace.filter(_.collection == JobDocs.collection.name)
      assert(jobRows.nonEmpty && jobRows.forall(!_.scanned))
      assertEquals(jobRows.map(_.documents).sum, 12L)
      assert(jobRows.map(_.keys).sum <= 30L, jobRows.mkString("\n"))
      assertEquals(plant.stateHead, at)

      val fit = bounds.copy(probesAndRows = cost.work.toInt, bsonBytes = cost.bson)
      val tight = plant.measured(fit, _ => ())
      assert(!tight.rebuilding)
      def refusal(run: => Any, reason: String): Unit = {
        val denied = intercept[StorageFailure](run)
        assertEquals((denied.failureClass, denied.state), (StorageFailureClass.UnitTooLarge, Some(reason)))
      }
      // A late publishable head is behind two pages. Its Queued job becomes a real pending witness.
      plant.pending(12, true)
      assert(tight.rebuilding)
      plant.pending(12, false)
      refusal(plant.measured(fit.copy(bsonBytes = fit.bsonBytes - 1), _ => ()).rebuilding, "standing-bson")
      plant.setHeads(21)
      refusal(plant.measured(fit.copy(bsonBytes = bounds.bsonBytes), _ => ()).rebuilding, "standing-keys")
      plant.pending(4, true)
      val before = plant.stateHead
      assert(tight.rebuilding)
      assertEquals(broad.status("a", plant.session(4)), ArchiveStatus.Queued)
      assertEquals(plant.stateHead, before)
    } finally log.close()
  }}

  protected def snapshotStore(run: SnapshotStore => Unit): Unit = MongoFixture { fixture =>
    val config = Fixtures.config()
    val joined = new MongoSearchAdmissionFixture(fixture, (_, _) => ())
    val reader = joined.handle(config)
    val writer = joined.independent(config)
    joined.start(reader, config, _ => ())
    val port = reader.embeddingStanding
    run(new SnapshotStore {
      def archive: SessionArchive = reader
      def profile: String = config.profile
      def mutations: OwnerMutations = writer.mutations
      def standing: EmbeddingStanding = port
      def during[A](read: EmbeddingStanding => A)(change: => Unit): A = joined.search(reader).readJoined { (native, _, _, _) =>
        val (_, committed) = UploadHooks.started("mongo-standing-group-change")(change)
        UploadHooks.outcome(committed)
        // readJoined pinned its snapshot before entering this callback. This is the first standing evaluation in it.
        read(port.on(native))
      }
    })
  }
}
