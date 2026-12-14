package chronicle.storage.mongodb

import chronicle.*
import java.util.UUID
import org.bson.{BsonDocument, BsonNull, BsonValue}
import ponygirls.mongodb.{Doc, MongoFailure}
import ponygirls.retrieval.ManifestVectorForm

/** The generation's mark of the imported half form: its codec, and what the doors and the proofs do with it. */
final class MongoGenerationVectorFormTest extends munit.FunSuite {
  private def native(): StoredGeneration = {
    val id = UUID.randomUUID()
    StoredGeneration(id, UUID.randomUUID(), "profile", "ContextAwareProblems", id, UUID.randomUUID(), UUID.randomUUID(), 1, 0, 0, Some(0), None, retired = false, Some(Runs.root(id)))
  }

  test("an unmarked generation's document has no field of the form and is the document that was written before the mark; the mark is the one added field, and Float32 removes it again") {
    val gen = native()
    val plain = GenerationDocs.document(gen, Some("{}"))
    assert(!plain.containsKey(GenerationDocs.PieceForm))
    assertEquals(GenerationDocs.pieceForm(plain), ManifestVectorForm.Float32)
    val marked = GenerationDocs.withPieceForm(plain, ManifestVectorForm.Float16)
    assert(!plain.containsKey(GenerationDocs.PieceForm), "the document the mark was set on is unchanged")
    assertEquals(GenerationDocs.pieceForm(marked), ManifestVectorForm.Float16)
    assertEquals(marked.keySet.size, plain.keySet.size + 1)
    assertEquals(GenerationDocs.withPieceForm(marked, ManifestVectorForm.Float32).toJson, plain.toJson)
    assertEquals(GenerationDocs.document(gen.copy(pieceForm = ManifestVectorForm.Float16), Some("{}")).toJson, marked.toJson)
    assertEquals(GenerationDocs.generation(marked), gen.copy(pieceForm = ManifestVectorForm.Float16))
    assertEquals(GenerationDocs.generation(plain), gen)
  }

  test("a stored mark that is not exactly the half form is a stored row, never the native form: null, the native name written out, another case, another type") {
    val plain = GenerationDocs.document(native(), None)
    val bad: Seq[BsonValue] = Seq(BsonNull.VALUE, Doc.text("Float32"), Doc.text("float16"), Doc.text(""), Doc.int(16), Doc.flag(true), Doc("form" -> Doc.text("Float16")))
    bad.foreach { value =>
      val changed: BsonDocument = plain.clone()
      changed.put(GenerationDocs.PieceForm, value)
      val failure = intercept[MongoFailure](GenerationDocs.generation(changed))
      assertEquals((StorageFailure.classOf(Failures.ofStore(failure)), StorageFailure.state(Failures.ofStore(failure))), (Some(StorageFailureClass.Fault), Some("stored-row")), value.toString)
      intercept[MongoFailure](GenerationDocs.pieceForm(changed))
    }
  }
}
