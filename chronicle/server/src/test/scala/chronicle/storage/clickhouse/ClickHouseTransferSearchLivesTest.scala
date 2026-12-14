package chronicle.storage.clickhouse

import chronicle.{ArchiveProjection, EpochWriter, SessionProjection, UploadFixtures, Uploads, Wire as ApiWire}
import chronicle.api.{IngestReceipt, IngestRequest, Message}
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.{Kind as Logical, *}
import java.util.UUID
import ponygirls.clickhouse.{Engines, RuntimeInventory as Physical}
import ponygirls.retrieval.Incarnation
import ponygirls.retrieval.lexical.LexicalRule

/** A purged session's search-index life beside a kept session, as PostgreSQL's export holds it: the heads life of
  * the purged session is absent, dead and one epoch above the initial one. */
final class ClickHouseTransferSearchLivesTest extends ClickHouseTransferFixture {
  override val munitTimeout: scala.concurrent.duration.Duration = ClickHouseAdapter.LegBound
  import ClickHouseTransferSearchHeadsRows.{description, index, piece, progress}
  private val owner = "owner"
  private val heads = SessionProjection.headsNamespace
  private val pieces = SessionProjection.piecesNamespace

  private def timed[A](name: String)(work: => A): A = {
    def load = java.nio.file.Files.readString(java.nio.file.Path.of("/proc/loadavg")).takeWhile(_ != ' ')
    val start = System.nanoTime(); val before = load
    try work finally println(f"lives $name%s: ${(System.nanoTime() - start) / 1e9}%.3f s; load $before%s -> $load%s")
  }
  private def snapshot(): IngestRequest = {
    val bytes = UploadFixtures.header(1) ++ UploadFixtures.pi("first", "s", "user", "head text α", 1)
    val r = UploadFixtures.request(UploadFixtures.source(), 0, bytes)
    r.copy(metadata = r.metadata.copy(title = "Needle in metadata", tags = Nil))
  }
  private def receipt(session: UUID, request: IngestRequest): Record = {
    val result = IngestReceipt(request.requestId, session, 1, UUID.randomUUID())
    Record.IngestReceipt(owner, Uploads.sourceKey(request.source), request.requestId,
      ApiWire.hash(ApiWire.canonical(ApiWire.encode(IngestRequest.codecJson, request))), Value.SemanticJson(ApiWire.encode(IngestReceipt.codecJson, result)))
  }
  /** A kept session: its archive rows and its heads search rows (the expectation, one installation and its slots). */
  private final case class Kept(archive: Vector[Record], search: Vector[Record])
  private def kept(session: UUID, request: IngestRequest): Kept = {
    val id = RevisionId(session, 1)
    val origin = ArchiveOrigin.Legacy(id)
    val s: Record.Source = Record.Source(session, owner, Uploads.sourceKey(request.source), id.revision, None, false)
    val r = new Record.Revision(id, UUID.randomUUID(), origin, Some(request.digest),
      Value.SemanticJson(ApiWire.parse(EpochWriter.envelope(request))), None, request.messages.size, request.files.size)
    val o = Record.Origin(origin, session, None, request.messages.size, 0)
    val messages = request.messages.zipWithIndex.map { (m, n) =>
      Record.Message(origin, n, m.id, Value.SemanticJson(ApiWire.encode(Message.codecJson, m)))
    }
    val files = request.files.zipWithIndex.flatMap { (f, n) =>
      val fid = FileId(origin, n)
      val bytes = utf8(f.content)
      val ref = ValueRef(bytes.size, Digest.hash(bytes))
      Vector(Record.File(fid, ref), Record.FileBlock(fid, 0L, bytes), Record.RevisionFile(id, n, fid, f.path, ref))
    }
    val stamp = request.messages.iterator.flatMap(m => ArchiveProjection.parsedTime(m.timestamp)).maxOption
    val info = chronicle.api.SessionInfo(chronicle.api.ContentView(s.revision, None), s.session, s.owner, s.revision, None,
      request.metadata, request.source, request.completion, request.redacted)
    val p = SessionProjection.liveHead(info, stamp.orElse(ArchiveProjection.latest(info.metadata, Iterator.empty)))
    val named = index(session, s.revision)
    val life = Incarnation.Initial.copy(live = true)
    val e: Record.IndexExpectation = Record.IndexExpectation(heads, session, life.epoch, true, Some(owner), None, None,
      IndexPolicy.Install, Some(named), Some(description(p)))
    val install: Record.IndexInstallation = Record.IndexInstallation(named, life.epoch, None, None, Vector(owner), Some(owner),
      InstallationState.Installed, p.chunks.size, Digest.parse(progress(p).digest), description(p), None, LexicalRule.id, None)
    Kept(Vector(s, r, o, receipt(session, request)) ++ messages ++ files,
      Vector(e, install) ++ p.chunks.zipWithIndex.map((c, n) => piece(install.id, n, c, owner)).toVector)
  }
  /** A purged session after the archive's cleanup: the tombstone and the receipt of its upload, nothing else. */
  private def purged(session: UUID, request: IngestRequest): Vector[Record] = {
    val s: Record.Source = Record.Source(session, owner, Uploads.sourceKey(request.source), 1, None, true)
    Vector(s, receipt(session, request))
  }
  private def dead(namespace: String, session: UUID, epoch: Long): Record.IndexExpectation = {
    val r: Record.IndexExpectation = Record.IndexExpectation(namespace, session, epoch, false, Some(owner), None, None, IndexPolicy.Absent, None, None)
    r
  }
  private val facts: Vector[Record] = Vector(heads, pieces).flatMap(ns => Vector(Record.AdmissionAccount(ns, owner),
    Record.AdmissionMember(ns, owner, group.toString), Record.AdmissionMember(ns, "reserved", group.toString)))

  private def refusal(source: FrozenMemory, importer: StoreImport): Admission =
    try source.admit(importer) catch {
      case e: TransferFailure => fail(s"refused before any reservation: code=${e.code} kind=${e.kind} range=${e.range}")
    }

  test("the default importer admits a purged session's dead heads life beside a kept session and leaves the pristine inventory unchanged") {
    timed("default admission") { ClickHouseFixture { f =>
      val cfg = Engines.config(f.db, Engines.Units)
      val physical = new Physical(f.db.direct, f.db.name, Engines.Units)
      val keptSession = UUID.randomUUID(); val purgedSession = UUID.randomUUID()
      val one = kept(keptSession, snapshot())
      val rows = authority ++ ClickHouseTransferSliceOpen.directory(deployment) ++ facts ++ one.archive ++ one.search ++
        purged(purgedSession, snapshot()) :+ dead(heads, purgedSession, Incarnation.Initial.epoch + 1L)
      val source = new FrozenMemory(TargetId(physical.identity(), f.db.name, Backend.ClickHouse), rows)
      run(ClickHouseTransfer.resource(cfg, deployment, Placement.Store, digest, digest, digest, batches, indexingDefault = false).use { importer =>
        cats.effect.IO.blocking {
          val before = run(TransferPairSupport.pristine(importer))
          assertEquals(refusal(source, importer).inventory, before)
          assertEquals(run(TransferPairSupport.pristine(importer)), before)
        }
      })
    }}
  }
}
