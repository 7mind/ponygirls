package chronicle

import chronicle.api.{ArchiveQuery,ArchiveResult,ArchiveSearchResult,SearchMode}
import izumi.functional.bio.{ApplicativeError2,F}

/** Preflight is pure. A cursor must be refused before a provider is asked; no store snapshot is held while it
  * answers. `execute` is the synchronous selection of a page under the authority current after embedding. */
private[chronicle] trait ArchivePage[A] {
  def reader: String
  def embeddings: List[String]
  def execute(currentReader: String,vectors: List[ArchiveVector]): A

  /** Both Archive surfaces refuse the entire page on any failed operand. Ordinary Search has a different rule. */
  final def embed[F[+_,+_]: ApplicativeError2](query: (String,String) => F[ArchiveModels.OperandFailed.type,List[Double]]): F[DomainError,List[ArchiveVector]] =
    F.traverse(embeddings)(text => query(reader,text).map(ArchiveVector(text,_)))
      .leftMap(_ => DomainError("unavailable","query embedding unavailable"))
}

private[chronicle] object ArchivePage {
  private final case class Legacy[A](reader: String,embeddings: List[String],select: (String,List[ArchiveVector]) => A) extends ArchivePage[A] {
    def execute(currentReader: String,vectors: List[ArchiveVector]): A = select(currentReader,vectors)
  }

  private def statements(index: ArchiveIndex,reader: String,q: ArchiveQuery,parsed: ParsedArchiveExpression): List[String] = {
    ArchivePaging.page(q.limit)
    ArchivePaging.decode(q,reader,ArchiveExpression.relevanceOrdered(q,parsed),index.ranking)
    if(parsed.mode==SearchMode.Lexical) Nil else parsed.textOperands
  }

  def browse(index: ArchiveIndex,reader: String,q: ArchiveQuery): ArchivePage[ArchiveResult] = index match {
    case door: ManifestArchiveDoor => door.planBrowse(reader,q)
    case _ =>
      val parsed=ArchiveExpression.parse(q.expression)
      Legacy(reader,statements(index,reader,q,parsed),(current,values) => index.browse(current,q,parsed,values))
  }

  /** A search answered by clauses uses its own ranking and embeds each distinct clause text once. A negated
    * text is no clause's text. A search answered by statements uses the list's plan. */
  def search(index: ArchiveIndex,reader: String,q: ArchiveQuery,budget: ReadBudget): ArchivePage[ArchiveSearchResult] = index match {
    case door: ManifestArchiveDoor => door.planSearch(reader,q,budget)
    case _ =>
      val parsed=ArchiveExpression.parse(q.expression)
      val terms=ArchiveClauses.route(q,parsed) match {
        case ClauseRoute.Statements => statements(index,reader,q,parsed)
        case ClauseRoute.Clauses(clauses) =>
          ArchivePaging.decode(q,reader,true,index.searchRanking)
          clauses.map(_.text).distinct
      }
      Legacy(reader,terms,(current,values) => index.sourceSearch(current,q,parsed,values,budget))
  }
}
