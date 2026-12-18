package ponygirls.retrieval.clickhouse

import cats.effect.{IO, Resource}
import cats.effect.unsafe.IORuntime
import ponygirls.auth.{IndexingChoice, IndexingPolicy, IndexingPreference}
import ponygirls.clickhouse.{ClickHouseEngine, Columns, Engines, KeyRange, OwnedServer, ReadView, Row, StagedTable, StagedValue, TestDatabase, WriteView}
import java.time.Instant
import ponygirls.retrieval.{CandidatePolicy, IndexProbe, RetrievalProfile, RetrievalStore}
import ponygirls.retrieval.contract.{Backend, BackendSuite, ManifestCapabilities, ManifestCallerRows, ManifestFixture}
import scala.concurrent.duration.*

/** The accounts' indexing preferences as the cases keep them in the test's `control` table: the stand-in of the
  * account adapter, which this module does not have. One row for an account that made a choice: `n1` its choice (1
  * enable, 0 disable, -1 none), `n2` its epoch, which advances as `IndexingPreferenceSql` advances it. */
private[clickhouse] object TestPreferences {
  val Kind = "test.indexing-preference"
  val Prefix = "preference/"
  private val None = -1L
  def rows(policy: IndexingPolicy): PreferenceRows = PreferenceRows(Kind, Prefix, Names.digest, s"nullIf(n1, $None)", "n2", policy.defaultEnabled)
  private def choice(code: Long): IndexingChoice = IndexingChoice.values.find(_.setting == Option.when(code != None)(code == 1L)).get
  def choose(view: WriteView, policy: IndexingPolicy, owner: String, chosen: IndexingChoice): Unit = {
    val key = Prefix + Names.digest(owner)
    val before = view.get(Kind, key).fold(IndexingPreference.inherited)(row => IndexingPreference(choice(row.columns.n1), IndexingChoice.Inherit, row.columns.n2))
    val requested = before.copy(choice = chosen)
    if (before != requested) {
      val epoch = if (before.enabled(policy) == requested.enabled(policy)) before.epoch else before.epoch + 1
      view.put(Row(Kind, key, "", Columns("", "", chosen.setting.fold(None)(enabled => if (enabled) 1L else 0L), epoch, 0L, Vector.empty, Vector.empty)))
    }
  }
}

/** ClickHouse through `ClickHouseRetrieval`: one engine over a database of the owned server, a unit of the engine for
  * each unit of work. Every index of the backend shares the database's `control` table, as the namespaces of a service
  * do. */
private[clickhouse] final class ClickHouseBackend(val db: TestDatabase, val engine: ClickHouseEngine, runtime: IORuntime) extends Backend {
  def this(db: TestDatabase, engine: ClickHouseEngine) = this(db, engine, IORuntime.global)
  private given IORuntime = runtime
  def manifestCapabilities: ManifestCapabilities = ClickHouseBackend.capabilities
  override def manifestFixture(profile: RetrievalProfile, window: Int, initial: ManifestCallerRows): ManifestFixture =
    new ClickHouseManifestFixture(db, engine, profile, window, initial)
  override def admissionManifest(namespace: String): RetrievalStore = {
    val index = new ClickHouseRetrieval(namespace, None, CandidatePolicy.candidatesPerLeg, None, ponygirls.retrieval.RetrievalLayout.Manifest)
    engine.createTables(index.tables).unsafeRunSync()
    index.units(engine)
  }
  private var created = Set.empty[StagedTable]
  private var opened = Set.empty[String]
  /** The namespaces that indexes were opened over since the last call. */
  def namespaces(): Set[String] = synchronized { val seen = opened; opened = Set.empty; seen }
  def checkQueues(): Unit = namespaces().foreach(queue)
  /** The adapter itself, with its tables in the database. */
  def adapter(namespace: String, profile: Option[RetrievalProfile], candidatesPerLeg: Int, policy: Option[IndexingPolicy]): ClickHouseRetrieval = {
    val index = new ClickHouseRetrieval(namespace, profile, candidatesPerLeg, policy.map(TestPreferences.rows))
    val missing = synchronized { opened += namespace; index.tables.filterNot(created) }
    if (missing.nonEmpty) {
      engine.createTables(missing).unsafeRunSync()
      synchronized { created = created ++ missing }
    }
    index
  }
  def index(namespace: String, profile: Option[RetrievalProfile], candidatesPerLeg: Int, policy: Option[IndexingPolicy]): RetrievalStore =
    adapter(namespace, profile, candidatesPerLeg, policy).units(engine)
  def choose(policy: IndexingPolicy, owner: String, choice: IndexingChoice): Unit = engine.write(TestPreferences.choose(_, policy, owner, choice)).unsafeRunSync()
  def probe(namespace: String, profile: Option[RetrievalProfile], policy: Option[IndexingPolicy], clock: IO[Instant], deadline: FiniteDuration): IndexProbe =
    adapter(namespace, profile, CandidatePolicy.candidatesPerLeg, policy).probe(engine, clock, deadline)
  def replaceRuleDigest(namespace: String,from: String,to: String): Boolean = engine.write { view =>
    view.get("retrieval.lex-rule",Names.base64(namespace)).filter(_.body==from).exists { row => view.put(row.copy(body=to)); true }
  }.unsafeRunSync()
  override def omitPublishedVector(namespace: String, source: String, ordinal: Int): Unit = {
    val ns = Names.base64(namespace)
    val id = Names.base64(source)
    val publication = read(view => PublicationRow.of(view.get(Names.Publication, s"$ns/$id").get))
    val tables = synchronized(created.filter(_.name.startsWith("retrieval_vectors_")))
    val target = for {
      table <- tables.toVector
      stage <- publication.vectors
      row <- db.rows(s"SELECT ordinal FROM ${table.name} WHERE namespace = '$ns' AND source = '$id' AND stage = '$stage' AND ordinal = $ordinal")
    } yield (table, stage)
    munit.Assertions.assertEquals(target.size, 1, "exactly one vector row must exist before the test fault")
    val (table, stage) = target.head
    db.command(s"ALTER TABLE ${table.name} DELETE WHERE namespace = '$ns' AND source = '$id' AND stage = '$stage' AND ordinal = $ordinal SETTINGS mutations_sync = 1")
  }
  /** The head of the log and, at that state, every live row of the index's kinds under the namespace's keys: a unit
    * that wrote anything took a slot, and one that wrote a row of the namespace changed a row here. */
  def held(namespace: String): AnyRef = read(view => (view.head, ClickHouseRetrieval.Kinds.map(kind => ClickHouseBackend.all(view, kind, Names.base64(namespace) + "/"))))
  /** A commit that sets the lease of every running job of the namespace into the past of the server's clock: the
    * job's row and its row of the queue, as every writer of a job's row writes them. */
  def endLeases(namespace: String): Unit = engine.write { view =>
    val writes = new RetrievalWrites(new ClickHouseRetrieval(namespace, None, 1, None), view)
    ClickHouseBackend.rows(view, Names.Job, namespace).map(row => row.key -> JobRow.of(row)).foreach { (key, job) =>
      if (job.state == JobState.Running) writes.settle(key, job.copy(lease = Some(view.stamp - ClickHouseBackend.PastMillis)), view.get(Names.Source, key).map(SourceRow.of))
    }
  }.unsafeRunSync()

  /** The queue of the namespace is what its jobs imply, at one state of the store: the row of every unfinished job
    * says where its row of the queue is ([[JobRow.QueueField]]), a job has such a row exactly while it can be claimed
    * ([[DueRow.of]]: it is unfinished, the job of its source's head, and the source eligible for the job's profile),
    * under the key its own row names and with the values its own row and its source's row give; and the queue holds
    * no other row. Returns the queue's rows in the order of their sources' ids. */
  def queue(namespace: String): Vector[QueueRow] = read { view =>
    val prefix = Names.base64(namespace) + "/"
    val sources = ClickHouseBackend.all(view, Names.Source, prefix).map(row => row.key -> SourceRow.of(row)).toMap
    val implied = ClickHouseBackend.all(view, Names.Job, prefix).flatMap { row =>
      val job = JobRow.of(row)
      munit.Assertions.assert(JobRow.settled(row) || !job.unfinished, s"the unfinished job under ${row.key} does not say where its row of the queue is")
      val wanted = sources.get(row.key).flatMap(DueRow.of(job, _))
      munit.Assertions.assertEquals(job.queue.nonEmpty, wanted.nonEmpty, s"the job under ${row.key} names a row of the queue exactly while it can be claimed")
      wanted.map(due => due.row(prefix + job.profile + "/" + Queue.digits(job.queue.get) + "/" + row.key.substring(prefix.length)) ->
        QueueRow(Names.text(row.key.substring(prefix.length)), job.profile, job.queue.get, due))
    }
    munit.Assertions.assertEquals(ClickHouseBackend.all(view, Names.Due, prefix), implied.map(_._1).sortBy(_.key), s"the queue of $namespace is what its jobs imply")
    // The jobs were read in the order of their keys, which is that of their sources' ids.
    implied.map(_._2)
  }

  def read[A](work: ReadView => A): A = engine.read(work).unsafeRunSync()
  /** The sources of the namespace by their ids, in the order of their keys. */
  def sources(namespace: String): Vector[(String, SourceRow)] = read { view =>
    ClickHouseBackend.rows(view, Names.Source, namespace).map(row => Names.text(row.key.substring(Names.base64(namespace).length + 1)) -> SourceRow.of(row))
  }
  /** The bodies of the chunks under one stage of a staged table. */
  def bodies(table: StagedTable, namespace: String, id: String, stage: String): Vector[String] = read { view =>
    view.staged(table, Names.base64(namespace), Names.base64(id), stage, 0L, ClickHouseBackend.Page).map(_.values(1)).collect { case StagedValue.Text(body) => body }
  }
  /** The live rows of the index's kinds that belong to the source: none after a purge. */
  def rowsOf(namespace: String, id: String): Vector[Row] = read { view =>
    val key = Names.base64(namespace) + "/" + Names.base64(id)
    List(Names.Source, Names.Job, Names.Publication).flatMap(view.get(_, key)).toVector ++ view.range(KeyRange(Names.Accepted, key + "/", None, ClickHouseBackend.Page, reverse = false)) ++
      ClickHouseBackend.all(view, Names.Due, Names.base64(namespace) + "/").filter(_.key.endsWith("/" + Names.base64(id)))
  }
}
/** A row of the queue as a case reads it: the source's id, the profile whose queue the row is in, the head the row
  * was put under, and the row. */
private[clickhouse] final case class QueueRow(source: String, profile: String, at: Long, due: DueRow)
private[clickhouse] object ClickHouseBackend {
  def owned(runtime: IORuntime): Resource[IO, ClickHouseBackend] =
    Resource.fromAutoCloseable(IO.blocking(new TestDatabase(OwnedServer.required))).flatMap { db =>
      ClickHouseEngine.resource(Engines.config(db, Engines.Units)).map(engine => new ClickHouseBackend(db, engine, runtime))
    }
  val capabilities: ManifestCapabilities = ManifestCapabilities(stagedVersions = true, carriedRanges = true,
    e13 = true, raisedPieceLimit = true, collectionBacklog = true)
  private val Page = 10000
  private val PastMillis = 1000L
  private def rows(view: ReadView, kind: String, namespace: String): Vector[Row] = {
    val page = view.range(KeyRange(kind, Names.base64(namespace) + "/", None, Page, reverse = false))
    assert(page.size < Page, "a case holds fewer rows than one read returns")
    page
  }
  /** Every row of `kind` under `prefix`, in the order of the keys, read in pages. */
  def all(view: ReadView, kind: String, prefix: String): Vector[Row] = {
    val found = Vector.newBuilder[Row]
    var beyond = Option.empty[String]
    var more = true
    while (more) {
      val page = view.range(KeyRange(kind, prefix, beyond, Page, reverse = false))
      found ++= page
      beyond = page.lastOption.map(_.key)
      more = page.size == Page
    }
    found.result()
  }
}

/** The cases of a contract suite on ClickHouse: one database of the owned server and one engine for the suite, a
  * namespace of its own for each fixture. Without the owned server's environment every case fails. */
private[clickhouse] trait OnClickHouse extends BackendSuite {
  import cats.effect.unsafe.implicits.global
  override protected def admissionReadback: Boolean = true
  override protected def manifestCapabilities: ManifestCapabilities = ClickHouseBackend.capabilities
  private var opened = Option.empty[(ClickHouseBackend, IO[Unit])]
  /** The suite's backend, opened by its first case. */
  protected def clickhouse: ClickHouseBackend = synchronized {
    opened.getOrElse {
      val started = ClickHouseBackend.owned(global).allocated.unsafeRunSync()
      opened = Some(started)
      started
    }._1
  }
  protected def backend(): Backend = clickhouse
  /** After every case, of every namespace it opened an index over: the queue is what the jobs imply
    * ([[ClickHouseBackend.queue]]). A case fails here when a call left a job without its row of the queue, or a row
    * of the queue without its job. */
  override def afterEach(context: AfterEach): Unit = {
    try synchronized(opened).foreach((backend, _) => backend.checkQueues())
    finally super.afterEach(context)
  }
  override def afterAll(): Unit = {
    synchronized(opened).foreach { (_, release) => release.unsafeRunSync() }
    super.afterAll()
  }
}
/** The two contract suites that hold a case which cannot fit munit's default of 30 s on this store (decision Q265),
  * and no other suite: the other legs keep the default. The bound is a guard against a hang, not a budget.
  *
  * The arithmetic: a unit that writes is one synced block, 10 to 25 of them a second by the design (Q261).
  * `RetrievalContractTest`, "caller-owned page limits above 100", makes 805 units that write (201 projections, and for
  * each a claim, an acceptance and a publication, each a unit as a worker's are): 32 to 80 s before any load of the
  * host; measured 41 to 47 s, and 31.5 s with the server's data on a tmpfs. `AuthorizedCandidateTest`, "ACL and typed
  * filters precede each candidate-window leg", originally projected and published 240 sources in two units. The
  * case now fills the exact source window with 90 sources; its suite retains the same hang guard. */
private[clickhouse] trait ManyUnits extends OnClickHouse {
  override val munitTimeout: Duration = ManyUnits.CaseBound
}
private[clickhouse] object ManyUnits {
  val CaseBound: FiniteDuration = 5.minutes
}
