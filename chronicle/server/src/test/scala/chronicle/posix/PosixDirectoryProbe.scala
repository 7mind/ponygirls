package chronicle.posix

import java.nio.file.{Files, Path}
import org.graalvm.nativeimage.ImageInfo

/** The entry of a static image (or a JVM) that runs the wrapper's scenarios ([[PosixDirectoryScenarios]], the same ones
  * PosixDirectoryTest registers) and prints one PASS line with their count and the process's descriptor count before
  * and after; any failure prints the scenario's name and its stack trace and exits 1. `challenge <path>` is the second
  * process of the lock scenario. It is in no product classpath or image. */
object PosixDirectoryProbe {
  def main(args: Array[String]): Unit = args.toList match {
    case List("challenge", path) => PosixScenarioChild.answer(Path.of(path))
    case Nil =>
      val runtime = if (ImageInfo.inImageCode()) "static image" else "JVM"
      // The JDK keeps /dev/random and /dev/urandom open from the first temporary directory on (its SecureRandom names
      // the directory); a traced image run of this probe showed exactly those two descriptors outliving the scenarios.
      // One directory made and removed before the count opens them before it.
      Files.delete(Files.createTempDirectory("pj3-posix-warmup-"))
      val before = PosixCheck.count()
      val targets = PosixCheck.descriptorTargets()
      PosixDirectoryScenarios.all.foreach { scenario =>
        try scenario.run()
        catch {
          case e: Throwable =>
            System.err.println(s"FAIL PosixDirectoryProbe ($runtime): ${scenario.name}")
            e.printStackTrace()
            System.exit(1)
        }
      }
      val after = PosixCheck.count()
      if (after != before) {
        val added = PosixCheck.descriptorTargets().filterNot(targets.toSet).mkString(", ")
        System.err.println(s"FAIL PosixDirectoryProbe ($runtime): descriptors before=$before after=$after; added: $added")
        System.exit(1)
      }
      println(s"PASS PosixDirectoryProbe ($runtime): ${PosixDirectoryScenarios.all.size} scenarios through chronicle.posix.PosixDirectory; descriptors before=$before after=$after")
    case _ =>
      System.err.println("usage: PosixDirectoryProbe [challenge <path>]")
      System.exit(2)
  }
}
