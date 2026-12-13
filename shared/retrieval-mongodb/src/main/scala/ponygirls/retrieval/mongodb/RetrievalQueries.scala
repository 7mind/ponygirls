package ponygirls.retrieval.mongodb

import org.bson.{BsonBinary, BsonDocument, BsonNull, BsonValue}
import ponygirls.mongodb.Doc

/** Which sets of owners allow indexing, at the state of one unit: the accounts whose preference documents decide
  * against the service's default, read once for a call that asks about many sources. */
private[mongodb] enum Allowance {
  /** An index without account control: every source is allowed, whatever its owners. */
  case Everyone
  /** The service's default allows: a set is allowed when it has an owner and none of `refusing`. */
  case Unless(refusing: Vector[String])
  /** The service's default refuses: a set is allowed when it has an owner and every one of them is of `allowing`. */
  case Only(allowing: Vector[String])
  private lazy val marked: Set[String] = this match {
    case Everyone => Set.empty
    case Unless(refusing) => refusing.toSet
    case Only(allowing) => allowing.toSet
  }
  /** Reserve space for two copies in pending, the explicit set, predicate operands and the ranking pipeline. */
  def embedded: Boolean = marked.iterator.map(key => Encoded.utf8(key).toLong + Allowance.EntryOverhead).sum <= Allowance.CommandBytes
  def allows(owners: Vector[String]): Boolean = this match {
    case Everyone => true
    case Unless(_) => owners.nonEmpty && !owners.exists(marked)
    case Only(_) => owners.nonEmpty && owners.forall(marked)
  }

}

private[mongodb] object Allowance {
  private val EntryOverhead = 16
  private val CommandBytes = 256L * 1024
}

/** The filters and pipelines of the index's statements over one namespace (`ns`: its key).
  *
  * Source queries begin with the namespace: principal queries can use `audience`, and claims use `queue`.
  * A page of chunks or vectors is read by its `_id`, which a stage computes from the source
  * ([[chunkPages]], [[vectorPages]]). Scope and indexing consent precede all ranking and counting.
  *
  * A filter is a list of clauses, joined by `$and` where it is sent: no two clauses share a document, so none can
  * replace another's operator. */
private[mongodb] final class RetrievalQueries(ns: String) {
  import RetrievalQueries.*

  val namespace: BsonDocument = Doc("ns" -> Doc.text(ns))
  def all(clauses: Seq[BsonDocument]): BsonDocument = Doc("$and" -> Doc.array(clauses))
  private def any(clauses: BsonDocument*): BsonDocument = Doc("$or" -> Doc.array(clauses))
  /** The documents of these keys. */
  def keyed(keys: Iterable[String]): BsonDocument = Doc("_id" -> Doc("$in" -> Doc.texts(keys)))

  /** No expiry, or one after `now`: both are [[Moment.code]]s, which order as their numbers do. */
  def unexpired(now: String): BsonDocument = any(Doc("expires" -> BsonNull.VALUE), Doc("expires" -> Doc("$gt" -> Doc.text(now))))
  /** The owners under `field` allow indexing ([[Allowance.allows]]): there is one, and each of them allows. */
  def allowed(field: String, allowance: Allowance): Vector[BsonDocument] = allowance match {
    case Allowance.Everyone => Vector.empty
    case Allowance.Unless(refusing) => Vector(Doc(s"$field.0" -> Exists), Doc(field -> Doc("$nin" -> Doc.texts(refusing))))
    case Allowance.Only(allowing) => Vector(Doc(s"$field.0" -> Exists), Doc(field -> Doc("$not" -> Doc("$elemMatch" -> Doc("$nin" -> Doc.texts(allowing))))))
  }
  /** The source has a publication under `profile` whose own owners allow: what a semantic query may read. */
  def served(profile: String, allowance: Allowance): Vector[BsonDocument] = Doc("pub.profile" -> Doc.text(profile)) +: allowed("pub.owners", allowance)
  /** The publication is of the head's version. */
  val current: BsonDocument = Doc("$expr" -> op("$eq", Doc.text("$pub.version"), Doc.text("$version")))
  /** The sources in scope, allowed by their owners, whose head has no publication of its own version that `served`
    * would read: a semantic query's `pending`. */
  def pending(profile: String, allowance: Allowance): BsonDocument =
    all(allowed("owners", allowance) :+ Doc("$nor" -> Doc.array(List(all(served(profile, allowance) :+ current)))))

  /** The jobs of `profile`'s queue that a claim may take, by the documents of their sources: not expired at `expiry`
    * (the caller's clock), allowed by their owners, and due. A queued job is due when its earliest retry is not after
    * `retry` (the caller's clock, in microseconds); a claimed job when its lease has ended at `at` (the store's
    * clock, in microseconds: the lease is not after it, which is exactly where its claim is no longer current) or,
    * with `everyClaimed`, whatever its lease: an account-controlled index then decides by the owners' preferences,
    * which no filter can add up. */
  def due(profile: String, expiry: String, retry: Long, at: Long, allowance: Allowance, everyClaimed: Boolean): Vector[BsonDocument] = {
    val queued = all(List(Doc("job.state" -> Doc.text(JobState.Queued.code)), any(Doc("job.retry" -> BsonNull.VALUE), Doc("job.retry" -> Doc("$lte" -> Doc.long(retry))))))
    val claimed = if (everyClaimed) Doc("job.state" -> Doc.text(JobState.Running.code))
      else all(List(Doc("job.state" -> Doc.text(JobState.Running.code)), Doc("job.lease" -> Doc("$lte" -> Doc.long(at)))))
    Vector(namespace, Doc("queue" -> Doc.text(profile)), unexpired(expiry)) ++ allowed("owners", allowance) :+ any(queued, claimed)
  }
  /** The key of the index `queue`, which the claim's read is told to use. */
  val queueIndex: BsonDocument = Doc("ns" -> Doc.int(1), "queue" -> Doc.int(1), "_id" -> Doc.int(1))
  val byKey: BsonDocument = Doc("_id" -> Doc.int(1))

  /** The keys of the pages of the chunks that `head` names (a path of a source's document), as a stage computes them. */
  private def chunkPages(head: String): BsonValue = Doc("$map" -> Doc(
    "input" -> op("$range", Doc.int(0), Doc("$size" -> Doc.text(s"$$$head.starts"))),
    "in" -> op("$concat", Doc.text(s"$$$head.id"), Doc.text("/"), Doc("$toString" -> Doc.text("$$this")))))
  /** The keys of the pages of the vectors of the source's publication. */
  private val vectorPages: BsonValue = Doc("$map" -> Doc(
    "input" -> op("$range", Doc.int(0), Doc.text("$pub.chunks.count"), Doc.int(MongoRetrieval.PageVectors)),
    "in" -> op("$concat", Doc.text("$pub.job"), Doc.text("/"), Doc("$toString" -> Doc.text("$$this")))))
  /** The cosine distance of a stored vector from `vector`, as the in-memory index computes it: one less the
    * similarity, which is cut to -1 and 1. */
  private def distance(vector: Array[Float]): BsonValue =
    op("$subtract", Doc.double(1.0), op("$max", Doc.double(-1.0), op("$min", Doc.double(1.0), op("$similarityCosine", Doc.text("$held.v"), Doc.vector(vector)))))
  /** A join of the pages whose keys the field `local` holds, each through `pipeline`; `let`: a variable of the
    * pipeline and the path of the joining document it is. */
  private def lookup(from: String, local: String, as: String, let: Option[(String, String)], pipeline: List[BsonDocument]): BsonDocument = {
    val joined = Doc("from" -> Doc.text(from), "localField" -> Doc.text(local), "foreignField" -> Doc.text("_id"), "as" -> Doc.text(as), "pipeline" -> Doc.array(pipeline))
    let.foreach((name, path) => joined.append("let", Doc(name -> Doc.text(path))))
    Doc("$lookup" -> joined)
  }
  private def set(field: String, value: BsonValue): BsonDocument = Doc("$set" -> Doc(field -> value))
  private def keep(fields: Seq[String]): BsonDocument = Doc("$project" -> Doc(fields.map(_ -> Doc.int(1))*))
  private def sort(order: (String, Int)*): BsonDocument = Doc("$sort" -> Doc(order.map((field, direction) => field -> Doc.int(direction))*))
  private def limit(count: Int): BsonDocument = Doc("$limit" -> Doc.int(count))
  private def unwind(field: String): BsonDocument = Doc("$unwind" -> Doc.text(field))

  /** Candidate identities only. For split keys, intersect each slice with the query's keys before collecting the
    * union by ordinal. No negative predicate or final rank ever uses these digests. */
  def wordCandidates(scope: Seq[BsonDocument], head: String, clauses: Vector[Vector[BsonBinary]], maximum: Int): Seq[BsonDocument] = {
    val keyField = s"pieces.${LexicalPages.KeysField}"
    val ordinal = "pieces.n"
    val selected = if (clauses.isEmpty || clauses.exists(_.isEmpty)) List(
      Doc("$match" -> Doc("pieces.id" -> Exists)), Doc("$project" -> Doc("_id" -> Doc.int(0), "n" -> Doc.text(s"$$$ordinal"))))
    else {
      val needles = Doc.array(clauses.flatten.distinct)
      val withKeys = Doc("$match" -> Doc(keyField -> Doc("$in" -> needles)))
      val required = any(clauses.map(keys => Doc("keys" -> Doc("$all" -> Doc.array(keys))))*)
      List(withKeys,
        Doc("$project" -> Doc("n" -> Doc.text(s"$$$ordinal"), "key" -> op("$setIntersection", Doc.text(s"$$$keyField"), needles))),
        unwind("$key"),
        Doc("$group" -> Doc("_id" -> Doc.text("$n"), "keys" -> Doc("$addToSet" -> Doc.text("$key")))),
        Doc("$match" -> required), Doc("$project" -> Doc("_id" -> Doc.int(0), "n" -> Doc.text("$_id"))))
    }
    val pageCandidates = List(keep(Seq(ordinal, if (clauses.isEmpty || clauses.exists(_.isEmpty)) "pieces.id" else keyField)), unwind("$pieces")) ++
      selected :+ limit(maximum)
    scope ++ Seq(
      set("pages", chunkPages(head)),
      keep(Seq("pages")),
      lookup(MongoRetrieval.Chunks, "pages", "found", None, pageCandidates),
      Doc("$match" -> Doc("found.0" -> Exists)), limit(maximum), Doc("$project" -> Doc("ordinals" -> Doc.text("$found.n"))))
  }

  /** The nearest sources, each by its nearest chunk, with ties by source key and ordinal. */
  def nearest(scope: Seq[BsonDocument], vector: Array[Float]): Seq[BsonDocument] = scope ++ Seq(
    set("pages", vectorPages),
    lookup(MongoRetrieval.Vectors, "pages", "best", None, List(
      unwind("$held"),
      Doc("$project" -> Doc("_id" -> Doc.int(0), "n" -> Doc.text("$held.n"), "d" -> distance(vector))),
      sort("d" -> 1, "n" -> 1), limit(1))),
    unwind("$best"),
    keep(Seq("best")))

  def nearestWindow(rows: Seq[BsonDocument], window: Int): Seq[BsonDocument] = rows ++ Seq(sort("best.d" -> 1, "_id" -> 1), limit(window))
  /** The distances of word-window candidates use the same cosine as the nearest leg. */
  def distances(pages: Iterable[String], ordinals: Iterable[Int], vector: Array[Float]): Seq[BsonDocument] = Seq(
    Doc("$match" -> keyed(pages)), unwind("$held"),
    Doc("$match" -> Doc("held.n" -> Doc("$in" -> Doc.array(ordinals.map(Doc.int))))),
    Doc("$project" -> Doc("n" -> Doc.text("$held.n"), "d" -> distance(vector))))

  /** The pieces of the pages whose ordinals are asked for, without the keys and the payload not needed here. */
  def piecesOf(pages: Vector[(String, Vector[Int])], analysis: Boolean): Seq[BsonDocument] = {
    val fields = if (analysis) Seq("n", LexicalPages.Analysis)
      else Seq("n", "id", "text", "field", "pointer", "start", "end", "explicit", LexicalPages.Segments)
    val wanted = Doc("$switch" -> Doc("branches" -> Doc.array(pages.map { (id, ordinals) =>
      Doc("case" -> op("$eq", Doc.text("$_id"), Doc.text(id)), "then" -> Doc.array(ordinals.map(Doc.int)))
    }), "default" -> Doc.array(Vector.empty)))
    Seq(Doc("$match" -> keyed(pages.map(_._1))), keep(fields.map("pieces." + _)),
      Doc("$project" -> Doc("pieces" -> Doc("$filter" -> Doc("input" -> Doc.text("$pieces"), "cond" -> op("$in", Doc.text("$$this.n"), wanted))))))
  }
  /** How many vectors the pages `pages` hold together. */
  def heldIn(pages: Iterable[String]): Seq[BsonDocument] = Seq(
    Doc("$match" -> keyed(pages)),
    Doc("$group" -> Doc("_id" -> BsonNull.VALUE, "n" -> Doc("$sum" -> Doc("$size" -> Doc.text("$held"))))))

  /** The state of the index at `now` ([[MongoRetrieval.indexState]]): of the namespace's sources that are eligible,
    * not expired and allowed by their owners, how many there are, how many have their head published under `profile`
    * as a semantic query reads a publication, and of the rest how many have a job of the head under the profile that
    * a failed attempt returned. One answer, of one state. */
  def state(profile: String, now: String, allowance: Allowance): Seq[BsonDocument] = {
    val embedded = all(served(profile, allowance) :+ current)
    val counted = List(Doc("$count" -> Doc.text("n")))
    val returned = all(List(Doc("$nor" -> Doc.array(List(embedded))), Doc("job.profile" -> Doc.text(profile)), Doc("job.state" -> Doc.text(JobState.Queued.code)),
      Doc("job.attempts" -> Doc("$gt" -> Doc.int(0))), Doc("$expr" -> op("$eq", Doc.text("$job.epoch"), Doc.text("$epoch")))))
    Seq(
      Doc("$match" -> all(Vector(namespace, Doc("eligible" -> Doc.flag(true)), unexpired(now)) ++ allowed("owners", allowance))),
      keep(Seq("version", "epoch", "pub.profile", "pub.version", "pub.owners", "job.profile", "job.state", "job.attempts", "job.epoch")),
      Doc("$facet" -> Doc("sources" -> Doc.array(counted), "embedded" -> Doc.array(Doc("$match" -> embedded) :: counted), "failed" -> Doc.array(Doc("$match" -> returned) :: counted))))
  }
}
private[mongodb] object RetrievalQueries {
  private val Exists: BsonValue = Doc("$exists" -> Doc.flag(true))
  /** An operator of an expression over its arguments. */
  private def op(name: String, arguments: BsonValue*): BsonDocument = Doc(name -> Doc.array(arguments))
}
