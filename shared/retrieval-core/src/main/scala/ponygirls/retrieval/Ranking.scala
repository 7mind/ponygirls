package ponygirls.retrieval

import java.nio.charset.StandardCharsets.UTF_8
import java.util.HexFormat
import ponygirls.retrieval.lexical.{LexPlan,LexicalRule,SourceSortKey,TermPlan,WordCandidates}
import scala.concurrent.duration.FiniteDuration
import scala.util.control.NonFatal

enum SemanticWindow { case Sources, Chunks }
enum HybridReach { case Embedded, Every }
enum SourceOrder {
  case Encoded, Utf8

  /** ASCII key whose binary order is the specified source order. */
  def key(id: String): String = this match {
    case Encoded => SourceSortKey.ordinary(id)
    case Utf8 => HexFormat.of().formatHex(id.getBytes(UTF_8))
  }
}
enum RankPage {
  case Page(offset: Int, limit: Int)
  case WholeWindow
}
enum ReadDeadline {
  case StoreDefault
  case Within(duration: FiniteDuration)

  private var nanoTime: () => Long = () => System.nanoTime()
  private[retrieval] def start(): ReadDeadline.Running = {
    val within=this match {
      case StoreDefault => None
      case Within(duration) =>
        RetrievalChecks(duration.length>0L,"invalid","invalid retrieval read deadline")
        Some(duration.toNanos)
    }
    new ReadDeadline.Running(nanoTime(),within,nanoTime)
  }
}
object ReadDeadline {
  /** Select the clock before handing this deadline to a reader; never rebind a running read or StoreDefault. */
  private[retrieval] def within(duration: FiniteDuration, clock: () => Long): ReadDeadline = {
    val deadline=Within(duration)
    deadline.nanoTime=clock
    deadline
  }
  private[retrieval] final class Running(started: Long, within: Option[Long], nanoTime: () => Long) {
    def remainingNanos: Option[Long] = within.map(_-(nanoTime()-started))
    def check(): Unit = if(remainingNanos.exists(_<=0L))
      throw RetrievalError.unavailable(UnavailableReason.DeadlineExceeded)
    def run[A](body: => A): A = try {
      check()
      val result=body
      check()
      result
    } catch { case NonFatal(error) => check(); throw error }
  }
}
/** An internal input to one rank, not an explicit `among` scope or an exact-scan request. */
final class RankRestriction private (val values: Set[String]) {
  override def equals(other: Any): Boolean = other match {
    case that: RankRestriction => values==that.values
    case _ => false
  }
  override def hashCode: Int = values.hashCode
}
object RankRestriction {
  def of(ids: IterableOnce[String]): RankRestriction = {
    val values=ids.iterator.toSet
    RetrievalChecks(values.forall(RetrievalChecks.nonemptyKey),"invalid","invalid rank restriction")
    new RankRestriction(values)
  }
}
final case class RankRequest(scope: RetrievalScope, mode: RetrievalMode, plan: Option[LexPlan], excluded: Vector[TermPlan],
  reach: HybridReach, policy: WordCandidates, window: SemanticWindow, scan: RankRequest.SemanticScan, sourceOrder: SourceOrder,
  perSource: Int, page: RankPage, deadline: ReadDeadline, restriction: Option[RankRestriction] = None) {
  private[retrieval] def check(windowBound: Long): Unit = {
    if(restriction.nonEmpty) throw RetrievalError.unavailable(UnavailableReason.ScopeNotImplemented)
    checkWithRestriction(windowBound)
  }
  private[retrieval] def checkWithRestriction(windowBound: Long): Unit = {
    import RankRequest.*
    val lexical=mode==RetrievalMode.Lexical
    RetrievalChecks(perSource>=1 && perSource<=MaxPerSource,"invalid","invalid retrieval evidence depth")
    page match {
      case RankPage.Page(offset,limit) =>
        RetrievalChecks(offset>=0 && limit>=1 && limit<=MaxPage && (lexical || offset.toLong<windowBound),"invalid","invalid rank page")
      case RankPage.WholeWindow => RetrievalChecks(!lexical,"invalid","lexical rank requires a page")
    }
    RetrievalChecks(lexical || scan!=SemanticScan.Completed || window==SemanticWindow.Chunks,"invalid","completed scan requires a chunk window")
    RetrievalChecks(!lexical || (plan.nonEmpty && excluded.isEmpty),"invalid","lexical rank requires a plan and no exclusions")
    RetrievalChecks(excluded.size<=MaxExclusions,"invalid","too many retrieval exclusions")
    if(mode!=RetrievalMode.Semantic) plan.foreach(checkRule)
    excluded.foreach(term => checkRule(term.plan))
  }
}
object RankRequest {
  enum SemanticScan {
    case BestEffort, Completed

    /** Counts the vector leg before exclusions, never the folded/grouped or fused answer. */
    def requireComplete(pieces: Long, rows: Long, limit: Int): Unit =
      if(this==Completed && rows!=math.min(pieces,limit.toLong))
        throw RetrievalError.unavailable(UnavailableReason.Incomplete)
  }
  private[retrieval] def rankingLimit(mode: RetrievalMode, legSize: Int): Long =
    if(mode==RetrievalMode.Hybrid) 2L*legSize else legSize.toLong

  val MaxPage=1000
  val MaxPerSource=2
  // A routed query of up to MaxQueryLength code units cannot produce more nonempty excluded terms.
  val MaxExclusions=RetrievalUnit.MaxQueryLength
  private[retrieval] def checkRule(plan: LexPlan): Unit =
    RetrievalChecks(plan.rule==LexicalRule.id,"invalid","invalid retrieval lexical rule")
}
final case class Ranked(refs: List[RankedRef], total: Long, countScope: CountScope, rankingLimit: Option[Long], legRows: Option[Long])
/** Selection identity, not delivery authority; see the head and publication mappings in T3.md. */
final case class RankedRef(source: String, version: String, publication: Option[String], ordinal: Int, chunkId: String,
  matched: Boolean, credit: Long, distance: Option[Double], score: Double, placeInSource: Int)

final case class MembersRequest(scope: RetrievalScope, corpus: ValueCorpus, clauses: Vector[MemberClause], sourceOrder: SourceOrder, deadline: ReadDeadline) {
  private[retrieval] def check(): Unit = {
    RetrievalChecks(clauses.nonEmpty && clauses.size<=MembersRequest.MaxClauses,"invalid","invalid retrieval membership clause count")
    RetrievalChecks(clauses.iterator.map(_.excluded.size.toLong).sum<=RankRequest.MaxExclusions,"invalid","too many retrieval exclusions")
    AttributeFilter.compile(scope.filters++clauses.flatMap(_.filters))
    clauses.foreach { clause =>
      RankRequest.checkRule(clause.plan.plan)
      clause.excluded.foreach(term => RankRequest.checkRule(term.plan))
    }
  }
}
object MembersRequest { val MaxClauses=16 }
final case class MemberClause(plan: TermPlan, excluded: Vector[TermPlan], filters: Vector[AttributeFilter])
/** Head or installed-version identity under the same consumption rules as RankedRef. */
final case class MemberRef(source: String, version: String, publication: Option[String], matches: Vector[MemberMatch])
final case class MemberMatch(clause: Int, ordinal: Int, chunkId: String)
