package chronicle
import java.sql.{Connection, PreparedStatement, ResultSet, Types}
import scala.concurrent.duration.{Deadline, DurationInt, FiniteDuration}
import scala.util.Using
import java.util.UUID
import chronicle.api.*
import chronicle.storage.files.{OwnerScope,WriterToken}
import io.circe.Json

/** The process's one pool (restart-robustness spec §5) through one of its admissions: this view the requests',
  * `background` the background admission's shared permits (the Worker's archive: claims, checkpoints, failure records, P0,
  * switch), `maintenance` long background work behind the publication gate (as every staging transaction, `publication`),
  * `control` the renewal permit. Every view closes the one pool. */
final class Database private (config: Config,val profiles: IndexProfileCatalog,runtime: ponygirls.runtime.BlockingJdbcDatabase,lane: Database.Lane,gate: Database.PublicationGate) extends AutoCloseable {
  private def this(config: Config,profiles: IndexProfileCatalog,runtime: ponygirls.runtime.BlockingJdbcDatabase,sizing: ponygirls.runtime.JdbcPoolSizing) =
    this(config,profiles,runtime,Database.Lane.Requests,new Database.PublicationGate(Database.publicationPermits(sizing)))
  /** The compatible pool (fixtures and tools; spec §5): one admission of `maxConnections` less the renewal permit, opened
    * on use, no process claim. The server's is [[Database.service]]. */
  def this(config: Config, profiles: IndexProfileCatalog) = this(config,profiles,
    new ponygirls.runtime.BlockingJdbcDatabase(config.jdbcConfig,ponygirls.runtime.JdbcPoolSizing.compatible(config.databaseLimits),Database.controlConnections),
    ponygirls.runtime.JdbcPoolSizing.compatible(config.databaseLimits))
  private val transactions: ponygirls.runtime.BlockingJdbcTransactions = if(lane==Database.Lane.Requests) runtime else runtime.background
  private def publicationTimeout: FiniteDuration = config.indexing.publicationTimeout(config.databaseLimits)
  private def admitted[A](wait: FiniteDuration)(work: => A): A = if(lane==Database.Lane.Gated) gate.run(wait)(work) else work
  private[chronicle] val indexingDefaultEnabled: Boolean = config.indexingPolicy.defaultEnabled
  /** Keep the verified target on durable ingest receipts. The raw admission may park an obsolete target, but it
    * never changes it. Preference is read only for this admission decision; claim will check it independently. */
  private[chronicle] def ingestTarget(c: Connection,owner: String): OwnerTarget =
    verifyIngestTarget(c,owner,OwnerTargets.read(c,owner,true))
  private[chronicle] def headIngestTarget(c: Connection,owner: String): OwnerTarget = {
    val target=OwnerTargets.read(c,owner,true)
    import ponygirls.auth.{IndexingPreferenceSql,IndexingService}
    IndexingPreferenceSql.lockRead(c,IndexingService.Chronicle,List(IndexingPreferenceSql.ownerKey(owner)))
    verifyIngestTarget(c,owner,target)
  }
  private def verifyIngestTarget(c: Connection,owner: String,target: OwnerTarget): OwnerTarget = {
    if(!profiles.knownProfiles(target.profile) && ChronicleIndexing.allows(c,indexingDefaultEnabled,owner)) profiles.resolve(target.profile)
    target
  }
  private[chronicle] lazy val searchUnits = new PostgresSearchUnits(this,config.indexingPolicy)
  /** The five transaction methods are the boundary of the PostgreSQL adapters (PostgresFailures.boundary): a failure of
    * the runtime or of the publication gate leaves each as a StorageFailure. A callback of `transactionWithin` opens no
    * other unit: the runtime turns only a driver failure caught after its deadline into the deadline's outcome, and an
    * inner unit's failure, already classified, would pass through it with its own class. */
  def transaction[A](f: Connection => A): A = PostgresFailures.boundary(admitted(publicationTimeout)(transactions.transaction(f)))
  def extendedTransaction[A](timeout: FiniteDuration)(f: Connection => A): A = PostgresFailures.boundary(admitted(publicationTimeout)(transactions.extendedTransaction(timeout)(f)))
  def transactionWithin[A](deadline: Deadline)(f: Connection => A): A = PostgresFailures.boundary(admitted(deadline.timeLeft.min(publicationTimeout))(transactions.transactionWithin(deadline)(f)))
  /** Index sweep work must leave a busy publication gate to the actors already using it. */
  private[chronicle] def trySweepTransaction[A](f: Connection => A): Option[A] = PostgresFailures.boundary {
    if(lane==Database.Lane.Gated) gate.tryRun(transactions.transaction(f)) else Some(transactions.transaction(f))
  }
  /** Fixture-only placement: once a shard is held neither publication nor work admission may queue. */
  private[chronicle] def tryPlacementTransaction[A](f: Connection => A): Option[A] = PostgresFailures.boundary {
    if(lane==Database.Lane.Gated) gate.tryRun(transactions.tryTransaction(f)).flatten else transactions.tryTransaction(f)
  }
  private[chronicle] def separateReservedAdmission: Boolean = runtime.reserved ne runtime.background
  private[chronicle] def tryPlacementGateSession[A](f: Connection => A): Option[A] = PostgresFailures.boundary(runtime.reserved.tryTransaction(f))
  /** The background admission's shared permits. */
  lazy val background: Database = new Database(config,profiles,runtime,Database.Lane.Background,gate)
  /** Long background work (PostgresMaintenance, retirements, abandoned generations): each transaction takes a publication gate
    * permit before the background admission. */
  lazy val maintenance: Database = new Database(config,profiles,runtime,Database.Lane.Gated,gate)
  /** A publication's staging transaction: a publication gate permit (waiting at most the publication timeout), then the
    * background admission, its statements under the publication timeout. */
  def publication[A](f: Connection => A): A = PostgresFailures.boundary(gate.run(publicationTimeout)(runtime.background.extendedTransaction(publicationTimeout)(f)))
  private[chronicle] def readPublication[A](f: Connection => A): A =
    PostgresFailures.boundary(gate.run(publicationTimeout)(runtime.background.extendedReadOnlyTransaction(publicationTimeout)(f)))
  /** Lease renewals (restart-robustness spec §4, D3; §5 deviation A): the renewal permit, which no other work takes, so
    * they never wait behind publication statements, failure records or any other transaction for a connection (one
    * connection: the one admission). */
  def control[A](f: Connection => A): A = PostgresFailures.boundary(runtime.reserved.transaction(f))
  /** The publication gate's permits: staging transactions at once, so a publication's search-row writers at most. */
  def publicationPermits: Int = gate.permits
  def close(): Unit = runtime.close()
  /** The start of this database by what its own configuration declares: [[PostgresLifecycle.start]] with
    * ArchiveDeclaration.of(config, profiles), under the embedding identity the configuration states, decided on the
    * adoption the ledger holds when the call begins ([[EmbeddingResolution.declared]]; what the start settles with the
    * ledger is told to no one), for fixtures and tools. The server starts through [[ArchiveLifecycle]]. */
  def initialize(startupCandidateIndexBytes: Long = Database.startupCandidateIndexBytes,report: String => Unit = _ => ()): Unit = {
    val saved=transaction(EmbeddingLedger.saved)
    new PostgresLifecycle(this,config,EmbeddingResolution.declared(config,saved),_ => (),startupCandidateIndexBytes).start(ArchiveDeclaration.of(config,profiles),report)
  }
}
object Database {
  /** The index of migration 017 through which a HEAD switch reads the session's head candidates (S1). */
  val candidateIndex = "ch_archive_fragments_session_candidates"
  /** The operator's build of [[candidateIndex]] beside a serving release (psql, autocommit). */
  val candidateIndexBuild = s"CREATE INDEX CONCURRENTLY IF NOT EXISTS $candidateIndex ON ch_archive_fragments(session_id) WHERE head_candidate"
  /** The largest ch_archive_fragments heap a start builds [[candidateIndex]] on, inside its transaction under the service's
    * statement (30 s) and socket (35 s) timeouts. The build reads the whole heap: the clone's 11.8 GB took 1.8 s with two
    * workers and 4.8 s serially from the page cache; 1 GiB from a disk at 100 MB/s takes about 11 s. */
  val startupCandidateIndexBytes: Long = 1024L*1024*1024
  /** The index of migration 038 over the embedding parts, in whose order a removal selects them
    * (IndexCheckpoints.removeEnded). It is there for that selection: where the planner uses it for the selection's
    * scan, the scan visits entries of embedding parts only. Which rows of the table's main heap a statement reads is
    * the planner's choice for each of its scans (the selection, the joins of the references, the deletion's own scan of
    * the table), and the heap's size bounds each: nothing is promised of the other scans, which can meet decisions
    * while the selection uses the index, nor of a table on which the planner prefers the heap. A statement that
    * removes nothing reads no accepted value, whatever its plan. The index does not bound what a removal reads while
    * kept parts precede the removable ones in its order: every statement passes over them again. */
  val embeddingPartIndex = "ch_index_checkpoints_embedding"
  /** The operator's build of [[embeddingPartIndex]] beside a serving release (psql, autocommit). */
  val embeddingPartIndexBuild = s"CREATE INDEX CONCURRENTLY IF NOT EXISTS $embeddingPartIndex ON ch_index_checkpoints(job_id,run_id,window_ordinal,part) WHERE stage='Embedding'"
  /** The largest ch_index_checkpoints heap a start builds [[embeddingPartIndex]] on, inside its transaction, by the rule
    * of [[startupCandidateIndexBytes]]. The build reads the table's main heap, which holds no accepted value (those are
    * out of line). A threshold of cost. */
  val startupEmbeddingPartIndexBytes: Long = 1024L*1024*1024
  /** The largest ch_search_chunks, as `pg_table_size` measures it (the heap and the out-of-line values, where the
    * stored vectors are, without the indexes), on which a start builds the vector index of the configured dimensions
    * ([[StoredVector.Piece.index]]) inside its transaction, by the rule of [[startupCandidateIndexBytes]]. The build
    * evaluates the index's predicate for every search row, which reads the row's vector, and holds the table against
    * every writer of search rows until the start's transaction ends. A threshold of cost. */
  val startupSearchIndexBytes: Long = 1024L*1024*1024
  /** The GIN index over the word lists of the search rows (migration 036), built by the operator's script or by a start
    * on a small archive. */
  val wordIndex = "ch_search_words_fts"
  /** The operator's script that builds the word lists and [[wordIndex]] beside a serving release. */
  val wordListsScript = "chronicle/scripts/build-036-search-words.sql"
  /** The most rows of ch_search_chunks and of ch_sources for which a start builds the word lists itself, inside its
    * transaction under the service's statement timeout (30 s): 10,000 lists are 9 to 12 s at the measured 0.9 to 1.2 ms
    * a passage, the metadata lists of 50,000 heads about 7 s at 0.14 ms. */
  val startupWordRows: Int = 10000
  val startupWordHeads: Int = 50000
  /** The index of migration 042 on a list's place: its session, as the bytes `uuid_send` gives the id, and its
    * ordinal. The statements for many matches of the MCP search read through it ([[PostgresSearch.statement]],
    * [[Ranked.Placed]]). It is on the expression and not on `session_id` so that no statement of a release before it
    * can use it: the operator builds it beside the serving release, and an index on the column itself changed the
    * plans of that release's statements (docs/drafts/20261204-2000-chronicle-word-search-spec.md, R22). Its
    * expression has no planner statistics ([[placeIndexUnmeasured]]), as `words` has none: the planner then has one
    * fixed estimate for it, which grows with the table as its estimate of a word does. */
  val placeIndex = "ch_search_words_place"
  /** The operator's build of [[placeIndex]] beside a serving release (psql, autocommit); [[placeIndexUnmeasured]]
    * follows it. */
  val placeIndexBuild = s"CREATE INDEX CONCURRENTLY IF NOT EXISTS $placeIndex ON ch_search_words(uuid_send(session_id),ordinal)"
  /** The statistics target 0 of the expression of [[placeIndex]]: `ANALYZE` then stores no statistics of it. It
    * removes no statistics that an `ANALYZE` stored before it; a start removes those ([[PostgresLifecycle]]). */
  val placeIndexUnmeasured = s"ALTER INDEX $placeIndex ALTER COLUMN 1 SET STATISTICS 0"
  /** The largest ch_search_words heap a start builds [[placeIndex]] on, inside its transaction, by the rule of
    * [[startupCandidateIndexBytes]]. The build reads the table's main heap; the lists are out of line unless they
    * are short. A threshold of cost. */
  val startupPlaceIndexBytes: Long = 1024L*1024*1024
  /** The index of migration 045 over the rows of `ch_revision_info` that are not marked superseded: the first
    * [[projectKeyCharacters]] characters of the project of a row's metadata, its session and its revision. A row
    * is marked (`superseded`) only while a later revision of its session is the published one; the index holds the
    * others, whatever their project: the row of each published revision, the rows of heads ahead of their
    * publication, the rows of sessions without one, and what has not been marked yet. Under a filter the relation
    * of the admitted sessions and the corpus of the agents' search read the revisions' rows that are not marked
    * ([[PostgresSearch]], `unmarked`), so the planner can reach them through this index: a project by its first
    * key, another filter's rows by its predicate. The marking looks for the rows that are not marked
    * ([[SupersededRevisions.mark]]). No statement of a release before the migration names the flag, so none
    * implies the index's predicate and none can use the index: the operator can build it beside a serving release. */
  val projectIndex = "ch_revision_info_project"
  /** How many characters of a row's project the first key of [[projectIndex]] holds, `left(metadata->>'project',257)`:
    * one more than the 256 that the project of a search's filter may have ([[SearchPolicy.validate]]).
    *
    * The key is bounded because a stored project is not, within what a B-tree takes: a whole ingest and the
    * declaration of an upload take a project of at most 8,192 bytes of UTF-8 ([[UploadValidation.metadata]]), and
    * a release before that bound asked of a whole ingest's project only that it has an exact UTF-8 encoding and of
    * a declaration's at most 4,096 bytes, so a stored project can be longer; and PostgreSQL refuses a
    * B-tree entry of more than 2,704 bytes on its page of 8 kB. With the whole text as the key, a project that is
    * long and that PostgreSQL's compression of an entry does not shorten stopped the build of the index on an
    * archive that holds such a row, and every insert of such a row after the build. `left` counts characters, and
    * a character is at most four bytes: the key is at most 1,028 bytes, which with the session's id and the
    * revision is an entry within the bound for every text.
    *
    * It is 257 and not 256 so that a statement can ask the index for a filter's project and find what the equality
    * finds. For a text `v` of at most 256 characters, `left(p,257)=v` holds exactly when `p=v`: a `p` of at most 257
    * characters is its own first 257, and a longer one has a first 257 characters, which no such `v` equals. A
    * filter's project is at most 256 characters as PostgreSQL counts them: `Check.text(_,256)` bounds the length of
    * the Java string, which is no less than the number of its characters. With 256, a row whose project goes on
    * after the filter's 256 characters would be found under a project that it does not have. */
  val projectKeyCharacters: Int = 257
  /** The operator's command that adds the flag of migration 045 beside a serving release, before the build of
    * [[projectIndex]], whose predicate names it (psql, autocommit). It changes the catalog alone: the default is a
    * constant, which PostgreSQL keeps there, and no row is rewritten. It takes the table's `ACCESS EXCLUSIVE` lock
    * for that moment, and waits for it behind every transaction that holds the table, with every later statement
    * on the table behind itself: so the refusal that prints it gives it a lock timeout ([[PostgresLifecycle]]). */
  val supersededColumn = "ALTER TABLE ch_revision_info ADD COLUMN IF NOT EXISTS superseded boolean NOT NULL DEFAULT false"
  /** The operator's build of [[projectIndex]] beside a serving release (psql, autocommit), after [[supersededColumn]].
    * The migration's file states the same index, with the number of [[projectKeyCharacters]] written out (a
    * migration is SQL that a start sends as it is): SupersededRevisionsMigrationTest compares what the catalog
    * prints of the index after this build with what it printed after the migration's file made it. */
  val projectIndexBuild = s"CREATE INDEX CONCURRENTLY IF NOT EXISTS $projectIndex ON ch_revision_info(left(metadata->>'project',$projectKeyCharacters),session_id,revision) WHERE NOT superseded"
  /** The largest ch_revision_info, as `pg_table_size` measures it (the heap and the out-of-line values, without the
    * indexes), on which a start builds [[projectIndex]] inside its transaction, by the rule of
    * [[startupCandidateIndexBytes]]. The build evaluates the index's expression for every row that is not marked,
    * which reads the row's `metadata`, stored out of line where the row is large. A threshold of cost. */
  val startupProjectIndexBytes: Long = 1024L*1024*1024
  /** Startup diagnostics of imperative accounts: the active ones, which are suspended while the master switch
    * is off, and the rows whose TOTP secret was sealed with a key other than `keyId`. */
  def activeImperativeAccounts(c: Connection): Int = Sql.one(c,"SELECT count(*) FROM ponygirls_imperative_users WHERE status='active'")(_.getInt(1)).getOrElse(0)
  def imperativeAccountsSealedByAnotherKey(c: Connection,keyId: String): Int = Sql.one(c,"SELECT count(*) FROM ponygirls_imperative_users WHERE totp_key_id<>?",keyId)(_.getInt(1)).getOrElse(0)
  /** Explicit runtime injection for trusted JDBC probes; ownership transfers to Database. Its admissions serve as built
    * (renewals on its reserved view), behind a publication gate of 1, the compatible sizing's. */
  def withRuntime(config: Config, profiles: IndexProfileCatalog, runtime: ponygirls.runtime.BlockingJdbcDatabase): Database =
    new Database(config,profiles,runtime,ponygirls.runtime.JdbcPoolSizing.compatible(config.databaseLimits))
  /** A fixture's pool over a trusted probe factory: the compatible sizing with the renewal permit, as `new Database`. */
  def withFactory(config: Config, profiles: IndexProfileCatalog, factory: ponygirls.runtime.JdbcConnectionFactory): Database = {
    val sizing=ponygirls.runtime.JdbcPoolSizing.compatible(config.databaseLimits)
    new Database(config,profiles,ponygirls.runtime.BlockingJdbcDatabase.withConnectionFactory(config.jdbcConfig,factory,sizing,controlConnections),sizing)
  }
  /** The server's database: the process's one service pool (`pool-already-open` while another is open), of
    * `databaseLimits`' sizing with the renewal permit. */
  def service(config: Config, profiles: IndexProfileCatalog): Database =
    new Database(config,profiles,ponygirls.runtime.BlockingJdbcDatabase.service(config.jdbcConfig,config.databasePool,controlConnections),config.databasePool)
  /** A one-shot command's database (`migrate`): the process's service pool, compatible sizing opened on use (one
    * connection), so a migration beside a serving process stays within the role's headroom. */
  def command(config: Config, profiles: IndexProfileCatalog): Database = {
    val sizing=ponygirls.runtime.JdbcPoolSizing.compatible(config.databaseLimits)
    new Database(config,profiles,ponygirls.runtime.BlockingJdbcDatabase.service(config.jdbcConfig,sizing,controlConnections),sizing)
  }
  /** The renewal permit (spec §5 deviation A): carved from the background admission, or from the one admission of a budget
    * below 8; with one connection none (one admission for everything, as before: a long statement then also delays
    * renewals). */
  val controlConnections = 1
  /** The publication gate's permits L of a pool of `sizing`: its background connections less [[Config.controlReserve]] (the
    * renewal permit and one for short work: 12 → B 5, L 3); 1 for the compatible sizing (no background admission). */
  def publicationPermits(sizing: ponygirls.runtime.JdbcPoolSizing): Int = if(sizing.background==0) 1 else sizing.background-Config.controlReserve
  private[chronicle] enum Lane { case Requests,Background,Gated }
  /** The publication gate (restart-robustness spec §5): `permits` (L), taken before the background admission by every
    * staging transaction and every transaction of long background work, so queued long work holds no admission slot and
    * the background admission keeps a permit for short work; a waiter waits at most its bound (`admission-timeout`, a
    * transient job failure). A holder never takes a second gate or background permit: its callback uses only its own
    * connection (`staging`, PostgresMaintenance's and PassageStorage's steps). */
  private[chronicle] final class PublicationGate(val permits: Int) {
    private val semaphore=new java.util.concurrent.Semaphore(permits,true)
    def tryRun[A](work: => A): Option[A] = {
      // A zero-time try preserves the gate's FIFO order, unlike Semaphore.tryAcquire().
      val acquired=try semaphore.tryAcquire(0L,java.util.concurrent.TimeUnit.NANOSECONDS) catch {
        case _: InterruptedException => Thread.currentThread().interrupt(); throw ponygirls.runtime.RuntimeFailure("admission-interrupted")
      }
      if(!acquired) None else try Some(work) finally semaphore.release()
    }
    def run[A](wait: FiniteDuration)(work: => A): A = {
      val acquired=try semaphore.tryAcquire(wait.toNanos,java.util.concurrent.TimeUnit.NANOSECONDS) catch {
        case _: InterruptedException => Thread.currentThread().interrupt(); throw ponygirls.runtime.RuntimeFailure("admission-interrupted")
      }
      if(!acquired) throw ponygirls.runtime.RuntimeFailure("admission-timeout")
      try work finally semaphore.release()
    }
  }
}
object Sql {
  type Param = String | Int | Long | Boolean | UUID | Null
  def bind(p: PreparedStatement, args: Seq[Param]): Unit = args.zipWithIndex.foreach { case (a,i) => a match {
    case null => p.setNull(i+1,Types.NULL)
    case s: String => p.setString(i+1,s); case n: Int => p.setInt(i+1,n); case n: Long => p.setLong(i+1,n); case b: Boolean => p.setBoolean(i+1,b); case u: UUID => p.setObject(i+1,u)
  }}
  def exec(c: Connection, sql: String, args: Param*): Int = Using.resource(c.prepareStatement(sql)) { p => bind(p,args); if (sql.startsWith("SELECT")) { Using.resource(p.executeQuery())(_ => 0) } else p.executeUpdate() }
  def rows[A](c: Connection, sql: String, args: Param*)(f: ResultSet => A): List[A] = Using.resource(c.prepareStatement(sql)) { p => bind(p,args); Using.resource(p.executeQuery()) { r => val out = List.newBuilder[A]; while(r.next()) out += f(r); out.result() } }
  def one[A](c: Connection, sql: String, args: Param*)(f: ResultSet => A): Option[A] = rows(c,sql,args*)(f).headOption
  def lock(c: Connection, key: String): Unit = exec(c,"SELECT pg_advisory_xact_lock(hashtextextended(?,0))",key)
  def json(r: ResultSet, col: String): Json = Wire.parse(r.getString(col))
}
object PostgresArchive {
  /** Revisions are 32-bit (`ch_sources.revision`, `ch_revisions.revision`, `expectedRevision`): a source at this one takes
    * no further revision. */
  val maxRevision: Int = Int.MaxValue
  val revisionLimit: String = s"a source has at most $maxRevision revisions"
  /** Search rows per insertion statement. A row's vector-index insertion measured 1.5-3.1 ms on the full-size archive copy. */
  val searchRowsPerStatement = 500
  /** The permits of the process's search-row writers (PassageStorage.searchRowWriters), shared by its publications. */
  private[chronicle] val searchRowWriters = new java.util.concurrent.Semaphore(PassageStorage.searchRowWriters)
  /** Messages fetched per round trip while a whole revision's messages are decoded one at a time (`RevisionContent.request`). */
  val claimedMessagesPerFetch = 64
  /** The advisory lock key of a job's publication (restart-robustness spec §4): every staging transaction holds it shared;
    * P0 takes it exclusively, before anything else, so it waits only for staging transactions of the job's earlier attempts
    * (the attempt's own start after it; a later attempt exists only once this claim is stale). */
  def stagingLock(claim: Claim): String = s"staging:${claim.jobId}"
  private[chronicle] def stagingLock(job: UUID): String = s"staging:$job"
}
/** One claimed attempt as the PostgreSQL archive keeps it with its claim (restart-robustness spec §4): the first search-row
  * range of the statement its job's last transient failure stopped in (`transient_range`), the range it stops in itself,
  * and whether it committed work that ends a run of consecutive transient failures: a model answer's checkpoint, a staged
  * resume step or that range. */
final class PostgresAttempt(val transientRange: Option[Int]) extends ClaimAttempt {
  private val advanced=new java.util.concurrent.atomic.AtomicBoolean(false)
  private val stopped=new java.util.concurrent.atomic.AtomicReference[Option[Int]](None)
  def advance(): Unit = advanced.set(true)
  def progressed: Boolean = advanced.get
  def stoppedAt(range: Int): Unit = { stopped.compareAndSet(None,Some(range)); () }
  def stoppedRange: Option[Int] = stopped.get
  override def toString: String = s"ClaimAttempt($transientRange)"
}
object PostgresAttempt {
  /** The attempt this archive handed out with `claim`. Every claim of a PostgreSQL archive carries one; a claim that
    * carries another store's, or none, was not made here. */
  def of(claim: Claim): PostgresAttempt = claim.attempt match {
    case own: PostgresAttempt => own
    case _ => throw DomainError("internal","the claim's attempt was not handed out by this archive")
  }
}
enum TransientOutcome {
  /** Queued until `nextAttempt`, after the `consecutive`-th transient failure in a row. */
  case Held(consecutive: Int,nextAttempt: java.time.Instant)
  /** Failed `database-transient` at the consecutive limit. */
  case Exhausted(consecutive: Int)
  /** Nothing held: the claim ended (superseded by a newer revision, or no longer current). */
  case Ended
}
object Jobs {
  val attemptLimit=5
  val supersededRevision = "superseded-revision"
  /** A transient database failure (restart-robustness spec §4): not charged to the attempts; the job waits Queued until
    * `lease_until` (the next attempt), `delay(k)` after its k-th consecutive one, and fails after `limit` of them. */
  val transientCode = "database-transient"
  final case class TransientBackoff(base: FiniteDuration,factor: Int,cap: FiniteDuration,limit: Int) {
    def delay(consecutive: Int): FiniteDuration = Iterator.iterate(base.min(cap))(value => (value*factor.toLong).min(cap)).drop(consecutive-1).next()
  }
  /** 1, 2, 4, 8, 15, 15, 15, 15, 15 minutes; the tenth fails the job: exhaustion takes at least 90 minutes. */
  val transientBackoff = TransientBackoff(60.seconds,2,15.minutes,10)
  /** A Running job with a valid lease keeps its claim when its source gets a newer revision, and the head job of its
    * source and profile waits for it; every other unfinished job of an older revision ends superseded. */
  def leased(job: String): String = s"$job.state='Running' AND $job.lease_until>clock_timestamp()"
  val superseding = s"state='Failed',error='$supersededRevision',failure_stage=NULL,fence=fence+1,lease_until=NULL"
  /** Runs `update`, an UPDATE of ch_jobs that ends jobs superseded and returns their ids (`RETURNING … id`), and deletes
    * those jobs' annotation partials and chain markers (ANNOT2) in its transaction: no claim reads them again. */
  def supersede(c: Connection,update: String,args: Sql.Param*): Unit =
    AnnotationPartials.ended(c,Sql.rows(c,update,args*)(_.getObject(1,classOf[UUID])))
  /** A job a claim may take: Queued and not held (no next attempt, or its time has come), or Running with an ended
    * lease. A policy-invalidated Running attempt can be replaced immediately, refunding its charge even if that was
    * the last attempt. This also recovers jobs of a worker that never saw the setting change. */
  def invalidated(job: String,epoch: String): String = s"($job.state='Running' AND $job.indexing_epoch<>($epoch))"
  def claimable(job: String,epoch: Long): String = claimable(job,epoch.toString)
  /** [[claimable]] against an SQL expression of the owner's indexing epoch (a column of a joined pair, a parameter). */
  def claimable(job: String,epochSql: String): String =
    s"(${invalidated(job,epochSql)} OR ($job.attempts<$attemptLimit AND (($job.state='Queued' AND ($job.lease_until IS NULL OR $job.lease_until<=clock_timestamp())) OR ($job.state='Running' AND $job.lease_until<clock_timestamp()))))"
  /** Scope the owner targets `t` for selection and cleanup alike. A stage only narrows the take. */
  def ownerFilter(scope: ClaimScope): (String,List[Sql.Param]) = scope match {
    case ClaimScope.AllOwners | ClaimScope.ForStage(_) => ("",Nil)
    case ClaimScope.Owner(owner) => (" AND t.owner=?",List(owner))
  }
  /** NULL is unrouted: either stage may take the job and decide from its checkpoints. */
  def laneFilter(job: String,scope: ClaimScope): String = scope match {
    case ClaimScope.ForStage(stage) => s" AND ($job.embedding_lane IS NULL OR $job.embedding_lane=${stage==IndexLane.Embedding})"
    case ClaimScope.AllOwners | ClaimScope.Owner(_) => ""
  }
  /** Only a dedicated annotation take can preserve an independent prefix writer (migration 072). */
  def takingLane(scope: ClaimScope): String = scope match {
    case ClaimScope.ForStage(IndexLane.Annotation) => ",prefix_producer_fence=CASE WHEN prefix_ready IS NOT NULL THEN fence+1 END"
    case _ => ""
  }
  /** A prefix is independent of the main lease. A held annotation provider does not hold up the embedder;
    * a database hold or another stage's hold does. The offer is bound to the run and indexing epoch by 072. */
  val prefixEligible = s"""j.embedding_lane=false AND j.state IN('Queued','Running') AND j.prefix_completed<j.prefix_ready
    AND (j.state='Running' OR j.lease_until IS NULL OR j.lease_until<=clock_timestamp()
      OR (j.failure_stage='Annotation' AND j.error<>'$transientCode'))"""
  /** A job deferred to the large-job lane: Queued with its window count (only a deferral records one while it is queued). */
  def sized(job: String): String = s"($job.state='Queued' AND $job.total_windows IS NOT NULL)"
  def retry(c: Connection,owner: String,id: UUID,defaultEnabled: Boolean = true): Unit = {
    val target=OwnerTargets.read(c,owner,true).profile
    ChronicleIndexing.requireEnabled(ChronicleIndexing.locked(c,defaultEnabled,owner))
    val head=Sql.one(c,"SELECT s.revision FROM ch_sources s JOIN ch_jobs j ON j.session_id=s.id WHERE j.id=? AND s.owner=? AND NOT s.tombstone FOR UPDATE OF s",id,owner)(_.getInt(1)).getOrElse(throw DomainError("not-found","job not found"))
    val (revision,profile)=Sql.one(c,"SELECT revision,profile FROM ch_jobs WHERE id=? FOR UPDATE",id)(r => (r.getInt(1),r.getString(2))).get
    Check(revision==head,"conflict","job superseded by a newer archive revision")
    Check(profile==target,"conflict","job superseded by the target model profile")
    Sql.exec(c,"UPDATE ch_jobs SET state='Queued',attempts=0,lease_until=NULL,transient_failures=0,transient_range=NULL,fence=fence+1,annotation_retry_epoch=annotation_retry_epoch+1,waiting_since=now(),bulk=false,run_id=CASE WHEN state='Complete' THEN gen_random_uuid() ELSE run_id END,error=CASE WHEN state='Complete' THEN NULL ELSE error END,failure_stage=CASE WHEN state='Complete' THEN NULL ELSE failure_stage END,completed_windows=0,total_windows=NULL WHERE id=?",id)
    // The new epoch starts every window afresh (ANNOT2): no partial of an earlier epoch is kept.
    Sql.exec(c,"DELETE FROM ch_annotation_partials WHERE job_id=?",id)
  }
  /** The jobs of a source whose head just switched to revision `next`: older unfinished jobs end superseded (a leased
    * Running one keeps its claim; Complete and Failed ones are not written) and the new head's job is queued; returns its id.
    * The new job's `waiting_since` and `bulk` follow [[successorOrder]] over its unfinished predecessors, read without a row
    * lock before the supersession (whose UPDATE stays the switch's only job-row lock, as before): the caller holds the
    * source row FOR NO KEY UPDATE, which every writer of these jobs' state, `waiting_since` or `bulk` takes or skips first,
    * and the supersession's own returned ids (not the read) say which of them a valid lease kept. */
  def switched(c: Connection,id: UUID,next: Int,profile: String): UUID = {
    val job=UUID.randomUUID()
    val unfinished=Sql.rows(c,s"""SELECT j.id,j.revision,j.state='Queued',${invalidated("j",ChronicleIndexing.epochOwnerSql("s.owner"))}
      FROM ch_jobs j JOIN ch_sources s ON s.id=j.session_id WHERE j.session_id=? AND j.revision<? AND j.state IN('Queued','Running')""",id,next) { r =>
      Predecessor(r.getObject(1,classOf[UUID]),r.getInt(2),r.getBoolean(3),r.getBoolean(4))
    }
    val ended=Sql.rows(c,s"UPDATE ch_jobs j SET ${Jobs.superseding} WHERE j.session_id=? AND j.revision<? AND j.state IN('Queued','Running') AND (${Jobs.leased("j")}) IS NOT TRUE RETURNING j.id",id,next)(_.getObject(1,classOf[UUID]))
    AnnotationPartials.ended(c,ended)
    val (superseded,kept)=unfinished.partition(predecessor => ended.contains(predecessor.id))
    successorOrder(superseded,kept) match {
      case None => Sql.exec(c,"INSERT INTO ch_jobs(id,session_id,revision,profile,waiting_since,bulk) VALUES(?,?,?,?,now(),false)",job,id,next,profile)
      case Some(predecessor) =>
        // A predecessor an older release queued after the last start fill has no values (until the reseed): now() and fresh.
        Sql.exec(c,"INSERT INTO ch_jobs(id,session_id,revision,profile,waiting_since,bulk) SELECT ?,?,?,?,coalesce(p.waiting_since,now()),coalesce(p.bulk,false) FROM ch_jobs p WHERE p.id=?",job,id,next,profile,predecessor)
    }
    job
  }
  /** An unfinished job of an older revision that a revision switch met: Queued (held and deferred ones included) or Running,
    * and whether that Running attempt's indexing epoch is no longer the owner's (policy-invalidated: reclaimed, not superseded). */
  final case class Predecessor(id: UUID,revision: Int,queued: Boolean,invalidated: Boolean)
  /** The claim-order replacement rules (claim-order spec §5.2; design §3 table): the predecessor whose `waiting_since` and
    * `bulk` the job queued by a revision switch inherits, or None for `now()` and fresh (bulk=false). Appends and full
    * replacements alike (QA-i). Rows of the design's §3 table:
    *  - superseded predecessors (Queued, held, deferred, or Running with an ended lease) → the newest Queued one's, even
    *    beside a lease-ended older Running one (two predecessors: the queued head's, QA-iii); with none Queued, the newest
    *    lease-ended Running one's (r2);
    *  - none superseded, the predecessor kept by its valid lease but policy-invalidated → its values (QA-ii);
    *  - no unfinished predecessor (the source's first job, an opted-out owner's too), or one kept by a valid lease of the
    *    current indexing epoch with no queued successor → None: the new job waits from now() as fresh work (r1; r3 D3a).
    * QA: orchestrator's decision under the agreed specification, owner informed, may be overruled. */
  def successorOrder(superseded: List[Predecessor],kept: List[Predecessor]): Option[UUID] = {
    def newest(candidates: List[Predecessor]): Option[UUID] = candidates.maxByOption(_.revision).map(_.id)
    newest(superseded.filter(_.queued)).orElse(newest(superseded)).orElse(newest(kept.filter(_.invalidated)))
  }
}
/** The Worker's archive (restart-robustness spec §5): over the background view, apart from the requests' archive. */
final case class WorkerArchive(archive: SessionArchive)
/** `raws`: the sizes of the windows in which the raw files are served (RawStream.Policy), which this store states in
  * its pins ([[PostgresRawStore]]). The constructors without them take production's. */
class PostgresArchive(private[chronicle] val db: Database, config: Config, layout: RevisionLayoutPolicy, raws: RawStream.Policy, logger: logstage.IzLogger) extends SessionArchive with SessionReads with RawStore {
  override def indexingProgress(owner: String): Option[Json] = Some(IndexingProgressReader.read(db, config, owner))
  def this(db: Database,config: Config,layout: RevisionLayoutPolicy) = this(db,config,layout,RawStream.Policy.production,logstage.IzLogger())
  def this(db: Database,config: Config) = this(db,config,RevisionLayoutPolicy.production)
  // The graph uses the native primary constructor. Only explicit PG fixture construction overrides this value.
  private[chronicle] def fileStaging: Option[PostgresFileWrites.Staging] = None
  private lazy val files=fileStaging.map(_.selected)
  private lazy val rawStore=new PostgresRawStore(db,this,config,raws,files)
  def raw(reader: String,id: UUID,revision: Option[Int]): RawResult = rawStore.raw(reader,id,revision)
  def manifest(reader: String,judged: AccountReading => Unit,id: UUID,revision: Option[Int]): RawManifest = rawStore.manifest(reader,judged,id,revision)
  def pin(reader: String,judged: AccountReading => Unit,id: UUID,revision: Int,file: Int): RawStore.Pin = rawStore.pin(reader,judged,id,revision,file)
  def window(reader: String,judged: AccountReading => Unit,pin: RawStore.Pin,from: Long,until: Long): Array[Byte] = rawStore.window(reader,judged,pin,from,until)
  private val contextReader=new PostgresContextReader(db,this)
  def readMessageContext(reader: String,id: UUID,view: ContentView,anchor: Span,beforeBytes: Int,afterBytes: Int,budget: ReadBudget): MessageContextResult =
    contextReader.readMessageContext(reader,id,view,anchor,beforeBytes,afterBytes,budget)
  private[chronicle] val messageSearch=new PostgresMessageSearch(db,this,new MessageSearchCursors,SessionMessageSearchPolicy.scanDeadlineMillis)
  def searchSessionMessages(reader: String,id: UUID,view: ContentView,literal: String,cursor: Option[String],limit: Int,budget: ReadBudget): SessionMessageSearchResult =
    messageSearch.searchSessionMessages(reader,id,view,literal,cursor,limit,budget)
  /** What [[visible]] asks of the reader, and of the reader and the owner `owner` (an SQL expression) together: the
    * reader is an enabled user, and the owner is the reader or a member of a group that the reader is a member of.
    * Three arguments, each the reader. */
  private def readerOf(owner: String): String =
    s"EXISTS(SELECT 1 FROM ch_users ru WHERE ru.id=? AND ru.enabled) AND ($owner=? OR EXISTS(SELECT 1 FROM ch_members a JOIN ch_members b ON a.group_id=b.group_id WHERE a.user_id=? AND b.user_id=$owner))"
  val visible = s"EXISTS(SELECT 1 FROM ch_users ou WHERE ou.id=s.owner AND ou.enabled) AND ${readerOf("s.owner")} AND NOT s.tombstone"
  private[chronicle] def ownerIndexingAllowed(ownerSql: String): String = ChronicleIndexing.allowsOwnerSql(config.indexingPolicy.defaultEnabled,ownerSql)
  private[chronicle] val indexingAllowed = ownerIndexingAllowed("s.owner")
  private[chronicle] val indexVisible = s"($visible) AND $indexingAllowed"
  /** The owners of the sources that [[indexVisible]] passes, as a select of their ids: the enabled users who are the
    * reader or members of a group of the reader's, where the reader is an enabled user, and whose indexing is on. A
    * source `s` passes [[indexVisible]] exactly when its owner is one of them and it is no tombstone: of a source
    * [[indexVisible]] reads its owner and its tombstone and nothing else, and what it asks of the owner is asked
    * here of the user's own row, by the same texts ([[readerOf]], [[ownerIndexingAllowed]]) over the user's id,
    * which is the owner's value where a source has that owner. A statement can so ask the owners' conditions once,
    * and not once a source. Three arguments, each the reader, in [[indexVisible]]'s order. */
  private[chronicle] val indexedOwners = s"SELECT ou.id FROM ch_users ou WHERE ou.enabled AND ${readerOf("ou.id")} AND ${ownerIndexingAllowed("ou.id")}"
  def sourceKey(r: IngestRequest): String = Wire.hash(Wire.canonical(Wire.encode(SourceIdentity.codecJson,r.source)))
  val knownProfiles: Set[String] = db.profiles.knownProfiles
  def ingest(owner: String, r: IngestRequest): IngestReceipt = HeadDualWrite.boundary {
    SnapshotValidation.validate(r,config)
    val key = sourceKey(r); val payload = Wire.encode(IngestRequest.codecJson,r); val digest = Wire.hash(Wire.canonical(payload))
    def recorded(c: Connection): Option[(String,IngestReceipt)] =
      Sql.one(c,"SELECT digest,result FROM ch_ingest_receipts WHERE owner=? AND source_key=? AND request_id=?",owner,key,r.requestId) { x =>
        (x.getString("digest"),Wire.decode(IngestReceipt.codecJson,Sql.json(x,"result")))
      }
    def joined(staging: Option[(PostgresFileWrites.External,WriterToken)],decided: IngestReceipt => Unit): IngestReceipt =
      db.searchUnits.writeJoined { (c,_,_,heads) =>
        OwnerTargets.enabled(c,owner,true)
        Sql.lock(c,s"ingest:$owner:$key")
        recorded(c) match {
          case Some((bound,receipt)) =>
            PostgresFileWrites.checkReceipt(c,receipt,files)
            Check(bound==digest,"conflict","request ID bound to different payload")
            decided(receipt)
            receipt
          case None =>
            PostgresUploads.admitIngest(c,owner,key,files)
            val target=db.headIngestTarget(c,owner)
            Sql.exec(c,"INSERT INTO ch_sources(id,owner,source_key) VALUES(?,?,?) ON CONFLICT(owner,source_key) DO NOTHING",
              staging.fold(UUID.randomUUID())(_._2.owner.source),owner,key)
            def source(lock: String): (UUID,Int) = {
              // Resolve the live head's placement in the same statement as its revision. The later switch
              // recheck retains its original source-only lock; the ingest advisory prevents a head change.
              val placement=if(lock.isEmpty) ",(SELECT r.files_binding FROM ch_revisions r WHERE r.session_id=ch_sources.id AND r.revision=ch_sources.revision)" else ""
              Sql.one(c,s"SELECT id,revision,tombstone$placement FROM ch_sources WHERE owner=? AND source_key=?$lock",owner,key) { x =>
                Check(!x.getBoolean("tombstone"),"gone","source purged; use a new collector namespace to restore")
                val revision=x.getInt("revision")
                if(lock.isEmpty && revision>0)
                  PostgresFileRows.requireBinding(PostgresFileRows.decodeBinding(x.getBytes(4)),PostgresFileWrites.binding(files))
                Check(revision == r.expectedRevision,"conflict",s"expected revision mismatch; current=$revision")
                (x.getObject("id",classOf[UUID]),revision)
              }.get
            }
            // Native keeps its late switch lock, so large projections don't block indexing or a purge. The
            // external path likewise takes no placement lock during projection, or while acquiring SQL locks.
            val (id,head) = source("")
            Check(head<PostgresArchive.maxRevision,"too-large",PostgresArchive.revisionLimit)
            staging.foreach { (_,token) => if(token.owner.source!=id) throw PostgresFileWrites.Rescope(id) }
            val next = head+1
            val snapshot=SnapshotProjection(r)
            val written=EpochWriter.write(c,layout,id,head,next,snapshot,() => source(""),staging)
            source(" FOR NO KEY UPDATE")
            Sql.exec(c,"UPDATE ch_sources SET revision=? WHERE id=?",next,id)
            EpochWriter.switched(c,written)
            val receipt = IngestReceipt(r.requestId,id,next,Jobs.switched(c,id,next,target.profile))
            Sql.exec(c,"INSERT INTO ch_ingest_receipts VALUES(?,?,?,?,?::jsonb)",owner,key,r.requestId,digest,Wire.encode(IngestReceipt.codecJson,receipt).noSpaces)
            HeadDualWrite.install(heads,owner,id,next,snapshot,written.lastTimestamp)
            written.finishFiles()
            decided(receipt)
            receipt
        }
      }
    fileStaging match {
      case None => joined(None,_ => ())
      case Some(staging) =>
        val external=staging.selected
        val prospective=db.transaction { c =>
          c.setReadOnly(true)
          OwnerTargets.enabled(c,owner,false)
          Sql.one(c,"SELECT id FROM ch_sources WHERE owner=? AND source_key=?",owner,key)(_.getObject(1,classOf[UUID]))
        }.getOrElse(UUID.randomUUID())
        def staged(id: UUID): IngestReceipt = {
          val token=external.token(id,OwnerScope.Writer,r.requestId)
          staging(token) {
            PostgresFileWrites.confirmed[IngestReceipt,IngestReceipt](done => joined(Some((external,token)),done)) { expected =>
              db.transaction { c =>
                OwnerTargets.enabled(c,owner,true)
                Sql.lock(c,s"ingest:$owner:$key")
                recorded(c).collect { case (`digest`,`expected`) =>
                  PostgresFileWrites.checkReceipt(c,expected,files)
                  expected
                }
              }
            }
          }
        }
        try staged(prospective) catch { case change: PostgresFileWrites.Rescope =>
          // Only a positively abandoned entry, with no byte preparation, may re-enter. Never retry SQL failures.
          try staged(change.abandonedSource) catch { case again: PostgresFileWrites.Rescope =>
            val _ = again.abandonedSource
            throw DomainError("conflict","source changed")
          }
        }
    }
  }
  def authorized(c: Connection, reader: String, id: UUID): Unit = Check(Sql.one(c,s"SELECT 1 FROM ch_sources s WHERE s.id=? AND $visible",id,reader,reader,reader)(_ => true).contains(true),"not-found","session not found")
  private def reading[A](materialization: ReadMaterialization,indexed: Boolean=false)(f: Connection => A): A = IndexedRead.transaction(db,indexed) { c =>
    materialization.begin(c)
    f(c)
  }
  /** A read under a port's budget: its PostgreSQL side is made here, for the read's one transaction. */
  private def reading[A](budget: ReadBudget,indexed: Boolean)(f: (Connection,ReadMaterialization) => A): A = {
    val materialization=ReadMaterialization(budget)
    reading(materialization,indexed)(c => f(c,materialization))
  }
  private[chronicle] def selectView(c: Connection,reader: String,id: UUID,selector: Option[ContentView]): ContentView = selectView(c,reader,id,selector,ReadMaterialization.unrestricted)
  private[chronicle] def selectView(c: Connection,reader: String,id: UUID,selector: Option[ContentView],materialization: ReadMaterialization): ContentView =
    select(c,reader,id,selector,materialization)(view => Sql.one(c,"SELECT 1 FROM ch_revisions WHERE session_id=? AND revision=?",id,view.revision)(_ => ()))._1
  /** The selected view and where its revision's content is stored, resolved with the revision's existence. */
  private[chronicle] def selectContent(c: Connection,reader: String,id: UUID,selector: Option[ContentView],materialization: ReadMaterialization): (ContentView,RevisionContent) =
    select(c,reader,id,selector,materialization)(view => RevisionContent.resolve(c,id,view.revision))
  private def select[A](c: Connection,reader: String,id: UUID,selector: Option[ContentView],materialization: ReadMaterialization)(stored: ContentView => Option[A]): (ContentView,A) = {
    val (head,published,indexed,allowed)=Sql.one(c,s"""SELECT s.revision,g.id AS published,g.revision AS indexed,policy.indexing_allowed
      FROM ch_sources s CROSS JOIN LATERAL (SELECT $indexingAllowed AS indexing_allowed OFFSET 0) policy
      LEFT JOIN ch_generations g ON g.id=s.published AND policy.indexing_allowed
      WHERE s.id=? AND $visible""",id,reader,reader,reader) { r =>
      val revision=r.getInt("indexed"); val index=if(r.wasNull()) None else Some(revision)
      (r.getInt("revision"),Option(r.getObject("published",classOf[UUID])),index,r.getBoolean("indexing_allowed"))
    }.getOrElse(throw DomainError("not-found","session not found"))
    materialization.admit(JsonUtf8Size(Json.obj("revision"->Json.fromInt(head),"published"->published.map(id => Json.fromString(id.toString)).getOrElse(Json.Null),"indexed"->indexed.map(Json.fromInt).getOrElse(Json.Null))))
    val view=selector.getOrElse(ContentView(indexed.getOrElse(head),published))
    Check(view.revision>0,"invalid","content revision must be positive")
    view.generationId.foreach { generation =>
      // A staged generation (migration 026) is not a content view until its switch.
      val (retired,current)=Sql.one(c,s"SELECT retired,coalesce(passage_format IN ${GenerationRows.formatsSql},false) FROM ch_generations g WHERE id=? AND session_id=? AND revision=? AND NOT EXISTS(SELECT 1 FROM ch_staged_generations st WHERE st.generation=g.id)",generation,id,view.revision)(r => (r.getBoolean(1),r.getBoolean(2))).getOrElse(throw DomainError("not-found","content view not found"))
      Check(!retired,"indexed-view-retired","indexed content view was retired by an explicit rebuild")
      Check(current,"unavailable","indexed content view is not in the current passage format")
      Check(allowed,"indexed-view-disabled","indexing is off for this session")
    }
    (view,stored(view).getOrElse(throw DomainError("not-found","content view not found")))
  }
  private[chronicle] def infoQuery(id: UUID,view: ContentView): ReadSources.Query = ReadSources.Query(s"SELECT s.owner,s.revision,g.revision AS indexed,i.metadata,i.source,i.completion,i.redacted FROM ch_sources s JOIN ch_revision_info i ON i.session_id=s.id AND i.revision=? LEFT JOIN ch_generations g ON g.id=s.published AND $indexingAllowed WHERE s.id=?",List(view.revision,id))
  def info(c: Connection,reader: String,id: UUID,selector: Option[ContentView]): SessionInfo = info(c,reader,id,selector,ReadMaterialization.unrestricted)
  def info(c: Connection,reader: String,id: UUID,selector: Option[ContentView],materialization: ReadMaterialization): SessionInfo = {
    val view=selectView(c,reader,id,selector,materialization)
    materialization.admit(ReadSources.bytes(c,infoQuery(id,view)))
    infoForView(c,id,view)
  }
  private[chronicle] def infoForView(c: Connection,id: UUID,view: ContentView): SessionInfo = {
    val query=infoQuery(id,view)
    Sql.one(c,query.sql,query.args*) { row =>
      val idx=row.getInt("indexed"); val indexed=if(row.wasNull()) None else Some(idx)
      SessionInfo(view,id,row.getString("owner"),row.getInt("revision"),indexed,Wire.decode(Metadata.codecJson,Sql.json(row,"metadata")),Wire.decode(SourceIdentity.codecJson,Sql.json(row,"source")),Completion.parse(row.getString("completion")).get,row.getBoolean("redacted"))
    }.getOrElse(throw DomainError("projection","content metadata projection missing"))
  }
  def session(reader: String,id: UUID): SessionInfo = reading(ReadMaterialization.unrestricted,indexed=true)(c => info(c,reader,id,None))
  def readSession(reader: String,id: UUID,selector: Option[ContentView],budget: ReadBudget): SessionResult = reading(budget,indexed=true) { (c,materialization) =>
    val view=selectView(c,reader,id,selector,materialization)
    val total=chunkCount(c,view)
    materialization.admit(ReadSources.sum(List(ReadSources.bytes(c,infoQuery(id,view)),chunkSourceBytes(c,view,0,100),chunkCountBytes(view,total))))
    SessionResult(infoForView(c,id,view),chunksForView(c,view,0,100,total).chunks)
  }
  def messages(reader: String,id: UUID,offset: Int,limit: Int,selector: Option[ContentView],budget: ReadBudget): MessagesResult =
    messages(reader,id,offset,limit,selector,budget,SessionReads.messagePageBytes)
  private[chronicle] def messages(reader: String,id: UUID,offset: Int,limit: Int,selector: Option[ContentView],budget: ReadBudget,pageBytes: Long): MessagesResult = reading(budget,selector.forall(_.generationId.nonEmpty)) { (c,materialization) =>
    Check.contentPage(offset,limit)
    val (view,content)=selectContent(c,reader,id,selector,materialization)
    val total=Sql.one(c,"SELECT message_count FROM ch_revision_info WHERE session_id=? AND revision=?",id,view.revision)(_.getInt(1)).getOrElse(throw DomainError("projection","message projection missing"))
    val page=messagePage(c,content,offset,limit)
    // Measured as ReadSources.bytes measures the page below, before any value is fetched.
    val kept=Sql.one(c,s"SELECT greatest(1,count(*) FILTER (WHERE running<=?)) FROM (SELECT sum(octet_length(convert_to(jsonb_build_object('value',p.value)::text,'UTF8'))) OVER (ORDER BY p.position) AS running FROM (${page.sql}) p) w",((pageBytes: Sql.Param)::page.args)*)(_.getInt(1)).get
    val cut=messagePage(c,content,offset,kept)
    val query=ReadSources.Query(s"SELECT value FROM (${cut.sql}) m ORDER BY position",cut.args)
    materialization.admit(ReadSources.sum(List(JsonUtf8Size(Json.obj("message_count"->Json.fromInt(total))),ReadSources.bytes(c,query))))
    val messages=Sql.rows(c,query.sql,query.args*)(r => Wire.decode(Message.codecJson,Sql.json(r,"value")))
    MessagesResult(messages,total,offset,view)
  }
  /** At most `limit` messages from position `offset`, read in key order (`keyOrdered`). */
  private[chronicle] def messagePage(c: Connection,content: RevisionContent,offset: Int,limit: Int): ReadSources.Query = {
    keyOrdered(c,content)
    val stored=content.messages
    ReadSources.Query(s"SELECT position,value FROM ${stored.sql} m WHERE position>=? ORDER BY position LIMIT ?",stored.args++List(offset,limit))
  }
  private def keyOrdered(c: Connection,content: RevisionContent): Unit = if(content.isInstanceOf[RevisionContent.Epoch]) RevisionContent.keyOrdered(c)
  def locateMessage(reader: String,id: UUID,selector: ContentView,messageId: String): MessageLocation = reading(ReadMaterialization.unrestricted,selector.generationId.nonEmpty) { c =>
    Check.text(messageId,256)
    val (view,content)=selectContent(c,reader,id,Some(selector),ReadMaterialization.unrestricted)
    val stored=content.messages
    Sql.one(c,s"SELECT m.position,i.message_count FROM ${stored.sql} m JOIN ch_revision_info i ON i.session_id=? AND i.revision=? WHERE m.message_id=?",(stored.args++List(id,view.revision,messageId))*)(r => MessageLocation(view,r.getInt(1),r.getInt(2))).getOrElse(throw DomainError("not-found","message not found"))
  }
  def claim(profiles: Set[String],scope: ClaimScope,leaseSeconds: Int,large: LargeJobs): Option[Claim] = {
    Check(profiles.nonEmpty && leaseSeconds>=0,"invalid","invalid claim profiles or lease")
    Check(profiles.subsetOf(knownProfiles),"unavailable","index policy is not executable; explicit rebuild required")
    supersedeEndedLeases(profiles,scope)
    claimHead(profiles,scope,leaseSeconds,large)
  }
  /** The waiting claim order (`indexing.claimOrder` "waiting"; ClaimOrder): the checks and the supersession of today's
    * claim, then ClaimOrder's selection for `lane`. */
  override def claimInLane(profiles: Set[String],scope: ClaimScope,leaseSeconds: Int,lane: ClaimLane): ClaimOutcome = {
    Check(profiles.nonEmpty && leaseSeconds>=0,"invalid","invalid claim profiles or lease")
    Check(profiles.subsetOf(knownProfiles),"unavailable","index policy is not executable; explicit rebuild required")
    supersedeEndedLeases(profiles,scope)
    ClaimOrder.claim(this,profiles,scope,leaseSeconds,lane)
  }
  /** Running jobs of an older revision whose lease ended cannot renew and are never claimed again: they end superseded and
    * stop blocking their head jobs. A short transaction of its own that locks the sources FOR NO KEY UPDATE, compatible with
    * the key-share locks of an ingest's projection: inside the claim, FOR UPDATE locks on these sources would hold up their
    * ingests while the claimed snapshot of another source streams. */
  private def supersedeEndedLeases(profiles: Set[String],scope: ClaimScope): Unit = db.transaction { c =>
    val (scoped,owner)=Jobs.ownerFilter(scope)
    val allowed=ChronicleIndexing.allowsOwnerSql(db.indexingDefaultEnabled,"s.owner")
    val epoch=ChronicleIndexing.epochOwnerSql("s.owner")
    // Supersession is permanent for an old revision; a lost epoch, like an elapsed lease, cannot be regained.
    def ended(epoch: String): String = s"j.revision<s.revision AND j.state='Running' AND ((j.lease_until>clock_timestamp()) IS NOT TRUE OR j.indexing_epoch<($epoch))"
    val sources=Sql.rows(c,s"""SELECT s.id,t.profile,$epoch FROM ch_sources s JOIN ch_owner_targets t ON t.owner=s.owner JOIN ch_users u ON u.id=s.owner AND u.enabled
      WHERE t.profile IN(${profiles.toList.map(_ => "?").mkString(",")})$scoped AND NOT s.tombstone AND $allowed AND EXISTS(SELECT 1 FROM ch_jobs j WHERE j.session_id=s.id AND j.profile=t.profile AND ${ended(epoch)})
      ORDER BY s.id FOR NO KEY UPDATE OF s SKIP LOCKED""",(profiles.toList.sorted++owner)*)(r => (r.getObject(1,classOf[UUID]),r.getString(2),r.getLong(3)))
    sources.foreach { (id,profile,capturedEpoch) =>
      Jobs.supersede(c,s"UPDATE ch_jobs j SET ${Jobs.superseding} FROM ch_sources s WHERE s.id=j.session_id AND j.session_id=? AND j.profile=? AND ${ended(capturedEpoch.toString)} RETURNING j.id",id,profile)
    }
  }
  private def claimHead(profiles: Set[String],scope: ClaimScope,leaseSeconds: Int,large: LargeJobs): Option[Claim] = db.transaction { c =>
    profiles.foreach(IndexProfiles.registered(c,_))
    val scoped=Jobs.ownerFilter(scope)
    val placeholders=profiles.toList.sorted.map(_ => "?").mkString(",")
    val allowed=ChronicleIndexing.allowsOwnerSql(db.indexingDefaultEnabled,"t.owner")
    val owners=Sql.rows(c,s"SELECT t.owner FROM ch_owner_targets t JOIN ch_users u ON u.id=t.owner AND u.enabled WHERE t.profile IN($placeholders)${scoped._1} AND $allowed ORDER BY t.owner",(profiles.toList.sorted++scoped._2)*)(_.getString(1))
    owners.iterator.map { owner =>
      OwnerTargets.eligible(c,owner).filter(target => profiles.contains(target.profile)).flatMap { target =>
        val eligibility=ChronicleIndexing.locked(c,db.indexingDefaultEnabled,owner)
        Option.when(eligibility.enabled)(target -> eligibility.epoch)
      }.flatMap { (target,epoch) =>
        val exhausted=Sql.rows(c,s"""SELECT s.id FROM ch_sources s WHERE s.owner=? AND NOT s.tombstone AND EXISTS(
          SELECT 1 FROM ch_jobs j WHERE j.session_id=s.id AND j.revision=s.revision AND j.profile=? AND j.state='Running' AND j.indexing_epoch=? AND j.lease_until<clock_timestamp() AND j.attempts>=${Jobs.attemptLimit})
          ORDER BY s.id FOR UPDATE OF s SKIP LOCKED""",owner,target.profile,epoch)(_.getObject(1,classOf[UUID]))
        exhausted.foreach { id =>
          Sql.exec(c,s"UPDATE ch_jobs SET state='Failed',error='lease-exhausted',failure_stage=NULL,lease_until=NULL,fence=fence+1 WHERE session_id=? AND profile=? AND state='Running' AND indexing_epoch=? AND lease_until<clock_timestamp() AND attempts>=${Jobs.attemptLimit}",id,target.profile,epoch)
        }
        // One job per source and profile at a time: the head job waits while a job of an older revision is Running
        // (supersedeEndedLeases ended those whose lease ended). Without the large-job permit, a claim passes by a job
        // deferred to the lane with it (Queued with its window count: only a deferral records one while it is queued) and
        // a large one whose lease ended. No job is refused for its size (ingest-limits spec §5.2.7).
        // `passed`: the owner's sources this claim found and could not take (below); its further candidate statements leave
        // them out. With none passed, the statement's text and parameters are the first statement's, unchanged.
        def excluding(passed: Vector[UUID]): String = if(passed.isEmpty) "" else passed.map(_ => "?").mkString(" AND s.id NOT IN(",",",")")
        def candidate(passed: Vector[UUID])=Sql.one(c,s"""SELECT s.id,s.revision FROM ch_sources s WHERE s.owner=? AND NOT s.tombstone AND EXISTS(
          SELECT 1 FROM ch_jobs j WHERE j.session_id=s.id AND j.revision=s.revision AND j.profile=? AND ${Jobs.claimable("j",epoch)}${Jobs.laneFilter("j",scope)})
          AND NOT EXISTS(SELECT 1 FROM ch_jobs o WHERE o.session_id=s.id AND o.revision<s.revision AND o.profile=? AND o.state='Running')
          AND (? OR NOT EXISTS(SELECT 1 FROM ch_jobs d WHERE d.session_id=s.id AND d.revision=s.revision AND d.profile=? AND (d.total_windows>? OR ${Jobs.sized("d")})))${excluding(passed)}
          ORDER BY s.id FOR UPDATE OF s SKIP LOCKED LIMIT 1""",(List[Sql.Param](owner,target.profile,target.profile,large==LargeJobs.Admitted,target.profile,LargeJobs.windows)++passed)*)(r => (r.getObject(1,classOf[UUID]),r.getInt(2)))
        def claimed(id: UUID,revision: Int): Option[Claim] = {
          Sql.one(c,s"""UPDATE ch_jobs SET state='Running',attempts=attempts+CASE WHEN ${Jobs.invalidated("ch_jobs",epoch.toString)} THEN 0 ELSE 1 END,
            indexing_epoch=?,fence=fence+1,lease_until=clock_timestamp()+make_interval(secs=>?),completed_windows=0,total_windows=NULL${Jobs.takingLane(scope)}
            WHERE id=(SELECT id FROM ch_jobs WHERE session_id=? AND revision=? AND profile=? AND ${Jobs.claimable("ch_jobs",epoch)}${Jobs.laneFilter("ch_jobs",scope)} FOR UPDATE SKIP LOCKED LIMIT 1)
            RETURNING id,fence,run_id,transient_range""",epoch,leaseSeconds,id,revision,target.profile) { row =>
            val range=Option(row.getObject("transient_range",classOf[java.lang.Integer])).map(_.intValue)
            val (snap,binding,messages)=claimedSnapshot(c,id,revision)
            Claim(row.getObject("id",classOf[UUID]),id,revision,row.getLong("fence"),target.profile,snap,owner,target.epoch,row.getObject("run_id",classOf[UUID]),binding,messages,new PostgresAttempt(range),epoch)
          }
        }
        // A candidate whose fenced UPDATE changes no row is passed, and the claim asks for the owner's next candidate (owner's
        // decisions Q257 and Q258; docs/drafts/20261130-1630-annotation-pool-p4-intermittent.md). The UPDATE changes no row
        // when another claim committed its claim of the job after the candidate statement's snapshot (that claim only locked
        // the source's row, so the statement locks and returns the source as its snapshot qualified it), or when another
        // transaction holds the job's row. Once ClaimOrder.maxProbes sources of the owner are passed there is no further
        // probe: the next owner, as after an owner without a candidate.
        // The owner's first probe has no savepoint: one there would add two statements per eligible owner to every claim.
        // That leaves its passed source locked until the claim's transaction ends, as it was before a claim asked on. Each
        // later probe runs in a savepoint, whose rollback frees its passed source at once (as ClaimOrder.probe's).
        def probe(passed: Vector[UUID]): Option[Claim] = if(passed.size>=ClaimOrder.maxProbes) None else {
          val savepoint=Option.when(passed.nonEmpty)(c.setSavepoint())
          val found=candidate(passed); val claim=found.flatMap((id,revision) => claimed(id,revision))
          savepoint.foreach { point => if(found.nonEmpty && claim.isEmpty) c.rollback(point); c.releaseSavepoint(point) }
          claim.orElse(found.flatMap((id,_) => probe(passed:+id)))
        }
        probe(Vector.empty)
      }
    }.collectFirst { case Some(claim) => claim }
  }
  /** The claimed revision for indexing (ingest-limits spec §5.2.1): its envelope, binding and the reader of its messages.
    * No message is decoded here: the claim transaction locks the source row FOR UPDATE, which the source's next revision
    * switch waits for; each window reads its messages in a transaction of its own. */
  private[chronicle] def claimedSnapshot(c: Connection,id: UUID,revision: Int): (IngestRequest,RevisionBinding,ClaimedMessages) = {
    val stored=RevisionContent.resolve(c,id,revision).getOrElse(throw DomainError("stale-claim","archive revision no longer exists"))
    val (snapshot,bindingId,count)=RevisionContent.claimed(c,stored)
    val messages=new StoredMessages(StoredMessages.transactions(db),stored,count)
    (snapshot,RevisionBinding.captured(bindingId,id,revision,snapshot,messages),messages)
  }
  /** The head revision of the claim's live source while the claim's owner target is current. A claim of an older revision
    * keeps its authority: newer revisions do not end a Running job with a valid lease. */
  private def head(c: Connection,claim: Claim): Option[Int] =
    ownerIndexing(c,claim).filter(_.admits(claim)).flatMap(_ => sourceHead(c,claim))
  private def ownerIndexing(c: Connection,claim: Claim): Option[ChronicleIndexing.Eligibility] =
    OwnerTargets.eligible(c,claim.owner).filter(target => target.profile==claim.profile && target.epoch==claim.targetEpoch && knownProfiles.contains(claim.profile))
      .map(_ => ChronicleIndexing.locked(c,db.indexingDefaultEnabled,claim.owner))
  // NO KEY UPDATE: serialized with the revision switch and purge, not with the key-share locks an ingest's projection takes.
  private def sourceHead(c: Connection,claim: Claim): Option[Int] =
    Sql.one(c,"SELECT revision FROM ch_sources WHERE id=? AND owner=? AND revision>=? AND NOT tombstone FOR NO KEY UPDATE",claim.sessionId,claim.owner,claim.revision)(_.getInt(1))
  private def current(c: Connection,claim: Claim): Boolean = head(c,claim).nonEmpty
  private def attemptOf(claim: Claim): PostgresAttempt = PostgresAttempt.of(claim)
  private val jobIdentity="id=? AND session_id=? AND revision=? AND profile=? AND fence=? AND run_id=? AND indexing_epoch=?"
  private val claimedJob=jobIdentity+" AND state='Running'"
  private val validJob=claimedJob+" AND lease_until>clock_timestamp()"
  private def jobArgs(claim: Claim): List[Sql.Param] = List(claim.jobId,claim.sessionId,claim.revision,claim.profile,claim.fence,claim.runId,claim.indexingEpoch)
  private def lockJob(c: Connection,claim: Claim): Boolean = Sql.one(c,s"SELECT j.id FROM ch_jobs j WHERE $claimedJob FOR UPDATE",jobArgs(claim)*)(_ => true).contains(true)
  private def revisionMatches(c: Connection,claim: Claim): Boolean = {
    if(!claim.revisionBinding.matches(claim)) false else {
      Sql.one(c,"SELECT binding_id FROM ch_revisions WHERE session_id=? AND revision=? FOR SHARE",claim.sessionId,claim.revision) { row =>
        Check(row.getObject("binding_id",classOf[UUID])==claim.revisionBinding.id,"internal","immutable archive revision identity changed")
        true
      }.contains(true)
    }
  }
  private def checkpointAuthority(c: Connection,claim: Claim): Unit = {
    Check(current(c,claim) && lockJob(c,claim) && Sql.one(c,s"SELECT 1 FROM ch_jobs WHERE $validJob",jobArgs(claim)*)(_ => true).contains(true) &&
      revisionMatches(c,claim),"stale-claim","indexing claim is no longer current")
  }
  def authorizeModelDispatch(claim: Claim): Unit = db.transaction(c => checkpointAuthority(c,claim))
  /** While a window has committed kept parts (ANNOT2), its writes also need the claim's revision to be the head: a claim of
    * an older revision, which keeps its other writes while leased, never loads, extends or accepts a prefix. */
  private def prefixAuthority(c: Connection,claim: Claim): Unit = {
    checkpointAuthority(c,claim)
    Check(head(c,claim).contains(claim.revision),"stale-claim","indexing claim is no longer current")
  }
  /** Only a bound, current annotation attempt at the live head can offer work. Extend in place even during a
    * prefix lease or cooldown; a different cut or target starts a new offer. Migration 072 resets the other epochs. */
  def offerPrefix(claim: Claim,first: Int,ready: Int): Unit = {
    Check(first>=0 && ready>first,"invalid","invalid indexing prefix")
    db.transaction { c =>
      prefixAuthority(c,claim)
      val extend=Sql.one(c,"SELECT 1 FROM ch_jobs WHERE id=? AND prefix_first=? AND prefix_target_epoch=?",claim.jobId,first,claim.targetEpoch)(_ => true).nonEmpty
      val changed=if(extend) Sql.exec(c,s"UPDATE ch_jobs SET prefix_ready=greatest(prefix_ready,?) WHERE $validJob",(List[Sql.Param](ready)++jobArgs(claim))*)
      else Sql.exec(c,s"""UPDATE ch_jobs SET embedding_lane=false,prefix_first=?,prefix_ready=?,prefix_completed=?,prefix_target_epoch=?,prefix_producer_fence=fence,
        prefix_token=NULL,prefix_lease_ready=NULL,prefix_security_epoch=NULL,prefix_until=NULL WHERE $validJob""",
        (List[Sql.Param](first,ready,first,claim.targetEpoch)++jobArgs(claim))*)
      Check(changed==1,"stale-claim","indexing claim is no longer current")
    }
  }
  def claimPrefix(profiles: Set[String],leaseSeconds: Int): Option[PrefixLease] = {
    Check(profiles.nonEmpty && leaseSeconds>=0,"invalid","invalid claim profiles or lease")
    Check(profiles.subsetOf(knownProfiles),"unavailable","index policy is not executable; explicit rebuild required")
    ClaimOrder.claimPrefix(this,profiles,leaseSeconds)
  }
  /** Lock in ordinary checkpoint order. The independent token, not the main job fence, authorizes this exact
    * interval; the global security epoch invalidates even a disable followed by a re-enable of the same owner. */
  private def lockPrefix(c: Connection,ticket: PrefixLease): Boolean = {
    val claim=ticket.claim
    claim.fence == -1L && head(c,claim).contains(claim.revision) &&
      Sql.one(c,"SELECT 1 FROM ch_jobs WHERE id=? AND prefix_token=? FOR UPDATE",claim.jobId,ticket.token)(_ => true).nonEmpty &&
      revisionMatches(c,claim)
  }
  private val validPrefix=s"""j.id=? AND j.session_id=? AND j.revision=? AND j.profile=? AND j.run_id=? AND j.indexing_epoch=?
    AND j.prefix_target_epoch=? AND j.prefix_token=? AND j.prefix_first=? AND j.prefix_lease_ready=?
    AND j.prefix_security_epoch=(SELECT revision FROM ch_security_epoch WHERE singleton)
    AND j.prefix_until>clock_timestamp() AND ${Jobs.prefixEligible}"""
  private def prefixArgs(ticket: PrefixLease): List[Sql.Param] = {
    val claim=ticket.claim
    List(claim.jobId,claim.sessionId,claim.revision,claim.profile,claim.runId,claim.indexingEpoch,claim.targetEpoch,ticket.token,ticket.first,ticket.ready)
  }
  private def checkPrefix(c: Connection,ticket: PrefixLease): Unit =
    Check(Sql.one(c,s"SELECT 1 FROM ch_jobs j WHERE $validPrefix",prefixArgs(ticket)*)(_ => true).nonEmpty,"stale-claim","prefix lease is no longer current")
  private def prefixLeaseAuthority(c: Connection,ticket: PrefixLease): Unit = {
    Check(lockPrefix(c,ticket),"stale-claim","prefix lease is no longer current")
    checkPrefix(c,ticket)
  }
  def authorizePrefix(ticket: PrefixLease): Unit = db.transaction(c => prefixLeaseAuthority(c,ticket))
  def prefixCheckpoint(ticket: PrefixLease,key: CheckpointKey): Option[Json] = db.transaction { c =>
    prefixLeaseAuthority(c,ticket)
    ticket.requireRead(key)
    val value=IndexCheckpoints.read(c,ticket.claim,key)
    checkPrefix(c,ticket)
    value
  }
  def savePrefix(ticket: PrefixLease,key: CheckpointKey,value: Json): Unit = db.transaction { c =>
    prefixLeaseAuthority(c,ticket)
    ticket.requireWrite(key)
    IndexCheckpoints.write(c,ticket.claim,key,value)
    checkPrefix(c,ticket)
  }
  def renewPrefix(ticket: PrefixLease,leaseSeconds: Int): Boolean = {
    Check(leaseSeconds>0,"invalid","invalid prefix lease")
    db.control { c =>
      lockPrefix(c,ticket) && Sql.exec(c,s"UPDATE ch_jobs j SET prefix_until=clock_timestamp()+make_interval(secs=>?) WHERE $validPrefix",
        (List[Sql.Param](leaseSeconds)++prefixArgs(ticket))*)==1
    }
  }
  def finishPrefix(ticket: PrefixLease,completed: Boolean,delaySeconds: Int): Boolean = {
    Check(delaySeconds>=0,"invalid","invalid prefix delay")
    db.transaction { c =>
      lockPrefix(c,ticket) && Sql.exec(c,s"""UPDATE ch_jobs j SET prefix_token=NULL,prefix_lease_ready=NULL,prefix_security_epoch=NULL,
        prefix_completed=CASE WHEN ? THEN j.prefix_lease_ready ELSE j.prefix_completed END,
        prefix_until=CASE WHEN ?>0 THEN clock_timestamp()+make_interval(secs=>?) END WHERE $validPrefix""",
        (List[Sql.Param](completed,delaySeconds,delaySeconds)++prefixArgs(ticket))*)==1
    }
  }
  private def annotationAuthority(c: Connection,claim: Claim,prefix: Boolean): Unit = if(prefix) prefixAuthority(c,claim) else checkpointAuthority(c,claim)
  def reserveAnnotation(claim: Claim,key: CheckpointKey): AnnotationReservation = db.transaction { c =>
    checkpointAuthority(c,claim)
    val attempt=AnnotationAttempts.reserve(c,claim,key,false)
    checkpointAuthority(c,claim)
    attempt
  }
  def rejectAnnotation(claim: Claim,key: CheckpointKey,attempt: Int,reason: String): Int = db.transaction { c =>
    checkpointAuthority(c,claim)
    val rejected=AnnotationAttempts.reject(c,claim,key,attempt,reason,false)
    checkpointAuthority(c,claim)
    rejected
  }
  def reserveAnnotation(claim: Claim,key: CheckpointKey,prefix: Boolean): AnnotationReservation = db.transaction { c =>
    annotationAuthority(c,claim,prefix)
    val attempt=AnnotationAttempts.reserve(c,claim,key,true)
    attempt match {
      case AnnotationReservation.Reserved(_) if !prefix => AnnotationPartials.clear(c,claim,AnnotationAttempts.epoch(c,claim),key.window)
      case _ => ()
    }
    annotationAuthority(c,claim,prefix)
    attempt
  }
  def rejectAnnotation(claim: Claim,key: CheckpointKey,attempt: Int,reason: String,prefix: Boolean): Int = db.transaction { c =>
    annotationAuthority(c,claim,prefix)
    val rejected=AnnotationAttempts.reject(c,claim,key,attempt,reason,true)
    annotationAuthority(c,claim,prefix)
    rejected
  }
  def loadPartial(claim: Claim,key: CheckpointKey): PartialLoad = db.transaction { c =>
    checkpointAuthority(c,claim)
    val (epoch,ledger)=AnnotationAttempts.ledger(c,claim,key,true)
    val load=AnnotationAttempts.exhaustion(ledger) match {
      case Some((reason,attempts)) => PartialLoad.Exhausted(reason,attempts)
      case None => AnnotationPartials.read(c,claim,epoch,key.window) match {
        case None => PartialLoad.Missing(ledger.count(_.reason.nonEmpty))
        case Some(partial) =>
          prefixAuthority(c,claim)
          PartialLoad.Found(partial,ledger,AnnotationPartials.activeChain(c,claim,epoch,key.window))
      }
    }
    checkpointAuthority(c,claim)
    load
  }
  def discardPartial(claim: Claim,key: CheckpointKey): Unit = db.transaction { c =>
    prefixAuthority(c,claim)
    AnnotationAttempts.validate(key)
    AnnotationPartials.discard(c,claim,AnnotationAttempts.epoch(c,claim),key.window)
    prefixAuthority(c,claim)
  }
  def continueAnnotation(claim: Claim,key: CheckpointKey,attempt: Int,partial: AnnotationPartial): Int = {
    val rejected=db.transaction { c =>
      prefixAuthority(c,claim)
      val rejected=AnnotationAttempts.continued(c,claim,key,attempt,partial.keptHash,partial.chain)
      AnnotationPartials.write(c,claim,key,AnnotationAttempts.epoch(c,claim),attempt,partial)
      prefixAuthority(c,claim)
      rejected
    }
    attemptOf(claim).advance()
    rejected
  }
  def acceptAnnotation(claim: Claim,key: CheckpointKey,attempt: Int,continuations: Int,value: Json): Unit = {
    db.transaction { c =>
      annotationAuthority(c,claim,continuations>0)
      IndexCheckpoints.write(c,claim,key,value)
      AnnotationAttempts.accept(c,claim,key,attempt,continuations)
      AnnotationPartials.accepted(c,claim,key.window)
      annotationAuthority(c,claim,continuations>0)
    }
    attemptOf(claim).advance()
  }
  def checkpoint(claim: Claim,key: CheckpointKey): Option[Json] = db.transaction { c =>
    checkpointAuthority(c,claim)
    val value=IndexCheckpoints.read(c,claim,key)
    checkpointAuthority(c,claim)
    value
  }
  /** A model answer's checkpoint: committed, it is progress of the attempt (restart-robustness spec §4). */
  def checkpoint(claim: Claim,key: CheckpointKey,value: Json): Unit = {
    db.transaction { c =>
      checkpointAuthority(c,claim)
      IndexCheckpoints.write(c,claim,key,value)
      if(key.stage==IndexingStage.Annotation) AnnotationPartials.accepted(c,claim,key.window)
      checkpointAuthority(c,claim)
    }
    attemptOf(claim).advance()
  }
  def windowWork(claim: Claim,key: CheckpointKey): Option[WindowWork] = db.transaction { c =>
    checkpointAuthority(c,claim)
    val work=IndexCheckpoints.read(c,claim,key).map(WindowWork.Accepted(_)).orElse(IndexCheckpoints.reuse(c,claim,key).map(WindowWork.Reused(_)))
    checkpointAuthority(c,claim)
    work
  }
  def windowDecision(claim: Claim,key: CheckpointKey,published: Boolean): WindowDecision = db.transaction { c =>
    checkpointAuthority(c,claim)
    val decision=IndexCheckpoints.decision(c,claim,key,published)
    checkpointAuthority(c,claim)
    decision
  }
  def publishedContent(claim: Claim): Option[PublishedContent] = db.transaction { c =>
    checkpointAuthority(c,claim)
    val published=PublishedDecisions.published(c,claim.profile,claim.sessionId,claim.revision,claim.messages.count,claim.jobId,claim.runId)
    checkpointAuthority(c,claim)
    published
  }
  def discardCheckpoints(claim: Claim,stage: IndexingStage,window: Int): Int = db.transaction { c =>
    checkpointAuthority(c,claim)
    val discarded=IndexCheckpoints.discard(c,claim,stage,window)
    // The run's staged chunks may hold vectors of the discarded parts: they are written again (spec §5.2.6).
    if(stage==IndexingStage.Embedding) PassageStorage.invalidatePieces(c,claim)
    checkpointAuthority(c,claim)
    discarded
  }
  def progress(claim: Claim,completedWindows: Int,totalWindows: Int): Boolean = {
    Check(completedWindows>=0 && totalWindows>=completedWindows,"invalid","invalid indexing progress")
    db.transaction { c =>
      current(c,claim) && lockJob(c,claim) && Sql.exec(c,s"UPDATE ch_jobs SET completed_windows=?,total_windows=? WHERE $validJob AND completed_windows<=? AND (total_windows IS NULL OR total_windows=?)",(List[Sql.Param](completedWindows,totalWindows)++jobArgs(claim)++List(completedWindows,totalWindows))*)==1
    }
  }
  def defer(claim: Claim,totalWindows: Int): Boolean = {
    Check(totalWindows>=0,"invalid","invalid indexing progress")
    db.transaction { c =>
      head(c,claim).filter(_ => lockJob(c,claim)).exists { head =>
        // A job of an older revision is never queued again: it ends superseded instead.
        if(head>claim.revision) { Jobs.supersede(c,s"UPDATE ch_jobs SET ${Jobs.superseding},total_windows=? WHERE $validJob RETURNING id",(List[Sql.Param](totalWindows)++jobArgs(claim))*); false }
        else Sql.exec(c,s"UPDATE ch_jobs SET state='Queued',attempts=attempts-1,lease_until=NULL,fence=fence+1,completed_windows=0,total_windows=? WHERE $validJob",(List[Sql.Param](totalWindows)++jobArgs(claim))*)==1
      }
    }
  }
  /** Like defer, but the next stage must size the job itself. Keep the run, its work and its failure accounting. */
  def handoff(claim: Claim,next: IndexLane): Boolean = db.transaction { c =>
    head(c,claim).filter(_ => lockJob(c,claim) && revisionMatches(c,claim)).exists { head =>
      if(head>claim.revision) {
        Jobs.supersede(c,s"UPDATE ch_jobs SET ${Jobs.superseding} WHERE $validJob RETURNING id",jobArgs(claim)*)
        false
      } else Sql.exec(c,s"""UPDATE ch_jobs SET state='Queued',attempts=attempts-1,lease_until=NULL,fence=fence+1,
        completed_windows=0,total_windows=NULL,embedding_lane=? WHERE $validJob""",((next==IndexLane.Embedding)::jobArgs(claim))*)==1
    }
  }
  /** On the renewal permit (restart-robustness spec §4, §5 deviation A). An attempt that committed progress restarts its
    * job's count of consecutive transient failures. */
  def renew(claim: Claim,leaseSeconds: Int): Boolean = {
    Check(leaseSeconds>0,"invalid","invalid claim lease")
    val progressed=attemptOf(claim).progressed
    db.control { c =>
      current(c,claim) && lockJob(c,claim) && Sql.exec(c,s"UPDATE ch_jobs SET lease_until=clock_timestamp()+make_interval(secs=>?),transient_failures=CASE WHEN ? THEN 0 ELSE transient_failures END WHERE $validJob",(List[Sql.Param](leaseSeconds,progressed)++jobArgs(claim))*)==1
    }
  }
  /** A run's staged generation no longer belongs to it, or its job's claim ended: the publication stops at the batch. */
  private final class StaleStaging extends RuntimeException("stale staged generation",null,true,false)
  /** A transaction of a publication's phase P (ingest-limits spec §5.2.4, §5.2.5): the claim still valid and its run still
    * owning the staged generation, whose row it locks against the sweep (`StagedLock.Write` for a batch that records its
    * resume step, `Share` for the search-row writers). The job row is not locked: a renewal, which locks it, never waits
    * for the search-row writers, which would hold share locks on it one after another; a reclaim does not wait for a
    * batch either, and a stale worker stops at its next one (the switch checks everything again). Its statements run under
    * the publication timeout, behind the publication gate, and it holds its job's staging lock (`PostgresArchive.stagingLock`)
    * shared until its end. */
  private def staging[A](claim: Claim,generation: UUID,lock: StagedLock)(f: Connection => A): A = db.publication { c =>
    lockStagingJob(c,claim)
    requireStaging(c,claim,generation,lock)
    f(c)
  }
  private def lockStagingJob(c: Connection,claim: Claim): Unit = {
    Sql.exec(c,"SELECT pg_advisory_xact_lock_shared(hashtextextended(?,0))",PostgresArchive.stagingLock(claim))
    ()
  }
  private def requireStaging(c: Connection,claim: Claim,generation: UUID,lock: StagedLock): Unit = {
    // The claim is checked after the staged row's lock is granted: a batch that waited for it while the job was claimed
    // again (whose phase W may have invalidated the staged chunks) stops there (read committed: the check sees the
    // claim's fence and lease as committed by then).
    if(!(ChronicleIndexing.locked(c,db.indexingDefaultEnabled,claim.owner).admits(claim) && Sql.one(c,s"SELECT 1 FROM ch_staged_generations WHERE generation=? AND job_id=? AND run_id=? FOR ${lock.sql}",generation,claim.jobId,claim.runId)(_ => true).contains(true) &&
      Sql.one(c,s"SELECT 1 FROM ch_jobs WHERE $validJob",jobArgs(claim)*)(_ => true).contains(true))) throw new StaleStaging
  }
  protected def beforePiecesRewrite(): Unit = ()
  protected def installPreparedPieces(work: => Unit): Unit = work
  protected def piecesPreparationLane(lane: PiecesPreparation.CandidateLane): PiecesPreparation.CandidateLane = lane
  protected def piecesCountLimit: Int = ponygirls.retrieval.RetrievalUnit.MaxManifestPieces
  private def preparePieces(claim: Claim,generation: UUID): Option[PiecesPreparationJournal.Attempt] = PiecesPreparation.prepare(claim,generation,piecesPreparationLane(new PiecesPreparation.CandidateLane {
    private def revisionBound(c: Connection): Boolean = claim.revisionBinding.matches(claim) &&
      Sql.one(c,"SELECT 1 FROM ch_revisions WHERE session_id=? AND revision=? AND binding_id=?",claim.sessionId,claim.revision,claim.revisionBinding.id)(_ => true).contains(true)
    def readCandidate[A](work: PiecesPreparation.CandidateRead => A): A = db.searchUnits.readCandidate { (c,reader,pieces,latest) =>
      def authorized(): Boolean = revisionBound(c) && Sql.one(c,"""SELECT 1 FROM ch_users u JOIN ch_owner_targets t ON t.owner=u.id
        WHERE u.id=? AND u.enabled AND t.profile=? AND t.epoch=?""",claim.owner,claim.profile,claim.targetEpoch)(_ => true).contains(true) &&
        ChronicleIndexing.read(c,db.indexingDefaultEnabled,claim.owner).admits(claim) &&
        Sql.one(c,s"""SELECT 1 FROM ch_jobs j WHERE $validJob AND EXISTS (
          SELECT 1 FROM ch_staged_generations st WHERE st.generation=? AND st.job_id=j.id AND st.run_id=j.run_id)""",
          (jobArgs(claim) :+ generation)*)(_ => true).contains(true)
      work(PiecesPreparation.CandidateRead(reader,pieces,db.searchUnits.publicationProfile,db.profiles,latest,() => authorized()))
    }
    def unit[A](work: PiecesPreparation.Scope => A): A = db.searchUnits.writePublicationJoined { (c,_,pieces,_) =>
      lockStagingJob(c,claim)
      val reader=new PostgresPublicationPieces(c)
      reader.lockTables()
      val target=PostgresPiecesPreparation.target(c,claim.owner)
      PostgresArchive.this.requireStaging(c,claim,generation,StagedLock.Write)
      // Owner, target and preference are held. Neither the immutable revision nor the source and job need a row lock.
      val authorized=target.contains(OwnerTarget(claim.profile,claim.targetEpoch)) && revisionBound(c)
      work(PiecesPreparation.Scope(reader,pieces,db.searchUnits.publicationProfile,db.profiles,new PostgresPiecesPreparation(c),() => authorized))
    }
    def requireStaging(): Unit = staging(claim,generation,StagedLock.Share)(_ => ())
  }),piecesCountLimit)
  private enum StagedLock(val sql: String) { case Write extends StagedLock("NO KEY UPDATE"); case Share extends StagedLock("SHARE") }
  /** Streamed publication (ingest-limits spec §5.2.4): P0 finds the run's staged generation or stages a new one; P1 writes
    * the passages, their spans and Context spans, P2 the chunks and pieces, each in committed batches of at most
    * PassageStorage.rowsPerBatch rows and bytesPerBatch bytes with the step to resume at; P3 the search rows, last, by
    * PassageStorage.searchRowWriters writers; then the switch. Rows are deterministic (`ON CONFLICT DO NOTHING`), so a
    * resumed run rewrites the step it stopped in. False when the claim is no longer current or the job ends superseded. */
  def publishProblems(claim: Claim,rows: ProblemRows): Boolean = try {
    stage(claim,rows.parent) match {
      case None => false
      case Some((staged,abandoned,resumed,invalidWrite)) =>
        abandoned.foreach(PassageStorage.deleteAbandoned(db.maintenance,_))
        val written=if(staged.phase==StagedPhase.Passages) writePassages(claim,staged,rows) else staged
        val counts=written.counts.getOrElse(throw DomainError("internal","staged generation without its counts"))
        val pieces=invalidWrite.fold(written)(identity => rewritePieces(claim,written,identity))
        if(pieces.step<counts.steps) writePieces(claim,pieces,counts,rows)
        val searched=writeSearchRows(claim,staged.generation,counts.pieces,resumed)
        val prepared=preparePieces(claim,staged.generation)
        switch(claim,staged.generation,counts.passages,rows.parent,searched,prepared)
    }
  } catch {
    case stale: StaleStaging if stale.getSuppressed.isEmpty => false
    case stale: StaleStaging => throw StorageFailure(StorageFailureClass.Fault,None,stale)
  }
  /** Whether the claim's publication may continue the source's published generation incrementally (ingest-limits spec
    * §5.6.2, eligibility): `indexing.incrementalPublication`; the published generation is a version of a lineage with a cut
    * under the configured horizon, of the claim's profile and not retired; its revision and the claim's are revisions of
    * one epoch, the claim's holding at least its messages; the claim's run is no confirmed owner rebuild's (which replaces
    * the accepted work: a root), and no explicit rebuild would retire the history at this publication. Checked again at
    * the switch: the parent must still be published. */
  def publicationParent(claim: Claim): Option[PublicationParent] = if(!config.indexing.incrementalPublication) None else db.transaction { c =>
    Sql.one(c,s"""SELECT p.id,p.lineage,p.lineage_version,l.cut FROM ch_sources s JOIN ch_generations p ON p.id=s.published JOIN ch_generation_lineage l ON l.generation=p.id
      JOIN ch_revisions pr ON pr.session_id=s.id AND pr.revision=p.revision JOIN ch_revisions cr ON cr.session_id=s.id AND cr.revision=?
      WHERE s.id=? AND p.lineage IS NOT NULL AND p.lineage_version IS NOT NULL AND l.cut IS NOT NULL AND p.profile=? AND NOT p.retired AND p.passage_format IN ${GenerationRows.formatsSql}
        AND p.revision<=cr.revision AND pr.epoch IS NOT NULL AND pr.epoch=cr.epoch AND pr.message_count<=cr.message_count
        AND NOT EXISTS(SELECT 1 FROM ch_reindex_members m WHERE m.job_id=? AND m.run_id=?)
        AND NOT EXISTS(SELECT 1 FROM ch_reindex_members m JOIN ch_reindex_requests q ON q.owner=m.owner AND q.request_id=m.request_id
          WHERE m.owner=? AND m.session_id=s.id AND m.revision<=cr.revision AND m.target_epoch=? AND q.target_profile=? AND m.retirement_generation IS NULL)""",
      claim.revision,claim.sessionId,claim.profile,claim.jobId,claim.runId,claim.owner,claim.targetEpoch,claim.profile) { r =>
      PublicationParent(r.getObject(1,classOf[UUID]),r.getObject(2,classOf[UUID]),r.getInt(3),ProblemRows.Cut.decode(Sql.json(r,"cut"),claim.sessionId,claim.runId))
    }.filter(_.cut.horizon==config.indexing.metadataHorizonWindows)
  }
  /** P0 under the checkpoint authority; with the job's staged generations of other runs, which it abandons, and the run's
    * own one if it was staged under another publication: continuing another parent (or a root where this one continues
    * one, or the reverse), or under another metadata horizon (also one a release before the horizon staged, which records
    * none): its pieces, tag counts and cut follow its own, so it starts again from nothing (ingest-limits spec §5.6.2). First
    * it takes its job's staging lock exclusively (`PostgresArchive.stagingLock`), before any other lock: it waits for the
    * staging transactions of the job's earlier attempts still in PostgreSQL, and a lock timeout there is
    * `PostgresFailures.leftover` (restart-robustness spec §4), the storage failure LeftoverStaging. Whether the run's
    * staged generation is resumed comes with it. */
  private def stage(claim: Claim,parent: Option[PublicationParent]): Option[(StagedGeneration,List[UUID],Boolean,Option[PostgresPublicationPieces.StagedWrite])] = db.transaction { c =>
    try Sql.lock(c,PostgresArchive.stagingLock(claim)) catch {
      case timeout: java.sql.SQLException if PostgresFailures.lockTimeout(timeout) => throw PostgresFailures.leftover()
    }
    Option.when(current(c,claim) && lockJob(c,claim) && Sql.one(c,s"SELECT 1 FROM ch_jobs WHERE $validJob",jobArgs(claim)*)(_ => true).contains(true) && revisionMatches(c,claim)) {
      PassageStorage.requirePolicy(c,claim.profile,IndexPolicy.ContextAwareProblemsV1)
      val abandoned=PassageStorage.abandonOtherRuns(c,claim)
      val horizon=config.indexing.metadataHorizonWindows
      val current=PassageStorage.staged(c,claim.jobId,claim.runId)
      val other=current.filterNot(PublicationRules.continues(_,parent,horizon))
      other.foreach(value => PassageStorage.abandon(c,value.generation))
      val resumed=current.filter(_ => other.isEmpty)
      val annotatorProvenance=Some((config.annotation.effectiveModel,config.annotation.effectiveRevision,config.annotation.effectivePolicy))
      val staged=resumed.getOrElse(parent.fold(PassageStorage.stage(c,claim,horizon,annotatorProvenance))(PassageStorage.stageIncremental(c,claim,_,horizon,annotatorProvenance)))
      val invalidWrite=Option.when(staged.invalid)(Sql.one(c,"SELECT xmin::text,ctid::text FROM ch_staged_generations WHERE generation=?",
        staged.generation)(r => PostgresPublicationPieces.StagedWrite(r.getString(1),r.getString(2)))
        .getOrElse(throw DomainError("internal","locked invalid publication stage disappeared")))
      (staged,abandoned++other.map(_.generation),resumed.nonEmpty,invalidWrite)
    }
  }
  private def writePassages(claim: Claim,staged: StagedGeneration,rows: ProblemRows): StagedGeneration = {
    def written(next: StagedGeneration,cut: Option[ProblemRows.Cut])(batch: Vector[ProblemRows.Passages]): Unit = {
      staging(claim,staged.generation,StagedLock.Write) { c =>
        PassageStorage.writePassages(c,staged.generation,batch)
        next.counts.foreach(counts => PassageStorage.writeLineage(c,staged.generation,rows.parent.map(_.generation),cut,counts.pieces))
        Check(PassageStorage.resume(c,claim,next),"internal","staged generation resume point not recorded")
      }
      attemptOf(claim).advance()
    }
    val batches=new PublicationRules.Batches[ProblemRows.Passages](PublicationRules.passageBytes,(batch,step) => written(staged.copy(step=step),None)(batch))
    val replayed=rows.passages(staged.step) { (step,value) =>
      value.opened.foreach(p => batches.add(step,ProblemRows.Passages(Vector(p),Vector.empty,Vector.empty,Vector.empty)))
      value.closed.foreach(p => batches.add(step,ProblemRows.Passages(Vector.empty,Vector(p),Vector.empty,Vector.empty)))
      value.spans.foreach(span => batches.add(step,ProblemRows.Passages(Vector.empty,Vector.empty,Vector(span),Vector.empty)))
      value.context.foreach(span => batches.add(step,ProblemRows.Passages(Vector.empty,Vector.empty,Vector.empty,Vector(span))))
    }
    val next=staged.copy(phase=StagedPhase.Pieces,step=0,counts=Some(replayed.counts))
    written(next,replayed.cut)(batches.drain())
    next
  }
  /** Phase W discarded embedding parts the staged chunks may have been written from: every staged chunk (with its search
    * row and piece) and the lineage tag counts of them are deleted in bounded statements, then P2 starts again at step 0. */
  private def rewritePieces(claim: Claim,staged: StagedGeneration,invalidWrite: PostgresPublicationPieces.StagedWrite): StagedGeneration = {
    beforePiecesRewrite()
    // The invalidation can be cleared or replaced between units, including by another caller on this same claim.
    // Check under the stage lock before every delete and before recording the new resume point.
    def rewriting[A](work: Connection => A): A = staging(claim,staged.generation,StagedLock.Write) { c =>
      if(Sql.one(c,"""SELECT 1 FROM ch_staged_generations WHERE generation=? AND phase='Pieces'
        AND (resume->>'invalid')::boolean AND xmin::text=? AND ctid::text=?""",
        staged.generation,invalidWrite.xmin,invalidWrite.ctid)(_ => true).isEmpty)
        throw StorageFailure(StorageFailureClass.ConflictWithWriter,None,DomainError("stale-publication","invalidated staged write changed during rewrite"))
      work(c)
    }
    // The staged chunks themselves, from the first one on (an incremental publication's start at its tail).
    while(rewriting(c => Sql.exec(c,"""DELETE FROM ch_chunks WHERE generation=? AND ordinal>=(SELECT min(ordinal) FROM ch_chunks WHERE generation=?)
      AND ordinal<(SELECT min(ordinal) FROM ch_chunks WHERE generation=?)+?""",staged.generation,staged.generation,staged.generation,PassageStorage.rowsPerStatement))>0) {}
    while(rewriting(PassageStorage.deleteLineageTagsStep(_,staged.generation))) {}
    val next=staged.copy(step=0,invalid=false)
    rewriting(c => Check(PassageStorage.resume(c,claim,next),"internal","staged generation resume point not recorded"))
    next
  }
  private def writePieces(claim: Claim,staged: StagedGeneration,counts: ProblemRows.Counts,rows: ProblemRows): Unit = {
    // The form of the space of the claim's profile, read from its row in each transaction that acts by it: the form
    // of a registered space never changes (StoredVector). The read names the registry, which the transaction did not
    // name before the forms and of which a start of another process locks the profiles exclusively. So the
    // transaction first asks, by a statement of its own, for `next`, the table that its next statement asks for
    // first: it asks for the tables that a start locks in the order of the release before the forms, and reads the
    // registry behind them (the stored-vectors specification, section 17, A10; the rule is StoredVector's).
    def form(c: Connection,next: String): StoredVector = {
      Sql.exec(c,s"LOCK TABLE $next IN ACCESS SHARE MODE")
      StoredVector.ofProfile(c,claim.profile).getOrElse(throw DomainError("internal","a publication under a profile that is not registered"))
    }
    val stored=new ProblemRows.Stored {
      private var finals=(0,Vector.empty[ProblemRows.Final])
      // A passage's pieces are consecutive: one batch of final passages read at a time.
      def passage(ordinal: Int): ProblemRows.Final = {
        if(ordinal<finals._1 || ordinal>=finals._1+finals._2.size) finals=(ordinal,staging(claim,staged.generation,StagedLock.Share)(c => PassageStorage.finals(c,staged.generation,ordinal,PassageStorage.rowsPerBatch)))
        finals._2.lift(ordinal-finals._1).getOrElse(throw DomainError("internal","staged passage missing"))
      }
      private def parent: PublicationParent = rows.parent.getOrElse(throw DomainError("internal","a root publication has no parent's pieces"))
      def carried(ordinals: Vector[Long]): Vector[ProblemRows.Final] =
        staging(claim,staged.generation,StagedLock.Share)(c => PassageStorage.carried(c,parent.generation,ordinals))
      def members(from: Long,until: Long): Vector[ProblemRows.Piece] =
        staging(claim,staged.generation,StagedLock.Share)(c => PassageStorage.members(c,parent.generation,claim.sessionId,claim.revision,from,until,form(c,"ch_generations")))
    }
    def written(step: Int)(batch: Vector[ProblemRows.Piece]): Unit = {
      staging(claim,staged.generation,StagedLock.Write) { c =>
        // A batch without a piece writes its resume point alone, as before the forms: it reads no form.
        if(batch.nonEmpty) {
          val vectors=form(c,"ch_chunks")
          Check(batch.forall(PublicationRules.embedded(_,config.embedding.dimensions,vectors)),"invalid","publication embedding")
          PassageStorage.writePieces(c,claim,staged.generation,batch,rows.parent,vectors)
        }
        Check(PassageStorage.resume(c,claim,staged.copy(step=step)),"internal","staged generation resume point not recorded")
      }
      attemptOf(claim).advance()
    }
    val batches=new PublicationRules.Batches[ProblemRows.Piece](PublicationRules.pieceBytes,(batch,step) => written(step)(batch))
    rows.pieces(staged.step,stored) { (step,pieces) => pieces.foreach(batches.add(step,_)) }
    written(counts.steps)(batches.drain())
  }
  /** P3: the search rows by ordinal ranges of PostgresArchive.searchRowsPerStatement, each statement committed, by the
    * process's search-row writers. The range the job's last transient failure stopped in (its staged generation resumed,
    * on the same range grid) is written alone first: once it commits, the attempt got past that failure (restart-
    * robustness spec §4). The range of the first statement that fails is the attempt's stopping range. */
  private def writeSearchRows(claim: Claim,generation: UUID,pieces: Int,resumed: Boolean): PostgresPublicationPieces.StagedWrite = {
    // Read the write identity with the first ordinal under the staging guard, before any P3 batch. W cannot
    // restore this identity by writing the same resume JSON. An increment starts at its first rewritten piece.
    val (searched,first)=staging(claim,generation,StagedLock.Share) { c =>
      Sql.one(c,"""SELECT xmin::text,ctid::text,(SELECT min(ordinal) FROM ch_chunks WHERE generation=?)
        FROM ch_staged_generations WHERE generation=?""",generation,generation) { r =>
        (PostgresPublicationPieces.StagedWrite(r.getString(1),r.getString(2)),Option(r.getObject(3)).fold(pieces)(_ => r.getInt(3)))
      }.getOrElse(throw new StaleStaging)
    }
    val size=PostgresArchive.searchRowsPerStatement
    def write(from: Int): Unit = {
      PostgresArchive.searchRowWriters.acquire()
      try staging(claim,generation,StagedLock.Share)(c => PassageStorage.writeSearchRows(c,generation,from,(from+size).min(pieces)))
      catch { case failed if PostgresFailures.jdbc(failed) => attemptOf(claim).stoppedAt(from); throw failed }
      finally PostgresArchive.searchRowWriters.release()
    }
    val stoppedBefore=PublicationRules.resumedRange(attemptOf(claim).transientRange,resumed,first,pieces)
    stoppedBefore.foreach { range => write(range); attemptOf(claim).advance() }
    val next=new java.util.concurrent.atomic.AtomicInteger(first)
    val stopped=new java.util.concurrent.atomic.AtomicBoolean(false)
    def writer(): Unit = {
      var from=next.getAndAdd(size)
      while(from<pieces && !stopped.get) {
        if(!stoppedBefore.contains(from)) write(from)
        from=next.getAndAdd(size)
      }
    }
    // At most the publication gate's permits: no writer waits at the gate behind its siblings' statements.
    val writers=PassageStorage.searchRowWriters.min(db.publicationPermits).min((pieces-first+size-1)/size)
    if(writers<=1) writer() else {
      val pool=java.util.concurrent.Executors.newFixedThreadPool(writers)
      try {
        val running=List.fill(writers)(pool.submit(new java.util.concurrent.Callable[Unit] { def call(): Unit = try writer() catch { case error: Throwable => stopped.set(true); throw error } }))
        running.foreach { value => try value.get() catch { case failed: java.util.concurrent.ExecutionException => throw failed.getCause } }
      } finally pool.shutdownNow()
    }
    searched
  }
  /** The switch joins the legacy pointer, its retirement/cohort and job, and the prepared pieces receipt. */
  private def switch(claim: Claim,generation: UUID,passages: Int,parent: Option[PublicationParent],
    searched: PostgresPublicationPieces.StagedWrite,prepared: Option[PiecesPreparationJournal.Attempt]): Boolean = PiecesSwitch.run { switching =>
    db.searchUnits.writeJoined { (c,_,pieces,_) =>
      lockStagingJob(c,claim)
      // Take the relation locks in startup order before any authority row lock: the job index migration
      // can hold SHARE on jobs while asking for chunks, and this unit needs ROW EXCLUSIVE to complete (or supersede).
      Sql.exec(c,"LOCK TABLE ch_jobs IN ROW EXCLUSIVE MODE")
      if(prepared.exists(a => a.state==PiecesPreparationJournal.State.NotIndexable && a.binding.pointer.nonEmpty))
        new PostgresPublicationPieces(c).lockTables()
      else if(parent.nonEmpty) Sql.exec(c,"LOCK TABLE ch_chunks IN ACCESS SHARE MODE")
      def leased: Boolean = Sql.one(c,s"SELECT 1 FROM ch_jobs WHERE $validJob",jobArgs(claim)*)(_ => true).contains(true)
      val authorized=current(c,claim) && lockJob(c,claim) && leased && revisionMatches(c,claim)
      val superseded=authorized && Sql.one(c,"SELECT g.revision>? FROM ch_sources s JOIN ch_generations g ON g.id=s.published WHERE s.id=?",claim.revision,claim.sessionId)(_.getBoolean(1)).contains(true)
      val previous=Sql.one(c,"SELECT published FROM ch_sources WHERE id=?",claim.sessionId)(r => Option(r.getObject(1,classOf[UUID]))).flatten
      PublicationRules.switch(authorized,superseded,previous,parent) match {
        case PublicationRules.Switch.Superseded => Jobs.supersede(c,s"UPDATE ch_jobs SET ${Jobs.superseding} WHERE $validJob RETURNING id",jobArgs(claim)*); false
        case PublicationRules.Switch.Abandoned => PassageStorage.abandon(c,generation); false
        case PublicationRules.Switch.Refused => false
        case PublicationRules.Switch.Complete =>
          val witness=PostgresPublicationPieces.witness(c,claim,generation,parent,searched)
          val key=PiecesPreparationJournal.Key(claim.sessionId,generation)
          installPreparedPieces {
            switching.install(claim,key,PublicationPieces.Basis(previous,Some(searched.journalIdentity)),witness.count,
              prepared,new PostgresPiecesPreparation(c),pieces,PostgresHeldOmissionReconcile.reader(c,claim.sessionId,pieces))(leased)
          }
          if(Sql.exec(c,"DELETE FROM ch_staged_generations WHERE generation=?",generation)!=1) throw new PiecesSwitch.Refused
          Sql.exec(c,"UPDATE ch_generations SET passage_count=? WHERE id=?",passages.toLong,generation)
          parent match {
            // The parent's rows stay members; only its superseded ranges' search rows go (ch_search_retirements).
            case Some(value) => PassageStorage.switchIncremental(c,claim.sessionId,generation,value)
            case None =>
              previous.foreach { previous =>
                Sql.exec(c,"INSERT INTO ch_generation_retirements(generation,payload) VALUES(?,false) ON CONFLICT DO NOTHING",previous)
              }
              PassageStorage.switchRoot(c,generation,previous,witness.lineageTags)
          }
          Sql.exec(c,"UPDATE ch_sources SET published=? WHERE id=?",generation,claim.sessionId)
          ReindexCohort.published(c,claim,generation)
          if(Sql.exec(c,s"UPDATE ch_jobs SET state='Complete',error=NULL,failure_stage=NULL,lease_until=NULL WHERE $validJob",jobArgs(claim)*)!=1)
            throw new PiecesSwitch.Refused
          true
      }
    }
  } { (key,attempt,held,_) =>
    db.searchUnits.observePublicationSwitch { (c,pieces) =>
      if(held.nonEmpty) Sql.exec(c,"LOCK TABLE ch_chunks,ch_search_chunks IN ACCESS SHARE MODE NOWAIT")
      // A detached connection can have sent COMMIT. Don't mistake an old MVCC snapshot for rollback while that
      // transaction is finishing: NOWAIT (or a row changed since the RR snapshot) leaves the outcome unresolved.
      val pointer=Sql.one(c,"SELECT published FROM ch_sources WHERE id=? AND NOT tombstone FOR SHARE NOWAIT",key.session)(
        r => Option(r.getObject(1,classOf[UUID]))).getOrElse(throw DomainError("internal","publication switch source disappeared"))
      val job=Sql.one(c,s"SELECT state FROM ch_jobs WHERE $jobIdentity",jobArgs(claim)*)(r => JobState.parse(r.getString(1))).flatten
      val seen=PiecesSwitch.switchObservation(key,attempt,new PostgresPiecesPreparation(c),job,pointer,pieces,held.nonEmpty)
      held.foreach { row =>
        PostgresHeldOmissionReconcile.reader(c,key.session,pieces).confirm(row,seen,pieces) {
          val authorized=Sql.one(c,s"""SELECT 1 FROM ch_jobs j JOIN ch_staged_generations st ON st.job_id=j.id AND st.run_id=j.run_id
            JOIN ch_users u ON u.id=? AND u.enabled JOIN ch_owner_targets t ON t.owner=u.id
            JOIN ch_revisions r ON r.session_id=j.session_id AND r.revision=j.revision
            WHERE j.id=? AND j.state='Running' AND j.lease_until>clock_timestamp() AND t.profile=? AND t.epoch=? AND r.binding_id=?
            AND st.generation=? AND st.xmin::text=? AND st.ctid::text=?""",claim.owner,claim.jobId,claim.profile,claim.targetEpoch,
            claim.revisionBinding.id,generation,searched.xmin,searched.ctid)(_ => true).nonEmpty
          authorized && ChronicleIndexing.read(c,db.indexingDefaultEnabled,claim.owner).admits(claim)
        }
      }
      PiecesSwitch.Observed(seen,PiecesSwitch.RollbackEvidence.ExcludesPendingWriter)
    }
  }
  /** Deletes the search rows of the generations a switch of the claim's source replaced (with every generation of a
    * replaced lineage, whose tag rows go too), and the derived rows of those an explicit rebuild retired, and the
    * superseded ranges of search rows, in bounded statements behind the publication gate (spec §5.2.4 retirement, §5.6.2
    * step 4); the maintenance pass completes what a crash leaves. A retirement of search rows that names chunks which a
    * staged or a published generation holds erases nothing of them and stays queued (`PassageStorage.unserve`,
    * vector-retention spec E2.R18): the call says so in one warning line for the retirement, with the claim's job, and
    * goes on to the others. Then the embedding parts of the claim's own run, if
    * that run has ended (after its switch it has; IndexCheckpoints, ''What is kept''): removal units of at most
    * PostgresMaintenance.partsPerStatement parts, each a transaction of its own, until one removes fewer. Of the claim's
    * run alone: the parts of the source's other ended runs are the maintenance's, which paces them.
    *
    * Last, the marks of the claim's session ([[SupersededRevisions]]; migration 045): the rows of its revisions that
    * are below the revision of the generation that is published when the statement runs, whichever job published
    * it and whatever became of the claim's own job, in statements of at most PostgresMaintenance.rowsPerStatement
    * rows, each a transaction of its own behind the publication gate, until one marks fewer. Never in the switch's
    * transaction, which names `ch_revision_info` nowhere. It is the last step so that the retirement before it does
    * not depend on it. A marking that fails fails the call, as every step of it does: the worker logs the failure
    * and goes on (`retirement left to maintenance`), and its job is Complete since the switch whatever the
    * retirement does. Of a statement that the database refused, or that failed before its commit was sent, nothing
    * stays, and the row stays unmarked until the maintenance pass, or a later retirement of its session, marks it,
    * whichever comes first: a retirement's statement marks every row of its session that is below the revision
    * then published. A statement can also be reported failed after its commit was sent (the answer lost, or the
    * connection failing as it is given back; ponygirls.runtime.JdbcTransactionEngine): its rows may then be
    * marked, all of them and rightly, and whichever comes next finds them marked. A step before it that fails
    * leaves the marking to the pass, or to a later retirement, as well. */
  def retire(claim: Claim): Unit = {
    def warn(kept: Option[PassageStorage.Kept]): Unit = kept.foreach(PassageStorage.warn(logger,_,Some(claim.jobId)))
    db.transaction(c => PassageStorage.retiringLineages(c,Some(claim.sessionId))).foreach(PassageStorage.retireLineage(db.maintenance,_))
    db.transaction(c => PassageStorage.retiring(c,Some(claim.sessionId))).foreach(generation => warn(PassageStorage.retire(db.maintenance,generation)))
    db.transaction(c => PassageStorage.retiringRanges(c,Some(claim.sessionId))).foreach((origin,lo) => warn(PassageStorage.retireRange(db.maintenance,origin,lo)))
    val bound=PostgresMaintenance.partsPerStatement
    while(db.maintenance.transaction(IndexCheckpoints.removeEnded(_,Some((claim.jobId,claim.runId)),bound)).parts==bound) {}
    val rows=PostgresMaintenance.rowsPerStatement
    while(db.maintenance.transaction(SupersededRevisions.mark(_,Some(claim.sessionId),rows))==rows) {}
  }
  def fail(claim: Claim,code: String): Unit = failAt(claim,code,None)
  def fail(claim: Claim,code: String,stage: IndexingStage): Unit = failAt(claim,code,Some(stage))
  /** The charged record (FailureRecord.failure). Its statements compare the attempts with the limit themselves, so the
    * rule is stated twice, here in SQL and there for the stores that read the facts out; the terminal codes are there. */
  private def failAt(claim: Claim,code: String,stage: Option[IndexingStage]): Unit = db.transaction { c =>
    val exhausted=FailureRecord.terminal(code)
    val eligibility=ownerIndexing(c,claim)
    eligibility.filterNot(_.admits(claim)).foreach(_ => park(c,claim))
    eligibility.filter(_.admits(claim)).flatMap(_ => sourceHead(c,claim)).filter(_ => lockJob(c,claim)).foreach { head =>
      // A job of an older revision is never queued again: where it would be, it ends superseded.
      val superseded=head>claim.revision && Sql.one(c,s"SELECT attempts<${Jobs.attemptLimit} AND NOT ? FROM ch_jobs WHERE $validJob",(List[Sql.Param](exhausted)++jobArgs(claim))*)(_.getBoolean(1)).contains(true)
      if(superseded) Jobs.supersede(c,s"UPDATE ch_jobs SET ${Jobs.superseding} WHERE $validJob RETURNING id",jobArgs(claim)*)
      else Sql.exec(c,s"UPDATE ch_jobs SET state=CASE WHEN attempts>=${Jobs.attemptLimit} OR ? THEN 'Failed' ELSE 'Queued' END,error=?,failure_stage=NULLIF(?,''),lease_until=NULL,transient_failures=0,transient_range=NULL,completed_windows=CASE WHEN attempts>=${Jobs.attemptLimit} OR ? THEN completed_windows ELSE 0 END,total_windows=CASE WHEN attempts>=${Jobs.attemptLimit} OR ? THEN total_windows ELSE NULL END WHERE $validJob",(List[Sql.Param](exhausted,code.take(64),stage.fold("")(_.toString),exhausted,exhausted)++jobArgs(claim))*)
    }
  }
  /** `failAt`'s record of a claim its owner's indexing no longer admits: the job parked Queued with the claim's attempt
    * refunded (or superseded under a newer head), whatever its lease; true when the claim still held the job. */
  private def park(c: Connection,claim: Claim): Boolean =
    sourceHead(c,claim).filter(_ => lockJob(c,claim)).exists { head =>
      // Parking is bookkeeping only, even after lease expiry. It cannot touch a later attempt (job fence+run+epoch).
      if(head>claim.revision) Jobs.supersede(c,s"UPDATE ch_jobs SET ${Jobs.superseding},attempts=attempts-1 WHERE $claimedJob RETURNING id",jobArgs(claim)*)
      else Sql.exec(c,s"UPDATE ch_jobs SET state='Queued',attempts=attempts-1,lease_until=NULL,fence=fence+1,completed_windows=0,total_windows=NULL WHERE $claimedJob",jobArgs(claim)*)
      true
    }
  /** The provider branch of the failure record (`indexing.providerBackoff`, ProviderBackoff), fenced as `failAt`: a claim
    * the owner's indexing no longer admits is parked as `failAt` parks it; otherwise the claim's Running job with a valid
    * lease, the whole try by `deadline`. The count of consecutive failures (`transient_failures`, shared with the database
    * holds) restarts at 1 when the attempt committed progress. The job is Failed with the failure's code when the call
    * used its window's last reservation, at the consecutive limit, or for a charged failure at the attempt limit; else
    * held Queued until `delay(k)` from now (`waiting_since` and `bulk` kept), a refusal's attempt refunded. A job of an
    * older revision is never queued again: where it would be held, it ends superseded. Only a row the fenced UPDATE
    * returns is reported; a record of this attempt that committed although its acknowledgement was lost is read again
    * (the row still carries the claim's fence and run), not written twice. The decision is FailureRecord.provider's, over
    * the facts read here under the fence; this method applies it. */
  def holdProvider(claim: Claim,failure: ProviderFailure,deadline: Deadline): ProviderOutcome = db.transactionWithin(deadline) { c =>
    val eligibility=ownerIndexing(c,claim)
    if(eligibility.exists(!_.admits(claim))) { if(park(c,claim)) ProviderOutcome.Parked else ProviderOutcome.Ended }
    else eligibility.flatMap(_ => sourceHead(c,claim)).filter(_ => lockJob(c,claim))
      .flatMap(head => Sql.one(c,s"SELECT attempts,transient_failures FROM ch_jobs WHERE $validJob",jobArgs(claim)*)(r => (head,r.getInt(1),r.getInt(2)))) match {
      case None => recordedProvider(c,claim,failure.code).getOrElse(ProviderOutcome.Ended)
      case Some((head,attempts,previous)) =>
        val own=attemptOf(claim); val progressed=own.progressed
        val stopped=own.stoppedRange
        def values(consecutive: Int,refund: Int): List[Sql.Param] = List[Sql.Param](refund,failure.code.take(64),failure.stage.toString,consecutive,stopped.nonEmpty,stopped.getOrElse(0),progressed)
        val recorded="attempts=attempts-?,error=?,failure_stage=?,transient_failures=?,transient_range=CASE WHEN ? THEN ? WHEN ? THEN NULL ELSE transient_range END"
        FailureRecord.provider(claim.revision,head,attempts,previous,progressed,failure) match {
          case FailureRecord.Provider.Failed(consecutive,limit,refund) =>
            Sql.one(c,s"UPDATE ch_jobs SET state='Failed',lease_until=NULL,$recorded WHERE $validJob RETURNING transient_failures",(values(consecutive,refund)++jobArgs(claim))*)(r => ProviderOutcome.Failed(r.getInt(1),Some(limit)))
              .getOrElse(ProviderOutcome.Ended)
          case FailureRecord.Provider.Superseded =>
            Jobs.supersede(c,s"UPDATE ch_jobs SET ${Jobs.superseding} WHERE $validJob RETURNING id",jobArgs(claim)*); ProviderOutcome.Ended
          case FailureRecord.Provider.Held(consecutive,delay,refund) =>
            Sql.one(c,s"""UPDATE ch_jobs SET state='Queued',$recorded,lease_until=clock_timestamp()+make_interval(secs=>?),completed_windows=0,total_windows=NULL
              WHERE $validJob RETURNING transient_failures,lease_until""",(values(consecutive,refund)++List[Sql.Param](delay.toSeconds.toInt)++jobArgs(claim))*)(r => ProviderOutcome.Held(r.getInt(1),r.getTimestamp(2).toInstant))
              .getOrElse(ProviderOutcome.Ended)
        }
    }
  }
  private def recordedProvider(c: Connection,claim: Claim,code: String): Option[ProviderOutcome] =
    Sql.one(c,s"SELECT state,transient_failures,lease_until FROM ch_jobs WHERE $jobIdentity AND (state='Failed' OR (state='Queued' AND lease_until IS NOT NULL)) AND error=?",(jobArgs(claim):+code.take(64))*) { r =>
      if(r.getString(1)=="Queued") ProviderOutcome.Held(r.getInt(2),r.getTimestamp(3).toInstant) else ProviderOutcome.Failed(r.getInt(2),None)
    }
  /** The transient branch of the failure record (restart-robustness spec §4), fenced as `failAt`: the claim's Running job
    * with a valid lease, the whole try by `deadline` (R-a2 M1). Held, its claim's attempt refunded, until `delay(k)`
    * from now, or Failed at the limit; the count restarts at 1 when the attempt committed progress. Only a row the fenced
    * UPDATE returns is reported held or failed: a lease that ended after the read leaves the job as it was (gate r1 F2).
    * The decision is FailureRecord.transient's, over the facts read here under the fence; this method applies it. */
  def holdTransient(claim: Claim,stage: Option[IndexingStage],deadline: Deadline): TransientOutcome = db.transactionWithin(deadline) { c =>
    head(c,claim).filter(_ => lockJob(c,claim)).flatMap(head => Sql.one(c,s"SELECT transient_failures FROM ch_jobs WHERE $validJob",jobArgs(claim)*)(_.getInt(1)).map(head -> _)) match {
      // A record of this attempt that committed although its acknowledgement was lost: the row still carries the claim's
      // fence and run (any later claim, retry or supersession changes the fence), so it is reported, not written again.
      case None => recordedTransient(c,claim).getOrElse(TransientOutcome.Ended)
      case Some((head,previous)) =>
        val own=attemptOf(claim); val progressed=own.progressed
        // The range this attempt stopped in; without one, the job's earlier range stays unless this attempt committed
        // progress (gate r1 F3: a P0 that met a leftover stopped in no range).
        val stopped=own.stoppedRange
        def values(consecutive: Int): List[Sql.Param] = List[Sql.Param](Jobs.transientCode,stage.fold("")(_.toString),consecutive,stopped.nonEmpty,stopped.getOrElse(0),progressed)
        val recorded="error=?,failure_stage=NULLIF(?,''),transient_failures=?,transient_range=CASE WHEN ? THEN ? WHEN ? THEN NULL ELSE transient_range END"
        FailureRecord.transient(claim.revision,head,previous,progressed) match {
          // A job of an older revision is never queued again: it ends superseded.
          case FailureRecord.Transient.Superseded => Jobs.supersede(c,s"UPDATE ch_jobs SET ${Jobs.superseding} WHERE $validJob RETURNING id",jobArgs(claim)*); TransientOutcome.Ended
          case FailureRecord.Transient.Exhausted(consecutive) =>
            Sql.one(c,s"UPDATE ch_jobs SET state='Failed',attempts=attempts-1,lease_until=NULL,$recorded WHERE $validJob RETURNING transient_failures",(values(consecutive)++jobArgs(claim))*)(r => TransientOutcome.Exhausted(r.getInt(1)))
              .getOrElse(TransientOutcome.Ended)
          case FailureRecord.Transient.Held(consecutive,delay) =>
            Sql.one(c,s"""UPDATE ch_jobs SET state='Queued',attempts=attempts-1,$recorded,lease_until=clock_timestamp()+make_interval(secs=>?),completed_windows=0,total_windows=NULL
            WHERE $validJob RETURNING transient_failures,lease_until""",(values(consecutive)++List[Sql.Param](delay.toSeconds.toInt)++jobArgs(claim))*)(r => TransientOutcome.Held(r.getInt(1),r.getTimestamp(2).toInstant))
              .getOrElse(TransientOutcome.Ended)
        }
    }
  }
  private def recordedTransient(c: Connection,claim: Claim): Option[TransientOutcome] =
    Sql.one(c,s"SELECT state,transient_failures,lease_until FROM ch_jobs WHERE $jobIdentity AND state IN('Queued','Failed') AND error=?",(jobArgs(claim):+Jobs.transientCode)*) { r =>
      if(r.getString(1)=="Queued") TransientOutcome.Held(r.getInt(2),r.getTimestamp(3).toInstant) else TransientOutcome.Exhausted(r.getInt(2))
    }
  private def chunkSourceBytes(c: Connection,view: ContentView,offset: Int,limit: Int): Long = view.generationId.map(generation => ReadSources.bytes(c,GenerationRows.chunks(generation,offset,limit))).getOrElse(0L)
  private def chunkCount(c: Connection,view: ContentView): Int = view.generationId.map(GenerationRows.pieceCount(c,_)).getOrElse(0)
  private def chunkCountBytes(view: ContentView,total: Int): Long = if(view.generationId.isDefined) JsonUtf8Size(Json.obj("count"->Json.fromInt(total))) else 0L
  private def chunksForView(c: Connection,view: ContentView,offset: Int,limit: Int): ChunksResult = chunksForView(c,view,offset,limit,chunkCount(c,view))
  private def chunksForView(c: Connection,view: ContentView,offset: Int,limit: Int,total: Int): ChunksResult = view.generationId match {
    case None => ChunksResult(Nil,0,offset,view)
    case Some(generation) =>
      val query=GenerationRows.chunks(generation,offset,limit)
      val values=Sql.rows(c,query.sql,query.args*)(r => Wire.decode(Chunk.codecJson,Sql.json(r,"value")))
      ChunksResult(values,total,offset,view)
  }
  def pageChunks(reader: String,id: UUID,offset: Int,limit: Int,selector: Option[ContentView],budget: ReadBudget): ChunksResult = reading(budget,selector.forall(_.generationId.nonEmpty)) { (c,materialization) =>
    Check.contentPage(offset,limit)
    val view=selectView(c,reader,id,selector,materialization)
    val total=chunkCount(c,view)
    materialization.admit(ReadSources.sum(List(chunkSourceBytes(c,view,offset,limit),chunkCountBytes(view,total))))
    chunksForView(c,view,offset,limit,total)
  }
  def passages(reader: String,id: UUID,offset: Int,limit: Int,selector: Option[ContentView]): PassagesResult = reading(ReadMaterialization.unrestricted,selector.forall(_.generationId.nonEmpty)) { c =>
    Check.contentPage(offset,limit)
    PassageStorage.passages(c,selectView(c,reader,id,selector),offset,limit)
  }
  def passageSpans(reader: String,id: UUID,passageId: UUID,offset: Int,limit: Int,selector: Option[ContentView]): PassageSpansResult = reading(ReadMaterialization.unrestricted,selector.forall(_.generationId.nonEmpty)) { c =>
    Check.contentPage(offset,limit)
    PassageStorage.spans(c,selectView(c,reader,id,selector),passageId,offset,limit)
  }
  def statuses(reader: String,offset: Int,limit: Int,budget: ReadBudget): StatusResult = reading(budget,indexed=true) { (c,materialization) =>
    Check.page(offset,limit)
    val from="FROM ch_jobs j JOIN ch_sources s ON s.id=j.session_id"
    val n = Sql.one(c,s"SELECT count(*) $from WHERE $visible",reader,reader,reader)(_.getInt(1)).get
    val query=ReadSources.Query(s"""SELECT j.id,j.session_id,j.revision,effective.state,effective.attempts,j.error,j.failure_stage,effective.completed_windows,effective.total_windows
      $from CROSS JOIN ${IndexedJobRead.effective("j","s.owner",indexingAllowed)} effective WHERE $visible ORDER BY j.id LIMIT ? OFFSET ?""",List(reader,reader,reader,limit,offset))
    materialization.admit(ReadSources.sum(List(JsonUtf8Size(Json.obj("count"->Json.fromInt(n))),ReadSources.bytes(c,query))))
    val jobs = Sql.rows(c,query.sql,query.args*)(r => JobInfo(r.getObject("id",classOf[UUID]),r.getObject("session_id",classOf[UUID]),r.getInt("revision"),JobState.parse(r.getString("state")).get,r.getInt("attempts"),Option(r.getString("error")),r.getInt("completed_windows"),Option(r.getObject("total_windows",classOf[java.lang.Integer])).map(_.intValue),Option(r.getString("failure_stage")).map(IndexingFailureStage.parse(_).getOrElse(throw DomainError("internal","invalid persisted failure stage")))))
    StatusResult(jobs,n)
  }
  def retry(owner: String,id: UUID): Unit = db.transaction { c =>
    db.profiles.resolve(OwnerTargets.read(c,owner,true).profile)
    Jobs.retry(c,owner,id,db.indexingDefaultEnabled)
  }
  protected def piecesFillLane(lane: PiecesFill.Lane): PiecesFill.Lane = lane
  private[chronicle] def fillPieces(session: UUID,countLimit: Int): PiecesFill.Outcome =
    PiecesFill.run(session,piecesFillLane(new PostgresPiecesFill(db,session)),countLimit)

}
