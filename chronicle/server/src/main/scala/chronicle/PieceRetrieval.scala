package chronicle

import chronicle.api.SearchMode
import java.sql.{Connection,ResultSet}
import ponygirls.retrieval.{CandidateSql,RetrievalMode}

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
/** One text. `mode`: Semantic or Hybrid. `words`: none in Semantic mode and for a text without a word. */
private[chronicle] final case class PieceText(mode: SearchMode,vector: List[Double],words: Option[WordQuery],excluded: List[WordQuery])
/** How the vector leg reaches its pieces: through the stored form's vector index with the admission inside the
  * walk; exactly, through the admitted sessions; exactly, over a scope's sessions. */
private[chronicle] enum VectorWay { case Index, Sessions, Scope }

/** The pieces of one text, for both search doors
  * (docs/drafts/20261208-0030-chronicle-one-retrieval-spec.md, section 4). */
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
  /** The admitted pieces, counted to SemanticLeg.visibleCap(budget). */
  def count(admission: Admission,stored: StoredVector): SearchStatement =
    SearchStatement(s"WITH ${admission.relation.sql} SELECT count(*) FROM (SELECT 1 FROM ${pieces(stored)} LIMIT ?) visible",admission.relation.args++List[Sql.Param](space,SemanticLeg.visibleCap(budget)))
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
        val referred=s" CROSS JOIN LATERAL(SELECT p.owner,p.text_key FROM ${text.pieces} p WHERE p.chunk=ch.id OFFSET 0) referred CROSS JOIN LATERAL(SELECT t.embedding FROM ${text.vectors} t WHERE t.owner=referred.owner AND t.text_key=referred.text_key OFFSET 0) v"
        (s"SELECT ${fields("ch.embedding")} FROM ${text.exact(s"$listed,v.embedding",pieces(stored)+referred,ties,window)}",List[Sql.Param](queryVector,space))
      case (StoredVector.Piece,VectorWay.Scope) =>
        (s"SELECT ${fields("ch.embedding")} FROM ${visibleChunks(scoped.visible.sql,"")} AND vector_dims(ch.embedding)=$dimensions$within ORDER BY ch.embedding <=> ?::vector,$ties LIMIT $window",scoped.visible.args++List[Sql.Param](space,scoped.ids,queryVector))
      case (text: StoredVector.Text,VectorWay.Scope) =>
        (s"SELECT ${fields("ch.embedding")} FROM ${text.exact(s"$listed,v.embedding",s"${visibleChunks(scoped.visible.sql,text.referred("ch.id"))}$within",ties,window)}",List[Sql.Param](queryVector)++scoped.visible.args++List[Sql.Param](space,scoped.ids))
    }
  }
  /** "WITH admitted, ann, candidates, ranked, ranked2, scored, sessions": the relations of a search, without a
    * final select. ann = true. In way `Scope` the statement has no `admitted`. */
  def candidates(admission: Admission,text: PieceText,stored: StoredVector,way: VectorWay): SearchStatement = {
    val mode=text.mode match {
      case SearchMode.Semantic => RetrievalMode.Semantic
      case SearchMode.Hybrid => RetrievalMode.Hybrid
      case SearchMode.Lexical => throw DomainError("internal","the retrieval of pieces has no lexical mode")
    }
    if(text.words.isDefined || text.excluded.nonEmpty) ???
    val queryVector=PostgresSearch.queryVector(stored,text.vector,config)
    val lists=text.mode==SearchMode.Hybrid || text.excluded.nonEmpty
    val (nearer,nearerArgs)=nearest(admission,stored,way,lists,queryVector)
    val relations=List.newBuilder[String]; val args=List.newBuilder[Sql.Param]
    def relation(sql: String,of: List[Sql.Param]): Unit = { relations+=sql; args++=of }
    if(way!=VectorWay.Scope) relation(admission.relation.sql,admission.relation.args)
    relation(if(lists) s"ann AS MATERIALIZED(SELECT near.id,near.generation,near.session_id,near.revision,list.ordinal,list.words AS document,near.embedding FROM ($nearer) near JOIN ch_search_words list ON list.id=near.id)" else s"ann AS MATERIALIZED($nearer)",nearerArgs)
    relation("candidates AS(SELECT u.*,NULL::tsquery AS query FROM (SELECT * FROM ann) u)",Nil)
    relation(CandidateSql.rerankCtes(mode,"session_id",PostgresSearch.vectorType(stored),SearchPolicy.tieBreak,lexical=Some("query")),List(queryVector))
    SearchStatement("WITH "+relations.result().mkString(","),args.result(),ann=true)
  }
  /** Chooses the way, sends `select(candidates(…))` and completes the leg or refuses. */
  def run[A](c: Connection,admission: Admission,text: PieceText,stored: StoredVector)(select: SearchStatement => SearchStatement)(read: ResultSet => A)(annRows: List[A] => Long): List[A] = ???
}
