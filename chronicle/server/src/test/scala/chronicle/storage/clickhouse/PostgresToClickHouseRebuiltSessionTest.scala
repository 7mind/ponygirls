package chronicle.storage.clickhouse

import cats.effect.{IO, Resource}
import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.PublicationFixtures.{message, request as ingestion}
import chronicle.TransferCommandBindings.{Native, NativeRequest, Opener, Release}
import chronicle.PiecesPreparationJournal as J
import chronicle.api.{ClientEnvelope, ContentView, JobState as ProductState, Message, Operation, ReindexStatusResult, Result, SearchFilter, SearchMode, SearchQuery, SessionInfo}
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
    * store that admits one piece, so that its index is omitted (a claimed run's NotIndexed receipt) while the publication stands.
    * `waiting`: a second revision is ingested after the first was published and is not worked. */
  protected final case class Sess(name: String, owner: String, texts: List[String], omitted: Boolean = false, waiting: Boolean = false) {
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
    ids.filter(_._1.waiting).foreach { (s, id) =>
      val info = archive.session(s.owner, id)
      archive.ingest(s.owner, request(s, s.messages :+ message("n5-more", s.texts.size, "waiting extra"), Some(info.source), info.revision))
    }
    ids.foreach { (s, id) =>
      val info = archive.session(s.owner, id)
      println(s"  PostgreSQL: ${s.name} revision ${info.revision}, indexed ${info.indexedRevision}")
      if (s.waiting) assertEquals((info.revision, info.indexedRevision), (2, Some(1)), s"${s.name} is not waiting")
      else if (!s.omitted) assertEquals(info.indexedRevision, Some(1), s"${s.name} is not published")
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
  private def observe(names: Map[UUID, String], omittedAtFreeze: java.util.concurrent.atomic.AtomicReference[Option[Set[UUID]]])(view: ExportView): IO[Unit] = for {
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
    omittedAtFreeze.set(Some(omissions.map(_.session).toSet))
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

  private def release(names: Map[UUID, String], omittedAtFreeze: java.util.concurrent.atomic.AtomicReference[Option[Set[UUID]]]): Release = Release(None, Some(new Opener {
    def open(selected: TransferCommandConfig.Target, request: NativeRequest): Resource[IO, Native] =
      ClickHouseStoreCommandOpener.opener.open(selected, request).map(native => new Native(native.observed, new Spy(native.importer, observe(names, omittedAtFreeze))))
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
      // Ruling L: the claim stamps a job's epoch from the owner's target. The jobs that the import's worker worked carry it now.
      if (!p.history.worked) {
        val epoch = RebuiltSeed.ownerEpoch(w.f, p.history.rebuilt)
        val jobs = w.f.engine().read(v => v.range(JobRows.kind.page()(None, 100)).map(r => JobRows.value(JobRows.kind, r.body))).unsafeRunSync()
          .filter(j => p.stories.exists(st => st.id == j.source && st.sess.owner == p.history.rebuilt))
        println(s"  the worked jobs' target epochs: ${jobs.map(_.targetEpoch)}; the owner's target epoch $epoch")
        assertEquals((jobs.size, jobs.map(_.targetEpoch).distinct, epoch > 0L), (p.stories.count(_.sess.owner == p.history.rebuilt), Vector(epoch), true), "the worked jobs' target epoch")
      }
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

  /** The history of `s` written through the ClickHouse product's own doors on a store of its own: ingested, published by the in-process
    * worker, the owner's rebuild applied through the product's door, nothing worked. Returns the session. */
  protected def natively(f: ClickHouseFixture, config: Config, s: Sess): UUID = {
    val settings = ClickHouseSelectedFixture.settings(config)
    ClickHouseSelectedFixture.prepare(settings, f.db.endpoint)
    ClickHouseSelectedFixture.file(settings, f.db.endpoint, None) { path =>
      ClickHouseSelectedFixture.serve(path).use(running => IO.blocking {
        val worker = ModelFixtures.worker(running.root.archive, new PublicationFixtures.Scripted, new PublicationFixtures.Vectors, settings, logstage.IzLogger())
        val id = running.root.archive.ingest(s.owner, request(s, s.messages, None, 0)).sessionId
        while (worker.once.unsafeRunSync()) ()
        val owner = AccountFixtures.session(running.root.auth, s.owner)._2
        val plan = running.root.auth.previewOwnerReindex(owner)
        running.root.auth.mutate(owner, ClientEnvelope(UUID.randomUUID(), Operation.ApplyOwnerReindex(plan.targetProfile, plan.selectionHash, true)))
        id
      }).unsafeRunSync()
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
          // What the frozen export holds as omitted, seen at the importer's own entrance: exactly the sessions planted as omitted.
          val omittedAtFreeze = new java.util.concurrent.atomic.AtomicReference[Option[Set[UUID]]](None)
          val ran = w.invoke("run", via = release(names, omittedAtFreeze))
          same((ran.code, ran.refusal), (0, None), ran.text)
          same(omittedAtFreeze.get, Some(p.stories.filter(_.sess.omitted).map(_.id).toSet), "the sessions the frozen export holds as omitted")
          w.decision()
          serve(w, p)
          same(pg.map(_._2), Vector(0, 0), s"PostgreSQL's walk of the same state: $pg")
        } finally Using.resource(Files.walk(dir))(_.sorted(java.util.Comparator.reverseOrder[Path]()).iterator().asScala.filter(_ != dir).toVector).foreach(Files.delete)
      }}
    }
  }
}

/** The rows that a rebuild requested over a published session concerns, as a store holds them: the session's renewed job, the publishing
  * generation and the attempt that installed it. */
private[clickhouse] final case class Held(job: StoredJob, generation: StoredGeneration, attempt: J.Attempt, ownerEpoch: Long)

private[clickhouse] object RebuiltSeed {
  private val uuidText = "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}".r
  private def normalized(text: String, roles: Map[String, String]): String =
    "[0-9a-f]{64}".r.replaceAllIn(uuidText.replaceAllIn(text, m => java.util.regex.Matcher.quoteReplacement(roles.getOrElse(m.matched, "<uuid>"))), "<digest>")

  def heldOf(f: ClickHouseFixture, session: UUID): Held = {
    val engine = f.engine()
    val jobs = engine.read(v => v.range(JobRows.kind.page()(None, 100)).map(r => JobRows.value(JobRows.kind, r.body))).unsafeRunSync().filter(_.source == session)
    val gens = engine.read(v => v.range(GenRow.kind.page()(None, 100)).map(GenRow.value)).unsafeRunSync().filter(_.source == session)
    val attempts = engine.read(v => v.range(ClickHousePiecesJournalRows.kind.page()(None, 100)).map(ClickHousePiecesJournalRows.value)).unsafeRunSync().filter(_.key.session == session)
    munit.Assertions.assertEquals((jobs.size, gens.size, attempts.size), (1, 1, 1), "the rows of the session")
    Held(jobs.head, gens.head, attempts.head, ownerEpoch(f, jobs.head.owner))
  }

  /** The owner's target epoch as the store holds it now. */
  def ownerEpoch(f: ClickHouseFixture, owner: String): Long =
    f.engine().read(_.get(TargetRow.kind.name, TargetRow.kind.key(owner)).map(TargetRow.value(_)._2.epoch)).unsafeRunSync().getOrElse(munit.Assertions.fail("the owner has no target"))


  /** Imported against native, the rows of one rebuilt session (published, rebuild requested, nothing worked), with the ids that differ
    * between two stores replaced by roles. The differences, each asserted where it is named:
    *  - OPEN POINT (ruling N): the staged label of a claimed attempt is the generation's id on the import (what the importer's readback
    *    requires) and a stage digest natively; the two facts are asserted and the field is left out of the comparison.
    *  - Q651 and `ClickHouseTransferGenerationVectorForm.decide`: the imported attempt's index form is Float16, a native one's Float32.
    *  - RULING L: the job's `targetEpoch`. The source's job row and the manifest's job record carry none, so the import writes 0 until a
    *    claim stamps the job from the owner's target (`ChronicleClaims`, `targetEpoch = taken.pair.targetEpoch`); a native rebuild writes the
    *    owner's new target epoch. Asserted exactly: imported 0, native the owner's target epoch read from the store (the rebuild raised it
    *    above 0); every other field of the job row is equal. `ClickHousePiecesSweep` compares a job's epoch for a Running job only and the
    *    queue selects a cohort's work by the member's epoch, which the manifest carries.
    *  - The generation's and the job's times and the receipt's digests are the stores' own: the job's `waitingSince` is asserted present
    *    on both and left out; the digests are replaced by a mark. */
  def compare(imported: Held, native: Held): Unit = {
    import munit.Assertions.*
    def roles(h: Held, name: String) = Map(h.job.source.toString -> s"$name.session", h.job.id.toString -> s"$name.job", h.job.run.toString -> s"$name.run.renewed",
      h.generation.id.toString -> s"$name.generation") ++ h.generation.publishingRun.map(_.toString -> s"$name.run.publishing")
    // What the link is, on both stores: the attempt names the job and the run that published, the job carries another run and a later fence.
    Vector("imported" -> imported, "native" -> native).foreach { (name, h) =>
      val origin = h.attempt.binding.origin match { case c: J.Origin.Claimed => c; case other => fail(s"$name: the attempt's origin is $other") }
      StoreCommand.same((origin.job, Option(origin.run), h.generation.publishingJob), (h.job.id, h.generation.publishingRun, Option(h.job.id)), s"$name: the attempt names the publishing job and run")
      assertNotEquals(h.job.run, origin.run, s"$name: the job was renewed")
      assertEquals((h.job.state, h.job.attempts, h.job.fence, origin.fence, h.job.bulk, h.job.revision), (chronicle.api.JobState.Queued, 0, 2L, 1L, Some(true), 1), s"$name: the renewed job and the attempt's origin")
      assert(h.job.waitingSince.nonEmpty, s"$name: the renewed job waits")
    }
    val half = ponygirls.retrieval.ManifestVectorForm.Float16; val single = ponygirls.retrieval.ManifestVectorForm.Float32
    assertEquals((imported.attempt.binding.indexed.map(_.form), native.attempt.binding.indexed.map(_.form)), (Some(half), Some(single)), "the attempts' index form")
    def staged(a: J.Attempt): String = a.binding.origin match { case J.Origin.Claimed(_, _, _, label) => label; case _ => "" }
    assertEquals(staged(imported.attempt), imported.generation.id.toString, "an imported attempt's staged label is not its generation id")
    assert(Try(UUID.fromString(staged(native.attempt))).isFailure, "a native attempt's staged label is a generation id")
    def attempt(h: Held, name: String): String = normalized(h.attempt.copy(binding = h.attempt.binding.copy(
      origin = h.attempt.binding.origin match { case J.Origin.Claimed(job, run, fence, _) => J.Origin.Claimed(job, run, fence, ""); case other => other },
      indexed = h.attempt.binding.indexed.map(_.copy(form = single)))).toString, roles(h, name))
    assertEquals((imported.job.targetEpoch, native.job.targetEpoch), (0L, native.ownerEpoch), "the renewed job's target epoch")
    assert(native.ownerEpoch > 0L && imported.ownerEpoch == native.ownerEpoch, s"the rebuild did not raise the owner's target epoch: ${imported.ownerEpoch}, ${native.ownerEpoch}")
    def job(h: Held, name: String): String = normalized(h.job.copy(waitingSince = None, targetEpoch = 0L).toString, roles(h, name))
    println(s"  imported job: ${job(imported, "x")}\n  native job:   ${job(native, "x")}\n  imported attempt: ${attempt(imported, "x")}\n  native attempt:   ${attempt(native, "x")}")
    assertEquals(job(imported, "x"), job(native, "x"), "the renewed job's row")
    assertEquals(attempt(imported, "x"), attempt(native, "x"), "the installed attempt")
  }
}

/** History R: a rebuild requested over published sessions, nothing worked. */
final class PostgresToClickHouseRebuiltSessionTest extends munit.FunSuite with Rebuilt {
  // Measured on 15 Dec 2026, largest completed case time: 618.7 s; another run 600.7 s (host load 19 to 47). The limit is three times the largest,
  // rounded up to 15 s.
  override val munitTimeout: Duration = 1860.seconds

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
  // Measured on 15 Dec 2026, largest completed case time: 580.7 s; another run 553.8 s (host load 19 to 47). The limit is three times the largest,
  // rounded up to 15 s.
  override val munitTimeout: Duration = 1755.seconds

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
  // Measured on 15 Dec 2026, largest completed case time: 609.0 s; another run 592.7 s (host load 19 to 47). The limit is three times the largest,
  // rounded up to 15 s.
  override val munitTimeout: Duration = 1830.seconds

  test("a rebuild that was worked before the transfer is moved by the real command to Complete, served and continued") {
    timed("rebuild worked") {
      moved(History("a", "b", List(
        Sess("rebuilt-two", "a", List("harborwrk one", "falconwrk two")),
        Sess("rebuilt-one", "a", List("meadowwrk solo")),
        Sess("control-one", "b", List("quartzwrk solo"))), extended = "rebuilt-two", worked = true))
    }
  }
}

/** The proof on a staged import of history R (the real command, interrupted at Ready; the target's own stored form changed by an
  * independent engine and read back; `resume` refuses at the readback, before anything is verified or retired): the attempt that
  * installed a rebuilt session, given a fence that is not earlier than its renewed job's, a run that is not the generation's publishing
  * run, or the job of another revision of the session; and the control owner's job, no longer Complete under the run that published.
  * The restored target then completes. The attempt's plants are in the pieces family's own rows, which no other family reads: the
  * family's link check is what refuses them. The job's plant changes a row that the work family also reads; the run shows the same
  * refusal for it (`ManifestMismatch` at the installation), and the clause for that state is pinned by the native case of
  * `ClickHouseTransferSearchPiecesTest`. Every plant is refused by that code and kind. */
final class PostgresToClickHouseRebuiltProofTest extends munit.FunSuite with Rebuilt {
  // Measured on 15 Dec 2026, largest completed case time: 796.0 s; another run 708.7 s (host load 19 to 47). The limit is three times
  // the largest, rounded up to 15 s.
  override val munitTimeout: Duration = 2400.seconds

  test("a staged rebuilt import refuses a link to a job that no rebuild writes before Verified") {
    timed("proof on a staged rebuilt import") { Pair.postgres { base =>
      val enabled = base.copy(indexingPolicy = base.indexingPolicy.copy(defaultEnabled = true))
      Pair.started(enabled) { db =>
        val p = plant(enabled, db, History("a", "b", List(
          Sess("rebuilt-two", "a", List("harborprf one", "falconprf two")),
          Sess("rebuilt-one", "a", List("meadowprf solo")),
          Sess("control-one", "b", List("quartzprf solo")),
          Sess("waiting-one", "b", List("zephyrprf solo"), waiting = true)), extended = "rebuilt-two"))
        def id(name: String): UUID = p.stories.find(_.sess.name == name).get.id
        ClickHouseFixture { f => TransferCommandTestInputs.scratch { dir =>
          val w = new StoreCommand.World(enabled, db, f, dir)
          try {
            w.hooks.afterFill = entry => if (entry.next.phase == Phase.Ready) throw TransferFailure(Refusal.Interrupted)
            val interrupted = w.invoke("run")
            same((interrupted.code, interrupted.unknown, interrupted.refusal), (1, true, None), interrupted.text)
            w.hooks.afterFill = _ => ()
            val SourceStanding.Frozen(frozen) = w.sourceNow(): @unchecked
            val TargetStanding.Reserved(reservation, progress) = w.targetNow(Some(frozen)): @unchecked
            same(progress.phase, Phase.Ready)

            // What the target stores, read by an engine of its own each time.
            def attempts(): Map[UUID, (ponygirls.clickhouse.Row, PiecesPreparationJournal.Attempt)] =
              run(f.engine().read(_.range(ClickHousePiecesJournalRows.kind.page()(None, 100)))).map { r =>
                val a = ClickHousePiecesJournalRows.value(r); a.key.session -> (r -> a)
              }.toMap
            def jobs(): Vector[StoredJob] = run(f.engine().read(_.range(JobRows.kind.page()(None, 100)))).map(r => JobRows.value(JobRows.kind, r.body))
            def refusedAndUnmoved(what: String, code: Option[Refusal]): Unit = {
              val planted = w.head(); val receipts = w.ledger()
              val ran = w.invoke("resume")
              println(s"  $what: refused code ${ran.refusal} kind ${ran.kind} at ${ran.phaseAtRefusal}")
              same((ran.code, ran.phaseAtRefusal), (1, Some("Readback")))
              code.fold(assert(ran.refusal.nonEmpty, ran.text))(c => same(ran.refusal, Some(c.toString), ran.text))
              same(ran.kind, Some("IndexInstallation"), ran.text)
              same(w.sourceNow(), SourceStanding.Frozen(frozen))
              same(w.targetNow(Some(frozen)), TargetStanding.Reserved(reservation, progress))
              same(w.head(), planted)
              same(w.ledger(), receipts)
              assert(!w.ledger().contains("ch.transfer.verified") && !w.ledger().contains("ch.transfer.complete"))
              w.sanitized(ran)
            }
            // A plant is the body (and the columns) of a stored row changed where it is stored, by an independent engine's mutation in place: a
            // new version of the row would be a foreign row of the target's control table. Each is read back before the command is asked.
            def hex(text: String): String = java.util.HexFormat.of().formatHex(text.getBytes(java.nio.charset.StandardCharsets.UTF_8))
            def held(row: ponygirls.clickhouse.Row): (Long, String, Long, Long) = {
              val rows = f.db.rows(s"SELECT max(seq) AS last, argMax(body, seq) AS newest, argMax(n1, seq) AS a, argMax(n2, seq) AS b, argMax(deleted, seq) AS gone FROM control WHERE kind = '${row.kind}' AND key = '${row.key}' GROUP BY key HAVING gone = 0")
              assertEquals(rows.size, 1, s"the stored row of ${row.kind}")
              (rows.head.whole("last"), rows.head.text("newest"), rows.head.whole("a"), rows.head.whole("b"))
            }
            def change(was: ponygirls.clickhouse.Row, to: ponygirls.clickhouse.Row): Unit = {
              val (seq, _, _, _) = held(was)
              f.db.command(s"ALTER TABLE control UPDATE body = unhex('${hex(to.body)}'), n1 = ${to.columns.n1}, n2 = ${to.columns.n2} WHERE kind = '${was.kind}' AND key = '${was.key}' AND seq = $seq SETTINGS mutations_sync = 2")
              assertEquals(held(was).productIterator.toVector.drop(1), Vector(to.body, to.columns.n1, to.columns.n2), s"the plant is not what the store holds in ${was.kind}")
            }
            /** The installing attempt of `session` with its origin changed, planted in the journal's stored form; restored after. */
            def planted(what: String, session: UUID)(change0: J.Origin.Claimed => J.Origin): Unit = {
              val (row, attempt) = attempts()(session)
              val origin = attempt.binding.origin match { case c: J.Origin.Claimed => c; case other => fail(s"$what: the attempt's origin is $other") }
              val row2 = ClickHousePiecesJournalRows.row(attempt.copy(binding = attempt.binding.copy(origin = change0(origin))))
              assertNotEquals(row2.body, row.body, s"$what: the plant changes nothing")
              change(row, row2.copy(columns = row.columns))
              assertEquals(ClickHousePiecesJournalRows.value(row2.copy(columns = row.columns)).binding.origin, attempts()(session)._2.binding.origin, s"$what: the stored attempt")
              refusedAndUnmoved(what, Some(Refusal.ManifestMismatch))
              change(row2.copy(columns = row.columns), row)
              assertEquals(attempts()(session)._1.body, row.body, s"$what: the restore is not what the store holds")
            }
            val renewed = jobs().find(_.source == id("rebuilt-two")).get
            assertEquals((renewed.state, renewed.run == attempts()(id("rebuilt-two"))._2.binding.origin.asInstanceOf[J.Origin.Claimed].run), (ProductState.Queued, false))

            // 1. A fence that is not earlier than the renewed job's: the one that the job holds now.
            planted("a fence not before the renewed job's", id("rebuilt-two"))(o => J.Origin.Claimed(o.job, o.run, renewed.fence, o.staged))
            // 2. A run that is not the one that published the generation.
            planted("a run that did not publish the generation", id("rebuilt-two"))(o => J.Origin.Claimed(o.job, UUID.randomUUID(), o.fence, o.staged))
            // 3. The job of another revision of the session (its second, waiting).
            val second = jobs().find(j => j.source == id("waiting-one") && j.revision == 2).get
            planted("a job of another revision", id("waiting-one"))(o => J.Origin.Claimed(second.id, o.run, o.fence, o.staged))

            // 4. The control owner's job, no longer Complete under the run that published: a row the work family reads, which it refuses first.
            val control = jobs().find(_.source == id("control-one")).get
            assertEquals((control.state, control.run == attempts()(id("control-one"))._2.binding.origin.asInstanceOf[J.Origin.Claimed].run), (ProductState.Complete, true))
            // Failed, not Queued: an ended job has no row of the queue, so the three rows of the job are all that a plant changes.
            val moved = control.copy(state = ProductState.Failed)
            val was = JobRows.rows(control); val to = JobRows.rows(moved)
            was.zip(to).foreach((before, after) => change(before, after))
            assertEquals(jobs().find(_.id == control.id), Some(moved), "the plant is not what the store holds")
            refusedAndUnmoved("the control job no longer Complete under its run", Some(Refusal.ManifestMismatch))
            to.zip(was).foreach((before, after) => change(before, after))
            assertEquals(jobs().find(_.id == control.id), Some(control), "the restore is not what the store holds")

            // The values restored, the same target completes.
            val done = w.invoke("resume")
            same((done.code, done.refusal), (0, None), done.text)
            w.decision()
          } finally Using.resource(Files.walk(dir))(_.sorted(java.util.Comparator.reverseOrder[Path]()).iterator().asScala.filter(_ != dir).toVector).foreach(Files.delete)
        }}
      }
    }}
  }
}

/** The renewed job's row and the attempt that installed the session, imported (PostgreSQL, the product's rebuild, the real command) beside
  * a native store's after the same history written through the ClickHouse product's own doors (publish, request the rebuild, nothing
  * worked). What differs between them is named in `RebuiltSeed.compare`. */
final class PostgresToClickHouseRebuiltSeedTest extends munit.FunSuite with Rebuilt {
  // Measured on 15 Dec 2026, largest completed case time: 262.5 s (host load 19 to 47). The limit is three times the largest,
  // rounded up to 15 s.
  override val munitTimeout: Duration = 795.seconds

  test("an imported renewed job and its installed attempt equal a native store's, the named differences apart") {
    timed("seed: rebuilt session") { Pair.postgres { base =>
      val enabled = base.copy(indexingPolicy = base.indexingPolicy.copy(defaultEnabled = true))
      Pair.started(enabled) { db =>
        val one = Sess("rebuilt-two", "a", List("harborsed one", "falconsed two"))
        val p = plant(enabled, db, History("a", "b", List(one), extended = one.name))
        ClickHouseFixture { importedStore => TransferCommandTestInputs.scratch { dir =>
          val w = new StoreCommand.World(enabled, db, importedStore, dir)
          try {
            val ran = w.invoke("run")
            same((ran.code, ran.refusal), (0, None), ran.text)
            w.decision()
            val imported = RebuiltSeed.heldOf(importedStore, p.stories.head.id)
            ClickHouseFixture { nativeStore =>
              RebuiltSeed.compare(imported, RebuiltSeed.heldOf(nativeStore, natively(nativeStore, enabled, one)))
            }
          } finally Using.resource(Files.walk(dir))(_.sorted(java.util.Comparator.reverseOrder[Path]()).iterator().asScala.filter(_ != dir).toVector).foreach(Files.delete)
        }}
      }
    }}
  }
}
