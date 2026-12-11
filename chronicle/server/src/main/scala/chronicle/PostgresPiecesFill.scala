package chronicle

import chronicle.api.Metadata
import java.sql.Connection
import java.util.UUID
import PiecesPreparationJournal.Key
import ponygirls.retrieval.RetrievalUnit

private[chronicle] final class PostgresPiecesFill(db: Database,session: UUID) extends PiecesFill.Lane {
  import PostgresPublicationPieces.uuid

  def read[A](work: PiecesFill.Entrance => A): A = db.searchUnits.readPiecesFill { (c,reader,pieces) =>
    val journal=new PostgresPiecesPreparation(c)
    work(PiecesFill.Entrance(live(c,false),reader,pieces,db.searchUnits.publicationProfile,
      journal.history,registeredSpace(c,_),dense(c,_),metadata(c,_)))
  }

  def unit[A](work: PiecesFill.Scope => A): A =
    db.searchUnits.writePublicationJoined((c,_,pieces,_) => writing(c,pieces)(work))

  def finish[A](work: PiecesFill.Scope => A): A =
    db.searchUnits.writeJoined((c,_,pieces,_) => writing(c,pieces)(work))

  private def writing[A](c: Connection,pieces: RetrievalUnit)(work: PiecesFill.Scope => A): A = {
    val reader=new PostgresPublicationPieces(c)
    reader.lockTables()
    val publication=live(c,true)
    val preparation=PiecesPreparation.Scope(reader,pieces,db.searchUnits.publicationProfile,db.profiles,
      new PostgresPiecesPreparation(c),() => publication.nonEmpty)
    work(PiecesFill.Scope(preparation,publication))
  }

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
      val current=try Sql.one(c,"SELECT published FROM ch_sources WHERE id=? AND owner=? AND NOT tombstone"+guard,session,who)(uuid(_,1)).flatten
        catch { case busy: java.sql.SQLException if lock && PostgresFailures.lockTimeout(busy) => PublicationPieces.stale() }
      current.map { generation =>
        Sql.one(c,s"""SELECT g.revision,g.profile,r.binding_id,NOT g.retired AND g.passage_format IN ${GenerationRows.formatsSql}
          FROM ch_generations g LEFT JOIN ch_revisions r ON r.session_id=g.session_id AND r.revision=g.revision
          WHERE g.session_id=? AND g.id=?""",session,generation) { r =>
          PiecesFill.Publication(who,generation,r.getInt(1),uuid(r,3),r.getString(2),r.getBoolean(4),target,policy)
        }.getOrElse(throw DomainError("internal","published generation is missing"))
      }
    }
  }

  private def registeredSpace(c: Connection,profile: String): Option[String] = Sql.one(c,s"""SELECT p.embedding_space,e.descriptor
    FROM ch_index_profiles p JOIN ch_embedding_spaces e ON e.id=p.embedding_space WHERE p.profile=? AND p.policy IN (${IndexProfiles.executablePolicies})""",profile) { r =>
    val id=r.getString(1)
    IndexProfiles.verifiedSpace(id,Sql.json(r,"descriptor"))
    id
  }

  private def dense(c: Connection,plan: PublicationPieces.Plan): Boolean = {
    val members=GenerationRows.members(GenerationRows.Kind.Piece)
    // Migration 028 left earlier ranking ordinals NULL. Normal append would silently replace these ties with slots.
    Sql.one(c,s"""SELECT count(*)=? AND coalesce(bool_and(ch.ordinal>=0 AND ch.ordinal<? AND s.ordinal IS NOT DISTINCT FROM ch.ordinal),true)
      FROM ($members) m JOIN ch_chunks ch ON ch.generation=m.origin AND ch.ordinal>=m.lo AND ch.ordinal<m.hi
      LEFT JOIN ch_search_chunks s ON s.id=ch.id AND s.generation=ch.generation""",plan.count,plan.count,plan.publication.generation)(_.getBoolean(1)).get
  }

  private def metadata(c: Connection,publication: PiecesFill.Publication): Metadata =
    Sql.one(c,"SELECT metadata FROM ch_revision_info WHERE session_id=? AND revision=?",session,publication.revision)(r =>
      Wire.decode(Metadata.codecJson,Sql.json(r,"metadata"))).getOrElse(throw DomainError("internal","missing published revision metadata"))

  def observe(key: Key,attempt: Int): PiecesSwitch.Observation = db.searchUnits.readPiecesFill { (c,_,pieces) =>
    val pointer=Sql.one(c,"SELECT published FROM ch_sources WHERE id=? AND NOT tombstone FOR SHARE NOWAIT",session)(uuid(_,1)).flatten
    PiecesSwitch.observation(key,attempt,new PostgresPiecesPreparation(c),None,pointer,pieces)
  }
}
