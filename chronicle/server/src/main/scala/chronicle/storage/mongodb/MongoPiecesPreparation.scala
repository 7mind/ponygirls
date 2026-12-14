package chronicle.storage.mongodb

import chronicle.{Claim, IndexProfileCatalog, PiecesPreparation, PiecesPreparationJournal, PublicationPieces, SearchUnitsViews}
import ponygirls.mongodb.ReadUnit
import ponygirls.retrieval.{RetrievalReads, RetrievalUnit}
import ponygirls.retrieval.mongodb.MongoRetrieval

/** Each candidate checkpoint borrows the same MongoDB unit for archive authority and journal/index effects. */
private[mongodb] final class MongoPiecesPreparation(storage: StorageUnits & ClaimUnits, catalog: IndexProfileCatalog,
    search: MongoSearchUnits, index: MongoRetrieval, hooks: MongoPiecesPreparation.Hooks) {
  import MongoPiecesPreparation.*

  def reader(unit: ReadUnit): PublicationPieces = new MongoPublicationPieces(unit, storage.standing(unit, _))
  def read[A](work: (ReadUnit, SearchNative.Reading, RetrievalReads) => A): A = storage.reading { unit =>
    SearchUnitsViews.scoped { scope => SearchNative.reading(unit)(native => work(unit, native, scope.reads(index.reads(unit)))) }
  }

  def prepare(claim: Claim, staged: StoredStaging): Option[PiecesPreparationJournal.Attempt] = {
    val lane = new PiecesPreparation.CandidateLane {
      def requireStaging(): Unit = storage.reading { unit =>
        Publication.owned(storage.standing(unit, claim), StagedDocs.get(unit, claim.jobId, claim.runId), staged.generation)
        ()
      }
      private def authorized(unit: ReadUnit): Boolean = live(storage, unit, claim, staged)
      def readCandidate[A](work: PiecesPreparation.CandidateRead => A): A = read { (unit, native, pieces) =>
        work(PiecesPreparation.CandidateRead(reader(unit), pieces, search.publicationProfile, catalog, MongoPiecesJournal.read(native).latest, () => authorized(unit)))
      }
      def unit[A](work: PiecesPreparation.Scope => A): A = storage.unit(Checkpoint) { unit =>
        search.jointOn(unit, MongoSearchUnits.Switches.Facts) { (scope, pieces, _) =>
          SearchNative.writing(unit, scope) { native =>
            work(PiecesPreparation.Scope(reader(unit), pieces, search.publicationProfile, catalog,
              hooks.journal(MongoPiecesJournal.write(native)), () => authorized(unit)))
          }
        }
      }
    }
    PiecesPreparation.prepare(claim, staged.generation, hooks.lane(lane), hooks.countLimit())
  }
}

private[mongodb] object MongoPiecesPreparation {
  val Checkpoint = "piecesPreparation"
  final case class Hooks(lane: PiecesPreparation.CandidateLane => PiecesPreparation.CandidateLane = identity,
      journal: PiecesPreparationJournal.Journal => PiecesPreparationJournal.Journal = identity,
      countLimit: () => Int = () => RetrievalUnit.MaxManifestPieces)

  def live(storage: ClaimUnits, unit: ReadUnit, claim: Claim, staged: StoredStaging): Boolean = {
    val held = storage.standing(unit, claim)
    held.current.nonEmpty && MongoPublicationPieces.binding(unit, claim.sessionId, claim.revision).contains(claim.revisionBinding.id) &&
      StagedDocs.get(unit, claim.jobId, claim.runId).exists(s => s.generation == staged.generation && s.rev == staged.rev && MongoPublicationPieces.ready(s))
  }
}
