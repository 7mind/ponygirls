package chronicle

final class MemoryPiecesCollectionTest extends PiecesCollectionContract(MemoryPiecesCollectionTest.Backend)

private object MemoryPiecesCollectionTest {
  object Backend extends PiecesCollectionContract.Backend {
    def use(config: Config,budget: Int)(work: PiecesCollectionContract.Store => Unit): Unit =
      MemoryPiecesPreparationFixture.collection(config,budget)(work)
  }
}
