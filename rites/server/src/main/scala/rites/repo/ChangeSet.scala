package rites.repo

import java.nio.charset.StandardCharsets.UTF_8

enum Change(val path: RepoPath) {
  case Put(override val path: RepoPath, mode: FileMode, content: Vector[Byte]) extends Change(path)
  case Delete(override val path: RepoPath) extends Change(path)
}
final case class ChangeLimits(maxFiles: Int, maxFileBytes: Long, maxTotalBytes: Long)

final class ChangeSet private (val changes: Vector[Change]) {
  /** Remove first so both directions of file/directory replacement are independent of input order. */
  val deletes: Vector[Change.Delete] = changes.collect { case d: Change.Delete => d }
  val puts: Vector[Change.Put] = changes.collect { case p: Change.Put => p }

  private[repo] def check(difference: Iterator[(Array[Byte], Boolean)]): Either[MirrorFailure, Unit] = {
    val missing = scala.collection.mutable.Map.from(changes.map(c => c.path.value -> c.isInstanceOf[Change.Delete]))
    val extra = Set.newBuilder[String]
    difference.foreach { (raw, removed) =>
      val path = new String(raw, UTF_8)
      // A malformed name must not satisfy an edit of a literal U+FFFD.
      if (missing.get(path).contains(removed) && raw.sameElements(path.getBytes(UTF_8))) missing.remove(path)
      else extra += path
    }
    val unexpected = extra.result()
    Either.cond(unexpected.isEmpty && missing.isEmpty, (), MirrorFailure.NotTheDifference(unexpected, missing.keySet.toSet))
  }
}
object ChangeSet {
  enum Refusal {
    case Empty, TooMany, TotalTooLarge
    case Duplicate(path: RepoPath)
    case FileTooLarge(path: RepoPath)
  }

  def build(changes: Vector[Change], limits: ChangeLimits): Either[Refusal, ChangeSet] = {
    import Refusal.*
    val seen = scala.collection.mutable.Set.empty[RepoPath]
    if (changes.isEmpty) Left(Empty)
    else if (changes.size > limits.maxFiles) Left(TooMany)
    else changes.collectFirst {
      case c if !seen.add(c.path) => Duplicate(c.path)
      case Change.Put(path, _, content) if content.size > limits.maxFileBytes => FileTooLarge(path)
    } match {
      case Some(error) => Left(error)
      case None =>
        val total = changes.iterator.collect { case Change.Put(_, _, content) => content.size.toLong }.sum
        Either.cond(total <= limits.maxTotalBytes, new ChangeSet(changes), TotalTooLarge)
    }
  }
}
