package chronicle.storage.mongodb

import chronicle.{ArchiveProjection, Check, HeadDualWrite, SessionProjection, StorageFailure, StorageFailureClass}
import chronicle.api.{ContentView, SessionInfo}
import java.time.Instant
import ponygirls.mongodb.WriteUnit
import ponygirls.retrieval.*
import ponygirls.retrieval.lexical.LexicalRule

private[mongodb] object MongoHeadDualWrite {
  private val authority = ManifestAuthority("chronicle-head-ingest", None)
  private val switches = MongoSearchUnits.Switches(pieces = 0, heads = 1)

  /** The caller decided the actual naming branch (not a replay) and holds its archive authority.
    * Extent plans must write before the install, both on this writer. Admission of the native plan
    * is separate from the retrieval adapter's charges, which include the sole switch reservation. */
  def naming[A](storage: StorageUnits, w: WriteUnit, revision: StoredRevision, owner: String)(native: => (Long, Long))(write: => A): A =
    storage.namingSearchUnits match {
      case None => write
      case Some(search) => HeadDualWrite.boundary {
        try search.jointOn(w, switches) { (scope, _, heads) =>
          val (documents, entries) = native
          scope.mutate(w.admit(documents, entries))
          val answer = write
          val request = Revisions.request(revision.envelope)
          val number = revision.revision
          val info = SessionInfo(ContentView(number, None), revision.source, owner, number, None, request.metadata, request.source, request.completion, request.redacted)
          val time = revision.last.map(Instant.parse).orElse(ArchiveProjection.latest(info.metadata, Iterator.empty))
          install(heads, SessionProjection.liveHead(info, time), request.requestId.toString)
          answer
        } catch {
          case refused: RetrievalError if refused.reason.contains(UnavailableReason.CapacityExceeded) =>
            throw StorageFailure(StorageFailureClass.UnitTooLarge, Some(UnitBounds.State), refused)
        }
      }

    }

  private[mongodb] def install(heads: RetrievalUnit, head: SourceProjection, request: String): Unit = {
    val held = heads.incarnation(head.id)
    val life = if (held.live) held else heads.createIncarnation(head.id, held)(true)
    val expected = heads.manifestHead(head.id)
    val attrs = head.attributes
    val header = ManifestDescription(Vector.empty, head.audience, head.eligible, head.archived, head.expiresAt)
    val description = heads.beginDescription(DescriptionSpec(head.id, life, DescriptionTarget.Install(head.version, expected, head.owners),
      request, header, attrs.size))
    if (attrs.nonEmpty) Check(heads.appendDescription(description, 0, attrs) == attrs.size, "internal", "incomplete head description")
    val chunks = head.chunks.toVector
    val progress = chunks.foldLeft(StageProgress.Empty)((p, c) => StageProgress.append(p, c, None))
    val token = heads.beginStage(StageSpec(head.id, life, head.version, expected, authority, LexicalRule.id, ManifestMode.WordsOnly,
      chunks.size, description, head.owners, head.admissionOwner, None, progress.digest, None))(Some(authority))
    Check(heads.stagePart(token, StagePart.Chunks(0, chunks, Vector.fill(chunks.size)(None)))(Some(authority)) == progress,
      "internal", "incomplete head part")
    // Nonterminal verification consumes a nonempty piece or pair page; the cursor is NOT a piece count.
    var seal = SealProgress(0, false)
    var remaining = chunks.size + attrs.size + 1
    while (!seal.sealedVersion) {
      Check(remaining > 0, "internal", "too many head verification steps")
      val next = heads.sealStage(token, progress, seal.checked)(Some(authority))
      Check(next.sealedVersion || next.checked > seal.checked, "internal", "head verification did not advance")
      seal = next
      remaining -= 1
    }
    heads.installStage(token)(Some(authority))
    ()
  }
}
