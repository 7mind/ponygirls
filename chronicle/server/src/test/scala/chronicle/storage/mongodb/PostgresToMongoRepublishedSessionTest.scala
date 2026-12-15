package chronicle.storage.mongodb

import cats.effect.{IO, Resource}
import cats.effect.unsafe.implicits.global
import chronicle.{Fixtures as Product, *}
import chronicle.TransferCommandBindings.{Native, NativeRequest, Opener, Release}
import chronicle.api.{ArchiveQuery, ArchiveSort, ContentView, IngestReceipt, Message, SearchFilter, SearchMode, SearchQuery, SearchResult, SessionInfo, SortDirection,
  SourceIdentity}
import chronicle.plugins.StoreLaunch
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Admission
import chronicle.storage.transfer.Manifest.*
import chronicle.storage.transfer.TransferPairSupport
import io.circe.Json
import java.nio.file.{Files, Path}
import java.nio.file.attribute.PosixFilePermissions
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import org.bson.{BsonDocument, BsonString, BsonValue}
import ponygirls.mongodb.{Doc, ServerSuite, Stored, TestDatabase}
import ponygirls.retrieval.{ManifestRecord, ProjectionAttribute}
import ponygirls.retrieval.mongodb.MongoRetrieval
import scala.collection.mutable
import scala.collection.mutable.ListBuffer
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*
import scala.util.Using

/** What the three classes of this file share: sessions that the PostgreSQL product published TWICE (a second published revision over
  * an installed first one), written through its own doors and in-process workers (`Worker.once`, a scripted annotator and a keyword
  * embedder), moved by the real, unsliced `migrate-store` command to an owned MongoDB, and served by the dark selected launcher
  * (`MongoSelectedFixture.serve`, never its `prepare`). Whatever a history left in PostgreSQL is asked of PostgreSQL's own doors BEFORE
  * the freeze and of the served MongoDB afterwards through the same function; a difference is a finding. No secret is printed. */
private[mongodb] object Republished extends munit.Assertions {
  import Rehearsed.{Answer, Doors, Obs, Sections, Shapes}

  def run[A](io: IO[A]): A = io.unsafeRunSync()
  def loadavg: String = Files.readString(Path.of("/proc/loadavg")).takeWhile(_ != ' ')
  def timed[A](name: String)(body: => A): A = {
    val before = loadavg; val started = System.nanoTime()
    try body finally println(f"republished session PostgreSQL+MongoDB case '$name' completed in ${(System.nanoTime() - started) / 1e9}%.1f s, load $before -> $loadavg")
  }
  private val private0700 = PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------"))
  val owner = "a"
  val stranger = "b"

  // ---- the histories ---------------------------------------------------------------------------------------------------------

  private def msg(id: String, position: Int, text: String): Message = PublicationFixtures.message(id, position, text)
  private val opening = List(msg("n0-alpha", 0, "harbor alpha finding"), msg("n1-beta", 1, "meadow beta finding"))
  private val appended = opening :+ msg("n2-delta", 2, "lantern delta finding")
  private val appendedAgain = appended :+ msg("n3-sigma", 3, "quartz sigma finding")
  private val replacement = List(msg("n0-gamma", 0, "quartz gamma replacement"))
  private val replacementAgain = replacement :+ msg("n1-omega", 1, "cobalt omega finding")
  /** `PublicationFixtures.steady` (one passage whose metadata never changes, among Context: the history of the product's own incremental
    * switch case) with a word of its own in a message of each revision: position 8 in the first window, 320 and 376 in the appended ones. */
  private def padded(count: Int): List[Message] = PublicationFixtures.steady(count).map { m =>
    m.recordIndex match {
      case 8 => m.copy(text = "harbor alpha finding")
      case 320 => m.copy(text = "lantern delta finding")
      case 376 => m.copy(text = "quartz sigma finding")
      case _ => m
    }
  }

  /** A history of one session: the content and the tags of its three revisions (the third is written on the served MongoDB, never on
    * PostgreSQL), whether an owner's rebuild republishes it after its second revision, and the words that tell what each store serves:
    * `kept` those of the first revision that the second still holds, `onlySecond` those that only the second holds, `gone` those that only
    * the replaced content held, `onlyThird` those that only the third holds. */
  final case class Spec(label: String, first: List[Message], second: List[Message], third: List[Message], firstTags: List[String], secondTags: List[String],
      rebuild: Boolean, horizon: Option[Int], piece: Boolean, kept: List[String], onlySecond: List[String], gone: List[String], onlyThird: List[String]) {
    def words: List[String] = kept ++ onlySecond ++ gone ++ onlyThird
    def tagWord: String = (kept ++ onlySecond).head
    def foundAtTwo: List[String] = kept ++ onlySecond
    def missingAtTwo: List[String] = gone ++ onlyThird
    def foundAtThree: List[String] = kept ++ onlySecond ++ onlyThird
    def missingAtThree: List[String] = gone
    /** The owner has chosen indexing on, and a history that carries has a metadata horizon (the same for the source and the served store). */
    def configured(base: Config): Config = {
      val on = base.copy(indexingPolicy = base.indexingPolicy.copy(defaultEnabled = true))
      horizon.fold(on)(h => on.copy(indexing = on.indexing.copy(incrementalPublication = true, metadataHorizonWindows = h)))
    }
  }
  val append: Spec = Spec("a. an append published after the first", opening, appended, appendedAgain, List("red"), List("red"), false, None, false,
    List("alpha", "meadow"), List("delta"), Nil, List("sigma"))
  val retagged: Spec = append.copy(label = "b. the same with changed tags", secondTags = List("blue"))
  val root: Spec = Spec("c. a root over root replacement", opening, replacement, replacementAgain, List("red"), List("red"), false, None, false,
    Nil, List("gamma", "replacement"), List("alpha", "meadow", "harbor", "beta"), List("omega"))
  val carried: Spec = Spec("d. an append over a full first window (the child carries)", padded(257), padded(321), padded(385), List("red"), List("red"), false, Some(2), false,
    List("alpha"), List("delta"), Nil, List("sigma"))
  /** The same in an embedding space of the form `piece` (Float32 pieces, as MongoDB's own publication writes them): the imported head can be carried from. */
  val carriedPiece: Spec = carried.copy(label = "d2. the same in an embedding space of the form piece", piece = true)
  val reindexed: Spec = append.copy(label = "e. a reindex republication with a retired predecessor", rebuild = true)
  /** The replacement with changed tags: nothing of the first revision's pieces, description or tags is the second's. */
  val replaced: Spec = root.copy(label = "proof: a replacement with changed tags", secondTags = List("blue"))

  // ---- writing a history through a store's own doors ---------------------------------------------------------------------------

  def ingest(archive: SessionArchive, messages: List[Message], tags: List[String], source: Option[SourceIdentity], expected: Int): (IngestReceipt, SourceIdentity) = {
    val base = PublicationFixtures.request(messages, source, expected)
    val sent = base.copy(metadata = base.metadata.copy(tags = tags))
    (archive.ingest(owner, sent), sent.source)
  }
  def worker(archive: SessionArchive, config: Config, embedder: Embedder): Worker =
    ModelFixtures.worker(archive, new PublicationFixtures.Scripted, embedder, config, logstage.IzLogger())
  def publishOne(w: Worker): Unit = assert(run(w.once), "the worker took no job")
  def keywords: Embedder = new PublicationFixtures.Vectors
  private def chunksOf(archive: SessionReads, id: UUID, view: ContentView): Set[UUID] = archive.pageChunks(owner, id, 0, 100, Some(view)).chunks.map(_.id).toSet

  /** What a history left: the session, its source, the view of each published revision in order and the pieces each of them holds. */
  final case class Written(id: UUID, source: SourceIdentity, views: Vector[ContentView], chunks: Vector[Set[UUID]]) {
    def generations: Vector[UUID] = views.flatMap(_.generationId)
  }
  /** The first two revisions, each published by one run of the worker; an owner's rebuild, where the history has one, then republishes the
    * head as a root and retires what it replaced. */
  def write(archive: SessionArchive & SessionReads, config: Config, spec: Spec, reindex: Option[OwnerReindex]): Written = {
    val w = worker(archive, config, keywords)
    val views = ListBuffer.empty[ContentView]
    val chunks = ListBuffer.empty[Set[UUID]]
    def published(id: UUID): Unit = {
      val view = archive.session(owner, id).view
      views += view; chunks += chunksOf(archive, id, view)
    }
    val (first, source) = ingest(archive, spec.first, spec.firstTags, None, 0)
    publishOne(w); published(first.sessionId)
    ingest(archive, spec.second, spec.secondTags, Some(source), 1)
    publishOne(w); published(first.sessionId)
    reindex.filter(_ => spec.rebuild).foreach { service =>
      val plan = service.preview(owner)
      service(owner, UUID.randomUUID(), plan.targetProfile, plan.selectionHash, true)
      publishOne(w); published(first.sessionId)
    }
    Written(first.sessionId, source, views.toVector, chunks.toVector)
  }

  // ---- what a search door and the detail answer ----------------------------------------------------------------------------------

  private val east = List(1.0, 0.0, 0.0)
  private val unfiltered = SearchFilter(None, None, None, None, Nil)
  def lexical(word: String): SearchQuery = SearchQuery(word, SearchMode.Lexical, unfiltered, 10, 0)
  private def tagged(word: String, tag: String): SearchQuery = SearchQuery(word, SearchMode.Lexical, unfiltered.copy(tags = List(tag)), 10, 0)
  private val semantic: SearchQuery = SearchQuery("", SearchMode.Semantic, unfiltered, 10, 0)
  final case class Found(session: UUID, pieces: List[UUID])
  private def foundIn(result: SearchResult): List[Found] = result.hits.map(h => Found(h.session.id, h.chunks.map(_.id)))
  def coded[A](read: => A): Either[String, A] = try Right(read) catch { case e: DomainError => Left(e.code) }

  /** Every observation of a search door and of the detail of the session: each word by the owner, each tag filter, the semantic query, the
    * stranger's refusals, the session's detail (its current generation) and its messages of the current revision. */
  def observe(search: SearchIndex, reads: SessionArchive & SessionReads, id: UUID, spec: Spec): Obs = {
    val out = Vector.newBuilder[(String, Answer)]
    def put(label: String)(work: => Any): Unit = out += label -> Rehearsed.ans(work)
    spec.words.foreach(w => put(s"search '$w'")(foundIn(search.search(owner, lexical(w), None))))
    (spec.firstTags ++ spec.secondTags).distinct.foreach(t => put(s"tag '$t'")(foundIn(search.search(owner, tagged(spec.tagWord, t), None))))
    put("semantic")(foundIn(search.search(owner, semantic, Some(east))).map(_.session))
    put("denied")(spec.words.map(w => foundIn(search.search(stranger, lexical(w), None))))
    put("session")(reads.session(owner, id))
    put("denied session")(reads.session(stranger, id))
    put("messages")(reads.messages(owner, id, 0, 1000, Some(reads.session(owner, id).view)))
    out.result()
  }
  private def sessions(obs: Obs, label: String, what: String): List[UUID] = Rehearsed.get(obs, label) match {
    case Right(found: List[?]) => found.collect { case f: Found => f.session }
    case other => fail(s"$what: [$label] is not a list of hits: $other")
  }
  /** The observation says what the history says: the words found, the words not found, the tag filters of the current tags found and the
    * others not, the semantic query finds the session and the stranger finds nothing. */
  def expect(obs: Obs, spec: Spec, id: UUID, found: List[String], missing: List[String], tags: List[String], what: String): Unit = {
    found.foreach(w => assertEquals(sessions(obs, s"search '$w'", what), List(id), s"$what: '$w' is found"))
    missing.foreach(w => assertEquals(sessions(obs, s"search '$w'", what), List.empty[UUID], s"$what: '$w' is not found"))
    (spec.firstTags ++ spec.secondTags).distinct.foreach(t =>
      assertEquals(sessions(obs, s"tag '$t'", what), if (tags.contains(t)) List(id) else List.empty[UUID], s"$what: the tag filter '$t'"))
    assertEquals(Rehearsed.get(obs, "semantic"), Right(List(id)): Answer, s"$what: the semantic query")
    Rehearsed.get(obs, "denied") match {
      case Right(lists: List[?]) => assert(lists.forall(_ == List.empty[Found]), s"$what: the denied reader finds $lists")
      case other => fail(s"$what: the denied reader's answer is $other")
    }
    assertEquals(Rehearsed.get(obs, "denied session"), Left("not-found"): Answer, s"$what: the denied reader's detail")
  }

  private type Row = (UUID, Int, Option[Int], Option[ContentView], Option[ContentView])
  private def archived(door: ArchiveIndex, reader: String, word: String): Either[String, List[Row]] = coded {
    val q = ArchiveQuery(s"mode:lexical $word", ArchiveSort.LastTimestamp, SortDirection.Desc, None, ArchiveSearchPolicy.maximumPageSize, true)
    door.browse(reader, q, ArchiveExpression.parse(q.expression), Nil).rows.map(r => (r.head.id, r.head.revision, r.head.indexedRevision, r.publishedView, r.matchedView))
  }
  /** The Archive's table: a row of the session by a word it holds, with its current revision, its published view and the view that matched;
    * none by a word it does not hold; the denied reader none. */
  def checkArchive(door: ArchiveIndex, info: SessionInfo, found: List[String], missing: List[String]): Unit = {
    val row: Row = (info.id, info.revision, info.indexedRevision, Some(info.view), Some(info.view))
    found.foreach(w => assertEquals(archived(door, owner, w), Right(List(row)): Either[String, List[Row]], s"the Archive's table by '$w'"))
    missing.foreach(w => assertEquals(archived(door, owner, w), Right(List.empty[Row]): Either[String, List[Row]], s"the Archive's table by '$w'"))
    found.foreach(w => assertEquals(archived(door, stranger, w), Right(List.empty[Row]): Either[String, List[Row]], s"the Archive's table by '$w' for the denied reader"))
  }

  // ---- what the stores hold --------------------------------------------------------------------------------------------------

  def field(d: BsonDocument, name: String): Option[BsonValue] = Option(d.get(name)).filterNot(_.isNull)
  def generations(mongo: TestDatabase): Map[UUID, BsonDocument] =
    mongo.rows(GenerationDocs.collection.name).map(d => UUID.fromString(d.getString("_id").getValue) -> d).toMap
  def attemptsOf(mongo: TestDatabase, session: UUID): Vector[PiecesPreparationJournal.Attempt] =
    mongo.rows(MongoPiecesJournalDocs.collection.name).map(MongoPiecesJournalDocs.attempt).filter(_.key.session == session).sortBy(_.number)
  /** The latest attempt of a generation, as the store's journal holds it. */
  def attemptOf(mongo: TestDatabase, session: UUID, generation: UUID): PiecesPreparationJournal.Attempt =
    attemptsOf(mongo, session).filter(_.key.candidate == generation).lastOption.getOrElse(fail(s"the journal holds no attempt of generation $generation"))
  private type Lineage = (Boolean, Option[UUID], Option[Int])
  def storedLineage(d: BsonDocument): Lineage = (field(d, "retired").exists(_.asBoolean.getValue), field(d, "lineage").map(v => UUID.fromString(v.asString.getValue)),
    field(d, "version").map(_.asNumber.intValue))
  def sourceLineages(w: Run, id: UUID): Map[UUID, Lineage] = w.db.transaction { c =>
    Sql.rows(c, "SELECT id,retired,lineage,lineage_version FROM ch_generations WHERE session_id=?", id) { r =>
      r.getObject(1, classOf[UUID]) -> ((r.getBoolean(2), Option(r.getObject(3, classOf[UUID])), Option(r.getObject(4)).map(_ => r.getInt(4))): Lineage)
    }.toMap
  }
  def names(d: BsonDocument): String = d.keySet.asScala.toList.sorted.map(k => if (d.get(k).isNull) s"$k=null" else k).mkString(",")

  private val uuidText = "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}".r
  /** A text with its identifiers numbered by their first appearance in it and its digests told by their kind. */
  def roles(text: String): String = {
    val seen = mutable.LinkedHashMap.empty[String, String]
    uuidText.replaceAllIn(text, m => seen.getOrElseUpdate(m.matched, s"<id${seen.size + 1}>")).replaceAll("[0-9a-f]{40,}", "<hex>")
  }

  // ---- the command, the worlds and the dark launcher ----------------------------------------------------------------------------

  final class Observed {
    @volatile var manifest: Option[SealedManifest] = None
    /** Run when the import stands at Ready, before the readback, with the very importer that holds the reservation. */
    @volatile var atReady: StoreImport => Unit = _ => ()
    /** For each unit of the import: its kind, elapsed milliseconds, server statements, documents, index entries and BSON bytes. */
    val units = ListBuffer.empty[(String, Double, Long, Long, Long, Long)]
  }
  private final class Tap(base: StoreImport, observed: Observed, mongo: TestDatabase) extends StoreImport {
    private def statements: Long = Vector("find", "aggregate", "getMore", "insert", "update", "delete", "findAndModify").map(mongo.ran).sum
    private def measured(kind: String)(work: IO[JournalEntry]): IO[JournalEntry] = for {
      before <- IO.blocking(statements)
      start <- IO.monotonic
      entry <- work
      end <- IO.monotonic
      after <- IO.blocking(statements)
      _ <- IO(entry.evidence match {
        case CommitEvidence.Mongo(_, cost) => observed.units.synchronized { observed.units += ((kind, (end - start).toNanos / 1e6, after - before, cost.documents, cost.indexEntries, cost.bsonBytes)); () }
        case _ => ()
      })
    } yield entry
    def standing(freeze: Option[FreezeId]): IO[TargetStanding] = base.standing(freeze)
    def preflight(reservation: Reservation, manifest: SealedManifest, source: ExportView): IO[Admission] =
      IO(observed.manifest = Some(manifest)) *> base.preflight(reservation, manifest, source)
    def reserve(admission: Admission): IO[TargetStanding] = base.reserve(admission)
    def journal(reservation: Reservation): IO[Progress] = base.journal(reservation)
    def committed(reservation: Reservation, sequence: Sequence): IO[Option[JournalEntry]] = base.committed(reservation, sequence)
    def commit(unit: ImportUnit): IO[JournalEntry] = measured("commit")(base.commit(unit))
    def fill(reservation: Reservation, progress: Progress, bounds: Bounds): IO[JournalEntry] =
      measured("fill")(base.fill(reservation, progress, bounds)).flatTap(entry => IO.blocking(if (entry.next.phase == Phase.Ready) observed.atReady(base)))
    def disable(cancelling: Cancelling): IO[Disabled] = base.disable(cancelling)
    def negativeDecision(id: FreezeId): IO[Option[NegativeDecision]] = base.negativeDecision(id)
    def verifyAt(reservation: Reservation, witness: ReadbackWitness): IO[Verified] = base.verifyAt(reservation, witness)
    def complete(verified: Verified, retirement: Retirement, root: Option[RootHandoff]): IO[Complete] = base.complete(verified, retirement, root)
    def exporting[A](bounds: Bounds)(work: ExportView => IO[A]): IO[A] = base.exporting(bounds)(work)
  }

  final case class Ran(code: Int, out: List[String], err: List[String]) {
    def text: String = (out ++ err).mkString("\n")
    private def refusedLine: List[String] = err.find(_.contains(" refused code=")).toList.flatMap(_.split(" ").toList)
    private def token(name: String): Option[String] = refusedLine.find(_.startsWith(name + "=")).map(_.drop(name.length + 1))
    def refusal: Option[String] = token("code")
    def kind: Option[String] = token("kind")
    def phase: Option[String] = token("phase")
  }
  private val Steps = List("Inspect", "Freeze", "Seal", "Preflight", "Reserve", "Copy", "Link", "Fill", "Readback", "Verify", "Retire", "Complete")
  private def phasesOf(ran: Ran): List[String] = ran.err.flatMap(_.split(" phase=").lift(1)).map(_.takeWhile(_ != '(')).foldRight(List.empty[String]) {
    (phase, rest) => if (rest.headOption.contains(phase)) rest else phase :: rest
  }

  /** A PostgreSQL archive and the real command that moves it to `mongo`. */
  final class Run(val mongo: TestDatabase, val config: Config, val db: Database, val dir: Path) {
    val scratch: Path = Files.createDirectory(dir.resolve("transfer"), private0700)
    val archive: UUID = Republished.run(new PostgresTransferFence(db, TransferPairSupport.inputs(config, db).binding).standing) match {
      case SourceStanding.Active(a) => a
      case other => throw new AssertionError(s"the fresh archive is not Active: $other")
    }
    val id: FreezeId = FreezeId(UUID.randomUUID())
    val stop = new AtomicBoolean(false)
    val observed = new Observed

    def json: Json = TransferCommandTestInputs.put(TransferCommandTestInputs.settings(config, archive, scratch), "mongodb",
      Json.obj("url" -> Json.fromString(mongo.endpoint.uri), "database" -> Json.fromString(mongo.endpoint.database)))
    private def spec(mode: String): TransferCommandConfig.Spec =
      TransferCommandConfig.parse(TransferCommandConfig.arguments(TransferCommandTestInputs.invocation("config.json", mode, id)), json)
    val authority: TransferCommandBindings.Authority = Republished.run(TransferCommandBindings.source(spec("run")).use(s => IO.pure(s.authority)))
    private val checkScratch: Path => Path = {
      val production = try { TransferCommandBindings.checkedScratch(scratch); true } catch { case TransferCommandConfig.Invalid(_) => false }
      if (production) TransferCommandBindings.checkedScratch else (p: Path) => TransferCommandBindings.checkedScratchWithin(dir, p)
    }
    /** The real command with only MongoDB's opener registered, as the shipped entrance stays closed. */
    private val release: Release = Release(Some(new Opener {
      def open(target: TransferCommandConfig.Target, request: NativeRequest): Resource[IO, Native] =
        MongoCommandEndpoint.opener.open(target, request).map(native => new Native(native.observed, new Tap(native.importer, observed, mongo)))
    }), None)

    def invoke(mode: String): Ran = {
      val path = dir.resolve("config.json")
      Files.writeString(path, json.noSpaces)
      val out, err = ListBuffer.empty[String]
      val started = System.nanoTime()
      val code = Republished.run(TransferCommand.execute(TransferCommandTestInputs.invocation(path.toString, mode, id), release, IO(stop.get()),
        line => IO { out.synchronized { out += line }; () }, line => IO { err.synchronized { err += line }; () }, checkScratch))
      println(f"  command '$mode' exit ${code.code} in ${(System.nanoTime() - started) / 1e9}%.1f s (load $loadavg)")
      Ran(code.code, out.toList, err.toList)
    }
    private def fresh[A](read: PostgresTransferFence => IO[A]): A =
      Using.resource(new Database(config, IndexProfileCatalog.current(config)))(d => Republished.run(read(new PostgresTransferFence(d, authority.bindings))))
    def sourceNow(): SourceStanding = fresh(_.standing)
    def request(frozen: Option[Frozen]): NativeRequest = new NativeRequest(authority, archive, id, frozen, Bounds.Production)
    def targetNow(frozen: Option[Frozen]): TransferCommandBindings.ObservedTarget =
      Republished.run(MongoCommandEndpoint.inspect(mongo.endpoint, 3.seconds, request(frozen)).use(IO.pure))
    /** A freshly opened importer of the target, as the command opens it, for the reads a case makes of it. */
    def native[A](frozen: Option[Frozen])(use: StoreImport => IO[A]): A =
      Republished.run(MongoCommandEndpoint.open(mongo.endpoint, 3.seconds, request(frozen)).use(n => use(n.importer)))
    def frozen(): Frozen = sourceNow() match {
      case SourceStanding.Frozen(f) => f
      case other => throw new AssertionError(s"the source stands as $other")
    }
    def sanitized(ran: Ran*): Unit = ran.foreach { r =>
      assert(!r.text.contains(Product.databasePassword) && !r.text.contains(scratch.toString) && !r.text.contains(mongo.endpoint.uri), "the lines name a secret or a location")
    }
    /** The terminal decision as the two databases hold it now: the source Retired and the target Complete, agreeing on reservation, root
      * and verification, with the heads in the order they were made. */
    def decision(): (Retirement, Complete) = {
      val SourceStanding.Retired(r) = sourceNow(): @unchecked
      val TargetStanding.Complete(c) = targetNow(Some(r.reservation.frozen)).standing: @unchecked
      assertEquals(c.retirement, r)
      assertEquals(c.verified, r.verified)
      assertEquals(r.reservation.frozen.request.id, id)
      assert(r.verified.readHead.generation < r.verified.verifiedHead.generation && r.verified.verifiedHead.generation < c.head.generation,
        "the read, verified and completion heads are not in the order they were made")
      (r, c)
    }
    /** The command to Complete, with every phase, and the target's own scan reproducing the root that the source sealed. */
    def migrate(): (Retirement, Complete) = {
      val done = invoke("run")
      assertEquals(done.code, 0, done.text)
      assertEquals(phasesOf(done), Steps)
      val result = decision()
      assertEquals(native(Some(result._1.reservation.frozen))(_.exporting(Bounds.Production)(ExportView.scan(_, Bounds.Production))).root, result._1.reservation.root)
      sanitized(done)
      println(s"  import units: ${measure()}")
      result
    }
    /** The units that imported the history: their number, elapsed time, server statements, documents, index entries and BSON bytes (total and widest). */
    def measure(): String = {
      val u = observed.units.toVector
      if (u.isEmpty) "none" else {
        def total(f: ((String, Double, Long, Long, Long, Long)) => Long): Long = u.map(f).sum
        def widest(f: ((String, Double, Long, Long, Long, Long)) => Long): Long = u.map(f).max
        f"${u.size} units, elapsed ${u.map(_._2).sum}%.0f ms (longest ${u.map(_._2).max}%.1f ms), statements ${total(_._3)} (widest ${widest(_._3)}), documents ${total(_._4)} (widest ${widest(_._4)}), " +
          f"index entries ${total(_._5)} (widest ${widest(_._5)}), BSON bytes ${total(_._6)} (widest ${widest(_._6)})"
      }
    }
  }
  /** The embedding space of the source in the form `piece`: registered again before anything is written, as the command's own test
    * plants it (`PostgresToMongoTransferCommandTest.pieceSpace`); the start that follows builds what that form has. */
  private def pieceSpace(db: Database, config: Config): Unit = {
    val space = EmbeddingSpaceDescriptor.from(config.embedding)
    db.transaction { c =>
      TextVectorInvariant.registered(c).filter(_.space == space.id).foreach { text =>
        Sql.exec(c, s"DROP TABLE IF EXISTS ${text.pieces}")
        Sql.exec(c, s"DROP TABLE IF EXISTS ${text.vectors}")
      }
      Sql.exec(c, "DELETE FROM ch_index_profiles WHERE embedding_space=?", space.id)
      Sql.exec(c, "DELETE FROM ch_embedding_spaces WHERE id=?", space.id)
      Sql.exec(c, "INSERT INTO ch_embedding_spaces(id,descriptor) VALUES(?,?::jsonb)", space.id, space.json.noSpaces)
    }
    db.initialize()
  }
  def inWorld[A](mongo: TestDatabase, spec: Spec)(use: Run => A): A =
    TransferPairSupport.postgres { base =>
      val config = spec.configured(base)
      TransferPairSupport.started(config) { db =>
        if (spec.piece) pieceSpace(db, config)
        val parent = Files.createDirectories(TransferCommandTestInputs.path.resolve("im1").resolve("scratch"))
        val dir = Files.createTempDirectory(parent, "republished-", private0700)
        try use(new Run(mongo, config, db, dir))
        finally Using.resource(Files.walk(dir))(_.sorted(java.util.Comparator.reverseOrder[Path]()).iterator().asScala.toVector).foreach(Files.delete)
      }
    }

  /** One serving of a store through the dark launcher: its doors, its shared search door and its Archive door. */
  final class Serving(val ports: MongoSelectedFixture.Ports, val doors: Doors, val search: SearchIndex, val archive: ArchiveIndex)
  def serveOn[A](dir: Path, mongo: TestDatabase, config: Config)(use: Serving => A): A = Rehearsed.serveOn(dir, mongo, config) { p =>
    val storage = p.selected.storage
    use(new Serving(p, Rehearsed.mongoDoors(p, config), storage.manifestSearch(ManifestSearchAdapter.contractDeadline, ManifestSearchAdapter.clock),
      ManifestArchiveMongoDoorAdapter.door(storage, config, IndexProfileCatalog.current(config).preferred)))
  }
  def serve[A](w: Run, config: Config)(use: Serving => A): A = serveOn(w.dir, w.mongo, config)(use)
  /** The strict verbs on the installed import: each answers its verdict and tells its lines. */
  def verbs(w: Run, config: Config): Vector[(String, Boolean, List[String])] =
    Vector("search-verify", "search-verify-held", "search-fill").map { name =>
      val lines = ListBuffer.empty[String]
      val verdict = run(MongoSelectedFixture.command(Rehearsed.file(w.dir, w.mongo, config).toString, StoreLaunch.Command(name, Nil), line => { lines += line; () }))
      (name, verdict, lines.toList)
    }
  def verbsClean(w: Run, config: Config, when: String): Unit = verbs(w, config).foreach { (name, verdict, lines) =>
    println(s"  $when: $name answered $verdict: ${lines.mkString(" | ").take(600)}")
    assert(verdict, s"$when: $name found something: ${lines.mkString(" | ").take(1500)}")
  }
  def source(w: Run, spec: Spec): (PostgresArchive, Written) = {
    val pg = new PostgresArchive(w.db, w.config)
    (pg, write(pg, w.config, spec, Some(new PostgresOwnerReindex(w.db))))
  }

  // ---- the stored documents of two stores -----------------------------------------------------------------------------------------

  /** A field that holds a time as microseconds. */
  private val timeish = ".*\\.(at|since|expires|until|received|created|[a-z]+(At|Until|Since|Expires|Time))"
  /** The key of the library's namespace in its staged rows. */
  def namespaceKey(namespace: String): String = java.util.Base64.getUrlEncoder.withoutPadding.encodeToString(namespace.getBytes(java.nio.charset.StandardCharsets.UTF_8))
  /** A key of the staged rows with the identifiers of the two histories named and every other long identifier told by its kind. */
  def maskKey(key: String, names: Map[String, String]): String = {
    val all = names ++ names.map((id, name) => namespaceKey(id) -> name)
    all.foldLeft(key)((t, kv) => t.replace(kv._1, kv._2)).replaceAll("[A-Za-z0-9_-]{23,}", "<id>")
  }
  /** The leaf texts of a document by path: its known identifiers named, every other identifier and digest told by its kind, JSON texts
    * canonical (the stored key order of a text is the writer's). `_id` is left out: a key embeds generated identifiers. */
  def flat(doc: BsonDocument, ids: Map[String, String], bytes: Set[String] = Set.empty): Map[String, String] = {
    val out = mutable.LinkedHashMap.empty[String, String]
    def mask(text: String, at: String): String = {
      val canonical = if (text.startsWith("{") || text.startsWith("[")) io.circe.parser.parse(text).fold(_ => text, _.noSpacesSortKeys) else text
      val named = ids.foldLeft(canonical)((t, kv) => t.replace(kv._1, kv._2))
      val uuids = uuidText.replaceAllIn(named, "<uuid>")
      // A profile's identity is the same in two stores of one declaration; every other long hex text is a digest of content that carries generated identifiers.
      if (at.endsWith("profile")) uuids else uuids.replaceAll("[0-9a-f]{32,}", "<hex>")
    }
    def walk(value: BsonValue, at: String): Unit = value match {
      case d: BsonDocument => d.entrySet.asScala.toVector.sortBy(_.getKey).foreach(e => walk(e.getValue, s"$at.${e.getKey}"))
      case a: org.bson.BsonArray => a.getValues.asScala.zipWithIndex.foreach((x, i) => walk(x, s"$at[$i]"))
      case t: BsonString => out(at) = if (at == ".encoded") "<b64>" else if (at == ".meta") mask(t.getValue, at).replaceAll("[A-Za-z0-9_-]{24,}", "<b64>") else mask(t.getValue, at)
      case b: org.bson.BsonBinary => out(at) = if (bytes.contains(at)) s"<bytes:${java.util.HexFormat.of().formatHex(b.getData)}>" else s"<binary:${b.getData.length}>"
      case n if n.isNull => out(at) = "null"
      case l: org.bson.BsonInt64 => out(at) = if (at.matches(timeish)) "<time>" else l.getValue.toString
      case i: org.bson.BsonInt32 => out(at) = i.getValue.toString
      case f: org.bson.BsonBoolean => out(at) = f.getValue.toString
      case other => out(at) = other.toString
    }
    doc.entrySet.asScala.toVector.filter(_.getKey != "_id").sortBy(_.getKey).foreach(e => walk(e.getValue, s".${e.getKey}"))
    out.toMap
  }
  /** The paths where two flat documents differ, each with the value of the import and of the native store (`<absent>` for none). */
  def differing(imported: Map[String, String], native: Map[String, String]): Map[String, (String, String)] =
    (imported.keySet ++ native.keySet).toVector.sorted.flatMap { k =>
      val (i, n) = (imported.getOrElse(k, "<absent>"), native.getOrElse(k, "<absent>"))
      Option.when(i != n)(k -> ((i, n)))
    }.toMap
}

/** Five histories of a session that the PostgreSQL product published twice, each moved by the real command to Complete, served through the
  * dark selected launcher and searched there (a word that only the second revision holds; after a replacement no word that only the replaced
  * content held; the tags of the current revision; the Archive's table; the detail; a denied reader), the strict verbs on the installed
  * import, a third revision written on the served import through its own doors (an incremental publication from the IMPORTED head), the verbs
  * again, and a second serving whose reads show what the first one's writes left. */
final class PostgresToMongoRepublishedSessionTest extends ServerSuite {
  // Measured on 15 Dec 2026, largest completed case time: 265.9 s (host load 14 to 55). The limit is three times the largest,
  // rounded up to 15 s.
  override val munitTimeout: Duration = 810.seconds
  import Republished.*
  import Rehearsed.{Sections, sameObs}

  private def rehearse(mongo: TestDatabase, spec: Spec): Unit = timed(spec.label) { inWorld(mongo, spec) { w =>
    val sections = new Sections
    val (pg, written) = source(w, spec)
    val id = written.id
    val imported = written.generations.last
    println(s"  ${spec.label}: published views ${written.views.mkString(", ")}; pieces per publication ${written.chunks.map(_.size).mkString(", ")}")
    sections("the second publication is the history it is said to be") {
      assertEquals(written.views.size, if (spec.rebuild) 3 else 2)
      assertEquals(written.generations.distinct.size, written.generations.size)
      if (spec.horizon.nonEmpty) assert(written.chunks(1).intersect(written.chunks(0)).nonEmpty, "the child holds no piece of the first window: nothing was carried")
    }
    val shared = new PostgresManifestSearch(pg, SearchDoor.SharedIndex(ManifestSearchAdapter.contractDeadline, SearchDoor.Scan.Exact), ManifestSearchAdapter.clock)
    val baseline = observe(shared, pg, id, spec)
    sections("the source answers as the history says")(expect(baseline, spec, id, spec.foundAtTwo, spec.missingAtTwo, spec.secondTags, "PostgreSQL"))
    val info = pg.session(owner, id)
    val lineages = sourceLineages(w, id)
    println(s"  source generations (retired, lineage, version): $lineages")

    w.migrate()

    // The first serving: the same function of the same doors.
    serve(w, w.config) { s =>
      val obs = observe(s.search, s.doors.archive, id, spec)
      sections("first serving: the shared door and the detail answer as PostgreSQL's did")(sameObs("first serving", baseline, obs))
      sections("first serving: the words, the tags, the denied reader")(expect(obs, spec, id, spec.foundAtTwo, spec.missingAtTwo, spec.secondTags, "the import"))
      sections("first serving: the Archive's table shows the current revision")(checkArchive(s.archive, info, spec.foundAtTwo, spec.missingAtTwo))
      sections("first serving: the publication detail names the current generation") {
        assertEquals(s.doors.archive.session(owner, id).view.generationId, info.view.generationId)
        assertEquals(s.doors.archive.session(owner, id), info)
      }
      sections("the stored generations are the source's: retirement, lineage, version") {
        val docs = generations(w.mongo)
        docs.values.foreach(d => println(s"  stored generation: ${names(d)}"))
        assert(docs.contains(imported), "the import holds no document of the current generation")
        assertEquals(docs.keySet, lineages.keySet, "the import holds the generations the source holds, no fewer and no more")
        lineages.foreach((g, expected) => docs.get(g).foreach(d => assertEquals(storedLineage(d), expected, s"generation $g")))
      }
      sections("the imported attempt of the current generation") {
        val a = attemptOf(w.mongo, id, imported)
        println(s"  imported attempt: ${roles(a.toString).take(900)}")
        assert(a.receipt.exists(_.isInstanceOf[PiecesPreparationJournal.Receipt.Installed]), s"the imported attempt is not installed: $a")
      }
    }
    sections("the strict verbs on the installed import find nothing")(verbsClean(w, w.config, "after the import"))

    // The second serving: a third revision through the import's own doors.
    var third: Rehearsed.Obs = Vector.empty
    serve(w, w.config) { s =>
      val x = s.doors
      val importedAttempt = attemptOf(w.mongo, id, imported)
      val wk = worker(x.archive, w.config, keywords)
      sections("a third revision is ingested and published through the served import's doors and installs") {
        ingest(x.archive, spec.third, spec.secondTags, Some(written.source), 2)
        publishOne(wk)
        val now = x.archive.session(owner, id)
        assertEquals(now.indexedRevision, Some(3))
        val g3 = now.view.generationId.getOrElse(fail("the third revision has no generation"))
        assertNotEquals(g3, imported)
        val docs = generations(w.mongo)
        println(s"  third generation: ${names(docs(g3))}; imported generation: ${names(docs(imported))}")
        assertEquals(field(docs(g3), "parent").map(_.asString.getValue), Some(imported.toString), "the third generation continues the imported one")
        assertEquals(field(docs(g3), "lineage"), field(docs(imported), "lineage"), "the third generation is in the imported lineage, not a fresh root")
        val a3 = attemptOf(w.mongo, id, g3)
        println(s"  third attempt: ${roles(a3.toString).take(900)}")
        assert(a3.receipt.exists(_.isInstanceOf[PiecesPreparationJournal.Receipt.Installed]), s"the third attempt is not installed: $a3")
        assertEquals(a3.binding.pointer, Some(imported), "the third attempt's predecessor is the imported generation")
        val installedPin = importedAttempt.receipt match {
          case Some(PiecesPreparationJournal.Receipt.Installed(pin)) => pin
          case other => fail(s"the imported attempt's receipt is $other")
        }
        assertEquals(a3.binding.indexed.flatMap(_.expected).map(_.pin), Some(installedPin), "the third attempt expects the imported head")
        println(s"  the imported head's form ${importedAttempt.binding.indexed.map(_.form)}; the third publication's ${a3.binding.indexed.map(_.form)}; its carry parent ${a3.binding.indexed.flatMap(_.carryParent).map(_ => "present").getOrElse("absent")}")
        // A publication of MongoDB's own writes Float32; a head imported from a `text` space is Float16 and cannot be carried from: only a head of the same form is.
        if (spec.piece) assert(a3.binding.indexed.exists(_.carryParent.nonEmpty), "the third attempt carries nothing from the imported head")
      }
      val after = observe(s.search, x.archive, id, spec)
      sections("second serving: after the third revision the shared door finds its word and the others as before") {
        expect(after, spec, id, spec.foundAtThree, spec.missingAtThree, spec.secondTags, "after the third revision")
      }
      sections("second serving: the Archive's table and the detail show the third revision") {
        val now = x.archive.session(owner, id)
        assertEquals(now.revision, 3)
        checkArchive(s.archive, now, spec.foundAtThree, spec.missingAtThree)
      }
      third = after
    }
    sections("the strict verbs find nothing after the third revision")(verbsClean(w, w.config, "after the third revision"))

    // The third serving: one read through the second handle of a store whose handle was released.
    serve(w, w.config) { s =>
      val obs = observe(s.search, s.doors.archive, id, spec)
      sections("third serving: the reads answer what the second serving's did")(sameObs("after a restart", third, obs))
      sections("third serving: the words")(expect(obs, spec, id, spec.foundAtThree, spec.missingAtThree, spec.secondTags, "after a restart"))
    }
    sections.done()
  } }

  database.test(append.label)(mongo => rehearse(mongo, append))
  database.test(retagged.label)(mongo => rehearse(mongo, retagged))
  database.test(root.label)(mongo => rehearse(mongo, root))
  database.test(carried.label)(mongo => rehearse(mongo, carried))
  database.test(carriedPiece.label)(mongo => rehearse(mongo, carriedPiece))
  database.test(reindexed.label)(mongo => rehearse(mongo, reindexed))
}

/** The stored documents of a session published twice and imported, against those of a NATIVE MongoDB store after the same history written
  * natively through its own doors, document by document: generations, publications, pieces, the journal's attempts, the library's ledger
  * and its staged rows (the head and the life of both namespaces; the other rows by family) and the installation of the current publication
  * in each of the two namespaces of the search library (stage, version binding, description root, pair pages, pieces in the logical order of the
  * ranges, seen markers counted and each checked against its piece, and the layout of ranges and parts). Identifiers the two histories do not share
  * are told by role, digests by kind, every other leaf is compared. Each table of differences is asserted exactly; each entry has its reason. */
final class PostgresToMongoRepublishedSeedTest extends ServerSuite {
  // Measured on 15 Dec 2026, largest completed case time: 237.2 s (host load 14 to 55). The limit is three times the largest,
  // rounded up to 15 s.
  override val munitTimeout: Duration = 720.seconds
  import Republished.*
  import Rehearsed.Sections

  private type Table = Map[String, (String, String)]
  private val none: Table = Map.empty

  /** What the import holds of a text-form space's installation that a native MongoDB publication does not write: the mark of the half form on
    * its generation (`MongoTransferGenerationVectorForm`; read back by `MongoTransferSearchPiecesRead.installed`, which compares it with the
    * attempt's form), which MongoDB's own publication never writes because it always installs Float32 (`MongoPublicationPieces.vectorForm`). */
  private val mark: Table = Map(".pieceForm" -> (("Float16", "<absent>")))
  /** The one difference that the exporter's change creates: the installed attempt's expectation (the head the replaced installation left) and
    * carry parent. A native publication records them, the import cannot: no target held the head the source's switch replaced, and the manifest
    * has no record of it. The same form difference as the mark. `origin.staged` is the candidate's identity text, where the source's staged
    * identity is not on the wire (a gap `DONE-m14b` names). */
  private val expectation: Table = Map(
    ".binding.indexed.expected" -> (("null", "<absent>")),
    ".binding.indexed.expected.metadata" -> (("<absent>", "<uuid>")),
    ".binding.indexed.expected.pin.id" -> (("<absent>", "<uuid>")),
    ".binding.indexed.expected.pin.version" -> (("<absent>", "G1.<hex>")),
    ".binding.indexed.form" -> (("Float16", "Float32")),
    ".binding.origin.staged" -> (("G2", "G2/2")))
  /** An archive vector: the import writes the source's stored half vector of each piece of the head's publication and an explicit absence for a
    * generation the source no longer indexes; a native writer leaves the field out (the coupled form, whose vector is borrowed from the
    * parent while the parent is current: `PieceDocs.document`, `Generations.scala`). */
  private def archive(dropped: Boolean): Table = Map(".archive" -> ((if (dropped) "null" else "<binary:14>", "<absent>")))

  /** The held evidence of a restored installation, which the head row of the staged store carries beside the head: the restore's identity of
    * the publication (its pin, count, digest, rule, owners and vector mode). A native installation is not restored, so its head row has none; the
    * mode's form is the half form of the source's text space where MongoDB's own publication writes Float32. `DONE-m14b` names the same
    * `identity.held` among the differences of the kept lives. */
  private def held(count: Int, form: String): Table = Map(
    ".identity.held.admissionOwner" -> (("a", "<absent>")), ".identity.held.count" -> ((count.toString, "<absent>")), ".identity.held.digest" -> (("<hex>", "<absent>")),
    ".identity.held.incarnation.epoch" -> (("0", "<absent>")), ".identity.held.incarnation.live" -> (("true", "<absent>")),
    ".identity.held.namespace" -> (("chronicle-pieces", "<absent>")), ".identity.held.owners[0]" -> (("a", "<absent>")),
    ".identity.held.pin.id" -> (("G2.<hex>", "<absent>")), ".identity.held.pin.version" -> (("G2.<hex>", "<absent>")),
    ".identity.held.rule.digest" -> (("<hex>", "<absent>")), ".identity.held.rule.name" -> (("ponygirls-lexical", "<absent>")), ".identity.held.rule.revision" -> (("1", "<absent>")),
    ".identity.held.source" -> (("S", "<absent>")), ".identity.held.vectors.dimensions" -> (("3", "<absent>")), ".identity.held.vectors.document" -> (("passage: ", "<absent>")),
    ".identity.held.vectors.form" -> ((form, "<absent>")), ".identity.held.vectors.model" -> (("embed", "<absent>")), ".identity.held.vectors.normalization" -> (("cosine", "<absent>")),
    ".identity.held.vectors.policy" -> (("chronicle-session-projection-v1", "<absent>")), ".identity.held.vectors.query" -> (("query: ", "<absent>")),
    ".identity.held.vectors.revision" -> (("v1", "<absent>")), ".identity.held.vectors.send" -> (("false", "<absent>"))) ++
    (if (form == "Float16") Map(".identity.mode.form" -> (("Float16", "Float32"))) else Map.empty[String, (String, String)])
  /** The stage's attempt: the transfer's own authority (the build of the sealed manifest, no claim) where a native stage has the publishing claim,
    * the restore's checkpoint, and the expectation (`attempt.expected`, the head the replaced installation left) that the exporter's change
    * removes; the description root names the same expectation as its target. */
  private val stageAttempt: Table = Map(
    ".attempt.authority.build" -> (("<hex>", "chronicle-pieces/<hex>/0/0")), ".attempt.authority.claim" -> (("null", "<uuid>/<uuid>/1")),
    ".attempt.checkpoint" -> (("<hex>", "<absent>")), ".attempt.expected" -> (("null", "<absent>")), ".attempt.expected.pin.id" -> (("<absent>", "<uuid>")),
    ".attempt.expected.pin.version" -> (("<absent>", "G1.<hex>")), ".attempt.expected.revision" -> (("<absent>", "<uuid>")))
  private val descriptionRoot: Table = Map(".target.expected" -> (("null", "<absent>")), ".target.expected.pin.id" -> (("<absent>", "<uuid>")),
    ".target.expected.pin.version" -> (("<absent>", "G1.<hex>")), ".target.expected.revision" -> (("<absent>", "<uuid>")))
  /** The heads namespace's installation of the current publication. The import installs it once, through `MongoTransferSearchHeads.promote`, which
    * requires that no head exists and passes that absence to `MongoHeadDualWrite.install` as the expectation of the stage and of the description root;
    * a native store installs the heads over the head of the first publication, so both rows name that head (its pin, whose version is the heads
    * namespace's own revision, and its metadata revision). Nothing else of the installation differs. */
  private val headsStage: Table = Map(".attempt.expected" -> (("null", "<absent>")), ".attempt.expected.pin.id" -> (("<absent>", "<uuid>")),
    ".attempt.expected.pin.version" -> (("<absent>", "1")), ".attempt.expected.revision" -> (("<absent>", "<uuid>")))
  private val headsDescription: Table = Map(".target.expected" -> (("null", "<absent>")), ".target.expected.pin.id" -> (("<absent>", "<uuid>")),
    ".target.expected.pin.version" -> (("<absent>", "1")), ".target.expected.revision" -> (("<absent>", "<uuid>")))
  private type Rows = (Int, Int, Map[Table, Int])
  private def one(table: Table): Rows = (1, 1, Map(table -> 1))
  private def logical(rows: Int): Rows = (rows, rows, Map(none -> rows))
  /** The heads namespace of every history: seven heads records in one range and one part, the stage and the description root differing by the
    * expectation; the import holds one installation of the namespace's rows (a, d, i, p, r, s of the replaced one are the native store's alone, with
    * the block of its pieces `b` and markers `u`, and the work rows `w` that a native publication leaves). */
  private val headsOfEveryHistory: Heads = Heads(
    Map("stage" -> one(headsStage), "version" -> one(none), "description" -> one(headsDescription), "pairs" -> one(none), "pieces" -> logical(7), "seen (counted)" -> logical(7)),
    Some((Vector((7, false)), Vector((7, 1)), Vector((7, false)), Vector((7, 1)))),
    Map("a" -> ((1, 2)), "b" -> ((7, 14)), "d" -> ((1, 2)), "h" -> ((1, 1)), "i" -> ((1, 2)), "l" -> ((1, 1)), "p" -> ((1, 2)), "r" -> ((1, 2)), "s" -> ((1, 2)), "u" -> ((7, 14)), "w" -> ((0, 2))))
  /** What the library's installation holds, row by row: the stage with its seal's cursor (the import's restore seals a piece at a time, a native
    * publication once), the version binding, the description root and its pair pages, and the pieces and seen markers in the logical order of the
    * ranges (the physical layout is told apart below). */
  private def rowsOf(count: Int, form: String, stageExtra: Table): Map[String, Rows] = Map(
    "stage" -> one(held(count, form) ++ stageAttempt ++ stageExtra), "version" -> one(held(count, form)), "description" -> one(descriptionRoot), "pairs" -> one(none),
    "pieces" -> logical(count), "seen (counted)" -> logical(count))
  /** The physical layout of the ranges and parts: (rows' counts, whether a range carries) and (a part's count, its references), for the import and for the native store. */
  private type Layout = (Vector[(Int, Boolean)], Vector[(Int, Int)], Vector[(Int, Boolean)], Vector[(Int, Int)])
  /** What the heads namespace's installation holds, as the pieces namespace's: its rows by table, its layout, and its rows by family. */
  private final case class Heads(rows: Map[String, Rows], layout: Option[Layout], families: Map[String, (Int, Int)])

  /** `pinned`: the tables of the spec are asserted; where not, what a table would assert is printed (a history not yet pinned). */
  private def seeded(mongo: TestDatabase, spec: Spec, pinned: Boolean, attempt: Table, families: Map[String, (Int, Int)],
      installation: Map[String, Rows], layout: Option[Layout], headsExpected: Heads): Unit = timed(spec.label) { inWorld(mongo, spec) { w =>
    val sections = new Sections
    val (_, written) = source(w, spec)
    w.migrate()
    // The first serving activates the import, as the start of a native store makes its collections.
    serve(w, w.config) { _ => () }
    MongoFixture { f =>
      var twin = Option.empty[Written]
      serveOn(w.dir, f.db, w.config) { s => twin = Some(write(s.doors.archive, w.config, spec, None)) }
      val own = twin.getOrElse(fail("the native history was not written"))
      def named(of: Written): Map[String, String] = Map(of.id.toString -> "S") ++ of.generations.zipWithIndex.map((g, k) => g.toString -> s"G${k + 1}")
      val (ni, nn) = (named(written), named(own))
      def row(db: TestDatabase, collection: String, key: String): Option[BsonDocument] = db.rows(collection).find(_.getString("_id").getValue == key)
      def pin[A](value: A): Option[A] = Option.when(pinned)(value)
      def compare(what: String, imported: Option[BsonDocument], native: Option[BsonDocument], expected: Option[Table]): Unit = {
        assert(imported.nonEmpty || native.nonEmpty, s"$what is in neither store")
        val d = differing(imported.fold(Map.empty[String, String])(flat(_, ni)), native.fold(Map.empty[String, String])(flat(_, nn)))
        val shown = Vector(Option.when(imported.isEmpty)("not in the import"), Option.when(native.isEmpty)("not in the native store")).flatten ++
          d.toVector.sortBy(_._1).map((path, v) => s"$path: ${v._1} | ${v._2}")
        println(s"    $what: ${if (shown.isEmpty) "no difference" else shown.mkString("; ")}")
        expected.foreach(table => assertEquals(d, table, what))
      }
      val gens = written.generations
      sections("the generation documents: the first is the native one, the second has the mark besides") {
        gens.indices.foreach(k => compare(s"generation G${k + 1}", row(w.mongo, GenerationDocs.collection.name, gens(k).toString), row(f.db, GenerationDocs.collection.name, own.generations(k).toString),
          pin(if (k == gens.size - 1 && !spec.piece) mark else none)))
      }
      sections("the publication document") {
        compare("publication", row(w.mongo, "ch_published", written.id.toString), row(f.db, "ch_published", own.id.toString), pin(none))
      }
      sections("the archive's pieces, row by row: only the archive vector") {
        // A generation that carries holds rows of its own only for the pieces it wrote; both stores hold the same ones.
        gens.indices.foreach(k => (0 until written.chunks(k).size).foreach { j =>
          val (i, n) = (row(w.mongo, PieceDocs.collection.name, PieceDocs.key(gens(k), j)), row(f.db, PieceDocs.collection.name, PieceDocs.key(own.generations(k), j)))
          // The source holds an archive vector for the pieces of the head's publication; a piece that the head no longer holds has none.
          val (doc, head) = i.map(_ -> written.chunks.last).orElse(n.map(_ -> own.chunks.last)).getOrElse((null, Set.empty[UUID]))
          if (doc != null) compare(s"piece G${k + 1}/$j", i, n, pin(archive(!head.contains(PieceDocs.chunk(Stored(PieceDocs.collection.name, doc)).id))))
        })
      }
      sections("the journal: the replaced installation's attempt is the native store's alone; the current one differs by the expectation and the forms") {
        def attemptRows(db: TestDatabase, generation: UUID): Vector[BsonDocument] =
          db.rows(MongoPiecesJournalDocs.collection.name).filter(d => MongoPiecesJournalDocs.attempt(d).key.candidate == generation)
        val counts = gens.indices.map(k => (attemptRows(w.mongo, gens(k)).size, attemptRows(f.db, own.generations(k)).size))
        println(s"    attempts by generation (import, native): ${counts.mkString(", ")}")
        if (pinned) assertEquals(counts.toList, List((0, 1), (1, 1)))
        compare("attempt of G2", attemptRows(w.mongo, gens(1)).headOption, attemptRows(f.db, own.generations(1)).headOption, pin(attempt))
      }
      sections("the library's ledger differs by its time only") {
        val (i, n) = (w.mongo.rows("retrieval_manifests"), f.db.rows("retrieval_manifests"))
        assertEquals((i.size, n.size), (1, 1))
        compare("manifest", i.headOption, n.headOption, pin(none))
      }
      sections("the library's staged rows: the replaced installation's rows and the native work rows are the native store's alone") {
        def prefixed(db: TestDatabase, prefix: String): Option[BsonDocument] = db.rows(MongoRetrieval.Staged).find(_.getString("_id").getValue.startsWith(prefix))
        val ns = namespaceKey(SessionProjection.piecesNamespace)
        compare("staged head of the pieces namespace", prefixed(w.mongo, s"h/$ns/"), prefixed(f.db, s"h/$ns/"), pin(held(written.chunks.last.size, if (spec.piece) "Float32" else "Float16")))
        compare("staged life of the pieces namespace", prefixed(w.mongo, s"l/$ns/"), prefixed(f.db, s"l/$ns/"), pin(none))
        val heads = namespaceKey(SessionProjection.headsNamespace)
        compare("staged head of the heads namespace", prefixed(w.mongo, s"h/$heads/"), prefixed(f.db, s"h/$heads/"), pin(none))
        compare("staged life of the heads namespace", prefixed(w.mongo, s"l/$heads/"), prefixed(f.db, s"l/$heads/"), pin(none))
        def counted(db: TestDatabase): Map[String, Int] = db.rows(MongoRetrieval.Staged).groupBy(_.getString("_id").getValue.takeWhile(_ != '/')).view.mapValues(_.size).toMap
        val (i, n) = (counted(w.mongo), counted(f.db))
        val table = (i.keySet ++ n.keySet).toVector.sorted.map(k => k -> ((i.getOrElse(k, 0), n.getOrElse(k, 0)))).toMap
        println(s"    staged rows by family (import, native): ${table.toVector.sortBy(_._1).map((k, v) => s"$k $v").mkString(", ")}")
        if (pinned) assertEquals(table, families)
      }
      sections("the library's installation of the current publication in each namespace, row by row: stage, version binding, description root and pair pages, ranges, parts, pieces, seen markers") {
        def key(d: BsonDocument): String = d.getString("_id").getValue
        def compareInstallation(label: String, namespace: String, expected: Map[String, Rows], expectedLayout: Option[Layout]): Unit = {
          val ns = namespaceKey(namespace)
          println(s"  $label:")
          /** The rows of the installation that the namespace's head names: its stage (the library's installed record, with the attempt's expectation and
            * parent), its version binding, its description root and pair pages, its ranges and the parts and pieces of the origins they name. */
          def installed(db: TestDatabase, names: Map[String, String]): (Map[String, Vector[BsonDocument]], Map[String, String], String) = {
            val all = db.rows(MongoRetrieval.Staged)
            val head = all.find(key(_).startsWith(s"h/$ns/")).getOrElse(fail(s"the store has no head of the $label"))
            val pin = head.getDocument("head").getDocument("pin")
            val (version, pid) = (pin.getString("version").getValue, pin.getString("id").getValue)
            val description = all.find(key(_) == head.getString("meta").getValue).getOrElse(fail("the head names no description root"))
            val root = description.getString("root").getValue
            val ranges = all.filter(key(_).startsWith(s"r/$ns/$pid/"))
            val origins = ranges.map(_.getString("origin").getValue).distinct
            (Map("stage" -> all.filter(r => key(r).startsWith(s"s/$ns/") && key(r).endsWith("/" + namespaceKey(pid))),
              "version" -> all.filter(r => key(r).startsWith(s"i/$ns/") && key(r).endsWith("/" + namespaceKey(version))),
              "description" -> Vector(description), "pairs" -> all.filter(key(_).startsWith(s"a/$ns/$root/")), "ranges" -> ranges,
              "parts" -> origins.flatMap(o => all.filter(key(_) == s"p/$ns/$o")), "pieces" -> origins.flatMap(o => all.filter(key(_).startsWith(s"b/$ns/$o/"))),
              "seen" -> all.filter(key(_).startsWith(s"u/$ns/$pid/"))), names ++ Map(pid -> "P", root -> "R"), pid)
          }
          val ((ri, di, pi), (rn, dn, pn)) = (installed(w.mongo, ni), installed(f.db, nn))
          // In a space of the form `piece` both stores hold the single-precision binaries of the embedder's output, and the index pieces' vectors are
          // compared by their bytes. In a space of the form `text` the source's vectors are the product's stored half-precision text vectors, which the
          // import writes as they are (a different value from the embedder's single-precision output that a native publication writes: the bytes of
          // histories a and c differ), so there the vectors are compared by their length only; the byte comparison of the piece form and
          // `migrate()`'s own scan against the sealed root cover what the import holds.
          val vectorBytes = if (spec.piece) Set(".vector") else Set.empty[String]
          def tableOf(a: Option[BsonDocument], b: Option[BsonDocument], drop: Set[String]): Table =
            differing(a.fold(Map.empty[String, String])(flat(_, di, vectorBytes) -- drop), b.fold(Map.empty[String, String])(flat(_, dn, vectorBytes) -- drop))
          def single(family: String): Rows = {
            val (a, b) = (ri(family), rn(family))
            val table = tableOf(a.headOption, b.headOption, Set.empty)
            println(s"    $family: ${a.size} in the import, ${b.size} in the native store: ${table.toVector.sortBy(_._1).map((p, v) => s"$p: ${v._1} | ${v._2}").mkString("; ")}")
            (a.size, b.size, Map(table -> 1))
          }
          // The pieces in the logical order of the ranges: the slot's physical place is the layout's, the piece's content is the library's.
          def logicalSlots(rows: Map[String, Vector[BsonDocument]], db: TestDatabase): Vector[(String, Int, BsonDocument)] = {
            val all = db.rows(MongoRetrieval.Staged).map(r => key(r) -> r).toMap
            rows("ranges").sortBy(_.getInt32("first").getValue).flatMap { r =>
              val origin = r.getString("origin").getValue
              val offset = r.getInt32("offset").getValue
              (0 until r.getInt32("count").getValue).map { k =>
                val at = f"b/$ns/$origin/${offset + k}%019d"
                (origin, offset + k, all.getOrElse(at, fail(s"the range names a piece that is not stored: $at")))
              }
            }
          }
          def logicalFamily(family: String, a: Vector[BsonDocument], b: Vector[BsonDocument], drop: Set[String]): Rows = {
            val tables = a.zipAll(b, null, null).map((x, y) => tableOf(Option(x), Option(y), drop)).groupBy(identity).view.mapValues(_.size).toMap
            println(s"    $family: ${a.size} in the import, ${b.size} in the native store: ${tables.toVector.map((t, c) => s"$c x [${t.toVector.sortBy(_._1).map((p, v) => s"$p: ${v._1} | ${v._2}").mkString("; ")}]").mkString(" ; ")}")
            (a.size, b.size, tables)
          }
          // A seen marker holds only its piece's origin and slot, which are the physical place of the piece (the layout's, dropped from the comparison
          // of rows): so the markers are COUNTED against the other store and, in each store, every logical piece is checked to have exactly one marker
          // that names that piece's origin and slot.
          def seenMarkers(rows: Map[String, Vector[BsonDocument]], db: TestDatabase, pid: String): Rows = {
            val markers = rows("seen").map(r => key(r) -> r).toMap
            val slots = logicalSlots(rows, db)
            slots.foreach { (origin, slot, piece) =>
              val at = s"u/$ns/$pid/" + namespaceKey(piece.getString("chunk").getValue)
              val marker = markers.getOrElse(at, fail(s"a piece of the $label has no seen marker: $at"))
              assertEquals((marker.getString("origin").getValue, marker.getInt32("slot").getValue), (origin, slot), s"the marker of a piece of the $label names another place")
            }
            assertEquals(markers.size, slots.size, s"the $label holds a marker that no piece of its ranges has")
            (markers.size, markers.size, Map(none -> markers.size))
          }
          val seen = seenMarkers(ri, w.mongo, pi)
          val seenNative = seenMarkers(rn, f.db, pn)
          val summary: Map[String, Rows] = Map(
            "stage" -> single("stage"), "version" -> single("version"), "description" -> single("description"), "pairs" -> single("pairs"),
            "pieces" -> logicalFamily("pieces", logicalSlots(ri, w.mongo).map(_._3), logicalSlots(rn, f.db).map(_._3), Set(".slot")),
            "seen (counted)" -> ((seen._1, seenNative._1, seen._3)))
          println(s"    seen: ${seen._1} in the import, ${seenNative._1} in the native store")
          if (pinned && expected.nonEmpty) assertEquals(summary, expected)
          def shapes(rows: Map[String, Vector[BsonDocument]]): (Vector[(Int, Boolean)], Vector[(Int, Int)]) =
            (rows("ranges").map(r => (r.getInt32("count").getValue, r.containsKey("carry"))).sorted, rows("parts").map(r => (r.getInt32("count").getValue, r.getInt32("references").getValue)).sorted)
          val ((ir, ip), (nr, np)) = (shapes(ri), shapes(rn))
          println(s"    layout (ranges as (count, carries), parts as (count, references)): import $ir $ip; native $nr $np")
          if (pinned) expectedLayout.foreach(layout => assertEquals((ir, ip, nr, np), layout))
        }
        compareInstallation("the pieces namespace", SessionProjection.piecesNamespace, installation, layout)
        compareInstallation("the heads namespace", SessionProjection.headsNamespace, headsExpected.rows, headsExpected.layout)
        // The heads namespace's rows by family: the import installs only the current head, a native store installed it twice.
        val headsNs = namespaceKey(SessionProjection.headsNamespace)
        def byFamily(db: TestDatabase): Map[String, Int] =
          db.rows(MongoRetrieval.Staged).map(_.getString("_id").getValue).filter(_.drop(2).startsWith(headsNs + "/")).groupBy(_.take(1)).view.mapValues(_.size).toMap
        val (hi, hn) = (byFamily(w.mongo), byFamily(f.db))
        val headFamilies = (hi.keySet ++ hn.keySet).toVector.sorted.map(k => k -> ((hi.getOrElse(k, 0), hn.getOrElse(k, 0)))).toMap
        println(s"    the heads namespace's rows by family (import, native): ${headFamilies.toVector.sortBy(_._1).map((k, v) => s"$k $v").mkString(", ")}")
        if (pinned) assertEquals(headFamilies, headsExpected.families)
      }
      sections("for the record: the document counts of every collection of the product, where the two stores differ") {
        def counts(db: TestDatabase): Map[String, Int] = Rehearsed.shapes(db, name => !name.contains("transfer")).view.mapValues(_.documents).toMap
        val (i, n) = (counts(w.mongo), counts(f.db))
        println(s"    collections whose document counts differ (import, native): ${(i.keySet ++ n.keySet).toVector.sorted.filter(k => i.getOrElse(k, 0) != n.getOrElse(k, 0)).map(k => s"$k (${i.getOrElse(k, 0)}, ${n.getOrElse(k, 0)})").mkString(", ")}")
      }
      sections("the installed attempt's expectation and carry parent are what the exporter's change removes") {
        val i = attemptOf(w.mongo, written.id, gens.last)
        val n = attemptOf(f.db, own.id, own.generations.last)
        println(s"  imported attempt: ${roles(i.toString)}\n  native attempt:   ${roles(n.toString)}")
        assertEquals(i.binding.indexed.map(x => (x.expected, x.carryParent)), Some((None, None)), "the imported attempt records no expectation and no carry parent")
        assert(n.binding.indexed.exists(_.expected.nonEmpty), "the native attempt records no expectation")
        // A native child that carries records the parent's pin; the import, which cannot know it, records none.
        println(s"  the native attempt's carry parent: ${n.binding.indexed.flatMap(_.carryParent).map(_ => "present").getOrElse("absent")}")
        if (spec.horizon.nonEmpty) assert(n.binding.indexed.exists(_.carryParent.nonEmpty), "the native child carries nothing from its parent")
      }
    }
    sections.done()
  } }

  private val verifiedAppend: Table = Map(".verified.cursor" -> (("4", "2")), ".verified.previous" -> (("3", "1")))
  private val verifiedCarry: Table = Map(".verified.cursor" -> (("42", "3")), ".verified.previous" -> (("41", "2")),
    ".attempt.parent.id" -> (("<absent>", "<uuid>")), ".attempt.parent.version" -> (("<absent>", "G1.<hex>")))
  private val carry: Table = Map(".binding.indexed.carryParent" -> (("null", "<absent>")), ".binding.indexed.carryParent.id" -> (("<absent>", "<uuid>")),
    ".binding.indexed.carryParent.version" -> (("<absent>", "G1.<hex>")),
    ".binding.indexed.expected" -> (("null", "<absent>")), ".binding.indexed.expected.metadata" -> (("<absent>", "<uuid>")),
    ".binding.indexed.expected.pin.id" -> (("<absent>", "<uuid>")), ".binding.indexed.expected.pin.version" -> (("<absent>", "G1.<hex>")),
    ".binding.origin.staged" -> (("G2", "G2/2")), ".checked" -> (("42", "3")))

  database.test(append.label)(mongo => seeded(mongo, append, true, expectation + (".checked" -> (("4", "2"))),
    Map("a" -> ((2, 4)), "b" -> ((10, 19)), "d" -> ((2, 4)), "h" -> ((2, 2)), "i" -> ((2, 4)), "l" -> ((2, 2)), "p" -> ((4, 4)), "r" -> ((4, 4)), "s" -> ((2, 4)), "u" -> ((10, 19)), "w" -> ((0, 4))),
    rowsOf(3, "Float16", verifiedAppend - ".attempt.parent.id" - ".attempt.parent.version"),
    Some((Vector.fill(3)((1, false)), Vector.fill(3)((1, 1)), Vector((3, false)), Vector((3, 1)))), headsOfEveryHistory))
  database.test(root.label)(mongo => seeded(mongo, root, true, expectation + (".binding.pointer" -> (("null", "G1"))),
    Map("a" -> ((2, 4)), "b" -> ((8, 17)), "d" -> ((2, 4)), "h" -> ((2, 2)), "i" -> ((2, 4)), "l" -> ((2, 2)), "p" -> ((2, 4)), "r" -> ((2, 4)), "s" -> ((2, 4)), "u" -> ((8, 17)), "w" -> ((0, 4))),
    rowsOf(1, "Float16", Map.empty), Some((Vector((1, false)), Vector((1, 1)), Vector((1, false)), Vector((1, 1)))), headsOfEveryHistory))
  database.test(carriedPiece.label)(mongo => seeded(mongo, carriedPiece, true, carry,
    Map("a" -> ((2, 4)), "b" -> ((48, 56)), "d" -> ((2, 4)), "h" -> ((2, 2)), "i" -> ((2, 4)), "l" -> ((2, 2)), "p" -> ((42, 4)), "r" -> ((42, 5)), "s" -> ((2, 4)), "u" -> ((48, 88)), "w" -> ((0, 4))),
    rowsOf(41, "Float32", verifiedCarry), Some((Vector.fill(41)((1, false)), Vector.fill(41)((1, 1)), Vector((9, false), (32, true)), Vector((9, 1), (33, 2)))), headsOfEveryHistory))
}

/** What the proof still refuses on an import of a session published twice (a replacement with changed tags, so that nothing of the first
  * revision is the second's): its installation described as the first revision's, a piece of the first revision put where the second's
  * stands, and an installation naming the first generation. Each is planted when the import stands at Ready and refused by the importer's own
  * readback by code before anything is verified; the restored rows verify. The piece and the installation are put in the store's stored
  * form and read back with the fixture's client; the description is written by the library's typed `describeManifest` (a new metadata root)
  * and read back through its reader, which is the one the readback uses. The
  * importer's refusal of an installation record with a `previous` is pinned directly on a copy of a real sealed record. */
final class PostgresToMongoRepublishedProofTest extends ServerSuite {
  // Measured on 15 Dec 2026, largest completed case time: 93.7 s (host load 14 to 55). The limit is three times the largest,
  // rounded up to 15 s.
  override val munitTimeout: Duration = 285.seconds
  import Republished.*

  private final case class Outcome(label: String, answer: Either[(Refusal, Option[Kind]), Unit], atReady: Boolean)
  private def tagPair(tag: String): ProjectionAttribute = SessionProjection.Keys.publishedTag.pair(tag)
  private def hex(text: String): String = java.util.HexFormat.of().formatHex(text.getBytes(java.nio.charset.StandardCharsets.UTF_8))

  database.test("the proof is not weakened for a session published twice: a first revision's description, piece or generation is refused by code before anything is verified") { mongo =>
    timed("proof") { inWorld(mongo, replaced) { w =>
      val (_, written) = source(w, replaced)
      val id = written.id
      val Vector(g1, g2) = written.generations: @unchecked
      val outcomes = ListBuffer.empty[Outcome]
      val planted = ListBuffer.empty[(String, Any)]
      @volatile var hookFailure = Option.empty[Throwable]
      w.observed.atReady = importer => try {
        val manifest = w.observed.manifest.getOrElse(throw new AssertionError("the importer saw no sealed manifest"))
        val retrieval = new MongoTransferSearchPieces(MongoCommandEndpoint.deployment(w.request(Some(w.frozen()))), Bounds.Production).retrieval
        val store = w.mongo.store(ServerSuite.Limits)
        def read(label: String): Unit = {
          val answer: Either[(Refusal, Option[Kind]), Unit] =
            try Right(run(importer.exporting(Bounds.Production)(view => ReadbackWitness.scan(manifest, view, Bounds.Production).void)))
            catch { case e: TransferFailure => Left((e.code, e.kind)) }
          val standing = run(importer.standing(Some(w.id)))
          outcomes += Outcome(label, answer, standing match {
            case TargetStanding.Reserved(_, progress) => progress.phase == Phase.Ready && w.sourceNow().isInstanceOf[SourceStanding.Frozen]
            case _ => false
          })
        }
        def record(): ManifestRecord = store.read(unit => retrieval.reads(unit).manifestRecords(None, 10).filter(_.source == id.toString)) match {
          case List(one) => one
          case other => throw new AssertionError(s"the target holds ${other.size} pieces heads of the session")
        }
        def describe(current: ManifestRecord, attributes: Vector[ProjectionAttribute]): Unit =
          store.write { unit =>
            MongoRetrieval.joint(unit, Vector(retrieval))(handles => handles.head.describeManifest(id.toString, current.head, current.description.copy(attributes = attributes)))
            ()
          }
        def put(collection: String, row: BsonDocument): Unit = store.write { unit => unit.in(collection).put(row); () }
        def row(collection: String, key: String): BsonDocument =
          w.mongo.rows(collection).find(_.getString("_id").getValue == key).getOrElse(throw new AssertionError(s"$collection holds no row $key"))

        read("clean")
        // 1. The installation described as the first revision's: its tag pair is the first publication's.
        val described = record()
        assert(described.description.attributes.contains(tagPair("blue")), s"the stored description holds no tag pair of the second revision: ${described.description.attributes}")
        val first = (described.description.attributes.filterNot(_ == tagPair("blue")) :+ tagPair("red")).sorted(using ProjectionAttribute.ordering)
        describe(described, first)
        planted += "description" -> record().description.attributes
        read("a description of the first revision")
        describe(record(), described.description.attributes)
        planted += "description restored" -> (record().description.attributes == described.description.attributes)
        read("the description restored")
        // 2. A piece of the first revision where the second publication's first piece stands (the archive's piece row).
        val second = row(PieceDocs.collection.name, PieceDocs.key(g2, 0))
        val old = row(PieceDocs.collection.name, PieceDocs.key(g1, 0))
        put(PieceDocs.collection.name, old.clone().append("_id", Doc.text(PieceDocs.key(g2, 0))))
        planted += "piece" -> (row(PieceDocs.collection.name, PieceDocs.key(g2, 0)) != second)
        read("a piece of the first revision")
        put(PieceDocs.collection.name, second)
        planted += "piece restored" -> (row(PieceDocs.collection.name, PieceDocs.key(g2, 0)) == second)
        read("the piece restored")
        // 3. The installation named by the first generation: the stored head's version.
        val headKey = s"h/${namespaceKey(SessionProjection.piecesNamespace)}/${hex(id.toString)}"
        val head = row(MongoRetrieval.Staged, headKey)
        val version = head.getDocument("head").getDocument("pin").getString("version").getValue
        assert(version.startsWith(s"$g2."), s"the stored head names another generation than the second: $version")
        val renamed = head.clone()
        renamed.getDocument("head").getDocument("pin").put("version", new BsonString(s"$g1." + version.drop(g2.toString.length + 1)))
        put(MongoRetrieval.Staged, renamed)
        planted += "installation" -> row(MongoRetrieval.Staged, headKey).getDocument("head").getDocument("pin").getString("version").getValue.take(36)
        read("an installation of the first generation")
        put(MongoRetrieval.Staged, head)
        planted += "installation restored" -> (row(MongoRetrieval.Staged, headKey) == head)
        read("the installation restored")
      } catch { case e: Throwable => hookFailure = Some(e); throw e }
      val done = w.invoke("run")
      hookFailure.foreach { e => println(s"  the plant at Ready failed: $e"); e.printStackTrace(System.out) }
      println(s"  planted, read back: ${planted.map((l, v) => s"$l -> ${v.toString.take(160)}").mkString(" | ")}")
      println(s"  outcomes: ${outcomes.map(o => s"${o.label}: ${o.answer.fold(l => s"refused ${l._1} at ${l._2}", _ => "read clean")}").mkString(" | ")}")
      assertEquals(hookFailure.map(_.toString), None: Option[String])
      assertEquals(done.code, 0, done.text)
      w.decision()
      assertEquals(outcomes.map(_.label).toList, List("clean", "a description of the first revision", "the description restored", "a piece of the first revision", "the piece restored",
        "an installation of the first generation", "the installation restored"))
      assert(outcomes.forall(_.atReady), s"a target did not stand Reserved at Ready with the source Frozen: $outcomes")
      // The first revision's description and an installation naming the first generation are the installation's own mismatch; its piece is a link
      // the readback of the archive's pieces finds missing, before the index's pieces are read.
      assertEquals(outcomes.map(_.answer).toList, List(Right(()), Left((Refusal.ManifestMismatch, Some(Kind.IndexInstallation))), Right(()),
        Left((Refusal.MissingLink, Some(Kind.Piece))), Right(()), Left((Refusal.ManifestMismatch, Some(Kind.IndexInstallation))), Right(())))
      w.sanitized(done)

      // The first pin of the importer's refusal: a copy of a real sealed installation record, given a `previous`.
      val frozen = w.decision()._1.reservation.frozen
      def installations(view: ExportView): IO[Vector[Record]] = {
        def loop(after: Option[Cursor], found: Vector[Record]): IO[Vector[Record]] = view.page(Kind.IndexInstallation, after).flatMap { page =>
          val all = found ++ page.records
          page.next.fold(IO.pure(all))(next => IO.defer(loop(Some(next), all)))
        }
        loop(None, Vector.empty)
      }
      val installation = w.native(Some(frozen))(_.exporting(Bounds.Production)(installations)).collectFirst {
        case i: Record.IndexInstallation if i.id.namespace == MongoTransferSearchPiecesRows.namespace => i
      }.getOrElse(throw new AssertionError("the target exports no installation of the pieces namespace"))
      MongoTransferSearchPiecesRows.admissible(installation)
      val withPrevious = installation.copy(binding = installation.binding.map(_.copy(previous = Some(installation.id))))
      assertEquals(intercept[TransferFailure](MongoTransferSearchPiecesRows.admissible(withPrevious)).code, Refusal.UnrepresentableStaging)
    } }
  }
}
