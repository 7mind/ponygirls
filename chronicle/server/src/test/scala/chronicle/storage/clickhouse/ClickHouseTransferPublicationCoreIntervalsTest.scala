package chronicle.storage.clickhouse

import chronicle.GenerationRows
import chronicle.storage.transfer.{Manifest as M, Refusal, TransferFailure}
import chronicle.storage.transfer.Manifest.{Kind as Logical, *}
import java.util.UUID

final class ClickHouseTransferPublicationCoreIntervalsTest extends munit.FunSuite with ClickHouseContentFixtures {
  import ClickHouseTransferPublicationCoreIntervals.*
  private def rejects(code: Refusal,k: Key)(body: => Any): Unit = {
    val e=intercept[TransferFailure](body); assertEquals((e.code,e.kind,e.range),(code,Some(k.kind),Some(rangeOf(k))))
  }
  test("split span membership preserves both coordinates, adjacent equal origins and exclusive version ends") { ClickHouseFixture { f =>
    val db=started(f); val src=UUID.randomUUID(); val line=UUID.randomUUID(); val child=UUID.randomUUID()
    val a=Pin(GenerationId(src,line),Some(line->0),None,false,2,3)
    val b=Pin(GenerationId(src,child),Some(line->1),Some(line),false,2,4)
    val pins=Pins(Vector(a,b)); val lane=SegmentKind.Span
    val zero=Position(0,0L); val cut=Position(0,1L); val high=Position(1,1L); val end=Position(Points.Open._1,Points.Open._2)
    val root: Record.Interval=Record.Interval(line,lane,Some(0),Some(line),zero,line,Some(1),end)
    val carried: Record.Interval=root.copy(since=Some(1),until=None,hi=cut)
    val suffix: Record.Interval=carried.copy(lo=cut,hi=high,stagedBy=Some(child),origin=child)
    val tail: Record.Interval=carried.copy(lo=high,hi=end)
    val split: Record.Interval=tail.copy(hi=Position(2,0)); val again: Record.Interval=tail.copy(lo=split.hi)
    val all=Vector(root,carried,suffix,split,again); val g=admitIntervals(line,lane,all,pins,10000,native=false)
    val placed=all.map(intervalRow); db.writing(v=>placed.foreach(v.put))
    val rows=db.reading(_.range(ChronicleKinds.LSeg.page(line,GenerationRows.Kind.Span.sql)(None,20))).map(LSegRow.value).map(record)
    val read=admitIntervals(line,lane,rows,pins,10000,native=true)
    assertEquals(read.records.map(encode),all.sortBy(key)(using keyOrder).map(encode))
    assertEquals(read.resolved(0).origin(cut),Some(line)); assertEquals(read.resolved(1).origin(cut),Some(child)); assertEquals(read.resolved(1).origin(high),Some(line))
    assertEquals(g.resolved(1).checkDense(1,Iterator(child->0L,line->1L),Some(2L)),2L)
    rejects(Refusal.InvalidDensity,groupKey(line,lane))(g.resolved(1).checkDense(1,Iterator(child->0L,child->1L),Some(2L)))
    def bad(row: Record.Interval, reason: Refusal): Unit = rejects(reason,groupKey(line,lane))(admitIntervals(line,lane,Vector(root,carried,row,split,again),pins,10000,native=false))
    bad(suffix.copy(stagedBy=None),Refusal.InvalidInterval); bad(suffix.copy(stagedBy=Some(line)),Refusal.InvalidInterval)
    bad(suffix.copy(since=None),Refusal.InvalidInterval); bad(suffix.copy(until=Some(3)),Refusal.MissingLink)
    bad(suffix.copy(lo=zero),Refusal.InvalidInterval); bad(suffix.copy(lo=Position(0,2L)),Refusal.InvalidDensity)
    rejects(Refusal.Duplicate,groupKey(line,lane))(admitIntervals(line,lane,all :+ carried,pins,10000,native=false))
    val duplicate=b.copy(id=GenerationId(UUID.randomUUID(),b.id.id)); rejects(Refusal.Duplicate,duplicate.key)(Pins(Vector(a,b,duplicate)).byId)
  }}
  test("versionless stages and Files placement are refused whole even when no extent or payload exists") { ClickHouseFixture { f =>
    val db=started(f); val id=UUID.randomUUID(); val before=slots(f)
    import chronicle.storage.files.{FileLayout,RootBinding}
    val error=intercept[TransferFailure](ClickHouseTransferPublicationCore.effectivePlacement(Placement.Files(RootBinding(FileLayout.Version,id,UUID.randomUUID(),1,1))))
    assertEquals(error.code,Refusal.Placement)
    val staged: Record.StagedGeneration=Record.StagedGeneration(id,Run(UUID.randomUUID(),UUID.randomUUID()),PublicationPhase.Passages,
      Value.SemanticJson(io.circe.Json.obj("open"->io.circe.Json.arr(io.circe.Json.fromString(id.toString)))))
    rejects(Refusal.UnrepresentableStaging,key(staged))(ClickHouseTransferPublicationCore.admitStage(staged))
    assertEquals(slots(f),before)
  }}
}
