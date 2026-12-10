package chronicle.storage.memory

import chronicle.*
import java.util.UUID

private[memory] final class MemoryEmbeddingStanding(state: MemoryArchive) extends EmbeddingStanding {
  import EmbeddingStanding.*
  import MemoryEmbeddingStanding.*

  def visible(reader: String): Visible = {
    val (observed,result)=state.readEmbeddingStanding(Selection.Visible(reader)) { rows =>
      val epoch=state.indexing()
      var unknown=false
      val sessions=new Counts
      rows.foreach { row =>
        unknown ||= !row.knownTarget || row.publication.exists(_.space.isEmpty)
        row.standing.foreach((standing,_) => sessions.add(standing,1L))
      }
      (epoch,Visible(unknown,sessions.result))
    }
    state.requireIndexing(observed)
    result
  }
  def archive: Archive = state.readEmbeddingStanding(Selection.Archive) { rows =>
    val sessions=new Counts
    val pieces=new Counts
    rows.foreach { row => row.standing.foreach { (standing,publication) =>
      sessions.add(standing,1L)
      pieces.add(standing,publication.pieces())
    }}
    Archive(sessions.result,pieces.result)
  }
  def rebuilding: Boolean = state.readEmbeddingStanding(Selection.Archive)(_.exists(_.standing.exists(_._1==Class.Pending)))
  def status(reader: String,session: UUID): ArchiveStatus = state.readEmbeddingStanding(Selection.Head(reader,session)) { rows =>
    if(!rows.hasNext) throw DomainError("not-found","session not found")
    rows.next().status
  }
}

private[memory] object MemoryEmbeddingStanding {
  enum Selection {
    case Visible(reader: String)
    case Archive
    case Head(reader: String,session: UUID)
  }
  enum Class { case Embedded, Pending, Waiting }
  final case class Published(space: Option[String],atHead: Boolean,pieces: () => Long)
  final case class Row(knownTarget: Boolean,deploymentSpace: String,targetsDeployment: Boolean,
      publication: Option[Published],status: ArchiveStatus,retried: Boolean) {
    def standing: Option[(Class,Published)] = publication.flatMap(p => p.space.map { space =>
      val category=if(space==deploymentSpace) Class.Embedded
        else if(targetsDeployment && p.atHead && !retried && (status==ArchiveStatus.Queued || status==ArchiveStatus.Running)) Class.Pending
        else Class.Waiting
      (category,p)
    })
  }
  private final class Counts {
    private var embedded=0L
    private var pending=0L
    private var waiting=0L
    def add(standing: Class,count: Long): Unit = standing match {
      case Class.Embedded => embedded+=count
      case Class.Pending => pending+=count
      case Class.Waiting => waiting+=count
    }
    def result: EmbeddingProgress = EmbeddingProgress(embedded,pending,waiting)
  }
}
