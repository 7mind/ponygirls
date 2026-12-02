package ponygirls.retrieval.contract

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import ponygirls.retrieval.*
import java.nio.charset.StandardCharsets.UTF_8
import java.time.Instant
import java.util.Base64
import scala.concurrent.duration.*

/** What every index guarantees a caller, stated against the port and run on every implementation. */
abstract class RetrievalContractTest extends BackendSuite {
  import ControlledFixtures.*
  protected def fresh(): IndexUnderTest = fixture().index
  test("Blackbox: opaque non-UUID IDs, NUL metadata/content round trip without invalidating writes") {
    val store=fresh(); val s=source("not-a-uuid\u0000/α","alpha\u0000original",Set("reader")).copy(version="v\u0000one",attributes=Vector(ProjectionAttribute(field,AttributeValue("with\u0000nul"))))
    store.put(s); store.publishAll()
    List(RetrievalMode.Lexical,RetrievalMode.Semantic,RetrievalMode.Hybrid).foreach { mode =>
      val page=store.search(query(mode).copy(filters=Vector(AttributeFilter.Equal(field,AttributeValue("with\u0000nul")))))
      assertEquals(page.total,1L); assertEquals(page.hits.head.id,s.id); assertEquals(page.hits.head.version,s.version); assertEquals(page.hits.head.chunk,s.chunks.head)
    }
  }
  test("Blackbox: current ACL/filter/archive/exact expiry are applied before counts and selection") {
    val store=fresh(); val base=source("visible","alpha",Set("reader"))
    List(base,base.copy(id="hidden",audience=Set("other")),base.copy(id="archived",archived=true),base.copy(id="expired",expiresAt=Some(EpochSeconds(BigDecimal("4102444800")))),base.copy(id="tiny-future",expiresAt=Some(EpochSeconds(BigDecimal("4102444800.00000000001"))))).foreach(store.put)
    store.publishAll()
    List(RetrievalMode.Lexical,RetrievalMode.Semantic,RetrievalMode.Hybrid).foreach { mode =>
      val page=store.search(query(mode)); assertEquals(page.hits.map(_.id).toSet,Set("visible","tiny-future")); assertEquals(page.total,2L)
      assertEquals(store.search(query(mode).copy(filters=Vector(AttributeFilter.Equal(field,AttributeValue("absent"))))).total,0L)
      assertEquals(store.search(query(mode).copy(includeArchived=true)).total,3L)
    }
  }
  test("Blackbox: a source is visible when its audience intersects the query's principals, in every mode, count and pending") {
    val store=fresh()
    val audiences=Map("room-one" -> Set("r:1"),"room-two" -> Set("r:2"),"direct" -> Set("d:1:alice","x:1"),"other-room" -> Set("r:3"),"nobody" -> Set.empty[String])
    audiences.foreach((id,audience) => store.put(source(id,"alpha",audience)))
    store.publishAll()
    store.put(source("unpublished-room-one","beta",Set("r:1"))); store.put(source("unpublished-other-room","beta",Set("r:3")))
    val cases=List(
      Set("r:1","r:2","d:1:alice","absent") -> Set("room-one","room-two","direct"),
      Set("d:1:alice","x:1") -> Set("direct"),
      Set("x:1") -> Set("direct"),
      Set("r:3","r:2") -> Set("other-room","room-two"),
      Set("absent") -> Set.empty[String])
    List(RetrievalMode.Lexical,RetrievalMode.Semantic,RetrievalMode.Hybrid).foreach { mode =>
      cases.foreach { (labels,expected) =>
        val q=query(mode).copy(principals=Principals.of(labels))
        val page=store.search(q)
        assertEquals((page.hits.map(_.id).toSet,page.total),(expected,expected.size.toLong),s"$mode $labels")
        audiences.keys.foreach(id => assertEquals(store.visible(q,id),expected.contains(id),s"$mode $labels $id"))
      }
      if(mode!=RetrievalMode.Lexical) {
        assertEquals(store.search(query(mode).copy(principals=Principals.of(Set("r:1","r:2")))).pending,1L)
        assertEquals(store.search(query(mode).copy(principals=Principals.of(Set("r:1","r:3")))).pending,2L)
      }
    }
  }
  test("Blackbox: purge removes one source from every mode, is idempotent, and a later projection of its id starts afresh") {
    val store=fresh(); val purged=source("purged","alpha",Set("reader"))
    store.put(purged); store.put(source("kept","alpha",Set("reader"))); store.publishAll()
    store.purge("purged"); store.purge("purged"); store.purge("never-projected")
    List(RetrievalMode.Lexical,RetrievalMode.Semantic,RetrievalMode.Hybrid).foreach { mode =>
      val page=store.search(query(mode)); assertEquals((page.hits.map(_.id),page.total,page.pending),(List("kept"),1L,0L))
      assert(!store.visible(query(mode),"purged"))
    }
    // The same version with other content is a new projection, not a reuse of a version that no longer exists.
    val renewed=purged.copy(chunks=List(InputChunk("renewed","alpha renewed",provenance)))
    store.put(renewed)
    assertEquals(store.search(query(RetrievalMode.Semantic)).pending,1L)
    store.publishAll()
    val page=store.search(query(RetrievalMode.Semantic))
    assertEquals(page.hits.map(h => (h.id,h.chunk)).toSet,Set(("kept",source("kept","alpha",Set("reader")).chunks.head),("purged",renewed.chunks.head)))
  }
  test("Blackbox: caller-owned page limits above 100 preserve selection, offsets and count scope") {
    val store=fresh()
    (1 to 201).foreach(i => store.put(source(f"artifact-$i%03d","alpha",Set("reader"))))
    store.publishAll()
    List(RetrievalMode.Lexical,RetrievalMode.Semantic,RetrievalMode.Hybrid).foreach { mode =>
      val page=store.search(query(mode).copy(limit=200))
      assertEquals(page.hits.size,200); assertEquals(page.total,201L)
      assertEquals(page.hits.map(_.id).distinct.size,200)
      val tail=store.search(query(mode).copy(offset=200,limit=200))
      assertEquals(tail.hits.size,1); assertEquals(tail.total,201L)
      assertEquals((page.hits ++ tail.hits).map(_.id).toSet,(1 to 201).map(i => f"artifact-$i%03d").toSet)
      List(201,Int.MaxValue).foreach(limit => assertEquals(store.search(query(mode).copy(limit=limit)).hits.size,201))
      assertEquals(page.countScope,if(mode==RetrievalMode.Lexical) CountScope.ExactMatches else CountScope.CandidateWindow)
      assertEquals(page.rankingLimit,if(mode==RetrievalMode.Lexical) None else Some(CandidatePolicy.rankingLimit(mode)))
    }
  }
  test("Blackbox: live revocation/delete prevents hydration of previously pinned hit") {
    val store=fresh(); val s=source("one","alpha",Set("reader")); store.put(s); store.publishAll()
    val hit=store.search(query(RetrievalMode.Semantic)).hits.head
    store.put(s.copy(audience=Set.empty))
    assert(!store.visible(query(RetrievalMode.Semantic),hit.id)); assertEquals(store.search(query(RetrievalMode.Lexical)).total,0L)
    store.put(s); store.remove(s.id)
    assert(!store.visible(query(RetrievalMode.Lexical),hit.id)); assertEquals(store.search(query(RetrievalMode.Lexical)).total,0L)
  }
  test("Blackbox: old immutable publication remains served until complete source replacement") {
    val store=fresh(); val old=source("one","alpha old",Set("reader")); store.put(old); store.publishAll()
    store.put(old.copy(version="version-2",chunks=List(InputChunk("second","alpha new",provenance))))
    val served=store.search(query(RetrievalMode.Semantic)); assertEquals((served.hits.head.version,served.pending),("version-1",1L))
    assertEquals(store.search(query(RetrievalMode.Lexical)).hits.head.version,"version-2")
    store.publishAll(); val replaced=store.search(query(RetrievalMode.Semantic)); assertEquals((replaced.hits.head.version,replaced.pending),("version-2",0L))
  }
  test("Blackbox: exact lexical vs bounded semantic/hybrid count scope is explicit even empty pages") {
    val store=fresh(); store.put(source("one","alpha",Set("reader"))); store.publishAll()
    val lex=store.search(query(RetrievalMode.Lexical).copy(offset=1)); assertEquals(lex.total,1L); assertEquals(lex.hits,Nil); assertEquals(lex.countScope,CountScope.ExactMatches); assertEquals(lex.rankingLimit,None)
    List(RetrievalMode.Semantic,RetrievalMode.Hybrid).foreach { mode => val page=store.search(query(mode)); assertEquals(page.countScope,CountScope.CandidateWindow); assertEquals(page.rankingLimit,Some(CandidatePolicy.rankingLimit(mode))) }
  }
  test("Blackbox-GoodCommunication: 37 caller filters and the bounded maximum remain exact conjunctions in every mode") {
    val store=fresh()
    val attributes=Vector.tabulate(RetrievalUnit.MaxFilters)(i => ProjectionAttribute(AttributeKey.parse("filter-"+i),AttributeValue("value-"+i)))
    val filters=attributes.map(a => AttributeFilter.Equal(a.key,a.value))
    store.put(source("matching","alpha",Set("reader")).copy(attributes=attributes))
    store.put(source("excluded","alpha",Set("reader")).copy(attributes=attributes.updated(0,attributes.head.copy(value=AttributeValue("other")))))
    store.publishAll()
    List(RetrievalMode.Lexical,RetrievalMode.Semantic,RetrievalMode.Hybrid).foreach { mode =>
      List(37,RetrievalUnit.MaxFilters).foreach { count =>
        val page=store.search(query(mode).copy(filters=filters.take(count)))
        assertEquals(page.total,1L);assertEquals(page.hits.map(_.id),List("matching"))
      }
      val overflow=query(mode).copy(filters=filters :+ filters.head)
      assertEquals(intercept[RetrievalError](store.search(overflow)).code,"invalid")
    }
  }
  test("Blackbox-GoodCommunication: the bounded maximum of principals remains one exact disjunction in every mode") {
    val store=fresh()
    val labels=(0 until Principals.Max).map(i => s"label-$i").toSet
    store.put(source("matching","alpha",Set(s"label-${Principals.Max-1}","outside")))
    store.put(source("excluded","alpha",Set("outside")))
    store.publishAll()
    store.put(source("pending","alpha",Set("label-0")))
    List(RetrievalMode.Lexical,RetrievalMode.Semantic,RetrievalMode.Hybrid).foreach { mode =>
      val q=query(mode).copy(principals=Principals.of(labels))
      val page=store.search(q)
      val expected=if(mode==RetrievalMode.Lexical) Set("matching","pending") else Set("matching")
      assertEquals((page.hits.map(_.id).toSet,page.total,page.pending),(expected,expected.size.toLong,if(mode==RetrievalMode.Lexical) 0L else 1L))
      assert(store.visible(q,"matching")); assert(!store.visible(q,"excluded"))
    }
  }
  test("Blackbox-GoodCommunication: the index refuses principals that break the invariant at search and at both visible checks") {
    // Only reflection reaches the private constructor; the index is the boundary and checks again.
    def unchecked(values: Set[String]): Principals = {
      val constructor=classOf[Principals].getDeclaredConstructor(classOf[Set[?]])
      constructor.setAccessible(true)
      constructor.newInstance(values)
    }
    val store=fresh(); val s=source("one","alpha",Set("reader","")); store.put(s); store.publishAll()
    val hit=store.search(query(RetrievalMode.Semantic)).hits.head
    List(Set.empty[String],(0 to Principals.Max).map(i => s"label-$i").toSet,Set("reader","")).foreach { values =>
      List(RetrievalMode.Lexical,RetrievalMode.Semantic,RetrievalMode.Hybrid).foreach { mode =>
        val q=query(mode).copy(principals=unchecked(values))
        assertEquals(intercept[RetrievalError](store.search(q)).code,"invalid",s"$mode ${values.size}")
        assertEquals(intercept[RetrievalError](store.unit(_.visible(q,"one"))).code,"invalid")
        assertEquals(intercept[RetrievalError](store.unit(_.visible(q,hit))).code,"invalid")
      }
    }
  }
  test("Blackbox-GoodCommunication: nonpositive page limits remain invalid in every mode") {
    val store=fresh()
    List(RetrievalMode.Lexical,RetrievalMode.Semantic,RetrievalMode.Hybrid).foreach { mode =>
      List(0,-1,Int.MinValue).foreach { limit =>
        assertEquals(intercept[RetrievalError](store.search(query(mode).copy(limit=limit))).code,"invalid")
      }
    }
  }
  test("Blackbox: sources of equal score are ordered, and their jobs claimed, by the base64url form of their ids") {
    val store=fresh()
    val ids=List("a","B","-","z","я","é","0","_")
    val expected=ids.sortBy(id => Base64.getUrlEncoder.withoutPadding.encodeToString(id.getBytes(UTF_8)))
    // Not the order of the ids themselves: the form of "я" begins with a digit, before every letter.
    assertEquals(expected.head,"я"); assertNotEquals(expected,ids.sorted)
    ids.foreach(id => store.put(source(id,"alpha",Set("reader"))))
    val claims=Iterator.continually(store.claim()).takeWhile(_.nonEmpty).flatten.toList
    assertEquals(claims.map(_.sourceId),expected)
    claims.foreach(claim => store.unit { u => u.accept(claim,0,List(vector)); u.publish(claim) })
    modes.foreach(mode => assertEquals(store.search(query(mode)).hits.map(_.id),expected,mode))
  }
  test("Blackbox: of jobs that are due for different reasons, one queued, one returned whose back-off is over and those whose claims' leases have ended, the job of the first source by id is claimed first") {
    val f=fixture(); val store=f.index
    val t0=Instant.parse("2030-01-01T00:00:00Z")
    // Projected in another order than that of their ids, each in a unit of its own.
    List("c","a","d","b").foreach(id => store.put(source(id,"alpha",Set("reader"))))
    val a=store.unit(_.claim(30,t0)).get; val b=store.unit(_.claim(30,t0)).get
    assertEquals((a.sourceId,b.sourceId),("a","b"))
    assertEquals(store.unit(_.fail(a,t0)),Some(t0.plusSeconds(2)))
    // While a's back-off lasts and b's lease runs, the queued jobs are the due ones.
    assertEquals(store.unit(_.claim(30,t0.plusSeconds(1))).map(_.sourceId),Some("c"))
    f.endLeases()
    // Now a is due since its retry time, b and c since their leases ended, d since it was queued: by id, whatever made each due and whenever.
    assertEquals(List.fill(5)(store.unit(_.claim(30,t0.plusSeconds(2))).map(claim => (claim.sourceId,claim.attempt))),List(Some(("a",2)),Some(("b",2)),Some(("c",2)),Some(("d",1)),None))
  }
  test("Blackbox: a projection outside its bounds is invalid, a version reused with other chunks is a conflict, and neither changes what is found") {
    val store=fresh(); val s=source("one","alpha",Set("reader")); val chunk=s.chunks.head
    store.put(s)
    val unpaired="unpaired\ud800"
    val another=source("another","alpha",Set("reader"))
    List(s.copy(id=""),s.copy(version=""),s.copy(chunks=List(chunk,chunk.copy(text="alpha twin"))),s.copy(attributes=s.attributes++s.attributes),
      s.copy(id=unpaired),s.copy(version=unpaired),another.copy(chunks=List(chunk.copy(id=unpaired))),another.copy(chunks=List(chunk.copy(text=unpaired))),
      another.copy(chunks=List(chunk.copy(provenance=provenance.copy(pointer=Some(unpaired))))),another.copy(audience=Set(unpaired)),
      another.copy(attributes=Vector(ProjectionAttribute(field,AttributeValue(unpaired))))).zipWithIndex.foreach { (refused,i) =>
      assertEquals(intercept[RetrievalError](store.put(refused)).code,"invalid",i)
    }
    assertEquals(intercept[RetrievalError](store.put(s.copy(chunks=List(chunk.copy(text="alpha other"))))).code,"conflict")
    assertEquals(store.search(query(RetrievalMode.Lexical)).hits.map(hit => (hit.id,hit.version,hit.chunk)),List(("one","version-1",chunk)))
    // The same version with the same chunks is no conflict, whatever else of the projection changes.
    store.put(s.copy(archived=true))
    assertEquals(store.search(query(RetrievalMode.Lexical)).total,0L)
  }
  test("Blackbox: leases, batches and vectors outside their bounds are invalid for a current claim") {
    val store=fresh(); val s=source("one","alpha",Set("reader"))
    store.put(s.copy(chunks=s.chunks:+InputChunk("second","alpha second",provenance)))
    def invalid(call: RetrievalUnit => Any): Unit = assertEquals(intercept[RetrievalError](store.unit(call)).code,"invalid")
    List(0,-1,RetrievalUnit.MaxLeaseSeconds+1).foreach(seconds => invalid(_.claim(seconds,Instant.now())))
    val claim=store.unit(_.claim(RetrievalUnit.MaxLeaseSeconds,Instant.now())).get
    List(0,RetrievalUnit.MaxLeaseSeconds+1).foreach(seconds => invalid(_.renew(claim,seconds)))
    List((-1,1),(0,0),(0,3),(2,1)).foreach((first,count) => invalid(_.accepted(claim,first,count)))
    List((-1,List(vector)),(0,Nil),(1,List(vector,vector)),(2,List(vector))).foreach((first,vectors) => invalid(_.accept(claim,first,vectors)))
    List(List(1.0,0.0),List(1.0,0.0,0.0,0.0),List(Double.NaN,0.0,1.0),List(Double.PositiveInfinity,0.0,1.0),List(1e100,0.0,0.0),List(0.0,0.0,0.0),List(1e-200,0.0,0.0))
      .foreach(refused => invalid(_.accept(claim,0,List(refused))))
    // Nothing of the refused calls was kept: the claim is current and no vector was accepted.
    assertEquals(store.unit(_.accepted(claim,0,2)),None)
    store.unit { u => u.renew(claim,RetrievalUnit.MaxLeaseSeconds); u.accept(claim,0,List(vector,vector)); u.publish(claim) }
    assertEquals(store.search(query(RetrievalMode.Semantic)).total,1L)
  }
  test("Blackbox: accepted vectors are kept in single precision, and compared as they were offered") {
    val store=fresh(); val s=source("one","alpha",Set("reader"))
    store.put(s.copy(chunks=s.chunks:+InputChunk("second","alpha second",provenance)))
    val claim=store.claim().get
    // The second vector's first component is the smallest single-precision number: its shortest decimal is 1e-45.
    val offered=List(List(0.1,0.30000001192092896,1.0000000001),List(1.4e-45,-0.0,2.5))
    store.unit(_.accept(claim,0,offered))
    assertEquals(store.unit(_.accepted(claim,0,2)),Some(List(List(0.1,0.3,1.0),List(1.0e-45,-0.0,2.5))))
    store.unit(_.accept(claim,0,offered))
    // The vector as it is kept is another offer than the one that was accepted.
    assertEquals(intercept[RetrievalError](store.unit(_.accept(claim,0,List(List(0.1,0.3,1.0))))).code,"conflict")
  }
  test("Blackbox: text that cannot be encoded is invalid where a claim, a hit or a query's scope names it; in a query's text it is no part of a word") {
    val store=fresh(); store.put(source("one","alpha",Set("reader")))
    val unpaired="unpaired\ud800"
    val claim=store.claim().get
    def invalid(call: RetrievalUnit => Any): Unit = assertEquals(intercept[RetrievalError](store.unit(call)).code,"invalid")
    List(claim.copy(sourceId=unpaired),claim.copy(version=unpaired)).foreach { named =>
      invalid(_.requireCurrent(named)); invalid(_.renew(named,30)); invalid(_.accepted(named,0,1)); invalid(_.accept(named,0,List(vector)))
      invalid(_.publish(named)); invalid(_.fail(named,Instant.now()))
    }
    store.unit { u => u.accept(claim,0,List(vector)); u.publish(claim) }
    modes.foreach { mode =>
      invalid(_.visible(query(mode),unpaired)); invalid(_.remove(unpaired)); invalid(_.purge(unpaired))
      invalid(_.search(query(mode).copy(filters=Vector(AttributeFilter.Equal(field,AttributeValue(unpaired)))),Some(vector)))
      assertEquals(store.search(query(mode).copy(text="alpha"+unpaired.takeRight(1))).hits.map(_.id),List("one"),mode)
    }
  }
  test("Blackbox: the retry clock is kept to the microsecond: a returned job is due from the nearest microsecond to its retry time") {
    val store=fresh(); store.put(source("one","alpha",Set("reader")))
    val t0=Instant.parse("2030-01-01T00:00:00.000000400Z")
    val first=store.unit(_.claim(30,t0)).get
    val retryAt=Instant.parse("2030-01-01T00:00:02Z")
    assertEquals(store.unit(_.fail(first,t0)),Some(retryAt))
    assertEquals(store.unit(_.claim(30,retryAt.minusNanos(501))),None)
    assertEquals(store.unit(_.claim(30,retryAt.minusNanos(500))).map(claim => (claim.jobId,claim.attempt)),Some((first.jobId,2)))
  }
  test("Blackbox: a query outside its bounds is invalid in every mode; a semantic offset stays below the ranking limit") {
    val store=fresh(); store.put(source("one","alpha",Set("reader"))); store.publishAll()
    modes.foreach { mode =>
      List(query(mode).copy(text="a"*(RetrievalUnit.MaxQueryLength+1)),query(mode).copy(offset= -1)).foreach { refused =>
        assertEquals(intercept[RetrievalError](store.search(refused)).code,"invalid",mode)
      }
      // The longest text is a query like any other: by words it asks for a word the source does not have.
      assertEquals(store.search(query(mode).copy(text="alpha "*341+"al")).total,if(mode==RetrievalMode.Lexical) 0L else 1L)
    }
    List(RetrievalMode.Semantic,RetrievalMode.Hybrid).foreach { mode =>
      val limit=CandidatePolicy.rankingLimit(mode)
      assertEquals(intercept[RetrievalError](store.search(query(mode).copy(offset=limit))).code,"invalid")
      assertEquals(store.search(query(mode).copy(offset=limit-1)).hits,Nil)
    }
    assertEquals(store.search(query(RetrievalMode.Lexical).copy(offset=CandidatePolicy.rankingLimit(RetrievalMode.Hybrid))).hits,Nil)
  }
  test("Blackbox: a unit of work that only reads answers as one that writes would: queries, visibility and the reads of a claim") {
    val store=fresh(); store.put(source("one","alpha",Set("reader")))
    val claim=store.claim().get
    assertEquals(store.read(_.accepted(claim,0,1)),None)
    store.read(_.requireCurrent(claim))
    store.unit(_.accept(claim,0,List(vector)))
    assertEquals(store.read(_.accepted(claim,0,1)),Some(List(vector)))
    assertEquals(store.unit(_.accepted(claim,0,1)),Some(List(vector)))
    store.unit(_.publish(claim))
    // The claim is no longer current: a unit that only reads is refused as any other.
    assertEquals(intercept[RetrievalError](store.read(_.requireCurrent(claim))).code,"stale-claim")
    assertEquals(intercept[RetrievalError](store.read(_.accepted(claim,0,1))).code,"stale-claim")
    modes.foreach { mode =>
      val embedding=Option.when(mode!=RetrievalMode.Lexical)(vector)
      val page=store.read(_.search(query(mode),embedding))
      assertEquals(page,store.unit(_.search(query(mode),embedding)),mode)
      assertEquals(page.hits.map(_.id),List("one"),mode)
      val seen=store.read(view => (view.visible(query(mode),"one"),view.visible(query(mode),page.hits.head),view.visible(query(mode),"absent")))
      assertEquals(seen,(true,true,false),mode)
      assertEquals(intercept[RetrievalError](store.read(_.search(query(mode).copy(limit=0),embedding))).code,"invalid",mode)
    }
  }
  test("Blackbox: a unit of work that only reads sees of a unit that runs beside it everything or nothing") {
    val index=fixture(None).index; val store=index.store
    val pair=List(source("first","alpha",Set("reader")),source("second","alpha",Set("reader")))
    index.unit(u => pair.foreach(u.put))
    val rounds=40
    // Each unit archives both sources or shows both again: a query that finds one of them saw half a unit.
    val writer=(1 to rounds).toList.traverse_(round => store.unit(u => pair.foreach(s => u.put(s.copy(archived=round%2==1)))))
    val lexical=query(RetrievalMode.Lexical)
    val (observed,last)=(for {
      done <- IO.ref(false)
      seen <- IO.ref(Vector.empty[(Long,Int)])
      reader = store.read(_.search(lexical,None)).flatMap(page => seen.update(_ :+ (page.total,page.hits.size))).whileM_(done.get.map(!_))
      _ <- (writer.guarantee(done.set(true)),reader,reader).parTupled
      observed <- seen.get
      last <- store.read(_.search(lexical,None))
    } yield (observed,last)).timeout(60.seconds).unsafeRunSync()
    assert(observed.nonEmpty)
    assertEquals(observed.filterNot(found => found==(0L,0) || found==(2L,2)),Vector.empty)
    assertEquals(last.hits.map(_.id).toSet,Set("first","second"))
  }
  test("Blackbox: an expiry and a query's time are kept and compared exactly within 38 digits on each side of the decimal point, and invalid beyond") {
    val store=fresh(); val base=source("kept","alpha",Set("reader"))
    val integer="9"*EpochSeconds.MaxIntegerDigits
    val greatest=EpochSeconds(BigDecimal(integer+"."+"9"*EpochSeconds.MaxFractionDigits))
    val justBelow=EpochSeconds(BigDecimal(integer+"."+"9"*(EpochSeconds.MaxFractionDigits-1)+"8"))
    val least=EpochSeconds(BigDecimal("-"+integer+"."+"9"*EpochSeconds.MaxFractionDigits))
    store.put(base.copy(expiresAt=Some(greatest)))
    // Zeros at the end of a fraction are digits as any other: 38 of them are kept, 39 are refused below.
    store.put(base.copy(id="zeros",expiresAt=Some(EpochSeconds(BigDecimal("4102444801."+"0"*EpochSeconds.MaxFractionDigits)))))
    store.put(base.copy(id="long-gone",expiresAt=Some(least)))
    store.publishAll()
    val hit=store.search(query(RetrievalMode.Semantic).copy(now=justBelow)).hits.head
    modes.foreach { mode =>
      // One unit of the last digit before the greatest expiry the source is found; at that instant itself no longer.
      assertEquals(store.search(query(mode).copy(now=justBelow)).hits.map(_.id),List("kept"),mode)
      assertEquals(store.search(query(mode).copy(now=greatest)).total,0L,mode)
      assertEquals((store.visible(query(mode).copy(now=justBelow),"kept"),store.visible(query(mode).copy(now=greatest),"kept")),(true,false),mode)
      assertEquals(store.search(query(mode)).hits.map(_.id).toSet,Set("kept","zeros"),mode)
      assertEquals(store.search(query(mode).copy(now=least)).hits.map(_.id).toSet,Set("kept","zeros"),mode)
    }
    val beyond=List("1e38","-1e38",integer+"9","1e-39","-1e-39","0."+"0"*EpochSeconds.MaxFractionDigits+"1","1."+"0"*EpochSeconds.MaxFractionDigits+"1",
      "4102444801."+"0"*(EpochSeconds.MaxFractionDigits+1),"1e1000","1e-1000","100e2147483647","1e-2147483647","0e2147483647")
      .map(text => EpochSeconds(BigDecimal(text)))
    beyond.zipWithIndex.foreach { (refused,i) =>
      assertEquals(intercept[RetrievalError](store.put(base.copy(id="refused",expiresAt=Some(refused)))).code,"invalid",i)
      assertEquals(intercept[RetrievalError](store.put(base.copy(expiresAt=Some(refused)))).code,"invalid",i)
      modes.foreach { mode =>
        val q=query(mode).copy(now=refused)
        assertEquals(intercept[RetrievalError](store.search(q)).code,"invalid",s"$i $mode")
        assertEquals(intercept[RetrievalError](store.visible(q,"kept")).code,"invalid",s"$i $mode")
        assertEquals(intercept[RetrievalError](store.read(_.visible(q,hit))).code,"invalid",s"$i $mode")
        assertEquals(intercept[RetrievalError](store.unit(_.search(q,Some(vector)))).code,"invalid",s"$i $mode")
      }
    }
    // Nothing of a refused projection was kept, and the expiry of the source the refused ones named is as it was.
    assertEquals(store.search(query(RetrievalMode.Lexical).copy(now=justBelow)).hits.map(_.id),List("kept"))
    assert(!store.visible(query(RetrievalMode.Lexical),"refused"))
  }

  /** Whether the store reads only the sources under a query's id prefixes, where they fit what it sends for the query
    * (ClickHouse), or ignores the prefixes (the in-memory index, PostgreSQL): what decides which sources of its scope
    * a query leaves out whose prefixes do not hold all of them. Either keeps the port's sentence for such a query. */
  protected def readsUnderIdPrefixes: Boolean
  /** Sources whose ids begin with their room: of rooms one, two and three, three published sources each; of rooms one
    * and two a source that is not published; in room one a source of another audience, in room two an archived one. */
  private final class Rooms(val index: IndexUnderTest) {
    private def message(room: Int,n: Int,audience: String): SourceProjection = source(s"room$room:$n",s"alpha message $n of room $room",Set(audience))
    index.unit(_.putAll((for(room <- List(1,2,3); n <- 1 to 3) yield message(room,n,s"r:$room")):+message(1,8,"r:other"):+message(2,9,"r:2").copy(archived=true)))
    index.unit { unit =>
      Iterator.continually(unit.claim(60,Instant.now())).takeWhile(_.nonEmpty).flatten.foreach { claim => unit.accept(claim,0,List(vector)); unit.publish(claim) }
    }
    index.unit(_.putAll(List(message(1,4,"r:1"),message(2,4,"r:2"))))
    /** The query of a member of the rooms. */
    def member(mode: RetrievalMode,rooms: Int*): RetrievalQuery = query(mode).copy(principals=Principals.of(rooms.map(room => s"r:$room").toSet))
    /** The beginnings of the ids of the rooms' sources: six bytes each. */
    def prefixes(rooms: Int*): IdPrefixes = IdPrefixes.of(rooms.map(room => s"room$room:").toSet)
  }
  /** A hit without its score, which in a hybrid query is a rank among the candidates. */
  private def found(page: RetrievalPage): List[(String,String,String,InputChunk)] = page.hits.map(hit => (hit.id,hit.version,hit.generation,hit.chunk))

  test("Blackbox: a query that gives id prefixes which hold every source in its scope answers what the same query without them answers, in every mode: the beginnings of its rooms' ids, more prefixes than it needs, prefixes that hold each other and sources outside its scope; with archived sources, an offset, a filter and another text; and a source is visible as without them") {
    val rooms=new Rooms(fresh())
    val hints=List(rooms.prefixes(1,2),IdPrefixes.of(Set("room1:","room2:","room3:","nothing-begins-so")),IdPrefixes.one("room"),IdPrefixes.of(Set("room1:","room1:1","room2","room2:")))
    val variations=List[RetrievalQuery => RetrievalQuery](identity,_.copy(includeArchived=true),_.copy(offset=2,limit=3),
      _.copy(text="alpha 2",filters=Vector(AttributeFilter.Equal(field,AttributeValue("controlled")))))
    for(mode <- modes; (vary,variation) <- variations.zipWithIndex) {
      val plain=vary(rooms.member(mode,1,2))
      val expected=rooms.index.search(plain)
      hints.foreach(hint => assertEquals(rooms.index.search(plain.copy(under=Some(hint))),expected,s"$mode $variation $hint"))
    }
    // What the query finds without prefixes: by words every head of the two rooms, by vectors every publication, and the two heads without one are pending.
    assertEquals(modes.map { mode => val page=rooms.index.search(rooms.member(mode,1,2)); (page.total,page.pending) },List((8L,0L),(6L,2L),(6L,2L)))
    val ids=List("room1:1","room1:4","room1:8","room2:1","room2:9","room3:1","room4:1")
    modes.foreach { mode =>
      val plain=rooms.member(mode,1,2)
      val seen=rooms.index.read(view => ids.map(view.visible(plain,_)))
      hints.foreach(hint => assertEquals(rooms.index.read(view => ids.map(view.visible(plain.copy(under=Some(hint)),_))),seen,s"$mode $hint"))
    }
  }

  test("Blackbox: a query whose id prefixes do not hold every source in its scope finds every source of its scope under them as without them, and none outside its scope: a store that reads under the prefixes leaves out the sources under none of them and counts what it read, a store that ignores them answers as without them; a source is visible whether it lies under them or not") {
    val rooms=new Rooms(fresh())
    // Rooms one and two are in the query's scope; the sources of room two lie under no prefix.
    val hint=rooms.prefixes(1)
    modes.foreach { mode =>
      val plain=rooms.member(mode,1,2)
      val (whole,hinted)=(rooms.index.search(plain),rooms.index.search(plain.copy(under=Some(hint))))
      val under=found(whole).filter(hit => hint.holds(hit._1))
      // The port's sentence, on every store.
      assert(found(hinted).forall(found(whole).contains),s"$mode: ${found(hinted).map(_._1)}")
      assertEquals(found(hinted).filter(hit => hint.holds(hit._1)),under,mode)
      assert(hinted.total<=whole.total && hinted.pending<=whole.pending,s"$mode: $hinted")
      // Which sources are left out is the store's.
      if(readsUnderIdPrefixes) {
        assertEquals(found(hinted),under,mode)
        assertEquals((hinted.total,hinted.pending,hinted.countScope,hinted.rankingLimit),(under.size.toLong,if(mode==RetrievalMode.Lexical) 0L else 1L,whole.countScope,whole.rankingLimit),mode)
      } else assertEquals(hinted,whole,mode)
      val ids=List("room1:1","room1:4","room2:1","room2:4","room1:8","room2:9","room3:1")
      assertEquals(rooms.index.read(view => ids.map(view.visible(plain.copy(under=Some(hint)),_))),rooms.index.read(view => ids.map(view.visible(plain,_))),mode)
    }
    val lexical=rooms.member(RetrievalMode.Lexical,1,2).copy(under=Some(hint))
    assertEquals(rooms.index.read(view => List("room1:1","room2:1","room2:4","room1:8","room3:1").map(view.visible(lexical,_))),List(true,true,true,false,false))
  }

  test("Blackbox: a query that gives as many id prefixes as the port takes answers what the same query without them answers when they hold its scope, in every mode; more prefixes are invalid") {
    val rooms=new Rooms(fresh())
    val most=IdPrefixes.of(rooms.prefixes(1,2).values++(1 to IdPrefixes.Max-2).map(room => f"elsewhere-$room%03d:"))
    assertEquals((most.values.size,IdPrefixes.Max),(512,512))
    modes.foreach { mode =>
      val plain=rooms.member(mode,1,2)
      assertEquals(rooms.index.search(plain.copy(under=Some(most))),rooms.index.search(plain),mode)
    }
    assertEquals(intercept[RetrievalError](IdPrefixes.of(most.values+"one-too-many:")).code,"invalid")
  }
}
