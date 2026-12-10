package ponygirls.retrieval.lexical

/** Inputs are *exact matching*, already scoped pieces of the requested reach, never prefilter hits. */
final case class PieceMatch(sourceKey: String, ordinal: Int, pieceId: String, credit: Long) {
  require(ordinal>=0 && credit>=0)
}
enum WordCandidates {
  case AllMatches, BoundedPieces

  /** Membership/counting uses the input, not a scored page. The per-session cut preserves all matching sessions. */
  def lexical(plan: LexPlan, admitted: Vector[PieceMatch]): Vector[PieceMatch] = {
    import WordCandidates.*
    if(this==BoundedPieces && plan.effective && admitted.length>LexicalLimit)
      admitted.groupBy(_.sourceKey).toVector.sortBy(_._1).flatMap(_._2.sortBy(p => (p.ordinal,p.pieceId)).take(PerSession))
    else admitted
  }
  /** The caller must prove coverage of the entire word reach, not infer it from a short vector window. */
  def hybrid(plan: LexPlan, admitted: => Iterator[PieceMatch], limit: Int, vectorCoversWordReach: Boolean): Vector[PieceMatch] = {
    import WordCandidates.*
    require(limit>=0)
    if(!plan.effective || vectorCoversWordReach || limit==0) Vector.empty
    else {
      val pool=if(this==BoundedPieces) admitted.take(HybridLimit+1).toVector else admitted.filter(_.credit>0).toVector
      if(this==BoundedPieces && pool.length>HybridLimit) Vector.empty
      else pool.sortBy(p => (-p.credit,p.sourceKey,p.ordinal,p.pieceId)).take(limit)
    }
  }
}
object WordCandidates {
  val LexicalLimit=200000
  val PerSession=8
  val HybridLimit=10000
}
