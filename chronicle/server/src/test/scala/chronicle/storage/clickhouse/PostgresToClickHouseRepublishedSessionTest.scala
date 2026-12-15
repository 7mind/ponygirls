package chronicle.storage.clickhouse

import cats.effect.{IO, Resource}
import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.PiecesPreparationJournal as J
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
import ponygirls.retrieval.ManifestVectorForm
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
  /** The next publication of a session, made through the ClickHouse product's own doors after the import was served: a third revision
    * (all its messages) that is ingested and published, or, for a session whose second revision was waiting, that publication itself
    * (`ingest = false`: the worker publishes the imported job). The words that the session is found by afterwards and those that it is not.
    * `child`: the third revision appends to the imported one, so the third generation's lineage parent is the imported generation. */
  protected final case class Third(messages: List[chronicle.api.Message], found: List[String], missing: List[String], carried: Boolean = false, ingest: Boolean = true, revision: Int = 3, child: Boolean = false)
  /** The session as PostgreSQL's product answers after the whole history. */
  protected final case class Story(script: Script, session: UUID, info: SessionInfo, first: ContentView)
  protected final case class Plant(owner: String, stories: Vector[Story])

  protected def choose(db: Database, config: Config, user: String, choice: IndexingChoice): Unit =
    db.transaction(c => IndexingPreferenceSql.store(c, IndexingService.Chronicle, config.indexingPolicy).setChoice(user, choice))

  /** The product writes the archive: ingest, the in-process worker publishes (scripted annotator, a vector for each text), the
    * owner chose indexing, the default `text` space. Scripts whose last revision is not published go last. */
  protected def plant(enabled: Config, db: Database, scripts: List[Script], text: Boolean = true): Plant = {
    val form = PostgresAdapter.stored(db, enabled)
    assert(form.isInstanceOf[StoredVector.Text] == text, s"the space is in the form $form")
    val archive = new PostgresArchive(db, enabled)
    val worker = ModelFixtures.worker(archive, new PublicationFixtures.Scripted, new PublicationFixtures.Vectors, enabled, logstage.IzLogger())
    val owner = enabled.users.head.id
    choose(db, enabled, owner, IndexingChoice.Enable)
    val firsts = scala.collection.mutable.Map.empty[UUID, ContentView]
    val ids = scripts.map { script =>
      var at = Option.empty[(UUID, chronicle.api.SourceIdentity, Int)]
      script.revisions.foreach { r =>
        val base = ingestion(r.messages, at.map(_._2), at.fold(0)(_._3))
        val request = base.copy(metadata = base.metadata.copy(title = script.name, tags = r.tags))
        val receipt = archive.ingest(owner, request)
        at = Some((receipt.sessionId, request.source, receipt.revision))
        if (r.publish) while (worker.once.unsafeRunSync()) ()
        if (receipt.revision == 1) firsts(receipt.sessionId) = archive.session(owner, receipt.sessionId).view
      }
      at.get._1
    }
    Plant(owner, scripts.zip(ids).toVector.map { (script, id) =>
      val info = archive.session(owner, id)
      val published = script.revisions.lastIndexWhere(_.publish) + 1
      assertEquals((info.revision, info.indexedRevision), (script.revisions.size, Some(published)), s"the history of ${script.name} did not happen in PostgreSQL")
      Story(script, id, info, firsts(id))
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
      case Some(t) =>
        // The publication detail names the generation that the native switch installed, not the imported one.
        assertEquals((ch.view.revision, ch.revision, ch.indexedRevision), (t.revision, t.revision, Some(t.revision)), s"$name: the session after the next publication")
        assert(ch.view.generationId.nonEmpty && ch.view.generationId != pg.view.generationId, s"$name: the publication names ${ch.view}")
    }
    val view = third.fold(pg.view)(_ => ch.view)
    val revision = third.fold(pg.revision)(_.revision)
    third.fold(s.script.found)(_.found).foreach { word =>
      val found = d.search.search(p.owner, lexicalFor(word), None)
      if (third.nonEmpty) println(s"  $name: the shared search for '$word' answers ${found.hits.map(h => h.session.view)}")
      assertEquals(found.hits.map(h => h.session.id -> h.session.view).toSet, Set(s.session -> view), s"$name: the shared search for '$word'")
      val rows = listed(d.archiveIndex, card(s"mode:lexical $word"), p.owner).rows
      assertEquals(rows.map(r => (r.head.id, r.head.revision, r.publishedView, r.matchedView)).toSet,
        Set[(UUID, Int, Option[ContentView], Option[ContentView])]((s.session, revision, Some(view), Some(view))), s"$name: the Table for '$word'")
    }
    // The tags of the installed description, read through the served index: a history that changed the session's tags is found by the
    // tag of its published revision and not by a tag it replaced (`ch.metadata` comes from the revision, not from the index).
    val published = s.script.revisions.filter(_.publish)
    val current = published.last.tags
    published.flatMap(_.tags).distinct.filterNot(current.contains).foreach { old =>
      val word = s.script.found.head
      def tagged(tag: String) = d.search.search(p.owner, SearchQuery(word, SearchMode.Lexical, SearchFilter(None, None, None, None, List(tag)), 10, 0), None)
      current.foreach(tag => assertEquals(tagged(tag).hits.map(h => h.session.id -> h.session.view).toSet, Set(s.session -> view), s"$name: the shared search for '$word' under the tag '$tag'"))
      assertEquals(tagged(old).total, 0, s"$name: the shared search for '$word' under the replaced tag '$old'")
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

  /** The third publication is the store's own and installed over the imported head: its preparation named the IMPORTED head as the one it
    * replaces (and, for a carried window, as the donor of the carried range), and it installed. Where the third revision appends to the
    * imported one (`Third.child`), the third generation's lineage parent is the imported generation. */
  private def incremental(w: StoreCommand.World, p: Plant, d: ClickHouseSelectedFixture): Unit = p.stories.foreach { s => s.script.third.foreach { t =>
    val generation = d.reads.session(p.owner, s.session).view.generationId.getOrElse(fail(s"${s.script.name}: nothing is published"))
    val attempt = w.f.engine().read(view => ClickHousePiecesJournal.read(view).latest(PiecesPreparationJournal.Key(s.session, generation))).unsafeRunSync()
      .getOrElse(fail(s"${s.script.name}: no preparation of the third generation"))
    val indexed = attempt.binding.indexed.getOrElse(fail(s"${s.script.name}: the third generation holds no index binding"))
    val imported = s.info.view.generationId.getOrElse(fail("no imported generation"))
    println(s"  ${s.script.name}: third generation $generation expects ${indexed.expected.map(_.pin.version.take(8))} (imported $imported), carry parent ${indexed.carryParent.map(_.version.take(8))}")
    assert(indexed.expected.exists(_.pin.version.startsWith(imported.toString)), s"${s.script.name}: the third preparation did not replace the imported head")
    assertEquals(indexed.carryParent.nonEmpty, t.carried, s"${s.script.name}: carry from the imported head")
    if (t.child) {
      val row = w.f.engine().read(v => v.get(GenRow.kind.name, GenRow.key(s.session, generation)).map(GenRow.value)).unsafeRunSync()
        .getOrElse(fail(s"${s.script.name}: no generation row of the third generation"))
      assertEquals(row.parent, Some(imported), s"${s.script.name}: the lineage parent of the third generation")
    }
    attempt.receipt match {
      case Some(PiecesPreparationJournal.Receipt.Installed(_)) => ()
      case other => fail(s"${s.script.name}: the third publication is not installed: $other")
    }
  }}

  /** The verbs that an import must answer clean: the verification of the heads and the pieces, and of the pieces alone. (The held
    * verifier and the fill's held walk are not run here: they call every imported publication damaged, a known defect with its own
    * unit, and nothing in this suite pins it.) */
  protected def strictVerbs: Vector[(String, List[String])] = Vector("search-verify" -> Nil, "search-verify" -> List("pieces"))

  /** The strict verbs, each answered: nothing found, or what was found (a finding, or a failure with the point that the held reading
    * names when it is the held reading that refuses). */
  private def verbs(path: String): Vector[String] =
    strictVerbs.flatMap { (name, arguments) =>
      scala.util.Try(verb(path, name, arguments*)) match {
        case scala.util.Success((true, lines)) => println(s"  ClickHouse $name ${arguments.mkString(" ")}: clean; ${lines.size} lines"); None
        case scala.util.Success((false, lines)) => println(s"  ClickHouse $name ${arguments.mkString(" ")}: a finding: ${lines.mkString(" | ")}"); Some(s"$name found: ${lines.mkString(" | ")}")
        case scala.util.Failure(error) =>
          val (stage, _, cause) = ponygirls.runtime.StartFailure.unstage(error)
          cause match {
            case n: ClickHouseHeldReading.NeedsSecondLook =>
              val at = n.at
              println(s"  ClickHouse $name: the held reading refused at $stage: step ${at.step}, damage ${at.damage}, session ${at.id}, walked published ${at.source.flatMap(_.published)}, " +
                s"point ${at.point}, ordinary attempt ${at.ordinary.map(a => (a.number, a.state, a.receipt))}, restore row ${at.restore.nonEmpty}")
            case other => println(s"  ClickHouse $name: failed at $stage: $other")
          }
          Some(s"$name failed at $stage: $cause")
      }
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
      var findings = verbs(path)
      if (p.stories.exists(_.script.third.nonEmpty)) {
        ClickHouseSelectedFixture.serve(path).use(running => IO.blocking {
          val worker = ModelFixtures.worker(running.root.archive, new PublicationFixtures.Scripted, new PublicationFixtures.Vectors, config, logstage.IzLogger())
          p.stories.foreach { s => s.script.third.filter(_.ingest).foreach { t =>
            val base = ingestion(t.messages, Some(s.info.source), s.info.revision)
            val request = base.copy(metadata = base.metadata.copy(title = s.script.name, tags = s.script.revisions.last.tags))
            assertEquals(running.root.archive.ingest(p.owner, request).sessionId, s.session)
          }}
          while (worker.once.unsafeRunSync()) ()
        }).unsafeRunSync()
        findings ++= verbs(path)
        ClickHouseSelectedFixture.serve(path).use(running => IO.blocking {
          check(running.root, p, "after the third revision", afterThird = true)
          incremental(w, p, running.root)
        }).unsafeRunSync()
        findings ++= verbs(path)
      }
      assert(findings.isEmpty, findings.mkString("; "))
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


  // ---- the seed comparison: the imported search state beside a natively republished one ----------------------------------------

  private val uuidText = "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}".r
  private def normalized(text: String, roles: Map[String, String]): String =
    "[0-9a-f]{64}".r.replaceAllIn(uuidText.replaceAllIn(text, m => java.util.regex.Matcher.quoteReplacement(roles.getOrElse(m.matched, "<uuid>"))), "<digest>")

  /** What a store holds of the search state of `session` (named `name`): the generation rows, the pieces journal's attempts, the
    * pieces namespace's heads and the published chunks, each with the ids that differ between two stores replaced by roles and the
    * digests (of content that carries those ids) by a mark. */
  protected final case class Seed(name: String, rows: Vector[StoredGeneration], attempts: Vector[J.Attempt], heads: Vector[String], chunks: Vector[String], roles: Map[String, String], current: UUID)

  /** The same JSON with its members in key order: two stores print one cut with its members in another order. */
  protected def canonical(j: Json): Json = j.arrayOrObject(j, a => Json.fromValues(a.map(canonical)), o => Json.fromFields(o.toList.sortBy(_._1).map((k, v) => k -> canonical(v))))

  protected def seedOf(f: ClickHouseFixture, config: Config, owner: String, name: String, session: UUID): Seed = {
    val engine = f.engine()
    val gens = engine.read(v => v.range(GenRow.kind.page()(None, 100)).map(GenRow.value)).unsafeRunSync().filter(_.source == session).sortBy(_.revision)
    // A root's lineage is its own id: a generation's role wins over its lineage's, so that two roots of one session have two roles.
    val roles = Map(session.toString -> name) ++ gens.flatMap(g => Option(g.lineage).map(l => l.toString -> s"$name.lineage")) ++
      gens.map(g => g.id.toString -> s"$name.g${g.revision}")
    val attempts = engine.read(v => v.range(ClickHousePiecesJournalRows.kind.page()(None, 100)).map(ClickHousePiecesJournalRows.value)).unsafeRunSync()
      .filter(_.key.session == session).sortBy(a => (gens.find(_.id == a.key.candidate).fold(0)(_.revision), a.number))
    val index = new ponygirls.retrieval.clickhouse.ClickHouseRetrieval(SessionProjection.piecesNamespace, None, 1, None, ponygirls.retrieval.RetrievalLayout.Manifest)
    val heads = engine.read(v => index.reads(v).manifestRecords(None, 100).toVector).unsafeRunSync().filter(_.source == session.toString)
    val store = f.storage(f.engine(), config)
    val view = store.session(owner, session).view
    val chunks = store.pageChunks(owner, session, 0, 100, Some(view)).chunks
    Seed(name, gens, attempts, heads.map(h => normalized(h.toString, roles)),
      chunks.map(c => normalized(c.copy(score = 0.0).toString, roles)).sorted.toVector, roles, gens.maxBy(_.revision).id)
  }

  /** The history of `script` written through the ClickHouse product's own doors on a database of its own: each revision is
    * ingested and published by the in-process worker. Returns the session. */
  protected def writtenNatively(f: ClickHouseFixture, config: Config, owner: String, script: Script): UUID = {
    val settings = ClickHouseSelectedFixture.settings(config)
    ClickHouseSelectedFixture.prepare(settings, f.db.endpoint)
    ClickHouseSelectedFixture.file(settings, f.db.endpoint, None) { path =>
      var at = Option.empty[(UUID, chronicle.api.SourceIdentity, Int)]
      script.revisions.foreach { r =>
        ClickHouseSelectedFixture.serve(path).use(running => IO.blocking {
          val worker = ModelFixtures.worker(running.root.archive, new PublicationFixtures.Scripted, new PublicationFixtures.Vectors, settings, logstage.IzLogger())
          val base = ingestion(r.messages, at.map(_._2), at.fold(0)(_._3))
          val request = base.copy(metadata = base.metadata.copy(title = script.name, tags = r.tags))
          val receipt = running.root.archive.ingest(owner, request)
          at = Some((receipt.sessionId, request.source, receipt.revision))
          if (r.publish) while (worker.once.unsafeRunSync()) ()
        }).unsafeRunSync()
        assert(verbs(path).isEmpty, "a verb found something on the native store")
      }
      at.get._1
    }
  }

  /** Imported against native: the generation rows, the pieces journal's attempts, the heads of the pieces namespace and the Archive's
    * published chunks of one session, written once through PostgreSQL and the real command and once through the ClickHouse product's
    * own doors, with the ids that differ between two stores replaced by roles. NOT compared: the stage rows of the pieces namespace
    * (`retrieval.stage-range`, `-attempt`, `-version`, `-piece-id`), `retrieval_manifest_chunks_v3` (terms, vectors, slots) and the
    * lineage's segment and batch rows; nor the attempts' and heads' content digests, which carry piece ids. The pair digest, which
    * carries none, is compared as a field. The differences, each asserted where it is named:
    *  - ruling J: the installed record of a later publication names, natively, the head it replaced (`expected`) and, for a carried
    *    child, the carry parent; the import holds neither, and holds no attempt of the replaced publication (the manifest carries the
    *    current installation only). `.local/ip1/READERS.md`: nothing reads them once the installation completed.
    *  - Q651 and `ClickHouseTransferGenerationVectorForm.decide`: the import of a default `text` space marks the installed generation,
    *    its attempt and its head Float16; a native store is Float32. Pinned at those places, and nowhere else.
    *  - ruling N: the members of the generation's cut are equal as parsed values; the order of their keys in the stored text is not
    *    compared (no reader compares it across stores: the held inventory commits to the re-encoded body of one store's own rows).
    *  - ruling O (G2), a root published over a root only: the installed generation's attempt holds no `binding.pointer` on the import
    *    (`ClickHouseTransferSearchPiecesPromotion.seeded` stores the generation's parent, and a root has none) and, natively, the
    *    generation that was published before. Asserted by role, then left out of the comparison of the attempts. By reading (ruling O
    *    point 2, `.local/ip1/READERS.md`) a reader of an installed attempt uses the pointer only against the generation's parent
    *    (`ClickHouseManifestSearch`: `gen.parent.forall(binding.pointer.contains)`, true for a root). Any other difference of that
    *    history is not ruled and is not pinned.
    *  - OPEN POINT (ruling N): the staged label of a claimed attempt is the generation id on the import (what the importer's readback
    *    requires) and a stage digest natively. Not pinned as expected: the two facts are asserted and the field is left out of the
    *    comparison of the attempts. */
  protected def compareSeed(imported: Seed, native: Seed, carried: Boolean, rootOverRoot: Boolean = false): Unit = {
    def show(label: String, a: Vector[String], b: Vector[String]): Unit =
      if (a != b) println(s"  seed $label differs:\n    imported: ${a.mkString("\n              ")}\n    native:   ${b.mkString("\n              ")}")
    def stripped(a: J.Attempt): J.Attempt = a.copy(binding = a.binding.copy(indexed = a.binding.indexed.map(_.copy(expected = None, carryParent = None))))
    // Ruling J: the attempt of the replaced publication is natively kept, never imported.
    val replaced = native.attempts.filterNot(_.key.candidate == native.current)
    assert(replaced.nonEmpty && replaced.forall(_.receipt.exists(_.isInstanceOf[J.Receipt.Installed])), "the native store keeps no attempt of the replaced publication")
    assert(imported.attempts.nonEmpty && imported.attempts.forall(_.key.candidate == imported.current), "an imported attempt names a replaced publication")
    // Q651: the half form, at its exact places.
    val half = ManifestVectorForm.Float16; val single = ManifestVectorForm.Float32
    assertEquals(imported.rows.filter(_.pieceForm == half).map(_.id), Vector(imported.current), "the generations the import marks")
    assert(native.rows.forall(_.pieceForm == single), "a native generation is marked")
    assert(imported.attempts.forall(_.binding.indexed.exists(_.form == half)) && native.attempts.forall(_.binding.indexed.forall(_.form == single)), "the attempts' form")
    assert(imported.heads.nonEmpty && imported.heads.forall(_.split("Float16", -1).length == 2) && !native.heads.exists(_.contains("Float16")), "the heads' mode")
    assert(!(imported.chunks ++ native.chunks).exists(_.contains("Float16")), "a published chunk names the half form")
    def unhalf(a: J.Attempt): J.Attempt = a.copy(binding = a.binding.copy(indexed = a.binding.indexed.map(_.copy(form = single))))
    // The OPEN POINT: the staged label of a claimed attempt (two checkable facts, no expected value).
    def staged(a: J.Attempt): Option[String] = a.binding.origin match { case J.Origin.Claimed(_, _, _, label) => Some(label); case _ => None }
    def unstaged(a: J.Attempt): J.Attempt = a.copy(binding = a.binding.copy(origin = a.binding.origin match {
      case J.Origin.Claimed(job, run, fence, _) => J.Origin.Claimed(job, run, fence, "")
      case other => other
    }))
    assert(imported.attempts.forall(a => staged(a).contains(a.key.candidate.toString)), "an imported attempt's staged label is not its generation id")
    assert(native.attempts.forall(a => staged(a).exists(label => Try(UUID.fromString(label)).isFailure)), "a native attempt's staged label is a generation id")
    val nativeCurrent = native.attempts.filter(_.key.candidate == native.current)
    // Ruling O (G2): the pointer of a root published over a root. Both generations are roots; the native attempt of the installed one
    // names the FIRST, which the roles tell apart from the installed one.
    def unpointed(a: J.Attempt): J.Attempt = if (rootOverRoot) a.copy(binding = a.binding.copy(pointer = None)) else a
    if (rootOverRoot) {
      assert(imported.rows.size == 2 && native.rows.size == 2 && (imported.rows ++ native.rows).forall(_.parent.isEmpty), "a root over a root: the generations' parents")
      val first = native.rows.minBy(_.revision).id
      assertNotEquals(first, native.current, "the first generation is the installed one")
      assert(imported.attempts.nonEmpty && imported.attempts.forall(_.binding.pointer.isEmpty), "an imported attempt of the installed generation holds a pointer")
      assert(nativeCurrent.nonEmpty && nativeCurrent.forall(_.binding.pointer.contains(first)), "the native pointer does not name the first generation")
      assert(nativeCurrent.forall(_.binding.pointer.map(p => native.roles(p.toString)).contains(s"${native.name}.g1")), "the role of the native pointer is not the first generation's")
    }
    // The pair digest of the installed description carries no id of a store: a field, not blanked.
    def pairs(a: J.Attempt) = a.binding.indexed.map(i => (i.pairCount, i.pairDigest))
    assert(imported.attempts.forall(a => pairs(a).nonEmpty), "an imported attempt holds no pair digest")
    assertEquals(imported.attempts.map(pairs), nativeCurrent.map(pairs), "the pair digest and count of the installed description")
    // Ruling N: the cut as a parsed value (members in key order), then every other member of the generation rows.
    def cuts(rows: Vector[StoredGeneration], roles: Map[String, String]) = rows.map(g => g.cut.map(c => normalized(canonical(c).noSpaces, roles)))
    def generations(rows: Vector[StoredGeneration], roles: Map[String, String]) = rows.map(g => normalized(g.copy(cut = None, pieceForm = single).toString, roles))
    val importedAttempts = imported.attempts.map(a => normalized(unstaged(unhalf(a)).toString, imported.roles))
    val nativeAttempts = nativeCurrent.map(a => normalized(unstaged(unpointed(stripped(a))).toString, native.roles))
    val importedHeads = imported.heads.map(_.replace("Float16", "Float32"))
    show("generation rows", generations(imported.rows, imported.roles), generations(native.rows, native.roles))
    show("journal attempts (the native ones without expected and carry parent, and for a root over a root without the pointer)", importedAttempts, nativeAttempts)
    show("heads", importedHeads, native.heads)
    show("published chunks", imported.chunks, native.chunks)
    // Ruling J, both ways: absent on every imported attempt, present on every later native one.
    assert(imported.attempts.forall(a => a.binding.indexed.forall(i => i.expected.isEmpty && i.carryParent.isEmpty)), "an imported installed record names a head")
    val later = native.attempts.filter(a => a.binding.revision >= 2)
    assert(later.nonEmpty && later.forall(_.binding.indexed.exists(_.expected.nonEmpty)), "a native later publication does not name the head it replaced")
    assertEquals(later.exists(_.binding.indexed.exists(_.carryParent.nonEmpty)), carried, "carry parent of the native child")
    assertEquals(cuts(imported.rows, imported.roles), cuts(native.rows, native.roles), "the members of the generations' cuts")
    assertEquals(generations(imported.rows, imported.roles), generations(native.rows, native.roles), "generation rows")
    assertEquals(importedAttempts, nativeAttempts, "pieces journal attempts")
    assertEquals(importedHeads, native.heads, "heads of the pieces namespace")
    assertEquals(imported.chunks, native.chunks, "published chunks")
  }

  protected def seeded(script: Script, carried: Boolean, rootOverRoot: Boolean = false): Unit = Pair.postgres { base =>
    val enabled = base.copy(indexingPolicy = base.indexingPolicy.copy(defaultEnabled = true))
    Pair.started(enabled) { db =>
      val p = plant(enabled, db, List(script))
      val story = p.stories.head
      ClickHouseFixture { importedStore => TransferCommandTestInputs.scratch { dir =>
        val w = new StoreCommand.World(enabled, db, importedStore, dir)
        try {
          val ran = w.invoke("run")
          same((ran.code, ran.refusal), (0, None), ran.text)
          w.decision()
          val imported = seedOf(importedStore, enabled, p.owner, script.name, story.session)
          ClickHouseFixture { nativeStore =>
            val session = writtenNatively(nativeStore, enabled, p.owner, script)
            val native = seedOf(nativeStore, enabled, p.owner, script.name, session)
            compareSeed(imported, native, carried, rootOverRoot)
            // The values the equal heads and chunks hold, for the root over a root: the installed head names the second generation and the
            // published chunks hold the replacing content, and not the replaced.
            if (rootOverRoot) {
              assert(imported.heads.nonEmpty && imported.heads.forall(h => h.contains(s"${script.name}.g2") && !h.contains(s"${script.name}.g1")), s"the heads: ${imported.heads}")
              assert(imported.chunks.nonEmpty, "no published chunk")
              script.found.foreach(word => assert(imported.chunks.exists(_.contains(word)), s"no published chunk holds '$word'"))
              script.missing.foreach(word => assert(!imported.chunks.exists(_.contains(word)), s"a published chunk holds '$word'"))
            }
          }
        } finally Using.resource(Files.walk(dir))(_.sorted(java.util.Comparator.reverseOrder[Path]()).iterator().asScala.filter(_ != dir).toVector).foreach(Files.delete)
      }}
    }
  }

  // ---- the histories ----------------------------------------------------------------------------------------------------

  private def first(word: String) = List(message("n0-alpha", 0, s"harbor$word one"))
  protected val append: Script = Script("append", List(
    Rev(first("app"), List("red"), publish = true),
    Rev(first("app") :+ message("n1-delta", 1, "falconapp two"), List("red"), publish = true)), List("harborapp", "falconapp"), Nil,
    Some(Third(first("app") :+ message("n1-delta", 1, "falconapp two") :+ message("n2-eps", 2, "zephyrapp three"), List("harborapp", "falconapp", "zephyrapp"), Nil, child = true)))
  protected val retag: Script = Script("retag", List(
    Rev(first("ret"), List("red"), publish = true),
    Rev(first("ret") :+ message("n1-delta", 1, "falconret two"), List("blue"), publish = true)), List("harborret", "falconret"), Nil,
    Some(Third(first("ret") :+ message("n1-delta", 1, "falconret two") :+ message("n2-eps", 2, "zephyrret three"), List("harborret", "falconret", "zephyrret"), Nil)))
  protected val replace: Script = Script("replace", List(
    Rev(first("rep"), List("red"), publish = true),
    Rev(List(message("n0-omega", 0, "quartzrep two")), List("red"), publish = true)), List("quartzrep"), List("harborrep"),
    Some(Third(List(message("n0-omega", 0, "quartzrep two"), message("n1-eps", 1, "zephyrrep three")), List("quartzrep", "zephyrrep"), List("harborrep"))))
  // Its own next publication, which carries from the imported head, is handed over RED (`.local/ip1/handover/1-carried-third-publication/`).
  // A full first window: the padding of a message holds more fragments than the first window takes, so the child carries the first window's pieces.
  private val padded = List(message("n0-alpha", 0, "harborcar one"), message("n1-beta", 1, "meadowcar two"),
    message("c2", 2, "\u0001" * (11 * ProblemPassages.maximumFragmentBytes)), message("n3-gamma", 3, "quartzcar three"))
  // The third revision is the store's own publication over the imported carried child: an incremental child of the imported generation
  // that does NOT carry its pieces. A carry needs the parent's stored vector form to equal the publication's (`PiecesCarry.proven`), and
  // a text-form import holds the half form: the first native publication after such an import rewrites the pieces (a named property).
  protected val carried: Script = Script("carry", List(
    Rev(padded, List("red"), publish = true),
    Rev(padded :+ message("n4-delta", 4, "falconcar four"), List("red"), publish = true)), List("harborcar", "meadowcar", "quartzcar", "falconcar"), Nil,
    Some(Third(padded :+ message("n4-delta", 4, "falconcar four") :+ message("n5-eps", 5, "zephyrcar five"),
      List("harborcar", "meadowcar", "quartzcar", "falconcar", "zephyrcar"), Nil, child = true)))
  protected val single: Script = Script("single", List(
    Rev(List(message("n0-alpha", 0, "harboronerev one"), message("n1-beta", 1, "meadowonerev two")), List("red"), publish = true)), List("harboronerev", "meadowonerev"), Nil)
  protected val waiting: Script = Script("waiting", List(
    Rev(List(message("n0-alpha", 0, "harborwait one"), message("n1-beta", 1, "meadowwait two")), List("red"), publish = true),
    Rev(List(message("n0-alpha", 0, "harborwait one"), message("n1-beta", 1, "meadowwait two"), message("n2-delta", 2, "falconwait three")), List("red"), publish = false)),
    List("harborwait", "meadowwait"), List("falconwait"),
    Some(Third(Nil, List("harborwait", "meadowwait", "falconwait"), Nil, ingest = false, revision = 2)))
}

/** An append and an append that changed the session's tags: one transfer, two sessions. */
final class PostgresToClickHouseRepublishedSessionTest extends munit.FunSuite with Republished {
  // Measured on 15 Dec 2026, largest completed case time: 551.2 s (host load 22 to 52). The limit is three times the largest,
  // rounded up to 15 s.
  override val munitTimeout: Duration = 1665.seconds

  test("sessions published twice (an append, an append with other tags) are moved by the real command to Complete and served by the selected launcher") {
    timed("republished sessions") { moved(List(append, retag)) }
  }
}

/** A replacement of the content, with the histories the importer admitted before beside it: one published revision, and a second
  * revision that is ingested and not published. */
final class PostgresToClickHouseRepublishedReplacementTest extends munit.FunSuite with Republished {
  // Measured on 15 Dec 2026, largest completed case time: 673.0 s (host load 22 to 52). The limit is three times the largest,
  // rounded up to 15 s.
  override val munitTimeout: Duration = 2025.seconds

  test("a replacement of the content and the admitted controls are moved by the real command to Complete and served by the selected launcher") {
    timed("replacement and controls") { moved(List(replace, single, waiting)) }
  }
}

/** An append over a full first window: the child carries the first window's pieces. */
final class PostgresToClickHouseRepublishedWindowTest extends munit.FunSuite with Republished {
  // Measured on 15 Dec 2026, largest completed case time: 435.1 s with the third revision (host load 17 to 28); 423.0 s before it
  // (host load 22 to 52). The limit is three times the largest, rounded up to 15 s.
  override val munitTimeout: Duration = 1320.seconds

  test("an incremental child that carries the first window's pieces is moved by the real command to Complete and served by the selected launcher") {
    timed("carried window") { moved(List(carried)) }
  }
}

/** The importer's seed beside a natively republished session's, for each of four histories (an append, an append with other tags, a
  * replacement of the content, a carried window), each written twice: PostgreSQL then the real command, and the ClickHouse product's own
  * doors on a database of its own. What is compared, and what is not, is in `compareSeed`. */
final class PostgresToClickHouseRepublishedSeedTest extends munit.FunSuite with Republished {
  // Measured on 15 Dec 2026, largest completed case time: 412.0 s; other cases and runs 409.9 s, 393.7 s, 364.0 s, 335.0 s, 315.1 s, 292.4 s
  // and the replacement's 301.2 s (host load 16 to 53). The limit is three times the largest, rounded up to 15 s.
  override val munitTimeout: Duration = 1245.seconds

  test("an imported append: its generation rows, journal attempts, heads and Archive chunks equal a natively republished session's, the named differences apart") {
    timed("seed: append") { seeded(append, carried = false) }
  }

  test("an imported append with other tags: its generation rows, journal attempts, heads and Archive chunks equal a natively republished session's, the named differences apart") {
    timed("seed: retag") { seeded(retag, carried = false) }
  }

  test("an imported replacement of the content (root over root): its generation rows, journal attempts, heads and Archive chunks equal a natively republished session's, the named differences apart") {
    timed("seed: replace") { seeded(replace, carried = false, rootOverRoot = true) }
  }

  test("an imported carried child: its generation rows, journal attempts, heads and Archive chunks equal a natively republished session's, the named differences apart") {
    timed("seed: carried window") { seeded(carried, carried = true) }
  }
}

/** The proof on a staged import (the real command, interrupted at Ready; the target's own stored form changed by an independent
  * engine and read back; `resume` refuses at the readback, before anything is verified or retired): a changed installation
  * description, the replaced content's term in the installed piece, and an installation that names the first generation. The
  * restored target then completes. What is planted of the first revision is that one term inside the second publication's own piece
  * row; a whole first-revision piece row is not planted (see the comment at step 2). */
final class PostgresToClickHouseRepublishedProofTest extends munit.FunSuite with Republished {
  // Measured on 15 Dec 2026, largest completed case time: 397.0 s (host load 22 to 52). The limit is three times the largest,
  // rounded up to 15 s.
  override val munitTimeout: Duration = 1200.seconds

  private def hex(text: String): String = java.util.HexFormat.of().formatHex(text.getBytes(java.nio.charset.StandardCharsets.UTF_8))

  test("a staged republished import refuses a changed description, the replaced content's term in the installed piece and an installation of the first generation before Verified") {
    timed("proof on a staged import") { Pair.postgres { base =>
      val enabled = base.copy(indexingPolicy = base.indexingPolicy.copy(defaultEnabled = true))
      Pair.started(enabled) { db =>
        val story = plant(enabled, db, List(replace)).stories.head
        val second = story.info.view.generationId.get.toString
        val first = story.first.generationId.get.toString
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

            // The newest live control row of `kind` whose body holds `like`, as it is stored.
            def stored(kind: String, like: String): (String, Long, String) = {
              val rows = f.db.rows(s"SELECT key, max(seq) AS last, argMax(body, seq) AS newest, argMax(deleted, seq) AS gone FROM control WHERE kind = '$kind' GROUP BY key HAVING gone = 0 AND newest LIKE '%$like%'")
              assertEquals(rows.size, 1, s"the rows of $kind that hold $like")
              (rows.head.text("key"), rows.head.whole("last"), rows.head.text("newest"))
            }
            def setBody(kind: String, row: (String, Long, String), body: String): Unit = {
              f.db.command(s"ALTER TABLE control UPDATE body = unhex('${hex(body)}') WHERE kind = '$kind' AND key = '${row._1}' AND seq = ${row._2} SETTINGS mutations_sync = 2")
              assertEquals(f.db.rows(s"SELECT body FROM control WHERE kind = '$kind' AND key = '${row._1}' AND seq = ${row._2}").head.text("body"), body, "the plant is not what the store holds")
            }
            def refusedAndUnmoved(what: String, code: Refusal): Unit = {
              val planted = w.head(); val receipts = w.ledger()
              val ran = w.invoke("resume")
              println(s"  $what: refused code ${ran.refusal} kind ${ran.kind} at ${ran.phaseAtRefusal}")
              w.refused(ran, code)
              same(ran.phaseAtRefusal, Some("Readback"))
              same(w.sourceNow(), SourceStanding.Frozen(frozen))
              same(w.targetNow(Some(frozen)), TargetStanding.Reserved(reservation, progress))
              same(w.head(), planted)
              same(w.ledger(), receipts)
              assert(!w.ledger().contains("ch.transfer.verified") && !w.ledger().contains("ch.transfer.complete"))
              w.sanitized(ran)
            }

            // 1. The installation's description: one of its stored pairs changed (the second revision's tag).
            val pages = stored("retrieval.stage-pair-page", "omega")
            setBody("retrieval.stage-pair-page", pages, pages._3.replace("omega", "omegb"))
            refusedAndUnmoved("a changed description", Refusal.ManifestMismatch)
            setBody("retrieval.stage-pair-page", pages, pages._3)

            // 2. The replaced content's term in the installed piece: the second publication's own piece row, its `terms` holding the
            //    first revision's word. NOT a whole first-revision piece row (chunk id, body, vector) beside the correct one: the target
            //    holds no first-revision piece, whose stored form exists only in PostgreSQL's retired generation, so such a row would be
            //    assembled by hand from the chunk codec's columns and a vector in the vector table, and a refusal of it could not be
            //    told from a refusal of a malformed row.
            def terms(from: String, to: String): Unit =
              f.db.command(s"ALTER TABLE retrieval_manifest_chunks_v3 UPDATE terms = arrayMap(t -> if(t = '$from', '$to', t), terms) WHERE has(terms, '$from') SETTINGS mutations_sync = 2")
            def holding(word: String): Long = f.db.rows(s"SELECT count() AS n FROM retrieval_manifest_chunks_v3 WHERE has(terms, '$word')").head.whole("n")
            assertEquals((holding("quartzrep"), holding("harborrep")), (1L, 0L))
            terms("quartzrep", "harborrep")
            assertEquals((holding("quartzrep"), holding("harborrep")), (0L, 1L))
            refusedAndUnmoved("the replaced content's term in the installed piece", Refusal.ManifestMismatch)
            terms("harborrep", "quartzrep")
            assertEquals((holding("quartzrep"), holding("harborrep")), (1L, 0L))

            // 3. An installation that names the first generation: the stored head's version.
            val head = stored("retrieval.stage-head", second)
            setBody("retrieval.stage-head", head, head._3.replace(second, first))
            refusedAndUnmoved("an installation of the first generation", Refusal.ManifestMismatch)
            setBody("retrieval.stage-head", head, head._3)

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
