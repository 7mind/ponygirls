package chronicle.storage.clickhouse

import chronicle.*

/** Both request and worker paths must publish through the switch that installs the ordinary Manifest receipt. */
private[clickhouse] final class ClickHouseSelectedArchive(storage: ClickHouseStorage) extends SessionArchive {
  export storage.{acceptAnnotation, authorizeModelDispatch, authorizePrefix, checkpoint, claimInLane, claimPrefix, continueAnnotation, defer,
    discardCheckpoints, discardPartial, fail, finishPrefix, handoff, holdProvider, holdTransient, ingest, knownProfiles, loadPartial,
    offerPrefix, prefixCheckpoint, progress, publicationParent, publishedContent, rejectAnnotation, renew, renewPrefix, reserveAnnotation, retire,
    savePrefix, session, windowDecision, windowWork}

  def claim(profiles: Set[String], scope: ClaimScope, leaseSeconds: Int, large: LargeJobs): Option[Claim] =
    storage.claim(profiles, scope, leaseSeconds, large)

  def publishProblems(claim: Claim, rows: ProblemRows): Boolean = storage.publishWithPieces(claim, rows)
}
