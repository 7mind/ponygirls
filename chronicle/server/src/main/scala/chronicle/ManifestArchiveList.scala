package chronicle

import chronicle.api.{ArchiveQuery,ArchiveResult}
import ManifestArchiveInterfaces.*

/** The unbound table route. The caller embeds the preflight's texts once, before entering the store. */
private[chronicle] object ManifestArchiveList {
  final class Prepared private[ManifestArchiveList](
    private[ManifestArchiveList] val reader: String,
    private[ManifestArchiveList] val page: Page,
    private[ManifestArchiveList] val calls: Calls
  ) {
    def embeddings: List[String] = page.embeddings
  }

  def preflight(reader: String,query: ArchiveQuery): Prepared = {
    val page=ManifestArchiveRules.page(Surface.Table,reader,query)
    new Prepared(reader,page,ManifestArchiveRules.calls(page))
  }

  def execute(joined: Joined,prepared: Prepared,vectors: List[ArchiveVector],budget: ReadBudget): ArchiveResult = {
    val selected=selection(prepared.page,prepared.calls,vectors)
    joined.joined(prepared.reader,prepared.page,budget)(snapshot => selected(snapshot).page)
  }

  /** For the Statements route of cards: keep its preflight page and use its already-open snapshot. */
  def selection(page: Page,vectors: List[ArchiveVector]): Snapshot => Selection =
    selection(page,ManifestArchiveRules.calls(page),vectors)

  private def selection(page: Page,calls: Calls,vectors: List[ArchiveVector]): Snapshot => Selection = {
    val supplied=vectors.iterator.map(v => v.operand -> v.values).toMap
    val raw=page.embeddings.map(text => text -> supplied.getOrElse(text,
      throw DomainError("unavailable","query embedding unavailable")))
    snapshot => {
      val fields=snapshot.fields
      if(page.parsed.terms.isEmpty) Selection(fields.browse(),Map.empty)
      else {
        val windows=snapshot.windows
        val compared=windows.fold(Map.empty[String,List[Double]]) { capable =>
          val (form,dimensions)=capable.standing
          raw.iterator.map { (text,values) =>
            val vector=form match {
              case StoredVector.Piece => SearchPolicy.queryVector(values,dimensions); values
              case stored: StoredVector.Text => stored.query(values).toList.map(_.toDouble)
            }
            text -> vector
          }.toMap
        }
        val ids=ManifestArchiveRules.restrictions(calls)(fields.qualifyingIds)
        val words=calls.members.foldLeft(Vector.empty[Word]) { (initial,batch) =>
          snapshot.members(batch,initial)((acc,ref) => acc ++ ManifestArchiveRules.words(batch,ref))
        }
        val candidates=calls.windows.iterator.flatMap { window =>
          val capable=windows.getOrElse(throw DomainError("internal","missing archive semantic standing"))
          capable.rank(window,ids.get(window.fields),compared(window.text)).refs.iterator.map(Candidate(window.index,_))
        }.toVector
        fields.finishList(Facts(words,candidates))
      }
    }
  }
}
