package chronicle.storage.mongodb

import chronicle.{ContractStore, EmbeddingSpaceJobContract}

final class EmbeddingSpaceJobMongoTest extends EmbeddingSpaceJobContract(ManifestArchiveMongoDoorAdapter) {
  protected def resized(dimensions: Int)(run: (ContractStore, ContractStore => Unit) => Unit): Unit = store { initial =>
    // MongoDB keeps per-piece vectors of either width in the same collection. The start registers the new
    // width without replacing the old registration; the contract reads the actual vectors through vectorWidths.
    val before = ManifestArchiveMongoDoorAdapter.registeredWidths(initial)
    assert(!before.contains(dimensions), s"the new width $dimensions is already registered")
    run(initial, changed => assertEquals(ManifestArchiveMongoDoorAdapter.registeredWidths(changed), before + dimensions))
  }
}
