package chronicle.storage.clickhouse

import chronicle.*
import chronicle.api.*
import java.util.UUID
import ponygirls.auth.{IndexingChoice, IndexingService}
import ponygirls.clickhouse.{Columns, Row}
import scala.concurrent.duration.*

private object ClickHouseMaintenanceAdapter extends StoreAdapter {
  override val parts: Set[StorePart] = ClickHouseAdapter.parts + StorePart.Archive
  override def lastPhase: Boolean = ClickHouseAdapter.lastPhase
  override def caseBound(own: Duration): Duration = ClickHouseAdapter.caseBound(own)
  def unstarted(config: Config)(run: (ArchiveLifecycle, AccessEpochs) => Unit): Unit = ClickHouseAdapter.unstarted(config)(run)
  def activity(seed: ActivityTestData.Seed)(run: ActivityIndex => Unit): Unit = ClickHouseAdapter.activity(seed)(run)
  def hints(seed: HintTestData.Seed)(run: HintFixture => Unit): Unit = ClickHouseAdapter.hints(seed)(run)
  def store(config: Config)(run: ContractStore => Unit): Unit =
    ManifestArchiveClickHouseFixture(config)(fixture => run(new ClickHouseMaintenanceStore(fixture)))
}

private final class ClickHouseMaintenanceStore(fixture: ManifestArchiveClickHouseFixture) extends ContractStore {
  import ChronicleKinds.*

  private val joined = fixture.store
  private val native = fixture.nativeStore.storage
  export joined.{search as _, under as _, storePublication as _, searchRows as _, indexing as _, chooseIndexing as _, disable as _, enable as _, *}
  lazy val search: SearchIndex = fixture.mcpSearch()
  def under(declared: Config): ContractStore = new ClickHouseMaintenanceStore(fixture.restart(declared))

  // The admitted read keeps its original snapshot while this writer changes the store beside it.
  private lazy val writer = fixture.nativeStore.another()
  def chooseIndexing(owner: String, on: Boolean): Unit = writer.accounts.write { unit =>
    unit.accounts.indexing(IndexingService.Chronicle, config.indexingPolicy)
      .setChoice(owner, if (on) IndexingChoice.Enable else IndexingChoice.Disable)
    ()
  }
  def disable(user: String): Unit = writer.writing(Users.enable(_, user, false))
  def enable(user: String): Unit = writer.writing(Users.enable(_, user, true))

  // The exact epoch rewrite is not a new account choice. Both global epochs advance in the
  // same native block as the replacement preference, even if its effective value is unchanged.
  def indexing(owner: String, allowed: Boolean, epoch: Long): Unit = writer.writing { view =>
    val (kind, key) = OwnerAccess.preference(owner)
    view.put(Row(kind, key, "", Columns.empty.copy(s1 = if (allowed) "enabled" else "disabled", s2 = "inherit", n1 = epoch)))
    Epochs.indexingChanged(view)
  }

  /** A historical flat publication for the rebuild case. Its batches belong to its own id,
    * but it has no lineage version, intervals, counts or shared-index install. */
  def storePublication(claim: Claim, chunks: List[IndexedChunk]): Unit = {
    val id = UUID.randomUUID()
    val pieces = chunks.zipWithIndex.map { (indexed, ordinal) =>
      ProblemRows.Piece(0, ordinal, indexed.chunk, ProblemRows.Embedded.Accepted(indexed.vector), ProblemPassages.SourceSpan("", 0, 0, 0))
    }
    val staged = Option.when(pieces.nonEmpty)(native.staging { staging =>
      val payload = staging.open(ChronicleTables.Pieces, claim.owner, claim.sessionId.toString)
      payload.insert(pieces.map(Generations.pieceRow))
      val vectors = staging.open(ChronicleTables.vectors(config.embedding.dimensions), claim.owner, claim.sessionId.toString)
      vectors.insert(pieces.map(Generations.vectorRow))
      (payload, vectors)
    })
    val flat = PublishedGeneration.Flat(id, claim.revision)
    native.writing { view =>
      val job = fixture.nativeStore.stored(view, claim.jobId)
      val source = view.get(Src.name, Src.key(claim.sessionId)).map(SrcRow.value).getOrElse(Stored.broken(Src))
      Check(job.state == JobState.Running && job.run == claim.runId && source.owner == claim.owner &&
        source.head == claim.revision && source.published.isEmpty, "test", "flat plant requires a live first publication")
      val runs = staged.toVector.map { (payload, vectors) =>
        val batch = StoredBatch(id, GenerationRows.Kind.Piece, id, 0, view.record(payload), view.record(vectors), (0, 0L),
          (0, pieces.size.toLong), 0, payload.rows)
        view.put(BatchRow.row(batch))
        PieceRun(batch.stage, batch.second, batch.lo._2, batch.hi._2)
      }
      val generation = StoredGeneration(source.id, id, claim.revision, claim.profile, PassageFormat.ContextAwareProblems.toString,
        id, None, claim.runId, claim.jobId, None, 0, pieces.size, None, retired = false, published = true, pieceForm = ponygirls.retrieval.ManifestVectorForm.Float32)
      view.put(GenRow.row(generation))
      view.put(SrcRow.row(source.copy(published = Some(flat))))
      val metadata = claim.snapshot.metadata
      // Pub's numeric slot is only a projection codec requirement for a flat; it does not name a version row.
      view.put(PubRow.row(PublishedScope(claim.owner, source.id, id, claim.revision, id, 0, claim.profile, generation.current,
        generation.retired, RevRow.described(claim.snapshot), metadata.startedAt.flatMap(SearchPolicy.microsecond),
        metadata.project, metadata.gitBranch, runs)))
      view.put(PubTagRow.row(PubTagRow.of(claim.owner, source.id, chunks.flatMap(_.chunk.tags), metadata.tags)))
      JobRows.put(view, job.copy(state = JobState.Complete, error = None, failureStage = None, until = None))
    }
    native.reading { view =>
      val pointer = view.get(Src.name, Src.key(claim.sessionId)).map(SrcRow.value).flatMap(_.published)
      val generation = view.get(Gen.name, GenRow.key(claim.sessionId, id)).map(GenRow.value)
      Check(pointer.contains(flat) && generation.exists(_.flat), "test", "the stored publication is not flat")
    }
  }

  // Count named vector batches even after their generation stops being current. Count lineage
  // tag rows, plus the generated tags of a flat, which only has a current publication projection.
  // Whole-kind prefixes: the contract asks for every source and generation of this isolated database.
  def searchRows: SearchRows = native.reading { view =>
    val entries = OwnerOperationRows.rows(view, Batch, "").map(BatchRow.value)
      .filter(batch => batch.kind == GenerationRows.Kind.Piece && batch.second.nonEmpty).map(_.rows).sum
    val tags = OwnerOperationRows.rows(view, LTag, "").size
    val flatTags = OwnerOperationRows.rows(view, Src, "").map(SrcRow.value).filterNot(_.tombstone).map { source =>
      source.published.collect { case _: PublishedGeneration.Flat =>
        view.get(PubTag.name, PubTagRow.key(source.owner, source.id)).map(PubTagRow.value).getOrElse(Stored.broken(PubTag)).generated.size
      }.getOrElse(0)
    }.sum
    SearchRows(Math.toIntExact(entries), tags + flatTags)
  }
}

final class SearchMaintenanceClickHouseTest extends SearchMaintenanceContract(ClickHouseMaintenanceAdapter) with ClickHouseSharedDoorLoads {
  // Two cases; the rebuild case completed in 204.4 s at a host load of 43 to 35 and the epoch fence in 74.7 s on
  // 14 December 2026. Three times the largest, rounded up to 15 s (Q626). Set by the coordinator.
  override val munitTimeout = 615.seconds
}
