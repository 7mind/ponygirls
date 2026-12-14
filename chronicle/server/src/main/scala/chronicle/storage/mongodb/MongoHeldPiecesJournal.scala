package chronicle.storage.mongodb

import chronicle.{Check, HeldPiecesJournal, HeldPiecesProof, HeldPiecesWork}
import java.util.UUID
import org.bson.BsonDocument
import ponygirls.mongodb.{Doc, ReadUnit, Stored, WriteUnit}
import ponygirls.retrieval.StageProgress

private[mongodb] object MongoHeldPiecesJournal {
  val collection = Collection("ch_held_pieces_proof", Vector.empty)

  private def read(session: UUID, doc: BsonDocument): HeldPiecesWork.Row = {
    val r = Stored(collection.name, doc)
    HeldPiecesWork.Row(HeldPiecesJournal.Cursor(session, ContentRows.uuid(collection, "attempt", r.text("attempt")),
      r.long("sequence"), HeldPiecesJournal.Phase.valueOf(r.text("phase"))),
      ContentRows.uuid(collection, "generation", r.text("generation")), r.text("basis"), r.long("interval"),
      StageProgress(r.int("next"), r.text("content")), HeldPiecesProof.Pairs(r.int("pairs"), r.text("attributes")),
      r.text("tag"), r.int("fixed"), r.flag("done"), r.textOption("omission").map(HeldPiecesProof.Reason.valueOf))
  }
  private def document(r: HeldPiecesWork.Row): BsonDocument = Doc("_id" -> Doc.text(r.cursor.session.toString),
    "attempt" -> Doc.text(r.cursor.attempt.toString), "sequence" -> Doc.long(r.cursor.sequence), "phase" -> Doc.text(r.cursor.phase.toString),
    "generation" -> Doc.text(r.generation.toString), "basis" -> Doc.text(r.basis), "interval" -> Doc.long(r.interval),
    "next" -> Doc.int(r.content.next), "content" -> Doc.text(r.content.digest), "pairs" -> Doc.int(r.pairs.count),
    "attributes" -> Doc.text(r.pairs.digest), "tag" -> Doc.text(r.tag), "fixed" -> Doc.int(r.fixed), "done" -> Doc.flag(r.done),
    "omission" -> Doc.optional(r.omission)(why => Doc.text(why.toString)))

  // Compare the entire before row. The write and the common runtime commit fence also rule out a change
  // after this transaction acquired its snapshot (including another writer on another handle).
  final class Rows(unit: ReadUnit, session: UUID) {
    private val id = session.toString
    def get(): Option[HeldPiecesWork.Row] = collection.in(unit).get(id).map(read(session, _))
    def save(write: WriteUnit, before: Option[HeldPiecesWork.Row], next: HeldPiecesWork.Row): Unit = {
      Check(next.cursor.session == session && get() == before && before.fold(next.cursor.sequence == 0L) { old =>
        if (next.cursor.attempt != old.cursor.attempt) next.cursor.sequence == 0L
        else !old.done && old.omission.isEmpty && old.basis == next.basis && old.generation == next.generation &&
          next.cursor.sequence == Math.incrementExact(old.cursor.sequence)
      }, "conflict", "held proof checkpoint changed")
      write.admit(1L, collection.entries.toLong)
      if (before.isEmpty) collection.in(write).insert(document(next)) else collection.in(write).put(document(next))
    }
    def erase(write: WriteUnit, before: HeldPiecesWork.Row): Unit = {
      Check(get().contains(before), "conflict", "held proof checkpoint changed")
      write.admit(1L, collection.entries.toLong)
      Check(collection.in(write).delete(id), "conflict", "held proof checkpoint disappeared")
    }
  }
}
