package blabber.storage

import java.util.Locale
import ponygirls.retrieval.*

/** The search index of the in-memory store: a second implementation of what the shared library's index guarantees to a
  * caller, for lexical queries only (it has no embedding profile, as a server without an embedding endpoint). A source
  * is in scope when it is eligible, not archived unless the query asks, not expired at the query's time, its audience
  * holds one of the query's principals and each filter equals one of its attributes; all of it before counting and
  * paging. A chunk matches when every word of the query (letters and digits, compared without case) is one of its
  * words; a source is found by its best chunk. Stemming, stop words and scores differ from PostgreSQL's: a case that
  * runs on both stores asserts which messages are found, never their order. */
object MemorySearchIndex {
  private val WordSeparator = "[^\\p{L}\\p{N}]+"
  private val MaxQueryUnits = 2048
  private def words(text: String): Vector[String] = text.toLowerCase(Locale.ROOT).split(WordSeparator).toVector.filter(_.nonEmpty)

  def search(sources: Iterable[SourceProjection], query: RetrievalQuery, vector: Option[List[Double]]): RetrievalPage = {
    def unsupported: Nothing = throw RetrievalError.unavailable(UnavailableReason.ScopeNotImplemented)
    val principals=query.admission match {
      case p: Principals if query.among.isEmpty => p
      case _ => unsupported
    }
    val filters=query.filters.map {
      case equal: AttributeFilter.Equal => equal
      case _ => unsupported
    }
    Principals.check(principals)
    RetrievalChecks(query.text.length <= MaxQueryUnits && query.offset >= 0 && query.limit >= 1, "invalid", "invalid retrieval query")
    if (query.mode != RetrievalMode.Lexical) throw RetrievalError.unavailable(UnavailableReason.NotConfigured)
    val wanted = words(query.text)
    val now = query.now.value
    val scoped = sources.filter { source =>
      source.eligible && (query.includeArchived || !source.archived) && source.expiresAt.forall(_.value > now) &&
        source.audience.exists(principals.values) &&
        filters.forall { case AttributeFilter.Equal(key, value) => source.attributes.contains(ProjectionAttribute(key, value)) }
    }
    // A query of no word matches nothing, as an empty text search query does in PostgreSQL.
    val found = if (query.text.nonEmpty && wanted.isEmpty) Vector.empty else scoped.toVector.flatMap { source =>
      source.chunks.flatMap { chunk =>
        val held = words(chunk.text)
        Option.when(wanted.forall(held.contains))(RetrievalHit(source.id, source.version, "", None, None, chunk, held.count(wanted.contains).toDouble))
      }.sortBy(hit => (-hit.score, hit.chunk.id)).headOption
    }.sortBy(hit => (-hit.score, hit.id))
    RetrievalPage(found.slice(query.offset, query.offset + query.limit).toList, found.size.toLong, CountScope.ExactMatches, None, 0L)
  }
}
