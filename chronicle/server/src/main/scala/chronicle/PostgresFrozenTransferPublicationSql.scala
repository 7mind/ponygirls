package chronicle

import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import PostgresFrozenTransferRead.*
import PostgresTransferFence.ReadSession
import PostgresTransferOrderSeam.{Heap, HeapFile}
import java.sql.ResultSet
import java.util.UUID

/** Qualified, scalar-only inventory of publication roots. The writer's staging row, not a null version,
  * distinguishes a stage from a publication. An earlier writer could switch a root without assigning a version. */
private[chronicle] object PostgresFrozenTransferPublicationSql {
  val generations = "ch_generations"
  val stages = "ch_staged_generations"
  val intervals = "ch_lineage_segments"
  val lineageRows = "ch_generation_lineage"
  val chunks = "ch_chunks"
  val passages = "ch_problem_passages"
  val spans = "ch_problem_spans"
  val context = "ch_context_spans"
  val pieces = "ch_problem_pieces"
  val publicationTags = "ch_generation_tags"
  val lineageTags = "ch_lineage_tags"
  val deltas = "ch_lineage_tag_deltas"

  final case class Children(table: String, columns: Vector[String])
  final class Budget(kind: Kind, cap: Long) {
    private var used = 0L
    def spent: Long = used
    def remaining: Long = cap-used
    // A clipped batch's scalar probes are still charged, but are not an allocation of the
    // single-datum budget. The singleton independently applies the existing native cap.
    private var singletonUsed = 0L
    private var backend = 0L
    private var scratch = 0L
    def book(backendBytes: Long,scratchBytes: Long): Unit = {
      requireRead(backendBytes>=0 && scratchBytes>=0,Refusal.Limit,kind)
      backend = math.max(backend,backendBytes)
      scratch = math.max(scratch,scratchBytes)
    }
    def booked: PostgresFrozenTransferBatch.Charge = PostgresFrozenTransferBatch.Charge(total,backend,scratch)
    def total: Long = PostgresTransferFrozenBudget.add(kind,used,singletonUsed)
    def singleton[A](read: Budget => A): A = {
      val independent = new Budget(kind,cap)
      try read(independent) finally singletonUsed = PostgresTransferFrozenBudget.add(kind,singletonUsed,independent.spent)
    }
    /** The first delegated datum has the full singleton allowance. Its retained bytes still
      * count against later candidates, including when its solo charge exhausts the batch. */
    def independentFirst[A](read: Budget => A): A = {
      val independent = new Budget(kind,cap)
      val result = read(independent)
      val shared = math.min(remaining,independent.spent)
      charge(shared)
      singletonUsed = PostgresTransferFrozenBudget.add(kind,singletonUsed,independent.spent-shared)
      result
    }
    def charge(bytes: Long): Unit = {
      requireRead(bytes >= 0 && bytes <= cap-used,Refusal.Limit,kind)
      used += bytes
    }
  }
  val flatPieces = Children(pieces,Vector("generation","piece_ordinal"))
  val versionOrder = Ordered(generations,Vector("lineage","lineage_version"))
  private def key(relation: String, columns: String*): Ordered = Ordered(relation,columns.toVector)
  private val roots = Vector(key(generations,"id"),key(stages,"generation"),key("ch_sources","id"),key("ch_jobs","id"))
  def requirePoints(s: ReadSession,kind: Kind): Unit = {
    val auxiliary = kind match {
      case Kind.StagedGeneration => Vector(key(stages,"job_id","run_id"))
      case Kind.Generation | Kind.Interval => Vector(versionOrder,key(lineageRows,"generation"),key(stages,"job_id","run_id"))
      case Kind.Piece => Vector(versionOrder,key(stages,"job_id","run_id"),key(chunks,"id"),key("ch_search_chunks","id"),key("ch_search_words","id"),
        key("ch_index_profiles","profile"),key("ch_embedding_spaces","id"),key(pieces,"generation","piece_ordinal"))
      case Kind.PieceLink => Vector(key(chunks,"generation","id"),key(passages,"generation","ordinal"))
      case Kind.Passage | Kind.Span => Vector(key(passages,"generation","ordinal"),key(passages,"generation","id"))
      case _ => Vector.empty
    }
    requireOrders(s,roots ++ auxiliary)
    if (kind == Kind.Piece) requireOpenSegments(s)
  }
  val native = Map(
    Kind.Passage -> Children(passages,Vector("generation","ordinal")),
    Kind.Span -> Children(spans,Vector("generation","passage_id","ordinal")),
    Kind.Context -> Children(context,Vector("generation","ordinal")),
    Kind.Piece -> Children(chunks,Vector("generation","ordinal")),
    Kind.PieceLink -> Children(pieces,Vector("generation","chunk_id")),
    Kind.PublicationTag -> Children(publicationTags,Vector("generation","tag")),
    Kind.LineageTag -> Children(lineageTags,Vector("lineage","tag")),
    Kind.TagDelta -> Children(deltas,Vector("generation","tag")))

  def uuid(r: ResultSet, column: Int): UUID = r.getObject(column,classOf[UUID])
  def int(r: ResultSet, column: Int): Option[Int] = Option(r.getObject(column,classOf[java.lang.Integer])).map(_.intValue)
  def rows[A](s: ReadSession, q: Query)(decode: ResultSet => A): Vector[A] = Sql.rows(s.connection,q.sql,q.args*)(decode).toVector
  def one[A](s: ReadSession, q: Query)(decode: ResultSet => A): Option[A] = Sql.one(s.connection,q.sql,q.args*)(decode)
  def found[A](s: ReadSession, q: Query, kind: Kind, code: Refusal = Refusal.MissingLink)(decode: ResultSet => A): A =
    one(s,q)(decode).getOrElse(throw TransferFailure(code,Some(kind)))

  final case class Generation(id: UUID, session: UUID, revision: Int, profile: String, format: Option[String], count: Long,
    retired: Boolean, run: Option[UUID], lineage: Option[UUID], version: Option[Int])
  final case class NativeStage(generation: UUID, run: Run, phase: PublicationPhase, current: Boolean)
  enum Retention {
    case Published, Retired, FlatStage, RedoStage, Scratch
    def carriesIdentity: Boolean = this == Published || this == Retired || this == FlatStage
    def carriesChildren: Boolean = this == Published || this == FlatStage
  }

  def generation(s: ReadSession, id: UUID, kind: Kind, admitMeta: Long => Unit = _ => ()): Generation = {
    val table = s.table(generations)
    val size = charge(accountFieldBytes("profile"),accountFieldBytes("passage_format"))
    val bytes = found(s,Query(s"SELECT $size FROM ONLY $table WHERE id=?",Seq(id)),kind)(_.getLong(1))
    requireRead(bytes >= 0 && bytes <= NativeBytes,Refusal.Limit,kind)
    admitMeta(bytes)
    found(s,Query(s"SELECT session_id,revision,profile,passage_format,passage_count,retired,run_id,lineage,lineage_version FROM ONLY $table WHERE id=?",Seq(id)),kind) { r =>
      Generation(id,uuid(r,1),r.getInt(2),r.getString(3),Option(r.getString(4)),r.getLong(5),r.getBoolean(6),Option(uuid(r,7)),Option(uuid(r,8)),int(r,9))
    }
  }

  def stage(s: ReadSession, g: Generation, kind: Kind): Option[NativeStage] = {
    val native = s.table(stages); val jobs = s.table("ch_jobs")
    one(s,Query(s"""SELECT st.job_id,st.run_id,st.phase='Passages',j.id IS NOT NULL,j.run_id=st.run_id,
      j.state='Queued',j.state='Running',j.session_id=g.session_id AND j.revision=g.revision AND j.profile=g.profile,
      EXISTS (SELECT 1 FROM ONLY ${s.table("ch_sources")} src WHERE src.id=g.session_id AND src.published=g.id)
      FROM ONLY $native st JOIN ONLY ${s.table(generations)} g ON g.id=st.generation LEFT JOIN ONLY $jobs j ON j.id=st.job_id
      WHERE st.generation=?""",Seq(g.id))) { r =>
      val run = Run(uuid(r,1),uuid(r,2)); val current = run.run != g.id && r.getBoolean(5) && r.getBoolean(6)
      requireRead(r.getBoolean(4),Refusal.MissingLink,kind)
      requireRead(!r.getBoolean(7),Refusal.LiveWork,kind)
      requireRead(!r.getBoolean(9),Refusal.UnrepresentableStaging,kind)
      requireRead(!current || (r.getBoolean(8) && g.run.contains(run.run)),Refusal.InvalidRecord,kind)
      NativeStage(g.id,run,if (r.getBoolean(3)) PublicationPhase.Passages else PublicationPhase.Pieces,current)
    }
  }

  def retention(g: Generation, st: Option[NativeStage], kind: Kind): Retention = st match {
    case None =>
      requireRead(g.lineage.nonEmpty || g.version.isEmpty,Refusal.InvalidRecord,kind)
      if (g.retired) Retention.Retired else Retention.Published
    case Some(row) =>
      requireRead(g.version.isEmpty,Refusal.UnrepresentableStaging,kind)
      if (!row.current || g.retired) Retention.Scratch
      else if (g.lineage.isEmpty) Retention.FlatStage else Retention.RedoStage
  }

  /** Applied only to an already selected emitting origin. Both the preparation and comparison independently
    * identify flat stages; native child reads rederive which physical order that identity requires. */
  def flatStage(s: ReadSession,id: UUID): Boolean = one(s,Query(s"""SELECT g.lineage IS NULL
    FROM ONLY ${s.table(stages)} st JOIN ONLY ${s.table(generations)} g ON g.id=st.generation
    WHERE st.generation=?""",Seq(id)))(_.getBoolean(1)).contains(true)

  def requireNative(s: ReadSession, kind: Kind): Unit = {
    val child = native(kind)
    if (kind == Kind.Piece) requirePiecePrefix(s)
    else requireOrders(s,Vector(Ordered(child.table,child.columns)))
  }

  // Deliberately nonunique. The prefix preflight must validate ties before this order is used for export.
  private def requirePiecePrefix(s: ReadSession): Unit = {
    s.table(chunks)
    val ok = one(s,Query("""SELECT EXISTS(
      SELECT 1 FROM pg_catalog.pg_class t JOIN pg_catalog.pg_namespace n ON n.oid=t.relnamespace
      JOIN pg_catalog.pg_attribute g ON g.attrelid=t.oid AND g.attname='generation' AND NOT g.attisdropped
      JOIN pg_catalog.pg_attribute o ON o.attrelid=t.oid AND o.attname='ordinal' AND NOT o.attisdropped
      JOIN pg_catalog.pg_index i ON i.indrelid=t.oid
      JOIN pg_catalog.pg_class ix ON ix.oid=i.indexrelid JOIN pg_catalog.pg_am am ON am.oid=ix.relam
      JOIN pg_catalog.pg_opclass gc ON gc.oid=i.indclass[0] JOIN pg_catalog.pg_opclass oc ON oc.oid=i.indclass[1]
      WHERE n.nspname=? AND t.relname=? AND t.relkind='r' AND o.attnotnull
        AND g.atttypid='pg_catalog.uuid'::pg_catalog.regtype AND o.atttypid='pg_catalog.int4'::pg_catalog.regtype
        AND i.indisvalid AND i.indisready AND i.indpred IS NULL AND am.amname='btree' AND i.indnkeyatts>=2
        AND i.indkey[0]=g.attnum AND i.indkey[1]=o.attnum AND i.indoption[0]=0 AND i.indoption[1]=0
        AND gc.opcdefault AND oc.opcdefault AND NOT EXISTS (SELECT 1 FROM pg_catalog.pg_inherits WHERE inhparent=t.oid))""",Seq(s.schema,chunks)))(_.getBoolean(1))
    requireRead(ok.contains(true),Refusal.SourceLayout,Kind.Piece)
  }

  /** The current publication is the last switched version of its lineage. Its open ranges have their own
    * partial index, even when the history or the current lineage has many earlier origins. */
  def requireOpenSegments(s: ReadSession): Unit = {
    s.table(intervals)
    val ok = one(s,Query("""SELECT EXISTS(
      SELECT 1 FROM pg_catalog.pg_class t JOIN pg_catalog.pg_namespace n ON n.oid=t.relnamespace
      JOIN pg_catalog.pg_index i ON i.indrelid=t.oid JOIN pg_catalog.pg_class x ON x.oid=i.indexrelid
      JOIN pg_catalog.pg_am am ON am.oid=x.relam
      WHERE n.nspname=? AND t.relname=? AND t.relkind='r' AND NOT t.relrowsecurity
        AND i.indisvalid AND i.indisready AND i.indnkeyatts=4 AND am.amname='btree'
        AND pg_catalog.pg_get_expr(i.indpred,t.oid)='((since IS NOT NULL) AND (until IS NULL))'
        AND NOT EXISTS (SELECT 1 FROM pg_catalog.pg_inherits WHERE inhparent=t.oid)
        AND NOT EXISTS (SELECT 1 FROM pg_catalog.unnest(ARRAY['lineage','kind','hi_major','hi']) WITH ORDINALITY AS k(name,pos)
          WHERE NOT EXISTS (SELECT 1 FROM pg_catalog.pg_attribute a JOIN pg_catalog.pg_opclass c ON c.oid=i.indclass[k.pos::int-1]
            WHERE a.attrelid=t.oid AND a.attname=k.name AND a.attnum=i.indkey[k.pos::int-1] AND NOT a.attisdropped
              AND c.opcdefault AND i.indoption[k.pos::int-1]=0 AND i.indcollation[k.pos::int-1]=a.attcollation)))""",Seq(s.schema,intervals)))(_.getBoolean(1))
    requireRead(ok.contains(true),Refusal.SourceLayout,Kind.Piece)
  }
  def latestVersionQuery(s: ReadSession,lineage: UUID): Query = Query(s"""SELECT lineage_version FROM ONLY ${s.table(generations)}
    WHERE lineage=? AND lineage_version IS NOT NULL ORDER BY lineage_version DESC LIMIT 1""",Seq(lineage))
  def openPieceQuery(s: ReadSession,lineage: UUID,ordinal: Int): Query = Query(s"""SELECT origin,since,lo_major,lo,hi_major,hi
    FROM ONLY ${s.table(intervals)} WHERE lineage=? AND kind='piece' AND since IS NOT NULL AND until IS NULL
    AND (hi_major,hi)>(0,?::bigint) ORDER BY hi_major,hi LIMIT 2""",Seq(lineage,ordinal))

  def currentHolds(s: ReadSession,origin: Generation,published: Option[UUID],ordinal: Int): Boolean = published.exists { id =>
    val k = Kind.Piece; val g = s.table(generations)
    val (lineage,version,valid) = found(s,Query(s"""SELECT lineage,lineage_version,session_id=? AND NOT retired
      FROM ONLY $g WHERE id=?""",Seq(origin.session,id)),k)(r => (Option(uuid(r,1)),int(r,2),r.getBoolean(3)))
    requireRead(valid,Refusal.MissingLink,k)
    version match {
      case None => id == origin.id
      case Some(v) =>
        val root = lineage.getOrElse(throw TransferFailure(Refusal.InvalidInterval,Some(k)))
        requireRead(one(s,latestVersionQuery(s,root))(_.getInt(1)).contains(v),Refusal.InvalidInterval,k)
        // Since the selected version is the latest and closed intervals end at switched versions,
        // half-open version membership here is since <= v with an absent upper cut.
        val candidates = rows(s,openPieceQuery(s,root,ordinal)) { r =>
          val major = r.getInt(3); val hiMajor = r.getInt(5); val lo = r.getLong(4); val hi = r.getLong(6)
          requireRead(r.getInt(2) <= v && major == 0 && (hiMajor == 0 || (hiMajor == GenerationRows.openMajor && hi == GenerationRows.openEnd)),Refusal.InvalidInterval,k)
          (uuid(r,1),lo <= ordinal && (hiMajor > 0 || ordinal < hi))
        }.filter(_._2)
        requireRead(candidates.size <= 1,Refusal.InvalidInterval,k)
        candidates.headOption.exists(_._1 == origin.id)
    }
  }

  /** Lock before observing the physical file, and keep it through the caller's range scan/dereference. */
  def lockedHeap(s: ReadSession,kind: Kind = Kind.Interval): Heap = {
    val relation = if (kind == Kind.Generation) generations else intervals
    val table = s.table(relation)
    Sql.exec(s.connection,s"LOCK TABLE ONLY $table IN ACCESS SHARE MODE")
    found(s,Query("""SELECT t.oid::bigint, CASE WHEN t.reltablespace=0 THEN d.dattablespace ELSE t.reltablespace END::bigint,
      pg_catalog.pg_relation_filenode(t.oid)::bigint,
      pg_catalog.pg_relation_size(t.oid)/pg_catalog.current_setting('block_size')::bigint
      FROM pg_catalog.pg_class t JOIN pg_catalog.pg_namespace n ON n.oid=t.relnamespace
      JOIN pg_catalog.pg_database d ON d.datname=pg_catalog.current_database()
      JOIN pg_catalog.pg_am am ON am.oid=t.relam
      WHERE n.nspname=? AND t.relname=? AND t.relkind='r' AND t.relpersistence='p' AND am.amname='heap'
        AND NOT t.relrowsecurity AND NOT EXISTS (SELECT 1 FROM pg_catalog.pg_inherits WHERE inhrelid=t.oid OR inhparent=t.oid)
        AND pg_catalog.pg_relation_filenode(t.oid) IS NOT NULL""",Seq(s.schema,relation)),kind,Refusal.SourceLayout) { r =>
      Heap(HeapFile(r.getLong(1),r.getLong(2),r.getLong(3)),r.getLong(4))
    }
  }

  val intervalColumns = "lineage,kind,since,staged_by,lo_major,lo,origin,until,hi_major,hi"
  def interval(r: ResultSet): Record.Interval = {
    val k = r.getString(2) match {
      case "piece" => SegmentKind.Piece
      case "passage" => SegmentKind.Passage
      case "span" => SegmentKind.Span
      case "context" => SegmentKind.Context
      case _ => throw TransferFailure(Refusal.InvalidInterval,Some(Kind.Interval))
    }
    val row: Record.Interval = Record.Interval(uuid(r,1),k,int(r,3),Option(uuid(r,4)),Position(r.getInt(5),r.getLong(6)),uuid(r,7),int(r,8),Position(r.getInt(9),r.getLong(10)))
    validateIntervals(Vector(row))
    row
  }

  // Scoped to the checked transaction and the ONLY relation selected by the native seek. The table
  // remains locked from the seek through materialization; no TID is an order key or a resume token.
  final case class NativeChild(parent: Key, tuple: String, ordinal: Long, id: Option[UUID], bytes: Long, ready: Option[Record]) {
    def pieceKey: Key = Key(parent.kind,parent.parts ++ Vector(Part.Num(ordinal),Part.Id(id.get)))
  }
  val BatchTupleBytes = 256L

  def requireBatchOrders(s: ReadSession,kind: Kind): Unit = {
    val child = native(kind)
    val more = kind match {
      case Kind.Piece => Vector(versionOrder,key(stages,"job_id","run_id"),key(chunks,"id"),key("ch_search_chunks","id"),key("ch_search_words","id"),
        key("ch_index_profiles","profile"),key("ch_embedding_spaces","id"),key(pieces,"generation","piece_ordinal"))
      case Kind.PieceLink => Vector(key(chunks,"generation","id"),key(passages,"generation","ordinal"))
      case Kind.Span => Vector(key(passages,"generation","ordinal"),key(passages,"generation","id"))
      case _ => Vector.empty
    }
    requireBatchIndexes(s,kind,roots ++ more ++ Option.when(kind!=Kind.Piece)(Ordered(child.table,child.columns)),tune=true)
    if (kind == Kind.Piece) { requirePiecePrefix(s); requireOpenSegments(s) }
  }

  /** The normal equality/seek proof, without three more executions just to set planner preferences.
    * Directed point lookups verify the exact nonpartial unique B-tree and bytewise effective collations.
    * The nonunique piece prefix and the partial open-cut index still have their separate proofs. */
  def requireBatchIndexes(s: ReadSession,kind: Kind,orders: Vector[Ordered],tune: Boolean): Unit = {
    val wanted = orders.map(_ => "(pg_catalog.to_regclass(?),?::text[])").mkString(",")
    val args = orders.flatMap(o => Vector(s.table(o.relation),o.columns.mkString("{",",","}")))
    val modes = if (!tune) "" else ",set_config('enable_seqscan','off',true),set_config('enable_bitmapscan','off',true),set_config('enable_sort','off',true)"
    val q = Query(s"""WITH want(rel,cols) AS (VALUES $wanted),
      db AS (SELECT datlocprovider,datcollate,datlocale FROM pg_catalog.pg_database WHERE datname=current_database())
      SELECT count(*)$modes FROM want w CROSS JOIN db
      WHERE current_setting('server_encoding')='UTF8'
        AND NOT EXISTS (SELECT 1 FROM pg_catalog.pg_inherits WHERE inhparent=w.rel)
        AND EXISTS (SELECT 1 FROM pg_catalog.pg_index i JOIN pg_catalog.pg_class ix ON ix.oid=i.indexrelid
          JOIN pg_catalog.pg_am am ON am.oid=ix.relam WHERE i.indrelid=w.rel AND i.indisvalid AND i.indisready AND i.indisunique
            AND i.indpred IS NULL AND am.amname='btree' AND i.indnkeyatts=cardinality(w.cols)
            AND NOT EXISTS (
              SELECT 1 FROM pg_catalog.generate_subscripts(w.cols,1) p
              LEFT JOIN pg_catalog.pg_attribute a ON a.attrelid=w.rel AND a.attnum=i.indkey[p-1] AND a.attnum>0 AND NOT a.attisdropped
              LEFT JOIN pg_catalog.pg_collation coll ON coll.oid=a.attcollation
              LEFT JOIN pg_catalog.pg_namespace cn ON cn.oid=coll.collnamespace
              WHERE a.attname IS DISTINCT FROM w.cols[p] OR i.indoption[p-1]<>0 OR i.indcollation[p-1]<>a.attcollation
                OR NOT EXISTS (SELECT 1 FROM pg_catalog.pg_opclass oc WHERE oc.oid=i.indclass[p-1] AND oc.opcdefault)
                OR NOT coalesce(a.attcollation=0 OR (coll.collisdeterministic AND (
                  (coll.collprovider='d' AND cn.nspname='pg_catalog' AND (db.datlocprovider='c' AND lower(db.datcollate) IN ('c','posix','c.utf8','c.utf-8') OR
                   db.datlocprovider='b' AND db.datlocale IN ('C','C.UTF-8','PG_UNICODE_FAST'))) OR
                  (coll.collprovider='c' AND lower(coll.collcollate) IN ('c','posix','c.utf8','c.utf-8')) OR
                  (coll.collprovider='b' AND coll.colllocale IN ('C','C.UTF-8','PG_UNICODE_FAST')))),false)))""",args)
    requireRead(one(s,q)(_.getInt(1)).contains(orders.size),Refusal.SourceLayout,kind)
  }

  def batchChildren(s: ReadSession,parent: Key,child: Children,after: Option[Part],limit: Int): Vector[NativeChild] = {
    def parameter(p: Part): Sql.Param = p match {
      case Part.Id(id) => id
      case Part.Num(n) => n
      case Part.Text(t) => t
      case _ => throw TransferFailure(Refusal.InvalidCursor,Some(parent.kind))
    }
    val column = child.columns.last
    val prefix = child.columns.dropRight(1).map(_ + "=?").mkString(" AND ")
    val resume = after.fold("")(_ => s" AND $column>?")
    val from = s"FROM ONLY ${s.table(child.table)} WHERE $prefix$resume ORDER BY $column LIMIT ?"
    val args = parent.parts.map(parameter) ++ after.map(parameter) :+ limit
    val ctid = "ctid::pg_catalog.text"
    parent.kind match {
      case Kind.Piece =>
        val id = if(child.table == pieces) "chunk_id" else "id"
        rows(s,Query(s"SELECT $column,$id $from",args))(r => NativeChild(parent,"",r.getLong(1),Some(uuid(r,2)),BatchTupleBytes,None))
      case Kind.PieceLink =>
        batchLinks(s,parent,from,args,limit)
      case Kind.PublicationTag | Kind.LineageTag | Kind.TagDelta =>
        rows(s,Query(s"SELECT $ctid,${charge(accountFieldBytes("tag"))} $from",args))(r => NativeChild(parent,r.getString(1),0L,None,r.getLong(2),None))
      case _ => throw TransferFailure(Refusal.InvalidRecord,Some(parent.kind))
    }
  }

  private def batchLinks(s: ReadSession,parent: Key,from: String,args: Seq[Sql.Param],limit: Int): Vector[NativeChild] = {
    val kind = Kind.PieceLink
    val q = Query(s"""WITH chosen AS MATERIALIZED (SELECT generation,chunk_id,piece_ordinal,passage_ordinal $from),
      numbered AS MATERIALIZED (SELECT *,row_number() OVER (ORDER BY chunk_id) i FROM chosen)
      SELECT n.i,n.generation,n.chunk_id,n.piece_ordinal,n.passage_ordinal,p.id,p.ordinal,q.generation,q.ordinal
      FROM numbered n
      LEFT JOIN LATERAL (SELECT id,ordinal FROM ONLY ${s.table(chunks)}
        WHERE n.i<? AND generation=n.generation AND id=n.chunk_id LIMIT 2) p ON true
      LEFT JOIN LATERAL (SELECT generation,ordinal FROM ONLY ${s.table(passages)}
        WHERE n.i<? AND generation=n.generation AND ordinal=n.passage_ordinal LIMIT 2) q ON true ORDER BY n.i""",args++Seq(limit,limit))
    val found = rows(s,q) { r =>
      val i = r.getInt(1); val generation = uuid(r,2); val id = uuid(r,3)
      requireRead(parent.parts==Vector(Part.Id(generation)),Refusal.SourceChanged,kind)
      val record = Option.when(i<limit) {
        val pos = r.getInt(4); val passage = r.getInt(5)
        requireRead(uuid(r,6)==id && r.getInt(7)==pos && uuid(r,8)==generation && r.getInt(9)==passage,Refusal.MissingLink,kind)
        Record.PieceLink(generation,id,pos,passage)
      }
      i -> NativeChild(parent,"",0L,Some(id),BatchTupleBytes,record)
    }
    requireRead(found.size<=limit && found.map(_._1)==(1 to found.size).toVector,Refusal.SourceChanged,kind)
    found.map(_._2)
  }

  /** One total prefix across short compared parents. The recursive step limits each parent by the
    * remaining allowance, not by `limit` independently. Only TIDs occupy the recursive working set. */
  def batchShortChildren(s: ReadSession,kind: Kind,parents: Vector[(Key,Option[Key])],limit: Int,remaining: Long): Vector[(Int,Vector[NativeChild])] = {
    val child = native(kind)
    val t = s.table(child.table)
    val suffix = child.columns.last
    val hasPassage = kind==Kind.Span
    val emptyCut: Sql.Param = 0L
    def param(p: Part): Sql.Param = p match {
      case Part.Id(id) => id
      case Part.Num(n) => n
      case Part.Text(t) => t
      case _ => throw TransferFailure(Refusal.InvalidCursor,Some(kind))
    }
    val passType = if(hasPassage) ",?::uuid" else ""
    val passCol = if(hasPassage) ",passage" else ""
    val passWhere = if(hasPassage) " AND passage_id=x.passage" else ""
    val wanted = parents.map(_ => s"(?::int,?::uuid$passType,?::boolean,?::bigint)").mkString(",")
    val args = parents.zipWithIndex.flatMap { case ((parent,cut),i) =>
      Vector[Sql.Param](i+1) ++ parent.parts.map(param) ++ Vector(cut.nonEmpty,cut.map(c => param(c.parts(parent.parts.size))).getOrElse(emptyCut))
    }
    val constraint = s"${child.columns.head}=x.origin$passWhere"
    def seek(after: Boolean): String = {
      val beyond = if(after) s" AND $suffix>x.cut" else ""
      s"ARRAY(SELECT ctid FROM ONLY $t WHERE $constraint$beyond ORDER BY $suffix LIMIT (? - prior.total))"
    }
    val projectedCharge = charge(accountFieldBytes("message_id"))
    val identityCols = child.columns.dropRight(1).mkString(",")
    val expectedColumns = child.columns.dropRight(1).map(c => s"v.$c").mkString(",")
    val point = s"EXISTS(SELECT 1 FROM ONLY $t WHERE $constraint AND $suffix=x.cut LIMIT 1)"
    val query = Query(s"""WITH RECURSIVE want(parent,origin$passCol,has_cut,cut) AS (VALUES $wanted),
      prefix(parent,total,tids,cursor_ok) AS (
        VALUES (0,0,'{}'::tid[],true)
        UNION ALL
        SELECT x.parent,prior.total+cardinality(a.tids),a.tids,CASE WHEN x.has_cut THEN $point ELSE true END
        FROM prefix prior JOIN want x ON x.parent=prior.parent+1
        CROSS JOIN LATERAL (SELECT CASE WHEN x.has_cut THEN ${seek(true)} ELSE ${seek(false)} END AS tids OFFSET 0) a
        WHERE prior.total<? AND prior.cursor_ok
      ), sized AS MATERIALIZED (
        SELECT p.parent,p.cursor_ok,u.pos,u.row_id,v.row_id AS actual,$expectedColumns,v.ordinal,v.bytes
        FROM prefix p LEFT JOIN LATERAL pg_catalog.unnest(p.tids) WITH ORDINALITY AS u(row_id,pos) ON true
        LEFT JOIN LATERAL (SELECT ctid AS row_id,$identityCols,$suffix AS ordinal,$projectedCharge AS bytes
          FROM ONLY $t WHERE ctid=u.row_id LIMIT 2) v ON true
        WHERE p.parent>0
      ), ranked AS MATERIALIZED (
        SELECT *,count(row_id) OVER w AS n,sum(bytes) OVER w AS spent FROM sized
        WINDOW w AS (ORDER BY parent,pos ROWS UNBOUNDED PRECEDING)
      )
      SELECT r.parent,r.pos,r.row_id::text,r.actual::text,${child.columns.dropRight(1).map(c => s"r.$c").mkString(",")},r.ordinal,r.bytes,r.cursor_ok,
        admitted.ok,payload.row_id::text,payload.message_id,payload.message_position,payload.start_byte,payload.end_byte
      FROM ranked r CROSS JOIN LATERAL (SELECT r.cursor_ok AND r.n<? AND r.spent<=? AND r.bytes>=0 AS ok) admitted
      LEFT JOIN LATERAL (SELECT ctid AS row_id,message_id,message_position,start_byte,end_byte
        FROM ONLY $t WHERE admitted.ok AND ctid=r.row_id LIMIT 2) payload ON true ORDER BY r.parent,r.pos""",args++Seq(limit,limit,limit,limit,remaining))
    val read = rows(s,query) { r =>
      val group = r.getInt(1)-1
      requireRead(group>=0 && group<parents.size,Refusal.SourceChanged,kind)
      val parent = parents(group)._1
      val pos = r.getInt(2)
      val at = 5+parent.parts.size
      requireRead(r.getBoolean(at+2),Refusal.InvalidCursor,kind)
      val tid = Option(r.getString(3))
      val result = tid.map { row =>
        requireRead(row==r.getString(4) && parent.parts.indices.forall(i => parent.parts(i)==Part.Id(uuid(r,5+i))),Refusal.SourceChanged,kind)
        val ordinal = r.getLong(at)
        val data = Option.when(r.getBoolean(at+3)) {
          requireRead(row==r.getString(at+4),Refusal.SourceChanged,kind)
          val bytes = SpanBytes(r.getString(at+5),r.getInt(at+6),r.getInt(at+7),r.getInt(at+8))
          val origin = uuid(r,5)
          if (hasPassage) Record.Span(origin,uuid(r,6),ordinal,bytes) else Record.Context(origin,ordinal,bytes)
        }
        NativeChild(parent,row,ordinal,None,r.getLong(at+1),data)
      }
      (group,pos,result)
    }
    val result = read.groupBy(_._1).toVector.sortBy(_._1).map { (i,found) =>
      requireRead(found.map(_._2)==(if(found.head._3.isEmpty) Vector(0) else (1 to found.size).toVector),Refusal.SourceChanged,kind)
      i -> found.flatMap(_._3)
    }
    requireRead(result.map(_._1)==result.indices.toVector && read.flatMap(_._3).size<=limit,Refusal.SourceChanged,kind)
    result
  }

  def loadBatchScalars(s: ReadSession,kind: Kind,positions: Vector[NativeChild]): Vector[Record] = {
    val t = s.table(native(kind).table)
    val tuples = positions.map(p => s"\"${p.tuple}\"").mkString("{",",","}")
    val (projection,columns) = kind match {
      case Kind.Span => "v.generation,v.passage_id,v.ordinal,v.message_id,v.message_position,v.start_byte,v.end_byte" ->
        "generation,passage_id,ordinal,message_id,message_position,start_byte,end_byte"
      case Kind.Context => "v.generation,v.ordinal,v.message_id,v.message_position,v.start_byte,v.end_byte" ->
        "generation,ordinal,message_id,message_position,start_byte,end_byte"
      case Kind.PublicationTag => "v.generation,v.tag" -> "generation,tag"
      case Kind.LineageTag => "v.lineage,v.tag,v.pieces" -> "lineage,tag,pieces"
      case Kind.TagDelta => "v.generation,v.tag,v.delta" -> "generation,tag,delta"
      case _ => throw TransferFailure(Refusal.InvalidRecord,Some(kind))
    }
    // Exact point lookups from admitted TIDs; a missing match remains a row and is refused.
    val q = Query(s"""SELECT w.i,v.row_id::text,$projection
      FROM pg_catalog.unnest(?::tid[]) WITH ORDINALITY AS w(row_id,i)
      LEFT JOIN LATERAL (SELECT ctid AS row_id,$columns FROM ONLY $t WHERE ctid=w.row_id LIMIT 2) v ON true
      ORDER BY w.i""",Seq(tuples))
    def span(r: ResultSet,i: Int): SpanBytes = SpanBytes(r.getString(i),r.getInt(i+1),r.getInt(i+2),r.getInt(i+3))
    val out = rows(s,q) { r =>
      val i = r.getInt(1)-1
      requireRead(i>=0 && i<positions.size && positions(i).tuple==r.getString(2),Refusal.SourceChanged,kind)
      val wanted = positions(i)
      val origin = uuid(r,3)
      requireRead(wanted.parent.parts.head==Part.Id(origin),Refusal.SourceChanged,kind)
      val record: Record = kind match {
        case Kind.Span =>
          val passage = uuid(r,4); val ordinal = r.getLong(5)
          requireRead(wanted.parent.parts(1)==Part.Id(passage) && wanted.ordinal==ordinal,Refusal.SourceChanged,kind)
          Record.Span(origin,passage,ordinal,span(r,6))
        case Kind.Context =>
          val ordinal = r.getLong(4)
          requireRead(wanted.ordinal==ordinal,Refusal.SourceChanged,kind)
          Record.Context(origin,ordinal,span(r,5))
        case Kind.PublicationTag => Record.PublicationTag(origin,r.getString(4))
        case Kind.LineageTag => Record.LineageTag(origin,r.getString(4),r.getLong(5))
        case Kind.TagDelta => Record.TagDelta(origin,r.getString(4),r.getLong(5))
        case _ => throw TransferFailure(Refusal.InvalidRecord,Some(kind))
      }
      i -> record
    }
    requireRead(out.iterator.map(_._1).sameElements(positions.indices.iterator),Refusal.SourceChanged,kind)
    out.map(_._2)
  }

}
