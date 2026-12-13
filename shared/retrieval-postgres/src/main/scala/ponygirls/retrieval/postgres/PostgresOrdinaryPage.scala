package ponygirls.retrieval.postgres

import ponygirls.retrieval.{Vectors as _,*}
import java.sql.{Connection,ResultSet}

private[postgres] final class PostgresOrdinaryPage(adapter: PostgresRetrieval) {
  import Jdbc.*
  import adapter.{allowed,authorization,candidatesPerLeg,checkedOne,controlsIndexing,gatedLimit,guard,isManifest,legacy,ns,profile,readChunk,requireRule,scan,transaction}

  private def rankingLimit(mode: RetrievalMode): Int = if(mode==RetrievalMode.Hybrid) candidatesPerLeg*2 else candidatesPerLeg
  private def directThreshold(query: RetrievalQuery): Option[Int] = scan match {
    case SemanticScan.Adaptive(threshold) if !isManifest && query.mode!=RetrievalMode.Lexical && query.among.isEmpty => Some(threshold)
    case _ => None
  }
  /** The pre-existing non-Direct route, from a count bounded at threshold + 1. In controlled stores hidden data cannot force ANN:
    * `counted` is the query's scope there. The count reads no vector (a vector is stored out of line, and a test of
    * its dimensions fetches it for every row counted). */
  private def exactScan(c: Connection,counted: String,countedArgs: List[Value]): Boolean = scan match {
    case SemanticScan.Exact => true
    case SemanticScan.Adaptive(exactScanChunks) =>
      val (scope,args)=if(controlsIndexing) (counted,countedArgs) else ("ch.namespace=?",List[Value](ns))
      checkedOne(c,false,s"SELECT count(*) FROM (SELECT 1 FROM pony_retrieval_chunks ch WHERE $scope LIMIT ?) bounded",(args:+(exactScanChunks.toLong+1))*)(_.getLong(1)).exists(_<=exactScanChunks)
  }
  private def validText(text: String): Unit = RetrievalChecks(!text.contains('\u0000'),"invalid","invalid retrieval query")
  private def wordProgram(text: String): LexicalProgram = {
    validText(text)
    new LexicalProgram(ponygirls.retrieval.lexical.LexicalRule.compileWeb(text))
  }
  private[postgres] def plan(c: Connection,query: RetrievalQuery,vector: Option[List[Double]]): RetrievalPlan = {
    transaction(c)
    RetrievalChecks(query.text.length<=RetrievalUnit.MaxQueryLength && query.offset>=0 && query.limit>=1,"invalid","invalid retrieval query")
    val semantic=query.mode!=RetrievalMode.Lexical
    RetrievalChecks(!semantic || query.offset<rankingLimit(query.mode),"invalid","offset exceeds candidate ranking window")
    val scoped=Option.when(isManifest || !legacy(query))(ScopeSql.sources(ns,query.scope,false,isManifest))
    val threshold=directThreshold(query)
    val g=guard(false)
    val earlyGate=if(threshold.nonEmpty) s"gate AS MATERIALIZED(${g.sql})," else ""
    val withScope=scoped.fold("WITH ")(p => s"WITH scoped AS MATERIALIZED(${p.sql}),")+earlyGate
    val sourceTable=if(scoped.isEmpty) "pony_retrieval_sources s" else "scoped s"
    val chunkTable=if(isManifest) "pony_retrieval_mf_read_chunks" else "pony_retrieval_chunks"
    val headTable=if(isManifest) chunkTable else "pony_retrieval_head_chunks"
    val generations=if(isManifest) "pony_retrieval_mf_read_generations" else "pony_retrieval_generations"
    val headHasParked=controlsIndexing && !isManifest
    val rankTie=if(isManifest) "rank_ordinal NULLS LAST,rank_id" else "ordinal"
    val tieFields=if(isManifest) ",rank_ordinal,rank_id" else ""
    val tieProjection=if(isManifest) ",CASE WHEN ch.legacy_tie THEN ch.tie_ordinal ELSE ch.ordinal END AS rank_ordinal,"+
      s"${ManifestEncoding.chunkTieKey("ch.chunk_id")} AS rank_id" else ""
    val (scope,scopeArgs)=if(scoped.isEmpty) authorization(query) else ("true",Nil)
    def scopedChunks(table: String,predicate: String): String =
      s"scoped s CROSS JOIN LATERAL(SELECT * FROM $table lookup WHERE lookup.namespace=s.namespace AND $predicate OFFSET 0) ch"
    val headScope=if(controlsIndexing) s"$scope AND ${allowed("s.owner_keys")}" else scope
    val (sql,args,pending)=if(!semantic) {
      val word=wordProgram(query.text)
      def branch(table: String, parked: Boolean): RetrievalPlan = {
        val isHead=if(!controlsIndexing) "true" else if(parked) "s.head_parked" else "NOT s.head_parked"
        val from=if(scoped.isEmpty) s"$table ch JOIN pony_retrieval_sources s ON s.namespace=ch.namespace AND s.id=ch.source_id"
          else scopedChunks(table,"lookup.source_id=s.id")
        RetrievalPlan(s"""SELECT ch.source_id COLLATE "C" AS source_id,ch.ordinal,s.version,s.head_generation AS generation,
          NULL::text AS profile,NULL::text AS space,$parked AS parked,${word.evaluation.sql} AS score$tieProjection
          FROM $from
          WHERE $headScope AND $isHead AND ${word.narrow.sql}""",word.evaluation.args++scopeArgs++word.narrow.args)
      }
      val branches=List(branch(headTable,false))++Option.when(headHasParked)(branch("pony_retrieval_parked_chunks",true))
      (s"${withScope}scored AS MATERIALIZED(${branches.map(_.sql).mkString(" UNION ALL ")}),sessions AS(SELECT DISTINCT ON(source_id) * FROM scored WHERE score IS NOT NULL ORDER BY source_id,score DESC,$rankTie)",
        branches.flatMap(_.args),RetrievalPlan("SELECT 0::bigint AS n",Nil))
    } else {
      val p=profile.getOrElse(throw RetrievalError.unavailable(UnavailableReason.NotConfigured))
      val v=VectorText(Vectors.sql(vector.getOrElse(throw RetrievalError.unavailable(UnavailableReason.EmbeddingFailed)),p.space.dimensions))
      validText(query.text)
      // Declared partial readiness: in-scope sources whose current head has no publication under the active profile.
      val pending=if(isManifest) RetrievalPlan("SELECT 0::bigint AS n",Nil) else RetrievalPlan(s"SELECT count(*) AS n FROM $sourceTable WHERE $headScope AND NOT EXISTS(SELECT 1 FROM $generations g WHERE g.namespace=s.namespace AND g.id=s.published AND g.version=s.version AND g.profile=? AND ${allowed("g.owner_keys")})",scopeArgs:+p.id)
      // The indexed version's owners may differ from the current head's, even when it still serves pending replacement.
      val publication=if(threshold.nonEmpty) s" AND EXISTS(SELECT FROM $generations pg WHERE pg.namespace=ch.namespace AND pg.id=ch.generation AND pg.source_id=ch.source_id AND pg.profile=ch.profile AND pg.space=? AND ${allowed("pg.owner_keys")})"
        else if(controlsIndexing) s" AND EXISTS(SELECT 1 FROM $generations pg WHERE pg.namespace=ch.namespace AND pg.id=ch.generation AND ${allowed("pg.owner_keys")})" else ""
      val publicationArgs=Option.when(threshold.nonEmpty)(p.space.id).toList
      // OFFSET 0 keeps live visibility/filter checks inside the ordered index scan before LIMIT.
      val authorized=s"(SELECT true FROM pony_retrieval_sources s WHERE s.namespace=ch.namespace AND s.id=ch.source_id AND s.published=ch.generation AND $scope$publication OFFSET 0)"
      val advancedAdmission=if(scoped.isEmpty) "" else " AND ch.source_id IN (SELECT id FROM scoped)"
      val publishedChunks=scopedChunks(chunkTable,"lookup.generation=s.published AND lookup.source_id=s.id")
      val base=s"ch.namespace=? AND vector_dims(ch.embedding)=${p.space.dimensions} AND ch.profile=? AND $authorized$advancedAdmission"
      val storedBinding=if(isManifest) s" AND ch.space=? AND vector_dims(ch.embedding)=${p.space.dimensions}" else ""
      val storedArgs=Option.when(isManifest)(p.space.id).toList
      val baseArgs=List[Value](ns,p.id)++scopeArgs++publicationArgs
      // A chunk of the profile has the profile's dimensions (`accept` takes no other vector for a job of the profile,
      // `publish` writes a job's accepted vectors under it): the count is `base` without the test that the partial
      // HNSW index needs, as the exact scan is.
      val exact=query.among.nonEmpty || (threshold.isEmpty &&
        (if(scoped.isEmpty) exactScan(c,s"ch.namespace=? AND ch.profile=? AND $authorized",baseArgs) else scan==SemanticScan.Exact))
      val publishedFrom=if(scoped.isEmpty) s"$chunkTable ch JOIN pony_retrieval_sources s ON s.namespace=ch.namespace AND s.id=ch.source_id AND s.published=ch.generation" else publishedChunks
      val choice=threshold.map { bound =>
        // Count chunks, not graph identities. Legacy uncontrolled requests count their namespace;
        // the other requests count only the references they could emit. Neither count reads vectors.
        val (from,predicate,args)=if(scoped.isEmpty && !controlsIndexing)
          (s"$chunkTable ch","ch.namespace=?",List[Value](ns))
        else (publishedFrom,s"ch.namespace=? AND ch.profile=? AND $scope$publication",baseArgs)
        RetrievalPlan(s"""scan_choice AS MATERIALIZED(SELECT CASE WHEN (SELECT rule_ok FROM gate) THEN
          (SELECT count(*) FROM (SELECT 1 FROM $from WHERE $predicate LIMIT ?) bounded)<=? END AS use_exact),""",
          args++List[Value](bound.toLong+1,bound.toLong))
      }.orElse((scoped,scan) match {
        case (Some(_),SemanticScan.Adaptive(bound)) if query.among.isEmpty =>
          Some(RetrievalPlan(s"scan_choice AS MATERIALIZED(SELECT count(*)<=? AS use_exact FROM (SELECT 1 FROM $publishedChunks WHERE ch.profile=?$publication LIMIT ?) bounded),",
            List[Value](bound.toLong,p.id,bound.toLong+1)))
        case _ => None
      })
      if(threshold.isEmpty && !exact) CandidateSql.configureStatements.foreach(exec(c,_))
      val annGate=threshold.map(_ => DirectAnnScan.gate(p.space.dimensions,"(SELECT NOT use_exact FROM scan_choice)"))
      // The window keeps each authorized source's best chunk. The exact scan orders every chunk by the reranking distance,
      // which no index serves, over the authorization join: the window is the nearest sources. The HNSW scan keeps the
      // distinct sources among its first candidatesPerLeg*annChunksPerCandidate chunks; sources with more near chunks than
      // that can still fill the read.
      val originalQuery="(SELECT v FROM wanted)"
      def exactLeg(when: String): RetrievalPlan = {
        RetrievalPlan(s"""SELECT ch.id,ch.source_id COLLATE "C" AS source_id,ch.ordinal$tieProjection,ch.embedding <=> $originalQuery AS distance FROM $publishedFrom WHERE ch.namespace=? AND ch.profile=? AND $scope$publication$when$storedBinding""",baseArgs++storedArgs)
      }
      def approximateLeg(when: String): RetrievalPlan = {
        val fetched=candidatesPerLeg.toLong*PostgresCandidatePolicy.annChunksPerCandidate
        RetrievalPlan(s"""SELECT id,source_id,ordinal$tieFields,embedding <=> $originalQuery AS distance FROM (
          SELECT ch.id,ch.source_id COLLATE "C" AS source_id,ch.ordinal$tieProjection,ch.embedding,${CandidateSql.annDistance(p.space.dimensions,"ch.embedding")} AS approximate
          FROM $chunkTable ch WHERE $base$when ORDER BY approximate FETCH FIRST $fetched ROWS WITH TIES) tied
          ORDER BY approximate,source_id,$rankTie LIMIT $fetched""",v::baseArgs)
      }
      val vectorLeg=if(choice.nonEmpty) {
        val nearest=exactLeg(" AND (SELECT use_exact FROM scan_choice)")
        val approximate=if(annGate.nonEmpty) {
          val sources=if(scoped.nonEmpty) RetrievalPlan("SELECT * FROM scoped",Nil)
            else RetrievalPlan(s"SELECT s.* FROM pony_retrieval_sources s WHERE $scope",scopeArgs)
          DirectAnnScan.leg(ns,p,v,sources,allowed,candidatesPerLeg.toLong*PostgresCandidatePolicy.annChunksPerCandidate)
        } else approximateLeg(" AND (SELECT NOT use_exact FROM scan_choice)")
        RetrievalPlan(s"${nearest.sql} UNION ALL (${approximate.sql})",nearest.args++approximate.args)
      } else if(exact) exactLeg("") else approximateLeg("")
      // Half precision chooses what is fetched, never which fetched chunk represents its source.
      val ann=s"wanted AS MATERIALIZED(SELECT ?::vector AS v),ann_scan AS MATERIALIZED(${vectorLeg.sql}),ann_best AS(SELECT DISTINCT ON(source_id) id,source_id,ordinal$tieFields,distance FROM ann_scan ORDER BY source_id,distance,$rankTie),ann AS(SELECT id FROM ann_best ORDER BY distance,source_id,$rankTie LIMIT $candidatesPerLeg)"
      val program=Option.when(query.mode==RetrievalMode.Hybrid)(wordProgram(query.text))
      val evaluation=program.fold(RetrievalPlan("0::bigint",Nil))(_.evaluation)
      val (legs,legArgs)=program.filter(_.positive) match {
        case Some(word) =>
          val (from,predicate)=if(scoped.isEmpty) ("pony_retrieval_chunks ch",base)
            else (publishedChunks,s"ch.namespace=? AND ch.profile=?$publication$storedBinding")
          val leg=s""",matched AS MATERIALIZED(SELECT ch.id,ch.source_id COLLATE "C" AS source_id,ch.ordinal$tieProjection,${evaluation.sql} AS credit
            FROM $from WHERE $predicate AND ${word.narrow.sql}),
            lexical AS(SELECT id FROM matched WHERE credit>0 ORDER BY credit DESC,source_id,$rankTie LIMIT $candidatesPerLeg),
            candidates AS(SELECT id FROM ann UNION SELECT id FROM lexical)"""
          (leg,evaluation.args++baseArgs++storedArgs++word.narrow.args)
        case None => (",candidates AS(SELECT id FROM ann)",Nil)
      }
      val ranked=s""",ranked AS MATERIALIZED(SELECT ch.id,ch.source_id COLLATE "C" AS source_id,ch.ordinal,g.version,ch.generation,ch.profile,g.space,
        coalesce(${evaluation.sql},0) AS credit,ch.embedding <=> $originalQuery AS distance$tieProjection FROM candidates w
        JOIN $chunkTable ch ON ch.namespace=? AND ch.id=w.id JOIN $generations g ON g.namespace=ch.namespace AND g.id=ch.generation)"""
      val k=CandidatePolicy.reciprocalRankConstant
      val scoring=if(query.mode==RetrievalMode.Semantic) ",scored AS(SELECT *,1::float8-distance AS score FROM ranked)" else
        s""",numbered AS(SELECT *,row_number() OVER(ORDER BY credit DESC,source_id,$rankTie) AS lr,row_number() OVER(ORDER BY distance,source_id,$rankTie) AS vr FROM ranked),
          scored AS(SELECT *,CASE WHEN credit>0 THEN 1::float8/($k+lr) ELSE 0::float8 END + 1::float8/($k+vr) AS score FROM numbered)"""
      (s"$withScope${choice.fold("")(_.sql)}${annGate.fold("")(_.sql+",")}$ann$legs$ranked$scoring,sessions AS(SELECT DISTINCT ON(source_id) * FROM scored ORDER BY source_id,score DESC,$rankTie)",
        choice.toList.flatMap(_.args)++annGate.toList.flatMap(_.args)++List[Value](v)++vectorLeg.args++legArgs++evaluation.args++List[Value](ns),pending)
    }
    // One statement: the pending count shares the snapshot of the ranked page.
    val payload="chunk_id,body,provenance,segments"
    val fetch=if(semantic) s"SELECT $payload FROM $chunkTable WHERE namespace=? AND id=page.id" else {
      val where="namespace=? AND source_id=page.source_id AND ordinal=page.ordinal"
      s"SELECT $payload FROM $headTable WHERE $where AND NOT page.parked"+
        (if(headHasParked) s" UNION ALL SELECT $payload FROM pony_retrieval_parked_chunks WHERE $where AND page.parked" else "")
    }
    val fetchArgs=if(!semantic && headHasParked) List(ns,ns) else List(ns)
    val lateGate=if(threshold.isEmpty) s",gate AS MATERIALIZED(${g.sql})" else ""
    val state=if(threshold.nonEmpty) ",ann_gate.state AS ann_state" else ""
    val join=if(threshold.nonEmpty) " CROSS JOIN ann_gate" else ""
    val limit=if(threshold.nonEmpty)
      s"LIMIT CASE WHEN gate.rule_ok AND (ann_gate.state IS NULL OR ann_gate.state='${ManifestAnnIndex.State.Ready}') THEN NULL::bigint ELSE 0::bigint END"
    else gatedLimit
    val page=sql+s""",result_entities AS MATERIALIZED(SELECT * FROM sessions),pending AS(${pending.sql})$lateGate
      SELECT gate.rule_ok$state,answer.* FROM gate$join LEFT JOIN LATERAL(
        SELECT counted.total,pending.n AS pending,page.*,ch.* FROM pending CROSS JOIN (SELECT count(*) AS total FROM result_entities) counted
        LEFT JOIN LATERAL(SELECT * FROM result_entities ORDER BY score DESC,source_id LIMIT ? OFFSET ?) page ON true
        LEFT JOIN LATERAL($fetch) ch ON true $limit) answer ON true ORDER BY answer.score DESC,answer.source_id"""
    val (before,after)=if(threshold.nonEmpty) (g.args,Nil) else (Nil,g.args)
    RetrievalPlan(page,scoped.toList.flatMap(_.args)++before++args++pending.args++after++List[Value](query.limit,query.offset)++fetchArgs)
  }
  def search(c: Connection,query: RetrievalQuery,vector: Option[List[Double]]): RetrievalPage = {
    val compiled=plan(c,query,vector)
    val semantic=query.mode!=RetrievalMode.Lexical
    def decode(r: ResultSet): (Long,Long,Option[RetrievalHit]) = {
      requireRule(r.getBoolean("rule_ok"))
      val hit=Option(r.getString("source_id")).map { id => RetrievalHit(unkey(id),unkey(r.getString("version")),r.getString("generation"),Option(r.getString("profile")),Option(r.getString("space")),readChunk(r),r.getDouble("score")) }
      (r.getLong("total"),r.getLong("pending"),hit)
    }
    val result=if(directThreshold(query).nonEmpty) DirectAnnScan.read(c,profile.get.space.dimensions,compiled)(decode)
      else rows(c,compiled.sql,compiled.args*)(decode)
    RetrievalPage(result.flatMap(_._3),result.head._1,if(semantic) CountScope.CandidateWindow else CountScope.ExactMatches,if(semantic) Some(rankingLimit(query.mode)) else None,result.head._2)
  }
}
