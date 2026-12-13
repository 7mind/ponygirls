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

  private def bound(testBody: (PostgresTransferFenceFixture.Fixture, RootBinding, PostgresTransferFence) => Unit): Unit = owned { f =>
    f.db.initialize()
    val archive = run(current(f.db).standing).asInstanceOf[SourceStanding.Active].archive
    DiskByteFixture.unbound { root =>
      val b = root.reserve(archive)
      root.adopt(b)
      Using.resource(root.openExclusive(b)) { _ => testBody(f,b,current(f.db,stored.copy(placement=Placement.Files(b)))) }
    }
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
        export fence.{freeze,standing,beginCancel,thaw,retire}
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
          export unused.{exporting,preflight,reserve,journal,committed,commit,fill,verifyAt,complete}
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
        val failure = intercept[TransferFailure](run(fence.freeze(asked)))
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
        val c = java.sql.DriverManager.getConnection(url,props)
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
      bound { (f,b,normal) =>
        val placement = Placement.Files(b)
        def fence(db: Database) = current(db,stored.copy(placement=placement))
        val asked = request(placement)
        val negatives = new NegativeTable(f,asked.successor)
        val active = SourceStanding.Active(b.archive)
        val commits = cut == Cut.LostReply
        def interruptedFence[A](decision: PostgresTransferFence => IO[A]): Either[StorageFailure,A] =
          interrupted(f,cut)(db => run(decision(fence(db))))
        def blocked(): Unit = Using.resource(f.connection()) { c =>
          assertEquals(intercept[SQLException](Sql.exec(c,"DELETE FROM ch_model_minutes WHERE false")).getSQLState,PostgresTransferFence.GuardState)
        }
        def firstWrite(): Unit = f.db.transaction(c => Sql.exec(c,"DELETE FROM ch_model_minutes WHERE false"))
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
      bound { (f,b,normal) =>
        val placement = Placement.Files(b)
        val r = Reservation(run(normal.freeze(request(placement))),digest("sealed"))
        val retired = run(normal.retire(r,proof(r)))
        refuses(Refusal.SourceChanged)(normal.beginCancel(r.id))
        val claim = interrupted(f,cut)(db => run(current(db,stored.copy(placement=placement)).recordHandoff(b,retired)))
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
}
