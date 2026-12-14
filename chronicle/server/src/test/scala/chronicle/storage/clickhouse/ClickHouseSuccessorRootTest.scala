package chronicle.storage

package clickhouse {
  import cats.effect.{IO, Resource}
  import chronicle.storage.files.{BoundedBlocks, ByteFailure, DiskByteFixture, FileLayout, OwnerIdentity, OwnerScope,
    RootBinding, Sha256, Shard, WriterGeneration, WriterToken}
  import chronicle.storage.transfer.*
  import chronicle.storage.transfer.Manifest.{Kind as LogicalKind, *}
  import java.lang.management.ManagementFactory
  import java.nio.file.{Files, Path}
  import java.util.UUID
  import java.util.concurrent.CountDownLatch
  import java.util.concurrent.atomic.AtomicInteger
  import java.nio.charset.StandardCharsets.UTF_8
  import java.util.concurrent.atomic.AtomicBoolean
  import ponygirls.clickhouse.{Columns, EngineConfig, Engines, Fault, FaultProxy, Planted, Row, RuntimeInventory as Physical, UnitLimits, WireLost}
  import scala.jdk.CollectionConverters.*
  import scala.util.Using

  final class ClickHouseSuccessorRootTest extends ClickHouseTransferFixture {
    import ClickHouseTransferRows.{given, *}

    private val base = profile.preferred
    private val space: Record.Space = Record.Space(base.embedding.id, base.embedding.dimensions, Value.SemanticJson(base.embedding.json))
    private val registry = Vector(space, Record.Profile(base.profile, space.id, base.policy.toString, Value.SemanticJson(base.descriptor))) ++
      deployment.users.map(u => Record.OwnerTarget(u.id, base.profile, 7L))
    // The importer's default composition registers the Search family, whose admission requires one account fact for
    // each enabled user and one member fact for each member, in both namespaces (as ClickHouseTransferSearchDispatchTest).
    private val admission = Vector(chronicle.SessionProjection.headsNamespace, chronicle.SessionProjection.piecesNamespace).flatMap { ns =>
      Record.AdmissionAccount(ns, "owner") +: Vector("owner", "reserved").map(user => Record.AdmissionMember(ns, user, group.toString))
    }

    import SuccessorRootLockProbe.timed

    private def emptyManifest(header: Header): SealedManifest = seal(header, LogicalKind.values.toVector.map(k => summarize(k, Vector.empty)))

    private final class Archive(val f: ClickHouseFixture) {
      val cfg = Engines.config(f.db, Engines.Units)
      val engine = f.engine()
      val physical = new Physical(f.db.direct, f.db.name, Engines.Units)
      val id = TargetId(physical.identity(), f.db.name, Backend.ClickHouse)
      val store = new FrozenMemory(id, authority ++ registry ++ admission)
      def controlFor(placement: Placement): Resource[IO, StoreImport] =
        ClickHouseTransfer.resource(cfg, deployment, placement, digest, digest, digest, batches, false)
      val control: Resource[IO, StoreImport] = controlFor(Placement.Store)
      // What the rows were planted as: a Files archive is observed by the importer of its own placement.
      private var placed: Placement = Placement.Store
      def enter(dir: DiskByteFixture.Root, root: RootBinding): Resource[IO, ClickHouseFilePlacement] =
        enterVia(cfg, dir, root)
      def enterVia(endpoint: EngineConfig, dir: DiskByteFixture.Root, root: RootBinding): Resource[IO, ClickHouseFilePlacement] =
        ClickHouseSuccessorRoot.resource(endpoint, deployment, digest, digest, digest, batches, false, dir.location, root)

      def standing: TargetStanding = run(controlFor(placed).use(_.standing(None)))
      def initial(t: StoreImport): Unit = { run(t.reserve(store.admit(t))); () }

      def filesReservation(root: RootBinding): Reservation = {
        val p = Placement.Files(root)
        val frozen = store.frozen
        val header = frozen.header.copy(archive = root.archive, placement = p)
        Reservation(Frozen(frozen.request.copy(placement = p), header), emptyManifest(header).root)
      }
      /** Plants a Files reservation over the Store run that `initial` reserved, by rewriting these rows through the
        * engine: State/Archive (the Files reservation, not serving), the run row's identity and binding, State/Approved, the Ready
        * progress. `install` plants the ready root row and `verified` the Verified event; nothing else is planted. */
      def files(root: RootBinding): Reservation = {
        val r = filesReservation(root)
        // The run row of a Files archive carries the identity of the Files composition, not the Store's that `initial` reserved.
        val identity = ClickHouseTransfer.filesIdentity(engine, physical, cfg, deployment, root, digest, digest, digest, batches, false)
        placed = Placement.Files(root)
        run(engine.write { view =>
          val prior = lookup(view, State, RunKey)
          val binding = Digest.hash(utf8(r.binding.hex + ":" + prior.columns.a1.mkString(","))).hex
          view.put(state(r, serving = false))
          view.put(prior.copy(body = identity, columns = prior.columns.copy(s1 = binding)))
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
      def event(done: Complete): String = s"kind = '$CompleteEvent' AND key = '$Archive' AND seq = ${done.head.generation}"
      def removeHeader(done: Complete): Unit =
        f.db.command(s"ALTER TABLE control DELETE WHERE kind = 'commit' AND seq = ${done.head.generation} SETTINGS mutations_sync = 2")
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

    private def deny(a: Archive, dir: DiskByteFixture.Root, root: RootBinding): Unit =
      refused(Refusal.RootAuthority)(run(a.enter(dir, root).use(_ => IO(fail("delivered a placement")))))

    test("the historical completion reopens after a normal commit and reads inherited bytes") {
      archiveWithFiles("historical completion") { (a, dir, root, verified) =>
        val data = "inherited".getBytes(java.nio.charset.StandardCharsets.UTF_8)
        val token = WriterToken(OwnerIdentity(UUID.randomUUID(), OwnerScope.Writer, UUID.randomUUID()),
          WriterGeneration(UUID.randomUUID()), Shard(83))
        val id = Using.resource(dir.open(root)) { disk =>
          disk.withStaging(token)(disk.put(token, BoundedBlocks(data.length.toLong, None, Iterator.single(data))).id)
        }
        val retired = retire(verified)
        stamp(dir, root, retired)
        val complete = a.complete(retired, Some(RootAuthority.handoff(root, retired)))
        val security = a.f.storage(a.engine)
        security.writing(_.put(EpochRow.row(ChronicleKinds.SecurityKey, 71L)))
        assertEquals(security.security(), 71L)
        assert(a.readHead.generation > complete.head.generation)
        a.removeHeader(complete)
        assertEquals(a.standing, TargetStanding.Complete(complete))
        val closed = run(a.enter(dir, root).use(p => IO.blocking {
          assertEquals(p.bytes.read(id, 0, data.length).toVector, data.toVector)
          p
        }))
        intercept[ByteFailure.Binding](closed.bytes.read(id, 0, data.length))
      }
    }

    test("a link alone or completion alone, a copied marker and independent non-ready, wrong or absent root rows refuse") {
      archiveWithFiles("contradictory placement and stamp") { (a, dir, root, verified) =>
        val r = retire(verified)
        val marker = dir.path.resolve(FileLayout.Marker)
        val before = Using.resource(Files.list(dir.path))(_.iterator().asScala.toSet)
        stamp(dir, root, r)
        val added = Using.resource(Files.list(dir.path))(_.iterator().asScala.toSet) -- before
        assertEquals(added.size, 1)
        val link = added.head
        deny(a, dir, root) // Verified and the actual hard link, but no Complete.
        Files.delete(link)
        a.complete(r, Some(RootAuthority.handoff(root, r)))
        deny(a, dir, root)
        assert(!Files.exists(link))
        Files.copy(marker, link)
        deny(a, dir, root)
        Files.delete(link)
        stamp(dir, root, r)
        Using.resource(ClickHouseFilesystemAdapter.diskSelection(dir)) { ordinary =>
          intercept[ByteFailure.Binding](ordinary.activate(a.f.storage(a.engine)))
        }
        ClickHouseFixture { empty =>
          val unopened = new Archive(empty)
          deny(unopened, dir, root)
          assertEquals(run(unopened.engine.laidOut), ponygirls.clickhouse.EngineTables(control = false, incarnation = false))
        }
        a.install(root, ready = false)
        deny(a, dir, root)
        a.install(root.copy(archive = UUID.randomUUID()), ready = true)
        deny(a, dir, root)
        run(a.engine.write(_.delete(ChronicleKinds.FileRoot.name, ClickHouseFileRows.RootKey)))
        deny(a, dir, root)
        a.install(root, ready = true)
        run(a.enter(dir, root).use(_ => IO.unit))
      }
    }

    test("a missing or duplicate physical completion event cannot witness admission") {
      archiveWithFiles("missing and duplicate completion") { (a, dir, root, verified) =>
        val r = retire(verified)
        stamp(dir, root, r)
        val c = a.complete(r, Some(RootAuthority.handoff(root, r)))
        val event = a.event(c)
        Planted.unfenced(a.f.db) {
          a.f.db.command(s"INSERT INTO control SELECT * FROM control WHERE $event SETTINGS insert_deduplicate = 0")
        }
        deny(a, dir, root)
        a.f.db.command(s"ALTER TABLE control DELETE WHERE $event SETTINGS mutations_sync = 2")
        deny(a, dir, root)
        SuccessorRootLockProbe.on(dir.path).assertAvailable(shared = false, available = true)
      }
    }

    test("a row policy hiding a second completion event cannot authorize the stamped root") {
      archiveWithFiles("hidden duplicate completion") { (a, dir, root, verified) =>
        val r = retire(verified)
        stamp(dir, root, r)
        val done = a.complete(r, Some(RootAuthority.handoff(root, r)))
        val duplicate = UUID.randomUUID()
        val db = a.f.db
        Planted.unfenced(db) {
          db.command(s"INSERT INTO control SELECT * REPLACE ('$duplicate' AS commit_id) FROM control WHERE ${a.event(done)} SETTINGS insert_deduplicate = 0")
        }
        deny(a, dir, root)
        val policy = "hide_" + UUID.randomUUID().toString.replace("-", "")
        db.command(s"CREATE ROW POLICY $policy ON ${db.name}.control FOR SELECT USING commit_id != '$duplicate' TO CURRENT_USER")
        try {
          assertEquals(a.standing, TargetStanding.Complete(done))
          deny(a, dir, root)
        } finally db.command(s"DROP ROW POLICY $policy ON ${db.name}.control")
      }
    }

    test("an event-only token rewrite before acquisition disagrees with the serving reservation after header collection") {
      archiveWithFiles("stable event-only rewrite") { (a, dir, root, verified) =>
        val r = retire(verified)
        stamp(dir, root, r)
        val done = a.complete(r, Some(RootAuthority.handoff(root, r)))
        a.f.storage(a.engine).writing(_.put(EpochRow.row(ChronicleKinds.SecurityKey, 71L)))
        a.removeHeader(done)
        a.f.db.command(s"ALTER TABLE control UPDATE commit_id = '${UUID.randomUUID()}' WHERE ${a.event(done)} SETTINGS mutations_sync = 2")
        val after = a.standing match { case TargetStanding.Complete(c) => c; case _ => fail("not Complete") }
        assertEquals(after.head.generation, done.head.generation)
        assertNotEquals(after.head.token, done.head.token)
        deny(a, dir, root)
      }
    }

    test("a serving reservation witness beyond the read's answer bound refuses by limit") {
      archiveWithFiles("oversized serving witness") { (a, dir, root, verified) =>
        val r = retire(verified)
        stamp(dir, root, r)
        val done = a.complete(r, Some(RootAuthority.handoff(root, r)))
        a.f.db.command(s"ALTER TABLE control UPDATE commit_id = repeat('x', 8192) WHERE kind = '$State' AND key = '$Archive' AND seq = ${done.head.generation} SETTINGS mutations_sync = 2")
        assertEquals(a.standing, TargetStanding.Complete(done))
        refused(Refusal.Limit)(run(a.enter(dir, root).use(_ => IO(fail("delivered a placement")))))
      }
    }

    private def duringSecondObservation(a: Archive, dir: DiskByteFixture.Root, root: RootBinding)(change: => Unit): Unit =
      Using.resource(new FaultProxy(a.f.db.server.uri)) { proxy =>
        val parked = new CountDownLatch(1)
        val go = new CountDownLatch(1)
        // Standing and the physical witness each read the event once before the service lock is taken.
        val reads = new AtomicInteger
        proxy.arm(call => call.text.startsWith("SELECT seq, commit_id FROM control WHERE kind = ") &&
          call.parameter("param_k").contains(CompleteEvent) && reads.incrementAndGet() == 3, Fault.Pause(parked, go))
        val use = a.enterVia(a.cfg.copy(endpoint = a.cfg.endpoint.copy(uri = proxy.uri)), dir, root)
          .use(_ => IO(fail("delivered a changed placement")))
        run(Resource.make(use.attempt.start)(_.cancel).use { fiber =>
          IO.blocking {
            try { Engines.await(parked); change } finally go.countDown()
          } *> fiber.joinWithNever.flatMap(result => IO {
            assertEquals(result.left.toOption.collect { case e: TransferFailure => e.code }, Some(Refusal.RootAuthority))
          })
        })
        SuccessorRootLockProbe.on(dir.path).assertAvailable(shared = false, available = true)
      }

    test("remapping the ready root or changing just the historical token during acquisition refuses and releases the inode") {
      archiveWithFiles("evidence changes under exclusion") { (a, dir, root, verified) =>
        val r = retire(verified)
        stamp(dir, root, r)
        val done = a.complete(r, Some(RootAuthority.handoff(root, r)))
        duringSecondObservation(a, dir, root) {
          SuccessorRootLockProbe.on(dir.path).assertAvailable(shared = true, available = false)
          a.install(root.copy(archive = UUID.randomUUID()), ready = true)
        }
        a.install(root, ready = true)
        a.removeHeader(done)
        duringSecondObservation(a, dir, root) {
          a.f.db.command(s"ALTER TABLE control UPDATE commit_id = '${UUID.randomUUID()}' WHERE ${a.event(done)} SETTINGS mutations_sync = 2")
        }
        val after = a.standing match { case TargetStanding.Complete(c) => c; case _ => fail("not Complete") }
        assertEquals(after.head.generation, done.head.generation)
        assertNotEquals(after.head.token, done.head.token)
      }
    }

    test("Store placement decodes the production and fixture transition blocks with the same relationships") {
      SuccessorRootLockProbe.timed("Store control") {
        def shape(plant: Boolean) = ClickHouseFixture { f =>
          val a = new Archive(f)
          run(a.control.use { t => IO.blocking {
            a.initial(t)
            val observed = Option.unless(plant)(ready(t, a.store))
            val read = observed.fold(a.readHead)(_.readHead)
            val verified = observed.fold(a.verified(read))(proof => run(t.verifyAt(a.store.reservation, proof)))
            val saved = run(t.standing(None)) match { case TargetStanding.Verified(v) => v; case _ => fail("not Verified") }
            val r = retire(verified)
            if (plant) a.complete(r, None) else run(t.complete(verified, r, None))
            val done = run(t.standing(None)) match { case TargetStanding.Complete(c) => c; case _ => fail("not Complete") }
            assertEquals(saved.reservation, a.store.reservation)
            assertEquals(saved.readHead, read)
            assertEquals(done.verified, saved)
            assertEquals(done.retirement, r)
            (saved.verifiedHead.generation - read.generation, done.head.generation - saved.verifiedHead.generation,
              done.head.target == a.id, done.handoff.nonEmpty)
          }})
        }
        assertEquals(shape(plant = true), shape(plant = false))
      }
    }

    private def noFiles(at: ExportWitness): ExportView = new ExportView {
      val witness: ExportWitness = at
      def requireUnchanged = IO.unit
      def validateClosure = IO.unit
      def page(kind: LogicalKind, after: Option[Cursor]) = IO.pure(Page(Vector.empty, None))
      def fileWindow(file: FileId, offset: Long, length: Int): IO[Bytes] = IO(fail("no file windows"))
    }

    test("product verify and preflight still refuse Files with matching witnesses") {
      archiveWithFiles("Files verify and preflight refusal") { (a, _, root, verified) =>
        val r = verified.reservation
        run(a.controlFor(Placement.Files(root)).use(t => IO.blocking {
          val before = run(t.standing(None))
          assertEquals(before, TargetStanding.Verified(verified))
          val scan = ReadbackWitness.scan(emptyManifest(r.frozen.header), noFiles(ExportWitness.Target(r, verified.readHead)), batches)
          refused(Refusal.Placement)(run(scan.flatMap(t.verifyAt(r, _)).void))
          assertEquals(run(t.standing(None)), before)
        }))
        ClickHouseFixture { empty =>
          val unopened = new Archive(empty)
          val asked = unopened.filesReservation(root)
          val pristine = run(unopened.controlFor(Placement.Files(root)).use(_.standing(None)))
          assert(pristine.isInstanceOf[TargetStanding.Empty])
          refused(Refusal.Placement)(run(unopened.controlFor(Placement.Files(root)).use(_.preflight(asked, emptyManifest(asked.frozen.header), noFiles(ExportWitness.Source(asked.frozen))).void)))
          assertEquals(run(unopened.controlFor(Placement.Files(root)).use(_.standing(None))), pristine)
          assertEquals(run(unopened.engine.laidOut), ponygirls.clickhouse.EngineTables(control = false, incarnation = false))
        }
      }
    }

    private def image(a: Archive) = a.f.db.rows("SELECT seq, kind, key, commit_id, deleted, body, s1 FROM control ORDER BY seq, kind, key, commit_id")
      .map(r => (r.whole("seq"), r.text("kind"), r.text("key"), r.text("commit_id"), r.whole("deleted"), r.text("body"), r.text("s1")))
    /** The rows of one committed block, read back raw, as the engine charges them: versions (rows and the header) and bytes. */
    private def block(a: Archive, done: Complete): Vector[Row] =
      a.f.db.rows(s"SELECT kind, key, body, s1, s2, a1, a2 FROM control WHERE seq = ${done.head.generation} AND kind != 'commit'")
        .map(r => Row(r.text("kind"), r.text("key"), r.text("body"), Columns.empty.copy(s1 = r.text("s1"), s2 = r.text("s2"), a1 = r.texts("a1"), a2 = r.texts("a2"))))
    private def charge(rows: Vector[Row]) = (rows.size + 1L, rows.iterator.map(Measure.of).sum + Measure.HeaderBytes, rows.map(RawFiles.maxControlLine).max)
    private def storeVerified(f: ClickHouseFixture)(work: (Archive, Verified) => Unit): Unit = {
      val a = new Archive(f)
      run(a.control.use(t => IO.blocking(a.initial(t))))
      work(a, a.verified(a.readHead))
    }

    test("Files Complete takes exactly the hand-off of this Verified state's retirement; every other call changes nothing") {
      archiveWithFiles("Files completion refusals") { (a, _, root, verified) =>
        val files = Placement.Files(root)
        val retired = retire(verified)
        val exact = RootAuthority.handoff(root, retired)
        def keeps(code: Refusal, control: Resource[IO, StoreImport] = a.controlFor(files), retirement: Retirement = retired,
            handoff: Option[RootHandoff] = Some(exact)): Unit = {
          val before = (a.readHead, image(a), a.standing)
          refused(code)(run(control.use(_.complete(verified, retirement, handoff))))
          assertEquals((a.readHead, image(a), a.standing), before)
        }
        // A retirement of another Verified state or reservation: WrongRetirement, whatever hand-off comes with it.
        keeps(Refusal.WrongRetirement, retirement = retired.copy(verified = verified.copy(readHead = verified.readHead.copy(generation = 1L))))
        keeps(Refusal.WrongRetirement, retirement = retired.copy(reservation = verified.reservation.copy(root = digest)))
        // The right retirement with no hand-off, with another transition, or with that of another retirement: false authority.
        keeps(Refusal.RootAuthority, handoff = None)
        keeps(Refusal.RootAuthority, handoff = Some(exact.copy(transition = UUID.randomUUID())))
        keeps(Refusal.RootAuthority, handoff = Some(RootAuthority.handoff(root, retire(verified))))
        // Another selected placement or indexing default does not complete this archive.
        keeps(Refusal.Placement, control = a.controlFor(Placement.Store))
        keeps(Refusal.Placement, control = a.controlFor(Placement.Files(root.copy(archive = UUID.randomUUID()))))
        keeps(Refusal.Deployment, control = ClickHouseTransfer.resource(a.cfg, deployment, files, digest, digest, digest, batches, true))
        // Only the head moves after Verified: the stored Verified state is no longer the head's.
        a.install(root, ready = false)
        assert(a.readHead.generation > verified.verifiedHead.generation)
        keeps(Refusal.TargetChanged)
        assertEquals(a.standing, TargetStanding.Verified(verified))
      }
    }

    test("an exact Files Complete is one block with the hand-off; a Store Complete takes none") {
      archiveWithFiles("Files completion") { (a, _, root, verified) =>
        val retired = retire(verified)
        val exact = RootAuthority.handoff(root, retired)
        val done = run(a.controlFor(Placement.Files(root)).use(_.complete(verified, retired, Some(exact))))
        assertEquals((done.verified, done.retirement, done.handoff), (verified, retired, Some(exact)))
        assertEquals(a.readHead, done.head) // the completion is the newest commit: one block, none after it
        val stored = a.f.db.rows(s"SELECT body FROM control WHERE ${a.event(done)}").map(r => unpack[CompleteAt](r.text("body")))
        assertEquals(stored, Vector(CompleteAt(retired.transition, Some(exact.transition))))
        assertEquals(block(a, done).map(_.kind).toSet, Set(CompleteEvent, State, ChronicleKinds.Layout.name))
        assertEquals(a.standing, TargetStanding.Complete(done))
        println(s"Files Complete: read head ${verified.readHead.generation}, Verified head ${verified.verifiedHead.generation}, Complete head ${done.head.generation}")
        ClickHouseFixture { f => storeVerified(f) { (s, v) =>
          val r = retire(v)
          val before = (s.readHead, image(s))
          refused(Refusal.RootAuthority)(run(s.control.use(_.complete(v, r, Some(RootHandoff(root, r, UUID.randomUUID()))))))
          assertEquals((s.readHead, image(s)), before)
          val stored = run(s.control.use(_.complete(v, r, None)))
          assertEquals((stored.retirement, stored.handoff), (r, None))
        }}
      }
    }

    test("after a lost reply only the exact committed Files decision is returned, with its historical head, and nothing is written") {
      archiveWithFiles("Files lost reply") { (a, _, root, verified) =>
        val files = Placement.Files(root)
        val retired = retire(verified)
        val exact = RootAuthority.handoff(root, retired)
        val attempted = new AtomicBoolean(false)
        val lossy = a.f.over(inner => request => {
          val selected = ClickHouseFixture.text(request).startsWith("INSERT INTO control ") && new String(request.body, UTF_8).contains(s"\"kind\":\"$CompleteEvent\"")
          val answer = inner.send(request)
          if (selected && attempted.compareAndSet(false, true)) throw WireLost(WireLost.Reason.Connection)
          answer
        })
        val first = run(ClickHouseTransfer.over(lossy, a.physical, a.cfg, deployment, files, digest, digest, digest, batches, false)
          .flatMap(_.complete(verified, retired, Some(exact))).attempt)
        assert(attempted.get())
        first.left.foreach { case failure: TransferFailure => assertEquals(failure.code, Refusal.Interrupted); case other => throw other }
        val reopened = a.controlFor(files)
        val done = run(reopened.use(_.standing(None))) match { case TargetStanding.Complete(c) => c; case _ => fail("the completion did not commit") }
        first.foreach(assertEquals(_, done))
        assertEquals((done.retirement, done.handoff), (retired, Some(exact)))
        a.f.storage(a.engine).writing(_.put(EpochRow.row(ChronicleKinds.SecurityKey, 71L)))
        val (moved, written) = (a.readHead, image(a))
        assert(moved.generation > done.head.generation)
        assertEquals(run(reopened.use(_.complete(verified, retired, Some(exact)))), done) // generation and token of the event, not today's head
        assertEquals((a.readHead, image(a)), (moved, written))
        val other = retire(verified)
        refused(Refusal.WrongRetirement)(run(reopened.use(_.complete(verified, other, Some(RootAuthority.handoff(root, other))))))
        refused(Refusal.RootAuthority)(run(reopened.use(_.complete(verified, retired, Some(exact.copy(transition = UUID.randomUUID()))))))
        refused(Refusal.RootAuthority)(run(reopened.use(_.complete(verified, retired, None))))
        assertEquals((a.readHead, image(a)), (moved, written))
        // Only the stored hand-off damaged, read back raw: neither a standing nor a replay repairs or invents a receipt.
        def damage(stored: CompleteAt, code: Refusal): Unit = {
          a.f.db.command(s"ALTER TABLE control UPDATE body = '${pack(stored)}' WHERE ${a.event(done)} SETTINGS mutations_sync = 2")
          assertEquals(a.f.db.rows(s"SELECT body FROM control WHERE ${a.event(done)}").map(_.text("body")), Vector(pack(stored)))
          val damaged = image(a)
          refused(code)(run(reopened.use(_.standing(None))))
          refused(code)(run(reopened.use(_.complete(verified, retired, Some(exact)))))
          assertEquals((a.readHead, image(a)), (moved, damaged))
        }
        damage(CompleteAt(retired.transition, Some(UUID.randomUUID())), Refusal.RootAuthority)
        damage(CompleteAt(retired.transition, None), Refusal.JournalDivergence)
      }
    }

    test("a Files Complete is priced as its own larger block and refused whole beyond its measured bound") {
      SuccessorRootLockProbe.timed("completion fit") {
        // Versions, bytes and largest rendered row of the committed block, read back raw, against the pricing shape.
        val measured = scala.collection.mutable.Map.empty[String, (Long, Long, Long)]
        archiveWithFiles("Files block") { (a, _, root, verified) =>
          val retired = retire(verified)
          val done = run(a.controlFor(Placement.Files(root)).use(_.complete(verified, retired, Some(RootAuthority.handoff(root, retired)))))
          measured("files") = charge(block(a, done))
          assertEquals(measured("files"), charge(ClickHouseTransfer.CompleteRows.sized(verified.reservation)))
        }
        ClickHouseFixture { f => storeVerified(f) { (s, v) =>
          measured("store") = charge(block(s, run(s.control.use(_.complete(v, retire(v), None)))))
          assertEquals(measured("store"), charge(ClickHouseTransfer.CompleteRows.sized(v.reservation)))
        }}
        val (versions, bytes, line) = measured("files")
        val (storeVersions, storeBytes, storeLine) = measured("store")
        // The Files block is the larger by its hand-off: a block priced as a Store's would fit under a bound that refuses it.
        assertEquals(storeVersions, versions)
        assert(storeBytes < bytes, s"$storeBytes $bytes")
        println(s"Complete block: Files $versions versions, $bytes bytes, largest row $line; Store $storeVersions versions, $storeBytes bytes, largest row $storeLine")
        val fit = Engines.Units.copy(rows = versions.toInt, bytes = bytes)
        archiveWithFiles("Files bound") { (a, _, root, verified) =>
          val retired = retire(verified)
          // The engine's unit is the deciding one: the importer keeps its ordinary configuration.
          def under(limits: UnitLimits): Complete = run(ClickHouseTransfer.over(a.f.engine(limits), a.physical, a.cfg,
            deployment, Placement.Files(root), digest, digest, digest, batches, false).flatMap(_.complete(verified, retired, Some(RootAuthority.handoff(root, retired)))))
          List(fit.copy(bytes = bytes - 1), fit.copy(bytes = storeBytes), fit.copy(rows = fit.rows - 1)).foreach { tight =>
            val before = (a.readHead, image(a))
            refused(Refusal.Limit)(under(tight))
            assertEquals((a.readHead, image(a)), before)
            assertEquals(a.standing, TargetStanding.Verified(verified))
          }
          assertEquals(charge(block(a, under(fit))), measured("files"))
        }
      }
    }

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
    def timed[A](name: String)(work: => A): A = {
      val host = ManagementFactory.getOperatingSystemMXBean
      val load = host.getSystemLoadAverage
      val from = System.nanoTime()
      try work finally println(f"successor $name%s: ${(System.nanoTime() - from) / 1e9}%.3f s; load $load%.2f -> ${host.getSystemLoadAverage}%.2f")
    }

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
        def exited: Boolean = process.waitFor(ponygirls.clickhouse.ServerSuite.TestBound.toMillis, java.util.concurrent.TimeUnit.MILLISECONDS)
        try {
          assert(exited, "service lock probe did not exit")
          assertEquals(process.exitValue(), if (available) 0 else Contended)
        } finally if (process.isAlive) { process.destroyForcibly(); assert(exited, "service lock probe did not stop") }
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
}

package transfer {
  import cats.effect.IO
  import cats.effect.unsafe.implicits.global
  import chronicle.storage.clickhouse.SuccessorRootLockProbe
  import chronicle.storage.files.DiskByteFixture
  import chronicle.storage.transfer.Manifest.Placement

  final class PostgresRootLockModesTest extends munit.FunSuite {
    import PostgresTransferFenceFixture.*

    test("PostgreSQL checked source locks are shared and offline locks are exclusive across processes") {
      SuccessorRootLockProbe.timed("PostgreSQL source and offline") { owned { f =>
        f.db.initialize()
        val archive = current(f.db).standing.unsafeRunSync() match {
          case SourceStanding.Active(archive) => archive
          case _ => fail("not Active")
        }
        DiskByteFixture.unbound { dir =>
          val b = dir.reserve(archive)
          dir.adopt(b)
          val selected = stored.copy(placement = Placement.Files(b))
          val probe = SuccessorRootLockProbe.on(dir.path)
          PostgresTransferRoot.source(dir.location, b, f.db, selected).use(_ => IO.blocking {
            probe.assertAvailable(shared = true, available = true)
            probe.assertAvailable(shared = false, available = false)
          }).unsafeRunSync()
          val asked = request(selected.placement)
          val genesis = NativeHead(asked.successor, 0L, Manifest.utf8(asked.successor.instance.toString))
          val peer = new PostgresTransferRoot.Target {
            def standing(id: FreezeId): IO[TargetStanding] =
              IO.pure(TargetStanding.Empty(RuntimeInventory(genesis, genesis, Vector(RuntimeObject.RequiredHead("fixture", 1L)))))
            def disable(c: Cancelling): IO[Disabled] = IO(fail("unexpected disable"))
          }
          PostgresTransferRoot.offline(dir.location, b, f.db, selected, peer).flatMap(_.exclusively(asked)(_ => IO.blocking {
            probe.assertAvailable(shared = true, available = false)
          })).unsafeRunSync()
          probe.assertAvailable(shared = false, available = true)
        }
      }}
    }
  }
}

package mongodb {
  import cats.effect.IO
  import cats.effect.unsafe.implicits.global
  import chronicle.{ArchiveDeclaration, EmbeddingResolution, Fixtures, IndexProfileCatalog}
  import chronicle.storage.clickhouse.SuccessorRootLockProbe
  import chronicle.storage.files.DiskByteFixture
  import java.nio.file.Path
  import ponygirls.mongodb.ServerSuite

  final class MongoRootLockModesTest extends munit.FunSuite {
    test("MongoDB disk startup holds a shared service lock across processes") {
      SuccessorRootLockProbe.timed("MongoDB serving") { MongoFixture { f => DiskByteFixture.unbound { dir =>
        val config = Fixtures.config()
        f.storage(config).start(ArchiveDeclaration.of(config, IndexProfileCatalog.current(config)), _ => ())
        val target = MongoSearchReady.Settings(f.db.endpoint, config, ServerSuite.Limits, Limits.production, MongoSearchReady.Placement.Disk(dir.path))
        val saved = MongoSearchReady.saved(target.endpoint, target.runtime).unsafeRunSync()
        val planned = saved.resolve(EmbeddingResolution.declared(config, saved.adoption))
        def at(path: Path) = DiskByteFixture.Root(dir.base, path)
        val access = MongoSearchReady.DiskAccess((path, archive) => at(path).reserve(archive),
          (path, binding) => at(path).checkAdoptable(binding), (path, binding) => at(path).adopt(binding), (path, binding) => at(path).open(binding))
        val probe = MongoSearchReady.startWith(target, planned, _ => (), IO.unit, UnitSeam.none, access).use(_ => IO.blocking {
          val held = SuccessorRootLockProbe.on(dir.path)
          held.assertAvailable(shared = true, available = true)
          held.assertAvailable(shared = false, available = false)
          held
        }).unsafeRunSync()
        probe.assertAvailable(shared = false, available = true)
      }}}
    }
  }
}
