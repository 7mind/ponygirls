package chronicle.storage.clickhouse

import cats.effect.{IO, Resource}
import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.PublicationFixtures.{message, request as ingestion}
import chronicle.TransferCommandBindings.{Native, NativeRequest, Opener, Release}
import chronicle.api.{ContentView, SearchFilter, SearchMode, SearchQuery, SessionInfo}
import chronicle.plugins.{StoreLaunch, StoreModules}
import chronicle.storage.clickhouse.StoreCommand.*
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Admission
import chronicle.storage.transfer.Manifest.{Kind as Logical, Wire as _, *}
import chronicle.storage.transfer.TransferPairSupport as Pair
import io.circe.Json
import java.nio.file.{Files, Path}
import java.util.UUID
import ponygirls.auth.{IndexingChoice, IndexingPreferenceSql, IndexingService}
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*
import scala.util.{Try, Using}

/** A session that was published twice (an append, an append that changed the session's tags, a replacement of its content, an
  * incremental child that carries the first window's pieces), written through PostgreSQL's own product doors, moved to ClickHouse
  * by the real, unsliced `migrate-store` command and read through the dark selected launcher. The first revision of each is
  * installed in PostgreSQL's pieces index when the second is published; the control sessions are the histories the importer
  * admitted before (one published revision; a second revision that is ingested and not published).
  *
  * The preflight of the command is observed from the importer's own entrance: the spy reads the frozen export through the
  * exporter's readers before it hands the view to the importer, and prints the three values that the importer's pieces policy
  * compares for each installation (the expectation's description, the installation's description and the importer's projection)
  * and the verdict of the importer's own row check on it. It changes nothing: every call goes on to the importer.
  *
  * Each class moves one archive: a manifest admits eight keyed raw records, so the histories are partitioned into transfers
  * by the number of their messages. */
private[clickhouse] trait Republished extends ClauseSearchFixtures { self: munit.FunSuite =>
  /** One revision of a session: its messages, the session's tags and whether the in-process worker publishes it before the next. */
  protected final case class Rev(messages: List[chronicle.api.Message], tags: List[String], publish: Boolean)
  /** A history of one session. `found`: words that the published content holds (each finds exactly this session, and nothing
    * else); `missing`: words that the session must not be found by (content that was replaced, a revision not published). */
  protected final case class Script(name: String, revisions: List[Rev], found: List[String], missing: List[String], third: Option[Third] = None)
  /** A third revision written through the ClickHouse product's own doors after the import was served: all its messages, the
    * words that the session is found by afterwards and the words that it is not. */
  protected final case class Third(messages: List[chronicle.api.Message], found: List[String], missing: List[String], carried: Boolean = false)
  /** The session as PostgreSQL's product answers after the whole history. */
  protected final case class Story(script: Script, session: UUID, info: SessionInfo)
  protected final case class Plant(owner: String, stories: Vector[Story])

  protected def choose(db: Database, config: Config, user: String, choice: IndexingChoice): Unit =
    db.transaction(c => IndexingPreferenceSql.store(c, IndexingService.Chronicle, config.indexingPolicy).setChoice(user, choice))

  /** The product writes the archive: ingest, the in-process worker publishes (scripted annotator, a vector for each text), the
    * owner chose indexing, the default `text` space. Scripts whose last revision is not published go last. */
  protected def plant(enabled: Config, db: Database, scripts: List[Script]): Plant = {
    val form = PostgresAdapter.stored(db, enabled)
    assert(form.isInstanceOf[StoredVector.Text], s"a fresh space is not in the form text: $form")
    val archive = new PostgresArchive(db, enabled)
    val worker = ModelFixtures.worker(archive, new PublicationFixtures.Scripted, new PublicationFixtures.Vectors, enabled, logstage.IzLogger())
    val owner = enabled.users.head.id
    choose(db, enabled, owner, IndexingChoice.Enable)
    val ids = scripts.map { script =>
      var at = Option.empty[(UUID, chronicle.api.SourceIdentity, Int)]
      script.revisions.foreach { r =>
        val base = ingestion(r.messages, at.map(_._2), at.fold(0)(_._3))
        val request = base.copy(metadata = base.metadata.copy(title = script.name, tags = r.tags))
        val receipt = archive.ingest(owner, request)
        at = Some((receipt.sessionId, request.source, receipt.revision))
        if (r.publish) while (worker.once.unsafeRunSync()) ()
      }
      at.get._1
    }
    Plant(owner, scripts.zip(ids).toVector.map { (script, id) =>
      val info = archive.session(owner, id)
      val published = script.revisions.lastIndexWhere(_.publish) + 1
      assertEquals((info.revision, info.indexedRevision), (script.revisions.size, Some(published)), s"the history of ${script.name} did not happen in PostgreSQL")
      Story(script, id, info)
    })
  }

  /** PostgreSQL's own walk of the same state, before the freeze: the exit code of each verb. */
  protected def walk(config: Config): Vector[(String, Int)] = Vector(List("search-verify"), List("search-verify", "pieces")).map { verb =>
    val (exit, out, err) = IdentityCases.written(IdentityCases.json(config, IdentityCases.declared(config)))(path =>
      IdentityCases.command((verb.head :: path :: verb.tail)*))
    println(s"  PostgreSQL ${verb.mkString(" ")}: exit $exit; ${out.linesIterator.size} lines; ${err.size} lines of the log")
    verb.mkString(" ") -> exit
  }

  /** The importer, delegating every call; the preflight is observed first. */
  private final class Spy(base: StoreImport, observe: ExportView => IO[Unit]) extends StoreImport {
    def standing(freeze: Option[FreezeId]): IO[TargetStanding] = base.standing(freeze)
    def preflight(reservation: Reservation, manifest: SealedManifest, source: ExportView): IO[Admission] =
      observe(source).attempt.flatMap {
        case Left(error) => IO(println(s"REPUBLISHED the observation failed: $error")) *> base.preflight(reservation, manifest, source)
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
  private def text(d: Description, at: Key): String =
    Try(ClickHouseTransferSearchPiecesRows.pairs(d, at)).fold(e => s"(unreadable: $e)",
      ps => s"count=${d.pairCount} digest=${d.digest.hex.take(12)} " + ps.map(p => s"${p.key.value}=${p.value.value}").mkString("[", " ", "]"))

  /** What the importer's pieces policy compares for each installation of the frozen export, printed with the verdict of the
    * importer's own row check on it. */
  @volatile private var sealedInstallation: Option[Record.IndexInstallation] = None

  private def observe(names: Map[UUID, String])(view: ExportView): IO[Unit] = for {
    expectations <- drain(view, Logical.IndexExpectation).map(_.collect { case e: Record.IndexExpectation => e.session -> e }.toMap)
    installations <- drain(view, Logical.IndexInstallation).map(_.collect { case i: Record.IndexInstallation if i.id.namespace == SessionProjection.piecesNamespace => i })
    generations <- drain(view, Logical.Generation).map(_.collect { case g: Record.Generation => g.id.id -> g }.toMap)
    revisions <- drain(view, Logical.Revision).map(_.collect { case r: Record.Revision => r.id -> r }.toMap)
    lineageTags <- drain(view, Logical.LineageTag).map(_.collect { case t: Record.LineageTag => t })
    publicationTags <- drain(view, Logical.PublicationTag).map(_.collect { case t: Record.PublicationTag => t })
    blocks <- drain(view, Logical.ValueBlock).map(_.collect { case b: Record.ValueBlock => b })
    pieces <- drain(view, Logical.Piece).map(_.collect { case p: Record.Piece => p })
  } yield {
    def envelope(r: Record.Revision): Json = r.envelope match {
      case Value.SemanticJson(j) => j
      case Value.Blocked(ValueForm.SemanticJson, _) =>
        ClickHouseTransferArchiveValues.json(key(r), blocks.filter(b => b.parent == key(r) && b.field == ValueField.Envelope).sortBy(_.offset).flatMap(_.bytes))
      case other => throw new AssertionError(s"envelope $other")
    }
    sealedInstallation = installations.headOption
    println(s"REPUBLISHED pieces installations ${installations.size}, expectations ${expectations.size}, generations ${generations.size}, Piece rows ${pieces.size} (the pieces part admits ${ClickHouseTransferPublicationPiecesProof.MaxPieces}): " +
      pieces.groupBy(_.id.origin).toVector.map((origin, rows) => s"${names.getOrElse(generations.get(origin).fold(origin)(_.id.session), "?")}/gen${generations.get(origin).map(_.revision)}=${rows.size}").sorted.mkString(", "))
    installations.sortBy(i => names.getOrElse(i.id.session, "")).foreach { i =>
      val session = i.id.session; val at = key(i); val name = names.getOrElse(session, session.toString)
      val e = expectations(session)
      val g = generations(ClickHouseTransferSearchPiecesRows.candidate(i.id, at))
      val request = Wire.decode(api.IngestRequest.codecJson, envelope(revisions(RevisionId(session, g.revision)))
        .deepMerge(Json.obj("messages" -> Json.arr(), "files" -> Json.arr())))
      val fromLineage = g.lineage.map(l => lineageTags.filter(_.lineage == l.id).map(_.tag))
      val fromPublication = publicationTags.filter(_.generation == g.id.id).map(_.tag)
      val projected = ClickHouseTransferSearchPiecesPolicy.projectedDescription(g.id.id, g.revision, request.metadata, fromLineage.getOrElse(fromPublication))
      println(s"REPUBLISHED [$name] generation revision=${g.revision} lineage=${g.lineage.map(l => s"version=${l.version} parent=${l.parent.nonEmpty} pieces=${l.pieces}")}")
      println(s"REPUBLISHED [$name] tags lineage=${fromLineage.map(_.sorted)} publication=${fromPublication.sorted} metadata=${request.metadata.tags.sorted}")
      println(s"REPUBLISHED [$name] (1) expectation's description: ${e.description.fold("none")(text(_, at))}")
      println(s"REPUBLISHED [$name] (2) installation's description: ${text(i.description, at)}")
      println(s"REPUBLISHED [$name] (3) importer's projection:      ${text(projected, at)}")
      println(s"REPUBLISHED [$name] (1)==(2): ${e.description.contains(i.description)}; (2)==(3): ${i.description == projected}; (1)==(3): ${e.description.contains(projected)}")
      println(s"REPUBLISHED [$name] binding.previous=${i.binding.flatMap(_.previous).map(p => s"${p.subject} ${p.version.take(8)}")}; the importer's row check admissible(installation): " +
        Try(ClickHouseTransferSearchPiecesRows.admissible(i)).fold({
          case f: TransferFailure => s"refused ${f.code} ${f.kind} range=${f.range}"
          case other => s"failed $other"
        }, _ => "admits") + "; with previous removed: " +
        Try(ClickHouseTransferSearchPiecesRows.admissible(i.copy(binding = i.binding.map(_.copy(previous = None))))).fold({
          case f: TransferFailure => s"refused ${f.code} ${f.kind}"
          case other => s"failed $other"
        }, _ => "admits"))
    }
  }

  private def release(names: Map[UUID, String]): Release = Release(None, Some(new Opener {
    def open(selected: TransferCommandConfig.Target, request: NativeRequest): Resource[IO, Native] =
      ClickHouseStoreCommandOpener.opener.open(selected, request).map(native => new Native(native.observed, new Spy(native.importer, observe(names))))
  }))

  // ---- what the dark selected launcher serves of the import --------------------------------------------------------------

  private def lexicalFor(word: String): SearchQuery = SearchQuery(word, SearchMode.Lexical, SearchFilter(None, None, None, None, Nil), 10, 0)

  /** The shared search finds each session by the words of its published content and by no other; the Archive's Table shows
    * the current revision and the published view; the publication detail names the current generation. All equal what
    * PostgreSQL's product answered for the same history. */
  protected def check(d: ClickHouseSelectedFixture, p: Plant, label: String, afterThird: Boolean = false): Unit = p.stories.foreach { s =>
    val pg = s.info; val name = s"$label, ${s.script.name}"
    val ch = d.reads.session(p.owner, s.session)
    val third = s.script.third.filter(_ => afterThird)
    third match {
      case None => assertEquals((ch.view, ch.revision, ch.indexedRevision, ch.metadata), (pg.view, pg.revision, pg.indexedRevision, pg.metadata), s"$name: the session's default view")
      case Some(_) =>
        // The publication detail names the generation that the native switch installed, not the imported one.
        assertEquals((ch.view.revision, ch.revision, ch.indexedRevision), (3, 3, Some(3)), s"$name: the session after the third revision")
        assert(ch.view.generationId.nonEmpty && ch.view.generationId != pg.view.generationId, s"$name: the publication names ${ch.view}")
    }
    val view = third.fold(pg.view)(_ => ch.view)
    val revision = third.fold(pg.revision)(_ => 3)
    third.fold(s.script.found)(_.found).foreach { word =>
      val found = d.search.search(p.owner, lexicalFor(word), None)
      assertEquals(found.hits.map(h => h.session.id -> h.session.view).toSet, Set(s.session -> view), s"$name: the shared search for '$word'")
      val rows = listed(d.archiveIndex, card(s"mode:lexical $word"), p.owner).rows
      assertEquals(rows.map(r => (r.head.id, r.head.revision, r.publishedView, r.matchedView)).toSet,
        Set[(UUID, Int, Option[ContentView], Option[ContentView])]((s.session, revision, Some(view), Some(view))), s"$name: the Table for '$word'")
    }
    third.fold(s.script.missing)(_.missing).foreach { word =>
      assertEquals(d.search.search(p.owner, lexicalFor(word), None).total, 0, s"$name: the shared search for '$word'")
      assert(listed(d.archiveIndex, card(s"mode:lexical $word"), p.owner).rows.isEmpty, s"$name: the Table for '$word'")
    }
  }

  private def verb(path: String, name: String, arguments: String*): (Boolean, Vector[String]) = {
    val printed = Vector.newBuilder[String]
    val ok = DarkStoreProcess.command(path, StoreModules.production, StoreLaunch.Command(name, arguments.toList), EmbeddingIdentity.Watch.production,
      line => { printed += line; () }).unsafeRunSync()
    ok -> printed.result()
  }

  /** The third publication is the store's own and incremental: its preparation named the IMPORTED head as the one it replaces (and, for
    * a carried window, as the donor of the carried range), and it installed. */
  private def incremental(w: StoreCommand.World, p: Plant, d: ClickHouseSelectedFixture): Unit = p.stories.foreach { s => s.script.third.foreach { t =>
    val generation = d.reads.session(p.owner, s.session).view.generationId.getOrElse(fail(s"${s.script.name}: nothing is published"))
    val attempt = w.f.engine().read(view => ClickHousePiecesJournal.read(view).latest(PiecesPreparationJournal.Key(s.session, generation))).unsafeRunSync()
      .getOrElse(fail(s"${s.script.name}: no preparation of the third generation"))
    val indexed = attempt.binding.indexed.getOrElse(fail(s"${s.script.name}: the third generation holds no index binding"))
    val imported = s.info.view.generationId.getOrElse(fail("no imported generation"))
    println(s"  ${s.script.name}: third generation $generation expects ${indexed.expected.map(_.pin.version.take(8))} (imported $imported), carry parent ${indexed.carryParent.map(_.version.take(8))}")
    assert(indexed.expected.exists(_.pin.version.startsWith(imported.toString)), s"${s.script.name}: the third preparation did not replace the imported head")
    assertEquals(indexed.carryParent.nonEmpty, t.carried, s"${s.script.name}: carry from the imported head")
    attempt.receipt match {
      case Some(PiecesPreparationJournal.Receipt.Installed(_)) => ()
      case other => fail(s"${s.script.name}: the third publication is not installed: $other")
    }
  }}

  private def verbs(path: String): Unit =
    Vector("search-fill" -> Nil, "search-verify" -> List("pieces"), "search-verify-held" -> Nil).foreach { (name, arguments) =>
      val (ok, lines) = verb(path, name, arguments*)
      println(s"  ClickHouse $name ${arguments.mkString(" ")}: ${if (ok) "clean" else "a finding"}; ${lines.size} lines")
      assert(ok, s"$name found: ${lines.mkString(" | ")}")
    }

  /** The import is served twice, the second time by a store opened after the first was released, and read through both
    * handles; then the strict verbs run on it. Then, through the product's own doors of the served store, a third revision of
    * each session that has one is ingested and published (the worker, over the store's own archive): the native switch
    * replaces the imported head; the verbs report no finding, and the next serving finds the session by a word that only the
    * third revision holds. */
  protected def serve(w: StoreCommand.World, p: Plant): Unit = {
    val config = ClickHouseSelectedFixture.settings(w.cfg)
    ClickHouseSelectedFixture.file(config, w.f.db.endpoint, None) { path =>
      ClickHouseSelectedFixture.serve(path).use(running => IO.blocking(check(running.root, p, "first serving"))).unsafeRunSync()
      ClickHouseSelectedFixture.serve(path).use(running => IO.blocking(check(running.root, p, "second serving"))).unsafeRunSync()
      verbs(path)
      if (p.stories.exists(_.script.third.nonEmpty)) {
        ClickHouseSelectedFixture.serve(path).use(running => IO.blocking {
          val worker = ModelFixtures.worker(running.root.archive, new PublicationFixtures.Scripted, new PublicationFixtures.Vectors, config, logstage.IzLogger())
          p.stories.foreach { s => s.script.third.foreach { t =>
            val base = ingestion(t.messages, Some(s.info.source), s.info.revision)
            val request = base.copy(metadata = base.metadata.copy(title = s.script.name, tags = s.script.revisions.last.tags))
            assertEquals(running.root.archive.ingest(p.owner, request).sessionId, s.session)
          }}
          while (worker.once.unsafeRunSync()) ()
        }).unsafeRunSync()
        verbs(path)
        ClickHouseSelectedFixture.serve(path).use(running => IO.blocking {
          check(running.root, p, "after the third revision", afterThird = true)
          incremental(w, p, running.root)
        }).unsafeRunSync()
        verbs(path)
      }
    }
  }

  /** The importer's refusal of a manifest that still names the head the source replaced: a copy of a real sealed installation that was
    * admitted, given a `previous`, is refused by its code. */
  private def pinned(): Unit = {
    val real = sealedInstallation.getOrElse(fail("the observation saw no installation"))
    ClickHouseTransferSearchPiecesRows.admissible(real)
    val head = real.binding.getOrElse(fail("a sealed installation has no binding"))
    assertEquals(head.previous, None, "the exporter seals no previous")
    val earlier = IndexId(real.id.namespace, real.id.session, IndexSubject.Publication(UUID.randomUUID()), real.id.version)
    val refused = intercept[TransferFailure](ClickHouseTransferSearchPiecesRows.admissible(real.copy(binding = Some(head.copy(previous = Some(earlier))))))
    assertEquals(refused.code, Refusal.UnrepresentableStaging)
  }

  /** The archive of `scripts` through the real command to Complete, then served, searched and walked. */
  protected def moved(scripts: List[Script]): Unit = Pair.postgres { base =>
    // One configuration for the source, the command and the launcher's file (whose rendering has the default `indexing`).
    val enabled = base.copy(indexingPolicy = base.indexingPolicy.copy(defaultEnabled = true))
    println(s"  the launcher's file states the configuration: ${Try(IdentityCases.declaredFile(ClickHouseSelectedFixture.settings(enabled))).fold(e => s"no ($e)", _ => "yes")}")
    Pair.started(enabled) { db =>
      val p = plant(enabled, db, scripts)
      val pg = walk(enabled)
      val names = p.stories.map(s => s.session -> s.script.name).toMap
      ClickHouseFixture { f => TransferCommandTestInputs.scratch { dir =>
        val w = new StoreCommand.World(enabled, db, f, dir)
        try {
          val ran = w.invoke("run", via = release(names))
          same((ran.code, ran.refusal), (0, None), ran.text)
          w.decision()
          pinned()
          serve(w, p)
          same(pg.map(_._2), Vector(0, 0), s"PostgreSQL's walk of the same state: $pg")
        } finally Using.resource(Files.walk(dir))(_.sorted(java.util.Comparator.reverseOrder[Path]()).iterator().asScala.filter(_ != dir).toVector).foreach(Files.delete)
      }}
    }
  }

  // ---- the histories ----------------------------------------------------------------------------------------------------

  private def first(word: String) = List(message("n0-alpha", 0, s"harbor$word one"))
  protected val append: Script = Script("append", List(
    Rev(first("app"), List("red"), publish = true),
    Rev(first("app") :+ message("n1-delta", 1, "falconapp two"), List("red"), publish = true)), List("harborapp", "falconapp"), Nil,
    Some(Third(first("app") :+ message("n1-delta", 1, "falconapp two") :+ message("n2-eps", 2, "zephyrapp three"), List("harborapp", "falconapp", "zephyrapp"), Nil)))
  protected val retag: Script = Script("retag", List(
    Rev(first("ret"), List("red"), publish = true),
    Rev(first("ret") :+ message("n1-delta", 1, "falconret two"), List("blue"), publish = true)), List("harborret", "falconret"), Nil,
    Some(Third(first("ret") :+ message("n1-delta", 1, "falconret two") :+ message("n2-eps", 2, "zephyrret three"), List("harborret", "falconret", "zephyrret"), Nil)))
  protected val replace: Script = Script("replace", List(
    Rev(first("rep"), List("red"), publish = true),
    Rev(List(message("n0-omega", 0, "quartzrep two")), List("red"), publish = true)), List("quartzrep"), List("harborrep"),
    Some(Third(List(message("n0-omega", 0, "quartzrep two"), message("n1-eps", 1, "zephyrrep three")), List("quartzrep", "zephyrrep"), List("harborrep"))))
  // A full first window: the padding of a message holds more fragments than the first window takes, so the child carries the first window's pieces.
  private val padded = List(message("n0-alpha", 0, "harborcar one"), message("n1-beta", 1, "meadowcar two"),
    message("c2", 2, "\u0001" * (11 * ProblemPassages.maximumFragmentBytes)), message("n3-gamma", 3, "quartzcar three"))
  protected val carried: Script = Script("carry", List(
    Rev(padded, List("red"), publish = true),
    Rev(padded :+ message("n4-delta", 4, "falconcar four"), List("red"), publish = true)), List("harborcar", "meadowcar", "quartzcar", "falconcar"), Nil,
    Some(Third(padded :+ message("n4-delta", 4, "falconcar four") :+ message("n5-eps", 5, "zephyrcar five"), List("harborcar", "meadowcar", "quartzcar", "falconcar", "zephyrcar"), Nil, carried = true)))
  protected val single: Script = Script("single", List(
    Rev(List(message("n0-alpha", 0, "harboronerev one"), message("n1-beta", 1, "meadowonerev two")), List("red"), publish = true)), List("harboronerev", "meadowonerev"), Nil)
  protected val waiting: Script = Script("waiting", List(
    Rev(List(message("n0-alpha", 0, "harborwait one"), message("n1-beta", 1, "meadowwait two")), List("red"), publish = true),
    Rev(List(message("n0-alpha", 0, "harborwait one"), message("n1-beta", 1, "meadowwait two"), message("n2-delta", 2, "falconwait three")), List("red"), publish = false)),
    List("harborwait", "meadowwait"), List("falconwait"))
}

/** An append and an append that changed the session's tags: one transfer, two sessions. */
final class PostgresToClickHouseRepublishedSessionTest extends munit.FunSuite with Republished {
  // PROVISIONAL (ruling D, 15 Dec): replaced by the coordinator at the merge from the measured time.
  override val munitTimeout: Duration = 20.minutes

  test("sessions published twice (an append, an append with other tags) are moved by the real command to Complete and served by the selected launcher") {
    timed("republished sessions") { moved(List(append, retag)) }
  }
}

/** A replacement of the content, with the histories the importer admitted before beside it: one published revision, and a second
  * revision that is ingested and not published. */
final class PostgresToClickHouseRepublishedReplacementTest extends munit.FunSuite with Republished {
  // PROVISIONAL (ruling D, 15 Dec): replaced by the coordinator at the merge from the measured time.
  override val munitTimeout: Duration = 20.minutes

  test("a replacement of the content and the admitted controls are moved by the real command to Complete and served by the selected launcher") {
    timed("replacement and controls") { moved(List(replace, single, waiting)) }
  }
}

/** An append over a full first window: the child carries the first window's pieces. */
final class PostgresToClickHouseRepublishedWindowTest extends munit.FunSuite with Republished {
  // PROVISIONAL (ruling D, 15 Dec): replaced by the coordinator at the merge from the measured time.
  override val munitTimeout: Duration = 20.minutes

  test("an incremental child that carries the first window's pieces is moved by the real command to Complete and served by the selected launcher") {
    timed("carried window") { moved(List(carried)) }
  }
}
