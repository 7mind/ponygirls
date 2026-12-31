package rites.repo

import cats.effect.unsafe.implicits.global
import java.nio.charset.StandardCharsets.UTF_8
import java.time.Instant
import ponygirls.runtime.CheckedIO
import rites.repo.MemoryRepositoryMirror.{Leaf, Tree}
import rites.repo.MirrorFailure.*

trait MirrorLeg {
  def use(body: MirrorFixture => Unit): Unit
}
trait MirrorFixture {
  def mirror: RepositoryMirror[CheckedIO]
  def url: String
  def prepare(tree: Tree, parent: Option[CommitId]): CommitId
  def treeId(commit: CommitId): CommitId
  def setFilter(supported: Boolean): Unit
  def setBranch(branch: BranchName, commit: CommitId): Unit
  def tip(branch: BranchName): Option[CommitId]
  def file(commit: CommitId, path: String): Option[Vector[Byte]]
  final val repository = RepositoryId.parse("sample").toOption.get
  final def remote = Remote.build(repository, url, None).toOption.get
  final def base(tree: Tree): CommitId = prepare(tree, None)
}

object MemoryLeg extends MirrorLeg {
  def use(body: MirrorFixture => Unit): Unit = body(new MirrorFixture {
    val mirror: MemoryRepositoryMirror = new MemoryRepositoryMirror
    val url = "memory:origin"
    private var trees = Map.empty[CommitId, CommitId]
    def prepare(tree: Tree, parent: Option[CommitId]): CommitId = {
      val commit = mirror.prepare(url, parent, tree, CommitMeta.build("seed", "A", "a@example.org", Instant.EPOCH).toOption.get)
      trees += commit -> MemoryRepositoryMirror.treeId(tree)
      commit
    }
    def treeId(commit: CommitId) = trees(commit)
    def setFilter(supported: Boolean) = mirror.setFilter(url, supported)
    def setBranch(branch: BranchName, commit: CommitId) = mirror.setBranch(url, branch, commit)
    def tip(branch: BranchName) = mirror.branchHead(url, branch)
    def file(commit: CommitId, path: String) = mirror.file(url, commit, path).map(_.bytes)
  })
}

abstract class RepositoryMirrorContract(leg: MirrorLeg) extends munit.FunSuite {
  protected def path(s: String) = RepoPath.parse(s).toOption.get
  protected def branch(s: String) = BranchName.parse(s).toOption.get
  protected val proposal = ProposalBranch.from(branch("rites/unit")).toOption.get
  protected val meta = CommitMeta.build("Change\n\nBody\n", "Renée", "r@example.org", Instant.parse("2026-03-01T04:05:06Z")).toOption.get
  protected def bytes(s: String) = s.getBytes(UTF_8).toVector
  protected def regular(s: String) = Leaf(EntryKind.File, bytes(s))
  protected def put(name: String, data: String): Change = Change.Put(path(name), FileMode.Regular, bytes(data))
  protected def delete(name: String): Change = Change.Delete(path(name))
  protected def edits(changes: Change*) = ChangeSet.build(changes.toVector, ChangeLimits(50, 1000, 10000)).toOption.get
  protected def ok[A](action: CheckedIO[MirrorFailure, A]): A = action.unsafeRunSync().fold(f => fail(f.toString), identity)
  protected def refused[A](action: CheckedIO[MirrorFailure, A], reason: MirrorFailure): Unit =
    assertEquals(action.unsafeRunSync(), Left(reason))
  private def check(name: String)(body: MirrorFixture => Unit): Unit = test(name)(leg.use(body))

  check("head does not fetch; availability is explicit and scoped to one repository") { f =>
    import f.*
    val a = base(Map("a" -> regular("one")))
    val b = prepare(Map("b" -> regular("two")), Some(a))
    setBranch(branch("main"), b)
    assertEquals(ok(mirror.head(remote, branch("main"))), Some(b))
    refused(mirror.list(repository, b, None, 2), UnknownCommit(b))
    ok(mirror.fetch(remote, b))
    ok(mirror.fetch(remote, b))
    refused(mirror.changed(repository, a, b, 2), UnknownCommit(a))
    refused(mirror.changed(repository, b, a, 2), UnknownCommit(a))
    refused(mirror.read(remote, a, path("a"), 4), UnknownCommit(a))
    refused(mirror.commit(repository, a, edits(delete("a")), meta), UnknownCommit(a))
    refused(mirror.list(RepositoryId.parse("other").toOption.get, b, None, 2), UnknownCommit(b))
    val unknown = CommitId.parse("1" * b.value.length).toOption.get
    refused(mirror.fetch(remote, unknown), UnknownCommit(unknown))
    ok(mirror.fetch(remote, a))
    assertEquals(ok(mirror.changed(repository, b, a, 2)), Changed.Paths(Vector("a", "b")))
  }

  check("check filtering on every fetch and never admit a tree as a commit") { f =>
    import f.*
    val a = base(Map("a" -> regular("file")))
    val b = prepare(Map("b" -> regular("new")), Some(a))
    ok(mirror.fetch(remote, a))
    setFilter(false)
    refused(mirror.fetch(remote, b), FilterUnsupported)
    refused(mirror.list(repository, b, None, 1), UnknownCommit(b))
    setFilter(true)
    val tree = treeId(b)
    refused(mirror.fetch(remote, tree), UnknownCommit(tree))
    refused(mirror.list(repository, tree, None, 1), UnknownCommit(tree))
    ok(mirror.fetch(remote, b))
  }

  check("literal paths, binary content, directory boundaries, links and gitlinks") { f =>
    import f.*
    val binary = Vector[Byte](0, 1, -1, 0)
    val a = base(Map("a*/:x" -> Leaf(EntryKind.Executable, binary), "a*/other" -> regular("y"),
      "a*.txt" -> regular("text"), "link" -> Leaf(EntryKind.Symlink, bytes("a*.txt")), "sub" -> Leaf(EntryKind.Submodule, Vector.empty)))
    ok(mirror.fetch(remote, a))
    def read(name: String, bound: Int) = ok(mirror.read(remote, a, path(name), bound))
    def ls(name: String) = ok(mirror.list(repository, a, Some(path(name)), 2))
    assertEquals(ok(mirror.list(repository, a, None, 3)), Listing.TooMany)
    assertEquals(ok(mirror.list(repository, a, None, 4)), Listing.Entries(Vector(Entry("a*", EntryKind.Directory),
      Entry("a*.txt", EntryKind.File), Entry("link", EntryKind.Symlink), Entry("sub", EntryKind.Submodule))))
    assertEquals(ls("a*"), Listing.Entries(Vector(Entry(":x", EntryKind.Executable), Entry("other", EntryKind.File))))
    for (name <- List("missing", "a*.txt", "link", "sub")) assertEquals(ls(name), Listing.Entries(Vector.empty))
    assertEquals(read("a*/:x", 3), FileAt.TooLarge)
    assertEquals(read("a*/:x", 4), FileAt.Content(binary, FileMode.Executable))
    assertEquals(read("a*.txt", 4), FileAt.Content(bytes("text"), FileMode.Regular))
    assertEquals(read(":(glob)*", 4), FileAt.Absent)
    assertEquals(read("a*", 0), FileAt.NotAFile(EntryKind.Directory))
    assertEquals(read("link", 0), FileAt.NotAFile(EntryKind.Symlink))
    assertEquals(read("sub", 0), FileAt.NotAFile(EntryKind.Submodule))
    val b = ok(mirror.commit(repository, a, edits(put(":(glob)*", "")), meta))
    assertEquals(ok(mirror.changed(repository, a, b.id, 1)), Changed.Paths(Vector(":(glob)*")))
    assertEquals(ok(mirror.read(remote, b.id, path(":(glob)*"), 0)), FileAt.Content(Vector.empty, FileMode.Regular))
  }

  check("rename counts twice and names outside the edit grammar are still visible") { f =>
    import f.*
    val a = base(Map("old\nname" -> regular("same")))
    val b = prepare(Map("new" -> regular("same")), Some(a))
    ok(mirror.fetch(remote, a))
    ok(mirror.fetch(remote, b))
    assertEquals(ok(mirror.changed(repository, a, a, 0)), Changed.Paths(Vector.empty))
    assertEquals(ok(mirror.changed(repository, a, b, 1)), Changed.TooMany)
    assertEquals(ok(mirror.changed(repository, a, b, 2)), Changed.Paths(Vector("new", "old\nname")))
    assertEquals(ok(mirror.list(repository, a, None, 1)), Listing.Entries(Vector(Entry("old\nname", EntryKind.File))))
  }

  check("exact difference: no ignored edits or implicit removals; explicit replacements work in either direction") { f =>
    import f.*
    val a = base(Map("dir/file" -> regular("old"), "dir/nested/f" -> regular("more"), "single" -> regular("same")))
    ok(mirror.fetch(remote, a))
    def build(changes: Change*) = mirror.commit(repository, a, edits(changes*), meta)
    refused(build(delete("missing"), put("single", "same"), put("added", "ok")), NotTheDifference(Set.empty, Set("missing", "single")))
    refused(build(put("dir", "now a file"), delete("dir/file")), NotTheDifference(Set("dir/nested/f"), Set.empty))
    refused(build(put("single/child", "new")), NotTheDifference(Set("single"), Set.empty))
    val b = ok(build(put("dir", "now a file"), delete("dir/file"), delete("dir/nested/f"), put("single/child", "new"), delete("single")))
    assertEquals(ok(mirror.read(remote, b.id, path("dir"), 20)), FileAt.Content(bytes("now a file"), FileMode.Regular))
    assertEquals(ok(mirror.read(remote, b.id, path("single/child"), 3)), FileAt.Content(bytes("new"), FileMode.Regular))
    val c = ok(build(Change.Put(path("single"), FileMode.Executable, bytes("same"))))
    assertEquals(ok(mirror.read(remote, c.id, path("single"), 4)), FileAt.Content(bytes("same"), FileMode.Executable))
  }

  check("a fetched tip and parent cannot authorize another repository's build") { f =>
    import f.*
    val a = base(Map("erase" -> regular("x"), "file" -> regular("before")))
    ok(mirror.fetch(remote, a))
    val b = ok(mirror.commit(repository, a, edits(put("file", "after"), put("new", "added")), meta))
    setBranch(proposal.branch, a)
    assertEquals(ok(mirror.push(remote, b, proposal)), Pushed.Updated)
    val second = Remote.build(RepositoryId.parse("other").toOption.get, url, None).toOption.get
    ok(mirror.fetch(second, b.id))
    ok(mirror.fetch(second, a))
    setBranch(proposal.branch, a)
    refused(mirror.push(second, b, proposal), UnknownCommit(b.id))
    assertEquals(tip(proposal.branch), Some(a))
  }

  check("local deterministic commits; only a push anchored at the parent can publish") { f =>
    import f.*
    val a = base(Map("erase" -> regular("old"), "file" -> regular("before")))
    ok(mirror.fetch(remote, a))
    val changes = edits(delete("erase"), put("file", "after"), put("nested/é", "added"))
    val b = ok(mirror.commit(repository, a, changes, meta))
    assertEquals(ok(mirror.commit(repository, a, changes, meta)).id, b.id)
    val other = CommitMeta.build("other", meta.authorName, meta.authorEmail, meta.at).toOption.get
    val c = ok(mirror.commit(repository, a, changes, other))
    assertNotEquals(c.id, b.id)
    assertEquals(b.parent, a)
    leg.use { fresh => refused(fresh.mirror.push(remote, b, proposal), UnknownCommit(b.id)) }
    val target = proposal.branch
    assertEquals(ok(mirror.push(remote, b, proposal)), Pushed.Stale)
    assertEquals(tip(target), None)
    assertEquals(ok(mirror.head(remote, target)), None)
    setBranch(target, a)
    assertEquals(ok(mirror.commit(repository, a, changes, meta)).id, b.id)
    assertEquals(tip(target), Some(a))
    assertEquals(ok(mirror.push(remote, b, proposal)), Pushed.Updated)
    assertEquals(ok(mirror.head(remote, target)), Some(b.id))
    assertEquals(file(b.id, "erase"), None)
    assertEquals(file(b.id, "file"), Some(bytes("after")))
    assertEquals(file(b.id, "nested/é"), Some(bytes("added")))
    assertEquals(ok(mirror.push(remote, c, proposal)), Pushed.Stale)
    assertEquals(ok(mirror.push(remote, b, proposal)), Pushed.Stale)
    assertEquals(tip(target), Some(b.id))
    val d = ok(mirror.commit(repository, b.id, edits(delete("file")), meta))
    mirror.push(remote, d, proposal).unsafeRunSync() // reply lost to the caller
    assertEquals(ok(mirror.head(remote, target)), Some(d.id))
  }
}

final class MemoryRepositoryMirrorSuite extends RepositoryMirrorContract(MemoryLeg)
