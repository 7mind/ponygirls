package chronicle

import chronicle.api.*
import java.sql.Connection
import java.time.Clock
import java.util.UUID
import ponygirls.retrieval.{ManifestHead,RetrievalError,RetrievalReads}
import ponygirls.retrieval.postgres.ManifestAnnIndex

private[chronicle] final class PostgresManifestSearch(archive: PostgresArchive,settings: SearchDoor.SharedIndex,clock: Clock)
    extends ManifestSearch(settings.within,clock) {
  import ManifestSearch.*
  private val db=archive.db
  private val deployment=db.profiles.preferred

  protected def joined[A](budget: ReadBudget)(work: Snapshot => A): A =
    db.searchUnits.readSearchJoined(settings.scan)((c,_,pieces,_) => work(new Reading(c,pieces,budget)))

  private final class Reading(c: Connection,val pieces: RetrievalReads,budget: ReadBudget) extends Snapshot {
    private val materialization=ReadMaterialization(budget)
    private val original=budget match {
      case ReadBudget.Unrestricted => None
      case _: ReadBudget.Admitted => Sql.one(c,"SHOW statement_timeout")(_.getString(1))
    }
    materialization.begin(c)
    override def index[A](read: RetrievalReads => A): A = {
      original.foreach(value => Sql.exec(c,"SELECT set_config('statement_timeout',?,true)",value))
      val result=try read(pieces) catch {
        // The adapter uses config for index readiness as well as unrelated invariants. Translate only readiness.
        case error: RetrievalError if error.getCause.isInstanceOf[ManifestAnnIndex.NotReady] =>
          val refused=DomainError("unavailable","semantic vector index unavailable")
          refused.initCause(error.getCause)
          throw refused
      }
      materialization.begin(c)
      result
    }
    def resolve(reader: String,asked: SessionScope): Set[UUID] = {
      val byId=if(asked.sessionIds.isEmpty) Nil else Sql.rows(c,
        s"SELECT s.id FROM ch_sources s WHERE s.id=ANY(?::uuid[]) AND ${archive.visible} LIMIT ${SessionScopePolicy.resolutionRows}",
        asked.sessionIds.distinct.mkString("{",",","}"),reader,reader,reader)(_.getObject(1,classOf[UUID]))
      val names=ProducerSessionRows.named(c,archive.visible,reader,asked.producerSessionIds.distinct,SessionScopePolicy.bounded)
      byId.toSet++names.valuesIterator.flatten.map(_.id)
    }
    def semantic(reader: String): (StoredVector,Int) =
      (IndexProfiles.semantic(c,reader,archive,deployment,materialization),deployment.embedding.dimensions)
    def progress(reader: String): EmbeddingProgress = {
      OwnerTargets.enabled(c,reader,false)
      IndexProfiles.visible(c,reader,archive,deployment).progress
    }
    def requireCurrent(reader: String): Unit = PassageStorage.requireCurrentPublications(c,archive.indexVisible,reader)

    private val held=scala.collection.mutable.Map.empty[UUID,ManifestPublicationAuthority.Installed]
    private def member(binding: ManifestPublicationAuthority.Installed,slot: Int,chunk: UUID): Unit = {
      if(slot<0 || slot>=binding.count) mismatch()
      val q=PostgresManifestArchiveHydration.slotQuery(binding.view.generationId.get,slot)
      val rows=Sql.rows(c,q.sql,q.args*)(r => r.getObject("id",classOf[UUID])==chunk && r.getLong("members")==1L &&
        r.getObject("posting_id",classOf[UUID])==chunk)
      if(rows!=List(true)) mismatch()
    }
    def bind(reader: String,session: UUID,chunk: UUID,slot: Int,head: ManifestHead,score: Double): Ref = {
      val view=Sql.one(c,s"""SELECT g.id,g.revision FROM ch_sources s JOIN ch_generations g ON g.id=s.published AND g.session_id=s.id
        WHERE s.id=? AND ${archive.indexVisible}
        AND EXISTS(SELECT 1 FROM ch_pieces_preparation p WHERE p.session_id=s.id AND p.candidate=g.id
          AND p.revision=g.revision AND p.owner=s.owner AND p.version=? AND p.installed_pin=?)""",
        session,reader,reader,reader,head.pin.version,head.pin.id)(r=>ContentView(r.getInt(2),Some(r.getObject(1,classOf[UUID])))).getOrElse {
          val binding=PostgresManifestPublicationAuthority.restored(c,archive,reader,session,pieces.incarnation(session.toString),head,pieces)
          member(binding,slot,chunk); held(session)=binding; binding.view
        }
      Ref(session,view,chunk,slot,score)
    }
    def checkView(reader: String,ref: Ref): Unit = {
      try archive.selectView(c,reader,ref.session,Some(ref.view),materialization)
      catch { case e: DomainError if e.code=="not-found" || e.code=="indexed-view-disabled" => mismatch() }
      held.get(ref.session) match {
        case Some(binding) => member(binding,ref.slot,ref.chunk)
        case None => ordinaryMember(ref)
      }
    }
    private def ordinaryMember(ref: Ref): Unit = {
      val slots=GenerationRows.members(GenerationRows.Kind.Piece)
      val found=Sql.rows(c,s"""SELECT ch.id FROM ($slots) m JOIN ch_chunks ch ON ch.generation=m.origin
        AND ch.ordinal>=m.lo AND ch.ordinal<m.hi WHERE ch.ordinal=? LIMIT 2""",
        ref.view.generationId.get,ref.slot)(_.getObject(1,classOf[UUID]))
      if(found!=List(ref.chunk)) mismatch()
    }
    private def chunks(refs: List[Ref]): ReadSources.Query =
      ReadSources.Query("SELECT id,value FROM ch_chunks WHERE id IN ("+refs.map(_ => "?").mkString(",")+")",refs.map(_.chunk))
    def payloadBytes(reader: String,refs: List[Ref]): Long = ReadSources.sum(refs.map(ref => ReadSources.bytes(c,archive.infoQuery(ref.session,ref.view)))++
      (if(refs.isEmpty) Nil else List(ReadSources.bytes(c,chunks(refs)))))
    def fetch(reader: String,refs: List[Ref]): List[SearchHit] = if(refs.isEmpty) Nil else {
      val query=chunks(refs)
      val stored=Sql.rows(c,query.sql,query.args*)(row => row.getObject("id",classOf[UUID])->Wire.decode(Chunk.codecJson,Sql.json(row,"value"))).toMap
      refs.map { ref =>
        val chunk=stored.getOrElse(ref.chunk,mismatch())
        if(chunk.id!=ref.chunk || chunk.sessionId!=ref.session) mismatch()
        SearchHit(archive.infoForView(c,ref.session,ref.view),List(chunk.copy(score=ref.score)),ref.score)
      }
    }
  }
}
