package rites.repo

import cats.effect.IO
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets.UTF_8
import java.security.MessageDigest
import java.util.HexFormat
import ponygirls.runtime.CheckedIO
import scala.collection.concurrent.TrieMap

object MemoryRepositoryMirror {
  final case class Leaf(kind: EntryKind, bytes: Vector[Byte])
  type Tree = Map[String, Leaf]
  private final case class Snapshot(parent: Option[CommitId], tree: Tree)
  private final class Origin {
    var commits = Map.empty[CommitId, Snapshot]
    var branches = Map.empty[BranchName, CommitId]
    var filter = true
  }

  private def hash(parts: Iterator[Array[Byte]]): CommitId = {
    val digest = MessageDigest.getInstance("SHA-256")
    parts.foreach { bytes =>
      digest.update(ByteBuffer.allocate(4).putInt(bytes.length).array())
      digest.update(bytes)
    }
    CommitId.parse(HexFormat.of().formatHex(digest.digest())).toOption.get
  }
  def treeId(tree: Tree): CommitId = hash(tree.toVector.sortBy(_._1).iterator.flatMap { (path, leaf) =>
    Iterator(path.getBytes(UTF_8), leaf.kind.toString.getBytes(UTF_8), leaf.bytes.toArray)
  })
  private def idOf(snapshot: Snapshot, meta: CommitMeta): CommitId = hash(Iterator("commit", snapshot.parent.fold("")(_.value),
    treeId(snapshot.tree).value, meta.message, meta.authorName, meta.authorEmail, meta.at.toString).map(_.getBytes(UTF_8)))

  private def delta(before: Tree, after: Tree): Iterator[String] =
    (before.keySet ++ after.keySet).iterator.filter(p => before.get(p) != after.get(p))

  private def applyChanges(base: Tree, changes: ChangeSet): Tree = {
    val removed = base -- changes.deletes.map(_.path.value)
    changes.puts.foldLeft(removed) { (tree, put) =>
      val name = put.path.value
      val kind = if (put.mode == FileMode.Executable) EntryKind.Executable else EntryKind.File
      tree.filterNot((path, _) => path.startsWith(name + "/") || name.startsWith(path + "/"))
        .updated(name, Leaf(kind, put.content))
    }
  }
}

final class MemoryRepositoryMirror extends RepositoryMirror[CheckedIO] {
  import MemoryRepositoryMirror.*
  import MirrorFailure.*
  private val remotes = TrieMap.empty[String, Origin]
  private val available = TrieMap.empty[(RepositoryId, CommitId), Snapshot]
  private def at[A](url: String)(f: Origin => A): A = {
    val origin = remotes.getOrElseUpdate(url, new Origin)
    origin.synchronized(f(origin))
  }
  private def lookup(repository: RepositoryId, commit: CommitId) = available.get((repository, commit)).toRight(UnknownCommit(commit))

  def prepare(url: String, parent: Option[CommitId], tree: Tree, meta: CommitMeta): CommitId = at(url) { origin =>
    require(parent.forall(origin.commits.contains))
    val snapshot = Snapshot(parent, tree)
    val id = idOf(snapshot, meta)
    origin.commits += id -> snapshot
    id
  }
  def setBranch(url: String, branch: BranchName, commit: CommitId): Unit = at(url) { origin =>
    require(origin.commits.contains(commit))
    origin.branches += branch -> commit
  }
  def setFilter(url: String, supported: Boolean): Unit = at(url)(_.filter = supported)
  def branchHead(url: String, branch: BranchName): Option[CommitId] = at(url)(_.branches.get(branch))
  def file(url: String, commit: CommitId, path: String): Option[Leaf] = at(url)(_.commits(commit).tree.get(path))

  def head(remote: Remote, branch: BranchName): CheckedIO[MirrorFailure, Option[CommitId]] = IO(Right(branchHead(remote.url, branch)))
  def fetch(remote: Remote, commit: CommitId): CheckedIO[MirrorFailure, Unit] = IO(at(remote.url) { origin =>
    if (!origin.filter) Left(FilterUnsupported)
    else origin.commits.get(commit).toRight(UnknownCommit(commit)).map(snapshot => available.update((remote.repository, commit), snapshot))
  })
  def changed(repository: RepositoryId, from: CommitId, to: CommitId, limit: Int): CheckedIO[MirrorFailure, Changed] = IO {
    for {
      before <- lookup(repository, from)
      after <- lookup(repository, to)
    } yield {
      val paths = delta(before.tree, after.tree).toVector
      if (paths.size > limit) Changed.TooMany
      else Changed.Paths(paths.sortWith((a, b) => java.util.Arrays.compareUnsigned(a.getBytes(UTF_8), b.getBytes(UTF_8)) < 0))
    }
  }
  def list(repository: RepositoryId, commit: CommitId, directory: Option[RepoPath], limit: Int): CheckedIO[MirrorFailure, Listing] = IO {
    lookup(repository, commit).map { snapshot =>
      val prefix = directory.fold("")(_.value + "/")
      val entries = snapshot.tree.iterator.collect { case (path, leaf) if path.startsWith(prefix) =>
        val relative = path.drop(prefix.length)
        if (relative.contains('/')) Entry(relative.takeWhile(_ != '/'), EntryKind.Directory) else Entry(relative, leaf.kind)
      }.toSet
      if (entries.size > limit) Listing.TooMany else Listing.Entries(entries.toVector.sortBy(_.name))
    }
  }
  def read(remote: Remote, commit: CommitId, path: RepoPath, maxBytes: Int): CheckedIO[MirrorFailure, FileAt] = IO {
    lookup(remote.repository, commit).map { snapshot =>
      val tree = snapshot.tree
      def content(bytes: Vector[Byte], mode: FileMode) = if (bytes.size > maxBytes) FileAt.TooLarge else FileAt.Content(bytes, mode)
      tree.get(path.value) match {
        case Some(Leaf(EntryKind.File, bytes)) => content(bytes, FileMode.Regular)
        case Some(Leaf(EntryKind.Executable, bytes)) => content(bytes, FileMode.Executable)
        case Some(leaf) => FileAt.NotAFile(leaf.kind)
        case None if tree.keysIterator.exists(_.startsWith(path.value + "/")) => FileAt.NotAFile(EntryKind.Directory)
        case None => FileAt.Absent
      }
    }
  }
  def commit(repository: RepositoryId, base: CommitId, changes: ChangeSet, meta: CommitMeta): CheckedIO[MirrorFailure, BuiltCommit] = IO {
    for {
      before <- lookup(repository, base)
      tree = applyChanges(before.tree, changes)
      _ <- changes.check(delta(before.tree, tree).map(p => p.getBytes(UTF_8) -> !tree.contains(p)))
    } yield {
      val snapshot = Snapshot(Some(base), tree)
      val id = idOf(snapshot, meta)
      available.update((repository, id), snapshot)
      new BuiltCommit(repository, id, base)
    }
  }
  def push(remote: Remote, commit: BuiltCommit, branch: ProposalBranch): CheckedIO[MirrorFailure, Pushed] = IO {
    for {
      _ <- commit.checkRepository(remote.repository)
      snapshot <- lookup(remote.repository, commit.id)
    } yield at(remote.url) { origin =>
      if (!origin.branches.get(branch.branch).contains(commit.parent)) Pushed.Stale
      else {
        origin.commits += commit.id -> snapshot
        origin.branches += branch.branch -> commit.id
        Pushed.Updated
      }
    }
  }
}
