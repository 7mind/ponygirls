package chronicle.storage.clickhouse

import chronicle.storage.transfer.{ExportWitness, Refusal}
import chronicle.storage.transfer.Manifest.{Kind as Logical, *}
import java.nio.ByteBuffer
import java.util.UUID
import ponygirls.clickhouse.{Parameter, ReadView, SnapshotTable}
import ponygirls.retrieval.*
import ponygirls.retrieval.lexical.LexicalRule
import ponygirls.retrieval.clickhouse.ClickHouseManifestReverse

/** Verification reads the installed Archive, namespace, pin and named payload only. */
private[clickhouse] final class ClickHouseTransferSearchHeadsRead(products: ClickHouseTransferSearchHeadsPromotion) {
  import ClickHouseTransferSearchHeadsRows.*
  private val adapter = products.adapter
  private val lifeFocus = focus(Logical.IndexExpectation)
  private val reverse = ClickHouseManifestReverse
  private val installationFocus = focus(Logical.IndexInstallation)
  private def fixed(view: ReadView, at: ExportWitness.Target, k: Key): Unit =
    need(k, view.head == at.head.generation, Refusal.TargetChanged)

  /** The Src kind is read at the empty prefix in this bounded census. Decode only a key; look up
    * its body under the exact Src key, reverse observation under owner/source-key, and Rev under session/revision. */
  private def nextSource(view: ReadView, after: Option[UUID]): Option[UUID] = {
    val where = after.fold("")(_ => " WHERE key > {after:String}")
    val rows = Vector(SrcRow.kind, ChronicleKinds.Tombstone).flatMap { kind =>
      val table = SnapshotTable("sources", kind.name, "")
      val params = after.toList.map(id => "after" -> Parameter.Text(kind.key(id)))
      ClickHouseTransferSourcesRead.select(view, lifeFocus, ClickHouseTransferSourcesRead.physicalGuard(""),
        s"SELECT key FROM sources$where ORDER BY key LIMIT 1", List(table), params)(r => r.text("key"))
    }
    rows.sorted(using textOrder).headOption.map(uuid(_, lifeFocus))
  }
  private def nextHead(view: ReadView, after: Option[UUID]): Option[ManifestRecord] = checked(installationFocus) {
    // Namespace prefix for the seek; one exact head and its exact description page keys for the result.
    adapter.reads(view).manifestRecords(after.map(_.toString), 1).headOption
  }
  private def predecessor(id: UUID): Option[UUID] = {
    val hi = id.getMostSignificantBits; val lo = id.getLeastSignificantBits
    if (lo != 0L) Some(new UUID(hi, lo - 1L)) else Option.when(hi != 0L)(new UUID(hi - 1L, -1L))
  }
  private def sourceId(k: Key): UUID = k.parts.lift(1) match {
    case Some(Part.Id(id)) => id
    case _ => refuse(k, Refusal.InvalidCursor)
  }
  private def lastKey(at: ExportWitness.Target, kind: Logical, after: Option[Cursor]): Option[Key] = after.map { c =>
    c.check(kind, at.snapshot)
    c.position match {
      case CursorPosition.Keyset(k) if k.parts.headOption.contains(Part.Text(namespace)) => k
      case _ => refuse(focus(kind), Refusal.InvalidCursor)
    }
  }
  private def expected(view: ReadView, id: UUID): Option[Record.IndexExpectation] = {
    val k = expectationKey(id)
    val s = products.archive(view, id, k)
    val reads = adapter.reads(view)
    val life = checked(k)(reads.incarnation(id.toString))
    val p = s.toOption.map(products.projection(view, _, k)._2)
    val named = checked(k)(reads.manifestHead(id.toString)).map { h =>
      val head = s.toOption.map(_.head).getOrElse(refuse(k, Refusal.MissingLink))
      need(k, h.pin.version == head.toString, Refusal.ManifestMismatch)
      index(id, head)
    }
    expect(id, s.fold(identity, _.owner), p, life, named)
  }
  private def installed(view: ReadView, actual: ManifestRecord): (Record.IndexInstallation, SourceProjection) = {
    val id = uuid(actual.source, installationFocus)
    val s = products.liveArchive(view, id, installationFocus)
    val named = index(id, s.head)
    val k = installationKey(named)
    checked(k) {
      val p = products.projection(view, s, k)._2
      val reads = adapter.reads(view)
      val life = actual.incarnation
      need(k, life.live && reads.incarnation(actual.source) == life, Refusal.MissingLink)
      need(k, actual.head.pin.version == named.version && reads.manifestHead(actual.source).contains(actual.head), Refusal.ManifestMismatch)
      need(k, actual.mode == ManifestMode.WordsOnly, Refusal.UnrepresentableStaging)
      val r: Record.IndexInstallation = Record.IndexInstallation(named, life.epoch, None, None, actual.owners.toVector, actual.admissionOwner, InstallationState.Installed,
        actual.chunkCount, Digest.parse(actual.digest), actualDescription(actual.description, p, k), None, LexicalRule.id, None)
      admissible(r)
      proveInstallation(r, p)
      val pin = actual.head.pin
      // The physical token here is the observed installed pin, not a reconstruction of an open stage.
      val status = reads.stageStatus(StageToken(namespace, actual.source, life, pin.version, pin.id))
      need(k, status.installed.contains(pin) && status.verification.contains(SealProgress(r.pieceCount, true)) &&
        status.appended == progress(p), Refusal.ManifestMismatch)
      r -> p
    }
  }
  private def pieces(view: ReadView, actual: ManifestRecord, first: Int, limit: Int): Vector[Record.IndexPiece] = {
    val (r, p) = installed(view, actual)
    val k = slotKey(r.id, first, first.toString)
    val n = limit.min(r.pieceCount - first)
    need(k, first >= 0 && n > 0, Refusal.InvalidDensity)
    // The range seek is confined to this exact pin prefix; the stored frame to range origin and stage.
    val samples = checked(k, Refusal.InvalidPosting)(adapter.reads(view).manifestPieces(actual.source, actual.head.pin, first, n))
    need(k, samples.size == n, Refusal.InvalidDensity)
    samples.zipWithIndex.map { (observed, i) =>
      val slot = first + i
      val c = p.chunks(slot)
      val k = slotKey(r.id, slot, c.id)
      need(k, observed.ordinal == slot && observed.chunkId == c.id, Refusal.InvalidDensity)
      need(k, !observed.hasVector && observed.digest == StageProgress.pieceDigest(c, None), Refusal.ManifestMismatch)
      piece(r.id, slot, c, r.admissionOwner.get)
    }
  }
  def page(view: ReadView, at: ExportWitness.Target, kind: Logical, after: Option[Cursor], bounds: Bounds): Page = {
    fixed(view, at, focus(kind))
    val last = lastKey(at, kind, after)
    val source = last.map(sourceId)
    val rows = kind match {
      case Logical.IndexExpectation =>
        var cursor = source
        var done = false
        var found = Option.empty[Record.IndexExpectation]
        var visited = 0
        while (!done && found.isEmpty) {
          nextSource(view, cursor) match {
            case Some(id) =>
              visited += 1
              need(lifeFocus, visited <= SourceRows, Refusal.Limit)
              found = expected(view, id)
              cursor = Some(id)
            case None => done = true
          }
        }
        found.toVector
      case Logical.IndexInstallation => nextHead(view, source).map(installed(view, _)._1).toVector
      case Logical.IndexPiece =>
        val resumed = last.flatMap { k =>
          val slot = k.parts match {
            case Vector(Part.Text(`namespace`), Part.Id(src), Part.Subject(IndexSubject.Head(revision)), Part.Text(version), Part.Num(n), Part.Text(chunk))
                if revision > 0 && version == revision.toString && n >= 0 && n < PartSlots && chunk == n.toString =>
              val actual = nextHead(view, predecessor(src)).filter(_.source == src.toString).getOrElse(refuse(k, Refusal.InvalidCursor))
              need(k, actual.head.pin.version == version && n < actual.chunkCount, Refusal.InvalidCursor)
              if (n + 1 < actual.chunkCount) Some(actual -> (n.toInt + 1)) else None
            case _ => refuse(k, Refusal.InvalidCursor)
          }
          slot
        }
        resumed.orElse(nextHead(view, source).map(_ -> 0)).toVector.flatMap { (head, first) => pieces(view, head, first, bounds.records) }
      case _ => refuse(focus(kind), Refusal.UnrepresentableStaging)
    }
    var room = bounds.bytes
    val fitting = rows.takeWhile { row =>
      val n = encode(row).size.toLong
      need(key(row), room != bounds.bytes || n <= room, Refusal.Limit)
      room -= n
      room >= 0L
    }
    Page(fitting, fitting.lastOption.map(row => Cursor(kind, at.snapshot, CursorPosition.Keyset(key(row)))))
  }

  /** The complete life census stays inside this caller's snapshot. The adapter's native cursor
    * never crosses the seam. The separate installed-head walk uses one logical UUID per step. */
  def checkProducts(view: ReadView, at: ExportWitness.Target, after: Option[Bytes], bounds: Bounds): Option[Bytes] = {
    fixed(view, at, lifeFocus)
    val prior = after.map { bytes =>
      need(installationFocus, bytes.size == 2 * java.lang.Long.BYTES, Refusal.InvalidCursor)
      val buf = ByteBuffer.wrap(bytes.toArray)
      new UUID(buf.getLong(), buf.getLong())
    }
    if (after.isEmpty) checked(lifeFocus) {
      // Forward: the life of every Archive source, live or tombstoned, by point. Each stored life row (the reverse
      // census below) must equal it in epoch and liveness, and no source may have a life that is not stored. The
      // initial life is never stored.
      val reads = adapter.reads(view)
      var forward = Map.empty[UUID, Incarnation]
      var visited = 0
      var at = Option.empty[UUID]
      var walking = true
      while (walking) {
        nextSource(view, at) match {
          case Some(id) =>
            visited += 1
            need(lifeFocus, visited <= SourceRows, Refusal.Limit)
            val life = reads.incarnation(id.toString)
            if (life != Incarnation.Initial) forward += id -> life
            at = Some(id)
          case None => walking = false
        }
      }
      var page = Option.empty[reverse.LifeCursor]
      var seen = Set.empty[UUID]
      var remaining = reverse.MaxPageBytes
      var more = true
      while (more) {
        // Life prefix is this namespace; point confirmations are by exact source.
        val observed = reverse.pageLives(view, adapter, page, bounds.records.min(reverse.MaxPageRows), remaining)
        need(lifeFocus, observed.nativeBytes <= remaining, Refusal.Limit)
        remaining -= observed.nativeBytes
        observed.rows.foreach { life =>
          val id = uuid(life.source, lifeFocus)
          val k = expectationKey(id)
          need(k, !seen(id), Refusal.Duplicate)
          seen += id
          need(k, seen.size <= SourceRows, Refusal.Limit)
          products.archive(view, id, k)
          need(k, life.incarnation != Incarnation.Initial && forward.get(id).contains(life.incarnation), Refusal.ManifestMismatch)
          forward -= id
        }
        page = observed.next
        more = page.nonEmpty
        need(lifeFocus, !more || (remaining > 0L && seen.size < SourceRows), Refusal.Limit)
      }
      forward.keysIterator.nextOption().foreach(id => refuse(expectationKey(id), Refusal.ManifestMismatch))
    }
    nextHead(view, prior).map { actual =>
      val (installation, _) = installed(view, actual)
      val id = installation.id.session
      val k = slotKey(installation.id, actual.chunkCount, actual.chunkCount.toString)
      checked(k, Refusal.InvalidDensity) {
        need(k, reverse.probeRangeEnd(view, adapter, actual.source, actual.incarnation, actual.head.pin).isEmpty, Refusal.InvalidDensity)
      }
      ByteBuffer.allocate(2 * java.lang.Long.BYTES).putLong(id.getMostSignificantBits).putLong(id.getLeastSignificantBits).array().toVector
    }
  }

}
