package chronicle

import chronicle.api.*
import java.time.Instant
import java.util.UUID
import scala.collection.mutable.ListBuffer
import scala.concurrent.duration.*
import ponygirls.retrieval.*
import ponygirls.retrieval.lexical.LexicalRule
import ManifestArchiveInterfaces.*

private[chronicle] object ManifestArchiveListDummy {
  final case class Head(row: ArchiveRow,readers: Set[String],consent: Boolean,generatedTags: List[String],parked: Boolean) {
    def fields: ArchiveRow = row.copy(
      head=if(consent) row.head else row.head.copy(indexedRevision=None),
      publishedView=row.publishedView.filter(_ => consent),
      publishedFormat=row.publishedFormat.filter(_ => consent),
      tags=ArchiveRows.tags(row.head.metadata.tags++generatedTags.filter(_ => consent)),
      headJob=row.headJob.map { job =>
        if(job.state==JobState.Running && (parked || !consent))
          job.copy(state=JobState.Queued,attempts=math.max(0,job.attempts-1),completedWindows=0,totalWindows=None)
        else job
      })
  }
  final case class Posting(address: Address,segments: Vector[String],vector: Option[List[Double]],tieOrdinal: Option[Int]) {
    val doc=LexicalRule.analyze(segments)
  }
  final case class Data(heads: Vector[Head],postings: Vector[Posting],authority: Map[(ValueCorpus,UUID,Int),Authority],
    revisions: Map[(UUID,Int),ArchiveRow],standing: (StoredVector,Int),unknownOwners: Set[String],pendingOwners: Set[String],
    payloads: Map[Address,PieceRead])

  enum Event {
    case Embedding(reader: String,text: String)
    case Enter(reader: String,page: Page,budget: ReadBudget)
    case Time(value: EpochSeconds)
    case Standing(owners: Set[String])
    case OpenFields, OpenHydration, Browse, FinishClauses
    case Qualify(formula: ArchiveExpression,ids: QualifyingIds)
    case Remaining(value: ReadDeadline)
    case Fold(request: MembersRequest)
    case Cut(request: RankRequest,ids: Option[QualifyingIds],vector: List[Double])
    case Refs(result: Ranked)
    case Finish(facts: Facts)
    case Anchor(session: UUID,revision: Int)
    case Bind(address: Address)
    case Payload(bound: Bound)
    case Built(page: ArchiveResult)
    case Exit
    case Epoch(fresh: Long)
  }

  val readTime=EpochSeconds.fromInstant(Instant.parse("2026-02-01T00:00:00Z"))
  val allowance=8.seconds
}

/** A field store and an index over separate fixture data. Not a simulation of SQL or transaction isolation. */
private[chronicle] final class ManifestArchiveListDummy(data: ManifestArchiveListDummy.Data,
  changeEpoch: Boolean=false,failCut: Option[Int]=None) extends Joined {
  import ManifestArchiveListDummy.*
  import Event.*

  private val trace=ListBuffer.empty[Event]
  def events: List[Event] = trace.toList
  def embed(reader: String,text: String)(vector: => List[Double]): ArchiveVector = {
    trace+=Embedding(reader,text)
    ArchiveVector(text,vector)
  }
  private var active=false
  private var epoch=0L

  protected def read[A](reader: String,page: Page,budget: ReadBudget)(work: ReadUnit => A): A = {
    require(!active,"nested Archive read")
    active=true
    val thread=Thread.currentThread()
    var open=true
    val pinnedEpoch=epoch
    trace+=Enter(reader,page,budget)
    val readable=data.heads.filter(_.readers(reader))
    val rows=readable.map(h => h.row.head.id -> h.fields).toMap
    val heads=data.heads.map(h => h.row.head.id -> h).toMap
    val query=page.query
    var elapsed=Duration.Zero
    var cuts=0
    def record(event: Event): Unit = {
      require(open && Thread.currentThread()==thread,"read unit used outside its callback")
      trace+=event
    }
    def indexed(scope: RetrievalScope,corpus: ValueCorpus): Vector[Posting] = {
      val account=scope.admission match {
        case SourceAdmission.Reader(account) => account
        case _ => throw DomainError("invalid","expected reader admission")
      }
      require(scope.filters.isEmpty,"dummy has no indexed attributes")
      data.postings.filter { p =>
        p.address.corpus==corpus && p.address.incarnation.live && scope.among.forall(_.values(p.address.session.toString)) &&
          heads.get(p.address.session).exists(h => h.readers(account) && h.consent)
      }
    }
    def address(corpus: ValueCorpus,source: String,version: String,publication: Option[String],slot: Int,id: String): Address = {
      val session=UUID.fromString(source)
      data.postings.iterator.map(_.address).find { a =>
        a.incarnation.live && a.corpus==corpus && a.session==session && a.version==version &&
          a.publication==publication && a.slot==slot && a.id==id
      }.getOrElse(throw DomainError("projection","missing fixture installation"))
    }
    val hydrationRead=new Hydration {
      def bind(selected: Address): Bound = {
        record(Bind(selected))
        val authority=data.authority.getOrElse((selected.corpus,selected.session,selected.slot),
          throw DomainError("projection","unknown selection"))
        ManifestArchiveRules.bind(selected,authority.copy(authorized=authority.authorized && rows.contains(selected.session) && heads(selected.session).consent))
      }
      def piece(ref: Bound): PieceRead = {
        record(Payload(ref))
        data.payloads.getOrElse(ref.address,throw DomainError("projection","unknown payload"))
      }
    }
    def build(facts: Facts): Selection = {
      val words=facts.words.groupBy(_.source)
      val candidates=facts.candidates.groupBy(_.ref.source)
      val ranked=ArchiveExpression.relevanceOrdered(query,page.parsed)
      val scores=ManifestArchiveRules.listScores(page.parsed,facts)
      val column=ArchiveRows.ordering(query.sort,query.direction)
      val recency=ArchiveRows.ordering(ArchiveSort.LastTimestamp,SortDirection.Desc)
      def score(row: ArchiveRow)=scores(row.head.id.toString)
      val matched=rows.valuesIterator.filter { row =>
        val source=row.head.id.toString
        val terms=(words.getOrElse(source,Vector.empty).map(_.index)++candidates.getOrElse(source,Vector.empty).map(_.index)).toSet
        ManifestArchiveRules.listMatches(page.parsed,true,row,terms)
      }.toList
      val ordered=if(ranked) matched.sortWith { (a,b) =>
        val byScore=score(a).compareTo(score(b))
        byScore>0 || (byScore==0 && recency.lt(a,b))
      } else matched.sorted(using column)
      val remaining=page.cursor.fold(ordered) { position =>
        if(ranked) {
          val boundary=new java.math.BigDecimal(position.relevanceScore.get)
          ordered.filter { row =>
            val byScore=score(row).compareTo(boundary)
            byScore<0 || (byScore==0 && ArchiveRows.after(ArchiveSort.LastTimestamp,SortDirection.Desc,position.last,position.id)(row))
          }
        } else {
          val last=position.anchor.fold(position.last) { anchor =>
            record(Anchor(position.id,anchor.revision))
            val revision=rows.get(position.id).flatMap { current =>
              if(current.head.revision==anchor.revision) Some(current) else data.revisions.get(position.id -> anchor.revision)
            }.getOrElse(throw DomainError("conflict","sort cursor anchor unavailable; restart query"))
            RevisionSortAnchor.resolve(anchor,ArchiveRows.key(query.sort,revision).map(_.text))
          }
          ordered.filter(ArchiveRows.after(query.sort,query.direction,last,position.id))
        }
      }
      val cut=remaining.take(query.limit+1)
      val selected=cut.take(query.limit)
      val next=Option.when(cut.size>query.limit) {
        val last=selected.last
        if(ranked) ManifestArchiveRules.listCursor(query,reader,score(last),ArchiveRows.key(ArchiveSort.LastTimestamp,last).map(_.text),last.head.id)
        else ArchivePaging.cursor(query,reader,ArchiveRows.key(query.sort,last).map(_.text),last.head.id,last.head.revision)
      }
      val positives=ArchiveExpression.positiveTerms(page.parsed).toSet
      val bound=selected.map { row =>
        val source=row.head.id.toString
        val w=words.getOrElse(source,Vector.empty).filter(w => positives(w.index)).map { w =>
          w.index -> hydrationRead.bind(address(w.corpus,w.source,w.version,w.publication,w.hit.ordinal,w.hit.chunkId))
        }
        val s=candidates.getOrElse(source,Vector.empty).filter(c => positives(c.index)).map { c =>
          val r=c.ref
          (c.index,r.distance.get,hydrationRead.bind(address(ValueCorpus.Publications,r.source,r.version,r.publication,r.ordinal,r.chunkId)))
        }
        val head=w.exists(_._2.address.corpus==ValueCorpus.Heads)
        val piece=w.exists(_._2.address.corpus==ValueCorpus.Publications) || s.nonEmpty
        (w.map(_._2)++s.map(_._3)).foreach { b =>
          val expected=if(b.address.corpus==ValueCorpus.Heads) Some(row.head.view) else row.publishedView
          Check(expected.contains(b.view),"projection","selection not in this row's serving view")
        }
        val delivered=row.copy(tags=ArchiveRows.shown(row.tags),matchedView=ManifestArchiveRules.matchedView(row,head,piece))
        val places=ManifestArchiveRules.listPlaces(page.parsed,w.toList,s.toList)
        ManifestArchiveRules.checkPlaces(delivered,places)
        delivered -> places
      }
      val scope=ManifestArchiveRules.countScope(page)
      val result=ArchiveResult(bound.map(_._1),matched.size.toLong,next,scope,
        Option.when(scope==ArchiveTextScope.BoundedCandidateSets)(CandidatePolicy.candidatesPerLeg),ranked)
      record(Built(result))
      Selection(result,bound.collect { case (row,places) if places.nonEmpty => row.head.id -> places }.toMap)
    }
    val fieldRead=new Fields {
      def browse(): ArchiveResult = { record(Browse); build(Facts(Vector.empty,Vector.empty)).page }
      def qualifyingIds(formula: ArchiveExpression): QualifyingIds = {
        require(!formula.containsText,"field restriction contains text")
        val ids=rows.valuesIterator.filter(row => formula.evaluate(_ => false,ArchiveRows.holds(_,row))).map(_.head.id.toString).toVector.sorted
        record(Qualify(formula,ids))
        ids
      }
      def finishList(facts: Facts): Selection = { record(Finish(facts)); build(facts) }
      def finishClauses(facts: Facts): Selection = { record(FinishClauses); throw DomainError("internal","not a table route") }
    }
    val unit=new ReadUnit {
      def now: EpochSeconds = { record(Time(readTime)); readTime }
      def remaining: ReadDeadline = {
        elapsed+=1.millis
        val next=ReadDeadline.Within(allowance-elapsed)
        record(Remaining(next)); next
      }
      def fields: Fields = { record(OpenFields); fieldRead }
      def hydration: Hydration = { record(OpenHydration); hydrationRead }
      def semantic(): (StoredVector,Int) = {
        val owners=readable.filter(_.consent).map(_.row.head.ownerId).toSet+reader
        record(Standing(owners))
        Check(!owners.exists(data.unknownOwners),"unavailable","unknown embedding standing")
        Check(!owners.exists(data.pendingOwners),"embedding-change","pending embedding standing")
        data.standing
      }
      def members[B](request: MembersRequest,initial: B)(append: (B,MemberRef) => B): B = {
        record(Fold(request))
        require(request.clauses.forall(c => c.filters.isEmpty && c.excluded.isEmpty),"dummy folds table terms only")
        val postings=indexed(request.scope,request.corpus).groupBy(_.address.session.toString)
        postings.toList.sortBy((source,_) => request.sourceOrder.key(source)).foldLeft(initial) { case (acc,(source,items)) =>
          val hits=request.clauses.zipWithIndex.flatMap { (clause,i) =>
            items.filter(p => LexicalRule.matches(clause.plan,p.doc)).minByOption(p => (p.address.slot,p.address.id))
              .map(p => MemberMatch(i,p.address.slot,p.address.id))
          }
          val key=items.head.address
          if(hits.isEmpty) acc else append(acc,MemberRef(source,key.version,key.publication,hits))
        }
      }
      def rank(request: RankRequest,ids: Option[QualifyingIds],vector: List[Double]): Ranked = {
        record(Cut(request,ids,vector))
        cuts+=1
        if(failCut.contains(cuts)) throw RetrievalError.unavailable(UnavailableReason.Incomplete)
        require(request.mode==RetrievalMode.Semantic && request.plan.isEmpty && request.window==SemanticWindow.Chunks &&
          request.page==RankPage.WholeWindow,"dummy ranks table windows only")
        val restriction=ids.map(_.toSet)
        val nearest=indexed(request.scope,ValueCorpus.Publications).filter(p => restriction.forall(_(p.address.session.toString)))
          .flatMap(p => p.vector.map(v => p -> Vectors.cosineDistance(v,vector)))
          .sortBy((p,distance) => (distance,request.sourceOrder.key(p.address.session.toString),p.tieOrdinal.isEmpty,p.tieOrdinal,p.address.id))
          .take(CandidatePolicy.candidatesPerLeg)
        val visible=nearest.filterNot((p,_) => request.excluded.exists(LexicalRule.matches(_,p.doc)))
        val groups=visible.groupBy(_._1.address.session).toList.sortBy { (session,pieces) =>
          (pieces.head._2,request.sourceOrder.key(session.toString))
        }
        val refs=groups.flatMap { (_,group) =>
          group.take(request.perSource).zipWithIndex.map { case ((p,distance),i) =>
            val a=p.address
            RankedRef(a.session.toString,a.version,a.publication,a.slot,a.id,false,0L,Some(distance),1.0-distance,i+1)
          }
        }
        val result=Ranked(refs,groups.size.toLong,CountScope.CandidateWindow,
          Some(CandidatePolicy.candidatesPerLeg.toLong),Some(nearest.size.toLong))
        record(Refs(result))
        result
      }
    }
    val result=try work(unit) finally { open=false; active=false; trace+=Exit }
    if(changeEpoch) epoch+=1L
    trace+=Epoch(epoch)
    Check(epoch==pinnedEpoch,"unavailable",AccessEpochs.indexingChanged)
    result
  }
}
