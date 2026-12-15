package chronicle.storage.clickhouse

import cats.effect.{IO, Resource}
import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.{Kind as Logical, *}
import chronicle.storage.transfer.{TransferPairSupport as Pair}
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{Files, Path}
import java.util.UUID
import ponygirls.auth.{IndexingChoice, IndexingPreferenceSql, IndexingService}
import ponygirls.clickhouse.Engines
import ponygirls.retrieval.ManifestVectorForm
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*
import scala.util.Using

/** A PostgreSQL archive whose embedding space keeps its default `text` form (half values), through the composed importer to a
  * ClickHouse target. The importer installs the pieces in the half form and writes the form as a mark of the generation when it
  * promotes it; the target's own readback refuses a missing, an extra or a misplaced mark and a substituted native half value
  * before anything is Verified.
  *
  * This pair does not read an imported publication through a search or an Archive door: no door reads the mark yet. Its proof
  * ends at the stored generation row, the two-way readback, Verified and Complete. Every plant is made in the store's own stored
  * form and read back through an engine of the fixture before the product is asked; a refusal is told by its code. */
final class PostgresToClickHouseGenerationVectorFormTest extends ClickHouseTransferFixture {
  // Set by the coordinator at the merge (owner's rule Q626: three times the largest completed time, rounded up to
  // 15 s). The two cases completed in 315.4 s and 303.1 s (14 Dec, host load 32 to 20 and 20 to 14) and, on the
  // merged tree, in 318.9 s and 363.8 s (15 Dec, host load 25 to 46).
  override val munitTimeout = 1095.seconds

  private val wide = Pair.Wide
  private val search = Vector(Logical.IndexExpectation, Logical.IndexInstallation, Logical.IndexPiece,
    Logical.AdmissionAccount, Logical.AdmissionMember, Logical.IndexOmission)
  private def loadavg: String = Files.readString(Path.of("/proc/loadavg")).takeWhile(_ != ' ')
  private def timed[A](name: String)(body: => A): A = {
    val before = loadavg; val started = System.nanoTime()
    try body finally println(f"generation form PostgreSQL+ClickHouse case '$name' completed in ${(System.nanoTime() - started) / 1e9}%.1f s, load $before -> $loadavg")
  }
  private def folder = Resource.make(IO.blocking(Files.createTempDirectory("chronicle-ch-form-"))) { p =>
    IO.blocking(Using.resource(Files.walk(p))(_.iterator().asScala.toVector.reverse.foreach(Files.delete)))
  }
  // The composed entrance, with the command's trusted default (the exporter's default was off).
  private def entrance(cfg: ponygirls.clickhouse.EngineConfig, in: Pair.Inputs): Resource[IO, StoreImport] = {
    val b = in.binding
    ClickHouseTransfer.resource(cfg, in.declaration, b.placement, b.accountKeyIdentity, b.adoption, b.policy, wide, false)
  }
  private def capture(r: PostgresTransferPreparation): IO[Pair.Slice] = {
    val source = new StoreExport {
      def exporting[A](b: Bounds)(work: ExportView => IO[A]): IO[A] = r.requireUnchanged *> work(new ExportView {
        def witness = ExportWitness.Source(r.frozen)
        def requireUnchanged = r.requireUnchanged
        def validateClosure = requireUnchanged
        def fileWindow(f: FileId, offset: Long, length: Int) = r.fileWindow(f, offset, length)
        def page(k: Logical, after: Option[Cursor]) = r.page(k, after, b)
      })
    }
    def drain(after: Option[Cursor], read: Option[Cursor] => IO[Page]): IO[Vector[Record]] = {
      def loop(at: Option[Cursor], rows: Vector[Record], left: Int): IO[Vector[Record]] = IO.defer {
        assert(left > 0, "search readback did not exhaust")
        read(at).flatMap { page => val all = rows ++ page.records; page.next.fold(IO.pure(all))(next => loop(Some(next), all, left - 1)) }
      }
      loop(after, Vector.empty, 128)
    }
    import cats.syntax.all.*
    for {
      _ <- r.prepareForSeal(wide, wide)
      seal <- source.exporting(wide)(ExportView.scan(_, wide))
      rows <- source.exporting(wide)(view => search.traverse(k => drain(None, view.page(k, _)).map(k -> _)).map(_.toMap))
    } yield Pair.Slice(source, seal, Reservation(r.frozen, seal.root), rows)
  }

  private final case class Planted(disabled: Config, db: Database, in: Pair.Inputs, held: UUID, omitted: UUID, installed: UUID)
  // The default text form: nothing sets the space's form. Two users: the owner's pieces are held (the owner's indexing is off at
  // export), the other's candidate is omitted by a count limit of one, and one more published session of the other user has its
  // pieces actually installed. All three are published by the worker.
  private def planted[A](work: Planted => A): A = Pair.postgres { conf => Pair.started(conf) { db =>
    val enabled = conf.copy(indexingPolicy = conf.indexingPolicy.copy(defaultEnabled = true))
    val disabled = enabled.copy(indexingPolicy = enabled.indexingPolicy.copy(defaultEnabled = false))
    val form = PostgresAdapter.stored(db, conf)
    assert(form.isInstanceOf[StoredVector.Text], s"a fresh space is not in the form text: $form")
    val archive = new PostgresArchive(db, enabled)
    val small = new PostgresArchive(db, enabled) { override protected def piecesCountLimit: Int = 1 }
    val ids = Vector(PiecesPreparationContract.Owner, conf.users.find(u => u.id != PiecesPreparationContract.Owner && u.enabled).get.id)
    val sources = ids.map(id => id -> archive.ingest(id, PiecesPreparationContract.request(2, None, 0)).sessionId).sortBy(_._2.toString)
    val (other, omitted) = sources.head
    val (owner, held) = sources.last
    db.transaction(c => IndexingPreferenceSql.store(c, IndexingService.Chronicle, enabled.indexingPolicy).setChoice(other, IndexingChoice.Enable))
    def publish(a: PostgresArchive, user: String): Unit = {
      val claim = a.claim(Set(enabled.profile), ClaimScope.Owner(user), Worker.Leases.production.lease.toSeconds.toInt).get
      assert(a.publishProblems(claim, PiecesPreparationContract.rows(claim, 2, List(-0.0, -0.5, 0.875))))
    }
    publish(archive, owner)
    publish(small, other)
    val installed = archive.ingest(other, PiecesPreparationContract.request(2, None, 0)).sessionId
    publish(archive, other)
    work(Planted(disabled, db, Pair.inputs(disabled, db), held, omitted, installed))
  }}

  // ---- what the target holds, read through an engine of the fixture, independently of the importer -------------------------

  private def generations(f: ClickHouseFixture): Map[UUID, StoredGeneration] =
    run(f.engine().read(v => v.range(GenRow.kind.page()(None, 100)).map(GenRow.value))).map(g => g.source -> g).toMap
  private def marks(f: ClickHouseFixture): Map[UUID, ManifestVectorForm] = generations(f).view.mapValues(_.pieceForm).toMap
  private def attempts(f: ClickHouseFixture): Map[UUID, PiecesPreparationJournal.Attempt] =
    run(f.engine().read(v => v.range(ClickHousePiecesJournalRows.kind.page()(None, 100)).map(ClickHousePiecesJournalRows.value))).map(a => a.key.session -> a).toMap
  private def stored(f: ClickHouseFixture, g: StoredGeneration): ponygirls.clickhouse.Row =
    run(f.engine().read(_.get(GenRow.kind.name, GenRow.key(g.source, g.id)))).getOrElse(throw new AssertionError(s"no row of $g"))
  /** The generation row's body replaced where it is stored, by the body that the product's own codec writes for `to`. */
  private def setBody(f: ClickHouseFixture, row: ponygirls.clickhouse.Row, body: String): Unit = {
    val seq = f.db.rows(s"SELECT max(seq) AS s FROM control WHERE kind = '${row.kind}' AND key = '${row.key}'").head.whole("s")
    val hex = java.util.HexFormat.of().formatHex(body.getBytes(UTF_8))
    f.db.command(s"ALTER TABLE control UPDATE body = unhex('$hex') WHERE kind = '${row.kind}' AND key = '${row.key}' AND seq = $seq SETTINGS mutations_sync = 2")
  }
  private def withMark(f: ClickHouseFixture, g: StoredGeneration, form: ManifestVectorForm): Unit = {
    val row = stored(f, g); setBody(f, row, GenRow.row(g.withPieceForm(form)).body)
    assertEquals(GenRow.value(stored(f, g)).pieceForm, form, "the plant is not what the store holds")
  }
  private val HeldVectors = "retrieval_manifest_held_vectors"
  // The held table names a stage's source by the base64url of the session's text.
  private def sourceOf(session: UUID): String = java.util.Base64.getUrlEncoder.withoutPadding.encodeToString(session.toString.getBytes(UTF_8))
  private def nativeWords(f: ClickHouseFixture): Map[(String, Long), Vector[Long]] =
    f.db.rows(s"SELECT source, ordinal, embedding FROM $HeldVectors ORDER BY source, ordinal").map { r =>
      (new String(java.util.Base64.getUrlDecoder.decode(r.text("source")), UTF_8), r.whole("ordinal")) -> r.wholes("embedding") }.toMap
  private def half(word: Long): Boolean = { val x = java.lang.Float.intBitsToFloat(word.toInt)
    java.lang.Float.floatToRawIntBits(x) == java.lang.Float.floatToRawIntBits(java.lang.Float.float16ToFloat(java.lang.Float.floatToFloat16(x))) }
  /** One bit of the half mantissa's last place of one native word: the value stays an exact half and changes. */
  private def flip(f: ClickHouseFixture, session: UUID): Unit =
    f.db.command(s"ALTER TABLE $HeldVectors UPDATE embedding = arrayMap((x, n) -> if(n = 2, bitXor(x, 8192), x), embedding, arrayEnumerate(embedding)) " +
      s"WHERE source = '${sourceOf(session)}' AND ordinal = 0 SETTINGS mutations_sync = 2")

  private def ready[A](p: Planted)(use: (ClickHouseFixture, Pair.Slice, PostgresTransferFence, Progress) => IO[A]): A = {
    import p.{db, in}
    val fence = new PostgresTransferFence(db, in.binding)
    ClickHouseFixture { f =>
      val cfg = Engines.config(f.db, Engines.Units)
      def open = entrance(cfg, in)
      (for {
        empty <- Resource.eval(open.use(Pair.pristine))
        frozen <- Resource.eval(fence.freeze(FreezeRequest(FreezeId(UUID.randomUUID()), empty.head.target, Placement.Store)))
        path <- folder
        reader <- PostgresTransferPreparation.open(fence, frozen, path, db.profiles, false, None)
        slice <- Resource.eval(capture(reader))
      } yield slice).use { slice =>
        val r = slice.reservation
        for {
          copied <- open.use(Pair.copy(_, slice, wide))
          _ <- open.use(t => t.journal(r).map(assertEquals(_, copied)) *> Pair.fill(t, r, wide, copied))
          at <- open.use(_.journal(r))
          out <- use(f, slice, fence, at)
        } yield out
      }.unsafeRunSync()
    }
  }

  test("a text-form publication is marked as it is promoted; verify, retire, complete and a reopened store follow, and the stored words are the source's") {
    timed("rehearsal") { planted { p =>
      import p.{db, in, held, omitted, installed}
      val fence = new PostgresTransferFence(db, in.binding)
      ClickHouseFixture { f =>
        val cfg = Engines.config(f.db, Engines.Units)
        def open = entrance(cfg, in)
        val r = (for {
          empty <- Resource.eval(open.use(Pair.pristine))
          frozen <- Resource.eval(fence.freeze(FreezeRequest(FreezeId(UUID.randomUUID()), empty.head.target, Placement.Store)))
          path <- folder
          reader <- PostgresTransferPreparation.open(fence, frozen, path, db.profiles, false, None)
          slice <- Resource.eval(capture(reader))
        } yield slice).use { slice =>
          val r = slice.reservation
          val sealedForms = slice.rows(Logical.IndexInstallation).collect { case i: Record.IndexInstallation if i.id.namespace == SessionProjection.piecesNamespace => i.id.session -> i.vectorForm }.toMap
          for {
            _ <- IO(assertEquals(sealedForms, Map(held -> Some(HeldVectorForm.Float16), installed -> Some(HeldVectorForm.Float16))))
            copied <- open.use(Pair.copy(_, slice, wide))
            _ <- open.use(t => t.journal(r).map(assertEquals(_, copied)) *> Pair.fill(t, r, wide, copied))
            // The importer stands at Ready: what it installed, read back through an engine of the fixture.
            _ <- IO {
              val journal = attempts(f).view.mapValues(_.binding.indexed.map(_.form)).toMap
              val stamped = marks(f)
              println(s"  attempts (form of the installed pieces): $journal")
              println(s"  marks of the generations: $stamped")
              assertEquals(journal, Map(held -> Some(ManifestVectorForm.Float16), installed -> Some(ManifestVectorForm.Float16), omitted -> None))
              assertEquals(stamped, Map(held -> ManifestVectorForm.Float16, installed -> ManifestVectorForm.Float16, omitted -> ManifestVectorForm.Float32))
              // No bits are converted: the native words are the source's half values, exactly.
              val wanted = slice.rows(Logical.IndexPiece).collect { case q: Record.IndexPiece if q.installation.namespace == SessionProjection.piecesNamespace =>
                (q.installation.session.toString, q.slot.toLong) -> (q.vector match { case VectorBits.Present(_, words) => words.map(_.toLong & 0xffffffffL); case other => fail(s"no bits: $other") }) }.toMap
              val native = nativeWords(f)
              assertEquals(native, wanted)
              assert(native.values.forall(_.forall(half)), "a native word is not an exact half")
              // The row that the importer wrote for the installed generation, once, for the comparison with a native writer's.
              println(s"  imported generation of the installed session: ${stored(f, generations(f)(installed)).body}")
            }
            verified <- open.use(Pair.verify(_, slice, wide))
            retired <- fence.retire(r, verified)
            done <- open.use(_.complete(verified, retired, None))
            _ <- open.use(_.standing(Some(r.id))).map {
              case TargetStanding.Complete(c) => assertEquals(c, done)
              case unexpected => fail(s"not complete: $unexpected")
            }
          } yield r
        }.unsafeRunSync()
        // Every importer resource is closed. A fresh engine reads the same marks from the completed store.
        assertEquals(marks(f), Map(held -> ManifestVectorForm.Float16, installed -> ManifestVectorForm.Float16, omitted -> ManifestVectorForm.Float32))
        entrance(cfg, in).use(_.standing(Some(r.id))).unsafeRunSync() match {
          case TargetStanding.Complete(_) => ()
          case unexpected => fail(s"the reopened store is not complete: $unexpected")
        }
      }
    }}
  }

  test("a missing, an extra and a moved mark and a substituted native half value each prevent Verified; the restored target verifies") {
    timed("damage") { planted { p =>
      import p.{held, omitted, installed}
      ready(p) { (f, slice, fence, at) =>
        val r = slice.reservation
        def entry(f: ClickHouseFixture) = entrance(Engines.config(f.db, Engines.Units), p.in)
        def verify: IO[Either[Throwable, Verified]] = entry(f).use(Pair.verify(_, slice, wide)).attempt
        def refused(): IO[Unit] = verify.map {
          case Left(e: TransferFailure) => assertEquals(e.code, Refusal.ManifestMismatch)
          case Left(e) => throw e
          case Right(_) => fail("the damaged target was verified")
        } *> entry(f).use(t => t.standing(Some(r.id)).map(s => assertEquals(s, TargetStanding.Reserved(r, at))))
        IO.defer {
          val all = generations(f)
          val (heldG, omittedG, installedG) = (all(held), all(omitted), all(installed))
          assertEquals(Vector(heldG, installedG, omittedG).map(_.pieceForm), Vector(ManifestVectorForm.Float16, ManifestVectorForm.Float16, ManifestVectorForm.Float32))
          val originals = Vector(heldG, omittedG, installedG).map(g => g -> stored(f, g))
          def restore(): Unit = originals.foreach((g, row) => setBody(f, row, row.body))
          val native = nativeWords(f)
          // 1. A half-form installation without the mark.
          val missing = IO(withMark(f, installedG, ManifestVectorForm.Float32)) *> refused()
          // 2. A mark with no half-form installation (the omitted session has none): refused, wherever else the marks are.
          val extra = IO(restore()) *> IO(withMark(f, omittedG, ManifestVectorForm.Float16)) *> refused()
          // 3. The mark moved from its generation to another generation of the same space.
          val moved = IO(restore()) *> IO { withMark(f, installedG, ManifestVectorForm.Float32); withMark(f, omittedG, ManifestVectorForm.Float16) } *> refused()
          // 4. One native half value substituted for another exact half value, the marks as they were.
          val substituted = IO(restore()) *> IO {
            flip(f, installed)
            val damaged = nativeWords(f)
            assertNotEquals(damaged(installed.toString -> 0L), native(installed.toString -> 0L))
            assert(damaged(installed.toString -> 0L).forall(half), "the plant is no exact half")
          } *> refused()
          missing *> extra *> moved *> substituted *> IO { restore(); flip(f, installed) } *> IO {
            assertEquals(nativeWords(f), native)
            assertEquals(originals.map((g, _) => stored(f, g)), originals.map(_._2))
          } *>
            // Restored, the same target verifies and the source retires.
            entry(f).use(Pair.verify(_, slice, wide)).flatMap(v => fence.retire(r, v).flatMap(ret => entry(f).use(_.complete(v, ret, None)))).void
        }
      }
    }}
  }
}
