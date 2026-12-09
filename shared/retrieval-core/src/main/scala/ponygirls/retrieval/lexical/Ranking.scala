package ponygirls.retrieval.lexical

import java.math.{BigDecimal as Decimal, MathContext, RoundingMode}
import java.nio.charset.StandardCharsets.UTF_8
import java.util.{Base64, UUID}
import ponygirls.retrieval.{CandidatePolicy as FusionPolicy, RetrievalChecks}

object SourceSortKey {
  def ordinary(sourceId: String): String = Base64.getUrlEncoder.withoutPadding().encodeToString(sourceId.getBytes(UTF_8))
  def chronicle(sourceId: UUID): String = sourceId.toString
}

object ScoreCodec {
  val metadataFloor=new Decimal("0.01639344262295081967")
  private val archiveScale=20
  def lexical(value: Long): String = { require(value>=0); value.toString }
  def readLexical(text: String): Long = {
    val n=text.toLong; require(lexical(n)==text,"noncanonical lexical score"); n
  }
  def decimal(value: Decimal): String = value.stripTrailingZeros.toPlainString
  def binary64(value: Double): String = {
    RetrievalChecks(value.isFinite,"invalid","nonfinite retrieval score")
    val candidate=Decimal.valueOf(value).stripTrailingZeros
    // Double.toString chooses the closest *one- or two-digit* decimal when one digit suffices.
    // In particular MIN_VALUE prints as 4.9e-324 although 5e-324 round-trips.
    if(candidate.precision!=2) decimal(candidate) else {
      val oneDigit=new Decimal(value).round(new MathContext(1,RoundingMode.HALF_EVEN))
      decimal(if(oneDigit.doubleValue==value) oneDigit else candidate)
    }
  }
  def readBinary64(text: String): Double = {
    val n=java.lang.Double.parseDouble(text); require(binary64(n)==text,"noncanonical binary64 score"); n
  }
  def readDecimal(text: String): Decimal = {
    require(!text.contains('e') && !text.contains('E'),"not a plain decimal score")
    val n=new Decimal(text); require(decimal(n)==text,"noncanonical decimal score"); n
  }
  /** One-based tied session ranks; include rank 1 for each flat word contribution. */
  def archiveList(ranks: Iterable[Int]): Decimal = ranks.iterator.foldLeft(Decimal.ZERO) { (sum,rank) =>
    require(rank>0)
    sum.add(Decimal.ONE.divide(Decimal.valueOf(FusionPolicy.reciprocalRankConstant.toLong+rank),archiveScale,RoundingMode.HALF_UP))
  }
  def archiveClause(bestPiece: Option[Double], metadataMatched: Boolean): Option[Decimal] =
    (bestPiece.map(n => new Decimal(binary64(n))).toList ++ Option.when(metadataMatched)(metadataFloor)).maxOption

  val archiveListRanking=s"archive-list/${RuleIdentity.id.specSha256}/decimal20-half-up-v1"
  val archiveClauseRanking=s"archive-clause/${RuleIdentity.id.specSha256}/binary64-plain-floor-v1"
}
