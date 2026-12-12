package chronicle

import java.sql.Connection
import java.util.UUID
import ponygirls.retrieval.StageProgress
import HeldPiecesProof.{Pairs,Reason}
import HeldPiecesJournal.*
import HeldPiecesWork.Row

private[chronicle] final class PostgresHeldPiecesJournal(c: Connection,id: UUID) {
  /** Transaction-scoped also for fresh resolution of a lost acknowledgement; never inspect a writer's
    * uncommitted prefix. Busy/unavailable is not evidence that the earlier transaction rolled back. */
  def lock(): Unit = if(!Sql.one(c,"SELECT pg_try_advisory_xact_lock(hashtextextended(?,0))",s"chronicle-held-proof:$id")(_.getBoolean(1)).get)
    throw StorageFailure(StorageFailureClass.ConflictWithWriter,None,DomainError("conflict-with-writer","proof checkpoint busy"))
  def erase(): Unit = { Sql.exec(c,"DELETE FROM ch_held_pieces_proof WHERE session_id=?",id); () }
  def get(): Option[Row] = Sql.one(c,"""SELECT attempt,sequence,phase,generation,basis,interval_seek,slot,chain,pairs,pair_chain,
    tag_locator,fixed,sealed,omission FROM ch_held_pieces_proof WHERE session_id=?""",id) { r =>
    Row(Cursor(id,r.getObject(1,classOf[UUID]),r.getLong(2),Phase.valueOf(r.getString(3))),r.getObject(4,classOf[UUID]),r.getString(5),
      r.getLong(6),StageProgress(r.getInt(7),r.getString(8)),Pairs(r.getInt(9),r.getString(10)),r.getString(11),r.getInt(12),
      r.getBoolean(13),Option(r.getString(14)).map(Reason.valueOf))
  }
  def put(r: Row): Unit = {
    Check(Sql.exec(c,"""INSERT INTO ch_held_pieces_proof(session_id,attempt,sequence,phase,generation,basis,interval_seek,slot,chain,
      pairs,pair_chain,tag_locator,fixed,sealed,omission) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,NULLIF(?,''))
      ON CONFLICT(session_id) DO UPDATE SET (attempt,sequence,phase,generation,basis,interval_seek,slot,chain,pairs,pair_chain,tag_locator,fixed,sealed,omission)=
      (excluded.attempt,excluded.sequence,excluded.phase,excluded.generation,excluded.basis,excluded.interval_seek,excluded.slot,excluded.chain,excluded.pairs,
       excluded.pair_chain,excluded.tag_locator,excluded.fixed,excluded.sealed,excluded.omission)""",id,r.cursor.attempt,r.cursor.sequence,r.cursor.phase.toString,
      r.generation,r.basis,r.interval,r.content.next,r.content.digest,r.pairs.count,r.pairs.digest,r.tag,r.fixed,r.done,r.omission.fold("")(_.toString))==1,
      "internal","proof checkpoint write failed")
  }
}
