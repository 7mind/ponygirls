package chronicle.storage.clickhouse

import cats.effect.{IO, Resource}
import cats.syntax.all.*
import chronicle.EmbeddingLedger
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.{Kind as Logical, *}
import io.circe.Json
import ponygirls.clickhouse.{Engines, Fault, FaultProxy, RuntimeInventory as Physical}
import ponygirls.retrieval.{EmbeddingManifest, ManifestSource}
import ponygirls.retrieval.clickhouse.{ClickHouseManifestHistory, ClickHouseManifestLedger}

final class ClickHouseTransferRegistryImportTest extends ClickHouseTransferFixture {
  private val base = profile.preferred
  private val namespace = EmbeddingLedger.namespace
  private val ledger = new ClickHouseManifestLedger(namespace)
  private val one = Bounds(1, batches.bytes)
  private val currentSpace = Record.Space(base.embedding.id, base.embedding.dimensions, Value.SemanticJson(base.embedding.json))
  private val currentProfile: Record.Profile = Record.Profile(base.profile, base.embedding.id, base.policy.toString, Value.SemanticJson(base.descriptor))
  private val targets = deployment.users.toVector.map(u => Record.OwnerTarget(u.id, base.profile, 7L))
  private val registry = Vector(currentSpace, currentProfile) ++ targets
  private def open(f: ClickHouseFixture, b: Bounds, proxy: Option[FaultProxy] = None): Resource[IO, StoreImport] = {
    val cfg = Engines.config(f.db, Engines.Units)
    ClickHouseTransferSliceOpen.resource(cfg.copy(endpoint = proxy.fold(cfg.endpoint)(p => cfg.endpoint.copy(uri = p.uri))),
      deployment, Placement.Store, digest, digest, digest, b)
  }
  private def native(f: ClickHouseFixture) = new Physical(f.db.direct, f.db.name, Engines.Units)
  private def id(f: ClickHouseFixture) = TargetId(native(f).identity(), f.db.name, Backend.ClickHouse)
  private def copy(t: StoreImport, source: FrozenMemory): Progress = copyTo(t, source, !_.phase.isInstanceOf[Phase.Copy])

  test("adoption pages A-B-A install at their actual places and an ambiguous install can be replayed after reopen") {
    ClickHouseFixture { f =>
      val a = EmbeddingManifest(base.embedding, None)
      val b = a.copy(space = a.space.copy(revision = "recorded before the return"))
      val adoptions: Vector[Record.Adoption] = Vector(a, b, a).zipWithIndex.map { (m, i) =>
        Record.Adoption(namespace, i + 1L, m.id, Value.Opaque(utf8(m.json.noSpaces)), false,
          chronicle.storage.transfer.Fixtures.now.plusNanos(1000L * i))
      }
      val source = new FrozenMemory(id(f), authority ++ registry ++ adoptions, one)
      val r = source.reservation
      val before = scala.util.Using.resource(new FaultProxy(f.db.server.uri)) { proxy =>
        run(open(f, one, Some(proxy)).use { target => IO.blocking {
          run(target.reserve(source.admit(target)))
          val copied = copy(target, source)
          // Drop the reply to the installation block containing the first **product** ledger row.
          proxy.arm(call => call.parameter("query").exists(_.startsWith("INSERT INTO control ")) && call.text
            .contains(ClickHouseManifestLedger.Kind), Fault.DropAnswer(() => ()))
          var at = copied
          while (proxy.unused != 0 && at.phase != Phase.Ready) {
            run(target.fill(r, at, one).attempt) match {
              case Right(entry) if proxy.unused != 0 => at = entry.next
              case Right(_) => ()
              case Left(e: TransferFailure) if e.code == Refusal.Interrupted && proxy.unused == 0 => ()
              case Left(e) => throw e
            }
          }
          assertEquals(proxy.unused, 0)
          at
        }})
      }
      run(open(f, one).use { target => for {
        saved <- target.committed(r, before.sequence)
        replay <- target.fill(r, before, one)
        _ <- IO(assertEquals(Some(replay), saved))
        _ <- IO(fill(target, source, replay.next))
        read <- target.exporting(one)(ReadbackWitness.scan(source.manifest, _, one))
        v <- target.verifyAt(r, read)
        _ <- target.complete(v, retire(v), None)
      } yield () })
      val product = f.storage()
      val found = product.reading { view => adoptions.map { a =>
        ClickHouseManifestHistory.get(view, namespace, a.position, batches.bytes).get
      }}
      assertEquals(found.map(x => (x.place, x.adoption.manifest.id, x.document, x.adoption.adoptedAt)),
        adoptions.zip(Vector(a, b, a)).map((r, m) => (r.position, r.id, m.json.noSpaces, r.adoptedAt)))
      product.writing(view => ledger.on(view).adopt(b, ManifestSource.Reported, adoptions.last.adoptedAt))
      val newEntry = product.reading(view => ClickHouseManifestHistory.get(view, namespace, adoptions.last.position + 1L, batches.bytes).get)
      assertEquals(newEntry.adoption.manifest, b)
    }
  }

  test("a missing disabled user's target refuses preflight even at an empty target stream") {
    ClickHouseFixture { f =>
      val users = authority.collect { case u: Record.User if !u.enabled => u }.sortBy(key)(using keyOrder)
      val target = Key(Logical.OwnerTarget, key(users.last).parts)
      val source = new FrozenMemory(id(f), Vector(users.last, authority.collectFirst { case e: Record.Epochs => e }.get), one)
      run(open(f, one).use { t => IO.blocking {
        val empty = run(t.standing())
        val e = refused(Refusal.MissingLink, Some(Logical.OwnerTarget))(source.admit(t))
        assertEquals(e.range, Some(rangeOf(target)))
        assertEquals(run(t.standing()), empty)
        empty match {
          case TargetStanding.Empty(inventory) => refused(Refusal.WrongReservation)(run(t.reserve(Admission(source.reservation, inventory))))
          case _ => fail("not pristine")
        }
      }})
    }
  }

  test("cumulative native profile census refuses the offending page without writing a reservation") {
    ClickHouseFixture { f =>
      val profiles = Vector.tabulate(ClickHouseTransferRegistry.CensusRows + 1)(i =>
        currentProfile.copy(id = f"older-$i%04d"))
      val source = new FrozenMemory(id(f), Vector(Record.Epochs(1L, 1L), currentSpace) ++ profiles)
      run(open(f, batches).use { t => IO.blocking {
        val before = run(t.standing())
        val start = System.nanoTime()
        val e = refused(Refusal.Limit, Some(Logical.Profile))(source.admit(t))
        println(f"registry profile census: ${profiles.size}%d candidates in ${(System.nanoTime() - start) / 1e9}%.3f s")
        assertEquals(e.range, Some(rangeOf(key(profiles.last))))
        assertEquals(run(t.standing()), before)
      }})
    }
  }

  test("a retained width reopens with an exact inventory and a blocked profile comes back from native windows") {
    ClickHouseFixture { f =>
      val retained = base.embedding.copy(dimensions = base.embedding.dimensions + 2, revision = "retained earlier width")
      val descriptor = Json.obj("retained" -> Json.fromString("a" * BlockBytes + "😀"))
      val bytes = canonicalJson(descriptor)
      val record = Record.Profile("retained/blocked", retained.id, "retired policy",
        Value.Blocked(ValueForm.SemanticJson, ValueRef(bytes.size.toLong, Digest.hash(bytes))))
      val windows = bytes.grouped(BlockBytes).zipWithIndex.map((b, i) =>
        Record.ValueBlock(key(record), ValueField.Descriptor, i.toLong * BlockBytes, b)).toVector
      val rows = authority ++ registry ++ Vector(Record.Space(retained.id, retained.dimensions, Value.SemanticJson(retained.json)), record) ++ windows
      val source = new FrozenMemory(id(f), rows)
      val r = source.reservation
      run(open(f, batches).use(t => IO.blocking(source.admit(t)).flatMap(t.reserve)))
      val foreign = ChronicleTables.vectors(retained.dimensions + 1)
      run(f.engine().createTables(List(foreign)))
      refused(Refusal.TargetOccupied)(run(open(f, batches).use(_ => IO.unit)))
      f.db.command(s"DROP TABLE ${foreign.name} SYNC")
      run(open(f, batches).use { target => IO.blocking {
        assertEquals(run(target.standing()), TargetStanding.Reserved(r, Progress.Initial))
        val start = System.nanoTime()
        var now = Progress.Initial
        var registryVersions = 0L
        var registryBytes = 0L
        while (now.phase.isInstanceOf[Phase.Copy]) {
          val kind = now.phase.asInstanceOf[Phase.Copy].kind
          val in = source.incoming(now)
          val next = run(target.commit(in))
          if (ClickHouseTransferRegistry.kinds(kind) || kind == Logical.ValueBlock) {
            val native = next.evidence.asInstanceOf[CommitEvidence.ClickHouse].cost
            registryVersions += native.rowVersions; registryBytes += native.chargedBytes
          }
          now = next.next
        }
        val linked = System.nanoTime()
        var linkVersions = 0L
        var linkBytes = 0L
        while (now.phase != Phase.Ready) {
          val step = run(target.fill(r, now, batches))
          val native = step.evidence.asInstanceOf[CommitEvidence.ClickHouse].cost
          linkVersions += native.rowVersions; linkBytes += native.chargedBytes
          now = step.next
        }
        val finished = System.nanoTime()
        run(target.exporting(batches)(ReadbackWitness.scan(source.manifest, _, batches)))
        val registryRows = rows.count(r => ClickHouseTransferRegistry.kinds(r.kind))
        println(f"registry import: $registryRows%d products, ${windows.size}%d windows; copy ${(linked-start)/1e9}%.3f s " +
          f"($registryVersions%d versions / $registryBytes%d charged bytes for Registry and its windows); " +
          f"validate/install ${(finished-linked)/1e9}%.3f s ($linkVersions%d versions / $linkBytes%d bytes all kinds); " +
          f"readback ${(System.nanoTime()-finished)/1e9}%.3f s")
      }})
    }
  }

  test("a blocked descriptor must fit both installing reads, including every window's parent cursor") {
    ClickHouseFixture { f =>
      val bounds = Bounds(32, 2820000L)
      val bytes = canonicalJson(Json.fromString("a" * BlockBytes))
      val record = Record.Profile("p" * 4096, base.embedding.id, "retired policy",
        Value.Blocked(ValueForm.SemanticJson, ValueRef(bytes.size.toLong, Digest.hash(bytes))))
      val windows = bytes.grouped(BlockBytes).zipWithIndex.map((b, i) =>
        Record.ValueBlock(key(record), ValueField.Descriptor, i.toLong * BlockBytes, b)).toVector
      val source = new FrozenMemory(id(f), authority ++ registry ++ Vector(record) ++ windows, bounds)
      run(open(f, bounds).use { t => IO.blocking {
        val before = run(t.standing())
        val error = refused(Refusal.Limit, Some(Logical.Profile))(source.admit(t))
        assertEquals(error.range, Some(rangeOf(key(record))))
        assertEquals(run(t.standing()), before)
      }})
    }
  }

  test("whole-ledger closure refuses a foreign namespace even when the expected ledger ends empty") {
    ClickHouseFixture { f =>
      val e = f.recorded()._1
      val foreign = new ClickHouseManifestLedger("foreign")
      val manifest = EmbeddingManifest(base.embedding, None)
      run(e.write(v => foreign.on(v).adopt(manifest, ManifestSource.Declared, chronicle.storage.transfer.Fixtures.now)))
      val source = new FrozenMemory(id(f), Vector.empty, one)
      val current = native(f).current().get
      val at: ExportWitness.Target = ExportWitness.Target(source.reservation, NativeHead(id(f), current.sequence, utf8(current.id)))
      refused(Refusal.InvalidRecord, Some(Logical.Adoption)) {
        run(e.read(ClickHouseTransferRegistry.checkProducts(_, at, None, one)))
      }
    }
  }
}
