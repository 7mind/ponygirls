package chronicle.storage.clickhouse

import chronicle.{Check, Claim, IndexProfileCatalog, PiecesPreparation, PiecesPreparationJournal, PublicationPieces}
import ponygirls.clickhouse.{ClickHouseFailure, ReadView}
import ponygirls.retrieval.RetrievalUnit

/** Each candidate page borrows a snapshot. Each checkpoint names index progress and its journal row in one unit. */
private[clickhouse] final class ClickHousePiecesPreparation(storage: ClickHouseStorage, units: ClickHouseSearchUnits, catalog: IndexProfileCatalog,
    observe: PiecesPreparation.CandidateLane => PiecesPreparation.CandidateLane) {
  def this(storage: ClickHouseStorage, units: ClickHouseSearchUnits, catalog: IndexProfileCatalog) =
    this(storage, units, catalog, identity)

  import ChronicleKinds.SGen

  def prepare(claim: Claim, staged: StoredStaging): Option[PiecesPreparationJournal.Attempt] =
    prepare(claim, staged, RetrievalUnit.MaxManifestPieces)

  def prepare(claim: Claim, staged: StoredStaging, countLimit: Int): Option[PiecesPreparationJournal.Attempt] = {
    Check(countLimit >= 0 && countLimit <= RetrievalUnit.MaxManifestPieces, "invalid", "invalid candidate pieces count limit")
    val key = Vector(SGen.name -> SGenRow.key(claim.jobId, claim.runId))
    def standing(view: ReadView) = Authority.read(view, claim, storage.indexingPolicy, storage.knownProfiles, key)
    def reader(view: ReadView): PublicationPieces = new ClickHousePublicationPieces(view, storage.indexingPolicy, storage.knownProfiles)
    def authority(view: ReadView): Option[StoredJob] = {
      val (found, rows, _) = standing(view)
      found.current.map(_._1).filter { job =>
        job.owner == claim.owner && job.retryEpoch == ClickHouseAttempt.epoch(claim) &&
          rows.head.map(SGenRow.value).exists(actual => SGenRow.same(actual, staged))
      }
    }

    val lane = new PiecesPreparation.CandidateLane {
      def readCandidate[A](work: PiecesPreparation.CandidateRead => A): A = units.readSnapshot { (view, _, pieces, _) =>
        lazy val authorized = authority(view).nonEmpty
        work(PiecesPreparation.CandidateRead(reader(view), pieces, units.publicationProfile, catalog,
          ClickHousePiecesJournal.read(view).latest, () => authorized))
      }

      def unit[A](work: PiecesPreparation.Scope => A): A = try storage.unit(ClickHousePiecesPreparation.Checkpoint) { view =>
        val job = authority(view).getOrElse(PublicationPieces.stale())
        Authority.rely(view, job)
        units.writeJoinedOn(view) { (archive, pieces) =>
          // The writer holds this head. The reader and the preparation witness also rebind the revision,
          // the prior publication and its journal/index point before and after the paired mutation.
          work(PiecesPreparation.Scope(reader(archive), pieces, units.publicationProfile, catalog,
            ClickHousePiecesJournal.write(archive), () => true))
        }
      } catch {
        case failure: ClickHouseFailure if failure.kind == ClickHouseFailure.Kind.LeaseEnded => throw new Publication.Stale
      }

      def requireStaging(): Unit = storage.reading { view =>
        val (found, rows, _) = standing(view)
        Publication.owned(found, rows.head, staged.generation)
        ()
      }
    }
    PiecesPreparation.prepare(claim, staged.generation, observe(lane), countLimit)
  }
}

private[clickhouse] object ClickHousePiecesPreparation {
  val Checkpoint = "piecesPreparation"
}
