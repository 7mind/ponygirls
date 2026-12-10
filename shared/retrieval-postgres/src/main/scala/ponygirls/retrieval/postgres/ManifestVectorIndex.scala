package ponygirls.retrieval.postgres

import java.sql.Connection
import ponygirls.retrieval.{RetrievalChecks,Vectors}

/** Provisioned separately from Manifest initialization. All namespaces of this layout share the index for a dimension. */
object ManifestVectorIndex {
  enum State { case Absent, Invalid, Foreign, Ready }

  private[postgres] val relation="pony_retrieval_mf_pieces"
  private val method="hnsw"
  private val opclass="halfvec_cosine_ops"
  private val column="embedding"

  def name(dimensions: Int): String = s"pony_retrieval_mf_hnsw_${Vectors.dimensions(dimensions)}"
  private[postgres] def expression(dimensions: Int,column: String): String =
    s"l2_normalize($column)::halfvec(${Vectors.dimensions(dimensions)})"
  private[postgres] def predicate(dimensions: Int,column: String): String = s"vector_dims($column) = $dimensions"

  private def definition(dimensions: Int): String =
    s"${name(dimensions)} ON $relation USING $method ((${expression(dimensions,column)}) $opclass) WHERE ${predicate(dimensions,column)}"

  def buildSql(dimensions: Int): String = s"CREATE INDEX CONCURRENTLY IF NOT EXISTS ${definition(dimensions)}"
  /** Run only for this definition in Invalid state, not for a foreign object. */
  def dropSql(dimensions: Int): String = s"DROP INDEX CONCURRENTLY IF EXISTS ${name(dimensions)}"
  val analyzeSql=s"ANALYZE $relation"

  // Transactional fixtures use the same definition without CONCURRENTLY.
  private[postgres] def createSql(dimensions: Int): String = s"CREATE INDEX ${definition(dimensions)}"

  // PostgreSQL deparses expressions with pretty=true without redundant parentheses. The dependency check
  // also distinguishes same-spelled overloads, casts or operator classes that do not belong to pgvector.
  private val catalogSql="""SELECT i.indisvalid AND i.indisready AND i.indislive AS usable,
       i.indrelid=pg_catalog.to_regclass(?) AND am.amname=? AND i.indnatts=1 AND i.indkey[0]=0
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
     FROM pg_catalog.pg_class idx
     LEFT JOIN pg_catalog.pg_index i ON i.indexrelid=idx.oid
     LEFT JOIN pg_catalog.pg_am am ON am.oid=idx.relam
     LEFT JOIN pg_catalog.pg_opclass oc ON oc.oid=i.indclass[0]
     WHERE idx.oid=pg_catalog.to_regclass(?)"""

  /** Resolve the same relation and index names as the statements on this connection's search path. */
  def state(c: Connection,dimensions: Int): State = Jdbc.one(c,catalogSql,relation,method,opclass,
    expression(dimensions,column),predicate(dimensions,column),name(dimensions)) { r =>
    if(!r.getBoolean("own")) State.Foreign
    else if(!r.getBoolean("usable")) State.Invalid
    else State.Ready
  }.getOrElse(State.Absent)

  private[postgres] def requireReady(c: Connection,dimensions: Int): Unit = {
    val found=state(c,dimensions)
    RetrievalChecks(found==State.Ready,"config",s"Manifest vector index ${name(dimensions)} is $found; build the adapter's index before opting in")
  }
}
