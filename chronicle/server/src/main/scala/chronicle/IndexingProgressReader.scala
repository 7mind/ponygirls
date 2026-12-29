package chronicle

import io.circe.Json
import java.sql.Connection

/** Read-only aggregate summary for the Chronicle Indexing Progress UX (`GET /api/indexing/v1/progress`):
  * per-owner session status (indexed / older profile / awaiting / errored), annotation progress with
  * windows-per-session distribution and per-generation annotator provenance, active annotation lanes,
  * embedding piece readiness, and grouped failure counts. */
private[chronicle] object IndexingProgressReader {
  private val WindowBucketLabels = Vector("1", "2–3", "4–7", "8–15", "16–31", "32+")

  private def bucketIndex(windows: Int): Int =
    if (windows <= 1) 0
    else if (windows <= 3) 1
    else if (windows <= 7) 2
    else if (windows <= 15) 3
    else if (windows <= 31) 4
    else 5

  def read(db: Database, config: Config, owner: String): Json = db.transaction { c =>
    val targetProfile = Sql.one(c, "SELECT profile FROM ch_owner_targets WHERE owner=?", owner)(_.getString(1)).getOrElse(IndexProfileCatalog.current(config).preferred.profile)

    // 1. Live session publication & head-job status
    val (totalLive, indexedCurrent, olderProfile, queued, running, failed, orphaned) = Sql.one(
      c,
      """SELECT
        |  count(*)::bigint AS total_live,
        |  count(*) FILTER (WHERE g.id IS NOT NULL AND g.revision = s.revision AND g.profile = ?)::bigint AS indexed_current,
        |  count(*) FILTER (WHERE g.id IS NOT NULL AND NOT (g.revision = s.revision AND g.profile = ?))::bigint AS older_profile,
        |  count(*) FILTER (WHERE j.state = 'Queued')::bigint AS queued,
        |  count(*) FILTER (WHERE j.state = 'Running')::bigint AS running,
        |  count(*) FILTER (WHERE j.state = 'Failed')::bigint AS failed,
        |  count(*) FILTER (WHERE j.id IS NULL AND NOT (g.id IS NOT NULL AND g.revision = s.revision AND g.profile = ?))::bigint AS orphaned
        |FROM ch_sources s
        |LEFT JOIN ch_generations g ON g.id = s.published
        |LEFT JOIN ch_jobs j ON j.session_id = s.id AND j.revision = s.revision AND j.profile = ?
        |WHERE s.owner = ? AND NOT s.tombstone""".stripMargin,
      targetProfile, targetProfile, targetProfile, targetProfile, owner,
    )(r => (r.getLong(1), r.getLong(2), r.getLong(3), r.getLong(4), r.getLong(5), r.getLong(6), r.getLong(7)))
      .getOrElse((0L, 0L, 0L, 0L, 0L, 0L, 0L))

    // 2. Per-generation annotator provenance among published current-profile sessions
    val provenance = Sql.rows(
      c,
      """SELECT coalesce(g.annotator_model, ?) AS model, count(*)::bigint AS n
        |FROM ch_sources s
        |JOIN ch_generations g ON g.id = s.published
        |WHERE s.owner = ? AND NOT s.tombstone AND g.profile = ?
        |GROUP BY coalesce(g.annotator_model, ?)
        |ORDER BY n DESC, model ASC""".stripMargin,
      config.annotation.model, owner, targetProfile, config.annotation.model,
    )(r => Json.obj("model" -> Json.fromString(r.getString(1)), "count" -> Json.fromLong(r.getLong(2))))

    // 3. Windows-per-session distribution (for head jobs with known total_windows)
    val doneCounts = Array.fill(WindowBucketLabels.size)(0L)
    val queuedCounts = Array.fill(WindowBucketLabels.size)(0L)
    var knownCompleted = 0L
    var knownTotal = 0L
    val windowRows = Sql.rows(
      c,
      """SELECT j.state, j.completed_windows, j.total_windows
        |FROM ch_sources s
        |JOIN ch_jobs j ON j.session_id = s.id AND j.revision = s.revision AND j.profile = ?
        |WHERE s.owner = ? AND NOT s.tombstone AND j.total_windows IS NOT NULL AND j.total_windows > 0""".stripMargin,
      targetProfile, owner,
    )(r => (r.getString(1), r.getInt(2), r.getInt(3)))
    windowRows.foreach { case (st, comp, tot) =>
      val idx = bucketIndex(tot)
      if (st == "Complete") doneCounts(idx) += 1L
      else if (st == "Queued" || st == "Running") queuedCounts(idx) += 1L
      knownCompleted += comp.toLong
      knownTotal += tot.toLong
    }
    val buckets = WindowBucketLabels.indices.map { i =>
      Json.obj(
        "label" -> Json.fromString(WindowBucketLabels(i)),
        "done" -> Json.fromLong(doneCounts(i)),
        "queued" -> Json.fromLong(queuedCounts(i)),
      )
    }

    // 4. Active running annotation/indexing jobs
    val activeJobs = Sql.rows(
      c,
      """SELECT j.id::text, coalesce(ri.metadata->>'project', ''), j.completed_windows, j.total_windows, coalesce(j.bulk, false)
        |FROM ch_sources s
        |JOIN ch_jobs j ON j.session_id = s.id AND j.revision = s.revision AND j.profile = ?
        |LEFT JOIN ch_revision_info ri ON ri.session_id = s.id AND ri.revision = s.revision
        |WHERE s.owner = ? AND NOT s.tombstone AND j.state = 'Running'
        |ORDER BY j.waiting_since NULLS LAST, j.id
        |LIMIT 16""".stripMargin,
      targetProfile, owner,
    )(r => Json.obj(
      "jobId" -> Json.fromString(r.getString(1)),
      "project" -> Json.fromString(r.getString(2)),
      "completedWindows" -> Json.fromInt(r.getInt(3)),
      "totalWindows" -> Option(r.getObject(4)).map(_ => Json.fromInt(r.getInt(4))).getOrElse(Json.Null),
      "bulk" -> Json.fromBoolean(r.getBoolean(5)),
    ))

    // 5. Embedding piece counts for this owner's published generations
    val (embeddedPieces, pendingPieces) = Sql.one(
      c,
      """SELECT
        |  coalesce(sum(g.passage_count) FILTER (WHERE g.profile = ?), 0)::bigint AS embedded_pieces,
        |  coalesce(sum(g.passage_count) FILTER (WHERE g.profile <> ?), 0)::bigint AS pending_pieces
        |FROM ch_sources s
        |JOIN ch_generations g ON g.id = s.published
        |WHERE s.owner = ? AND NOT s.tombstone""".stripMargin,
      targetProfile, targetProfile, owner,
    )(r => (r.getLong(1), r.getLong(2))).getOrElse((0L, 0L))

    // 5b. Tagging coverage among this owner's published current-profile passages
    val (totalPassages, taggedPassages, totalTags) = Sql.one(
      c,
      """SELECT
        |  count(*)::bigint AS total_passages,
        |  count(*) FILTER (WHERE jsonb_array_length(coalesce(pp.value->'tags', '[]'::jsonb)) > 0)::bigint AS tagged_passages,
        |  coalesce(sum(jsonb_array_length(coalesce(pp.value->'tags', '[]'::jsonb))), 0)::bigint AS total_tags
        |FROM ch_sources s
        |JOIN ch_generations g ON g.id = s.published AND g.profile = ?
        |JOIN ch_problem_passages pp ON pp.generation = g.id
        |WHERE s.owner = ? AND NOT s.tombstone""".stripMargin,
      targetProfile, owner,
    )(r => (r.getLong(1), r.getLong(2), r.getLong(3))).getOrElse((0L, 0L, 0L))

    // 6. Grouped head-job failures
    val failures = Sql.rows(
      c,
      """SELECT coalesce(j.failure_stage, 'Unknown'), coalesce(j.error, 'unknown'), count(*)::bigint AS n
        |FROM ch_sources s
        |JOIN ch_jobs j ON j.session_id = s.id AND j.revision = s.revision AND j.profile = ?
        |WHERE s.owner = ? AND NOT s.tombstone AND j.state = 'Failed'
        |GROUP BY coalesce(j.failure_stage, 'Unknown'), coalesce(j.error, 'unknown')
        |ORDER BY n DESC""".stripMargin,
      targetProfile, owner,
    )(r => Json.obj(
      "stage" -> Json.fromString(r.getString(1)),
      "error" -> Json.fromString(r.getString(2)),
      "count" -> Json.fromLong(r.getLong(3)),
    ))

    val ann = config.annotation
    val profileIdentity = s"${ann.model} (${targetProfile.take(16)})"
    Json.obj(
      "owner" -> Json.fromString(owner),
      "sessions" -> Json.obj(
        "total" -> Json.fromLong(totalLive),
        "indexedCurrent" -> Json.fromLong(indexedCurrent),
        "olderProfile" -> Json.fromLong(olderProfile),
        "awaiting" -> Json.fromLong(queued + running),
        "queued" -> Json.fromLong(queued),
        "running" -> Json.fromLong(running),
        "failed" -> Json.fromLong(failed),
        "orphaned" -> Json.fromLong(orphaned),
      ),
      "annotation" -> Json.obj(
        "servingModel" -> Json.fromString(ann.effectiveModel),
        "servingRevision" -> Json.fromString(ann.effectiveRevision),
        "servingPolicy" -> Json.fromString(ann.effectivePolicy),
        "profileIdentity" -> Json.fromString(profileIdentity),
        "slots" -> Json.fromInt(config.indexing.annotationSessions),
        "claimOrder" -> Json.fromString(config.indexing.claimOrder.toString.toLowerCase),
        "bulkLanes" -> Json.fromInt(config.indexing.bulkLanes),
        "largeLanes" -> Json.fromInt(config.indexing.largeLanes),
        "provenance" -> Json.arr(provenance*),
        "windowBuckets" -> Json.arr(buckets*),
        "knownWindowsCompleted" -> Json.fromLong(knownCompleted),
        "knownWindowsTotal" -> Json.fromLong(knownTotal),
        "activeJobs" -> Json.arr(activeJobs*),
      ),
      "tagging" -> Json.obj(
        "totalPassages" -> Json.fromLong(totalPassages),
        "taggedPassages" -> Json.fromLong(taggedPassages),
        "totalTags" -> Json.fromLong(totalTags),
      ),
      "embedding" -> Json.obj(
        "model" -> Json.fromString(config.embedding.model),
        "revision" -> Json.fromString(config.embedding.revision),
        "embeddedPieces" -> Json.fromLong(embeddedPieces),
        "pendingPieces" -> Json.fromLong(pendingPieces),
        "waitingSessions" -> Json.fromLong(queued + running),
      ),
      "failures" -> Json.arr(failures*),
    )
  }
}
