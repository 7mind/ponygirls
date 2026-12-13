package chronicle.storage.mongodb

import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import chronicle.storage.transfer.ImportClosure
import ponygirls.mongodb.WriteUnit

/** Control-owned consumption: a family's rejected step never commits a product or loses a stage row. */
private[mongodb] object MongoTransferPromotion {
  import MongoTransferStage.{checked as requireThat, collection as stage, id as stageId}
  def run(unit: WriteUnit, view: MongoTransferStage#View, row: Record, position: Option[Bytes],
    owner: Kind => MongoTransferKindSeam, afterProducts: () => Unit): (Option[Bytes], Bytes) = {
    val k = key(row); val kind = row.kind
    requireThat(kind != Kind.ValueBlock, Refusal.InvalidBytes, kind)
    val result = owner(kind).promote(unit, view, row, position)
    afterProducts()
    var consumed = 0
    def erase(id: String): Unit = {
      consumed += 1
      requireThat(consumed <= view.bounds.records, Refusal.Limit, kind)
      if (!stage.in(unit).delete(id)) throw TransferFailure(Refusal.TargetChanged)
    }
    def finish(record: Record): Unit = {
      ImportClosure.obligations(view.binding, record).foreach { ob =>
        // A family streaming the value may already have consumed a prefix in earlier steps.
        var next = view.firstBlockId(ob)
        while (next.nonEmpty) { erase(next.get); next = view.firstBlockId(ob) }
        MongoTransferBlocks.forget(unit, ob)
      }
      erase(stageId(key(record)))
    }
    result.consumed.foreach { other =>
      requireThat(other != k && (other.kind == Kind.ValueBlock || owner(other.kind) == owner(kind)), Refusal.InvalidRecord, kind)
      val sibling = view.get(Link.Exact(other)).getOrElse(throw TransferFailure(Refusal.TargetChanged))
      sibling match {
        case b: Record.ValueBlock => requireThat(owner(b.parent.kind) == owner(kind), Refusal.InvalidBytes, kind); erase(stageId(other))
        case _ => finish(sibling)
      }
    }
    if (result.more.isEmpty) finish(row)
    val work = if (result.consumed.isEmpty) encode(row) else Digest.hash(encode(row)).bytes ++ result.consumed.flatMap(k => Digest.hash(encodeKey(k)).bytes)
    result.more -> work
  }
}
