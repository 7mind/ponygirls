package chronicle

import java.sql.Connection
import java.util.UUID
import chronicle.api.{Chunk,Metadata,PassageFormat}
import ponygirls.retrieval.*
import ponygirls.retrieval.lexical.LexicalRule
import HeldPiecesProof.*
import HeldPiecesWork.*

private[chronicle] final class PostgresHeldPiecesProof(db: Database,forwardAdmission: Boolean = false) extends Store {
  def producer: HeldPiecesProof = new HeldPiecesProducer(this)
  def unit[A](session: UUID,writing: Boolean)(work: View => A): A = db.searchUnits.writeJoined { (c,_,pieces,_) =>
    val journal=new PostgresHeldPiecesJournal(c,session)
    new PostgresPublicationPieces(c).lockTables()
    journal.lock()
    scoped(new ReadingUnit(c,session,pieces,journal,writing),writing)(work)
  }
  /** Already on a caller's joined unit, with the held table prelude and Chronicle authority taken before
    * any retrieval mutation. The borrow and E13 probe evaluate against this very connection and index. */
  def withJoinedSeal[A](c: Connection,index: RetrievalReads,expected: Seal)(work: HeldPiecesProof.Reading => A): A = {
    Check(!c.getAutoCommit && c.getTransactionIsolation==Connection.TRANSACTION_READ_COMMITTED,"invalid","held import needs a live joined transaction")
    val id=expected.binding.source.session; val journal=new PostgresHeldPiecesJournal(c,id)
    journal.lock()
    scoped(new ReadingUnit(c,id,index,journal,false),false)(v => new HeldPiecesProducer(this).borrow(v,expected)(work))
  }
  /** The preparation lane owns the Chronicle and proof locks and the retrieval unit already. */
  private[chronicle] def joinedRestoreView[A](c: Connection,id: UUID,index: RetrievalReads,journal: PostgresHeldPiecesJournal,writing: Boolean)(work: View => A): A =
    scoped(new ReadingUnit(c,id,index,journal,writing),writing)(work)
  private[chronicle] def joinedVerifyView[A](c: Connection,id: UUID,index: RetrievalReads)(work: View => A): A =
    scoped(new ReadingUnit(c,id,index,new PostgresHeldPiecesJournal(c,id),false,true),false)(work)

  /** Later callers take the Chronicle locks before obtaining retrieval guards. This view never asks for
    * a source row lock or invokes a retrieval mutation. The journal and all reads use the caller's connection. */
  private final class ReadingUnit(c: Connection,id: UUID,index: RetrievalReads,journal: PostgresHeldPiecesJournal,writing: Boolean,verifying: Boolean = false) extends View {
    import PostgresPublicationPieces.{uuid,number}
    def checkpoint()=journal.get()
    def erase(): Unit = { require(writing); journal.erase() }
    def save(row: Row): Unit = { require(writing); journal.put(row) }
    private val deployed=db.profiles.preferred
    def subject(): Subject = Sql.one(c,s"""SELECT s.owner,s.published,g.id,g.revision,g.profile,(NOT g.retired AND g.passage_format IN ${GenerationRows.formatsSql}),
      g.lineage,g.lineage_version,gl.pieces,p.policy,p.embedding_space,p.descriptor AS annotation,e.descriptor AS space,e.vector_form,
      r.binding_id,birth.binding_id,u.enabled,t.profile,t.epoch,i.metadata,
      ${ChronicleIndexing.allowsOwnerSql(db.indexingDefaultEnabled,"s.owner")},${ChronicleIndexing.epochOwnerSql("s.owner")},
      concat_ws('/',pg_relation_filenode('ch_lineage_segments'::regclass),pg_relation_filenode('ch_lineage_tags'::regclass),pg_relation_filenode('ch_generation_tags'::regclass),pg_relation_filenode('ch_search_chunks'::regclass)),g.passage_format,gl.parent,pg.id
      FROM ch_sources s LEFT JOIN ch_generations g ON g.id=s.published AND g.session_id=s.id
      LEFT JOIN ch_generation_lineage gl ON gl.generation=g.id
      LEFT JOIN ch_generations pg ON pg.id=gl.parent AND pg.session_id=g.session_id AND pg.profile=g.profile AND NOT pg.retired
        AND pg.lineage=g.lineage AND pg.lineage_version=g.lineage_version-1
      LEFT JOIN ch_revisions r ON r.session_id=s.id AND r.revision=g.revision
      LEFT JOIN ch_revisions birth ON birth.session_id=s.id AND birth.revision=1
      LEFT JOIN ch_revision_info i ON i.session_id=s.id AND i.revision=g.revision
      LEFT JOIN ch_users u ON u.id=s.owner LEFT JOIN ch_owner_targets t ON t.owner=s.owner
      LEFT JOIN ch_index_profiles p ON p.profile=g.profile LEFT JOIN ch_embedding_spaces e ON e.id=p.embedding_space
      WHERE s.id=? AND NOT s.tombstone AND s.published IS NOT NULL""",id) { r =>
      val generation=r.getObject(2,classOf[UUID])
      try {
        requireFact(uuid(r,3).nonEmpty,Reason.Lineage)
        requireFact(r.getString("space")!=null && r.getString("annotation")!=null,Reason.Profile)
        val registered=profile(r.getString(5),r.getString(11),Sql.json(r,"space"),r.getString(10),Sql.json(r,"annotation"))
        if(!verifying && registered.embedding.id==deployed.embedding.id) Subject.SameSpace else {
          requireFact(r.getBoolean(6),Reason.Form)
          val form=r.getString(14) match {
            case StoredVector.Piece.form => ManifestVectorForm.Float32
            case StoredVector.Text.form => ManifestVectorForm.Float16
            case _ => throw new Invalid(Reason.Form)
          }
          val line=uuid(r,7); val version=number(r,8); val storedCount=Option(r.getObject(9)).map(_ => r.getLong(9))
          val parent=uuid(r,25)
          // A pre-lineage writer can finish a staged root without activating it. Only a version
          // selects lineage membership/tags; the unactivated root names either itself or no lineage.
          version match {
            case None => requireFact(line.forall(_==generation) && parent.isEmpty && r.getString(24)==PassageFormat.ContextAwareProblems.toString,Reason.Lineage)
            case Some(0) => requireFact(line.contains(generation) && storedCount.nonEmpty && parent.isEmpty,Reason.Lineage)
            case Some(v) => requireFact(v>0 && line.nonEmpty && storedCount.nonEmpty && parent.nonEmpty && parent==uuid(r,26),Reason.Lineage)
          }
          val count=storedCount.getOrElse(Sql.one(c,"SELECT ordinal FROM ch_chunks WHERE generation=? ORDER BY ordinal DESC LIMIT 1",generation)(_.getLong(1)+1).getOrElse(0L))
          requireFact(count>=0 && count<=RetrievalUnit.MaxManifestPieces,Reason.Count)
          requireFact(uuid(r,15).nonEmpty && uuid(r,16).nonEmpty && r.getString("metadata")!=null,Reason.Revision)
          val source=Source(id,uuid(r,16).get,r.getString(1),generation,r.getInt(4),uuid(r,15).get,line.zip(version).map(SessionProjection.LineagePin.apply))
          val target=Option(r.getString(18)).map(OwnerTarget(_,r.getLong(19)))
          requireFact(!r.getBoolean(17) || target.nonEmpty,Reason.Profile)
          val fence=Fence(r.getBoolean(17),target,ChronicleIndexing.Eligibility(r.getBoolean(21),r.getLong(22)),deployed.profile,
            index.incarnation(id.toString),index.manifestHead(id.toString))
          val metadata=Metadata.codecJson.decode(Wire.ctx,Sql.json(r,"metadata")).fold(_ => throw new Invalid(Reason.Attributes),identity)
          // A child checkpoint from the own-postings-only walk did not prove inherited admissions.
          val inventory=if(version.exists(_>0)) {
            // Never resume an inherited prefix proved only in the reverse direction. A verifier
            // observes the checkpoint's actual rule; it does not confer the stronger rule on it.
            val checked=forwardAdmission || (verifying && journal.get().exists(_.basis.endsWith(HeldRestorePreparation.ForwardBasis)))
            "/inherited-postings"+(if(checked) HeldRestorePreparation.ForwardBasis else "")
          } else ""
          Subject.Ready(Binding(source,registered,form,LexicalRule.id,count.toInt,fence),fixed(source,metadata),
            s"${r.getString(23)}/${line.fold("")(_.toString)}/${parent.fold("")(_.toString)}$inventory")
        }
      } catch { case e: Invalid => Subject.Bad(generation,e.reason) }
    }.getOrElse(Subject.Absent)

    private def tail(origin: UUID,count: Int): Unit = requireFact(Sql.one(c,
      "SELECT 1 FROM ch_chunks WHERE generation=? AND ordinal>=? LIMIT 1",origin,count)(_ => ()).isEmpty,Reason.Coverage)
    private val segmentsStart=1L<<33
    // Above both the versioned segment cursor and the packed flat passage cursor (at most
    // MaxManifestPieces passages). The remaining heap-block count decreases even if other sessions grow.
    private val postingsStart=1L<<60
    def intervals(b: Binding,after: Long,limit: Int): Option[Long] =
      if(after>=postingsStart) admittedPostings(b,after-postingsStart,limit)
      else membership(b,after,limit).orElse(Some(postingsStart))

    private def selectedAt(slot: String) = s"""coalesce((SELECT m.origin=s.generation AND m.lo<=$slot FROM ch_lineage_segments m
            WHERE m.lineage=? AND m.kind='piece' AND m.since IS NOT NULL AND m.until IS NULL
            AND (m.hi_major,m.hi)>(0,$slot) ORDER BY m.hi_major,m.hi LIMIT 1),false)"""

    /** Check every posting GenerationRows.piece admits against actual storage membership. The
      * preceding membership walk proved disjoint current intervals, including the open end, and ruled
      * out a closed interval with a future end. Thus the first open upper bound past an ordinal is
      * the only possible governing interval, even when its origin is a grandparent.
      * ch_search_session can exhaust a short session; it has no second seek column. Otherwise inspect
      * bounded heap ranges by TID before filtering: this can visit unrelated sessions, but never sorts or
      * materializes an entire source. The layout fence includes this relation's physical identity. */
    private def admittedPostings(b: Binding,remaining: Long,limit: Int): Option[Long] = {
      val g=b.source.generation
      val (rankColumn,admitted,invalid,params)=b.source.lineage.filter(_.version>0) match {
        case None => ("","s.generation=?","ch.generation IS DISTINCT FROM ? OR ch.ordinal<0 OR ch.ordinal>=?",List[Sql.Param](g,g,b.count))
        case Some(pin) =>
          // Search admits own postings even with a NULL tie, inherited ones by the posting's tie.
          // Independently, the ID's *chunk* must occupy a selected slot of its own labelled origin.
          (",ordinal",s"(CASE WHEN s.generation=? THEN true ELSE ${selectedAt("s.ordinal")} END)",
            s"ch.generation IS DISTINCT FROM s.generation OR ch.ordinal<0 OR ch.ordinal>=? OR NOT ${selectedAt("ch.ordinal")}",
            List[Sql.Param](g,pin.id,b.count,pin.id))
      }
      def examine(seek: String,args: List[Sql.Param]): Int = {
        val (read,bad)=Sql.one(c,s"""WITH batch AS MATERIALIZED(SELECT id,session_id,generation$rankColumn FROM ch_search_chunks $seek)
          SELECT (SELECT count(*) FROM batch),EXISTS(SELECT 1 FROM batch s LEFT JOIN LATERAL
            (SELECT generation,ordinal FROM ch_chunks WHERE id=s.id LIMIT 1) ch ON true
            WHERE s.session_id=? AND $admitted AND
            ($invalid))""",(args++List[Sql.Param](id)++params)*)(r => (r.getInt(1),r.getBoolean(2))).get
        requireFact(!bad,Reason.Posting); read
      }
      if(remaining==0L) {
        if(examine("WHERE session_id=? LIMIT ?",List(id,limit+1))<=limit) None
        else {
          val blocks=Sql.one(c,"SELECT pg_relation_size('ch_search_chunks'::regclass)/current_setting('block_size')::bigint")(_.getLong(1)).get
          Option.when(blocks>0)(postingsStart+blocks)
        }
      } else {
        val from=(remaining-limit).max(0L)
        examine("WHERE ctid>=?::tid AND ctid<?::tid",List(s"($from,0)",s"($remaining,0)"))
        Option.when(from>0)(postingsStart+from)
      }
    }
    private def membership(b: Binding,after: Long,limit: Int): Option[Long] = b.source.lineage match {
      case None =>
        // The last physical ordinal is an endpoint, not independent evidence of the original count:
        // losing just the last chunk would otherwise prove a shorter flat root. The root's passage headers
        // supply that independent count. Pack two bounded integers, never a body, in this phase's cursor.
        val generation=b.source.generation
        val first=(after>>>32).toInt; var sum=after & 0xffffffffL
        val total=Sql.one(c,"SELECT passage_count FROM ch_generations WHERE id=?",generation)(_.getLong(1)).getOrElse(PublicationPieces.stale())
        requireFact(total>=0 && total<=b.count,Reason.Coverage)
        if(first==0) {
          requireFact(Sql.one(c,"SELECT 1 FROM ch_chunks WHERE generation=? AND ordinal<0 LIMIT 1",generation)(_ => ()).isEmpty,Reason.Coverage)
          tail(generation,b.count)
        }
        val page=Sql.rows(c,"SELECT ordinal,value->>'pieceCount' FROM ch_problem_passages WHERE generation=? AND ordinal>=? ORDER BY ordinal LIMIT ?",
          generation,first,limit+1)(r => (r.getInt(1),Option(r.getString(2)).flatMap(_.toLongOption)))
        page.take(limit).zipWithIndex.foreach { case ((ordinal,n),i) =>
          requireFact(ordinal==first+i && n.exists(v => v>0 && v<=b.count-sum),Reason.Coverage); sum+=n.get
        }
        val next=first+page.size.min(limit)
        if(page.size<=limit) { requireFact(next==total && sum==b.count,Reason.Coverage); None }
        else { requireFact(next<total,Reason.Coverage); Some((next.toLong<<32) | sum) }
      case Some(pin) if after<=0 =>
        // The open-segment index cannot detect a closed interval with a future end. For short lineages
        // inspect the bounded probe directly. For a long history walk heap block ranges, not an unbounded
        // sort or aggregate. A physical rewrite changes the layout stamp and invalidates the cursor.
        val bad="(until>? OR since>? OR (since IS NULL AND until IS NOT NULL))"
        val small=if(after!=0) None else {
          val probe=Sql.rows(c,s"SELECT kind='piece' AND $bad FROM ch_lineage_segments WHERE lineage=? LIMIT ?",pin.version,pin.version,pin.id,limit+1)(_.getBoolean(1))
          requireFact(!probe.contains(true),Reason.Lineage); Option.when(probe.size<=limit)(1L)
        }
        small.orElse {
          val block= -after; val end=block+limit
          val blocks=Sql.one(c,"SELECT pg_relation_size('ch_lineage_segments'::regclass)/current_setting('block_size')::bigint")(_.getLong(1)).get
          requireFact(Sql.one(c,s"SELECT 1 FROM ch_lineage_segments WHERE ctid>=?::tid AND ctid<?::tid AND lineage=? AND kind='piece' AND $bad LIMIT 1",
            s"($block,0)",s"($end,0)",pin.id,pin.version,pin.version)(_ => ()).isEmpty,Reason.Lineage)
          Some(if(end>=blocks) 1L else -end)
        }
      case Some(pin) if after<segmentsStart =>
        val first=after-1; val last=(first+limit-1).min(pin.version.toLong)
        val broken=Sql.one(c,"""SELECT 1 FROM generate_series(?::int,?::int) v LEFT JOIN ch_generations g ON g.lineage=? AND g.lineage_version=v
          LEFT JOIN ch_generation_lineage l ON l.generation=g.id LEFT JOIN ch_generations p ON p.id=l.parent
          WHERE g.session_id IS DISTINCT FROM ? OR g.profile IS DISTINCT FROM ? OR l.generation IS NULL OR g.retired
          OR (v=0 AND (g.id<>g.lineage OR l.parent IS NOT NULL)) OR (v>0 AND (p.lineage IS DISTINCT FROM g.lineage OR p.lineage_version IS DISTINCT FROM v-1))
          OR (v=? AND g.id<>?) LIMIT 1""",first.toInt,last.toInt,pin.id,id,b.profile.profile,pin.version,b.source.generation)(_ => ())
        requireFact(broken.isEmpty,Reason.Lineage)
        requireFact(Sql.one(c,"SELECT 1 FROM ch_generations WHERE lineage=? AND lineage_version>? LIMIT 1",pin.id,pin.version)(_ => ()).isEmpty,Reason.Lineage)
        Some(if(last==pin.version) segmentsStart else last+2)
      case Some(pin) =>
        val at=after-segmentsStart
        val seek=if(at==0) "" else " AND (s.hi_major,s.hi)>(0,?)"
        val args=List[Sql.Param](pin.id)++Option.when(at!=0)(at)++List(limit+1)
        val page=Sql.rows(c,s"""SELECT s.lo_major,s.lo,s.hi_major,s.hi,s.origin,s.since,g.session_id,g.profile,g.lineage,g.lineage_version
          FROM ch_lineage_segments s LEFT JOIN ch_generations g ON g.id=s.origin WHERE s.lineage=? AND s.kind='piece'
          AND s.since IS NOT NULL AND s.until IS NULL$seek ORDER BY s.hi_major,s.hi LIMIT ?""",args*) { r =>
          requireFact(uuid(r,7).contains(id) && r.getString(8)==b.profile.profile && uuid(r,9).contains(pin.id) && number(r,10).exists(_<=r.getInt(6)),Reason.Lineage)
          requireFact(r.getInt(1)==0 && r.getInt(6)<=pin.version,Reason.Lineage)
          (r.getLong(2),r.getInt(3),r.getLong(4),uuid(r,5).get)
        }
        var next=at; var terminal=false
        page.take(limit).foreach { (lo,major,hi,origin) =>
          requireFact(!terminal && lo==next && lo<=b.count,Reason.Coverage)
          if(major==GenerationRows.openMajor && hi==GenerationRows.openEnd) { tail(origin,b.count); terminal=true }
          else { requireFact(major==0 && hi>lo && hi<=b.count,Reason.Coverage); next=hi }
        }
        if(terminal) { requireFact(page.size<=limit,Reason.Coverage); None }
        else { requireFact(page.drop(limit).headOption.exists(_._1==next),Reason.Coverage); Some(segmentsStart+next) }
    }

    // A batching budget, not an item limit: a single item goes alone. Do not fetch a body already
    // larger than the PostgreSQL manifest's indivisible leaf (ManifestEncoding.PageBytes), even ignoring
    // all framing and vectors. Spans, scores and unrelated JSON fields do not enter the projection.
    private val pageBytes=1024L*1024
    private val manifestLeafBytes=8L*1024*1024
    def pieces(b: Binding,first: Int,limit: Int): Vector[RestorePiece] = {
      val end=(first.toLong+limit).min(b.count.toLong).toInt
      if(first==end) return Vector.empty
      val (origin,join,args)=b.source.lineage match {
        case None => ("?::uuid","",List[Sql.Param](b.source.generation,first,end-1))
        case Some(pin) => ("m.origin","""JOIN LATERAL (SELECT origin,lo FROM ch_lineage_segments WHERE lineage=? AND kind='piece'
          AND since IS NOT NULL AND until IS NULL AND (hi_major,hi)>(0,o) ORDER BY hi_major,hi LIMIT 1) m ON m.lo<=o""",List[Sql.Param](first,end-1,pin.id))
      }
      // Non-walk restore keeps an explicit tie even when NULL. The verifier and walk check forward
      // legacy admission: an inherited posting at a NULL (or outside its origin at the tie) was not
      // searchable. Own postings are admitted even at NULL. Intervals were already proved above.
      val (admission,postingArgs)=b.source.lineage.filter(p => (verifying || forwardAdmission) && p.version>0) match {
        case Some(pin) => (s", (s.generation=? OR ${selectedAt("s.ordinal")})",List[Sql.Param](b.source.generation,pin.id))
        case None => ("",Nil)
      }
      val stored=b.form match {
        case ManifestVectorForm.Float32 => StoredVector.Piece
        case ManifestVectorForm.Float16 => StoredVector.Text(b.profile.embedding.id,b.profile.embedding.dimensions)
      }
      val (refs,vector,refFields)=stored match {
        case StoredVector.Piece => ("","vector_send(ch.embedding)","vector_send(ch.embedding)=vector_send(s.embedding),NULL::text,NULL::text")
        case t: StoredVector.Text => (s"LEFT JOIN ${t.pieces} ref ON ref.chunk=ch.id LEFT JOIN ${t.vectors} v ON (v.owner,v.text_key)=(ref.owner,ref.text_key)",
          "halfvec_send(v.embedding)","ch.embedding IS NULL AND s.embedding IS NULL,ref.owner,encode(ref.text_key,'hex')")
      }
      val page=Sql.rows(c,s"""WITH slots AS MATERIALIZED(SELECT o,$origin AS origin FROM generate_series(?::int,?::int) o $join),
        sizes AS MATERIALIZED(SELECT o,origin,ch.id,ch.bytes,count(*) OVER(PARTITION BY o) AS matches,
          sum(ch.bytes) OVER(ORDER BY o ROWS UNBOUNDED PRECEDING) AS used FROM slots JOIN LATERAL
          (SELECT id,octet_length(value::text)::bigint+? AS bytes FROM ch_chunks WHERE generation=slots.origin AND ordinal=o LIMIT 2) ch ON true),
        bounded AS MATERIALIZED(SELECT * FROM sizes WHERE used<=? OR o=?)
        SELECT o,ch.id,s.id,s.generation,s.session_id,s.profile,s.revision,g.revision,s.ordinal,
          ch.value->>'id',ch.value->>'sessionId',$vector,$refFields,slots.origin,slots.matches,
          CASE WHEN sized.fits THEN ch.value->>'text' END,CASE WHEN sized.fits THEN ch.value->>'summary' END,
          CASE WHEN sized.fits THEN ch.value->'tags' END, sized.fits$admission
        FROM bounded slots JOIN ch_chunks ch ON ch.id=slots.id JOIN ch_generations g ON g.id=slots.origin
        LEFT JOIN ch_search_chunks s ON s.id=ch.id $refs
        CROSS JOIN LATERAL(SELECT CASE WHEN jsonb_typeof(ch.value->'text') IS DISTINCT FROM 'string'
          OR jsonb_typeof(ch.value->'summary') IS DISTINCT FROM 'string' OR jsonb_typeof(ch.value->'tags') IS DISTINCT FROM 'array' THEN false
          WHEN slots.bytes<=? THEN true ELSE
          2::bigint*octet_length(ch.value->>'text')+octet_length(ch.value->>'summary')+
          (SELECT coalesce(sum(octet_length(t)::bigint),0)+greatest(count(*)-1,0) FROM jsonb_array_elements_text(ch.value->'tags') t)<=? END AS fits) sized ORDER BY o""",
        (args++List[Sql.Param](b.profile.embedding.dimensions*4+256,pageBytes,first)++postingArgs++List[Sql.Param](pageBytes,manifestLeafBytes))*) { r =>
        requireFact(r.getInt(17)==1,Reason.Coverage)
        requireFact(uuid(r,3).nonEmpty && uuid(r,4)==uuid(r,16) && uuid(r,5).contains(id) && r.getString(6)==b.profile.profile && r.getInt(7)==r.getInt(8),Reason.Posting)
        requireFact(admission.isEmpty || r.getBoolean(22),Reason.Posting)
        requireFact(r.getBoolean(21),Reason.Piece)
        val rowId=uuid(r,2).get
        requireFact(rowId.toString.equalsIgnoreCase(r.getString(10)) && id.toString.equalsIgnoreCase(r.getString(11)),Reason.Identity)
        val text=r.getString(18); val summary=r.getString(19); val tagJson=Option(r.getString(20)).getOrElse(throw new Invalid(Reason.Piece))
        requireFact(text!=null && summary!=null,Reason.Piece)
        val tags=Wire.parse(tagJson).as[List[String]].getOrElse(throw new Invalid(Reason.Piece))
        val chunk=Chunk(rowId,id,text,summary,tags,Nil,0.0) // projection reads none of spans/score
        requireFact(r.getBoolean(13),Reason.Vector)
        if(b.form==ManifestVectorForm.Float16) requireFact(r.getString(14)==b.source.owner && r.getString(15)==StoredVector.key(text),Reason.Vector)
        (r.getInt(1),piece(b,chunk,rowId,number(r,9),PostgresPublicationPieces.vector(stored,r.getBytes(12))))
      }.toVector
      requireFact(page.nonEmpty && page.iterator.map(_._1).sameElements(first until first+page.size),Reason.Coverage)
      page.map(_._2)
    }
    private def tagsOf(b: Binding)=b.source.lineage.fold(("ch_generation_tags","generation",b.source.generation))(p => ("ch_lineage_tags","lineage",p.id))
    def tags(b: Binding,locator: String,limit: Int): Vector[(ProjectionAttribute,String)] = {
      val (table,key,gen)=tagsOf(b)
      val from=if(locator.isEmpty) None else {
        val (tid,hash)=locator.span(_!=':')
        val found=Sql.one(c,s"SELECT tag FROM $table WHERE $key=? AND ctid=?::tid",gen,tid)(_.getString(1))
        if(!found.exists(t => Wire.hash(t)==hash.drop(1))) PublicationPieces.stale(); found
      }
      val seek=if(from.isEmpty) "" else " AND tag>?"
      Sql.rows(c,s"SELECT tag,ctid::text FROM $table WHERE $key=?$seek ORDER BY tag LIMIT ?",(List[Sql.Param](gen)++from++List(limit))*) { r =>
        val t=r.getString(1); SessionProjection.Keys.publishedTag.pair(t) -> s"${r.getString(2)}:${Wire.hash(t)}"
      }.toVector
    }
    def afterTag(b: Binding,after: Option[String],limit: Int): Vector[ProjectionAttribute] = {
      val (table,key,gen)=tagsOf(b); val seek=if(after.nonEmpty) " AND tag>?" else ""
      Sql.rows(c,s"SELECT tag FROM $table WHERE $key=?$seek ORDER BY tag LIMIT ?",(List[Sql.Param](gen)++after++List(limit))*)(r => SessionProjection.Keys.publishedTag.pair(r.getString(1))).toVector
    }
  }
}
