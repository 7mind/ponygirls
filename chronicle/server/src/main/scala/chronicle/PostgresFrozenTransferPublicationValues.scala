package chronicle

import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import PostgresFrozenTransferRead.*
import PostgresFrozenTransferPublicationSql.*
import PostgresTransferBlockSeam.*
import PostgresTransferFence.ReadSession
import PostgresTransferRenderSeam.Renderer
import java.nio.ByteBuffer
import java.util.UUID
import scala.util.control.NonFatal
import io.circe.Json

private[chronicle] final class PostgresFrozenTransferPublicationValues(renderer: Renderer) {
  import PostgresFrozenTransferPublicationValues.*

  def semantic(s: ReadSession,k: Key,field: ValueField,datum: Query,budget: Budget): Material = {
    val a = renderer.admit(s,k.kind,datum)
    budget.charge(a.nativeCharge.expandedBytes)
    val proof = a.prove()
    val (value,fields) = referenced(k,field,ValueForm.SemanticJson,proof.ref,Grid.Datum)(Value.SemanticJson(proof.json))
    Material(value,fields,Some(proof.json),a.nativeCharge.expandedBytes)
  }
  def semanticWindow(s: ReadSession,k: Key,datum: Query,ref: ValueRef,offset: Long): Bytes =
    renderer.admit(s,k.kind,datum).window(ref,offset)

  private def rawLength(s: ReadSession,k: Key,datum: Query): Long = {
    val length = found(s,Query(s"WITH datum(value) AS MATERIALIZED (${datum.sql}) SELECT pg_catalog.octet_length(value)::bigint FROM datum",
      datum.args),k.kind)(_.getLong(1))
    // convert_to, SHA, JDBC (possibly hex), array and v1 byte-vector copies. The length probe is raw text size.
    val copies = 32L
    PostgresTransferFrozenBudget.reserve(k.kind,PostgresTransferFrozenBudget.multiply(k.kind,length,copies))
    requireRead(length >= 0 && length <= NativeBytes,Refusal.Limit,k.kind)
    length
  }

  def raw(s: ReadSession,k: Key,datum: Query,budget: Budget): Material = {
    val n = rawLength(s,k,datum)
    budget.charge(n)
    if (n <= BlockBytes) {
      val bytes = found(s,Query(s"WITH datum(value) AS MATERIALIZED (${datum.sql}) SELECT pg_catalog.convert_to(value,'UTF8') FROM datum",datum.args),k.kind)(_.getBytes(1))
      requireRead(bytes != null && bytes.length == n,Refusal.InvalidBytes,k.kind)
      Material(Value.Opaque(bytes.toVector),Vector.empty,None,n)
    } else {
      val ref = ValueRef(n,found(s,Query(s"""WITH datum(value) AS MATERIALIZED (${datum.sql})
        SELECT pg_catalog.sha256(pg_catalog.convert_to(value,'UTF8')) FROM datum""",datum.args),k.kind)(r => Digest(r.getBytes(1).toVector)))
      val field = ValueField.Summary
      Material(Value.Blocked(ValueForm.Opaque,ref),Vector(PreparedField(Entry(k,field,ValueForm.Opaque,ref,locator(k)),Grid.Raw)),None,n)
    }
  }

  def rawWindow(s: ReadSession,k: Key,datum: Query,ref: ValueRef,offset: Long): Bytes = {
    requireRead(ref.length > BlockBytes && offset >= 0 && offset < ref.length && offset % BlockBytes == 0,Refusal.InvalidBytes,k.kind)
    val length = rawLength(s,k,datum)
    requireRead(length == ref.length,Refusal.InvalidBytes,k.kind)
    val n = math.min(BlockBytes.toLong,length-offset).toInt
    val (bytes,whole) = found(s,Query(s"""WITH datum(value) AS MATERIALIZED (${datum.sql}),
      raw(bytes) AS MATERIALIZED (SELECT pg_catalog.convert_to(value,'UTF8') FROM datum)
      SELECT pg_catalog.substr(bytes,?,?),pg_catalog.sha256(bytes) FROM raw""",datum.args ++ Seq((offset+1).toInt,n)),k.kind) {
      r => r.getBytes(1) -> Digest(r.getBytes(2).toVector)
    }
    requireRead(whole == ref.sha256 && bytes.length == n,Refusal.InvalidBytes,k.kind)
    bytes.toVector
  }

  def pieceEvidence(s: ReadSession,k: Key,id: PieceId,payload: Material,budget: Budget): (VectorBits,Option[LegacySearch]) = {
    val kind = k.kind
    val data = payload.json.getOrElse(throw TransferFailure(Refusal.InvalidRecord,Some(kind)))
    val g = generation(s,id.origin,kind,budget.charge)
    val chunk = try Wire.decode(api.Chunk.codecJson,data) catch { case NonFatal(_) => throw TransferFailure(Refusal.InvalidRecord,Some(kind)) }
    requireRead(chunk.id == id.id && chunk.sessionId == g.session,Refusal.InvalidRecord,kind)
    val sources = s.table("ch_sources")
    val ownerSize = found(s,Query(s"SELECT ${charge(accountFieldBytes("owner"))} FROM ONLY $sources WHERE id=?",Seq(g.session)),kind)(_.getLong(1))
    budget.charge(ownerSize)
    val (owner,published) = found(s,Query(s"SELECT owner,published FROM ONLY $sources WHERE id=?",Seq(g.session)),kind)(r => r.getString(1) -> Option(uuid(r,2)))
    val held = flatStage(s,g.id) || currentHolds(s,g,published,id.ordinal)
    requireRead(owner != null,Refusal.MissingLink,kind)
    val registered = s"""FROM ONLY ${s.table("ch_index_profiles")} p
      JOIN ONLY ${s.table("ch_embedding_spaces")} e ON e.id=p.embedding_space WHERE p.profile=?"""
    val registryBytes = charge(packedBytes("e.descriptor"),accountFieldBytes("e.id"),accountFieldBytes("e.vector_form"))
    budget.charge(found(s,Query(s"SELECT $registryBytes $registered",Seq(g.profile)),kind)(_.getLong(1)))
    val (space,form,width) = found(s,Query(s"SELECT e.id,e.vector_form,(e.descriptor->>3)::integer $registered",Seq(g.profile)),kind) { r =>
      (r.getString(1),r.getString(2),r.getInt(3))
    }
    requireRead(width >= 1 && width <= ponygirls.retrieval.Vectors.maxDimensions,Refusal.InvalidRecord,kind)
    val legacy = "ch_search_chunks"
    val t = s.table(legacy)
    val old = one(s,Query(s"""SELECT ordinal,generation=? AND session_id=? AND revision=? AND profile=?,embedding IS NOT NULL
      FROM ONLY $t WHERE id=?""",Seq(id.origin,g.session,g.revision,g.profile,id.id))) { r =>
      requireRead(r.getBoolean(2),Refusal.InvalidPosting,kind)
      int(r,1) -> r.getBoolean(3)
    }
    val inline = found(s,Query(s"SELECT embedding IS NOT NULL FROM ONLY ${s.table(chunks)} WHERE id=?",Seq(id.id)),kind)(_.getBoolean(1))
    val send = vectorFunctions(s,kind)
    val vector = form match {
      case StoredVector.Piece.form =>
        val have = if (inline) vectorAt(s,kind,width,send,"vector_send",chunks,"id=?",Seq(id.id),budget,half=false) else VectorBits.Absent
        requireRead(have != VectorBits.Absent || (!held && old.isEmpty),Refusal.MissingLink,kind)
        have
      case StoredVector.Text.form =>
        requireRead(!inline && !old.exists(_._2),Refusal.InvalidRecord,kind)
        val text = try StoredVector.Text(space,width) catch { case NonFatal(_) => throw TransferFailure(Refusal.InvalidRecord,Some(kind)) }
        requireOrders(s,Vector(Ordered(text.pieces,Vector("chunk")),Ordered(text.vectors,Vector("owner","text_key"))))
        val ref = one(s,Query(s"SELECT owner=?,pg_catalog.encode(text_key,'hex') FROM ONLY ${s.table(text.pieces)} WHERE chunk=?",Seq(owner,id.id))) { r =>
          requireRead(r.getBoolean(1),Refusal.MissingLink,kind)
          r.getString(2)
        }
        ref match {
          case None =>
            requireRead(old.isEmpty && !held,Refusal.MissingLink,kind)
            VectorBits.Absent
          case Some(key) =>
            requireRead(StoredVector.key(chunk.text) == key,Refusal.MissingLink,kind)
            vectorAt(s,kind,width,send,"halfvec_send",text.vectors,"owner=? AND text_key=pg_catalog.decode(?,'hex')",Seq(owner,key),budget,half=true)
        }
      case _ => throw TransferFailure(Refusal.SourceLayout,Some(kind))
    }
    val evidence = old.map { (rank,present) =>
      val bits = if (form == StoredVector.Piece.form) {
        requireRead(present,Refusal.MissingLink,kind)
        vectorAt(s,kind,width,send,"vector_send",legacy,"id=?",Seq(id.id),budget,half=false)
      } else vector
      val nativeWords = s.table("ch_search_words")
      val chunkTable = s.table(chunks)
      val packed = found(s,Query(s"SELECT ${packedWordsBytes("words")} FROM ONLY $nativeWords WHERE id=?",Seq(id.id)),kind,Refusal.InvalidPosting)(_.getLong(1))
      budget.charge(packed)
      val passageWords = s"${identifier(s.schema)}.ch_passage_words"
      // Bound the text before either English tsvector production or portable folding/splitting.
      // Fold growth, postings map cells/boxed counts, sorting scratch and canonical posting bytes.
      val textBound = PostgresTransferFrozenBudget.multiply(kind,payload.charge,256L)
      PostgresTransferFrozenBudget.reserve(kind,textBound)
      val actual = one(s,Query(s"""SELECT w.generation=? AND w.session_id=? AND w.revision=? AND w.profile=? AND w.ordinal=?
        AND w.words=$passageWords(c.value) FROM ONLY $nativeWords w JOIN ONLY $chunkTable c ON c.id=w.id WHERE w.id=?""",
        Seq(g.id,g.session,g.revision,g.profile,id.ordinal,id.id)))(_.getBoolean(1))
      requireRead(actual.contains(true),Refusal.InvalidPosting,kind)
      val words = SearchWords.of(SearchWords.document(chunk)).groupMapReduce(identity)(_ => 1L)(_+_).iterator
        .map((word,count) => CountedWord(word,count)).toVector
      LegacySearch(rank,bits,PostingEvidence.fromWords(owner,g.session,IndexSubject.Publication(id.origin),id.id.toString,words))
    }
    (vector,evidence)
  }

  private def vectorFunctions(s: ReadSession,kind: Kind): String = identifier(found(s,Query("""SELECT n.nspname
    FROM pg_catalog.pg_extension e JOIN pg_catalog.pg_namespace n ON n.oid=e.extnamespace WHERE e.extname='vector'""",Seq.empty),kind,Refusal.SourceLayout)(_.getString(1)))

  private def vectorAt(s: ReadSession,kind: Kind,width: Int,namespace: String,send: String,relation: String,where: String,args: Seq[Sql.Param],budget: Budget,half: Boolean): VectorBits = {
    val t = s.table(relation)
    val expected = 4+(if (half) 2 else 4)*width
    val stored = found(s,Query(s"SELECT ${packedBytes("embedding")} FROM ONLY $t WHERE $where",args),kind)(_.getLong(1))
    budget.charge(stored+expected.toLong)
    val bytes = found(s,Query(s"SELECT $namespace.$send(embedding) FROM ONLY $t WHERE $where",args),kind)(_.getBytes(1))
    requireRead(bytes != null && bytes.length == expected,Refusal.InvalidRecord,kind)
    val in = ByteBuffer.wrap(bytes)
    requireRead(in.getShort().toInt == width && in.getShort() == 0,Refusal.InvalidRecord,kind)
    val words = Vector.fill(width) {
      val word = if (half) java.lang.Float.floatToRawIntBits(java.lang.Float.float16ToFloat(in.getShort())) else in.getInt()
      requireRead(java.lang.Float.isFinite(java.lang.Float.intBitsToFloat(word)),Refusal.InvalidRecord,kind)
      word
    }
    VectorBits.Present(width,words)
  }
  def supportsBatch: Boolean = renderer eq PostgresTransferDatumRenderer

  private enum Hold {
    case Uniform(value: Boolean)
    case Open(lineage: UUID, version: Int)
  }
  private case class PieceRoot(g: Generation, owner: String, hold: Hold, text: Option[StoredVector.Text], width: Int, send: String)
  private case class PieceProbe(id: PieceId, expanded: Long, textLimit: Long, native: Long, scratch: Long,
    inline: Boolean, rank: Option[Option[Int]], reference: Option[String])

  private def pieceRoot(s: ReadSession,origin: UUID,budget: Budget): PieceRoot = {
    val kind = Kind.Piece
    val g = generation(s,origin,kind,budget.charge)
    val sources = s.table("ch_sources")
    budget.charge(found(s,Query(s"SELECT ${charge(accountFieldBytes("owner"))} FROM ONLY $sources WHERE id=?",Seq(g.session)),kind)(_.getLong(1)))
    val (owner,published) = found(s,Query(s"SELECT owner,published FROM ONLY $sources WHERE id=?",Seq(g.session)),kind)(r => r.getString(1) -> Option(uuid(r,2)))
    requireRead(owner != null,Refusal.MissingLink,kind)
    val hold = if (flatStage(s,origin)) Hold.Uniform(true) else published match {
      case None => Hold.Uniform(false)
      case Some(id) =>
        val (lineage,version,valid) = found(s,Query(s"""SELECT lineage,lineage_version,session_id=? AND NOT retired
          FROM ONLY ${s.table(generations)} WHERE id=?""",Seq(g.session,id)),kind)(r => (Option(uuid(r,1)),int(r,2),r.getBoolean(3)))
        requireRead(valid,Refusal.MissingLink,kind)
        version match {
          case None => Hold.Uniform(id==origin)
          case Some(v) =>
            val root = lineage.getOrElse(throw TransferFailure(Refusal.InvalidInterval,Some(kind)))
            requireRead(one(s,latestVersionQuery(s,root))(_.getInt(1)).contains(v),Refusal.InvalidInterval,kind)
            Hold.Open(root,v)
        }
    }
    val registered = s"""FROM ONLY ${s.table("ch_index_profiles")} p
      LEFT JOIN LATERAL (SELECT id,vector_form,descriptor FROM ONLY ${s.table("ch_embedding_spaces")} WHERE id=p.embedding_space LIMIT 1) e ON true
      WHERE p.profile=?"""
    val registryBytes = charge(packedBytes("e.descriptor"),accountFieldBytes("e.id"),accountFieldBytes("e.vector_form"))
    budget.charge(found(s,Query(s"SELECT $registryBytes $registered",Seq(g.profile)),kind)(_.getLong(1)))
    val (space,form,width) = found(s,Query(s"SELECT e.id,e.vector_form,(e.descriptor->>3)::integer $registered",Seq(g.profile)),kind) { r =>
      (r.getString(1),r.getString(2),r.getInt(3))
    }
    requireRead(space != null,Refusal.MissingLink,kind)
    requireRead(width >= 1 && width <= ponygirls.retrieval.Vectors.maxDimensions,Refusal.InvalidRecord,kind)
    val text = form match {
      case StoredVector.Piece.form => None
      case StoredVector.Text.form =>
        val t = try StoredVector.Text(space,width) catch { case NonFatal(_) => throw TransferFailure(Refusal.InvalidRecord,Some(kind)) }
        requireOrders(s,Vector(Ordered(t.pieces,Vector("chunk")),Ordered(t.vectors,Vector("owner","text_key"))))
        Some(t)
      case _ => throw TransferFailure(Refusal.SourceLayout,Some(kind))
    }
    PieceRoot(g,owner,hold,text,width,vectorFunctions(s,kind))
  }

  private def pieceKeys(ids: Vector[PieceId]): (String,Seq[Sql.Param]) = (
    ids.map(_ => "(?::int,?::uuid,?::int)").mkString(","),
    ids.zipWithIndex.flatMap { (id,i) => Vector[Sql.Param](i,id.id,id.ordinal) }
  )

  private val nativeDatum = 2L * BlockBytes
  private val nativeText = 16L * BlockBytes
  private val textHeader = 32L
  private val smallIntegerDigits = 128L
  private val nativeIntegerDigits = 131072L
  private val vectorHeader = 4L
  private val referenceKeyBytes = 32L
  private val wordScratchFactor = 256L
  private val vectorCopies = 24L

  private def pieceProbe(s: ReadSession,root: PieceRoot,ids: Vector[PieceId]): Vector[PieceProbe] = {
    import PostgresTransferFrozenBudget.{add,multiply,MaxDepth,MaxEscape,InputFactor}
    val kind = Kind.Piece
    val (want,args) = pieceKeys(ids)
    val t = s.table(chunks); val old = s.table("ch_search_chunks"); val words = s.table("ch_search_words")
    val g = root.g
    val (holdColumns,holdJoin,holdArgs) = root.hold match {
      case Hold.Uniform(value) => (s"true,$value","",Seq.empty)
      case Hold.Open(lineage,version) =>
        val covers = "lo<=x.ordinal AND (hi_major>0 OR x.ordinal<hi)"
        val validHi = s"(hi_major=0 OR (hi_major=${GenerationRows.openMajor} AND hi=${GenerationRows.openEnd}))"
        val join = s"""CROSS JOIN LATERAL (SELECT coalesce(bool_and(since<=? AND lo_major=0 AND $validHi),true)
          AND count(*) FILTER(WHERE $covers)<=1 AS valid,coalesce(bool_or(origin=? AND $covers),false) AS held
          FROM (SELECT origin,since,lo_major,lo,hi_major,hi FROM ONLY ${s.table(intervals)}
            WHERE lineage=? AND kind='piece' AND since IS NOT NULL AND until IS NULL AND (hi_major,hi)>(0,x.ordinal::bigint)
            ORDER BY hi_major,hi LIMIT 2) cut) h"""
        ("h.valid,h.held",join,Seq[Sql.Param](version,g.id,lineage))
    }
    val (refColumns,refJoin,refArgs) = root.text match {
      case None => ("NULL::uuid,true,NULL::text,false,0::bigint","",Seq.empty)
      case Some(text) =>
        val join = s"""LEFT JOIN LATERAL (SELECT chunk,owner,text_key FROM ONLY ${s.table(text.pieces)} WHERE chunk=x.id LIMIT 2) r ON true
          LEFT JOIN LATERAL (SELECT owner,text_key,embedding FROM ONLY ${s.table(text.vectors)}
            WHERE owner=? AND text_key=r.text_key LIMIT 2) v ON true"""
        (s"r.chunk,r.owner COLLATE pg_catalog.\"C\" = ?,CASE WHEN octet_length(r.text_key)=$referenceKeyBytes THEN encode(r.text_key,'hex') END,v.owner IS NOT NULL,${packedBytes("v.embedding")}",
          join,Seq[Sql.Param](root.owner))
    }
    val stored = "pg_catalog.pg_column_size(c.value)::bigint"
    val expansion = s"""CASE pg_catalog.pg_column_compression(c.value)
      WHEN 'lz4' THEN CASE WHEN $stored<=$nativeDatum THEN pg_catalog.pg_column_size(c.value OPERATOR(pg_catalog.#>) '{}'::pg_catalog.text[])::bigint END
      WHEN 'pglz' THEN CASE WHEN $stored<=$nativeDatum THEN pg_catalog.pg_column_size(c.value OPERATOR(pg_catalog.#>) '{}'::pg_catalog.text[])::bigint END
      ELSE CASE WHEN pg_catalog.pg_column_compression(c.value) IS NULL THEN $stored+4 END END"""
    val deeper = s"strict $$.**{${MaxDepth+1}}"
    val numbers = s"strict $$.**{0 to $MaxDepth} ? (@.type() == \"number\")"
    // Same guards as the single-datum renderer. Only the small integer bounds cross JDBC; neither
    // true detoast nor numeric traversal is evaluated outside its own CASE guard.
    val decimal = s"""CASE WHEN b.expanded > 0 AND b.expanded <= $nativeDatum
      AND NOT pg_catalog.jsonb_path_exists(c.value,'$deeper') THEN
      (SELECT coalesce(sum(CASE WHEN pg_catalog.abs(n::numeric) < '1e$smallIntegerDigits'::numeric
        THEN $smallIntegerDigits ELSE $nativeIntegerDigits END + pg_catalog.scale(n::numeric) + 2),0)::bigint
      FROM pg_catalog.jsonb_path_query(c.value,'$numbers') AS matched(n)) END"""
    val q = Query(s"""WITH want(i,id,ordinal) AS (VALUES $want)
      SELECT x.i,c.id,c.generation,c.ordinal,b.expanded,$decimal,
        c.embedding IS NOT NULL,${packedBytes("c.embedding")},
        l.id,l.generation=? AND l.session_id=? AND l.revision=? AND l.profile=?,l.ordinal,
        l.embedding IS NOT NULL,${packedBytes("l.embedding")},
        w.id,w.generation=? AND w.session_id=? AND w.revision=? AND w.profile=? AND w.ordinal=x.ordinal,
        ${packedWordsBytes("w.words")},$refColumns,$holdColumns
      FROM want x
      LEFT JOIN LATERAL (SELECT id,generation,ordinal,value,embedding FROM ONLY $t WHERE id=x.id LIMIT 2) c ON true
      CROSS JOIN LATERAL (SELECT $expansion AS expanded OFFSET 0) b
      LEFT JOIN LATERAL (SELECT id,generation,session_id,revision,profile,ordinal,embedding FROM ONLY $old WHERE id=x.id LIMIT 2) l ON true
      LEFT JOIN LATERAL (SELECT id,generation,session_id,revision,profile,ordinal,words FROM ONLY $words WHERE id=x.id AND l.id IS NOT NULL LIMIT 2) w ON true
      $refJoin $holdJoin ORDER BY x.i""",
      args ++ Seq[Sql.Param](g.id,g.session,g.revision,g.profile,g.id,g.session,g.revision,g.profile) ++
        root.text.toVector.map(_ => root.owner) ++ refArgs ++ holdArgs)
    val probes = rows(s,q) { r =>
      val i = r.getInt(1)
      requireRead(i>=0 && i<ids.size,Refusal.SourceChanged,kind)
      val id = ids(i)
      requireRead(uuid(r,2)==id.id && uuid(r,3)==id.origin && r.getInt(4)==id.ordinal,Refusal.MissingLink,kind)
      val expanded = r.getLong(5)
      val decimalBound = r.getLong(6); val guard = expanded>0 && !r.wasNull()
      val inline = r.getBoolean(7)
      val oldId = Option(uuid(r,9)); val rank = oldId.map(_ => int(r,11))
      requireRead(oldId.forall(_==id.id) && (oldId.isEmpty || r.getBoolean(10)),Refusal.InvalidPosting,kind)
      val oldInline = r.getBoolean(12)
      requireRead(rank.isEmpty || (uuid(r,14)==id.id && r.getBoolean(15)),Refusal.InvalidPosting,kind)
      val ref = Option(uuid(r,17)).map { actual =>
        val textKey = r.getString(19)
        requireRead(actual==id.id && r.getBoolean(18) && textKey!=null && r.getBoolean(20),Refusal.MissingLink,kind)
        textKey
      }
      requireRead(r.getBoolean(22),Refusal.InvalidInterval,kind)
      val mandatory = r.getBoolean(23) || rank.nonEmpty
      requireRead(if(root.text.nonEmpty) !inline && !oldInline else true,Refusal.InvalidRecord,kind)
      requireRead(if(root.text.nonEmpty) !mandatory || ref.nonEmpty else (!mandatory || inline) && (rank.isEmpty || oldInline),Refusal.MissingLink,kind)
      val width = root.width.toLong
      val bits = if (root.text.nonEmpty) r.getLong(21) + ref.size*(vectorHeader+2*width)
        else r.getLong(8)+r.getLong(13)+(if(inline) vectorHeader+4*width else 0)+(if(oldInline) vectorHeader+4*width else 0)
      val packedWords = r.getLong(16)
      val native = add(kind,add(kind,BatchTupleBytes,expanded),add(kind,bits,packedWords))
      val textBound = if (guard) add(kind,add(kind,multiply(kind,expanded,MaxEscape),decimalBound),textHeader) else Long.MaxValue
      val input = if(textBound<=nativeText) multiply(kind,textBound,InputFactor) else 0L
      val scratch = add(kind,input,add(kind,multiply(kind,bits,vectorCopies),packedWords))
      i -> PieceProbe(id,expanded,textBound,native,scratch,inline,rank,ref)
    }
    requireRead(probes.iterator.map(_._1).sameElements(ids.indices.iterator),Refusal.SourceChanged,kind)
    probes.map(_._2)
  }

  private def loadPieceBatch(s: ReadSession,root: PieceRoot,admitted: Vector[PieceProbe],scratch: PieceScratch,
    nativeInput: Long): Vector[(Record,Vector[PreparedField])] = {
    import PostgresTransferFrozenBudget.{add,multiply,preflight,reserve,reserveWindow}
    val kind = Kind.Piece
    val (want,args) = pieceKeys(admitted.map(_.id))
    val t = s.table(chunks); val old = s.table("ch_search_chunks"); val words = s.table("ch_search_words")
    val (embedding,legacyEmbedding,refJoin,refArgs) = root.text match {
      case Some(text) =>
        val ref = s"""LEFT JOIN LATERAL (SELECT chunk,text_key FROM ONLY ${s.table(text.pieces)} WHERE chunk=x.id LIMIT 2) r ON true
          LEFT JOIN LATERAL (SELECT embedding FROM ONLY ${s.table(text.vectors)} WHERE owner=? AND text_key=r.text_key LIMIT 2) v ON true"""
        (s"${root.send}.halfvec_send(v.embedding)","NULL::bytea",ref,Seq[Sql.Param](root.owner))
      case None => (s"${root.send}.vector_send(c.embedding)",s"${root.send}.vector_send(l.embedding)","",Seq.empty)
    }
    val wordFunction = s"${identifier(s.schema)}.ch_passage_words"
    val query = Query(s"""WITH want(i,id,ordinal) AS (VALUES $want)
      SELECT x.i,c.id,c.generation,c.ordinal,c.value::text,$embedding,l.id,l.ordinal,$legacyEmbedding,
        CASE WHEN l.id IS NOT NULL THEN w.words=$wordFunction(c.value) END
      FROM want x LEFT JOIN LATERAL (SELECT id,generation,ordinal,value,embedding FROM ONLY $t WHERE id=x.id LIMIT 2) c ON true
      LEFT JOIN LATERAL (SELECT id,ordinal,embedding FROM ONLY $old WHERE id=x.id LIMIT 2) l ON true
      LEFT JOIN LATERAL (SELECT words FROM ONLY $words WHERE id=x.id AND l.id IS NOT NULL LIMIT 2) w ON true
      $refJoin ORDER BY x.i""",args++refArgs)
    val loaded = rows(s,query) { r =>
      val i = r.getInt(1)
      requireRead(i>=0 && i<admitted.size,Refusal.SourceChanged,kind)
      val probe = admitted(i); val id = probe.id
      requireRead(uuid(r,2)==id.id && uuid(r,3)==id.origin && r.getInt(4)==id.ordinal,Refusal.SourceChanged,kind)
      val k = Key(kind,Vector(Part.Id(id.origin),Part.Num(id.ordinal),Part.Id(id.id)))
      val input = r.getString(5)
      requireRead(input!=null,Refusal.InvalidRecord,kind)
      val lexical = preflight(kind,input,window=false)
      val words = if(probe.rank.nonEmpty) multiply(kind,probe.expanded,wordScratchFactor) else 0L
      val peak = add(kind,scratch.retained,add(kind,nativeInput,add(kind,lexical.heap,words)))
      if(lexical.output>BlockBytes) reserveWindow(kind,peak) else reserve(kind,peak)
      val proof = PostgresTransferDatumRenderer.proof(kind,input)
      // The fixed setup allowance belongs to this serial render. The lexical/output allowance
      // stays charged for every inline Json retained by the page; vector copies stay charged too.
      scratch.keep(lexical.heap-BlockBytes,probe.scratch)
      val (value,fields) = referenced(k,ValueField.Payload,ValueForm.SemanticJson,proof.ref,Grid.Datum)(Value.SemanticJson(proof.json))
      val chunk = try Wire.decode(api.Chunk.codecJson,proof.json) catch { case NonFatal(_) => throw TransferFailure(Refusal.InvalidRecord,Some(kind)) }
      requireRead(chunk.id == id.id && chunk.sessionId==root.g.session,Refusal.InvalidRecord,kind)
      probe.reference.foreach(k => requireRead(k == StoredVector.key(chunk.text),Refusal.MissingLink,kind))
      val have = probe.inline || probe.reference.nonEmpty
      val vector = if(have) batchVector(r.getBytes(6),root.width,root.text.nonEmpty) else VectorBits.Absent
      val actualOld = Option(uuid(r,7)).map(u => u -> int(r,8))
      requireRead(actualOld==probe.rank.map(id.id -> _),Refusal.InvalidPosting,kind)
      val evidence = probe.rank.map { rank =>
        requireRead(r.getBoolean(10),Refusal.InvalidPosting,kind)
        val bits = if(root.text.nonEmpty) vector else batchVector(r.getBytes(9),root.width,half=false)
        // Binary input bounds the text passed to both word rules. Portable tokens are not derived
        // from the native English positional words, whose equality is proved above.
        val words = SearchWords.of(SearchWords.document(chunk)).groupMapReduce(identity)(_ => 1L)(_+_).iterator
          .map((word,count) => CountedWord(word,count)).toVector
        LegacySearch(rank,bits,PostingEvidence.fromWords(root.owner,root.g.session,IndexSubject.Publication(id.origin),id.id.toString,words))
      }
      i -> (Record.Piece(id,value,vector,evidence),fields)
    }
    requireRead(loaded.iterator.map(_._1).sameElements(admitted.indices.iterator),Refusal.SourceChanged,kind)
    loaded.map(_._2)
  }

  private def batchVector(bytes: Array[Byte],width: Int,half: Boolean): VectorBits = {
    val kind = Kind.Piece
    requireRead(bytes != null && bytes.length == vectorHeader+(if(half) 2 else 4)*width,Refusal.InvalidRecord,kind)
    val in = ByteBuffer.wrap(bytes)
    requireRead(in.getShort().toInt == width && in.getShort() == 0,Refusal.InvalidRecord,kind)
    val bits = Vector.fill(width) {
      val n = if(half) java.lang.Float.floatToRawIntBits(java.lang.Float.float16ToFloat(in.getShort())) else in.getInt()
      requireRead(java.lang.Float.isFinite(java.lang.Float.intBitsToFloat(n)),Refusal.InvalidRecord,kind)
      n
    }
    VectorBits.Present(width,bits)
  }

  /** A non-fitting candidate is never stepped over. An empty prefix asks the caller to
    * independently admit the first row using the single-datum renderer instead. */
  def batchPieceGroup(s: ReadSession,ids: Vector[PieceId],budget: Budget,scratch: PieceScratch): Vector[(Record,Vector[PreparedField])] = {
    import PostgresTransferFrozenBudget.{add,multiply,reserve}
    val kind = Kind.Piece
    val root = pieceRoot(s,ids.head.origin,budget)
    val probes = pieceProbe(s,root,ids)
    var scratches = 0L
    var postingPeak = 0L
    val admitted = probes.takeWhile { p =>
      val next = add(kind,scratches,p.scratch)
      val words = if(p.rank.nonEmpty) multiply(kind,p.expanded,wordScratchFactor) else 0L
      val peak = math.max(postingPeak,words)
      val fits = p.native >= 0 && p.native <= budget.remaining && p.textLimit <= nativeText && (try {
        reserve(kind,add(kind,scratch.retained,add(kind,next,peak))); true
      } catch { case f: TransferFailure if f.code == Refusal.Limit => false })
      if(fits) { budget.charge(p.native); scratches = next; postingPeak = peak }
      fits
    }
    if(admitted.isEmpty) Vector.empty else loadPieceBatch(s,root,admitted,scratch,scratches)
  }

}

private[chronicle] object PostgresFrozenTransferPublicationValues {
  final case class Material(value: Value, fields: Vector[PreparedField], json: Option[Json], charge: Long)
  final class PieceScratch {
    private var live = 0L
    def retained: Long = live
    def keep(lexical: Long,copies: Long): Unit = {
      import PostgresTransferFrozenBudget.{add,reserve}
      val kind = Kind.Piece
      val next = add(kind,live,add(kind,lexical,copies))
      reserve(kind,next)
      live = next
    }
  }

  private def identifier(value: String): String = "\"" + value.replace("\"","\"\"") + "\""

  def locator(k: Key): Locator = Locator(k.parts.map {
    case Part.Id(id) => Coordinate.Id(id)
    case Part.Num(number) => Coordinate.Number(number)
    case _ => throw TransferFailure(Refusal.InvalidRecord,Some(k.kind))
  })

  private def referenced(k: Key,field: ValueField,form: ValueForm,ref: ValueRef,grid: Grid)(inlineValue: => Value): (Value,Vector[PreparedField]) = {
    if (ref.length <= BlockBytes) inlineValue -> Vector.empty
    else Value.Blocked(form,ref) -> Vector(PreparedField(Entry(k,field,form,ref,locator(k)),grid))
  }
}
