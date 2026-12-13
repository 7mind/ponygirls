package chronicle.storage.mongodb

import chronicle.{ArchiveProjection, MessageChain, Wire}
import chronicle.api.{IngestRequest, Message}
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import java.nio.charset.StandardCharsets.UTF_8
import java.time.Instant

private[mongodb] object MongoTransferArchiveImportValues {
  import MongoTransferArchiveNative.*
  private val ShapeBinding = Digest.hash(Vector.empty)

  def need(ok: Boolean, row: Record, code: Refusal): Unit = if (!ok) refuse(key(row), code)
  def located[A](row: Record)(work: => A): A = checked(new Meter(key(row), production), Refusal.InvalidRecord)(work)
  def reference(value: Value, row: Record): Option[ValueRef] = value match {
    case Value.SemanticJson(_) => None
    case Value.Blocked(ValueForm.SemanticJson, ref) =>
      need(ref.length > BlockBytes, row, Refusal.InvalidBytes)
      need(ref.length <= production.valueBytes, row, Refusal.Limit)
      Some(ref)
    case _ => refuse(key(row), Refusal.InvalidRecord)
  }
  def offsets(ref: ValueRef): scala.collection.immutable.NumericRange[Long] = 0L until ref.length by BlockBytes.toLong
  def canonical(row: Record, field: ValueField, value: Value)(windows: => Iterator[Record.ValueBlock]): Bytes = located(row) {
    val meter = new Meter(key(row), production)
    reference(value, row) match {
      case None => semantic(value.asInstanceOf[Value.SemanticJson].json, meter).bytes
      case Some(ref) =>
        val raw = new Array[Byte](ref.length.toInt)
        val proof = ImportClosure.BlockObligation(ShapeBinding, key(row), field, ValueForm.SemanticJson, ref)
        val blocks = windows
        val semantic = offsets(ref).iterator.map { offset =>
          need(blocks.hasNext, row, Refusal.InvalidBytes)
          val block = blocks.next()
          need(block.parent == key(row) && block.field == field && block.offset == offset, row, Refusal.InvalidBytes)
          block.bytes.copyToArray(raw, offset.toInt)
          block.bytes
        }
        ImportClosure.semantic(proof, semantic, production.valueBytes)
        need(!blocks.hasNext, row, Refusal.InvalidBytes)
        raw.toVector
    }
  }
  def decodedEnvelope(row: Record.Revision, canonical: Bytes): IngestRequest = located(row) {
    val meter = new Meter(key(row), production)
    val text = Content.decoded(canonical.toArray)
    val supplied = semantic(Wire.parse(text), meter)
    need(supplied.bytes == canonical && supplied.value == row.envelope, row, Refusal.InvalidRecord)
    val (request, _, restored) = productEnvelope(text, supplied, meter)
    need(digest(restored, meter) == row.digest, row, Refusal.InvalidRecord)
    request
  }
  def message(row: Record.Message, canonical: Bytes): Message = located(row) {
    Wire.decode(Message.codecJson, Wire.parse(Content.decoded(canonical.toArray)))
  }
  final case class Messages(count: Int, bytes: Long, fragments: Long, chain: Digest, latest: Option[Instant]) {
    def add(message: Message): Messages = {
      val length = message.text.getBytes(UTF_8).length.toLong
      val width = chronicle.EpochWriter.fragmentTextBytes
      val octets = Wire.encode(Message.codecJson, message).noSpaces.getBytes(UTF_8).length.toLong
      Messages(Math.incrementExact(count), Math.addExact(bytes, octets), Math.addExact(fragments, (length + width - 1L) / width),
        Digest(MessageChain.extend(chain.bytes.toArray, Iterator.single(message)).toVector),
        (latest ++ ArchiveProjection.parsedTime(message.timestamp)).maxOption)
    }
    def matches(prefix: Prefix): Boolean = prefix.messageCount == count && prefix.messageBytes == bytes &&
      prefix.fragmentCount == fragments && prefix.messageChain == chain && prefix.messageTime == latest
  }
  val emptyMessages: Messages = Messages(0, 0L, 0L, Digest(MessageChain.initial.toVector), None)

  def pointer(row: Record.Source, generation: Record.Generation): PublishedGeneration = {
    need(row.published.contains(generation.id.id) && generation.id.session == row.session &&
      generation.revision > 0 && generation.revision <= row.revision && !generation.retired, row, Refusal.MissingLink)
    generation.lineage.fold[PublishedGeneration](PublishedGeneration.Flat(generation.id.id, generation.revision)) { lineage =>
      need(lineage.version >= 0, row, Refusal.InvalidRecord)
      PublishedGeneration.Lineage(generation.id.id, generation.revision, lineage.id, lineage.version)
    }
  }
}
