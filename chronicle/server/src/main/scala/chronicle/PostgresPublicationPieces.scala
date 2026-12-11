package chronicle

import chronicle.api.Chunk
import java.nio.ByteBuffer
import java.sql.{Connection,ResultSet}
import java.util.UUID

/** Each nonempty page uses two state probes bracketing one bounded data statement (and one form lookup for pieces).
  * There is one lock-order statement per reader. On READ COMMITTED the second probe refuses a page if the statement
  * between the probes could have seen another stage or parent; on REPEATABLE READ the probes see the same snapshot.
  */
private[chronicle] final class PostgresPublicationPieces(c: Connection) extends PublicationPieces {
  import PublicationPieces.*
  import PostgresPublicationPieces.*

  // As in PassageStorage.form, take these ahead of the registry; startup locks ch_chunks first.
  private lazy val tables: Unit = { Sql.exec(c,"LOCK TABLE ch_chunks,ch_search_chunks,ch_sources IN ACCESS SHARE MODE"); () }

  def lockTables(): Unit = tables

  private def state(target: Target): Snapshot = {
    tables
    target match {
      case Target.Candidate(claim) => current(Sql.one(c,s"""SELECT g.id,g.revision,g.profile,g.lineage,st.resume->>'lineageTags',
        (st.resume->>'pieces')::int AS pieces,s.published,l.parent,p.revision,p.lineage,p.lineage_version,pl.pieces,st.xmin::text,st.ctid::text
        FROM ch_staged_generations st JOIN ch_jobs j ON j.id=st.job_id JOIN ch_sources s ON s.id=j.session_id
        JOIN ch_generations g ON g.id=st.generation LEFT JOIN ch_generation_lineage l ON l.generation=g.id
        LEFT JOIN ch_generations p ON p.id=l.parent AND p.id=s.published AND NOT p.retired
        LEFT JOIN ch_generation_lineage pl ON pl.generation=p.id
        WHERE j.id=? AND j.session_id=? AND j.revision=? AND j.profile=? AND j.fence=? AND j.run_id=? AND j.indexing_epoch=?
          AND j.state='Running' AND j.lease_until>clock_timestamp() AND s.owner=? AND NOT s.tombstone
          AND NOT EXISTS(SELECT 1 FROM ch_generations newer WHERE newer.id=s.published AND newer.revision>g.revision)
          AND st.run_id=j.run_id AND st.run_id<>st.generation AND st.phase='Pieces' AND g.lineage_version IS NULL
          AND g.passage_format IN ${GenerationRows.formatsSql} AND NOT g.retired
          AND NOT coalesce((st.resume->>'invalid')::boolean,false) AND (st.resume->>'step')::int=(st.resume->>'steps')::int
          AND (l.parent IS NULL OR (pl.pieces IS NOT NULL AND p.lineage_version IS NOT NULL AND p.lineage=g.lineage))""",
        claim.jobId,claim.sessionId,claim.revision,claim.profile,claim.fence,claim.runId,claim.indexingEpoch,claim.owner) { r =>
        val parent=uuid(r,8).map(id => Identity(id,r.getInt(9),Some(SessionProjection.LineagePin(r.getObject(10,classOf[UUID]),r.getInt(11)))))
        val lineage=uuid(r,4).filter(_ => parent.nonEmpty || r.getBoolean(5)).map(id => SessionProjection.LineagePin(id,parent.fold(0)(_.lineage.get.version+1)))
        Snapshot(Identity(r.getObject(1,classOf[UUID]),r.getInt(2),lineage),r.getString(3),parent,number(r,6),number(r,12),uuid(r,7),Some(StagedWrite(r.getString(13),r.getString(14))))
      })
      case Target.Published(session,generation) => publishedState(session,generation)
      case Target.Fill(session,generation) => publishedState(session,generation)
      case Target.Verify(session,generation) => publishedState(session,generation)
    }
  }
  private def publishedState(session: UUID,generation: UUID): Snapshot = current(Sql.one(c,s"""SELECT g.revision,g.profile,g.lineage,g.lineage_version,l.pieces,
        p.id,p.revision,p.lineage,p.lineage_version,pl.pieces
        FROM ch_sources s JOIN ch_generations g ON g.id=s.published LEFT JOIN ch_generation_lineage l ON l.generation=g.id
        LEFT JOIN ch_generations p ON p.id=l.parent LEFT JOIN ch_generation_lineage pl ON pl.generation=p.id
        WHERE s.id=? AND s.published=? AND NOT s.tombstone AND NOT g.retired AND g.passage_format IN ${GenerationRows.formatsSql}""",session,generation) { r =>
        val lineage=number(r,4).map(version => SessionProjection.LineagePin(r.getObject(3,classOf[UUID]),version))
        val parent=uuid(r,6).map(id => Identity(id,r.getInt(7),Some(SessionProjection.LineagePin(r.getObject(8,classOf[UUID]),r.getInt(9)))))
        Snapshot(Identity(generation,r.getInt(1),lineage),r.getString(2),parent,number(r,5),number(r,10),Some(generation),None)
      })
  private def checked(plan: Plan): Snapshot = {
    val observed=state(plan.target)
    if(observed!=plan.state) stale()
    observed
  }
  def recheck(plan: Plan): Unit = { checked(plan); () }
  def plan(target: Target): Plan = {
    val snapshot=state(target); val publication=snapshot.publication
    if(target.isInstanceOf[Target.Verify]) {
      // Do not reject an initial hole before the verifier has a plan to seek it.
      val count=snapshot.count.getOrElse(Sql.one(c,"SELECT ordinal FROM ch_chunks WHERE generation=? AND ordinal>=0 ORDER BY ordinal DESC LIMIT 1",publication.generation)(r =>
        Math.toIntExact(Math.incrementExact(r.getLong(1)))).getOrElse(0))
      return Plan(target,publication,None,count,cover(count,Iterator.single((0L,count.toLong))),Basis(snapshot.pointer,None),snapshot)
    }
    if(target.isInstanceOf[Target.Fill]) {
      // A pre-lineage root has no count header. Seek to each end of its ordinal index; page validation
      // below detects holes and legacy null ranking ordinals without an aggregate over the root.
      val count=snapshot.count.getOrElse {
        val minimum=Sql.one(c,"SELECT ordinal FROM ch_chunks WHERE generation=? ORDER BY ordinal LIMIT 1",publication.generation)(_.getLong(1))
        if(minimum.exists(_!=0L)) throw new NotDense
        Sql.one(c,"SELECT ordinal FROM ch_chunks WHERE generation=? ORDER BY ordinal DESC LIMIT 1",publication.generation)(r =>
          Math.toIntExact(Math.incrementExact(r.getLong(1)))).getOrElse(0)
      }
      checkFillEnd(publication,count)
      return Plan(target,publication,None,count,cover(count,Iterator.single((0L,count.toLong))),Basis(snapshot.pointer,None),snapshot)
    }
    val count=snapshot.count.getOrElse(GenerationRows.pieceCount(c,publication.generation))
    val own=snapshot.parent match {
      case None => Iterator.single((0L,count.toLong))
      case Some(parent) if snapshot.staged.nonEmpty =>
        val Target.Candidate(claim)=target: @unchecked
        val cut=current(Sql.one(c,"SELECT cut FROM ch_generation_lineage WHERE generation=? AND cut IS NOT NULL",parent.generation)(r =>
          ProblemRows.Cut.decode(Sql.json(r,"cut"),target.session,claim.runId)))
        val windows=PublicationRules.rewriteWindows(cut)
        val written=if(windows.isEmpty) Set.empty[Long] else Sql.rows(c,"""SELECT o FROM unnest(?::bigint[]) o
          WHERE EXISTS(SELECT 1 FROM ch_chunks WHERE generation=? AND ordinal=o)""",windows.iterator.map(_._1).mkString("{",",","}"),publication.generation)(_.getLong(1)).toSet
        stagedOwn(cut,windows.filter((lo,_) => written(lo)).toList)
      case Some(_) =>
        val lineage=publication.lineage.get
        Sql.rows(c,"""SELECT lo,hi FROM ch_lineage_segments WHERE lineage=? AND origin=? AND kind='piece'
          AND since=? AND until IS NULL ORDER BY lo""",lineage.id,publication.generation,lineage.version)(r => (r.getLong(1),r.getLong(2))).iterator
    }
    val ranges=cover(count,own)
    validateRanges(ranges,snapshot.parentCount.getOrElse(0))
    if(snapshot.staged.nonEmpty) {
      // P2's resume count alone does not mean P3 committed. Only a count leaves SQL, never the pieces.
      val fresh=ranges.iterator.filter(_.kind==RangeKind.Fresh).map(_.count).sum
      val searched=Sql.one(c,"""SELECT count(*) FROM ch_chunks ch JOIN ch_search_chunks s ON s.id=ch.id
        WHERE ch.generation=? AND s.generation=ch.generation""",publication.generation)(_.getLong(1)).get
      if(searched!=fresh) stale()
    }
    val plan=Plan(target,publication,snapshot.parent,count,ranges,Basis(snapshot.pointer,snapshot.staged.map(_.journalIdentity)),snapshot)
    recheck(plan)
    plan
  }

  /** The current lineage's last interval runs to the open end. All earlier intervals end no later
    * than the count (the tail starts at or before it). At most two interval headers and one extra
    * chunk seek suffice even if a damaged generation claims too few slots. */
  private def checkFillEnd(publication: Identity,count: Int): Unit = {
    val tail=publication.lineage.filter(_.version>0) match {
      case None =>
        if(Sql.one(c,"SELECT 1 FROM ch_chunks WHERE generation=? AND ordinal<0 LIMIT 1",publication.generation)(_ => ()).nonEmpty) throw new NotDense
        publication.generation
      case Some(lineage) =>
        Sql.rows(c,"""SELECT lo_major,lo,hi_major,hi,origin FROM ch_lineage_segments WHERE lineage=? AND kind='piece'
          AND since IS NOT NULL AND until IS NULL AND (hi_major,hi)>(0,?::bigint) ORDER BY hi_major,hi LIMIT 2""",lineage.id,count)(r =>
          (r.getInt(1),r.getLong(2),r.getInt(3),r.getLong(4),r.getObject(5,classOf[UUID]))) match {
          case List((0,lo,GenerationRows.openMajor,GenerationRows.openEnd,origin)) if lo<=count => origin
          case _ => throw new NotDense
        }
    }
    if(Sql.one(c,"SELECT 1 FROM ch_chunks WHERE generation=? AND ordinal>=? LIMIT 1",tail,count)(_ => ()).nonEmpty) throw new NotDense
  }

  override def fillSegments(plan: Plan,after: Option[Long],limit: Int): Option[Vector[FillSegment]] = {
    checked(plan)
    plan.publication.lineage.map { lineage =>
      // A Fill targets only the current publication (the latest version). The open-segment index
      // gives a bounded seek, including the boundary lookahead, without walking retired intervals.
      val seek=after.fold("")(_ => " AND (hi_major,hi)>(0,?)")
      val args=List[Sql.Param](lineage.id)++after.toList++List(limit)
      val page=Sql.rows(c,s"""SELECT lo_major,lo,hi_major,hi,since,origin FROM ch_lineage_segments
        WHERE lineage=? AND kind='piece' AND since IS NOT NULL AND until IS NULL$seek
        ORDER BY hi_major,hi LIMIT ?""",args*) { r =>
        val (major,hi)=(r.getInt(3),r.getLong(4))
        if(r.getInt(1)!=0 || r.getInt(5)>lineage.version ||
          (lineage.version==0 && r.getObject(6,classOf[UUID])!=plan.publication.generation)) throw new NotDense
        val until=if(major==0) Some(hi)
          else if(major==GenerationRows.openMajor && hi==GenerationRows.openEnd) None else throw new NotDense
        FillSegment(r.getLong(2),until)
      }.toVector
      recheck(plan)
      page
    }
  }

  private var forms=Map.empty[String,Option[StoredVector]]
  private def form(snapshot: Snapshot): StoredVector = {
    val registered=forms.getOrElse(snapshot.profile,{
      val found=StoredVector.ofProfile(c,snapshot.profile)
      forms=forms.updated(snapshot.profile,found)
      found
    })
    registered.getOrElse {
      // As in PassageStorage, pre-registry publications stored their vectors on the piece rows.
      if(snapshot.staged.isEmpty) StoredVector.Piece else throw DomainError("internal","publication profile is not registered")
    }
  }
  def vectorForm(plan: Plan): ponygirls.retrieval.ManifestVectorForm = PublicationPieces.vectorForm(form(checked(plan)))

  def pieces(plan: Plan,first: Int,limit: Int,selection: Selection): Vector[Piece] = {
    plan.target match {
      case Target.Verify(session,generation) => return pieces(plan.copy(target=Target.Fill(session,generation)),first,limit,selection)
      case _ => ()
    }
    val end=until(first,limit,plan.count); val snapshot=checked(plan)
    val ranges=windows(plan,first,end,selection).toVector
    if(ranges.isEmpty) Vector.empty else {
      val stored=form(snapshot)
      val (bytes,refs)=stored match {
        case StoredVector.Piece => ("vector_send(ch.embedding)","")
        case text: StoredVector.Text => ("halfvec_send(v.embedding)",s"LEFT JOIN ${text.pieces} ref ON ref.chunk=ch.id LEFT JOIN ${text.vectors} v ON v.owner=ref.owner AND v.text_key=ref.text_key")
      }
      val publication=plan.publication
      val filling=plan.target.isInstanceOf[Target.Fill]
      val searchGeneration=if(filling) " AND s.generation=ch.generation" else ""
      val seekAll=filling && publication.lineage.exists(_.version>0)
      val inherited=publication.lineage.filter(_ => seekAll || ranges.exists(_.kind==RangeKind.Inherited)).map(_.id)
      val membership=inherited.fold("SELECT slots.o, ?::uuid AS origin FROM slots") { _ =>
        """SELECT slots.o, ?::uuid AS origin FROM slots WHERE slots.fresh UNION ALL
          SELECT slots.o,m.origin FROM slots CROSS JOIN LATERAL (SELECT origin,lo FROM ch_lineage_segments
            WHERE lineage=? AND kind='piece' AND since IS NOT NULL AND until IS NULL AND (hi_major,hi)>(0,slots.o)
            ORDER BY hi_major,hi LIMIT 1) m WHERE NOT slots.fresh AND m.lo<=slots.o"""
      }
      val args=List[Sql.Param](ranges.iterator.map(_.first).mkString("{",",","}"),ranges.iterator.map(_.end-1).mkString("{",",","}"),
        ranges.iterator.map(r => !seekAll && r.kind==RangeKind.Fresh).mkString("{",",","}"),publication.generation)++inherited
      // Two matches are sufficient to reject a logical slot. The ordinary candidate reader is unchanged.
      val chunks=if(filling) """JOIN LATERAL (SELECT id,generation,ordinal,value,embedding FROM ch_chunks
        WHERE generation=members.origin AND ordinal=members.o LIMIT 2) ch ON true"""
        else "JOIN ch_chunks ch ON ch.generation=members.origin AND ch.ordinal=members.o"
      val result=Sql.rows(c,s"""WITH slots AS MATERIALIZED(SELECT r.fresh, o FROM unnest(?::int[],?::int[],?::boolean[]) r(lo,hi,fresh)
        CROSS JOIN LATERAL generate_series(r.lo,r.hi) o), members AS MATERIALIZED($membership)
        SELECT members.o,ch.generation,ch.ordinal,s.ordinal,ch.value,$bytes FROM members
        $chunks
        LEFT JOIN ch_search_chunks s ON s.id=ch.id$searchGeneration $refs ORDER BY members.o""",args*) { r =>
        piece(r.getInt(1),r.getObject(2,classOf[UUID]),r.getInt(3),number(r,4),Wire.decode(Chunk.codecJson,Sql.json(r,"value")),vector(stored,r.getBytes(6)))
      }.toVector
      recheck(plan)
      val complete=result.iterator.map(_.slot).sameElements(ranges.iterator.flatMap(r => r.first until r.end))
      if(filling && (!complete || result.exists(p => !p.value.pin.rankingOrdinal.contains(p.slot)))) throw new NotDense
      Check(complete,"internal","publication page does not cover its logical slots")
      result
    }
  }

  def tags(plan: Plan,after: Option[String],limit: Int): TagPage = {
    tagLimit(limit)
    val snapshot=checked(plan); val publication=plan.publication
    val boundary=after.toList
    val lookahead=limit.toLong+1
    val cursor=if(after.isDefined) "AND tag>?" else ""
    val keys=publication.lineage match {
      case Some(lineage) if snapshot.staged.nonEmpty && plan.parent.nonEmpty =>
        // A key in the first lookahead keys of the union cannot rank later in either input. Bound both index walks
        // before merging, so even wholly overlapping deltas and removed tags cost only page-sized work.
        val args=List[Sql.Param](lineage.id)++boundary++List(lookahead,publication.generation)++boundary++List(lookahead,lookahead)
        Sql.rows(c,s"""WITH parent_page AS MATERIALIZED (
            SELECT tag,pieces FROM ch_lineage_tags WHERE lineage=? $cursor ORDER BY tag LIMIT ?),
          delta_page AS MATERIALIZED (
            SELECT tag,delta FROM ch_lineage_tag_deltas WHERE generation=? $cursor ORDER BY tag LIMIT ?)
          SELECT coalesce(p.tag,d.tag) AS tag,coalesce(p.pieces,0)+coalesce(d.delta,0)>0
          FROM parent_page p FULL JOIN delta_page d ON p.tag=d.tag ORDER BY tag LIMIT ?""",args*)(r => (r.getString(1),r.getBoolean(2)))
      case Some(lineage) => Sql.rows(c,s"SELECT tag FROM ch_lineage_tags WHERE lineage=? $cursor ORDER BY tag LIMIT ?",
        (List[Sql.Param](lineage.id)++boundary++List(lookahead))*)(r => (r.getString(1),true))
      case None => Sql.rows(c,s"SELECT tag FROM ch_generation_tags WHERE generation=? $cursor ORDER BY tag LIMIT ?",
        (List[Sql.Param](publication.generation)++boundary++List(lookahead))*)(r => (r.getString(1),true))
    }
    recheck(plan)
    tagPage(keys.toVector,limit)
  }
  def facts(plan: Plan): Facts = measure(this,plan)
}

private[chronicle] object PostgresPublicationPieces {
  import PublicationPieces.*
  // The staged tuple's MVCC write identity changes even if W invalidates and P2 restores the same resume JSON.
  final case class StagedWrite(xmin: String,ctid: String) {
    def journalIdentity: String = s"$xmin/$ctid"
  }
  final case class Witness(count: Int,lineageTags: Boolean)
  /** One tuple identity, pinned against P0, P2, W and the sweep. P3 and preparation did the coverage work. */
  def witness(c: Connection,claim: Claim,generation: UUID,parent: Option[PublicationParent],searched: StagedWrite): Witness = {
    val (count,tags,heldParent,lineage,parentLineage,parentVersion)=Sql.one(c,s"""SELECT (st.resume->>'pieces')::int,
      coalesce((st.resume->>'lineageTags')::boolean,false),l.parent,g.lineage,p.lineage,p.lineage_version
      FROM ch_staged_generations st JOIN ch_generations g ON g.id=st.generation
      LEFT JOIN ch_generation_lineage l ON l.generation=g.id LEFT JOIN ch_generations p ON p.id=l.parent AND NOT p.retired
      WHERE st.generation=? AND st.job_id=? AND st.run_id=? AND st.phase='Pieces'
        AND NOT coalesce((st.resume->>'invalid')::boolean,false) AND (st.resume->>'step')::int=(st.resume->>'steps')::int
        AND st.xmin::text=? AND st.ctid::text=? AND g.session_id=? AND g.revision=? AND g.profile=? AND g.lineage_version IS NULL
        AND NOT g.retired AND g.passage_format IN ${GenerationRows.formatsSql} FOR UPDATE OF st""",
      generation,claim.jobId,claim.runId,searched.xmin,searched.ctid,claim.sessionId,claim.revision,claim.profile) { r =>
      (number(r,1),r.getBoolean(2),uuid(r,3),uuid(r,4),uuid(r,5),number(r,6))
    }.getOrElse(PiecesSwitch.race("publication stage no longer has the searched write identity"))
    if(heldParent!=parent.map(_.generation) || parent.exists(p => !lineage.contains(p.lineage) || parentLineage!=lineage || !parentVersion.contains(p.version)))
      PiecesSwitch.race("publication parent changed after preparation")
    Witness(count.filter(_>=0).getOrElse(throw DomainError("internal","searched publication stage has no piece count")),tags)
  }
  // A published generation's pointer is its guard: the product never puts an old generation back in that pointer.
  final case class Snapshot(publication: Identity,profile: String,parent: Option[Identity],count: Option[Int],parentCount: Option[Int],
    pointer: Option[UUID],staged: Option[StagedWrite]) extends State
  def uuid(r: ResultSet,index: Int): Option[UUID] = Option(r.getObject(index,classOf[UUID]))
  def number(r: ResultSet,index: Int): Option[Int] = Option(r.getObject(index)).map(_ => Math.toIntExact(r.getLong(index)))
  def vector(form: StoredVector,bytes: Array[Byte]): VectorBits = Option(bytes).fold(VectorBits.Absent: VectorBits) { raw =>
    // pgvector's binary send format: two int16 header words (dimension and reserved), then the components in network order.
    val buffer=ByteBuffer.wrap(raw)
    val dimensions=buffer.getShort().toInt
    Check(buffer.getShort()==0 && dimensions>0,"internal","invalid stored vector header")
    form match {
      case StoredVector.Piece => VectorBits.Piece(Vector.fill(dimensions)(buffer.getInt()))
      case _: StoredVector.Text => VectorBits.Text(Vector.fill(dimensions)(buffer.getShort()))
    }
  }
}
