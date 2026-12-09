package haystack.storage.mongodb

import cats.effect.IO
import com.mongodb.client.model.{Filters, Projections, Sorts}
import haystack.domain.*
import haystack.query.{FindInput, FindKernel, FindPage, Search, SearchInput, SearchResult}
import haystack.retrieval.{HaystackRetrieval, ProjectionPolicy}
import haystack.storage.{CommitSuccess, ItemRepository, Mutation, RecordedWrite}
import java.time.Instant
import ponygirls.auth.{IndexingPolicy, IndexingService}
import ponygirls.auth.mongodb.MongoAccounts
import ponygirls.mongodb.{Doc, MongoStore, Query, ReadUnit, Stored, WriteUnit}
import ponygirls.retrieval.mongodb.MongoRetrieval

/** Items and their ledger share a snapshot with the index and preferences. Qualified keys escape `/`, so a
  * range of revision ids names precisely one item; fixed-width revision numbers sort newest first in that range. */
final class MongoItemRepository(store: MongoStore, projection: Option[(ProjectionPolicy, MongoRetrieval)], indexing: Option[IndexingPolicy]) extends ItemRepository {
  import Documents.*
  private def keyOf(key: ItemKey): Option[String] = try Some(key.qualified) catch { case f: Fault if f.code == "invalid-id" => None }
  private def read[A](work: ReadUnit => A): IO[A] = IO.blocking(store.read(work))
  private def at(unit: ReadUnit, key: String, number: Long): Option[Stored] =
    Option.when(number >= 1 && number <= Int.MaxValue)(revisionKey(key, number)).flatMap(unit.in(Revisions).get).map(Stored(Revisions, _))
  private def readCurrent(unit: ReadUnit, key: String): Option[StoredItem] =
    unit.in(Items).get(key).map(row => storedItem(QualifiedId.decodeKey(key), Stored(Items, row)))
  def current(key: ItemKey): IO[Option[StoredItem]] = keyOf(key).fold(IO.pure(Option.empty[StoredItem]))(k => read(readCurrent(_, k)))
  def revision(key: ItemKey, number: Long): IO[Option[StoredItem]] = keyOf(key).fold(IO.pure(Option.empty[StoredItem])) { k =>
    read(unit => at(unit, k, number).map(storedItem(key, _)))
  }
  def history(key: ItemKey): IO[Vector[RevisionMeta]] = keyOf(key).fold(IO.pure(Vector.empty[RevisionMeta])) { k =>
    val revisions = Query(Filters.and(Filters.gte("_id", k + "/"), Filters.lt("_id", k + "0")))
      .sorted(Sorts.descending("_id")).projected(Projections.exclude("document"))
    read(_.in(Revisions).all(revisions).map { row =>
      val held = Stored(Revisions, row)
      val m = metadata(held)
      RevisionMeta(held.long("revision"), m.modifiedAt, m.modifiedBy, held.text("token"))
    })
  }
  private def currentRow(row: org.bson.BsonDocument): StoredItem = {
    val held = Stored(Items, row)
    storedItem(QualifiedId.decodeKey(held.id), held)
  }
  private def all(unit: ReadUnit): Vector[StoredItem] = {
    val items = Vector.newBuilder[StoredItem]
    unit.in(Items).foreach(Query.all)(row => { items += currentRow(row); () })
    items.result()
  }
  def allCurrent(): IO[Vector[StoredItem]] = read(all)
  override def observedValues(field: String): IO[Vector[String]] =
    if (MongoItemRepository.ValueSets(field)) super.observedValues(field) else IO.raiseError(Fault("not-found", "unknown value set"))
  private def indexable(unit: ReadUnit): StoredItem => Boolean = indexing.fold((_: StoredItem) => true) { policy =>
    val asked = scala.collection.mutable.Map.empty[String, Boolean]
    def allows(owner: String): Boolean = asked.getOrElseUpdate(owner, MongoAccounts.preference(unit, IndexingService.Haystack, owner).enabled(policy))
    item => allows(item.metadata.createdBy) && allows(item.metadata.modifiedBy)
  }
  override def search(input: SearchInput): IO[SearchResult] = IO(Search.search(Vector.empty, input)) *>
    read(unit => Search.search(all(unit), input, indexable(unit)))
  def find(input: FindInput): IO[FindPage] = read(unit => FindKernel.answer(all(unit), input, projection.map(_._2.reads(unit)), indexable(unit)))

  def commit(operation: AcceptedOperation, principal: Principal, now: Instant): IO[CommitSuccess] = IO.blocking(store.write { unit =>
    val identity = writeKey(principal.userId, principal.tokenId, operation.requestId)
    unit.in(Writes).get(identity).map(recorded) match {
      case Some(held) =>
        if (held.userId != principal.userId || held.tokenId != principal.tokenId || held.requestId != operation.requestId) broken("replay identity")
        if (held.digest != operation.digest) Left(Fault("replay-conflict", "request identity belongs to another operation"))
        else held.outcome.map(_.copy(replayed = true))
      case None =>
        val key = operation.key.qualified
        val outcome = Mutation.decide(operation, principal, now, readCurrent(unit, key)).map { stored =>
          saveRevision(unit, stored, principal.tokenId, current = true)
          projection.foreach((policy, index) => index.on(unit).put(policy.project(stored)))
          CommitSuccess(stored.revision, stored.metadata, replayed = false)
        }
        saveWrite(unit, identity, RecordedWrite(principal.userId, principal.tokenId, operation.requestId, operation.digest, outcome, now))
        outcome
    }
  }).flatMap(IO.fromEither)

  private def retain(unit: WriteUnit, identity: String): Unit = {
    val name = folded(identity)
    val key = identityKey(name)
    unit.in(Identities).get(key) match {
      case Some(doc) if Stored(Identities, doc).text("name") == name => ()
      case Some(_) => broken("retained identity")
      case None => write(unit, Identities, Doc("_id" -> text(key), "name" -> text(name)))
    }
  }
  private[mongodb] def saveRevision(unit: WriteUnit, value: StoredItem, token: String, current: Boolean): Unit = {
    val key = value.key.qualified
    write(unit, Revisions, item(value, revisionKey(key, value.revision)).append("token", text(token)))
    if (current) write(unit, Items, item(value, key))
    retain(unit, value.metadata.createdBy)
    if (value.metadata.modifiedBy != value.metadata.createdBy) retain(unit, value.metadata.modifiedBy)
  }
  private[mongodb] def saveWrite(unit: WriteUnit, identity: String, value: RecordedWrite): Unit = {
    write(unit, Writes, ledger(identity, value))
    retain(unit, value.userId)
  }

  /** Project one item per unit so a large item's work does not compete with another item's unit budget. The first
    * page also records the manifest decision; its refusal cannot leave either an adoption or a projection. */
  private[mongodb] def openProjection(opened: WriteUnit => Unit): IO[IO[Unit]] = {
    def page(after: Option[String]): IO[Option[String]] = IO.blocking(store.write { unit =>
      if (after.isEmpty) opened(unit)
      val next = Query(after.fold(Query.all.filter)(key => Filters.gt("_id", key))).sorted(Sorts.ascending("_id"))
      projection.flatMap { (policy, index) => unit.in(Items).first(next).map { row =>
        val current = currentRow(row)
        val key = current.key.qualified
        HaystackRetrieval.reproject(index.on(unit), policy, current, number => at(unit, key, number).map(metadata(_).modifiedBy))
        key
      }}
    })
    def follow(after: Option[String]): IO[Unit] = after.fold(IO.unit)(key => page(Some(key)).flatMap(follow))
    page(None).map(follow)
  }
}

object MongoItemRepository {
  private val ValueSets = Set("type", "status", "importance", "tags")
}
