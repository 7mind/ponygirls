package chronicle

import java.sql.Connection
import java.util.UUID
import ponygirls.retrieval.*
import ManifestPublicationAuthority.{Installed,Live}

private[chronicle] object PostgresManifestPublicationAuthority {
  /** All joins use Chronicle keys. A pre-lineage flat root has no count header; its indexed tail is the extent. */
  def restored(c: Connection,archive: PostgresArchive,reader: String,id: UUID,life: Incarnation,head: ManifestHead,index: RetrievalReads): Installed = {
    import ManifestSearch.mismatch
    val live=Sql.one(c,s"""SELECT s.owner,g.id,g.revision,birth.binding_id,r.binding_id,g.lineage,g.lineage_version,g.profile,p.policy,p.embedding_space,
      p.descriptor AS annotation,e.descriptor AS space,e.vector_form,
      CASE WHEN gl.pieces IS NOT NULL THEN gl.pieces WHEN g.lineage_version IS NULL THEN
        coalesce((SELECT ch.ordinal::bigint+1 FROM ch_chunks ch WHERE ch.generation=g.id ORDER BY ch.ordinal DESC LIMIT 1),0) END AS extent
      FROM ch_sources s JOIN ch_generations g ON g.id=s.published AND g.session_id=s.id
      JOIN ch_revisions r ON r.session_id=s.id AND r.revision=g.revision JOIN ch_revisions birth ON birth.session_id=s.id AND birth.revision=1
      JOIN ch_revision_info i ON i.session_id=s.id AND i.revision=g.revision
      JOIN ch_index_profiles p ON p.profile=g.profile JOIN ch_embedding_spaces e ON e.id=p.embedding_space
      LEFT JOIN ch_generation_lineage gl ON gl.generation=g.id
      WHERE s.id=? AND ${archive.indexVisible} AND NOT g.retired AND g.passage_format IN ${GenerationRows.formatsSql}
        AND NOT EXISTS(SELECT 1 FROM ch_staged_generations st WHERE st.generation=g.id)""",id,reader,reader,reader) { r =>
      val line=PostgresPublicationPieces.uuid(r,6); val version=PostgresPublicationPieces.number(r,7); val generation=r.getObject(2,classOf[UUID])
      if(version.isDefined && line.isEmpty || version.isEmpty && line.exists(_!=generation)) mismatch()
      val source=HeldPiecesProof.Source(id,r.getObject(4,classOf[UUID]),r.getString(1),generation,r.getInt(3),r.getObject(5,classOf[UUID]),
        line.zip(version).map(SessionProjection.LineagePin.apply))
      val profile=try HeldPiecesWork.profile(r.getString(8),r.getString(10),Sql.json(r,"space"),r.getString(9),Sql.json(r,"annotation"))
        catch { case _: HeldPiecesWork.Invalid => mismatch() }
      val form=r.getString(13) match {
        case StoredVector.Piece.form => ManifestVectorForm.Float32
        case StoredVector.Text.form => ManifestVectorForm.Float16
        case _ => mismatch()
      }
      val count=r.getLong(14); if(r.wasNull || count<0 || count>RetrievalUnit.MaxManifestPieces) mismatch()
      Live(source,profile,form,count.toInt)
    }.getOrElse(mismatch())
    ManifestPublicationAuthority.restored(live,life,head,new PostgresHeldRestoreJournal(c,id,() => ()),index)
  }
}
