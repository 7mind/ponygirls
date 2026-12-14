package chronicle.storage.clickhouse

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.NativeStoreSettings.Placement
import chronicle.storage.files.{ByteFailure, DiskImmutableBytes}
import java.nio.file.{Files, Path}
import java.nio.file.attribute.PosixFilePermissions
import ponygirls.clickhouse.{Columns, EngineConfig, KeyRange, Row, TestDatabase}
import ponygirls.retrieval.ManifestEvent
import ponygirls.retrieval.clickhouse.ClickHouseManifestLedger
import scala.jdk.CollectionConverters.*
import scala.util.Using

/** The ordinary change of the embedding declaration of a dark ClickHouse archive ([[ClickHouseDeclaredBootstrap]],
  * [[ClickHouseDeclaredTransition]]): the old deployment is proved whole from what it stored, the requested change is
  * validated apart, only the tables of a new width are made, and the adoption is recorded in the deciding writer. Every
  * case starts real declared configurations; nothing is pre-registered. Damage is planted by typed operations of the
  * store's own stored form and read back before the product is called. */
final class ClickHouseDeclaredTransitionTest extends ClickHouseAdmissionLoad {
  import ClickHouseDeclaredBootstrap.{Probe, Ready, Reason, Refused, Seam, Standing}
  import ClickHouseSelectedFixture.filesRoot
  import ChronicleKinds.*

  override val munitTimeout = ClickHouseAdapter.LegBound

  private val ledger = new ClickHouseManifestLedger(EmbeddingLedger.namespace)
  private val privateAccess = PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------"))
  private def engineSettings(fixture: ClickHouseFixture): EngineConfig = EngineConfig.production(fixture.db.endpoint)

  /** The same service under another declaration: its width is what changes (and so its space, and its profile). */
  private def wider(config: Config, dimensions: Int): Config = config.copy(embedding = config.embedding.copy(dimensions = dimensions))
  private def space(config: Config): String = IndexProfileCatalog.current(config).preferred.embedding.id
  private def profile(config: Config): String = IndexProfileCatalog.current(config).preferred.profile
  /** What a declared start adopts for `config`: its space, without details. */
  private def manifest(config: Config) = ponygirls.retrieval.EmbeddingManifest(EmbeddingSpaceDescriptor.from(config.embedding), None)

  private def probed(fixture: ClickHouseFixture, config: Config, placement: Placement): Probe =
    ClickHouseDeclaredBootstrap.probe(engineSettings(fixture), config, placement).unsafeRunSync()

  /** Starts as the launcher does: one observation, the resolution made on its `saved`, the start on that observation. */
  private def started[A](fixture: ClickHouseFixture, config: Config, placement: Placement, observation: Option[Probe] = None, seam: Seam = Seam.none)(use: Ready => A): A = {
    val seen = observation.getOrElse(probed(fixture, config, placement))
    val resolution = EmbeddingResolution.declared(config, seen.saved)
    ClickHouseDeclaredBootstrap.start(engineSettings(fixture), config, resolution, placement, seen, seam).use(ready => IO.blocking(use(ready))).unsafeRunSync()
  }
  private def refusal(work: => Any): Standing = intercept[Refused](work).standing
  private def unsafe(reason: Reason): Standing => Boolean = { case Standing.Unsafe(found, _) => found == reason; case _ => false }

  private def slots(fixture: ClickHouseFixture): Long = fixture.db.rows("SELECT count() AS slots FROM control WHERE kind = 'commit'").head.whole("slots")
  private def places(fixture: ClickHouseFixture): Vector[String] =
    fixture.db.rows(s"SELECT key FROM control WHERE kind = '${ClickHouseManifestLedger.Kind}' AND deleted = 0 ORDER BY key").map(_.text("key"))
  private def tableNames(fixture: ClickHouseFixture): Set[String] = fixture.db.rows("SELECT name FROM system.tables WHERE database = currentDatabase()").map(_.text("name")).toSet

  private val content = UploadFixtures.header(3) ++ UploadFixtures.pi("u", "s", "user", "a changed declaration", 1)
  private def upload(ready: Ready): api.IngestReceipt = {
    val uploads = ready.native.uploadStore(UploadPolicy.production)
    val opened = uploads.open("a", UploadFixtures.declaration(UploadFixtures.source(), 0, content, None))
    UploadFixtures.send(uploads, "a", opened.uploadId, UploadFixtures.part(0, content))
    uploads.commit("a", opened.uploadId)
  }
  private def raw(ready: Ready, receipt: api.IngestReceipt): String =
    ready.native.rawStore(RawStream.Policy.production.epochWindowBytes).raw("a", receipt.sessionId, Some(receipt.revision)).files.map(_.content).mkString

  /** What a deployment is, as the committed state shows it: the placed history of its identity (the newest first), its
    * registry, its owners' targets, its jobs, the change orders and the physical tables. */
  private final case class Deployed(history: List[String], places: Vector[String], spaces: Set[String], profiles: Set[String], targets: Map[String, (String, Long)],
      jobs: Vector[(String, Boolean, Option[String])], changes: Vector[(Long, EmbeddingSpaceChange.Record)], tables: Set[String], slots: Long)
  private def deployed(fixture: ClickHouseFixture): Deployed = {
    val (history, spaces, profiles, targets, jobs, changes) = fixture.engine().read { view =>
      (ledger.history(view, 10).map(_.manifest.id), Users.rest(view, Space, view.range(Space.page()(None, Users.PageRows))).map(row => SpaceRow.checked(row).id).toSet,
        Users.rest(view, Profile, view.range(Registry.page)).map(row => ProfileRow.value(row).profile).toSet,
        Users.rest(view, Target, view.range(Target.page()(None, Users.PageRows))).map(TargetRow.value).map((owner, target) => owner -> (target.profile -> target.epoch)).toMap,
        Users.rest(view, JobRows.kind, view.range(JobRows.kind.page()(None, Users.PageRows))).map(row => JobRows.value(JobRows.kind, row.body))
          .map(job => (job.profile, job.unfinished, job.error)),
        Users.rest(view, SpaceChangeRow.kind, view.range(SpaceChangeRow.kind.page()(None, Users.PageRows))).map(SpaceChangeRow.value))
    }.unsafeRunSync()
    Deployed(history, places(fixture), spaces, profiles, targets, jobs, changes, tableNames(fixture), slots(fixture))
  }

  private type Image = (Vector[(String, String)], Vector[(Long, String, String, String, Long, Long)], Vector[(String, Option[Vector[Byte]])])
  /** Every definition, every physical row of `control` and every byte of the directory, as they are stored. */
  private def image(db: TestDatabase, directory: Option[Path]): Image = {
    val tables = db.rows("SELECT name, create_table_query FROM system.tables WHERE database = currentDatabase() ORDER BY name").map(row => row.text("name") -> row.text("create_table_query"))
    val control = db.rows("SELECT seq, kind, key, body, deleted, n1 FROM control ORDER BY seq, kind, key").map(row => (row.whole("seq"), row.text("kind"), row.text("key"), row.text("body"), row.whole("deleted"), row.whole("n1")))
    (tables, control, directory.fold(Vector.empty[(String, Option[Vector[Byte]])])(listing))
  }
  private def listing(root: Path): Vector[(String, Option[Vector[Byte]])] = Using.resource(Files.walk(root)) { walk =>
    walk.iterator().asScala.toVector.map(entry => root.relativize(entry).toString -> Option.when(Files.isRegularFile(entry))(Files.readAllBytes(entry).toVector)).sortBy(_._1)
  }

  test("switch, keep, return: a new width is one adoption, one retargeting and its own tables; an unchanged start adds nothing; a return is a new place; a new profile on a new space strands owners") {
    ClickHouseFixture { fixture =>
      val a = Fixtures.config()
      val b = wider(a, 5)
      val receipt = started(fixture, a, Placement.InStore)(ready => upload(ready))
      val first = deployed(fixture)
      assertEquals((first.history, first.places.size, first.spaces, first.profiles), (List(space(a)), 1, Set(space(a)), Set(profile(a))))
      assertEquals(first.targets.values.toSet, Set(profile(a) -> 0L))
      assert(first.jobs.nonEmpty && first.jobs.forall(_._2), "queued work under the first profile")
      assertEquals(first.changes, Vector.empty)

      // B: a new width. Its tables, its registry rows, its retargeting and its adoption; the old width stays.
      val onB = started(fixture, b, Placement.InStore) { ready =>
        assertEquals(raw(ready, receipt), content.raw, "the archive's bytes are the archive's")
        ready.lines
      }
      val second = deployed(fixture)
      assertEquals((second.history, second.places.size), (List(space(b), space(a)), 2))
      assertEquals((second.spaces, second.profiles), (Set(space(a), space(b)), Set(profile(a), profile(b))))
      assertEquals(second.tables -- first.tables, Set("ch_vectors_5", "retrieval_manifest_vectors_5"))
      assertEquals(first.tables -- second.tables, Set.empty[String])
      assertEquals(second.targets.values.toSet, Set(profile(b) -> 1L))
      assertEquals(second.changes.map(_._1), Vector(1L))
      assertEquals(second.changes.head._2.profile, profile(b))
      assert(second.jobs.filter(_._1 == profile(a)).forall(job => !job._2 && job._3.contains(EmbeddingSpaceChange.superseded)), "the old profile's work ended by the change")
      assert(second.jobs.exists(job => job._1 == profile(b) && job._2), "the work is queued under the new profile")
      assert(onB.contains(ManifestEvent.Adopted(Some(space(a)), manifest(b)).line), onB.toString)
      assert(onB.contains(second.changes.head._2.line), "the report is of the committed retargeting")

      // B again: nothing is committed and no place is added.
      val kept = started(fixture, b, Placement.InStore) { ready => ready.lines }
      assertEquals(deployed(fixture), second)
      assert(!kept.exists(_.startsWith("embedding manifest adopted")), kept.toString)

      // A again: an earlier declaration is a new place, a new change order, no DDL.
      val onA = started(fixture, a, Placement.InStore) { ready => assertEquals(raw(ready, receipt), content.raw); ready.lines }
      val third = deployed(fixture)
      assertEquals((third.history, third.places.size), (List(space(a), space(b), space(a)), 3))
      assertEquals(third.tables, second.tables)
      assertEquals(third.targets.values.toSet, Set(profile(a) -> 2L))
      assertEquals(third.changes.map(_._1), Vector(1L, 2L))
      assertEquals(third.changes.last._2.profile, profile(a))
      assert(third.jobs.exists(job => job._1 == profile(a) && job._2) && third.jobs.filter(_._1 == profile(b)).forall(!_._2))
      assert(onA.contains(ManifestEvent.Adopted(Some(space(b)), manifest(a)).line) && onA.contains(third.changes.last._2.line))
      // The archive with a width history is an ordinary archive of A: a restart is a kept adoption.
      started(fixture, a, Placement.InStore)(ready => assertEquals(ready.native.reading(ClickHouseFileRows.archiveRoot), None))
      assertEquals(deployed(fixture), third)

      // A new space and a new annotation: the owners are of another annotation identity and keep their profile; the start says so.
      val c = EmbeddingSpaceCases.annotated(wider(a, 7), "other-annotation")
      val onC = started(fixture, c, Placement.InStore) { ready => ready.lines }
      val fourth = deployed(fixture)
      assertEquals(fourth.history.head, space(c))
      assertEquals(fourth.targets, third.targets, "no owner is moved to a profile of another annotation identity")
      assert(onC.contains(EmbeddingLedger.Settled.strandedLine(third.targets.size)), onC.toString)
    }
  }

  test("a continuation of an earlier observation fails, also where the archive returned to an identical adoption; a new observation proceeds") {
    ClickHouseFixture { fixture =>
      val a = Fixtures.config()
      val b = wider(a, 5)
      started(fixture, a, Placement.InStore)(_ => ())
      val old = probed(fixture, a, Placement.InStore)
      assert(old.standing.isInstanceOf[Standing.Archive] && old.occurrence.nonEmpty)
      started(fixture, b, Placement.InStore)(_ => ())
      started(fixture, a, Placement.InStore)(_ => ())
      val moved = image(fixture.db, None)
      refusal(started(fixture, a, Placement.InStore, Some(old))(_ => fail("started on an earlier observation"))) match {
        case Standing.Unsafe(Reason.Moved, Some(_)) => ()
        case other => fail(s"expected a moved deployment, found $other")
      }
      assertEquals(image(fixture.db, None), moved, "no block, no table, no adoption")

      // The same adoption payload at a later place: rows of the ledger as the first adoption wrote them.
      val first = fixture.engine().read(view => view.range(KeyRange(ClickHouseManifestLedger.Kind, "", None, 1, reverse = false)).head).unsafeRunSync()
      val replica = first.key.dropRight(ClickHouseManifestLedger.PlaceDigits) + ("0" * (ClickHouseManifestLedger.PlaceDigits - 1) + "9")
      fixture.engine().write(_.put(Row(ClickHouseManifestLedger.Kind, replica, first.body, first.columns))).unsafeRunSync()
      assertEquals(places(fixture).size, 4, "read back: the identical payload is a later place")
      val head = slots(fixture)
      started(fixture, a, Placement.InStore)(_ => ())
      assertEquals(slots(fixture), head, "an unchanged start on a new observation is no block")
      refusal(started(fixture, a, Placement.InStore, Some(old))(_ => fail("started on an earlier observation"))) match {
        case Standing.Unsafe(Reason.Moved, Some(_)) => ()
        case other => fail(s"expected a moved deployment, found $other")
      }
      assertEquals(slots(fixture), head, "the identical adoption payload at a later place is not the observed occurrence")

      // A changed declaration observed, then completed by another start: the continuation fails.
      val change = probed(fixture, wider(a, 6), Placement.InStore)
      assert(change.standing.isInstanceOf[Standing.Changed], change.standing.toString)
      started(fixture, wider(a, 6), Placement.InStore)(_ => ())
      val done = image(fixture.db, None)
      refusal(started(fixture, wider(a, 6), Placement.InStore, Some(change))(_ => fail("started on an earlier observation"))) match {
        case Standing.Unsafe(Reason.Moved, Some(_)) => ()
        case other => fail(s"expected a moved deployment, found $other")
      }
      assertEquals(image(fixture.db, None), done)
      started(fixture, wider(a, 6), Placement.InStore)(_ => ())
    }
  }

  test("a damaged old deployment is refused, never repaired and never built over; an arbitrary table is foreign; a legitimate new width is not damage") {
    val a = Fixtures.config()
    val b = wider(a, 5)
    def plant(label: String)(damage: ClickHouseFixture => Boolean)(expected: Standing => Boolean): Unit = ClickHouseFixture { fixture =>
      started(fixture, a, Placement.InStore)(_ => ())
      assert(damage(fixture), s"$label: the plant is read back before the product is called")
      val before = image(fixture.db, None)
      val found = probed(fixture, b, Placement.InStore).standing
      assert(expected(found), s"$label: $found")
      val refused = refusal(started(fixture, b, Placement.InStore)(_ => fail(s"$label started")))
      assert(expected(refused), s"$label: $refused")
      assertEquals(image(fixture.db, None), before, label)
    }
    /** Deletes a row through the engine and reads the physical log: the newest version of the key is a delete. */
    def deleted(fixture: ClickHouseFixture, kind: String, key: String): Boolean = {
      fixture.engine().write(_.delete(kind, key)).unsafeRunSync()
      fixture.db.rows(s"SELECT deleted FROM control WHERE kind = '$kind' AND key = '$key' ORDER BY seq DESC LIMIT 1").map(_.whole("deleted")) == Vector(1L)
    }
    def firstKey(fixture: ClickHouseFixture, kind: String): String = fixture.engine().read(_.range(KeyRange(kind, "", None, 5, reverse = false)).map(_.key).head).unsafeRunSync()

    plant("a lost old width table") { fixture => fixture.db.command("DROP TABLE ch_vectors_3 SYNC"); !tableNames(fixture)("ch_vectors_3") }(unsafe(Reason.Incomplete))
    plant("a lost old profile")(fixture => deleted(fixture, Profile.name, Profile.key(profile(a))))(unsafe(Reason.Registry))
    // Without its space row no table of the old width is accounted for: foreign.
    plant("a lost old space")(fixture => deleted(fixture, Space.name, Space.key(space(a))))(unsafe(Reason.Catalogue))
    plant("a lost lexical rule")(fixture => deleted(fixture, "retrieval.lex-rule", firstKey(fixture, "retrieval.lex-rule")))(unsafe(Reason.Rules))
    plant("a lost adoption")(fixture => deleted(fixture, ClickHouseManifestLedger.Kind, firstKey(fixture, ClickHouseManifestLedger.Kind)))(unsafe(Reason.Unadopted))
    plant("an arbitrary table of a proper definition and an unrequested width") { fixture =>
      fixture.engine().createTables(List(ChronicleTables.vectors(7))).unsafeRunSync(); tableNames(fixture)("ch_vectors_7")
    }(unsafe(Reason.Catalogue))
    plant("a requested width's table that already holds a row") { fixture =>
      fixture.engine().createTables(List(ChronicleTables.vectors(5))).unsafeRunSync()
      fixture.db.command("INSERT INTO ch_vectors_5 (namespace, source, stage, ordinal, embedding) VALUES ('n', 's', 'x', 0, [1, 2, 3, 4, 5])")
      fixture.db.rows("SELECT count() AS rows FROM ch_vectors_5").head.whole("rows") == 1L
    }(unsafe(Reason.Occupied))
    plant("a layout of another number") { fixture =>
      fixture.engine().write(_.put(LayoutRow.row(LayoutVersion + 1))).unsafeRunSync()
      fixture.engine().read(_.get(Layout.name, LayoutKey)).unsafeRunSync().contains(LayoutRow.row(LayoutVersion + 1))
    }(unsafe(Reason.LayoutNumber))
    plant("a reservation of a transfer") { fixture =>
      val reserved = Row(ClickHouseTransferRows.State, ClickHouseTransferRows.Archive, "", Columns.empty.copy(s1 = ClickHouseTransferRows.Approved))
      fixture.engine().write(_.put(reserved)).unsafeRunSync()
      fixture.engine().read(_.get(reserved.kind, reserved.key)).unsafeRunSync().contains(reserved)
    } {
      case Standing.Transfer(_, ClickHouseDeclaredBootstrap.Mode.Reserved) => true; case _ => false
    }
    // The lost profile of an EARLIER width, after a return no owner targets it: the history is damaged, and neither the change to it nor a kept start passes.
    ClickHouseFixture { fixture =>
      started(fixture, a, Placement.InStore)(_ => ())
      started(fixture, b, Placement.InStore)(_ => ())
      started(fixture, a, Placement.InStore)(_ => ())
      assert(deleted(fixture, Profile.name, Profile.key(profile(b))), "the plant is read back before the product is called")
      val before = image(fixture.db, None)
      List(b, a).foreach { requested =>
        assert(unsafe(Reason.Registry)(probed(fixture, requested, Placement.InStore).standing))
        assert(unsafe(Reason.Registry)(refusal(started(fixture, requested, Placement.InStore)(_ => fail("started over a lost profile")))))
      }
      assertEquals(image(fixture.db, None), before, "nothing is written, the profile is not made again")
    }
  }

  test("on a disk: the confirmed root is held before the change; a substituted directory is refused; an interruption after the new tables leaves only them, which the same declaration resumes and another refuses") {
    ClickHouseFixture { fixture => filesRoot(fixture.db) { parent =>
      val root = Files.createDirectory(parent.resolve("raw"), privateAccess)
      val away = parent.resolve("held")
      val placement = Placement.OnDisk(root)
      val a = Fixtures.config()
      val b = wider(a, 5)
      val receipt = started(fixture, a, placement)(ready => upload(ready))
      val bound = fixture.engine().read(ClickHouseFileRows.archiveRoot).unsafeRunSync().getOrElse(fail("no root"))
      assertEquals(bound.ready, true)
      val before = image(fixture.db, Some(root))

      // A holder of the ordinary root elsewhere: refused before any table is made.
      Using.resource(DiskImmutableBytes.openExclusive(root, bound.binding)) { _ =>
        intercept[ByteFailure.Busy](started(fixture, b, placement)(_ => fail("started beside a holder")))
      }
      assertEquals(image(fixture.db, Some(root)), before)
      // A directory that is not the root: refused before any table is made; the original is untouched.
      Files.move(root, away)
      Files.createDirectory(root, privateAccess)
      intercept[ByteFailure](started(fixture, b, placement)(_ => fail("adopted an unrelated directory")))
      assertEquals(tableNames(fixture), before._1.map(_._1).toSet)
      assertEquals(listing(root), Vector("" -> None))
      Files.delete(root)
      Files.move(away, root)
      assertEquals(image(fixture.db, Some(root)), before)

      // Interrupted after the new tables, before the block: only DDL survives.
      val ddl = new RuntimeException("stopped after the DDL")
      assert(intercept[RuntimeException](started(fixture, b, placement, seam = new Seam(IO.unit, IO.raiseError(ddl), IO.unit))(_ => ())) eq ddl)
      val residue = image(fixture.db, Some(root))
      assertEquals(residue._1.map(_._1).toSet -- before._1.map(_._1), Set("ch_vectors_5", "retrieval_manifest_vectors_5"))
      assertEquals((residue._2, residue._3), (before._2, before._3), "the control log and the directory are as they were")
      // Another declaration, and the earlier one, find those tables foreign: refused, nothing repaired.
      List(wider(a, 7), a).foreach { other =>
        refusal(started(fixture, other, placement)(_ => fail("started beside the residue"))) match {
          case Standing.Unsafe(Reason.Catalogue, _) => ()
          case found => fail(s"expected the residue refused as foreign, found $found")
        }
        assertEquals(image(fixture.db, Some(root)), residue)
      }
      // The same declaration is Changed again (its tables are the request's) and goes on: an interruption after the commit too.
      assert(probed(fixture, b, placement).standing.isInstanceOf[Standing.Changed])
      val committed = new RuntimeException("stopped after the commit")
      assert(intercept[RuntimeException](started(fixture, b, placement, seam = new Seam(IO.unit, IO.unit, IO.raiseError(committed)))(_ => ())) eq committed)
      val done = deployed(fixture)
      assertEquals((done.history, done.places.size), (List(space(b), space(a)), 2))
      assertEquals(listing(root), before._3, "the directory is the original's")
      assertEquals(fixture.engine().read(ClickHouseFileRows.archiveRoot).unsafeRunSync(), Some(bound))
      assert(probed(fixture, b, placement).standing.isInstanceOf[Standing.Archive])
      started(fixture, b, placement)(ready => assertEquals(raw(ready, receipt), content.raw))
      assertEquals(deployed(fixture), done, "an unchanged start adds nothing")
    }}
  }

  test("a new profile on the known space is a kept adoption: its registry rows, no place, no table, no owner moved") {
    ClickHouseFixture { fixture =>
      val a = Fixtures.config()
      val p = EmbeddingSpaceCases.annotated(a, "other-annotation")
      started(fixture, a, Placement.InStore)(_ => ())
      val before = deployed(fixture)
      probed(fixture, p, Placement.InStore).standing match {
        case Standing.Changed(_, change) => assertEquals(change.tables, Vector.empty[String])
        case other => fail(s"expected a changed declaration, found $other")
      }
      val lines = started(fixture, p, Placement.InStore)(_.lines)
      val after = deployed(fixture)
      assertEquals(after.profiles, Set(profile(a), profile(p)))
      assertEquals((after.history, after.places, after.targets, after.changes, after.tables), (before.history, before.places, before.targets, before.changes, before.tables))
      assert(lines.contains(ManifestEvent.Kept(space(a)).line), lines.toString)
      assert(!lines.exists(_.startsWith("embedding manifest adopted")), lines.toString)
      // Both profiles are registered now: each is the archive as it stands.
      assert(probed(fixture, p, Placement.InStore).standing.isInstanceOf[Standing.Archive])
      assert(probed(fixture, a, Placement.InStore).standing.isInstanceOf[Standing.Archive])
    }
  }

  test("the owners of one change: a change of the most owners that it takes is carried to its end, and one more is refused whole before any table is made") {
    val limit = ClickHouseDeclaredTransition.Owners
    def configOf(users: Int): Config = {
      val base = Fixtures.config()
      base.copy(users = List.tabulate(users)(i => base.users.head.copy(id = s"declared-$i", login = s"declared-$i")))
    }
    val os = java.lang.management.ManagementFactory.getOperatingSystemMXBean
    ClickHouseFixture { fixture =>
      val a = configOf(limit)
      started(fixture, a, Placement.InStore)(_ => ())
      val load = os.getSystemLoadAverage
      val began = System.nanoTime()
      started(fixture, wider(a, 5), Placement.InStore)(ready => assertEquals(ready.native.reading(Users.all).size, limit))
      val seconds = (System.nanoTime() - began) / 1e9
      val after = deployed(fixture)
      assertEquals((after.history.size, after.targets.size, after.targets.values.toSet.size, after.changes.size), (2, limit, 1, 1))
      println(f"ClickHouse declared transition fit: $limit owners retargeted by one change; $seconds%.2f s; load $load%.2f -> ${os.getSystemLoadAverage}%.2f (1 min)")
    }
    ClickHouseFixture { fixture =>
      val over = configOf(limit + 1)
      started(fixture, over, Placement.InStore)(_ => ())
      val before = image(fixture.db, None)
      val refusedAt = System.nanoTime()
      val failure = intercept[StorageFailure](started(fixture, wider(over, 5), Placement.InStore)(_ => fail("started over the limit")))
      assertEquals((StorageFailure.code(failure), StorageFailure.state(failure)), (Some("unit-too-large"), Some("transition-owners")))
      assertEquals(image(fixture.db, None), before, "nothing of the refused change exists, not even its tables")
      println(f"ClickHouse declared transition nonfit: ${limit + 1} owners refused whole in ${(System.nanoTime() - refusedAt) / 1e9}%.2f s; before-image kept")
    }
  }
}
