package chronicle.storage.clickhouse

import cats.effect.{IO, Resource}
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import chronicle.*
import chronicle.PublicationFixtures.{message, request as ingestion}
import chronicle.TransferCommandBindings.{Native, NativeRequest, Opener, Release}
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

/** A session that was published twice (an append, a replacement of its content, an incremental child that carries the first
  * window's pieces), written through PostgreSQL's own product doors, moved to ClickHouse by the real, unsliced
  * `migrate-store` command. The first revision of each is installed in PostgreSQL's pieces index when the second is
  * published; the control sessions are the histories the importer has always admitted (one published revision; a second
  * revision that is ingested and not published).
  *
  * The preflight of the command is observed from the importer's own entrance: the spy reads the frozen export through the
  * exporter's readers before it hands the view to the importer, and prints the three values that the importer's pieces policy
  * compares for each installation (the expectation's description, the installation's description and the importer's
  * projection) and the verdict of the importer's own row check on the installation. It changes nothing: every call goes on
  * to the importer. */
final class PostgresToClickHouseRepublishedSessionTest extends munit.FunSuite {
  // PROVISIONAL (ruling D, 15 Dec): replaced by the coordinator at the merge from the measured time.
  override val munitTimeout: Duration = 20.minutes


  /** The histories, each a session of its own under one owner: what the words of the first and of the second revision are. */
  private final case class Story(name: String, session: UUID, first: String, second: Option[String])

  private def choose(db: Database, config: Config, user: String, choice: IndexingChoice): Unit =
    db.transaction(c => IndexingPreferenceSql.store(c, IndexingService.Chronicle, config.indexingPolicy).setChoice(user, choice))

  /** The product writes the archive: ingest, the in-process worker publishes (scripted annotator, a vector for each text),
    * the owner chose indexing, the default `text` space. */
  private def plant(enabled: Config, db: Database): Vector[Story] = {
    val form = PostgresAdapter.stored(db, enabled)
    assert(form.isInstanceOf[StoredVector.Text], s"a fresh space is not in the form text: $form")
    val archive = new PostgresArchive(db, enabled)
    val worker = ModelFixtures.worker(archive, new PublicationFixtures.Scripted, new PublicationFixtures.Vectors, enabled, logstage.IzLogger())
    val owner = enabled.users.head.id
    choose(db, enabled, owner, IndexingChoice.Enable)
    def publish(): Unit = while (worker.once.unsafeRunSync()) ()
    def put(messages: List[chronicle.api.Message], after: Option[(UUID, chronicle.api.SourceIdentity, Int)], title: String, tags: List[String]) = {
      val base = ingestion(messages, after.map(_._2), after.fold(0)(_._3))
      val request = base.copy(metadata = base.metadata.copy(title = title, tags = tags))
      val receipt = archive.ingest(owner, request)
      (receipt.sessionId, request.source, receipt.revision)
    }
    def first(word: String) = List(message("n0-alpha", 0, s"harbor $word one"), message("n1-beta", 1, s"meadow $word two"))
    val padded = (word: String) => List(message("n0-alpha", 0, s"harbor $word one"), message("n1-beta", 1, s"meadow $word two"),
      message("c2", 2, "\u0001" * (11 * ProblemPassages.maximumFragmentBytes)), message("n3-gamma", 3, s"quartz $word three"))

    // One revision, published.
    val (single, _, _) = put(first("onerev"), None, "one revision", List("red"))
    publish()
    // An append, published after the first.
    val (appended, source, revision) = put(first("append"), None, "append", List("red"))
    publish()
    put(first("append") :+ message("n2-delta", 2, "falcon appendnew finding"), Some((appended, source, revision)), "append", List("red"))
    publish()
    // The same with the session's tags changed.
    val (retagged, source2, revision2) = put(first("retag"), None, "retag", List("red"))
    publish()
    put(first("retag") :+ message("n2-delta", 2, "falcon retagnew finding"), Some((retagged, source2, revision2)), "retag", List("blue"))
    publish()
    // A replacement of the content.
    val (replaced, source3, revision3) = put(first("replace"), None, "replace", List("red"))
    publish()
    put(List(message("n0-omega", 0, "quartz replacenew finding")), Some((replaced, source3, revision3)), "replace", List("red"))
    publish()
    // An append over a full first window: the child carries the first window's pieces.
    val (carried, source4, revision4) = put(padded("carry"), None, "carry", List("red"))
    publish()
    put(padded("carry") :+ message("n4-delta", 4, "falcon carrynew finding"), Some((carried, source4, revision4)), "carry", List("red"))
    publish()
    // A second revision that is ingested and not published: the last, so that no worker pass above publishes it.
    val (waiting, source5, revision5) = put(first("waiting"), None, "waiting", List("red"))
    publish()
    put(first("waiting") :+ message("n2-delta", 2, "falcon waitingnew finding"), Some((waiting, source5, revision5)), "waiting", List("red"))
    Vector(
      Story("one revision", single, "onerev", None),
      Story("append", appended, "append", Some("appendnew")),
      Story("append, tags changed", retagged, "retag", Some("retagnew")),
      Story("replacement", replaced, "replace", Some("replacenew")),
      Story("append over a full window", carried, "carry", Some("carrynew")),
      Story("second revision not published", waiting, "waiting", None))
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

  private object Reads {
    def drain(view: ExportView, kind: Logical): IO[Vector[Record]] = {
      def loop(after: Option[Cursor], rows: Vector[Record], left: Int): IO[Vector[Record]] = IO.defer {
        assert(left > 0, s"$kind did not exhaust")
        view.page(kind, after).flatMap(page => page.next.fold(IO.pure(rows ++ page.records))(next => loop(Some(next), rows ++ page.records, left - 1)))
      }
      loop(None, Vector.empty, 256)
    }
    def text(d: Description, at: Key): String =
      Try(ClickHouseTransferSearchPiecesRows.pairs(d, at)).fold(e => s"(unreadable: $e)",
        ps => s"count=${d.pairCount} digest=${d.digest.hex.take(12)} " + ps.map(p => s"${p.key.value}=${p.value.value}").mkString("[", " ", "]"))
  }

  /** What the importer's pieces policy compares for each installation of the frozen export, printed with the verdict of the
    * importer's own row check on it. */
  private def observe(names: Map[UUID, String])(view: ExportView): IO[Unit] = {
    import Reads.*
    for {
      expectations <- drain(view, Logical.IndexExpectation).map(_.collect { case e: Record.IndexExpectation => e.session -> e }.toMap)
      installations <- drain(view, Logical.IndexInstallation).map(_.collect { case i: Record.IndexInstallation => i })
      generations <- drain(view, Logical.Generation).map(_.collect { case g: Record.Generation => g.id.id -> g }.toMap)
      revisions <- drain(view, Logical.Revision).map(_.collect { case r: Record.Revision => r.id -> r }.toMap)
      lineageTags <- drain(view, Logical.LineageTag).map(_.collect { case t: Record.LineageTag => t })
      publicationTags <- drain(view, Logical.PublicationTag).map(_.collect { case t: Record.PublicationTag => t })
      blocks <- drain(view, Logical.ValueBlock).map(_.collect { case b: Record.ValueBlock => b })
    } yield {
      def envelope(r: Record.Revision): Json = r.envelope match {
        case Value.SemanticJson(j) => j
        case Value.Blocked(ValueForm.SemanticJson, _) =>
          val bytes = blocks.filter(b => b.parent == key(r) && b.field == ValueField.Envelope).sortBy(_.offset).flatMap(_.bytes)
          ClickHouseTransferArchiveValues.json(key(r), bytes)
        case other => throw new AssertionError(s"envelope $other")
      }
      println(s"REPUBLISHED installations ${installations.size}, expectations ${expectations.size}, generations ${generations.size}")
      installations.sortBy(i => names.getOrElse(i.id.session, "")).foreach { i =>
        val session = i.id.session; val at = key(i); val name = names.getOrElse(session, session.toString)
        val e = expectations(session)
        val g = generations(ClickHouseTransferSearchPiecesRows.candidate(i.id, at))
        val request = Wire.decode(api.IngestRequest.codecJson, envelope(revisions(RevisionId(session, g.revision)))
          .deepMerge(Json.obj("messages" -> Json.arr(), "files" -> Json.arr())))
        val fromLineage = g.lineage.map(l => lineageTags.filter(_.lineage == l.id).map(_.tag))
        val fromPublication = publicationTags.filter(_.generation == g.id.id).map(_.tag)
        val tags = fromLineage.getOrElse(fromPublication)
        val projected = ClickHouseTransferSearchPiecesPolicy.projectedDescription(g.id.id, g.revision, request.metadata, tags)
        val b = i.binding
        println(s"REPUBLISHED [$name] generation revision=${g.revision} lineage=${g.lineage.map(l => s"version=${l.version} parent=${l.parent.nonEmpty} pieces=${l.pieces}")}")
        println(s"REPUBLISHED [$name] tags lineage=${fromLineage.map(_.sorted)} publication=${fromPublication.sorted} metadata=${request.metadata.tags.sorted}")
        println(s"REPUBLISHED [$name] (1) expectation's description: ${e.description.fold("none")(text(_, at))}")
        println(s"REPUBLISHED [$name] (2) installation's description: ${text(i.description, at)}")
        println(s"REPUBLISHED [$name] (3) importer's projection:      ${text(projected, at)}")
        println(s"REPUBLISHED [$name] (1)==(2): ${e.description.contains(i.description)}; (2)==(3): ${i.description == projected}; (1)==(3): ${e.description.contains(projected)}")
        println(s"REPUBLISHED [$name] binding.previous=${b.flatMap(_.previous).map(p => s"${p.subject} ${p.version.take(8)}")}; the importer's row check admissible(installation): " +
          Try(ClickHouseTransferSearchPiecesRows.admissible(i)).fold({
            case f: TransferFailure => s"refused ${f.code} ${f.kind} range=${f.range}"
            case other => s"failed $other"
          }, _ => "admits"))
      }
    }
  }

  private def release(names: Map[UUID, String]): Release = Release(None, Some(new Opener {
    def open(selected: TransferCommandConfig.Target, request: NativeRequest): Resource[IO, Native] =
      ClickHouseStoreCommandOpener.opener.open(selected, request).map(native => new Native(native.observed, new Spy(native.importer, observe(names))))
  }))

  test("an archive in which sessions were published twice is moved by the real command to Complete") {
    timed("republished sessions to Complete") { Pair.postgres { base =>
      val enabled = base.copy(indexingPolicy = base.indexingPolicy.copy(defaultEnabled = true))
      val served = enabled.copy(indexingPolicy = enabled.indexingPolicy.copy(defaultEnabled = false))
      Pair.started(served) { db =>
        val stories = plant(enabled, db)
        val names = stories.map(h => h.session -> h.name).toMap
        ClickHouseFixture { f => TransferCommandTestInputs.scratch { dir =>
          val w = new StoreCommand.World(served, db, f, dir)
          try {
            val ran = w.invoke("run", via = release(names))
            same((ran.code, ran.refusal), (0, None), ran.text)
          } finally Using.resource(Files.walk(dir))(_.sorted(java.util.Comparator.reverseOrder[Path]()).iterator().asScala.filter(_ != dir).toVector).foreach(Files.delete)
        }}
      }
    }}
  }
}
