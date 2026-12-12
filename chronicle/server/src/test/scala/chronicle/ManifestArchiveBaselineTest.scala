package chronicle

import chronicle.api.*
import java.time.Instant
import java.util.UUID
import scala.concurrent.duration.*

abstract class ManifestArchiveBaselineCases extends munit.FunSuite {
  import ManifestArchiveBaselineFixtures.*
  import ManifestArchiveBaselineRunner.*
  import ManifestArchiveInterfaces.Surface
  import Surface.{Cards,Table}

  override val munitTimeout = 2.minutes
  protected def backend(run: Backend => Unit): Unit
  protected def door(store: Backend): Request = legacy(store.index)
  protected def scenarioRun(name: String)(run: (Corpus,Driver) => Unit): Unit = backend { store =>
    val corpus = new Corpus(store)
    val drive = new Driver(name,store,corpus,door,Door.Legacy,_ => ())
    try run(corpus,drive) finally drive.fixture()
  }

  protected def unchangedRun[A](name: String,plant: Corpus => A)(run: (A,Driver) => Unit): Unit =
    scenarioRun(name)((corpus,drive) => run(plant(corpus),drive))

  private val both = List(Table,Cards)
  private val start = Instant.parse(epoch)
  private def dated(days: Int): Option[String] = Some(start.plusSeconds(days*86400L).toString)
  private val headOnly = ContentView(1,None)

  private def scenario(name: String)(run: (Corpus,Driver) => Unit): Unit = test(name) { scenarioRun(name)(run) }
  private def unchanged[A](name: String)(plant: Corpus => A)(run: (A,Driver) => Unit): Unit =
    test(name) { unchangedRun(name,plant)(run) }
  private def column(expression: String,sort: ArchiveSort=ArchiveSort.Title,direction: SortDirection=SortDirection.Asc,
      limit: Int=10): ArchiveQuery = ArchiveQuery(expression,sort,direction,None,limit,false)
  private def ranked(expression: String,limit: Int=10): ArchiveQuery =
    ArchiveQuery(expression,ArchiveSort.LastTimestamp,SortDirection.Desc,None,limit,true)
  private def ok(o: Observation): ArchiveSearchResult = o.answer.fold(error => fail(s"unexpected refusal: ${error.code}"),identity)
  private def refusedWith(o: Observation,code: String): Unit = assertEquals(o.answer.left.toOption.map(_.code),Some(code))
  private def ids(answer: ArchiveSearchResult): List[UUID] = answer.page.rows.map(_.head.id)
  private def row(answer: ArchiveSearchResult,p: Plant): ArchiveRow = answer.page.rows.find(_.head.id==p.id).getOrElse(fail(s"missing ${p.role}"))
  private def places(answer: ArchiveSearchResult,p: Plant): List[ArchiveSourceMatch] =
    answer.evidence.find(_.sessionId==p.id).getOrElse(fail(s"no evidence entry for ${p.role}")).matches
  private def exact(answer: ArchiveSearchResult,expected: List[Plant]): Unit = {
    assertEquals(ids(answer),expected.map(_.id))
    assertEquals(answer.page.total,expected.size.toLong)
    assertEquals(answer.page.nextCursor,None)
  }
  private def members(answer: ArchiveSearchResult,expected: Plant*): Unit = {
    assertEquals(ids(answer).toSet,expected.map(_.id).toSet)
    assertEquals(ids(answer).size,expected.size)
    assertEquals(answer.page.total,expected.size.toLong)
    assertEquals(answer.page.nextCursor,None)
  }
  private def walk(d: Driver,label: String,surface: Surface,q: ArchiveQuery,expected: List[Plant]): List[ArchiveRow] = {
    var next = Option.empty[String]
    expected.grouped(q.limit).zipWithIndex.flatMap { (wanted,i) =>
      val answer = ok(d(s"$label-${i+1}",surface,q.copy(cursor=next)))
      assertEquals(ids(answer),wanted.map(_.id))
      assertEquals(answer.page.total,expected.size.toLong)
      next = answer.page.nextCursor
      assertEquals(next.nonEmpty,(i+1)*q.limit<expected.size)
      answer.page.rows
    }.toList
  }
  private def literal(view: ContentView,message: String,from: Int,to: Int,operand: String): ArchiveSourceMatch =
    ArchiveSourceMatch(view,Span(message,from,to),ArchiveMatchKind.Literal,operand,None)
  private def semantic(view: ContentView,message: String,text: String,operand: String): ArchiveSourceMatch =
    ArchiveSourceMatch(view,Span(message,0,ManifestArchiveBaselineTraffic.bytes(text).toInt),ArchiveMatchKind.Semantic,operand,Some(summary))

  unchanged("raw: eight Project seeks with visible, shared, off, tied and missing heads") { c =>
    val published = c.publish("indexed-own","Archive copy",List(Note("durable transcript")),project="k-03")
    val shared = c.publish("indexed-shared","Shared archive",List(Note("readable transcript")),project="k-02",owner="b")
    c.share("b","a")
    c.consent("b",false)
    val off = c.head("off-new","No index job",None,owner="b")
    val missing = c.head("missing-own","No project",None)
    val raw = List.tabulate(20)(i => c.head(s"raw-$i",s"Draft $i",Some(f"k-${i/4}%02d")))
    c.head("hidden","Not shared",Some("k-00"),owner="c")
    c.head("archived","Out of predicate",Some("k-00"),tags=List("archived"))
    c.head("branch-other","Wrong branch",Some("k-00"),branch="topic")
    (published,shared,off,missing,raw)
  } { case ((published,shared,off,missing,raw),d) =>
    val groups = (raw++List(published,shared)).groupBy(_.request.metadata.project.get).toList.sortBy(_._1).map(_._2.sortBy(_.id.toString))
    for(direction <- List(SortDirection.Asc,SortDirection.Desc)) {
      val expected = (if(direction==SortDirection.Asc) groups else groups.reverse).flatten ++ List(off,missing).sortBy(_.id.toString)
      val rows = walk(d,s"project-$direction",Table,column("branch:main AND NOT tag:archived",ArchiveSort.Project,direction,3),expected)
      assertEquals(rows.find(_.head.id==published.id).flatMap(_.publishedView),published.published)
      for(p <- List(shared,off,missing)) {
        val raw = rows.find(_.head.id==p.id).get
        assertEquals((raw.head.view,raw.publishedView,raw.matchedView),(p.head,None,None))
      }
    }
  }

  scenario("raw: a parked Running job and an adjacent nanosecond interval") { (c,d) =>
    val parked = c.head("parked","In flight",texts=List("one message"),owner="b")
    c.share("b","a")
    val taken = c.claim(c.backend,"b").getOrElse(fail("no fixture claim"))
    assertEquals(taken.sessionId,parked.id)
    assert(c.backend.archive.progress(taken,1,2))
    val running = ok(d("held",Table,column("status:running")))
    exact(running,List(parked))
    assertEquals(row(running,parked).headJob.map(j => (j.state,j.completedWindows)),Some((JobState.Running,1)))
    c.consent("b",false)
    for(surface <- both) {
      val answer = ok(d("parked",surface,column("status:queued")))
      exact(answer,List(parked))
      assertEquals(row(answer,parked).headJob.map(j => (j.state,j.attempts,j.completedWindows,j.totalWindows)),Some((JobState.Queued,0,0,None)))
    }
    val nano = start.plusNanos(1).toString
    val upper = start.plusNanos(2).toString
    val on = c.head("at-lower","Exactly included",texts=List("lower"),time=Some(nano))
    c.head("at-upper","Exactly excluded",texts=List("upper"),time=Some(upper))
    c.head("timeless","No time",time=None)
    for(surface <- both) {
      val result = ok(d("half-open",surface,column(s"after:$nano before:$upper")))
      exact(result,List(on)); assertEquals(row(result,on).lastTimestamp,Some(nano))
    }
  }

  scenario("tags: page projection versus whole-tag predicates and Tags order, before and after consent") { (c,d) =>
    val rawTags = List("zulu","kiwi-00","Kiwi-00","kiwi-05")
    val generated = (1 to 37).reverse.map(i => f"kiwi-$i%02d").toList.grouped(13).toList
    val long = c.publish("over-display","A ledger",generated.zipWithIndex.map((tags,i) => Note(s"copper account $i",tags=tags)),owner="b",tags=rawTags)
    val apple = c.head("first-tag","B ledger",tags=List("apple"))
    val middle = c.head("middle-tag","C ledger",tags=List("kiwi-15"))
    val missing = c.head("untagged","Z ledger")
    val wide = List.tabulate(48)(i => c.head(s"wide-$i",f"D ledger $i%02d",tags=List(f"mint-$i%02d","retained")))
    c.share("b","a")
    val shown = List("Kiwi-00","kiwi-00")++(1 to 30).map(i => f"kiwi-$i%02d")
    val title = ok(d("title-page",Table,column("",limit=2)))
    val tags = ok(d("tags-page",Table,column("",ArchiveSort.Tags,limit=2)))
    assertEquals((ids(title),ids(tags)),(List(long.id,apple.id),List(apple.id,long.id)))
    assertEquals((title.page.total,tags.page.total),(52L,52L))
    assertEquals((row(title,long).tags,row(tags,long).tags),(shown,shown))
    for(surface <- both) {
      val matchTag = ok(d("past-cap",surface,column("tag:kiwi-37")))
      exact(matchTag,List(long)); assertEquals(row(matchTag,long).tags,shown)
      assertEquals(row(matchTag,long).head.metadata.tags,rawTags)
      walk(d,"tag-complement",surface,column("NOT tag:kiwi-37"),List(apple,middle)++wide:+missing)
      exact(ok(d("tag-and-text",surface,ranked("tag:kiwi-37 AND copper"))),List(long))
    }
    c.consent("b",false)
    for(surface <- both) {
      exact(ok(d("no-generated-tag",surface,column("tag:kiwi-37"))),Nil)
      val raw = ok(d("raw-tag-remains",surface,column("tag:zulu")))
      exact(raw,List(long))
      assertEquals((row(raw,long).tags,row(raw,long).publishedView),(List("Kiwi-00","kiwi-00","kiwi-05","zulu"),None))
    }
  }

  unchanged("routes: pieces and values, fallback formula, and independent field and ACL cuts") { c =>
    // Two honest publications, each alone fills a 1,000-piece production window; the hidden cohort is closer still.
    val pressure = SearchPolicy.candidatesPerLeg+1
    def fill(role: String,owner: String,project: String,firstAngle: Double,veto: Boolean): Plant =
      c.publish(role,s"$role ledger",List.tabulate(pressure) { i =>
        val suffix = if(veto && i<pressure-1) " blackout" else ""
        Note(s"$role entry $i$suffix",angle(firstAngle+i*0.000001))
      },project,owner)
    val privateWindow = fill("hidden-window","c","rare",0.002,false)
    val window = fill("public-window","a","x",0.02,true)
    val together = c.publish("one-piece","Paired elements",List(Note("雪 copper and zinc",far)))
    val split = c.publish("split-pieces","Separate elements",List(Note("copper pipe",far),Note("zinc plate",far)))
    val x = c.publish("project-x","Entry X",List(Note("isolated entry x",angle(0.3))),"x",time=dated(4))
    val y = c.publish("project-y-first","Entry Y1",List(Note("isolated entry y1",angle(0.4))),"y",time=dated(3))
    val y2 = c.publish("project-y-second","Entry Y2",List(Note("isolated entry y2",angle(0.5))),"y",time=dated(2))
    val rare = c.publish("rare-distant","Rare report",List(Note("isolated rare entry",angle(0.9))),"rare")
    val sameValue = c.head("one-value","copper zinc almanac")
    val splitValue = c.head("split-values","copper",Some("zinc"))
    c.head("veto-only","zinc memorandum")
    val off = c.head("off-raw","copper zinc draft",Some("x"),owner="b")
    c.share("b","a"); c.consent("b",false)
    (privateWindow,window,together,split,x,y,y2,rare,sameValue,splitValue,off)
  } { case ((privateWindow,window,together,split,x,y,y2,rare,sameValue,splitValue,off),d) =>
    for(surface <- both) {
      val unfiltered = ok(d("acl-before-cut",surface,ranked("mode:semantic needle")))
      exact(unfiltered,List(window))
      assert(!ids(unfiltered).contains(privateWindow.id))
      val selected = ok(d("field-before-cut",surface,ranked("mode:semantic project:rare needle")))
      exact(selected,List(rare))
      assertEquals(row(selected,rare).matchedView,rare.published)
      assertEquals(selected.page.textScope,ArchiveTextScope.BoundedCandidateSets)
      if(surface==Cards) assertEquals(places(selected,rare),List(semantic(rare.published.get,"m0","isolated rare entry","needle")))
    }
    // Only the far edge of x's full window lacks the veto word. Exclusions must not pull it into the cut.
    val edge = window.request.messages.last
    val edgeVector: Vectors = _ => Some(angle(0.022))
    for(mode <- List("hybrid","semantic")) {
      val query = ranked(s"mode:$mode project:x compass NOT blackout")
      exact(ok(d("window-exclusion-without-refill",Cards,query)),Nil)
      val edgeFirst = ok(d("window-exclusion-edge-control",Cards,query,vectors=edgeVector))
      exact(edgeFirst,List(window))
      assertEquals(row(edgeFirst,window).matchedView,window.published)
      assertEquals(places(edgeFirst,window),List(semantic(window.published.get,edge.id,edge.text,"compass")))
    }
    // A shared x-or-y cut would fill entirely with the nearer x publication, leaving no y pieces to post-filter.
    val branches = ok(d("clause-local-admission",Cards,ranked("(project:x AND amber) OR (project:y AND basalt)")))
    exact(branches,List(y,window,y2))
    assertEquals(places(branches,window).map(_.operand),List("amber","amber"))
    for((p,text) <- List(y -> "isolated entry y1",y2 -> "isolated entry y2")) {
      assertEquals(row(branches,p).matchedView,p.published)
      assertEquals(places(branches,p),List(semantic(p.published.get,"m0",text,"basalt")))
    }

    for(expression <- List("copper AND zinc","copper zinc")) {
      val sent = d("joined-clause",Cards,ranked(expression))
      assertEquals(sent.lookups,List("copper zinc"))
      val found = ok(sent)
      members(found,window,together,sameValue)
      assertEquals(places(found,together),List(literal(together.published.get,"m0",4,10,"copper zinc")))
      assertEquals((row(found,sameValue).matchedView,places(found,sameValue)),(Some(headOnly),Nil))
    }
    members(ok(d("one-typed-value",Table,ranked("copper zinc"))),window,together,sameValue)
    val list = d("separate-terms",Table,ranked("copper AND zinc"))
    assertEquals(list.lookups,List("copper","zinc"))
    members(ok(list),window,together,split,sameValue,splitValue)
    val fallback = d("textless-alternative",Cards,ranked("(copper AND zinc) OR project:x"))
    assertEquals(fallback.lookups,List("copper","zinc"))
    members(ok(fallback),window,together,split,sameValue,splitValue,x,off)
    val complement = ok(d("not-over-raw-heads",Cards,ranked("(copper AND zinc) OR NOT zinc")))
    members(complement,window,together,split,sameValue,splitValue,x,y,y2,rare,off)
    assertEquals((row(complement,off).matchedView,places(complement,off)),(None,Nil))
  }

  unchanged("routes: expansion and joined-text overflow fall back, all contradictions stay guarded") { c =>
    c.publish("semantic-control","Annotation",List(Note("body")))
  } { (a,d) =>
    val expanded = List("amber","brass","copper","tin","iron","zinc","bronze","nickel","gold")
    val wide = s"(${expanded.take(5).mkString(" OR ")}) AND (${expanded.drop(5).mkString(" OR ")})"
    val left = s"${"a"*512} ${"b"*511}"; val right = s"${"c"*512} ${"d"*511}"
    for((label,expression,texts) <- List(("expansion",wide,expanded),("joined-length",s"$left AND $right",List(left,right)))) {
      val fallback = d(label,Cards,ranked(s"mode:semantic $expression"))
      assertEquals(fallback.lookups,texts)
      exact(ok(fallback),List(a))
    }
    val zero = d("all-contradicted",Cards,ranked("copper AND NOT copper"),vectors=missingVectors)
    assertEquals(zero.lookups,Nil)
    val empty = ok(zero)
    exact(empty,Nil); assertEquals(empty.page.textScope,ArchiveTextScope.BoundedCandidateSets)
    val guarded = d("all-contradicted-unknown-reader",Cards,ranked("copper AND NOT copper"),reader="not-a-user",vectors=missingVectors)
    refusedWith(guarded,"unauthorized"); assertEquals(guarded.lookups,Nil)
  }

  unchanged("merge: Hybrid fallback does not refill the retained semantic places") { c =>
    // Both positive windows have m0 nearest, but only copper has a word match. The farther m1 cannot replace
    // either of the two retained m0 references once they have both been suppressed by the literal witness.
    c.publish("overlapping-witness","Valve record",List(Note("雪 copper valve"),Note("wooden beam",angle(0.5))))
  } { (p,d) =>
    val q = ranked("mode:hybrid ((copper AND zircon) OR project:elsewhere)")
    val result = ok(d("overlap-without-refill",Cards,q))
    exact(result,List(p))
    assertEquals(row(result,p).matchedView,p.published)
    val at = p.published.get
    val word = literal(at,"m0",4,10,"copper")
    assertEquals(places(result,p),List(word))
    // Put the second retained reference on the other message without changing the word witness.
    val vectors: Vectors = text => Some(if(text=="zircon") angle(0.5) else east)
    val mixed = ok(d("fallback-literal-before-semantic",Cards,q,vectors=vectors))
    exact(mixed,List(p))
    assertEquals(row(mixed,p).matchedView,p.published)
    assertEquals(places(mixed,p),List(word,semantic(at,"m1","wooden beam","zircon")))
  }

  unchanged("merge: excluded text and tag pieces are removed in Hybrid and Semantic") { c =>
    val kept = c.publish("excluded-title-only","zinc memo",List(Note("雪 copper valve",angle(0.2))),time=dated(3))
    c.publish("text-excluded","Text veto",List(Note("copper zinc",east)))
    c.publish("tag-excluded","Tag veto",List(Note("copper seal",east,List("zinc"))))
    c.head("metadata-veto","copper memo",Some("zinc"))
    kept
  } { (kept,d) =>
    for(prefix <- List("","mode:semantic ")) {
      val result = ok(d("exclusions",Cards,ranked(s"${prefix}copper NOT zinc")))
      exact(result,List(kept))
      assertEquals((row(result,kept).matchedView,result.evidence.map(_.sessionId)),(kept.published,List(kept.id)))
      val view = kept.published.get
      val proof = if(prefix.isEmpty) literal(view,"m0",4,10,"copper") else semantic(view,"m0","雪 copper valve","copper")
      assertEquals(places(result,kept),List(proof))
    }
  }

  unchanged("merge: OR takes the best piece once; an advanced head cannot rebind the published UTF-8 place") { c =>
    val old = c.publish("ahead","Alloy log",List(Note("雪 copper and zinc",angle(0.9)),Note("an iron gate",angle(0.3)),Note("a tin roof",angle(0.5))))
    val last = c.publish("behind","Door log",List(Note("a wooden door",angle(2.0))))
    val newer = c.advance(old.role,List("replacement head"))
    (old,last,newer)
  } { case ((old,last,newer),d) =>
    val vectors: Vectors = text => Some(if(text=="zinc") angle(1.0) else east)
    val q = ranked("copper OR zinc",1)
    val first = ok(d("merge-first",Cards,q,vectors=vectors))
    assertEquals((ids(first),first.page.total),(List(newer.id),2L))
    val cursor = first.page.nextCursor.getOrElse(fail("one row behind the merged first"))
    val score = decoded(cursor).hcursor.downField("last").downArray.as[String].toOption.get.toDouble
    // Both credits on the best piece are first place in zinc, neither adds any credit from copper.
    assert(math.abs(score-2d/61)<1e-12,s"not the independently planted best score: $score")
    val serving = old.published.get
    val shown = row(first,newer)
    assertEquals((shown.head.view,shown.publishedView,shown.matchedView),(newer.head,Some(serving),Some(serving)))
    assertEquals(places(first,newer),List(literal(serving,"m0",15,19,"zinc"),semantic(serving,"m1","an iron gate","copper")))
    val second = ok(d("merge-seek",Cards,q.copy(cursor=Some(cursor)),vectors=vectors))
    assertEquals((ids(second),second.page.total,second.page.nextCursor),(List(last.id),2L,None))
  }

  unchanged("merge: flat metadata and nearest nonword tie on time, then UUID; no invented places") { c =>
    val nearest = c.publish("nearest","Dock record",List(Note("wooden beam")),time=dated(2))
    val flatWins = c.publish("matching-title-with-piece","harbour plans",List(Note("wooden plank",angle(0.6))),time=dated(1))
    val later = c.head("metadata-newer","harbour inventory",time=dated(3))
    val pair = List(c.head("metadata-tie-a","harbour note",time=dated(2)),c.head("metadata-tie-b","harbour log",time=dated(2)))
    val missing = c.head("metadata-no-time","harbour undated",time=None)
    (nearest,flatWins,later,pair,missing)
  } { case ((nearest,flatWins,later,pair,missing),d) =>
    val expected = later::((nearest::pair).sortBy(_.id.toString)++List(flatWins,missing))
    val found = ok(d("flat-ties",Cards,ranked("harbour")))
    exact(found,expected)
    assertEquals(found.evidence.map(_.sessionId),expected.map(_.id))
    for(p <- (later::pair):+missing) assertEquals((row(found,p).matchedView,places(found,p)),(Some(headOnly),Nil))
    assertEquals(places(found,nearest),List(semantic(nearest.published.get,"m0","wooden beam","harbour")))
    // The rank-two vector adds nothing to the flat score, but the row still names its serving piece.
    assertEquals(row(found,flatWins).matchedView,flatWins.published)
    assertEquals(places(found,flatWins),List(semantic(flatWins.published.get,"m0","wooden plank","harbour")))
    walk(d,"flat-ties-seek",Cards,ranked("harbour",1),expected)
  }

  scenario("merge: earlier-space waiting publication keeps Hybrid word evidence, not semantic reach") { (c,d) =>
    val renewed = c.publish("renewed","Ledger",List(Note("copper bridge")))
    val waiting = c.publish("waiting","Notebook",List(Note("雪 copper kettle")))
    c.publish("earlier-nonword","Gate",List(Note("wooden gate")))
    val config = EmbeddingSpaceCases.space(c.backend.config,"baseline-second-space")
    c.backend.under(config) { second =>
      val request = d.under(second)
      val plants = c.all.map(p => p.id -> p).toMap
      (1 to plants.size).foreach { _ =>
        val taken = c.claim(second,"a").getOrElse(fail("missing queued second-space claim"))
        if(taken.sessionId==renewed.id) c.publishClaim(second,taken,renewed,List(Note("copper bridge")))
        else {
          assert(plants.contains(taken.sessionId))
          second.archive.fail(taken,"annotation-decision-unmatched",IndexingStage.Annotation)
        }
      }
      val republished = c.plant(renewed.role)
      val hybrid = ok(request("earlier-word",Cards,ranked("copper")))
      members(hybrid,republished,waiting)
      assertEquals(row(hybrid,waiting).matchedView,waiting.published)
      assertEquals(places(hybrid,waiting),List(literal(waiting.published.get,"m0",4,10,"copper")))
      exact(ok(request("new-space-semantic",Cards,ranked("mode:semantic copper"))),List(republished))
    }
  }

  unchanged("cursor: twelve cards at ten plus two and rejection before vector lookup") { c =>
    List.tabulate(12) { i =>
      val (theta,days) = if(i>=8 && i<=10) (0.9,if(i==10) 10 else 8) else (0.1*(i+1),i)
      c.publish(s"rank-$i",s"Page entry $i",List(Note(s"wordless passage $i",angle(theta))),time=dated(days))
    }
  } { (sessions,d) =>
    val expected = sessions.take(8)++List(sessions(10))++sessions.slice(8,10).sortBy(_.id.toString):+sessions.last
    val q = ranked("mode:semantic compass")
    val first = ok(d("cards-first",Cards,q))
    assertEquals((ids(first),first.page.total),(expected.take(10).map(_.id),12L))
    val next = first.page.nextCursor.getOrElse(fail("missing cursor after ten cards"))
    val q2 = q.copy(cursor=Some(next))
    val second = ok(d("cards-last",Cards,q2))
    assertEquals((ids(second),second.page.total,second.page.nextCursor),(expected.drop(10).map(_.id),12L,None))
    val wrong = recode(decoded(next).mapObject(_.add("ranking",io.circe.Json.fromString("unrelated-ranker"))))
    val list = ok(d("legacy-list-score",Table,q.copy(limit=1)))
    assertEquals(list.page.total,12L); assertEquals(ids(list).size,1)
    var listNext = list.page.nextCursor
    val listTail = (2 to sessions.size).flatMap { i =>
      assert(listNext.nonEmpty)
      val p = ok(d(s"list-score-seek-$i",Table,q.copy(limit=1,cursor=listNext)))
      assertEquals((p.page.total,p.page.rows.size),(12L,1))
      listNext = p.page.nextCursor
      ids(p)
    }
    assertEquals(listNext,None)
    assertEquals((ids(list)++listTail).sorted,sessions.map(_.id).sorted)
    for((label,surface,reader,query) <- List(
        ("other-reader",Cards,"b",q2),("other-expression",Cards,"a",q2.copy(expression="mode:semantic map")),
        ("other-sort",Cards,"a",q2.copy(sort=ArchiveSort.Title)),("other-direction",Cards,"a",q2.copy(direction=SortDirection.Asc)),
        ("other-ranker",Cards,"a",q2.copy(cursor=Some(wrong))),("clauses-to-table",Table,"a",q2),
        ("clauses-to-fallback",Cards,"a",q2.copy(preferRelevance=false)),
        ("table-to-clauses",Cards,"a",q.copy(cursor=Some(list.page.nextCursor.get))))) {
      val bad = d(label,surface,query,reader=reader,vectors=missingVectors)
      refusedWith(bad,"invalid"); assertEquals(bad.lookups,Nil)
    }
  }

  scenario("cursor: tied Title anchors seek one at a time, transfer columns, then purge conflicts") { (c,d) =>
    val tied = List("alpha","beta","gamma").map(p => c.head(p,"Repeated title")).sortBy(_.id.toString)
    val later = c.head("last","Written later")
    val q = column("",limit=1)
    val walked = walk(d,"title",Table,q,tied:+later)
    val first = ok(d("before-purge",Table,q))
    assertEquals((ids(first),first.page.total),(List(tied.head.id),4L))
    assertEquals(first.page.rows,walked.take(1))
    val replay = q.copy(cursor=Some(first.page.nextCursor.get))
    val transferred = ok(d("column-to-fallback",Cards,replay))
    assertEquals((ids(transferred),transferred.page.total),(List(tied(1).id),4L))
    assertEquals(transferred.page.rows,walked.slice(1,2))
    assertEquals(transferred.evidence,List(ArchiveSearchEvidence(tied(1).id,Nil)))
    c.purge(tied.head)
    for(surface <- both) refusedWith(d("purged-anchor",surface,replay),"conflict")
  }

  scenario("refusals: absent vectors, just-under admission and indexing change during delivery") { (c,d) =>
    import cats.effect.unsafe.implicits.global
    val p = c.publish("admitted","Ledger",List(Note("copper kettle"),Note("iron gate",angle(0.1))))
    val q = ranked("copper OR iron")
    refusedWith(d("missing-clause-vector",Cards,q,vectors=text => Option.when(text=="copper")(east)),"unavailable")
    val allowed = d("meter-source",Cards,q)
    exact(ok(allowed),List(p))
    val needed = allowed.charges.sum
    assert(needed>0)
    // Calibrate the caller's input from the admission boundary, not from a previous page or either adapter's byte formula.
    exact(ok(d("exact-admission",Cards,q,admission=ReadAdmission.limited(needed).unsafeRunSync())),List(p))
    refusedWith(d("one-under",Cards,q,admission=ReadAdmission.limited(needed-1).unsafeRunSync()),"read-budget")
    var changed = false
    val switching = new ReadAdmission {
      def consume(bytes: Long): Unit = if(!changed) { changed=true; c.consent("c",false) }
    }
    refusedWith(d("index-epoch-fence",Cards,q,admission=switching),"unavailable")
    assert(changed)
  }

  scenario("D8: observe changed literal reach on table and fallback; preserve unpublished title and pinned Find") { (c,d) =>
    val stems = c.publish("stem-runs","Track notes",List(Note("it runs swiftly")))
    val running = c.publish("literal-running","Race notes",List(Note("running -> the shed")),context=List("contextonly ledger"))
    val growing = c.publish("ahead-content","Project record",List(Note("old material")))
    c.publish("annotation-only","Field report",List(Note("dry gravel",tags=List("tagonly"),summary="summaryonly")))
    c.advance(growing.role,List("aheadonly material"))
    val raw = c.head("unpublished","unpublishedlabel",texts=List("unpublishedbody"))
    def lexical(surface: Surface,label: String,term: String): ArchiveSearchResult = {
      val query = ranked(s"mode:lexical $term")
      val result = ok(d(label,surface,query))
      val page = result.page
      assertEquals((page.textScope,page.annChunkLimitPerOperand,page.relevanceOrdered),
        (ArchiveTextScope.ExactLexical,None,query.preferRelevance),s"$surface $label")
      result
    }
    val contrasts = List("running","unn","\"->\"","the","unpublishedbody","aheadonly","contextonly","summaryonly","tagonly")
    for(surface <- both) {
      contrasts.foreach { term => lexical(surface,s"D8-$term",term) }
      val title = lexical(surface,"D8-title","unpublishedlabel")
      exact(title,List(raw))
      assertEquals((row(title,raw).matchedView,row(title,raw).publishedView),(Some(headOnly),None))
      if(surface==Cards) assertEquals(places(title,raw),Nil)
    }
    c.advance(running.role,List("replacement head"))
    val find = d.find("literal-Find",running,"unn")
    assertEquals((find.view,find.hits,find.nextCursor),(running.published.get,List(MessageSearchHit("m0",0)),None))
    val noStem = d.find("Find-does-not-stem",stems,"running")
    assertEquals((noStem.view,noStem.hits),(stems.published.get,Nil))
  }
}

final class ManifestArchiveBaselineMemoryTest extends ManifestArchiveBaselineCases {
  protected def backend(run: ManifestArchiveBaselineFixtures.Backend => Unit): Unit =
    ManifestArchiveBaselineFixtures.memory(Fixtures.config())(run)
}

final class ManifestArchiveBaselinePostgresTest extends ManifestArchiveBaselineCases {
  protected def backend(run: ManifestArchiveBaselineFixtures.Backend => Unit): Unit = ManifestArchiveBaselineFixtures.postgres(run)
}
