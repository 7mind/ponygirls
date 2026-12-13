package chronicle

import java.util.UUID
import java.sql.{Connection,SQLException}
import ponygirls.retrieval.RetrievalUnit

private[chronicle] final class PostgresHeldRestorePreparation(db: Database,forwardAdmission: Boolean = false) extends HeldRestoreWork.Lane {
  def writer: HeldRestorePreparation = new HeldRestoreWriter(this)
  def unit[A](id: UUID,proofWrite: Boolean)(work: HeldRestoreWork.Scope => A): A = db.searchUnits.writeJoined((c,_,pieces,_) => joined(c,id,pieces,proofWrite)(work))
  /** Caller starts the joined writer and takes no retrieval guards before this entrance. */
  def joined[A](c: Connection,id: UUID,pieces: RetrievalUnit,proofWrite: Boolean)(work: HeldRestoreWork.Scope => A): A = {
    SearchFill.tightenRepairLock(c)
    new PostgresPublicationPieces(c).lockTables()
    val owner=Sql.one(c,"SELECT owner FROM ch_sources WHERE id=? AND NOT tombstone AND published IS NOT NULL",id)(_.getString(1))
    try owner.foreach { who =>
      // FOR UPDATE (rather than SHARE) also fences insertion through the owner FK when no target exists.
      Check(Sql.one(c,"SELECT enabled FROM ch_users WHERE id=? FOR UPDATE NOWAIT",who)(_.getBoolean(1)).isDefined,"stale-publication","source owner vanished")
      Sql.one(c,"SELECT profile,epoch FROM ch_owner_targets WHERE owner=? FOR SHARE NOWAIT",who)(r => OwnerTarget(r.getString(1),r.getLong(2)))
      ChronicleIndexing.locked(c,db.indexingDefaultEnabled,who)
      Check(Sql.one(c,"SELECT owner FROM ch_sources WHERE id=? AND NOT tombstone AND published IS NOT NULL FOR NO KEY UPDATE NOWAIT",id)(_.getString(1)).contains(who),"stale-publication","source changed")
    } catch { case e: SQLException if PostgresFailures.lockTimeout(e) => throw StorageFailure(StorageFailureClass.ConflictWithWriter,None,e) }
    val held=new PostgresHeldPiecesJournal(c,id); held.lock()
    val history=new PostgresPiecesPreparation(c); val restore=new PostgresHeldRestoreJournal(c,id,() => { pieces.layout; () })
    new PostgresHeldPiecesProof(db,forwardAdmission).joinedRestoreView(c,id,pieces,held,proofWrite) { v =>
      val seeks=new HeldRestoreWork.TagSeek {
        def relation(b: HeldPiecesProof.Binding)=b.source.lineage.fold(("ch_generation_tags","generation",b.source.generation))(p => ("ch_lineage_tags","lineage",p.id))
        def locate(b: HeldPiecesProof.Binding,tag: String): String = {
          pieces.layout; val (table,key,g)=relation(b)
          Sql.one(c,s"SELECT ctid::text FROM $table WHERE $key=? AND tag=?",g,tag)(_.getString(1)).getOrElse(PublicationPieces.stale())
        }
        def read(b: HeldPiecesProof.Binding,locator: String): Option[String] = {
          pieces.layout; val (table,key,g)=relation(b); Sql.one(c,s"SELECT tag FROM $table WHERE ctid=?::tid AND $key=?",locator,g)(_.getString(1))
        }
      }
      // An absent first observation may never create/prove even if the source appears before return.
      work(new HeldRestoreWork.Scope { def hasSourceLock=owner.isDefined; def tags=seeks; def index=pieces; def source=v; def ordinary=k => { pieces.layout; history.history(k) }; def journal=restore
          def forgetEndedProof(r: HeldRestoreJournal.Row): Unit=HeldRestoreWork.forgetEnded(r,v,restore)(held.erase())
        })
    }
  }
}
