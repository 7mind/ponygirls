package chronicle

import chronicle.api.*
import chronicle.storage.files.*
import chronicle.storage.files.ObservedImmutableBytes.Operation
import java.nio.charset.StandardCharsets.UTF_8
import java.util.UUID
import java.util.concurrent.{CountDownLatch,TimeUnit}
import java.util.concurrent.atomic.AtomicInteger

final class PostgresFileIntegrationTest extends munit.FunSuite {
  import PostgresAdapter.*
  import UploadFixtures.*
  private val first=header(1)++pi("u1","s","user","question λ🐎",1)
  private val second=pi("a1","u1","assistant","answer 🐎",2)
  private val third=pi("u2","a1","user","continue é",3)
  private val allow: AccountReading => Unit = _ => ()
  private def uuid(): UUID = UUID.randomUUID()
  private def utf8(s: String): Vector[Byte] = s.getBytes(UTF_8).toVector
  private def puts(f: FileIntegration): Vector[Operation.Put] = f.bytes.operations.collect { case p: Operation.Put => p }
  private def raw(a: PostgresArchive,r: IngestReceipt): String = a.raw("a",r.sessionId,Some(r.revision)).files.map(_.content).mkString
  private def assertJoined(f: FileIntegration,r: IngestReceipt): Unit = assertEquals(f.committed(r),(r.revision,1,Some(r.revision.toString)))
  private def waitFor(check: => Boolean): Unit = {
    val deadline=System.nanoTime()+UploadHooks.patience.toNanos
    var seen=check
    while(!seen && System.nanoTime()<deadline) { Thread.`yield`(); seen=check }
    assert(seen)
  }
  private def latch(l: CountDownLatch): Unit = assert(l.await(UploadHooks.patience.toMillis,TimeUnit.MILLISECONDS))
  private def internal(work: => Any): Unit = assertEquals(intercept[DomainError](work).code,"internal")

  test("whole and staged appends share prefixes, keep old pins and put only deltas; the commit joins visibility without a put") {
    fileIntegration { f => f.peer { peer =>
      val identity=source(); val archive=f.archive(); val uploads=f.uploads(peer)
      val initial=archive.ingest("a",request(identity,0,first))
      val pin=archive.pin("a",allow,initial.sessionId,1,0)
      val upload=uploads.open("a",declaration(identity,1,first++second++third,Some(first))).uploadId
      assertJoined(f,initial)
      val (inline,segments,sha)=f.db.transaction(c => placementInline(c,initial.sessionId,1))
      assertEquals((inline,segments,sha.map(_.length)),(false,0L,Some(40)))
      val a=part(0,second); val b=part(1,third)
      send(uploads,"a",upload,a)
      val old=f.draft(upload).get
      val before=f.bytes.operations
      val lease=f.attempt(upload)._3
      assertEquals(send(uploads,"a",upload,a).receivedParts,1)
      assertEquals(f.attempt(upload)._3,lease)
      assertEquals(code(send(uploads,"a",upload,part(0,third))),"conflict")
      assertEquals(code(send(uploads,"a",upload,part(3,third))),"conflict")
      assertEquals(code(send(uploads,"a",upload,part(1,second))),"invalid")
      assertEquals(puts(f).size,before.count(_.isInstanceOf[Operation.Put]))
      send(uploads,"a",upload,b)
      val head=f.draft(upload).get
      assertNotEquals(head.token,old.token)
      intercept[ByteFailure.Busy](peer.transaction(c => f.selection.placement.publish(c,old.owner,old.token,head.end)))
      assertEquals(f.attempt(upload)._4,40)
      assertEquals(raw(archive,initial),first.raw)
      assertEquals(code(archive.raw("a",initial.sessionId,Some(2))),"not-found")
      val putCount=puts(f).size
      val committed=uploads.commit("a",upload)
      assertEquals(puts(f).size,putCount)
      assertJoined(f,committed)
      assertEquals(raw(archive,committed),(first++second++third).raw)
      val last=Content(List("{\"x\":\"続き\"}"),Nil)
      val extended=archive.ingest("a",request(identity,2,first++second++third++last))
      assertEquals(puts(f).map(_.length),Vector(first,second,third,last).map(x => utf8(x.raw).length.toLong))
      assertJoined(f,extended)
      assertEquals(raw(archive,extended),(first++second++third++last).raw)
      assertEquals(archive.window("a",allow,pin,0,pin.file.bytes).toVector,utf8(first.raw))
      val extendedPin=archive.pin("a",allow,extended.sessionId,3,0)
      val seam=utf8(first.raw).length.toLong
      assertEquals(archive.window("a",allow,extendedPin,seam-2,seam+5).toVector,utf8((first++second).raw).slice(seam.toInt-2,seam.toInt+5))
      val replacement=archive.ingest("a",request(identity,3,first))
      assertEquals(raw(archive,replacement),first.raw)
      assertEquals(archive.window("a",allow,extendedPin,0,extendedPin.file.bytes).toVector,utf8((first++second++third++last).raw))
    }}
  }

  test("legacy order, empty files, authority, caps and both mismatches are decided before byte reads") { fileIntegration { f =>
    val archive=f.archive()
    val legacy=List("{\"a\":\"🐎\"}","","{}\n").zipWithIndex.map { (text,i) => RawFile(s"f$i.jsonl",Wire.hash(text),text) }
    val put=request(source(),0,Content(Nil,Nil)).copy(files=legacy,digest=Wire.hash(legacy.map(_.content).mkString))
    val r=archive.ingest("a",put)
    val id=r.sessionId
    val native=new PostgresArchive(f.db,f.config)
    val wrong=f.archive(selected=new PostgresFileWrites.External(f.root.copy(nonce=uuid()),f.bytes))
    val before=f.bytes.operations
    assertEquals(puts(f).map(_.token).distinct.size,1)
    assertEquals(archive.manifest("a",allow,id,None).files.map(_.bytes),legacy.map(x => utf8(x.content).length.toLong))
    val pin=archive.pin("a",allow,id,1,0)
    assertEquals(archive.pin("a",allow,id,1,1).file.bytes,0L)
    assertEquals(code(archive.window("b",allow,pin,0,1)),"not-found")
    assertEquals(code(archive.window("a",_ => throw DomainError("expired","session revoked"),pin,0,1)),"expired")
    assertEquals(code(native.raw("b",id,None)),"not-found")
    assertEquals(code(f.archive(setting=f.config.copy(maxRawReadBytes=utf8(legacy.head.content).length)).raw("a",id,None)),"too-large")
    intercept[IllegalArgumentException](wrong.window("a",_ => fail("judged a foreign pin"),pin,0,1))
    internal(native.raw("a",id,None)); internal(native.manifest("a",allow,id,None)); internal(native.pin("a",allow,id,1,0))
    internal(wrong.raw("a",id,None)); internal(wrong.ingest("a",put)); internal(native.ingest("a",put))
    val nativeRevision=native.ingest("a",request(source(),0,first))
    internal(archive.raw("a",nativeRevision.sessionId,None))
    assertEquals(f.bytes.operations,before)
    assertEquals(archive.raw("a",id,None).files,legacy)
    assertEquals(f.db.transaction(c => placementInline(c,id,1)),(false,0L,None))
  }}

  test("a foreign head is an invariant failure before CAS; a same-placement stale head still conflicts") { fileIntegration { f =>
    val native=new PostgresArchive(f.db,f.config)
    val nativeUploads=new PostgresUploads(f.db,f.config,UploadPolicy.production)
    val archive=f.archive(); val uploads=f.uploads()
    val externalSource=source(); val nativeSource=source()
    val externalHead=archive.ingest("a",request(externalSource,0,first))
    val nativeHead=native.ingest("a",request(nativeSource,0,first))
    val bytes=f.bytes.operations
    internal(native.ingest("a",request(externalSource,0,second.copy(messages=Nil))))
    internal(nativeUploads.open("a",declaration(externalSource,0,first,None)))
    internal(archive.ingest("a",request(nativeSource,0,first)))
    internal(uploads.open("a",declaration(nativeSource,0,first,None)))
    val otherRoot=new PostgresFileWrites.External(f.root.copy(nonce=uuid()),f.bytes)
    internal(f.archive(selected=otherRoot).ingest("a",request(externalSource,0,first)))
    internal(f.uploads(selected=otherRoot).open("a",declaration(externalSource,0,first,None)))
    assertEquals(code(archive.ingest("a",request(externalSource,0,first))),"conflict")
    assertEquals(code(uploads.open("a",declaration(externalSource,0,first,None))),"conflict")
    assertEquals(code(native.ingest("a",request(nativeSource,0,first))),"conflict")
    assertEquals(code(nativeUploads.open("a",declaration(nativeSource,0,first,None))),"conflict")
    assertEquals(f.bytes.operations,bytes)
    assertJoined(f,externalHead); assertJoined(f,nativeHead)
  }}

  test("a part refused by an exclusive shard guard reports unavailable and leaves its attempt unchanged") { fileIntegration { f =>
    val identity=source(); val base=f.archive().ingest("a",request(identity,0,first))
    val uploads=f.uploads(); val id=uploads.open("a",declaration(identity,1,first++second,Some(first))).uploadId
    val shard=f.selection.token(base.sessionId,OwnerScope.Attempt,id).shard
    val held=new CountDownLatch(1); val release=new CountDownLatch(1)
    val (_,reclaim)=UploadHooks.started("hold exclusive shard") {
      f.bytes.tryReclaim(shard) { held.countDown(); release.await() }
    }
    val before=f.bytes.operations
    try {
      latch(held)
      val failed=intercept[StorageFailure](send(uploads,"a",id,part(0,second)))
      assertEquals(failed.failureClass,StorageFailureClass.Unavailable)
    } finally { release.countDown(); assertEquals(UploadHooks.outcome(reclaim),Some(())) }
    assertEquals(f.bytes.operations,before)
    assertEquals(uploads.status("a",id).receivedParts,0)
    assertEquals(f.draft(id),None)
  }}

  private def collectablePart(f: FileIntegration): (UUID,PostgresFilePlacement.Candidate) = {
    val identity=source()
    val base=f.archive().ingest("a",request(identity,0,first))
    val uploads=f.uploads()
    val declared=declaration(identity,1,first++second,Some(first))
    val ended=uploads.open("a",declared).uploadId
    send(uploads,"a",ended,part(0,second))
    uploads.abort("a",ended)
    val tail=f.draft(ended).get
    val placement=f.selection.placement
    val candidate=f.db.transaction { c =>
      placement.retire(c,tail.owner)
      placement.next(c,tail.id).get
    }
    (uploads.open("a",declared.copy(requestId=uuid())).uploadId,candidate)
  }
  private def reclaim(f: FileIntegration,db: Database,candidate: PostgresFilePlacement.Candidate): PostgresFilePlacement.ReclaimResult = {
    val units=new PostgresFilePlacement.EraseUnits {
      def gate: PostgresFilePlacement.Gate = f.gate
      def read[A](work: java.sql.Connection => A): A = db.transaction(work)
      def write[A](step: PostgresFilePlacement.EraseUnit)(work: java.sql.Connection => A): A = db.transaction(work)
    }
    f.selection.placement.reclaim(units,candidate.id,Some(candidate.generation))
  }

  test("reclaim reaches erase first: a peer part waits without touching bytes, then succeeds") { fileIntegration { f => f.peer { peer =>
    val (id,candidate)=collectablePart(f)
    val stopped=new CountDownLatch(1); val release=new CountDownLatch(1)
    f.bytes.before={ case Operation.Erase(candidate.id) => stopped.countDown(); release.await(); case _ => () }
    val (_,collector)=UploadHooks.started("pause a committed reclaim at erase")(reclaim(f,peer,candidate))
    try {
      latch(stopped)
      val before=f.bytes.operations
      val (_,writer)=UploadHooks.started("stage behind reclaim") {
        try Right(send(f.uploads(),"a",id,part(0,second)).receivedParts)
        catch { case refused: StorageFailure => Left((refused.failureClass,refused.origin.getClass.getSimpleName)) }
      }
      try {
        waitFor(writer.isDone || f.blockedSql("SELECT pg_advisory_"))
        assertEquals(f.bytes.operations,before)
      } finally release.countDown()
      assertEquals(UploadHooks.outcome(writer),Right(1))
    } finally { release.countDown(); assertEquals(UploadHooks.outcome(collector),PostgresFilePlacement.ReclaimResult.Erased) }
  }}}

  test("staging reaches put first: a peer reclaim yields before the writer is released") { fileIntegration { f => f.peer { peer =>
    import cats.effect.unsafe.implicits.global
    val (id,candidate)=collectablePart(f)
    val stopped=new CountDownLatch(1); val release=new CountDownLatch(1)
    f.bytes.afterPrepare=_ => { stopped.countDown(); release.await() }
    val (_,writer)=UploadHooks.started("pause staging after put")(send(f.uploads(),"a",id,part(0,second)))
    try {
      latch(stopped)
      val (_,collector)=UploadHooks.started("try reclaim beside staging")(reclaim(f,peer,candidate))
      assertEquals(UploadHooks.outcome(collector),PostgresFilePlacement.ReclaimResult.Busy)
      f.maintenance(peer).sweepUploads.unsafeRunSync()
      assert(!f.bytes.operations.contains(Operation.Erase(candidate.id)))
    } finally { release.countDown(); assertEquals(UploadHooks.outcome(writer).receivedParts,1) }
    assertEquals(reclaim(f,peer,candidate),PostgresFilePlacement.ReclaimResult.Erased)
  }}}

  test("reclaim leaves a candidate when a metadata-only commit owns its placement source row") { fileIntegration { f =>
    val (id,candidate)=collectablePart(f)
    send(f.uploads(),"a",id,part(0,second))
    val neighbor=source(); val initial=request(neighbor,0,first); val archive=f.archive()
    val proposed=uuid()
    val shard=f.selection.token(proposed,OwnerScope.Writer,UUID.randomUUID()).shard
    val sameShard=new UUID(proposed.getMostSignificantBits,proposed.getLeastSignificantBits ^ (shard.value ^ candidate.id.shard.value).toLong)
    f.seedSource("b",archive.sourceKey(initial),sameShard)
    assertEquals(archive.ingest("b",initial).sessionId,sameShard)
    f.controlled { (at,stop) =>
      val held=new CountDownLatch(1); val release=new CountDownLatch(1)
      stop.onCommit(_ => { held.countDown(); release.await() })
      val (_,publishing)=UploadHooks.started("pause a metadata-only publication")(f.uploads(at).commit("a",id))
      var running=Option.empty[java.util.concurrent.Future[PostgresFilePlacement.ReclaimResult]]
      try {
        latch(held)
        val (_,collector)=UploadHooks.started("try reclaim beside metadata publication")(reclaim(f,f.db,candidate))
        running=Some(collector)
        assertEquals(UploadHooks.outcome(collector),PostgresFilePlacement.ReclaimResult.Busy)
        val (_,staging)=UploadHooks.started("stage another source of the shard")(archive.ingest("b",request(neighbor,1,first++second)))
        assertEquals(UploadHooks.outcome(staging).revision,2)
        assertEquals(puts(f).last.token.shard,candidate.id.shard)
      } finally {
        release.countDown(); assertEquals(UploadHooks.outcome(publishing).revision,2)
        running.foreach(collector => { val _=UploadHooks.outcome(collector) })
      }
      assertEquals(reclaim(f,f.db,candidate),PostgresFilePlacement.ReclaimResult.Erased)
      assertEquals(reclaim(f,f.db,candidate),PostgresFilePlacement.ReclaimResult.Skipped)
      assertEquals(f.bytes.operations.count(_==Operation.Erase(candidate.id)),1)
    }
  }}

  private val unqueuedGate=Fixtures.databaseLimits.copy(maxConnections=2,maxQueued=0)

  test("reclaim first, one request permit and no queue: a writer reaches the shared gate and succeeds") {
    fileIntegrationWithGate(unqueuedGate) { f => f.peer { peer =>
      val (id,candidate)=collectablePart(f)
      val erasing=new CountDownLatch(1); val release=new CountDownLatch(1)
      f.bytes.before={ case Operation.Erase(candidate.id) => erasing.countDown(); release.await(); case _ => () }
      val (_,collector)=UploadHooks.started("hold reclaim at erase")(reclaim(f,peer,candidate))
      try {
        latch(erasing)
        val (_,writer)=UploadHooks.started("write with the gate's only request slot") {
          try Right(send(f.uploads(),"a",id,part(0,second)).receivedParts)
          catch { case refused: StorageFailure => Left((refused.failureClass,refused.origin)) }
        }
        try waitFor(writer.isDone || f.blockedSql("SELECT pg_advisory_lock_shared")) finally release.countDown()
        assertEquals(UploadHooks.outcome(writer),Right(1))
      } finally { release.countDown(); assertEquals(UploadHooks.outcome(collector),PostgresFilePlacement.ReclaimResult.Erased) }
    }}
  }

  test("writer first, one request permit and no queue: reclaim reaches its try and leaves the cursor") {
    fileIntegrationWithGate(unqueuedGate) { f => f.peer { peer =>
      val (id,candidate)=collectablePart(f)
      val staged=new CountDownLatch(1); val release=new CountDownLatch(1)
      f.bytes.afterPrepare=_ => { staged.countDown(); release.await() }
      val (_,writer)=UploadHooks.started("hold the gate's only request slot")(send(f.uploads(),"a",id,part(0,second)))
      try {
        latch(staged)
        val (_,collector)=UploadHooks.started("try reclaim from the other lane")(reclaim(f,peer,candidate))
        assertEquals(UploadHooks.outcome(collector),PostgresFilePlacement.ReclaimResult.Busy)
      } finally { release.countDown(); assertEquals(UploadHooks.outcome(writer).receivedParts,1) }
      assertEquals(reclaim(f,peer,candidate),PostgresFilePlacement.ReclaimResult.Erased)
    }}
  }

  test("constructing a gate without a separate reserved lane is refused") { fileIntegration { f =>
    val before=f.bytes.operations
    assertEquals(intercept[DomainError](f.constructGateWith(unqueuedGate.copy(maxConnections=1))).code,"config")
    assertEquals(f.bytes.operations,before)
  }}

  test("a publication that enters during erase leaves acknowledgement pending and a same-shard writer can proceed") { fileIntegration { f =>
    import cats.effect.unsafe.implicits.global
    val (id,candidate)=collectablePart(f)
    val whenErase=new CountDownLatch(1); val admitted=new CountDownLatch(1); val release=new CountDownLatch(1)
    val (_,publisher)=UploadHooks.started("take the publication permit after claim") {
      whenErase.await()
      f.db.publication { _ => admitted.countDown(); release.await() }
    }
    f.bytes.before={ case Operation.Erase(candidate.id) => whenErase.countDown(); latch(admitted); case _ => () }
    val maintenance=f.maintenance(f.db)
    try {
      val (_,collector)=UploadHooks.started("attempt acknowledgement with publication admission held")(maintenance.sweepUploads.unsafeRunSync())
      try {
        latch(admitted)
        val (_,writer)=UploadHooks.started("stage while the publication still owns its permit")(send(f.uploads(),"a",id,part(0,second)))
        assertEquals(UploadHooks.outcome(writer).receivedParts,1)
        assertEquals(intercept[ByteFailure.Missing](f.bytes.read(candidate.id,0,1)).id,candidate.id)
      } finally { release.countDown(); UploadHooks.outcome(collector) }
    } finally { whenErase.countDown(); release.countDown(); UploadHooks.outcome(publisher) }
    f.bytes.before=_ => ()
    assertEquals(reclaim(f,f.db,candidate),PostgresFilePlacement.ReclaimResult.Erased)
    assertEquals(reclaim(f,f.db,candidate),PostgresFilePlacement.ReclaimResult.Skipped)
  }}

  test("external retirement and a peer start agree on archive relation order") { fileIntegration { f =>
    import cats.effect.unsafe.implicits.global
    val receipt=f.archive().ingest("a",legacy(2))
    assert(f.purge(f.db,receipt.sessionId))
    val objects=f.fileState(receipt.sessionId).map(_._1)
    f.controlled { (at,stop) => f.peer { peer =>
      val readAttempt=new CountDownLatch(1); val release=new CountDownLatch(1); val pid=new AtomicInteger()
      stop.afterSql("SELECT 1 FROM ch_uploads WHERE owner=") { c => pid.set(placementPid(c)); readAttempt.countDown(); release.await() }
      val (_,cleanup)=UploadHooks.started("pause retirement after taking its attempt relation lock")(f.maintenance(at).deletePurged.unsafeRunSync())
      try {
        latch(readAttempt)
        val (_,startup)=UploadHooks.started("start peer beside external retirement")(peer.initialize())
        try waitFor(f.blockedBy(pid.get())) finally release.countDown()
        try UploadHooks.outcome(cleanup) finally UploadHooks.outcome(startup)
      } finally { release.countDown() }
    }}
    objects.foreach(id => assertEquals(intercept[ByteFailure.Missing](f.bytes.read(id,0,1)).id,id))
  }}

  test("a failed physical put reports a store fault and rolls back the part's companions") { fileIntegration { f =>
    val uploads=f.uploads(); val id=uploads.open("a",declaration(source(),0,first,None)).uploadId
    val original=f.attempt(id)
    f.bytes.afterPrepare=_ => throw ByteFailure.Io("fixture put",new java.io.IOException())
    val failed=intercept[StorageFailure](send(uploads,"a",id,part(0,first)))
    assertEquals(failed.failureClass,StorageFailureClass.Fault)
    assertEquals(f.attempt(id),original)
    assertEquals(f.draft(id),None)
    assertEquals(f.named,Set.empty[ObjectId])
    // The failed put left no companion message id or ordinal to conflict with the next submission.
    f.bytes.afterPrepare=_ => ()
    assertEquals(send(uploads,"a",id,part(0,first)).receivedParts,1)
    assertJoined(f,uploads.commit("a",id))
  }}

  test("missing later extent fails the entire window; a replaced legacy manifest cannot satisfy a pin") { fileIntegration { f =>
    val archive=f.archive()
    val identity=source(); val a=archive.ingest("a",request(identity,0,first))
    var later=Option.empty[ObjectId]
    f.bytes.afterPrepare=p => later=Some(p.id)
    val b=archive.ingest("a",request(identity,1,first++second))
    val pin=archive.pin("a",allow,b.sessionId,2,0)
    val at=utf8(first.raw).length.toLong
    f.bytes.before={ case Operation.Read(id,_,_) if later.contains(id) => throw ByteFailure.Missing(id); case _ => () }
    val stopped=intercept[ByteFailure.Missing](archive.window("a",allow,pin,at-1,at+1))
    assertEquals(later,Some(stopped.id))
    assertEquals(raw(archive,a),first.raw)
    f.bytes.before=_ => ()
    val legacy=List(RawFile("l",Wire.hash("{}"),"{}"))
    val req=request(source(),0,Content(Nil,Nil)).copy(digest=Wire.hash("{}"),files=legacy)
    val old=archive.ingest("a",req)
    val replaced=archive.ingest("a",req.copy(expectedRevision=1,requestId=uuid()))
    val legacyPin=archive.pin("a",allow,old.sessionId,1,0)
    f.db.transaction { c =>
      val key=placementRevisionBinding(c,old.sessionId,1).get
      val other=placementRevisionBinding(c,replaced.sessionId,2).get
      placementMoveManifest(c,key,LogicalView(old.sessionId,other,0,2L))
    }
    val reads=f.bytes.operations
    internal(archive.window("a",allow,legacyPin,0,2))
    assertEquals(f.bytes.operations,reads)
  }}

  test("a detached aborted tail stays claimed and uncleaned while its companion positions are reused; native sweep refuses") {
    fileIntegration { f => f.peer { peer =>
      val identity=source(); val archive=f.archive(); val uploads=f.uploads(peer)
      val head=archive.ingest("a",request(identity,0,first))
      val old=uploads.open("a",declaration(identity,1,first++second,Some(first))).uploadId
      send(uploads,"a",old,part(0,second))
      val tail=f.draft(old).get
      val named=f.named
      uploads.abort("a",old)
      val replacement=second.copy(lines=List("{\"id\":\"a1\",\"text\":\"alternate\"}"),messages=second.messages.map(_.copy(text="alternate")))
      val appended=archive.ingest("a",request(identity,1,first++replacement))
      assertEquals(raw(archive,head),first.raw)
      assertEquals(raw(archive,appended),(first++replacement).raw)
      assertEquals(f.draft(old),Some(tail))
      assertEquals(f.attempt(old)._5,None)
      assert(!f.attempt(old)._1)
      val oldBytes=f.tailFiles(tail.id)
      val pin=archive.pin("a",allow,head.sessionId,head.revision,0)
      assert(named.subsetOf(f.named) && f.named.size==named.size+1)
      val before=f.bytes.operations
      internal(f.nativeSweep(old))
      assert(!f.attempt(old)._1)
      assertEquals(f.draft(old),Some(tail))
      assertEquals(f.bytes.operations,before)
      import cats.effect.unsafe.implicits.global
      val maintenance=f.maintenance(peer)
      maintenance.sweepUploads.unsafeRunSync()
      assert(f.attempt(old)._1)
      assertEquals(f.draft(old),None)
      oldBytes.foreach(id => assertEquals(intercept[ByteFailure.Missing](f.bytes.read(id,0,1)).id,id))
      assertEquals(raw(archive,appended),(first++replacement).raw)
      assertEquals(archive.window("a",allow,pin,0,pin.file.bytes).toVector,utf8(first.raw))
      val swept=f.bytes.operations
      maintenance.sweepUploads.unsafeRunSync()
      assertEquals(f.bytes.operations,swept)
    }}
  }

  private def legacy(count: Int): IngestRequest = {
    val files=List.tabulate(count)(i => {
      val data=s"""{"value":"$i 🐎"}"""
      RawFile(s"$i.jsonl",Wire.hash(data),data)
    })
    request(source(),0,Content(Nil,Nil)).copy(files=files,digest=Wire.hash(files.map(_.content).mkString))
  }
  test("a duplicate generated ID in a real multifile ingest cannot publish the revision") { fileIntegration { f =>
    val input=legacy(2)
    var used=Option.empty[ObjectId]
    f.bytes.chooseId=shard => {
      val fixed=ObjectId(shard.value.toLong << 56,19L)
      used=Some(fixed)
      Some(fixed)
    }
    val selecting=f.selection.archive(f.db,f.config,RevisionLayoutPolicy.Legacy,RawStream.Policy.production,logstage.IzLogger(),f.gate)
    val failed=intercept[StorageFailure](selecting.ingest("a",input))
    assertEquals(failed.failureClass,StorageFailureClass.Fault)
    assertEquals(failed.getCause.asInstanceOf[ByteFailure.Collision].id,used.get)
    assertEquals(f.reserved,Set(used.get))
    assertEquals(f.names(used.get),(true,false))
    f.bytes.chooseId=_ => None
    val receipt=selecting.ingest("a",input)
    assertJoined(f,receipt)
    assertEquals(selecting.raw("a",receipt.sessionId,Some(receipt.revision)).files,input.files)
    assertEquals(f.reserved,Set(used.get))
    assert(!f.named(used.get))
  }}

  test("a legacy window's metadata work does not grow with siblings; only its own frontier must still match") { fileIntegration { f =>
    f.controlled { (at,stop) =>
      val archive=f.archive(at)
      val revisions=List(2,f.config.maxFiles).map { count =>
        val input=legacy(count); (input,archive.ingest("a",input))
      }
      val read=revisions.map { (input,receipt) =>
        val pin=archive.pin("a",allow,receipt.sessionId,receipt.revision,0)
        val (window,rows)=stop.countFileRows(archive.window("a",allow,pin,1,7))
        assertEquals(window.toVector,utf8(input.files.head.content).slice(1,7))
        assert(rows>0)
        (pin,rows)
      }
      assertEquals(read.head._2,read.last._2)
      val pin=read.last._1
      val revision=f.db.transaction(c => placementRevisionBinding(c,pin.id,pin.revision).get)
      f.db.transaction(c => placementMoveManifest(c,revision,LogicalView(pin.id,revision,1,1L)))
      assertEquals(archive.window("a",allow,pin,1,7).toVector,utf8(revisions.last._1.files.head.content).slice(1,7))
      internal(archive.manifest("a",allow,pin.id,Some(pin.revision)))
      f.db.transaction(c => placementMoveManifest(c,revision,LogicalView(pin.id,revision,0,1L)))
      val before=f.bytes.operations
      internal(archive.window("a",allow,pin,0,1))
      assertEquals(f.bytes.operations,before)
    }
  }}

  test("deletePurged erases a legacy-only inventory, but not a neighbor; the same-root receipt survives") { fileIntegration { f =>
    import cats.effect.unsafe.implicits.global
    val archive=f.archive(); val input=legacy(2); val kept=legacy(2)
    val target=archive.ingest("a",input); val neighbor=archive.ingest("a",kept)
    val untouched=f.fileState(target.sessionId)
    val objects=untouched.map(_._1)
    val before=f.fileState(neighbor.sessionId)
    assertEquals(objects.size,input.files.size)
    f.controlled { (at,stop) =>
      stop.rollback()
      assertEquals(intercept[StorageFailure](f.purge(at,target.sessionId)).state,Some("23514"))
    }
    f.maintenance(f.db).deletePurged.unsafeRunSync()
    assertEquals(f.fileState(target.sessionId),untouched)
    assertEquals(archive.raw("a",target.sessionId,None).files,input.files)
    assert(f.purge(f.db,target.sessionId))
    assertEquals(code(archive.raw("a",target.sessionId,None)),"not-found")
    f.maintenance(f.db).deletePurged.unsafeRunSync()
    objects.foreach(id => assertEquals(intercept[ByteFailure.Missing](f.bytes.read(id,0,1)).id,id))
    assertEquals(f.fileState(neighbor.sessionId),before)
    assertEquals(archive.raw("a",neighbor.sessionId,None).files,kept.files)
    val io=f.bytes.operations
    assertEquals(archive.ingest("a",input),target)
    internal(new PostgresArchive(f.db,f.config).ingest("a",input))
    internal(f.archive(selected=new PostgresFileWrites.External(f.root.copy(nonce=uuid()),f.bytes)).ingest("a",input))
    assertEquals(f.bytes.operations,io)
  }}

  test("a committed upload replays after its purged bytes are gone, only through the bound placement") { fileIntegration { f =>
    import cats.effect.unsafe.implicits.global
    val uploads=f.uploads(); val open=declaration(source(),0,first,None)
    val id=uploads.open("a",open).uploadId
    send(uploads,"a",id,part(0,first))
    val receipt=uploads.commit("a",id)
    val state=uploads.status("a",id)
    val objects=f.fileState(receipt.sessionId).map(_._1)
    assert(objects.nonEmpty)
    assert(f.purge(f.db,receipt.sessionId))
    f.maintenance(f.db).deletePurged.unsafeRunSync()
    objects.foreach(objectId => assertEquals(intercept[ByteFailure.Missing](f.bytes.read(objectId,0,1)).id,objectId))
    val before=f.bytes.operations
    val foreign=f.uploads(selected=new PostgresFileWrites.External(f.root.copy(nonce=uuid()),f.bytes))
    val native=new PostgresUploads(f.db,f.config,UploadPolicy.production)
    List(native,foreign).foreach { other =>
      internal(other.open("a",open)); internal(other.commit("a",id)); internal(other.status("a",id))
    }
    assertEquals((uploads.open("a",open),uploads.status("a",id),uploads.commit("a",id)),(state,state,receipt))
    assertEquals(f.bytes.operations,before)
  }}

  test("native and wrong-root purge are refused before changing an attempt or touching bytes") { fileIntegration { f =>
    val identity=source(); val archive=f.archive(); val uploads=f.uploads()
    val receipt=archive.ingest("a",request(identity,0,first))
    val upload=uploads.open("a",declaration(identity,1,first++second,Some(first))).uploadId
    send(uploads,"a",upload,part(0,second))
    val state=uploads.status("a",upload)
    val named=f.fileState(receipt.sessionId)
    val alien=new PostgresFileWrites.External(f.root.copy(nonce=uuid()),f.bytes)
    List(None,Some(alien)).foreach { selected =>
      val before=f.bytes.operations
      internal(f.ownedPurge(f.db,receipt.sessionId,selected))
      assertEquals(f.fileState(receipt.sessionId),named)
      assertEquals(f.bytes.operations,before)
      assertEquals(uploads.status("a",upload).phase,state.phase)
      assertEquals(raw(archive,receipt),first.raw)
    }
  }}

  test("a purge that misses a concurrent open leaves its later commit's content check intact across upkeep") { fileIntegration { f =>
    import cats.effect.unsafe.implicits.global
    val identity=source(); val archive=f.archive(); val uploads=f.uploads()
    val receipt=archive.ingest("a",request(identity,0,first))
    val upload=f.controlled { (at,stop) =>
      val between=new CountDownLatch(1); val release=new CountDownLatch(1)
      stop.onPurgeSwitch(() => { between.countDown(); release.await() })
      val (_,purging)=UploadHooks.started("pause purge after it looks for an attempt")(f.purge(at,receipt.sessionId))
      try {
        latch(between)
        val id=uploads.open("a",declaration(identity,1,first++second++third,Some(first))).uploadId
        assertEquals(send(uploads,"a",id,part(0,second)).receivedParts,1)
        id
      } finally { release.countDown(); assert(UploadHooks.outcome(purging)) }
    }
    assertEquals(uploads.status("a",upload).phase,UploadPhase.Open)
    val before=f.bytes.operations
    val objects=f.fileState(receipt.sessionId)
    val maintenance=f.maintenance(f.db)
    maintenance.deletePurged.unsafeRunSync()
    assertEquals(f.bytes.operations,before)
    assertEquals(f.fileState(receipt.sessionId),objects)
    assertEquals(code(uploads.commit("a",upload)),"content-mismatch")
    maintenance.deletePurged.unsafeRunSync()
    objects.foreach { case (id,_,_) => assertEquals(intercept[ByteFailure.Missing](f.bytes.read(id,0,1)).id,id) }
    assert(f.fileState(receipt.sessionId).forall(_._3))
  }}

  test("ended upload cleanup is not acknowledged on an erase or SQL acknowledgement failure; another adapter resumes") { fileIntegration { f =>
    import cats.effect.unsafe.implicits.global
    import java.io.IOException
    val identity=source(); val archive=f.archive(); val uploads=f.uploads()
    val receipt=archive.ingest("a",request(identity,0,first))
    val upload=uploads.open("a",declaration(identity,1,first++second,Some(first))).uploadId
    send(uploads,"a",upload,part(0,second))
    val tail=f.draft(upload).get
    val objectId=f.tailFiles(tail.id).head
    uploads.abort("a",upload)
    f.bytes.before={ case Operation.Erase(`objectId`) => throw ByteFailure.Io("fixture erase",new IOException); case _ => () }
    assertEquals(intercept[StorageFailure](f.maintenance(f.db).sweepUploads.unsafeRunSync()).failureClass,StorageFailureClass.Fault)
    val pending=f.fileState(receipt.sessionId).find(_._1==objectId).get
    assert(pending._2.nonEmpty && !pending._3 && !f.attempt(upload)._1)
    assertEquals(f.bytes.read(objectId,0,1).toVector,utf8(second.raw).take(1))
    f.controlled { (at,stop) =>
      f.bytes.before={ case Operation.Erase(`objectId`) => stop.rollback(); case _ => () }
      assertEquals(intercept[StorageFailure](f.maintenance(at).sweepUploads.unsafeRunSync()).state,Some("23514"))
    }
    assertEquals(f.fileState(receipt.sessionId).find(_._1==objectId),Some(pending))
    assert(!f.attempt(upload)._1)
    assertEquals(intercept[ByteFailure.Missing](f.bytes.read(objectId,0,1)).id,objectId)
    f.peer { peer =>
      val held=new CountDownLatch(1); val release=new CountDownLatch(1)
      val whenErase=new CountDownLatch(1)
      val (_,locker)=UploadHooks.started("hold inventory during acknowledgement") {
        whenErase.await()
        f.holdInventory(peer,receipt.sessionId) { held.countDown(); release.await() }
      }
      f.bytes.before={ case Operation.Erase(`objectId`) => whenErase.countDown(); latch(held); case _ => () }
      try {
        f.maintenance(f.db).sweepUploads.unsafeRunSync()
        assertEquals(f.fileState(receipt.sessionId).find(_._1==objectId),Some(pending))
        assert(!f.attempt(upload)._1)
      } finally { whenErase.countDown(); release.countDown(); UploadHooks.outcome(locker) }
    }
    f.bytes.before=_ => ()
    f.peer { peer =>
      f.maintenance(peer,new PostgresFileWrites.External(f.root,f.bytes)).sweepUploads.unsafeRunSync()
    }
    assertEquals(f.fileState(receipt.sessionId).find(_._1==objectId),Some(pending.copy(_3=true)))
    assert(f.attempt(upload)._1)
    assertEquals(raw(archive,receipt),first.raw)
  }}

  test("definite rollbacks after part staging and joined whole publication leave only unnamed bytes") { fileIntegration { f =>
    f.controlled { (at,stop) =>
      val archive=f.archive(at); val uploads=f.uploads(at)
      val identity=source(); val snapshot=request(identity,0,first)
      var prepared = Option.empty[storage.files.Prepared]
      f.bytes.afterPrepare=p => { prepared=Some(p); stop.rollback() }
      val failure=intercept[StorageFailure](archive.ingest("a",snapshot))
      assertEquals(failure.state,Some("23514"))
      val orphan=prepared.get
      assertEquals(f.bytes.read(orphan.id,0L,orphan.length.toInt).toVector,utf8(first.raw))
      assertEquals(f.names(orphan.id),(true,false))
      assertEquals(f.reserved,Set(orphan.id))
      assertEquals(f.named,Set.empty[ObjectId]); assert(f.hidden(identity))
      assert(f.notPublished(puts(f).last.token.owner.source))
      val upload=uploads.open("a",declaration(identity,0,first,None)).uploadId
      val rejected=intercept[StorageFailure](send(uploads,"a",upload,part(0,first)))
      assertEquals(rejected.state,Some("23514"))
      assertEquals(uploads.status("a",upload).receivedParts,0)
      val partOrphan=prepared.get.id
      assertNotEquals(partOrphan,orphan.id)
      assertEquals(f.names(partOrphan),(true,false))
      assertEquals(f.reserved,Set(orphan.id,partOrphan))
      assertEquals(f.draft(upload),None); assertEquals(f.named,Set.empty[ObjectId]); assert(f.hidden(identity))
      assertEquals(puts(f).size,2)
      f.bytes.afterPrepare=_ => ()
      send(uploads,"a",upload,part(0,first))
      assertEquals(f.reserved,Set(orphan.id,partOrphan))
      val named=f.named
      stop.loseReply(commits=false)
      intercept[StorageFailure](uploads.commit("a",upload))
      assert(f.hidden(identity)); assertEquals(f.named,named)
      assert(f.notPublished(puts(f).last.token.owner.source))
      assertEquals(uploads.status("a",upload).phase,UploadPhase.Open)
      assertJoined(f,uploads.commit("a",upload))
      assertEquals(puts(f).size,3)
    }
  }}

  test("disconnects at successful naming commits resolve whole, ordinal and commit through authoritative state") { fileIntegration { f =>
    f.controlled { (at,stop) =>
      val archive=f.archive(at); val uploads=f.uploads(at)
      val snapshot=request(source(),0,first)
      f.bytes.afterPrepare=_ => stop.loseReply(commits=true)
      val r=archive.ingest("a",snapshot)
      assertJoined(f,r)
      assertEquals(archive.ingest("a",snapshot),r)
      val open=declaration(source(),0,first,None); val id=uploads.open("a",open).uploadId
      val accepted=send(uploads,"a",id,part(0,first)); assertEquals(accepted.receivedParts,1)
      assertEquals(send(uploads,"a",id,part(0,first)).receivedParts,1)
      stop.loseReply(commits=true)
      val committed=uploads.commit("a",id)
      assertEquals(uploads.commit("a",id),committed)
      assertEquals(uploads.open("a",open).receipt,Some(committed))
      assertJoined(f,committed)
      assertEquals(raw(archive,committed),first.raw)
      assertEquals(puts(f).size,2)
      val nativeUploads=new PostgresUploads(f.db,f.config,UploadPolicy.production)
      val alien=f.uploads(selected=new PostgresFileWrites.External(f.root.copy(nonce=uuid()),f.bytes))
      val before=f.bytes.operations
      internal(nativeUploads.status("a",id)); internal(nativeUploads.open("a",open)); internal(nativeUploads.commit("a",id))
      internal(alien.status("a",id)); internal(alien.commit("a",id)); internal(alien.open("a",open))
      val nativeOpen=declaration(source(),0,first,None)
      val nativeAttempt=nativeUploads.open("a",nativeOpen).uploadId
      internal(uploads.status("a",nativeAttempt)); internal(uploads.open("a",nativeOpen))
      assert(f.purge(f.db,r.sessionId)); assert(f.purge(f.db,committed.sessionId))
      assertEquals(archive.ingest("a",snapshot),r)
      assertEquals(uploads.commit("a",id),committed)
      internal(new PostgresArchive(f.db,f.config).ingest("a",snapshot))
      internal(nativeUploads.open("a",open)); assertEquals(f.bytes.operations,before)
    }
  }}

  test("a fresh clock renewal can refuse after preparation; the prior generation and ordinal remain intact") { fileIntegration { f =>
    f.controlled { (at,stop) =>
      val uploads=f.uploads(at)
      val id=uploads.open("a",declaration(source(),0,first++second,None)).uploadId
      send(uploads,"a",id,part(0,first)); val before=f.named; val tail=f.draft(id)
      var installed=Option.empty[ObjectId]
      f.bytes.afterPrepare=p => installed=Some(p.id)
      stop.expireAtRenewal(id)
      assertEquals(code(send(uploads,"a",id,part(1,second))),"upload-expired")
      assertEquals(f.reserved,Set(installed.get))
      assertEquals(f.names(installed.get),(true,false))
      assertEquals(puts(f).size,2); assertEquals(f.named,before); assertEquals(f.draft(id),tail)
      assertEquals(uploads.status("a",id).receivedParts,1)
    }
  }}

  test("first whole writer re-scopes only after its peer commits the real source identity") { fileIntegration { f =>
    f.controlled { (at,stop) => f.peer { peer =>
      val identity=source()
      var actual=Option.empty[IngestReceipt]
      stop.onCommit(_ => actual=Some(f.archive(peer).ingest("a",request(identity,0,first))))
      val result=f.archive(at).ingest("a",request(identity,1,first++second))
      assertEquals(result.sessionId,actual.get.sessionId)
      assertJoined(f,result)
      assertEquals(raw(f.archive(),result),(first++second).raw)
      assertEquals(puts(f).map(p => (p.token.owner.source,p.length)),Vector((result.sessionId,utf8(first.raw).length.toLong),
        (result.sessionId,utf8(second.raw).length.toLong)))
    }}
  }}

  test("first whole writer does not re-enter after losing the rollback of its prospective source") { fileIntegration { f =>
    f.controlled { (at,stop) => f.peer { peer =>
      val identity=source()
      var actual=Option.empty[IngestReceipt]
      stop.onCommit { _ =>
        actual=Some(f.archive(peer).ingest("a",request(identity,0,first)))
        stop.loseRollback()
      }
      val failed=intercept[StorageFailure](f.archive(at).ingest("a",request(identity,1,first++second)))
      assertEquals((failed.failureClass,failed.state),(StorageFailureClass.Unavailable,Some("08006")))
      assertJoined(f,actual.get)
      assertEquals(puts(f).map(_.length),Vector(utf8(first.raw).length.toLong))
      assertEquals(f.archive().raw("a",actual.get.sessionId,None).revision,1)
    }}
  }}

  test("purge and a part serialize on the attempt before the source in either order") { fileIntegration { f =>
    def start(): (UUID,UUID) = {
      val identity=source(); val base=f.archive().ingest("a",request(identity,0,first))
      (base.sessionId,f.uploads().open("a",declaration(identity,1,first++second,Some(first))).uploadId)
    }
    val (firstId,firstAttempt)=start()
    f.peer { peer =>
      val staged=new CountDownLatch(1); val release=new CountDownLatch(1)
      // The controlling thread bounds the wait and always releases the stop. A second deadline on the
      // stopped thread would race that observation and could roll back the part before the probe releases it.
      f.bytes.afterPrepare=_ => { staged.countDown(); release.await() }
      val (_,partWrite)=UploadHooks.started("stage external part")(send(f.uploads(),"a",firstAttempt,part(0,second)))
      try {
        latch(staged)
        val (_,purge)=UploadHooks.started("purge behind external part")(f.purge(peer,firstId))
        try waitFor(f.blockedSql("UPDATE ch_uploads SET phase='Aborted'")) finally release.countDown()
        assertEquals(UploadHooks.outcome(partWrite).receivedParts,1)
        assert(UploadHooks.outcome(purge))
      } finally { release.countDown(); f.bytes.afterPrepare=_ => () }
      assertEquals(code(f.archive().raw("a",firstId,None)),"not-found")
    }
    val (nextId,nextAttempt)=start()
    f.controlled { (purging,stop) =>
      val stopped=new CountDownLatch(1); val release=new CountDownLatch(1); val holder=new AtomicInteger()
      stop.onCommit { c => holder.set(placementPid(c)); stopped.countDown(); release.await() }
      val (_,purge)=UploadHooks.started("hold purge before commit")(f.purge(purging,nextId))
      val before=f.bytes.operations
      try {
        latch(stopped)
        val (_,writer)=UploadHooks.started("stage after purge")(code(send(f.uploads(),"a",nextAttempt,part(0,second))))
        try waitFor(f.blockedBy(holder.get())) finally release.countDown()
        assert(UploadHooks.outcome(purge)); assertEquals(UploadHooks.outcome(writer),"gone")
      } finally release.countDown()
      assertEquals(f.bytes.operations,before)
    }
  }}
}
