package ponygirls.retrieval.mongodb

import cats.effect.IO
import java.time.Instant
import org.bson.BsonDocument
import ponygirls.mongodb.{Doc, Index, MongoFailure, MongoStore, Query, ReadUnit, Reads, WriteUnit}
import ponygirls.retrieval.{CandidatePolicy, IndexProbe, IndexState, RetrievalChecks, RetrievalError, RetrievalLayout, RetrievalMode, RetrievalProfile, RetrievalReads, RetrievalStore, RetrievalUnit, WorkClaim}
import ponygirls.retrieval.lexical.LexicalRule
import ponygirls.runtime.RuntimeFailure
import ponygirls.storage.StorageFailure
import scala.concurrent.duration.*

/** Where an account-controlled index finds the accounts' indexing preferences: documents of a collection of the
  * same store, which the service's account adapter writes in units of that store. What `PreferenceRows` is to the
  * ClickHouse index. This type is all the index knows of the account adapter: the service that wires both gives it.
  *
  * '''The documents.''' At most one for an account: the document of the account `owner` has the `_id`
  * `prefix + key(owner)`. Its fields: `choice`, the account's own choice, a boolean or null; `override`, an
  * administrator's, a boolean or null, which is before the account's own; `epoch`, a 64-bit integer, 0 or more, that
  * grows at each change of what the account effectively allows and never falls (the account library's
  * `IndexingPreference(choice, overrideChoice, epoch)`, field for field). '''A missing document''', and one whose
  * `choice` and `override` are both null, is an account that has made no choice: the service's default
  * (`defaultEnabled`) decides for it; a missing document's epoch is 0. The fence of a claim is the sum of its
  * source's owners' epochs.
  *
  * '''How they are read.''' In the unit of work that asks, never outside one, and at each call: a preference
  * committed before the unit's state decides, one committed later does not, and what the unit itself wrote before
  * the call is read with it. A call about one source reads its owners' documents by their `_id`s. A call about many
  * sources (a query, the state of the index, a claim) reads every document once, by the range of `_id`s that begin
  * with `prefix`, and puts the accounts that decide against the default into its statement: its cost grows with the
  * accounts that have a document. Nothing of a preference is kept between calls. '''A document that is not as
  * stated here''' (a choice or an override that is neither a boolean nor null, an epoch that is no 64-bit integer or
  * is below 0, a field that is missing) fails the call that reads it `stored-row`: a call about one source where
  * the document is an owner's, a call about many sources whoever's it is. It is never read as a default, and it
  * neither hides a source nor shows one.
  *
  * @param collection the collection of the preference documents
  * @param prefix the beginning of their `_id`s; no other document of the collection begins so
  * @param key the rest of an account's `_id`. It must be injective on account ids (the index keeps these keys with a
  *   source and with a publication, never the ids, and decides by comparing them), the same for the same id for ever
  *   (a key that changes leaves what was attributed under the earlier one to nobody), and made of `A-Z a-z 0-9 _ -`
  *   (a digest of the id does all three, as `IndexingPreferenceSql.ownerKey` is one)
  * @param defaultEnabled the service's default for an account that has made no choice (`IndexingPolicy.defaultEnabled`)
  */
final case class PreferenceDocuments(collection: String, prefix: String, key: String => String, defaultEnabled: Boolean)

/** The bounds of an index on MongoDB that are the library's own; all fields required. How many documents and index
  * entries a unit may write is no bound of the library: it is the store's (`MongoLimits.unitDocuments`,
  * `unitIndexEntries`), held by the unit, to which every call declares what it writes.
  *
  * @param unitBytes the most bytes of the sources' documents and the pages that the calls of an index write in one
  *   unit, by an upper estimate of their encoding: counted for the unit, whichever of the library's views and indexes
  *   the calls are made through. The document of an adoption in the ledger is not counted
  * @param pageChunks the most chunks a page of chunks holds
  * @param pageBytes the most bytes a page of chunks has, by an upper estimate of its encoding; at most what a document
  *   may hold (`MongoStore.DocumentBytes`). A chunk whose payload does not fit is cut over several pages */
final case class RetrievalLimits(unitBytes: Int, pageChunks: Int, pageBytes: Int) {
  /** `config` for bounds no index can have. */
  def validate(): Unit = RetrievalChecks(unitBytes >= 1 && pageChunks >= 1 && pageBytes >= 1 && pageBytes <= MongoStore.DocumentBytes,
    "config", "the bounds of a retrieval index are positive, and a page is no larger than a document")
}
object RetrievalLimits {
  /** The production bounds. Bytes of a unit: 32 MiB, a quarter of the 128 MiB that were measured to commit in one
    * transaction at a cache of 1 GiB; a head of 12 MiB and an acceptance of 15 MiB committed in 3.6 s and 2.0 s. A
    * page of chunks: 256 chunks, so that a source of the most chunks the port takes (100 000) is 391 pages, and
    * 8 MiB, half of what a document may hold. */
  val production: RetrievalLimits = RetrievalLimits(32 * 1024 * 1024, 256, 8 * 1024 * 1024)
}

/** The retrieval index of one namespace on the MongoDB runtime (`shared/mongodb-runtime`): the whole of
  * [[RetrievalUnit]] over a unit of a `MongoStore`, as `PostgresRetrieval.on(connection)` is over a connection and
  * `ClickHouseRetrieval.on(view)` over a view of the ClickHouse engine.
  *
  * '''How it is used.''' [[on]] and [[reads]] take part in the unit of work they are given and open none of their
  * own: a service that commits its own documents with a projection puts both into one unit of the store. [[units]]
  * is the index as a [[RetrievalStore]] for code with units of its own (the indexing worker).
  * [[MongoRetrieval.prepare]] makes the collections and indexes, once a database, at a start.
  *
  * '''What it stores''' ([[MongoRetrieval.Collections]]; one set of collections serves every namespace of a
  * database). A source is one document of `retrieval_sources`: its head, its scope, its job and its publication
  * ([[SourceDoc]]). A head's chunks are pages of `retrieval_chunks`, a job's accepted vectors pages of
  * `retrieval_vectors`; a page is read by its `_id`, which the source's document gives, and neither collection has
  * another index. No word has an index entry: a query by words reads the chunks of the sources in its scope.
  * Every document is written by a unit's own writes, and every page is named by a source's document of the same
  * unit; the unit that takes a page's last name away deletes the page.
  *
  * '''The port's guarantees, and how each is kept.'''
  *  - ''One unit, one state.'' Every statement of a call is a statement of the caller's unit, which reads one state
  *    with its own writes (the runtime). So every call, and every call of one unit, answers from one state.
  *  - ''A refusal leaves nothing.'' A call makes its checks and reads first and writes last: a `RetrievalError`, and
  *    the refusal of a unit beyond its bound, is raised before the call's first write.
  *  - ''At most one current claim of a job.'' A claim is the job with a greater fence and a lease on the store's
  *    clock. Every call with a claim reads the source's document and compares epoch, version, the digest of the
  *    chunks, profile, eligibility, expiry, the owners' preferences, the job's id, fence and run, and the lease, at
  *    the unit's instant (`unit.now`). Writing units are serial (the runtime), so no other unit changed the document
  *    between this unit's read and its commit. A lease is judged once a unit: a unit that began inside the lease
  *    commits also when the lease ends before its commit, which is at most the store's bound of a unit later.
  *  - ''A stale claim writes nothing.'' The check precedes every write of the call.
  *  - ''A publication is all or nothing.'' It is one write of the source's document, which comes to name the head's
  *    pages and the job's pages; nothing is copied.
  *  - ''Scope before every limit, count and `pending`.'' Scope and the owners' preferences are the first stage of
  *    each statement that ranks or counts.
  *  - ''A call that changes nothing writes nothing'': the same projection again, an unknown id, a claim that finds
  *    no job, a `fail` of a claim that is not current. A unit of such calls moves no head and cannot be refused for
  *    another writer.
  *
  * '''Search rules.''' The database narrows candidates by digest keys and computes cosine over stored vectors;
  * the process evaluates the shared lexical rule on the stored analysis and uses the port's `Fusion.rank` for the
  * candidate union. Query id prefixes (`RetrievalQuery.under`) are ignored. The read bounds and page layout are
  * described in `shared/retrieval-mongodb/README.md`.
  *
  * '''The bound of a unit.''' The count of what a unit writes is the unit's, not a view's. Before its first write
  * every call declares to its unit what it is about to write (`WriteUnit.admit`): the documents it writes, changes
  * and deletes, and their index entries (a source's document: its `_id`, its place in the queue's index and one for
  * each label of its audience; a page: one). An entry that a call deletes counts as one that it writes: a
  * replacement of a source's document counts the entries of the document it leaves and, of the document it found,
  * those that the one it leaves has not. The unit adds up what is declared in it, by every view of every index and
  * by the caller for its own writes, and fails `unit-too-large` (`ponygirls.storage.StorageFailureClass`) beyond the
  * store's bound of a unit (`MongoLimits.unitDocuments`, `unitIndexEntries`; production's are 25 000 and 100 000);
  * the unit is to be abandoned, as after any failed call; nothing of a call that is refused is counted, so a caller
  * that goes on with the unit has what the unit had counted before. A write of the caller that the caller does not
  * declare is counted by nobody. Beside it the index bounds the bytes of the sources' documents and the pages that
  * its calls write in a unit (`limits.unitBytes`), counted for the unit over all the views and indexes of the
  * library, with the same failure; the new namespace rule document is counted, but a ledger adoption is not.
  *
  * '''The room of one source.''' What a projection admits can always be removed and purged, each in one unit, and
  * replaced by a projection as large as far as documents and index entries go; the rule is not of bytes, and a
  * replacement that is refused for its bytes (its document holds the publication beside the new head) is made as a
  * removal and a projection, in two units. So a projection is refused `unit-too-large`, before its first write,
  * unless a unit of the store has the room its source needs (`SourceDoc.need`): what the largest call about the
  * source can come to declare while it is projected with audiences of no more labels and heads of no more pages, of
  * chunks and of their jobs' vectors. For a source of A labels whose head is P pages of chunks and whose job's
  * vectors are Q pages that is 1 + 3 P + 2 Q documents, and of index entries the greater of 4 + A + 3 P + 2 Q and
  * 3 + 2 A + 3 P + Q: the purge of its document when that names the chunks of three such heads and the vectors of
  * two such jobs, and a replacement as large over a parked head, which writes as many labels as it takes away; and
  * more where the document names a larger earlier head, job or publication. Under the production bounds of the store
  * the largest audience of one source is 49 998 labels, 49 996 for a head of one page of chunks and a job of one
  * page of vectors, and 48 630 for a source of the most chunks. A view cannot read the bound of its unit: the
  * library asks the unit by declaring the greater of what its calls write in the unit, added up, and the room of
  * the largest source they project in it.
  *
  * Under the production bounds of the store the documents of one call about one source are 4 300 at the most (the
  * purge of a source of 100 000 chunks whose head, indexed chunks and publication are three heads and whose
  * publication is of another job than its own: its document, three times 391 pages of chunks and twice 1 563 pages
  * of vectors by their names; a few more where bytes, and not their number, end a head's pages). `putAll` and
  * `purgeAll` exceed with the sources they are given (beyond 12 500 small new sources, beyond 8 333 small ones):
  * their caller gives fewer a unit. A source whose new head's chunks are more than `limits.unitBytes` cannot be
  * projected on this store; nor can one whose document (its audience, attributes and owners, and a number for each
  * page of its chunks) is beyond what a document holds (`MongoStore.DocumentBytes`).
  *
  * `candidatesPerLeg`: the candidate window of a leg of a semantic or hybrid query. `preferences`: the accounts'
  * indexing preferences; None for an index that is not account-controlled. `limits`: the library's own bounds
  * ([[RetrievalLimits.production]] in a service).
  */
final class MongoRetrieval private[mongodb] (val namespace: String, val profile: Option[RetrievalProfile], private[mongodb] val candidatesPerLeg: Int,
  private[mongodb] val preferences: Option[PreferenceDocuments], private[mongodb] val limits: RetrievalLimits, private[mongodb] val searchLimits: SearchLimits, val layout: RetrievalLayout) {
  private[mongodb] def this(namespace: String, profile: Option[RetrievalProfile], candidatesPerLeg: Int, preferences: Option[PreferenceDocuments], limits: RetrievalLimits, searchLimits: SearchLimits) =
    this(namespace, profile, candidatesPerLeg, preferences, limits, searchLimits, RetrievalLayout.Direct)
  def this(namespace: String, profile: Option[RetrievalProfile], candidatesPerLeg: Int, preferences: Option[PreferenceDocuments], limits: RetrievalLimits, layout: RetrievalLayout) =
    this(namespace, profile, candidatesPerLeg, preferences, limits, SearchLimits.production, layout)
  def this(namespace: String, profile: Option[RetrievalProfile], candidatesPerLeg: Int, preferences: Option[PreferenceDocuments], limits: RetrievalLimits) =
    this(namespace, profile, candidatesPerLeg, preferences, limits, SearchLimits.production)
  RetrievalChecks(candidatesPerLeg > 0, "config", "candidate window must be positive")
  RetrievalChecks.text(namespace, 128)
  profile.foreach(_.validate())
  limits.validate()
  val controlsIndexing: Boolean = preferences.nonEmpty
  private[mongodb] val ns: String = Keys.base64(namespace)
  private[mongodb] val queries = new RetrievalQueries(ns)
  private[mongodb] def rankingLimit(mode: RetrievalMode): Int = if (mode == RetrievalMode.Hybrid) candidatesPerLeg * 2 else candidatesPerLeg

  /** The index inside the caller's unit of work: every call reads and writes through `unit` and takes part in it.
    * Nothing here opens or ends a unit. Every call declares what it writes to `unit`: any number of views of one
    * unit, of this index and of others, share the unit's one count. */
  def on(unit: WriteUnit): RetrievalUnit = layout match {
    case RetrievalLayout.Direct => new RetrievalWrites(this, unit)
    case RetrievalLayout.Manifest => new StagedWrites(this, unit, None)
  }
  /** As [[on]], for a unit of the caller that only reads: the view has no call that writes. */
  def reads(unit: ReadUnit): RetrievalReads = readView(unit)
  private def readView(unit: ReadUnit): RetrievalViews = layout match {
    case RetrievalLayout.Direct => new RetrievalViews(this, unit)
    case RetrievalLayout.Manifest => new StagedView(this, unit)
  }

  /** The state of the index at `now`, for the models' readings: `MemoryRetrieval.indexState` states the four
    * numbers, and this is the same call on MongoDB, in the caller's unit. It is no call of the port. One statement
    * at the unit's state (after the read of the accounts' preferences, in an account-controlled index), which the
    * server ends at the store's bound of a statement; nothing is written. `config` for an index without a profile. */
  def indexState(unit: ReadUnit, now: Instant): IndexState = readView(unit).indexState(now, None)
  /** The index's probe for a writer loop of the models' readings: each `state` is [[indexState]] at the instant
    * `clock` gives, in one unit of `store` that only reads, which waits for no unit that writes. `deadline` is the
    * statement's own bound on the server: the server ends a statement that has run that long, and the probe fails
    * `unit-too-long`. It answers numbers or fails, never None. `config` for an index without a profile (a service
    * without an embedding block gives `IndexProbe.none`), for a deadline that is not whole milliseconds, at least
    * one, and for one beyond the store's bound of a statement, after which the client gives a statement up. */
  def probe(store: MongoStore, clock: IO[Instant], deadline: FiniteDuration): IndexProbe = {
    RetrievalChecks(profile.nonEmpty, "config", IndexState.NoProfile)
    RetrievalChecks(deadline >= 1.milli && deadline.toMicros % MongoRetrieval.MicrosPerMilli == 0 && deadline <= store.limits.statement, "config",
      "the probe of an index needs a deadline of whole milliseconds, at least one and at most the store's bound of a statement")
    val index = this
    new IndexProbe {
      def state: IO[Option[IndexState]] = clock.flatMap(now => IO.blocking(store.read(unit => Some(index.readView(unit).indexState(now, Some(deadline))))))
    }
  }

  /** The index as a store: each unit of work is one unit of `store`, a unit that only reads one that waits for no
    * unit that writes.
    *
    * '''The store's own claim''' (`RetrievalStore.claim`, the indexing worker's poll) looks before it claims. A unit
    * that only reads asks what a claim asks first: the claim's refusals, then the claim's read of the queue, at that
    * unit's state and instant. Where it found no job due, the call answers None: it wrote nothing, opened no unit
    * that writes and did not enter the process's queue of writers. Where it found one, a unit that writes makes
    * `claim`, which decides again at its own state: it takes the first due job by id that it finds itself, which is
    * another one when the job the look found was claimed, finished or withdrawn meanwhile, or none. A job that
    * becomes due after the look is found by the next call. Nothing here repeats by itself.
    *
    * '''Failures.''' The four classes every storage port names reach the caller as the runtime raises them
    * (`ponygirls.storage.StorageFailure`: of two processes' units that are open at once the one that ends later
    * fails `conflict-with-writer`, which the worker answers by making the unit again). The runtime's own
    * (`MongoFailure`: `store-unavailable`, `store-fault`, `store-layout`, `stored-row`) and those of its admission
    * (`RuntimeFailure`) are passed on as they are; nothing of such a unit exists. `failureCode` names all of them. */
  def units(store: MongoStore): RetrievalStore = units(store, IO.unit)
  /** [[units]] with an effect between the two units of a claim that found a job due: it runs after the look has
    * ended and before the unit that writes is asked for, and not at all where the look found none. A service's store
    * has none; the suites put another writer there. */
  private[mongodb] def units(store: MongoStore, found: IO[Unit]): RetrievalStore = {
    val index = this
    new RetrievalStore {
      def namespace: String = index.namespace
      def controlsIndexing: Boolean = index.controlsIndexing
      def unit[A](work: RetrievalUnit => A): IO[A] = IO.blocking(store.write { unit =>
        if (index.layout == RetrievalLayout.Manifest) MongoRetrieval.joint(unit, Vector(index))(views => work(views.head))
        else work(index.on(unit))
      })
      def read[A](work: RetrievalReads => A): IO[A] = IO.blocking(store.read(unit => work(index.reads(unit))))
      def claim(leaseSeconds: Int, now: Instant): IO[Option[WorkClaim]] =
        IO.blocking(store.read(unit => index.readView(unit).due(leaseSeconds, now).nonEmpty)).flatMap(due => if (due) found *> unit(_.claim(leaseSeconds, now)) else IO.pure(None))
      def failureCode(error: Throwable): Option[String] = error match {
        case failure: StorageFailure => Some(failure.failureClass.code)
        case failure: MongoFailure => Some(failure.code)
        case failure: RuntimeFailure => Some(failure.code)
        case _ => None
      }
    }
  }
}
object MongoRetrieval {
  /** One switch per listed namespace. Run this as the entire body of `store.write`, with all
    * authority and caller effects inside it, including any final lease check. A refusal caught
    * by the body is raised again on scope exit and so aborts the caller's whole transaction. */
  def joint[A](unit: WriteUnit, indexes: Vector[MongoRetrieval])(work: Vector[RetrievalUnit] => A): A =
    joint(unit, indexes, indexes.iterator.map(_.namespace -> 1).toMap)(work)

  /** A scope with a caller-planned number of switches per namespace. Replays consume no reservation. */
  def joint[A](unit: WriteUnit, indexes: Vector[MongoRetrieval], switches: Map[String, Int])(work: Vector[RetrievalUnit] => A): A = {
    RetrievalChecks(indexes.nonEmpty && indexes.forall(_.layout == RetrievalLayout.Manifest) &&
      indexes.distinctBy(_.namespace).size == indexes.size, "config", "a joint manifest scope requires distinct Manifest namespaces")
    RetrievalChecks(switches.keySet == indexes.iterator.map(_.namespace).toSet && switches.values.forall(_ >= 0), "config", "invalid manifest switch reservation")
    val scope = new StagedWrites.Scope(unit, indexes, switches)
    scope.result(work(indexes.map(new StagedWrites(_, unit, Some(scope)))))
  }

  private val MicrosPerMilli = 1000L
  /** The production candidate window. */
  val CandidatesPerLeg: Int = CandidatePolicy.candidatesPerLeg
  /** The vectors a page of vectors can hold: the page of the ordinal `n` begins at `n - n % PageVectors`. It is part
    * of the layout: every reader finds a vector's page by it. A page of the widest vectors the port takes (4 000
    * dimensions) is 1 MiB. */
  val PageVectors: Int = 64

  /** One document a source ([[SourceDoc]]). Its indexes: `audience`, the access path of a query's scope, and
    * `queue`, the jobs that can be claimed in the order of their sources' ids. */
  val Sources = "retrieval_sources"
  /** The pages of the heads' chunks ([[ChunkPages]]), read by `_id` alone. */
  val Chunks = "retrieval_chunks"
  /** The pages of the jobs' accepted vectors, read by `_id` alone. */
  val Vectors = "retrieval_vectors"
  /** One document an adoption of a manifest ([[MongoManifestLedger]]), read by ranges of `_id`. */
  val Manifests = "retrieval_manifests"
  /** The database layout and the rule identities of its namespaces. */
  val Layouts = "retrieval_layout"
  val Staged = "retrieval_staged"
  val AdmissionAccounts = "retrieval_admission_accounts"
  val AdmissionEdges = "retrieval_admission_edges"
  /** Every collection of the library with its indexes, as [[prepare]] makes them. A store that holds no document of
    * them holds nothing of an index. */
  val Collections: List[(String, List[Index])] = List(
    Sources -> List(Index("audience", Doc("ns" -> Doc.int(1), "audience" -> Doc.int(1)), unique = false), Index("queue", Doc("ns" -> Doc.int(1), "queue" -> Doc.int(1), "_id" -> Doc.int(1)), unique = false)),
    Chunks -> Nil, Vectors -> Nil, Manifests -> Nil, Layouts -> Nil, Staged -> Nil, AdmissionAccounts -> Nil,
    AdmissionEdges -> List(Index("account", Doc("account" -> Doc.int(1)), unique = false)))

  /** The layout of the library's documents, independent of the namespace's lexical identity. */
  val Layout: Int = 2
  private[mongodb] val LayoutId = "layout"
  private[mongodb] val LayoutField = "n"
  val OtherLayout = s"the MongoDB retrieval layout is not version $Layout; rebuild the retrieval index in a fresh layout"

  private[mongodb] def ruleDocument(ns: String): BsonDocument = {
    val rule = LexicalRule.id
    Doc("_id" -> Doc.text(s"rule/$ns"), "name" -> Doc.text(rule.name), "revision" -> Doc.int(rule.revision), "spec_sha256" -> Doc.text(rule.specSha256))
  }
  /** Whether the namespace already has a compatible rule. Only a genuinely empty namespace can be unbound. */
  private[mongodb] def checkRule(unit: ReadUnit, namespace: String, ns: String, within: () => Option[FiniteDuration] = () => None): Boolean =
    checkRuleWith(unit, namespace, ns) { (rows, filter, projection) =>
      rows.first(Query(filter).copy(projection = projection, within = within()))
    }

  private[mongodb] def checkRuleWith(unit: ReadUnit, namespace: String, ns: String)(first: (Reads, BsonDocument, Option[BsonDocument]) => Option[BsonDocument]): Boolean = {
    val layouts = unit.in(Layouts)
    RetrievalChecks(first(layouts, Doc("_id" -> Doc.text(LayoutId)), None).exists(doc => Doc.int(Layout) == doc.get(LayoutField)), "config", OtherLayout)
    val expected = ruleDocument(ns)
    val message = s"the MongoDB retrieval namespace '$namespace' has a missing or incompatible lexical rule; rebuild the retrieval index"
    first(layouts, Doc("_id" -> expected.get("_id")), None) match {
      case Some(found) =>
        RetrievalChecks(expected == found, "config", message)
        true
      case None =>
        RetrievalChecks(first(unit.in(Sources), Doc("ns" -> Doc.text(ns)), Some(Doc("_id" -> Doc.int(1)))).isEmpty, "config", message)
        false
    }
  }

  /** Lays the library's part of a store's database out: its collections and indexes, made where they are missing
    * (`store.direct.ensure`, which leaves what exists as it is), and the number of the layout, written where the
    * database has none. What a service calls at its start, after `store.direct.prepare()` and before it opens an
    * index or a ledger; repeatable, and blocking as the runtime's own calls are. `config` for a database whose
    * layout is another number than [[Layout]]. A database that has the number costs one read of one document
    * beside the calls that make nothing. The number is written in a unit of the store, which is told of the one
    * document: of two processes that lay one database out for the first time at once, one can fail
    * `conflict-with-writer`, and finds the number when it calls again. */
  def prepare(store: MongoStore): Unit = initialize(store)

  def initialize(store: MongoStore): Unit = {
    prepareCollections(store)
    store.write(unit => initialize(unit))
  }

  /** Ensures the index and ledger collections and indexes without writing the layout marker. */
  def prepareCollections(store: MongoStore): Unit =
    Collections.foreach((name, indexes) => store.direct.ensure(name, indexes))

  private val IdentityOnly = Query.all.projected(Doc("_id" -> Doc.int(1)))

  /** Whether this snapshot contains any retrieval or admission data. Layout and rule markers
    * are not data. */
  def hasData(unit: ReadUnit): Boolean =
    Collections.iterator.map(_._1).filterNot(_ == Layouts).exists(name => unit.in(name).first(IdentityOnly).nonEmpty)

  /** Checks or records the layout in the caller's transaction, after collection preparation. The first projection
    * binds its namespace's rule in its own caller's transaction, not during collection preparation. */
  def initialize(unit: WriteUnit): Unit = {
    val layouts = unit.in(Layouts)
    layouts.get(LayoutId) match {
      case Some(held) => RetrievalChecks(Doc.int(Layout) == held.get(LayoutField), "config", OtherLayout)
      case None =>
        RetrievalChecks(!hasData(unit) && layouts.first(IdentityOnly).isEmpty, "config", OtherLayout)
        UnitCounts.declare(unit, 1L, 1L, (0L, 0L))
        layouts.insert(Doc("_id" -> Doc.text(LayoutId), LayoutField -> Doc.int(Layout)))
    }
  }
}
