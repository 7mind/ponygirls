package chronicle.storage.clickhouse

import cats.effect.{IO, Resource}
import cats.syntax.all.*
import chronicle.{Config, IndexProfileCatalog, NativeStoreSettings, SearchPolicy, SearchUnits, SessionProjection}
import chronicle.plugins.StoreLaunch
import chronicle.storage.transfer.{FreezeId, TargetId}
import chronicle.storage.transfer.Manifest.Placement
import java.time.Instant
import java.util.concurrent.atomic.AtomicBoolean
import ponygirls.clickhouse.{EngineConfig, ClickHouseEngine, Parameter, ReadLimits, ReadView}
import ponygirls.retrieval.{RetrievalError, RetrievalLayout, RetrievalProfile}
import ponygirls.retrieval.clickhouse.ClickHouseRetrieval
import ponygirls.runtime.StartFailure
import scala.concurrent.duration.FiniteDuration

/** What the archive holds that a physical pass would face, reported and never acted on (owner decision Q639: the
  * ClickHouse archive runs without physical collection). Nothing here deletes, marks, leases or stores anything.
  *
  * One read is one engine unit: the census of [[ClickHouseCollectionInventory]], the two Manifest queues (heads and
  * pieces) and the gross occupancy of every table the census verified, all at the unit's head and server clock.
  * The queue is LOGICAL work still to be collected: its prefix is read whole (a limit does not bound a read), and
  * `control`'s gross physical rows are checked first against [[ControlRowBudget]] so that no read can exceed what
  * was measured. The occupancy is PHYSICAL: the catalog's rows and compressed bytes of each table's active parts at
  * the moment of the catalog read (after the unit's head, not at it). It is not reclaimable bytes, and the age of
  * the oldest queued work is not the age of the garbage. Neither the stopped condition of another process nor DDL
  * or grant changes during the read are proved; the caller owns the verified database and its confirmed placement. */
private[chronicle] final class ClickHouseCollectionReport(engine: ClickHouseEngine, settings: EngineConfig, catalog: IndexProfileCatalog,
    placement: Placement, budget: Long = ClickHouseCollectionReport.ControlRowBudget) {
  import ClickHouseCollectionReport.*

  private val inventory = new ClickHouseCollectionInventory(engine, settings, catalog, placement)
  private val deployed: RetrievalProfile = SearchUnits.profile(catalog.preferred)
  private val queues = List(
    Index.Heads -> binding(SessionProjection.headsNamespace, None),
    Index.Pieces -> binding(SessionProjection.piecesNamespace, Some(deployed)))
  // Local scheduling only: one schedule per handle. It is no authority over the database.
  private val scheduled = new AtomicBoolean(false)

  /** One whole report or a typed refusal; never a part of one. */
  def read: IO[Report] = inventory.observing(bound, measure).map { case (snapshot, (queued, tables, observed)) =>
    new Report(snapshot.target, snapshot.head, snapshot.stampMillis, observed, snapshot.placement, snapshot.imported, queued, tables)
  }

  private def bound(view: ReadView): Unit = {
    val (control, _) = occupancy(view, List("control"), None)
    if (control.map(_.rows.count).sum > budget) throw Refused(Reason.OverBudget)
  }

  private def measure(view: ReadView, snapshot: ClickHouseCollectionInventory.Snapshot): (Vector[Queued], Vector[Occupancy], Long) = {
    val queued = queues.map { (index, manifest) =>
      val backlog = try manifest.reads(view).collectionBacklog catch {
        case _: RetrievalError | _: IllegalStateException => throw Refused(Reason.Backlog)
      }
      def aged(origin: Option[Instant]): Option[Age] = origin.map { at =>
        // The origin was written by a unit that opened no later than this one: an age below zero is not an age.
        val age = snapshot.stampMillis - at.toEpochMilli
        if (age < 0L) throw Refused(Reason.Backlog)
        Age(at, age)
      }
      Queued(index, backlog.items, aged(backlog.oldest), aged(backlog.oldestPurge))
    }.toVector
    val names = "control" :: snapshot.staged.map(_.name)
    if (names.distinct != names) throw Refused(Reason.Occupancy)
    val (tables, observed) = occupancy(view, names, Some(snapshot.target))
    (queued, tables, observed)
  }

  /** The catalog's rows and bytes of exactly `names`, from the database that holds `control`: each exactly once, a
    * missing name, an unknown number or another database is no occupancy. `observed` is the server's clock at the
    * catalog read. Each batch is one statement anchored in the unit's snapshot (`collection_layout`, one key). */
  private def occupancy(view: ReadView, names: List[String], target: Option[TargetId]): (Vector[Occupancy], Long) = {
    val batches = names.grouped(ReadLimits.MaxKeys).toList.flatMap { group =>
      val tables = "FROM system.tables WHERE database = currentDatabase() AND has(splitByChar(',', {targets:String}), name)"
      val query = ClickHouseCollectionInventory.anchored(
        "SELECT currentDatabase() AS db_name, currentUser() AS principal, " +
          "(SELECT groupArray(toString(uuid)) FROM system.databases WHERE name = currentDatabase() AND engine = 'Atomic') AS identity, " +
          s"(SELECT groupArray(concat(name, ':', toString(ifNull(toInt64(total_rows), toInt64(-1))), ':', toString(ifNull(toInt64(total_bytes), toInt64(-1))))) $tables) AS tables, " +
          "toInt64(toUnixTimestamp64Milli(now64(3))) AS observed " +
          "FROM collection_layout WHERE key = {layout_key:String}", List("targets" -> Parameter.Text(group.mkString(","))))
      val answer = view.select(query) { row =>
        (row.text("db_name"), row.text("principal"), row.texts("identity"), row.texts("tables"), row.whole("observed"))
      } match {
        case Vector((database, user, Vector(uuid), entries, observed)) if database == settings.endpoint.database &&
            user == settings.endpoint.user && target.forall(_.instance.toString == uuid) => Some(entries -> observed)
        // Before the census only the size of `control` is wanted: a store without its layout row is the census's to judge.
        case Vector() if target.isEmpty => None
        case _ => throw Refused(Reason.Occupancy)
      }
      answer.map { (entries, observed) =>
        val rows = entries.map { entry =>
          entry.split(":", -1) match {
            case Array(name, counted, sized) => (counted.toLongOption, sized.toLongOption) match {
              case (Some(r), Some(b)) if r >= 0L && b >= 0L && group.contains(name) => Occupancy(name, GrossRows(r), GrossBytes(b))
              case _ => throw Refused(Reason.Occupancy)
            }
            case _ => throw Refused(Reason.Occupancy)
          }
        }
        if (rows.map(_.table).sorted != group.sorted) throw Refused(Reason.Occupancy)
        rows -> observed
      }
    }
    batches.flatMap(_._1).toVector -> batches.map(_._2).maxOption.getOrElse(0L)
  }
}

private[chronicle] object ClickHouseCollectionReport {
  import ClickHouseCollectionControl.CommandName

  /** The most gross physical rows `control` may hold for a report. The queue's aggregate reads every version of its
    * prefix, which `control`'s gross rows bound whatever the prefix; beyond it the report refuses whole, never reports
    * part. Measured once at the largest size carried to its end (the test's footprint case). */
  val ControlRowBudget = 100000L

  /** One report a schedule gives per interval; the production default of the schedule's wait. */
  def Interval: FiniteDuration = ClickHouseStorage.collectionInterval

  enum Index(val label: String) {
    case Heads extends Index("heads")
    case Pieces extends Index("pieces")
  }
  /** Rows of the catalog's active parts, gross: versions of any age, kind or key. Not logical rows, not garbage. */
  final case class GrossRows(count: Long) extends AnyVal
  /** Compressed bytes of the catalog's active parts, gross. Not reclaimable bytes. */
  final case class GrossBytes(count: Long) extends AnyVal
  final case class Occupancy(table: String, rows: GrossRows, bytes: GrossBytes)
  /** An origin written by the queue and its age in milliseconds of the SERVER's clock at the unit's opening read. */
  final case class Age(origin: Instant, millis: Long)
  /** Logical queued work at the unit's head. `None` is no such work; it is never a zero age. */
  final case class Queued(index: Index, items: Long, oldest: Option[Age], oldestPurge: Option[Age])

  final class Report private[clickhouse] (val target: TargetId, val head: Long, val serverMillis: Long, val catalogMillis: Long,
      val placement: Placement, val imported: Option[FreezeId], val queues: Vector[Queued], val tables: Vector[Occupancy]) {
    /** One line: no stored payload, path, URL or credential; the database's native identity, never its name. */
    def line: String = {
      def age(at: Option[Age]): String = at.fold("none")(a => s"${a.millis}ms")
      val queued = queues.map(q => s"${q.index.label}(items=${q.items} oldest-age=${age(q.oldest)} oldest-purge-age=${age(q.oldestPurge)})").mkString(" ")
      val physical = tables.map(t => s"${t.table}(rows=${t.rows.count} bytes=${t.bytes.count})").mkString(" ")
      val where = placement match {
        case Placement.Store => "store"
        case _: Placement.Files => "files"
      }
      s"Chronicle physical collection report database=${target.instance} placement=$where imported=${imported.nonEmpty} head=$head " +
        s"server-time-ms=$serverMillis logical-queues[at the head; ages by the server clock are of the oldest queued work only, " +
        s"not of the garbage: $queued] gross-physical[catalog at server-time-ms=$catalogMillis, ${tables.size} verified tables, active parts, " +
        s"compressed, not reclaimable: $physical]"
    }
  }

  enum Reason(val code: String, val text: String) {
    case NotInstalled extends Reason("collection-report-unavailable", "no ClickHouse collection report capability is installed")
    case DeletionDisabled extends Reason("collection-deletion-disabled", "physical collection is disabled for ClickHouse; the inventory was reported and nothing was deleted")
    case Backlog extends Reason("collection-backlog", "the Manifest queue backlog cannot be established")
    case Occupancy extends Reason("collection-occupancy", "the gross physical occupancy of the verified tables cannot be established")
    case OverBudget extends Reason("collection-over-budget", "the control log holds more physical rows than a report reads")
  }
  final case class Refused(reason: Reason) extends RuntimeException(reason.text)

  /** Construct only inside a resource that holds the verified database and its confirmed placement, with the service
    * and any writable standby stopped; the report adopts, repairs and writes nothing. */
  trait Stopped {
    def exclusive(config: Config): Resource[IO, ClickHouseCollectionReport]
  }

  private val own: StartFailure.Known = { case Refused(reason) => reason.code -> reason.text }
  val known: StartFailure.Known = own.orElse(ClickHouseCollectionControl.known)

  private def binding(namespace: String, profile: Option[RetrievalProfile]): ClickHouseRetrieval =
    new ClickHouseRetrieval(namespace, profile, SearchPolicy.candidatesPerLeg, None, RetrievalLayout.Manifest)

  /** Store and arguments first, before any I/O. */
  def admit(selected: Option[NativeStoreSettings], operation: StoreLaunch.Command, installed: Option[Stopped]): IO[Stopped] = IO.defer {
    import ClickHouseCollectionControl.{Reason as Control, Refused as Refusal}
    if (operation.name != CommandName || operation.arguments.nonEmpty) IO.raiseError(Refusal(Control.Arguments))
    else selected match {
      case Some(_: NativeStoreSettings.ClickHouse) => IO.fromOption(installed)(Refused(Reason.NotInstalled))
      case _ => IO.raiseError(Refusal(Control.WrongStore))
    }
  }

  /** The strict action of the one-shot for a stopped store: it emits the report and THEN refuses, always, also for an
    * empty backlog. It never succeeds: a successful exit would mean "reported" or "collected". A read that fails emits
    * nothing and ends with its own typed failure. */
  def command(config: Config, operation: StoreLaunch.Command, installed: Option[Stopped], told: String => Unit): Resource[IO, IO[Boolean]] =
    Resource.eval(admit(config.nativeStore, operation, installed)).map { stopped =>
      IO.defer(stopped.exclusive(config).use(_.read)).flatMap { report =>
        IO(told(report.line)) *> IO.raiseError[Boolean](Refused(Reason.DeletionDisabled))
      }
    }

  /** The schedule: one report and its refusal per interval, the first after the interval, and never a deletion. */
  def serving(reporter: Option[ClickHouseCollectionReport], log: String => IO[Unit]): Resource[IO, Unit] = serving(reporter, IO.sleep, log)

  private[clickhouse] def serving(reporter: Option[ClickHouseCollectionReport], delay: FiniteDuration => IO[Unit],
      log: String => IO[Unit]): Resource[IO, Unit] = serving(reporter, delay, Interval, log)

  private[clickhouse] def serving(reporter: Option[ClickHouseCollectionReport], delay: FiniteDuration => IO[Unit], interval: FiniteDuration,
      log: String => IO[Unit]): Resource[IO, Unit] =
    Resource.eval(IO.fromOption(reporter)(Refused(Reason.NotInstalled))).flatMap { current =>
      def refusal(error: Throwable): String = StartFailure.line("chronicle", CommandName, StartFailure.classify(error, known), None)
      // A failed sink is neither a read result nor a reason to read again before the next interval.
      def say(line: String): IO[Unit] = IO.defer(log(line)).attempt.void
      val turn = IO.defer(delay(interval)) *> current.read.attempt.flatMap {
        case Right(report) => say(report.line) *> say(refusal(Refused(Reason.DeletionDisabled)))
        case Left(error) => say(refusal(error))
      }
      Resource.make(IO(current.scheduled.compareAndSet(false, true)).flatMap(IO.raiseUnless(_)(
        ClickHouseCollectionControl.Refused(ClickHouseCollectionControl.Reason.AlreadyScheduled))))(_ => IO(current.scheduled.set(false))) *>
        Resource.make(turn.foreverM.start)(_.cancel).void
    }
}
