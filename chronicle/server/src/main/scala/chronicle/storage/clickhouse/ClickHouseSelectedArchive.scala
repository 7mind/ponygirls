package chronicle.storage.clickhouse

import chronicle.*

/** Both request and worker paths must publish through the switch that installs the ordinary Manifest receipt. */
private[clickhouse] final class ClickHouseSelectedArchive(storage: ClickHouseStorage) extends SessionArchive {
  export storage.{acceptAnnotation, authorizeModelDispatch, checkpoint, claimInLane, continueAnnotation, defer,
    discardCheckpoints, discardPartial, fail, holdProvider, holdTransient, ingest, knownProfiles, loadPartial, progress,
    publicationParent, publishedContent, rejectAnnotation, renew, reserveAnnotation, retire, session, windowDecision, windowWork}

  def claim(profiles: Set[String], scope: ClaimScope, leaseSeconds: Int, large: LargeJobs): Option[Claim] =
    storage.claim(profiles, scope, leaseSeconds, large)

  def publishProblems(claim: Claim, rows: ProblemRows): Boolean = storage.publishWithPieces(claim, rows)
}
