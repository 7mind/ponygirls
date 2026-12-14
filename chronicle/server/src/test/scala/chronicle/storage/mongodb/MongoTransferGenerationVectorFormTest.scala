package chronicle.storage.mongodb

import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.{Run as _, *}
import io.circe.Json
import java.util.UUID
import org.bson.BsonDocument
import ponygirls.retrieval.ManifestVectorForm
import ponygirls.retrieval.lexical.LexicalRule
import scala.concurrent.duration.*

/** The importer's generation mark, apart from a real import (`PostgresToMongoGenerationVectorFormTest`): what the staged
  * decision reads and answers, what the document that carries it proves and costs, and the readback of the generation
  * walk, which refuses a mark on a generation that its source does not point at. */
final class MongoTransferGenerationVectorFormTest extends munit.FunSuite with MongoPublicationFixtures {
  override val munitTimeout: Duration = 5.minutes
  private def timed[A](name: String)(run: => A): A = {
    val start = System.nanoTime()
    val load = java.nio.file.Files.readString(java.nio.file.Path.of("/proc/loadavg")).takeWhile(_ != ' ')
    try run finally println(s"chronicle-mongodb generation form: $name ${(System.nanoTime() - start) / 1000000} ms load=$load")
  }

  // ---- the staged decision -----------------------------------------------------------------------------------------------

  private val sid = UUID.randomUUID()
  private val gid = UUID.randomUUID()
  private val otherGid = UUID.randomUUID()
  private val namespace = chronicle.SessionProjection.piecesNamespace
  private def named(g: UUID): IndexId = IndexId(namespace, sid, IndexSubject.Publication(g), s"$g.${Digest.hash(Vector.empty).hex}")
  private def row(g: UUID, revision: Int = 1): Record.Generation =
    Record.Generation(GenerationId(sid, g), revision, "profile", Some("ContextAwareProblems"), 0L, false, Some(UUID.randomUUID()), None)
  private def installation(id: IndexId, form: HeldVectorForm): Record.IndexInstallation = Record.IndexInstallation(id, 0L, Some("profile"), Some("space"),
    Vector("a"), Some("a"), InstallationState.Installed, 0, Digest.hash(Vector.empty), Description(true, false, None, Vector.empty, 0,
      Value.SemanticJson(Json.arr()), Digest.hash(Vector.empty)), None, LexicalRule.id, Some(form))
  private def expectation(published: Option[UUID], installed: Option[IndexId]): Record.IndexExpectation =
    Record.IndexExpectation(namespace, sid, 0L, true, Some("a"), published, Some("profile"), IndexPolicy.Install, installed, None)

  /** A stage that holds exactly these rows: the decision asks for rows by exact key and nothing else. */
  private def staged(rows: Record*): MongoTransferKindSeam.StageView = new MongoTransferKindSeam.StageView {
    private val held = rows.map(r => key(r) -> r).toMap
    def binding: Digest = Digest.hash(Vector.empty)
    def bounds: Bounds = Bounds.Production
    def get(target: Link): Option[Record] = target match {
      case Link.Exact(k) => held.get(k)
      case _ => throw new AssertionError(s"the decision asked for $target")
    }
    def next(kind: Kind, prefix: Vector[Part], after: Option[Key]): Option[Record] = throw new AssertionError("the decision seeks nothing")
    def group(kind: Kind, prefix: Vector[Part]): Vector[Record] = throw new AssertionError("the decision reads no group")
    def block(parent: Key, field: ValueField, offset: Long): Record.ValueBlock = throw new AssertionError("the decision reads no value")
  }
  private def decided(rows: Record*): ManifestVectorForm = MongoTransferGenerationVectorForm.staged(staged(rows*), row(gid))
  private def refusal(rows: Record*): Refusal = try { decided(rows*); fail("the decision was answered") } catch { case e: TransferFailure => e.code }

  test("the form of a generation is the half form only where the sealed expectation names this generation's installation, and that is of the half form") {
    timed("decision") {
      val mine = named(gid)
      // No search evidence at all, an expectation of another publication, and one with no installation (an omission): never marked.
      assertEquals(decided(), ManifestVectorForm.Float32)
      assertEquals(decided(expectation(Some(otherGid), Some(named(otherGid))), installation(named(otherGid), HeldVectorForm.Float16)), ManifestVectorForm.Float32)
      assertEquals(decided(expectation(Some(gid), None)), ManifestVectorForm.Float32)
      // The installation of this generation decides, in the form that it carries and in no other.
      assertEquals(decided(expectation(Some(gid), Some(mine)), installation(mine, HeldVectorForm.Float16)), ManifestVectorForm.Float16)
      assertEquals(decided(expectation(Some(gid), Some(mine)), installation(mine, HeldVectorForm.Float32)), ManifestVectorForm.Float32)
      // A named installation that the stage does not hold, or one named for another candidate, is refused by type, never read as native.
      assertEquals(refusal(expectation(Some(gid), Some(mine))), Refusal.MissingLink)
      assertEquals(refusal(expectation(Some(gid), Some(named(otherGid))), installation(named(otherGid), HeldVectorForm.Float16)), Refusal.InvalidRecord)
      assertEquals(refusal(expectation(Some(gid), Some(mine)), installation(mine, HeldVectorForm.Float16).copy(vectorForm = None)), Refusal.InvalidRecord)
    }
  }

  // ---- the document ------------------------------------------------------------------------------------------------------

  test("the generation's document carries its mark as the importer's construction site states it, the wire record is the same either way, and every generation is priced in the marked form") {
    timed("document") {
      val record = row(gid)
      def document(form: ManifestVectorForm): BsonDocument = MongoTransferPublicationImportCore.generation(record, None, None, Some(2), form)
      val (plain, marked) = (document(ManifestVectorForm.Float32), document(ManifestVectorForm.Float16))
      assertEquals(GenerationDocs.pieceForm(plain), ManifestVectorForm.Float32)
      assertEquals(GenerationDocs.pieceForm(marked), ManifestVectorForm.Float16)
      // The wire record names no form: both documents read back as the one source record.
      assertEquals(encode(MongoTransferPublicationCore.generation(plain)), encode(MongoTransferPublicationCore.generation(marked)))
      // The census prices every generation in the form that the writer's cost uses: the larger document.
      val priced = MongoTransferPublicationImportCore.generation(record, None, None, Some(2))
      assertEquals(priced, marked)
      val (small, large) = (ContentRows.size(plain), ContentRows.size(marked))
      assert(large > small && ContentRows.size(priced) == large, s"$small $large")
      println(s"chronicle-mongodb generation form: the mark adds ${large - small} BSON bytes to a generation of $small")
    }
  }

  // ---- the walk ----------------------------------------------------------------------------------------------------------

  private def witness(storage: MongoStorage): ExportWitness.Target = {
    val header = chronicle.storage.transfer.Fixtures.header(Placement.Store)
    val target = TargetId(UUID.randomUUID(), "owned", Backend.MongoDB)
    val reservation = Reservation(Frozen(FreezeRequest(FreezeId(header.freeze), target, Placement.Store), header), Digest.hash(Vector.empty))
    ExportWitness.Target(reservation, NativeHead(target, storage.reading(_.head), utf8("test-native-head")))
  }
  private def walked(storage: MongoStorage): Vector[Record] = {
    val at = witness(storage)
    storage.reading(new MongoTransferPublicationCore().page(_, at, Kind.Generation, None, Bounds.Production)).records
  }
  private def raw(storage: MongoStorage, id: UUID): BsonDocument =
    storage.reading(unit => GenerationDocs.collection.in(unit).get(id.toString)).getOrElse(fail(s"no generation $id"))
  private def stored(storage: MongoStorage, id: UUID, form: ManifestVectorForm): Unit = {
    val before = raw(storage, id)
    storage.writing(unit => GenerationDocs.collection.in(unit).put(GenerationDocs.withPieceForm(before, form)))
    // Read back, independently of the walk under test, as the document holds it.
    assertEquals(GenerationDocs.pieceForm(raw(storage, id)), form)
  }

  test("a mark stands only on the generation that its source points at: the walk reads it there and refuses it on a historical generation, by type, whatever the other marks are") {
    timed("walk") { MongoFixture { fixture =>
      val storage = started(fixture)
      val made = source(storage)
      val first = claimed(storage)
      val root = Outline.root(made.session, pieces = 230, perPassage = 100, perWindow = 50, "root")
      assert(storage.publishProblems(first, rootRows(first, root)))
      val historical = viewOf(storage, made.session).generationId.get
      appended(storage, made, 5)
      val next = claimed(storage)
      assert(storage.publishProblems(next, versionRows(storage, next, root.continued(pieces = 330, label = "next", relabel = true), root)))
      val pointed = viewOf(storage, made.session).generationId.get
      assert(pointed != historical)
      val clean = walked(storage)
      assertEquals(clean.size, 2)
      def refused(): (Refusal, Option[Kind]) = try { walked(storage); fail("the walk read the generations") } catch { case e: TransferFailure => (e.code, e.kind) }
      // The mark of the pointed generation is invisible on the wire.
      stored(storage, pointed, ManifestVectorForm.Float16)
      assertEquals(walked(storage).map(encode), clean.map(encode))
      // Beside it, a mark on the historical generation.
      stored(storage, historical, ManifestVectorForm.Float16)
      assertEquals(refused(), (Refusal.ManifestMismatch, Some(Kind.Generation)))
      // Moved from the pointed to the historical generation.
      stored(storage, pointed, ManifestVectorForm.Float32)
      assertEquals(refused(), (Refusal.ManifestMismatch, Some(Kind.Generation)))
      // Restored.
      stored(storage, historical, ManifestVectorForm.Float32)
      assertEquals(walked(storage).map(encode), clean.map(encode))
    } }
  }
}
