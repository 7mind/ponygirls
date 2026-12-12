package chronicle

import chronicle.storage.files.*
import chronicle.storage.files.ObservedImmutableBytes.Operation
import java.nio.charset.StandardCharsets.UTF_8
import java.security.MessageDigest
import java.sql.Connection
import java.util.UUID
import java.util.concurrent.{Callable,Executors,TimeUnit}
import scala.util.Using

final class PostgresFilePlacementTest extends munit.FunSuite {
  import PostgresFilePlacement.*
  import PostgresAdapter.*
  private object Stopped extends RuntimeException
  private def uuid(): UUID = UUID.randomUUID()
  private def utf8(s: String): Array[Byte] = s.getBytes(UTF_8)
  private def sha(a: Array[Byte]): Sha256 = Sha256.fromBytes(MessageDigest.getInstance("SHA-256").digest(a))
  private def blocks(a: Array[Byte]): BoundedBlocks = BoundedBlocks(a.length,Some(sha(a)),a.grouped(13))
  private def owner(v: LogicalView): ExtentOwner = ExtentOwner(OwnerIdentity(v.source,OwnerScope.Attempt,uuid()),v.fileIndex)
  private def token(o: ExtentOwner): WriterToken = WriterToken(o.identity,WriterGeneration(uuid()),Shard(34))
  private def internal(work: => Any): Unit = assertEquals(intercept[DomainError](work).code,"internal")
  private class Fixture(val config: Config,val schema: String,val db: Database) {
    val bytes=ObservedImmutableBytes.memory()
    var last: ObjectId = ObjectId(0L,0L)
    bytes.afterPrepare=p => last=p.id
    val root=RootBinding(FileLayout.Version,uuid(),uuid(),11,12)
    val base=LogicalView(uuid(),uuid(),0,0L)
    val placement=fresh()
    val archive=new PostgresArchive(db,config)
    def fresh(): PostgresFilePlacement = new PostgresFilePlacement(root,bytes)
    def peer[A](loss: Option[Boolean]=None)(f: Database => A): A = Using.resource(placementPeer(config,schema,db.profiles,loss))(f)
    val gate=new Gate(db)
    def units(writer: Database=db): EraseUnits = new EraseUnits {
      def gate: Gate = Fixture.this.gate
      def read[A](work: Connection => A): A = db.transaction(work)
      def write[A](step: EraseUnit)(work: Connection => A): A = writer.transaction(work)
    }
    def reserve(v: LogicalView=base): (ExtentOwner,WriterToken,UUID) = {
      val o=owner(v); val t=token(o)
      (o,t,db.transaction(c => placement.reserve(c,o,t,v)))
    }
    def append(o: ExtentOwner,t: WriterToken,offset: Long,value: Array[Byte]): ObjectId = placement.staging(t,gate) {
      db.transaction(c => placement.name(c,o,offset,placement.prepare(t,blocks(value))))
      last
    }
    def seed(c: Connection,v: LogicalView,data: Array[Byte],revision: Int=1): UUID = {
      val hash=ResumableSha256().update(data)
      val rev=placementRevision(c,v.source,revision,root,1,Some((v.epoch,v.committedEnd,placement.storedSha(hash))))
      placement.installManifest(c,v.source,rev,Vector(ManifestFile(v,"synthetic",sha(data))))
      rev
    }
    def purge(other: Database,source: UUID): Unit = {
      assert(new PostgresOwnerMutations(new PostgresAccountUnits(other),Some(new PostgresFileWrites.External(root,bytes))).mutate("a")(_.purge(source)))
      other.transaction(c => placement.retireSource(c,source))
    }
    def read(v: LogicalView,from: Long,until: Long): Vector[Byte] =
      db.transaction(c => placement.window(c,View.Committed(v),from,until)).toVector
  }
  private def fixture(test: Fixture => Unit): Unit = {
    required()
    val config=Fixtures.config()
    Fixtures.ownSchema(config,IndexProfileCatalog.current(config)) { (schema,db) =>
      db.initialize()
      test(new Fixture(config,schema,db))
    }
  }

  test("offline native downs refuse an external upload tag or pending inventory without changing either") {
    placementDownDatabase { (config,db) =>
      val f=new Fixture(config,"public",db)
      def refuseDowns(): Unit = {
        val before=db.transaction(placementDownCensus)
        List("down-024-epoch-layout.sql","down-025-uploads.sql").foreach { script =>
          val refused=placementDown(config,script)
          assertEquals(refused.exit,3)
          assert("(?m)ERROR:\\s+CH0FP:".r.findFirstIn(refused.err).nonEmpty,refused.err)
          assertEquals(db.transaction(placementDownCensus),before)
        }
      }
      val upload=db.transaction(c => placementExternalUpload(c,f.root))
      refuseDowns() // There is no extent yet: the bound attempt alone bars downgrade.
      db.transaction(c => placementRemoveUpload(c,upload))
      val (o,t,_)=f.reserve()
      val contents=utf8("private raw bytes")
      val id=f.append(o,t,0,contents)
      db.transaction(c => f.placement.retire(c,o))
      f.bytes.before={ case Operation.Erase(`id`) => throw ByteFailure.Io("fixture erase",Stopped); case _ => () }
      intercept[ByteFailure.Io](f.placement.reclaim(f.units(),id,Some(t.generation)))
      refuseDowns() // Now a permanent claim exists even though no native upload or revision row names it.
      assertEquals(f.bytes.read(id,0,contents.length).toVector,contents.toVector)
    }
  }

  test("a source-less reservation alone bars both native downs after repeat startup") {
    placementDownDatabase { (config,db) =>
      val f=new Fixture(config,"public",db)
      val p=f.placement
      val o=owner(f.base); val t=token(o)
      intercept[Stopped.type] { p.staging(t,f.gate) { db.transaction { c =>
        p.reserve(c,o,t,f.base)
        p.name(c,o,0,p.prepare(t,blocks(utf8("reserved only"))))
        throw Stopped
      }}}
      db.transaction { c =>
        assertEquals(PostgresFileRows.source(c,o.identity.source,false),None)
        assertEquals(PostgresFileRows.objectById(c,f.last),None)
      }
      db.initialize(); db.initialize()
      val before=db.transaction(placementDownCensus)
      List("down-024-epoch-layout.sql","down-025-uploads.sql").foreach { script =>
        val refused=placementDown(config,script)
        assertEquals(refused.exit,3)
        assert("(?m)ERROR:\\s+CH0FP:".r.findFirstIn(refused.err).nonEmpty,refused.err)
        assertEquals(db.transaction(placementDownCensus),before)
      }
    }
  }

  test("upgrade and ledger-only re-entry retain the named catalogue and its bytes beside a native revision") { fixture { f =>
    val bytes=utf8("exact historical named bytes")
    val (o,t,_)=f.reserve()
    val id=f.append(o,t,0,bytes)
    val view=f.db.transaction(c => f.placement.publish(c,o,t,bytes.length))
    val key=f.db.transaction(c => f.seed(c,view,bytes))
    val native=f.archive.ingest("a",Fixtures.snapshot())
    val nativeBefore=f.archive.raw("a",native.sessionId,None)
    val marker=PostgresLifecycle.fileReservationsVersion
    def installed(c: Connection): List[String] = Sql.rows(c,"""SELECT temp FROM (
      SELECT attname||':'||format_type(atttypid,atttypmod)||':'||attnotnull AS temp FROM pg_attribute
        WHERE attrelid='ch_file_objects'::regclass AND attnum>0 AND NOT attisdropped
      UNION ALL SELECT conname||':'||pg_get_constraintdef(oid) FROM pg_constraint WHERE conrelid='ch_file_objects'::regclass
      UNION ALL SELECT pg_get_indexdef(indexrelid) FROM pg_index WHERE indrelid='ch_file_objects'::regclass
      ) checks ORDER BY temp""")(_.getString(1))
    val original=f.db.transaction(installed)
    f.db.transaction { c =>
      // Construct the pre-reservation shape, retaining actual formerly written named objects in place.
      Sql.exec(c,"DROP INDEX ch_file_objects_unnamed_actionable")
      Sql.exec(c,"""ALTER TABLE ch_file_objects DROP CONSTRAINT ch_file_objects_form,
        DROP CONSTRAINT ch_file_objects_tail_not_null,DROP CONSTRAINT ch_file_objects_start_offset_not_null,
        DROP CONSTRAINT ch_file_objects_length_not_null,DROP CONSTRAINT ch_file_objects_sha256_not_null,
        DROP CONSTRAINT ch_file_objects_proof_not_null,DROP CONSTRAINT ch_file_objects_seal_not_null,
        DROP COLUMN reservation_binding,DROP COLUMN reservation_source,DROP COLUMN reservation_scope,
        DROP COLUMN reservation_owner,DROP COLUMN reservation_file,DROP COLUMN first_observed_at,
        ALTER COLUMN tail SET NOT NULL,ALTER COLUMN start_offset SET NOT NULL,ALTER COLUMN length SET NOT NULL,
        ALTER COLUMN sha256 SET NOT NULL,ALTER COLUMN proof SET NOT NULL,ALTER COLUMN seal SET NOT NULL""")
      assertEquals(Sql.exec(c,"DELETE FROM ch_schema_migrations WHERE version=?",marker),1)
    }
    f.peer()(_.initialize())
    val upgraded=f.db.transaction(placementDownCensus)
    assertEquals(f.db.transaction(installed),original)
    f.db.transaction(c => assertEquals(Sql.exec(c,"DELETE FROM ch_schema_migrations WHERE version=?",marker),1))
    f.db.initialize(); f.peer()(_.initialize())
    assertEquals(f.db.transaction(installed),original)
    assertEquals(f.db.transaction(placementDownCensus),upgraded)
    assertEquals(f.db.transaction(c => f.placement.manifest(c,view.source,key)).map(_.view),Vector(view))
    assertEquals(f.read(view,0,bytes.length),bytes.toVector)
    assertEquals(f.bytes.read(id,0,bytes.length).toVector,bytes.toVector)
    assertEquals(f.archive.raw("a",native.sessionId,None),nativeBefore)
  }}

  test("additive startup leaves native epoch and legacy bytes in place across repeat starts") { fixture { f =>
    val request=Fixtures.snapshot()
    val legacy=new PostgresArchive(f.db,f.config,RevisionLayoutPolicy.Legacy)
    val a=legacy.ingest("a",request)
    val b=f.archive.ingest("a",Fixtures.snapshot())
    val before=(legacy.raw("a",a.sessionId,None),f.archive.raw("a",b.sessionId,None))
    f.db.transaction(placementEraseSchema)
    f.db.initialize(); f.db.initialize()
    assertEquals((legacy.raw("a",a.sessionId,None),f.archive.raw("a",b.sessionId,None)),before)
    f.db.transaction { c =>
      val key=placementRevisionBinding(c,a.sessionId,a.revision).get
      assertEquals(placementColumn(c,a.sessionId,a.revision),None)
      internal(f.placement.manifest(c,a.sessionId,key))
    }
    assertEquals(f.bytes.operations,Vector.empty)
  }}

  test("manifests are ordered and payload-free, including empty paths; pins keep their prefix after another switch") { fixture { f =>
    val p=f.placement
    val body=utf8("a😀é\nfirst")
    val split=4 // split inside the scalar, as may happen at an object boundary
    val (o,t,tail)=f.reserve()
    val first=f.append(o,t,0,body.take(split))
    val second=f.append(o,t,split,body.drop(split))
    val empty=f.base.copy(fileIndex=1)
    val (o2,t2,_)=f.reserve(empty)
    val legacy=f.db.transaction { c =>
      val v=p.publish(c,o,t,body.length)
      assertEquals(p.publish(c,o2,t2,0),empty)
      val key=placementRevision(c,v.source,1,f.root,2)
      p.installManifest(c,v.source,key,Vector(ManifestFile(v,"../presentation-only",sha(body)),ManifestFile(empty,"empty",sha(Array.emptyByteArray))))
      key
    }
    val before=f.bytes.operations
    val manifest=f.db.transaction(c => p.manifest(c,f.base.source,legacy))
    assertEquals(manifest.map(_.path),Vector("../presentation-only","empty"))
    assertEquals(manifest.map(_.view.committedEnd),Vector(body.length.toLong,0L))
    assertEquals(f.bytes.operations,before)
    assertEquals(f.db.transaction(c => placementInline(c,f.base.source,1)),(false,0L,None))
    assertEquals(f.read(empty,0,0),Vector.empty)
    val old=manifest.head.view
    val delta=utf8("続き\n")
    val (next,writer,nextTail)=f.reserve(old)
    f.append(next,writer,body.length,delta)
    internal(f.read(old,0,old.committedEnd+1))
    val complete=f.db.transaction { c =>
      val pv=View.Private(next,writer,nextTail,body.length+delta.length)
      val cut=View.Private(next,writer,nextTail,body.length) // recover just the old hash's pending block
      val restored=p.resumeSha(c,cut,p.storedSha(ResumableSha256().update(body)))
      assertEquals(restored.update(delta).digest.toVector,MessageDigest.getInstance("SHA-256").digest(body++delta).toVector)
      assertEquals(p.window(c,pv,split-1,body.length+1).toVector,(body++delta).slice(split-1,body.length+1).toVector)
      val now=p.publish(c,next,writer,body.length+delta.length)
      f.seed(c,now,body++delta,2)
      now
    }
    val (inline,segments,state)=f.db.transaction(c => placementInline(c,f.base.source,2))
    assert(!inline && segments==0 && state.nonEmpty)
    assert(state.get.length<ResumableSha256().update(body++delta).state.length)
    val digest=f.db.transaction(c => p.resumeSha(c,View.Committed(complete),state.get).digest)
    assertEquals(Sha256.fromBytes(digest),sha(body++delta))
    assertEquals(f.read(old,0,old.committedEnd),body.toVector)
    assertEquals(f.read(complete,0,complete.committedEnd),(body++delta).toVector)
    assertEquals(f.db.transaction(c => p.next(c,tail)),None)
    assertEquals(p.reclaim(f.units(),first,Some(t.generation)),ReclaimResult.Skipped)
    assertEquals(f.bytes.read(first,0,split).toVector,body.take(split).toVector)
    assertEquals(f.bytes.read(second,0,body.length-split).toVector,body.drop(split).toVector)
  }}

  test("an epoch manifest must resolve the revision's own committed frontier") { fixture { f =>
    val p=f.placement
    val first=utf8("one"); val delta=utf8("two")
    val (a,ta,_)=f.reserve()
    f.append(a,ta,0,first)
    val (old,revision1)=f.db.transaction { c =>
      val old=p.publish(c,a,ta,first.length)
      (old,f.seed(c,old,first))
    }
    val (b,tb,_)=f.reserve(old)
    f.append(b,tb,old.committedEnd,delta)
    val all=first++delta
    val current=f.db.transaction(c => p.publish(c,b,tb,all.length))
    val (other,to,_)=f.reserve(f.base.copy(epoch=uuid()))
    f.append(other,to,0,all)
    val otherEpoch=f.db.transaction(c => p.publish(c,other,to,all.length))
    val before=f.bytes.operations
    List(old,otherEpoch).foreach { wrong =>
      internal(f.db.transaction { c =>
        val rev=placementRevision(c,current.source,2,f.root,1,Some((current.epoch,current.committedEnd,
          p.storedSha(ResumableSha256().update(all)))))
        p.installManifest(c,current.source,rev,Vector(ManifestFile(wrong,"wrong view",sha(all))))
      })
    }
    val revision2=f.db.transaction(c => f.seed(c,current,all,2))
    for (revision,content) <- List((revision1,first),(revision2,all)) do
      val manifest=f.db.transaction(c => p.manifest(c,current.source,revision))
      assertEquals(manifest.head.view.committedEnd,content.length.toLong)
    assertEquals(f.bytes.operations,before)
    val readable=f.db.transaction(c => p.manifest(c,current.source,revision1)).head.view
    assertEquals(f.read(readable,0,old.committedEnd),first.toVector)
    val operations=f.bytes.operations
    List(old,otherEpoch).foreach { wrong =>
      f.db.transaction(c => placementMoveManifest(c,revision2,wrong))
      internal(f.db.transaction { c =>
        val resolved=p.manifest(c,current.source,revision2).head.view
        p.window(c,View.Committed(resolved),0,resolved.committedEnd)
      })
    }
    assertEquals(f.bytes.operations,operations)
  }}

  test("late seek reads a bounded indexed predecessor and only the intersected object") { fixture { f =>
    val p=f.placement
    val (o,t,tail)=f.reserve()
    val count=700
    val last=f.placement.staging(t,f.gate) {
      f.db.transaction { c =>
        (0 until count).foreach(i => p.name(c,o,i.toLong,p.prepare(t,blocks(Array(i.toByte)))))
        p.publish(c,o,t,count)
        f.last
      }
    }
    assert(f.db.transaction(c => placementAnchorWork(c,tail,count-1))<40)
    val before=f.bytes.operations.size
    assertEquals(f.read(f.base.copy(committedEnd=count),count-1,count),Vector((count-1).toByte))
    assertEquals(f.bytes.operations.drop(before),Vector(Operation.Read(last,0L,1)))
  }}

  test("a real rollback leaves durable bytes unnamed; a lost successful reply resolves from the committed revision") { fixture { f =>
    val p=f.placement
    val (o,t,_)=f.reserve()
    val data=utf8("durable only after naming")
    val unnamed=p.staging(t,f.gate) {
      intercept[Stopped.type] { f.db.transaction { c =>
        p.name(c,o,0,p.prepare(t,blocks(data)))
        val v=p.publish(c,o,t,data.length)
        f.seed(c,v,data)
        throw Stopped
      }}
      f.last
    }
    assertEquals(f.db.transaction(c => placementRevisionBinding(c,f.base.source,1)),None)
    assertEquals(p.reclaim(f.units(),unnamed,Some(t.generation)),ReclaimResult.Skipped)
    assertEquals(f.bytes.read(unnamed,0,data.length).toVector,data.toVector)
    f.peer(Some(true)) { lossy =>
      val failure=intercept[StorageFailure] { p.staging(t,f.gate) {
        lossy.transaction { c => p.name(c,o,0,p.prepare(t,blocks(data))); f.seed(c,p.publish(c,o,t,data.length),data) }
      }}
      assertEquals(failure.state,Some("08006"))
    }
    val before=f.bytes.operations
    val reopened=f.fresh()
    val files=f.db.transaction(c => reopened.manifest(c,f.base.source,placementRevisionBinding(c,f.base.source,1).get))
    assertEquals(f.bytes.operations,before)
    assertEquals(f.read(files.head.view,0,data.length),data.toVector)
  }}

  test("takeover in another pool fences a prepared stale generation, keeping accepted objects") { fixture { f =>
    val p=f.placement
    val (o,a,tail)=f.reserve()
    val before=f.append(o,a,0,utf8("before"))
    val b=token(o)
    val worker=Executors.newSingleThreadExecutor()
    try p.staging(a,f.gate) {
      f.bytes.afterPrepare=made => {
        f.last=made.id
        assertEquals(worker.submit(new Callable[ReclaimResult] {
          def call(): ReclaimResult = f.fresh().reclaim(f.units(),before,Some(a.generation))
        }).get(UploadHooks.patience.toMillis,TimeUnit.MILLISECONDS),ReclaimResult.Busy)
        f.peer()(_.transaction(c => f.fresh().takeOver(c,o,a,b)))
      }
      intercept[ByteFailure.Busy](f.db.transaction(c => p.name(c,o,6,p.prepare(a,blocks(utf8("stale"))))))
      assertEquals(f.bytes.read(f.last,0,5).toVector,utf8("stale").toVector)
      f.bytes.afterPrepare=made => f.last=made.id
    } finally worker.shutdownNow()
    intercept[ByteFailure.Busy](f.db.transaction(c => p.takeOver(c,o,b,a)))
    f.append(o,b,6,utf8("after"))
    f.db.transaction { c =>
      assertEquals(p.window(c,View.Private(o,b,tail,11),0,11).toVector,utf8("beforeafter").toVector)
      assertEquals(p.next(c,tail),None)
    }
    assertEquals(p.reclaim(f.units(),before,Some(a.generation)),ReclaimResult.Skipped)
  }}

  test("ranges and mismatched roots fail without I/O; contiguously swapped positions cannot pass a sealed seek") { fixture { f =>
    val (o,t,_)=f.reserve()
    val left=f.append(o,t,0,utf8("ABC"))
    val right=f.append(o,t,3,utf8("xyz"))
    val v=f.db.transaction(c => f.placement.publish(c,o,t,6))
    val key=f.db.transaction(c => f.seed(c,v,utf8("ABCxyz")))
    val writes=f.bytes.operations
    val wrong=new PostgresFilePlacement(f.root.copy(nonce=uuid()),f.bytes)
    f.db.transaction { c =>
      internal(wrong.manifest(c,v.source,key))
      internal(wrong.window(c,View.Committed(v),0,1))
      internal(PostgresFileRows.requireBinding(placementColumn(c,v.source,1),None))
    }
    internal(f.read(v,-1,1)); internal(f.read(v,1,Long.MaxValue)); internal(f.read(v,6,7))
    assertEquals(f.bytes.operations,writes)
    f.db.transaction { c =>
      placementMoveObject(c,left,6)
      placementMoveObject(c,right,0)
      placementMoveObject(c,left,3)
    }
    internal(f.read(v,1,2))
    assertEquals(f.bytes.operations,writes)
  }}

  test("short or replaced physical bytes fail the whole window after an intact first extent") { fixture { f =>
    val (o,t,_)=f.reserve()
    f.append(o,t,0,utf8("a"))
    val id=f.append(o,t,1,utf8("123"))
    val view=f.db.transaction(c => f.placement.publish(c,o,t,4))
    // Deliberate out-of-band corruption of the byte fixture, not the placement's reclaim path.
    def replace(data: String): Unit = {
      f.bytes.tryReclaim(id.shard)(f.bytes.erase(id)).get
      f.bytes.chooseId=_ => Some(id)
      f.bytes.withStaging(t)(f.bytes.put(t,blocks(utf8(data))))
      ()
    }
    replace("1")
    assertEquals(intercept[ByteFailure.Short](f.read(view,0,4)).id,id)
    replace("234")
    internal(f.read(view,0,4))
  }}

  test("claim rollback cannot erase; a fresh committed ticket permits erase and remains recoverable through failed acknowledgement") { fixture { f =>
    val p=f.placement
    val (o,t,tail)=f.reserve()
    val id=f.append(o,t,0,utf8("retired"))
    val neighbor=f.append(o,t,7,utf8("next"))
    assertEquals(f.db.transaction(c => p.endedTails(c,o,None,1)),Vector.empty)
    f.db.transaction(c => p.retire(c,o))
    assertEquals(f.db.transaction(c => f.fresh().endedTails(c,o,None,1)),Vector(tail))
    assertEquals(p.reclaim(f.units(),id,None),ReclaimResult.Skipped)
    assertEquals(p.reclaim(f.units(),neighbor,Some(t.generation)),ReclaimResult.Skipped)
    f.peer(Some(false)) { lossy =>
      assertEquals(intercept[StorageFailure](p.reclaim(f.units(lossy),id,Some(t.generation))).state,Some("08006"))
    }
    assert(!f.bytes.operations.exists { case Operation.Erase(_) => true; case _ => false })
    assertEquals(f.bytes.read(id,0,7).toVector,utf8("retired").toVector)
    f.bytes.before={ case Operation.Erase(`id`) => throw ByteFailure.Io("fixture erase",Stopped); case _ => () }
    f.peer(Some(true)) { lossy =>
      intercept[ByteFailure.Io](f.fresh().reclaim(f.units(lossy),id,Some(t.generation)))
    }
    assertEquals(f.db.transaction(c => f.fresh().next(c,tail)).map(_.id),Some(id))
    f.bytes.before=_ => ()
    val ackFails=new EraseUnits {
      def gate: Gate = f.gate
      def read[A](work: Connection => A): A = f.db.transaction(work)
      def write[A](step: EraseUnit)(work: Connection => A): A = f.db.transaction { c =>
        val result=work(c)
        if(step==EraseUnit.Acknowledge) throw Stopped
        result
      }
    }
    intercept[Stopped.type](f.fresh().reclaim(ackFails,id,Some(t.generation)))
    intercept[ByteFailure.Missing](f.bytes.read(id,0,7))
    assertEquals(f.db.transaction(c => f.fresh().next(c,tail)).map(_.id),Some(id))
    assertEquals(f.fresh().reclaim(f.units(),id,Some(t.generation)),ReclaimResult.Erased)
    assertEquals(f.db.transaction(c => f.fresh().next(c,tail)).map(_.id),Some(neighbor))
    assertEquals(f.bytes.read(neighbor,0,4).toVector,utf8("next").toVector)
    val (newOwner,newToken,_)=f.reserve()
    f.bytes.chooseId=_ => Some(id)
    intercept[ByteFailure.Collision](f.append(newOwner,newToken,0,utf8("reuse")))
    intercept[ByteFailure.Missing](f.bytes.read(id,0,1))
  }}

  test("a definite SQL fault on retry leaves a committed erase ticket pending") { fixture { f =>
    val p=f.placement
    val (o,t,tail)=f.reserve()
    val data=utf8("pending")
    val id=f.append(o,t,0,data)
    f.db.transaction(c => p.retire(c,o))
    f.bytes.before={ case Operation.Erase(`id`) => throw ByteFailure.Io("fixture erase",Stopped); case _ => () }
    intercept[ByteFailure.Io](p.reclaim(f.units(),id,Some(t.generation)))
    f.bytes.before=_ => ()
    val before=f.bytes.operations
    val failedClaim=new EraseUnits {
      def gate: Gate = f.gate
      def read[A](work: Connection => A): A = f.db.transaction(work)
      def write[A](step: EraseUnit)(work: Connection => A): A = f.db.transaction { c =>
        val result=work(c)
        if(step==EraseUnit.Claim) placementDefiniteClaimFailure(c)
        result
      }
    }
    val reopened=f.fresh()
    val failure=intercept[StorageFailure](reopened.reclaim(failedClaim,id,Some(t.generation)))
    assertEquals(failure.state,Some("22012"))
    assertEquals(f.bytes.operations,before)
    assertEquals(f.db.transaction(c => reopened.next(c,tail)).map(_.id),Some(id))
    assertEquals(f.bytes.read(id,0,data.length).toVector,data.toVector)
    assertEquals(reopened.reclaim(f.units(),id,Some(t.generation)),ReclaimResult.Erased)
  }}

  test("a pre-purge repeatable-read snapshot still resolves the manifest but erase never waits for it") { fixture { f =>
    val p=f.placement
    val (o,t,tail)=f.reserve()
    val raw=utf8("a stale reader may no longer read this")
    val id=f.append(o,t,0,raw)
    val revision=f.db.transaction(c => f.seed(c,p.publish(c,o,t,raw.length),raw))
    internal(f.db.transaction(c => p.retireSource(c,f.base.source)))
    f.peer() { writer =>
      f.db.transaction { reader =>
        reader.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ)
        val readerPid=placementPid(reader)
        assertNotEquals(writer.transaction(placementPid),readerPid)
        f.archive.authorized(reader,"a",f.base.source)
        val manifest=p.manifest(reader,f.base.source,revision)
        assertEquals(p.window(reader,View.Committed(manifest.head.view),0,1).toVector,raw.take(1).toVector)
        f.purge(writer,f.base.source)
        writer.transaction { c =>
          assertEquals(placementRevisionBinding(c,f.base.source,1),None)
          assertEquals(p.tails(c,f.base.source,None,1),Vector(tail))
        }
        assertEquals(f.fresh().reclaim(f.units(writer),id,Some(t.generation)),ReclaimResult.Erased)
        assertEquals(p.manifest(reader,f.base.source,revision),manifest)
        assertEquals(intercept[ByteFailure.Missing](p.window(reader,View.Committed(manifest.head.view),0,raw.length)).id,id)
      }
    }
  }}
}
