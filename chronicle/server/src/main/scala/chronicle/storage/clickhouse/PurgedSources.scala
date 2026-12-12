package chronicle.storage.clickhouse

import cats.effect.IO
import chronicle.{StorageFailure, StorageFailureClass}
import java.util.UUID
import ponygirls.clickhouse.{Columns, Parameter, ReadView, Record, Row, SnapshotQuery, SnapshotTable, WriteView}

private[clickhouse] object PurgedSources {
  import ChronicleKinds.*

  /** Only the two live admission rows are removed here. The permanent tombstone is separate from the work queue,
    * and Source/Receipt stay so that ingest can still decide a replay before it checks liveness. */
  def mark(view: AccountWrites, owner: String, id: UUID): Boolean = {
    val key = Src.key(id)
    view.get(Src.name, key).map(SrcRow.value) match {
      case Some(source) if source.owner == owner => view.required {
        val security = Epochs.security(view)
        ClickHouseUploadMaintenance.abortForPurge(view, owner, source.key, id)
        view.delete(Src.name, key)
        view.delete(SrcBy.name, SrcBy.key(owner, id))
        view.put(Row(Tombstone.name, Tombstone.key(id), owner, Columns.empty))
        // Private attempts can predate the committed source id. Keep their lookup key past erasure of the head.
        view.put(Row(PurgeQ.name, PurgeQ.key(id), owner, Columns.empty.copy(s1 = source.key)))
        Epochs.secure(view, security, 1)
        true
      }
      case Some(_) => false
      case None => view.get(Tombstone.name, Tombstone.key(id)).exists(_.body == owner)
    }
  }
}

/** Erasure deletes control rows, not their versions or the staged bytes. Each step is its own unit; the rows
  * that name a job, generation or retirement stay as cursors until its children are gone. The first unfinished
  * source is rediscovered on every step, so an interruption or an unknown outcome needs no in-memory state. */
private[clickhouse] final class PurgedSources(limits: StorageLimits, run: (WriteView => Boolean) => Boolean, files: Option[() => ClickHouseFileRecovery]) {
  import ChronicleKinds.*

  private val bound = math.min(limits.maintenanceRows, limits.unitRows - 1)
  private val deleteBytes = limits.unitBytes - Measure.HeaderBytes

  def complete(): IO[Unit] = IO.blocking {
    run(step) && files.forall(_().continuePurge())
  }.iterateWhile(identity).void

  private def step(view: WriteView): Boolean = first(view, PurgeQ, "", "body" -> "body")(row => row.text("key") -> row.text("body")).exists { (marker, owner) =>
    val source = Stored.id(PurgeQ, marker)
    RetirementCleanup.purgeStep(view, owner, source) || eraseRemaining(view, marker, owner, source)
  }

  private def eraseRemaining(view: WriteView, marker: String, owner: String, source: UUID): Boolean = {
    val erased = eraseSource(view, owner, source) ||
      first(view, Gen, Gen.prefix(source), "lineage" -> "JSONExtractString(body, 'lineage')")(row => row.text("key") -> row.text("lineage")).exists { (key, lineage) =>
        eraseGeneration(view, Stored.id(Gen, lineage), Stored.id(Gen, Stored.parts(Gen, key)(1))) || delete(view, Gen, key)
      } || first(view, JobSrc, JobSrc.prefix(source))(_.text("key")).exists { key =>
        eraseJob(view, owner, Stored.id(JobSrc, Stored.parts(JobSrc, key)(1))) || delete(view, JobSrc, key)
      } || first(view, Retire, Retire.prefix(source), "body" -> "body")(row => Row(Retire.name, row.text("key"), row.text("body"), Columns.empty)).exists { row =>
        val entry = RetireRow.value(row)
        (if (entry.what == RetireRow.Staged) eraseGeneration(view, entry.lineage, entry.id) else eraseLineage(view, entry.lineage)) ||
          delete(view, Retire, row.key)
      }
    if (!erased && !remove(view, Continue, Continue.prefix(source), bound)) delete(view, PurgeQ, marker)
    true
  }

  // Additional source-owned file kinds go here, before the queue entry can be retired.
  private def eraseSource(view: WriteView, owner: String, source: UUID): Boolean = {
    if (ClickHouseUploadMaintenance.eraseSource(view, owner, source)) return true
    val firstRevision = RevRow.key(source, 1)
    // Keep the first revision until its producer index entry is gone, projecting only the digest that keys it.
    val digest = "ifNull(lower(hex(SHA256(JSONExtract(body, 'envelope', 'source', 'producerSessionId', 'Nullable(String)')))), '')"
    first(view, Rev, firstRevision, "producer" -> digest)(_.text("producer")).exists { producer =>
      if (producer.isEmpty) Stored.broken(Rev)
      remove(view, Producer, Producer.key(owner, producer, source), 1) || delete(view, Rev, firstRevision)
    } || remove(view, Pub, Pub.key(owner, source), 1) || remove(view, PubTag, PubTag.key(owner, source), 1) ||
      List(Rev, RawSpan, Seg, JobKey, CkHash).exists(kind => remove(view, kind, kind.prefix(source), if (kind == JobKey || kind == CkHash) 1 else bound)) ||
      (files.nonEmpty && (remove(view, FileSpan, FileSpan.prefix(source), bound) || ClickHouseFileRecovery.waiting(view, source)))
  }

  private def eraseJob(view: WriteView, owner: String, job: UUID): Boolean =
    first(view, SGen, SGen.prefix(job), "lineage" -> "JSONExtractString(body, 'lineage')", "generation" -> "JSONExtractString(body, 'generation')") { row =>
      (row.text("key"), Stored.id(SGen, row.text("lineage")), Stored.id(SGen, row.text("generation")))
    }.exists { (key, lineage, generation) =>
      eraseGeneration(view, lineage, generation) || delete(view, SGen, key)
    } || List(Ckpt, CkRef, Att, Partial).exists(kind => remove(view, kind, kind.prefix(job), bound)) ||
      List(JobQ -> JobQ.key(job), JobBy -> JobBy.key(owner, job), Job -> Job.key(job)).exists { (kind, key) =>
        remove(view, kind, key, 1)
      }

  private def eraseGeneration(view: WriteView, lineage: UUID, id: UUID): Boolean =
    Points.kinds.exists(kind => remove(view, Batch, BatchRow.of(lineage, kind, id), bound)) ||
      remove(view, GCount, GCount.prefix(id), bound) || (id == lineage && eraseLineage(view, lineage))

  // A staged version owns its origin's parts, not the lineage it requested for its parent.
  private def eraseLineage(view: WriteView, lineage: UUID): Boolean =
    List(LSeg, LVer, LTag).exists(kind => remove(view, kind, kind.prefix(lineage), bound))

  private def delete(view: WriteView, kind: Kind, key: String): Boolean = emit(view, kind, Vector(key))

  private def emit(view: WriteView, kind: Kind, keys: Vector[String]): Boolean = {
    var room = deleteBytes
    val fitting = keys.takeWhile { key =>
      room -= Measure.deletion(kind.name, key)
      room >= 0
    }
    if (keys.nonEmpty && fitting.isEmpty) throw StorageFailure(StorageFailureClass.UnitTooLarge, Some("purge-delete"),
      new IllegalArgumentException(s"the engine's block cannot hold a commit header and one ${kind.name} deletion"))
    fitting.foreach(key => view.delete(kind.name, key))
    fitting.nonEmpty
  }

  private def first[A](view: ReadView, kind: Kind, prefix: String, fields: (String, String)*)(decode: Record => A): Option[A] =
    page(view, kind, prefix, 1, fields)(decode).headOption

  // Select just keys: a revision or a staging cursor's body is not needed to delete its row.
  private def remove(view: WriteView, kind: Kind, prefix: String, limit: Int): Boolean =
    emit(view, kind, page(view, kind, prefix, math.min(bound, limit), Nil)(_.text("key")))

  /** A key-ordered prefix measured in the answer's own format, including escapes, field names and newlines.
    * An empty key (not a stored key) stands for a first row that cannot be answered at all, not an empty range. */
  private def page[A](view: ReadView, kind: Kind, prefix: String, limit: Int, fields: Seq[(String, String)])(decode: Record => A): Vector[A] = {
    val columns = "key" +: fields.map(_._1)
    val selected = ("key" +: fields.map((name, expression) => s"$expression AS $name")).mkString(", ")
    val names = columns.mkString(", ")
    val fits = "total_bytes <= {bytes:UInt64}"
    val answered = columns.map(name => s"if($fits, candidate.$name, '') AS $name").mkString(", ")
    val size = s"length(formatRow('JSONEachRow', $names))"
    val ordered = s"SELECT $selected FROM erasing ORDER BY key ASC LIMIT {limit:UInt64}"
    val measured = if (limit == 1) s"SELECT $names, $size AS total_bytes, 1 AS place FROM ($ordered)"
    else s"SELECT $names, sum($size) OVER seen AS total_bytes, row_number() OVER seen AS place FROM ($ordered) " +
      "WINDOW seen AS (ORDER BY key ASC ROWS BETWEEN UNBOUNDED PRECEDING AND CURRENT ROW)"
    view.select(SnapshotQuery(s"SELECT $answered FROM ($measured) AS candidate WHERE $fits OR place = 1 ORDER BY candidate.key ASC",
      List(SnapshotTable("erasing", kind.name, prefix)), List("limit" -> Parameter.Whole(limit.toLong), "bytes" -> Parameter.Whole(limits.answerBytes)))) { row =>
      if (row.text("key").isEmpty) throw StorageFailure(StorageFailureClass.Fault, Some("purge-answer"),
        new IllegalArgumentException(s"the engine's ${limits.answerBytes}-byte answer bound cannot hold one ${kind.name} purge cursor or key"))
      decode(row)
    }
  }
}
