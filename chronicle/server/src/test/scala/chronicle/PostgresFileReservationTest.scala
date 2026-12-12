package chronicle

import chronicle.storage.files.*
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import java.sql.{Connection,SQLException}
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import scala.concurrent.duration.*

final class PostgresFileReservationTest extends munit.FunSuite {
  import PostgresAdapter.*
  import DiskByteFixture.InstallStep

  private val bytes="payload λ🐎".getBytes(UTF_8)
  private val shard=Shard(35)
  private val reservation="INSERT INTO ch_file_objects(object_id,generation,"
  private val name="UPDATE ch_file_objects SET tail="
  private val rowLock="SELECT 1 FROM ch_file_objects WHERE object_id="
  private def uuid(): UUID = UUID.randomUUID()
  private def id(n: Long): ObjectId = ObjectId(shard.value.toLong << 56,n)
  private def data = BoundedBlocks(bytes.length,None,Iterator.single(bytes))
  private val stopped=ByteFailure.Io("fixture stop",new java.io.IOException)

  private class Write(f: FileIntegration) {
    val prefix=LogicalView(uuid(),uuid(),0,0)
    val owner=ExtentOwner(OwnerIdentity(prefix.source,OwnerScope.Writer,uuid()),0)
    val token=WriterToken(owner.identity,WriterGeneration(uuid()),shard)
    val placement=f.selection.placement
    def staged[A](gate: PostgresFilePlacement.Gate=f.gate)(work: => A): A = placement.staging(token,gate)(work)
    def put(c: Connection): Unit = {
      placement.reserve(c,owner,token,prefix)
      placement.name(c,owner,0,placement.prepare(token,data))
    }
  }
  private def picked(f: FileIntegration,number: Long): ObjectId = {
    val fixed=id(number)
    f.bytes.chooseId=_ => Some(fixed)
    fixed
  }
  private def inventory(c: Connection,key: ObjectId): Option[Boolean] = Sql.one(c,
    "SELECT tail IS NOT NULL FROM ch_file_objects WHERE object_id=decode(?,'hex')",key.hex)(_.getBoolean(1))
  private def reservationOwner(c: Connection,key: ObjectId): Option[(RootBinding,ExtentOwner,WriterGeneration)] = Sql.one(c,
    """SELECT reservation_binding,reservation_source,reservation_scope,reservation_owner,reservation_file,generation
       FROM ch_file_objects WHERE object_id=decode(?,'hex') AND tail IS NULL""",key.hex)(r => (
      RootBinding.decode(r.getBytes(1)),ExtentOwner(OwnerIdentity(r.getObject(2,classOf[UUID]),OwnerScope.valueOf(r.getString(3)),
        r.getObject(4,classOf[UUID])),r.getInt(5)),WriterGeneration(r.getObject(6,classOf[UUID]))))
  private def waitFor(check: => Boolean): Unit = {
    val until=System.nanoTime()+UploadHooks.patience.toNanos
    var seen=check
    while(!seen && System.nanoTime()<until) { Thread.`yield`(); seen=check }
    assert(seen)
  }

  test("generation refusal creates neither a shard nor an object reservation") { fileIntegration { f =>
    val w=new Write(f)
    f.bytes.chooseId=_ => throw stopped
    intercept[ByteFailure.Io](w.staged()(f.db.transaction(w.put)))
    assert(!Files.exists(DiskByteFixture.finalPath(f.diskPath,id(1)).getParent))
    assertEquals(f.reserved,Set.empty[ObjectId])
  }}

  for ((step,want) <- Vector(InstallStep.Write -> (false,true),InstallStep.Inode -> (false,true),
      InstallStep.BeforeLink -> (false,true),InstallStep.AfterLink -> (true,true),InstallStep.ShardForce -> (true,false),
      InstallStep.ObjectsForce -> (true,false),InstallStep.RootForce -> (true,false))) {
    test(s"interruption at $step leaves the observed names covered by one committed reservation") {
      var stop: () => Unit=() => ()
      fileIntegrationWithStops(Fixtures.databaseLimits)(at => if(at==step) stop()) { f =>
        val fixed=picked(f,2)
        val w=new Write(f)
        stop=() => {
          assertEquals(f.names(fixed),want)
          if(want==(true,true)) {
            val dest=DiskByteFixture.finalPath(f.diskPath,fixed)
            assert(Files.isSameFile(dest,dest.resolveSibling(FileLayout.temporaryName(fixed))))
          }
          f.connection { c =>
            assertEquals(reservationOwner(c,fixed),Some((f.root,w.owner,w.token.generation)))
            assertEquals(Sql.one(c,"SELECT 1 FROM ch_file_objects WHERE object_id=decode(?,'hex') FOR UPDATE SKIP LOCKED",
              fixed.hex)(_ => true),None)
          }
          throw stopped
        }
        intercept[ByteFailure.Io](w.staged()(f.db.transaction(w.put)))
        assertEquals(f.reserved,Set(fixed))
        assertEquals(f.names(fixed),want)
        assertEquals(f.db.transaction(c => PostgresFileRows.source(c,w.prefix.source,false)),None)
      }
    }
  }

  for (temp <- List(false,true); foreignLink <- List(false,true)) {
    test(s"a pre-existing ${if(temp) "temporary" else "final"} ${if(foreignLink) "symlink" else "entry"} is never reserved") {
      fileIntegration { f =>
        val key=picked(f,3)
        val dest=DiskByteFixture.finalPath(f.diskPath,key)
        Files.createDirectory(dest.getParent,PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")))
        val existing=if(temp) dest.resolveSibling(FileLayout.temporaryName(key)) else dest
        val sentinel=Files.write(f.diskPath.resolve("sentinel"),bytes)
        if(foreignLink) Files.createSymbolicLink(existing,sentinel) else Files.write(existing,bytes)
        val w=new Write(f)
        assertEquals(intercept[ByteFailure.Collision](w.staged()(f.db.transaction(w.put))).id,key)
        assertEquals(f.db.transaction(inventory(_,key)),None)
        assertEquals(f.names(key),(!temp,temp))
        assertEquals(Files.readAllBytes(existing).toVector,bytes.toVector)
        assertEquals(Files.isSymbolicLink(existing),foreignLink)
      }
    }
  }

  test("a confined probe that cannot open the expected shard does not create an object row") { fileIntegration { f =>
    val key=picked(f,4)
    val dir=DiskByteFixture.finalPath(f.diskPath,key).getParent
    Files.write(dir,bytes)
    val w=new Write(f)
    intercept[ByteFailure.Binding](w.staged()(f.db.transaction(w.put)))
    assertEquals(Files.readAllBytes(dir).toVector,bytes.toVector)
    assertEquals(f.db.transaction(inventory(_,key)),None)
  }}

  for (commits <- List(true,false)) {
    test(s"an interrupted autocommit statement reply (committed=$commits) creates no file and discards the session") {
      fileIntegration { f => f.controlledGate { (gate,stops) =>
        val key=picked(f,5)
        val w=new Write(f)
        if(!commits) f.db.transaction(c => Sql.exec(c,"""ALTER TABLE ch_file_objects ADD CONSTRAINT test_reject_first_file CHECK (
          reservation_file IS NULL OR reservation_file<>0)"""))
        var lostPid=0
        stops.aroundUpdate(reservation) { (c,execute) =>
          lostPid=placementPid(c)
          assert(c.getAutoCommit)
          assertEquals(Sql.one(c,"SHOW synchronous_commit")(_.getString(1)),Some("on"))
          assertEquals(f.names(key),(false,false))
          if(commits) assertEquals(execute(),1)
          else assertEquals(intercept[SQLException](execute()).getSQLState,"23514")
          // No connection-error SQLSTATE: the gate itself, not the pool's SQLSTATE classifier, must discard it.
          throw new SQLException("fixture withheld the statement reply")
        }
        intercept[StorageFailure](w.staged(gate)(f.db.transaction(w.put)))
        assert(stops.aborted.contains(lostPid))
        assertEquals(f.names(key),(false,false))
        assertEquals(f.db.transaction(inventory(_,key)),Option.when(commits)(false))
        if(!commits) f.db.transaction(c => Sql.exec(c,"ALTER TABLE ch_file_objects DROP CONSTRAINT test_reject_first_file"))
        val next=picked(f,6)
        stops.aroundUpdate(reservation) { (c,execute) =>
          assertNotEquals(placementPid(c),lostPid)
          execute()
        }
        w.staged(gate)(f.db.transaction(w.put))
        assertEquals(f.names(next),(true,false))
        assertEquals(f.db.transaction(inventory(_,next)),Some(true))
      }}
    }
  }

  test("a confirmed gate reservation precedes the archive lock and installation") { fileIntegration { f =>
    f.controlledGate { (gate,gateStops) => f.controlled { (archive,archiveStops) =>
      val key=picked(f,11)
      val w=new Write(f)
      def walSyncs(c: Connection): Long = Sql.one(c,"""SELECT coalesce(sum(fsyncs),0)
        FROM pg_stat_get_backend_io(pg_backend_pid()) WHERE object='wal'""")(_.getLong(1)).get
      var gateSyncs=0L
      var lockedAt=0L
      var gatePid=0
      gateStops.aroundUpdate(reservation) { (c,execute) =>
        gatePid=placementPid(c)
        assertEquals(f.names(key),(false,false))
        assertEquals(f.connection(inventory(_,key)),None)
        val before=walSyncs(c)
        val inserted=execute()
        Sql.exec(c,"SELECT pg_stat_force_next_flush()")
        gateSyncs=walSyncs(c)-before
        assertEquals(f.connection(reservationOwner(_,key)),Some((f.root,w.owner,w.token.generation)))
        assertEquals(f.names(key),(false,false))
        inserted
      }
      archiveStops.afterSql(rowLock) { c =>
        lockedAt=System.nanoTime()
        assertNotEquals(placementPid(c),gatePid)
        assertEquals(f.names(key),(false,false))
      }
      w.staged(gate) { archive.transaction { c =>
        val before=walSyncs(c)
        w.put(c)
        archiveStops.onCommit { physical =>
          physical.commit()
          val millis=(System.nanoTime()-lockedAt)/1e6
          Sql.exec(physical,"SELECT pg_stat_force_next_flush()")
          physical.commit()
          println(s"PUT-MEASURE gate WAL syncs=$gateSyncs archive WAL syncs=${walSyncs(physical)-before} lock-through-commit-ms=$millis")
        }
      }}
      assertEquals(f.connection(inventory(_,key)),Some(true))
      assertEquals(f.names(key),(true,false))
      assertEquals(f.bytes.read(key,0,bytes.length).toVector,bytes.toVector)
    }}
  }}

  for (field <- List("reservation_file=1","first_observed_at=clock_timestamp()")) {
    test(s"a reservation with a different ${if(field.startsWith("reservation")) "file identity" else "form"} cannot start installation") {
      fileIntegration { f => f.controlledGate { (gate,stops) =>
        val key=picked(f,7)
        val w=new Write(f)
        stops.aroundUpdate(reservation) { (_,execute) =>
          val count=execute()
          f.connection(c => assertEquals(Sql.exec(c,s"UPDATE ch_file_objects SET $field WHERE object_id=decode(?,'hex')",key.hex),1))
          count
        }
        intercept[ByteFailure.Busy](w.staged(gate)(f.db.transaction(w.put)))
        assertEquals(f.names(key),(false,false))
        assertEquals(f.db.transaction(inventory(_,key)),Some(false))
      }}
    }
  }

  test("a stopped row-lock reply and a missed conditional name cannot publish") { fileIntegration { f =>
    f.controlled { (archive,stops) =>
      val key=picked(f,8)
      val w=new Write(f)
      stops.afterSql(rowLock) { _ =>
        assertEquals(f.names(key),(false,false))
        assertEquals(f.reserved,Set(key))
        throw stopped
      }
      intercept[ByteFailure.Io](w.staged()(archive.transaction(w.put)))
      assertEquals(f.names(key),(false,false))
      val next=picked(f,9)
      stops.aroundUpdate(name) { (c,execute) =>
        assertEquals(f.names(next),(true,false))
        assertEquals(Sql.exec(c,"UPDATE ch_file_objects SET first_observed_at=clock_timestamp() WHERE object_id=decode(?,'hex')",next.hex),1)
        execute()
      }
      intercept[ByteFailure.Busy](w.staged()(archive.transaction(w.put)))
      assertEquals(f.reserved,Set(key,next))
      assertEquals(f.named,Set.empty[ObjectId])
    }
  }}

  test("the actionable page includes the three unnamed work forms, but no named or acknowledged IDs") { fileIntegration { f =>
    val key=picked(f,29)
    val w=new Write(f)
    w.staged()(f.db.transaction(w.put))
    val query="""SELECT object_id FROM ch_file_objects WHERE tail IS NULL AND NOT erased AND
      object_id>decode(?,'hex') ORDER BY object_id LIMIT 32"""
    val lower=ObjectId(0L,0L).hex
    def page(c: Connection): List[ObjectId] = Sql.rows(c,query,lower)(r => ObjectId.fromBytes(r.getBytes(1)))
    def plan(c: Connection,label: String): Unit = {
      Sql.exec(c,"ANALYZE ch_file_objects")
      val lines=Sql.rows(c,"EXPLAIN (ANALYZE,BUFFERS,COSTS OFF) "+query,lower)(_.getString(1))
      println(s"UNNAMED PAGE $label: "+lines.mkString(" | "))
    }
    f.db.transaction { c =>
      // Synthetic named inventory for the planner, beside the real readable object.
      Sql.exec(c,"""INSERT INTO ch_file_objects(object_id,tail,generation,start_offset,length,sha256,proof,seal)
        SELECT decode(lpad(to_hex(n),32,'0'),'hex'),tail,generation,n*length,length,sha256,proof,seal
        FROM ch_file_objects CROSS JOIN generate_series(1,10000) n WHERE object_id=decode(?,'hex')""",key.hex)
      assertEquals(page(c),Nil)
      plan(c,"zero unnamed among 10001 named")
    }
    def refuses(sql: String): Unit =
      assertEquals(intercept[StorageFailure](f.db.transaction(c => Sql.exec(c,sql))).state,Some("23514"))
    refuses("UPDATE ch_file_objects SET proof=NULL")
    val next=picked(f,30)
    val abandoned=new Write(f)
    f.bytes.afterPrepare=_ => throw stopped
    intercept[ByteFailure.Io](abandoned.staged()(f.db.transaction(abandoned.put)))
    refuses("UPDATE ch_file_objects SET ticket=gen_random_uuid() WHERE tail IS NULL")
    refuses("UPDATE ch_file_objects SET reservation_scope=NULL WHERE tail IS NULL")
    f.db.transaction { c =>
      Sql.exec(c,"""INSERT INTO ch_file_objects(object_id,generation,reservation_binding,reservation_source,
        reservation_scope,reservation_owner,reservation_file,first_observed_at,ticket,erased)
        SELECT decode(lpad(to_hex(n),32,'0'),'hex'),generation,reservation_binding,reservation_source,
          reservation_scope,reservation_owner,reservation_file,
          CASE WHEN n%4<>0 THEN clock_timestamp() END,CASE WHEN n%4>=2 THEN gen_random_uuid() END,n%4=3
        FROM ch_file_objects CROSS JOIN generate_series(10001,20000) n WHERE object_id=decode(?,'hex')""",next.hex)
      assertEquals(page(c), (10001L to 20000L).filter(_%4!=3).take(32).map(n => ObjectId(0L,n)).toList)
      (10001L to 10004L).foreach(n => assertEquals(PostgresFileRows.objectById(c,ObjectId(0L,n)),None))
      plan(c,"7501 actionable among 10001 unnamed")
    }
    assertEquals(f.bytes.read(key,0,bytes.length).toVector,bytes.toVector)
  }}

  test("a unique-key conflict fences two writers that concurrently probed absence") { fileIntegration { f =>
    f.controlledGate { (firstGate,firstStop) => f.controlledGate { (secondGate,secondStop) => f.connection { blocker =>
      val key=picked(f,33)
      val first=new Write(f)
      val second=new Write(f)
      val barrier=99811
      f.db.transaction { c =>
        Sql.exec(c,s"""CREATE FUNCTION test_file_insert() RETURNS trigger LANGUAGE plpgsql AS $$$$ BEGIN
          IF NEW.reservation_source='${first.prefix.source}' THEN PERFORM pg_advisory_xact_lock($barrier); END IF;
          RETURN NULL; END $$$$""")
        Sql.exec(c,"""CREATE CONSTRAINT TRIGGER test_file_insert AFTER INSERT ON ch_file_objects
          DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION test_file_insert()""")
      }
      def blockedBy(waiter: Int,holder: Int): Boolean = waiter!=0 && f.db.transaction(c =>
        Sql.one(c,"SELECT ?=ANY(pg_blocking_pids(?))",holder,waiter)(_.getBoolean(1)).get)
      val firstPid=new AtomicInteger()
      val secondPid=new AtomicInteger()
      firstStop.aroundUpdate(reservation) { (c,execute) => firstPid.set(placementPid(c)); execute() }
      secondStop.aroundUpdate(reservation) { (c,execute) => secondPid.set(placementPid(c)); execute() }
      val barrierPid=placementPid(blocker)
      Sql.exec(blocker,"SELECT pg_advisory_lock(?)",barrier)
      val (_,winner)=UploadHooks.started("first contender's autocommit is unresolved") {
        first.staged(firstGate)(f.db.transaction(first.put))
      }
      val loser=try {
        waitFor(blockedBy(firstPid.get(),barrierPid))
        assertEquals(f.names(key),(false,false))
        val (_,result)=UploadHooks.started("second contender at the unique key") {
          intercept[ByteFailure.Collision](second.staged(secondGate)(f.db.transaction(second.put))).id
        }
        waitFor(blockedBy(secondPid.get(),firstPid.get()))
        assertEquals(f.names(key),(false,false))
        result
      } finally Sql.exec(blocker,"SELECT pg_advisory_unlock(?)",barrier)
      UploadHooks.outcome(winner)
      assertEquals(UploadHooks.outcome(loser),key)
      assertEquals(f.names(key),(true,false))
      assertEquals(f.bytes.read(key,0,bytes.length).toVector,bytes.toVector)
      assertEquals(f.named,Set(key))
      assertEquals(f.db.transaction(c => PostgresFileRows.source(c,second.prefix.source,false)),None)
    }}}
  }}

  test("the gate's reservation times out while a peer still owns the uncommitted key") { fileIntegration { f =>
    val lockBound=2.seconds
    f.controlledGateWith(f.config.databaseLimits.copy(lockTimeout=lockBound)) { (gate,stops) => f.connection { peer =>
      val snapshot=Fixtures.snapshot()
      val standing=new Write(f)
      var selected=Option.empty[ObjectId]
      var insertFailure=Option.empty[(String,Long)]
      f.bytes.chooseId=shard => {
        val key=ObjectId(shard.value.toLong << 56,36L)
        selected=Some(key)
        Some(key)
      }
      peer.setAutoCommit(false)
      try {
        stops.aroundUpdate(reservation) { (_,execute) =>
          val key=selected.get
          assertEquals(PostgresFileRows.reserveObject(peer,f.root,standing.owner,standing.token.copy(shard=key.shard),key),1)
          // This connection does not settle until after the real gate statement has returned and we have
          // checked the archive outcome. A committed duplicate would not exercise the server timeout.
          val started=System.nanoTime()
          try execute() catch {
            case e: SQLException => insertFailure=Some((e.getSQLState,System.nanoTime()-started)); throw e
          }
        }
        val error=intercept[StorageFailure](f.archive(writerGate=gate).ingest("a",snapshot))
        val key=selected.get
        assertEquals((error.failureClass,error.state),(StorageFailureClass.LockTimeout,Some("55P03")))
        val (state,elapsed)=insertFailure.get
        assertEquals(state,"55P03")
        assert(elapsed>=lockBound.toNanos)
        assertEquals(reservationOwner(peer,key),Some((f.root,standing.owner,standing.token.generation)))
        assertEquals(f.db.transaction(inventory(_,key)),None)
        assertEquals(f.names(key),(false,false))
        assert(f.hidden(snapshot.source))
        val put=f.bytes.operations.collectFirst { case p: ObservedImmutableBytes.Operation.Put => p }.get
        assert(f.notPublished(put.token.owner.source))
      } finally peer.rollback()
    }}
  }}

  test("an acknowledged named ID stays fenced after both files are absent") { fileIntegration { f =>
    val key=picked(f,35)
    val w=new Write(f)
    w.staged()(f.db.transaction(w.put))
    f.db.transaction(c => w.placement.retire(c,w.owner))
    val units=new PostgresFilePlacement.EraseUnits {
      def gate: PostgresFilePlacement.Gate = f.gate
      def read[A](work: Connection => A): A = f.db.transaction(work)
      def write[A](step: PostgresFilePlacement.EraseUnit)(work: Connection => A): A = f.db.transaction(work)
    }
    assertEquals(w.placement.reclaim(units,key,Some(w.token.generation)),PostgresFilePlacement.ReclaimResult.Erased)
    val before=f.db.transaction(c => PostgresFileRows.objectById(c,key).map((_,row) => (row.ticket,row.erased)))
    assert(before.exists((ticket,erased) => ticket.nonEmpty && erased))
    val next=new Write(f)
    assertEquals(intercept[ByteFailure.Collision](next.staged()(f.db.transaction(next.put))).id,key)
    assertEquals(f.names(key),(false,false))
    assertEquals(f.db.transaction(c => PostgresFileRows.objectById(c,key).map((_,row) => (row.ticket,row.erased))),before)
  }}

  test("a committed ID in a second file is refused even while this archive transaction owns its row") { fileIntegration { f =>
    val key=picked(f,34)
    val w=new Write(f)
    val second=w.prefix.copy(fileIndex=1)
    val owner=w.owner.copy(fileIndex=1)
    val failed=intercept[ByteFailure.Collision] { w.staged() { f.db.transaction { c =>
      w.put(c)
      // Remove only the test writer's own installed name out of band to reach the SQL collision check.
      Files.delete(DiskByteFixture.finalPath(f.diskPath,key))
      w.placement.reserve(c,owner,w.token,second)
      w.placement.name(c,owner,0,w.placement.prepare(w.token,data))
    }}}
    assertEquals(failed.id,key)
    assertEquals(f.names(key),(false,false))
    assertEquals(f.reserved,Set(key))
    assertEquals(f.db.transaction(reservationOwner(_,key)),Some((f.root,w.owner,w.token.generation)))
  }}

  for (commits <- List(true,false)) {
    test(s"a real unresolved server COMMIT (commits=$commits) still owns the row after both guards release") {
      fileIntegration { f => f.connection { blocker => f.connection { archive =>
        val key=picked(f,10)
        val w=new Write(f)
        val barrier=99812
        val verdict=if(commits) "" else "RAISE EXCEPTION USING ERRCODE='23514';"
        f.db.transaction { c =>
          Sql.exec(c,s"""CREATE FUNCTION test_file_commit() RETURNS trigger LANGUAGE plpgsql AS $$$$ BEGIN
            PERFORM pg_advisory_xact_lock($barrier); $verdict RETURN NULL; END $$$$""")
          Sql.exec(c,"""CREATE CONSTRAINT TRIGGER test_file_commit AFTER UPDATE ON ch_file_objects
            DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION test_file_commit()""")
        }
        val blockerPid=placementPid(blocker)
        val archivePid=placementPid(archive)
        Sql.exec(blocker,"SELECT pg_advisory_lock(?)",barrier)
        archive.setAutoCommit(false)
        var commit=Option.empty[() => Either[String,Unit]]
        try {
          w.staged() {
            w.put(archive)
            val (_,result)=UploadHooks.started("unresolved server commit") {
              try { archive.commit(); Right(()) } catch { case e: SQLException => Left(e.getSQLState) }
            }
            commit=Some(() => UploadHooks.outcome(result))
            waitFor(f.db.transaction(c => Sql.one(c,"""SELECT EXISTS(SELECT 1 FROM pg_stat_activity
              WHERE pid=? AND query='COMMIT' AND ?=ANY(pg_blocking_pids(pid)))""",archivePid,blockerPid)(_.getBoolean(1)).get))
          }
          // The same scope a peer would need for erasure is open, but even a lock by exact key gets nothing.
          val locked=f.gate.tryReclaim(shard) { f.bytes.tryReclaim(shard) { f.connection { c =>
            assertEquals(inventory(c,key),Some(false))
            Sql.one(c,"SELECT 1 FROM ch_file_objects WHERE object_id=decode(?,'hex') FOR UPDATE SKIP LOCKED",key.hex)(_ => true)
          }}}
          assertEquals(locked,Some(Some(None)))
          assertEquals(f.names(key),(true,false))
        } finally {
          Sql.exec(blocker,"SELECT pg_advisory_unlock(?)",barrier)
          commit.foreach(finish => assertEquals(finish(),if(commits) Right(()) else Left("23514")))
        }
        assertEquals(f.connection(c => Sql.one(c,"""SELECT tail IS NOT NULL FROM ch_file_objects
          WHERE object_id=decode(?,'hex') FOR UPDATE SKIP LOCKED""",key.hex)(_.getBoolean(1))),Some(commits))
      }}}
    }
  }
}
