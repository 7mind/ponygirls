package chronicle

final class MemoryPiecesSweepTest extends PiecesSweepContract(MemoryPiecesSweepTest.Backend)

private object MemoryPiecesSweepTest {
  object Backend extends PiecesSweepContract.Backend {
    def use(config: Config,budget: Int)(work: PiecesSweepContract.Store => Unit): Unit =
      MemoryPiecesPreparationFixture.sweep(config,budget)(work)
  }
}
