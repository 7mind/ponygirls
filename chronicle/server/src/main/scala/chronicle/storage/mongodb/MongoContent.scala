package chronicle.storage.mongodb

import com.mongodb.client.model.Filters
import java.util.UUID
import ponygirls.mongodb.{Query, ReadUnit}
import scala.concurrent.duration.FiniteDuration
import scala.jdk.CollectionConverters.*

/** What a unit reads of the revisions and of the content they hold.
  *
  * '''What a revision holds.''' A revision's content is the documents of its epoch ([[ContentEpoch]]) below its
  * counts: the heads and the pieces of the messages at the positions below its count of messages, and of each raw
  * file the strides below that file's size. A revision that extends its predecessor holds what the predecessor holds
  * and what it added; a revision's document is written once and never changed, so what a revision holds never
  * changes. Every read here states its positions or its bytes below those counts: a document of an epoch beyond the
  * counts of a revision is a later revision's, or no revision's yet, and is no part of an answer about that revision.
  *
  * A statement takes `within`, its own time bound, where a read under a budget gives its statements one. */
private[mongodb] object Content {
  private def keys(keys: Iterable[(UUID, Int)]): java.util.List[String] = keys.map(Revisions.key(_, _)).toSeq.distinct.asJava
  /** The extent of the revision `revision` of `source`, by a statement that answers nothing of the revision's
    * envelope; None for a revision the source does not have. */
  def extent(unit: ReadUnit, source: UUID, revision: Int, within: Option[FiniteDuration]): Option[RevisionExtent] =
    Revisions.collection.in(unit).first(ContentRows.bounded(Query.id(Revisions.key(source, revision)).projected(Revisions.extentFields), within)).map(Revisions.extent)
  def extent(unit: ReadUnit, source: UUID, revision: Int): Option[RevisionExtent] = extent(unit, source, revision, None)
  /** The extents of the revisions `revisions` of `source`, each that the source has: one statement, by their keys. */
  def extents(unit: ReadUnit, source: UUID, revisions: Iterable[Int]): Map[Int, RevisionExtent] = if (revisions.isEmpty) Map.empty else
    Revisions.collection.in(unit).all(Query(Filters.in("_id", keys(revisions.map(source -> _)))).projected(Revisions.extentFields)).map(Revisions.extent).map(found => found.revision -> found).toMap
  /** The revision `revision` of `source`, its whole document, which holds the envelope; None for a revision the
    * source does not have. */
  def revision(unit: ReadUnit, source: UUID, revision: Int, within: Option[FiniteDuration]): Option[StoredRevision] =
    Revisions.collection.in(unit).first(ContentRows.bounded(Query.id(Revisions.key(source, revision)), within)).map(Revisions.revision)
  def revision(unit: ReadUnit, source: UUID, revision: Int): Option[StoredRevision] = this.revision(unit, source, revision, None)
  /** The revisions `keys`, each a source and a revision of it, whole: each that the store has. One statement, by
    * their keys; a caller bounds how many it names, since each answers its envelope. */
  def revisions(unit: ReadUnit, keys: Iterable[(UUID, Int)]): Map[(UUID, Int), StoredRevision] = if (keys.isEmpty) Map.empty else
    Revisions.collection.in(unit).all(Query(Filters.in("_id", this.keys(keys)))).map(Revisions.revision).map(found => (found.source, found.revision) -> found).toMap
  /** The descriptions of the revisions `keys`, each that the store has: their envelopes and latest times and nothing
    * else of their documents. One statement, by their keys. */
  def descriptions(unit: ReadUnit, keys: Iterable[(UUID, Int)]): Map[(UUID, Int), DescribedRevision] = if (keys.isEmpty) Map.empty else
    Revisions.collection.in(unit).all(Query(Filters.in("_id", this.keys(keys))).projected(Revisions.describedFields)).map(Revisions.described).map(found => (found.source, found.revision) -> found).toMap
  /** What the stored members of the description of the revision `revision` of `source` cost a read
    * ([[Revisions.described]]), by a statement that answers nothing else of the revision; None for a revision the
    * source does not have. */
  def described(unit: ReadUnit, source: UUID, revision: Int, within: Option[FiniteDuration]): Option[Long] =
    Revisions.collection.in(unit).first(ContentRows.bounded(Query.id(Revisions.key(source, revision)).projected(ContentRows.only("described")), within))
      .map(document => ponygirls.mongodb.Stored(Revisions.collection.name, document).long("described"))
}
