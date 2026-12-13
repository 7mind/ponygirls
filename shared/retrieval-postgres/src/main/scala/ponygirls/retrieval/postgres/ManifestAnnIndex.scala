package ponygirls.retrieval.postgres

import java.sql.Connection
import ponygirls.retrieval.{RetrievalError,Vectors}

/** Provisioned separately from Manifest initialization. All namespaces of this layout share the index for a dimension.
  * The index is the one named [[name]] in the schema of the ANN entries relation as the connection's search path resolves it.
  *
  * States: `Absent` (no relation of that name in that schema, or no ANN entries relation); `Foreign` (the name is another
  * relation's, or the definition is not the adapter's own); `Invalid` (the right index, but not valid, ready and live);
  * `Pending` (the right, valid index that PostgreSQL's planner leaves out for this transaction: `indcheckxmin` is set
  * and the catalog row's `xmin` does not precede the snapshot's xmin; plain `CREATE INDEX` or `REINDEX` over broken
  * HOT chains sets the flag, a concurrent build does not; it is `Ready` for a transaction whose snapshot permits);
  * `Ready`. */
object ManifestAnnIndex {
  enum State { case Absent, Invalid, Pending, Foreign, Ready }

  final case class NotReady(state: State) extends RuntimeException

  private[postgres] val relation=ManifestAnn.Entries
  private val method="hnsw"
  private val opclass="halfvec_cosine_ops"
  private val column="embedding"

  def name(dimensions: Int): String = ManifestAnn.indexName(dimensions)
  private[postgres] def expression(dimensions: Int,column: String): String =
    s"l2_normalize($column)::halfvec(${Vectors.dimensions(dimensions)})"
  private[postgres] def predicate(dimensions: Int,column: String): String = s"vector_dims($column) = $dimensions"

  private def definition(dimensions: Int): String =
    s"${name(dimensions)} ON $relation USING $method ((${expression(dimensions,column)}) $opclass) WHERE ${predicate(dimensions,column)}"

  def buildSql(dimensions: Int): String = s"CREATE INDEX CONCURRENTLY IF NOT EXISTS ${definition(dimensions)}"
  /** Run only for this definition in Invalid state, not for a foreign object. It names the index in the schema of the
    * ANN entries relation as `c`'s search path resolves it, the index [[state]] examines, and never a bare name. */
  def dropSql(c: Connection,dimensions: Int): String = {
    val schema=Jdbc.one(c,"""SELECT pg_catalog.quote_ident(n.nspname) FROM pg_catalog.pg_class t
      JOIN pg_catalog.pg_namespace n ON n.oid=t.relnamespace WHERE t.oid=pg_catalog.to_regclass(?)""",relation)(_.getString(1))
    s"DROP INDEX CONCURRENTLY IF EXISTS ${schema.getOrElse(throw new IllegalStateException(s"$relation does not resolve on this connection"))}.${name(dimensions)}"
  }
  val analyzeSql=s"ANALYZE $relation"

  // Transactional fixtures use the same definition without CONCURRENTLY.
  private[postgres] def createSql(dimensions: Int): String = s"CREATE INDEX ${definition(dimensions)}"

  // PostgreSQL deparses expressions with pretty=true without redundant parentheses. The dependency check
  // also distinguishes same-spelled overloads, casts or operator classes that do not belong to pgvector.
  // The planner skips an index with indcheckxmin until the catalog row's xmin precedes TransactionXmin, the xmin of
  // the transaction's snapshot (TransactionIdPrecedes: the signed 32-bit difference is negative; the snapshot's
  // 64-bit xmin is reduced to the 32 bits of an xid by the modulus).
  private val catalogSql="""SELECT i.indisvalid AND i.indisready AND i.indislive AS usable,
       NOT i.indcheckxmin OR ((i.xmin::text::bigint - pg_catalog.pg_snapshot_xmin(pg_catalog.pg_current_snapshot())::text::bigint)
         % 4294967296 + 4294967296) % 4294967296 >= 2147483648 AS eligible,
       i.indrelid=t.oid AND am.amname=? AND i.indnatts=1 AND i.indkey[0]=0
       AND oc.opcname=? AND pg_catalog.pg_get_expr(i.indexprs,i.indrelid,true)=?
       AND pg_catalog.pg_get_expr(i.indpred,i.indrelid,true)=?
       AND NOT EXISTS (
         SELECT FROM pg_catalog.pg_depend ref
         WHERE ref.classid='pg_catalog.pg_class'::regclass AND ref.objid=idx.oid
           AND ref.refclassid IN ('pg_catalog.pg_proc'::regclass,'pg_catalog.pg_type'::regclass,
             'pg_catalog.pg_operator'::regclass,'pg_catalog.pg_opclass'::regclass)
           AND NOT EXISTS (
             SELECT FROM pg_catalog.pg_depend member JOIN pg_catalog.pg_extension e ON e.oid=member.refobjid
             WHERE member.classid=ref.refclassid AND member.objid=ref.refobjid AND member.deptype='e'
               AND member.refclassid='pg_catalog.pg_extension'::regclass AND e.extname='vector'
           )
       ) AS own
     FROM pg_catalog.pg_class t
     JOIN pg_catalog.pg_class idx ON idx.relnamespace=t.relnamespace AND idx.relname=?
     LEFT JOIN pg_catalog.pg_index i ON i.indexrelid=idx.oid
     LEFT JOIN pg_catalog.pg_am am ON am.oid=idx.relam
     LEFT JOIN pg_catalog.pg_opclass oc ON oc.oid=i.indclass[0]
     WHERE t.oid=pg_catalog.to_regclass(?)"""

  /** Scalar catalog observation for readers that choose their branch in the statement's snapshot. */
  private[postgres] def observation(dimensions: Int): RetrievalPlan = RetrievalPlan(
    s"""coalesce((SELECT CASE WHEN own IS NOT TRUE THEN '${State.Foreign}'
      WHEN usable IS NOT TRUE THEN '${State.Invalid}' WHEN eligible IS NOT TRUE THEN '${State.Pending}'
      ELSE '${State.Ready}' END FROM ($catalogSql) observed),'${State.Absent}')""",
    List(method,opclass,expression(dimensions,column),predicate(dimensions,column),name(dimensions),relation))

  /** Resolve the ANN entries relation as the rank statement does on this connection's search path, and the index by its
    * name within that relation's schema; the session's other schemas do not take part. Reads the catalog in the
    * transaction's snapshot. */
  def state(c: Connection,dimensions: Int): State = Jdbc.one(c,catalogSql,method,opclass,
    expression(dimensions,column),predicate(dimensions,column),name(dimensions),relation) { r =>
    if(!r.getBoolean("own")) State.Foreign
    else if(!r.getBoolean("usable")) State.Invalid
    else if(!r.getBoolean("eligible")) State.Pending
    else State.Ready
  }.getOrElse(State.Absent)

  private[postgres] def requireReady(c: Connection,dimensions: Int): Unit = {
    val found=state(c,dimensions)
    val remedy=if(found==State.Pending) "its catalog row is too recent for this transaction's snapshot; retry once older transactions end"
      else "build the adapter's index before opting in"
    if(found!=State.Ready) {
      val error=RetrievalError("config",s"Manifest ANN index ${name(dimensions)} is $found; $remedy")
      error.initCause(NotReady(found))
      throw error
    }
  }
}
