package chronicle

import chronicle.api.*
import java.util.UUID
import scala.concurrent.duration.*

/** What the cases of search during a change of the embedding space share
  * (docs/drafts/20261205-0900-chronicle-embedding-space-change-spec.md, section 6): the word and the vector that a
  * case asks with, the ways it asks, and the refusal's two texts. */
object EmbeddingSpaceSearchCases extends munit.Assertions {
  /** The word that every session of a case holds in its text, and one that none holds anywhere. */
  val word="topic"
  val absent="zinc"
  /** The vector of every query, which is the vector of a piece published `near`; a piece published `far` is farther
    * from it. Both have the dimensions of the fixtures' configuration, which every embedding space of these cases
    * has; a case of a space of other dimensions gives its own vector. */
  val near: List[Double]=List(1.0,0.0,0.0)
  val far: List[Double]=List(0.6,0.8,0.0)
  val none=SearchFilter(None,None,None,None,Nil)
  val unmatched="annotation-decision-unmatched"
  /** What a route finds while no session that its reader may read is pending. */
  enum Reach {
    /** The sessions with a piece in the configured embedding space. */
    case Embedded
    /** Those, and by the operand's word every published session of an owner whose indexing is on. */
    case Worded
  }
  /** A way to ask a store for sessions by meaning: what it answers a reader, under a scope of sessions where it takes
    * one. A refusal is raised as the store raises it, or as the wire carries it. */
  final case class Route(name: String,reach: Reach,ask: (String,List[UUID]) => Set[UUID])
  /** The code and the detail of the refusal while `pending` of a reader's sessions are still to be embedded again and
    * `embedded` are (U7.R22; its code, U7b.R5). */
  def refused(embedded: Int,pending: Int): (String,String) = ("embedding-change",
    s"semantic and hybrid search are refused while the archive is embedded again after a change of the embedding model: $embedded of ${embedded+pending} sessions that you can read are embedded; word search is not affected")
  def refusal(embedded: Int,pending: Int): Either[(String,String),Set[UUID]] = Left(refused(embedded,pending))
  /** The refusal for a profile that is not registered, as it was before a change refused anybody. */
  val unknownProfile: Either[(String,String),Set[UUID]] = Left(("unavailable","visible publications or owner targets have an unknown or incompatible embedding profile"))
  def asking(mode: SearchMode): SearchQuery = SearchQuery(word,mode,none,100,0)
  /** The sessions of a search's hits, each counted. */
  def hits(result: SearchResult): Set[UUID] = { assertEquals(result.total,result.hits.size,"the count is of the sessions returned"); result.hits.map(_.session.id).toSet }
  /** The sessions that an archive expression selects for `reader`, each counted. */
  def rows(index: ArchiveIndex,reader: String,expression: String): Set[UUID] = rows(index,reader,expression,near)
  /** The same, where every text operand of an expression by meaning is embedded as `vector`. */
  def rows(index: ArchiveIndex,reader: String,expression: String,vector: List[Double]): Set[UUID] = {
    val parsed=ArchiveExpression.parse(expression)
    val page=index.browse(reader,ArchiveQuery(expression,ArchiveSort.Title,SortDirection.Asc,None,100,false),parsed,if(parsed.mode==SearchMode.Lexical) Nil else parsed.textOperands.map(ArchiveVector(_,vector)))
    assertEquals(page.total,page.rows.size.toLong,"the count is of the rows returned"); page.rows.map(_.head.id).toSet
  }
  /** The sessions that the Search by clauses finds for `reader` (unit SD of the campaign of the embedding models,
    * the coordinator's ruling 2: the waiting rule holds at the dashboard's Search as at the list): the request of
    * `expression` by relevance, which has to be one that [[ArchiveClauses.route]] answers by clauses, each
    * distinct clause's text embedded as [[near]]; every page of it, each session once and counted. */
  def byClauses(index: ArchiveIndex,reader: String,expression: String): Set[UUID] = {
    val parsed=ArchiveExpression.parse(expression)
    def pages(cursor: Option[String]): List[ArchiveResult] = {
      val query=ArchiveQuery(expression,ArchiveSort.LastTimestamp,SortDirection.Desc,cursor,ArchiveSearchPolicy.maximumPageSize,true)
      val texts=ArchiveClauses.route(query,parsed) match { case ClauseRoute.Clauses(clauses) => clauses.map(_.text).distinct; case ClauseRoute.Statements => fail(s"`$expression` is not answered by clauses") }
      val page=index.sourceSearch(reader,query,parsed,texts.map(ArchiveVector(_,near)),ReadBudget.unrestricted).page
      page :: page.nextCursor.fold(List.empty[ArchiveResult])(next => pages(Some(next)))
    }
    val all=pages(None); val found=all.flatMap(_.rows.map(_.head.id))
    assertEquals((all.map(_.total).distinct,found.distinct.size),(List(found.size.toLong),found.size),"the count is of the rows returned, on every page, and each session is one row")
    found.toSet
  }
  /** What a read answered: the sessions, or its refusal's code and detail. */
  def answered(read: => Set[UUID]): Either[(String,String),Set[UUID]] = try Right(read) catch { case refused: DomainError => Left((refused.code,refused.detail)) }
  /** A reader's sessions at one moment, each holding the word in its text: those published under the deployment's
    * embedding space; those published under another one that are pending (published at their head, the head's job
    * under the deployment's profile under way, and no retry took that job); the other ones published under another
    * space; and those never published. */
  final case class Seen(embedded: Set[UUID],pending: Set[UUID],waiting: Set[UUID],unpublished: Set[UUID])
}

/** Search while an archive is embedded again, on the memory search and PostgreSQL
  * (docs/drafts/20261205-0900-chronicle-embedding-space-change-spec.md, section 6: U7.R19, who is refused; U7.R20,
  * who is not, and what each route then answers; U7.R21, nothing of another embedding space is returned, ranked or
  * counted; U7.R22, the refusal's code and detail; U7.R23, the three counts). A case publishes sessions under the
  * fixture's profile, starts the store under another embedding space (ContractStore.under), and asks at each moment
  * by every route of [[routes]], by the lexical mode of the search and of the archive, and the three counts. The
  * routes that only PostgreSQL has (the MCP tool, the statement for many matches), the wires, and a published
  * generation of a profile that is not registered are EmbeddingSpaceSearchPostgresTest's. */
sealed abstract class EmbeddingSpaceSearchContractBase(adapter: StoreAdapter,includeUnpublishedBodies: Boolean) extends munit.FunSuite {
  override val munitTimeout=adapter.caseBound(2.minutes)
  import ArchiveStateFixtures.claim
  import EmbeddingSpaceCases.{annotated,failed,headJob,space}
  import EmbeddingSpaceSearchCases.*
  import WindowReuseFixtures.{message,messages,request}
  protected def store(run: ContractStore => Unit): Unit = adapter.store(Fixtures.config())(run)
  /** The ways a case asks the store for sessions by meaning: the search in its semantic and its hybrid mode, without
    * a scope and under one, and an archive expression with a text operand in the Semantic and in the Hybrid mode,
    * there with an operand whose word the sessions hold and with one whose word none holds: as the list, which is
    * answered by the statements of the expression, and as the Search by clauses ([[byClauses]]), where the
    * operand is the one clause's text. */
  protected def routes(s: ContractStore): List[Route] = List(SearchMode.Semantic,SearchMode.Hybrid).flatMap { mode => List(
    Route(s"the search, $mode",Reach.Embedded,(reader,_) => hits(s.search.search(reader,asking(mode),Some(near)))),
    Route(s"the search under a scope, $mode",Reach.Embedded,(reader,scope) => hits(s.search.search(reader,asking(mode),SessionScope(scope,Nil),Some(near),ReadBudget.unrestricted))))
  }++List(
    Route("the archive, mode:semantic",Reach.Embedded,(reader,_) => rows(s.archiveIndex,reader,s"mode:semantic $word")),
    Route("the archive, mode:hybrid, an operand whose word the sessions hold",Reach.Worded,(reader,_) => rows(s.archiveIndex,reader,s"mode:hybrid $word")),
    Route("the archive, mode:hybrid, an operand whose word no session holds",Reach.Embedded,(reader,_) => rows(s.archiveIndex,reader,s"mode:hybrid $absent")),
    Route("the search by clauses, mode:semantic",Reach.Embedded,(reader,_) => byClauses(s.archiveIndex,reader,s"mode:semantic $word")),
    Route("the search by clauses, mode:hybrid, a clause whose word the sessions hold",Reach.Worded,(reader,_) => byClauses(s.archiveIndex,reader,s"mode:hybrid $word")),
    Route("the search by clauses, mode:hybrid, a clause whose word no session holds",Reach.Embedded,(reader,_) => byClauses(s.archiveIndex,reader,s"mode:hybrid $absent")))
  private def assertArchiveLexical(answer: Either[(String,String),Set[UUID]],seen: Seen,clue: String): Unit = {
    val published=seen.embedded++seen.pending++seen.waiting
    assertEquals(answer,Right(if(includeUnpublishedBodies) published++seen.unpublished else published),clue)
  }
  /** What `reader` is answered at one moment. Every route by meaning is refused, with the moment's two numbers, while
    * a session is pending, and otherwise finds what it reaches; the scope is of the embedded sessions, or of the
    * others where none is embedded. Both lexical reads find every published session in this fixture; only the
    * legacy archive also finds matches in never-published message bodies (N19). */
  protected def asked(s: ContractStore,reader: String,seen: Seen,clue: String): Unit = {
    val scope=(if(seen.embedded.nonEmpty) seen.embedded else seen.pending++seen.waiting).toList
    routes(s).foreach { route =>
      val expected=if(seen.pending.nonEmpty) refusal(seen.embedded.size,seen.pending.size) else Right(if(route.reach==Reach.Worded) seen.embedded++seen.waiting else seen.embedded)
      assertEquals(answered(route.ask(reader,scope)),expected,s"$clue: ${route.name}, asked by $reader")
    }
    assertEquals(answered(hits(s.search.search(reader,asking(SearchMode.Lexical),None))),Right(seen.embedded++seen.pending++seen.waiting),s"$clue: the search, Lexical, asked by $reader")
    assertArchiveLexical(answered(rows(s.archiveIndex,reader,s"mode:lexical $word")),seen,s"$clue: the archive, mode:lexical, asked by $reader")
    assertEquals(s.search.embeddingProgress(reader),EmbeddingProgress(seen.embedded.size,seen.pending.size,seen.waiting.size),s"$clue: the three counts of $reader")
  }
  /** A new session of `owner` of one message that holds the word, ingested by the process of `s`. */
  protected def ingested(s: ContractStore,owner: String,name: String): IngestReceipt = s.archive.ingest(owner,request(List(message("m0",0,s"a session about the $word of $name"))))
  /** The session's next revision, one message more, ingested by the process of `s`. */
  protected def appended(s: ContractStore,owner: String,session: UUID): IngestReceipt = {
    val head=s.headSnapshot(owner,session)
    s.archive.ingest(owner,request(head.messages:+message(s"m${head.messages.size}",head.messages.size,s"more about the $word"),Some(head.source),s.archive.session(owner,session).revision))
  }
  /** The claim's revision published by the port: one piece a message, each with `vector`. */
  protected def publish(s: ContractStore,taken: Claim,vector: List[Double]): Unit =
    assert(s.archive.publish(taken,Fragments.split(taken.messages.decoded).map(chunk => IndexedChunk(chunk.copy(sessionId=taken.sessionId),vector))),s"the job of ${taken.sessionId} publishes")
  /** A session of `owner`, published at its head under the profile of the process of `s`. */
  protected def published(s: ContractStore,owner: String,name: String,vector: List[Double]): UUID = {
    val receipt=ingested(s,owner,name); val taken=claim(s,owner)
    assertEquals(taken.jobId,receipt.jobId,"the owner's one claimable job")
    publish(s,taken,vector); receipt.sessionId
  }
  /** Every job of `owner` that the process of `s` can claim, one after another. */
  protected def claimed(s: ContractStore,owner: String): Iterator[Claim] = Iterator.continually(s.archive.claim(Set(s.config.profile),ClaimScope.Owner(owner),300)).takeWhile(_.nonEmpty).flatten
  /** The job of the session's head under the profile of the process of `s`, as the store keeps it. */
  protected def job(s: ContractStore,session: UUID): JobRecord = s.job(headJob(s,session,s.config.profile).getOrElse(fail(s"no job of the head of $session under the deployment's profile")))
  /** The id of that job. */
  protected def headId(s: ContractStore,session: UUID): UUID = headJob(s,session,s.config.profile).getOrElse(fail(s"no job of the head of $session under the deployment's profile"))

  test("N13, N15, N19, U7.R22: one pending session of another owner, seen through a group, refuses a reader among any number of embedded ones, with the two numbers of the moment from the beginning to the last pending session; a reader who cannot see that session is not refused; an embedded session whose newer revision waits to be indexed refuses nobody; word search answers from every session throughout") { store { s =>
    val own=List("first","second","third").map(published(s,"a",_,near)).toSet
    val shared=published(s,"b","shared",near); val apart=published(s,"c","apart",near)
    s.share("b","a")
    asked(s,"a",Seen(own+shared,Set.empty,Set.empty,Set.empty),"before the change")
    val changed=s.under(space(s.config,"space-2"))
    // The beginning: every published session is to be embedded again.
    asked(changed,"a",Seen(Set.empty,own+shared,Set.empty,Set.empty),"the beginning")
    asked(changed,"c",Seen(Set.empty,Set(apart),Set.empty,Set.empty),"the beginning")
    // The reader's own sessions are embedded one after another: half way, and at the last pending session, which is
    // the other owner's.
    val embedded=own.toList.scanLeft(Set.empty[UUID]) { (done,_) =>
      val taken=claim(changed,"a"); publish(changed,taken,near)
      asked(changed,"a",Seen(done+taken.sessionId,own+shared--done-taken.sessionId,Set.empty,Set.empty),s"${done.size+1} of 4 embedded")
      done+taken.sessionId
    }.last
    assertEquals(embedded,own)
    // N15: every session that c can read is embedded while b's, which c cannot see, is pending.
    publish(changed,claim(changed,"c"),near)
    assertEquals(job(changed,shared).state,JobState.Queued)
    asked(changed,"c",Seen(Set(apart),Set.empty,Set.empty,Set.empty),"a session that the reader cannot see is pending")
    publish(changed,claim(changed,"b"),near)
    asked(changed,"a",Seen(own+shared,Set.empty,Set.empty,Set.empty),"every session embedded")
    // N15: an embedded session's newer revision waits to be indexed.
    val newer=appended(changed,"a",own.head)
    assertEquals((changed.job(newer.jobId).state,changed.archive.session("a",own.head).indexedRevision),(JobState.Queued,Some(1)))
    asked(changed,"a",Seen(own+shared,Set.empty,Set.empty,Set.empty),"an embedded session's newer revision waits")
  }}

  test("N14: a reader is refused while the job of a pending session is queued, running, deferred to the large lane and held with a back-off; once the session has a newer revision, whose job waits behind the running job of the older one, the session waits and the reader is answered; and it is embedded once the head's job has published") { store { s =>
    val own=published(s,"a","own",near); val theirs=published(s,"b","theirs",near)
    s.share("b","a")
    val changed=s.under(space(s.config,"space-2")); val profile=changed.config.profile
    publish(changed,claim(changed,"a"),near)
    val pending=headJob(changed,theirs,profile).getOrElse(fail("the start queued no job for the published session"))
    def refused(clue: String,state: JobState): Unit = { assertEquals(changed.job(pending).state,state,clue); asked(changed,"a",Seen(Set(own),Set(theirs),Set.empty,Set.empty),clue) }
    refused("queued",JobState.Queued)
    val running=claim(changed,"b")
    assertEquals(running.jobId,pending); refused("running",JobState.Running)
    assert(changed.archive.defer(running,LargeJobs.windows+1))
    assertEquals(changed.archive.claim(Set(profile),ClaimScope.Owner("b"),300,LargeJobs.Skipped),None,"a claim without the large-job permit leaves the job")
    refused("deferred to the large lane",JobState.Queued)
    changed.archive.holdTransient(claim(changed,"b"),Some(IndexingStage.Embedding),Deadline.now+30.seconds) match {
      case TransientOutcome.Held(_,_) => ()
      case other => fail(s"the job was to be held: $other")
    }
    val until=changed.job(pending).until.getOrElse(fail("the job has no hold"))
    assertEquals(changed.archive.claim(Set(profile),ClaimScope.Owner("b"),300),None,"no claim takes a held job")
    refused("held with a back-off",JobState.Queued)
    // The hold ends and the job runs; a newer revision arrives meanwhile, whose job waits behind it.
    changed.advance(java.time.Duration.between(changed.now,until).toMillis.millis+1.second)
    assertEquals(claim(changed,"b").jobId,pending)
    val newer=appended(changed,"b",theirs)
    assertEquals(changed.job(newer.jobId).state,JobState.Queued)
    assertEquals(changed.archive.claim(Set(profile),ClaimScope.Owner("b"),300),None,"the head's job waits behind the running job of the older revision")
    // The owner's decision of 2026-12-09: a session that got new text since it was published refuses nobody.
    assertEquals(changed.job(pending).state,JobState.Running)
    asked(changed,"a",Seen(Set(own),Set.empty,Set(theirs),Set.empty),"a newer revision waits behind a running job of the older one")
    // The older job's lease ends; the head's job is claimed and publishes.
    changed.advance(301.seconds)
    val head=claim(changed,"b")
    assertEquals(head.jobId,newer.jobId); publish(changed,head,near)
    asked(changed,"a",Seen(Set(own,theirs),Set.empty,Set.empty,Set.empty),"published")
  }}

  test("N16, N19, U7.R20: a reader is refused for no waiting session (one whose job failed annotation-decision-unmatched, one with a carried failure, one of an owner of another annotation identity whose own job is queued), for none never published, and for none of an owner whose indexing is off, of a disabled owner or purged, each of which would refuse it otherwise; the owner of another annotation identity is answered too; no semantic leg and no hybrid search holds a waiting session, the lexical modes find it by its words, and the archive's Hybrid mode finds it by a word of the operand and not without one") { store { s =>
    val first=s.config; val other=annotated(first,"another-annotation-model"); val next=space(first,"space-2")
    // Owner a: one session to be embedded again; one whose job will fail; one whose head is ahead of its publication
    // with a failed job, which the start carries; one never published. Owner c: one published session.
    val kept=published(s,"a","kept",far); val failing=published(s,"a","failing",near); val carried=published(s,"a","carried",near)
    failed(s,"a",appended(s,"a",carried).jobId,"model-http")
    val never=ingested(s,"a","never").sessionId
    val theirs=published(s,"c","theirs",near)
    // Owner b is of another annotation identity: published under that identity's profile, on the first embedding
    // space, and its job queued again by the owner's retry.
    val foreign=s.under(other)
    foreign.retarget("b",other.profile)
    val elsewhere=published(foreign,"b","elsewhere",near)
    val retried=headJob(foreign,elsewhere,other.profile).getOrElse(fail("no job under the other annotation identity's profile"))
    foreign.retry(retried)
    s.share("b","a"); s.share("c","a")
    val changed=s.under(next)
    claimed(changed,"a").foreach { taken =>
      if(taken.sessionId==kept) publish(changed,taken,far)
      else if(taken.sessionId==failing) changed.archive.fail(taken,unmatched,IndexingStage.Annotation)
      else assertEquals(taken.sessionId,never,"the third job of a that the start queued")
    }
    assertEquals(List(failing,carried,never).map { session => val record=job(changed,session); (record.state,record.error) },
      List((JobState.Failed,Some(unmatched)),(JobState.Failed,Some("model-http")),(JobState.Running,None)))
    assertEquals((headJob(changed,elsewhere,next.profile),changed.job(retried).state,EmbeddingSpaceCases.target(changed,"b")._1),(None,JobState.Queued,other.profile),"the owner of another annotation identity keeps its target and its queued job")
    val waiting=Set(failing,carried,elsewhere)
    val without=Seen(Set(kept),Set.empty,waiting,Set(never)); val pending=Seen(Set(kept),Set(theirs),waiting,Set(never))
    assertEquals(job(changed,theirs).state,JobState.Queued)
    changed.chooseIndexing("c",false)
    asked(changed,"a",without,"the owner of the pending session has its indexing off")
    changed.chooseIndexing("c",true)
    asked(changed,"a",pending,"that owner's indexing is on")
    changed.disable("c")
    asked(changed,"a",without,"that owner is disabled")
    changed.enable("c")
    asked(changed,"a",pending,"that owner is enabled")
    changed.purge(theirs)
    asked(changed,"a",without,"the pending session is purged")
    // U7.R20: the owner of another annotation identity is answered as well, its own target being a registered profile
    // of another embedding space. It reads a's sessions too (on PostgreSQL already, through the group that shares
    // its own with a; the memory archive shares one way), and finds the one of them that is of the deployment's
    // space: not its own session, which is published under another space, and no waiting one.
    changed.share("a","b")
    List(SearchMode.Semantic,SearchMode.Hybrid).foreach(mode => assertEquals(answered(hits(changed.search.search("b",asking(mode),Some(near)))),Right(Set(kept)),mode.toString))
  }}

  test("N17: with equal dimensions in both spaces, the piece of a waiting session that is nearer to the query than every embedded piece is returned, ranked and counted by no semantic leg, through the index or under a scope that names its session, and is in no answer of the search's hybrid mode") { store { s =>
    val next=space(s.config,"space-2")
    assertEquals(next.embedding.dimensions,s.config.embedding.dimensions)
    val embedded=published(s,"a","embedded",far); val waiting=published(s,"a","waiting",near)
    val changed=s.under(next)
    claimed(changed,"a").foreach(taken => if(taken.sessionId==embedded) publish(changed,taken,far) else changed.archive.fail(taken,unmatched,IndexingStage.Annotation))
    assertEquals((job(changed,embedded).state,job(changed,waiting).state),(JobState.Complete,JobState.Failed))
    routes(changed).foreach { route =>
      assertEquals(answered(route.ask("a",List(embedded,waiting))),Right(if(route.reach==Reach.Worded) Set(embedded,waiting) else Set(embedded)),route.name)
    }
    // The one hit of each mode is the embedded session's piece, the first of one.
    List(SearchMode.Semantic,SearchMode.Hybrid).foreach { mode =>
      val found=changed.search.search("a",asking(mode),Some(near))
      assertEquals((found.hits.map(_.session.id),found.total,found.countScope),(List(embedded),1,SearchCountScope.CandidateWindow),mode.toString)
    }
    assertEquals(hits(changed.search.search("a",asking(SearchMode.Lexical),None)),Set(embedded,waiting))
  }}

  test("N28: a published session whose head is ahead of its publication with a failed job is found by meaning before the start, and after it waits and refuses nobody; a session published at its head whose job is failed is pending after the start, and embedded once its queued job has published, with no annotation request sent") { store { s =>
    val earlier=new EmbeddingSpaceJobCases.Lane(s,"goal")
    // Owner a: published by a worker, then a newer revision whose job fails for good.
    val ahead=s.archive.ingest("a",request(messages(0,64)))
    assertEquals(earlier.once()._1,List("s0"))
    failed(s,"a",appended(s,"a",ahead.sessionId).jobId,"model-http")
    // Owner b: published by a worker at its head; the owner's retry of that job fails for good.
    val atHead=s.archive.ingest("b",request(messages(0,64)))
    assertEquals(earlier.once()._1,List("s0"))
    s.retry(atHead.jobId)
    failed(s,"b",atHead.jobId,"model-http")
    s.share("b","a")
    val both=Set(ahead.sessionId,atHead.sessionId)
    asked(s,"a",Seen(both,Set.empty,Set.empty,Set.empty),"before the start")
    val changed=s.under(space(s.config,"space-2"))
    assertEquals((job(changed,ahead.sessionId),job(changed,atHead.sessionId)),
      (JobRecord(JobState.Failed,Jobs.attemptLimit,Some("model-http"),Some(IndexingStage.Annotation),0,None),JobRecord(JobState.Queued,0,None,None,0,None)))
    asked(changed,"a",Seen(Set.empty,Set(atHead.sessionId),Set(ahead.sessionId),Set.empty),"after the start")
    val lane=new EmbeddingSpaceJobCases.Lane(changed,"asked")
    assertEquals(lane.drained(),(Nil,4),"no annotation request, and the 4 embedding parts of the 64 pieces")
    assertEquals(job(changed,atHead.sessionId).state,JobState.Complete)
    asked(changed,"a",Seen(Set(atHead.sessionId),Set.empty,Set(ahead.sessionId),Set.empty),"the queued job has published")
  }}

  // The waiting rule (the owner's decision of 2026-12-09): a session refuses its readers only while it waits to be
  // embedded again as it stands. One that got a newer revision since it was published, and one whose job a retry
  // took, waits. Each case asks by `asked`, which holds a waiting session to what the cases above hold one to.
  test("WR (a), (b), (g): a session that got a newer revision since it was published waits, while the job of its head is queued and while it runs: beside a pending session its reader is refused with the embedded and the pending sessions alone in the two numbers, and without one is answered; no route by meaning holds the session, whose piece is nearer to the query than every embedded one, and the lexical modes find it; it is embedded once its head is published") { store { s =>
    val own=published(s,"a","own",far); val theirs=published(s,"b","theirs",near); val grown=published(s,"c","grown",near)
    s.share("b","a"); s.share("c","a")
    val changed=s.under(space(s.config,"space-2"))
    publish(changed,claim(changed,"a"),far)
    asked(changed,"a",Seen(Set(own),Set(theirs,grown),Set.empty,Set.empty),"published at their head, their jobs queued and never retried")
    val newer=appended(changed,"c",grown)
    assertEquals((changed.job(newer.jobId).state,changed.archive.session("c",grown).indexedRevision),(JobState.Queued,Some(1)))
    asked(changed,"a",Seen(Set(own),Set(theirs),Set(grown),Set.empty),"a newer revision, its job queued, beside a pending session")
    publish(changed,claim(changed,"b"),far)
    asked(changed,"a",Seen(Set(own,theirs),Set.empty,Set(grown),Set.empty),"a newer revision, its job queued")
    val running=claim(changed,"c")
    assertEquals((running.jobId,changed.job(newer.jobId).state),(newer.jobId,JobState.Running))
    asked(changed,"a",Seen(Set(own,theirs),Set.empty,Set(grown),Set.empty),"a newer revision, its job running")
    publish(changed,running,far)
    asked(changed,"a",Seen(Set(own,theirs,grown),Set.empty,Set.empty,Set.empty),"the head published")
  }}

  test("WR (c), (d), (e), (f): a session whose failed job its owner retries, by the single retry or by Retry failed, waits while the retried job is queued and while it runs, and refuses nobody; it waits when that job fails again, and is embedded and found once it has published; retried again and then given a newer revision, whose job is another row that no retry took, it waits until its head is published") { store { s =>
    val own=published(s,"a","own",far); val single=published(s,"b","single",near); val every=published(s,"c","every",near)
    s.share("b","a"); s.share("c","a")
    val changed=s.under(space(s.config,"space-2"))
    publish(changed,claim(changed,"a"),far)
    val (singleJob,everyJob)=(headId(changed,single),headId(changed,every))
    asked(changed,"a",Seen(Set(own),Set(single,every),Set.empty,Set.empty),"published at their head, their jobs queued and never retried")
    failed(changed,"b",singleJob,"model-http"); failed(changed,"c",everyJob,"model-http")
    val both=Seen(Set(own),Set.empty,Set(single,every),Set.empty)
    asked(changed,"a",both,"both jobs failed for good")
    changed.retry(singleJob)
    assertEquals(changed.job(singleJob).state,JobState.Queued)
    asked(changed,"a",both,"one retried by the single retry, queued")
    assertEquals(changed.retryFailed("c"),1L)
    assertEquals(changed.job(everyJob).state,JobState.Queued)
    asked(changed,"a",both,"the other retried by Retry failed, queued")
    val (first,second)=(claim(changed,"b"),claim(changed,"c"))
    assertEquals(List(first.jobId,second.jobId).map(taken => taken -> changed.job(taken).state),List(singleJob -> JobState.Running,everyJob -> JobState.Running))
    asked(changed,"a",both,"both retried jobs running")
    // (e) The one fails again, at once; the other publishes.
    changed.archive.fail(first,unmatched,IndexingStage.Annotation)
    assertEquals(changed.job(singleJob).state,JobState.Failed)
    publish(changed,second,far)
    val one=Seen(Set(own,every),Set.empty,Set(single),Set.empty)
    asked(changed,"a",one,"a retried job failed again, the other published")
    // (f) Retried again, and then a newer revision: the head's job is another row.
    changed.retry(singleJob)
    asked(changed,"a",one,"retried again")
    val newer=appended(changed,"b",single)
    assertEquals((changed.job(singleJob).state,changed.job(newer.jobId).state),(JobState.Failed,JobState.Queued),"the retried job ends superseded, and the head's job waits")
    asked(changed,"a",one,"a newer revision after the retry, its job queued")
    val head=claim(changed,"b")
    assertEquals(head.jobId,newer.jobId)
    asked(changed,"a",one,"a newer revision after the retry, its job running")
    publish(changed,head,far)
    asked(changed,"a",Seen(Set(own,every,single),Set.empty,Set.empty,Set.empty),"the head published")
  }}

  test("WR, the single retry of a job that had not failed: a session whose queued job, or whose running job, its owner retries waits from then on, and its reader is refused for the other pending sessions alone") { store { s =>
    val own=published(s,"a","own",far); val waited=published(s,"b","waited",near); val ran=published(s,"c","ran",near)
    s.share("b","a"); s.share("c","a")
    val changed=s.under(space(s.config,"space-2"))
    publish(changed,claim(changed,"a"),far)
    val taken=claim(changed,"c")
    assertEquals((changed.job(headId(changed,waited)).state,changed.job(taken.jobId).state),(JobState.Queued,JobState.Running))
    asked(changed,"a",Seen(Set(own),Set(waited,ran),Set.empty,Set.empty),"one job queued and one running, neither retried")
    changed.retry(headId(changed,waited))
    asked(changed,"a",Seen(Set(own),Set(ran),Set(waited),Set.empty),"the queued job retried")
    changed.retry(taken.jobId)
    assertEquals(changed.job(taken.jobId).state,JobState.Queued)
    asked(changed,"a",Seen(Set(own),Set.empty,Set(waited,ran),Set.empty),"the running job retried")
  }}

  test("WR (j), a third space while such jobs are queued: the start that adopts another model ends them, and the jobs that it queues under its profile are the change's own: a session that is published at its head is pending and refuses its reader, the one whose job under the second profile a retry had taken among them; the one whose head is ahead of its publication waits") { store { s =>
    val first=s.config; val second=space(first,"space-2"); val third=space(first,"space-3")
    val own=published(s,"a","own",near); val retried=published(s,"b","retried",near); val grown=published(s,"c","grown",near)
    s.share("b","a"); s.share("c","a")
    val middle=s.under(second)
    publish(middle,claim(middle,"a"),near)
    val earlier=headId(middle,retried)
    failed(middle,"b",earlier,"model-http"); middle.retry(earlier)
    appended(middle,"c",grown)
    asked(middle,"a",Seen(Set(own),Set.empty,Set(retried,grown),Set.empty),"under the second space: a retried job and a newer revision, both queued")
    val last=s.under(third)
    assertEquals(last.job(earlier).state,JobState.Failed,"the retried job of the second profile is ended")
    assertEquals(List(own,retried,grown).map(session => job(last,session).state),List.fill(3)(JobState.Queued))
    asked(last,"a",Seen(Set.empty,Set(own,retried),Set(grown),Set.empty),"after the start under the third space")
    List("a","b","c").foreach(owner => publish(last,claim(last,owner),near))
    asked(last,"a",Seen(Set(own,retried,grown),Set.empty,Set.empty,Set.empty),"every job of the third profile published")
  }}

  test("WR ruling 2, a return to the earlier space over a job that a retry took in that profile's earlier life: the start writes the job's row again as the change's own, so its session, published at its head under the space that is left, is pending and its reader refused; once its owner retries the job the session waits and the reader is answered") { store { s =>
    val first=s.config; val second=space(first,"space-2")
    val own=published(s,"a","own",far)
    // Owner b: the job fails for good, its owner retries it, and the retried job publishes.
    val receipt=ingested(s,"b","replaced"); val replaced=receipt.sessionId
    failed(s,"b",receipt.jobId,"model-http"); s.retry(receipt.jobId)
    publish(s,claim(s,"b"),near)
    s.share("b","a")
    val middle=s.under(second)
    List("a","b").foreach(owner => publish(middle,claim(middle,owner),far))
    asked(middle,"a",Seen(Set(own,replaced),Set.empty,Set.empty,Set.empty),"embedded again under the later space")
    val back=s.under(first)
    assertEquals((headJob(back,replaced,first.profile),back.job(receipt.jobId).state),(Some(receipt.jobId),JobState.Queued),"the job of the earlier profile is written again")
    publish(back,claim(back,"a"),far)
    asked(back,"a",Seen(Set(own),Set(replaced),Set.empty,Set.empty),"after the return's start")
    back.retry(receipt.jobId)
    asked(back,"a",Seen(Set(own),Set.empty,Set(replaced),Set.empty),"the job retried after the return")
  }}

  test("WR ruling 2, an owner's rebuild over a job that a retry took: the rebuild writes the job's row again as its own, so its session is of the class of a member whose job no retry took, pending while it is published at its head under another space, and its reader is refused; once its owner retries the member's job the session waits") { store { s =>
    val own=published(s,"a","own",far); val plain=published(s,"b","plain",near); val once=published(s,"c","once",near)
    s.share("b","a"); s.share("c","a")
    val changed=s.under(space(s.config,"space-2")); val profile=changed.config.profile
    publish(changed,claim(changed,"a"),far)
    val retried=headId(changed,once)
    failed(changed,"c",retried,"model-http"); changed.retry(retried)
    asked(changed,"a",Seen(Set(own),Set(plain),Set(once),Set.empty),"before the rebuilds")
    List("b","c").foreach(owner => changed.rebuild(owner))
    assertEquals((headJob(changed,once,profile),changed.job(retried).state,job(changed,plain).state),(Some(retried),JobState.Queued,JobState.Queued),"the rebuild writes the retried job's row again")
    asked(changed,"a",Seen(Set(own),Set(plain,once),Set.empty,Set.empty),"the members of both rebuilds queued")
    changed.retry(retried)
    asked(changed,"a",Seen(Set(own),Set(plain),Set(once),Set.empty),"the member's job retried")
  }}

  test("WR ruling 4, a retried job of an earlier revision: a session that is published at its head under another space, and whose head's job under the deployment's profile no retry took, is pending and its reader refused while that job is queued and while it runs, also where a retry had taken the job of an earlier revision of the session under that same profile, as a return to an earlier space leaves it; it is embedded once its head's job has published") { store { s =>
    val first=s.config; val second=space(first,"space-2")
    val own=published(s,"a","own",far)
    // Owner b, under the first space: the job of the session's first revision fails for good, its owner retries it,
    // and the retried job publishes.
    val receipt=ingested(s,"b","grown"); val grown=receipt.sessionId
    failed(s,"b",receipt.jobId,"model-http"); s.retry(receipt.jobId)
    publish(s,claim(s,"b"),near)
    s.share("b","a")
    // Under the later space the session gets a newer revision, which is published there.
    val middle=s.under(second)
    publish(middle,claim(middle,"a"),far)
    val newer=appended(middle,"b",grown)
    val later=claim(middle,"b")
    assertEquals(later.jobId,newer.jobId); publish(middle,later,far)
    asked(middle,"a",Seen(Set(own,grown),Set.empty,Set.empty,Set.empty),"under the later space, published at its head")
    // The return: the head's job under the first profile is a new row, and the retried job of the first revision,
    // a row of that same profile, stays as it ended.
    val back=s.under(first)
    val head=headId(back,grown)
    assertEquals(EmbeddingSpaceCases.jobs(back,grown).filter((key,_) => key._2==first.profile),Map((1,first.profile) -> receipt.jobId,(2,first.profile) -> head))
    assertEquals((back.job(receipt.jobId).state,back.job(head).state),(JobState.Complete,JobState.Queued))
    publish(back,claim(back,"a"),far)
    val pending=Seen(Set(own),Set(grown),Set.empty,Set.empty)
    asked(back,"a",pending,"after the return's start, the head's job queued")
    val running=claim(back,"b")
    assertEquals((running.jobId,back.job(head).state),(head,JobState.Running))
    asked(back,"a",pending,"the head's job running")
    publish(back,running,far)
    asked(back,"a",Seen(Set(own,grown),Set.empty,Set.empty,Set.empty),"the head published")
  }}

  test("WR ruling 4, a second start under the same configuration: a session whose job its owner retried waits and its reader is answered, before that start and after it; the start, which retargets nobody, leaves the job its count of retries: the job's next annotation call is the second of the retry's budget, whose first was reserved before the start") { store { s =>
    val next=space(s.config,"space-2")
    val own=published(s,"a","own",far); val retried=published(s,"b","retried",near)
    s.share("b","a")
    val changed=s.under(next)
    publish(changed,claim(changed,"a"),far)
    val job=headId(changed,retried)
    asked(changed,"a",Seen(Set(own),Set(retried),Set.empty,Set.empty),"published at its head, its job queued and never retried")
    changed.retry(job)
    val waiting=Seen(Set(own),Set.empty,Set(retried),Set.empty)
    asked(changed,"a",waiting,"the job retried")
    // A job's annotation calls are counted by its run and its count of retries (AnnotationAttempts), and nothing was
    // reserved before the retry: the next call of the job's first window is the second one exactly where the count
    // is the one under which the first was reserved.
    def reserved(process: ContractStore): AnnotationReservation = {
      val taken=claim(process,"b")
      assertEquals(taken.jobId,job)
      process.archive.reserveAnnotation(taken,IndexCheckpoints.annotation(taken,0,io.circe.Json.obj()),false)
    }
    assertEquals(reserved(changed),AnnotationReservation.Reserved(1),"the first call of the retry's budget")
    val again=s.under(next)
    assertEquals(again.spaceChanges.size,1,"the second start retargets nobody")
    asked(again,"a",waiting,"after a second start under the same configuration")
    // The earlier claim's lease ends, and the job is claimed again.
    again.advance(301.seconds)
    assertEquals(reserved(again),AnnotationReservation.Reserved(2),"the job's count of retries is the one it had before the start")
    asked(again,"a",waiting,"the retried job claimed again")
  }}

  // The owner's mass retry (OwnerUnit.massRetry): it queues every selected job with its retry number advanced, the
  // renewed ones and the re-queued ones alike, so that no session which it selects is pending while its selected job
  // and run stand under the unchanged target. What a selected session is to each route is what its publication
  // makes it, before the apply and after it. Each case asks by `asked`, as the cases above.
  /** The job of the head of each of `sessions` under the profile of the process of `s` has its last attempt left. */
  private def lastAttempt(s: ContractStore,sessions: UUID*): Unit = sessions.foreach(session => s.plant(headId(s,session))(_.copy(attempts=Jobs.attemptLimit-1)))
  private val exhausted=AnnotationAttempts.exhaustedCode
  /** Owner `a` under a second embedding space, its sessions published under the first. Three at their head: `own`,
    * embedded again; `renewed`, whose job failed annotation-decision-unmatched; `requeued`, whose job failed
    * model-http for good. And `ahead`, below its head: its head's job failed model-http for good before the change,
    * and the start carried that failure. The pieces of the three that wait are nearer to the query than those of
    * `own`. */
  private final case class Selected(changed: ContractStore,own: UUID,renewed: UUID,requeued: UUID,ahead: UUID)
  private def selected(s: ContractStore,second: Config): Selected = {
    val own=published(s,"a","own",far); val renewed=published(s,"a","renewed",near); val requeued=published(s,"a","requeued",near); val ahead=published(s,"a","ahead",near)
    appended(s,"a",ahead)
    lastAttempt(s,ahead)
    s.archive.fail(claim(s,"a"),"model-http",IndexingStage.Annotation)
    val changed=s.under(second)
    lastAttempt(changed,requeued)
    claimed(changed,"a").foreach { taken =>
      if(taken.sessionId==own) publish(changed,taken,far)
      else changed.archive.fail(taken,if(taken.sessionId==renewed) unmatched else "model-http",IndexingStage.Annotation)
    }
    assertEquals(List(renewed,requeued,ahead).map { session => val record=job(changed,session); (record.state,record.error) },List((JobState.Failed,Some(unmatched)),(JobState.Failed,Some("model-http")),(JobState.Failed,Some("model-http"))))
    Selected(changed,own,renewed,requeued,ahead)
  }

  test("MR.R8, MR.R22 (A3.3): the sessions that a mass retry selects, published under another embedding space than the deployed one, wait before the apply and after it: while their jobs are queued, while they run and when one fails again; the renewed one and the re-queued one alike, for their owner and for a reader of its sessions, who are refused nothing and find them by their words alone; a reader of none of them is answered after the apply as before it; a later mass retry, Retry failed and Retry indexing job of the job that failed again leave its session waiting; a session is embedded and found once its job has published") { store { s =>
    val own=published(s,"a","own",far); val renewed=published(s,"a","renewed",near); val requeued=published(s,"a","requeued",near)
    val theirs=published(s,"b","theirs",far); val apart=published(s,"c","apart",near)
    s.share("a","b"); s.share("b","a")
    val changed=s.under(space(s.config,"space-2"))
    lastAttempt(changed,requeued)
    claimed(changed,"a").foreach { taken =>
      if(taken.sessionId==own) publish(changed,taken,far)
      else changed.archive.fail(taken,if(taken.sessionId==renewed) unmatched else "model-http",IndexingStage.Annotation)
    }
    publish(changed,claim(changed,"b"),far)
    /** What the owner and the reader of its sessions are answered, each of the same sessions; the reader of none of
      * them has its own session, pending by the change itself, and is refused for it throughout. */
    def at(clue: String,embedded: Set[UUID],waiting: Set[UUID]): Unit = {
      List("a","b").foreach(reader => asked(changed,reader,Seen(Set(own,theirs)++embedded,Set.empty,waiting,Set.empty),clue))
      asked(changed,"c",Seen(Set.empty,Set(apart),Set.empty,Set.empty),clue)
    }
    at("both jobs failed for good",Set.empty,Set(renewed,requeued))
    val applied=changed.massRetry("a")
    assertEquals((applied.counts.renewed,applied.counts.requeued,List(renewed,requeued).map(job(changed,_).state)),(1L,1L,List.fill(2)(JobState.Queued)))
    at("renewed and re-queued, both queued",Set.empty,Set(renewed,requeued))
    val running=claimed(changed,"a").toList
    assertEquals(running.map(_.sessionId).toSet,Set(renewed,requeued))
    at("both jobs running",Set.empty,Set(renewed,requeued))
    // The renewed session's job fails again, for good; the other publishes.
    running.foreach(taken => if(taken.sessionId==renewed) changed.archive.fail(taken,exhausted,IndexingStage.Annotation) else publish(changed,taken,far))
    assertEquals((job(changed,renewed).state,job(changed,renewed).error),(JobState.Failed,Some(exhausted)))
    at("one failed again, the other published",Set(requeued),Set(renewed))
    // Each later retry of that job, under its unchanged target and run.
    val retries=List[(String,() => Unit)]("a later mass retry" -> (() => { changed.massRetry("a"); () }),"Retry failed" -> (() => { changed.retryFailed("a"); () }),"Retry indexing job" -> (() => changed.retry(headId(changed,renewed))))
    val run=changed.run(headId(changed,renewed))
    retries.zipWithIndex.foreach { case ((name,retry),index) =>
      retry()
      assertEquals((job(changed,renewed).state,changed.run(headId(changed,renewed))),(JobState.Queued,run),name)
      at(s"queued by $name",Set(requeued),Set(renewed))
      val taken=claim(changed,"a")
      at(s"running after $name",Set(requeued),Set(renewed))
      if(index<retries.size-1) { changed.archive.fail(taken,exhausted,IndexingStage.Annotation); at(s"failed again after $name",Set(requeued),Set(renewed)) }
      else publish(changed,taken,far)
    }
    at("published",Set(requeued,renewed),Set.empty)
  }}

  test("MR.R8 (A3.3): a session that is published below its head under another embedding space than the deployed one, whose head's failure the start carried, waits before a mass retry, while its job that the mass retry queued again waits and runs, and after that job failed again: its reader is refused nothing and finds the published revision by its words alone; it is embedded and found once the head's job has published") { store { s =>
    val own=published(s,"a","own",far); val carried=published(s,"a","carried",near)
    appended(s,"a",carried)
    lastAttempt(s,carried)
    s.archive.fail(claim(s,"a"),"model-http",IndexingStage.Annotation)
    val changed=s.under(space(s.config,"space-2"))
    val again=claim(changed,"a")
    assertEquals(again.sessionId,own,"the carried failure is no job to claim")
    publish(changed,again,far)
    assertEquals((job(changed,carried).state,job(changed,carried).error),(JobState.Failed,Some("model-http")))
    val waits=Seen(Set(own),Set.empty,Set(carried),Set.empty)
    asked(changed,"a",waits,"before the mass retry")
    val applied=changed.massRetry("a")
    assertEquals((applied.counts.renewed,applied.counts.requeued),(0L,1L))
    asked(changed,"a",waits,"queued by the mass retry")
    val running=claim(changed,"a")
    assertEquals(running.sessionId,carried)
    asked(changed,"a",waits,"running")
    changed.archive.fail(running,exhausted,IndexingStage.Annotation)
    asked(changed,"a",waits,"after a failure")
    assertEquals(changed.massRetry("a").counts.requeued,1L)
    publish(changed,claim(changed,"a"),far)
    asked(changed,"a",Seen(Set(own,carried),Set.empty,Set.empty,Set.empty),"after a success")
  }}

  test("MR.R8 (A3.2, A4.2), a start after a mass retry: the sessions that the mass retry queued wait, and their reader is answered; a start under a third embedding space ends their jobs and queues jobs of its own, never retried: from then on each session is classed as any session is: the two that are published at their head under another space are pending, with the one that was embedded under the second space, and their reader is refused with the two numbers; the one whose head is ahead of its publication waits; each is embedded once its job of the third profile has published") { store { s =>
    val first=s.config; val third=space(first,"space-3")
    val made=selected(s,space(first,"space-2")); val middle=made.changed
    asked(middle,"a",Seen(Set(made.own),Set.empty,Set(made.renewed,made.requeued,made.ahead),Set.empty),"before the mass retry")
    val applied=middle.massRetry("a")
    assertEquals((applied.counts.renewed,applied.counts.requeued),(1L,2L))
    asked(middle,"a",Seen(Set(made.own),Set.empty,Set(made.renewed,made.requeued,made.ahead),Set.empty),"queued by the mass retry")
    val last=s.under(third)
    assertEquals(List(made.own,made.renewed,made.requeued,made.ahead).map(session => job(last,session).state),List.fill(4)(JobState.Queued))
    asked(last,"a",Seen(Set.empty,Set(made.own,made.renewed,made.requeued),Set(made.ahead),Set.empty),"after the start under the third space")
    claimed(last,"a").foreach(publish(last,_,far))
    asked(last,"a",Seen(Set(made.own,made.renewed,made.requeued,made.ahead),Set.empty,Set.empty,Set.empty),"every job of the third profile published")
  }}

  test("MR.R8 (A3.2, A4.2), an owner's rebuild after a mass retry: the rebuild writes the jobs that the mass retry queued again as its own members, never retried: from then on each session is classed as any member's is: the two that are published at their head under another space are pending and their reader is refused with the two numbers; the one whose head is ahead of its publication waits; each is embedded once its member has published") { store { s =>
    val made=selected(s,space(s.config,"space-2")); val changed=made.changed
    val applied=changed.massRetry("a")
    assertEquals((applied.counts.renewed,applied.counts.requeued),(1L,2L))
    asked(changed,"a",Seen(Set(made.own),Set.empty,Set(made.renewed,made.requeued,made.ahead),Set.empty),"queued by the mass retry")
    assertEquals(changed.rebuild("a").queued,4L)
    asked(changed,"a",Seen(Set(made.own),Set(made.renewed,made.requeued),Set(made.ahead),Set.empty),"after the owner's rebuild")
    claimed(changed,"a").foreach(publish(changed,_,far))
    asked(changed,"a",Seen(Set(made.own,made.renewed,made.requeued,made.ahead),Set.empty,Set.empty,Set.empty),"every member published")
  }}

  test("MR.R8 (A3.3, A4.3): a selected session that was never published is found by no search before the mass retry, while its job is queued and runs, and after a failure, and is embedded once its job has published; one that is published in the deployed embedding space, at its head by a job that was retried and failed again, or below its head, stays embedded and found in every mode throughout, and the head's publication replaces it; nobody is refused") { store { s =>
    val atHead=published(s,"a","published at its head",near); val below=published(s,"a","published below its head",near)
    s.retry(headId(s,atHead))
    appended(s,"a",below)
    val never=ingested(s,"a","never published").sessionId
    val all=List(atHead,below,never)
    def failing(code: String): Unit = { val taken=claimed(s,"a").toList; assertEquals(taken.map(_.sessionId).toSet,all.toSet); taken.foreach(s.archive.fail(_,code,IndexingStage.Annotation)) }
    lastAttempt(s,all*)
    failing("model-http")
    assertEquals(all.map { session => val record=job(s,session); (record.state,record.error) },List.fill(3)((JobState.Failed,Some("model-http"))))
    val waits=Seen(Set(atHead,below),Set.empty,Set.empty,Set(never))
    asked(s,"a",waits,"before the mass retry")
    assertEquals(s.massRetry("a").counts.requeued,3L)
    asked(s,"a",waits,"queued by the mass retry")
    val running=claimed(s,"a").toList
    assertEquals(running.map(_.sessionId).toSet,all.toSet)
    asked(s,"a",waits,"running")
    running.foreach(s.archive.fail(_,exhausted,IndexingStage.Annotation))
    asked(s,"a",waits,"after a failure")
    assertEquals(s.massRetry("a").counts.requeued,3L)
    val views=List(atHead,below).map(session => s.archive.session("a",session).view)
    claimed(s,"a").foreach(publish(s,_,near))
    asked(s,"a",Seen(all.toSet,Set.empty,Set.empty,Set.empty),"after a success")
    assertEquals(List(atHead,below).map(session => s.archive.session("a",session)).zip(views).map((now,was) => (now.view!=was,now.indexedRevision.contains(now.revision))),List.fill(2)((true,true)),"the head's publication replaced what was published")
  }}

  test("N18: a reader is refused as before a change, and not with a change's two numbers, while a visible owner's target is a profile that is not registered, also while another session is pending; word search answers, and so do the three counts") { store { s =>
    val own=published(s,"a","own",near); val pending=published(s,"b","pending",near); val theirs=published(s,"c","theirs",near)
    s.share("b","a"); s.share("c","a")
    val changed=s.under(space(s.config,"space-2"))
    publish(changed,claim(changed,"a"),near)
    asked(changed,"a",Seen(Set(own),Set(pending,theirs),Set.empty,Set.empty),"the other owners' sessions are pending")
    changed.retarget("c","a-profile-that-is-not-registered")
    routes(changed).foreach(route => assertEquals(answered(route.ask("a",List(own))),unknownProfile,route.name))
    assertEquals(hits(changed.search.search("a",asking(SearchMode.Lexical),None)),Set(own,pending,theirs))
    assertEquals(rows(changed.archiveIndex,"a",s"mode:lexical $word"),Set(own,pending,theirs))
    // The session of the owner without a registered target is no longer one that the change is working on.
    assertEquals(changed.search.embeddingProgress("a"),EmbeddingProgress(1,1,1))
  }}

  test("U7.R23: the three counts are of the reader's own view; a session that is not published is in none of them; a reader that is no enabled user is refused unauthorized") { store { s =>
    List("first","second").foreach(published(s,"a",_,near))
    ingested(s,"a","never")
    published(s,"b","shared",near)
    s.share("b","a")
    assertEquals(List("a","c").map(s.search.embeddingProgress),List(EmbeddingProgress(3,0,0),EmbeddingProgress(0,0,0)))
    s.disable("c")
    List("c","nobody").foreach { reader =>
      val refused=intercept[DomainError](s.search.embeddingProgress(reader))
      assertEquals((refused.code,refused.detail),("unauthorized","owner disabled"),reader)
    }
  }}

  test("N1 of the stored vectors, SV.R14: with equal dimensions in both spaces, a waiting session's piece of a text that an embedded session of the same owner also has, published nearer to the query, is returned, ranked and counted by no semantic leg, and the embedded session's piece is ranked by the vector that it has in the configured space") { store { s =>
    val next=space(s.config,"space-2")
    assertEquals(next.embedding.dimensions,s.config.embedding.dimensions)
    def same(): UUID = s.archive.ingest("a",request(List(message("m0",0,s"one text about the $word in two sessions")))).sessionId
    val (embedded,waiting)=(same(),same())
    // Under the first space the session that will wait has the nearer vector, and the other one the farther.
    claimed(s,"a").foreach(taken => publish(s,taken,if(taken.sessionId==waiting) near else far))
    val changed=s.under(next)
    claimed(changed,"a").foreach(taken => if(taken.sessionId==embedded) publish(changed,taken,far) else changed.archive.fail(taken,unmatched,IndexingStage.Annotation))
    assertEquals((job(changed,embedded).state,job(changed,waiting).state),(JobState.Complete,JobState.Failed))
    routes(changed).foreach { route =>
      assertEquals(answered(route.ask("a",List(embedded,waiting))),Right(if(route.reach==Reach.Worded) Set(embedded,waiting) else Set(embedded)),route.name)
    }
    List(SearchMode.Semantic,SearchMode.Hybrid).foreach { mode =>
      List(SessionScope.none,SessionScope(List(embedded,waiting),Nil)).foreach { scope =>
        val found=changed.search.search("a",asking(mode),scope,Some(near),ReadBudget.unrestricted)
        assertEquals((found.hits.map(_.session.id),found.total,found.countScope),(List(embedded),1,SearchCountScope.CandidateWindow),s"$mode $scope")
      }
    }
    // Its score is that of the vector published under the configured space, 0.6 from the query, not of the nearer
    // one that the same text has in the other space (a 2-byte float holds 0.6 and 0.8 within a thousandth).
    val score=changed.search.search("a",asking(SearchMode.Semantic),Some(near)).hits.head.score
    assert(math.abs(score-0.6)<1e-3,score.toString)
  }}
}
abstract class EmbeddingSpaceSearchContract(adapter: StoreAdapter)
  extends EmbeddingSpaceSearchContractBase(adapter,includeUnpublishedBodies=true)

abstract class EmbeddingSpaceSearchCommonContract(adapter: StoreAdapter)
  extends EmbeddingSpaceSearchContractBase(adapter,includeUnpublishedBodies=false)

final class EmbeddingSpaceSearchDummyTest extends EmbeddingSpaceSearchContract(MemoryAdapter)
/** The contract on stores whose spaces are of the form `text`
  * (docs/drafts/20261205-2200-chronicle-distinct-vectors-spec.md, SV.R14, SV.R24, SV.R26). */
final class EmbeddingSpaceSearchDummyPieceTest extends EmbeddingSpaceSearchContract(new MemoryFormAdapter(SpaceForm.Piece))
