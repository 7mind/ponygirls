package chronicle.storage.mongodb

import chronicle.*
import chronicle.api.*
import java.lang.management.ManagementFactory
import java.util.UUID
import ponygirls.auth.IndexingService
import ponygirls.auth.mongodb.MongoAccounts
import ponygirls.mongodb.{Doc, MongoStore, Query}

final class SearchMaintenanceMongoTest extends SearchMaintenanceContract(ManifestArchiveMongoDoorAdapter.maintenance)
  with MongoSharedDoorMeasurements

private[mongodb] trait MongoSharedDoorMeasurements extends munit.FunSuite {
  private def load: Double = ManagementFactory.getOperatingSystemMXBean.getSystemLoadAverage

  override def beforeEach(context: BeforeEach): Unit = {
    super.beforeEach(context)
    println(f"Mongo shared door start (load $load%.2f): ${context.test.name}")
  }
  override def afterEach(context: AfterEach): Unit = {
    println(f"Mongo shared door end (load $load%.2f): ${context.test.name}")
    super.afterEach(context)
  }
}

private[mongodb] object MongoMaintenancePlant {
  /** Unlike a user's redundant choice, this historical write explicitly advances the owner epoch while consent stays off. */
  def indexing(storage: MongoStorage, config: Config, owner: String, allowed: Boolean, epoch: Long): Unit =
    storage.writing { unit =>
      val service = IndexingService.Chronicle
      val policy = config.indexingPolicy
      val before = MongoAccounts.preference(unit, service, owner)
      Check(!allowed && !before.enabled(policy) && epoch > before.epoch, "test", "expected a later epoch with indexing still off")
      val prefs = MongoAccounts.preferenceDocuments(service, policy)
      unit.in(prefs.collection).put(Doc("_id" -> Doc.text(prefs.prefix + prefs.key(owner)), "choice" -> Doc.flag(allowed),
        "override" -> Doc.optional(Option.empty[Boolean])(Doc.flag), "epoch" -> Doc.long(epoch)))
      Epochs.indexingChanged(unit)
      val after = MongoAccounts.preference(unit, service, owner)
      Check(!after.enabled(policy) && after.epoch == epoch, "test", "the exact Off preference was not written")
    }

  /** A flat compatibility publication never had a lineage. Its tags live on the generation rather than in lineage counts. */
  def flat(storage: MongoStorage, claim: Claim, chunks: List[IndexedChunk]): Unit = {
    val id = UUID.randomUUID()
    val held = Runs.root(id)
    val generation = StoredGeneration(id, claim.sessionId, claim.profile, PassageFormat.ContextAwareProblems.toString,
      None, Some(claim.runId), Some(claim.jobId), claim.revision, 0, chunks.size, None, None, retired = false, Some(held))
    val tags = chunks.iterator.flatMap(_.chunk.tags).toSet
    val pointer = PublishedGeneration.Flat(id, claim.revision)
    val pieces = chunks.zipWithIndex.map { (indexed, ordinal) =>
      val piece = ProblemRows.Piece(0, ordinal, indexed.chunk, ProblemRows.Embedded.Accepted(indexed.vector), ProblemPassages.SourceSpan("", 0, 0, 0))
      PieceWrite.of(claim.owner, claim.sessionId, id, piece)
    }
    storage.writing { unit =>
      val source = Sources.get(unit, claim.sessionId).filter(s => s.owner == claim.owner && s.published.isEmpty)
        .getOrElse(throw DomainError("test", "the flat publication needs an unpublished source"))
      val job = JobDocs.get(unit, claim.jobId).filter(j => j.run == claim.runId && j.state == JobState.Running)
        .getOrElse(throw DomainError("test", "the flat publication needs a running job"))
      val revision = Content.description(unit, source.id, claim.revision, None).getOrElse(throw DomainError("test", "missing flat revision"))
      val row = GenerationDocs.withPublicationTags(GenerationDocs.document(generation, None), tags, MongoStore.DocumentBytes.toLong)
      PieceWrite.insert(unit, pieces)
      GenerationDocs.collection.in(unit).insert(row)
      Published.put(unit, Published.ofFlat(claim.owner, row, revision, tags, storage.limits.publications))
      Sources.publish(unit, source.id, Some(pointer))
      JobDocs.put(unit, job.copy(state = JobState.Complete, error = None, failureStage = None, until = None))
    }
    storage.reading { unit =>
      val kept = GenerationDocs.get(unit, id, None)
      Check(kept.exists(g => g.flat && g.lineageId.isEmpty) && Sources.get(unit, claim.sessionId).flatMap(_.published).contains(pointer),
        "test", "the planted publication is not flat")
    }
  }

  def searchRows(storage: MongoStorage): SearchRows = storage.reading { unit =>
    val words = Math.toIntExact(SearchDocs.words.in(unit).count(Doc(), None))
    val lineageTags = Math.toIntExact(TagCounts.counts.collection.in(unit).count(Doc(), None))
    val flatTags = GenerationDocs.collection.in(unit).all(Query.all).flatMap(GenerationDocs.publicationTags).map(_.size).sum
    SearchRows(words, lineageTags + flatTags)
  }
}
