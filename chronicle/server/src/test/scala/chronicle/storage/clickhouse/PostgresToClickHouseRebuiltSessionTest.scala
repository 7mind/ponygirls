package chronicle.storage.clickhouse

import cats.effect.{IO, Resource}
import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.PublicationFixtures.{message, request as ingestion}
import chronicle.TransferCommandBindings.{Native, NativeRequest, Opener, Release}
import chronicle.api.{ClientEnvelope, ContentView, Message, Operation, ReindexStatusResult, Result, SearchFilter, SearchMode, SearchQuery, SessionInfo}
import chronicle.plugins.{StoreLaunch, StoreModules}
import chronicle.storage.clickhouse.StoreCommand.*
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Admission
import chronicle.storage.transfer.Manifest.{Kind as Logical, Wire as _, *}
import chronicle.storage.transfer.TransferPairSupport as Pair
import java.nio.file.{Files, Path}
import java.util.UUID
import ponygirls.auth.{IndexingChoice, IndexingPreferenceSql, IndexingService}
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*
import scala.util.{Try, Using}

/** An owner who asked for a rebuild of the index that no worker has begun: every published session of the owner has its job renewed
  * (the same job row, another run, a later fence, Queued), while the installed publication still names the run that made it. The
  * archive is written through PostgreSQL's own doors (the in-process worker publishes; the owner's rebuild is previewed and applied),
  * moved to ClickHouse by the real, unsliced `migrate-store` command and read through the dark selected launcher.
  *
  * The preflight of the command is observed from the importer's own entrance: the spy reads the frozen export through the exporter's
  * readers before it hands the view to the importer, and prints, for each installation and each omission, the values that the
  * importer's pieces policy compares in its origin check and its epoch check, with the verdict of each condition. It changes nothing:
  * every call goes on to the importer.
  *
  * A control owner's session is published and no rebuild is requested for it: its job stays Complete under its publishing run. */
private[clickhouse] trait Rebuilt extends ClauseSearchFixtures { self: munit.FunSuite =>
  /** A session of `owner`: one message for each text, whose first word is what the session is found by. `omitted`: published by a
    * store that admits one piece, so that its index is omitted (a claimed run's NotIndexed receipt) while the publication stands. */
  protected final case class Sess(name: String, owner: String, texts: List[String], omitted: Boolean = false) {
    def messages: List[Message] = texts.zipWithIndex.map((text, n) => message(s"n$n-${List("alpha", "delta", "gamma")(n % 3)}", n, text))
    def words: List[String] = texts.map(_.takeWhile(_ != ' '))
  }
  /** The history: the owner whose rebuild was requested, the control owner, the sessions, and the session that the continuation extends. */
  protected final case class History(rebuilt: String, control: String, sessions: List[Sess], extended: String, worked: Boolean = false)
  protected final case class Seen(hits: Set[(UUID, ContentView)], rows: Set[(UUID, Int, Option[ContentView], Option[ContentView])])
  protected final case class Story(sess: Sess, id: UUID, info: SessionInfo)
  protected final case class Planted(history: History, stories: Vector[Story], request: UUID, status: ReindexStatusResult, answers: Map[(String, String), Seen])

  protected def choose(db: Database, config: Config, user: String, choice: IndexingChoice): Unit =
    db.transaction(c => IndexingPreferenceSql.store(c, IndexingService.Chronicle, config.indexingPolicy).setChoice(user, choice))

  private def lexicalFor(word: String): SearchQuery = SearchQuery(word, SearchMode.Lexical, SearchFilter(None, None, None, None, Nil), 10, 0)
  private def request(s: Sess, messages: List[Message], source: Option[chronicle.api.SourceIdentity], revision: Int): chronicle.api.IngestRequest = {
    val base = ingestion(messages, source, revision)
    base.copy(source = source.getOrElse(base.source.copy(producerSessionId = s"prod-${s.name}")),
      metadata = base.metadata.copy(title = s.name, tags = List("red")))
  }
  private def answer(search: SearchIndex, archive: ArchiveIndex, owner: String, word: String): Seen = {
    val found = search.search(owner, lexicalFor(word), None)
    val rows = listed(archive, card(s"mode:lexical $word"), owner).rows
    Seen(found.hits.map(h => h.session.id -> h.session.view).toSet,
      rows.map(r => (r.head.id, r.head.revision, r.publishedView, r.matchedView)).toSet)
  }

  /** The product writes the archive: ingest, the in-process worker publishes, then the rebuild of `history.rebuilt` is previewed and
    * applied (and, for a rebuild that was worked before the transfer, the worker works it). The doors of PostgreSQL answer, at the
    * freeze, every word of every session. */
  protected def plant(enabled: Config, db: Database, history: History): Planted = {
    val archive = new PostgresArchive(db, enabled)
    val small = new PostgresArchive(db, enabled) { override protected def piecesCountLimit: Int = 1 }
    def workerOver(a: PostgresArchive) = ModelFixtures.worker(a, new PublicationFixtures.Scripted, new PublicationFixtures.Vectors, enabled, logstage.IzLogger())
    val normal = workerOver(archive); val limited = workerOver(small)
    List(history.rebuilt, history.control).foreach(choose(db, enabled, _, IndexingChoice.Enable))
    val ids = history.sessions.map { s =>
      val id = archive.ingest(s.owner, request(s, s.messages, None, 0)).sessionId
      val worker = if (s.omitted) limited else normal
      while (worker.once.unsafeRunSync()) ()
      s -> id
    }
    ids.foreach { (s, id) =>
      val info = archive.session(s.owner, id)
      println(s"  PostgreSQL: ${s.name} revision ${info.revision}, indexed ${info.indexedRevision}")
      if (!s.omitted) assertEquals(info.indexedRevision, Some(1), s"${s.name} is not published")
      else assertEquals(info.revision, 1, s"${s.name}")
    }
    // The product's own door: the owner's session applies the rebuild, which commits the jobs, the cohort and the operation's receipt together.
    val reindex = new PostgresOwnerReindex(db)
    val auth = new Auth(db, enabled)
    val owner = AccountFixtures.session(auth, history.rebuilt)._2
    val plan = auth.previewOwnerReindex(owner)
    val asked = UUID.randomUUID()
    auth.mutate(owner, ClientEnvelope(asked, Operation.ApplyOwnerReindex(plan.targetProfile, plan.selectionHash, true))) match {
      case Result.OwnerReindexed(done) => assertEquals((done.requestId, done.heads), (asked, history.sessions.count(_.owner == history.rebuilt).toLong))
      case other => fail(s"the rebuild was answered $other")
    }
    val heads = history.sessions.count(_.owner == history.rebuilt).toLong
    if (history.worked) {
      while (normal.once.unsafeRunSync()) ()
      assert(reindex.completed(history.rebuilt), "the rebuild's cohort is not complete")
    }
    val status = auth.reindexStatus(owner, asked)
    println(s"  PostgreSQL's status of the rebuild at the freeze: $status")
    if (history.worked) assertEquals(status, ReindexStatusResult(asked, plan.targetProfile, heads, heads, 0L, 0L, 0L))
    else assertEquals(status, ReindexStatusResult(asked, plan.targetProfile, heads, 0L, 0L, 0L, heads))
    val doors = Rehearsal.postgresDoors(db, enabled)
    val stories = ids.toVector.map((s, id) => Story(s, id, archive.session(s.owner, id)))
    val answers = (for { s <- history.sessions; w <- s.words } yield (s.owner, w) -> answer(doors.search, doors.archive, s.owner, w)).toMap
    answers.foreach { case ((owner, word), a) => println(s"  PostgreSQL answers '$word' of $owner: ${a.hits.map(_._1)}") }
    Planted(history, stories, asked, status, answers)
  }

  /** PostgreSQL's own walk of the same state, before the freeze: the exit code of each verb. */
  protected def walk(config: Config): Vector[(String, Int)] = Vector(List("search-verify"), List("search-verify", "pieces")).map { verb =>
    val (exit, out, err) = IdentityCases.written(IdentityCases.json(config, IdentityCases.declared(config)))(path =>
      IdentityCases.command((verb.head :: path :: verb.tail)*))
    println(s"  PostgreSQL ${verb.mkString(" ")}: exit $exit; ${out.linesIterator.size} lines; ${err.size} lines of the log")
    verb.mkString(" ") -> exit
  }

  // ---- the deciding values, observed from the importer's entrance ------------------------------------------------------------------

  private final class Spy(base: StoreImport, observe: ExportView => IO[Unit]) extends StoreImport {
    def standing(freeze: Option[FreezeId]): IO[TargetStanding] = base.standing(freeze)
    def preflight(reservation: Reservation, manifest: SealedManifest, source: ExportView): IO[Admission] =
      observe(source).attempt.flatMap {
        case Left(error) => IO(println(s"RB1 the observation failed: $error")) *> base.preflight(reservation, manifest, source)
        case Right(_) => base.preflight(reservation, manifest, source)
      }
    def reserve(admission: Admission): IO[TargetStanding] = base.reserve(admission)
    def journal(reservation: Reservation): IO[Progress] = base.journal(reservation)
    def committed(reservation: Reservation, sequence: Sequence): IO[Option[JournalEntry]] = base.committed(reservation, sequence)
    def commit(unit: ImportUnit): IO[JournalEntry] = base.commit(unit)
    def fill(reservation: Reservation, progress: Progress, bounds: Bounds): IO[JournalEntry] = base.fill(reservation, progress, bounds)
    def disable(cancelling: Cancelling): IO[Disabled] = base.disable(cancelling)
    def negativeDecision(id: FreezeId): IO[Option[NegativeDecision]] = base.negativeDecision(id)
    def verifyAt(reservation: Reservation, witness: ReadbackWitness): IO[Verified] = base.verifyAt(reservation, witness)
    def complete(verified: Verified, retirement: Retirement, root: Option[RootHandoff]): IO[Complete] = base.complete(verified, retirement, root)
    def exporting[A](bounds: Bounds)(work: ExportView => IO[A]): IO[A] = base.exporting(bounds)(work)
  }

  private def drain(view: ExportView, kind: Logical): IO[Vector[Record]] = {
    def loop(after: Option[Cursor], rows: Vector[Record], left: Int): IO[Vector[Record]] = IO.defer {
      assert(left > 0, s"$kind did not exhaust")
      view.page(kind, after).flatMap(page => page.next.fold(IO.pure(rows ++ page.records))(next => loop(Some(next), rows ++ page.records, left - 1)))
    }
    loop(None, Vector.empty, 256)
  }

  /** What the pieces policy compares of an installed (or omitted) publication and its job, printed for each, with each condition's
    * verdict. The conditions are those of `ClickHouseTransferSearchPiecesPolicy.origin` and `.epochs`, and, for an installation, of the
    * first requirement of `prove`; `refusing` lists the ones that do not hold. */
  private def observe(names: Map[UUID, String])(view: ExportView): IO[Unit] = for {
    installations <- drain(view, Logical.IndexInstallation).map(_.collect { case i: Record.IndexInstallation if i.id.namespace == SessionProjection.piecesNamespace => i })
    omissions <- drain(view, Logical.IndexOmission).map(_.collect { case o: Record.IndexOmission => o })
    expectations <- drain(view, Logical.IndexExpectation).map(_.collect { case e: Record.IndexExpectation => e.session -> e }.toMap)
    generations <- drain(view, Logical.Generation).map(_.collect { case g: Record.Generation => g.id.id -> g }.toMap)
    revisions <- drain(view, Logical.Revision).map(_.collect { case r: Record.Revision => r.id -> r }.toMap)
    jobs <- drain(view, Logical.Job).map(_.collect { case j: Record.Job => j.job -> j }.toMap)
    targets <- drain(view, Logical.OwnerTarget).map(_.collect { case t: Record.OwnerTarget => t.owner -> t }.toMap)
    epochs <- drain(view, Logical.Epochs).map(_.collect { case e: Record.Epochs => e })
    members <- drain(view, Logical.CohortMember).map(_.collect { case m: Record.CohortMember => m })
  } yield {
    println(s"RB1 the frozen export: ${installations.size} installations, ${omissions.size} omissions, ${generations.size} generations, ${jobs.size} jobs, ${members.size} cohort members, epochs ${epochs.map(e => (e.security, e.indexing))}")
    members.sortBy(m => names.getOrElse(m.session, "")).foreach(m => println(s"RB1 cohort member of [${names.getOrElse(m.session, "?")}]: run ${m.run} target epoch ${m.targetEpoch} previous ${m.previous} completed ${m.completed}"))
    def report(kind: String, session: UUID, candidate: UUID, owner: String, origin: PreparationOrigin, targetEpoch: Long, indexingEpoch: Long, first: Option[Boolean]): Unit = {
      val name = names.getOrElse(session, session.toString)
      val g = generations(candidate)
      val target = targets.get(owner)
      println(s"RB1 [$name] $kind of generation ${g.id.id} revision ${g.revision}: the generation's run ${g.run}")
      origin match {
        case PreparationOrigin.PublishedFill => println(s"RB1 [$name] origin: published fill (no job is compared)")
        case PreparationOrigin.Claimed(run, fence) =>
          val j = jobs(run.job)
          val conditions = Vector(
            "generation.run == binding.run" -> g.run.contains(run.run),
            "job.run == binding.run" -> (j.run == run.run),
            "job.revision == generation revision" -> (j.revision == RevisionId(session, g.revision)),
            "job.profile == generation profile" -> (j.profile == g.profile),
            "fence >= 0" -> (fence >= 0L),
            "fence <= job.fence" -> (fence <= j.fence),
            "job.state == Complete" -> (j.state == JobState.Complete))
          println(s"RB1 [$name] binding: resumed run job=${run.job} run=${run.run} fence=$fence")
          println(s"RB1 [$name] job: id=${j.job} run=${j.run} state=${j.state} fence=${j.fence} attempts=${j.attempts} revision=${j.revision.revision} bulk=${j.bulk}")
          println(s"RB1 [$name] epochs: binding target=$targetEpoch indexing=$indexingEpoch; owner's target=${target.map(_.epoch)} (profile ${target.map(_.profile)}); store indexing=${epochs.map(_.indexing)}")
          println(s"RB1 [$name] origin conditions: ${conditions.map((c, ok) => s"$c=$ok").mkString("; ")}")
          println(s"RB1 [$name] epoch condition: ${targetEpoch >= 0L && indexingEpoch >= 0L && target.forall(_.epoch >= targetEpoch) && epochs.forall(_.indexing >= indexingEpoch)}")
          first.foreach(ok => println(s"RB1 [$name] installation requirement (expectation, binding, revision, state): $ok"))
          val failing = conditions.filterNot(_._2).map(_._1)
          println(s"RB1 [$name] REFUSING: ${if (failing.isEmpty) "(none of the origin conditions)" else failing.mkString(", ")}")
      }
    }
    installations.sortBy(i => names.getOrElse(i.id.session, "")).foreach { i =>
      val at = key(i); val b = i.binding.get
      val g = generations(ClickHouseTransferSearchPiecesRows.candidate(i.id, at))
      val e = expectations(i.id.session)
      val first = e.installation.contains(i.id) && e.live && e.incarnation == i.incarnation && i.owners.size == 1 &&
        i.pieceCount == g.lineage.fold(0L)(_.pieces) && b.revision == RevisionId(i.id.session, g.revision) &&
        revisions.get(b.revision).exists(_.binding == b.revisionBinding) && i.state == ClickHouseTransferSearchPiecesPolicy.installationState(e.policy)
      println(s"RB1 [${names.getOrElse(i.id.session, "?")}] pieces ${i.pieceCount}")
      report("installation", i.id.session, g.id.id, i.owners.head, b.resumed.fold[PreparationOrigin](PreparationOrigin.PublishedFill)(r => PreparationOrigin.Claimed(r, b.fence.get)),
        b.targetEpoch, b.indexingEpoch, Some(first))
    }
    omissions.sortBy(o => names.getOrElse(o.session, "")).foreach { o =>
      report("omission", o.session, o.candidate, o.binding.owner, o.binding.origin, o.binding.targetEpoch, o.binding.indexingEpoch, None)
    }
  }

  private def release(names: Map[UUID, String]): Release = Release(None, Some(new Opener {
    def open(selected: TransferCommandConfig.Target, request: NativeRequest): Resource[IO, Native] =
      ClickHouseStoreCommandOpener.opener.open(selected, request).map(native => new Native(native.observed, new Spy(native.importer, observe(names))))
  }))

  // ---- what the dark selected launcher serves of the import ------------------------------------------------------------------------

  private def verb(path: String, name: String, arguments: String*): (Boolean, Vector[String]) = {
    val printed = Vector.newBuilder[String]
    val ok = DarkStoreProcess.command(path, StoreModules.production, StoreLaunch.Command(name, arguments.toList), EmbeddingIdentity.Watch.production,
      line => { printed += line; () }).unsafeRunSync()
    ok -> printed.result()
  }
  /** `search-verify` and `search-verify pieces`, each answered; the findings. (The held verifier and the fill's held walk are not run:
    * they call every imported publication damaged, a known defect with its own unit.) */
  private def verbs(path: String): Vector[String] = Vector("search-verify" -> Nil, "search-verify" -> List("pieces")).flatMap { (name, arguments) =>
    Try(verb(path, name, arguments*)) match {
      case scala.util.Success((true, lines)) => println(s"  ClickHouse $name ${arguments.mkString(" ")}: clean; ${lines.size} lines"); None
      case scala.util.Success((false, lines)) => println(s"  ClickHouse $name ${arguments.mkString(" ")}: a finding: ${lines.mkString(" | ")}"); Some(s"$name found: ${lines.mkString(" | ")}")
      case scala.util.Failure(error) => println(s"  ClickHouse $name ${arguments.mkString(" ")}: failed: $error"); Some(s"$name failed: $error")
    }
  }

  /** What the served import answers equals what PostgreSQL's doors answered at the freeze: each session's default view, and for each word
    * the shared search's hits and the Archive's Table. */
  protected def agrees(d: ClickHouseSelectedFixture, p: Planted, label: String): Unit = {
    p.stories.foreach { st =>
      val pg = st.info; val ch = d.reads.session(st.sess.owner, st.id)
      assertEquals((ch.view, ch.revision, ch.indexedRevision, ch.metadata), (pg.view, pg.revision, pg.indexedRevision, pg.metadata), s"$label: the default view of ${st.sess.name}")
    }
    p.answers.foreach { case ((owner, word), pg) =>
      assertEquals(answer(d.search, d.archiveIndex, owner, word), pg, s"$label: the answers for '$word' of $owner")
    }
  }

  /** After the rebuild was worked: every session is found by its words, and by nothing else, in the view that is published now; the
    * rebuilt owner's sessions are published again (another generation), the control owner's session is the one PostgreSQL published. */
  protected def found(d: ClickHouseSelectedFixture, p: Planted, label: String, republished: Boolean): Unit = p.stories.foreach { st =>
    val ch = d.reads.session(st.sess.owner, st.id)
    assertEquals((ch.revision, ch.indexedRevision), (1, Some(1)), s"$label: ${st.sess.name}")
    if (st.sess.owner == p.history.rebuilt && republished) assert(ch.view.generationId.nonEmpty && ch.view != st.info.view, s"$label: ${st.sess.name} was not published again: ${ch.view}")
    else assertEquals(ch.view, st.info.view, s"$label: ${st.sess.name}")
    st.sess.words.foreach { word =>
      val answered = answer(d.search, d.archiveIndex, st.sess.owner, word)
      assertEquals(answered.hits, Set(st.id -> ch.view), s"$label: the shared search for '$word'")
      assertEquals(answered.rows, Set[(UUID, Int, Option[ContentView], Option[ContentView])]((st.id, 1, Some(ch.view), Some(ch.view))), s"$label: the Table for '$word'")
    }
  }

  private def status(d: ClickHouseSelectedFixture, p: Planted): ReindexStatusResult = d.auth.reindexStatus(AccountFixtures.session(d.auth, p.history.rebuilt)._2, p.request)

  /** The import is served four times, each after the one before was released. First, before any work: it answers as PostgreSQL did, the
    * rebuild's status is PostgreSQL's, and the verbs are clean. Second: the import's own worker works the renewed jobs, the cohort
    * completes and every session is found by its words. Third: read again through a new handle, then one more revision of one session
    * is ingested and published. Fourth: the continuation is there. */
  protected def serve(w: StoreCommand.World, p: Planted): Unit = {
    val config = ClickHouseSelectedFixture.settings(w.cfg)
    val first = p.stories.find(_.sess.name == p.history.extended).getOrElse(fail("no session to continue"))
    val more = "zephyr" + first.sess.name.filter(_.isLetter).take(6)
    ClickHouseSelectedFixture.file(config, w.f.db.endpoint, None) { path =>
      ClickHouseSelectedFixture.serve(path).use(running => IO.blocking {
        agrees(running.root, p, "first serving, before any work")
        assertEquals(status(running.root, p), p.status, "the rebuild's status before any work")
      }).unsafeRunSync()
      var findings = verbs(path)
      ClickHouseSelectedFixture.serve(path).use(running => IO.blocking {
        val worker = ModelFixtures.worker(running.root.archive, new PublicationFixtures.Scripted, new PublicationFixtures.Vectors, config, logstage.IzLogger())
        if (!p.history.worked) {
          var turns = 0
          while (worker.once.unsafeRunSync()) turns += 1
          println(s"  the import's worker worked $turns jobs")
          assert(turns >= p.stories.count(_.sess.owner == p.history.rebuilt), s"the worker worked $turns jobs")
        } else assert(!worker.once.unsafeRunSync(), "the worker found a job in a rebuild that was worked before the transfer")
        val heads = p.stories.count(_.sess.owner == p.history.rebuilt).toLong
        assertEquals(status(running.root, p), ReindexStatusResult(p.request, p.status.targetProfile, heads, heads, 0L, 0L, 0L), "the rebuild's status after the work")
        found(running.root, p, "second serving, after the work", republished = !p.history.worked)
      }).unsafeRunSync()
      ClickHouseSelectedFixture.serve(path).use(running => IO.blocking {
        found(running.root, p, "third serving", republished = !p.history.worked)
        val ch = running.root.reads.session(first.sess.owner, first.id)
        val worker = ModelFixtures.worker(running.root.archive, new PublicationFixtures.Scripted, new PublicationFixtures.Vectors, config, logstage.IzLogger())
        val next = first.sess.copy(texts = first.sess.texts :+ s"$more three")
        assertEquals(running.root.archive.ingest(first.sess.owner, request(next, next.messages, Some(ch.source), ch.revision)).sessionId, first.id)
        while (worker.once.unsafeRunSync()) ()
      }).unsafeRunSync()
      ClickHouseSelectedFixture.serve(path).use(running => IO.blocking {
        val ch = running.root.reads.session(first.sess.owner, first.id)
        assertEquals((ch.revision, ch.indexedRevision), (2, Some(2)), "the session after the next publication")
        (more :: first.sess.words).foreach { word =>
          assertEquals(answer(running.root.search, running.root.archiveIndex, first.sess.owner, word).hits, Set(first.id -> ch.view), s"fourth serving: '$word'")
        }
        p.stories.filterNot(_.id == first.id).foreach { st =>
          val other = running.root.reads.session(st.sess.owner, st.id)
          assertEquals(other.revision, 1, s"fourth serving: ${st.sess.name}")
          st.sess.words.foreach(word => assertEquals(answer(running.root.search, running.root.archiveIndex, st.sess.owner, word).hits.map(_._1), Set(st.id), s"fourth serving: '$word'"))
        }
      }).unsafeRunSync()
      findings ++= verbs(path)
      assert(findings.isEmpty, findings.mkString("; "))
    }
  }

  /** The history through the real command to Complete, then served, searched and walked. */
  protected def moved(history: History): Unit = Pair.postgres { base =>
    // One configuration for the source, the command and the launcher's file (whose rendering has the default `indexing`).
    val enabled = base.copy(indexingPolicy = base.indexingPolicy.copy(defaultEnabled = true))
    Pair.started(enabled) { db =>
      val p = plant(enabled, db, history)
      val pg = walk(enabled)
      val names = p.stories.map(s => s.id -> s.sess.name).toMap
      ClickHouseFixture { f => TransferCommandTestInputs.scratch { dir =>
        val w = new StoreCommand.World(enabled, db, f, dir)
        try {
          val ran = w.invoke("run", via = release(names))
          same((ran.code, ran.refusal), (0, None), ran.text)
          w.decision()
          serve(w, p)
          same(pg.map(_._2), Vector(0, 0), s"PostgreSQL's walk of the same state: $pg")
        } finally Using.resource(Files.walk(dir))(_.sorted(java.util.Comparator.reverseOrder[Path]()).iterator().asScala.filter(_ != dir).toVector).foreach(Files.delete)
      }}
    }
  }
}

/** History R: a rebuild requested over published sessions, nothing worked. */
final class PostgresToClickHouseRebuiltSessionTest extends munit.FunSuite with Rebuilt {
  // PROVISIONAL (ruling F, 15 Dec): replaced by the coordinator at the merge from the measured time.
  override val munitTimeout: Duration = 20.minutes

  test("a rebuild requested over published sessions is moved by the real command to Complete, served, worked by the import's own worker and continued") {
    timed("rebuild requested") {
      moved(History("a", "b", List(
        Sess("rebuilt-two", "a", List("harborreb one", "falconreb two")),
        Sess("rebuilt-one", "a", List("meadowreb solo")),
        Sess("control-one", "b", List("quartzreb solo"))), extended = "rebuilt-two"))
    }
  }
}

/** History O: the same, with a session of the rebuilt owner whose index was omitted by a claimed run before the rebuild. */
final class PostgresToClickHouseRebuiltOmittedTest extends munit.FunSuite with Rebuilt {
  // PROVISIONAL (ruling F, 15 Dec): replaced by the coordinator at the merge from the measured time.
  override val munitTimeout: Duration = 20.minutes

  test("a rebuild requested over a session whose index was omitted is moved by the real command to Complete, served, worked by the import's own worker and continued") {
    timed("rebuild requested over an omission") {
      moved(History("a", "b", List(
        Sess("omitted-two", "a", List("harboromit one", "falconomit two"), omitted = true),
        Sess("installed-one", "a", List("meadowomit solo")),
        Sess("control-one", "b", List("quartzomit solo"))), extended = "installed-one"))
    }
  }
}

/** The same history after the owner's rebuild was WORKED before the transfer: the same revision published a second time, its
  * predecessor retired. The import has no job to work. */
final class PostgresToClickHouseRebuiltWorkedTest extends munit.FunSuite with Rebuilt {
  // PROVISIONAL (ruling F, 15 Dec): replaced by the coordinator at the merge from the measured time.
  override val munitTimeout: Duration = 20.minutes

  test("a rebuild that was worked before the transfer is moved by the real command to Complete, served and continued") {
    timed("rebuild worked") {
      moved(History("a", "b", List(
        Sess("rebuilt-two", "a", List("harborwrk one", "falconwrk two")),
        Sess("rebuilt-one", "a", List("meadowwrk solo")),
        Sess("control-one", "b", List("quartzwrk solo"))), extended = "rebuilt-two", worked = true))
    }
  }
}
