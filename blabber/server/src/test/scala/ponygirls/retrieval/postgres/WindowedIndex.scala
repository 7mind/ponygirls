package ponygirls.retrieval.postgres

import ponygirls.auth.{IndexingPolicy, IndexingService}
import ponygirls.retrieval.RetrievalProfile

/** Test only: the account-controlled index with the exact semantic scan and a ranking window of its own. The library's
  * public account-controlled constructors fix the window at `CandidatePolicy.candidatesPerLeg`; a case with more hidden
  * sources than the window needs a smaller one, through the package's own constructor. */
object WindowedIndex {
  def apply(namespace: String, profile: Option[RetrievalProfile], service: IndexingService, policy: IndexingPolicy, window: Int): PostgresRetrieval =
    new PostgresRetrieval(namespace, profile, window, SemanticScan.Exact, Some(service -> policy))
}
