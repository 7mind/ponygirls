package chronicle.storage.clickhouse

import chronicle.{ArchiveStatus, Check, DomainError, EmbeddingProgress, EmbeddingStanding, IndexProfile}
import java.util.UUID
import ponygirls.clickhouse.{ReadView, SnapshotTable}

/** Dark assembly over the authoritative archive. Neither construction nor reads bind a search door. */
private[clickhouse] final class ClickHouseEmbeddingStanding(storage: ClickHouseStorage, deployment: IndexProfile,
    replyBytes: Long = ClickHouseStandingRows.ReplyBytes) extends EmbeddingStanding {
  import ClickHouseEmbeddingStanding.*
  import EmbeddingStanding.*

  /** Borrow the caller's single snapshot. Consume within its callback; the caller owns the fresh indexing
    * fence before delivering a visible result and does not reopen a view in order to count. */
  def on(view: ReadView): EmbeddingStanding = new EmbeddingStanding {
    private def rows = new ClickHouseStandingRows(view, storage.indexingPolicy, replyBytes)

    def visible(reader: String): Visible = {
      val native = rows
      Check(Keys.fits(reader) && native.enabled(Vector(reader)).nonEmpty, "unauthorized", "owner disabled")
      native.groupsAndPreference(reader)
      val tally = new Tally
      val owners = reader +: native.enabled(native.peers(reader))
      walk(native, owners, visible = true, rebuilding = false) { (standing, _) =>
        standing match {
          case Some(value) => tally.add(value, 0L)
          case None => tally.unknown = true
        }
        false
      }
      Visible(tally.unknown, tally.sessions)
    }

    def archive: Archive = {
      val native = rows
      val tally = new Tally
      walk(native, native.archiveOwners, visible = false, rebuilding = false) { (standing, pieces) =>
        standing.foreach(tally.add(_, pieces))
        false
      }
      Archive(tally.sessions, tally.pieces)
    }

    def rebuilding: Boolean = {
      val native = rows
      walk(native, native.archiveOwners, visible = false, rebuilding = true)((standing, _) => standing.contains(Class.Pending))
    }

    def status(reader: String, session: UUID): ArchiveStatus = {
      val native = rows
      if (!Keys.fits(reader)) noSession()
      // An absent head and a head the reader may not read take the same reads in the same order up to the answer,
      // and the source read is bounded and charged by a fixed reservation, whatever it returns, so that neither
      // the result nor the refusal and its type tells them apart: the owner is compared only after the census of peers.
      val found = native.source(session)
      if (native.enabled(Vector(reader)).isEmpty) noSession()
      val peers = if (found.exists(_.owner == reader)) Vector.empty else native.enabled(native.peers(reader))
      val source = found.filter(head => head.owner == reader || peers.contains(head.owner)).getOrElse(noSession())
      val job = native.targets(Vector(source.owner)).get(source.owner).flatMap(profile => native.jobs(Vector(source), profile).get(session))
      val preference = native.indexing(Vector(source.owner))(source.owner)
      effective(job.map(value => value.state -> value.indexingEpoch), preference.allowed, preference.epoch)
    }
  }

  def visible(reader: String): Visible = storage.indexed(view => on(view).visible(reader) -> Epochs.indexing(view))
  def archive: Archive = storage.reading(view => on(view).archive)
  def rebuilding: Boolean = storage.reading(view => on(view).rebuilding)
  def status(reader: String, session: UUID): ArchiveStatus = storage.reading(view => on(view).status(reader, session))

  private def walk(rows: ClickHouseStandingRows, enabled: Vector[String], visible: Boolean, rebuilding: Boolean)
      (visit: (Option[Class], Long) => Boolean): Boolean = {
    val preferences = rows.indexing(enabled)
    val consenting = enabled.filter(preferences(_).allowed)
    if (visible) rows.targetsAndHeads(consenting)
    val targets = rows.targets(consenting)
    val owners = if (rebuilding) consenting.filter(owner => targets.get(owner).contains(deployment.profile)) else consenting
    val heads = rows.liveHeads(owners)
    val unknownTargets = if (!visible) false else {
      val withHeads = heads.map(_.owner).distinct
      rows.loadSpaces(withHeads.flatMap(targets.get), heads.take(SnapshotTable.MaxPrefixes))
      withHeads.exists(owner => targets.get(owner).flatMap(rows.space).isEmpty)
    }
    if (unknownTargets) visit(None, 0L)
    heads.grouped(SnapshotTable.MaxPrefixes).exists { batch =>
      val publications = rows.publications(rows.sources(batch))
      rows.loadSpaces(publications.map(_._2.profile), Vector.empty)
      val eligible = publications.collect { case (source, generation) if generation.revision == source.head &&
          targets.get(source.owner).contains(deployment.profile) && rows.space(generation.profile).exists(_ != deployment.embedding.id) => source }
      val jobs = rows.jobs(eligible, deployment.profile)
      publications.exists { (source, generation) =>
        val standing = rows.space(generation.profile).map { space =>
          if (space == deployment.embedding.id) Class.Embedded
          else if (jobs.get(source.id).exists(_.pending)) Class.Pending
          else Class.Waiting
        }
        visit(standing, generation.pieces.toLong)
      }
    }
  }
}

private[clickhouse] object ClickHouseEmbeddingStanding {
  private def noSession(): Nothing = throw DomainError("not-found", "session not found")
  private enum Class { case Embedded, Pending, Waiting }
  private final class Tally {
    var unknown = false
    private val counts = new Array[Long](Class.values.length)
    private val weights = new Array[Long](Class.values.length)
    def add(standing: Class, weight: Long): Unit = {
      counts(standing.ordinal) += 1L
      weights(standing.ordinal) += weight
    }
    private def progress(values: Array[Long]): EmbeddingProgress =
      EmbeddingProgress(values(Class.Embedded.ordinal), values(Class.Pending.ordinal), values(Class.Waiting.ordinal))
    def sessions: EmbeddingProgress = progress(counts)
    def pieces: EmbeddingProgress = progress(weights)
  }
}
