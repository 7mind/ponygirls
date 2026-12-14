package chronicle

import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import chronicle.PostgresTransferBlockSeam as B
import chronicle.PostgresFrozenTransferBatch as N
import chronicle.PostgresTransferFence.ReadSession
import chronicle.PostgresTransferOrderSeam.*
import java.io.*
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{Path, StandardOpenOption as O}
import java.security.{DigestOutputStream, MessageDigest}
import java.util.UUID
import scala.collection.mutable.ArrayBuffer
import scala.util.control.NonFatal

/** An append-only arena of immutable sorted leaf runs and their routing pages. Only the stamped
  * root replacement commits an arena prefix. Keys on disk are encoded from Identity, not from
  * Manifest.Key: in particular an after/covering probe containing a tag has no write path. */
private[chronicle] object PostgresTransferOrderDirectory extends N.Factory {
  private val Head = "order-state"
  private val Pending = "order-state-next"
  private val Arena = "order-runs"
  private[chronicle] val reserved = Set(Head,Pending,Arena)
  val RangeFile = "block-ranges"
  private type Raw = Array[Byte]
  private def check(ok: Boolean, code: Refusal): Unit = if (!ok) throw TransferFailure(code)
  private def sha(a: Raw): Raw = MessageDigest.getInstance("SHA-256").digest(a)
  private val emptyHash = sha(Array.emptyByteArray)
  private val hashSize = emptyHash.length
  private def equal(a: Raw,b: Raw): Boolean = java.util.Arrays.equals(a,b)
  private def encode(f: DataOutputStream => Unit): Raw = {
    val out = new ByteArrayOutputStream(); f(new DataOutputStream(out)); out.toByteArray
  }
  private def parse[A](a: Raw)(f: DataInputStream => A): A = try {
    val in = new DataInputStream(new ByteArrayInputStream(a)); val v = f(in)
    check(in.available() == 0,Refusal.JournalDivergence); v
  } catch { case _: IOException | _: IndexOutOfBoundsException | _: IllegalArgumentException => throw TransferFailure(Refusal.JournalDivergence) }
  private type Out = DataOutputStream
  private type In = DataInputStream
  private def length(in: In): Int = { val n = in.readInt(); check(n >= 0 && n <= in.available(),Refusal.JournalDivergence); n }
  private def blob(out: Out,b: Raw): Unit = { out.writeInt(b.length); out.write(b) }
  private def blob(in: In): Raw = in.readNBytes(length(in))
  private def text(out: Out,s: String): Unit = PostgresTransferBlockDirectory.writeUtf8(out,s,Int.MaxValue)
  private def text(in: In): String = UTF_8.newDecoder().decode(ByteBuffer.wrap(blob(in))).toString
  private def uuid(out: Out,id: UUID): Unit = { out.writeLong(id.getMostSignificantBits); out.writeLong(id.getLeastSignificantBits) }
  private def uuid(in: In): UUID = new UUID(in.readLong(),in.readLong())
  private def opt[A](out: Out,a: Option[A])(put: A => Unit): Unit = { out.writeBoolean(a.nonEmpty); a.foreach(put) }
  private def opt[A](in: In)(read: => A): Option[A] = Option.when(in.readBoolean())(read)
  private def many[A](out: Out,seq: Iterable[A])(put: A => Unit): Unit = { out.writeInt(seq.size); seq.foreach(put) }
  private def many[A](in: In)(read: => A): Vector[A] = Vector.fill(length(in))(read)
  private def bad: Nothing = throw TransferFailure(Refusal.JournalDivergence)
  private def hash(in: In): Raw = { val b = new Array[Byte](hashSize); in.readFully(b); b }
  private def fixed(out: Out,p: FixedPart): Unit = p match {
    case Part.Num(n) => out.writeByte(0); out.writeLong(n)
    case Part.Id(id) => out.writeByte(1); uuid(out,id)
    case Part.Archive(ArchiveOrigin.Epoch(id)) => out.writeByte(2); uuid(out,id)
    case Part.Archive(ArchiveOrigin.Legacy(r)) => out.writeByte(3); uuid(out,r.session); out.writeInt(r.revision)
    case Part.Hash(h) => out.writeByte(4); out.write(h.bytes.toArray)
    case Part.OptionalNum(n) => out.writeByte(5); opt(out,n)(out.writeInt)
    case Part.OptionalId(id) => out.writeByte(6); opt(out,id)(uuid(out,_))
  }
  private def fixed(in: In): FixedPart = in.readUnsignedByte() match {
    case 0 => Part.Num(in.readLong()); case 1 => Part.Id(uuid(in)); case 2 => Part.Archive(ArchiveOrigin.Epoch(uuid(in)))
    case 3 => Part.Archive(ArchiveOrigin.Legacy(RevisionId(uuid(in),in.readInt())))
    case 4 => Part.Hash(Digest(hash(in).toVector)); case 5 => Part.OptionalNum(opt(in)(in.readInt()))
    case 6 => Part.OptionalId(opt(in)(uuid(in))); case _ => bad
  }
  private def index(out: Out,id: IndexId): Unit = {
    text(out,id.namespace); uuid(out,id.session); id.subject match {
      case IndexSubject.Head(n) => out.writeBoolean(false); out.writeInt(n)
      case IndexSubject.Publication(v) => out.writeBoolean(true); uuid(out,v)
    }; text(out,id.version)
  }
  private def index(in: In): IndexId = IndexId(text(in),uuid(in),if (in.readBoolean()) IndexSubject.Publication(uuid(in)) else IndexSubject.Head(in.readInt()),text(in))
  private def identity(out: Out,id: Identity): Unit = id match {
    case Identity.Fixed(k,ps) => out.writeByte(0); out.writeInt(k.id); many(out,ps)(fixed(out,_))
    case Identity.Expectation(ns,s) => out.writeByte(1); text(out,ns); uuid(out,s)
    case Identity.Installation(id) => out.writeByte(2); index(out,id)
    case Identity.Pieces(id,s) => out.writeByte(3); index(out,id); opt(out,s)(v => { out.writeInt(v.ordinal); text(out,v.id) })
    case Identity.Account(ns,a) => out.writeByte(4); text(out,ns); text(out,a)
    case Identity.Membership(ns,a,g) => out.writeByte(5); text(out,ns); text(out,a); text(out,g)
    case Identity.Omission(ns,s,c,n) => out.writeByte(6); text(out,ns); uuid(out,s); uuid(out,c); out.writeInt(n)
  }
  private val kindsById = Kind.values.map(k => k.id -> k).toMap
  private def identity(in: In): Identity = in.readUnsignedByte() match {
    case 0 => Identity.Fixed(kindsById.getOrElse(in.readInt(),bad),many(in)(fixed(in)))
    case 1 => Identity.Expectation(text(in),uuid(in)); case 2 => Identity.Installation(index(in))
    case 3 => Identity.Pieces(index(in),opt(in)(Slot(in.readInt(),text(in))))
    case 4 => Identity.Account(text(in),text(in)); case 5 => Identity.Membership(text(in),text(in),text(in))
    case 6 => Identity.Omission(text(in),uuid(in),uuid(in),in.readInt()); case _ => bad
  }
  private def canonical(id: Identity): Key = {
    def index(i: IndexId) = Vector(Part.Text(i.namespace),Part.Id(i.session),Part.Subject(i.subject),Part.Text(i.version))
    id match {
      case Identity.Fixed(k,p) => Key(k,p)
      case Identity.Expectation(n,s) => Key(Kind.IndexExpectation,Vector(Part.Text(n),Part.Id(s)))
      case Identity.Installation(i) => Key(Kind.IndexInstallation,index(i))
      case Identity.Pieces(i,s) => Key(Kind.IndexPiece,index(i) ++ s.toVector.flatMap(x => Vector(Part.Num(x.ordinal),Part.Text(x.id))))
      case Identity.Account(n,a) => Key(Kind.AdmissionAccount,Vector(Part.Text(n),Part.Text(a)))
      case Identity.Membership(n,a,g) => Key(Kind.AdmissionMember,Vector(Part.Text(n),Part.Text(a),Part.Text(g)))
      case Identity.Omission(n,s,c,a) => Key(Kind.IndexOmission,Vector(Part.Text(n),Part.Id(s),Part.Id(c),Part.Num(a)))
    }
  }
  private def heap(out: Out,h: Heap): Unit = { val f=h.identity; out.writeLong(f.relation); out.writeLong(f.tablespace); out.writeLong(f.file); out.writeLong(h.horizonBlocks) }
  private def heap(in: In): Heap = Heap(HeapFile(in.readLong(),in.readLong(),in.readLong()),in.readLong())
  private def heaps(out: Out,hs: Set[Heap]): Unit = many(out,hs.toVector.sortBy(h => (h.identity.relation,h.identity.tablespace,h.identity.file,h.horizonBlocks)))(heap(out,_))
  private def address(out: Out,a: Address): Unit = {
    many(out,a.parts) {
      case B.Coordinate.Id(v) => out.writeByte(0); uuid(out,v)
      case B.Coordinate.Number(v) => out.writeByte(1); out.writeLong(v)
      case B.Coordinate.Hash(v) => out.writeByte(2); out.write(v.bytes.toArray)
    }; opt(out,a.tuple)(t => { heap(out,t.heap); out.writeLong(t.block); out.writeInt(t.slot) })
  }
  private def address(in: In): Address = Address(many[Component](in)(in.readUnsignedByte() match {
    case 0 => B.Coordinate.Id(uuid(in)); case 1 => B.Coordinate.Number(in.readLong()); case 2 => B.Coordinate.Hash(Digest(hash(in).toVector)); case _ => bad
  }),opt(in)(TupleAt(heap(in),in.readLong(),in.readInt())))
  private def frontier(out: Out,f: Frontier): Unit = f match {
    case Frontier.Start => out.writeByte(0); case Frontier.End => out.writeByte(1)
    case Frontier.At(w,a,k,h) => out.writeByte(2); out.writeInt(w); address(out,a); opt(out,k)(identity(out,_)); opt(out,h)(heap(out,_))
  }
  private def frontier(in: In): Frontier = in.readUnsignedByte() match {
    case 0 => Frontier.Start; case 1 => Frontier.End
    case 2 => Frontier.At(in.readInt(),address(in),opt(in)(identity(in)),opt(in)(heap(in))); case _ => bad
  }
  private def entry(out: Out,e: Entry): Unit = {
    e.span match {
      case Span.One(k) => out.writeByte(0); identity(out,k)
      case Span.Closed(lo,hi) => out.writeByte(1); identity(out,lo); identity(out,hi)
      case Span.Parent(k,s) => out.writeByte(2); identity(out,k); many(out,s)(v => out.writeByte(v.ordinal))
    }; address(out,e.locator)
  }
  private def entry(in: In): Entry = Entry(in.readUnsignedByte() match {
    case 0 => Span.One(identity(in)); case 1 => Span.Closed(identity(in),identity(in))
    case 2 => Span.Parent(identity(in),many(in)(ChildColumn.fromOrdinal(in.readUnsignedByte()))); case _ => bad
  },address(in))
  private def mark(out: Out,b: BlockStart): Unit = { identity(out,b.parent); out.writeInt(b.field.ordinal); out.writeLong(b.offset) }
  private def mark(in: In): BlockStart = BlockStart(identity(in),ValueField.fromOrdinal(in.readInt()),in.readLong())
  private def boundary(out: Out,b: Boundary): Unit = { mark(out,b.start); out.writeLong(b.position.ordinal); out.writeLong(b.position.intraElement); address(out,b.locator) }
  private def boundary(in: In): Boundary = Boundary(mark(in),B.ElementPosition(in.readLong(),in.readLong()),address(in))
  private def proof(s: Step): Raw = {
    val h=MessageDigest.getInstance("SHA-256"); val o=new DataOutputStream(new DigestOutputStream(OutputStream.nullOutputStream(),h))
    frontier(o,s.before); frontier(o,s.through); many(o,s.entries)(entry(o,_)); many(o,s.boundaries)(boundary(o,_)); heaps(o,s.reads); h.digest()
  }
  /** Conservative charge for the additional comparison keys, UTF-8/encoded copies, sort references
    * and leaf builders. Charge from the supplied typed input, before building any of them. A large
    * admitted singleton forms its own run: the sort budget is not a new source admission limit. */
  private def idCost(k: Identity): Long = k match {
    case Identity.Fixed(_,p) => 256L + 192L*p.size
    case Identity.Expectation(n,_) => 512L + 32L*n.length
    case Identity.Installation(id) => 768L + 32L*(id.namespace.length.toLong + id.version.length)
    case Identity.Pieces(id,s) => 1024L + 32L*(id.namespace.length.toLong + id.version.length + s.fold(0)(_.id.length))
    case Identity.Account(n,a) => 512L + 32L*(n.length.toLong + a.length)
    case Identity.Membership(n,a,g) => 640L + 32L*(n.length.toLong + a.length + g.length)
    case Identity.Omission(n,_,_,_) => 640L + 32L*n.length
  }
  private def addressCost(a: Address) = 256L + 160L*a.parts.size + 256L*a.tuple.size
  private[chronicle] def charge(e: Entry): Long = addressCost(e.locator) + (e.span match {
    case Span.One(k) => idCost(k)
    case Span.Closed(lo,hi) => idCost(lo) + idCost(hi)
    case Span.Parent(k,s) => idCost(k) + 32L*s.size
  })
  private def charge(b: Boundary): Long = 256L + idCost(b.start.parent) + addressCost(b.locator)
  // Use one existing transfer unit of additional charged candidates, independent of heap maximum
  // and archive size. Durable routing/merge pages are separately bounded by fan-out and charge.
  private[chronicle] val SortBudget = Bounds.Production.bytes

  // Routing keys are always encoded from stored identities. Query points have no encoding method.
  private sealed trait Point
  private case object First extends Point
  private case class Item(k: Key) extends Point
  private case class Grid(k: Key, f: Int, at: Long) extends Point
  private case class Receipt(phase: Int, hash: Raw) extends Point
  private def cmp(a: Point,b: Point): Int = (a,b) match {
    case (First,First) => 0; case (First,_) => -1; case (_,First) => 1
    case (Item(x),Item(y)) => keyOrder.compare(x,y); case (_:Item,_) => -1; case (_,_:Item) => 1
    case (Grid(x,f,n),Grid(y,g,m)) => val k=keyOrder.compare(x,y); if (k!=0) k else if (f!=g) f.compare(g) else n.compare(m)
    case (_:Grid,_) => -1; case (_,_:Grid) => 1
    case (Receipt(x,a),Receipt(y,b)) => if (x==y) java.util.Arrays.compareUnsigned(a,b) else x.compare(y)
  }
  private case class Route(raw: Raw,point: Point)
  // Field routes name actual parent keys. A native frontier is never converted to a manifest cursor.
  private def fieldRoute(k: Key,f: ValueField): Route = {
    val _=encodeKey(k); valueForm(k.kind,f)
    val raw=encode { o => o.writeByte(4); o.writeInt(k.kind.id); many(o,k.parts) {
      case Part.Text(t) => o.writeByte(0); text(o,t)
      case Part.Subject(v) => o.writeByte(1); v match {
        case IndexSubject.Head(r) => o.writeBoolean(false); o.writeInt(r)
        case IndexSubject.Publication(id) => o.writeBoolean(true); uuid(o,id)
      }
      case p: FixedPart => o.writeByte(2); fixed(o,p)
      case _ => throw TransferFailure(Refusal.InvalidRecord)
    }; o.writeInt(f.ordinal) }
    Route(raw,Grid(k,f.ordinal,0))
  }
  private def fieldPoint(i: In): Grid = {
    val k=kindsById.getOrElse(i.readInt(),bad)
    val parts=many(i) { i.readUnsignedByte() match {
      case 0 => Part.Text(text(i)); case 1 => Part.Subject(if(i.readBoolean()) IndexSubject.Publication(uuid(i)) else IndexSubject.Head(i.readInt()))
      case 2 => fixed(i); case _ => bad
    }}
    Grid(Key(k,parts),i.readInt(),0)
  }
  private def route(raw: Raw): Route = Route(raw,parse(raw) { in => in.readUnsignedByte() match {
    case 0 => Item(canonical(identity(in)))
    case 1 => val b=mark(in); Grid(canonical(b.parent),b.field.ordinal,b.offset)
    case x @ (2|3) => Receipt(x,hash(in)); case 4 => fieldPoint(in); case _ => bad
  }})
  private def route(id: Identity): Route = Route(encode(o => { o.writeByte(0); identity(o,id) }),Item(canonical(id)))
  private def ticket(compare: Boolean,f: Frontier): Route = {
    val tag=if (compare) 3 else 2; val h=MessageDigest.getInstance("SHA-256")
    frontier(new DataOutputStream(new DigestOutputStream(OutputStream.nullOutputStream(),h)),f); val digest=h.digest()
    Route(Array(tag.toByte) ++ digest,Receipt(tag,digest))
  }
  private trait Extent { def lo: Route; def hi: Route; def prefix: Boolean; def weight: Long }
  private case class Cell(lo: Route,hi: Route,prefix: Boolean,raw: Raw,matched: Boolean) extends Extent {
    def weight: Long = 512L + 16L*(raw.length.toLong + lo.raw.length + hi.raw.length)
  }
  private def cell(raw: Raw,matched: Boolean = false): Cell = parse(raw) { in => in.readUnsignedByte() match {
    case 0 => entry(in).span match {
      case Span.Closed(a,b) => Cell(route(a),route(b),false,raw,matched)
      case Span.One(k) => val r=route(k); Cell(r,r,false,raw,matched)
      case Span.Parent(k,_) => val r=route(k); Cell(r,r,true,raw,matched)
    }
    case 1 => val b=boundary(in); val r=Route(encode(o => { o.writeByte(1); mark(o,b.start) }),Grid(canonical(b.start.parent),b.start.field.ordinal,b.start.offset)); Cell(r,r,false,raw,matched)
    case 4 => val r=route(blob(in)); in.skipNBytes(length(in)); Cell(r,r,false,raw,matched)
    case t @ (2|3) => val h=hash(in); hash(in); val r=Route(Array(t.toByte) ++ h,Receipt(t,h)); Cell(r,r,false,raw,matched)
    case _ => bad
  }}
  private def separated(a: Extent,b: Point): Boolean = cmp(a.hi.point,b) < 0 && !(a.prefix && ((a.hi.point,b) match {
    case (Item(k),Item(next)) => next.parts.startsWith(k.parts); case _ => false
  }))
  private def suffixSize(kind: Kind): Int = kind match {
    case Kind.RecordKey | Kind.Passage | Kind.Piece | Kind.IndexPiece => 2
    case Kind.Message | Kind.RevisionFile | Kind.File | Kind.FileBlock | Kind.FileExtent | Kind.Span | Kind.Context |
         Kind.PieceLink | Kind.PublicationTag | Kind.LineageTag | Kind.TagDelta => 1
    case _ => throw TransferFailure(Refusal.InvalidRecord,Some(kind))
  }
  private def validate(k: Kind,e: Entry): Unit = {
    def full(id: Identity, suffix: Vector[ChildColumn] = Vector.empty): Key = {
      val p=canonical(id); check(p.kind==k && p.parts.nonEmpty,Refusal.InvalidRecord)
      val child=p.copy(parts=p.parts ++ suffix.map {
        case ChildColumn.Number => Part.Num(0); case ChildColumn.Id => Part.Id(new UUID(0,0))
        case ChildColumn.Text => Part.Text(""); case ChildColumn.Hash => Part.Hash(Digest(emptyHash.toVector))
      }); val _=encodeKey(child); p
    }
    e.span match {
      case Span.One(id) => full(id); ()
      case Span.Closed(l,h) => val a=full(l); val b=full(h); val n=suffixSize(k)
        check(a.parts.dropRight(n)==b.parts.dropRight(n) && keyOrder.lteq(a,b),Refusal.InvalidRecord)
      case Span.Parent(id,s) => check(s.size==suffixSize(k),Refusal.InvalidRecord); full(id,s); ()
    }
  }

  // A page is an independently authenticated frame. Child references identify immutable contents,
  // not filenames or JVM objects. The prefix chain also authenticates unreachable older generations.
  private case class Ptr(at: Long,n: Int,h: Raw)
  private case class Run(lo: Route,hi: Route,prefix: Boolean,p: Ptr) extends Extent {
    def weight: Long = 512L + 16L*(lo.raw.length.toLong+hi.raw.length)
  }
  private def pointer(o: Out,p: Ptr): Unit = { o.writeLong(p.at); o.writeInt(p.n); o.write(p.h) }
  private def pointer(i: In): Ptr = Ptr(i.readLong(),i.readInt(),hash(i))
  private def run(o: Out,r: Run): Unit = { blob(o,r.lo.raw); blob(o,r.hi.raw); o.writeBoolean(r.prefix); pointer(o,r.p) }
  private def run(i: In): Run = Run(route(blob(i)),route(blob(i)),i.readBoolean(),pointer(i))
  private case class Tail(count: Long,bytes: Long,h: Raw) {
    def add(n: Int,d: Raw): Tail = Tail(Math.incrementExact(count),Math.addExact(bytes,4L+hashSize+n),sha(h ++ d))
  }
  private def empty = Tail(0,0,emptyHash)
  private def tail(o: Out,t: Tail): Unit = { o.writeLong(t.count); o.writeLong(t.bytes); o.write(t.h) }
  private def tail(i: In): Tail = Tail(i.readLong(),i.readLong(),hash(i))
  private case class PartState(root: Option[Ptr],built: Frontier,compared: Frontier,count: Long,matches: Long,deps: Set[Heap],epoch: Long)
  private def initial = PartState(None,Frontier.Start,Frontier.Start,0,0,Set.empty,0)
  private def part(o: Out,s: PartState): Unit = {
    opt(o,s.root)(pointer(o,_)); frontier(o,s.built); frontier(o,s.compared); o.writeLong(s.count); o.writeLong(s.matches); heaps(o,s.deps); o.writeLong(s.epoch)
  }
  private def part(i: In): PartState = PartState(opt(i)(pointer(i)),frontier(i),frontier(i),i.readLong(),i.readLong(),many(i)(heap(i)).toSet,i.readLong())
  private def put(c: FileChannel,at: Long,b: Raw): Unit = {
    val buf=ByteBuffer.wrap(b); while (buf.hasRemaining) check(c.write(buf,at+buf.position())>0,Refusal.SourceLayout)
  }
  private def get(c: FileChannel,at: Long,n: Int): Raw = {
    check(n>=0 && at>=0 && at<=c.size()-n,Refusal.JournalGap)
    val buf=ByteBuffer.allocate(n); while (buf.hasRemaining) check(c.read(buf,at+buf.position())>0,Refusal.JournalGap); buf.array()
  }
  private def frame(c: FileChannel,at: Long,n: Int,digest: Raw): Raw = {
    val header=ByteBuffer.wrap(get(c,at,4+hashSize)); val size=header.getInt(); val h=new Array[Byte](hashSize); header.get(h)
    check(size==n && equal(h,digest),Refusal.JournalDivergence)
    val data=get(c,at+4+hashSize,n); check(equal(sha(data),digest),Refusal.JournalDivergence); data
  }
  private sealed trait PageData
  private case class Leaf(rows: Vector[Cell]) extends PageData
  private case class Branch(runs: Vector[Run]) extends PageData
  private val Fanout = 128
  private class Tree(c: FileChannel,header: Int,var end: Tail,budget: Long,event: String=>Unit) {
    private def append(data: Raw): Ptr = {
      val h=sha(data); val p=Ptr(end.bytes,data.length,h); val at=header.toLong+p.at
      put(c,at,ByteBuffer.allocate(4+hashSize).putInt(data.length).put(h).array()); event("frame-header")
      put(c,at+4+hashSize,data); event("frame-body"); end=end.add(data.length,h); p
    }
    def save(data: Raw): Ptr = append(data)
    def meta(p: Ptr): Raw = { check(p.at>=0 && p.n>0 && p.at <= end.bytes-p.n-4-hashSize,Refusal.JournalGap); frame(c,header.toLong+p.at,p.n,p.h) }
    def store(s: PartState): Ptr = append(encode(part(_,s)))
    def load(p: Ptr): PartState = {
      check(p.at>=0 && p.n>0 && p.at <= end.bytes-p.n-4-hashSize,Refusal.JournalGap)
      parse(frame(c,header.toLong+p.at,p.n,p.h))(part)
    }
    private def read(p: Ptr): PageData = {
      check(p.at>=0 && p.n>0 && p.at <= end.bytes-p.n-4-hashSize,Refusal.JournalGap)
      event("read-run")
      parse(frame(c,header.toLong+p.at,p.n,p.h)) { in =>
        val leaf=in.readBoolean(); val n=length(in); check(n>0 && n<=Fanout,Refusal.JournalDivergence)
        if (leaf) Leaf(Vector.fill(n){ val matched=in.readBoolean(); cell(blob(in),matched) })
        else Branch(Vector.fill(n){ val r=run(in); check(r.p.at >= 0 && r.p.at < p.at,Refusal.JournalDivergence); r })
      }
    }
    private def split[A <: Extent](xs: Vector[A],min: Int)(write: (Out,A)=>Unit): Vector[Run] = {
      val result=Vector.newBuilder[Run]
      val weights=new Array[Long](xs.size+1)
      xs.indices.foreach { i =>
        if(i>0) check(separated(xs(i-1),xs(i).lo.point),Refusal.Duplicate)
        weights(i+1)=Math.addExact(weights(i),xs(i).weight)
      }
      // Split around the median, not a cursor-dependent full first run and a one-child branch.
      // At least two children in EVERY internal page gives a logarithmic depth even on descending
      // input. Two or three very large routing keys are direct singleton separators, not a sort run.
      def group(from: Int,to: Int): Unit = {
        val n=to-from
        if(n>Fanout || (n>(if(min==1) 1 else 3) && weights(to)-weights(from)>budget)) {
          val mid=from+n/2; group(from,mid); group(mid,to)
        } else {
          val p=append(encode { o => o.writeBoolean(min==1); o.writeInt(n); var i=from; while(i<to) { write(o,xs(i)); i+=1 } })
          result+=Run(xs(from).lo,xs(to-1).hi,xs(to-1).prefix,p)
        }
      }; group(0,xs.size); result.result()
    }
    private def leaves(xs: Vector[Cell]) = split(xs,1)((o,x)=>{ o.writeBoolean(x.matched); blob(o,x.raw) })
    private def branches(xs: Vector[Run]) = split(xs,2)(run)
    private def lower[A <: Extent](xs: Vector[A],p: Point,equalLeft: Boolean): Int = {
      var l=0; var h=xs.size; while (l<h) { val m=(l+h)>>>1; val n=cmp(xs(m).lo.point,p); if (n<0 || (equalLeft && n==0)) l=m+1 else h=m }; l
    }
    private def owner(xs: Vector[Run],p: Point): Int = math.max(0,lower(xs,p,true)-1)
    def neighbor(root: Option[Ptr],p: Point,forward: Boolean,inclusive: Boolean): Option[Cell] = {
      def at(t: Ptr): Option[Cell] = read(t) match {
        case Leaf(xs) => xs.lift(if (forward) lower(xs,p,!inclusive) else lower(xs,p,inclusive)-1)
        case Branch(xs) => val n=owner(xs,p); at(xs(n).p).orElse(xs.lift(if (forward) n+1 else n-1).flatMap(r => at(r.p)))
      }; root.flatMap(at)
    }
    def exact(root: Option[Ptr],p: Point): Option[Cell] = neighbor(root,p,true,true).filter(c => cmp(c.lo.point,p)==0)
    /** Merge only affected leaf runs; share untouched siblings. Propagate both fences up the tree:
      * this detects a duplicate/overlap crossing ANY cut without searching unrelated history. */
    def merge(root: Option[Ptr],batch: Vector[Cell],matching: Boolean, same: (Cell,Cell)=>Boolean = (a,b)=>equal(a.raw,b.raw)): Option[Ptr] = {
      val sorted=batch.sortWith((a,b)=>cmp(a.lo.point,b.lo.point)<0)
      def descend(t: Ptr,add: Vector[Cell]): Vector[Run] = read(t) match {
        case Branch(xs) =>
          val groups=add.groupBy(c=>owner(xs,c.lo.point))
          branches(xs.zipWithIndex.flatMap { (r,i) => groups.get(i).fold(Vector(r))(v=>descend(r.p,v)) })
        case Leaf(xs) =>
          val out=Vector.newBuilder[Cell]; var i=0; var j=0
          while (j<add.size) {
            val a=add(j); while(i<xs.size && cmp(xs(i).lo.point,a.lo.point)<0) {out+=xs(i); i+=1}
            if (matching) {
              check(i<xs.size && cmp(xs(i).lo.point,a.lo.point)==0 && !xs(i).matched && same(xs(i),a),Refusal.ManifestMismatch)
              out+=xs(i).copy(matched=true); i+=1
            } else { check(i==xs.size || cmp(xs(i).lo.point,a.lo.point)!=0,Refusal.Duplicate); out+=a }; j+=1
          }; leaves(out.result() ++ xs.drop(i))
      }
      if (sorted.isEmpty) root else {
        var xs=root.fold { check(!matching,Refusal.ManifestMismatch); leaves(sorted) }(descend(_,sorted))
        while(xs.size>1) xs=branches(xs); Some(xs.head.p)
      }
    }
  }
  private case class RangeTip(meta: Ptr,recording: Boolean,recorded: Boolean,comparing: Boolean,compared: Boolean,fields: Long)
  final class RangeRoot private[PostgresTransferOrderDirectory](private[PostgresTransferOrderDirectory] val end: Tail,
    private[PostgresTransferOrderDirectory] val tips: Map[Kind,RangeTip]) {
    def recording(k: Kind): Boolean = tips.get(k).exists(_.recording)
    def recorded(k: Kind): Boolean = tips.get(k).exists(_.recorded)
    def comparing(k: Kind): Boolean = tips.get(k).exists(_.comparing)
    def compared(k: Kind): Boolean = tips.get(k).exists(_.compared)
    def fields(k: Kind): Long = tips.get(k).fold(0L)(_.fields)
    def write(o: DataOutputStream): Unit = {
      tail(o,end); many(o,tips.toVector.sortBy(_._1.id)) { (k,s) => o.writeInt(k.id); pointer(o,s.meta)
        o.writeBoolean(s.recording); o.writeBoolean(s.recorded); o.writeBoolean(s.comparing); o.writeBoolean(s.compared); o.writeLong(s.fields) }
    }
  }
  def readRanges(i: DataInputStream,kinds: Set[Kind]): RangeRoot = {
    val end=tail(i); check(end.count>0 && end.count<=end.bytes/(4+hashSize+1),Refusal.JournalDivergence)
    val n=i.readInt(); check(n>0 && n<=kinds.size,Refusal.JournalDivergence)
    val tips=Vector.fill(n) { val k=kindsById.getOrElse(i.readInt(),bad); check(kinds(k),Refusal.JournalDivergence)
      val t=RangeTip(pointer(i),i.readBoolean(),i.readBoolean(),i.readBoolean(),i.readBoolean(),i.readLong())
      check(t.fields>=0 && (!t.recorded || t.recording) && (!t.compared || t.comparing) && (t.comparing || t.recording),Refusal.JournalDivergence); k->t }.toMap
    check(tips.size==n,Refusal.JournalDivergence); new RangeRoot(end,tips)
  }
  private def orders(o: Out,os: Map[Kind,Digest]): Unit = many(o,os.toVector.sortBy(_._1.id))((k,d)=>{o.writeInt(k.id);o.write(d.bytes.toArray)})
  private def deps(o: Out,d: N.Dependencies): Unit = { orders(o,d.order); heaps(o,d.heaps) }
  private def deps(i: In): N.Dependencies = N.Dependencies(many(i)(kindsById.getOrElse(i.readInt(),bad)->Digest(hash(i).toVector)).toMap,many(i)(heap(i)).toSet)
  private def union(a: N.Dependencies,b: N.Dependencies): N.Dependencies = {
    check(a.order.forall((k,d)=>b.order.get(k).forall(_==d)),Refusal.SourceChanged)
    N.Dependencies(a.order++b.order,a.heaps++b.heaps)
  }
  private val noDeps=N.Dependencies(Map.empty,Set.empty)
  private case class RangePart(index: Option[Ptr],built: Frontier,compared: Frontier,count: Long,matches: Long,deps: N.Dependencies)
  private val emptyPart=RangePart(None,Frontier.Start,Frontier.Start,0,0,noDeps)
  private def rangePart(o: Out,s: RangePart): Unit = {
    opt(o,s.index)(pointer(o,_)); frontier(o,s.built); frontier(o,s.compared); o.writeLong(s.count); o.writeLong(s.matches); deps(o,s.deps)
  }
  private def rangePart(i: In): RangePart = RangePart(opt(i)(pointer(i)),frontier(i),frontier(i),i.readLong(),i.readLong(),deps(i))
  private def logical(p: N.Position): Frontier = p match {
    case N.Position.Native(f) => f match {
      case Frontier.At(_,a,_,h) => check(a.tuple.isEmpty && h.isEmpty,Refusal.InvalidRecord); f
      case _ => f
    }
    case _ => throw TransferFailure(Refusal.JournalGap)
  }
  private def fieldCost(k: Key,locator: B.Locator,grid: B.Grid): Long = try {
    val key=k.parts.foldLeft(2048L)((sum,p)=>Math.addExact(sum,p match {
      case Part.Text(t) => 256L+64L*t.length; case _ => 512L }))
    val coordinates=locator.parts.foldLeft(key)((sum,p)=>Math.addExact(sum,p match {
      case B.Coordinate.Text(t) => 192L+32L*t.length; case _=>256L }))
    Math.addExact(coordinates,grid match { case B.Grid.Elements(ps)=>128L*ps.size; case _=>0L })
  } catch { case _: ArithmeticException=>throw TransferFailure(Refusal.Limit) }
  // Admit the original typed inputs before making any UTF-8, canonical-key, field or sorting
  // copies. A run above budget is exactly one already-admitted field, processed on its own.
  private def chargedRuns[A](xs: Vector[A],budget: Long)(cost: A=>Long)(use: (Int,Int,Boolean)=>Unit): Unit = {
    var first=0; var i=0; var used=0L
    while(i<xs.size) {
      val next=cost(xs(i))
      if(i>first && next>budget-used) { use(first,i,true); first=i; used=0 }
      used=Math.addExact(used,next); i+=1
      if(used>budget) { use(first,i,true); first=i; used=0 }
    }
    if(first<i) use(first,i,false)
  }
  private def fieldCharge(f: B.PreparedField): Long = fieldCost(f.entry.parent,f.entry.locator,f.grid)
  private def refCharge(r: N.Reference): Long = fieldCost(r.parent,B.Locator(Vector.empty),B.Grid.Datum)
  /** Only immutable, authenticated metadata pages occupy this arena. Its only commitment is in coverage. */
  final class RangeArena(blocks: PostgresTransferBlockDirectory.Owned,fs: PostgresTransferBlockDirectory.Storage,observer: ()=>String=>Unit) {
    private val absent=new RangeRoot(empty,Map.empty)
    private var verified=empty
    private case class Partial(n: Int,h: Raw,used: Int,digest: MessageDigest)
    private var partial=Option.empty[Partial]
    private def event(s: String): Unit = observer()(s)
    def recover(root: Option[RangeRoot]): Boolean = {
      val e=root.fold(empty)(_.end)
      if(root.isEmpty && fs.removeEmpty(RangeFile)) return true
      if(!fs.exists(RangeFile)) { check(root.isEmpty,Refusal.JournalGap); return true }
      val done=fs.openStamped(RangeFile,RangeFile,O.READ,O.WRITE) { c =>
        check(c.size()>=fs.headerBytes+e.bytes,Refusal.JournalGap)
        val start=verified.bytes+partial.fold(0L)(p=>4L+hashSize+p.used)
        PostgresTransferBlockDirectory.recoverPrefix(start,e.bytes)(i=>(i,i)) { _ =>
          val at=fs.headerBytes+verified.bytes
          val p=partial.getOrElse {
            val header=ByteBuffer.wrap(get(c,at,4+hashSize)); val n=header.getInt(); val h=new Array[Byte](hashSize); header.get(h)
            check(n>0 && n<=e.bytes-verified.bytes-4-hashSize,Refusal.JournalDivergence); Partial(n,h,0,MessageDigest.getInstance("SHA-256")) }
          val take=math.min(p.n-p.used,65536); p.digest.update(get(c,at+4+hashSize+p.used,take))
          if(p.used+take==p.n) { check(equal(p.digest.digest(),p.h),Refusal.JournalDivergence)
            verified=verified.add(p.n,p.h); partial=None; verified.bytes
          } else { partial=Some(p.copy(used=p.used+take)); verified.bytes+4+hashSize+p.used+take }
        }
        check(verified.count<=e.count,Refusal.JournalDivergence)
        if(verified.bytes!=e.bytes) false else {
          check(verified.count==e.count && equal(verified.h,e.h),Refusal.JournalDivergence)
          if(c.size()!=fs.headerBytes+e.bytes) { c.truncate(fs.headerBytes+e.bytes); c.force(true) }; true
        }
      }; if(done && root.isEmpty) fs.removeStamped(RangeFile,RangeFile); done
    }
    def remove(root: Option[RangeRoot]): Unit = if(root.nonEmpty || !fs.removeEmpty(RangeFile)) {
      root.foreach(r=>fs.openStamped(RangeFile,RangeFile,O.READ)(c=>check(c.size()>=fs.headerBytes+r.end.bytes,Refusal.JournalGap)))
      fs.removeStamped(RangeFile,RangeFile)
    }
    private def read[A](root: RangeRoot)(use: Tree=>A): A = fs.openStamped(RangeFile,RangeFile,O.READ) { c =>
      check(c.size()==root.end.bytes+fs.headerBytes,Refusal.JournalGap); use(new Tree(c,fs.headerBytes,root.end,SortBudget,event)) }
    private def at(root: RangeRoot,k: Kind,t: Tree): RangePart = root.tips.get(k).fold(emptyPart) { tip =>
      val p=parse(t.meta(tip.meta))(rangePart); check(tip.fields==p.count && tip.recording==(p.built!=Frontier.Start) &&
        tip.comparing==(p.compared!=Frontier.Start) && tip.recorded==(p.built==Frontier.End) && tip.compared==(p.compared==Frontier.End),Refusal.JournalDivergence); p }
    def dependencies(root: Option[RangeRoot]): N.Dependencies = root.fold(noDeps) { r=>read(r)(t=>r.tips.keysIterator.foldLeft(noDeps)((d,k)=>union(d,at(r,k,t).deps))) }
    def position(k: Kind,pass: N.Pass): Option[N.Position] = {
      val root=blocks.rangeRoot; val isRecord=pass==N.Pass.Recording
      root.filter(r=>if(isRecord) r.recording(k) else r.comparing(k)).map { r=>read(r) { t=>
        val s=at(r,k,t); N.Position.Native(if(isRecord) s.built else s.compared) } }.orElse {
        val p=if(isRecord) blocks.recordedDense(k) else blocks.comparedDense(k); Option.when(p!=B.Coverage.Start)(N.Position.Dense(p)) }
    }
    private def fieldData(c: Cell): Raw = parse(c.raw) { i=>check(i.readUnsignedByte()==4,Refusal.JournalDivergence); blob(i); blob(i) }
    private def descriptor(c: Cell): B.PreparedField = c.lo.point match {
      case Grid(parent,f,0) => val field=blocks.decodeField(parent,fieldData(c)); check(field.entry.field.ordinal==f,Refusal.JournalDivergence); field
      case _ => bad
    }
    /** A dense cut covers whole parents. Seek just beyond all fields of its predecessor, then
      * consume one stored field per independent reference and inspect the first unconsumed key. */
    def compareInterval(root: RangeRoot,k: Kind,after: Option[Key],through: Option[Key],
      refs: Vector[(Key,ValueField,ValueForm,ValueRef)]): Unit = read(root) { tree=>
      val index=at(root,k,tree).index
      def next(p: Point) = tree.neighbor(index,p,true,false).filter(_.lo.point.isInstanceOf[Grid])
      var field=next(after.fold[Point](First)(key=>Grid(key,Int.MaxValue,0L)))
      refs.foreach { ref=>
        val c=field.getOrElse(throw TransferFailure(Refusal.ManifestMismatch)); val e=descriptor(c).entry
        check((e.parent,e.field,e.form,e.ref)==ref,Refusal.ManifestMismatch); field=next(c.lo.point)
      }
      field.foreach { c=>val Grid(parent,_,_)=c.lo.point: @unchecked
        check(through.exists(keyOrder.lt(_,parent)),Refusal.ManifestMismatch) }
    }
    def select(root: RangeRoot,k: Kind,cut: Option[(Key,Long,Long)]): Option[(B.PreparedField,Long,Boolean)] = read(root) { t =>
      val index=at(root,k,t).index
      def next(p: Point) = t.neighbor(index,p,true,false).filter(_.lo.point.isInstanceOf[Grid])
      val got=cut match {
        case None => next(First).map(c=>(descriptor(c),0L,c))
        case Some((key,f,offset)) =>
          val p=Grid(key,Math.toIntExact(f),0); val c=t.exact(index,p).getOrElse(throw TransferFailure(Refusal.InvalidCursor))
          val d=descriptor(c); check(offset<d.entry.ref.length,Refusal.InvalidCursor)
          if(d.entry.ref.length-offset>BlockBytes) Some((d,offset+BlockBytes,c)) else next(p).map(n=>(descriptor(n),0L,n))
      }; got.map((d,o,c)=>(d,o,next(c.lo.point).nonEmpty))
    }
    def advance(step: N.Advance,fields: Vector[B.PreparedField],refs: Vector[N.Reference],matching: Boolean,budget: Long,validate: ()=>Unit): Unit = {
      val k=step.binding.kind
      check(step.binding.frozen==blocks.frozen && step.binding.volume==blocks.identityOf(k),Refusal.SourceChanged)
      val from=logical(step.before); val to=logical(step.through); val root=blocks.rangeRoot.getOrElse(absent)
      val h=MessageDigest.getInstance("SHA-256"); val o=new DataOutputStream(new DigestOutputStream(OutputStream.nullOutputStream(),h))
      o.write(ExportWitness.Source(step.binding.frozen).snapshot.bytes.toArray); uuid(o,step.binding.volume); o.writeInt(k.id); o.writeBoolean(matching)
      frontier(o,from); frontier(o,to); o.write(step.ordered.bytes.toArray); deps(o,step.dependencies)
      def fingerprint[A](xs: Vector[A],cost: A=>Long)(write: A=>Unit): Unit = {
        o.writeInt(xs.size); chargedRuns(xs,budget)(cost) { (lo,hi,_)=>
          var i=lo; while(i<hi) { write(xs(i)); i+=1 }
        }
      }
      if(matching) fingerprint(refs,refCharge) { r=>blocks.fingerprintKey(r.parent,o); o.writeInt(r.field.ordinal); o.writeInt(r.form.ordinal); o.writeLong(r.ref.length); o.write(r.ref.sha256.bytes.toArray) }
      else fingerprint(fields,fieldCharge)(f=>blocks.fingerprintField(f,o))
      val key=ticket(matching,from); val receipt=key.raw ++ h.digest()
      val prev=root.tips.get(k)
      val s=if(prev.nonEmpty) read(root)(at(root,k,_)) else emptyPart
      val prior=if(matching) s.compared else s.built
      if(prior==Frontier.Start) check((if(matching) blocks.comparedDense(k) else blocks.recordedDense(k))==B.Coverage.Start,Refusal.JournalGap)
      if(from!=prior || from==Frontier.End) {
        val old=prev.flatMap(_=>read(root)(_.exact(s.index,key.point))).getOrElse(throw TransferFailure(Refusal.JournalGap))
        check(equal(old.raw,receipt),Refusal.JournalDivergence); return
      }
      check(to!=Frontier.Start && from!=to && (to==Frontier.End || prev.isEmpty || read(root)(_.exact(s.index,ticket(matching,to).point)).isEmpty),Refusal.JournalGap)
      val dense=matching && !root.recording(k)
      if(matching) check(if(dense) blocks.recordedDense(k)==B.Coverage.End else root.recorded(k),Refusal.NotReady)
      val dependencies=union(s.deps,step.dependencies); var appended=Option.empty[RangeRoot]
      def stage(c: FileChannel): Unit = {
        check(c.size()==fs.headerBytes+root.end.bytes,Refusal.JournalGap)
        val t=new Tree(c,fs.headerBytes,root.end,budget,event); var index=s.index
        def stageRuns[A](xs: Vector[A],cost: A=>Long)(make: A=>Cell): Unit = chargedRuns(xs,budget)(cost) { (lo,hi,spill)=>
          val batch=Vector.tabulate(hi-lo)(i=>make(xs(lo+i)))
          val before=t.end.bytes; if(spill) event("spill")
          try index=t.merge(index,batch,matching && !dense,(old,obligation)=>{
            val e=descriptor(old).entry
            parse(fieldData(obligation))(i=>(i.readInt(),i.readLong(),Digest(hash(i).toVector))) == ((e.form.ordinal,e.ref.length,e.ref.sha256))
          }) catch { case TransferFailure(Refusal.Duplicate,_,_) => throw TransferFailure(Refusal.ManifestMismatch) }
          if(spill) event(s"spill-run-bytes:${t.end.bytes-before}")
        }
        def make(key: Key,f: ValueField,data: Raw): Cell = cell(encode(o=>{o.writeByte(4);blob(o,fieldRoute(key,f).raw);blob(o,data)}))
        try {
          stageRuns(fields,fieldCharge) { f=>check(f.entry.parent.kind==k,Refusal.InvalidRecord); make(f.entry.parent,f.entry.field,blocks.checkedField(f)) }
          stageRuns(refs,refCharge) { r=>check(r.parent.kind==k && r.ref.length>BlockBytes && valueForm(k,r.field)==r.form,Refusal.ManifestMismatch)
            if(dense) { blocks.requireDenseReference(k,r); make(r.parent,r.field,Array.emptyByteArray) }
            else make(r.parent,r.field,encode(o=>{o.writeInt(r.form.ordinal);o.writeLong(r.ref.length);o.write(r.ref.sha256.bytes.toArray)}))
          }
          index=t.merge(index,Vector(cell(receipt)),false)
          val p=if(matching) s.copy(index=index,compared=to,matches=Math.addExact(s.matches,refs.size.toLong),deps=dependencies)
            else s.copy(index=index,built=to,count=Math.addExact(s.count,fields.size.toLong),deps=dependencies)
          if(matching && to==Frontier.End) check(p.matches==(if(dense) blocks.recordedCount(k) else p.count),Refusal.ManifestMismatch)
          val ptr=t.save(encode(rangePart(_,p)))
          c.force(true); event("range-data-forced")
          appended=Some(new RangeRoot(t.end,root.tips.updated(k,RangeTip(ptr,p.built!=Frontier.Start,p.built==Frontier.End,p.compared!=Frontier.Start,p.compared==Frontier.End,p.count))))
        } catch { case e: TransferFailure => c.truncate(fs.headerBytes+root.end.bytes); c.force(true); throw e }
      }
      if(fs.exists(RangeFile)) fs.openStamped(RangeFile,RangeFile,O.READ,O.WRITE)(stage) else fs.createObserved(RangeFile,event)(stage)
      if(prev.isEmpty && root.tips.isEmpty) { fs.syncNames(); event("range-names-synced") }; validate()
      blocks.replaceRange(appended.get)(()); ()
    }
  }
  private case class Committed(end: Tail,parts: Map[Kind,Ptr])
  private type Files = PostgresTransferBlockDirectory.Storage
  def open(base: Path,frozen: Frozen,blockKinds: Set[Kind],orderKinds: Set[Kind]): N.Handle =
    configured(SortBudget,_ => ()).open(base,frozen,blockKinds,orderKinds)
  private[chronicle] def configured(budget: Long,event: String=>Unit): N.Factory = new N.Factory {
    def open(base: Path,frozen: Frozen,blockKinds: Set[Kind],orderKinds: Set[Kind]): N.Handle = {
      require(budget>0)
      PostgresTransferBlockDirectory.openCombined(base,frozen,blockKinds,orderKinds,budget,event)
    }
  }
  def combined(blocks: PostgresTransferBlockDirectory.Owned,attach: ()=>PostgresTransferBlockDirectory.Storage,kinds: Set[Kind],budget: Long,event: String=>Unit): N.Handle =
    new Owned(blocks,attach,kinds,budget,event)
  private final class Owned(blocks: PostgresTransferBlockDirectory.Owned,attach: ()=>Files,kinds: Set[Kind],budget: Long,event: String=>Unit)
      extends N.Handle with Index {
    val frozen = blocks.frozen
    def order: Index = { val s=scope; if(s==null) this else { session(s.token); new Loan(s.token) } }
    private val snapshot = ExportWitness.Source(frozen).snapshot.bytes.toArray
    private val sequence = kinds.toVector.sortBy(_.id)
    private lazy val fs=attach()
    private var incarnation=Option(UUID.randomUUID())
    private var head=Committed(empty,Map.empty)
    private var seal=Option.empty[Raw]
    private var verified=empty
    private case class Partial(n: Int,h: Raw,used: Int,digest: MessageDigest)
    private var partial=Option.empty[Partial]
    private var ready=false; private var dead=false
    private def header(h: Committed): Raw = encode { o =>
      o.write(snapshot); tail(o,h.end); many(o,sequence)(k=>{ o.writeInt(k.id); opt(o,h.parts.get(k))(pointer(o,_)) }); incarnation.foreach(uuid(o,_))
    }
    private def readHead(): (Committed,Raw) = fs.openStamped(Head,Head,O.READ) { c =>
      val n=c.size()-fs.headerBytes-hashSize
      check(n>=0 && n<=512+128L*Kind.values.length,Refusal.JournalDivergence)
      val data=get(c,fs.headerBytes,n.toInt); val h=sha(data)
      check(equal(h,get(c,fs.headerBytes+n,hashSize)),Refusal.JournalDivergence)
      val meta=parse(data) { i =>
        check(equal(hash(i),snapshot),Refusal.SourceChanged); val t=tail(i)
        check(t.count>=0 && t.bytes>=0 && t.count<=t.bytes/(hashSize+5L),Refusal.JournalDivergence)
        check(i.readInt()==sequence.size,Refusal.SourceLayout)
        val parts=sequence.flatMap { k => check(i.readInt()==k.id,Refusal.SourceLayout); opt(i)(pointer(i)).map(k->_) }.toMap
        incarnation=Option.when(i.available()!=0)(uuid(i)); Committed(t,parts)
      }; (meta,h)
    }
    private def publishHead(next: Committed): Unit = {
      val data=header(next); val digest=sha(data)
      fs.replaceObserved(Head,Pending,event)({ fs.syncNames(); event("runs-synced") }) { c => put(c,fs.headerBytes,data ++ digest) }
      head=next; seal=Some(digest)
    }
    private def checkHead(): Unit = {
      check(fs.exists(Head),Refusal.JournalGap)
      check(seal.exists(equal(_,readHead()._2)),Refusal.JournalDivergence)
    }
    // Never queue an unadmitted operation behind a borrowed arena descriptor. It could hold the
    // combined monitor while its admitted owner is about to re-enter that monitor to seek or publish.
    private def admittedThread(): Unit = { val s=scope; check(s==null || s.owner==Thread.currentThread(),Refusal.SourceBusy) }
    private def active(): Unit = {
      admittedThread(); check(ready && !dead,Refusal.NotReady); checkHead()
      if (fs.exists(Arena)) fs.openStamped(Arena,Arena,O.READ)(c=>check(c.size()-fs.headerBytes==head.end.bytes,Refusal.JournalGap))
      else check(head.end.bytes==0,Refusal.JournalGap)
    }
    private def attachState(): Unit = {
      fs.requireNames(reserved)
      if (!fs.removeEmpty(Pending) && fs.exists(Pending)) fs.removePending(Pending,Head)
      fs.removeEmpty(Head); fs.removeEmpty(Arena)
      if (!fs.exists(Head)) {
        check(blocks.ranges.dependencies(blocks.rangeRoot).order.isEmpty,Refusal.SourceChanged)
        if (fs.exists(Arena)) fs.openStamped(Arena,Arena,O.READ)(_=>throw TransferFailure(Refusal.JournalGap))
        publishHead(head)
      }
      else { val (meta,h)=readHead(); head=meta; seal=Some(h) }
    }
    def prepareStep(): B.DirectoryState = synchronized {
      admittedThread(); check(!dead,Refusal.NotReady)
      val phase=blocks.prepareStep()
      if (phase==B.DirectoryState.Checking) return phase
      if (seal.isEmpty) attachState() else checkHead()
      if (!ready) {
        if (fs.exists(Arena)) fs.openStamped(Arena,Arena,O.READ,O.WRITE) { c =>
          val end=head.end
          check(c.size()-fs.headerBytes>=end.bytes,Refusal.JournalGap)
          val start=verified.bytes+partial.fold(0L)(p=>4L+hashSize+p.used)
          PostgresTransferBlockDirectory.recoverPrefix(start,end.bytes)(i=>(i,i)) { _ =>
            val at=fs.headerBytes+verified.bytes
            val p=partial.getOrElse {
              val b=ByteBuffer.wrap(get(c,at,4+hashSize)); val n=b.getInt(); val h=new Array[Byte](hashSize); b.get(h)
              check(n>0 && n<=end.bytes-verified.bytes-4-hashSize,Refusal.JournalDivergence)
              Partial(n,h,0,MessageDigest.getInstance("SHA-256"))
            }
            val take=math.min(p.n-p.used,65536); p.digest.update(get(c,at+4+hashSize+p.used,take))
            if(p.used+take==p.n) {
              check(equal(p.digest.digest(),p.h),Refusal.JournalDivergence)
              verified=verified.add(p.n,p.h); partial=None; verified.bytes
            } else { partial=Some(p.copy(used=p.used+take)); verified.bytes+4+hashSize+p.used+take }
          }
          check(verified.count<=end.count && (verified.bytes!=end.bytes || verified.count==end.count),Refusal.JournalDivergence)
          if (verified.count==end.count) {
            check(verified.bytes==end.bytes && equal(verified.h,end.h),Refusal.JournalDivergence)
            if (c.size()!=fs.headerBytes+end.bytes) { c.truncate(fs.headerBytes+end.bytes); c.force(true) }
            ready=true
          }
        } else { check(head.end.bytes==0 && head.parts.isEmpty,Refusal.JournalGap); ready=true }
      }
      if(ready) authorized()
      if (!ready) B.DirectoryState.Checking
      else if (phase==B.DirectoryState.Published && !ordersCompared) B.DirectoryState.Building
      else phase
    }
    private def read[A](body: Tree=>A): A = {
      val s=scope; if(s!=null && s.owner==Thread.currentThread() && s.tree.nonEmpty) body(s.tree.get) else readLive(body)
    }
    private def readLive[A](body: Tree=>A): A = {
      if (head.end.count==0) body(new Tree(null,fs.headerBytes,empty,budget,event)) // root is necessarily absent
      else fs.openStamped(Arena,Arena,O.READ)(c=>body(new Tree(c,fs.headerBytes,head.end,budget,event)))
    }
    private def state(k: Kind,t: Tree): PartState = head.parts.get(k).fold(initial)(t.load)
    private def transaction(body: Tree=>Map[Kind,PartState]): Unit = {
      def write(c: FileChannel): Committed = {
        val tree=new Tree(c,fs.headerBytes,head.end,budget,event)
        check(c.size()==fs.headerBytes+head.end.bytes,Refusal.JournalGap)
        try {
          val updates=body(tree); val parts=head.parts ++ updates.map((k,s)=>k->tree.store(s))
          if (updates.nonEmpty) { c.force(true); event("runs-forced") }
          Committed(tree.end,parts)
        } catch { case e: TransferFailure => c.truncate(fs.headerBytes+head.end.bytes); c.force(true); throw e }
      }
      try {
        val next=if (fs.exists(Arena)) fs.openStamped(Arena,Arena,O.READ,O.WRITE)(write) else fs.createObserved(Arena,event)(write)
        if (next.end.count!=head.end.count) publishHead(next)
      } catch {
        case f: TransferFailure if Set(Refusal.Duplicate,Refusal.InvalidRecord,Refusal.ManifestMismatch,Refusal.JournalGap,
          Refusal.JournalDivergence,Refusal.NotReady,Refusal.Limit).contains(f.code) => throw f
        case NonFatal(e) => dead=true; throw e
      }
    }
    private def checkDeps(borrowed: Kind,deps: Set[Heap],locked: Long=>Option[HeapFile]): Unit = deps.foreach { heap =>
      val observed=locked(heap.identity.relation)
      if (!observed.contains(heap.identity)) {
        if(scope!=null) { scope.invalidated=true; scope.tree=None; scope.parts=Map.empty }
        // Missing exclusion for this borrow is not evidence that a different kind's heap was
        // rewritten. Invalidate this dependent prefix; a positively changed file invalidates all.
        transaction { tree => sequence.flatMap { k =>
          val s=state(k,tree); Option.when((k==borrowed || observed.nonEmpty) && s.deps.exists(_.identity==heap.identity))(k->initial.copy(epoch=Math.incrementExact(s.epoch)))
        }.toMap }; throw TransferFailure(Refusal.SourceChanged)
      }
    }
    def partition(observed: Frozen,k: Kind,locked: Long=>Option[HeapFile]): Partition = synchronized {
      check(observed==frozen,Refusal.SourceChanged); check(kinds(k),Refusal.SourceLayout); active()
      if(scope!=null) new Loan(scope.token).partition(observed,k,locked) else { val s=read(state(k,_)); checkDeps(k,s.deps,locked); new Borrow(k,s.epoch,locked,None) }
    }
    private final class Borrow(k: Kind,epoch: Long,locked: Long=>Option[HeapFile],token: Option[Object]) extends Partition {
      private def checked[A](use: PartState=>A): A = token match {
        case Some(t) => val a=session(t); check(!dead,Refusal.NotReady); use(a.state(k))
        case None => Owned.this.synchronized { active(); check(scope==null,Refusal.NotReady); val s=read(Owned.this.state(k,_)); check(s.epoch==epoch,Refusal.SourceChanged); checkDeps(k,s.deps,locked); use(s) }
      }
      def state: State = checked(s=>s.built match {
        case Frontier.Start => State.Absent; case Frontier.End => State.Complete; case at: Frontier.At => State.Preparing(at)
      })
      def compared: Frontier = checked(_.compared)
      def dependencies: Set[Heap] = checked(_.deps)
      private def complete(s: PartState): Unit = check(s.built==Frontier.End,Refusal.NotReady)
      private def update(step: Step,matching: Boolean): Unit = checked { s =>
        val observer=token.fold(locked)(t=>session(t).locked)
        if (matching) complete(s)
        def physical(f: Frontier): Set[Heap] = f match {
          case Frontier.At(_,a,_,h) => h.toSet ++ a.tuple.map(_.heap); case _ => Set.empty
        }
        val deps=step.reads ++ physical(step.before) ++ physical(step.through) ++
          step.entries.iterator.flatMap(_.locator.tuple.map(_.heap)) ++ step.boundaries.iterator.flatMap(_.locator.tuple.map(_.heap))
        checkDeps(k,deps,observer)
        val from=ticket(matching,step.before); val unit=proof(step); val ack=from.raw ++ unit
        transaction { tree =>
          tree.exact(s.root,from.point) match {
            case Some(old) => check(equal(old.raw,ack),Refusal.JournalDivergence); Map.empty
            case None =>
              check(step.before==(if (matching) s.compared else s.built) && step.before!=Frontier.End && step.through!=Frontier.Start &&
                step.before!=step.through && tree.exact(s.root,ticket(matching,step.through).point).isEmpty,Refusal.JournalGap)
              var root=s.root; val batch=ArrayBuffer.empty[Cell]; var used=0L
              def flush(): Unit = if (batch.nonEmpty) { root=tree.merge(root,batch.toVector,matching); batch.clear(); used=0 }
              def spill(): Unit = { val before=tree.end.bytes; event("spill"); flush(); event(s"spill-run-bytes:${tree.end.bytes-before}") }
              def accept(bytes: Long)(make: => Cell): Unit = {
                if (batch.nonEmpty && bytes>budget-used) spill()
                batch+=make; used+=bytes
                if (bytes>budget) spill()
              }
              step.entries.foreach { e => accept(charge(e)) {
                validate(k,e); cell(encode(o=>{o.writeByte(0); entry(o,e)}))
              }}
              step.boundaries.foreach { b => accept(charge(b)) {
                val id=canonical(b.start.parent); val _=encodeKey(id)
                check(id.kind==k && b.start.offset>=0 && b.start.offset%BlockBytes==0 && b.position.ordinal>=0 && b.position.intraElement>=0,Refusal.InvalidRecord)
                cell(encode(o=>{o.writeByte(1); PostgresTransferOrderDirectory.boundary(o,b)}))
              }}
              flush(); root=tree.merge(root,Vector(cell(ack)),false)
              val n=step.entries.size.toLong+step.boundaries.size
              val next=if (matching) {
                val m=Math.addExact(s.matches,n); check(step.through!=Frontier.End || m==s.count,Refusal.ManifestMismatch)
                s.copy(compared=step.through,matches=m)
              } else s.copy(built=step.through,count=Math.addExact(s.count,n))
              Map(k->next.copy(root=root,deps=s.deps++deps))
          }
        }
      }
      private def changed(): Unit = token.foreach { t=>val b=session(t); b.parts=Map.empty; b.tree=None; b.checkedPrefix=false }
      def prepare(s: Step): Unit = { update(s,false); changed() }
      def compare(s: Step): Unit = { update(s,true); changed() }
      private def cursor(v: Key): Unit = check(v.kind==k,Refusal.InvalidCursor)
      private def value(c: Cell): Entry = parse(c.raw)(i=>{check(i.readUnsignedByte()==0,Refusal.JournalDivergence);entry(i)})
      def seek(after: Option[Key],limit: Int): Vector[Entry] = checked { s =>
        complete(s); after.foreach(cursor); check(limit>0,Refusal.Limit)
        read { tree =>
          val out=Vector.newBuilder[Entry]; var i=0; var point: Point=after.fold[Point](First)(Item.apply)
          while(i<limit) tree.neighbor(s.root,point,true,false) match {
            case Some(c) if c.lo.point.isInstanceOf[Item] => out+=value(c); point=c.lo.point; i+=1
            case _ => i=limit
          }; out.result()
        }
      }
      def exact(key: Key): Option[Entry] = checked { s => complete(s); cursor(key); read(_.exact(s.root,Item(key)).map(value)) }
      def covering(key: Key): Option[Entry] = checked { s => complete(s); cursor(key); val p=Item(key)
        read(_.neighbor(s.root,p,false,true).filterNot(separated(_,p)).map(value))
      }
      def boundary(key: BlockStart): Option[Boundary] = checked { s => complete(s); val p=canonical(key.parent); cursor(p)
        read(_.exact(s.root,Grid(p,key.field.ordinal,key.offset)).map(c=>parse(c.raw)(i=>{check(i.readUnsignedByte()==1,Refusal.JournalDivergence); PostgresTransferOrderDirectory.boundary(i)})))
      }
    }
    private final class Session(val token: Object,val owner: Thread,val locked: Long=>Option[HeapFile],val currentRead: ReadSession) {
      var tree=Option.empty[Tree]
      var invalidated=false
      var parts=Map.empty[Kind,PartState]
      var committedDeps=noDeps
      var consumed=noDeps
      var usedKinds=Set.empty[Kind]
      var checkedPrefix=false
      def state(k: Kind): PartState = parts.getOrElse(k,{
        check(kinds(k),Refusal.SourceLayout); val s=read(Owned.this.state(k,_)); parts+=k->s; s })
      def pin(k: Kind,s: PartState): Digest = Digest(sha(encode { o=>o.write(snapshot); opt(o,incarnation)(uuid(o,_)); o.writeInt(k.id)
        opt(o,head.parts.get(k))(pointer(o,_)); part(o,s) }).toVector)
      def capture(ks: Set[Kind],heaps: Set[Heap]): N.Dependencies = {
        val states=ks.iterator.map(k=>k->state(k)).toMap
        states.foreach((k,s)=>{ check(s.built==Frontier.End && s.compared==Frontier.End,Refusal.NotReady); checkDeps(k,s.deps,locked) })
        val d=N.Dependencies(states.map((k,s)=>k->pin(k,s)),heaps++states.valuesIterator.flatMap(_.deps))
        checkHeaps(d); consumed=union(consumed,d); d
      }
      def checkHeaps(d: N.Dependencies): Unit = d.heaps.foreach { h=>check(h.horizonBlocks>=0,Refusal.InvalidRecord); check(locked(h.identity.relation).contains(h.identity),Refusal.SourceChanged) }
      def validate(d: N.Dependencies): Unit = {
        d.order.foreach { (k,digest)=> val s=state(k); check(s.built==Frontier.End && s.compared==Frontier.End && pin(k,s)==digest && s.deps.subsetOf(d.heaps),Refusal.SourceChanged); checkDeps(k,s.deps,locked) }
        checkHeaps(d)
      }
      def fresh(d: N.Dependencies): Unit = {
        blocks.authenticateRanges(); active(); val old=tree; tree=None; parts=Map.empty
        try validate(d) finally tree=old.filter(_.end eq head.end)
      }
      def prefix(): Unit = { check(!invalidated,Refusal.SourceChanged); if(!checkedPrefix && ready) {
        val stored=blocks.ranges.dependencies(blocks.rangeRoot); validate(stored); committedDeps=stored; checkedPrefix=true
      }}
    }
    @volatile private var scope: Session=null
    private def session(token: Object): Session = {
      val s=scope; check(s!=null && s.token==token && s.owner==Thread.currentThread() && !s.invalidated,Refusal.NotReady); s
    }
    private def authorized(): Unit = {
      val s=scope
      if(s!=null) { check(s.owner==Thread.currentThread(),Refusal.SourceBusy); s.prefix() }
    }
    def borrow[A](readSession: ReadSession,observed: Frozen,locked: Long=>Option[HeapFile])(use: N.Borrowed=>A): A = {
      check(readSession!=null && observed==frozen,Refusal.SourceChanged)
      val token=new Object; val s=new Session(token,Thread.currentThread(),locked,readSession)
      synchronized { check(!dead && scope==null,Refusal.SourceBusy); scope=s }
      try blocks.checkedRanges {
        if(ready) { active(); s.prefix() }
        def call(): A = {
          val out=use(new Loan(token))
          if(ready) s.fresh(union(blocks.ranges.dependencies(blocks.rangeRoot),s.consumed))
          else { blocks.authenticateRanges(); if(seal.nonEmpty) checkHead() }
          out
        }
        if(ready) readLive { tree=>s.tree=Some(tree); try call() finally s.tree=None } else call()
      } finally synchronized { scope=null }
    }
    // Only the token escapes in a saved loan, index or partition. The observer exists solely in the active session.
    private final class Loan(token: Object) extends N.Borrowed with Index {
      private def checked: Session = { val s=session(token); check(ready && !dead,Refusal.NotReady); s.prefix(); s }
      def binding(k: Kind): N.Binding = { checked; N.Binding(frozen,blocks.identityOf(k),k) }
      def order: Index = { checked; this }
      def partition(observed: Frozen,k: Kind,unused: Long=>Option[HeapFile]): Partition = {
        val s=checked; check(frozen==observed,Refusal.SourceChanged); val p=s.state(k); s.usedKinds+=k; checkDeps(k,p.deps,s.locked)
        if(p.compared==Frontier.End) s.capture(Set(k),Set.empty)
        new Borrow(k,s.state(k).epoch,_=>None,Some(token))
      }
      def dependencies(ks: Set[Kind],hs: Set[Heap]): N.Dependencies = checked.capture(ks,hs)
      def position(k: Kind,pass: N.Pass): Option[N.Position] = { binding(k); blocks.ranges.position(k,pass) }
      private def advance(a: N.Advance,fields: Vector[B.PreparedField],refs: Vector[N.Reference],matching: Boolean): Unit = {
        val s=checked; check(a.binding==binding(a.binding.kind),Refusal.SourceChanged)
        val previous=s.committedDeps
        check(s.usedKinds.subsetOf(a.dependencies.order.keySet) && s.consumed.order.forall((k,d)=>a.dependencies.order.get(k).contains(d)) && s.consumed.heaps.subsetOf(a.dependencies.heaps),Refusal.JournalDivergence)
        val d=union(previous,a.dependencies); s.fresh(d)
        check(sequence.forall(k=>s.state(k).built==Frontier.End),Refusal.NotReady)
        blocks.ranges.advance(a,fields,refs,matching,budget,()=>{
          s.fresh(d)
          // In particular a caught SQL error cannot certify a replacement in an aborted transaction.
          check(Sql.one(s.currentRead.connection,"SELECT 1")(_.getInt(1)).contains(1),Refusal.SourceChanged)
        }); s.checkedPrefix=false
      }
      def record(a: N.Advance,fields: Vector[B.PreparedField]): Unit = advance(a,fields,Vector.empty,false)
      def compare(a: N.Advance,refs: Vector[N.Reference]): Unit = advance(a,Vector.empty,refs,true)
    }
    def recorded(k: Kind): B.Coverage = synchronized { active(); authorized(); blocks.recorded(k) }
    def compared(k: Kind): B.Coverage = synchronized { active(); authorized(); blocks.compared(k) }
    def record(k: Kind,a: Option[Cursor],b: Bounds,p: B.ParentPage): Unit = synchronized {
      active(); authorized(); check(read(t=>sequence.forall(k=>state(k,t).built==Frontier.End)),Refusal.NotReady); blocks.record(k,a,b,p)
    }
    def compare(k: Kind,a: Option[Cursor],b: Bounds,p: Page): Unit = synchronized { active(); authorized(); blocks.compare(k,a,b,p) }
    // Block publication survives reopening and may predate this order index. It does not
    // establish publication of the combined handle after a dependent census is invalidated.
    private def ordersCompared: Boolean = read(tree=>sequence.forall { k =>
      val s=state(k,tree); if(scope!=null) checkDeps(k,s.deps,scope.locked); s.built==Frontier.End && s.compared==Frontier.End
    })
    def publish(): Unit = synchronized {
      active(); authorized(); check(ordersCompared,Refusal.NotReady)
      if(scope!=null && blocks.rangeRoot.nonEmpty) {
        scope.fresh(scope.committedDeps); check(Sql.one(scope.currentRead.connection,"SELECT 1")(_.getInt(1)).contains(1),Refusal.SourceChanged)
      }; blocks.publish()
    }
    def seek(a: Option[Cursor]): Option[B.Selection] = synchronized { active(); authorized(); if(scope!=null) blocks.authenticateRanges(); check(ordersCompared,Refusal.NotReady); blocks.seek(a) }
    def cleanup(s: SourceStanding,t: TargetStanding): Unit = synchronized { admittedThread(); blocks.cleanup(s,t); dead=true }
    def abandonCreated(): Unit = synchronized { blocks.abandonCreated(); dead=true }
    def close(): Unit = synchronized { admittedThread(); dead=true; blocks.close() }
  }
}
