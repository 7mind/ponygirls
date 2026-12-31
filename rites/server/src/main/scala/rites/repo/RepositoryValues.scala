package rites.repo

import java.nio.charset.StandardCharsets.UTF_8
import java.time.Instant

final class RepositoryId private (val value: String) extends AnyVal
object RepositoryId {
  enum Refusal { case InvalidId }
  def parse(raw: String): Either[Refusal, RepositoryId] =
    Either.cond(raw.matches("[a-z0-9][a-z0-9-]{0,62}"), new RepositoryId(raw), Refusal.InvalidId)
}

final class CommitId private (val value: String) extends AnyVal
object CommitId {
  enum Refusal { case InvalidLength, InvalidDigit }
  def parse(raw: String): Either[Refusal, CommitId] =
    if (raw.length != 40 && raw.length != 64) Left(Refusal.InvalidLength)
    else Either.cond(raw.matches("[a-f0-9]+"), new CommitId(raw), Refusal.InvalidDigit)
}

final class BranchName private (val value: String) extends AnyVal
object BranchName {
  enum Refusal { case MalformedUnicode, TooLong, ControlCharacter, InvalidRef }
  def parse(raw: String): Either[Refusal, BranchName] = {
    import Refusal.*
    if (!UTF_8.newEncoder().canEncode(raw)) Left(MalformedUnicode)
    else if (raw.getBytes(UTF_8).length > 255) Left(TooLong)
    else if (raw.exists(c => Character.isISOControl(c))) Left(ControlCharacter)
    else if (raw == "HEAD" || raw.startsWith("-") || raw.endsWith(".") || raw.contains("..") || raw.contains("@{") ||
      raw.exists(" ~^:?*[\\".contains(_)) || raw.split("/", -1).exists(c => c.isEmpty || c.startsWith(".") || c.endsWith(".lock"))) Left(InvalidRef)
    else Right(new BranchName(raw))
  }
}

final class ProposalBranch private (val branch: BranchName)
object ProposalBranch {
  enum Refusal { case OutsideRites }
  def from(branch: BranchName): Either[Refusal, ProposalBranch] =
    Either.cond(branch.value.startsWith("rites/"), new ProposalBranch(branch), Refusal.OutsideRites)
}

final class RepoPath private (val value: String) extends AnyVal
object RepoPath {
  val MaxBytes = 4096
  enum Refusal { case Empty, TooLong, MalformedUnicode, EmptyComponent, DotComponent, GitComponent, ControlCharacter }

  private def reserved(piece: String): Boolean = {
    val folded = piece.takeWhile(_ != ':').map(c => if (c >= 'A' && c <= 'Z') (c + ('a' - 'A')).toChar else c)
    val name = folded.take(folded.lastIndexWhere(c => c != '.' && c != ' ') + 1)
    name == ".git" || name == "git~1"
  }

  def parse(raw: String): Either[Refusal, RepoPath] = {
    import Refusal.*
    if (raw.isEmpty) Left(Empty)
    else if (!UTF_8.newEncoder().canEncode(raw)) Left(MalformedUnicode)
    else if (raw.getBytes(UTF_8).length > MaxBytes) Left(TooLong)
    else if (raw.exists(c => c < ' ' || c == 127)) Left(ControlCharacter)
    else {
      val parts = raw.split("/", -1)
      val pieces = parts.flatMap(_.split('\\'))
      if (parts.contains("")) Left(EmptyComponent)
      else if (pieces.exists(c => c == "." || c == "..")) Left(DotComponent)
      else if (pieces.exists(reserved)) Left(GitComponent)
      else Right(new RepoPath(raw))
    }
  }
}

final case class GitCredential(username: String, token: String) {
  override def toString: String = "GitCredential(<redacted>)"
}
final case class Remote(repository: RepositoryId, url: String, credential: Option[GitCredential])
final case class CommitMeta(message: String, authorName: String, authorEmail: String, at: Instant)
enum FileMode { case Regular, Executable }
enum EntryKind { case File, Executable, Directory, Symlink, Submodule }
