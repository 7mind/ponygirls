package chronicle.storage.mongodb

import chronicle.storage.files.{ByteFailure, Candidate, CandidatePage, Cursor, ExtentOwner, ImmutableBytes, ObjectId, OwnerIdentity, OwnerScope, RootBinding, Shard, Sha256, WriterGeneration}
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import com.mongodb.client.model.Filters
import java.security.MessageDigest
import java.util.UUID
import org.bson.BsonDocument
import ponygirls.mongodb.{Doc, MongoStore, Query, ReadUnit, WriteUnit}
import scala.collection.mutable

/** Dark native metadata for the EXISTING immutable objects of a source directory (the extent products of a store
  * transfer of an archive whose upload bytes lie in a directory), and its inverse through the existing extent reader.
  * Nothing here is a registered family, opens a root, or writes to the directory: `bytes.put`, erase and adoption are
  * never called, the objects keep their names, and a file-placed transfer stays refused by its importer.
  *
  * `plan` reads every named object once through the caller's borrow (length, block proofs, digest, every revision
  * prefix digest) and prices the rows it would write; nothing is written. `Plan.install` runs in a unit the caller
  * owns, before that unit's other writes, and admits the plan together with them (`joined`): a plan that does not fit
  * writes nothing. The rows are the ones the extent codecs write (slot, generation, published tail, epoch, segment,
  * named object with its per-block proof and position seal). Ownership is target-local: owners, tails and writer
  * generations are named from the archive coordinates of the file and do not claim to be a PostgreSQL writer's; each
  * cut of a file is the end of one published tail, a cut of zero a published empty tail, so a reused revision prefix
  * names the objects already there and no extent is cut, re-chunked or given a physical offset. A cut that is not the
  * end of an extent is refused.
  *
  * `inverse` reads the product back through [[MongoTransferArchiveExtents]] under the same borrow and walks the
  * reverse inventory of the sources (every tail, epoch, segment, slot, generation and object of them, not only what
  * the live files reach). It then takes the directory's own inventory, which is MANDATORY (no default, no Option): the
  * set of the directory's objects must equal the set the rows own. Whether a source directory holding objects no
  * extent owns is refused or tolerated at a transfer is decided at integration; this unit refuses.
  *
  * Stated limits are the caller's [[ImportLimits]]: documents, index entries and BSON of the joined unit, bytes read from
  * the directory, inventory pages and the reader's own row budget. A reused id of an erased object is not excluded by
  * anything here (ruled limit: no id is ever claimed to be unused). */
private[mongodb] object MongoTransferExtentImport {
  import MongoExtentRows.*
  import MongoTransferArchiveExtents.{RevisionCut, RootBorrow, Witness}
  import MongoTransferArchiveNative.{Meter, checked, revision, source}

  final case class CutFile(path: String, origin: FileId, prefix: ValueRef)
  /** A revision as the manifest names it: its binding, its origin and its files as prefixes of the origin's files. */
  final case class Cut(id: RevisionId, binding: UUID, origin: ArchiveOrigin, files: Vector[CutFile])
  /** `epochs` is the checked map from an origin to the source and native base the product's revisions carry. */
  final case class Input(epochs: Map[ArchiveOrigin, ContentEpoch], cuts: Vector[Cut], files: Vector[Record.File], extents: Vector[Record.FileExtent])

  /** The read-only inventory of the directory's objects, shaped as `DiskImmutableBytes.Offline.shards/page` so that
    * the real root can lend it unchanged. A page that ends short before its last, or repeats an id, is a refusal. */
  trait Inventory {
    def shards(): Vector[Shard]
    def page(shard: Shard, after: Option[Cursor], limit: Int): CandidatePage
  }

  final case class ImportLimits(writes: Budget, physicalBytes: Long, inventoryPages: Int, pageSize: Int,
      read: MongoTransferArchiveExtents.Budget, page: Bounds) {
    require(physicalBytes > 0 && inventoryPages > 0 && pageSize > 0 && pageSize <= ImmutableBytes.MaxPageSize)
  }

  /** The directory against the rows: objects no row owns (including a temporary file), rows whose object is absent,
    * a page that ended short or held a foreign shard, or an id listed twice. */
  final case class DirectoryRefusal(reason: DirectoryRefusal.Reason, count: Long, first: Option[ObjectId])
      extends RuntimeException(s"directory ${reason}")
  object DirectoryRefusal { enum Reason { case Surplus, Absent, Page, Repeat } }

  final case class Inverse(extents: Vector[Record.FileExtent], readPages: Int, inventoryPages: Int, objects: Int)

  private val focus = Key(Kind.FileExtent, Vector.empty)
  private def refuse(code: Refusal): Nothing = throw TransferFailure(code, Some(Kind.FileExtent))
  private def ok(good: Boolean, code: Refusal): Unit = if (!good) refuse(code)
  private def live(borrow: RootBorrow, root: RootBinding): Unit = try {
    ok(borrow.binding == root, Refusal.RootAuthority)
    borrow.requireUnchanged()
  } catch { case _: ByteFailure => refuse(Refusal.RootAuthority) }
  private def bytesChecked[A](body: => A): A = try body catch {
    case _: ByteFailure.Binding => refuse(Refusal.RootAuthority)
    case _: ByteFailure => refuse(Refusal.InvalidBytes)
    case _: ArithmeticException => refuse(Refusal.Limit)
  }
  private def named(tag: String, parts: Any*): UUID =
    UUID.nameUUIDFromBytes(s"chronicle/mongo/extent-import/$tag/${parts.mkString("/")}".getBytes(java.nio.charset.StandardCharsets.UTF_8))
  private def sha(digest: Digest): Sha256 = Sha256.fromBytes(digest.bytes.toArray)
  private val emptyDigest = Digest.hash(Vector.empty)

  /** Whether the borrowed object ends exactly at `length`: the read past its end must be short. A longer object with
    * the correct prefix is not the object that was named. */
  private def endsAt(borrow: RootBorrow, id: ObjectId, length: Long): Unit =
    try { borrow.read(id, length, 1); refuse(Refusal.InvalidBytes) } catch {
      case _: ByteFailure.Short => ()
      case _: ByteFailure.Binding => refuse(Refusal.RootAuthority)
      case _: ByteFailure => refuse(Refusal.InvalidBytes)
    }

  private final class FileWork(val id: FileId, val key: FileKey, val epoch: ContentEpoch, val length: ValueRef,
      val cuts: Map[Long, Digest], val extents: Vector[Record.FileExtent])
  type Row = (Collection, BsonDocument)

  final class Plan private[MongoTransferExtentImport] (input: Input, root: RootBinding, limits: ImportLimits, rows: Vector[Row],
      val cost: Cost, val physicalBytes: Long) {
    /** Checks the product's revisions in the caller's unit, admits the rows with `others` (what the caller writes
      * after) and writes them. It must precede the unit's other writes. Nothing exists unless it returns. */
    def install(w: WriteUnit, others: Cost): Cost = {
      val meter = new Meter(focus, limits.read.rows)
      checked(meter, Refusal.InvalidRecord) {
        ok(MongoFilePlacement.binding(w).contains(root), Refusal.RootAuthority)
        input.cuts.foreach { cut =>
          val owner = source(w, cut.id.session, meter)
          ok(!owner.tombstone && cut.id.revision > 0 && cut.id.revision <= owner.head, Refusal.MissingLink)
          val native = revision(w, cut.id, meter)
          ok(native.binding == cut.binding && native.extent.epoch == input.epochs(cut.origin), Refusal.TargetChanged)
          ok(native.files.size == cut.files.size && native.files.iterator.zip(cut.files.iterator).forall { (file, authorized) =>
            file.path == authorized.path && file.bytes == authorized.prefix.length && Digest.parse(file.sha256) == authorized.prefix.sha256
          }, Refusal.TargetChanged)
        }
      }
      val changes = new Changes(w, limits.writes, others)
      rows.foreach { (collection, row) =>
        ok(changes.get(collection, row.getString("_id").getValue).isEmpty, Refusal.Duplicate)
        changes.put(collection, row)
      }
      changes.write()
      cost
    }
  }

  /** Validates the manifest's extents against the directory and the revision cuts, then prices the product rows.
    * Reads (and never writes) every named object once, in 1 MiB blocks, under the borrow. */
  def plan(input: Input, borrow: RootBorrow, limits: ImportLimits): Plan = bytesChecked {
    val root = borrow.binding
    live(borrow, root)
    ok(input.extents.forall(_.root == root), Refusal.RootAuthority)
    val seenRevisions = mutable.Set.empty[RevisionId]
    val cuts = mutable.Map.empty[FileId, mutable.Map[Long, Digest]]
    input.cuts.foreach { cut =>
      ok(seenRevisions.add(cut.id), Refusal.Duplicate)
      ok(cut.files.iterator.zipWithIndex.forall((file, index) => file.origin == FileId(cut.origin, index)), Refusal.MissingLink)
      val epoch = input.epochs.getOrElse(cut.origin, refuse(Refusal.MissingLink))
      cut.origin match {
        case ArchiveOrigin.Legacy(id) => ok(id == cut.id && epoch == ContentEpoch(id.session, id.revision), Refusal.MissingLink)
        case ArchiveOrigin.Epoch(_) => ok(cut.files.size == 1, Refusal.MissingLink)
      }
      ok(epoch.source == cut.id.session && epoch.base > 0 && epoch.base <= cut.id.revision, Refusal.MissingLink)
      cut.files.foreach { file =>
        ok(cuts.getOrElseUpdate(file.origin, mutable.Map.empty).getOrElseUpdate(file.prefix.length, file.prefix.sha256) == file.prefix.sha256,
          Refusal.InvalidBytes)
      }
    }
    val origins = input.cuts.map(_.origin).distinct
    ok(origins.map(input.epochs).distinct.size == origins.size, Refusal.Duplicate)
    val lengths = input.files.groupBy(_.id)
    ok(lengths.values.forall(_.size == 1) && lengths.keySet == cuts.keySet, Refusal.MissingLink)
    val extents = input.extents.groupBy(_.file)
    ok(extents.keysIterator.forall(lengths.contains), Refusal.MissingLink)
    val objects = mutable.Set.empty[ObjectId]
    val work = lengths.iterator.map { (id, found) =>
      val length = found.head.length
      val epoch = input.epochs(id.origin)
      val owned = extents.getOrElse(id, Vector.empty).sortBy(_.offset)
      val known = cuts(id)
      ok(known.keysIterator.max == length.length && known(length.length) == length.sha256, Refusal.InvalidDensity)
      var at = 0L
      val ends = mutable.Set(0L)
      owned.foreach { e =>
        ok(e.offset == at && e.objectOffset == 0L && e.length > 0L && objects.add(e.objectId), Refusal.InvalidDensity)
        at = checkedEnd(at, e.length)
        ends += at
      }
      ok(at == length.length && known.keysIterator.forall(ends), Refusal.InvalidDensity)
      new FileWork(id, MongoExtentRows.file(MongoFilePlacement.view(epoch, id.file, length.length)), epoch, length, known.toMap, owned)
    }.toVector.sortBy(_.key.key)
    ok(work.map(_.key).distinct.size == work.size, Refusal.Duplicate)
    val physical = work.iterator.flatMap(_.extents).map(_.length + 1L).sum
    ok(physical <= limits.physicalBytes, Refusal.Limit)
    val built = Vector.newBuilder[Row]
    var cost = Cost.empty
    def row(collection: Collection, document: BsonDocument): Unit = {
      val size = ponygirls.mongodb.MongoStore.DocumentBytes
      val bytes = ContentRows.size(document)
      ok(bytes <= size, Refusal.Limit)
      cost += Cost(1L, collection.entries.toLong, bytes)
      built += collection -> document
    }
    work.foreach { f =>
      val proofs = verify(borrow, root, f)
      row(Epochs, epoch(root, Epoch(f.key, f.length.length, published = true, retired = false)))
      val ends = f.cuts.keysIterator.filter(_ > 0L).toVector.sorted
      val tails = (if (f.cuts.contains(0L)) Vector(0L -> 0L) else Vector.empty) ++ (0L +: ends).zip(ends)
      tails.foreach { (base, end) =>
        val tailId = named("tail", f.key.key, base, end)
        val owner = ExtentOwner(OwnerIdentity(f.epoch.source, OwnerScope.Writer, named("owner", f.key.key, base, end)), f.id.file)
        val writer = WriterGeneration(named("writer", f.key.key, base, end))
        val naming = WriterGeneration(named("naming", f.key.key, base, end))
        val inside = f.extents.filter(e => e.offset >= base && e.offset < end)
        row(Tails, tail(root, Tail(tailId, owner, f.key.epoch, base, end, base, writer, MongoFilePlacement.token(owner.identity, writer.value).shard, TailState.Published)))
        row(Slots, pointer(root, owner, tailId))
        row(Generations, used(root, owner, writer))
        if (inside.nonEmpty) {
          row(Generations, used(root, owner, naming))
          row(Segments, segment(root, Segment(f.key, base, end, tailId)))
        }
        inside.foreach { e =>
          row(Objects, obj(root, Held(e.objectId, f.key.source, tailId, e.offset, e.length, sha(e.sha256), proofs(e.objectId), naming,
            ObjectState.Named, None)))
        }
      }
    }
    live(borrow, root)
    new Plan(input, root, limits, built.result(), cost, physical)
  }

  /** The proof of every extent of one file, after its length, digest, block proofs and every prefix digest were
    * checked against the bytes under the borrow. */
  private def verify(borrow: RootBorrow, root: RootBinding, f: FileWork): Map[ObjectId, Array[Byte]] = {
    val file = MessageDigest.getInstance("SHA-256")
    ok(!f.cuts.contains(0L) || f.cuts(0L) == emptyDigest, Refusal.InvalidBytes)
    var at = 0L
    val proofs = Map.newBuilder[ObjectId, Array[Byte]]
    f.extents.foreach { e =>
      val proof = new ObjectProof(e.length)
      val whole = MessageDigest.getInstance("SHA-256")
      var offset = 0L
      while (offset < e.length) {
        live(borrow, root)
        val size = math.min(ProofBlockBytes.toLong, e.length - offset).toInt
        val got = borrow.read(e.objectId, offset, size)
        ok(got.length == size, Refusal.InvalidBytes)
        proof.block(got)
        whole.update(got)
        file.update(got)
        offset += size
      }
      ok(Sha256.fromBytes(whole.digest()) == sha(e.sha256), Refusal.InvalidBytes)
      endsAt(borrow, e.objectId, e.length)
      at = checkedEnd(at, e.length)
      f.cuts.get(at).foreach(expected => ok(Digest(file.clone().asInstanceOf[MessageDigest].digest().toVector) == expected, Refusal.InvalidBytes))
      proofs += e.objectId -> proof.result()
    }
    ok(Digest(file.digest().toVector) == f.length.sha256, Refusal.InvalidBytes)
    proofs.result()
  }

  /** Reads the product back as the manifest's extents, proves nothing is owned beyond them, then proves the
    * directory holds exactly the objects the rows own. The cuts are the caller's: lengths and digests as the manifest
    * names them, never the ones of the native revision, and they must be all the cuts of the sources they name.
    * Whether a source directory holding objects no extent owns is refused or tolerated at a transfer is decided at
    * integration; this unit refuses. */
  def inverse(store: MongoStore, observe: ReadUnit => Witness, authority: Option[RootBorrow], inventory: Inventory,
      cuts: Vector[RevisionCut], limits: ImportLimits): Inverse = {
    val borrow = authority.getOrElse(refuse(Refusal.RootAuthority))
    val first = store.read(observe)
    live(borrow, first.root)
    val reader = MongoTransferArchiveExtents.prepare(store, observe, authority, cuts, limits.read)
    val found = Vector.newBuilder[Record.FileExtent]
    var after = Option.empty[MongoTransferArchiveExtents.Progress]
    var pages = 0
    var more = true
    while (more) {
      val page = reader.page(store, observe, authority, after, limits.page)
      pages += 1
      found ++= page.records
      after = page.next
      more = after.nonEmpty
    }
    val extents = found.result()
    extents.foreach(e => endsAt(borrow, e.objectId, e.length))
    val owned = extents.iterator.map(_.objectId).toSet
    ok(owned.size == extents.size, Refusal.Duplicate)
    store.read { r =>
      ok(observe(r) == first && r.head == first.head, Refusal.TargetChanged)
      val meter = new Meter(focus, limits.read.rows)
      try checked(meter, Refusal.InvalidRecord)(reverse(r, first.root, cuts, owned, limits, meter)) catch {
        case _: ByteFailure.Binding => refuse(Refusal.RootAuthority)
        case _: ByteFailure => refuse(Refusal.InvalidRecord)
      }
    }
    val pagesSeen = directory(inventory, borrow, first.root, owned, limits)
    live(borrow, first.root)
    Inverse(extents, pages, pagesSeen, owned.size)
  }

  private def idRange(r: ReadUnit, c: Collection, source: UUID, after: Option[String], limit: Int, meter: Meter): Vector[String] = {
    val prefix = s"$source/"
    val filter = Filters.and(after.fold(Filters.gte("_id", prefix))(Filters.gt("_id", _)), Filters.lt("_id", s"${source}0"))
    c.in(r).all(Query(filter).sorted(Doc("_id" -> Doc.int(1))).limited(limit)).map { raw => meter.read(ContentRows.size(raw)); raw.getString("_id").getValue }
  }
  private def ids(r: ReadUnit, c: Collection, source: UUID, limit: Int, meter: Meter): Set[String] = {
    val all = mutable.Set.empty[String]
    var after = Option.empty[String]
    var more = true
    while (more) {
      val page = idRange(r, c, source, after, limit, meter)
      all ++= page
      after = page.lastOption
      more = page.size == limit
    }
    all.toSet
  }

  /** Every native row of the sources, whatever reaches it: an object, tail, epoch, segment, slot or generation that
    * is not the one the live files own is surplus ownership. */
  private def reverse(r: ReadUnit, root: RootBinding, cuts: Vector[RevisionCut], owned: Set[ObjectId], limits: ImportLimits, meter: Meter): Unit = {
    val page = limits.pageSize
    val wanted = mutable.Map.empty[String, Boolean]
    cuts.foreach { cut =>
      val native = revision(r, cut.id, meter)
      cut.files.iterator.zipWithIndex.foreach { (file, index) =>
        val key = MongoExtentRows.file(MongoFilePlacement.view(native.extent.epoch, index, file.length)).key
        wanted.update(key, wanted.getOrElse(key, false) || file.length == 0L)
      }
    }
    val tails = mutable.Map.empty[UUID, Tail]
    val epochs = mutable.Set.empty[String]
    val segments = mutable.Set.empty[String]
    val slots = mutable.Set.empty[String]
    val generations = mutable.Set.empty[String]
    val objects = mutable.Map.empty[ObjectId, Held]
    cuts.map(_.id.session).distinct.sortBy(_.toString).foreach { sourceId =>
      var after = Option.empty[String]
      var more = true
      while (more) {
        val found = sourcePage(r, Tails, sourceId, after, page)
        found.foreach { raw => meter.read(ContentRows.size(raw)); val t = tail(root, raw); tails.update(t.id, t) }
        after = found.lastOption.map(_.getString("_id").getValue)
        more = found.size == page
      }
      after = None
      more = true
      while (more) {
        val found = sourcePage(r, Epochs, sourceId, after, page)
        found.foreach { raw => meter.read(ContentRows.size(raw)); epochs += epoch(root, raw).file.key }
        after = found.lastOption.map(_.getString("_id").getValue)
        more = found.size == page
      }
      var last = Option.empty[(String, Long)]
      more = true
      val own = Filters.eq("source", sourceId.toString)
      val order = Objects.indexes.head.keys
      while (more) {
        val filter = last.fold(own) { (t, s) =>
          Filters.and(own, Filters.or(Filters.gt("tail", t), Filters.and(Filters.eq("tail", t), Filters.gt("start", s))))
        }
        val found = Objects.in(r).all(Query(filter).sorted(order).hinted(order).limited(page))
        found.foreach { raw =>
          meter.read(ContentRows.size(raw))
          val held = obj(root, raw)
          ok(objects.put(held.id, held).isEmpty, Refusal.Duplicate)
          last = Some(held.tail.toString -> held.start)
        }
        more = found.size == page
      }
      segments ++= ids(r, Segments, sourceId, page, meter)
      slots ++= ids(r, Slots, sourceId, page, meter)
      generations ++= ids(r, Generations, sourceId, page, meter)
    }
    ok(objects.keySet == owned && objects.valuesIterator.forall(o => o.state == ObjectState.Named && tails.contains(o.tail)), Refusal.Placement)
    ok(epochs.toSet == wanted.keySet, Refusal.Placement)
    ok(tails.valuesIterator.forall(t => t.state == TailState.Published && wanted.contains(t.file.key)), Refusal.Placement)
    val empties = tails.valuesIterator.filter(t => t.end == t.base).toVector.groupBy(_.file.key).view.mapValues(_.size)
    ok(wanted.forall((key, empty) => empties.getOrElse(key, 0) == (if (empty) 1 else 0)), Refusal.Placement)
    val owners = tails.valuesIterator.toVector
    ok(segments.toSet == owners.filter(t => t.end > t.base).map(t => segmentKey(t.file, t.base)).toSet, Refusal.Placement)
    ok(slots.toSet == owners.map(t => slot(t.owner)).toSet, Refusal.Placement)
    ok(generations.toSet == (owners.map(t => generation(t.owner, t.generation)) ++
      objects.valuesIterator.map(o => generation(tails(o.tail).owner, o.generation))).toSet, Refusal.Placement)
  }

  private def directory(inventory: Inventory, borrow: RootBorrow, root: RootBinding, owned: Set[ObjectId], limits: ImportLimits): Int = {
    def bad(reason: DirectoryRefusal.Reason, id: Option[ObjectId] = None): Nothing = throw DirectoryRefusal(reason, 1L, id)
    val finals = mutable.Set.empty[ObjectId]
    val temporaries = mutable.Set.empty[ObjectId]
    val shards = inventory.shards()
    if (shards.distinct.size != shards.size) bad(DirectoryRefusal.Reason.Repeat)
    var pages = 0
    shards.foreach { shard =>
      var after = Option.empty[Cursor]
      var more = true
      while (more) {
        pages += 1
        ok(pages <= limits.inventoryPages, Refusal.Limit)
        live(borrow, root)
        val page = bytesChecked(inventory.page(shard, after, limits.pageSize))
        if (page.entries.size > limits.pageSize || (page.next.nonEmpty && page.entries.size != limits.pageSize)) bad(DirectoryRefusal.Reason.Page)
        page.entries.foreach { entry =>
          if (entry.id.shard != shard) bad(DirectoryRefusal.Reason.Page, Some(entry.id))
          val fresh = entry match {
            case _: Candidate.Final => finals.add(entry.id)
            case _: Candidate.Temporary => temporaries.add(entry.id)
          }
          if (!fresh) bad(DirectoryRefusal.Reason.Repeat, Some(entry.id))
        }
        after = page.next
        more = after.nonEmpty
      }
    }
    val surplus = (finals.toSet -- owned).toVector ++ temporaries.toVector
    if (surplus.nonEmpty) throw DirectoryRefusal(DirectoryRefusal.Reason.Surplus, surplus.size.toLong, surplus.map(_.hex).sorted.headOption.map(ObjectId.fromHex))
    val absent = owned -- finals
    if (absent.nonEmpty) throw DirectoryRefusal(DirectoryRefusal.Reason.Absent, absent.size.toLong, absent.map(_.hex).toVector.sorted.headOption.map(ObjectId.fromHex))
    pages
  }
}
