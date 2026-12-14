package chronicle.storage.clickhouse

import chronicle.{IndexPolicy, StorageFailure, StorageFailureClass}
import chronicle.api.JobState
import java.util.UUID
import ponygirls.auth.IndexingPolicy
import ponygirls.clickhouse.{ClickHouseFailure, Columns, Parameter, ReadLimits, ReadView, RequestLimits, Row, SnapshotQuery, SnapshotTable}
import scala.collection.mutable

/** A bounded fold of control facts, not an index read. LIMIT caps the reply, not the physical scan:
  * even a point miss can read whole granules. Each statement reserves one physical scan allowance
  * before it runs; the request count, keys, census rows and reply bytes are cumulative.
  *
  * A read the fold asks for is charged, bounded and decoded where the fold asks for it, one read after another.
  * Where the keys of two reads that follow each other are known and neither depends on what the other finds, they
  * can be read in ONE statement ahead of the first ([[together]]): the second is then answered from the reply that is
  * held, and is charged as a read of its own, in the same order, against the same allowances. A read made ahead that
  * is not asked for is only a read: nothing is charged for it, and nothing is kept beyond this object, which is one
  * view's. */
private[clickhouse] final class ClickHouseStandingRows(view: ReadView, policy: IndexingPolicy, replyBytes: Long = ClickHouseStandingRows.ReplyBytes) {
  import ChronicleKinds.*
  import ClickHouseStandingRows.*
  import Stored.*

  private var statements = MaxStatements
  private var work = MaxWork
  private var bytes = replyBytes
  private var heads = MaxHeads
  private val spaces = mutable.Map.empty[String, Option[String]]
  private val verified = mutable.Set.empty[String]
  private val ahead = mutable.Map.empty[Shape, (Int, Reply)]

  private def chargeWork(n: Int): Unit = {
    if (n > work) refuse("standing-work")
    work -= n
  }

  // Bound both the number and encoded width of prefixes. Point queries pass the keys twice,
  // once to the engine for pruning and once for exact equality after version resolution.
  def batches[A](values: Vector[A])(key: A => String): Vector[Vector[A]] = {
    val out = Vector.newBuilder[Vector[A]]
    var batch = Vector.empty[A]
    var size = 0L
    values.foreach { value =>
      val next = 9L * key(value).length + ParameterOverhead
      if (next > RequestBatchBytes) refuse("standing-request")
      if (batch.size == SnapshotTable.MaxPrefixes || size + next > RequestBatchBytes) {
        out += batch
        batch = Vector.empty
        size = 0L
      }
      batch :+= value
      size += next
    }
    if (batch.nonEmpty) out += batch
    out.result()
  }

  /** One read, charged where it is asked for: its statement, its width against the room that is left, its rows. It is
    * answered from a reply read ahead when there is one for the same keys and a limit at least its own (a reply that
    * found no more than that limit is complete for a lower one), else by a statement of its own. */
  private def select(branch: Branch): Vector[Row] = {
    if (statements == 0) refuse("standing-work")
    statements -= 1
    val room = bytes.min(view.maxAnswerBytes)
    // A reserved read is checked against its reservation before it is sent and charges it whether or not a row
    // comes back, so that what it costs does not depend on what is stored. Any other read is charged its answer.
    if (room < branch.reservation.getOrElse(FrameBytes)) refuse("standing-reply")
    branch.reservation.foreach(bytes -= _)
    val cap = branch.reservation.getOrElse(room)
    val reply = ahead.remove(branch.shape).filter(_._1 >= branch.limit).map(_._2).getOrElse(fetch(Vector((branch.shape, branch.limit, cap))).head)
    if (reply.found > branch.limit) refuse(branch.over)
    if (!reply.whole || reply.width > cap) {
      // Under a reservation the reader's own facts cannot make a row too wide: the store holds a row it should not.
      if (branch.reservation.isDefined) throw StorageFailure(StorageFailureClass.Fault, Some("standing-wide-row"),
        new IllegalStateException(s"a stored ${branch.shape.kind} row is wider than its reservation"))
      refuse("standing-reply")
    }
    if (reply.rows.nonEmpty && branch.reservation.isEmpty) bytes -= reply.width
    reply.rows
  }

  /** One statement for `reads` (shape, limit, room), each under a table of its own and tagged: it reads each of them as
    * a read of its own was read, a row of its answer being kept or not by that read's limit and room alone. The physical
    * allowance is the statement's, one for all of them. It charges nothing. */
  private def fetch(reads: Vector[(Shape, Int, Long)]): Vector[Reply] = {
    val parts = reads.zipWithIndex.map { case ((shape, limit, cap), tag) =>
      val alias = if (tag == 0) "standing_rows" else s"standing_rows_$tag"
      val names = shape.prefixes.indices.map(i => s"b${tag}k$i").toList
      val where = if (shape.point) s"key IN (${names.map(name => s"{$name:String}").mkString(",")})" else "1"
      val text = s"""SELECT $tag AS tag, ok, found, width, if(ok,key,'') AS row_key, if(ok,payload,'') AS row_body,
        if(ok,first,'') AS row_first, if(ok,second,'') AS row_second, n1, n2
        FROM (SELECT *, found <= {b${tag}limit:UInt64} AND width <= {b${tag}cap:UInt64} AS ok FROM
          (SELECT *, count() OVER () AS found,
            sum($FrameBytes + ${ReadLimits.AnswerShare} * (length(key)+length(payload)+length(first)+length(second))) OVER () AS width,
            row_number() OVER () AS place
            FROM (SELECT key, ${shape.projection} FROM $alias WHERE $where LIMIT {b${tag}lookahead:UInt64})))
        WHERE ok OR place = 1"""
      val keyed: List[(String, Parameter)] = if (shape.point) names.zip(shape.prefixes).map((name, key) => name -> Parameter.Text(key)) else Nil
      (text, SnapshotTable.under(alias, shape.kind, shape.prefixes), keyed ++ List[(String, Parameter)](s"b${tag}limit" -> Parameter.Whole(limit.toLong),
        s"b${tag}lookahead" -> Parameter.Whole(limit.toLong + 1L), s"b${tag}cap" -> Parameter.Whole(cap)))
    }
    val query = SnapshotQuery(s"""SELECT * FROM (${parts.map(_._1).mkString(" UNION ALL ")})
      SETTINGS max_threads=1, max_rows_to_read=$PhysicalRows, max_bytes_to_read=$PhysicalBytes,
        max_memory_usage=$PhysicalMemory, read_overflow_mode='throw'""", parts.map(_._2).toList, parts.flatMap(_._3).toList)
    val answered = try view.select(query) { record =>
      val tag = record.whole("tag").toInt
      (tag, record.whole("found"), record.whole("width"), record.whole("ok") == 1L,
        Row(reads(tag)._1.kind, record.text("row_key"), record.text("row_body"),
          Columns.empty.copy(s1 = record.text("row_first"), s2 = record.text("row_second"), n1 = record.whole("n1"), n2 = record.whole("n2"))))
    } catch { case e: ClickHouseFailure if e.exception.exists(ScanRefusals) => refuse("standing-scan", e) }
    reads.indices.map { tag =>
      val mine = answered.filter(_._1 == tag)
      Reply(mine.headOption.fold(0L)(_._2), mine.headOption.fold(0L)(_._3), if (mine.forall(_._4)) mine.map(_._5) else Vector.empty, mine.forall(_._4))
    }.toVector
  }

  /** Reads `branches`, each a read the fold is about to ask for and of one batch, in one statement, when that is no
    * more than the reads would be asked as: the statements are there to be charged and the keys together are one batch
    * of a read and travel as one request. The reply room of the statement is the allowance that is left, shared by its
    * reads, so that no more than the allowance crosses the wire; a read whose reply is wider than its share is not kept
    * and is made where it is asked for, with the room it then has. Otherwise nothing is read here, and each read is made
    * where it is asked for. */
  private def together(branches: Vector[Branch]): Unit = {
    val share = bytes.min(view.maxAnswerBytes) / branches.size
    val keys = branches.flatMap(_.shape.prefixes)
    if (statements >= branches.size && share >= FrameBytes && branches.forall(b => b.limit >= 0 && b.shape.prefixes.nonEmpty) &&
        keys.size <= SnapshotTable.MaxPrefixes && keys.map(9L * _.length + ParameterOverhead).sum <= RequestBatchBytes)
      fetch(branches.map(b => (b.shape, b.limit, share))).zip(branches).foreach { (reply, b) =>
        if (reply.whole || reply.found > b.limit) ahead(b.shape) = b.limit -> reply
      }
  }

  private def point(kind: String, keys: Vector[String], projection: String = Facts, reservation: Option[Long] = None): Branch = {
    val distinct = keys.distinct
    Branch(Shape(kind, distinct.toList, projection, point = true), distinct.size, "standing-work", reservation)
  }
  private def points(kind: String, keys: Vector[String], projection: String = Facts, reservation: Option[Long] = None): Map[String, Row] = {
    val distinct = keys.distinct
    chargeWork(distinct.size)
    batches(distinct)(identity).iterator.flatMap(batch => select(point(kind, batch, projection, reservation))).map(row => row.key -> row).toMap
  }

  /** A census of `prefixes`, with `left` of the work allowance left once its prefixes are charged. */
  private def censusOf(kind: Kind, prefixes: List[String], projection: String, isHead: Boolean, left: Int): Branch =
    Branch(Shape(kind.name, prefixes, projection, point = false), if (isHead) left.min(heads) else left, if (isHead && heads <= left) "standing-heads" else "standing-work")
  private def census(kind: Kind, prefixes: List[String], projection: String, isHead: Boolean = false): Vector[Row] = {
    chargeWork(prefixes.size)
    val rows = select(censusOf(kind, prefixes, projection, isHead, work))
    chargeWork(rows.size)
    if (isHead) heads -= rows.size
    rows
  }

  /** The reads that [[peers]] and [[indexing]] ask for first of an enabled reader, in one statement: her groups, and her own
    * preference (the key is hers, whatever her groups are). Not asked of a reader who is not known to be enabled. */
  def groupsAndPreference(reader: String): Unit = {
    val (kind, key) = OwnerAccess.preference(reader)
    if (work >= 2) together(Vector(censusOf(MemberOf, List(MemberOf.prefix(reader)), KeysOnly, false, work - 1), point(kind, Vector(key), Preferences)))
  }
  /** The reads that [[targets]] and [[liveHeads]] ask for of consenting owners, in one statement: the keys of both are
    * theirs, and neither depends on the other. The census is read with the limit it has once the targets are charged. */
  def targetsAndHeads(owners: Vector[String]): Unit = {
    val named = point(Target.name, owners.map(Target.key(_)))
    val left = work - named.limit - owners.size
    if (left >= 0) together(Vector(named, censusOf(SrcBy, owners.map(SrcBy.prefix(_)).toList, HeadFacts, true, left)))
  }

  private def enabled(row: Row): Boolean = row.body match {
    case "true" => true
    case "false" => false
    case _ => Stored.broken(User)
  }
  def enabled(owners: Vector[String]): Vector[String] = {
    val rows = points(User.name, owners.map(User.key(_)), Enabled)
    owners.filter(owner => rows.get(User.key(owner)).exists(enabled))
  }
  def archiveOwners: Vector[String] = census(User, List(""), Enabled).filter(enabled).map(row => Stored.text(User, row.key))
  def groups(reader: String): Vector[UUID] = census(MemberOf, List(MemberOf.prefix(reader)), KeysOnly)
    .map(row => Stored.id(MemberOf, Stored.parts(MemberOf, row.key)(1)))
  def peers(reader: String): Vector[String] = batches(groups(reader))(Member.prefix(_)).flatMap { group =>
    census(Member, group.map(Member.prefix(_)).toList, KeysOnly).map(row => Stored.text(Member, Stored.parts(Member, row.key)(1)))
  }.distinct.filterNot(_ == reader)
  def shares(reader: String, owner: String): Boolean =
    batches(groups(reader))(Member.key(_, owner)).exists(group => points(Member.name, group.map(Member.key(_, owner)), KeysOnly).nonEmpty)

  def indexing(owners: Vector[String]): Map[String, Ingest.Indexing] = {
    val fields = owners.map(owner => owner -> OwnerAccess.preference(owner))
    val rows = fields.groupMap(_._2._1)(_._2._2).map((kind, keys) => kind -> points(kind, keys, Preferences))
    fields.iterator.map { case (owner, (kind, key)) => owner -> OwnerAccess.indexing(rows(kind).get(key), policy) }.toMap
  }
  def targets(owners: Vector[String]): Map[String, String] = points(Target.name, owners.map(Target.key(_))).valuesIterator
    .map(TargetRow.checked).map((owner, target) => owner -> target.profile).toMap

  /** `alongside`: the heads whose canonical sources and publications are read after the profiles' (the fold's first batch
    * of them); the keys of those reads are theirs, so they are read ahead with the profiles' and the spaces' reads. */
  def loadSpaces(profiles: Vector[String], alongside: Vector[Head]): Unit = {
    val names = profiles.distinct.filterNot(spaces.contains)
    if (names.exists(name => !Keys.fits(name))) Stored.broken(Profile)
    val canonical = point(Src.name, alongside.map(head => Src.key(head.id)))
    val named = point(Profile.name, names.map(Profile.key(_)))
    if (work >= named.limit + canonical.limit) together(Vector(named, canonical))
    val found = points(Profile.name, names.map(Profile.key(_))).valuesIterator.map(ProfileRow.checked).map(profile => profile.profile -> profile).toMap
    val needed = found.valuesIterator.filter(profile => Policies(profile.policy)).map(_.space).toVector.distinct.filterNot(verified)
    for {
      reply <- ahead.get(canonical.shape).map(_._2) if reply.whole && reply.found == reply.rows.size
      held <- scala.util.Try(checked(alongside, reply.rows.map(row => row.key -> row).toMap)).toOption
      generations = point(Gen.name, held.flatMap(source => source.published.map(pin => GenRow.key(source.id, pin.generation))))
      space = point(Space.name, needed.map(Space.key(_)))
      if work >= space.limit + canonical.limit + generations.limit
    } together(Vector(space, generations))
    val registered = points(Space.name, needed.map(Space.key(_))).valuesIterator.map(SpaceRow.checked).map(_.id).toSet
    if (!needed.forall(registered)) Stored.broken(Space)
    verified ++= registered
    names.foreach(name => spaces(name) = found.get(name).filter(profile => Policies(profile.policy)).map(_.space))
  }
  def space(profile: String): Option[String] = spaces(profile)

  /** The one read of `status` that is made before the reader's access is known: its key is the caller's, and an unused
    * id and a head the reader may not read must cost the same. Prefix: the whole key, one point. It reserves
    * [[SourceBytes]] and is charged them whether or not a row is stored. */
  def source(id: UUID): Option[StoredSource] =
    points(Src.name, Vector(Src.key(id)), reservation = Some(SourceBytes)).get(Src.key(id)).map(SrcRow.value)
      .filter(source => !source.tombstone && source.head > 0)

  def liveHeads(owners: Vector[String]): Vector[Head] = batches(owners)(SrcBy.prefix(_)).flatMap { batch =>
    census(SrcBy, batch.map(SrcBy.prefix(_)).toList, HeadFacts, isHead = true).map { row =>
      val key = Stored.parts(SrcBy, row.key)
      Head(Stored.text(SrcBy, key(0)), Stored.id(SrcBy, key(1)), row.columns.n1)
    }
  }

  private def checked(described: Vector[Head], canonical: Map[String, Row]): Vector[StoredSource] = described.map { head =>
    val source = canonical.get(Src.key(head.id)).map(SrcRow.value).getOrElse(Stored.broken(SrcBy))
    if (source.owner != head.owner || source.tombstone || source.head <= 0 || source.head != head.revision) Stored.broken(SrcBy)
    source
  }
  def sources(described: Vector[Head]): Vector[StoredSource] = checked(described, points(Src.name, described.map(head => Src.key(head.id))))

  def publications(sources: Vector[StoredSource]): Vector[(StoredSource, StoredGeneration)] = {
    val named = sources.flatMap(source => source.published.map(source -> _))
    val found = points(Gen.name, named.map((source, pin) => GenRow.key(source.id, pin.generation)))
    named.map { (source, pin) =>
      val generation = found.get(GenRow.key(source.id, pin.generation)).map(GenRow.value).getOrElse(Stored.broken(Gen))
      // Standing classifies the still-named publication; a retired one is refused on hydration (`indexed-view-retired`).
      if (generation.pointer != pin || generation.pieces < 0 || pin.revision <= 0 || pin.revision > source.head ||
          generation.version.exists(_ < 0)) Stored.broken(Gen)
      source -> generation
    }
  }

  def jobs(sources: Vector[StoredSource], profile: String): Map[UUID, HeadJob] = {
    val locators = points(JobKey.name, sources.map(source => JobKey.key(source.id, source.head, profile)))
    val located = sources.flatMap { source =>
      locators.get(JobKey.key(source.id, source.head, profile)).map(row => source -> Stored.id(JobKey, row.body))
    }
    val found = points(Job.name, located.map((_, id) => Job.key(id)))
    located.map { (source, id) =>
      val job = fields(Job, found.getOrElse(Job.key(id), broken(JobKey)).body)
      val retryEpoch = job.whole(Job, "retryEpoch")
      val indexingEpoch = job.whole(Job, "indexingEpoch")
      if (job.id(Job, "id") != id || job.id(Job, "source") != source.id || job.text(Job, "owner") != source.owner ||
          job.number(Job, "revision") != source.head || job.text(Job, "profile") != profile || retryEpoch < 0L || indexingEpoch < 0L) broken(Job)
      val state = JobState.parse(job.text(Job, "state")).getOrElse(broken(Job))
      source.id -> HeadJob(state, retryEpoch, indexingEpoch)
    }.toMap
  }
}

private[clickhouse] object ClickHouseStandingRows {
  val MaxHeads = 2048
  private val MaxWork = 16384
  private val MaxStatements = 160
  private val PhysicalRows = 131072L
  private val PhysicalBytes = 32L * 1024 * 1024
  private val PhysicalMemory = 64L * 1024 * 1024
  /** The cumulative reply allowance of one view's reads. A seam of the constructor so that a case reaches its edge with a small census. */
  val ReplyBytes = 16L * 1024 * 1024
  private val FrameBytes = 256L // JSON field names, quotes and numbers, plus a newline per row.
  /** The widest a `src` row can be as [[select]] measures it, `FrameBytes` plus `AnswerShare` times the bytes of key,
    * body, s1 and s2: the key is a UUID (36); the body holds, besides the owner, the digest of the source key (64),
    * three more UUIDs, three numbers of at most 10 digits and the names and flags between them, which is under 512;
    * the owner is at most `Keys.MaxText` characters (`ClickHouseStorage.firstPhase` refuses a user beyond it, so no
    * row of the store has one) and is in the body as JSON and in s1 as it is: a control character is six bytes in the
    * body and one in s1, any other at most three in each, so seven bytes a character at the most; s2 is empty. */
  val SourceBytes: Long = FrameBytes + ReadLimits.AnswerShare * (36L + 512L + 7L * Keys.MaxText)
  private val ParameterOverhead = 96L
  private val RequestBatchBytes = RequestLimits.server.lineBytes / 4L
  private val ScanRefusals = Set(158, 241, 307)
  private val Policies = IndexPolicy.values.iterator.map(_.toString).toSet
  private val Facts = "body AS payload, s1 AS first, s2 AS second, n1, n2"
  private val HeadFacts = "'' AS payload, '' AS first, '' AS second, n1, toInt64(0) AS n2"
  private val KeysOnly = "'' AS payload, '' AS first, '' AS second, toInt64(0) AS n1, toInt64(0) AS n2"
  private val Enabled = "JSONExtractRaw(body, 'enabled') AS payload, '' AS first, '' AS second, toInt64(0) AS n1, toInt64(0) AS n2"
  private val Preferences = "'' AS payload, s1 AS first, s2 AS second, n1, toInt64(0) AS n2"

  /** What a read asks of `control` but for its limit: its kind, its prefixes (a point read's keys, which it names in its predicate too) and its projection. */
  private final case class Shape(kind: String, prefixes: List[String], projection: String, point: Boolean)
  /** A read: what it asks, how many rows it may find, the refusal for more, and the reservation that it holds where it has one. */
  private final case class Branch(shape: Shape, limit: Int, over: String, reservation: Option[Long] = None)
  /** What the server answered of one read, before the fold's accounting: how many rows its lookahead found, what they are
    * measured, and them (none where its reply did not fit the room it was read for). */
  private final case class Reply(found: Long, width: Long, rows: Vector[Row], whole: Boolean)
  final case class Head(owner: String, id: UUID, revision: Long)
  final case class HeadJob(state: JobState, retryEpoch: Long, indexingEpoch: Long) {
    def pending: Boolean = retryEpoch == 0L && (state == JobState.Queued || state == JobState.Running)
  }

  private def refuse(reason: String, cause: Throwable = new IllegalStateException("embedding standing exceeds its read envelope")): Nothing =
    throw StorageFailure(StorageFailureClass.UnitTooLarge, Some(reason), cause)
}
