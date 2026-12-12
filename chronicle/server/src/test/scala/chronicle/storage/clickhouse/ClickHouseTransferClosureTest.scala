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

  test("the authority prefix census detects an extra user under either canonical or malformed addressing") { ClickHouseTransferReviewChecks.extraPrimary() }
  test("admitted group products page at the configured answer ceiling") { ClickHouseTransferReviewChecks.nativeAnswer() }
  test("a product too large for the mandatory installing read refuses before reserve") { ClickHouseTransferReviewChecks.installingRead() }
  test("a paired product does not reserve a one-record run") { ClickHouseTransferReviewChecks.pairAdmission() }
  test("a sibling claim cannot borrow another focus's allowance or send an insert on replay") { ClickHouseTransferReviewChecks.pairExecution() }
  test("an additional-consumption upper bound need not be exhausted") { ClickHouseTransferReviewChecks.pairUpperBound() }
  test("the last nonempty Copy may advance to its last key before an empty terminal page") { ClickHouseTransferReviewChecks.terminalProbe() }
  test("a damaged tail reports its value-block kind and the observed block's range") { ClickHouseTransferReviewChecks.damagedRange() }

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

private object ClickHouseTransferReviewChecks extends ClickHouseTransferFixtureData {
  import cats.effect.IO
  import ponygirls.clickhouse.{ClickHouseEngine,EngineConfig,Engines,RuntimeInventory as Physical}
  private def configured[A](f: ClickHouseFixture,answer: Long)(use: (EngineConfig,ClickHouseEngine,Physical,TargetId) => A): A = {
    val cfg = Engines.config(f.db,Engines.Units).copy(maxAnswerBytes = answer)
    val inventory = new Physical(f.db.direct,f.db.name,cfg.units)
    run(ClickHouseEngine.resource(cfg).use(e => IO(use(cfg,e,inventory,TargetId(inventory.identity(),f.db.name,Backend.ClickHouse)))))
  }
  def extraPrimary(): Unit = ClickHouseFixture { f =>
    val t = target(f); val native = new ClickHouseTransferAuthority(binding,Engines.config(f.db,Engines.Units),batches)
    val owner = authority.head.asInstanceOf[Record.User]; val r = new FrozenMemory(t.id,Vector(owner,Record.Epochs(0,0))).reservation
    run(t.engine.createTables(Nil))
    def add(u: Record.User): Row = {
      val row = UserRow.row(StoredUser(u.id,u.login,u.enabled,binding.directory.admins(u.id),u.credentialIdentity))
      run(t.engine.write(v => { v.put(row); v.put(LoginRow.row(u.login -> u.id)) })); row
    }
    def users = { val h = t.physical.current().get; val at: ExportWitness.Target = ExportWitness.Target(r,NativeHead(t.id,h.sequence,utf8(h.id)))
      run(t.engine.read(v => native.page(v,at,Logical.User,None,batches))).records }
    val primary = add(owner); assertEquals(users,Vector(owner: Record))
    val extra = authority(1).asInstanceOf[Record.User]; add(extra)
    assertEquals(users,Vector(owner: Record,extra: Record).sortBy(key)(using keyOrder))
    run(t.engine.write(_.put(primary.copy(key = "/orphan"))))
    refused(Refusal.InvalidRecord,Some(Logical.User))(users)
  }
  def nativeAnswer(): Unit = ClickHouseFixture { f => configured(f,512L*1024) { (cfg,e,physical,id) =>
    val b = Bounds.Production
    val importer = new ClickHouseTransfer(e,physical,cfg,deployment,Placement.Store,digest,digest,digest,b)
    val groups = (1 to b.records).toVector.map(i => Record.Group(TestReceiptFamily.uuid(i),"owner",s"g$i"))
    val source = new FrozenMemory(id,Vector(authority.head,Record.Epochs(0,0)) ++ groups,b); source.admit(importer)
    run(e.createTables(Nil)); val u = authority.head.asInstanceOf[Record.User]
    run(e.write { v => v.put(UserRow.row(StoredUser(u.id,u.login,u.enabled,true,u.credentialIdentity))); v.put(LoginRow.row(u.login -> u.id))
      groups.foreach { case g: Record.Group => v.put(Sharing.groupRow(g.id,g.owner,g.name)); case _ => fail("not a group") }
    })
    val h = physical.current().get; val at: ExportWitness.Target = ExportWitness.Target(source.reservation,NativeHead(id,h.sequence,utf8(h.id)))
    val reader = new ClickHouseTransferAuthority(binding,cfg,b)
    assertEquals(run(e.read(v => reader.page(v,at,Logical.Group,None,b))).records,groups)
  }}
  private def receiptRows(n: Int) = Vector(authority.head,Record.Epochs(n,0)) ++ (1 to n).map(TestReceiptFamily.record)
  def installingRead(): Unit = ClickHouseFixture { f => configured(f,1024L*1024) { (cfg,e,physical,id) =>
    val p = new TestReceiptFamily(false,None,batches.bytes,paddedBytes = 2*BlockBytes)
    val importer = new ClickHouseTransfer(e,physical,cfg,deployment,Placement.Store,digest,digest,digest,batches,Vector(p))
    val source = new FrozenMemory(id,receiptRows(1))
    run(importer.preflight(source.reservation,source.manifest,source).attempt) match {
      case Left(e: TransferFailure) => assertEquals(e,TransferFailure(Refusal.Limit,Some(Logical.IngestReceipt),Some(rangeOf(key(TestReceiptFamily.record(1))))))
      case Left(e) => throw e
      case Right(a) =>
        run(importer.reserve(a)); val at = copyTo(importer,source,!_.phase.isInstanceOf[Phase.Copy])
        intercept[TransferFailure](fill(importer,source,at))
        assert(f.db.rows(s"SELECT ordinal FROM ${p.table.name} LIMIT 1").nonEmpty)
        fail("the product insert landed but its mandatory verification read could not finish")
    }
    assert(run(importer.standing()).isInstanceOf[TargetStanding.Empty])
  }}
  def pairAdmission(): Unit = ClickHouseFixture { f =>
    val b = Bounds(1,batches.bytes); val fam = new TestReceiptFamily(true,None,b.bytes); val t = new Target(f,f.engine(),Engines.Units,b,Placement.Store,Vector(fam))
    val source = new FrozenMemory(t.id,receiptRows(2),b)
    run(t.importer.preflight(source.reservation,source.manifest,source).attempt) match {
      case Left(e: TransferFailure) => assertEquals(e,TransferFailure(Refusal.Limit,Some(Logical.IngestReceipt),Some(rangeOf(key(TestReceiptFamily.record(1))))))
      case Left(e) => throw e
      case Right(a) =>
        run(t.importer.reserve(a)); val at = copyTo(t.importer,source,!_.phase.isInstanceOf[Phase.Copy])
        refused(Refusal.Limit,Some(Logical.IngestReceipt))(fill(t.importer,source,at))
        assert(f.db.rows(s"SELECT ordinal FROM ${fam.table.name} LIMIT 1").nonEmpty)
        fail("each product fit separately, but this admitted pair could not consume its two records")
    }
    assert(run(t.importer.standing()).isInstanceOf[TargetStanding.Empty])
  }
  def pairExecution(): Unit = ClickHouseFixture { f =>
    val fam = new TestReceiptFamily(true,None,batches.bytes,priceSiblings = (r,_) => if (r == TestReceiptFamily.record(1)) 0 else 1)
    def open() = new Target(f,f.engine(),Engines.Units,batches,Placement.Store,Vector(fam))
    val t = open(); val source = new FrozenMemory(t.id,receiptRows(2)); val r = source.reservation
    run(t.importer.reserve(source.admit(t.importer))); var p = copyTo(t.importer,source,!_.phase.isInstanceOf[Phase.Copy])
    while (run(t.engine.read(ClickHouseTransferAuthority.epochs)).isEmpty) p = run(t.importer.fill(r,p,batches)).next
    val before = head(f)
    for (handle <- Vector(t.importer,open().importer)) {
      refused(Refusal.Limit,Some(Logical.IngestReceipt))(run(handle.fill(r,p,batches)))
      assertEquals(head(f),before); assertEquals(run(handle.journal(r)),p); assertEquals(run(handle.committed(r,p.sequence)),None)
      assert(f.db.rows(s"SELECT ordinal FROM ${fam.table.name} LIMIT 1").isEmpty)
    }
  }
  def pairUpperBound(): Unit = ClickHouseFixture { f =>
    val fam = new TestReceiptFamily(false,None,batches.bytes,priceSiblings = (_,_) => 1)
    val t = new Target(f,f.engine(),Engines.Units,batches,Placement.Store,Vector(fam)); val source = new FrozenMemory(t.id,receiptRows(1))
    run(t.importer.reserve(source.admit(t.importer))); ready(t.importer,source)
  }
  def terminalProbe(): Unit = {
    val rows = authority.filter(r => Set(Logical.User,Logical.Epochs)(r.kind))
    val terminal = ClickHouseFixture { f =>
      val t = target(f); val s = new FrozenMemory(t.id,rows); run(t.importer.reserve(s.admit(t.importer)))
      run(t.importer.commit(s.incoming(Progress.Initial))).evidence.asInstanceOf[CommitEvidence.ClickHouse].cost.chargedBytes
    }
    ClickHouseFixture { f =>
      val t = target(f,Engines.Units.copy(bytes = terminal)); val s = new FrozenMemory(t.id,rows)
      run(t.importer.preflight(s.reservation,s.manifest,s).attempt) match {
        case Left(e: TransferFailure) => assertEquals(e.code,Refusal.Limit); assertEquals(e.kind,Some(Logical.User))
        case Left(e) => throw e
        case Right(a) =>
          run(t.importer.reserve(a)); val u = s.incoming(Progress.Initial)
          val c = Cursor(Logical.User,s.witness.snapshot,CursorPosition.Keyset(key(u.page.records.last)))
          refused(Refusal.Limit,Some(Logical.User))(run(t.importer.commit(ImportUnit.prepare(s.reservation,u.expected,u.page.copy(next=Some(c)),batches))))
          assertEquals(run(t.importer.journal(s.reservation)),Progress.Initial)
          fail("a legal final-key continuation did not fit the admitted Copy")
      }
      assert(run(t.importer.standing()).isInstanceOf[TargetStanding.Empty])
    }
  }
  def damagedRange(): Unit = ClickHouseFixture { f =>
    val t = target(f); val json = chronicle.Wire.encode(chronicle.api.Result.codecJson,
      chronicle.api.Result.Mutation(chronicle.api.MutationReceipt(request,"x" * BlockBytes,None)))
    val bytes = canonicalJson(json); val m = Record.Mutation("owner",request,digest.hex,Value.Blocked(ValueForm.SemanticJson,ValueRef(bytes.size,Digest.hash(bytes))),None)
    val blocks = bytes.grouped(BlockBytes).zipWithIndex.map((v,i) => Record.ValueBlock(key(m),ValueField.Result,i.toLong*BlockBytes,v)).toVector
    val source = new FrozenMemory(t.id,Vector(authority.head,Record.Epochs(1,1),m) ++ blocks)
    val altered = new ExportView { export source.{witness,requireUnchanged,validateClosure,fileWindow}
      def page(k: Logical,after: Option[Cursor]) = source.page(k,after).map(p => p.copy(records = p.records.map {
        case b: Record.ValueBlock if b.offset > 0 => b.copy(bytes = b.bytes.updated(0,(b.bytes.head ^ 1).toByte)); case r => r
      })) }
    val err = refused(Refusal.InvalidBytes,Some(Logical.ValueBlock))(run(t.importer.preflight(source.reservation,source.manifest,altered)))
    assertEquals(err.range,Some(rangeOf(key(blocks.last)))); assert(run(t.importer.standing()).isInstanceOf[TargetStanding.Empty])
  }
}
