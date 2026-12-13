package chronicle

import ponygirls.retrieval.{ManifestAuthority,RetrievalUnit,StageProgress,StageToken}
import scala.annotation.tailrec

/** Complete the fixture's real stage without assuming how many pages a store checks in one call. */
private[chronicle] object StageSeals {
  def finish(unit: RetrievalUnit,token: StageToken,appended: StageProgress)(authority: => Option[ManifestAuthority]): Unit = {
    @tailrec def advance(checked: Int): Unit = {
      val next=unit.sealStage(token,appended,checked)(authority)
      if(!next.sealedVersion) {
        assert(next.checked>checked,"an unfinished seal must advance its cursor")
        advance(next.checked)
      }
    }
    advance(0)
  }
}
