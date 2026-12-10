package chronicle.storage.memory

import chronicle.*

/** Write boundaries of the memory archive and its staged publications. */
enum MemoryWrite {
  /** `claim` and `claimInLane`. */
  case Claim
  /** `fail`: the record of an attempt's failure. */
  case Fail
  /** `reserveAnnotation`: the authorization of a window's call. */
  case ReserveAnnotation
  /** `rejectAnnotation`: the record of a rejected answer. */
  case RejectAnnotation
  /** `holdTransient`: the record of an attempt's transient failure, a hold or the terminal one. */
  case HoldTransient
  /** `holdProvider`: the record of an attempt's provider failure, a hold or a terminal one. */
  case HoldProvider
  /** `publishProblems`: the part that stages the passage of this ordinal (as it opens or as it closes). */
  case StagePassages(passage: Int)
  /** `publishProblems`: the part that stages the piece of this ordinal. */
  case StagePieces(piece: Int)
  /** `publishProblems`: the part of its last phase that makes the staged piece of this ordinal searchable. */
  case SearchEntries(piece: Int)
}
