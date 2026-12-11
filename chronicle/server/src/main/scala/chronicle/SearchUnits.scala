package chronicle

import ponygirls.retrieval.{RetrievalProfile,RetrievalReads,RetrievalUnit}

/** One state of Chronicle's rows, its accounts, and its pieces and heads indexes.
  * The seam offers views only to the callback (pieces before heads). Its retrieval, account, preference,
  * session and identity-history wrappers refuse calls from another thread or after the callback returns.
  * The shared account library's `ImperativeAccounts`, produced by `imperative` or `imperativeOver`, is
  * the exception: as in `AccountUnits`, using it only on the callback's thread and never retaining it is
  * the caller's responsibility. The class is final with a private constructor; this seam cannot invalidate it.
  * Materialize the answer in the callback, and do not open another unit from it. A read checks the indexing
  * epoch again after it leaves its snapshot. In a write, make any final authority check before returning. */
private[chronicle] trait SearchUnits {
  def read[A](work: (AccountReading,RetrievalReads,RetrievalReads) => A): A
  def write[A](work: (AccountUnit,RetrievalUnit,RetrievalUnit) => A): A
}

private[chronicle] object SearchUnits {
  def profile(deployed: IndexProfile): RetrievalProfile = RetrievalProfile(deployed.embedding,SessionProjection.retrievalPolicy)
}
