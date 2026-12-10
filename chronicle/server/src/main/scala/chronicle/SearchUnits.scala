package chronicle

import ponygirls.retrieval.{RetrievalProfile,RetrievalReads,RetrievalUnit}

/** One state of Chronicle's rows, its accounts, and its pieces and heads indexes.
  * The arguments (pieces before heads) are borrowed for the callback and its thread only. Materialize the answer there;
  * do not return a view or open another unit from the callback. A read checks the indexing epoch again
  * after it leaves its snapshot. In a write, make any final authority check before returning. */
private[chronicle] trait SearchUnits {
  def read[A](work: (AccountReading,RetrievalReads,RetrievalReads) => A): A
  def write[A](work: (AccountUnit,RetrievalUnit,RetrievalUnit) => A): A
}

private[chronicle] object SearchUnits {
  def profile(deployed: IndexProfile): RetrievalProfile = RetrievalProfile(deployed.embedding,deployed.profile)
}
