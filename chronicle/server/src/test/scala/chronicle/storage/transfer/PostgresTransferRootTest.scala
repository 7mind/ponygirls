package chronicle.storage.transfer

import cats.effect.{IO, Resource}
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import chronicle.{Fixtures as _, *}
import chronicle.storage.files.*
import java.nio.file.{Files, LinkOption, Path}
import java.nio.file.attribute.PosixFilePermissions
import java.util.HexFormat
import DiskByteFixture.TransferStep
import java.util.concurrent.TimeUnit
import scala.util.Using

private[transfer] object RootDiskFixture {
  import PostgresTransferFenceFixture.*
  // The committed test target is in the fixture’s second schema, outside the source fence. Its
  // event row retains both historical heads; ordinary writes advance only its separate live head.
  final class Target(val f: PostgresTransferFenceFixture.Fixture) {
    private val t = s"${quote(f.outside)}.successor"
    private val events = s"${quote(f.outside)}.completion_event"
    private val identity = s"${quote(f.outside)}.endpoint"
    private def head(id: TargetId,generation: Long, token: String): NativeHead = NativeHead(id,generation,HexFormat.of().parseHex(token).toVector)
    // Installer input is independent of the reservation. The fixture's actual database name is
    // observed from the owning connection, not copied from the caller's proposed TargetId.
    def install(b: RootBinding): TargetId = {
      f.db.transaction { c =>
        Sql.exec(c,s"CREATE TABLE $identity(instance uuid NOT NULL, backend text NOT NULL, imported text NOT NULL)")
        Sql.exec(c,s"INSERT INTO $identity VALUES(gen_random_uuid(),?,?)",Backend.MongoDB.toString,HexFormat.of().formatHex(b.encode))
      }; installed._1
    }
    private def installed: (TargetId,RootBinding) = f.db.transaction(c => Sql.one(c,
      s"SELECT instance,current_database(),backend,imported FROM $identity")(r =>
        TargetId(r.getObject(1,classOf[java.util.UUID]),r.getString(2),Backend.valueOf(r.getString(3))) ->
          RootBinding.decode(HexFormat.of().parseHex(r.getString(4)))).get)
    def verify(r: Reservation): Verified = f.db.transaction { c =>
      Sql.exec(c,"SET LOCAL synchronous_commit TO on")
      Sql.exec(c,s"CREATE TABLE $events(singleton boolean PRIMARY KEY CHECK(singleton), generation bigint NOT NULL, token text NOT NULL)")
      Sql.exec(c,s"""CREATE TABLE $t(binding text NOT NULL, seal text NOT NULL, read_gen bigint NOT NULL,
        read_token text NOT NULL, verified_gen bigint NOT NULL, verified_token text NOT NULL, live_gen bigint NOT NULL,
        retired uuid, handoff uuid, complete_gen bigint, complete_token text)""")
      val v = proof(r)
      Sql.exec(c,s"INSERT INTO $t VALUES(?,?,?,?,?,?,?,NULL,NULL,NULL,NULL)",r.binding.hex,r.root.hex,v.readHead.generation,
        HexFormat.of().formatHex(v.readHead.token.toArray),v.verifiedHead.generation,HexFormat.of().formatHex(v.verifiedHead.token.toArray),v.verifiedHead.generation)
      val header = r.frozen.header; val b = r.placement.asInstanceOf[Manifest.Placement.Files].root
      Sql.exec(c,s"""CREATE TABLE ${t}_import(instance uuid, db text, backend text, root text, freeze_id uuid, layout integer,
        at text, deployment text, account text, adoption text, policy text)""")
      Sql.exec(c,s"INSERT INTO ${t}_import VALUES(?,?,?,?,?,?,?,?,?,?,?)",r.target.instance,r.target.database,r.target.backend.toString,
        HexFormat.of().formatHex(b.encode),r.id.value,header.sourceLayout,header.frozenAt.toString,header.deployment.hex,
        header.accountKeyIdentity.hex,header.adoption.hex,header.policy.hex)
      v
    }
    def observe: TargetStanding = f.db.transaction { c =>
      // Do not mistake the old MVCC snapshot for standing if a previous client lost its
      // guards with a decision already in the server. Observe in a fresh statement after it.
      Sql.exec(c,s"LOCK TABLE $t IN SHARE MODE")
      val frozen = Sql.one(c,s"SELECT instance,db,backend,root,freeze_id,layout,at,deployment,account,adoption,policy FROM ${t}_import") { row =>
        val id = TargetId(row.getObject(1,classOf[java.util.UUID]),row.getString(2),Backend.valueOf(row.getString(3)))
        val b = RootBinding.decode(HexFormat.of().parseHex(row.getString(4)))
        val req = FreezeRequest(FreezeId(row.getObject(5,classOf[java.util.UUID])),id,Manifest.Placement.Files(b))
        def hash(i: Int) = Manifest.Digest.parse(row.getString(i))
        Frozen(req,Manifest.Header(row.getInt(6),b.archive,req.id.value,java.time.Instant.parse(row.getString(7)),req.placement,hash(8),hash(9),hash(10),hash(11)))
      }.get
      Sql.one(c,s"SELECT binding,seal,read_gen,read_token,verified_gen,verified_token,retired,handoff,complete_gen,complete_token,live_gen FROM $t") { row =>
        val r = Reservation(frozen,Manifest.Digest.parse(row.getString(2)))
        demand(row.getString(1) == r.binding.hex,Refusal.WrongReservation)
        val v = Verified(r,head(r.target,row.getLong(3),row.getString(4)),head(r.target,row.getLong(5),row.getString(6)))
        Option(row.getObject(7,classOf[java.util.UUID])).fold[TargetStanding]({ demand(row.getLong(11) == v.verifiedHead.generation,Refusal.TargetChanged); TargetStanding.Verified(v) }) { transition =>
          val retired = Retirement(r,v,transition)
          val b = r.placement.asInstanceOf[Manifest.Placement.Files].root
          val h = RootHandoff(b,retired,row.getObject(8,classOf[java.util.UUID]))
          TargetStanding.Complete(Complete(v,retired,head(r.target,row.getLong(9),row.getString(10)),Some(h)))
        }
      }.get
    }
    def complete(h: RootHandoff): Unit = f.db.transaction { c =>
      val r = h.retirement; val v = r.verified
      Sql.exec(c,"SET LOCAL synchronous_commit TO on")
      demand(h == RootAuthority.handoff(h.root,r),Refusal.RootAuthority)
      val (generation,token) = Sql.one(c,s"""INSERT INTO $events SELECT true,live_gen+1,encode(uuid_send(gen_random_uuid()),'hex')
        FROM $t WHERE retired IS NULL AND live_gen=verified_gen RETURNING generation,token""")(row => row.getLong(1) -> row.getString(2))
        .getOrElse(throw TransferFailure(Refusal.TargetChanged))
      demand(Sql.exec(c,s"""UPDATE $t SET retired=?,handoff=?,complete_gen=?,complete_token=?,live_gen=?
        WHERE binding=? AND read_gen=? AND read_token=? AND verified_gen=? AND verified_token=? AND retired IS NULL AND live_gen=verified_gen""",
        r.transition,h.transition,generation,token,generation,r.reservation.binding.hex,v.readHead.generation,
        HexFormat.of().formatHex(v.readHead.token.toArray),v.verifiedHead.generation,HexFormat.of().formatHex(v.verifiedHead.token.toArray)) == 1,Refusal.TargetChanged)
    }
    def local: IO[PostgresTransferRoot.Successor] = IO.blocking {
      val (actual,b) = installed
      val done = observe
      val event = f.db.transaction(c => Sql.one(c,s"SELECT generation,token FROM $events WHERE singleton")(r => head(actual,r.getLong(1),r.getString(2))))
        .getOrElse(throw TransferFailure(Refusal.RootAuthority))
      PostgresTransferRoot.Successor(actual,b,done,event)
    }
    def write(): Unit = f.db.transaction(c => demand(Sql.exec(c,s"UPDATE $t SET live_gen=live_gen+1 WHERE retired IS NOT NULL") == 1,Refusal.NotReady))
  }

  private def reader(observe: IO[TargetStanding]): PostgresTransferRoot.Target = new PostgresTransferRoot.Target {
    def standing(id: FreezeId) = observe
    def disable(c: Cancelling) = IO.raiseError(new AssertionError("unexpected cancellation"))
  }
  def port(location: DiskImmutableBytes.Location,b: RootBinding,db: Database,t: IO[TargetStanding]) =
    PostgresTransferRoot.offline(location,b,db,stored.copy(placement=Manifest.Placement.Files(b)),reader(t))
}

// A fresh JVM for each interrupted open and continuation. A halt models process loss,
// not a filesystem losing dirty buffers on power failure.
object PostgresTransferRootChild {
  import PostgresTransferFenceFixture.*
  import RootDiskFixture.*
  val Stopped = 42
  val Busy = 43
  val Denied = 44
  def main(args: Array[String]): Unit = {
    val Array(suffix,base,path,binding,freeze,instance,targetDatabase,action) = args: @unchecked
    require(suffix.matches("[0-9a-f]{32}"))
    PostgresAdapter.required()
    val initial = chronicle.Fixtures.config()
    val schema = "fence_"+suffix; val dbName = "fence_db_"+suffix
    val config = initial.copy(jdbcUrl=initial.jdbcUrl.take(initial.jdbcUrl.lastIndexOf('/')+1)+dbName,databaseUser=schema)
    val root = DiskByteFixture.Root(Path.of(base),Path.of(path)); val b = RootBinding.decode(HexFormat.of().parseHex(binding))
    val id = TargetId(java.util.UUID.fromString(instance),targetDatabase,Backend.MongoDB)
    val req = FreezeRequest(FreezeId(java.util.UUID.fromString(freeze)),id,Manifest.Placement.Files(b))
    val bindings = stored.copy(placement=req.placement)
    try Using.resource(new Database(config,IndexProfileCatalog.current(config))) { db =>
      val f = new PostgresTransferFenceFixture.Fixture(config,schema,"Behind "+suffix,db)
      val t = new Target(f)
      def stop(): Nothing = { Runtime.getRuntime.halt(Stopped); throw new AssertionError("child did not stop") }
      if (action == "probe-source") {
        PostgresTransferRoot.source(root.location,b,db,bindings).use(_ => IO.unit).unsafeRunSync()
      } else if (action == "probe-active-offline" || action == "probe-retired-offline") {
        val head = NativeHead(id,0,Vector(0.toByte))
        val empty = TargetStanding.Empty(RuntimeInventory(head,head,Vector(RuntimeObject.RequiredHead("fixture",1))))
        val state = if (action == "probe-active-offline") IO.pure(empty) else IO.blocking(t.observe)
        port(root.location,b,db,state).flatMap(_.exclusively(req)(_ => IO.unit)).unsafeRunSync()
      } else if (action == "serve" || action == "probe-successor") {
        val local = t.local
        PostgresTransferRoot.successor(root.location,b,local).use(_ => if (action == "serve") IO.blocking(t.write()) else IO.unit).unsafeRunSync()
      } else {
        val fence = current(db,bindings)
        val retired = fence.standing.unsafeRunSync().asInstanceOf[SourceStanding.Retired].witness
        val location = root.locationAt(point => if (point.toString == action) stop())
        port(location,b,db,IO.blocking(t.observe)).flatMap(_.exclusively(req) { v => v.handoff(retired).flatMap { h => IO.blocking {
          if (action == "receipt") stop()
          if (action == "lost-complete") { t.complete(h); stop() }
        }}}).unsafeRunSync()
      }
    } catch {
      case _: ByteFailure.Busy => sys.exit(Busy)
      case TransferFailure(Refusal.RootAuthority,_,_) => sys.exit(Denied)
    }
  }
}

final class PostgresTransferRootTest extends munit.FunSuite {
  import RootDiskFixture.*
  import PostgresTransferFenceFixture.*

  private def run[A](io: IO[A]): A = io.unsafeRunSync()
  private def authority(io: IO[?]): Unit = assertEquals(intercept[TransferFailure](run(io)).code,Refusal.RootAuthority)

  private def installed(body: (PostgresTransferFenceFixture.Fixture, DiskByteFixture.Root, RootBinding, PostgresTransferFence) => Unit): Unit = owned { f =>
    f.db.initialize()
    val archive = run(current(f.db).standing).asInstanceOf[SourceStanding.Active].archive
    DiskByteFixture.unbound { root =>
      val b = root.reserve(archive)
      root.adopt(b)
      body(f,root,b,current(f.db,stored.copy(placement=Manifest.Placement.Files(b))))
    }
  }

  private def serving(root: DiskByteFixture.Root,b: RootBinding,db: Database): Resource[IO,DiskImmutableBytes] =
    PostgresTransferRoot.source(root.location,b,db,stored.copy(placement=Manifest.Placement.Files(b)))

  test("a frozen source cannot create its first staging lock on the still-unstamped directory") {
    installed { (f,root,b,fence) =>
      val frozen = run(fence.freeze(request(Manifest.Placement.Files(b))))
      val token = WriterToken(OwnerIdentity(uuid(),OwnerScope.Writer,uuid()),WriterGeneration(uuid()),Shard(83))
      authority(serving(root,b,f.db).use(disk => IO.blocking(disk.withStaging(token)(()))))
      assert(!Files.exists(root.path.resolve(FileLayout.shardLock(token.shard))))
      assertEquals(run(fence.rootStanding),(SourceStanding.Frozen(frozen),None))
    }
  }

  private def handoff(root: DiskByteFixture.Root,b: RootBinding,t: Target,r: Retirement): IO[RootHandoff] =
    port(root.location,b,t.f.db,IO.blocking(t.observe))
      .flatMap(_.exclusively(r.reservation.frozen.request)(_.handoff(r)))

  test("a hand-off receipt survives reopen as a second name for the binding inode, not just a source intent") {
    installed { (f,root,b,fence) =>
      val t = new Target(f)
      val frozen = run(fence.freeze(FreezeRequest(FreezeId(uuid()),t.install(b),Manifest.Placement.Files(b))))
      val reservation = Reservation(frozen,digest("sealed"))
      val retired = run(fence.retire(reservation,t.verify(reservation)))
      val lock = root.path.resolve(FileLayout.ServiceLock)
      def key(p: java.nio.file.Path) = Files.readAttributes(p,classOf[java.nio.file.attribute.BasicFileAttributes],LinkOption.NOFOLLOW_LINKS).fileKey()
      val original = key(lock)
      val h = run(handoff(root,b,t,retired))
      assertEquals(run(fence.rootStanding),(SourceStanding.Retired(retired),Some(RootReceipt.Handoff(h))))
      val stamp = root.path.resolve(".handoff-v1-"+RootAuthority.handoffDigest(b,retired).hex)
      assert(Files.exists(stamp,LinkOption.NOFOLLOW_LINKS))
      assertEquals(key(stamp),key(root.path.resolve(FileLayout.Marker)))
      assertEquals(Files.readAllBytes(stamp).toVector,b.encode.toVector)
      assertEquals(key(lock),original)
      assertEquals(run(handoff(root,b,t,retired)),h)
      t.complete(h); t.write()
      assertEquals(t.observe.asInstanceOf[TargetStanding.Complete].witness.handoff,Some(h))
    }
  }

  private def inspecting[A](f: PostgresTransferFenceFixture.Fixture,root: DiskByteFixture.Root,b: RootBinding,
    asked: FreezeRequest)(work: IO[A]): IO[A] = {
    val head = NativeHead(asked.successor,0,Vector(0.toByte))
    val empty = TargetStanding.Empty(RuntimeInventory(head,head,Vector(RuntimeObject.RequiredHead("fixture",1))))
    PostgresTransferRoot.offline(root.location,b,f.db,stored.copy(placement=Manifest.Placement.Files(b)),new PostgresTransferRoot.Target {
        def standing(id: FreezeId) = IO.pure(empty)
        def disable(c: Cancelling) = IO.raiseError(new AssertionError("unexpected cancellation"))
      })
      .flatMap(_.exclusively(asked)(_ => work))
  }

  test("offline inspection vetoes unexplained names without erasing or freezing") {
    installed { (f,root,b,fence) =>
      val asked = request(Manifest.Placement.Files(b))
      val objects = root.path.resolve(FileLayout.Objects)
      val privateDir = PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------"))
      val privateFile = PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------"))
      val shard = Files.createDirectory(objects.resolve("42"),privateDir)
      val id = ObjectId(0x4200000000000000L,7)
      val raw = Array[Byte](63,1,11)
      val freeze = inspecting(f,root,b,asked)(fence.freeze(asked))
      for ((at,entry) <- List(objects -> "foreign-shard",shard -> "bad-name",shard -> FileLayout.finalName(id),
        shard -> FileLayout.temporaryName(id))) {
        val p = Files.createFile(at.resolve(entry),privateFile)
        Files.write(p,raw)
        authority(freeze)
        assertEquals(run(fence.rootStanding),(SourceStanding.Active(b.archive),None))
        assertEquals(Files.readAllBytes(p).toVector,raw.toVector)
        Files.delete(p)
      }
      // A permanent ID fence with the same spelling does not explain a surviving file.
      f.db.transaction(c => Sql.exec(c,"""INSERT INTO ch_file_objects(object_id,generation,reservation_binding,reservation_source,
        reservation_scope,reservation_owner,reservation_file,first_observed_at,ticket,erased)
        VALUES(decode(?,'hex'),?,decode(?,'hex'),?,'Epoch',?,0,now(),?,true)""",id.hex,uuid(),HexFormat.of().formatHex(b.encode),uuid(),uuid(),uuid()))
      val acknowledged = Files.createFile(shard.resolve(id.hex),privateFile)
      Files.write(acknowledged,raw)
      authority(freeze)
      assertEquals(Files.readAllBytes(acknowledged).toVector,raw.toVector)
      Files.delete(acknowledged)
      assertEquals(run(freeze).request,asked)
    }
  }

  private def retired(body: (PostgresTransferFenceFixture.Fixture,DiskByteFixture.Root,RootBinding,PostgresTransferFence,Target,Retirement) => Unit): Unit =
    installed { (f,root,b,fence) =>
      val t = new Target(f)
      val frozen = run(fence.freeze(FreezeRequest(FreezeId(uuid()),t.install(b),Manifest.Placement.Files(b))))
      val r = Reservation(frozen,digest("retained seal")); val retired = run(fence.retire(r,t.verify(r)))
      body(f,root,b,fence,t,retired)
    }

  test("neither failed force grants a completion, including on an existing exact link") {
    retired { (f,root,b,fence,t,r) =>
      import TransferStep.*
      var forcedInode = false
      for (stop <- Vector(BeforeInodeForce,BeforeDirectoryForce)) {
        forcedInode = false
        val location = root.locationAt { at =>
          if (at == InodeForced) forcedInode = true
          if (at == BeforeDirectoryForce) assert(forcedInode)
          if (at == stop) throw new java.io.IOException("injected force failure")
        }
        val claim = port(location,b,f.db,IO.blocking(t.observe)).flatMap(_.exclusively(r.reservation.frozen.request)(_.handoff(r)))
        intercept[ByteFailure.Io](run(claim.flatMap(h => IO.blocking(t.complete(h)))))
        assertEquals(t.observe,TargetStanding.Verified(r.verified))
        authority(serving(root,b,f.db).use(_ => IO.unit))
        val stamp = root.path.resolve(".handoff-v1-"+RootAuthority.handoffDigest(b,r).hex)
        assert(Files.isSameFile(stamp,root.path.resolve(FileLayout.Marker)))
      }
      val h = run(handoff(root,b,t,r)); t.complete(h)
      assertEquals(t.observe.asInstanceOf[TargetStanding.Complete].witness.handoff,Some(h))
    }
  }

  test("successor admission uses the local historical completion and never repairs a rewound root") {
    retired { (f,root,b,fence,t,r) =>
      val req = r.reservation.frozen.request; val digest = RootAuthority.handoffDigest(b,r).hex
      val stamp = root.path.resolve(".handoff-v1-"+digest); val marker = root.path.resolve(FileLayout.Marker)
      def open(observe: IO[PostgresTransferRoot.Successor]) = PostgresTransferRoot.successor(root.location,b,observe)
      val h = run(handoff(root,b,t,r))
      authority(open(t.local).use(_ => IO.unit))
      t.complete(h) // reply lost, but its event is durable
      val local = t.local
      val actual = run(local); val c = actual.standing.asInstanceOf[TargetStanding.Complete].witness
      authority(port(root.location,b,f.db,IO.blocking(t.observe)).flatMap(_.exclusively(req)(_.handoff(r))))
      authority(serving(root,b,f.db).use(_ => IO.unit))
      Using.resource(f.connection()) { unavailable =>
        unavailable.setAutoCommit(false)
        Sql.exec(unavailable,"LOCK TABLE ch_transfer_control IN ACCESS EXCLUSIVE MODE")
        try run(open(local).use(_ => IO.blocking(t.write()))) finally unavailable.rollback()
      }
      run(open(local).use(_ => IO.blocking(t.write())))
      assertEquals(run(local),actual)
      for (wrong <- Vector(actual.copy(actual=req.successor.copy(instance=uuid())),actual.copy(actual=req.successor.copy(database="other")),
        actual.copy(actual=req.successor.copy(backend=Backend.ClickHouse)),actual.copy(imported=b.copy(nonce=uuid())),
        actual.copy(completionEvent=c.head.copy(token=Vector(0.toByte))),actual.copy(standing=TargetStanding.Complete(c.copy(handoff=Some(h.copy(transition=uuid()))))))) {
        authority(open(IO.pure(wrong)).use(_ => IO.blocking(t.write())))
      }
      // Change each bound field consistently throughout the offered proof: checking just the UUID
      // or comparing the retirement to the other members of the same proof is insufficient.
      val alteredReservation = r.reservation.copy(root=PostgresTransferFenceFixture.digest("other seal"))
      for (v <- Vector(r.verified.copy(reservation=alteredReservation),
        r.verified.copy(readHead=r.verified.readHead.copy(token=Vector(17.toByte))),
        r.verified.copy(verifiedHead=r.verified.verifiedHead.copy(token=Vector(18.toByte))))) {
        val different = r.copy(reservation=v.reservation,verified=v)
        val changed = c.copy(verified=v,retirement=different,handoff=Some(RootAuthority.handoff(b,different)))
        authority(open(IO.pure(actual.copy(standing=TargetStanding.Complete(changed)))).use(_ => IO.blocking(t.write())))
      }
      def neither(): Unit = {
        authority(open(local).use(_ => IO.blocking(t.write())))
        authority(serving(root,b,f.db).use(_ => IO.unit))
        authority(port(root.location,b,f.db,IO.blocking(t.observe)).flatMap(_.exclusively(req)(_.handoff(r))))
      }
      val extra = root.path.resolve(".handoff-v1-"+(if (digest.head == 'a') "b" else "a")+digest.tail)
      Files.createLink(extra,marker); neither(); assert(Files.isSameFile(extra,marker)); Files.delete(extra)
      Files.delete(stamp); neither(); assert(!Files.exists(stamp,LinkOption.NOFOLLOW_LINKS))
      Files.copy(marker,stamp,java.nio.file.StandardCopyOption.COPY_ATTRIBUTES); neither(); assert(!Files.isSameFile(stamp,marker))
      Files.delete(stamp); Files.createSymbolicLink(stamp,marker); neither(); assert(Files.isSymbolicLink(stamp))
    }
  }

  test("the exclusive read borrow expires even at EOF and cannot stage or erase") {
    installed { (f,root,b,fence) =>
      val prefix = LogicalView(uuid(),uuid(),0,0)
      val owner = ExtentOwner(OwnerIdentity(prefix.source,OwnerScope.Epoch,prefix.epoch),0)
      val token = WriterToken(owner.identity,WriterGeneration(uuid()),Shard(19))
      val next = token.copy(generation=WriterGeneration(uuid()))
      val raw = Array[Byte](5,2,7)
      run(serving(root,b,f.db).use(disk => IO.blocking {
        val place = new PostgresFilePlacement(b,disk)
        Using.resource(new Database(f.config,f.db.profiles)) { pool =>
          place.staging(token,new PostgresFilePlacement.Gate(pool)) { f.db.transaction { c =>
            place.reserve(c,owner,token,prefix)
            place.name(c,owner,0,place.prepare(token,BoundedBlocks(raw.length,None,Iterator(raw))))
          }}
        }
        // Taking over a tail keeps the already accepted object's original generation.
        f.db.transaction { c => place.takeOver(c,owner,token,next); place.publish(c,owner,next,raw.length) }
      }))
      val obj = ObjectId.fromHex(f.db.transaction(c => Sql.one(c,"SELECT encode(object_id,'hex') FROM ch_file_objects")(_.getString(1)).get))
      val asked = request(Manifest.Placement.Files(b))
      val name = DiskByteFixture.finalPath(root.path,obj)
      val temp = name.resolveSibling(FileLayout.temporaryName(obj))
      Files.createLink(temp,name)
      authority(inspecting(f,root,b,asked)(fence.freeze(asked)))
      assert(Files.isSameFile(temp,name)); Files.delete(temp)
      run(inspecting(f,root,b,asked)(fence.freeze(asked)))
      val head = NativeHead(asked.successor,0,Vector(0.toByte))
      val empty = TargetStanding.Empty(RuntimeInventory(head,head,Vector(RuntimeObject.RequiredHead("fixture",1))))
      val roots = run(port(root.location,b,f.db,IO.pure(empty)))
      val leaked = run(roots.exclusively(asked) { _ =>
        val first = roots.borrowing(IO.pure)
        first.flatMap { returned => IO {
          authority(returned.requireUnchanged)
          authority(IO.blocking(returned.root.bytes.read(obj,raw.length,0)))
        }} *> roots.borrowing { held => IO.blocking {
        val bytes = held.root.bytes
        assertEquals(bytes.read(obj,0,raw.length).toVector,raw.toVector)
        assertEquals(bytes.read(obj,raw.length,0).length,0)
        assertEquals(intercept[TransferFailure](bytes.withStaging(token)(())).code,Refusal.RootAuthority)
        assertEquals(intercept[TransferFailure](bytes.erase(obj)).code,Refusal.RootAuthority)
        held
      }}})
      val exit = run(cats.effect.Deferred[IO,Unit]); val started = run(cats.effect.Deferred[IO,Unit])
      val escaped = run(roots.exclusively(asked) { _ =>
        roots.borrowing { held => (held.requireUnchanged *> started.complete(()) *> IO.never[Unit]).guarantee(exit.complete(()).void) }
          .attempt.start.flatTap(_ => started.get)
      })
      assertEquals(run(exit.tryGet),Some(()))
      assertEquals(run(escaped.joinWithNever).left.toOption.collect { case e: TransferFailure => e.code },Some(Refusal.RootAuthority))
      authority(leaked.requireUnchanged)
      authority(IO.blocking(leaked.root.bytes.read(obj,0,1)))
      authority(IO.blocking(leaked.root.bytes.read(obj,raw.length,0)))
      assertEquals(Files.readAllBytes(DiskByteFixture.finalPath(root.path,obj)).toVector,raw.toVector)
    }
  }

  private def child(f: PostgresTransferFenceFixture.Fixture,root: DiskByteFixture.Root,b: RootBinding,frozen: Frozen,action: String): Int = {
    val cp = getClass.getClassLoader match {
      case u: java.net.URLClassLoader => u.getURLs.map(url => Path.of(url.toURI).toString).mkString(java.io.File.pathSeparator)
      case _ => System.getProperty("java.class.path")
    }
    val p = new ProcessBuilder(Path.of(System.getProperty("java.home"),"bin","java").toString,"-cp",cp,"chronicle.storage.transfer.PostgresTransferRootChild",
      f.schema.stripPrefix("fence_"),root.base.toString,root.path.toString,HexFormat.of().formatHex(b.encode),frozen.request.id.value.toString,
      frozen.request.successor.instance.toString,frozen.request.successor.database,action).inheritIO().start()
    try { assert(p.waitFor(15,TimeUnit.SECONDS)); p.exitValue() }
    finally if (p.isAlive) { p.destroyForcibly(); assert(p.waitFor(5,TimeUnit.SECONDS)) }
  }
  for (cut <- TransferStep.values.map(_.toString).toVector :+ "receipt") test(s"fresh process continues hand-off after $cut") {
    retired { (f,root,b,fence,t,r) =>
      val frozen = r.reservation.frozen
      val stamp = root.path.resolve(".handoff-v1-"+RootAuthority.handoffDigest(b,r).hex)
      val h = RootAuthority.handoff(b,r)
      assertEquals(child(f,root,b,frozen,cut),PostgresTransferRootChild.Stopped)
      assertEquals(run(fence.rootStanding),(SourceStanding.Retired(r),Some(RootReceipt.Handoff(h))))
      assertEquals(t.observe,TargetStanding.Verified(r.verified))
      assertEquals(Files.exists(stamp),cut != TransferStep.BeforeLink.toString)
      assertEquals(child(f,root,b,frozen,"continue"),0)
      assert(Files.isSameFile(stamp,root.path.resolve(FileLayout.Marker)))
      assertEquals(t.observe,TargetStanding.Verified(r.verified))
    }
  }
  test("an ambiguous completion is already finished without reopening the root or importing again") {
    retired { (f,root,b,fence,t,r) =>
      val frozen = r.reservation.frozen
      assertEquals(child(f,root,b,frozen,"lost-complete"),PostgresTransferRootChild.Stopped)
      assertEquals(child(f,root,b,frozen,"serve"),0)
      val saved = t.observe.asInstanceOf[TargetStanding.Complete].witness
      val source = new StoreRetirement {
        export fence.{freeze,standing,beginCancel,thaw,retire,terminalEvidence}
        // This source has no preparation directory: nothing to clean.
        def finishPreparation(decision: TransferTerminal): IO[Unit] = IO.unit
        def exporting[A](bounds: Manifest.Bounds)(work: ExportView => IO[A]) = IO.raiseError(new AssertionError("terminal status exported source"))
      }
      run(Fixtures.memory(Fixtures.seed(),Fixtures.Options()).use { pair =>
        val unused = pair.target
        val target = new StoreImport {
          export unused.{exporting,preflight,reserve,journal,committed,commit,fill,verifyAt,complete,disable,negativeDecision}
          def standing(id: Option[FreezeId]) = IO.blocking(t.observe)
        }
        new StoreMigration(source,target,None,b.archive,frozen.request,Manifest.Bounds.Production,IO.pure(false),_ => IO.unit).run.map { result =>
          assertEquals(result,StoreMigration.Result.Finished(saved))
        }
      })
      assertEquals(t.observe,TargetStanding.Complete(saved))
    }
  }

  test("source serving and offline inspection exclude one another in either process order") {
    installed { (f,root,b,fence) =>
      val req = request(Manifest.Placement.Files(b))
      val fixture = Frozen(req,stored.copy(placement=req.placement).header(PostgresLifecycle.searchFillSchema._2,b.archive,req.id,java.time.Instant.now()))
      def probe(cmd: String) = IO.blocking(child(f,root,b,fixture,cmd))
      assertEquals(run(serving(root,b,f.db).use(_ => probe("probe-active-offline"))),PostgresTransferRootChild.Busy)
      assertEquals(run(inspecting(f,root,b,req)(probe("probe-source"))),PostgresTransferRootChild.Busy)
      assertEquals(run(probe("probe-source")),0)
    }
  }
  test("successor cannot start until the completing process releases the same exclusive lock") {
    retired { (f,root,b,fence,t,r) =>
      val frozen = r.reservation.frozen
      val portIO = port(root.location,b,f.db,IO.blocking(t.observe))
      assertEquals(run(portIO.flatMap(_.exclusively(frozen.request)(v => v.handoff(r).flatMap(h => IO.blocking {
        t.complete(h); child(f,root,b,frozen,"probe-successor")
      })))),PostgresTransferRootChild.Busy)
      val local = t.local
      assertEquals(run(PostgresTransferRoot.successor(root.location,b,local).use(_ => IO.blocking {
        val refused = child(f,root,b,frozen,"probe-retired-offline"); t.write(); refused
      })),PostgresTransferRootChild.Denied)
    }
  }
  test("an unresolved server freeze is not an Active admission after the client releases its root") {
    installed { (f,root,b,fence) =>
      val asked = request(Manifest.Placement.Files(b)); val key = uuid().getLeastSignificantBits; val entered = ~key
      f.db.transaction { c =>
        Sql.exec(c,s"""CREATE FUNCTION delay_freeze() RETURNS trigger LANGUAGE plpgsql AS $$$$ BEGIN
          PERFORM pg_advisory_xact_lock($entered);
          WHILE NOT pg_try_advisory_xact_lock($key) LOOP PERFORM pg_sleep(0.005); END LOOP;
          RETURN NEW; END $$$$""")
        Sql.exec(c,"CREATE CONSTRAINT TRIGGER pending_freeze AFTER UPDATE ON ch_transfer_control DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION delay_freeze()")
      }
      Using.resource(f.connection()) { blocker =>
        Sql.exec(blocker,"SELECT pg_advisory_lock(?)",key)
        val future = new java.util.concurrent.FutureTask[Frozen](() => run(fence.freeze(asked)))
        try {
          run(inspecting(f,root,b,asked)(IO.blocking {
            Thread.ofPlatform().daemon().start(future)
            def inside = Sql.one(blocker,"SELECT NOT pg_try_advisory_xact_lock(?)",entered)(_.getBoolean(1)).get
            val until = System.nanoTime()+TimeUnit.SECONDS.toNanos(5)
            var waiting = inside
            while (!waiting && !future.isDone && System.nanoTime()<until) waiting = inside
            assert(waiting)
          }))
          val attempt = serving(root,b,f.db).use(_ => IO.raiseError(new AssertionError("pending freeze admitted a writer")))
          assertEquals(intercept[TransferFailure](run(attempt)).code,Refusal.SourceBusy)
        } finally Sql.exec(blocker,"SELECT pg_advisory_unlock(?)",key)
        assertEquals(run(fence.standing),SourceStanding.Frozen(future.get(5,TimeUnit.SECONDS)))
        authority(serving(root,b,f.db).use(_ => IO.unit))
      }
    }
  }

  test("a stamped offline retry requires the exact PG intent and the committed target Verified") {
    retired { (f,root,b,fence,t,r) =>
      val asked = r.reservation.frozen.request
      val h = RootAuthority.handoff(b,r)
      val stamp = root.path.resolve(".handoff-v1-"+RootAuthority.handoffDigest(b,r).hex)
      val marker = root.path.resolve(FileLayout.Marker)
      Files.createLink(stamp,marker)
      authority(handoff(root,b,t,r))
      assertEquals(run(fence.rootStanding),(SourceStanding.Retired(r),None))
      assert(Files.isSameFile(stamp,marker))
      Files.delete(stamp)
      run(fence.recordHandoff(b,r))
      Files.copy(marker,stamp,java.nio.file.StandardCopyOption.COPY_ATTRIBUTES)
      authority(handoff(root,b,t,r)); assert(!Files.isSameFile(stamp,marker))
      Files.delete(stamp)
      // A detached Verified with only the post-Verified head substituted does not grant disk authority.
      val wrong = r.verified.copy(verifiedHead=r.verified.verifiedHead.copy(token=Vector(77.toByte)))
      authority(port(root.location,b,f.db,IO.pure(TargetStanding.Verified(wrong))).flatMap(_.exclusively(asked)(_.handoff(r))))
      assert(!Files.exists(stamp,LinkOption.NOFOLLOW_LINKS)); assertEquals(run(fence.rootStanding),(SourceStanding.Retired(r),Some(RootReceipt.Handoff(h))))
    }
  }
  test("an unchanged archive UUID does not admit a different reservation or a copied directory") {
    installed { (f,root,b,_) =>
      val other = b.copy(nonce=uuid())
      authority(serving(root,other,f.db).use(_ => IO.unit))
      DiskByteFixture.unbound { copy =>
        for (name <- List(FileLayout.Marker,FileLayout.ServiceLock)) Files.copy(root.path.resolve(name),copy.path.resolve(name),java.nio.file.StandardCopyOption.COPY_ATTRIBUTES)
        Files.createDirectory(copy.path.resolve(FileLayout.Objects),PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")))
        authority(serving(copy,b,f.db).use(_ => IO.unit))
      }
      run(serving(root,b,f.db).use(_ => IO.unit))
    }
  }
  test("cancellation replays the winning disable before returning to unstamped Active") {
    installed { (f,root,b,fence) =>
      val asked = request(Manifest.Placement.Files(b)); run(fence.freeze(asked)); val cancel = run(fence.beginCancel(asked.id))
      val d = negative(cancel); val neg = s"${quote(f.outside)}.negative"
      f.db.transaction { c =>
        Sql.exec(c,s"CREATE TABLE $neg(id uuid PRIMARY KEY,cancel uuid NOT NULL,disable uuid NOT NULL)")
        Sql.exec(c,s"INSERT INTO $neg VALUES(?,?,?)",asked.id.value,uuid(),d.transition)
      }
      val peer = new PostgresTransferRoot.Target {
        def standing(id: FreezeId): IO[TargetStanding] = IO.blocking(f.db.transaction(c => Sql.one(c,s"SELECT disable FROM $neg WHERE id=?",id.value)(r =>
          TargetStanding.Disabled(Disabled(id,asked.successor,r.getObject(1,classOf[java.util.UUID])))).get))
        def disable(winner: Cancelling): IO[Disabled] = IO.blocking(f.db.transaction { c =>
          val got = Sql.one(c,s"SELECT cancel,disable FROM $neg WHERE id=?",winner.frozen.request.id.value)(r =>
            (r.getObject(1,classOf[java.util.UUID]),r.getObject(2,classOf[java.util.UUID]))).get
          demand(got._1 == winner.transition,Refusal.Disabled); Disabled(winner.frozen.request.id,asked.successor,got._2)
        })
      }
      val port = run(PostgresTransferRoot.offline(root.location,b,f.db,stored.copy(placement=asked.placement),peer))
      val reclaim = port.exclusively(asked)(_.reclaim(cancel,d))
      def entries = Using.resource(Files.list(root.path))(s => s.toArray.toSet)
      val original = entries
      assertEquals(intercept[TransferFailure](run(reclaim)).code,Refusal.Disabled)
      assertEquals(run(fence.rootStanding),(SourceStanding.Cancelling(cancel),None))
      f.db.transaction(c => Sql.exec(c,s"UPDATE $neg SET cancel=?",cancel.transition))
      val proof = run(reclaim); assertEquals(run(reclaim),proof); assertEquals(entries,original)
      authority(serving(root,b,f.db).use(_ => IO.unit))
      run(port.exclusively(asked)(v => v.reclaim(cancel,d).flatMap(q => fence.thaw(cancel,d,Some(q)))))
      run(serving(root,b,f.db).use(_ => IO.blocking(f.db.transaction(c => Sql.exec(c,"DELETE FROM ch_model_minutes WHERE false")))))
      assertEquals(entries,original)
    }
  }

  test("a frozen borrow is not issued for a different configured source deployment") {
    installed { (f,root,b,fence) =>
      val req = request(Manifest.Placement.Files(b)); run(fence.freeze(req))
      val native = NativeHead(req.successor,0,Vector(0.toByte))
      val peer = new PostgresTransferRoot.Target {
        def standing(id: FreezeId) = IO.pure(TargetStanding.Empty(RuntimeInventory(native,native,Vector(RuntimeObject.RequiredHead("fixture",1)))))
        def disable(c: Cancelling) = IO.raiseError(new AssertionError("unexpected cancellation"))
      }
      val mismatched = stored.copy(placement=req.placement,deployment=digest("other deployment"))
      val roots = run(PostgresTransferRoot.offline(root.location,b,f.db,mismatched,peer))
      authority(roots.exclusively(req)(_ => roots.borrowing(_.requireUnchanged)))
    }
  }

  for (successorHoldsRoot <- List(false,true)) test(s"retired retry rechecks after stale Verified, serving=$successorHoldsRoot") {
    retired { (f,root,b,fence,t,r) =>
      val h = run(handoff(root,b,t,r)); val asked = r.reservation.frozen.request
      val captured = new java.util.concurrent.CountDownLatch(1); val proceed = new java.util.concurrent.CountDownLatch(1)
      val once = new java.util.concurrent.atomic.AtomicBoolean(true)
      val old = IO.blocking {
        val read = t.observe
        if (once.getAndSet(false)) { captured.countDown(); assert(proceed.await(5,TimeUnit.SECONDS)) }
        read
      }
      val write = port(root.location,b,f.db,old).flatMap(_.exclusively(asked)(_.handoff(r)))
      val pending = new java.util.concurrent.FutureTask[Either[Throwable,RootHandoff]](() => run(write.attempt))
      Thread.ofPlatform().daemon().start(pending)
      try {
        assert(captured.await(5,TimeUnit.SECONDS)); t.complete(h)
        def finish = IO.blocking { proceed.countDown(); pending.get(5,TimeUnit.SECONDS) }
        if (successorHoldsRoot) {
          run(PostgresTransferRoot.successor(root.location,b,t.local).use(_ => finish)).left.toOption match {
            case Some(_: ByteFailure.Busy) => ()
            case _ => fail("stale offline opener did not contend on the serving lock")
          }
        } else assertEquals(run(finish).left.toOption.collect { case e: TransferFailure => e.code },Some(Refusal.RootAuthority))
      } finally proceed.countDown()
    }
  }

  test("pre-lock inspection requires distinct marker and service-lock keys even with a single-link count") {
    DiskByteFixture.bound { (dir,b) =>
      dir.inspectSingleLink(b)
      val lock = dir.path.resolve(FileLayout.ServiceLock); val marker = dir.path.resolve(FileLayout.Marker)
      Files.delete(lock); Files.createLink(lock,marker)
      intercept[ByteFailure.Binding](dir.inspectSingleLink(b))
      assert(Files.isSameFile(lock,marker))
    }
  }
  test("root shutdown cancels a borrowed standing read while it owns the decision mutex") {
    installed { (f,root,b,fence) =>
      val asked = request(Manifest.Placement.Files(b)); run(fence.freeze(asked))
      val native = NativeHead(asked.successor,0,Vector(0.toByte))
      val empty = TargetStanding.Empty(RuntimeInventory(native,native,Vector(RuntimeObject.RequiredHead("fixture",1))))
      val armed = new java.util.concurrent.atomic.AtomicBoolean(false)
      val entered = run(cats.effect.Deferred[IO,Unit]); val release = run(cats.effect.Deferred[IO,Unit]); val cancelled = run(cats.effect.Deferred[IO,Unit])
      val standing = IO.defer {
        if (armed.compareAndSet(true,false)) (entered.complete(()) *> release.get).onCancel(cancelled.complete(()).void)
        else IO.unit
      }.as(empty)
      val roots = run(port(root.location,b,f.db,standing))
      val scope = new java.util.concurrent.FutureTask(() => run(roots.exclusively(asked) { _ =>
        roots.borrowing(held => IO(armed.set(true)) *> held.requireUnchanged).attempt.start.flatTap(_ => entered.get)
      }))
      Thread.ofPlatform().daemon().start(scope)
      try {
        val borrower = scope.get(5,TimeUnit.SECONDS)
        assertEquals(run(cancelled.tryGet),Some(()))
        assertEquals(run(borrower.joinWithNever).left.toOption.collect { case e: TransferFailure => e.code },Some(Refusal.RootAuthority))
      } finally { run(release.complete(())); scope.get(5,TimeUnit.SECONDS) }
      run(roots.exclusively(asked)(_.requireUnchanged))
    }
  }
  test("a changed receipt head cannot substitute for the historical native completion event") {
    retired { (f,root,b,_,t,r) =>
      val h = run(handoff(root,b,t,r)); t.complete(h); t.write()
      f.db.transaction(c => Sql.exec(c,s"UPDATE ${quote(f.outside)}.successor SET complete_token=encode(uuid_send(gen_random_uuid()),'hex')"))
      authority(PostgresTransferRoot.successor(root.location,b,t.local).use(_ => IO.blocking(t.write())))
    }
  }
}
