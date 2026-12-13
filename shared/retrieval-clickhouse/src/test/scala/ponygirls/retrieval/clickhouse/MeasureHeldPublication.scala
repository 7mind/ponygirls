package ponygirls.retrieval.clickhouse

import cats.effect.unsafe.implicits.global
import java.util.concurrent.atomic.AtomicLong
import ponygirls.clickhouse.{Engines, OwnedServer, TestDatabase, Wire, WireAnswer, WireRequest}
import ponygirls.retrieval.*
import ponygirls.retrieval.lexical.LexicalRule

/** Owned-server measurement; counts acknowledged HTTP INSERT body bytes, not on-disk bytes. */
object MeasureHeldPublication {
  private val Total = 80096
  private val Dimensions = 768
  private val Page = 768
  private val Source = "00000000-0000-4000-8000-000000000001"
  private val Owner = "benchmark"
  private val Text = "archive report speaker building pathway lexical ordered terms renew evidence ranking source " * 24
  private val Segments = Vector(Text.take(1300), Text.take(220), Text.take(80))
  private val Provenance = ChunkProvenance("body", Some("/passage"), None, None)
  private val Metadata = ManifestDescription(Vector.empty, Set("reader"), eligible = true, archived = false, None)
  private val Authority = Some(ManifestAuthority("benchmark", Some("one-run")))
  private val Profile = RetrievalProfile(EmbeddingSpace("benchmark", "synthetic", Dimensions, false, "", "", "cosine"), "e13-measure")
  private val Mode: ManifestMode.Vectors = ManifestMode.Vectors(Profile, ManifestVectorForm.Float32)
  private val Components = List.tabulate(Dimensions)(i => if (i == 0) -0.0 else (math.sin(i + 1d) * 0.125).toFloat.toDouble)
  private def bits(xs: List[Double]): List[Long] = xs.map(java.lang.Double.doubleToRawLongBits)
  private def pieceId(n: Int): String = s"piece-$n"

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
  def main(args: Array[String]): Unit = {
    require(args.isEmpty, "measure the fixed 80,096-piece shape")
    val db = new TestDatabase(OwnedServer.required)
    try {
      val index = new ClickHouseRetrieval("measure-e13", None, ClickHouseRetrieval.CandidatesPerLeg, None, RetrievalLayout.Manifest)
      val meter = new Meter(db.wire())
      val (engine, close) = Engines.over(db, Engines.Units, meter).evalTap(_.createTables(index.tables)).allocated.unsafeRunSync()
      try {
        val store = index.units(engine)
        var units = 0
        def unit[A](work: RetrievalUnit => A): A = { val a = store.unit(work).unsafeRunSync(); units += 1; a }
        def read[A](work: RetrievalReads => A): A = { val a = store.read(work).unsafeRunSync(); units += 1; a }
        def measure[A](phase: String)(work: => A): A = {
          val at = System.nanoTime()
          val before = units
          val (payload, control) = meter.written
          val a = work
          val seconds = (System.nanoTime() - at) / 1e9
          val (p, c) = meter.written
          println(f"$phase%-12s ${units - before}%3d units ${p - payload}%12d payload + ${c - control}%10d control bytes $seconds%9.3f s")
          a
        }
        val input = Vector.tabulate(Total) { n =>
          RestorePiece(InputChunk.withSegments(pieceId(n), "", Provenance, Segments), HeldOrdinal.Legacy(Some(n)), Some(Components))
        }
        val committed = input.foldLeft(StageProgress.Empty)(HeldProgress.append)
        val sealedInput = HeldPublication("legacy", Source, Incarnation(4L, true), ManifestPin("exported", "sealed-pin"), Set(Owner), Some(Owner),
          LexicalRule.id, Mode, Total, committed.digest)
        val spec = measure("setup") {
          val life = unit(_.createIncarnation(Source, Incarnation.Initial)(true))
          unit { u =>
            val desc = u.beginDescription(DescriptionSpec(Source, life, DescriptionTarget.Install("restored", None, Set(Owner)), "metadata", Metadata, 0))
            RestoreSpec(StageSpec(Source, life, "restored", None, Authority.get, LexicalRule.id, Mode, Total, desc, Set(Owner), Some(Owner),
              None, committed.digest, None), sealedInput, "fixed-sealed-input")
          }
        }
        val importProof: HeldProof = _ == HeldAccess.Import(spec)
        val (token, progress) = measure("stage") {
          val token = unit(_.beginRestore(spec)(Authority, importProof))
          var progress = StageProgress.Empty
          input.grouped(Page).foreach { batch =>
            progress = unit(_.restorePart(token, RestorePart.Chunks(progress.next, batch))(Authority, importProof))
          }
          require(progress == committed, "wrong staged digest")
          token -> progress
        }
        measure("seal") {
          var checkpoint = SealProgress(0, false)
          while (!checkpoint.sealedVersion) {
            val next = unit(_.sealRestore(token, progress, checkpoint.checked)(Authority, importProof))
            require(next.sealedVersion || next.checked > checkpoint.checked, "seal did not advance")
            checkpoint = next
          }
        }
        val pin = measure("switch")(unit(_.restore(token)(Authority, importProof)))
        val exportProof: HeldProof = _ == HeldAccess.Export(sealedInput.copy(namespace = index.namespace, incarnation = spec.target.incarnation, pin = pin))
        val expected = bits(Components)
        measure("readback") {
          var first = 0
          while (first < Total) {
            val count = math.min(Page, Total - first)
            val page = read(_.publishedVectors(Source, pin, first, count, ReadDeadline.StoreDefault)(exportProof))
            require(page.pieces.size == count && page.pieces.iterator.zipWithIndex.forall { (piece, i) =>
              val n = first + i
              piece.slot == n && piece.chunkId == pieceId(n) && piece.ordinal == HeldOrdinal.Legacy(Some(n)) && bits(piece.components) == expected
            }, "readback changed pieces, bits or tie keys")
            first += count
          }
        }
      } finally close.unsafeRunSync()
    } finally db.close()
  }
}
