package chronicle

import chronicle.api.*
import java.nio.charset.StandardCharsets.UTF_8
import java.util.UUID

/** The rules of part uploads that every store applies (Uploads), without a store: the arithmetic of the limits at
  * the maxima that no content reaches (the counts UploadProtocolTest writes into a PostgreSQL row), what a commit
  * compares with its declaration, what an ended attempt refuses and what an attempt answers. What the stores make of
  * them is UploadStoreContract's. */
final class UploadRulesTest extends munit.FunSuite {
  import UploadFixtures.{Content,code,declaration,header,part,pi,source}
  private val mebibyte=1024*1024
  private val head=header(3)++pi("u1","s","user","question",1)
  private val answer=pi("a1","u1","assistant","answer",2)
  /** An attempt as a store would keep it. */
  private final case class Facts(declaration: UploadOpen,parts: Int=0,messages: Int=0,rawBytes: Long=0,messageEnd: Int=0,rawEnd: Long=0,recordEnd: Long=0,
      rawState: Array[Byte]=ResumableSha256().state,chain: Array[Byte]=MessageChain.initial,maxRecordIndex: Int= -1,phase: UploadPhase=UploadPhase.Open,
      failure: Option[String]=None,receipt: Option[IngestReceipt]=None,lastPart: Option[String]=None,expiresIn: Int=60) extends UploadAttempt {
    val id: UUID = UUID.nameUUIDFromBytes("attempt".getBytes(UTF_8))
    def requestId: UUID = declaration.requestId
  }
  private val open=declaration(source(),0,head++answer,None)
  /** A part's content as Uploads.received leaves it, of `records` records and `rawBytes` raw bytes. */
  private def content(records: Int,rawBytes: Long,messages: Int=0): Uploads.Received =
    Uploads.Received(List.fill(messages)(Message("m",None,"user","text",None,0)),rawBytes,records,Nil,Nil,None,None)
  private def admitted(config: Config,facts: Facts,ordinal: Int,received: Uploads.Received): String = code(Uploads.admitted(config,facts,UploadPart(ordinal,"","",Nil),received))

  test("the limits' arithmetic at the maxima no content reaches: a revision of exactly the largest record count, one past it through its base or its accepted parts, a part past the largest ordinal, a raw end near the largest file, without overflow") {
    val maximum=Int.MaxValue
    val config=Fixtures.config().copy(maxFileBytes=4L*1024*1024*1024)
    val vast=config.copy(maxFileBytes=1L<<62)
    val wide=config.copy(maxFileBytes=Long.MaxValue-mebibyte+1)
    assertEquals(List[(String,Any)](
      "a revision of exactly the maximum" -> admitted(config,Facts(open,recordEnd=maximum-1),0,content(1,10)),
      "an append past it through its base" -> admitted(config,Facts(open,recordEnd=maximum),0,content(2,10)),
      "an upload past it through its accepted records" -> admitted(config,Facts(open,parts=1,recordEnd=maximum-1),1,content(2,10)),
      "a part past the largest ordinal" -> admitted(vast,Facts(open,parts=maximum),maximum,content(1,10)),
      "an append past the raw-byte maximum through its base" -> admitted(wide,Facts(open,rawEnd=Long.MaxValue-mebibyte),0,content(1,mebibyte.toLong)),
      "a raw end of exactly the maximum" -> admitted(wide,Facts(open,rawEnd=Long.MaxValue-mebibyte),0,content(1,1)),
      "the part bound of the largest maxFileBytes" -> UploadPolicy.maxParts(config.copy(maxFileBytes=Long.MaxValue)),
      "the part bound of a file of one byte" -> UploadPolicy.maxParts(config.copy(maxFileBytes=1))),
      List[(String,Any)]("a revision of exactly the maximum" -> "accepted","an append past it through its base" -> "too-large","an upload past it through its accepted records" -> "too-large",
        "a part past the largest ordinal" -> "too-large","an append past the raw-byte maximum through its base" -> "too-large","a raw end of exactly the maximum" -> "accepted",
        "the part bound of the largest maxFileBytes" -> maximum.toLong,"the part bound of a file of one byte" -> 1025L))
  }
  test("a part is the attempt's next one and keeps the revision, its base included, within the messages and the raw bytes of its store") {
    val config=Fixtures.config().copy(maxMessages=10,maxFileBytes=1000)
    val held=Facts(open,parts=2,messageEnd=8,rawEnd=900)
    assertEquals(List(admitted(config,held,2,content(1,100,messages=2)),admitted(config,held,2,content(1,101,messages=2)),admitted(config,held,2,content(1,100,messages=3)),
      admitted(config,held,3,content(1,1)),admitted(config,held.copy(parts=1025),1025,content(1,1))),List("accepted","too-large","too-large","conflict","too-large"))
    assertEquals(intercept[DomainError](Uploads.replayed("a"*64,part(0,head))).code,"conflict")
    Uploads.replayed(part(0,head).sha256,part(0,head))
  }
  test("a commit compares the raw's digest and size, the messages' count and chain, the parents and the record indexes with the declaration, and names each difference; a declaration at the largest revision is too-large") {
    val whole=head++answer
    val raw=whole.raw.getBytes(UTF_8)
    val matching=Facts(open,parts=1,messages=2,rawBytes=raw.length.toLong,messageEnd=2,rawEnd=raw.length.toLong,recordEnd=3,rawState=ResumableSha256().update(raw).state,
      chain=MessageChain.extend(MessageChain.initial,whole.messages),maxRecordIndex=2)
    assertEquals((Uploads.mismatches(matching,0),Uploads.failing(matching,0)),(Nil,None))
    val headOnly=head.raw.getBytes(UTF_8)
    assertEquals(List(
      Uploads.mismatches(matching.copy(rawState=ResumableSha256().update(headOnly).state),0),Uploads.mismatches(matching.copy(rawEnd=1),0),Uploads.mismatches(matching.copy(messageEnd=1),0),
      Uploads.mismatches(matching.copy(chain=MessageChain.initial),0),Uploads.mismatches(matching,1),Uploads.mismatches(matching.copy(maxRecordIndex=3),0),Uploads.mismatches(matching.copy(recordEnd=Int.MaxValue.toLong+1),0)),
      List(List("raw digest"),List("raw bytes"),List("message count"),List("message chain"),List("every parentId resolved"),List("every recordIndex below the record count"),List(s"at most ${Int.MaxValue} records")))
    val refused=Uploads.failing(matching.copy(messageEnd=1),2).get
    assertEquals((refused.code,refused.detail),("content-mismatch","the uploaded content differs from the declaration: message count, every parentId resolved"))
    assertEquals(Uploads.failing(matching.copy(declaration=open.copy(expectedRevision=Int.MaxValue)),0).map(_.code),Some("too-large"))
    assertEquals(code(Uploads.startable(Int.MaxValue,open.copy(expectedRevision=Int.MaxValue))),"too-large")
    assertEquals((code(Uploads.startable(1,open)),code(Uploads.startable(0,open))),("conflict","accepted"))
  }
  test("an attempt that is not Open refuses parts and the commit by its phase, and answers no time left of a lease") {
    val facts=Facts(open,parts=1,messages=1,rawBytes=7,lastPart=Some("digest"))
    assertEquals(List(UploadPhase.Open,UploadPhase.Expired,UploadPhase.Aborted,UploadPhase.Failed,UploadPhase.Committed).map(phase => Uploads.writable(facts.copy(phase=phase)).map(_.code)),
      List(None,Some("upload-expired"),Some("conflict"),Some("conflict"),Some("conflict")))
    assertEquals(Uploads.writable(facts.copy(phase=UploadPhase.Aborted,failure=Some(Uploads.purged))).map(_.code),Some("gone"))
    val limits=UploadPolicy.limits(Fixtures.config())
    assertEquals(Uploads.state(facts,limits),UploadState(facts.id,open.requestId,UploadPhase.Open,false,1,7,1,Some("digest"),60,limits,None,None))
    assertEquals(Uploads.state(facts.copy(phase=UploadPhase.Expired),limits).expiresInSeconds,0)
    assertEquals(Uploads.state(facts.copy(declaration=open.copy(base=Some(head.base))),limits).append,true)
  }
  test("the head is a declared base when its path, digest, size, message count and chain are the base's") {
    val base=head.base
    val appending=declaration(source(),1,head++answer,Some(head))
    val chain=MessageChain.extend(MessageChain.initial,head.messages)
    def continues(path: String="session.jsonl",digest: String=base.digest,rawBytes: Long=base.rawBytes,messages: Int=base.messageCount,of: Array[Byte]=chain): Boolean = Uploads.continues(appending,base,path,digest,rawBytes,messages,of)
    assertEquals(List(continues(),continues(path="other.jsonl"),continues(digest="0"*64),continues(rawBytes=base.rawBytes+1),continues(messages=0),continues(of=MessageChain.initial)),List(true,false,false,false,false,false))
  }
  test("the stored form of a declaration is the projection of a direct ingest, applied to its metadata alone: a U+0000 of a display string as six characters, nothing else changed, the same when applied again; a declaration and the one that already has those characters are bound alike") {
    val open=declaration(source(),0,header(3)++pi("u1","s","user","question",1),None)
    val nul=open.metadata.copy(title="a\u0000b",producer="p\u0000",project=Some("\u0000"),workdir=Some("/work"),gitRemote=Some("r\u0000"),gitBranch=Some("b\u0000\u0000"),gitCommit=Some("\u0000c"),model=Some("m\u0000"),tags=List("t\u0000","plain \\u0000"))
    val declared=open.copy(metadata=nul)
    val stored=Uploads.stored(declared)
    // The projection itself, of the ingest request with the same metadata.
    assertEquals(stored.metadata,SnapshotProjection(Fixtures.snapshot().copy(metadata=nul)).metadata)
    assertEquals(stored.metadata,nul.copy(title="a\\u0000b",producer="p\\u0000",project=Some("\\u0000"),gitRemote=Some("r\\u0000"),gitBranch=Some("b\\u0000\\u0000"),gitCommit=Some("\\u0000c"),model=Some("m\\u0000"),tags=List("t\\u0000","plain \\u0000")))
    assertEquals(stored.copy(metadata=nul),declared,"nothing but the metadata")
    assertEquals((Uploads.stored(stored),Uploads.stored(open)),(stored,open),"again, and of a declaration without one")
    assertEquals(Uploads.declarationDigest(Uploads.stored(declared)),Uploads.declarationDigest(Uploads.stored(stored)))
    assertNotEquals(Uploads.declarationDigest(declared),Uploads.declarationDigest(stored))
  }
}
