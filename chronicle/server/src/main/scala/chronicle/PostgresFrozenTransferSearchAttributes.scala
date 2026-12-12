package chronicle

import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import PostgresFrozenTransferSearchNative.{Generation, Read, Source, heads}
import PostgresTransferBlockSeam.{Coordinate, ElementPosition, Entry, Grid, Locator, PreparedField}
import PostgresTransferOrderSeam.{Address, BlockStart, Boundary, Heap, Identity, Partition, TupleAt}
import io.circe.Json
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import ponygirls.retrieval.{ProjectionAttribute, SourceProjection}
import ponygirls.retrieval.postgres.ManifestTransferSearch as Library

/** Array framing belongs to the individual element, not a stored hash tail. The closing bracket is a
  * synthetic last element (or the sole element of an empty array), with an ordinary coordinate. */
private[chronicle] object PostgresFrozenTransferSearchAttributes {
  private val Batch = 24
  private val Fixed = 1L
  private val End = 2L
  private val Tag = 3L
  private val order = ProjectionAttribute.ordering

  private final case class Pair(value: Option[ProjectionAttribute], selector: Address)
  final case class Proof(value: Value, digest: Digest, count: Int, field: Option[PreparedField], boundaries: Vector[Boundary], reads: Set[Heap])

  private def fixed(w: Read,g: Generation): Vector[ProjectionAttribute] =
    SessionProjection.publishedAttributes(SessionProjection.Publication(g.id,g.revision,None,w.metadata(g.session,g.revision),Nil)).sorted(using order)
  private def fixedPair(a: ProjectionAttribute,n: Int): Pair =
    Pair(Some(a),Address(Vector(Coordinate.Number(Fixed),Coordinate.Number(n)),None))
  private val end = Pair(None,Address(Vector(Coordinate.Number(End)),None))
  private def tagPair(t: PostgresFrozenTransferSearchNative.Tag,heap: Heap): Pair =
    Pair(Some(SessionProjection.Keys.publishedTag.pair(t.value)),Address(Vector(Coordinate.Number(Tag)),Some(TupleAt(heap,t.at.block,t.at.slot))))

  private def seekTags(w: Read,g: Generation,h: Heap,after: Option[String]): Iterator[Pair] =
    Iterator.unfold(Option(after)) { cursor => cursor.map { key =>
      val next = w.tags(g,key,Batch)
      (next,Option.when(next.size == Batch)(Some(next.last.value)))
    }}.flatten.map(tagPair(_,h))

  private def combine(a: Iterator[Pair],b: Iterator[Pair]): Iterator[Pair] = {
    val left = a.buffered
    val right = b.buffered
    Iterator.unfold(()) { _ =>
      if (!left.hasNext && !right.hasNext) None
      else if (!right.hasNext || left.hasNext && order.lteq(left.head.value.get,right.head.value.get)) {
        val next = left.next()
        if (right.hasNext && right.head.value == next.value) right.next()
        Some((next,()))
      } else Some((right.next(),()))
    }
  }

  private def readStored(w: Read, ns: String, description: Library.Description, from: Int): Iterator[Pair] =
    Iterator.unfold(Option(from)) { state => state.map { first =>
      val page = w.lib.pairs(ns,description.root,first,Batch)
      w.check(page.size <= description.count-first,Refusal.InvalidDensity)
      page.zipWithIndex.foreach { case ((ordinal,_),idx) => w.check(ordinal == first+idx,Refusal.InvalidDensity) }
      if (page.size < Batch) w.check(first+page.size == description.count,Refusal.InvalidDensity)
      val next = Option.when(page.size == Batch)(first+page.size)
      (page,next)
    }}.flatten.map((n,p) => fixedPair(p,n))

  private def bytes(w: Read,pair: Pair, ordinal: Long): Array[Byte] = pair.value match {
    case Some(a) =>
      // Each UTF-16 unit emits at most six bytes including escaping. Reserve before the JSON
      // printer, builder, boxed canonical vector and framed byte array are allocated.
      val units = a.key.value.length.toLong + a.value.value.length
      w.budget.allocate(16L*(6L*units+16L)+512L)
      val value = canonicalJson(Json.arr(Json.fromString(a.key.value),Json.fromString(a.value.value)))
      val out = new Array[Byte](value.size+1)
      out(0) = (if (ordinal == 0) '[' else ',').toByte
      value.copyToArray(out,1)
      out
    case None =>
      w.budget.allocate(32)
      if (ordinal == 0) Array('['.toByte,']'.toByte) else Array(']'.toByte)
  }

  private def measure(w: Read,key: Key,locator: Locator,values: Iterator[Pair],identity: Option[Identity],reads: Set[Heap]): Proof = {
    val sha = MessageDigest.getInstance("SHA-256")
    val inline = new ByteArrayOutputStream
    val positions = Vector.newBuilder[ElementPosition]
    val boundaries = Vector.newBuilder[Boundary]
    var length = 0L
    var grid = 0L
    var ordinal = 0L
    (values ++ Iterator.single(end)).foreach { pair =>
      val encoded = bytes(w,pair,ordinal)
      val next = Math.addExact(length,encoded.length.toLong)
      while (grid < next) {
        w.budget.allocate(160)
        val position = ElementPosition(ordinal,grid-length)
        positions += position
        identity.foreach(i => boundaries += Boundary(BlockStart(i,ValueField.Attributes,grid),position,pair.selector))
        grid += BlockBytes
      }
      if (next <= BlockBytes) inline.write(encoded)
      sha.update(encoded)
      length = next
      if (pair.value.nonEmpty) ordinal += 1
    }
    val digest = Digest(sha.digest().toVector)
    val reference = ValueRef(length,digest)
    val count = Math.toIntExact(ordinal)
    if (length <= BlockBytes) {
      w.budget.allocate(length*8)
      val json = io.circe.parser.parse(inline.toString(java.nio.charset.StandardCharsets.UTF_8)).toOption
      Proof(Value.SemanticJson(w.need(json,Refusal.InvalidRecord)),digest,count,None,Vector.empty,reads)
    } else {
      val value = Value.Blocked(ValueForm.SemanticJson,reference)
      val field = PreparedField(Entry(key,ValueField.Attributes,ValueForm.SemanticJson,reference,locator),Grid.Elements(positions.result()))
      Proof(value,digest,count,Some(field),boundaries.result(),reads)
    }
  }

  def metadataHead(w: Read,key: Key,location: Locator,source: SourceProjection,identity: Option[Identity]): Proof =
    measure(w,key,location,source.attributes.iterator.zipWithIndex.map(fixedPair),identity,Set.empty)

  def published(w: Read,key: Key,location: Locator,g: Generation,identity: Identity): Proof = {
    w.check(!g.retired && g.currentFormat,Refusal.MissingLink)
    val (table,parent,_) = w.tagRelation(g)
    w.orders(table -> Vector(parent,"tag"))
    val heap = w.capture(table)
    val meta = fixed(w,g)
    measure(w,key,location,combine(meta.iterator.zipWithIndex.map(fixedPair),seekTags(w,g,heap,None)),Some(identity),Set(heap))
  }

  def installed(w: Read,key: Key,location: Locator,d: Library.Description,projection: Option[SourceProjection],prepared: Option[(Int,Digest)] = None,
    refreshed: Option[Generation] = None): Proof = {
    w.check(!d.retired && !d.drained && d.next == d.count && d.count >= 0,Refusal.InvalidDensity)
    w.orders(Library.Pairs -> Vector("namespace","root","ordinal"))
    val ns = key.parts.head.asInstanceOf[Part.Text].value
    val stored = readStored(w,ns,d,0)
    projection match {
      case None =>
        val input = prepared match {
          case Some((count,_)) =>
            w.check(d.count == count,Refusal.ManifestMismatch)
            val digest = MessageDigest.getInstance("SHA-256")
            val framed = java.nio.ByteBuffer.allocate(Integer.BYTES)
            val hashed = stored.map { p =>
              val a = p.value.get
              List(a.key.value,a.value.value).foreach { text =>
                w.budget.allocate(4L*text.length+32)
                val bytes = text.getBytes(java.nio.charset.StandardCharsets.UTF_8)
                framed.clear()
                framed.putInt(bytes.length)
                digest.update(framed.array())
                digest.update(bytes)
              }
              p
            }
            (hashed,Some(digest))
          case None => (stored,None)
        }
        val other = refreshed.map { generation =>
          w.check(!generation.retired && generation.currentFormat,Refusal.MissingLink)
          val (table,parent,_) = w.tagRelation(generation)
          w.orders(table -> Vector(parent,"tag"))
          val heap = w.capture(table)
          val metadata = fixed(w,generation)
          combine(metadata.iterator.zipWithIndex.map(fixedPair),seekTags(w,generation,heap,None))
        }
        val checked = input._1.map { p =>
          other.foreach(o => w.check(o.hasNext && o.next().value == p.value,Refusal.ManifestMismatch))
          p
        }
        val result = measure(w,key,location,checked,None,Set.empty)
        w.check(other.forall(!_.hasNext),Refusal.ManifestMismatch)
        input._2.foreach(sha => w.check(prepared.exists(_._2 == Digest(sha.digest().toVector)),Refusal.ManifestMismatch))
        result
      case Some(head) =>
        w.check(stored.map(_.value.get).sameElements(head.attributes.sorted(using order).iterator),Refusal.ManifestMismatch)
        metadataHead(w,key,location,head,None)
    }
  }

  private def window(w: Read,length: Long,offset: Long,pos: ElementPosition,pairs: Iterator[Pair]): Bytes = {
    w.check(length > BlockBytes && offset >= 0 && offset % BlockBytes == 0 && offset < length && pos.ordinal >= 0 && pos.intraElement >= 0,Refusal.InvalidBytes)
    val count = math.min(BlockBytes,length-offset).toInt
    w.budget.allocate(count.toLong*4)
    val out = new ByteArrayOutputStream(count)
    var ordinal = pos.ordinal
    while (out.size < count && pairs.hasNext) {
      val a = bytes(w,pairs.next(),ordinal)
      val start = if (ordinal == pos.ordinal) pos.intraElement else 0L
      w.check(start < a.length,Refusal.InvalidBytes)
      out.write(a,start.toInt,math.min(a.length-start,count-out.size).toInt)
      ordinal += 1
    }
    w.check(out.size == count && (offset+count != length || !pairs.hasNext),Refusal.InvalidBytes)
    out.toByteArray.toVector
  }

  def windowHead(w: Read,source: SourceProjection,entry: Entry,offset: Long,pos: ElementPosition): Bytes = {
    w.check(pos.ordinal <= source.attributes.size,Refusal.InvalidBytes)
    window(w,entry.ref.length,offset,pos,source.attributes.iterator.zipWithIndex.drop(pos.ordinal.toInt).map(fixedPair) ++ Iterator.single(end))
  }

  def windowInstalled(w: Read,d: Library.Description,ns: String,entry: Entry,offset: Long,pos: ElementPosition): Bytes = {
    w.check(!d.retired && !d.drained && d.next == d.count && pos.ordinal <= d.count,Refusal.InvalidBytes)
    w.orders(Library.Pairs -> Vector("namespace","root","ordinal"))
    window(w,entry.ref.length,offset,pos,readStored(w,ns,d,pos.ordinal.toInt) ++ Iterator.single(end))
  }

  def windowExpected(w: Read,g: Generation,p: Partition,identity: Identity,entry: Entry,offset: Long,pos: ElementPosition): Bytes = {
    val b = w.need(p.boundary(BlockStart(identity,ValueField.Attributes,offset)),Refusal.InvalidBytes)
    w.check(b.position == pos,Refusal.InvalidBytes)
    val meta = fixed(w,g)
    w.check(!g.retired && g.currentFormat,Refusal.MissingLink)
    val (table,parent,_) = w.tagRelation(g)
    w.orders(table -> Vector(parent,"tag"))
    val h = w.capture(table)
    def suffix(pair: Pair): Iterator[Pair] = {
      val key = pair.value.get
      val seek = Option.when(key.key == SessionProjection.Keys.publishedTag.key)(key.value.value)
      var lo = 0
      var hi = meta.size
      while (lo < hi) {
        val mid = lo + (hi-lo)/2
        if (order.lteq(meta(mid),key)) lo = mid+1 else hi = mid
      }
      val rest = (lo until meta.size).iterator.map(n => fixedPair(meta(n),n))
      Iterator.single(pair) ++ combine(rest,seekTags(w,g,h,seek)) ++ Iterator.single(end)
    }
    val pairs = b.locator match {
      case Address(Vector(Coordinate.Number(End)),None) => Iterator.single(end)
      case Address(Vector(Coordinate.Number(Fixed),Coordinate.Number(n)),None) if n >= 0 && n < meta.size => suffix(fixedPair(meta(n.toInt),n.toInt))
      case Address(Vector(Coordinate.Number(Tag)),Some(at)) =>
        w.check(h.identity == at.heap.identity,Refusal.SourceChanged)
        suffix(tagPair(w.tagAt(g,Library.Tuple(at.block,at.slot)),at.heap))
      case _ => throw TransferFailure(Refusal.InvalidBytes,Some(w.kind))
    }
    window(w,entry.ref.length,offset,pos,pairs)
  }
}
