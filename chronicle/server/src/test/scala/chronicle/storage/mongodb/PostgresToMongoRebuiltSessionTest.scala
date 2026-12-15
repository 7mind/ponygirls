package chronicle.storage.mongodb

import chronicle.{Fixtures as Product, PiecesPreparationJournal as J, *}
import chronicle.api.{ArchiveQuery, ArchiveSort, ClientEnvelope, ContentView, IngestReceipt, JobState, LoginRequest, Message, Operation, ReindexStatusResult, SearchFilter, SearchMode, SearchQuery, SearchResult, SortDirection,
  SourceIdentity}
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.{Bounds, Kind}
import chronicle.storage.transfer.TransferPairSupport
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.util.UUID
import org.bson.BsonDocument
import ponygirls.mongodb.{ServerSuite, TestDatabase}
import scala.collection.mutable.ListBuffer
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*
import scala.util.Using

/** What the classes of this file share: an owner's published sessions whose index REBUILD was requested in place and not yet worked when the archive
  * is frozen, written through the PostgreSQL product's own doors (`PostgresArchive.ingest`, the in-process worker `Worker.once` with a scripted
  * annotator and a keyword embedder, the rebuild through `Auth.previewOwnerReindex` and `Auth.mutate`, which commits the operation's receipt with the
  * jobs and the cohort), beside a second owner whose published session has NO rebuild (the
  * control). The rebuild renews the job row of every head of its owner under a new run, a later fence and the state Queued; the installed publication
  * still names the run that made it. History R has two installed sessions of the rebuilt owner; in history O the rebuilt owner has ONE session, whose
  * index was OMITTED by a claimed run before the rebuild (a count limit of zero, as the publication rehearsal's lives history arranges an omission). The real,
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
  /** The words that the one more revision, which the import's own doors add after the import, brings. */
  val appendedWords: List[String] = List("sigma", "jasper")

  /** A session of the history: its owner, its messages and words, the source it was ingested from and the generation that its owner's worker published. */
  final case class Sess(name: String, owner: String, id: UUID, source: SourceIdentity, messages: List[Message], words: List[String], generation: UUID) {
    /** The messages of the revision that follows. */
    def next: List[Message] = messages :+ msg(s"n${messages.size}-sigma", messages.size, "jasper sigma finding")
  }
  /** `omitted`: the name of the session whose index the claimed run omitted; `request`: the rebuild's request id. */
  final case class Hist(label: String, sessions: Vector[Sess], omitted: Option[String], request: UUID) {
    def named(name: String): Sess = sessions.find(_.name == name).getOrElse(fail(s"no session $name"))
    def of(owner: String): Vector[Sess] = sessions.filter(_.owner == owner)
    /** The sessions whose job the rebuild renewed: every head of the rebuilding owner. */
    def renewed: Vector[Sess] = of(rebuilder)
    def all: Set[String] = sessions.map(_.name).toSet
    def installedBefore: Set[String] = all -- omitted
    /** The history with the words that one more revision of `session` brings. */
    def extended(session: Sess): Vector[Sess] = sessions.map(s => if (s.name == session.name) s.copy(words = s.words ++ appendedWords) else s)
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

  /** The sessions of a history, each published by one run of a worker, then the owner's rebuild, requested in place through the product's door and not
    * worked. History R: two installed sessions of the rebuilding owner and the control owner's. History O: the rebuilding owner's one session is the one
    * whose index a claimed run omitted (`refusing` is the worker of an archive whose count limit of zero refuses every index), and the control's. */
  def history(archive: SessionArchive & SessionReads, auth: Auth, actor: Identity, normal: Worker, refusing: Worker, omit: Boolean): Hist = {
    def publish(name: String, owner: String, messages: List[Message], words: List[String], by: Worker): Sess = {
      val source = sourceOf(s"rebuilt-$name")
      val receipt: IngestReceipt = archive.ingest(owner, PublicationFixtures.request(messages, Some(source), 0))
      Republished.publishOne(by)
      val generation = archive.session(owner, receipt.sessionId).view.generationId.getOrElse(fail(s"$name has no generation"))
      Sess(name, owner, receipt.sessionId, source, messages, words, generation)
    }
    val rebuilt =
      if (omit) Vector(publish("second", rebuilder, secondText, List("gamma", "quartz"), refusing))
      else Vector(publish("first", rebuilder, firstText, List("alpha", "meadow", "delta"), normal), publish("second", rebuilder, secondText, List("gamma", "quartz"), normal))
    val control = publish("control", bystander, controlText, List("omega", "cobalt"), normal)
    // The product's door: the owner's session applies the rebuild, which commits the jobs, the cohort and the operation's receipt together.
    val plan = auth.previewOwnerReindex(actor)
    val request = UUID.randomUUID()
    val applied = auth.mutate(actor, ClientEnvelope(request, Operation.ApplyOwnerReindex(plan.targetProfile, plan.selectionHash, true)))
    println(s"  the owner's rebuild, applied through Auth.mutate: $applied")
    Hist(if (omit) "O" else "R", rebuilt :+ control, Option.when(omit)("second"), request)
  }
  /** The history written through PostgreSQL's own doors. */
  def write(w: Run, omit: Boolean): Hist = {
    val pg = new PostgresArchive(w.db, w.config)
    val omitting = new PostgresArchive(w.db, w.config) { override protected def piecesCountLimit: Int = 0 }
    val auth = new Auth(w.db, w.config)
    history(pg, auth, auth.browser(Product.signIn(auth, LoginRequest(rebuilder, "synthetic"))._2), Republished.worker(pg, w.config, Republished.keywords), Republished.worker(omitting, w.config, Republished.keywords), omit)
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
    * search and in the Archive's table; the words of every other session are found by nobody. The semantic query is observed and compared with
    * PostgreSQL's answer (`sameObs`) and its answers are printed; no hit is asserted for it, because what the scripted embedder's vectors find is not what
    * this history is about. */
  def expect(obs: Obs, sessions: Vector[Sess], present: Set[String], what: String): Unit = {
    sessions.foreach { s =>
      s.words.foreach { word =>
        owners.foreach { reader =>
          val want = if (reader == s.owner && present.contains(s.name)) List(s.id) else List.empty[UUID]
          assertEquals(found(obs, s"search '$word' as $reader"), want, s"$what: shared search '$word' as $reader")
          assertEquals(found(obs, s"archive '$word' as $reader"), want, s"$what: the Archive's table by '$word' as $reader")
        }
      }
    }
  }

  /** The strict verbs on the installed import, before any work. For a history without an omitted session they find nothing. Where a claimed run omitted a
    * session's index, the verbs say so and say nothing else: `search-verify` counts it (not-indexable-count=1), `search-verify-held` names that publication
    * as an ordinary omission by count and the others as installed, and `search-fill` answers that nothing is left to fill. */
  def verbsAfterImport(w: Run, h: Hist): Unit = h.omitted match {
    case None => Republished.verbsClean(w, w.config, "after the import")
    case Some(name) =>
      val omitted = h.named(name)
      val answers = Republished.verbs(w, w.config).map(v => v._1 -> v).toMap
      answers.values.foreach(v => println(s"  after the import: ${v._1} answered ${v._2}: ${v._3.mkString(" | ").take(700)}"))
      val (verify, held, fill) = (answers("search-verify"), answers("search-verify-held"), answers("search-fill"))
      assertEquals(fill._2, true, s"search-fill: ${fill._3}")
      assert(verify._2 && verify._3.exists(_.contains("not-indexable-count=1")), s"search-verify: ${verify._3}")
      assertEquals(held._2, false, "search-verify-held answers that it found something")
      val omissions = held._3.filter(_.contains("OrdinaryOmission"))
      assertEquals(omissions.size, 1, s"search-verify-held: ${held._3}")
      assert(omissions.head.contains("OrdinaryOmission(Count)") && omissions.head.contains(s"session=${omitted.id}"), s"search-verify-held: ${omissions.head}")
      assert(held._3.filterNot(_.contains("OrdinaryOmission")).forall(_.contains("OrdinaryInstalled")), s"search-verify-held: ${held._3}")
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

/** Two histories of an owner's published sessions whose rebuild was requested in place and not worked (R: two installed sessions; O: one whose index a
  * claimed run omitted), each beside a control owner's published session, each moved by the real command to Complete.
  * The values that decide the importer's admission are printed first (the job row's run against the installed generation's, the attempts' origins).
  * The import is served by the dark selected launcher: before any work the shared search, the Archive's table, the details and the rebuild's status
  * answer as PostgreSQL's did, and the strict verbs find nothing; then the import's own worker works the renewed jobs, the cohort completes, every session
  * is found by its words and by nothing it replaced, and the control owner's session is untouched; the store is released and served again, read and
  * written through the second handle (one more ingest and publication), and served once more. */
final class PostgresToMongoRebuiltSessionTest extends ServerSuite {
  // Measured on 15 Dec 2026, largest completed case time: 117.9 s (host load 22 to 44). The limit is three times the largest, rounded up to 15 s.
  override val munitTimeout: Duration = 360.seconds
  import Rebuilt.*
  import Rehearsed.{Sections, sameObs}
  import Republished.{generations, ingest, publishOne, serve, storedLineage, verbsClean, worker, keywords}

  private def rehearse(mongo: TestDatabase, omit: Boolean): Unit = timed(if (omit) "O: an omitted session, rebuild requested" else "R: two installed sessions, rebuild requested") {
    inWorld(mongo) { w =>
      val sections = new Sections
      val h = write(w, omit)
      val rebuilt = h.renewed.size.toLong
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
      owners.foreach(o => println(s"  PostgreSQL's semantic answer for $o at the freeze: ${Rehearsed.get(baseline, s"semantic as $o")}"))
      sections("the source answers as the history says: an installed session is found by its words, an omitted one is not")(expect(baseline, h.sessions, h.installedBefore, "PostgreSQL"))
      sections("the rebuild is pending for every head of its owner")(assertEquals(tuple(statusBefore), (rebuilt, 0L, 0L, 0L, rebuilt)))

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
        sections("first serving: the words")(expect(obs, h.sessions, h.installedBefore, "the import"))
        sections("first serving: the rebuild's status is PostgreSQL's")(assertEquals(s.doors.reindex.status(rebuilder, h.request), statusBefore))
        sections("first serving: the installed generations are the published ones") {
          h.sessions.foreach(x => assertEquals(s.doors.archive.session(x.owner, x.id).view.generationId, Some(x.generation), s"${x.name}"))
        }
      }
      sections("the strict verbs on the installed import find nothing (or only the omitted session)")(verbsAfterImport(w, h))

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
          assertEquals(tuple(x.reindex.status(rebuilder, h.request)), (rebuilt, rebuilt, 0L, 0L, 0L))
          assert(x.reindex.completed(rebuilder), "the owner's latest cohort is not complete")
        }
        worked = observe(s.search, s.archive, x.archive, h.sessions)
        sections("second serving: after the work every session is found by its words, by its owner alone")(expect(worked, h.sessions, h.all, "after the worker"))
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
      val grown = h.renewed.head
      val extended = h.extended(grown)
      serve(w, w.config) { s =>
        val x = s.doors
        val reread = observe(s.search, s.archive, x.archive, h.sessions)
        sections("third serving: the reads answer what the worker's serving did")(sameObs("after a restart", worked, reread))
        sections("third serving: the rebuild's status stays complete")(assertEquals(tuple(x.reindex.status(rebuilder, h.request)), (rebuilt, rebuilt, 0L, 0L, 0L)))
        val wk = worker(x.archive, w.config, keywords)
        sections("third serving: one more revision is ingested and published through the second handle and installs") {
          ingest(x.archive, grown.next, Nil, Some(grown.source), 1)
          publishOne(wk)
          val now = x.archive.session(grown.owner, grown.id)
          assertEquals(now.indexedRevision, Some(2))
          assertEquals(now.view.generationId.map(_ != rebuiltGenerations(grown.name)), Some(true))
        }
        third = observe(s.search, s.archive, x.archive, extended)
        sections("third serving: the new words are found, the others as before")(expect(third, extended, h.all, "after one more revision"))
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

/** What the proof still refuses on an import of a published session whose rebuild is pending, planted one at a time. A. In the TARGET's stored form, when
  * the import of history R stands at Ready (typed documents of the store's own writers, each read back with the fixture's own client before the readback
  * is called): the installed attempt's origin given a fence that is not earlier than the renewed job's, given the renewed job's run instead of the run
  * that published, naming a job of another revision (the named job's stored revision); and, on the control owner, its job no longer Complete under the
  * same run. Each is refused by the importer's own readback by code before anything is verified, the source stays Frozen, nothing is retired; the
  * restored rows verify. B. In the SOURCE, before the freeze (typed statements, read back): a renewed job whose fence is not later than the publication's,
  * a renewed job that is Complete under another run, and the same fence for an omitted session's job. Each is refused by the importer's validation of the
  * staged rows (code and phase), with the source Frozen and the target not Complete. */
final class PostgresToMongoRebuiltProofTest extends ServerSuite {
  // Measured on 15 Dec 2026, largest completed case time: 121.9 s (host load 22 to 44). The limit is three times the largest, rounded up to 15 s.
  override val munitTimeout: Duration = 375.seconds
  import Rebuilt.*
  import Republished.{attemptOf, Run}

  private final case class Outcome(label: String, answer: Either[(Refusal, Option[Kind]), Unit], atReady: Boolean)

  database.test("a pending rebuild: a plant in the target's stored form is refused by code before anything is verified, the restored rows verify") { mongo =>
    timed("proof: plants at Ready") { inWorld(mongo) { w =>
      val h = write(w, omit = false)
      val first = h.named("first")
      val control = h.named("control")
      val renewedJob = jobsOf(w, first.id).head
      val controlJob = jobsOf(w, control.id).head
      printValues(w, h)
      val outcomes = ListBuffer.empty[Outcome]
      val planted = ListBuffer.empty[(String, Any)]
      @volatile var hookFailure = Option.empty[Throwable]
      w.observed.atReady = importer => try {
        val manifest = w.observed.manifest.getOrElse(throw new AssertionError("the importer saw no sealed manifest"))
        val store = w.mongo.store(ServerSuite.Limits)
        def read(label: String): Unit = {
          val answer: Either[(Refusal, Option[Kind]), Unit] =
            try Right(Republished.run(importer.exporting(Bounds.Production)(view => ReadbackWitness.scan(manifest, view, Bounds.Production).void)))
            catch { case e: TransferFailure => Left((e.code, e.kind)) }
          val standing = Republished.run(importer.standing(Some(w.id)))
          outcomes += Outcome(label, answer, standing match {
            case TargetStanding.Reserved(_, progress) => progress.phase == Phase.Ready && w.sourceNow().isInstanceOf[SourceStanding.Frozen]
            case _ => false
          })
        }
        def attempt(): J.Attempt = attemptOf(w.mongo, first.id, first.generation)
        def putAttempt(a: J.Attempt): Unit = store.write { unit => MongoPiecesJournalDocs.collection.in(unit).put(MongoPiecesJournalDocs.document(a)); () }
        def job(id: UUID): StoredJob = w.mongo.rows(JobDocs.collection.name).find(_.getString("_id").getValue == id.toString).map(JobDocs.job)
          .getOrElse(throw new AssertionError(s"the target holds no job $id"))
        def putJob(j: StoredJob): Unit = store.write { unit => JobDocs.put(unit, j); () }
        val original = attempt()
        val claimed = original.binding.origin match {
          case c: J.Origin.Claimed => c
          case other => throw new AssertionError(s"the imported attempt's origin is $other")
        }
        assertEquals((claimed.job, claimed.fence), (renewedJob.job, 1L), "the imported attempt's origin")
        assert(claimed.run != renewedJob.run && renewedJob.fence > claimed.fence, s"the history is not a renewed job: $claimed against $renewedJob")
        val originalJob = job(renewedJob.job)
        val originalControl = job(controlJob.job)
        def withOrigin(o: J.Origin): J.Attempt = original.copy(binding = original.binding.copy(origin = o))
        def plant(label: String, change: => Unit, stored: => Any, restore: => Unit, restored: => Boolean): Unit = {
          change
          planted += label -> stored
          read(label)
          restore
          planted += s"$label: restored" -> restored
          read(s"$label: restored")
        }
        read("clean")
        plant("an installed attempt whose origin has a fence that is not earlier than the renewed job's",
          putAttempt(withOrigin(claimed.copy(fence = renewedJob.fence))), attempt().binding.origin, putAttempt(original), attempt() == original)
        plant("an installed attempt whose origin has the renewed job's run, not the run that published",
          putAttempt(withOrigin(claimed.copy(run = renewedJob.run))), attempt().binding.origin, putAttempt(original), attempt() == original)
        plant("an installed attempt whose origin names another session's job",
          putAttempt(withOrigin(claimed.copy(job = controlJob.job))), attempt().binding.origin, putAttempt(original), attempt() == original)
        plant("an installed attempt that names a job of another revision",
          putJob(originalJob.copy(revision = originalJob.revision + 1)), job(renewedJob.job).revision, putJob(originalJob), job(renewedJob.job) == originalJob)
        plant("the control's job no longer Complete under the same run",
          putJob(originalControl.copy(state = JobState.Queued)), job(controlJob.job).state, putJob(originalControl), job(controlJob.job) == originalControl)
      } catch { case e: Throwable => hookFailure = Some(e); throw e }
      val done = w.invoke("run")
      hookFailure.foreach { e => println(s"  the plant at Ready failed: $e"); e.printStackTrace(System.out) }
      println(s"  planted, read back: ${planted.map((l, v) => s"$l -> ${v.toString.take(200)}").mkString(" | ")}")
      println(s"  outcomes: ${outcomes.map(o => s"${o.label}: ${o.answer.fold(l => s"refused ${l._1} at ${l._2}", _ => "read clean")}").mkString(" | ")}")
      assertEquals(hookFailure.map(_.toString), None: Option[String])
      assertEquals(done.code, 0, done.text)
      w.decision()
      assert(outcomes.forall(_.atReady), s"a target did not stand Reserved at Ready with the source Frozen: $outcomes")
      val clean: Either[(Refusal, Option[Kind]), Unit] = Right(())
      val installation: Either[(Refusal, Option[Kind]), Unit] = Left((Refusal.ManifestMismatch, Some(Kind.IndexInstallation)))
      val jobRecord: Either[(Refusal, Option[Kind]), Unit] = Left((Refusal.ManifestMismatch, Some(Kind.Job)))
      // The named job of another revision is found missing by the readback of the checkpoints, which is walked before the installation's.
      val checkpoint: Either[(Refusal, Option[Kind]), Unit] = Left((Refusal.MissingLink, Some(Kind.Checkpoint)))
      assertEquals(outcomes.map(_.answer).toList, List(clean, installation, clean, installation, clean, installation, clean, checkpoint, clean, jobRecord, clean))
      assert(planted.forall { case (l, v) => !l.endsWith("restored") || v == true }, s"a restoration was not read back: $planted")
      w.sanitized(done)
    } }
  }

  private def refusedAtLink(mongo: TestDatabase, omit: Boolean, label: String, kind: Kind)(plant: (Run, Hist) => Unit): Unit = timed(label) { inWorld(mongo) { w =>
    val h = write(w, omit)
    printValues(w, h)
    plant(w, h)
    val done = w.invoke("run")
    println(s"  command exit ${done.code}; refusal code ${done.refusal} kind ${done.kind} phase ${done.phase}")
    assertEquals((done.refusal, done.kind, done.phase), (Some("MissingLink"), Some(kind.toString), Some("Link")), done.text)
    val frozen = w.frozen()
    assert(!w.targetNow(Some(frozen)).standing.isInstanceOf[TargetStanding.Complete], "the target is Complete")
    w.sanitized(done)
  } }

  database.test("a renewed job whose fence is not later than the publication's is refused by the importer's validation") { mongo =>
    refusedAtLink(mongo, omit = false, "proof: a renewed job with a fence that is not later", Kind.IndexInstallation) { (w, h) =>
      val s = h.named("first")
      val attempt = attemptsOf(w, s.id).head
      val job = jobsOf(w, s.id).head
      w.db.transaction { c => Sql.exec(c, "UPDATE ch_jobs SET fence=? WHERE id=?", attempt.fence.get, job.job); () }
      assertEquals(jobsOf(w, s.id).head, job.copy(fence = attempt.fence.get), "the planted job, read back")
    }
  }
  database.test("a renewed job that is Complete under another run is refused by the importer's validation") { mongo =>
    refusedAtLink(mongo, omit = false, "proof: a renewed job that is Complete", Kind.IndexInstallation) { (w, h) =>
      val s = h.named("first")
      val job = jobsOf(w, s.id).head
      w.db.transaction { c => Sql.exec(c, "UPDATE ch_jobs SET state='Complete' WHERE id=?", job.job); () }
      assertEquals(jobsOf(w, s.id).head, job.copy(state = "Complete"), "the planted job, read back")
    }
  }
  database.test("an omitted session's renewed job with a fence that is not later is refused by the importer's validation") { mongo =>
    refusedAtLink(mongo, omit = true, "proof: an omitted session's renewed job with a fence that is not later", Kind.IndexOmission) { (w, h) =>
      val s = h.named("second")
      val attempt = attemptsOf(w, s.id).head
      val job = jobsOf(w, s.id).head
      w.db.transaction { c => Sql.exec(c, "UPDATE ch_jobs SET fence=? WHERE id=?", attempt.fence.get, job.job); () }
      assertEquals(jobsOf(w, s.id).head, job.copy(fence = attempt.fence.get), "the planted job, read back")
    }
  }
}

/** The stored rows that this history concerns, of the import and of a NATIVE MongoDB store after the same history written natively through its own doors
  * (the same publications, the owner's rebuild applied through the native `Auth.mutate`, nothing worked): the renewed job's document and the installed
  * attempt of a rebuilt session, field by field, generated identifiers told by role (S the session, G1 its generation, J the job, R1 the run that
  * published, R2 the run the rebuild gave the job). The values both stores hold are asserted; each leaf where the two differ is printed and asserted. */
final class PostgresToMongoRebuiltSeedTest extends ServerSuite {
  // Measured on 15 Dec 2026, largest completed case time: 122.8 s (host load 22 to 44). The limit is three times the largest, rounded up to 15 s.
  override val munitTimeout: Duration = 375.seconds
  import Rebuilt.*
  import Republished.{attemptOf, differing, flat, roles, serve, serveOn, worker, keywords}
  import Rehearsed.Sections

  private final case class Rows(job: BsonDocument, attempt: J.Attempt, attemptDoc: BsonDocument, roles: Map[String, String])
  private def rowsOf(db: TestDatabase, s: Sess): Rows = {
    val job = db.rows(JobDocs.collection.name).find(_.getString("source").getValue == s.id.toString).getOrElse(fail(s"${db.name} holds no job of the session"))
    val stored = JobDocs.job(job)
    val attempt = attemptOf(db, s.id, s.generation)
    val doc = db.rows(MongoPiecesJournalDocs.collection.name).find(d => MongoPiecesJournalDocs.attempt(d) == attempt).getOrElse(fail("the attempt's document"))
    val origin = attempt.binding.origin match {
      case c: J.Origin.Claimed => c
      case other => fail(s"the attempt's origin is $other")
    }
    Rows(job, attempt, doc, Map(s.id.toString -> "S", s.generation.toString -> "G1", stored.id.toString -> "J", origin.run.toString -> "R1", stored.run.toString -> "R2"))
  }

  database.test("the renewed job and the installed attempt of a rebuilt session are the native store's, by value, apart from what the rehearsals already name") { mongo =>
    timed("seed: R") { inWorld(mongo) { w =>
      val sections = new Sections
      val h = write(w, omit = false)
      val s = h.named("first")
      val source = jobsOf(w, s.id).head
      val sourceAttempt = attemptsOf(w, s.id).head
      w.migrate()
      serve(w, w.config) { _ => () }
      MongoFixture { f =>
        var twin = Option.empty[Hist]
        serveOn(w.dir, f.db, w.config) { n =>
          val wk = worker(n.doors.archive, w.config, keywords)
          twin = Some(history(n.doors.archive, n.doors.auth, AccountFixtures.session(n.doors.auth, rebuilder)._2, wk, wk, omit = false))
        }
        val native = twin.getOrElse(fail("the native history was not written"))
        val (imported, own) = (rowsOf(w.mongo, s), rowsOf(f.db, native.named("first")))
        def claim(r: Rows): J.Origin.Claimed = r.attempt.binding.origin match {
          case c: J.Origin.Claimed => c
          case other => fail(s"origin $other")
        }
        sections("each store: the job keeps its id and revision, has a new run and a later fence, is Queued and uncharged; the attempt names the old run") {
          Vector("import" -> imported, "native" -> own).foreach { (name, rows) =>
            val stored = JobDocs.job(rows.job)
            val origin = claim(rows)
            println(s"  $name: job ${roles(stored.toString.take(300))}; origin ${roles(origin.toString)}")
            assertEquals((stored.revision, stored.state, stored.attempts), (1, JobState.Queued, 0), s"$name: the job")
            assertNotEquals(stored.run, origin.run, s"$name: the renewed job's run is the publishing run")
            assertEquals(origin.job, stored.id, s"$name: the attempt names the job")
            assertEquals((origin.fence, stored.fence), (1L, 2L), s"$name: the fences")
            assert(stored.fence > origin.fence, s"$name: the job's fence is not later than the attempt's")
          }
          assertEquals((JobDocs.job(imported.job).id, JobDocs.job(imported.job).fence), (source.job, source.fence), "the import carries PostgreSQL's job and fence")
          assertEquals((claim(imported).fence, sourceAttempt.fence), (1L, Some(1L)), "the import carries PostgreSQL's attempt fence")
        }
        sections("the stored job document, field by field") {
          val d = differing(flat(imported.job, imported.roles), flat(own.job, own.roles))
          println(s"    job: ${if (d.isEmpty) "no difference" else d.toVector.sortBy(_._1).map((p, v) => s"$p: ${v._1} | ${v._2}").mkString("; ")}")
          assertEquals(d, Map.empty[String, (String, String)], "the job document's differences")
        }
        sections("the installed attempt's document, field by field") {
          val d = differing(flat(imported.attemptDoc, imported.roles), flat(own.attemptDoc, own.roles))
          println(s"    attempt: ${if (d.isEmpty) "no difference" else d.toVector.sortBy(_._1).map((p, v) => s"$p: ${v._1} | ${v._2}").mkString("; ")}")
          // The differences of the republished-session suite's seed for a published revision: the form of a text-form space, the staged identity text and the
          // seal's call count (`PostgresToMongoRepublishedSeedTest`: `.binding.indexed.form`, `.binding.origin.staged`, `.checked`).
          assertEquals(d, Map(".binding.indexed.form" -> (("Float16", "Float32")), ".binding.origin.staged" -> (("G1", "G1/2")), ".checked" -> (("4", "2"))), "the attempt's differences")
        }
      }
      sections.done()
    } }
  }
}
