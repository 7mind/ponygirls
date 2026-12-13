package chronicle

import chronicle.api.Metadata
import java.sql.Connection
import java.util.UUID
import PiecesPreparationJournal.Key
import ponygirls.retrieval.RetrievalUnit

private[chronicle] final class PostgresPiecesFill(db: Database,session: UUID,afterPointerRead: Connection => Unit) extends PiecesFill.Lane {
  def this(db: Database,session: UUID) = this(db,session,_ => ())
  import PostgresPublicationPieces.uuid

  def read[A](work: PiecesFill.Entrance => A): A = db.searchUnits.readPiecesFill { (c,reader,pieces) =>
    work(entrance(c,reader,pieces))
  }

  private[chronicle] def entrance(c: Connection,reader: PublicationPieces,pieces: ponygirls.retrieval.RetrievalReads): PiecesFill.Entrance = {
    val journal=new PostgresPiecesPreparation(c)
    PiecesFill.Entrance(live(c,false),reader,pieces,db.searchUnits.publicationProfile,
      db.profiles,journal.history,metadata(c,_))
  }

  def unit[A](work: PiecesFill.Scope => A): A =
    db.searchUnits.writePublicationJoined((c,_,pieces,_) => writing(c,pieces,false)(work))

  def finish[A](work: PiecesFill.Scope => A): A =
    db.searchUnits.writeJoined((c,_,pieces,_) => writing(c,pieces,true)(work))

  private def writing[A](c: Connection,pieces: RetrievalUnit,installing: Boolean)(work: PiecesFill.Scope => A): A = {
    SearchFill.tightenRepairLock(c)
    val reader=new PostgresPublicationPieces(c)
    reader.lockTables()
    val publication=live(c,installing)
    publication.foreach { p =>
      // A short checkpoint's serialization, disjoint from all ordinary source/owner guards. In particular
      // the digest reads never take it; two fills may compute the same temporary preflight concurrently.
      if(!PostgresPiecesFill.tryCheckpoint(c,Key(session,p.generation)))
        throw busy(DomainError("conflict-with-writer","published pieces checkpoint is busy"))
    }
    val preparation=PiecesPreparation.Scope(reader,pieces,db.searchUnits.publicationProfile,db.profiles,
      new PostgresPiecesPreparation(c),() => publication.nonEmpty)
    work(PiecesFill.Scope(preparation,publication))
  }

  private def busy(cause: Throwable): StorageFailure = StorageFailure(StorageFailureClass.ConflictWithWriter,None,cause)

  private def pointer(c: Connection,owner: String,guard: String): Option[UUID] =
    Sql.one(c,"SELECT published FROM ch_sources WHERE id=? AND owner=? AND NOT tombstone"+guard,session,owner)(uuid(_,1)).flatten

  private def live(c: Connection,lock: Boolean): Option[PiecesFill.Publication] = {
    val owner=Sql.one(c,"SELECT owner FROM ch_sources WHERE id=? AND NOT tombstone AND published IS NOT NULL",session)(_.getString(1))
    owner.flatMap { who =>
      val target=if(lock) PostgresPiecesPreparation.target(c,who) else Sql.one(c,
        "SELECT t.profile,t.epoch FROM ch_users u LEFT JOIN ch_owner_targets t ON t.owner=u.id WHERE u.id=? AND u.enabled",who) { r =>
        val profile=Option(r.getString(1)).getOrElse(throw DomainError("internal","missing owner target profile"))
        OwnerTarget(profile,r.getLong(2))
      }
      val policy=if(lock) ChronicleIndexing.locked(c,db.indexingDefaultEnabled,who) else ChronicleIndexing.read(c,db.indexingDefaultEnabled,who)
      val guard=if(lock) " FOR NO KEY UPDATE NOWAIT" else ""
      val current=try pointer(c,who,guard) catch {
        case failure: java.sql.SQLException if lock && PostgresFailures.lockTimeout(failure) => throw busy(failure)
      }
      current.flatMap { generation =>
        if(!lock) afterPointerRead(c)
        val header=Sql.one(c,s"""SELECT g.revision,g.profile,r.binding_id,NOT g.retired AND g.passage_format IN ${GenerationRows.formatsSql}
          FROM ch_generations g LEFT JOIN ch_revisions r ON r.session_id=g.session_id AND r.revision=g.revision
          WHERE g.session_id=? AND g.id=?""",session,generation) { r =>
          PiecesFill.Publication(who,generation,r.getInt(1),uuid(r,3),r.getString(2),r.getBoolean(4),target,policy)
        }
        if(header.isEmpty && pointer(c,who,"").contains(generation)) throw DomainError("internal","published generation is missing")
        header
      }
    }
  }

  private def metadata(c: Connection,publication: PiecesFill.Publication): Metadata =
    Sql.one(c,"SELECT metadata FROM ch_revision_info WHERE session_id=? AND revision=?",session,publication.revision)(r =>
      Wire.decode(Metadata.codecJson,Sql.json(r,"metadata"))).getOrElse(throw DomainError("internal","missing published revision metadata"))

  def observe(key: Key,attempt: Int): PiecesFill.Observed = db.searchUnits.readPiecesFill { (c,_,pieces) =>
    val pointer=Sql.one(c,"SELECT published FROM ch_sources WHERE id=? AND NOT tombstone FOR SHARE NOWAIT",session)(uuid(_,1)).flatten
    val witness=PiecesSwitch.observation(key,attempt,new PostgresPiecesPreparation(c),None,pointer,pieces)
    PiecesFill.Observed(live(c,false),db.searchUnits.publicationProfile,witness)
  }
}

private[chronicle] object PostgresPiecesFill {
  def tryCheckpoint(c: Connection,key: PiecesPreparationJournal.Key): Boolean =
    Sql.one(c,"SELECT pg_try_advisory_xact_lock(hashtextextended(?,0))",
      s"chronicle-pieces-fill:${key.session}/${key.candidate}")(_.getBoolean(1)).get
}
