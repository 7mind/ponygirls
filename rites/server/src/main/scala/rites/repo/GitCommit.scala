package rites.repo

import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{Files, Path}

private[repo] object GitCommit {
  import GitCommands.*

  def build(git: GitCommands, dir: Path, base: CommitId, changes: ChangeSet, meta: CommitMeta): Either[MirrorFailure, CommitId] =
    git.temporary { work =>
      val env = Map("GIT_DIR" -> dir.toString, "GIT_WORK_TREE" -> work.toString, "GIT_INDEX_FILE" -> work.resolve("index").toString)
      val names = changes.puts.zipWithIndex.map { (put, index) =>
        val name = index.toString
        Files.write(work.resolve(name), put.content.toArray)
        name + "\n"
      }
      val hashed = git.local(work, List("hash-object", "-w", "--stdin-paths"), env, names.mkString.getBytes(UTF_8), Int.MaxValue)
      val blobs = text(hashed.stdout).linesIterator.map(objectId).toVector
      require(blobs.size == changes.puts.size, "incomplete Git blob output")

      val zero = "0" * base.value.length
      val index = new StringBuilder
      changes.deletes.foreach(d => index.append(s"0 $zero\t${d.path.value}\u0000"))
      changes.puts.zip(blobs).foreach { (put, blob) =>
        val mode = if (put.mode == FileMode.Regular) "100644" else "100755"
        index.append(s"$mode ${blob.value}\t${put.path.value}\u0000")
      }
      git.local(work, List("read-tree", base.value), env)
      git.local(work, List("update-index", "-z", "--index-info"), env, index.result().getBytes(UTF_8))
      val diff = git.local(work, List("diff-index", "--cached", "--no-renames", "--name-status", "-z", base.value), env, bound = Int.MaxValue)
      changes.check(difference(diff.stdout)).map { _ =>
        val tree = objectId(text(git.local(work, List("write-tree", "--missing-ok"), env).stdout).trim)
        val identity = List("GIT_AUTHOR", "GIT_COMMITTER").flatMap { prefix =>
          List(s"${prefix}_NAME" -> meta.authorName, s"${prefix}_EMAIL" -> meta.authorEmail, s"${prefix}_DATE" -> s"@${meta.at.getEpochSecond} +0000")
        }
        val created = git.local(work, List("commit-tree", tree.value, "-p", base.value), env ++ identity, meta.message.getBytes(UTF_8))
        objectId(text(created.stdout).trim)
      }
    }

  private def difference(bytes: Array[Byte]): Iterator[(Array[Byte], Boolean)] = new Iterator[(Array[Byte], Boolean)] {
    private var offset = 0
    def hasNext = offset < bytes.length
    def next(): (Array[Byte], Boolean) = {
      val status = bytes(offset).toChar
      require("ADMT".contains(status) && bytes(offset + 1) == 0, "unexpected Git difference")
      val start = offset + 2
      val end = bytes.indexOf(0.toByte, start)
      require(end > start, "incomplete Git difference")
      offset = end + 1
      (bytes.slice(start, end), status == 'D')
    }
  }
}
