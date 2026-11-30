package blabber.support

import java.nio.file.{Files, LinkOption, Path}
import java.util.concurrent.ConcurrentLinkedDeque
import scala.jdk.CollectionConverters.*
import scala.util.Try

/** The temporary files and directories a suite creates, deleted by [[release]] in the suite's `afterEach` or `afterAll`
  * (munit runs both when a case fails). Only the paths created here are deleted. */
final class TempPaths {
  private val created = new ConcurrentLinkedDeque[Path]
  def file(prefix: String, suffix: String): Path = remember(Files.createTempFile(prefix, suffix))
  def directory(prefix: String): Path = remember(Files.createTempDirectory(prefix))
  private def remember(path: Path): Path = { created.push(path); path }
  /** Deletes every path created so far, each one even when the deletion of another fails; then throws the first failure. */
  def release(): Unit = {
    val failures = Iterator.continually(created.poll()).takeWhile(_ != null).toList.flatMap(path => Try(TempPaths.delete(path)).failed.toOption)
    failures.headOption.foreach { first => failures.drop(1).foreach(first.addSuppressed); throw first }
  }
}
object TempPaths {
  /** Deletes `path` and everything under it, deepest first. `Files.walk` without options does not follow a symbolic link:
    * a link is deleted itself, never what it points to. */
  def delete(path: Path): Unit = if (Files.exists(path, LinkOption.NOFOLLOW_LINKS)) {
    val paths = Files.walk(path)
    try paths.iterator.asScala.toVector.sortBy(_.getNameCount).reverse.foreach(Files.delete(_)) finally paths.close()
  }
}
