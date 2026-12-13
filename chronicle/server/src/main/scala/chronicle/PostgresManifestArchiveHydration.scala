package chronicle

import chronicle.api.*
import java.sql.Connection
import java.util.UUID
import ponygirls.retrieval.*
import ManifestArchiveInterfaces.*
import PostgresManifestArchiveSql.mismatch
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
  private val manifests=scala.collection.mutable.Map.empty[(ValueCorpus,UUID),Option[ManifestHead]]
  private def installed(corpus: ValueCorpus,source: UUID): Option[ManifestHead] = manifests.getOrElseUpdate(corpus -> source,
    guard.statement(port(corpus).manifestHead(source.toString)))

  def address(corpus: ValueCorpus,session: UUID,version: String,publication: Option[String],slot: Int,id: String): Address = {
    guard.check()
    Address(corpus,session,version,publication,lifetime(corpus,session),slot,id)
  }
  def bind(address: Address): Bound = boundAll(Vector(address))(address)

  /** Called after page selection. Only a distinct full address may reuse a previous binding. */
  def boundAll(requested: Vector[Address]): Map[Address,Bound] = {
    guard.check()
    val unique=requested.distinct
    val missing=unique.filterNot(prepared.contains)
    val publicationBindings=missing.filter(_.corpus==ValueCorpus.Publications).groupBy(_.session).valuesIterator
      .flatMap(as=>currentPieces(as).iterator.map((a,b)=>a->b._1)).toMap
    val headBindings=missing.iterator.filter(_.corpus==ValueCorpus.Heads).map(a=>a->head(a)).toMap
    prepared++=publicationBindings++headBindings
    unique.iterator.map(a=>a->prepared(a)).toMap
  }
  private def head(a: Address): Bound = {
    val source=headQuery(archive,reader,a.session,a.slot)
    val revision=guard.statement(Sql.one(c,source.sql,source.args*)(_.getInt(1))).getOrElse(mismatch())
    val proven=Address(ValueCorpus.Heads,a.session,revision.toString,None,lifetime(ValueCorpus.Heads,a.session),a.slot,a.slot.toString)
    ManifestArchiveRules.bind(a,Authority(proven,ContentView(revision,None),installed(ValueCorpus.Heads,a.session).map(_.pin),None,None,true))
  }
  private val authenticated=scala.collection.mutable.Map.empty[UUID,ManifestPublicationAuthority.Installed]
  def confirm(id: UUID,version: String,pin: Option[String]): ManifestPublicationAuthority.Installed = {
    val life=lifetime(ValueCorpus.Publications,id); val head=installed(ValueCorpus.Publications,id).getOrElse(mismatch())
    if(!life.live || version!=head.pin.version || !pin.contains(head.pin.id)) mismatch()
    authenticated.getOrElseUpdate(id,{
      val q=pinQuery(archive,reader,id,version,head.pin.id,life.epoch)
      guard.statement(Sql.one(c,q.sql,q.args*)(r=>ManifestPublicationAuthority.Installed(
        ContentView(r.getInt("revision"),Some(r.getObject("id",classOf[UUID]))),r.getInt("piece_count")))).getOrElse(
          guard.statement(PostgresManifestPublicationAuthority.restored(c,archive,reader,id,life,head,pieces)))
    })
  }
  private def currentPieces(addresses: Vector[Address]): Map[Address,(Bound,Located)] = {
    val first=addresses.head
    val binding=confirm(first.session,first.version,first.publication)
    val life=lifetime(ValueCorpus.Publications,first.session); val head=installed(ValueCorpus.Publications,first.session).getOrElse(mismatch())
    val current=head.pin
    if(addresses.exists(a=>a.corpus!=ValueCorpus.Publications || a.session!=first.session || a.incarnation!=life || a.slot<0 ||
      a.slot>=binding.count || a.version!=current.version || !a.publication.contains(current.id))) mismatch()
    val wanted=addresses.groupBy(_.slot)
    val query=slotQuery(binding.view.generationId.get,wanted.keysIterator.toVector.sorted)
    val found=guard.statement(Sql.rows(c,query.sql,query.args*) { r =>
      val id=r.getObject("id",classOf[UUID])
      val slot=r.getInt("slot")
      if(r.getLong("members")!=1 || id==null || wanted(slot).exists(_.id!=id.toString) || r.getObject("posting_id",classOf[UUID])==null) mismatch()
      val located=Located(id,r.getObject("origin",classOf[UUID]),
        Option(r.getObject("tie_ordinal",classOf[java.lang.Integer])).map(_.intValue),r.getBoolean("retired"))
      val view=ContentView(r.getInt("revision"),Some(r.getObject("serving_id",classOf[UUID])))
      if(view!=binding.view) mismatch()
      slot -> (located,view,current)
    }).toMap
    addresses.iterator.map { a =>
      val (slot,view,receipt)=found.getOrElse(a.slot,mismatch())
      val proven=Address(ValueCorpus.Publications,a.session,current.version,Some(current.id),life,a.slot,slot.id.toString)
      a -> (ManifestArchiveRules.bind(a,Authority(proven,view,Some(current),Some(receipt),slot.tie,true)) -> slot)
    }.toMap
  }
  def piece(ref: Bound): PieceRead = {
    guard.check()
    val (bound,slot)=currentPieces(Vector(ref.address))(ref.address)
    if(ref!=bound) mismatch()
    if(slot.retired) PieceRead.Retired(ref)
    else {
      val query=payloadQuery(slot.origin,ref.address.slot,slot.id,slot.tie)
      materialization.admit(guard.statement(ReadSources.sum(List(ReadSources.bytes(c,archive.infoQuery(ref.address.session,ref.view)),ReadSources.bytes(c,query)))))
      val payload=guard.statement(Sql.one(c,query.sql,query.args*)(r=>Wire.decode(Chunk.codecJson,Sql.json(r,"value")))).getOrElse(mismatch())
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
    s"""SELECT g.id,g.revision,g.retired,g.session_id,g.profile,g.lineage,g.lineage_version,
      receipt.version,receipt.installed_pin,receipt.piece_count FROM ch_sources s
      JOIN ch_generations g ON g.id=s.published AND g.session_id=s.id
      JOIN ch_revision_info i ON i.session_id=s.id AND i.revision=g.revision
      JOIN ch_revisions r ON r.session_id=s.id AND r.revision=g.revision
      JOIN LATERAL (SELECT p.version,p.installed_pin,p.piece_count FROM ch_pieces_preparation p WHERE p.session_id=s.id AND p.candidate=g.id
        AND p.revision=g.revision AND p.revision_binding=r.binding_id AND p.profile=g.profile AND p.owner=s.owner
        AND p.state='sealed' AND p.version=? AND p.installed_pin=? AND p.incarnation=?
        ORDER BY p.attempt DESC LIMIT 1) receipt ON true
      WHERE s.id=? AND ${archive.indexVisible} AND (g.retired OR g.passage_format IN ${GenerationRows.formatsSql})
      AND NOT EXISTS(SELECT 1 FROM ch_staged_generations st WHERE st.generation=g.id)""",
    List(version,pin,epoch,session,reader,reader,reader))
  def slotQuery(generation: UUID,slot: Int): Query = slotQuery(generation,Vector(slot))
  def slotQuery(generation: UUID,slots: Vector[Int]): Query = slotQuery(Query(
    "SELECT id,session_id,profile,lineage,lineage_version,revision,retired FROM ch_generations WHERE id=?",List(generation)),slots,receipt=false)
  // Scan lineage ranges once, intersecting with the sparse request before materializing any ranges. Do not discard
  // an invalid range or chunk before checking multiplicity. Scalar equalities expose both keys of ch_chunks_order.
  private def slotQuery(serving: Query,slots: Vector[Int],receipt: Boolean): Query = Query(
    s"""WITH serving AS MATERIALIZED(${serving.sql}), wanted AS MATERIALIZED(SELECT slot FROM unnest(?::int[]) w(slot)
        ${if(receipt) "WHERE slot < (SELECT piece_count FROM serving)" else ""}),
      coverage AS (SELECT range_agg(int8range(slot::bigint,slot::bigint+1)) AS slots FROM wanted),
      ranges AS MATERIALIZED(SELECT seg.origin,seg.lo,seg.hi FROM serving g CROSS JOIN coverage
        JOIN ch_lineage_segments seg ON seg.lineage=g.lineage AND seg.kind='${GenerationRows.Kind.Piece.sql}'
          AND seg.since<=g.lineage_version AND (seg.until IS NULL OR seg.until>g.lineage_version)
        WHERE g.lineage_version IS NOT NULL AND int8range(seg.lo,greatest(seg.lo,seg.hi)) && coverage.slots)
      SELECT ch.id,m.origin,posting.ordinal AS tie_ordinal,w.slot,posting.id AS posting_id,
        count(*) OVER(PARTITION BY w.slot) AS members,g.id AS serving_id,g.revision,g.retired
        ${if(receipt) ",g.version,g.installed_pin" else ""}
      FROM serving g CROSS JOIN wanted w
      CROSS JOIN LATERAL (
        SELECT g.id AS origin WHERE g.lineage_version IS NULL
        UNION ALL
        SELECT segment.origin FROM (SELECT seg.origin FROM ranges seg WHERE seg.lo<=w.slot AND seg.hi>w.slot LIMIT 2) segment
      ) m
      LEFT JOIN LATERAL (SELECT id FROM ch_chunks WHERE generation=m.origin AND ordinal=w.slot LIMIT 2) ch ON true
      LEFT JOIN LATERAL (SELECT o.id,o.revision FROM ch_generations o
        WHERE o.id=m.origin AND o.session_id=g.session_id AND o.profile=g.profile LIMIT 1) origin ON true
      LEFT JOIN LATERAL (SELECT p.id,p.ordinal FROM ch_search_chunks p WHERE p.id=ch.id AND p.generation=origin.id
        AND p.session_id=g.session_id AND p.profile=g.profile AND p.revision=origin.revision LIMIT 1) posting ON true""",
    serving.args:+slots.mkString("{",",","}"))

  def payloadQuery(origin: UUID,slot: Int,id: UUID): Query = Query(
    """SELECT ch.value,posting.ordinal AS tie_ordinal FROM ch_chunks ch
      JOIN ch_generations g ON g.id=ch.generation
      JOIN ch_search_chunks posting ON posting.id=ch.id AND posting.generation=g.id
        AND posting.session_id=g.session_id AND posting.profile=g.profile AND posting.revision=g.revision
      WHERE ch.generation=? AND ch.ordinal=? AND ch.id=?""",List(origin,slot,id))
  private def payloadQuery(origin: UUID,slot: Int,id: UUID,tie: Option[Int]): Query = {
    val base=payloadQuery(origin,slot,id)
    tie match {
      case Some(value) => Query(base.sql+" AND posting.ordinal=?",base.args:+value)
      case None => Query(base.sql+" AND posting.ordinal IS NULL",base.args)
    }
  }
}
