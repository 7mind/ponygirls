package rites.repo

enum Change(val path: RepoPath) {
  case Put(override val path: RepoPath, mode: FileMode, content: Vector[Byte]) extends Change(path)
  case Delete(override val path: RepoPath) extends Change(path)
}
final case class ChangeLimits(maxFiles: Int, maxFileBytes: Long, maxTotalBytes: Long)

final class ChangeSet private (val changes: Vector[Change]) {
  /** Remove first so both directions of file/directory replacement are independent of input order. */
  val deletes: Vector[Change.Delete] = changes.collect { case d: Change.Delete => d }
  val puts: Vector[Change.Put] = changes.collect { case p: Change.Put => p }

  private[repo] def check(difference: Iterator[(String, Boolean)]): Either[MirrorFailure, Unit] = {
    val expected = changes.iterator.map(c => c.path.value -> c.isInstanceOf[Change.Delete]).toMap
    val actual = difference.toSet
    val extra = actual.filterNot((path, removed) => expected.get(path).contains(removed)).map(_._1)
    val missing = expected.iterator.filterNot(actual.contains).map(_._1).toSet
    Either.cond(extra.isEmpty && missing.isEmpty, (), MirrorFailure.NotTheDifference(extra, missing))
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
