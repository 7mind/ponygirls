package chronicle.storage.mongodb

import cats.effect.{Clock, IO}
import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.api.*
import io.circe.Json
import java.lang.management.ManagementFactory
import java.util.{Locale, UUID}
import org.bson.BsonDocument
import ponygirls.auth.{IndexingChoice, IndexingService}
import ponygirls.mongodb.{Doc, MongoEndpoint, ServerSuite, Stored}
import ponygirls.retrieval.{RetrievalReads, StageToken}
import scala.collection.mutable.ArrayBuffer
import scala.util.Using

private[mongodb] object MongoHeldServingFixture extends munit.Assertions {
  import PiecesPreparationContract.{Owner, claim, request, rows}
  import HeldRestorePreparation.Outcome.Prepared
  import ManifestSearchAdapter.{clock, contractDeadline}

  val a: Config = MongoHeldFixture.config
  val b: Config = EmbeddingSpaceCases.space(a, "held-serving-B", a.embedding.dimensions)
  val direction = List(3d, 4d, 0d)
  val filter = SearchFilter(None, None, None, None, Nil)

  def timed[A](name: String)(work: => A): A = {
    val host = ManagementFactory.getOperatingSystemMXBean
    val load = host.getSystemLoadAverage
    val start = System.nanoTime()
    try work finally println(f"MongoDB restored serving $name: ${(System.nanoTime() - start) / 1e9}%.3f s; load $load%.2f -> ${host.getSystemLoadAverage}%.2f (1 min)")
  }

  final class Deployment(val storage: MongoStorage, val config: Config, val catalog: IndexProfileCatalog,
      val resolved: MongoSearchStartup.Resolved) {
    val lane = new MongoHeldRestoreSwitch(storage, catalog, resolved)
    val bodies = ArrayBuffer.empty[UUID]
    val fetches = ArrayBuffer.empty[String]
    val search: SearchIndex = storage.manifestSearch(contractDeadline, clock, fetches += _)
    val joined = new ManifestArchiveMongoJoined(storage, config, catalog.preferred, ManifestArchiveMongoFixture.options, clock,
      observer = new ManifestArchiveMongoJoined.Observer {
        override def fetched(id: UUID): Unit = { bodies += id; () }
      })
    val archive = new ManifestArchiveDoor(joined, new ManifestArchiveMongoProducerLookup(storage).read)
    def index[A](read: RetrievalReads => A): A = storage.searchUnits.get.readForFill((_, _, pieces, _) => read(pieces))
    def auth: Auth = Auth.over(storage.accounts, storage.mutations, config, new JobBudget(JobLimits.production, storage.accountClock), storage.accountClock)

    def mcp: Mcp = {
      val embedder = new Embedder {
        def query(owner: String, text: String): IO[List[Double]] = IO.pure(direction)
        def documents(owner: String, text: List[String]): IO[List[List[Double]]] = IO.raiseError(new AssertionError("search embedded a document"))
      }
      val order = ActivityClaimOrderView.of(config)
      val app = TestApplication(storage, storage.raws(4096), search, embedder, auth, storage,
        TestCollectorProgress(storage.collectors, clock), archive, storage.activity(order, clock), storage.hints(order, clock), ModelFixtures.usage(config))
      new Mcp(app, new OperationRecord(logstage.IzLogger(), Clock[IO]), SearchDoor.SharedIndex(contractDeadline, SearchDoor.Scan.Exact))
    }

    def indexing(on: Boolean): Unit = storage.accounts.write { unit =>
      val _ = unit.accounts.indexing(IndexingService.Chronicle, config.indexingPolicy)
        .setChoice(Owner, if (on) IndexingChoice.Enable else IndexingChoice.Disable)
    }
  }

  final class Fixture private[MongoHeldServingFixture] (val earlier: MongoPiecesFixture.Case, endpoint: MongoEndpoint, manager: Using.Manager) {
    /** Resolve once to start and keep a new resolution from the resulting occurrence for its proof/lane. */
    def start(config: Config): Deployment = {
      val startup = manager(MongoSearchStartup.open(endpoint, config, ServerSuite.Limits))
      def resolve() = { val saved = startup.saved(); saved.resolve(EmbeddingResolution.declared(config, saved.adoption)) }
      val _ = startup.start(resolve(), _ => ())
      startup.storage.direct { direct =>
        Vector(MongoPiecesJournalDocs.collection, MongoHeldPiecesJournal.collection, MongoHeldRestoreJournal.collection)
          .foreach(c => direct.ensure(c.name, c.indexes))
      }
      val kept = resolve()
      val _ = startup.reopen(kept)
      new Deployment(startup.storage, config, startup.catalog, kept)
    }
  }

  def use[A](work: Fixture => A): A = use(a)(work)
  def use[A](settings: Config)(work: Fixture => A): A = MongoFixture { db =>
    Using.Manager { manager =>
      val earlier = new MongoPiecesFixture.Case(db, settings, IndexProfileCatalog.current(settings))
      val f = new Fixture(earlier, db.db.endpoint, manager)
      val _ = f.start(settings)
      work(f)
    }.get
  }

  final case class Plant(fixture: Fixture, active: Deployment, original: Claim, view: ContentView, prepared: Prepared,
      receipt: HeldRestoreJournal.Receipt) {
    def id: UUID = original.sessionId
  }

  def restored[A](advance: Boolean = false, size: Int = 1, ties: Boolean = false, endedOrdinary: Boolean = false, flat: Boolean = false, consentAtInstall: Boolean = true)(work: Plant => A): A = use { f =>
    val old = f.earlier.archive
    val id = old.ingest(Owner, request(size, None, 0)).sessionId
    val first = claim(f.earlier, a)
    assertEquals(first.sessionId, id)
    if (endedOrdinary) {
      assert(old.publishProblems(first, rows(first, 2, direction)))
      // End only the ordinary index life; leave the legacy publication and its journal untouched.
      f.earlier.heldIndex { i =>
        val life = i.incarnation(id.toString)
        assert(i.manifestHead(id.toString).nonEmpty)
        i.purgeManifest(id.toString, life)
      }
    } else assert(f.earlier.withoutPreparation(old.publishProblems(first, rows(first, 2, direction))))
    val view = old.session(Owner, id).view
    if (ties) seedTies(old, view.generationId.get)
    if (flat) {
      val g = view.generationId.get
      old.writing { unit =>
        val generation = GenerationDocs.get(unit, g, None).get
        val source = Sources.get(unit, id).get
        GenerationDocs.collection.in(unit).put(GenerationDocs.document(generation.copy(lineageId = None, version = None), None))
        Sources.collection.in(unit).put(Sources.document(source.copy(published = Some(PublishedGeneration.Flat(g, view.revision)))))
      }
      assert(old.reading(GenerationDocs.get(_, g, None)).exists(_.flat))
      assertEquals(old.reading(Sources.get(_, id)).flatMap(_.published), Some(PublishedGeneration.Flat(g, view.revision)))
    }
    if (advance) {
      val changed = PublicationFixtures.request(List(PublicationFixtures.message("later", 0, "aheadonly")), Some(first.snapshot.source), 1)
      assertEquals(old.ingest(Owner, changed).sessionId, id)
    }
    val active = f.start(b)
    if (!consentAtInstall) active.indexing(false)
    val prepared = MongoHeldSwitchFixture.prepared(active.lane, id)
    val receipt = new HeldRestoreSwitch(active.lane).install(prepared)
    work(Plant(f, active, first, view, prepared, receipt))
  }

  def wire(mcp: Mcp, reader: String, query: String, mode: SearchMode): Either[String, SearchResult] = {
    def text(s: String) = Json.fromString(s)
    val arguments = Json.obj("query" -> text(query), "mode" -> text(mode.toString.toLowerCase(Locale.ROOT)))
    val call = Json.obj("jsonrpc" -> text("2.0"), "id" -> Json.fromInt(1), "method" -> text("tools/call"),
      "params" -> Json.obj("name" -> text("search_sessions"), "arguments" -> arguments))
    val result = mcp.handle(Identity(UserInfo(reader, reader, List(Scope.Read)), false, "synthetic"), call)
      .unsafeRunSync().get.hcursor.downField("result")
    val blocks = result.get[Vector[Json]]("content").toTry.get
    assertEquals(blocks.size, 1)
    val payload = Wire.parse(blocks.head.hcursor.get[String]("text").toTry.get)
    if (result.get[Boolean]("isError").toTry.get) Left(Wire.decode(Failure.codecJson, payload).code)
    else Wire.decode(Result.codecJson, payload) match {
      case Result.Search(found) => Right(found)
      case other => fail(s"expected MCP search data, got $other")
    }
  }

  final class Share(storage: MongoStorage, owner: String, reader: String) {
    private val group = UUID.randomUUID()
    def add(): Unit = {
      val invite = UUID.randomUUID()
      storage.mutations.mutate(owner) { u => if (!u.owns(group)) u.created(group, "held serving"); u.invited(invite, group, reader) }
      storage.mutations.mutate(reader)(_.accepted(invite, group))
    }
    def remove(): Unit = storage.mutations.mutate(owner)(_.removed(group, reader))
  }

  // Faults use the native terminal document, not the monotone product journal's writer.
  def row(s: MongoStorage, id: UUID): HeldRestoreJournal.Row = s.reading(MongoHeldRestoreJournal.read(_, id).current.get)
  def terminal(s: MongoStorage, r: HeldRestoreJournal.Row): Unit = {
    val id = r.cursor.session
    val key = Keys.of(Keys.id(id), Keys.text("current"))
    s.writing(unit => MongoHeldRestoreJournal.collection.in(unit).put(MongoHeldRestoreRows.document(key, r)))
    assertEquals(row(s, id), r)
  }

  def update(s: MongoStorage, c: Collection, key: String)(change: BsonDocument => Unit): BsonDocument = {
    val (old, next) = s.writing { unit =>
      val rows = c.in(unit)
      val old = rows.get(key).get
      val copy = old.clone()
      change(copy)
      rows.put(copy)
      old -> copy
    }
    assertEquals(s.reading(c.in(_).get(key)), Some(next))
    old
  }
  def put(s: MongoStorage, c: Collection, value: BsonDocument): Unit = {
    s.writing(unit => c.in(unit).put(value))
    assertEquals(s.reading(c.in(_).get(Stored(c.name, value).id)), Some(value))
  }
  private def anchorKey(token: StageToken): String = Keys.of(Keys.id(UUID.fromString(token.source)), Keys.text("anchor"),
    Keys.text(s"${token.incarnation.epoch}:${token.incarnation.live}:${Wire.hash(token.version)}"))
  private def anchor(s: MongoStorage, token: StageToken): Option[StageToken] =
    s.reading(MongoHeldRestoreJournal.read(_, UUID.fromString(token.source)).anchor(token.incarnation, token.version))
  def replaceAnchor(s: MongoStorage, token: StageToken, replacement: String): BsonDocument = {
    val old = update(s, MongoHeldRestoreJournal.collection, anchorKey(token))(_.put("token", Doc.text(replacement)))
    assertEquals(anchor(s, token), Some(token.copy(id = replacement)))
    old
  }
  def removeAnchor(s: MongoStorage, token: StageToken): Unit = {
    assert(s.writing(unit => MongoHeldRestoreJournal.collection.in(unit).delete(anchorKey(token))))
    assertEquals(anchor(s, token), None)
  }
  def seedTies(s: MongoStorage, generation: UUID): Unit = {
    for ((slot, tie) <- List(0 -> None, 1 -> Some(37))) {
      val key = PieceDocs.key(generation, slot)
      val words = update(s, SearchDocs.words, key)(row => {
        row.put(SearchDocs.Rank, Doc.optional(tie)(Doc.int)); row.put(SearchDocs.HasVector, Doc.flag(true)); ()
      })
      val id = Stored(SearchDocs.words.name, words).text(SearchEntry.Id)
      val _ = update(s, SearchDocs.vectors, key)(row => {
        row.put(SearchDocs.Rank, Doc.optional(tie)(Doc.int)); row.put(SearchEntry.Id, Doc.text(id)); ()
      })
    }
  }
  def removePosting(s: MongoStorage, key: String): BsonDocument = {
    val saved = s.writing { unit =>
      val rows = SearchDocs.words.in(unit)
      val before = rows.get(key).get
      assert(rows.delete(key))
      before
    }
    assertEquals(s.reading(SearchDocs.words.in(_).get(key)), None)
    saved
  }
  def misattribute(s: MongoStorage, key: String, to: UUID): BsonDocument =
    update(s, SearchDocs.words, key)(_.put(SearchEntry.Generation, Doc.text(to.toString)))
}
