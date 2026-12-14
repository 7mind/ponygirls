package chronicle.storage.clickhouse

import cats.effect.{Deferred, IO, Ref}
import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.storage.transfer.{Backend, FreezeId, FreezeRequest, Frozen, NativeHead, Reservation, TargetId}
import chronicle.storage.transfer.Manifest.{Digest, Header, Placement, utf8}
import java.time.Instant
import java.util.UUID
import ponygirls.clickhouse.*
import ponygirls.retrieval.*
import ponygirls.retrieval.clickhouse.ClickHouseRetrieval
import ponygirls.retrieval.lexical.LexicalRule

private[clickhouse] object CollectionCases {
  val config: Config = ClickHouseFixture.config
  val catalog: IndexProfileCatalog = IndexProfileCatalog.current(config)
  val profile: RetrievalProfile = SearchUnits.profile(catalog.preferred)
  val alternate: RetrievalProfile = profile.copy(space = profile.space.copy(dimensions = profile.space.dimensions + 1))
  val olderChronicle: StagedTable = ChronicleTables.vectors(alternate.space.dimensions)

  def binding(namespace: String, profile: Option[RetrievalProfile]): ClickHouseRetrieval =
    new ClickHouseRetrieval(namespace, profile, SearchPolicy.candidatesPerLeg, None, RetrievalLayout.Manifest)

  val pieces: ClickHouseRetrieval = binding(SessionProjection.piecesNamespace, Some(profile))
  val heads: ClickHouseRetrieval = binding(SessionProjection.headsNamespace, None)
  val olderManifest: StagedTable = binding(SessionProjection.piecesNamespace, Some(alternate)).tables.find(t => !pieces.tables.contains(t)).get

  def inventory(fixture: ClickHouseFixture, engine: ClickHouseEngine, placement: Placement): ClickHouseCollectionInventory =
    new ClickHouseCollectionInventory(engine, Engines.config(fixture.db, Engines.Units), catalog, placement)

  def ordinary(fixture: ClickHouseFixture, engine: ClickHouseEngine): ClickHouseStorage = {
    val storage = fixture.storage(engine, config)
    storage.start(ArchiveDeclaration.of(config, catalog), _ => ())
    storage
  }
  def prepare(fixture: ClickHouseFixture, engine: ClickHouseEngine): ClickHouseStorage = {
    val storage = ordinary(fixture, engine)
    engine.createTables(pieces.tables ++ heads.tables).unsafeRunSync()
    engine.write { view =>
      pieces.migrate(view, None)
      heads.migrate(view, None)
      ()
    }.unsafeRunSync()
    storage
  }

  def head(fixture: ClickHouseFixture): Long = fixture.db.rows("SELECT max(seq) AS h FROM control").head.whole("h")
  // Compare all control versions, including any runtime floor records, without guessing their private kind.
  def control(fixture: ClickHouseFixture): Vector[String] = fixture.db.rows(
    "SELECT toJSONString(tuple(seq, kind, key, deleted, body, n1, n2, s1, s2)) AS row FROM control ORDER BY seq, kind, key")
    .map(_.text("row"))
  def messages(fixture: ClickHouseFixture): Vector[(String, String)] =
    fixture.db.rows(s"SELECT stage, value FROM ${ChronicleTables.Messages.name} ORDER BY stage, ordinal").map(r => r.text("stage") -> r.text("value"))

  def reservation(fixture: ClickHouseFixture): Reservation = {
    val id = FreezeId(UUID.randomUUID())
    val uuid = fixture.db.rows("SELECT toString(uuid) AS id FROM system.databases WHERE name = currentDatabase()").head.text("id")
    val target = TargetId(UUID.fromString(uuid), fixture.db.name, Backend.ClickHouse)
    val digest = Digest.hash(utf8("owned fixture"))
    val header = Header(PostgresLifecycle.searchFillSchema._2, UUID.randomUUID(), id.value, Instant.EPOCH, Placement.Store,
      digest, digest, digest, digest)
    Reservation(Frozen(FreezeRequest(id, target, Placement.Store), header), digest)
  }
}

final class ClickHouseCollectionInventoryTest extends munit.FunSuite {
  override val munitTimeout = ClickHouseAdapter.LegBound

  import CollectionCases.*
  import ClickHouseCollectionInventory.{Reason, Refused, MissingPrivileges}

  private def hold(engine: ClickHouseEngine): Vector[PublishedVector] = {
    val source = UUID.randomUUID().toString
    val owners = Set("a")
    val authority = Some(ManifestAuthority("held-test", Some("run")))
    val metadata = ManifestDescription(Vector.empty, owners, eligible = true, archived = false, None)
    val chunk = InputChunk("leaf", "held bytes", ChunkProvenance("metadata", Some("/description"), None, None))
    val piece = RestorePiece(chunk, HeldOrdinal.Legacy(None), Some(List(1.0, 0.0, 0.0)))
    val progress = HeldProgress.append(StageProgress.Empty, piece)
    val origin = HeldPublication("legacy", source, Incarnation(0L, true), ManifestPin("exported", "immutable-pin"), owners, None,
      LexicalRule.id, ManifestMode.Vectors(profile, ManifestVectorForm.Float32), progress.next, progress.digest)
    val store = pieces.units(engine)
    (for {
      _ <- store.unit(_.createIncarnation(source, Incarnation.Initial)(true))
      request <- store.unit { unit =>
        val life = unit.incarnation(source)
        val draft = unit.beginDescription(DescriptionSpec(source, life, DescriptionTarget.Install("held", None, owners), "held", metadata, 0))
        RestoreSpec(StageSpec(source, life, "held", None, authority.get, LexicalRule.id, ManifestMode.WordsOnly, progress.next, draft,
          owners, None, None, progress.digest, None), origin, "owned-export")
      }
      proof: HeldProof = _ == HeldAccess.Import(request)
      token <- store.unit(_.beginRestore(request)(authority, proof))
      _ <- store.unit(_.restorePart(token, RestorePart.Chunks(0, Vector(piece)))(authority, proof))
      _ <- store.unit(_.sealRestore(token, progress, 0)(authority, proof))
      pin <- store.unit(_.restore(token)(authority, proof))
      held = origin.copy(namespace = pieces.namespace, incarnation = token.stage.incarnation, pin = pin)
      answer <- store.read(_.publishedVectors(source, pin, 0, 1, ReadDeadline.StoreDefault)(_ == HeldAccess.Export(held)))
    } yield answer.pieces).unsafeRunSync()
  }

  test("read-only inventory includes named Chronicle and held Manifest payloads and earlier widths") { ClickHouseFixture { fixture =>
    val (engine, wire) = fixture.recorded()
    val storage = prepare(fixture, engine)
    storage.ingest("a", Fixtures.snapshot())
    assertEquals(hold(engine).map(_.components), Vector(List(1.0, 0.0, 0.0)))
    engine.createTables(List(olderChronicle, olderManifest)).unsafeRunSync()
    val heldTable = heads.tables.find(_.name.endsWith("held_vectors")).get
    def observed() = (head(fixture), control(fixture), messages(fixture),
      fixture.db.rows(s"SELECT stage, embedding FROM ${heldTable.name}").map(r => r.text("stage") -> r.wholes("embedding")))
    val before = observed()
    assert(before._3.nonEmpty && before._4.nonEmpty)
    val sent = wire.requests.size
    val found = inventory(fixture, engine, Placement.Store).read.unsafeRunSync()
    val expected = ChronicleTables.all(List(profile.space.dimensions, alternate.space.dimensions)) ++ pieces.tables ++ heads.tables :+ olderManifest
    assertEquals(found.staged.toSet, expected.toSet)
    assertEquals(found.head, before._1)
    assertEquals(observed(), before)
    assert(!wire.requests.drop(sent).map(ClickHouseFixture.text).exists(sql =>
      List("ALTER TABLE ", "INSERT INTO ", "CREATE TABLE ", "DROP TABLE ").exists(sql.startsWith)))
  }}

  test("a dropped earlier Manifest vector table still named by a published range refuses inventory") { ClickHouseFixture { fixture =>
    val engine = fixture.engine()
    prepare(fixture, engine)
    val source = UUID.randomUUID().toString
    val owners = Set("a")
    val authority = Some(ManifestAuthority("earlier-width", None))
    val metadata = ManifestDescription(Vector.empty, owners, eligible = true, archived = false, None)
    val chunk = InputChunk("leaf", "earlier vector", ChunkProvenance("metadata", Some("/description"), None, None))
    val vector = List(1.0, 0.0, 0.0)
    val progress = StageProgress.append(StageProgress.Empty, chunk, Some(vector))
    val store = pieces.units(engine)
    val pin = (for {
      _ <- store.unit(_.createIncarnation(source, Incarnation.Initial)(true))
      token <- store.unit { unit =>
        val life = unit.incarnation(source)
        val draft = unit.beginDescription(DescriptionSpec(source, life, DescriptionTarget.Install("earlier", None, owners), "earlier", metadata, 0))
        unit.beginStage(StageSpec(source, life, "earlier", None, authority.get, LexicalRule.id,
          ManifestMode.Vectors(profile, ManifestVectorForm.Float32), 1, draft, owners, None, None, progress.digest, None))(authority)
      }
      _ <- store.unit(_.stagePart(token, StagePart.Chunks(0, Vector(chunk), Vector(Some(vector))))(authority))
      _ <- store.unit(_.sealStage(token, progress, 0)(authority))
      pin <- store.unit(_.installStage(token)(authority))
    } yield pin).unsafeRunSync()
    val changed = config.copy(embedding = config.embedding.copy(dimensions = alternate.space.dimensions, revision = "next-width"))
    val next = IndexProfileCatalog.current(changed)
    fixture.storage(engine, changed).start(ArchiveDeclaration.of(changed, next), _ => ())
    engine.createTables(binding(SessionProjection.piecesNamespace, Some(SearchUnits.profile(next.preferred))).tables).unsafeRunSync()
    assertEquals(store.read(_.manifestHead(source).map(_.pin)).unsafeRunSync(), Some(pin))
    val vectors = pieces.tables.filterNot(heads.tables.contains).head
    assertEquals(fixture.db.rows(s"SELECT count() AS n FROM ${vectors.name}").head.whole("n"), 1L)
    val read = new ClickHouseCollectionInventory(engine, Engines.config(fixture.db, Engines.Units), next, Placement.Store).read
    assert(read.unsafeRunSync().staged.contains(vectors))
    val before = control(fixture)
    val parked = s"${vectors.name}_parked"
    fixture.db.command(s"RENAME TABLE ${vectors.name} TO $parked")
    assertEquals(intercept[ClickHouseFailure](read.unsafeRunSync()).kind, ClickHouseFailure.Kind.Unavailable)
    assertEquals(control(fixture), before)
    fixture.db.command(s"RENAME TABLE $parked TO ${vectors.name}")

    // Keep the published range, its profile and Chronicle's vector table, but lose the profile's space.
    val previous = catalog.preferred
    val spaceKey = ChronicleKinds.Space.key(previous.embedding.id)
    engine.write(_.delete(ChronicleKinds.Space.name, spaceKey)).unsafeRunSync()
    assertEquals(engine.read(_.get(ChronicleKinds.Profile.name, ChronicleKinds.Profile.key(previous.profile))
      .map(ProfileRow.checked(_).space)).unsafeRunSync(), Some(previous.embedding.id))
    assertEquals(store.read(_.manifestHead(source).map(_.pin)).unsafeRunSync(), Some(pin))
    val chronicleVectors = ChronicleTables.vectors(previous.embedding.dimensions)
    assert(fixture.db.rows(s"EXISTS TABLE ${chronicleVectors.name}").head.whole("result") == 1L)
    val dangling = control(fixture)
    fixture.db.command(s"DROP TABLE ${vectors.name} SYNC")
    assertEquals(intercept[ClickHouseFailure](read.unsafeRunSync()).kind, ClickHouseFailure.Kind.Unavailable)
    assertEquals(control(fixture), dangling)
  }}

  test("an absent required table is not a whole inventory") { ClickHouseFixture { fixture =>
    val engine = fixture.engine()
    prepare(fixture, engine)
    val before = head(fixture) -> control(fixture)
    fixture.db.command(s"DROP TABLE ${ChronicleTables.Messages.name} SYNC")
    assertEquals(intercept[Refused](inventory(fixture, engine, Placement.Store).read.unsafeRunSync()).reason, Reason.Catalogue)
    assertEquals(head(fixture) -> control(fixture), before)
  }}

  test("a replaced table with the same name is not a verified collection target") { ClickHouseFixture { fixture =>
    val engine = fixture.engine()
    prepare(fixture, engine)
    val read = inventory(fixture, engine, Placement.Store).read
    assert(read.unsafeRunSync().staged.contains(ChronicleTables.Messages))
    val before = head(fixture) -> control(fixture)
    fixture.db.command(s"DROP TABLE ${ChronicleTables.Messages.name} SYNC")
    fixture.db.command(s"CREATE TABLE ${ChronicleTables.Messages.name} (not_a_stage UInt8) ENGINE = Memory")
    assertEquals(intercept[ClickHouseFailure](read.unsafeRunSync()).kind, ClickHouseFailure.Kind.Layout)
    assertEquals(head(fixture) -> control(fixture), before)
  }}

  test("a hidden earlier width refuses the inventory and the non-deleting schedule names the missing access") { ClickHouseFixture { fixture =>
    val engine = fixture.engine()
    prepare(fixture, engine)
    engine.createTables(List(olderChronicle)).unsafeRunSync()
    val db = fixture.db
    val user = "inventory_test_" + UUID.randomUUID().toString.replace("-", "")
    val policy = s"mask_$user"
    db.command(s"CREATE USER $user IDENTIFIED WITH no_password")
    try {
      val visibility = s"SHOW TABLES ON ${db.name}.*"
      val policies = "SHOW ROW POLICIES ON *.*"
      val partial = List(s"SELECT ON ${db.name}.control", s"SHOW TABLES ON ${db.name}.incarnation", "SELECT ON system.tables",
        "SELECT ON system.databases", "SELECT ON system.detached_tables", "SELECT ON system.row_policies")
      db.command(s"GRANT ${partial.mkString(", ")} TO $user")
      val settings = Engines.config(db, Engines.Units).copy(endpoint = db.endpoint.copy(user = user, passwordFile = None))
      val before = head(fixture) -> control(fixture)
      ClickHouseEngine.resource(settings).use { restricted =>
        val inventory = new ClickHouseCollectionInventory(restricted, settings, catalog, Placement.Store)
        def scheduled: IO[String] = for {
          first <- Ref.of[IO, Boolean](true)
          report <- Deferred[IO, String]
          guard = new ClickHouseCollectionControl.GuardedPass {
            def run(snapshot: ClickHouseCollectionInventory.Snapshot): IO[Collected] = IO(fail("partial catalogue reached a pass"))
          }
          line <- ClickHouseCollectionControl.serving(Some(new ClickHouseCollectionControl.Owner(inventory, guard)),
            _ => first.getAndSet(false).flatMap(open => if (open) IO.unit else IO.never), message => report.complete(message).void).use(_ => report.get)
        } yield line
        def diagnostic(line: String, missing: List[String]): Unit = {
          assert(line.contains("code=collection-not-permitted "))
          assert(line.contains(missing.mkString(", ")))
          assert(!line.contains(db.endpoint.uri.toString))
        }
        val hide = cats.effect.Resource.make(IO.blocking {
          db.command(s"GRANT $visibility, $policies TO $user")
          db.command(s"CREATE ROW POLICY $policy ON system.tables FOR SELECT USING name != '${olderChronicle.name}' TO $user")
        })(_ => IO.blocking(db.command(s"DROP ROW POLICY $policy ON system.tables")))
        for {
          denied <- inventory.read.attempt
          _ <- IO(assertEquals(denied.swap.toOption.get.asInstanceOf[MissingPrivileges].missing, List(visibility, policies)))
          line <- scheduled
          _ <- IO(diagnostic(line, List(visibility, policies)))
          _ <- IO.blocking {
            db.command(s"GRANT $visibility, $policies TO $user")
            // Some installations grant system reads implicitly, but reading the archive always needs this grant.
            db.command(s"REVOKE SELECT ON ${db.name}.control FROM $user")
          }
          noControl <- scheduled
          _ <- IO(diagnostic(noControl, List(s"SELECT ON ${db.name}.control")))
          _ <- IO.blocking(db.command(s"GRANT SELECT ON ${db.name}.control TO $user"))
          _ <- hide.use { _ =>
            for {
              visible <- restricted.read(ChronicleCollectionTables.in(_, List(profile.space.dimensions)))
              _ <- IO(assert(!visible.contains(olderChronicle)))
              filtered <- scheduled
              _ <- IO(diagnostic(filtered, List("unfiltered SELECT ON system.tables")))
            } yield ()
          }
        } yield ()
      }.unsafeRunSync()
      assertEquals(head(fixture) -> control(fixture), before)
    } finally db.command(s"DROP USER $user")
  }}

  private object TransferRun extends ClickHouseTransferFixtureData {
    def completeAuthority(fixture: ClickHouseFixture, engine: ClickHouseEngine): Reservation = {
      val target = new Target(fixture, engine, Engines.Units)
      val source = new FrozenMemory(target.id, authority)
      run(target.importer.reserve(source.admit(target.importer)))
      val verified = verify(target.importer, source)
      run(target.importer.complete(verified, retire(verified), None))
      source.reservation
    }

    def completeRegistry(fixture: ClickHouseFixture, engine: ClickHouseEngine, retained: Vector[EmbeddingSpaceDescriptor]): Reservation = {
      import chronicle.storage.transfer.Manifest.{Record, Value}
      val current = profile.preferred
      val settings = Engines.config(fixture.db, Engines.Units)
      val registry = new ClickHouseTransferRegistryImport(deployment, settings, batches)
      val target = new Target(fixture, engine, Engines.Units, families = Vector(registry))
      val spaces = (current.embedding +: retained).map(s => Record.Space(s.id, s.dimensions, Value.SemanticJson(s.json)))
      val rows = authority ++ spaces ++ Vector(
        Record.Profile(current.profile, current.embedding.id, current.policy.toString, Value.SemanticJson(current.descriptor))) ++
        deployment.users.map(u => Record.OwnerTarget(u.id, current.profile, 0L))
      val source = new FrozenMemory(target.id, rows)
      run(target.importer.reserve(source.admit(target.importer)))
      val verified = verify(target.importer, source)
      run(target.importer.complete(verified, retire(verified), None))
      source.reservation
    }

    def reserve(fixture: ClickHouseFixture, engine: ClickHouseEngine): (Reservation, EmbeddingSpaceDescriptor) = {
      import chronicle.storage.transfer.Manifest.{Record, Value}
      val current = profile.preferred
      val retained = alternate.space.copy(revision = "historical transfer width")
      val settings = Engines.config(fixture.db, Engines.Units)
      val registry = new ClickHouseTransferRegistryImport(deployment, settings, batches)
      val target = new Target(fixture, engine, Engines.Units, families = Vector(registry))
      val rows = authority ++ Vector(
        Record.Space(current.embedding.id, current.embedding.dimensions, Value.SemanticJson(current.embedding.json)),
        Record.Space(retained.id, retained.dimensions, Value.SemanticJson(retained.json)),
        Record.Profile(current.profile, current.embedding.id, current.policy.toString, Value.SemanticJson(current.descriptor))) ++
        deployment.users.map(u => Record.OwnerTarget(u.id, current.profile, 0L))
      val source = new FrozenMemory(target.id, rows)
      run(target.importer.reserve(source.admit(target.importer)))
      source.reservation -> retained
    }
  }

  private def completedRegistry(fixture: ClickHouseFixture, engine: ClickHouseEngine): Reservation = {
    import ClickHouseTransferRows.{given, *}
    val (r, retained) = TransferRun.reserve(fixture, engine)
    // The real reservation wrote the run binding and seal. Model completion here, not source retirement.
    engine.write { view =>
      view.put(verifiedRow(NativeHead(r.target, view.head, utf8(UUID.randomUUID().toString))))
    }.unsafeRunSync()
    engine.write { view =>
      view.put(ClickHouseTransferRows.state(r, serving = true))
      view.put(data(CompleteEvent, Archive, CompleteAt(UUID.randomUUID(), None)))
      view.put(SpaceRow.row(retained))
    }.unsafeRunSync()
    prepare(fixture, engine)
    engine.createTables(List(olderManifest)).unsafeRunSync()
    r
  }

  test("completed imported standing adds both named transfer tables; either one missing refuses") { ClickHouseFixture { fixture =>
    import ClickHouseTransferRows.*
    val engine = fixture.engine()
    val r = completedRegistry(fixture, engine)
    val read = inventory(fixture, engine, Placement.Store).read
    val before = head(fixture) -> control(fixture)
    val found = read.unsafeRunSync()
    assertEquals(found.target, r.target)
    assertEquals(found.imported, Some(r.id))
    assertEquals(found.staged.filter(t => t == AuthorityTable || t == FamilyTable), List(AuthorityTable, FamilyTable))
    fixture.db.command(s"DROP TABLE ${FamilyTable.name} SYNC")
    assertEquals(intercept[Refused](read.unsafeRunSync()).reason, Reason.Catalogue)
    assertEquals(head(fixture) -> control(fixture), before)
    engine.createTables(List(FamilyTable)).unsafeRunSync()
    // Append a corrupt retained-width fact without modifying the verifier's headers or completion evidence.
    engine.write { view =>
      val goodRun = view.get(State, RunKey).get
      view.put(goodRun.copy(columns = goodRun.columns.copy(a1 = goodRun.columns.a1 :+ "not-a-width")))
    }.unsafeRunSync()
    val corrupt = control(fixture)
    assertEquals(intercept[Refused](read.unsafeRunSync()).reason, Reason.TransferStanding)
    assertEquals(control(fixture), corrupt)
  }}

  test("an authority-only transfer with no retained widths still has both transfer tables") { ClickHouseFixture { fixture =>
    import ClickHouseTransferRows.{AuthorityTable, FamilyTable}
    val engine = fixture.engine()
    val r = TransferRun.completeAuthority(fixture, engine)
    prepare(fixture, engine)
    val before = head(fixture) -> control(fixture)
    val found = inventory(fixture, engine, Placement.Store).read.unsafeRunSync()
    assertEquals(found.target, r.target)
    assertEquals(found.imported, Some(r.id))
    assertEquals(found.staged.filter(t => t == AuthorityTable || t == FamilyTable), List(AuthorityTable, FamilyTable))
    assertEquals(head(fixture) -> control(fixture), before)
  }}

  test("a completed registry transfer with no retained widths still requires its width binding") { ClickHouseFixture { fixture =>
    import ClickHouseTransferRows.{RunKey, State}
    val engine = fixture.engine()
    val r = TransferRun.completeRegistry(fixture, engine, Vector.empty)
    prepare(fixture, engine)
    val read = inventory(fixture, engine, Placement.Store).read
    assertEquals(read.unsafeRunSync().imported, Some(r.id))
    def runRow = engine.read(_.get(State, RunKey).get).unsafeRunSync()
    val original = runRow
    assert(original.columns.a1.isEmpty && original.columns.s1.nonEmpty)
    fixture.db.command(s"ALTER TABLE control UPDATE s1 = '' WHERE kind = '$State' AND key = '$RunKey' SETTINGS mutations_sync = 2")
    assertEquals(runRow, original.copy(columns = original.columns.copy(s1 = "")))
    assertEquals(intercept[Refused](read.unsafeRunSync()).reason, Reason.TransferStanding)
  }}

  test("a completed registry transfer with an undecodable authority seal refuses inventory") { ClickHouseFixture { fixture =>
    import ClickHouseTransferRows.{SourceSeal, State}
    val engine = fixture.engine()
    val retained = alternate.space.copy(revision = "historical transfer width")
    val r = TransferRun.completeRegistry(fixture, engine, Vector(retained))
    prepare(fixture, engine)
    engine.createTables(List(olderManifest)).unsafeRunSync()
    val read = inventory(fixture, engine, Placement.Store).read
    val found = read.unsafeRunSync()
    assertEquals(found.imported, Some(r.id))
    assert(found.staged.contains(olderChronicle) && found.staged.contains(olderManifest))
    def sealRow = engine.read(_.get(State, SourceSeal).get).unsafeRunSync()
    val original = sealRow
    fixture.db.command(s"ALTER TABLE control UPDATE body = '' WHERE kind = '$State' AND key = '$SourceSeal' SETTINGS mutations_sync = 2")
    assertEquals(sealRow, original.copy(body = ""))
    assertEquals(intercept[Refused](read.unsafeRunSync()).reason, Reason.TransferStanding)
  }}

  test("the importer's run identity body is not an input of the completed archive inventory") { ClickHouseFixture { fixture =>
    import ClickHouseTransferRows.{RunKey, State}
    val engine = fixture.engine()
    completedRegistry(fixture, engine)
    val read = inventory(fixture, engine, Placement.Store).read
    def coverage(snapshot: ClickHouseCollectionInventory.Snapshot) =
      (snapshot.target, snapshot.head, snapshot.placement, snapshot.imported, snapshot.staged)
    val before = read.unsafeRunSync()
    assert(before.staged.contains(olderChronicle) && before.staged.contains(olderManifest))
    def runRow = engine.read(_.get(State, RunKey).get).unsafeRunSync()
    val original = runRow
    val different = Digest.hash(utf8(original.body)).hex
    assertNotEquals(different, original.body)
    // An empty string is the native representation of an absent body in this non-nullable column.
    Vector(different, "not-a-digest", "").foreach { body =>
      fixture.db.command(s"ALTER TABLE control UPDATE body = '$body' WHERE kind = '$State' AND key = '$RunKey' SETTINGS mutations_sync = 2")
      assertEquals(runRow, original.copy(body = body))
      assertEquals(coverage(read.unsafeRunSync()), coverage(before))
    }
  }}
}
