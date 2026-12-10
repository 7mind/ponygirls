package chronicle

import chronicle.api.*
import java.nio.charset.StandardCharsets.UTF_8
import java.time.Instant
import java.util.UUID
import ponygirls.retrieval.{AttributeFilter, AttributeValue, ProjectionAttribute, SourceAdmission, SourceProjection}

class SessionProjectionTest extends munit.FunSuite {
  import SessionProjection.*
  import ArchiveExpression.{And, Field, Not, Or, Text, True}

  private def id(n: Long): UUID = new UUID(0L,n)
  private val session=id(1)
  private val generation=id(10)
  private val origin=id(9)
  private val headMetadata=Metadata("same",Some("ΟΣ"),Some("same"),Some("Remote"),Some("İ"),Some("hash"),
    "PrÖducer",Some("MÖdel"),Some("2026-01-01T00:00:00Z"),None,List("ΟΣ", "ος", "İ", "i\u0307", "same"))
  private val headInfo=SessionInfo(ContentView(3,None),session,"Owner",3,Some(2),headMetadata,
    SourceIdentity("collector","yolo:Desk",SourceFormat.Pi,"producer-id",Some("worker")),Completion.Closed,false)
  private val last=Instant.parse("1969-12-31T23:59:59.999999999Z")
  private val head=Head(headInfo,Some(last),ArchiveStatus.Unscheduled,indexingAllowed=true,tombstoned=false)
  private val pubMetadata=headMetadata.copy(project=Some("OldProject"),gitBranch=Some("OLD"),startedAt=Some("1969-12-31T23:59:59.123456Z"),tags=List("Tag","tag","Tag","old-metadata"))
  private val published=Publication(generation,2,Some(LineagePin(id(8),4)),pubMetadata,List("Tag","generated","Generated"))
  private val carried=Piece(PiecePin(PieceLocation(origin,0),Some(0)),Chunk(id(22),session,"a raw\ntext","Summary",List("two words","TAG"),Nil,0.0))
  private val added=Piece(PiecePin(PieceLocation(generation,1),Some(1)),Chunk(id(21),session,"new text","",Nil,Nil,0.0))
  private val installed=Installed(published,Vector(added,carried))
  private val any=SearchFilter(None,None,None,None,Nil)

  private def attrs(pairs: Vector[ProjectionAttribute],key: String): Vector[String] =
    pairs.collect { case ProjectionAttribute(k,v) if k.value==key => v.value }

  // Evaluate the produced port values with T2's raw-byte, same-value range and Boolean semantics.
  private def matches(filter: AttributeFilter,attributes: Vector[ProjectionAttribute]): Boolean = {
    def compare(a: AttributeValue,b: AttributeValue): Int = java.util.Arrays.compareUnsigned(a.value.getBytes(UTF_8),b.value.getBytes(UTF_8))
    filter match {
      case AttributeFilter.Equal(k,v) => attributes.contains(ProjectionAttribute(k,v))
      case AttributeFilter.Range(k,from,to) => attributes.exists { case ProjectionAttribute(key,v) =>
        key==k && from.forall(compare(_,v)<=0) && to.forall(compare(v,_)<=0)
      }
      case AttributeFilter.And(a,b) => matches(a,attributes) && matches(b,attributes)
      case AttributeFilter.Or(a,b) => matches(a,attributes) || matches(b,attributes)
      case AttributeFilter.Not(a) => !matches(a,attributes)
      case AttributeFilter.Routed(a) => matches(a,attributes)
    }
  }

  test("named generation pins every piece including carried pieces; lexical segments stay raw and separate") {
    val result=project(head,Some(installed)).get
    val pieces=result.pieces.get
    assertEquals(piecesNamespace,"chronicle-pieces")
    assertEquals(headsNamespace,"chronicle-heads")
    assertEquals(pieces.source.id,session.toString)
    assertEquals(pieces.source.version,generation.toString)
    assertEquals(pieces.view,ContentView(2,Some(generation)))
    assertEquals(pieces.lineage,published.lineage)
    assertEquals(pieces.pins,Vector(carried.pin,added.pin))
    assertEquals(pieces.source.chunks.map(_.id),List(carried.chunk.id.toString,added.chunk.id.toString))
    assertEquals(pieces.source.chunks.map(_.segments),List(Vector("a raw\ntext","Summary","two words TAG"),Vector("new text","","")))
  }

  test("legacy pieces keep their storage slots but tie after known ranking ordinals, then by id") {
    val firstLegacy=carried.copy(pin=PiecePin(PieceLocation(origin,0),None),chunk=carried.chunk.copy(id=id(42)))
    val secondLegacy=carried.copy(pin=PiecePin(PieceLocation(origin,1),None),chunk=carried.chunk.copy(id=id(41)))
    val current=added.copy(pin=PiecePin(PieceLocation(generation,8),Some(8)),chunk=added.chunk.copy(id=id(43)))
    val pieces=project(head,Some(installed.copy(held=Vector(current,secondLegacy,firstLegacy)))).get.pieces.get
    val slotIds=pieces.source.chunks.map(_.id)
    assertEquals(slotIds,List(id(42),id(41),id(43)).map(_.toString))
    assertEquals(pieces.pins.map(_.location.storageOrdinal),Vector(0,1,8))
    assertEquals(pieces.pins.map(_.rankingOrdinal),Vector(None,None,Some(8)))
    val tied=pieces.pins.zip(slotIds).sortBy((pin,chunkId) => pin.tieKey(chunkId)).map(_._2)
    assertEquals(tied,Vector(id(43),id(41),id(42)).map(_.toString))
  }

  test("unpublished heads use ordered raw metadata values with revision-local ids, retaining repeated values") {
    val result=project(head.copy(info=headInfo.copy(indexedRevision=None)),None).get
    assert(result.pieces.isEmpty)
    assertEquals(result.heads.id,session.toString)
    assertEquals(result.heads.version,"3")
    val values=List("same","PrÖducer","Pi","producer-id","ΟΣ","same","Remote","İ","hash","MÖdel","ΟΣ","ος","İ","i\u0307","same")
    assertEquals(result.heads.chunks.map(_.segments),values.map(Vector(_)))
    assertEquals(result.heads.chunks.map(_.id),values.indices.map(_.toString).toList)
  }

  test("older-revision publication preserves the live head fields and takes MCP fields from the publication") {
    val before=project(head.copy(info=headInfo.copy(indexedRevision=None)),None).get
    val result=project(head,Some(installed)).get
    val h=result.heads.attributes
    val p=result.pieces.get.source.attributes
    assertEquals(h.map(_.key.value).toSet,Set("h.owner","h.producer","h.format","h.agent","h.status","h.project","h.branch","h.model","h.yolo-profile","h.time","h.tag"))
    assertEquals(p.filter(_.key.value.startsWith("h.")),h)
    assertEquals(p.filter(_.key.value.startsWith("p.")).map(_.key.value).toSet,Set("p.project","p.branch","p.started","p.tag"))
    assertEquals(attrs(p,"p.project"),Vector("OldProject"))
    assertEquals(attrs(p,"p.branch"),Vector("OLD"))
    assertEquals(attrs(p,"p.tag"),Vector("Tag","tag","old-metadata","generated","Generated"))
    assertEquals(attrs(p,"h.project"),Vector("ος"))
    assertEquals(attrs(p,"h.branch"),Vector("i\u0307"))
    assertEquals(attrs(before.heads.attributes,"h.tag"),Vector("ος","i\u0307","same"))
    assertEquals(attrs(p,"h.tag"),Vector("ος","i\u0307","same","tag","generated"))
    assertEquals(result.heads.copy(attributes=before.heads.attributes),before.heads)
    assertEquals(p,p.distinct)
    assertEquals(h,h.distinct)
    assert(!result.heads.chunks.exists(_.segments.contains("generated")))
  }

  test("ingest refreshes both head families without changing the publication, chunks or published attributes") {
    val original=project(head,Some(installed)).get
    val metadata=headMetadata.copy(project=Some("Live"),gitBranch=None,model=None,tags=List("NewHead"))
    val next=head.copy(info=headInfo.copy(view=ContentView(4,None),revision=4,metadata=metadata),lastTimestamp=None,status=ArchiveStatus.Queued)
    val result=project(next,Some(installed)).get
    val before=original.pieces.get
    val after=result.pieces.get
    assertEquals(after.copy(source=after.source.copy(attributes=before.source.attributes)),before)
    assertEquals(after.source.attributes,publishedAttributes(published)++result.heads.attributes)
    assertEquals(result.heads.version,"4")
    assertEquals(attrs(after.source.attributes,"h.project"),Vector("live"))
    assertEquals(attrs(after.source.attributes,"h.tag"),Vector("newhead","tag","generated"))
    assertEquals(attrs(after.source.attributes,"h.status"),Vector("Queued"))
    List("h.branch","h.model","h.time").foreach(key => assertEquals(attrs(after.source.attributes,key),Vector.empty[String]))
  }

  test("off to on at the same head changes generated tag admission only, not the field universe or head content") {
    val off=project(head.copy(indexingAllowed=false),Some(installed)).get
    val on=project(head,Some(installed)).get
    val generated=headPredicate(ArchivePredicate.Tag("GENERATED"))
    val metadata=headPredicate(ArchivePredicate.Tag("ΟΣ"))
    List(off.heads,off.pieces.get.source).foreach { source =>
      assertEquals(attrs(source.attributes,"h.tag").toSet,Set("ος","i\u0307","same"))
      assert(!matches(generated,source.attributes))
      assert(matches(metadata,source.attributes))
      assert(source.eligible)
    }
    List(on.heads,on.pieces.get.source).foreach { source =>
      assertEquals(attrs(source.attributes,"h.tag").toSet,Set("ος","i\u0307","same","tag","generated"))
      assert(matches(generated,source.attributes))
      assert(matches(metadata,source.attributes))
      assertEquals(source.attributes,source.attributes.distinct)
    }
    def withoutHeadTags(source: SourceProjection): SourceProjection =
      source.copy(attributes=source.attributes.filterNot(_.key==Keys.tag.key))
    assertEquals(withoutHeadTags(off.heads),withoutHeadTags(on.heads))
    val offPieces=off.pieces.get
    val onPieces=on.pieces.get
    assertEquals(offPieces.copy(source=withoutHeadTags(offPieces.source)),onPieces.copy(source=withoutHeadTags(onPieces.source)))
  }

  test("published filters are exact and conjunctive across all requested tags") {
    val attributes=publishedAttributes(published)
    val filter=any.copy(project=Some("OldProject"),gitBranch=Some("OLD"),tags=List("Tag","tag","Generated"))
    def admits(f: SearchFilter): Boolean = publishedFilters(f).forall(matches(_,attributes))
    assert(admits(filter))
    assert(!admits(filter.copy(project=Some("oldproject"))))
    assert(!admits(filter.copy(gitBranch=Some("old"))))
    assert(!admits(filter.copy(tags=filter.tags :+ "TAG")))
    assert(!admits(filter.copy(tags=List("same"))))
    assertEquals(intercept[DomainError](publishedFilters(filter.copy(tags=List.fill(33)("tag")))).code,"invalid")
  }

  test("published start preserves the microsecond oracle, order and inclusive bounds") {
    val ordered=List("0001-01-01T00:00:00Z","1969-12-31T23:59:59.999999Z","1970-01-01T00:00:00Z",
      "1970-01-01T00:00:00.0001255Z","1970-01-01T00:00:00.0001265Z","1970-01-01T00:00:00.9999995Z",
      "1970-01-01T23:59:60Z","9999-12-31T23:59:59.999999Z")
    val micros=ordered.map(SearchPolicy.microsecond(_).get)
    val encodings=ordered.map { start =>
      val p=published.copy(metadata=pubMetadata.copy(startedAt=Some(start)))
      attrs(publishedAttributes(p),"p.started").head
    }
    assertEquals(encodings,encodings.sorted)
    assertEquals(encodings.map(s => java.lang.Long.parseUnsignedLong(s,16) ^ Long.MinValue),micros)
    assertEquals(encodings.slice(1,5),List("7fffffffffffffff","8000000000000000","800000000000007d","800000000000007f"))
    val start="1970-01-01T00:00:00.000127Z"
    val attributes=publishedAttributes(published.copy(metadata=pubMetadata.copy(startedAt=Some(start))))
    val rounded="1970-01-01T00:00:00.0001265Z"
    assert(publishedFilters(any.copy(after=Some(rounded),before=Some(rounded))).forall(matches(_,attributes)))
    assert(!publishedFilters(any.copy(before=Some("1970-01-01T00:00:00.000126Z"))).forall(matches(_,attributes)))
    assert(!publishedFilters(any.copy(after=Some("1970-01-01T00:00:00.000128Z"))).forall(matches(_,attributes)))
  }

  test("out-of-domain stored starts contribute nothing; bad bounds are still refused") {
    val range=publishedFilters(any.copy(after=Some("0001-01-01T00:00:00Z")))
    List(None,Some("not a time"),Some("0000-01-01T00:00:00Z"),Some(Instant.MAX.toString)).foreach { start =>
      val attributes=publishedAttributes(published.copy(metadata=pubMetadata.copy(startedAt=start)))
      assertEquals(attrs(attributes,"p.started"),Vector.empty[String])
      assert(!range.forall(matches(_,attributes)))
      start.foreach(t => assertEquals(intercept[DomainError](publishedFilters(any.copy(before=Some(t)))).code,"invalid"))
    }
  }

  test("every head predicate and its negation agree with ArchiveRows.holds over full tags and optional fields") {
    val beyondShown=(0 until ArchiveRows.shownTags).map(i => s"a$i").toList :+ "zz-last"
    val rich=head.copy(info=headInfo.copy(metadata=headMetadata.copy(tags=headMetadata.tags++beyondShown)))
    val empty=head.copy(info=headInfo.copy(metadata=headMetadata.copy(project=None,gitBranch=None,model=None,tags=Nil),
      source=headInfo.source.copy(discoveryRootId="ordinary",format=SourceFormat.Claude,subagentId=None)),lastTimestamp=None,indexingAllowed=false)
    val predicates=List(ArchivePredicate.User("Owner"),ArchivePredicate.User("owner"),ArchivePredicate.Tag("ΟΣ"),
      ArchivePredicate.Tag("οσ"),ArchivePredicate.Tag("ZZ-LAST"),ArchivePredicate.Tag("generated"),
      ArchivePredicate.Project("ος"),ArchivePredicate.Branch("i\u0307"),ArchivePredicate.Producer("prÖDUCER"),
      ArchivePredicate.Model("Mödel"),ArchivePredicate.Format(SourceFormat.Pi),ArchivePredicate.Format(SourceFormat.Claude),
      ArchivePredicate.YoloProfile("Desk"),ArchivePredicate.YoloProfile("desk"),ArchivePredicate.Agent(AgentKind.Main),
      ArchivePredicate.Agent(AgentKind.Subagent),ArchivePredicate.After(last),ArchivePredicate.Before(last),
      ArchivePredicate.Before(last.plusNanos(1)))++ArchiveStatus.values.map(ArchivePredicate.Status.apply)
    for (facts <- List(rich,empty); status <- ArchiveStatus.values) {
      val candidate=facts.copy(status=status)
      val job=JobState.parse(status.toString).map(s => JobInfo(id(99),session,3,s,0,None,0,None,None))
      val tags=ArchiveRows.tags(candidate.info.metadata.tags++(if(candidate.indexingAllowed) published.generatedTags else Nil))
      val row=ArchiveRow(candidate.info,Some(ContentView(2,Some(generation))),None,candidate.lastTimestamp.map(_.toString),0,tags,job,None)
      val attributes=headAttributes(candidate,Some(published))
      if(candidate.indexingAllowed) assert(!ArchiveRows.shown(tags).contains("zz-last"))
      predicates.foreach { predicate =>
        val expected=ArchiveRows.holds(predicate,row)
        assertEquals(matches(headPredicate(predicate),attributes),expected,clue(predicate))
        val negative=headFilters(Vector(Not(Field(predicate)))).head.get
        assertEquals(matches(negative,attributes),!expected,clue(predicate))
      }
    }
  }

  test("head time is nanosecond-ordered and before MIN is false, including for missing time") {
    val times=List(Instant.MIN,last,Instant.EPOCH,Instant.EPOCH.plusNanos(1),Instant.MAX)
    val values=times.map { t => attrs(headAttributes(head.copy(lastTimestamp=Some(t)),None),"h.time").head }
    assertEquals(values,values.sorted)
    assertEquals(values.slice(1,4),List("7fffffffffffffff999999999","8000000000000000000000000","8000000000000000000000001"))
    for (stored <- None :: times.map(Some(_)); bound <- times) {
      val attributes=headAttributes(head.copy(lastTimestamp=stored),None)
      assertEquals(matches(headPredicate(ArchivePredicate.After(bound)),attributes),stored.exists(!_.isBefore(bound)))
      assertEquals(matches(headPredicate(ArchivePredicate.Before(bound)),attributes),stored.exists(_.isBefore(bound)))
    }
  }

  test("routed field formulas keep their structure and identity across roots, not merely equal-looking leaves") {
    val first=Field(ArchivePredicate.User("Owner"))
    val second=Field(ArchivePredicate.User("Owner"))
    val missing=Field(ArchivePredicate.Tag("absent"))
    val shared=Or(Not(missing),second)
    val formulas=Vector(And(first,shared),Or(shared,first),second,True,Not(True))
    val filters=headFilters(formulas)
    val attributes=headAttributes(head,None)
    assertEquals(filters.map(_.forall(matches(_,attributes))),Vector(true,true,true,true,false))
    (filters(0).get.filter,filters(1).get.filter) match {
      case (AttributeFilter.And(a,common @ AttributeFilter.Or(AttributeFilter.Not(_),b)),AttributeFilter.Or(same,c)) =>
        assert(common eq same)
        assert(a eq c)
        assert(b eq filters(2).get.filter)
        assertEquals(a,b)
        assert(!(a eq b))
      case _ => fail("routed formula shape changed")
    }
    assertEquals(filters(3),None)
    assertEquals(intercept[DomainError](headFilters(Vector(Or(True,Text("not a field"))))).code,"internal")
  }

  test("reader admission is separate from indexing attribution; disabled readers and tombstones have no input") {
    assertEquals(readerAdmission("Reader",true),Some(SourceAdmission.Reader("Reader")))
    assertEquals(readerAdmission("Reader",false),None)
    val result=project(head.copy(indexingAllowed=false),Some(installed)).get
    List(result.heads,result.pieces.get.source).foreach { source =>
      assertEquals(source.admissionOwner,Some("Owner"))
      assertEquals(source.owners,Set("Owner"))
      assertEquals(source.audience,Set.empty[String])
    }
    assertEquals(project(head.copy(tombstoned=true),Some(installed)),None)
  }

  test("scope maps only resolved ids, distinguishes missing from no request, and keeps Chronicle bounds") {
    val request=SessionScope(List(id(12)),List("producer-id"))
    val carrying=List(ProducerSession(id(10),"shared",None),ProducerSession(id(11),"Reader",None))
    val resolved=SessionScopePolicy.named("Reader",carrying).map(_.id).toSet+id(12)
    assertEquals(among(SessionScope.none,Set.empty),None)
    assertEquals(among(request,Set.empty).map(_.values),Some(Set.empty[String]))
    assertEquals(among(request,resolved).map(_.values),Some(Set(id(11).toString,id(12).toString)))
    val max=(1 to SessionScopePolicy.maximumSessions).map(i => id(i.toLong)).toSet
    assertEquals(among(request,max).map(_.values.size),Some(SessionScopePolicy.maximumSessions))
    val tooMany=intercept[DomainError](among(request,max+id(0)))
    assertEquals(tooMany.detail,SessionScopePolicy.tooManySessions)
    val oversized=request.copy(sessionIds=List.fill(SessionScopePolicy.maximumIds+1)(session))
    assertEquals(intercept[DomainError](among(oversized,Set.empty)).code,"invalid")
  }
}
