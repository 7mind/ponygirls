package rites.repo

final class RepoPathTest extends munit.FunSuite {
  import RepoPath.Refusal.*
  test("byte length is measured on valid UTF-8 only") {
    val path = "é" * 2048
    assertEquals(RepoPath.parse(path).map(_.value), Right(path))
    assertEquals(RepoPath.parse(path + "x"), Left(TooLong))
    for (p <- List("\udc00x", "x\ud800")) assertEquals(RepoPath.parse(p), Left(MalformedUnicode))
  }
  test("no absolute, empty, dot or control components") {
    assertEquals(RepoPath.parse(""), Left(Empty))
    for (p <- List("/x", "x/", "a//b")) assertEquals(RepoPath.parse(p), Left(EmptyComponent))
    for (p <- List("./x", "x/..", "a/../b", "a\\.\\b", "..\\file", "x/dir\\..")) assertEquals(RepoPath.parse(p), Left(DotComponent))
    for (c <- (0 until 32) :+ 127) assertEquals(RepoPath.parse("x/" + c.toChar), Left(ControlCharacter))
  }
  test("Git aliases at any depth, without folding ordinary lookalikes") {
    for (p <- List(".git", "x/.GIT", ".GiT . . /a", "x/git~1/y", "GIT~1", ".git:x", "git~1.", ".git\\x", "a\\.GIT \\b", "dir/git~1 .:x/y"))
      assertEquals(RepoPath.parse(p), Left(GitComponent))
    for (p <- List(".github", ".git.x", "git~10", ".gitignore", "x/.gitx/y", ".gıt", "git~11", "...", " a/é 🐎"))
      assertEquals(RepoPath.parse(p).map(_.value), Right(p))
  }
}

final class RepositoryValuesTest extends munit.FunSuite {
  test("mirror names cannot escape the root or become options") {
    for (s <- List("", "-x", "../a", "a/b", "aA", "a" * 64)) assertEquals(RepositoryId.parse(s), Left(RepositoryId.Refusal.InvalidId))
    for (s <- List("a", "0" + "-" * 62)) assertEquals(RepositoryId.parse(s).map(_.value), Right(s))
  }
  test("commit ids are full lower-case object names") {
    for (n <- List(40, 64)) assert(CommitId.parse("f0" * (n / 2)).isRight)
    for (n <- List(39, 41, 63, 65)) assertEquals(CommitId.parse("f" * n), Left(CommitId.Refusal.InvalidLength))
    for (s <- List("A", "g", ":")) assertEquals(CommitId.parse(s * 40), Left(CommitId.Refusal.InvalidDigit))
  }
  test("branch syntax, control characters, UTF-8 byte limit and proposal namespace") {
    import BranchName.Refusal.*
    for (s <- List("", "-x", "HEAD", "a/", "/x", "a//b", "a/.x", "a.", "a.lock/b", "a..b", "a@{b") ++ " ~^:?*[\\".map("a" + _))
      assertEquals(BranchName.parse(s), Left(InvalidRef), s)
    for (s <- List("a\n", "x\u007f", "x\u0080")) assertEquals(BranchName.parse(s), Left(ControlCharacter))
    assertEquals(BranchName.parse("\ud800"), Left(MalformedUnicode))
    assertEquals(BranchName.parse("é" * 128), Left(TooLong))
    for (s <- List("@", "a./x", "x" + "é" * 127, "rites", "other/rites/a"))
      assertEquals(ProposalBranch.from(BranchName.parse(s).toOption.get), Left(ProposalBranch.Refusal.OutsideRites))
    assertEquals(ProposalBranch.from(BranchName.parse("rites/a/b").toOption.get).map(_.branch.value), Right("rites/a/b"))
  }
}

final class ChangeSetTest extends munit.FunSuite {
  import ChangeSet.Refusal.*
  private val a = RepoPath.parse("a").toOption.get
  private val b = RepoPath.parse("b").toOption.get
  private val put: Change.Put = Change.Put(a, FileMode.Regular, Vector(1, 2))
  private val limits = ChangeLimits(2, 2, 3)
  test("empty edits, duplicate paths across operations and surplus deletions are refused") {
    assertEquals(ChangeSet.build(Vector.empty, limits), Left(Empty))
    assertEquals(ChangeSet.build(Vector(put, Change.Delete(a)), limits), Left(Duplicate(a)))
    assertEquals(ChangeSet.build(Vector(put, Change.Delete(b)), limits.copy(maxFiles = 1)), Left(TooMany))
    assert(ChangeSet.build(Vector(put, Change.Delete(b)), limits.copy(maxTotalBytes = 2)).isRight)
  }
  test("per-file and aggregate limits independently include their boundary") {
    assertEquals(ChangeSet.build(Vector(put), limits.copy(maxFileBytes = 1)), Left(FileTooLarge(a)))
    assertEquals(ChangeSet.build(Vector(put, put.copy(path = b)), limits), Left(TotalTooLarge))
    assert(ChangeSet.build(Vector(put, put.copy(path = b, content = Vector(0))), limits).isRight)
  }
}
