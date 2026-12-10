package chronicle

import chronicle.api.{ContentView,IngestRequest,SessionInfo}
import java.time.Instant
import java.util.UUID
import ponygirls.retrieval.*
import ponygirls.retrieval.lexical.LexicalRule

/** Install only the head values of the revision the caller has just switched, under its authority lock.
  * The incarnation and CAS come from the index, not from the previous Chronicle revision (it may predate dual writes). */
private[chronicle] object HeadDualWrite {
  private val authority=ManifestAuthority("chronicle-head-ingest",None)

  def install(heads: RetrievalUnit,owner: String,id: UUID,revision: Int,request: IngestRequest,lastTimestamp: Option[Instant]): Unit = {
    val info=SessionInfo(ContentView(revision,None),id,owner,revision,None,request.metadata,request.source,request.completion,request.redacted)
    val head=SessionProjection.liveHead(info,lastTimestamp)
    // The enabled owner and the live revision were checked by the caller and remain locked until the joint exit.
    val held=heads.incarnation(head.id)
    val live=if(held.live) held else heads.createIncarnation(head.id,held)(true)
    val expected=heads.manifestHead(head.id)
    val header=ManifestDescription(Vector.empty,head.audience,head.eligible,head.archived,head.expiresAt)
    val description=heads.beginDescription(DescriptionSpec(head.id,live,DescriptionTarget.Install(head.version,expected,head.owners),
      request.requestId.toString,header,head.attributes.size))
    val pairs=heads.appendDescription(description,0,head.attributes)
    Check(pairs==head.attributes.size,"internal","incomplete head description")
    val chunks=head.chunks.toVector
    val progress=chunks.foldLeft(StageProgress.Empty)((held,chunk) => StageProgress.append(held,chunk,None))
    val token=heads.beginStage(StageSpec(head.id,live,head.version,expected,authority,LexicalRule.id,ManifestMode.WordsOnly,chunks.size,
      description,head.owners,head.admissionOwner,None,progress.digest,None))(Some(authority))
    Check(heads.stagePart(token,StagePart.Chunks(0,chunks,Vector.fill(chunks.size)(None)))(Some(authority))==progress,
      "internal","incomplete head part")
    Check(heads.sealStage(token,progress,0)(Some(authority)).sealedVersion,"internal","head part was not sealed")
    heads.installStage(token)(Some(authority))
    ()
  }

  // Translate only at the unit boundary: a retrieval refusal must leave the entire legacy write undone too.
  def boundary[A](work: => A): A = try work catch {
    case error: RetrievalError =>
      val kind=if(error.code=="unavailable") StorageFailureClass.Unavailable else StorageFailureClass.Fault
      throw StorageFailure(kind,None,error)
  }
}
