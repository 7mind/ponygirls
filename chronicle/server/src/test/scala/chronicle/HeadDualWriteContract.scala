package chronicle

import chronicle.api.*
import java.time.Instant
import java.util.UUID
import java.util.concurrent.{CountDownLatch,TimeUnit}
import java.util.concurrent.atomic.AtomicReference
import ponygirls.auth.{IndexingChoice,IndexingPolicy,IndexingService}
import ponygirls.retrieval.*

abstract class HeadDualWriteContract extends munit.FunSuite {
  import UploadFixtures.*

  protected val owner="a"
  protected val indexing=IndexingPolicy(defaultEnabled=true,allowOptIn=true,allowOptOut=true)
  protected type Reader[A] = (UUID => Int,RetrievalReads,RetrievalReads) => A
  protected trait Store {
    def archive: SessionArchive & SessionReads
    def uploads: UploadStore
    def units: SearchUnits
    def expire(attempt: UUID): Unit
    def read[A](work: Reader[A]): A
    def readerAtBoundary(thread: Thread,inSnapshot: CountDownLatch): Unit
    def revisionAndAttemptCounts: (Long,Long)
  }
  protected def fixture(run: (Store,(() => Unit) => Unit) => Unit): Unit

  protected final class AfterHeadWrite {
    private val next=new AtomicReference[Option[() => Unit]](None)
    def arm(action: () => Unit): Unit = {
      assert(next.compareAndSet(None,Some(action)))
    }
    def run(): Unit = next.getAndSet(None).foreach(_())
  }

  protected def await(latch: CountDownLatch): Unit =
    Check(latch.await(UploadHooks.patience.toSeconds,TimeUnit.SECONDS),"test","head switch did not reach its barrier")

  private val first=header(3)++pi("u1","s","user","aardvark",1)
  private val delta=pi("u2","u1","user","albatross",2)
  // The maximum of the upload aggregate is in the base, not in the last or only newly uploaded message.
  private val olderTime="2025-01-01T00:00:00Z"
  private val append=delta.copy(lines=delta.lines.map(_.replace("2026-01-01T00:00:02Z",olderTime)),
    messages=delta.messages.map(_.copy(timestamp=Some(olderTime))))
  private val project="orchard"
  private val metadata=Fixtures.snapshot().metadata.copy(title="nectarine",project=Some(project),tags=List("MiX", "mix"))
  private val maximumTags=32
  private val fullTags=(1 to maximumTags).map(i => s"Tag$i").toList

  private def snapshot(identity: SourceIdentity,prior: Int,content: Content,meta: Metadata): IngestRequest =
    request(identity,prior,content).copy(metadata=meta)

  private def stage(f: Store,identity: SourceIdentity,prior: Int,content: Content,base: Option[Content],meta: Metadata): UploadState = {
    val open=f.uploads.open(owner,declaration(identity,prior,content,base).copy(metadata=meta))
    val suffix=Content(content.lines.drop(base.fold(0)(_.lines.size)),content.messages.drop(base.fold(0)(_.messages.size)))
    assertEquals(open.append,base.nonEmpty)
    send(f.uploads,owner,open.uploadId,part(0,suffix))
  }

  private def commit(f: Store,upload: Boolean,identity: SourceIdentity,prior: Int,content: Content,meta: Metadata): IngestReceipt =
    if(upload) f.uploads.commit(owner,stage(f,identity,prior,content,None,meta).uploadId)
    else f.archive.ingest(owner,snapshot(identity,prior,content,meta))

  private def pin(f: Store,id: UUID): Option[ManifestHead] = f.units.read((_,_,heads) => heads.manifestHead(id.toString))
  private def admit(f: Store): Unit = f.units.write((_,_,heads) => heads.setAdmissionEnabled(owner,true))
  private def scope(id: UUID): RetrievalScope = RetrievalScope(SourceAdmission.Reader(owner),Vector.empty,false,
    EpochSeconds.fromInstant(Instant.EPOCH),Some(SourceIds.of(Set(id.toString))))
  private def fields(heads: RetrievalReads,id: UUID): List[ValueCount] = heads.values(ValuesQuery(scope(id),ValueCorpus.Heads,
    SessionProjection.Keys.project.key,ValueOrder.ByValue,None,None,1,ValuesBudget.Unrestricted))
  private def words(heads: RetrievalReads,id: UUID,word: String): Long = {
    val restricted=scope(id)
    val query=RetrievalQuery(Principals.one(owner),word,RetrievalMode.Lexical,Vector.empty,false,0,10,restricted.now,among=restricted.among).withReader(owner)
    heads.search(query,None).total
  }

  private def projected(f: Store,receipt: IngestReceipt,identity: SourceIdentity,meta: Metadata,time: String): Unit = {
    val id=receipt.sessionId.toString
    f.read { (revision,pieces,heads) =>
      assertEquals(revision(receipt.sessionId),receipt.revision)
      assertEquals(pieces.manifestRecords(None,10),Nil)
      val held=heads.manifestRecords(None,10).find(_.source==id).get
      assertEquals(held.head.pin.version,receipt.revision.toString)
      assertEquals(held.mode,ManifestMode.WordsOnly)
      assertEquals(held.owners,Set(owner))
      assertEquals(held.admissionOwner,Some(owner))
      val suffix=Set("owner" -> owner,"producer" -> "pi","format" -> "pi","agent" -> "Main","project" -> meta.project.get,
        "branch" -> "main","time" -> InstantAttribute.value(Instant.parse(time)).value) ++ meta.tags.map(tag => "tag" -> TextFold.fold(tag))
      assertEquals(held.description.attributes.map(p => p.key.value -> p.value.value).toSet,suffix.map((k,v) => s"h.$k" -> v))
      assertEquals((held.description.audience,held.description.eligible,held.description.archived,held.description.expiresAt),
        (Set.empty[String],true,false,None))
      val values=List(meta.title,meta.producer,identity.format.toString,identity.producerSessionId,meta.project.get,meta.gitBranch.get)++meta.tags
      val chunks=values.zipWithIndex.map { (value,i) =>
        InputChunk.withSegments(i.toString,"",ChunkProvenance("metadata",None,None,None),Vector(value))
      }
      assertEquals(held.chunkCount,chunks.size)
      val expected=chunks.zipWithIndex.map((chunk,i) => ManifestPiece(i,chunk.id,StageProgress.pieceDigest(chunk,None),false)).toVector
      assertEquals(heads.manifestPieces(id,held.head.pin,0,chunks.size),expected)
      assertEquals(held.digest,chunks.foldLeft(StageProgress.Empty)((p,c) => StageProgress.append(p,c,None)).digest)
      assertEquals(words(heads,receipt.sessionId,meta.title),1L)
      assertEquals(words(heads,receipt.sessionId,"aardvark"),0L)
      assertEquals(words(heads,receipt.sessionId,"albatross"),0L)
    }
  }

  for (upload <- List(false,true)) {
    val route=if(upload) "upload" else "snapshot"
    test(s"$route installs only the head values of a new source") { fixture { (f,_) =>
      admit(f)
      val identity=source()
      val meta=if(upload) metadata.copy(tags=fullTags) else metadata
      val receipt=commit(f,upload,identity,0,first,meta)
      projected(f,receipt,identity,meta,"2026-01-01T00:00:01Z")
    }}

    test(s"$route replaces the head in the same snapshot as the legacy revision") { fixture { (f,arm) =>
      admit(f)
      val identity=source()
      val old=commit(f,upload,identity,0,first,metadata)
      val oldHead=pin(f,old.sessionId)
      val meta=metadata.copy(title="mulberry",project=Some("grove"),tags=fullTags)
      val expected=if(upload) stage(f,identity,1,first++append,Some(first),meta).uploadId else UUID.randomUUID()
      val written=new CountDownLatch(1); val release=new CountDownLatch(1)
      val committed=new CountDownLatch(1); val snapshot=new CountDownLatch(1)
      arm(() => { written.countDown(); await(release) })
      val (_,writer)=UploadHooks.started(s"$route-head-writer") {
        try {
          if(upload) f.uploads.commit(owner,expected)
          else f.archive.ingest(owner,this.snapshot(identity,1,first++delta,meta).copy(requestId=expected))
        } finally committed.countDown()
      }
      val (observer,reader)=try {
        await(written)
        UploadHooks.started(s"$route-head-reader") {
          f.read { (revision,_,heads) =>
            def both = (revision(old.sessionId),heads.manifestHead(old.sessionId.toString))
            val before=both
            snapshot.countDown(); await(committed)
            (before,both)
          }
        }
      } catch { case error: Throwable => release.countDown(); UploadHooks.outcome(writer); throw error }
      val tookOld=try {
        f.readerAtBoundary(observer,snapshot)
        snapshot.getCount==0L
      } finally release.countDown()
      val next=UploadHooks.outcome(writer)
      val (before,after)=UploadHooks.outcome(reader)
      assertEquals(before,if(tookOld) (1,oldHead) else (2,pin(f,old.sessionId)))
      assertEquals(after,before)
      assertEquals(next.sessionId,old.sessionId)
      projected(f,next,identity,meta,if(upload) "2026-01-01T00:00:01Z" else "2026-01-01T00:00:02Z")
    }}

    test(s"$route failure after installation rolls back the revision, jobs, receipt and head") { fixture { (f,arm) =>
      val identity=source()
      val request=snapshot(identity,0,first,metadata)
      val old=f.archive.ingest(owner,request)
      val oldHead=pin(f,old.sessionId)
      val oldJobs=f.archive.statuses(owner,0,100).jobs
      val next=snapshot(identity,1,first++delta,metadata.copy(title="mulberry"))
      val attempt=Option.when(upload)(stage(f,identity,1,first++delta,Some(first),next.metadata).uploadId)
      val oldAttempt=attempt.map(id => f.uploads.status(owner,id).copy(expiresInSeconds=0))
      val failure=new IllegalArgumentException("after head install")
      arm(() => throw failure)
      def submit(): IngestReceipt = attempt.fold(f.archive.ingest(owner,next))(id => f.uploads.commit(owner,id))
      assert(intercept[IllegalArgumentException](submit()) eq failure)
      assertEquals(f.archive.session(owner,old.sessionId).revision,1)
      assertEquals(pin(f,old.sessionId),oldHead)
      assertEquals(f.archive.statuses(owner,0,100).jobs,oldJobs)
      assertEquals(f.archive.ingest(owner,request),old)
      assertEquals(attempt.map(id => f.uploads.status(owner,id).copy(expiresInSeconds=0)),oldAttempt)
      val retried=submit()
      assertEquals((retried.sessionId,retried.revision),(old.sessionId,2))
      assertEquals(pin(f,old.sessionId).map(_.pin.version),Some("2"))
      assertEquals(submit(),retried)
    }}
  }

  test("receipt replay, conflicting and stale snapshots, and terminal uploads do not write an index head") { fixture { (f,_) =>
    val identity=source()
    val initial=snapshot(identity,0,first,metadata)
    val old=f.archive.ingest(owner,initial)
    val oldHead=pin(f,old.sessionId)
    assertEquals(f.archive.ingest(owner,initial),old)
    assertEquals(code(f.archive.ingest(owner,initial.copy(metadata=metadata.copy(title="changed")))),"conflict")
    assertEquals(code(f.archive.ingest(owner,initial.copy(requestId=UUID.randomUUID()))),"conflict")
    val aborted=stage(f,identity,1,first++delta,Some(first),metadata)
    f.uploads.abort(owner,aborted.uploadId)
    assertEquals(code(f.uploads.commit(owner,aborted.uploadId)),"conflict")
    val expired=stage(f,identity,1,first++delta,Some(first),metadata)
    f.expire(expired.uploadId)
    assertEquals(code(f.uploads.commit(owner,expired.uploadId)),"upload-expired")
    assertEquals(f.uploads.status(owner,expired.uploadId).phase,UploadPhase.Expired)
    val partial=f.uploads.open(owner,declaration(identity,1,first++delta,Some(first)))
    assertEquals(code(f.uploads.commit(owner,partial.uploadId)),"content-mismatch")
    assertEquals(f.uploads.status(owner,partial.uploadId).phase,UploadPhase.Failed)
    assertEquals(f.archive.session(owner,old.sessionId).revision,1)
    assertEquals(pin(f,old.sessionId),oldHead)
    val next=commit(f,true,identity,1,first++delta,metadata)
    assertEquals(pin(f,next.sessionId).map(_.pin.version),Some("2"))
  }}

  test("an opted-out owner has full fields but no word membership on either route") { fixture { (f,_) =>
    admit(f)
    f.units.write { (account,_,_) => account.accounts.indexing(IndexingService.Chronicle,indexing).setChoice(owner,IndexingChoice.Disable); () }
    for (upload <- List(false,true)) {
      val receipt=commit(f,upload,source(),0,first,metadata)
      assertEquals(pin(f,receipt.sessionId).map(_.pin.version),Some("1"))
      f.units.read { (_,_,heads) =>
        assertEquals(fields(heads,receipt.sessionId),List(ValueCount(AttributeValue(project),1L)))
        assertEquals(words(heads,receipt.sessionId,metadata.title),0L)
      }
    }
  }}

  test("a real legacy revision without an index head does not supply the index CAS") { fixture { (f,_) =>
    val identity=source()
    val old=commit(f,false,identity,0,first,metadata)
    // Detach only the index fixture; leave the real service's head and receipt in place as before a fill.
    f.units.write { (_,_,heads) => val id=old.sessionId.toString; heads.purgeManifest(id,heads.incarnation(id)); () }
    assertEquals(pin(f,old.sessionId),None)
    assertEquals(f.archive.session(owner,old.sessionId).revision,1)
    val next=commit(f,true,identity,1,first++delta,metadata)
    assertEquals(next.sessionId,old.sessionId)
    assertEquals(pin(f,next.sessionId).map(_.pin.version),Some("2"))
  }}

  private val fieldBytes=8192
  private val blankMetadata=Metadata("",None,None,None,None,None,"",None,None,None,Nil)
  private val metadataFields: List[(String,(Metadata,String) => Metadata)] = List(
    "title" -> ((m,v) => m.copy(title=v)),
    "producer" -> ((m,v) => m.copy(producer=v)),
    "project" -> ((m,v) => m.copy(project=Some(v))),
    "gitRemote" -> ((m,v) => m.copy(gitRemote=Some(v))),
    "gitBranch" -> ((m,v) => m.copy(gitBranch=Some(v))),
    "gitCommit" -> ((m,v) => m.copy(gitCommit=Some(v))),
    "model" -> ((m,v) => m.copy(model=Some(v))),
    "workdir" -> ((m,v) => m.copy(workdir=Some(v))))

  for (upload <- List(false,true)) {
    val route=if(upload) "upload" else "snapshot"
    test(s"$route refuses overlong metadata without leaving any writes") { fixture { (f,_) =>
      admit(f)
      val identity=source()
      val allowed=blankMetadata.copy(tags=fullTags.init :+ "x"*128)
      val draft=snapshot(identity,0,first,allowed)
      val open=declaration(identity,0,first,None).copy(requestId=draft.requestId)
      val before=f.revisionAndAttemptCounts
      def refused(meta: Metadata): DomainError = {
        val error=intercept[DomainError] {
          if(upload) f.uploads.open(owner,open.copy(metadata=meta))
          else f.archive.ingest(owner,draft.copy(metadata=meta))
        }
        assertEquals(error.code,"invalid")
        assertEquals(f.revisionAndAttemptCounts,before)
        assertEquals(f.archive.statuses(owner,0,100).jobs,Nil)
        assertEquals(f.units.read((_,_,heads) => heads.manifestRecords(None,10)),Nil)
        error
      }
      for ((field,set) <- metadataFields) {
        assertEquals(refused(set(blankMetadata,"x"*(fieldBytes+1))).detail,s"$field exceeds $fieldBytes UTF-8 bytes")
      }
      val multibyte="é"*(fieldBytes/2+1)
      val straddles="x"*(fieldBytes-3)+"🦄"
      for (value <- List(multibyte,straddles)) {
        assert(value.length<fieldBytes)
        assertEquals(refused(blankMetadata.copy(project=Some(value))).detail,s"project exceeds $fieldBytes UTF-8 bytes")
      }
      for (tags <- List(fullTags :+ "extra",List("x"*129)))
        assertEquals(refused(blankMetadata.copy(tags=tags)).detail,"invalid tags")
      // A receipt or reserved upload intent for the rejected payload would conflict with this corrected request.
      val receipt=if(upload) {
        val accepted=f.uploads.open(owner,open.copy(metadata=allowed))
        send(f.uploads,owner,accepted.uploadId,part(0,first))
        f.uploads.commit(owner,accepted.uploadId)
      } else f.archive.ingest(owner,draft)
      assertEquals(receipt.revision,1)
      assertEquals(f.archive.session(owner,receipt.sessionId).metadata,allowed)
    }}

    test(s"$route installs all eight maximum-size fields whole") { fixture { (f,_) =>
      admit(f)
      val identity=source()
      def value(field: String): String = field+" "*(fieldBytes-field.length-4)+"🦄"
      val meta=metadataFields.foldLeft(blankMetadata) { case (m,(field,set)) => set(m,value(field)) }
      // This exercises the stores directly; the aggregate HTTP open-body cap is separate from the per-field limit.
      val receipt=commit(f,upload,identity,0,first,meta)
      assertEquals(f.archive.session(owner,receipt.sessionId).metadata,meta)
      f.read { (revision,_,heads) =>
        assertEquals(revision(receipt.sessionId),1)
        val held=heads.manifestRecords(None,10).head
        assertEquals(held.head.pin.version,"1")
        val values=List(meta.title,meta.producer,identity.format.toString,identity.producerSessionId,
          meta.project.get,meta.workdir.get,meta.gitRemote.get,meta.gitBranch.get,meta.gitCommit.get,meta.model.get)
        val expected=values.zipWithIndex.map { (text,i) =>
          val chunk=InputChunk.withSegments(i.toString,"",ChunkProvenance("metadata",None,None,None),Vector(text))
          ManifestPiece(i,chunk.id,StageProgress.pieceDigest(chunk,None),false)
        }.toVector
        assertEquals(held.chunkCount,expected.size)
        assertEquals(heads.manifestPieces(held.source,held.head.pin,0,expected.size),expected)
        for ((key,raw) <- List(SessionProjection.Keys.project -> meta.project.get,SessionProjection.Keys.branch -> meta.gitBranch.get,
          SessionProjection.Keys.producer -> meta.producer,SessionProjection.Keys.model -> meta.model.get)) {
          val pair=ProjectionAttribute(key.key,AttributeValue(TextFold.fold(raw)))
          assert(held.description.attributes.contains(pair))
          val found=heads.values(ValuesQuery(scope(receipt.sessionId),ValueCorpus.Heads,key.key,ValueOrder.ByValue,None,None,1,ValuesBudget.Unrestricted))
          assertEquals(found,List(ValueCount(pair.value,1L)))
        }
      }
    }}
  }
}
