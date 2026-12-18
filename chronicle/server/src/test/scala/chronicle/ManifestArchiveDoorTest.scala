package chronicle

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import chronicle.api.*
import chronicle.storage.memory.ManifestArchiveJoined
import io.circe.Json
import java.nio.charset.StandardCharsets.UTF_8
import java.util.{Base64,UUID}
import ponygirls.retrieval.{MembersRequest,ValueCorpus}
import scala.collection.mutable.ListBuffer
import ManifestArchiveInterfaces.*

final class ManifestArchiveDoorTest extends munit.FunSuite {
  private val reader="a"
  private val east=List(1d,0d,0d)
  private val north=List(0d,1d,0d)
  private val west=List(-1d,0d,0d)
  private def uuid(n: Int): UUID = new UUID(0,n)
  private def query(text: String,limit: Int=10,relevance: Boolean=true): ArchiveQuery =
    ArchiveQuery(text,ArchiveSort.Title,SortDirection.Asc,None,limit,relevance)
  private def refusal(code: String)(read: => Any): Unit = assertEquals(intercept[DomainError](read).code,code)
  private def ids(page: ArchiveResult): List[UUID] = page.rows.map(_.head.id)
  private def read[A](plan: ManifestArchiveDoor.Prepared[A])(provider: (String,String) => IO[List[Double]]): A =
    TestApplication.embed(plan,provider).flatMap(v => IO.blocking(plan.execute(reader,v))).unsafeRunSync()
  private def door(joined: Joined): ManifestArchiveDoor =
    new ManifestArchiveDoor(joined,(_,_,_) => fail("Archive search consulted producer lookup"))
  private def budget(consumeBytes: Long => Unit): ReadBudget = ReadBudget.admitted(new ReadAdmission {
    def consume(bytes: Long): Unit = consumeBytes(bytes)
  })
  private val emptyList=ManifestArchiveListDummy.Data(Vector.empty,Vector.empty,Map.empty,Map.empty,
    StoredVector.Piece -> 3,Set.empty,Set.empty,Map.empty)

  test("numeric and ranked cursors, syntax and limits are validated before the provider or snapshot") {
    import ManifestArchiveListDummy.Event.*
    val store=new ManifestArchiveListDummy(emptyList)
    val index=door(store)
    val numeric=query("mode:semantic copper",1,false).copy(sort=ArchiveSort.MessageCount)
    val token=ArchivePaging.cursor(numeric,reader,Some("12"),uuid(1),3)
    val json=Wire.parse(new String(Base64.getUrlDecoder.decode(token),UTF_8))
    val huge=json.mapObject(_.add("last",Json.fromString("1e1000000")))
    val invalid=numeric.copy(cursor=Some(Base64.getUrlEncoder.withoutPadding().encodeToString(huge.noSpaces.getBytes(UTF_8))))
    val q=query("copper")
    val clause=ArchivePaging.relevanceCursor(q,reader,index.searchRanking,"0.01639344262295082",None,uuid(1))
    val badScore=ArchivePaging.relevanceCursor(q,reader,index.searchRanking,"0.01639344262295081967",None,uuid(1))
    val requested=ListBuffer.empty[String]
    def embed(who: String,text: String): IO[List[Double]] = IO { assertEquals(who,reader); requested+=text; east }
    for (bad <- List(invalid,numeric.copy(cursor=Some(ArchivePaging.cursor(numeric,"b",Some("12"),uuid(1),3))),q.copy(expression="copper AND"))) {
      refusal("invalid")(read(index.planBrowse(reader,bad))(embed))
      refusal("invalid")(read(index.planSearch(reader,bad,ReadBudget.unrestricted))(embed))
    }
    refusal("invalid")(read(index.planBrowse(reader,q.copy(cursor=Some(clause))))(embed))
    refusal("invalid")(read(index.planSearch(reader,q.copy(cursor=Some(badScore)),ReadBudget.unrestricted))(embed))
    refusal("invalid")(read(index.planBrowse(reader,q.copy(limit=101)))(embed))
    refusal("invalid")(read(index.planSearch(reader,q.copy(limit=11),ReadBudget.unrestricted))(embed))
    assertEquals((requested.toList,store.events),(Nil,Nil))

    // Column cursors have no ranking identity: the same position is accepted by both surfaces.
    val valid=numeric.copy(cursor=Some(token))
    assertEquals(read(index.planBrowse(reader,valid))(embed).total,0L)
    assertEquals(read(index.planSearch(reader,valid,ReadBudget.unrestricted))(embed).page.total,0L)
    assertEquals(requested.toList,List("copper","copper"))
    assertEquals(store.events.collect { case Enter(_,page,_) => (page.surface,page.cursor.map(_.id)) },
      List((Surface.Table,Some(uuid(1))),(Surface.Cards,Some(uuid(1)))))
  }

  test("the prepared entry embeds each distinct text for its route, before joining") {
    val q=query("copper AND zinc")
    val table=new ManifestArchiveListDummy(emptyList)
    read(door(table).planBrowse(reader,q)) { (who,text) => IO(table.embed(who,text)(east).values) }
    import ManifestArchiveListDummy.Event as ListEvent
    assertEquals(table.events.take(2),List(ListEvent.Embedding(reader,"copper"),ListEvent.Embedding(reader,"zinc")))
    assertEquals(table.events.count { case _: ListEvent.Enter => true; case _ => false },1)
    assertEquals(table.events.count { case _: ListEvent.Finish => true; case _ => false },1)

    import ManifestArchiveClausesDummy.{Setup,Event}
    for ((expression,text) <- List(q.expression->"copper zinc",
      "(copper \"zinc tin\" NOT lead) OR (copper zinc tin NOT brass)"->"copper zinc tin")) {
      val store=new ManifestArchiveClausesDummy(Setup(Vector.empty,Vector.empty))
      val answer=read(door(store).planSearch(reader,q.copy(expression=expression),ReadBudget.unrestricted)) { (who,operand) =>
        IO { assertEquals(who,reader); store.embed(operand); List(1d,0d) }
      }
      assertEquals(answer.page.total,0L)
      assertEquals(store.events.collect { case e: Event.Embed => e },List(Event.Embed(text)))
      assertEquals(store.events.head,Event.Embed(text))
      assertEquals(store.events.count { case _: Event.Enter => true; case _ => false },1)
      assertEquals(store.events.count { case _: Event.Finish => true; case _ => false },1)
    }
  }

  test("fields, Lexical and contradicted clauses never embed; a failed embedding never selects") {
    import ManifestArchiveListDummy.Event.*
    val store=new ManifestArchiveListDummy(emptyList)
    val index=door(store)
    def unused(who: String,text: String): IO[List[Double]] = fail(s"unexpected provider call for $who: $text")
    val field=query("project:absent")
    assertEquals(read(index.planBrowse(reader,field))(unused).total,0L)
    assertEquals(read(index.planSearch(reader,field,ReadBudget.unrestricted))(unused).evidence,Nil)
    assertEquals(store.events.count(_==Browse),2)
    val lexical=query("mode:lexical copper")
    assertEquals(read(index.planBrowse(reader,lexical))(unused).total,0L)
    assertEquals(read(index.planSearch(reader,lexical,ReadBudget.unrestricted))(unused).page.total,0L)
    val contradicted=new ManifestArchiveClausesDummy(ManifestArchiveClausesDummy.Setup(Vector.empty,Vector.empty))
    assertEquals(read(door(contradicted).planSearch(reader,query("copper AND NOT copper"),ReadBudget.unrestricted))(unused).page.total,0L)
    assert(!store.events.exists { case _: Standing | _: Cut => true; case _ => false })

    val broken=new ManifestArchiveListDummy(emptyList)
    val fallback=query("(copper AND zinc) OR project:absent")
    refusal("unavailable") {
      read(door(broken).planSearch(reader,fallback,ReadBudget.unrestricted)) { (who,text) =>
        IO(broken.embed(who,text) { if(text=="zinc") throw new IllegalStateException("provider refused"); east }.values)
      }
    }
    assertEquals(broken.events,List(Embedding(reader,"copper"),Embedding(reader,"zinc")))
  }

  test("supplied vectors run one list selection; an empty restriction and a later refusal are not retried") {
    import ManifestArchiveListDummy.Event.*
    val q=query("(copper AND zinc) AND project:absent",relevance=false)
    val parsed=ArchiveExpression.parse(q.expression)
    val store=new ManifestArchiveListDummy(emptyList,failCut=Some(2))
    val index: ArchiveIndex=door(store)
    val vectors=List(ArchiveVector("copper",east),ArchiveVector("zinc",north))
    refusal("unavailable")(index.sourceSearch(reader,q,parsed,vectors,ReadBudget.unrestricted))
    assertEquals(store.events.collect { case Cut(_,restriction,vector) => (restriction,vector) },
      List((Some(Vector.empty[String]),east),(Some(Vector.empty[String]),north)))
    assertEquals(store.events.count { case _: Enter => true; case _ => false },1)
    assertEquals(store.events.count { case _: Qualify => true; case _ => false },1)
    assertEquals(store.events.collect { case Fold(r) => r.corpus },List(ValueCorpus.Publications,ValueCorpus.Heads))
    assert(!store.events.exists { case _: Finish | _: Payload | FinishClauses | _: Embedding => true; case _ => false })
    assertEquals(store.events.last,Exit)

    val healthy=new ManifestArchiveListDummy(emptyList)
    val shared=door(healthy)
    refusal("unauthorized")(shared.planSearch(reader,q,ReadBudget.unrestricted).execute("b",vectors))
    assertEquals(healthy.events,Nil)
    val direct: ArchiveIndex=shared
    assertEquals(direct.browse(reader,q,parsed,vectors).total,0L)
    assertEquals(direct.sourceSearch(reader,q,parsed,vectors,ReadBudget.unrestricted).page.total,0L)
    assertEquals(healthy.events.count { case _: Finish => true; case _ => false },2)
    assert(!healthy.events.exists { case _: Embedding | _: Payload => true; case _ => false })
  }

  private final class Memory {
    val store=new MemoryStore(Fixtures.config())
    val trace=ListBuffer.empty[String]
    val fetched=ListBuffer.empty[UUID]
    val joined=new ManifestArchiveJoined(store.storage.searchUnits,new StoreClock(store.now),() => 0L,(pieces,request,restriction,vector) => {
      assertEquals(restriction,None); trace+="cut"; pieces.rank(request,Some(vector))
    }) {
      override protected def read[A](who: String,page: Page,bound: ReadBudget)(work: ReadUnit => A): A = {
        trace+=s"join:${page.surface}"
        super.read(who,page,bound) { unit => try work(unit) finally trace+="exit" }
      }
      override protected def membersRequested(request: MembersRequest): Unit = { trace+="fold"; () }
      override protected def fetchedPiece(id: UUID): Unit = { trace+="fetch"; fetched+=id; () }
    }
    val index=door(joined)
    def request(title: String,project: String,texts: String*): IngestRequest = {
      val r=PublicationFixtures.request(texts.toList.zipWithIndex.map((text,i) => PublicationFixtures.message(s"m$i",i,text)))
      r.copy(metadata=r.metadata.copy(title=title,project=Some(project),tags=Nil))
    }
    def plant(r: IngestRequest,vectors: List[List[Double]]): (UUID,ContentView,List[Chunk]) = {
      val ack=store.archive.ingest(reader,r)
      val claim=store.archive.claim(Set(store.config.profile),ClaimScope.Owner(reader),300).get
      assertEquals(claim.jobId,ack.jobId)
      val chunks=r.messages.zipWithIndex.map { (m,i) =>
        val piece=UUID.nameUUIDFromBytes(s"${ack.sessionId}/$i".getBytes(UTF_8))
        Chunk(piece,ack.sessionId,m.text,s"finding $i",Nil,List(Span(m.id,0,m.text.getBytes(UTF_8).length)),0d)
      }
      assert(store.archive.publish(claim,chunks.zip(vectors).map((chunk,vector) => IndexedChunk(chunk,vector))))
      (ack.sessionId,store.archive.session(reader,ack.sessionId).view,chunks)
    }
    def embed(who: String,text: String): IO[List[Double]] = IO { assertEquals(who,reader); trace+=s"embed:$text"; east }
  }

  test("a surviving field alternative uses the same joined list selection and delivers its retained publication evidence") {
    val m=new Memory
    val raw=m.request("body","engineering","é copper","shape","not retained")
    val (id,view,chunks)=m.plant(raw,List(east,north,west))
    val replacement=PublicationFixtures.request(List(PublicationFixtures.message("new",0,"replacement body")),Some(raw.source),1)
    m.store.archive.ingest(reader,replacement.copy(metadata=raw.metadata.copy(title="new head")))
    val catalog=m.store.archive.ingest(reader,m.request("catalogue","catalogue","unpublished")).sessionId
    val q=query("(copper AND zinc) OR project:catalogue")
    val answer=read(m.index.planSearch(reader,q,budget(_ => { assert(m.trace.contains("exit")); m.trace+="admit"; () })))(m.embed)
    assertEquals((ids(answer.page),answer.page.total),(List(id,catalog),2L))
    assertEquals(answer.page.rows.head.head.revision,2)
    // Copper's piece wins both vector cuts, including the semantic-only zinc match. Neither cut refills.
    assertEquals(answer.evidence,List(ArchiveSearchEvidence(id,List(
      ArchiveSourceMatch(view,Span("m0",3,9),ArchiveMatchKind.Literal,"copper",None))),ArchiveSearchEvidence(catalog,Nil)))
    assertEquals(m.fetched.toList,List(chunks.head.id))
    assertEquals(m.trace.take(3).toList,List("embed:copper","embed:zinc","join:Cards"))
    assertEquals(m.trace.count(_=="join:Cards"),1)
    assertEquals(m.trace.count(_=="cut"),2)
    assert(m.trace.lastIndexOf("fetch") < m.trace.indexOf("exit"))
    assert(m.trace.indexOf("exit") < m.trace.indexOf("admit"))
  }

  test("fallback pages do not load lookahead bodies; overlap does not refill; the final page is admitted whole") {
    val m=new Memory
    val (id,view,chunks)=m.plant(m.request("b","engineering","é copper","shape","not retained"),List(east,north,west))
    val before=m.store.archive.ingest(reader,m.request("a","catalogue","unpublished")).sessionId
    val after=m.store.archive.ingest(reader,m.request("c","catalogue","unpublished")).sessionId
    val q=query("copper OR project:catalogue",1,false)
    val first=read(m.index.planSearch(reader,q,ReadBudget.unrestricted))(m.embed)
    assertEquals((ids(first.page),first.page.total,first.evidence),(List(before),3L,List(ArchiveSearchEvidence(before,Nil))))
    assertEquals(m.fetched.toList,Nil)
    val seek=q.copy(limit=3,cursor=Some(first.page.nextCursor.get))
    val expected=List(ArchiveSearchEvidence(id,List(
      ArchiveSourceMatch(view,Span("m0",3,9),ArchiveMatchKind.Literal,"copper",None),
      ArchiveSourceMatch(view,Span("m1",0,5),ArchiveMatchKind.Semantic,"copper",Some("finding 1")))),ArchiveSearchEvidence(after,Nil))
    def cards(b: ReadBudget): Unit = {
      val result=read(m.index.planSearch(reader,seek,b))(m.embed)
      assertEquals((ids(result.page),result.page.total,result.page.nextCursor),(List(id,after),3L,None))
      assertEquals(result.evidence,expected)
    }
    var measured=0L
    cards(budget(n => measured+=n))
    assert(measured>0)
    def allowance(bytes: Long): ReadBudget = ReadBudget.admitted(ReadAdmission.limited(bytes).unsafeRunSync())
    cards(allowance(measured))
    refusal("read-budget")(cards(allowance(measured-1)))
    assertEquals(m.fetched.toList,List.fill(3)(List(chunks(0).id,chunks(1).id)).flatten)
    val table=read(m.index.planBrowse(reader,seek))(m.embed)
    assertEquals((ids(table),table.total),(List(id,after),3L))
    assertEquals(m.fetched.size,6)
  }

  test("the adapter's fresh indexing epoch vetoes even a field-only empty cards page after admission") {
    val m=new Memory
    val empty=query("project:absent")
    val caller=budget { _ => m.trace+="admit"; m.store.chooseIndexing(reader,false) }
    refusal("unavailable")(read(m.index.planSearch(reader,empty,caller))(m.embed))
    assertEquals(m.trace.toList,List("join:Cards","exit","admit"))
    assertEquals(m.fetched.toList,Nil)
  }

  test("fallback cards stop a cumulative source refusal before fetching every body or admitting the caller") {
    val m=new Memory
    val body="\u0001"*2000
    val planted=(0 until 10).toList.map { i =>
      m.plant(m.request(f"$i%02d-${"x"*6000}","engineering",body+"a",body+"b"),List(east,east))
    }
    val q=query("mode:semantic copper",1,false)
    val small=read(m.index.planSearch(reader,q,ReadBudget.unrestricted))(m.embed)
    assertEquals((ids(small.page),small.page.total),(List(planted.head._1),10L))
    assertEquals(m.fetched.toList,planted.head._3.map(_.id))
    m.fetched.clear()
    refusal("read-budget") {
      read(m.index.planSearch(reader,q.copy(limit=10),budget(_ => fail("partially admitted failed page"))))(m.embed)
    }
    val ordered=planted.flatMap(_._3.map(_.id))
    assert(m.fetched.nonEmpty && m.fetched.size<ordered.size)
    assertEquals(m.fetched.toList,ordered.take(m.fetched.size))
  }

  test("fallback cards enforce the encoded result bound independently of the source allowance") {
    val m=new Memory
    val body="x"*7000
    val planted=List("a","b","c","d").map { title =>
      val r=m.request(s"$title$body","catalogue","unpublished")
      m.store.archive.ingest(reader,r.copy(metadata=r.metadata.copy(workdir=Some(body),gitRemote=Some(body),
        gitBranch=Some(body),gitCommit=Some(body)))).sessionId
    }
    val source=ReadBudget.admitted(ReadAdmission.limited(ArchiveSearchPolicy.maximumSourceBytes).unsafeRunSync())
    val q=query("project:catalogue",3,false)
    val answer=read(m.index.planSearch(reader,q,source))(m.embed)
    assertEquals((ids(answer.page),answer.page.total),(planted.take(3),4L))
    // The fourth row was already charged as lookahead. Returning it instead crosses the envelope.
    refusal("read-budget")(read(m.index.planSearch(reader,q.copy(limit=4),ReadBudget.unrestricted))(m.embed))
    assertEquals(m.fetched.toList,Nil)
  }

  test("producer lookup preserves the caller, budget, ambiguity, hidden result and refusal without entering Archive search") {
    val store=new ManifestArchiveListDummy(emptyList)
    val seen=ListBuffer.empty[(String,String,ReadBudget)]
    val one=ProducerSession(uuid(11),reader,None)
    val two=ProducerSession(uuid(12),reader,Some("subagent"))
    val requested=budget(_ => fail("the door charged producer lookup"))
    val refused=DomainError("invalid","lookup refused by the delegate")
    val index: ArchiveIndex=new ManifestArchiveDoor(store,(who,name,b) => {
      seen+=((who,name,b))
      name match {
        case "shared" => List(one)
        case "hidden" => Nil
        case "ambiguous" => List(one,two)
        case "overflow" => throw refused
      }
    })
    assertEquals(index.producerSessions(reader,"shared",requested),List(one))
    assertEquals(index.producerSessions(reader,"hidden",requested),Nil)
    assertEquals(index.producerSessions(reader,"ambiguous",requested),List(one,two))
    assert(intercept[DomainError](index.producerSessions(reader,"overflow",requested)) eq refused)
    assertEquals(seen.toList,List("shared","hidden","ambiguous","overflow").map(name => (reader,name,requested)))
    assertEquals(store.events,Nil)
  }
}
