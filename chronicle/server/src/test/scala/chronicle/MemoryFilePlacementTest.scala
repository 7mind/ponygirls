package chronicle

import cats.effect.{IO,Resource}
import cats.effect.unsafe.implicits.global
import chronicle.api.*
import chronicle.storage.files.*
import chronicle.storage.files.ObservedImmutableBytes.Operation
import chronicle.storage.memory.{MemoryArchive,MemoryFilePlacement,MemoryVectorForm}
import java.nio.charset.StandardCharsets.UTF_8
import java.util.UUID
import java.util.concurrent.FutureTask

private[chronicle] object MemoryBytesLegs {
  def selected(bytes: ImmutableBytes): MemoryFilePlacement.OnBytes =
    MemoryFilePlacement.OnBytes(bytes,RootBinding(FileLayout.Version,UUID.randomUUID(),UUID.randomUUID(),0L,0L))
  def memory(): Resource[IO,MemoryFilePlacement.OnBytes] = Resource.eval(IO(selected(ObservedImmutableBytes.memory())))
}
private[chronicle] final class MemoryBytesAdapter(resource: () => Resource[IO,MemoryFilePlacement.OnBytes],stated: Option[SpaceForm]) extends StoreAdapter {
  override def form(config: Config): SpaceForm = stated.getOrElse(MemoryAdapter.form(config))
  def store(config: Config)(run: ContractStore => Unit): Unit =
    resource().use(placement => IO(run(MemoryStore.withPlacement(config,form(config),placement)._1))).unsafeRunSync()
  def unstarted(config: Config)(run: (ArchiveLifecycle,AccessEpochs) => Unit): Unit = resource().use(placement => IO {
    val archive=new MemoryArchive(config,IndexProfileCatalog.current(config),new StoreClock(MemoryStore.start),MemoryVectorForm.Piece,placement)
    run(archive,archive)
  }).unsafeRunSync()
  def activity(seed: ActivityTestData.Seed)(run: ActivityIndex => Unit): Unit = MemoryAdapter.activity(seed)(run)
  def hints(seed: HintTestData.Seed)(run: HintFixture => Unit): Unit = MemoryAdapter.hints(seed)(run)
}
final class RawStoreMemoryBytesTest extends RawStoreContract(new MemoryBytesAdapter(MemoryBytesLegs.memory,None))
final class UploadStoreMemoryBytesTest extends UploadStoreContract(new MemoryBytesAdapter(MemoryBytesLegs.memory,None))
final class StorageMaintenanceMemoryBytesTest extends StorageMaintenanceContract(new MemoryBytesAdapter(MemoryBytesLegs.memory,None))
final class StorageMaintenanceMemoryBytesPieceTest extends StorageMaintenanceContract(new MemoryBytesAdapter(MemoryBytesLegs.memory,Some(SpaceForm.Piece)))

final class MemoryFilePlacementTest extends munit.FunSuite {
  import UploadFixtures.*
  private val base=header(3)++pi("u1","s","user","λ🐎",1)
  private val tail=pi("a1","u1","assistant","answer",2)
  private def fixture(config: Config)(run: (MemoryStore,DummyArchive,ObservedImmutableBytes) => Unit): Unit = {
    val bytes=ObservedImmutableBytes.memory()
    val (store,archive)=MemoryStore.withPlacement(config,SpaceForm.registered(config),MemoryBytesLegs.selected(bytes))
    run(store,archive,bytes)
  }
  private def fixture(run: (MemoryStore,DummyArchive,ObservedImmutableBytes) => Unit): Unit = fixture(Fixtures.config())(run)
  private def puts(bytes: ObservedImmutableBytes): Vector[Long] = bytes.operations.collect { case Operation.Put(_,length) => length }
  private def raw(text: String): List[Byte] = text.getBytes(UTF_8).toList
  private def physical(bytes: ObservedImmutableBytes,id: ObjectId): Array[Byte] = bytes.read(id,0,1)
  private def noObject(bytes: ObservedImmutableBytes,id: ObjectId): Unit = { intercept[ByteFailure.Missing](physical(bytes,id)); () }

  test("external ingest prepares the exact delta and a request replay prepares nothing") { fixture { (s,a,bytes) =>
    val identity=source()
    val first=s.archive.ingest("a",request(identity,0,base))
    val appended=request(identity,1,base++tail)
    val second=s.archive.ingest("a",appended)
    assertEquals(s.under(s.config).archive.ingest("a",appended),second)
    assertEquals(puts(bytes),Vector(raw(base.raw).size.toLong,raw(tail.raw).size.toLong))
    assert(!a.revisionKeepsRaw("a",first.sessionId))
    val raws=s.raws(20); val pin=raws.pin("a",_ => (),first.sessionId,2,0)
    val split=raw(base.raw).size
    val before=bytes.operations.size
    assertEquals(raws.window("a",_ => (),pin,split-5,split+6).toList,raw((base++tail).raw).slice(split-5,split+6))
    assertEquals(bytes.operations.drop(before).collect { case Operation.Read(_,offset,count) => (offset,count) },Vector((split-5L,5),(0L,6)))
    assertEquals(s.raw("a",first.sessionId,2).files.head.content,(base++tail).raw)
  }}

  test("manifest, pin and refused reads do not touch bytes; short extent and backend fault are distinct") { fixture(Fixtures.config().copy(maxRawReadBytes=1L)) { (s,_,bytes) =>
    val empty=RawFile(".tmp-00000000000000000000000000000000",Wire.hash(""),"")
    val original=request(source(),0,base)
    val id=s.archive.ingest("a",original.copy(files=empty::original.files)).sessionId
    val view=s.raws(10)
    val n=bytes.operations.size
    val manifest=view.manifest("a",_ => (),id,None)
    assertEquals(manifest.files.map(f => (f.path,f.bytes)),List(empty.path->0L,original.files.head.path->raw(base.raw).size.toLong))
    val pin=view.pin("a",_ => (),id,1,1)
    assertEquals(code(view.raw("a",id,None)),"too-large")
    assertEquals(code(view.window("a",_ => throw DomainError("unauthorized",""),pin,0,1)),"unauthorized")
    s.share("a","b"); s.revokeSharing("a","b")
    assertEquals(code(view.window("b",_ => (),pin,0,1)),"not-found")
    assertEquals(code(view.window("a",_ => (),pin,0,Long.MaxValue)),"internal")
    assertEquals(bytes.operations.drop(n),Vector.empty[Operation])
    bytes.before={ case Operation.Read(id,_,_) => throw ByteFailure.Short(id); case _ => () }
    assertEquals(code(view.window("a",_ => (),pin,0,1)),"internal")
    bytes.before={ case _: Operation.Read => throw ByteFailure.Io("read",new java.io.IOException()); case _ => () }
    assertEquals(intercept[StorageFailure](view.window("a",_ => (),pin,0,1)).failureClass,StorageFailureClass.Fault)
  }}

  List(false,true).foreach { windowed => test(s"external ${if(windowed) "tiny UTF-8 window" else "oversize refusal"} allocates less than a whole file") {
    val fileBytes=1024*1024
    fixture(Fixtures.config().copy(maxRawReadBytes=1L)) { (s,_,_) =>
      val prefix="{\"id\":\"raw\",\"text\":\""
      val content=prefix+"λ🐎"+("x"*fileBytes)+"\"}\n"
      val digest=Wire.hash(content)
      val id=s.archive.ingest("a",Fixtures.snapshot().copy(messages=Nil,files=List(RawFile("raw.jsonl",digest,content)),digest=digest)).sessionId
      val raws=s.raws(3); val pin=raws.pin("a",_ => (),id,1,0)
      val bean=java.lang.management.ManagementFactory.getThreadMXBean.asInstanceOf[com.sun.management.ThreadMXBean]
      assert(bean.isThreadAllocatedMemoryEnabled)
      val start=bean.getCurrentThreadAllocatedBytes()
      if(windowed) assertEquals(raws.window("a",_ => (),pin,prefix.length+1L,prefix.length+4L).toList,raw("λ🐎").slice(1,4))
      else assertEquals(code(raws.raw("a",id,None)),"too-large")
      assert(bean.getCurrentThreadAllocatedBytes()-start<fileBytes)
    }
  }}

  test("parts leave a bounded resumable SHA tail across extents and never put again on replay or commit") { fixture { (s,a,bytes) =>
    val identity=source()
    val id=s.archive.ingest("a",request(identity,0,base)).sessionId
    val marker="private-tail-marker"
    val last=Content(List(s"""{"proof":"$marker"}"""),Nil)
    val chunks=List(Content(List("{}"),Nil),Content(List("{}"),Nil),tail,last)
    val whole=chunks.foldLeft(base)(_++_)
    val uploads=s.uploads(s.config,UploadPolicy.production)
    val n=bytes.operations.size
    val attempt=uploads.open("a",declaration(identity,1,whole,Some(base))).uploadId
    assertEquals(code(send(uploads,"a",attempt,part(1,tail))),"conflict")
    assertEquals(bytes.operations.drop(n),Vector.empty[Operation])
    chunks.zipWithIndex.foreach { (chunk,index) => send(uploads,"a",attempt,part(index,chunk)) }
    assert(!a.attemptKeepsRaw(attempt))
    assert(raw(whole.raw).takeRight(raw(whole.raw).size % 64).containsSlice(raw(marker)))
    assert(!a.storedAttemptHash(attempt).toList.containsSlice(raw(marker)))
    val after=bytes.operations.size
    val status=uploads.status("a",attempt)
    assertEquals(send(uploads,"a",attempt,part(3,last)),status)
    assertEquals(bytes.operations.drop(after),Vector.empty[Operation])
    assertEquals(uploads.commit("a",attempt).revision,2)
    assertEquals(puts(bytes), (base::chunks).map(c => raw(c.raw).size.toLong).toVector)
    assert(bytes.operations.drop(n).collect { case Operation.Read(_,_,count) => count }.forall(_<64))
    assertEquals(s.raw("a",id,2).files.head.content,whole.raw)
  }}

  test("an unacknowledged prepare and a late part leave only unnamed bytes and no renewal") { fixture { (s,a,bytes) =>
    val identity=source()
    val uploads=s.uploads(s.config,UploadPolicy.production)
    val opened=uploads.open("a",declaration(identity,0,base,None))
    val input=part(0,base)
    val id=opened.uploadId
    var objects=Vector.empty[ObjectId]
    bytes.afterPrepare=p => objects :+= p.id
    a.partLease=() => throw DomainError("late-write","")
    assertEquals(code(send(uploads,"a",id,input)),"late-write")
    a.partLease=() => ()
    assertEquals(uploads.status("a",id),opened)
    val oldLease=a.leaseEnd(id)
    assertEquals(code(s.held(UploadPoint.Part)(send(uploads,"a",id,input))(s.passLease(id))),"upload-expired")
    assertEquals(a.leaseEnd(id),oldLease)
    assertEquals(s.uploadRecord(id).map(_.phase),Some(UploadPhase.Open))
    val expired=uploads.status("a",id)
    assertEquals((expired.phase,expired.receivedParts),(UploadPhase.Expired,0))
    s.maintenance.sweepUploads.unsafeRunSync()
    assertEquals(objects.size,2)
    objects.foreach(objectId => assertEquals(physical(bytes,objectId).toList,raw(base.raw).take(1)))
    assertEquals(bytes.operations.collect { case Operation.Erase(id) => id },Vector.empty[ObjectId])
  }}

  test("rollback after the head write leaves the old prefix, job and receipt intact; upload commit can publish its named tail later") { fixture { (s,a,bytes) =>
    val identity=source(); val initial=request(identity,0,base); val first=s.archive.ingest("a",initial)
    val addition=request(identity,1,base++tail)
    val oldJobs=s.queue.rows
    a.headWrite=() => throw DomainError("head-refused","")
    var failed=Option.empty[ObjectId]
    bytes.afterPrepare=p => failed=Some(p.id)
    assertEquals(code(s.archive.ingest("a",addition)),"head-refused")
    assertEquals(s.archive.ingest("a",initial),first)
    assertEquals(s.queue.rows,oldJobs)
    assertEquals(s.raw("a",first.sessionId,1).files.head.content,base.raw)
    assertEquals(code(s.raw("a",first.sessionId,2)),"not-found")
    assertEquals(physical(bytes,failed.get).toList,raw(tail.raw).take(1))
    val uploads=s.uploads(s.config,UploadPolicy.production)
    val opened=uploads.open("a",declaration(identity,1,base++tail,Some(base),addition.requestId))
    send(uploads,"a",opened.uploadId,part(0,tail)); val n=puts(bytes).size
    assertEquals(code(uploads.commit("a",opened.uploadId)),"head-refused")
    assertEquals(s.queue.rows,oldJobs)
    assertEquals(uploads.status("a",opened.uploadId).receivedParts,1)
    a.headWrite=() => ()
    assertEquals(uploads.commit("a",opened.uploadId).revision,2)
    assertEquals(puts(bytes).size,n)
    assertEquals(s.raw("a",first.sessionId,2).files.head.content,(base++tail).raw)
  }}

  test("sweep does not erase the named prefix or another writer's tail, and separate erase and ack failures leave replayable work") { fixture { (s,a,bytes) =>
    val identity=source(); val uploads=s.uploads(s.config,UploadPolicy.production)
    var installed=Vector.empty[Prepared]
    bytes.afterPrepare=p => installed :+= p
    val first=s.archive.ingest("a",request(identity,0,base))
    def stage(): UUID = {
      val id=uploads.open("a",declaration(identity,1,base++tail,Some(base))).uploadId
      send(uploads,"a",id,part(0,tail)); id
    }
    val discarded=stage(); uploads.abort("a",discarded)
    val kept=stage()
    val Vector(prefix,dropped,neighbor)=installed: @unchecked
    val step=s.maintenance.sweepUploads
    val staged=bytes.operations.collect { case Operation.Put(token,_) => token }.last
    bytes.withStaging(staged) {
      val (_,running)=UploadHooks.started("sweep-beside-staging")(step.unsafeRunSync())
      UploadHooks.outcome(running)
      assertEquals(s.uploadRecord(discarded).map(_.cleaned),Some(false))
      assert(physical(bytes,dropped.id).nonEmpty)
    }
    bytes.before={ case _: Operation.Erase => throw ByteFailure.Io("erase",new java.io.IOException()); case _ => () }
    assertEquals(intercept[StorageFailure](step.unsafeRunSync()).failureClass,StorageFailureClass.Fault)
    assert(physical(bytes,dropped.id).nonEmpty)
    assertEquals(s.uploadRecord(discarded).map(_.cleaned),Some(false))
    bytes.before=_ => ()
    a.rawEraseAck=() => throw DomainError("ack-refused","")
    assertEquals(code(step.unsafeRunSync()),"ack-refused")
    noObject(bytes,dropped.id)
    assertEquals(s.uploadRecord(discarded).map(_.cleaned),Some(false))
    a.rawEraseAck=() => ()
    step.unsafeRunSync()
    assertEquals(s.uploadRecord(discarded).map(_.cleaned),Some(true))
    assertEquals(bytes.operations.collect { case Operation.Erase(id) => id },Vector.fill(3)(dropped.id))
    assert(physical(bytes,prefix.id).nonEmpty && physical(bytes,neighbor.id).nonEmpty)
    val before=uploads.status("a",kept)
    bytes.chooseId=_ => Some(dropped.id)
    assertEquals(code(send(uploads,"a",kept,part(1,Content(List("{}"),Nil)))),"internal")
    assertEquals(uploads.status("a",kept),before)
    assertEquals(uploads.commit("a",kept).revision,2)
    assertEquals(s.raw("a",first.sessionId,2).files.head.content,(base++tail).raw)
  }}

  List(false,true).foreach { purge =>
    test(s"one ${if(purge) "purge cleanup" else "upload sweep"} removes all 257 stored parts") { fixture { (s,_,bytes) =>
      val count=257
      val uploads=s.uploads(s.config,UploadPolicy.production)
      val line="{}"
      val chunk=Content(List(line),Nil)
      val whole=Content(List.fill(count)(line),Nil)
      val attempt=uploads.open("a",declaration(source(),0,whole,None)).uploadId
      var installed=Vector.empty[ObjectId]
      bytes.afterPrepare=p => installed :+= p.id
      (0 until count).foreach(index => send(uploads,"a",attempt,part(index,chunk)))
      assertEquals(installed.size,count)
      installed.foreach(id => assertEquals(physical(bytes,id).toList,raw(line).take(1)))
      if(purge) {
        s.purge(uploads.commit("a",attempt).sessionId)
        s.maintenance.deletePurged.unsafeRunSync()
      } else {
        uploads.abort("a",attempt)
        s.maintenance.sweepUploads.unsafeRunSync()
      }
      installed.foreach(noObject(bytes,_))
      assertEquals(s.uploadRecord(attempt).map(_.cleaned),Some(true))
    }}
  }

  test("an append admitted while reclaim holds the shard succeeds without a caller retry") { fixture { (s,_,bytes) =>
    val identity=source()
    val original=s.archive.ingest("a",request(identity,0,base))
    val uploads=s.uploads(s.config,UploadPolicy.production)
    def open(): UUID = uploads.open("a",declaration(identity,1,base++tail,Some(base))).uploadId
    val input=part(0,tail)
    val discarded=open()
    var removed=Option.empty[ObjectId]
    bytes.afterPrepare=p => removed=Some(p.id)
    send(uploads,"a",discarded,input)
    bytes.afterPrepare=_ => ()
    uploads.abort("a",discarded)
    val next=open()
    var writer=Option.empty[FutureTask[UploadState]]
    bytes.before={
      case Operation.Erase(id) if removed.contains(id) =>
        val (thread,task)=UploadHooks.started("append-beside-reclaim")(send(uploads,"a",next,input))
        writer=Some(task)
        // A broken writer can fail outright; otherwise it must reach the lock before this hook returns.
        assert(UploadHooks.await(task.isDone || thread.getState==Thread.State.WAITING),"writer reached the reclaim scope")
      case _ => ()
    }
    s.maintenance.sweepUploads.unsafeRunSync()
    assertEquals(UploadHooks.outcome(writer.get).receivedParts,1)
    noObject(bytes,removed.get)
    val receipt=uploads.commit("a",next)
    assertEquals(s.raw("a",original.sessionId,receipt.revision).files.head.content,(base++tail).raw)
  }}

  List("aborted","expired","purged during erase").foreach { ending =>
    test(s"upload sweep erases the private part of a purged source: $ending") { fixture { (s,_,bytes) =>
      val identity=source()
      var installed=Vector.empty[ObjectId]
      bytes.afterPrepare=p => installed :+= p.id
      val sourceId=s.archive.ingest("a",request(identity,0,base)).sessionId
      val uploads=s.uploads(s.config,UploadPolicy.production)
      val attempt=uploads.open("a",declaration(identity,1,base++tail,Some(base))).uploadId
      send(uploads,"a",attempt,part(0,tail))
      val Vector(head,privatePart)=installed: @unchecked
      if(ending=="expired") {
        s.passLease(attempt)
        assertEquals(uploads.status("a",attempt).phase,UploadPhase.Expired)
      } else assertEquals(uploads.abort("a",attempt).phase,UploadPhase.Aborted)
      if(ending=="purged during erase") bytes.before={
        case Operation.Erase(id) if id==privatePart => s.purge(sourceId)
        case _ => ()
      } else s.purge(sourceId)
      assertEquals(physical(bytes,privatePart).toList,raw(tail.raw).take(1))
      s.maintenance.sweepUploads.unsafeRunSync()
      noObject(bytes,privatePart)
      assertEquals(s.uploadRecord(attempt).map(_.cleaned),Some(true))
      assertEquals(code(s.raw("a",sourceId,1)),"not-found")
      assertEquals(physical(bytes,head).toList,raw(base.raw).take(1))
      s.maintenance.deletePurged.unsafeRunSync()
      noObject(bytes,head)
      assertEquals(bytes.operations.collect { case Operation.Erase(id) => id },Vector(privatePart,head))
    }}
  }

  test("upload sweep leaves a committed part to purge cleanup even after its revision stops being the head") { fixture { (s,_,bytes) =>
    val identity=source()
    var installed=Vector.empty[ObjectId]
    bytes.afterPrepare=p => installed :+= p.id
    val uploads=s.uploads(s.config,UploadPolicy.production)
    val attempt=uploads.open("a",declaration(identity,0,base,None)).uploadId
    send(uploads,"a",attempt,part(0,base))
    val receipt=uploads.commit("a",attempt)
    val committedPart=installed.head
    val replacement=header(3)++pi("u1","s","user","replacement",1)
    assertEquals(s.archive.ingest("a",request(identity,1,replacement)).revision,2)
    assertEquals(s.raw("a",receipt.sessionId,1).files.head.content,base.raw)
    s.purge(receipt.sessionId)
    s.maintenance.sweepUploads.unsafeRunSync()
    assertEquals(physical(bytes,committedPart).toList,raw(base.raw).take(1))
    s.maintenance.deletePurged.unsafeRunSync()
    installed.foreach(noObject(bytes,_))
    assertEquals(uploads.commit("a",attempt),receipt)
  }}

  test("stored head inspection is independent of the production GetRaw response limit") {
    fixture(Fixtures.config().copy(maxRawReadBytes=1L)) { (s,_,_) =>
      val text="{}"
      val digest=Wire.hash(text)
      val file=RawFile("session.jsonl",digest,text)
      val input=request(source(),0,Content(Nil,Nil)).copy(digest=digest,files=List(file))
      val id=s.archive.ingest("a",input).sessionId
      assertEquals(code(s.raw("a",id,1)),"too-large")
      assertEquals(s.headSnapshot("a",id).files,List(file))
    }
  }

  test("purge rollback erases nothing; purge beside a part removes its objects without losing committed receipts") { fixture { (s,a,bytes) =>
    val identity=source(); val uploads=s.uploads(s.config,UploadPolicy.production)
    var installed=Vector.empty[Prepared]
    bytes.afterPrepare=p => installed :+= p
    val open=declaration(identity,0,base,None)
    val abandoned=uploads.open("a",declaration(identity,0,base,None)).uploadId
    send(uploads,"a",abandoned,part(0,base))
    uploads.abort("a",abandoned)
    val committed=uploads.open("a",open).uploadId
    send(uploads,"a",committed,part(0,base))
    val receipt=uploads.commit("a",committed)
    val id=receipt.sessionId
    a.searchMutation=(_,operation) => if(operation=="purgeManifest") throw DomainError("purge-refused","")
    assertEquals(code(s.purge(id)),"purge-refused")
    s.maintenance.deletePurged.unsafeRunSync()
    assertEquals(s.raw("a",id,1).files.head.content,base.raw)
    a.searchMutation=(_,_) => ()
    val staging=uploads.open("a",declaration(identity,1,base++tail,Some(base))).uploadId
    var purging=Option.empty[Arrival[Unit]]
    assertEquals(s.held(UploadPoint.Part)(send(uploads,"a",staging,part(0,tail))) {
      assertEquals(bytes.tryReclaim(installed.last.id.shard)(()),None)
      purging=Some(s.arriving(s.purge(id)))
    }.receivedParts,1)
    purging.get.outcome
    assertEquals(code(s.raw("a",id,1)),"not-found")
    installed.foreach(p => assert(physical(bytes,p.id).nonEmpty))
    s.maintenance.deletePurged.unsafeRunSync()
    installed.foreach(p => noObject(bytes,p.id))
    s.maintenance.sweepUploads.unsafeRunSync()
    assert(!a.headPayloadHeld(id) && !a.uploadPayloadHeld(committed) && !a.uploadPayloadHeld(staging))
    assertEquals(uploads.commit("a",committed),receipt)
    assertEquals(uploads.open("a",open).receipt,Some(receipt))
  }}
}
