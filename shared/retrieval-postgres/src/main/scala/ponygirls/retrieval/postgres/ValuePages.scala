package ponygirls.retrieval.postgres

import ponygirls.retrieval.*
import ponygirls.retrieval.lexical.LexicalRule
import ponygirls.runtime.ServerTimeout
import java.sql.{Connection,ResultSet,SQLException}
import java.util.UUID
import scala.concurrent.duration.*

private[postgres] object ValuePages {
  import Jdbc.*

  private def admitted(sources: RetrievalPlan,corpus: ValueCorpus,publicationAllowance: String,manifest: Boolean): RetrievalPlan = corpus match {
    case ValueCorpus.Heads => sources
    case ValueCorpus.Publications if manifest => sources.copy(sql=s"SELECT g.* FROM (${sources.sql}) g WHERE $publicationAllowance")
    case ValueCorpus.Publications => sources.copy(sql=s"""SELECT s.* FROM (${sources.sql}) s WHERE EXISTS(
      SELECT 1 FROM pony_retrieval_generations g WHERE g.namespace=s.namespace AND g.id=s.published AND $publicationAllowance)""")
  }
  private def attributes(manifest: Boolean): String =
    if(manifest) "JOIN pony_retrieval_mf_pairs a ON a.namespace=s.namespace AND a.root=s.root"
    else "JOIN pony_retrieval_attributes a ON a.namespace=s.namespace AND a.source_id=s.id"
  private val byCount = "n DESC,value"
  def values(ns: String,query: ValuesQuery,publicationAllowance: String,manifest: Boolean): RetrievalPlan = {
    RetrievalChecks(query.limit>=1 && query.limit<=ValuesQuery.MaxLimit,"invalid","invalid retrieval values limit")
    val order=if(query.order==ValueOrder.ByCount) byCount else "value"
    val seek=query.after match {
      case None => RetrievalPlan("true",Nil)
      case Some(ValueCursor.ByValue(value)) if query.order==ValueOrder.ByValue => RetrievalPlan("value>?",List(bytes(value.value)))
      case Some(ValueCursor.ByCount(n,value)) if query.order==ValueOrder.ByCount && n>0 =>
        RetrievalPlan("(n<? OR (n=? AND value>?))",List(n,n,bytes(value.value)))
      case _ => throw RetrievalError("invalid","invalid retrieval values cursor")
    }
    val needle=query.contains.map { raw => RetrievalChecks.encodable(raw); bytes(LexicalRule.fold(raw)) }
    val contains=if(needle.nonEmpty) " AND position(?::bytea IN pony_retrieval_attribute_fold(value))>0" else ""
    val sources=admitted(ScopeSql.sources(ns,query.scope,false,manifest),query.corpus,publicationAllowance,manifest)
    RetrievalPlan(s"""SELECT 0 AS kind,row_number() OVER(ORDER BY $order)::int AS ordinal,value,n FROM (
      SELECT value,n FROM (SELECT a.value,count(*) AS n FROM (${sources.sql}) s ${attributes(manifest)} WHERE a.key=? GROUP BY a.value) buckets
      WHERE ${seek.sql}$contains ORDER BY $order LIMIT ?) page""",sources.args++List(query.key.value)++seek.args++needle.toList++List(query.limit))
  }
  def facets(ns: String,query: FacetsQuery,publicationAllowance: String,manifest: Boolean): RetrievalPlan = {
    val fields=query.fields
    RetrievalChecks(fields.nonEmpty && fields.forall(f => f.kind>=0 && f.limit>0) &&
      fields.distinctBy(_.kind).size==fields.size && fields.iterator.map(_.limit.toLong).sum<=ValuesQuery.MaxLimit,
      "invalid","invalid retrieval facet fields")
    val sources=admitted(ScopeSql.sources(ns,query.scope,false,manifest),query.corpus,publicationAllowance,manifest)
    val fieldRows=fields.map(_ => "(?::int,?::text,?::int)").mkString(",")
    RetrievalPlan(s"""WITH fields(kind,key,lim) AS (VALUES $fieldRows),
      buckets AS MATERIALIZED(SELECT a.key,a.value,count(*) AS n FROM (${sources.sql}) s ${attributes(manifest)}
        WHERE a.key IN (SELECT key FROM fields) GROUP BY a.key,a.value)
      SELECT f.kind,row_number() OVER(PARTITION BY f.kind ORDER BY $byCount)::int AS ordinal,value,n
      FROM fields f CROSS JOIN LATERAL(SELECT b.value,b.n FROM buckets b WHERE b.key=f.key ORDER BY $byCount LIMIT f.lim) picked""",
      fields.toList.flatMap(f => List[Value](f.kind,f.key.value,f.limit))++sources.args)
  }

  private val valueSyntaxBytes = "{\"value\": \"\", \"n\": }".length
  private val facetSyntaxBytes = "\"kind\": , \"ordinal\": , ".length
  private val queryCancelled = "57014"
  private def expired(): Nothing = throw RetrievalError.unavailable(UnavailableReason.DeadlineExceeded)

  final class Delivery(budget: ValuesBudget) {
    private val began=System.nanoTime()
    private val admission=budget match {
      case ValuesBudget.Unrestricted => None
      case ValuesBudget.Admitted(within,charge) =>
        RetrievalChecks(within.toNanos>0L,"invalid","invalid retrieval values deadline")
        Some((within,charge))
    }
    def apply[A](c: Connection,page: RetrievalPlan,facets: Boolean)(row: ResultSet => Option[A]): List[A] = admission match {
      case None => rows(c,page.sql+" ORDER BY page.kind,page.ordinal",page.args*)(row).flatten
      case Some((within,charge)) =>
        val cursor="pony_value_page_"+UUID.randomUUID().toString.replace("-","")
        def left(): Long = {
          val nanos=within.toNanos-(System.nanoTime()-began)
          if(nanos<=0) expired()
          nanos
        }
        left()
        val original=one(c,"SELECT current_setting('statement_timeout'),(extract(epoch FROM current_setting('statement_timeout')::interval)*1000)::bigint")(
          r => r.getString(1) -> r.getLong(2)).get
        def withinDeadline[B](run: => B): B = {
          val millis=((left()-1)/1.millis.toNanos+1).min(Int.MaxValue.toLong)
          val tightened=original._2==0 || millis<original._2
          exec(c,ServerTimeout.tightenTransaction(ServerTimeout.Statement),if(tightened) millis else original._2)
          val result=try run catch {
            case e: SQLException if e.getSQLState==queryCancelled && (System.nanoTime()-began>=within.toNanos ||
              (tightened && e.getMessage.contains("statement timeout"))) => expired()
          }
          left()
          result
        }
        val extra=if(facets) s"+$facetSyntaxBytes+length(kind::text)+length(ordinal::text)" else ""
        val measure=s"pony_retrieval_attribute_json_bytes(value)+$valueSyntaxBytes+length(n::text)$extra"
        // The portal owns the snapshot. Its first row is only the charge; FETCH cannot send any values before acceptance.
        withinDeadline(exec(c,s"""DECLARE $cursor NO SCROLL CURSOR FOR WITH selected AS MATERIALIZED(${page.sql})
          SELECT 0 AS lane,bool_and(rule_ok) AS rule_ok,coalesce(sum($measure),0)::bigint AS bytes,
            NULL::int AS kind,NULL::int AS ordinal,NULL::bytea AS value,NULL::bigint AS n FROM selected
          UNION ALL SELECT 1,rule_ok,NULL,kind,ordinal,value,n FROM selected WHERE value IS NOT NULL
          ORDER BY lane,kind,ordinal""",page.args*))
        val cost=withinDeadline(one(c,s"FETCH NEXT FROM $cursor") { r =>
          // The same gate decoder used when delivering rows; this row has no value.
          row(r)
          r.getLong("bytes")
        }).get
        charge(cost)
        val fetched=withinDeadline(rows(c,s"FETCH ALL FROM $cursor")(row)).flatten
        exec(c,s"CLOSE $cursor")
        exec(c,"SELECT set_config('statement_timeout',?,true)",original._1)
        left()
        fetched
    }
  }
}
