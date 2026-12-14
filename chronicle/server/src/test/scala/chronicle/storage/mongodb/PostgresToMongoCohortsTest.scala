package chronicle.storage.mongodb

import cats.effect.{IO, Resource}
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import chronicle.{Fixtures as Product, Wire as ProductWire, *}
import chronicle.api.{ClientEnvelope, LoginRequest, Operation, OwnerReindexResult, Result}
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import chronicle.storage.transfer.{Fixtures as F, TransferPairSupport as Pair}
import java.nio.file.{Files, Path}
import java.util.UUID
import ponygirls.auth.IndexingService
import ponygirls.auth.mongodb.MongoAccounts
import ponygirls.mongodb.{Doc, ServerSuite}
import scala.jdk.CollectionConverters.*
import scala.util.Using

/** A declared slice of the real prepared PostgreSQL export; uninstalled families are not part of this fixture's seal. */
final class PostgresToMongoCohortsTest extends ServerSuite {
  import Pair.{Single, Wide}

  private val kinds = Kind.values.toVector.filter(k =>
    Pair.Authority.contains(k) || k.family == Family.Registry || MongoTransferArchiveImport.kinds(k) ||
      MongoTransferWorkImport.Supported(k) || k == Kind.AdmissionAccount || k == Kind.AdmissionMember ||
      // The default entrance also installs the metadata heads: its coverage needs each live source's expectation.
      MongoTransferSearchHeadsRows.kinds(k))

  private def directory: Resource[IO, Path] = Resource.make(IO.blocking(Files.createTempDirectory("chronicle-cohort-pair"))) { p =>
    IO.blocking(Using.resource(Files.walk(p))(_.iterator().asScala.toVector.reverse.foreach(Files.delete)))
  }
  private def collect(read: PostgresTransferPreparation, kind: Kind, bounds: Bounds): IO[Vector[Record]] = {
    def loop(at: Option[Cursor], acc: Vector[Record], left: Int): IO[Vector[Record]] = IO.defer {
      if (left <= 0) throw TransferFailure(Refusal.Limit, Some(kind))
      read.page(kind, at, bounds).flatMap { page =>
        page.check(kind, at, ExportWitness.Source(read.frozen).snapshot, bounds)
        val all = acc ++ page.records
        page.next.fold(IO.pure(all))(next => loop(Some(next), all, left - 1))
      }
    }
    loop(None, Vector.empty, 128)
  }

  database.test("real PostgreSQL rebuild and mass-renewal history transfer through the default entrance and continue under MongoDB publication") { mongo =>
    MongoTransferRegistryImportFixtures.timed("PostgreSQL paired cohorts") {
      Pair.postgres { config => Pair.started(config) { db =>
        val owner = "a"
        val auth = new Auth(db, config)
        val signed = Product.signIn(auth, LoginRequest(owner, "synthetic"))._2
        val actor = auth.browser(signed)
        val reader = auth.browser(Product.signIn(auth, LoginRequest("b", "synthetic"))._2)
        def share(who: Identity, operation: Operation): UUID =
          auth.mutate(who, ClientEnvelope(UUID.randomUUID(), operation)).asInstanceOf[Result.Mutation].receipt.entityId.get
        val group = share(actor, Operation.CreateGroup("imported cohort readers"))
        val invite = share(actor, Operation.Invite(group, reader.user.id))
        auth.mutate(reader, ClientEnvelope(UUID.randomUUID(), Operation.AcceptInvite(invite, true)))

        val archive = new PostgresArchive(db, config, RevisionLayoutPolicy.Epochs)
        val identity = UploadFixtures.source()
        val first = UploadFixtures.header(1) ++ UploadFixtures.pi("first", "s", "user", "cohort source", 1)
        val second = first ++ UploadFixtures.pi("second", "first", "assistant", "a later revision", 2)
        val third = second ++ UploadFixtures.pi("third", "second", "user", "a subsequent publication", 3)
        val made = archive.ingest(owner, UploadFixtures.request(identity, 0, first))
        def claimPg(): Claim = archive.claim(archive.knownProfiles, ClaimScope.Owner(owner), 300).get
        val invalidated = claimPg()
        val reindex = new PostgresOwnerReindex(db)
        val plan = reindex.preview(owner)
        val rebuildId = UUID.randomUUID()
        val receipt = reindex(owner, rebuildId, plan.targetProfile, plan.selectionHash, true)
        val rebuilt = claimPg()
        assertNotEquals(rebuilt.runId, invalidated.runId)
        archive.fail(rebuilt, UnmatchedDecision.code, IndexingStage.Annotation)
        val massPlan = new PostgresOwnerMutations(new PostgresAccountUnits(db)).massRetryPlan(owner)(_ => ())
        val massId = UUID.randomUUID()
        val massEnvelope = ClientEnvelope(massId, Operation.ApplyMassRetry(massPlan.targetProfile, massPlan.selectionHash, true))
        val massResult = auth.mutate(actor, massEnvelope).asInstanceOf[Result.MassRetried]
        assertEquals(massResult.result.counts.renewed, 1L)
        val renewed = claimPg()
        assertNotEquals(renewed.runId, rebuilt.runId)
        archive.fail(renewed, "model-http", IndexingStage.Embedding)
        val before = Vector(rebuildId, massId).map(reindex.status(owner, _))

        def request(profile: String, hash: String, result: OwnerReindexResult): Record.CohortRequest = {
          val created = db.transaction(c => Sql.one(c,
            "SELECT created_at FROM ch_reindex_requests WHERE owner=? AND request_id=?", owner, result.requestId)(_.getTimestamp(1).toInstant).get)
          Record.CohortRequest(owner, result.requestId, profile, hash, Value.SemanticJson(ProductWire.encode(OwnerReindexResult.codecJson, result)), created)
        }
        val expectedRequests = Vector(
          request(plan.targetProfile, plan.selectionHash, OwnerReindexResult(rebuildId, receipt.targetProfile, receipt.heads, receipt.queued,
            receipt.alreadyCurrent, receipt.invalidatedClaims)),
          request(massPlan.targetProfile, massPlan.selectionHash, OwnerReindexResult(massId, massPlan.targetProfile,
            massResult.result.counts.renewed, massResult.result.counts.renewed, 0L, 0L)))
        val expectedMembers = Vector(rebuildId -> rebuilt, massId -> renewed).map { (id, claim) =>
          Record.CohortMember(owner, id, made.sessionId, made.revision, Run(claim.jobId, claim.runId), claim.targetEpoch, None, None, None)
        }
        val inputs = Pair.inputs(config, db)
        val b = inputs.binding
        val deployment = MongoTransfer.Deployment(Set(PostgresLifecycle.searchFillSchema._2), b.deployment, b.accountKeyIdentity,
          b.adoption, b.policy, inputs.declaration.users, inputs.keyId, config.indexingPolicy.defaultEnabled, inputs.declaration.profiles)
        val fence = new PostgresTransferFence(db, b)
        val open = MongoTransfer.open(mongo.endpoint, ServerSuite.Limits, deployment, Wide)
        val prepared = for {
          path <- directory
          t <- open
          target <- Resource.eval(Pair.pristine(t))
          frozen <- Resource.eval(fence.freeze(FreezeRequest(FreezeId(UUID.randomUUID()), target.head.target, Placement.Store)))
          read <- PostgresTransferPreparation.open(fence, frozen, path, db.profiles, config.indexingPolicy.defaultEnabled, None)
        } yield (t, read)
        prepared.use { (target, read) => for {
          _ <- read.prepareForSeal(Wide, Single)
          small <- kinds.traverse(k => collect(read, k, Single).map(k -> _)).map(_.toMap)
          wide <- kinds.traverse(k => collect(read, k, Wide).map(k -> _)).map(_.toMap)
          _ <- IO {
            import MongoTransferRegistryImportFixtures.frames
            assertEquals(small.view.mapValues(frames).toMap, wide.view.mapValues(frames).toMap)
            assertEquals(frames(small(Kind.CohortRequest)), frames(expectedRequests))
            assertEquals(frames(small(Kind.CohortMember)), frames(expectedMembers))
            Vector(SessionProjection.headsNamespace, SessionProjection.piecesNamespace).foreach { namespace =>
              assert(small(Kind.AdmissionAccount).contains(Record.AdmissionAccount(namespace, owner)))
              assert(small(Kind.AdmissionMember).contains(Record.AdmissionMember(namespace, reader.user.id, group.toString)))
            }
          }
          source = F.frozenSlice(read.frozen, small, read.page, read.requireUnchanged)
          manifest <- source.exporting(Wide)(ExportView.scan(_, Wide))
          slice = Pair.Slice(source, manifest, Reservation(read.frozen, manifest.root), small)
          staged <- Pair.copy(target, slice, Wide)
          _ <- Pair.fill(target, slice.reservation, Wide, staged)
          _ <- open.use { fresh => for {
            _ <- fresh.exporting(Wide)(ReadbackWitness.scan(manifest, _, Wide))
            verified <- Pair.verify(fresh, slice, Single)
            // This declared slice is not evidence to retire PostgreSQL. Only the fixture supplies this witness.
            _ <- fresh.complete(verified, Retirement(slice.reservation, verified, UUID.randomUUID()), None)
          } yield () }
          _ <- IO.blocking {
            val catalog = IndexProfileCatalog.current(config)
            def storage = new MongoStorage(mongo.store(), config, catalog, Limits.production, UnitSeam.none)
            val ordinary = storage
            ordinary.start(ArchiveDeclaration.of(config, catalog), _ => ())
            def status(s: MongoStorage) = Vector(rebuildId, massId).map(s.reindex.status(owner, _))
            assertEquals(status(ordinary), before)
            def publish(s: MongoStorage, revision: Int): UUID = {
              val claim = s.claim(s.knownProfiles, ClaimScope.Owner(owner), 300).get
              assertEquals((claim.sessionId, claim.revision), (made.sessionId, revision))
              assert(s.publishProblems(claim, CurrentIndexDatabase.publication(claim, contextOnly = true)))
              s.session(owner, made.sessionId).view.generationId.get
            }
            val newer = ordinary.ingest(owner, UploadFixtures.request(identity, made.revision, second))
            val retiredBy = publish(ordinary, newer.revision)
            val reopened = storage
            val latest = reopened.ingest(owner, UploadFixtures.request(identity, newer.revision, third))
            assertNotEquals(publish(reopened, latest.revision), retiredBy)
            val history = mongo.rows(Rebuilds.members.name).map(Rebuilds.readMember).map(m => m.request -> m).toMap
            Vector(rebuildId, massId).foreach { id =>
              val observed = MongoTransferWorkCohortsCodec.memberRecord(history(id))
              val expected = expectedMembers.collectFirst { case m: Record.CohortMember if m.request == id => m }.get
              assertEquals(observed, expected.copy(retirement = Some(retiredBy)))
            }
            assertEquals(status(reopened).map(s => (s.total, s.complete, s.superseded, s.failed, s.pending)),
              Vector.fill(2)((1L, 0L, 1L, 0L, 0L)))

            val laterProfile = IndexProfileCatalog.current(MongoTransferRegistryImportFixtures.shifted(config)).preferred.profile
            reopened.writing { unit =>
              Targets.put(unit, owner, OwnerTarget(laterProfile, renewed.targetEpoch + 1L))
              val preferences = MongoAccounts.preferenceDocuments(IndexingService.Chronicle, config.indexingPolicy)
              unit.in(preferences.collection).put(Doc("_id" -> Doc.text(preferences.prefix + preferences.key(owner)), "choice" -> Doc.flag(false),
                "override" -> Doc.optional(Option.empty[Boolean])(Doc.flag), "epoch" -> Doc.long(1L)))
            }
            val head = reopened.reading(_.head)
            assertEquals(reopened.reindex(owner, rebuildId, plan.targetProfile, plan.selectionHash, true), receipt)
            assertEquals(intercept[DomainError](reopened.reindex(owner, rebuildId, plan.targetProfile, ProductWire.hash("another selection"), true)).code, "conflict")
            assertEquals(reopened.reading(_.head), head)
            assertEquals(reopened.reindex.status(owner, rebuildId).targetProfile, plan.targetProfile)
            val replay = Auth.over(reopened.accounts, reopened.mutations, config, new JobBudget(JobLimits.production, reopened.accountClock), reopened.accountClock)
            assertEquals(replay.mutate(replay.browser(signed), massEnvelope), massResult: Result)
          }
        } yield () }.unsafeRunSync()
      } }
    }
  }
}
