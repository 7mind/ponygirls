package chronicle

import chronicle.api.*
import java.nio.charset.StandardCharsets.UTF_8
import java.util.UUID
import scala.concurrent.duration.*

/** Part uploads on both stores (UploadStore; slice F6 of the storage ports): what the port guarantees, a case for each
  * guarantee, from UploadProtocolTest and from the races of UploadBoundaryTest. Two cases came whole from
  * UploadProtocolTest (a raw record id that is not scalar Unicode; the lines `linesIterator` splits). The other cases
  * state what a port can tell of the cases that stay there and in UploadBoundaryTest, which read the upload tables,
  * arrange by SQL or hold transactions on PostgreSQL's locks. A forced order is arranged through the store's hooks
  * (ContractStore.held, arriving, passLease); time through the store's clock (advance) or a lease of seconds given by
  * the policy, whose production value TimingDefaultsTest pins. What the maintenance does for uploads is
  * StorageMaintenanceContract's. */
abstract class UploadStoreContract(adapter: StoreAdapter) extends munit.FunSuite {
  override val munitTimeout=adapter.caseBound(super.munitTimeout)
  import UploadFixtures.*
  import ArchiveStateFixtures.{claim,pass,reads}
  private val mebibyte=1024*1024
  private def store(run: ContractStore => Unit): Unit = adapter.store(Fixtures.config())(run)
  private def stored(content: Content): List[Message] = content.messages.map(m => m.copy(text=SnapshotProjection.text(m.text)))
  private def messages(s: ContractStore,id: UUID,revision: Int): List[Message] = s.archive.messages("a",id,0,100,Some(ContentView(revision,None))).messages
  private def raw(s: ContractStore,id: UUID,revision: Int): String = s.raw("a",id,revision).files.map(_.content).mkString
  private val head=header(3)++pi("u1","s","user","question",1)
  private val answer=pi("a1","u1","assistant","answer",2)
  private val more=pi("u2","a1","user","next question",3)
  /** An attempt's state without what the clock decides. */
  private def still(state: UploadState): UploadState = state.copy(expiresInSeconds=0)
  /** A source with `head` as its first revision, by ingest. */
  private def ingested(s: ContractStore,owner: String="a"): (SourceIdentity,IngestReceipt) = { val identity=source(); (identity,s.archive.ingest(owner,request(identity,0,head))) }
  /** A whole upload of `content` over `base`: opened, sent as one part, committed. */
  private def uploaded(uploads: UploadStore,owner: String,identity: SourceIdentity,expected: Int,content: Content,base: Option[Content]): IngestReceipt = {
    val opened=uploads.open(owner,declaration(identity,expected,content,base))
    send(uploads,owner,opened.uploadId,part(0,Content(content.lines.drop(base.fold(0)(_.lines.size)),content.messages.drop(base.fold(0)(_.messages.size)))))
    uploads.commit(owner,opened.uploadId)
  }

  test("a new source, an append on the head, an ingest append after it and a replacement commit through parts and read back whole; a committed upload reads as the ingest of the same content reads") { store { s =>
    val uploads=s.uploads(s.config,UploadPolicy.production); val archive=s.archive
    val identity=source()
    // Records with a NUL escape and four-byte characters; the digest of this part as the collector computes it.
    val first=Content(List("""{"type":"session","id":"s"}""","""{"id":"u1","text":"first question λ🐎"}""","""{"id":"a1","text":"nul \u0000 answer"}"""),
      List(Message("u1",Some("s"),"user","first question λ🐎",Some("2026-01-01T00:00:01Z"),1),Message("a1",Some("u1"),"assistant","nul \u0000 answer",None,2)))
    assertEquals(part(0,first).sha256,"476046f27b3ecf606aa70f484e0952afca119a25dbbef8ea75be89a9e470da17")
    val opened=uploads.open("a",declaration(identity,0,first,None))
    assertEquals((opened.phase,opened.append,opened.receivedParts,opened.limits),(UploadPhase.Open,false,0,UploadPolicy.limits(s.config)))
    assertEquals(uploads.limits,UploadPolicy.limits(s.config))
    assert(opened.expiresInSeconds>3590 && opened.expiresInSeconds<=3600,opened.toString)
    assertEquals(send(uploads,"a",opened.uploadId,part(0,first)).receivedRawBytes,first.raw.getBytes(UTF_8).length.toLong)
    val id=uploads.commit("a",opened.uploadId).sessionId
    assertEquals((messages(s,id,1),raw(s,id,1)),(stored(first),first.raw))

    val delta=pi("a2","u2","assistant","second answer",4)++pi("u3","a2","user","third question",5)
    val second=first++pi("u2","a1","user","second question",3)++delta
    val appending=uploads.open("a",declaration(identity,1,second,Some(first)))
    assert(appending.append)
    send(uploads,"a",appending.uploadId,part(0,pi("u2","a1","user","second question",3)))
    val sent=send(uploads,"a",appending.uploadId,part(1,delta))
    assertEquals((sent.receivedParts,sent.receivedMessages,sent.lastPartSha256),(2,3,Some(part(1,delta).sha256)))
    val appended=uploads.commit("a",appending.uploadId)
    assertEquals((appended.sessionId,appended.revision),(id,2))
    val uploadedHead=s.headSnapshot("a",id)
    val third=second++pi("a3","u3","assistant","third answer",6)
    assertEquals(archive.ingest("a",request(identity,2,third)).revision,3)
    val rewritten=header(3)++pi("u1","s","user","first question, rewritten",1)
    val replacing=uploads.open("a",declaration(identity,3,rewritten,None))
    send(uploads,"a",replacing.uploadId,part(0,rewritten))
    val replaced=uploads.commit("a",replacing.uploadId)
    assertEquals(replaced.revision,4)
    List(first,second,third,rewritten).zipWithIndex.foreach { case (content,index) =>
      assertEquals((messages(s,id,index+1),raw(s,id,index+1)),(stored(content),content.raw),s"revision ${index+1}")
    }
    // The same content written by ingest reads as the upload committed it: its envelope, messages and raw file, but for
    // the request's own id and the revision it expected.
    val reference=archive.ingest("b",request(identity,0,second))
    val ingestedHead=s.headSnapshot("b",reference.sessionId)
    assertEquals(uploadedHead.copy(requestId=ingestedHead.requestId,expectedRevision=0),ingestedHead)
    assertEquals(archive.session("a",id).revision,4)
    assertEquals((s.job(replaced.jobId).state,s.queue.rows.find(_.job.id==replaced.jobId).map(_.job.revision)),(JobState.Queued,Some(4)))
    assertEquals(s.job(appended.jobId).error,Some(Jobs.supersededRevision))
    assertEquals(List(opened,appending,replacing).map(state => s.stagedMessages(state.uploadId)),List(0,0,0),"committed attempts hold nothing of their own")
    // Revisions 1 to 3 share the place they are stored in, the replacement started another: what a purge leaves.
    s.purge(id)
    assertEquals(s.leftBehind(id),2)
  }}

  test("replayed and out-of-order parts, commit and open replays, abort after the commit, a new attempt of the intent after its lease ended and the revision's compare-and-set") { store { s =>
    val uploads=s.uploads(s.config,UploadPolicy.production); val archive=s.archive
    val identity=source()
    val parts=List(header(3)++pi("u1","s","user","question",1),pi("a1","u1","assistant","answer",2),pi("u2","a1","user","next",3))
    val content=parts.reduce(_++_)
    val open=declaration(identity,0,content,None)
    val id=uploads.open("a",open).uploadId
    assertEquals(uploads.open("a",open).uploadId,id,"the live attempt of the intent")
    assertEquals(code(uploads.open("a",open.copy(metadata=open.metadata.copy(title="another declaration")))),"conflict")
    val afterFirst=send(uploads,"a",id,part(0,parts(0)))
    assertEquals(still(send(uploads,"a",id,part(0,parts(0)))),still(afterFirst),"the last part replayed")
    send(uploads,"a",id,part(1,parts(1)))
    val afterSecond=still(uploads.status("a",id))
    assertEquals(still(send(uploads,"a",id,part(0,parts(0)))),afterSecond,"an older part replayed")
    assertEquals(code(send(uploads,"a",id,part(0,parts(1)))),"conflict","an accepted ordinal with another sha256")
    assertEquals(code(send(uploads,"a",id,part(3,parts(2)))),"conflict","an ordinal ahead of the next")
    assertEquals(code(send(uploads,"a",id,part(2,pi("u1","s","user","an id taken by part 0",3)))),"invalid","a message id of an earlier part")
    assertEquals(still(uploads.status("a",id)),afterSecond)
    send(uploads,"a",id,part(2,parts(2)))
    val receipt=uploads.commit("a",id)
    assertEquals(uploads.commit("a",id),receipt)
    val committed=uploads.open("a",open)
    assertEquals((committed.uploadId,committed.phase,committed.receipt),(id,UploadPhase.Committed,Some(receipt)))
    assertEquals(uploads.abort("a",id),committed,"an abort after the commit answers the committed state")
    assertEquals(code(send(uploads,"a",id,part(3,pi("a2","u2","assistant","late",4)))),"conflict")
    assertEquals(code(uploads.open("a",declaration(identity,0,content,None))),"conflict","the revision CAS")
    assertEquals(code(uploads.status("b",id)),"not-found","another owner's attempt")

    val next=content++pi("a2","u2","assistant","late answer",4)
    val appendOpen=declaration(identity,1,next,Some(content))
    val expiring=uploads.open("a",appendOpen).uploadId
    s.advance(UploadPolicy.production.ttl)
    assertEquals(code(send(uploads,"a",expiring,part(0,pi("a2","u2","assistant","late answer",4)))),"upload-expired")
    assertEquals(uploads.status("a",expiring).phase,UploadPhase.Expired)
    val renewed=uploads.open("a",appendOpen)
    assertNotEquals(renewed.uploadId,expiring)
    assertEquals((renewed.phase,renewed.receivedParts),(UploadPhase.Open,0))
    send(uploads,"a",renewed.uploadId,part(0,pi("a2","u2","assistant","late answer",4)))
    assertEquals(uploads.commit("a",renewed.uploadId).revision,2)
    assertEquals(archive.messages("a",receipt.sessionId,0,100,None).messages.map(_.id),List("u1","a1","u2","a2"))
    // The two attempts of the intent, as the store keeps them once a pass has run: nothing is left of what either received.
    pass(s)
    assertEquals(List(expiring,renewed.uploadId).map(s.uploadRecord),List(Some(UploadRecord(1,UploadPhase.Expired,true)),Some(UploadRecord(2,UploadPhase.Committed,true))))
  }}

  test("a base that is not the head is refused at the open and starts no attempt; a revision sent as if its head were a prefix ends content-mismatch at the commit, recorded, and nothing of it is visible") { store { s =>
    val uploads=s.uploads(s.config,UploadPolicy.production); val archive=s.archive
    val codex=source(SourceFormat.Codex)
    val meta="""{"type":"session_meta","payload":{"id":"codex"}}"""
    val event="""{"type":"event_msg","payload":{"type":"user_message","message":"run the tests"}}"""
    val responses=List("""{"type":"response_item","payload":{"type":"message","role":"user","content":[{"type":"input_text","text":"run the tests"}]}}""",
      """{"type":"response_item","payload":{"type":"message","role":"assistant","content":[{"type":"output_text","text":"all tests pass"}]}}""")
    // The collector drops the event message once its response item appears: the raw grows, the messages do not extend.
    val codexHead=Content(List(meta,event),List(Message("event-1",None,"user","run the tests",None,1)))
    val delta=Content(responses,List(Message("response-2",None,"user","run the tests",None,2),Message("response-3",None,"assistant","all tests pass",None,3)))
    val whole=Content(codexHead.lines++responses,delta.messages)
    val id=archive.ingest("a",request(codex,0,codexHead)).sessionId
    val wrongBase=declaration(codex,1,whole,Some(codexHead))
    List[UploadBase => UploadBase](_.copy(messageCount=0),_.copy(rawBytes=1),_.copy(digest="0"*64),_.copy(messageChain="0"*64)).foreach { change =>
      assertEquals(code(uploads.open("a",wrongBase.copy(base=wrongBase.base.map(change)))),"base-mismatch")
    }
    assertEquals(code(uploads.open("a",wrongBase.copy(rawPath="other.jsonl"))),"base-mismatch","another raw path than the head's")
    assertEquals(s.liveUploads("a"),0,"no attempt")
    assertEquals(code(archive.ingest("a",request(codex,0,codexHead))),"conflict","nothing holds the source: the ingest is judged by its revision")
    val asPrefix=uploads.open("a",declaration(codex,1,whole,Some(codexHead)))
    send(uploads,"a",asPrefix.uploadId,part(0,delta))
    assertEquals(code(uploads.commit("a",asPrefix.uploadId)),"content-mismatch")
    assertEquals(uploads.status("a",asPrefix.uploadId).failure,Some("content-mismatch"))
    assertEquals(uploads.status("a",asPrefix.uploadId).phase,UploadPhase.Failed)
    assertEquals(archive.session("a",id).revision,1,"nothing became visible")
    // The collector re-plans it as a replacement under a new request ID.
    val replacing=uploads.open("a",declaration(codex,1,whole,None))
    send(uploads,"a",replacing.uploadId,part(0,whole))
    assertEquals(uploads.commit("a",replacing.uploadId).revision,2)
    assertEquals(archive.messages("a",id,0,100,None).messages.map(_.id),List("response-2","response-3"))
  }}

  test("a head that the store does not keep as the lines of one file is no base: an append to it is base-mismatch") { store { s =>
    val uploads=s.uploads(s.config,UploadPolicy.production)
    // A last record without its newline: valid for an ingest, and no line-aligned content to append to.
    val unended=head.raw.stripSuffix("\n")
    val identity=source()
    s.archive.ingest("a",Fixtures.snapshot().copy(source=identity,digest=Wire.hash(unended),messages=head.messages,files=List(RawFile("session.jsonl",Wire.hash(unended),unended))))
    val base=UploadBase(Wire.hash(unended),unended.getBytes(UTF_8).length.toLong,head.messages.size,head.base.messageChain)
    val whole=Content(List(unended+"x"),head.messages).base
    val open=UploadOpen(UUID.randomUUID(),identity,1,"session.jsonl",Some(base),whole.digest,whole.rawBytes,whole.messageCount,whole.messageChain,Completion.Quiescent,false,Fixtures.snapshot().metadata)
    assertEquals(code(uploads.open("a",open)),"base-mismatch")
    assertEquals(s.liveUploads("a"),0)
  }}

  test("a parentId introduced by a later part resolves; one that no part introduces ends content-mismatch at the commit") { store { s =>
    val uploads=s.uploads(s.config,UploadPolicy.production)
    val identity=source()
    // a1 answers a record that arrives one part later (its id is a raw record id, not a message id).
    val early=header(3)++Content(List("""{"type":"message","id":"a1","parentId":"later"}"""),List(Message("a1",Some("later"),"assistant","answer",None,1)))
    val later=Content(List("""{"type":"compaction","id":"later"}"""),Nil)
    val content=early++later
    val resolving=uploads.open("a",declaration(identity,0,content,None))
    send(uploads,"a",resolving.uploadId,part(0,early))
    send(uploads,"a",resolving.uploadId,part(1,later))
    assertEquals(uploads.commit("a",resolving.uploadId).revision,1)
    val unresolved=early++Content(List("""{"type":"compaction","id":"other"}"""),Nil)
    val failing=uploads.open("a",declaration(identity,1,unresolved,None))
    send(uploads,"a",failing.uploadId,part(0,early))
    send(uploads,"a",failing.uploadId,part(1,Content(List("""{"type":"compaction","id":"other"}"""),Nil)))
    assertEquals(code(uploads.commit("a",failing.uploadId)),"content-mismatch")
    // A parent that the base holds, as a message or as a record, is resolved for an append.
    val child=Content(List("""{"type":"message","id":"c1","parentId":"later"}""","""{"type":"message","id":"c2","parentId":"a1"}"""),
      List(Message("c1",Some("later"),"user","of a record of the base",None,3),Message("c2",Some("a1"),"user","of a message of the base",None,4)))
    assertEquals(uploaded(uploads,"a",identity,1,content++child,Some(content)).revision,2)
  }}

  test("a raw record id that is not scalar Unicode resolves no parentId, as in SnapshotValidation, wherever it arrives; unreferenced it is accepted") { store { s =>
    val uploads=s.uploads(s.config,UploadPolicy.production); val archive=s.archive; val config=s.config
    // A JSON escape gives the record id a lone surrogate; Java's UTF-8 encoder writes that as "?".
    val lone=Content(List("""{"type":"compaction","id":"\ud800"}"""),Nil)
    def child(record: Int): Content = Content(List(s"""{"type":"message","id":"c$record","parentId":"?"}"""),List(Message(s"c$record",Some("?"),"user","answer",None,record)))
    val scenarios=List(
      ("in the same part",None,List(header(3)++lone++child(2))),
      ("in an earlier part",None,List(header(3)++lone,child(2))),
      ("in a later part",None,List(header(3)++child(1),lone)),
      ("in the base",Some(header(3)++lone),List(child(2))),
      ("unreferenced",None,List(header(3)++lone++pi("u1","s","user","question",2))))
    val verdicts=scenarios.map { case (name,base,parts) =>
      val identity=source()
      val whole=(base.toList++parts).reduce(_++_)
      val expected=base.size
      base.foreach(content => archive.ingest("a",request(identity,0,content)))
      val opened=uploads.open("a",declaration(identity,expected,whole,base))
      parts.zipWithIndex.foreach { case (content,ordinal) => send(uploads,"a",opened.uploadId,part(ordinal,content)) }
      name -> (code(SnapshotValidation.validate(request(identity,expected,whole),config)),code(uploads.commit("a",opened.uploadId)))
    }
    assertEquals(verdicts,scenarios.map(_._1).map(name => name -> (if(name=="unreferenced") ("accepted","accepted") else ("invalid","content-mismatch"))))
  }}

  test("records are the lines linesIterator splits, also at a bare CR: a CRLF record of exactly maxRecordBytes is accepted, two records on one LF line do not make a large part") { store { s =>
    val archive=s.archive
    val cap=5*mebibyte
    val config=Fixtures.config().copy(maxRecordBytes=cap.toLong,maxFileBytes=64*mebibyte)
    val uploads=s.uploads(config,UploadPolicy.production)
    /** A record of exactly `bytes` UTF-8 bytes. */
    def record(id: String,bytes: Int): String = { val prefix=s"""{"type":"blob","id":"$id","text":""""; prefix+"x"*(bytes-prefix.length-2)+"\"}" }
    val crlf=Content(List(record("crlf",cap)+"\r"),Nil)
    val identity=source()
    val opened=uploads.open("a",declaration(identity,0,header(3)++crlf,None)).uploadId
    send(uploads,"a",opened,part(0,header(3)))
    assertEquals(code(send(uploads,"a",opened,part(1,crlf))),"accepted")
    assertEquals(code(uploads.commit("a",opened)),"accepted")
    assertEquals(code(SnapshotValidation.validate(request(identity,0,header(3)++crlf),config)),"accepted")
    val pair=Content(List(record("one",cap-mebibyte/2)+"\r"+record("two",cap-mebibyte/2)),Nil)
    val other=uploads.open("a",declaration(source(),0,header(3)++pair,None)).uploadId
    send(uploads,"a",other,part(0,header(3)))
    val large=part(1,pair)
    assert(Wire.encode(UploadPart.codecJson,large).noSpaces.length>UploadPolicy.maxPartBytes)
    assertEquals(code(send(uploads,"a",other,large)),"too-large")
  }}

  test("a declaration and a part are checked on their own, and against the limits of the store that takes them, before anything of them is kept; a refused part leaves the attempt as it was, and the corrected part is taken") { store { s =>
    val whole=head++answer++more
    val bytes=(content: Content) => content.raw.getBytes(UTF_8).length.toLong
    // A store whose revisions hold two messages and the raw of `head` and `answer`.
    val limited=s.config.copy(maxMessages=2,maxFileBytes=bytes(head++answer))
    val uploads=s.uploads(limited,UploadPolicy.production)
    val within=declaration(source(),0,head++answer,None)
    assertEquals(uploads.limits,UploadPolicy.limits(limited))
    assertEquals(List(within.copy(rawBytes=bytes(head++answer)+1),within.copy(messageCount=3)).map(open => code(uploads.open("a",open))),List("too-large","too-large"),"declared past the limits")
    assertEquals(List[UploadOpen => UploadOpen](_.copy(digest="not a digest"),_.copy(messageChain="A"*64),_.copy(rawPath="../session.jsonl"),_.copy(expectedRevision= -1),
      open => open.copy(metadata=open.metadata.copy(title="t"*(UploadPolicy.maxDeclarationFieldBytes+1))),_.copy(base=Some(head.base))).map(change => code(uploads.open("a",change(within)))),List.fill(6)("invalid"))
    assertEquals(s.liveUploads("a"),0,"a refused declaration starts no attempt")
    val opened=uploads.open("a",within)
    assertEquals(opened.limits,UploadPolicy.limits(limited))
    val id=opened.uploadId
    def refused(value: UploadPart): String = {
      val before=(still(uploads.status("a",id)),s.stagedMessages(id),s.uploadRecord(id))
      val verdict=code(send(uploads,"a",id,value))
      assertEquals((still(uploads.status("a",id)),s.stagedMessages(id),s.uploadRecord(id)),before,s"a refused part leaves nothing: $verdict")
      verdict
    }
    val first=part(0,head)
    assertEquals(List(
      "a digest that is not the part's" -> refused(first.copy(sha256="0"*64)),
      "a last line without its end" -> refused(part(0,Content(Nil,Nil)).copy(raw="""{"type":"session"}""")),
      "a line that is no JSON value" -> refused { val raw="not json\n"; UploadPart(0,UploadValidation.partDigest(raw.getBytes(UTF_8),Nil),raw,Nil) },
      "a message id twice in the part" -> refused(part(0,head++Content(Nil,head.messages))),
      "a negative ordinal" -> refused(first.copy(ordinal= -1)),
      "more messages than the revision may hold" -> refused(part(0,whole)),
      "more raw bytes than the revision may hold" -> refused(part(0,head++answer++Content(more.lines,Nil)))),
      List("a digest that is not the part's" -> "invalid","a last line without its end" -> "invalid","a line that is no JSON value" -> "invalid","a message id twice in the part" -> "invalid",
        "a negative ordinal" -> "invalid","more messages than the revision may hold" -> "too-large","more raw bytes than the revision may hold" -> "too-large"))
    assertEquals(send(uploads,"a",id,first).receivedParts,1)
    assertEquals(refused(part(1,answer++Content(more.lines,Nil))),"too-large","with what the attempt holds")
    send(uploads,"a",id,part(1,answer))
    val receipt=uploads.commit("a",id)
    // An append is bounded with its base.
    val appending=uploads.open("a",declaration(within.source,1,head++answer,Some(head++answer)).copy(requestId=UUID.randomUUID())).uploadId
    assertEquals(List(part(0,more),part(0,Content(more.lines,Nil))).map(value => code(send(uploads,"a",appending,value))),List("too-large","too-large"),"the base counts")
    assertEquals(s.archive.session("a",receipt.sessionId).revision,1)
  }}

  test("an open refuses a declared start that the time rule of search does not place as `invalid` and starts no attempt; a start at the ends of the rule's domain opens, and its revision keeps it as it is written") { store { s =>
    val uploads=s.uploads(s.config,UploadPolicy.production)
    def declared(text: String): UploadOpen = { val open=declaration(source(),0,head,None); open.copy(metadata=open.metadata.copy(startedAt=Some(text))) }
    // The year 0000 and a year with a sign; an offset of 16 hours or more; a second 60 with a fraction of a microsecond or more.
    val outside=List("0000-01-01T00:00:00Z","0000-12-31T24:00:00Z","+10000-01-01T00:00:00Z","+09999-12-31T00:00:00Z","-0001-01-01T00:00:00Z","+1000000000-12-31T23:59:59.999999999Z",
      "2026-01-01T00:00:00+16:00","2026-01-01T00:00:00+17:00","2026-01-01T00:00:00-16:00","2026-01-01T00:00:00-18:00","2026-02-03T23:59:60.5Z","2026-02-03T23:59:60.000000501Z")
    val admitted=outside.filter(text => code(uploads.open("a",declared(text)))!="invalid")
    assertEquals(admitted,Nil,"declared starts outside the domain that an open did not refuse `invalid`")
    assertEquals(s.liveUploads("a"),0,"a refused declaration starts no attempt")
    val inside=List("0001-01-01T00:00:00Z","9999-12-31T23:59:59.999999999Z","9999-12-31T24:00:00Z","2026-01-01T00:00:00+15:59:59","2026-01-01T00:00:00-15:59","2026-02-03T23:59:60Z","2026-02-03T23:59:60.0000005Z","2026-02-03t00:00:00.z")
    inside.foreach { text =>
      val opened=uploads.open("a",declared(text)).uploadId
      send(uploads,"a",opened,part(0,head))
      assertEquals(s.headSnapshot("a",uploads.commit("a",opened).sessionId).metadata.startedAt,Some(text))
    }
    // The end of a session is bound by no filter: any instant.
    val ended=declaration(source(),0,head,None); val end=Some("0000-01-01T00:00:00+17:00")
    val opened=uploads.open("a",ended.copy(metadata=ended.metadata.copy(endedAt=end))).uploadId
    send(uploads,"a",opened,part(0,head))
    assertEquals(s.headSnapshot("a",uploads.commit("a",opened).sessionId).metadata.endedAt,end)
  }}

  test("an intent is bound to its declaration for as long as the store keeps an attempt of it or its receipt; the request ids of a source are one name space for uploads and ingest") { store { s =>
    val uploads=s.uploads(s.config,UploadPolicy.production); val archive=s.archive
    val identity=source()
    val open=declaration(identity,0,head,None)
    val other=open.copy(metadata=open.metadata.copy(title="another declaration"))
    val first=uploads.open("a",open)
    assertEquals(still(uploads.open("a",open)),still(first),"the same attempt, with what it has received")
    assertEquals(code(uploads.open("a",other)),"conflict","while the attempt is live")
    // The same request id for another source is another intent.
    val elsewhere=uploads.open("a",declaration(source(),0,head,None,open.requestId))
    assertNotEquals(elsewhere.uploadId,first.uploadId)
    uploads.abort("a",first.uploadId)
    assertEquals(code(uploads.open("a",other)),"conflict","an ended attempt binds its intent while the store keeps it")
    val second=uploads.open("a",open)
    assertNotEquals(second.uploadId,first.uploadId)
    assertEquals((s.uploadRecord(first.uploadId).map(_.attempt),s.uploadRecord(second.uploadId).map(_.attempt)),(Some(1),Some(2)),"a new attempt of the same intent")
    send(uploads,"a",second.uploadId,part(0,head))
    val receipt=uploads.commit("a",second.uploadId)
    val committed=uploads.open("a",open)
    assertEquals((committed.uploadId,committed.phase,committed.receipt),(second.uploadId,UploadPhase.Committed,Some(receipt)))
    assertEquals(code(uploads.open("a",other)),"conflict","a committed intent")
    assertEquals(s.liveUploads("a"),1,"the replays started nothing: the other source's attempt alone is live")
    // One name space with ingest: under the upload's request id, and under an ingest's.
    assertEquals(code(archive.ingest("a",request(identity,1,head++answer).copy(requestId=open.requestId))),"conflict")
    val direct=request(identity,1,head++answer)
    assertEquals(archive.ingest("a",direct).revision,2)
    assertEquals(code(uploads.open("a",declaration(identity,2,head++answer++more,Some(head++answer),direct.requestId))),"conflict")
    assertEquals(archive.ingest("a",direct).revision,2,"the ingest's receipt stands")
  }}

  // The display strings of a declaration: the ones its check holds to scalar Unicode and no more (UploadValidation.
  // metadata), which are the ones a direct ingest stores after its projection (SnapshotProjection: a U+0000 as six
  // characters, a backslash and `u0000`). Each with the way to set it.
  private val nul="\u0000"
  private val displayStrings: List[(String,(Metadata,String) => Metadata)] = List(
    "title" -> ((m,value) => m.copy(title=value)),"producer" -> ((m,value) => m.copy(producer=value)),"project" -> ((m,value) => m.copy(project=Some(value))),
    "gitRemote" -> ((m,value) => m.copy(gitRemote=Some(value))),"gitBranch" -> ((m,value) => m.copy(gitBranch=Some(value))),"gitCommit" -> ((m,value) => m.copy(gitCommit=Some(value))),
    "model" -> ((m,value) => m.copy(model=Some(value))),"a tag" -> ((m,value) => m.copy(tags=List("first",value))))
  /** What `reader` reads of a session's envelope through SessionReads. */
  private def envelope(s: ContractStore,reader: String,id: UUID): (Metadata,SourceIdentity,Completion,Boolean) = {
    val info=s.reader.session(reader,id)
    (info.metadata,info.source,info.completion,info.redacted)
  }
  /** `head` as the first revision of a new source under `metadata`, by an upload of owner a and by a direct ingest of
    * owner b: what each reads of its session's envelope. */
  private def bothPaths(s: ContractStore,uploads: UploadStore,metadata: Metadata): ((Metadata,SourceIdentity,Completion,Boolean),(Metadata,SourceIdentity,Completion,Boolean)) = {
    val identity=source()
    val opened=uploads.open("a",declaration(identity,0,head,None).copy(metadata=metadata))
    assertEquals((opened.phase,opened.receivedParts),(UploadPhase.Open,0))
    send(uploads,"a",opened.uploadId,part(0,head))
    val uploadedId=uploads.commit("a",opened.uploadId).sessionId
    val ingestedId=s.archive.ingest("b",request(identity,0,head).copy(metadata=metadata)).sessionId
    (envelope(s,"a",uploadedId),envelope(s,"b",ingestedId))
  }

  test("a U+0000 in a display string of a declaration is taken as a direct ingest takes it, in each of them (title, producer, project, the git fields, model, a tag) and in all of them at their bounds: the open starts an attempt, and the committed session reads as the ingest of the same session reads, the U+0000 as six characters") { store { s =>
    val uploads=s.uploads(s.config,UploadPolicy.production)
    val plain=Fixtures.snapshot().metadata
    displayStrings.foreach { (name,set) =>
      val (uploadedSession,ingestedSession)=bothPaths(s,uploads,set(plain,s"$name with $nul inside"))
      assertEquals(uploadedSession,ingestedSession,name)
      assertEquals(uploadedSession._1,set(plain,s"$name with \\u0000 inside"),s"$name: as it is stored")
    }
    // Every one at once, as long as a declaration may carry it and all of it U+0000: what the projection lengthens most.
    val longest=nul*UploadPolicy.maxDeclarationFieldBytes
    val tags=List.fill(32)(nul*21)
    val full=displayStrings.init.foldLeft(plain)((m,field) => field._2(m,longest)).copy(tags=tags)
    val (uploadedSession,ingestedSession)=bothPaths(s,uploads,full)
    assertEquals(uploadedSession,ingestedSession)
    assertEquals((uploadedSession._1.title,uploadedSession._1.tags),("\\u0000"*UploadPolicy.maxDeclarationFieldBytes,List.fill(32)("\\u0000"*21)))
  }}

  test("an intent is bound to its declaration as it is stored: one that differs from it only by a U+0000 where the other has the six characters stored for it is the same declaration, and one that differs once both are stored is another, while the attempt is live, once it has ended and once it is committed") { store { s =>
    val uploads=s.uploads(s.config,UploadPolicy.production)
    val identity=source()
    val requestId=UUID.randomUUID()
    def declared(title: String,tag: String): UploadOpen = { val open=declaration(identity,0,head,None,requestId); open.copy(metadata=open.metadata.copy(title=title,tags=List(tag))) }
    val raw=declared(s"a${nul}b",s"t$nul")
    // What a store keeps of `raw`, sent as a declaration of its own, and one of each string that is the other's form.
    val literal=declared("a\\u0000b","t\\u0000")
    val mixed=declared(s"a${nul}b","t\\u0000")
    val others=List(declared(s"a${nul}c",s"t$nul"),declared(s"a${nul}b",s"u$nul"),declared("a\\u0000 b","t\\u0000"),declared(s"a$nul${nul}b",s"t$nul"))
    def refused(): List[String] = others.map(open => code(uploads.open("a",open)))
    val first=uploads.open("a",raw)
    assertEquals(still(uploads.open("a",raw)),still(first),"the declaration itself answers its attempt")
    assertEquals(List(literal,mixed).map(open => uploads.open("a",open).uploadId),List.fill(2)(first.uploadId),"the same declaration once it is stored")
    assertEquals(refused(),List.fill(4)("conflict"),"another declaration once it is stored, while the attempt is live")
    assertEquals(s.liveUploads("a"),1)
    uploads.abort("a",first.uploadId)
    assertEquals(refused(),List.fill(4)("conflict"),"an ended attempt binds its intent")
    // A new attempt of the intent, opened by the other form of its declaration.
    val second=uploads.open("a",literal)
    assertEquals((second.uploadId==first.uploadId,second.phase,s.uploadRecord(second.uploadId).map(_.attempt)),(false,UploadPhase.Open,Some(2)))
    assertEquals(List(raw,mixed).map(open => uploads.open("a",open).uploadId),List.fill(2)(second.uploadId))
    send(uploads,"a",second.uploadId,part(0,head))
    val receipt=uploads.commit("a",second.uploadId)
    assertEquals(List(raw,literal,mixed).map { open => val state=uploads.open("a",open); (state.uploadId,state.phase,state.receipt) },List.fill(3)((second.uploadId,UploadPhase.Committed,Some(receipt))))
    assertEquals(refused(),List.fill(4)("conflict"),"a committed intent")
    assertEquals((envelope(s,"a",receipt.sessionId)._1.title,envelope(s,"a",receipt.sessionId)._1.tags),("a\\u0000b",List("t\\u0000")))
  }}

  test("nothing else that the check of a declaration passes is refused by a store: the other control characters, noncharacters, astral characters, quotes and backslashes in every display string, each string at its byte bound, the declared sizes at the store's limits; and where the check refuses a U+0000, a direct ingest refuses it too") { store { s =>
    val uploads=s.uploads(s.config,UploadPolicy.production)
    val plain=Fixtures.snapshot().metadata
    // Every character below U+0020 but U+0000, DEL, the C1 controls, the line and paragraph separators, a byte order
    // mark, noncharacters, the last code point, and what JSON and SQL escape.
    val controls=((1 to 0x1f)++(0x7f to 0x9f)).map(_.toChar).mkString+"\u2028\u2029\ufeff\ufffe\uffff"+new String(Character.toChars(0x10ffff))+new String(Character.toChars(0x1f40e))+"\"'\\ \\u0000 \\\\ %_"
    val edges=displayStrings.init.foldLeft(plain)((m,field) => field._2(m,controls)).copy(tags=List(controls.take(60),controls.drop(60)))
    val (uploadedEdges,ingestedEdges)=bothPaths(s,uploads,edges)
    assertEquals(uploadedEdges,ingestedEdges)
    assertEquals(uploadedEdges._1,edges,"kept as they were declared")
    // Each string at the bound of a declaration's strings, in characters of one, two, three and four UTF-8 bytes.
    List("x","λ","€",new String(Character.toChars(0x1f40e))).foreach { character =>
      val longest=character*(UploadPolicy.maxDeclarationFieldBytes/character.getBytes(UTF_8).length)
      val bounded=displayStrings.init.foldLeft(plain)((m,field) => field._2(m,longest)).copy(workdir=Some(longest),tags=List.fill(32)(character*(128/character.length)))
      val (uploadedBounded,ingestedBounded)=bothPaths(s,uploads,bounded)
      assertEquals(uploadedBounded,ingestedBounded,character)
      assertEquals(uploadedBounded._1,bounded,character)
    }
    // The declared sizes at the limits of the store's configuration, and the head a source may still take.
    val largest=declaration(source(),0,head,None).copy(rawBytes=UploadPolicy.maxRawBytes(s.config),messageCount=s.config.maxMessages)
    assertEquals(uploads.open("a",largest).phase,UploadPhase.Open)
    // Where a U+0000 is refused by the check, it is refused on both paths, `invalid`.
    val open=declaration(source(),0,head,None)
    val direct=request(source(),0,head)
    assertEquals(List(code(uploads.open("a",open.copy(metadata=plain.copy(workdir=Some(s"/work$nul"))))),code(s.archive.ingest("a",direct.copy(metadata=plain.copy(workdir=Some(s"/work$nul"))))),
      code(uploads.open("a",open.copy(source=open.source.copy(producerSessionId=s"session$nul")))),code(s.archive.ingest("a",direct.copy(source=direct.source.copy(producerSessionId=s"session$nul")))),
      code(uploads.open("a",open.copy(rawPath=s"session$nul.jsonl")))),List.fill(5)("invalid"))
    assertEquals(s.liveUploads("a"),1,"the refused declarations started nothing")
  }}

  test("a source has one live attempt: another intent's open and an ingest are upload-busy while it is live, and neither once it ended or its lease ended; an attempt whose lease ended is recorded Expired only by a unit that takes effect") { store { s =>
    val lease=10.minutes
    val uploads=s.uploads(s.config,UploadPolicy(lease,UploadPolicy.production.liveAttemptsPerOwner)); val archive=s.archive
    val (identity,_)=ingested(s)
    val whole=head++answer
    /** Which try of its intent the attempt is and its recorded phase: an attempt's record but for `cleaned`, which
      * says nothing before a pass (when what an ended attempt received goes is its store's, UploadStore, ''What is
      * kept''). */
    def tried(id: UUID): Option[(Int,UploadPhase)] = s.uploadRecord(id).map(record => (record.attempt,record.phase))
    // An attempt holds its source whatever it is to become: a source that does not exist yet, a replacement, an append.
    val fresh=source()
    val unborn=uploads.open("a",declaration(fresh,0,head,None)).uploadId
    assertEquals((code(archive.ingest("a",request(fresh,0,head))),code(uploads.open("a",declaration(fresh,0,head,None)))),("upload-busy","upload-busy"),"a source that does not exist yet")
    uploads.abort("a",unborn)
    val replacing=uploads.open("a",declaration(identity,1,whole,None)).uploadId
    assertEquals((code(archive.ingest("a",request(identity,1,whole))),code(uploads.open("a",declaration(identity,1,whole,Some(head))))),("upload-busy","upload-busy"),"a replacement")
    uploads.abort("a",replacing)
    val first=uploads.open("a",declaration(identity,1,whole,Some(head))).uploadId
    send(uploads,"a",first,part(0,answer))
    assertEquals(code(uploads.open("a",declaration(identity,1,whole,Some(head)))),"upload-busy","another intent")
    assertEquals(code(archive.ingest("a",request(identity,1,whole))),"upload-busy")
    uploads.abort("a",first)
    val second=uploads.open("a",declaration(identity,1,whole,Some(head))).uploadId
    assertEquals(tried(first),Some((1,UploadPhase.Aborted)))
    send(uploads,"a",second,part(0,answer))
    // The lease ends: the attempt holds its source no longer, though nothing has recorded it Expired.
    s.advance(lease)
    assertEquals(s.uploadRecord(second).map(_.phase),Some(UploadPhase.Open))
    assertEquals(code(uploads.open("a",declaration(identity,2,whole,Some(head)))),"conflict","an open refused for its revision")
    assertEquals(code(archive.ingest("a",request(identity,2,whole))),"conflict","an ingest refused for its revision")
    assertEquals(s.uploadRecord(second).map(_.phase),Some(UploadPhase.Open),"a refused unit records nothing")
    assertEquals(archive.ingest("a",request(identity,1,whole)).revision,2)
    assertEquals(tried(second),Some((1,UploadPhase.Expired)),"the ingest that stored a revision recorded it")
    assertEquals(code(send(uploads,"a",second,part(1,more))),"upload-expired")
    // An open that starts an attempt records the one whose lease ended.
    val third=uploads.open("a",declaration(identity,2,whole++more,Some(whole))).uploadId
    s.advance(lease)
    val fourth=uploads.open("a",declaration(identity,2,whole++more,Some(whole))).uploadId
    assertEquals((s.uploadRecord(third).map(_.phase),s.uploadRecord(fourth).map(_.phase)),(Some(UploadPhase.Expired),Some(UploadPhase.Open)))
    send(uploads,"a",fourth,part(0,more))
    assertEquals(uploads.commit("a",fourth).revision,3)
    // What the ended attempts received is gone after a pass at the latest (a store may have removed it when the next
    // writer came: PostgreSQL's tail takeover, which UploadBoundaryTest holds). The attempts, each the first of an
    // intent of its own, as the store keeps them then.
    pass(s)
    assertEquals(List(first,second,third,fourth).map(id => (s.uploadRecord(id),s.stagedMessages(id))),
      List(UploadPhase.Aborted,UploadPhase.Expired,UploadPhase.Expired,UploadPhase.Committed).map(phase => (Some(UploadRecord(1,phase,true)),0)))
  }}

  test("an owner has at most the policy's number of live attempts: one more is upload-busy until one ends or its lease ends") { store { s =>
    val lease=10.minutes
    val uploads=s.uploads(s.config,UploadPolicy(lease,2))
    def opening(owner: String="a"): String = code(uploads.open(owner,declaration(source(),0,head,None)))
    val first=uploads.open("a",declaration(source(),0,head,None)).uploadId
    assertEquals((opening(),opening(),s.liveUploads("a")),("accepted","upload-busy",2))
    assertEquals(opening("b"),"accepted","the bound is each owner's")
    uploads.abort("a",first)
    assertEquals((opening(),opening(),s.liveUploads("a")),("accepted","upload-busy",2))
    s.advance(lease)
    assertEquals(s.liveUploads("a"),0,"attempts whose lease ended do not count, recorded or not")
    assertEquals((opening(),opening(),opening(),s.liveUploads("a")),("accepted","accepted","upload-busy",2))
  }}

  test("two opens for one source at once: the one in flight takes the source and the other is judged after it, upload-busy for another intent, the same attempt for the same intent") { store { s =>
    val uploads=s.uploads(s.config,UploadPolicy.production)
    val identity=source()
    val open=declaration(identity,0,head,None)
    var arrived=Option.empty[(Arrival[String],Arrival[UUID])]
    val first=s.held(UploadPoint.Open)(uploads.open("a",open)) {
      val another=s.arriving(code(uploads.open("a",declaration(identity,0,head,None))))
      val same=s.arriving(uploads.open("a",open).uploadId)
      arrived=Some((another,same))
    }
    assertEquals(first.phase,UploadPhase.Open)
    assertEquals((arrived.get._1.outcome,arrived.get._2.outcome),("upload-busy",first.uploadId))
    assertEquals(s.liveUploads("a"),1)
  }}

  test("two opens of one owner's sources at its last free place at once: the one in flight takes it, the other is upload-busy") { store { s =>
    val uploads=s.uploads(s.config,UploadPolicy(UploadPolicy.production.ttl,2))
    uploads.open("a",declaration(source(),0,head,None))
    var arrived=Option.empty[Arrival[String]]
    val first=code(s.held(UploadPoint.Open)(uploads.open("a",declaration(source(),0,head,None))) {
      arrived=Some(s.arriving(code(uploads.open("a",declaration(source(),0,head,None)))))
    })
    assertEquals((first,arrived.get.outcome),("accepted","upload-busy"))
    assertEquals(s.liveUploads("a"),2)
  }}

  test("the lease is the store's clock's: an attempt expires its lease after its open and after each accepted part, and not before; a replayed part renews nothing; the Expired attempt takes no part and no commit") { store { s =>
    val lease=10.minutes
    val uploads=s.uploads(s.config,UploadPolicy(lease,UploadPolicy.production.liveAttemptsPerOwner))
    val identity=source()
    val opened=uploads.open("a",declaration(identity,0,head++answer,None))
    val id=opened.uploadId
    assert(opened.expiresInSeconds>lease.toSeconds-10 && opened.expiresInSeconds<=lease.toSeconds,opened.toString)
    s.advance(lease-1.minute)
    val late=uploads.status("a",id)
    assert(late.phase==UploadPhase.Open && late.expiresInSeconds>0 && late.expiresInSeconds<=60,s"not before the lease ended: $late")
    val renewed=send(uploads,"a",id,part(0,head))
    assert(renewed.expiresInSeconds>lease.toSeconds-10 && renewed.expiresInSeconds<=lease.toSeconds,s"an accepted part renews the lease: $renewed")
    s.advance(lease-1.minute)
    val replayed=send(uploads,"a",id,part(0,head))
    assert(replayed.phase==UploadPhase.Open && replayed.expiresInSeconds>0 && replayed.expiresInSeconds<=60,s"a replayed part renews nothing: $replayed")
    s.advance(2.minutes)
    assertEquals(s.uploadRecord(id).map(_.phase),Some(UploadPhase.Open),"nothing has read it yet")
    val expired=uploads.status("a",id)
    assertEquals((expired.phase,expired.expiresInSeconds,expired.receivedParts),(UploadPhase.Expired,0,1))
    assertEquals(s.uploadRecord(id).map(_.phase),Some(UploadPhase.Expired))
    assertEquals(List(code(send(uploads,"a",id,part(1,answer))),code(send(uploads,"a",id,part(0,head))),code(uploads.commit("a",id))),List("upload-expired","upload-expired","upload-expired"))
    assertEquals(uploads.abort("a",id).phase,UploadPhase.Expired,"an ended attempt stays what it became")
  }}

  test("refusals that are recorded: a part, a commit and an abort that find the lease ended record the attempt Expired, a commit whose content differs records it Failed; any other refusal leaves it Open") { store { s =>
    val lease=10.minutes
    val uploads=s.uploads(s.config,UploadPolicy(lease,UploadPolicy.production.liveAttemptsPerOwner))
    def opened(): UUID = uploads.open("a",declaration(source(),0,head++answer,None)).uploadId
    val (byPart,byCommit,byAbort)=(opened(),opened(),opened())
    List(byPart,byCommit,byAbort).foreach(id => send(uploads,"a",id,part(0,head)))
    s.advance(lease)
    assertEquals(List(byPart,byCommit,byAbort).map(s.uploadRecord(_).map(_.phase)),List.fill(3)(Some(UploadPhase.Open)))
    assertEquals(code(send(uploads,"a",byPart,part(1,answer))),"upload-expired")
    assertEquals(s.uploadRecord(byPart).map(_.phase),Some(UploadPhase.Expired),"recorded although the part failed")
    assertEquals(code(uploads.commit("a",byCommit)),"upload-expired")
    assertEquals(s.uploadRecord(byCommit).map(_.phase),Some(UploadPhase.Expired),"recorded although the commit failed")
    assertEquals(uploads.abort("a",byAbort).phase,UploadPhase.Expired)
    assertEquals(s.uploadRecord(byAbort).map(_.phase),Some(UploadPhase.Expired))
    // A commit whose content is not the declared one.
    val short=opened()
    send(uploads,"a",short,part(0,head))
    assertEquals(code(uploads.commit("a",short)),"content-mismatch")
    assertEquals(s.uploadRecord(short).map(_.phase),Some(UploadPhase.Failed),"recorded although the commit failed")
    val failed=uploads.status("a",short)
    assertEquals((failed.phase,failed.failure,failed.receipt),(UploadPhase.Failed,Some("content-mismatch"),None))
    assertEquals(List(code(uploads.commit("a",short)),code(send(uploads,"a",short,part(1,answer))),uploads.abort("a",short).phase.toString),List("conflict","conflict","Failed"))
    // Refusals that record nothing: the attempt stays Open and takes the corrected part.
    val kept=opened()
    send(uploads,"a",kept,part(0,head))
    val before=still(uploads.status("a",kept))
    assertEquals(List(code(send(uploads,"a",kept,part(1,answer).copy(sha256="0"*64))),code(send(uploads,"a",kept,part(2,answer))),code(send(uploads,"a",kept,part(1,pi("u1","a1","assistant","an id of part 0",2)))),
      code(send(uploads,"a",kept,part(0,answer)))),List("invalid","conflict","invalid","conflict"))
    assertEquals((still(uploads.status("a",kept)),s.uploadRecord(kept).map(_.phase)),(before,Some(UploadPhase.Open)))
    send(uploads,"a",kept,part(1,answer))
    assertEquals(uploads.commit("a",kept).revision,1)
  }}

  test("a part in flight when its lease ends does not renew it: the part is upload-expired and leaves nothing, and the attempt no longer counts for its owner") { store { s =>
    // The owner's bound is 2 throughout; one attempt keeps its place for an hour, the other's lease is 2 s and ends
    // while its part is held after the part's checks.
    val lasting=s.uploads(s.config,UploadPolicy(UploadPolicy.production.ttl,2))
    val brief=s.uploads(s.config,UploadPolicy(2.seconds,2))
    lasting.open("a",declaration(source(),0,head,None))
    val a=brief.open("a",declaration(source(),0,head,None)).uploadId
    val sending=code(s.held(UploadPoint.Part)(send(brief,"a",a,part(0,head)))(s.passLease(a)))
    assertEquals(sending,"upload-expired")
    assertEquals((s.stagedMessages(a),s.uploadRecord(a).map(_.phase)),(0,Some(UploadPhase.Open)),"nothing of the part is left, and the refusal itself records nothing")
    assertEquals(code(lasting.open("a",declaration(source(),0,head,None))),"accepted","the place of the attempt whose lease ended is free")
    val expired=brief.status("a",a)
    assertEquals((expired.phase,expired.receivedParts),(UploadPhase.Expired,0))
    assertEquals(s.liveUploads("a"),2)
  }}

  test("the commit is the only visibility point: nothing of an attempt is read before it, of a new source or of an append, and nothing of one that never commits") { store { s =>
    val uploads=s.uploads(s.config,UploadPolicy.production); val archive=s.archive
    // A new source: no session, no job, nothing to claim.
    val fresh=source()
    val opening=uploads.open("b",declaration(fresh,0,head,None)).uploadId
    send(uploads,"b",opening,part(0,head))
    assertEquals((archive.statuses("b",0,100).total,s.queue.rows.size,archive.claim(Set(s.config.profile),ClaimScope.Owner("b"),300)),(0,0,None))
    val created=uploads.commit("b",opening)
    assertEquals((archive.statuses("b",0,100).jobs.map(job => (job.id,job.revision,job.state)),archive.session("b",created.sessionId).revision),(List((created.jobId,1,JobState.Queued)),1))
    assertEquals(archive.claim(Set(s.config.profile),ClaimScope.Owner("b"),300).map(_.jobId),Some(created.jobId))
    // An append: the head reads as before, whatever the attempt has received and however it ends.
    val (identity,receipt)=ingested(s)
    val id=receipt.sessionId
    val views=List(ContentView(1,None),ContentView(2,None))
    val before=reads(s,"a",id,views)
    val abandoned=uploads.open("a",declaration(identity,1,head++answer,Some(head))).uploadId
    send(uploads,"a",abandoned,part(0,answer))
    assertEquals(s.stagedMessages(abandoned),1)
    assertEquals(reads(s,"a",id,views),before,"an attempt with a part")
    uploads.abort("a",abandoned)
    assertEquals(reads(s,"a",id,views),before,"an aborted attempt")
    val failing=uploads.open("a",declaration(identity,1,head++answer++more,Some(head))).uploadId
    send(uploads,"a",failing,part(0,answer))
    assertEquals(code(uploads.commit("a",failing)),"content-mismatch")
    assertEquals(reads(s,"a",id,views),before,"an attempt whose commit failed")
    assertEquals(uploaded(uploads,"a",identity,1,head++answer,Some(head)).revision,2)
    assertEquals((archive.session("a",id).revision,messages(s,id,2).map(_.id),raw(s,id,2)),(2,List("u1","a1"),(head++answer).raw))
    assert(reads(s,"a",id,views)!=before)
    assertEquals((messages(s,id,1).map(_.id),raw(s,id,1)),(List("u1"),head.raw),"the revision before it reads as it did")
  }}

  test("the commit is the head switch of an ingest: the unfinished jobs of older revisions end and the head's job is queued as an ingest of the same content leaves them, and the receipt answers every repeat") { store { s =>
    val uploads=s.uploads(s.config,UploadPolicy.production); val archive=s.archive
    /** What a switch over a predecessor in `state` leaves: the predecessor's job, and of the head's job its state, its
      * attempts and whether it waits since the predecessor did and in its class. */
    def switched(state: String,byUpload: Boolean,owner: String): (JobState,Option[String],JobState,Int,Boolean,Option[Boolean]) = {
      val (identity,first)=ingested(s,owner)
      val since=s.queueRow(first.jobId).waitingSince
      // The predecessor claimed, with whatever else its owner has to claim (the heads of the sources before this one).
      def claimed(): Unit = assert(Iterator.continually(archive.claim(Set(s.config.profile),ClaimScope.Owner(owner),300)).takeWhile(_.nonEmpty).exists(_.exists(_.jobId==first.jobId)),"the predecessor was to be claimed")
      if(state=="leased") claimed()
      if(state=="lease-ended") { claimed(); s.advance(301.seconds) }
      // The switch is at another time than the one since which the predecessor waits.
      s.advance(1.minute)
      val next=if(byUpload) uploaded(uploads,owner,identity,1,head++answer,Some(head)) else archive.ingest(owner,request(identity,1,head++answer))
      assertEquals((next.sessionId,next.revision),(first.sessionId,2))
      val (old,queued)=(s.job(first.jobId),s.queueRow(next.jobId))
      (old.state,old.error,queued.state,queued.attempts,queued.waitingSince==since,queued.bulk)
    }
    for(state <- List("queued","leased","lease-ended")) assertEquals(switched(state,true,"a"),switched(state,false,"b"),s"over a $state predecessor")
    assertEquals(switched("queued",true,"c"),(JobState.Failed,Some(Jobs.supersededRevision),JobState.Queued,0,true,Some(false)))
    // The receipt: of the commit, of its repeat, of the open's repeat.
    val identity=source()
    val open=declaration(identity,0,head,None)
    val id=uploads.open("a",open).uploadId
    send(uploads,"a",id,part(0,head))
    val receipt=uploads.commit("a",id)
    assertEquals((receipt.requestId,receipt.revision),(open.requestId,1))
    assertEquals((uploads.commit("a",id),uploads.open("a",open).receipt,uploads.status("a",id).receipt),(receipt,Some(receipt),Some(receipt)))
    assertEquals(archive.statuses("a",0,100).jobs.count(_.id==receipt.jobId),1)
  }}

  test("an ingest beside an attempt: refused while the attempt is live; once it ended the ingest stores its revision where the attempt had received its part; an ingest that arrives during a commit is judged against the commit's head") { store { s =>
    val uploads=s.uploads(s.config,UploadPolicy.production); val archive=s.archive
    val (identity,receipt)=ingested(s)
    val id=receipt.sessionId
    val abandoned=uploads.open("a",declaration(identity,1,head++pi("a1","u1","assistant","abandoned answer",2),Some(head))).uploadId
    send(uploads,"a",abandoned,part(0,pi("a1","u1","assistant","abandoned answer",2)))
    val appending=request(identity,1,head++answer)
    assertEquals(code(archive.ingest("a",appending)),"upload-busy")
    uploads.abort("a",abandoned)
    assertEquals(archive.ingest("a",appending).revision,2)
    assertEquals((messages(s,id,2).map(_.text),raw(s,id,2)),(List("question","answer"),(head++answer).raw))
    // A commit in flight and an ingest that expects the commit's revision: it waits, and stores the next one.
    val upload=uploads.open("a",declaration(identity,2,head++answer++more,Some(head++answer))).uploadId
    send(uploads,"a",upload,part(0,more))
    val last=pi("a2","u2","assistant","last answer",4)
    var arrived=Option.empty[(Arrival[String],Arrival[Int])]
    val committed=s.held(UploadPoint.Commit)(uploads.commit("a",upload)) {
      val stale=s.arriving(code(archive.ingest("a",request(identity,2,head++answer++more))))
      val following=s.arriving(archive.ingest("a",request(identity,3,head++answer++more++last)).revision)
      arrived=Some((stale,following))
    }
    assertEquals(committed.revision,3)
    assertEquals((arrived.get._1.outcome,arrived.get._2.outcome),("conflict",4),"each ingest decided on the head the commit left")
    assertEquals((messages(s,id,3).map(_.id),messages(s,id,4).map(_.id)),(List("u1","a1","u2"),List("u1","a1","u2","a2")))
    assertEquals(archive.session("a",id).revision,4)
    pass(s)
    assertEquals((s.stagedMessages(abandoned),s.uploadRecord(abandoned).map(_.cleaned)),(0,Some(true)),"after a pass at the latest nothing is left of what the aborted attempt received")
  }}

  test("a purge of the source ends its live attempt Aborted with the failure purged: every part, the commit and an open on the source are gone from then on") { store { s =>
    val uploads=s.uploads(s.config,UploadPolicy.production); val archive=s.archive
    val (identity,receipt)=ingested(s)
    // An attempt that its client aborted before the purge: it answers by its phase afterwards too.
    val earlier=uploads.open("a",declaration(identity,1,head++answer,Some(head))).uploadId
    send(uploads,"a",earlier,part(0,answer))
    uploads.abort("a",earlier)
    val upload=uploads.open("a",declaration(identity,1,head++answer++more,Some(head))).uploadId
    send(uploads,"a",upload,part(0,answer))
    s.purge(receipt.sessionId)
    assertEquals(List(code(send(uploads,"a",earlier,part(1,more))),code(uploads.commit("a",earlier)),uploads.status("a",earlier).failure.toString),List("conflict","conflict","None"),"an attempt that ended before the purge")
    assertEquals(s.uploadRecord(upload).map(_.phase),Some(UploadPhase.Aborted),"in the purge's own unit")
    val aborted=uploads.status("a",upload)
    assertEquals((aborted.phase,aborted.failure,aborted.receivedParts),(UploadPhase.Aborted,Some(Uploads.purged),1))
    assertEquals(List(code(send(uploads,"a",upload,part(1,more))),code(send(uploads,"a",upload,part(0,answer))),code(uploads.commit("a",upload)),code(uploads.open("a",declaration(identity,1,head++answer,Some(head)))),
      code(uploads.open("a",declaration(identity,0,head,None))),code(archive.ingest("a",request(identity,1,head++answer)))),List.fill(6)("gone"))
    assertEquals(uploads.abort("a",upload).failure,Some(Uploads.purged))
    assertEquals(code(archive.session("a",receipt.sessionId)),"not-found")
    // What the attempt received goes with what the purge left.
    pass(s)
    assertEquals((s.leftBehind(receipt.sessionId),s.stagedMessages(upload),s.uploadRecord(upload)),(0,0,Some(UploadRecord(1,UploadPhase.Aborted,true))))
  }}

  test("a purge that arrives during a part or a commit in flight takes effect after it: the part is accepted and its attempt then ends purged, the commit's revision is purged with its source") { store { s =>
    val uploads=s.uploads(s.config,UploadPolicy.production); val archive=s.archive
    def opened(): (UUID,UUID,UploadOpen) = {
      val (identity,receipt)=ingested(s)
      val open=declaration(identity,1,head++answer,Some(head))
      (receipt.sessionId,uploads.open("a",open).uploadId,open)
    }
    val (parted,partUpload,_)=opened()
    var purging=Option.empty[Arrival[Unit]]
    val state=s.held(UploadPoint.Part)(send(uploads,"a",partUpload,part(0,answer))) { purging=Some(s.arriving(s.purge(parted))) }
    assertEquals((state.phase,state.receivedParts),(UploadPhase.Open,1),"the part ended before the purge aborted its attempt")
    purging.get.outcome
    assertEquals(code(uploads.commit("a",partUpload)),"gone")
    assertEquals((uploads.status("a",partUpload).phase,uploads.status("a",partUpload).failure),(UploadPhase.Aborted,Some(Uploads.purged)))
    val (committed,commitUpload,commitOpen)=opened()
    send(uploads,"a",commitUpload,part(0,answer))
    assertEquals(s.held(UploadPoint.Commit)(uploads.commit("a",commitUpload)) { purging=Some(s.arriving(s.purge(committed))) }.revision,2,"the commit ended before the purge")
    purging.get.outcome
    // The committed attempt answers as before the purge, though its revision went with the source.
    val kept=uploads.status("a",commitUpload)
    assertEquals((kept.phase,kept.receipt.map(_.revision),uploads.commit("a",commitUpload).revision,uploads.open("a",commitOpen)),(UploadPhase.Committed,Some(2),2,kept))
    List(parted,committed).foreach(id => assertEquals(code(archive.session("a",id)),"not-found"))
    assertEquals(code(archive.messages("a",committed,0,100,Some(ContentView(2,None)))),"not-found")
  }}

  test("no operation of an upload advances the security or the indexing epoch: not a commit of a new source or of an append, not an abort, an ended lease, a failed commit, nor the pass that removes what they left") { store { s =>
    val lease=10.minutes
    val uploads=s.uploads(s.config,UploadPolicy(lease,UploadPolicy.production.liveAttemptsPerOwner))
    val before=(s.epochs.security(),s.epochs.indexing())
    val identity=source()
    assertEquals(uploaded(uploads,"a",identity,0,head,None).revision,1)
    assertEquals(uploaded(uploads,"a",identity,1,head++answer,Some(head)).revision,2)
    val aborted=uploads.open("a",declaration(source(),0,head,None)).uploadId
    send(uploads,"a",aborted,part(0,head)); uploads.abort("a",aborted)
    val failed=uploads.open("a",declaration(source(),0,head++answer,None)).uploadId
    send(uploads,"a",failed,part(0,head)); assertEquals(code(uploads.commit("a",failed)),"content-mismatch")
    val expiring=uploads.open("a",declaration(identity,2,head++answer++more,Some(head++answer))).uploadId
    send(uploads,"a",expiring,part(0,more))
    s.advance(lease)
    assertEquals(uploads.status("a",expiring).phase,UploadPhase.Expired)
    assertEquals((s.epochs.security(),s.epochs.indexing()),before)
    pass(s)
    assertEquals(List(aborted,failed,expiring).map(s.uploadRecord(_).map(_.cleaned)),List.fill(3)(Some(true)))
    s.advance(Uploads.retention+1.minute)
    pass(s)
    assertEquals(List(aborted,failed,expiring).map(s.uploadRecord),List(None,None,None))
    assertEquals((s.epochs.security(),s.epochs.indexing()),before)
  }}

  test("every operation is its owner's: another owner's attempt and an unknown one are not-found, an owner that is not enabled is unauthorized; an attempt outlasts its owner's disabling") { store { s =>
    val uploads=s.uploads(s.config,UploadPolicy.production)
    val identity=source()
    val id=uploads.open("a",declaration(identity,0,head++answer,None)).uploadId
    send(uploads,"a",id,part(0,head))
    def all(owner: String,attempt: UUID): List[String] = List(code(uploads.status(owner,attempt)),code(send(uploads,owner,attempt,part(1,answer))),code(uploads.commit(owner,attempt)),code(uploads.abort(owner,attempt)))
    assertEquals(all("b",id),List.fill(4)("not-found"),"another owner's")
    assertEquals(all("a",UUID.randomUUID()),List.fill(4)("not-found"),"one the store does not keep")
    s.disable("a")
    assertEquals(code(uploads.open("a",declaration(source(),0,head,None)))::code(uploads.open("a",declaration(identity,0,head++answer,None)))::all("a",id),List.fill(6)("unauthorized"))
    s.enable("a")
    assertEquals(still(uploads.status("a",id)).receivedParts,1,"the refused operations changed nothing")
    send(uploads,"a",id,part(1,answer))
    assertEquals(uploads.commit("a",id).revision,1)
  }}

  // The target here is no registered profile, which is refused whatever the owner's indexing. The other half of the rule
  // (a registered profile that the deployment does not execute is refused only while the owner's indexing is on; a parked
  // owner's open and commit are admitted and its job queued under the retained target) is held on PostgreSQL alone, by
  // OwnerIndexingJobsTest ("a parked owner archives new snapshots and uploads despite an unexecutable retained target"),
  // until the in-memory archive can represent a registered profile that is not executed.
  test("an open that starts an attempt and a commit are admitted as an ingest of their owner is: unavailable while the owner's target is no registered profile, and the attempt stays Open") { store { s =>
    val uploads=s.uploads(s.config,UploadPolicy.production); val archive=s.archive
    val (identity,_)=ingested(s)
    val id=uploads.open("a",declaration(identity,1,head++answer,Some(head))).uploadId
    send(uploads,"a",id,part(0,answer))
    s.retarget("a","no-such-profile")
    assertEquals(List(code(archive.ingest("a",request(source(),0,head))),code(uploads.open("a",declaration(source(),0,head,None))),code(uploads.commit("a",id))),List.fill(3)("unavailable"))
    assertEquals((s.uploadRecord(id).map(_.phase),still(uploads.status("a",id)).receivedParts),(Some(UploadPhase.Open),1),"the refused commit recorded nothing")
    s.retarget("a",s.config.profile)
    assertEquals(uploads.commit("a",id).revision,2)
  }}

  test("an abort ends an Open attempt and changes no ended one; an ended attempt takes no part and no commit, and its intent may be opened again") { store { s =>
    val uploads=s.uploads(s.config,UploadPolicy.production)
    val identity=source()
    val open=declaration(identity,0,head,None)
    val id=uploads.open("a",open).uploadId
    send(uploads,"a",id,part(0,head))
    val aborted=uploads.abort("a",id)
    assertEquals((aborted.phase,aborted.expiresInSeconds,aborted.receivedParts,aborted.failure),(UploadPhase.Aborted,0,1,None))
    assertEquals((uploads.abort("a",id),uploads.status("a",id)),(aborted,aborted))
    assertEquals(List(code(send(uploads,"a",id,part(1,answer))),code(send(uploads,"a",id,part(0,head))),code(uploads.commit("a",id))),List("conflict","conflict","conflict"))
    assertEquals(s.liveUploads("a"),0)
    val again=uploads.open("a",open)
    assertEquals((again.uploadId==id,again.phase,again.receivedParts),(false,UploadPhase.Open,0))
    send(uploads,"a",again.uploadId,part(0,head))
    assertEquals(uploads.commit("a",again.uploadId).revision,1)
    assertEquals(uploads.status("a",id),aborted,"the earlier attempt stays what it became")
  }}

  test("whether a committed revision continues its head is the declaration's: with a base it is stored after the head, without one apart from it, whatever its content") { store { s =>
    val uploads=s.uploads(s.config,UploadPolicy.production)
    def epochs(base: Boolean): Int = {
      val (identity,receipt)=ingested(s)
      assertEquals(uploaded(uploads,"a",identity,1,head++answer,Option.when(base)(head)).revision,2)
      assertEquals((messages(s,receipt.sessionId,2).map(_.id),raw(s,receipt.sessionId,2)),(List("u1","a1"),(head++answer).raw))
      s.purge(receipt.sessionId)
      s.leftBehind(receipt.sessionId)
    }
    assertEquals((epochs(true),epochs(false)),(1,2))
  }}
}
final class UploadStoreDummyTest extends UploadStoreContract(MemoryAdapter) {
  test("an upload part refused after staging leaves the accepted counts and ordinal unchanged") {
    import UploadFixtures.*
    import chronicle.storage.memory.{MemoryArchive,MemoryUploads,MemoryVectorForm}
    val config=Fixtures.config(); val catalog=IndexProfileCatalog.current(config)
    var refused=false
    val archive=new MemoryArchive(config,catalog,new StoreClock(MemoryStore.start),MemoryVectorForm.Piece) {
      override protected def makeUploads(api: MemoryUploads.Archive): MemoryUploads = new MemoryUploads(api) {
        override protected def leaseChanged(id: UUID,until: Option[java.time.Instant]): Unit =
          if(refused) throw DomainError("test","refused part at the end of its write")
      }
    }
    archive.start(ArchiveDeclaration.of(config,catalog),_ => ())
    val uploads=archive.uploads(config,UploadPolicy.production)
    val content=header(3)++pi("u1","s","user","question",1)
    val opened=uploads.open("a",declaration(source(),0,content,None))
    val body=part(0,content)
    refused=true
    assertEquals(code(send(uploads,"a",opened.uploadId,body)),"test")
    refused=false
    assertEquals(uploads.status("a",opened.uploadId),opened)
    assertEquals(send(uploads,"a",opened.uploadId,body).receivedParts,1)
  }

  test("purge maintenance releases a committed append's payload but not its replay") {
    import UploadFixtures.*
    val config=Fixtures.config(); val catalog=IndexProfileCatalog.current(config)
    val archive=new DummyArchive(config,catalog,new StoreClock(MemoryStore.start),SpaceForm.registered(config))
    val uploads=archive.uploads(config,UploadPolicy.production)
    val identity=source()
    val head=header(3)++pi("u1","s","user","question",1)
    val delta=pi("a1","u1","assistant","answer",2)
    archive.ingest("a",request(identity,0,head))
    val open=declaration(identity,1,head++delta,Some(head))
    val id=uploads.open("a",open).uploadId
    send(uploads,"a",id,part(0,delta))
    val receipt=uploads.commit("a",id)
    val committed=uploads.status("a",id)
    archive.purge(receipt.sessionId)
    import cats.effect.unsafe.implicits.global
    archive.deletePurged.unsafeRunSync()
    assert(!archive.uploadPayloadHeld(id))
    assert(!archive.headPayloadHeld(receipt.sessionId))
    assertEquals(uploads.open("a",open),committed)
    assertEquals(uploads.commit("a",id),receipt)
    assertEquals(code(archive.ingest("a",request(identity,2,head++delta))),"gone")
  }
}
final class UploadStorePostgresTest extends UploadStoreContract(PostgresAdapter)
