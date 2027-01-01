package rites.repo

enum Changed {
  case Paths(paths: Vector[String])
  case TooMany
}
final case class Entry(name: String, kind: EntryKind)
enum Listing {
  case Entries(entries: Vector[Entry])
  case TooMany
}
enum FileAt {
  case Content(bytes: Vector[Byte], mode: FileMode)
  case Absent, TooLarge
  case NotAFile(kind: EntryKind)
}
final class BuiltCommit private[repo] (repository: RepositoryId, val id: CommitId, val parent: CommitId) {
  private[repo] def checkRepository(target: RepositoryId): Either[MirrorFailure, Unit] =
    Either.cond(repository == target, (), MirrorFailure.UnknownCommit(id))
}
enum Pushed { case Updated, Stale }
enum Operation { case Head, Fetch, Read, Push }
enum MirrorFailure {
  case FilterUnsupported
  case UnknownCommit(commit: CommitId)
  case NotTheDifference(unexpected: Set[String], missing: Set[String])
  case RemoteFailed(operation: Operation)
  case TimedOut(operation: Operation)
}

/** Only fetched or built commits are available, independently per repository. Only read may fetch a blob.
  * Listings are direct children sorted by name; changed reports both sides of a rename. Names are text,
  * replacing malformed UTF-8. Both results are whole or TooMany, never truncated. */
trait RepositoryMirror[F[+_, +_]] {
  def head(remote: Remote, branch: BranchName): F[MirrorFailure, Option[CommitId]]
  def fetch(remote: Remote, commit: CommitId): F[MirrorFailure, Unit]
  def changed(repository: RepositoryId, from: CommitId, to: CommitId, limit: Int): F[MirrorFailure, Changed]
  def list(repository: RepositoryId, commit: CommitId, directory: Option[RepoPath], limit: Int): F[MirrorFailure, Listing]
  def read(remote: Remote, commit: CommitId, path: RepoPath, maxBytes: Int): F[MirrorFailure, FileAt]
  /** Deterministic, local only. Refuses any difference other than precisely the specified puts and removals. */
  def commit(repository: RepositoryId, base: CommitId, changes: ChangeSet, meta: CommitMeta): F[MirrorFailure, BuiltCommit]
  /** Only the repository that built the commit can push it; another repository gets UnknownCommit.
    * Compare and swap from the parent; missing or moved branch is Stale. On remote failure the outcome
    * is unknown: settle with head, not a retry. */
  def push(remote: Remote, commit: BuiltCommit, branch: ProposalBranch): F[MirrorFailure, Pushed]
}
