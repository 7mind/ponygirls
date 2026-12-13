package chronicle

import java.util.UUID
import java.sql.Connection

private[chronicle] final class PostgresHeldRestoreSwitch(db: Database) extends HeldRestoreSwitch.Lane {
  val preparation: PostgresHeldRestorePreparation=new PostgresHeldRestorePreparation(db)
  def write[A](id: UUID)(work: (HeldRestoreWork.Scope,Option[String]) => A): A = db.searchUnits.writeJoined { (c,_,pieces,_) =>
    preparation.joined(c,id,pieces,false)(s => work(s,Some(Sql.one(c,"SELECT pg_current_xact_id()::text")(_.getString(1)).get)))
  }
  def read[A](id: UUID,ended: Option[String])(work: HeldRestoreSwitch.Read => A): A = db.searchUnits.readForFill { (c,pieces,_) =>
    new PostgresPublicationPieces(c).lockTables()
    // A disconnected backend can still be committing. Merely seeing its before-state in MVCC
    // is not a clean retry. Require the writer to have ended by this repeatable-read snapshot.
    ended.foreach(x => Check(Sql.one(c,"SELECT pg_visible_in_snapshot(?::xid8,pg_current_snapshot())",x)(_.getBoolean(1)).contains(true),
      "unavailable","held switch transaction is not resolved in this snapshot"))
    val journal=new PostgresHeldRestoreJournal(c,id,() => { pieces.layout; () }); val history=new PostgresPiecesPreparation(c)
    new PostgresHeldPiecesProof(db).joinedRestoreView(c,id,pieces,new PostgresHeldPiecesJournal(c,id),false) { source =>
      work(HeldRestoreSwitch.Read(pieces,source,journal,k => { pieces.layout; history.history(k) },b => { pieces.layout; current(c,b) }))
    }
  }
  /** A compatible deployment is not eligible for preparation (subject = SameSpace). Replay is
    * recognition only: resolve the publication and immutable bindings, not an import capability. */
  private def current(c: Connection,b: HeldPiecesProof.Binding): Boolean = {
    val s=b.source
    Sql.one(c,s"""SELECT s.owner,g.id,g.revision,birth.binding_id,r.binding_id,g.lineage,g.lineage_version,g.profile,p.policy,p.embedding_space,
      p.descriptor AS annotation,e.descriptor AS space,e.vector_form FROM ch_sources s JOIN ch_generations g ON g.id=s.published AND g.session_id=s.id
      LEFT JOIN ch_generation_lineage gl ON gl.generation=g.id
      JOIN ch_revisions r ON r.session_id=s.id AND r.revision=g.revision JOIN ch_revisions birth ON birth.session_id=s.id AND birth.revision=1
      JOIN ch_index_profiles p ON p.profile=g.profile JOIN ch_embedding_spaces e ON e.id=p.embedding_space
      WHERE s.id=? AND NOT s.tombstone AND NOT g.retired AND g.passage_format IN ${GenerationRows.formatsSql}
        AND CASE WHEN gl.pieces IS NOT NULL THEN gl.pieces WHEN g.lineage_version IS NULL THEN
          coalesce((SELECT ch.ordinal::bigint+1 FROM ch_chunks ch WHERE ch.generation=g.id ORDER BY ch.ordinal DESC LIMIT 1),0) END=?""",s.session,b.count) { r =>
      val line=PostgresPublicationPieces.uuid(r,6).zip(PostgresPublicationPieces.number(r,7)).map(SessionProjection.LineagePin.apply)
      val profile=HeldPiecesWork.profile(r.getString(8),r.getString(10),Sql.json(r,"space"),r.getString(9),Sql.json(r,"annotation"))
      val form=b.form match {
        case ponygirls.retrieval.ManifestVectorForm.Float32 => StoredVector.Piece.form
        case ponygirls.retrieval.ManifestVectorForm.Float16 => StoredVector.Text.form
      }
      s==HeldPiecesProof.Source(s.session,r.getObject(4,classOf[UUID]),r.getString(1),r.getObject(2,classOf[UUID]),r.getInt(3),r.getObject(5,classOf[UUID]),line) &&
        profile==b.profile && r.getString(13)==form
    }.contains(true)
  }
}
