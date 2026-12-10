package chronicle.storage.memory

import chronicle.*
import chronicle.api.*
import java.nio.charset.StandardCharsets.UTF_8
import java.time.{Clock,ZoneOffset}
import java.time.format.DateTimeFormatter
import scala.collection.mutable

private[memory] final class MemoryExpressionHints(archive: MemoryArchive,clock: Clock) extends ExpressionHintStore {
  def read(reader: String,target: ExpressionHintTarget,field: Option[HintField],prefix: String,limit: Int): HintValues = {
    val folded=TextFold.fold(prefix)
    archive.readHintCandidates(reader,target,field) { candidates =>
      val ordered=mutable.TreeSet.empty[(String,String)](using Ordering.Tuple2(using TextOrder.codePoints,TextOrder.codePoints))
      var truncated=false
      candidates.foreach { value =>
        val key=TextFold.fold(value)
        if(key.startsWith(folded)) {
          if(value.isEmpty || value.getBytes(UTF_8).length>ExpressionHintBounds.literalBytes) truncated=true
          else {
            ordered.add((key,value))
            if(ordered.size>limit) ordered.remove(ordered.last)
          }
        }
      }
      HintValues(clock.instant(),ordered.iterator.map(_._2).toList,truncated)
    }
  }
}

private[memory] object MemoryExpressionHints {
  val received: DateTimeFormatter = DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ss.SSSSSS'Z'").withZone(ZoneOffset.UTC)
  def tagField(field: HintField): Boolean = field==HintField.Tag || field==HintField.Tags
  def metadataValues(owner: String,request: IngestRequest,field: HintField): Iterator[String] = field match {
    case HintField.User => Iterator.single(owner)
    case HintField.Project => request.metadata.project.iterator
    case HintField.Branch => request.metadata.gitBranch.iterator
    case HintField.Producer => Iterator.single(request.metadata.producer)
    case HintField.Model => request.metadata.model.iterator
    case HintField.YoloProfile => RecordedYoloProfile.fromRootId(request.source.discoveryRootId).iterator
    case HintField.Tag | HintField.Tags => request.metadata.tags.iterator
    case HintField.After | HintField.Before => ArchiveProjection.latest(request.metadata,request.messages.iterator).iterator.map(_.toString)
    case _ => throw DomainError("internal","unsupported metadata hint field")
  }
}
