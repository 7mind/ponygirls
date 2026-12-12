package chronicle

import chronicle.storage.files.{ByteFailure, ImmutableBytes, ObjectId, RootBinding}
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import PostgresFrozenTransferRead.*
import PostgresFrozenTransferArchive.*
import java.security.MessageDigest
import java.util.UUID

private[chronicle] object PostgresFrozenTransferArchiveFiles {
  val Raw = Ordered("ch_epoch_raw", Vector("epoch", "byte_offset"))
  val Sources = Ordered("ch_file_sources", Vector("source"))
  val Epochs = Ordered("ch_file_epochs", Vector("source", "epoch", "file_index"))
  val Files = Ordered("ch_file_manifest", Vector("revision_binding", "file_index"))
  val Segments = Ordered("ch_file_segments", Vector("source", "epoch", "file_index", "start_offset"))
  val Tails = Ordered("ch_file_tails", Vector("tail"))
  val Objects = Ordered("ch_file_objects", Vector("tail", "start_offset"))
  private val Generations = "ch_file_generations"
  private val LegacySnapshotFileMaxBytes = 146057486L // measured checked units; see the internal source-fence README section

  /** A borrow of disk bytes under the *caller-owned* live exclusive root lease. Acquire/recheck that
    * authority before the checked PostgreSQL unit and hold it through the unit, including at EOF. */
  final case class RootBytes(binding: RootBinding, bytes: ImmutableBytes)
  // Even a two-byte uploaded part names a distinct object. A unit visits at most this many, independent
  // of the file length and of how many objects the calling grid window still needs.
  private val ObjectsPerUnit = 128
  final case class Cut(revision: RevisionMeta, file: FileId, path: String, ref: ValueRef, nativeBytes: Long)
  final class Reads(authority: Option[RootBytes]) {
    def root(c: UnitRead): RootBytes = (c.placement, authority) match {
      case (Placement.Files(binding), Some(held)) if held.binding == binding => held
      case _ => c.fail(Refusal.RootAuthority)
    }
    private def rawRead(c: UnitRead, obj: ObjectId, offset: Long, length: Int): Array[Byte] = {
      val held = root(c)
      try {
        val got = held.bytes.read(obj, offset, length)
        c.need(got.length == length, Refusal.InvalidBytes)
        got
      } catch {
        case _: ByteFailure.Binding => c.fail(Refusal.RootAuthority)
        case _: ByteFailure => c.fail(Refusal.InvalidBytes)
      }
    }

    def cut(c: UnitRead, rev: RevisionMeta, file: Int): Cut = {
      c.need(file >= 0 && file < rev.files, Refusal.InvalidCursor)
      val origin = FileId(rev.origin, file)
      def read(size: Query, payload: Query, hashInBytes: Boolean, validate: java.sql.ResultSet => Unit = _ => ()): Cut = {
        val admitted = c.must(size)(_.getLong(1))
        c.need(admitted > 0 && admitted <= NativeBytes, Refusal.Limit)
        c.must(payload) { r =>
          validate(r)
          val end = r.getLong(3)
          c.need(!r.wasNull() && end >= 0, Refusal.InvalidBytes)
          val digest = if (hashInBytes) c.digest(r, 2) else c.sha(c.text(r, 2))
          Cut(rev, origin, c.text(r, 1), ValueRef(end, digest), admitted)
        }
      }
      if (rev.external) {
        val _ = root(c)
        requireOrders(c.s, Vector(Files, Sources, Epochs))
        val physical = physicalEpoch(rev)
        def select(cols: String): Query = Query(s"SELECT $cols,source,epoch FROM ONLY ${c.table(Files)} WHERE revision_binding=? AND file_index=?",
          Seq(rev.binding, file))
        val got = read(select(charge(accountFieldBytes("path"), "32")), select("path,sha256,committed_end"), true, r => {
          c.need(c.uuid(r, 4) == rev.id.session && c.uuid(r, 5) == physical, Refusal.MissingLink)
        })
        val exists = c.must(Query(s"SELECT binding,retired FROM ONLY ${c.table(Sources)} WHERE source=?", Seq(rev.id.session))) { r =>
          c.bound(r.getBytes(1)) && !r.getBoolean(2)
        }
        c.need(exists, Refusal.Placement)
        val frontier = c.must(Query(s"SELECT frontier,published FROM ONLY ${c.table(Epochs)} WHERE source=? AND epoch=? AND file_index=?",
          Seq(rev.id.session, physical, file))) { r =>
          c.need(r.getBoolean(2), Refusal.InvalidBytes); r.getLong(1)
        }
        c.need(frontier >= got.ref.length, Refusal.InvalidBytes)
        rev.origin match {
          case ArchiveOrigin.Legacy(_) => c.need(frontier == got.ref.length, Refusal.InvalidBytes)
          case ArchiveOrigin.Epoch(_) =>
            c.need(rev.prefix.exists(_.rawBytes == got.ref.length), Refusal.InvalidBytes)
            val native = epochCut(c, rev)
            c.need(got.path == native.path && got.ref == native.ref, Refusal.InvalidBytes)
        }
        if (got.ref.length > 0 && frontier > got.ref.length) {
          requireOrders(c.s, Vector(Segments))
          val segment = segmentAt(c, got, got.ref.length - 1)
          c.need(segment.end == got.ref.length, Refusal.InvalidBytes)
        }
        got
      } else rev.origin match {
        case _: ArchiveOrigin.Epoch => epochCut(c, rev)
        case _: ArchiveOrigin.Legacy =>
          val queries = PostgresFrozenTransferArchiveLegacy.fileMetadata(c.s, rev.id, file)
          // This scalar is the selected string's UTF-8 byte length (walkOrders already requires UTF-8).
          // It costs detoast/extraction, but no raw conversion or window has happened. Order preparation
          // reaches this same cut for every retained snapshot file, including those with no blocks.
          val selected = read(queries.size, queries.payload, false)
          if (selected.ref.length > LegacySnapshotFileMaxBytes) {
            val k = key(Record.File(selected.file, selected.ref))
            throw TransferFailure(Refusal.Limit, Some(k.kind), Some(rangeOf(k)))
          }
          selected
      }
    }

    private def physicalEpoch(rev: RevisionMeta): UUID = rev.origin match {
      case ArchiveOrigin.Epoch(id) => id
      case _: ArchiveOrigin.Legacy => rev.binding
    }
    private def epochCut(c: UnitRead, rev: RevisionMeta): Cut = {
      requireOrders(c.s, Vector(PostgresFrozenTransferArchive.Epochs, Revisions))
      val physical = physicalEpoch(rev)
      val q = s"FROM ONLY ${c.table(PostgresFrozenTransferArchive.Epochs)} WHERE id=?"
      val pathBytes = c.must(Query(s"SELECT ${charge(accountFieldBytes("raw_path"))} $q", Seq(physical)))(_.getLong(1))
      c.need(pathBytes > 0 && pathBytes <= NativeBytes, Refusal.Limit)
      val path = c.must(Query(s"SELECT session_id,raw_path $q", Seq(physical))) { r =>
        c.need(c.uuid(r, 1) == rev.id.session, Refusal.MissingLink); c.text(r, 2)
      }
      val digest = c.must(Query(s"SELECT CASE WHEN pg_catalog.octet_length(envelope->>'digest')=64 THEN envelope->>'digest' END FROM ONLY ${c.table(Revisions)} WHERE $RevisionWhere",
        revArgs(rev.id)))(r => c.sha(c.text(r, 1)))
      val prefix = rev.prefix.getOrElse(c.fail(Refusal.InvalidRecord))
      Cut(rev, FileId(rev.origin, 0), path, ValueRef(prefix.rawBytes, digest), pathBytes)
    }

    def revisionState(c: UnitRead, rev: RevisionMeta, p: Prefix): Bytes = {
      val selected = cut(c, rev, 0)
      val pending = (p.rawBytes & 63).toInt
      val tail = new Array[Byte](pending)
      // A SHA continuation needs at most 63 bytes, hence at most 63 positive-length objects.
      val read = externalSlice(c, selected, p.rawBytes - pending, tail, 0)
      c.need(read == pending, Refusal.InvalidBytes)
      val full = p.rawState ++ tail
      val digest = Digest(ResumableSha256.resume(full.toArray).digest.toVector)
      c.need(digest == selected.ref.sha256, Refusal.InvalidBytes)
      full
    }

    private def checkRange(c: UnitRead, cut: Cut, offset: Long, size: Int): Unit =
      c.need(offset >= 0 && offset <= cut.ref.length && size >= 0 && size <= BlockBytes && size <= cut.ref.length - offset,
        Refusal.InvalidBytes)

    def window(c: UnitRead, cut: Cut, offset: Long, size: Int): Bytes = {
      c.need(!cut.revision.external, Refusal.Placement)
      checkRange(c, cut, offset, size)
      if (size == 0) Vector.empty
      else cut.file.origin match {
        case ArchiveOrigin.Legacy(id) => PostgresFrozenTransferArchiveLegacy.window(c.s, id, cut.file.file, offset, size)
        case ArchiveOrigin.Epoch(id) => storeWindow(c, id, offset, size)
      }
    }

    private def storeWindow(c: UnitRead, epoch: UUID, start: Long, size: Int): Bytes = {
      requireOrders(c.s, Vector(Raw))
      val end = start + size
      val t = c.table(Raw)
      val at = c.must(Query(s"SELECT byte_offset FROM ONLY $t WHERE epoch=? AND byte_offset<=? ORDER BY byte_offset DESC LIMIT 1",
        Seq(epoch, start)))(_.getLong(1))
      // Strict integral offsets admit at most size+1 rows, including the predecessor. On valid input
      // only the two edge segments can contain omitted bytes. Validate a segment against the next native
      // start before converting to bytea: even corrupt, overlapping rows cannot inflate the aggregate.
      val q = Query(s"""WITH bounds(lo,hi) AS (VALUES (?::bigint,?::bigint)), ordered AS (
        SELECT byte_offset,content,pg_catalog.octet_length(content) AS length,
          lead(byte_offset) OVER (ORDER BY byte_offset) AS next_at
        FROM ONLY $t WHERE epoch=? AND byte_offset>=? AND byte_offset<?
      ), checked AS (
        SELECT byte_offset,content, greatest(byte_offset,lo) AS start_at, least(hi,byte_offset+length) AS end_at,
          (length>0 AND byte_offset+length>lo AND coalesce(byte_offset+length=next_at,byte_offset+length>=hi)) AS valid
        FROM ordered CROSS JOIN bounds
      ), slices AS (
        SELECT byte_offset,valid,end_at,start_at,
          CASE WHEN valid THEN pg_catalog.substring(pg_catalog.convert_to(content,'UTF8'),
            (start_at-byte_offset+1)::integer,(end_at-start_at)::integer) END AS data FROM checked
      ) SELECT pg_catalog.string_agg(data,''::bytea ORDER BY byte_offset),bool_and(valid),min(start_at),max(end_at),sum(octet_length(data)) FROM slices""",
        Seq(start, end, epoch, at, end))
      c.must(q) { r =>
        c.need(r.getBoolean(2) && r.getLong(3) == start && r.getLong(4) == end && r.getLong(5) == size, Refusal.InvalidBytes)
        val bytes = r.getBytes(1); c.need(bytes != null && bytes.length == size, Refusal.InvalidBytes); bytes.toVector
      }
    }

    private final case class Segment(start: Long, end: Long, tail: UUID)
    private def segmentAt(c: UnitRead, cut: Cut, at: Long): Segment = {
      val args = Seq(cut.revision.id.session, physicalEpoch(cut.revision), cut.file.file, at)
      c.must(Query(s"""SELECT start_offset,end_offset,tail FROM ONLY ${c.table(Segments)}
        WHERE source=? AND epoch=? AND file_index=? AND start_offset<=? ORDER BY start_offset DESC LIMIT 1""", args)) { r =>
        val s = Segment(r.getLong(1), r.getLong(2), c.uuid(r, 3))
        c.need(s.start >= 0 && s.start <= at && at < s.end && s.end <= cut.ref.length, Refusal.InvalidBytes); s
      }
    }
    private def objAt(c: UnitRead, cut: Cut, at: Long): PostgresFileRows.Obj = {
      val held = root(c)
      val segment = segmentAt(c, cut, at)
      val tails = c.table(Tails)
      val generations = c.s.table(Generations)
      val tail = c.must(Query(s"""SELECT t.source,t.epoch,t.file_index,t.scope,t.owner_id,t.generation,t.base,t.frontier,t.clean,t.state,g.shard
        FROM ONLY $tails t JOIN ONLY $generations g USING(source,scope,owner_id,file_index,generation) WHERE t.tail=?""", Seq(segment.tail))) { r =>
        import chronicle.storage.files.*
        val key = PostgresFileRows.Key(c.uuid(r, 1), c.uuid(r, 2), r.getInt(3))
        val scope = try OwnerScope.valueOf(c.text(r, 4)) catch { case _: IllegalArgumentException => c.fail(Refusal.InvalidBytes) }
        val owner = OwnerIdentity(key.source, scope, c.uuid(r, 5))
        val token = WriterToken(owner, WriterGeneration(c.uuid(r, 6)), Shard(r.getInt(11)))
        val out = PostgresFileRows.Tail(segment.tail, key, ExtentOwner(owner, key.file), token, r.getLong(7),
          r.getLong(8), r.getLong(9), c.text(r, 10))
        c.need(out.key == PostgresFileRows.Key(cut.revision.id.session, physicalEpoch(cut.revision), cut.file.file) &&
          out.state == "published" && out.clean == out.base && out.base == segment.start && out.end == segment.end, Refusal.InvalidBytes)
        out
      }
      // The named form carries the immutable coordinates and proofs. Reservation-only object IDs are
      // not extents, even if they have no erase ticket. The range excludes absent offsets natively.
      c.must(Query(s"""SELECT object_id,generation,start_offset,length,sha256,proof,seal,ticket,erased FROM ONLY ${c.table(Objects)}
        WHERE tail=? AND start_offset<=? AND start_offset IS NOT NULL AND length IS NOT NULL
          AND generation IS NOT NULL AND sha256 IS NOT NULL AND proof IS NOT NULL AND seal IS NOT NULL
          AND ticket IS NULL AND NOT erased
        ORDER BY start_offset DESC LIMIT 1""", Seq(segment.tail, at))) { r =>
        import chronicle.storage.files.{FileExtent as NativeExtent, Sha256, WriterGeneration}
        val id = ObjectId.fromBytes(r.getBytes(1)); val generation = WriterGeneration(c.uuid(r, 2))
        val start = r.getLong(3); val length = r.getLong(4); val sha = Sha256.fromBytes(r.getBytes(5))
        val proof = r.getBytes(6); val seal = r.getBytes(7)
        c.need(id.shard == tail.token.shard && c.optId(r, 8).isEmpty && !r.getBoolean(9) && start >= segment.start && start <= at && length > 0 &&
          length <= ImmutableBytes.MaxObjectBytes && length <= segment.end - start && length > at-start,
          Refusal.InvalidBytes)
        c.need(proof.length == ((length-1)/PostgresFileRows.ProofBlockBytes+1)*Sha256.Size &&
          MessageDigest.isEqual(seal, PostgresFileRows.seal(held.binding, tail, id, generation, start, length, sha, proof)), Refusal.InvalidBytes)
        PostgresFileRows.Obj(NativeExtent(start, length, id, 0L), generation, sha, proof, seal, None, false)
      }
    }
    def extent(c: UnitRead, cut: Cut, at: Long): Record.FileExtent = {
      requireOrders(c.s, Vector(Segments, Tails, Objects))
      val obj = objAt(c, cut, at)
      c.need(obj.start == at, Refusal.InvalidBytes)
      Record.FileExtent(cut.file, at, obj.id, obj.extent.objectOffset, obj.length, c.sha(obj.sha.hex), root(c).binding)
    }
    /** Fill a bounded slice of the caller's single window buffer, returning its new filled length.
      * Only the caller finishing the window can expose the buffer. No cursor, hash tail or bytes are
      * saved in the order index. At a slice boundary the next unit independently rederives this cut.
      */
    def externalSlice(c: UnitRead, cut: Cut, offset: Long, result: Array[Byte], filled: Int): Int = {
      c.need(cut.revision.external, Refusal.Placement)
      checkRange(c, cut, offset, result.length)
      c.need(filled >= 0 && filled <= result.length, Refusal.InvalidBytes)
      root(c)
      if (filled < result.length) requireOrders(c.s, Vector(Segments, Tails, Objects))
      val end = offset + result.length
      val step = PostgresFileRows.ProofBlockBytes
      var at = offset + filled
      var objects = 0
      while (at < end && objects < ObjectsPerUnit) {
        val obj = objAt(c, cut, at)
        if (at != offset) c.need(obj.start == at, Refusal.InvalidBytes)
        val until = math.min(end, obj.end)
        while (at < until) {
          val part = (at - obj.start) / step
          val partStart = part * step
          val block = rawRead(c, obj.id, obj.extent.objectOffset + partStart, math.min(step.toLong, obj.length - partStart).toInt)
          val md = MessageDigest.getInstance("SHA-256").digest(block)
          val p = (part * md.length).toInt
          c.need(java.util.Arrays.equals(md, 0, md.length, obj.proof, p, p + md.length), Refusal.InvalidBytes)
          val intra = (at - obj.start - partStart).toInt
          val n = math.min(until - at, block.length - intra).toInt
          c.need(n > 0, Refusal.InvalidBytes)
          System.arraycopy(block, intra, result, (at - offset).toInt, n)
          at += n
        }
        objects += 1
      }
      if (at == end && offset == 0 && end == cut.ref.length) {
        val digest = Digest(MessageDigest.getInstance("SHA-256").digest(result).toVector)
        c.need(digest == cut.ref.sha256, Refusal.InvalidBytes)
      }
      (at - offset).toInt
    }
  }
}
