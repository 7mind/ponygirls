package chronicle

import java.sql.Connection
import java.util.UUID
import ponygirls.retrieval.*
import HeldOmissionReconcile.{Publication,Reader}
import PiecesPreparationJournal.Key

private[chronicle] final class PostgresHeldOmissionReconcile(db: Database) extends HeldOmissionReconcile.Lane {
  /** One source/one latest attempt, no write, including for an already settled live headless life. */
  def settle(key: Key): HeldOmissionReconcile.Outcome = db.searchUnits.readForFill { (c,index,_) =>
    new PostgresPublicationPieces(c).lockTables()
    HeldOmissionReconcile.settled(key,PostgresHeldOmissionReconcile.publication(c,key.session),new PostgresPiecesPreparation(c).latest(key),PiecesSwitch.point(index,key.session.toString))
  }
}
private[chronicle] object PostgresHeldOmissionReconcile {
  def reader(c: Connection,id: UUID,index: RetrievalReads): Reader = {
    val stored=new PostgresHeldRestoreJournal(c,id,() => { index.layout; () })
    val bound=new HeldRestoreJournal.Reader {
      def anchor(life: Incarnation,version: String)=stored.anchor(life,version)
      def current={
        val decoded=try stored.current catch {
          // A receipt in a row without its assigned token (or another missing serialized field)
          // is contradictory evidence. Do not classify a database read failure as a bad receipt.
          case _: NoSuchElementException | _: IllegalArgumentException | _: ArithmeticException | _: HeldPiecesWork.Invalid =>
            HeldOmissionReconcile.refuse(HeldOmissionReconcile.ReceiptProblem.Conflicting)
        }
        decoded.map { row =>
          // The serialized checkpoint is not its physical attempt or replacement anchor. Compare
          // to the very latest row; a match in some historical attempt is not evidence for this one.
          row.receipt.foreach { v =>
            val t=v.token.stage
            if(!Sql.one(c,"""SELECT attempt=? AND epoch=? AND version=? AND stage_id=? FROM ch_held_restore_preparation
              WHERE session_id=? ORDER BY ordinal DESC LIMIT 1""",row.cursor.attempt,t.incarnation.epoch,t.version,t.id,id)(_.getBoolean(1)).contains(true))
              HeldOmissionReconcile.refuse(HeldOmissionReconcile.ReceiptProblem.Conflicting)
          }
          row
        }
      }
    }
    Reader(bound,() => publication(c,id),() => { index.layout; new PostgresHeldPiecesJournal(c,id).lock() })
  }
  /** Only the published header and its registry rows. A pre-lineage flat root has no count header;
    * its last indexed ordinal supplies the endpoint, not the restore row's own declared count. */
  private def publication(c: Connection,id: UUID): Option[Publication] = {
    Sql.one(c,s"""SELECT s.owner,g.id,g.revision,birth.binding_id,r.binding_id,g.lineage,g.lineage_version,g.profile,p.policy,p.embedding_space,
      p.descriptor AS annotation,e.descriptor AS space,e.vector_form,CASE WHEN gl.pieces IS NOT NULL THEN gl.pieces WHEN g.lineage_version IS NULL THEN
        coalesce((SELECT ch.ordinal::bigint+1 FROM ch_chunks ch WHERE ch.generation=g.id ORDER BY ch.ordinal DESC LIMIT 1),0) END AS pieces
      FROM ch_sources s JOIN ch_generations g ON g.id=s.published AND g.session_id=s.id
      LEFT JOIN ch_generation_lineage gl ON gl.generation=g.id
      JOIN ch_revisions r ON r.session_id=s.id AND r.revision=g.revision JOIN ch_revisions birth ON birth.session_id=s.id AND birth.revision=1
      JOIN ch_index_profiles p ON p.profile=g.profile JOIN ch_embedding_spaces e ON e.id=p.embedding_space
      WHERE s.id=? AND NOT s.tombstone AND NOT g.retired AND g.passage_format IN ${GenerationRows.formatsSql}""",id) { r =>
      val g=r.getObject(2,classOf[UUID]); val line=PostgresPublicationPieces.uuid(r,6); val version=PostgresPublicationPieces.number(r,7)
      val source=HeldPiecesProof.Source(id,r.getObject(4,classOf[UUID]),r.getString(1),g,r.getInt(3),r.getObject(5,classOf[UUID]),line.zip(version).map(SessionProjection.LineagePin.apply))
      val size=r.getLong("pieces"); val known = !r.wasNull() && size>=0 && size<=Int.MaxValue && version.fold(line.forall(_==g))(v => v>=0 && line.nonEmpty && (v!=0 || line.contains(g)))
      for {
        form <- r.getString(13) match {
          case StoredVector.Piece.form => Some(ManifestVectorForm.Float32)
          case StoredVector.Text.form => Some(ManifestVectorForm.Float16)
          case _ => None
        }
        if known
        profile <- try Some(HeldPiecesWork.profile(r.getString(8),r.getString(10),Sql.json(r,"space"),r.getString(9),Sql.json(r,"annotation")))
          catch { case _: HeldPiecesWork.Invalid => None }
      } yield Publication(source,profile,form,size.toInt)
    }.flatten
  }
}
