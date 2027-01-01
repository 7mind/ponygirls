package rites.repo

import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{Files, Path}
import rites.Processes
import rites.repo.MemoryRepositoryMirror.Tree
import scala.jdk.CollectionConverters.*
import scala.util.Using

object GitLeg extends MirrorLeg {
  val CommandSeconds = 20
  def use(body: MirrorFixture => Unit): Unit = fresh("sha1")(body)
  def fresh(format: String)(body: GitFixture => Unit): Unit = {
    val root = Files.createTempDirectory("rites-git-")
    try body(new GitFixture(root, format))
    finally Using.resource(Files.walk(root))(_.iterator.asScala.toVector.reverse.foreach(Files.delete))
  }
}

final class GitFixture(val root: Path, format: String) extends MirrorFixture {
  import GitLeg.CommandSeconds
  val mirrors = root.resolve("mirrors")
  val local = mirrors.resolve(repository.value + ".git")
  val temp = root.resolve("tmp")
  val mirror = new GitRepositoryMirror(mirrors, temp, CommandSeconds, CommandSeconds)
  private val dir = root.resolve("origin.git")
  val url = dir.toUri.toASCIIString
  private val env = Processes.pathEnvironment ++ Map("GIT_CONFIG_GLOBAL" -> "/dev/null", "GIT_CONFIG_NOSYSTEM" -> "1",
    "GIT_NO_LAZY_FETCH" -> "1", "GIT_TERMINAL_PROMPT" -> "0")
  private def run(cwd: Path, args: List[String], data: Array[Byte] = Array.emptyByteArray, allow: Set[Int] = Set(0)) = {
    val out = Processes.run("git" :: args, cwd, env, data, Int.MaxValue, CommandSeconds, "timeout")
    require(allow(out.code), s"fixture git ${args.head} failed: ${new String(out.stderr, UTF_8)}")
    out
  }
  run(root, List("init", "-q", "--bare", s"--object-format=$format", dir.toString))
  run(dir, List("config", "uploadpack.allowAnySHA1InWant", "true"))
  setFilter(true)
  def enclosingRewrite(other: String): Unit = {
    run(root, List("init", "-q"))
    run(root, List("config", s"url.$other.insteadOf", url))
  }
  // Without the option terminator Git takes the refspec for an SSH URL. Keep even that regression local.
  def localPushFallback(commit: CommitId, branch: BranchName): Unit = {
    run(local, List("config", "protocol.ssh.allow", "never"))
    run(local, List("config", s"url.$url.insteadOf", s"${commit.value}:refs/heads/${branch.value}"))
    run(local, List("config", "push.default", "matching"))
  }
  def index(names: Vector[String]): (Set[String], String) = {
    run(root, List("init", "-q"))
    val blob = parse(run(root, List("hash-object", "-w", "--stdin")).stdout)
    val edits = names.map(name => s"100644 ${blob.value}\t$name\u0000").mkString.getBytes(UTF_8)
    val out = run(root, List("update-index", "-z", "--index-info"), edits)
    val files = new String(run(root, List("ls-files", "-z")).stdout, UTF_8).split("\u0000").toSet
    (files, new String(out.stderr, UTF_8))
  }
  def setFilter(supported: Boolean): Unit = { run(dir, List("config", "uploadpack.allowFilter", supported.toString)) }
  def setBranch(branch: BranchName, commit: CommitId): Unit = { run(dir, List("update-ref", "refs/heads/" + branch.value, commit.value)) }
  private def parse(bytes: Array[Byte]) = CommitId.parse(new String(bytes, UTF_8).trim).toOption.get
  def treeId(commit: CommitId) = parse(run(dir, List("rev-parse", commit.value + "^{tree}")).stdout)
  def tip(branch: BranchName) = {
    val out = run(dir, List("rev-parse", "--verify", "--quiet", "refs/heads/" + branch.value), allow = Set(0, 1))
    Option.when(out.code == 0)(parse(out.stdout))
  }
  def file(commit: CommitId, path: String) = {
    val out = run(dir, List("cat-file", "blob", commit.value + ":" + path), allow = Set(0, 128))
    Option.when(out.code == 0)(out.stdout.toVector)
  }
  def objects: Vector[String] = {
    if (Files.notExists(local)) Vector.empty
    else new String(run(local, List("cat-file", "--batch-all-objects", "--batch-check=%(objecttype)")).stdout, UTF_8).linesIterator.toVector
  }
  def metadata(commit: CommitId): String = new String(run(local, List("cat-file", "commit", commit.value)).stdout, UTF_8)

  private var sequence = 0
  def prepare(tree: Tree, parent: Option[CommitId]): CommitId = seed(tree, parent, false)
  def malformed(): CommitId = seed(Map.empty, None, true)
  private def seed(tree: Tree, parent: Option[CommitId], badName: Boolean): CommitId = {
    sequence += 1
    val branch = BranchName.parse(s"fixture/$sequence").toOption.get
    val data = new ByteArrayOutputStream
    def line(s: String): Unit = data.write((s + "\n").getBytes(UTF_8))
    line("commit refs/heads/" + branch.value)
    line("committer Fixture <f@example.org> 1000000000 +0000")
    line("data 4\nseed")
    parent.foreach(id => line("from " + id.value))
    line("deleteall")
    if (badName) line("M 100644 inline \"dir/\\377\"\ndata 1\nx")
    tree.foreach { (path, leaf) =>
      val quoted = "\"" + path.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n") + "\""
      if (leaf.kind == EntryKind.Submodule) line("M 160000 " + ("1" * (if (format == "sha1") 40 else 64)) + " " + quoted)
      else {
        val mode = leaf.kind match {
          case EntryKind.File => "100644"
          case EntryKind.Executable => "100755"
          case EntryKind.Symlink => "120000"
          case _ => sys.error("invalid fixture leaf")
        }
        line(s"M $mode inline $quoted")
        line("data " + leaf.bytes.size)
        data.write(leaf.bytes.toArray)
        line("")
      }
    }
    line("done")
    run(dir, List("fast-import", "--quiet"), data.toByteArray)
    tip(branch).get
  }
}
