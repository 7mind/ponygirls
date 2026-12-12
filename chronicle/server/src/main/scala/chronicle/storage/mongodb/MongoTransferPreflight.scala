package chronicle.storage.mongodb

import cats.effect.IO
import cats.syntax.all.*
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import chronicle.storage.transfer.ImportClosure.*
import ponygirls.mongodb.{MongoLimits, MongoStore}

/** A bounded parent walk plus the actual block walk. Pack for a later source page with DIFFERENT cuts:
  * ordered rows use a sliding wire window; unordered account streams conservatively keep the top costs. */
private[mongodb] final class MongoTransferPreflight(r: Reservation, input: ExportView, family: Kind => MongoTransferKindSeam, limits: MongoLimits) {
  import MongoTransferStage.*
  import MongoTransferJournal.*
  private val binding = r.binding
  private val stage = new MongoTransferStage(binding, family)
  private val certificates = scala.collection.mutable.Map.empty[Kind, Certificate]
  private var maxDocs = 0L; private var maxKeys = 0L
  private var directoryBytes = 0L
  private var group = Option.empty[Key]
  private var groupRows = 0L; private var groupBytes = 0L; private var groupLargest = 0L
  private var previousBlock = Option.empty[Key]
  private final case class Charge(wire: Long, docs: Long, keys: Long, bytes: Long)
  private val recent = scala.collection.mutable.ArrayDeque.empty[Charge]
  private var prior = Option.empty[Kind]
  private var accountPeaks = Vector.empty[Long]
  private var maxPosition = 0L
  private var peak = Option.empty[(Long,Key)]
  private def stageIdLength(k: Key) = id(k).length.toLong + 3
  def totals = {
    // Use the journal's real control and receipt encoders. Reserve a KiB for the measured attachment and
    // runtime's fixed-size head together. The definitive charge still belongs to BoundedMeasuredWrite.
    val nativeHead = NativeHead(r.target, 0, Vector.fill(16)(0.toByte))
    val empty = Progress(Sequence(0), Phase.Link(Some(Vector.empty)))
    val state = State(r,empty,nativeHead,Mode.Reserved,certificates.toMap,Admitted(binding,binding,maxDocs,maxKeys),Some(binding))
    val overhead = size(MongoTransferJournal.document(state)) + size(marker(r,empty,empty,binding,nativeHead)) + 1024L + maxPosition * 3
    peak.foreach((n,k) => limited(n + overhead <= Bounds.Production.bytes,k))
    (certificates.toMap, maxDocs, maxKeys)
  }

  private def check(row: Record): IO[Unit] = IO.defer {
    val k = key(row); val kind = row.kind; val obs = obligations(binding, row).sortBy(_.field.ordinal)
    val predecessors = obs.map { b =>
      directoryBytes = Math.addExact(directoryBytes, MongoTransferControl.locatorBytes(b)); limited(directoryBytes <= Bounds.Production.bytes, k)
      val old = previousBlock
      previousBlock = Some(blockKey(k, b.field, ((b.ref.length - 1) / BlockBytes) * BlockBytes)); b.field -> old
    }.toMap
    val frozen = new MongoTransferKindSeam.FrozenRecord {
      val source = input
      def block(field: ValueField, offset: Long): IO[Record.ValueBlock] = IO.defer {
        val predecessor = if (offset == 0) predecessors(field) else Some(blockKey(k, field, offset - BlockBytes))
        val cursor = predecessor.map(p => Cursor(Kind.ValueBlock, source.witness.snapshot, CursorPosition.Keyset(p)))
        source.page(Kind.ValueBlock, cursor).map { pg =>
          pg.check(Kind.ValueBlock, cursor, source.witness.snapshot, Bounds.Production)
          pg.records.headOption.collect { case b: Record.ValueBlock if b.parent == k && b.field == field && b.offset == offset => b }
            .getOrElse(throw TransferFailure(Refusal.InvalidBytes, Some(kind)))
        }
      }
    }
    val product = if (kind == Kind.ValueBlock) IO.pure(MongoTransferKindSeam.Cost(0, 0, 0, 0)) else family(kind).cost(row, frozen)
    product.map { cost =>
      val document = stage.document(row); val stageKeys = 1L + document.getArray("unique").size()
      val stageBytes = size(document)
      if (kind != Kind.ValueBlock) family(kind).groups.get(kind).foreach { rule =>
        val prefix = k.copy(parts = k.parts.take(rule.prefixParts)); limited(k.parts.size >= rule.prefixParts,k)
        if (!group.contains(prefix)) { group = Some(prefix); groupRows = 0; groupBytes = 0; groupLargest = 0 }
        groupRows += 1; groupBytes += stageBytes; groupLargest = groupLargest.max(stageBytes)
        limited(groupRows <= rule.rows && groupBytes <= rule.bytes && groupBytes + groupLargest <= Bounds.Production.bytes,k)
      }
      // Blocked singletons which need their entire value in one unit must fit together with stage cleanup.
      // Streaming product codecs consume blocks in their own substeps instead (declared by the family).
      val extra = if (kind == Kind.ValueBlock) 1L else obs.size.toLong
      val copy = Charge(encode(row).size.toLong, 1 + extra, stageKeys + extra, stageBytes)
      val cleanup = obs.map { o =>
        val n = if (cost.streamed(o.field)) 1L else (o.ref.length - 1) / BlockBytes + 1
        val payload = if (cost.streamed(o.field)) o.ref.length.min(BlockBytes) else o.ref.length
        val shape = stage.document(Record.ValueBlock(k,o.field,0,Vector(0.toByte)))
        val bytes = BigInt(n) * (size(shape) - 1) + payload + MongoTransferBlocks.progressBytes(o)
        (n, BigInt(n) * (1L + shape.getArray("unique").size()), bytes)
      }
      val docs = BigInt(cost.documents) + 4 + obs.size + cleanup.map(_._1).map(BigInt(_)).sum
      val keys = BigInt(cost.indexEntries) + stageKeys + 3 + obs.size + cleanup.map(_._2).sum
      val nativeBytes = BigInt(stageBytes) + cost.bsonBytes + cleanup.map(_._3).sum
      limited(cost.documents >= 0 && cost.indexEntries >= 0 && cost.bsonBytes >= 0 && cost.largestDocument >= 0 &&
        cost.largestDocument <= MongoStore.DocumentBytes && docs <= limits.unitDocuments && keys <= limits.unitIndexEntries &&
        nativeBytes <= Bounds.Production.bytes && cleanup.map(_._1).map(BigInt(_)).sum + 1 <= Bounds.Production.records, k)
      val logicalPosition = stageIdLength(k) + cost.continuationBytes.toLong * 2
      limited(cost.continuationBytes >= 0 && logicalPosition <= Bounds.Production.bytes, k)
      maxPosition = maxPosition.max(logicalPosition)
      val readBytes = obs.filter(_.form == ValueForm.SemanticJson).map(o => BigInt(o.ref.length)).sum
      limited(BigInt(stageBytes) + readBytes <= Bounds.Production.bytes, k)
      if (peak.isEmpty || nativeBytes > peak.get._1) peak = Some(nativeBytes.toLong -> k)
      maxDocs = maxDocs.max(docs.toLong); maxKeys = maxKeys.max(keys.toLong)
      if (!prior.contains(kind)) { recent.clear(); accountPeaks = Vector.empty; prior = Some(kind) }
      recent.append(copy)
      while (recent.size > Bounds.Production.records || recent.iterator.map(_.wire).sum > Bounds.Production.bytes) recent.removeHead()
      if (kind.accountKind.nonEmpty) accountPeaks = (accountPeaks :+ stageBytes).sorted(using Ordering.Long.reverse).take(Bounds.Production.records)
      limited(recent.iterator.map(_.docs).sum + 3 <= limits.unitDocuments && recent.iterator.map(_.keys).sum + 3 <= limits.unitIndexEntries &&
        (if (kind.accountKind.nonEmpty) accountPeaks.sum else recent.iterator.map(_.bytes).sum) <= Bounds.Production.bytes, k)
      certificates.update(kind, certificates.getOrElse(kind, EmptyCertificate).add(row))
    }.adaptError { case TransferFailure(Refusal.Limit, _, _) => TransferFailure(Refusal.Limit, Some(kind), Some(rangeOf(k))) }
  }
  val view: ExportView = new ExportView {
    def witness = input.witness
    def requireUnchanged = input.requireUnchanged
    def validateClosure = input.validateClosure
    def fileWindow(file: FileId, offset: Long, length: Int) = input.fileWindow(file, offset, length)
    def page(kind: Kind, after: Option[Cursor]) = input.page(kind, after).flatTap(_.records.traverse_(check))
  }
}
