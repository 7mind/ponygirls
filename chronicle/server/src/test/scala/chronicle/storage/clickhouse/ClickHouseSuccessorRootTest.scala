package chronicle.storage.clickhouse

import cats.effect.{IO, Resource}
import chronicle.storage.files.{DiskByteFixture, FileLayout, RootBinding, Sha256}
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import java.lang.management.ManagementFactory
import java.nio.file.{Files, Path}
import java.util.UUID
import ponygirls.clickhouse.{Engines, RuntimeInventory as Physical}

final class ClickHouseSuccessorRootTest extends ClickHouseTransferFixture {
  import ClickHouseTransferRows.{given, *}

  private val base = profile.preferred
  private val space: Record.Space = Record.Space(base.embedding.id, base.embedding.dimensions, Value.SemanticJson(base.embedding.json))
  private val registry = Vector(space, Record.Profile(base.profile, space.id, base.policy.toString, Value.SemanticJson(base.descriptor))) ++
    deployment.users.map(u => Record.OwnerTarget(u.id, base.profile, 7L))

  private def timed[A](name: String)(work: => A): A = {
    val host = ManagementFactory.getOperatingSystemMXBean
    val load = host.getSystemLoadAverage
    val from = System.nanoTime()
    try work finally println(f"successor $name%s: ${(System.nanoTime() - from) / 1e9}%.3f s; load $load%.2f -> ${host.getSystemLoadAverage}%.2f")
  }

  private final class Archive(val f: ClickHouseFixture) {
    val cfg = Engines.config(f.db, Engines.Units)
    val engine = f.engine()
    val physical = new Physical(f.db.direct, f.db.name, Engines.Units)
    val id = TargetId(physical.identity(), f.db.name, Backend.ClickHouse)
    val store = new FrozenMemory(id, authority ++ registry)
    val control: Resource[IO, StoreImport] = ClickHouseTransfer.resource(cfg, deployment, Placement.Store, digest, digest, digest, batches)
    def enter(dir: DiskByteFixture.Root, root: RootBinding): Resource[IO, ClickHouseFilePlacement] =
      ClickHouseSuccessorRoot.resource(cfg, deployment, digest, digest, digest, batches, dir.location, root)

    def standing: TargetStanding = run(control.use(_.standing(None)))
    def initial(t: StoreImport): Unit = { run(t.reserve(store.admit(t))); () }

    def files(root: RootBinding): Reservation = {
      val p = Placement.Files(root)
      val frozen = store.frozen
      val r = Reservation(Frozen(frozen.request.copy(placement = p), frozen.header.copy(archive = root.archive, placement = p)), store.reservation.root)
      run(engine.write { view =>
        val prior = lookup(view, State, RunKey)
        val binding = Digest.hash(utf8(r.binding.hex + ":" + prior.columns.a1.mkString(","))).hex
        view.put(state(r, serving = false))
        view.put(prior.copy(columns = prior.columns.copy(s1 = binding)))
        view.put(empty(State, Approved).copy(body = r.binding.hex))
        setProgress(view, Progress(Progress.Initial.sequence, Phase.Ready))
      })
      r
    }

    def verified(read: NativeHead): Verified = {
      run(engine.write(_.put(verifiedRow(read))))
      standing match { case TargetStanding.Verified(v) => v; case _ => fail("not Verified") }
    }
    def complete(r: Retirement, handoff: Option[RootHandoff]): Complete = {
      run(engine.write { view =>
        view.put(data(CompleteEvent, Archive, CompleteAt(r.transition, handoff.map(_.transition))))
        view.put(state(r.reservation, serving = true))
        view.put(LayoutRow.row(ChronicleKinds.LayoutVersion))
      })
      standing match { case TargetStanding.Complete(c) => c; case _ => fail("not Complete") }
    }
    def readHead: NativeHead = {
      val h = physical.current().getOrElse(fail("no native commit"))
      NativeHead(id, h.sequence, utf8(h.id))
    }
    def install(root: RootBinding, ready: Boolean): Unit =
      run(engine.write(_.put(ClickHouseFileRows.rootRow(ClickHouseFileRows.Root(root, ready)))))
  }

  private def archiveWithFiles(name: String)(work: (Archive, DiskByteFixture.Root, RootBinding, Verified) => Unit): Unit = timed(name) {
    ClickHouseFixture { f => DiskByteFixture.bound { (dir, root) =>
      val a = new Archive(f)
      run(a.control.use(t => IO.blocking(a.initial(t))))
      a.files(root)
      a.install(root, ready = true)
      work(a, dir, root, a.verified(a.readHead))
    }}
  }

  private def stamp(dir: DiskByteFixture.Root, root: RootBinding, retired: Retirement): Unit =
    dir.publishHandoff(root, Sha256(RootAuthority.handoffDigest(root, retired).hex))

  test("a handed-off ClickHouse root excludes even shared locks in a separate process until release") {
    archiveWithFiles("ClickHouse process exclusion") { (a, dir, root, verified) =>
      val retired = retire(verified)
      stamp(dir, root, retired)
      a.complete(retired, Some(RootAuthority.handoff(root, retired)))
      val probe = SuccessorRootLockProbe.on(dir.path)
      run(a.enter(dir, root).use(_ => IO.blocking(probe.assertAvailable(shared = true, available = false))))
      probe.assertAvailable(shared = true, available = true)
    }
  }
}

private[storage] object SuccessorRootLockProbe {
  def on(root: Path): Probe = {
    val lock = root.resolve(FileLayout.ServiceLock)
    new Probe(lock, fileId(lock))
  }

  private def fileId(lock: Path): String = s"${Files.getAttribute(lock, "unix:dev")}:${Files.getAttribute(lock, "unix:ino")}"

  final class Probe(path: Path, expected: String) extends munit.Assertions {
    def assertAvailable(shared: Boolean, available: Boolean): Unit = {
      val cp = getClass.getClassLoader match {
        case urls: java.net.URLClassLoader => urls.getURLs.map(url => Path.of(url.toURI).toString).mkString(java.io.File.pathSeparator)
        case _ => System.getProperty("java.class.path")
      }
      val process = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString, "-cp", cp,
        SuccessorRootLockProbe.getClass.getName.stripSuffix("$"), path.toString, expected, shared.toString).inheritIO().start()
      try assertEquals(process.waitFor(), if (available) 0 else Contended)
      finally if (process.isAlive) { process.destroyForcibly(); process.waitFor(); () }
    }
  }

  private val Contended = 2
  def main(args: Array[String]): Unit = {
    val path = Path.of(args(0))
    require(fileId(path) == args(1), "probe was not given the held service inode")
    val taken = scala.util.Using.resource(java.nio.channels.FileChannel.open(path,
      java.nio.file.StandardOpenOption.READ, java.nio.file.StandardOpenOption.WRITE)) { channel =>
      val shared = args(2).toBoolean
      Option(channel.tryLock(0L, Long.MaxValue, shared)).exists { lock =>
        try { require(lock.isShared == shared, "unexpected lock mode"); true } finally lock.release()
      }
    }
    if (!taken) sys.exit(Contended)
  }
}
