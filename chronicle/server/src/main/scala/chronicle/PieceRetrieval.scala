package chronicle

import chronicle.api.SearchMode
import java.sql.{Connection,ResultSet}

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
  /** The admitted pieces, counted to SemanticLeg.visibleCap(budget). */
  def count(admission: Admission,stored: StoredVector): SearchStatement = ???
  /** The relations of a search, without a final select. */
  def candidates(admission: Admission,text: PieceText,stored: StoredVector,way: VectorWay): SearchStatement = ???
  /** Chooses the way, sends `select(candidates(…))` and completes the leg or refuses. */
  def run[A](c: Connection,admission: Admission,text: PieceText,stored: StoredVector)(select: SearchStatement => SearchStatement)(read: ResultSet => A)(annRows: List[A] => Long): List[A] = ???
}
