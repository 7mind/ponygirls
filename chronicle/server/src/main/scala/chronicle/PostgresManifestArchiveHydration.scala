package chronicle

import chronicle.api.*
import java.sql.Connection
import java.util.UUID
import ponygirls.retrieval.*
import ManifestArchiveInterfaces.*
import PostgresManifestArchiveSql.{mismatch,uuid}
import ReadSources.Query

private[chronicle] final class PostgresManifestArchiveHydration(c: Connection,archive: PostgresArchive,reader: String,
    guard: PostgresManifestArchiveRead.Guard,materialization: ReadMaterialization,pieces: RetrievalReads,heads: RetrievalReads,
    observer: PostgresManifestArchiveRead.Observer) extends Hydration {
  import PostgresManifestArchiveHydration.*
  private val prepared=scala.collection.mutable.Map.empty[Address,Bound]
  private def port(corpus: ValueCorpus): RetrievalReads = if(corpus==ValueCorpus.Heads) heads else pieces
  private val lives=scala.collection.mutable.Map.empty[(ValueCorpus,UUID),Incarnation]
  private def lifetime(corpus: ValueCorpus,source: UUID): Incarnation = lives.getOrElseUpdate(corpus -> source,
    guard.statement(port(corpus).incarnation(source.toString)))
  private val manifests=scala.collection.mutable.Map.empty[(ValueCorpus,UUID),Option[ManifestPin]]
  private def installed(corpus: ValueCorpus,source: UUID): Option[ManifestPin] = manifests.getOrElseUpdate(corpus -> source,
    guard.statement(port(corpus).manifestHead(source.toString)).map(_.pin))

  def selected(corpus: ValueCorpus,session: UUID,version: String,publication: Option[String],slot: Int,id: String): Bound = {
    guard.check()
    bind(Address(corpus,session,version,publication,lifetime(corpus,session),slot,id))
  }
  def bind(address: Address): Bound = {
    guard.check()
    prepared.getOrElseUpdate(address,if(address.corpus==ValueCorpus.Heads) head(address) else currentPiece(address)._1)
  }
  private def head(a: Address): Bound = {
    val source=headQuery(archive,reader,a.session,a.slot)
    val revision=guard.statement(Sql.one(c,source.sql,source.args*)(_.getInt(1))).getOrElse(mismatch())
    val proven=Address(ValueCorpus.Heads,a.session,revision.toString,None,lifetime(ValueCorpus.Heads,a.session),a.slot,a.slot.toString)
    ManifestArchiveRules.bind(a,Authority(proven,ContentView(revision,None),installed(ValueCorpus.Heads,a.session),None,None,true))
  }
  private def currentPiece(a: Address): (Bound,Located) = {
    if(a.corpus!=ValueCorpus.Publications || a.slot<0 || a.publication.isEmpty) mismatch()
    val pin=a.publication.getOrElse(mismatch())
    val source=pinQuery(archive,reader,a.session,a.version,pin,a.incarnation.epoch)
    val (view,retired,receipt)=guard.statement(Sql.one(c,source.sql,source.args*) { r =>
      (ContentView(r.getInt("revision"),Some(r.getObject("id",classOf[UUID]))),r.getBoolean("retired"),
        ManifestPin(r.getString("version"),r.getString("installed_pin")))
    }).getOrElse(mismatch())
    val generation=view.generationId.getOrElse(mismatch())
    val query=slotQuery(generation,a.slot)
    val records=guard.statement(Sql.rows(c,query.sql,query.args*) { r =>
      Located(r.getObject("id",classOf[UUID]),r.getObject("origin",classOf[UUID]),
        Option(r.getObject("tie_ordinal",classOf[java.lang.Integer])).map(_.intValue),retired)
    })
    val one=records match { case List(value) => value; case _ => mismatch() }
    val current=installed(ValueCorpus.Publications,a.session).getOrElse(mismatch())
    val proven=Address(ValueCorpus.Publications,a.session,current.version,Some(current.id),lifetime(ValueCorpus.Publications,a.session),a.slot,one.id.toString)
    ManifestArchiveRules.bind(a,Authority(proven,view,Some(current),Some(receipt),one.tie,true)) -> one
  }
  def piece(ref: Bound): PieceRead = {
    guard.check()
    val (bound,slot)=currentPiece(ref.address)
    if(ref!=bound) mismatch()
    if(slot.retired) PieceRead.Retired(ref)
    else {
      val query=payloadQuery(slot.origin,ref.address.slot,slot.id)
      materialization.admit(guard.statement(ReadSources.sum(List(ReadSources.bytes(c,archive.infoQuery(ref.address.session,ref.view)),ReadSources.bytes(c,query)))))
      val payload=guard.statement(Sql.one(c,query.sql,query.args*) { r =>
        val tie=Option(r.getObject("tie_ordinal",classOf[java.lang.Integer])).map(_.intValue)
        if(tie!=bound.tieOrdinal) mismatch()
        Wire.decode(Chunk.codecJson,Sql.json(r,"value"))
      }).getOrElse(mismatch())
      if(payload.id!=slot.id || payload.sessionId!=ref.address.session) mismatch()
      observer.fetched(payload.id)
      PieceRead.Available(payload)
    }
  }
}

private[chronicle] object PostgresManifestArchiveHydration {
  private case class Located(id: UUID,origin: UUID,tie: Option[Int],retired: Boolean)
  // ArchiveProjection.metadataValues assigns dense slots: four required values, the present
  // optional fields, then each tag. Decide existence in SQL without delivering any of those values.
  def headQuery(archive: PostgresArchive,reader: String,session: UUID,slot: Int): Query = Query(
    s"""SELECT s.revision FROM ch_sources s JOIN ch_revision_info i ON i.session_id=s.id AND i.revision=s.revision
      WHERE s.id=? AND ${archive.indexVisible}
        AND ? BETWEEN 0 AND 3+num_nonnulls(i.metadata->>'project',i.metadata->>'workdir',i.metadata->>'gitRemote',
          i.metadata->>'gitBranch',i.metadata->>'gitCommit',i.metadata->>'model')+jsonb_array_length(i.metadata->'tags')""",
    List(session,reader,reader,reader,slot))
  def pinQuery(archive: PostgresArchive,reader: String,session: UUID,version: String,pin: String,epoch: Long): Query = Query(
    s"""SELECT g.id,g.revision,g.retired,receipt.version,receipt.installed_pin FROM ch_sources s
      JOIN ch_generations g ON g.id=s.published AND g.session_id=s.id
      JOIN ch_revision_info i ON i.session_id=s.id AND i.revision=g.revision
      JOIN LATERAL (SELECT p.version,p.installed_pin FROM ch_pieces_preparation p WHERE p.session_id=s.id AND p.candidate=g.id
        AND p.revision=g.revision AND p.owner=s.owner AND p.version=? AND p.installed_pin=? AND p.incarnation=?
        ORDER BY p.attempt DESC LIMIT 1) receipt ON true
      WHERE s.id=? AND ${archive.indexVisible} AND (g.retired OR g.passage_format IN ${GenerationRows.formatsSql})
      AND NOT EXISTS(SELECT 1 FROM ch_staged_generations st WHERE st.generation=g.id)""",
    List(version,pin,epoch,session,reader,reader,reader))
  def slotQuery(generation: UUID,slot: Int): Query = Query(
    s"""SELECT ch.id,m.origin,posting.ordinal AS tie_ordinal FROM (${GenerationRows.members(GenerationRows.Kind.Piece)}) m
      JOIN ch_chunks ch ON ch.generation=m.origin AND ch.ordinal>=m.lo AND ch.ordinal<m.hi
      LEFT JOIN ch_search_chunks posting ON posting.id=ch.id AND posting.generation=ch.generation
      WHERE ch.ordinal=? LIMIT 2""",List(generation,slot))
  def payloadQuery(origin: UUID,slot: Int,id: UUID): Query = Query(
    """SELECT ch.value,posting.ordinal AS tie_ordinal FROM ch_chunks ch
      LEFT JOIN ch_search_chunks posting ON posting.id=ch.id AND posting.generation=ch.generation
      WHERE ch.generation=? AND ch.ordinal=? AND ch.id=?""",List(origin,slot,id))
}
