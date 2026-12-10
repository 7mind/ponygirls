package chronicle

import chronicle.api.SearchMode
import java.sql.{Connection,ResultSet}
import ponygirls.retrieval.{CandidateSql,CandidateVectors,RetrievalMode}

/** A word query of PostgreSQL: an SQL expression of the type `tsquery` over bound parameters, with its arguments.
  * The product's own code builds the expression; a typed text is one of the arguments, never part of the text. */
private[chronicle] final case class WordQuery(sql: String,args: List[Sql.Param])
/** The scope of an admission: `ids`, the scope's sessions as one `uuid[]` literal, and `visible`, the condition of
  * today's scoped leg on a session `s` and the metadata `r.metadata` of its published revision (the visibility and
  * the door's filter), with its arguments. */
private[chronicle] final case class ScopedSessions(ids: String,visible: SearchStatement)
/** What a door renders: `relation` is `admitted AS MATERIALIZED(…)`, one row a session that is admitted, with the
  * columns id, published, lineage, lineage_version. `filtered`: the door's filter leaves sessions out. */
private[chronicle] final case class Admission(relation: SearchStatement,filtered: Boolean,scope: Option[ScopedSessions])
/** Which pieces the word leg of a text takes (unit W of the campaign of 2026-12-08; the owner's answer Q142).
  * `Embedded`: the admitted pieces of a profile of the deployed embedding space. `Every`: every admitted piece of a
  * published generation, whatever its profile. A door names one for every text it builds; there is no default. */
private[chronicle] enum WordReach { case Embedded, Every }
/** One text. `mode`: Semantic or Hybrid. `words`: none in Semantic mode and for a text without a word. `reach`: the
  * pieces that the word leg of `words` takes. */
private[chronicle] final case class PieceText(mode: SearchMode,vector: List[Double],words: Option[WordQuery],reach: WordReach,excluded: List[WordQuery])
/** How the vector leg reaches its pieces: through the stored form's vector index with the admission inside the
  * walk; exactly, through the admitted sessions; exactly, over a scope's sessions. */
private[chronicle] enum VectorWay { case Index, Sessions, Scope }

/** The pieces of one text, for both search doors
  * (docs/drafts/20261208-0030-chronicle-one-retrieval-spec.md, section 4).
  *
  * A text names the reach of its word leg ([[WordReach]]; 4.4, "The reach", and OR.R52 there). Under
  * [[WordReach.Embedded]] every statement is, text and arguments, what it was before the value: the agents' door
  * names it, and what that door sends does not change. Under [[WordReach.Every]], for the web's door alone, the
  * word leg also takes the admitted pieces that have no vector of the deployed embedding space (a session that
  * waits after a change of the embedding model): such a piece is a candidate by its words alone, in no vector leg,
  * without a distance, scored by its lexical part alone ([[ponygirls.retrieval.CandidateVectors.Optional]]): the
  * reciprocal of 60 and its lexical rank where it has lexical credit, and 0 where its list satisfies the text
  * without a word of it (a text of negated terms alone). The wider reach drops one test, the profile's; who may
  * be found is decided by the admission and by the test of the published generation's piece, which stand in both
  * forms of the leg under either reach.
  *
  * What the wider reach changes for an embedded candidate (4.7; OR.R37): never its distance. The lexical ranks
  * are of all candidates, so its lexical rank is its rank under [[WordReach.Embedded]], later by the waiting
  * candidates that precede it by their words and earlier by the embedded matches that preceded it there and are
  * no longer taken; its vector rank is earlier by those of them that were nearer the query. Its score follows
  * the two ranks either way (lower, equal or higher), and the order of two embedded candidates can differ between
  * the reaches. Where at most a window of admitted pieces match the words no embedded match is lost: the
  * embedded candidates and their vector ranks are those of [[WordReach.Embedded]], and a lexical rank is later
  * by the waiting candidates before it alone. An embedded match is no longer taken, and is then a candidate
  * under [[WordReach.Embedded]] alone where the vector leg has it not, in two cases: with more than a window of
  * matches the window's best by words are taken of all matches, and a waiting piece can stand there in its
  * place; and a text can be under the bound under [[WordReach.Embedded]] and over it under [[WordReach.Every]],
  * which then takes no piece by its words alone. */
private[chronicle] final class PieceRetrieval(config: Config,budget: SemanticLegBudget,ranking: LexicalRanking) {
  private def space: Sql.Param = EmbeddingSpaceDescriptor.from(config.embedding).id
  private val window=SearchPolicy.candidatesPerLeg
  private val ties=SearchPolicy.tieBreakSql("ch.")
  private val listed=PostgresSearch.listed("ch")
  private def profile(row: String): String = IndexProfiles.compatibleSql(s"$row.profile")
  /** Whether the row `row` of the vector index or of the word index is an admitted piece: its session is one of
    * `admitted`, asked of the hashed ids, and then the row is a piece of that session's published generation. */
  private def admittedPiece(row: String): String = s"CASE WHEN $row.session_id IN (SELECT a.id FROM admitted a) THEN ${GenerationRows.publishedPiece(row)} END"
  /** The admitted sessions' pieces, each session's search rows asked for by its id. Argument: the space. */
  private def pieces(stored: StoredVector): String = {
    val (vector,sized)=stored match {
      case StoredVector.Piece => (",ch.embedding",s" AND vector_dims(ch.embedding)=${SearchPolicy.dimensions(config)}")
      case _: StoredVector.Text => ("","")
    }
    s"admitted c CROSS JOIN LATERAL(SELECT $listed$vector FROM ch_search_chunks ch WHERE ch.session_id=c.id AND ${GenerationRows.piece("c.published","c.lineage","c.lineage_version","ch")} AND ${profile("ch")}$sized OFFSET 0) ch"
  }
  /** The gate's number of a count that follows a walk: below every sum of recorded pieces, so that the gate ends
    * with the first admitted session that it reads, and chooses between two limits that are one. */
  private val belowEverySum = -1
  /** The admitted pieces, counted up to a limit that the statement chooses by the pieces that the publications of
    * the admitted sessions recorded: up to `within` where they sum to at most `gate`, up to `above` where they sum
    * to more. A session's number is the one that the publication of its published generation recorded
    * (`ch_generation_lineage.pieces`, since migration 028: [[PassageStorage.writeLineage]]), read by that
    * generation's key, where the generation's profile is of the deployed embedding space, the test that the count
    * makes of a row; none where it is of another space, whose pieces the count does not count; and none where no
    * number was recorded (a generation without a lineage, as a release before the migration published it). The
    * gate reads no search row. The numbers are added session by session, in the order in which `admitted` gives
    * its rows, and the gate ends with the session that takes the sum past `gate`: no number is negative, so the
    * sum of all is then above it too, and the gate asks `admitted` for no further row.
    *
    * One row: the count, and whether the recorded pieces were within the gate, which says which limit applied: a
    * count that stopped at `above` and a set of as many pieces counted up to `within` are one number. The sum is
    * an estimate and chooses the limit, never the route: nothing holds a recorded number equal to the search rows,
    * so a set is ranked exactly only where the count itself found it within the bound of its limit. `admitted` is
    * one relation, made as far as its two readers ask for rows; the gate reads it once, and the limit is computed
    * once a statement, not for a row.
    * Arguments: the admission's, the space, the gate's pieces, the space, the two limits. */
  private def counted(admission: Admission,stored: StoredVector,gate: Int,within: Int,above: Int): SearchStatement =
    SearchStatement(s"WITH ${admission.relation.sql},gate AS MATERIALIZED(SELECT NOT EXISTS(SELECT 1 FROM (SELECT sum((SELECT CASE WHEN ${profile("pg")} THEN coalesce((SELECT l.pieces FROM ch_generation_lineage l WHERE l.generation=pg.id),0) ELSE 0 END FROM ch_generations pg WHERE pg.id=t.published)) OVER (ROWS UNBOUNDED PRECEDING) AS held FROM admitted t) summed WHERE summed.held>?::bigint LIMIT 1) AS few) "+
      s"SELECT (SELECT count(*) FROM (SELECT 1 FROM ${pieces(stored)} LIMIT (SELECT CASE WHEN g.few THEN ?::bigint ELSE ?::bigint END FROM gate g)) visible),(SELECT g.few FROM gate g)",
      admission.relation.args++List[Sql.Param](space,gate,space,within,above))
  /** The count that precedes a walk, which every read under a filter sends: up to [[SemanticLeg.visibleCap]] of
    * the budget's `exactScanChunks` where the pieces that the publications of the filter's sessions recorded sum
    * to at most its `gatePieces`, and of its `gatedScanChunks` where they sum to more ([[SemanticLegBudget]] has
    * why). */
  def count(admission: Admission,stored: StoredVector): SearchStatement =
    counted(admission,stored,budget.gatePieces,SemanticLeg.visibleCap(budget.exactScanChunks),SemanticLeg.visibleCap(budget.gatedScanChunks))
  /** A count that follows a leg which came back short: up to `cap`, whatever the admitted sessions' publications
    * recorded. The same text, with both limits `cap`. */
  def count(admission: Admission,stored: StoredVector,cap: Int): SearchStatement = counted(admission,stored,belowEverySum,cap,cap)
  /** The vector leg in `way`: its text and its arguments. `lists`: the statement reads the candidates' lists. */
  private def nearest(admission: Admission,stored: StoredVector,way: VectorWay,lists: Boolean,queryVector: String): (String,List[Sql.Param]) = {
    val dimensions=SearchPolicy.dimensions(config)
    def fields(embedding: String): String = if(lists) s"ch.id,ch.generation,ch.session_id,ch.revision,$embedding" else s"$listed,NULL::tsvector AS document,$embedding"
    def scoped: ScopedSessions = admission.scope.getOrElse(throw DomainError("internal","the vector leg of a scope without a scope"))
    def visibleChunks(visible: String,vectors: String): String =
      s"ch_sources s JOIN ch_search_chunks ch ON ch.session_id=s.id CROSS JOIN LATERAL(${GenerationRows.publishedInfo("s.id","s.published","ch")}) r$vectors WHERE $visible AND ${profile("ch")}"
    val within=" AND ch.session_id=ANY(?::uuid[])"
    (stored,way) match {
      case (StoredVector.Piece,VectorWay.Index) =>
        (s"SELECT ${fields("ch.embedding")} FROM ch_search_chunks ch WHERE vector_dims(ch.embedding)=$dimensions AND ${profile("ch")} AND ${admittedPiece("ch")} ORDER BY ${CandidateSql.annDistance(dimensions,"ch.embedding")} LIMIT $window",List[Sql.Param](space,queryVector))
      case (text: StoredVector.Text,VectorWay.Index) =>
        (s"SELECT ${fields("v.embedding")} FROM ${text.nearest(s"${profile("ch")} AND ${admittedPiece("ch")}",ties,window)}",List[Sql.Param](space,queryVector))
      case (StoredVector.Piece,VectorWay.Sessions) =>
        (s"SELECT ${fields("ch.embedding")} FROM ${pieces(stored)} ORDER BY ch.embedding <=> ?::vector,$ties LIMIT $window",List[Sql.Param](space,queryVector))
      case (text: StoredVector.Text,VectorWay.Sessions) =>
        val referred=text.keyed("ch.id")
        (s"SELECT ${fields("ch.embedding")} FROM ${text.exact(s"$listed,v.embedding",pieces(stored)+referred,ties,window)}",List[Sql.Param](queryVector,space))
      case (StoredVector.Piece,VectorWay.Scope) =>
        (s"SELECT ${fields("ch.embedding")} FROM ${visibleChunks(scoped.visible.sql,"")} AND vector_dims(ch.embedding)=$dimensions$within ORDER BY ch.embedding <=> ?::vector,$ties LIMIT $window",scoped.visible.args++List[Sql.Param](space,scoped.ids,queryVector))
      case (text: StoredVector.Text,VectorWay.Scope) =>
        (s"SELECT ${fields("ch.embedding")} FROM ${text.exact(s"$listed,v.embedding",s"${visibleChunks(scoped.visible.sql,text.referred("ch.id"))}$within",ties,window)}",List[Sql.Param](queryVector)++scoped.visible.args++List[Sql.Param](space,scoped.ids))
    }
  }
  /** The word leg of `words`, after `ann`: the relations `form`, `reached`, `matched`, `worded` and `lexical`, and
    * their arguments. `matched` is at most `ranking.hybridPieces+1` admitted pieces of the reach whose list
    * satisfies the query, read in one of two forms that `form` chooses and nothing else depends on; `lexical` is
    * the best of them where they are at most `ranking.hybridPieces`, and empty where they are more.
    *
    * Under [[WordReach.Embedded]] the pieces are those of a compatible profile, the leg reads only where the
    * vector leg has a window (a shorter vector leg holds every such piece already), and each of `lexical` has its
    * stored vector. The text and the arguments are what they were before the reach had a name.
    *
    * Under [[WordReach.Every]] one test is dropped, the profile's, in both forms: the word index form tests no
    * profile of a list, and `reached` selects none. The admission, the test of the published generation's piece,
    * the choice of the form and the bound stand as they are. The leg reads wherever the text has a word: a piece
    * without a vector of the space is in no vector leg, however short. A row of `lexical` carries a vector only
    * where its piece has one of the deployed space, and is a row without one otherwise: of the form `piece` the
    * search row's vector where the row is of a profile of the space and of its dimensions (two spaces may have
    * equal dimensions, so the dimensions alone do not tell); of the form `text` the vector that its reference in
    * the space's own tables names, where it has one. */
  private def wordLeg(stored: StoredVector,reach: WordReach): (String,List[Sql.Param]) = {
    val asked="(SELECT a.query FROM asked a)"
    val every=reach==WordReach.Every
    val worded="(SELECT a.worded FROM asked a)"
    val gate=if(every) worded else s"$worded AND (SELECT count(*) FROM ann)>=$window"
    val byWords="(SELECT g.by_words FROM form g)"
    val dimensions=SearchPolicy.dimensions(config)
    // The vector of a row of `best`, the join that reaches it, and the join's arguments.
    val (bestVector,bestJoin,joined)=(stored,every) match {
      case (StoredVector.Piece,false) => ("vectors.embedding",s" JOIN ch_search_chunks vectors ON vectors.id=best.id AND vector_dims(vectors.embedding)=$dimensions",Nil)
      case (StoredVector.Piece,true) => ("vectors.embedding",s" LEFT JOIN ch_search_chunks vectors ON vectors.id=best.id AND vector_dims(vectors.embedding)=$dimensions AND ${profile("vectors")}",List[Sql.Param](space))
      case (text: StoredVector.Text,false) => ("v.embedding",text.referred("best.id"),Nil)
      case (text: StoredVector.Text,true) => ("v.embedding",s" LEFT JOIN ${text.pieces} referred ON referred.chunk=best.id LEFT JOIN ${text.vectors} v ON v.owner=referred.owner AND v.text_key=referred.text_key",Nil)
    }
    // The profile's test of each form, with its argument: the one test that the wider reach drops.
    val (ofProfile,listProfile,profiled)=if(every) ("","",Nil) else (PostgresSearch.compatibleProfiles,s" AND ${profile("w")}",List[Sql.Param](space,space))
    (s"form AS MATERIALIZED(SELECT 2*(SELECT count(*) FROM admitted)>=(SELECT count(*) FROM ch_sources p WHERE p.published IS NOT NULL) OR querytree($asked)='${PostgresSearch.unindexable}' OR pg_size_bytes(current_setting('work_mem'))<pg_size_bytes(?) AS by_words),"+
      PostgresSearch.reached("reached","admitted","",ofProfile,"admitted")+","+
      s"matched AS MATERIALIZED(SELECT m.* FROM (SELECT w.id,w.generation,w.session_id,w.revision,w.ordinal,w.words FROM ch_search_words w WHERE $gate AND $byWords$listProfile AND w.words @@ $asked AND ${admittedPiece("w")} "+
      s"UNION ALL SELECT r.id,r.generation,r.session_id,r.revision,r.ordinal,list.words FROM reached r JOIN ch_search_words list ON list.id=r.id WHERE $gate AND NOT $byWords AND (r.own OR ${GenerationRows.piece("NULL::uuid","r.lineage","r.lineage_version","r")})) m LIMIT ?),"+
      "worded AS MATERIALIZED(SELECT count(*)<=? AS own FROM matched),"+
      s"lexical AS MATERIALIZED(SELECT best.id,best.generation,best.session_id,best.revision,best.ordinal,best.words AS document,$bestVector FROM (SELECT m.* FROM matched m WHERE (SELECT own FROM worded) ORDER BY ts_rank_cd(m.words,$asked) DESC,${SearchPolicy.tieBreakSql("m.")} LIMIT $window) best$bestJoin)",
      List[Sql.Param](SearchPolicy.minimumListWorkMemory)++profiled++List[Sql.Param](ranking.hybridPieces+1L,ranking.hybridPieces.toLong)++joined)
  }
  /** "WITH admitted[, asked][, excluded], ann[, form, reached, matched, worded, lexical], candidates, ranked,
    * ranked2, scored, sessions": the relations of a search, without a final select. ann = true. In way `Scope`
    * `admitted` stands in the statement only where a word leg reads it. Under [[WordReach.Every]] a row of
    * `candidates`, `scored` and `sessions` may have no `embedding` and no `distance`, and its `vr` is not a rank
    * to read; that reach is refused, `internal`, for a text without a word query. */
  def candidates(admission: Admission,text: PieceText,stored: StoredVector,way: VectorWay): SearchStatement = {
    val mode=text.mode match {
      case SearchMode.Semantic => RetrievalMode.Semantic
      case SearchMode.Hybrid => RetrievalMode.Hybrid
      case SearchMode.Lexical => throw DomainError("internal","the retrieval of pieces has no lexical mode")
    }
    if(text.mode==SearchMode.Semantic && text.words.isDefined) throw DomainError("internal","a word query in semantic mode")
    if(text.reach==WordReach.Every && text.words.isEmpty) throw DomainError("internal","the wider reach of the word leg for a text without a word leg")
    val queryVector=PostgresSearch.queryVector(stored,text.vector,config)
    val lists=text.mode==SearchMode.Hybrid || text.excluded.nonEmpty
    val (nearer,nearerArgs)=nearest(admission,stored,way,lists,queryVector)
    val relations=List.newBuilder[String]; val args=List.newBuilder[Sql.Param]
    def relation(sql: String,of: List[Sql.Param]): Unit = { relations+=sql; args++=of }
    if(way!=VectorWay.Scope || text.words.isDefined) relation(admission.relation.sql,admission.relation.args)
    text.words.foreach { words =>
      relation(s"asked AS MATERIALIZED(SELECT t.query,t.together,t.query::text=t.together::text AS plain,numnode(t.query)>0 AS worded FROM (SELECT w.query,CASE WHEN ${PostgresSearch.phrased("w.query")} AND querytree(w.query)<>'${PostgresSearch.unindexable}' THEN ${PostgresSearch.together("querytree(w.query)")} ELSE w.query END AS together FROM (SELECT ${words.sql} AS query) w) t)",words.args)
    }
    if(text.excluded.nonEmpty) relation(s"excluded AS MATERIALIZED(SELECT x.query FROM (VALUES ${text.excluded.map(query => s"(${query.sql})").mkString(",")}) x(query) WHERE numnode(x.query)>0)",text.excluded.flatMap(_.args))
    relation(if(lists) s"ann AS MATERIALIZED(SELECT near.id,near.generation,near.session_id,near.revision,list.ordinal,list.words AS document,near.embedding FROM ($nearer) near JOIN ch_search_words list ON list.id=near.id)" else s"ann AS MATERIALIZED($nearer)",nearerArgs)
    text.words.foreach { _ => val (leg,legArgs)=wordLeg(stored,text.reach); relation(leg,legArgs) }
    val query=if(text.words.isDefined) "(SELECT a.query FROM asked a)" else "NULL::tsquery"
    val legs=if(text.words.isDefined) "SELECT * FROM ann UNION SELECT * FROM lexical" else "SELECT * FROM ann"
    val kept=if(text.excluded.nonEmpty) " WHERE NOT EXISTS(SELECT 1 FROM excluded x WHERE u.document @@ x.query)" else ""
    relation(s"candidates AS(SELECT u.*,$query AS query FROM ($legs) u$kept)",Nil)
    // A candidate of the wider reach may have no vector: the fusion's second form of the hybrid score.
    val fusion=text.reach match {
      case WordReach.Embedded => CandidateSql.rerankCtes(mode,"session_id",PostgresSearch.vectorType(stored),SearchPolicy.tieBreak,lexical=Some("query"))
      case WordReach.Every => CandidateSql.rerankCtes(mode,"session_id",PostgresSearch.vectorType(stored),SearchPolicy.tieBreak,lexical=Some("query"),vectors=CandidateVectors.Optional)
    }
    relation(fusion,List(queryVector))
    SearchStatement("WITH "+relations.result().mkString(","),args.result(),ann=true)
  }
  /** Chooses the way, sends `select(candidates(…))` and completes the leg or refuses, in the door's transaction
    * after the reads before a leg. Under a scope: the scope's ranking, complete or `unavailable` at the deadline.
    * Under a filter without a scope: the count first, read against the exact bound of the limit that the count's
    * statement applied, then the leg as [[SemanticLeg.counted]] decides. Else as [[SemanticLeg.complete]] decides.
    * `annRows`: the rows of the leg in an execution's rows. */
  def run[A](c: Connection,admission: Admission,text: PieceText,stored: StoredVector)(select: SearchStatement => SearchStatement)(read: ResultSet => A)(annRows: List[A] => Long): List[A] = {
    def execute(way: VectorWay): List[A] = { val statement=select(candidates(admission,text,stored,way)); Sql.rows(c,statement.sql,statement.args*)(read) }
    def way(pass: LegPass): VectorWay = pass match { case LegPass.Index => VectorWay.Index; case LegPass.Exact => VectorWay.Sessions }
    // A count's row: the pieces counted, and whether the admitted sessions' recorded pieces were within the gate.
    def sized(statement: SearchStatement): (Long,Boolean) = Sql.one(c,statement.sql,statement.args*)(r => (r.getLong(1),r.getBoolean(2))).get
    def visible(cap: Int): Long = sized(count(admission,stored,cap))._1
    if(admission.scope.isDefined) SemanticLeg.scoped(execute(VectorWay.Scope))
    else if(admission.filtered) {
      val (size,few)=sized(count(admission,stored))
      SemanticLeg.counted(c,budget,size,if(few) budget.exactScanChunks else budget.gatedScanChunks)(visible)(pass => execute(way(pass)))(annRows)
    }
    else SemanticLeg.complete(c,budget,List(()))(passes => execute(way(passes.getOrElse((),LegPass.Index))))(rows => Map(() -> annRows(rows)))((_,cap) => visible(cap))
  }
}
