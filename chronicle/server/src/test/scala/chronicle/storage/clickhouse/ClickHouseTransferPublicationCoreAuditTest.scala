package chronicle.storage.clickhouse

import cats.effect.unsafe.implicits.global
import chronicle.{GenerationRows, StagedPhase}
import chronicle.storage.transfer.{Manifest as M, Refusal, TransferFailure}
import io.circe.parser.parse
import java.util.UUID
import ponygirls.clickhouse.{Columns, Row, Wire, WireRequest, WireAnswer}

final class ClickHouseTransferPublicationCoreAuditTest extends munit.FunSuite with ClickHouseContentFixtures {
  import ChronicleKinds.*
  import ClickHouseTransferPublicationCoreInventory.*
  private val limits = Limits(131072, 32L * M.BlockBytes, 256, 10000, 16L * M.BlockBytes)

  test("the audit does not certify EOF for an uppercase, empty, or otherwise nonpartitioned interval key") { ClickHouseFixture { f =>
    val db = f.engine()
    val seed = "empty-key-injection"
    val writer = f.over(inner => new Wire {
      def send(r: WireRequest): WireAnswer = {
        if (ClickHouseFixture.named(r) != "block") inner.send(r)
        else {
          // Corruption fixture: the ordinary Row writer rejects an empty key. Change only this
          // case's synthetic row on the owned engine's wire after the native writer validated it.
          val text = new String(r.body, java.nio.charset.StandardCharsets.UTF_8)
          inner.send(r.copy(body = text.replace(s"\"key\":\"$seed\"", "\"key\":\"\"").getBytes(java.nio.charset.StandardCharsets.UTF_8)))
        }
      }
    })
    val sample = LSegRow.row(Segment(new UUID(0L, 0L), GenerationRows.Kind.Piece, 0, (0,0L), Points.Open, new UUID(0L, 0L), Segment.Open))
    val second = LSegRow.row(LSegRow.value(sample).copy(lineage = new UUID(Long.MinValue, 0L)))
    db.write(v => { v.put(sample); v.put(second) }).unsafeRunSync()
    assertEquals(db.read(groups(_,limits).map(_.lineage)).unsafeRunSync(), Vector(new UUID(0L,0L), new UUID(Long.MinValue,0L)))
    for (malformed <- Vector("z", "A" + sample.key.tail, "")) {
      writer.write(_.put(sample.copy(key = if (malformed.isEmpty) seed else malformed))).unsafeRunSync()
      val error = intercept[TransferFailure](db.read { v =>
        assert(v.get(LSeg.name,malformed).isDefined)
        audit(v, LSeg, M.Kind.Interval, limits)
      }.unsafeRunSync())
      assertEquals((error.code, error.kind, error.range), (Refusal.InvalidRecord, Some(M.Kind.Interval), None))
      db.write(_.delete(LSeg.name, malformed)).unsafeRunSync()
    }
  }}

  test("keys-only audits exhaust each native kind and refuse rather than sample at a physical row cap") { ClickHouseFixture { f =>
    var measurements = Vector.empty[(Long, Long)]
    val engine = f.over(inner => new Wire {
      def send(r: WireRequest): WireAnswer = {
        val a = inner.send(r)
        if (ClickHouseFixture.text(r).contains("FROM pub_key_audit")) for (s <- a.summary; j <- parse(s).toOption;
          n <- j.hcursor.get[String]("read_rows").toOption; b <- j.hcursor.get[String]("read_bytes").toOption) synchronized {
          measurements :+= n.toLong -> b.toLong
        }; a
      }
    })
    val n = 1900
    val props = Vector(Gen -> M.Kind.Generation, LVer -> M.Kind.Generation, LSeg -> M.Kind.Interval, Src -> M.Kind.Source, SGen -> M.Kind.StagedGeneration)
    (0 until n).grouped(250).foreach { batch => engine.write { v => batch.foreach { i =>
      val id = new UUID(0L, i.toLong); val run = new UUID(1L, i.toLong)
      v.put(GenRow.row(StoredGeneration(id,id,1,"profile","test",id,Some(0),run,id,None,0,0,None,false,true, pieceForm = ponygirls.retrieval.ManifestVectorForm.Float32)))
      v.put(LVerRow.row(StoredVersion(id,0,id,run,id)))
      v.put(LSegRow.row(Segment(id,GenerationRows.Kind.Context,0,(0,0L),Points.Open,id,Segment.Open)))
      v.put(SrcRow.row(StoredSource(id,"owner","key",1,id,Some(PublishedGeneration(id,1,id,0)),false)))
      v.put(SGenRow.row(StoredStaging(id,run,id,id,id,None,1,StagedPhase.Passages,0,None,false,Map.empty,Vector.empty,Vector.empty,0,false,false,0)))
    } }.unsafeRunSync() }
    props.foreach { (native, logical) =>
      engine.read(audit(_,native,logical,limits)).unsafeRunSync()
      val (rows, bytes) = measurements.last
      assert(rows >= n && bytes > 0)
      println(s"publication key audit ${native.name}, $n live rows: $rows physical rows, $bytes physical bytes")
      val e = intercept[TransferFailure](engine.read(audit(_,native,logical,limits.copy(physicalRows=1))).unsafeRunSync())
      assertEquals((e.code, e.kind), (Refusal.Limit, Some(logical)))
    }
  }}
}
