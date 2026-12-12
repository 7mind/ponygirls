package chronicle

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import chronicle.api.*
import java.util.UUID
import scala.collection.mutable
import scala.concurrent.duration.*
import scala.util.{Failure,Success,Try}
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
    val archive = new ManifestArchiveDoor(joined,store.index.producerSessions)
    (surface,reader,q,budget,lookup) => refused {
      def execute[A](plan: ManifestArchiveDoor.Prepared[A]): A = {
        val vectors = plan.embed((_,text) => IO.fromOption(lookup(text))(DomainError("unavailable","fixture vector absent"))).unsafeRunSync()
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
  private class Trace(c: Corpus) {
    val sent = mutable.LinkedHashMap.empty[(String,Surface,Int),Seen]
    def record(step: Step): Unit = {
      val prefix = (step.label,step.surface)
      val occurrence = sent.keysIterator.count(k => (k._1,k._2)==prefix)+1
      val plants = c.all.map(p => p.id -> p).toMap
      def role(id: UUID): String = plants.get(id).fold(s"unplanted:$id")(_.role)
      def view(id: UUID,v: ContentView): View = View(v.revision,v.generationId.map(g =>
        c.publications(id).indexOf(v) match {
          case -1 => Left(g)
          case n => Right(n)
        }))
      val answer = step.observation.answer.left.map(_.code).map { result =>
        val rows = result.page.rows.map { r =>
          val id = r.head.id
          val p = plants.getOrElse(id,fail(s"unplanted row $id for ${step.label}"))
          val source = if(r.head.source==p.request.source) r.head.source.copy(collectorNamespace=p.role) else r.head.source
          val head = r.head.copy(id=normalizedId,source=source,view=r.head.view.copy(generationId=None))
          val job = r.headJob.map { j =>
            // Job UUIDs have different allocations in the two plants. Check the relationship to the row before erasing them.
            assertEquals(j.sessionId,id,s"job attribution for ${p.role}")
            j.copy(id=normalizedId,sessionId=normalizedId)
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

  // Each legacy scenario has its own writes interleaved with reads. In particular the admission callback
  // changes consent and the second-space scenario retargets the archive. Replay both scripts independently.
  override protected def scenarioRun(name: String)(run: (Corpus,Driver) => Unit): Unit = {
    def replay(side: Door,request: Backend => Request): (List[((String,Surface,Int),Seen)],Try[Unit]) = {
      var observed = List.empty[((String,Surface,Int),Seen)]
      val verdict = Try { backend { store =>
        val corpus = new Corpus(store)
        val trace = new Trace(corpus)
        val drive = new Driver(name,store,corpus,request,side,trace.record)
        try run(corpus,drive) finally {
          observed = trace.sent.toList
          drive.fixture()
        }
      }}
      (observed,verdict)
    }
    val (left,legacyVerdict) = replay(Door.Legacy,legacyDoor)
    val (right,sharedVerdict) = replay(Door.Shared,door)
    val findings = compare(left,right)
    val errors = List(Door.Legacy -> legacyVerdict,Door.Shared -> sharedVerdict).collect { case (side,Failure(e)) => side -> e }
    if(findings.nonEmpty) fail((findings ++ errors.map((side,e) => s"$side planted check: ${e.getMessage}")).mkString("\n"))
    errors.headOption.foreach { case (_,e) => throw e }
  }

  private type Observed = List[((String,Surface,Int),Seen)]
  // In these walks the same UUID tie can straddle pages in one plant but not the other. The legacy
  // assertions (executed on each plant) check the precise local order/seek. Compare the full set of
  // projected rows and evidence across the walk, as well as each step's total/size/scope/continuation.
  private def uuidWalk(label: String): Option[String] = {
    if(label.startsWith("project-Asc-")) Some("project-Asc")
    else if(label.startsWith("project-Desc-")) Some("project-Desc")
    else if(label=="flat-ties" || label.startsWith("flat-ties-seek-")) Some(if(label=="flat-ties") label else "flat-ties-seek")
    else if(label=="cards-first" || label=="cards-last") Some("cards")
    else if(label.matches("title-[0-9]+")) Some("title")
    else None
  }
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
          if(x.reader!=y.reader || x.query.copy(cursor=None)!=y.query.copy(cursor=None) || x.query.cursor.isDefined!=y.query.cursor.isDefined)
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
              } else if(uuidWalk(label).isEmpty && !listWalk(label) && !repeatedTitleAnchor(label)) {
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
        group <- uuidWalk(label).orElse(Option.when(listWalk(label))("list-score"))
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
    val size = plants.size
    try {
      for(surface <- List(Table,Cards)) {
        val q = ArchiveQuery("mode:semantic compass",ArchiveSort.LastTimestamp,SortDirection.Desc,None,1,true)
        val walks = drivers.map(suffix(_,"ranked-native",surface,q,None,size))
        walks.foreach(pages => assertEquals(entryIds(pages).sorted,plants.map(_.id).sorted))
        for(i <- drivers.indices) {
          val (receiving,make) = doors(i)
          val replacement = open(receiving,make)
          val original = walks(1-i).head.page.nextCursor.getOrElse(fail("missing ranked token to exchange"))
          rejected(replacement("ranked-foreign",surface,q.copy(cursor=Some(original))),"invalid")
          val restarted = suffix(replacement,"ranked-restart",surface,q,None,size)
          assertEquals(entryIds(restarted),entryIds(walks(i)))
          assertEquals(restarted.map(_.evidence),walks(i).map(_.evidence))
        }
        if(surface==Cards) {
          assertEquals(entryIds(walks.head),plants.map(_.id))
          assertEquals(walks(1).map(_.evidence),walks.head.map(_.evidence))
        }
      }
      val column = ArchiveQuery("",ArchiveSort.Title,SortDirection.Asc,None,1,false)
      val walks = drivers.map(suffix(_,"column-native",Table,column,None,size))
      val expected = plants.sortBy(_.request.metadata.title)
      walks.foreach(pages => assertEquals(entryIds(pages),expected.map(_.id)))
      val tokens = walks.map(_.head.page.nextCursor.getOrElse(fail("missing column token to exchange")))
      for(i <- drivers.indices) {
        val transfer = suffix(drivers(i),"column-foreign",Table,column,Some(tokens(1-i)),size-1)
        assertEquals(transfer.map(_.page.rows),walks(i).tail.map(_.page.rows))
        assertEquals(transfer.map(_.page.rows),walks(1-i).tail.map(_.page.rows))
      }
      c.purge(expected.head)
      for(i <- drivers.indices) rejected(drivers(i)("column-foreign-purged",Table,column.copy(cursor=Some(tokens(1-i)))),"conflict")
    } finally drivers.foreach(_.fixture())
  }}
}
