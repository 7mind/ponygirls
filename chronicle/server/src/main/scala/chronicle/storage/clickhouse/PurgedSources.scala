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
        view.delete(Src.name, key)
        view.delete(SrcBy.name, SrcBy.key(owner, id))
        view.put(Row(Tombstone.name, Tombstone.key(id), owner, Columns.empty))
        view.put(Row(PurgeQ.name, PurgeQ.key(id), owner, Columns.empty))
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
private[clickhouse] final class PurgedSources(limits: StorageLimits, run: (WriteView => Boolean) => Boolean) {
  import ChronicleKinds.*

  private val bound = math.min(limits.maintenanceRows, limits.unitRows - 1)
  private val deleteBytes = limits.unitBytes - Measure.HeaderBytes

  def complete(): IO[Unit] = IO.blocking(run(step)).iterateWhile(identity).void

  private def step(view: WriteView): Boolean = view.range(PurgeQ.page()(None, 1)).headOption.exists { marker =>
    val source = Stored.id(PurgeQ, marker.key)
    val owner = marker.body
    val erased = eraseSource(view, owner, source) ||
      first(view, Gen, Gen.prefix(source), "key, JSONExtractString(body, 'lineage') AS lineage")(row => row.text("key") -> row.text("lineage")).exists { (key, lineage) =>
        eraseGeneration(view, Stored.id(Gen, lineage), Stored.id(Gen, Stored.parts(Gen, key)(1))) || delete(view, Gen, key)
      } || first(view, JobSrc, JobSrc.prefix(source), "key")(_.text("key")).exists { key =>
        eraseJob(view, owner, Stored.id(JobSrc, Stored.parts(JobSrc, key)(1))) || delete(view, JobSrc, key)
      } || view.range(Retire.page(source)(None, 1)).headOption.exists { row =>
        val entry = RetireRow.value(row)
        (if (entry.what == RetireRow.Staged) eraseGeneration(view, entry.lineage, entry.id) else eraseLineage(view, entry.lineage)) ||
          delete(view, Retire, row.key)
      }
    if (!erased) delete(view, PurgeQ, marker.key)
    true
  }

  // Additional source-owned file kinds go here, before the queue entry can be retired.
  private def eraseSource(view: WriteView, owner: String, source: UUID): Boolean = {
    val firstRevision = RevRow.key(source, 1)
    view.get(Rev.name, firstRevision).map(RevRow.value).exists { revision =>
      val producer = ProducerRow.digest(revision.request.source.producerSessionId)
      // Keep the first revision until its producer index entry is gone: it supplies that entry's key.
      remove(view, Producer, Producer.key(owner, producer, source), 1) || delete(view, Rev, firstRevision)
    } || remove(view, Pub, Pub.key(owner, source), 1) || remove(view, PubTag, PubTag.key(owner, source), 1) ||
      List(Rev, Seg, JobKey, CkHash).exists(kind => remove(view, kind, kind.prefix(source), if (kind == JobKey || kind == CkHash) 1 else bound))
  }

  private def eraseJob(view: WriteView, owner: String, job: UUID): Boolean =
    first(view, SGen, SGen.prefix(job), "key, JSONExtractString(body, 'lineage') AS lineage, JSONExtractString(body, 'generation') AS generation") { row =>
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

  private def first[A](view: ReadView, kind: Kind, prefix: String, projected: String)(decode: Record => A): Option[A] =
    view.select(SnapshotQuery(s"SELECT $projected FROM erasing ORDER BY key ASC LIMIT 1",
      List(SnapshotTable("erasing", kind.name, prefix)), Nil))(decode).headOption

  // Select just keys: a revision or a staging cursor's body is not needed to delete its row.
  private def remove(view: WriteView, kind: Kind, prefix: String, limit: Int): Boolean = {
    val rows = view.select(SnapshotQuery("SELECT key FROM erasing ORDER BY key ASC LIMIT {limit:UInt64}",
      List(SnapshotTable("erasing", kind.name, prefix)), List("limit" -> Parameter.Whole(math.min(bound, limit).toLong))))(_.text("key"))
    emit(view, kind, rows)
  }
}
