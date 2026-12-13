package ponygirls.retrieval.mongodb

import ponygirls.auth.{IndexingChoice, IndexingPolicy}
import ponygirls.mongodb.{OwnedMongo, TestDatabase}
import ponygirls.retrieval.*
import ponygirls.retrieval.lexical.LexicalRule
import scala.util.Using

/** Opt-in measurement, using the same body and dimensions as the carried-ranges shape. */
object MongoRestoreShapeMeasurement {
  private val Pieces = 80096
  private val BodyBytes = 1300
  private val Dimensions = 768
  private val Source = "session"
  private val Owner = "owner"
  private val Owners = Set(Owner)
  private val Version = "restore"
  private val Auth = ManifestAuthority("writer", None)
  private val Profile = RetrievalProfile(EmbeddingSpace("shape", "1", Dimensions, false, "", "", "cosine"), "1")
  private val Mode: ManifestMode.Vectors = ManifestMode.Vectors(Profile, ManifestVectorForm.Float32)
  private val Header = ManifestDescription(Vector.empty, Set("reader"), true, false, None)
  private val Policy = IndexingPolicy(defaultEnabled = true, allowOptIn = true, allowOptOut = true)
  private val Body = Iterator.continually("Planning notes compare a list of changes with the previous version and report the current decisions. ")
    .take((BodyBytes + 1) / 10).mkString.take(BodyBytes)
  private val Provenance = ChunkProvenance("message", Some("/content"), Some(0), Some(BodyBytes))
  private val Components = -0.0 :: List.tabulate(Dimensions - 1)(i => ((i % 31) - 15) / 32.0)
  private val Bits = Components.map(java.lang.Double.doubleToRawLongBits)

  private final class Measure {
    var units = 0
    var bytes = 0L
    var nanos = 0L
    def record(size: Long, elapsed: Long): Unit = { units += 1; bytes += size; nanos += elapsed }
    def show(name: String): Unit = println(f"$name units=$units%d bytes=$bytes%d seconds=${nanos / 1e9}%.3f")
  }
  private def run(db: TestDatabase): Unit = {
    val store = db.store()
    MongoRetrieval.prepare(store)
    store.direct.ensure(TestPreferences.Collection, Nil)
    store.write(TestPreferences.choose(_, Policy, Owner, IndexingChoice.Disable))
    val index = new MongoRetrieval("shape", None, CandidatePolicy.candidatesPerLeg, Some(TestPreferences.documents(Policy)),
      RetrievalLimits.production, RetrievalLayout.Manifest)
    val keys = new StagedKeys(index.ns)
    val incarnation = store.write(index.on(_).createIncarnation(Source, Incarnation.Initial)(true))
    val chunks = Vector.tabulate(Pieces)(n => RestorePiece(InputChunk(s"piece-$n", Body, Provenance), HeldOrdinal.Legacy(Some(n)), Some(Components)))
    val digest = chunks.foldLeft(StageProgress.Empty)(HeldProgress.append)
    def timed[A](m: Measure)(f: RetrievalUnit => A): A = {
      val t = System.nanoTime()
      val (result, size) = store.write(unit => f(index.on(unit)) -> UnitCounts.bytes(unit))
      m.record(size, System.nanoTime() - t)
      result
    }
    val preparation = new Measure
    val description = timed(preparation)(_.beginDescription(DescriptionSpec(Source, incarnation,
      DescriptionTarget.Install(Version, None, Owners), Version, Header, 0)))
    val target = StageSpec(Source, incarnation, Version, None, Auth, LexicalRule.id, Mode, Pieces, description, Owners,
      Some(Owner), None, digest.digest, None)
    val held = HeldPublication("legacy", Source, incarnation, ManifestPin(Version, "sealed-source"), Owners, Some(Owner), LexicalRule.id,
      Mode, Pieces, digest.digest)
    val spec = RestoreSpec(target, held, "sealed-export")
    val proof: HeldProof = _ == HeldAccess.Import(spec)
    val token = timed(preparation)(_.beginRestore(spec)(Some(Auth), proof))
    val append = new Measure
    var progress = StageProgress.Empty
    chunks.grouped(StagedView.PageRows).foreach { page =>
      progress = timed(append)(_.restorePart(token, RestorePart.Chunks(progress.next, page))(Some(Auth), proof))
    }
    require(progress == digest)
    val seal = new Measure
    var cursor = SealProgress(0, false)
    (0 until append.units).iterator.takeWhile(_ => !cursor.sealedVersion).foreach { _ =>
      cursor = timed(seal)(_.sealRestore(token, digest, cursor.checked)(Some(Auth), proof))
    }
    require(cursor.sealedVersion)
    val switch = new Measure
    val before = System.nanoTime()
    val pin = store.write(index.on(_).restore(token)(Some(Auth), proof))
    val elapsed = System.nanoTime() - before
    val actual = store.read { unit =>
      val rows = unit.in(MongoRetrieval.Staged)
      Vector(keys.life(Source), keys.head(Source), keys.version(token.stage)).iterator.map(k => Encoded.bytes(rows.get(k).get).toLong).sum
    }
    switch.record(actual, elapsed)
    val exported = new Measure
    val expected = held.copy(namespace = index.namespace, pin = pin)
    (0 until Pieces by StagedView.PageRows).foreach { first =>
      val count = math.min(StagedView.PageRows, Pieces - first)
      val before = System.nanoTime()
      val page = store.read(index.reads(_).publishedVectors(Source, pin, first, count, ReadDeadline.StoreDefault)(_ == HeldAccess.Export(expected)))
      val elapsed = System.nanoTime() - before
      require(page.held == expected && page.pieces.size == count)
      page.pieces.zipWithIndex.foreach { (v, i) =>
        val n = first + i
        require(v.slot == n && v.chunkId == chunks(n).chunk.id && v.ordinal == chunks(n).ordinal &&
          Bits.iterator.sameElements(v.components.iterator.map(java.lang.Double.doubleToRawLongBits)))
      }
      exported.record(count.toLong * Dimensions * java.lang.Float.BYTES, elapsed)
    }
    preparation.show("prepare headers")
    append.show("append")
    seal.show("seal")
    switch.show("switch")
    exported.show("export (component bytes)")
  }
  def main(args: Array[String]): Unit = {
    require(args.isEmpty)
    Using.resource(new TestDatabase(OwnedMongo.required))(run)
  }
}
