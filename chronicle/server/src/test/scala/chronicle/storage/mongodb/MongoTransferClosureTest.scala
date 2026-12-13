package chronicle.storage.mongodb

import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import chronicle.storage.transfer.ImportClosure.*
import ponygirls.mongodb.ServerSuite

final class MongoTransferClosureTest extends ServerSuite with ImportClosureCases {
  protected def clause(name: String)(run: Check => Unit): Unit = database.test(name) { db =>
    run { (obligations, blocks) =>
      // Independent handles for progress, block and validation units. Each call of the fixture is isolated,
      // including multiple malformed sequences in one clause.
      val nonce = Digest.hash(utf8(java.util.UUID.randomUUID.toString)); val obs = obligations.map(_.copy(binding = nonce))
      val writer = db.store(); val reopened = db.store(); val staging = new MongoTransferStage(nonce, k => MongoTransferAuthority.unsupported(k))
      try {
        writer.write(unit => obs.foreach(MongoTransferBlocks.start(unit, _)))
        blocks.foreach { block => reopened.write { unit =>
          MongoTransferBlocks.copy(unit,nonce,block)
          MongoTransferStage.collection.in(unit).insert(staging.document(block))
        } }
        writer.read { unit => obs.foreach(b => MongoTransferBlocks.validate(unit,new staging.View(unit,Bounds.Production),b)) }
      } finally writer.write { unit =>
        MongoTransferJournal.control.in(unit).deleteAll(com.mongodb.client.model.Filters.eq("binding", ponygirls.mongodb.Doc.bytes(nonce.bytes.toArray)))
        MongoTransferStage.collection.in(unit).deleteAll(com.mongodb.client.model.Filters.eq("binding", ponygirls.mongodb.Doc.bytes(nonce.bytes.toArray))); ()
      }
    }
  }
}
