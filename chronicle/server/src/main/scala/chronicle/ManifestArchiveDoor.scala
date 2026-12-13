package chronicle

import cats.effect.IO
import cats.syntax.all.*
import chronicle.api.{ArchiveQuery,ArchiveResult,ArchiveSearchResult}
import ManifestArchiveInterfaces.Joined

private[chronicle] object ManifestArchiveDoor {
  /** Plan before calling the provider, then run with supplied vectors inside the caller's read access. */
  final class Prepared[A] private[ManifestArchiveDoor](reader: String,val embeddings: List[String],run: List[ArchiveVector] => A) {
    def embed(query: (String,String) => IO[List[Double]]): IO[List[ArchiveVector]] =
      embeddings.traverse(text => IO.defer(query(reader,text)).map(ArchiveVector(text,_)))
        .handleErrorWith(_ => IO.raiseError(DomainError("unavailable","query embedding unavailable")))

    def execute(currentReader: String,vectors: List[ArchiveVector]): A = {
      Check(currentReader==reader,"unauthorized","archive reader changed after planning")
      run(vectors)
    }
  }
}

/** The shared Archive implementation, independent of selector and embedding provider. */
private[chronicle] final class ManifestArchiveDoor(joined: Joined,lookup: (String,String,ReadBudget) => List[ProducerSession]) extends ArchiveIndex {
  import ManifestArchiveDoor.Prepared

  def ranking: ArchiveRanking = ManifestArchiveRules.listRanking
  def searchRanking: ArchiveRanking = ManifestArchiveRules.clauseRanking

  def planBrowse(reader: String,query: ArchiveQuery): Prepared[ArchiveResult] = {
    val prepared=ManifestArchiveList.preflight(reader,query)
    new Prepared(reader,prepared.embeddings,vectors => ManifestArchiveList.execute(joined,prepared,vectors,ReadBudget.unrestricted))
  }

  def planSearch(reader: String,query: ArchiveQuery,budget: ReadBudget): Prepared[ArchiveSearchResult] = {
    val prepared=ManifestArchiveClauses.preflight(reader,query)
    val run: List[ArchiveVector] => ArchiveSearchResult = prepared.page.route match {
      case ClauseRoute.Statements => vectors =>
        ManifestArchiveClauses.cards(joined,prepared,budget)(ManifestArchiveList.selection(prepared.page,vectors))
      case ClauseRoute.Clauses(_) => vectors => ManifestArchiveClauses.execute(joined,prepared,vectors,budget)
    }
    new Prepared(reader,prepared.page.embeddings,run)
  }

  def browse(reader: String,query: ArchiveQuery,parsed: ParsedArchiveExpression,vectors: List[ArchiveVector]): ArchiveResult =
    planBrowse(reader,query).execute(reader,vectors)

  def sourceSearch(reader: String,query: ArchiveQuery,parsed: ParsedArchiveExpression,vectors: List[ArchiveVector],budget: ReadBudget): ArchiveSearchResult =
    planSearch(reader,query,budget).execute(reader,vectors)

  def producerSessions(reader: String,producerSessionId: String,budget: ReadBudget): List[ProducerSession] =
    lookup(reader,producerSessionId,budget)
}
