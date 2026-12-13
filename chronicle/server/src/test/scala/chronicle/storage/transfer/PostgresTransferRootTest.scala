package chronicle.storage.transfer

import cats.effect.{IO, Resource}
import cats.effect.unsafe.implicits.global
import chronicle.{Fixtures as _, *}
import chronicle.storage.files.*
import java.nio.file.{Files, LinkOption}
import java.nio.file.attribute.PosixFilePermissions
import java.util.HexFormat

final class PostgresTransferRootTest extends munit.FunSuite {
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

  // Baseline: the ordinary fixture opener has no database admission. The transfer-specific
  // entrance must make the refusal before its caller can create even a lazy staging lock.
  private def serving(root: DiskByteFixture.Root,b: RootBinding,fence: PostgresTransferFence): Resource[IO,DiskImmutableBytes] =
    Resource.fromAutoCloseable(IO.blocking(root.open(b)))

  test("a frozen source cannot create its first staging lock on the still-unstamped directory") {
    installed { (_,root,b,fence) =>
      val frozen = run(fence.freeze(request(Manifest.Placement.Files(b))))
      val token = WriterToken(OwnerIdentity(uuid(),OwnerScope.Writer,uuid()),WriterGeneration(uuid()),Shard(83))
      authority(serving(root,b,fence).use(disk => IO.blocking(disk.withStaging(token)(()))))
      assert(!Files.exists(root.path.resolve(FileLayout.shardLock(token.shard))))
      assertEquals(run(fence.rootStanding),(SourceStanding.Frozen(frozen),None))
    }
  }

  // The committed test target is in the fixture’s second schema, outside the source fence. Its
  // event row retains both historical heads; ordinary writes advance only its separate live head.
  private final class Target(f: PostgresTransferFenceFixture.Fixture, val frozen: Frozen) {
    private val t = s"${quote(f.outside)}.successor"
    private val id = frozen.request.successor
    private def head(generation: Long, token: String): NativeHead = NativeHead(id,generation,HexFormat.of().parseHex(token).toVector)
    def verify(r: Reservation): Verified = f.db.transaction { c =>
      Sql.exec(c,"SET LOCAL synchronous_commit TO on")
      Sql.exec(c,s"""CREATE TABLE $t(binding text NOT NULL, seal text NOT NULL, read_gen bigint NOT NULL,
        read_token text NOT NULL, verified_gen bigint NOT NULL, verified_token text NOT NULL, live_gen bigint NOT NULL,
        retired uuid, handoff uuid, complete_gen bigint, complete_token text)""")
      val v = proof(r)
      Sql.exec(c,s"INSERT INTO $t VALUES(?,?,?,?,?,?,?,NULL,NULL,NULL,NULL)",r.binding.hex,r.root.hex,v.readHead.generation,
        HexFormat.of().formatHex(v.readHead.token.toArray),v.verifiedHead.generation,HexFormat.of().formatHex(v.verifiedHead.token.toArray),v.verifiedHead.generation)
      v
    }
    def observe: TargetStanding = f.db.transaction { c =>
      Sql.one(c,s"SELECT binding,seal,read_gen,read_token,verified_gen,verified_token,retired,handoff,complete_gen,complete_token FROM $t") { row =>
        val r = Reservation(frozen,Manifest.Digest.parse(row.getString(2)))
        demand(row.getString(1) == r.binding.hex,Refusal.WrongReservation)
        val v = Verified(r,head(row.getLong(3),row.getString(4)),head(row.getLong(5),row.getString(6)))
        Option(row.getObject(7,classOf[java.util.UUID])).fold[TargetStanding](TargetStanding.Verified(v)) { transition =>
          val retired = Retirement(r,v,transition)
          val b = r.placement.asInstanceOf[Manifest.Placement.Files].root
          val h = RootHandoff(b,retired,row.getObject(8,classOf[java.util.UUID]))
          TargetStanding.Complete(Complete(v,retired,head(row.getLong(9),row.getString(10)),Some(h)))
        }
      }.get
    }
    def complete(h: RootHandoff): Unit = f.db.transaction { c =>
      val r = h.retirement; val v = r.verified
      Sql.exec(c,"SET LOCAL synchronous_commit TO on")
      demand(h == RootAuthority.handoff(h.root,r) && Sql.exec(c,s"""UPDATE $t SET retired=?,handoff=?,
        complete_gen=verified_gen+1,complete_token=encode(uuid_send(gen_random_uuid()),'hex'),live_gen=verified_gen+1
        WHERE binding=? AND read_gen=? AND read_token=? AND verified_gen=? AND verified_token=? AND retired IS NULL AND live_gen=verified_gen""",
        r.transition,h.transition,r.reservation.binding.hex,v.readHead.generation,HexFormat.of().formatHex(v.readHead.token.toArray),
        v.verifiedHead.generation,HexFormat.of().formatHex(v.verifiedHead.token.toArray)) == 1,Refusal.TargetChanged)
    }
    def write(): Unit = f.db.transaction(c => demand(Sql.exec(c,s"UPDATE $t SET live_gen=live_gen+1 WHERE retired IS NOT NULL") == 1,Refusal.NotReady))
  }

  // Baseline offline hand-off: H1 records only an intent. Returning it as a disk receipt would be premature.
  private def handoff(root: DiskByteFixture.Root,b: RootBinding,fence: PostgresTransferFence,t: Target,r: Retirement): IO[RootHandoff] =
    Resource.fromAutoCloseable(IO.blocking(root.openExclusive(b))).use { _ =>
      IO.blocking(demand(t.observe == TargetStanding.Verified(r.verified),Refusal.RootAuthority)) *> fence.recordHandoff(b,r)
    }

  test("a hand-off receipt survives reopen as a second name for the binding inode, not just a source intent") {
    installed { (f,root,b,fence) =>
      val frozen = run(fence.freeze(request(Manifest.Placement.Files(b))))
      val t = new Target(f,frozen)
      val reservation = Reservation(frozen,digest("sealed"))
      val retired = run(fence.retire(reservation,t.verify(reservation)))
      val lock = root.path.resolve(FileLayout.ServiceLock)
      def key(p: java.nio.file.Path) = Files.readAttributes(p,classOf[java.nio.file.attribute.BasicFileAttributes],LinkOption.NOFOLLOW_LINKS).fileKey()
      val original = key(lock)
      val h = run(handoff(root,b,fence,t,retired))
      assertEquals(run(fence.rootStanding),(SourceStanding.Retired(retired),Some(RootReceipt.Handoff(h))))
      val stamp = root.path.resolve(".handoff-v1-"+RootAuthority.handoffDigest(b,retired).hex)
      assert(Files.exists(stamp,LinkOption.NOFOLLOW_LINKS))
      assertEquals(key(stamp),key(root.path.resolve(FileLayout.Marker)))
      assertEquals(Files.readAllBytes(stamp).toVector,b.encode.toVector)
      assertEquals(key(lock),original)
      assertEquals(run(handoff(root,b,fence,t,retired)),h)
      t.complete(h); t.write()
      assertEquals(t.observe.asInstanceOf[TargetStanding.Complete].witness.handoff,Some(h))
    }
  }

  // Baseline offline pre-freeze open checks the top level, not the contents of objects/.
  private def inspecting[A](f: PostgresTransferFenceFixture.Fixture,root: DiskByteFixture.Root,b: RootBinding,
    fence: PostgresTransferFence,asked: FreezeRequest)(work: IO[A]): IO[A] =
    Resource.fromAutoCloseable(IO.blocking(root.openExclusive(b))).use(_ => work)

  test("offline inspection vetoes unexplained names without erasing or freezing") {
    installed { (f,root,b,fence) =>
      val asked = request(Manifest.Placement.Files(b))
      val objects = root.path.resolve(FileLayout.Objects)
      val privateDir = PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------"))
      val privateFile = PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------"))
      val shard = Files.createDirectory(objects.resolve("42"),privateDir)
      val id = ObjectId(0x4200000000000000L,7)
      val raw = Array[Byte](63,1,11)
      val freeze = inspecting(f,root,b,fence,asked)(fence.freeze(asked))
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
}
