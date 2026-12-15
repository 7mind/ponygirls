package chronicle

import cats.effect.unsafe.implicits.global
import chronicle.api.*
import io.circe.Json
import java.nio.charset.StandardCharsets.UTF_8
import java.util.UUID
import scala.collection.mutable.ListBuffer

/** What the [[SearchIndex]] port fixes, on both stores (slice F8 of the storage ports): the corpus and its authorization,
  * the filters, the count scope and the candidate window, the order of hits and of facet values, the tag catalog with its
  * matching rule, order and cursor, the charges, one state, and the fence of the owners' indexing choices. Since owner
  * decision Q282 also what a filter makes of a stored start that the time rule does not place (no start; no read fails
  * for one) and of such a bound (`invalid`): the stores get such a start from ContractStore.ingestLegacy.
  *
  * No case asserts what a backend defines (owner decision Q254): which pieces a non-empty text matches and how hits are
  * scored. A non-empty text is asked only for what holds of every lexical language (its hits are hits of the empty
  * text, counted and ordered as the port says). PostgreSQL's language and ranking are held by its own suites
  * (McpSearchGuidanceTest, IndexedSearchTest, VersionedSearchTest, SemanticLegBudgetTest), the in-memory index's by
  * MemorySearchRulesTest.
  *
  * The cases named "tag catalog" came whole from TagSearchTest, which keeps the cases of PostgreSQL's statements. */
abstract class SearchIndexContract(adapter: StoreAdapter) extends munit.FunSuite {
  override val munitTimeout=adapter.caseBound(super.munitTimeout)
  private val manifest=adapter match { case leg: ManifestSearchAdapter => Some(leg); case _ => None }
  private final class Store(val underlying: ContractStore) {
    export underlying.{search as _, share as _, revokeSharing as _, disable as _, enable as _, *}
    lazy val search: SearchIndex = adapter.searchIndex(underlying)
    def share(owner: String,reader: String): Unit = manifest match {
      case Some(_) => ManifestSearchAdapter.share(underlying,owner,reader)
      case None => underlying.share(owner,reader)
    }
    def revokeSharing(owner: String,reader: String): Unit = manifest match {
      case Some(_) => ManifestSearchAdapter.revoke(underlying,owner,reader)
      case None => underlying.revokeSharing(owner,reader)
    }
    private def setEnabled(user: String,value: Boolean): Unit = manifest match {
      case Some(_) => ManifestSearchAdapter.enable(underlying,user,value)
      case None => if(value) underlying.enable(user) else underlying.disable(user)
    }
    def disable(user: String): Unit = setEnabled(user,false)
    def enable(user: String): Unit = setEnabled(user,true)
  }
  private def withStore(f: Store => Unit): Unit = adapter.store(Fixtures.config())(s => f(new Store(s)))
  /** A case that needs these parts of its store: a case of the stores that have them (StorePart). */
  private def on(needed: StorePart*)(name: String)(body: => Any)(using munit.Location): Unit = if(adapter.has(needed*)) test(name)(body)
  /** What every case here needs of its store: sessions, their jobs, publications and the search index. */
  private val searched=List(StorePart.Content,StorePart.Jobs,StorePart.Publications,StorePart.Search)
  private val none=SearchFilter(None,None,None,None,Nil)
  private val east=List(1.0,0.0,0.0)
  private def lexical(text: String,filter: SearchFilter=none,limit: Int=100,offset: Int=0): SearchQuery = SearchQuery(text,SearchMode.Lexical,filter,limit,offset)
  private def tagQuery(text: String,after: Option[String],limit: Int): TagSearchQuery = TagSearchQuery(text,none,after,limit,SessionScope.none)
  private def binary(values: List[String]): List[String] = values.sortWith((a,b) => java.util.Arrays.compareUnsigned(a.getBytes(UTF_8),b.getBytes(UTF_8))<0)
  private def tagged(tags: List[String]): IngestRequest = { val original=Fixtures.snapshot(); original.copy(metadata=original.metadata.copy(tags=tags)) }
  private def claim(s: Store,owner: String): Claim = s.archive.claim(Set(s.config.profile),ClaimScope.Owner(owner),300).get
  private def stored(s: Store,owner: String,request: IngestRequest,tags: List[List[String]]): IngestReceipt = {
    val pieces=tags.map(ManifestSearchAdapter.Piece("synthetic tag source",_,ProblemPublicationFixtures.vector))
    synthetic(s,owner,request,pieces)
  }
  private def storedPieces(s: Store,owner: String,count: Int,vector: Int => List[Double]): UUID =
    synthetic(s,owner,Fixtures.snapshot(),List.tabulate(count)(i => ManifestSearchAdapter.Piece("synthetic piece",Nil,vector(i)))).sessionId
  private def synthetic(s: Store,owner: String,request: IngestRequest,pieces: List[ManifestSearchAdapter.Piece]): IngestReceipt = manifest match {
    case Some(leg) => leg.publish(s.underlying,owner,request,pieces)
    case None =>
      val receipt=s.archive.ingest(owner,request)
      s.storePublication(claim(s,owner),pieces.map(p => IndexedChunk(Chunk(UUID.randomUUID(),receipt.sessionId,p.text,"synthetic",p.tags,Nil,0.0),p.vector)))
      receipt
  }
  /** A session of one message a piece, each published with its vector; the pieces as they were published. */
  private def published(s: Store,owner: String,texts: List[String],vectors: List[List[Double]],change: Metadata => Metadata=identity,generated: List[String]=Nil,source: SourceIdentity => SourceIdentity=identity): (UUID,List[Chunk]) = {
    val base=Fixtures.snapshot()
    val messages=texts.zipWithIndex.map((text,index) => Message(s"m$index",None,"user",text,None,index))
    val raw=messages.map(value => Wire.encode(Message.codecJson,value).noSpaces).mkString("","\n","\n")
    val request=base.copy(source=source(base.source),metadata=change(base.metadata),messages=messages,files=List(RawFile("source.jsonl",Wire.hash(raw),raw)),digest=Wire.hash(raw))
    val receipt=s.archive.ingest(owner,request); val taken=claim(s,owner)
    assertEquals(taken.sessionId,receipt.sessionId)
    val chunks=messages.map(message => Fragments.split(List(message)).head.copy(sessionId=receipt.sessionId,summary="synthetic summary",tags=generated))
    assert(s.archive.publish(taken,chunks.zip(vectors).map(IndexedChunk.apply)))
    (receipt.sessionId,chunks)
  }
  private def ids(result: SearchResult): List[UUID] = result.hits.map(_.session.id)
  /** Every page of a query, in order, with the totals the pages reported. */
  private def pages(s: Store,reader: String,q: SearchQuery,vector: Option[List[Double]]): (List[SearchHit],Set[Int]) = {
    val hits=ListBuffer.empty[SearchHit]; val totals=ListBuffer.empty[Int]; var offset=0; var more=true
    while(more) { val page=s.search.search(reader,q.copy(offset=offset),vector); hits++=page.hits; totals+=page.total; offset+=q.limit; more=page.hits.nonEmpty }
    (hits.toList,totals.toSet)
  }
  private def viewBytes(session: SessionInfo): Long = JsonUtf8Size(Json.obj("revision"->Json.fromInt(session.revision),"published"->session.view.generationId.fold(Json.Null)(id => Json.fromString(id.toString)),"indexed"->session.indexedRevision.fold(Json.Null)(Json.fromInt)))
  private def recording(charges: ListBuffer[Long]): ReadBudget = ReadBudget.admitted(new ReadAdmission { def consume(bytes: Long): Unit = { charges+=bytes; () } })
  private def limited(bytes: Long): ReadBudget = ReadBudget.admitted(ReadAdmission.limited(bytes).unsafeRunSync())
  /** Texts that `java.time.Instant.parse` reads and the time rule does not place (SearchPolicy): the year 0000, a year
    * with a sign, an offset of 16 hours or more in both directions, a second 60 with a fraction, and the last instant
    * the JVM has, whose microseconds no Long holds. Releases before the start's domain stored such starts
    * (ContractStore.ingestLegacy); none is a bound of a filter. */
  private val unplaced: List[(String,String)]=List(
    "the year 0000" -> "0000-01-01T00:00:00Z","a year with a plus sign" -> "+10000-01-01T00:00:00Z","a year with a minus sign" -> "-0001-01-01T00:00:00Z",
    "an offset of 17 hours" -> "2026-01-01T00:00:00+17:00","an offset of 16 hours behind" -> "2026-01-01T00:00:00-16:00",
    "a second 60 with a fraction" -> "2026-02-03T23:59:60.5Z","the last instant of the JVM" -> "+1000000000-12-31T23:59:59.999999999Z")
  /** A read's refusal or failure, in words: a store's own failure by its class and state, not by its text. */
  private def failed(error: Throwable): String = error match {
    case refused: DomainError => s"is refused `${refused.code}` (${refused.detail})"
    case storage: StorageFailure => s"fails with a storage failure of class ${storage.failureClass}, state ${storage.state.getOrElse("none")}"
    case other => s"fails with $other"
  }
  /** Every read of the port under a filter, by its name: search in each mode for the empty text (hits and count),
    * the facets and the first page of the tag catalog. */
  private def reads(s: Store,reader: String,filter: SearchFilter): List[(String,() => Any)] =
    SearchMode.all.map(mode => s"search $mode" -> (() => { val result=s.search.search(reader,SearchQuery("",mode,filter,100,0),Option.when(mode!=SearchMode.Lexical)(east)); (ids(result).toSet,result.total) }))++
      List[(String,() => Any)]("facets" -> (() => s.search.facets(reader,filter)),"tags" -> (() => s.search.tags(reader,TagSearchQuery("",filter,None,100,SessionScope.none))))
  private def shown(filter: SearchFilter): String =
    List(filter.project.map("project "+_),filter.after.map("after "+_),filter.before.map("before "+_),Option.when(filter.tags.nonEmpty)(filter.tags.mkString("tags ",",",""))).flatten match { case Nil => "no filter"; case parts => parts.mkString(", ") }

  on(searched*)("the corpus is what is published of the sessions a reader may read: an unpublished head, a newer head's metadata, a replaced generation and another owner's session contribute no hit, count, facet or tag") { withStore { s =>
    val (first,firstPieces)=published(s,"a",List("alpha one","alpha two"),List(east,east),_.copy(project=Some("kept"),tags=List("source-kept")),List("generated-kept"))
    s.archive.ingest("a",Fixtures.snapshot().copy(metadata=Fixtures.snapshot().metadata.copy(project=Some("unpublished"),tags=List("source-unpublished"))))
    published(s,"b",List("alpha private"),List(east),_.copy(project=Some("private"),tags=List("source-private")),List("generated-private"))
    val all=s.search.search("a",lexical(""),None)
    assertEquals(ids(all),List(first)); assertEquals(all.total,1); assertEquals(all.countScope,SearchCountScope.ExactMatches); assertEquals(all.rankingLimit,None)
    val hit=all.hits.head; val view=s.archive.session("a",first).view
    assertEquals(hit.session.view,view); assert(view.generationId.nonEmpty); assertEquals(hit.session.indexedRevision,Some(1))
    assertEquals(hit.chunks.size,1); assertEquals(hit.chunks.head.score,hit.score)
    assert(s.chunks("a",first,view).chunks.map(_.id).contains(hit.chunks.head.id)); assert(firstPieces.map(_.id).contains(hit.chunks.head.id))
    assertEquals(s.search.facets("a",none),FacetsResult(List(Facet("kept",1)),List(Facet("main",1)),List(Facet("generated-kept",1),Facet("source-kept",1))))
    assertEquals(s.search.tags("a",tagQuery("",None,100)),List(Facet("generated-kept",1),Facet("source-kept",1)))
    // A newer head: the publication, with the metadata of its own revision, stays what is searched.
    val source=s.headSnapshot("a",first).source
    s.archive.ingest("a",Fixtures.snapshot().copy(source=source,expectedRevision=1,metadata=Fixtures.snapshot().metadata.copy(project=Some("pending"),tags=List("source-pending"))))
    assertEquals(s.search.search("a",lexical("",none.copy(project=Some("kept"))),None).hits.map(_.session.view),List(view))
    assertEquals(s.search.search("a",lexical("",none.copy(project=Some("pending"))),None).total,0)
    assertEquals(s.search.facets("a",none).projects,List(Facet("kept",1)))
    // The head published: its generation replaces the first one, pieces, metadata and tags.
    val next=Iterator.continually(claim(s,"a")).find(_.sessionId==first).get; assertEquals(next.revision,2)
    val replacement=Fragments.split(next.messages.decoded).head.copy(sessionId=first,summary="synthetic summary",tags=List("generated-next"))
    assert(s.archive.publish(next,List(IndexedChunk(replacement,east))))
    val republished=s.search.search("a",lexical(""),None)
    assertEquals(republished.hits.map(_.chunks.head.id),List(replacement.id)); assertEquals(republished.total,1)
    assertEquals(republished.hits.head.session.view,s.archive.session("a",first).view); assertNotEquals(republished.hits.head.session.view,view)
    assertEquals(s.search.facets("a",none),FacetsResult(List(Facet("pending",1)),List(Facet("main",1)),List(Facet("generated-next",1),Facet("source-pending",1))))
    assertEquals(s.search.tags("a",tagQuery("kept",None,100)),Nil)
  }}

  on(searched++List(StorePart.Accounts)*)("authorization precedes counting and every candidate limit: sharing, its end, a disabled owner and a purge decide the corpus of the next read in every mode") { withStore { s =>
    val (own,_)=published(s,"a",List("needle own"),List(List(0.0,1.0,0.0)))
    val (shared,_)=published(s,"b",List("needle shared"),List(east))
    published(s,"c",List("needle private"),List(east))
    def found(reader: String): Map[SearchMode,(Set[UUID],Int)] = SearchMode.all.map { mode =>
      val result=s.search.search(reader,SearchQuery("",mode,none,100,0),Option.when(mode!=SearchMode.Lexical)(east))
      mode -> (ids(result).toSet,result.total)
    }.toMap
    def all(expected: Set[UUID]): Map[SearchMode,(Set[UUID],Int)] = SearchMode.all.map(_ -> (expected,expected.size)).toMap
    assertEquals(found("a"),all(Set(own)))
    s.share("b","a"); s.share("c","b")
    assertEquals(found("a"),all(Set(own,shared)),"sharing is direct: what c shares with b is not a's")
    assertEquals(s.search.facets("a",none).projects,List(Facet("project",2)))
    s.revokeSharing("b","a")
    assertEquals(found("a"),all(Set(own)))
    s.share("b","a"); s.disable("b")
    assertEquals(found("a"),all(Set(own)),"a disabled owner's sessions are no one's corpus")
    s.enable("b")
    assertEquals(found("a"),all(Set(own,shared)))
    s.purge(shared)
    assertEquals(found("a"),all(Set(own)))
    assertEquals(s.search.facets("a",none).projects,List(Facet("project",1)))
  }}

  on(searched*)("authorization precedes a semantic leg's candidate bound: more pieces than the bound, of an owner the reader may not read and all nearer to the vector, take no place in the reader's window") { withStore { s =>
    // The reader's one piece is far from the vector (a cosine distance of 0.29); each of the other owner's is within 0.006 of it.
    val (own,_)=published(s,"a",List("needle own"),List(List(1.0,1.0,0.0)))
    val foreign=storedPieces(s,"b",SearchPolicy.candidatesPerLeg+1,index => List(1.0,(index+1)*0.0001,0.0))
    for(mode <- List(SearchMode.Semantic,SearchMode.Hybrid); text <- List("","needle")) {
      // Safe under an approximate vector index: the reader's corpus is one piece, fewer than the bound, and of such a
      // corpus the port has every session found and counted, or the read failed. A non-empty text adds a leg of pieces
      // that match it, whatever a backend's language makes of it, and those are pieces of the same one session.
      val result=s.search.search("a",SearchQuery(text,mode,none,100,0),Some(east))
      assertEquals((ids(result),result.total),(List(own),1),s"$mode '$text'")
    }
    // The other owner's pieces are searchable and more than a window holds. Safe: whichever of them a window of the
    // bound's size holds, they are pieces of one session, and a window that came short would fail the read.
    val theirs=s.search.search("b",SearchQuery("",SearchMode.Semantic,none,100,0),Some(east))
    assertEquals((ids(theirs),theirs.total,theirs.rankingLimit),(List(foreign),1,Some(SearchPolicy.candidatesPerLeg)))
  }}

  on(searched*)("a lexical search has no candidate bound: two sessions, each of more matching pieces than a leg's bound, are both hits, and the count is 2") { withStore { s =>
    // The empty text matches every piece on every backend, so each session matches with 1,001 pieces: a leg cut at
    // 1,000 pieces, in an order that keeps a session's pieces together, holds pieces of one session only, whichever
    // session's id is the lesser. Exact: a lexical search consults no vector index.
    val sessions=List.fill(2)(storedPieces(s,"a",SearchPolicy.candidatesPerLeg+1,index => List(1.0,(index+1)*0.0001,0.0)))
    val result=s.search.search("a",lexical(""),None)
    assertEquals((ids(result).toSet,result.total,result.countScope,result.rankingLimit),(sessions.toSet,2,SearchCountScope.ExactMatches,None))
    assertEquals(pages(s,"a",lexical("",limit=1),None),(result.hits,Set(2)))
  }}

  on(searched++List(StorePart.Accounts)*)("a reader that is no enabled user has an empty corpus, and no semantic leg") { withStore { s =>
    published(s,"a",List("needle"),List(east)); s.share("a","b"); s.disable("b")
    val empty=s.search.search("b",lexical(""),None)
    assertEquals((empty.hits,empty.total),(Nil,0))
    assertEquals(s.search.facets("b",none),FacetsResult(Nil,Nil,Nil)); assertEquals(s.search.tags("b",tagQuery("",None,100)),Nil)
    List(SearchMode.Semantic,SearchMode.Hybrid).foreach(mode => assertEquals(intercept[DomainError](s.search.search("b",SearchQuery("",mode,none,10,0),Some(east))).code,"unauthorized"))
  }}

  on(searched*)("filters narrow the corpus before counting: project and branch exactly, the start time within inclusive bounds, every tag among the metadata's or the generation's") { withStore { s =>
    val (chosen,_)=published(s,"a",List("one"),List(east),_.copy(project=Some("Chosen"),gitBranch=Some("branch"),startedAt=Some("2026-02-03T00:00:00Z"),tags=List("shared","source")),List("shared","generated"))
    val (other,_)=published(s,"a",List("two"),List(east),_.copy(project=Some("other"),gitBranch=Some("branch"),startedAt=Some("2026-03-01T00:00:00Z"),tags=List("shared")),List("generated"))
    val (untimed,_)=published(s,"a",List("three"),List(east),_.copy(project=None,gitBranch=None,startedAt=None,tags=List("shared")),Nil)
    def found(filter: SearchFilter): Set[UUID] = { val result=s.search.search("a",lexical("",filter),None); assertEquals(result.total,result.hits.size); ids(result).toSet }
    assertEquals(found(none),Set(chosen,other,untimed))
    assertEquals(found(none.copy(project=Some("Chosen"))),Set(chosen)); assertEquals(found(none.copy(project=Some("chosen"))),Set.empty[UUID],"a project is compared exactly")
    assertEquals(found(none.copy(gitBranch=Some("branch"))),Set(chosen,other))
    assertEquals(found(none.copy(after=Some("2026-02-03T00:00:00Z"))),Set(chosen,other),"the lower bound is inclusive, and a session without a start passes no bound")
    assertEquals(found(none.copy(before=Some("2026-02-03T00:00:00Z"))),Set(chosen),"the upper bound is inclusive")
    // Away from half a microsecond a time is at its nearest microsecond, which may be in the next second (the halves: the next case).
    assertEquals(found(none.copy(after=Some("2026-02-03T00:00:00.000000499Z"),before=Some("2026-02-02T23:59:59.999999501Z"))),Set(chosen),"each bound at its nearest microsecond")
    assertEquals(found(none.copy(after=Some("2026-02-03T00:00:00.000000501Z"),before=Some("2026-02-28T00:00:00Z"))),Set.empty[UUID])
    assertEquals(found(none.copy(before=Some("2026-02-02T23:59:59.999999499Z"))),Set.empty[UUID])
    assertEquals(found(none.copy(after=Some("2026-02-03T00:00:01Z"),before=Some("2026-02-28T00:00:00Z"))),Set.empty[UUID])
    assertEquals(found(none.copy(tags=List("source","generated"))),Set(chosen)); assertEquals(found(none.copy(tags=List("shared","generated"))),Set(chosen,other))
    assertEquals(found(none.copy(tags=List("Generated"))),Set.empty[UUID],"a tag is compared exactly")
    assertEquals(found(none.copy(project=Some("Chosen"),tags=List("missing"))),Set.empty[UUID])
    // Facets and the tag catalog count distinct sessions of the same filtered corpus, not the pieces that carry a tag.
    assertEquals(s.search.facets("a",none).tags,List(Facet("shared",3),Facet("generated",2),Facet("source",1)))
    assertEquals(s.search.facets("a",none.copy(tags=List("source","generated"))),FacetsResult(List(Facet("Chosen",1)),List(Facet("branch",1)),List(Facet("generated",1),Facet("shared",1),Facet("source",1))))
    assertEquals(s.search.tags("a",TagSearchQuery("",none.copy(project=Some("other")),None,100,SessionScope.none)),List(Facet("generated",1),Facet("shared",1)))
    val malformed=List(none.copy(project=Some("")),none.copy(project=Some("x"*257)),none.copy(gitBranch=Some("x"*257)),none.copy(after=Some("not a timestamp")),none.copy(before=Some("2026-02-03")),none.copy(tags=List.fill(33)("a")),none.copy(tags=List("")),none.copy(tags=List("x"*129)))
    malformed.foreach { filter =>
      assertEquals(intercept[DomainError](s.search.search("a",lexical("",filter),None)).code,"invalid",filter.toString)
      assertEquals(intercept[DomainError](s.search.facets("a",filter)).code,"invalid",filter.toString)
    }
  }}

  on(searched*)("a time filter places a start and a bound where SearchPolicy.microsecond does: half a microsecond is not rounded as a decimal, a second 60 is the next minute's start, and a bound outside the rule's domain is `invalid`") { withStore { s =>
    val labels=scala.collection.mutable.Map.empty[UUID,String]
    def started(label: String,text: String): UUID = { val id=published(s,"a",List("timed"),List(east),_.copy(startedAt=Some(text),tags=List(label)))._1; labels(id)=label; id }
    val exact126=started("exact126","2026-02-03T00:00:00.000126Z"); val exact127=started("exact127","2026-02-03T00:00:00.000127Z")
    // Halves of a microsecond as PostgreSQL's cast reads them: .0001265 is 127 microseconds and .0001255 is 125, where the
    // decimal rounding to the even one gives 126 for both.
    val up=started("up","2026-02-03T00:00:00.0001265Z"); val down=started("down","2026-02-03T00:00:00.0001255Z")
    val leap=started("leap","2026-02-03T23:59:60Z")
    /** The sessions a lexical search finds under the bounds; the tag catalog and the facets list the same sessions' tags. */
    def found(after: Option[String],before: Option[String]): Set[UUID] = {
      val filter=none.copy(after=after,before=before)
      val result=s.search.search("a",lexical("",filter),None); assertEquals(result.total,result.hits.size)
      val tags=ids(result).map(labels).sorted
      assertEquals(s.search.tags("a",TagSearchQuery("",filter,None,100,SessionScope.none)),tags.map(Facet(_,1)),filter.toString)
      assertEquals(s.search.facets("a",filter).tags.sortBy(_.value),tags.map(Facet(_,1)),filter.toString)
      ids(result).toSet
    }
    def at(text: String): Set[UUID] = found(Some(text),Some(text))
    assertEquals(found(None,Some("2026-02-03T00:00:00.0001265Z")),Set(down,exact126,exact127,up),"a bound of .0001265 is at 127 microseconds: the start at .000127 passes it")
    assertEquals(found(Some("2026-02-03T00:00:00.0001265Z"),None),Set(exact127,up,leap))
    assertEquals(at("2026-02-03T00:00:00.000127Z"),Set(exact127,up),"a stored start of .0001265 is at 127 microseconds")
    assertEquals(at("2026-02-03T00:00:00.000126Z"),Set(exact126),"neither half is at 126 microseconds")
    assertEquals(found(None,Some("2026-02-03T00:00:00.0001255Z")),Set(down),"a bound of .0001255 is at 125 microseconds")
    assertEquals(at("2026-02-03T00:00:00.000125Z"),Set(down))
    assertEquals(at("2026-02-03T00:00:00.000126500Z"),Set(exact127,up),"zeros after the last digit change nothing")
    // The second 60 is the start of the next minute, here of the next day; so is 24:00:00; an offset is taken off.
    List("2026-02-04T00:00:00Z","2026-02-03T23:59:60Z","2026-02-03T24:00:00Z","2026-02-04T01:00:00+01:00","2026-02-03T08:00:01-15:59:59").foreach(text => assertEquals(at(text),Set(leap),text))
    assertEquals(found(None,Some("2026-02-03T23:59:59.999999Z")),Set(down,exact126,exact127,up),"the JVM reads a second 60 as the second 59")
    // A bound that is an instant and outside the rule's domain is compared with nothing: every read refuses it
    // `invalid`, for a reader with an empty corpus too.
    val outside=List("0000-01-01T00:00:00Z","+10000-01-01T00:00:00Z","-0001-01-01T00:00:00Z","2026-02-03T00:00:00+16:00","2026-02-03T00:00:00-18:00","2026-02-03T23:59:60.5Z","2026-02-03T23:59:60.000000501Z")
    assertEquals(s.search.search("c",lexical(""),None).total,0)
    for(bound <- outside; filter <- List(none.copy(after=Some(bound)),none.copy(before=Some(bound)),none.copy(project=Some("absent"),after=Some(bound))); reader <- List("a","c")) {
      val reads: List[(String,() => Any)]=SearchMode.all.map(mode => s"search $mode" -> (() => s.search.search(reader,SearchQuery("",mode,filter,10,0),Option.when(mode!=SearchMode.Lexical)(east))))++
        List("facets" -> (() => s.search.facets(reader,filter)),"tags" -> (() => s.search.tags(reader,TagSearchQuery("",filter,None,10,SessionScope.none))))
      reads.foreach { (name,read) =>
        scala.util.Try(read()) match {
          case scala.util.Failure(DomainError("invalid",_)) => ()
          case other => fail(s"$name by $reader with $filter: $other, where the read is refused `invalid`")
        }
      }
    }
    // The bounds next to the domain's ends are compared.
    assertEquals(found(Some("0001-01-01T00:00:00Z"),Some("9999-12-31T23:59:59.999999999Z")),Set(down,exact126,exact127,up,leap))
    assertEquals(found(Some("2026-02-03T23:59:60.0000005Z"),Some("2026-02-04T15:59:59+15:59:59")),Set(leap),"a second 60 with a fraction of no microsecond, and an offset under 16 hours")
  }}

  for((kind,text) <- unplaced)
    on(searched++List(StorePart.Accounts)*)(s"a stored start that the time rule does not place fails no read and is no start to a filter: its session passes no time bound and every filter without one, for a reader of another corpus, for its owner and for a reader it is shared with ($kind, $text)") { withStore { s =>
      /** A session as the port has a filter read it: one with such a start has none. */
      final case class Kept(id: UUID,owner: String,project: String,tag: String,start: Option[java.time.Instant])
      def at(instant: String): java.time.Instant = java.time.Instant.parse(instant)
      def request(started: Option[String],project: String,tag: String): IngestRequest = { val base=Fixtures.snapshot(); base.copy(metadata=base.metadata.copy(startedAt=started,project=Some(project),tags=List(tag))) }
      /** Publishes the owner's one queued job, the revision of `receipt`, as one piece. */
      def publish(owner: String,receipt: IngestReceipt): UUID = {
        val taken=claim(s,owner); assertEquals(taken.sessionId,receipt.sessionId)
        assert(s.archive.publish(taken,List(IndexedChunk(Fragments.split(taken.messages.decoded).head.copy(sessionId=receipt.sessionId,summary="synthetic summary"),east))))
        receipt.sessionId
      }
      /** A published session under a tag of its own, with a start the rule places or none. */
      def session(owner: String,started: Option[String],project: String,tag: String): Kept = Kept(publish(owner,s.archive.ingest(owner,request(started,project,tag))),owner,project,tag,started.map(at))
      // The reads that are not what the port says: the read and its reader, what became of it, and under which filter.
      val differing=ListBuffer.empty[(String,String,String)]; var compared=0
      /** Every read of the readers under the filters against what the port says of the published sessions `kept`;
        * `shared`: c reads a's sessions. */
      def check(stage: String,kept: List[Kept],shared: Boolean,filters: List[SearchFilter]): Unit = for(reader <- List("b","c","a"); filter <- filters) {
        val wanted=kept.filter { session =>
          (session.owner==reader || (shared && reader=="c" && session.owner=="a")) && filter.project.forall(_==session.project) && filter.tags.forall(_==session.tag) &&
            filter.after.forall(bound => session.start.exists(!_.isBefore(at(bound)))) && filter.before.forall(bound => session.start.exists(!_.isAfter(at(bound))))
        }
        def counted(values: List[String]): List[Facet] = values.groupMapReduce(identity)(_ => 1)(_+_).toList.map(Facet.apply).sorted(using SearchPolicy.facetOrder)
        val tags=wanted.map(_.tag).sorted.map(Facet(_,1))
        val answers: Map[String,Any]=SearchMode.all.map(mode => s"search $mode" -> ((wanted.map(_.id).toSet,wanted.size): Any)).toMap++
          Map[String,Any]("facets" -> FacetsResult(counted(wanted.map(_.project)),counted(wanted.map(_ => "main")),tags),"tags" -> tags)
        reads(s,reader,filter).foreach { (name,read) =>
          compared+=1
          scala.util.Try(read()) match {
            case scala.util.Success(answer) => if(answer!=answers(name)) differing+=((s"$stage: $name by $reader","answers otherwise than the port says",s"under ${shown(filter)}: $answer, where the port has ${answers(name)}"))
            case scala.util.Failure(error) => differing+=((s"$stage: $name by $reader",failed(error),s"under ${shown(filter)}, where the port has the answer ${answers(name)}"))
          }
        }
      }
      val after=Some("2026-01-01T00:00:00Z"); val before=Some("2026-12-31T00:00:00Z"); val first=Some("0001-01-01T00:00:00Z"); val last=Some("9999-12-31T23:59:59Z")
      val bounded=List(none,none.copy(after=after),none.copy(before=before),none.copy(after=after,before=before),none.copy(project=Some("r"),after=after),none.copy(project=Some("q"),after=after))
      // Another reader's corpus: b has three published sessions; a stores a session with such a start, which b may not
      // read and of which nothing is published; c has no session.
      val theirs=List(session("b",Some("2026-02-03T00:00:00Z"),"r","first"),session("b",Some("2026-03-01T00:00:00Z"),"r","second"),session("b",Some("2026-04-01T00:00:00Z"),"r","third"))
      val stored=s.ingestLegacy("a",request(Some(text),"q","legacy"))
      assertEquals(intercept[DomainError](s.archive.session("b",stored.sessionId)).code,"not-found")
      check("an unpublished head of a",theirs,false,bounded)
      // Published, it is of its owner's corpus and of no other's.
      val legacy=Kept(publish("a",stored),"a","q","legacy",None)
      check("published by a",theirs:+legacy,false,bounded)
      // Beside a placed and an untimed session of its corpus, which c reads as well; unpublished heads with such a
      // start, a's and b's, are of no corpus.
      val own=List(session("a",Some("2026-02-03T00:00:00Z"),"p","placed"),legacy,session("a",None,"q","untimed"))
      List("a","b").foreach(owner => s.ingestLegacy(owner,request(Some(text),"q","unpublished")))
      s.share("a","c")
      check("shared with c",theirs++own,true,bounded++List(
        // The first and the last second of the years the rule places: a start that passes neither bound is at no instant.
        none.copy(after=first),none.copy(before=last),none.copy(after=first,before=last),
        none.copy(project=Some("q")),none.copy(project=Some("q"),before=before),none.copy(project=Some("p"),after=after),none.copy(tags=List("legacy")),none.copy(tags=List("legacy"),before=before),
        none.copy(after=Some("2026-02-03T00:00:00Z"),before=Some("2026-02-03T00:00:00Z")),none.copy(after=Some("2026-04-01T00:00:01Z")),none.copy(before=Some("2026-02-02T23:59:59Z"))))
      val counted=differing.toList.groupMapReduce((read,outcome,_) => s"$read $outcome")(_ => 1)(_+_).toList.sorted.map((what,count) => s"$count: $what")
      assertEquals(differing.toList.take(8).map((read,outcome,filter) => s"$read $outcome $filter"),Nil,s"${differing.size} of $compared reads are not what the port says (the first 8 are listed):\n${counted.mkString("\n")}")
      // The start is returned as it is stored, to those who may read the session.
      List("a","c").foreach(reader => assertEquals(s.archive.session(reader,legacy.id).metadata.startedAt,Some(text),reader))
      assertEquals(intercept[DomainError](s.archive.session("b",legacy.id)).code,"not-found")
    }}

  on(searched++List(StorePart.Accounts)*)("a stored start that the time rule does not place and that is of no session of the reader's corpus changes no read: the reader's own unpublished head, a head newer than her publication, a revision her publication replaced, a purged session, another owner's unpublished head and a shared session whose owner's indexing is off; while that owner's indexing is on, her session is of the corpus and passes no time bound") { withStore { s =>
    val placed="2026-02-03T00:00:00Z"; val texts=unplaced.map(_._2).toVector
    /** A revision with that start: of a new session, or the next one of the session `of` (the session and its head). */
    def ingest(owner: String,started: String,of: Option[(UUID,Int)]=None): IngestReceipt = {
      val base=Fixtures.snapshot()
      val request=base.copy(source=of.fold(base.source)((id,_) => s.headSnapshot(owner,id).source),expectedRevision=of.fold(0)(_._2),metadata=base.metadata.copy(startedAt=Some(started),tags=List("t")))
      if(started==placed) s.archive.ingest(owner,request) else s.ingestLegacy(owner,request)
    }
    /** Publishes the owner's one queued job, the revision of `receipt`. */
    def publish(owner: String,receipt: IngestReceipt): Unit = {
      val taken=claim(s,owner)
      assertEquals((taken.sessionId,taken.revision),(receipt.sessionId,receipt.revision))
      assert(s.archive.publish(taken,List(IndexedChunk(Fragments.split(taken.messages.decoded).head.copy(sessionId=receipt.sessionId),east))))
    }
    def published(owner: String,started: String,of: Option[(UUID,Int)]=None): UUID = { val receipt=ingest(owner,started,of); publish(owner,receipt); receipt.sessionId }
    val own=published("a",placed)
    val newerHead=published("a",placed)
    val replaced=published("a",texts(0)); published("a",placed,Some((replaced,1)))
    val purged=published("a",texts(1)); s.purge(purged)
    val shared=published("b",texts(2)); ingest("b",texts(3))
    // Both ways on both stores: PostgreSQL shares through a group of the two.
    s.share("b","a"); s.share("a","b")
    val timed=List(none.copy(after=Some("2026-01-01T00:00:00Z")),none.copy(before=Some("2026-12-31T00:00:00Z")),none.copy(after=Some("2026-01-01T00:00:00Z"),before=Some("2026-12-31T00:00:00Z")))
    def answers(reader: String,filter: SearchFilter,sessions: Set[UUID]): Unit = {
      SearchMode.all.foreach { mode =>
        val result=s.search.search(reader,SearchQuery("",mode,filter,10,0),Option.when(mode!=SearchMode.Lexical)(east))
        assertEquals((ids(result).toSet,result.total),(sessions,sessions.size),s"$mode by $reader under ${shown(filter)}")
      }
      val tags=if(sessions.isEmpty) Nil else List(Facet("t",sessions.size))
      assertEquals(s.search.facets(reader,filter).tags,tags,s"$reader under ${shown(filter)}"); assertEquals(s.search.tags(reader,TagSearchQuery("",filter,None,10,SessionScope.none)),tags,s"$reader under ${shown(filter)}")
    }
    // While b's indexing is on, her published session is of both corpora: without a start that a bound could pass.
    for(reader <- List("a","b")) { answers(reader,none,Set(own,newerHead,replaced,shared)); timed.foreach(answers(reader,_,Set(own,newerHead,replaced))) }
    s.chooseIndexing("b",false)
    ingest("a",texts(4),Some((newerHead,1))); ingest("a",texts(5)); ingest("b",texts(6))
    // Each such start is stored, and none is of a session of the corpus: every read answers with what the corpus holds.
    assertEquals(s.headSnapshot("a",newerHead).metadata.startedAt,Some(texts(4))); assertEquals(s.archive.session("a",shared).indexedRevision,None)
    for(reader <- List("a","b"); filter <- none::timed) answers(reader,filter,Set(own,newerHead,replaced))
    // c, who reads no session, is answered too.
    for(filter <- none::timed) answers("c",filter,Set.empty)
  }}

  on(searched*)("a time bound that the time rule does not place is `invalid` in every read, whatever the reader's corpus; a lexical search, the facets and the tag catalog charge nothing for it") { withStore { s =>
    published(s,"a",List("timed"),List(east),_.copy(startedAt=Some("2026-02-03T00:00:00Z")))
    val bounds=unplaced.map(_._2)++List("0000-12-31T24:00:00Z","+09999-12-31T00:00:00Z","-0016-01-01T00:00:00Z","2026-02-03T00:00:00+16:00","2026-02-03T00:00:00-18:00","2026-02-03T23:59:60.000000501Z")
    val differing=ListBuffer.empty[String]; val charges=ListBuffer.empty[Long]
    for(bound <- bounds; filter <- List(none.copy(after=Some(bound)),none.copy(before=Some(bound)),none.copy(after=Some("2026-01-01T00:00:00Z"),before=Some(bound)),none.copy(project=Some("absent"),after=Some(bound))); reader <- List("a","c")) {
      // A semantic or hybrid search may charge what its backend selects to admit the leg before it reads the filter (SearchIndex.search).
      val budgeted: List[(String,() => Any)]=SearchMode.all.map(mode => s"search $mode" -> (() => s.search.search(reader,SearchQuery("",mode,filter,10,0),Option.when(mode!=SearchMode.Lexical)(east),if(mode==SearchMode.Lexical) recording(charges) else ReadBudget.unrestricted)))++
        List[(String,() => Any)]("facets" -> (() => s.search.facets(reader,filter,recording(charges))),"tags" -> (() => s.search.tags(reader,TagSearchQuery("",filter,None,10,SessionScope.none),recording(charges))))
      budgeted.foreach { (name,read) =>
        scala.util.Try(read()) match {
          case scala.util.Failure(DomainError("invalid",_)) => ()
          case scala.util.Failure(error) => differing+=s"$name by $reader under ${shown(filter)} ${failed(error)}, where the port has it refused `invalid`"
          case scala.util.Success(answer) => differing+=s"$name by $reader under ${shown(filter)} answers $answer, where the port has it refused `invalid`"
        }
      }
    }
    assertEquals(differing.toList,Nil,s"${differing.size} reads are not refused `invalid`")
    assertEquals(charges.toList,Nil)
  }}

  on(searched*)("a lexical search counts exactly and pages in the port's order without repeating or skipping; the hits of a text are hits of the empty text") { withStore { s =>
    val sessions=(0 until 7).map(index => published(s,"a",List(s"copper bridge $index",s"copper tunnel $index"),List(east,east))._1).toSet
    published(s,"b",List("copper private"),List(east))
    val whole=s.search.search("a",lexical(""),None)
    assertEquals(ids(whole).toSet,sessions); assertEquals(whole.total,7); assertEquals(whole.countScope,SearchCountScope.ExactMatches); assertEquals(whole.rankingLimit,None)
    assertEquals(whole.hits,whole.hits.sorted(using SearchPolicy.hitOrder),"score descending, then session id ascending")
    val (paged,totals)=pages(s,"a",lexical("",limit=3),None)
    assertEquals(paged,whole.hits); assertEquals(totals,Set(7))
    assertEquals(s.search.search("a",lexical("",offset=7),None).hits,Nil)
    List("copper","copper bridge","bridge 3","absentword").foreach { text =>
      val result=s.search.search("a",lexical(text),None)
      assert(ids(result).toSet.subsetOf(sessions),text); assertEquals(result.total,result.hits.size,text); assertEquals(ids(result).distinct,ids(result),text)
      assertEquals(result.hits,result.hits.sorted(using SearchPolicy.hitOrder),text)
      val (again,counted)=pages(s,"a",lexical(text,limit=2),None)
      assertEquals(again,result.hits,text); assertEquals(counted,Set(result.total),text)
      result.hits.foreach(hit => assertEquals(hit.chunks.map(_.score),List(hit.score),text))
    }
    List(lexical("",limit=0),lexical("",limit=101),lexical("",offset= -1),lexical("",offset=100001),lexical("x"*2049)).foreach(q => assertEquals(intercept[DomainError](s.search.search("a",q,None)).code,"invalid",q.toString))
  }}

  on(searched*)("a publication without pieces is in the corpus and is a hit of no text: facets and the tag catalog count its metadata, and the empty text lists the sessions that have a piece, its total unchanged") { withStore { s =>
    val (withPiece,_)=published(s,"a",List("needle"),List(east),_.copy(project=Some("with-piece"),tags=List("has-piece")))
    def counted(): (FacetsResult,List[Facet]) = (s.search.facets("a",none),s.search.tags("a",tagQuery("",None,100)))
    /** The sessions the empty text finds under the filter, with their count, in every mode. */
    def found(filter: SearchFilter): Map[SearchMode,(List[UUID],Int)] = SearchMode.all.map { mode =>
      val result=s.search.search("a",SearchQuery("",mode,filter,100,0),Option.when(mode!=SearchMode.Lexical)(east))
      mode -> (ids(result),result.total)
    }.toMap
    val one=SearchMode.all.map(_ -> (List(withPiece),1)).toMap; val nothing=SearchMode.all.map(_ -> (List.empty[UUID],0)).toMap
    assertEquals(found(none),one)
    assertEquals(counted(),(FacetsResult(List(Facet("with-piece",1)),List(Facet("main",1)),List(Facet("has-piece",1))),List(Facet("has-piece",1))))
    // A second session, whose published generation has no piece.
    val base=Fixtures.snapshot()
    val empty=s.archive.ingest("a",base.copy(metadata=base.metadata.copy(project=Some("without-piece"),tags=List("no-piece")))).sessionId
    val taken=claim(s,"a"); assertEquals(taken.sessionId,empty)
    assert(s.archive.publish(taken,Nil))
    val view=s.archive.session("a",empty).view
    assert(view.generationId.nonEmpty,"the session has a published generation"); assertEquals(s.chunks("a",empty,view).total,0)
    // It is in the corpus: facets and the tag catalog count its metadata.
    assertEquals(counted(),(FacetsResult(List(Facet("with-piece",1),Facet("without-piece",1)),List(Facet("main",2)),List(Facet("has-piece",1),Facet("no-piece",1))),List(Facet("has-piece",1),Facet("no-piece",1))))
    // And it is no hit: the empty text answers what it answered before, the count too.
    assertEquals(found(none),one)
    // Under filters that leave that session alone the corpus is not empty, and the empty text lists nothing.
    List(none.copy(project=Some("without-piece")),none.copy(tags=List("no-piece"))).foreach { alone =>
      assertEquals((s.search.facets("a",alone).projects,s.search.tags("a",TagSearchQuery("",alone,None,100,SessionScope.none))),(List(Facet("without-piece",1)),List(Facet("no-piece",1))),alone.toString)
      assertEquals(found(alone),nothing,alone.toString)
    }
  }}

  on(searched*)("a semantic or hybrid search finds and counts every session of a corpus that fits its window, one hit a session, and bounds the offset by the window") { withStore { s =>
    val vectors=List(List(1.0,0.0,0.0),List(0.0,1.0,0.0),List(0.0,0.0,1.0),List(-1.0,0.0,0.0),List(1.0,1.0,0.0))
    val sessions=vectors.zipWithIndex.map((vector,index) => published(s,"a",List(s"copper $index",s"bridge $index"),List(vector,List(0.5,0.5,0.5))))
    published(s,"b",List("copper private"),List(east))
    List(SearchMode.Semantic -> SearchPolicy.candidatesPerLeg,SearchMode.Hybrid -> SearchPolicy.candidatesPerLeg*2).foreach { (mode,bound) =>
      List("","copper").foreach { text =>
        val q=SearchQuery(text,mode,none,100,0)
        val result=s.search.search("a",q,Some(east))
        assertEquals(ids(result).toSet,sessions.map(_._1).toSet,s"$mode '$text'"); assertEquals(result.total,5); assertEquals(ids(result).distinct,ids(result))
        assertEquals(result.countScope,SearchCountScope.CandidateWindow); assertEquals(result.rankingLimit,Some(bound))
        assertEquals(result.hits,result.hits.sorted(using SearchPolicy.hitOrder),s"$mode '$text'")
        result.hits.foreach { hit =>
          val pieces=sessions.find(_._1==hit.session.id).get._2.map(_.id)
          assertEquals(hit.chunks.map(_.score),List(hit.score)); assert(pieces.contains(hit.chunks.head.id)); assertEquals(hit.session.view,s.archive.session("a",hit.session.id).view)
        }
        val (paged,totals)=pages(s,"a",q.copy(limit=2),Some(east))
        assertEquals(paged,result.hits); assertEquals(totals,Set(5))
        assertEquals(intercept[DomainError](s.search.search("a",q.copy(offset=bound),Some(east))).code,"invalid")
        assertEquals(s.search.search("a",q.copy(offset=bound-1),Some(east)).hits,Nil)
      }
      val q=SearchQuery("",mode,none,10,0)
      assertEquals(intercept[DomainError](s.search.search("a",q,None)).code,"unavailable","no vector")
      List(List(1.0,0.0),List(0.0,0.0,0.0),List(1.0,0.0,Double.NaN)).foreach(vector => assertEquals(intercept[DomainError](s.search.search("a",q,Some(vector))).code,"invalid",vector.toString))
      assertEquals(s.search.search("a",q.copy(filter=none.copy(tags=List("absent"))),Some(east)).total,0)
    }
  }}

  on(searched++List(StorePart.Accounts)*)("a semantic leg is refused while the reader's own target, or the target of an owner of a session of the reader's corpus, is a profile that is not registered; lexical search and the tag catalog are not refused") { withStore { s =>
    val (own,_)=published(s,"a",List("needle"),List(east),_.copy(tags=List("available")))
    s.retarget("a","unresolvable")
    List(SearchMode.Semantic,SearchMode.Hybrid).foreach(mode => assertEquals(intercept[DomainError](s.search.search("a",SearchQuery("",mode,none,10,0),Some(east))).code,"unavailable"))
    assertEquals(ids(s.search.search("a",lexical(""),None)),List(own))
    assertEquals(s.search.tags("a",tagQuery("",None,100)),List(Facet("available",1)))
    // Each of the two checks alone: the profile of a session's owner in another reader's corpus, and the reader's own target
    // when nothing in its corpus has one.
    s.share("a","b")
    List(SearchMode.Semantic,SearchMode.Hybrid).foreach(mode => assertEquals(intercept[DomainError](s.search.search("b",SearchQuery("",mode,none,10,0),Some(east))).code,"unavailable","the corpus of b holds a's session"))
    assertEquals(ids(s.search.search("b",lexical(""),None)),List(own))
    s.retarget("c","unresolvable")
    List(SearchMode.Semantic,SearchMode.Hybrid).foreach(mode => assertEquals(intercept[DomainError](s.search.search("c",SearchQuery("",mode,none,10,0),Some(east))).code,"unavailable","c's own target, its corpus empty"))
    assertEquals(s.search.search("c",lexical(""),None).total,0)
  }}

  on(searched++List(StorePart.Accounts)*)("the owner's indexing choice gates the corpus for every reader, not the reader's own choice; switched on again, the same publication is found") { withStore { s =>
    val (allowed,_)=published(s,"a",List("needle allowed"),List(east),_.copy(tags=List("source-allowed")),List("generated-allowed"))
    val (shared,_)=published(s,"b",List("needle shared"),List(east),_.copy(tags=List("source-shared")),List("generated-shared"))
    s.share("b","a"); s.share("a","b")
    def hits(reader: String,expected: Set[UUID]): Unit = SearchMode.all.foreach { mode =>
      val result=s.search.search(reader,SearchQuery("",mode,none,20,0),Option.when(mode!=SearchMode.Lexical)(east))
      assertEquals((ids(result).toSet,result.total),(expected,expected.size),s"$reader $mode")
    }
    hits("a",Set(allowed,shared)); hits("b",Set(allowed,shared))
    val view=s.archive.session("a",shared).view
    s.chooseIndexing("b",false)
    hits("a",Set(allowed)); hits("b",Set(allowed))
    val expected=List(Facet("generated-allowed",1),Facet("source-allowed",1))
    List("a","b").foreach { reader => assertEquals(s.search.facets(reader,none).tags,expected); assertEquals(s.search.tags(reader,tagQuery("",None,10)),expected) }
    s.chooseIndexing("b",true)
    hits("a",Set(allowed,shared))
    assertEquals(s.search.search("a",lexical(""),None).hits.find(_.session.id==shared).map(_.session.view),Some(view),"the retained publication is found again")
  }}

  on(searched++List(StorePart.Accounts)*)("a read fails unavailable when an owner's indexing is switched while it runs, and answers when a choice switches nothing") { withStore { s =>
    published(s,"a",List("needle"),List(east),_.copy(tags=List("tag")))
    var change=Option.empty[() => Unit]
    var queued=Option.empty[Arrival[Unit]]
    val budget=ReadBudget.admitted(new ReadAdmission {
      def consume(bytes: Long): Unit = {
        change.foreach { write =>
          if(adapter.refusesNestedSearchWrite) queued=Some(s.arriving(write())) else write()
        }
        change=None
      }
    })
    def awaitChoice(): Unit = {
      assert(queued.nonEmpty,"the admitted read must queue its writer before leaving the snapshot")
      queued.foreach(_.outcome)
      queued=None
    }
    val index=if(adapter.refusesNestedSearchWrite) manifest.get.preferenceDuring(s.underlying,() => awaitChoice()) else s.search
    val reads: List[(String,() => Any)]=List(
      "search" -> (() => index.search("a",lexical(""),None,budget)),
      "facets" -> (() => index.facets("a",none,budget)),
      "tags" -> (() => index.tags("a",tagQuery("",None,10),budget)))
    reads.foreach { (name,read) =>
      change=Some(() => s.chooseIndexing("c",false))
      val failure=intercept[DomainError](read()); assertEquals(failure.code,"unavailable",name); assert(failure.detail.contains("indexing policy changed"),name)
      change=Some(() => s.chooseIndexing("c",false))
      read()
      s.chooseIndexing("c",true)
    }
  }}

  on(searched++List(StorePart.Accounts)*)("one state: what a read's own budget changes while it is charged is not in its answer, and is in the next one") { withStore { s =>
    val (shared,_)=published(s,"a",List("needle"),List(east),_.copy(tags=List("visible")),List("also-visible"))
    s.share("a","b")
    def reading[A](read: ReadBudget => A): A = {
      var change=Option(() => s.revokeSharing("a","b"))
      var queued=Option.empty[Arrival[Unit]]
      val budget=ReadBudget.admitted(new ReadAdmission {
        def consume(bytes: Long): Unit = {
          change.foreach { write =>
            if(adapter.refusesNestedSearchWrite) queued=Some(s.arriving(write())) else write()
          }
          change=None
        }
      })
      val answer=read(budget)
      queued.foreach(_.outcome)
      assertEquals(change,None)
      answer
    }
    assertEquals(reading(s.search.tags("b",tagQuery("",None,2),_)),List(Facet("also-visible",1),Facet("visible",1)))
    assertEquals(s.search.tags("b",tagQuery("",None,2)),Nil)
    s.share("a","b")
    assertEquals(ids(reading(s.search.search("b",lexical(""),None,_))),List(shared)); assertEquals(s.search.search("b",lexical(""),None).total,0)
    s.share("a","b")
    assertEquals(reading(s.search.facets("b",none,SessionScope.none,_)).tags,List(Facet("also-visible",1),Facet("visible",1))); assertEquals(s.search.facets("b",none).tags,Nil)
  }}

  on(searched*)("a published leftover in an old format makes facets, the tag catalog and the search that returns it unavailable; a retired publication fails the search that returns it") { withStore { s =>
    val (id,_)=published(s,"a",List("needle"),List(east),identity,List("generated"))
    val view=s.archive.session("a",id).view
    val reads: List[() => Any]=List(() => s.search.search("a",lexical(""),None),() => s.search.facets("a",none),() => s.search.tags("a",tagQuery("",None,100)))
    reads.foreach(read => read())
    s.leftover(view.generationId.get)(reads.foreach(read => assertEquals(intercept[DomainError](read()).code,"unavailable")))
    assertEquals(ids(s.search.search("a",lexical(""),None)),List(id))
    s.retire(view.generationId.get)
    assertEquals(intercept[DomainError](s.search.search("a",lexical(""),None)).code,"indexed-view-retired")
  }}

  on(searched*)("an admitted lexical search charges its references, then each hit's view, then the hits' rows; facets and a tag page charge their rows; one byte less returns nothing") { withStore { s =>
    val first=published(s,"a",List("needle one"),List(east),_.copy(tags=List("t1","t2"))); val second=published(s,"a",List("needle \"two\" \\ 🙂"),List(east),_.copy(tags=List("t2")))
    val pieces=(first._2++second._2).map(chunk => chunk.id -> chunk).toMap
    val charges=ListBuffer.empty[Long]
    val result=s.search.search("a",lexical(""),None,recording(charges))
    assertEquals(result.hits.size,2)
    def reference(hit: Option[SearchHit]): Long = JsonUtf8Size(Json.obj("total"->Json.fromInt(result.total),"id"->hit.fold(Json.Null)(value => Json.fromString(value.chunks.head.id.toString)),
      "generation"->hit.flatMap(_.session.view.generationId).fold(Json.Null)(id => Json.fromString(id.toString)),"session_id"->hit.fold(Json.Null)(value => Json.fromString(value.session.id.toString)),
      "revision"->hit.fold(Json.Null)(value => Json.fromInt(value.session.view.revision)),"score"->hit.fold(Json.Null)(value => Json.fromDoubleOrNull(value.score))))
    def rows(hit: SearchHit): Long = ReadBudget.bytes(Json.obj("owner"->Json.fromString(hit.session.ownerId),"revision"->Json.fromInt(hit.session.revision),"indexed"->hit.session.indexedRevision.fold(Json.Null)(Json.fromInt),
      "metadata"->Wire.encode(Metadata.codecJson,hit.session.metadata),"source"->Wire.encode(SourceIdentity.codecJson,hit.session.source),"completion"->Json.fromString(hit.session.completion.toString),"redacted"->Json.fromBoolean(hit.session.redacted)))+
      ReadBudget.bytes(Json.obj("id"->Json.fromString(hit.chunks.head.id.toString),"value"->Wire.encode(Chunk.codecJson,pieces(hit.chunks.head.id))))
    assertEquals(charges.toList,List(result.hits.map(hit => reference(Some(hit))).sum)++result.hits.map(hit => viewBytes(hit.session))++List(result.hits.map(rows).sum))
    assertEquals(s.search.search("a",lexical(""),None,limited(charges.sum)),result)
    assertEquals(intercept[DomainError](s.search.search("a",lexical(""),None,limited(charges.sum-1))).code,"read-budget")
    charges.clear()
    assertEquals(s.search.search("a",lexical("",none.copy(project=Some("absent"))),None,recording(charges)).hits,Nil)
    assertEquals(charges.toList,List(JsonUtf8Size(Json.obj("total"->Json.fromInt(0),"id"->Json.Null,"generation"->Json.Null,"session_id"->Json.Null,"revision"->Json.Null,"score"->Json.Null)),0L))
    charges.clear()
    val facets=s.search.facets("a",none,recording(charges))
    def facetRows(kind: Int,values: List[Facet]): Long = values.zipWithIndex.map((facet,index) => ReadBudget.bytes(Json.obj("kind"->Json.fromInt(kind),"ordinal"->Json.fromInt(index+1),"value"->Json.fromString(facet.value),"n"->Json.fromInt(facet.count)))).sum
    assertEquals(charges.toList,List(facetRows(0,facets.projects)+facetRows(1,facets.branches)+facetRows(2,facets.tags)))
    assertEquals(facets.tags,List(Facet("t2",2),Facet("t1",1)))
    assertEquals(intercept[DomainError](s.search.facets("a",none,limited(charges.sum-1))).code,"read-budget"); assertEquals(s.search.facets("a",none,limited(charges.sum)),facets)
    charges.clear()
    val tags=s.search.tags("a",tagQuery("",None,100),recording(charges))
    assertEquals(charges.toList,List(tags.map(facet => ReadBudget.bytes(Json.obj("value"->Json.fromString(facet.value),"n"->Json.fromInt(facet.count)))).sum))
    assertEquals(intercept[DomainError](s.search.tags("a",tagQuery("",None,100),limited(charges.sum-1))).code,"read-budget"); assertEquals(s.search.tags("a",tagQuery("",None,100),limited(charges.sum)),tags)
  }}

  on(searched*)("a semantic search charges the same search of the same state the same, and one byte less returns nothing") { withStore { s =>
    published(s,"a",List("needle one","needle two"),List(east,List(0.0,1.0,0.0)))
    List(SearchMode.Semantic,SearchMode.Hybrid).foreach { mode =>
      val q=SearchQuery("needle",mode,none,10,0); val charges=ListBuffer.empty[Long]
      val result=s.search.search("a",q,Some(east),recording(charges))
      assert(charges.sum>0)
      assertEquals(s.search.search("a",q,Some(east),limited(charges.sum)),result)
      assertEquals(intercept[DomainError](s.search.search("a",q,Some(east),limited(charges.sum-1))).code,"read-budget")
    }
  }}

  on(searched*)("facets list a field's 100 values of the highest counts, by count descending and equal counts by code point") { withStore { s =>
    val values=(0 until 128).map(index => f"tag-$index%03d").toList
    values.grouped(32).foreach(group => stored(s,"a",tagged(group),List(Nil)))
    assertEquals(s.search.facets("a",none).tags,values.take(100).map(Facet(_,1)))
    assertEquals(s.search.search("a",lexical("",none.copy(tags=List(values.last))),None).total,1,"a value beyond the 100 is still a tag of its session")
    // Equal counts in code point order, which is not the order of UTF-16 units: U+FFFD before U+10000.
    stored(s,"b",tagged(Nil),List(List("b","B","\ufffd","\ud800\udc00","a","Z")))
    stored(s,"b",tagged(List("popular")),List(List("popular")))
    stored(s,"b",tagged(List("popular")),List(Nil))
    assertEquals(s.search.facets("b",none).tags,List(Facet("popular",2),Facet("B",1),Facet("Z",1),Facet("a",1),Facet("b",1),Facet("\ufffd",1),Facet("\ud800\udc00",1)))
    // The tag catalog of the same tags, one a page: by code point of the tag itself, not of its fold (`B` before `a`).
    // At most one page more than the catalog has tags: a cursor that is not exclusive repeats a tag and fails the comparison instead of paging for ever.
    val catalog=Iterator.unfold(Option.empty[String])(after => s.search.tags("b",tagQuery("",after,1)).headOption.map(facet => facet.value -> Some(facet.value))).take(8).toList
    assertEquals(catalog,List("B","Z","a","b","popular","\ufffd","\ud800\udc00"))
  }}

  // The tag catalog: the cases of TagSearchTest that assert what the port fixes, whole.
  on(searched*)("tag catalog: more than 100 tags traverse exact binary keyset pages through the empty end page") { withStore { s =>
    val values=(0 until 205).map(i => f"tag-$i%03d").toList++List("A","a","\ue000","🐎")
    stored(s,"a",tagged(Nil),values.grouped(20).toList)
    val search=s.search
    val expected=binary(values).map(Facet(_,1))
    val first=search.tags("a",tagQuery("",None,100))
    val second=search.tags("a",tagQuery("",Some(first.last.value),100))
    val third=search.tags("a",tagQuery("",Some(second.last.value),100))
    assertEquals(first.size,100); assertEquals(second.size,100); assertEquals(third.size,9)
    assertEquals(first++second++third,expected)
    assertEquals(search.tags("a",tagQuery("",Some(third.last.value),100)),Nil)
    assertEquals(search.tags("a",tagQuery("",Some("tag-050x"),3)),List("tag-051","tag-052","tag-053").map(Facet(_,1)))
    assertEquals(search.tags("a",tagQuery("",Some("zzzz"),100)),expected.filter(facet => java.util.Arrays.compareUnsigned(facet.value.getBytes(UTF_8),"zzzz".getBytes(UTF_8))>0))
    val exact=search.tags("a",tagQuery("tag-00",None,10))
    assertEquals(exact,(0 until 10).map(i => Facet(f"tag-$i%03d",1)).toList)
    assertEquals(search.tags("a",tagQuery("tag-00",Some(exact.last.value),10)),Nil)
    assertEquals(search.tags("a",tagQuery("",None,1)),expected.take(1))
  }}

  on(searched*)("tag catalog: a legal empty metadata tag traverses with an explicit empty exclusive position") { withStore { s =>
    stored(s,"a",tagged(List("","next")),List(Nil))
    val search=s.search
    assertEquals(search.tags("a",tagQuery("",None,1)),List(Facet("",1)))
    assertEquals(search.tags("a",tagQuery("",Some(""),1)),List(Facet("next",1)))
    assertEquals(search.tags("a",tagQuery("",Some("next"),1)),Nil)
  }}

  on(searched*)("tag catalog: literal Unicode-lower substrings preserve exact distinct values whitespace and punctuation") { withStore { s =>
    val values=List("A","a","Ä","ä","Σ","σ","ς","ẞ","ß","ss","Straße","STRASSE","é","e\u0301","🐎","𐐀","𐐨","  padded  ","100%","under_score","a/b","a\\b","a\"b","a'b")
    stored(s,"a",tagged(Nil),List(values))
    val search=s.search
    List("Ä"->List("Ä","ä"),"Σ"->List("Σ","σ"),"ß"->List("ẞ","ß","Straße"),"ss"->List("ss","STRASSE"),
      "é"->List("é"),"e\u0301"->List("e\u0301"),"🐎"->List("🐎"),"𐐨"->List("𐐀","𐐨"),"  "->List("  padded  "),
      "%"->List("100%"),"_"->List("under_score"),"/"->List("a/b"),"\\"->List("a\\b"),"\""->List("a\"b"),"'"->List("a'b")).foreach { (text,matched) =>
      assertEquals(search.tags("a",tagQuery(text,None,100)),binary(matched).map(Facet(_,1)),text)
    }
    assertEquals(search.tags("a",tagQuery("",None,100)),binary(values).map(Facet(_,1)))
    assertEquals(search.tags("a",tagQuery("",Some("Ä"),100)),binary(values).filter(value => java.util.Arrays.compareUnsigned(value.getBytes(UTF_8),"Ä".getBytes(UTF_8))>0).map(Facet(_,1)))
  }}

  on(searched*)("tag catalog: full public tag positions including long normalized values are traversable without a byte cap") { withStore { s =>
    val long="\\u0000"*128
    val values=List(long,"😀"*128,"z"*2048,"zz")
    stored(s,"a",tagged(Nil),List(values))
    val search=s.search; val expected=binary(values)
    expected.foreach(value => assertEquals(search.tags("a",tagQuery("",Some(value),100)),expected.dropWhile(_!=value).drop(1).map(Facet(_,1))))
    assertEquals(search.tags("a",tagQuery("z"*2048,None,1)),List(Facet("z"*2048,1)))
    assertEquals(search.tags("a",tagQuery("",Some("zz"),1)),List(Facet("z"*2048,1)))
  }}

  on(searched*)("tag catalog: legacy generated tags longer than the query bound remain exact reusable public positions") { withStore { s =>
    val firstTag="a"*2049; val secondTag="a"*4096
    stored(s,"a",tagged(Nil),List(List(firstTag,secondTag,"z")))
    val search=s.search
    val first=search.tags("a",tagQuery("",None,1))
    assertEquals(first,List(Facet(firstTag,1)))
    val second=search.tags("a",tagQuery("",Some(first.last.value),1))
    assertEquals(second,List(Facet(secondTag,1)))
    val third=search.tags("a",tagQuery("",Some(second.last.value),1))
    assertEquals(third,List(Facet("z",1)))
    assertEquals(search.tags("a",tagQuery("",Some(third.last.value),1)),Nil)
    assertEquals(search.tags("a",tagQuery("",Some("z"*10000),1)),Nil)
  }}

  on(searched*)("tag catalog: counts deduplicate session tags across metadata generated tags and multiple chunks") { withStore { s =>
    stored(s,"a",tagged(List("shared","metadata","shared")),List(List("shared","generated"),List("shared","generated")))
    stored(s,"a",tagged(List("shared")),List(List("shared","generated")))
    val search=s.search
    assertEquals(search.tags("a",tagQuery("",None,100)),List(Facet("generated",2),Facet("metadata",1),Facet("shared",2)))
    assertEquals(search.facets("a",none).tags,List(Facet("generated",2),Facet("shared",2),Facet("metadata",1)))
  }}

  on(searched*)("tag catalog: published revision metadata and only the current generation survive pending heads and republishing") { withStore { s =>
    val original=tagged(List("published-metadata"))
    val receipt=stored(s,"a",original,List(List("old-generation")))
    val pending=original.copy(requestId=UUID.randomUUID(),expectedRevision=1,metadata=original.metadata.copy(tags=List("pending-head")))
    s.archive.ingest("a",pending)
    val search=s.search
    assertEquals(search.tags("a",tagQuery("",None,100)),List(Facet("old-generation",1),Facet("published-metadata",1)))
    val taken=claim(s,"a")
    manifest match {
      case Some(_) => assert(s.archive.publish(taken,List(IndexedChunk(Fragments.split(taken.messages.decoded).head.copy(sessionId=receipt.sessionId,
        summary="synthetic",tags=List("new-generation")),ProblemPublicationFixtures.vector))))
      case None => s.storePublication(taken,List(IndexedChunk(Chunk(UUID.randomUUID(),receipt.sessionId,"synthetic","synthetic",List("new-generation"),Nil,0.0),ProblemPublicationFixtures.vector)))
    }
    assertEquals(search.tags("a",tagQuery("",None,100)),List(Facet("new-generation",1),Facet("pending-head",1)))
    assertEquals(search.tags("a",tagQuery("old-generation",None,100)),Nil)
    assertEquals(search.tags("a",tagQuery("published-metadata",None,100)),Nil)
    s.archive.ingest("a",tagged(List("unpublished-only")))
    assertEquals(search.tags("a",tagQuery("unpublished-only",None,100)),Nil)
  }}

  on(searched*)("tag catalog: existing structured filters apply conjunctively to the current published metadata and generation tags") { withStore { s =>
    val original=tagged(List("metadata"))
    val publishedRequest=original.copy(metadata=original.metadata.copy(project=Some("chosen"),gitBranch=Some("branch"),startedAt=Some("2026-02-03T00:00:00Z")))
    stored(s,"a",publishedRequest,List(List("generated")))
    stored(s,"a",tagged(List("other")),List(Nil))
    s.archive.ingest("a",publishedRequest.copy(requestId=UUID.randomUUID(),expectedRevision=1,metadata=publishedRequest.metadata.copy(project=Some("pending"),tags=List("pending"))))
    val search=s.search
    val filter=SearchFilter(Some("chosen"),Some("branch"),Some("2026-02-01T00:00:00Z"),Some("2026-02-04T00:00:00Z"),List("metadata","generated"))
    assertEquals(search.tags("a",TagSearchQuery("",filter,None,100,SessionScope.none)),List(Facet("generated",1),Facet("metadata",1)))
    List(filter.copy(project=Some("pending")),filter.copy(gitBranch=Some("wrong")),filter.copy(after=Some("2026-02-04T00:00:00Z")),filter.copy(before=Some("2026-02-01T00:00:00Z")),filter.copy(tags=List("missing"))).foreach { denied =>
      assertEquals(search.tags("a",TagSearchQuery("",denied,None,100,SessionScope.none)),Nil)
    }
  }}

  on(searched++List(StorePart.Accounts)*)("tag catalog: live pages reflect direct group visibility loss tombstones and disabled owners without transitive sharing") { withStore { s =>
    stored(s,"a",tagged(List("own")),List(List("common")))
    val shared=stored(s,"b",tagged(List("shared")),List(List("common")))
    stored(s,"c",tagged(List("private")),List(List("common")))
    val search=s.search
    assertEquals(search.tags("a",tagQuery("",None,100)),List(Facet("common",1),Facet("own",1)))
    s.share("b","a"); s.share("c","b")
    assertEquals(search.tags("a",tagQuery("",None,100)),List(Facet("common",2),Facet("own",1),Facet("shared",1)))
    s.revokeSharing("b","a")
    assertEquals(search.tags("a",tagQuery("",Some("own"),100)),Nil)
    s.share("b","a")
    s.disable("b")
    assertEquals(search.tags("a",tagQuery("shared",None,100)),Nil)
    s.enable("b")
    s.purge(shared.sessionId)
    assertEquals(search.tags("a",tagQuery("shared",None,100)),Nil)
    s.disable("a")
    assertEquals(search.tags("a",tagQuery("",None,100)),Nil)
  }}

  on(searched*)("tag catalog: catalog reads do not depend on embedding profile availability") { withStore { s =>
    stored(s,"a",tagged(List("available")),List(Nil))
    s.retarget("a","unresolvable")
    assertEquals(s.search.tags("a",tagQuery("",None,100)),List(Facet("available",1)))
  }}

  on(searched*)("tag catalog: invalid bounds Unicode NUL and structured filters are rejected before anything is charged") { withStore { s =>
    val search=s.search; val valid=tagQuery("",None,100)
    val malformed=List("\u0000","\ud800","\udc00","a\ud800b")
    val invalid=List(valid.copy(limit=0),valid.copy(limit=101),valid.copy(query="x"*2049))++
      malformed.flatMap(value => List(valid.copy(query=value),valid.copy(afterTag=Some(value)),valid.copy(filter=none.copy(project=Some(value))),valid.copy(filter=none.copy(gitBranch=Some(value))),valid.copy(filter=none.copy(after=Some(value))),valid.copy(filter=none.copy(before=Some(value))),valid.copy(filter=none.copy(tags=List(value)))))++
      List(valid.copy(filter=none.copy(project=Some("x"*257))),valid.copy(filter=none.copy(gitBranch=Some("x"*257))),valid.copy(filter=none.copy(tags=List("x"*129))),valid.copy(filter=none.copy(tags=List.fill(33)("a"))),valid.copy(filter=none.copy(after=Some("not a timestamp"))))
    val charges=ListBuffer.empty[Long]
    invalid.foreach(q => assertEquals(intercept[DomainError](search.tags("a",q,recording(charges))).code,"invalid"))
    assertEquals(charges.toList,Nil)
  }}

  // The scope of sessions (SearchIndex, ''Scope''; docs/drafts/20261202-1955-chronicle-session-scoped-search.md).
  private def scope(ids: UUID*): SessionScope = SessionScope(ids.toList,Nil)
  private def producers(ids: String*): SessionScope = SessionScope(Nil,ids.toList)
  /** A published session of one piece whose source carries the producer's session id `producer` and the subagent id
    * `subagent`. Every session of these suites has a collector namespace of its own (Fixtures.snapshot), so two sessions
    * of one owner may carry one producer's id. */
  private def carrying(s: Store,owner: String,producer: String,subagent: Option[String],text: String): UUID =
    published(s,owner,List(text),List(east),source=_.copy(producerSessionId=producer,subagentId=subagent))._1
  /** What a reader finds under a scope and a filter: of each mode's search of the empty text the sessions and the total,
    * the facets' projects, and the tag catalog. */
  private final case class Found(search: Map[SearchMode,(Set[UUID],Int)],projects: List[Facet],tags: List[Facet])
  private def found(s: Store,reader: String,within: SessionScope,filter: SearchFilter=none): Found = Found(
    SearchMode.all.map { mode =>
      val result=s.search.search(reader,SearchQuery("",mode,filter,100,0),within,Option.when(mode!=SearchMode.Lexical)(east),ReadBudget.unrestricted)
      mode -> (ids(result).toSet,result.total)
    }.toMap,
    s.search.facets(reader,filter,within,ReadBudget.unrestricted).projects,
    s.search.tags(reader,TagSearchQuery("",filter,None,100,within)))
  /** The sessions every mode found, each mode the same ones and counting them. */
  private def sessions(found: Found): Set[UUID] = {
    val sets=found.search.values.map(_._1).toSet
    assertEquals(sets.size,1,s"every mode finds the same sessions: ${found.search}")
    assertEquals(found.search.values.map(_._2).toSet,Set(sets.head.size))
    sets.head
  }

  on(searched*)("a scope confines search of every mode, the facets and the tag catalog to the sessions it names: one, several, and together with each filter; without a scope the corpus is whole") { withStore { s =>
    val (one,_)=published(s,"a",List("copper one","bridge one"),List(east,List(0.0,1.0,0.0)),_.copy(project=Some("north"),gitBranch=Some("alpha"),startedAt=Some("2026-01-01T00:00:00Z"),tags=List("red")))
    val (two,_)=published(s,"a",List("copper two"),List(List(0.0,0.0,1.0)),_.copy(project=Some("north"),gitBranch=Some("beta"),startedAt=Some("2026-02-01T00:00:00Z"),tags=List("green")))
    val (three,_)=published(s,"a",List("copper three"),List(List(1.0,1.0,0.0)),_.copy(project=Some("south"),gitBranch=Some("alpha"),startedAt=Some("2026-03-01T00:00:00Z"),tags=List("red")),generated=List("made"))
    val whole=found(s,"a",SessionScope.none)
    assertEquals(sessions(whole),Set(one,two,three)); assertEquals(whole.projects,List(Facet("north",2),Facet("south",1)))
    val single=found(s,"a",scope(one))
    assertEquals(sessions(single),Set(one)); assertEquals(single.projects,List(Facet("north",1))); assertEquals(single.tags,List(Facet("red",1)))
    val several=found(s,"a",scope(one,three,one))
    assertEquals(sessions(several),Set(one,three)); assertEquals(several.projects,List(Facet("north",1),Facet("south",1))); assertEquals(several.tags,List(Facet("made",1),Facet("red",2)))
    // With each filter the scope and the filter both hold.
    List(none.copy(project=Some("north")) -> Set(one,two),none.copy(gitBranch=Some("alpha")) -> Set(one,three),none.copy(after=Some("2026-01-15T00:00:00Z")) -> Set(two,three),
      none.copy(before=Some("2026-02-15T00:00:00Z")) -> Set(one,two),none.copy(tags=List("red")) -> Set(one,three),none.copy(tags=List("made")) -> Set(three)).foreach { (filter,passing) =>
      assertEquals(sessions(found(s,"a",SessionScope.none,filter)),passing,filter.toString)
      assertEquals(sessions(found(s,"a",scope(one,two),filter)),passing & Set(one,two),filter.toString)
      assertEquals(sessions(found(s,"a",scope(three),filter)),passing & Set(three),filter.toString)
    }
    // A text is searched within the scope alone: its hits are sessions of the scope, counted exactly.
    SearchMode.all.foreach { mode =>
      val text=s.search.search("a",SearchQuery("copper",mode,none,100,0),scope(two,three),Option.when(mode!=SearchMode.Lexical)(east),ReadBudget.unrestricted)
      assert(ids(text).toSet.subsetOf(Set(two,three)),s"$mode: ${ids(text)}"); assertEquals(text.total,ids(text).size)
    }
  }}

  on(searched*)("a scope holds at most 100 ids of each kind: 100 of each are a scope, one more of either is `invalid` in every read, as a producer's id that no source can carry; a lexical search, the facets and the tag catalog charge nothing for it") { withStore { s =>
    val (one,_)=published(s,"a",List("copper one"),List(east))
    published(s,"a",List("copper two"),List(east))
    assertEquals(SessionScopePolicy.maximumIds,100)
    val most=SessionScope(one :: List.fill(99)(UUID.randomUUID()),List.tabulate(100)(index => s"producer-$index"))
    assertEquals(sessions(found(s,"a",most)),Set(one))
    val charges=ListBuffer.empty[Long]
    List(most.copy(sessionIds=UUID.randomUUID() :: most.sessionIds),most.copy(producerSessionIds="one-more" :: most.producerSessionIds),producers(""),producers("x"*257),producers("nul\u0000")).foreach { beyond =>
      SearchMode.all.foreach { mode =>
        val budget=if(mode==SearchMode.Lexical) recording(charges) else ReadBudget.unrestricted
        assertEquals(intercept[DomainError](s.search.search("a",SearchQuery("",mode,none,100,0),beyond,Option.when(mode!=SearchMode.Lexical)(east),budget)).code,"invalid",mode.toString)
      }
      assertEquals(intercept[DomainError](s.search.facets("a",none,beyond,recording(charges))).code,"invalid")
      assertEquals(intercept[DomainError](s.search.tags("a",TagSearchQuery("",none,None,100,beyond),recording(charges))).code,"invalid")
    }
    assertEquals(charges.toList,Nil)
  }}

  on(searched++List(StorePart.Accounts)*)("a scope names no session the reader may not read: the id of another owner's session, of a purged session and of no session, and a producer's id that only such sessions carry, each leave the same empty corpus in every read; shared, the session is in the scope") { withStore { s =>
    val (own,_)=published(s,"a",List("needle own"),List(east))
    val foreign=published(s,"b",List("needle foreign"),List(east),source=_.copy(producerSessionId="foreign-producer"))._1
    val (gone,_)=published(s,"a",List("needle gone"),List(east),source=_.copy(producerSessionId="gone-producer")); s.purge(gone)
    val unknown=UUID.randomUUID()
    def answers(reader: String,within: SessionScope): (List[SearchResult],FacetsResult,List[Facet]) = (
      SearchMode.all.flatMap(mode => List("","needle").map(text => s.search.search(reader,SearchQuery(text,mode,none,100,0),within,Option.when(mode!=SearchMode.Lexical)(east),ReadBudget.unrestricted))),
      s.search.facets(reader,none,within,ReadBudget.unrestricted),s.search.tags(reader,TagSearchQuery("",none,None,100,within)))
    val nothing=answers("a",scope(unknown))
    assertEquals(nothing._1,SearchMode.all.flatMap { mode =>
      val exact=mode==SearchMode.Lexical
      List.fill(2)(SearchResult(Nil,0,if(exact) SearchCountScope.ExactMatches else SearchCountScope.CandidateWindow,if(exact) None else Some(SearchPolicy.rankingLimit(mode))))
    })
    assertEquals((nothing._2,nothing._3),(FacetsResult(Nil,Nil,Nil),Nil))
    List(scope(foreign),scope(gone),producers("foreign-producer"),producers("gone-producer"),producers("no-such-producer"),SessionScope(List(foreign,gone,unknown),List("foreign-producer","gone-producer")))
      .foreach(within => assertEquals(answers("a",within),nothing,within.toString))
    // Beside a session the reader may read they add nothing.
    assertEquals(sessions(found(s,"a",SessionScope(List(own,foreign,gone,unknown),List("foreign-producer")))),Set(own))
    s.share("b","a")
    assertEquals(sessions(found(s,"a",scope(foreign))),Set(foreign)); assertEquals(sessions(found(s,"a",producers("foreign-producer"))),Set(foreign))
    s.revokeSharing("b","a")
    assertEquals(answers("a",scope(foreign)),nothing); assertEquals(answers("a",producers("foreign-producer")),nothing)
  }}

  on(searched++List(StorePart.Accounts)*)("a producer's session id names the reader's own sessions that carry it, a session with its subagents and a second upload of it; sessions shared with the reader only when the reader owns none, published or not") { withStore { s =>
    val main=carrying(s,"a","p-main",None,"needle main")
    val sub=carrying(s,"a","p-main",Some("agent-1"),"needle sub")
    val again=carrying(s,"a","p-main",None,"needle again")
    val other=carrying(s,"a","p-other",None,"needle other")
    val planted=carrying(s,"b","p-main",None,"needle planted")
    val theirs=carrying(s,"b","p-theirs",None,"needle theirs")
    val late=carrying(s,"b","p-late",None,"needle late")
    assertEquals(sessions(found(s,"a",producers("p-main"))),Set(main,sub,again),"two readable sessions that share the id, and the subagent's, are all in the scope")
    assertEquals(sessions(found(s,"a",producers("p-main","p-other","p-none","p-main"))),Set(main,sub,again,other))
    assertEquals(sessions(found(s,"a",SessionScope(List(other),List("p-main")))),Set(main,sub,again,other),"the two lists are one union")
    assertEquals(sessions(found(s,"a",SessionScope(List(other),List("p-main")),none.copy(tags=List("no-such-tag")))),Set.empty[UUID])
    assertEquals(sessions(found(s,"a",producers("p-theirs"))),Set.empty[UUID],"not shared: not named")
    s.share("b","a")
    assertEquals(sessions(found(s,"a",producers("p-main"))),Set(main,sub,again),"a shared session that carries the id of one of the reader's own is not in the scope")
    assertEquals(sessions(found(s,"a",producers("p-theirs"))),Set(theirs),"none of the reader's own: the shared ones")
    assertEquals(sessions(found(s,"a",scope(planted))),Set(planted),"by its own id the shared session is in a scope")
    // The reader's own session of the id keeps the name before anything of it is published.
    assertEquals(sessions(found(s,"a",producers("p-late"))),Set(late))
    val unpublished=s.archive.ingest("a",{ val base=Fixtures.snapshot(); base.copy(source=base.source.copy(producerSessionId="p-late")) }).sessionId
    assertNotEquals(unpublished,late)
    assertEquals(sessions(found(s,"a",producers("p-late"))),Set.empty[UUID],"the reader's own upload of the id, not yet published, is the one the id names")
    // The owner of the planted session reads her own under the id.
    assertEquals(sessions(found(s,"b",producers("p-main"))),Set(planted))
  }}

  on(searched++List(StorePart.Accounts,StorePart.Archive)*)("a scope names at most 1,000 sessions the reader may read, both lists together: at the bound it is answered, one over it is `invalid` in every read and in the lookup of a producer's id, never cut short; a session the reader may not read does not count") { withStore { s =>
    assertEquals((SessionScopePolicy.maximumSessions,SessionScopePolicy.resolutionRows),(1000,1001))
    SessionScopePolicy.bounded(1000)
    val beyond=intercept[DomainError](SessionScopePolicy.bounded(1001))
    assertEquals((beyond.code,beyond.detail),("invalid","session scope names more than 1000 sessions; name fewer sessions"))
    // The lookup of a read by a producer's id has the same bound and class, and a text of its own.
    SessionScopePolicy.lookupBounded(1000)
    val named=intercept[DomainError](SessionScopePolicy.lookupBounded(1001))
    assertEquals((named.code,named.detail),("invalid","producer session id names more than 1000 sessions; read one by sessionId"))
    def head(owner: String,producer: String): UUID = { val base=Fixtures.snapshot(); s.archive.ingest(owner,base.copy(source=base.source.copy(producerSessionId=producer))).sessionId }
    val (one,_)=published(s,"a",List("needle one"),List(east),source=_.copy(producerSessionId="p-many"))
    // The 999 further sessions of the fixture are ingested by a few threads: the subject is the bound of a scope, not
    // the order of ingests, and an ingest also writes the session's head into the index, which costs several times
    // what the revision alone costs on PostgreSQL.
    val ingesting=java.util.concurrent.Executors.newFixedThreadPool(8)
    try ingesting.invokeAll(java.util.Collections.nCopies[java.util.concurrent.Callable[UUID]](999,() => head("a","p-many"))).forEach(_.get())
    finally ingesting.shutdownNow()
    head("b","p-many")
    val other=head("a","p-other")
    /** Every read under `within` and `filter` is refused `invalid` in the words `text`, and charges nothing. */
    def refused(within: SessionScope,filter: SearchFilter=none,text: String=SessionScopePolicy.tooManySessions): Unit = {
      val charges=ListBuffer.empty[Long]
      val failures=SearchMode.all.map(mode => s"search $mode" -> intercept[DomainError](s.search.search("a",SearchQuery("",mode,filter,100,0),within,Option.when(mode!=SearchMode.Lexical)(east),if(mode==SearchMode.Lexical) recording(charges) else ReadBudget.unrestricted)))++
        List("facets" -> intercept[DomainError](s.search.facets("a",filter,within,recording(charges))),"tags" -> intercept[DomainError](s.search.tags("a",TagSearchQuery("",filter,None,100,within),recording(charges))))
      assertEquals(failures.map((read,error) => (read,error.code,error.detail)),failures.map((read,_) => (read,"invalid",text)),s"${within.producerSessionIds}, ${shown(filter)}")
      assertEquals(charges.toList,Nil)
    }
    // 1,000 sessions the reader may read carry the id, and one she may not: the scope is at the bound and is answered.
    assertEquals(sessions(found(s,"a",producers("p-many"))),Set(one))
    assertEquals(s.archiveIndex.producerSessions("a","p-many",ReadBudget.unrestricted).size,1000)
    assertEquals(sessions(found(s,"a",SessionScope(List(one),List("p-many","p-none")))),Set(one),"a session named twice is one session")
    // Shared, the other owner's session of the id is still not named (the reader owns sessions of it): 1,000.
    s.share("b","a")
    assertEquals(sessions(found(s,"a",producers("p-many"))),Set(one))
    // Both lists are one scope: one more session, named by its own id, is one over the bound.
    refused(SessionScope(List(other),List("p-many")))
    // The 1,001st session of the reader's own that carries the id.
    head("a","p-many")
    refused(producers("p-many")); refused(SessionScope(List(one),List("p-many")))
    // A malformed filter is refused before the scope is resolved and bounded: of both faults, the filter's refusal.
    refused(producers("p-many"),none.copy(after=Some("not a timestamp")),"invalid time filter")
    // The lookup of a read by the id is refused in its own words: its caller named no scope and cannot name fewer
    // sessions with one id; the way out is to read one of them by its own id.
    val lookup=intercept[DomainError](s.archiveIndex.producerSessions("a","p-many",ReadBudget.unrestricted))
    assertEquals((lookup.code,lookup.detail),("invalid",SessionScopePolicy.lookupTooManySessions))
    // Nothing else changed: a scope within the bound and no scope are answered as before.
    assertEquals(sessions(found(s,"a",scope(one,other))),Set(one)); assertEquals(sessions(found(s,"a",SessionScope.none)),Set(one))
    assertEquals(s.archiveIndex.producerSessions("a","p-other",ReadBudget.unrestricted).map(_.id),List(other))
  }}

  on(searched*)("under a scope a semantic leg is complete and keeps its bound: a session of three pieces beside one of more pieces than a leg's bound, all nearer to the vector, is found in every mode with its nearest piece") { withStore { s =>
    val crowd=storedPieces(s,"a",SearchPolicy.candidatesPerLeg+1,_ => east)
    val (small,pieces)=published(s,"a",List("needle far","needle nearer","needle farthest"),List(List(0.0,1.0,0.0),List(0.6,0.8,0.0),List(-1.0,0.0,0.0)))
    SearchMode.all.foreach { mode =>
      // "quixotic" is a word of no piece: whatever a lexical language makes of a text, this one matches none of them.
      List("","needle","quixotic").foreach { text =>
        val result=s.search.search("a",SearchQuery(text,mode,none,100,0),scope(small),Option.when(mode!=SearchMode.Lexical)(east),ReadBudget.unrestricted)
        // Semantic and hybrid: every session with a piece in the window is a hit, whatever the text matches (a hybrid
        // that kept only the pieces its text matches would lose the session under "quixotic"). Lexical: the hits of a
        // text are the backend's to define.
        if(text.isEmpty || mode!=SearchMode.Lexical) { assertEquals(ids(result),List(small),s"$mode '$text'"); assertEquals(result.total,1) }
        else assert(ids(result).toSet.subsetOf(Set(small)),s"$mode '$text'")
        if(mode==SearchMode.Semantic) assertEquals(result.hits.head.chunks.map(_.id),List(pieces(1).id),"the nearest piece of the scope represents the session")
      }
    }
    // The bound of a leg holds within a scope: of the 1004 pieces of both sessions the window is the 1000 nearest, all the crowd's.
    val both=s.search.search("a",SearchQuery("",SearchMode.Semantic,none,100,0),scope(small,crowd),Some(east),ReadBudget.unrestricted)
    assertEquals((ids(both),both.total,both.countScope,both.rankingLimit),(List(crowd),1,SearchCountScope.CandidateWindow,Some(SearchPolicy.candidatesPerLeg)))
  }}

  // The stored vectors of a space (docs/drafts/20261205-2200-chronicle-distinct-vectors-spec.md, SV.R9, SV.R15,
  // SV.R24): one for each piece in a space of the form `piece`, one for each distinct text of an owner in one of the
  // form `text`. The cases below state both where the forms differ (ContractStore.form).
  private def meaning(filter: SearchFilter=none): SearchQuery = SearchQuery("",SearchMode.Semantic,filter,100,0)
  private def scored(result: SearchResult): List[(UUID,Double)] = result.hits.map(hit => hit.session.id -> hit.score)
  /** The hits of `found` are the sessions of `expected` in its order, each with its score within a millionth: the
    * stores compute a cosine in other arithmetic. */
  private def assertScored(found: SearchResult,expected: List[(UUID,Double)],clue: String): Unit = {
    assertEquals(ids(found),expected.map(_._1),clue); assertEquals(found.total,expected.size,clue)
    scored(found).zip(expected).foreach { case ((session,score),(_,wanted)) => assert(math.abs(score-wanted)<1e-6,s"$clue: the score of $session is $score, not $wanted") }
  }
  private def cosine(left: List[Double],right: List[Double]): Double = left.zip(right).map(_*_).sum/math.sqrt(left.map(v => v*v).sum*right.map(v => v*v).sum)
  /** `value` rounded to the nearest number of eleven significant binary digits, a tie to the even one: the nearest
    * 2-byte float of a value between the smallest normal one and 1, written out here and not taken from the server. */
  private def twoBytes(value: Double): Double = if(value==0.0) 0.0 else { val exponent=Math.getExponent(value); Math.scalb(Math.rint(Math.scalb(value,10-exponent)),exponent-10) }
  /** The session order of equal scores: the ids' texts. */
  private def byId(sessions: UUID*): List[UUID] = sessions.toList.sortBy(_.toString)

  on(searched++List(StorePart.StoredForm)*)("N16, SV.R9: two pieces of one text of one owner that were published with two vectors have, in a space of the form text, one vector, the first that was stored for the owner's text, and so one distance; in a space of the form piece each its own") { withStore { s =>
    // Vectors whose direction a 2-byte unit vector holds exactly: a stored one has the accepted one's direction in
    // both forms (of the form text it is the unit vector, A14: 0.5, 0.5, 0 is stored as 0.70703125 twice and 0).
    val (first,second,between)=(List(1.0,0.0,0.0),List(0.0,1.0,0.0),List(0.5,0.5,0.0))
    val diagonal=cosine(between,first)
    val (one,_)=published(s,"a",List("the same text"),List(first))
    val (two,_)=published(s,"a",List("the same text"),List(second))
    val (other,_)=published(s,"a",List("another text"),List(between))
    // One session with both vectors for one text of its own: its pieces are one text too.
    val (both,_)=published(s,"a",List("a third text","a third text"),List(second,first))
    val asked=s.search.search("a",meaning(),Some(second))
    s.form match {
      case SpaceForm.Text =>
        assertEquals(s.textVectors,Set("the same text","another text","a third text").map(text => ("a",StoredVector.key(text))))
        // `two` is ranked by the vector of `one`, at a right angle to the query; both pieces of `both` by its first's.
        assertScored(asked,List(both -> 1.0,other -> diagonal)++byId(one,two).map(_ -> 0.0),"text")
        assertScored(s.search.search("a",meaning(),Some(first)),byId(one,two).map(_ -> 1.0)++List(other -> diagonal,both -> 0.0),"text, the first vector")
      case SpaceForm.Piece =>
        assertEquals(s.textVectors,Set.empty)
        assertScored(asked,byId(two,both).map(_ -> 1.0)++List(other -> diagonal,one -> 0.0),"piece")
    }
    // The exact ranking of a scope has the same vectors.
    val scoped=s.search.search("a",meaning(),SessionScope(List(one,two),Nil),Some(second),ReadBudget.unrestricted)
    assertScored(scoped,if(s.form==SpaceForm.Text) byId(one,two).map(_ -> 0.0) else List(two -> 1.0,one -> 0.0),"under a scope")
  }}

  on(searched++List(StorePart.Accounts,StorePart.StoredForm)*)("N17, SV.R28: a piece is ranked by its own owner's vector of its text: of one text that two owners published privately with two vectors, each owner's piece has that owner's, under a scope and through the index") { withStore { s =>
    val (east,north)=(List(1.0,0.0,0.0),List(0.0,1.0,0.0))
    val (first,_)=published(s,"a",List("a text of two owners"),List(east))
    val (second,_)=published(s,"b",List("a text of two owners"),List(north))
    assertEquals(s.textVectors,if(s.form==SpaceForm.Text) Set("a","b").map(owner => (owner,StoredVector.key("a text of two owners"))) else Set.empty)
    // Owner b asks with owner a's vector: its piece is at a right angle to it, scored 0 and not 1.
    assertScored(s.search.search("b",meaning(),SessionScope(List(second),Nil),Some(east),ReadBudget.unrestricted),List(second -> 0.0),"b under a scope of its session")
    assertScored(s.search.search("b",meaning(),Some(east)),List(second -> 0.0),"b through the index")
    assertScored(s.search.search("b",meaning(),Some(north)),List(second -> 1.0),"b, its own vector")
    assertScored(s.search.search("a",meaning(),Some(east)),List(first -> 1.0),"a through the index")
    assertScored(s.search.search("a",SearchQuery("",SearchMode.Hybrid,none,100,0),Some(north)),List(first -> 1.0/61),"a, hybrid: the one candidate, at rank 1 whatever its distance")
    // After owner a's purge, before the pass that erases a's vector and after it (SV.R17, SV.R20): owner b's piece is
    // ranked by b's vector as before, under a scope and through the index, and owner a finds nothing.
    val both=Set("a","b").map(owner => (owner,StoredVector.key("a text of two owners")))
    s.purge(first)
    def after(clue: String): Unit = {
      assertScored(s.search.search("b",meaning(),SessionScope(List(second),Nil),Some(east),ReadBudget.unrestricted),List(second -> 0.0),s"b under a scope of its session, $clue")
      assertScored(s.search.search("b",meaning(),Some(east)),List(second -> 0.0),s"b through the index, $clue")
      assertScored(s.search.search("b",meaning(),Some(north)),List(second -> 1.0),s"b, its own vector, $clue")
      assertScored(s.search.search("a",meaning(),Some(east)),Nil,s"a, $clue")
    }
    after("after a's purge and before the pass")
    assertEquals(s.textVectors,if(s.form==SpaceForm.Text) both else Set.empty,"a purge erases nothing")
    s.maintenance.deletePurged.unsafeRunSync()
    after("after the pass")
    assertEquals(s.textVectors,if(s.form==SpaceForm.Text) both.filter(_._1=="b") else Set.empty,"the pass erases the purged owner's vector alone")
  }}

  on(searched++List(StorePart.StoredForm)*)("N2, SV.R10: of one text in a session that a reader's search reaches and in one that it does not, only the first's piece is returned and counted: another owner's private session, a session that the reader's filter leaves out, and one outside the reader's scope") { withStore { s =>
    val east=List(1.0,0.0,0.0)
    val (kept,_)=published(s,"a",List("one text in three sessions"),List(east),_.copy(project=Some("kept")))
    val (left,_)=published(s,"a",List("one text in three sessions"),List(east),_.copy(project=Some("left")))
    val (foreign,_)=published(s,"b",List("one text in three sessions"),List(east),_.copy(project=Some("kept")))
    List(SearchMode.Semantic,SearchMode.Hybrid).foreach { mode =>
      def asked(reader: String,filter: SearchFilter,scope: SessionScope): (List[UUID],Int) = { val found=s.search.search(reader,SearchQuery("",mode,filter,100,0),scope,Some(east),ReadBudget.unrestricted); (ids(found),found.total) }
      assertEquals(asked("a",none,SessionScope.none),(byId(kept,left),2),s"$mode: the reader's two sessions, and not the other owner's")
      assertEquals(asked("a",none.copy(project=Some("kept")),SessionScope.none),(List(kept),1),s"$mode: under the reader's filter")
      assertEquals(asked("a",none,SessionScope(List(kept),Nil)),(List(kept),1),s"$mode: under a scope")
      assertEquals(asked("a",none,SessionScope(List(kept,foreign),Nil)),(List(kept),1),s"$mode: a scope that names the other owner's session")
      assertEquals(asked("b",none,SessionScope.none),(List(foreign),1),s"$mode: the other owner")
    }
  }}

  on(searched++List(StorePart.StoredForm)*)("N21, SV.R15: a query's vector with a component of 100,000 is answered as the unit vector of its direction is, and in a space of the form text so is one whose components are all far below the smallest 2-byte float: the scores are those of that unit vector, rounded to 2-byte floats, and the stored vectors; a vector that is not finite or is all zero as 4-byte floats is refused invalid") { withStore { s =>
    // Stored vectors whose direction a 2-byte unit vector holds exactly (A14).
    val stored=List(List(1.0,0.0,0.0),List(0.0,1.0,0.0),List(0.5,0.5,0.0))
    val sessions=stored.zipWithIndex.map((vector,index) => published(s,"a",List(s"a text of its own $index"),List(vector))._1)
    def expected(query: List[Double]): List[(UUID,Double)] = {
      val norm=math.sqrt(query.map(v => v*v).sum); val unit=query.map(_/norm)
      val compared=if(s.form==SpaceForm.Text) unit.map(twoBytes) else unit
      sessions.zip(stored).map((session,vector) => session -> cosine(compared,vector)).sortBy((session,score) => (-score,session.toString))
    }
    val large=List(100000.0,33333.0,0.0)
    // The rounding moves this direction: the scores of the rounded unit vector differ from the unrounded one's by more than the tolerance.
    assert(math.abs(cosine(large.map(_/math.sqrt(large.map(v => v*v).sum)).map(twoBytes),stored(0))-cosine(large,stored(0)))>1e-5)
    assertScored(s.search.search("a",meaning(),Some(large)),expected(large),"a component of 100,000")
    assertScored(s.search.search("a",meaning(),SessionScope(sessions,Nil),Some(large),ReadBudget.unrestricted),expected(large),"a component of 100,000, under a scope")
    if(s.form==SpaceForm.Text) {
      val small=List(1e-30,3e-30,0.0)
      assertScored(s.search.search("a",meaning(),Some(small)),expected(small),"components far below the smallest 2-byte float")
      assertScored(s.search.search("a",meaning(),SessionScope(sessions,Nil),Some(small),ReadBudget.unrestricted),expected(small),"the same under a scope")
    }
    List(List(Double.NaN,0.0,0.0),List(1e39,0.0,0.0),List(Double.PositiveInfinity,0.0,0.0),List(1e-46,0.0,0.0),List(0.0,0.0,0.0),List(1.0,0.0),List(1.0,0.0,0.0,0.0)).foreach { refused =>
      List(SearchMode.Semantic,SearchMode.Hybrid).foreach { mode =>
        val error=intercept[DomainError](s.search.search("a",SearchQuery("",mode,none,100,0),Some(refused)))
        assertEquals((error.code,error.detail),("invalid","invalid search vector dimension/value"),s"$mode $refused")
      }
    }
  }}

  manifest.foreach { leg =>
    import ponygirls.retrieval.{DescriptionSpec,DescriptionTarget,ManifestAuthority,ManifestDescription,ManifestMode,ManifestVectorForm,StagePart,StageProgress,StageSpec}
    import ponygirls.retrieval.lexical.LexicalRule
    import scala.concurrent.duration.*
    import ManifestSearchAdapter.Piece

    if(leg eq ManifestSearchAdapter.Memory) test("an existing reader follows a same-width embedding-space start") { withStore { s =>
      val (id,_)=published(s,"a",List("old needle"),List(east))
      val index=s.search
      val modes=List(SearchMode.Semantic,SearchMode.Hybrid)
      def semantic(mode: SearchMode): SearchResult = index.search("a",SearchQuery("",mode,none,10,0),Some(east))
      modes.foreach(mode => assertEquals(ids(semantic(mode)),List(id)))
      val next=s.config.copy(embedding=s.config.embedding.copy(revision="same-width-new-space"))
      val process=new Store(s.under(next))
      val waiting=claim(process,"a")
      assertEquals(waiting.sessionId,id)
      process.archive.fail(waiting,"annotation-decision-unmatched",IndexingStage.Annotation)
      assertEquals(index.embeddingProgress("a"),EmbeddingProgress(0,0,1))
      assertEquals(ids(index.search("a",lexical("old"),None)),List(id))
      modes.foreach(mode => assertEquals(semantic(mode).total,0))
      val request=Fixtures.snapshot().copy(source=s.headSnapshot("a",id).source,expectedRevision=1)
      process.archive.ingest("a",ManifestSearchAdapter.namedPieces(request,List("new needle")))
      val taken=claim(process,"a")
      assert(process.archive.publish(taken,ManifestSearchAdapter.chunks(taken,List(Piece("new needle",Nil,east)))))
      modes.foreach(mode => assertEquals(semantic(mode).hits.map(h => (h.session.view.revision,h.chunks.head.text)),List((2,"new needle"))))
    }}

    test("a change of annotation profile alone retains both semantic windows") { withStore { s =>
      val (id,_)=published(s,"a",List("needle"),List(east))
      val next=s.config.copy(annotation=s.config.annotation.copy(model="same-space-new-annotation"))
      val process=new Store(s.under(next))
      assertEquals(process.search.embeddingProgress("a"),EmbeddingProgress(1,0,0))
      List(SearchMode.Semantic,SearchMode.Hybrid).foreach { mode =>
        val result=process.search.search("a",SearchQuery("",mode,none,10,0),Some(east))
        assertEquals((ids(result),result.total),(List(id),1))
      }
    }}

    test("a reader key that cannot name an account sees the ordinary empty corpus and charges") { withStore { s =>
      published(s,"a",List("needle"),List(east),_.copy(tags=List("tag")))
      def effects(read: ReadBudget => Any): (Any,List[Long]) = {
        val charges=ListBuffer.empty[Long]
        (read(recording(charges)),charges.toList)
      }
      assertEquals(effects(s.search.search("",lexical("needle"),None,_)),effects(s.search.search("missing",lexical("needle"),None,_)))
      assertEquals(effects(s.search.facets("",none,_)),effects(s.search.facets("missing",none,_)))
      assertEquals(effects(s.search.tags("",tagQuery("",None,10),_)),effects(s.search.tags("missing",tagQuery("",None,10),_)))
      val invalid=none.copy(tags=List(""))
      assertEquals(intercept[DomainError](s.search.facets("",invalid)).code,"invalid")
      assertEquals(intercept[DomainError](s.search.search("",meaning(invalid),Some(east))).code,"unauthorized")
    }}

    test("a replacement leaves the ranked publication whole, and only the next read sees the new pin") { withStore { s =>
      val initial="running through the old garden"
      val updated="waiting at the new station"
      val (id,old)=published(s,"a",List(initial),List(east))
      val oldView=s.archive.session("a",id).view
      val request=Fixtures.snapshot().copy(source=s.headSnapshot("a",id).source,expectedRevision=1)
      s.archive.ingest("a",ManifestSearchAdapter.namedPieces(request,List(updated)))
      val taken=claim(s,"a")
      val next=ManifestSearchAdapter.chunks(taken,List(Piece(updated,List("new"),east)))
      def replace(): Unit = assert(s.archive.publish(taken,next))
      var ran=false
      var writer=Option.empty[Arrival[Unit]]
      val budget=ReadBudget.admitted(new ReadAdmission {
        def consume(n: Long): Unit = if(!ran) {
          ran=true
          if(adapter.refusesNestedSearchWrite) writer=Some(s.arriving(replace())) else replace()
        }
      })
      val answer=s.search.search("a",lexical("garden"),None,budget)
      writer.foreach(_.outcome)
      assert(ran)
      assertEquals(answer.hits.map(h => (h.session.view,h.chunks.head.id,h.chunks.head.text)),List((oldView,old.head.id,initial)))
      assertEquals(s.search.search("a",lexical("garden"),None).total,0)
      val newView=s.archive.session("a",id).view
      assertNotEquals(newView,oldView)
      assertEquals(s.search.search("a",lexical("station"),None).hits.map(h => (h.session.view,h.chunks.head.id,h.chunks.head.text)),
        List((newView,next.head.chunk.id,updated)))
    }}

    test("a ranked installation that Chronicle did not switch refuses the whole page") { withStore { s =>
      val (changed,_)=published(s,"a",List("needle changed"),List(east))
      val (untouched,_)=published(s,"a",List("needle unchanged"),List(east))
      val generation=s.archive.session("a",changed).view.generationId.get
      val form=if(s.form==SpaceForm.Text) ManifestVectorForm.Float16 else ManifestVectorForm.Float32
      leg.units(s.underlying).write { (_,pieces,_) =>
        val id=changed.toString
        val before=pieces.manifestHead(id)
        val version=s"$generation.disagreement"
        val owners=Set("a")
        val authority=ManifestAuthority("test disagreement",None)
        val incarnation=pieces.incarnation(id)
        val head=ManifestDescription(Vector.empty,Set.empty,true,false,None)
        val description=pieces.beginDescription(DescriptionSpec(id,incarnation,DescriptionTarget.Install(version,before,owners),
          UUID.randomUUID().toString,head,0))
        val input=SessionProjection.pieceChunk(Chunk(UUID.randomUUID(),changed,"needle changed","test",Nil,Nil,0.0))
        val vector=Some(east)
        val progress=StageProgress.append(StageProgress.Empty,input,vector)
        val stage=pieces.beginStage(StageSpec(id,incarnation,version,before,authority,LexicalRule.id,
          ManifestMode.Vectors(SearchUnits.profile(s.catalog.preferred),form),1,description,owners,Some("a"),None,progress.digest,None))(Some(authority))
        pieces.stagePart(stage,StagePart.Chunks(0,Vector(input),Vector(vector)))(Some(authority))
        assert(pieces.sealStage(stage,progress,0)(Some(authority)).sealedVersion)
        pieces.installStage(stage)(Some(authority)); ()
      }
      assertEquals(ids(s.search.search("a",lexical("needle"),scope(untouched),None,ReadBudget.unrestricted)),List(untouched))
      assertEquals(intercept[DomainError](s.search.search("a",lexical("needle"),None)).code,"projection")
    }}

    val shortIndexDeadline = leg.shortIndexDeadline

    // Successes of these cases are observed under the ordinary configured deadline (`leg.searchIndex`, `leg.probe`): the
    // short deadline bounds only the operation that is held on purpose until it expires. On memory, MongoDB and ClickHouse
    // the held tag read's clock starts with the read, so its work up to the first charge also runs under the short one.
    // No ranked expiry case on memory: the deadline lives inside the index's in-process rank, which we cannot hold.
    test("a short rank deadline answers an unblocked page") { withStore { s =>
      val (id,_)=published(s,"a",List("needle"),List(east))
      val index=leg.searchIndex(s.underlying)
      assertEquals(ids(index.search("a",lexical("needle"),None)),List(id))
    }}

    if(leg eq ManifestSearchAdapter.Postgres) test("a locked PostgreSQL rank expires without a page") { withStore { s =>
      val (id,_)=published(s,"a",List("needle"),List(east))
      assertEquals(ids(leg.searchIndex(s.underlying).search("a",lexical("needle"),None)),List(id))
      val held=leg.index(s.underlying,shortIndexDeadline)
      ManifestSearchAdapter.Postgres.withIndexLocked(s.underlying) {
        val began=System.nanoTime()
        val (error,ended)=try {
          held.search("a",lexical("needle"),None)
          fail("a rank blocked by the index lock returned a page")
        } catch { case e: DomainError => (e,System.nanoTime()) }
        assertEquals(error.code,"unavailable")
        assert(ended-began>=shortIndexDeadline.toNanos,"rank returned before its deadline")
      }
    }}

    test("a held admitted tag selection expires without fetching values") { withStore { s =>
      published(s,"a",List("needle"),List(east),_.copy(tags=List("tag")))
      val query=tagQuery("",None,10)
      leg.probeWithin(s.underlying,shortIndexDeadline) { (index,fetches) =>
        def read(budget: ReadBudget): List[Facet] = index.tags("a",query,budget)
        val error=if(leg eq ManifestSearchAdapter.Postgres) {
          ManifestSearchAdapter.Postgres.withIndexLocked(s.underlying) { intercept[DomainError](read(recording(ListBuffer.empty))) }
        } else {
          import java.util.concurrent.{CountDownLatch,TimeUnit}
          val charged=new CountDownLatch(1)
          val release=new CountDownLatch(1)
          val held=ReadBudget.admitted(new ReadAdmission {
            def consume(bytes: Long): Unit = {
              charged.countDown()
              // Let go by the case after the deadline; this bound only ends a case whose own release never came.
              Check(release.await(UploadHooks.patience.toNanos+shortIndexDeadline.toNanos,TimeUnit.NANOSECONDS),"test","tag selection was not released")
            }
          })
          val (_,reader)=UploadHooks.started("manifest-tag-deadline")(read(held))
          try {
            // Either the charge was reached or the reader ended without it: then its own outcome is the failure.
            UploadHooks.await(charged.getCount==0 || reader.isDone)
            if(charged.getCount>0) {
              if(reader.isDone) UploadHooks.outcome(reader)
              fail("tag selection did not reach admission")
            }
            val observed=System.nanoTime()
            while(System.nanoTime()-observed<shortIndexDeadline.toNanos) Thread.onSpinWait()
          } catch { case failure: Throwable =>
            // Both participants are let go and observed: the reader's own outcome is kept beside the failure.
            release.countDown()
            scala.util.Try(UploadHooks.outcome(reader)).failed.filter(_ ne failure).foreach(failure.addSuppressed)
            throw failure
          }
          release.countDown()
          intercept[DomainError](UploadHooks.outcome(reader))
        }
        assertEquals(error.code,"unavailable")
        assertEquals(fetches(),Nil)
      }
      leg.probe(s.underlying) { (index,fetches) =>
        assertEquals(index.tags("a",query,recording(ListBuffer.empty)),List(Facet("tag",1)))
        assert(fetches().contains("values"))
      }
    }}

    test("a refused admission fetches neither descriptions and chunks nor facet values") { withStore { s =>
      published(s,"a",List("needle"),List(east),_.copy(tags=List("test")))
      leg.probe(s.underlying) { (index,fetches) =>
        def refusal(at: Int): ReadBudget = ReadBudget.admitted(new ReadAdmission {
          private var charges=0
          def consume(bytes: Long): Unit = { charges+=1; if(charges==at) throw DomainError("read-budget","refused selection") }
        })
        assertEquals(intercept[DomainError](index.search("a",lexical("needle"),None,refusal(3))).code,"read-budget")
        assertEquals(fetches(),Nil)
        assertEquals(intercept[DomainError](index.facets("a",none,SessionScope.none,refusal(1))).code,"read-budget")
        assertEquals(fetches(),Nil)
        assertEquals(index.search("a",lexical("needle"),None).total,1)
        assert(fetches().exists(_.contains("description"))); assert(fetches().exists(_.contains("chunk")))
        assertEquals(index.facets("a",none,SessionScope.none,recording(ListBuffer.empty)).tags,List(Facet("test",1)))
        assert(fetches().contains("values"))
      }
    }}

    test("a not-indexable publication is absent until the next fitting switch") { withStore { s =>
      val (id,_)=published(s,"a",List("first"),List(east),_.copy(tags=List("first")))
      def replace(revision: Int,tags: List[String],words: List[String]): (Claim,List[IndexedChunk]) = {
        val original=Fixtures.snapshot()
        val next=original.copy(source=s.headSnapshot("a",id).source,expectedRevision=revision,metadata=original.metadata.copy(tags=tags))
        s.archive.ingest("a",ManifestSearchAdapter.namedPieces(next,words))
        val taken=claim(s,"a")
        (taken,ManifestSearchAdapter.chunks(taken,words.map(Piece(_,Nil,east))))
      }
      val (oversize,big)=replace(1,List("absent"),List("oversize one","oversize two"))
      assert(leg.publishWithLimit(s.underlying,oversize,big,1))
      assertEquals(s.archive.session("a",id).view.revision,2)
      reads(s,"a",none).foreach { (name,run) =>
        val empty=name match { case "facets" => FacetsResult(Nil,Nil,Nil); case "tags" => Nil; case _ => (Set.empty[UUID],0) }
        assertEquals(run(),empty,name)
      }
      val (fits,one)=replace(2,List("returns"),List("fitting"))
      assert(s.archive.publish(fits,one))
      assertEquals(s.search.search("a",lexical("fitting"),None).hits.map(_.session.view.revision),List(3))
      assertEquals(s.search.facets("a",none).tags,List(Facet("returns",1)))
      assertEquals(s.search.tags("a",tagQuery("",None,10)),List(Facet("returns",1)))
    }}

    test("the next read loses a shared publication on membership removal and owner disabling") { withStore { s =>
      val (id,_)=published(s,"a",List("needle"),List(east),_.copy(tags=List("shared")))
      def visible(): Unit = {
        assertEquals(ids(s.search.search("b",lexical("needle"),None)),List(id))
        assertEquals(s.search.facets("b",none).tags,List(Facet("shared",1)))
        assertEquals(s.search.tags("b",tagQuery("",None,10)),List(Facet("shared",1)))
      }
      def absent(): Unit = {
        assertEquals(s.search.search("b",lexical("needle"),None).total,0)
        assertEquals(s.search.facets("b",none).tags,Nil)
        assertEquals(s.search.tags("b",tagQuery("",None,10)),Nil)
      }
      s.share("a","b"); visible()
      s.revokeSharing("a","b"); absent()
      s.share("a","b"); visible()
      s.disable("a"); absent()
    }}

    test("the pieces word rule stems and interprets phrase, or and minus") { withStore { s =>
      val (stem,_)=published(s,"a",List("running in the park"),List(east))
      val (phrase,_)=published(s,"a",List("blue sky"),List(east))
      published(s,"a",List("blue wide sky"),List(east))
      val (minus,_)=published(s,"a",List("running with scissors"),List(east))
      assertEquals(ids(s.search.search("a",lexical("runs"),None)).toSet,Set(stem,minus))
      assertEquals(ids(s.search.search("a",lexical("\"blue sky\" or running -scissors"),None)).toSet,Set(stem,phrase))
    }}

    if(leg eq ManifestSearchAdapter.Postgres) test("paired PostgreSQL calls return the same single session in each mode") { withStore { s =>
      val (id,_)=published(s,"a",List("needle"),List(east))
      ManifestSearchAdapter.Postgres.trace(s.underlying) { (archive,trace) =>
        val indexes=List("legacy" -> new PostgresSearch(archive.db,archive,s.config),
          "manifest" -> new PostgresManifestSearch(archive,SearchDoor.SharedIndex(ManifestSearchAdapter.contractDeadline,SearchDoor.Scan.Exact),ManifestSearchAdapter.clock))
        for(mode <- SearchMode.all; (label,index) <- indexes) {
          val before=trace.observations.size
          val answer=index.search("a",SearchQuery("needle",mode,none,10,0),Option.when(mode!=SearchMode.Lexical)(east))
          assertEquals(ids(answer),List(id))
          val statements=trace.observations.drop(before).count {
            case SourceEvent.Statement(_,sql) => sql!=Fixtures.runtimeSetupSql
            case _ => false
          }
          println(s"SEARCH STATEMENTS $label $mode $statements")
        }
      }
    }}
  }

  /** A window holds 64 messages of one fragment each (ProblemPassages.maximumWindowFragments) and a publication carries the windows that
    * precede its parent's last. Each passage here is one message and closes the one before it, so a carried window's pieces keep their
    * metadata and are the parent's. Revision 1 has two windows, revision 2 appends two passages and its child carries the first window;
    * revision 3 appends one and its child carries the first two. A word of each window and of each appended passage is found by the
    * shared search after each carry; a replacement then leaves none of the carried windows' words. */
  on(searched*)("after a carried first window the shared search finds the session by a word of the carried window and by a word of the appended passage") { withStore { s =>
    final class Notes extends ScriptedAnnotator {
      def annotate(owner: String,window: ProblemPassages.Window,previous: Option[ProblemPassages.Carry]): cats.effect.IO[ProblemPassages.Decision] = cats.effect.IO {
        var open=previous.nonEmpty
        val decision=ProblemPassages.Decision(window.fragments.zipWithIndex.map { (fragment,i) =>
          val (start,end)=(ProblemPassages.Point(i,0),ProblemPassages.Point(i+1,0))
          val label=fragment.messageId.dropWhile(_!='-').drop(1)
          if(fragment.messageId.head=='c') ProblemPassages.Part.context(start,end) else {
            val continued=open && (fragment.messageId.head!='n' || fragment.byteStart>0)
            open=true
            ProblemPassages.Part(start,end,continued,label,List(label))
          }
        })
        ProblemPassages.validate(window,previous.nonEmpty,decision)
        decision
      }
    }
    object Model extends Embedder {
      def documents(owner: String,text: List[String]): cats.effect.IO[List[List[Double]]] = cats.effect.IO.pure(text.map(_ => east))
      def query(owner: String,text: String): cats.effect.IO[List[Double]] = cats.effect.IO.pure(east)
    }
    val cuts=ListBuffer.empty[Option[Int]]
    val archive=new ForwardingArchive(s.archive) {
      override def publishProblems(claim: Claim,rows: ProblemRows): Boolean = { cuts+=rows.parent.map(_.cut.window); super.publishProblems(claim,rows) }
    }
    def publish(): Unit = { val worker=ModelFixtures.worker(archive,new Notes,Model,s.config,logstage.IzLogger()); while(worker.once.unsafeRunSync()) () }
    val window=ProblemPassages.maximumWindowFragments
    def filler(from: Int,until: Int): List[Message] = (from until until).map(i => PublicationFixtures.message(s"c$i",i,s"context $i")).toList
    def passage(position: Int,word: String): Message = PublicationFixtures.message(s"n$position-$word",position,s"$word passage")
    val firstWindow=PublicationFixtures.message("n0-quokka",0,"quokka passage")::filler(1,window)
    val revision1=firstWindow:+passage(window,"narwhal")
    val revision2=revision1++filler(window+1,2*window+1)++List(passage(2*window+1,"ibis"))
    val revision3=revision2:+passage(2*window+2,"zebra")
    val first=PublicationFixtures.request(revision1)
    val session=s.archive.ingest("a",first).sessionId
    def found(word: String): List[SearchHit] = s.search.search("a",lexical(word),None).hits
    def grow(values: List[Message],previous: Int): Unit = { s.archive.ingest("a",PublicationFixtures.request(values,Some(first.source),previous)); publish() }
    publish()
    assertEquals(List("quokka","narwhal").map(word => found(word).map(_.session.id)),List(List(session),List(session)))
    grow(revision2,1)
    assertEquals(s.archive.session("a",session).view.revision,2)
    assertEquals(List("quokka","narwhal","ibis").map(word => found(word).map(_.session.id)),List.fill(3)(List(session)))
    assertEquals(cuts.toList,List(None,Some(1)),"the second revision continues the first and carries its first window")
    grow(revision3,2)
    assertEquals(s.archive.session("a",session).view.revision,3)
    assertEquals(List("quokka","narwhal","ibis","zebra").map(word => found(word).map(_.session.id)),List.fill(4)(List(session)))
    assertEquals(cuts.toList,List(None,Some(1),Some(2)),"the third revision carries the first two windows")
    grow(List(PublicationFixtures.message("n0-ibex",0,"ibex passage")),3)
    assertEquals(s.archive.session("a",session).view.revision,4)
    assertEquals(List("quokka","narwhal","ibis","zebra","ibex").map(word => found(word).map(_.session.id)),List(Nil,Nil,Nil,Nil,List(session)))
  }}

}
final class SearchIndexDummyTest extends SearchIndexContract(MemoryAdapter)
final class SearchIndexPostgresTest extends SearchIndexContract(PostgresAdapter)
final class SearchIndexClickHouseTest extends SearchIndexContract(chronicle.storage.clickhouse.ClickHouseAdapter)
/** The contract on stores whose spaces are of the form `text`
  * (docs/drafts/20261205-2200-chronicle-distinct-vectors-spec.md, SV.R24, SV.R26): until a start registers a space in
  * that form, the fixtures plant it. */
final class SearchIndexDummyPieceTest extends SearchIndexContract(new MemoryFormAdapter(SpaceForm.Piece))
final class SearchIndexPostgresPieceTest extends SearchIndexContract(new PostgresFormAdapter(SpaceForm.Piece))
