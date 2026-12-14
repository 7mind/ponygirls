package chronicle.storage.clickhouse

import cats.effect.{IO, Resource}
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import chronicle.*
import chronicle.api.IngestRequest
import io.circe.Json
import chronicle.storage.transfer.{Fixtures as TransferFixtures, *}
import chronicle.storage.transfer.Manifest.{Kind as Logical, *}
import chronicle.storage.transfer.TransferPairSupport.*
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{Files, Path}
import java.util.UUID
import ponygirls.clickhouse.{ClickHouseEngine, Engines, RuntimeInventory as Physical, Wire as ClickWire, WireAnswer, WireRequest}
import scala.jdk.CollectionConverters.*
import scala.util.Using

final class PostgresToClickHouseSearchHeadsTest extends munit.FunSuite {
  // Limit from the suite's first measurements (owner decision Q600: a case newly registered on ClickHouse; set by the
  // coordinator, not by the unit). The one case completed in 203.7 s on 13 December, host load about 48.
  // Three times that, rounded up to 15 s: 615 s (before: the leg bound of 5 minutes).
  override val munitTimeout: scala.concurrent.duration.Duration = scala.concurrent.duration.FiniteDuration(615, java.util.concurrent.TimeUnit.SECONDS)
  private val owned = ClickHouseTransferSearchHeadsRows.kinds
  private val kinds = (Authority.toSet ++ ClickHouseTransferArchiveImport.kinds ++ owned).toVector.sortBy(_.id)
  private def stagingDirectory: Resource[IO, Path] = Resource.make(IO.blocking(Files.createTempDirectory("chronicle-ch-heads-pair"))) { p =>
    IO.blocking(Using.resource(Files.walk(p))(_.iterator().asScala.toVector.reverse.foreach(Files.delete)))
  }
  private def pages(witness: ExportWitness, kind: Logical, bounds: Bounds)(read: Option[Cursor] => IO[Page]): IO[Vector[Record]] = {
    def loop(at: Option[Cursor], acc: Vector[Record], left: Int): IO[Vector[Record]] = IO.defer {
      assert(left > 0, "readback did not exhaust the bounded fixture")
      read(at).flatMap { page =>
        page.check(kind, at, witness.snapshot, bounds)
        val all = acc ++ page.records
        page.next.fold(IO.pure(all))(next => loop(Some(next), all, left - 1))
      }
    }
    loop(None, Vector.empty, 128)
  }
  private def beforeHeadFill(db: Database, owner: String, archive: PostgresArchive, snapshot: IngestRequest): UUID = db.transaction { c =>
    val id = UUID.randomUUID()
    Sql.exec(c, "INSERT INTO ch_sources(id,owner,source_key) VALUES(?,?,?)", id, owner, archive.sourceKey(snapshot))
    val written = EpochWriter.write(c, RevisionLayoutPolicy.Epochs, id, 0, 1, SnapshotProjection(snapshot), () => (), None)
    Sql.exec(c, "UPDATE ch_sources SET revision=? WHERE id=?", 1, id)
    EpochWriter.switched(c, written)
    written.finishFiles()
    id
  }
  private final class Trace(inner: ClickWire, chunkTable: String) extends ClickWire {
    private val stage = "retrieval.stage-attempt"
    private val range = "retrieval.stage-range"
    private val pair = "retrieval.stage-pair-page"
    private val head = "retrieval.stage-head"
    var begin = false
    var switches = 0
    var payload = 0L
    var chargedPayload = 0L
    var frameAnswer = 0L
    var pairLine = 0L
    var appendBytes = 0L
    var appendVersions = 0
    var intentBytes = 0L
    var switchBytes = 0L
    var switchVersions = 0
    var erasures = 0
    private def find(line: String, kind: String): Boolean = line.contains(s"\"kind\":\"$kind\"")
    def send(r: WireRequest): WireAnswer = {
      val answer = inner.send(r)
      val sql = ClickHouseFixture.text(r)
      if (answer.status >= 400) report(r, answer)
      if (answer.status == 200) {
        if (sql.startsWith(s"INSERT INTO $chunkTable ")) {
          payload += r.body.length
          // The adapter charges UTF-8/escaping of the typed fields plus framing, not the HTTP body size.
          new String(r.body, UTF_8).linesIterator.foreach { line =>
            val row = chronicle.Wire.parse(line).asObject.get
            def text(field: String): String = row(field).flatMap(_.asString).get
            def charge(value: Json): Long = value.asString.map(Measure.json).orElse(value.asArray.map { values =>
              2L + values.iterator.map(a => a.asString.fold(a.noSpaces.length.toLong)(Measure.json) + 1L).sum
            }).get
            chargedPayload += 512L + text("namespace").length + text("source").length + row.toIterable.iterator
              .filterNot((k, _) => Set("namespace", "source", "stage", "ordinal")(k)).map((_, value) => charge(value)).sum
          }
        }
        if (sql.startsWith("SELECT ordinal, ") && sql.contains(s" FROM $chunkTable") && appendBytes == 0L && begin)
          frameAnswer = answer.body.length.toLong
        if (ClickHouseFixture.named(r) == "block") {
          val lines = new String(r.body, UTF_8).linesIterator.toVector
          val writingPairs = lines.filter(find(_, pair))
          writingPairs.foreach(p => pairLine = pairLine.max(p.getBytes(UTF_8).length.toLong + 1L))
          if (writingPairs.nonEmpty && lines.exists(find(_, stage))) begin = true
          if (lines.exists(find(_, range))) { appendBytes = r.body.length.toLong; appendVersions = lines.size }
          if (begin && !lines.exists(find(_, stage)) && lines.exists(find(_, ClickHouseTransferRows.Intent))) intentBytes += r.body.length
          if (lines.exists(find(_, head))) {
            switches += 1
            switchBytes = r.body.length.toLong
            switchVersions = lines.size
            erasures = lines.count(l => l.contains("\"deleted\":1"))
          }
        }
      }
      answer
    }
  }
  private def measure(slice: Slice, first: Progress, initial: Trace, trace: Trace, after: Progress, importer: ClickHouseTransfer): IO[Unit] = {
    def go(at: Progress, named: Option[NativeCost.ClickHouse]): IO[NativeCost.ClickHouse] = IO.defer {
      if (at.phase == Phase.Ready) IO.pure(named.getOrElse(fail("no receipt held the installed head range")))
      else importer.fill(slice.reservation, at, Wide).flatMap { receipt =>
        val cost = receipt.evidence match {
          case CommitEvidence.ClickHouse(_, c, stages) if stages.nonEmpty && trace.appendBytes > 0L && named.isEmpty => Some(c)
          case _ => named
        }
        go(receipt.next, cost)
      }
    }
    atStep("promote after reopening begin")(go(after, None)).map { cost =>
      val pieces = slice.rows(Logical.IndexPiece).size
      assert(initial.begin && trace.appendBytes > 0 && trace.frameAnswer > 0 && trace.payload > 0)
      assertEquals(trace.switches, 1)
      assertEquals(cost.stagedRows, pieces.toLong)
      println(s"heads part: $pieces/1024 pieces, ${trace.chargedPayload}/${16L * 1024 * 1024} charged part bytes; staged INSERT ${trace.payload} bytes; mandatory frame reread ${trace.frameAnswer} bytes; " +
        s"maximum encoded pair line ${initial.pairLine}/${ClickHouseTransferSearchHeadsRows.PairRowBytes}; switches ${trace.switches}; " +
        s"append ${trace.appendVersions} header-inclusive versions, ${trace.appendBytes} encoded bytes, receipt cost $cost; " +
        s"intent ${trace.intentBytes} bytes, switch ${trace.switchVersions} versions/${trace.switchBytes} bytes/${trace.erasures} last-use erasures; " +
        s"control progress ${first.sequence.value} -> ${after.sequence.value} before reopen")
    }
  }
  private def report(r: WireRequest, answer: WireAnswer): Unit =
    println(s"heads fixture native refusal: http=${answer.status}, code=${answer.exceptionCode}, statement=${ClickHouseFixture.named(r)}")
  private def atStep[A](label: String)(work: IO[A]): IO[A] = work.adaptError {
    case e: TransferFailure => new AssertionError(s"$label: ${e.code}, kind=${e.kind}", e)
  }
  private def load = Files.readString(Path.of("/proc/loadavg")).takeWhile(_ != ' ')

  test("unpublished metadata reopens as one native installation and one expected-but-uninstalled revision") {
    val start = System.nanoTime(); val before = load
    try postgres { config => started(config) { db =>
      val owner = config.users.head.id
      val archive = new PostgresArchive(db, config, RevisionLayoutPolicy.Epochs)
      val content = UploadFixtures.header(1) ++ UploadFixtures.pi("first", "s", "user", "head text α", 1)
      val baseline = UploadFixtures.request(UploadFixtures.source(), 0, content)
      val escaped = "\\" * 2000
      val plain = baseline.copy(metadata = baseline.metadata.copy(title = "Needle in metadata", tags = Nil,
        project = Some("project" + escaped), gitBranch = Some("branch" + escaped), workdir = Some("/fixture")))
      val tagCount = ClickHouseTransferSearchHeadsRows.PartSlots - ArchiveProjection.metadataValues(plain.metadata, plain.source).size
      val full = plain.copy(metadata = plain.metadata.copy(tags = List.tabulate(tagCount)(i => s"imported-tag-$i")))
      val installed = archive.ingest(owner, full).sessionId
      val waiting = beforeHeadFill(db, owner, archive, UploadFixtures.request(UploadFixtures.source(), 0, content))
      val in = inputs(config, db)
      val binding = in.binding
      val fence = new PostgresTransferFence(db, binding)
      ClickHouseFixture { f =>
        val cfg = Engines.config(f.db, Engines.Units)
        val physical = new Physical(f.db.direct, f.db.name, Engines.Units)
        val raw = f.db.wire()
        val engines = Engines.over(f.db, Engines.Units, r => {
          val answer = raw.send(r)
          if (answer.status >= 400) report(r, answer)
          answer
        })
        def opened(engine: ClickHouseEngine): ClickHouseTransfer = new ClickHouseTransfer(engine, physical, cfg, in.declaration,
          Placement.Store, binding.accountKeyIdentity, binding.adoption, binding.policy, Wide, Vector(
            new ClickHouseTransferArchiveImport(physical, cfg, Wide), new ClickHouseTransferSearchHeads(cfg, Wide, config.indexingPolicy.defaultEnabled)))
        val prepared = for {
          empty <- Resource.eval(engines.use(e => pristine(opened(e))))
          path <- stagingDirectory
          frozen <- Resource.eval(fence.freeze(FreezeRequest(FreezeId(UUID.randomUUID()), empty.head.target, Placement.Store)))
          read <- PostgresTransferPreparation.open(fence, frozen, path, db.profiles, config.indexingPolicy.defaultEnabled, None)
        } yield read
        prepared.use { read => for {
          _ <- read.prepareForSeal(Wide, Single)
          witness = ExportWitness.Source(read.frozen)
          captured <- kinds.traverse(k => pages(witness, k, Wide)(read.page(k, _, Wide)).map(k -> _)).map(_.toMap)
          _ <- IO {
            val expected = captured(Logical.IndexExpectation).collect { case e: Record.IndexExpectation => e.session -> e }.toMap
            assertEquals(expected.keySet, Set(installed, waiting))
            assertEquals(expected(installed).installation.map(_.session), Some(installed))
            assertEquals(expected(waiting).installation, None)
            assertEquals(expected(waiting).policy, Manifest.IndexPolicy.Install)
            assertEquals(captured(Logical.IndexPiece).collect { case p: Record.IndexPiece => p.slot }, (0 until tagCount + ArchiveProjection.metadataValues(plain.metadata, plain.source).size).toVector)
          }
          source = TransferFixtures.frozenSlice(read.frozen, captured, read.page, read.requireUnchanged)
          manifest <- source.exporting(Wide)(ExportView.scan(_, Wide))
          slice = Slice(source, manifest, Reservation(read.frozen, manifest.root), captured)
          copied <- atStep("copy")(engines.use(e => copy(opened(e), slice, Wide)))
          footprint <- IO.blocking(f.db.rows("SELECT sum(bytes_on_disk) AS bytes FROM system.parts WHERE active AND database = currentDatabase()").head.whole("bytes"))
          _ <- IO.defer {
            val chunks = new ClickHouseTransferSearchHeadsPromotion(cfg, config.indexingPolicy.defaultEnabled).tables.head.name
            val initial = new Trace(f.db.wire(), chunks)
            val rest = new Trace(f.db.wire(), chunks)
            def begin(t: ClickHouseTransfer, at: Progress): IO[Progress] = IO.defer {
              assert(at.phase != Phase.Ready, "no description and stage were committed before Ready")
              t.fill(slice.reservation, at, Wide).flatMap(e => if (initial.begin) IO.pure(e.next) else begin(t, e.next))
            }
            for {
              beforePart <- IO.monotonic
              at <- atStep("validate and begin")(Engines.over(f.db, Engines.Units, initial).use(e => begin(opened(e), copied)))
              _ <- IO { rest.begin = true }
              _ <- Engines.over(f.db, Engines.Units, rest).use(e => measure(slice, copied, initial, rest, at, opened(e)))
              elapsed <- IO.monotonic.map(_ - beforePart)
              endFootprint <- IO.blocking(f.db.rows("SELECT sum(bytes_on_disk) AS bytes FROM system.parts WHERE active AND database = currentDatabase()").head.whole("bytes"))
              _ <- IO(println(f"heads validation and promotion: ${elapsed.toNanos / 1e9}%.3f s; ${captured(Logical.IndexPiece).size / (elapsed.toNanos / 1e9)}%.2f slots/s; load $load%s; copy/ready active bytes $footprint%d/$endFootprint%d"))
            } yield ()
          }
          _ <- engines.use { e =>
            val fresh = opened(e)
            for {
              _ <- fresh.exporting(Single) { view => owned.toVector.traverse_ { k =>
                pages(view.witness, k, Single)(view.page(k, _)).map(rows => assertEquals(rows.map(encode), captured(k).map(encode)))
              }}
              _ <- verify(fresh, slice, Wide)
            } yield ()
          }
        } yield () }.unsafeRunSync()
      }
    }} finally println(f"heads pair: ${(System.nanoTime() - start) / 1e9}%.3f s; load $before%s -> $load%s")
  }
}
