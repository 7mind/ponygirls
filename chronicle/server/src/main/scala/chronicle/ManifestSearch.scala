package chronicle

import chronicle.api.*
import io.circe.Json
import java.nio.charset.StandardCharsets.UTF_8
import java.time.Clock
import java.util.UUID
import ponygirls.retrieval.*
import ponygirls.retrieval.lexical.{LexicalRule,WordCandidates}
import scala.concurrent.duration.FiniteDuration

/** MCP search on the pieces index. Only the authority and payload access are specific to the joined store. */
private[chronicle] abstract class ManifestSearch(within: FiniteDuration,clock: Clock) extends SearchIndex {
  import ManifestSearch.*
  Check(within.length>0,"config","search index deadline must be positive")

  protected def joined[A](budget: ReadBudget)(work: Snapshot => A): A

  private def read[A](budget: ReadBudget)(work: Snapshot => A): A = try joined(budget)(work) catch {
    case error: RetrievalError => error.reason match {
      case Some(UnavailableReason.IndexingPolicyChanged) => throw DomainError("unavailable",AccessEpochs.indexingChanged)
      case Some(reason) => throw DomainError("unavailable",reason.text)
      case None if error.code=="invalid" || error.code=="read-budget" => throw DomainError(error.code,error.detail)
      case None => throw DomainError("projection","search index could not confirm its projection")
    }
  }
  // An impossible account key is an empty corpus, not an invalid request to this door.
  private def readerKey(reader: String): Boolean = reader.nonEmpty && !reader.contains('\u0000') &&
    RetrievalChecks.idWithinBound(reader) && UTF_8.newEncoder().canEncode(reader)

  private def scope(state: Snapshot,reader: String,filter: SearchFilter,asked: SessionScope): Option[RetrievalScope] = {
    SessionScopePolicy.validate(asked)
    val filters=SessionProjection.publishedFilters(filter)
    Option.when(readerKey(reader)) {
      val among=SessionProjection.among(asked,if(asked.isEmpty) Set.empty else state.resolve(reader,asked))
      RetrievalScope(SourceAdmission.Reader(reader),filters,false,EpochSeconds.fromInstant(clock.instant()),among)
    }
  }
  private def valuesBudget(budget: ReadBudget): ValuesBudget = budget match {
    case ReadBudget.Unrestricted => ValuesBudget.Unrestricted
    case ReadBudget.Admitted(admission) => ValuesBudget.Admitted(within,admission.consume)
  }
  def search(reader: String,q: SearchQuery,asked: SessionScope,vector: Option[List[Double]],budget: ReadBudget): SearchResult =
    read(budget) { state =>
      SearchPolicy.validateQuery(q,false)
      val mode=q.mode match {
        case SearchMode.Lexical => RetrievalMode.Lexical
        case SearchMode.Semantic => RetrievalMode.Semantic
        case SearchMode.Hybrid => RetrievalMode.Hybrid
      }
      val stored=Option.when(mode!=RetrievalMode.Lexical) {
        Check(readerKey(reader),"unauthorized","owner disabled")
        state.semantic(reader)
      }
      val in=scope(state,reader,q.filter,asked)
      val wanted=stored.map { (form,dimensions) =>
        val values=vector.getOrElse(throw DomainError("unavailable","query embedding unavailable"))
        form match {
          case StoredVector.Piece => SearchPolicy.queryVector(values,dimensions); values
          case text: StoredVector.Text => text.query(values).toList.map(_.toDouble)
        }
      }
      val words=Option.when(mode!=RetrievalMode.Semantic)(LexicalRule.compileWeb(q.query))
      val ranked=in.fold(Ranked(Nil,0L,CountScope.ExactMatches,None,None)) { selected =>
        val request=RankRequest(selected,mode,words,Vector.empty,HybridReach.Embedded,WordCandidates.BoundedPieces,
          SemanticWindow.Chunks,RankRequest.SemanticScan.Completed,SourceOrder.Utf8,1,RankPage.Page(q.offset,q.limit),ReadDeadline.Within(within))
        state.index(_.rank(request,wanted))
      }
      val total=TagSearchPolicy.count(ranked.total)
      val refs=ranked.refs.map { ref =>
        val session=uuid(ref.source)
        val chunk=uuid(ref.chunkId)
        val head=state.pieces.manifestHead(ref.source).filter(h => h.pin.version==ref.version && ref.publication.forall(_==h.pin.id) &&
          (mode==RetrievalMode.Lexical || ref.publication.nonEmpty))
          .getOrElse(mismatch())
        val bound=state.bind(reader,session,chunk,ref.ordinal,head,ref.score)
        if(!bound.view.generationId.exists(_.toString==ref.version.takeWhile(_!='.'))) mismatch()
        bound
      }
      budget.admit(if(refs.isEmpty) referenceBytes(total,None) else ReadSources.sum(refs.map(ref => referenceBytes(total,Some(ref)))))
      refs.foreach(state.checkView(reader,_))
      budget.admit(state.payloadBytes(reader,refs))
      val exact=mode==RetrievalMode.Lexical
      SearchResult(state.fetch(reader,refs),total,if(exact) SearchCountScope.ExactMatches else SearchCountScope.CandidateWindow,
        ranked.rankingLimit.map(TagSearchPolicy.count))
    }

  def embeddingProgress(reader: String): EmbeddingProgress = read(ReadBudget.unrestricted)(_.progress(reader))
  def facets(reader: String,f: SearchFilter,asked: SessionScope,budget: ReadBudget): FacetsResult = read(budget) { state =>
    if(readerKey(reader)) state.requireCurrent(reader)
    val in=scope(state,reader,f,asked)
    import SessionProjection.Keys.*
    val fields=Vector(publishedProject,publishedBranch,publishedTag).zipWithIndex.map((key,kind) => FacetField(kind,key.key,SearchPolicy.facetValuesPerField))
    val rows=in.fold { budget.admit(0L); List.empty[FacetValueCount] } { selected =>
      state.values(_.facets(FacetsQuery(selected,ValueCorpus.Publications,fields,valuesBudget(budget))))
    }
    def values(kind: Int): List[Facet] = rows.collect { case row if row.kind==kind => Facet(row.value.value,TagSearchPolicy.count(row.count)) }
    FacetsResult(values(0),values(1),values(2))
  }
  def tags(reader: String,q: TagSearchQuery,budget: ReadBudget): List[Facet] = {
    TagSearchPolicy.validate(q); SearchPolicy.validate(q.filter); SessionScopePolicy.validate(q.scope)
    read(budget) { state =>
      if(readerKey(reader)) state.requireCurrent(reader)
      val in=scope(state,reader,q.filter,q.scope)
      val after=q.afterTag.map(raw => ValueCursor.ByValue(AttributeValue(raw)))
      in.fold { budget.admit(0L); List.empty[Facet] } { selected =>
        state.values(_.values(ValuesQuery(selected,ValueCorpus.Publications,SessionProjection.Keys.publishedTag.key,ValueOrder.ByValue,
          after,Some(q.query),q.limit,valuesBudget(budget)))).map(row => Facet(row.value.value,TagSearchPolicy.count(row.count)))
      }
    }
  }
}

private[chronicle] object ManifestSearch {
  final case class Ref(session: UUID,view: ContentView,chunk: UUID,slot: Int,score: Double)
  trait Snapshot {
    def pieces: RetrievalReads
    def index[A](read: RetrievalReads => A): A = read(pieces)
    def values[A](read: RetrievalReads => List[A]): List[A] = index(read)
    def resolve(reader: String,asked: SessionScope): Set[UUID]
    def semantic(reader: String): (StoredVector,Int)
    def progress(reader: String): EmbeddingProgress
    def requireCurrent(reader: String): Unit
    def bind(reader: String,session: UUID,chunk: UUID,slot: Int,head: ManifestHead,score: Double): Ref
    def checkView(reader: String,ref: Ref): Unit
    def payloadBytes(reader: String,refs: List[Ref]): Long
    def fetch(reader: String,refs: List[Ref]): List[SearchHit]
  }
  def mismatch(): Nothing = throw DomainError("projection","search hit does not match its installed publication")
  private def uuid(raw: String): UUID = try {
    val id=UUID.fromString(raw)
    if(id.toString!=raw) mismatch()
    id
  } catch { case _: IllegalArgumentException => mismatch() }
  private def referenceBytes(total: Int,ref: Option[Ref]): Long = JsonUtf8Size(Json.obj(
    "total"->Json.fromInt(total),"id"->ref.fold(Json.Null)(r => Json.fromString(r.chunk.toString)),
    "generation"->ref.flatMap(_.view.generationId).fold(Json.Null)(id => Json.fromString(id.toString)),
    "session_id"->ref.fold(Json.Null)(r => Json.fromString(r.session.toString)),
    "revision"->ref.fold(Json.Null)(r => Json.fromInt(r.view.revision)),"score"->ref.fold(Json.Null)(r => Json.fromDoubleOrNull(r.score))))
}
