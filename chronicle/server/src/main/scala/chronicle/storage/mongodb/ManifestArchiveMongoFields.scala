package chronicle.storage.mongodb

import chronicle.*
import chronicle.api.*
import io.circe.Json
import java.math.{BigDecimal as Decimal}
import java.util.UUID
import ponygirls.retrieval.{RankedRef,ValueCorpus}
import ManifestArchiveInterfaces.*

/** Field evaluation stays in the MongoDB adapter, on its own authoritative column projections. */
private[mongodb] final class ManifestArchiveMongoFields(statements: ManifestArchiveMongoStatements,reader: String,page: Page,
    hydrate: ManifestArchiveMongoHydration,check: () => Unit,budget: ReadBudget) extends Fields {
  import ManifestArchiveMongoStatements.{mismatch,shape}
  private val q=page.query
  private val parsed=page.parsed
  private def uuid(text: String): UUID=try {
    val id=UUID.fromString(text)
    if(id.toString!=text) mismatch()
    id
  } catch { case _: IllegalArgumentException => mismatch() }
  private def predicates(formula: ArchiveExpression): List[ArchivePredicate]=formula match {
    case ArchiveExpression.Field(field) => List(field)
    case ArchiveExpression.And(left,right) => predicates(left)++predicates(right)
    case ArchiveExpression.Or(left,right) => predicates(left)++predicates(right)
    case ArchiveExpression.Not(nested) => predicates(nested)
    case _ => Nil
  }
  private val False=ArchiveExpression.Not(ArchiveExpression.True)
  private def withoutText(formula: ArchiveExpression): ArchiveExpression=formula match {
    case ArchiveExpression.Text(_) => False
    case ArchiveExpression.Not(nested) => withoutText(nested) match {
      case ArchiveExpression.True => False
      case n if n==False => ArchiveExpression.True
      case n => ArchiveExpression.Not(n)
    }
    case ArchiveExpression.And(left,right) => (withoutText(left),withoutText(right)) match {
      case (a,b) if a==False || b==False => False
      case (ArchiveExpression.True,b) => b
      case (a,ArchiveExpression.True) => a
      case (a,b) => ArchiveExpression.And(a,b)
    }
    case ArchiveExpression.Or(left,right) => (withoutText(left),withoutText(right)) match {
      case (ArchiveExpression.True,_) | (_,ArchiveExpression.True) => ArchiveExpression.True
      case (a,b) if a==False => b
      case (a,b) if b==False => a
      case (a,b) => ArchiveExpression.Or(a,b)
    }
    case rest => rest
  }
  private def qualifies(formula: ArchiveExpression,row: ArchiveRow): Boolean=formula.evaluate(_ => mismatch(),ArchiveRows.holds(_,row))
  def qualifyingIds(fields: ArchiveExpression): QualifyingIds = {
    check(); if(fields==ArchiveExpression.True || fields.containsText) mismatch()
    statements.comparisons(shape(predicates(fields),None),None).filter(qualifies(fields,_)).map(_.head.id.toString).toVector
  }
  private def result(values: List[ArchiveRow],total: Int,token: Option[String],ranked: Boolean): ArchiveResult = {
    val scope=ManifestArchiveRules.countScope(page)
    ArchiveResult(values,total.toLong,token,scope,Option.when(scope==ArchiveTextScope.BoundedCandidateSets)(SearchPolicy.candidatesPerLeg),ranked)
  }
  private def charge(values: List[ArchiveRow],total: Option[Int]): Unit=budget.admit(ReadSources.sum(
    total.toList.map(n=>JsonUtf8Size(Json.obj("total"->Json.fromInt(n)))) ++ values.map(r=>ReadBudget.bytes(Json.obj("row"->Wire.encode(ArchiveRow.codecJson,r))))))
  private def timestamp(row: ArchiveRow)=ArchiveRows.key(ArchiveSort.LastTimestamp,row).map(_.text)
  private def position: Option[ArchiveCursor]=page.cursor.map { cursor => cursor.anchor match {
    case Some(anchor) =>
      val key=statements.anchor(cursor.id,anchor.revision,q.sort).getOrElse(throw DomainError("conflict","sort cursor anchor unavailable"))
      budget.admit(ReadBudget.bytes(Json.obj("sort_value"->key.fold(Json.Null)(Json.fromString))))
      cursor.copy(last=RevisionSortAnchor.resolve(anchor,key),anchor=None)
    case None =>
      if(cursor.relevanceScore.isEmpty && ArchiveRows.numeric(q.sort)) cursor.last.foreach(k=>Check(k.matches("-?[0-9]{1,19}(\\.[0-9]{1,9})?"),"invalid","invalid numeric Archive cursor"))
      cursor
  }}
  private def wordAddress(w: Word): Address=hydrate.address(w.corpus,uuid(w.source),w.version,w.publication,w.hit.ordinal,w.hit.chunkId)
  private def pieceAddress(ref: RankedRef): Address=hydrate.address(ValueCorpus.Publications,uuid(ref.source),ref.version,ref.publication,ref.ordinal,ref.chunkId)
  private def bindEvidence(addresses: Vector[Address]): Map[Address,Bound] = {
    val unique=addresses.distinct
    // A realized slot vector cannot independently disambiguate a repeated chunk ID. Check all claims of this row.
    val slots=scala.collection.mutable.Map.empty[(UUID,String),Int]
    if(unique.exists(a=>a.corpus==ValueCorpus.Publications && slots.getOrElseUpdate((a.session,a.id),a.slot)!=a.slot)) mismatch()
    hydrate.bindAll(unique)
  }

  private def confirm(facts: Facts): Unit = {
    val publications=facts.words.filter(_.corpus==ValueCorpus.Publications).map(wordAddress)++facts.candidates.map(c=>pieceAddress(c.ref))
    bindEvidence(publications); ()
  }
  def browse(): ArchiveResult = {
    check(); if(parsed.expression.containsText) mismatch()
    list(Facts(Vector.empty,Vector.empty)).page
  }
  def finishList(facts: Facts): Selection = { check(); list(facts) }
  private def list(facts: Facts): Selection = {
    if(page.route!=ClauseRoute.Statements) mismatch()
    val words=facts.words.groupBy(_.source); val cut=facts.candidates.groupBy(_.ref.source)
    val positives=ArchiveExpression.positiveTerms(parsed).toSet
    val admitted=scala.collection.mutable.HashSet.empty[String]
    val ranked=ArchiveExpression.relevanceOrdered(q,parsed)
    val order=if(ranked) ArchiveSort.LastTimestamp else q.sort
    val baseline=withoutText(parsed.expression)
    val candidatesOnly=Option.when(baseline==False)(words.keySet++cut.keySet)
    val projected=statements.comparisons(shape(predicates(parsed.expression),Some(order)),candidatesOnly)
    confirm(facts)
    val matched=projected.flatMap { row =>
      val key=row.head.id.toString
      val hasFacts=words.contains(key) || cut.contains(key)
      if(!hasFacts && !qualifies(baseline,row)) None
      else {
        val indexed=hasFacts && statements.indexing(row.head.ownerId).allowed
        val ws=if(indexed) words.getOrElse(key,Vector.empty) else Vector.empty
        val cs=if(indexed) cut.getOrElse(key,Vector.empty) else Vector.empty
        if(ws.nonEmpty || cs.nonEmpty) admitted+=key
        val terms=ws.iterator.map(_.index).toSet++cs.iterator.map(_.index)
        Option.when(!hasFacts || parsed.expression.evaluate(name=>terms(parsed.termIndex(name)),ArchiveRows.holds(_,row))) {
          val head=ws.exists(w=>positives(w.index) && w.corpus==ValueCorpus.Heads)
          val piece=cs.exists(c=>positives(c.index)) || ws.exists(w=>positives(w.index) && w.corpus==ValueCorpus.Publications)
          (row,head,piece)
        }
      }
    }.toList
    val scores=if(ranked) ManifestArchiveRules.listScores(parsed,Facts(facts.words.filter(w=>admitted(w.source)),
      facts.candidates.filter(c=>admitted(c.ref.source)))) else Map.empty[String,Decimal]
    def score(row: ArchiveRow)=scores.getOrElse(row.head.id.toString,Decimal.ZERO)
    val recent=ArchiveRows.ordering(ArchiveSort.LastTimestamp,SortDirection.Desc)
    val after=position
    val remaining=matched.filter { (row,_,_) => after.forall { c =>
      if(!ranked) ArchiveRows.after(q.sort,q.direction,c.last,c.id)(row)
      else {
        val byScore=score(row).compareTo(new Decimal(c.relevanceScore.getOrElse(mismatch())))
        byScore<0 || (byScore==0 && ArchiveRows.after(ArchiveSort.LastTimestamp,SortDirection.Desc,c.last,c.id)(row))
      }
    }}
    val ordered=if(!ranked) remaining.sortBy(_._1)(using ArchiveRows.ordering(q.sort,q.direction)) else remaining.sortWith { (left,right) =>
      val (a,b)=(left._1,right._1)
      val order=score(a).compareTo(score(b)); order>0 || (order==0 && recent.lt(a,b))
    }
    val selected=ordered.take(q.limit+1)
    val taken=statements.deliver(selected.map(_._1)).zip(selected).map { (row,facts) =>
      row.copy(matchedView=ManifestArchiveRules.matchedView(row,facts._2,facts._3))
    }
    charge(taken,Some(matched.size)); val values=taken.take(q.limit)
    val next=Option.when(taken.size>q.limit) {
      val last=values.last
      if(ranked) ManifestArchiveRules.listCursor(q,reader,score(last),timestamp(last),last.head.id)
      else ArchivePaging.cursor(q,reader,ArchiveRows.key(q.sort,last).map(_.text),last.head.id,last.head.revision)
    }
    val evidence=values.filter(r=>admitted(r.head.id.toString)).flatMap { row =>
      val id=row.head.id.toString; val ws=words.getOrElse(id,Vector.empty).filter(w=>positives(w.index)).map(w=>w.index->wordAddress(w))
      val ns=cut.getOrElse(id,Vector.empty).filter(c=>positives(c.index)).map(c=>(c.index,c.ref.distance.getOrElse(mismatch()),pieceAddress(c.ref)))
      val bindings=bindEvidence(ws.map(_._2)++ns.map(_._3))
      val places=ManifestArchiveRules.listPlaces(parsed,ws.toList.map((i,a)=>i->bindings(a)),ns.toList.map((i,d,a)=>(i,d,bindings(a))))
      ManifestArchiveRules.checkPlaces(row,places)
      Option.when(places.nonEmpty)(row.head.id->places)
    }.toMap
    Selection(result(values,matched.size,next,ranked),evidence)
  }
  def finishClauses(facts: Facts): Selection = {
    check()
    val clauses=page.route match { case ClauseRoute.Clauses(cs) => cs; case _ => mismatch() }
    val words=facts.words.groupBy(_.source); val candidates=facts.candidates.groupBy(_.ref.source)
    val fields=shape(clauses.flatMap(c=>predicates(c.filter)),Some(ArchiveSort.LastTimestamp))
    val projected=statements.comparisons(fields,Some(words.keySet++candidates.keySet))
    confirm(facts)
    val heads=projected.flatMap { row =>
      val id=row.head.id.toString
      val accepted=words.getOrElse(id,Vector.empty).filter(_=>statements.indexing(row.head.ownerId).allowed).filter { w =>
        if(w.corpus!=ValueCorpus.Heads) mismatch()
        qualifies(clauses.lift(w.index).getOrElse(mismatch()).filter,row)
      }
      Option.when(accepted.nonEmpty || (statements.indexing(row.head.ownerId).allowed && candidates.contains(id)))((row,accepted,ArchiveClauseHead(row.head.id,timestamp(row),accepted.map(_.index).toSet,
        Option.when(accepted.nonEmpty)(ManifestArchiveRules.flatScore))))
    }.toList
    val pins=heads.iterator.map((entry,ws,h)=>entry.head.id->(entry,ws,h)).toMap
    val scored=facts.candidates.map { c =>
      if(!clauses.indices.contains(c.index)) mismatch()
      val id=uuid(c.ref.chunkId); val session=uuid(c.ref.source)
      if(!pins.contains(session)) mismatch()
      session -> (c,id,ManifestArchiveRules.pieceScore(c.ref.score,session,id))
    }.groupMap(_._1)(_._2)
    // Session scores need no tie resolution. Do not rank, deduplicate or cut pieces until their row is returned.
    val recent=ArchiveRows.ordering(ArchiveSort.LastTimestamp,SortDirection.Desc)
    val sessions=heads.map { (_,_,h) =>
      val scores=scored.getOrElse(h.id,Vector.empty).iterator.map(_._3)++h.flat.iterator
      ArchiveClauseSession(h.id,scores.reduceOption(_.max(_)).getOrElse(mismatch()),h.lastTimestamp,Nil)
    }.sortWith { (a,b) =>
      val order=a.score.compareTo(b.score)
      order>0 || (order==0 && recent.lt(pins(a.id)._1,pins(b.id)._1))
    }
    val after=page.cursor.fold(sessions)(c=>sessions.filter(ArchiveClauseMerge.after(c)))
    val selected=after.take(q.limit); val next=Option.when(after.size>selected.size)(ManifestArchiveRules.clauseCursor(q,reader,selected.last))
    val values=statements.deliver(selected.map(session=>pins(session.id)._1)).zip(selected).map { (row,session) =>
      val (_,ws,_)=pins(session.id)
      row.copy(matchedView=ManifestArchiveRules.matchedView(row,ws.nonEmpty,scored.contains(session.id)))
    }
    charge(values,None)
    val evidence=selected.zip(values).flatMap { (session,row) =>
      val headAddresses=pins(session.id)._2.map(wordAddress)
      val candidates=scored.getOrElse(session.id,Vector.empty).map((c,id,score)=>(c,id,score,pieceAddress(c.ref)))
      val bindings=bindEvidence(headAddresses++candidates.map(_._4))
      val refs=candidates.map { (c,id,score,address) =>
        val bound=bindings(address)
        ArchiveClausePiece(c.index,session.id,id,bound.tieOrdinal,score,c.ref.matched) -> bound
      }
      val bound=refs.iterator.map((piece,b)=>(piece.clause,piece.id)->b).toMap
      val merged=ArchiveClauseMerge.sessions(refs.map(_._1).toList,List(pins(session.id)._3)).head
      val places=ManifestArchiveRules.clausePlaces(clauses,merged,bound); ManifestArchiveRules.checkPlaces(row,places)
      Option.when(places.nonEmpty)(session.id->places)
    }.toMap
    Selection(result(values,sessions.size,next,true),evidence)
  }
}
