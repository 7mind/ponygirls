package chronicle.storage.mongodb

import chronicle.{Fixtures as Product, *}
import chronicle.api.{ArchiveQuery, ArchiveSort, ClientEnvelope, ContentView, IngestReceipt, LoginRequest, Message, Operation, ReindexStatusResult, SearchFilter, SearchMode, SearchQuery, SearchResult, SortDirection,
  SourceIdentity}
import chronicle.storage.transfer.*
import chronicle.storage.transfer.TransferPairSupport
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.util.UUID
import ponygirls.mongodb.{ServerSuite, TestDatabase}
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*
import scala.util.Using

/** What the classes of this file share: an owner's published sessions whose index REBUILD was requested in place and not yet worked when the archive
  * is frozen, written through the PostgreSQL product's own doors (`PostgresArchive.ingest`, the in-process worker `Worker.once` with a scripted
  * annotator and a keyword embedder, `PostgresOwnerReindex.preview` then `apply`), beside a second owner whose published session has NO rebuild (the
  * control). The rebuild renews the job row of every head of its owner under a new run, a later fence and the state Queued; the installed publication
  * still names the run that made it. History R has two installed sessions of the rebuilt owner; history O has one installed and one whose index was
  * OMITTED by a claimed run before the rebuild (a count limit of zero, as the publication rehearsal's lives history arranges an omission). The real,
  * unsliced `migrate-store` command moves each to an owned MongoDB (`Republished.Run`), served afterwards by the dark selected launcher. No secret is printed. */
private[mongodb] object Rebuilt extends munit.Assertions {
  import Rehearsed.{Answer, Obs}
  import Republished.{Found, Run}

  def loadavg: String = Republished.loadavg
  def timed[A](name: String)(body: => A): A = {
    val before = loadavg; val started = System.nanoTime()
    try body finally println(f"rebuilt session PostgreSQL+MongoDB case '$name' completed in ${(System.nanoTime() - started) / 1e9}%.1f s, load $before -> $loadavg")
  }
  private val private0700 = PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------"))
  val rebuilder = "a"
  val bystander = "b"
  val owners: List[String] = List(rebuilder, bystander)

  // ---- the histories ---------------------------------------------------------------------------------------------------------

  private def msg(id: String, position: Int, text: String): Message = PublicationFixtures.message(id, position, text)
  private val firstText = List(msg("n0-alpha", 0, "harbor alpha finding"), msg("n1-beta", 1, "meadow beta finding"), msg("n2-delta", 2, "lantern delta finding"))
  private val secondText = List(msg("n0-gamma", 0, "quartz gamma finding"))
  private val controlText = List(msg("n0-omega", 0, "cobalt omega finding"))
  /** The revision that the import's own doors add to the first session after the import. */
  val appended: List[Message] = firstText :+ msg("n3-sigma", 3, "jasper sigma finding")
  val appendedWords: List[String] = List("sigma", "jasper")

  /** A session of the history: its owner, its words, the source it was ingested from and the generation that its owner's worker published. */
  final case class Sess(name: String, owner: String, id: UUID, source: SourceIdentity, words: List[String], generation: UUID)
  /** `omitted`: the name of the session whose index the claimed run omitted; `request`: the rebuild's request id. */
  final case class Hist(label: String, sessions: Vector[Sess], omitted: Option[String], request: UUID) {
    def named(name: String): Sess = sessions.find(_.name == name).getOrElse(fail(s"no session $name"))
    def of(owner: String): Vector[Sess] = sessions.filter(_.owner == owner)
    /** The sessions whose job the rebuild renewed: every head of the rebuilding owner. */
    def renewed: Vector[Sess] = of(rebuilder)
    def installedBefore: Set[String] = sessions.map(_.name).toSet -- omitted
    /** What PostgreSQL's semantic query finds while the rebuild is pending: as it answered at the freeze (printed), the rebuilt owner's sessions are not
      * found by it, the control's is. */
    def semanticBefore: Set[String] = of(bystander).map(_.name).toSet
  }

  private def sourceOf(producer: String): SourceIdentity = PublicationFixtures.request(Nil).source.copy(producerSessionId = producer)

  def inWorld[A](mongo: TestDatabase)(use: Run => A): A =
    TransferPairSupport.postgres { base =>
      val config = base.copy(indexingPolicy = base.indexingPolicy.copy(defaultEnabled = true))
      TransferPairSupport.started(config) { db =>
        val parent = Files.createDirectories(TransferCommandTestInputs.path.resolve("im1").resolve("scratch"))
        val dir = Files.createTempDirectory(parent, "rebuilt-", private0700)
        try use(new Run(mongo, config, db, dir))
        finally Using.resource(Files.walk(dir))(_.sorted(java.util.Comparator.reverseOrder[Path]()).iterator().asScala.toVector).foreach(Files.delete)
      }
    }

  /** The three sessions, each published by one run of the worker; the second of the rebuilding owner by a run that a count limit of zero refuses its
    * index where `omit` says so; then the owner's rebuild, requested in place and not worked. */
  def write(w: Run, omit: Boolean): Hist = {
    val pg = new PostgresArchive(w.db, w.config)
    val omitting = new PostgresArchive(w.db, w.config) { override protected def piecesCountLimit: Int = 0 }
    val normal = Republished.worker(pg, w.config, Republished.keywords)
    val refusing = Republished.worker(omitting, w.config, Republished.keywords)
    def publish(name: String, owner: String, messages: List[Message], words: List[String], by: Worker): Sess = {
      val source = sourceOf(s"rebuilt-$name")
      val receipt: IngestReceipt = pg.ingest(owner, PublicationFixtures.request(messages, Some(source), 0))
      Republished.publishOne(by)
      val generation = pg.session(owner, receipt.sessionId).view.generationId.getOrElse(fail(s"$name has no generation"))
      Sess(name, owner, receipt.sessionId, source, words, generation)
    }
    val first = publish("first", rebuilder, firstText, List("alpha", "meadow", "delta"), normal)
    val second = publish("second", rebuilder, secondText, List("gamma", "quartz"), if (omit) refusing else normal)
    val control = publish("control", bystander, controlText, List("omega", "cobalt"), normal)
    // The product's door: the owner's session applies the rebuild, which commits the jobs, the cohort and the operation's receipt together.
    val auth = new Auth(w.db, w.config)
    val actor = auth.browser(Product.signIn(auth, LoginRequest(rebuilder, "synthetic"))._2)
    val plan = auth.previewOwnerReindex(actor)
    val request = UUID.randomUUID()
    val applied = auth.mutate(actor, ClientEnvelope(request, Operation.ApplyOwnerReindex(plan.targetProfile, plan.selectionHash, true)))
    println(s"  the owner's rebuild, applied through Auth.mutate: $applied")
    Hist(if (omit) "O" else "R", Vector(first, second, control), Option.when(omit)("second"), request)
  }

  // ---- the values that decide the importer's admission ------------------------------------------------------------------------

  final case class JobValues(job: UUID, revision: Int, profile: String, state: String, run: UUID, fence: Long, attempts: Int, generation: Option[UUID], generationRun: Option[UUID],
      generationRevision: Option[Int], generationProfile: Option[String])
  final case class AttemptValues(candidate: UUID, attempt: Int, kind: String, job: Option[UUID], run: Option[UUID], fence: Option[Long], state: String)

  def jobsOf(w: Run, id: UUID): Vector[JobValues] = w.db.transaction { c =>
    Sql.rows(c, "SELECT j.id,j.revision,j.profile,j.state,j.run_id,j.fence,j.attempts,g.id,g.run_id,g.revision,g.profile FROM ch_jobs j JOIN ch_sources s ON s.id=j.session_id " +
      "LEFT JOIN ch_generations g ON g.id=s.published WHERE j.session_id=? ORDER BY j.revision,j.id", id) { r =>
      JobValues(r.getObject(1, classOf[UUID]), r.getInt(2), r.getString(3), r.getString(4), r.getObject(5, classOf[UUID]), r.getLong(6), r.getInt(7),
        Option(r.getObject(8, classOf[UUID])), Option(r.getObject(9, classOf[UUID])), Option(r.getObject(10)).map(_ => r.getInt(10)), Option(r.getString(11)))
    }.toVector
  }
  def attemptsOf(w: Run, id: UUID): Vector[AttemptValues] = w.db.transaction { c =>
    Sql.rows(c, "SELECT candidate,attempt,binding_kind,job_id,run_id,fence,state FROM ch_pieces_preparation WHERE session_id=? ORDER BY candidate,attempt", id) { r =>
      AttemptValues(r.getObject(1, classOf[UUID]), r.getInt(2), r.getString(3), Option(r.getObject(4, classOf[UUID])), Option(r.getObject(5, classOf[UUID])),
        Option(r.getObject(6, classOf[java.lang.Long])).map(_.longValue), r.getString(7))
    }.toVector
  }
  /** What PostgreSQL holds at the freeze, session by session: the job rows, the published generation's run and the attempts of the pieces journal. */
  def printValues(w: Run, h: Hist): Unit = h.sessions.foreach { s =>
    println(s"  VALUES ${h.label} session ${s.name} (owner ${s.owner}) id ${s.id}")
    val attempts = attemptsOf(w, s.id)
    jobsOf(w, s.id).foreach { j =>
      println(s"    job ${j.job} revision ${j.revision} profile ${j.profile} state ${j.state} run ${j.run} fence ${j.fence} attempts ${j.attempts}")
      println(s"    published generation ${j.generation.getOrElse("none")} revision ${j.generationRevision.getOrElse("-")} profile ${j.generationProfile.getOrElse("-")} run ${j.generationRun.getOrElse("none")}")
      attempts.filter(a => j.generation.contains(a.candidate)).foreach { a =>
        println(s"    attempt ${a.attempt} of the generation: origin ${a.kind} job ${a.job.getOrElse("-")} run ${a.run.getOrElse("-")} fence ${a.fence.getOrElse("-")} state ${a.state}")
        println(s"    the importer's conditions (runBinding): generation run == binding run ${j.generationRun == a.run}; job id == binding job ${a.job.contains(j.job)}; " +
          s"JOB RUN == BINDING RUN ${a.run.contains(j.run)}; job revision == generation revision ${j.generationRevision.contains(j.revision)}; job profile == generation profile ${j.generationProfile.contains(j.profile)}; " +
          s"job fence ${j.fence} against binding fence ${a.fence.getOrElse(-1L)}")
      }
    }
  }

  // ---- what a search door, the Archive and the detail answer ---------------------------------------------------------------------

  private val east = List(1.0, 0.0, 0.0)
  private val unfiltered = SearchFilter(None, None, None, None, Nil)
  private def lexical(word: String): SearchQuery = SearchQuery(word, SearchMode.Lexical, unfiltered, 10, 0)
  private val semantic: SearchQuery = SearchQuery("", SearchMode.Semantic, unfiltered, 10, 0)
  private def foundIn(result: SearchResult): List[Found] = result.hits.map(h => Found(h.session.id, h.chunks.map(_.id)))
  private type Row = (UUID, Int, Option[Int], Option[ContentView], Option[ContentView])
  private def archived(door: ArchiveIndex, reader: String, word: String): List[Row] = {
    val q = ArchiveQuery(s"mode:lexical $word", ArchiveSort.LastTimestamp, SortDirection.Desc, None, ArchiveSearchPolicy.maximumPageSize, true)
    door.browse(reader, q, ArchiveExpression.parse(q.expression), Nil).rows.map(r => (r.head.id, r.head.revision, r.head.indexedRevision, r.publishedView, r.matchedView))
  }

  /** Every observation of the doors: each word of each session by its owner (shared search and the Archive's table) and by the other owner, the semantic
    * query of each owner, and each session's detail and messages. */
  def observe(search: SearchIndex, archive: ArchiveIndex, reads: SessionArchive & SessionReads, sessions: Vector[Sess]): Obs = {
    val out = Vector.newBuilder[(String, Answer)]
    def put(label: String)(work: => Any): Unit = out += label -> Rehearsed.ans(work)
    sessions.foreach { s =>
      s.words.foreach { word =>
        owners.foreach { reader =>
          put(s"search '$word' as $reader")(foundIn(search.search(reader, lexical(word), None)))
          put(s"archive '$word' as $reader")(archived(archive, reader, word))
        }
      }
      put(s"session ${s.name}")(reads.session(s.owner, s.id))
      put(s"messages of ${s.name}")(reads.messages(s.owner, s.id, 0, 1000, Some(reads.session(s.owner, s.id).view)))
    }
    owners.foreach(o => put(s"semantic as $o")(foundIn(search.search(o, semantic, Some(east))).map(_.session)))
    out.result()
  }
  private def found(obs: Obs, label: String): List[UUID] = Rehearsed.get(obs, label) match {
    case Right(list: List[?]) => list.collect {
      case f: Found => f.session
      case row: Tuple5[?, ?, ?, ?, ?] => row._1.asInstanceOf[UUID]
    }
    case other => fail(s"[$label] is not a list of hits: $other")
  }
  /** The observation says what the history says: the words of the sessions named by `present` are found by their owner and by nobody else, in the shared
    * search and in the Archive's table; the words of every other session are found by nobody; the semantic query of each owner finds the owner's present
    * sessions and no other. */
  def expect(obs: Obs, sessions: Vector[Sess], present: Set[String], semanticOf: Set[String], what: String): Unit = {
    sessions.foreach { s =>
      s.words.foreach { word =>
        owners.foreach { reader =>
          val want = if (reader == s.owner && present.contains(s.name)) List(s.id) else List.empty[UUID]
          assertEquals(found(obs, s"search '$word' as $reader"), want, s"$what: shared search '$word' as $reader")
          assertEquals(found(obs, s"archive '$word' as $reader"), want, s"$what: the Archive's table by '$word' as $reader")
        }
      }
    }
    owners.foreach { o =>
      assertEquals(found(obs, s"semantic as $o").toSet, sessions.filter(s => s.owner == o && semanticOf.contains(s.name)).map(_.id).toSet, s"$what: the semantic query of $o")
    }
  }

  // ---- the worker of the served import ---------------------------------------------------------------------------------------

  /** The import's own worker works every job it can take, each by its own `once`; the number of jobs it took. */
  def drain(w: Worker): Int = {
    var taken = 0
    while (Republished.run(w.once)) taken += 1
    taken
  }
  def tuple(s: ReindexStatusResult): (Long, Long, Long, Long, Long) = (s.total, s.complete, s.superseded, s.failed, s.pending)
}

/** Two histories of an owner's published sessions whose rebuild was requested in place and not worked, each moved by the real command to Complete.
  * The values that decide the importer's admission are printed first (the job row's run against the installed generation's, the attempts' origins).
  * The import is served by the dark selected launcher: before any work the shared search, the Archive's table, the details and the rebuild's status
  * answer as PostgreSQL's did, and the strict verbs find nothing; then the import's own worker works the renewed jobs, the cohort completes, every session
  * is found by its words and by nothing it replaced, and the control owner's session is untouched; the store is released and served again, read and
  * written through the second handle (one more ingest and publication), and served once more. */
final class PostgresToMongoRebuiltSessionTest extends ServerSuite {
  // PROVISIONAL (ruling F, 15 Dec): replaced by the coordinator at the merge from the measured time.
  override val munitTimeout: Duration = 15.minutes
  import Rebuilt.*
  import Rehearsed.{Sections, sameObs}
  import Republished.{generations, ingest, publishOne, serve, storedLineage, verbsClean, worker, keywords}

  private def rehearse(mongo: TestDatabase, omit: Boolean): Unit = timed(if (omit) "O: an omitted session beside an installed one, rebuild requested" else "R: two installed sessions, rebuild requested") {
    inWorld(mongo) { w =>
      val sections = new Sections
      val h = write(w, omit)
      val all = h.sessions.map(_.name).toSet
      val pg = new PostgresArchive(w.db, w.config)
      printValues(w, h)
      sections("the history is the one meant: the rebuilt owner's jobs were renewed under a new run, the control's job still carries the publishing run") {
        h.renewed.foreach { s =>
          val jobs = jobsOf(w, s.id)
          assertEquals(jobs.size, 1, s"${s.name}: the jobs of the session")
          assertEquals(jobs.head.state, "Queued", s"${s.name}: the renewed job's state")
          assertEquals(jobs.head.generation, Some(s.generation), s"${s.name}: the installed generation is the published one")
          assertNotEquals(Some(jobs.head.run), jobs.head.generationRun, s"${s.name}: the job's run differs from the generation's")
        }
        h.of(bystander).foreach { s =>
          val job = jobsOf(w, s.id).head
          assertEquals(job.state, "Complete", s"${s.name}: the control's job state")
          assertEquals(Some(job.run), job.generationRun, s"${s.name}: the control's job carries the publishing run")
        }
      }
      val settings = SearchDoor.SharedIndex(ManifestSearchAdapter.contractDeadline, SearchDoor.Scan.Exact)
      val clock = ManifestSearchAdapter.clock
      val pgSearch = new PostgresManifestSearch(pg, settings, clock)
      val pgArchive: ArchiveIndex = new ManifestArchiveDoor(ManifestArchiveRanks.postgres(pg, w.config.indexingPolicy, settings, clock),
        new PostgresArchiveIndex(w.db, pg, w.config).producerSessions)
      val baseline = observe(pgSearch, pgArchive, pg, h.sessions)
      val statusBefore = new PostgresOwnerReindex(w.db).status(rebuilder, h.request)
      println(s"  PostgreSQL's status of the rebuild at the freeze: $statusBefore")
      sections("the source answers as the history says: every installed session is found, an omitted one is not")(expect(baseline, h.sessions, h.installedBefore, h.semanticBefore, "PostgreSQL"))
      sections("the rebuild is pending for every head of its owner")(assertEquals(tuple(statusBefore), (2L, 0L, 0L, 0L, 2L)))

      // The command itself, to Complete.
      val done = w.invoke("run")
      println(s"  command exit ${done.code}; refusal code ${done.refusal} kind ${done.kind} phase ${done.phase}")
      if (done.code != 0) println(done.err.filterNot(_.contains("phase=Copy(")).map("    | " + _).mkString("\n"))
      assertEquals(done.code, 0, done.text)
      val (retirement, _) = w.decision()
      println(s"  the command moved the archive to Complete: ${w.observed.manifest.map(_.kinds.filter(_.count > 0).map(k => s"${k.kind}=${k.count}").mkString(", ")).getOrElse("no manifest observed")}")
      w.sanitized(done)
      println(s"  import units: ${w.measure()}")
      assertEquals(retirement.reservation.frozen.request.id, w.id)

      // The first serving, before any work: PostgreSQL's answers.
      serve(w, w.config) { s =>
        val obs = observe(s.search, s.archive, s.doors.archive, h.sessions)
        sections("first serving: the shared search, the Archive's table, the details and the messages answer as PostgreSQL's did")(sameObs("first serving", baseline, obs))
        sections("first serving: the words")(expect(obs, h.sessions, h.installedBefore, h.semanticBefore, "the import"))
        sections("first serving: the rebuild's status is PostgreSQL's")(assertEquals(s.doors.reindex.status(rebuilder, h.request), statusBefore))
        sections("first serving: the installed generations are the published ones") {
          h.sessions.foreach(x => assertEquals(s.doors.archive.session(x.owner, x.id).view.generationId, Some(x.generation), s"${x.name}"))
        }
      }
      sections("the strict verbs on the installed import find nothing")(verbsClean(w, w.config, "after the import"))

      // The second serving: the import's own worker works the renewed jobs.
      var worked: Rehearsed.Obs = Vector.empty
      val rebuiltGenerations = scala.collection.mutable.Map.empty[String, UUID]
      serve(w, w.config) { s =>
        val x = s.doors
        val wk = worker(x.archive, w.config, keywords)
        var took = -1
        sections("second serving: the import's worker works the renewed jobs and nothing else") { took = drain(wk) }
        println(s"  the import's worker took $took jobs")
        sections("second serving: it took one job for each head of the rebuilt owner")(assertEquals(took, h.renewed.size))
        sections("second serving: the rebuild's cohort completes") {
          assertEquals(tuple(x.reindex.status(rebuilder, h.request)), (2L, 2L, 0L, 0L, 0L))
          assert(x.reindex.completed(rebuilder), "the owner's latest cohort is not complete")
        }
        worked = observe(s.search, s.archive, x.archive, h.sessions)
        sections("second serving: after the work every session is found by its words, by its owner alone")(expect(worked, h.sessions, all, all, "after the worker"))
        sections("second serving: a rebuilt session is published again and its old generation is retired; the control's is untouched") {
          val docs = generations(w.mongo)
          h.sessions.foreach { y =>
            val now = x.archive.session(y.owner, y.id).view.generationId.getOrElse(fail(s"${y.name} has no generation"))
            if (y.owner == rebuilder) {
              assertNotEquals(now, y.generation, s"${y.name}: the rebuild did not publish again")
              assert(docs.contains(now), s"${y.name}: the import holds no document of the new generation")
              assertEquals(docs.get(y.generation).map(d => storedLineage(d)._1), Some(true), s"${y.name}: the replaced generation is not retired")
              assertEquals(docs.get(now).map(d => storedLineage(d)._1), Some(false), s"${y.name}: the new generation is retired")
              rebuiltGenerations(y.name) = now
            } else {
              assertEquals(now, y.generation, s"${y.name}: the control's generation changed")
              assertEquals(docs.get(now).map(d => storedLineage(d)._1), Some(false), s"${y.name}: the control's generation is retired")
            }
          }
        }
        sections("second serving: no job is left to work")(assertEquals(drain(wk), 0))
      }
      sections("the strict verbs find nothing after the work")(verbsClean(w, w.config, "after the rebuild's work"))

      // The third serving: the second handle of a released store, read, then written: one more ingest and publication.
      var third: Rehearsed.Obs = Vector.empty
      val extended = h.sessions.map(s => if (s.name == "first") s.copy(words = s.words ++ appendedWords) else s)
      serve(w, w.config) { s =>
        val x = s.doors
        val reread = observe(s.search, s.archive, x.archive, h.sessions)
        sections("third serving: the reads answer what the worker's serving did")(sameObs("after a restart", worked, reread))
        sections("third serving: the rebuild's status stays complete")(assertEquals(tuple(x.reindex.status(rebuilder, h.request)), (2L, 2L, 0L, 0L, 0L)))
        val first = h.named("first")
        val wk = worker(x.archive, w.config, keywords)
        sections("third serving: one more revision is ingested and published through the second handle and installs") {
          ingest(x.archive, appended, Nil, Some(first.source), 1)
          publishOne(wk)
          val now = x.archive.session(first.owner, first.id)
          assertEquals(now.indexedRevision, Some(2))
          assertEquals(now.view.generationId.map(_ != rebuiltGenerations("first")), Some(true))
        }
        third = observe(s.search, s.archive, x.archive, extended)
        sections("third serving: the new words are found, the others as before")(expect(third, extended, all, all, "after one more revision"))
      }
      sections("the strict verbs find nothing after one more revision")(verbsClean(w, w.config, "after one more revision"))
      serve(w, w.config) { s =>
        val obs = observe(s.search, s.archive, s.doors.archive, extended)
        sections("fourth serving: the reads answer what the third serving's did")(sameObs("after a second restart", third, obs))
      }
      sections.done()
    }
  }

  database.test("R: an owner's two installed sessions with a rebuild requested in place, and a control owner's session")(mongo => rehearse(mongo, omit = false))
  database.test("O: the same with one session whose index a claimed run omitted before the rebuild")(mongo => rehearse(mongo, omit = true))
}
