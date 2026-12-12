package chronicle

import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import chronicle.PostgresTransferBlockSeam as B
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
private[chronicle] object PostgresTransferOrderDirectory extends Factory {
  private val Head = "order-state"
  private val Pending = "order-state-next"
  private val Arena = "order-runs"
  private[chronicle] val reserved = Set(Head,Pending,Arena)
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
  private def text(out: Out,s: String): Unit = {
    val bytes=try UTF_8.newEncoder().encode(java.nio.CharBuffer.wrap(s)) catch {
      case _: java.nio.charset.CharacterCodingException => throw TransferFailure(Refusal.InvalidRecord)
    }
    out.writeInt(bytes.remaining()); out.write(bytes.array(),bytes.arrayOffset()+bytes.position(),bytes.remaining())
  }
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
  private def route(raw: Raw): Route = Route(raw,parse(raw) { in => in.readUnsignedByte() match {
    case 0 => Item(canonical(identity(in)))
    case 1 => val b=mark(in); Grid(canonical(b.parent),b.field.ordinal,b.offset)
    case x @ (2|3) => Receipt(x,hash(in)); case _ => bad
  }})
  private def route(id: Identity): Route = Route(encode(o => { o.writeByte(0); identity(o,id) }),Item(canonical(id)))
  private def ticket(compare: Boolean,f: Frontier): Route = {
    val tag=if (compare) 3 else 2; val digest=sha(encode(frontier(_,f)))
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
    def merge(root: Option[Ptr],batch: Vector[Cell],matching: Boolean): Option[Ptr] = {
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
              check(i<xs.size && !xs(i).matched && equal(xs(i).raw,a.raw),Refusal.ManifestMismatch)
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
  private case class Committed(end: Tail,parts: Map[Kind,Ptr])
  private type Files = PostgresTransferBlockDirectory.Storage
  def open(base: Path,frozen: Frozen,blockKinds: Set[Kind],orderKinds: Set[Kind]): CombinedDirectory =
    configured(SortBudget,_ => ()).open(base,frozen,blockKinds,orderKinds)
  private[chronicle] def configured(budget: Long,event: String=>Unit): Factory = new Factory {
    def open(base: Path,frozen: Frozen,blockKinds: Set[Kind],orderKinds: Set[Kind]): CombinedDirectory = {
      require(budget>0)
      val (blocks,attach)=PostgresTransferBlockDirectory.openTogether(base,frozen,blockKinds,event)
      new Owned(blocks,attach,orderKinds,budget,event)
    }
  }
  private final class Owned(blocks: B.Directory,attach: ()=>Files,kinds: Set[Kind],budget: Long,event: String=>Unit)
      extends CombinedDirectory with Index {
    val frozen = blocks.frozen
    def order: Index = this
    private val snapshot = ExportWitness.Source(frozen).snapshot.bytes.toArray
    private val sequence = kinds.toVector.sortBy(_.id)
    private lazy val fs=attach()
    private var head=Committed(empty,Map.empty)
    private var seal=Option.empty[Raw]
    private var verified=empty
    private case class Partial(n: Int,h: Raw,used: Int,digest: MessageDigest)
    private var partial=Option.empty[Partial]
    private var ready=false; private var dead=false
    private def header(h: Committed): Raw = encode { o =>
      o.write(snapshot); tail(o,h.end); many(o,sequence)(k=>{ o.writeInt(k.id); opt(o,h.parts.get(k))(pointer(o,_)) })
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
        Committed(t,parts)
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
    private def active(): Unit = {
      check(ready && !dead,Refusal.NotReady); checkHead()
      if (fs.exists(Arena)) fs.openStamped(Arena,Arena,O.READ)(c=>check(c.size()-fs.headerBytes==head.end.bytes,Refusal.JournalGap))
      else check(head.end.bytes==0,Refusal.JournalGap)
    }
    private def attachState(): Unit = {
      fs.requireNames(reserved)
      if (!fs.removeEmpty(Pending) && fs.exists(Pending)) fs.removePending(Pending,Head)
      fs.removeEmpty(Head); fs.removeEmpty(Arena)
      if (!fs.exists(Head)) {
        if (fs.exists(Arena)) fs.openStamped(Arena,Arena,O.READ)(_=>throw TransferFailure(Refusal.JournalGap))
        publishHead(head)
      }
      else { val (meta,h)=readHead(); head=meta; seal=Some(h) }
    }
    def prepareStep(): B.DirectoryState = synchronized {
      check(!dead,Refusal.NotReady)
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
      if (!ready) B.DirectoryState.Checking
      else if (phase==B.DirectoryState.Published && !ordersCompared) B.DirectoryState.Building
      else phase
    }
    private def read[A](body: Tree=>A): A = {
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
        // Missing exclusion for this borrow is not evidence that a different kind's heap was
        // rewritten. Invalidate this dependent prefix; a positively changed file invalidates all.
        transaction { tree => sequence.flatMap { k =>
          val s=state(k,tree); Option.when((k==borrowed || observed.nonEmpty) && s.deps.exists(_.identity==heap.identity))(k->initial.copy(epoch=Math.incrementExact(s.epoch)))
        }.toMap }; throw TransferFailure(Refusal.SourceChanged)
      }
    }
    def partition(observed: Frozen,k: Kind,locked: Long=>Option[HeapFile]): Partition = synchronized {
      check(observed==frozen,Refusal.SourceChanged); check(kinds(k),Refusal.SourceLayout); active()
      val s=read(state(k,_)); checkDeps(k,s.deps,locked); new Borrow(k,s.epoch,locked)
    }
    private final class Borrow(k: Kind,epoch: Long,locked: Long=>Option[HeapFile]) extends Partition {
      private def checked[A](use: PartState=>A): A = Owned.this.synchronized {
        active(); val s=read(Owned.this.state(k,_)); check(s.epoch==epoch,Refusal.SourceChanged); checkDeps(k,s.deps,locked); use(s)
      }
      def state: State = checked(s=>s.built match {
        case Frontier.Start => State.Absent; case Frontier.End => State.Complete; case at: Frontier.At => State.Preparing(at)
      })
      def compared: Frontier = checked(_.compared)
      def dependencies: Set[Heap] = checked(_.deps)
      private def complete(s: PartState): Unit = check(s.built==Frontier.End,Refusal.NotReady)
      private def update(step: Step,matching: Boolean): Unit = checked { s =>
        if (matching) complete(s)
        def physical(f: Frontier): Set[Heap] = f match {
          case Frontier.At(_,a,_,h) => h.toSet ++ a.tuple.map(_.heap); case _ => Set.empty
        }
        val deps=step.reads ++ physical(step.before) ++ physical(step.through) ++
          step.entries.iterator.flatMap(_.locator.tuple.map(_.heap)) ++ step.boundaries.iterator.flatMap(_.locator.tuple.map(_.heap))
        checkDeps(k,deps,locked)
        val from=ticket(matching,step.before); val unit=proof(step); val ack=from.raw ++ unit
        transaction { tree =>
          tree.exact(s.root,from.point) match {
            case Some(old) => check(equal(old.raw,ack),Refusal.JournalDivergence); Map.empty
            case None =>
              check(step.before==(if (matching) s.compared else s.built) && step.before!=Frontier.End && step.through!=Frontier.Start &&
                step.before!=step.through && tree.exact(s.root,ticket(matching,step.through).point).isEmpty,Refusal.JournalGap)
              var root=s.root; val batch=ArrayBuffer.empty[Cell]; var used=0L
              def flush(): Unit = if (batch.nonEmpty) { root=tree.merge(root,batch.toVector,matching); batch.clear(); used=0 }
              def accept(bytes: Long)(make: => Cell): Unit = {
                if (batch.nonEmpty && bytes>budget-used) { event("spill"); flush() }
                batch+=make; used+=bytes
                if (bytes>budget) { event("spill"); flush() }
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
      def prepare(s: Step): Unit = update(s,false)
      def compare(s: Step): Unit = update(s,true)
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
    def recorded(k: Kind): B.Coverage = synchronized { active(); blocks.recorded(k) }
    def compared(k: Kind): B.Coverage = synchronized { active(); blocks.compared(k) }
    def record(k: Kind,a: Option[Cursor],b: Bounds,p: B.ParentPage): Unit = synchronized {
      active(); check(read(t=>sequence.forall(k=>state(k,t).built==Frontier.End)),Refusal.NotReady); blocks.record(k,a,b,p)
    }
    def compare(k: Kind,a: Option[Cursor],b: Bounds,p: Page): Unit = synchronized { active(); blocks.compare(k,a,b,p) }
    // Block publication survives reopening and may predate this order index. It does not
    // establish publication of the combined handle after a dependent census is invalidated.
    private def ordersCompared: Boolean = read(tree=>sequence.forall { k =>
      val s=state(k,tree); s.built==Frontier.End && s.compared==Frontier.End
    })
    def publish(): Unit = synchronized { active(); check(ordersCompared,Refusal.NotReady); blocks.publish() }
    def seek(a: Option[Cursor]): Option[B.Selection] = synchronized { active(); check(ordersCompared,Refusal.NotReady); blocks.seek(a) }
    def cleanup(s: SourceStanding,t: TargetStanding): Unit = synchronized { blocks.cleanup(s,t); dead=true }
    def close(): Unit = synchronized { dead=true; blocks.close() }
  }
}
