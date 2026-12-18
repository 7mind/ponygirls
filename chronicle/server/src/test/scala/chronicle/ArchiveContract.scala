package chronicle
import chronicle.api.*
import java.util.UUID

abstract class ArchiveContract(adapter: StoreAdapter) extends munit.FunSuite {
  override val munitTimeout=adapter.caseBound(super.munitTimeout)
  /** A case's archive and configuration, and its store for what the archive's port does not read. */
  def withArchive(f: (SessionArchive,Config,ContractStore) => Unit): Unit = adapter.store(Fixtures.config())(store => f(store.archive,store.config,store))
  /** A case that needs these parts of its store: a case of the stores that have them (StorePart). */
  private def on(needed: StorePart*)(name: String)(body: => Any)(using munit.Location): Unit = if(adapter.has(needed*)) test(name)(body)
  on(StorePart.Content,StorePart.Jobs,StorePart.Accounts,StorePart.Archive)("only browser mutations repeat a writer conflict; rollback leaves the head visible and the token charge spent") { withArchive { (a,c,s) =>
    import cats.effect.IO
    import cats.effect.unsafe.implicits.global
    val actual=s.mutations
    val abort=new java.util.concurrent.atomic.AtomicReference[Option[Throwable]](None)
    val mutations=new OwnerMutations {
      export actual.{mutate as _, *}
      def mutate[A](owner: String)(work: OwnerUnit => A): A = actual.mutate(owner) { unit =>
        val result=work(unit)
        // After the operation and its receipt, still inside the store's real rollback boundary.
        abort.getAndSet(None).foreach(error => throw error)
        result
      }
    }
    val clock=s.auth(c).clock
    val auth=Auth.over(s.accounts,mutations,c,new JobBudget(JobLimits.production.copy(retryJob=1),clock),clock)
    val app=TestApplication(s.reader,s.raws(RawStream.Policy.production.epochWindowBytes),s.search,new PublicationFixtures.Vectors,auth,s.epochs,
      TestCollectorProgress(s.collectors,clock),s.archiveIndex,s.activity(ActivityClaimOrderView.of(c),clock),(_,_) => fail("unexpected hint lookup"),ModelFixtures.usage(c))
    val (_,owner)=AccountFixtures.session(auth,"a")
    val token=auth.issueAccountToken(owner,"operator",Vector(Scope.Read.toString,JobOperations.scope),Vector(ponygirls.auth.AccountJson.actor("a")),true)
    val operator=auth.bearer(token.secret)
    val saved=a.ingest("a",Fixtures.snapshot())
    val retry=ClientEnvelope(UUID.randomUUID(),Operation.RetryJob(saved.jobId))
    val purge=ClientEnvelope(UUID.randomUUID(),Operation.Purge(saved.sessionId))
    val query=Operation.Archive(ArchiveQuery("mode:lexical",ArchiveSort.Title,SortDirection.Asc,None,10,false))
    def visible: IO[List[UUID]] = app.operation(owner,ClientEnvelope(UUID.randomUUID(),query)).map {
      case Result.Archive(page) => page.rows.map(_.head.id)
      case other => fail(s"expected archive page, got $other")
    }
    val before=s.queueRow(saved.jobId)
    val conflict=RaisedAs.Common.failure(StorageFailureClass.ConflictWithWriter)
    val unknown=RaisedAs.Classified.failure(StorageFailureClass.OutcomeUnknown)
    (for {
      _ <- IO(abort.set(Some(conflict)))
      tokenFailure <- app.service.operation(operator,retry)
      _ = assert(tokenFailure.left.exists(_ eq conflict))
      _ <- IO.blocking(assertEquals((s.queueRow(saved.jobId),s.receipts("a")),(before,0)))
      spent <- app.job(operator,retry).attempt
      _ = assert(spent.left.exists(_.isInstanceOf[JobLimitReached]))
      _ <- IO(abort.set(Some(unknown)))
      failed <- app.operation(owner,purge).attempt
      _ = assert(failed.left.exists(_ eq unknown))
      retained <- visible
      _ <- IO.blocking(assertEquals((retained,s.receipts("a")),(List(saved.sessionId),0)))
      _ <- IO(abort.set(Some(conflict)))
      result <- app.operation(owner,purge)
      after <- visible
      _ <- IO.blocking(assertEquals((after,s.receipts("a"),auth.receipt(owner,purge.requestId)),(Nil,1,result)))
    } yield ()).unsafeRunSync()
  }}
  on(StorePart.Content,StorePart.Jobs,StorePart.Publications)("B-Atomic/GoodCommunication regression: display NUL projection preserves raw fidelity and binds the original request") { withArchive { (a,c,s) =>
    val original=Fixtures.snapshot(); val value="\u0000start\u0000middle\u0000\t\nend\u0000😀"
    val raw=io.circe.Json.obj("id"->io.circe.Json.fromString("u"),"text"->io.circe.Json.fromString(value)).noSpaces+"\n"
    val metadata=original.metadata.copy(title=value,project=Some(value),gitRemote=Some(value),gitBranch=Some(value),gitCommit=Some(value),producer=value,model=Some(value),tags=List(value))
    val request=original.copy(metadata=metadata,messages=List(Message("u",None,"user",value,None,0)),files=List(RawFile("session.jsonl",Wire.hash(raw),raw)),digest=Wire.hash(raw))
    val receipt=a.ingest("a",request); val stored=s.headSnapshot("a",receipt.sessionId)
    val display=value.replace("\u0000","\\u0000")
    assertEquals(stored.messages.head.text,display)
    assertEquals(stored.metadata,metadata.copy(title=display,project=Some(display),gitRemote=Some(display),gitBranch=Some(display),gitCommit=Some(display),producer=display,model=Some(display),tags=List(display)))
    assertEquals(stored.files,request.files); assertEquals(stored.digest,request.digest)
    assertEquals(a.ingest("a",request),receipt)
    assertEquals(intercept[DomainError](a.ingest("a",request.copy(messages=stored.messages,metadata=stored.metadata))).code,"conflict")
    val claim=a.claim(Set(c.profile),ClaimScope.AllOwners,300).get
    assertEquals((claim.snapshot,claim.messages.decoded),(stored.copy(messages=Nil,files=Nil),stored.messages)); assert(a.publish(claim,Nil))
    assertEquals(a.session("a",receipt.sessionId).metadata,stored.metadata)
  }}
  on(StorePart.Content)("B-Atomic/GoodCommunication regression: scalar and repeated display NULs terminate fragment derivation") { withArchive { (a,c,s) =>
    List("\u0000","\u0000\u0000","\u0000start","end\u0000","mid\u0000dle").foreach { text =>
      val original=Fixtures.snapshot()
      val raw=io.circe.Json.obj("id"->io.circe.Json.fromString("u"),"text"->io.circe.Json.fromString(text)).noSpaces+"\n"
      val request=original.copy(messages=List(Message("u",None,"user",text,None,0)),files=List(RawFile("session.jsonl",Wire.hash(raw),raw)),digest=Wire.hash(raw))
      val receipt=a.ingest("a",request); val stored=s.headSnapshot("a",receipt.sessionId)
      val fragments=Fragments.split(stored.messages)
      assertEquals(fragments.map(_.text).mkString,text.replace("\u0000","\\u0000"))
      assertEquals(fragments.last.spans.last.end,stored.messages.head.text.length)
      assertEquals(stored.files,request.files)
    }
  }}
  on(StorePart.Content)("B-Atomic/GoodCommunication regression: metadata tags obey the length bound after display projection") { withArchive { (a,c,s) =>
    val original=Fixtures.snapshot()
    List(123,127).foreach { count =>
      val overflow=original.copy(metadata=original.metadata.copy(tags=List("a"*count+"\u0000")))
      assertEquals(intercept[DomainError](a.ingest("a",overflow)).code,"invalid")
    }
    List("a"*128,"a"*122+"\u0000","a"*126+"\t\n").foreach { tag =>
      val request=Fixtures.snapshot().copy(metadata=original.metadata.copy(tags=List(tag)))
      val receipt=a.ingest("a",request)
      val stored=s.headSnapshot("a",receipt.sessionId)
      assertEquals(stored.metadata.tags,List(tag.replace("\u0000","\\u0000")))
      assertEquals(stored.metadata.tags.head.length,128)
      assertEquals(stored.files,request.files)
    }
  }}
  on(StorePart.Content)("B-Atomic/GoodCommunication regression: unsupported structured NUL and non-scalar Unicode are domain errors") { withArchive { (a,c,s) =>
    val r=Fixtures.snapshot()
    val invalid: List[IngestRequest => IngestRequest]=List(
      r => r.copy(source=r.source.copy(collectorNamespace="bad\u0000")),
      r => r.copy(source=r.source.copy(discoveryRootId="bad\u0000")),
      r => r.copy(source=r.source.copy(producerSessionId="bad\u0000")),
      r => r.copy(source=r.source.copy(subagentId=Some("bad\u0000"))),
      r => r.copy(files=r.files.map(_.copy(path="bad\u0000"))),
      r => r.copy(files=r.files.map(_.copy(sha256="bad\u0000"))),
      r => r.copy(digest="bad\u0000"),
      r => r.copy(metadata=r.metadata.copy(workdir=Some("bad\u0000"))),
      r => r.copy(metadata=r.metadata.copy(startedAt=Some("bad\u0000"))),
      r => r.copy(metadata=r.metadata.copy(endedAt=Some("bad\u0000"))),
      r => r.copy(messages=r.messages.map(_.copy(id="bad\u0000"))),
      r => r.copy(messages=r.messages.map(_.copy(parentId=Some("bad\u0000")))),
      r => r.copy(messages=r.messages.map(_.copy(role="bad\u0000"))),
      r => r.copy(messages=r.messages.map(_.copy(timestamp=Some("bad\u0000")))),
      r => r.copy(messages=r.messages.map(_.copy(text="bad"+0xd800.toChar))),
      r => r.copy(metadata=r.metadata.copy(title="bad"+0xdc00.toChar)),
      r => r.copy(files=r.files.map(_.copy(path="bad"+0xd800.toChar))),
      r => r.copy(source=r.source.copy(collectorNamespace="bad"+0xdc00.toChar))
    )
    invalid.foreach(change => assertEquals(intercept[DomainError](a.ingest("a",change(r))).code,"invalid"))
  }}
  on(StorePart.Content,StorePart.Jobs)("an ingest refuses a start that the time rule of search does not place as `invalid` and stores nothing of the request; a start at the ends of the rule's domain is stored as it is written, and the end of a session is not bound by the rule") { withArchive { (a,c,s) =>
    def started(text: String,request: IngestRequest=Fixtures.snapshot()): IngestRequest = request.copy(metadata=request.metadata.copy(startedAt=Some(text)))
    // The year 0000 and a year with a sign; an offset of 16 hours or more; a second 60 with a fraction of a microsecond or more.
    val outside=List("0000-01-01T00:00:00Z","0000-12-31T24:00:00Z","+10000-01-01T00:00:00Z","+09999-12-31T00:00:00Z","-0001-01-01T00:00:00Z","+1000000000-12-31T23:59:59.999999999Z",
      "2026-01-01T00:00:00+16:00","2026-01-01T00:00:00+17:00","2026-01-01T00:00:00-16:00","2026-01-01T00:00:00-18:00","2026-02-03T23:59:60.5Z","2026-02-03T23:59:60.000000501Z")
    val request=Fixtures.snapshot()
    def refusal(ingest: => Any): Option[String] = try { ingest; None } catch { case refused: DomainError => Some(refused.code) }
    val admitted=outside.filter(text => !refusal(a.ingest("a",started(text,request))).contains("invalid"))
    assertEquals(admitted,Nil,"starts outside the domain that an ingest did not refuse `invalid`")
    // Nothing of the refused requests is kept: no job waits, and the request is ingested under its id as the source's first revision.
    assertEquals(a.claim(Set(c.profile),ClaimScope.Owner("a"),300),None)
    val receipt=a.ingest("a",request); assertEquals(receipt.revision,1); assertEquals(s.headSnapshot("a",receipt.sessionId).metadata.startedAt,request.metadata.startedAt)
    val inside=List("0001-01-01T00:00:00Z","9999-12-31T23:59:59.999999999Z","9999-12-31T24:00:00Z","2026-01-01T00:00:00+15:59:59","2026-01-01T00:00:00-15:59","2026-02-03T23:59:60Z","2026-02-03T23:59:60.0000005Z","2026-02-03t00:00:00.z")
    inside.foreach(text => assertEquals(s.headSnapshot("a",a.ingest("a",started(text)).sessionId).metadata.startedAt,Some(text)))
    val ended=Fixtures.snapshot(); val end=Some("0000-01-01T00:00:00+17:00")
    assertEquals(s.headSnapshot("a",a.ingest("a",ended.copy(metadata=ended.metadata.copy(endedAt=end))).sessionId).metadata.endedAt,end)
  }}
  on(StorePart.Content)("B-Atomic/GoodCommunication: supported non-NUL controls in opaque IDs paths and display text remain unchanged") { withArchive { (a,c,s) =>
    val original=Fixtures.snapshot(); val value="tab\tline\ncarriage\r"
    val r=original.copy(source=original.source.copy(collectorNamespace=value,discoveryRootId=value,producerSessionId=value,subagentId=Some(value)),files=original.files.map(_.copy(path=value)),metadata=original.metadata.copy(title=value,workdir=Some(value)),messages=original.messages.map(_.copy(id=value,parentId=None,role=value,text=value,timestamp=Some(value))))
    val receipt=a.ingest("a",r)
    assertEquals(s.headSnapshot("a",receipt.sessionId),r)
  }}
  on(StorePart.Content,StorePart.Jobs,StorePart.Publications)("BG/GoodCommunication specified: Historian revisions reuse source identity, durable receipts, CAS and generic indexing jobs") { withArchive { (a,c,s) =>
    val original=HistorianFixtures.snapshot(); val first=a.ingest("a",original)
    assertEquals(a.ingest("a",original),first)
    assertEquals(s.headSnapshot("a",first.sessionId),original)
    assertEquals(intercept[DomainError](a.ingest("a",original.copy(metadata=original.metadata.copy(title="changed replay")))).code,"conflict")
    val older=a.claim(Set(c.profile),ClaimScope.Owner("a"),300).get
    val revised=HistorianFixtures.next(original); val second=a.ingest("a",revised)
    assertEquals(second.sessionId,first.sessionId); assertEquals(second.revision,2); assert(second.jobId!=first.jobId)
    assertEquals(a.ingest("a",original),first); assertEquals(a.ingest("a",revised),second)
    assertEquals(intercept[DomainError](a.ingest("a",original.copy(requestId=UUID.randomUUID()))).code,"conflict")
    assertEquals(s.headSnapshot("a",first.sessionId),revised)
    assert(a.publishProblems(older,ProblemPublicationFixtures.oneProblem(older)))
    val current=a.claim(Set(c.profile),ClaimScope.Owner("a"),300).get
    assertEquals(current.jobId,second.jobId); assertEquals((current.snapshot,current.messages.decoded),(revised.copy(messages=Nil,files=Nil),revised.messages))
    assertEquals(current.messages.decoded.head.role,"historian")
    val publication=ProblemPublicationFixtures.oneProblem(current)
    assertEquals(publication.chunks.map(_.chunk.text).mkString,revised.messages.head.text)
    assert(a.publishProblems(current,publication))
    assertEquals(a.session("a",first.sessionId).indexedRevision,Some(2))
    assertEquals(a.session("a",first.sessionId).source,original.source)
    assertEquals(intercept[DomainError](s.headSnapshot("b",first.sessionId)).code,"not-found")
  }}
  on(StorePart.Content)("B-Atomic/GoodCommunication: durable replay binding CAS and raw retention") { withArchive { (a,c,s) =>
    val r=Fixtures.snapshot(); val out=a.ingest("a",r)
    assertEquals(a.ingest("a",r),out)
    assertEquals(s.headSnapshot("a",out.sessionId),r)
    assertEquals(intercept[DomainError](a.ingest("a",r.copy(metadata=r.metadata.copy(title="different")))).code,"conflict")
    assertEquals(intercept[DomainError](a.ingest("a",r.copy(requestId=UUID.randomUUID()))).code,"conflict")
    assertEquals(a.ingest("a",r.copy(requestId=UUID.randomUUID(),expectedRevision=1)).revision,2)
    assertEquals(intercept[DomainError](s.headSnapshot("b",out.sessionId)).code,"not-found")
  }}
  on(StorePart.Content,StorePart.Jobs,StorePart.Publications)("B-Atomic/GoodCommunication: discovery binds published source while head remains explicitly readable") { withArchive { (a,c,s) =>
    val r=Fixtures.snapshot(); val out=a.ingest("a",r)
    assert(a.publish(a.claim(Set(c.profile),ClaimScope.AllOwners,300).get,Nil))
    a.ingest("a",r.copy(requestId=UUID.randomUUID(),expectedRevision=1,metadata=r.metadata.copy(title="new-head")))
    val selected=a.session("a",out.sessionId)
    assertEquals(selected.view.revision,1); assert(selected.view.generationId.isDefined)
    assertEquals(selected.revision,2); assertEquals(selected.metadata.title,r.metadata.title)
    assertEquals(s.headSnapshot("a",out.sessionId).metadata.title,"new-head")
  }}
  on(StorePart.Content,StorePart.Jobs,StorePart.Publications)("B-Atomic/GoodCommunication: a worker whose lease expired cannot publish over newer archive head") { withArchive { (a,c,s) =>
    val r=Fixtures.snapshot(); val out=a.ingest("a",r); val claim=a.claim(Set(c.profile),ClaimScope.AllOwners,0).get
    a.ingest("a",r.copy(requestId=UUID.randomUUID(),expectedRevision=1))
    assert(!a.publish(claim,Nil)); assertEquals(a.session("a",out.sessionId).indexedRevision,None)
    val fresh=a.claim(Set(c.profile),ClaimScope.AllOwners,300).get; assert(a.publish(fresh,Nil)); assertEquals(a.session("a",out.sessionId).indexedRevision,Some(2))
    assert(!a.publish(fresh,Nil))
  }}
}
final class ArchiveDummyTest extends ArchiveContract(MemoryAdapter)
final class ArchivePostgresTest extends ArchiveContract(PostgresAdapter)
/** The same cases on a space of the form `text` (SV.R26: the purge's legs), on PostgreSQL. */
final class ArchivePostgresPieceTest extends ArchiveContract(new PostgresFormAdapter(SpaceForm.Piece))
final class ArchiveClickHouseTest extends ArchiveContract(chronicle.storage.clickhouse.ClickHouseAdapter)
