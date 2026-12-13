package chronicle.storage.clickhouse

import chronicle.*
import java.util.UUID
import ponygirls.clickhouse.ReadView
import ponygirls.retrieval.*

private[clickhouse] object ClickHouseHeldInstallRead {
  import ChronicleKinds.*
  import HeldOmissionReconcile.Publication

  /** The live legacy pointer selects the generation; the two revision bindings are independent of
    * one another and of the receipt. Verify plans inspect only the publication header and LVer. */
  def publication(view: ReadView, storage: ClickHouseStorage, id: UUID): Option[Publication] = try {
    def revision(n: Int): Option[StoredRevision] =
      view.get(Rev.name, Rev.key(id, n)).map(RevRow.value).filter(r => r.source == id && r.revision == n)
    for {
      source <- view.get(Src.name, Src.key(id)).map(SrcRow.value).filter(s => s.id == id && !s.tombstone)
      pointer <- source.published
      plan = new ClickHousePublicationPieces(view, storage.indexingPolicy, storage.knownProfiles)
        .plan(PublicationPieces.Target.Verify(id, pointer.generation))
      gen <- view.get(Gen.name, Gen.key(id, pointer.generation)).map(GenRow.value)
      birth <- revision(1)
      published <- if (pointer.revision == 1) Some(birth) else revision(pointer.revision)
      if Keys.fits(gen.profile)
      registered <- view.get(Profile.name, Profile.key(gen.profile)).map(ProfileRow.checked)
      space <- view.get(Space.name, Space.key(registered.space)).map(SpaceRow.checked)
      if registered.profile == gen.profile && registered.space == space.id
      profile = HeldPiecesWork.profile(gen.profile, space.id, space.json, registered.policy, registered.descriptor)
    } yield Publication(HeldPiecesProof.Source(id, birth.binding, source.owner, gen.id, gen.revision, published.binding,
      plan.publication.lineage), profile, ManifestVectorForm.Float32, gen.pieces)
  } catch {
    case e: DomainError if e.code == "stale-publication" => None
    case _: HeldPiecesWork.Invalid => None
  }

  def apply[A](view: ReadView, index: RetrievalReads, storage: ClickHouseStorage, deployed: IndexProfile, id: UUID)
      (work: HeldRestoreSwitch.Read => A): A = {
    val source = new HeldPiecesWork.View {
      def subject() = ClickHouseHeldPiecesInventory(view, index, id, storage, deployed).subject
      def checkpoint() = view.get(HeldPieces.name, HeldPieces.key(id)).flatMap(ClickHouseHeldPiecesRows.checkpoint(id, _))
      def save(row: HeldPiecesWork.Row): Unit = unsupported()
      def erase(): Unit = unsupported()
      def intervals(b: HeldPiecesProof.Binding, after: Long, limit: Int): Option[Long] = unsupported()
      def pieces(b: HeldPiecesProof.Binding, first: Int, limit: Int): Vector[RestorePiece] = unsupported()
      def tags(b: HeldPiecesProof.Binding, locator: String, limit: Int): Vector[(ProjectionAttribute, String)] = unsupported()
      def afterTag(b: HeldPiecesProof.Binding, after: Option[String], limit: Int): Vector[ProjectionAttribute] = unsupported()
      private def unsupported(): Nothing = throw new IllegalStateException("held install observation does not borrow proof work")
    }
    val ordinary = ClickHousePiecesJournal.read(view)
    work(HeldRestoreSwitch.Read(index, source, ClickHouseHeldRestoreJournal.read(view, id), ordinary.history,
      b => publication(view, storage, id).exists(_.binds(b))))
  }
}
