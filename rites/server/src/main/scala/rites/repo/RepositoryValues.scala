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

final class Remote private (val repository: RepositoryId, val url: String, val credential: Option[GitCredential])
object Remote {
  enum Refusal { case EmptyUrl, UrlTooLong, ControlCharacter, WhiteSpace }
  def build(repository: RepositoryId, url: String, credential: Option[GitCredential]): Either[Refusal, Remote] = {
    import Refusal.*
    if (url.isEmpty) Left(EmptyUrl)
    else if (url.codePointCount(0, url.length) > 2048) Left(UrlTooLong)
    else if (url.exists(c => Character.isISOControl(c))) Left(ControlCharacter)
    else if (url.exists(c => c.isWhitespace || Character.isSpaceChar(c))) Left(WhiteSpace)
    else Right(new Remote(repository, url, credential))
  }
}

final class CommitMeta private (val message: String, val authorName: String, val authorEmail: String, val at: Instant)
object CommitMeta {
  enum Refusal {
    case EmptyName, NameTooLong, InvalidNameCharacter, EmptyEmail, EmailTooLong, InvalidEmailCharacter
    case BlankMessage, NulInMessage, BeforeEpoch
  }
  private val StrippedByGit = " ,:;\"'\\"
  private def invalid(c: Char): Boolean = c == '<' || c == '>' || Character.isISOControl(c)
  def build(message: String, authorName: String, authorEmail: String, at: Instant): Either[Refusal, CommitMeta] = {
    import Refusal.*
    if (authorName.codePointCount(0, authorName.length) > 200) Left(NameTooLong)
    else if (authorName.forall(StrippedByGit.contains(_))) Left(EmptyName)
    else if (authorName.exists(invalid)) Left(InvalidNameCharacter)
    else if (authorEmail.isEmpty) Left(EmptyEmail)
    else if (authorEmail.codePointCount(0, authorEmail.length) > 254) Left(EmailTooLong)
    else if (authorEmail.exists(c => c == ' ' || invalid(c))) Left(InvalidEmailCharacter)
    else if (message.isBlank) Left(BlankMessage)
    else if (message.contains('\u0000')) Left(NulInMessage)
    else if (at.isBefore(Instant.EPOCH)) Left(BeforeEpoch)
    else Right(new CommitMeta(message, authorName, authorEmail, at))
  }
}

enum FileMode { case Regular, Executable }
enum EntryKind { case File, Executable, Directory, Symlink, Submodule }
