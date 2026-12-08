package chronicle.storage.mongodb

import chronicle.{ActivityClaimOrderView, ExpressionHintIndex, ReadBudget, SearchIndex, SessionScope, TagSearchQuery}
import chronicle.api.{Facet, FacetsResult, SearchFilter, SearchQuery, SearchResult}
import java.time.Clock

/** The search index over what is published (`StorePart.Search`) and the hints of an expression: of [[SearchIndex]]
  * the search, the facets and the tag catalog, and the port [[ExpressionHintIndex]] ([[hints]]). How far the reader's
  * sessions are embedded again, the last member of [[SearchIndex]], is not built on this storage ([[UnbuiltPorts]]),
  * and neither is the archive index.
  *
  * Unit C5 builds the concern in this file. The rest of the storage names three things of it: this trait,
  * [[SearchPorts.collections]] and [[SearchLimits]]. */
private[mongodb] trait SearchPorts extends SearchIndex with StorageUnits {
  private def later(what: String): Nothing = throw new NotBuilt(what, Some("C5"))
  def search(reader: String, q: SearchQuery, scope: SessionScope, vector: Option[List[Double]], readBudget: ReadBudget): SearchResult = later("SearchIndex.search")
  def facets(reader: String, f: SearchFilter, scope: SessionScope, readBudget: ReadBudget): FacetsResult = later("SearchIndex.facets")
  def tags(reader: String, q: TagSearchQuery, readBudget: ReadBudget): List[Facet] = later("SearchIndex.tags")
  /** The hints of an expression over this store, of a deployment that runs the claim order `order`; each read is
    * judged at `clock`'s instant. */
  def hints(order: ActivityClaimOrderView, clock: Clock): ExpressionHintIndex = later("ExpressionHintIndex")
}
private[mongodb] object SearchPorts {
  /** The collections of the concern, which a start makes with their indexes ([[Catalogue]]). */
  val collections: Vector[Collection] = Vector.empty
}

/** The bounds that the units of the search index and of the expression hints keep ([[Limits.search]]), given to the
  * storage's constructor so that a suite can make them small: none yet. Unit C5 declares them here, each with its
  * reason, and production's values in [[SearchLimits.production]]. */
final case class SearchLimits()
object SearchLimits {
  val production: SearchLimits = SearchLimits()
}
