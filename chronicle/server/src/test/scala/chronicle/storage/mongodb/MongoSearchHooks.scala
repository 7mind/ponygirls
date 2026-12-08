package chronicle.storage.mongodb

import chronicle.{HintFixture, HintTestData, SearchRows, StorePart}

/** What the cases of the search index read of this store beside its port (`ContractStore`): what the store keeps to
  * answer searches from, in rows of its own. Unit C5 builds it in this file. */
trait MongoSearchHooks {
  protected def storage: MongoStorage
  private def later(what: String): Nothing = throw new NotBuilt(what, Some("C5"))
  def searchRows: SearchRows = later("ContractStore.searchRows")
}
object MongoSearchHooks {
  /** The parts of the archive that this concern has built (`MongoAdapter.parts`): none yet. Unit C5 states here
    * `StorePart.Search`. */
  val parts: Set[StorePart] = Set.empty
}

/** The adapter's entry of the expression hints (`StoreAdapter.hints`): an index of hints over a store that holds what
  * a seed plants, with the changes its cases make afterwards. Unit C5 builds it in this file. */
trait MongoHintSeed {
  def hints(seed: HintTestData.Seed)(run: HintFixture => Unit): Unit = throw new NotBuilt("StoreAdapter.hints", Some("C5"))
}
