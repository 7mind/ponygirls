package chronicle.storage.transfer

import cats.effect.{IO,Resource}
import cats.effect.unsafe.implicits.global
import chronicle.{Fixtures as _, *}
import chronicle.storage.files.*
import java.nio.file.{Files,LinkOption,Path}
import java.nio.file.attribute.BasicFileAttributes
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import scala.jdk.CollectionConverters.*
import scala.util.Using

final class PostgresSourceFileAdmissionTest extends munit.FunSuite {
  import PostgresTransferFenceFixture.{Fixture as FenceFixture,*}

  private val content = UploadFixtures.header(1) ++ UploadFixtures.pi("u1","s","user","question λ🐎",1)

  private final class Installed(val f: FenceFixture,val root: DiskByteFixture.Root,val pin: RootBinding,gate: PostgresFilePlacement.Gate) {
    val bindings = stored.copy(placement=Manifest.Placement.Files(pin))
    val fence = current(f.db,bindings)
    def enter(at: DiskByteFixture.Root,configured: PostgresTransferFence.Bindings): Resource[IO,PostgresFileWrites.External] =
      Resource.fromAutoCloseable(IO.blocking(at.open(pin))).map(new PostgresFileWrites.External(pin,_))
    def write(selection: PostgresFileWrites.External): Unit = {
      val archive = selection.archive(f.db,f.config,RevisionLayoutPolicy.Epochs,RawStream.Policy.production,logstage.IzLogger(),gate)
      val receipt = archive.ingest("a",UploadFixtures.request(UploadFixtures.source(),0,content))
      assertEquals(archive.raw("a",receipt.sessionId,Some(receipt.revision)).files.map(_.content).mkString,content.raw)
    }
    def offline(target: PostgresTransferRoot.Target): IO[PostgresTransferRoot] =
      PostgresTransferRoot.offline(root.location,pin,f.db,bindings,target)
  }

  private def run[A](io: IO[A]): A = io.unsafeRunSync()
  private def installed(body: Installed => Unit): Unit = owned { f =>
    f.db.initialize()
    val archive = run(current(f.db).standing).asInstanceOf[SourceStanding.Active].archive
    DiskByteFixture.unbound { root =>
      // Installation is separate from admission. Keep the reservation as the pin, not a read of the candidate marker.
      val pin = root.reserve(archive)
      root.adopt(pin)
      Using.resource(new Database(f.config,f.db.profiles)) { sessions =>
        body(new Installed(f,root,pin,new PostgresFilePlacement.Gate(sessions)))
      }
    }
  }

  private def entries(root: Path) = Using.resource(Files.walk(root)) { walk =>
    walk.iterator().asScala.map { path =>
      val a = Files.readAttributes(path,classOf[BasicFileAttributes],LinkOption.NOFOLLOW_LINKS)
      root.relativize(path) -> (a.fileKey(),Option.when(a.isRegularFile)(Files.readAllBytes(path).toVector))
    }.toMap
  }

  private def rows(f: FenceFixture) = f.db.transaction { c =>
    Sql.exec(c,"SET TRANSACTION ISOLATION LEVEL REPEATABLE READ, READ ONLY")
    Sql.rows(c,"""SELECT n.nspname,r.relname FROM pg_catalog.pg_class r JOIN pg_catalog.pg_namespace n ON n.oid=r.relnamespace
      WHERE n.nspname IN (?,?) AND r.relkind='r' ORDER BY 1,2""",f.schema,f.outside)(r => (r.getString(1),r.getString(2)))
      .map { (schema,table) =>
        val name = s"${quote(schema)}.${quote(table)}"
        name -> Sql.rows(c,s"SELECT to_jsonb(t)::text FROM ONLY $name t ORDER BY 1")(_.getString(1))
      }
  }

  private def refuses(a: Installed,at: DiskByteFixture.Root,b: PostgresTransferFence.Bindings): Unit = {
    val originals = Vector(a.root.path,at.path).distinct.map(p => p -> entries(p))
    val before = rows(a.f)
    val entered = new AtomicBoolean(false)
    val result = run(a.enter(at,b).use(selection => IO.blocking {
      entered.set(true)
      a.write(selection)
    }).attempt)
    assert(!entered.get(),"refused start delivered the placement to an ordinary writer")
    assertEquals(result.left.toOption.collect { case t: TransferFailure => t.code },Some(Refusal.RootAuthority))
    assertEquals(rows(a.f),before)
    originals.foreach { (path,expected) =>
      assertEquals(entries(path),expected)
      assert(!(0 to 255).exists(shard => Files.exists(path.resolve(FileLayout.shardLock(Shard(shard))),LinkOption.NOFOLLOW_LINKS)))
    }
  }

  test("an installed empty archive admits ordinary file ingest and excludes offline acquisition until release") {
    installed { a =>
      val ask = request(a.bindings.placement)
      val head = NativeHead(ask.successor,0,Vector(0.toByte))
      val target = new PostgresTransferRoot.Target {
        def standing(id: FreezeId) = IO.pure(TargetStanding.Empty(RuntimeInventory(head,head,Vector(RuntimeObject.RequiredHead("fixture",1)))))
        def disable(c: Cancelling) = IO.raiseError(new AssertionError("unexpected cancellation"))
      }
      val offline = run(a.offline(target)).exclusively(ask)(_ => IO.unit)
      run(a.enter(a.root,a.bindings).use { selection => IO.blocking {
        a.write(selection)
        val ids = a.f.db.transaction(c => Sql.rows(c,"SELECT encode(object_id,'hex') FROM ch_file_objects")(_.getString(1)))
        assert(ids.nonEmpty)
        ids.foreach(id => assert(Files.size(DiskByteFixture.finalPath(a.root.path,ObjectId.fromHex(id))) > 0L))
      } *> offline.attempt.map {
        case Left(_: ByteFailure.Busy) => ()
        case result => fail(s"offline acquisition during serving: $result")
      } })
      run(offline)
    }
  }

  test("the same archive UUID on a different physical root does not authorize a first write") {
    installed { a => DiskByteFixture.unbound { other =>
      val foreign = other.reserve(a.pin.archive)
      other.adopt(foreign)
      assertNotEquals(foreign.nonce,a.pin.nonce)
      assertNotEquals(foreign.inode,a.pin.inode)
      refuses(a,other,a.bindings)
    } }
  }

  test("an exact disk marker cannot override a conflicting fence binding") {
    installed(a => refuses(a,a.root,a.bindings.copy(placement=Manifest.Placement.Files(a.pin.copy(nonce=uuid())))))
  }

  test("frozen and cancelling sources cannot start; durable disable and reclaim allow an unstamped thaw") {
    installed { a =>
      val ask = request(a.bindings.placement)
      def fencedStarts(): Unit = {
        refuses(a,a.root,a.bindings)
        val before = rows(a.f)
        assertEquals(intercept[DomainError](a.f.db.initialize()).code,"transfer-source-fenced")
        assertEquals(rows(a.f),before)
      }
      run(a.fence.freeze(ask))
      fencedStarts()
      val cancel = run(a.fence.beginCancel(ask.id))
      fencedStarts()

      val t = s"${quote(a.f.outside)}.negative"
      a.f.db.transaction(c => Sql.exec(c,s"CREATE TABLE $t(id uuid PRIMARY KEY,cancel uuid NOT NULL,disabled uuid NOT NULL)"))
      val target = new PostgresTransferRoot.Target {
        def standing(id: FreezeId): IO[TargetStanding] = IO.blocking(a.f.db.transaction { c =>
          TargetStanding.Disabled(Disabled(id,ask.successor,Sql.one(c,s"SELECT disabled FROM $t WHERE id=?",id.value)(_.getObject(1,classOf[UUID])).get))
        })
        def disable(winner: Cancelling): IO[Disabled] = IO.blocking(a.f.db.transaction { c =>
          val req = winner.frozen.request
          Sql.exec(c,"SET LOCAL synchronous_commit TO on")
          Sql.exec(c,s"INSERT INTO $t VALUES(?,?,?) ON CONFLICT DO NOTHING",req.id.value,winner.transition,uuid())
          val (saved,id) = Sql.one(c,s"SELECT cancel,disabled FROM $t WHERE id=?",req.id.value)(r =>
            (r.getObject(1,classOf[UUID]),r.getObject(2,classOf[UUID]))).get
          demand(saved == winner.transition,Refusal.Disabled)
          Disabled(req.id,req.successor,id)
        })
      }
      val diskBefore = entries(a.root.path)
      val disabled = run(target.disable(cancel))
      val offline = run(a.offline(target))
      val reclaim = run(offline.exclusively(ask)(_.reclaim(cancel,disabled)))
      fencedStarts()
      run(offline.exclusively(ask)(_ => a.fence.thaw(cancel,disabled,Some(reclaim))))
      assertEquals(entries(a.root.path),diskBefore)
      refuses(a,a.root,a.bindings.copy(placement=Manifest.Placement.Files(a.pin.copy(nonce=uuid()))))
      run(a.enter(a.root,a.bindings).use(_ => IO.unit))
      // A stale Active database paired with a stamped directory must still refuse.
      a.root.publishHandoff(a.pin,Sha256(digest("different hand-off").hex))
      refuses(a,a.root,a.bindings)
    }
  }

  test("retirement refuses source placement both before and after a real hand-off link") {
    installed { a =>
      val target = new RootDiskFixture.Target(a.f)
      val ask = FreezeRequest(FreezeId(uuid()),target.install(a.pin),a.bindings.placement)
      val reservation = Reservation(run(a.fence.freeze(ask)),digest("sealed"))
      val retired = run(a.fence.retire(reservation,target.verify(reservation)))
      refuses(a,a.root,a.bindings)
      val offline = run(RootDiskFixture.port(a.root.location,a.pin,a.f.db,IO.blocking(target.observe)))
      run(offline.exclusively(ask)(_.handoff(retired)))
      refuses(a,a.root,a.bindings)
    }
  }
}
