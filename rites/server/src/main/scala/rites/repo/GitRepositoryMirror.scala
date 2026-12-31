package rites.repo

import cats.effect.IO
import java.nio.file.{Files, Path, StandardOpenOption}
import ponygirls.runtime.CheckedIO
import rites.Processes.Output
import scala.collection.concurrent.TrieMap

final class GitRepositoryMirror private[repo] (mirrorRoot: Path, temporaryRoot: Path, localSeconds: Int, remoteSeconds: Int,
  executable: String) extends RepositoryMirror[CheckedIO] {
  def this(mirrors: Path, temporary: Path, localSeconds: Int, remoteSeconds: Int) =
    this(mirrors, temporary, localSeconds, remoteSeconds, "git")

  import GitCommands.*
  import MirrorFailure.*
  import Operation.*
  private val mirrors = mirrorRoot.toAbsolutePath
  private val git = new GitCommands(mirrors, temporaryRoot.toAbsolutePath, localSeconds, remoteSeconds, executable)
  private val locks = TrieMap.empty[RepositoryId, Object]
  private def in[A](repository: RepositoryId)(work: Path => Either[MirrorFailure, A]): CheckedIO[MirrorFailure, A] = IO.blocking {
    locks.getOrElseUpdate(repository, new Object).synchronized(work(mirrors.resolve(repository.value + ".git")))
  }

  // Git only observes a ceiling when it is a proper ancestor of the working directory.
  private def commandDir: Path = Files.createDirectories(mirrors.resolve("commands"))
  private def success(operation: Operation)(out: Output): Either[MirrorFailure, Output] =
    Either.cond(out.code == 0, out, RemoteFailed(operation))
  private def origin(remote: Remote) = List("-c", "remote.origin.url=" + remote.url)
  private def ref(branch: BranchName) = "refs/heads/" + branch.value

  def head(remote: Remote, branch: BranchName): CheckedIO[MirrorFailure, Option[CommitId]] = IO.blocking {
    val target = ref(branch)
    git.contact(remote, Head, commandDir, List("ls-remote", "--heads", "--exit-code", "--", remote.url, target)).flatMap {
      case out if out.code == 2 => Right(None)
      case out if out.code == 0 =>
        // ls-remote matches suffixes as well as full ref names.
        text(out.stdout).linesIterator.find(_.endsWith("\t" + target)) match {
          case Some(line) => CommitId.parse(line.takeWhile(_ != '\t')).left.map(_ => RemoteFailed(Head)).map(Some(_))
          case None => Right(None)
        }
      case _ => Left(RemoteFailed(Head))
    }
  }

  // Git otherwise silently ignores --filter. Examine only incoming capability packets, not remote ref names.
  private def probe(remote: Remote): Either[MirrorFailure, String] = {
    val incoming = """.*packet:\s+\S+< (.*)""".r
    git.contact(remote, Fetch, commandDir, List("ls-remote", "--", remote.url, "HEAD"), probe = true)
      .flatMap(success(Fetch)).flatMap { out =>
        // The trace is prefix-bounded; never accept a token cut short at the byte limit.
        val trace = text(out.stderr)
        val packets = trace.take(trace.lastIndexOf('\n') + 1).linesIterator.collect { case incoming(packet) => packet }
        val capabilities = packets.flatMap {
          case s"fetch=$features" => features.split(' ').iterator
          case format if format.startsWith("object-format=") => Iterator.single(format)
          case line if line.contains("\\0") => line.substring(line.indexOf("\\0") + 2).split(' ').iterator
          case _ => Iterator.empty
        }.toSet
        Either.cond(capabilities("filter"), if (capabilities("object-format=sha256")) "sha256" else "sha1", FilterUnsupported)
      }
  }

  private def initialize(dir: Path, format: String): Unit = if (Files.notExists(dir)) {
    git.local(commandDir, List("init", "-q", "--bare", s"--object-format=$format", "--", dir.toString))
    Files.writeString(dir.resolve("config"), """
      |[remote "origin"]
      |    promisor = true
      |    partialclonefilter = blob:none
      |[gc]
      |    auto = 0
      |""".stripMargin, StandardOpenOption.APPEND)
  }

  // A tree or a commit incidentally received in a pack is not an available commit.
  private def marker(commit: CommitId) = "refs/rites/available/" + commit.value
  private def admit(dir: Path, commit: CommitId): Unit = {
    git.local(dir, List("update-ref", marker(commit), commit.value))
  }
  private def known(dir: Path, commit: CommitId): Either[MirrorFailure, Unit] =
    Either.cond(Files.exists(dir) && git.local(dir, List("show-ref", "--exists", marker(commit)), allow = Set(0, 2)).code == 0,
      (), UnknownCommit(commit))

  def fetch(remote: Remote, commit: CommitId): CheckedIO[MirrorFailure, Unit] = in(remote.repository) { dir =>
    for {
      format <- probe(remote)
      _ <- Either.cond((format == "sha256") == (commit.value.length == 64), (), UnknownCommit(commit))
      _ = initialize(dir, format)
      out <- git.contact(remote, Fetch, dir, origin(remote) ++ List("fetch", "--depth=1", "--filter=blob:none", "--no-tags", "origin", commit.value))
      _ <- if (out.code == 0) Right(()) else {
        val message = text(out.stderr)
        val missing = List("not our ref", "couldn't find remote ref", "unadvertised object", "not a valid object").exists(message.contains)
        Left(if (missing) UnknownCommit(commit) else RemoteFailed(Fetch))
      }
      kind = text(git.local(dir, List("cat-file", "-t", commit.value)).stdout).trim
      _ <- Either.cond(kind == "commit", (), UnknownCommit(commit))
    } yield admit(dir, commit)
  }

  def changed(repository: RepositoryId, from: CommitId, to: CommitId, limit: Int): CheckedIO[MirrorFailure, Changed] = in(repository) { dir =>
    for {
      _ <- known(dir, from)
      _ <- known(dir, to)
    } yield {
      val bound = (limit.max(0).toLong * (RepoPath.MaxBytes + 1)).min(Int.MaxValue).toInt
      val args = List("diff-tree", "-r", "-z", "--no-renames", "--name-only", from.value, to.value)
      git.diff(dir, args, bound).map(records).filter(_.size <= limit).fold[Changed](Changed.TooMany)(Changed.Paths(_))
    }
  }

  private final case class TreeEntry(entry: Entry, id: String)
  private def ls(dir: Path, objectName: String, path: Option[RepoPath]): Vector[TreeEntry] = {
    val args = List("ls-tree", "-z", objectName, "--") ++ path.map(_.value)
    records(git.local(dir, args, bound = Int.MaxValue).stdout).map { record =>
      val tab = record.indexOf('\t')
      val info = record.take(tab).split(' ')
      val kind = info(0) match {
        case "100644" => EntryKind.File
        case "100755" => EntryKind.Executable
        case "040000" => EntryKind.Directory
        case "120000" => EntryKind.Symlink
        case "160000" => EntryKind.Submodule
        case _ => sys.error("invalid Git entry mode")
      }
      TreeEntry(Entry(record.drop(tab + 1), kind), info(2))
    }
  }
  private def lookup(dir: Path, commit: CommitId, path: RepoPath): Option[TreeEntry] =
    ls(dir, commit.value, Some(path)).find(_.entry.name == path.value)

  def list(repository: RepositoryId, commit: CommitId, directory: Option[RepoPath], limit: Int): CheckedIO[MirrorFailure, Listing] = in(repository) { dir =>
    known(dir, commit).map { _ =>
      val tree = directory match {
        case None => Some(commit.value)
        case Some(path) => lookup(dir, commit, path).filter(_.entry.kind == EntryKind.Directory).map(_.id)
      }
      val entries = tree.toVector.flatMap(id => ls(dir, id, None)).map(_.entry)
      if (entries.size > limit) Listing.TooMany else Listing.Entries(entries.sortBy(_.name))
    }
  }

  def read(remote: Remote, commit: CommitId, path: RepoPath, maxBytes: Int): CheckedIO[MirrorFailure, FileAt] = in(remote.repository) { dir =>
    known(dir, commit).flatMap { _ =>
      lookup(dir, commit, path) match {
        case None => Right(FileAt.Absent)
        case Some(TreeEntry(Entry(_, kind @ (EntryKind.File | EntryKind.Executable)), id)) =>
          git.contact(remote, Read, dir, origin(remote) ++ List("cat-file", "-s", id)).flatMap(success(Read)).map { out =>
            val size = text(out.stdout).trim.toLong
            if (size > maxBytes) FileAt.TooLarge
            else {
              val data = git.local(dir, List("cat-file", "blob", id), bound = size.toInt).stdout
              FileAt.Content(data.toVector, if (kind == EntryKind.File) FileMode.Regular else FileMode.Executable)
            }
          }
        case Some(entry) => Right(FileAt.NotAFile(entry.entry.kind))
      }
    }
  }

  def commit(repository: RepositoryId, base: CommitId, changes: ChangeSet, meta: CommitMeta): CheckedIO[MirrorFailure, CommitId] = in(repository) { dir =>
    for {
      _ <- known(dir, base)
      result <- GitCommit.build(git, dir, base, changes, meta)
    } yield { admit(dir, result); result }
  }

  private def parentOf(dir: Path, commit: CommitId): Either[MirrorFailure, CommitId] = {
    val raw = git.local(dir, List("cat-file", "commit", commit.value), bound = Int.MaxValue).stdout
    val parents = text(raw).linesIterator.takeWhile(_.nonEmpty).collect { case s"parent $id" => objectId(id) }.toList
    parents match {
      case List(parent) => known(dir, parent).map(_ => parent)
      case _ => Left(UnknownCommit(commit))
    }
  }

  def push(remote: Remote, commit: CommitId, branch: ProposalBranch): CheckedIO[MirrorFailure, Pushed] = in(remote.repository) { dir =>
    val target = ref(branch.branch)
    for {
      _ <- known(dir, commit)
      parent <- parentOf(dir, commit)
      // A thin pack may try to delta a modified file against the absent parent blob.
      out <- git.contact(remote, Push, dir, List("push", "--no-thin", "--porcelain", s"--force-with-lease=$target:${parent.value}", "--",
        remote.url, s"${commit.value}:$target"))
      result <- {
        val lines = text(out.stdout).linesIterator
        // '=' is already up to date: no move from the parent was performed.
        if (lines.exists(s => s.startsWith("!\t") || s.startsWith("=\t"))) Right(Pushed.Stale)
        else success(Push)(out).map(_ => Pushed.Updated)
      }
    } yield result
  }
}
