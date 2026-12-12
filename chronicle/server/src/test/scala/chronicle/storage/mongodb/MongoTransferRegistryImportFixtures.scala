package chronicle.storage.mongodb

import cats.effect.IO
import cats.syntax.all.*
import chronicle.{ArchiveDeclaration, Config, EmbeddingLedger, Fixtures as Product, IndexProfile, IndexProfileCatalog}
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import chronicle.storage.transfer.{Fixtures as F}
import ponygirls.mongodb.TestDatabase
import ponygirls.retrieval.{EmbeddingManifest, ManifestDetails, ManifestSource}

private[mongodb] object MongoTransferRegistryImportFixtures {
  val Wide: Bounds = Bounds.Production
  val One: Bounds = Bounds(1, Wide.bytes)
  def config: Config = {
    val base = Product.config()
    base.copy(users = base.users.take(1).map(_.copy(enabled = false)))
  }
  def shifted(base: Config): Config = base.copy(embedding = base.embedding.copy(revision = "registry transfer", dimensions = 7))
  def profile(base: Config): IndexProfile = IndexProfileCatalog.current(base).preferred
  def space(p: IndexProfile): Record.Space = Record.Space(p.embedding.id, p.embedding.dimensions, Value.SemanticJson(p.embedding.json))
  def profile(p: IndexProfile): Record.Profile = Record.Profile(p.profile, p.embedding.id, p.policy.toString, Value.SemanticJson(p.descriptor))
  def blocked(p: IndexProfile, form: ValueForm): Vector[Record] = {
    val bytes = canonicalJson(p.descriptor)
    val parent = profile(p).copy(descriptor = Value.Blocked(form, F.ref(bytes)))
    parent +: bytes.grouped(BlockBytes).zipWithIndex.map { (window, i) =>
      Record.ValueBlock(key(parent), ValueField.Descriptor, i.toLong * BlockBytes, window)
    }.toVector
  }
  def adoption(m: EmbeddingManifest, source: ManifestSource, ordinal: Long, at: java.time.Instant): Record.Adoption =
    Record.Adoption(EmbeddingLedger.namespace, ordinal, m.id, Value.Opaque(utf8(m.json.noSpaces)), source == ManifestSource.Reported, at)
  def closeUsers(seed: F.Seed): F.Seed = {
    val p = profile(config)
    val targets = seed.records.collect { case u: Record.User => Record.OwnerTarget(u.id, p.profile, 3L) }
    seed.copy(records = seed.records ++ Vector(space(p), profile(p)) ++ targets)
  }
  def basic(base: Config): F.Seed = {
    val catalog = IndexProfileCatalog.current(base)
    val directory = ArchiveDeclaration.of(base, catalog).users
    val authority = directory.map(user => Record.User(user.id, user.login, user.enabled, user.credential))
    val p = catalog.preferred
    F.Seed(F.header(Placement.Store), authority.toVector ++ Vector(Record.Epochs(12, 3), space(p), profile(p)) ++
      directory.map(user => Record.OwnerTarget(user.id, p.profile, 6L)), Map.empty)
  }
  def history(base: Config, magnitude: Int): F.Seed = {
    val initial = profile(base)
    val next = profile(shifted(base))
    val spare = profile(base.copy(annotation = base.annotation.copy(model = "x" * magnitude)))
    val declared = EmbeddingManifest(initial.embedding, None)
    val reported = EmbeddingManifest(next.embedding, Some(ManifestDetails("reported model", F.hash.hex, "runtime", "float32", "mean", 64, 7, Nil)))
    val preserved = basic(base)
    val epochs = preserved.records.collect { case t: Record.OwnerTarget => t }
    val past = Vector(
      adoption(declared, ManifestSource.Declared, 1L, F.now),
      adoption(reported, ManifestSource.Reported, 2L, F.now.minusSeconds(1L)),
      adoption(declared, ManifestSource.Declared, 3L, F.now.minusSeconds(2L)),
      Record.SpaceChange(900L, F.now, next.profile, next.embedding.id, 2, epochs.size, 3, 5, 7, 11, 13),
      Record.SpaceChange(1900L, F.now.minusSeconds(3L), initial.profile, initial.embedding.id, 3, epochs.size, 5, 7, 11, 13, 17),
      space(next), profile(next))
    val descriptor = if (canonicalJson(spare.descriptor).size > BlockBytes) blocked(spare, ValueForm.SemanticJson) else Vector(profile(spare))
    preserved.copy(records = preserved.records ++ past ++ descriptor)
  }
  def next(source: StoreExport, r: Reservation, progress: Progress, bounds: Bounds): IO[ImportUnit] = progress.phase match {
    case Phase.Copy(kind, after) => source.exporting(bounds)(_.page(kind, after)).map(ImportUnit.prepare(r, progress, _, bounds))
    case _ => IO.raiseError(new AssertionError("not copying"))
  }
  def until(t: StoreImport, source: StoreExport, r: Reservation, b: Bounds, at: Progress)(stop: Progress => Boolean): IO[Progress] = IO.defer {
    if (at.phase == Phase.Ready || stop(at)) IO.pure(at)
    else (at.phase match {
      case _: Phase.Copy => next(source, r, at, b).flatMap(t.commit)
      case _ => t.fill(r, at, b)
    }).flatMap(e => until(t, source, r, b, e.next)(stop))
  }
  def refused[A](action: IO[A], code: Refusal): IO[TransferFailure] = action.attempt.flatMap {
    case Left(e: TransferFailure) if e.code == code => IO.pure(e)
    case Left(e) => IO.raiseError(e)
    case Right(_) => IO.raiseError(new AssertionError(s"expected refusal $code"))
  }
  def preflight(source: StoreRetirement, importer: MongoTransfer, seed: F.Seed, bounds: Bounds): IO[(Admission, SealedManifest)] = for {
    rm <- MongoTransferProtocolTest.prepare(source, importer, seed)
    (r, manifest) = rm
    admitted <- source.exporting(bounds)(importer.preflight(r, manifest, _))
  } yield admitted -> manifest
  def delivering(view: ExportView)(change: PartialFunction[Record, Record]): ExportView = new ExportView {
    def witness = view.witness
    def requireUnchanged = view.requireUnchanged
    def validateClosure = view.validateClosure
    def fileWindow(file: FileId, offset: Long, length: Int) = view.fileWindow(file, offset, length)
    def page(kind: Kind, after: Option[Cursor]) = view.page(kind, after).map { p =>
      p.copy(records = p.records.map(change.applyOrElse(_, identity[Record])))
    }
  }
  def pages(view: ExportView, kind: Kind): IO[Vector[Record]] = {
    def loop(at: Option[Cursor]): IO[Vector[Record]] = view.page(kind, at).flatMap { page =>
      page.next.fold(IO.pure(page.records))(next => IO.defer(loop(Some(decodeCursor(encodeCursor(next))))).map(page.records ++ _))
    }
    loop(None)
  }
  def frames(rows: Vector[Record]): Vector[Bytes] = rows.sortBy(key)(using keyOrder).map(encode)
  private val commands = Vector("find", "aggregate", "getMore", "insert", "findAndModify", "update", "delete", "commitTransaction", "abortTransaction")
  def measured[A](db: TestDatabase, phase: String, records: Int)(action: IO[A]): IO[A] = for {
    before <- IO.blocking(commands.map(db.ran))
    start <- IO.monotonic
    value <- action
    end <- IO.monotonic
    after <- IO.blocking(commands.map(db.ran))
    _ <- IO {
      val ns = (end - start).toNanos.max(1L)
      val rate = records.toDouble * 1000000000L / ns
      val work = commands.zip(before.zip(after).map((a, b) => b - a)).map((k, v) => s"$k=$v").mkString(" ")
      println(f"registry import $phase%s records=$records%d ms=${ns / 1000000.0}%.1f records/s=$rate%.1f $work%s")
    }
  } yield value

  def timed[A](name: String)(run: => A): A = {
    val start = System.nanoTime()
    val load = java.nio.file.Files.readString(java.nio.file.Path.of("/proc/loadavg")).takeWhile(_ != ' ')
    try run finally println(f"registry import $name%s ${(System.nanoTime() - start) / 1000000.0}%.1f ms at load $load%s")
  }
  def run(source: StoreRetirement, target: MongoTransfer, seed: F.Seed, bounds: Bounds, notify: StoreMigration.Notice => IO[Unit]): IO[StoreMigration.Result] =
    target.targetId.flatMap { id =>
      val request = FreezeRequest(FreezeId(seed.header.freeze), id, seed.header.placement)
      new StoreMigration(source, target, None, seed.header.archive, request, bounds, IO.pure(false), notify).run
    }
}
