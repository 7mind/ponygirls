package chronicle.storage.mongodb

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import chronicle.storage.transfer.ImportClosure.*
import chronicle.storage.transfer.{Fixtures as F}
import java.util.UUID
import org.bson.BsonDocument
import ponygirls.mongodb.{Doc, ReadUnit, ServerSuite, Stored, WriteUnit}

/** Size the real stage envelope of visible intervals, not a byte array standing in for a lineage. */
final class MongoTransferGroupTest extends ServerSuite {
  import MongoTransferKindSeam.*
  private final class Intervals(max: Int) extends MongoTransferKindSeam {
    val family = FamilyOrder.Publication
    val kinds = Set(Kind.Interval); val collections = Vector.empty
    override val groups = Map(Kind.Interval -> GroupLimit(2,max,Bounds.Production.bytes))
    def stage(row: Record): NativeRow = row match {
      case r: Record.Interval => NativeRow(Doc("lineage" -> Doc.text(r.lineage.toString),"lane" -> Doc.int(r.segment.ordinal),
        "since" -> Doc.optional(r.since)(Doc.int),"by" -> Doc.optional(r.stagedBy)(v => Doc.text(v.toString)),
        "loMajor" -> Doc.int(r.lo.major),"lo" -> Doc.long(r.lo.minor),"hiMajor" -> Doc.int(r.hi.major),"hi" -> Doc.long(r.hi.minor),
        "origin" -> Doc.text(r.origin.toString),"until" -> Doc.optional(r.until)(Doc.int)),Vector.empty)
      case _ => throw TransferFailure(Refusal.InvalidRecord)
    }
    def restore(kind: Kind, doc: BsonDocument): Record = {
      val s = Stored("interval",doc)
      Record.Interval(UUID.fromString(s.text("lineage")), SegmentKind.fromOrdinal(s.int("lane")), s.intOption("since"),
        s.textOption("by").map(UUID.fromString), Position(s.int("loMajor"),s.long("lo")),UUID.fromString(s.text("origin")),
        s.intOption("until"),Position(s.int("hiMajor"),s.long("hi")))
    }
    def cost(row: Record, source: FrozenRecord) = IO.pure(Cost(0,0,0,0))
    def validate(view: StageView, focus: Record, pos: Option[Bytes]): Option[Bytes] = {
      val rows = view.group(Kind.Interval,key(focus).parts.take(2)).map(_.asInstanceOf[Record.Interval]); validateIntervals(rows); None
    }
    def coverage(view: StageView,pos: Option[Bytes]) = None
    // Only the validation step of this measurement family runs; there is no product representation being tested here.
    def promote(u: WriteUnit, s: StageView, r: Record, p: Option[Bytes]) = throw TransferFailure(Refusal.UnrepresentableStaging)
    def page(u: ReadUnit, a: ExportWitness.Target, k: Kind, p: Option[Cursor], b: Bounds) = throw TransferFailure(Refusal.UnrepresentableStaging)
    def productBlock(u: ReadUnit, a: ExportWitness.Target, o: BlockObligation, n: Long) = throw TransferFailure(Refusal.InvalidBytes)
    def checkProducts(u: ReadUnit, a: ExportWitness.Target, p: Option[Bytes], b: Bounds) = None
  }
  private val base = F.spanIntervals.head
  private def sample(i: Int): Record.Interval = base.copy(lo = Position(0,i), hi = Position(0,i + 1L),since = Some(i % 2))
  database.test("native primary order agrees with typed contract order, including nested parents and component prefixes") { db =>
    val origin = F.id(9)
    val extra = for (n <- Vector(Long.MinValue,-1L,0L,Long.MaxValue); text <- Vector("","a","aa","a/","a\u0000","😀")) yield
      Key(Kind.Adoption,Vector(Part.Text(text),Part.Num(n)))
    val intervals = for (since <- Vector(None,Some(-2),Some(1)); by <- Vector(None,Some(origin))) yield
      key(base.copy(since = since,stagedBy = by))
    val parents = extra ++ intervals
    val keys = (F.seed().records.map(key) ++ parents ++ parents.map(p => MongoTransferStage.blockKey(p,ValueField.Document,BlockBytes))).distinct
    val store = db.store()
    store.write { unit => keys.zipWithIndex.foreach((k,i) => unit.in("ordered").insert(Doc("_id" -> Doc.text(MongoTransferStage.id(k)),"i" -> Doc.int(i)))) }
    assertEquals(db.rows("ordered").map(d => keys(d.getInt32("i").getValue)),keys.sorted(using keyOrder))
  }
  database.test("largest admitted visible interval group is measured, ordered, and checked inside a validation transaction") { db =>
    val store = db.store(); val collection = MongoTransferStage.collection
    store.direct.ensure(collection.name,collection.indexes)
    val maximum = store.limits.unitDocuments; val family = new Intervals(maximum)
    val staging = new MongoTransferStage(Digest.hash(utf8(db.name)),_ => family)
    val single = MongoTransferStage.size(staging.document(sample(0)))
    val count = maximum.min(((Bounds.Production.bytes - single) / single).toInt)
    (0 until count).grouped(Bounds.Production.records).foreach { group =>
      val docs = group.map(i => staging.document(sample(i)))
      store.write(unit => collection.in(unit).insertAll(docs))
    }
    def validate(): Unit = {
      val start = System.nanoTime()
      val done = ponygirls.mongodb.BoundedMeasuredWrite(store,Bounds.Production.bytes) { unit =>
        val view = new staging.View(unit,Bounds.Production); val focus = view.get(Link.Exact(key(sample(0)))).get
        family.validate(view,focus,None)
        ponygirls.mongodb.MeasuredWrite.Record("group_receipt", Doc("_id" -> Doc.text("checked")), ())
      }
      println(s"interval group rows=$count stagedBson=${single*count} oneBson=$single elapsedMs=${(System.nanoTime()-start)/1000000} $done")
    }
    validate()
    store.write(unit => collection.in(unit).insert(staging.document(sample(count))))
    assertEquals(intercept[TransferFailure](validate()).code,Refusal.Limit)
    assertEquals(db.rows("group_receipt").size,1)
  }
  database.test("frozen primary census refuses the first interval beyond its family's declared group before admission") { db =>
    val target = MongoTransferProtocolTest.open(db).use(_.targetId).unsafeRunSync()
    val header = F.header(Placement.Store); val r = Reservation(Frozen(FreezeRequest(FreezeId(header.freeze),target,header.placement),header),F.hash)
    val family = new Intervals(2)
    val input = new ExportView {
      def witness = ExportWitness.Source(r.frozen)
      def page(k: Kind, after: Option[Cursor]) = IO.pure(Page(Vector(sample(0),sample(1),sample(2)),None))
      def validateClosure = IO.unit; def requireUnchanged = IO.unit
      def fileWindow(f: FileId,o: Long,n: Int) = IO.raiseError(TransferFailure(Refusal.InvalidBytes))
    }
    val walk = new MongoTransferPreflight(r,input,_ => family,db.store().limits)
    val err = intercept[TransferFailure](walk.view.page(Kind.Interval,None).unsafeRunSync())
    assertEquals(err,TransferFailure(Refusal.Limit,Some(Kind.Interval),Some(rangeOf(key(sample(2))))))
    assertEquals(db.rows(MongoTransferJournal.control.name),Vector.empty)
  }
}
