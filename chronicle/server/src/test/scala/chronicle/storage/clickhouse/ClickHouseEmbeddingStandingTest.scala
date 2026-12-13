package chronicle.storage.clickhouse

import chronicle.*
import chronicle.api.{IngestReceipt, JobState}
import java.lang.management.ManagementFactory
import java.util.UUID
import ponygirls.clickhouse.{Wire as NativeWire, WireAnswer, WireRequest}

final class ClickHouseEmbeddingStandingTest extends EmbeddingStandingContract(ClickHouseAdapter) {
  import ChronicleKinds.*
  import EmbeddingStanding.Archive

  private def load: Double = ManagementFactory.getOperatingSystemMXBean.getSystemLoadAverage

  override def beforeEach(context: BeforeEach): Unit = {
    super.beforeEach(context)
    println(f"standing case start (load $load%.2f): ${context.test.name}")
  }
  override def afterEach(context: AfterEach): Unit = {
    println(f"standing case end (load $load%.2f): ${context.test.name}")
    super.afterEach(context)
  }

  private def port(storage: ClickHouseStorage, config: Config): ClickHouseEmbeddingStanding =
    new ClickHouseEmbeddingStanding(storage, IndexProfileCatalog.current(config).preferred)
  private def port(storage: ClickHouseStorage, config: Config, replyBytes: Long): ClickHouseEmbeddingStanding =
    new ClickHouseEmbeddingStanding(storage, IndexProfileCatalog.current(config).preferred, replyBytes)

  /** What a reader is told of a session: the refusal's type and code, or the result. */
  private def answer(standing: EmbeddingStanding, reader: String, session: UUID): String =
    try s"answered/${standing.status(reader, session)}" catch {
      case refusal: StorageFailure => s"${refusal.failureClass}/${refusal.state}"
      case error: DomainError => error.code
    }

  protected def standing(store: ContractStore): EmbeddingStanding = port(store.archive.asInstanceOf[ClickHouseStorage], store.config)

  protected def unknownPublication(store: ContractStore, session: IngestReceipt, owner: String): Unit = {
    val storage = store.archive.asInstanceOf[ClickHouseStorage]
    val generation = storage.session(owner, session.sessionId).view.generationId.get
    storage.writing { view =>
      val old = GenRow.value(view.get(Gen.name, GenRow.key(session.sessionId, generation)).get)
      view.put(GenRow.row(old.copy(profile = unknownProfile)))
    }
  }

  protected def snapshotStore(run: SnapshotStore => Unit): Unit = ClickHouseAdapter.withStore(Fixtures.config()) { store =>
    val reader = store.storage
    val writer = store.another()
    val assembly = port(reader, store.config)
    run(new SnapshotStore {
      def archive: SessionArchive = reader
      def profile: String = store.config.profile
      def mutations: OwnerMutations = writer.mutations
      def standing: EmbeddingStanding = assembly
      def during[A](read: EmbeddingStanding => A)(change: => Unit): A = reader.reading { view =>
        val (_, committed) = UploadHooks.started("clickhouse-standing-group-change")(change)
        UploadHooks.outcome(committed)
        read(assembly.on(view))
      }
    })
  }

  test("status does not distinguish an absent head from a private head when sharing exceeds the read budget") { ClickHouseFixture { fixture =>
    import ArchiveStateFixtures.{question, revision, source}
    val config = Fixtures.config()
    val setup = fixture.storage(fixture.engine(), config)
    setup.start(ArchiveDeclaration.of(config, IndexProfileCatalog.current(config)), _ => ())
    val kept = setup.ingest("b", revision(source(), 0, question))
    (1 to 60).foreach(n => setup.mutations.mutate("a")(_.created(UUID.randomUUID(), s"Private group $n")))

    val (engine, limits) = fixture.configured(_.copy(maxAnswerBytes = 24 * 1024))
    val standing = port(fixture.storage(engine, config, limits), config)
    def answer(session: UUID): String = intercept[Throwable](standing.status("a", session)) match {
      case refusal: StorageFailure => s"${refusal.failureClass}/${refusal.state}"
      case error: DomainError => error.code
      case other => throw other
    }
    val absent = answer(UUID.randomUUID())
    assertEquals(answer(kept.sessionId), absent)
    // The budget must bite: with a normal one both are the plain not-found.
    assertNotEquals(absent, "not-found")
    val roomy = port(setup, config)
    assertEquals(intercept[DomainError](roomy.status("a", kept.sessionId)).code, "not-found")
  }}

  test("status tells a reader without access the same of an existing private head and of an unused id with an allowance below a source row") { ClickHouseFixture { fixture =>
    import ArchiveStateFixtures.{question, revision, source}
    val config = Fixtures.config()
    val setup = fixture.storage(fixture.engine(), config)
    setup.start(ArchiveDeclaration.of(config, IndexProfileCatalog.current(config)), _ => ())
    val kept = setup.ingest("b", revision(source(), 0, question))

    // The engine takes no answer bound below 4 096 bytes, so the allowance is the one that is set small.
    val standing = port(setup, config, 1024)
    val absent = answer(standing, "a", UUID.randomUUID())
    assertEquals(answer(standing, "a", kept.sessionId), absent)
    // The bound must bite: with a normal one both are the plain not-found.
    assertNotEquals(absent, "not-found")
    assertEquals(answer(port(setup, config), "a", kept.sessionId), "not-found")
  }}

  test("status tells a reader without access the same of an existing private head and of an unused id wherever the cumulative allowance ends") { ClickHouseFixture { fixture =>
    import ArchiveStateFixtures.{question, revision, source}
    val config = Fixtures.config()
    val setup = fixture.storage(fixture.engine(), config)
    setup.start(ArchiveDeclaration.of(config, IndexProfileCatalog.current(config)), _ => ())
    val kept = setup.ingest("b", revision(source(), 0, question))
    (1 to 3).foreach(n => setup.mutations.mutate("a")(_.created(UUID.randomUUID(), s"Private group $n")))
    val unused = UUID.randomUUID()

    // The least allowance at which the reader is told the plain not-found: the answer only grows with the allowance.
    def least(session: UUID): Long = {
      var (low, high) = (0L, 8L * 1024 * 1024)
      assertEquals(answer(port(setup, config, high), "a", session), "not-found")
      while (low < high) {
        val middle = (low + high) / 2
        if (answer(port(setup, config, middle), "a", session) == "not-found") high = middle else low = middle + 1
      }
      low
    }
    val edge = least(unused)
    assertEquals(least(kept.sessionId), edge)
    Seq(edge - 1, edge).foreach { allowance =>
      assertEquals(answer(port(setup, config, allowance), "a", kept.sessionId), answer(port(setup, config, allowance), "a", unused))
    }
  }}

  private case class Observation(rows: Long, bytes: Long, reply: Long)
  private final class Meter(inner: NativeWire) extends NativeWire {
    private var seen = Vector.empty[Observation]
    def send(request: WireRequest): WireAnswer = {
      val answer = inner.send(request)
      if (ClickHouseFixture.text(request).contains("FROM standing_rows")) {
        val summary = answer.summary.flatMap(io.circe.parser.parse(_).toOption).get.hcursor
        def count(name: String): Long = summary.get[String](name).toOption.get.toLong
        val sampled = Observation(count("read_rows"), count("read_bytes"), answer.body.length.toLong)
        synchronized { seen :+= sampled }
      }
      answer
    }

    def measure[A](phase: String)(read: => A): A = {
      synchronized { seen = Vector.empty }
      val start = System.nanoTime()
      val before = load
      try read finally {
        val used = synchronized { seen }
        val elapsed = (System.nanoTime() - start) / 1e9
        println(f"standing $phase: $elapsed%.3fs; load $before%.2f -> $load%.2f; ${used.size} statements; " +
          s"${used.map(_.rows).sum} physical rows, ${used.map(_.bytes).sum} read bytes, ${used.map(_.reply).sum} reply bytes; " +
          s"peak ${used.map(_.rows).maxOption.getOrElse(0L)} rows/${used.map(_.bytes).maxOption.getOrElse(0L)} bytes")
      }
    }
  }

  test("the admitted archive counts the complete head census and refuses the first extra head without a partial answer") { ClickHouseFixture { fixture =>
    val config = Fixtures.config()
    val declaration = IndexProfileCatalog.current(config)
    val earlier = IndexProfileCatalog.current(EmbeddingSpaceCases.space(config, "standing-measured-earlier-space")).preferred
    val setup = fixture.storage(fixture.engine(), config)
    setup.start(ArchiveDeclaration.of(config, declaration), _ => ())
    setup.registerProfiles(List(earlier))
    var meter = Option.empty[Meter]
    val reader = fixture.storage(fixture.over { inner => val wrapped = new Meter(inner); meter = Some(wrapped); wrapped }, config)
    val standing = port(reader, config)
    val limit = ClickHouseStandingRows.MaxHeads
    val owner = "a"
    val revision = 1
    val pieces = 3
    val zero = new UUID(0L, 0L)
    def plant(from: Int, until: Int): Unit = setup.writing { view =>
      (from until until).foreach { i =>
        val id = new UUID(0L, i.toLong)
        val generation = new UUID(1L, i.toLong)
        val jobId = new UUID(2L, i.toLong)
        val carriedProfile = if (i % 2 == 0) declaration.preferred.profile else earlier.profile
        val published = StoredGeneration(id, generation, revision, carriedProfile, GenerationRows.formats.head, generation,
          Some(0), zero, jobId, None, 1, pieces, None, retired = false, published = true)
        view.put(SrcRow.row(StoredSource(id, owner, Wire.hash(id.toString), revision, zero, Some(published.pointer), tombstone = false)))
        view.put(SrcByRow.row(HeadDescription(owner, id, revision, 1, None, "")))
        view.put(GenRow.row(published))
        if (carriedProfile == earlier.profile) JobRows.queued(view, StoredJob(jobId, id, owner, revision, declaration.preferred.profile,
          JobState.Queued, 0L, zero, 0, None, None, None, 0, None, 0L, 0L, Some(JobWait.fromMillis(view.stamp)), Some(true), 0,
          retryEpoch = if (i % 4 == 1) 0L else 1L))
      }
    }
    plant(0, limit)
    val expected = EmbeddingProgress(limit / 2L, limit / 4L, limit / 4L)
    val before = setup.reading(_.head)
    assertEquals(meter.get.measure("fit")(standing.archive), Archive(expected,
      EmbeddingProgress(expected.embedded * pieces, expected.pending * pieces, expected.waiting * pieces)))
    assertEquals(setup.reading(_.head), before)

    plant(limit, limit + 1)
    val after = setup.reading(_.head)
    val refused = meter.get.measure("one over")(intercept[StorageFailure](standing.archive))
    assertEquals((refused.failureClass, refused.state), (StorageFailureClass.UnitTooLarge, Some("standing-heads")))
    assertEquals(setup.reading(_.head), after)
  }}
}
