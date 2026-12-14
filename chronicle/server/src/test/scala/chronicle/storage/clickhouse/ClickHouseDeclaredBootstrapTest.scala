package chronicle.storage.clickhouse

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.NativeStoreSettings.Placement
import chronicle.storage.files.{ByteFailure, DiskImmutableBytes}
import chronicle.storage.transfer.{Refusal, TransferFailure}
import java.nio.file.{Files, Path}
import java.nio.file.attribute.PosixFilePermissions
import java.util.concurrent.CopyOnWriteArrayList
import ponygirls.clickhouse.{Columns, EngineConfig, Engines, KeyRange, Row, TestDatabase, Wire, WireAnswer, WireRequest}
import ponygirls.retrieval.ManifestSource
import ponygirls.retrieval.clickhouse.ClickHouseManifestLedger
import ponygirls.runtime.StartFailure.unstage
import scala.jdk.CollectionConverters.*
import scala.util.Using

/** The declared start of a ClickHouse archive ([[ClickHouseDeclaredBootstrap]]) on an owned server: a wholly new database,
  * a proved empty prepared schema and a complete ordinary archive start; whatever else is refused typed and changes
  * nothing. What today's entrances answer on a genuinely empty database is the first case. */
final class ClickHouseDeclaredBootstrapTest extends ClickHouseAdmissionLoad {
  import ClickHouseDeclaredBootstrap.{Mode, Reason, Ready, Refused, Seam, Standing}
  import ClickHouseSelectedFixture.{file, filesRoot, prepare, settings, verify}

  override val munitTimeout = ClickHouseAdapter.LegBound

  private val ledger = new ClickHouseManifestLedger(EmbeddingLedger.namespace)
  private val privateAccess = PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------"))
  private def engineSettings(fixture: ClickHouseFixture): EngineConfig = EngineConfig.production(fixture.db.endpoint)

  private def standing(fixture: ClickHouseFixture, config: Config, placement: Placement): Standing =
    ClickHouseDeclaredBootstrap.observe(engineSettings(fixture), config, placement).unsafeRunSync()

  /** Starts as a launcher would: the resolution is made on what the observation saw; `use` runs on the open store. */
  private def started[A](fixture: ClickHouseFixture, config: Config, placement: Placement, seam: Seam = Seam.none)(use: Ready => A): A = {
    val resolution = EmbeddingResolution.declared(config, standing(fixture, config, placement).saved)
    ClickHouseDeclaredBootstrap.start(engineSettings(fixture), config, resolution, placement, seam).use(ready => IO.blocking(use(ready))).unsafeRunSync()
  }
  private def refusal(work: => Any): Standing = intercept[Refused](work).standing
  private def declaredTables(fixture: ClickHouseFixture, config: Config): List[ponygirls.clickhouse.StagedTable] = {
    val catalog = IndexProfileCatalog.current(config)
    val native = ClickHouseStorage.withHeadWrites(fixture.engine(), config, catalog, global, fixture.limits, UnitSeam.none, None, () => ())
    (ChronicleTables.all(catalog.profiles.map(_.embedding.dimensions)) ++ native.searchUnits.get.tables).distinct
  }

  private def upload(ready: Ready, content: UploadFixtures.Content): api.IngestReceipt = {
    val uploads = ready.native.uploadStore(UploadPolicy.production)
    val opened = uploads.open("a", UploadFixtures.declaration(UploadFixtures.source(), 0, content, None))
    UploadFixtures.send(uploads, "a", opened.uploadId, UploadFixtures.part(0, content))
    uploads.commit("a", opened.uploadId)
  }
  private def raw(ready: Ready, receipt: api.IngestReceipt): String =
    ready.native.rawStore(RawStream.Policy.production.epochWindowBytes).raw("a", receipt.sessionId, Some(receipt.revision)).files.map(_.content).mkString

  private type Image = (Vector[(String, String)], Vector[(Long, String, String, String, Long, Long)], Vector[(String, Option[Vector[Byte]])])
  /** Every definition, every physical row of `control` and every byte of the directory, as they are stored. */
  private def image(db: TestDatabase, directory: Option[Path]): Image = {
    val tables = db.rows("SELECT name, create_table_query FROM system.tables WHERE database = currentDatabase() ORDER BY name")
      .map(row => row.text("name") -> row.text("create_table_query"))
    val control = if (!tables.exists(_._1 == "control")) Vector.empty else
      db.rows("SELECT seq, kind, key, body, deleted, n1 FROM control ORDER BY seq, kind, key")
        .map(row => (row.whole("seq"), row.text("kind"), row.text("key"), row.text("body"), row.whole("deleted"), row.whole("n1")))
    (tables, control, directory.fold(Vector.empty[(String, Option[Vector[Byte]])])(listing))
  }
  private def listing(root: Path): Vector[(String, Option[Vector[Byte]])] = Using.resource(Files.walk(root)) { walk =>
    walk.iterator().asScala.toVector.map(entry => root.relativize(entry).toString -> Option.when(Files.isRegularFile(entry))(Files.readAllBytes(entry).toVector)).sortBy(_._1)
  }
  private def slots(db: TestDatabase): Long = db.rows("SELECT count() AS slots FROM control WHERE kind = 'commit'").head.whole("slots")
  private def places(db: TestDatabase): Vector[String] =
    db.rows(s"SELECT key FROM control WHERE kind = '${ClickHouseManifestLedger.Kind}' AND deleted = 0 ORDER BY key").map(_.text("key"))
  private def tableNames(db: TestDatabase): Set[String] = db.rows("SELECT name FROM system.tables WHERE database = currentDatabase()").map(_.text("name")).toSet

  test("today's entrances on a genuinely empty database: the selected start and the strict check refuse (migration-required) and the confirmed start makes nothing") {
    ClickHouseFixture { fixture =>
      val config = settings(Fixtures.config())
      val before = image(fixture.db, None)
      file(config, fixture.db.endpoint, None) { path =>
        val failed = verify(path, _ => fail("nothing is reported on an empty database")).attempt.unsafeRunSync()
        val (stage, _, cause) = unstage(failed.swap.getOrElse(fail("the strict check unexpectedly succeeded")))
        assertEquals(stage, "search-verify") // the joined launcher refuses a strict verb on a bare database at the verb's own stage
        assertEquals(cause.asInstanceOf[DomainError].code, "migration-required")
      }
      val declaration = ArchiveDeclaration.of(config, IndexProfileCatalog.current(config))
      intercept[Throwable](fixture.storage(fixture.engine(), config).startConfirmed(declaration, _ => ())(_ => ()))
      assertEquals(image(fixture.db, None), before)
      assertEquals(standing(fixture, config, Placement.InStore) match { case Standing.New(_) => true; case _ => false }, true)
    }
  }

  test("a wholly new database starts on both placements; upload, release and reopen: the bytes, the revision and the adopted place agree") {
    List(false, true).foreach { onDisk =>
      ClickHouseFixture { fixture => filesRoot(fixture.db) { parent =>
        val root = Files.createDirectory(parent.resolve("raw"), privateAccess)
        val placement = if (onDisk) Placement.OnDisk(root) else Placement.InStore
        val directory = Option.when(onDisk)(root)
        val config = Fixtures.config()
        val content = UploadFixtures.header(3) ++ UploadFixtures.pi("u", "s", "user", "declared start λ", 1)
        assert(standing(fixture, config, placement).isInstanceOf[Standing.New])
        val (receipt, blocks, bound) = started(fixture, config, placement) { ready =>
          // One block for the whole declaration; a root's readiness is the second, after it.
          val blocks = slots(fixture.db)
          val receipt = upload(ready, content)
          assertEquals(raw(ready, receipt), content.raw)
          (receipt, blocks, ready.native.reading(ClickHouseFileRows.archiveRoot))
        }
        assertEquals(blocks, if (onDisk) 2L else 1L)
        assertEquals(bound.map(_.ready), Option.when(onDisk)(true))
        assertEquals(places(fixture.db).map(_.takeRight(ClickHouseManifestLedger.PlaceDigits)), Vector("0" * (ClickHouseManifestLedger.PlaceDigits - 1) + "1"))
        val adopted = places(fixture.db)
        val settled = image(fixture.db, directory)._2.filter(_._2 == ClickHouseManifestLedger.Kind)
        val archive = standing(fixture, config, placement) match {
          case Standing.Archive(witness) => witness
          case other => fail(s"expected a complete archive, found $other")
        }
        assertEquals(archive.root, bound)
        val head = slots(fixture.db)
        started(fixture, config, placement) { ready =>
          assertEquals(raw(ready, receipt), content.raw)
          assertEquals(ready.native.reading(ClickHouseFileRows.archiveRoot), bound)
          assertEquals(ready.native.rawStore(RawStream.Policy.production.epochWindowBytes).raw("a", receipt.sessionId, None).revision, receipt.revision)
        }
        assertEquals(slots(fixture.db), head, "a restart of an unchanged declaration commits no block")
        assertEquals((places(fixture.db), image(fixture.db, directory)._2.filter(_._2 == ClickHouseManifestLedger.Kind)), (adopted, settled), "a kept adoption is no entry")
        // The other placement is refused against this archive, and nothing changes.
        val before = image(fixture.db, directory)
        val other = if (onDisk) Placement.InStore else Placement.OnDisk(Files.createDirectory(parent.resolve("other"), privateAccess))
        refusal(started(fixture, config, other)(_ => ())) match {
          case Standing.Unsafe(Reason.Placement, Some(_)) => ()
          case found => fail(s"expected a refused placement, found $found")
        }
        assertEquals(image(fixture.db, directory), before)
        if (onDisk) {
          // A second database cannot take this adopted directory, and nothing of it is made.
          ClickHouseFixture { other =>
            val untouched = image(other.db, None)
            intercept[ByteFailure](started(other, Fixtures.config(), placement)(_ => fail("started on an adopted directory")))
            assertEquals(image(other.db, None), untouched)
            assertEquals(tableNames(other.db), Set.empty[String])
          }
          // The ordinary root is held BEFORE a changed declaration can be written: a holder elsewhere refuses the start.
          val changed = config.copy(users = config.users.map(user => if (user.id == "b") user.copy(enabled = false) else user))
          val held = bound.getOrElse(fail("no root")).binding
          val unchanged = image(fixture.db, directory)
          Using.resource(DiskImmutableBytes.openExclusive(root, held)) { _ =>
            intercept[ByteFailure.Busy](started(fixture, changed, placement)(_ => fail("started beside a holder")))
          }
          assertEquals(image(fixture.db, directory), unchanged)
          started(fixture, changed, placement)(ready => assertEquals(ready.native.reading(Users.get(_, "b")).map(_.enabled), Some(false)))
          assert(slots(fixture.db) > head)
        }
      }}
    }
  }

  test("a directory that cannot be adopted is refused before any table is made") {
    ClickHouseFixture { fixture => filesRoot(fixture.db) { parent =>
      val config = Fixtures.config()
      val root = Files.createDirectory(parent.resolve("raw"), privateAccess)
      val link = Files.createSymbolicLink(parent.resolve("link"), root)
      val stray = Files.createDirectory(parent.resolve("stray"), privateAccess)
      Files.writeString(stray.resolve("foreign"), "not ours")
      List(link, stray).foreach { path =>
        val before = image(fixture.db, Some(parent))
        intercept[ByteFailure](started(fixture, config, Placement.OnDisk(path))(_ => fail("started")))
        assertEquals(image(fixture.db, Some(parent)), before)
        assertEquals(tableNames(fixture.db), Set.empty[String])
      }
    }}
  }

  private def reserve(view: ponygirls.clickhouse.WriteView): Unit =
    view.put(Row(ClickHouseTransferRows.State, ClickHouseTransferRows.Archive, "", Columns.empty.copy(s1 = ClickHouseTransferRows.Approved)))
  private def imported(view: ponygirls.clickhouse.WriteView): Unit =
    view.put(Row(ClickHouseTransferRows.State, ClickHouseTransferRows.Archive, "", Columns.empty.copy(s1 = ClickHouseTransferRows.Serving)))
  private def adopt(manifest: ponygirls.retrieval.EmbeddingManifest)(view: ponygirls.clickhouse.WriteView): Unit = {
    ledger.on(view).adopt(manifest, ManifestSource.Declared, java.time.Instant.EPOCH); ()
  }
  private def archived(fixture: ClickHouseFixture, config: Config): Unit = started(fixture, config, Placement.InStore)(_ => ())
  private def planted(fixture: ClickHouseFixture)(change: ponygirls.clickhouse.WriteView => Unit): Unit = fixture.engine().write(change).unsafeRunSync()

  test("physical rows without a logical layout, a foreign table, a hole, a transfer or a missing piece of an established archive are refused typed, and nothing is repaired") {
    val config = Fixtures.config()
    import ChronicleKinds.*
    def cases(label: String)(build: ClickHouseFixture => Unit)(expected: Standing => Boolean): Unit = ClickHouseFixture { fixture =>
      build(fixture)
      val before = image(fixture.db, None)
      val found = standing(fixture, config, Placement.InStore)
      assert(expected(found), s"$label: $found")
      val refused = refusal(started(fixture, config, Placement.InStore)(_ => fail(s"$label started")))
      assert(expected(refused), s"$label: $refused")
      assertEquals(image(fixture.db, None), before, label)
    }
    def unsafe(reason: Reason): Standing => Boolean = { case Standing.Unsafe(found, _) => found == reason; case _ => false }
    def ledgerKey(fixture: ClickHouseFixture): String = fixture.engine().read(_.range(KeyRange(ClickHouseManifestLedger.Kind, "", None, 5, reverse = false)).map(_.key).head).unsafeRunSync()
    def deleted(kind: String, key: String): ClickHouseFixture => Unit = fixture => planted(fixture)(_.delete(kind, key))

    cases("rows with no layout")(fixture => { prepare(config, fixture.db.endpoint); planted(fixture)(_.put(Row("outside", "key", "not ours", Columns.empty))) })(unsafe(Reason.Unlaid))
    cases("a foreign table beside the tables")(fixture => { prepare(config, fixture.db.endpoint); fixture.db.command("CREATE TABLE foreign_table (x String) ENGINE = MergeTree ORDER BY x") })(unsafe(Reason.Catalogue))
    cases("a hole in the middle of the tables")(fixture => { prepare(config, fixture.db.endpoint); fixture.db.command("DROP TABLE ch_values SYNC") })(unsafe(Reason.Unlaid))
    cases("a reservation of a transfer")(fixture => { prepare(config, fixture.db.endpoint)
      planted(fixture)(_.put(Row(ClickHouseTransferRows.State, ClickHouseTransferRows.Archive, "", Columns.empty.copy(s1 = ClickHouseTransferRows.Approved)))) }) {
      case Standing.Transfer(_, Mode.Reserved) => true; case _ => false }
    cases("an imported archive")(fixture => { prepare(config, fixture.db.endpoint)
      planted(fixture)(_.put(Row(ClickHouseTransferRows.State, ClickHouseTransferRows.Archive, "", Columns.empty.copy(s1 = ClickHouseTransferRows.Serving)))) }) {
      case Standing.Transfer(_, Mode.Complete) => true; case _ => false }
    cases("a table of the same name and another definition") { fixture =>
      prepare(config, fixture.db.endpoint)
      fixture.db.command("DROP TABLE ch_values SYNC")
      fixture.db.command("CREATE TABLE ch_values (x String) ENGINE = MergeTree ORDER BY x")
    }(unsafe(Reason.Catalogue))
    cases("rows in a stage table beside a log with no row") { fixture =>
      prepare(config, fixture.db.endpoint)
      fixture.db.command("INSERT INTO ch_values (namespace, source, stage, ordinal, value) VALUES ('n', 's', 'x', 0, 'v')")
    }(unsafe(Reason.Occupied))
    // The confirmed start's archives (and a lost adoption) have an empty ledger: the declared start never writes an adoption into an archive.
    cases("an ordinary archive without an adoption") { fixture =>
      val catalog = IndexProfileCatalog.current(config)
      val storage = ClickHouseStorage.withHeadWrites(fixture.engine(), config, catalog, global, fixture.limits, UnitSeam.none, None, () => ())
      storage.start(ArchiveDeclaration.of(config, catalog), _ => ())
    }(unsafe(Reason.Unadopted))
    cases("a table of an established archive removed")(fixture => { archived(fixture, config); fixture.db.command("DROP TABLE ch_values SYNC") })(unsafe(Reason.Incomplete))
    cases("a counter of an established archive removed")(fixture => { archived(fixture, config); deleted(Epoch.name, IndexingKey)(fixture) })(unsafe(Reason.Counters))
    cases("the profile of an established archive removed") { fixture =>
      archived(fixture, config)
      deleted(Profile.name, Profile.key(IndexProfileCatalog.current(config).preferred.profile))(fixture)
    }(unsafe(Reason.Registry))
    cases("a lexical rule of an established archive removed") { fixture =>
      archived(fixture, config)
      val key = fixture.engine().read(_.range(KeyRange("retrieval.lex-rule", "", None, 5, reverse = false)).map(_.key).head).unsafeRunSync()
      deleted("retrieval.lex-rule", key)(fixture)
    }(unsafe(Reason.Rules))
    cases("the adoption of an established archive removed") { fixture => archived(fixture, config); deleted(ClickHouseManifestLedger.Kind, ledgerKey(fixture))(fixture) }(unsafe(Reason.Unadopted))
    cases("another layout number")(fixture => { archived(fixture, config); planted(fixture)(_.put(LayoutRow.row(LayoutVersion + 1))) })(unsafe(Reason.LayoutNumber))
  }

  test("the interruptions: after the empty DDL, and after the committed reservation before the root is ready; a substituted directory is refused and the original resumes the same reservation") {
    ClickHouseFixture { fixture => filesRoot(fixture.db) { parent =>
      val root = Files.createDirectory(parent.resolve("raw"), privateAccess)
      val away = parent.resolve("held")
      val placement = Placement.OnDisk(root)
      val config = Fixtures.config()
      val all = declaredTables(fixture, config).map(_.name).toSet + "incarnation" + "control"
      // 0. Interrupted inside the DDL, after the engine's two tables: a prefix of the statements, which resumes.
      fixture.engine().createTables(Nil).unsafeRunSync()
      standing(fixture, config, placement) match { case Standing.Prepared(_, missing) => assert(missing.nonEmpty); case other => fail(s"expected a prefix of the tables, found $other") }
      // 1. Interrupted after the tables: only DDL survives, which is a proved empty prepared schema.
      val ddl = new RuntimeException("stopped after the DDL")
      assert(intercept[RuntimeException](started(fixture, config, placement, new Seam(IO.unit, IO.raiseError(ddl), IO.unit))(_ => ())) eq ddl)
      assertEquals(tableNames(fixture.db), all)
      assertEquals(image(fixture.db, Some(root))._2, Vector.empty)
      assertEquals(listing(root), Vector("" -> None))
      standing(fixture, config, placement) match { case Standing.Prepared(_, missing) => assertEquals(missing, Vector.empty); case other => fail(s"expected Prepared, found $other") }
      // 2. Interrupted after the one block committed, before the root is adopted and ready.
      val committed = new RuntimeException("stopped after the commit")
      assert(intercept[RuntimeException](started(fixture, config, placement, new Seam(IO.unit, IO.unit, IO.raiseError(committed)))(_ => ())) eq committed)
      val reserved = standing(fixture, config, placement) match {
        case Standing.Archive(witness) => witness.root.getOrElse(fail("no reservation"))
        case other => fail(s"expected a complete archive with a pending root, found $other")
      }
      assertEquals(reserved.ready, false)
      assertEquals(listing(root), Vector("" -> None), "the directory is untouched before activation")
      // Interrupted again, after the directory was adopted and before its readiness was recorded: still the same reservation.
      val adopted = new RuntimeException("stopped after the adoption")
      val adopting = new Seam(IO.unit, IO.unit, IO.blocking(DiskImmutableBytes.adopt(root, reserved.binding)) *> IO.raiseError(adopted))
      assert(intercept[RuntimeException](started(fixture, config, placement, adopting)(_ => ())) eq adopted)
      assert(listing(root).size > 1, "the directory holds the adoption")
      standing(fixture, config, placement) match {
        case Standing.Archive(witness) => assertEquals(witness.root, Some(reserved))
        case other => fail(s"expected the same pending reservation, found $other")
      }
      // A substituted directory cannot be adopted; nothing changes.
      Files.move(root, away)
      Files.createDirectory(root, privateAccess)
      val before = image(fixture.db, Some(root))
      intercept[ByteFailure.Binding](started(fixture, config, placement)(_ => ()))
      assertEquals(image(fixture.db, Some(root)), before)
      Files.delete(root)
      Files.move(away, root)
      // The original resumes the same reservation, and then a part upload round-trips.
      val content = UploadFixtures.header(3) ++ UploadFixtures.pi("u", "s", "user", "resumed reservation", 1)
      val receipt = started(fixture, config, placement) { ready =>
        assertEquals(ready.native.reading(ClickHouseFileRows.archiveRoot), Some(reserved.copy(ready = true)))
        val receipt = upload(ready, content)
        assertEquals(raw(ready, receipt), content.raw)
        receipt
      }
      started(fixture, config, placement)(ready => assertEquals(raw(ready, receipt), content.raw))
    }}
  }

  test("a commit that lands after the observation is found before the block: no archive block, account, adoption, root or success report follows it") {
    val config = Fixtures.config()
    val manifest = IdentityCases.manifest(config)
    ClickHouseFixture { fixture => filesRoot(fixture.db) { parent =>
      val root = Files.createDirectory(parent.resolve("raw"), privateAccess)
      val placement = Placement.OnDisk(root)
      // After the observation, before the tables: a reservation commits on a log made by the competitor.
      val tables = declaredTables(fixture, config).map(_.name).toSet + "incarnation" + "control"
      val early = new Seam(IO.blocking { val engine = fixture.engine(); engine.createTables(Nil).unsafeRunSync(); engine.write(reserve).unsafeRunSync() }, IO.unit, IO.unit)
      refusal(started(fixture, config, placement, early)(_ => fail("reported"))) match {
        case Standing.Transfer(_, Mode.Reserved) => ()
        case other => fail(s"expected the reservation, found $other")
      }
      val afterEarly = image(fixture.db, Some(root))
      assertEquals(afterEarly._2.map(row => (row._2, row._3)).filterNot(_._1 == "commit"), Vector((ClickHouseTransferRows.State, ClickHouseTransferRows.Archive)))
      assertEquals(tableNames(fixture.db), tables, "the DDL of the start survives beside the competitor's")
      assertEquals(afterEarly._3, Vector("" -> None))
      // Resumed: the reservation still owns the database.
      assert(refusal(started(fixture, config, placement)(_ => fail("reported"))).isInstanceOf[Standing.Transfer])
      assertEquals(image(fixture.db, Some(root)), afterEarly)
    }}
    // After the tables, before the block: the writer's own snapshot is no longer the genesis.
    ClickHouseFixture { fixture =>
      val late = new Seam(IO.unit, IO.blocking(fixture.engine().write(adopt(manifest)).unsafeRunSync()), IO.unit)
      refusal(started(fixture, config, Placement.InStore, late)(_ => fail("reported"))) match {
        case Standing.Unsafe(Reason.Moved, Some(_)) => ()
        case other => fail(s"expected a moved head, found $other")
      }
      assertEquals(image(fixture.db, None)._2.map(_._2).filterNot(_ == "commit"), Vector(ClickHouseManifestLedger.Kind), "only the competitor's adoption")
      assertEquals(places(fixture.db).size, 1)
      refusal(started(fixture, config, Placement.InStore)(_ => fail("reported"))) match {
        case Standing.Unsafe(Reason.Unlaid, _) => ()
        case other => fail(s"expected rows without a layout, found $other")
      }
    }
    // An established archive: another adoption after the observation, a reservation after the recheck.
    ClickHouseFixture { fixture =>
      archived(fixture, config)
      val another = IdentityCases.manifest(IdentityCases.revised(config, "v2"))
      val image0 = image(fixture.db, None)
      val moved = new Seam(IO.blocking(fixture.engine().write(adopt(another)).unsafeRunSync()), IO.unit, IO.unit)
      refusal(started(fixture, config, Placement.InStore, moved)(_ => fail("reported"))) match {
        case Standing.Unsafe(Reason.Moved, Some(_)) => ()
        case other => fail(s"expected a moved ledger, found $other")
      }
      assertEquals(places(fixture.db).size, 2)
      val after = image(fixture.db, None)
      assertEquals(after._2.filterNot(row => row._2 == "commit" || row._2 == ClickHouseManifestLedger.Kind).size, image0._2.filterNot(row => row._2 == "commit" || row._2 == ClickHouseManifestLedger.Kind).size)
    }
    // A reservation after the recheck is refused by the storage before its writer (typed NotReady); an imported
    // archive's standing is refused by the declared block itself.
    ClickHouseFixture { fixture =>
      archived(fixture, config)
      val reserving = new Seam(IO.unit, IO.blocking(fixture.engine().write(reserve).unsafeRunSync()), IO.unit)
      assertEquals(intercept[TransferFailure](started(fixture, config, Placement.InStore, reserving)(_ => fail("reported"))).code, Refusal.NotReady)
    }
    ClickHouseFixture { fixture =>
      archived(fixture, config)
      val before = image(fixture.db, None)
      val importing = new Seam(IO.unit, IO.blocking(fixture.engine().write(imported).unsafeRunSync()), IO.unit)
      refusal(started(fixture, config, Placement.InStore, importing)(_ => fail("reported"))) match {
        case Standing.Transfer(_, Mode.Complete) => ()
        case other => fail(s"expected the imported standing, found $other")
      }
      assertEquals(image(fixture.db, None)._2.size, before._2.size + 2, "only the competitor's header and row")
    }
  }

  /** A wire that keeps each request with the time its statement took. */
  private final class Timed(inner: Wire) extends Wire {
    val sent = new CopyOnWriteArrayList[(WireRequest, Long)]
    def send(request: WireRequest): WireAnswer = {
      val began = System.nanoTime()
      try inner.send(request) finally sent.add(request -> (System.nanoTime() - began))
    }
    def requests: List[(WireRequest, Long)] = sent.asScala.toList
    def blocks: List[WireRequest] = requests.map(_._1).filter(_.query.contains("query" -> "INSERT INTO control FORMAT JSONEachRow"))
    def longest: (String, Double) = requests.maxBy(_._2) match { case (request, nanos) => ClickHouseFixture.named(request) -> nanos / 1e6 }
  }

  test("the declared block at the admission limit: one block that fits, and one account over it is refused whole with nothing but the surviving DDL") {
    val limit = ClickHouseSearchAdmission.PrefixRows
    def configOf(users: Int): Config = {
      val base = Fixtures.config()
      base.copy(users = List.tabulate(users)(i => base.users.head.copy(id = s"declared-$i", login = s"declared-$i")))
    }
    val os = java.lang.management.ManagementFactory.getOperatingSystemMXBean
    def run(fixture: ClickHouseFixture, root: Path, users: Int): (Timed, Timed, Double) = {
      val config = configOf(users)
      val (engineWire, probeWire) = (new Timed(fixture.db.wire()), new Timed(fixture.db.wire()))
      val engine = fixture.over(_ => engineWire)
      val settings = Engines.config(fixture.db, Engines.Units)
      val began = System.nanoTime()
      ClickHouseDeclaredBootstrap.startOn(engine, probeWire, settings, config, EmbeddingResolution.declared(config, None), Placement.OnDisk(root), Seam.none)
        .use(ready => IO.blocking {
          assertEquals(ready.native.reading(Users.all).size, users)
          assertEquals(ready.native.reading(ClickHouseFileRows.archiveRoot).map(_.ready), Some(true))
        }).unsafeRunSync()
      (engineWire, probeWire, (System.nanoTime() - began) / 1e9)
    }
    ClickHouseFixture { fixture => filesRoot(fixture.db) { parent =>
      val root = Files.createDirectory(parent.resolve("raw"), privateAccess)
      val load = os.getSystemLoadAverage
      val (engineWire, probeWire, seconds) = run(fixture, root, limit)
      val block = engineWire.blocks.maxBy(_.body.length)
      val rows = block.body.count(_ == '\n'.toByte)
      println(f"ClickHouse declared start fit: $limit users, 0 edges; block $rows versions with header, ${block.body.length} bytes; " +
        f"${engineWire.requests.size} engine statements, ${probeWire.requests.size} inventory statements; longest engine statement ${engineWire.longest._1} ${engineWire.longest._2}%.0f ms, " +
        f"longest inventory statement ${probeWire.longest._1} ${probeWire.longest._2}%.0f ms; $seconds%.2f s; load $load%.2f -> ${os.getSystemLoadAverage}%.2f (1 min)")
    }}
    ClickHouseFixture { fixture => filesRoot(fixture.db) { parent =>
      val root = Files.createDirectory(parent.resolve("raw"), privateAccess)
      val config = configOf(limit + 1)
      // The tables are the surviving DDL; before the refusal the database is a proved empty prepared schema.
      val settings = Engines.config(fixture.db, Engines.Units)
      val engine = fixture.engine()
      engine.createTables(declaredTables(fixture, config)).unsafeRunSync()
      val before = image(fixture.db, Some(root))
      val probe = new Timed(fixture.db.wire())
      val failure = intercept[StorageFailure](ClickHouseDeclaredBootstrap.startOn(fixture.engine(), probe, settings, config, EmbeddingResolution.declared(config, None),
        Placement.OnDisk(root), Seam.none).use(_ => IO.unit).unsafeRunSync())
      assertEquals(StorageFailure.code(failure), Some("unit-too-large"))
      assertEquals(image(fixture.db, Some(root)), before, "both namespaces, epochs, targets, ledger and the disk are the before-image")
      println(s"ClickHouse declared start nonfit: ${limit + 1} users refused whole; ${probe.requests.size} inventory statements before the refusal")
    }}
  }
}
