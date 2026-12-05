package haystack.query

import java.math.RoundingMode
import ponygirls.retrieval.CandidatePolicy

/** The score of a relevance-ordered find: exact decimals, the same on every store. */
object Score {
  val Scale = 30
  /** The rank whose contribution a match by words has. */
  val LexicalRank = 1
  val Zero: BigDecimal = BigDecimal(java.math.BigDecimal.ZERO.setScale(Scale))
  /** `1 / (reciprocalRankConstant + rank)`, rounded half-even to `Scale` fractional digits. */
  def contribution(rank: Int): BigDecimal = {
    require(rank >= 1, "a rank is positive")
    BigDecimal(java.math.BigDecimal.ONE.divide(java.math.BigDecimal.valueOf(CandidatePolicy.reciprocalRankConstant.toLong + rank), Scale, RoundingMode.HALF_EVEN))
  }
  /** The exact sum: no rounding. */
  def sum(contributions: Iterable[BigDecimal]): BigDecimal = BigDecimal(contributions.foldLeft(Zero.bigDecimal)((total, next) => total.add(next.bigDecimal)))
  /** The plain decimal with exactly `Scale` fractional digits; a score with more is none of this object's. */
  def text(score: BigDecimal): String = score.bigDecimal.setScale(Scale, RoundingMode.UNNECESSARY).toPlainString
}
