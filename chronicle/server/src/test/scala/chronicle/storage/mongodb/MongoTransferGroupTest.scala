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
  private class Intervals(max: Int) extends MongoTransferKindSeam {
    val family: FamilyOrder = FamilyOrder.Publication
    def kinds: Set[Kind] = Set(Kind.Interval,Kind.Generation)
    var observed = 0
    val collections = Vector.empty
    override val groups = Map(Kind.Interval -> GroupLimit(2,max,Bounds.Production.bytes))
    def stage(row: Record): NativeRow = row match {
      case r: Record.Interval => NativeRow(Doc("lineage" -> Doc.text(r.lineage.toString),"lane" -> Doc.int(r.segment.ordinal),
        "since" -> Doc.optional(r.since)(Doc.int),"by" -> Doc.optional(r.stagedBy)(v => Doc.text(v.toString)),
        "loMajor" -> Doc.int(r.lo.major),"lo" -> Doc.long(r.lo.minor),"hiMajor" -> Doc.int(r.hi.major),"hi" -> Doc.long(r.hi.minor),
        "origin" -> Doc.text(r.origin.toString),"until" -> Doc.optional(r.until)(Doc.int)),Vector.empty)
      case r: Record.Generation if r.retired && r.format.isEmpty && r.lineage.isEmpty && r.run.isEmpty =>
        NativeRow(Doc("session" -> Doc.text(r.id.session.toString), "id" -> Doc.text(r.id.id.toString), "rev" -> Doc.int(r.revision),
          "profile" -> Doc.text(r.profile), "count" -> Doc.long(r.passageCount)),Vector.empty)
      case _ => throw TransferFailure(Refusal.InvalidRecord)
    }
    def restore(kind: Kind, doc: BsonDocument): Record = {
      val s = Stored("interval",doc)
      if (kind == Kind.Generation) Record.Generation(GenerationId(UUID.fromString(s.text("session")),UUID.fromString(s.text("id"))),
        s.int("rev"),s.text("profile"),None,s.long("count"),true,None,None)
      else Record.Interval(UUID.fromString(s.text("lineage")), SegmentKind.fromOrdinal(s.int("lane")), s.intOption("since"),
        s.textOption("by").map(UUID.fromString), Position(s.int("loMajor"),s.long("lo")),UUID.fromString(s.text("origin")),
        s.intOption("until"),Position(s.int("hiMajor"),s.long("hi")))
    }
    def cost(row: Record, source: FrozenRecord) = IO.pure(Cost(0,0,0,0))
    def validate(view: StageView, focus: Record, pos: Option[Bytes]): Option[Bytes] = {
      if (focus == sample(0)) {
        val rows = view.group(Kind.Interval,key(focus).parts.take(2)).map(_.asInstanceOf[Record.Interval])
        validateIntervals(rows); observed = rows.size
      }; None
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
  database.test("interval group boundary through frozen admission, actual control probes, and the journaled group validation") { db =>
    val bounds = Bounds.Production; val maximum = ServerSuite.Limits.unitDocuments; val family = new Intervals(maximum)
    val archive = new Intervals(maximum) {
      override val family: FamilyOrder = FamilyOrder.Archive
      override def kinds = Set(Kind.Source)
      override val groups = Map.empty[Kind,GroupLimit]
      override def stage(row: Record) = row match {
        case r: Record.Source if r.tombstone && r.published.isEmpty => NativeRow(Doc("s" -> Doc.text(r.session.toString),
          "owner" -> Doc.text(r.owner),"key" -> Doc.text(r.sourceKey),"rev" -> Doc.int(r.revision)),Vector.empty)
        case _ => throw TransferFailure(Refusal.InvalidRecord)
      }
      override def restore(k: Kind, d: BsonDocument) = { val r = Stored("source",d)
        Record.Source(UUID.fromString(r.text("s")),r.text("owner"),r.text("key"),r.int("rev"),None,true) }
    }
    val staging = new MongoTransferStage(F.hash,_ => family)
    val single = MongoTransferStage.size(staging.document(sample(0)))
    val count = maximum.min(((bounds.bytes - single) / single).toInt)
    def shape(n: Int) = {
      val source = Record.Source(F.session,F.owner,"closed",1,None,true)
      val gen = Record.Generation(GenerationId(F.session,F.gen),1,F.profile,None,0,true,None,None)
      val seed = MongoTransferProtocolTest.authoritySeed
      seed.copy(header = seed.header.copy(freeze = UUID.randomUUID()), records = seed.records ++ Vector(source,gen) ++ Vector.tabulate(n)(sample))
    }
    def withArchive(n: Int)(work: (StoreExport,MongoTransfer,Reservation,SealedManifest) => IO[Unit]) = {
      val seed = shape(n)
      F.memory(seed,F.Options()).use { pair =>
        MongoTransfer.open(db.endpoint,ServerSuite.Limits,MongoTransferProtocolTest.deployment(seed),bounds,families = Vector(archive,family)).use { target => for {
          id <- target.targetId; frozen <- pair.source.freeze(FreezeRequest(FreezeId(seed.header.freeze),id,seed.header.placement))
          manifest <- pair.source.exporting(bounds)(ExportView.scan(_,bounds)); _ <- work(pair.source,target,Reservation(frozen,manifest.root),manifest)
        } yield () }
      }
    }
    val beyond = withArchive(count + 1) { (source,target,r,m) => for {
      denied <- source.exporting(bounds)(target.preflight(r,m,_)).attempt; standing <- target.standing()
      _ <- IO { assertEquals(denied.left.toOption,Some(TransferFailure(Refusal.Limit,Some(Kind.Interval),Some(rangeOf(key(sample(count))))))); assert(standing.isInstanceOf[TargetStanding.Empty]) }
    } yield () }
    val fits = withArchive(count) { (source,target,r,m) =>
      def drive(p: Progress): IO[JournalEntry] = p.phase match {
        case Phase.Copy(k,after) => source.exporting(bounds)(_.page(k,after)).flatMap(pg => target.commit(ImportUnit.prepare(r,p,pg,bounds))).flatMap(e => IO.defer(drive(e.next)))
        case _: Phase.Link => for {
          start <- IO(System.nanoTime()); e <- target.fill(r,p,bounds)
          out <- if (family.observed == 0) IO.defer(drive(e.next)) else IO {
            println(s"closed interval group rows=${family.observed} stagedBson=${single*count} oneBson=$single elapsedMs=${(System.nanoTime()-start)/1000000} ${e.evidence}"); e
          }
        } yield out
        case _ => IO.raiseError(new AssertionError("did not validate interval group"))
      }
      for {
        a <- source.exporting(bounds)(target.preflight(r,m,_)); _ <- target.reserve(a); e <- drive(Progress.Initial)
        saved <- target.committed(r,e.expected.sequence); _ <- IO { assertEquals(saved,Some(e)); assertEquals(family.observed,count); assertEquals(db.rows(Users.collection.name),Vector.empty) }
      } yield ()
    }
    (beyond *> fits).unsafeRunSync()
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
    val walk = new MongoTransferPreflight(r,input,_ => family,db.store().limits,Bounds.Production)
    val err = intercept[TransferFailure](walk.view.page(Kind.Interval,None).unsafeRunSync())
    assertEquals(err,TransferFailure(Refusal.Limit,Some(Kind.Interval),Some(rangeOf(key(sample(2))))))
    assertEquals(db.rows(MongoTransferJournal.control.name),Vector.empty)
  }
}
