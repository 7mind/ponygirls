package chronicle

import java.util.UUID
import ponygirls.retrieval.RetrievalUnit

private[chronicle] final class PostgresHeldFillWalk(db: Database) extends HeldFillWalk.Lane {
  val reading=PostgresSearchVerify.held(db)
  private val checked=new PostgresHeldRestorePreparation(db,forwardAdmission=true)
  def inheritedAdmission(b: HeldPiecesProof.Binding): Boolean=b.source.lineage.exists(_.version>0)
  // Use the identical proof rule at preparation, install and post-disconnect observation.
  // No view from the failed writer crosses into the fresh xid-checked snapshot.
  val switch: HeldRestoreSwitch.Lane=new HeldRestoreSwitch.Lane {
    def preparation: HeldRestoreWork.Lane=checked
    def write[A](id: UUID)(work: (HeldRestoreWork.Scope,Option[String]) => A): A=db.searchUnits.writeJoined { (c,_,index,_) =>
      checked.joined(c,id,index,false)(s => work(s,Some(Sql.one(c,"SELECT pg_current_xact_id()::text")(_.getString(1)).get)))
    }
    def read[A](id: UUID,ended: Option[String])(work: HeldRestoreSwitch.Read => A): A=db.searchUnits.readForFill { (c,index,_) =>
      new PostgresPublicationPieces(c).lockTables()
      ended.foreach(x => Check(Sql.one(c,"SELECT pg_visible_in_snapshot(?::xid8,pg_current_snapshot())",x)(_.getBoolean(1)).contains(true),
        "unavailable","held switch transaction is not resolved in this snapshot"))
      val proof=new PostgresHeldPiecesProof(db,forwardAdmission=true)
      val journal=new PostgresHeldRestoreJournal(c,id,() => { index.layout; () }); val history=new PostgresPiecesPreparation(c)
      def same(b: HeldPiecesProof.Binding)=proof.joinedVerifyView(c,id,index)(_.subject() match {
        case HeldPiecesWork.Subject.Ready(now,_,_) => now.copy(fence=b.fence)==b
        case _ => false
      })
      proof.joinedRestoreView(c,id,index,new PostgresHeldPiecesJournal(c,id),false) { source =>
        work(HeldRestoreSwitch.Read(index,source,journal,k => {index.layout; history.history(k)},same))
      }
    }
  }
  val reconciliation=new PostgresHeldOmissionReconcile(db)
  def ordinary(id: UUID): PiecesFill.Outcome=PiecesFill.run(id,new PostgresPiecesFill(db,id),RetrievalUnit.MaxManifestPieces)
  def detach(row: SearchFill.Source,point: PiecesSwitch.IndexPoint): Unit=SearchFill.detachWalked(db,row,point)

  /** Each relation supplies at most limit keys. DISTINCT across an attempt history would
    * still read all of one source's rows: jump straight beyond each prior session prefix. */
  def seek(after: Option[UUID],limit: Int): List[UUID] = db.searchUnits.readForFill { (c,_,_) =>
    val (sql,args)=PostgresHeldFillWalk.keys(after,limit)
    Sql.rows(c,sql,args*)(_.getObject(1,classOf[UUID]))
  }
  def cleanup(id: UUID,seen: HeldFillWalk.Seen): Unit = db.searchUnits.writeJoined { (c,_,pieces,_) =>
    checked.joined(c,id,pieces,true) { s =>
      // Compare the physical CAS key, not just the decoded checkpoint from this READ COMMITTED unit.
      val physical=Sql.one(c,"""SELECT attempt,epoch,version,stage_id FROM ch_held_restore_preparation WHERE session_id=?
        ORDER BY ordinal DESC LIMIT 1""",id)(r => (r.getObject(1,classOf[UUID]),r.getLong(2),r.getString(3),Option(r.getString(4))))
      if(physical!=seen.restore.map(r => (r.cursor.attempt,r.effective.target.incarnation.epoch,r.effective.target.version,r.stage.map(_.stage.id)))) PublicationPieces.stale()
      val live=Sql.one(c,"SELECT owner,source_key,revision,tombstone,published FROM ch_sources WHERE id=?",id)(r =>
        SearchFill.Source(id,r.getString(1),r.getString(2),r.getInt(3),r.getBoolean(4),PostgresPublicationPieces.uuid(r,5)))
      HeldFillWalk.retire(id,seen,live,s)
    }
  }
}

private[chronicle] object PostgresHeldFillWalk {
  def keys(after: Option[UUID],limit: Int): (String,List[Sql.Param]) = {
    val arg=after.toList
    def lower(col: String)=if(after.isEmpty) "" else s"WHERE $col>?"
    (s"""WITH RECURSIVE restore(id,n) AS (
        (SELECT session_id,1 FROM ch_held_restore_preparation ${lower("session_id")} ORDER BY session_id LIMIT 1)
        UNION ALL SELECT next.session_id,r.n+1 FROM restore r CROSS JOIN LATERAL (
          SELECT session_id FROM ch_held_restore_preparation WHERE session_id>r.id ORDER BY session_id LIMIT 1) next WHERE r.n<?)
      SELECT id FROM ((SELECT id FROM ch_sources ${lower("id")} ORDER BY id LIMIT ?)
        UNION (SELECT session_id FROM ch_held_pieces_proof ${lower("session_id")} ORDER BY session_id LIMIT ?)
        UNION SELECT id FROM restore) ids ORDER BY id LIMIT ?""",
      arg ++ List[Sql.Param](limit) ++ arg ++ List[Sql.Param](limit) ++ arg ++ List[Sql.Param](limit,limit))
  }
}
