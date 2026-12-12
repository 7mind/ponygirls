package chronicle.storage.clickhouse

import cats.effect.unsafe.implicits.global
import chronicle.storage.transfer.*
import chronicle.storage.transfer.ImportClosure.*
import chronicle.storage.transfer.Manifest.{Kind as Logical,*}
import ponygirls.clickhouse.{Columns,Row,StagedRow,StagedValue}
import scala.concurrent.duration.Duration

/** Same independent obligations/arrivals as the neutral in-memory clauses. Restart the native unit after
  * each window: neither SHA words nor payload are supplied to the next unit by its predecessor. */
final class ClickHouseTransferClosureTest extends munit.FunSuite with ImportClosureCases {
  override val munitTimeout: Duration = ClickHouseAdapter.LegBound
  protected def clause(name: String)(run: Check => Unit): Unit = test(name) { run { (obs,blocks) => ClickHouseFixture { f =>
    import ClickHouseTransferRows.{given,*}
    val db = f.engine(); val table = FamilyTable
    db.createTables(List(table)).unsafeRunSync()
    db.write(v => obs.foreach(o => v.put(ClickHouseTransferBlocks.start(o)))).unsafeRunSync()
    def noFamily(k: Logical): Nothing = throw TransferFailure(Refusal.InvalidRecord,Some(k))
    blocks.zipWithIndex.foreach { (b,i) =>
      val p = ClickHouseTransferStage.prepare(b,binding,noFamily); val source = i.toString
      val opened = db.staging(_.open(table,binding.hex,source)).unsafeRunSync(); val at = At(table.name,opened.namespace,source,opened.id)
      db.write(_.put(data(Intent,at.key,at,Columns.empty.copy(s1 = binding.hex)))).unsafeRunSync()
      opened.insert(Vector(StagedRow(0,List(StagedValue.Text(p.value)))))
      db.write { v =>
        val content = ClickHouseTransfer.stageDigest(Vector(p.value)); val proof = StageProof(at,b.kind,Vector(content),content,Vector(p.keyId))
        ClickHouseTransferBlocks.advance(v,binding,b); val id = v.record(opened)
        v.put(data(Named,source,proof,Columns.empty.copy(s1 = id,n1 = 1)))
        ClickHouseTransferStage.locators(p,source,0,content.digest,content.length).foreach(v.put)
      }.unsafeRunSync()
    }
    f.engine().read { v =>
      val actual = new ClickHouseTransferClosure(v,binding,Bounds.Production,noFamily,(name,proof,from,bound) => {
        val at = proof.at; val rows = v.staged(table,at.namespace,at.source,at.id,from,bound.records)
        rows.map { r => val value = r.values.head.asInstanceOf[StagedValue.Text].value
          assertEquals(ClickHouseTransfer.stageDigest(Vector(value)),proof.frames(r.ordinal.toInt))
          ClickHouseTransferStage.restore(value,proof.kind,binding,noFamily)
        }
      })
      obs.foreach(ClickHouseTransferBlocks.validate(v,actual,_))
    }.unsafeRunSync()
  }} }
  test("a saved nonterminal hash position belongs to its reservation, parent and field even for equal first windows") { ClickHouseFixture { f =>
    import ClickHouseTransferRows.*
    val db = f.engine(); db.createTables(Nil).unsafeRunSync()
    val bytes = utf8("x" * (BlockBytes + 1)); def obligation(n: Long,field: ValueField) = BlockObligation(binding,
      Key(Logical.Passage,Vector(Part.Id(new java.util.UUID(0,0)),Part.Num(n),Part.Id(new java.util.UUID(0,n)))),field,valueForm(Logical.Passage,field),ValueRef(bytes.size,Digest.hash(bytes)))
    val a = obligation(1,ValueField.Summary); val b = obligation(2,ValueField.Summary)
    val x: Record.ValueBlock = Record.ValueBlock(a.parent,a.field,0,bytes.take(BlockBytes)); val y: Record.ValueBlock = x.copy(parent = b.parent)
    db.write { v => Vector(a,b).foreach(o => v.put(ClickHouseTransferBlocks.start(o))); ClickHouseTransferBlocks.advance(v,binding,x); ClickHouseTransferBlocks.advance(v,binding,y) }.unsafeRunSync()
    db.write { v => val from = lookup(v,BlockState,ClickHouseTransferBlocks.name(a.parent,a.field)); v.put(from.copy(key = ClickHouseTransferBlocks.name(b.parent,b.field))) }.unsafeRunSync()
    val err = intercept[TransferFailure](f.engine().write(v => ClickHouseTransferBlocks.advance(v,binding,y.copy(offset = BlockBytes,bytes = bytes.takeRight(1)))).unsafeRunSync())
    assertEquals(err.code,Refusal.InvalidBytes)
  }}
  test("exact and all alternate probes are discharged by the matching named frame, never by a surviving locator alone") { ClickHouseFixture { f =>
    import ClickHouseTransferRows.{given,*}
    import ClickHouseTransferKindSeam.*
    import chronicle.storage.transfer.{Fixtures as F}
    import io.circe.Json
    import java.util.UUID
    import ponygirls.clickhouse.{ReadView,StagedTable}
    def make(k: Logical,o: UUID,n: Int,i: UUID): Record = k match {
      case Logical.Generation => Record.Generation(GenerationId(o,i),1,F.profile,None,0,true,None,None)
      case Logical.Passage => F.passageRow(o,n,i,1)
      case Logical.Piece => val id = PieceId(o,n,i); Record.Piece(id,F.chunk(id,F.session),F.vector,None)
      case _ => throw TransferFailure(Refusal.InvalidRecord)
    }
    val family = new ClickHouseTransferKindSeam {
      val family = FamilyOrder.Publication; val kinds = Set(Logical.Generation,Logical.Passage,Logical.Piece); val tables = Vector.empty[StagedTable]; val groups = Map.empty[Logical,GroupLimit]
      def stage(r: Record) = { val (o,n,i) = r match {
        case g: Record.Generation => (g.id.session,0,g.id.id)
        case p: Record.Passage => (p.origin,p.position,p.id)
        case p: Record.Piece => (p.id.origin,p.id.ordinal,p.id.id)
        case _ => throw TransferFailure(Refusal.InvalidRecord)
      }; NativeRow(Json.arr(Json.fromString(o.toString),Json.fromInt(n),Json.fromString(i.toString)),Vector.empty) }
      def restore(k: Logical,j: Json): Record = { val a = j.asArray.get; make(k,UUID.fromString(a(0).asString.get),a(1).asNumber.get.toInt.get,UUID.fromString(a(2).asString.get)) }
      private def unused: Nothing = throw new UnsupportedOperationException("only staged closure runs in this harness")
      def cost(r: Record,s: FrozenRecord) = unused; def validate(s: StageView,r: Record,p: Option[Bytes]) = unused
      def coverage(s: StageView,p: Option[Bytes]) = unused; def promote(u: ReadView,s: StageView,r: Record,p: Option[Bytes]) = unused
      def page(u: ReadView,a: ExportWitness.Target,k: Logical,c: Option[Cursor],b: Bounds) = unused
      def productBlock(u: ReadView,a: ExportWitness.Target,o: BlockObligation,n: Long) = unused
      def checkProducts(u: ReadView,a: ExportWitness.Target,p: Option[Bytes],b: Bounds) = unused
    }
    val db = f.engine(); val table = FamilyTable; db.createTables(List(table)).unsafeRunSync()
    def put(r: Record,name: String): Unit = {
      val p = ClickHouseTransferStage.prepare(r,binding,_ => family); val stage = db.staging(_.open(table,binding.hex,name)).unsafeRunSync()
      val at = At(table.name,stage.namespace,stage.source,stage.id); db.write(_.put(intentFor(at))).unsafeRunSync()
      stage.insert(Vector(StagedRow(0,List(StagedValue.Text(p.value)))))
      db.write { v => val hash = ClickHouseTransfer.stageDigest(Vector(p.value)); val proof = StageProof(at,r.kind,Vector(hash),hash,Vector(p.keyId))
        v.put(data(Named,name,proof,Columns.empty.copy(s1 = v.record(stage)))); ClickHouseTransferStage.locators(p,name,0,hash.digest,hash.length).foreach(v.put)
      }.unsafeRunSync()
    }
    def intentFor(at: At) = data(Intent,at.key,at,Columns.empty.copy(s1 = binding.hex))
    def lookupLink(l: Link) = db.read { u => val view = new ClickHouseTransferClosure(u,binding,Bounds.Production,_ => family,(name,p,at,_) => {
      val s = p.at; val raw = u.staged(table,s.namespace,s.source,s.id,at,1).head.values.head.asInstanceOf[StagedValue.Text].value
      assertEquals(ClickHouseTransfer.stageDigest(Vector(raw)),p.frames(at)); Vector(ClickHouseTransferStage.restore(raw,p.kind,binding,_ => family))
    }); view.get(l) }.unsafeRunSync()
    for (k <- family.kinds) {
      val a = make(k,F.gen,0,F.id(1)); val b = make(k,F.gen,1,F.id(2)); val name = k.toString+"/a"
      put(a,name); put(b,k.toString+"/b"); val ka = key(a)
      for (link <- alternate(a)) {
        assertEquals(lookupLink(link),Some(a)); db.write { v => val claim = lookup(v,Alias,ClickHouseTransferStage.alias(link)); v.put(claim.copy(body = ClickHouseTransferStage.id(key(b)))) }.unsafeRunSync()
        assertEquals(intercept[TransferFailure](lookupLink(link)).code,Refusal.MissingLink)
      }
      assertEquals(lookupLink(Link.Exact(ka)),Some(a)); db.write(_.delete(Named,name)).unsafeRunSync()
      assertEquals(intercept[TransferFailure](lookupLink(Link.Exact(ka))).code,Refusal.MissingLink)
    }
  }}
  test("the native primary prefix order agrees with typed contract order, including nested block parents") { ClickHouseFixture { f =>
    import chronicle.storage.transfer.{Fixtures as F}
    val textKeys = for (n <- Vector(Long.MinValue,-1L,0L,Long.MaxValue); text <- Vector("","a","aa","a/","a%","a\u0000","😀")) yield Key(Logical.Adoption,Vector(Part.Text(text),Part.Num(n)))
    val interval = F.spanIntervals.head
    val intervals = for (since <- Vector(None,Some(-2),Some(1)); by <- Vector(None,Some(F.gen))) yield key(interval.copy(since = since,stagedBy = by))
    val parents = textKeys ++ intervals; val keys = (F.seed().records.map(key) ++ parents ++ parents.map(k => ClickHouseTransferStage.blockKey(k,ValueField.Document,BlockBytes))).distinct
    val db = f.engine(); db.createTables(Nil).unsafeRunSync()
    db.write(v => keys.zipWithIndex.foreach((k,i) => v.put(Row("test.ordered",ClickHouseTransferStage.id(k),"",Columns.empty.copy(n1 = i))))).unsafeRunSync()
    val native = db.read(_.range(ponygirls.clickhouse.KeyRange("test.ordered","",None,keys.size+1,false))).unsafeRunSync()
    assertEquals(native.map(r => keys(r.columns.n1.toInt)),keys.sorted(using keyOrder))
  }}
  test("a wrong-form blocked value reports the offending manifest range, not the first range of the kind") {
    ClickHouseTransferRangeFixture.checkOnTarget()
  }

}

private object ClickHouseTransferRangeFixture extends ClickHouseTransferFixtureData {
  def checkOnTarget(): Unit = ClickHouseFixture { f =>
    val t = target(f); val original = authority.collectFirst { case m: Record.Mutation => m }.get
    val later = original.copy(owner = "reserved"); val source = new FrozenMemory(t.id,authority :+ later)
    val altered = new ExportView {
      export source.{witness,requireUnchanged,validateClosure,fileWindow}
      def page(k: Logical,after: Option[Cursor]) = source.page(k,after).map { p =>
        p.copy(records = p.records.map { case m: Record.Mutation if m == later =>
          m.copy(result = Value.Blocked(ValueForm.Opaque,ValueRef(BlockBytes+1L,digest))); case other => other })
      }
    }
    assertNotEquals(rangeOf(key(original)),rangeOf(key(later)))
    val failure = intercept[TransferFailure](run(t.importer.preflight(source.reservation,source.manifest,altered)))
    assertEquals(failure,TransferFailure(Refusal.InvalidRecord,Some(Logical.Mutation),Some(rangeOf(key(later)))))
    assert(run(t.importer.standing()).isInstanceOf[TargetStanding.Empty])
  }
}
