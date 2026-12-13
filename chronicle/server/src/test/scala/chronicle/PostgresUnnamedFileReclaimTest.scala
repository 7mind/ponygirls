package chronicle

import cats.effect.unsafe.implicits.global
import chronicle.storage.files.*
import chronicle.storage.files.DiskByteFixture.ReclaimStep
import chronicle.storage.files.ObservedImmutableBytes.Operation
import chronicle.storage.transfer.{Backend,Disabled,FreezeId,FreezeRequest,Manifest,NativeHead,Refusal,Reservation,SourceStanding,TargetId,TransferFailure,Verified}
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{Files,Path}
import java.nio.file.attribute.PosixFilePermissions
import java.sql.{Connection,SQLException}
import java.time.OffsetDateTime
import java.util.UUID
import java.util.concurrent.{CountDownLatch,TimeUnit}
import java.util.concurrent.atomic.{AtomicInteger,AtomicReference}
import scala.util.Using

final class PostgresUnnamedFileReclaimTest extends munit.FunSuite {
  import PostgresAdapter.*

  private val payload="unnamed bytes".getBytes(UTF_8)
  private val shard=Shard(35)
  private val stopped=ByteFailure.Io("fixture stop",new java.io.IOException)
  private val observeUpdate="UPDATE ch_file_objects SET first_observed_at="
  private val ticketUpdate="UPDATE ch_file_objects SET ticket="
  private val ackUpdate="UPDATE ch_file_objects SET erased=true WHERE object_id="
  private val exactRead="SELECT reservation_binding,generation,"
  private val discoveryRead="SELECT object_id FROM ch_file_objects WHERE tail IS NULL"
  private def uuid(): UUID = UUID.randomUUID()
  private def id(n: Long): ObjectId = ObjectId(shard.value.toLong << 56,n)

  private final class Lab(val f: FileIntegration,val disk: DiskByteFixture.Root,handle: DiskImmutableBytes,
      val stop: AtomicReference[ReclaimStep => Unit]) {
    def dest(key: ObjectId): Path = DiskByteFixture.finalPath(f.diskPath,key)
    def temp(key: ObjectId): Path = dest(key).resolveSibling(FileLayout.temporaryName(key))
    def both(key: ObjectId): Unit = { Files.createLink(temp(key),dest(key)); () }
    def closeRoot(): Unit = handle.close()
    def reopened[A](run: (PostgresFileWrites.External,ObservedImmutableBytes) => A): A = {
      closeRoot()
      Using.resource(disk.openForReclaim(f.root)(step => stop.get()(step))) { real =>
        val observed=DiskByteFixture.observed(real)
        run(new PostgresFileWrites.External(f.root,observed),observed)
      }
    }
  }
  private def fixture(run: Lab => Unit): Unit = {
    val stop=new AtomicReference[ReclaimStep => Unit](_ => ())
    unnamedReclaimFixture(step => stop.get()(step)) { (f,dir,handle) => run(new Lab(f,dir,handle,stop)) }
  }
  private def armed(at: Database,selected: PostgresFileWrites.External,gate: PostgresFilePlacement.Gate): StorageMaintenance =
    PostgresMaintenance.external(at.maintenance,logstage.IzLogger(),java.time.Clock.systemUTC(),
      new PostgresFileWrites.Staging(selected,gate),armUnnamedReclaim=true)
  private def armed(f: FileIntegration): StorageMaintenance = armed(f.db,f.selection,f.gate)
  private def sweep(upkeep: StorageMaintenance): Unit = upkeep.sweepUploads.unsafeRunSync()
  private def waitFor(check: => Boolean): Unit = {
    val until=System.nanoTime()+UploadHooks.patience.toNanos
    var seen=check
    while(!seen && System.nanoTime()<until) { Thread.`yield`(); seen=check }
    assert(seen)
  }
  private def latch(l: CountDownLatch): Unit = assert(l.await(UploadHooks.patience.toMillis,TimeUnit.MILLISECONDS))

  private final class Write(f: FileIntegration,partition: Shard) {
    def this(f: FileIntegration) = this(f,shard)
    val prefix=LogicalView(uuid(),uuid(),0,0)
    val owner=ExtentOwner(OwnerIdentity(prefix.source,OwnerScope.Writer,uuid()),0)
    val token=WriterToken(owner.identity,WriterGeneration(uuid()),partition)
    val placement=f.selection.placement
    def staged[A](work: => A): A = placement.staging(token,f.gate)(work)
    def put(c: Connection): Unit = {
      placement.reserve(c,owner,token,prefix)
      placement.name(c,owner,0,placement.prepare(token,BoundedBlocks(payload.length,None,Iterator.single(payload))))
    }
    def reserveEmpty(c: Connection,key: ObjectId): Unit =
      assertEquals(PostgresFileRows.reserveObject(c,f.root,owner,token,key),1)
  }

  private final case class State(stamp: Option[OffsetDateTime],ticket: Option[UUID],erased: Boolean)
  private val Reserved=State(None,None,false)
  private def state(f: FileIntegration,key: ObjectId): Option[State] = f.connection(c => Sql.one(c,
    "SELECT first_observed_at,ticket,erased FROM ch_file_objects WHERE object_id=decode(?,'hex') AND tail IS NULL",key.hex)(r =>
      State(Option(r.getObject(1,classOf[OffsetDateTime])),Option(r.getObject(2,classOf[UUID])),r.getBoolean(3))))
  private def unlinked(f: FileIntegration,key: ObjectId): Unit = assertEquals(f.names(key),(false,false))
  private def age(f: FileIntegration,key: ObjectId,past: Boolean): Unit = {
    val margin=60L // Fixture margin, not an altered retention interval.
    val age=PostgresUnnamedFileReclaim.MinimumAge.toSeconds+(if(past) margin else -margin)
    f.connection(c => assertEquals(Sql.exec(c,"""UPDATE ch_file_objects SET first_observed_at=clock_timestamp()-?::bigint*interval '1 second'
      WHERE object_id=decode(?,'hex') AND first_observed_at IS NOT NULL AND ticket IS NULL""",age,key.hex),1))
  }
  private def abandon(f: FileIntegration,key: ObjectId): Write = {
    val w=new Write(f,key.shard)
    f.bytes.chooseId=_ => Some(key)
    f.bytes.afterPrepare=_ => throw stopped
    try intercept[ByteFailure.Io](w.staged(f.db.transaction(w.put)))
    finally { f.bytes.afterPrepare=_ => (); f.bytes.chooseId=_ => None }
    assertEquals(f.names(key),(true,false))
    assertEquals(state(f,key),Some(Reserved))
    w
  }
  private def mature(f: FileIntegration,key: ObjectId,upkeep: StorageMaintenance): Unit = {
    sweep(upkeep)
    assert(state(f,key).exists(s => s.stamp.nonEmpty && s.ticket.isEmpty && !s.erased))
    age(f,key,past=true)
  }
  private def pending(f: FileIntegration,key: ObjectId,upkeep: StorageMaintenance): State = {
    f.bytes.before={ case Operation.UnnamedErase(`key`) => throw stopped; case _ => () }
    try assert(intercept[StorageFailure](sweep(upkeep)).getCause.isInstanceOf[ByteFailure.Io])
    finally f.bytes.before=_ => ()
    val ticket=state(f,key).get
    assert(ticket.ticket.nonEmpty && !ticket.erased)
    ticket
  }

  test("unarmed and unpaired restores leave unnamed state alone while old upkeep runs") { fixture { lab =>
    import UploadFixtures.*
    val f=lab.f; val maintenance=armed(f)
    val installed=id(1); abandon(f,installed); mature(f,installed,maintenance)
    val ticket=pending(f,installed,maintenance)
    val archived=Fixtures.snapshot()
    val archive=f.archive()
    var prior=Option.empty[(ObjectId,String)]
    f.bytes.afterPrepare=p => prior=Some(p.id -> f.connection(c => Sql.one(c,
      "SELECT to_jsonb(o)::text FROM ch_file_objects o WHERE object_id=decode(?,'hex')",p.id.hex)(_.getString(1)).get))
    val receipt=try archive.ingest("a",archived) finally f.bytes.afterPrepare=_ => ()
    val (rewound,json)=prior.get
    assertEquals(archive.raw("a",receipt.sessionId,None).files,archived.files)
    f.connection(c => assertEquals(Sql.exec(c,"""UPDATE ch_file_objects o SET tail=NULL,start_offset=NULL,length=NULL,
      sha256=NULL,proof=NULL,seal=NULL,reservation_binding=p.reservation_binding,reservation_source=p.reservation_source,
      reservation_scope=p.reservation_scope,reservation_owner=p.reservation_owner,reservation_file=p.reservation_file
      FROM jsonb_populate_record(NULL::ch_file_objects,?::jsonb) p WHERE o.object_id=p.object_id AND o.tail IS NOT NULL""",json),1))
    val uploads=f.uploads()
    val content=header(1)++pi("u1","s","user","ended attempt",1)
    val upload=uploads.open("a",declaration(source(),0,content,None)).uploadId
    send(uploads,"a",upload,part(0,content))
    val named=f.tailFiles(f.draft(upload).get.id)
    assert(named.nonEmpty)
    uploads.abort("a",upload)
    f.controlled { (at,sql) =>
      sql.afterSql(discoveryRead)(_ => throw stopped)
      val before=f.bytes.operations.size
      f.bytes.beforeUnnamedMaintenance=() => throw stopped
      try sweep(f.maintenance(at)) finally f.bytes.beforeUnnamedMaintenance=() => ()
      assertEquals(f.bytes.operations.drop(before).collect { case Operation.Erase(key) => key },named)
      assert(!f.bytes.operations.drop(before).exists {
        case _: Operation.UnnamedProbe | _: Operation.UnnamedErase => true
        case _ => false
      })
    }
    assertEquals(f.connection(c => Sql.one(c,"SELECT cleaned FROM ch_uploads WHERE id=?",upload)(_.getBoolean(1))),Some(true))
    named.foreach(unlinked(f,_))
    assertEquals(state(f,installed),Some(ticket))
    assertEquals(state(f,rewound),Some(Reserved))
    assertEquals(f.names(installed),(true,false))
    assertEquals(f.names(rewound),(true,false))
  }}

  for (commits <- List(true,false)) {
    test(s"first observation fences naming before the database age permits a ticket (lost reply, commits=$commits)") { fixture { lab =>
      val f=lab.f; val empty=id(1); val key=id(2)
      val w=new Write(f); f.connection(w.reserveEmpty(_,empty)); abandon(f,key)
      val upkeep=armed(f)
      f.controlled { (at,stops) =>
        stops.aroundUpdate(observeUpdate) { (_,execute) => stops.loseReply(commits); execute() }
        assertEquals(intercept[StorageFailure](sweep(armed(at,f.selection,f.gate))).state,Some("08006"))
      }
      assertEquals(state(f,empty).exists(_.stamp.nonEmpty),commits)
      assertEquals(state(f,key),Some(Reserved))
      val mayName=f.db.transaction(c => PostgresFileRows.lockReservation(c,f.root,w.owner,w.token,empty))
      assertEquals(mayName,!commits)
      val observed=state(f,empty).flatMap(_.stamp)
      sweep(upkeep)
      assert(state(f,key).flatMap(_.stamp).nonEmpty)
      if(commits) assertEquals(state(f,empty).flatMap(_.stamp),observed)
      assert(!f.db.transaction(c => PostgresFileRows.lockReservation(c,f.root,w.owner,w.token,empty)))
      age(f,empty,past=false); age(f,key,past=false)
      val before=List(empty,key).map(state(f,_))
      sweep(upkeep)
      assertEquals(List(empty,key).map(state(f,_)),before)
      assertEquals(f.names(key),(true,false))
      age(f,empty,past=true); age(f,key,past=true)
      sweep(upkeep)
      List(empty,key).foreach { chosen =>
        assert(state(f,chosen).exists(s => s.erased && s.ticket.nonEmpty))
        unlinked(f,chosen)
      }
    }}
  }

  private def commitBarrier(f: FileIntegration,lock: Int,condition: String,commits: Boolean): Unit = f.db.transaction { c =>
    val rejected=if(commits) "" else "RAISE EXCEPTION USING ERRCODE='23514';"
    Sql.exec(c,s"""CREATE FUNCTION test_file_commit() RETURNS trigger LANGUAGE plpgsql AS $$$$ BEGIN
      IF $condition THEN PERFORM pg_advisory_xact_lock($lock); $rejected END IF;
      RETURN NULL; END $$$$""")
    Sql.exec(c,"""CREATE CONSTRAINT TRIGGER test_file_commit AFTER UPDATE ON ch_file_objects
      DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION test_file_commit()""")
    ()
  }
  private def committing(f: FileIntegration,pid: Int,blocker: Int): Boolean = pid!=0 && f.connection(c => Sql.one(c,
    "SELECT EXISTS(SELECT 1 FROM pg_stat_activity WHERE pid=? AND query='COMMIT' AND ?=ANY(pg_blocking_pids(pid)))",
    pid,blocker)(_.getBoolean(1)).get)

  for (commits <- List(true,false)) {
    test(s"unresolved server COMMIT defeats collection after both writer guards release (commits=$commits)") { fixture { lab =>
      val f=lab.f; val key=id(1); val w=new Write(f); val upkeep=armed(f)
      f.bytes.chooseId=_ => Some(key)
      f.connection { blocker => f.connection { archive =>
        val lock=99812
        commitBarrier(f,lock,"NEW.tail IS NOT NULL",commits)
        val blockerPid=placementPid(blocker); val archivePid=placementPid(archive)
        Sql.exec(blocker,"SELECT pg_advisory_lock(?)",lock)
        archive.setAutoCommit(false)
        var commit=Option.empty[java.util.concurrent.FutureTask[Option[String]]]
        try {
          w.staged {
            w.put(archive)
            val (_,task)=UploadHooks.started("writer COMMIT in PostgreSQL") {
              try { archive.commit(); None } catch { case e: SQLException => Some(e.getSQLState) }
            }
            commit=Some(task)
            waitFor(committing(f,archivePid,blockerPid))
          }
          val collectorReached=f.controlled { (at,stops) =>
            val selected=new AtomicInteger()
            stops.afterSql(exactRead)(_ => { selected.incrementAndGet(); () })
            sweep(armed(at,f.selection,f.gate))
            selected.get()
          }
          assertEquals(collectorReached,1)
          assertEquals(state(f,key),Some(Reserved))
          assertEquals(f.names(key),(true,false))
        } finally {
          Sql.exec(blocker,"SELECT pg_advisory_unlock(?)",lock)
          commit.foreach(result => assertEquals(UploadHooks.outcome(result),Option.unless(commits)("23514")))
        }
      }}
      sweep(upkeep)
      if(commits) { assert(f.named(key)); assertEquals(state(f,key),None) }
      else assert(state(f,key).flatMap(_.stamp).nonEmpty)
      assertEquals(f.names(key),(true,false))
    }}
  }

  for (mode <- List("definite","committed","rolled back","busy readback","wrong generation","wrong ticket")) {
    test(s"ticket requires a confirmed outcome or exact fresh readback ($mode)") { fixture { lab =>
      val f=lab.f; val key=id(1); val upkeep=armed(f)
      abandon(f,key); mature(f,key,upkeep)
      f.controlled { (at,stops) => f.connection { observer =>
        observer.setAutoCommit(false)
        stops.aroundUpdate(ticketUpdate) { (_,execute) =>
          val n=execute()
          mode match {
            case "definite" => stops.rollback()
            case "committed" => stops.loseReply(commits=true)
            case "rolled back" => stops.loseReply(commits=false)
            case _ => stops.onCommit { c =>
              c.commit()
              if(mode=="busy readback") Sql.exec(observer,"SELECT 1 FROM ch_file_objects WHERE object_id=decode(?,'hex') FOR UPDATE",key.hex)
              else f.connection(other => Sql.exec(other,
                s"UPDATE ch_file_objects SET ${if(mode=="wrong ticket") "ticket" else "generation"}=? WHERE object_id=decode(?,'hex')",uuid(),key.hex))
              throw new SQLException("lost fixture reply","08006")
            }
          }
          n
        }
        val interrupted=armed(at,f.selection,f.gate)
        if(mode=="committed") { sweep(interrupted); unlinked(f,key); assert(state(f,key).exists(_.erased)) }
        else {
          assertEquals(intercept[StorageFailure](sweep(interrupted)).state,Some(if(mode=="definite") "23514" else "08006"))
          assertEquals(f.names(key),(true,false))
          assert(!state(f,key).exists(_.erased))
          observer.rollback()
        }
      }}
      val before=state(f,key).flatMap(_.ticket)
      sweep(upkeep)
      val after=state(f,key).get
      assert(after.erased && after.ticket.nonEmpty)
      before.foreach(ticket => assertEquals(after.ticket,Some(ticket)))
      unlinked(f,key)
    }}
  }

  test("an unresolved server claim COMMIT never authorizes an unlink") { fixture { lab =>
    val f=lab.f; val key=id(1); val upkeep=armed(f)
    abandon(f,key); mature(f,key,upkeep)
    val lock=99813
    commitBarrier(f,lock,"OLD.ticket IS NULL AND NEW.ticket IS NOT NULL",commits=false)
    f.controlled { (at,stops) => f.connection { blocker =>
      val pid=new AtomicInteger()
      stops.aroundUpdate(ticketUpdate) { (c,execute) => pid.set(placementPid(c)); execute() }
      val blockerPid=placementPid(blocker)
      Sql.exec(blocker,"SELECT pg_advisory_lock(?)",lock)
      val (_,running)=UploadHooks.started("claim COMMIT in PostgreSQL")(sweep(armed(at,f.selection,f.gate)))
      try {
        waitFor(committing(f,pid.get(),blockerPid))
        assertEquals(state(f,key).flatMap(_.ticket),None)
        assertEquals(f.names(key),(true,false))
      } finally {
        Sql.exec(blocker,"SELECT pg_advisory_unlock(?)",lock)
        assertEquals(intercept[StorageFailure](UploadHooks.outcome(running)).state,Some("23514"))
      }
    }}
    assertEquals(f.names(key),(true,false))
    assertEquals(state(f,key).flatMap(_.ticket),None)
    f.connection(c => Sql.exec(c,"DROP TRIGGER test_file_commit ON ch_file_objects"))
    sweep(upkeep)
    unlinked(f,key)
    assert(state(f,key).exists(_.erased))
  }}

  for (step <- ReclaimStep.values) {
    test(s"one ticket survives an interrupted erase at $step") { fixture { lab =>
      val f=lab.f; val key=id(1); val upkeep=armed(f)
      abandon(f,key); lab.both(key); mature(f,key,upkeep)
      val ticket=pending(f,key,upkeep)
      assertEquals(f.names(key),(true,true))
      lab.stop.set(at => if(at==step) throw stopped)
      assert(intercept[StorageFailure](sweep(upkeep)).getCause.isInstanceOf[ByteFailure.Io])
      assertEquals(f.names(key),(false,step==ReclaimStep.FinalUnlinked))
      assertEquals(state(f,key),Some(ticket))
      val forced=new java.util.concurrent.ConcurrentLinkedQueue[ReclaimStep]()
      lab.stop.set(at => { forced.add(at); () })
      lab.reopened { (selected,_) => sweep(armed(f.db,selected,f.gate)) }
      assert(forced.contains(ReclaimStep.ShardForce) && forced.contains(ReclaimStep.ObjectsForce) && forced.contains(ReclaimStep.RootForce))
      assertEquals(state(f,key),Some(ticket.copy(erased=true)))
      unlinked(f,key)
    }}
  }

  for (mode <- List("definite","committed","rolled back")) {
    test(s"one ticket survives an interrupted acknowledgement ($mode)") { fixture { lab =>
      val f=lab.f; val key=id(1); val upkeep=armed(f)
      abandon(f,key); mature(f,key,upkeep)
      val ticket=pending(f,key,upkeep)
      f.controlled { (at,stops) =>
        stops.aroundUpdate(ackUpdate) { (_,execute) =>
          if(mode=="definite") stops.rollback() else stops.loseReply(commits=mode=="committed")
          execute()
        }
        assertEquals(intercept[StorageFailure](sweep(armed(at,f.selection,f.gate))).state,Some(if(mode=="definite") "23514" else "08006"))
      }
      unlinked(f,key)
      assertEquals(state(f,key),Some(ticket.copy(erased=mode=="committed")))
      lab.reopened { (selected,bytes) =>
        sweep(armed(f.db,selected,f.gate))
        assertEquals(bytes.operations.collect { case Operation.UnnamedErase(k) => k },Vector(key).filter(_ => mode!="committed"))
      }
      assertEquals(state(f,key),Some(ticket.copy(erased=true)))
    }}
  }

  test("confined erase leaves foreign and named neighbors intact") { fixture { lab =>
    val f=lab.f; val key=id(1); val foreign=id(2); val collision=id(3); val upkeep=armed(f)
    abandon(f,key); lab.both(key)
    Files.write(lab.dest(foreign),payload)
    // Even an otherwise plausible private path with no reservation grants nothing.
    Files.setPosixFilePermissions(lab.dest(foreign),PosixFilePermissions.fromString("rw-------"))
    Files.createLink(lab.temp(foreign),lab.dest(foreign))
    Files.createSymbolicLink(lab.temp(collision),lab.dest(foreign))
    val w=new Write(f)
    f.bytes.chooseId=_ => Some(collision)
    try assertEquals(intercept[ByteFailure.Collision](w.staged(f.db.transaction(w.put))).id,collision)
    finally f.bytes.chooseId=_ => None
    assertEquals(state(f,collision),None)
    val archive=f.archive(); val input=Fixtures.snapshot(); val receipt=archive.ingest("a",input)
    val allow: AccountReading => Unit = _ => ()
    val pin=archive.pin("a",allow,receipt.sessionId,receipt.revision,0)
    val tails=f.connection(c => Sql.rows(c,"SELECT to_jsonb(t)::text FROM ch_file_tails t ORDER BY tail")(_.getString(1)))
    mature(f,key,upkeep)
    sweep(upkeep)
    unlinked(f,key)
    assertEquals(f.names(foreign),(true,true))
    assertEquals(Files.readAllBytes(lab.dest(foreign)).toVector,payload.toVector)
    assert(Files.isSymbolicLink(lab.temp(collision)))
    assertEquals(f.connection(c => Sql.rows(c,"SELECT to_jsonb(t)::text FROM ch_file_tails t ORDER BY tail")(_.getString(1))),tails)
    assertEquals(archive.ingest("a",input),receipt)
    assertEquals(archive.window("a",allow,pin,0,pin.file.bytes).toVector,input.files.head.content.getBytes(UTF_8).toVector)
  }}

  for (fromTicket <- List(true,false); special <- List(true,false)) {
    test(s"refuse both names before either unlink (pending=$fromTicket, special=$special)") { fixture { lab =>
      val f=lab.f; val key=id(1); val upkeep=armed(f)
      abandon(f,key)
      if(fromTicket) { mature(f,key,upkeep); val _=pending(f,key,upkeep) }
      if(special) Files.createSymbolicLink(lab.temp(key),lab.dest(key)) else {
        Files.write(lab.temp(key),payload)
        Files.setPosixFilePermissions(lab.temp(key),PosixFilePermissions.fromString("rw-------"))
        assert(!Files.isSameFile(lab.dest(key),lab.temp(key)))
      }
      val before=state(f,key)
      assert(intercept[StorageFailure](sweep(upkeep)).getCause.isInstanceOf[ByteFailure.Binding])
      assertEquals(state(f,key),before)
      assertEquals(f.names(key),(true,true))
    }}
  }

  test("wrong directory authority and wrong reservation binding never authorize observation") { fixture { lab =>
    val f=lab.f; val key=id(1); abandon(f,key)
    val wrong=f.root.copy(nonce=uuid())
    val invalidRoot=new PostgresFileWrites.External(wrong,f.bytes)
    assert(intercept[StorageFailure](sweep(armed(f.db,invalidRoot,f.gate))).getCause.isInstanceOf[ByteFailure.Binding])
    assertEquals(state(f,key),Some(Reserved))
    f.connection(c => Sql.exec(c,"UPDATE ch_file_objects SET reservation_binding=decode(?,'hex') WHERE object_id=decode(?,'hex')",
      PostgresFileRows.hex(wrong.encode),key.hex))
    assertEquals(intercept[DomainError](sweep(armed(f))).code,"internal")
    assertEquals(state(f,key),Some(Reserved))
    assertEquals(f.names(key),(true,false))
  }}

  test("one bounded page rotates past contention and wraps, even with arrivals") { fixture { lab =>
    val f=lab.f; val w=new Write(f); val count=PostgresUnnamedFileReclaim.PageSize; val upkeep=armed(f)
    val busy=(1 to count).map(i => id(i.toLong))
    val last=id(count.toLong+1); val arriving=id(count.toLong+2)
    f.db.transaction(c => (busy :+ last).foreach(w.reserveEmpty(c,_)))
    f.connection { holder =>
      holder.setAutoCommit(false)
      val held=Sql.rows(holder,"SELECT object_id FROM ch_file_objects WHERE object_id<decode(?,'hex') FOR UPDATE",last.hex)(r => ObjectId.fromBytes(r.getBytes(1)))
      assertEquals(held.toSet,busy.toSet)
      sweep(upkeep)
      assertEquals(state(f,last),Some(Reserved))
      f.connection(w.reserveEmpty(_,arriving))
      sweep(upkeep)
      assert(state(f,last).flatMap(_.stamp).nonEmpty)
      assertEquals(state(f,arriving),Some(Reserved))
      holder.rollback()
    }
    sweep(upkeep)
    assert(busy.forall(key => state(f,key).flatMap(_.stamp).nonEmpty))
    assertEquals(state(f,arriving),Some(Reserved))
    lab.closeRoot()
    lab.reopened { (selected,bytes) =>
      val restarted=armed(f.db,selected,f.gate)
      sweep(restarted)
      assertEquals(state(f,arriving),Some(Reserved))
      sweep(restarted)
      assert(state(f,arriving).flatMap(_.stamp).nonEmpty)
      assertEquals(bytes.operations.collect { case Operation.UnnamedProbe(key) => key },Vector(arriving))
    }
  }}

  private def childProbe(lab: Lab,command: String): String = {
    val classpath=getClass.getClassLoader match {
      case loader: java.net.URLClassLoader => loader.getURLs.map(url => Path.of(url.toURI).toString).mkString(java.io.File.pathSeparator)
      case _ => System.getProperty("java.class.path")
    }
    val binary=Path.of(System.getProperty("java.home"),"bin","java").toString
    val p=new ProcessBuilder(binary,"-cp",classpath,"chronicle.ImmutableBytesChild",lab.disk.base.toString,lab.disk.path.toString,
      PostgresFileRows.hex(lab.f.root.encode),command,shard.value.toString).redirectError(ProcessBuilder.Redirect.INHERIT).start()
    try {
      p.getOutputStream.close()
      assert(p.waitFor(UploadHooks.patience.toMillis,TimeUnit.MILLISECONDS))
      assertEquals(p.exitValue(),0)
      Using.resource(p.inputReader(UTF_8))(_.readLine())
    } finally if(p.isAlive) { p.destroyForcibly(); val _=p.waitFor(UploadHooks.patience.toMillis,TimeUnit.MILLISECONDS) }
  }

  test("unnamed gate yields without queueing to a staging writer; reclaim first fences staging and other collectors") { fixture { lab =>
    val f=lab.f; val key=id(1); val upkeep=armed(f)
    val w=new Write(f); abandon(f,key); mature(f,key,upkeep)
    f.peer { peer => f.controlled { (at,sql) =>
      w.staged {
        val (_,loser)=UploadHooks.started("collector behind staging")(sweep(armed(peer,f.selection,f.gate)))
        UploadHooks.outcome(loser)
      }
      assertEquals(f.names(key),(true,false))
      val erasing=new CountDownLatch(1); val release=new CountDownLatch(1)
      f.bytes.before={ case Operation.UnnamedErase(`key`) => erasing.countDown(); release.await(); case _ => () }
      val (_,collector)=UploadHooks.started("unnamed erase holding both gates")(sweep(upkeep))
      val competitor=armed(at,f.selection,new PostgresFilePlacement.Gate(peer))
      val other=ObjectId((shard.value.toLong+1) << 56,1L)
      var waiter=Option.empty[java.util.concurrent.FutureTask[Unit]]
      try {
        latch(erasing)
        assertEquals(childProbe(lab,"maintain"),"busy")
        // Install in another shard after the winner has loaded its page, so its shard lock and page
        // cannot account for this object staying untouched during the competing pass.
        abandon(f,other)
        f.connection(c => assertEquals(Sql.exec(c,observeUpdate+"clock_timestamp() WHERE object_id=decode(?,'hex')",other.hex),1))
        age(f,other,past=true)
        val ready=state(f,other)
        val tried=new AtomicInteger()
        sql.afterSql("SELECT pg_catalog.pg_try_advisory_xact_lock_shared(")(_ => { tried.incrementAndGet(); () })
        val (_,commands)=sql.traceSql {
          val (_,loser)=UploadHooks.started("unnamed pass behind maintenance leadership")(sweep(competitor))
          UploadHooks.outcome(loser)
        }
        assertEquals(tried.get(),1)
        assertEquals(f.names(other),(true,false))
        assertEquals(state(f,other),ready)
        assert(!commands.exists(_.startsWith(discoveryRead)))
        val (_,writer)=UploadHooks.started("staging behind unnamed reclaim")(w.staged(peer.transaction(w.put)))
        waiter=Some(writer)
        waitFor(f.blockedSql("SELECT pg_advisory_lock_shared"))
      } finally {
        release.countDown()
        UploadHooks.outcome(collector)
        waiter.foreach(UploadHooks.outcome(_))
      }
      unlinked(f,key)
      assert(state(f,key).exists(_.erased))
      assert(f.named.nonEmpty)
      sweep(competitor)
      assert(state(f,other).exists(s => s.erased && s.ticket.nonEmpty))
      unlinked(f,other)
    }}
  }}

  test("refused work admission does not hold a shard waiting; a peer can start during a live point lock") { fixture { lab =>
    val f=lab.f; val key=id(1); val w=new Write(f)
    f.connection(w.reserveEmpty(_,key))
    val attempt=new CountDownLatch(1); val held=new CountDownLatch(f.db.publicationPermits); val release=new CountDownLatch(1)
    val publishers=Vector.fill(f.db.publicationPermits)(UploadHooks.started("take publication admit during shard gate") {
      attempt.await()
      f.db.publication { _ => held.countDown(); release.await() }
    }._2)
    try f.controlledGate { (gate,gateStops) =>
      gateStops.afterSql("SELECT pg_catalog.pg_try_advisory_lock_shared(") { _ => attempt.countDown(); latch(held) }
      val (_,collector)=UploadHooks.started("try work admission under the shard gate")(sweep(armed(f.db,f.selection,gate)))
      UploadHooks.outcome(collector)
      assertEquals(state(f,key),Some(Reserved))
      assertEquals(gate.tryReclaim(shard)(()),Some(()))
    } finally { attempt.countDown(); release.countDown(); publishers.foreach(UploadHooks.outcome(_)) }
    f.controlled { (at,stops) => f.peer { peer =>
      val locked=new CountDownLatch(1); val resume=new CountDownLatch(1)
      stops.afterSql(exactRead) { _ => locked.countDown(); resume.await() }
      val (_,collector)=UploadHooks.started("unnamed reclaim locks its row")(sweep(armed(at,f.selection,f.gate)))
      try {
        latch(locked)
        val (_,start)=UploadHooks.started("peer startup beside unnamed reclaim")(peer.initialize())
        UploadHooks.outcome(start)
      } finally { resume.countDown(); UploadHooks.outcome(collector) }
    }}
    assert(state(f,key).flatMap(_.stamp).nonEmpty)
  }}

  private def digest(label: String): Manifest.Digest = Manifest.Digest.hash(label.getBytes(UTF_8).toVector)
  private def ask(root: RootBinding): FreezeRequest = FreezeRequest(FreezeId(uuid()),TargetId(uuid(),"synthetic",Backend.MongoDB),Manifest.Placement.Files(root))
  private def fence(f: FileIntegration,db: Database): PostgresTransferFence = new PostgresTransferFence(db,
    PostgresTransferFence.Bindings(Manifest.Placement.Files(f.root),digest("deployment"),digest("key"),digest("adoption"),digest("policy")))

  test("real Frozen, Cancelling and Retired exclude new work and pending recovery after reopening") { fixture { lab =>
    val f=lab.f; val key=id(1); val empty=id(2); val upkeep=armed(f); val transfer=fence(f,f.db)
    abandon(f,key); mature(f,key,upkeep)
    val ticket=pending(f,key,upkeep)
    f.connection(new Write(f).reserveEmpty(_,empty))
    lab.closeRoot()
    def exclusive[A](work: => A): A = Using.resource(lab.disk.openExclusive(f.root))(_ => work)
    // A freeze refuses while any unnamed row is unfinished (ruling R1 of the root authority), so no pending row
    // exists when Frozen begins, and none can be planted after it: ch_transfer_frozen is an ENABLE ALWAYS
    // statement trigger on every table, which this case does not disable.
    def refused(): Unit = {
      assertEquals(intercept[TransferFailure](exclusive(transfer.freeze(ask(f.root)).unsafeRunSync())).code,Refusal.UnnamedErasePending)
      assertEquals(transfer.standing.unsafeRunSync(),SourceStanding.Active(f.root.archive))
    }
    refused()
    assertEquals(state(f,key),Some(ticket))
    assertEquals(state(f,empty),Some(Reserved))
    assertEquals(f.names(key),(true,false))
    val seen=lab.reopened { (selected,_) =>
      val next=armed(f.db,selected,f.gate); mature(f,empty,next)
      val observed=state(f,empty).get; sweep(next); observed
    }
    unlinked(f,key); unlinked(f,empty)
    // Acknowledgement sets erased and nothing else: the ticket and the observation stamp stay as they were.
    assertEquals(state(f,key),Some(ticket.copy(erased=true)))
    assertEquals(state(f,empty).map(s => (s.stamp,s.erased)),Some((seen.stamp,true)))
    assert(state(f,empty).exists(_.ticket.nonEmpty))
    val settled=List(key,empty).map(state(f,_))
    def blocked(): Unit = lab.reopened { (selected,bytes) =>
      // Earlier, unchanged upkeep is itself refused by frozen write triggers. Exercise the
      // appended pass independently to prove it is also inert when reopened in this standing.
      selected.unnamedReclaim(f.db.maintenance,f.gate).pass.unsafeRunSync()
      assertEquals(bytes.operations,Vector.empty[Operation])
      assertEquals(List(key,empty).map(state(f,_)),settled)
    }
    val request=ask(f.root)
    exclusive(transfer.freeze(request).unsafeRunSync())
    blocked()
    val cancelling=exclusive(transfer.beginCancel(request.id).unsafeRunSync())
    blocked()
    val disabled=Disabled(request.id,request.successor,uuid())
    val reclaim=transfer.recordReclaim(f.root,cancelling,disabled).unsafeRunSync()
    exclusive(transfer.thaw(cancelling,disabled,Some(reclaim)).unsafeRunSync())
    val second=id(3)
    val otherTicket=lab.reopened { (selected,bytes) =>
      val next=armed(f.db,selected,f.gate)
      val reopened=new FileIntegration(f.config,f.schema,f.db,f.gate,f.root,f.diskPath,bytes)
      abandon(reopened,second); mature(reopened,second,next)
      pending(reopened,second,next)
    }
    refused()
    assertEquals(state(f,second),Some(otherTicket))
    lab.reopened { (selected,_) => sweep(armed(f.db,selected,f.gate)) }
    unlinked(f,second)
    val finished=state(f,second)
    assertEquals(finished,Some(otherTicket.copy(erased=true)))
    val frozen=exclusive(transfer.freeze(ask(f.root)).unsafeRunSync())
    val reservation=Reservation(frozen,digest("read-back root"))
    val verified=Verified(reservation,NativeHead(reservation.target,1,Vector(1.toByte)),NativeHead(reservation.target,2,Vector(2.toByte)))
    val observed=state(f,empty)
    exclusive(transfer.retire(reservation,verified).unsafeRunSync())
    lab.reopened { (selected,bytes) =>
      selected.unnamedReclaim(f.db.maintenance,f.gate).pass.unsafeRunSync()
      assertEquals(bytes.operations,Vector.empty[Operation])
      assertEquals(state(f,empty),observed)
      assertEquals(state(f,second),finished)
      unlinked(f,second)
    }
  }}

  test("transfer and erase cannot overtake one another in either order") { fixture { lab =>
    val f=lab.f; val key=id(1); val upkeep=armed(f)
    abandon(f,key); mature(f,key,upkeep)
    // Independently exercise the SQL interlock without a handoff: the decision pauses after
    // its exclusive transfer lock, then aborts before changing standing. Actual freeze uses exclusive root above.
    f.controlled { (at,stops) =>
      val transfer=fence(f,at); val locked=new CountDownLatch(1); val release=new CountDownLatch(1)
      stops.afterSql("SELECT pg_catalog.pg_advisory_xact_lock(") { _ => locked.countDown(); release.await(); throw stopped }
      val (_,freezer)=UploadHooks.started("exclusive transfer SQL guard")(transfer.freeze(ask(f.root)).unsafeRunSync())
      try {
        latch(locked)
        sweep(upkeep)
        assertEquals(state(f,key).flatMap(_.ticket),None)
        assertEquals(f.names(key),(true,false))
      } finally { release.countDown(); intercept[ByteFailure.Io](UploadHooks.outcome(freezer)) }
    }
    val stoppedInside=new CountDownLatch(1); val continue=new CountDownLatch(1)
    f.bytes.before={ case Operation.UnnamedErase(`key`) => stoppedInside.countDown(); continue.await(); case _ => () }
    val (_,collector)=UploadHooks.started("collector with live transfer guard")(sweep(upkeep))
    try {
      latch(stoppedInside)
      assertEquals(childProbe(lab,"handoff"),"busy")
      assertEquals(intercept[TransferFailure](fence(f,f.db).freeze(ask(f.root)).unsafeRunSync()).code,Refusal.SourceBusy)
      assertEquals(f.names(key),(true,false))
    } finally { continue.countDown(); UploadHooks.outcome(collector) }
    unlinked(f,key)
    assert(state(f,key).exists(_.erased))
  }}

  test("discovery seeks and wraps beside named inventory without walking object files") { fixture { lab =>
    val f=lab.f; val w=new Write(f); val input=Fixtures.snapshot()
    val receipt=f.archive().ingest("a",input)
    val named=f.fileState(receipt.sessionId).head._1
    f.connection { c =>
      Sql.exec(c,"""INSERT INTO ch_file_objects(object_id,tail,generation,start_offset,length,sha256,proof,seal)
        SELECT decode(lpad(to_hex(n),32,'0'),'hex'),tail,generation,n*length,length,sha256,proof,seal
        FROM ch_file_objects CROSS JOIN generate_series(1,10000) n WHERE object_id=decode(?,'hex')""",named.hex)
      ()
    }
    val pageSize=PostgresUnnamedFileReclaim.PageSize
    def plans(label: String,high: ObjectId): Unit = f.connection { c =>
      Sql.exec(c,"VACUUM (ANALYZE) ch_file_objects")
      def explain(kind: String,sql: String,args: Sql.Param*): Unit =
        println(s"RECLAIM-PLAN $label $kind: " + Sql.rows(c,"EXPLAIN (ANALYZE, BUFFERS) "+sql,args*)(_.getString(1)).mkString(" | "))
      explain("high",PostgresUnnamedFileReclaim.HighKey)
      explain("wrap",PostgresUnnamedFileReclaim.pageQuery(seek=false),high.hex,pageSize)
      explain("seek",PostgresUnnamedFileReclaim.pageQuery(seek=true),high.hex,ObjectId(0L,15500).hex,pageSize)
    }
    val upkeep=armed(f)
    val before=f.bytes.operations
    plans("zero",id(1)); sweep(upkeep)
    assertEquals(f.bytes.operations,before)
    val last=id(1)
    f.connection { c =>
      w.reserveEmpty(c,last)
      Sql.exec(c,"""INSERT INTO ch_file_objects(object_id,generation,reservation_binding,reservation_source,
        reservation_scope,reservation_owner,reservation_file,first_observed_at,ticket,erased)
        SELECT decode(lpad(to_hex(n),32,'0'),'hex'),generation,reservation_binding,reservation_source,
          reservation_scope,reservation_owner,reservation_file,
          CASE WHEN n%4<>0 THEN clock_timestamp() END,CASE WHEN n%4>=2 THEN gen_random_uuid() END,n%4=3
        FROM ch_file_objects CROSS JOIN generate_series(10001,20000) n WHERE object_id=decode(?,'hex')""",last.hex)
      ()
    }
    plans("7501-actionable",last)
    sweep(upkeep)
    val touched=f.bytes.operations.drop(before.size)
    // In the first page every already-ticketed row can be erased and each reserved row can be observed.
    val first=(10001L to 20000L).filter(_%4!=3).take(pageSize)
    assertEquals(touched.collect {
      case Operation.UnnamedProbe(key) => key
      case Operation.UnnamedErase(key) => key
    },first.filter(n => n%4==0 || n%4==2).map(n => ObjectId(0L,n)).toVector)
    assert(!touched.exists {
      case _: Operation.List | _: Operation.Read => true
      case _ => false
    })
    assertEquals(state(f,last),Some(Reserved))
  }}

  test("a measured reclaim commits one ticket then acknowledges forced absence") { fixture { lab =>
    val f=lab.f; val key=id(1)
    // This reservation has never installed a shard directory.
    f.connection(new Write(f).reserveEmpty(_,key)); mature(f,key,armed(f))
    val pre=f.names(key)
    assertEquals(pre,(false,false))
    f.controlled { (at,work) => f.controlledGate { (gate,gateStops) =>
      def walSyncs(c: Connection): Long = Sql.one(c,"""SELECT coalesce(sum(fsyncs),0)
        FROM pg_stat_get_backend_io(pg_backend_pid()) WHERE object='wal'""")(_.getLong(1)).get
      def measure(kind: String,more: Boolean): Unit = work.afterSql(exactRead) { physical =>
        val begin=System.nanoTime(); val previous=walSyncs(physical)
        work.onCommit { c =>
          c.commit()
          val millis=(System.nanoTime()-begin)/1e6
          Sql.exec(c,"SELECT pg_stat_force_next_flush()")
          c.commit()
          println(s"RECLAIM-MEASURE $kind WAL syncs=${walSyncs(c)-previous} lock-through-commit-ms=$millis")
        }
        if(more) measure("ack",more=false)
      }
      measure("claim",more=true)
      val began=new java.util.concurrent.atomic.AtomicLong()
      gateStops.afterSql("SELECT pg_try_advisory_lock(?,?)")(_ => began.set(System.nanoTime()))
      val (gateTrace,workTrace)=work.traceSql {
        gateStops.traceSql(sweep(armed(at,f.selection,gate)))._2
      }
      val millis=(System.nanoTime()-began.get())/1e6
      println(s"RECLAIM-MEASURE gate-through-return-ms=$millis gate=[${gateTrace.mkString(" | ")}] work=[${workTrace.mkString(" | ")}]")
    }}
    assert(state(f,key).exists(s => s.erased && s.ticket.nonEmpty))
    unlinked(f,key)
  }}

  test("the gate's standing read holds the control layout from its lock to its row read, and its transaction ends before the callback") { fixture { lab =>
    val f=lab.f
    // Another session asking for the exclusive lock a layout change needs; it must never wait.
    def exclusive(): Option[String] = f.connection { c =>
      c.setAutoCommit(false)
      try { Sql.exec(c,"LOCK TABLE ONLY ch_transfer_control IN ACCESS EXCLUSIVE MODE NOWAIT"); None }
      catch { case e: SQLException => Some(e.getSQLState) }
      finally c.rollback()
    }
    f.controlledGate { (gate,stops) =>
      var between=Option.empty[Option[String]]; var inside=Option.empty[Option[String]]
      // The layout check's catalog statement has returned and the row read is not sent yet: a catalog read locks nothing
      // of the described table, so only the explicit LOCK TABLE protects the layout here (the row read takes its own).
      stops.afterSql("SELECT t.relkind::text") { _ => between=Some(exclusive()) }
      assertEquals(gate.tryUnnamedReclaim(shard,f.root) { inside=Some(exclusive()); 1 },Some(1))
      assertEquals(between,Some(Some("55P03")))
      assertEquals(inside,Some(None))
      f.connection(c => Sql.exec(c,"ALTER TABLE ch_transfer_control ALTER COLUMN root_receipt TYPE text USING root_receipt::text"))
      var ran=false
      assertEquals(intercept[TransferFailure](gate.tryUnnamedReclaim(shard,f.root) { ran=true }).code,Refusal.SourceLayout)
      assert(!ran)
      f.connection(c => Sql.exec(c,"ALTER TABLE ch_transfer_control ALTER COLUMN root_receipt TYPE jsonb USING root_receipt::jsonb"))
      assertEquals(gate.tryUnnamedReclaim(shard,f.root)(2),Some(2))
    }
  }}

  test("the standing is not read on a connection outside a transaction") { fixture { lab =>
    val f=lab.f
    f.connection(c => assertEquals(intercept[DomainError](PostgresTransferFence.unnamedReclaimActive(c,f.root)).code,"internal"))
  }}

  test("a lost rollback reply of the standing read aborts the session; a rollback that is answered does not") { fixture { lab =>
    val f=lab.f
    f.peer(_ => ()) // the fixtures' ownership check of the database URL, before a connection of our own
    val url=s"${f.config.jdbcUrl}?currentSchema=${f.schema},public"
    val lost=new AtomicInteger(1); val aborts=new AtomicInteger()
    Using.resource(Database.withFactory(f.config,f.db.profiles,new ponygirls.runtime.JdbcConnectionFactory {
      def open(ignored: String,properties: java.util.Properties): Connection = {
        val actual=java.sql.DriverManager.getConnection(url,properties)
        java.lang.reflect.Proxy.newProxyInstance(getClass.getClassLoader,Array[Class[?]](classOf[Connection]),
          new java.lang.reflect.InvocationHandler {
            def invoke(self: AnyRef,method: java.lang.reflect.Method,raw: Array[AnyRef]): AnyRef = {
              val args=Option(raw).getOrElse(Array.empty[AnyRef])
              if(method.getName=="abort") aborts.incrementAndGet()
              try {
                val result=method.invoke(actual,args*)
                // The server rolled back; only its reply is lost, and the connection stays open. No connection-error SQLSTATE:
                // the pool's classifier must not discard it, the gate itself must.
                if(method.getName=="rollback" && args.isEmpty && lost.getAndSet(0)==1) throw new SQLException("reply lost")
                result
              } catch { case e: java.lang.reflect.InvocationTargetException => throw e.getCause }
            }
          }).asInstanceOf[Connection]
      }
    })) { sessions =>
      val gate=new PostgresFilePlacement.Gate(sessions)
      f.connection(c => Sql.exec(c,"ALTER TABLE ch_transfer_control ALTER COLUMN root_receipt TYPE text USING root_receipt::text"))
      var ran=false
      def refused(): Unit = assertEquals(intercept[TransferFailure](gate.tryUnnamedReclaim(shard,f.root) { ran=true }).code,Refusal.SourceLayout)
      // The caller gets the refusal itself, whether or not the rollback's reply was lost; only the lost reply aborts.
      refused()
      assertEquals(aborts.get(),1)
      refused()
      assertEquals(aborts.get(),1)
      assert(!ran)
    }
  }}
}
