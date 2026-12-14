package chronicle.storage.transfer

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import chronicle.{Fixtures as _, *}
import chronicle.storage.files.DiskByteFixture
import java.nio.file.{Files, LinkOption, Path}
import java.nio.file.attribute.{BasicFileAttributes, PosixFilePermissions}
import java.util.concurrent.{CompletableFuture, CountDownLatch, FutureTask, TimeUnit}
import java.util.concurrent.atomic.AtomicBoolean
import scala.jdk.CollectionConverters.*
import scala.util.Using
import Manifest.*
import PostgresTransferBlockSeam.DirectoryState
import PostgresTransferFenceFixture.*
import PostgresTransferOrderSeam.{CombinedDirectory, Factory}

final class PostgresTransferTerminalTest extends munit.FunSuite {
  private def run[A](io: IO[A]): A = io.unsafeRunSync()
  private def refuses(code: Refusal)(act: => Any): Unit = assertEquals(intercept[TransferFailure](act).code,code)
  private def load: String = Files.readString(Path.of("/proc/loadavg")).takeWhile(_ != ' ')
  private def timed[A](name: String)(body: => A): A = {
    val before = load; val started = System.nanoTime()
    try body finally println(f"terminal PG case '$name' completed in ${(System.nanoTime()-started)/1e9}%.1f s, load $before -> $load")
  }
  private def source(f: PostgresTransferFenceFixture.Fixture, fence: PostgresTransferFence, base: Path): StoreRetirement =
    new PostgresTransferExport(fence,base,f.db.profiles,f.config.indexingPolicy.defaultEnabled,Bounds.Production,Bounds.Production,None)
  private def names(base: Path): Set[String] = Using.resource(Files.list(base))(_.iterator().asScala.map(_.getFileName.toString).toSet)
  private def inode(path: Path): AnyRef = Files.readAttributes(path,classOf[BasicFileAttributes],LinkOption.NOFOLLOW_LINKS).fileKey()
  private def contents(base: Path): Map[String,Vector[Byte]] = names(base).iterator.map { n =>
    val p = base.resolve(n)
    n -> (if (Files.isRegularFile(p,LinkOption.NOFOLLOW_LINKS)) Files.readAllBytes(p).toVector else Vector(n.length.toByte))
  }.toMap

  // ---- the directory alone (no database): terminal-only cleanup of an authenticated private directory ----

  private object Scratch {
    import BlockDirectoryFixture.*
    val retained = blocked("retained",BlockBytes+1L)
    def decision(of: Frozen = frozen): TransferTerminal = TransferTerminal.Cancelled(ClosedCancellation(NegativeDecision(
      Cancelling(of,Fixtures.id(71)),Disabled(of.request.id,of.request.successor,Fixtures.id(70))),None))
    /** Coverage, a published retained field log, the order directory and one authenticated order artifact. */
    def make(path: Path): Unit = {
      val (dir,storage) = PostgresTransferBlockDirectory.openTogether(path,frozen,kinds)
      Using.resource(dir) { d =>
        storage().createStamped("artifact","artifact")(_ => ())
        val p = parent(Vector(retained._1),false,Vector(retained._2))
        d.record(Kind.Profile,None,bounds,p); d.compare(Kind.Profile,None,bounds,p.read.page); d.publish()
      }
    }
    def finish(path: Path, of: TransferTerminal = decision(), cut: String => Unit = _ => ()): Unit =
      PostgresTransferBlockDirectory.finish(path,of,kinds,cut)
    def lock(path: Path): Path = path.resolve("lock")
  }
  import Scratch.lock

  private final class Stop extends RuntimeException

  test("terminal cleanup resumes at every cut and a second holder never enters; the lock inode never changes") {
    timed("cuts") {
      def attempt(stopAt: Option[Int]): Int = BlockDirectoryFixture.base { path =>
        Scratch.make(path)
        val key = inode(lock(path)); var n = 0
        val cut: String => Unit = { _ =>
          n += 1
          if (n == 1) {
            refuses(Refusal.SourceBusy)(PostgresTransferBlockDirectory.open(path,BlockDirectoryFixture.frozen,BlockDirectoryFixture.kinds))
            refuses(Refusal.SourceBusy)(Scratch.finish(path))
          }
          if (stopAt.contains(n)) throw new Stop
        }
        if (stopAt.nonEmpty) intercept[Stop](Scratch.finish(path,cut = cut)) else Scratch.finish(path,cut = cut)
        // A new process: the decision is recovered from the databases, the evidence is independent of the cut.
        Scratch.finish(path)
        assertEquals(names(path),Set("lock")); assertEquals(inode(lock(path)),key)
        Scratch.finish(path)
        assertEquals(names(path),Set("lock")); assertEquals(inode(lock(path)),key)
        n
      }
      val cuts = attempt(None); assert(cuts > 2,s"cuts=$cuts")
      (1 to cuts).foreach(n => attempt(Some(n)))
    }
  }

  test("a lock-only or empty directory is not repopulated; a replay removes an authenticated file that was created again") {
    BlockDirectoryFixture.base { path =>
      Scratch.finish(path); assertEquals(names(path),Set.empty[String])
      Scratch.make(path); val key = inode(lock(path))
      Scratch.finish(path); assertEquals(names(path),Set("lock"))
      Scratch.finish(path); assertEquals(names(path),Set("lock"))
      // The ordinary open can create coverage in a lock-only directory; the next terminal replay removes it again.
      Using.resource(PostgresTransferBlockDirectory.open(path,BlockDirectoryFixture.frozen,BlockDirectoryFixture.kinds))(_ => ())
      assertEquals(names(path),Set("lock","coverage"))
      Scratch.finish(path); assertEquals(names(path),Set("lock")); assertEquals(inode(lock(path)),key)
    }
  }

  test("another freeze's coverage, a symlink and an unprovable leaf are refused and their bytes survive") {
    import BlockDirectoryFixture.*
    val other = frozen.copy(request = frozen.request.copy(id = FreezeId(Fixtures.id(91))),header = frozen.header.copy(freeze = Fixtures.id(91)))
    base { path =>
      Scratch.make(path); val before = contents(path)
      refuses(Refusal.SourceChanged)(Scratch.finish(path,Scratch.decision(other)))
      assertEquals(contents(path),before)
      // an unprovable leaf (neither a reserved name nor this coverage's pending leaf)
      val stray = path.resolve("pending-stray")
      Files.write(stray,Array[Byte](1,3,7),java.nio.file.StandardOpenOption.CREATE_NEW)
      Files.setPosixFilePermissions(stray,PosixFilePermissions.fromString("rw-------"))
      val withStray = contents(path)
      refuses(Refusal.SourceLayout)(Scratch.finish(path))
      assertEquals(contents(path),withStray)
      Files.delete(stray)
      // a symlinked coverage is not this transfer's file, whatever it points at
      val foreign = Files.createTempFile(path.getParent,"foreign-",".bin")
      try {
        Files.write(foreign,Array[Byte](9,9,9))
        val real = path.resolve("coverage"); val moved = path.resolve("moved")
        Files.move(real,moved); Files.createSymbolicLink(real,foreign)
        refuses(Refusal.SourceLayout)(Scratch.finish(path))
        assertEquals(Files.readAllBytes(foreign).toVector,Vector[Byte](9,9,9))
        assert(Files.isSymbolicLink(real) && Files.exists(moved))
        Files.delete(real); Files.move(moved,real)
        // a symlinked lock
        val key = inode(lock(path)); Files.move(lock(path),path.resolve("lock-moved")); Files.createSymbolicLink(lock(path),foreign)
        refuses(Refusal.SourceLayout)(Scratch.finish(path))
        assertEquals(Files.readAllBytes(foreign).toVector,Vector[Byte](9,9,9))
        Files.delete(lock(path)); Files.move(path.resolve("lock-moved"),lock(path)); assertEquals(inode(lock(path)),key)
        Scratch.finish(path); assertEquals(names(path),Set("lock"))
      } finally Files.deleteIfExists(foreign)
    }
  }

  test("after a replaced lock the decision's cleanup completes; a cleaner on the old inode ends typed or harmless and removes nothing else") {
    import BlockDirectoryFixture.*
    def replace(path: Path): AnyRef = {
      Files.delete(lock(path))
      Files.createFile(lock(path),PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")))
      inode(lock(path))
    }
    base { path =>
      Scratch.make(path)
      val old = PostgresTransferBlockDirectory.open(path,frozen,kinds)
      try {
        val replaced = replace(path)
        val before = contents(path)
        // the holder of the old inode honours no lock, but it cannot act on a directory whose lock it no longer owns
        refuses(Refusal.SourceLayout)(old.cleanup(SourceStanding.Active(frozen.header.archive),
          TargetStanding.Disabled(Disabled(frozen.request.id,frozen.request.successor,Fixtures.id(70)))))
        assertEquals(contents(path),before)
        old.close()
        Scratch.finish(path)
        assertEquals(names(path),Set("lock")); assertEquals(inode(lock(path)),replaced)
      } finally old.close()
    }
    base { path =>
      Scratch.make(path)
      var replaced: AnyRef = null
      // The lock is replaced while the first cleaner is between two of its steps; it ends typed or having removed only
      // what its authentication names, and the next replay finds the directory clean.
      val ended = scala.util.Try(Scratch.finish(path,cut = label => if (replaced == null) replaced = replace(path)))
      ended.failed.foreach { case e: TransferFailure => assertEquals(e.code,Refusal.SourceLayout); case other => throw other }
      Scratch.finish(path)
      assertEquals(names(path),Set("lock")); assertEquals(inode(lock(path)),replaced)
    }
  }

  // ---- with the PostgreSQL source ----

  /** Opens and closes the real preparation, leaving its coverage; returns the block kinds it registered. */
  private def prepared(f: PostgresTransferFenceFixture.Fixture, fence: PostgresTransferFence, frozen: Frozen, base: Path,
    factory: Factory = PostgresTransferOrderDirectory): Set[Kind] = {
    val seen = new java.util.concurrent.atomic.AtomicReference[Set[Kind]](Set.empty)
    val recording = new Factory {
      def open(path: Path, witness: Frozen, blocks: Set[Kind], orders: Set[Kind]): CombinedDirectory = {
        seen.set(blocks); factory.open(path,witness,blocks,orders)
      }
    }
    run(PostgresTransferPreparation.openWith(fence,frozen,base,f.db.profiles,f.config.indexingPolicy.defaultEnabled,None,recording).use(_ => IO.unit))
    seen.get()
  }
  private def withPair[A](f: PostgresTransferFenceFixture.Fixture, fence: PostgresTransferFence)(use: (Fixtures.Pair,SourceStanding.Active) => A): A = {
    val active = run(fence.standing).asInstanceOf[SourceStanding.Active]
    val data = Fixtures.Seed(Fixtures.header(Placement.Store).copy(archive=active.archive),Vector.empty,Map.empty)
    run(Fixtures.observingSource(data,Fixtures.Options(),fence.standing).use(pair => IO.blocking(use(pair,active))))
  }

  test("Active PostgreSQL with a plausible committed negative but no closed cancellation refuses both commands") {
    timed("false negative") { owned { f => DiskByteFixture.fresh { base =>
      f.db.initialize()
      val sourcePort = source(f,current(f.db),base)
      val active = run(sourcePort.standing).asInstanceOf[SourceStanding.Active]
      val data = Fixtures.Seed(Fixtures.header(Placement.Store).copy(archive=active.archive),Vector.empty,Map.empty)
      run(Fixtures.memory(data,Fixtures.Options()).use { other =>
        val asked = request().copy(successor=other.targetId)
        for {
          _ <- other.source.freeze(asked)
          cancel <- other.source.beginCancel(asked.id)
          receipt <- other.target.disable(cancel)
          reopened <- other.reopenTarget
          runner = new StoreMigration(sourcePort,reopened,None,active.archive,asked,Bounds.Production,IO.pure(false),_ => IO.unit)
          forward <- runner.run.attempt
          backward <- runner.cancel.attempt
          stillActive <- sourcePort.standing
          stillDisabled <- reopened.standing(Some(asked.id))
          _ <- IO {
            assertEquals(stillActive,active: SourceStanding)
            assertEquals(stillDisabled,TargetStanding.Disabled(receipt): TargetStanding)
            val refusals = Vector(forward,backward).collect { case Left(f: TransferFailure) => f.code }
            assertEquals(refusals,Vector.fill(2)(Refusal.MissingTerminalEvidence))
          }
        } yield ()
      })
    }}}
  }

  test("a stalled preparation opener cannot recreate coverage after thaw and cleanup") {
    timed("stalled opener") { owned { f => DiskByteFixture.fresh { base =>
      f.db.initialize()
      val fence = current(f.db)
      withPair(f,fence) { (pair,active) =>
        val asked = request().copy(successor=pair.targetId)
        val frozen = run(fence.freeze(asked))
        val entered = new CompletableFuture[Set[Kind]]()
        val release = new CountDownLatch(1)
        val factory = new Factory {
          def open(path: Path,witness: Frozen,blocks: Set[Kind],orders: Set[Kind]): CombinedDirectory = {
            assert(entered.complete(blocks))
            assert(release.await(5,TimeUnit.SECONDS))
            PostgresTransferOrderDirectory.open(path,witness,blocks,orders)
          }
        }
        val stalled = new FutureTask(() => run(PostgresTransferPreparation.openWith(fence,frozen,base,f.db.profiles,
          f.config.indexingPolicy.defaultEnabled,None,factory).use(_ => IO.unit).attempt))
        val worker = new Thread(stalled,"stalled-transfer-preparation")
        worker.setDaemon(true)
        worker.start()
        try {
          entered.get(5,TimeUnit.SECONDS)
          // The stalled acquisition is inside the fence's read exclusion: the decision gets the fence's typed busy answer.
          refuses(Refusal.SourceBusy)(run(fence.beginCancel(asked.id)))
          release.countDown()
          assertEquals(stalled.get(5,TimeUnit.SECONDS),Right(()))
          val c = run(fence.beginCancel(asked.id))
          val d = run(pair.target.disable(c))
          assertEquals(run(fence.thaw(c,d,None)),active: SourceStanding)
          run(source(f,fence,base).finishPreparation(TransferTerminal.Cancelled(ClosedCancellation(NegativeDecision(c,d),None))))
          assertEquals(names(base),Set("lock"))
          // The released runner of the point-1 sequence now meets readFrozen: refused, nothing created.
          val late = PostgresTransferPreparation.openWith(fence,frozen,base,f.db.profiles,f.config.indexingPolicy.defaultEnabled,None,PostgresTransferOrderDirectory)
          refuses(Refusal.SourceChanged)(run(late.use(_ => IO.unit)))
          assertEquals(names(base),Set("lock"))
        } finally {
          release.countDown()
          stalled.get(5,TimeUnit.SECONDS)
          ()
        }
      }
    }}}
  }

  test("the acquisition takes the directory lock without waiting, inside one bounded shared read; a failing step leaves nothing held") {
    timed("acquisition") { owned { f => DiskByteFixture.fresh { base =>
      f.db.initialize()
      val fence = current(f.db)
      withPair(f,fence) { (pair,_) =>
        val asked = request().copy(successor=pair.targetId)
        val frozen = run(fence.freeze(asked))
        def open(factory: Factory) = PostgresTransferPreparation.openWith(fence,frozen,base,f.db.profiles,
          f.config.indexingPolicy.defaultEnabled,None,factory)
        // Stall AFTER the directory is acquired: its lock and the shared fence read are then both held.
        val entered = new CountDownLatch(1); val release = new CountDownLatch(1)
        val holding = new Factory {
          def open(path: Path,witness: Frozen,blocks: Set[Kind],orders: Set[Kind]): CombinedDirectory = {
            val d = PostgresTransferOrderDirectory.open(path,witness,blocks,orders)
            entered.countDown(); release.await(5,TimeUnit.SECONDS); d
          }
        }
        val first = new FutureTask(() => run(open(holding).use(_ => IO.unit).attempt))
        val worker = new Thread(first,"holding-transfer-preparation"); worker.setDaemon(true); worker.start()
        try {
          assert(entered.await(5,TimeUnit.SECONDS))
          // (1) a held directory lock is the existing typed refusal at once, not a wait; its fence read ends with it
          val started = System.nanoTime()
          refuses(Refusal.SourceBusy)(run(open(PostgresTransferOrderDirectory).use(_ => IO.unit)))
          assert((System.nanoTime()-started)/1e9 < 2.0,"the second acquisition waited")
          // (3) the exclusive side holds no directory lock and waits only the fence's own bound
          refuses(Refusal.SourceBusy)(run(fence.beginCancel(asked.id)))
          release.countDown()
          assertEquals(first.get(5,TimeUnit.SECONDS),Right(()))
        } finally { release.countDown(); first.get(5,TimeUnit.SECONDS); () }
        // a step that fails inside the exclusion: no open transaction, no held directory lock
        val broken = new Factory {
          def open(path: Path,witness: Frozen,blocks: Set[Kind],orders: Set[Kind]): CombinedDirectory = throw TransferFailure(Refusal.SourceLayout)
        }
        refuses(Refusal.SourceLayout)(run(open(broken).use(_ => IO.unit)))
        // the exclusive side is not blocked by a leaked transaction
        val c = run(fence.beginCancel(asked.id))
        run(fence.standing)
        assertEquals(run(fence.beginCancel(asked.id)),c)
      }
    }}}
  }

  for (existing <- Vector(false,true)) test(
      s"a directory step that outlives its transaction closes its handle and removes only the coverage it created (${if (existing) "existing" else "fresh"} directory)") {
    timed(s"outlived transaction, existing=$existing") { owned { f => DiskByteFixture.fresh { base =>
      f.db.initialize()
      val fence = current(f.db)
      withPair(f,fence) { (pair,_) =>
        val frozen = run(fence.freeze(request().copy(successor=pair.targetId)))
        val kinds = if (existing) prepared(f,fence,frozen,base) else Set.empty[Kind]
        val before = contents(base)
        val entered = new CountDownLatch(1); val release = new CountDownLatch(1)
        val holding = new Factory {
          def open(path: Path,witness: Frozen,blocks: Set[Kind],orders: Set[Kind]): CombinedDirectory = {
            val d = PostgresTransferOrderDirectory.open(path,witness,blocks,orders)
            entered.countDown(); release.await(5,TimeUnit.SECONDS); d
          }
        }
        val task = new FutureTask(() => run(PostgresTransferPreparation.openWith(fence,frozen,base,f.db.profiles,
          f.config.indexingPolicy.defaultEnabled,None,holding).use(_ => IO.unit).attempt))
        val worker = new Thread(task,"outlived-transfer-preparation"); worker.setDaemon(true); worker.start()
        try {
          assert(entered.await(5,TimeUnit.SECONDS))
          // The transaction ends under the step: the commit that follows the directory step fails.
          Using.resource(f.connection()) { c =>
            Sql.exec(c,"SELECT pg_terminate_backend(pid) FROM pg_stat_activity WHERE datname=current_database() AND pid<>pg_backend_pid() AND state LIKE 'idle in transaction%'")
          }
        } finally release.countDown()
        assert(task.get(5,TimeUnit.SECONDS).isLeft)
        run(fence.standing)
        if (existing) {
          // coverage that was found is kept, whole; the handle was closed: its lock is free
          assertEquals(contents(base),before)
          Using.resource(PostgresTransferBlockDirectory.open(base,frozen,kinds))(d => assert(Set(DirectoryState.Building,DirectoryState.Checking)(d.prepareStep())))
        } else {
          // coverage that this call created is removed before the failure leaves, the lock is kept and free
          assertEquals(names(base),Set("lock"))
          val again = run(PostgresTransferPreparation.openWith(fence,frozen,base,f.db.profiles,
            f.config.indexingPolicy.defaultEnabled,None,PostgresTransferOrderDirectory).use(_ => IO.unit).attempt)
          assertEquals(again,Right(()))
        }
      }
    }}}
  }

  /** A source that refuses the committing steps that a replay of a terminal transfer must not repeat. */
  private class Replay(base: StoreRetirement) extends StoreRetirement {
    export base.{standing,finishPreparation}
    def terminalEvidence(id: FreezeId): IO[SourceTerminalEvidence] = base.terminalEvidence(id)
    def freeze(r: FreezeRequest): IO[Frozen] = IO.raiseError(new AssertionError("terminal replay froze again"))
    def beginCancel(id: FreezeId): IO[Cancelling] = IO.raiseError(new AssertionError("terminal replay began a cancellation"))
    def thaw(c: Cancelling, d: Disabled, reclaim: Option[RootReclaim]): IO[SourceStanding] = IO.raiseError(new AssertionError("terminal replay thawed again"))
    def retire(r: Reservation, v: Verified): IO[Retirement] = IO.raiseError(new AssertionError("terminal replay retired"))
    def exporting[A](bounds: Bounds)(work: ExportView => IO[A]): IO[A] = IO.raiseError(new AssertionError("terminal replay exported"))
  }

  private def loseThaw(f: PostgresTransferFenceFixture.Fixture, c: Cancelling, d: Disabled): Unit = {
    import java.lang.reflect.{InvocationTargetException, Proxy}
    import java.sql.{Connection, DriverManager, SQLException}
    import java.util.Properties
    val fired = new AtomicBoolean(false)
    val factory = new ponygirls.runtime.JdbcConnectionFactory {
      def open(url: String, props: Properties): Connection = {
        val conn = DriverManager.getConnection(url,props)
        Proxy.newProxyInstance(classOf[Connection].getClassLoader,Array[Class[?]](classOf[Connection]),(_,m,args) => {
          if (m.getName == "commit" && fired.compareAndSet(false,true)) {
            conn.commit(); conn.close()
            throw new SQLException("lost fixture reply","08006")
          }
          try m.invoke(conn,Option(args).getOrElse(Array.empty[Object])*) catch { case e: InvocationTargetException => throw e.getCause }
        }).asInstanceOf[Connection]
      }
    }
    Using.resource(Database.withFactory(f.config,f.db.profiles,factory))(db =>
      assertEquals(intercept[StorageFailure](run(current(db).thaw(c,d,None))).failureClass,StorageFailureClass.Unavailable))
    assert(fired.get())
  }

  test("a lost thaw COMMIT reply: a restarted runner needs the archived winner before any cleanup, then decides nothing again") {
    timed("lost thaw") { owned { f => DiskByteFixture.fresh { base =>
      f.db.initialize()
      val fence = current(f.db)
      withPair(f,fence) { (pair,active) =>
        val asked = request().copy(successor=pair.targetId)
        val frozen = run(fence.freeze(asked))
        prepared(f,fence,frozen,base)
        assert(names(base).contains("coverage"))
        val key = inode(lock(base))
        val c = run(fence.beginCancel(asked.id))
        val d = run(pair.target.disable(c))
        loseThaw(f,c,d)
        f.reopened { restart =>
          val fresh = source(f,restart,base)
          val real = run(pair.reopenTarget)
          def withNegative(replace: Option[NegativeDecision] => Option[NegativeDecision]) = new StoreImport {
            export real.{standing,exporting,preflight,reserve,journal,committed,commit,fill,verifyAt,complete}
            def disable(c: Cancelling): IO[Disabled] = IO.raiseError(new AssertionError("terminal replay called Disable"))
            def negativeDecision(id: FreezeId): IO[Option[NegativeDecision]] = real.negativeDecision(id).map(replace)
          }
          def runner(source: StoreRetirement, target: StoreImport) =
            new StoreMigration(source,target,None,active.archive,asked,Bounds.Production,IO.pure(false),_ => IO.unit)
          val kept = contents(base)
          // The target's winning cancellation replaced with its Disabled fields unchanged: no success, no unlinking.
          val changed = withNegative(_.map(n => n.copy(cancelling = n.cancelling.copy(transition = uuid()))))
          refuses(Refusal.Disabled)(run(runner(new Replay(fresh),changed).run))
          refuses(Refusal.Disabled)(run(runner(new Replay(fresh),changed).cancel))
          assertEquals(contents(base),kept)
          // The source's archived cancellation replaced: likewise.
          val swapped = new Replay(fresh) {
            override def terminalEvidence(id: FreezeId): IO[SourceTerminalEvidence] = fresh.terminalEvidence(id).map(e =>
              e.copy(cancellation = e.cancellation.map(q => q.copy(negative = q.negative.copy(cancelling = q.negative.cancelling.copy(transition = uuid()))))))
          }
          refuses(Refusal.Disabled)(run(runner(swapped,withNegative(identity)).run))
          assertEquals(contents(base),kept)
          // The exact committed evidence of both sides is the decision; neither Disable nor thaw runs again.
          val answer = StoreMigration.Result.Cancelled(ClosedCancellation(NegativeDecision(c,d),None))
          assertEquals(run(runner(new Replay(fresh),withNegative(identity)).run),answer)
          assertEquals(names(base),Set("lock")); assertEquals(inode(lock(base)),key)
          assertEquals(run(runner(new Replay(fresh),withNegative(identity)).cancel),answer)
          assertEquals(names(base),Set("lock")); assertEquals(inode(lock(base)),key)
          // After the terminal decision the source refuses every further step of this freeze, by type.
          refuses(Refusal.SourceChanged)(run(fresh.freeze(asked)))
          refuses(Refusal.WrongRetirement)(run { val stale = Reservation(frozen,digest("detached prospective seal")); fresh.retire(stale,proof(stale)) })
          refuses(Refusal.SourceChanged)(run(PostgresTransferPreparation.openWith(restart,frozen,base,f.db.profiles,
            f.config.indexingPolicy.defaultEnabled,None,PostgresTransferOrderDirectory).use(_ => IO.unit)))
          assertEquals(names(base),Set("lock"))
        }
      }
    }}}
  }

  test("terminal cleanup holds the directory's lock and no fence lock; it reads no fence state") {
    timed("no fence lock") { owned { f => DiskByteFixture.fresh { base =>
      f.db.initialize()
      val fence = current(f.db)
      withPair(f,fence) { (pair,active) =>
        val asked = request().copy(successor=pair.targetId)
        val frozen = run(fence.freeze(asked))
        val kinds = prepared(f,fence,frozen,base)
        val c = run(fence.beginCancel(asked.id)); val d = run(pair.target.disable(c))
        assertEquals(run(fence.thaw(c,d,None)),active: SourceStanding)
        var observed = 0
        // Every decision of the exclusive side must pass while the cleaner holds the directory: it holds no fence lock.
        PostgresTransferBlockDirectory.finish(base,TransferTerminal.Cancelled(ClosedCancellation(NegativeDecision(c,d),None)),kinds,
          _ => { assertEquals(run(fence.standing),active: SourceStanding); observed += 1 })
        assert(observed > 0)
        assertEquals(names(base),Set("lock"))
      }
    }}}
  }
}
