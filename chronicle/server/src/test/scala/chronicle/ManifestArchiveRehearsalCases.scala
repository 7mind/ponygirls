package chronicle

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import chronicle.api.*
import java.util.UUID
import scala.collection.mutable
import scala.concurrent.duration.*
import scala.util.{Failure,Try}
import ManifestArchiveBaselineFixtures.*
import ManifestArchiveBaselineRunner.*
import ManifestArchiveInterfaces.Surface
import Surface.{Cards,Table}

private[chronicle] abstract class ManifestArchiveRehearsalCases extends ManifestArchiveBaselineCases {
  override protected def door(store: Backend): Request = {
    val settings = SearchDoor.SharedIndex(ArchiveSearchPolicy.statementDeadlineMillis.millis,SearchDoor.Scan.Exact)
    val joined = store.reads match {
      case Reads.Memory(storage) => ManifestArchiveRanks.memory(storage,settings,store.readClock)
      case Reads.Postgres(read) => ManifestArchiveRanks.postgres(new PostgresArchive(read,store.config),
        store.config.indexingPolicy,settings,store.readClock)
    }
    sharedRequest(joined,store.index.producerSessions)
  }

  private def sharedRequest(joined: ManifestArchiveInterfaces.Joined,producer: (String,String,ReadBudget) => List[ProducerSession]): Request = {
    val archive = new ManifestArchiveDoor(joined,producer)
    (surface,reader,q,budget,lookup) => refused {
      def execute[A](plan: ManifestArchiveDoor.Prepared[A]): A = {
        val vectors = TestApplication.embed(plan,(_,text) => IO.fromOption(lookup(text))(DomainError("unavailable","fixture vector absent"))).unsafeRunSync()
        plan.execute(reader,vectors)
      }
      surface match {
        case Table => ArchiveSearchResult(execute(archive.planBrowse(reader,q)),Nil)
        case Cards => execute(archive.planSearch(reader,q,budget))
      }
    }
  }

  private def legacyDoor(store: Backend): Request = legacy(store.index)

  // Compare generated identities through the write oracle, not through the other door's row positions.
  private case class View(revision: Int,generation: Option[Either[UUID,Int]])
  private case class Projected(head: SessionInfo,headView: View,published: Option[View],matched: Option[View],
      lastTimestamp: Option[String],messageCount: Int,tags: List[String],job: Option[JobInfo],format: Option[PassageFormat])
  private case class Place(view: View,span: Span,kind: ArchiveMatchKind,operand: String,summary: Option[String])
  private case class AnswerPage(total: Long,scope: ArchiveTextScope,window: Option[Int],ranked: Boolean,more: Boolean,
      rows: List[(String,Projected)],evidence: List[(String,List[Place])]) {
    def shape = (total,scope,window,ranked,more,rows.size,evidence.size)
    def byRole = (rows.sortBy(_._1),evidence.sortBy(_._1))
    def evidenceFollowsRows: Boolean = evidence.map(_._1)==rows.map(_._1).filter(evidence.map(_._1).contains)
  }
  private case class Seen(step: Step,answer: Either[String,AnswerPage])
  private class Trace(c: Corpus,sharedPlant: Boolean) {
    val sent = mutable.LinkedHashMap.empty[(String,Surface,Int),Seen]
    def record(step: Step): Unit = {
      val prefix = (step.label,step.surface)
      val occurrence = sent.keysIterator.count(k => (k._1,k._2)==prefix)+1
      val plants = c.all.map(p => p.id -> p).toMap
      def role(id: UUID): String = plants.get(id).fold(s"unplanted:$id")(_.role)
      def view(id: UUID,v: ContentView): View = View(v.revision,v.generationId.map(g =>
        if(sharedPlant) Left(g) else c.publications(id).indexOf(v) match {
          case -1 => Left(g)
          case n => Right(n)
        }))
      val answer = step.observation.answer.left.map(_.code).map { result =>
        val rows = result.page.rows.map { r =>
          val id = r.head.id
          val p = plants.getOrElse(id,fail(s"unplanted row $id for ${step.label}"))
          assertEquals((r.head.view,r.head.revision),(p.head,p.head.revision),s"head revision for ${p.role}")
          val source = if(!sharedPlant && r.head.source==p.request.source) r.head.source.copy(collectorNamespace=p.role) else r.head.source
          val head = if(sharedPlant) r.head else r.head.copy(id=normalizedId,source=source,view=r.head.view.copy(generationId=None))
          val job = r.headJob.map { j =>
            // Job UUIDs have different allocations in the two plants. Check the write or claim identity before erasing them.
            assertEquals((j.sessionId,j.revision),(id,p.head.revision),s"job attribution for ${p.role}")
            val expected = c.jobIdentity(id,p.head.revision,step.deployment)
              .getOrElse(fail(s"missing fixture job identity for ${p.role} at ${step.label}"))
            assertEquals(j.id,expected,s"job identity for ${p.role} at ${step.label}")
            if(sharedPlant) j else j.copy(id=normalizedId,sessionId=normalizedId)
          }
          p.role -> Projected(head,view(id,r.head.view),r.publishedView.map(view(id,_)),r.matchedView.map(view(id,_)),
            r.lastTimestamp,r.messageCount,r.tags,job,r.publishedFormat)
        }
        val evidence = result.evidence.map(e => role(e.sessionId) -> e.matches.map(m =>
          Place(view(e.sessionId,m.view),m.span,m.kind,m.operand,m.summary)))
        val page = result.page
        AnswerPage(page.total,page.textScope,page.annChunkLimitPerOperand,page.relevanceOrdered,page.nextCursor.nonEmpty,rows,evidence)
      }
      sent((step.label,step.surface,occurrence)) = Seen(step,answer)
    }
  }
  private val normalizedId = new UUID(0L,0L)

  private type Observed = List[((String,Surface,Int),Seen)]
  private type Replay = (Observed,Try[Unit])

  private def collect(name: String,corpus: Corpus,side: Door,request: Backend => Request,sharedPlant: Boolean)
      (run: Driver => Unit): Replay = {
    val trace = new Trace(corpus,sharedPlant)
    val drive = new Driver(name,corpus.backend,corpus,request,side,trace.record)
    val verdict = Try { try run(drive) finally drive.fixture() }
    (trace.sent.toList,verdict)
  }

  override protected def unchangedRun[A](name: String,plant: Corpus => A)(run: (A,Driver) => Unit): Unit = backend { store =>
    val corpus = new Corpus(store)
    val seeded = plant(corpus)
    val left = collect(name,corpus,Door.Legacy,legacyDoor,true)(run(seeded,_))
    val right = collect(name,corpus,Door.Shared,door,true)(run(seeded,_))
    compareReplays(left,right)
  }

  // Mutating scenarios (including the admission callback and deployment retarget) each get a fresh plant.
  override protected def scenarioRun(name: String)(run: (Corpus,Driver) => Unit): Unit = {
    def replay(side: Door,request: Backend => Request): Replay = {
      var observed = List.empty[((String,Surface,Int),Seen)]
      val verdict = Try { backend { store =>
        val corpus = new Corpus(store)
        val (trace,result) = collect(name,corpus,side,request,false)(run(corpus,_))
        observed = trace
        result.get
      }}
      (observed,verdict)
    }
    compareReplays(replay(Door.Legacy,legacyDoor),replay(Door.Shared,door))
  }

  private def compareReplays(left: Replay,right: Replay): Unit = {
    val findings = compare(left._1,right._1)
    val errors = List(Door.Legacy -> left._2,Door.Shared -> right._2).collect { case (side,Failure(e)) => side -> e }
    if(findings.nonEmpty) fail((findings ++ errors.map((side,e) => s"$side planted check: ${e.getMessage}")).mkString("\n"))
    errors.headOption.foreach { case (_,e) => throw e }
  }

  // UUID ties can straddle different pages on separately planted live heads. Assert each walk's
  // exact UUID order in the scenario, and compare the payloads by role across the complete walk.
  private def uuidWalk(label: String): Boolean = label.matches("title-[0-9]+")
  private val repeatedTitleAnchor = Set("before-purge","column-to-fallback")
  // These are list/fallback relevance requests, not clause ranking. Compare membership and per-role
  // payloads, with evidence in row order on each door. Cursor-walk order and scores remain in the trace.
  private val listOrdering = Set("one-typed-value","separate-terms","textless-alternative","not-over-raw-heads")
  private def listWalk(label: String): Boolean = label=="legacy-list-score" || label.startsWith("list-score-seek-")

  private def describe(s: Seen): String = s.answer.fold(code => s"refusal $code",p =>
    s"${p.shape} roles=${p.rows.map(_._1)} evidence=${p.evidence}")

  private def compare(left: Observed,right: Observed): List[String] = {
    val issues = List.newBuilder[String]
    val a = left.toMap; val b = right.toMap
    for(key <- (a.keySet++b.keySet).toList.sortBy((label,surface,n) => (label,surface.toString,n))) {
      (a.get(key),b.get(key)) match {
        case (Some(l),Some(r)) =>
          val (x,y) = (l.step,r.step)
          val request = s"$key reader=${x.reader} ${x.query.copy(cursor=None)}; cursor ${x.query.cursor.map(decoded)} / ${y.query.cursor.map(decoded)}"
          def finding(reason: String): Unit = issues += s"FINDING $request: $reason; Legacy ${describe(l)}; Shared ${describe(r)}"
          if(x.deployment!=y.deployment || x.reader!=y.reader || x.query.copy(cursor=None)!=y.query.copy(cursor=None) ||
            x.query.cursor.isDefined!=y.query.cursor.isDefined)
            finding("requests differ")
          if(x.observation.lookups!=y.observation.lookups) finding(s"vector lookups ${x.observation.lookups} / ${y.observation.lookups}")
          (l.answer,r.answer) match {
            case (Right(_),Right(_)) if x.label.startsWith("D8-") && x.label!="D8-title" => ()
            case (Right(p),Right(q)) =>
              if(p.shape!=q.shape) finding("page shape differs (total/scope/window/relevance/next/rows/evidence)")
              if(!p.evidenceFollowsRows || !q.evidenceFollowsRows) finding("evidence entries do not follow the delivered rows")
              val label = x.label
              if(listOrdering(label)) {
                if(p.byRole!=q.byRole) finding(s"list payload differs: ${payloadDifference(p,q)}")
              } else if(!uuidWalk(label) && !listWalk(label) && !repeatedTitleAnchor(label)) {
                if(p.rows!=q.rows || p.evidence!=q.evidence) finding(s"ordered payload differs: ${payloadDifference(p,q)}")
              }
            case (Left(lc),Left(rc)) if lc==rc => ()
            case _ => finding("outcomes differ")
          }
        case (x,y) => issues += s"unpaired request $key: Legacy ${x.map(describe)}; Shared ${y.map(describe)}"
      }
    }
    def acrossWalk(observed: Observed) = observed.flatMap { (_,s) =>
      val label = s.step.label
      for {
        group <- Option.when(uuidWalk(label))("title").orElse(Option.when(listWalk(label))("list-score"))
        page <- s.answer.toOption
      } yield group -> page
    }.groupMap(_._1)(_._2).view.mapValues { pages =>
      (pages.flatMap(_.rows).sortBy(_._1),pages.flatMap(_.evidence).sortBy(_._1))
    }.toMap
    val (walkA,walkB) = (acrossWalk(left),acrossWalk(right))
    for(group <- (walkA.keySet++walkB.keySet).toList.sorted if walkA.get(group)!=walkB.get(group))
      issues += s"FINDING $group walk payload differs: Legacy ${walkA.get(group)}; Shared ${walkB.get(group)}"
    issues.result()
  }

  private def payloadDifference(p: AnswerPage,q: AnswerPage): String = {
    val x = p.rows.toMap; val y = q.rows.toMap
    (x.keySet intersect y.keySet).toList.sorted.filter(k => x(k)!=y(k)).map(k => s"$k Legacy=${x(k)} Shared=${y(k)}").mkString("; ")
  }

  protected def heldBackend: PiecesPreparationContract.Backend

  test("rollback: replay the same earlier held installation, including its publication pins and ranked cursors") {
    import HeldArchiveReplay.{direction,joined,lane,legacyIndex,legacyState,ordinary,plant,prepare,verifier}
    import PiecesPreparationContract.{Owner,request,rows}
    import ponygirls.retrieval.ValueCorpus
    val load=java.lang.management.ManagementFactory.getOperatingSystemMXBean.getSystemLoadAverage
    val a=PiecesCarryFixture.config
    val b=a.copy(embedding=a.embedding.copy(revision="archive-replay-other-space"))
    println(s"RR load held Archive replay: $load")
    heldBackend.use(a,SpaceForm.Piece) { f =>
      val state=plant(f,a)
      val id=state.id; val published=state.published
      val generation=published.generationId.get
      val raw=PublicationFixtures.request(List(PublicationFixtures.message("later",0,"aheadonly")),Some(state.source),published.revision)
      val ingested=f.archive.ingest(Owner,raw.copy(metadata=raw.metadata.copy(title="A restored")))
      assertEquals(ingested.sessionId,id)
      val head=ContentView(ingested.revision,None)
      assertNotEquals(head.revision,published.revision)
      assertEquals(f.readIndex((pieces,_)=>pieces.manifestHead(id.toString)),None)

      val inB=f.startTransitionProfile(b)._1
      val l=lane(inB)
      val installed=new HeldRestoreSwitch(l).install(prepare(l,id))
      assertEquals(installed.binding.source.generation,generation)
      assertEquals(installed.binding.source.revision,published.revision)
      val findings=mutable.ListBuffer.empty[HeldSearchVerify.Finding]
      assert(new HeldSearchVerify(verifier(inB),IO.unit,2).run(x=>{findings+=x; ()}).unsafeRunSync())
      val where=HeldSearchVerify.Address.Publication(id.toString,None,Some(state.pieces.size))
      assertEquals(findings.toList,List(HeldSearchVerify.Finding(where,HeldSearchVerify.Result.HeldResolvedPrefix)))

      def shared(archive: SessionArchive,c: Config): Request = {
        val index=legacyIndex(archive,c)
        sharedRequest(joined(archive,c),index.producerSessions)
      }
      def reopenedLegacy(archive: SessionArchive,c: Config): Request = legacy(legacyIndex(archive,c))
      def execute(door: Request,surface: Surface,q: ArchiveQuery,vectors: Vectors = _ => Some(direction)) = {
        val looked=List.newBuilder[String]
        val result=door(surface,Owner,q,ReadBudget.unrestricted,text=>{ looked+=text; vectors(text) })
        (result,looked.result())
      }
      def ok(door: Request,surface: Surface,q: ArchiveQuery): ArchiveSearchResult =
        execute(door,surface,q)._1.fold(error=>fail(s"$surface ${q.expression}: ${error.code}"),identity)
      def shape(r: ArchiveSearchResult)=(r.page.total,r.page.textScope,r.page.annChunkLimitPerOperand,r.page.relevanceOrdered,r.page.nextCursor.nonEmpty)
      def delivered(r: ArchiveSearchResult)=(r.page.rows,r.evidence,shape(r))
      def empty(r: ArchiveSearchResult): Unit=assertEquals((r.page.rows,r.page.total,r.evidence),(Nil,0L,Nil))
      val semantic=ArchiveQuery("mode:semantic observation",ArchiveSort.LastTimestamp,SortDirection.Desc,None,1,true)
      val lexical=ArchiveQuery(s"mode:lexical ${state.oldWord}",ArchiveSort.Title,SortDirection.Asc,None,10,false)
      val page=ManifestArchiveRules.page(Table,Owner,lexical)
      val sharedB=shared(inB,b); val legacyB=reopenedLegacy(inB,b)
      for(surface <- List(Table,Cards)) {
        val restored=ok(sharedB,surface,lexical)
        assertEquals(restored.page.total,1L)
        assertEquals(restored.page.rows.map(r=>(r.head.id,r.head.view,r.publishedView,r.matchedView)),List((id,head,Some(published),Some(published))))
        if(surface==Cards) assertEquals(restored.evidence.flatMap(_.matches.map(m=>(m.view,m.span.messageId))),List(published->state.pieces.head.message))
        // D8: the old door looks at the raw body; the shared door finds the restored body.
        empty(ok(legacyB,surface,lexical))
        val ahead=lexical.copy(expression="mode:lexical aheadonly")
        empty(ok(sharedB,surface,ahead))
        val rawAnswer=ok(legacyB,surface,ahead)
        assertEquals(rawAnswer.page.rows.map(r=>(r.head.id,r.matchedView)),List(id->Some(head)))
        if(surface==Cards) assertEquals(rawAnswer.evidence.flatMap(_.matches.map(m=>(m.view,m.span.messageId))),List(head->"later"))
        empty(ok(sharedB,surface,semantic)); empty(ok(legacyB,surface,semantic))
      }
      println("held-replay D8: Table/Cards shared publication-only old word, legacy raw-only ahead word")
      joined(inB,b).joined(Owner,page,ReadBudget.unrestricted) { read =>
        state.pieces.zipWithIndex.foreach { (piece,slot) =>
          val address=ManifestArchiveInterfaces.Address(ValueCorpus.Publications,id,installed.head.pin.version,Some(installed.head.pin.id),installed.life,slot,piece.id.toString)
          val bound=read.hydration.bind(address)
          assertEquals((bound.view,bound.tieOrdinal),(published,piece.tie))
        }
      }

      // Return to A without rewriting the installation or its vectors. The second row is an
      // ordinary A publication with a distinct score, so both ranked doors issue a real cursor.
      val again=f.startTransitionProfile(a)._1
      val other=ordinary(f,again,a)
      val common=shared(again,a); val firstLegacy=reopenedLegacy(again,a)
      def unchanged = (l.read(id,None)(v=>(v.journal.current,v.index.manifestHead(id.toString),
        v.index.incarnation(id.toString),v.index.stageStatus(installed.token.stage))),f.archive.session(Owner,id),
        f.transitionJob(ingested.jobId),legacyState(again,state))
      val before=unchanged
      assertEquals(before._1._1.flatMap(_.receipt),Some(installed))
      val column=ArchiveQuery("",ArchiveSort.Title,SortDirection.Asc,None,1,false)
      def token(r: ArchiveSearchResult)=r.page.nextCursor.getOrElse(fail("expected a genuine next cursor"))
      val ranked=List(Table,Cards).map { surface =>
        val prior=ok(firstLegacy,surface,semantic); val current=ok(common,surface,semantic)
        assertEquals(delivered(current),delivered(prior))
        assertEquals(current.page.rows.map(r=>(r.head.id,r.matchedView)),List(id->Some(published)))
        if(surface==Cards) {
          val evidence=current.evidence.flatMap(_.matches)
          val expected=state.pieces.sortBy(p=>(p.tie.isEmpty,p.tie)).take(2)
          assertEquals(evidence.map(m=>(m.view,m.span.messageId)),expected.map(p=>published->p.message))
          assert(evidence.forall(_.kind==ArchiveMatchKind.Semantic))
        }
        (surface,prior,current)
      }
      val leftColumn=ok(firstLegacy,Table,column); val rightColumn=ok(common,Table,column)
      assertEquals(delivered(leftColumn),delivered(rightColumn))
      assertEquals(rightColumn.page.rows.map(_.head.id),List(id))

      val rollback=reopenedLegacy(again,a)
      for((surface,prior,current) <- ranked) {
        for((reader,foreign) <- List(rollback->token(current),common->token(prior))) {
          val (refused,looked)=execute(reader,surface,semantic.copy(cursor=Some(foreign)),missingVectors)
          assertEquals(refused.left.toOption.map(_.code),Some("invalid")); assertEquals(looked,Nil)
        }
        assertEquals(delivered(ok(rollback,surface,semantic)),delivered(prior))
        val last=ok(rollback,surface,semantic.copy(cursor=Some(token(prior))))
        val sharedLast=ok(common,surface,semantic.copy(cursor=Some(token(current))))
        assertEquals(delivered(last),delivered(sharedLast))
        assertEquals(last.page.rows.map(_.head.id),List(other)); assertEquals(last.page.nextCursor,None)
      }
      val rollbackSuffix=ok(rollback,Table,column.copy(cursor=Some(token(rightColumn))))
      val sharedSuffix=ok(common,Table,column.copy(cursor=Some(token(leftColumn))))
      assertEquals(delivered(rollbackSuffix),delivered(sharedSuffix))
      assertEquals(rollbackSuffix.page.rows.map(_.head.id),List(other)); assertEquals(rollbackSuffix.page.nextCursor,None)
      assertEquals(unchanged,before)
    }
  }

  test("rollback: exchange genuine ranked and column cursors between reader handles") { backend { store =>
    val c = new Corpus(store)
    val plants = List("C","A","B").zipWithIndex.map { (title,i) =>
      c.publish(s"entry-$title",s"Ledger $title",List(Note(s"wordless passage $i",angle(0.1*(i+1)))),
        time=Some(java.time.Instant.parse(epoch).plusSeconds(i.toLong).toString))
    }
    val name = "rollback on unchanged plant (reader replacement, not a process restart)"
    val doors = List(Door.Legacy -> legacyDoor,Door.Shared -> door)
    def open(side: Door,make: Backend => Request): Driver = new Driver(name,store,c,make,side,_ => ())
    val drivers = doors.map((side,make) => open(side,make))
    def ok(o: Observation): ArchiveSearchResult = o.answer.fold(error => fail(s"rollback refusal: ${error.code}"),identity)
    def suffix(d: Driver,label: String,surface: Surface,q: ArchiveQuery,first: Option[String],count: Int): List[ArchiveSearchResult] = {
      var next = first
      List.tabulate(count) { i =>
        val result = ok(d(s"$label-${i+1}",surface,q.copy(cursor=next)))
        assertEquals(result.page.rows.size,1)
        assertEquals(result.page.total,plants.size.toLong)
        next = result.page.nextCursor
        assertEquals(next.nonEmpty,i+1<count)
        result
      }
    }
    def rejected(o: Observation,code: String): Unit = {
      assertEquals(o.lookups,Nil)
      assertEquals(o.answer.left.toOption.map(_.code),Some(code))
    }
    def entryIds(pages: List[ArchiveSearchResult]): List[UUID] = pages.flatMap(_.page.rows.map(_.head.id))
    def shape(p: ArchiveSearchResult) = (p.page.total,p.page.textScope,p.page.annChunkLimitPerOperand,
      p.page.relevanceOrdered,p.page.nextCursor.nonEmpty)
    def delivered(p: ArchiveSearchResult) = (p.page.rows,p.evidence,shape(p))
    val size = plants.size
    try {
      for(surface <- List(Table,Cards)) {
        val q = ArchiveQuery("mode:semantic compass",ArchiveSort.LastTimestamp,SortDirection.Desc,None,1,true)
        val walks = drivers.map(suffix(_,"ranked-native",surface,q,None,size))
        walks.foreach(pages => assertEquals(entryIds(pages).sorted,plants.map(_.id).sorted))
        val replacements = doors.map((side,make) => open(side,make))
        val attempts = replacements.zipWithIndex.map { (replacement,i) =>
          val original = walks(1-i).head.page.nextCursor.getOrElse(fail("missing ranked token to exchange"))
          replacement("ranked-foreign",surface,q.copy(cursor=Some(original)))
        }
        attempts.foreach(rejected(_,"invalid"))
        for((replacement,i) <- replacements.zipWithIndex) {
          val restarted = suffix(replacement,"ranked-restart",surface,q,None,size)
          assertEquals(restarted.map(delivered),walks(i).map(delivered))
        }
        if(surface==Cards) {
          assertEquals(entryIds(walks.head),plants.map(_.id))
          assertEquals(walks(1).map(delivered),walks.head.map(delivered))
        } else {
          val projected = walks.map(_.flatMap(_.page.rows).sortBy(_.head.id))
          assertEquals(projected(1),projected.head)
          assertEquals(walks(1).map(shape),walks.head.map(shape))
        }
      }
      val column = ArchiveQuery("",ArchiveSort.Title,SortDirection.Asc,None,1,false)
      val walks = drivers.map(suffix(_,"column-native",Table,column,None,size))
      val expected = plants.sortBy(_.request.metadata.title)
      walks.foreach(pages => assertEquals(entryIds(pages),expected.map(_.id)))
      val tokens = walks.map(_.head.page.nextCursor.getOrElse(fail("missing column token to exchange")))
      for(i <- drivers.indices) {
        val transfer = suffix(drivers(i),"column-foreign",Table,column,Some(tokens(1-i)),size-1)
        assertEquals(transfer.map(delivered),walks(i).tail.map(delivered))
        assertEquals(transfer.map(delivered),walks(1-i).tail.map(delivered))
      }
      c.purge(expected.head)
      for(i <- drivers.indices) rejected(drivers(i)("column-foreign-purged",Table,column.copy(cursor=Some(tokens(1-i)))),"conflict")
    } finally drivers.foreach(_.fixture())
  }}
}
