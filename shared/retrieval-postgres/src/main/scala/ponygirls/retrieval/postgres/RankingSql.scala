package ponygirls.retrieval.postgres

import ponygirls.retrieval.*
import ponygirls.retrieval.lexical.{Clause,Credit,LexPlan,Predicate,TermPlan,WordCandidates}

/** SQL for exact selection, and for completing/ranking a retained Manifest chunk window. */
private[postgres] final class RankingSql(ns: String,legSize: Int,controlsIndexing: Boolean,allowed: String => String,manifest: Boolean) {
  import Jdbc.*

  private val byOrdinal="ordinal,chunk_key"
  private val byTie=if(manifest) "tie_ordinal NULLS LAST,chunk_key" else byOrdinal
  private val tie=s"source_key,$byTie"
  private val byDistance=s"distance,$tie"
  private val byCredit=s"credit DESC,$tie"
  private val pieceKeys=List("source_id","source_key","version","publication","ordinal","chunk_id","chunk_key")++Option.when(manifest)("tie_ordinal")
  private val pieceColumns=pieceKeys.mkString(",")
  private val ClauseFramingBytes=64L
  private def rawKey(col: String): String = s"decode(translate($col,'-_','+/')||repeat('=',(4-length($col)%4)%4),'base64')"
  private def sourceKey(order: SourceOrder): String = order match {
    case SourceOrder.Encoded => "convert_to(s.id,'UTF8')"
    case SourceOrder.Utf8 => rawKey("s.id")
  }
  private def scoped(scope: RetrievalScope,order: SourceOrder): RetrievalPlan = {
    val sources=ScopeSql.rankedSources(ns,scope,manifest)
    sources.copy(sql=s"SELECT s.*,${sourceKey(order)} AS source_key FROM (${sources.sql}) s")
  }
  private val heads=s"SELECT s.* FROM scoped s WHERE ${allowed("s.owner_keys")}"
  private def publications(compatible: String): String = if(manifest)
    s"""SELECT g.*,g.published AS publication,g.version AS installed_version,g.profile AS installed_profile,$compatible AS compatible
      FROM scoped g WHERE ${allowed("g.owner_keys")}"""
  else
    s"""SELECT s.*,g.id AS publication,g.version AS installed_version,g.profile AS installed_profile,$compatible AS compatible
      FROM scoped s JOIN pony_retrieval_generations g ON g.namespace=s.namespace AND g.id=s.published AND g.source_id=s.id
      WHERE ${allowed("g.owner_keys")}"""

  private def pieceIdentity(version: String,pin: String,ordinal: String): String = {
    val key=if(manifest) s",CASE WHEN ch.legacy_tie THEN ch.tie_ordinal ELSE $ordinal END AS tie_ordinal" else ""
    val chunkKey=if(manifest) ManifestEncoding.chunkTieKey("ch.chunk_id") else rawKey("ch.chunk_id")
    s"s.id AS source_id,s.source_key,$version AS version,$pin AS publication,$ordinal AS ordinal,ch.chunk_id,$chunkKey AS chunk_key$key"
  }
  private final case class Pieces(table: String, sources: String, version: String, pin: String, joinOn: String) {
    def from: String = s"$table ch JOIN $sources s ON ch.namespace=s.namespace AND ch.source_id=s.id AND $joinOn"
    def identity: String = pieceIdentity(version,pin,"ch.ordinal")
  }
  private val chunks=if(manifest) "pony_retrieval_mf_read_chunks" else "pony_retrieval_chunks"
  private val headPieces=Pieces(if(manifest) chunks else "pony_retrieval_head_chunks","heads","s.version","NULL::text",
    if(manifest) "ch.generation=s.head_generation" else if(controlsIndexing) "NOT s.head_parked" else "true")
  private val parkedPieces=Pieces("pony_retrieval_parked_chunks","heads","s.version","NULL::text","s.head_parked")
  private val installedPieces=Pieces(chunks,"publications","s.installed_version","s.publication","ch.generation=s.publication")
  private val allHeads=List(headPieces)++Option.when(!manifest && controlsIndexing)(parkedPieces)

  // An admitted row already names the current install of its source. Range roots are keyed by
  // (namespace, install token); the origin address is only for reading payload, not for rank identity.
  private val manifestRankFrom="""publications s
    JOIN pony_retrieval_mf_ranges r ON r.namespace=s.namespace AND r.token=s.publication
    JOIN pony_retrieval_mf_pieces ch ON ch.namespace=r.namespace AND ch.part=r.part
      AND ch.slot>=r.part_first AND ch.slot<r.part_first+r.count"""
  private val manifestRankIdentity=pieceIdentity("s.installed_version","s.publication","r.first+(ch.slot-r.part_first)")
  private val manifestPick=s"namespace,part,slot,compatible,$pieceColumns"

  private def union(branches: List[RetrievalPlan]): RetrievalPlan = RetrievalPlan(branches.map(_.sql).mkString(" UNION ALL "),branches.flatMap(_.args))
  private def exclusion(terms: Vector[TermPlan]): RetrievalPlan = {
    val effective=terms.map(_.plan).filter(_.effective).distinct
    if(effective.isEmpty) RetrievalPlan("false",Nil)
    else {
      val branches=effective.flatMap(_.predicate match { case Predicate.AnyOf(clauses) => clauses; case _ => Vector.empty })
      val programs=List.newBuilder[RetrievalPlan]
      val batch=Vector.newBuilder[Clause]
      var estimated=0L
      def flush(): Unit = if(estimated!=0L) {
        val program=new LexicalProgram(LexPlan(effective.head.rule,Predicate.AnyOf(batch.result()),Credit.Const(0)))
        programs+=RetrievalPlan(s"(${program.narrow.sql} AND ${program.evaluation.sql} IS NOT NULL)",
          program.narrow.args++program.evaluation.args)
        batch.clear(); estimated=0L
      }
      branches.foreach { clause =>
        val weight=ClauseFramingBytes+(clause.positive.iterator++clause.forbidden.iterator)
          .flatMap(_.spellings).flatMap(_.terms).map(t => ClauseFramingBytes+4L*t.text.length).sum
        if(estimated+weight>RankingRead.InputBatchBytes) flush()
        batch+=clause; estimated+=weight
      }
      flush()
      val individual=programs.result()
      if(individual.isEmpty) RetrievalPlan("false",Nil)
      else RetrievalPlan(individual.map(_.sql).mkString(" OR "),individual.flatMap(_.args))
    }
  }
  private def matched(from: String, word: LexicalProgram, columns: String, admissible: String, positive: Boolean): RetrievalPlan =
    RetrievalPlan(s"""SELECT $columns,word.credit FROM $from
      CROSS JOIN LATERAL(SELECT ${word.evaluation.sql} AS credit OFFSET 0) word
      WHERE $admissible AND ${word.narrow.sql} AND word.credit ${if(positive) ">0" else "IS NOT NULL"}""",word.evaluation.args++word.narrow.args)

  private def lexical(request: RankRequest,sources: RetrievalPlan): RetrievalPlan = {
    val plan=request.plan.get
    val word=new LexicalProgram(plan)
    val matching=union(allHeads.map(p => matched(p.from,word,p.identity,"true",false)))
    val bounded=if(request.policy==WordCandidates.BoundedPieces && plan.effective) {
      s""",eligible AS (SELECT * FROM (
        SELECT matched.*,row_number() OVER(PARTITION BY source_key ORDER BY $byTie) AS first_match FROM matched
      ) ordinals WHERE first_match<=${WordCandidates.PerSession} OR (SELECT count(*) FROM matched)<=${WordCandidates.LexicalLimit})"""
    } else ",eligible AS (SELECT * FROM matched)"
    val sql=s"""WITH scoped AS MATERIALIZED(${sources.sql}),heads AS MATERIALIZED($heads),matched AS MATERIALIZED(${matching.sql})$bounded,
      scored AS (SELECT *,credit::float8 AS score,NULL::float8 AS distance,true AS matched FROM eligible),
      vector_stats AS (SELECT true AS complete,NULL::bigint AS leg_rows)"""
    page(request,RetrievalPlan(sql,sources.args++matching.args),"credit DESC","credit DESC")
  }

  private val compatible="g.profile=? AND g.space=?"
  private def profileArgs(profile: RetrievalProfile): List[Value] = List(profile.id,profile.space.id)
  private def completionBase(request: RankRequest,profile: RetrievalProfile): RetrievalPlan = {
    val src=scoped(request.scope,request.sourceOrder)
    RetrievalPlan(s"WITH scoped AS MATERIALIZED(${src.sql}),publications AS MATERIALIZED(${publications(s"($compatible)")})",
      src.args++profileArgs(profile))
  }
  def countSlots(request: RankRequest,profile: RetrievalProfile,cap: Long): RetrievalPlan = {
    val base=completionBase(request,profile)
    RetrievalPlan(base.sql+""" SELECT count(*) AS slots FROM (
      SELECT 1 FROM publications p CROSS JOIN LATERAL generate_series(1,p.chunk_count) slots
      WHERE p.compatible LIMIT ?) bounded""",base.args:+cap)
  }
  def approximate(request: RankRequest,profile: RetrievalProfile,wanted: VectorText): RetrievalPlan = {
    val base=completionBase(request,profile)
    val dims=profile.space.dimensions
    import ManifestVectorIndex.*
    // OFFSET 0 keeps the physical index scan outermost. LIMIT counts expanded, admitted logical slots,
    // not physical index entries; this join can emit zero, one or several slots for an origin.
    // Keep admission as an uncorrelated membership subplan, not a rescan of the compatible installs per hit.
    RetrievalPlan(base.sql+s""" SELECT logical.publication,logical.ordinal FROM $relation ch
      CROSS JOIN LATERAL (
        SELECT r.token AS publication,r.first+(ch.slot-r.part_first) AS ordinal
        FROM pony_retrieval_mf_ranges r WHERE r.namespace=ch.namespace AND r.part=ch.part
          AND ch.slot>=r.part_first AND ch.slot<r.part_first+r.count
          AND coalesce(r.token IN (SELECT publication FROM publications WHERE compatible),false)
        OFFSET 0
      ) logical
      WHERE ch.namespace=? AND ${predicate(dims,"ch.embedding")}
      ORDER BY ${expression(dims,"ch.embedding")} <=> ${expression(dims,"?::vector")} LIMIT $legSize""",base.args++List(ns,wanted))
  }
  def integrity(request: RankRequest,profile: RetrievalProfile): RetrievalPlan = {
    val base=completionBase(request,profile)
    val dims=profile.space.dimensions
    // Dense ranges prove uniqueness of (install, logical ordinal). Each range must resolve every
    // slot to a readable vector; neither the HNSW index nor the number of hits certifies this.
    base.copy(sql=base.sql+s""", coverage AS (
      SELECT r.*,lag(r.first::bigint+r.count,1,0::bigint) OVER(PARTITION BY r.token ORDER BY r.first) AS previous
      FROM publications p JOIN pony_retrieval_mf_ranges r ON r.namespace=p.namespace AND r.token=p.publication
      WHERE p.compatible
    ) SELECT NOT EXISTS(
      SELECT 1 FROM publications p WHERE p.compatible AND p.chunk_count<>coalesce((
        SELECT r.first::bigint+r.count FROM pony_retrieval_mf_ranges r WHERE r.namespace=p.namespace AND r.token=p.publication
        ORDER BY r.first DESC LIMIT 1),0)
    ) AND NOT EXISTS(
      SELECT 1 FROM coverage r WHERE r.first<>r.previous OR r.count<>(
        SELECT count(*) FROM ${ManifestVectorIndex.relation} ch WHERE ch.namespace=r.namespace AND ch.part=r.part
          AND ch.slot>=r.part_first AND ch.slot<r.part_first+r.count
          AND vector_dims(ch.embedding)=$dims AND vector_norm(ch.embedding)>0)
    ) AS complete""")
  }
  private def retained(picks: Vector[RankCompletion.Pick]): RetrievalPlan = {
    // Install tokens are adapter-generated UUIDs, never caller IDs; ordinal is the translated dense slot.
    val tokens=picks.iterator.map(_.publication).mkString(",")
    RetrievalPlan("""unnest(string_to_array(?,','),?::int[]) AS selected(publication,ordinal)
      JOIN publications s ON s.publication=selected.publication AND s.compatible
      JOIN pony_retrieval_mf_ranges r ON r.namespace=s.namespace AND r.token=s.publication
        AND selected.ordinal>=r.first AND selected.ordinal<r.first+r.count
      JOIN pony_retrieval_mf_pieces ch ON ch.namespace=r.namespace AND ch.part=r.part
        AND ch.slot=r.part_first+(selected.ordinal-r.first)""",List(tokens,Ints(picks.map(_.ordinal))))
  }
  private def semantic(request: RankRequest,sources: RetrievalPlan,profile: RetrievalProfile,wanted: VectorText,
    selection: Option[Vector[RankCompletion.Pick]]): RetrievalPlan = {
    val hybrid=request.mode==RetrievalMode.Hybrid
    val pub=publications(s"($compatible)")
    // pgvector's float accumulators can overflow or underflow on legal stored float32 values.
    // Accumulate products in float8 (also for the norm); the full finite float32 range fits at this dimension bound.
    // Manifest piece rows take their binding from the admitted install, not from their carried origin.
    val binding=if(manifest) "" else "ch.profile=s.installed_profile AND "
    val distance=s"""CASE WHEN ${binding}vector_dims(ch.embedding)=${profile.space.dimensions} THEN
      (SELECT 1::float8-greatest(-1::float8,least(1::float8,dot/denom)) FROM (
        SELECT sum(a::float8*b::float8) AS dot,sqrt(sum(a::float8*a::float8)*sum(b::float8*b::float8)) AS denom
        FROM unnest(ch.embedding::real[],(SELECT coords FROM wanted)) ab(a,b)
      ) norm WHERE denom>0) END"""
    val vectorPool=request.window match {
      case SemanticWindow.Chunks => "SELECT * FROM vector_universe WHERE distance IS NOT NULL"
      case SemanticWindow.Sources => s"SELECT DISTINCT ON(source_key) * FROM vector_universe WHERE distance IS NOT NULL ORDER BY source_key,distance,$byTie"
    }
    val complete=selection.map(picks =>
      s"(SELECT count(*) FROM nearest)=${picks.size} AND NOT EXISTS(SELECT 1 FROM nearest WHERE distance IS NULL)"
    ).getOrElse(request.scan match {
      case RankRequest.SemanticScan.BestEffort => "true"
      case RankRequest.SemanticScan.Completed =>
        "NOT EXISTS(SELECT 1 FROM vector_universe WHERE distance IS NULL)" + (if(manifest)
          " AND (SELECT count(*) FROM vector_universe)=(SELECT coalesce(sum(chunk_count),0) FROM publications WHERE compatible)" else "")
    })
    val rankFrom=if(manifest) manifestRankFrom else installedPieces.from
    val rankColumns=if(manifest) s"s.namespace,ch.part,ch.slot,s.compatible,$manifestRankIdentity" else s"ch.id,${installedPieces.identity}"
    val pick=if(manifest) manifestPick else "id"
    val plan=Option.when(hybrid)(request.plan).flatten
    val program=plan.map(new LexicalProgram(_))
    val words=program.filter(_ => plan.exists(_.effective)).map { word =>
      val bounded=request.policy==WordCandidates.BoundedPieces
      val reach=if(request.reach==HybridReach.Embedded) "s.compatible" else "true"
      val found=matched(rankFrom,word,rankColumns,reach,!bounded)
      val probe=if(bounded) s" LIMIT ${WordCandidates.HybridLimit+1}" else ""
      val guard=if(bounded) s"WHERE (SELECT count(*) FROM word_matches)<=${WordCandidates.HybridLimit}" else ""
      RetrievalPlan(s""",word_matches AS ${if(bounded) "MATERIALIZED" else "NOT MATERIALIZED"} (${found.sql}$probe),
        words AS (SELECT $pick FROM word_matches $guard ORDER BY $byCredit LIMIT $legSize)""",found.args)
    }
    val nearest=if(manifest && words.isEmpty) s"$pick,distance" else pick
    val vectorLeg=selection match {
      case None => RetrievalPlan(s"""vector_universe AS MATERIALIZED(SELECT $rankColumns,$distance AS distance FROM $rankFrom WHERE s.compatible),
        nearest AS MATERIALIZED(SELECT $nearest FROM ($vectorPool) pool ORDER BY $byDistance LIMIT $legSize)""",Nil)
      case Some(picks) =>
        val selected=retained(picks)
        RetrievalPlan(s"nearest AS MATERIALIZED(SELECT $rankColumns,$distance AS distance FROM ${selected.sql})",selected.args)
    }
    val vectors=s"""publications AS MATERIALIZED($pub),wanted AS MATERIALIZED(SELECT (?::vector)::real[] AS coords),${vectorLeg.sql}"""
    val unionPicks=s"SELECT $pick FROM nearest"+words.fold("")(_ => s" UNION SELECT $pick FROM words")
    val evaluation=program.fold(RetrievalPlan("NULL::bigint",Nil))(_.evaluation)
    val veto=exclusion(request.excluded)
    val picked=if(manifest) {
      // Both cuts carry logical refs and physical addresses from the same publications snapshot.
      // Only lexical evaluation or a veto needs to fetch an already-selected payload again.
      val source=if(words.isEmpty) "nearest" else s"($unionPicks)"
      val payload=if(program.isEmpty && veto.sql=="false") "" else
        " JOIN pony_retrieval_mf_pieces ch ON ch.namespace=ids.namespace AND ch.part=ids.part AND ch.slot=ids.slot"
      val (distances,selectedDistance)=if(words.isEmpty) ("","ids.distance") else if(selection.nonEmpty)
        ("",s"CASE WHEN ids.compatible THEN $distance END AS distance")
      else (""" LEFT JOIN vector_universe v ON v.namespace=ids.namespace AND v.source_id=ids.source_id
           AND v.publication=ids.publication AND v.ordinal=ids.ordinal""","v.distance")
      val selected=pieceKeys.map("ids."+_).mkString(",")
      RetrievalPlan(s"SELECT $selected,ids.compatible,$selectedDistance,${evaluation.sql} AS word_credit FROM $source ids$payload$distances",evaluation.args)
    } else RetrievalPlan(s"""SELECT ${installedPieces.identity},s.compatible,v.distance,${evaluation.sql} AS word_credit
      FROM ($unionPicks) ids JOIN $chunks ch ON ch.namespace=? AND ch.id=ids.id
      JOIN publications s ON s.namespace=ch.namespace AND s.id=ch.source_id AND s.publication=ch.generation
      LEFT JOIN vector_universe v ON v.id=ch.id""",evaluation.args:+ns)
    val candidates=s"""candidates AS MATERIALIZED(${picked.sql} WHERE NOT (${veto.sql})),
      credited AS (SELECT *,coalesce(word_credit,0) AS credit,word_credit IS NOT NULL AS matched FROM candidates)"""
    val k=CandidatePolicy.reciprocalRankConstant
    val score=if(hybrid) s"""numbered AS (
        SELECT *,row_number() OVER(ORDER BY $byCredit) AS lr,row_number() OVER(ORDER BY distance NULLS LAST,$tie) AS vr FROM credited),
      scored AS (SELECT *,CASE WHEN credit>0 THEN 1::float8/($k+lr) ELSE 0::float8 END +
        CASE WHEN distance IS NOT NULL THEN 1::float8/($k+vr) ELSE 0::float8 END AS score FROM numbered)"""
    else "scored AS (SELECT *,1::float8-distance AS score FROM credited)"
    // A compatible word-only candidate must still have a real distance, even on a best-effort vector leg.
    val wordDistances=if(hybrid) " AND NOT EXISTS(SELECT 1 FROM candidates WHERE compatible AND distance IS NULL)" else ""
    val stats=s"vector_stats AS MATERIALIZED(SELECT $complete$wordDistances AS complete,(SELECT count(*) FROM nearest) AS leg_rows)"
    page(request,RetrievalPlan(s"WITH scoped AS MATERIALIZED(${sources.sql}),$vectors${words.fold("")(_.sql)},$candidates,$score,$stats",
      sources.args++profileArgs(profile)++List(wanted)++vectorLeg.args++words.toList.flatMap(_.args)++picked.args++veto.args),
      if(hybrid) "score DESC" else "distance","score DESC")
  }

  private def page(request: RankRequest,ranked: RetrievalPlan,witness: String,group: String): RetrievalPlan = {
    val cut=request.page match {
      case RankPage.WholeWindow => ""
      case RankPage.Page(offset,limit) => s" LIMIT $limit OFFSET $offset"
    }
    ranked.copy(sql=ranked.sql+s""",placed AS MATERIALIZED (
        SELECT *,row_number() OVER(PARTITION BY source_key ORDER BY $witness,$byTie) AS place FROM scored),
      leaders AS MATERIALIZED (SELECT source_key,score,credit FROM placed WHERE place=1),
      picked AS (SELECT source_key,row_number() OVER(ORDER BY $group,source_key) AS page_order
        FROM leaders ORDER BY $group,source_key$cut),
      result AS (SELECT $pieceColumns,matched,credit,distance,score,place,page_order FROM picked JOIN placed USING(source_key)
        WHERE place<=${request.perSource})
      SELECT stats.*,total,result.* FROM vector_stats stats CROSS JOIN (SELECT count(*) AS total FROM leaders) counted
      LEFT JOIN result ON stats.complete""")
  }

  def completed(request: RankRequest,profile: RetrievalProfile,wanted: VectorText,picks: Vector[RankCompletion.Pick]): RetrievalPlan =
    semantic(request,scoped(request.scope,request.sourceOrder),profile,wanted,Some(picks))

  def rank(request: RankRequest,profile: Option[RetrievalProfile],vector: Option[List[Double]]): RetrievalPlan = {
    val sources=scoped(request.scope,request.sourceOrder)
    if(request.mode==RetrievalMode.Lexical) lexical(request,sources)
    else {
      val p=profile.getOrElse(throw RetrievalError.unavailable(UnavailableReason.NotConfigured))
      val values=vector.getOrElse(throw RetrievalError.unavailable(UnavailableReason.EmbeddingFailed))
      semantic(request,sources,p,VectorText(ponygirls.retrieval.postgres.Vectors.sql(values,p.space.dimensions)),None)
    }
  }

  // One dependency-order program for scope and all clause filters, including shared routed roots. Keep each
  // source's registers local to its row; project the flags once rather than evaluating shared atoms per clause.
  private def memberScope(request: MembersRequest): RetrievalPlan = {
    val groups=request.scope.filters +: request.clauses.map(_.filters)
    if(groups.tail.forall(_.isEmpty)) {
      val sources=scoped(request.scope,request.sourceOrder)
      sources.copy(sql=s"SELECT selected.*,array_fill(true,ARRAY[${groups.size}]) AS permits FROM (${sources.sql}) selected")
    } else {
      import AttributeFilter.Step.*
      val sources=scoped(request.scope.copy(filters=Vector.empty),request.sourceOrder)
      val scopeProgram=AttributeFilter.compile(groups.head)
      RankingRead.checkScopeOperands(scopeProgram)
      val program=AttributeFilter.compile(groups.flatten)
      val atoms=Vector.newBuilder[RetrievalPlan]
      var number=0
      val code=program.steps.map {
        case Atom(leaf) => number+=1; atoms+=ScopeSql.filter(leaf,manifest); (number,0,0)
        case Both(left,right) => (left,right,1)
        case Either(left,right) => (left,right,0)
      }
      val clauseTests=atoms.result()
      val scopeLeaves=scopeProgram.steps.collect { case Atom(leaf) => leaf }
      val unionLeaves=program.steps.collect { case Atom(leaf) => leaf }
      val tests=unionLeaves.zip(clauseTests).map { (leaf,test) =>
        if(scopeLeaves.exists(_ eq leaf)) RankingRead.indivisible(test) else test
      }
      val grouped=groups.zipWithIndex.flatMap((fs,i) => Vector.fill(fs.size)(i+1))
      val sql=s"""SELECT s.*,flags.permits FROM (${sources.sql}) s CROSS JOIN LATERAL (
        WITH RECURSIVE input(atoms,lhs,rhs,is_and) AS MATERIALIZED (
          SELECT ${tests.map(_.sql).mkString("ARRAY[",",","]")},${RankingRead.indivisible("?::int[],?::int[],?::int[]")}),
        state(pc,regs) AS (SELECT 1,ARRAY[]::bool[] UNION ALL
          SELECT pc+1,regs || CASE WHEN rhs[pc]=0 THEN atoms[lhs[pc]]
            WHEN is_and[pc]=1 THEN (regs[abs(lhs[pc])]<>(lhs[pc]<0)) AND (regs[abs(rhs[pc])]<>(rhs[pc]<0))
            ELSE (regs[abs(lhs[pc])]<>(lhs[pc]<0)) OR (regs[abs(rhs[pc])]<>(rhs[pc]<0)) END
          FROM state CROSS JOIN input WHERE pc<=cardinality(lhs))
        SELECT ARRAY(SELECT coalesce(bool_and(regs[abs(ref)]<>(ref<0)),true)
          FROM generate_series(1,${groups.size}) AS g(i) LEFT JOIN unnest(${RankingRead.indivisible("?::int[],?::int[]")}) AS roots(kind,ref) ON kind=i
          GROUP BY i ORDER BY i) AS permits
        FROM state CROSS JOIN input WHERE pc=cardinality(lhs)+1 OFFSET 0) flags WHERE flags.permits[1]"""
      RetrievalPlan(sql,sources.args++tests.toList.flatMap(_.args)++List(Ints(code.map(_._1)),Ints(code.map(_._2)),Ints(code.map(_._3)),Ints(grouped),Ints(program.roots)))
    }
  }

  def members(request: MembersRequest): RetrievalPlan = {
    val sources=memberScope(request)
    val isHead=request.corpus==ValueCorpus.Heads
    val selected=if(isHead) s"heads AS MATERIALIZED($heads)" else s"publications AS MATERIALIZED(${publications("false")})"
    val tables=if(isHead) allHeads else List(installedPieces)
    val clauses=request.clauses.zipWithIndex.collect { case (clause,i) if clause.plan.plan.effective =>
      val word=new LexicalProgram(clause.plan.plan)
      val excluded=exclusion(clause.excluded)
      val branches=tables.map { t =>
        val admitted=s"s.permits[${i+2}]"
        val branch=matched(t.from,word,t.identity,admitted,false)
        if(excluded.args.isEmpty) branch
        else {
          // A hit on any piece of the selected head vetoes the whole head for this clause.
          val veto=if(isHead) s"""NOT EXISTS (SELECT 1 FROM ${t.table} ch
            WHERE ch.namespace=s.namespace AND ch.source_id=s.id AND (${excluded.sql}))""" else s"NOT (${excluded.sql})"
          RetrievalPlan(s"${branch.sql} AND $veto",branch.args++excluded.args)
        }
      }
      val matching=union(branches)
      matching.copy(sql=s"(SELECT DISTINCT ON(source_key) $pieceColumns,$i AS clause FROM (${matching.sql}) matched ORDER BY source_key,$byOrdinal)")
    }.toList
    val choices=if(clauses.nonEmpty) union(clauses) else RetrievalPlan(
      "SELECT NULL::text AS source_id,NULL::bytea AS source_key,NULL::text AS version,NULL::text AS publication,NULL::int AS ordinal,NULL::text AS chunk_id,NULL::bytea AS chunk_key,NULL::int AS clause WHERE false",Nil)
    RetrievalPlan(s"WITH scoped AS MATERIALIZED(${sources.sql}),$selected ${choices.sql}",sources.args++choices.args)
  }
}
