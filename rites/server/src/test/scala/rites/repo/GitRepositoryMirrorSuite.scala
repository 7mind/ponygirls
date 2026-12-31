package rites.repo

import cats.effect.unsafe.implicits.global
import cats.effect.IO
import java.nio.file.{Files, Path}
import java.security.MessageDigest
import java.util.{HexFormat, UUID}
import rites.repo.GitLeg.CommandSeconds
import rites.repo.MirrorFailure.*
import scala.concurrent.duration.*

final class GitRepositoryMirrorSuite extends RepositoryMirrorContract(GitLeg) {
  private def check(name: String)(body: GitFixture => Unit): Unit = test(name)(GitLeg.fresh("sha1")(body))
  private def interceptGit(f: GitFixture, timeout: Int, script: String): GitRepositoryMirror = {
    val file = Files.writeString(f.root.resolve("git-wrapper"), "#!/bin/sh\nset -eu\n" + script)
    require(file.toFile.setExecutable(true))
    new GitRepositoryMirror(f.mirrors, f.temp, CommandSeconds, timeout, file.toString)
  }

  check("an enclosing work tree cannot redirect head to another remote") { f =>
    GitLeg.fresh("sha1") { other =>
      val target = branch("main")
      val expected = f.base(Map("real" -> regular("one")))
      f.setBranch(target, expected)
      other.setBranch(target, other.base(Map("rewritten" -> regular("two"))))
      f.enclosingRewrite(other.url)
      assertEquals(ok(f.mirror.head(f.remote, target)), Some(expected))
    }
  }

  check("every accepted Git lookalike is actually recorded by update-index") { f =>
    val candidates = Vector(".git:x", "git~1.", ".git\\x", "a\\.GIT \\b", "x/.Git.. :x", "dir/Git~1 .:x/y",
      "a\\..\\b", "a\\.\\b", ".github", ".gitignore", ".git.x", "git~10", "dir\\.git.x", "git~1x:y")
    val accepted = candidates.filter(p => RepoPath.parse(p).isRight)
    val (indexed, diagnostic) = f.index(accepted)
    assert(!diagnostic.contains("Ignoring path"), diagnostic)
    assertEquals(indexed, accepted.toSet)
  }

  check("option-shaped URLs cannot select an upload or receive command") { f =>
    import f.*
    val a = base(Map("file" -> regular("before")))
    setBranch(proposal.branch, a)
    ok(mirror.fetch(remote, a))
    val b = ok(mirror.commit(repository, a, edits(put("file", "after")), meta))
    localPushFallback(b.id, proposal.branch)
    val marker = root.resolve("executed")
    val command = Files.writeString(root.resolve("command"), s"#!/bin/sh\n: > '$marker'\nexit 1\n")
    require(command.toFile.setExecutable(true))
    val upload = Remote.build(repository, s"--upload-pack=$command", None).toOption.get
    val receive = Remote.build(repository, s"--receive-pack=$command", None).toOption.get
    refused(mirror.head(upload, proposal.branch), RemoteFailed(Operation.Head))
    assert(Files.notExists(marker), "head executed the URL option")
    refused(mirror.fetch(upload, a), RemoteFailed(Operation.Fetch))
    assert(Files.notExists(marker), "fetch executed the URL option")
    refused(mirror.push(receive, b, proposal), RemoteFailed(Operation.Push))
    assert(Files.notExists(marker), "push executed the URL option")
  }

  check("no objects are received when the server would ignore the filter") { f =>
    val a = f.base(Map("secret" -> regular("do not download")))
    f.setFilter(false)
    refused(f.mirror.fetch(f.remote, a), FilterUnsupported)
    assertEquals(f.objects, Vector.empty)
  }

  check("malformed names remain visible but cannot satisfy an edit of a literal replacement character") { f =>
    import f.*
    val a = malformed()
    val b = base(Map.empty)
    ok(mirror.fetch(remote, a))
    ok(mirror.fetch(remote, b))
    assertEquals(ok(mirror.changed(repository, a, b, 1)), Changed.Paths(Vector("dir/�")))
    assertEquals(ok(mirror.list(repository, a, Some(path("dir")), 1)), Listing.Entries(Vector(Entry("�", EntryKind.File))))
    refused(mirror.commit(repository, a, edits(delete("dir/�"), put("dir", "x")), meta),
      NotTheDifference(Set("dir/�"), Set("dir/�")))
  }

  check("Git accepts an author with one surviving character between stripped delimiters") { f =>
    import f.*
    val a = base(Map.empty)
    ok(mirror.fetch(remote, a))
    val identity = CommitMeta.build("msg", " ,:;\"'\\.\\'\";:, ", meta.authorEmail, meta.at).toOption.get
    val b = ok(mirror.commit(repository, a, edits(put("file", "after")), identity))
    assert(metadata(b.id).linesIterator.exists(_.startsWith(s"author . <${identity.authorEmail}> ")))
  }

  check("only the new blobs are present through publication; reading a named file adds just that blob") { f =>
    import f.*
    val a = base(Map("keep" -> regular("keep"), "remove" -> regular("remove"), "write" -> regular("before")))
    setBranch(proposal.branch, a)
    ok(mirror.fetch(remote, a))
    def blobs = objects.count(_ == "blob")
    assertEquals(blobs, 0)
    val b = ok(mirror.commit(repository, a, edits(put("write", "after"), delete("remove"), put("new", "added")), meta))
    assertEquals(blobs, 2)
    val raw = metadata(b.id)
    val who = s"${meta.authorName} <${meta.authorEmail}> ${meta.at.getEpochSecond} +0000"
    assertEquals(raw.linesIterator.filter(_.startsWith("parent ")).toList, List("parent " + a.value))
    assert(raw.endsWith(s"author $who\ncommitter $who\n\n${meta.message}"))
    assertEquals(ok(mirror.push(remote, b, proposal)), Pushed.Updated)
    assertEquals(blobs, 2)
    assertEquals(file(b.id, "keep"), Some(bytes("keep")))
    assertEquals(ok(mirror.read(remote, b.id, path("keep"), 4)), FileAt.Content(bytes("keep"), FileMode.Regular))
    assertEquals(blobs, 3)
  }

  test("64-digit object ids work through index removals and publication") {
    GitLeg.fresh("sha256") { f =>
      import f.*
      val a = base(Map("old" -> regular("one")))
      setBranch(proposal.branch, a)
      assertEquals(ok(mirror.head(remote, proposal.branch)), Some(a))
      ok(mirror.fetch(remote, a))
      val b = ok(mirror.commit(repository, a, edits(delete("old")), meta))
      assertEquals(ok(mirror.push(remote, b, proposal)), Pushed.Updated)
      assertEquals(tip(proposal.branch), Some(b.id))
      assertEquals(file(b.id, "old"), None)
    }
  }

  check("the credential is delivered by an ephemeral private askpass, not an argument or diagnostic") { f =>
    val credential = GitCredential("u'ser", UUID.randomUUID().toString)
    val observed = f.root.resolve("observed")
    val git = interceptGit(f, CommandSeconds, s"""
      |answer=$$("$$GIT_ASKPASS" Password)
      |case "$$*" in *"$$answer"*) exit 7;; esac
      |test "$$("$$GIT_ASKPASS" Username)" = "u'ser"
      |test "$$(stat -c %a "$$HOME")" = 700
      |test "$$GIT_ASKPASS" = "$$HOME/askpass"
      |printf '%s\\n' "$$HOME" > '$observed'
      |printf '%s' "$$answer" | sha256sum >> '$observed'
      |exit 1
      |""".stripMargin)
    val remote = Remote.build(f.repository, f.url, Some(credential)).toOption.get
    assert(!credential.toString.contains(credential.token))
    assert(!remote.toString.contains(credential.token))
    refused(git.head(remote, proposal.branch), RemoteFailed(Operation.Head))
    val lines = Files.readAllLines(observed)
    val digest = MessageDigest.getInstance("SHA-256").digest(bytes(credential.token).toArray)
    assert(lines.get(1).startsWith(HexFormat.of().formatHex(digest)))
    assert(Files.notExists(Path.of(lines.get(0))))
  }

  check("a failed or timed out probe is not a missing commit or a capability answer") { f =>
    val id = f.base(Map("path" -> regular("a")))
    refused(f.mirror.fetch(Remote.build(f.repository, "--help", None).toOption.get, id), RemoteFailed(Operation.Fetch))
    val seconds = 1
    val slow = interceptGit(f, seconds, "exec sleep 30\n")
    val start = System.nanoTime()
    refused(slow.fetch(f.remote, id), TimedOut(Operation.Fetch))
    assert((System.nanoTime() - start).nanos >= seconds.seconds)
    assertEquals(f.objects, Vector.empty)
  }

  check("a lost push reply is a remote failure, settled by head without retrying") { f =>
    import f.*
    val a = base(Map("file" -> regular("before")))
    setBranch(proposal.branch, a)
    ok(mirror.fetch(remote, a))
    val b = ok(mirror.commit(repository, a, edits(put("file", "after")), meta))
    val attempts = root.resolve("attempts")
    val lost = interceptGit(f, CommandSeconds, s"""
      |for arg do
      |  if [ "$$arg" = push ]; then
      |    echo push >> '$attempts'
      |    git "$$@" >/dev/null
      |    exit 1
      |  fi
      |done
      |exec git "$$@"
      |""".stripMargin)
    refused(lost.push(remote, b, proposal), RemoteFailed(Operation.Push))
    assertEquals(ok(lost.head(remote, proposal.branch)), Some(b.id))
    assertEquals(Files.readAllLines(attempts).size, 1)
  }

  check("a large diff exceeding the output bound is refused before the local deadline") { f =>
    import f.*
    val a = base(Map.empty)
    val b = prepare((0 until 5000).iterator.map(i => s"directory/file-$i" -> regular("content")).toMap, Some(a))
    ok(mirror.fetch(remote, a))
    ok(mirror.fetch(remote, b))
    val start = System.nanoTime()
    assertEquals(ok(mirror.changed(repository, a, b, 1)), Changed.TooMany)
    assert((System.nanoTime() - start).nanos < (CommandSeconds / 2).seconds)
  }

  check("concurrent first fetches and fetch beside commit share a single usable mirror") { f =>
    import f.*
    val a = base(Map("a" -> regular("a")))
    val b = prepare(Map("b" -> regular("b")), Some(a))
    val c = prepare(Map("c" -> regular("c")), Some(b))
    val pair = IO.both(mirror.fetch(remote, a), mirror.fetch(remote, b)).unsafeRunSync()
    assertEquals(pair, (Right(()), Right(())))
    val (fetched, built) = IO.both(mirror.fetch(remote, c), mirror.commit(repository, b, edits(put("d", "d")), meta)).unsafeRunSync()
    assertEquals(fetched, Right(()))
    val d = built.fold(e => fail(e.toString), identity)
    assertEquals(ok(mirror.changed(repository, c, d.id, 3)), Changed.Paths(Vector("b", "c", "d")))
    assertEquals(ok(mirror.read(remote, a, path("a"), 1)), FileAt.Content(bytes("a"), FileMode.Regular))
  }
}
