package chronicle

import chronicle.api.SearchFilter
import java.nio.charset.StandardCharsets.UTF_8

/** `scope`: the sessions the catalog is confined to ([[SessionScope]]; none: the reader's whole corpus). */
final case class TagSearchQuery(query: String,filter: SearchFilter,afterTag: Option[String],limit: Int,scope: SessionScope=SessionScope.none)

private[chronicle] object TagSearchPolicy {
  val maximumQueryUnits=2048
  val maximumValues=100
  private def structured(value: String): Unit =
    Check(!value.contains('\u0000') && UTF_8.newEncoder().canEncode(value),"invalid","invalid tag search text")

  def validate(q: TagSearchQuery): Unit = {
    Check(q.limit>=1 && q.limit<=maximumValues,"invalid","invalid tag search limit")
    Check(q.query.length<=maximumQueryUnits,"invalid","tag query too long")
    structured(q.query)
    q.afterTag.foreach(structured)
    (q.filter.project.toList++q.filter.gitBranch++q.filter.after++q.filter.before++q.filter.tags).foreach(structured)
  }

  /** Whether the tag catalog lists `tag` for `query`: the fold of the query occurs in the fold of the tag
    * ([[TextFold.position]]), so the empty query lists every tag and nothing in a query is a wildcard. The port's rule
    * (owner decision Q254); PostgreSQL computes it as `strpos` of the two `lower(... COLLATE pg_unicode_fast)`. */
  def matches(tag: String,query: String): Boolean = TextFold.position(tag,query)>0
  /** The order of a tag page and of its cursor: the tags themselves, unfolded, by code point. */
  val order: Ordering[String] = TextOrder.codePoints

  def count(value: Long): Int = {
    Check(value>=0 && value<=Int.MaxValue,"projection","invalid tag count")
    value.toInt
  }
}
