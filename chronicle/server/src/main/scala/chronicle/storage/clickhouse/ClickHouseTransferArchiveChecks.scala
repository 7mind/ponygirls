package chronicle.storage.clickhouse

import chronicle.ResumableSha256
import chronicle.storage.transfer.Refusal
import chronicle.storage.transfer.Manifest.*
import java.security.MessageDigest
import ponygirls.clickhouse.ReadView

private[clickhouse] object ClickHouseTransferArchiveChecks {
  import ClickHouseTransferArchiveOrder.*
  import ClickHouseTransferArchiveProducts.*
  import ClickHouseTransferArchiveValues.*

  /** Independent byte and message folds at each revision's own cut. Raw key comparison consumes both streams;
    * a keyless raw record advances the index but cannot discharge a native row. */
  def revision(reader: ClickHouseTransferArchiveRead, view: ReadView, address: RevisionAddress, origin: OriginAddress,
    maxBytes: Long, maxLineBytes: Int, maxValueBytes: Long, maxRawRows: Int): Unit = {
    val key = revisionKey(address.id)
    val cut = reader.cut(view, address)
    val greatest = if (address == origin.head) cut else reader.cut(view, origin.head)
    val logical = reader.revisionRecord(address, cut)
    check(key, cut.files.map(_.path) == greatest.files.map(_.path) && address.segments <= origin.segments.size, Refusal.MissingLink)
    val files = cut.files.indices.map(reader.revisionFile(address, cut, _)).toVector
    val bytes = files.foldLeft(0L) { (n, file) =>
      check(key, file.prefix.length <= maxBytes - n, Refusal.Limit)
      n + file.prefix.length
    }
    check(key, cut.messageBytes >= 0 && cut.messageBytes <= maxBytes - bytes, Refusal.Limit)
    val held = origin.segments.take(address.segments)
    var spans = 0L
    val chain = held.foldLeft(MessageCut.empty) { (before, s) =>
      reader.messageCoverage(view, origin, s)
      spans = Math.addExact(spans, reader.rawCoverage(view, origin, s, maxRawRows))
      (s.first until Math.addExact(s.first, s.messages)).foldLeft(before) { (count, index) =>
        val (_, product, _) = reader.message(view, origin, s, index)
        check(key, count.count == index && product.bytes <= cut.messageBytes - count.bytes, Refusal.InvalidDensity)
        count.append(product.message, product.bytes)
      }
    }
    check(key, chain.count == address.messages, Refusal.InvalidDensity)
    val nativeKeys = logical.origin match {
      case _: ArchiveOrigin.Legacy => Iterator.empty.buffered
      case _: ArchiveOrigin.Epoch => held.iterator.flatMap(reader.keys(view, origin, _, None)).buffered
    }
    val aggregate = MessageDigest.getInstance("SHA-256")
    val sha = cut.rawState.map(_ => ResumableSha256())
    var count = 0
    files.foreach { file =>
      val length = file.prefix.length
      val proof = new ByteCheck(file.prefix)
      var lf = length == 0
      val windows = Iterator.unfold(0L) { offset =>
        Option.when(offset < length) {
          val take = (length - offset).min(BlockBytes.toLong).toInt
          val part = ClickHouseTransferArchiveFiles.window(view, address.owner, cut, file.origin, offset, take)
          proof.block(offset, part)
          val data = part.toArray
          aggregate.update(data)
          sha.foreach(_.update(data))
          lf = data.last == '\n'.toByte
          part -> (offset + take)
        }
      }
      ClickHouseTransferArchiveFiles.recordDigests(key, windows, maxLineBytes).foreach { keys =>
        if (sha.nonEmpty) keys.foreach { h =>
          check(key, nativeKeys.hasNext && nativeKeys.next() == Record.RecordKey(logical.origin, count, h), Refusal.InvalidDensity)
        }
        count = Math.incrementExact(count)
      }
      check(key, sha.isEmpty || lf, Refusal.InvalidBytes)
      proof.finish()
    }
    check(key, !nativeKeys.hasNext && count == cut.records, Refusal.InvalidDensity)
    if (address == origin.head) reader.rawSpanCoverage(view, address, spans)
    val rebuilt = revisionRow(logical, cut.envelope, Option.when(sha.isEmpty)(address.epoch), address.segments, files, chain,
      RawCut(count, Digest(aggregate.digest().toVector), sha.map(_.state.toVector)), maxValueBytes)
    check(key, RevRow.value(rebuilt) == cut, Refusal.InvalidBytes)
  }
}
