package ponygirls.retrieval.mongodb

import ponygirls.mongodb.{OwnedMongo, TestDatabase}
import ponygirls.retrieval.*
import ponygirls.retrieval.StagePart.{Carried, Chunks}
import ponygirls.retrieval.lexical.LexicalRule
import scala.util.Using

/** Opt-in comparison of two preparations of the same version on the runner's owned single-member set. */
object MongoCarriedShapeMeasurement {
  private val CarriedPieces = 79760
  private val NewPieces = 336
  private val BodyBytes = 1300
  private val Dimensions = 768
  private val Source = "session"
  private val Auth = ManifestAuthority("writer", None)
  private val Profile = RetrievalProfile(EmbeddingSpace("shape", "1", Dimensions, false, "", "", "cosine"), "1")
  private val Mode = ManifestMode.Vectors(Profile, ManifestVectorForm.Float32)
  private val Header = ManifestDescription(Vector.empty, Set("reader"), true, false, None)
  private val Body = Iterator.continually("Planning notes compare a list of changes with the previous version and report the current decisions. ")
    .take((BodyBytes + 1) / 10).mkString.take(BodyBytes)
  private val Provenance = ChunkProvenance("message", Some("/content"), Some(0), Some(BodyBytes))
  private val VectorValue = Some(List.tabulate(Dimensions)(i => ((i % 31) - 15) / 32.0))
  private final class Measure {
    var units = 0
    var bytes = 0L
    var nanos = 0L
    def record(wrote: Long, elapsed: Long): Unit = { units += 1; bytes += wrote; nanos += elapsed }
    def show(name: String): Unit = println(f"$name units=$units%d bytes=$bytes%d seconds=${nanos / 1e9}%.3f")
  }
  private def run(db: TestDatabase, carry: Boolean, chunks: Vector[InputChunk], digest: StageProgress, parentDigest: StageProgress): Unit = {
    val store = db.store()
    MongoRetrieval.prepare(store)
    val index = new MongoRetrieval("shape", Some(Profile), CandidatePolicy.candidatesPerLeg, None, RetrievalLimits.production, RetrievalLayout.Manifest)
    val keys = new StagedKeys(index.ns)
    val incarnation = store.write(index.on(_).createIncarnation(Source, Incarnation.Initial)(true))
    def timed[A](m: Measure)(f: RetrievalUnit => A): A = {
      val t = System.nanoTime()
      val (result, size) = store.write { unit => f(index.on(unit)) -> UnitCounts.bytes(unit) }
      m.record(size, System.nanoTime() - t)
      result
    }
    def begin(version: String, expected: Option[ManifestHead], parent: Option[ManifestPin], content: StageProgress, m: Measure): (StageToken, DescriptionToken) = {
      val desc = timed(m)(_.beginDescription(DescriptionSpec(Source, incarnation, DescriptionTarget.Install(version, expected, Set.empty), version, Header, 0)))
      val stage = timed(m)(_.beginStage(StageSpec(Source, incarnation, version, expected, Auth, LexicalRule.id, Mode,
        content.next, desc, Set.empty, None, parent, content.digest, None))(Some(Auth)))
      stage -> desc
    }
    def fresh(stage: StageToken, first: Int, supplied: Vector[InputChunk], m: Measure): Unit = {
      supplied.grouped(StagedView.PageRows).zipWithIndex.foreach { (page, n) =>
        timed(m)(_.stagePart(stage, Chunks(first + n * StagedView.PageRows, page, Vector.fill(page.size)(VectorValue)))(Some(Auth)))
      }
    }
    def seal(stage: StageToken, content: StageProgress, m: Measure): Unit = {
      var state = SealProgress(0, false)
      while (!state.sealedVersion && m.units < content.next) state = timed(m)(_.sealStage(stage, content, state.checked)(Some(Auth)))
      require(state.sealedVersion)
    }
    val (parent, oldDesc) = begin("v1", None, None, parentDigest, new Measure)
    fresh(parent, 0, chunks.take(CarriedPieces), new Measure)
    seal(parent, parentDigest, new Measure)
    val old = store.write(index.on(_).installStage(parent)(Some(Auth)))
    val expected = store.read(index.reads(_).manifestHead(Source))
    val oldMeta = expected.get.metadataRevision

    val staged = new Measure
    val (child, _) = begin("v2", expected, Option.when(carry)(old), digest, staged)
    if (carry) {
      (0 until CarriedPieces by StagedWrites.CarryRows).foreach { first =>
        val n = math.min(StagedWrites.CarryRows, CarriedPieces - first)
        timed(staged)(_.stagePart(child, Carried(first, n, first))(Some(Auth)))
      }
      fresh(child, CarriedPieces, chunks.drop(CarriedPieces), staged)
    } else fresh(child, 0, chunks, staged)
    val sealedStage = new Measure
    seal(child, digest, sealedStage)
    val installed = new Measure
    val before = System.nanoTime()
    val pin = store.write(index.on(_).installStage(child)(Some(Auth)))
    val elapsed = System.nanoTime() - before
    // The budget reserves seven maximum-sized documents. Count the actual guard/target BSON instead.
    val written = Vector(keys.life(Source), keys.head(Source), keys.version(child), keys.stage(parent), keys.stageWork(parent.id),
      keys.description(oldDesc), keys.descriptionWork(oldMeta))
    val bytes = store.read { unit =>
      val rows = unit.in(MongoRetrieval.Staged)
      written.iterator.map(k => Encoded.bytes(rows.get(k).get).toLong).sum
    }
    installed.record(bytes, elapsed)
    require(store.read(index.reads(_).manifestRecords(None, 1)).head.digest == digest.digest && pin.version == "v2")
    val variant = if (carry) "carried" else "whole"
    staged.show(s"$variant stage")
    sealedStage.show(s"$variant seal")
    installed.show(s"$variant install")
  }
  def main(args: Array[String]): Unit = {
    require(args.isEmpty)
    val server = OwnedMongo.required
    val chunks = Vector.tabulate(CarriedPieces + NewPieces)(n => InputChunk(s"piece-$n", Body, Provenance))
    def account(from: StageProgress, supplied: Vector[InputChunk]): StageProgress =
      supplied.foldLeft(from)((p, c) => StageProgress.append(p, c, VectorValue))
    val parentDigest = account(StageProgress.Empty, chunks.take(CarriedPieces))
    val digest = account(parentDigest, chunks.drop(CarriedPieces))
    Vector(true, false).foreach { carry => Using.resource(new TestDatabase(server))(run(_, carry, chunks, digest, parentDigest)) }
  }
}
