package ponygirls.retrieval.contract

import java.time.Instant
import ponygirls.auth.{IndexingChoice,IndexingPolicy}
import ponygirls.retrieval.*
import scala.concurrent.duration.*

/** T2 cases inherited by every leg of the retrieval contract. */
private[retrieval] trait ScopeContract extends BackendSuite {
  import AttributeFilter.*
  import ControlledFixtures.*

  private val state=AttributeKey.parse("state")
  private def raw(text: String): AttributeValue = AttributeValue(text)
  private def pair(text: String): ProjectionAttribute = ProjectionAttribute(field,raw(text))
  private def eqProject(text: String): Equal = Equal(field,raw(text))
  private def row(text: String,count: Long): ValueCount = ValueCount(raw(text),count)
  private def span(from: String,to: String): Range = Range(field,Some(raw(from)),Some(raw(to)))
  private def projected(id: String,values: String*): SourceProjection =
    source(id,"alpha",Set("reader")).copy(attributes=values.toVector.map(pair))
  private def values(q: RetrievalQuery): ValuesQuery =
    ValuesQuery(q.scope,ValueCorpus.Heads,field,ValueOrder.ByValue,None,None,10,ValuesBudget.Unrestricted)
  private def refused(code: String)(work: => Any): Unit = assertEquals(intercept[RetrievalError](work).code,code)
  private def describe(u: RetrievalUnit,s: SourceProjection): Unit =
    u.describe(s.id,s.version,s.attributes,s.audience,s.eligible,s.archived,s.expiresAt)

  test("T2 pairs: a bulk projection and same-version replay treat distinct raw pairs as a set") {
    val index=fixture().index
    val head=projected("multi","","A\u0000B","a","A")
    val reordered=head.copy(attributes=head.attributes.reverse)
    index.unit(_.putAll(List(head,projected("other","unrelated"))))
    index.publishAll()
    val hits=modes.map(mode => index.search(query(mode).copy(filters=Vector(eqProject("A\u0000B"),eqProject("")))).hits.head)
    index.unit { u =>
      assertEquals(u.outstanding(Seq(reordered)),Outstanding(Set.empty,Set.empty))
      u.putAll(Seq(reordered))
      assertEquals(u.outstanding(Seq(head)),Outstanding(Set.empty,Set.empty))
      assertEquals(u.claim(30,Instant.now()),None)
    }
    modes.zip(hits).foreach { (mode,hit) =>
      assertEquals(index.search(query(mode).copy(filters=Vector(eqProject("A\u0000B"),eqProject("")))).hits,List(hit))
      assertEquals(index.search(query(mode).copy(filters=Vector(eqProject("a\u0000B")))).total,0L)
    }
    val duplicate=head.copy(attributes=head.attributes :+ pair("a"))
    assertEquals(index.read(_.outstanding(Seq(duplicate))).projection,Set("multi"))
    refused("invalid")(index.put(duplicate))
    refused("invalid")(index.unit(_.putAll(Seq(projected("rolled-back","A"),duplicate))))
    assert(!index.visible(query(RetrievalMode.Lexical),"rolled-back"))
  }

  test("T2 range: optional inclusive endpoints use one raw UTF-8 value, not one witness per bound") {
    val index=fixture().index
    index.unit(_.putAll(Seq(projected("split","a","e"),projected("bound","c"),projected("no-key"),
      projected("empty",""),projected("nul","c\u0000"),projected("bmp","\uE000"),projected("astral","\uD800\uDC00"))))
    index.publishAll()
    val cases=List(
      span("b","d") -> Set("bound","nul"),
      span("c","c") -> Set("bound"),
      span("d","b") -> Set.empty[String],
      Range(field,None,Some(raw(""))) -> Set("empty"),
      Range(field,Some(raw("\uD800\uDC00")),None) -> Set("astral"),
      span("\uE000","\uD800\uDC00") -> Set("bmp","astral"),
      Range(field,None,None) -> Set("split","bound","empty","nul","bmp","astral"))
    for (mode <- modes; (filter,expected) <- cases) {
      val q=query(mode).copy(filters=Vector(filter))
      val page=index.search(q)
      assertEquals((page.hits.map(_.id).toSet,page.total),(expected,expected.size.toLong),s"$mode $filter")
      assert(!index.visible(q,"no-key"))
      page.hits.foreach(hit => assert(index.read(_.visible(q,hit))))
    }
  }

  test("T2 range: sign-flipped seconds order the epoch and strict before the earliest instant is false") {
    val beforeEpoch="7fffffffffffffff999999999"
    val epoch="8000000000000000000000000"
    val minimum="7f8fe31014641400000000000"
    assertEquals(InstantAttribute.value(Instant.EPOCH.minusNanos(1)),raw(beforeEpoch))
    assertEquals(InstantAttribute.value(Instant.EPOCH),raw(epoch))
    assertEquals(InstantAttribute.value(Instant.MIN),raw(minimum))
    val index=fixture(None).index
    index.unit(_.putAll(Seq(projected("negative",beforeEpoch),projected("epoch",epoch),projected("minimum",minimum),projected("untyped"))))
    val q=query(RetrievalMode.Lexical)
    def found(filter: AttributeFilter): Set[String] = index.search(q.copy(filters=Vector(filter))).hits.map(_.id).toSet
    assertEquals(found(InstantAttribute.before(field,Instant.EPOCH)),Set("minimum","negative"))
    assertEquals(found(InstantAttribute.before(field,Instant.EPOCH.plusNanos(1))),Set("minimum","negative","epoch"))
    assertEquals(found(InstantAttribute.before(field,Instant.MIN)),Set.empty[String])
    assertEquals(found(InstantAttribute.before(field,Instant.MIN.plusNanos(1))),Set("minimum"))
  }

  test("T2 Boolean: scope gates both windows, distinct counts, pending and delivery before any cut") {
    val f=fixture(Some(profile),1); val index=f.index
    val near=projected("vector","middle")
    val words=projected("words","alternate").copy(chunks=List(InputChunk("wordier","alpha alpha",provenance)))
    val vetoed=projected("vetoed","middle").copy(attributes=Vector(pair("middle"),ProjectionAttribute(state,raw("denied"))),
      chunks=List(InputChunk("noise","alpha alpha alpha alpha",provenance)))
    val outside=projected("outside","alternate").copy(chunks=vetoed.chunks)
    val hidden=outside.copy(id="hidden",audience=Set("other"))
    index.unit { u =>
      u.putAll(Seq(near,words,vetoed,hidden,outside.copy(id="archived",archived=true),outside.copy(id="expired",expiresAt=Some(query(RetrievalMode.Lexical).now)),outside.copy(id="ineligible",eligible=false)))
      var claim=u.claim(30,Instant.now())
      while(claim.nonEmpty) {
        val work=claim.get
        val offset=work.sourceId match {
          case "vector" => 0.2
          case "words" => 0.8
          case _ => 0.0
        }
        u.accept(work,0,List(List(1.0,offset,0.0))); u.publish(work)
        claim=u.claim(30,Instant.now())
      }
      u.putAll(Seq(projected("pending","alternate"),projected("pending-outside","elsewhere")))
    }
    val filter=Not(Or(Not(Or(span("middle","middle"),eqProject("alternate"))),Equal(state,raw("denied"))))
    val q=query(RetrievalMode.Lexical).copy(filters=Vector(filter))
    assertEquals(index.search(q).hits.map(_.id).toSet,Set("vector","words","pending"))
    val semantic=index.search(q.copy(mode=RetrievalMode.Semantic))
    assertEquals((semantic.hits.map(_.id),semantic.total,semantic.pending),(List("vector"),1L,1L))
    val hybrid=index.search(q.copy(mode=RetrievalMode.Hybrid))
    assertEquals((hybrid.hits.map(_.id).toSet,hybrid.total,hybrid.pending),(Set("vector","words"),2L,1L))
    assert(!index.visible(q,"vetoed")); assert(index.visible(q,"pending"))
    val vetoedHit=index.search(q.copy(filters=Vector(Equal(state,raw("denied"))))).hits.head
    assert(!index.read(_.visible(q,vetoedHit)))
  }

  test("T2 Boolean: total leaf bound and malformed operands are checked across the request") {
    val index=fixture(None).index
    index.put(projected("head","yes"))
    val leaf=eqProject("yes")
    val nested=Vector.fill(RetrievalUnit.MaxFilters)(leaf: AttributeFilter).reduceRight(And.apply)
    // Long chains of NOTs add no leaves and must be normalized without recursion proportional to the chain.
    val deep=(1 to 20000).foldLeft(nested)((f,_) => Not(f))
    val q=query(RetrievalMode.Lexical).copy(filters=Vector(deep))
    assertEquals(index.search(q).hits.map(_.id),List("head"))
    val malformed=Range(field,None,Some(raw("\uD800")))
    for (filters <- List(Vector(nested,leaf),Vector(Or(leaf,malformed)))) {
      val invalid=q.copy(filters=filters)
      val hit=index.search(q).hits.head
      refused("invalid")(index.search(invalid))
      refused("invalid")(index.visible(invalid,"head"))
      refused("invalid")(index.read(_.visible(invalid,hit)))
      refused("invalid")(index.read(_.values(values(invalid))))
    }
  }

  test("T2 Boolean: a routed expression shares original leaves without lifting the real input bound") {
    val factors=(0 until 5).map(i => (eqProject(s"a$i"),eqProject(s"b$i")))
    val (firstA,firstB)=factors.head
    val (expanded,_)=factors.tail.foldLeft((firstA: AttributeFilter,firstB: AttributeFilter)) { case ((yes,no),(a,b)) =>
      (Or(Or(And(yes,a),And(yes,b)),And(no,a)),And(no,b))
    }
    val index=fixture(None).index
    index.unit(_.putAll(Seq(projected("first","a0","b1","b2","b3","b4"),projected("last","b0","b1","b2","b3","a4"),
      projected("no-a","b0","b1","b2","b3","b4"),projected("missing","a0","a1","a2","a3"))))
    val q=query(RetrievalMode.Lexical).copy(filters=Vector(Routed(expanded)))
    // Ten original leaves, but 87 leaf occurrences if the router's shared result is unfolded.
    assertEquals(index.search(q).hits.map(_.id).toSet,Set("first","last"))
    refused("invalid")(index.search(q.copy(filters=Vector(expanded))))
    // Distinct, equal leaves are distinct input occurrences, not copies of a routed leaf.
    val fresh=Vector.tabulate(55)(_ => eqProject("a0"): AttributeFilter).reduceRight(Or.apply)
    refused("invalid")(index.search(q.copy(filters=Vector(Routed(And(expanded,fresh))))))
  }

  test("T2 explicit ids: present empty differs from absent, and a single scope feeds both windows and pending") {
    val f=fixture(Some(profile),1); val index=f.index
    val hidden=projected("hidden","x").copy(audience=Set("other"))
    val eligible=projected("kept","x")
    index.unit { u =>
      u.putAll(Seq(projected("outside","x").copy(chunks=List(InputChunk("loud","alpha alpha alpha",provenance))),eligible,hidden))
      var claim=u.claim(30,Instant.now())
      while(claim.nonEmpty) {
        val work=claim.get
        u.accept(work,0,List(if(work.sourceId=="kept") List(1.0,0.5,0.0) else vector)); u.publish(work)
        claim=u.claim(30,Instant.now())
      }
      u.putAll(Seq(projected("wanted-pending","x"),projected("outside-pending","x")))
    }
    val ids=Set("kept","hidden","wanted-pending")
    val full=ids ++ (1 to SourceIds.Max-ids.size).map(i => s"absent-$i")
    for (mode <- modes) {
      val all=query(mode)
      val explicit=all.copy(among=Some(SourceIds.of(full)),under=Some(IdPrefixes.one("wrong")))
      val page=index.search(explicit)
      val expected=if(mode==RetrievalMode.Lexical) Set("kept","wanted-pending") else Set("kept")
      assertEquals((page.hits.map(_.id).toSet,page.total,page.pending),(expected,expected.size.toLong,if(mode==RetrievalMode.Lexical) 0L else 1L))
      assert(index.visible(explicit,"kept")); assert(!index.visible(explicit,"outside")); assert(!index.visible(explicit,"hidden"))
      page.hits.foreach(hit => assert(index.read(_.visible(explicit,hit))))
      val empty=explicit.copy(among=Some(SourceIds.of(Set.empty)))
      val none=index.search(empty)
      assertEquals((none.hits,none.total,none.pending),(Nil,0L,0L))
      assert(!index.read(_.visible(empty,page.hits.head))); assert(!index.visible(empty,"kept"))
      assert(index.visible(all,"outside"))
    }
  }

  test("T2 explicit ids: reject too many ids, invalid Unicode, empty id and byte overflow, but not the exact bounds") {
    val at="🚀"*(RetrievalChecks.MaxSourceIdBytes/4)
    assertEquals(SourceIds.of(Set(at)).values,Set(at))
    assertEquals(SourceIds.of((1 to 1000).map(_.toString).toSet).values.size,1000)
    List(Set(at+"a"),Set(""),Set("\uD800"),(1 to 1001).map(_.toString).toSet).foreach(ids => refused("invalid")(SourceIds.of(ids)))
  }

  test("T2 reader: live account and group facts admit before ranking, with no audience fallback or source rewrite") {
    val f=fixture(Some(profile),1); val index=f.index
    val tag=AttributeKey.parse("tag")
    val common=ProjectionAttribute(tag,raw("common"))
    val groupOnly=ProjectionAttribute(tag,raw("group-only"))
    val self=projected("mine","self").copy(admissionOwner=Some("reader"),audience=Set.empty,attributes=Vector(pair("self"),common))
    val shared=projected("shared","shared").copy(admissionOwner=Some("host"),audience=Set.empty,attributes=Vector(pair("shared"),common,groupOnly))
    val unshared=projected("private","private").copy(admissionOwner=Some("stranger"),chunks=List(InputChunk("loud","alpha alpha alpha",provenance)))
    val noOwner=projected("label-only","label-only")
    index.unit { u =>
      Seq("reader","host","stranger").foreach(u.setAdmissionEnabled(_,true))
      u.setAdmissionMembership("host","g\u0000roup",true)
      u.putAll(Seq(self,shared,unshared,noOwner,shared.copy(id="archived",archived=true),shared.copy(id="expired",expiresAt=Some(query(RetrievalMode.Lexical).now))))
      var claim=u.claim(30,Instant.now())
      while(claim.nonEmpty) {
        val work=claim.get
        val offset=work.sourceId match {
          case "shared" => 0.3
          case "mine" => 0.5
          case _ => 0.0
        }
        u.accept(work,0,List(List(1.0,offset,0.0))); u.publish(work)
        claim=u.claim(30,Instant.now())
      }
      u.putAll(Seq(shared.copy(id="host-pending"),unshared.copy(id="stranger-pending")))
    }
    val q=query(RetrievalMode.Lexical).withReader("reader")
    val old=q.copy(mode=RetrievalMode.Semantic)
    assertEquals(index.search(q).hits.map(_.id),List("mine"))
    val absent=q.withReader("absent")
    assertEquals(index.search(absent).total,0L)
    assertEquals(index.search(old).pending,0L)
    val before=index.search(old).hits.head
    val rollback=new IllegalStateException("rollback group edge")
    val failure=intercept[IllegalStateException] {
      index.unit { u =>
        u.setAdmissionMembership("reader","g\u0000roup",true)
        assertEquals(u.search(old,Some(vector)).hits.map(_.id),List("shared"))
        throw rollback
      }
    }
    assert(failure eq rollback)
    assert(!index.visible(q,"shared"))
    val sharedHit=index.unit { u =>
      u.setAdmissionMembership("reader","g\u0000roup",true)
      val page=u.search(old,Some(vector))
      assertEquals((page.hits.map(_.id),page.total,page.pending),(List("shared"),1L,1L))
      assert(u.visible(old,before))
      page.hits.head
    }
    assertEquals(index.search(q).hits.map(_.id).toSet,Set("mine","shared","host-pending"))
    assertEquals(index.search(q.copy(includeArchived=true)).hits.map(_.id).toSet,Set("mine","shared","host-pending","archived"))
    assertEquals(index.search(q.copy(mode=RetrievalMode.Hybrid)).hits.map(_.id).toSet,Set("mine","shared"))
    assertEquals(index.read(_.values(values(q))),List(row("self",1L),row("shared",2L)))
    val facetQuery=FacetsQuery(q.scope,ValueCorpus.Publications,Vector(FacetField(0,tag,10)),ValuesBudget.Unrestricted)
    val commonOnly=List(FacetValueCount(0,1,raw("common"),1L))
    assertEquals(index.read(_.facets(facetQuery)),List(FacetValueCount(0,1,raw("common"),2L),FacetValueCount(0,2,raw("group-only"),1L)))
    index.unit { u =>
      u.setAdmissionMembership("host","g\u0000roup",false)
      assert(!u.visible(old,sharedHit)); assertEquals(u.search(old,Some(vector)).pending,0L)
      assertEquals(u.facets(facetQuery),commonOnly)
    }
    assert(!index.visible(old,"shared"))
    assertEquals(index.read(_.facets(facetQuery)),commonOnly)
    index.unit { u =>
      u.setAdmissionMembership("host","g\u0000roup",true)
      u.setAdmissionEnabled("host",false)
      assert(!u.visible(old,sharedHit))
      u.setAdmissionEnabled("host",true)
      assert(u.visible(old,sharedHit))
      u.setAdmissionEnabled("reader",false)
    }
    assertEquals(index.search(q).total,0L)
    index.unit(_.setAdmissionEnabled("reader",true))
    // Projection and publication identity, current metadata and job state survive account-plane writes.
    assertEquals(index.search(old).hits,List(sharedHit))
    assertEquals(index.read(_.outstanding(Seq(self,shared,unshared,noOwner))),Outstanding(Set.empty,Set.empty))
    index.unit { u =>
      u.remove("host-pending"); u.remove("stranger-pending")
      assertEquals(u.claim(30,Instant.now()),None)
    }
    index.remove("shared")
    assert(!index.read(_.visible(old,sharedHit)))
    assert(!index.visible(q,"shared"))
    assert(index.visible(query(RetrievalMode.Lexical),"private"))
    assert(!index.visible(query(RetrievalMode.Lexical),"mine"))
  }

  /** Writes admission facts in several units: one unit of some thousand single-fact writes is longer than a unit may
    * last on a store that bounds a unit's duration. */
  private def plantFacts(index: IndexUnderTest,accounts: Set[String],edges: Set[AdmissionEdge]): Unit = {
    accounts.grouped(256).foreach(part => index.unit(u => part.foreach(u.setAdmissionEnabled(_,true))))
    edges.grouped(256).foreach(part => index.unit(u => part.foreach(e => u.setAdmissionMembership(e.account,e.group,true))))
  }

  /** [[readFacts]] through several reading units of at most 256 pages each. No writer runs between them, which is what
    * T2 asks of a caller that has no single snapshot; a store may bound how long one unit lasts. */
  private def readFactsAcross[A](index: IndexUnderTest,expected: Set[A],limit: Int)(
    pick: RetrievalReads => (Option[A],Int) => AdmissionPage[A]): Vector[A] = {
    val out=Vector.newBuilder[A]
    var seen=Set.empty[A]
    var after=Option.empty[A]
    var more=true
    while(more) index.read { u =>
      val read=pick(u)
      var pages=0
      while(more && pages<256) {
        val page=read(after,limit)
        assert(page.rows.size<=limit)
        page.rows.foreach { row =>
          assert(expected(row) && !seen(row),"unexpected or repeated admission fact")
          seen+=row
          out+=row
        }
        if(page.next.nonEmpty) {
          assert(page.rows.nonEmpty)
          assertEquals(page.next,page.rows.lastOption)
          assert(seen.size<expected.size,"continuation with no more facts")
        }
        after=page.next
        more=after.nonEmpty
        pages+=1
      }
    }
    assertEquals(seen,expected)
    out.result()
  }

  private def readFacts[A](expected: Set[A],limit: Int)(read: (Option[A],Int) => AdmissionPage[A]): Vector[A] = {
    val out=Vector.newBuilder[A]
    var seen=Set.empty[A]
    var after=Option.empty[A]
    var more=true
    while(more) {
      val page=read(after,limit)
      assert(page.rows.size<=limit)
      page.rows.foreach { row =>
        assert(expected(row) && !seen(row),"unexpected or repeated admission fact")
        seen+=row
        out+=row
      }
      if(page.next.nonEmpty) {
        assert(page.rows.nonEmpty)
        assertEquals(page.next,page.rows.lastOption)
        assert(seen.size<expected.size,"continuation with no more facts")
      }
      after=page.next
      more=after.nonEmpty
    }
    assertEquals(seen,expected)
    out.result()
  }

  if(!admissionReadback) test("T2 admission readback: an unimplemented adapter refuses both reads") {
    fixture(None).index.read { u =>
      val unavailable=RetrievalError.unavailable(UnavailableReason.AdmissionReadbackNotImplemented)
      assertEquals(intercept[RetrievalError](u.admissionAccounts(None,1)),unavailable)
      assertEquals(intercept[RetrievalError](u.admissionMemberships(None,1)),unavailable)
    }
  } else {
    test("T2 admission readback: enabled accounts and stored edges, including those of a disabled account") {
      val index=fixture(None).index
      val edge=AdmissionEdge("reader","g\u0000roup")
      index.unit { u =>
        assertEquals(u.admissionAccounts(None,1),AdmissionPage[String](Vector.empty,None))
        assertEquals(u.admissionMemberships(None,1),AdmissionPage[AdmissionEdge](Vector.empty,None))
        u.setAdmissionEnabled(edge.account,true)
        u.setAdmissionMembership(edge.account,edge.group,true)
        assertEquals(u.admissionAccounts(None,1),AdmissionPage(Vector(edge.account),None))
        u.setAdmissionEnabled(edge.account,false)
        assertEquals(u.admissionAccounts(None,1),AdmissionPage[String](Vector.empty,None))
        assertEquals(u.admissionMemberships(None,1),AdmissionPage(Vector(edge),None))
        u.setAdmissionEnabled(edge.account,true)
        u.setAdmissionMembership(edge.account,edge.group,false)
      }
      index.read { u =>
        assertEquals(u.admissionAccounts(None,1),AdmissionPage(Vector(edge.account),None))
        assertEquals(u.admissionMemberships(None,1),AdmissionPage[AdmissionEdge](Vector.empty,None))
      }
    }

    test("T2 admission readback: seek all short keys at each limit, including after deleted cursor rows") {
      val index=fixture(None).index
      val max=AdmissionPage.MaxLimit
      val special=Set("a","ab","a:b","é","猫","a\u0000")
      // Every key is a cursor: some hundred facts are read a fact a page, two a page and all in one page. (A fact
      // costs a request on a store without a bulk write and a page costs one everywhere, so the set that is read a
      // fact a page is small; the page boundaries of the largest page have the larger set below.)
      val accounts=(0 until 256).map(i => s"account-$i").toSet++special
      // Many groups of a single account exercise the raw group tie-breaker within one account hash.
      val edges=accounts.map(AdmissionEdge(_,"g"))++special.map(AdmissionEdge("a",_))
      plantFacts(index,accounts,edges)
      val order=for(limit <- Vector(1,2,max)) yield (
        readFactsAcross(index,accounts,limit)(_.admissionAccounts),readFactsAcross(index,edges,limit)(_.admissionMemberships))
      assert(order.forall(_==order.head),"page size changes the adapter's order")
      val (orderedAccounts,orderedEdges)=order.head
      val (accountCursor,edgeCursor,tailAccounts,tailEdges)=
        (orderedAccounts(1),orderedEdges(1),orderedAccounts.slice(2,4),orderedEdges.slice(2,4))
      index.unit { u =>
        u.setAdmissionEnabled(accountCursor,false)
        u.setAdmissionMembership(edgeCursor.account,edgeCursor.group,false)
      }
      index.read { u =>
        assertEquals(u.admissionAccounts(Some(accountCursor),2),AdmissionPage(tailAccounts,tailAccounts.lastOption))
        assertEquals(u.admissionMemberships(Some(edgeCursor),2),AdmissionPage(tailEdges,tailEdges.lastOption))
      }
      // More than two of the largest pages, read at that size and at one that does not divide them.
      val more=(256 to 2*max).map(i => s"account-$i").toSet
      plantFacts(index,more,more.map(AdmissionEdge(_,"g")))
      val manyAccounts=accounts-accountCursor++more
      val manyEdges=edges-edgeCursor++more.map(AdmissionEdge(_,"g"))
      assert(manyAccounts.size>2*max && manyEdges.size>2*max)
      val largeOrder=for(limit <- Vector(max,257)) yield (
        readFactsAcross(index,manyAccounts,limit)(_.admissionAccounts),readFactsAcross(index,manyEdges,limit)(_.admissionMemberships))
      assert(largeOrder.forall(_==largeOrder.head),"page size changes the adapter's order")
    }

    test("T2 admission readback: maximum-byte keys fit and continue from shorter pages") {
      val index=fixture(None).index
      val max=AdmissionPage.MaxLimit
      val bound=RetrievalChecks.MaxSourceIdBytes
      val accounts=Vector.tabulate(max/4)(i => f"$i%04d"+"é"*((bound-4)/2)).toSet
      val edges=accounts.map(AdmissionEdge(_,"g"*bound))
      index.unit { u =>
        accounts.foreach(u.setAdmissionEnabled(_,true))
        edges.foreach(e => u.setAdmissionMembership(e.account,e.group,true))
      }
      index.read { u =>
        assert(u.admissionAccounts(None,max).rows.size<accounts.size)
        assert(u.admissionMemberships(None,max).rows.size<edges.size)
        readFacts(accounts,max)(u.admissionAccounts)
        readFacts(edges,max)(u.admissionMemberships)
      }
    }

    test("T2 admission readback: layouts agree before and after binding, without mixing namespaces or binding on read") {
      val f=fixture(None)
      val direct=f.index
      val manifest=new IndexUnderTest(f.backend.admissionManifest(f.namespace))
      val other=f.beside(None).index
      val edge=AdmissionEdge("account","group")
      def read(u: RetrievalReads): (AdmissionPage[String],AdmissionPage[AdmissionEdge]) =
        (u.admissionAccounts(None,2),u.admissionMemberships(None,2))
      val empty=(AdmissionPage[String](Vector.empty,None),AdmissionPage[AdmissionEdge](Vector.empty,None))
      val populated=(AdmissionPage(Vector(edge.account),None),AdmissionPage(Vector(edge),None))
      val before=f.held
      assertEquals(direct.read(read),empty)
      assertEquals(manifest.read(read),empty)
      assertEquals(f.held,before)
      other.unit { u =>
        u.setAdmissionEnabled("other",true)
        u.setAdmissionMembership("other",edge.group,true)
      }
      direct.unit { u =>
        u.setAdmissionEnabled(edge.account,true)
        u.setAdmissionMembership(edge.account,edge.group,true)
      }
      assertEquals(direct.read(read),populated)
      assertEquals(manifest.read(read),populated)
      val marker=manifest.unit { u =>
        assertEquals(read(u),populated)
        u.createIncarnation("source",Incarnation(0L,false))(true)
      }
      assert(marker.live)
      assertEquals(direct.read(read),populated)
      assertEquals(manifest.read(read),populated)
      refused("config")(direct.put(projected("incompatible","layout")))
      assertEquals(other.read(read),(AdmissionPage(Vector("other"),None),AdmissionPage(Vector(AdmissionEdge("other",edge.group)),None)))
    }

    test("T4 layout binding still guards replay of a completed Direct publication") {
      val f=fixture(Some(profile))
      val direct=f.index
      val manifest=new IndexUnderTest(f.backend.admissionManifest(f.namespace))
      direct.put(projected("source","layout"))
      val (claim,generation)=direct.unit { u =>
        val claim=u.claim(30,Instant.now()).get
        u.accept(claim,0,List(vector))
        (claim,u.publish(claim))
      }
      assertEquals(direct.unit(_.publish(claim)),generation)
      refused("config")(manifest.unit(_.publish(claim)))
    }

    test("T2 admission readback: writing views see earlier writes and rollback restores the old facts") {
      val f=fixture(None)
      val manifest=new IndexUnderTest(f.backend.admissionManifest(f.namespace))
      for(index <- Vector(f.index,manifest)) {
        val rollback=new IllegalStateException("rollback admission facts")
        val failure=intercept[IllegalStateException] {
          index.unit { u =>
            u.setAdmissionEnabled("reader",true)
            u.setAdmissionMembership("reader","group",true)
            assertEquals(u.admissionAccounts(None,1),AdmissionPage(Vector("reader"),None))
            assertEquals(u.admissionMemberships(None,1),AdmissionPage(Vector(AdmissionEdge("reader","group")),None))
            throw rollback
          }
        }
        assert(failure eq rollback)
        index.read { u =>
          assertEquals(u.admissionAccounts(None,1),AdmissionPage[String](Vector.empty,None))
          assertEquals(u.admissionMemberships(None,1),AdmissionPage[AdmissionEdge](Vector.empty,None))
        }
      }
    }

    test("T2 admission readback: invalid limits and cursor keys are refused") {
      val index=fixture(None).index
      index.read { u =>
        for(limit <- List(0,AdmissionPage.MaxLimit+1)) {
          refused("invalid")(u.admissionAccounts(None,limit))
          refused("invalid")(u.admissionMemberships(None,limit))
        }
        for(key <- List("é"*(RetrievalChecks.MaxSourceIdBytes/2+1),"","\uD800")) {
          refused("invalid")(u.admissionAccounts(Some(key),1))
          refused("invalid")(u.admissionMemberships(Some(AdmissionEdge(key,"group")),1))
          refused("invalid")(u.admissionMemberships(Some(AdmissionEdge("account",key)),1))
        }
      }
    }
  }

  test("T2 reader: no cap at the principal bound, even though no source grants an audience label") {
    val index=fixture(None).index
    val q=query(RetrievalMode.Lexical).withReader("reader")
    index.unit { u =>
      u.setAdmissionEnabled("reader",true)
      u.setAdmissionMembership("reader","large-group",true)
    }
    (1 to 1537).grouped(128).foreach { batch =>
      index.unit { u =>
        u.putAll(batch.map { i =>
          val owner=s"group-owner-$i"
          u.setAdmissionEnabled(owner,true)
          u.setAdmissionMembership(owner,"large-group",true)
          projected(s"source-$i","shared").copy(audience=Set.empty,admissionOwner=Some(owner))
        })
      }
    }
    val page=index.search(q)
    assertEquals(page.total,1537L)
    assertEquals(page.hits.size,q.limit)
    assert(index.visible(q,"source-1537"))
    assertEquals(index.read(_.values(values(q))),List(row("shared",1537L)))
  }

  test("T2 reader: malformed relation keys are refused instead of being decoded lossily") {
    val index=fixture(None).index
    List("","\uD800","x"*(RetrievalChecks.MaxSourceIdBytes+1)).foreach { key =>
      refused("invalid")(index.unit(_.setAdmissionEnabled(key,true)))
      refused("invalid")(index.unit(_.setAdmissionMembership("owner",key,true)))
      refused("invalid")(index.put(projected("head","x").copy(admissionOwner=Some(key))))
      refused("invalid")(index.search(query(RetrievalMode.Lexical).withReader(key)))
    }
  }

  test("T2 describe: replace only metadata in the unit, preserving published generation, chunks and completed job") {
    val f=fixture(); val policy=IndexingPolicy(true,allowOptIn=true,allowOptOut=true)
    val index=f.open(f.profile,f.candidatesPerLeg,Some(policy))
    val head=projected("head","old").copy(owners=Set("indexing-owner"),admissionOwner=Some("reader"))
    index.unit { u => u.setAdmissionEnabled("reader",true); u.put(head) }
    index.publishAll()
    val before=modes.map(mode => index.search(query(mode)).hits.head)
    val q=query(RetrievalMode.Lexical).withReader("reader").copy(filters=Vector(eqProject("new")))
    val newHead=head.copy(attributes=Vector(pair("new"),pair("extra")),audience=Set("changed"),archived=true)
    val abort=new IllegalStateException("rollback description")
    val failure=intercept[IllegalStateException] {
      index.unit { u =>
        describe(u,newHead)
        assert(u.visible(q.copy(includeArchived=true),before.head))
        assert(!u.visible(query(RetrievalMode.Lexical),before.head))
        throw abort
      }
    }
    assert(failure eq abort)
    assert(!index.visible(q.copy(includeArchived=true),"head"))
    index.unit { u =>
      describe(u,newHead)
      assert(!u.visible(q,"head"))
      assertEquals(u.outstanding(Seq(newHead)),Outstanding(Set.empty,Set.empty))
    }
    modes.zip(before).foreach { (mode,hit) =>
      assertEquals(index.search(q.copy(mode=mode,includeArchived=true)).hits,List(hit))
      assertEquals(index.search(q.copy(mode=mode,includeArchived=true,filters=Vector(eqProject("old")))).total,0L)
    }
    assertEquals(index.unit(_.claim(30,Instant.now())),None)
    refused("conflict")(index.unit(u => describe(u,newHead.copy(version="old-version"))))
    refused("invalid")(index.unit(u => describe(u,newHead.copy(attributes=Vector(pair("new"),pair("new"))))))
    f.backend.choose(policy,"indexing-owner",IndexingChoice.Disable)
    assert(!index.visible(q.copy(includeArchived=true),"head"))
  }

  test("T2 describe: absent and removed heads stay absent; eligibility and expiry affect claims") {
    val index=fixture().index
    val held=projected("held","x").copy(eligible=false)
    val removed=projected("removed","x")
    index.unit { u => u.putAll(Seq(held,removed)); u.remove(removed.id) }
    val q=query(RetrievalMode.Lexical)
    index.unit { u =>
      describe(u,removed.copy(version="not-current"))
      describe(u,removed.copy(id="unknown"))
      assert(!u.visible(q,"removed")); assert(!u.visible(q,"unknown"))
      describe(u,held.copy(eligible=true,expiresAt=Some(EpochSeconds(BigDecimal(0)))))
      assertEquals(u.claim(30,Instant.now()),None)
      assert(!u.visible(q,"held"))
      describe(u,held.copy(eligible=true))
    }
    assertEquals(index.search(q).hits.map(_.id),List("held"))
    val claim=index.unit(_.claim(30,Instant.now())).get
    assertEquals(claim.sourceId,"held")
    index.unit(u => describe(u,held.copy(eligible=true,expiresAt=Some(EpochSeconds(BigDecimal(0))))))
    refused("stale-claim")(index.read(_.requireCurrent(claim)))
    refused("invalid")(index.unit(u => describe(u,removed.copy(id="x"*(RetrievalChecks.MaxSourceIdBytes+1)))))
    refused("invalid")(index.unit(u => describe(u,removed.copy(id="unknown",expiresAt=Some(EpochSeconds(BigDecimal("1e38")))))))
  }

  test("T2 values: scoped distinct-source counts include zero chunks, raw empty and unsigned UTF-8 seeks") {
    val index=fixture().index
    index.unit(_.putAll(Seq(projected("first","","two","\uE000","\uD800\uDC00"),projected("chunkless","","two").copy(chunks=Nil),
      projected("one","three"),projected("private","two").copy(audience=Set("other")),projected("archived","two").copy(archived=true),
      projected("expired","two").copy(expiresAt=Some(query(RetrievalMode.Lexical).now)),projected("ineligible","two").copy(eligible=false),projected("filtered","three").copy(attributes=Vector(pair("three"),ProjectionAttribute(state,raw("deny")))))))
    val q=query(RetrievalMode.Lexical).copy(filters=Vector(Not(Equal(state,raw("deny")))))
    val base=values(q)
    index.read { r =>
      assertEquals(r.values(base),List(row("",2L),row("three",1L),row("two",2L),row("\uE000",1L),row("\uD800\uDC00",1L)))
      assertEquals(r.values(base.copy(after=Some(ValueCursor.ByValue(raw("tier"))),limit=1)),List(row("two",2L)))
      assertEquals(r.values(base.copy(after=Some(ValueCursor.ByValue(raw(""))),limit=1)),List(row("three",1L)))
      assertEquals(r.values(base.copy(order=ValueOrder.ByCount,after=Some(ValueCursor.ByCount(2L,raw("tier"))))),
        List(row("two",2L),row("three",1L),row("\uE000",1L),row("\uD800\uDC00",1L)))
      assertEquals(r.values(base.copy(order=ValueOrder.ByCount,after=Some(ValueCursor.ByCount(2L,raw("two"))),limit=1)),List(row("three",1L)))
      assertEquals(r.values(base.copy(scope=q.copy(among=Some(SourceIds.of(Set("chunkless","private")))).scope)),List(row("",1L),row("two",1L)))
      assertEquals(r.values(base.copy(scope=q.copy(among=Some(SourceIds.of(Set.empty))).scope)),Nil)
      assertEquals(r.values(base.copy(corpus=ValueCorpus.Publications)),Nil)
    }
    index.publishAll()
    index.put(projected("unpublished","two"))
    assertEquals(index.read(_.values(base.copy(corpus=ValueCorpus.Publications))),
      List(row("",2L),row("three",1L),row("two",2L),row("\uE000",1L),row("\uD800\uDC00",1L)))
  }

  test("T2 values: fold filter precedes limit; charge just the delivered raw spellings, before delivery") {
    val index=fixture(None).index
    index.put(projected("head","A","İ\u0000\n\"\\🚀","ΟΣ","ος","οσ"))
    val base=values(query(RetrievalMode.Lexical))
    assertEquals(index.read(_.values(base.copy(contains=Some("ΟΣ")))),List(row("ΟΣ",1L),row("ος",1L)))
    var charges=List.empty[Long]
    val selected=base.copy(contains=Some("i\u0307"),limit=1,budget=ValuesBudget.Admitted(5.seconds,bytes => charges=charges :+ bytes))
    assertEquals(index.read(_.values(selected)),List(row("İ\u0000\n\"\\🚀",1L)))
    assertEquals(charges,List(39L)) // 21 bytes of row syntax/count and 18 of escaped raw value
    assertEquals(index.read(_.values(selected.copy(contains=Some("not found")))),Nil)
    assertEquals(charges,List(39L,0L))
    val rejected=new IllegalStateException("read budget exhausted")
    val failure=intercept[IllegalStateException] {
      index.read(_.values(selected.copy(budget=ValuesBudget.Admitted(5.seconds,bytes => { assertEquals(bytes,39L); throw rejected }))))
    }
    assert(failure eq rejected)
    assertEquals(index.read(_.values(selected.copy(budget=ValuesBudget.Unrestricted))),List(row("İ\u0000\n\"\\🚀",1L)))
  }

  test("T2 values: limits, cursor order and operands are checked even on an empty corpus") {
    val index=fixture(None).index
    val base=values(query(RetrievalMode.Lexical))
    val cap=base.copy(limit=ValuesQuery.MaxLimit)
    assertEquals(index.read(_.values(cap)),Nil)
    List(base.copy(limit=0),base.copy(limit=ValuesQuery.MaxLimit+1),base.copy(after=Some(ValueCursor.ByCount(1L,raw("x")))),
      base.copy(order=ValueOrder.ByCount,after=Some(ValueCursor.ByCount(0L,raw("x")))),base.copy(after=Some(ValueCursor.ByValue(raw("\uD800")))),
      base.copy(contains=Some("\uD800")),base.copy(budget=ValuesBudget.Admitted(Duration.Zero,_ => fail("charged invalid read"))))
      .foreach(invalid => refused("invalid")(index.read(_.values(invalid))))
    assertEquals(index.read(_.values(base.copy(corpus=ValueCorpus.Publications))),Nil)
  }

  test("T2 values: live consent hides publications, not field-only head metadata") {
    val f=fixture(); val policy=IndexingPolicy(true,allowOptIn=true,allowOptOut=true)
    val index=f.open(f.profile,f.candidatesPerLeg,Some(policy))
    val owner=s"${f.namespace}/owner"
    val base=values(query(RetrievalMode.Lexical)); val published=base.copy(corpus=ValueCorpus.Publications)
    index.put(projected("head","x").copy(owners=Set(owner)))
    index.publishAll()
    assertEquals(index.read(_.values(published)),List(row("x",1L)))
    f.backend.choose(policy,owner,IndexingChoice.Disable)
    assertEquals(index.read(_.values(published)),Nil)
    assertEquals(index.read(_.values(base)),List(row("x",1L)))
    f.backend.choose(policy,owner,IndexingChoice.Enable)
    assertEquals(index.read(_.values(published)),List(row("x",1L)))
  }

  test("T2 facets: charge project, branch and tag as one page before delivering any field") {
    val branch=AttributeKey.parse("branch"); val tag=AttributeKey.parse("tag")
    val index=fixture(None).index
    def named(key: AttributeKey,text: String): ProjectionAttribute = ProjectionAttribute(key,raw(text))
    index.unit(_.putAll(Seq(
      projected("one","atlas").copy(attributes=Vector(pair("atlas"),named(branch,"main"),named(tag,"A"),named(tag,"b"))),
      projected("two","atlas").copy(attributes=Vector(pair("atlas"),named(branch,"main"),named(tag,"b"))),
      projected("three","zeta").copy(attributes=Vector(pair("zeta"),named(branch,"other"))))))
    val base=FacetsQuery(query(RetrievalMode.Lexical).scope,ValueCorpus.Heads,
      Vector(FacetField(2,tag,2),FacetField(0,field,2),FacetField(1,branch,1)),ValuesBudget.Unrestricted)
    val expected=List(FacetValueCount(0,1,raw("atlas"),2L),FacetValueCount(0,2,raw("zeta"),1L),
      FacetValueCount(1,1,raw("main"),2L),FacetValueCount(2,1,raw("b"),2L),FacetValueCount(2,2,raw("A"),1L))
    var charged=Vector.empty[Long]
    val admitted=base.copy(budget=ValuesBudget.Admitted(5.seconds,bytes => charged :+= bytes))
    assertEquals(index.read(_.facets(admitted)),expected)
    assertEquals(charged,Vector(245L))
    val rejected=new IllegalStateException("combined facet page exceeds budget")
    charged=Vector.empty
    val failure=intercept[IllegalStateException] {
      index.read(_.facets(base.copy(budget=ValuesBudget.Admitted(5.seconds,bytes => {
        charged :+= bytes
        if(bytes>101L) throw rejected
      }))))
    }
    assert(failure eq rejected)
    assertEquals(charged,Vector(245L))
    List(Vector.empty,Vector(FacetField(0,field,300),FacetField(1,tag,1)),Vector(FacetField(0,field,1),FacetField(0,tag,1)))
      .foreach(fields => refused("invalid")(index.read(_.facets(base.copy(fields=fields)))))
  }

  private val chargeOriginal=raw("b")
  private val chargeReplacement=raw("a") // Same byte cost, but not the page that was selected.
  private val chargeOtherField=raw("retained")

  private def chargeWrites[A](name: String,expected: List[A],replaced: List[A],bytes: Long)
    (select: (RetrievalReads,RetrievalScope,ValuesBudget) => List[A]): Unit = {
    def projection(id: String): SourceProjection = projected(id,chargeOriginal.value)
      .copy(attributes=Vector(ProjectionAttribute(field,chargeOriginal),ProjectionAttribute(state,chargeOtherField)))
    def scope(id: String): RetrievalScope = query(RetrievalMode.Lexical).copy(among=Some(SourceIds.of(Set(id)))).scope
    def replace(u: RetrievalUnit,head: SourceProjection): Unit =
      describe(u,head.copy(attributes=Vector(ProjectionAttribute(field,chargeReplacement),ProjectionAttribute(state,chargeOtherField))))

    test(s"T2 $name: a charge can write unrelated data in the same unit") {
      val index=fixture(None).index
      val other=projection("other")
      index.unit(_.putAll(Seq(projection("selected"),other)))
      var charged=Vector.empty[Long]
      val delivered=index.unit { u =>
        select(u,scope("selected"),ValuesBudget.Admitted(5.seconds,cost => {
          replace(u,other)
          charged :+= cost
        }))
      }
      assertEquals(delivered,expected)
      assertEquals(charged,Vector(bytes))
      assertEquals(index.read(select(_,scope(other.id),ValuesBudget.Unrestricted)),replaced)
    }

    test(s"T2 $name: a charge can move an unselected value ahead of the admitted page") {
      val index=fixture(None).index
      val other=projected("other","c")
      val all=query(RetrievalMode.Lexical).scope
      index.unit(_.putAll(Seq(projection("selected"),other)))
      var charged=Vector.empty[Long]
      val delivered=index.unit { u =>
        select(u,all,ValuesBudget.Admitted(5.seconds,cost => {
          describe(u,other.copy(attributes=Vector(ProjectionAttribute(field,chargeReplacement))))
          charged :+= cost
        }))
      }
      assertEquals(delivered,expected)
      assertEquals(charged,Vector(bytes))
      assertEquals(index.read(select(_,all,ValuesBudget.Unrestricted)),replaced)
    }

    test(s"T2 $name: a charge replacing selected rows yields the original page or invalid") {
      val index=fixture(None).index
      val head=projection("selected")
      index.put(head)
      val selected=scope(head.id)
      var charged=Vector.empty[Long]
      var delivered=Option.empty[List[A]]
      val refused=try {
        index.unit { u =>
          delivered=Some(select(u,selected,ValuesBudget.Admitted(5.seconds,cost => {
            replace(u,head)
            charged :+= cost
          })))
        }
        false
      } catch {
        case error: RetrievalError =>
          assertEquals(error.code,"invalid",error.getMessage)
          true
      }
      assertEquals(charged,Vector(bytes))
      assertEquals(delivered,Option.unless(refused)(expected))
      assertEquals(index.read(select(_,selected,ValuesBudget.Unrestricted)),if(refused) expected else replaced)
    }
  }

  chargeWrites("values",List(ValueCount(chargeOriginal,1L)),List(ValueCount(chargeReplacement,1L)),ValueCount.bytes(chargeOriginal,1L)) {
    (reads,scope,budget) => reads.values(ValuesQuery(scope,ValueCorpus.Heads,field,ValueOrder.ByValue,None,None,1,budget))
  }
  private val chargeRetainedFacet=FacetValueCount(0,1,chargeOtherField,1L)
  chargeWrites("facets",List(chargeRetainedFacet,FacetValueCount(1,1,chargeOriginal,1L)),
    List(chargeRetainedFacet,FacetValueCount(1,1,chargeReplacement,1L)),
    FacetValueCount.bytes(0,1,chargeOtherField,1L)+FacetValueCount.bytes(1,1,chargeOriginal,1L)) {
    (reads,scope,budget) => reads.facets(FacetsQuery(scope,ValueCorpus.Heads,Vector(FacetField(1,field,1),FacetField(0,state,1)),budget))
  }

  test("T2 values: an incompatible installed zero-chunk publication counts, unlike unpublished or nonconsenting heads") {
    val f=fixture(); val policy=IndexingPolicy(true,allowOptIn=true,allowOptOut=true)
    val index=f.open(f.profile,f.candidatesPerLeg,Some(policy))
    val admitted=s"${f.namespace}/admitted"; val hidden=s"${f.namespace}/hidden"
    index.put(projected("old","old").copy(chunks=Nil,owners=Set(admitted)))
    index.put(projected("withdrawn","withdrawn").copy(chunks=Nil,owners=Set(hidden)))
    index.publishAll()
    index.put(projected("pending","pending").copy(chunks=Nil,owners=Set(admitted)))
    f.backend.choose(policy,hidden,IndexingChoice.Disable)
    val other=f.profile.map(p => p.copy(space=p.space.copy(revision="new-profile")))
    val published=values(query(RetrievalMode.Lexical)).copy(corpus=ValueCorpus.Publications)
    assertEquals(f.open(other,f.candidatesPerLeg,Some(policy)).read(_.values(published)),List(row("old",1L)))
    assertEquals(f.open(None,f.candidatesPerLeg,Some(policy)).read(_.values(published)),List(row("old",1L)))
  }

}
