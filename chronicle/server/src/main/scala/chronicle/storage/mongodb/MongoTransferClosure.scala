package chronicle.storage.mongodb

import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import chronicle.storage.transfer.ImportClosure
import ponygirls.mongodb.WriteUnit

private[mongodb] object MongoTransferClosure {
  import MongoTransferJournal.*
  import MongoTransferStage.{checked as requireThat}
  def run(unit: WriteUnit, staging: MongoTransferStage, view: MongoTransferStage#View, held: State,
    row: Record, doc: org.bson.BsonDocument, position: MongoTransferControl.Position, owner: Kind => MongoTransferKindSeam): MongoTransferControl.Position = {
    val kind = row.kind
    val focus = position.copy(last = MongoTransferStage.id(key(row)))
    if (!position.group && position.more.isEmpty) {
      // Includes actual native uniqueness/aliases as well as canonical frame and binding.
      requireThat(staging.document(row) == doc, Refusal.ManifestMismatch, kind)
      ImportClosure.probes(staging.binding, row).foreach { p =>
        val found = view.get(p.target)
        ImportClosure.close(p, found.map(staging.binding -> _))
        row match {
          case b: Record.ValueBlock => requireThat(found.exists(parent => ImportClosure.obligations(staging.binding,parent).exists(_.field == b.field)),Refusal.InvalidBytes,kind)
          case _ => ()
        }
      }
      ImportClosure.obligations(staging.binding, row).foreach(MongoTransferBlocks.validate(unit, view, _))
    }
    // A group gets a fresh bounded unit. Even its initial call with no family cursor is distinct
    // from the control-probe step; reopening at this committed position does not charge those reads twice.
    if (!position.group && kind != Kind.ValueBlock && owner(kind).groups.contains(kind)) return focus.copy(group = true)
    val more = if (kind == Kind.ValueBlock) None else owner(kind).validate(view, row, position.more)
    if (more.isEmpty) {
      val previous = validation(unit); val counted = previous.getOrElse(kind, EmptyCertificate).add(row)
      requireThat(held.certificate.get(kind).exists(_.count >= counted.count), Refusal.ManifestMismatch, kind)
      validation(unit, previous.updated(kind, counted))
    }
    focus.copy(more = more, group = position.group && more.nonEmpty)
  }
}
