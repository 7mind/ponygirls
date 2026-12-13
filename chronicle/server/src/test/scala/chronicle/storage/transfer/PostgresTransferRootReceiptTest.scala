package chronicle.storage.transfer

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import chronicle.{Fixtures as _, *}
import chronicle.storage.files.*
import chronicle.storage.transfer.Manifest.*
import java.sql.{Connection, SQLException}
import java.util.UUID
import scala.util.Using

final class PostgresTransferRootReceiptTest extends munit.FunSuite {
  import PostgresTransferFenceFixture.*
  private def run[A](io: IO[A]): A = io.unsafeRunSync()
  private def refuses(code: Refusal)(io: IO[?]): Unit = assertEquals(intercept[TransferFailure](run(io)).code,code)

  private def bound(testBody: (PostgresTransferFenceFixture.Fixture, RootBinding, PostgresTransferFence) => Unit): Unit =
    withDisk((f,b,fence,_) => testBody(f,b,fence))

  private def withDisk(testBody: (PostgresTransferFenceFixture.Fixture, RootBinding, PostgresTransferFence, DiskImmutableBytes) => Unit): Unit = owned { f =>
    f.db.initialize()
    val archive = run(current(f.db).standing).asInstanceOf[SourceStanding.Active].archive
    DiskByteFixture.unbound { root =>
      val b = root.reserve(archive)
      root.adopt(b)
      Using.resource(root.openExclusive(b)) { disk => testBody(f,b,current(f.db,stored.copy(placement=Placement.Files(b))),disk) }
    }
  }

  private def withPublished(testBody: (PostgresTransferFenceFixture.Fixture, RootBinding, PostgresTransferFence, () => Unit) => Unit): Unit =
    withDisk { (f,b,fence,disk) =>
      val place = new PostgresFilePlacement(b,disk)
      val prefix = LogicalView(uuid(),uuid(),0,0)
      val owner = ExtentOwner(OwnerIdentity(prefix.source,OwnerScope.Epoch,prefix.epoch),0)
      val token = WriterToken(owner.identity,WriterGeneration(uuid()),Shard(1))
      val payload = Array[Byte](10,42,99)
      Using.resource(new Database(f.config,f.db.profiles)) { sessions =>
        place.staging(token,new PostgresFilePlacement.Gate(sessions)) { f.db.transaction { c =>
          place.reserve(c,owner,token,prefix)
          place.name(c,owner,0,place.prepare(token,BoundedBlocks(payload.length,None,Iterator(payload))))
          place.publish(c,owner,token,payload.length)
        }}
      }
      def saved = f.db.transaction(c => Sql.rows(c,"SELECT encode(object_id,'hex'),to_jsonb(o)::text FROM ch_file_objects o")(r => r.getString(1) -> r.getString(2)))
      val prior = saved; assertEquals(prior.size,1)
      val id = ObjectId.fromHex(prior.head._1)
      testBody(f,b,fence,() => {
        assertEquals(saved,prior); assertEquals(disk.read(id,0,payload.length).toList,payload.toList)
        assertEquals(disk.candidates(id.shard,None,16).entries,Vector(Candidate.Final(id)))
      })
    }

  /** Independent target transaction, including Empty: D alone intentionally does not carry the C in its row. */
  private final class NegativeTable(f: PostgresTransferFenceFixture.Fixture, val target: TargetId) {
    private val table = s"${quote(f.outside)}.negatives"
    f.db.transaction(c => Sql.exec(c,s"""CREATE TABLE $table(id uuid PRIMARY KEY, header text NOT NULL,
      instance uuid NOT NULL, db text NOT NULL, backend text NOT NULL, cancel uuid NOT NULL, disable uuid NOT NULL)"""))
    private def find(c: Connection,id: FreezeId) = Sql.one(c,
      s"SELECT header,instance,db,backend,cancel,disable FROM $table WHERE id=?",id.value) { row =>
      val identity = TargetId(row.getObject(2,classOf[UUID]),row.getString(3),Backend.valueOf(row.getString(4)))
      (row.getString(1),row.getObject(5,classOf[UUID]),Disabled(id,identity,row.getObject(6,classOf[UUID])))
    }
    def disable(db: Database,cancel: Cancelling): Disabled = db.transaction { c =>
      Sql.exec(c,"SET LOCAL synchronous_commit TO on")
      val asked = cancel.frozen.request
      demand(asked.successor == target,Refusal.WrongReservation)
      val header = java.util.HexFormat.of().formatHex(Manifest.encodeHeader(cancel.frozen.header).toArray)
      Sql.exec(c,s"INSERT INTO $table VALUES (?,?,?,?,?,?,?) ON CONFLICT DO NOTHING",asked.id.value,header,
        target.instance,target.database,target.backend.toString,cancel.transition,uuid())
      val (saved,winning,d) = find(c,asked.id).get
      demand(header == saved && winning == cancel.transition && d.target == target,Refusal.WrongReservation)
      d
    }
    def standing(id: FreezeId): TargetStanding = f.db.transaction { c =>
      find(c,id).map(found => TargetStanding.Disabled(found._3)).getOrElse {
        val head = NativeHead(target,0,Vector(0.toByte))
        TargetStanding.Empty(RuntimeInventory(head,head,Vector(RuntimeObject.RequiredHead("fixture",1))))
      }
    }
  }

  test("Disabled from a different cancellation cannot be used to reclaim an unstamped root") {
    bound { (f,b,fence) =>
      val asked = request(Placement.Files(b))
      val frozen = run(fence.freeze(asked))
      val c = run(fence.beginCancel(asked.id))
      val negatives = new NegativeTable(f,asked.successor)
      assert(negatives.standing(asked.id).isInstanceOf[TargetStanding.Empty])
      val other = c.copy(transition=uuid())
      val d = negatives.disable(f.db,other)
      assertEquals(negatives.standing(asked.id),TargetStanding.Disabled(d))
      val source = new StoreRetirement {
        export fence.{freeze,standing,beginCancel,thaw,retire,terminalEvidence}
        // This source has no preparation directory: nothing to clean.
        def finishPreparation(decision: TransferTerminal): IO[Unit] = IO.unit
        def exporting[A](bounds: Bounds)(work: ExportView => IO[A]): IO[A] = IO.raiseError(new AssertionError("cancel exported source"))
      }
      val roots = new StoreRootTransfer {
        def exclusively[A](r: FreezeRequest)(work: RootTransferView => IO[A]): IO[A] = work(new RootTransferView {
          val root = b
          def requireUnchanged = IO.unit // bound() holds the adopted root for this entire case
          def reclaim(c: Cancelling,d: Disabled) = fence.recordReclaim(b,c,d)
          def handoff(r: Retirement) = IO.raiseError(new AssertionError("cancel handed off root"))
        })
      }
      run(Fixtures.memory(Fixtures.seed(),Fixtures.Options()).use { pair =>
        val unused = pair.target
        val target = new StoreImport {
          export unused.{exporting,preflight,reserve,journal,committed,commit,fill,verifyAt,complete,negativeDecision}
          def standing(id: Option[FreezeId]) = IO.blocking(negatives.standing(id.get))
          def disable(c: Cancelling) = IO.blocking(negatives.disable(f.db,c))
        }
        val runner = new StoreMigration(source,target,Some(roots),b.archive,asked,Bounds.Production,IO.pure(false),_ => IO.unit)
        IO(refuses(Refusal.WrongReservation)(runner.cancel))
      })
      assertEquals(run(fence.rootStanding),(SourceStanding.Cancelling(c),None))
      assertEquals(negatives.disable(f.db,other),d)
    }
  }

  test("a consistent but unissued reclaim cannot restore write admission") {
    bound { (f,b,fence) =>
      val frozen = run(fence.freeze(request(Placement.Files(b))))
      val c = run(fence.beginCancel(frozen.request.id))
      val d = new NegativeTable(f,c.frozen.request.successor).disable(f.db,c)
      refuses(Refusal.RootAuthority)(fence.thaw(c,d,Some(RootReclaim(b,c,d,uuid()))))
      Using.resource(f.connection()) { conn =>
        assertEquals(intercept[SQLException](Sql.exec(conn,"DELETE FROM ch_model_minutes WHERE false")).getSQLState,PostgresTransferFence.GuardState)
      }
    }
  }

  test("a committed unnamed obligation without any physical names still vetoes freeze") {
    bound { (f,b,fence) =>
      val hex = java.util.HexFormat.of().formatHex(b.encode)
      val asked = request(Placement.Files(b))
      val id = uuid().toString.replace("-", "")
      f.db.transaction(c => Sql.exec(c,"""INSERT INTO ch_file_objects(object_id,generation,reservation_binding,reservation_source,
        reservation_scope,reservation_owner,reservation_file) VALUES(decode(?,'hex'),?,decode(?,'hex'),?,'Epoch',?,0)""",id,uuid(),hex,uuid(),uuid()))
      val active = SourceStanding.Active(b.archive)
      def saved = f.db.transaction(c => Sql.rows(c,"SELECT to_jsonb(o)::text FROM ch_file_objects o")(_.getString(1)))
      def veto(): Unit = {
        val prior = saved
        refuses(Refusal.UnnamedErasePending)(fence.freeze(asked))
        assertEquals(run(fence.standing),active)
        assertEquals(saved,prior)
        f.db.transaction(c => Sql.exec(c,"DELETE FROM ch_model_minutes WHERE false"))
      }
      veto()
      f.db.transaction(c => Sql.exec(c,"UPDATE ch_file_objects SET first_observed_at=now()"))
      veto()
      f.db.transaction(c => Sql.exec(c,"UPDATE ch_file_objects SET ticket=gen_random_uuid()"))
      veto()
      f.db.transaction(c => Sql.exec(c,"UPDATE ch_file_objects SET erased=true"))
      val ack = saved
      val frozen = run(fence.freeze(asked)); assertEquals(run(fence.freeze(asked)),frozen)
      assertEquals(saved,ack)
    }
  }

  test("only Active upgrades and ledger-only re-entry preserves archive and content") {
    owned { f =>
      f.db.initialize()
      val marker = PostgresLifecycle.searchFillSchema._2
      val fence = current(f.db)
      val active = run(fence.standing)
      def change(sql: String): Unit = f.db.transaction(c => Sql.exec(c,sql))
      def lose(): Unit = f.db.transaction(c => Sql.exec(c,"DELETE FROM ch_schema_migrations WHERE version=?",marker))
      change("CREATE TABLE retained AS SELECT gen_random_uuid() AS value")
      def saved = f.db.transaction(c => Sql.one(c,"SELECT value FROM retained")(_.getObject(1,classOf[UUID])).get)
      val prior = saved
      lose(); change("ALTER TABLE ch_transfer_control DROP COLUMN root_receipt")
      refuses(Refusal.SourceLayout)(fence.standing)
      f.db.initialize(); assertEquals(run(fence.rootStanding),(active,None)); assertEquals(saved,prior)
      lose(); f.db.initialize(); assertEquals(run(fence.rootStanding),(active,None)); assertEquals(saved,prior)
      change("ALTER TABLE ch_transfer_control ALTER COLUMN root_receipt TYPE text USING root_receipt::text")
      refuses(Refusal.SourceLayout)(fence.standing)
      assertEquals(intercept[DomainError](f.db.initialize()).code,"transfer-source-layout")
      change("ALTER TABLE ch_transfer_control DROP COLUMN root_receipt")
      refuses(Refusal.SourceLayout)(fence.standing)
      assertEquals(intercept[DomainError](f.db.initialize()).code,"transfer-source-layout")
      lose(); f.db.initialize()
      val frozen = run(fence.freeze(request()))
      f.db.transaction { c =>
        Sql.exec(c,"ALTER TABLE ch_schema_migrations DISABLE TRIGGER ch_transfer_frozen")
        Sql.exec(c,"DELETE FROM ch_schema_migrations WHERE version=?",marker)
        Sql.exec(c,"ALTER TABLE ch_schema_migrations ENABLE ALWAYS TRIGGER ch_transfer_frozen")
        Sql.exec(c,"ALTER TABLE ch_transfer_control DROP COLUMN root_receipt")
      }
      assertEquals(intercept[DomainError](f.db.initialize()).code,"transfer-source-fenced")
      assertEquals(saved,prior)
    }
  }
  private enum Cut { case BeforeWrite, BeforeCommit, LostReply }

  /** A one-use cut on the fixture's connection. BeforeCommit has already submitted every statement;
    * LostReply performs the real commit, then closes the physical connection without returning its result. */
  private def interrupted[A](f: PostgresTransferFenceFixture.Fixture,cut: Cut)(write: Database => A): Either[StorageFailure,A] = {
    val fired = new java.util.concurrent.atomic.AtomicBoolean(false)
    val factory = new ponygirls.runtime.JdbcConnectionFactory {
      def open(url: String, props: java.util.Properties): Connection = {
        val options = new java.util.Properties
        options.putAll(props); options.setProperty("options",props.getProperty("options","")+" -c synchronous_commit=off")
        val c = java.sql.DriverManager.getConnection(url,options)
        java.lang.reflect.Proxy.newProxyInstance(classOf[Connection].getClassLoader,Array(classOf[Connection]),(_,m,args) => {
          val writing = m.getName == "prepareStatement" && args.headOption.exists(a =>
            List("CREATE TRIGGER", "DROP TRIGGER", "INSERT INTO", "UPDATE ONLY").exists(a.toString.startsWith))
          if (((cut == Cut.BeforeWrite && writing) || (cut != Cut.BeforeWrite && m.getName == "commit")) && fired.compareAndSet(false,true)) {
            assertEquals(Sql.one(c,"SHOW synchronous_commit")(_.getString(1)),Some("on"))
            if (cut == Cut.LostReply) c.commit()
            c.close()
            throw new SQLException("connection lost","08006")
          }
          try m.invoke(c,Option(args).getOrElse(Array.empty[Object])*) catch { case e: java.lang.reflect.InvocationTargetException => throw e.getCause }
        }).asInstanceOf[Connection]
      }
    }
    val result = Using.resource(Database.withFactory(f.config,f.db.profiles,factory))(db =>
      try Right(write(db)) catch { case e: StorageFailure => Left(e) })
    assert(fired.get(),s"$cut did not interrupt a database decision")
    result
  }

  for (cut <- Cut.values) {
    test(s"$cut: freeze, cancel, disable, reclaim and thaw survive independent reopen") {
      withPublished { (f,b,normal,survived) =>
        val placement = Placement.Files(b)
        def fence(db: Database) = current(db,stored.copy(placement=placement))
        val asked = request(placement)
        val negatives = new NegativeTable(f,asked.successor)
        val active = SourceStanding.Active(b.archive)
        val commits = cut == Cut.LostReply
        def interruptedFence[A](decision: PostgresTransferFence => IO[A]): Either[StorageFailure,A] = {
          val result = interrupted(f,cut)(db => run(decision(fence(db))))
          survived(); result
        }
        def blocked(): Unit = Using.resource(f.connection()) { c =>
          assertEquals(intercept[SQLException](Sql.exec(c,"DELETE FROM ch_model_minutes WHERE false")).getSQLState,PostgresTransferFence.GuardState)
        }
        def firstWrite(): Unit = {
          val group = uuid()
          val written = f.db.transaction(c => Sql.one(c,"""INSERT INTO ch_groups(id,owner,name)
            SELECT ?::uuid,id,'after thaw' FROM ch_users ORDER BY id LIMIT 1 RETURNING id""",group)(_.getObject(1,classOf[UUID])))
          assertEquals(written,Some(group))
        }
        assert(interruptedFence(_.freeze(asked)).isLeft)
        if (commits) blocked() else { assertEquals(run(normal.standing),active); firstWrite() }
        val frozen = run(normal.freeze(asked))
        assertEquals(run(normal.rootStanding),(SourceStanding.Frozen(frozen),None))
        assert(interruptedFence(_.beginCancel(asked.id)).isLeft)
        if (!commits) assertEquals(run(normal.standing),SourceStanding.Frozen(frozen))
        val cancel = run(normal.beginCancel(asked.id))
        blocked()
        assert(negatives.standing(asked.id).isInstanceOf[TargetStanding.Empty])
        assert(interrupted(f,cut)(negatives.disable(_,cancel)).isLeft)
        survived()
        val observed = negatives.standing(asked.id)
        val disabled = negatives.disable(f.db,cancel)
        if (commits) assertEquals(observed,TargetStanding.Disabled(disabled)) else assert(observed.isInstanceOf[TargetStanding.Empty])
        val claim = interruptedFence(_.recordReclaim(b,cancel,disabled))
        val beforeReplay = run(normal.rootStanding)
        val reclaim = run(normal.recordReclaim(b,cancel,disabled))
        if (commits) {
          assertEquals(claim,Right(reclaim))
          assertEquals(beforeReplay,(SourceStanding.Cancelling(cancel),Some(RootReceipt.Reclaim(reclaim))))
        } else { assert(claim.isLeft); assertEquals(beforeReplay,(SourceStanding.Cancelling(cancel),None)) }
        refuses(Refusal.RootAuthority)(normal.recordReclaim(b,cancel,disabled.copy(transition=uuid())))
        refuses(Refusal.RootAuthority)(normal.thaw(cancel,disabled,Some(reclaim.copy(transition=uuid()))))
        blocked()
        assert(interruptedFence(_.thaw(cancel,disabled,Some(reclaim))).isLeft)
        if (commits) { assertEquals(run(normal.rootStanding),(active,None)); firstWrite() } else blocked()
        assertEquals(run(normal.thaw(cancel,disabled,Some(reclaim))),active)
        assertEquals(run(normal.rootStanding),(active,None)); firstWrite()
        val later = run(normal.freeze(request(placement)))
        refuses(Refusal.SourceChanged)(normal.thaw(cancel,disabled,Some(reclaim)))
        assertEquals(run(normal.rootStanding),(SourceStanding.Frozen(later),None)); blocked()
      }
    }

    test(s"$cut: a retired source replays only the intent for its exact reservation and heads") {
      withPublished { (f,b,normal,survived) =>
        val placement = Placement.Files(b)
        val r = Reservation(run(normal.freeze(request(placement))),digest("sealed"))
        val retired = run(normal.retire(r,proof(r)))
        refuses(Refusal.SourceChanged)(normal.beginCancel(r.id))
        val claim = interrupted(f,cut)(db => run(current(db,stored.copy(placement=placement)).recordHandoff(b,retired)))
        survived()
        val prior = run(normal.rootStanding)
        val copied = run(normal.recordHandoff(b,retired))
        if (cut == Cut.LostReply) {
          assertEquals(claim,Right(copied)); assertEquals(prior,(SourceStanding.Retired(retired),Some(RootReceipt.Handoff(copied))))
        } else { assert(claim.isLeft); assertEquals(prior,(SourceStanding.Retired(retired),None)) }
        assertEquals(copied.retirement,retired)
        val v = retired.verified
        val other = r.copy(root=digest("other seal"))
        Vector(retired.copy(reservation=other,verified=proof(other)),retired.copy(verified=v.copy(readHead=v.readHead.copy(generation=7))),
          retired.copy(verified=v.copy(verifiedHead=v.verifiedHead.copy(token=Vector(3.toByte)))),retired.copy(transition=uuid())).foreach { changed =>
          refuses(Refusal.WrongRetirement)(normal.recordHandoff(b,changed))
        }
        refuses(Refusal.RootAuthority)(normal.recordHandoff(b.copy(nonce=uuid()),retired))
        assertEquals(run(normal.rootStanding),(SourceStanding.Retired(retired),Some(RootReceipt.Handoff(copied))))
      }
    }
  }
  test("retirement holding the decision locks excludes beginCancel before its CAS and after commit") {
    withPublished { (f,b,fence,survived) =>
      val placement = Placement.Files(b)
      val r = Reservation(run(fence.freeze(request(placement))),digest("sealed"))
      var contended = false
      val retired = observing(f) { (_,sql) =>
        if (sql.startsWith("UPDATE ONLY")) {
          refuses(Refusal.SourceBusy)(fence.beginCancel(r.id)); contended=true
        }
        sql
      }(db => run(current(db,stored.copy(placement=placement)).retire(r,proof(r))))
      assert(contended)
      refuses(Refusal.SourceChanged)(fence.beginCancel(r.id))
      assertEquals(run(fence.rootStanding),(SourceStanding.Retired(retired),None))
      val intent = run(fence.recordHandoff(b,retired))
      val raw = f.db.transaction(c => Sql.one(c,"SELECT root_receipt::text FROM ch_transfer_control")(_.getString(1)).get)
      f.db.transaction(c => Sql.exec(c,"UPDATE ch_transfer_control SET root_receipt=jsonb_set(root_receipt,'{handoff,transition}',to_jsonb(gen_random_uuid()))"))
      refuses(Refusal.SourceLayout)(fence.rootStanding)
      f.db.transaction(c => Sql.exec(c,"UPDATE ch_transfer_control SET root_receipt=?::jsonb",raw))
      assertEquals(run(fence.recordHandoff(b,retired)),intent); survived()
    }
  }

  test("receipt tag, phase, complete nested witnesses and canonical representation must agree on every read") {
    bound { (f,b,fence) =>
      val frozen = run(fence.freeze(request(Placement.Files(b))))
      val c = run(fence.beginCancel(frozen.request.id))
      val d = new NegativeTable(f,c.frozen.request.successor).disable(f.db,c)
      val q = run(fence.recordReclaim(b,c,d))
      def read = run(fence.rootStanding)
      val (standing,stored) = read
      val raw = f.db.transaction(c => Sql.one(c,"SELECT root_receipt::text FROM ch_transfer_control")(_.getString(1)).get)
      def broken(expression: String): Unit = {
        f.db.transaction(c => Sql.exec(c,s"UPDATE ch_transfer_control SET root_receipt=$expression"))
        refuses(Refusal.SourceLayout)(fence.rootStanding)
        refuses(Refusal.SourceLayout)(fence.thaw(c,d,Some(q)))
        f.db.transaction(c => Sql.exec(c,"UPDATE ch_transfer_control SET root_receipt=?::jsonb",raw))
        assertEquals(read,(standing,stored))
      }
      List("'null'::jsonb", "'[]'::jsonb", "jsonb_build_object('handoff',root_receipt->'reclaim')",
        "root_receipt || '{\"extra\":true}'::jsonb", "jsonb_set(root_receipt,'{reclaim,root,device}','false')",
        "jsonb_set(root_receipt,'{reclaim,root,nonce}',to_jsonb(gen_random_uuid()))",
        "jsonb_set(root_receipt,'{reclaim,cancelling,transition}',to_jsonb(gen_random_uuid()))",
        "jsonb_set(root_receipt,'{reclaim,disabled,target,database}','\"elsewhere\"')",
        "jsonb_set(root_receipt,'{reclaim,missing}', 'true')").foreach(broken)
      run(fence.thaw(c,d,Some(q)))
      f.db.transaction(c => Sql.exec(c,"UPDATE ch_transfer_control SET root_receipt=?::jsonb",raw))
      refuses(Refusal.SourceLayout)(fence.rootStanding)
      assertEquals(intercept[DomainError](f.db.initialize()).code,"transfer-source-layout")
    }
  }
  test("freeze never consumes private bytes, collectible tails or named tickets; readable prefixes stay readable") {
    owned { f =>
      f.db.initialize(); val active = run(current(f.db).standing).asInstanceOf[SourceStanding.Active]
      DiskByteFixture.unbound { root =>
        val b = root.reserve(active.archive); root.adopt(b)
        val placement = Placement.Files(b); val fence = current(f.db,stored.copy(placement=placement)); val asked = request(placement)
        Using.resource(root.openExclusive(b)) { disk =>
          val token = WriterToken(OwnerIdentity(uuid(),OwnerScope.Epoch,uuid()),WriterGeneration(uuid()),Shard(1))
          val data = Array[Byte](10,42,99)
          val o = disk.withStaging(token)(disk.put(token,BoundedBlocks(data.length,None,Iterator(data))))
          val s = token.owner.source; val epoch = token.owner.scopeId; val tail = uuid()
          def update(sql: String,args: Sql.Param*): Unit = f.db.transaction(c => Sql.exec(c,sql,args*))
          update("INSERT INTO ch_file_sources(source,binding) VALUES (?,decode(?,'hex'))",s,java.util.HexFormat.of().formatHex(b.encode))
          update("INSERT INTO ch_file_epochs(source,epoch,file_index) VALUES (?,?,0)",s,epoch)
          update("INSERT INTO ch_file_generations VALUES (?,'Epoch',?,0,?,?)",s,epoch,token.generation.value,token.shard.value)
          update("INSERT INTO ch_file_tails VALUES (?,?,?,0,'Epoch',?,?,0,0,0,'private')",tail,s,epoch,epoch,token.generation.value)
          def metadata = f.db.transaction(c => Vector("ch_file_sources","ch_file_tails","ch_file_objects").flatMap(t =>
            Sql.rows(c,s"SELECT to_jsonb(o)::text FROM $t o")(_.getString(1))))
          def veto(code: Refusal): Unit = {
            val prior = metadata
            refuses(code)(fence.freeze(asked)); assertEquals(run(fence.standing),active)
            assertEquals(metadata,prior); assertEquals(disk.read(o.id,0,data.length).toList,data.toList)
            f.db.transaction(c => Sql.exec(c,"DELETE FROM ch_model_minutes WHERE false"))
          }
          veto(Refusal.PrivateFileTail) // even an empty, orphaned slot
          update("UPDATE ch_file_tails SET frontier=?,state='retired'",o.length)
          update("""INSERT INTO ch_file_objects(object_id,tail,generation,start_offset,length,sha256,proof,seal)
            VALUES(decode(?,'hex'),?,?,0,?,decode(?,'hex'),decode(?,'hex'),decode(?,'hex'))""",
            o.id.hex,tail,token.generation.value,o.length,o.sha256.hex,o.sha256.hex,digest("metadata").hex)
          veto(Refusal.RetiredFileRange)
          update("UPDATE ch_file_tails SET state='published'")
          update("INSERT INTO ch_file_segments VALUES (?,?,0,0,?,?)",s,epoch,o.length,tail)
          update("UPDATE ch_file_epochs SET published=true,frontier=?",o.length)
          update("UPDATE ch_file_sources SET retired=true")
          veto(Refusal.RetiredFileRange) // the tail itself never entered state 'retired'
          update("UPDATE ch_file_sources SET retired=false")
          update("UPDATE ch_file_objects SET ticket=gen_random_uuid()") // inconsistent named ticket still vetoes
          veto(Refusal.NamedErasePending)
          update("UPDATE ch_file_objects SET ticket=NULL")
          val saved = metadata
          val frozen = run(fence.freeze(asked)); assertEquals(run(fence.freeze(asked)),frozen)
          assertEquals(metadata,saved); assertEquals(disk.read(o.id,0,data.length).toList,data.toList)
        }
      }
    }
  }
  test("a server-side pending commit outlives the writer's root scope but not the freeze exclusion") {
    owned { f =>
      f.db.initialize(); val active = run(current(f.db).standing).asInstanceOf[SourceStanding.Active]
      DiskByteFixture.unbound { root =>
        val b = root.reserve(active.archive); root.adopt(b)
        val placement = Placement.Files(b); val fence = current(f.db,stored.copy(placement=placement)); val asked = request(placement)
        // A deferred trigger puts the server inside COMMIT (not merely paused client-side before sending it).
        val key = uuid().getLeastSignificantBits
        val entered = ~key
        f.db.transaction { c =>
          Sql.exec(c,s"""CREATE FUNCTION delay_commit() RETURNS trigger LANGUAGE plpgsql AS $$$$ BEGIN
            PERFORM pg_advisory_xact_lock($entered);
            WHILE NOT pg_try_advisory_xact_lock($key) LOOP PERFORM pg_sleep(0.005); END LOOP;
            RETURN NEW; END $$$$""")
          Sql.exec(c,"CREATE CONSTRAINT TRIGGER delay_commit AFTER INSERT ON ch_file_objects DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION delay_commit()")
        }
        Using.resources(f.connection(),f.connection()) { (blocker,writer) =>
          Sql.exec(blocker,"SELECT pg_advisory_lock(?)",key)
          writer.setAutoCommit(false)
          val pending = Using.resource(root.open(b)) { _ =>
            Sql.exec(writer,"""INSERT INTO ch_file_objects(object_id,generation,reservation_binding,reservation_source,
              reservation_scope,reservation_owner,reservation_file) VALUES(uuid_send(gen_random_uuid()),?,decode(?,'hex'),?,'Epoch',?,0)""",
              uuid(),java.util.HexFormat.of().formatHex(b.encode),uuid(),uuid())
            val commit = new java.util.concurrent.FutureTask[Unit](() => writer.commit()); Thread.ofPlatform().daemon().start(commit)
            // The marker is held exclusively by the deferred trigger. Wait on a test condition there,
            // not a heavyweight lock: a lock wait would itself abort this writer at the fixture lock deadline.
            def waiting = Sql.one(blocker,"SELECT NOT pg_try_advisory_xact_lock(?)",entered)(_.getBoolean(1)).get
            val until = System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(5)
            var stopped = waiting
            while (!stopped && !commit.isDone && System.nanoTime()<until) stopped=waiting
            assert(stopped,"server did not stop inside commit"); commit
          }
          Using.resource(root.openExclusive(b)) { _ =>
            try {
              refuses(Refusal.SourceBusy)(fence.freeze(asked)); assertEquals(run(fence.standing),active)
            } finally Sql.exec(blocker,"SELECT pg_advisory_unlock(?)",key)
            pending.get(5,java.util.concurrent.TimeUnit.SECONDS)
            refuses(Refusal.UnnamedErasePending)(fence.freeze(asked)); assertEquals(run(fence.standing),active)
          }
        }
      }
    }
  }
  /** Inspect submission on this pool only. A fixture may delay one page inside its actual statement deadline. */
  private def observing[A](f: PostgresTransferFenceFixture.Fixture)(inspect: (Connection,String) => String)(work: Database => A): A = {
    val factory = new ponygirls.runtime.JdbcConnectionFactory {
      def open(url: String, props: java.util.Properties): Connection = {
        val c = java.sql.DriverManager.getConnection(url,props)
        java.lang.reflect.Proxy.newProxyInstance(classOf[Connection].getClassLoader,Array(classOf[Connection]),(_,m,args) => {
          if (m.getName == "prepareStatement") args(0) = inspect(c,args(0).toString)
          try m.invoke(c,Option(args).getOrElse(Array.empty[Object])*) catch { case e: java.lang.reflect.InvocationTargetException => throw e.getCause }
        }).asInstanceOf[Connection]
      }
    }
    Using.resource(Database.withFactory(f.config,f.db.profiles,factory))(work)
  }

  test("the locked walk reaches the last candidate among disjoint retired and unclean histories") {
    bound { (f,b,normal) =>
      val count = 16384
      val hex = java.util.HexFormat.of().formatHex(b.encode)
      f.db.transaction { c =>
        Sql.exec(c,"""CREATE TEMP TABLE seed ON COMMIT DROP AS SELECT i,gen_random_uuid() AS source,gen_random_uuid() AS epoch,
          gen_random_uuid() AS generation,gen_random_uuid() AS tail,i%2=0 AS retired FROM generate_series(1,?) i""",count)
        for (start <- 1 to count by 512) {
          val rows = s" FROM seed WHERE i BETWEEN $start AND ${start+511}"
          Sql.exec(c,"INSERT INTO ch_file_sources SELECT source,decode(?,'hex'),retired"+rows,hex)
          Sql.exec(c,"INSERT INTO ch_file_epochs SELECT source,epoch,0,1,true"+rows)
          Sql.exec(c,"INSERT INTO ch_file_generations SELECT source,'Epoch',epoch,0,generation,0"+rows)
          Sql.exec(c,"INSERT INTO ch_file_tails SELECT tail,source,epoch,0,'Epoch',epoch,generation,0,1,retired::integer,'published'"+rows)
          Sql.exec(c,"INSERT INTO ch_file_segments SELECT source,epoch,0,0,1,tail"+rows)
          Sql.exec(c,"""INSERT INTO ch_file_objects(object_id,tail,generation,start_offset,length,sha256,proof,seal,ticket,erased)
            SELECT decode(md5(i::text),'hex'),tail,generation,0,1,decode(repeat('00',32),'hex'),
              decode(repeat('00',CASE WHEN retired THEN 0 ELSE 32 END),'hex'),decode(repeat('00',32),'hex'),
              CASE WHEN retired THEN gen_random_uuid() END,retired"""+rows)
          Sql.exec(c,"""INSERT INTO ch_file_objects(object_id,generation,reservation_binding,reservation_source,
            reservation_scope,reservation_owner,reservation_file,first_observed_at,ticket,erased)
            SELECT decode(md5((-i)::text),'hex'),generation,decode(?,'hex'),source,'Epoch',epoch,0,now(),gen_random_uuid(),true"""+rows,hex)
        }
      }
      val placement = Placement.Files(b); val asked = request(placement)
      val o = s"${quote(f.schema)}.${quote("ch_file_objects")}"; val t = s"${quote(f.schema)}.${quote("ch_file_tails")}"
      val src = s"${quote(f.schema)}.${quote("ch_file_sources")}"
      import PostgresTransferRootObligations.{objects,tails}
      val (lastObject,lastTail) = Using.resource(f.connection()) { c =>
        Seq(o,t,src).foreach(table => Sql.exec(c,s"VACUUM ANALYZE $table"))
        Sql.one(c,s"SELECT encode(object_id,'hex') FROM $o ORDER BY object_id DESC LIMIT 1")(_.getString(1)).get ->
          Sql.one(c,s"SELECT tail FROM $t ORDER BY tail DESC LIMIT 1")(_.getObject(1,classOf[UUID])).get
      }
      val queries = Vector(objects(o,hex,None),objects(o,hex,Some(lastObject)),tails(t,src,hex,None),tails(t,src,hex,Some(lastTail)))
      f.db.transaction { c =>
        Sql.exec(c,"SET LOCAL enable_seqscan=off"); Sql.exec(c,"SET LOCAL enable_bitmapscan=off"); Sql.exec(c,"SET LOCAL enable_sort=off")
        queries.foreach { q =>
          val plan = Sql.rows(c,"EXPLAIN (ANALYZE,BUFFERS,COSTS OFF) "+q.sql,q.args*)(_.getString(1))
          println(plan.mkString("\n"))
          assert(!plan.exists(_.contains("Seq Scan")),plan.mkString("\n"))
        }
      }
      val pageSql = queries.map(_.sql).toSet
      // Only a delayed answer to the ACTUAL object page, not another operation timing out before the walk.
      var cut = false
      observing(f) { (c,sql) =>
        if (!cut && pageSql(sql)) {
          cut = true
          Sql.exec(c,"SET LOCAL statement_timeout TO '50ms'")
          s"WITH page AS MATERIALIZED ($sql) SELECT p.* FROM page p CROSS JOIN pg_catalog.pg_sleep(0.5)"
        } else sql
      } { db => refuses(Refusal.SourceBusy)(current(db,stored.copy(placement=placement)).freeze(asked)) }
      assert(cut); assertEquals(run(normal.standing),SourceStanding.Active(b.archive))
      f.db.transaction(c => Sql.exec(c,"DELETE FROM ch_model_minutes WHERE false"))
      // A late key is pending even with only nonmatching rows on every preceding page.
      f.db.transaction(c => Sql.exec(c,"UPDATE ch_file_tails SET state='private' WHERE tail=?",lastTail))
      refuses(Refusal.PrivateFileTail)(normal.freeze(asked))
      f.db.transaction(c => Sql.exec(c,"UPDATE ch_file_tails SET state='published' WHERE tail=?",lastTail))
      val submits = scala.collection.mutable.ArrayBuffer.empty[(String,Long)]
      def trace[A](work: Database => A): A = observing(f) { (_,sql) => submits += sql -> System.nanoTime(); sql }(work)
      val frozen = trace(db => run(current(db,stored.copy(placement=placement)).freeze(asked)))
      val first = submits.indexWhere(_._1 == "SET LOCAL row_security TO off")
      val last = submits.lastIndexWhere(entry => pageSql(entry._1))
      assert(first >= 0 && last >= first && last+1 < submits.size)
      val pages = submits.count(entry => pageSql(entry._1))
      val ms = (submits(last+1)._2-submits(first)._2)/1000000.0
      val walked = 3L*count
      println(f"locked obligation check: $pages%d pages, ${last-first+1}%d statements, $walked%d driving rows, $count%d source point reads, $ms%.2f ms, ${ms*10000/walked}%.2f ms/10000 driving rows")
      val c = run(normal.beginCancel(frozen.request.id)); val d = new NegativeTable(f,c.frozen.request.successor).disable(f.db,c)
      val q = run(normal.recordReclaim(b,c,d)); run(normal.thaw(c,d,Some(q)))
      submits.clear(); trace(db => run(current(db).freeze(request())))
      assert(!submits.exists(entry => pageSql(entry._1)))
    }
  }
  test("a marked row cannot be returned as Active from a replaced receipt layout") {
    owned { f =>
      f.db.initialize(); val active = run(current(f.db).standing)
      var entered = false; var replaced = false
      observing(f) { (_,sql) =>
        if (!entered && sql.startsWith("SELECT singleton,archive,phase,witness")) {
          entered = true
          Using.resource(f.connection()) { ddl =>
            ddl.setAutoCommit(false)
            try {
              Sql.exec(ddl,"LOCK TABLE ONLY ch_transfer_control IN ACCESS EXCLUSIVE MODE NOWAIT")
              Sql.exec(ddl,"ALTER TABLE ch_transfer_control ALTER COLUMN root_receipt TYPE text USING root_receipt::text")
              ddl.commit(); replaced = true
            } catch { case e: SQLException if e.getSQLState == "55P03" => ddl.rollback() }
          }
        }
        sql
      } { db =>
        val observed = run(current(db).rootStanding.attempt)
        assert(entered)
        if (replaced) assertEquals(observed.left.toOption.collect { case e: TransferFailure => e.code },Some(Refusal.SourceLayout))
        else assertEquals(observed,Right((active,None)))
      }
    }
  }
  test("a nullable seek key is not proof of exhaustion after a full page of finished IDs") {
    bound { (f,b,fence) =>
      val hex = java.util.HexFormat.of().formatHex(b.encode)
      f.db.transaction { c =>
        Sql.exec(c,"ALTER TABLE ch_file_objects DROP CONSTRAINT ch_file_objects_pkey")
        Sql.exec(c,"ALTER TABLE ch_file_objects ALTER COLUMN object_id DROP NOT NULL")
        Sql.exec(c,"CREATE UNIQUE INDEX damaged_order ON ch_file_objects(object_id)")
        Sql.exec(c,"""INSERT INTO ch_file_objects(object_id,generation,reservation_binding,reservation_source,
          reservation_scope,reservation_owner,reservation_file,first_observed_at,ticket,erased)
          SELECT decode(md5(i::text),'hex'),gen_random_uuid(),decode(?,'hex'),gen_random_uuid(),
            'Epoch',gen_random_uuid(),0,now(),gen_random_uuid(),true FROM generate_series(1,128) i""",hex)
        Sql.exec(c,"""INSERT INTO ch_file_objects(object_id,generation,reservation_binding,reservation_source,
          reservation_scope,reservation_owner,reservation_file) VALUES(NULL,?,decode(?,'hex'),?,'Epoch',?,0)""",uuid(),hex,uuid(),uuid())
      }
      refuses(Refusal.SourceLayout)(fence.freeze(request(Placement.Files(b))))
      assertEquals(run(fence.rootStanding),(SourceStanding.Active(b.archive),None))
      f.db.transaction(c => assertEquals(Sql.exec(c,"UPDATE ch_file_objects SET object_id=uuid_send(gen_random_uuid()) WHERE object_id IS NULL"),1))
    }
  }

  test("the locked control relation must itself be a heap before consuming its receipt") {
    bound { (f,b,fence) =>
      val r = Reservation(run(fence.freeze(request(Placement.Files(b)))),digest("sealed"))
      val retired = run(fence.retire(r,proof(r)))
      val intent = run(fence.recordHandoff(b,retired))
      val table = s"${quote(f.schema)}.${quote("ch_transfer_control")}"
      var swapped = false
      observing(f) { (_,sql) =>
        if (!swapped && sql.startsWith(s"LOCK TABLE ONLY $table ")) {
          f.db.transaction { c =>
            Sql.exec(c,"ALTER TABLE ch_transfer_control RENAME TO saved_control")
            Sql.exec(c,"CREATE VIEW ch_transfer_control AS SELECT * FROM saved_control")
          }
          swapped = true
        }
        sql
      }(db => refuses(Refusal.SourceLayout)(current(db,stored.copy(placement=Placement.Files(b))).rootStanding))
      assert(swapped)
      f.db.transaction { c => Sql.exec(c,"DROP VIEW ch_transfer_control"); Sql.exec(c,"ALTER TABLE saved_control RENAME TO ch_transfer_control") }
      assertEquals(run(fence.rootStanding),(SourceStanding.Retired(retired),Some(RootReceipt.Handoff(intent))))
    }
  }
}
