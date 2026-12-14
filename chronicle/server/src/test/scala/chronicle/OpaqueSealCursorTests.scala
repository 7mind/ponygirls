package chronicle

import chronicle.storage.memory.OpaqueSealCursorFixture

final class OpaqueSealCursorPreparationTest extends PiecesPreparationContract(OpaqueSealCursorFixture) with SwitchReachesFinalCompletionInsideGuardedScope
final class OpaqueSealCursorCarryTest extends PiecesCarryContract(OpaqueSealCursorFixture) {
  test("a resumed seal switches once and its installed pin supplies the next child's carried pieces") { carryFromResumedSeal() }
}
final class OpaqueSealCursorJobTransitionsTest extends PiecesJobTransitionsContract(OpaqueSealCursorFixture)
final class OpaqueSealCursorHeldRestoreTest extends MemoryHeldRestoreCases(OpaqueSealCursorFixture)
