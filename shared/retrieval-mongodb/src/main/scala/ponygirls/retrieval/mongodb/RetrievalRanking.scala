package ponygirls.retrieval.mongodb

import ponygirls.mongodb.Stored
import ponygirls.retrieval.*
import ponygirls.retrieval.AttributeFilter.Step
import ponygirls.retrieval.lexical.{LexicalRule, Predicate, TermPlan, WordCandidates}
import scala.collection.mutable

/** Global cuts over bounded scans in one snapshot. Ordinary search keeps its own selection and delivery path. */
private[mongodb] final class RetrievalRanking(index: MongoRetrieval, views: RetrievalViews) {
  import RetrievalRanking.*
  import RetrievalMode.*

  def rank(request: RankRequest, vector: Option[List[Double]]): Ranked = {
    val time = request.deadline.start()
    time.run {
      ranked(request, vector, time, views.rankingInput, validate = true)
    }
  }
  def ranked(request: RankRequest, vector: Option[List[Double]], time: ReadDeadline.Running,
    open: (RetrievalScope, ReadDeadline.Running) => RankingInput, validate: Boolean): Ranked = {
    val limit = RankRequest.rankingLimit(request.mode, index.candidatesPerLeg)
    if (validate) request.check(limit)
    val scan = open(request.scope, time)
    if (request.mode == Lexical) {
      scan.checkRule()
      lexical(request, scan)
    } else {
      val profile = index.profile.getOrElse(throw RetrievalError.unavailable(UnavailableReason.NotConfigured))
      val wanted = Singles.of(vector.getOrElse(throw RetrievalError.unavailable(UnavailableReason.EmbeddingFailed)), profile.space.dimensions)
      val normalized = RankingScan.normal(wanted).getOrElse(throw new IllegalStateException("validated vector has no norm"))
      scan.checkRule()
      vectorRank(request, scan, profile, normalized, limit, time)
    }
  }

  private def lexical(request: RankRequest, scan: RankingInput): Ranked = {
    val plan = request.plan.getOrElse(throw new IllegalStateException("validated lexical ranking has no plan"))
    val (offset, limit) = request.page match {
      case RankPage.Page(offset, limit) => (offset, limit)
      case RankPage.WholeWindow => throw new IllegalStateException("validated lexical ranking has no page")
    }
    val prefix = offset.toLong + limit
    val bounded = request.policy == WordCandidates.BoundedPieces && plan.effective
    val full = new Top[Vector[Piece]](prefix)(using lexicalGroupOrder)
    val first = new Top[Vector[Piece]](prefix)(using lexicalGroupOrder)
    var (matches, total) = (0L, 0L)
    if (plan.predicate != Predicate.NoChunks) {
      scan.selected(false, None, Set.empty, request.sourceOrder, SourceOrder.Encoded).foreach { (_, source) =>
        val best = new Top[Piece](request.perSource)(using wordOrder)
        val retained = new Top[Piece](request.perSource)(using wordOrder)
        var seen = 0
        scan.pieces(source.head, plan.effective) { (n, id, analyzed) =>
          LexicalRule.evaluate(plan, analyzed()).foreach { credit =>
            val piece = Piece(source, n, id, Some(credit), None, excluded = false)
            if (!bounded || matches < WordCandidates.LexicalLimit) best.add(piece)
            if (bounded && seen < WordCandidates.PerSession) retained.add(piece)
            seen += 1
            matches += 1L
            if (bounded && matches == WordCandidates.LexicalLimit.toLong + 1L) full.clear()
          }
        }
        if (seen > 0) {
          total += 1L
          if (!bounded || matches <= WordCandidates.LexicalLimit) full.add(best.ordered)
          if (bounded) first.add(retained.ordered)
        }
      }
    }
    val top = if (bounded && matches > WordCandidates.LexicalLimit) first else full
    val refs = top.ordered.iterator.drop(offset).flatMap(group => references(group.map(p => p -> p.credit.toDouble))).toList
    Ranked(refs, total, CountScope.ExactMatches, None, None)
  }

  private def vectorRank(request: RankRequest, scan: RankingInput, profile: RetrievalProfile, wanted: Array[Double],
    limit: Long, time: ReadDeadline.Running): Ranked = {
    val plan = request.plan.filter(_ => request.mode == Hybrid)
    val exclusions = request.excluded.filter(_.plan.effective)
    val every = request.reach == HybridReach.Every && plan.exists(_.effective)
    val perLeg = index.candidatesPerLeg
    val nearest = new Top[Piece](perLeg)(using vectorOrder)
    val words = new Top[Piece](perLeg)(using wordOrder)
    val bounded = request.policy == WordCandidates.BoundedPieces
    var (wordMatches, expected) = (0L, 0L)
    scan.selected(true, Option.unless(every)(profile), Set.empty, request.sourceOrder, SourceOrder.Encoded).foreach { (_, source) =>
      val compatible = source.publication.exists(_.compatible(profile))
      val distances = Option.when(compatible)(scan.distances(source, wanted))
      distances.foreach { found =>
        expected += source.head.count.toLong
        // The manifest supplies the expected slots even when an entire vector page is missing.
        if (request.scan == RankRequest.SemanticScan.Completed && found.exists(_.isNaN)) incomplete()
      }
      val first = if (request.window == SemanticWindow.Sources) distances.flatMap(closest) else None
      scan.pieces(source.head, plan.exists(_.effective) || exclusions.nonEmpty) { (n, id, analyzed) =>
        val distance = distances.map(_(n)).filterNot(_.isNaN)
        val piece = Piece(source, n, id, None, distance, excluded = false)
        val takeVector = distance.nonEmpty && (request.window == SemanticWindow.Chunks || first.contains(n)) && nearest.accepts(piece)
        val probe = plan.exists(_.effective) && (!bounded || wordMatches <= WordCandidates.HybridLimit)
        val word = if (takeVector || probe) plan.flatMap(LexicalRule.evaluate(_, analyzed())) else None
        if (probe && bounded && word.nonEmpty) {
          wordMatches += 1L
          if (wordMatches > WordCandidates.HybridLimit) words.clear()
        }
        val scored = piece.copy(word = word)
        val wordEligible = if (bounded) word.nonEmpty && wordMatches <= WordCandidates.HybridLimit else scored.credit > 0L
        val takeWord = probe && wordEligible && words.accepts(scored)
        if (takeVector || takeWord) {
          val candidate = scored.copy(excluded = exclusions.exists { term => time.check(); LexicalRule.matches(term, analyzed()) })
          if (takeVector) nearest.add(candidate)
          if (takeWord) words.add(candidate)
        }
      }
    }
    val legRows = nearest.size.toLong
    request.scan.requireComplete(expected, legRows, perLeg)
    val union = (nearest.ordered ++ words.ordered).distinctBy(_.tie).filterNot(_.excluded)
    if (union.exists(p => p.distance.isEmpty && p.source.publication.exists(_.compatible(profile)))) incomplete()
    val lexicalRanks = if (request.mode == Hybrid) number(union.sorted(using wordOrder)) else Map.empty
    val vectorRanks = if (request.mode == Hybrid) number(union.filter(_.distance.nonEmpty).sorted(using vectorOrder)) else Map.empty
    val groups = union.groupBy(_.source.key).valuesIterator.map { group =>
      time.check()
      group.map { piece =>
        val score = if (request.mode == Semantic) 1.0 - piece.distance.get
        else {
          val word = if (piece.credit > 0L) CandidatePolicy.reciprocal(lexicalRanks(piece.tie)) else 0.0
          word + vectorRanks.get(piece.tie).fold(0.0)(CandidatePolicy.reciprocal)
        }
        piece -> score
      }.sortBy { (p, score) => (if (request.mode == Semantic) p.distance.get else -score, p.ordinal, p.id) }
        .take(request.perSource)
    }.toVector.sortBy { group => val (p, score) = group.head; (-score, p.source.key) }
    val page = request.page match {
      case RankPage.WholeWindow => groups.iterator
      case RankPage.Page(offset, count) => groups.iterator.drop(offset).take(count)
    }
    Ranked(page.flatMap(references).toList, groups.size.toLong, CountScope.CandidateWindow, Some(limit), Some(legRows))
  }

  def members[A](request: MembersRequest, initial: A)(append: (A, MemberRef) => A): A = {
    val time = request.deadline.start()
    time.run {
      request.check()
      val clauses = request.clauses.zipWithIndex.collect { case (clause, i) if clause.plan.plan.effective =>
        Clause(i, clause.plan, clause.excluded.filter(_.plan.effective))
      }
      val filters = new MemberFilters(request.scope.filters +: request.clauses.map(_.filters))
      val heads = request.corpus == ValueCorpus.Heads
      val scan = views.rankingInput(request.scope.copy(filters = Vector.empty), time)
      scan.checkScope(request.scope)
      request.clauses.iterator.filter(_.filters.nonEmpty).foreach { clause =>
        time.run(RetrievalScopePlan.checkClause(clause.filters, index.searchLimits.scopeCommandBytes))
      }
      scan.checkRule()
      val selected = if (clauses.isEmpty) Iterator.empty else scan.selected(!heads, None, filters.keys, request.sourceOrder, request.sourceOrder)
      val found = selected.flatMap { (row, source) =>
        val holds = filters.holds(row)
        val admitted = if (holds(0)) clauses.filter(c => holds(c.index + 1)) else Vector.empty
        val lowest = mutable.Map.empty[Int, MemberMatch]
        val vetoed = mutable.BitSet.empty
        if (admitted.nonEmpty) scan.pieces(source.head, analysis = true) { (n, id, doc) =>
          admitted.foreach { clause =>
            time.check()
            val seeking = !lowest.contains(clause.index)
            if (!vetoed(clause.index) && (seeking || heads)) {
              val veto = clause.excluded.exists { term => time.check(); LexicalRule.matches(term, doc()) }
              if (heads && veto) {
                vetoed += clause.index
                lowest.remove(clause.index)
              } else if (seeking && !veto && LexicalRule.matches(clause.plan, doc())) {
                lowest(clause.index) = MemberMatch(clause.index, n, id)
              }
            }
          }
        }
        val matches = admitted.flatMap(clause => lowest.get(clause.index))
        Option.when(matches.nonEmpty)(MemberRef(source.id, source.version, source.pin, matches))
      }
      found.foldLeft(initial)((acc, row) => time.run(append(acc, row)))
    }
  }
}

private[mongodb] object RetrievalRanking {
  private final case class Piece(source: RankingScan.Selected, ordinal: Int, id: String, word: Option[Long],
    distance: Option[Double], excluded: Boolean) {
    def tie: (String, Int, String) = (source.key, ordinal, id)
    def credit: Long = word.getOrElse(0L)
  }
  private final case class Clause(index: Int, plan: TermPlan, excluded: Vector[TermPlan])

  private val wordOrder = Ordering.by[Piece, (Long, (String, Int, String))](p => (-p.credit, p.tie))
  private val vectorOrder = Ordering.by[Piece, (Double, (String, Int, String))](p => (p.distance.get, p.tie))
  private val lexicalGroupOrder = Ordering.by[Vector[Piece], (Long, String)](g => (-g.head.credit, g.head.source.key))

  private def incomplete(): Nothing = throw RetrievalError.unavailable(UnavailableReason.Incomplete)
  private def closest(distances: Array[Double]): Option[Int] = {
    var best = -1
    distances.indices.foreach { n =>
      if (!distances(n).isNaN && (best < 0 || distances(n) < distances(best))) best = n
    }
    Option.when(best >= 0)(best)
  }
  private def number(pieces: Vector[Piece]): Map[(String, Int, String), Int] =
    pieces.iterator.zipWithIndex.map((p, i) => p.tie -> (i + 1)).toMap
  private def references(group: Vector[(Piece, Double)]): Iterator[RankedRef] =
    group.iterator.zipWithIndex.map { case ((piece, score), i) =>
      val source = piece.source
      RankedRef(source.id, source.version, source.pin, piece.ordinal, piece.id, piece.word.nonEmpty, piece.credit, piece.distance, score, i + 1)
    }

  private final class Top[A](limit: Long)(using order: Ordering[A]) {
    private val kept = mutable.PriorityQueue.empty[A]
    def size: Int = kept.size
    def accepts(value: A): Boolean = kept.size < limit || order.lt(value, kept.head)
    def add(value: A): Unit = if (accepts(value)) {
      if (kept.size == limit) kept.dequeue()
      kept.enqueue(value)
    }
    def clear(): Unit = kept.clear()
    def ordered: Vector[A] = kept.dequeueAll.reverseIterator.toVector
  }

  /** One shared filter program, but keep the roots grouped so clause predicates do not veto other clauses. */
  private final class MemberFilters(groups: Vector[Vector[AttributeFilter]]) {
    private val program = AttributeFilter.compile(groups.flatten)
    private val roots = groups.scanLeft(0)((n, g) => n + g.size).sliding(2).map { span =>
      program.roots.slice(span.head, span.last)
    }.toVector
    val keys: Set[AttributeKey] = program.steps.collect { case Step.Atom(leaf) => RetrievalScopePlan.attributeKey(leaf) }.toSet

    def holds(row: Stored): Vector[Boolean] = {
      lazy val attributes = SourceDoc.attributes(row).groupMap(_.key)(_.value)
      val evaluated = new Array[Boolean](program.steps.size + 1)
      def at(ref: Int): Boolean = if (ref < 0) !evaluated(-ref) else evaluated(ref)
      program.steps.iterator.zipWithIndex.foreach { (step, i) =>
        evaluated(i + 1) = step match {
          case Step.Atom(leaf) => RetrievalScopePlan.leafHolds(leaf, attributes)
          case Step.Both(left, right) => at(left) && at(right)
          case Step.Either(left, right) => at(left) || at(right)
        }
      }
      roots.map(_.forall(at))
    }
  }
}
