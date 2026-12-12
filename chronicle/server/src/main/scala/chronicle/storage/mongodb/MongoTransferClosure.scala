package chronicle.storage.mongodb

import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import chronicle.storage.transfer.ImportClosure
import ponygirls.mongodb.WriteUnit

private[mongodb] object MongoTransferClosure {
  import MongoTransferJournal.*
  import MongoTransferStage.{checked as requireThat}
  def run(unit: WriteUnit, staging: MongoTransferStage, view: MongoTransferStage#View, held: State,
    row: Record, doc: org.bson.BsonDocument, position: Option[Bytes], owner: Kind => MongoTransferKindSeam): Option[Bytes] = {
    val kind = row.kind
    if (position.isEmpty) {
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
    val more = if (kind == Kind.ValueBlock) None else owner(kind).validate(view, row, position)
    if (more.isEmpty) {
      val previous = validation(unit); val counted = previous.getOrElse(kind, EmptyCertificate).add(row)
      requireThat(held.certificate.get(kind).exists(_.count >= counted.count), Refusal.ManifestMismatch, kind)
      validation(unit, previous.updated(kind, counted))
    }
    more
  }
}
