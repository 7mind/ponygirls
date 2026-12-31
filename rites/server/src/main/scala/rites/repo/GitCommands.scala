package rites.repo

import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{Files, Path, StandardOpenOption}
import java.nio.file.attribute.PosixFilePermissions
import rites.{GitAskpass, Processes}
import rites.Processes.{Output, Stop}
import scala.jdk.CollectionConverters.*
import scala.util.Using

private[repo] object GitCommands {
  val SmallOutput = 65536
  def text(bytes: Array[Byte]): String = new String(bytes, UTF_8)
  def objectId(raw: String): CommitId = CommitId.parse(raw).fold(_ => sys.error("invalid Git object id"), identity)
  def records(bytes: Array[Byte]): Vector[String] = if (bytes.isEmpty) Vector.empty else text(bytes).split("\u0000").toVector
}

private[repo] final class GitCommands(mirrors: Path, temp: Path, localSeconds: Int, remoteSeconds: Int, executable: String) {
  import GitCommands.*
  import MirrorFailure.*
  private val prefix = List(executable, "-c", "core.hooksPath=/dev/null", "-c", "credential.helper=", "-c", "http.followRedirects=false",
    "-c", "protocol.ext.allow=never", "--literal-pathspecs")
  private val clean = Processes.pathEnvironment ++ Map("GIT_CONFIG_NOSYSTEM" -> "1", "GIT_CONFIG_GLOBAL" -> "/dev/null",
    "GIT_TERMINAL_PROMPT" -> "0", "GIT_CEILING_DIRECTORIES" -> mirrors.toString, "GIT_NO_LAZY_FETCH" -> "1")

  def temporary[A](use: Path => A): A = {
    val ownerOnly = PosixFilePermissions.fromString("rwx------")
    val dir = Files.createTempDirectory(Files.createDirectories(temp), "git-", PosixFilePermissions.asFileAttribute(ownerOnly))
    try use(dir)
    finally Using.resource(Files.walk(dir))(_.iterator.asScala.toVector.reverse.foreach(Files.delete))
  }

  private def authenticated[A](credential: Option[GitCredential])(run: Map[String, String] => A): A = credential match {
    case None => run(clean)
    case Some(secret) => temporary { dir =>
      val credentialFile = Files.writeString(dir.resolve("credential"), secret.token, StandardOpenOption.CREATE_NEW)
      val script = GitAskpass.render(credentialFile, secret.username, clean("PATH"))
      val ask = Files.writeString(dir.resolve("askpass"), script, StandardOpenOption.CREATE_NEW)
      Files.setPosixFilePermissions(ask, PosixFilePermissions.fromString("rwx------"))
      run(clean ++ Map("GIT_ASKPASS" -> ask.toString, "HOME" -> dir.toString))
    }
  }

  def local(cwd: Path, args: List[String], env: Map[String, String] = Map.empty, input: Array[Byte] = Array.emptyByteArray,
    bound: Int = SmallOutput, allow: Set[Int] = Set(0)): Output = {
    val result = Processes.bounded(prefix ++ args, cwd, clean ++ env, input, bound, localSeconds)
    result match {
      case Right(output) if allow(output.code) => output
      case _ => sys.error(s"local Git ${args.head} failed")
    }
  }

  def diff(cwd: Path, args: List[String], bound: Int): Option[Array[Byte]] =
    Processes.bounded(prefix ++ args, cwd, clean, Array.emptyByteArray, bound, localSeconds) match {
      case Right(output) if output.code == 0 => Some(output.stdout)
      case Left(Stop.StdoutLimit) => None
      case _ => sys.error("local Git diff failed")
    }

  def contact(remote: Remote, operation: Operation, cwd: Path, args: List[String], probe: Boolean = false): Either[MirrorFailure, Output] =
    authenticated(remote.credential) { base =>
      val env = if (probe) base.updated("GIT_TRACE_PACKET", "1") else if (operation == Operation.Read) base - "GIT_NO_LAZY_FETCH" else base
      Processes.bounded(prefix ++ args, cwd, env, Array.emptyByteArray, SmallOutput, remoteSeconds, stderrPrefixOnly = probe) match {
        case Right(output) => Right(output)
        case Left(Stop.Timeout) => Left(TimedOut(operation))
        case Left(_) => Left(RemoteFailed(operation))
      }
    }
}
