package ponygirls.retrieval.postgres

import ponygirls.retrieval.*
import ponygirls.retrieval.contract.ControlledFixtures.*
import ponygirls.retrieval.lexical.{LexicalRule,WordCandidates}
import java.lang.reflect.{InvocationTargetException,Proxy}
import java.sql.{Connection,DriverManager}
import java.time.Instant
import java.util.Properties
import scala.util.Using

class PostgresRankingTest extends munit.FunSuite {
  private val scope=query(RetrievalMode.Lexical).scope
  private val alpha=MemberClause(LexicalRule.compileTerm(Vector("alpha")),Vector.empty,Vector.empty)
  private def members(scope: RetrievalScope,clauses: Vector[MemberClause]): MembersRequest =
    MembersRequest(scope,ValueCorpus.Heads,clauses,SourceOrder.Utf8,ReadDeadline.StoreDefault)
  private def withResultBuffer[A](bytes: Int)(run: Connection => A): A = {
    val props=new Properties
    props.setProperty("user","postgres")
    props.setProperty("maxResultBuffer",bytes.toString)
    Using.resource(DriverManager.getConnection(PostgresBackend.url,props)) { c =>
      c.setAutoCommit(false)
      run(c)
    }
  }

  test("read-only membership binds wide raw filters and explicit ids before one selection") {
    val f=new PgFixture(None)
    val wide=AttributeValue("\u0000"+("λa"*400000))
    val id="wanted"
    val count=1000
    val ids=(0 until count-1).iterator.map { i =>
      val suffix=i.toString
      "x"*(RetrievalChecks.MaxSourceIdBytes-suffix.length)+suffix
    }.toSet+id
    f.store.put(source(id,"alpha",Set("reader")).copy(attributes=Vector(ProjectionAttribute(field,wide))))
    val equal=AttributeFilter.Equal(field,wide)
    val absent=AttributeFilter.Equal(field,AttributeValue("different"))
    val routed=AttributeFilter.Routed(AttributeFilter.And(equal,AttributeFilter.Not(absent)))
    val request=members(scope.copy(among=Some(SourceIds.of(ids)),filters=Vector(routed)),Vector(
      alpha.copy(filters=Vector(routed)),alpha.copy(filters=Vector(AttributeFilter.Routed(AttributeFilter.Not(equal))))))
    f.tx { c =>
      Jdbc.exec(c,"SET TRANSACTION READ ONLY")
      val read=f.index.reads(c)
      val expected=List(MemberRef(id,"version-1",None,Vector(MemberMatch(0,0,"first"))))
      assertEquals(read.members(request,List.empty[MemberRef])((acc,p) => p::acc),expected)
      assertEquals(read.members(request,List.empty[MemberRef])((acc,p) => p::acc),expected)
    }
  }

  test("a read-only rank stages and replays one wide ID restriction before its lexical cut") {
    val f=new PgFixture(None)
    f.store.unit(_.putAll(List(source("kept","alpha",Set("reader")),source("outside","alpha alpha",Set("reader")))))
    val padding="x"*(RetrievalChecks.MaxSourceIdBytes-3)
    val ids=RankRestriction.of((100 until 200).map(i => padding+i) :+ "kept")
    val r=RankRequest(scope,RetrievalMode.Lexical,Some(LexicalRule.compileWeb("alpha")),Vector.empty,HybridReach.Every,
      WordCandidates.AllMatches,SemanticWindow.Chunks,RankRequest.SemanticScan.BestEffort,SourceOrder.Utf8,1,RankPage.Page(0,1),
      ReadDeadline.StoreDefault,Some(ids))
    val answer=Ranked(List(RankedRef("kept","version-1",None,0,"first",true,1L,None,1d,1)),1,CountScope.ExactMatches,None,None)
    f.tx { c =>
      Jdbc.exec(c,"SET TRANSACTION READ ONLY")
      val reads=f.index.reads(c)
      assertEquals(reads.rank(r,None),answer)
      assertEquals(reads.rank(r,None),answer)
    }
  }

  test("an indivisible scope beyond the PostgreSQL Bind envelope refuses before sending a statement") {
    val f=new PgFixture(None)
    val sixteenMiB=AttributeValue("x"*(16*1024*1024))
    val filters=Vector.fill(RetrievalUnit.MaxFilters)(AttributeFilter.Equal(field,sixteenMiB))
    val request=members(scope.copy(filters=filters),Vector(alpha))
    f.tx { c =>
      val preflightOnly=Proxy.newProxyInstance(classOf[Connection].getClassLoader,Array[Class[?]](classOf[Connection]),(_,method,args) => {
        assert(method.getName!="prepareStatement","an unrepresentable scope submitted SQL")
        try method.invoke(c,Option(args).getOrElse(Array.empty[AnyRef])*)
        catch { case e: InvocationTargetException => throw e.getCause }
      }).asInstanceOf[Connection]
      val refused=intercept[RetrievalError](f.index.reads(preflightOnly).members(request,0)((n,_) => n+1))
      assertEquals(refused.reason,Some(UnavailableReason.CapacityExceeded))
    }
  }

  test("membership folds a result larger than the connection's result buffer on one cursor") {
    val f=new PgFixture(None)
    val version="v"*(192*1024)
    val count=8
    val requestedClauses=16
    val ids=(0 until count).map(i => s"wide-$i").toList
    f.store.unit(_.putAll(ids.map(id => source(id,"alpha",Set("reader")).copy(version=version))))
    val request=members(scope,Vector.fill(requestedClauses)(alpha))
    withResultBuffer(16*1024*1024) { c =>
      val result=f.index.reads(c).members(request,List.empty[String]) { (seen,ref) =>
        assertEquals(ref.version,version)
        assertEquals(ref.matches.map(_.clause),(0 until requestedClauses).toVector)
        ref.source::seen
      }
      assertEquals(result.reverse,ids)
      c.commit()
    }
  }

  test("an indivisible reference wider than the driver's result buffer refuses capacity") {
    val f=new PgFixture(None)
    val version="v"*(192*1024)
    f.store.put(source("wide","alpha",Set("reader")).copy(version=version))
    withResultBuffer(128*1024) { c =>
      val refused=intercept[RetrievalError] {
        f.index.reads(c).members(members(scope,Vector(alpha)),())((_,_) => fail("the wide ref was delivered"))
      }
      assertEquals(refused.reason,Some(UnavailableReason.CapacityExceeded))
    }
  }

  test("a concurrent revocation between membership batches affects a new call but not the open fold") {
    val f=new PgFixture(None)
    val ids=(0 until 129).map(i => f"item-$i%03d").toList
    val reader="rank-reader"
    val owner="rank-owner"
    val group="rank-group"
    f.store.unit { u =>
      List(reader,owner).foreach { account =>
        u.setAdmissionEnabled(account,true)
        u.setAdmissionMembership(account,group,true)
      }
      u.putAll(ids.map(id => source(id,"alpha",Set.empty).copy(admissionOwner=Some(owner))))
    }
    val request=members(scope.copy(admission=SourceAdmission.Reader(reader)),Vector.fill(3)(alpha))
    f.tx { c =>
      assertEquals(c.getTransactionIsolation,Connection.TRANSACTION_READ_COMMITTED)
      var revocation=false
      var fetched=0
      val interleaved=Proxy.newProxyInstance(classOf[Connection].getClassLoader,Array[Class[?]](classOf[Connection]),(_,method,args) => {
        if(method.getName=="prepareStatement" && args(0).asInstanceOf[String].startsWith("FETCH FORWARD")) {
          fetched+=1
          if(fetched==2) {
            f.store.unit(_.setAdmissionMembership(reader,group,false))
            revocation=true
          }
        }
        try method.invoke(c,Option(args).getOrElse(Array.empty[AnyRef])*)
        catch { case e: InvocationTargetException => throw e.getCause }
      }).asInstanceOf[Connection]
      val result=f.index.reads(interleaved).members(request,Vector.empty[MemberRef])(_ :+ _)
      assert(revocation)
      assertEquals(result.map(p => p.source -> p.matches.map(_.clause)),ids.toVector.map(_ -> Vector(0,1,2)))
      assertEquals(f.index.reads(c).members(request,0)((n,_) => n+1),0)
    }
  }

  test("completed ranking computes cosine on stored float32 components without float32 norm overflow or underflow") {
    val f=new PgFixture(Some(profile),2,0)
    val vectors=Map("overflow" -> List(1e38,0d,0d),"underflow" -> List(1e-38,0d,0d),"orthogonal" -> List(0d,1d,0d))
    val request=RankRequest(scope,RetrievalMode.Semantic,None,Vector.empty,HybridReach.Embedded,WordCandidates.AllMatches,
      SemanticWindow.Chunks,RankRequest.SemanticScan.Completed,SourceOrder.Utf8,1,RankPage.WholeWindow,ReadDeadline.StoreDefault)
    f.store.unit { u =>
      u.putAll(vectors.keysIterator.map(id => source(id,"alpha",Set("reader"))).toVector)
      Iterator.continually(u.claim(60,Instant.now())).takeWhile(_.nonEmpty).flatten.foreach { claim =>
        u.accept(claim,0,List(vectors(claim.sourceId)))
        u.publish(claim)
      }
      val ranked=u.rank(request,Some(vectors("overflow")))
      assertEquals(ranked.refs.map(r => (r.source,r.distance,r.score)),List(("overflow",Some(0d),1d),("underflow",Some(0d),1d)))
      assertEquals(ranked.legRows,Some(2L))
    }
  }
}
