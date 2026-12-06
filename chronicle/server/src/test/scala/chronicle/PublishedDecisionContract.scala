package chronicle

import cats.effect.unsafe.implicits.global
import chronicle.api.*
import io.circe.Json
import java.util.UUID
import scala.concurrent.duration.*
import UnmatchedDecision.{Held,Matched}

/** What the cases of a window's decision share (docs/drafts/20261205-0900-chronicle-embedding-space-change-spec.md,
  * U7.R9 to U7.R13): a session whose revisions follow one another, each with its job claimed by the process that a
  * case names; inputs and decisions that are plain values, for the cases in which the read is a function of stored
  * hashes alone; and a session that a worker published as a lineage of three versions, with the inputs of its
  * windows. */
object PublishedDecisionCases extends munit.Assertions {
  val lease=300
  def value(label: String): Json = Json.obj("accepted"->Json.fromString(label))
  /** A window's input as a case writes one: its source and the passage carried into it, each as one text. */
  def input(source: String,carry: String): Json = Json.arr(Json.fromString(source),Json.fromString(carry))
  /** A decision's key without a content hash, as a release before content hashes stored every decision. */
  def plain(of: Claim,window: Int,input: Json): CheckpointKey = IndexCheckpoints.annotation(of,window,input).copy(contentHash=None)
  /** One session of owner `a` whose revisions hold the same content, so that each continues the one before in one
    * epoch. */
  final class Session {
    private var head=Option.empty[IngestReceipt]
    def id: UUID = head.getOrElse(fail("the session has no revision yet")).sessionId
    /** The session's next revision, ingested by the process of `s`, and its job claimed there once the leases of
      * the earlier claims have ended. */
    def next(s: ContractStore): Claim = {
      s.advance((lease+1).seconds)
      val request=head.fold(Fixtures.snapshot())(receipt => Fixtures.snapshot().copy(source=s.headSnapshot("a",receipt.sessionId).source,expectedRevision=receipt.revision))
      val receipt=s.archive.ingest("a",request); head=Some(receipt)
      val taken=ArchiveStateFixtures.claim(s,"a",lease)
      assertEquals((taken.jobId,taken.revision,taken.profile),(receipt.jobId,receipt.revision,s.config.profile))
      taken
    }
  }
  /** The generation that the session publishes. */
  def published(s: ContractStore,session: UUID): UUID = s.archive.session("a",session).view.generationId.getOrElse(fail("the session is not published"))
  /** What the read answers for an expected window that takes nothing from a generation without a lineage. */
  def unmatched(generation: UUID,stored: Held,verified: Matched,contentKey: Boolean): WindowDecision = WindowDecision.Unmatched(UnmatchedDecision(generation,Some(0),stored,verified,contentKey))

  import WindowReuseFixtures.{Annotator,Vectors,calls,messages,request}
  /** The inputs of the windows of a revision of `values`, in their order, as phase W builds them: each window's source
    * and the passage that the decisions of the windows before carry into it. The decisions are the ones that
    * WindowReuseFixtures.Annotator gives under `label`. */
  def inputs(values: List[Message],label: String): Vector[(ProblemPassages.Window,Json)] = inputs(values,_ => label)
  /** The same, where the decision of the window at each index is the one given under the label that `labels` names
    * for it. */
  def inputs(values: List[Message],labels: Int => String): Vector[(ProblemPassages.Window,Json)] = {
    val (source,annotator)=(ProblemPassages.Source(values),new Annotator(""))
    Iterator.unfold((ProblemPassages.State.start(UUID.randomUUID(),UUID.randomUUID()),0)) { (state,index) =>
      source.next(state.nextSource).map { window =>
        annotator.label=labels(index)
        val decision=annotator.annotate("a",window,state.carry).unsafeRunSync()
        ((window,Json.arr(window.sourceJson,state.carry.map(ProblemPassages.carryJson).getOrElse(Json.Null))),(ProblemPassages.accept(state,window,decision).state,index+1))
      }
    }.toVector
  }
  /** The decision that WindowReuseFixtures.Annotator gives a window under `label`, as a run stores it. */
  def decisionOf(window: ProblemPassages.Window,label: String): Json = CheckpointJson.decision(new Annotator(label).annotate("a",window,None).unsafeRunSync())
  /** The summary of the one passage that a decision of WindowReuseFixtures.Annotator opens. */
  def summary(window: ProblemPassages.Window,carried: Boolean,decision: Json): String = ProblemPassages.decode(window,carried,decision).parts.head.summary
  /** A session of owner `a` that a worker published as a lineage of three versions, each an append: `jobs` are the
    * jobs of the versions, `inputs` the inputs of the four windows of the published revision. Version 0 decided
    * windows 0 and 1. Version 1 begins at window 1, which the append left as it was, so its run holds that window by
    * a reference to version 0's decision, and decided window 2. Version 2 begins at window 2, which the append
    * filled, and decided windows 2 and 3. So windows 0, 1, 2 and 3 are governed by versions 0, 1, 2 and 2. Before
    * version 1's run began at its parent's last window, an attempt of its job left a decision of its own for the
    * input of window 0, with another output than version 0's: a decision that its run holds at a window which it did
    * not publish. */
  final case class Lineage(session: UUID,jobs: Vector[UUID],inputs: Vector[(ProblemPassages.Window,Json)])
  def lineage(s: ContractStore): Lineage = {
    val (annotator,vectors)=(new Annotator("goal"),new Vectors)
    val lane=ModelFixtures.worker(s.archive,annotator,vectors,s.config,new WorkerLog().logger)
    def decided: Int = calls(annotator,vectors)(assert(lane.once.unsafeRunSync()))._1
    val first=s.archive.ingest("a",request(messages(0,128)))
    assertEquals(decided,2)
    def appended(until: Int,revision: Int): IngestReceipt = s.archive.ingest("a",request(messages(0,until),Some(s.headSnapshot("a",first.sessionId).source),revision))
    val second=appended(138,1)
    val early=ArchiveStateFixtures.claim(s,"a",lease)
    val (window,unchanged)=inputs(messages(0,138),"goal").head
    s.archive.checkpoint(early,IndexCheckpoints.annotation(early,0,unchanged),decisionOf(window,"another"))
    s.advance((lease+1).seconds)
    assertEquals(decided,1)
    val third=appended(202,2)
    assertEquals(decided,2)
    assertEquals(s.references(second.jobId),Map((IndexingStage.Annotation,1,0)->(first.jobId,1,0)))
    assertEquals(List(first,second,third).map(receipt => s.job(receipt.jobId).state),List.fill(3)(JobState.Complete))
    Lineage(first.sessionId,Vector(first.jobId,second.jobId,third.jobId),inputs(messages(0,202),"goal"))
  }
}

/** Phase W's read of a window's decision and of what a job's source publishes, at the port, on the stores with
  * publications (docs/drafts/20261205-0900-chronicle-embedding-space-change-spec.md, U7.R9 to U7.R13: the published
  * generation's chain, which stored decision is a decision for an input, the order of the read, the reference it
  * records). A case accepts decisions under claims of the processes of its configurations, publishes, starts the
  * store under another embedding space (ContractStore.under) and asks the read window by window, saying itself
  * whether a window is of published content; what the read took is the reference of the job's run
  * (ContractStore.references). The states that no port writes (a reference whose named work has another output or
  * is of another session or annotation identity, a chain that is not whole, a run continued from another session)
  * are PublishedDecisionPostgresTest's, written by SQL. What a job does with the read's answers is the worker's
  * suites'. */
abstract class PublishedDecisionContract(adapter: StoreAdapter) extends munit.FunSuite {
  override val munitTimeout=adapter.caseBound(2.minutes)
  import ArchiveStateFixtures.claim
  import EmbeddingSpaceCases.{annotated,space,target}
  import PublishedDecisionCases.*
  import IndexCheckpoints.annotation
  protected def store(run: ContractStore => Unit): Unit = adapter.store(Fixtures.config())(run)
  private val decision=IndexingStage.Annotation

  test("U7.R9, U7.R10, U7.R12, N3: a job of another space takes a lineage of three versions window by window from the run of the version that governs each, a decision of its own and one held by reference, and never the decision that a later version's run holds at a window which it did not publish; each is recorded as a reference to the decision itself, which the run reads again") { store { s =>
    val made=lineage(s)
    val changed=s.under(space(s.config,"space-2")); val taken=claim(changed,"a",lease)
    assertEquals((taken.sessionId,taken.profile),(made.session,changed.config.profile))
    assertEquals(changed.archive.publishedContent(taken),Some(PublishedContent(published(changed,made.session),3,202)))
    val keys=made.inputs.zipWithIndex.map { case ((_,input),index) => annotation(taken,index,input) }
    val answers=keys.map(changed.archive.windowDecision(taken,_,true)).map {
      case WindowDecision.Reused(value) => value
      case other => fail(s"a published decision was to be taken: $other")
    }
    assertEquals(made.inputs.zip(answers).zipWithIndex.map { case (((window,_),answer),index) => summary(window,index>0,answer) },Vector("goal s0","goal s64","goal s128","goal s192"))
    assertEquals(changed.references(taken.jobId),Map((decision,0,0)->(made.jobs(0),0,0),(decision,1,0)->(made.jobs(0),1,0),(decision,2,0)->(made.jobs(2),2,0),(decision,3,0)->(made.jobs(2),3,0)))
    // The run's own references, to decisions of jobs of another profile: read as its accepted work.
    assertEquals(keys.map(changed.archive.checkpoint(taken,_)),answers.map(Some(_)))
    assertEquals(keys.map(changed.archive.windowDecision(taken,_,true)),answers.map(WindowDecision.Accepted(_)))
  }}

  test("U7.R9, U7.R10: a generation without a lineage, whose decisions carry no content hash, is taken whole") { store { s =>
    val session=new Session; val x=Vector.tabulate(3)(window => input(s"source $window","carry"))
    val first=session.next(s)
    x.indices.foreach(window => s.archive.checkpoint(first,plain(first,window,x(window)),value(s"published $window")))
    s.storePublication(first,Nil)
    val changed=s.under(space(s.config,"space-2")); val taken=claim(changed,"a",lease)
    assertEquals(x.indices.map(window => changed.archive.windowDecision(taken,annotation(taken,window,x(window)),true)).toList,x.indices.map(window => WindowDecision.Reused(value(s"published $window"))).toList)
    assertEquals(changed.references(taken.jobId),x.indices.map(window => (decision,window,0)->(first.jobId,window,0)).toMap)
    assertEquals(x.indices.map(window => changed.archive.checkpoint(taken,annotation(taken,window,x(window)))).toList,x.indices.map(window => Some(value(s"published $window"))).toList)
  }}

  test("N1, N2, N4 to N6, N9, N26: an expected window takes nothing but the published decision that is verified for its input, and answers what stood in its place, also where a run of a generation that the published one replaced holds a decision for the input; a window that is not expected takes by content hash a decision of the session's jobs under the profiles of its annotation identity, of another profile only when it is verified") { store { s =>
    val session=new Session; val x=Vector.tabulate(10)(window => input(s"source $window","carry")); val another=input("another source","carry")
    def content(label: String): Option[String] = Some(IndexCheckpoints.hash(Json.fromString(label)))
    val next=space(s.config,"space-2")
    // The first revision's job, whose generation the second revision's publication replaces: a run of the source
    // that is not of the published lineage. Its decisions are what a reference names, or what a content hash finds.
    val a=session.next(s)
    s.archive.checkpoint(a,plain(a,2,x(2)).copy(contentHash=content("window 2")),value("A2"))
    s.archive.checkpoint(a,plain(a,3,another).copy(contentHash=content("window 3")),value("A3"))
    s.archive.checkpoint(a,annotation(a,4,x(4)),value("A4"))
    s.archive.checkpoint(a,plain(a,8,x(8)).copy(contentHash=Some(IndexCheckpoints.content(next.profile,x(8)))),value("A8"))
    s.archive.checkpoint(a,annotation(a,9,x(9)),value("A9"))
    s.storePublication(a,Nil)
    val replaced=published(s,session.id)
    // Another source with the same text at the same position.
    s.archive.ingest("b",Fixtures.snapshot()); val b=claim(s,"b",lease)
    s.archive.checkpoint(b,annotation(b,7,x(7)),value("B7"))
    // The second revision's job publishes. Its run holds: at 0 and 1 a decision for another source and for another
    // carried passage; at 2 a reference that it recorded for another input, to a decision for the input; at 3 a
    // reference that it recorded for the input, to a decision for another input; at 4, 7, 8 and 9 nothing; at 5 a
    // decision for the input; at 6 a decision whose input hash was made with another profile id than its job has;
    // and at 19 a decision for another input under the content hash of the input of window 9.
    val q=session.next(s)
    s.archive.checkpoint(q,annotation(q,0,input("source 0.","carry")),value("Q0"))
    s.archive.checkpoint(q,annotation(q,1,input("source 1","another carry")),value("Q1"))
    assertEquals(s.archive.windowWork(q,plain(q,2,another).copy(contentHash=content("window 2"))),Some(WindowWork.Reused(value("A2"))))
    assertEquals(s.archive.windowWork(q,plain(q,3,x(3)).copy(contentHash=content("window 3"))),Some(WindowWork.Reused(value("A3"))))
    s.archive.checkpoint(q,annotation(q,5,x(5)),value("Q5"))
    s.archive.checkpoint(q,annotation(q,6,x(6)).copy(inputHash=IndexCheckpoints.key(q.runId,"another-profile-id",q.revisionBinding.id,q.snapshot.digest,decision,6,0,ProblemPassages.identity,x(6)).inputHash),value("Q6"))
    s.archive.checkpoint(q,annotation(q,19,another).copy(contentHash=Some(IndexCheckpoints.content(q.profile,x(9)))),value("Q19"))
    s.storePublication(q,Nil)
    val changed=s.under(next); val taken=claim(changed,"a",lease)
    assertEquals((taken.sessionId,taken.revision,changed.continuations.get((taken.jobId,taken.runId))),(session.id,q.revision,None))
    val generation=published(changed,session.id)
    assert(generation!=replaced)
    assertEquals(changed.archive.publishedContent(taken),Some(PublishedContent(generation,q.revision,q.messages.count)))
    def ask(window: Int,published: Boolean): WindowDecision = changed.archive.windowDecision(taken,annotation(taken,window,x(window)),published)
    val expected=Map(0->unmatched(generation,Held.Own,Matched.Nothing,true),1->unmatched(generation,Held.Own,Matched.Nothing,true),2->unmatched(generation,Held.Reference,Matched.Nothing,true),
      3->unmatched(generation,Held.Reference,Matched.Input,true),4->unmatched(generation,Held.Nothing,Matched.Nothing,false),6->unmatched(generation,Held.Own,Matched.Nothing,true),
      7->unmatched(generation,Held.Nothing,Matched.Nothing,false),8->unmatched(generation,Held.Nothing,Matched.Nothing,false),9->unmatched(generation,Held.Nothing,Matched.Nothing,false))
    assertEquals(expected.keys.toList.sorted.map(window => window->ask(window,true)),expected.toList.sortBy(_._1),"expected windows")
    assertEquals(changed.references(taken.jobId),Map.empty[(IndexingStage,Int,Int),(UUID,Int,Int)],"an expected window that takes nothing records nothing")
    // Not expected: the annotation model decides where neither the published run nor a content hash holds a decision
    // for the input: of another input (0 to 3), of another profile id (6), of another source (7), under the content
    // hash that the input has under another profile than its job's (8).
    assertEquals(List(0,1,2,3,6,7,8).map(window => window->ask(window,false)),List(0,1,2,3,6,7,8).map(_->WindowDecision.Undecided),"windows that are not expected")
    assertEquals(changed.references(taken.jobId),Map.empty[(IndexingStage,Int,Int),(UUID,Int,Int)])
    // By content hash: a decision of the earlier revision's job under the earlier profile (4); and (9) the published
    // run's candidate, which is not verified, is passed over for the next one.
    assertEquals(ask(4,false),WindowDecision.Reused(value("A4")))
    assertEquals(ask(9,false),WindowDecision.Reused(value("A9")))
    assertEquals(ask(5,true),WindowDecision.Reused(value("Q5")))
    assertEquals(changed.references(taken.jobId),Map((decision,4,0)->(a.jobId,4,0),(decision,5,0)->(q.jobId,5,0),(decision,9,0)->(a.jobId,9,0)))
    assertEquals(List(4,5,9).map(window => ask(window,true)),List("A4","Q5","A9").map(label => WindowDecision.Accepted(value(label))))
  }}

  test("N23, N25, N27, N29, U7.R11's order: published content keeps its published decisions where a run that the job continues, or a superseded job under a content hash, holds another for the same input, and fails where the published one is not verified or is not there; a window that is not of published content takes the continued run's decision before the content hash's, the decision itself where that run held a reference, and the content hash's where the continued run's is of another input; a rebuild's run takes none of them") { store { s =>
    val session=new Session; val x=Vector.tabulate(8)(window => input(s"source $window","carry")); val another=input("another source","carry")
    // Revision 1 is published: window 0 under a content hash, window 1 for another input, window 2 without a content
    // hash, and nothing at window 7.
    val first=session.next(s)
    s.archive.checkpoint(first,annotation(first,0,x(0)),value("published 0"))
    s.archive.checkpoint(first,annotation(first,1,another),value("published 1"))
    s.archive.checkpoint(first,plain(first,2,x(2)),value("published 2"))
    s.storePublication(first,Nil)
    // Revision 2's job, superseded: decisions under a content hash.
    val superseded=session.next(s)
    List(2,3,4,5,7).foreach(window => s.archive.checkpoint(superseded,annotation(superseded,window,x(window)),value(s"superseded $window")))
    // Revision 3's job is unfinished when the embedding space changes: decisions without a content hash, one for
    // another input, and a reference.
    val unfinished=session.next(s)
    List(0,1,4).foreach(window => s.archive.checkpoint(unfinished,plain(unfinished,window,x(window)),value(s"continued $window")))
    s.archive.checkpoint(unfinished,plain(unfinished,3,another),value("continued 3"))
    assertEquals(s.archive.windowWork(unfinished,annotation(unfinished,5,x(5))),Some(WindowWork.Reused(value("superseded 5"))))
    val changed=s.under(space(s.config,"space-2")); val taken=claim(changed,"a",lease)
    assertEquals(changed.continuations.get((taken.jobId,taken.runId)),Some((unfinished.jobId,unfinished.runId)))
    val generation=published(changed,session.id)
    def ask(of: Claim,window: Int,published: Boolean): WindowDecision = changed.archive.windowDecision(of,annotation(of,window,x(window)),published)
    // Windows 0 to 2 and 7 are of published content, the others are not.
    assertEquals(x.indices.map(window => window->ask(taken,window,window<3 || window==7)).toList,List(0->WindowDecision.Reused(value("published 0")),1->unmatched(generation,Held.Own,Matched.Nothing,true),
      2->WindowDecision.Reused(value("published 2")),3->WindowDecision.Reused(value("superseded 3")),4->WindowDecision.Reused(value("continued 4")),5->WindowDecision.Reused(value("superseded 5")),6->WindowDecision.Undecided,
      7->unmatched(generation,Held.Nothing,Matched.Nothing,false)))
    assertEquals(changed.references(taken.jobId),Map((decision,0,0)->(first.jobId,0,0),(decision,2,0)->(first.jobId,2,0),(decision,3,0)->(superseded.jobId,3,0),
      (decision,4,0)->(unfinished.jobId,4,0),(decision,5,0)->(superseded.jobId,5,0)))
    // The owner's rebuild gives the job another run, a member of its cohort: it takes no other run's work.
    changed.rebuild("a")
    val rebuilt=claim(changed,"a",lease)
    assertEquals((rebuilt.jobId,rebuilt.runId==taken.runId),(taken.jobId,false))
    assertEquals(changed.archive.publishedContent(rebuilt),None)
    val asked=for(window <- x.indices.toList; published <- List(true,false)) yield (window,published)
    assertEquals(asked.map((window,published) => (window,published)->ask(rebuilt,window,published)),asked.map(_->WindowDecision.Undecided))
    assertEquals(changed.references(rebuilt.jobId),Map.empty[(IndexingStage,Int,Int),(UUID,Int,Int)])
  }}

  test("N29, the published last window of a head ahead of its publication: the head left the window's input as it was and its unfinished job had decided it again; the published decision is taken, and the window beyond, whose input carries the passage of the published decision, takes nothing of the run that the job continues, which decided it after a decision of its own") { store { s =>
    import WindowReuseFixtures.{Annotator,Vectors,messages,request}
    val lane=ModelFixtures.worker(s.archive,new Annotator("goal"),new Vectors,s.config,new WorkerLog().logger)
    // Two full windows are published, as version 0 of a lineage whose last window is window 1.
    val first=s.archive.ingest("a",request(messages(0,128)))
    assert(lane.once.unsafeRunSync())
    assertEquals(s.job(first.jobId).state,JobState.Complete)
    // The head moves on by ten messages, a third window. Its job decides window 1 again, with another output, and
    // then window 2, and is unfinished when the embedding space changes.
    s.archive.ingest("a",request(messages(0,138),Some(s.headSnapshot("a",first.sessionId).source),1))
    val unfinished=claim(s,"a",lease)
    val (windows,again)=(inputs(messages(0,138),"goal"),inputs(messages(0,138),index => if(index==0) "goal" else "another"))
    assertEquals((again(1)._2,again(2)._2==windows(2)._2),(windows(1)._2,false),"window 1 has the published input for both; window 2's input follows the decision of window 1")
    List(1,2).foreach(index => s.archive.checkpoint(unfinished,annotation(unfinished,index,again(index)._2),decisionOf(again(index)._1,"another")))
    val changed=s.under(space(s.config,"space-2")); val taken=claim(changed,"a",lease)
    assertEquals(changed.continuations.get((taken.jobId,taken.runId)),Some((unfinished.jobId,unfinished.runId)))
    val content=changed.archive.publishedContent(taken).getOrElse(fail("the job reads its source's publication"))
    assertEquals(content,PublishedContent(published(changed,first.sessionId),1,128))
    // Of published content: the windows whose fragments are all of the published revision's messages.
    val ofPublished=windows.map((window,_) => window.fragments.forall(_.messagePosition<content.messages))
    assertEquals(ofPublished,Vector(true,true,false))
    val answers=windows.indices.map(index => changed.archive.windowDecision(taken,annotation(taken,index,windows(index)._2),ofPublished(index))).toList
    assertEquals(answers.zipWithIndex.map { case (WindowDecision.Reused(value),index) => summary(windows(index)._1,index>0,value); case (other,_) => other.toString },List("goal s0","goal s64",WindowDecision.Undecided.toString))
    assertEquals(changed.references(taken.jobId),Map((decision,0,0)->(first.jobId,0,0),(decision,1,0)->(first.jobId,1,0)))
  }}

  test("N7: a published generation of another annotation identity is no earlier publication: the job reads nothing of it, has no expected window, and takes no decision of a job of that identity, by position or by content hash") { store { s =>
    val first=s.config; val other=annotated(first,"another-annotation-model")
    val session=new Session; val x=input("source","carry")
    s.storePublication(session.next(s),Nil)
    // Rebuilt under another annotation identity, whose run decides the window for the input and publishes.
    val rebuilding=s.under(other)
    rebuilding.rebuild("a")
    val rebuilt=claim(rebuilding,"a",lease)
    rebuilding.archive.checkpoint(rebuilt,annotation(rebuilt,0,x),value("another annotation identity"))
    rebuilding.storePublication(rebuilt,Nil)
    // The owner is back on the first profile without a backfill, and the session has a later revision under it.
    val back=s.under(first)
    back.retarget("a",first.profile)
    session.next(back)
    val changed=back.under(space(first,"space-2")); val taken=claim(changed,"a",lease)
    assertEquals((target(changed,"a")._1,taken.profile,taken.sessionId),(changed.config.profile,changed.config.profile,session.id))
    assertEquals(changed.archive.publishedContent(taken),None)
    List(true,false).foreach(published => assertEquals(changed.archive.windowDecision(taken,annotation(taken,0,x),published),WindowDecision.Undecided,s"published $published"))
    assertEquals(changed.references(taken.jobId),Map.empty[(IndexingStage,Int,Int),(UUID,Int,Int)])
  }}

  test("U7.R11, a job of its publication's own profile where a second embedding space is registered: it takes by content hash the decision of the earlier profile that its publication holds by reference, and nothing by position: where the decision behind a window has no content hash the annotation model decides and no reference is recorded") { store { s =>
    val session=new Session; val x=Vector(input("source 0","carry"),input("source 1","carry"))
    val first=session.next(s)
    s.archive.checkpoint(first,annotation(first,0,x(0)),value("with a content hash"))
    s.archive.checkpoint(first,plain(first,1,x(1)),value("without a content hash"))
    s.storePublication(first,Nil)
    val changed=s.under(space(s.config,"space-2")); val again=claim(changed,"a",lease)
    assertEquals(x.indices.map(window => changed.archive.windowDecision(again,annotation(again,window,x(window)),true)).toList,List("with a content hash","without a content hash").map(label => WindowDecision.Reused(value(label))))
    changed.storePublication(again,Nil)
    // A later revision under the deployment's profile.
    val later=session.next(changed)
    assertEquals(changed.archive.publishedContent(later),Some(PublishedContent(published(changed,session.id),again.revision,again.messages.count)))
    for(published <- List(true,false)) {
      assertEquals(changed.archive.windowDecision(later,annotation(later,1,x(1)),published),WindowDecision.Undecided,s"published $published")
      assertEquals(changed.references(later.jobId),Map.empty[(IndexingStage,Int,Int),(UUID,Int,Int)])
    }
    assertEquals(changed.archive.windowDecision(later,annotation(later,0,x(0)),true),WindowDecision.Reused(value("with a content hash")))
    assertEquals(changed.references(later.jobId),Map((decision,0,0)->(first.jobId,0,0)))
  }}

  test("U7.R11, step 4: accepted work of the stage Annotation at another part than 0 is no decision, and the lookup by content hash does not take it where a job of the claim's own profile holds it under the input hash and the content hash of the window's input; the window is undecided, or takes the next candidate, which is a decision") { store { s =>
    // A second embedding space of the store's annotation identity is registered, and no owner's target moves.
    s.register(space(s.config,"space-2"))
    val session=new Session; val x=Vector(input("source 0","carry"),input("source 1","carry"))
    val first=session.next(s)
    s.archive.checkpoint(first,annotation(first,1,x(1)),value("a decision"))
    // The newer revision's job holds part 1 of both windows, each as a decision for the window's input would be
    // stored but for its part: no writer stores such work.
    val second=session.next(s)
    x.indices.foreach(window => s.archive.checkpoint(second,annotation(second,window,x(window)).copy(part=1),value(s"part 1 of window $window")))
    val third=session.next(s)
    assertEquals(x.indices.map(window => s.archive.windowDecision(third,annotation(third,window,x(window)),false)).toList,List(WindowDecision.Undecided,WindowDecision.Reused(value("a decision"))))
    assertEquals(s.references(third.jobId),Map((decision,1,0)->(first.jobId,1,0)))
  }}

  test("U7.R13's read, and the read of a decision where one embedding space is registered: the published generation of a profile of the claim's annotation identity, for a claim of its revision and of a later revision of its epoch, with the published revision's message count; nothing before a publication and for a revision of another epoch; a decision is read as windowWork reads it, whatever the caller says of the window; both under the claim's authority, and a decision by a decision's key alone") { store { s =>
    import WindowReuseFixtures.{message,messages,request}
    val x=Vector(input("source 0","carry"),input("source 1","carry"))
    val first=s.archive.ingest("a",request(messages(0,3)))
    def appended(values: List[Message],revision: Int): IngestReceipt = { s.advance((lease+1).seconds); s.archive.ingest("a",request(values,Some(s.headSnapshot("a",first.sessionId).source),revision)) }
    val unpublished=claim(s,"a",lease)
    assertEquals(s.archive.publishedContent(unpublished),None)
    s.archive.checkpoint(unpublished,annotation(unpublished,0,x(0)),value("first"))
    s.storePublication(unpublished,Nil)
    val generation=published(s,first.sessionId)
    assertEquals(intercept[DomainError](s.archive.publishedContent(unpublished)).code,"stale-claim")
    assertEquals(intercept[DomainError](s.archive.windowDecision(unpublished,annotation(unpublished,0,x(0)),false)).code,"stale-claim")
    // The same revision: the owner's retry of the Complete job.
    s.retry(first.jobId)
    val same=claim(s,"a",lease)
    assertEquals((same.jobId,same.runId==unpublished.runId),(first.jobId,false))
    assertEquals(s.archive.publishedContent(same),Some(PublishedContent(generation,1,3)))
    // A later revision of the epoch, which holds more messages.
    appended(messages(0,5),1)
    val later=claim(s,"a",lease)
    assertEquals(s.archive.publishedContent(later),Some(PublishedContent(generation,1,3)))
    for(published <- List(true,false)) assertEquals(s.archive.windowDecision(later,annotation(later,1,x(1)),published),WindowDecision.Undecided,s"published $published")
    assertEquals(s.archive.windowDecision(later,annotation(later,0,x(0)),true),WindowDecision.Reused(value("first")))
    assertEquals(s.references(later.jobId),Map((decision,0,0)->(first.jobId,0,0)))
    assertEquals(s.archive.windowDecision(later,annotation(later,0,x(0)),false),WindowDecision.Accepted(value("first")))
    List(annotation(later,0,x(0)).copy(part=1),IndexCheckpoints.key(later,IndexingStage.Embedding,0,0,"synthetic-space",x(0))).foreach(key => assertEquals(intercept[DomainError](s.archive.windowDecision(later,key,false)).code,"internal",key.toString))
    // A revision of another epoch: the session's content replaced.
    appended(List(message("z0",0,"another session")),2)
    val replaced=claim(s,"a",lease)
    assertEquals((replaced.revision,s.archive.publishedContent(replaced)),(3,None))
  }}

  test("U7.R13's read, for a revision of another epoch that holds as many messages as the published revision, and for one that holds more: nothing of the publication is of the claim's content, under the publication's own profile and for a job of another embedding space, and the read of its first window takes nothing") { store { s =>
    import WindowReuseFixtures.{message,request}
    /** `count` messages of a content of its own: no message of it is a message of another content. */
    def content(name: String,count: Int): List[Message] = List.tabulate(count)(position => message(s"$name$position",position,s"message $position of the $name content"))
    val published=content("published",1)
    /** A session of `owner` published at a revision of one message, with a decision of its one window, whose content
      * is then replaced by `replacement`: a revision that continues nothing of the published one, so of an epoch of
      * its own, whatever number of messages it holds. */
    def replaced(owner: String,replacement: List[Message]): IngestReceipt = {
      val first=s.archive.ingest(owner,request(published))
      val publishing=claim(s,owner,lease)
      s.archive.checkpoint(publishing,annotation(publishing,0,inputs(published,"goal").head._2),value("published"))
      s.storePublication(publishing,Nil)
      s.archive.ingest(owner,request(replacement,Some(s.headSnapshot(owner,first.sessionId).source),1))
    }
    val replacements=List("a" -> content("equal",published.size),"b" -> content("longer",published.size+1))
    val heads=replacements.map((owner,replacement) => replaced(owner,replacement))
    /** The claims of both heads under the process of `of`: nothing of either publication is of the claim's content,
      * and the read of the first window, as a worker makes it for a window that is not of published content, takes
      * nothing and records nothing. */
    def unpublished(of: ContractStore,clue: String): Unit = {
      val taken=replacements.map((owner,_) => claim(of,owner,lease))
      assertEquals(taken.map(head => (head.sessionId,head.revision,head.messages.count)),heads.zip(replacements).map((head,replacement) => (head.sessionId,2,replacement._2.size)),clue)
      assertEquals(taken.map(of.archive.publishedContent),List(None,None),s"$clue: what is published of the claim's content, for as many messages and for more")
      assertEquals(taken.zip(replacements).map((head,replacement) => of.archive.windowDecision(head,annotation(head,0,inputs(replacement._2,"goal").head._2),false)),List.fill(2)(WindowDecision.Undecided),clue)
      assertEquals(taken.map(head => of.references(head.jobId)),List.fill(2)(Map.empty[(IndexingStage,Int,Int),(UUID,Int,Int)]),clue)
    }
    unpublished(s,"under the publication's own profile")
    unpublished(s.under(space(s.config,"space-2")),"a job of another embedding space")
  }}
}
final class PublishedDecisionDummyTest extends PublishedDecisionContract(MemoryAdapter)
