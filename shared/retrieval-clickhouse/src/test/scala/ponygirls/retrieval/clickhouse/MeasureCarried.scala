package ponygirls.retrieval.clickhouse

import cats.effect.unsafe.implicits.global
import java.util.concurrent.atomic.AtomicLong
import ponygirls.clickhouse.{ClickHouseEngine, Engines, OwnedServer, TestDatabase, Wire, WireAnswer, WireRequest}
import ponygirls.retrieval.*
import ponygirls.retrieval.lexical.LexicalRule

/** Owned-server write measurement, not a lane case. HTTP INSERT bodies count exact bytes; read traffic, disk
  * compression, caller rows and model work are outside this measurement. */
object MeasureCarried {
  private val Carried = 79760
  private val Fresh = 336
  private val Total = Carried + Fresh
  private val Dimensions = 768
  private val Source = "00000000-0000-4000-8000-000000000001"
  private val Text = "archive report speaker building pathway lexical ordered terms renew evidence ranking source " * 24
  private val Segments = Vector(Text.take(1300), Text.take(220), Text.take(80))
  private val Provenance = ChunkProvenance("body", Some("/passage"), None, None)
  private val Metadata = ManifestDescription(Vector.empty, Set("reader"), eligible = true, archived = false, None)
  private val Authority = Some(ManifestAuthority("benchmark", Some("one-run")))
  private val Profile = RetrievalProfile(EmbeddingSpace("benchmark", "synthetic", Dimensions, false, "", "", "cosine"), "t4-measure")
  private val Mode = ManifestMode.Vectors(Profile, ManifestVectorForm.Float32)
  private val VectorValue = Some(List.tabulate(Dimensions)(i => (math.sin(i + 1d) * 0.125).toFloat.toDouble))
  private final class Meter(under: Wire) extends Wire {
    private val payload = new AtomicLong
    private val control = new AtomicLong
    def written: (Long, Long) = (payload.get(), control.get())
    def send(request: WireRequest): WireAnswer = {
      val answer = under.send(request)
      if (answer.status == 200) request.query.collectFirst { case ("query", text) => text }.foreach { text =>
        if (text.startsWith("INSERT INTO retrieval_manifest_")) payload.addAndGet(request.body.length.toLong)
        else if (text.startsWith("INSERT INTO control ")) control.addAndGet(request.body.length.toLong)
      }
      answer
    }
  }
  private def pieces(prefix: String, from: Int, until: Int): Vector[InputChunk] =
    Vector.tabulate(until - from)(i => InputChunk.withSegments(s"$prefix-${from + i}", "", Provenance, Segments))
  private def digest(pieces: Vector[InputChunk]): StageProgress =
    pieces.foldLeft(StageProgress.Empty)((progress, chunk) => StageProgress.append(progress, chunk, VectorValue))

  def main(args: Array[String]): Unit = {
    require(args.isEmpty, "measure the fixed 80,096-piece shape")
    val db = new TestDatabase(OwnedServer.required)
    try {
      val index = new ClickHouseRetrieval("measure-t4-carry", Some(Profile), ClickHouseRetrieval.CandidatesPerLeg, None, RetrievalLayout.Manifest)
      val meter = new Meter(db.wire())
      val (engine, close) = Engines.over(db, Engines.Units, meter).evalTap(_.createTables(index.tables)).allocated.unsafeRunSync()
      try {
        val store = index.units(engine)
        var units = 0
        def unit[A](work: RetrievalUnit => A): A = {
          val result = store.unit(work).unsafeRunSync()
          units += 1
          result
        }
        def measure[A](version: String, phase: String)(work: => A): A = {
          val begin = System.nanoTime()
          val previous = units
          val (payload, control) = meter.written
          val result = work
          val seconds = (System.nanoTime() - begin) / 1e9
          val (p, c) = meter.written
          println(f"$version%-10s $phase%-8s ${units - previous}%3d units ${p - payload}%12d payload + ${c - control}%10d control bytes $seconds%9.3f s")
          result
        }
        val life = unit(_.createIncarnation(Source, Incarnation.Initial)(true))
        val parent = pieces("old", 0, Total)
        val child = parent.take(Carried) ++ pieces("new", Carried, Total)
        val parentDigest = digest(parent)
        val childDigest = digest(child)
        def build(version: String, input: Vector[InputChunk], expected: StageProgress, carry: Option[ManifestPin]): ManifestPin = {
          val (token, progress) = measure(version, "stage") {
            val t = unit { u =>
              val before = u.manifestHead(Source)
              val d = u.beginDescription(DescriptionSpec(Source, life, DescriptionTarget.Install(version, before, Set.empty), version, Metadata, 0))
              u.beginStage(StageSpec(Source, life, version, before, Authority.get, LexicalRule.id, Mode, input.size, d,
                Set.empty, None, carry, expected.digest, None))(Authority)
            }
            var p = StageProgress.Empty
            carry.foreach { _ =>
              while (p.next < Carried) {
                val n = math.min(Carried - p.next, ManifestWire.CarryPieces)
                p = unit(_.stagePart(t, StagePart.Carried(p.next, n, p.next))(Authority))
              }
            }
            input.drop(p.next).grouped(ManifestWire.PartPieces).foreach { chunks =>
              p = unit(_.stagePart(t, StagePart.Chunks(p.next, chunks, Vector.fill(chunks.size)(VectorValue)))(Authority))
            }
            require(p == expected, "staged bytes differ from the declared content")
            t -> p
          }
          measure(version, "seal") {
            var checkpoint = SealProgress(0, false)
            while (!checkpoint.sealedVersion) {
              val next = unit(_.sealStage(token, progress, checkpoint.checked)(Authority))
              require(next.sealedVersion || next.checked > checkpoint.checked, "seal did not advance")
              checkpoint = next
            }
          }
          measure(version, "install")(unit(_.installStage(token)(Authority)))
        }
        val pin = build("parent", parent, parentDigest, None)
        build("carried", child, childDigest, Some(pin))
        build("whole", child, childDigest, None)
      } finally close.unsafeRunSync()
    } finally db.close()
  }
}
