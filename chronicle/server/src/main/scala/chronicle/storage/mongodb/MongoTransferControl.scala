package chronicle.storage.mongodb

import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import chronicle.storage.transfer.ImportClosure.*
import java.nio.charset.StandardCharsets.UTF_8
import java.util.Base64

private[mongodb] object MongoTransferControl {
  /** Logical focus + a separately framed family continuation. No physical collection name or block payload. */
  final case class Position(promoting: Boolean, last: String, more: Option[Bytes], coverage: Option[FamilyOrder] = None, group: Boolean = false) {
    def bytes: Bytes = utf8(coverage.fold(if (promoting) "p" else if (group) "g" else "v")(f => "c" + f.toString) + ":" + last + more.fold("")(m => ":" + Base64.getUrlEncoder.withoutPadding().encodeToString(m.toArray)))
  }
  def position(bytes: Option[Bytes]): Position = bytes.fold(Position(false, "", None)) { token =>
    new String(token.toArray, UTF_8).split(":", -1).toList match {
      case mode :: last :: tail if (Set("p", "v", "g")(mode) || FamilyOrder.values.exists(f => mode == "c" + f.toString)) && tail.size <= 1 =>
        Position(mode == "p", last, tail.headOption.map(t => Base64.getUrlDecoder.decode(t).toVector), FamilyOrder.values.find(f => mode == "c" + f.toString), group = mode == "g")
      case _ => throw TransferFailure(Refusal.InvalidCursor)
    }
  }
  /** One locator per blocked FIELD, never per block, built solely from product pages. Binary search supports
    * late blocks; a sparse set of blocked mutation receipts must not require scanning all inline receipts on
    * each seek. The preflight makes the same locator charge on the frozen parent walk. */
  final class Directory {
    private val fields = scala.collection.mutable.ArrayBuffer.empty[BlockObligation]
    private var charge = 0L
    def add(o: BlockObligation): Unit = {
      charge = Math.addExact(charge, locatorBytes(o)); MongoTransferStage.limited(charge <= Bounds.Production.bytes, o.parent)
      fields += o
    }
    def select(after: Option[Cursor]): Option[(BlockObligation, Long)] = after match {
      case None => fields.headOption.map(_ -> 0L)
      case Some(Cursor(_, _, CursorPosition.Keyset(Key(Kind.ValueBlock, Vector(Part.Parent(parent), Part.Num(field), Part.Num(offset)))))) =>
        var lo = 0; var hi = fields.size
        while (lo < hi) {
          val m = (lo + hi) >>> 1; val b = fields(m); val cmp = keyOrder.compare(b.parent, parent)
          if (cmp < 0 || (cmp == 0 && b.field.ordinal < field)) lo = m + 1 else hi = m
        }
        val b = fields.lift(lo).filter(o => o.parent == parent && o.field.ordinal == field && offset >= 0 && offset % BlockBytes == 0 && offset < o.ref.length)
          .getOrElse(throw TransferFailure(Refusal.InvalidCursor, Some(Kind.ValueBlock)))
        if (b.ref.length - offset > BlockBytes) Some(b -> (offset + BlockBytes)) else fields.lift(lo + 1).map(_ -> 0L)
      case _ => throw TransferFailure(Refusal.InvalidCursor, Some(Kind.ValueBlock))
    }
  }
  def locatorBytes(o: BlockObligation): Long = 512L + 8L * encodeKey(o.parent).size
}
