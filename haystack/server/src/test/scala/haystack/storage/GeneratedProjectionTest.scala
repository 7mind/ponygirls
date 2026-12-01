package haystack.storage

import haystack.domain.{DocumentCodec, StoredItem}
import TestSupport.*

/** Behavioral-Active / Blackbox-Atomic: the projection itself, which reaches no store, over many more generated
  * documents than a case with a store commits. What the stores do with a commit and at start-up is `StorageContract`. */
class GeneratedProjectionTest extends ContractSuite {
  import GeneratedDocuments.*
  test("a generated document, written in another order and spelling than its stored text has, is projected from the item a commit decides as from the item a store reads back, its leaves in the order of the stored text") {
    val documents = (1L to 600L).toVector.map(seed => seed -> document(seed))
    documents.foreach { (seed, generated) =>
      val decided = Mutation.decide(op(key = "p:generated", document = generated.json), Alice, Now, None).fold(throw _, identity)
      // What every store keeps of a revision, read back: the item of its canonical text.
      val read = StoredItem(decided.key, decided.revision, DocumentCodec.decodeStored(decided.documentCanonical), decided.documentCanonical, decided.metadata)
      assertEquals(Policy.project(decided), Policy.project(read), s"seed $seed")
      assertEquals(leavesOf(Policy.project(decided).chunks), generated.stored, s"seed $seed")
    }
    // The sample holds what the case is about: documents whose leaves are written in another order than their stored text has.
    assert(documents.count((_, generated) => generated.written != generated.stored) > documents.size / 3)
  }
}
