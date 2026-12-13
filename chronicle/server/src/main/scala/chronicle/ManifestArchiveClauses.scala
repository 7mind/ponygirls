package chronicle

import chronicle.api.*
import ponygirls.retrieval.{RetrievalError,UnavailableReason}
import ManifestArchiveInterfaces.*

private[chronicle] object ManifestArchiveClauses {
  final class Prepared private[ManifestArchiveClauses](val reader: String,val page: Page)

  /** The caller dispatches Statements to the shared list plan and embeds page.embeddings once. */
  def preflight(reader: String,query: ArchiveQuery): Prepared = {
    val page=ManifestArchiveRules.page(Surface.Cards,reader,query)
    // Column seek and ranked timestamps accept the same numeric spelling. Validate the former
    // with the existing numeric decoder, without replacing the original column position.
    if(ArchiveRows.numeric(query.sort)) page.cursor.filter(p => p.relevanceScore.isEmpty && p.last.nonEmpty).foreach { position =>
      val ranking=ManifestArchiveRules.listRanking
      val numeric=ArchivePaging.relevanceCursor(query,reader,ranking,"0",position.last,position.id)
      ArchivePaging.decode(query.copy(cursor=Some(numeric)),reader,true,ranking)
    }
    new Prepared(reader,page)
  }

  def execute(joined: Joined,prepared: Prepared,vectors: List[ArchiveVector],caller: ReadBudget): ArchiveSearchResult = {
    val page=prepared.page
    Check(page.route!=ClauseRoute.Statements,"internal","archive clause execution requires a clause plan")
    val calls=ManifestArchiveRules.calls(page)
    cards(joined,prepared,caller) { state =>
      val windows=state.windows.getOrElse(throw DomainError("projection","missing archive ranking capability"))
      val (form,dimensions)=windows.standing
      // Convert all distinct inputs before any cut, even inputs whose restriction will be empty.
      val compared=page.embeddings.map { text =>
        val values=vectors.find(_.operand==text).getOrElse(throw DomainError("unavailable","query embedding unavailable")).values
        val vector=form match {
          case StoredVector.Piece => SearchPolicy.queryVector(values,dimensions); values
          case stored: StoredVector.Text => stored.query(values).toList.map(_.toDouble)
        }
        text -> vector
      }.toMap
      val fields=state.fields
      val ids=ManifestArchiveRules.restrictions(calls)(fields.qualifyingIds)
      val candidates=calls.windows.iterator.flatMap { window =>
        windows.rank(window,ids.get(window.fields),compared(window.text)).refs.iterator.map(Candidate(window.index,_))
      }.toVector
      val words=calls.members.iterator.flatMap { batch =>
        val found=Vector.newBuilder[Word]
        state.members(batch,found)((acc,ref) => acc ++= ManifestArchiveRules.words(batch,ref)).result()
      }.toVector
      fields.finishClauses(Facts(words,candidates))
    }
  }

  /** Shared by both cards routes: one admission for fields and hydration, one result check before
    * the joined adapter's fresh epoch fence. The adapter owns the remaining/statement deadlines. */
  def cards(joined: Joined,prepared: Prepared,caller: ReadBudget)(select: Snapshot => Selection): ArchiveSearchResult = {
    try joined.joined(prepared.reader,prepared.page,ArchiveSearchPolicy.budget(caller)) { state =>
      val selected=select(state)
      val rows=selected.page.rows.map { row =>
        val places=selected.places.getOrElse(row.head.id,Nil)
        ManifestArchiveRules.checkPlaces(row,places)
        row.head.id -> places
      }
      val evidence=rows.map { (id,places) =>
        var remaining=ArchiveSearchPolicy.maximumMatches
        val shown=places.iterator.takeWhile(_ => remaining>0).flatMap { place =>
          val matches=ManifestArchiveRules.places(place,state.hydration.piece(place.ref),remaining)
          remaining-=matches.size
          matches
        }.toList
        ArchiveSearchEvidence(id,shown)
      }
      ArchiveSearchPolicy.result(ArchiveSearchResult(selected.page,evidence))
    } catch {
      case RetrievalError(_,detail,Some(UnavailableReason.DeadlineExceeded)) => throw DomainError("deadline",detail)
      case RetrievalError(_,_,Some(UnavailableReason.IndexingPolicyChanged)) => throw DomainError("unavailable",AccessEpochs.indexingChanged)
      case RetrievalError(_,_,Some(reason)) => throw DomainError("unavailable",reason.text)
      case RetrievalError(code,detail,None) if code=="invalid" || code=="read-budget" => throw DomainError(code,detail)
      case _: RetrievalError => throw DomainError("projection","archive index could not confirm its projection")
      case error if StorageFailure.classOf(error).contains(StorageFailureClass.DeadlineExceeded) =>
        throw DomainError("deadline","archive search statement deadline exceeded")
    }
  }
}
